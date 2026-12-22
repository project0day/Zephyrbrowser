package com.zephyr.browser.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.zephyr.browser.R
import com.zephyr.browser.ThemePalette

/**
 * The one action sheet of the app. Long-press on a page image or link, a
 * download's ⋮, a file's ⋮ and the open-with sheet are all built here, so they
 * share one look:
 *
 *  - a header: preview (thumbnail, favicon or file icon), title, subtitle;
 *  - a row of quick tiles for the most common actions;
 *  - grouped cards of rows, each icon in a tinted rounded square;
 *    danger rows are red; app rows show the app's own icon;
 *  - in place controls that keep the sheet open: switch rows and state
 *    tiles (a two-column grid; a tap moves a tile to its next state).
 *
 * Usage:
 * ```
 * ActionSheet(ctx).apply {
 *     header(title, subtitle) { iv -> iv.setImageBitmap(thumb) }
 *     quick(R.drawable.im_share, "Share") { … }
 *     group(); item(R.drawable.im_copylink, "Copy") { … }
 * }.show()
 * ```
 * Every action dismisses the sheet first, then runs.
 */
class ActionSheet(private val ctx: Context) {

    private class Item(
        val icon: Int, val iconDrawable: Drawable?, val label: CharSequence,
        val sub: CharSequence?, val danger: Boolean, val accent: Boolean,
        val app: Boolean, val action: () -> Unit,
        /** A switch row (non-null): it flips in place, the sheet stays. */
        val checked: Boolean? = null, val onToggle: ((Boolean) -> Unit)? = null,
        /** A state tile (non-null): tapping moves to the next state in place. */
        val choices: List<Choice>? = null, val selected: Int = 0, val onChoice: ((Int) -> Unit)? = null,
    )

    /** One state of a [stateTile]; [tone] colours the tile. */
    class Choice(val label: CharSequence, val tone: Tone = Tone.NEUTRAL)

    enum class Tone { NEUTRAL, GOOD, BAD }

    private class Group(val title: CharSequence?) { val items = mutableListOf<Item>() }

    private var title: CharSequence? = null
    private var subtitle: CharSequence? = null
    private var previewRes: Int = 0
    private var previewBinder: ((ImageView) -> Unit)? = null
    private var previewRound = false
    private val quicks = mutableListOf<Item>()
    private val groups = mutableListOf<Group>()
    private var note: CharSequence? = null
    private var dialog: BottomSheetDialog? = null
    private var previewView: ImageView? = null
    private var subtitleView: TextView? = null
    private var compact = false
    private val headerActions = mutableListOf<Item>()

    // ---------------------------------------------------------------- builder

    /** Header line. [previewIcon] is a plain vector shown in a tinted square;
     *  [bindPreview] fills the preview itself (thumbnail, favicon) and wins over it. */
    fun header(
        title: CharSequence?, subtitle: CharSequence? = null,
        previewIcon: Int = 0, roundPreview: Boolean = false,
        bindPreview: ((ImageView) -> Unit)? = null
    ) {
        this.title = title; this.subtitle = subtitle
        previewRes = previewIcon; previewBinder = bindPreview; previewRound = roundPreview
    }

    /** A tile in the top row (keep it to four or five). */
    fun quick(icon: Int, label: CharSequence, action: () -> Unit) {
        quicks += Item(icon, null, label, null, false, false, false, action)
    }

    /** Starts a new card; rows added after it go into it. */
    fun group(title: CharSequence? = null) { groups += Group(title) }

    fun item(
        icon: Int, label: CharSequence, sub: CharSequence? = null,
        danger: Boolean = false, accent: Boolean = false, action: () -> Unit
    ) { current().items += Item(icon, null, label, sub, danger, accent, false, action) }

    /** A row with a switch; flipping it does not close the sheet. */
    fun toggle(icon: Int, label: CharSequence, checked: Boolean, sub: CharSequence? = null,
               onChange: (Boolean) -> Unit) {
        current().items += Item(icon, null, label, sub, false, false, false, {}, checked, onChange)
    }

    /**
     * A tile showing one of [choices]; a tap moves it to the next one and the
     * sheet stays open. The tiles of one card are laid out two per line.
     */
    fun stateTile(icon: Int, label: CharSequence, choices: List<Choice>, selected: Int, onChange: (Int) -> Unit) {
        current().items += Item(icon, null, label, null, false, false, false, {},
            choices = choices, selected = selected.coerceIn(0, choices.lastIndex), onChoice = onChange)
    }

