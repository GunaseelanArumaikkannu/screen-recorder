package com.guna.screenrecorder.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.guna.screenrecorder.R
import com.guna.screenrecorder.record.formatDuration
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Recording controls over other apps: a pill with a red dot, the time, Pause and
 * Stop. A few seconds after the last touch it shrinks to a small faint dot, so
 * little of it shows in the video; tap the dot for the controls again. While
 * paused it stays open, as nothing is being recorded.
 *
 * Drag it anywhere; it settles on the nearer side and comes back to the same
 * side and height next time.
 *
 * Needs the "Display over other apps" permission. Main thread only.
 */
class FloatingControls(
    private val context: Context,
    private val onTogglePause: () -> Unit,
    private val onStop: () -> Unit,
) {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int): Int = (value * density).roundToInt()

    private var onRight = prefs.getBoolean(KEY_ON_RIGHT, true)
    private var expanded = true
    private var paused = false
    private var shown = false
    private val collapseLater = Runnable { if (root.isDragging) collapseSoon() else setExpanded(false) }

    private val dot = circle(RED)

    private val time = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        fontFeatureSettings = "tnum"
        text = formatDuration(0)
    }

    private val pauseButton = iconButton(R.drawable.ic_pause, "Pause") { onTogglePause() }
    private val stopButton = iconButton(R.drawable.ic_stop, "Stop") { onStop() }

    /** The open controls. */
    private val pill = LinearLayout(context).apply {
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

    /** The shrunk form: a faint 30 dp dot in a 44 dp touch area (the rest is see-through). */
    private val bubble = FrameLayout(context).apply {
        contentDescription = "Show recording controls"
        alpha = BUBBLE_ALPHA
        visibility = View.GONE
        addView(circle(BACKGROUND), FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER))
        addView(circle(RED), FrameLayout.LayoutParams(dp(10), dp(10), Gravity.CENTER))
        setOnClickListener { setExpanded(true) }
    }

    private val root = DragLayout(context).apply {
        addView(pill)
        addView(bubble, LinearLayout.LayoutParams(dp(44), dp(44)))
        onTouchDown = { if (expanded) collapseSoon() }
        // On the first layout, and whenever it opens or shrinks, keep it on its side.
        addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) placeOnSide()
        }
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = prefs.getInt(KEY_Y, dp(140))
    }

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
        root.onDragEnd = {
            onRight = params.x + root.width / 2 > usableSize().first / 2
            placeOnSide()
            prefs.edit().putBoolean(KEY_ON_RIGHT, onRight).putInt(KEY_Y, params.y).apply()
        }
        windowManager.addView(root, params)
        shown = true
        collapseSoon()
    }

    fun update(elapsedMs: Long, paused: Boolean) {
        time.text = formatDuration(elapsedMs)
        dot.alpha = if (paused) 0.35f else 1f
        pauseButton.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        pauseButton.contentDescription = if (paused) "Resume" else "Pause"
        if (paused != this.paused) {
            this.paused = paused
            if (paused) setExpanded(true) else collapseSoon()
        }
    }

    fun hide() {
        handler.removeCallbacks(collapseLater)
        if (!shown) return
        shown = false
        runCatching { windowManager.removeView(root) }
    }

    private fun setExpanded(value: Boolean) {
        expanded = value
        pill.visibility = if (value) View.VISIBLE else View.GONE
        bubble.visibility = if (value) View.GONE else View.VISIBLE
        if (value) collapseSoon() else handler.removeCallbacks(collapseLater)
    }

    /** Shrinks a few seconds from now, unless touched again or paused. */
    private fun collapseSoon() {
        handler.removeCallbacks(collapseLater)
        if (!paused) handler.postDelayed(collapseLater, COLLAPSE_AFTER_MS)
    }

    private fun placeOnSide() {
        val width = usableSize().first
        moveTo(if (onRight) width - root.width - dp(EDGE_MARGIN_DP) else dp(EDGE_MARGIN_DP), params.y)
    }

    /** Moves it, keeping all of it on the screen between the status bar and the navigation bar. */
    private fun moveTo(x: Int, y: Int) {
        val (width, height) = usableSize()
        params.x = x.coerceIn(0, maxOf(0, width - root.width))
        params.y = y.coerceIn(0, maxOf(0, height - root.height))
        if (shown) windowManager.updateViewLayout(root, params)
    }

    /** The area overlay windows are laid out in: the screen without the status and navigation bars. */
    private fun usableSize(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            (metrics.bounds.width() - bars.left - bars.right) to (metrics.bounds.height() - bars.top - bars.bottom)
        } else {
            context.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        }

    private fun circle(color: Int) = View(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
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
        var onTouchDown: (() -> Unit)? = null
        var onDragStart: (() -> Unit)? = null
        var onDrag: ((Int, Int) -> Unit)? = null
        var onDragEnd: (() -> Unit)? = null
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var lastDownTime = -1L
        private var dragging = false

        val isDragging: Boolean get() = dragging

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
            // A touch that no child takes arrives twice (onInterceptTouchEvent, then
            // onTouchEvent); only handle it once.
            if (event.downTime == lastDownTime) return
            lastDownTime = event.downTime
            downX = event.rawX
            downY = event.rawY
            dragging = false
            onTouchDown?.invoke()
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
        const val BUBBLE_ALPHA = 0.6f
        const val EDGE_MARGIN_DP = 6
        const val COLLAPSE_AFTER_MS = 3_000L
        const val PREFS = "floating_button"
        const val KEY_ON_RIGHT = "on_right"
        const val KEY_Y = "y"
    }
}
