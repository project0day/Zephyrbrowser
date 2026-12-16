package com.zephyr.browser.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import com.zephyr.browser.ThemePalette

/**
 * v1.9.22 (setting «Анимированная полоса загрузки»): the page-load line as a
 * gradient of the accent with a highlight that runs along it and a glowing head.
 * A ProgressBar draws it with the progress as the drawable's level (0..10000);
 * while the page loads it re-draws itself every frame to move the highlight —
 * a hidden bar is not drawn, so nothing runs once the page is loaded.
 */
class GlowProgressDrawable(private val accent: Int) : Drawable() {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG)
    private val head = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val light = ThemePalette.mix(accent, 0xFFFFFFFF.toInt(), 0.45f)
    private val start = (accent and 0x00FFFFFF) or 0x99000000.toInt()

    override fun onLevelChange(level: Int): Boolean { invalidateSelf(); return true }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val w = b.width() * (level / 10000f)
        if (w <= 0f) return
        val h = b.height().toFloat()
        val r = h / 2f
        rect.set(b.left.toFloat(), b.top.toFloat(), b.left + w, b.bottom.toFloat())

        // body: fades in from the left, full accent at the head
        fill.shader = LinearGradient(rect.left, 0f, rect.right, 0f, start, accent, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, r, r, fill)

        // a highlight sweeping left → right over the filled part
        val period = 1100L
        val t = (SystemClock.uptimeMillis() % period) / period.toFloat()
        val band = (b.width() * 0.22f).coerceAtLeast(h * 8)
        val x = rect.left - band + (w + band) * t
        shine.shader = LinearGradient(x, 0f, x + band, 0f,
            intArrayOf(0x00FFFFFF, (light and 0x00FFFFFF) or 0xCC000000.toInt(), 0x00FFFFFF),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        canvas.save()
        canvas.clipRect(rect)
        canvas.drawRect(rect, shine)
        canvas.restore()

        // glowing head at the leading edge
        val hr = h * 3f
        head.shader = RadialGradient(rect.right, rect.centerY(), hr,
            intArrayOf((light and 0x00FFFFFF) or 0xFF000000.toInt(), 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(rect.right - r, rect.centerY(), hr, head)

        if (level in 1..9999) invalidateSelf()
    }

    override fun setAlpha(alpha: Int) { fill.alpha = alpha; shine.alpha = alpha; head.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
