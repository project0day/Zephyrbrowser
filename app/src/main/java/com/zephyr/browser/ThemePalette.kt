package com.zephyr.browser

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/**
 * v1.9.22 (user: «почему свою тему не могу создать? акцентный цвет выбрал — а
 * панели не меняются»).
 *
 * The built-in themes are XML styles; a style cannot be made at runtime. A
 * user theme is therefore a light or dark BASE style (chosen from its
 * background) plus four colors that this object hands out in place of the
 * theme attributes the browser chrome is painted with:
 *
 *  - background → zBackground (page stage, error page, system bars)
 *  - toolbar    → zToolbar (address bar, find bar, dropdowns)
 *  - field      → zOmniboxFill (the address field)
 *  - accent     → the accent color (Prefs.customAccent falls back to it)
 *
 * Every read of those attributes goes through [color], so a built-in theme
 * and a user theme are painted by the same code.
 *
 * Stored in the synchronous "zephyr_ui" preferences (like the theme id): the
 * activity needs them in onCreate, before DataStore has loaded.
 */
object ThemePalette {

    /** Prefs.themeId of «a user theme is active» (built-in themes are 0..23). */
    const val CUSTOM_THEME_ID = 100

    data class CustomTheme(
        val id: Long,
        val name: String,
        val background: Int,
        val toolbar: Int,
        val field: Int,
        val accent: Int,
    ) {
        /** Light or dark base (text colors of every window): decided by the background. */
        val isDark: Boolean get() = isDarkColor(background)

        fun toJson(): JSONObject = JSONObject()
            .put("id", id).put("name", name).put("bg", background)
            .put("bar", toolbar).put("field", field).put("accent", accent)

        companion object {
            fun fromJson(o: JSONObject) = CustomTheme(
                o.getLong("id"), o.optString("name"), o.getInt("bg"),
                o.getInt("bar"), o.getInt("field"), o.getInt("accent"))
        }
    }

    private const val PREFS = "zephyr_ui"
    private const val KEY_THEMES = "custom_themes"
    private const val KEY_ACTIVE = "custom_theme_id"

    private var cacheRaw: String? = null
    private var cacheList: List<CustomTheme> = emptyList()

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(ctx: Context): List<CustomTheme> {
        val raw = sp(ctx).getString(KEY_THEMES, "[]") ?: "[]"
        if (raw != cacheRaw) {
            cacheList = try {
                val a = JSONArray(raw)
                (0 until a.length()).mapNotNull { i -> try { CustomTheme.fromJson(a.getJSONObject(i)) } catch (_: Exception) { null } }
            } catch (_: Exception) { emptyList() }
            cacheRaw = raw
        }
        return cacheList
    }

    /** The user theme in use, or null when a built-in theme is. */
    fun active(ctx: Context): CustomTheme? {
        if (Prefs.themeSnapshot(ctx) != CUSTOM_THEME_ID) return null
        val id = sp(ctx).getLong(KEY_ACTIVE, 0L)
        return all(ctx).firstOrNull { it.id == id }
    }

    fun activeId(ctx: Context): Long =
        if (Prefs.themeSnapshot(ctx) == CUSTOM_THEME_ID) sp(ctx).getLong(KEY_ACTIVE, 0L) else 0L

    /** Adds or replaces (same id) a theme. */
    fun save(ctx: Context, t: CustomTheme) {
        val list = all(ctx).filter { it.id != t.id } + t
        write(ctx, list)
    }

    /** Removes a theme; when it was in use the browser falls back to the system theme. */
    fun delete(ctx: Context, id: Long) {
        write(ctx, all(ctx).filter { it.id != id })
        if (activeId(ctx) == id) Prefs.setTheme(0)
    }

    fun activate(ctx: Context, id: Long) {
        sp(ctx).edit().putLong(KEY_ACTIVE, id).apply()
        Prefs.setTheme(CUSTOM_THEME_ID)
    }

    private fun write(ctx: Context, list: List<CustomTheme>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        sp(ctx).edit().putString(KEY_THEMES, a.toString()).apply()
    }

    // ---------------- the built-in themes ----------------

    /** A built-in theme: its gallery colors and the XML style that IS the theme. */
    class BuiltIn(val id: Int, val nameRes: Int, val bg: Int, val bar: Int, val accent: Int, val style: Int)

