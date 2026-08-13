package dev.mnemo.gateway

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.mnemo.gateway.ble.BleConnectionService
import dev.mnemo.gateway.ble.ConnectionStatusStore
import dev.mnemo.gateway.data.BackendMemoryClient
import dev.mnemo.gateway.data.GatewayConfig
import dev.mnemo.gateway.data.DurableFrameStore
import dev.mnemo.gateway.data.MemoryAnswer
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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MnemoApplication
    private val memory = BackendMemoryClient(app.preferences, app.secrets)
    private val durableStore = DurableFrameStore(app, app.database)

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

    private val _events = MutableStateFlow<List<RemoteEvent>>(emptyList())
    val events: StateFlow<List<RemoteEvent>> = _events.asStateFlow()
    private val _answer = MutableStateFlow<MemoryAnswer?>(null)
    val answer: StateFlow<MemoryAnswer?> = _answer.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    private val _tasks = MutableStateFlow<List<RemoteTask>>(emptyList())
    val tasks: StateFlow<List<RemoteTask>> = _tasks.asStateFlow()
    private val _summary = MutableStateFlow<RemoteSummary?>(null)
    val summary: StateFlow<RemoteSummary?> = _summary.asStateFlow()

    fun saveConfig(value: GatewayConfig, deviceToken: String, memoryToken: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.preferences.save(value)
                if (deviceToken.isNotBlank()) app.secrets.setDeviceToken(deviceToken.trim())
                if (memoryToken.isNotBlank()) app.secrets.setMemoryToken(memoryToken.trim())
            }.onSuccess {
                ReminderScheduler.schedule(app)
                _message.value = "Einstellungen gespeichert"
            }
                .onFailure { _message.value = it.message }
        }
    }

    fun setWearableAddress(address: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.preferences.save(app.preferences.current().copy(wearableAddress = address))
            }.onSuccess { _message.value = "Wearable zugeordnet: $address" }
                .onFailure { _message.value = it.message }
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

    fun stopConnection() {
        app.startService(
            Intent(app, BleConnectionService::class.java).setAction(BleConnectionService.ACTION_STOP),
        )
    }

    fun syncNow() = SyncScheduler.enqueueManual(app)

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

    fun ask(question: String) {
        if (question.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { memory.ask(question) }
                .onSuccess { _answer.value = it }
                .onFailure { _message.value = it.message }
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
}
