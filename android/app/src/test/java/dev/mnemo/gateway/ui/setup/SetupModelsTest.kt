package dev.mnemo.gateway.ui.setup

import dev.mnemo.gateway.data.AudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupModelsTest {
    @Test
    fun backendStepRequiresVerificationOfCurrentFields() {
        val draft = SetupDraft(
            backendUrl = "https://mnemo.example",
            deviceId = "phone",
            deviceToken = "upload",
            memoryToken = "memory",
        )
        val valid = SetupUiState(
            step = SetupStep.BACKEND,
            draft = draft,
            backendVerification = BackendVerificationState.Success,
            verifiedFingerprint = draft.backendFingerprint(),
        )

        assertNull(validateSetupStep(valid))
        assertTrue(
            validateSetupStep(valid.copy(draft = draft.copy(deviceId = "changed")))
                ?.contains("erneut") == true,
        )
    }

    @Test
    fun backendFingerprintIsOneWayAndTracksEveryCredentialField() {
        val draft = SetupDraft(
            backendUrl = "https://mnemo.example",
            deviceId = "phone",
            deviceToken = "upload-super-secret",
            memoryToken = "memory-super-secret",
        )
        val fingerprint = draft.backendFingerprint()

        assertEquals(64, fingerprint.length)
        assertFalse(fingerprint.contains(draft.deviceToken))
        assertFalse(fingerprint.contains(draft.memoryToken))
        assertEquals(fingerprint, draft.copy().backendFingerprint())
        assertTrue(fingerprint != draft.copy(memoryToken = "changed").backendFingerprint())
    }

    @Test
    fun successfulPersistenceClearsRawSecretsAndVerificationMarker() {
        val state = SetupUiState(
            draft = SetupDraft(deviceToken = "upload", memoryToken = "memory"),
            backendVerification = BackendVerificationState.Success,
            verifiedFingerprint = "digest",
            isSaving = true,
        ).afterSuccessfulPersistence()

        assertEquals("", state.draft.deviceToken)
        assertEquals("", state.draft.memoryToken)
        assertNull(state.verifiedFingerprint)
        assertEquals(BackendVerificationState.Idle, state.backendVerification)
        assertTrue(state.hasStoredDeviceToken)
        assertTrue(state.hasStoredMemoryToken)
        assertFalse(state.isSaving)
    }

    @Test
    fun phoneSourceNeedsNoWearableAddress() {
        val state = SetupUiState(
            step = SetupStep.SOURCE,
            draft = SetupDraft(audioSource = AudioSource.PHONE),
        )

        assertNull(validateSetupStep(state))
    }

    @Test
    fun wearableSourceRequiresCanonicalAddress() {
        val invalid = SetupUiState(
            step = SetupStep.SOURCE,
            draft = SetupDraft(audioSource = AudioSource.WEARABLE, wearableAddress = "Mnemo"),
        )

        assertTrue(validateSetupStep(invalid)?.contains("BLE-Adresse") == true)
        assertNull(
            validateSetupStep(
                invalid.copy(draft = invalid.draft.copy(wearableAddress = "AA:BB:CC:DD:EE:FF")),
            ),
        )
    }

    @Test
    fun setupCompletionNeedsBothVersionAndSource() {
        assertFalse(dev.mnemo.gateway.data.SetupPreferences(onboardingVersion = 1).isComplete)
        assertFalse(dev.mnemo.gateway.data.SetupPreferences(audioSource = AudioSource.PHONE).isComplete)
        assertTrue(
            dev.mnemo.gateway.data.SetupPreferences(
                onboardingVersion = 1,
                audioSource = AudioSource.PHONE,
            ).isComplete,
        )
        assertEquals(SetupStep.BACKEND, SetupStep.WELCOME.next())
        assertEquals(SetupStep.WELCOME, SetupStep.WELCOME.previous())
    }
}
