package com.zephyr.browser.settings

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.fragment.app.Fragment
import com.zephyr.browser.ui.ZDialogBuilder
import com.zephyr.browser.BurnOptions
import com.zephyr.browser.HomeTools
import com.zephyr.browser.HomeToolsEditor
import com.zephyr.browser.AdBlockManager
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.SearchEngines
import com.zephyr.browser.VaultCrypto
import com.zephyr.browser.db.AppDb
import com.zephyr.browser.panels.PanelUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import java.io.File
import java.security.SecureRandom

// ===================================================================== Appearance (
// theme GALLERY with live previews + page appearance live-apply)
// =====================================================================

class AppearancePrefsFragment : PrefsScreen() {

    companion object {
        const val THEME = "theme"
        const val BARS = "bars"
        const val PAGES = "pages"
        const val ANIMATIONS = "anim"

        fun of(section: String?) = AppearancePrefsFragment().withSection(section ?: THEME)
    }

    override fun title(ctx: android.content.Context): String = ctx.getString(when (section) {
        BARS -> R.string.sx_bars
        PAGES -> R.string.sx_pages
        ANIMATIONS -> R.string.sx_anim
        else -> R.string.sx_theme
    })

    override fun build(ctx: android.content.Context, col: LinearLayout) {
        val act = settings ?: return
        when (section) {
            BARS -> bars(ctx, col)
            PAGES -> pages(ctx, col)
            ANIMATIONS -> animations(ctx, col)
            else -> theme(ctx, act, col)
        }
    }

