package com.zephyr.browser.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * v1.9.22 (setting «Анимация вкладок»): the tapped card of the tab switcher grows
 * into the page. The tab's own preview (captured at the page's size, so it has the
 * page's proportions) starts exactly where the card shows it — same width, cropped
 * to the card's height, rounded corners — and expands to the page area while the
 * switcher fades away; then it dissolves into the live page underneath.
 * Purely visual: the tab is already selected when this starts.
 */
object TabZoom {

    private const val GROW_MS = 280L
    private const val FADE_MS = 140L
    private val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)   // Material "emphasized decelerate"

    /**
     * @param host   the full-window layer the overlay is drawn in (activity content)
     * @param card   where the tapped card was, in window coordinates (start)
     * @param target the view that will show the page (end position and size)
     * @param shot   the tab's preview, in the page's proportions
     * @param radius the card's corner radius, px
     */
    /** Window-coordinate bounds of [v], taken while it is still on screen. */
    fun boundsOf(v: View): Rect? {
        if (!v.isAttachedToWindow || v.width <= 0) return null
        val loc = IntArray(2).also { v.getLocationInWindow(it) }
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    fun play(host: FrameLayout, card: Rect, target: View, shot: Bitmap, radius: Float) {
        if (card.width() <= 0 || target.width <= 0 || target.height <= 0) return
        val hostLoc = IntArray(2).also { host.getLocationInWindow(it) }
        val tgtLoc = IntArray(2).also { target.getLocationInWindow(it) }
        val tw = target.width; val th = target.height

        val iv = ImageView(host.context).apply {
            setImageBitmap(shot)
            scaleType = ImageView.ScaleType.MATRIX
            // the card shows the preview top-aligned at full card width: same here
            val s = tw.toFloat() / shot.width.coerceAtLeast(1)
            imageMatrix = android.graphics.Matrix().apply { setScale(s, s) }
            pivotX = 0f; pivotY = 0f
            elevation = 24f
            clipToOutline = true
        }
        host.addView(iv, FrameLayout.LayoutParams(tw, th).apply {
            leftMargin = tgtLoc[0] - hostLoc[0]
            topMargin = tgtLoc[1] - hostLoc[1]
        })

        val startScale = card.width().toFloat() / tw
        val dx0 = (card.left - tgtLoc[0]).toFloat()
        val dy0 = (card.top - tgtLoc[1]).toFloat()
        val startClipH = (card.height() / startScale).coerceAtMost(th.toFloat())
        val clip = Rect()
        var corner = radius / startScale
        iv.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(clip, corner)
            }
        }

        fun frame(t: Float) {
            val sc = startScale + (1f - startScale) * t
            iv.scaleX = sc; iv.scaleY = sc
            iv.translationX = dx0 * (1f - t)
            iv.translationY = dy0 * (1f - t)
            clip.set(0, 0, tw, (startClipH + (th - startClipH) * t).toInt())
            iv.clipBounds = clip
            corner = (radius / sc) * (1f - t)
            iv.invalidateOutline()
        }
        frame(0f)

        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GROW_MS
            interpolator = EASE
            addUpdateListener { frame(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    iv.animate().alpha(0f).setDuration(FADE_MS).withEndAction {
                        (iv.parent as? ViewGroup)?.removeView(iv)
                    }.start()
                }
            })
            start()
        }
    }
}
