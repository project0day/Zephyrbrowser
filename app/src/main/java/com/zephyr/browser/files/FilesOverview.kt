package com.zephyr.browser.files

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.zephyr.browser.R
import com.zephyr.browser.ThemePalette
import com.zephyr.browser.ui.MenuSheets

/**
 * v1.9.23: the «Обзор» tab of Files (approved mockup): a search field over the
 * whole storage, a storage card with a ring, six category tiles, the latest
 * photos and videos, then the trash and the download scheduler.
 *
 * Pure view code: the numbers come in as [Data], every tap goes out through
 * [Host] — FilesActivity owns loading, navigation and thumbnails.
 */
object FilesOverview {

    /** One tile. [count] < 0 = unknown (no access), the tile still opens. */
    data class Category(val key: String, val icon: Int, val label: String, val color: Int,
                        val count: Int, val bytes: Long)

    data class Data(val total: Long, val free: Long, val categories: List<Category>,
                    val recentCount: Int, val trashCount: Int)

    interface Host {
        fun onSearch()
        fun onCategory(key: String)
        fun bindRecent(index: Int, iv: ImageView)
        fun onRecent(index: Int)
        fun onAllRecent()
        fun onTrash()
        fun onScheduler()
    }

    const val CAT_DOWNLOADS = "downloads"
    const val CAT_PHOTOS = "photos"
    const val CAT_VIDEOS = "videos"
    const val CAT_MUSIC = "music"
    const val CAT_DOCS = "docs"
    const val CAT_APK = "apk"

