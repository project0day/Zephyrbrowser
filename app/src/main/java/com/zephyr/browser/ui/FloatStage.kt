package com.zephyr.browser.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import kotlin.math.max
import kotlin.math.min

/**
 * The floating player's stage: its children (the page, the site's fullscreen
 * player) keep the size they had on screen and are DRAWN scaled down, cropped
 * to the video.
 *
 * v1.9.23 (user: «ютуб в плавающем: нажал плей — секунду играет и пауза»):
 * YouTube takes a page laid out at the size of a small window for a
 * picture-in-picture window and pauses it for anyone without Premium, so the
 * page is never laid out at the mini size.
 *
 * v1.9.26 (user: «после плавающего на ютубе снизу выезжает пустая панель»):
 * since M139 WebView shrinks the page's visible area by however far its
 * bottom reaches past the window's bottom — measured from where the view sits,
 * at its full, unscaled height — and does not grow it back when the view
 * returns. A full-size page scaled down with view transforms, in a window
 * near the bottom of the screen, reached far past it (measured: window at
 * y=874, player 2306 tall → 780 px → a 296 css px band). So the children are
 * not transformed: they are LAID OUT so their bottom never passes the
 * window's (top-aligned with it, or as low as fits), re-placed before every
 * frame as the window moves, and only the drawing and the touches go through
 * the scale-and-crop. Every child keeps its exact size (no relayout for the
 * page), the window shows the region where the video is: the top
 * [aspect]-shaped band of a page whose video is pinned to the top
 * (MediaControls focus mode), or the middle one of a fullscreen player
 * ([centered]).
 */
class FloatStage(
    context: Context,
    pageWidth: Int,
    pageHeight: Int,
    aspect: Float = DEFAULT_ASPECT,
    private val centered: Boolean = false,
) : FrameLayout(context) {

    companion object {
        const val DEFAULT_ASPECT = 16f / 9f

        /** Shapes a window can take: from a phone-held 9:16 to cinema 2.39:1. */
        fun clampAspect(a: Float): Float = a.coerceIn(9f / 16f, 2.39f)
    }

    private val pageW: Int
    private val pageH: Int
    /** The shown region (the video) inside the page. */
    private val regionH: Int
    private val regionTop: Int

    init {
        val dm = context.resources.displayMetrics
        pageW = if (pageWidth > 0) pageWidth else dm.widthPixels
        pageH = if (pageHeight > 0) pageHeight else dm.heightPixels
        regionH = min(pageH, (pageW / clampAspect(aspect)).toInt()).coerceAtLeast(1)
        regionTop = if (centered) (pageH - regionH) / 2 else 0
        clipChildren = true
        setWillNotDraw(true)
    }

    /** The size each child had when it came — it is laid out at exactly that. */
    private val sizes = HashMap<View, Pair<Int, Int>>()

    /** Scale and offset of the picture: page point p is drawn at (dx, dy) + s·p. */
    private var s = 1f
    private var dx = 0f
    private var dy = 0f
    /** Where the children are laid out (their top, in stage coordinates). */
    private var childTop = 0

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        val w = if (child.width > 0) child.width else pageW
        val h = if (child.height > 0) child.height else pageH
        sizes[child] = w to h
        // the picture comes from drawChild — no view transforms
        child.scaleX = 1f; child.scaleY = 1f
        child.translationX = 0f; child.translationY = 0f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            MeasureSpec.getSize(heightMeasureSpec)
        )
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val (w, h) = sizes[c] ?: (pageW to pageH)
            c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        s = if (w <= 0 || h <= 0) 1f else min(w.toFloat() / pageW, h.toFloat() / regionH)
        dx = (w - pageW * s) / 2f
        dy = (h - regionH * s) / 2f - regionTop * s
        place(force = true)
    }

    private val loc = IntArray(2)

    /** Lays the children out where their bottom stays inside the window:
     *  aligned with the window's top, or as low as fits when they are taller
     *  than the window (the PiP window). */
    private fun place(force: Boolean) {
        if (childCount == 0) return
        val root = rootView
        val windowH = if (root != null && root !== this && root.height > 0) root.height else return
        getLocationInWindow(loc)
        var tallest = 0
        for (i in 0 until childCount) tallest = max(tallest, (sizes[getChildAt(i)] ?: (pageW to pageH)).second)
        val top = min(0, windowH - tallest) - loc[1]
        if (!force && top == childTop) return
        childTop = top
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val (cw, ch) = sizes[c] ?: (pageW to pageH)
            c.layout(0, top, cw, top + ch)
        }
        invalidate()
    }

    /** The window is dragged by translation (no layout): re-place before the frame. */
    private val preDraw = ViewTreeObserver.OnPreDrawListener { place(force = false); true }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(preDraw)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(preDraw)
        super.onDetachedFromWindow()
    }

    /** Stage point of the picture ← child-layout point: the children sit at
     *  [childTop], drawn as if they sat at 0, scaled and cropped. */
    private fun pictureMatrix(): Matrix = Matrix().apply {
        setScale(s, s)
        postTranslate(dx, dy - s * childTop)
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val save = canvas.save()
        canvas.concat(pictureMatrix())
        val r = super.drawChild(canvas, child, drawingTime)
        canvas.restoreToCount(save)
        return r
    }

    /** Touches go to the page point under the finger in the picture. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val inv = Matrix()
        if (!pictureMatrix().invert(inv)) return super.dispatchTouchEvent(ev)
        val e = MotionEvent.obtain(ev)
        e.transform(inv)
        return try { super.dispatchTouchEvent(e) } finally { e.recycle() }
    }

    /** A child leaving the stage — by any path — gets its own geometry back. */
    override fun onViewRemoved(child: View) {
        super.onViewRemoved(child)
        sizes.remove(child)
        child.scaleX = 1f; child.scaleY = 1f
        child.translationX = 0f; child.translationY = 0f
    }

    /** Lets every child go. */
    fun releaseAll() = removeAllViews()
}
