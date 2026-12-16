package com.zephyr.browser.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.zephyr.browser.R
import com.zephyr.browser.ThemePalette

/**
 * v1.9.23 (user: «перевёл страницу — чтобы вернуть оригинал, надо опять лезть в
 * меню "Перевести страницу". Можно удобнее?»): a floating pill over the bottom of
 * the page, as in Chrome, for as long as the page has a translation:
 *
 *  - translating: «Перевод на русский…» with a progress line;
 *  - translated:  «Переведено: Русский» + [Оригинал];
 *  - original:    «Оригинал» + [Перевести] — one tap flips back;
 *  - the language name opens the picker (translate into another language);
 *  - ✕ hides the pill; the page stays as it is.
 *
 * The view only shows a state; MainActivity owns the tab's translation.
 */
class TranslateBar(ctx: Context) : LinearLayout(ctx) {

    var onPickLanguage: () -> Unit = {}
    var onToggle: () -> Unit = {}
    var onClose: () -> Unit = {}

    private val icon = ImageView(ctx)
    private val title = TextView(ctx)
    private val progress = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal)
    private val action = TextView(ctx)
    private val close = ImageButton(ctx)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(6), dp(4), dp(6))
        elevation = dp(8).toFloat()
        isClickable = true   // taps on the pill never reach the page under it
        visibility = View.GONE

        icon.setImageResource(R.drawable.ic_translate)
        addView(icon, LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(10) })

        val texts = LinearLayout(ctx).apply {
            orientation = VERTICAL
            setOnClickListener { onPickLanguage() }
            background = MenuSheets.roundedRipple(ctx, 12)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        title.apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_arrow_down, 0)
            compoundDrawablePadding = dp(4)
        }
        texts.addView(title)
        progress.apply {
            max = 100
            isIndeterminate = false
        }
        texts.addView(progress, LayoutParams(LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(4) })
        addView(texts, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        action.apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setOnClickListener { onToggle() }
        }
        addView(action, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })

        close.apply {
            setImageResource(R.drawable.ic_close)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            contentDescription = ctx.getString(R.string.close)
            setOnClickListener { onClose() }
        }
        addView(close, LayoutParams(dp(40), dp(40)))
        applyColors()
    }

    /** A translation is running: [pct] 0..100, or -1 while it starts. */
    fun showProgress(language: String, pct: Int) {
        title.text = context.getString(R.string.trbar_translating, language)
        progress.visibility = View.VISIBLE
        progress.isIndeterminate = pct < 0
        if (pct >= 0) progress.progress = pct
        action.visibility = View.GONE
        show()
    }

    /** The page shows the translation into [language]. */
    fun showTranslated(language: String) {
        title.text = context.getString(R.string.trbar_translated, language)
        progress.visibility = View.GONE
        action.text = context.getString(R.string.trbar_original)
        action.visibility = View.VISIBLE
        show()
    }

    /** The page shows its own text; [language] is the one a tap translates into. */
    fun showOriginal(language: String) {
        title.text = context.getString(R.string.trbar_original_shown)
        progress.visibility = View.GONE
        action.text = context.getString(R.string.trbar_translate)
        action.visibility = View.VISIBLE
        show()
    }

    fun hide() {
        if (visibility != View.VISIBLE) return
        animate().cancel()
        animate().alpha(0f).translationY(dp(16).toFloat()).setDuration(140)
            .withEndAction { visibility = View.GONE }.start()
    }

    private fun show() {
        applyColors()
        if (visibility == View.VISIBLE && alpha == 1f) return
        animate().cancel()
        alpha = 0f; translationY = dp(16).toFloat()
        visibility = View.VISIBLE
        animate().alpha(1f).translationY(0f).setDuration(180).start()
    }

    /** Follows the theme each time it shows (the theme can change meanwhile). */
    private fun applyColors() {
        val bg = ThemePalette.color(context, R.attr.zPopupBg, 0xFF2A2F3A.toInt())
        val on = ThemePalette.onColor(bg)
        val soft = ThemePalette.onColor(bg, 0.62f)
        val accent = MenuSheets.themedColor(context, R.attr.colorPrimary)
        background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(22).toFloat() }
        icon.imageTintList = ColorStateList.valueOf(accent)
        title.setTextColor(on)
        title.compoundDrawablesRelative[2]?.setTint(soft)
        progress.progressTintList = ColorStateList.valueOf(accent)
        progress.progressBackgroundTintList = ColorStateList.valueOf((soft and 0x00FFFFFF) or 0x33000000)
        action.setTextColor(accent)
        action.background = GradientDrawable().apply {
            setColor((accent and 0x00FFFFFF) or 0x24000000); cornerRadius = dp(16).toFloat()
        }
        close.background = MenuSheets.roundedRipple(context, 20)
        close.imageTintList = ColorStateList.valueOf(soft)
    }

    private fun dp(v: Int) = MenuSheets.dp(context, v)

    companion object {
        /** Bottom-centred over the page, clear of the screen edges. */
        fun layoutParams(ctx: Context) = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            val m = MenuSheets.dp(ctx, 12)
            setMargins(m, 0, m, m)
        }
    }
}
