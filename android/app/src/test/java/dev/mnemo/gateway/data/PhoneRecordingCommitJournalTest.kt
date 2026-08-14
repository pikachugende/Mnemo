package dev.mnemo.gateway.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhoneRecordingCommitJournalTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun roundTripsDurableCommitMetadata() {
        val root = temporary.newFolder("phone")
        val record = PhoneRecordingCommitRecord(
            chunkId = "10000000-0000-0000-0000-000000000001",
            sessionId = -4,
            startedAtEpochMs = 1_700_000_000_000,
            monotonicStartUs = 99,
            durationMs = 1_250,
            sampleRate = 16_000,
            channels = 1,
            sha256Hex = "ab".repeat(32),
            byteSize = 40_044,
        )

        val file = PhoneRecordingCommitJournal.write(root, record)

        assertEquals(record, PhoneRecordingCommitJournal.read(file))
        assertTrue(file.isFile)
        assertFalse(root.resolve(record.chunkId + PhoneRecordingCommitJournal.TEMP_SUFFIX).exists())
    }
}
