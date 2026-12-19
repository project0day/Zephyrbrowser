package com.zephyr.browser

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.zephyr.browser.settings.SettingsUi
import com.zephyr.browser.ui.MenuSheets

/**
 * Tools that can sit on the hub home screen (Settings → Главный экран → Инструменты).
 * The user picks which ones and in what order; ids are stored as CSV in [Prefs.homeTools].
 *
 * v1.9.23 (user: «почему в Инструменты на главной нет возможности другие
 * существующие инструменты внести?»): the catalog is grouped and larger, and
 * the editor shows every available tool at once (see [HomeToolsEditor]).
 * Page actions (translate, reader, find…) stay out: on the home screen there
 * is no page for them to act on.
 */
object HomeTools {

    data class Tool(val id: String, val icon: Int, val label: Int, val group: Int)

    /** Group titles, index = [Tool.group]. */
    val GROUPS = intArrayOf(R.string.ht_group_browse, R.string.ht_group_search, R.string.ht_group_ai,
        R.string.ht_group_data, R.string.ht_group_protect, R.string.ht_group_settings)

    val catalog: List<Tool> = listOf(
        // browsing
        Tool("newtab", R.drawable.im_newtab, R.string.menu_new_tab, 0),
        Tool("private", R.drawable.im_private, R.string.menu_new_private, 0),
        Tool("history", R.drawable.im_history, R.string.menu_history, 0),
        Tool("recent", R.drawable.im_recent, R.string.menu_recent_closed, 0),   // v1.9.27
        Tool("bookmarks", R.drawable.im_bookmarks, R.string.menu_bookmarks, 0),
        Tool("downloads", R.drawable.im_downloads, R.string.menu_downloads, 0),
        Tool("files", R.drawable.im_files, R.string.files_title, 0),
        Tool("offline", R.drawable.im_offline, R.string.set_offline, 0),
        Tool("library", R.drawable.im_reader, R.string.reader_lib_title, 0),
        Tool("tasks", R.drawable.im_tasks, R.string.panel_tasks, 0),
        Tool("closeall", R.drawable.im_closeall, R.string.ts_close_all, 0),
        // search
        Tool("voice", R.drawable.im_voice, R.string.voice_search, 1),
        Tool("imagesearch", R.drawable.im_imagesearch, R.string.image_search, 1),
        Tool("qr", R.drawable.im_qr, R.string.qr_title, 1),
        // assistant
        Tool("ai", R.drawable.im_ai, R.string.ai_chat, 2),
        Tool("camai", R.drawable.im_camai, R.string.cam_title, 2),
        Tool("workspace", R.drawable.im_workspace, R.string.panel_workspace, 2),
        Tool("workflows", R.drawable.im_workflows, R.string.panel_workflows, 2),
        Tool("templates", R.drawable.im_templates, R.string.panel_templates, 2),
        // personal data
        Tool("passwords", R.drawable.im_passwords, R.string.menu_passwords, 3),
        Tool("autofill", R.drawable.im_autofill, R.string.menu_autofill, 3),
        Tool("payments", R.drawable.im_payments, R.string.menu_payments, 3),
        Tool("scripts", R.drawable.im_scripts, R.string.menu_scripts, 3),
        // protection
        Tool("vpn", R.drawable.im_vpn, R.string.menu_vpn, 4),
        Tool("adblock", R.drawable.im_adblock, R.string.menu_adblock, 4),
        Tool("privacy", R.drawable.im_privacy, R.string.menu_privacy, 4),
        Tool("dns", R.drawable.im_dns, R.string.menu_dns, 4),
        Tool("burn", R.drawable.im_burn, R.string.burn_title, 4),
        // settings shortcuts
        Tool("settings", R.drawable.im_settings, R.string.menu_settings, 5),
        Tool("set_appearance", R.drawable.im_appearance, R.string.set_appearance, 5),
        Tool("set_clear", R.drawable.im_clearsite, R.string.set_clear, 5),
        Tool("set_backup", R.drawable.ic_upload, R.string.set_backup, 5)
    )

    private val byId = catalog.associateBy { it.id }

    fun ids(): List<String> =
        Prefs.homeTools.split(',').map { it.trim() }.filter { it in byId }.distinct()

    fun selected(): List<Tool> = ids().mapNotNull { byId[it] }

    fun tool(id: String): Tool? = byId[id]

