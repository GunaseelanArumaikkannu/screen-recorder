package com.guna.screenrecorder.record

/**
 * Turns capture times (System.nanoTime() / 1000, in microseconds) into recording
 * times with the paused stretches cut out, and says which captures to keep.
 *
 * Shared by the video and audio threads, so every method is synchronized.
 */
class PauseClock {
    private var startUs = 0L
    private var pausedTotalUs = 0L
    private var pausedAtUs = NOT_PAUSED
    private var resumedAtUs = 0L

    @Synchronized
    fun start(nowUs: Long) {
        startUs = nowUs
        resumedAtUs = nowUs
        pausedTotalUs = 0
        pausedAtUs = NOT_PAUSED
    }

    @Synchronized
    fun pause(nowUs: Long) {
        if (pausedAtUs == NOT_PAUSED) pausedAtUs = nowUs
    }

    @Synchronized
    fun resume(nowUs: Long) {
        if (pausedAtUs == NOT_PAUSED) return
        pausedTotalUs += nowUs - pausedAtUs
        pausedAtUs = NOT_PAUSED
        resumedAtUs = nowUs
    }

    @get:Synchronized
    val isPaused: Boolean
        get() = pausedAtUs != NOT_PAUSED

    /**
     * Where something captured at [captureUs] goes in the recording, or null if it
     * was captured while paused and must be dropped. Captures from before the
     * latest resume are dropped too: their recording time is no longer known.
     */
    @Synchronized
    fun recordingUsOf(captureUs: Long): Long? {
        val live = captureUs >= resumedAtUs &&
            (pausedAtUs == NOT_PAUSED || captureUs < pausedAtUs)
        return if (live) captureUs - startUs - pausedTotalUs else null
    }

    /** How long the recording is so far; stands still while paused. */
    @Synchronized
    fun recordingNowUs(nowUs: Long): Long =
        (if (pausedAtUs == NOT_PAUSED) nowUs else pausedAtUs) - startUs - pausedTotalUs

    private companion object {
        const val NOT_PAUSED = Long.MIN_VALUE
    }
}