    /** A round icon button at the end of the header; it closes the sheet and runs. */
    fun headerAction(icon: Int, label: CharSequence, action: () -> Unit) {
        headerActions += Item(icon, null, label, null, false, false, false, action)
    }

    /** Denser rows and tiles, for a sheet with many controls. */
    fun compact() { compact = true }

    /** A row for another app: its own icon, untinted. */
    fun appItem(icon: Drawable?, label: CharSequence, action: () -> Unit) {
        current().items += Item(0, icon, label, null, false, false, true, action)
    }

    /** Quiet text under the cards. */
    fun note(text: CharSequence) { note = text }

    private fun current(): Group = groups.lastOrNull() ?: Group(null).also { groups += it }

    // ------------------------------------------------------------ live updates

    /** Replaces the preview after the sheet is shown (async thumbnail / favicon). */
    fun updatePreview(bind: (ImageView) -> Unit) {
        previewBinder = bind
        previewView?.let { iv -> styleBoundPreview(iv); bind(iv) }
    }

    fun updateSubtitle(text: CharSequence?) {
        subtitle = text
        subtitleView?.apply { this.text = text; visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE }
    }

    val isShowing: Boolean get() = dialog?.isShowing == true

    fun dismiss() { try { dialog?.dismiss() } catch (_: Exception) {} }

    // ---------------------------------------------------------------- render

    fun show(): BottomSheetDialog {
        val sheetBg = ThemePalette.color(ctx, R.attr.zPopupBg, 0xFFFFFFFF.toInt())
        val onBg = ThemePalette.onColor(sheetBg)
        val onBgSoft = ThemePalette.onColor(sheetBg, 0.62f)
        val accent = MenuSheets.themedColor(ctx, R.attr.colorPrimary)
        val cardBg = ThemePalette.mix(sheetBg, if (ThemePalette.isDarkColor(sheetBg)) Color.WHITE else Color.BLACK, 0.045f)
        val danger = 0xFFEF4444.toInt()

        val d = BottomSheetDialog(ctx)
        dialog = d
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(sheetBg)
                val r = dp(26).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        // grab handle
        root.addView(View(ctx).apply {
            background = GradientDrawable().apply { setColor(ThemePalette.onColor(sheetBg, 0.22f)); cornerRadius = dp(3).toFloat() }
        }, LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(10); bottomMargin = dp(4)
        })

