package com.zephyr.browser

import android.os.Build
import android.view.View
import android.view.Window
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsControllerCompat

/**
 * The one owner of the browser window's status and navigation bars.
 *
 * The browser paints its colors here (theme, site color, incognito, fullscreen)
 * as the bars' base. A window on top of the browser that must not show the
 * bars in the browser's colors (the AI chat) puts a [cover] on them: while it
 * is in place the bars show the cover over the base, whatever the browser
 * repaints meanwhile (returning to the app, a page's color arriving); taking
 * it away shows the base as it is now, not as it was when the cover went on.
 */
class SystemBars(private val window: Window, private val haze: EdgeHaze, private val afterPaint: () -> Unit = {}) {

    /** What a window on top shows in the bars: a shade over the status bar, its own navigation bar color. */
    class Cover(val statusShade: Int, val navColor: Int)

    private var status = 0
    private var nav = 0
    private var navHazy = false
    private var statusClear = false
    private var statusLight = false
    private var navLight = false
    private val covers = ArrayList<Cover>()
    // afterPaint may repaint the bars itself (fullscreen paints them black); that
    // repaint must not call it again, or the two recurse until the stack overflows
    private var inAfterPaint = false

    init {
        // the base starts as the window is, so a first partial repaint changes only its part
        status = window.statusBarColor
        nav = window.navigationBarColor
        val c = WindowInsetsControllerCompat(window, window.decorView)
        statusLight = c.isAppearanceLightStatusBars
        navLight = c.isAppearanceLightNavigationBars
    }

    /** [clear]: the screen goes on under the status bar and paints [color] there itself. */
    fun setStatus(color: Int, clear: Boolean = false) { status = color; statusClear = clear; paint() }
    /** [hazy]: the screen goes on under the navigation bar, veiled in [color]. */
    fun setNav(color: Int, hazy: Boolean = false) { nav = color; navHazy = hazy; paint() }
    fun setStatusIcons(light: Boolean) { statusLight = light; paint() }
    fun setNavIcons(light: Boolean) { navLight = light; paint() }

    /** Puts [c] on the bars until [uncover]; the latest cover wins. */
    fun cover(c: Cover) { covers.remove(c); covers += c; paint() }

    fun uncover(c: Cover) { if (covers.remove(c)) paint() }

    private fun paint() {
        val top = covers.lastOrNull()
        val hazy = navHazy && top == null
        haze.color = if (hazy) nav else 0
        try {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            if (top == null) {
                window.statusBarColor = if (statusClear) android.graphics.Color.TRANSPARENT else status
                window.navigationBarColor = if (hazy) android.graphics.Color.TRANSPARENT else nav
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
                icons(statusLight, navLight)
            } else {
                window.statusBarColor = ColorUtils.compositeColors(top.statusShade, status or OPAQUE)
                window.navigationBarColor = top.navColor
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced = false
                icons(false, !ThemePalette.isDarkColor(top.navColor))
            }
        } catch (_: Throwable) {}
        if (inAfterPaint) return
        inAfterPaint = true
        try { afterPaint() } finally { inAfterPaint = false }
    }

    private fun icons(lightStatus: Boolean, lightNav: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.isAppearanceLightStatusBars = lightStatus
            c.isAppearanceLightNavigationBars = lightNav
            return
        }
        @Suppress("DEPRECATION")
        var flags = window.decorView.systemUiVisibility
        @Suppress("DEPRECATION")
        flags = if (lightStatus) flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        else flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        if (Build.VERSION.SDK_INT >= 26) {
            @Suppress("DEPRECATION")
            flags = if (lightNav) flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            else flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        }
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = flags
    }

    /** Lets a window above an activity that has [SystemBars] reach them. */
    interface Host { val systemBars: SystemBars }

    private companion object { const val OPAQUE = 0xFF000000.toInt() }
}
