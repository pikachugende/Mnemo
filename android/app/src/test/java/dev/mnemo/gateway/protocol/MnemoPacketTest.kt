package dev.mnemo.gateway.protocol

import dev.mnemo.gateway.ble.CborControl
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MnemoPacketTest {
    @Test
    fun decodesValidatedAudioEnvelope() {
        val id = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val payload = byteArrayOf(9, 8, 7)
        val raw = ByteBuffer.allocate(28 + 40 + payload.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('M'.code.toByte())
            put('N'.code.toByte())
            put(1)
            put(1)
            putShort(40)
            putShort(payload.size.toShort())
            putLong(11)
            putLong(12)
            putInt(CRC32().apply { update(payload) }.value.toInt())
            order(ByteOrder.BIG_ENDIAN)
            putLong(id.mostSignificantBits)
            putLong(id.leastSignificantBits)
            order(ByteOrder.LITTLE_ENDIAN)
            putInt(0)
            putShort((AudioPacket.FLAG_START or AudioPacket.FLAG_END).toShort())
            putShort(1)
            putLong(99)
            putInt(5000)
            putInt(0)
            put(payload)
        }.array()

        val packet = MnemoPacketCodec.decode(raw) as AudioPacket
        assertEquals(id, packet.chunkId)
        assertEquals(12, packet.sequence)
        assertTrue(packet.startsChunk)
        assertTrue(packet.endsChunk)
        assertArrayEquals(payload, packet.payload)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsCrcMismatch() {
        val raw = ByteArray(68).also {
            it[0] = 'M'.code.toByte(); it[1] = 'N'.code.toByte(); it[2] = 1; it[3] = 1
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(4, 40); putShort(6, 0)
            }
        }
        MnemoPacketCodec.decode(raw)
    }

    @Test
    fun ackIsCanonicalCborAndContainsDurableKey() {
        val encoded = CborControl.ack(42)
        assertTrue(String(encoded, Charsets.ISO_8859_1).contains("durable_through_sequence"))
        assertEquals(0xa4.toByte(), encoded.first())
    }

    @Test
    fun ackNeverSkipsAMissingSequence() {
        assertEquals(12, AckMath.highestContiguous(9, listOf(10, 11, 12, 14)))
        assertEquals(9, AckMath.highestContiguous(9, listOf(11, 12)))
        assertEquals(12, AckMath.highestContiguous(9, listOf(8, 9, 10, 11, 12)))
    }
}
