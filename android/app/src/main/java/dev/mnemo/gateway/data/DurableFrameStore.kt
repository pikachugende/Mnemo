package dev.mnemo.gateway.data

import android.content.Context
import androidx.room.withTransaction
import dev.mnemo.gateway.protocol.AudioPacket
import dev.mnemo.gateway.protocol.AckMath
import dev.mnemo.gateway.protocol.MnemoPacketCodec
import dev.mnemo.gateway.sync.SyncScheduler
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class PersistResult(
    val durableThroughSequence: Long,
    val chunkBecameReady: Boolean,
)

class DurableFrameStore(
    private val context: Context,
    private val database: AppDatabase,
) {
    private val mutex = Mutex()
    private val frameRoot = File(context.filesDir, "audio/frames")
    private val chunkRoot = File(context.filesDir, "audio/chunks")

    suspend fun persist(
        packet: AudioPacket,
        estimatedStartedAtEpochMs: Long? = null,
        clockUncertaintyMs: Long = 5000,
        initialDurableThroughSequence: Long? = null,
    ): PersistResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            val existingCursor = database.acks().get(packet.sessionId)
            val startingCursor = existingCursor?.durableThroughSequence
                ?: initialDurableThroughSequence
            if (startingCursor != null && packet.sequence <= startingCursor) {
                return@withContext PersistResult(startingCursor, false)
            }
            val sessionDirectory = File(frameRoot, packet.sessionId.toULong().toString()).apply { mkdirs() }
            val destination = File(sessionDirectory, "${packet.sequence}.pkt")
            if (!destination.exists()) atomicWrite(destination, packet.raw)

            val now = System.currentTimeMillis()
            var ready = false
            var durableThrough = startingCursor ?: -1
            database.withTransaction {
                val inserted = database.frames().insert(
                    FrameReceipt(
                        sessionId = packet.sessionId,
                        sequence = packet.sequence,
                        chunkId = packet.chunkId.toString(),
                        fragmentIndex = packet.fragmentIndex,
                        flags = packet.flags,
                        packetPath = destination.absolutePath,
                        receivedAtEpochMs = now,
                    ),
                )
                var chunk = database.chunks().get(packet.chunkId.toString())
                if (chunk == null) {
                    chunk = LocalAudioChunk(
                        id = packet.chunkId.toString(),
                        sessionId = packet.sessionId,
                        firstSequence = packet.sequence,
                        startedAtEpochMs = estimatedStartedAtEpochMs ?: now,
                        monotonicStartUs = packet.monotonicStartUs,
                        clockUncertaintyMs = clockUncertaintyMs,
                        recordingKind = packet.recordingKind,
                    )
                    database.chunks().insert(chunk)
                }
                if (inserted != -1L) {
                    val count = database.frames().countForChunk(chunk.id)
                    val updated = chunk.copy(
                        firstSequence = minOf(chunk.firstSequence, packet.sequence),
                        finalSequence = if (packet.endsChunk) packet.sequence else chunk.finalSequence,
                        lastFragmentIndex = if (packet.endsChunk) packet.fragmentIndex else chunk.lastFragmentIndex,
                        receivedFragments = count,
                        endedAtEpochMs = if (packet.endsChunk) now else chunk.endedAtEpochMs,
                        durationMs = if (packet.endsChunk) packet.durationMs else chunk.durationMs,
                        recordingKind = packet.recordingKind,
                    )
                    database.chunks().update(updated)
                    ready = updated.lastFragmentIndex != null &&
                        updated.receivedFragments.toLong() == updated.lastFragmentIndex + 1
                }
                durableThrough = AckMath.highestContiguous(
                    durableThrough,
                    database.frames().orderedSequencesAfter(packet.sessionId, durableThrough),
                )
                database.acks().put(AckCursor(packet.sessionId, durableThrough, now))
            }
            if (ready) ready = assemble(packet.chunkId.toString())
            if (ready) SyncScheduler.enqueueForCurrentPolicy(context)
            PersistResult(durableThrough, ready)
        }
    }

    suspend fun purgeChunks(chunkIds: Collection<String>) = mutex.withLock {
        withContext(Dispatchers.IO) {
            for (chunkId in chunkIds) {
                val chunk = database.chunks().get(chunkId)
                val receipts = database.frames().forChunk(chunkId)
                chunk?.contentPath?.let(::File)?.deleteStrictly()
                receipts.forEach { File(it.packetPath).deleteStrictly() }
                database.withTransaction {
                    database.frames().deleteForChunk(chunkId)
                    database.chunks().delete(chunkId)
                }
            }
        }
    }

    private suspend fun assemble(chunkId: String): Boolean {
        val chunk = database.chunks().get(chunkId) ?: return false
        if (chunk.state == ChunkState.READY.name || chunk.state == ChunkState.SYNCED.name) return false
        val receipts = database.frames().forChunk(chunkId)
        val finalIndex = chunk.lastFragmentIndex ?: return false
        if (receipts.size.toLong() != finalIndex + 1 ||
            receipts.map { it.fragmentIndex } != (0L..finalIndex).toList()
        ) return false

        chunkRoot.mkdirs()
        val destination = File(chunkRoot, "$chunkId.ogg")
        val temporary = File(chunkRoot, "$chunkId.ogg.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        FileOutputStream(temporary, false).use { output ->
            receipts.forEach { receipt ->
                val raw = File(receipt.packetPath).readBytes()
                val parsed = MnemoPacketCodec.decode(raw) as AudioPacket
                require(parsed.chunkId.toString() == chunkId && parsed.fragmentIndex == receipt.fragmentIndex)
                output.write(parsed.payload)
                digest.update(parsed.payload)
                size += parsed.payload.size
            }
            output.fd.sync()
        }
        val sha256Hex = digest.digest().toHex()
        if (!temporary.renameTo(destination)) {
            check(
                destination.isFile &&
                    destination.length() == size &&
                    sha256(destination) == sha256Hex,
            ) { "Existing assembled chunk does not match recovered content" }
            temporary.deleteStrictly()
        }
        database.chunks().update(
            chunk.copy(
                contentPath = destination.absolutePath,
                sha256Hex = sha256Hex,
                byteSize = size,
                state = ChunkState.READY.name,
                lastError = null,
            ),
        )
        database.frames().deleteForChunk(chunkId)
        receipts.forEach { File(it.packetPath).delete() }
        return true
    }

    private fun atomicWrite(destination: File, bytes: ByteArray) {
        val temporary = File(destination.parentFile, "${destination.name}.tmp")
        FileOutputStream(temporary, false).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        if (!temporary.renameTo(destination)) {
            check(destination.isFile && destination.readBytes().contentEquals(bytes)) {
                "Existing frame does not match recovered packet"
            }
            temporary.deleteStrictly()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val block = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(block)
                if (read < 0) break
                digest.update(block, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun File.deleteStrictly() {
        check(!exists() || delete()) { "Cannot delete private audio file $name" }
    }
}
