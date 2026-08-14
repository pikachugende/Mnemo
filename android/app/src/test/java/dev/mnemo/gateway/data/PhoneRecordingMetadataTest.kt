package dev.mnemo.gateway.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PhoneRecordingMetadataTest {
    @Test
    fun createsAmbientWavChunkReadyForExistingQueue() {
        val chunk = phoneRecordingChunk(
            id = "10000000-0000-0000-0000-000000000001",
            sessionId = -17,
            startedAtEpochMs = 1_000_000,
            monotonicStartUs = 42_000,
            durationMs = 12_345,
            sampleRate = 48_000,
            channels = 1,
            contentPath = "/private/audio.wav",
            sha256Hex = "a".repeat(64),
            byteSize = 1_234,
        )

        assertEquals("ambient", chunk.recordingKind)
        assertEquals("wav", chunk.codec)
        assertEquals("audio/wav", chunk.contentType)
        assertEquals(48_000, chunk.sampleRate)
        assertEquals(1, chunk.channels)
        assertEquals(ChunkState.READY.name, chunk.state)
        assertEquals(0L, chunk.firstSequence)
        assertEquals(0L, chunk.finalSequence)
        assertEquals(1_012_345L, chunk.endedAtEpochMs)
        assertNotEquals(0L, chunk.sessionId)
    }
}
