package com.rokid.glass.mediastream.sender.streaming

import androidx.annotation.MainThread
import com.rokid.glass.mediastream.streaming.StreamingOptions
import com.rokid.glass.mediastream.streaming.StreamingState
import com.rokid.glass.mediastream.streaming.StreamingStatus

internal data class StreamingSessionSnapshot(
    val options: StreamingOptions? = null,
    val status: StreamingStatus = StreamingStatus(StreamingState.IDLE),
)

/** Same-process UI state. The service owns media resources; stopped pages detach their observers. */
@MainThread
internal object StreamingSessionState {
    private val observers = mutableSetOf<(StreamingSessionSnapshot) -> Unit>()
    var snapshot = StreamingSessionSnapshot()
        private set

    fun observe(observer: (StreamingSessionSnapshot) -> Unit) {
        observers.add(observer)
        observer(snapshot)
    }

    fun removeObserver(observer: (StreamingSessionSnapshot) -> Unit) {
        observers.remove(observer)
    }

    fun update(value: StreamingSessionSnapshot) {
        snapshot = value
        observers.toList().forEach { it(value) }
    }
}
