package com.zephyr.browser.settings

import android.content.Context
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.SearchEngines
import com.zephyr.browser.panels.PanelUi
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Basics": a short list of areas, each its own screen
 * (search, tabs, language, gestures, media, apps and links).
 */
class GeneralPrefsFragment : PrefsScreen() {

    companion object {
        const val SEARCH = "search"
        const val TABS = "tabs"
        const val LANG = "lang"
        const val GESTURES = "gestures"
        const val MEDIA = "media"
        const val LINKS = "links"

        fun of(section: String?) = GeneralPrefsFragment().withSection(section)
    }

    override fun title(ctx: Context): String = ctx.getString(when (section) {
        SEARCH -> R.string.set_search
        TABS -> R.string.tabs
        LANG -> R.string.sx_lang
        GESTURES -> R.string.sx_gestures
        MEDIA -> R.string.set_media
        LINKS -> R.string.sx_links
        else -> R.string.set_general
    })

    override fun build(ctx: Context, col: LinearLayout) = when (section) {
        SEARCH -> search(ctx, col)
        TABS -> tabs(ctx, col)
        LANG -> language(ctx, col)
        GESTURES -> gestures(ctx, col)
        MEDIA -> media(ctx, col)
        LINKS -> links(ctx, col)
        else -> hub(ctx, col)
    }

    private fun hub(ctx: Context, col: LinearLayout) {
        col.addView(navRow(ctx, R.drawable.ic_search, R.string.set_search, R.string.sx_sum_search, "general.$SEARCH"))
        col.addView(navRow(ctx, R.drawable.ic_tabs, R.string.tabs, R.string.sx_sum_tabs, "general.$TABS"))
        col.addView(navRow(ctx, R.drawable.ic_translate, R.string.sx_lang, R.string.sx_sum_lang, "general.$LANG"))
        col.addView(navRow(ctx, R.drawable.ic_replay, R.string.sx_gestures, R.string.sx_sum_gestures, "general.$GESTURES"))
        col.addView(navRow(ctx, R.drawable.ic_music_note, R.string.set_media, R.string.sx_sum_media, "general.$MEDIA"))
        col.addView(navRow(ctx, R.drawable.ic_external, R.string.sx_links, R.string.sx_sum_links, "general.$LINKS"))
    }

