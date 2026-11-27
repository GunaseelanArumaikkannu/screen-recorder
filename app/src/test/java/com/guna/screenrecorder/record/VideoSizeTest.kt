package com.guna.screenrecorder.record

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoSizeTest {
    @Test
    fun scalesTheShortSideAndKeepsTheShape() {
        assertEquals(720 to 1600, VideoSize.target(1080, 2400, 720))
        assertEquals(1600 to 720, VideoSize.target(2400, 1080, 720))
        assertEquals(480 to 1066, VideoSize.target(1080, 2400, 480))
    }

    @Test
    fun neverScalesUp() {
        assertEquals(1080 to 2400, VideoSize.target(1080, 2400, 1440))
        assertEquals(1080 to 2400, VideoSize.target(1080, 2400, null))
    }

    @Test
    fun sidesAreEven() {
        val (w, h) = VideoSize.target(1081, 2341, null)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
    }

    @Test
    fun keepsASupportedSize() {
        assertEquals(1080 to 2400, VideoSize.fit(1080, 2400) { _, _ -> true })
    }

    @Test
    fun triesMultiplesOf16First() {
        val size = VideoSize.fit(1080, 2400) { w, h -> w % 16 == 0 && h % 16 == 0 }
        assertEquals(1072 to 2400, size)
    }

    @Test
    fun shrinksUntilTheEncoderAcceptsIt() {
        val (w, h) = VideoSize.fit(1080, 2400) { w, h -> w <= 1088 && h <= 1920 }
        assertEquals(true, h <= 1920)
        assertEquals(1080.0 / 2400, w.toDouble() / h, 0.02)
    }

    @Test
    fun autoBitrateGrowsWithSizeAndStaysInRange() {
        assertEquals(7_776_000, VideoSize.autoBitrate(1080, 2400, 30))
        assertEquals(2_000_000, VideoSize.autoBitrate(320, 480, 30))
        assertEquals(20_000_000, VideoSize.autoBitrate(1440, 3200, 60))
    }

    @Test
    fun durationsReadLikeAClock() {
        assertEquals("00:00", formatDuration(0))
        assertEquals("01:15", formatDuration(75_000))
        assertEquals("1:02:05", formatDuration(3_725_000))
    }
}
