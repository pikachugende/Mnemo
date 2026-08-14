package dev.mnemo.gateway.data

import android.content.Context
import dev.mnemo.gateway.audio.FinalizedWav
import dev.mnemo.gateway.sync.SyncScheduler
import java.io.DataInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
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
        val record = PhoneRecordingCommitRecord(
            chunkId = chunkId,
            sessionId = sessionId,
            startedAtEpochMs = startedAtEpochMs,
            monotonicStartUs = monotonicStartUs,
            durationMs = wav.durationMs,
            sampleRate = wav.sampleRate,
            channels = wav.channels,
            sha256Hex = sha256(wav.partFile),
            byteSize = wav.partFile.length(),
        )
        val journal = PhoneRecordingCommitJournal.write(root, record)
        check(wav.partFile.renameTo(destination)) { "Cannot commit phone recording" }
        val chunk = record.toChunk(destination)
        check(database.chunks().insert(chunk) != -1L) { "Phone recording ID already queued" }
        // Once the row exists, a stale journal is harmless and will be removed during recovery.
        runCatching { deleteRequired(journal, "Cannot remove committed phone recording journal") }
        // The Room row and private file are authoritative. Scheduling failure must not turn a
        // durable recording into an apparent capture failure.
        runCatching { SyncScheduler.enqueueForCurrentPolicy(appContext) }
        chunk
    }

    /** Replays journaled commits and cleans finalized-orphan and abandoned-part crash states. */
    suspend fun recoverPendingCommits() = withContext(Dispatchers.IO) {
        check(root.mkdirs() || root.isDirectory) { "Cannot create private phone-audio directory" }
        root.listFiles { file -> file.name.endsWith(PhoneRecordingCommitJournal.TEMP_SUFFIX) }
            .orEmpty()
            .sortedBy(File::getName)
            .forEach { temporary ->
                val record = runCatching { PhoneRecordingCommitJournal.read(temporary) }.getOrNull()
                val committed = record?.let { File(root, it.chunkId + PhoneRecordingCommitJournal.SUFFIX) }
                when {
                    record == null -> deleteRequired(
                        temporary,
                        "Cannot remove incomplete phone recording journal",
                    )
                    committed?.exists() == true -> deleteRequired(
                        temporary,
                        "Cannot remove duplicate phone recording journal",
                    )
                    else -> check(temporary.renameTo(checkNotNull(committed))) {
                        "Cannot recover phone recording journal"
                    }
                }
            }

        var queued = false
        val journals = root.listFiles { file -> file.name.endsWith(PhoneRecordingCommitJournal.SUFFIX) }
            .orEmpty()
            .sortedBy(File::getName)
        for (journal in journals) {
            queued = recover(PhoneRecordingCommitJournal.read(journal), journal) || queued
        }

        val journaledIds = root.listFiles { file -> file.name.endsWith(PhoneRecordingCommitJournal.SUFFIX) }
            .orEmpty()
            .mapTo(mutableSetOf()) { it.name.removeSuffix(PhoneRecordingCommitJournal.SUFFIX) }
        root.listFiles { file -> file.name.endsWith(".wav.part") }.orEmpty().forEach { part ->
            val chunkId = part.name.removeSuffix(".wav.part")
            if (chunkId !in journaledIds) {
                val destination = File(root, "$chunkId.wav")
                val isFinalized = UUID_PATTERN.matches(chunkId) &&
                    runCatching { inspectCanonicalWav(part, chunkId) }.isSuccess
                if (isFinalized && !destination.exists()) {
                    check(part.renameTo(destination)) { "Cannot recover finalized phone recording" }
                } else {
                    // An invalid header means capture never reached its fsynced finalized state.
                    deleteRequired(part, "Cannot remove abandoned phone recording")
                }
            }
        }

        root.listFiles { file -> file.name.endsWith(".wav") }.orEmpty().forEach { wav ->
            val chunkId = wav.name.removeSuffix(".wav")
            if (UUID_PATTERN.matches(chunkId) && database.chunks().get(chunkId) == null) {
                // Legacy builds could crash after rename but before their Room insert. Preserve the
                // WAV with conservative recovered timestamps rather than silently abandoning it.
                val recovered = inspectCanonicalWav(wav, chunkId)
                check(database.chunks().insert(recovered) != -1L) {
                    "Recovered phone recording ID already queued"
                }
                queued = true
            }
        }
        if (queued || database.chunks().pending(1).isNotEmpty()) {
            runCatching { SyncScheduler.enqueueForCurrentPolicy(appContext) }
        }
    }

    private suspend fun recover(record: PhoneRecordingCommitRecord, journal: File): Boolean {
        val existing = database.chunks().get(record.chunkId)
        val part = File(root, "${record.chunkId}.wav.part")
        val destination = File(root, "${record.chunkId}.wav")
        val terminal = existing?.state == ChunkState.SYNCED.name ||
            existing?.state == ChunkState.DELETE_PENDING.name
        val alreadyCleaned = existing == null && !part.exists() && !destination.exists()
        if (terminal || alreadyCleaned) {
            deleteRequired(part, "Cannot remove stale terminal phone recording part")
            deleteRequired(destination, "Cannot remove stale terminal phone recording")
            deleteRequired(journal, "Cannot remove terminal phone recording journal")
            return false
        }
        if (!destination.exists()) {
            check(part.isFile) { "Journaled phone recording is missing" }
            check(part.renameTo(destination)) { "Cannot recover journaled phone recording" }
        }
        check(destination.length() == record.byteSize) { "Journaled phone recording size mismatch" }
        check(sha256(destination) == record.sha256Hex) { "Journaled phone recording digest mismatch" }
        val chunk = record.toChunk(destination)
        val inserted = if (existing == null) {
            check(database.chunks().insert(chunk) != -1L) { "Recovered phone recording ID collision" }
            true
        } else {
            check(existing.sha256Hex == chunk.sha256Hex && existing.byteSize == chunk.byteSize) {
                "Journal conflicts with queued phone recording"
            }
            false
        }
        deleteRequired(journal, "Cannot remove recovered phone recording journal")
        return inserted
    }

    private fun PhoneRecordingCommitRecord.toChunk(destination: File): LocalAudioChunk =
        phoneRecordingChunk(
            id = chunkId,
            sessionId = sessionId,
            startedAtEpochMs = startedAtEpochMs,
            monotonicStartUs = monotonicStartUs,
            durationMs = durationMs,
            sampleRate = sampleRate,
            channels = channels,
            contentPath = destination.absolutePath,
            sha256Hex = sha256Hex,
            byteSize = byteSize,
        )

    private fun inspectCanonicalWav(file: File, chunkId: String): LocalAudioChunk {
        val header = DataInputStream(file.inputStream()).use { input ->
            ByteArray(44).also(input::readFully)
        }
        val buffer = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        check(String(header, 0, 4, Charsets.US_ASCII) == "RIFF") { "Invalid WAV RIFF header" }
        check(String(header, 8, 4, Charsets.US_ASCII) == "WAVE") { "Invalid WAV format" }
        check(String(header, 12, 4, Charsets.US_ASCII) == "fmt ") { "Invalid WAV fmt chunk" }
        check(buffer.getShort(20).toInt() == 1) { "Recovered WAV is not PCM" }
        val channels = buffer.getShort(22).toInt()
        val sampleRate = buffer.getInt(24)
        check(channels == 1) { "Recovered WAV is not mono" }
        check(sampleRate in 8_000..48_000) { "Recovered WAV sample rate is unsupported" }
        check(buffer.getShort(34).toInt() == 16) { "Recovered WAV is not PCM16" }
        check(String(header, 36, 4, Charsets.US_ASCII) == "data") { "Invalid WAV data chunk" }
        val pcmBytes = Integer.toUnsignedLong(buffer.getInt(40))
        check(file.length() == 44L + pcmBytes) { "Recovered WAV size mismatch" }
        val frames = pcmBytes / (Short.SIZE_BYTES * channels)
        val durationMs = maxOf(1L, frames * 1_000L / sampleRate)
        val startedAt = (file.lastModified() - durationMs).coerceAtLeast(0L)
        val uuid = UUID.fromString(chunkId)
        return phoneRecordingChunk(
            id = chunkId,
            sessionId = uuid.mostSignificantBits xor uuid.leastSignificantBits,
            startedAtEpochMs = startedAt,
            monotonicStartUs = 0,
            durationMs = durationMs,
            sampleRate = sampleRate,
            channels = channels,
            contentPath = file.absolutePath,
            sha256Hex = sha256(file),
            byteSize = file.length(),
        )
    }

    private fun deleteRequired(file: File, message: String) {
        check(!file.exists() || file.delete()) { message }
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
