package dev.mnemo.gateway.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.mnemo.gateway.audio.PcmWavWriter
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneRecordingRecoveryTest {
    @Test
    fun journaledFinalizedPartIsQueuedWithOriginalMetadata() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val store = PhoneRecordingStore(context, database)
        val chunkId = UUID.randomUUID().toString()
        val part = store.partFile(chunkId)
        val root = checkNotNull(part.parentFile)
        val journal = File(root, chunkId + PhoneRecordingCommitJournal.SUFFIX)
        val final = File(root, "$chunkId.wav")
        try {
            val wav = PcmWavWriter(part, sampleRate = 16_000).run {
                write(ShortArray(16_000) { 42 }, 16_000)
                finish()
            }
            val record = PhoneRecordingCommitRecord(
                chunkId = chunkId,
                sessionId = -99,
                startedAtEpochMs = 1_700_000_000_000,
                monotonicStartUs = 123_000,
                durationMs = wav.durationMs,
                sampleRate = wav.sampleRate,
                channels = wav.channels,
                sha256Hex = sha256(part),
                byteSize = part.length(),
            )
            PhoneRecordingCommitJournal.write(root, record)

            store.recoverPendingCommits()

            val recovered = database.chunks().get(chunkId)
            assertNotNull(recovered)
            assertEquals(-99, recovered?.sessionId)
            assertEquals("wav", recovered?.codec)
            assertEquals("audio/wav", recovered?.contentType)
            assertEquals(ChunkState.READY.name, recovered?.state)
            assertEquals(final.absolutePath, recovered?.contentPath)
            assertTrue(final.isFile)
            assertFalse(part.exists())
            assertFalse(journal.exists())
        } finally {
            database.close()
            part.delete()
            final.delete()
            journal.delete()
            File(root, chunkId + PhoneRecordingCommitJournal.TEMP_SUFFIX).delete()
        }
    }

    @Test
    fun interruptedUploadingRowIsSelectedForIdempotentRetry() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val chunk = LocalAudioChunk(
                id = UUID.randomUUID().toString(),
                sessionId = 1,
                firstSequence = 0,
                startedAtEpochMs = 1,
                monotonicStartUs = 1,
                state = ChunkState.UPLOADING.name,
            )
            database.chunks().insert(chunk)

            assertEquals(listOf(chunk.id), database.chunks().pending().map(LocalAudioChunk::id))
        } finally {
            database.close()
        }
    }

    @Test
    fun staleJournalAfterBackgroundCleanupDoesNotBlockRecovery() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val store = PhoneRecordingStore(context, database)
        val chunkId = UUID.randomUUID().toString()
        val part = store.partFile(chunkId)
        val root = checkNotNull(part.parentFile)
        val journal = File(root, chunkId + PhoneRecordingCommitJournal.SUFFIX)
        try {
            val wav = PcmWavWriter(part, sampleRate = 16_000).run {
                write(ShortArray(1_600) { 21 }, 1_600)
                finish()
            }
            PhoneRecordingCommitJournal.write(
                root,
                PhoneRecordingCommitRecord(
                    chunkId = chunkId,
                    sessionId = 7,
                    startedAtEpochMs = 1_700_000_000_000,
                    monotonicStartUs = 456_000,
                    durationMs = wav.durationMs,
                    sampleRate = wav.sampleRate,
                    channels = wav.channels,
                    sha256Hex = sha256(part),
                    byteSize = part.length(),
                ),
            )
            assertTrue(part.delete())

            store.recoverPendingCommits()

            assertFalse(journal.exists())
            assertNull(database.chunks().get(chunkId))
        } finally {
            database.close()
            part.delete()
            journal.delete()
            File(root, chunkId + PhoneRecordingCommitJournal.TEMP_SUFFIX).delete()
        }
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes())
        .joinToString("") { "%02x".format(it) }
}
