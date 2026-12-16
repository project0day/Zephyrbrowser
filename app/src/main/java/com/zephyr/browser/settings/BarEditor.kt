package com.zephyr.browser.settings

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.ui.BarLayout
import com.zephyr.browser.ui.ZDialogBuilder

/**
 * v1.9.23: the browser bar editor (user: «чтобы можно было всё под себя
 * кастомизировать из иконок»). A preview of the bar, two ready layouts, and
 * the items in order — move, remove, add. Every change is saved at once
 * through [BarLayout.save]; the browser lays itself out again when it returns
 * to the front.
 */
object BarEditor {

    fun show(ctx: Context, onChanged: () -> Unit) {
        val dialog = BottomSheetDialog(ctx)
        var items = BarLayout.items().toMutableList()
        val fg = SettingsUi.themedColor(ctx, R.attr.colorOnSurface)
        val fgVar = SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant)

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), ctx.dp(20))
        }
        col.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.bar_editor_title)
            textSize = 18f
            setTextColor(fg)
            setPadding(ctx.dp(4), ctx.dp(8), 0, ctx.dp(12))
        })

        val preview = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
            background = GradientDrawable().apply {
                cornerRadius = ctx.dp(14).toFloat()
                setColor(SettingsUi.themedColor(ctx, R.attr.zToolbar))
                setStroke(ctx.dp(1), (fgVar and 0x00FFFFFF) or 0x33000000)
            }
        }
        col.addView(preview)

        val presets = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ctx.dp(12), 0, ctx.dp(4))
        }
        col.addView(presets)

        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)

        val addRow = SettingsUi.clickRow(ctx, R.drawable.ic_add, ctx.getString(R.string.bar_add_button)) {}
        col.addView(addRow)

        fun icon(res: Int, tint: Int, size: Int) = ImageView(ctx).apply {
            setImageResource(res)
            imageTintList = ColorStateList.valueOf(tint)
            layoutParams = LinearLayout.LayoutParams(ctx.dp(size), ctx.dp(size))
        }

        lateinit var render: () -> Unit

        fun commit(next: List<String>) {
            items = BarLayout.normalize(next).toMutableList()
            BarLayout.save(items)
            onChanged()
            render()
        }

        fun smallBtn(res: Int, desc: Int, enabled: Boolean, onClick: () -> Unit) = ImageButton(ctx).apply {
            setImageResource(res)
            contentDescription = ctx.getString(desc)
            background = null
            imageTintList = ColorStateList.valueOf(fgVar)
            alpha = if (enabled) 1f else 0.25f
            isEnabled = enabled
            layoutParams = LinearLayout.LayoutParams(ctx.dp(40), ctx.dp(40))
            setOnClickListener { onClick() }
        }

        render = {
            // preview: the bar as it will look — the field stretches like the real one
            preview.removeAllViews()
            for (id in items) {
                val meta = BarLayout.meta(id) ?: continue
                if (id == BarLayout.PILL) {
                    preview.addView(FrameLayout(ctx).apply {
                        background = GradientDrawable().apply {
                            cornerRadius = ctx.dp(18).toFloat()
                            setColor((fgVar and 0x00FFFFFF) or 0x1F000000)
                        }
                        layoutParams = LinearLayout.LayoutParams(0, ctx.dp(36), 1f).apply {
                            marginStart = ctx.dp(4); marginEnd = ctx.dp(4)
                        }
                        addView(TextView(ctx).apply {
                            text = ctx.getString(R.string.omnibox_hint)
                            textSize = 13f
                            maxLines = 1
                            setTextColor(fgVar)
                            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_lock, 0, 0, 0)
                            compoundDrawablePadding = ctx.dp(6)
                            compoundDrawableTintList = ColorStateList.valueOf(fgVar)
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(ctx.dp(10), 0, ctx.dp(10), 0)
                        }, FrameLayout.LayoutParams(-1, -1))
                    })
                } else {
                    preview.addView(icon(meta.icon, fgVar, 22).apply {
                        (layoutParams as LinearLayout.LayoutParams).apply { marginStart = ctx.dp(7); marginEnd = ctx.dp(7) }
                    })
                }
            }

            // ready layouts
            presets.removeAllViews()
            fun chip(label: Int, layout: String, bottom: Boolean) = TextView(ctx).apply {
                val on = items.joinToString(",") == BarLayout.normalize(layout.split(',')).joinToString(",") &&
                    Prefs.bottomSearchBar == bottom
                text = ctx.getString(label)
                textSize = 13f
                setTextColor(fg)
                setPadding(ctx.dp(14), ctx.dp(8), ctx.dp(14), ctx.dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = ctx.dp(18).toFloat()
                    if (on) setColor((fgVar and 0x00FFFFFF) or 0x33000000)
                    setStroke(ctx.dp(1), (fgVar and 0x00FFFFFF) or 0x55000000)
                }
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = ctx.dp(8) }
                setOnClickListener {
                    // the ready layout keeps the user's action buttons, in their order
                    val actions = items.filter { BarLayout.isAction(it) }
                    val base = layout.split(',').toMutableList()
                    base.addAll(base.indexOf(BarLayout.PILL) + 1, actions)
                    Prefs.setBottomSearchBar(bottom)
                    commit(base)
                }
            }
            presets.addView(chip(R.string.bar_preset_classic, BarLayout.CLASSIC, false))
            presets.addView(chip(R.string.bar_preset_thumb, BarLayout.THUMB, true))

            // the items in order
            list.removeAllViews()
            items.forEachIndexed { i, id ->
                val meta = BarLayout.meta(id) ?: return@forEachIndexed
                list.addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(ctx.dp(4), 0, 0, 0)
                    minimumHeight = ctx.dp(48)
                    addView(icon(meta.icon, fgVar, 22))
                    addView(TextView(ctx).apply {
                        text = ctx.getString(meta.label)
                        textSize = 15f
                        setTextColor(fg)
                        setPadding(ctx.dp(14), 0, 0, 0)
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    })
                    addView(smallBtn(R.drawable.ic_arrow_up, R.string.bar_move_left, i > 0) {
                        commit(items.toMutableList().apply { add(i - 1, removeAt(i)) })
                    })
                    addView(smallBtn(R.drawable.ic_arrow_down, R.string.bar_move_right, i < items.size - 1) {
                        commit(items.toMutableList().apply { add(i + 1, removeAt(i)) })
                    })
                    addView(smallBtn(R.drawable.ic_close, R.string.bar_remove, BarLayout.isRemovable(id)) {
                        commit(items.filter { it != id })
                    })
                })
            }

            // what can still be added: the fixed buttons taken off, and actions up to the limit
            val canAdd = listOf(BarLayout.HOME, BarLayout.TABS).filter { it !in items } +
                (if (items.count { BarLayout.isAction(it) } < BarLayout.MAX_ACTIONS)
                    BarLayout.ACTIONS.keys.filter { it !in items } else emptyList())
            addRow.visibility = if (canAdd.isEmpty()) View.GONE else View.VISIBLE
            addRow.setOnClickListener {
                val names = canAdd.map { ctx.getString(BarLayout.meta(it)!!.label) }.toTypedArray()
                ZDialogBuilder(ctx)
                    .setTitle(R.string.bar_add_button)
                    .setItems(names) { _, which ->
                        // new buttons go just before the menu
                        val next = items.toMutableList()
                        next.add(next.indexOf(BarLayout.MENU).coerceAtLeast(0), canAdd[which])
                        commit(next)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
        render()

        dialog.setContentView(android.widget.ScrollView(ctx).apply { addView(col) })
        dialog.show()
    }

    /** The bar in words, for the Settings row ("Поиск, Вкладки, Домой, Меню"). */
    fun summary(ctx: Context): String =
        BarLayout.items().mapNotNull { BarLayout.meta(it)?.let { m -> ctx.getString(m.label) } }.joinToString(", ")
}
