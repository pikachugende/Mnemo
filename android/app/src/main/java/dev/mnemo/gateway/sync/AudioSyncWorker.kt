package dev.mnemo.gateway.sync

import android.content.Context
import android.content.Intent
import android.util.Base64
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.core.content.ContextCompat
import dev.mnemo.gateway.MnemoApplication
import dev.mnemo.gateway.data.ChunkState
import dev.mnemo.gateway.data.LocalAudioChunk
import dev.mnemo.gateway.ble.BleConnectionService
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class AudioSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    private val app = appContext as MnemoApplication

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val config = app.preferences.current()
        val token = app.secrets.deviceToken()
        if (!config.isServerConfigured || token.isNullOrBlank()) return@withContext Result.failure()

        var retryNeeded = false
        for (chunk in app.database.chunks().pending(20)) {
            val outcome = runCatching { upload(chunk, config.backendUrl, config.deviceId, token) }
            val error = outcome.exceptionOrNull()
            when {
                error != null -> {
                    app.database.chunks().update(
                        chunk.copy(
                            state = ChunkState.FAILED.name,
                            syncAttempts = chunk.syncAttempts + 1,
                            lastError = "${error::class.simpleName}: ${error.message}".take(1000),
                        ),
                    )
                    retryNeeded = true
                }
                outcome.getOrThrow() -> Unit
                else -> retryNeeded = true
            }
        }
        if (retryNeeded) Result.retry() else Result.success()
    }

    private suspend fun upload(
        chunk: LocalAudioChunk,
        backendUrl: String,
        deviceId: String,
        token: String,
    ): Boolean {
        val path = chunk.contentPath ?: throw IllegalStateException("Ready chunk has no content path")
        val sha256 = chunk.sha256Hex ?: throw IllegalStateException("Ready chunk has no SHA-256")
        val file = File(path)
        require(file.isFile) { "Chunk file is missing" }
        app.database.chunks().update(
            chunk.copy(state = ChunkState.UPLOADING.name, syncAttempts = chunk.syncAttempts + 1),
        )

        val start = chunk.startedAtEpochMs
        val duration = chunk.durationMs ?: maxOf(1L, (chunk.endedAtEpochMs ?: start + 1) - start)
        val metadata = JSONObject()
            .put("device_id", deviceId)
            .put("session_id", chunk.sessionId.toULong().toString())
            .put("first_sequence", chunk.firstSequence)
            .put("final_sequence", chunk.finalSequence ?: chunk.firstSequence)
            .put("started_at", isoUtc(start))
            .put("ended_at", isoUtc(start + duration))
            .put("monotonic_start_us", chunk.monotonicStartUs)
            .put("clock_uncertainty_ms", chunk.clockUncertaintyMs)
            .put("duration_ms", duration)
            .put("codec", chunk.codec)
            .put("sample_rate", chunk.sampleRate)
            .put("channels", chunk.channels)
            .put("recording_kind", chunk.recordingKind)
            .toString()
        val encodedMetadata = Base64.encodeToString(
            metadata.toByteArray(),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        val digest = Base64.encodeToString(hexToBytes(sha256), Base64.NO_WRAP)
        val connection = URL("$backendUrl/v1/ingest/chunks/${chunk.id}").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "PUT"
            connection.connectTimeout = 15_000
            connection.readTimeout = 120_000
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(file.length())
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Content-Type", chunk.contentType)
            connection.setRequestProperty("Idempotency-Key", chunk.id)
            connection.setRequestProperty("Digest", "sha-256=$digest")
            connection.setRequestProperty("X-Mnemo-Metadata", encodedMetadata)
            file.inputStream().use { input ->
                connection.outputStream.use { output -> input.copyTo(output, 64 * 1024) }
            }
            val code = connection.responseCode
            if (code == 200 || code == 201) {
                if (chunk.recordingKind == "question") {
                    val reply = downloadQuestionReply(backendUrl, chunk.id, token)
                    if (reply == null) {
                        app.database.chunks().update(
                            chunk.copy(
                                state = ChunkState.READY.name,
                                replyState = "PENDING",
                                syncAttempts = chunk.syncAttempts + 1,
                                lastError = "Antwort wird noch verarbeitet",
                                serverAcceptedAtEpochMs = System.currentTimeMillis(),
                            ),
                        )
                        return false
                    }
                    app.database.chunks().update(
                        chunk.copy(
                            state = ChunkState.READY.name,
                            replyState = "QUEUED",
                            syncAttempts = chunk.syncAttempts + 1,
                            lastError = null,
                            serverAcceptedAtEpochMs = System.currentTimeMillis(),
                        ),
                    )
                    ContextCompat.startForegroundService(
                        applicationContext,
                        Intent(applicationContext, BleConnectionService::class.java)
                            .setAction(BleConnectionService.ACTION_PLAY_REPLY)
                            .putExtra(BleConnectionService.EXTRA_REPLY_PATH, reply.absolutePath)
                            .putExtra(BleConnectionService.EXTRA_CHUNK_ID, chunk.id),
                    )
                    return true
                }
                check(!file.exists() || file.delete()) { "Lokale Audiodatei konnte nicht gelöscht werden" }
                app.database.chunks().update(
                    chunk.copy(
                        state = ChunkState.SYNCED.name,
                        contentPath = null,
                        syncAttempts = chunk.syncAttempts + 1,
                        lastError = null,
                        serverAcceptedAtEpochMs = System.currentTimeMillis(),
                    ),
                )
                return true
            }
            val message = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(1000)
            if (code == 410) {
                check(!file.exists() || file.delete()) {
                    "Gelöschte lokale Audiodatei konnte nicht entfernt werden"
                }
                app.database.chunks().delete(chunk.id)
                return true
            }
            app.database.chunks().update(
                chunk.copy(
                    state = ChunkState.FAILED.name,
                    syncAttempts = chunk.syncAttempts + 1,
                    lastError = "HTTP $code $message",
                ),
            )
            if (code in 400..499 && code != 408 && code != 429) return true // permanent failure
            return false
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadQuestionReply(
        backendUrl: String,
        chunkId: String,
        token: String,
    ): File? {
        val connection = URL("$backendUrl/v1/questions/$chunkId/reply.wav").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 15_000
            connection.readTimeout = 180_000
            connection.setRequestProperty("Authorization", "Bearer $token")
            return when (val code = connection.responseCode) {
                200 -> {
                    val file = File(applicationContext.cacheDir, "mnemo-reply-$chunkId.wav.part")
                    val final = File(applicationContext.cacheDir, "mnemo-reply-$chunkId.wav")
                    file.outputStream().use { output -> connection.inputStream.use { it.copyTo(output) } }
                    check(file.renameTo(final) || final.exists()) { "Antwortdatei konnte nicht gespeichert werden" }
                    final
                }
                202 -> null
                else -> {
                    val message = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    error("Antwort-Audio HTTP $code: ${message.take(300)}")
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun isoUtc(epochMs: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(epochMs))
    }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length == 64)
        return ByteArray(hex.length / 2) { index ->
            hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}
