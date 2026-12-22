package com.zephyr.browser

import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import kotlinx.coroutines.flow.first

/** The system's picture-in-picture window and the tab that keeps playing in it. */
internal class PictureInPicture(private val activity: MainActivity) {

    /** Asks the page (every frame) to show its video over the whole viewport,
     *  or to put it back. Used where the WebView is shown smaller than the page
     *  was laid out for: the floating player and the PiP window. */
    fun setVideoFocus(wv: WebView, on: Boolean) {
        // focus mode pins the video to the top of the page in the window's shape
        // (the floating window shows that band — see FloatStage)
        val js = if (on) "window.__zMediaCmd&&window.__zMediaCmd('focuson',${activity.floating.floatAspect})"
                 else "window.__zMediaCmd&&window.__zMediaCmd('focusoff',0)"
        try { wv.evaluateJavascript(js, null) } catch (_: Exception) {}
    }

    fun isInPipMode(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity.isInPictureInPictureMode

    /** The tab whose page keeps «seeing» itself visible while the browser
     *  is away (read by the bridge from page threads; -1 = none). */
    @Volatile var keepPlayingTabId = -1L

    /** The tab whose media goes on while the browser is not in front: the
     *  video in the PiP window, or with «background playback» the tab that plays. */
    fun mediaKeepAliveTab(): TabManager.Tab? {
        // The PiP window is only REQUESTED in onUserLeaveHint — onPause comes
        // before the system reports the mode, so the playing tab was paused on its
        // way into the window. The tab the window was asked for counts now.
        pipTab?.let { return it }
        if (isInPipMode()) return activity.tabs.current
        if (!Prefs.bgPlayback) return null
        return activity.tabs.tabs.firstOrNull { it.id == MediaControls.tabId && it.mediaPlaying }
            ?: activity.tabs.tabs.firstOrNull { it.mediaPlaying }
    }

    /** The media notification was tapped: show the tab that plays. */
    fun showMediaTab() {
        val tab = activity.tabs.tabs.firstOrNull { it.id == MediaControls.tabId } ?: return
        if (tab === activity.floating.floatingTab) { activity.floating.expandFloatingPlayer(); return }
        if (activity.tabSwitcher.visibility == View.VISIBLE) activity.closeTabSwitcher()
        if (activity.tabs.current === tab) activity.onTabSwitched(tab) else activity.tabs.select(tab)
    }

    // --- system picture-in-picture ---

    /** The tab shown in the PiP window (null when not in PiP). */
    var pipTab: TabManager.Tab? = null
    /** The floating window's controls (and the close target) hidden while in PiP. */
    private val pipHiddenViews = ArrayList<View>()

    /** Home pressed while a video plays → the video goes on in the system PiP window.
     *  There is ONE player. A video playing on the page (or in fullscreen) is
     *  floated first, exactly as the menu does, and the PiP window shows the
     *  floating player — the old separate path, which moved the whole page into the
     *  window, is gone. */
    fun enterPipIfPlaying() {
        if (!Prefs.autoPip || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        // already in the window (Home pressed again while it shows): nothing to enter
        if (isInPipMode()) return
        if (activity.floating.floatingTab == null) {
            val tab = activity.tabs.current ?: return
            if (!tab.mediaPlaying || tab.videoW <= 0) return
            val fullscreen = activity.chromeClient.activeCustomView() != null
            if (!fullscreen && !activity.isTabPageVisibleNow(tab)) return
            activity.floating.floatCurrentTab()
        }
        val tab = activity.floating.floatingTab ?: return
        if (!tab.mediaPlaying) return
        val r = activity.floating.floatAspectOf(tab).coerceIn(1 / 2.39f, 2.39f)
        val ratio = android.util.Rational((r * 1000).toInt(), 1000)
        pipTab = tab
        try {
            activity.enterPictureInPictureMode(
                android.app.PictureInPictureParams.Builder().setAspectRatio(ratio).build())
        } catch (_: Exception) { pipTab = null }
    }

    private class PipFloatPlace(val lp: ViewGroup.LayoutParams, val x: Float, val y: Float)
    /** Where the floating window was before it filled the PiP window. */
    private var pipFloatPlace: PipFloatPlace? = null

    /** The floating window becomes the whole PiP window: only the video shows
     *  (its stage keeps the page laid out at full size — see FloatStage). Set
     *  up once per PiP session — a second call saved the window it had itself
     *  made full-size as the place to return to. */
    fun showPipSurface() {
        if (pipFloatPlace != null) return
        val fw = activity.floating.floatingWindow ?: return
        pipHiddenViews.clear()
        pipFloatPlace = PipFloatPlace(fw.layoutParams, fw.translationX, fw.translationY)
        for (i in 0 until fw.childCount) {
            val c = fw.getChildAt(i)
            if (c !== activity.floating.floatingStage && c.visibility == View.VISIBLE) { c.visibility = View.GONE; pipHiddenViews += c }
        }
        activity.floating.floatCloseTarget?.takeIf { it.visibility == View.VISIBLE }?.let { it.visibility = View.GONE; pipHiddenViews += it }
        fw.translationX = 0f
        fw.translationY = 0f
        fw.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    /** Back from PiP (expanded, or closed): the floating player returns to its corner. */
    fun hidePipSurface() {
        pipHiddenViews.forEach { it.visibility = View.VISIBLE }
        pipHiddenViews.clear()
        pipTab = null
        val place = pipFloatPlace ?: return
        pipFloatPlace = null
        activity.floating.floatingWindow?.let { fw ->
            fw.layoutParams = place.lp
            fw.translationX = place.x
            fw.translationY = place.y
        }
    }
}
