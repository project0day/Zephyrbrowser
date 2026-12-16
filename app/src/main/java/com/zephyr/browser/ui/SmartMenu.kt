package com.zephyr.browser.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.zephyr.browser.MainActivity
import com.zephyr.browser.MenuCustom
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.Urls
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

/**
 * v1.9.23: how often each menu action runs, for the smart menu's
 * «Часто используете» grid. Stored as "id:count,…" in [Prefs.menuUsage].
 */
object MenuUsage {
    private const val CAP = 1000   // keeps old habits from outweighing new ones forever

    private fun parse(): MutableMap<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for (part in Prefs.menuUsage.split(',')) {
            val id = part.substringBefore(':').trim()
            val n = part.substringAfter(':', "").toIntOrNull() ?: continue
            if (id.isNotEmpty()) out[id] = n
        }
        return out
    }

    fun hit(id: String) {
        val m = parse()
        m[id] = (m[id] ?: 0) + 1
        // halve everything when one count hits the cap: the ranking stays, it just ages
        if ((m[id] ?: 0) >= CAP) m.replaceAll { _, v -> v / 2 }
        Prefs.setMenuUsage(m.entries.filter { it.value > 0 }.joinToString(",") { "${it.key}:${it.value}" })
    }

    /** [limit] ids, most used first; [fallback] fills the places nothing has earned yet. */
    fun top(limit: Int, available: Set<String>, fallback: List<String>): List<String> {
        val ranked = parse().entries
            .filter { it.key in available }
            .sortedByDescending { it.value }
            .map { it.key }
        return (ranked + fallback.filter { it in available })
            .distinct()
            .take(limit)
    }
}

/**
 * v1.9.23 (user: «делаем умное меню, только текущее меню не убирай — выбор в
 * настройках»). Variant E of the menu canvas: a bottom sheet with
 *
 *  - a search field that finds any action by name;
 *  - «Для этой страницы» — what the open page suggests (translate a page in a
 *    foreign language, reader for an article, floating player while a video
 *    plays), each with the reason it is offered;
 *  - «Часто используете» — a grid ordered by [MenuUsage];
 *  - a navigation row: back, forward, reload, bookmark, share.
 *
 * Every action comes from [MenuSheets.menuActions], the same map the
 * standard menu uses, so the two can never drift apart.
 */
object SmartMenu {

    private val DEFAULT_FREQUENT = listOf(
        "newtab", "ai", "downloads", "history", "bookmarks", "private", "files", "settings"
    )

    /** What the page probe reports; null fields mean "not known". */
    private data class PageFacts(val lang: String, val textLen: Int, val article: Boolean, val video: Boolean)

    private const val PROBE = """(function(){try{
var b=document.body,t=b?(b.innerText||''):'';
var v=Array.prototype.some.call(document.querySelectorAll('video'),function(x){return !x.paused&&!x.ended&&x.readyState>2});
return JSON.stringify({lang:(document.documentElement.lang||'').toLowerCase(),len:t.length,
article:!!document.querySelector('article,[itemprop=articleBody],main p+p+p'),video:v});
}catch(e){return '{}'}})()"""

