package com.zephyr.browser.ui

import com.zephyr.browser.Prefs
import com.zephyr.browser.R

/**
 * v1.9.23 (user: «слева таблетка поиска, справа вкладки, потом домик, на краю
 * три точки — и чтобы всё можно было под себя настроить»).
 *
 * The browser bar is an ordered list of items around the address field:
 * the field itself ([PILL]), the fixed buttons ([HOME], [TABS], [MENU]) and
 * any number of action buttons (up to [MAX_ACTIONS]). Stored in
 * [Prefs.barLayout] as "pill,tabs,home,menu"; one place decides what a
 * valid bar is, so the browser and the Settings editor can never disagree.
 *
 * The field and the menu are always there — without them the browser
 * cannot be driven.
 */
object BarLayout {
    const val PILL = "pill"
    const val HOME = "home"
    const val TABS = "tabs"
    const val MENU = "menu"

    const val MAX_ACTIONS = 4

    /** The bar as it always was: home on the left. */
    const val CLASSIC = "home,pill,tabs,menu"

    /** Variant F: the field first, then tabs, home and the menu at the edge. */
    const val THUMB = "pill,tabs,home,menu"

    data class Meta(val icon: Int, val label: Int)

    /** Every action a bar button can run, in the order the editor offers them. */
    val ACTIONS: Map<String, Meta> = linkedMapOf(
        "ai" to Meta(R.drawable.ic_ai, R.string.ai_chat),
        "forward" to Meta(R.drawable.ic_forward, R.string.nav_forward),
        "reload" to Meta(R.drawable.ic_reload, R.string.nav_reload),
        "newtab" to Meta(R.drawable.ic_add, R.string.menu_new_tab),
        "bookmarks" to Meta(R.drawable.ic_bookmark, R.string.bookmarks),
        "addbookmark" to Meta(R.drawable.ic_star_add, R.string.add_bookmark),
        "history" to Meta(R.drawable.ic_history, R.string.history),
        "downloads" to Meta(R.drawable.ic_download, R.string.downloads),
        "files" to Meta(R.drawable.ic_folder, R.string.files_title),
        "search" to Meta(R.drawable.ic_search, R.string.nav_search),
        "voice" to Meta(R.drawable.ic_mic, R.string.voice_search),
        "share" to Meta(R.drawable.ic_share, R.string.nav_share),
        "reader" to Meta(R.drawable.ic_reader, R.string.reader_mode),
        "translate" to Meta(R.drawable.ic_translate, R.string.translate),
        "find" to Meta(R.drawable.ic_search, R.string.find_on_page),
        "incognito" to Meta(R.drawable.ic_private, R.string.new_private_tab),
        "desktop" to Meta(R.drawable.ic_desktop, R.string.pc_mode),
        "image" to Meta(R.drawable.ic_camera, R.string.image_search),
        "video" to Meta(R.drawable.ic_video, R.string.sniff_menu),
        "screenshot" to Meta(R.drawable.ic_camera, R.string.menu_screenshot),
        "pdf" to Meta(R.drawable.ic_download, R.string.menu_save_pdf),
        "source" to Meta(R.drawable.ic_script, R.string.page_source),
        "burn" to Meta(R.drawable.ic_fire, R.string.burn_title),
        "adblock" to Meta(R.drawable.ic_block, R.string.menu_adblock),
        "vpn" to Meta(R.drawable.ic_vpn, R.string.menu_vpn),
        "settings" to Meta(R.drawable.ic_settings, R.string.menu_settings),
    )

    /** Old ids that meant the same button. */
    private val ALIASES = mapOf("bookmark" to "bookmarks", "print" to "source")

    fun meta(id: String): Meta? = when (id) {
        PILL -> Meta(R.drawable.ic_search, R.string.bar_item_field)
        HOME -> Meta(R.drawable.ic_home, R.string.nav_home)
        TABS -> Meta(R.drawable.ic_tabs, R.string.tabs)
        MENU -> Meta(R.drawable.ic_menu, R.string.menu)
        else -> ACTIONS[id]
    }

    fun isAction(id: String) = id in ACTIONS
    fun isRemovable(id: String) = id != PILL && id != MENU

    /** The bar to show now: the saved one, or the old setup carried over. */
    fun items(): List<String> = normalize(
        Prefs.barLayout.ifEmpty { "$HOME,$PILL,${Prefs.toolbarActions},$TABS,$MENU" }.split(',')
    )

    /**
     * Any list made into a valid bar: known ids only, each once, at most
     * [MAX_ACTIONS] actions, and the field and the menu always present.
     */
    fun normalize(raw: List<String>): List<String> {
        val out = ArrayList<String>()
        var actions = 0
        for (r in raw) {
            val id = ALIASES[r.trim()] ?: r.trim()
            if (id.isEmpty() || id in out || meta(id) == null) continue
            if (isAction(id)) { if (actions >= MAX_ACTIONS) continue; actions++ }
            out += id
        }
        if (PILL !in out) out.add(0, PILL)
        if (MENU !in out) out += MENU
        return out
    }

    fun save(items: List<String>) = Prefs.setBarLayout(normalize(items).joinToString(","))
}
