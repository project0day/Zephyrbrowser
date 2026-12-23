package com.zephyr.browser

import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.flow.first

/** The look of the bars: colors, icons, haze, and the room they leave to the page. */
internal class BrowserChrome(private val activity: MainActivity) {

    /** The status and navigation bars: every color and icon change goes through here. */
    val navHaze by lazy { EdgeHaze(atTop = false, fadePx = activity.dp(20)) }
    /** Under the status bar and the floating address bar */
    val topHaze by lazy { EdgeHaze(atTop = true, fadePx = activity.dp(28)) }

    /** The address bar is one pill over the page instead of a bar above it. */
    val floatingBar: Boolean
        get() = Prefs.floatingBar && !Prefs.bottomSearchBar && Build.VERSION.SDK_INT >= 30

    /** Puts the address bar over the content stage (floating), above or below it. */
    fun placeBar() {
        val stage = activity.findViewById<FrameLayout>(R.id.contentStage)
        val column = stage.parent as LinearLayout
        val wasFloating = activity.topBar.parent === stage
        val inPlace = if (floatingBar) wasFloating
            else !wasFloating && (column.indexOfChild(activity.topBar) > column.indexOfChild(stage)) == Prefs.bottomSearchBar
        if (inPlace) return
        (activity.topBar.parent as ViewGroup).removeView(activity.topBar)
        val w = ViewGroup.LayoutParams.MATCH_PARENT
        val h = ViewGroup.LayoutParams.WRAP_CONTENT
        when {
            floatingBar -> stage.addView(activity.topBar, FrameLayout.LayoutParams(w, h, Gravity.TOP).apply {
                marginStart = activity.dp(8); marginEnd = activity.dp(8)
            })
            Prefs.bottomSearchBar -> column.addView(activity.topBar, LinearLayout.LayoutParams(w, h))
            else -> column.addView(activity.topBar, 0, LinearLayout.LayoutParams(w, h))
        }
        activity.topBar.minimumHeight = activity.dp(if (floatingBar) MainActivity.FLOATING_BAR_H else 54)
        if (wasFloating != floatingBar) applyChrome()
    }

    /** Where what hangs below the address bar starts inside the content stage. */
    fun underBar(): Int = (if (floatingBar) contentTop else 0) + activity.dp(6)

    /** The mode of what is on screen: the switcher shows either section, whatever
     *  the current tab is (closing the last private tab selects a normal one). */
    private fun chromeIsPrivate(): Boolean =
        if (activity.switcherVisible) activity.tabSwitcher.incognitoSection else activity.tabs.current?.incognito == true

    /** Paints the toolbar, the system bars and the views behind them for the mode in force. */
    fun applyChrome() {
        activity.homeView.setIncognito(activity.tabs.current?.incognito == true)
        if (chromeIsPrivate()) {
            activity.rootView.setBackgroundResource(R.drawable.bg_incognito_root)
            // The toolbar is the TOP of the gradient (status bar tint 0xFF2E1E4F
            // continues seamlessly into it); was a flat #241A3D.
            if (floatingBar) paintBar(PrivateColors.TOP) else activity.topBar.setBackgroundResource(R.drawable.bg_incognito_bar)
            paintOmnibox(editing = activity.omniboxInput.hasFocus())
            activity.omniboxInput.setTextColor(PrivateColors.ON_SURFACE)
            activity.omniboxInput.setHintTextColor(PrivateColors.ON_VARIANT)
            tintTabCounter(PrivateColors.ON_VARIANT)
        } else {
            activity.rootView.setBackgroundResource(0)
            val bg = ThemePalette.color(activity, R.attr.zBackground, 0xFFFFFFFF.toInt())
            activity.rootView.setBackgroundColor(bg)
            paintBar(resolveThemeColor(R.attr.zToolbar))
            paintOmnibox(editing = activity.omniboxInput.hasFocus())
            // The views whose XML takes these colors from the theme follow the user
            // theme too (the address field, find bar, error page)
            activity.omniboxInput.setTextColor(resolveThemeColor(R.attr.colorOnSurface))
            activity.omniboxInput.setHintTextColor(resolveThemeColor(R.attr.colorOnSurfaceVariant))
            tintTabCounter(resolveThemeColor(R.attr.colorOnSurfaceVariant))
            // the user theme last: it overrides the defaults above (it used to be
            // overwritten by them — text in a custom-colored field kept theme colors)
            ThemePalette.active(activity)?.let { t ->
                val field = if (floatingBar) floatingColor(t.toolbar) else t.field
                activity.omniboxInput.setTextColor(ThemePalette.onColor(field))
                activity.omniboxInput.setHintTextColor(ThemePalette.onColor(field, 0.6f))
                tintTabCounter(ThemePalette.onColor(t.toolbar, 0.75f))
                activity.findBar.setBackgroundColor(t.toolbar)
                activity.errorOverlay.setBackgroundColor(t.background)
            }
        }
        applyIconTints()
        // The theme is painted — a site color goes on top of it
        chromeColor = 0
        paintBars()
        siteColorFor(activity.tabs.current).takeIf { it != 0 }?.let { paintSiteChrome(it); chromeColor = it }
        // Incognito/theme repaints write statusBarColor /
        // systemUiVisibility and RESURRECTED the hidden status bar while a
        // fullscreen video was playing — re-assert the immersive hide then.
        activity.keepSystemBarsHiddenIfFullscreen()
    }

