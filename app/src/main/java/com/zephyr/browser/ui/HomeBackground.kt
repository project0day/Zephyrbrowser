package com.zephyr.browser.ui

import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import com.zephyr.browser.Prefs
import com.zephyr.browser.R

/**
 * The home screen's own color background, plain or a two-color gradient. One
 * place builds it, so the home screen and the settings preview always agree.
 *
 * A gradient is on when both [Prefs.homeBgColor] and [Prefs.homeBgColor2] are
 * set; picking a plain color clears the second one.
 */
object HomeBackground {

    /** Gradient directions, index = [Prefs.homeBgAngle]. */
    val DIRECTIONS = arrayOf(
        GradientDrawable.Orientation.TOP_BOTTOM,
        GradientDrawable.Orientation.TL_BR,
        GradientDrawable.Orientation.LEFT_RIGHT,
        GradientDrawable.Orientation.BL_TR)

    /** Labels for [DIRECTIONS], same order. */
    val DIRECTION_LABELS = intArrayOf(
        R.string.bg_dir_down, R.string.bg_dir_diag, R.string.bg_dir_right, R.string.bg_dir_diag_up)

    /** Ready-made pairs (light ones first, then dark). */
    val PRESETS: List<Pair<Int, Int>> = listOf(
        0xFFE9D5FF.toInt() to 0xFFC7D2FE.toInt(),   // lavender
        0xFFFFD6A5.toInt() to 0xFFFDA4AF.toInt(),   // peach
        0xFFD1FAE5.toInt() to 0xFFA5F3FC.toInt(),   // mint
        0xFFFEF3C7.toInt() to 0xFFFBCFE8.toInt(),   // sunrise
        0xFF4F46E5.toInt() to 0xFF06B6D4.toInt(),   // aurora
        0xFFF97316.toInt() to 0xFFDB2777.toInt(),   // sunset
        0xFF064E3B.toInt() to 0xFF0F766E.toInt(),   // forest
        0xFF0F172A.toInt() to 0xFF1E3A8A.toInt(),   // ocean
        0xFF151023.toInt() to 0xFF3B1E6E.toInt(),   // night
        0xFFF5A524.toInt() to 0xFFE5484D.toInt())   // lava

    /** Plain colors offered in Settings: two light, two dark, then saturated hues. */
    val COLORS: IntArray = intArrayOf(
        0xFFFFFFFF.toInt(), 0xFFE9ECF2.toInt(), 0xFF3A3D46.toInt(), 0xFF121218.toInt(), 0xFFEBDDC6.toInt(),
        0xFFE5484D.toInt(), 0xFFFF7A59.toInt(), 0xFFF5A524.toInt(), 0xFF8BC34A.toInt(), 0xFF2E9E5B.toInt(),
        0xFF14A3A3.toInt(), 0xFF2D9CDB.toInt(), 0xFF2F6BEA.toInt(), 0xFF5B3FD9.toInt(), 0xFFB23BBF.toInt())

    val isGradient: Boolean get() = Prefs.homeBgColor != 0 && Prefs.homeBgColor2 != 0

    private fun direction(): GradientDrawable.Orientation =
        DIRECTIONS[Prefs.homeBgAngle.coerceIn(0, DIRECTIONS.size - 1)]

    /** The chosen color background, or null when none is set (theme / photo). */
    fun drawable(cornerPx: Float = 0f): Drawable? {
        if (Prefs.homeBgColor == 0) return null
        return if (isGradient) GradientDrawable(direction(), intArrayOf(Prefs.homeBgColor, Prefs.homeBgColor2))
            .apply { cornerRadius = cornerPx }
        else GradientDrawable().apply { setColor(Prefs.homeBgColor); cornerRadius = cornerPx }
    }

    /** «#AABBCC» or «#AABBCC → #DDEEFF» for captions. */
    fun label(): String {
        fun hex(c: Int) = "#%06X".format(0xFFFFFF and c)
        return if (isGradient) hex(Prefs.homeBgColor) + " → " + hex(Prefs.homeBgColor2) else hex(Prefs.homeBgColor)
    }

    fun setPlain(color: Int) {
        Prefs.setWallpaper("")
        Prefs.setHomeBgColor(color)
        Prefs.setHomeBgColor2(0)
    }

    fun setGradient(from: Int, to: Int) {
        Prefs.setWallpaper("")
        Prefs.setHomeBgColor(from)
        Prefs.setHomeBgColor2(to)
    }
}
