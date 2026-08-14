package dev.mnemo.gateway.data

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "frame_receipts",
    primaryKeys = ["sessionId", "sequence"],
    indices = [Index("chunkId"), Index(value = ["chunkId", "fragmentIndex"], unique = true)],
)
data class FrameReceipt(
    val sessionId: Long,
    val sequence: Long,
    val chunkId: String,
    val fragmentIndex: Long,
    val flags: Int,
    val packetPath: String,
    val receivedAtEpochMs: Long,
)

@Entity(tableName = "audio_chunks", indices = [Index("state"), Index("startedAtEpochMs")])
data class LocalAudioChunk(
    @androidx.room.PrimaryKey val id: String,
    val sessionId: Long,
    val firstSequence: Long,
    val finalSequence: Long? = null,
    val lastFragmentIndex: Long? = null,
    val receivedFragments: Int = 0,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long? = null,
    val monotonicStartUs: Long,
    val clockUncertaintyMs: Long = 5000,
    val durationMs: Long? = null,
    val recordingKind: String = "ambient",
    val codec: String = "opus",
    val contentType: String = "audio/ogg; codecs=opus",
    val sampleRate: Int = 16000,
    val channels: Int = 1,
    val contentPath: String? = null,
    val sha256Hex: String? = null,
    val byteSize: Long? = null,
    val state: String = ChunkState.RECEIVING.name,
    val syncAttempts: Int = 0,
    val lastError: String? = null,
    val serverAcceptedAtEpochMs: Long? = null,
    val replyState: String = "NONE",
)

enum class ChunkState {
    RECEIVING,
    READY,
    UPLOADING,
    SYNCED,
    DELETE_PENDING,
    FAILED,
}

enum class SyncMode {
    ALWAYS,
    WIFI_ONLY,
    MANUAL,
}

@Entity(tableName = "ack_cursors")
data class AckCursor(
    @androidx.room.PrimaryKey val sessionId: Long,
    val durableThroughSequence: Long,
    val updatedAtEpochMs: Long,
)

@Entity(tableName = "clock_anchors")
data class ClockAnchorRecord(
    @androidx.room.PrimaryKey val sessionId: Long,
    val monotonicUs: Long,
    val epochMs: Long,
    val uncertaintyMs: Long,
    val observedAtEpochMs: Long,
)
