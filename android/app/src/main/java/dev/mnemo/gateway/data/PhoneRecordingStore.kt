package dev.mnemo.gateway.data

import android.content.Context
import dev.mnemo.gateway.audio.FinalizedWav
import dev.mnemo.gateway.sync.SyncScheduler
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class PhoneRecordingStore(
    context: Context,
    private val database: AppDatabase,
) {
    private val appContext = context.applicationContext
    private val root = File(appContext.filesDir, "audio/phone")

    fun partFile(chunkId: String): File {
        require(UUID_PATTERN.matches(chunkId)) { "chunkId must be a canonical UUID" }
        check(root.mkdirs() || root.isDirectory) { "Cannot create private phone-audio directory" }
        return File(root, "$chunkId.wav.part")
    }

    suspend fun commit(
        chunkId: String,
        sessionId: Long,
        startedAtEpochMs: Long,
        monotonicStartUs: Long,
        wav: FinalizedWav,
    ): LocalAudioChunk = withContext(Dispatchers.IO) {
        require(wav.channels == 1)
        require(wav.durationMs in 1..60_000)
        val destination = File(root, "$chunkId.wav")
        check(!destination.exists()) { "Phone recording already exists" }
        check(wav.partFile.parentFile == root && wav.partFile.name == "$chunkId.wav.part") {
            "Temporary recording is outside private phone-audio storage"
        }
        check(wav.partFile.renameTo(destination)) { "Cannot commit phone recording" }

        try {
            val digest = sha256(destination)
            val chunk = phoneRecordingChunk(
                id = chunkId,
                sessionId = sessionId,
                startedAtEpochMs = startedAtEpochMs,
                monotonicStartUs = monotonicStartUs,
                durationMs = wav.durationMs,
                sampleRate = wav.sampleRate,
                channels = wav.channels,
                contentPath = destination.absolutePath,
                sha256Hex = digest,
                byteSize = destination.length(),
            )
            check(database.chunks().insert(chunk) != -1L) { "Phone recording ID already queued" }
            // The Room row and private file are authoritative. Scheduling failure must not
            // turn a durable recording into an apparent capture failure.
            runCatching { SyncScheduler.enqueueForCurrentPolicy(appContext) }
            chunk
        } catch (error: Throwable) {
            check(!destination.exists() || destination.delete()) {
                "Cannot remove unqueued phone recording"
            }
            throw error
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
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        val UUID_PATTERN = Regex(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
        )
    }
}
