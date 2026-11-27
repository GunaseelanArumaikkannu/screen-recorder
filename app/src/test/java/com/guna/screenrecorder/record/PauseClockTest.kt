package com.guna.screenrecorder.record

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PauseClockTest {
    @Test
    fun timesCountFromTheStart() {
        val clock = PauseClock().apply { start(1_000) }
        assertEquals(500L, clock.recordingUsOf(1_500))
        assertEquals(2_000L, clock.recordingNowUs(3_000))
        assertNull(clock.recordingUsOf(900)) // before the start
    }

    @Test
    fun pausedStretchIsCutOut() {
        val clock = PauseClock().apply { start(1_000) }
        clock.pause(2_000)
        assertTrue(clock.isPaused)
        assertEquals(1_000L, clock.recordingNowUs(4_000)) // stands still while paused
        assertEquals(500L, clock.recordingUsOf(1_500)) // captured before the pause: kept
        assertNull(clock.recordingUsOf(2_500)) // captured while paused: dropped

        clock.resume(5_000)
        assertFalse(clock.isPaused)
        assertEquals(1_500L, clock.recordingUsOf(5_500)) // carries on from 1 000
        assertNull(clock.recordingUsOf(1_500)) // from before the resume: dropped
        assertEquals(2_000L, clock.recordingNowUs(6_000))
    }

    @Test
    fun pausesAddUp() {
        val clock = PauseClock().apply { start(0) }
        clock.pause(100); clock.resume(300)
        clock.pause(400); clock.resume(1_000)
        assertEquals(300L, clock.recordingUsOf(1_100)) // 1 100 − 200 − 600
    }

    @Test
    fun repeatedPauseOrResumeIsIgnored() {
        val clock = PauseClock().apply { start(0) }
        clock.resume(50)
        clock.pause(100); clock.pause(200)
        clock.resume(300); clock.resume(400)
        assertEquals(300L, clock.recordingUsOf(500))
    }
}