    fun show(activity: MainActivity) {
        val ctx = activity
        fun dp(v: Int) = MenuSheets.dp(ctx, v)
        fun attr(a: Int) = MenuSheets.themedColor(ctx, a)

        val page = attr(R.attr.zPopupBg)
        val fg = attr(R.attr.colorOnSurface)
        val sub = attr(R.attr.colorOnSurfaceVariant)
        val accent = Prefs.accentOrDefault(attr(R.attr.colorPrimary))
        val dark = ColorUtils.calculateLuminance(page) < 0.4
        val card = ColorUtils.blendARGB(page, if (dark) Color.WHITE else Color.BLACK, if (dark) 0.06f else 0.04f)

        val actions = MenuSheets.menuActions(activity)
        val tab = activity.tabs.current
        val onPage = tab != null && !tab.isHome && tab.pageUrlSnapshot.startsWith("http")

        val sheet = BottomSheetDialog(ctx)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        fun run(action: () -> Unit) { sheet.dismiss(); action() }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(12))
            background = GradientDrawable().apply {
                setColor(page)
                val r = dp(28).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        // drag handle
        root.addView(View(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(3).toFloat(); setColor(ColorUtils.setAlphaComponent(sub, 0x55))
            }
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(12)
            }
        })

        // ---- search ----
        val search = EditText(ctx).apply {
            hint = ctx.getString(R.string.smart_search_hint)
            textSize = 15f
            setSingleLine(true)
            setTextColor(fg)
            setHintTextColor(sub)
            background = GradientDrawable().apply { setColor(card); cornerRadius = dp(22).toFloat() }
            setPadding(dp(16), dp(11), dp(16), dp(11))
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0)
            compoundDrawablePadding = dp(10)
            compoundDrawableTintList = ColorStateList.valueOf(sub)
        }
        root.addView(search, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val maxH = (ctx.resources.displayMetrics.heightPixels * 0.62f).toInt()
        val scroll = object : ScrollView(ctx) {
            override fun onMeasure(w: Int, h: Int) =
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST))
        }.apply {
            isVerticalScrollBarEnabled = false
            addView(body)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        fun caption(res: Int) = TextView(ctx).apply {
            text = ctx.getString(res).uppercase(Locale.getDefault())
            textSize = 11.5f
            letterSpacing = 0.08f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(sub)
            setPadding(dp(6), dp(16), 0, dp(8))
        }

        fun iconChip(icon: Int, tint: Int, size: Int) = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ColorUtils.setAlphaComponent(tint, 0x24))
            }
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
            addView(ImageView(ctx).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(tint)
                layoutParams = LinearLayout.LayoutParams(dp(size / 2), dp(size / 2))
            })
        }

        /** A wide row: icon chip, label and (optionally) why it is offered. */
        fun wideRow(icon: Int, label: String, why: String?, tint: Int, onClick: () -> Unit) =
            LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply { setColor(card); cornerRadius = dp(18).toFloat() }
                foreground = MenuSheets.roundedRipple(ctx, 18)
                isClickable = true
                setOnClickListener { run(onClick) }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                addView(iconChip(icon, tint, 36))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { marginStart = dp(12) }
                    addView(TextView(ctx).apply {
                        text = label; textSize = 14.5f; setTextColor(fg)
                        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                    })
                    if (!why.isNullOrEmpty()) addView(TextView(ctx).apply {
                        text = why; textSize = 12f; setTextColor(sub)
                        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                    })
                })
            }

        fun tile(icon: Int, label: String, onClick: () -> Unit) = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(2), dp(10), dp(2), dp(8))
            foreground = MenuSheets.roundedRipple(ctx, 18)
            isClickable = true
            setOnClickListener { run(onClick) }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(iconChip(icon, fg, 44))
            addView(TextView(ctx).apply {
                text = label; textSize = 11.5f; setTextColor(fg)
                gravity = Gravity.CENTER
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(6), 0, 0)
            })
        }

        // ---- «Для этой страницы» — filled when the page probe answers ----
        val contextBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }

        fun fillContext(facts: PageFacts?) {
            contextBox.removeAllViews()
            val t = activity.tabs.current ?: return
            val rows = ArrayList<View>()
            val myLang = Locale.getDefault().language
            // translate: the page says it is in another language — or is already translated
            if (t.translated) {
                actions["translate"]?.let {
                    rows += wideRow(it.first, ctx.getString(R.string.smart_original),
                        ctx.getString(R.string.smart_why_translated), 0xFF14B8A6.toInt(), it.third)
                }
            } else if (facts != null && facts.lang.isNotEmpty()) {
                val pageLang = facts.lang.substringBefore('-')
                if (pageLang.length in 2..3 && pageLang != myLang) actions["translate"]?.let {
                    val name = Locale.forLanguageTag(pageLang).getDisplayLanguage(Locale.getDefault())
                    rows += wideRow(it.first, ctx.getString(it.second),
                        ctx.getString(R.string.smart_why_lang, name), 0xFF14B8A6.toInt(), it.third)
                }
            }
            // reader: an article long enough to be worth it (~1000 characters a minute)
            if (facts != null && (facts.article && facts.textLen > 2500 || facts.textLen > 6000)) {
                actions["reader"]?.let {
                    val minutes = (facts.textLen / 1000).coerceAtLeast(1)
                    rows += wideRow(it.first, ctx.getString(it.second),
                        ctx.getString(R.string.smart_why_article, minutes), 0xFFE0A526.toInt(), it.third)
                }
            }
            // floating player: something is playing right now
            if (t.mediaPlaying || facts?.video == true) {
                actions["floating"]?.let {
                    rows += wideRow(it.first, ctx.getString(it.second),
                        ctx.getString(R.string.smart_why_video), 0xFFE8577A.toInt(), it.third)
                }
            }
            if (rows.isEmpty()) { contextBox.visibility = View.GONE; return }
            contextBox.addView(caption(R.string.smart_for_page))
            rows.forEach { contextBox.addView(it) }
            if (contextBox.visibility != View.VISIBLE) {
                contextBox.visibility = View.VISIBLE
                contextBox.alpha = 0f
                contextBox.animate().alpha(1f).setDuration(180).start()
            }
        }

        // ---- «Часто используете» ----
        val frequent = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        frequent.addView(caption(R.string.smart_frequent))
        val ids = MenuUsage.top(8, actions.keys, DEFAULT_FREQUENT)
        ids.chunked(4).forEach { chunk ->
            val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            chunk.forEach { id ->
                val a = actions.getValue(id)
                line.addView(tile(a.first, ctx.getString(a.second), a.third))
            }
            // keep the columns aligned when the last line is short
            repeat(4 - chunk.size) {
                line.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            }
            frequent.addView(line)
        }

        // ---- search results (replace both sections while typing) ----
        val results = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(10), 0, 0)
        }
        data class Entry(val icon: Int, val label: String, val run: () -> Unit)
        val all = actions.values.map { Entry(it.first, ctx.getString(it.second), it.third) } +
            MenuCustom.load().map { c -> Entry(MenuCustom.iconRes(ctx, c.icon), c.title) { MenuCustom.run(activity, c) } }

        fun renderSearch(q: String) {
            val query = q.trim()
            val searching = query.isNotEmpty()
            contextBox.visibility = if (searching || contextBox.childCount == 0) View.GONE else View.VISIBLE
            frequent.visibility = if (searching) View.GONE else View.VISIBLE
            results.visibility = if (searching) View.VISIBLE else View.GONE
            results.removeAllViews()
            if (!searching) return
            val hits = all.filter { it.label.contains(query, ignoreCase = true) }
                .sortedBy { if (it.label.startsWith(query, ignoreCase = true)) 0 else 1 }
            if (hits.isEmpty()) {
                results.addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.smart_nothing)
                    textSize = 14f; setTextColor(sub)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(18), 0, dp(18))
                })
            } else hits.forEach { results.addView(wideRow(it.icon, it.label, null, accent, it.run)) }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = renderSearch(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        body.addView(contextBox)
        body.addView(frequent)
        body.addView(results)

        // ---- navigation row ----
        val navRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        fun navBtn(icon: Int, desc: Int, enabled: Boolean, onClick: () -> Unit) = ImageView(ctx).apply {
            setImageResource(icon)
            contentDescription = ctx.getString(desc)
            imageTintList = ColorStateList.valueOf(fg)
            scaleType = ImageView.ScaleType.CENTER
            alpha = if (enabled) 1f else 0.35f
            isEnabled = enabled
            foreground = MenuSheets.roundedRipple(ctx, 16)
            setOnClickListener { run(onClick) }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        }
        val wv = tab?.webView
        navRow.addView(navBtn(R.drawable.ic_back, R.string.smart_back, onPage) { activity.navBack() })
        navRow.addView(navBtn(R.drawable.ic_forward, R.string.nav_forward, wv?.canGoForward() == true) { activity.navForward() })
        navRow.addView(navBtn(R.drawable.ic_reload, R.string.nav_reload, onPage) { activity.navReload() })
        navRow.addView(navBtn(R.drawable.ic_star_add, R.string.add_bookmark, onPage) { activity.addBookmark() })
        navRow.addView(navBtn(R.drawable.ic_share, R.string.nav_share, onPage) { activity.shareCurrent() })
        root.addView(View(ctx).apply {
            setBackgroundColor(ColorUtils.setAlphaComponent(fg, 0x14))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
                .apply { topMargin = dp(8) }
        })
        root.addView(navRow)

        sheet.setContentView(root)
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }
        sheet.show()

        // what the page suggests: known facts at once, the probe refines them
        fillContext(null)
        if (onPage && wv != null) {
            try {
                wv.evaluateJavascript(PROBE) { raw ->
                    if (!sheet.isShowing) return@evaluateJavascript
                    val facts = parseFacts(raw)
                    fillContext(facts)
                    renderSearch(search.text?.toString().orEmpty())
                }
            } catch (_: Throwable) {}
        }
    }

    private fun parseFacts(raw: String?): PageFacts? = try {
        // evaluateJavascript hands back a JSON string literal holding our JSON
        val inner = JSONTokener(raw ?: "null").nextValue() as? String ?: return null
        val o = JSONObject(inner)
        if (!o.has("len")) null
        else PageFacts(o.optString("lang"), o.optInt("len"), o.optBoolean("article"), o.optBoolean("video"))
    } catch (_: Throwable) { null }
}
