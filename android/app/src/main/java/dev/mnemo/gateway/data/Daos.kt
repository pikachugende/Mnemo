package dev.mnemo.gateway.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface FrameDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(receipt: FrameReceipt): Long

    @Query("SELECT sequence FROM frame_receipts WHERE sessionId = :sessionId ORDER BY sequence")
    suspend fun orderedSequences(sessionId: Long): List<Long>

    @Query("SELECT sequence FROM frame_receipts WHERE sessionId = :sessionId AND sequence > :after ORDER BY sequence")
    suspend fun orderedSequencesAfter(sessionId: Long, after: Long): List<Long>

    @Query("SELECT * FROM frame_receipts WHERE chunkId = :chunkId ORDER BY fragmentIndex")
    suspend fun forChunk(chunkId: String): List<FrameReceipt>

    @Query("SELECT COUNT(*) FROM frame_receipts WHERE chunkId = :chunkId")
    suspend fun countForChunk(chunkId: String): Int

    @Query("DELETE FROM frame_receipts WHERE chunkId = :chunkId")
    suspend fun deleteForChunk(chunkId: String)
}

@Dao
interface AckDao {
    @Query("SELECT * FROM ack_cursors WHERE sessionId = :sessionId")
    suspend fun get(sessionId: Long): AckCursor?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(cursor: AckCursor)
}

@Dao
interface ClockAnchorDao {
    @Query("SELECT * FROM clock_anchors WHERE sessionId = :sessionId")
    suspend fun get(sessionId: Long): ClockAnchorRecord?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(anchor: ClockAnchorRecord)
}

@Dao
interface ChunkDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(chunk: LocalAudioChunk): Long

    @Update
    suspend fun update(chunk: LocalAudioChunk)

    @Query("SELECT * FROM audio_chunks WHERE id = :id")
    suspend fun get(id: String): LocalAudioChunk?

    @Query("DELETE FROM audio_chunks WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM audio_chunks ORDER BY startedAtEpochMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<LocalAudioChunk>>

    @Query(
        "SELECT * FROM audio_chunks WHERE state IN ('READY', 'FAILED', 'UPLOADING') " +
            "ORDER BY startedAtEpochMs LIMIT :limit",
    )
    suspend fun pending(limit: Int = 20): List<LocalAudioChunk>

    @Query(
        "SELECT * FROM audio_chunks WHERE state = 'DELETE_PENDING' OR " +
            "(state = 'SYNCED' AND contentPath IS NOT NULL) ORDER BY startedAtEpochMs LIMIT :limit",
    )
    suspend fun localCleanupCandidates(limit: Int = 20): List<LocalAudioChunk>

    @Query(
        "UPDATE audio_chunks SET state = 'FAILED', syncAttempts = :attempts, lastError = :error " +
            "WHERE id = :id AND state NOT IN ('SYNCED', 'DELETE_PENDING')",
    )
    suspend fun markFailedUnlessTerminal(id: String, attempts: Int, error: String): Int

    @Query("SELECT COUNT(*) FROM audio_chunks WHERE state IN ('READY', 'FAILED', 'UPLOADING')")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM audio_chunks WHERE state = 'SYNCED'")
    fun observeSyncedCount(): Flow<Int>
}
