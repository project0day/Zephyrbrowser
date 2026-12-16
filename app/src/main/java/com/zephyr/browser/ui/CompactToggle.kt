package com.zephyr.browser.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * v1.9.22 (user: «тумблер в меню обрезан наполовину»): a small on/off pill for
 * dense rows such as the browser menu, where the row itself is the touch target.
 * The Material switch insists on a 48dp touch height; shrinking it with scale and
 * negative margins clipped it. This view simply IS the size it draws: no hacks.
 * It is display-only — the owning row toggles the state and calls [setChecked].
 */
class CompactToggle(
    context: Context,
    private val onColor: Int,
    private val offTrack: Int,
    private val offThumb: Int,
) : View(context) {

    private val density = resources.displayMetrics.density
    private val wPx = (34 * density).toInt()
    private val hPx = (20 * density).toInt()
    private val inset = 3 * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    /** 0 = off, 1 = on; animated between. */
    private var pos = 0f
    private var anim: ValueAnimator? = null

    var isChecked: Boolean = false
        private set

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setChecked(checked: Boolean, animate: Boolean = false) {
        if (checked == isChecked && anim == null) return
        isChecked = checked
        anim?.cancel()
        val target = if (checked) 1f else 0f
        if (!animate || !isAttachedToWindow) {
            anim = null; pos = target; invalidate(); return
        }
        anim = ValueAnimator.ofFloat(pos, target).apply {
            duration = 160
            addUpdateListener { pos = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { anim = null }
            })
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(wPx, hPx)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        // track
        paint.color = blend(offTrack, onColor, pos)
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, h / 2, h / 2, paint)
        // thumb
        val r = h / 2 - inset
        val cx = (h / 2) + (w - h) * pos
        paint.color = blend(offThumb, 0xFFFFFFFF.toInt(), pos)
        canvas.drawCircle(cx, h / 2, r, paint)
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = ((a shr s and 0xFF) + ((b shr s and 0xFF) - (a shr s and 0xFF)) * t).toInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
