package com.guna.screenrecorder.record

import kotlin.math.min
import kotlin.math.roundToInt

object VideoSize {
    /**
     * The screen size scaled so its shorter side is at most [shortSide]
     * (null keeps the full screen size), keeping its shape. Both sides are even,
     * as video encoders need.
     */
    fun target(screenWidth: Int, screenHeight: Int, shortSide: Int?): Pair<Int, Int> {
        val screenShort = min(screenWidth, screenHeight)
        val scale = if (shortSide == null || shortSide >= screenShort) 1.0
        else shortSide.toDouble() / screenShort
        return even(screenWidth * scale) to even(screenHeight * scale)
    }

    /**
     * The largest size not above [width]×[height] that the encoder accepts:
     * tries it as is, then rounded down to multiples of 16, then 10% smaller steps.
     */
    fun fit(width: Int, height: Int, isSupported: (Int, Int) -> Boolean): Pair<Int, Int> {
        var w = width
        var h = height
        repeat(20) {
            if (isSupported(w, h)) return w to h
            val w16 = align16(w)
            val h16 = align16(h)
            if (isSupported(w16, h16)) return w16 to h16
            w = even(w * 0.9)
            h = even(h * 0.9)
        }
        return if (width <= height) 720 to 1280 else 1280 to 720
    }

    /** A bitrate that looks good for the size and frame rate, between 2 and 20 Mbps. */
    fun autoBitrate(width: Int, height: Int, fps: Int): Int =
        (width.toLong() * height * fps / 10).coerceIn(2_000_000, 20_000_000).toInt()

    private fun even(value: Double): Int = ((value / 2).roundToInt() * 2).coerceAtLeast(2)

    private fun align16(value: Int): Int = (value / 16 * 16).coerceAtLeast(16)
}
