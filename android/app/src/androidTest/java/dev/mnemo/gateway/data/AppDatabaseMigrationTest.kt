package dev.mnemo.gateway.data

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {
    @Test
    fun migrationThreeToFourPreservesPendingOpusChunk() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.deleteDatabase(TEST_DATABASE)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(TEST_DATABASE)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(3) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(VERSION_THREE_CHUNK_TABLE)
                        }

                        override fun onUpgrade(
                            db: SupportSQLiteDatabase,
                            oldVersion: Int,
                            newVersion: Int,
                        ) {
                            error("Unexpected automatic upgrade from $oldVersion to $newVersion")
                        }
                    },
                )
                .build(),
        )
        try {
            val database = helper.writableDatabase
            database.execSQL(
                """
                INSERT INTO audio_chunks (
                    id, sessionId, firstSequence, finalSequence, lastFragmentIndex,
                    receivedFragments, startedAtEpochMs, endedAtEpochMs, monotonicStartUs,
                    clockUncertaintyMs, durationMs, recordingKind, contentPath, sha256Hex,
                    byteSize, state, syncAttempts, lastError, serverAcceptedAtEpochMs, replyState
                ) VALUES (
                    '10000000-0000-0000-0000-000000000001', 5, 10, 12, 2,
                    3, 1000, 6000, 100, 5000, 5000, 'ambient', '/private/chunk.ogg',
                    '${"a".repeat(64)}', 1234, 'READY', 0, NULL, NULL, 'NONE'
                )
                """.trimIndent(),
            )
            AppDatabase.MIGRATION_3_4.migrate(database)
            database.query(
                "SELECT state, contentPath, codec, contentType, sampleRate, channels " +
                    "FROM audio_chunks",
            ).use { cursor ->
                check(cursor.moveToFirst())
                assertEquals("READY", cursor.getString(0))
                assertEquals("/private/chunk.ogg", cursor.getString(1))
                assertEquals("opus", cursor.getString(2))
                assertEquals("audio/ogg; codecs=opus", cursor.getString(3))
                assertEquals(16_000, cursor.getInt(4))
                assertEquals(1, cursor.getInt(5))
            }
        } finally {
            helper.close()
            context.deleteDatabase(TEST_DATABASE)
        }
    }

    private companion object {
        const val TEST_DATABASE = "phone-recording-migration"
        val VERSION_THREE_CHUNK_TABLE =
            """
            CREATE TABLE audio_chunks (
                id TEXT NOT NULL PRIMARY KEY,
                sessionId INTEGER NOT NULL,
                firstSequence INTEGER NOT NULL,
                finalSequence INTEGER,
                lastFragmentIndex INTEGER,
                receivedFragments INTEGER NOT NULL,
                startedAtEpochMs INTEGER NOT NULL,
                endedAtEpochMs INTEGER,
                monotonicStartUs INTEGER NOT NULL,
                clockUncertaintyMs INTEGER NOT NULL,
                durationMs INTEGER,
                recordingKind TEXT NOT NULL,
                contentPath TEXT,
                sha256Hex TEXT,
                byteSize INTEGER,
                state TEXT NOT NULL,
                syncAttempts INTEGER NOT NULL,
                lastError TEXT,
                serverAcceptedAtEpochMs INTEGER,
                replyState TEXT NOT NULL
            )
            """.trimIndent()
    }
}
