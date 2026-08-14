package dev.mnemo.gateway.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PcmWavWriterTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun finalizesCanonicalLittleEndianPcm16Wav() {
        val part = temporary.newFile("capture.wav.part")
        val samples = ShortArray(1600) { index ->
            when (index % 3) {
                0 -> 0
                1 -> Short.MAX_VALUE
                else -> Short.MIN_VALUE
            }
        }
        val result = PcmWavWriter(part, sampleRate = 16_000).run {
            write(samples, samples.size)
            finish()
        }

        val bytes = part.readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 8, header.getInt(4))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals(1, header.getShort(20).toInt())
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(16_000, header.getInt(24))
        assertEquals(32_000, header.getInt(28))
        assertEquals(16, header.getShort(34).toInt())
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        assertEquals(samples.size * 2, header.getInt(40))
        assertEquals(100, result.durationMs)
        assertEquals(PcmWavWriter.WAV_HEADER_BYTES + samples.size * 2, bytes.size)
    }

    @Test
    fun abortDeletesIncompletePartFile() {
        val part = temporary.newFile("discard.wav.part")
        val writer = PcmWavWriter(part, sampleRate = 16_000)
        writer.write(shortArrayOf(1, 2, 3), 3)
        assertTrue(part.exists())

        writer.abort()

        assertFalse(part.exists())
    }

    @Test
    fun abortReportsWhenSensitivePartCannotBeDeleted() {
        val part = temporary.newFile("blocked.wav.part")
        val writer = PcmWavWriter(part, sampleRate = 16_000)
        writer.write(shortArrayOf(1, 2), 2)

        // The first abort releases the capture handle and removes the part file. Windows refuses to
        // delete a file that is still open, so the undeletable path has to be staged afterwards
        // rather than by swapping the file while the writer still holds it.
        writer.abort()
        assertFalse(part.exists())
        assertTrue(part.mkdir())
        assertTrue(part.resolve("kept").createNewFile())

        try {
            writer.abort()
            fail("Expected discard failure")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("Cannot delete"))
        }
    }
}