    private fun search(ctx: Context, col: LinearLayout) {
        val engine = try { com.zephyr.browser.SearchEngines.label(ctx, Prefs.currentEngine()) } catch (_: Exception) { "" }
        col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_search, getString(R.string.set_search_engine), engine) {
            val engines = SearchEngines.choices()
            val names = engines.map { SearchEngines.label(ctx, it) }.toTypedArray()
            val checked = engines.indexOfFirst { it.id == Prefs.engineId }.coerceAtLeast(0)
            ZDialogBuilder(ctx)
                .setTitle(R.string.set_search_engine)
                .setSingleChoiceItems(names, checked) { d, which ->
                    Prefs.setEngine(engines[which].id)
                    d.dismiss()
                    rebuild()
                }
                .setNeutralButton(R.string.set_custom_engine_add) { _, _ -> customEngineDialog(ctx, null) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        })
        col.addView(header(ctx, R.string.set_custom_engines))
        for (e in Prefs.customEngines) {
            col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_globe, e.name.ifBlank { getString(R.string.engine_custom) },
                android.net.Uri.parse(e.url).host) { customEngineDialog(ctx, e) })
        }
        col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_add, getString(R.string.set_custom_engine_add)) {
            customEngineDialog(ctx, null)
        })
        col.addView(header(ctx, R.string.sx_suggestions))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_search, getString(R.string.set_suggestions), getString(R.string.h_suggestions),
            Prefs.searchSuggestions) { Prefs.setSearchSuggestions(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_history, getString(R.string.set_sugg_zero), getString(R.string.h_sugg_zero),
            Prefs.suggestZero) { Prefs.setSuggestZero(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_sugg_fill, getString(R.string.set_sugg_inline), getString(R.string.h_sugg_inline),
            Prefs.suggestInline) { Prefs.setSuggestInline(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_tabs, getString(R.string.set_sugg_tabs), getString(R.string.h_sugg_tabs),
            Prefs.suggestTabs) { Prefs.setSuggestTabs(it) })
    }

    private fun tabs(ctx: Context, col: LinearLayout) {
        col.addView(header(ctx, R.string.sx_on_start))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_replay, getString(R.string.set_restore_tabs), getString(R.string.h_restore_tabs),
            Prefs.restoreTabs) { Prefs.setRestoreTabs(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_history, getString(R.string.set_crash_restore),
            getString(R.string.h_crash_restore), Prefs.crashRestore) { Prefs.setCrashRestore(it) })

        col.addView(header(ctx, R.string.sx_bg_tabs))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_tabs, getString(R.string.set_tab_sleep),
            getString(R.string.h_tab_sleep), Prefs.tabSleep) { Prefs.setTabSleep(it) })
        val sleepMinutes = intArrayOf(15, 30, 60, 120)
        col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_history, getString(R.string.set_tab_sleep_after),
            sleepMinutes.map { getString(R.string.minutes_n, it) }.toTypedArray(),
            sleepMinutes.indexOf(Prefs.tabSleepMinutes).coerceAtLeast(0)) { Prefs.setTabSleepMinutes(sleepMinutes[it]) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_tabs, getString(R.string.set_tabs_open_current),
            getString(R.string.h_tabs_open_current), Prefs.tabsOpenAtCurrent) { Prefs.setTabsOpenAtCurrent(it) })

        col.addView(header(ctx, R.string.sx_closing))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.im_recent, getString(R.string.set_closed_undo),
            getString(R.string.h_closed_undo), Prefs.closedTabUndo) { Prefs.setClosedTabUndo(it) })
    }

    private fun language(ctx: Context, col: LinearLayout) {
        col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_translate, getString(R.string.set_language), languageValue()) {
            val tags = arrayOf("system", "en", "fr", "de", "it", "es", "ru")
            val names = arrayOf(getString(R.string.lang_system), "English", "Français", "Deutsch", "Italiano", "Español", "Русский")
            val checked = tags.indexOf(Prefs.language).coerceAtLeast(0)
            ZDialogBuilder(ctx)
                .setTitle(R.string.lang_title)
                .setSingleChoiceItems(names, checked) { d, which ->
                    Prefs.setLanguage(tags[which])
                    com.zephyr.browser.AppLanguage.apply(tags[which])
                    // per-app locales apply to every activity at once, no restart
                    try {
                        AppCompatDelegate.setApplicationLocales(
                            if (tags[which] == "system") LocaleListCompat.getEmptyLocaleList()
                            else LocaleListCompat.forLanguageTags(tags[which]))
                    } catch (_: Exception) {}
                    d.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        })
        col.addView(header(ctx, R.string.sx_translate))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_translate, getString(R.string.set_translate_bar),
            getString(R.string.set_translate_bar_sum), Prefs.translateBar) { Prefs.setTranslateBar(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_translate, getString(R.string.set_sel_translate),
            getString(R.string.set_sel_translate_sum), Prefs.selTranslate) { Prefs.setSelTranslate(it) })
    }

    private fun gestures(ctx: Context, col: LinearLayout) {
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_replay, getString(R.string.set_edge_gestures),
            getString(R.string.set_edge_gestures_sum), Prefs.edgeGestures) { Prefs.setEdgeGestures(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_reload, getString(R.string.set_pull_refresh), getString(R.string.h_pull_refresh),
            Prefs.pullToRefresh) { Prefs.setPullToRefresh(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_arrow_up, getString(R.string.set_omnibox_swipe), getString(R.string.h_omnibox_swipe),
            Prefs.omniboxSwipeRefresh) { Prefs.setOmniboxSwipeRefresh(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_reader, getString(R.string.set_double_tap), getString(R.string.h_double_tap),
            Prefs.doubleTapScroll) { Prefs.setDoubleTapScroll(it) })

        col.addView(header(ctx, R.string.sx_back))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_flash_on, getString(R.string.set_instant_back),
            getString(R.string.h_instant_back), Prefs.instantBack) { Prefs.setInstantBack(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_back, getString(R.string.set_back_to_app),
            getString(R.string.set_back_to_app_sum), Prefs.backToApp) { Prefs.setBackToApp(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_history, getString(R.string.set_back_to_panel),
            getString(R.string.set_back_to_panel_sum), Prefs.backToPanel) { Prefs.setBackToPanel(it) })
    }

    private fun media(ctx: Context, col: LinearLayout) {
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_music_note, getString(R.string.set_bg_playback),
            getString(R.string.h_bg_playback), Prefs.bgPlayback) { Prefs.setBgPlayback(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_video, getString(R.string.set_auto_pip),
            getString(R.string.h_auto_pip), Prefs.autoPip) { Prefs.setAutoPip(it) })
    }

    private fun links(ctx: Context, col: LinearLayout) {
        val modes = arrayOf(getString(R.string.open_in_apps_ask), getString(R.string.open_in_apps_never), getString(R.string.open_in_apps_always))
        col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_external, getString(R.string.set_open_in_apps),
            modes, Prefs.openInApps) { Prefs.setOpenInApps(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_external, getString(R.string.set_custom_tabs),
            getString(R.string.set_custom_tabs_sum), Prefs.customTabs) { Prefs.setCustomTabs(it) })
    }

    private fun languageValue(): String = when (Prefs.language) {
        "ru" -> "Русский"; "en" -> "English"; "fr" -> "Français"
        "de" -> "Deutsch"; "it" -> "Italiano"; "es" -> "Español"
        else -> getString(R.string.lang_system)
    }

    /** Adds an engine ([edit] null) or edits / removes one the user added. */
    private fun customEngineDialog(ctx: Context, edit: com.zephyr.browser.SearchEngines.Custom?) {
        val name = PanelUi.dialogField(ctx, getString(R.string.set_custom_engine_name), edit?.name.orEmpty())
        val url = PanelUi.dialogField(ctx, getString(R.string.set_custom_engine_url), edit?.url.orEmpty())
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(8), ctx.dp(4), ctx.dp(8), ctx.dp(4))
            addView(PanelUi.fieldWrap(name))
            addView(PanelUi.fieldWrap(url))
        }
        val dialog = ZDialogBuilder(ctx)
            .setTitle(R.string.set_custom_engine)
            .setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val n = name.text.toString().trim()
                val template = com.zephyr.browser.SearchEngines.templateFrom(url.text.toString())
                when {
                    n.isEmpty() -> Toast.makeText(ctx, R.string.set_custom_engine_name, Toast.LENGTH_SHORT).show()
                    template == null -> Toast.makeText(ctx, R.string.set_custom_engine_bad, Toast.LENGTH_LONG).show()
                    else -> {
                        val engine = com.zephyr.browser.SearchEngines.Custom(
                            edit?.id ?: "custom-" + System.currentTimeMillis(), n, template)
                        val list = Prefs.customEngines
                        Prefs.setCustomEngines(if (edit == null) list + engine else list.map { if (it.id == edit.id) engine else it })
                        Prefs.setEngine(engine.id)
                        rebuild()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
        if (edit != null) dialog.setNeutralButton(R.string.delete) { _, _ ->
            Prefs.setCustomEngines(Prefs.customEngines.filter { it.id != edit.id })
            if (Prefs.engineId == edit.id) Prefs.setEngine(com.zephyr.browser.SearchEngines.google.id)
            rebuild()
        }
        dialog.show()
    }
}

