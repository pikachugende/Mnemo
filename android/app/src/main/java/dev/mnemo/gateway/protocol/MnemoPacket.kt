package dev.mnemo.gateway.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32

sealed interface MnemoPacket {
    val sessionId: Long
    val sequence: Long
    val raw: ByteArray
}

data class AudioPacket(
    override val sessionId: Long,
    override val sequence: Long,
    val chunkId: UUID,
    val fragmentIndex: Long,
    val flags: Int,
    val codec: Int,
    val monotonicStartUs: Long,
    val durationMs: Long,
    val payload: ByteArray,
    override val raw: ByteArray,
) : MnemoPacket {
    val startsChunk: Boolean get() = flags and FLAG_START != 0
    val endsChunk: Boolean get() = flags and FLAG_END != 0
    val recordingKind: String
        get() = when {
            flags and FLAG_QUESTION != 0 -> "question"
            flags and FLAG_BOOKMARK != 0 -> "bookmark"
            else -> "ambient"
        }

    companion object {
        const val FLAG_START = 1
        const val FLAG_END = 2
        const val FLAG_QUESTION = 4
        const val FLAG_BOOKMARK = 8
    }
}

data class UnknownOptionalPacket(
    val type: Int,
    override val sessionId: Long,
    override val sequence: Long,
    override val raw: ByteArray,
) : MnemoPacket

object MnemoPacketCodec {
    const val ENVELOPE_SIZE = 28
    const val AUDIO_HEADER_SIZE = 40
    const val VERSION = 1
    const val MAX_AUDIO_PAYLOAD = 176
    private const val ALLOWED_AUDIO_FLAGS = AudioPacket.FLAG_START or AudioPacket.FLAG_END or
        AudioPacket.FLAG_QUESTION or AudioPacket.FLAG_BOOKMARK

    fun decode(raw: ByteArray): MnemoPacket {
        require(raw.size >= ENVELOPE_SIZE) { "Packet is shorter than envelope" }
        require(raw[0] == 'M'.code.toByte() && raw[1] == 'N'.code.toByte()) { "Bad magic" }
        val buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        buffer.position(2)
        val version = buffer.get().toInt() and 0xff
        require(version == VERSION) { "Unsupported protocol version $version" }
        val type = buffer.get().toInt() and 0xff
        val headerLength = buffer.short.toInt() and 0xffff
        val payloadLength = buffer.short.toInt() and 0xffff
        val sessionId = buffer.long
        val sequence = buffer.long
        val expectedCrc = buffer.int.toLong() and 0xffffffffL
        require(raw.size == ENVELOPE_SIZE + headerLength + payloadLength) { "Invalid packet length" }
        val payloadOffset = ENVELOPE_SIZE + headerLength
        val payload = raw.copyOfRange(payloadOffset, raw.size)
        val crc = CRC32().apply { update(payload) }.value
        require(crc == expectedCrc) { "Payload CRC mismatch" }

        if (type != 0x01) {
            require(type and 0x80 != 0) { "Unknown required packet type $type" }
            return UnknownOptionalPacket(type, sessionId, sequence, raw.copyOf())
        }
        require(headerLength == AUDIO_HEADER_SIZE) { "Invalid audio header size" }
        val typeHeader = ByteBuffer.wrap(raw, ENVELOPE_SIZE, headerLength).order(ByteOrder.LITTLE_ENDIAN)
        val uuidBytes = ByteArray(16).also(typeHeader::get)
        val uuidBuffer = ByteBuffer.wrap(uuidBytes).order(ByteOrder.BIG_ENDIAN)
        val chunkId = UUID(uuidBuffer.long, uuidBuffer.long)
        val fragmentIndex = typeHeader.int.toLong() and 0xffffffffL
        val flags = typeHeader.short.toInt() and 0xffff
        val codec = typeHeader.short.toInt() and 0xffff
        val monotonicStartUs = typeHeader.long
        val durationMs = typeHeader.int.toLong() and 0xffffffffL
        val reserved = typeHeader.int
        require(codec == 1) { "Unsupported codec/container $codec" }
        require(reserved == 0) { "Reserved audio header field must be zero" }
        require(sequence >= 0 && monotonicStartUs >= 0) { "Negative sequence or monotonic time" }
        require(payloadLength in 1..MAX_AUDIO_PAYLOAD) { "Invalid audio payload size" }
        require(flags and ALLOWED_AUDIO_FLAGS.inv() == 0) { "Unknown audio flags" }
        require((fragmentIndex == 0L) == (flags and AudioPacket.FLAG_START != 0)) {
            "START flag conflicts with fragment index"
        }
        require((flags and AudioPacket.FLAG_END != 0) == (durationMs > 0)) {
            "END flag conflicts with chunk duration"
        }
        require(
            flags and AudioPacket.FLAG_QUESTION == 0 ||
                flags and AudioPacket.FLAG_BOOKMARK == 0,
        ) {
            "Chunk cannot be both question and bookmark"
        }
        return AudioPacket(
            sessionId,
            sequence,
            chunkId,
            fragmentIndex,
            flags,
            codec,
            monotonicStartUs,
            durationMs,
            payload,
            raw.copyOf(),
        )
    }
}