    private fun theme(ctx: android.content.Context, act: SettingsActivity, col: LinearLayout) {
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.set_theme)))
        col.addView(themeGallery(ctx, act))

        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.accent_section)))
        fun accentValue(): String =
            if (Prefs.customAccent != 0) "#%06X".format(0xFFFFFF and Prefs.customAccent)
            else getString(R.string.accent_default)
        val accentRow = SettingsUi.clickRow(ctx, R.drawable.ic_palette, getString(R.string.accent_color), accentValue()) {
            accentDialog(ctx)
        }
        accentValueView = accentRow.getChildAt(2) as? TextView
        col.addView(accentRow)

        // Night mode by schedule: the app theme and the pages flip automatically
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.set_night_schedule)))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_palette, getString(R.string.set_night_schedule),
            getString(R.string.set_night_schedule_sum), Prefs.nightSchedule) {
            Prefs.setNightSchedule(it)
            (activity as? com.zephyr.browser.MainActivity)?.applyNightSchedule()
        })
        fun nightTime(min: Int): String = String.format(java.util.Locale.US, "%02d:%02d", min / 60, min % 60)
        val fromRow = SettingsUi.clickRow(ctx, R.drawable.ic_arrow_up, getString(R.string.set_night_from),
            nightTime(Prefs.nightStart)) { pickNightTime(start = true) }
        val toRow = SettingsUi.clickRow(ctx, R.drawable.ic_arrow_up, getString(R.string.set_night_to),
            nightTime(Prefs.nightEnd)) { pickNightTime(start = false) }
        nightFromValueView = fromRow.getChildAt(2) as? TextView
        nightToValueView = toRow.getChildAt(2) as? TextView
        col.addView(fromRow)
        col.addView(toRow)
    }

    private fun bars(ctx: android.content.Context, col: LinearLayout) {
        val bottomRow = SettingsUi.switchRow(ctx, R.drawable.ic_search, getString(R.string.set_bottom_search_bar),
            getString(R.string.set_bottom_search_bar_sum), Prefs.bottomSearchBar) {
            // the browser moves the bar itself when it comes back to the front
            Prefs.setBottomSearchBar(it)
        }
        bottomBarSwitch = findSwitch(bottomRow)
        col.addView(bottomRow)
        // The whole bar (order, fixed buttons and actions) in one editor
        var barValue: TextView? = null
        val barRow = SettingsUi.clickRowSummary(ctx, R.drawable.ic_widgets, getString(R.string.set_bar_layout),
            BarEditor.summary(ctx)) {
            BarEditor.show(ctx) {
                barValue?.text = BarEditor.summary(ctx)
                bottomBarSwitch?.let { sw -> if (sw.isChecked != Prefs.bottomSearchBar) sw.isChecked = Prefs.bottomSearchBar }
            }
        }
        barValue = SettingsUi.summaryOf(barRow)
        col.addView(barRow)
        col.addView(navRow(ctx, R.drawable.ic_list, R.string.set_menu, R.string.root_sum_menu, "menu"))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_widgets, getString(R.string.floating_bar),
            getString(R.string.floating_bar_sum), Prefs.floatingBar) { Prefs.setFloatingBar(it) })
        col.addView(SettingsUi.sliderRow(ctx, R.drawable.ic_palette, getString(R.string.top_haze_strength),
            1, 10, Prefs.topHazeStrength) { Prefs.setTopHazeStrength(it) })

        val navNames = resources.getStringArray(R.array.nav_bar_styles)
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.nav_bar_style)))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_palette, getString(R.string.nav_haze),
            getString(R.string.nav_haze_sum), Prefs.navHaze) { Prefs.setNavHaze(it) })
        col.addView(SettingsUi.sliderRow(ctx, R.drawable.ic_palette, getString(R.string.nav_haze_strength),
            1, 10, Prefs.navHazeStrength) { Prefs.setNavHazeStrength(it) })
        col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_palette, getString(R.string.nav_bar_style),
            navNames, Prefs.navBarStyle) { Prefs.setNavBarStyle(it) })
    }

    private fun pages(ctx: android.content.Context, col: LinearLayout) {
        fun appearanceValue(): String = getString(com.zephyr.browser.PageTheme.nameRes(Prefs.pageAppearance))
        val appearanceRow = SettingsUi.clickRow(ctx, R.drawable.ic_palette, getString(R.string.set_page_appearance), appearanceValue()) {
            val ids = com.zephyr.browser.PageTheme.ORDER
            val names = ids.map { getString(com.zephyr.browser.PageTheme.nameRes(it)) }.toTypedArray()
            fun set(id: Int) {
                Prefs.setPageAppearance(id)
                (activity as? com.zephyr.browser.MainActivity)?.styles?.applyPageAppearance(id)
                appearanceValueView?.text = appearanceValue()
            }
            ZDialogBuilder(ctx)
                .setTitle(R.string.set_page_appearance)
                .setSingleChoiceItems(names, ids.indexOf(Prefs.pageAppearance)) { d, which ->
                    d.dismiss()
                    val id = ids[which]
                    if (id == com.zephyr.browser.PageTheme.CUSTOM) {
                        com.zephyr.browser.ui.ColorPickerSheet.show(ctx, getString(R.string.appearance_custom_bg), Prefs.pageCustomBg) { c ->
                            if (c != null) { Prefs.setPageCustomBg(c or 0xFF000000.toInt()); set(id) }
                        }
                    } else set(id)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        appearanceValueView = appearanceRow.getChildAt(2) as? TextView
        col.addView(appearanceRow)
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_palette, getString(R.string.set_site_color),
            getString(R.string.h_site_color), Prefs.siteColor) { Prefs.setSiteColor(it) })
    }

    private fun animations(ctx: android.content.Context, col: LinearLayout) {
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_tabs, getString(R.string.set_tab_animations),
            getString(R.string.h_tab_animations), Prefs.tabAnimations) { Prefs.setTabAnimations(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_flash_on, getString(R.string.set_progress_glow),
            getString(R.string.h_progress_glow), Prefs.progressGlow) { Prefs.setProgressGlow(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_reload, getString(R.string.set_progress_ring),
            getString(R.string.h_progress_ring), Prefs.progressRing) { Prefs.setProgressRing(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_notification, getString(R.string.set_haptics),
            getString(R.string.h_haptics), Prefs.haptics) { Prefs.setHaptics(it) })
    }

    private var appearanceValueView: TextView? = null
    private var bottomBarSwitch: com.google.android.material.materialswitch.MaterialSwitch? = null
    private var accentValueView: TextView? = null
    private var nightFromValueView: TextView? = null
    private var nightToValueView: TextView? = null

    /** Material time picker for the night-mode window boundaries. */
    private fun pickNightTime(start: Boolean) {
        val ctx = context ?: return
        val current = if (start) Prefs.nightStart else Prefs.nightEnd
        val builder = com.google.android.material.timepicker.MaterialTimePicker.Builder()
            .setTimeFormat(if (android.text.format.DateFormat.is24HourFormat(ctx))
                com.google.android.material.timepicker.TimeFormat.CLOCK_24H
            else com.google.android.material.timepicker.TimeFormat.CLOCK_12H)
            .setHour(current / 60)
            .setMinute(current % 60)
            .setTitleText(if (start) R.string.set_night_from else R.string.set_night_to)
            .build()
        builder.addOnPositiveButtonClickListener {
            val minutes = builder.hour * 60 + builder.minute
            if (start) {
                Prefs.setNightWindow(minutes, Prefs.nightEnd)
                nightFromValueView?.text = String.format(java.util.Locale.US, "%02d:%02d", minutes / 60, minutes % 60)
            } else {
                Prefs.setNightWindow(Prefs.nightStart, minutes)
                nightToValueView?.text = String.format(java.util.Locale.US, "%02d:%02d", minutes / 60, minutes % 60)
            }
            (activity as? com.zephyr.browser.MainActivity)?.applyNightSchedule()
        }
        builder.show(childFragmentManager, "nightTime")
    }

    /** Grid (3 columns) of theme preview mockups with names + selection mark. */
    /** Rows of previews + the user themes (see ThemeGallery). */
    private fun themeGallery(ctx: android.content.Context, act: SettingsActivity): LinearLayout =
        ThemeGallery(ctx, act).build()

    // ==== custom accent color ====

    /** Material-ish accent presets offered in the dialog (4-column grid). */
    private val accentPresets = intArrayOf(
        0xFF0E9F6E.toInt(), 0xFF14B8A6.toInt(), 0xFFD97706.toInt(), 0xFFEA580C.toInt(),
        0xFFDC2626.toInt(), 0xFFE11D48.toInt(), 0xFF7C3AED.toInt(), 0xFFA78BFA.toInt(),
        0xFF0891B2.toInt(), 0xFF15803D.toInt(), 0xFF5B5B66.toInt(), 0xFF92400E.toInt())

    /** Parses "#RRGGBB" / "#AARRGGBB" (leading # optional); null when invalid. */
    private fun parseAccentHex(raw: String): Int? {
        val hex = raw.trim().removePrefix("#")
        if (hex.length != 6 && hex.length != 8) return null
        return try {
            val c = Color.parseColor("#$hex")
            if (hex.length == 6) c or 0xFF000000.toInt() else c
        } catch (_: IllegalArgumentException) { null }
    }

    /** Perceived brightness 0..1 — used to tint the check mark on a swatch. */
    private fun luminance(c: Int): Float =
        0.299f * ((c shr 16 and 0xFF) / 255f) +
        0.587f * ((c shr 8 and 0xFF) / 255f) +
        0.114f * ((c and 0xFF) / 255f)

    /** Accent picker: live preview strip + 12 swatches + "Default" + HEX input. */
    private fun accentDialog(ctx: android.content.Context) {
        val themeDefault = SettingsUi.themedColor(ctx, R.attr.colorPrimary)
        // Tap a colour / spectrum / HEX in one sheet
        if (Prefs.colorSheet) {
            com.zephyr.browser.ui.ColorPickerSheet.show(ctx, getString(R.string.accent_color),
                Prefs.userAccent, defaultColor = themeDefault) { picked ->
                Prefs.setCustomAccent(picked ?: 0)
                // the accent recolours the whole screen: rebuild it in place
                (activity as? SettingsActivity)?.reloadScreen("appearance.theme")
            }
            return
        }
        var pending = Prefs.userAccent              // 0 = theme default
        fun effective(): Int = if (pending != 0) pending else themeDefault

        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(20), ctx.dp(6), ctx.dp(20), ctx.dp(2))
        }

        // ---- live preview strip: mini FAB + switch-like pill ----
        val fabDot = View(ctx)
        val pillTrack = View(ctx)
        wrap.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(2), ctx.dp(8), ctx.dp(2), ctx.dp(12))
            addView(fabDot.apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(effective())
                }
                layoutParams = LinearLayout.LayoutParams(ctx.dp(34), ctx.dp(34))
            })
            addView(android.widget.FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ctx.dp(52), ctx.dp(30)).apply {
                    marginStart = ctx.dp(14)
                }
                addView(pillTrack.apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = ctx.dp(15).toFloat()
                        setColor(effective())
                    }
                    layoutParams = android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT)
                })
                addView(View(ctx).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(0xFFFFFFFF.toInt())
                    }
                    layoutParams = android.widget.FrameLayout.LayoutParams(ctx.dp(24), ctx.dp(24),
                        android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.END).apply {
                        marginEnd = ctx.dp(3)
                    }
                })
            })
        })

        // ---- 12 accent swatches in a 4-column grid; selected = ring + check ----
        val swatchDrawables = mutableListOf<android.graphics.drawable.GradientDrawable>()
        val swatchChecks = mutableListOf<android.widget.ImageView>()
        val cells = mutableListOf<android.widget.FrameLayout>()
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var srow: LinearLayout? = null
        for (c in accentPresets) {
            if (cells.size % 4 == 0) {
                srow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(srow)
            }
            val cell = android.widget.FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(0, ctx.dp(46), 1f).apply {
                    marginEnd = ctx.dp(6); bottomMargin = ctx.dp(6)
                }
                isClickable = true
                foreground = SettingsUi.ripple(ctx)
            }
            val circleDrawable = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(c)
            }
            cell.addView(View(ctx).apply {
                background = circleDrawable
                layoutParams = android.widget.FrameLayout.LayoutParams(ctx.dp(40), ctx.dp(40),
                    android.view.Gravity.CENTER)
            })
            val check = android.widget.ImageView(ctx).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    if (luminance(c) > 0.6f) 0xFF1F1F1F.toInt() else 0xFFFFFFFF.toInt())
                layoutParams = android.widget.FrameLayout.LayoutParams(ctx.dp(20), ctx.dp(20),
                    android.view.Gravity.CENTER)
                visibility = View.INVISIBLE
            }
            cell.addView(check)
            cells.add(cell)
            swatchDrawables.add(circleDrawable)
            swatchChecks.add(check)
            srow?.addView(cell)
        }
        wrap.addView(grid)

        // ---- "Default" row: clears the override back to the theme accent ----
        val defaultCircleDrawable = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(themeDefault)
        }
        val defaultCheck = android.widget.ImageView(ctx).apply {
            setImageResource(R.drawable.ic_check)
            imageTintList = android.content.res.ColorStateList.valueOf(themeDefault)
            layoutParams = LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20))
            visibility = View.INVISIBLE
        }
        val defaultRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(2), ctx.dp(8), ctx.dp(2), ctx.dp(2))
            isClickable = true
            foreground = SettingsUi.ripple(ctx)
            addView(View(ctx).apply {
                background = defaultCircleDrawable
                layoutParams = LinearLayout.LayoutParams(ctx.dp(34), ctx.dp(34))
            })
            addView(TextView(ctx).apply {
                text = getString(R.string.accent_default)
                textSize = 14.5f
                setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = ctx.dp(12)
                }
            })
            addView(defaultCheck)
        }
        wrap.addView(defaultRow)

        // ---- HEX input row (HomePrefsFragment.hexDialog pattern) ----
        val hexInput = PanelUi.dialogField(ctx, getString(R.string.accent_hex_hint),
            if (Prefs.userAccent != 0) "#%06X".format(0xFFFFFF and Prefs.userAccent) else "")
        wrap.addView(PanelUi.fieldWrap(hexInput))

        // re-renders check/ring marks + live preview for the current [pending]
        fun renderSelection() {
            val onSurface = SettingsUi.themedColor(ctx, R.attr.colorOnSurface)
            for (i in accentPresets.indices) {
                val sel = pending == accentPresets[i]
                swatchDrawables[i].setStroke(ctx.dp(2), if (sel) onSurface else 0x00000000)
                swatchChecks[i].visibility = if (sel) View.VISIBLE else View.INVISIBLE
            }
            val def = pending == 0
            defaultCircleDrawable.setStroke(ctx.dp(2), if (def) onSurface else 0x00000000)
            defaultCheck.visibility = if (def) View.VISIBLE else View.INVISIBLE
            val a = effective()
            (fabDot.background as? android.graphics.drawable.GradientDrawable)?.setColor(a)
            (pillTrack.background as? android.graphics.drawable.GradientDrawable)?.setColor(a)
        }

        // wire interactions AFTER renderSelection is declared (local funs are not hoisted)
        for (i in cells.indices) {
            cells[i].setOnClickListener {
                pending = accentPresets[i]
                hexInput.setText("#%06X".format(0xFFFFFF and accentPresets[i]))
                renderSelection()
            }
        }
        defaultRow.setOnClickListener {
            pending = 0
            hexInput.setText("")
            renderSelection()
        }
        hexInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                val t = s?.toString()?.trim() ?: return
                if (t.isEmpty()) return          // keep the swatch/default selection
                parseAccentHex(t)?.let { parsed ->
                    pending = parsed
                    renderSelection()
                }
            }
            override fun beforeTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
            override fun onTextChanged(p0: CharSequence?, p1: Int, p2: Int, p3: Int) {}
        })

        renderSelection()

        ZDialogBuilder(ctx)
            .setTitle(R.string.accent_color)
            .setView(wrap)
            .setPositiveButton(R.string.ok) { _, _ ->
                val typed = hexInput.text.toString().trim()
                if (typed.isNotEmpty()) {
                    val parsed = parseAccentHex(typed)
                    if (parsed == null) {
                        Toast.makeText(ctx, R.string.accent_hex_bad, Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    pending = parsed
                }
                Prefs.setCustomAccent(pending)
                accentValueView?.text = if (pending != 0) "#%06X".format(0xFFFFFF and pending)
                    else getString(R.string.accent_default)
                // the theme gallery selection rings pick up the new accent as well
                (activity as? SettingsActivity)?.reloadScreen("appearance.theme")
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** The switch a [SettingsUi.switchRow] holds — so a preset can move it too. */
    private fun findSwitch(v: View): com.google.android.material.materialswitch.MaterialSwitch? {
        if (v is com.google.android.material.materialswitch.MaterialSwitch) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findSwitch(v.getChildAt(i))?.let { return it }
        return null
    }
}

// =====================================================================
// Privacy
// =====================================================================

class PrivacyPrefsFragment : Fragment() {

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val act = activity as? SettingsActivity ?: return View(context)
        val ctx = requireContext()
        val root = act.buildScreen(R.string.set_privacy)
        val col = SettingsUi.screen(ctx)
        root.addView(SettingsUi.scrollOf(col), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_private, getString(R.string.set_always_incognito),
            getString(R.string.set_always_incognito_sum), Prefs.alwaysIncognito) { Prefs.setAlwaysIncognito(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_image, getString(R.string.set_incognito_wallpaper),
            getString(R.string.set_incognito_wallpaper_sum), Prefs.incognitoWallpaper) { Prefs.setIncognitoWallpaper(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_shield, getString(R.string.set_block_webrtc),
            getString(R.string.set_block_webrtc_sum), Prefs.blockWebRTC) { Prefs.setBlockWebRTC(it) })
        // This one sends a domain name off the device, so it belongs on the
        // privacy screen and its summary says plainly what it costs
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_globe, getString(R.string.set_favicon_net),
            getString(R.string.set_favicon_net_sum), Prefs.faviconNetwork) { Prefs.setFaviconNetwork(it) })
        // A player or an ad with a broken certificate no longer stops the page
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_shield, getString(R.string.set_ssl_quiet),
            getString(R.string.set_ssl_quiet_sum), Prefs.sslQuietSub) { Prefs.setSslQuietSub(it) })

        // The burn button is only as useful as it is predictable — both
        // what it wipes and whether it asks are the user's to set
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.burn_title)))
        // ClickRow puts its value to the RIGHT of the title, so a long list of
        // targets squeezed the name. clickRowSummary puts it underneath.
        val burnRow = SettingsUi.clickRowSummary(
            ctx, R.drawable.ic_fire, getString(R.string.burn_settings), BurnOptions.summary(ctx)
        ) {}
        // the summary is the SECOND line of the row's text column (title first),
        // so reach it through that column rather than scanning the row itself
        val burnValue = (0 until burnRow.childCount)
            .mapNotNull { burnRow.getChildAt(it) as? LinearLayout }
            .firstOrNull { it.orientation == LinearLayout.VERTICAL && it.childCount >= 2 }
            ?.getChildAt(1) as? android.widget.TextView
        burnRow.setOnClickListener {
            BurnOptions.chooseDialog(ctx) {
                burnValue?.text = BurnOptions.summary(ctx)
            }
        }
        col.addView(burnRow)
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_shield, getString(R.string.burn_ask),
            getString(R.string.burn_ask_sub), Prefs.burnConfirm) { Prefs.setBurnConfirm(it) })

        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.site_cookies)))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_cookie, getString(R.string.third_party_cookies), getString(R.string.h_third_party_cookies),
            Prefs.thirdPartyCookies) { Prefs.setThirdPartyCookies(it) })
        // Cookie banners answered automatically
        col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_cookie, getString(R.string.set_cookie_banners),
            resources.getStringArray(R.array.cookie_banner_modes), Prefs.cookieBanners) { Prefs.setCookieBanners(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_shield, getString(R.string.set_do_not_track),
            getString(R.string.set_do_not_track_sum), Prefs.doNotTrack) { Prefs.setDoNotTrack(it) })
        return root
    }
}

