package com.zephyr.browser

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.zephyr.browser.ui.MenuSheets
import kotlinx.coroutines.flow.first

/** The page's address with its actions, shown over the page when the address bar is tapped. */
internal class UrlPanel(private val activity: MainActivity) {

    // Chrome-style INLINE url bar
    var urlOverlayPanel: LinearLayout? = null
    private var urlOverlayScrim: View? = null

    /**
     * Chrome-style INLINE url bar — a compact row DIRECTLY BELOW the omnibox, in
     * the same place where search suggestions appear. The row now carries the URL
     * text on the LEFT (weight=1) and the actions [share] [copy] [pencil]
     * right-aligned; the ⋮ button is GONE. The row no longer REPLACES edit mode —
     * it coexists with it (see enterOmniboxEdit): the omnibox is
     * selected+editable at the same time and the suggestions dropdown is pushed
     * BELOW the action row so both are usable.
     */
    fun showUrlBarOverlay() {
        val tab = activity.tabs.current ?: return
        if (tab.isHome) { activity.omniboxRequestFocus(); return }
        val url = tab.webView?.url ?: tab.pageUrlSnapshot
        if (url.isEmpty()) return
        if (urlOverlayPanel == null) buildUrlOverlay()
        val panel = urlOverlayPanel ?: return
        val scrim = urlOverlayScrim ?: return
        val row = panel.getChildAt(0) as? LinearLayout ?: return
        // (re)bind the URL text — index 0, the URL now leads the row and the
        // three action buttons sit after it (right-aligned)
        (row.getChildAt(0) as? TextView)?.text = url
        (panel.layoutParams as FrameLayout.LayoutParams).topMargin = activity.chrome.underBar()
        panel.visibility = View.VISIBLE
        scrim.visibility = View.VISIBLE
        panel.bringToFront(); scrim.bringToFront(); panel.bringToFront()
        // The action row lives in the suggestions area — push the
        // suggestions dropdown below it so nothing overlaps while editing
        try {
            val lp = activity.suggestions.suggestionsPanel.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.topMargin = activity.chrome.underBar() + activity.dp(56)
                activity.suggestions.suggestionsPanel.layoutParams = lp
            }
        } catch (_: Exception) {}
        panel.post(object : Runnable {
            override fun run() {
                // retry until the row is actually measured (panel GONE → stop)
                if (panel.visibility != View.VISIBLE) return
                if (panel.height <= 0) { panel.post(this); return }
                try {
                    val lp = activity.suggestions.suggestionsPanel.layoutParams as? FrameLayout.LayoutParams ?: return
                    lp.topMargin = activity.chrome.underBar() + panel.height + activity.dp(2)
                    activity.suggestions.suggestionsPanel.layoutParams = lp
                    activity.suggestions.suggestionsPanel.bringToFront()
                } catch (_: Exception) {}
            }
        })
        panel.translationY = -activity.dp(14).toFloat()
        panel.alpha = 0f
        panel.animate().cancel()
        panel.animate().translationY(0f).alpha(1f)
            .setDuration(190)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.3f))
            .start()
    }

    private fun buildUrlOverlay() {
        val stage = activity.findViewById<FrameLayout>(R.id.contentStage)
        // Transparent scrim: first tap anywhere on the page closes the overlay
        // ( also leaves edit mode — the omnibox loses focus + keyboard)
        val scrim = View(activity).apply {
            visibility = View.GONE
            isClickable = true
            setOnClickListener {
                hideUrlBarOverlay()
                activity.omniboxInput.clearFocus()
                val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(activity.omniboxInput.windowToken, 0)
            }
        }
        urlOverlayScrim = scrim
        stage.addView(scrim, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            elevation = 14f
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(ThemePalette.color(activity, R.attr.zToolbar, 0xFF202124.toInt()))
                cornerRadius = activity.dp(16).toFloat()
            }
            clipToOutline = true
            visibility = View.GONE
            setPadding(activity.dp(6), activity.dp(6), activity.dp(6), activity.dp(6))
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // Dismiss=false keeps the row on screen (used by actions that do NOT
        // leave edit mode — copy / pencil). Dismissing actions also drop the
        // omnibox focus so the row does not linger without editing.
        fun circleBtn(iconRes: Int, desc: String, dismiss: Boolean = true, onClick: (View) -> Unit): ImageButton =
            ImageButton(activity).apply {
                setImageResource(iconRes)
                background = com.zephyr.browser.ui.MenuSheets.roundedRipple(activity, 22)
                setPadding(activity.dp(11), activity.dp(11), activity.dp(11), activity.dp(11))
                layoutParams = LinearLayout.LayoutParams(activity.dp(42), activity.dp(42)).apply { marginEnd = activity.dp(2) }
                imageTintList = android.content.res.ColorStateList.valueOf(
                    com.zephyr.browser.settings.SettingsUi.color(activity, R.attr.colorOnSurfaceVariant))
                contentDescription = desc
                setOnClickListener {
                    if (dismiss) {
                        hideUrlBarOverlay()
                        activity.omniboxInput.clearFocus()
                    }
                    onClick(it)
                }
            }
        // The URL text leads the row (weight=1) and the three actions —
        // share, copy, pencil — sit right-aligned after it; same circleBtn
        // style and the same dismiss semantics as. The ⋮ button was REMOVED.
        val urlText = TextView(activity).apply {
            textSize = 15f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.content.res.ColorStateList.valueOf(
                com.zephyr.browser.settings.SettingsUi.color(activity, R.attr.colorOnSurface)))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = activity.dp(8)
            }
            isClickable = true
            // The omnibox above already holds focus while this row is visible
            // — a tap on the URL text must not re-request focus or close
            // anything (the user edits directly in the omnibox field)
            setOnClickListener { }
        }
        row.addView(urlText)
        row.addView(circleBtn(R.drawable.ic_share, activity.getString(R.string.nav_share)) {
            activity.tabs.current?.let { activity.tools.shareLink(it.webView?.url ?: it.pageUrlSnapshot, it.title) }
        })
        // Copy does not interrupt editing — the row + keyboard stay
        row.addView(circleBtn(R.drawable.ic_copy, activity.getString(R.string.menu_copy_link), dismiss = false) {
            activity.tools.copyCurrentLink()
        })
        // Redundant now (a tap on the omnibox already edits) but kept working
        // as a harmless fallback for muscle memory
        row.addView(circleBtn(R.drawable.ic_edit, activity.getString(R.string.url_edit), dismiss = false) {
            activity.enterOmniboxEdit()
        })
        panel.addView(row, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        urlOverlayPanel = panel
        stage.addView(panel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
            marginStart = activity.dp(8)
            marginEnd = activity.dp(8)
        })
    }

    fun hideUrlBarOverlay() {
        val panel = urlOverlayPanel ?: return
        panel.visibility = View.GONE
        urlOverlayScrim?.visibility = View.GONE
        // Restore the suggestions dropdown position (it was pushed below
        // the action row while the row was on screen)
        try {
            val lp = activity.suggestions.suggestionsPanel.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && lp.topMargin != activity.chrome.underBar()) {
                lp.topMargin = activity.chrome.underBar()
                activity.suggestions.suggestionsPanel.layoutParams = lp
            }
        } catch (_: Exception) {}
    }
}
