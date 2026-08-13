package dev.mnemo.gateway.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

internal data class PhoneRecordingCommitRecord(
    val chunkId: String,
    val sessionId: Long,
    val startedAtEpochMs: Long,
    val monotonicStartUs: Long,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    val sha256Hex: String,
    val byteSize: Long,
) {
    init {
        require(CHUNK_ID.matches(chunkId))
        require(startedAtEpochMs >= 0)
        require(monotonicStartUs >= 0)
        require(durationMs in 1..60_000)
        require(sampleRate in 8_000..48_000)
        require(channels == 1)
        require(SHA256.matches(sha256Hex))
        require(byteSize > 44)
    }

    private companion object {
        val CHUNK_ID = Regex(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
        )
        val SHA256 = Regex("[0-9a-f]{64}")
    }
}

/** Small fsynced sidecar that bridges the filesystem rename and Room insert crash window. */
internal object PhoneRecordingCommitJournal {
    const val SUFFIX = ".commit"
    const val TEMP_SUFFIX = ".commit.part"
    private const val MAGIC = 0x4d4e4d4f // MNMO
    private const val VERSION = 1

    fun write(root: File, record: PhoneRecordingCommitRecord): File {
        check(root.mkdirs() || root.isDirectory) { "Cannot create phone recording directory" }
        val temporary = File(root, record.chunkId + TEMP_SUFFIX)
        val committed = File(root, record.chunkId + SUFFIX)
        check(!committed.exists()) { "Phone recording commit journal already exists" }
        FileOutputStream(temporary, false).use { stream ->
            DataOutputStream(stream).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(VERSION)
                output.writeUTF(record.chunkId)
                output.writeLong(record.sessionId)
                output.writeLong(record.startedAtEpochMs)
                output.writeLong(record.monotonicStartUs)
                output.writeLong(record.durationMs)
                output.writeInt(record.sampleRate)
                output.writeInt(record.channels)
                output.writeUTF(record.sha256Hex)
                output.writeLong(record.byteSize)
                output.flush()
                stream.fd.sync()
            }
        }
        check(temporary.renameTo(committed)) { "Cannot commit phone recording journal" }
        return committed
    }

    fun read(file: File): PhoneRecordingCommitRecord =
        DataInputStream(FileInputStream(file)).use { input ->
            check(input.readInt() == MAGIC) { "Invalid phone recording journal" }
            check(input.readInt() == VERSION) { "Unsupported phone recording journal version" }
            PhoneRecordingCommitRecord(
                chunkId = input.readUTF(),
                sessionId = input.readLong(),
                startedAtEpochMs = input.readLong(),
                monotonicStartUs = input.readLong(),
                durationMs = input.readLong(),
                sampleRate = input.readInt(),
                channels = input.readInt(),
                sha256Hex = input.readUTF(),
                byteSize = input.readLong(),
            ).also {
                check(input.read() == -1) { "Phone recording journal has trailing data" }
                check(
                    file.name == it.chunkId + SUFFIX || file.name == it.chunkId + TEMP_SUFFIX,
                ) { "Phone recording journal name mismatch" }
            }
        }
}
