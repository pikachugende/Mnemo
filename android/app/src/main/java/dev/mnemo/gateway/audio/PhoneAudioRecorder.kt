package dev.mnemo.gateway.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.mnemo.gateway.data.AppDatabase
import dev.mnemo.gateway.data.PhoneRecordingStore
import java.io.Closeable
import java.security.SecureRandom
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class PhoneRecordingError {
    PERMISSION_REQUIRED,
    MICROPHONE_UNAVAILABLE,
    UNSUPPORTED_FORMAT,
    CAPTURE_FAILED,
    CAPTURE_TOO_SHORT,
    STORAGE_FAILED,
}

sealed interface PhoneRecordingState {
    data object Idle : PhoneRecordingState
    data object Starting : PhoneRecordingState

    data class Recording(
        val startedAtEpochMs: Long,
        val elapsedMs: Long,
        val peakAmplitude: Float,
        val maximumDurationMs: Long,
    ) : PhoneRecordingState

    data object Saving : PhoneRecordingState

    data class Saved(
        val chunkId: String,
        val durationMs: Long,
    ) : PhoneRecordingState

    data class Error(
        val reason: PhoneRecordingError,
        val detail: String,
    ) : PhoneRecordingState
}

enum class PhoneRecordingStartResult {
    STARTED,
    ALREADY_ACTIVE,
    PERMISSION_REQUIRED,
    MICROPHONE_UNAVAILABLE,
    UNSUPPORTED_FORMAT,
    CLOSED,
    FAILED,
    STOPPED_BEFORE_CAPTURE,
}

/**
 * Explicit, foreground-only phone microphone capture.
 *
 * This class never starts itself, registers a boot receiver, or owns a foreground service. The
 * UI/lifecycle owner must call [stopAndSave] when its visible activity stops, or [discard] when the
 * user cancels. A SAVE request is terminal: [discard] and [close] cannot downgrade it, and durable
 * saving is allowed to finish so an acknowledged local recording is never corrupted.
 */
