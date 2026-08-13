package dev.mnemo.gateway.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.gatewayDataStore by preferencesDataStore(name = "gateway_settings")

data class GatewayConfig(
    val backendUrl: String = "",
    val deviceId: String = "",
    val wearableAddress: String = "",
    val syncMode: SyncMode = SyncMode.WIFI_ONLY,
    val autoConnect: Boolean = true,
) {
    val isServerConfigured: Boolean get() = backendUrl.startsWith("https://") && deviceId.isNotBlank()
}

class GatewayPreferences(private val context: Context) {
    private object Keys {
        val backendUrl = stringPreferencesKey("backend_url")
        val deviceId = stringPreferencesKey("device_id")
        val wearableAddress = stringPreferencesKey("wearable_address")
        val syncMode = stringPreferencesKey("sync_mode")
        val autoConnect = booleanPreferencesKey("auto_connect")
    }

    val config: Flow<GatewayConfig> = context.gatewayDataStore.data.map { values ->
        GatewayConfig(
            backendUrl = values[Keys.backendUrl].orEmpty().trimEnd('/'),
            deviceId = values[Keys.deviceId].orEmpty(),
            wearableAddress = values[Keys.wearableAddress].orEmpty(),
            syncMode = runCatching { SyncMode.valueOf(values[Keys.syncMode].orEmpty()) }
                .getOrDefault(SyncMode.WIFI_ONLY),
            autoConnect = values[Keys.autoConnect] ?: true,
        )
    }

    suspend fun current(): GatewayConfig = config.first()

    suspend fun save(config: GatewayConfig) {
        context.gatewayDataStore.edit { values ->
            values[Keys.backendUrl] = config.backendUrl.trim().trimEnd('/')
            values[Keys.deviceId] = config.deviceId.trim()
            values[Keys.wearableAddress] = config.wearableAddress.trim().uppercase()
            values[Keys.syncMode] = config.syncMode.name
            values[Keys.autoConnect] = config.autoConnect
        }
    }
}
