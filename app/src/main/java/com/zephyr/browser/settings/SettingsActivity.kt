package com.zephyr.browser.settings

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.zephyr.browser.Prefs
import com.zephyr.browser.R

/** Settings root (list of screens) + fragment router for deep links ("screen" extra). */
class SettingsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SCREEN = "screen"
        // RC_OVPN_IMPORT removed with the OpenVPN engine (kept: filter import, wallpaper).
        const val RC_FILTER_IMPORT = 802
        const val RC_WALLPAPER = 803
        const val RC_HOME_PHOTOS = 804

        /**
         * ThemeCard calls act.recreate() which restarts the activity at the ROOT
         * menu. Fragments set this BEFORE recreate(); onCreate re-opens that screen
         * instead.
         */
        @Volatile var recreateScreen: String? = null
    }

    /**
     * The open screens, bottom to top. Every screen is added over the one it was
     * opened from, which stays hidden under it; Back removes the top one. One
     * stack for all of them, so a screen never slides in under the old one.
     */
    private val stack = ArrayList<Fragment>()
    private val current: Fragment? get() = stack.lastOrNull()
    private lateinit var container: android.widget.FrameLayout
    private lateinit var rootMenu: View

    /** When the screen was DEEP-LINKED from the browser menu, back must EXIT to the
     *  browser — not dump the user at the settings root (which they never opened).
     *  Navigating root → screen keeps the normal back-to-root behavior. */
    private var openedViaDeepLink = false

    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.init(this)
        setTheme(Prefs.themeStyle())
        super.onCreate(savedInstanceState)

        container = android.widget.FrameLayout(this).apply { id = View.generateViewId() }
        setContentView(container)
        paintPageAndBars()

        // ONE place gives every settings screen the grouped rounded-card look
        // that so far only the AI screen had. Fragments keep building plain rows;
        // SettingsUi.autoGroup folds them into cards right after the view tree is
        // created, so no fragment had to be rewritten.
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fm: androidx.fragment.app.FragmentManager,
                    f: androidx.fragment.app.Fragment,
                    v: View,
                    savedInstanceState: Bundle?
                ) {
                    v.post { SettingsUi.autoGroup(SettingsUi.findColumn(v)) }
                }
            }, false
        )

        rootMenu = createRootMenu()
        container.addView(rootMenu)

        val deep = intent.getStringExtra(EXTRA_SCREEN)
        if (deep != null) {
            openedViaDeepLink = true
            openScreen(deep)
        } else {
            // Activity was re-created (theme change) — return the user to the screen
            // they were on instead of dumping them at the root menu. Deep links via
            // EXTRA_SCREEN still win (checked above).
            val pending = recreateScreen
            if (pending != null) {
                recreateScreen = null
                openScreen(pending)
            }
        }
    }

    /** The status bar, the navigation bar and the page behind every screen
     *  take the settings page color. */
    private fun paintPageAndBars() {
        val c = SettingsUi.pageColor(this)
        container.setBackgroundColor(c)
        com.zephyr.browser.ThemePalette.applyWindow(this, c)
    }

    private fun createRootMenu(): View {
        val ctx = this
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        // The root screen gets a search button — a hundred settings across fourteen screens
        // are not findable by scrolling redesign: back button only — the big title + search
        // field live in the list
        root.addView(toolbar("", withSearch = false))
        val col = SettingsUi.screen(ctx)
        root.addView(SettingsUi.scrollOf(col), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        col.setPadding(0, 0, 0, dp(28))
        root.setBackgroundColor((SettingsUi.scrollOf(col).background as? android.graphics.drawable.ColorDrawable)?.color ?: 0)
        col.addView(TextView(ctx).apply {
            text = getString(R.string.settings)
            textSize = 30f
            letterSpacing = -0.02f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
            setPadding(dp(20), 0, dp(20), dp(12))
        })
        col.addView(settingsSearchField(col))
        // Results render INLINE right under the field; the normal list hides meanwhile.
        searchResults = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        col.addView(searchResults)
        // The ad-block hero is gone; "Ad blocking" is a row like every other
        // screen

        // Grouped card layout. Rows keep their icons/click behavior; cards sit on
        // the soft backdrop painted by SettingsUi.screen().
        fun group(labelRes: Int, build: (LinearLayout) -> Unit) {
            col.addView(SettingsUi.groupLabel(ctx, labelRes))
            val card = SettingsUi.groupCard(ctx)
            build(card)
            col.addView(card)
        }
        // Every screen row says in one line what is inside, so the list reads
        // without opening each screen
        fun nav(to: LinearLayout, icon: Int, title: String, screen: String, sum: Int) {
            to.addView(SettingsUi.clickRowSummary(ctx, icon, title, getString(sum)) { openScreen(screen) })
        }

        fun data(to: LinearLayout, icon: Int, title: Int, sum: Int, panel: String) {
            to.addView(SettingsUi.clickRowSummary(ctx, icon, getString(title), getString(sum)) { openDataPanel(panel) })
        }

        group(R.string.grp_basics) { card ->
            nav(card, R.drawable.ic_tune, getString(R.string.set_general), "general", R.string.sx_sum_general)
        }
        group(R.string.grp_looks) { card ->
            nav(card, R.drawable.ic_palette, getString(R.string.sx_theme), "appearance.theme", R.string.sx_sum_theme)
            nav(card, R.drawable.ic_grid, getString(R.string.set_home_screen), "home", R.string.sx_sum_home)
            nav(card, R.drawable.ic_list, getString(R.string.sx_bars), "appearance.bars", R.string.sx_sum_bars)
            nav(card, R.drawable.ic_reader, getString(R.string.sx_pages), "appearance.pages", R.string.sx_sum_pages)
            nav(card, R.drawable.ic_flash_on, getString(R.string.sx_anim), "appearance.anim", R.string.sx_sum_anim)
        }
        group(R.string.grp_privacy_security) { card ->
            nav(card, R.drawable.ic_shield, getString(R.string.set_privacy), "privacy", R.string.root_sum_privacy)
            nav(card, R.drawable.ic_key, getString(R.string.set_security), "security", R.string.root_sum_security)
            nav(card, R.drawable.ic_website, getString(R.string.set_site), "site", R.string.root_sum_site)
            nav(card, R.drawable.ic_block, getString(R.string.set_adblock), "adblock", R.string.root_sum_adblock)
            nav(card, R.drawable.ic_vpn, getString(R.string.set_proxy), "proxy", R.string.root_sum_proxy)
            nav(card, R.drawable.ic_globe, getString(R.string.set_dns), "dns", R.string.root_sum_dns)
        }
        group(R.string.grp_ai) { card ->
            nav(card, R.drawable.ic_ai, getString(R.string.set_ai_assistant), "ai", R.string.root_sum_ai)
            data(card, R.drawable.ic_file, R.string.panel_templates, R.string.h_panel_templates, "templates")
            data(card, R.drawable.ic_folder_open, R.string.panel_workspace, R.string.h_panel_workspace, "workspace")
            data(card, R.drawable.ic_script, R.string.panel_workflows, R.string.h_panel_workflows, "workflows")
            data(card, R.drawable.ic_calendar, R.string.panel_tasks, R.string.h_panel_tasks, "tasks")
        }
        group(R.string.grp_your_data) { card ->
            data(card, R.drawable.ic_key, R.string.panel_passwords, R.string.h_panel_passwords, "passwords")
            data(card, R.drawable.ic_user, R.string.panel_autofill, R.string.h_panel_autofill, "autofill")
            data(card, R.drawable.ic_desktop, R.string.panel_payments, R.string.h_panel_payments, "payments")
            data(card, R.drawable.ic_script, R.string.panel_scripts, R.string.h_panel_scripts, "scripts")
            data(card, R.drawable.ic_download, R.string.set_downloads, R.string.h_set_downloads, "downloads")
            card.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_folder_open, getString(R.string.files_title), getString(R.string.h_files_title)) {
                // FilesActivity checks this probe on resume: a crash before its first line surfaces as a report
                try { java.io.File(filesDir, "files_launch_probe.txt").writeText(System.currentTimeMillis().toString()) } catch (_: Throwable) {}
                com.zephyr.browser.ui.ScreenTransition.open(this,
                    Intent(this, com.zephyr.browser.files.FilesActivity::class.java))
            })
            data(card, R.drawable.ic_reader, R.string.reader_lib_title, R.string.h_reader_lib, "library")
            data(card, R.drawable.ic_reader, R.string.set_offline, R.string.h_set_offline, "offline")
            nav(card, R.drawable.ic_upload, getString(R.string.set_backup_screen), "backup", R.string.root_sum_backup)
            nav(card, R.drawable.ic_storage, getString(R.string.cache_title), "cache", R.string.root_sum_cache)
            nav(card, R.drawable.ic_delete, getString(R.string.set_clear), "clear", R.string.root_sum_clear)
        }
        group(R.string.grp_more) { card ->
            nav(card, R.drawable.ic_flash_on, getString(R.string.spd_section), "speed", R.string.sx_sum_speed)
            nav(card, R.drawable.ic_script, getString(R.string.sx_dev), "developer", R.string.sx_sum_dev)
            card.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_replay, getString(R.string.set_reset_all),
                getString(R.string.sx_sum_reset)) { AdvancedPrefsFragment.resetDialog(this) })
        }
        group(R.string.grp_app) { card ->
            nav(card, R.drawable.ic_info, getString(R.string.set_about), "about", R.string.root_sum_about)
        }
        return root
    }

    private var searchResults: LinearLayout? = null

    /** Inline "Find a setting" field — type and see matches right below. */
    private fun settingsSearchField(col: LinearLayout): View {
        val ctx = this
        val sub = SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(6), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(SettingsUi.themedColor(ctx, R.attr.colorSurface))
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply {
                setMargins(dp(12), 0, dp(12), dp(14))
            }
        }
        box.addView(android.widget.ImageView(ctx).apply {
            setImageResource(R.drawable.ic_search)
            imageTintList = android.content.res.ColorStateList.valueOf(sub)
            layoutParams = LinearLayout.LayoutParams(dp(19), dp(19)).apply { marginEnd = dp(10) }
        })
        val field = android.widget.EditText(ctx).apply {
            hint = getString(R.string.set_find_hint)
            setHintTextColor(sub)
            setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
            textSize = 15f
            background = null
            setSingleLine(true)
            setPadding(0, 0, 0, 0)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        box.addView(field)
        val clear = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_close)
            background = SettingsUi.ripple(ctx)
            imageTintList = android.content.res.ColorStateList.valueOf(sub)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            visibility = View.GONE
            setOnClickListener { field.setText("") }
        }
        box.addView(clear)
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString().orEmpty()
                clear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                renderInlineSearch(col, q)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        return box
    }

    private fun iconForScreen(screen: String): Int = when (screen.substringBefore('.')) {
        "general" -> R.drawable.ic_tune
        "appearance" -> R.drawable.ic_palette
        "home" -> R.drawable.ic_grid
        "speed" -> R.drawable.ic_flash_on
        "developer" -> R.drawable.ic_script
        "ai" -> R.drawable.ic_ai
        "menu" -> R.drawable.ic_list
        "privacy" -> R.drawable.ic_shield
        "security" -> R.drawable.ic_key
        "adblock" -> R.drawable.ic_block
        "site" -> R.drawable.ic_website
        "proxy" -> R.drawable.ic_vpn
        "dns" -> R.drawable.ic_globe
        "backup" -> R.drawable.ic_upload
        "cache" -> R.drawable.ic_storage
        "clear" -> R.drawable.ic_delete
        "about" -> R.drawable.ic_info
        "panel:passwords" -> R.drawable.ic_key
        "panel:downloads" -> R.drawable.ic_download
        "panel:scripts" -> R.drawable.ic_script
        else -> R.drawable.ic_settings
    }

    /** Shows matches under the field and hides the regular list while a query is typed. */
    private fun renderInlineSearch(col: LinearLayout, raw: String) {
        val res = searchResults ?: return
        val active = raw.trim().length >= 2
        val resIdx = col.indexOfChild(res)
        for (i in resIdx + 1 until col.childCount) col.getChildAt(i).visibility = if (active) View.GONE else View.VISIBLE
        res.removeAllViews()
        res.visibility = if (active) View.VISIBLE else View.GONE
        if (!active) return
        val hits = SettingsSearch.search(this, raw)
        if (hits.isEmpty()) {
            res.addView(SettingsUi.note(this, getString(R.string.set_search_none)))
            return
        }
        val card = SettingsUi.groupCard(this)
        for (e in hits) {
            card.addView(SettingsUi.clickRowSummary(this, iconForScreen(e.screen), e.title, e.where) { goTo(e.screen) })
        }
        res.addView(card)
    }

    /** Opens a personal-data panel (passwords / autofill / payments / scripts /
     *  offline) — same windows as the main-menu popup rows, now reachable from Settings. */
    private fun openDataPanel(panel: String) {
        com.zephyr.browser.ui.ScreenTransition.open(this,
            Intent(this, com.zephyr.browser.panels.PanelsActivity::class.java).putExtra("panel", panel))
    }

    /**
     * One destination id for the search sheet.
     *
     * "panel:files" opens the Files activity, "panel:x" opens a list panel,
     * anything else is a settings screen — so a search result does not need to
     * know which of the three kinds of destination it is.
     */
    fun goTo(dest: String) {
        when {
            dest == "panel:files" -> com.zephyr.browser.ui.ScreenTransition.open(this,
                Intent(this, com.zephyr.browser.files.FilesActivity::class.java))
            dest.startsWith("panel:") -> openDataPanel(dest.removePrefix("panel:"))
            else -> openScreen(dest)
        }
    }

    /** Opens the screen [screen] over the one on display. */
    fun openScreen(screen: String) = push(fragmentFor(screen))

    /** Opens [f] over the screen on display, which stays under it until Back. */
    fun push(f: Fragment) {
        val below = current
        stack += f
        val t = supportFragmentManager.beginTransaction()
            .setCustomAnimations(R.anim.screen_in, R.anim.screen_out, R.anim.screen_in_back, R.anim.screen_out_back)
        if (below != null) t.hide(below) else slide(rootMenu, R.anim.screen_out) { rootMenu.visibility = View.GONE }
        t.add(container.id, f).commit()
    }

    /** Closes the top screen; false when only the root list is left. */
    private fun pop(): Boolean {
        val top = stack.removeLastOrNull() ?: return false
        val below = current
        val t = supportFragmentManager.beginTransaction()
            .setCustomAnimations(R.anim.screen_in_back, R.anim.screen_out_back)
            .remove(top)
        if (below != null) t.show(below) else {
            rootMenu.visibility = View.VISIBLE
            slide(rootMenu, R.anim.screen_in_back) {}
        }
        t.commit()
        return true
    }

    /** The root list is a plain view: it moves with the same animations as the screens. */
    private fun slide(v: View, anim: Int, end: () -> Unit) {
        val a = android.view.animation.AnimationUtils.loadAnimation(this, anim)
        a.setAnimationListener(object : android.view.animation.Animation.AnimationListener {
            override fun onAnimationStart(x: android.view.animation.Animation?) {}
            override fun onAnimationRepeat(x: android.view.animation.Animation?) {}
            override fun onAnimationEnd(x: android.view.animation.Animation?) = end()
        })
        v.startAnimation(a)
    }

    /**
     * Rebuilds the screen on display after a choice that recolours all of it
     * (accent) — no slide-in transition, and the list stays where it was
     * scrolled.
     */
    fun reloadScreen(screen: String) {
        val old = current ?: return
        val y = SettingsUi.findColumn(old.view)?.let { SettingsUi.scrollOf(it).scrollY } ?: 0
        val f = fragmentFor(screen)
        stack[stack.lastIndex] = f
        supportFragmentManager.beginTransaction().remove(old).add(container.id, f).commitNow()
        f.view?.post {
            SettingsUi.findColumn(f.view)?.let { SettingsUi.scrollOf(it).scrollTo(0, y) }
        }
    }

    /**
     * Screen ids are "area" or "area.section"; the section picks the part of the
     * area a screen shows. "appearance" alone is kept for older deep links.
     */
    private fun fragmentFor(screen: String): Fragment {
        val area = screen.substringBefore('.')
        val section = screen.substringAfter('.', "").ifEmpty { null }
        return when (area) {
            "general" -> GeneralPrefsFragment.of(section)
            "appearance" -> AppearancePrefsFragment.of(section)
            "home" -> HomePrefsFragment.of(section)
            "speed" -> AdvancedPrefsFragment.of(AdvancedPrefsFragment.SPEED)
            "developer" -> AdvancedPrefsFragment.of(AdvancedPrefsFragment.DEVELOPER)
            "ai" -> AiPrefsFragment()
            "menu" -> MenuPrefsFragment()
            "privacy" -> PrivacyPrefsFragment()
            "security" -> SecurityPrefsFragment()
            // redesigned screen; the classic one stays behind its switch
            "adblock" -> if (Prefs.adblockScreenV2) AdBlockScreenFragment() else AdBlockPrefsFragment()
            "site" -> SiteSettingsFragment()
            "proxy" -> ProxyPrefsFragment()
            "dns" -> DnsPrefsFragment()
            "about" -> AboutPrefsFragment()
            // the documents a store listing has to carry
            "legal_privacy" -> LegalPrefsFragment.of("privacy")
            "legal_terms" -> LegalPrefsFragment.of("terms")
            "legal_licenses" -> LegalPrefsFragment.of("licenses")
            "clear" -> ClearDataPrefsFragment()
            "backup" -> BackupPrefsFragment()
            "cache" -> CachePrefsFragment()
            "agent" -> AgentPrefsFragment()
            "swarm" -> SwarmPrefsFragment()
            else -> GeneralPrefsFragment.of(null)
        }
    }

    /** Used by fragments to build their screen with a back toolbar. */
    fun buildScreen(titleRes: Int): LinearLayout = buildScreen(getString(titleRes))

    fun buildScreen(title: String): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(toolbar(title))
        return root
    }


    private fun toolbar(title: String, withSearch: Boolean = false): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val back = ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            background = SettingsUi.ripple(this@SettingsActivity)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            contentDescription = getString(R.string.pl_back)
            imageTintList = android.content.res.ColorStateList.valueOf(
                SettingsUi.themedColor(this@SettingsActivity, R.attr.colorOnSurface))
            setOnClickListener {
                onBackPressed()
            }
        }
        bar.addView(back)
        bar.addView(TextView(this).apply {
            text = title
            textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(SettingsUi.themedColor(this@SettingsActivity, R.attr.colorOnSurface))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        })
        if (withSearch) {
            val activity = this
            val searchBtn = ImageButton(activity)
            searchBtn.setImageResource(R.drawable.ic_search)
            searchBtn.background = SettingsUi.ripple(activity)
            searchBtn.setPadding(dp(10), dp(10), dp(10), dp(10))
            searchBtn.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            searchBtn.contentDescription = getString(R.string.set_search)
            searchBtn.imageTintList = android.content.res.ColorStateList.valueOf(
                SettingsUi.themedColor(activity, R.attr.colorOnSurface))
            searchBtn.setOnClickListener { SettingsSearch.show(activity) }
            bar.addView(searchBtn)
        }
        return bar
    }

    override fun onBackPressed() {
        // a deep-linked screen exits to the browser, not to a root list the user never saw
        if (openedViaDeepLink && stack.size == 1) { finish(); return }
        if (!pop()) super.onBackPressed()
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        // Exit animation for the whole settings panel (enter side is applied by the
        // menu code — panel_in; here we only own the exit).
        overridePendingTransition(R.anim.hold, R.anim.panel_out)
        super.finish()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
}
