package com.zephyr.browser.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.zephyr.browser.R

/**
 * View factories for the home styles that are not a plain grid: the coloured
 * site cards of «Tiles», the site chips of «Focus», the glass pieces of
 * «Photo» and the panels and round plates of «Control» and «Calm». They only build views; HomePageView decides what goes where.
 *
 * Views tagged "accent" keep their own colours: HomePageView's private-mode
 * recolouring skips them.
 */
internal object HomeStyleKit {

    /** Card colours for «Tiles»; a site always gets the same one. */
    private val TILE_HUES = intArrayOf(
        0xFF2F6BEA.toInt(), 0xFF5B3FD9.toInt(), 0xFFB23BBF.toInt(), 0xFFE5484D.toInt(),
        0xFFFF7A59.toInt(), 0xFFF5A524.toInt(), 0xFF2E9E5B.toInt(), 0xFF14A3A3.toInt(),
        0xFF2D9CDB.toInt(), 0xFF3A3D46.toInt())

    const val GLASS_FILL = 0x2EFFFFFF
    private const val GLASS_STROKE = 0x40FFFFFF
    private const val INK = 0xFFFFFFFF.toInt()
    private const val INK_SOFT = 0xC8FFFFFF.toInt()

    /** «ChatGPT: Chat…» → «ChatGPT»: the part before the usual title separators. */
    fun shortName(title: String, host: String): String {
        val head = title.split(" - ", " | ", " — ", " · ", ": ").firstOrNull()?.trim().orEmpty()
        return head.ifEmpty { host.removePrefix("www.").substringBefore('.').replaceFirstChar { it.uppercase() } }
    }

    /**
     * True for a white or very light favicon (ChatGPT, many dark-mode logos): it
     * would vanish on a white plate.
     */
    private fun isLightGlyph(icon: Bitmap): Boolean {
        if (icon.isRecycled || icon.width == 0 || icon.height == 0) return false
        var sum = 0.0
        var count = 0
        val step = (minOf(icon.width, icon.height) / 12).coerceAtLeast(1)
        for (y in 0 until icon.height step step) for (x in 0 until icon.width step step) {
            val p = icon.getPixel(x, y)
            if ((p ushr 24) < 160) continue
            sum += androidx.core.graphics.ColorUtils.calculateLuminance(p or 0xFF000000.toInt())
            count++
        }
        return count > 0 && sum / count > 0.8
    }

    fun hueFor(host: String): Int = TILE_HUES[(host.lowercase().hashCode() and 0x7FFFFFFF) % TILE_HUES.size]

    private fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density

    private fun ripple(ctx: Context, radiusDp: Int, oval: Boolean = false): Drawable = RippleDrawable(
        ColorStateList.valueOf(0x33FFFFFF), null,
        GradientDrawable().apply {
            if (oval) shape = GradientDrawable.OVAL else cornerRadius = ctx.dpf(radiusDp.toFloat())
            setColor(0xFF000000.toInt())
        })

    /** Frosted panel used by «Photo» over the wallpaper. */
    fun glass(ctx: Context, radiusDp: Int, oval: Boolean = false): GradientDrawable = GradientDrawable().apply {
        if (oval) shape = GradientDrawable.OVAL else cornerRadius = ctx.dpf(radiusDp.toFloat())
        setColor(GLASS_FILL)
        setStroke(ctx.dp(1), GLASS_STROKE)
    }

    /** White text that stays readable over any photo. */
    fun photoText(ctx: Context, text: CharSequence, sizeSp: Float, light: Boolean = false, soft: Boolean = false): TextView =
        TextView(ctx).apply {
            tag = "accent"
            this.text = text
            textSize = sizeSp
            typeface = Typeface.create(if (light) "sans-serif-light" else "sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (soft) INK_SOFT else INK)
            setShadowLayer(ctx.dpf(6f), 0f, ctx.dpf(1f), 0x66000000)
        }

    /** The scene behind «Photo» until the user picks a picture of their own. */
    fun defaultScene(): Drawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(0xFF1E2A5A.toInt(), 0xFF5B3F8F.toInt(), 0xFFC4607A.toInt(), 0xFFF2A65A.toInt()))

