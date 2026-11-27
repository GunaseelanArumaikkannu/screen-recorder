package com.guna.screenrecorder.record

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AudioMixerTest {
    private fun mixer(sources: Int = 1, tolerance: Long = 2) = AudioMixer(channels = 1, toleranceFrames = tolerance, sourceCount = sources)

    private fun AudioMixer.readFrames(frames: Int): ShortArray = ShortArray(frames).also { read(it, frames) }

    private fun shorts(vararg values: Int) = ShortArray(values.size) { values[it].toShort() }

    @Test
    fun contiguousChunksPlayBackInOrder() {
        val m = mixer()
        m.write(0, 0, shorts(1, 2, 3))
        m.write(0, 3, shorts(4, 5))
        assertArrayEquals(shorts(1, 2, 3, 4, 5, 0), m.readFrames(6))
    }

    @Test
    fun smallTimingJitterIsJoinedWithoutAGap() {
        val m = mixer(tolerance = 2)
        m.write(0, 0, shorts(1, 2, 3, 4))
        m.write(0, 5, shorts(5, 6)) // stamped one frame late
        assertArrayEquals(shorts(1, 2, 3, 4, 5, 6), m.readFrames(6))
    }

    @Test
    fun aQuietSourceLeavesSilence() {
        val m = mixer(tolerance = 2)
        m.write(0, 0, shorts(1, 2))
        m.write(0, 8, shorts(9, 9))
        assertArrayEquals(shorts(1, 2, 0, 0, 0, 0, 0, 0, 9, 9), m.readFrames(10))
    }

    @Test
    fun aSourceAheadOfTheClockIsTrimmed() {
        val m = mixer(tolerance = 2)
        m.write(0, 0, shorts(1, 1, 1, 1, 1, 1, 1, 1, 1, 1)) // ends at frame 10
        m.write(0, 5, shorts(2, 2, 2, 2, 2, 2, 2, 2)) // says it starts at 5: overlap of 5
        assertArrayEquals(shorts(1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 2, 2, 2, 0), m.readFrames(14))
    }

    @Test
    fun sourcesAreAddedAndClipped() {
        val m = mixer(sources = 2)
        m.write(0, 0, shorts(100, 30_000, -30_000))
        m.write(1, 0, shorts(50, 30_000, -30_000))
        assertArrayEquals(shorts(150, Short.MAX_VALUE.toInt(), Short.MIN_VALUE.toInt()), m.readFrames(3))
    }

    @Test
    fun lateSamplesAreDroppedNotShifted() {
        val m = mixer()
        assertArrayEquals(shorts(0, 0), m.readFrames(2)) // frames 0-1 already gone
        m.write(0, 0, shorts(1, 2, 3, 4))
        assertArrayEquals(shorts(3, 4), m.readFrames(2))
    }

    @Test
    fun readReturnsWhereItStarted() {
        val m = mixer()
        assertEquals(0L, m.read(ShortArray(4), 4))
        assertEquals(4L, m.read(ShortArray(4), 4))
    }

    @Test
    fun stereoFramesStayTogether() {
        val m = AudioMixer(channels = 2, toleranceFrames = 0, sourceCount = 1)
        m.write(0, 1, shorts(1, 2, 3, 4))
        val out = ShortArray(6).also { m.read(it, 3) }
        assertArrayEquals(shorts(0, 0, 1, 2, 3, 4), out)
    }

    @Test
    fun monoIsCopiedToBothChannels() {
        assertArrayEquals(shorts(5, 5, 7, 7), ScreenRecorder.toStereo(shorts(5, 7, 99), frames = 2, channels = 1))
        assertArrayEquals(shorts(1, 2), ScreenRecorder.toStereo(shorts(1, 2, 3, 4), frames = 1, channels = 2))
    }
}
