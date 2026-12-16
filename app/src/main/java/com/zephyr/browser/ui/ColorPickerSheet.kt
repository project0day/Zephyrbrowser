package com.zephyr.browser.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.ThemePalette

/**
 * v1.9.23 (user: «выбор цветов очень трудно — надо вписывать везде код цвета;
 * сделай, чтобы мог тыкнуть на цвет и отдельно вписать код»): ONE colour picker
 * for every colour choice in Settings (accent, home background, gradient, user
 * themes).
 *
 *  - «было / стало» preview strip with the HEX of the new colour;
 *  - «Палитра»: 48 ready colours (8 hues × 5 shades + a neutral row) — one tap;
 *  - «Спектр»: a saturation/brightness plane + a hue bar, tap or drag;
 *  - recent colours (the last 8 applied anywhere);
 *  - a separate HEX field for an exact code, validated as you type;
 *  - optional «По умолчанию» chip when the caller has a default (→ onPick(null)).
 */
object ColorPickerSheet {

    /** 8 hues (columns) × 5 shades (rows), then one neutral row. */
    private val PALETTE = longArrayOf(
        // 100
        0xFFFFCDD2, 0xFFFFE0B2, 0xFFFFF9C4, 0xFFC8E6C9, 0xFFB2DFDB, 0xFFBBDEFB, 0xFFD1C4E9, 0xFFF8BBD0,
        // 300
        0xFFE57373, 0xFFFFB74D, 0xFFFFF176, 0xFF81C784, 0xFF4DB6AC, 0xFF64B5F6, 0xFF9575CD, 0xFFF06292,
        // 500
        0xFFF44336, 0xFFFF9800, 0xFFFFC107, 0xFF4CAF50, 0xFF009688, 0xFF2196F3, 0xFF673AB7, 0xFFE91E63,
        // 700
        0xFFD32F2F, 0xFFF57C00, 0xFFFFA000, 0xFF388E3C, 0xFF00796B, 0xFF1976D2, 0xFF512DA8, 0xFFC2185B,
        // 900
        0xFF8E1F1F, 0xFFB35000, 0xFF8D6E00, 0xFF1B5E20, 0xFF004D40, 0xFF0D47A1, 0xFF311B92, 0xFF880E4F,
        // neutrals
        0xFFFFFFFF, 0xFFF1F3F4, 0xFFDADCE0, 0xFF9AA0A6, 0xFF5F6368, 0xFF3C4043, 0xFF1F1F1F, 0xFF000000,
    ).map { it.toInt() }.toIntArray()

    private const val COLUMNS = 8
    private const val RECENT_MAX = 8