    fun run(activity: MainActivity, id: String) {
        when (id) {
            "history", "bookmarks", "downloads", "passwords", "scripts", "tasks", "workspace",
            "workflows", "templates", "autofill", "payments", "offline", "library" -> activity.openPanel(id)
            "ai" -> activity.openAiChat(Prefs.engineId)
            "voice" -> activity.startVoiceSearch()
            "imagesearch" -> activity.openImageSearch(Prefs.engineId)
            "camai" -> activity.openAiCamera()
            "newtab" -> activity.tabs.newTab(Urls.DEFAULT_HOME, false)
            "private" -> activity.tabs.newTab(Urls.DEFAULT_HOME, true)
            "closeall" -> MenuSheets.confirmCloseAll(activity)
            "recent" -> activity.showRecentlyClosed()
            "burn" -> activity.burnEverything()
            "qr" -> {
                activity.startActivity(Intent(activity, com.zephyr.browser.ui.QrScanActivity::class.java))
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(R.anim.panel_in, R.anim.hold)
            }
            "files" -> {
                activity.startActivity(Intent(activity, com.zephyr.browser.files.FilesActivity::class.java))
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(R.anim.panel_in, R.anim.hold)
            }
            "vpn" -> MenuSheets.openSettingsScreenId(activity, "proxy")
            "adblock" -> MenuSheets.openSettingsScreenId(activity, "adblock")
            "privacy" -> MenuSheets.openSettingsScreenId(activity, "privacy")
            "dns" -> MenuSheets.openSettingsScreenId(activity, "dns")
            "set_appearance" -> MenuSheets.openSettingsScreenId(activity, "appearance")
            "set_clear" -> MenuSheets.openSettingsScreenId(activity, "clear")
            "set_backup" -> MenuSheets.openSettingsScreenId(activity, "backup")
            "settings" -> MenuSheets.openSettingsScreenId(activity, null)
        }
    }
}

/**
 * v1.9.23: the tools editor as a bottom sheet. The old dialog listed the chosen
 * tools and then the rest in one long switch list — what was not chosen sat
 * below the fold, out of sight. Now:
 *  - «На главной»: the chosen tools in order, ▲▼ to move, ✕ to remove;
 *  - every other tool below in a grid by group — one tap adds it.
 * Every change is saved at once and the home screen redraws behind the sheet.
 */
object HomeToolsEditor {

