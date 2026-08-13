package dev.mnemo.gateway.ble

import java.io.ByteArrayOutputStream

/** Minimal canonical CBOR encoder for protocol control messages. */
object CborControl {
    fun ack(durableThrough: Long): ByteArray {
        val output = ByteArrayOutputStream()
        writeTypeValue(output, 5, 4) // map(4)
        writeText(output, "op")
        writeText(output, "ack")
        writeText(output, "request_id")
        writeUnsigned(output, durableThrough)
        writeText(output, "protocol_version")
        writeUnsigned(output, 1)
        writeText(output, "durable_through_sequence")
        writeUnsigned(output, durableThrough)
        return output.toByteArray()
    }

    private fun writeText(output: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeTypeValue(output, 3, bytes.size.toLong())
        output.write(bytes)
    }

    private fun writeUnsigned(output: ByteArrayOutputStream, value: Long) {
        require(value >= 0) { "CBOR control values must be non-negative" }
        writeTypeValue(output, 0, value)
    }

    private fun writeTypeValue(output: ByteArrayOutputStream, major: Int, value: Long) {
        when {
            value < 24 -> output.write((major shl 5) or value.toInt())
            value <= 0xff -> {
                output.write((major shl 5) or 24)
                output.write(value.toInt())
            }
            value <= 0xffff -> {
                output.write((major shl 5) or 25)
                output.write((value shr 8).toInt())
                output.write(value.toInt())
            }
            value <= 0xffffffffL -> {
                output.write((major shl 5) or 26)
                for (shift in 24 downTo 0 step 8) output.write((value shr shift).toInt())
            }
            else -> {
                output.write((major shl 5) or 27)
                for (shift in 56 downTo 0 step 8) output.write((value shr shift).toInt())
            }
        }
    }
}
