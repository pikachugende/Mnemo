package dev.mnemo.gateway.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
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
    val isServerConfigured: Boolean
        get() = backendUrl.startsWith("https://", ignoreCase = true) && deviceId.isNotBlank()
}

enum class AudioSource {
    PHONE,
    WEARABLE,
}

data class SetupPreferences(
    val onboardingVersion: Int = 0,
    val audioSource: AudioSource? = null,
) {
    val isComplete: Boolean
        get() = onboardingVersion >= CURRENT_ONBOARDING_VERSION && audioSource != null

    companion object {
        const val CURRENT_ONBOARDING_VERSION = 1
    }
}

fun shouldAutoConnectWearable(
    setup: SetupPreferences,
    config: GatewayConfig,
): Boolean = setup.audioSource == AudioSource.WEARABLE &&
    config.autoConnect && config.wearableAddress.isNotBlank()

class GatewayPreferences(private val context: Context) {
    private object Keys {
        val backendUrl = stringPreferencesKey("backend_url")
        val deviceId = stringPreferencesKey("device_id")
        val wearableAddress = stringPreferencesKey("wearable_address")
        val syncMode = stringPreferencesKey("sync_mode")
        val autoConnect = booleanPreferencesKey("auto_connect")
        val onboardingVersion = intPreferencesKey("onboarding_version")
        val audioSource = stringPreferencesKey("audio_source")
    }

    val setup: Flow<SetupPreferences> = context.gatewayDataStore.data.map { values ->
        SetupPreferences(
            onboardingVersion = values[Keys.onboardingVersion] ?: 0,
            audioSource = values[Keys.audioSource]?.let { stored ->
                runCatching { AudioSource.valueOf(stored) }.getOrNull()
            },
        )
    }

    val config: Flow<GatewayConfig> = context.gatewayDataStore.data.map { values ->
        GatewayConfig(
            backendUrl = normalizeBackendUrl(values[Keys.backendUrl].orEmpty()),
            deviceId = values[Keys.deviceId].orEmpty(),
            wearableAddress = values[Keys.wearableAddress].orEmpty(),
            syncMode = runCatching { SyncMode.valueOf(values[Keys.syncMode].orEmpty()) }
                .getOrDefault(SyncMode.WIFI_ONLY),
            autoConnect = values[Keys.autoConnect] ?: true,
        )
    }

    suspend fun current(): GatewayConfig = config.first()

    suspend fun currentSetup(): SetupPreferences = setup.first()

    suspend fun save(config: GatewayConfig) {
        context.gatewayDataStore.edit { values ->
            values.writeConfig(config)
        }
    }

    suspend fun completeSetup(config: GatewayConfig, audioSource: AudioSource) {
        context.gatewayDataStore.edit { values ->
            values.writeConfig(config)
            values[Keys.audioSource] = audioSource.name
            values[Keys.onboardingVersion] = SetupPreferences.CURRENT_ONBOARDING_VERSION
        }
    }

    private fun androidx.datastore.preferences.core.MutablePreferences.writeConfig(
        config: GatewayConfig,
    ) {
        this[Keys.backendUrl] = normalizeBackendUrl(config.backendUrl)
        this[Keys.deviceId] = config.deviceId.trim()
        this[Keys.wearableAddress] = config.wearableAddress.trim().uppercase()
        this[Keys.syncMode] = config.syncMode.name
        this[Keys.autoConnect] = config.autoConnect
    }
}