    fun build(ctx: Context, d: Data, host: Host): View {
        val page = ThemePalette.color(ctx, android.R.attr.colorBackground, 0xFFFFFFFF.toInt())
        val card = ThemePalette.mix(page, if (ThemePalette.isDarkColor(page)) Color.WHITE else Color.BLACK, 0.05f)
        val on = ThemePalette.onColor(page)
        val onSoft = ThemePalette.onColor(page, 0.6f)
        val accent = MenuSheets.themedColor(ctx, R.attr.colorPrimary)
        fun dp(v: Int) = MenuSheets.dp(ctx, v)
        fun rounded(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }
        fun size(b: Long) = Formatter.formatShortFileSize(ctx, b)

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(2), dp(6), dp(8))
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        fun header(text: String, link: String? = null, onLink: (() -> Unit)? = null) {
            col.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(18), dp(6), dp(10))
                addView(TextView(ctx).apply {
                    this.text = text
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(on)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (link != null && onLink != null) addView(TextView(ctx).apply {
                    this.text = link
                    textSize = 13.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(accent)
                    setPadding(dp(8), dp(4), dp(4), dp(4))
                    setOnClickListener { onLink() }
                })
            })
        }

        // ---- search over the whole storage ----
        col.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
            background = rounded(card, 26)
            foreground = MenuSheets.roundedRipple(ctx, 26)
            isClickable = true
            setOnClickListener { host.onSearch() }
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_search)
                imageTintList = ColorStateList.valueOf(onSoft)
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.fo_search)
                textSize = 15f
                setTextColor(onSoft)
                setPadding(dp(12), 0, 0, 0)
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(4) })

        // ---- storage card ----
        if (d.total > 0) {
            val used = (d.total - d.free).coerceAtLeast(0)
            val frac = used.toFloat() / d.total
            col.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(16), dp(16), dp(16))
                background = rounded(card, 24)
                addView(RingView(ctx, frac, accent, ThemePalette.onColor(card, 0.1f), on),
                    LinearLayout.LayoutParams(dp(78), dp(78)))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), 0, 0, 0)
                    addView(TextView(ctx).apply {
                        text = ctx.getString(R.string.fo_storage_title)
                        textSize = 16f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(on)
                    })
                    addView(TextView(ctx).apply {
                        text = ctx.getString(R.string.fo_storage_used_fmt, size(used), size(d.total))
                        textSize = 13.5f
                        setTextColor(onSoft)
                        setPadding(0, dp(4), 0, 0)
                    })
                    addView(TextView(ctx).apply {
                        text = ctx.getString(R.string.fo_storage_free_fmt, size(d.free))
                        textSize = 13.5f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(accent)
                        setPadding(0, dp(2), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) })
        }

        // ---- categories: 3 × 2 ----
        header(ctx.getString(R.string.fo_categories))
        d.categories.chunked(3).forEach { rowCats ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            rowCats.forEachIndexed { i, c ->
                row.addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(14), dp(10), dp(12))
                    background = rounded(card, 20)
                    foreground = MenuSheets.roundedRipple(ctx, 20)
                    isClickable = true
                    setOnClickListener { host.onCategory(c.key) }
                    addView(ImageView(ctx).apply {
                        setImageResource(c.icon)
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                        setPadding(dp(8), dp(8), dp(8), dp(8))
                        imageTintList = ColorStateList.valueOf(c.color)
                        background = rounded((c.color and 0x00FFFFFF) or 0x26000000, 12)
                    }, LinearLayout.LayoutParams(dp(38), dp(38)))
                    addView(TextView(ctx).apply {
                        text = c.label
                        textSize = 14f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(on)
                        maxLines = 1
                        setPadding(0, dp(10), 0, 0)
                    })
                    addView(TextView(ctx).apply {
                        text = when {
                            c.count < 0 -> "—"
                            c.bytes > 0 -> ctx.getString(R.string.fo_count_fmt, c.count, size(c.bytes))
                            else -> c.count.toString()
                        }
                        textSize = 12f
                        setTextColor(onSoft)
                        maxLines = 1
                        setPadding(0, dp(2), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) marginStart = dp(8)
                })
            }
            // keep tile widths equal on a short last row
            repeat(3 - rowCats.size) {
                row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(8) })
            }
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(8) })
        }

        // ---- recent photos and videos ----
        if (d.recentCount > 0) {
            header(ctx.getString(R.string.fo_recent), ctx.getString(R.string.fo_all)) { host.onAllRecent() }
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until 4) {
                if (i < d.recentCount) {
                    val iv = SquareImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        background = rounded(card, 16)
                        clipToOutline = true
                        isClickable = true
                        foreground = MenuSheets.roundedRipple(ctx, 16)
                        setOnClickListener { host.onRecent(i) }
                    }
                    host.bindRecent(i, iv)
                    row.addView(iv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { if (i > 0) marginStart = dp(8) })
                } else row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).apply { if (i > 0) marginStart = dp(8) })
            }
            col.addView(row)
        }

        // ---- trash + scheduler ----
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 22)
            clipToOutline = true
        }
        fun listRow(icon: Int, color: Int, title: String, sub: String, click: () -> Unit) {
            if (list.childCount > 0) list.addView(View(ctx).apply { setBackgroundColor(ThemePalette.onColor(card, 0.07f)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply { marginStart = dp(64) })
            list.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(12), dp(12))
                isClickable = true
                foreground = MenuSheets.roundedRipple(ctx, 0)
                setOnClickListener { click() }
                addView(ImageView(ctx).apply {
                    setImageResource(icon)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                    imageTintList = ColorStateList.valueOf(color)
                    background = rounded((color and 0x00FFFFFF) or 0x26000000, 11)
                }, LinearLayout.LayoutParams(dp(36), dp(36)))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), 0, 0, 0)
                    addView(TextView(ctx).apply { text = title; textSize = 15f; setTextColor(on) })
                    addView(TextView(ctx).apply { text = sub; textSize = 12f; setTextColor(onSoft) })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_chevron_right)
                    imageTintList = ColorStateList.valueOf(onSoft)
                }, LinearLayout.LayoutParams(dp(20), dp(20)))
            })
        }
        listRow(R.drawable.ic_delete, 0xFFEF4444.toInt(), ctx.getString(R.string.files_trash),
            ctx.getString(R.string.fo_trash_sub_fmt, d.trashCount)) { host.onTrash() }
        listRow(R.drawable.ic_timer, 0xFF0EA5E9.toInt(), ctx.getString(R.string.fo_sched),
            ctx.getString(R.string.fo_sched_sub)) { host.onScheduler() }
        col.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(20) })
        return col
    }

    /** Height follows width — the recent thumbnails are square. */
    private class SquareImageView(ctx: Context) : ImageView(ctx) {
        override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, w)
    }

    /** Storage used, as a ring with the percentage inside. */
    private class RingView(ctx: Context, private val frac: Float, private val color: Int,
                           private val track: Int, private val textColor: Int) : View(ctx) {
        private val stroke = MenuSheets.dp(ctx, 8).toFloat()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND }
        private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = textColor
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = MenuSheets.dp(ctx, 17).toFloat()
        }
        private val box = RectF()
        override fun onDraw(c: Canvas) {
            val s = minOf(width, height).toFloat()
            box.set(stroke / 2, stroke / 2, s - stroke / 2, s - stroke / 2)
            p.color = track; c.drawArc(box, 0f, 360f, false, p)
            p.color = color; c.drawArc(box, -90f, 360f * frac.coerceIn(0f, 1f), false, p)
            val y = s / 2 - (tp.descent() + tp.ascent()) / 2
            c.drawText("${(frac * 100).toInt()}%", s / 2, y, tp)
        }
    }
}
