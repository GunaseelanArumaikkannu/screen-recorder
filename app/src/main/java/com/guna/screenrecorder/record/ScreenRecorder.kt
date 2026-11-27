package com.guna.screenrecorder.record

import android.annotation.SuppressLint
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Bundle
import android.util.Log
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.abs

data class RecorderConfig(
    val width: Int,
    val height: Int,
    val dpi: Int,
    val fps: Int,
    /** Null picks a bitrate from the size and frame rate. */
    val bitrate: Int?,
    val mic: Boolean,
    val phoneSound: Boolean,
)

/**
 * Records the screen of [projection] into an MP4 at [output]: H.264 video from a
 * virtual display, plus AAC sound mixed from the microphone and/or the phone's
 * own sound. Pausing cuts the paused stretch out of the file.
 *
 * Threads: [FrameRenderer] feeds the video encoder a steady frame rate, one
 * thread drains the video encoder, one mixes and encodes the sound, and one per
 * sound source reads from it. [start], [pause], [resume] and [stop] are called
 * from one control thread.
 */
class ScreenRecorder(
    private val projection: MediaProjection,
    private val config: RecorderConfig,
    private val output: FileDescriptor,
    private val onError: (Throwable) -> Unit,
) {
    /** Problems that did not stop the recording, e.g. the microphone was busy. */
    val warnings = mutableListOf<String>()

    private val clock = PauseClock()
    private val threads = mutableListOf<Thread>()
    private val sources = mutableListOf<AudioSource>()
    private var mixer: AudioMixer? = null
    private var muxer: SafeMuxer? = null
    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var renderer: FrameRenderer? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var videoWidth = 0
    private var videoHeight = 0
    private var videoFps = 30

    @Volatile
    private var stopRequested = false

    fun start() {
        try {
            openAudioSources()
            startVideoEncoder()
            if (sources.isNotEmpty()) startAudioEncoder()
            val muxer = SafeMuxer(output, if (audioCodec != null) 2 else 1)
            this.muxer = muxer
            val renderer = FrameRenderer(inputSurface!!, videoWidth, videoHeight, videoFps, clock)
            this.renderer = renderer
            clock.start(nowUs())
            virtualDisplay = projection.createVirtualDisplay(
                "ScreenRecorder", videoWidth, videoHeight, config.dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, renderer.inputSurface, null, null,
            )
            renderer.start()
            sources.forEach { it.start() }
            threads += guardedThread("video-encoder") { videoLoop(muxer) }
            audioCodec?.let { codec -> threads += guardedThread("audio-encoder") { audioLoop(codec, muxer) } }
        } catch (e: Throwable) {
            shutDown()
            throw e
        }
    }

    /** The renderer stops sending frames and the sound stops being kept, so the gap is cut out. */
    fun pause() {
        clock.pause(nowUs())
    }

    fun resume() {
        clock.resume(nowUs())
        // Start the part after the pause with a key frame, so seeking to it is quick.
        videoCodec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
    }

    /** Stops and closes the file; blocks until done. True if the file is playable. */
    fun stop(): Boolean = shutDown()

    private fun shutDown(): Boolean {
        // A last frame first, so the video runs as long as the sound.
        runCatching { renderer?.finish() }
        stopRequested = true
        sources.forEach { it.stop() }
        threads.forEach { it.join(THREAD_JOIN_MS) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { renderer?.release() }
        renderer = null
        for (codec in listOfNotNull(videoCodec, audioCodec)) {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
        videoCodec = null
        audioCodec = null
        runCatching { inputSurface?.release() }
        inputSurface = null
        return muxer?.finish() ?: false
    }

    // ---- Video ----

    private fun startVideoEncoder() {
        val codec = MediaCodec.createEncoderByType(VIDEO_MIME)
        videoCodec = codec
        val caps = codec.codecInfo.getCapabilitiesForType(VIDEO_MIME).videoCapabilities
            ?: error("This phone's video encoder reported no video settings")
        val (width, height) = VideoSize.fit(config.width, config.height) { w, h -> caps.isSizeSupported(w, h) }
        videoWidth = width
        videoHeight = height
        videoFps = if (caps.areSizeAndRateSupported(width, height, config.fps.toDouble())) {
            config.fps
        } else {
            warnings += "This phone can't record ${config.fps} fps at this size, so it records 30 fps."
            30
        }
        val fps = videoFps
        val bitrate = caps.bitrateRange.clamp(config.bitrate ?: VideoSize.autoBitrate(width, height, fps))
        Log.i(TAG, "Video ${width}x$height, $fps fps, ${bitrate / 1000} kbps, encoder ${codec.name}")
        val format = MediaFormat.createVideoFormat(VIDEO_MIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = codec.createInputSurface()
        codec.start()
    }

    private fun videoLoop(muxer: SafeMuxer) {
        val codec = videoCodec ?: return
        val info = MediaCodec.BufferInfo()
        var track = -1
        var lastPts = -1L
        var endSent = false
        var giveUpAt = Long.MAX_VALUE
        while (true) {
            if (stopRequested && !endSent) {
                runCatching { codec.signalEndOfInputStream() }
                endSent = true
                giveUpAt = nowUs() + END_TIMEOUT_US
            }
            if (nowUs() > giveUpAt) break
            val index = codec.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                continue
            }
            if (index < 0) continue
            val isEnd = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (!isConfig && info.size > 0 && track >= 0) {
                // The renderer already stamps frames with their recording time.
                val pts = if (info.presentationTimeUs > lastPts) info.presentationTimeUs else lastPts + 1
                info.presentationTimeUs = pts
                muxer.write(track, codec.getOutputBuffer(index)!!, info)
                lastPts = pts
            }
            codec.releaseOutputBuffer(index, false)
            if (isEnd) break
        }
    }

    // ---- Sound ----

    private fun openAudioSources() {
        if (config.phoneSound) {
            openSource("the phone's sound", channels = 2) { format ->
                val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                AudioRecord.Builder().setAudioFormat(format).setAudioPlaybackCaptureConfig(capture)
            }
        }
        if (config.mic) {
            openSource("the microphone", channels = 1) { format ->
                AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC).setAudioFormat(format)
            }
        }
        if (sources.isNotEmpty()) mixer = AudioMixer(CHANNELS, TOLERANCE_FRAMES, sources.size)
    }

    // The service turns sound on only once RECORD_AUDIO is granted.
    @SuppressLint("MissingPermission")
    private fun openSource(name: String, channels: Int, builder: (AudioFormat) -> AudioRecord.Builder) {
        val mask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(mask)
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, mask, AudioFormat.ENCODING_PCM_16BIT)
        val bufferBytes = maxOf(minBuffer, CAPTURE_FRAMES * channels * 2) * 4
        val record = try {
            builder(format).setBufferSizeInBytes(bufferBytes).build()
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't open $name", e)
            warnings += "Couldn't record $name (${e.message})."
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            Log.w(TAG, "Couldn't open $name: not initialized")
            warnings += "Couldn't record $name."
            return
        }
        Log.i(TAG, "Recording $name")
        sources += AudioSource(sources.size, name, record, channels)
    }

    private fun startAudioEncoder() {
        try {
            val format = MediaFormat.createAudioFormat(AUDIO_MIME, SAMPLE_RATE, CHANNELS).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            }
            val codec = MediaCodec.createEncoderByType(AUDIO_MIME)
            audioCodec = codec
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start the sound encoder", e)
            warnings += "Couldn't record sound (${e.message})."
            runCatching { audioCodec?.release() }
            audioCodec = null
            sources.forEach { it.stop() }
            sources.clear()
            mixer = null
        }
    }

    private fun audioLoop(codec: MediaCodec, muxer: SafeMuxer) {
        val mixer = mixer ?: return
        val info = MediaCodec.BufferInfo()
        val pcm = ShortArray(AUDIO_CHUNK_FRAMES * CHANNELS)
        var track = -1
        var produced = 0L
        var inputEnded = false
        var giveUpAt = Long.MAX_VALUE
        while (true) {
            var fed = false
            if (!inputEnded) {
                val stopping = stopRequested
                if (stopping && giveUpAt == Long.MAX_VALUE) giveUpAt = nowUs() + END_TIMEOUT_US
                // Mix a little behind real time so every source's samples have arrived.
                val due = clock.recordingNowUs(nowUs()) * SAMPLE_RATE / 1_000_000 -
                    if (stopping) 0 else MIX_DELAY_FRAMES
                if (due - produced >= AUDIO_CHUNK_FRAMES) {
                    val index = codec.dequeueInputBuffer(0)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index)!!
                        buffer.clear()
                        val frames = minOf(AUDIO_CHUNK_FRAMES, buffer.capacity() / BYTES_PER_FRAME)
                        mixer.read(pcm, frames)
                        buffer.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, 0, frames * CHANNELS)
                        codec.queueInputBuffer(index, 0, frames * BYTES_PER_FRAME, framesToUs(produced), 0)
                        produced += frames
                        fed = true
                    }
                } else if (stopping) {
                    val index = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (index >= 0) {
                        codec.queueInputBuffer(index, 0, 0, framesToUs(produced), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEnded = true
                    }
                }
            }
            if (nowUs() > giveUpAt) break
            val index = codec.dequeueOutputBuffer(info, if (fed) 0 else IDLE_WAIT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                continue
            }
            if (index < 0) continue
            val isEnd = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (!isConfig && info.size > 0 && track >= 0) {
                muxer.write(track, codec.getOutputBuffer(index)!!, info)
            }
            codec.releaseOutputBuffer(index, false)
            if (isEnd) break
        }
    }

    private inner class AudioSource(
        private val index: Int,
        private val name: String,
        private val record: AudioRecord,
        private val channels: Int,
    ) {
        private var thread: Thread? = null

        // For the log at the end: how much sound arrived, and how loud it got.
        @Volatile private var framesKept = 0L
        @Volatile private var peak = 0

        fun start() {
            record.startRecording()
            thread = guardedThread("audio-capture-$index") { captureLoop() }
        }

        private fun captureLoop() {
            val mixer = mixer ?: return
            val buffer = ShortArray(CAPTURE_FRAMES * channels)
            while (!stopRequested) {
                val read = record.read(buffer, 0, buffer.size)
                if (read == AudioRecord.ERROR_DEAD_OBJECT) break
                if (read <= 0) {
                    Thread.sleep(5)
                    continue
                }
                val frames = read / channels
                val capturedAt = nowUs() - frames * 1_000_000L / SAMPLE_RATE
                val recordingUs = clock.recordingUsOf(capturedAt) ?: continue
                mixer.write(index, recordingUs * SAMPLE_RATE / 1_000_000, toStereo(buffer, frames, channels))
                framesKept += frames
                for (i in 0 until read) {
                    val level = abs(buffer[i].toInt())
                    if (level > peak) peak = level
                }
            }
        }

        fun stop() {
            runCatching { record.stop() }
            thread?.join(THREAD_JOIN_MS)
            record.release()
            Log.i(
                TAG,
                "$name: %.1f s of sound kept, loudest %.0f%%".format(
                    framesKept.toDouble() / SAMPLE_RATE, peak * 100.0 / Short.MAX_VALUE,
                ),
            )
        }
    }

    private fun guardedThread(name: String, body: () -> Unit): Thread = thread(name = name) {
        try {
            body()
        } catch (e: Throwable) {
            if (stopRequested) {
                Log.w(TAG, "$name: error while stopping", e)
            } else {
                Log.e(TAG, "$name failed", e)
                onError(e)
            }
        }
    }

    companion object {
        private const val TAG = "ScreenRecorder"
        private const val VIDEO_MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val AUDIO_MIME = MediaFormat.MIMETYPE_AUDIO_AAC
        private const val SAMPLE_RATE = 44_100
        private const val CHANNELS = 2
        private const val BYTES_PER_FRAME = CHANNELS * 2
        private const val AUDIO_BITRATE = 128_000
        private const val CAPTURE_FRAMES = 1024
        private const val AUDIO_CHUNK_FRAMES = 1024
        private const val MIX_DELAY_FRAMES = SAMPLE_RATE / 5L // 200 ms
        private const val TOLERANCE_FRAMES = SAMPLE_RATE / 25L // 40 ms
        private const val DEQUEUE_TIMEOUT_US = 10_000L
        private const val IDLE_WAIT_US = 5_000L
        private const val END_TIMEOUT_US = 3_000_000L
        private const val THREAD_JOIN_MS = 4_000L

        private fun nowUs(): Long = System.nanoTime() / 1000

        private fun framesToUs(frames: Long): Long = frames * 1_000_000 / SAMPLE_RATE

        /** Mono samples are copied to both channels; stereo is passed through. */
        internal fun toStereo(buffer: ShortArray, frames: Int, channels: Int): ShortArray {
            if (channels == 2) return buffer.copyOf(frames * 2)
            val out = ShortArray(frames * 2)
            for (i in 0 until frames) {
                out[2 * i] = buffer[i]
                out[2 * i + 1] = buffer[i]
            }
            return out
        }
    }
}
