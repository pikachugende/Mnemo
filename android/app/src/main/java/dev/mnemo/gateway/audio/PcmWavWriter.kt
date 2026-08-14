package dev.mnemo.gateway.audio

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class RecordingFileCleanupException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause)

internal data class FinalizedWav(
    val partFile: File,
    val sampleRate: Int,
    val channels: Int,
    val pcmBytes: Long,
    val durationMs: Long,
)

/** Writes PCM16 samples to a private temporary WAV file and fsyncs its final header. */
internal class PcmWavWriter(
    private val partFile: File,
    private val sampleRate: Int,
    private val channels: Int = 1,
) : Closeable {
    private var output: FileOutputStream? = null
    private var pcmBytes = 0L
    private var finished = false

    init {
        require(sampleRate in 8000..48000)
        require(channels in 1..2)
        check(partFile.name.endsWith(".part")) { "Capture must use a .part file" }
        partFile.parentFile?.mkdirs()
        output = FileOutputStream(partFile, false).also { it.write(ByteArray(WAV_HEADER_BYTES)) }
    }

    fun write(samples: ShortArray, count: Int) {
        check(!finished) { "WAV is already finalized" }
        require(count in 0..samples.size)
        require(count % channels == 0) { "PCM sample count must contain complete frames" }
        if (count == 0) return
        val bytes = ByteArray(count * Short.SIZE_BYTES)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples, 0, count)
        checkNotNull(output).write(bytes)
        pcmBytes += bytes.size
    }

    fun finish(): FinalizedWav {
        check(!finished) { "WAV is already finalized" }
        require(pcmBytes > 0) { "Recording contains no audio frames" }
        require(pcmBytes <= UInt.MAX_VALUE.toLong()) { "WAV data is too large" }
        val stream = checkNotNull(output)
        stream.fd.sync()
        stream.close()
        output = null

        RandomAccessFile(partFile, "rw").use { file ->
            file.seek(0)
            file.write(wavHeader(pcmBytes, sampleRate, channels))
            file.fd.sync()
        }
        finished = true
        val frames = pcmBytes / (Short.SIZE_BYTES * channels)
        return FinalizedWav(
            partFile = partFile,
            sampleRate = sampleRate,
            channels = channels,
            pcmBytes = pcmBytes,
            durationMs = maxOf(1L, frames * 1000L / sampleRate),
        )
    }

    fun abort() {
        val closeError = runCatching { output?.close() }.exceptionOrNull()
        output = null
        val deleted = !partFile.exists() || partFile.delete()
        if (closeError != null || !deleted) {
            throw RecordingFileCleanupException(
                "Cannot delete discarded phone recording",
                closeError,
            )
        }
    }

    override fun close() = abort()

    companion object {
        const val WAV_HEADER_BYTES = 44

        internal fun wavHeader(dataBytes: Long, sampleRate: Int, channels: Int): ByteArray {
            require(dataBytes in 0..UInt.MAX_VALUE.toLong())
            val blockAlign = channels * Short.SIZE_BYTES
            val byteRate = sampleRate * blockAlign
            return ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt((36L + dataBytes).toInt())
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1.toShort()) // PCM
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign.toShort())
                putShort(16.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataBytes.toInt())
            }.array()
        }
    }
}