// =====================================================================
// Downloads
// =====================================================================

class DownloadsPrefsFragment : Fragment() {

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val act = activity as? SettingsActivity ?: return View(context)
        val ctx = requireContext()
        val root = act.buildScreen(R.string.set_downloads)
        val col = SettingsUi.screen(ctx)
        root.addView(SettingsUi.scrollOf(col), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val dir = java.io.File(
            ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir, "Zephyr")
        col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_download, getString(R.string.panel_downloads),
            dir.absolutePath) {
            // open the panel
            com.zephyr.browser.ui.ScreenTransition.open(requireActivity(),
                Intent(ctx, com.zephyr.browser.panels.PanelsActivity::class.java).putExtra("panel", "downloads"))
        })
        // The parts of the new Downloads screen, each one switchable
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_storage, getString(R.string.set_dl_summary),
            getString(R.string.set_dl_summary_sum), Prefs.dlSummary) { Prefs.setDlSummary(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_history, getString(R.string.set_dl_group),
            getString(R.string.set_dl_group_sum), Prefs.dlGroupDays) { Prefs.setDlGroupDays(it) })
        // Files opens on "Overview"
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_folder_open, getString(R.string.set_files_overview),
            getString(R.string.set_files_overview_sum), Prefs.filesOverview) { Prefs.setFilesOverview(it) })
        // Long-press selects several files at once
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_check, getString(R.string.set_files_select),
            getString(R.string.set_files_select_sum), Prefs.filesMultiSelect) { Prefs.setFilesMultiSelect(it) })
        return root
    }
}

// =====================================================================
// About
// =====================================================================

