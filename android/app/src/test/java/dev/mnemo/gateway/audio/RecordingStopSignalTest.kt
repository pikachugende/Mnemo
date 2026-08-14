package dev.mnemo.gateway.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingStopSignalTest {
    @Test
    fun saveIsTerminalAgainstCloseDiscard() {
        val signal = RecordingStopSignal()

        assertTrue(signal.request(RecordingStopMode.SAVE))
        assertFalse(signal.request(RecordingStopMode.DISCARD))
        assertEquals(RecordingStopMode.SAVE, signal.current())
    }

    @Test
    fun firstExplicitDiscardCannotBeChangedByLifecycleSave() {
        val signal = RecordingStopSignal()

        assertTrue(signal.request(RecordingStopMode.DISCARD))
        assertFalse(signal.request(RecordingStopMode.SAVE))
        assertEquals(RecordingStopMode.DISCARD, signal.current())
    }

    @Test
    fun clearMakesSignalReusableForNextSession() {
        val signal = RecordingStopSignal()
        signal.request(RecordingStopMode.SAVE)

        signal.clear()

        assertTrue(signal.request(RecordingStopMode.DISCARD))
        assertEquals(RecordingStopMode.DISCARD, signal.current())
    }
}
