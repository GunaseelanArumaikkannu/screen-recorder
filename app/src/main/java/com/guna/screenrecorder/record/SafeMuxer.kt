package com.guna.screenrecorder.record

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * MediaMuxer shared by the video and audio threads. MediaMuxer can only start
 * once every track is added, so samples that arrive earlier are held until then.
 */
class SafeMuxer(fd: FileDescriptor, private val trackCount: Int) {
    private class Held(val track: Int, val data: ByteBuffer, val info: MediaCodec.BufferInfo)

    private val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val held = ArrayList<Held>()
    private var tracksAdded = 0
    private var started = false
    private var finished = false
    private var samplesWritten = 0

    @Synchronized
    fun addTrack(format: MediaFormat): Int {
        val track = muxer.addTrack(format)
        tracksAdded++
        if (tracksAdded == trackCount) {
            muxer.start()
            started = true
            for (sample in held) muxer.writeSampleData(sample.track, sample.data, sample.info)
            samplesWritten += held.size
            held.clear()
        }
        return track
    }

    @Synchronized
    fun write(track: Int, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (finished) return
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        if (started) {
            muxer.writeSampleData(track, buffer, info)
            samplesWritten++
        } else if (held.size < MAX_HELD) {
            val copy = ByteBuffer.allocateDirect(info.size).put(buffer)
            copy.flip()
            val copyInfo = MediaCodec.BufferInfo().apply {
                set(0, info.size, info.presentationTimeUs, info.flags)
            }
            held += Held(track, copy, copyInfo)
        }
    }

    /** Closes the file. Returns true if it holds a playable recording. */
    @Synchronized
    fun finish(): Boolean {
        if (finished) return false
        finished = true
        val ok = started && samplesWritten > 0 && runCatching { muxer.stop() }.isSuccess
        runCatching { muxer.release() }
        return ok
    }

    private companion object {
        const val MAX_HELD = 500
    }
}
