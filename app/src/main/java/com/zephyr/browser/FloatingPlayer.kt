package com.zephyr.browser

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
import com.zephyr.browser.ui.Anim
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlin.math.abs
import kotlinx.coroutines.flow.first

/** A page or its video in a small window over the browser: the window, its controls, its way back. */
internal class FloatingPlayer(private val activity: MainActivity) {

    /** The tab whose WebView / fullscreen video currently lives in the floating
     *  window (null = no floating player). Honored by: onTabSwitched,
     *  pauseAllMedia, suspendBackgroundMedia, isTabPageVisibleNow,
     *  TabManager.evictProtected. */
    var floatingTab: TabManager.Tab? = null
    var floatingWindow: FrameLayout? = null
    /** True → the floating window hosts the LIVE FULLSCREEN VIDEO view
     *  (chromium custom view); false → the whole page (menu entry path). */
    var floatingVideoMode = false
    /** The drag-down-to-close ✕ disc (kept to remove it on detach). */
    var floatCloseTarget: View? = null
    /** The full-size, scaled-down stage the floated page lives on (see FloatStage). */
    var floatingStage: com.zephyr.browser.ui.FloatStage? = null
    /** Play / pause in the window's chip — the focused video hides the site's own controls. */
    var floatPlayBtn: ImageButton? = null

