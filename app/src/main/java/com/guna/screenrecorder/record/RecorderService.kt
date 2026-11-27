package com.guna.screenrecorder.record

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.guna.screenrecorder.MainActivity
import com.guna.screenrecorder.R
import com.guna.screenrecorder.data.OutputFile
import com.guna.screenrecorder.data.Recordings
import com.guna.screenrecorder.overlay.FloatingControls
import com.guna.screenrecorder.settings.RecordingSettings
import com.guna.screenrecorder.settings.SettingsStore
import java.util.concurrent.Executors

/**
 * Runs a recording in the foreground, with a notification that has Pause and
 * Stop, and the floating button if it is turned on.
 *
 * Starting, pausing and stopping all run in order on one worker thread; the
 * notification and the floating button are changed on the main thread.
 */
class RecorderService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "recorder-control") }

    // Used only on the worker thread.
    private var projection: MediaProjection? = null
    private var recorder: ScreenRecorder? = null
    private var output: OutputFile? = null

    // Used only on the main thread.
    private var overlay: FloatingControls? = null
    private val ticker = object : Runnable {
        override fun run() {
            val status = RecorderState.status.value as? RecorderStatus.Recording ?: return
            overlay?.update(status.elapsedMs(), status.paused)
            main.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_PAUSE -> worker.execute { pauseRecording() }
            ACTION_RESUME -> worker.execute { resumeRecording() }
            ACTION_STOP -> worker.execute { stopRecording("Stop was tapped") }
            else -> worker.execute { if (recorder == null) finish() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(ticker)
        overlay?.hide()
        overlay = null
        worker.execute { if (recorder != null) stopRecording("the service was closed") }
        worker.shutdown()
        super.onDestroy()
    }

    private fun handleStart(intent: Intent) {
        val consent = IntentCompat.getParcelableExtra(intent, EXTRA_CONSENT, Intent::class.java)
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val soundAllowed = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val saved = SettingsStore.settings(this).value
        val settings = saved.copy(mic = saved.mic && soundAllowed, phoneSound = saved.phoneSound && soundAllowed)
        val busy = RecorderState.status.value != RecorderStatus.Idle

        createChannel()
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        // Android 10 has no microphone type; it lets a foreground service record anyway.
        if (settings.wantsSound && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        try {
            // Android needs this before getMediaProjection(), and within seconds of the start.
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(RecorderStatus.Starting), types)
        } catch (e: Exception) {
            RecorderState.say("Couldn't start recording: ${e.message}")
            if (!busy) worker.execute { finish() }
            return
        }
        if (busy) {
            refreshNotification()
            return
        }
        if (consent == null || resultCode != Activity.RESULT_OK) {
            worker.execute { finish() }
            return
        }
        RecorderState.set(RecorderStatus.Starting)
        worker.execute { startRecording(resultCode, consent, settings) }
    }

    private fun startRecording(resultCode: Int, consent: Intent, settings: RecordingSettings) {
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val projection = manager.getMediaProjection(resultCode, consent)
                ?: error("Screen recording wasn't allowed")
            this.projection = projection
            // Called when the user stops sharing from the system, or the screen locks.
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    worker.execute {
                        if (this@RecorderService.projection === projection) stopRecording("Android ended the screen capture")
                    }
                }
            }, main)

            val screen = screenMetrics()
            val (width, height) = VideoSize.target(screen.widthPixels, screen.heightPixels, settings.resolution.shortSide)
            val output = OutputFile.create(this)
            this.output = output
            val recorder = ScreenRecorder(
                projection,
                RecorderConfig(
                    width = width,
                    height = height,
                    dpi = screen.densityDpi,
                    fps = settings.fps,
                    bitrate = settings.quality.bitrate,
                    mic = settings.mic,
                    phoneSound = settings.phoneSound,
                ),
                output.descriptor.fileDescriptor,
            ) { error -> worker.execute { stopRecording("an error", error) } }
            recorder.start()
            this.recorder = recorder

            RecorderState.set(RecorderStatus.Recording(0, SystemClock.elapsedRealtime()))
            recorder.warnings.forEach(RecorderState::say)
            main.post {
                refreshNotification()
                if (settings.floatingButton) showOverlay()
                restartTicker()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Couldn't start recording", e)
            runCatching { projection?.stop() }
            projection = null
            output?.finish(keep = false)
            output = null
            RecorderState.say("Couldn't start recording: ${e.message}")
            finish()
        }
    }

    private fun pauseRecording() {
        val recorder = recorder ?: return
        val status = RecorderState.status.value as? RecorderStatus.Recording ?: return
        if (status.paused) return
        recorder.pause()
        Log.i(TAG, "Paused at ${formatDuration(status.elapsedMs())}")
        RecorderState.set(status.pausedAt(SystemClock.elapsedRealtime()))
        main.post { refreshNotification(); restartTicker() }
    }

    private fun resumeRecording() {
        val recorder = recorder ?: return
        val status = RecorderState.status.value as? RecorderStatus.Recording ?: return
        if (!status.paused) return
        recorder.resume()
        Log.i(TAG, "Resumed at ${formatDuration(status.elapsedMs())}")
        RecorderState.set(status.resumedAt(SystemClock.elapsedRealtime()))
        main.post { refreshNotification(); restartTicker() }
    }

    /** Updates the floating button now and then every half second. Main thread. */
    private fun restartTicker() {
        main.removeCallbacks(ticker)
        ticker.run()
    }

    private fun stopRecording(reason: String, error: Throwable? = null) {
        val recorder = recorder ?: return finish()
        this.recorder = null
        Log.i(TAG, "Stopping: $reason")
        RecorderState.set(RecorderStatus.Saving)
        main.post {
            main.removeCallbacks(ticker)
            overlay?.hide()
            overlay = null
            refreshNotification()
        }
        val playable = runCatching { recorder.stop() }.getOrDefault(false)
        val projection = projection
        this.projection = null
        runCatching { projection?.stop() }
        val saved = output?.finish(keep = playable)
        output = null
        Log.i(TAG, if (saved != null) "Saved $saved" else "Nothing playable was recorded; file removed")
        RecorderState.say(
            when {
                saved == null -> "The recording failed" + (error?.message?.let { ": $it" } ?: ".")
                error != null -> "Recording stopped by an error; saved what was recorded."
                else -> "Saved to ${Recordings.FOLDER}"
            },
        )
        finish()
    }

    /** Back to idle; takes the notification down and ends the service. */
    private fun finish() {
        RecorderState.set(RecorderStatus.Idle)
        main.post {
            main.removeCallbacks(ticker)
            overlay?.hide()
            overlay = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    // ---- Floating button ----

    private fun showOverlay() {
        if (overlay != null || !Settings.canDrawOverlays(this)) return
        overlay = runCatching {
            FloatingControls(
                overlayContext(),
                onTogglePause = {
                    val paused = (RecorderState.status.value as? RecorderStatus.Recording)?.paused == true
                    send(this, if (paused) ACTION_RESUME else ACTION_PAUSE)
                },
                onStop = { send(this, ACTION_STOP) },
            ).also { it.show() }
        }.getOrNull()
    }

    private fun overlayContext(): Context {
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            createDisplayContext(display).createWindowContext(
                android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null,
            )
        } else {
            this
        }
    }

    @Suppress("DEPRECATION") // getRealMetrics still gives the full screen size on every version.
    private fun screenMetrics(): DisplayMetrics {
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        return DisplayMetrics().also { display.getRealMetrics(it) }
    }

    // ---- Notification ----

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while the screen is being recorded"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun refreshNotification() {
        if (RecorderState.status.value == RecorderStatus.Idle) return
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(RecorderState.status.value))
    }

    private fun buildNotification(status: RecorderStatus): Notification {
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_record)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp)
        when (status) {
            is RecorderStatus.Recording -> {
                val elapsed = status.elapsedMs()
                if (status.paused) {
                    builder.setContentTitle("Recording paused")
                        .setContentText(formatDuration(elapsed))
                        .setShowWhen(false)
                        .addAction(R.drawable.ic_play, "Resume", actionIntent(ACTION_RESUME))
                } else {
                    builder.setContentTitle("Recording the screen")
                        .setUsesChronometer(true)
                        .setShowWhen(true)
                        .setWhen(System.currentTimeMillis() - elapsed)
                        .addAction(R.drawable.ic_pause, "Pause", actionIntent(ACTION_PAUSE))
                }
                builder.addAction(R.drawable.ic_stop, "Stop", actionIntent(ACTION_STOP))
            }
            RecorderStatus.Saving -> builder.setContentTitle("Saving the recording…")
            else -> builder.setContentTitle("Starting the recording…")
        }
        return builder.build()
    }

    private fun actionIntent(action: String): PendingIntent = PendingIntent.getService(
        this, action.hashCode(),
        Intent(this, RecorderService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val TAG = "RecorderService"
        private const val ACTION_START = "com.guna.screenrecorder.START"
        const val ACTION_PAUSE = "com.guna.screenrecorder.PAUSE"
        const val ACTION_RESUME = "com.guna.screenrecorder.RESUME"
        const val ACTION_STOP = "com.guna.screenrecorder.STOP"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_CONSENT = "consent"
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1

        /** Starts recording with the screen-capture consent the user just gave. */
        fun start(context: Context, resultCode: Int, consent: Intent) {
            val intent = Intent(context, RecorderService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_CONSENT, consent)
            ContextCompat.startForegroundService(context, intent)
        }

        /** Sends [ACTION_PAUSE], [ACTION_RESUME] or [ACTION_STOP] to a running recording. */
        fun send(context: Context, action: String) {
            context.startService(Intent(context, RecorderService::class.java).setAction(action))
        }
    }
}