    /**
     * Favicon in a round plate: white, or dark for a light favicon so it stays
     * visible. No favicon means the «Add» button.
     */
    private fun iconPlate(ctx: Context, icon: Bitmap?, sizeDp: Int, glyphDp: Int, fill: Int): FrameLayout =
        FrameLayout(ctx).apply {
            val plate = if (icon != null && isLightGlyph(icon)) 0xFF24252D.toInt() else fill
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(plate) }
            addView(ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                if (icon != null) setImageBitmap(icon) else {
                    setImageResource(R.drawable.ic_add)
                    imageTintList = ColorStateList.valueOf(0xFF1B1A22.toInt())
                }
            }, FrameLayout.LayoutParams(ctx.dp(glyphDp), ctx.dp(glyphDp), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(ctx.dp(sizeDp), ctx.dp(sizeDp))
        }

    /**
     * «Tiles» card: coloured, the site's icon, its name and address. In edit mode
     * a remove badge sits in the corner and a tap removes instead of opening.
     */
    fun colorTile(ctx: Context, title: String, host: String, icon: Bitmap?, editing: Boolean,
                  onOpen: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit): View {
        val hue = hueFor(host)
        val card = FrameLayout(ctx).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(androidx.core.graphics.ColorUtils.blendARGB(hue, INK, 0.16f), hue)).apply {
                cornerRadius = ctx.dpf(22f)
            }
            foreground = ripple(ctx, 22)
            isClickable = true
            contentDescription = title
            setOnClickListener { if (editing) onRemove() else onOpen() }
            setOnLongClickListener { onEdit(); true }
        }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(14), ctx.dp(14), ctx.dp(12), ctx.dp(12))
        }
        col.addView(iconPlate(ctx, icon, 36, 22, 0xF2FFFFFF.toInt()))
        col.addView(View(ctx), LinearLayout.LayoutParams(1, 0, 1f))
        col.addView(TextView(ctx).apply {
            tag = "accent"
            text = title
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
        })
        col.addView(TextView(ctx).apply {
            tag = "accent"
            text = host
            textSize = 11f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(INK_SOFT)
        })
        card.addView(col, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        if (editing) card.addView(FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xE6FFFFFF.toInt()) }
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_close)
                imageTintList = ColorStateList.valueOf(0xFF1B1A22.toInt())
            }, FrameLayout.LayoutParams(ctx.dp(14), ctx.dp(14), Gravity.CENTER))
        }, FrameLayout.LayoutParams(ctx.dp(24), ctx.dp(24), Gravity.TOP or Gravity.END).apply {
            topMargin = ctx.dp(8); marginEnd = ctx.dp(8)
        })
        return card
    }

    /** Dashed «Add» card in the «Tiles» grid: a plus in a soft plate, the label under it. */
    fun addTile(ctx: Context, label: String, ink: Int, accent: Int, onClick: () -> Unit): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(ctx.dp(8), ctx.dp(8), ctx.dp(8), ctx.dp(8))
        background = GradientDrawable().apply {
            cornerRadius = ctx.dpf(22f)
            setColor((ink and 0x00FFFFFF) or 0x0A000000)
            setStroke(ctx.dp(1).coerceAtLeast(2), (ink and 0x00FFFFFF) or 0x40000000, ctx.dpf(5f), ctx.dpf(4f))
        }
        foreground = RippleDrawable(ColorStateList.valueOf(0x22888888), null,
            GradientDrawable().apply { cornerRadius = ctx.dpf(22f); setColor(0xFF000000.toInt()) })
        isClickable = true
        contentDescription = label
        setOnClickListener { onClick() }
        addView(FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor((accent and 0x00FFFFFF) or 0x29000000) }
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_add)
                imageTintList = ColorStateList.valueOf(accent)
            }, FrameLayout.LayoutParams(ctx.dp(20), ctx.dp(20), Gravity.CENTER))
        }, LinearLayout.LayoutParams(ctx.dp(36), ctx.dp(36)))
        addView(TextView(ctx).apply {
            tag = "accent"
            text = label
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(ink)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = ctx.dp(8) })
    }

    /** «Focus» site chip: icon and name in a pill. */
    fun siteChip(ctx: Context, title: String, icon: Bitmap?, fill: Int, ink: Int,
                 onOpen: () -> Unit, onEdit: () -> Unit): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(14), ctx.dp(6))
        background = GradientDrawable().apply { cornerRadius = ctx.dpf(99f); setColor(fill) }
        foreground = RippleDrawable(ColorStateList.valueOf(0x22888888), null,
            GradientDrawable().apply { cornerRadius = ctx.dpf(99f); setColor(0xFF000000.toInt()) })
        isClickable = true
        contentDescription = title
        setOnClickListener { onOpen() }
        setOnLongClickListener { onEdit(); true }
        addView(iconPlate(ctx, icon, 28, 18, 0xFFFFFFFF.toInt()))
        addView(TextView(ctx).apply {
            tag = "accent"
            text = title
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(ink)
            setPadding(ctx.dp(8), 0, 0, 0)
        })
    }

    /** «Photo» shortcut: a round glass button with the site's icon and its name below. */
    fun glassSite(ctx: Context, title: String, icon: Bitmap?, onOpen: () -> Unit, onEdit: () -> Unit): View =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            contentDescription = title
            setOnClickListener { onOpen() }
            setOnLongClickListener { onEdit(); true }
            addView(FrameLayout(ctx).apply {
                background = glass(ctx, 0, oval = true)
                foreground = ripple(ctx, 0, oval = true)
                addView(iconPlate(ctx, icon, 34, 22, 0xF2FFFFFF.toInt()).apply {
                    layoutParams = FrameLayout.LayoutParams(ctx.dp(34), ctx.dp(34), Gravity.CENTER)
                })
            }, LinearLayout.LayoutParams(ctx.dp(52), ctx.dp(52)))
            addView(photoText(ctx, title, 11f).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, ctx.dp(6), 0, 0)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

    // ------------------------------------------------------------ «Control» and «Calm»

    // grey, so a press shows on light grounds as well as dark ones
    private fun pressRipple(ctx: Context, radiusDp: Int): Drawable = RippleDrawable(
        ColorStateList.valueOf(0x22888888), null,
        GradientDrawable().apply { cornerRadius = ctx.dpf(radiusDp.toFloat()); setColor(0xFF000000.toInt()) })

    /** A rounded panel that holds one section of «Control». */
    fun panel(ctx: Context, fill: Int): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = ctx.dpf(22f); setColor(fill) }
        setPadding(ctx.dp(14), ctx.dp(14), ctx.dp(14), ctx.dp(12))
    }

    /** A panel's small capital title, with an optional action at the end. */
    fun panelTitle(ctx: Context, title: String, ink: Int, action: String? = null, accent: Int = ink,
                   onAction: (() -> Unit)? = null): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(2), 0, 0, ctx.dp(10))
        addView(TextView(ctx).apply {
            tag = "accent"
            text = title.uppercase()
            textSize = 12f
            letterSpacing = 0.06f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(ink)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (action != null && onAction != null) addView(TextView(ctx).apply {
            tag = "accent"
            text = action
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(accent)
            minHeight = ctx.dp(32)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(10), 0, ctx.dp(2), 0)
            background = pressRipple(ctx, 16)
            setOnClickListener { onAction() }
        })
    }

    /** A site's icon on a round plate. */
    fun sitePlate(ctx: Context, icon: Bitmap?, sizeDp: Int, fill: Int): FrameLayout =
        iconPlate(ctx, icon, sizeDp, sizeDp / 2, fill)

    /** A drawable on a round plate, tinted [glyph]. */
    fun glyphPlate(ctx: Context, iconRes: Int, sizeDp: Int, fill: Int, glyph: Int): FrameLayout =
        FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) }
            addView(ImageView(ctx).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(glyph)
            }, FrameLayout.LayoutParams(ctx.dp(sizeDp * 11 / 24), ctx.dp(sizeDp * 11 / 24), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(ctx.dp(sizeDp), ctx.dp(sizeDp))
        }

    /** A round plate with its name under it: one site or tool in a grid. */
    fun roundItem(ctx: Context, label: String, plate: View, ink: Int, onOpen: () -> Unit,
                  onLong: (() -> Unit)? = null): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, ctx.dp(4), 0, ctx.dp(4))
        isClickable = true
        contentDescription = label
        foreground = pressRipple(ctx, 18)
        setOnClickListener { onOpen() }
        if (onLong != null) setOnLongClickListener { onLong(); true }
        addView(plate)
        addView(TextView(ctx).apply {
            text = label
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setTextColor(ink)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = ctx.dp(7) })
    }

    /** One recent page of «Control»: icon, title and when. */
    fun recentRow(ctx: Context, title: String, icon: Bitmap?, time: String, ink: Int, soft: Int,
                  plateFill: Int, onOpen: () -> Unit): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ctx.dp(48)
        setPadding(ctx.dp(2), 0, ctx.dp(2), 0)
        isClickable = true
        contentDescription = title
        foreground = pressRipple(ctx, 12)
        setOnClickListener { onOpen() }
        addView(sitePlate(ctx, icon, 30, plateFill))
        addView(TextView(ctx).apply {
            text = title
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(ink)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = ctx.dp(12); marginEnd = ctx.dp(10)
        })
        addView(TextView(ctx).apply {
            text = time
            textSize = 12f
            setTextColor(soft)
        })
    }

}