class AboutPrefsFragment : Fragment() {

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val act = activity as? SettingsActivity ?: return View(context)
        val ctx = requireContext()
        val root = act.buildScreen(R.string.set_about)
        val col = SettingsUi.screen(ctx)
        root.addView(SettingsUi.scrollOf(col), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        // ── identity ─────────────────────────────────────────────────────────
        val idCard = SettingsUi.groupCard(ctx)
        try {
            val pm = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            idCard.addView(SettingsUi.clickRow(ctx, R.drawable.ic_info, getString(R.string.about_version),
                "${pm.versionName} (${if (android.os.Build.VERSION.SDK_INT >= 28) pm.longVersionCode else pm.versionCode.toLong()})") {})
        } catch (_: Exception) {}
        // The engine row named WebView but never said which one. The version
        // matters — most "this site is broken" reports are a WebView that is
        // years out of date, and it is the first thing to ask about.
        idCard.addView(SettingsUi.clickRow(ctx, R.drawable.ic_globe,
            getString(R.string.about_engine), webViewVersion(ctx)) {})
        col.addView(idCard)
        col.addView(SettingsUi.note(ctx, R.string.about_desc))

        // ── the documents a paid listing must carry ────────────────
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.about_legal)))
        val legal = SettingsUi.groupCard(ctx)
        legal.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_shield,
            getString(R.string.about_privacy), getString(R.string.about_privacy_sum)) {
            (activity as? SettingsActivity)?.openScreen("legal_privacy")
        })
        legal.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_info,
            getString(R.string.about_terms), getString(R.string.about_terms_sum)) {
            (activity as? SettingsActivity)?.openScreen("legal_terms")
        })
        legal.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_list,
            getString(R.string.about_licenses), getString(R.string.about_licenses_sum)) {
            (activity as? SettingsActivity)?.openScreen("legal_licenses")
        })
        col.addView(legal)

        // ── support ──────────────────────────────────────────────────────────
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.about_support)))
        val help = SettingsUi.groupCard(ctx)
        // One-tap crash-report channel — if ANYTHING ever misbehaves on the
        // user's device, this row shares the exact stack trace the app logged to
        // filesDir/last_crash.txt (no logcat/ADB needed).
        help.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_bug,
            getString(R.string.crash_report_row), getString(R.string.crash_report_sum)) {
            shareLastCrashReport(ctx)
        })
        col.addView(help)
        return root
    }

    private fun dpx(ctx: android.content.Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    /**
     * Which WebView is rendering pages, and which version of it.
     *
     * On most phones this is a separately-updated system component, so it is
     * the app's single largest unknown and the usual explanation when one site
     * misbehaves while every other one works.
     */
    private fun webViewVersion(ctx: android.content.Context): String = try {
        val pkg = if (android.os.Build.VERSION.SDK_INT >= 26) {
            android.webkit.WebView.getCurrentWebViewPackage()
        } else null
        if (pkg != null) "${pkg.versionName}" else getString(R.string.about_engine_unknown)
    } catch (_: Throwable) {
        getString(R.string.about_engine_unknown)
    }

    /** The running version, asked of the package manager rather than hard-coded. */
    private fun appVersion(ctx: android.content.Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"
    } catch (_: Exception) { "?" }

    /** Sends last_crash.txt through any messenger/mail app. */
    private fun shareLastCrashReport(ctx: android.content.Context) {
        try {
            val f = File(ctx.filesDir, "last_crash.txt")
            if (!f.exists() || f.length() == 0L) {
                Toast.makeText(ctx, R.string.crash_report_none, Toast.LENGTH_SHORT).show()
                return
            }
            val text = try { f.readText().take(60_000) } catch (_: Exception) { "" }
            startActivity(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                // Was the literal "Zephyr 1.7.17" — every report sent since then
                // was labelled with a version dozens of releases old, which is
                // exactly the field that makes a report triageable
                putExtra(Intent.EXTRA_SUBJECT, "Zephyr " + appVersion(ctx) + " crash report")
                putExtra(Intent.EXTRA_TEXT, text)
            })
        } catch (_: Exception) {
            Toast.makeText(ctx, R.string.crash_report_none, Toast.LENGTH_SHORT).show()
        }
    }
}

// =====================================================================
// Clear data — premium redesign; HARDENED after user reports:
//  - the WHOLE view construction is wrapped in try/catch with a minimal
//    fallback screen — this fragment can no longer crash the app, whatever
//    the device/theme combination throws at it;
//  - MaterialCheckBox → plain androidx-free android.widget.CheckBox (the
//    material variant was the only one in the app and the sole component
//    needing the full M3 inflation path on this screen);
//  - cache clearing no longer constructs a throwaway WebView (its creation
//    on some devices hard-crashes with an UnsatisfiedLinkError — an Error,
//    which the per-tag catch(Exception) could not even catch): the app cache
//    dirs (which ARE the WebView HTTP/disk cache location) are wiped
//    manually, best-effort, on the IO dispatcher.
// The premium layout itself is unchanged: grouped card with round icon
// tiles + live per-category subtitles + checkboxes, select-all/none chips,
// full-width danger button with an inline progress state.
// =====================================================================

class ClearDataPrefsFragment : Fragment() {

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** One clearable category: stable tag + icon + label + default check state. */
    private class Cat(val tag: String, val icon: Int, val labelRes: Int, val defaultOn: Boolean)

    // Passwords + bookmarks default OFF (dangerous, user hostile if wiped by accident).
    private val cats = listOf(
        Cat("history", R.drawable.ic_history, R.string.clear_history, true),
        Cat("cookies", R.drawable.ic_cookie, R.string.clear_cookies, true),
        Cat("cache", R.drawable.ic_folder, R.string.clear_cache, true),
        Cat("forms", R.drawable.ic_edit, R.string.clear_forms, true),
        Cat("passwords", R.drawable.ic_key, R.string.clear_pwds, false),
        Cat("bookmarks", R.drawable.ic_bookmark, R.string.clear_bookmarks, false),
        Cat("quick", R.drawable.ic_grid, R.string.clear_quick_sites, true),
        Cat("scripts", R.drawable.ic_script, R.string.clear_scripts, true),
        Cat("downloads", R.drawable.ic_download, R.string.clear_dl_records, true)
    )

    /**  time ranges for the wipe. 0 ms = all time. History + download JOURNAL rows
     *  honor the range; cookies/cache/etc. are always wiped fully (there is no
     *  timestamped store for them) — the note under the chips says so. */
    private class Range(val labelRes: Int, val millis: Long)
    private val ranges = listOf(
        Range(R.string.clear_range_all, 0L),
        Range(R.string.clear_range_1h, 3600_000L),
        Range(R.string.clear_range_6h, 6 * 3600_000L),
        Range(R.string.clear_range_12h, 12 * 3600_000L),
        Range(R.string.clear_range_24h, 24 * 3600_000L)
    )
    private var selectedRange = 0

