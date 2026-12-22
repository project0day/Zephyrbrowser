package com.zephyr.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import kotlin.math.abs

/** Pictures of what a view shows: drawing one, and judging what is on it. */
object PageShot {

    /** The visible part of [v], [width] px wide; null when it is not on screen
     *  (a detached WebView draws an empty frame). */
    fun of(v: View, width: Int, config: Bitmap.Config = Bitmap.Config.ARGB_8888): Bitmap? {
        if (!v.isAttachedToWindow || v.width <= 0 || v.height <= 0) return null
        return try {
            val s = width.toFloat() / v.width
            val h = (v.height * s).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(width, h, config)
            // View.draw leaves the view's own scroll to its parent: without it the
            // picture of a scrolled page is shifted down by that much, mostly empty
            v.draw(Canvas(bmp).apply { scale(s, s); translate(-v.scrollX.toFloat(), -v.scrollY.toFloat()) })
            bmp
        } catch (_: Throwable) { null }
    }

    /**
     * Whether [b] is one flat color: the page is not painted yet, or a video
     * surface covers it. With [minDetail] a picture that is flat but for that
     * share of its area (a lone icon on black) counts as blank too.
     */
    fun isBlank(b: Bitmap, minDetail: Float = 0f): Boolean {
        val cols = 14; val rows = 24
        val seen = HashMap<Int, Int>()
        for (r in 0 until rows) for (c in 0 until cols) {
            val p = b.getPixel((c * b.width + b.width / 2) / cols, (r * b.height + b.height / 2) / rows)
            val shade = p and 0xE0E0E0
            seen[shade] = (seen[shade] ?: 0) + 1
        }
        return 1f - seen.values.max().toFloat() / (cols * rows) <= minDetail
    }

    /**
     * The top of the [cropH] px high strip of [b] that says the most about the
     * page. The head of the page is preferred, unless it is empty (a dark player,
     * a blank banner) and the detail is further down.
     */
    fun detailTop(b: Bitmap, cropH: Int): Int {
        val room = b.height - cropH
        if (room <= 0) return 0
        val w = 24
        val h = (b.height * w / b.width).coerceAtLeast(2)
        val small = Bitmap.createScaledBitmap(b, w, h, true)
        val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        val score = FloatArray(h) { y ->
            var sum = 0
            for (x in 1 until w) sum += distance(px[y * w + x], px[y * w + x - 1])
            sum.toFloat()
        }
        val win = (cropH * h / b.height).coerceIn(1, h)
        var best = 0
        var bestScore = -1f
        for (top in 0..h - win) {
            var s = 0f
            for (y in top until top + win) s += score[y]
            s *= 1f - 0.5f * top / h
            if (s > bestScore) { bestScore = s; best = top }
        }
        return (best * b.height / h).coerceIn(0, room)
    }

    private fun distance(a: Int, b: Int): Int =
        abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))
}
