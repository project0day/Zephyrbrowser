package com.zephyr.browser.settings

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.zephyr.browser.HomeStyle
import com.zephyr.browser.HomeTools
import com.zephyr.browser.HomeToolsEditor
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.panels.PanelUi
import com.zephyr.browser.HomePhotos
import com.zephyr.browser.ui.HomeBackground
import com.zephyr.browser.ui.HomeStyleKit
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Home screen settings. The main screen shows a live preview of the home
 * screen and the three choices people make most (style, background color,
 * shortcuts per row); everything else sits in four sub-screens.
 */
class HomePrefsFragment : PrefsScreen() {

    companion object {
        const val BACKGROUND = "bg"
        const val TILES = "tiles"
        const val SECTIONS = "sections"
        const val WEATHER = "weather"

        fun of(section: String?) = HomePrefsFragment().withSection(section)

        private const val COLUMNS_MIN = 4
        private const val COLUMNS_MAX = 6

        /** The style chips, three per row; the custom page gets a row of its own. */
        private val STYLE_ROWS = HomeStyle.PICKABLE.toList().chunked(3) + listOf(listOf(HomeStyle.CUSTOM))

        private fun styleName(style: Int): Int = when (style) {
            HomeStyle.PULT -> R.string.home_style_pult
            HomeStyle.ZEN -> R.string.home_style_zen
            HomeStyle.HUB -> R.string.home_style_hub
            HomeStyle.FOCUS -> R.string.home_style_focus
            HomeStyle.TILES -> R.string.home_style_tiles
            HomeStyle.PHOTO -> R.string.home_style_photo
            HomeStyle.AURORA -> R.string.home_variant_hub
            HomeStyle.MINIMAL -> R.string.home_variant_minimal
            HomeStyle.CLOCK -> R.string.home_variant_clock
            HomeStyle.SITES -> R.string.home_variant_sites
            HomeStyle.CUSTOM -> R.string.home_variant_custom
            else -> R.string.home_variant_standard
        }

        private fun luminance(c: Int): Float =
            0.299f * ((c shr 16 and 0xFF) / 255f) + 0.587f * ((c shr 8 and 0xFF) / 255f) + 0.114f * ((c and 0xFF) / 255f)
    }

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Which background kind the Background screen shows; follows the applied one until the user switches. */
    private var bgTab: Int = -1

    override fun title(ctx: Context): String = ctx.getString(when (section) {
        BACKGROUND -> R.string.sx_bg_color
        TILES -> R.string.sx_tiles
        SECTIONS -> R.string.sx_sections
        WEATHER -> R.string.sx_weather
        else -> R.string.set_home_screen
    })

    override fun build(ctx: Context, col: LinearLayout) = when (section) {
        BACKGROUND -> background(ctx, col)
        TILES -> tiles(ctx, col)
        SECTIONS -> sections(ctx, col)
        WEATHER -> weather(ctx, col)
        else -> hub(ctx, col)
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        // back from a sub-screen that may have changed what the preview shows
        if (!hidden && section == null) rebuild()
    }

    // ---------------------------------------------------------------- main screen