    private val checks = HashMap<String, CheckBox>()
    private val subs = HashMap<String, TextView>()
    private val rangeChips = mutableListOf<TextView>()
    private var clearBtn: LinearLayout? = null
    private var clearIcon: android.widget.ImageView? = null
    private var clearProgress: android.widget.ProgressBar? = null
    private var clearing = false

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        // The toolbar (with BACK) is built LOCALLY for every variant — it no longer
        // depends on the activity cast that could silently drop it — and the
        // content area still has the crash cascade (premium → compact fallback →
        // dead-simple view).
        val ctx = safeContext() ?: return View(context)
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(buildToolbar(ctx))
        val content: View = try {
            buildContentView(ctx)
        } catch (_: Throwable) {
            try { buildFallbackView(ctx) } catch (_: Throwable) { View(ctx) }
        }
        root.addView(content, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    /** Local toolbar with a ALWAYS-present back arrow. */
    private fun buildToolbar(ctx: android.content.Context): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 4), dp(ctx, 6), dp(ctx, 6), dp(ctx, 6))
            addView(android.widget.ImageButton(ctx).apply {
                setImageResource(R.drawable.ic_back)
                background = SettingsUi.ripple(ctx)
                setPadding(dp(ctx, 10), dp(ctx, 10), dp(ctx, 10), dp(ctx, 10))
                layoutParams = LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 44))
                contentDescription = getString(R.string.pl_back)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
                setOnClickListener {
                    try { activity?.onBackPressed() } catch (_: Throwable) { activity?.finish() }
                }
            })
            addView(TextView(ctx).apply {
                setText(R.string.set_clear)
                textSize = 18f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(ctx, 6)
                }
            })
        }
    }

    private fun buildFallbackView(ctx: android.content.Context): View {
        // Compact but correctly padded fallback
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 16))
        }
        val scroll = android.widget.ScrollView(ctx)
        scroll.addView(col)
        addRangeChips(ctx, col, compact = true)
        col.addView(TextView(ctx).apply {
            setText(R.string.clear_pick_hint)
            textSize = 12.5f
            setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
            setPadding(0, dp(ctx, 6), 0, dp(ctx, 10))
        })
        for (cat in cats) {
            val cb = CheckBox(ctx).apply { isChecked = cat.defaultOn }
            checks[cat.tag] = cb
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(ctx, 4), dp(ctx, 10), dp(ctx, 4), dp(ctx, 10))
                minimumHeight = dp(ctx, 52)
                setOnClickListener { cb.isChecked = !cb.isChecked }
            }
            row.addView(cb)
            row.addView(TextView(ctx).apply {
                setText(cat.labelRes)
                textSize = 15.5f
                setPadding(dp(ctx, 10), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            col.addView(row)
        }
        buildClearButton(ctx, col)
        return scroll
    }

    /** Context that survives a detached fragment. */
    private fun safeContext(): android.content.Context? =
        context?.applicationContext ?: activity?.applicationContext

    private fun buildContentView(ctx: android.content.Context): View {
        val col = SettingsUi.screen(ctx)
        val scroll = SettingsUi.scrollOf(col)

        // Time-range card (All time / 1 h / 6 h / 12 h / 24 h) ----
        col.addView(sectionLabel(ctx, getString(R.string.clear_time_title)))
        addRangeChips(ctx, col, compact = false)
        col.addView(TextView(ctx).apply {
            setText(R.string.clear_time_note)
            textSize = 12f
            setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(ctx, 18), dp(ctx, 4), dp(ctx, 18), dp(ctx, 8))
            }
        })

        // ---- quick chips: select all / deselect all ----
        val chips = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(ctx, 16), dp(ctx, 6), dp(ctx, 16), dp(ctx, 2))
            }
        }
        chips.addView(chip(ctx, getString(R.string.clear_select_all)) { setAll(true) })
        chips.addView(chip(ctx, getString(R.string.clear_select_none)) { setAll(false) }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(ctx, 8)
        })
        col.addView(chips)

        // ---- the category card: [checkbox][icon tile][title + subtitle] ----
        col.addView(sectionLabel(ctx, getString(R.string.clear_pick_hint)))
        val card = SettingsUi.groupCard(ctx)
        for ((idx, cat) in cats.withIndex()) {
            if (idx > 0) card.addView(SettingsUi.rowDivider(ctx))
            card.addView(catRow(ctx, cat))
        }
        col.addView(card)

        buildClearButton(ctx, col)
        try { refreshSubtitles() } catch (_: Throwable) {}
        return scroll
    }

    /** Bold section label. */
    private fun sectionLabel(ctx: android.content.Context, text: String): TextView =
        TextView(ctx).apply {
            this.text = text
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(ctx, 20), dp(ctx, 14), dp(ctx, 20), dp(ctx, 6))
            }
        }

    /** Selectable time-range chips. [compact] drops outer margins (fallback view). */
    private fun addRangeChips(ctx: android.content.Context, col: LinearLayout, compact: Boolean) {
        rangeChips.clear()
        // horizontal chip strip inside a HorizontalScrollView (no theme dependency, API-proof)
        val scroller = android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (!compact) setMargins(dp(ctx, 14), 0, dp(ctx, 14), 0)
            }
        }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        scroller.addView(row)
        ranges.forEachIndexed { idx, r ->
            val chip = rangeChip(ctx, getString(r.labelRes), idx == selectedRange) {
                selectedRange = idx
                styleRangeChips()
                try { refreshSubtitles() } catch (_: Throwable) {}
                updateClearButton()
            }
            rangeChips.add(chip)
            row.addView(chip)
            if (idx < ranges.size - 1) (chip.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(ctx, 8)
        }
        col.addView(scroller)
    }

    private fun rangeChip(ctx: android.content.Context, label: String, selected: Boolean, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            textSize = 13f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            isClickable = true
            isFocusable = true
            foreground = SettingsUi.ripple(ctx)
            setPadding(dp(ctx, 16), dp(ctx, 9), dp(ctx, 16), dp(ctx, 9))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 20).toFloat()
                setColor(if (selected) SettingsUi.accent(ctx)
                else (SettingsUi.accent(ctx) and 0x00FFFFFF) or 0x1A000000)
            }
            setTextColor(if (selected) 0xFFFFFFFF.toInt() else SettingsUi.accent(ctx))
            setOnClickListener { onClick() }
        }

    private fun styleRangeChips() {
        for ((idx, c) in rangeChips.withIndex()) {
            val sel = idx == selectedRange
            (c.background as? android.graphics.drawable.GradientDrawable)?.apply {
                setColor(if (sel) SettingsUi.accent(c.context)
                else (SettingsUi.accent(c.context) and 0x00FFFFFF) or 0x1A000000)
            }
            c.setTextColor(if (sel) 0xFFFFFFFF.toInt() else SettingsUi.accent(c.context))
        }
    }

    // ---------------- widgets ----------------

    /** Tinted rounded pill used for the two quick actions. */
    private fun chip(ctx: android.content.Context, label: String, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            textSize = 12.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SettingsUi.accent(ctx))
            setPadding(dp(ctx, 14), dp(ctx, 7), dp(ctx, 14), dp(ctx, 7))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 18).toFloat()
                setColor((SettingsUi.accent(ctx) and 0x00FFFFFF) or 0x1F000000)
            }
            isClickable = true
            isFocusable = true
            foreground = SettingsUi.ripple(ctx)
            setOnClickListener { onClick() }
        }

    /**  checkbox FIRST with real padding, then the icon tile, then the flexible
     *  title+subtitle column. 56dp minimum height, 16dp side padding — reads
     *  like a Material list row instead of the cramped old one. */
    private fun catRow(ctx: android.content.Context, cat: Cat): LinearLayout {
        val cb = CheckBox(ctx).apply {
            isChecked = cat.defaultOn
            setPadding(dp(ctx, 2), 0, 0, 0)
            setOnCheckedChangeListener { _, _ -> updateClearButton() }
        }
        checks[cat.tag] = cb
        val sub = TextView(ctx).apply {
            textSize = 12.5f
            maxLines = 2
            setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
            setPadding(0, dp(ctx, 2), 0, 0)
        }
        subs[cat.tag] = sub
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
            minimumHeight = dp(ctx, 56)
            isClickable = true
            isFocusable = true
            foreground = SettingsUi.ripple(ctx)
            setOnClickListener { cb.isChecked = !cb.isChecked }
        }
        row.addView(cb)
        row.addView(LinearLayout(ctx).apply {
            gravity = android.view.Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(SettingsUi.themedColor(ctx, R.attr.colorPrimaryContainer, 0x1F1A73E8.toInt()))
            }
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 36), dp(ctx, 36)).apply {
                marginStart = dp(ctx, 14)
                marginEnd = dp(ctx, 14)
            }
            addView(android.widget.ImageView(ctx).apply {
                setImageResource(cat.icon)
                layoutParams = LinearLayout.LayoutParams(dp(ctx, 18), dp(ctx, 18))
                imageTintList = android.content.res.ColorStateList.valueOf(SettingsUi.accent(ctx))
            })
        })
        row.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(ctx).apply {
                setText(cat.labelRes)
                textSize = 15.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
            })
            addView(sub)
        })
        return row
    }

    /** Full-width danger button; swaps its icon for a progress bar while clearing. */
    private fun buildClearButton(ctx: android.content.Context, col: LinearLayout) {
        val icon = android.widget.ImageView(ctx).apply {
            setImageResource(R.drawable.ic_delete)
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20))
            imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
        }
        val label = TextView(ctx).apply {
            setText(R.string.set_clear)
            textSize = 15f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFFFFFFFF.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(ctx, 8)
            }
        }
        val progress = android.widget.ProgressBar(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 20), dp(ctx, 20))
            visibility = View.GONE
            indeterminateTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
        }
        val btn = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(dp(ctx, 14), dp(ctx, 14), dp(ctx, 14), dp(ctx, 14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 12))
            }
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(ctx, 14).toFloat()
                setColor(SettingsUi.themedColor(ctx, R.attr.colorError, 0xFFD93025.toInt()))
            }
            clipToOutline = true
            foreground = SettingsUi.ripple(ctx)
            addView(icon)
            addView(label)
            addView(progress)
            setOnClickListener { confirmClear(ctx) }
        }
        clearIcon = icon
        clearProgress = progress
        clearBtn = btn
        col.addView(btn)
        updateClearButton()
    }

    // ---------------- behaviour ----------------

    private fun setAll(on: Boolean) {
        for (cb in checks.values) cb.isChecked = on
        updateClearButton()
    }

    /** Danger button: normal (alpha 1, clickable) / empty (alpha 0.5, dead) / clearing (spinner). */
    private fun updateClearButton() {
        val btn = clearBtn ?: return
        val any = checks.values.any { it.isChecked }
        if (clearing) {
            btn.alpha = 1f
            btn.isClickable = false
            btn.isEnabled = false
            clearIcon?.visibility = View.INVISIBLE
            clearProgress?.visibility = View.VISIBLE
        } else {
            clearIcon?.visibility = View.VISIBLE
            clearProgress?.visibility = View.GONE
            btn.alpha = if (any) 1f else 0.5f
            btn.isClickable = any
            btn.isEnabled = any
        }
    }

    private fun confirmClear(ctx: android.content.Context) {
        val selected = checks.filter { it.value.isChecked }.keys
        if (selected.isEmpty() || clearing) return
        val names = cats.filter { it.tag in selected }.joinToString(", ") { getString(it.labelRes) }
        val rangeName = getString(ranges[selectedRange].labelRes)
        try {
            ZDialogBuilder(ctx)
                .setTitle(R.string.set_clear)
                .setMessage(getString(R.string.clear_confirm) + "\n\n" + names +
                    "\n\n" + getString(R.string.clear_range_label_fmt, rangeName))
                .setPositiveButton(R.string.delete) { _, _ -> runClear(ctx, selected) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        } catch (_: Throwable) {
            runClear(ctx, selected)
        }
    }

    private fun runClear(ctx: android.content.Context, selected: Set<String>) {
        if (clearing) return
        clearing = true
        updateClearButton()
        io.launch {
            val appCtx = ctx.applicationContext
            val since = System.currentTimeMillis() - ranges[selectedRange].millis
            for (tag in selected) {
                try {
                    when (tag) {
                        // History + downloads respect the selected TIME RANGE
                        "history" -> if (ranges[selectedRange].millis > 0) {
                            AppDb.get(appCtx).historyDao().deleteSince(since)
                        } else AppDb.get(appCtx).historyDao().clear()
                            .also { com.zephyr.browser.RecentlyClosed.clear(appCtx) }   // Closed tabs are history
                        "cookies" -> {
                            android.webkit.CookieManager.getInstance().removeAllCookies(null)
                            android.webkit.CookieManager.getInstance().flush()
                            android.webkit.WebStorage.getInstance().deleteAllData()
                        }
                        // NO throwaway WebView is constructed anymore — creating one could
                        // hard-crash with UnsatisfiedLinkError (an Error, not an
                        // Exception, invisible to the old catch). The app cache dirs ARE
                        // where the WebView keeps its HTTP/disk cache, so wiping them
                        // manually (best-effort — live files may be locked) is equivalent.
                        "cache" -> {
                            wipeDir(java.io.File(appCtx.cacheDir, ""))
                            wipeDir(appCtx.externalCacheDir)
                        }
                        "forms" -> { /* mapped onto the cookies/WebStorage wipe above, as before */ }
                        "passwords" -> AppDb.get(appCtx).passwordDao().clear()
                        "bookmarks" -> AppDb.get(appCtx).bookmarkDao().clear()
                        "quick" -> AppDb.get(appCtx).quickSiteDao().clear()
                        // ScriptDao has no bulk clear — delete row by row
                        // (download FILES are never touched, only the journal).
                        "scripts" -> for (s in AppDb.get(appCtx).scriptDao().all().first()) {
                            AppDb.get(appCtx).scriptDao().delete(s)
                            com.zephyr.browser.userscripts.GmStore.clear(appCtx, s.id)
                        }
                        "downloads" -> if (ranges[selectedRange].millis > 0) {
                            AppDb.get(appCtx).downloadDao().deleteSince(since)
                        } else for (d in AppDb.get(appCtx).downloadDao().all().first()) AppDb.get(appCtx).downloadDao().delete(d)
                    }
                } catch (_: Throwable) {}
            }
            withContext(Dispatchers.Main) {
                clearing = false
                updateClearButton()
                try {
                    Toast.makeText(appCtx, R.string.clear_done, Toast.LENGTH_SHORT).show()
                    refreshSubtitles()
                } catch (_: Throwable) {}
            }
        }
    }

    /** Best-effort recursive wipe (locked files are simply skipped). */
    private fun wipeDir(dir: java.io.File?) {
        if (dir == null || !dir.exists()) return
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.isDirectory) wipeDir(f)
            try { f.delete() } catch (_: Throwable) {}
        }
    }

    /** Async per-category subtitles: entry counts (RANGE-AWARE for history and
     *  Downloads —), saved-password count, cache size… */
    private fun refreshSubtitles() {
        val ctx = safeContext() ?: return
        io.launch {
            try {
                val db = AppDb.get(ctx)
                val since = System.currentTimeMillis() - ranges[selectedRange].millis
                val ranged = ranges[selectedRange].millis > 0
                val histN = try {
                    if (ranged) db.historyDao().countSince(since) else db.historyDao().count()
                } catch (_: Exception) { 0 }
                val pwdN = try { db.passwordDao().allOnce().size } catch (_: Exception) { 0 }
                val bmN = try { db.bookmarkDao().allOnce().size } catch (_: Exception) { 0 }
                val quickN = try { db.quickSiteDao().allOnce().size } catch (_: Exception) { 0 }
                val scriptsN = try { db.scriptDao().enabled().size } catch (_: Exception) { 0 }
                val dlN = try {
                    if (ranged) db.downloadDao().countSince(since) else db.downloadDao().all().first().size
                } catch (_: Exception) { 0 }
                val cacheBytes = try { dirSize(ctx.cacheDir) + dirSize(ctx.externalCacheDir) } catch (_: Exception) { 0L }
                withContext(Dispatchers.Main) {
                    subs["history"]?.text = ctx.getString(R.string.clear_entries_fmt, histN)
                    subs["cookies"]?.setText(R.string.clear_cookies_sub)
                    subs["cache"]?.text = ctx.getString(
                        R.string.clear_cache_mb, android.text.format.Formatter.formatFileSize(ctx, cacheBytes))
                    subs["forms"]?.setText(R.string.clear_forms_sub)
                    subs["passwords"]?.text = ctx.getString(R.string.clear_pwds_fmt, pwdN)
                    subs["bookmarks"]?.text = bmN.toString()
                    subs["quick"]?.text = ctx.getString(R.string.clear_quick_fmt, quickN)
                    subs["scripts"]?.text = ctx.getString(R.string.clear_scripts_fmt, scriptsN)
                    subs["downloads"]?.text = ctx.getString(R.string.clear_entries_fmt, dlN) +
                        " · " + ctx.getString(R.string.clear_dl_sub)
                }
            } catch (_: Throwable) {}
        }
    }

    private fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var total = 0L
        val files = dir.listFiles() ?: return 0L
        for (f in files) total += if (f.isDirectory) dirSize(f) else f.length()
        return total
    }

    private fun dp(ctx: android.content.Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
}

