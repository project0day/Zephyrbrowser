package com.zephyr.browser.ui

import android.content.Context
import android.widget.FrameLayout
import kotlin.math.max
import kotlin.math.min

/**
 * v1.9.23 (user: «ютуб в плавающем: нажал плей — секунду играет и пауза»).
 *
 * YouTube's player compares the page's window (outerWidth × outerHeight)
 * with the screen and, when it is a small fraction of it, takes the page for
 * a picture-in-picture window and pauses it for anyone without Premium
 * (base.js: visibility.jw → onVideoProgress → pauseVideo). A page laid out
 * at the size of the floating window is exactly that.
 *
 * The stage lays its children out at full-screen size — its long side is
 * the screen's long side, its shape the video's ([aspect], width / height),
 * so the page keeps a full-size viewport and the film fills it with no bars —
 * and shows them scaled down to whatever room it is given, centred. Touches reach the children
 * through the same transform (ViewGroup maps them through the child matrix),
 * so the page stays fully usable in the mini window.
 */
class FloatStage(context: Context, aspect: Float = DEFAULT_ASPECT) : FrameLayout(context) {

    companion object {
        const val DEFAULT_ASPECT = 16f / 9f

        /** Shapes a window can take: from a phone-held 9:16 to cinema 2.39:1. */
        fun clampAspect(a: Float): Float = a.coerceIn(9f / 16f, 2.39f)
    }

    /** The size the page believes it has. */
    val virtualWidth: Int
    val virtualHeight: Int

    init {
        val dm = context.resources.displayMetrics
        val long = max(dm.widthPixels, dm.heightPixels)
        val a = clampAspect(aspect)
        if (a >= 1f) { virtualWidth = long; virtualHeight = (long / a).toInt() }
        else { virtualHeight = long; virtualWidth = (long * a).toInt() }
        clipChildren = true
    }

    /** Height for a window [width] wide that shows the stage with no bars. */
    fun heightFor(width: Int): Int = width * virtualHeight / virtualWidth

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            MeasureSpec.getSize(heightMeasureSpec)
        )
        val cw = MeasureSpec.makeMeasureSpec(virtualWidth, MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec(virtualHeight, MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(cw, ch)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        val s = if (w <= 0 || h <= 0) 1f
                else min(w.toFloat() / virtualWidth, h.toFloat() / virtualHeight)
        val dx = (w - virtualWidth * s) / 2f
        val dy = (h - virtualHeight * s) / 2f
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            c.layout(0, 0, virtualWidth, virtualHeight)
            c.pivotX = 0f
            c.pivotY = 0f
            c.scaleX = s
            c.scaleY = s
            c.translationX = dx
            c.translationY = dy
        }
    }

    /** A child leaving the stage — by any path — gets its own geometry back. */
    override fun onViewRemoved(child: android.view.View) {
        super.onViewRemoved(child)
        child.scaleX = 1f; child.scaleY = 1f
        child.translationX = 0f; child.translationY = 0f
    }

    /** Lets every child go. */
    fun releaseAll() = removeAllViews()
}