    /**
     * @param initial the colour selected when the sheet opens (0 → the default or white)
     * @param defaultColor shown as a «По умолчанию» chip; choosing it calls onPick(null)
     */
    fun show(
        ctx: Context,
        title: String,
        initial: Int,
        defaultColor: Int? = null,
        onPick: (Int?) -> Unit,
    ) {
        fun dp(v: Int) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
        val sheetBg = ThemePalette.color(ctx, R.attr.zPopupBg, 0xFFFFFFFF.toInt())
        val onBg = ThemePalette.onColor(sheetBg)
        val onSoft = ThemePalette.onColor(sheetBg, 0.62f)
        val dark = ThemePalette.isDarkColor(sheetBg)
        val cardBg = ThemePalette.mix(sheetBg, if (dark) Color.WHITE else Color.BLACK, 0.05f)
        val accent = com.zephyr.browser.settings.SettingsUi.accent(ctx)

        val start = opaque(if (initial != 0) initial else defaultColor ?: Color.WHITE)
        var color = start
        var useDefault = initial == 0 && defaultColor != null

        val d = BottomSheetDialog(ctx)
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        // the spectrum is dragged with a finger — the sheet itself must not follow it
        d.behavior.isDraggable = false

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(sheetBg)
                val r = dp(26).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        root.addView(View(ctx).apply {
            background = GradientDrawable().apply { setColor(ThemePalette.onColor(sheetBg, 0.22f)); cornerRadius = dp(3).toFloat() }
        }, LinearLayout.LayoutParams(dp(36), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(10); bottomMargin = dp(2)
        })
        val scroll = NestedScrollView(ctx).apply { isVerticalScrollBarEnabled = false }
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(12))
        }
        scroll.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ---- title ----
        col.addView(TextView(ctx).apply {
            text = title
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onBg)
        })

        // ---- «было / стало» preview ----
        val wasPane = View(ctx)
        val nowPane = FrameLayout(ctx)
        val nowHex = TextView(ctx).apply {
            textSize = 15f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        nowPane.addView(nowHex, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val preview = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(cardBg) }
            addView(wasPane, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.32f))
            addView(nowPane, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.68f))
        }
        wasPane.setBackgroundColor(start)
        wasPane.contentDescription = ctx.getString(R.string.cp_was)
        col.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58)).apply {
            topMargin = dp(14)
        })

        // ---- mode switch: Палитра | Спектр ----
        val tabs = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(cardBg) }
        }
        col.addView(tabs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply {
            topMargin = dp(14)
        })
        val pages = FrameLayout(ctx)
        col.addView(pages, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        })

        // render() flags: whether the HEX text / the spectrum thumbs follow the new
        // colour (not when that very control produced it — no cursor or thumb jumps)
        var pendingHexEcho = true
        var spectrumSync = true
        var echoing = false
        // listeners are bound below, once every view exists
        var render: () -> Unit = {}
        fun select(c: Int, fromHex: Boolean = false, fromSpectrum: Boolean = false) {
            color = opaque(c); useDefault = false
            pendingHexEcho = !fromHex
            spectrumSync = !fromSpectrum
            render()
        }

        // -- palette page --
        val swatches = ArrayList<Pair<Int, GradientDrawable>>()
        val checks = ArrayList<Pair<Int, ImageView>>()
        fun swatchCell(c: Int, sizeDp: Int): FrameLayout {
            val ring = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }
            swatches += c to ring
            val check = ImageView(ctx).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = android.content.res.ColorStateList.valueOf(
                    if (ThemePalette.isDarkColor(c)) Color.WHITE else 0xFF1F1F1F.toInt())
                visibility = View.INVISIBLE
            }
            checks += c to check
            return FrameLayout(ctx).apply {
                isClickable = true
                contentDescription = hex(c)
                setOnClickListener { select(c) }
                addView(View(ctx).apply { background = ring },
                    FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp), Gravity.CENTER))
                addView(check, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            }
        }
        val palettePage = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var row: LinearLayout? = null
        PALETTE.forEachIndexed { i, c ->
            if (i % COLUMNS == 0) {
                row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                palettePage.addView(row)
            }
            row?.addView(swatchCell(c, 34), LinearLayout.LayoutParams(0, dp(42), 1f))
        }

        // -- spectrum page --
        val plane = SvPlaneView(ctx)
        val hueBar = HueBarView(ctx)
        val spectrumPage = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(plane, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(196)))
            addView(hueBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30)).apply {
                topMargin = dp(14)
            })
        }
        fun syncSpectrum() {
            val hsv = FloatArray(3); Color.colorToHSV(color, hsv)
            // a grey has no hue of its own: keep the bar where the user left it
            if (hsv[1] > 0.01f && hsv[2] > 0.01f) { plane.hue = hsv[0]; hueBar.hue = hsv[0] }
            plane.sat = hsv[1]; plane.value = hsv[2]
            plane.invalidate(); hueBar.invalidate()
        }
        plane.onChange = { select(Color.HSVToColor(floatArrayOf(plane.hue, plane.sat, plane.value)), fromSpectrum = true) }
        hueBar.onChange = { h ->
            plane.hue = h; plane.invalidate()
            select(Color.HSVToColor(floatArrayOf(h, plane.sat, plane.value)), fromSpectrum = true)
        }

        pages.addView(palettePage)
        pages.addView(spectrumPage)

        fun tab(label: String): TextView = TextView(ctx).apply {
            text = label
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val tabPalette = tab(ctx.getString(R.string.cp_palette))
        val tabSpectrum = tab(ctx.getString(R.string.cp_spectrum))
        tabs.addView(tabPalette); tabs.addView(tabSpectrum)
        fun showPage(spectrum: Boolean) {
            palettePage.visibility = if (spectrum) View.GONE else View.VISIBLE
            spectrumPage.visibility = if (spectrum) View.VISIBLE else View.GONE
            for ((t, on) in listOf(tabPalette to !spectrum, tabSpectrum to spectrum)) {
                t.background = if (on) GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(sheetBg) } else null
                t.setTextColor(if (on) onBg else onSoft)
            }
            if (spectrum) syncSpectrum()
        }
        tabPalette.setOnClickListener { showPage(false) }
        tabSpectrum.setOnClickListener { showPage(true) }

        // ---- recent colours + default chip ----
        val recent = recentColors()
        if (recent.isNotEmpty() || defaultColor != null) {
            col.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.cp_recent)
                textSize = 12f
                isAllCaps = true
                letterSpacing = 0.06f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onSoft)
                setPadding(dp(2), dp(14), 0, dp(4))
            })
            val recentRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val hs = android.widget.HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(recentRow)
            }
            col.addView(hs)
            if (defaultColor != null) {
                recentRow.addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.cp_default)
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(onBg)
                    gravity = Gravity.CENTER_VERTICAL
                    compoundDrawablePadding = dp(8)
                    setCompoundDrawablesRelativeWithIntrinsicBounds(GradientDrawable().apply {
                        shape = GradientDrawable.OVAL; setColor(defaultColor)
                        setStroke(dp(1), ThemePalette.onColor(sheetBg, 0.25f))
                        setSize(dp(20), dp(20))
                    }, null, null, null)
                    setPadding(dp(10), 0, dp(14), 0)
                    background = GradientDrawable().apply { cornerRadius = dp(17).toFloat(); setColor(cardBg) }
                    isClickable = true
                    setOnClickListener {
                        color = opaque(defaultColor); useDefault = true
                        pendingHexEcho = true; spectrumSync = true
                        render()
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(8) })
            }
            for (c in recent) recentRow.addView(swatchCell(c, 30), LinearLayout.LayoutParams(dp(40), dp(40)))
        }

        // ---- HEX field ----
        col.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.cp_hex)
            textSize = 12f
            isAllCaps = true
            letterSpacing = 0.06f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSoft)
            setPadding(dp(2), dp(14), 0, dp(6))
        })
        val hexDot = View(ctx)
        val hexInput = EditText(ctx).apply {
            textSize = 17f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(onBg)
            setHintTextColor(onSoft)
            hint = "RRGGBB"
            background = null
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(6), InputFilter { src, s, e, _, _, _ ->
                val out = StringBuilder()
                for (i in s until e) { val ch = src[i].uppercaseChar(); if (ch in '0'..'9' || ch in 'A'..'F') out.append(ch) }
                if (out.length == e - s && src.subSequence(s, e).toString() == out.toString()) null else out
            })
            setPadding(0, 0, 0, 0)
        }
        val hexError = TextView(ctx).apply {
            text = ctx.getString(R.string.cp_hex_bad)
            textSize = 12f
            setTextColor(0xFFEF4444.toInt())
            visibility = View.GONE
            setPadding(dp(4), dp(4), 0, 0)
        }
        col.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(cardBg) }
            addView(hexDot, LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(TextView(ctx).apply {
                text = "#"
                textSize = 17f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(onSoft)
                setPadding(dp(12), 0, dp(2), 0)
            })
            addView(hexInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))
        col.addView(hexError)
        hexInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (echoing) return
                val t = s?.toString().orEmpty()
                hexError.visibility = if (t.isNotEmpty() && t.length < 6) View.VISIBLE else View.GONE
                if (t.length == 6) parseHex(t)?.let { select(it, fromHex = true) }
            }
        })

        // ---- buttons ----
        val btns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(18), dp(6), dp(18), dp(14)) }
        fun pill(textRes: Int, filled: Boolean, click: () -> Unit) = TextView(ctx).apply {
            text = ctx.getString(textRes)
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(if (filled) ThemePalette.onColor(accent) else onBg)
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(if (filled) accent else cardBg) }
            isClickable = true
            setOnClickListener { click() }
        }
        btns.addView(pill(R.string.cancel, false) { d.dismiss() },
            LinearLayout.LayoutParams(0, dp(50), 1f))
        btns.addView(pill(R.string.cp_apply, true) {
            if (useDefault) onPick(null)
            else { rememberRecent(color); onPick(color) }
            d.dismiss()
        }, LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginStart = dp(10) })
        root.addView(btns)

        // ---- one place that paints the current choice everywhere ----
        render = {
            nowPane.setBackgroundColor(color)
            nowHex.text = if (useDefault) ctx.getString(R.string.cp_default) else hex(color)
            nowHex.setTextColor(ThemePalette.onColor(color))
            hexDot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(color)
                setStroke(dp(1), ThemePalette.onColor(sheetBg, 0.25f))
            }
            val ringColor = onBg
            for ((c, ring) in swatches) ring.setStroke(if (c == color) dp(3) else dp(1),
                if (c == color) ringColor else ThemePalette.onColor(sheetBg, 0.12f))
            for ((c, check) in checks) check.visibility = if (c == color) View.VISIBLE else View.INVISIBLE
            if (pendingHexEcho) {
                echoing = true
                hexInput.setText(hex(color).removePrefix("#"))
                hexInput.setSelection(hexInput.text.length)
                hexError.visibility = View.GONE
                echoing = false
            }
            if (spectrumSync && spectrumPage.visibility == View.VISIBLE) syncSpectrum()
            pendingHexEcho = true; spectrumSync = true
        }
        showPage(false)
        render()

        d.setContentView(root)
        d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(Color.TRANSPARENT)
        d.window?.let { w ->
            try {
                w.navigationBarColor = sheetBg
                if (android.os.Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
                androidx.core.view.WindowCompat.getInsetsController(w, w.decorView)
                    .isAppearanceLightNavigationBars = !dark
                // the HEX keyboard pushes the sheet up instead of covering the field
                @Suppress("DEPRECATION")
                w.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            } catch (_: Throwable) {}
        }
        d.show()
    }

    // ------------------------------------------------------------- helpers

    fun hex(c: Int): String = "#%06X".format(0xFFFFFF and c)

    fun parseHex(raw: String): Int? {
        val h = raw.trim().removePrefix("#")
        if (h.length != 6) return null
        return try { Color.parseColor("#$h") or 0xFF000000.toInt() } catch (_: IllegalArgumentException) { null }
    }

    private fun opaque(c: Int) = c or 0xFF000000.toInt()

    private fun recentColors(): List<Int> =
        Prefs.recentColors.split(',').mapNotNull { parseHex(it) }.distinct().take(RECENT_MAX)

    private fun rememberRecent(c: Int) {
        val list = (listOf(c) + recentColors().filter { it != c }).take(RECENT_MAX)
        Prefs.setRecentColors(list.joinToString(",") { hex(it).removePrefix("#") })
    }

    // ------------------------------------------------------------- views

    /** Saturation (x) / brightness (y) plane for one hue; tap or drag. */
    @SuppressLint("ViewConstructor")
    private class SvPlaneView(ctx: Context) : View(ctx) {
        var hue = 0f
        var sat = 1f
        var value = 1f
        var onChange: () -> Unit = {}
        private val d = ctx.resources.displayMetrics.density
        private val rect = RectF()
        private val clip = Path()
        private val satPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val thumbFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; color = Color.WHITE }
        private val thumbEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1 * d; color = 0x66000000 }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            rect.set(0f, 0f, w.toFloat(), h.toFloat())
            clip.reset(); clip.addRoundRect(rect, 18 * d, 18 * d, Path.Direction.CW)
            valPaint.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0x00000000, 0xFF000000.toInt(), Shader.TileMode.CLAMP)
        }

        override fun onDraw(c: Canvas) {
            satPaint.shader = LinearGradient(0f, 0f, width.toFloat(), 0f,
                Color.WHITE, Color.HSVToColor(floatArrayOf(hue, 1f, 1f)), Shader.TileMode.CLAMP)
            c.save(); c.clipPath(clip)
            c.drawRect(rect, satPaint); c.drawRect(rect, valPaint)
            c.restore()
            val x = sat * width; val y = (1f - value) * height
            thumbFill.color = Color.HSVToColor(floatArrayOf(hue, sat, value))
            c.drawCircle(x, y, 11 * d, thumbFill)
            c.drawCircle(x, y, 11 * d, thumbRing)
            c.drawCircle(x, y, 12.5f * d, thumbEdge)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
            sat = (e.x / width).coerceIn(0f, 1f)
            value = (1f - e.y / height).coerceIn(0f, 1f)
            invalidate(); onChange()
            return true
        }
    }

    /** Rainbow bar that picks the hue; tap or drag. */
    @SuppressLint("ViewConstructor")
    private class HueBarView(ctx: Context) : View(ctx) {
        var hue = 0f
        var onChange: (Float) -> Unit = {}
        private val d = ctx.resources.displayMetrics.density
        private val rect = RectF()
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        private val thumbFill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; color = Color.WHITE }
        private val thumbEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1 * d; color = 0x66000000 }
        private val pad get() = 14 * d

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            val stops = IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f)) }
            bar.shader = LinearGradient(pad, 0f, w - pad, 0f, stops, null, Shader.TileMode.CLAMP)
            rect.set(pad, h / 2f - 7 * d, w - pad, h / 2f + 7 * d)
        }

        override fun onDraw(c: Canvas) {
            c.drawRoundRect(rect, 7 * d, 7 * d, bar)
            val x = pad + hue / 360f * (width - 2 * pad)
            thumbFill.color = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
            c.drawCircle(x, height / 2f, 12 * d, thumbFill)
            c.drawCircle(x, height / 2f, 12 * d, thumbRing)
            c.drawCircle(x, height / 2f, 13.5f * d, thumbEdge)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
            hue = ((e.x - pad) / (width - 2 * pad)).coerceIn(0f, 1f) * 359.9f
            invalidate(); onChange(hue)
            return true
        }
    }
}
