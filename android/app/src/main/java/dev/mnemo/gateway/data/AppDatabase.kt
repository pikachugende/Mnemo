package dev.mnemo.gateway.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        FrameReceipt::class,
        LocalAudioChunk::class,
        AckCursor::class,
        ClockAnchorRecord::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun frames(): FrameDao
    abstract fun chunks(): ChunkDao
    abstract fun acks(): AckDao
    abstract fun clockAnchors(): ClockAnchorDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE audio_chunks ADD COLUMN clockUncertaintyMs INTEGER NOT NULL DEFAULT 5000",
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS clock_anchors (
                        sessionId INTEGER NOT NULL,
                        monotonicUs INTEGER NOT NULL,
                        epochMs INTEGER NOT NULL,
                        uncertaintyMs INTEGER NOT NULL,
                        observedAtEpochMs INTEGER NOT NULL,
                        PRIMARY KEY(sessionId)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE audio_chunks ADD COLUMN codec TEXT NOT NULL DEFAULT 'opus'",
                )
                db.execSQL(
                    "ALTER TABLE audio_chunks ADD COLUMN contentType TEXT NOT NULL " +
                        "DEFAULT 'audio/ogg; codecs=opus'",
                )
                db.execSQL(
                    "ALTER TABLE audio_chunks ADD COLUMN sampleRate INTEGER NOT NULL DEFAULT 16000",
                )
                db.execSQL(
                    "ALTER TABLE audio_chunks ADD COLUMN channels INTEGER NOT NULL DEFAULT 1",
                )
            }
        }
    }
}