    /** Shrinks the current tab into the floating window — or expands it back
     *  when one already floats (toggle). Fully armored (house convention). */
    fun floatCurrentTab() {
        if (floatingTab != null) { expandFloatingPlayer(); return }
        try {
            // Fullscreen VIDEO floats as the video itself — the live
            // fullscreen view moves into the mini window (media keeps playing,
            // no reload, the site page never appears in the window).
            val cv = activity.chromeClient.activeCustomView()
            if (cv != null) { floatFullscreenVideo(cv); return }
            val tab = activity.tabs.current
            if (tab == null || tab.isHome || tab.webView == null) {
                Toast.makeText(activity, R.string.fl_no_media, Toast.LENGTH_SHORT).show()
                return
            }
            val wv = tab.webView ?: return
            // the page keeps exactly this size in the floating window (FloatStage)
            val pageW = wv.width
            val pageH = wv.height
            // Moving the WebView detaches it for a moment, and YouTube pauses a
            // page that goes hidden — whatever played keeps playing
            rememberPlayback(wv)
            // Detach the page: the WebView out of its SwipeRefreshLayout, and the
            // (now empty) SmartPull out of the content stage. attachPageView later
            // re-wraps the WebView in a FRESH SmartPull (its parent is no SRL).
            (wv.parent as? ViewGroup)?.removeView(wv)
            activity.webContainer.removeAllViews()
            val dm = activity.resources.displayMetrics
            val marginX = activity.dp(12)
            val topSafe = activity.rootView.paddingTop + activity.chrome.statusInset + activity.dp(24)
            val bottomSafe = activity.dp(80)  // nav bar / gesture area
            floatAspect = floatAspectOf(tab)
            val size = floatWindowSize(dm)
            val width = size.first
            val height = size.second
            val win = buildFloatWindow(dm, width, height, marginX, topSafe, bottomSafe)
            // The page keeps its own size and is shown scaled down, cropped to
            // the video — laid out at the mini size, YouTube took it for a PiP
            // window and paused it (see FloatStage)
            val stage = com.zephyr.browser.ui.FloatStage(activity, pageW, pageH, floatAspect)
            win.addView(stage, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            stage.addView(wv)
            floatingStage = stage
            attachFloatControls(win, width, height)
            // The page is laid out for the full screen, the window shows a corner
            // of it. The video is put over the whole window.
            activity.pip.setVideoFocus(wv, true)
            // android.R.id.content LAST → the window draws above EVERYTHING in the
            // activity (home view, tab switcher and error overlay included).
            (activity.window.findViewById<View>(android.R.id.content) as? ViewGroup)?.addView(win)
            // state FIRST, animation second — nothing throwing sits between the
            // addView and the bookkeeping, so the overlay can never be orphaned.
            floatingWindow = win
            floatingTab = tab
            activity.tabs.evictProtected = tab
            Anim.popIn(win, 200)
            // Switch the browser away: the omnibox/tab counter follow the new
            // current tab; the floated tab (and its media) stays live untouched.
            switchAwayFromFloated(tab)
            resumePlayback(wv)
        } catch (t: Throwable) {
            // armor-recovery: a mid-build failure must not leave the just-detached
            // page blank — run the standard re-attach for the tab we tried to float
            // (only when the overlay never came up).
            try {
                if (floatingTab == null) {
                    val cur = activity.tabs.current
                    val curWv = cur?.webView
                    if (cur != null && !cur.isHome && curWv != null && curWv.parent == null) {
                        activity.attachPageView(curWv)
                    }
                }
            } catch (_: Exception) {}
            try { Toast.makeText(activity, t.javaClass.simpleName, Toast.LENGTH_SHORT).show() } catch (_: Exception) {}
        }
    }

    /** A fullscreen video is on → the LIVE fullscreen view (site
     *  player with its own controls) becomes the floating window content. The
     *  page never shows, the film never leaves its state, the time keeps running. */
    /** See [enterFullscreen]. The chrome client is shared by every tab, so the
     *  request is taken as the floated page's only when no other page is on
     *  screen to have made it; otherwise it is an ordinary fullscreen. */
    fun hostFullscreenInFloat(view: View): Boolean {
        val stage = floatingStage ?: return false
        val tab = floatingTab ?: return false
        if (floatingVideoMode) return false
        val wv = tab.webView ?: return false
        if (wv.parent !== stage) return false
        val cur = activity.tabs.current
        if (cur != null && cur !== tab && !cur.isHome && activity.isTabPageVisibleNow(cur)) return false
        (view.parent as? ViewGroup)?.removeView(view)
        // over the page, on the same stage (the controls chip stays above it)
        stage.addView(view)
        floatingVideoMode = true
        try { activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
        return true
    }

    private fun floatFullscreenVideo(cv: View) {
        try {
            val tab = activity.tabs.current ?: return
            // 1) take the live fullscreen view out of the overlay. Chromium's
            //    fullscreen state and the pending CustomViewCallback stay ALIVE —
            //    a proper exit (callback fired) happens on close/tab-select.
            (cv.parent as? ViewGroup)?.removeView(cv)
            // 2) collapse the app-level fullscreen chrome (bars back for browsing)
            activity.fullscreenContainer.visibility = View.GONE
            activity.exitFullscreen()
            // the film keeps playing — the screen must not sleep mid-float
            try { activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
            // 3) the mini window around the live video view
            val dm = activity.resources.displayMetrics
            val marginX = activity.dp(12)
            val topSafe = activity.rootView.paddingTop + activity.chrome.statusInset + activity.dp(24)
            val bottomSafe = activity.dp(80)
            floatAspect = floatAspectOf(tab)
            val size = floatWindowSize(dm)
            val width = size.first
            val height = size.second
            val win = buildFloatWindow(dm, width, height, marginX, topSafe, bottomSafe)
            // The page goes into the window too, under the film. Left in the
            // browser it was detached by the switch-away below; the site took
            // that as hidden, paused and left fullscreen, and the window closed.
            val wv = tab.webView
            // the fullscreen player keeps its size; the window shows the film
            // in its middle (the page stays at its own size under it)
            val stage = com.zephyr.browser.ui.FloatStage(activity, cv.width, cv.height, floatAspect, centered = true)
            win.addView(stage, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            if (wv != null) {
                rememberPlayback(wv)
                (wv.parent as? ViewGroup)?.removeView(wv)
                activity.webContainer.removeAllViews()
                stage.addView(wv)
            }
            // the film on the same full-size stage — its viewport is the page's
            stage.addView(cv)
            floatingStage = stage
            attachFloatControls(win, width, height)
            (activity.window.findViewById<View>(android.R.id.content) as? ViewGroup)?.addView(win)
            floatingWindow = win
            floatingTab = tab
            floatingVideoMode = true
            activity.tabs.evictProtected = tab
            Anim.popIn(win, 200)
            // 4) switch away — browsing continues, the film floats along
            switchAwayFromFloated(tab)
            wv?.let { resumePlayback(it) }
        } catch (t: Throwable) {
            // armor-recovery: put the film back into the fullscreen overlay
            try {
                if (floatingTab == null) {
                    (cv.parent as? ViewGroup)?.removeView(cv)
                    activity.fullscreenContainer.removeAllViews()
                    activity.fullscreenContainer.addView(cv, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    activity.fullscreenContainer.visibility = View.VISIBLE
                    activity.enterFullscreenChrome()
                }
            } catch (_: Exception) {}
            try { Toast.makeText(activity, t.javaClass.simpleName, Toast.LENGTH_SHORT).show() } catch (_: Exception) {}
        }
    }

    /** Comfortable mini size — the old 42% width / 180dp cap rendered a
     *  Postage stamp. */
    /** The size the user last pinched to (0 = default) — the next
     *  floating window opens at it. */
    private var floatPrefWidth = 0

    private fun floatMaxWidth(dm: android.util.DisplayMetrics) = dm.widthPixels - activity.dp(12) * 2

    /** Pinch step — scale around the window center, keep 16:9. */
    private fun resizeFloatWindow(win: FrameLayout, factor: Float) {
        val dm = activity.resources.displayMetrics
        val lp = win.layoutParams ?: return
        val oldW = if (lp.width > 0) lp.width else win.width
        val oldH = if (lp.height > 0) lp.height else win.height
        val maxH = (dm.heightPixels * 0.6f).toInt()
        var w = (oldW * factor).toInt().coerceIn(activity.dp(160), floatMaxWidth(dm))
        var h = floatHeightFor(w)
        if (h > maxH) { h = maxH; w = floatWidthFor(h) }
        if (w == oldW && h == oldH) return
        win.translationX -= (w - oldW) / 2f
        win.translationY -= (h - oldH) / 2f
        lp.width = w; lp.height = h
        win.layoutParams = lp
        floatPrefWidth = w
    }

    /** After a pinch — pull the window back inside the screen. */
    private fun settleFloatWindow(win: FrameLayout) {
        val dm = activity.resources.displayMetrics
        val w = win.layoutParams?.width?.takeIf { it > 0 } ?: win.width
        val h = win.layoutParams?.height?.takeIf { it > 0 } ?: win.height
        val tx = win.translationX.coerceIn(activity.dp(12).toFloat(), (dm.widthPixels - w - activity.dp(12)).toFloat().coerceAtLeast(activity.dp(12).toFloat()))
        val ty = win.translationY.coerceIn(activity.dp(24).toFloat(), (dm.heightPixels - h - activity.dp(80)).toFloat().coerceAtLeast(activity.dp(24).toFloat()))
        win.animate().translationX(tx).translationY(ty).setDuration(160).start()
    }

    /** Width / height of the floating window and its stage — the
     *  playing video's shape, so the film fills the window with no bars. */
    var floatAspect = com.zephyr.browser.ui.FloatStage.DEFAULT_ASPECT

    fun floatAspectOf(tab: TabManager.Tab): Float =
        if (tab.videoW > 0 && tab.videoH > 0)
            com.zephyr.browser.ui.FloatStage.clampAspect(tab.videoW.toFloat() / tab.videoH)
        else com.zephyr.browser.ui.FloatStage.DEFAULT_ASPECT

    private fun floatHeightFor(w: Int): Int = (w / floatAspect).toInt()
    private fun floatWidthFor(h: Int): Int = (h * floatAspect).toInt()

    private fun floatWindowSize(dm: android.util.DisplayMetrics): Pair<Int, Int> {
        if (floatPrefWidth > 0) {
            val w = floatPrefWidth.coerceIn(activity.dp(160), floatMaxWidth(dm))
            return Pair(w, floatHeightFor(w))
        }
        var width = minOf(dm.widthPixels * 0.56f, activity.dp(300).toFloat()).toInt()
        var height = floatHeightFor(width)
        val maxH = (dm.heightPixels * 0.42f).toInt()
        if (height > maxH) { height = maxH; width = floatWidthFor(height) }
        return Pair(width.coerceAtLeast(activity.dp(120)), height.coerceAtLeast(activity.dp(68)))
    }

    /** Rounded black container with elevation + outline clip, bottom-end initial
     *  position. Shared by the video and the page float path. */
    private fun buildFloatWindow(
        dm: android.util.DisplayMetrics, width: Int, height: Int,
        marginX: Int, topSafe: Int, bottomSafe: Int,
    ): FrameLayout {
        val corner = activity.dp(16).toFloat()
        // The window intercepts every TWO-finger gesture (one finger still reaches
        // the video/page controls) and resizes itself around the pinch center,
        // 16:9, from a small 160dp thumbnail up to the full screen width.
        var self: FrameLayout? = null
        val win = object : FrameLayout(activity) {
            private var pinching = false
            private val scaler = android.view.ScaleGestureDetector(context,
                object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                        self?.let { resizeFloatWindow(it, d.scaleFactor) }
                        return true
                    }
                })
            override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
                if (ev.pointerCount >= 2) { pinching = true; scaler.onTouchEvent(ev); return true }
                return super.onInterceptTouchEvent(ev)
            }
            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
                if (pinching) {
                    scaler.onTouchEvent(ev)
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_UP ||
                        ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                        pinching = false
                        settleFloatWindow(this)
                    }
                    return true
                }
                return super.onTouchEvent(ev)
            }
        }
        self = win
        return win.apply {
            layoutParams = FrameLayout.LayoutParams(width, height)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.BLACK)
                cornerRadius = corner
            }
            elevation = activity.dp(12).toFloat()
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, corner)
                }
            }
            clipToOutline = true   // the content stays inside the rounded corners
            // initial position: bottom-end, comfortably above the nav bar
            translationX = (dm.widthPixels - width - marginX).toFloat()
            translationY = (dm.heightPixels * 0.55f).coerceIn(
                topSafe.toFloat(), (dm.heightPixels - height - bottomSafe).toFloat())
        }
    }

    /** Control chip (top strip: drag handle + expand/close) and the
     *  drag-down-to-close ✕ disc. Shared by both float paths. */
    private fun attachFloatControls(win: FrameLayout, width: Int, height: Int) {
        val dm = activity.resources.displayMetrics
        val marginX = activity.dp(12)
        val topSafe = activity.rootView.paddingTop + activity.chrome.statusInset + activity.dp(24)
        val bottomSafe = activity.dp(80)
        // the window may dip below the bottom bound so its center can reach the ✕
        fun dragMaxY() = (dm.heightPixels - (if (win.height > 0) win.height else height) * 0.35f).toFloat()

        // Drag-down-to-close target ---- — the flat grey disc is replaced by
        // com.zephyr.browser.ui.DragCloseTarget: frosted disc + halo + caption,
        // arming into a red gradient with a haptic tick.
        val content = activity.window.findViewById<View>(android.R.id.content) as? ViewGroup
        val dropTarget = content?.let {
            com.zephyr.browser.ui.DragCloseTarget.attach(activity, it, bottomMarginDp = 28)
        }
        floatCloseTarget = dropTarget?.view
        var armed = false
        fun setArmed(a: Boolean) {
            if (a == armed) return
            armed = a
            dropTarget?.setArmed(a)
        }
        fun discCenterOnScreen(): FloatArray? = dropTarget?.discCenter()

        // ---- top control chip: [expand][close], the strip is the drag handle ----
        var downRawX = 0f
        var downRawY = 0f
        var downTx = 0f
        var downTy = 0f
        var dragged = false
        val chip = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x66000000)
                cornerRadius = activity.dp(20).toFloat()
            }
            setPadding(activity.dp(2), activity.dp(2), activity.dp(2), activity.dp(2))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downRawX = ev.rawX; downRawY = ev.rawY
                        downTx = win.translationX; downTy = win.translationY
                        dragged = false
                        dropTarget?.show()
                        setArmed(false)
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val ddx = ev.rawX - downRawX
                        val ddy = ev.rawY - downRawY
                        if (!dragged && (abs(ddx) > activity.dp(6) || abs(ddy) > activity.dp(6))) dragged = true
                        win.translationX = (downTx + ddx).coerceIn(
                            marginX.toFloat(), (dm.widthPixels - win.width - marginX).toFloat())
                        win.translationY = (downTy + ddy).coerceIn(topSafe.toFloat(), dragMaxY())
                        // armed = the window center hovers over the ✕ disc
                        val c = discCenterOnScreen()
                        if (c != null) {
                            val loc = IntArray(2)
                            win.getLocationOnScreen(loc)
                            val wx = loc[0] + win.width / 2f
                            val wy = loc[1] + win.height / 2f
                            val dist = kotlin.math.hypot(wx - c[0].toDouble(), wy - c[1].toDouble())
                            setArmed(dist < (dropTarget?.catchRadius() ?: activity.dp(84).toFloat()).toDouble())
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        // Capture BEFORE setArmed(false) resets the flag
                        val wasArmed = armed
                        dropTarget?.hide()
                        setArmed(false)
                        if (ev.actionMasked == android.view.MotionEvent.ACTION_UP && wasArmed) {
                            closeFloatingPlayer()
                            return@setOnTouchListener true
                        }
                        // snap to the nearest screen half (chrome-PiP feel) and
                        // back into the normal vertical band
                        val toLeft = win.translationX + win.width / 2f < dm.widthPixels / 2f
                        val targetX = if (toLeft) marginX.toFloat()
                            else (dm.widthPixels - win.width - marginX).toFloat()
                        val targetY = win.translationY.coerceIn(
                            topSafe.toFloat(), (dm.heightPixels - win.height - bottomSafe).toFloat())
                        win.animate().translationX(targetX).translationY(targetY)
                            .setDuration(180)
                            .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
                            .start()
                        true
                    }
                    else -> false
                }
            }
        }
        fun chipBtn(iconRes: Int, descRes: Int, onClick: () -> Unit): ImageButton =
            ImageButton(activity).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                contentDescription = activity.getString(descRes)
                background = null   // the chip is the visual container
                layoutParams = LinearLayout.LayoutParams(activity.dp(36), activity.dp(36))
                setOnClickListener { onClick() }
            }
        floatPlayBtn = chipBtn(
            if (floatingTab?.mediaPlaying == true) R.drawable.ic_player_pause else R.drawable.ic_player_play,
            R.string.media_pause
        ) { toggleFloatPlayback() }
        chip.addView(floatPlayBtn)
        chip.addView(chipBtn(R.drawable.ic_fullscreen, R.string.fl_expand) { expandFloatingPlayer() })
        chip.addView(chipBtn(R.drawable.ic_close, R.string.fl_close) { closeFloatingPlayer() })
        win.addView(chip)
    }

    /** The browser switches to the most recently used OTHER tab (or a fresh one)
     *  so the user keeps surfing while the media floats. */
    /** Behind the floating player comes the HOME screen, not some other tab:
     *  an empty home tab is reused, else one is opened. */
    /** The chip's play / pause — through the site's own player API
     *  where there is one, so its state stays consistent. */
    private fun toggleFloatPlayback() {
        val tab = floatingTab ?: return
        val wv = tab.webView ?: return
        val play = !tab.mediaPlaying
        val js = "(function(p){try{var m=document.getElementById('movie_player');" +
            "if(m&&m.playVideo){p?m.playVideo():m.pauseVideo();return}" +
            "window.__zMediaCmd&&window.__zMediaCmd(p?'play':'pause',0)}catch(e){}})($play)"
        try { wv.evaluateJavascript(js, null) } catch (_: Exception) {}
    }

    /** Notes in the page whether its video plays, before the WebView is moved. */
    private fun rememberPlayback(wv: WebView) {
        try {
            wv.evaluateJavascript("(function(){try{var v=document.querySelector('video');" +
                "window.__zfPlay=!!(v&&!v.paused&&!v.ended);}catch(e){}})()", null)
        } catch (_: Exception) {}
    }

    /** Plays again what [rememberPlayback] found playing — twice, as a
     *  player may pause a beat after the page became visible again. */
    private fun resumePlayback(wv: WebView) {
        val js = "(function(){try{if(!window.__zfPlay)return;" +
            "var p=document.getElementById('movie_player');var v=document.querySelector('video');" +
            "if(v&&v.paused){if(p&&p.playVideo)p.playVideo();else v.play();}}catch(e){}})()"
        for (delay in longArrayOf(250L, 900L)) {
            activity.main.postDelayed({ try { if (floatingTab?.webView === wv) wv.evaluateJavascript(js, null) } catch (_: Exception) {} }, delay)
        }
    }

    private fun switchAwayFromFloated(tab: TabManager.Tab) {
        val home = activity.tabs.tabs.firstOrNull { it !== tab && it.isHome && it.incognito == tab.incognito }
        if (home != null) activity.tabs.select(home)
        else activity.tabs.newTab(Urls.DEFAULT_HOME, tab.incognito, select = true)
    }

    /** Returns the floating player to where it came from: the video mode goes
     *  back to the REAL fullscreen (exactly as before the minimize), the page
     *  mode re-attaches its tab through the standard switch flow (no reload). */
    fun expandFloatingPlayer() {
        val tab = floatingTab ?: return
        try {
            if (floatingVideoMode) expandFloatingVideo(tab) else expandFloatingPage(tab)
        } catch (t: Throwable) {
            try { Toast.makeText(activity, t.javaClass.simpleName, Toast.LENGTH_SHORT).show() } catch (_: Exception) {}
        }
    }

    /** The floated FULLSCREEN VIDEO returns to the real fullscreen —
     *  The live view moves back into the overlay and every immersive wall goes
     *  back up. */
    private fun expandFloatingVideo(tab: TabManager.Tab) {
        val cv = activity.chromeClient.activeCustomView()
        if (cv == null || activity.tabs.tabs.none { it === tab }) {
            // the site ended fullscreen while floating — degrade to a plain expand
            detachFloatingUi()
            val wv = tab.webView
            if (wv == null || activity.tabs.tabs.none { it === tab }) return
            if (activity.tabs.current === tab) { activity.hideHome(); activity.attachPageView(wv) } else activity.tabs.select(tab)
            return
        }
        // 1) the live video view out of the float window
        (cv.parent as? ViewGroup)?.removeView(cv)
        // 2) drop the overlay + clear the state WITHOUT touching the fullscreen
        //    state (no hideCustomViewIfShown here — the film stays "fullscreen")
        releaseFloatWindow()
        floatingTab = null
        activity.tabs.evictProtected = null
        floatingVideoMode = false
        // 3) back into the fullscreen overlay + all the immersive walls
        activity.fullscreenContainer.removeAllViews()
        activity.fullscreenContainer.addView(cv, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        activity.fullscreenContainer.visibility = View.VISIBLE
        activity.enterFullscreenChrome()
        activity.addFullscreenFloatButton()
        // 4) select the video tab — omnibox and back navigation match the film
        if (activity.tabs.tabs.none { it === tab }) return
        if (activity.tabs.current !== tab) activity.tabs.select(tab)
    }

    /** Page-mode expand: overlay off, same live WebView re-attached through the
     *  standard switch flow (no reload). */
    private fun expandFloatingPage(tab: TabManager.Tab) {
        val wv = tab.webView
        // Overlay down FIRST, then clear the state, then select — onTabSwitched's
        // normal flow re-attaches the WebView (detach released it from the
        // floating window, so attachPageView wraps it in a fresh SmartPull).
        detachFloatingUi()
        if (wv == null) return   // evicted while floating — nothing to re-attach
        if (activity.tabs.tabs.none { it === tab }) return   // closed meanwhile
        if (activity.tabs.current === tab) {
            // defensive: never left the tab (should not happen — floating always
            // switches away); re-attach inline because tabs.select would no-op.
            activity.hideHome()
            activity.attachPageView(wv)
        } else {
            activity.tabs.select(tab)
        }
    }

    /** The ✕ chip button / drop-on-✕: pauses the media and drops the overlay,
     *  but KEEPS the tab (its WebView stays alive detached; picking the tab in
     *  the switcher later re-attaches the same live page via attachPageView). */
    fun closeFloatingPlayer() {
        if (floatingTab == null) return
        try {
            val tab = floatingTab
            if (floatingVideoMode) {
                // a PROPER fullscreen exit: onHideCustomView fires, the page is
                // notified, the pending callback is honored
                activity.chromeClient.hideCustomViewIfShown()
            }
            tab?.webView?.let { wv ->
                try { wv.evaluateJavascript(activity.pauseMediaJs(), null) } catch (_: Exception) {}
            }
            // The player was closed, not paused — its card leaves the shade too (a
            // later pause report of this tab no longer brings it back)
            tab?.let { MediaControls.clear(it.id) }
            detachFloatingUi()
        } catch (t: Throwable) {
            try { Toast.makeText(activity, t.javaClass.simpleName, Toast.LENGTH_SHORT).show() } catch (_: Exception) {}
        }
    }

    /** Takes the window off screen and lets go of everything it held — the
     *  page and the film leave the stage with their own geometry back. */
    private fun releaseFloatWindow() {
        try { floatingStage?.releaseAll() } catch (_: Exception) {}
        floatingStage = null
        floatPlayBtn = null
        try {
            floatingWindow?.let { win ->
                (win.parent as? ViewGroup)?.removeView(win)
                for (i in win.childCount - 1 downTo 0) win.removeViewAt(i)
            }
        } catch (_: Exception) {}
        try { floatCloseTarget?.let { (it.parent as? ViewGroup)?.removeView(it) } } catch (_: Exception) {}
        floatCloseTarget = null
        floatingWindow = null
    }

    /** Tears the overlay down and clears all floating state. In video
     *  Mode Chromium's fullscreen state goes down FIRST (proper callback); in
     *  every mode the floated children are RELEASED from the window — the old
     *  code left the WebView hanging in the removed window, and the next
     *  attachPageView addView threw IllegalStateException. */
    fun detachFloatingUi() {
        // Page mode — the page gets its normal layout back
        if (!floatingVideoMode) floatingTab?.webView?.let { activity.pip.setVideoFocus(it, false) }
        if (floatingVideoMode) {
            floatingVideoMode = false
            try { activity.chromeClient.hideCustomViewIfShown() } catch (_: Exception) {}
        }
        releaseFloatWindow()
        floatingTab = null
        activity.tabs.evictProtected = null
    }
}