// =====================================================================
// Main menu customization — order & visibility of the horizontal
// quick-action tiles and of the vertical menu rows.
// =====================================================================

class MenuPrefsFragment : Fragment() {

    companion object {
        /**
         * Id → (icon, label) for the VERTICAL rows of the main menu. +13 rows — VPN,
         * adblock, privacy, site settings, panels, AI, voice, image search, page source,
         * screenshot, PDF.
         * +"dns" (built-in DNS settings screen) after "vpn". +"addquick" ("add
         * to quick access" home-screen tile) after "addbookmark".
         */
        val ROW_SPECS: Map<String, Pair<Int, Int>> = mapOf(
            "passwords" to (R.drawable.ic_key to R.string.menu_passwords),
            "scripts" to (R.drawable.ic_script to R.string.menu_scripts),
            "tasks" to (R.drawable.ic_calendar to R.string.menu_tasks),
            "workspace" to (R.drawable.ic_folder_open to R.string.panel_workspace),
            "workflows" to (R.drawable.ic_script to R.string.panel_workflows),
            "templates" to (R.drawable.ic_file to R.string.panel_templates),
            "camai" to (R.drawable.ic_camera to R.string.cam_title),
            "autofill" to (R.drawable.ic_user to R.string.menu_autofill),
            "payments" to (R.drawable.ic_desktop to R.string.menu_payments),
            "desktop" to (R.drawable.ic_desktop to R.string.menu_desktop),
            "find" to (R.drawable.ic_search to R.string.menu_find),
            "addbookmark" to (R.drawable.ic_star_add to R.string.menu_add_bookmark),
            "addquick" to (R.drawable.ic_grid to R.string.menu_add_quick),
            "translate" to (R.drawable.ic_translate to R.string.menu_translate),
            "reader" to (R.drawable.ic_reader to R.string.menu_reader),
            "addhomescreen" to (R.drawable.ic_add_homescreen to R.string.menu_add_home),
            "share" to (R.drawable.ic_share to R.string.menu_share),
            "copylink" to (R.drawable.ic_copy to R.string.menu_copy_link),
            "external" to (R.drawable.ic_external to R.string.menu_open_external),
            "clearsite" to (R.drawable.ic_delete to R.string.menu_clear_site),
            "closeall" to (R.drawable.ic_close to R.string.ts_close_all),
            "appearance" to (R.drawable.ic_palette to R.string.menu_page_appearance),
            "settings" to (R.drawable.ic_settings to R.string.menu_settings),
            "vpn" to (R.drawable.ic_vpn to R.string.menu_vpn),
            "dns" to (R.drawable.ic_globe to R.string.menu_dns),
            "adblock" to (R.drawable.ic_block to R.string.menu_adblock),
            "privacy" to (R.drawable.ic_shield to R.string.menu_privacy),
            "site" to (R.drawable.ic_website to R.string.menu_site_settings),
            "history" to (R.drawable.ic_history to R.string.menu_history),
            "recent" to (R.drawable.im_recent to R.string.menu_recent_closed),
            "downloads" to (R.drawable.ic_download to R.string.menu_downloads),
            "bookmarks" to (R.drawable.ic_bookmark to R.string.menu_bookmarks),
            "ai" to (R.drawable.ic_ai to R.string.ai_chat),
            "voice" to (R.drawable.ic_mic to R.string.voice_search),
            "imagesearch" to (R.drawable.ic_camera to R.string.image_search),
            "source" to (R.drawable.ic_script to R.string.page_source),
            "screenshot" to (R.drawable.ic_camera to R.string.menu_screenshot),
            "pdf" to (R.drawable.ic_download to R.string.menu_save_pdf),
            // Files app / QR scanner / site styles — pinnable menu actions
            "files" to (R.drawable.ic_folder_open to R.string.files_title),
            "qr" to (R.drawable.ic_qr to R.string.qr_title),
            "styles" to (R.drawable.ic_palette to R.string.menu_styles),
            // Video sniffer sheet
            "video" to (R.drawable.ic_video to R.string.sniff_menu),
            // Floating player (mini window with the live tab over the browser)
            "floating" to (R.drawable.ic_float_player to R.string.fl_menu),
            // Both existed as menu rows but were missing from the customization
            // lists, so neither could be placed anywhere. Offline rows were missing
            // too.
            "burn" to (R.drawable.ic_fire to R.string.burn_title),
            "saveoffline" to (R.drawable.ic_download to R.string.menu_save_offline),
            "offline" to (R.drawable.ic_reader to R.string.set_offline)
        )

        /**
         * Id → (icon, label) for the HORIZONTAL quick tiles of the main menu. The
         * tile row accepts ANY menu action — the full ROW_SPECS set (translate,
         * VPN, DNS, screenshot…) plus the two tab actions that only ever existed as
         * tiles. Same ids/labels/icons as MenuSheets.actionSpecs.
         */
        val TILE_SPECS: Map<String, Pair<Int, Int>> = ROW_SPECS + mapOf(
            "newtab" to (R.drawable.ic_add to R.string.menu_new_tab),
            "private" to (R.drawable.ic_private to R.string.menu_new_private)
        )

        const val DEFAULT_TILES = "newtab,private,history,downloads,bookmarks"
        const val DEFAULT_ROWS =
            "passwords,scripts,autofill,payments,desktop,find,addbookmark,addquick,translate,reader," +
                "addhomescreen,share,copylink,external,clearsite,closeall,appearance,settings," +
                "vpn,dns,screenshot,pdf"
    }

