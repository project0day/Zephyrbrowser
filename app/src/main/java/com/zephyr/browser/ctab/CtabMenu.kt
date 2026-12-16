package com.zephyr.browser.ctab

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.ai.AiUi
import com.zephyr.browser.ui.MenuSheets

/**
 * v1.9.23 (user: «в мини-браузере выпадающее меню из четырёх пунктов —
 * сделай красивее и добавь опций, перевод страницы точно нужен»).
 *
 * The in-app browser's menu: a rounded card dropping from the ⋮ button —
 * the page's navigation as a row of icons on top, then the actions, the hand
 * over to the real browser first and highlighted. What is shown is decided by
 * the caller ([Item]); this class only draws it.
 */
class CtabMenu(private val ctx: Context) {

    /** A navigation icon in the top row. */
    data class Nav(val icon: Int, val label: Int, val enabled: Boolean = true, val run: () -> Unit)

    /** A line in the list. [checked] non-null draws a check mark state. */
    data class Item(
        val icon: Int,
        val title: String,
        val hint: String? = null,
        val checked: Boolean? = null,
        val accent: Boolean = false,
        val run: () -> Unit,
    )

    private fun dp(v: Int) = MenuSheets.dp(ctx, v)

    fun show(anchor: View, nav: List<Nav>, items: List<Item>) {
        val surface = MenuSheets.themedColor(ctx, R.attr.zPopupBg)
        val fg = MenuSheets.themedColor(ctx, R.attr.colorOnSurface)
        val fgVar = MenuSheets.themedColor(ctx, R.attr.colorOnSurfaceVariant)
        val accent = Prefs.accentOrDefault(MenuSheets.themedColor(ctx, R.attr.colorPrimary))

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(surface)
                setStroke(dp(1), ColorUtils.setAlphaComponent(fgVar, 0x22))
            }
            elevation = dp(12).toFloat()
            clipToOutline = true
        }
        lateinit var popup: PopupWindow

        // ---- navigation row ----
        val navRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), dp(4))
        }
        for (n in nav) {
            navRow.addView(ImageButton(ctx).apply {
                setImageResource(n.icon)
                contentDescription = ctx.getString(n.label)
                imageTintList = ColorStateList.valueOf(fg)
                alpha = if (n.enabled) 1f else 0.3f
                isEnabled = n.enabled
                background = AiUi.ripple(ctx, borderless = true)
                setOnClickListener { popup.dismiss(); n.run() }
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        card.addView(navRow)
        card.addView(View(ctx).apply { setBackgroundColor(ColorUtils.setAlphaComponent(fgVar, 0x26)) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply {
                marginStart = dp(16); marginEnd = dp(16); bottomMargin = dp(4)
            })

        // ---- the actions ----
        for (it in items) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(4), dp(14), dp(4))
                minimumHeight = dp(50)
                background = AiUi.ripple(ctx, borderless = false)
                setOnClickListener { _ -> popup.dismiss(); it.run() }
            }
            // the icon sits in a soft tile — the accent one for the hand-over
            row.addView(ImageView(ctx).apply {
                setImageResource(it.icon)
                imageTintList = ColorStateList.valueOf(if (it.accent) Color.WHITE else fg)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(8), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(if (it.accent) accent else ColorUtils.setAlphaComponent(fgVar, 0x1C))
                }
            }, LinearLayout.LayoutParams(dp(38), dp(38)))
            val texts = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(8), 0)
            }
            texts.addView(TextView(ctx).apply {
                text = it.title
                textSize = 15f
                setTextColor(if (it.accent) accent else fg)
                if (it.accent) typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
            })
            if (!it.hint.isNullOrEmpty()) texts.addView(TextView(ctx).apply {
                text = it.hint
                textSize = 12f
                setTextColor(fgVar)
                maxLines = 1
            })
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (it.checked != null) row.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = ColorStateList.valueOf(accent)
                visibility = if (it.checked) View.VISIBLE else View.INVISIBLE
            }, LinearLayout.LayoutParams(dp(20), dp(20)))
            card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(6); marginEnd = dp(6)
            })
        }

        popup = PopupWindow(card, dp(292), ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(12).toFloat()
            animationStyle = android.R.style.Animation_Dialog
            isOutsideTouchable = true
        }
        popup.showAsDropDown(anchor, -dp(4), -anchor.height + dp(4), Gravity.END)
    }
}
