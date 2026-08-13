package dev.mnemo.gateway.ble

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ConnectionStatus {
    STOPPED,
    CONNECTING,
    DISCOVERING,
    CONNECTED,
    STORAGE_PRESSURE,
    RETRYING,
    PERMISSION_REQUIRED,
    ERROR,
}

object ConnectionStatusStore {
    private val mutable = MutableStateFlow(ConnectionStatus.STOPPED)
    val status = mutable.asStateFlow()
    internal fun set(value: ConnectionStatus) { mutable.value = value }
}