    /** The address bar in [color]: a full-width bar, or the floating pill. */
    private fun paintBar(color: Int) {
        if (!floatingBar) { activity.topBar.setBackgroundColor(color); return }
        val fill = floatingColor(color)
        activity.topBar.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = activity.dp(MainActivity.FLOATING_BAR_H) / 2f
            setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(fill, 0xF2))
            setStroke(activity.dp(1), ThemePalette.onColor(fill, 0.10f))
        }
    }

    /** The pill stands out from the haze of the same [color] around it. */
    private fun floatingColor(color: Int): Int =
        ThemePalette.mix(color, 0xFFFFFFFF.toInt(), if (ThemePalette.isDarkColor(color)) 0.10f else 0.6f)

    /** The load ring's color: the bar's own hue when a site colors it, else the
     *  accent — always far enough from the pill to be seen on it. */
    fun loadColor(): Int {
        val pill = floatingColor(when {
            chromeIsPrivate() -> PrivateColors.TOP
            chromeColor != 0 -> chromeColor
            else -> resolveThemeColor(R.attr.zToolbar)
        }) or 0xFF000000.toInt()
        val accent = if (chromeIsPrivate()) PrivateColors.ACCENT else com.zephyr.browser.settings.SettingsUi.accent(activity)
        val hsl = FloatArray(3)
        androidx.core.graphics.ColorUtils.colorToHSL(chromeColor, hsl)
        var color = accent or 0xFF000000.toInt()
        if (chromeColor != 0 && hsl[1] > 0.25f) {   // a grey bar has no hue to take
            hsl[1] = maxOf(hsl[1], 0.8f)
            color = androidx.core.graphics.ColorUtils.HSLToColor(hsl)
        }
        androidx.core.graphics.ColorUtils.colorToHSL(color, hsl)
        val step = if (ThemePalette.isDarkColor(pill)) 0.05f else -0.05f
        while (androidx.core.graphics.ColorUtils.calculateContrast(color, pill) < 2.5 && hsl[2] in 0.1f..0.9f) {
            hsl[2] += step
            color = androidx.core.graphics.ColorUtils.HSLToColor(hsl)
        }
        return color
    }

    /** With the site's color on, a page that declares none gives the haze its background's; 0 = the theme's color. */
    private fun pageHaze(): Int {
        val tab = activity.tabs.current ?: return 0
        if (!Prefs.siteColor || !floatingBar || tab.isHome || activity.homeView.visibility == View.VISIBLE) return 0
        return if (PageTheme.isFilter(activity.tabs.effectiveAppearance(tab))) 0 else tab.siteColor
    }

    /** The status bar in [color], or the haze of it when the screen goes on beneath. */
    private fun paintStatus(color: Int) {
        topHaze.color = color or 0xFF000000.toInt()
        activity.systemBars.setStatus(color, clear = floatingBar && !activity.switcherVisible)
    }

    /** The number and its frame in one color, like the icons beside it. */
    private fun tintTabCounter(color: Int) {
        activity.tabCounter.setTextColor(color)
        (activity.tabCounter.background?.mutate() as? android.graphics.drawable.GradientDrawable)?.setStroke(
            activity.resources.getDimensionPixelSize(R.dimen.tab_counter_stroke), color)
    }

    /** The system bars for what is on screen now; fullscreen paints its own. */
    fun paintBars() {
        if (activity.fullscreenContainer.visibility == View.VISIBLE) return
        val bg = ThemePalette.color(activity, R.attr.zBackground, 0xFFFFFFFF.toInt())
        when {
            activity.switcherVisible -> activity.tabSwitcher.surface.let {
                paintStatus(it); setLightStatusIcons(!ThemePalette.isDarkColor(it))
            }
            chromeIsPrivate() -> { paintStatus(PrivateColors.TOP); setLightStatusIcons(false) }
            chromeColor != 0 -> { paintStatus(chromeColor); setLightStatusIcons(!ThemePalette.isDarkColor(chromeColor)) }
            pageHaze() != 0 -> pageHaze().let { paintStatus(it); setLightStatusIcons(!ThemePalette.isDarkColor(it)) }
            else -> { paintStatus(statusBarColorFor(bg)); setLightStatusIcons(themeUsesLightStatusIcons()) }
        }
        applyNavBarColor()
    }

    /** Status bar icon appearance. `light` = "light status bar" = DARK icons
     *  (light backgrounds); false → white icons (dark backgrounds). API 30+ uses
     *  WindowInsetsControllerCompat, older devices fall back to systemUiVisibility. */
    fun setLightStatusIcons(light: Boolean) = activity.systemBars.setStatusIcons(light)

    /** Navigation bar icon appearance — the mirror of [setLightStatusIcons]
     *  for the BOTTOM system bar (API 26+; below that Android never light-styled nav). */
    fun setLightNavIcons(light: Boolean) = activity.systemBars.setNavIcons(light)

    /** The current theme's `windowLightStatusBar` (true = dark icons on light bg). */
    private fun themeUsesLightStatusIcons(): Boolean {
        ThemePalette.active(activity)?.let { return !ThemePalette.isDarkColor(it.toolbar) }
        val ta = activity.obtainStyledAttributes(Prefs.themeStyle(), intArrayOf(android.R.attr.windowLightStatusBar))
        val light = ta.getBoolean(0, false)
        ta.recycle()
        return light
    }

    fun applyIconTints() {
        val incognito = chromeIsPrivate()
        // On a user theme the icons follow its bar color (any color stays readable)
        val custom = ThemePalette.active(activity)
        val tint = if (incognito) PrivateColors.ON_VARIANT else custom?.let { ThemePalette.onColor(it.toolbar, 0.75f) } ?: resolveThemeColor(R.attr.colorOnSurfaceVariant)
        val lockTint = if (incognito) PrivateColors.ON_SURFACE else custom?.let { ThemePalette.onColor(it.field, 0.75f) } ?: resolveThemeColor(R.attr.colorOnSurfaceVariant)
        activity.findViewById<ImageButton>(R.id.btnHome).imageTintList = android.content.res.ColorStateList.valueOf(tint)
        activity.findViewById<ImageButton>(R.id.btnMenu).imageTintList = android.content.res.ColorStateList.valueOf(tint)
        activity.btnSiteSecurity.imageTintList = android.content.res.ColorStateList.valueOf(lockTint)
        activity.barActionButtons.forEach { it.imageTintList = android.content.res.ColorStateList.valueOf(tint) }
        // favicon stays UNTINTED (colored original) — deliberate
    }

    /** The
     *  address field's background for the mode in force — incognito, a user theme
     *  or the built-in theme — in display and in edit state. The focus change used
     *  to put the built-in edit drawable back whatever the mode was. */
    fun paintOmnibox(editing: Boolean) {
        // the floating bar is one pill: the field in it has no shape of its own
        if (floatingBar) { activity.omniboxPill.background = null; return }
        if (chromeIsPrivate()) {
            activity.omniboxPill.setBackgroundResource(R.drawable.bg_incognito_omnibox)
            return
        }
        activity.omniboxPill.setBackgroundResource(if (editing) R.drawable.bg_omnibox_edit else R.drawable.bg_omnibox)
        ThemePalette.active(activity)?.let { activity.omniboxPill.background?.mutate()?.setTint(it.field) }
        if (chromeColor != 0) activity.omniboxPill.background?.mutate()?.setTint(siteFieldColor(chromeColor))
    }

    // Toolbar in the site's color ----------------

    /** The site color painted on the chrome now (0 = the theme's own colors). */
    private var chromeColor = 0
    private var chromeAnim: android.animation.ValueAnimator? = null

    /** The color the chrome should wear for [tab]: its page's theme-color when the
     *  setting is on and a normal page is on screen (never home, private, fullscreen, the switcher). */
    private fun siteColorFor(tab: TabManager.Tab?): Int {
        if (!Prefs.siteColor || tab == null || tab.incognito || tab.isHome || activity.switcherVisible) return 0
        // Under a page palette the site's declared color is not what shows
        if (PageTheme.palette(activity.tabs.effectiveAppearance(tab)) != null) return 0
        if (activity.homeView.visibility == View.VISIBLE || activity.fullscreenContainer.visibility == View.VISIBLE) return 0
        return tab.themeColor
    }

    private fun siteFieldColor(bar: Int): Int =
        if (ThemePalette.isDarkColor(bar)) ThemePalette.mix(bar, 0xFFFFFFFF.toInt(), 0.14f)
        else ThemePalette.mix(bar, 0xFF000000.toInt(), 0.07f)

    /** Paints the toolbar, status bar, address field and icons in [bar]. */
    private fun paintSiteChrome(bar: Int) {
        paintBar(bar)
        paintStatus(bar)
        val field = if (floatingBar) floatingColor(bar) else siteFieldColor(bar)
        activity.omniboxPill.background?.mutate()?.setTint(field)
        activity.omniboxInput.setTextColor(ThemePalette.onColor(field))
        activity.omniboxInput.setHintTextColor(ThemePalette.onColor(field, 0.6f))
        tintTabCounter(ThemePalette.onColor(bar, 0.75f))
        val tint = android.content.res.ColorStateList.valueOf(ThemePalette.onColor(bar, 0.75f))
        activity.findViewById<ImageButton>(R.id.btnHome).imageTintList = tint
        activity.findViewById<ImageButton>(R.id.btnMenu).imageTintList = tint
        activity.btnSiteSecurity.imageTintList = android.content.res.ColorStateList.valueOf(ThemePalette.onColor(field, 0.75f))
        activity.barActionButtons.forEach { it.imageTintList = tint }
        setLightStatusIcons(!ThemePalette.isDarkColor(bar))
    }

    /** Brings the chrome to the color the current page asks for — with a short
     *  cross-fade when [animate] (a page's color arriving), at once otherwise. */
    fun refreshSiteColor(animate: Boolean) {
        val want = siteColorFor(activity.tabs.current)
        if (want == chromeColor) return
        // cleared first: a cancelled animation must not settle its old target
        chromeAnim?.let { old -> chromeAnim = null; old.cancel() }
        val themeBar = if (activity.tabs.current?.incognito == true) 0 else resolveThemeColor(R.attr.zToolbar)
        val from = if (chromeColor != 0) chromeColor else themeBar
        val to = if (want != 0) want else themeBar
        chromeColor = want
        fun settle() { if (want == 0) applyChrome() else paintSiteChrome(want) }
        if (!animate || from == 0 || to == 0) { settle(); return }
        chromeAnim = android.animation.ValueAnimator.ofArgb(from, to).apply {
            duration = 220
            addUpdateListener { paintSiteChrome(it.animatedValue as Int) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { if (chromeAnim === a) { chromeAnim = null; settle() } }
            })
            start()
        }
    }

    /** Through ThemePalette — a user theme paints the same chrome. */
    fun resolveThemeColor(attr: Int): Int = ThemePalette.color(activity, attr)

    /**
     * With the address bar on top, the status bar continues it — the toolbar color
     * (the built-in themes have toolbar == background, a user theme may not). With
     * the bar at the bottom the page meets the status bar: [bg].
     */
    private fun statusBarColorFor(bg: Int): Int =
        if (Prefs.bottomSearchBar) bg else resolveThemeColor(R.attr.zToolbar)

    /**
     * The system navigation bar. By default the page goes on under it, veiled in
     * the page's own color ([NavHaze]); a page that keeps something at its bottom
     * edge stops above a solid bar of that color instead. The other styles are
     * solid bars. Private mode keeps its purple.
     */
    fun applyNavBarColor() {
        if (activity.fullscreenContainer.visibility == View.VISIBLE) return
        val haze = Prefs.navHaze && !Prefs.bottomSearchBar && Build.VERSION.SDK_INT >= 30
        setEdgeToEdge(haze || floatingBar)
        val tab = activity.tabs.current
        val onPage = !activity.switcherVisible && tab != null && !tab.isHome && activity.homeView.visibility != View.VISIBLE
        val bg = ThemePalette.color(activity, R.attr.zBackground, 0xFFFFFFFF.toInt())
        val color = when {
            activity.switcherVisible -> activity.tabSwitcher.surface
            chromeIsPrivate() -> PrivateColors.NAV
            Prefs.bottomSearchBar || !haze && Prefs.navBarStyle == Prefs.NAV_TOOLBAR -> resolveThemeColor(R.attr.zToolbar)
            !onPage || tab == null || !haze && Prefs.navBarStyle == Prefs.NAV_BACKGROUND -> bg
            tab.siteColor != 0 && !PageTheme.isFilter(activity.tabs.effectiveAppearance(tab)) -> tab.siteColor
            else -> bg
        } or 0xFF000000.toInt()
        navHaze.strength = Prefs.navHazeStrength
        val pageFlows = haze && tab != null && tab.flowsUnderBars
        activity.systemBars.setNav(color, hazy = haze && navInset > 0)
        setLightNavIcons(androidx.core.graphics.ColorUtils.calculateLuminance(color) > 0.5)
        applyBottomInset(pageFlows)
        activity.tabs.edges = (if (floatingBar) contentTop else 0) to (if (haze) navInset else 0)
        applyTopInset(tab, if (pageFlows && imeInset <= navInset) navInset else 0)
    }

    private var edgeToEdge = false
    private var navInset = 0
    private var imeInset = 0
    var statusInset = 0

    /** Where the content clears the floating address bar. */
    private val contentTop: Int get() = statusInset + activity.dp(4 + MainActivity.FLOATING_BAR_H + 6)

    private fun setEdgeToEdge(on: Boolean) {
        if (edgeToEdge == on) return
        edgeToEdge = on
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(activity.window, !on)
        androidx.core.view.ViewCompat.requestApplyInsets(activity.rootView)
    }

    /** Edge to edge, the window no longer keeps clear of the bars and the keyboard
     *  by itself: the root does at the top and the sides, [applyBottomInset] below. */
    fun watchInsets() {
        activity.rootView.foreground = navHaze
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(activity.rootView) { v, insets ->
            if (!edgeToEdge) {
                v.setPadding(0, 0, 0, 0)
                navInset = 0; imeInset = 0; statusInset = 0
                navHaze.barHeight = 0
                applyNavBarColor()
                return@setOnApplyWindowInsetsListener insets
            }
            val fullscreen = activity.fullscreenContainer.visibility == View.VISIBLE
            val b = if (fullscreen) androidx.core.graphics.Insets.NONE else insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, if (floatingBar) 0 else b.top, b.right, 0)
            if (!fullscreen) statusInset = if (floatingBar) b.top else 0
            navInset = b.bottom
            imeInset = if (fullscreen) 0 else insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            navHaze.barHeight = navInset
            applyNavBarColor()
            WindowInsetsCompat.CONSUMED
        }
    }

    /** What the floating address bar and the status bar take at the top of each view. */
    private fun applyTopInset(tab: TabManager.Tab?, pageBottom: Int) {
        val top = if (floatingBar) contentTop else 0
        val flows = floatingBar && tab != null && tab.flowsUnderBars
        fun margin(v: View, by: Int) {
            val lp = v.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            if (lp.topMargin != by) { lp.topMargin = by; v.layoutParams = lp }
        }
        if (floatingBar) margin(activity.topBar, statusInset + activity.dp(4))
        margin(activity.webContainer, if (flows) 0 else top)
        margin(activity.findViewById(R.id.pageProgress), if (floatingBar) top - activity.dp(4) else 0)
        activity.homeView.topInset = top
        activity.tabSwitcher.setPadding(0, statusInset, 0, 0)
        topHaze.barHeight = top
        topHaze.strength = Prefs.topHazeStrength
        tab?.let { givePageInsets(it, if (flows) top else 0, pageBottom) }
    }

    /** Has the page of [tab] keep its start and its own bars clear of ours ([NavColor]). */
    private fun givePageInsets(tab: TabManager.Tab, top: Int, bottom: Int) {
        val wv = tab.webView ?: return
        activity.tabs.armEdges(tab, wv)
        if (tab.pageTopInset == top && tab.pageBottomInset == bottom) return
        tab.pageTopInset = top
        tab.pageBottomInset = bottom
        wv.evaluateJavascript("window.__zInsets&&__zInsets($top,$bottom)", null)
        (wv.parent as? SwipeRefreshLayout)?.setProgressViewOffset(false, top - activity.dp(40), top + activity.dp(64))
    }

    /** What the keyboard or the navigation bar takes at the bottom of each view. */
    private fun applyBottomInset(pageFlows: Boolean) {
        val typing = imeInset > navInset
        val under = if (typing) 0 else navInset
        (activity.findViewById<View>(R.id.contentStage).parent as? View)?.let {
            val pad = if (typing) imeInset else 0
            if (it.paddingBottom != pad) it.setPadding(0, 0, 0, pad)
        }
        activity.homeView.bottomInset = under
        activity.tabSwitcher.bottomInset = if (typing) imeInset else navInset
        fun lift(v: View, by: Int) {
            val lp = v.layoutParams as? ViewGroup.MarginLayoutParams ?: return
            if (lp.bottomMargin != by) { lp.bottomMargin = by; v.layoutParams = lp }
        }
        lift(activity.webContainer, if (pageFlows) 0 else under)
        lift(activity.findBar, under)
        lift(activity.translateBar, under + activity.dp(12))
    }
}
