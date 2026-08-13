package dev.mnemo.gateway.audio

import java.util.concurrent.atomic.AtomicReference

internal enum class RecordingStopMode { SAVE, DISCARD }

/** First-writer-wins stop request. In particular, SAVE can never be downgraded to DISCARD. */
internal class RecordingStopSignal {
    private val requested = AtomicReference<RecordingStopMode?>(null)

    fun request(mode: RecordingStopMode): Boolean {
        while (true) {
            val current = requested.get()
            if (current != null) return current == mode
            if (requested.compareAndSet(null, mode)) return true
        }
    }

    fun current(): RecordingStopMode? = requested.get()

    fun clear() {
        requested.set(null)
    }
}