    /** The one catalogue of built-in themes (gallery order). */
    val builtIns: List<BuiltIn> = listOf(
        BuiltIn(0, R.string.theme_system, 0xFFFFFFFF.toInt(), 0xFFF1F3F4.toInt(), 0xFF1A73E8.toInt(), R.style.Theme_Zephyr),
        BuiltIn(1, R.string.theme_dark, 0xFF212121.toInt(), 0xFF2E2E2E.toInt(), 0xFF8AB4F8.toInt(), R.style.Theme_Zephyr_Dark),
        BuiltIn(2, R.string.theme_amoled, 0xFF000000.toInt(), 0xFF141414.toInt(), 0xFF8AB4F8.toInt(), R.style.Theme_Zephyr_Amoled),
        BuiltIn(3, R.string.theme_sepia, 0xFFF1E4D0.toInt(), 0xFFE8D8BC.toInt(), 0xFF7A4A2E.toInt(), R.style.Theme_Zephyr_Sepia),
        BuiltIn(4, R.string.theme_slate, 0xFF1C1F22.toInt(), 0xFF2E3338.toInt(), 0xFF7CC4B8.toInt(), R.style.Theme_Zephyr_Slate),
        BuiltIn(5, R.string.theme_rose, 0xFFFDF5F6.toInt(), 0xFFF6E4E8.toInt(), 0xFFC25573.toInt(), R.style.Theme_Zephyr_Rose),
        BuiltIn(6, R.string.theme_forest, 0xFF141A16.toInt(), 0xFF26302A.toInt(), 0xFF8FD6A0.toInt(), R.style.Theme_Zephyr_Forest),
        BuiltIn(7, R.string.theme_ocean, 0xFF0F1D1E.toInt(), 0xFF1F3436.toInt(), 0xFF5FD3C4.toInt(), R.style.Theme_Zephyr_Ocean),
        BuiltIn(8, R.string.theme_plum, 0xFF191223.toInt(), 0xFF2C2143.toInt(), 0xFFB79BF0.toInt(), R.style.Theme_Zephyr_Plum),
        BuiltIn(9, R.string.theme_sand, 0xFFF6F0DA.toInt(), 0xFFEFE7C8.toInt(), 0xFF94741A.toInt(), R.style.Theme_Zephyr_Sand),
        BuiltIn(10, R.string.theme_midnight, 0xFF101318.toInt(), 0xFF212734.toInt(), 0xFF9DB8E8.toInt(), R.style.Theme_Zephyr_Midnight),
        BuiltIn(11, R.string.theme_porcelain, 0xFFFAFAFC.toInt(), 0xFFEEF0F4.toInt(), 0xFF3E4A5C.toInt(), R.style.Theme_Zephyr_Porcelain),
        BuiltIn(12, R.string.theme_aurora, 0xFF0B1620.toInt(), 0xFF1B2F3D.toInt(), 0xFF4FD1C5.toInt(), R.style.Theme_Zephyr_Aurora),
        BuiltIn(13, R.string.theme_crimson, 0xFF1D1013.toInt(), 0xFF3A1D24.toInt(), 0xFFEF6E6E.toInt(), R.style.Theme_Zephyr_Crimson),
        BuiltIn(14, R.string.theme_mono, 0xFFF4F4F5.toInt(), 0xFFE9E9EB.toInt(), 0xFF5B5B66.toInt(), R.style.Theme_Zephyr_Mono),
        BuiltIn(15, R.string.theme_mint, 0xFFF0F7F2.toInt(), 0xFFE3EFE7.toInt(), 0xFF2F9E68.toInt(), R.style.Theme_Zephyr_Mint),
        BuiltIn(16, R.string.theme_sunset, 0xFFFBF3EA.toInt(), 0xFFF5E6D3.toInt(), 0xFFD97742.toInt(), R.style.Theme_Zephyr_Sunset),
        BuiltIn(17, R.string.theme_violet_night, 0xFF171226.toInt(), 0xFF2C2445.toInt(), 0xFFA78BFA.toInt(), R.style.Theme_Zephyr_VioletNight),
        BuiltIn(18, R.string.theme_cyberpunk, 0xFF0F0B1E.toInt(), 0xFF1D1438.toInt(), 0xFF00E5FF.toInt(), R.style.Theme_Zephyr_Cyberpunk),
        BuiltIn(19, R.string.theme_sakura, 0xFFFFF0F5.toInt(), 0xFFFFE4E1.toInt(), 0xFFFF69B4.toInt(), R.style.Theme_Zephyr_Sakura),
        BuiltIn(20, R.string.theme_espresso, 0xFF1B1412.toInt(), 0xFF2E221F.toInt(), 0xFFD7A15C.toInt(), R.style.Theme_Zephyr_Espresso),
        BuiltIn(21, R.string.theme_nord, 0xFF1E222A.toInt(), 0xFF282C34.toInt(), 0xFF81A1C1.toInt(), R.style.Theme_Zephyr_Nord),
        BuiltIn(22, R.string.theme_emerald, 0xFF0A1C16.toInt(), 0xFF143026.toInt(), 0xFF2ECC71.toInt(), R.style.Theme_Zephyr_Emerald),
        BuiltIn(23, R.string.theme_amber, 0xFFFFFDF5.toInt(), 0xFFF7F0D8.toInt(), 0xFFF39C12.toInt(), R.style.Theme_Zephyr_Amber),
    )

