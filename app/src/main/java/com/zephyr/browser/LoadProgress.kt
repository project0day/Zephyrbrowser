package com.zephyr.browser

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import android.webkit.WebView
import android.widget.ProgressBar
import androidx.core.content.ContextCompat
import com.zephyr.browser.settings.SettingsUi
import com.zephyr.browser.ui.GlowProgressDrawable
import com.zephyr.browser.ui.LoadRing

/** Shows how far the page on screen has loaded: a ring on the floating address
 *  bar, or a line on the edge of the full-width one. */
internal class LoadProgress(private val activity: MainActivity) {

    private val line by lazy { activity.findViewById<ProgressBar>(R.id.pageProgress) }
    private val ring by lazy {
        LoadRing(activity.resources.displayMetrics.density, activity.dp(MainActivity.FLOATING_BAR_H) / 2f)
            .also { activity.topBar.foreground = it }
    }
    private var ringShown = false

    /**
     * WebViews whose document is really loading, between onPageStarted and
     * onPageFinished. WebView also reports progress for same-document navigations
     * (history.replaceState / #hash changes a page makes while scrolling); those
     * are not loads and must not flash the progress.
     */
    private val documentLoads: MutableSet<WebView> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap())

    fun markDocumentLoad(view: WebView, loading: Boolean) {
        if (loading) documentLoads.add(view) else documentLoads.remove(view)
    }

    /** Progress of [view]: shown only for the tab on screen and a real load. */
    fun onProgress(view: WebView, percent: Int) {
        if (!activity.isCurrentView(view)) return
        if (percent >= 100) finish() else if (percent > 0 && view in documentLoads) show(percent)
    }

    /** Another tab is on screen: its own load is shown, not the one of the tab left. */
    fun follow(view: WebView?) {
        hide()
        if (view != null) view.progress.let { if (it < 100) onProgress(view, it) }
    }

    private fun show(percent: Int) {
        if (Prefs.progressRing && activity.chrome.floatingBar) {
            hideLine()
            ringShown = true
            ring.flowing = Prefs.progressGlow && ValueAnimator.areAnimatorsEnabled()
            ring.show(percent / 100f, activity.chrome.loadColor())
        } else {
            if (ringShown) hideRing()
            showLine(percent)
        }
    }

    private fun finish() {
        if (ringShown) { ringShown = false; ring.finish() }
        if (line.visibility != View.VISIBLE) return
        ObjectAnimator.ofInt(line, "progress", line.progress, 100).setDuration(120).start()
        line.animate().alpha(0f).setStartDelay(160).setDuration(200).withEndAction { hideLine() }.start()
    }

    private fun hide() {
        hideRing()
        hideLine()
    }

    private fun hideRing() {
        ringShown = false
        if (activity.topBar.foreground != null) ring.hide()
    }

    private fun hideLine() {
        if (line.visibility == View.GONE) return
        line.animate().cancel()
        line.visibility = View.GONE
        line.progress = 0
    }

    private fun showLine(percent: Int) {
        line.animate().cancel()
        line.alpha = 1f
        if (line.visibility != View.VISIBLE) {
            // The look is chosen per load — the setting and the accent may have
            // changed since the last one
            val accent = SettingsUi.accent(activity)
            line.progressDrawable = if (Prefs.progressGlow) GlowProgressDrawable(accent)
                else ContextCompat.getDrawable(activity, android.R.drawable.progress_horizontal)
            line.progressBackgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            line.progressTintList = if (Prefs.progressGlow) null else ColorStateList.valueOf(accent)
            line.progress = 0
            line.visibility = View.VISIBLE
        }
        // animate to the new value so the line glides instead of jumping
        ObjectAnimator.ofInt(line, "progress", line.progress, percent).setDuration(180).start()
    }
}
