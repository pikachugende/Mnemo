package dev.mnemo.gateway

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.mnemo.gateway.audio.PhoneAudioRecorder
import dev.mnemo.gateway.audio.PhoneRecordingError
import dev.mnemo.gateway.audio.PhoneRecordingState
import dev.mnemo.gateway.ble.BleConnectionService
import dev.mnemo.gateway.ble.ConnectionStatusStore
import dev.mnemo.gateway.data.BackendMemoryClient
import dev.mnemo.gateway.data.BackendConnectionVerifier
import dev.mnemo.gateway.data.BackendVerificationResult
import dev.mnemo.gateway.data.GatewayConfig
import dev.mnemo.gateway.data.DurableFrameStore
import dev.mnemo.gateway.data.AudioSource
import dev.mnemo.gateway.data.RemoteEvent
import dev.mnemo.gateway.data.RemoteSummary
import dev.mnemo.gateway.data.RemoteTask
import dev.mnemo.gateway.reminders.ReminderScheduler
import dev.mnemo.gateway.sync.SyncScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import dev.mnemo.gateway.ui.chat.ChatUiState
import dev.mnemo.gateway.ui.recording.PhoneRecordingUiState
import dev.mnemo.gateway.ui.recording.PhoneRecordingRecovery
import dev.mnemo.gateway.ui.recording.blocksSetupRestart
import dev.mnemo.gateway.ui.setup.BackendVerificationState
import dev.mnemo.gateway.ui.setup.SetupDraft
import dev.mnemo.gateway.ui.setup.SetupGate
import dev.mnemo.gateway.ui.setup.SetupUiState
import dev.mnemo.gateway.ui.setup.afterSuccessfulPersistence
import dev.mnemo.gateway.ui.setup.validateSetupStep

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MnemoApplication
    private val memory = BackendMemoryClient(app.preferences, app.secrets)
    private val durableStore = DurableFrameStore(app, app.database)
    private val backendVerifier = BackendConnectionVerifier()
    private val phoneRecorder = PhoneAudioRecorder(app, app.database)
    @Volatile private var phoneRecordingForeground = false

    val config = app.preferences.config.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        GatewayConfig(),
    )
    val connection = ConnectionStatusStore.status
    val pending = app.database.chunks().observePendingCount().stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000), 0,
    )
    val synced = app.database.chunks().observeSyncedCount().stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5_000), 0,
    )

    private val _setupGate = MutableStateFlow(SetupGate.LOADING)
    val setupGate: StateFlow<SetupGate> = _setupGate.asStateFlow()
    private val _setupUiState = MutableStateFlow(SetupUiState())
    val setupUiState: StateFlow<SetupUiState> = _setupUiState.asStateFlow()

    private val _events = MutableStateFlow<List<RemoteEvent>>(emptyList())
    val events: StateFlow<List<RemoteEvent>> = _events.asStateFlow()
    private val _chat = MutableStateFlow(ChatUiState())
    val chat: StateFlow<ChatUiState> = _chat.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    private val _tasks = MutableStateFlow<List<RemoteTask>>(emptyList())
    val tasks: StateFlow<List<RemoteTask>> = _tasks.asStateFlow()
    private val _summary = MutableStateFlow<RemoteSummary?>(null)
    val summary: StateFlow<RemoteSummary?> = _summary.asStateFlow()
    private val _phoneRecording = MutableStateFlow<PhoneRecordingUiState>(PhoneRecordingUiState.Idle)
    val phoneRecording: StateFlow<PhoneRecordingUiState> = _phoneRecording.asStateFlow()

    init {
        loadSetupGate()
        viewModelScope.launch {
            phoneRecorder.state.collectLatest { state ->
                _phoneRecording.value = state.toUiState()
            }
        }
    }

    private fun loadSetupGate(forceSetup: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val config = app.preferences.current()
            val setup = app.preferences.currentSetup()
            _setupUiState.value = SetupUiState(
                draft = SetupDraft(
                    backendUrl = config.backendUrl,
                    deviceId = config.deviceId,
                    wearableAddress = config.wearableAddress,
                    audioSource = setup.audioSource,
                    syncMode = config.syncMode,
                ),
                hasStoredDeviceToken = !app.secrets.deviceToken().isNullOrBlank(),
                hasStoredMemoryToken = !app.secrets.memoryToken().isNullOrBlank(),
            )
            _setupGate.value = if (!forceSetup && setup.isComplete) {
                SetupGate.COMPLETE
            } else {
                SetupGate.REQUIRED
            }
        }
    }

    fun restartSetup() {
        if (_phoneRecording.value.blocksSetupRestart()) {
            _message.value = "Stoppe die Aufnahme, bevor du die Einrichtung neu startest."
            return
        }
        _setupGate.value = SetupGate.LOADING
        loadSetupGate(forceSetup = true)
    }

    fun updateSetupDraft(value: SetupDraft) {
        val current = _setupUiState.value
        val backendChanged = value.backendFingerprint() != current.draft.backendFingerprint()
        _setupUiState.value = current.copy(
            draft = value,
            backendVerification = if (backendChanged) {
                BackendVerificationState.Idle
            } else {
                current.backendVerification
            },
            verifiedFingerprint = if (backendChanged) null else current.verifiedFingerprint,
            validationMessage = null,
        )
    }

    fun setupBack() {
        val current = _setupUiState.value
        if (current.isSaving) return
        _setupUiState.value = current.copy(
            step = current.step.previous(),
            validationMessage = null,
        )
    }

    fun setupNext() {
        val current = _setupUiState.value
        val error = validateSetupStep(current)
        _setupUiState.value = if (error == null) {
            current.copy(step = current.step.next(), validationMessage = null)
        } else {
            current.copy(validationMessage = error)
        }
    }

    fun verifyBackend() {
        val current = _setupUiState.value
        if (current.backendVerification is BackendVerificationState.Checking) return
        val fingerprint = current.draft.backendFingerprint()
        _setupUiState.value = current.copy(
            backendVerification = BackendVerificationState.Checking,
            validationMessage = null,
        )
        viewModelScope.launch(Dispatchers.IO) {
            val deviceToken = current.draft.deviceToken.trim()
                .ifBlank { app.secrets.deviceToken().orEmpty() }
            val memoryToken = current.draft.memoryToken.trim()
                .ifBlank { app.secrets.memoryToken().orEmpty() }
            val result = backendVerifier.verify(
                current.draft.gatewayConfig(),
                deviceToken,
                memoryToken,
            )
            val latest = _setupUiState.value
            if (latest.draft.backendFingerprint() != fingerprint) return@launch
            _setupUiState.value = when (result) {
                BackendVerificationResult.Success -> latest.copy(
                    backendVerification = BackendVerificationState.Success,
                    verifiedFingerprint = fingerprint,
                )
                is BackendVerificationResult.Failure -> latest.copy(
                    backendVerification = BackendVerificationState.Error(result.message),
                    verifiedFingerprint = null,
                )
            }
        }
    }

    fun finishSetup() {
        val current = _setupUiState.value
        if (current.isSaving) return
        val source = current.draft.audioSource
        val error = when {
            current.backendVerification !is BackendVerificationState.Success ->
                "Prüfe die Backend-Verbindung erneut."
            current.verifiedFingerprint != current.draft.backendFingerprint() ->
                "Die Zugangsdaten wurden geändert. Prüfe sie erneut."
            source == null -> "Wähle eine Audioquelle."
            else -> null
        }
        if (error != null) {
            _setupUiState.value = current.copy(validationMessage = error)
            return
        }
        _setupUiState.value = current.copy(isSaving = true, validationMessage = null)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val deviceToken = current.draft.deviceToken.trim()
                val memoryToken = current.draft.memoryToken.trim()
                if (deviceToken.isNotBlank()) app.secrets.setDeviceToken(deviceToken)
                if (memoryToken.isNotBlank()) app.secrets.setMemoryToken(memoryToken)
                check(!app.secrets.deviceToken().isNullOrBlank()) { "Der Upload-Token fehlt." }
                check(!app.secrets.memoryToken().isNullOrBlank()) { "Der Memory-Token fehlt." }
                app.preferences.completeSetup(current.draft.gatewayConfig(), source!!)
            }.onSuccess {
                ReminderScheduler.schedule(app)
                SyncScheduler.rescheduleForCurrentPolicy(app)
                _setupGate.value = SetupGate.COMPLETE
                _setupUiState.value = _setupUiState.value.afterSuccessfulPersistence()
                when (source) {
                    AudioSource.WEARABLE -> {
                        if (canConnectWearable()) {
                            startConnection()
                            _message.value = "Einrichtung abgeschlossen. Wearable wird verbunden."
                        } else {
                            _message.value =
                                "Einrichtung abgeschlossen. Tippe in den Einstellungen auf „Koppeln“, um Bluetooth zu erlauben."
                        }
                    }
                    AudioSource.PHONE -> {
                        if (connection.value != dev.mnemo.gateway.ble.ConnectionStatus.STOPPED) {
                            stopConnection()
                        }
                        _message.value = "Einrichtung abgeschlossen"
                    }
                    null -> Unit
                }
            }.onFailure { failure ->
                _setupUiState.value = _setupUiState.value.copy(
                    isSaving = false,
                    validationMessage = failure.message ?: "Die Einrichtung konnte nicht gespeichert werden.",
                )
            }
        }
    }

    fun saveConfig(value: GatewayConfig, deviceToken: String, memoryToken: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val source = app.preferences.currentSetup().audioSource
                app.preferences.save(value.copy(autoConnect = source == AudioSource.WEARABLE))
                if (deviceToken.isNotBlank()) app.secrets.setDeviceToken(deviceToken.trim())
                if (memoryToken.isNotBlank()) app.secrets.setMemoryToken(memoryToken.trim())
            }.onSuccess {
                ReminderScheduler.schedule(app)
                SyncScheduler.rescheduleForCurrentPolicy(app)
                _message.value = "Einstellungen gespeichert"
            }
                .onFailure { _message.value = it.message }
        }
    }

    fun setWearableAddress(address: String) {
        if (_setupGate.value == SetupGate.REQUIRED) {
            val current = _setupUiState.value
            updateSetupDraft(current.draft.copy(wearableAddress = address.uppercase()))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.preferences.save(app.preferences.current().copy(wearableAddress = address))
            }.onSuccess { _message.value = "Wearable zugeordnet: $address" }
                .onFailure { _message.value = it.message }
        }
    }

    fun wearablePermissionDenied() {
        val current = _setupUiState.value
        if (_setupGate.value == SetupGate.REQUIRED) {
            _setupUiState.value = current.copy(
                validationMessage = "Bluetooth-Berechtigung fehlt. Du kannst sie erneut anfragen oder das Telefon wählen.",
            )
        } else {
            _message.value = "Bluetooth-Berechtigung fehlt"
        }
    }

    fun showMessage(value: String) {
        _message.value = value
    }

    fun startConnection() {
        ContextCompat.startForegroundService(
            app,
            Intent(app, BleConnectionService::class.java).setAction(BleConnectionService.ACTION_START),
        )
    }

    private fun canConnectWearable(): Boolean =
        Build.VERSION.SDK_INT < 31 || ContextCompat.checkSelfPermission(
            app,
            Manifest.permission.BLUETOOTH_CONNECT,
        ) == PackageManager.PERMISSION_GRANTED

    fun stopConnection() {
        app.startService(
            Intent(app, BleConnectionService::class.java).setAction(BleConnectionService.ACTION_STOP),
        )
    }

    fun syncNow() = SyncScheduler.enqueueManual(app)

    fun setPhoneRecordingForeground(isForeground: Boolean) {
        phoneRecordingForeground = isForeground
        if (!isForeground) phoneRecorder.stopAndSave()
    }

    fun startPhoneRecording() {
        if (!phoneRecordingForeground) return
        viewModelScope.launch {
            runCatching { phoneRecorder.start() }
                .onSuccess {
                    if (!phoneRecordingForeground) phoneRecorder.stopAndSave()
                }
                .onFailure {
                    _phoneRecording.value = PhoneRecordingUiState.Error(
                        "Das Mikrofon konnte nicht gestartet werden. Versuche es erneut.",
                    )
                }
        }
    }

    fun stopPhoneRecording() {
        if (!phoneRecorder.stopAndSave()) {
            _message.value = "Es läuft keine Telefonaufnahme"
        }
    }

    fun discardPhoneRecording() {
        if (!phoneRecorder.discard()) {
            _message.value = "Es läuft keine Telefonaufnahme"
        }
    }

    fun microphonePermissionDenied(permanent: Boolean) {
        _phoneRecording.value = PhoneRecordingUiState.Error(
            if (permanent) {
                "Der Mikrofonzugriff ist in Android deaktiviert. Öffne die App-Einstellungen und erlaube ihn dort."
            } else {
                "Mnemo braucht Mikrofonzugriff, um eine Telefonaufnahme zu starten."
            },
            recovery = if (permanent) {
                PhoneRecordingRecovery.OPEN_SETTINGS
            } else {
                PhoneRecordingRecovery.REQUEST_PERMISSION
            },
        )
    }

    fun microphonePermissionAvailable() {
        val current = _phoneRecording.value
        if (current is PhoneRecordingUiState.Error &&
            current.recovery != PhoneRecordingRecovery.RETRY
        ) {
            _phoneRecording.value = PhoneRecordingUiState.Idle
        }
    }

    fun loadEvents(query: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { memory.events(query) }
                .onSuccess { _events.value = it }
                .onFailure { _message.value = it.message }
        }
    }

    fun loadSummary(period: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { memory.summary(period) }
                .onSuccess { _summary.value = it }
                .onFailure { _message.value = it.message }
        }
    }

    fun updateQuestion(question: String) {
        _chat.value = _chat.value.copy(question = question, errorMessage = null)
    }

    fun submitQuestion() {
        askQuestion(_chat.value.question)
    }

    fun retryQuestion() {
        askQuestion(_chat.value.failedQuestion ?: _chat.value.question)
    }

    private fun askQuestion(question: String) {
        val trimmed = question.trim()
        if (trimmed.isBlank() || _chat.value.isLoading) return
        _chat.value = _chat.value.copy(
            isLoading = true,
            errorMessage = null,
            failedQuestion = null,
        )
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { memory.ask(trimmed) }
                .onSuccess { answer ->
                    _chat.value = _chat.value.copy(
                        question = "",
                        answer = answer,
                        isLoading = false,
                        errorMessage = null,
                        failedQuestion = null,
                    )
                }
                .onFailure { failure ->
                    _chat.value = _chat.value.copy(
                        question = question,
                        isLoading = false,
                        errorMessage = failure.message ?: "Die Frage konnte nicht gesendet werden.",
                        failedQuestion = trimmed,
                    )
                }
        }
    }

    fun loadTasks() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { memory.tasks() }
                .onSuccess { _tasks.value = it }
                .onFailure { _message.value = it.message }
        }
    }

    fun completeTask(taskId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { memory.completeTask(taskId) }
                .onSuccess {
                    _tasks.value = _tasks.value.filterNot { it.id == taskId }
                    _message.value = "Aufgabe erledigt"
                }
                .onFailure { _message.value = it.message }
        }
    }

    fun deleteEvent(event: RemoteEvent) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                memory.deleteEvent(event.id)
                durableStore.purgeChunks(event.sourceChunkIds)
            }
                .onSuccess {
                    _events.value = _events.value.filterNot { it.id == event.id }
                    _message.value = "Erinnerung und lokale Audiodaten gelöscht"
                }
                .onFailure { _message.value = it.message }
        }
    }

    fun clearMessage() { _message.value = null }

    override fun onCleared() {
        phoneRecorder.close()
        super.onCleared()
    }

    private fun PhoneRecordingState.toUiState(): PhoneRecordingUiState = when (this) {
        PhoneRecordingState.Idle -> PhoneRecordingUiState.Idle
        PhoneRecordingState.Starting -> PhoneRecordingUiState.Starting
        is PhoneRecordingState.Recording -> PhoneRecordingUiState.Recording(elapsedMs / 1000L)
        PhoneRecordingState.Saving -> PhoneRecordingUiState.Stopping
        is PhoneRecordingState.Saved -> PhoneRecordingUiState.Saved(durationMs / 1000L)
        is PhoneRecordingState.Error -> PhoneRecordingUiState.Error(reason.userMessage())
    }

    private fun PhoneRecordingError.userMessage(): String = when (this) {
        PhoneRecordingError.PERMISSION_REQUIRED ->
            "Mnemo braucht Mikrofonzugriff, um eine Telefonaufnahme zu starten."
        PhoneRecordingError.MICROPHONE_UNAVAILABLE ->
            "Auf diesem Gerät wurde kein verfügbares Mikrofon gefunden."
        PhoneRecordingError.UNSUPPORTED_FORMAT ->
            "Das Mikrofon unterstützt kein geeignetes Aufnahmeformat."
        PhoneRecordingError.CAPTURE_FAILED ->
            "Die Aufnahme wurde unterbrochen. Prüfe, ob eine andere App das Mikrofon verwendet."
        PhoneRecordingError.CAPTURE_TOO_SHORT ->
            "Es wurden keine Audiodaten aufgenommen. Versuche es erneut."
        PhoneRecordingError.STORAGE_FAILED ->
            "Die Aufnahme konnte nicht im privaten App-Speicher gesichert werden."
    }
}