    fun show(context: Context, onDone: () -> Unit = {}) {
        fun dp(v: Int) = MenuSheets.dp(context, v)
        val sheetBg = ThemePalette.color(context, R.attr.zPopupBg, 0xFFFFFFFF.toInt())
        val on = ThemePalette.onColor(sheetBg)
        val onSoft = ThemePalette.onColor(sheetBg, 0.6f)
        val card = ThemePalette.mix(sheetBg, if (ThemePalette.isDarkColor(sheetBg)) Color.WHITE else Color.BLACK, 0.045f)
        val accent = MenuSheets.themedColor(context, R.attr.colorPrimary)
        val chosen = HomeTools.ids().toMutableList()

        val d = BottomSheetDialog(context)
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(sheetBg)
                val r = dp(26).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        root.addView(View(context).apply {
            background = GradientDrawable().apply { setColor(ThemePalette.onColor(sheetBg, 0.22f)); cornerRadius = dp(3).toFloat() }
        }, LinearLayout.LayoutParams(dp(36), dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(10) })
        root.addView(TextView(context).apply {
            text = context.getString(R.string.home_tools_title)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(on)
            setPadding(dp(20), dp(12), dp(20), 0)
        })
        root.addView(TextView(context).apply {
            text = context.getString(R.string.ht_hint)
            textSize = 13f
            setTextColor(onSoft)
            setPadding(dp(20), dp(4), dp(20), dp(8))
        })
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(20))
        }
        root.addView(NestedScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })

        fun badge(t: HomeTools.Tool, size: Int): View = FrameLayout(context).apply {
            val c = SettingsUi.badgeColor(t.icon)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(androidx.core.graphics.ColorUtils.blendARGB(c, Color.WHITE, 0.22f), c)).apply { cornerRadius = dp(12).toFloat() }
            addView(ImageView(context).apply {
                setImageResource(t.icon)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
            }, FrameLayout.LayoutParams(dp(size / 2), dp(size / 2), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        }
        fun header(text: String) = TextView(context).apply {
            this.text = text
            textSize = 12f
            isAllCaps = true
            letterSpacing = 0.06f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSoft)
            setPadding(dp(6), dp(16), dp(6), dp(8))
        }

        lateinit var render: () -> Unit
        fun commit() { Prefs.setHomeTools(chosen.joinToString(",")); onDone(); render() }

        render = {
            col.removeAllViews()
            // ---- on the home screen, in order ----
            col.addView(header(context.getString(R.string.ht_on_home, chosen.size)))
            val list = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply { setColor(card); cornerRadius = dp(20).toFloat() }
            }
            if (chosen.isEmpty()) list.addView(TextView(context).apply {
                text = context.getString(R.string.ht_empty)
                textSize = 14f
                setTextColor(onSoft)
                setPadding(dp(16), dp(16), dp(16), dp(16))
            })
            chosen.forEachIndexed { i, id ->
                val t = HomeTools.tool(id) ?: return@forEachIndexed
                fun iconBtn(res: Int, enabled: Boolean, desc: Int, tint: Int, act: () -> Unit) = ImageView(context).apply {
                    setImageResource(res)
                    setPadding(dp(9), dp(9), dp(9), dp(9))
                    imageTintList = ColorStateList.valueOf(tint)
                    alpha = if (enabled) 1f else 0.25f
                    contentDescription = context.getString(desc)
                    if (enabled) { isClickable = true; foreground = MenuSheets.roundedRipple(context, 20); setOnClickListener { act() } }
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                }
                list.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(6), dp(6), dp(6))
                    addView(badge(t, 36))
                    addView(TextView(context).apply {
                        text = context.getString(t.label)
                        textSize = 15f
                        setTextColor(on)
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(dp(14), 0, dp(4), 0)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    addView(iconBtn(R.drawable.ic_arrow_up, i > 0, R.string.files_tab_move_up, onSoft) {
                        chosen.add(i - 1, chosen.removeAt(i)); commit()
                    })
                    addView(iconBtn(R.drawable.ic_arrow_down, i < chosen.size - 1, R.string.files_tab_move_down, onSoft) {
                        chosen.add(i + 1, chosen.removeAt(i)); commit()
                    })
                    addView(iconBtn(R.drawable.ic_close, true, R.string.ht_remove, 0xFFEF4444.toInt()) {
                        chosen.removeAt(i); commit()
                    })
                })
            }
            col.addView(list)

            // ---- everything else, by group: tap to add ----
            val rest = HomeTools.catalog.filter { it.id !in chosen }
            if (rest.isNotEmpty()) col.addView(header(context.getString(R.string.ht_add_more)).apply {
                setTextColor(accent); setPadding(dp(6), dp(22), dp(6), dp(0))
            })
            for ((g, title) in HomeTools.GROUPS.withIndex()) {
                val tools = rest.filter { it.group == g }
                if (tools.isEmpty()) continue
                col.addView(header(context.getString(title)))
                tools.chunked(4).forEach { rowTools ->
                    val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    for (k in 0 until 4) {
                        val t = rowTools.getOrNull(k)
                        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (k > 0) marginStart = dp(8) }
                        if (t == null) { row.addView(View(context), lp); continue }
                        row.addView(LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER_HORIZONTAL
                            setPadding(dp(4), dp(12), dp(4), dp(10))
                            background = GradientDrawable().apply { setColor(card); cornerRadius = dp(18).toFloat() }
                            foreground = MenuSheets.roundedRipple(context, 18)
                            isClickable = true
                            contentDescription = context.getString(R.string.ht_add_fmt, context.getString(t.label))
                            setOnClickListener { chosen.add(t.id); commit() }
                            addView(FrameLayout(context).apply {
                                addView(badge(t, 40).apply { layoutParams = FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER) })
                                // the small «+» says what a tap does
                                addView(TextView(context).apply {
                                    text = "+"
                                    textSize = 12f
                                    typeface = Typeface.DEFAULT_BOLD
                                    gravity = Gravity.CENTER
                                    setTextColor(Color.WHITE)
                                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accent); setStroke(dp(2), card) }
                                }, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.END or Gravity.TOP))
                            }, LinearLayout.LayoutParams(dp(48), dp(46)))
                            addView(TextView(context).apply {
                                text = context.getString(t.label)
                                textSize = 11.5f
                                gravity = Gravity.CENTER
                                maxLines = 2
                                ellipsize = android.text.TextUtils.TruncateAt.END
                                setTextColor(on)
                                setPadding(0, dp(6), 0, 0)
                            })
                        }, lp)
                    }
                    col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { bottomMargin = dp(8) })
                }
            }
        }
        render()

        d.setContentView(root)
        d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        d.window?.let { w ->
            try {
                w.navigationBarColor = sheetBg
                if (android.os.Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
                androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
                    .isAppearanceLightNavigationBars = !ThemePalette.isDarkColor(sheetBg)
            } catch (_: Throwable) {}
        }
        d.show()
    }
}