    private lateinit var tilesList: LinearLayout
    private lateinit var rowsList: LinearLayout
    private lateinit var previewCard: LinearLayout

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val act = activity as? SettingsActivity ?: return View(context)
        val ctx = requireContext()
        val root = act.buildScreen(R.string.set_menu)
        val col = SettingsUi.screen(ctx)
        root.addView(SettingsUi.scrollOf(col), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // explainer card
        col.addView(SettingsUi.gradientCard(ctx,
            getString(R.string.menu_customize_title),
            getString(R.string.menu_customize_sum_v17),
            intArrayOf(0xFF7C5CE0.toInt(), 0xFF4A3488.toInt())) { })

        // Menu style: compact list (Kiwi-like) or full screen ---- the
        // full-screen style was removed — the compact list is the only menu; a
        // saved "full" value is reset.
        if (Prefs.menuStyle != 0) Prefs.setMenuStyle(0)
        col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_menu, getString(R.string.set_menu_kind),
            arrayOf(getString(R.string.menu_kind_standard), getString(R.string.menu_kind_smart)),
            if (Prefs.menuSmart) 1 else 0) { Prefs.setMenuSmart(it == 1) })

        // ---- my own menu items (link / script) ----
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.menu_custom_section)))
        val customList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(customList)
        fun renderCustom() {
            customList.removeAllViews()
            val items = com.zephyr.browser.MenuCustom.load().toMutableList()
            items.forEachIndexed { i, it ->
                customList.addView(SettingsUi.clickRowSummary(ctx,
                    com.zephyr.browser.MenuCustom.iconRes(ctx, it.icon), it.title,
                    getString(if (it.isScript) R.string.menu_custom_script else R.string.menu_custom_link) + " · " + it.value.take(40)
                ) {
                    ZDialogBuilder(ctx)
                        .setTitle(it.title)
                        .setPositiveButton(R.string.menu_custom_delete) { _, _ ->
                            items.removeAt(i); com.zephyr.browser.MenuCustom.save(items); renderCustom()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                })
            }
            customList.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_add, getString(R.string.menu_custom_add), "") {
                val box = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(8), dp(20), dp(0))
                }
                val title = android.widget.EditText(ctx).apply { hint = getString(R.string.menu_custom_title_hint); setSingleLine(true) }
                val value = android.widget.EditText(ctx).apply { hint = getString(R.string.menu_custom_value_hint); minLines = 1; maxLines = 4 }
                val kind = android.widget.RadioGroup(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                val rLink = android.widget.RadioButton(ctx).apply { id = View.generateViewId(); text = getString(R.string.menu_custom_link); isChecked = true }
                val rJs = android.widget.RadioButton(ctx).apply { id = View.generateViewId(); text = getString(R.string.menu_custom_script) }
                kind.addView(rLink); kind.addView(rJs)
                box.addView(kind); box.addView(title); box.addView(value)
                ZDialogBuilder(ctx)
                    .setTitle(R.string.menu_custom_add)
                    .setView(box)
                    .setPositiveButton(R.string.save) { _, _ ->
                        val t = title.text.toString().trim(); val v = value.text.toString().trim()
                        if (t.isNotEmpty() && v.isNotEmpty()) {
                            val js = kind.checkedRadioButtonId == rJs.id
                            items.add(com.zephyr.browser.MenuCustom.Item(t, if (js) "js" else "url", v,
                                if (js) "ic_script" else "ic_website"))
                            com.zephyr.browser.MenuCustom.save(items)
                            renderCustom()
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            })
        }
        renderCustom()

        // ---- LIVE PREVIEW of the resulting menu ----
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.menu_preview)))
        previewCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = roundedBg(ctx, dp(16), themedColor(ctx, R.attr.zBackground), themedColor(ctx, R.attr.colorOutline))
        }
        col.addView(previewCard)

        // ---- horizontal tiles ----
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.menu_tiles_section)))
        tilesList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tilesList)

        // ---- vertical rows ----
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.menu_rows_section)))
        rowsList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(rowsList)

        // ---- reset ----
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.menu_actions_section)))
        col.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_reload, getString(R.string.menu_reset), getString(R.string.h_menu_reset)) {
            Prefs.setMenuTilesOrder(DEFAULT_TILES)
            Prefs.setMenuRowsOrder(DEFAULT_ROWS)
            rebuildAll()
            Toast.makeText(ctx, R.string.menu_reset_done, Toast.LENGTH_SHORT).show()
        })

        rebuildAll()
        return root
    }

    // ---------------- state helpers ----------------

    /** saved order first, then any spec ids missing from the saved string appended after. */
    private fun workingOrder(saved: String, specs: Map<String, Pair<Int, Int>>): MutableList<String> {
        val order = saved.split(',').map { it.trim() }.filter { it in specs }.toMutableList()
        for (id in specs.keys) if (id !in order) order.add(id)
        return order
    }

    private fun visibleIds(saved: String, specs: Map<String, Pair<Int, Int>>): Set<String> =
        saved.split(',').map { it.trim() }.filter { it in specs }.toSet()

    // ---------------- rendering ----------------

    private fun rebuildAll() {
        rebuildTiles()
        rebuildRows()
        rebuildPreview()
    }

    private fun rebuildTiles() {
        val ctx = requireContext()
        tilesList.removeAllViews()
        val order = workingOrder(Prefs.menuTilesOrder, TILE_SPECS)
        val visible = visibleIds(Prefs.menuTilesOrder, TILE_SPECS).toMutableSet()
        buildEditorList(ctx, tilesList, TILE_SPECS, order, visible) { o, v ->
            Prefs.setMenuTilesOrder(o.filter { v.contains(it) }.joinToString(","))
        }
    }

    private fun rebuildRows() {
        val ctx = requireContext()
        rowsList.removeAllViews()
        val order = workingOrder(Prefs.menuRowsOrder, ROW_SPECS)
        val visible = visibleIds(Prefs.menuRowsOrder, ROW_SPECS).toMutableSet()
        buildEditorList(ctx, rowsList, ROW_SPECS, order, visible) { o, v ->
            Prefs.setMenuRowsOrder(o.filter { v.contains(it) }.joinToString(","))
        }
    }

    /**
     * The old orderPicker was a MaterialAlertDialog + fragment-recreate (openScreen)
     * — on the user's device interactions there kicked them out of the app. This is
     * a plain in-place editor: every ↑/↓/checkbox touch re-renders ONLY these rows
     * and persists IMMEDIATELY — no dialogs, no fragment transactions, nothing to
     * crash or to "kick" anywhere.
     */
    private fun buildEditorList(
        ctx: android.content.Context,
        container: LinearLayout,
        specs: Map<String, Pair<Int, Int>>,
        order: MutableList<String>,
        visible: MutableSet<String>,
        persist: (List<String>, Set<String>) -> Unit
    ) {
        container.removeAllViews()
        for ((idx, id) in order.withIndex()) {
            val (iconRes, labelRes) = specs[id] ?: continue
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(6), dp(8), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                background = roundedBg(ctx, dp(12),
                    themedColor(ctx, R.attr.colorSurface),
                    if (visible.contains(id)) themedColor(ctx, R.attr.colorOutline) else 0x33999999)
            }
            (row.layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(6)

            val cb = CheckBox(ctx).apply {
                isChecked = visible.contains(id)
                setPadding(0, 0, 0, 0)
                contentDescription = getString(labelRes)
            }
            cb.setOnCheckedChangeListener { _, checked ->
                if (checked) visible.add(id) else visible.remove(id)
                persist(order, visible)
                row.background = roundedBg(ctx, dp(12),
                    themedColor(ctx, R.attr.colorSurface),
                    if (checked) themedColor(ctx, R.attr.colorOutline) else 0x33999999)
                rebuildPreview()
            }
            row.addView(cb)

            row.addView(android.widget.ImageView(ctx).apply {
                setImageResource(iconRes)
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
                imageTintList = android.content.res.ColorStateList.valueOf(
                    if (visible.contains(id)) themedColor(ctx, R.attr.colorPrimary)
                    else themedColor(ctx, R.attr.colorOutline))
            }.also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(10) })

            row.addView(TextView(ctx).apply {
                text = getString(labelRes)
                textSize = 14f
                alpha = if (visible.contains(id)) 1f else 0.55f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setTextColor(themedColor(ctx, R.attr.colorOnSurface))
            })

            fun arrow(arrowIcon: Int, descRes: Int, enabled: Boolean, move: () -> Unit) =
                android.widget.ImageButton(ctx).apply {
                    setImageResource(arrowIcon)
                    background = PanelUi.ripple(ctx)
                    setPadding(dp(7), dp(7), dp(7), dp(7))
                    layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        themedColor(ctx, if (enabled) R.attr.colorOnSurfaceVariant else R.attr.colorOutline))
                    contentDescription = getString(descRes)
                    isEnabled = enabled
                    alpha = if (enabled) 1f else 0.3f
                    setOnClickListener {
                        move()
                        persist(order, visible)
                        if (container === tilesList) rebuildTiles() else rebuildRows()
                        rebuildPreview()
                    }
                }
            row.addView(arrow(R.drawable.ic_arrow_up, R.string.menu_move_up, idx > 0) {
                if (idx > 0) order.add(idx - 1, order.removeAt(idx))
            })
            row.addView(arrow(R.drawable.ic_arrow_down, R.string.menu_move_down, idx < order.size - 1) {
                if (idx < order.size - 1) order.add(idx + 1, order.removeAt(idx))
            })
            container.addView(row)
        }
    }

    /** Mini mockup of the browser menu: the tiles (first 5 — the real menu scrolls
     *  Horizontally beyond that,) + first visible rows. */
    private fun rebuildPreview() {
        val ctx = requireContext()
        previewCard.removeAllViews()
        val primary = themedColor(ctx, R.attr.colorPrimary)
        val onSurface = themedColor(ctx, R.attr.colorOnSurface)
        val variant = themedColor(ctx, R.attr.colorOnSurfaceVariant)

        // tiles row
        val tileRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val tileOrder = Prefs.menuTilesOrder.split(',').map { it.trim() }.filter { it in TILE_SPECS }
        for (id in tileOrder.take(5)) {
            val (iconRes, labelRes) = TILE_SPECS[id] ?: continue
            tileRow.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(android.widget.ImageView(ctx).apply {
                    setImageResource(iconRes)
                    imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                    layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(primary); shape = android.graphics.drawable.GradientDrawable.OVAL
                    }
                    setPadding(dp(5), dp(5), dp(5), dp(5))
                })
                addView(TextView(ctx).apply {
                    text = getString(labelRes)
                    textSize = 8f
                    maxLines = 1
                    gravity = android.view.Gravity.CENTER
                    setTextColor(variant)
                    setPadding(0, dp(3), 0, 0)
                })
            })
        }
        previewCard.addView(tileRow)
        // More than 5 pinned tiles — the REAL menu renders a horizontally
        // scrollable strip; the static preview caps at the first 5 + count hint.
        if (tileOrder.size > 5) {
            previewCard.addView(TextView(ctx).apply {
                text = getString(R.string.menu_more_tiles, tileOrder.size - 5)
                textSize = 10f
                maxLines = 1
                gravity = android.view.Gravity.CENTER
                setTextColor(variant)
                setPadding(0, dp(2), 0, 0)
            })
        }

        // separator
        previewCard.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                setMargins(0, dp(8), 0, dp(8))
            }
            setBackgroundColor(themedColor(ctx, R.attr.colorOutline))
            alpha = 0.5f
        })

        // rows preview (first 6 visible)
        val rowOrder = Prefs.menuRowsOrder.split(',').map { it.trim() }.filter { it in ROW_SPECS }
        var shown = 0
        for (id in rowOrder) {
            if (shown >= 6) break
            val (iconRes, labelRes) = ROW_SPECS[id] ?: continue
            shown++
            previewCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(5), dp(4), dp(5))
                addView(android.widget.ImageView(ctx).apply {
                    setImageResource(iconRes)
                    imageTintList = android.content.res.ColorStateList.valueOf(variant)
                    layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
                }.also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(8) })
                addView(TextView(ctx).apply {
                    text = getString(labelRes)
                    textSize = 11f
                    maxLines = 1
                    setTextColor(onSurface)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
            })
        }
        if (shown == 0) {
            previewCard.addView(TextView(ctx).apply {
                text = getString(R.string.menu_empty_preview)
                textSize = 12f
                setTextColor(variant)
                gravity = android.view.Gravity.CENTER
                setPadding(0, dp(8), 0, dp(8))
            })
        } else if (rowOrder.size > 6) {
            previewCard.addView(TextView(ctx).apply {
                text = getString(R.string.menu_more_items, rowOrder.size - 6)
                textSize = 11f
                setTextColor(variant)
                gravity = android.view.Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            })
        }
    }

    // ---------------- small helpers ----------------

    private fun roundedBg(ctx: android.content.Context, radius: Int, fill: Int, stroke: Int): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radius.toFloat()
            // No outlines (user request); `stroke` kept for call-site compatibility
        }

    private fun themedColor(ctx: android.content.Context, attr: Int): Int =
        SettingsUi.themedColor(ctx, attr)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
}
