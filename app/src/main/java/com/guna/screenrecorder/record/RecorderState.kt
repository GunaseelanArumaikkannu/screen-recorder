package com.guna.screenrecorder.record

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface RecorderStatus {
    data object Idle : RecorderStatus
    data object Starting : RecorderStatus
    data object Saving : RecorderStatus

    /** Times are SystemClock.elapsedRealtime() milliseconds. */
    data class Recording(val accumulatedMs: Long, val runningSinceMs: Long?) : RecorderStatus {
        val paused: Boolean get() = runningSinceMs == null

        fun elapsedMs(now: Long = SystemClock.elapsedRealtime()): Long =
            accumulatedMs + (runningSinceMs?.let { now - it } ?: 0)

        fun pausedAt(now: Long): Recording = Recording(elapsedMs(now), null)

        fun resumedAt(now: Long): Recording = Recording(accumulatedMs, now)
    }
}

/** What the recording service is doing, for the screens and the notification. */
object RecorderState {
    private val _status = MutableStateFlow<RecorderStatus>(RecorderStatus.Idle)
    val status: StateFlow<RecorderStatus> = _status.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Short messages for the user, e.g. "Saved". Missed if no screen is open. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    internal fun set(status: RecorderStatus) {
        _status.value = status
    }

    internal fun say(message: String) {
        _messages.tryEmit(message)
    }
}

/** 75 000 ms -> "01:15"; 3 725 000 ms -> "1:02:05". */
fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = totalSeconds % 3600 / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%02d:%02d".format(minutes, seconds)
}