class PhoneAudioRecorder(
    context: Context,
    database: AppDatabase,
    private val maximumDurationMs: Long = MAXIMUM_DURATION_MS,
) : Closeable {
    private val appContext = context.applicationContext
    private val store = PhoneRecordingStore(appContext, database)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startMutex = Mutex()
    private val lifecycleLock = Any()
    private val pendingStop = RecordingStopSignal()
    private val _state = MutableStateFlow<PhoneRecordingState>(PhoneRecordingState.Idle)
    val state: StateFlow<PhoneRecordingState> = _state.asStateFlow()

    @Volatile private var active: CaptureSession? = null
    @Volatile private var closed = false
    @Volatile private var starting = false
    private val recovery = scope.async { store.recoverPendingCommits() }

    init {
        require(maximumDurationMs in 1..MAXIMUM_DURATION_MS)
    }

    suspend fun start(): PhoneRecordingStartResult = startMutex.withLock {
        synchronized(lifecycleLock) {
            if (closed) return@withLock PhoneRecordingStartResult.CLOSED
            if (active != null || starting) return@withLock PhoneRecordingStartResult.ALREADY_ACTIVE
            pendingStop.clear()
            starting = true
        }
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            _state.value = PhoneRecordingState.Error(
                PhoneRecordingError.PERMISSION_REQUIRED,
                "Microphone permission has not been granted",
            )
            finishStarting()
            return@withLock PhoneRecordingStartResult.PERMISSION_REQUIRED
        }
        if (!appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) {
            _state.value = PhoneRecordingState.Error(
                PhoneRecordingError.MICROPHONE_UNAVAILABLE,
                "This device does not report a microphone",
            )
            finishStarting()
            return@withLock PhoneRecordingStartResult.MICROPHONE_UNAVAILABLE
        }

        _state.value = PhoneRecordingState.Starting
        try {
            recovery.await()
        } catch (error: Throwable) {
            _state.value = PhoneRecordingState.Error(
                PhoneRecordingError.STORAGE_FAILED,
                error.safeDetail(),
            )
            finishStarting()
            return@withLock PhoneRecordingStartResult.FAILED
        }
        if (shouldStopBeforePreparing()) {
            finishStarting(idle = true)
            return@withLock PhoneRecordingStartResult.STOPPED_BEFORE_CAPTURE
        }
        val session = try {
            withContext(Dispatchers.IO) { prepareSession() }
        } catch (error: UnsupportedAudioFormatException) {
            _state.value = PhoneRecordingState.Error(
                PhoneRecordingError.UNSUPPORTED_FORMAT,
                error.message ?: "No supported PCM16 microphone format",
            )
            finishStarting()
            return@withLock PhoneRecordingStartResult.UNSUPPORTED_FORMAT
        } catch (error: Throwable) {
            _state.value = PhoneRecordingState.Error(
                PhoneRecordingError.CAPTURE_FAILED,
                error.safeDetail(),
            )
            finishStarting()
            return@withLock PhoneRecordingStartResult.FAILED
        }

        var stoppedBeforeCapture = false
        val activationError = runCatching {
            synchronized(lifecycleLock) {
                if (closed) pendingStop.request(RecordingStopMode.DISCARD)
                val requested = pendingStop.current()
                if (requested != null) {
                    stoppedBeforeCapture = true
                    starting = false
                } else {
                    session.recorder.startRecording()
                    check(session.recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        "Microphone did not enter recording state"
                    }
                    active = session
                    starting = false
                }
            }
        }.exceptionOrNull()
        if (activationError != null || stoppedBeforeCapture) {
            stopAndRelease(session.recorder)
            val cleanupError = runCatching { session.writer.abort() }.exceptionOrNull()
            if (cleanupError != null) {
                _state.value = PhoneRecordingState.Error(
                    PhoneRecordingError.STORAGE_FAILED,
                    cleanupError.safeDetail(),
                )
            } else if (activationError != null) {
                _state.value = PhoneRecordingState.Error(
                    PhoneRecordingError.CAPTURE_FAILED,
                    activationError.safeDetail(),
                )
            } else {
                _state.value = PhoneRecordingState.Idle
            }
            cancelScopeIfClosedAndInactive()
            return@withLock if (closed) {
                PhoneRecordingStartResult.CLOSED
            } else if (activationError != null) {
                PhoneRecordingStartResult.FAILED
            } else {
                PhoneRecordingStartResult.STOPPED_BEFORE_CAPTURE
            }
        }
        _state.value = PhoneRecordingState.Recording(
            session.startedAtEpochMs,
            elapsedMs = 0,
            peakAmplitude = 0f,
            maximumDurationMs = maximumDurationMs,
        )
        scope.launch { capture(session) }
        PhoneRecordingStartResult.STARTED
    }

    /** Requests that the current foreground capture stop, finalize, and enter the durable queue. */
    fun stopAndSave(): Boolean = requestStop(RecordingStopMode.SAVE)

    /** Requests deletion of the temporary capture before it enters the durable queue. */
    fun discard(): Boolean = requestStop(RecordingStopMode.DISCARD)

    fun clearResult() {
        if (active == null && (_state.value is PhoneRecordingState.Saved ||
                _state.value is PhoneRecordingState.Error)
        ) {
            _state.value = PhoneRecordingState.Idle
        }
    }

    override fun close() {
        var session: CaptureSession? = null
        var cancelImmediately = false
        synchronized(lifecycleLock) {
            closed = true
            session = active
            if (session != null) {
                session.stopSignal.request(RecordingStopMode.DISCARD)
            } else if (starting) {
                pendingStop.request(RecordingStopMode.DISCARD)
            } else {
                cancelImmediately = true
            }
        }
        session?.let(::stopRecorder)
        if (cancelImmediately) {
            scope.cancel()
        }
    }

    private fun requestStop(mode: RecordingStopMode): Boolean {
        var session: CaptureSession? = null
        val accepted = synchronized(lifecycleLock) {
            session = active
            when {
                session != null -> session.stopSignal.request(mode)
                starting -> pendingStop.request(mode)
                else -> false
            }
        }
        if (accepted) session?.let(::stopRecorder)
        return accepted
    }

    private suspend fun capture(session: CaptureSession) {
        var saving = false
        var finalized = false
        var framesWritten = 0L
        val maximumFrames = session.sampleRate * maximumDurationMs / 1000L
        val buffer = ShortArray(session.readBufferSamples)
        try {
            while (currentCoroutineContext().isActive && session.stopSignal.current() == null &&
                framesWritten < maximumFrames
            ) {
                val remainingSamples = ((maximumFrames - framesWritten) * CHANNELS)
                    .coerceAtMost(buffer.size.toLong())
                    .toInt()
                val read = try {
                    session.recorder.read(buffer, 0, remainingSamples, AudioRecord.READ_BLOCKING)
                } catch (error: IllegalStateException) {
                    if (session.stopSignal.current() != null) break else throw error
                }
                if (read < 0) {
                    if (session.stopSignal.current() != null) break
                    error("AudioRecord read failed with code $read")
                }
                if (read == 0) {
                    delay(10)
                    continue
                }
                session.writer.write(buffer, read)
                framesWritten += read / CHANNELS
                val peak = (0 until read).maxOf { abs(buffer[it].toInt()) } / 32768f
                _state.value = PhoneRecordingState.Recording(
                    startedAtEpochMs = session.startedAtEpochMs,
                    elapsedMs = framesWritten * 1000L / session.sampleRate,
                    peakAmplitude = peak.coerceIn(0f, 1f),
                    maximumDurationMs = maximumDurationMs,
                )
            }
            if (framesWritten >= maximumFrames) {
                session.stopSignal.request(RecordingStopMode.SAVE)
            }
            stopAndRelease(session.recorder)
            when (session.stopSignal.current() ?: RecordingStopMode.DISCARD) {
                RecordingStopMode.DISCARD -> {
                    session.writer.abort()
                    _state.value = PhoneRecordingState.Idle
                }
                RecordingStopMode.SAVE -> {
                    if (framesWritten == 0L) {
                        session.writer.abort()
                        _state.value = PhoneRecordingState.Error(
                            PhoneRecordingError.CAPTURE_TOO_SHORT,
                            "Recording contains no audio frames",
                        )
                        return
                    }
                    saving = true
                    _state.value = PhoneRecordingState.Saving
                    val wav = session.writer.finish()
                    finalized = true
                    val chunk = store.commit(
                        chunkId = session.chunkId,
                        sessionId = session.sessionId,
                        startedAtEpochMs = session.startedAtEpochMs,
                        monotonicStartUs = session.monotonicStartUs,
                        wav = wav,
                    )
                    _state.value = PhoneRecordingState.Saved(
                        chunkId = chunk.id,
                        durationMs = checkNotNull(chunk.durationMs),
                    )
                }
            }
        } catch (error: CancellationException) {
            val cleanupError = if (finalized) {
                null
            } else {
                runCatching { session.writer.abort() }.exceptionOrNull()
            }
            _state.value = if (cleanupError == null) {
                PhoneRecordingState.Idle
            } else {
                PhoneRecordingState.Error(PhoneRecordingError.STORAGE_FAILED, cleanupError.safeDetail())
            }
            throw error
        } catch (error: Throwable) {
            val cleanupError = if (finalized) {
                null
            } else {
                runCatching { session.writer.abort() }.exceptionOrNull()
            }
            val reported = cleanupError ?: error
            _state.value = PhoneRecordingState.Error(
                if (saving || cleanupError != null || error is RecordingFileCleanupException) {
                    PhoneRecordingError.STORAGE_FAILED
                } else {
                    PhoneRecordingError.CAPTURE_FAILED
                },
                reported.safeDetail(),
            )
        } finally {
            stopAndRelease(session.recorder)
            val shouldCancel = synchronized(lifecycleLock) {
                if (active === session) active = null
                closed
            }
            if (shouldCancel) scope.cancel()
        }
    }

    @SuppressLint("MissingPermission")
    private fun prepareSession(): CaptureSession {
        val configured = createAudioRecord()
        val chunkId = UUID.randomUUID().toString()
        val writer = PcmWavWriter(store.partFile(chunkId), configured.sampleRate, CHANNELS)
        try {
            val startedAtEpochMs = System.currentTimeMillis()
            val monotonicStartUs = SystemClock.elapsedRealtimeNanos() / 1000L
            return CaptureSession(
                chunkId = chunkId,
                sessionId = SESSION_RANDOM.nextLong(),
                startedAtEpochMs = startedAtEpochMs,
                monotonicStartUs = monotonicStartUs,
                sampleRate = configured.sampleRate,
                readBufferSamples = configured.readBufferSamples,
                recorder = configured.recorder,
                writer = writer,
            )
        } catch (error: Throwable) {
            val cleanupError = runCatching { writer.abort() }.exceptionOrNull()
            runCatching { configured.recorder.release() }
            if (cleanupError != null) {
                cleanupError.addSuppressed(error)
                throw cleanupError
            }
            throw error
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): ConfiguredAudioRecord {
        for (sampleRate in SAMPLE_RATES) {
            val minimumBytes = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minimumBytes <= 0) continue
            for (source in AUDIO_SOURCES) {
                val recorder = runCatching {
                    AudioRecord.Builder()
                        .setAudioSource(source)
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                                .build(),
                        )
                        .setBufferSizeInBytes(maxOf(minimumBytes * 2, sampleRate / 5 * 2))
                        .build()
                }.getOrNull() ?: continue
                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    return ConfiguredAudioRecord(
                        recorder = recorder,
                        sampleRate = recorder.sampleRate,
                        readBufferSamples = maxOf(minimumBytes / 2, sampleRate / 10),
                    )
                }
                recorder.release()
            }
        }
        throw UnsupportedAudioFormatException("No 16 kHz or 48 kHz mono PCM16 input is available")
    }

    private fun stopAndRelease(recorder: AudioRecord) {
        runCatching {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        }
        runCatching { recorder.release() }
    }

    private fun stopRecorder(session: CaptureSession) {
        runCatching {
            if (session.recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                session.recorder.stop()
            }
        }
    }

    private fun shouldStopBeforePreparing(): Boolean = synchronized(lifecycleLock) {
        if (closed) pendingStop.request(RecordingStopMode.DISCARD)
        pendingStop.current() != null
    }

    private fun finishStarting(idle: Boolean = false) {
        synchronized(lifecycleLock) { starting = false }
        if (idle) _state.value = PhoneRecordingState.Idle
        cancelScopeIfClosedAndInactive()
    }

    private fun cancelScopeIfClosedAndInactive() {
        val shouldCancel = synchronized(lifecycleLock) { closed && !starting && active == null }
        if (shouldCancel) scope.cancel()
    }

    private fun Throwable.safeDetail(): String =
        listOfNotNull(this::class.simpleName, message?.take(240)).joinToString(": ")

    private data class ConfiguredAudioRecord(
        val recorder: AudioRecord,
        val sampleRate: Int,
        val readBufferSamples: Int,
    )

    private data class CaptureSession(
        val chunkId: String,
        val sessionId: Long,
        val startedAtEpochMs: Long,
        val monotonicStartUs: Long,
        val sampleRate: Int,
        val readBufferSamples: Int,
        val recorder: AudioRecord,
        val writer: PcmWavWriter,
        val stopSignal: RecordingStopSignal = RecordingStopSignal(),
    )

    private class UnsupportedAudioFormatException(message: String) : RuntimeException(message)

    private companion object {
        const val CHANNELS = 1
        const val MAXIMUM_DURATION_MS = 60_000L
        val SAMPLE_RATES = intArrayOf(16_000, 48_000)
        val AUDIO_SOURCES = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        val SESSION_RANDOM = SecureRandom()
    }
}
