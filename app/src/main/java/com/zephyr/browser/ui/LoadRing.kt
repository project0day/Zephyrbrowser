package com.zephyr.browser.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.os.SystemClock
import androidx.core.graphics.ColorUtils
import com.zephyr.browser.ThemePalette
import kotlin.math.exp
import kotlin.math.min

/**
 * Page load as a light on the outline of the floating address bar: it leaves the
 * middle of the top edge both ways and closes at the bottom. The gradient flows
 * along it while the page loads. It is the bar's foreground, so it takes no place,
 * and it redraws itself only between [show] and the end of the closing fade.
 */
class LoadRing(private val density: Float, private val cornerRadius: Float) : Drawable() {

    /** The gradient flows; off = one still color. */
    var flowing = true

    private var color = 0
    private var target = 0f
    private var shown = 0f
    private var active = false
    private var lastFrame = 0L
    private var closedAt = 0L

    private val half = Path()        // the right half, from the middle of the top to the middle of the bottom
    private val part = Path()
    private val measure = PathMeasure()
    private val head = FloatArray(2)
    private val turn = Matrix()
    private var sweep: SweepGradient? = null

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val spark = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Load at [fraction] (0..1) in [base]; the light glides there. */
    fun show(fraction: Float, base: Int) {
        if (!active || closing) {
            active = true
            shown = 0f
            target = 0f
            closedAt = 0L
            lastFrame = SystemClock.uptimeMillis()
        }
        target = maxOf(target, fraction.coerceIn(0f, 0.97f))
        if (base != color) { color = base; buildShaders() }
        invalidateSelf()
    }

    /** The page is loaded: the ring closes and fades. */
    fun finish() {
        if (!active) return
        target = 1f
        invalidateSelf()
    }

    fun hide() {
        if (!active) return
        active = false
        invalidateSelf()
    }

    private val closing get() = target >= 1f

    override fun onBoundsChange(bounds: Rect) {
        val inset = CORE_DP * density / 2f
        val box = RectF(bounds).apply { inset(inset, inset) }
        val r = min(cornerRadius - inset, box.height() / 2f).coerceAtLeast(0f)
        half.reset()
        half.moveTo(box.centerX(), box.top)
        half.lineTo(box.right - r, box.top)
        half.arcTo(box.right - 2 * r, box.top, box.right, box.top + 2 * r, -90f, 90f, false)
        half.lineTo(box.right, box.bottom - r)
        half.arcTo(box.right - 2 * r, box.bottom - 2 * r, box.right, box.bottom, 0f, 90f, false)
        half.lineTo(box.centerX(), box.bottom)
        measure.setPath(half, false)
        buildShaders()
    }

    private fun buildShaders() {
        if (bounds.isEmpty || color == 0) return
        val light = ThemePalette.mix(color, WHITE, 0.45f)
        sweep = SweepGradient(bounds.exactCenterX(), bounds.exactCenterY(),
            intArrayOf(color, hueShifted(55f), light, hueShifted(-45f), color), null)
        spark.shader = RadialGradient(0f, 0f, SPARK_DP * density,
            intArrayOf(WHITE, ColorUtils.setAlphaComponent(light, 0x99), ColorUtils.setAlphaComponent(light, 0)),
            floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP)
    }

    private fun hueShifted(by: Float): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[0] = (hsl[0] + by + 360f) % 360f
        return ColorUtils.HSLToColor(hsl)
    }

    override fun draw(canvas: Canvas) {
        if (!active || bounds.isEmpty) return
        val now = SystemClock.uptimeMillis()
        advance(now)
        val fade = if (closedAt == 0L) 1f else 1f - (now - closedAt) / FADE_MS
        if (fade <= 0f) { active = false; return }

        part.rewind()
        measure.getSegment(0f, measure.length * shown, part, true)
        measure.getPosTan(measure.length * shown, head, null)
        paintFor(now)
        drawHalf(canvas, fade)
        canvas.save()
        canvas.scale(-1f, 1f, bounds.exactCenterX(), 0f)
        drawHalf(canvas, fade)
        canvas.restore()

        if (flowing || shown < target || closing) invalidateSelf()
    }

    private fun advance(now: Long) {
        val dt = (now - lastFrame).coerceIn(0L, 64L) / 1000f
        lastFrame = now
        shown += (target - shown) * (1f - exp(-dt * if (closing) 14f else 6f))
        if (target - shown < 0.004f) shown = target
        if (closing && shown == 1f && closedAt == 0L) closedAt = now
    }

    private fun paintFor(now: Long) {
        val gradient = sweep
        if (!flowing || gradient == null) { line.shader = null; line.color = color; return }
        turn.setRotate(now % TURN_MS * 360f / TURN_MS, bounds.exactCenterX(), bounds.exactCenterY())
        // squeezed to the bar's shape, or all the colors would pass on its short sides
        turn.postScale(1f, bounds.height() / bounds.width().toFloat(), bounds.exactCenterX(), bounds.exactCenterY())
        gradient.setLocalMatrix(turn)
        line.shader = gradient
    }

    private fun drawHalf(canvas: Canvas, fade: Float) {
        fun stroke(widthDp: Float, alpha: Int) {
            line.strokeWidth = widthDp * density
            line.alpha = (alpha * fade).toInt()
            canvas.drawPath(part, line)
        }
        if (flowing) { stroke(9f, 0x1C); stroke(5.5f, 0x38) }
        stroke(CORE_DP, 0xFF)
        if (flowing && closedAt == 0L) {
            canvas.save()
            canvas.translate(head[0], head[1])
            canvas.drawCircle(0f, 0f, SPARK_DP * density, spark)
            canvas.restore()
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val CORE_DP = 2.5f
        const val SPARK_DP = 7f
        const val TURN_MS = 2400L
        const val FADE_MS = 380f
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}
