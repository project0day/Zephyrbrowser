package com.zephyr.browser.settings

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.zephyr.browser.ui.ZDialogBuilder
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.ThemePalette
import com.zephyr.browser.panels.PanelUi

/**
 * v1.9.22 (user: «сделай возможность свои темы создавать, и красивее — а то
 * все по три в ряд на всю страницу»).
 *
 * The theme picker: three horizontal rows of phone-shaped previews — «Мои
 * темы» (with a «+» card that opens the editor), light and dark built-in
 * themes. Tapping a card applies it; holding a user theme edits it.
 */
class ThemeGallery(
    private val ctx: Context,
    private val act: SettingsActivity,
) {
    private val builtIn = ThemePalette.builtIns

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
    private fun str(id: Int) = ctx.getString(id)

    fun build(): LinearLayout {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val selectedId = Prefs.themeSnapshot(ctx)
        val activeCustom = ThemePalette.activeId(ctx)

        // ---- my themes ----
        val mine = ArrayList<View>()
        mine += createCard()
        for (t in ThemePalette.all(ctx)) {
            mine += card(t.name, t.background, t.toolbar, t.field, t.accent, t.id == activeCustom,
                onClick = { ThemePalette.activate(ctx, t.id); reopen() },
                onLongClick = { editor(t) })
        }
        col.addView(groupTitle(str(R.string.theme_group_mine)))
        col.addView(strip(mine))
        if (ThemePalette.all(ctx).isNotEmpty()) col.addView(hint(str(R.string.theme_edit_hint)))

        // ---- built-in: light, then dark ----
        for ((titleRes, dark) in listOf(R.string.theme_group_light to false, R.string.theme_group_dark to true)) {
            val cards = builtIn.filter { ThemePalette.isDarkColor(it.bg) == dark }.map { b ->
                card(str(b.nameRes), b.bg, b.bar, b.bar, b.accent, b.id == selectedId,
                    onClick = { Prefs.setTheme(b.id); reopen() }, onLongClick = null)
            }
            col.addView(groupTitle(str(titleRes)))
            col.addView(strip(cards))
        }
        return col
    }

    /** Applies a theme: the activity is recreated on the same screen. */
    private fun reopen() {
        SettingsActivity.recreateScreen = "appearance"
        act.recreate()
    }

    private fun groupTitle(t: String) = TextView(ctx).apply {
        text = t
        textSize = 13f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
        setPadding(dp(8), dp(10), dp(8), dp(4))
    }

    private fun hint(t: String) = TextView(ctx).apply {
        text = t
        textSize = 11.5f
        setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
        setPadding(dp(8), 0, dp(8), dp(2))
    }

    private fun strip(cards: List<View>) = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        setPadding(dp(4), 0, dp(4), 0)
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            cards.forEach { addView(it) }
        })
    }

    /** A phone-shaped preview: bar with the address field, page tiles, accent button. */
    private fun mock(bg: Int, bar: Int, field: Int, accent: Int, selected: Boolean): FrameLayout {
        val onBg = if (ThemePalette.isDarkColor(bg)) 0x1FFFFFFF else 0x14000000
        return FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(bg)
                setStroke(dp(if (selected) 3 else 1),
                    if (selected) Prefs.accentOrDefault(accent) else onBg or 0x10000000)
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(150))
            // bar
            addView(View(ctx).apply { setBackgroundColor(bar) },
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(34), Gravity.TOP))
            // address field
            addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(if (field == bar) ThemePalette.shade(bar, 0.12f) else field)
                }
            }, FrameLayout.LayoutParams(dp(64), dp(14), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(12) })
            // page tiles
            for (r in 0..1) for (c in 0..2) addView(View(ctx).apply {
                background = GradientDrawable().apply { cornerRadius = dp(5).toFloat(); setColor(onBg) }
            }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.START).apply {
                leftMargin = dp(10 + c * 27); topMargin = dp(50 + r * 28)
            })
            // text lines
            for (i in 0..1) addView(View(ctx).apply {
                background = GradientDrawable().apply { cornerRadius = dp(3).toFloat(); setColor(onBg) }
            }, FrameLayout.LayoutParams(dp(if (i == 0) 70 else 48), dp(6), Gravity.TOP or Gravity.START).apply {
                leftMargin = dp(10); topMargin = dp(110 + i * 11)
            })
            // accent button
            addView(View(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accent) }
            }, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(8); bottomMargin = dp(8)
            })
            if (selected) addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_check)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Prefs.accentOrDefault(accent)) }
                setPadding(dp(3), dp(3), dp(3), dp(3))
                imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            }, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP or Gravity.END).apply {
                rightMargin = dp(6); topMargin = dp(40)
            })
        }
    }

    private fun card(name: String, bg: Int, bar: Int, field: Int, accent: Int, selected: Boolean,
                     onClick: () -> Unit, onLongClick: (() -> Unit)?): View =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(5), dp(4), dp(5), dp(6))
            addView(mock(bg, bar, field, accent, selected))
            addView(TextView(ctx).apply {
                text = name
                textSize = 11.5f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                maxWidth = dp(96)
                gravity = Gravity.CENTER
                setPadding(0, dp(5), 0, 0)
                setTextColor(SettingsUi.themedColor(ctx, if (selected) R.attr.colorPrimary else R.attr.colorOnSurface))
            })
            isClickable = true
            foreground = SettingsUi.ripple(ctx)
            setOnClickListener { onClick() }
            if (onLongClick != null) setOnLongClickListener { onLongClick(); true }
        }

    /** The «+» card: a new theme starting from the colors in use now. */
    private fun createCard(): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(5), dp(4), dp(5), dp(6))
        addView(FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0x00000000)
                setStroke(dp(2), SettingsUi.themedColor(ctx, R.attr.colorOutline), dp(6).toFloat(), dp(5).toFloat())
            }
            layoutParams = LinearLayout.LayoutParams(dp(96), dp(150))
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_add)
                imageTintList = android.content.res.ColorStateList.valueOf(SettingsUi.themedColor(ctx, R.attr.colorPrimary))
            }, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
        })
        addView(TextView(ctx).apply {
            text = str(R.string.theme_create)
            textSize = 11.5f
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, 0)
            setTextColor(SettingsUi.themedColor(ctx, R.attr.colorPrimary))
        })
        isClickable = true
        foreground = SettingsUi.ripple(ctx)
        setOnClickListener { editor(null) }
    }

    // ---------------- editor ----------------

    /** Create ([existing] == null) or edit a user theme, with a live preview. */
    private fun editor(existing: ThemePalette.CustomTheme?) {
        val start = existing ?: ThemePalette.CustomTheme(
            id = System.currentTimeMillis(),
            name = str(R.string.theme_my_default_name) + " " + (ThemePalette.all(ctx).size + 1),
            background = ThemePalette.color(ctx, R.attr.zBackground, Color.WHITE),
            toolbar = ThemePalette.color(ctx, R.attr.zToolbar, Color.WHITE),
            field = ThemePalette.color(ctx, R.attr.zOmniboxFill, 0xFFF1F3F4.toInt()),
            accent = Prefs.accentOrDefault(SettingsUi.themedColor(ctx, R.attr.colorPrimary)))
        var t = start

        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val previewHost = FrameLayout(ctx)
        wrap.addView(previewHost, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(10)
        })
        fun renderPreview() {
            previewHost.removeAllViews()
            previewHost.addView(mock(t.background, t.toolbar, t.field, t.accent, false))
        }
        val nameField = PanelUi.dialogField(ctx, str(R.string.theme_name_hint), t.name)
        wrap.addView(PanelUi.fieldWrap(nameField))

        fun colorRow(labelRes: Int, get: () -> Int, set: (Int) -> Unit): View {
            val swatch = View(ctx)
            fun paint() {
                swatch.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(get())
                    setStroke(dp(1), 0x33888888)
                }
            }
            paint()
            return LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(10), dp(2), dp(10))
                addView(TextView(ctx).apply {
                    text = str(labelRes)
                    textSize = 15f
                    setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(swatch, LinearLayout.LayoutParams(dp(30), dp(30)))
                isClickable = true
                foreground = SettingsUi.ripple(ctx)
                setOnClickListener {
                    pickColor(str(labelRes), get()) { c -> set(c); paint(); renderPreview() }
                }
            }
        }
        wrap.addView(colorRow(R.string.theme_c_bg, { t.background }) { t = t.copy(background = it) })
        wrap.addView(colorRow(R.string.theme_c_bar, { t.toolbar }) { t = t.copy(toolbar = it) })
        wrap.addView(colorRow(R.string.theme_c_field, { t.field }) { t = t.copy(field = it) })
        wrap.addView(colorRow(R.string.theme_c_accent, { t.accent }) { t = t.copy(accent = it) })
        renderPreview()

        val b = ZDialogBuilder(ctx)
            .setTitle(if (existing == null) R.string.theme_editor_title else R.string.theme_edit_title)
            .setView(android.widget.ScrollView(ctx).apply { addView(wrap) })
            .setPositiveButton(R.string.save) { _, _ ->
                val name = nameField.text.toString().trim().ifEmpty { t.name }
                val saved = t.copy(name = name)
                ThemePalette.save(ctx, saved)
                ThemePalette.activate(ctx, saved.id)
                reopen()
            }
            .setNegativeButton(R.string.cancel, null)
        if (existing != null) b.setNeutralButton(R.string.theme_delete) { _, _ ->
            ThemePalette.delete(ctx, existing.id)
            reopen()
        }
        b.show()
    }

    /** Swatches from light to dark plus a HEX field. */
    private fun pickColor(title: String, current: Int, onPick: (Int) -> Unit) {
        // v1.9.23: the shared palette / spectrum / HEX sheet (switch: «Новый выбор цвета»)
        if (com.zephyr.browser.Prefs.colorSheet) {
            com.zephyr.browser.ui.ColorPickerSheet.show(ctx, title, current) { picked -> picked?.let(onPick) }
            return
        }
        val presets = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFFF5F5F7.toInt(), 0xFFFDF6EC.toInt(), 0xFFF0F7F2.toInt(), 0xFFEFF4FF.toInt(), 0xFFFFF0F5.toInt(),
            0xFFE0E0E0.toInt(), 0xFFFFD8A8.toInt(), 0xFFB8F2C9.toInt(), 0xFFBFD7FF.toInt(), 0xFFFFC9DE.toInt(), 0xFFE3D5FF.toInt(),
            0xFF1A73E8.toInt(), 0xFF0E9F6E.toInt(), 0xFFD97706.toInt(), 0xFFDC2626.toInt(), 0xFFE11D48.toInt(), 0xFF7C3AED.toInt(),
            0xFF14B8A6.toInt(), 0xFF0891B2.toInt(), 0xFFEA580C.toInt(), 0xFFA78BFA.toInt(), 0xFF00E5FF.toInt(), 0xFFFF69B4.toInt(),
            0xFF2E3338.toInt(), 0xFF26302A.toInt(), 0xFF1F3436.toInt(), 0xFF2C2143.toInt(), 0xFF3A1D24.toInt(), 0xFF2E221F.toInt(),
            0xFF000000.toInt(), 0xFF121212.toInt(), 0xFF1C1F22.toInt(), 0xFF101318.toInt(), 0xFF0B1620.toInt(), 0xFF171226.toInt())
        var pending = current
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val hex = PanelUi.dialogField(ctx, "#RRGGBB", "#%06X".format(0xFFFFFF and current))
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val rings = ArrayList<GradientDrawable>()
        fun mark() {
            val ring = SettingsUi.themedColor(ctx, R.attr.colorOnSurface)
            presets.forEachIndexed { i, c -> rings[i].setStroke(dp(if (c == pending) 3 else 1), if (c == pending) ring else 0x33888888) }
        }
        var row: LinearLayout? = null
        presets.forEachIndexed { i, c ->
            if (i % 6 == 0) { row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }; grid.addView(row) }
            val d = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }
            rings += d
            row?.addView(FrameLayout(ctx).apply {
                isClickable = true
                setOnClickListener { pending = c; hex.setText("#%06X".format(0xFFFFFF and c)); mark() }
                addView(View(ctx).apply { background = d }, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
        }
        mark()
        wrap.addView(grid)
        wrap.addView(PanelUi.fieldWrap(hex))
        ZDialogBuilder(ctx)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val typed = hex.text.toString().trim().removePrefix("#")
                val parsed = if (typed.length == 6) try { Color.parseColor("#$typed") } catch (_: Exception) { null } else null
                onPick(parsed ?: pending)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
