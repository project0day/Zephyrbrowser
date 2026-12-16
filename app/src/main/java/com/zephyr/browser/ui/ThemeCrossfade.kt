package com.zephyr.browser.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView

/**
 * v1.9.23 (user: «применяю тему с карточки — диалог пропадает и снова
 * появляется, топорно; надо красиво, без дёрганий»).
 *
 * A theme is applied by recreating the activity: every view is built in code
 * from the theme's colors. The rebuild itself cannot be animated, so its two
 * ends are joined instead: just before it, the screen as the user sees it
 * (the activity plus a full-screen dialog over it, such as the AI chat) is
 * copied into a bitmap; right after it, that picture is laid over the rebuilt
 * windows and faded out, so the old colors dissolve into the new ones.
 *
 * Usage: [capture], and `recreate()` in its callback; then [reveal] in each
 * new window that should hide the switch — the dialogs first, the activity
 * last (`owner = true`), whose fade releases the picture.
 */
object ThemeCrossfade {

    private class Snap(val bitmap: Bitmap, val x: Int, val y: Int)

    private var snap: Snap? = null

    private const val DURATION = 380L

    /** A picture is waiting to be revealed (a theme is being applied). */
    val active: Boolean get() = snap != null

    /**
     * Copies [activity]'s window and, over it, [top] (a dialog window, or null)
     * into one picture in screen coordinates, then runs [then] on the main
     * thread — whether or not the copy worked.
     */
    fun capture(activity: Activity, top: Window?, then: () -> Unit) {
        snap = null
        val main = Handler(Looper.getMainLooper())
        val base = activity.window
        val baseView = base.decorView
        if (baseView.width <= 0 || baseView.height <= 0) { then(); return }
        val baseLoc = IntArray(2).also { baseView.getLocationOnScreen(it) }
        val topView = top?.decorView?.takeIf { it.isAttachedToWindow && it.width > 0 && it.height > 0 }

        fun finish(baseBmp: Bitmap?, topBmp: Bitmap?) {
            if (baseBmp != null) {
                if (topBmp != null && topView != null) {
                    val loc = IntArray(2).also { topView.getLocationOnScreen(it) }
                    Canvas(baseBmp).drawBitmap(topBmp,
                        (loc[0] - baseLoc[0]).toFloat(), (loc[1] - baseLoc[1]).toFloat(), null)
                    topBmp.recycle()
                }
                snap = Snap(baseBmp, baseLoc[0], baseLoc[1])
            }
            then()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // what is on screen, hardware layers and the page included
            copy(base, baseView, main) { baseBmp ->
                if (baseBmp == null || top == null || topView == null) finish(baseBmp, null)
                else copy(top, topView, main) { topBmp -> finish(baseBmp, topBmp) }
            }
        } else {
            finish(draw(baseView), topView?.let { draw(it) })
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun copy(w: Window, v: View, main: Handler, done: (Bitmap?) -> Unit) {
        try {
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            PixelCopy.request(w, bmp, { result ->
                if (result == PixelCopy.SUCCESS) done(bmp) else { bmp.recycle(); done(null) }
            }, main)
        } catch (_: Throwable) {
            done(null)
        }
    }

    private fun draw(v: View): Bitmap? = try {
        Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    } catch (_: Throwable) { null }

    /**
     * Lays the picture over [window]'s content where it was on screen and fades
     * it out. The [owner] — the activity, revealed last — lets go of the picture
     * when its fade ends; a window revealed later gets nothing.
     */
    fun reveal(window: Window?, owner: Boolean) {
        val s = snap ?: return
        val decor = window?.decorView as? ViewGroup ?: run { if (owner) snap = null; return }
        val image = ImageView(decor.context).apply {
            setImageBitmap(s.bitmap)
            scaleType = ImageView.ScaleType.MATRIX
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        decor.addView(image, FrameLayout.LayoutParams(s.bitmap.width, s.bitmap.height))
        val loc = IntArray(2).also { decor.getLocationOnScreen(it) }
        image.translationX = (s.x - loc[0]).toFloat()
        image.translationY = (s.y - loc[1]).toFloat()
        image.post {
            // placed again once laid out: a new window may not know its position before
            decor.getLocationOnScreen(loc)
            image.translationX = (s.x - loc[0]).toFloat()
            image.translationY = (s.y - loc[1]).toFloat()
            image.animate()
                .alpha(0f)
                .setStartDelay(80)
                .setDuration(DURATION)
                .withEndAction {
                    decor.removeView(image)
                    if (owner && snap === s) snap = null
                }
                .start()
        }
    }
}