    /** The XML style for a theme id (a user theme: its base style). */
    fun styleFor(ctx: Context, themeId: Int): Int =
        if (themeId == CUSTOM_THEME_ID) active(ctx)?.let { baseStyle(it) } ?: R.style.Theme_Zephyr
        else builtIns.firstOrNull { it.id == themeId }?.style ?: R.style.Theme_Zephyr

    /**
     * The XML style a user theme is built on: the built-in theme whose
     * background is nearest, of the same lightness. What this object cannot
     * repaint (Material dialogs, system popups) then takes a close tone.
     */
    fun baseStyle(t: CustomTheme): Int {
        fun dist(a: Int, b: Int): Int {
            val dr = Color.red(a) - Color.red(b); val dg = Color.green(a) - Color.green(b); val db = Color.blue(a) - Color.blue(b)
            return dr * dr + dg * dg + db * db
        }
        return builtIns.filter { it.id != 0 && isDarkColor(it.bg) == t.isDark }
            .minByOrNull { dist(it.bg, t.background) }?.style
            ?: if (t.isDark) R.style.Theme_Zephyr_Dark else R.style.Theme_Zephyr
    }

    /**
     * The color of a theme attribute: the user theme's value for the chrome
     * attributes, otherwise the current theme style's.
     */
    fun color(ctx: Context, attr: Int, fallback: Int = 0xFF000000.toInt()): Int {
        active(ctx)?.let { t -> override(t, attr)?.let { return it } }
        return try {
            val ta = ctx.obtainStyledAttributes(Prefs.themeStyle(), intArrayOf(attr))
            val c = ta.getColor(0, fallback)
            ta.recycle()
            c
        } catch (_: Exception) { fallback }
    }

    /** The user theme's value for [attr], or null (built-in theme / other attribute). */
    fun overrideFor(ctx: Context, attr: Int): Int? = active(ctx)?.let { override(it, attr) }

    private fun override(t: CustomTheme, attr: Int): Int? = when (attr) {
        R.attr.zBackground -> t.background
        R.attr.zToolbar -> t.toolbar
        R.attr.zOmniboxFill -> t.field
        R.attr.zHomeCard, R.attr.zSheetSurf -> shade(t.background, 0.06f)
        R.attr.zPopupBg -> shade(t.toolbar, 0.05f)
        // the surfaces of every window built in code (settings, panels, tabs, menus)
        android.R.attr.colorBackground, android.R.attr.windowBackground -> t.background
        R.attr.colorSurface -> shade(t.background, 0.04f)
        R.attr.colorSurfaceContainerLowest, R.attr.colorSurfaceContainerLow -> shade(t.background, 0.03f)
        R.attr.colorSurfaceContainer -> shade(t.background, 0.06f)
        R.attr.colorSurfaceVariant, R.attr.colorSurfaceContainerHigh -> shade(t.background, 0.10f)
        R.attr.colorSurfaceContainerHighest -> shade(t.background, 0.14f)
        R.attr.colorPrimary -> Prefs.userAccent.takeIf { it != 0 } ?: t.accent
        R.attr.colorSecondaryContainer, R.attr.colorPrimaryContainer -> mix(t.background, t.accent, 0.22f)
        else -> null
    }

    /** A window in one color: its page, the status bar and the navigation bar,
     *  with icons that stay readable on it. */
    fun applyWindow(activity: android.app.Activity, color: Int) {
        val w = activity.window
        w.decorView.setBackgroundColor(color)
        w.statusBarColor = color
        w.navigationBarColor = color
        val light = !isDarkColor(color)
        val ic = androidx.core.view.WindowInsetsControllerCompat(w, w.decorView)
        ic.isAppearanceLightStatusBars = light
        ic.isAppearanceLightNavigationBars = light
    }

    fun isDarkColor(c: Int): Boolean =
        (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) < 140

    /** Text / icon color readable on [bg] ([alpha] 0..1). */
    fun onColor(bg: Int, alpha: Float = 1f): Int {
        val base = if (isDarkColor(bg)) 0xFFFFFF else 0x1F1F1F
        return ((alpha * 255).toInt().coerceIn(0, 255) shl 24) or base
    }

    /** [a] moved by [f] (0..1) toward [b]. */
    fun mix(a: Int, b: Int, f: Float): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * f).toInt().coerceIn(0, 255)
        return Color.rgb(ch(Color.red(a), Color.red(b)), ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }

    /** Moves [c] a little toward white (dark colors) or black (light colors). */
    fun shade(c: Int, amount: Float): Int {
        val to = if (isDarkColor(c)) 255 else 0
        fun ch(v: Int) = (v + (to - v) * amount).toInt().coerceIn(0, 255)
        return Color.rgb(ch(Color.red(c)), ch(Color.green(c)), ch(Color.blue(c)))
    }
}