        val scroll = NestedScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(16))
        }
        scroll.addView(col, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        fun run(a: () -> Unit) { d.dismiss(); a() }

        // ---- header ----
        if (title != null || previewRes != 0 || previewBinder != null) {
            val head = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(if (compact) 4 else 8), dp(6), dp(if (compact) 10 else 14))
            }
            if (previewRes != 0 || previewBinder != null) {
                val iv = ImageView(ctx).apply {
                    // rounded clip that does not depend on whatever background a binder sets
                    val radius = if (previewRound) dp(26).toFloat() else dp(14).toFloat()
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: View, o: android.graphics.Outline) {
                            o.setRoundRect(0, 0, v.width, v.height, radius)
                        }
                    }
                    clipToOutline = true
                    if (previewBinder != null) styleBoundPreview(this)
                    else {
                        setImageResource(previewRes)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                        setPadding(dp(12), dp(12), dp(12), dp(12))
                        imageTintList = ColorStateList.valueOf(accent)
                        background = GradientDrawable().apply {
                            setColor((accent and 0x00FFFFFF) or 0x24000000)
                            cornerRadius = if (previewRound) dp(26).toFloat() else dp(14).toFloat()
                        }
                    }
                }
                previewBinder?.invoke(iv)
                previewView = iv
                val size = dp(if (compact) 44 else 52)
                head.addView(iv, LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(14) })
            }
            val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            if (!title.isNullOrEmpty()) texts.addView(TextView(ctx).apply {
                text = title
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onBg)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            subtitleView = TextView(ctx).apply {
                text = subtitle
                textSize = 12.5f
                setTextColor(onBgSoft)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(0, dp(2), 0, 0)
                visibility = if (subtitle.isNullOrEmpty()) View.GONE else View.VISIBLE
            }
            texts.addView(subtitleView)
            head.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            for (a in headerActions) head.addView(ImageView(ctx).apply {
                setImageResource(a.icon)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(10), dp(10), dp(10), dp(10))
                imageTintList = ColorStateList.valueOf(accent)
                background = GradientDrawable().apply { setColor(cardBg); cornerRadius = dp(21).toFloat() }
                foreground = MenuSheets.roundedRipple(ctx, 21)
                contentDescription = a.label
                isClickable = true
                setOnClickListener { run(a.action) }
            }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginStart = dp(8) })
            col.addView(head)
        }

        // ---- quick tiles ----
        if (quicks.isNotEmpty()) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val fits = quicks.size <= 5
            for (q in quicks) {
                val tile = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(4), dp(if (compact) 9 else 12), dp(4), dp(if (compact) 8 else 10))
                    isClickable = true
                    background = GradientDrawable().apply { setColor(cardBg); cornerRadius = dp(18).toFloat() }
                    foreground = MenuSheets.roundedRipple(ctx, 18)
                    contentDescription = q.label
                    setOnClickListener { run(q.action) }
                }
                tile.addView(ImageView(ctx).apply {
                    setImageResource(q.icon)
                    imageTintList = ColorStateList.valueOf(accent)
                }, LinearLayout.LayoutParams(dp(24), dp(24)))
                tile.addView(TextView(ctx).apply {
                    text = q.label
                    textSize = 11.5f
                    gravity = Gravity.CENTER
                    setTextColor(onBg)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(if (compact) 5 else 7), 0, 0)
                })
                val lp = if (fits) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                         else LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.MATCH_PARENT)
                lp.marginEnd = if (q === quicks.last()) 0 else dp(8)
                row.addView(tile, lp)
            }
            if (fits) col.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
            else col.addView(HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        }

        // ---- grouped rows ----
        for (g in groups) {
            if (g.items.isEmpty()) continue
            if (!g.title.isNullOrEmpty()) col.addView(TextView(ctx).apply {
                text = g.title
                textSize = 12f
                isAllCaps = true
                letterSpacing = 0.06f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onBgSoft)
                setPadding(dp(10), dp(4), dp(10), dp(8))
            })
            if (g.items.all { it.choices != null }) {
                col.addView(tileGrid(g.items, accent, cardBg, onBg, onBgSoft), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
                continue
            }
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply { setColor(cardBg); cornerRadius = dp(20).toFloat() }
                clipToOutline = true
            }
            g.items.forEachIndexed { i, it ->
                if (i > 0) card.addView(View(ctx).apply { setBackgroundColor(ThemePalette.onColor(cardBg, 0.07f)) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(62) })
                val inPlace = it.checked != null || it.choices != null
                card.addView(row(it, accent, danger, onBg, onBgSoft) { if (!inPlace) run(it.action) })
            }
            col.addView(card, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) })
        }

        note?.let { n ->
            col.addView(TextView(ctx).apply {
                text = n
                textSize = 13f
                setTextColor(onBgSoft)
                setPadding(dp(10), 0, dp(10), dp(8))
            })
        }

        d.setContentView(root)
        // our own rounded background replaces the Material container's
        d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(Color.TRANSPARENT)
        // the navigation bar under the sheet takes the sheet's color
        d.window?.let { w ->
            try {
                w.navigationBarColor = sheetBg
                if (android.os.Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
                androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
                    .isAppearanceLightNavigationBars = !ThemePalette.isDarkColor(sheetBg)
            } catch (_: Throwable) {}
        }
        d.setOnDismissListener { previewView = null; subtitleView = null }
        d.show()
        return d
    }

    private fun row(it: Item, accent: Int, danger: Int, onBg: Int, onBgSoft: Int, click: () -> Unit): View {
        val tint = when { it.danger -> danger; else -> accent }
        val r = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (compact) 48 else 54)
            setPadding(dp(12), dp(if (compact) 6 else 9), dp(14), dp(if (compact) 6 else 9))
            isClickable = true
            foreground = MenuSheets.roundedRipple(ctx, 0)
            setOnClickListener { click() }
        }
        if (it.app) {
            r.addView(ImageView(ctx).apply { setImageDrawable(it.iconDrawable) },
                LinearLayout.LayoutParams(dp(36), dp(36)))
        } else {
            r.addView(ImageView(ctx).apply {
                setImageResource(it.icon)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(8), dp(8), dp(8), dp(8))
                imageTintList = ColorStateList.valueOf(if (it.accent) Color.WHITE else tint)
                background = GradientDrawable().apply {
                    setColor(if (it.accent) tint else (tint and 0x00FFFFFF) or 0x24000000)
                    cornerRadius = dp(11).toFloat()
                }
            }, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        texts.addView(TextView(ctx).apply {
            text = it.label
            textSize = 15f
            if (it.accent) typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (it.danger) danger else onBg)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (!it.sub.isNullOrEmpty()) texts.addView(TextView(ctx).apply {
            text = it.sub
            textSize = 12f
            setTextColor(onBgSoft)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        })
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (it.checked != null) {
            val sw = com.google.android.material.materialswitch.MaterialSwitch(ctx).apply {
                isChecked = it.checked
                contentDescription = it.label
                setOnCheckedChangeListener { _, on -> it.onToggle?.invoke(on) }
            }
            r.addView(sw, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            // the whole row flips the switch
            r.setOnClickListener { sw.toggle() }
        }
        return r
    }

    /** State tiles, two per line: icon, name and the current state, tinted by its tone. */
    private fun tileGrid(items: List<Item>, accent: Int, cardBg: Int, onBg: Int, onBgSoft: Int): View {
        val good = 0xFF22A55B.toInt()
        val bad = 0xFFEF4444.toInt()
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        items.chunked(2).forEachIndexed { line, pair ->
            val lineView = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { i, it ->
                val choices = it.choices!!
                var sel = it.selected
                val icon = ImageView(ctx).apply {
                    setImageResource(it.icon)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                }
                val label = TextView(ctx).apply {
                    text = it.label
                    textSize = 13.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(onBg)
                }
                val state = TextView(ctx).apply {
                    textSize = 11.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val texts = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), 0, 0, 0)
                    addView(label)
                    addView(state)
                }
                val tile = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(if (compact) 52 else 58)
                    setPadding(dp(12), dp(7), dp(10), dp(7))
                    isClickable = true
                    foreground = MenuSheets.roundedRipple(ctx, 16)
                }
                fun paint() {
                    val c = choices[sel]
                    val tone = when (c.tone) { Tone.GOOD -> good; Tone.BAD -> bad; Tone.NEUTRAL -> onBgSoft }
                    state.text = c.label
                    state.setTextColor(tone)
                    state.typeface = if (c.tone == Tone.NEUTRAL) Typeface.DEFAULT else Typeface.DEFAULT_BOLD
                    tile.background = GradientDrawable().apply {
                        setColor(if (c.tone == Tone.NEUTRAL) cardBg else ThemePalette.mix(cardBg, tone, 0.12f))
                        cornerRadius = dp(16).toFloat()
                    }
                    icon.imageTintList = ColorStateList.valueOf(if (c.tone == Tone.NEUTRAL) accent else tone)
                    tile.contentDescription = it.label.toString() + ": " + c.label
                }
                paint()
                tile.setOnClickListener { _ ->
                    sel = (sel + 1) % choices.size
                    paint()
                    it.onChoice?.invoke(sel)
                }
                tile.addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)))
                tile.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                // wrap, not match_parent: a lone last tile would follow its empty neighbour down to nothing
                lineView.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i == 0) marginEnd = dp(8)
                })
            }
            // an odd last tile keeps the width of its column
            if (pair.size == 1) lineView.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            grid.addView(lineView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (line > 0) topMargin = dp(8)
            })
        }
        return grid
    }

    /** A bound preview is a photo/favicon: cropped into a rounded square, no tint. */
    private fun styleBoundPreview(iv: ImageView) {
        iv.imageTintList = null
        iv.setPadding(0, 0, 0, 0)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        iv.background = GradientDrawable().apply {
            setColor(ThemePalette.onColor(ThemePalette.color(ctx, R.attr.zPopupBg, 0xFFFFFFFF.toInt()), 0.08f))
            cornerRadius = if (previewRound) dp(26).toFloat() else dp(14).toFloat()
        }
    }

    private fun dp(v: Int) = MenuSheets.dp(ctx, v)
}