    private fun hub(ctx: Context, col: LinearLayout) {
        val card = SettingsUi.groupCard(ctx).apply { setPadding(ctx.dp(16), ctx.dp(16), ctx.dp(16), ctx.dp(18)) }
        card.addView(phonePreview(ctx))
        card.addView(caption(ctx, getString(R.string.sx_preview_hint)).apply {
            gravity = Gravity.CENTER
            setPadding(0, ctx.dp(10), 0, 0)
        })

        card.addView(label(ctx, R.string.sx_style))
        card.addView(styleChips(ctx))

        card.addView(label(ctx, R.string.sx_bg_color))
        card.addView(colorRow(ctx))
        col.addView(card)
        slideshow(ctx, col)

        col.addView(header(ctx, R.string.sx_content))
        col.addView(columnsRow(ctx))
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_search, getString(R.string.set_home_search_bar),
            getString(R.string.set_home_search_bar_sum), Prefs.homeSearchBar) {
            Prefs.setHomeSearchBar(it)
            rebuild()
        })
        col.addView(navRow(ctx, R.drawable.ic_image, R.string.sx_bg_color, R.string.sx_sum_bg, "home.$BACKGROUND"))
        col.addView(navRow(ctx, R.drawable.ic_widgets, R.string.sx_tiles, R.string.sx_sum_tiles, "home.$TILES"))
        col.addView(navRow(ctx, R.drawable.ic_bookmark, R.string.sx_sections, R.string.sx_sum_sections, "home.$SECTIONS"))
        col.addView(navRow(ctx, R.drawable.ic_globe, R.string.sx_weather, R.string.sx_sum_weather, "home.$WEATHER"))
    }

    /** A small phone showing the applied background, the chosen style and the shortcut grid. */
    private fun phonePreview(ctx: Context): View {
        val onSurface = SettingsUi.themedColor(ctx, R.attr.colorOnSurface)
        val style = HomeStyle.migrate(Prefs.homeVariant)
        val photo = Prefs.wallpaperUri.isNotEmpty()
        val scene = style == HomeStyle.PHOTO && !photo
        val base = when {
            photo || scene -> 0xFF4A5160.toInt()
            Prefs.homeBgColor != 0 -> Prefs.homeBgColor
            else -> SettingsUi.themedColor(ctx, R.attr.zBackground, 0xFFFFFFFF.toInt())
        }
        val ink = if (!photo && luminance(base) > 0.6f) 0xFF1B1A22.toInt() else 0xFFFFFFFF.toInt()
        val tile = (ink and 0x00FFFFFF) or 0x2E000000
        val pill = if (ink == 0xFFFFFFFF.toInt()) 0xEBFFFFFF.toInt() else 0xFFFFFFFF.toInt()

        val screen = FrameLayout(ctx).apply {
            background = (if (scene) HomeStyleKit.defaultScene() else if (!photo) HomeBackground.drawable(ctx.dp(20).toFloat()) else null)
                ?: GradientDrawable().apply { cornerRadius = ctx.dp(20).toFloat(); setColor(base) }
            clipToOutline = true
        }
        if (photo) {
            val img = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            screen.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            loadWallpaper(ctx, img)
        }
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(14), ctx.dp(24), ctx.dp(14), ctx.dp(12))
        }
        screen.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        fun block(color: Int, h: Int, radius: Int, top: Int = 0) = View(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = ctx.dp(radius).toFloat(); setColor(color) }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(h)).apply { topMargin = ctx.dp(top) }
        }
        fun text(s: String, size: Float, top: Int = 0) = TextView(ctx).apply {
            text = s; textSize = size; typeface = Typeface.DEFAULT_BOLD; setTextColor(ink); gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.dp(top) }
        }
        fun searchPill(top: Int) {
            if (!Prefs.homeSearchBar) return
            content.addView(TextView(ctx).apply {
                text = getString(R.string.sx_search_field)
                textSize = 9f
                maxLines = 1
                setTextColor(0xFF62606E.toInt())
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp(10), 0, ctx.dp(10), 0)
                background = GradientDrawable().apply { cornerRadius = ctx.dp(12).toFloat(); setColor(pill) }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(24)).apply { topMargin = ctx.dp(top) }
            })
        }
        fun grid(rows: Int, top: Int, cols: Int = Prefs.homeGridColumns.coerceIn(COLUMNS_MIN, COLUMNS_MAX),
                 height: Int = 22, radius: Int = 7, color: (Int) -> Int = { tile }) {
            for (r in 0 until rows) content.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = ctx.dp(if (r == 0) top else 7) }
                for (c in 0 until cols) addView(View(ctx).apply {
                    background = GradientDrawable().apply { cornerRadius = ctx.dp(radius).toFloat(); setColor(color(r * cols + c)) }
                    layoutParams = LinearLayout.LayoutParams(0, ctx.dp(height), 1f).apply { if (c > 0) marginStart = ctx.dp(7) }
                })
            })
        }
        when (style) {
            HomeStyle.FOCUS -> {
                content.gravity = Gravity.CENTER_VERTICAL
                content.addView(text("20:15", 30f).apply { typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) })
                searchPill(14)
                grid(2, 12, cols = 2, height = 16, radius = 8)
            }
            HomeStyle.TILES -> {
                content.addView(text(getString(R.string.home_my_sites), 12f).apply { gravity = Gravity.START })
                searchPill(8)
                grid(3, 10, cols = 3, height = 34, radius = 8) { HomeStyleKit.hueFor("site$it") }
            }
            HomeStyle.PHOTO -> {
                content.addView(text("20:15", 26f).apply {
                    gravity = Gravity.START
                    typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                    setTextColor(0xFFFFFFFF.toInt())
                })
                content.addView(View(ctx), LinearLayout.LayoutParams(1, 0, 1f))
                grid(1, 0, cols = 5, height = 18, radius = 9) { HomeStyleKit.GLASS_FILL or 0x30000000 }
                searchPill(10)
            }
            HomeStyle.PULT -> {
                for (rows in intArrayOf(2, 2)) {
                    content.addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
                        background = GradientDrawable().apply { cornerRadius = ctx.dp(10).toFloat(); setColor(tile) }
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (content.childCount > 0) topMargin = ctx.dp(8) }
                        for (r in 0 until rows) addView(LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (r > 0) topMargin = ctx.dp(6) }
                            for (c in 0 until 4) addView(FrameLayout(ctx).apply {
                                addView(View(ctx).apply {
                                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(tile) }
                                }, FrameLayout.LayoutParams(ctx.dp(18), ctx.dp(18), Gravity.CENTER))
                            }, LinearLayout.LayoutParams(0, ctx.dp(20), 1f))
                        })
                    })
                }
                content.addView(block(tile, 34, 10, 8))
            }
            HomeStyle.ZEN -> {
                content.addView(View(ctx), LinearLayout.LayoutParams(1, 0, 1f))
                content.addView(text("20:15", 32f).apply { typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL) })
                content.addView(View(ctx), LinearLayout.LayoutParams(1, 0, 1f))
                grid(1, 0, cols = 4, height = 22, radius = 11)
                searchPill(10)
            }
            HomeStyle.HUB -> { content.addView(text("Zephyr", 13f).apply { gravity = Gravity.START }); searchPill(8); grid(2, 12); content.addView(block(tile, 30, 9, 12)) }
            HomeStyle.MINIMAL -> { content.gravity = Gravity.CENTER_VERTICAL; content.addView(text("Zephyr", 17f)); searchPill(12) }
            HomeStyle.CLOCK -> { content.gravity = Gravity.CENTER_VERTICAL; content.addView(text("12:34", 30f)); searchPill(14) }
            HomeStyle.SITES -> { content.addView(text("Zephyr", 14f)); grid(4, 14) }
            HomeStyle.CUSTOM -> { content.addView(block(tile, 8, 3)); for (w in 0 until 4) content.addView(block(tile, 6, 3, 8)) }
            HomeStyle.AURORA -> { searchPill(0); content.addView(block(tile, 36, 10, 12)); grid(2, 12) }
            else -> { content.addView(text("Zephyr", 15f)); searchPill(10); grid(2, 14); content.addView(block(tile, 30, 9, 14)) }
        }

        return FrameLayout(ctx).apply {
            addView(screen, FrameLayout.LayoutParams(ctx.dp(176), ctx.dp(270), Gravity.CENTER).apply { setMargins(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(5)) })
            foreground = GradientDrawable().apply {
                cornerRadius = ctx.dp(24).toFloat()
                setStroke(ctx.dp(5), onSurface)
            }
            layoutParams = LinearLayout.LayoutParams(ctx.dp(186), ctx.dp(280)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
    }

    /** The home styles as chips, three per row; the selected one is filled with the accent. */
    private fun styleChips(ctx: Context): View {
        val accent = SettingsUi.accent(ctx)
        val onSurface = SettingsUi.themedColor(ctx, R.attr.colorOnSurface)
        val outline = SettingsUi.themedColor(ctx, R.attr.colorOutlineVariant, 0xFFE4E2EC.toInt())
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val current = HomeStyle.migrate(Prefs.homeVariant)
        STYLE_ROWS.forEachIndexed { r, row ->
            grid.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                // baseline alignment would push a chip down when its text is laid out differently
                isBaselineAligned = false
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { if (r > 0) topMargin = ctx.dp(8) }
                row.forEachIndexed { c, v ->
                    val on = current == v
                    addView(TextView(ctx).apply {
                        text = getString(styleName(v))
                        textSize = 13f
                        typeface = Typeface.DEFAULT_BOLD
                        gravity = Gravity.CENTER
                        maxLines = 1
                        // one line in every chip: long names shrink instead of wrapping
                        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                            this, 9, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
                        setPadding(ctx.dp(8), 0, ctx.dp(8), 0)
                        setTextColor(if (on) accent else onSurface)
                        background = GradientDrawable().apply {
                            cornerRadius = ctx.dp(14).toFloat()
                            setColor(if (on) (accent and 0x00FFFFFF) or 0x24000000 else 0)
                            setStroke(ctx.dp(if (on) 2 else 1), if (on) accent else outline)
                        }
                        foreground = SettingsUi.ripple(ctx)
                        isClickable = true
                        contentDescription = text
                        isSelected = on
                        setOnClickListener {
                            if (v == HomeStyle.CUSTOM) customPageDialog(ctx)
                            else { Prefs.setHomeVariant(v); rebuild() }
                        }
                        layoutParams = LinearLayout.LayoutParams(0, ctx.dp(46), 1f)
                            .apply { if (c > 0) marginStart = ctx.dp(8) }
                    })
                }
            })
        }
        return grid
    }

    /** Seven quick colors and a "+" that opens every background option. */
    private fun colorRow(ctx: Context): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val quick = intArrayOf(
            HomeBackground.COLORS[0], HomeBackground.COLORS[3], HomeBackground.COLORS[12], HomeBackground.COLORS[10],
            HomeBackground.COLORS[13], HomeBackground.COLORS[6], HomeBackground.COLORS[9])
        for (c in quick) {
            row.addView(swatch(ctx, plainDrawable(c), selected = isPlain(c), checkOn = c, size = 36, label = hex(c)) {
                HomeBackground.setPlain(c); rebuild()
            }, weighted())
        }
        val more = FrameLayout(ctx).apply {
            contentDescription = getString(R.string.sx_all_bg)
            isClickable = true
            setOnClickListener { settings?.openScreen("home.$BACKGROUND") }
            addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setStroke(ctx.dp(1).coerceAtLeast(2), SettingsUi.themedColor(ctx, R.attr.colorOutline), ctx.dp(4).toFloat(), ctx.dp(3).toFloat())
                }
                foreground = SettingsUi.ripple(ctx)
            }, FrameLayout.LayoutParams(ctx.dp(36), ctx.dp(36), Gravity.CENTER))
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_add)
                imageTintList = ColorStateList.valueOf(SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
            }, FrameLayout.LayoutParams(ctx.dp(18), ctx.dp(18), Gravity.CENTER))
        }
        row.addView(more, weighted())
        return row
    }

    /** "Shortcuts per row" with − / + buttons. */
    private fun columnsRow(ctx: Context): View {
        val row = SettingsUi.clickRowSummary(ctx, R.drawable.ic_grid, getString(R.string.sx_columns), getString(R.string.sx_sum_columns)) {}
        row.isClickable = false
        row.foreground = null
        // the chevron goes; the stepper takes its place
        row.removeViewAt(row.childCount - 1)
        val cols = Prefs.homeGridColumns.coerceIn(COLUMNS_MIN, COLUMNS_MAX)
        fun step(icon: Int, desc: Int, enabled: Boolean, to: Int) = ImageView(ctx).apply {
            setImageResource(icon)
            contentDescription = getString(desc)
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.35f
            imageTintList = ColorStateList.valueOf(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
            setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(12).toFloat()
                setColor(SettingsUi.themedColor(ctx, R.attr.colorSurface, 0xFFFFFFFF.toInt()))
            }
            foreground = SettingsUi.ripple(ctx)
            setOnClickListener { Prefs.setHomeGridColumns(to); rebuild() }
            layoutParams = LinearLayout.LayoutParams(ctx.dp(40), ctx.dp(40))
        }
        row.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(3), ctx.dp(3), ctx.dp(3), ctx.dp(3))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(15).toFloat()
                setColor(SettingsUi.themedColor(ctx, R.attr.colorSurfaceVariant))
            }
            addView(step(R.drawable.ic_remove, R.string.sx_fewer, cols > COLUMNS_MIN, cols - 1))
            addView(TextView(ctx).apply {
                text = cols.toString()
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
                layoutParams = LinearLayout.LayoutParams(ctx.dp(28), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            addView(step(R.drawable.ic_add, R.string.sx_more, cols < COLUMNS_MAX, cols + 1))
        })
        return row
    }

    // ---------------------------------------------------------------- background

    private fun background(ctx: Context, col: LinearLayout) {
        if (bgTab < 0) bgTab = when {
            Prefs.wallpaperUri.isNotEmpty() -> 2
            HomeBackground.isGradient -> 1
            else -> 0
        }
        col.addView(backgroundBanner(ctx))
        col.addView(segmented(ctx, intArrayOf(R.string.sx_tab_color, R.string.sx_tab_gradient, R.string.sx_tab_photo), bgTab) {
            bgTab = it; rebuild()
        })
        when (bgTab) {
            1 -> {
                col.addView(swatchGrid(ctx, HomeBackground.PRESETS.map { (a, b) ->
                    Swatch(GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(a, b)), isGradient(a, b), a, hex(a) + " → " + hex(b)) {
                        HomeBackground.setGradient(a, b); rebuild()
                    }
                }))
                col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_palette, getString(R.string.bg_gradient_second),
                    if (HomeBackground.isGradient) hex(Prefs.homeBgColor2) else getString(R.string.bg_gradient_off)) {
                    hexDialog(ctx, second = true)
                })
                if (HomeBackground.isGradient) {
                    col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_swap_vert, getString(R.string.bg_gradient_dir),
                        HomeBackground.DIRECTION_LABELS.map { getString(it) }.toTypedArray(),
                        Prefs.homeBgAngle.coerceIn(0, 3)) { Prefs.setHomeBgAngle(it); rebuild() })
                }
            }
            2 -> {
                col.addView(photoPicker(ctx))
                col.addView(SettingsUi.note(ctx, R.string.sx_photo_hint))
                slideshow(ctx, col)
            }
            else -> {
                col.addView(swatchGrid(ctx, HomeBackground.COLORS.map { c ->
                    Swatch(plainDrawable(c), isPlain(c), c, hex(c)) { HomeBackground.setPlain(c); rebuild() }
                }))
                col.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_palette, getString(R.string.sx_custom_color),
                    getString(R.string.sx_sum_custom_color)) { hexDialog(ctx, second = false) })
            }
        }
        val auroraNames = resources.getStringArray(R.array.aurora_styles)
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.aurora_style)))
        col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_palette, getString(R.string.aurora_style),
            auroraNames, Prefs.auroraStyle) { Prefs.setAuroraStyle(it) })

        col.addView(TextView(ctx).apply {
            text = getString(R.string.sx_reset_bg)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(0xFFD93025.toInt())
            minHeight = ctx.dp(48)
            foreground = SettingsUi.ripple(ctx)
            isClickable = true
            setOnClickListener {
                Prefs.setWallpaper("")
                Prefs.setHomeBgColor(0)
                Prefs.setHomeBgColor2(0)
                bgTab = 0
                rebuild()
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(ctx.dp(12), ctx.dp(6), ctx.dp(12), 0) }
        })
    }

    /** Wide preview of the applied background with its name. */
    private fun backgroundBanner(ctx: Context): View {
        val photo = Prefs.wallpaperUri.isNotEmpty()
        val frame = FrameLayout(ctx).apply {
            background = (if (!photo) HomeBackground.drawable(ctx.dp(22).toFloat()) else null)
                ?: GradientDrawable().apply {
                    cornerRadius = ctx.dp(22).toFloat()
                    setColor(SettingsUi.themedColor(ctx, R.attr.zBackground, 0xFFFFFFFF.toInt()))
                    setStroke(ctx.dp(1), SettingsUi.themedColor(ctx, R.attr.colorOutlineVariant, 0x22000000))
                }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(140))
                .apply { setMargins(ctx.dp(12), ctx.dp(4), ctx.dp(12), ctx.dp(14)) }
        }
        if (photo) {
            val img = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            frame.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            loadWallpaper(ctx, img)
        }
        frame.addView(TextView(ctx).apply {
            text = when {
                photo -> getString(R.string.bg_photo_set)
                Prefs.homeBgColor != 0 -> HomeBackground.label()
                else -> getString(R.string.bg_default)
            }
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF1B1A22.toInt())
            setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
            background = GradientDrawable().apply { cornerRadius = ctx.dp(12).toFloat(); setColor(0xEBFFFFFF.toInt()) }
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START).apply { setMargins(ctx.dp(14), 0, 0, ctx.dp(14)) })
        return frame
    }

    /** A segmented control: equal pills on a tinted track, the selected one raised. */
    private fun segmented(ctx: Context, labels: IntArray, selected: Int, onPick: (Int) -> Unit): View =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dp(4), ctx.dp(4), ctx.dp(4), ctx.dp(4))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(16).toFloat()
                setColor(SettingsUi.themedColor(ctx, R.attr.colorSurfaceVariant))
            }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(ctx.dp(12), 0, ctx.dp(12), ctx.dp(14)) }
            labels.forEachIndexed { i, res ->
                val on = i == selected
                addView(TextView(ctx).apply {
                    text = getString(res)
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(SettingsUi.themedColor(ctx, if (on) R.attr.colorOnSurface else R.attr.colorOnSurfaceVariant))
                    background = if (on) GradientDrawable().apply {
                        cornerRadius = ctx.dp(12).toFloat()
                        setColor(SettingsUi.themedColor(ctx, R.attr.colorSurface, 0xFFFFFFFF.toInt()))
                    } else null
                    elevation = if (on) ctx.dp(1).toFloat() else 0f
                    isSelected = on
                    isClickable = true
                    foreground = SettingsUi.ripple(ctx)
                    setOnClickListener { if (!on) onPick(i) }
                    layoutParams = LinearLayout.LayoutParams(0, ctx.dp(40), 1f)
                })
            }
        }

    private class Swatch(val fill: Drawable, val selected: Boolean, val checkOn: Int, val label: String, val onPick: () -> Unit)

    /** Five swatches per row in a card. */
    private fun swatchGrid(ctx: Context, items: List<Swatch>): View {
        val card = SettingsUi.groupCard(ctx).apply { setPadding(ctx.dp(12), ctx.dp(14), ctx.dp(12), ctx.dp(14)) }
        items.chunked(5).forEachIndexed { r, chunk ->
            card.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    .apply { if (r > 0) topMargin = ctx.dp(12) }
                for (s in chunk) addView(swatch(ctx, s.fill, s.selected, s.checkOn, 50, s.label, s.onPick), weighted())
                repeat(5 - chunk.size) { addView(View(ctx), weighted()) }
            })
        }
        return card
    }

    /** A round color with a check in a white disc when [selected]; ring around it too. */
    private fun swatch(ctx: Context, fill: Drawable, selected: Boolean, checkOn: Int, size: Int, label: String, onPick: () -> Unit): View {
        val accent = SettingsUi.accent(ctx)
        return FrameLayout(ctx).apply {
            contentDescription = label
            isSelected = selected
            isClickable = true
            setOnClickListener { onPick() }
            val ring = ctx.dp(size + 8)
            if (selected) addView(View(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(ctx.dp(2), accent) }
            }, FrameLayout.LayoutParams(ring, ring, Gravity.CENTER))
            addView(View(ctx).apply {
                background = (fill.mutate() as? GradientDrawable)?.apply {
                    shape = GradientDrawable.OVAL
                    // a hairline keeps white and near-white visible on a white card
                    if (luminance(checkOn) > 0.85f) setStroke(ctx.dp(1), 0x33000000)
                } ?: fill
                foreground = SettingsUi.ripple(ctx)
            }, FrameLayout.LayoutParams(ctx.dp(size), ctx.dp(size), Gravity.CENTER))
            if (selected) {
                addView(View(ctx).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFFFFFFF.toInt()) }
                    elevation = ctx.dp(1).toFloat()
                }, FrameLayout.LayoutParams(ctx.dp(22), ctx.dp(22), Gravity.CENTER))
                addView(ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_check)
                    imageTintList = ColorStateList.valueOf(accent)
                    elevation = ctx.dp(1).toFloat()
                }, FrameLayout.LayoutParams(ctx.dp(15), ctx.dp(15), Gravity.CENTER))
            }
            minimumHeight = ring
        }
    }

    private fun photoPicker(ctx: Context): View {
        val onVar = SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant)
        val card = SettingsUi.groupCard(ctx).apply { setPadding(ctx.dp(14), ctx.dp(14), ctx.dp(14), ctx.dp(14)) }
        card.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(16).toFloat()
                setStroke(ctx.dp(1).coerceAtLeast(2), SettingsUi.themedColor(ctx, R.attr.colorOutline), ctx.dp(6).toFloat(), ctx.dp(4).toFloat())
            }
            foreground = SettingsUi.ripple(ctx)
            isClickable = true
            setOnClickListener { pickWallpaper() }
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_image)
                imageTintList = ColorStateList.valueOf(SettingsUi.accent(ctx))
            }, LinearLayout.LayoutParams(ctx.dp(28), ctx.dp(28)))
            addView(TextView(ctx).apply {
                text = getString(R.string.bg_wallpaper_pick)
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
                setPadding(0, ctx.dp(8), 0, 0)
            })
            if (Prefs.wallpaperUri.isNotEmpty()) addView(TextView(ctx).apply {
                text = getString(R.string.bg_photo_set)
                gravity = Gravity.CENTER
                textSize = 12.5f
                setTextColor(onVar)
            })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ctx.dp(120)))
        return card
    }

    // ---------------------------------------------------------------- other sub-screens

    private fun tiles(ctx: Context, col: LinearLayout) {
        val sizes = arrayOf(getString(R.string.size_small), getString(R.string.size_medium), getString(R.string.size_large))
        col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_widgets, getString(R.string.set_tile_size),
            sizes, Prefs.homeTileSize) { Prefs.setHomeTileSize(it) })

        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.home_tools_title)))
        val toolsRow = SettingsUi.clickRowSummary(ctx, R.drawable.ic_widgets, getString(R.string.home_tools_title),
            HomeTools.selected().size.toString()) {}
        toolsRow.setOnClickListener { HomeToolsEditor.show(ctx) }
        col.addView(toolsRow)
        col.addView(SettingsUi.sliderRow(ctx, R.drawable.ic_grid, getString(R.string.set_tools_columns),
            Prefs.TOOLS_COLUMNS_MIN, Prefs.TOOLS_COLUMNS_MAX, Prefs.homeToolsColumns) { Prefs.setHomeToolsColumns(it) })
        col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_palette, getString(R.string.set_tools_shape),
            arrayOf(getString(R.string.tools_shape_round), getString(R.string.tools_shape_square)),
            if (Prefs.homeToolsRound) 0 else 1) { Prefs.setHomeToolsRound(it == 0) })
        col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_widgets, getString(R.string.set_tools_plate),
            arrayOf(getString(R.string.tools_shape_square), getString(R.string.tools_shape_round)),
            if (Prefs.homeToolsPlateRound) 1 else 0) { Prefs.setHomeToolsPlateRound(it == 1) })
    }

    private fun sections(ctx: Context, col: LinearLayout) {
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_grid, getString(R.string.home_quick_access), getString(R.string.h_home_quick_access),
            Prefs.homeQuick) { Prefs.setHomeToggles(it, Prefs.homeRecents, Prefs.homeBookmarks) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_history, getString(R.string.home_recents), getString(R.string.h_home_recents),
            Prefs.homeRecents) { Prefs.setHomeToggles(Prefs.homeQuick, it, Prefs.homeBookmarks) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_bookmark, getString(R.string.home_bookmarks), getString(R.string.h_home_bookmarks),
            Prefs.homeBookmarks) { Prefs.setHomeToggles(Prefs.homeQuick, Prefs.homeRecents, it) })

        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.home_feed_mode)))
        col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_list, getString(R.string.home_feed_mode),
            arrayOf(getString(R.string.home_feed_horiz), getString(R.string.home_feed_vert)),
            if (Prefs.homeFeedMode == 1) 1 else 0) { Prefs.setHomeFeedMode(it) })
        col.addView(SettingsUi.sliderRow(ctx, R.drawable.ic_bookmark, getString(R.string.set_home_feed_count),
            Prefs.FEED_COUNT_MIN, Prefs.FEED_COUNT_MAX, Prefs.homeFeedCount) { Prefs.setHomeFeedCount(it) })
        col.addView(SettingsUi.sliderRow(ctx, R.drawable.ic_grid, getString(R.string.set_home_grid_columns),
            Prefs.FEED_COLUMNS_MIN, Prefs.FEED_COLUMNS_MAX, Prefs.homeFeedColumns) { Prefs.setHomeFeedColumns(it) })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_image, getString(R.string.home_cards_big),
            getString(R.string.home_cards_big_sum), Prefs.homeCardsBig) { Prefs.setHomeCardsBig(it) })
        // off also deletes the saved snapshots
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_image, getString(R.string.home_previews_title),
            getString(R.string.home_previews_sum), Prefs.homeSitePreviews) {
            Prefs.setHomeSitePreviews(it)
            if (!it) com.zephyr.browser.SitePreviews.clearAll()
        })
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_sort, getString(R.string.set_home_bookmark_order),
            getString(R.string.set_home_bookmark_order_sum), Prefs.homeBookmarkOrder) { Prefs.setHomeBookmarkOrder(it) })
    }

    private fun weather(ctx: Context, col: LinearLayout) {
        col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_globe, getString(R.string.home_weather_title), getString(R.string.home_weather_sum),
            Prefs.homeWeather) { Prefs.setHomeWeather(it) })
        // empty = located automatically
        val city = Prefs.weatherCity.ifEmpty { getString(R.string.weather_city_auto) }
        col.addView(SettingsUi.clickRowSummary(ctx, R.drawable.ic_location, getString(R.string.weather_city), city) {
            val pad = ctx.dp(20)
            val input = android.widget.EditText(ctx).apply {
                setText(Prefs.weatherCity)
                hint = getString(R.string.weather_city_hint)
                setSingleLine(true)
                setSelection(text.length)
            }
            val box = FrameLayout(ctx).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
            fun apply(v: String) {
                Prefs.setWeatherCity(v)
                com.zephyr.browser.Weather.invalidate(ctx)
                rebuild()
            }
            ZDialogBuilder(ctx)
                .setTitle(R.string.weather_city)
                .setMessage(R.string.weather_city_msg)
                .setView(box)
                .setPositiveButton(R.string.save) { _, _ -> apply(input.text.toString()) }
                .setNeutralButton(R.string.weather_city_auto) { _, _ -> apply("") }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        })
    }

    // ---------------------------------------------------------------- helpers

    private fun label(ctx: Context, res: Int) = TextView(ctx).apply {
        text = getString(res)
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
        setPadding(ctx.dp(2), ctx.dp(18), ctx.dp(2), ctx.dp(10))
    }

    private fun caption(ctx: Context, s: String) = TextView(ctx).apply {
        text = s
        textSize = 12f
        setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    private fun weighted() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

    private fun plainDrawable(c: Int): Drawable = GradientDrawable().apply { setColor(c) }

    private fun isPlain(c: Int) = Prefs.wallpaperUri.isEmpty() && !HomeBackground.isGradient && Prefs.homeBgColor == c

    private fun isGradient(a: Int, b: Int) = Prefs.wallpaperUri.isEmpty() && Prefs.homeBgColor == a && Prefs.homeBgColor2 == b

    private fun hex(c: Int) = "#%06X".format(0xFFFFFF and c)

    /** Decodes the saved wallpaper at preview size off the main thread. */
    private fun loadWallpaper(ctx: Context, into: ImageView) = loadPhoto(ctx, Prefs.wallpaperUri, 480, into)

    private fun loadPhoto(ctx: Context, path: String, width: Int, into: ImageView) {
        io.launch {
            val bmp = try {
                fun open() = if (path.startsWith("content:")) ctx.contentResolver.openInputStream(Uri.parse(path))
                    else File(path).inputStream()
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                open()?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= width) sample *= 2
                open()?.use { android.graphics.BitmapFactory.decodeStream(it, null,
                    android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) }
            } catch (_: Exception) { null }
            withContext(Dispatchers.Main) { bmp?.let { into.setImageBitmap(it) } }
        }
    }

    /** Color picker for the main color or, with [second], the gradient's end color. */
    private fun hexDialog(ctx: Context, second: Boolean) {
        val themeBg = SettingsUi.themedColor(ctx, R.attr.zBackground, 0xFFFFFFFF.toInt())
        fun apply(picked: Int?) {
            Prefs.setWallpaper("")
            when {
                second -> {
                    // a gradient needs a first color: the theme's own background
                    if (Prefs.homeBgColor == 0) Prefs.setHomeBgColor(themeBg)
                    Prefs.setHomeBgColor2(picked ?: 0)
                }
                picked == null -> { Prefs.setHomeBgColor(0); Prefs.setHomeBgColor2(0) }
                else -> Prefs.setHomeBgColor(picked)
            }
            rebuild()
        }
        if (Prefs.colorSheet) {
            val initial = when {
                second -> Prefs.homeBgColor2
                Prefs.wallpaperUri.isNotEmpty() -> 0
                else -> Prefs.homeBgColor
            }
            com.zephyr.browser.ui.ColorPickerSheet.show(ctx,
                getString(if (second) R.string.bg_gradient_second else R.string.bg_pick_color),
                initial, defaultColor = if (second) null else themeBg) { apply(it) }
            return
        }
        val current = if (second) Prefs.homeBgColor2 else Prefs.homeBgColor
        val input = PanelUi.dialogField(ctx, getString(R.string.bg_hex_hint), if (current != 0) hex(current).removePrefix("#") else "")
        ZDialogBuilder(ctx)
            .setTitle(R.string.bg_pick_color)
            .setView(PanelUi.fieldWrap(input))
            .setPositiveButton(R.string.ok) { _, _ ->
                val raw = input.text.toString().trim().removePrefix("#")
                val color = if (raw.length == 6) try { android.graphics.Color.parseColor("#$raw") or 0xFF000000.toInt() } catch (_: Exception) { null } else null
                if (color != null) apply(color) else Toast.makeText(ctx, R.string.bg_hex_bad, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun slideshow(ctx: Context, col: LinearLayout) {
        val photos = HomePhotos.list(ctx)
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.hp_title)))
        if (photos.isNotEmpty()) {
            col.addView(SettingsUi.switchRow(ctx, R.drawable.ic_image, getString(R.string.hp_on),
                getString(R.string.hp_on_sum), HomePhotos.isOn(ctx)) { on ->
                if (on) HomePhotos.turnOn(ctx) else Prefs.setWallpaper("")
                rebuild()
            })
            col.addView(photoStrip(ctx, photos))
        }
        col.addView(SettingsUi.clickRow(ctx, R.drawable.ic_add, getString(R.string.hp_add),
            "${photos.size} / ${HomePhotos.MAX}") { pickHomePhotos(HomePhotos.MAX - photos.size) })
        if (photos.isNotEmpty()) col.addView(SettingsUi.choiceRow(ctx, R.drawable.ic_history, getString(R.string.hp_every),
            resources.getStringArray(R.array.hp_every_items), Prefs.homePhotoEvery) { Prefs.setHomePhotoEvery(it) })
    }

    /** The photos in their order; a tap on the cross takes one out. */
    private fun photoStrip(ctx: Context, photos: List<File>): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ctx.dp(14), ctx.dp(8), ctx.dp(14), ctx.dp(8))
        }
        for (f in photos) {
            val picture = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply {
                    cornerRadius = ctx.dp(14).toFloat()
                    setColor(SettingsUi.themedColor(ctx, R.attr.colorSurfaceVariant))
                }
                clipToOutline = true
            }
            loadPhoto(ctx, f.absolutePath, 200, picture)
            val cell = android.widget.FrameLayout(ctx)
            cell.addView(picture, android.widget.FrameLayout.LayoutParams(ctx.dp(72), ctx.dp(112)))
            cell.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_close)
                imageTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
                setPadding(ctx.dp(5), ctx.dp(5), ctx.dp(5), ctx.dp(5))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x99000000.toInt()) }
                contentDescription = getString(R.string.hp_remove)
                setOnClickListener { HomePhotos.remove(ctx, f); rebuild() }
            }, android.widget.FrameLayout.LayoutParams(ctx.dp(26), ctx.dp(26), Gravity.TOP or Gravity.END)
                .apply { setMargins(0, ctx.dp(4), ctx.dp(4), 0) })
            row.addView(cell, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = ctx.dp(8) })
        }
        return android.widget.HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    /** The system photo picker: only the chosen photos are shared, no storage permission. */
    private fun pickHomePhotos(room: Int) {
        if (room <= 0) { Toast.makeText(context ?: return, R.string.hp_full, Toast.LENGTH_SHORT).show(); return }
        val documents = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        val picker = if (android.os.Build.VERSION.SDK_INT < 33) null
        else Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).apply {
            type = "image/*"
            if (room > 1) putExtra(android.provider.MediaStore.EXTRA_PICK_IMAGES_MAX,
                room.coerceAtMost(android.provider.MediaStore.getPickImagesMaxLimit()))
        }
        for (i in listOfNotNull(picker, documents)) try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, SettingsActivity.RC_HOME_PHOTOS)
            return
        } catch (_: Exception) {}
    }

    private fun addHomePhotos(data: Intent) {
        val ctx = context?.applicationContext ?: return
        val uris = data.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }
            ?: listOfNotNull(data.data)
        io.launch {
            val added = HomePhotos.add(ctx, uris)
            withContext(Dispatchers.Main) {
                if (added > 0 && !HomePhotos.isOn(ctx)) HomePhotos.turnOn(ctx)
                Toast.makeText(ctx, if (added > 0) ctx.getString(R.string.hp_added, added)
                    else ctx.getString(R.string.bg_photo_failed), Toast.LENGTH_SHORT).show()
                bgTab = 2
                if (isAdded) rebuild()
            }
        }
    }

    private fun pickWallpaper() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, SettingsActivity.RC_WALLPAPER)
        } catch (_: Exception) {}
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SettingsActivity.RC_WALLPAPER && resultCode == android.app.Activity.RESULT_OK) {
            data?.data?.let { copyWallpaper(it) }
        }
        if (requestCode == SettingsActivity.RC_HOME_PHOTOS && resultCode == android.app.Activity.RESULT_OK) {
            data?.let { addHomePhotos(it) }
        }
    }

    /** Copies the picked image into app storage: it survives restarts and needs no lasting grant. */
    private fun copyWallpaper(uri: Uri) {
        val ctx = context ?: return
        io.launch {
            val target = File(ctx.filesDir, "home_wallpaper")
            val ok = try {
                ctx.contentResolver.openInputStream(uri)?.use { ins -> target.outputStream().use { ins.copyTo(it) } } != null &&
                    target.length() > 0
            } catch (_: Exception) { false }
            withContext(Dispatchers.Main) {
                if (ok) {
                    Prefs.setWallpaper(target.absolutePath)
                    Prefs.setHomeBgColor(0)
                    Prefs.setHomeBgColor2(0)
                    Toast.makeText(ctx, R.string.bg_photo_applied, Toast.LENGTH_SHORT).show()
                    bgTab = 2
                    rebuild()
                } else {
                    Toast.makeText(ctx, R.string.bg_photo_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** The custom-page style needs a page: ask for it, and apply the style only with a usable one. */
    private fun customPageDialog(ctx: Context) {
        val input = PanelUi.dialogField(ctx, getString(R.string.home_custom_url_hint), Prefs.homeCustomUrl)
        ZDialogBuilder(ctx)
            .setTitle(R.string.home_variant_custom)
            .setView(PanelUi.fieldWrap(input))
            .setPositiveButton(R.string.ok) { _, _ ->
                val path = input.text.toString().trim()
                when {
                    path.isEmpty() -> Toast.makeText(ctx, R.string.home_custom_empty, Toast.LENGTH_SHORT).show()
                    path.startsWith("/") && !File(path).exists() ->
                        Toast.makeText(ctx, R.string.home_custom_missing, Toast.LENGTH_SHORT).show()
                    else -> {
                        Prefs.setHomeCustomUrl(path)
                        Prefs.setHomeVariant(HomeStyle.CUSTOM)
                        rebuild()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
