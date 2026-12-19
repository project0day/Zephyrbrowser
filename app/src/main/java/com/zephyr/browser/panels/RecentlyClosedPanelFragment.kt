package com.zephyr.browser.panels

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.zephyr.browser.FaviconLoader
import com.zephyr.browser.MainActivity
import com.zephyr.browser.R
import com.zephyr.browser.RecentlyClosed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v1.9.27 (user: «как у Kiwi — окно как История, недавно закрытые с иконками,
 * тапаю — там же открывается страница на весь экран»): the closed tabs as a
 * panel of their own, laid out like History. A tap reopens the TAB (its place,
 * group and, while the process lives, its Back history — see RecentlyClosed) in
 * the browser, which comes to the front; a swipe drops one entry; «Очистить» in
 * the toolbar drops them all.
 */
class RecentlyClosedPanelFragment : Fragment() {

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var list: LinearLayout
    private var clearBtn: TextView? = null

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val ctx = requireContext()
        list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(16))
        }
        return ScrollView(ctx).apply {
            isFillViewport = true
            addView(list)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        (activity as? PanelHost)?.actionSlot?.addView(TextView(ctx).apply {
            setText(R.string.rc_clear)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(PanelUi.accent(ctx))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = PanelUi.ripple(ctx)
            setOnClickListener { RecentlyClosed.clear(ctx); render() }
        }.also { clearBtn = it })
        render()
    }

    override fun onDestroyView() {
        clearBtn?.let { (it.parent as? ViewGroup)?.removeView(it) }
        clearBtn = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        io.cancel()
        super.onDestroy()
    }

    private fun render() {
        val ctx = context ?: return
        list.removeAllViews()
        val entries = RecentlyClosed.all(ctx)
        clearBtn?.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
        if (entries.isEmpty()) { list.addView(emptyState(ctx)); return }
        for (e in entries) list.addView(card(ctx, e))
    }

    private fun card(ctx: android.content.Context, e: RecentlyClosed.Entry): View {
        val tile = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(PanelUi.themedColor(ctx, R.attr.colorSurfaceVariant, 0xFFF1F3F4.toInt()))
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(14) }
            clipToOutline = true
            addView(ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }.also { iv ->
                val hit = FaviconLoader.cached(e.url)
                if (hit != null && !FaviconLoader.isLetter(e.url)) iv.setImageBitmap(hit)
                else {
                    iv.setImageBitmap(FaviconLoader.letterAvatar(e.url, e.title))
                    val app = ctx.applicationContext
                    io.launch {
                        val b = FaviconLoader.loadOrFetch(app, e.url, e.title)
                        withContext(Dispatchers.Main) { if (b != null) iv.setImageBitmap(b) }
                    }
                }
            })
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(11), dp(12), dp(11))
            background = PanelUi.cardBg(ctx)
            isClickable = true
            isFocusable = true
            clipToOutline = true
            foreground = PanelUi.ripple(ctx)
            setOnClickListener { reopen(e) }
        }
        row.addView(tile)
        row.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(ctx).apply {
                text = e.title
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(PanelUi.themedColor(ctx, R.attr.colorOnSurface))
            })
            addView(TextView(ctx).apply {
                text = e.url.removePrefix("https://").removePrefix("http://")
                textSize = 12f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
                setTextColor(PanelUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
            })
        })
        row.addView(TextView(ctx).apply {
            text = android.text.format.DateUtils.getRelativeTimeSpanString(
                e.closedAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
                android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE)
            textSize = 12f
            setSingleLine(true)
            setPadding(dp(8), 0, 0, 0)
            setTextColor(PanelUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
        })
        val wrap = PanelUi.swipeable(ctx, row) { RecentlyClosed.take(ctx, e.id); render() }
        wrap.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        return wrap
    }

    /** The browser comes to the front and brings the tab back there (MainActivity.onResume). */
    private fun reopen(e: RecentlyClosed.Entry) {
        val ctx = context ?: return
        RecentlyClosed.pendingReopen = e.id
        startActivity(Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
        // same hardening as History: finish after the browser is on its way up
        val host = activity
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            try { host?.finish() } catch (_: Exception) {}
        }, 260)
    }

    private fun emptyState(ctx: android.content.Context): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(20), dp(56), dp(20), dp(56))
        addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(PanelUi.themedColor(ctx, R.attr.colorPrimaryContainer, 0x1F1A73E8.toInt()))
            }
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84))
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.im_recent)
                layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
                imageTintList = android.content.res.ColorStateList.valueOf(PanelUi.accent(ctx))
            })
        })
        addView(TextView(ctx).apply {
            setText(R.string.rc_empty)
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(PanelUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
            setPadding(0, dp(14), 0, 0)
        })
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
}