/** Speed, developer options and the full reset: the rarely visited corner of Settings. */
class AdvancedPrefsFragment : PrefsScreen() {

    companion object {
        const val SPEED = "speed"
        const val DEVELOPER = "developer"

        fun of(section: String?) = AdvancedPrefsFragment().withSection(section)

        /** Wipes every preference key; bookmarks, passwords and files stay. */
        fun resetDialog(ctx: Context) {
            ZDialogBuilder(ctx)
                .setTitle(R.string.set_reset_all)
                .setMessage(R.string.set_reset_confirm)
                .setPositiveButton(R.string.delete) { _, _ ->
                    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                        resetPrefs(ctx.applicationContext)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(ctx, R.string.set_reset_done, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        private fun resetPrefs(ctx: Context) {
            try {
                java.io.File(java.io.File(ctx.filesDir.parentFile, "datastore"), "zephyr_prefs.preferences_pb").delete()
                ctx.getSharedPreferences("zephyr_ui", Context.MODE_PRIVATE).edit().clear().apply()
                ctx.getSharedPreferences("zephyr_lang", Context.MODE_PRIVATE).edit().clear().apply()
            } catch (_: Exception) {}
        }
    }

    override fun title(ctx: Context): String =
        ctx.getString(if (section == SPEED) R.string.spd_section else R.string.sx_dev)

    override fun build(ctx: Context, col: LinearLayout) =
        if (section == SPEED) speed(ctx, col) else developer(ctx, col)

    private fun speed(ctx: Context, col: LinearLayout) {
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_flash_on, getString(R.string.spd_prerender),
            getString(R.string.h_spd_prerender), Prefs.speedPrerender) { Prefs.setSpeedPrerender(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_search, getString(R.string.spd_preconnect),
            getString(R.string.h_spd_preconnect), Prefs.speedPreconnect) { Prefs.setSpeedPreconnect(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_globe, getString(R.string.spd_quic),
            getString(R.string.h_spd_quic), Prefs.quicRequests) { Prefs.setQuicRequests(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_replay, getString(R.string.spd_warmup),
            getString(R.string.h_spd_warmup), Prefs.speedWarmUp) { Prefs.setSpeedWarmUp(it) })
    }

    private fun developer(ctx: Context, col: LinearLayout) {
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_script, getString(R.string.set_web_debug),
            getString(R.string.set_web_debug_sum), Prefs.webDebug) { Prefs.setWebDebug(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_script, getString(R.string.set_script_update),
            getString(R.string.h_script_update), Prefs.scriptAutoUpdate) { Prefs.setScriptAutoUpdate(it) })
        col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_desktop, getString(R.string.set_user_agent), uaValue()) {
            val names = arrayOf(getString(R.string.ua_system), getString(R.string.ua_mobile),
                getString(R.string.ua_desktop), getString(R.string.ua_custom))
            ZDialogBuilder(ctx)
                .setTitle(R.string.set_user_agent)
                .setSingleChoiceItems(names, Prefs.uaMode) { d, which ->
                    d.dismiss()
                    if (which == 3) customUaDialog(ctx) else { Prefs.setUaMode(which); rebuild() }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        })

        col.addView(header(ctx, R.string.sx_experiments))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_menu, getString(R.string.set_action_sheets),
            getString(R.string.set_action_sheets_sum), Prefs.actionSheets) { Prefs.setActionSheets(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_palette, getString(R.string.set_color_sheet),
            getString(R.string.set_color_sheet_sum), Prefs.colorSheet) { Prefs.setColorSheet(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_block, getString(R.string.set_adblock_v2),
            getString(R.string.set_adblock_v2_sum), Prefs.adblockScreenV2) { Prefs.setAdblockScreenV2(it) })
    }

    private fun uaValue(): String = when (Prefs.uaMode) {
        1 -> getString(R.string.ua_mobile)
        2 -> getString(R.string.ua_desktop)
        3 -> Prefs.customUa.ifEmpty { getString(R.string.ua_custom) }
        else -> getString(R.string.ua_system)
    }

    private fun customUaDialog(ctx: Context) {
        val input = PanelUi.dialogField(ctx, getString(R.string.ua_custom), Prefs.customUa).apply { setSingleLine(true) }
        ZDialogBuilder(ctx)
            .setTitle(R.string.set_user_agent)
            .setView(PanelUi.fieldWrap(input))
            .setPositiveButton(R.string.save) { _, _ ->
                val ua = input.text.toString().trim()
                if (ua.isNotEmpty()) {
                    Prefs.setCustomUa(ua)
                    Prefs.setUaMode(3)
                    rebuild()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
