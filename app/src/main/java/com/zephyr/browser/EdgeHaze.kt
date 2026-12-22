package com.zephyr.browser

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils

/**
 * The veil at the top or bottom edge of the screen: what is on screen goes on
 * beneath it and fades into [color] toward the edge, so the clock, the address
 * bar and the navigation buttons stay readable.
 */
class EdgeHaze(private val atTop: Boolean, private val fadePx: Int) : Drawable() {

    private val paint = Paint()

    /** 0 = no veil. */
    var color: Int = 0
        set(v) { if (field != v) { field = v; rebuild() } }

    /** Height of the bars it lies under, px. */
    var barHeight: Int = 0
        set(v) { if (field != v) { field = v; rebuild() } }

    /** 1 (barely there) .. 10 (nearly solid at the edge). */
    var strength: Int = 7
        set(v) { if (field != v) { field = v; rebuild() } }

    private val reach: Int get() = barHeight + fadePx

    private fun rebuild() {
        paint.shader = null
        if (color != 0 && barHeight > 0 && !bounds.isEmpty) {
            val edge = (if (atTop) bounds.top else bounds.bottom).toFloat()
            val inner = if (atTop) edge + reach else edge - reach
            paint.color = OPAQUE
            paint.shader = LinearGradient(0f, inner, 0f, edge,
                intArrayOf(shade(0f), shade(0.55f), shade(0.9f), shade(1f)),
                floatArrayOf(0f, 0.3f, 0.6f, 1f), Shader.TileMode.CLAMP)
        }
        invalidateSelf()
    }

    private fun shade(part: Float) =
        ColorUtils.setAlphaComponent(color, (part * strength.coerceIn(1, 10) * 25.5f).toInt())

    override fun onBoundsChange(b: Rect) = rebuild()

    override fun draw(c: Canvas) {
        if (color == 0 || barHeight <= 0) return
        val top = if (atTop) bounds.top else bounds.bottom - reach
        c.drawRect(bounds.left.toFloat(), top.toFloat(), bounds.right.toFloat(), (top + reach).toFloat(), paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object { const val OPAQUE = 0xFF000000.toInt() }
}
