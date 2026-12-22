package com.zephyr.browser

import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.abs

/** Swipes from the screen edges (back, forward) and the double tap that scrolls a page. */
internal class PageGestures(private val activity: MainActivity) {

    // Double-tap page jump (top ↔ bottom) state
    private var dtapDownX = 0f
    private var dtapDownY = 0f
    private var dtapLastUpAt = 0L
    private var dtapLastUpX = 0f
    private var dtapLastUpY = 0f
    private var dtapLastUpClean = false

    private var edgeDownX = -1f
    private var edgeDownY = -1f
    private var edgeSide = 0            // 0 none, 1 left(back), 2 right(forward)
    private var edgeTracking = false
    private var edgeConsumed = false
    /** The swipe is past the point where letting go navigates (haptic tick once) */
    private var edgeArmed = false
    private var edgeIndicator: LinearLayout? = null

    /** Floating accent pill with a back/forward arrow, shown mid-edge while dragging.
     *  Elevation removed — the pill is now a FLAT rounded chip without the drop
     *  shadow. */
    fun setupEdgeGestureIndicator() {
        val ind = LinearLayout(activity).apply {
            gravity = android.view.Gravity.CENTER
            // 40dp chip with a 20dp glyph read as a button rather than a hint.
            // 28dp chip / 15dp glyph, and a softer fill.
            setPadding(activity.dp(7), activity.dp(7), activity.dp(7), activity.dp(7))
            elevation = 0f
            translationZ = 0f
            visibility = View.GONE
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = activity.dp(20).toFloat()
                setColor(0xE6182A38.toInt())
            }
            addView(android.widget.ImageView(activity).apply {
                setImageResource(R.drawable.ic_back)
                layoutParams = LinearLayout.LayoutParams(activity.dp(15), activity.dp(15))
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
            })
        }
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        lp.gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
        activity.rootView.addView(ind, lp)
        edgeIndicator = ind
    }

    /** API 29+: claim the two edge strips from the system gesture zone.
     *  38dp (was 28dp) — the system back gesture was still eating most of the
     *  detection strip; the detection strip itself is 34dp now. */
    fun requestEdgeGestureExclusion() {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val w = activity.dp(38)
            val h = activity.rootView.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
            val rects = listOf(
                android.graphics.Rect(0, 0, w, h),
                android.graphics.Rect(activity.rootView.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels - w, 0,
                    (activity.rootView.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels), h)
            )
            activity.rootView.setSystemGestureExclusionRects(rects)
        }
    }

    /** Two clean taps within 320 ms
     *  toggle the page between top and bottom. Skipped while the toolbar/sheets are
     *  hit, on the home screen, and on VIDEO sites — their players own double-tap
     *  gestures (YouTube seek ±10 s) which must keep working. */
    fun trackDoubleTap(ev: android.view.MotionEvent) {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { dtapDownX = ev.x; dtapDownY = ev.y }
            android.view.MotionEvent.ACTION_UP -> {
                val cleanTap = kotlin.math.abs(ev.x - dtapDownX) < activity.dp(18) &&
                    kotlin.math.abs(ev.y - dtapDownY) < activity.dp(18)
                val now = android.os.SystemClock.uptimeMillis()
                val isDouble = cleanTap && dtapLastUpClean &&
                    now - dtapLastUpAt < 320 &&
                    kotlin.math.abs(ev.x - dtapLastUpX) < activity.dp(48) &&
                    kotlin.math.abs(ev.y - dtapLastUpY) < activity.dp(48)
                dtapLastUpAt = now; dtapLastUpX = ev.x; dtapLastUpY = ev.y
                dtapLastUpClean = cleanTap
                if (isDouble && doubleTapScrollAllowed(ev)) {
                    dtapLastUpClean = false   // no triple-tap chains
                    togglePageTopBottom()
                }
            }
        }
    }

    private fun doubleTapScrollAllowed(ev: android.view.MotionEvent): Boolean {
        if (!Prefs.doubleTapScroll) return false
        if (activity.fullscreenContainer.visibility == View.VISIBLE ||
            activity.tabSwitcher.visibility == View.VISIBLE ||
            activity.suggestions.suggestionsPanel.visibility == View.VISIBLE ||
            activity.errorOverlay.visibility == View.VISIBLE) return false
        if (ev.y < activity.topBar.bottom) return false   // toolbar taps never scroll pages
        val tab = activity.tabs.current ?: return false
        if (tab.isHome) return false
        if (tab.webView == null) return false
        val host = Urls.domainOf(tab.pageUrlSnapshot).removePrefix("www.")
        val videoHosts = listOf("youtube.com", "youtu.be", "music.youtube.com", "youtube-nocookie.com",
            "vimeo.com", "twitch.tv", "rutube.ru", "vk.com", "vkvideo.ru", "tiktok.com", "dzen.ru", "ok.ru")
        return videoHosts.none { host == it || host.endsWith(".$it") }
    }

    private fun togglePageTopBottom() {
        val wv = activity.tabs.current?.webView ?: return
        try {
            val contentH = (wv.contentHeight * wv.scale).toInt()
            val target = if (wv.scrollY > wv.height / 3) 0 else (contentH - wv.height).coerceAtLeast(0)
            wv.scrollTo(0, target)
        } catch (_: Exception) {}
    }

    /** Returns true when the gesture is CONFIRMED and the stream should be consumed. */
    fun handleEdgeGesture(ev: android.view.MotionEvent): Boolean {
        if (!Prefs.edgeGestures) { resetEdgeGesture(); return false }
        // never in fullscreen video / tabs screen / error overlay
        if (activity.fullscreenContainer.visibility == View.VISIBLE ||
            activity.tabSwitcher.visibility == View.VISIBLE) { resetEdgeGesture(); return false }
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                // 26dp was too thin — on Android 10+ the system back gesture
                // ate most of the strip before this handler could engage.
                // Widened to 34dp (exclusion rect follows at 38dp).
                val edge = activity.dp(34)
                val w = activity.rootView.width
                // A touch that starts over the toolbar never becomes an edge
                // gesture — toolbar drags (omnibox, slot row) belong to the
                // toolbar, not to page back/forward.
                val overToolbar = ev.y < activity.topBar.bottom
                edgeSide = when {
                    overToolbar -> 0
                    ev.x <= edge -> 1
                    ev.x >= w - edge -> 2
                    else -> 0
                }
                edgeTracking = edgeSide != 0
                edgeConsumed = false
                edgeDownX = ev.x
                edgeDownY = ev.y
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!edgeTracking) return false
                val dx = ev.x - edgeDownX
                val dy = ev.y - edgeDownY
                // direction: left edge must swipe RIGHT (back), right edge swipe LEFT (forward)
                val dirOk = if (edgeSide == 1) dx > 0 else dx < 0
                val adx = kotlin.math.abs(dx)
                val ady = kotlin.math.abs(dy)
                // . In desktop mode the page is wider than the screen and has
                // to be panned sideways — and you grab near an edge to do it,
                // which is exactly where this gesture lives. The drag was going
                // to back/forward instead of the page, which is why it worked
                // from the middle and not from the sides.
                //
                // The page wins while it still has somewhere to scroll. Once it
                // reaches its edge the gesture engages as before, so nothing is
                // lost on an ordinary page — those cannot scroll sideways at
                // all, and this check is false for them from the start.
                if (edgeTracking && !edgeConsumed && dirOk) {
                    val wv = activity.tabs.current?.webView
                    // left edge swipes right → the page would scroll LEFT
                    val towards = if (edgeSide == 1) -1 else 1
                    if (wv != null && wv.canScrollHorizontally(towards)) {
                        edgeTracking = false
                        return false
                    }
                }
                if (!edgeConsumed) {
                    // Engage at 40dp with a slightly relaxed 1.8:1 horizontal
                    // dominance (was 46dp / 2:1 — page scroll often won).
                    if (dirOk && adx > activity.dp(40) && adx > ady * 1.8f) {
                        edgeConsumed = true
                        showEdgeIndicator()
                    } else if (ady > activity.dp(30) && ady > adx * 1.4f) {
                        // Only a CLEARLY VERTICAL drag cancels tracking (the page is
                        // scrolling). The old rule bailed on any 18dp
                        // wrong-direction jitter — that is exactly why the gestures
                        // "sometimes they work, sometimes not". Wrong-way horizontal moves simply
                        // don't engage anymore.
                        edgeTracking = false
                    }
                }
                if (edgeConsumed) {
                    moveEdgeIndicator(adx)
                    val armed = adx > activity.dp(84)
                    if (armed != edgeArmed) { edgeArmed = armed; if (armed) com.zephyr.browser.ui.Haptics.tick(activity.rootView) }
                    return true
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                if (edgeConsumed) {
                    val dx = ev.x - edgeDownX
                    val fired = kotlin.math.abs(dx) > activity.dp(84)
                    hideEdgeIndicator()
                    if (ev.actionMasked != android.view.MotionEvent.ACTION_CANCEL && fired) {
                        // The same history as the Back button (home included)
                        if (edgeSide == 1) activity.historyBack() else activity.historyForward()
                    }
                    val consumed = edgeConsumed
                    resetEdgeGesture()
                    return consumed
                }
                resetEdgeGesture()
            }
        }
        return false
    }

    private fun resetEdgeGesture() {
        edgeTracking = false
        edgeConsumed = false
        edgeArmed = false
        edgeSide = 0
        hideEdgeIndicator()
    }

    private fun showEdgeIndicator() {
        val ind = edgeIndicator ?: return
        (ind.getChildAt(0) as? android.widget.ImageView)?.setImageResource(
            if (edgeSide == 1) R.drawable.ic_back else R.drawable.ic_forward)
        val lp = ind.layoutParams as FrameLayout.LayoutParams
        lp.gravity = android.view.Gravity.CENTER_VERTICAL or
            (if (edgeSide == 1) android.view.Gravity.START else android.view.Gravity.END)
        ind.layoutParams = lp
        ind.translationX = if (edgeSide == 1) -activity.dp(8).toFloat() else activity.dp(8).toFloat()
        ind.alpha = 1f
        ind.visibility = View.VISIBLE
        ind.animate().scaleX(1.15f).scaleY(1.15f).setDuration(120).start()
    }

    private fun moveEdgeIndicator(dist: Float) {
        val ind = edgeIndicator ?: return
        val clamped = dist.coerceAtMost(activity.dp(110).toFloat())
        // the pill peeks out further the harder the drag; full peek = threshold met
        ind.translationX = if (edgeSide == 1) (-activity.dp(8) + clamped * 0.35f)
        else (activity.dp(8) - clamped * 0.35f)
        ind.scaleX = 1f + (clamped / 420f)
        ind.scaleY = 1f + (clamped / 420f)
    }

    private fun hideEdgeIndicator() {
        val ind = edgeIndicator ?: return
        ind.animate().alpha(0f).scaleX(1f).scaleY(1f).setDuration(130)
            .withEndAction { ind.visibility = View.GONE }.start()
    }
}
