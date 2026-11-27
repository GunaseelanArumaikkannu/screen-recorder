package com.guna.screenrecorder.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.guna.screenrecorder.R
import com.guna.screenrecorder.record.formatDuration
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A small pill over other apps while recording: a red dot, the time, Pause and
 * Stop. Drag it anywhere. It shows up in the recording too, as Android has no
 * way to leave one window out of a screen recording.
 *
 * Needs the "Display over other apps" permission. Main thread only.
 */
class FloatingControls(
    private val context: Context,
    private val onTogglePause: () -> Unit,
    private val onStop: () -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).roundToInt()

    private val dot = View(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(RED)
        }
    }

    private val time = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        fontFeatureSettings = "tnum"
        text = formatDuration(0)
    }

    private val pauseButton = iconButton(R.drawable.ic_pause, "Pause") { onTogglePause() }
    private val stopButton = iconButton(R.drawable.ic_stop, "Stop") { onStop() }

    private val root = DragLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(BACKGROUND)
        }
        setPadding(dp(14), dp(4), dp(4), dp(4))
        addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { marginEnd = dp(8) })
        addView(time)
        addView(pauseButton, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(6) })
        addView(stopButton, LinearLayout.LayoutParams(dp(40), dp(40)))
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(12)
        y = dp(140)
    }

    private var shown = false

    fun show() {
        if (shown) return
        var startX = 0
        var startY = 0
        root.onDragStart = {
            startX = params.x
            startY = params.y
        }
        // Placed from where the drag began, not step by step, so touch-position
        // errors can't add up (on some phones they grow as the window moves).
        root.onDrag = { dx, dy -> moveTo(startX + dx, startY + dy) }
        root.onDragEnd = { snapToSide() }
        windowManager.addView(root, params)
        shown = true
    }

    /** Moves the pill, keeping all of it on the screen. */
    private fun moveTo(x: Int, y: Int) {
        val (screenWidth, screenHeight) = screenSize()
        params.x = x.coerceIn(0, maxOf(0, screenWidth - root.width))
        params.y = y.coerceIn(0, maxOf(0, screenHeight - root.height))
        if (shown) windowManager.updateViewLayout(root, params)
    }

    /** After a drag, slides to the nearer side of the screen, out of the way. */
    private fun snapToSide() {
        val (screenWidth, _) = screenSize()
        val nearLeft = params.x + root.width / 2 < screenWidth / 2
        moveTo(if (nearLeft) dp(12) else screenWidth - root.width - dp(12), params.y)
    }

    private fun screenSize(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            context.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        }

    fun update(elapsedMs: Long, paused: Boolean) {
        time.text = formatDuration(elapsedMs)
        dot.alpha = if (paused) 0.35f else 1f
        pauseButton.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        pauseButton.contentDescription = if (paused) "Resume" else "Pause"
    }

    fun hide() {
        if (!shown) return
        shown = false
        runCatching { windowManager.removeView(root) }
    }

    private fun iconButton(icon: Int, label: String, onClick: () -> Unit) = ImageView(context).apply {
        setImageResource(icon)
        contentDescription = label
        scaleType = ImageView.ScaleType.CENTER
        background = RippleDrawable(
            ColorStateList.valueOf(0x33FFFFFF),
            null,
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) },
        )
        setOnClickListener { onClick() }
    }

    /**
     * A row that can be dragged by any part of it; taps still reach the buttons.
     * [onDrag] gets how far the finger is from where the drag began.
     */
    private class DragLayout(context: Context) : LinearLayout(context) {
        var onDragStart: (() -> Unit)? = null
        var onDrag: ((Int, Int) -> Unit)? = null
        var onDragEnd: (() -> Unit)? = null
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var dragging = false

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> startTouch(event)
                MotionEvent.ACTION_MOVE -> if (!dragging && movedPastSlop(event)) beginDrag()
            }
            return dragging
        }

        @SuppressLint("ClickableViewAccessibility") // The row itself has no click action.
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> startTouch(event)
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && movedPastSlop(event)) beginDrag()
                    if (dragging) {
                        onDrag?.invoke((event.rawX - downX).roundToInt(), (event.rawY - downY).roundToInt())
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) onDragEnd?.invoke()
                    dragging = false
                }
            }
            return true
        }

        private fun startTouch(event: MotionEvent) {
            downX = event.rawX
            downY = event.rawY
            dragging = false
        }

        private fun movedPastSlop(event: MotionEvent) =
            abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop

        private fun beginDrag() {
            dragging = true
            onDragStart?.invoke()
        }
    }

    private companion object {
        const val RED = 0xFFFF5252.toInt()
        const val BACKGROUND = 0xE6202124.toInt()
    }
}
