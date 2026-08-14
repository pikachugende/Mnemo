package dev.mnemo.gateway.ui.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRecordingUiStateTest {
    @Test
    fun activeAndSavingStatesBlockSetupRestart() {
        assertTrue(PhoneRecordingUiState.Starting.blocksSetupRestart())
        assertTrue(PhoneRecordingUiState.Recording(elapsedSeconds = 1).blocksSetupRestart())
        assertTrue(PhoneRecordingUiState.Stopping.blocksSetupRestart())
    }

    @Test
    fun settledStatesAllowSetupRestart() {
        assertFalse(PhoneRecordingUiState.Idle.blocksSetupRestart())
        assertFalse(PhoneRecordingUiState.Saved(durationSeconds = 3).blocksSetupRestart())
        assertFalse(PhoneRecordingUiState.Error("Fehler").blocksSetupRestart())
    }
}
