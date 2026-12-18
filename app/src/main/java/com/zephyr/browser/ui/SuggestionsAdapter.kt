package com.zephyr.browser.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.zephyr.browser.OmniboxSuggest.Item
import com.zephyr.browser.OmniboxSuggest.Kind
import com.zephyr.browser.R

/**
 * Omnibox dropdown rows (v1.9.27 redesign): the site's own icon, the typed part in
 * bold, a thin line between groups, a ↖ button that puts the row's text into the
 * field to go on typing, and a long press to remove a history row.
 */
class SuggestionsAdapter(private val ctx: Context) : RecyclerView.Adapter<SuggestionsAdapter.Holder>() {

    var onPick: ((Item) -> Unit)? = null
    var onFill: ((Item) -> Unit)? = null
    var onRemove: ((Item) -> Unit)? = null
    private val items = mutableListOf<Item>()

    fun submit(list: List<Item>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    class Holder(
        val root: LinearLayout, val divider: View, val row: LinearLayout, val icon: ImageView,
        val title: TextView, val sub: TextView, val fill: ImageView,
    ) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT)
        }
        val divider = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                marginStart = ctx.dp(56); marginEnd = ctx.dp(16)
                topMargin = ctx.dp(4); bottomMargin = ctx.dp(4)
            }
            setBackgroundColor(withAlpha(themed(R.attr.colorOnSurface), 0x22))
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dp(52)
            setPadding(ctx.dp(16), ctx.dp(6), ctx.dp(4), ctx.dp(6))
            isClickable = true
            isLongClickable = true
            foreground = ripple(false)
        }
        // the icon sits on a soft round plate, so letters, logos and glyphs line up
        val plate = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ctx.dp(28), ctx.dp(28))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(withAlpha(themed(R.attr.colorOnSurface), 0x12))
            }
        }
        val icon = ImageView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(ctx.dp(18), ctx.dp(18), Gravity.CENTER)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        plate.addView(icon)
        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = ctx.dp(12)
            }
        }
        val title = TextView(ctx).apply {
            textSize = 15f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val sub = TextView(ctx).apply {
            textSize = 12f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        textCol.addView(title)
        textCol.addView(sub)
        val fill = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ctx.dp(44), ctx.dp(44))
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.ic_sugg_fill)
            contentDescription = ctx.getString(R.string.sugg_fill)
            isClickable = true
            background = ripple(true)
        }
        row.addView(plate)
        row.addView(textCol)
        row.addView(fill)
        root.addView(divider)
        root.addView(row)
        return Holder(root, divider, row, icon, title, sub, fill)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(h: Holder, position: Int) {
        val s = items[position]
        h.divider.visibility = if (position > 0 && items[position - 1].group != s.group) View.VISIBLE else View.GONE

        val onSurface = themed(R.attr.colorOnSurface)
        val variant = themed(R.attr.colorOnSurfaceVariant)
        h.title.setTextColor(onSurface)
        h.sub.setTextColor(if (s.kind == Kind.TAB || s.kind == Kind.CLIPBOARD) themed(R.attr.colorPrimary) else variant)
        h.title.text = bold(s.title, s.match)
        h.sub.text = bold(s.subtitle, s.match)
        h.sub.visibility = if (s.subtitle.isEmpty()) View.GONE else View.VISIBLE

        val glyph = when (s.kind) {
            Kind.SEARCH, Kind.SUGGEST -> R.drawable.ic_search
            Kind.RECENT_QUERY -> R.drawable.ic_history
            Kind.CLIPBOARD -> R.drawable.ic_sugg_clip
            else -> 0
        }
        if (s.icon != null && glyph == 0) {
            h.icon.imageTintList = null
            h.icon.setImageBitmap(s.icon)
        } else {
            h.icon.setImageResource(if (glyph != 0) glyph else R.drawable.ic_history)
            h.icon.imageTintList = cs(if (s.kind == Kind.SEARCH) themed(R.attr.colorPrimary) else variant)
        }

        val fillable = s.kind == Kind.SUGGEST || s.kind == Kind.RECENT_QUERY ||
            s.kind == Kind.SITE || s.kind == Kind.BOOKMARK
        h.fill.visibility = if (fillable) View.VISIBLE else View.INVISIBLE
        h.fill.imageTintList = cs(variant)
        h.fill.setOnClickListener { onFill?.invoke(s) }
        h.row.setOnClickListener { onPick?.invoke(s) }
        val removable = s.sources.isNotEmpty() && (s.kind == Kind.SITE || s.kind == Kind.RECENT_QUERY)
        h.row.setOnLongClickListener { if (removable) { onRemove?.invoke(s); true } else false }
    }

    /** Every occurrence of the typed text in bold. */
    private fun bold(text: String, match: String): CharSequence {
        if (match.isBlank() || text.isEmpty()) return text
        val sp = SpannableString(text)
        val lower = text.lowercase()
        val m = match.trim().lowercase()
        var i = lower.indexOf(m)
        while (i >= 0) {
            sp.setSpan(StyleSpan(Typeface.BOLD), i, i + m.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = lower.indexOf(m, i + m.length)
        }
        return sp
    }

    private fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

    private fun cs(c: Int) = android.content.res.ColorStateList.valueOf(c)

    private fun themed(attr: Int): Int = try {
        val ta = ctx.theme.obtainStyledAttributes(intArrayOf(attr))
        val c = ta.getColor(0, Color.DKGRAY)
        ta.recycle()
        c
    } catch (_: Exception) { Color.DKGRAY }

    private fun ripple(borderless: Boolean): android.graphics.drawable.Drawable? = try {
        val attr = if (borderless) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground
        val ta = ctx.obtainStyledAttributes(intArrayOf(attr))
        val d = ta.getDrawable(0)
        ta.recycle()
        d
    } catch (_: Exception) { null }

    private fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
}
