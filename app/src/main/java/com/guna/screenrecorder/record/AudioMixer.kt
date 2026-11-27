package com.guna.screenrecorder.record

import kotlin.math.abs

/**
 * Lines up audio from several sources (the microphone and the phone's own sound)
 * on one timeline and adds them together.
 *
 * Each source hands over chunks stamped with the recording frame they were
 * captured at. A chunk that lands close to where the previous one ended is
 * joined on without a gap, so timing jitter never causes clicks. A source that
 * went quiet (the phone's sound sends nothing while nothing plays) leaves
 * silence, and one whose clock runs ahead has the overlap trimmed, so the sound
 * stays in step with the video.
 *
 * Samples are 16-bit, interleaved, [channels] per frame. Thread-safe.
 */
class AudioMixer(
    private val channels: Int,
    private val toleranceFrames: Long,
    sourceCount: Int,
) {
    private class Chunk(val start: Long, val data: ShortArray, channels: Int) {
        val end: Long = start + data.size / channels
    }

    private class Source {
        val chunks = ArrayDeque<Chunk>()
        var nextFrame: Long = NONE
    }

    private val sources = List(sourceCount) { Source() }
    private var readFrame = 0L

    /** Adds [data] from source [index], captured at recording frame [frame]. */
    @Synchronized
    fun write(index: Int, frame: Long, data: ShortArray) {
        if (data.isEmpty()) return
        val source = sources[index]
        val expected = source.nextFrame
        var chunk = data
        val start = when {
            expected == NONE -> frame
            abs(frame - expected) <= toleranceFrames -> expected
            frame > expected -> frame // the source was quiet: leave silence
            else -> {
                // The source has delivered more than the clock allows; drop the overlap.
                val skip = (expected - frame) * channels
                if (skip >= chunk.size) return
                chunk = chunk.copyOfRange(skip.toInt(), chunk.size)
                expected
            }
        }
        val added = Chunk(start, chunk, channels)
        source.chunks.addLast(added)
        source.nextFrame = added.end
    }

    /**
     * Mixes the next [frames] frames into the start of [out] and returns the
     * recording frame they start at. Frames nobody sent are silent.
     */
    @Synchronized
    fun read(out: ShortArray, frames: Int): Long {
        val from = readFrame
        val to = from + frames
        val sum = IntArray(frames * channels)
        for (source in sources) {
            while (source.chunks.isNotEmpty() && source.chunks.first().end <= from) {
                source.chunks.removeFirst()
            }
            for (chunk in source.chunks) {
                if (chunk.start >= to) break
                val first = maxOf(chunk.start, from)
                val last = minOf(chunk.end, to)
                var outIndex = ((first - from) * channels).toInt()
                var inIndex = ((first - chunk.start) * channels).toInt()
                repeat(((last - first) * channels).toInt()) {
                    sum[outIndex++] += chunk.data[inIndex++]
                }
            }
            while (source.chunks.isNotEmpty() && source.chunks.first().end <= to) {
                source.chunks.removeFirst()
            }
        }
        for (i in sum.indices) {
            out[i] = sum[i].coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        readFrame = to
        return from
    }

    private companion object {
        const val NONE = Long.MIN_VALUE
    }
}
