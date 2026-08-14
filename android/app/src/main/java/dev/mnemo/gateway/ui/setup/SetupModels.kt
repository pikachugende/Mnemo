package dev.mnemo.gateway.ui.setup

import dev.mnemo.gateway.data.AudioSource
import dev.mnemo.gateway.data.GatewayConfig
import dev.mnemo.gateway.data.SyncMode
import dev.mnemo.gateway.data.normalizeBackendUrl
import java.security.MessageDigest

enum class SetupGate {
    LOADING,
    REQUIRED,
    COMPLETE,
}

enum class SetupStep(val position: Int) {
    WELCOME(1),
    BACKEND(2),
    SOURCE(3),
    PRIVACY(4),
    REVIEW(5),
    ;

    fun next(): SetupStep = entries.getOrElse(ordinal + 1) { this }

    fun previous(): SetupStep = entries.getOrElse(ordinal - 1) { this }

    companion object {
        const val COUNT = 5
    }
}

data class SetupDraft(
    val backendUrl: String = "",
    val deviceId: String = "",
    val deviceToken: String = "",
    val memoryToken: String = "",
    val wearableAddress: String = "",
    val audioSource: AudioSource? = null,
    val syncMode: SyncMode = SyncMode.WIFI_ONLY,
) {
    fun gatewayConfig(): GatewayConfig = GatewayConfig(
        backendUrl = normalizeBackendUrl(backendUrl),
        deviceId = deviceId.trim(),
        wearableAddress = wearableAddress.trim().uppercase(),
        syncMode = syncMode,
        autoConnect = audioSource == AudioSource.WEARABLE,
    )

    fun backendFingerprint(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        listOf(
            backendUrl.trim().trimEnd('/'),
            deviceId.trim(),
            deviceToken.trim(),
            memoryToken.trim(),
        ).forEach { value ->
            val bytes = value.toByteArray(Charsets.UTF_8)
            digest.update(
                byteArrayOf(
                    (bytes.size ushr 24).toByte(),
                    (bytes.size ushr 16).toByte(),
                    (bytes.size ushr 8).toByte(),
                    bytes.size.toByte(),
                ),
            )
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

sealed interface BackendVerificationState {
    data object Idle : BackendVerificationState
    data object Checking : BackendVerificationState
    data object Success : BackendVerificationState
    data class Error(val message: String) : BackendVerificationState
}

data class SetupUiState(
    val step: SetupStep = SetupStep.WELCOME,
    val draft: SetupDraft = SetupDraft(),
    val backendVerification: BackendVerificationState = BackendVerificationState.Idle,
    val verifiedFingerprint: String? = null,
    val hasStoredDeviceToken: Boolean = false,
    val hasStoredMemoryToken: Boolean = false,
    val validationMessage: String? = null,
    val isSaving: Boolean = false,
)

fun SetupUiState.afterSuccessfulPersistence(): SetupUiState = copy(
    draft = draft.copy(deviceToken = "", memoryToken = ""),
    backendVerification = BackendVerificationState.Idle,
    verifiedFingerprint = null,
    hasStoredDeviceToken = true,
    hasStoredMemoryToken = true,
    validationMessage = null,
    isSaving = false,
)

fun validateSetupStep(state: SetupUiState): String? = when (state.step) {
    SetupStep.WELCOME -> null
    SetupStep.BACKEND -> when {
        state.backendVerification !is BackendVerificationState.Success ->
            "Prüfe zuerst die Verbindung zum Backend."
        state.verifiedFingerprint != state.draft.backendFingerprint() ->
            "Die Zugangsdaten wurden geändert. Prüfe die Verbindung erneut."
        else -> null
    }
    SetupStep.SOURCE -> when (state.draft.audioSource) {
        null -> "Wähle aus, womit du aufnehmen möchtest."
        AudioSource.WEARABLE -> if (!isValidBleAddress(state.draft.wearableAddress)) {
            "Kopple dein Wearable oder trage eine gültige BLE-Adresse ein."
        } else {
            null
        }
        AudioSource.PHONE -> null
    }
    SetupStep.PRIVACY, SetupStep.REVIEW -> null
}

fun isValidBleAddress(value: String): Boolean =
    Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$").matches(value.trim())
