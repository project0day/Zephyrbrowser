package com.zephyr.browser.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.zephyr.browser.FaviconLoader
import com.zephyr.browser.R
import com.zephyr.browser.ThemePalette
import com.zephyr.browser.Urls
import com.zephyr.browser.db.AppDb
import com.zephyr.browser.db.BookmarkEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.room.withTransaction

/**
 * v1.9.25 (user: «на главном менять закладки местами»): the order of the
 * bookmarks, set by dragging. A row moves by its ≡ handle (at once) or by a
 * long press anywhere on it; the list scrolls by itself near its edges. The
 * order is the bookmarks' own `position`, so the home screen (both its row and
 * its grid) and the Bookmarks panel show the same order. Written when the
 * sheet closes, in one transaction.
 */
object BookmarkOrderSheet {

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** [onSaved] runs on the main thread after a changed order was written. */
    fun show(ctx: Context, onSaved: () -> Unit) {
        io.launch {
            val db = AppDb.get(ctx.applicationContext)
            val items = try { db.bookmarkDao().regular(Int.MAX_VALUE) } catch (_: Exception) { emptyList() }
            withContext(Dispatchers.Main) { if (items.isNotEmpty()) open(ctx, items.toMutableList(), onSaved) }
        }
    }

    private fun open(ctx: Context, items: MutableList<BookmarkEntity>, onSaved: () -> Unit) {
        fun dp(v: Int) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
        val sheetBg = ThemePalette.color(ctx, R.attr.zPopupBg, 0xFFFFFFFF.toInt())
        val onBg = ThemePalette.onColor(sheetBg)
        val onSoft = ThemePalette.onColor(sheetBg, 0.6f)
        val dark = ThemePalette.isDarkColor(sheetBg)
        val lifted = ThemePalette.mix(sheetBg, if (dark) Color.WHITE else Color.BLACK, 0.08f)
        val before = items.map { it.id }

        val d = BottomSheetDialog(ctx)
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        // the list is dragged with a finger — the sheet itself must not follow it
        d.behavior.isDraggable = false

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(sheetBg)
                cornerRadii = floatArrayOf(dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), 0f, 0f, 0f, 0f)
            }
            setPadding(dp(8), dp(14), dp(8), dp(8))
        }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(4), dp(4))
        }
        head.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.bm_order_title)
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onBg)
            })
            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.bm_order_hint)
                textSize = 13f
                setTextColor(onSoft)
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.done)
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            val accent = com.zephyr.browser.settings.SettingsUi.accent(ctx)
            setTextColor(accent)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = MenuSheets.roundedRipple(ctx, 18)
            setOnClickListener { d.dismiss() }
        })
        root.addView(head)

        val list = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        lateinit var touch: ItemTouchHelper

        class Holder(val row: LinearLayout, val icon: ImageView, val title: TextView, val host: TextView,
                     val handle: ImageView) : RecyclerView.ViewHolder(row)

        val adapter = object : RecyclerView.Adapter<Holder>() {
            override fun getItemCount() = items.size

            @SuppressLint("ClickableViewAccessibility")
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(60)
                    setPadding(dp(12), dp(8), dp(4), dp(8))
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                val icon = ImageView(ctx)
                row.addView(icon, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(14) })
                val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                val title = TextView(ctx).apply {
                    textSize = 15f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(onBg)
                }
                val host = TextView(ctx).apply {
                    textSize = 12.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(onSoft)
                }
                texts.addView(title)
                texts.addView(host)
                row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val handle = ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_drag_handle)
                    imageTintList = ColorStateList.valueOf(onSoft)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                    contentDescription = ctx.getString(R.string.bm_order_title)
                }
                row.addView(handle, LinearLayout.LayoutParams(dp(48), dp(48)))
                val h = Holder(row, icon, title, host, handle)
                // the handle starts a drag at once; the rest of the row by a long press
                handle.setOnTouchListener { _, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) touch.startDrag(h)
                    false
                }
                return h
            }

            override fun onBindViewHolder(h: Holder, position: Int) {
                val b = items[position]
                h.title.text = b.title.ifEmpty { Urls.domainOf(b.url) }
                h.host.text = Urls.domainOf(b.url)
                h.icon.setImageBitmap(FaviconLoader.load(ctx, b.url, b.title))
            }
        }
        list.adapter = adapter

        touch = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val a = from.bindingAdapterPosition
                val b = to.bindingAdapterPosition
                if (a < 0 || b < 0) return false
                items.add(b, items.removeAt(a))
                adapter.notifyItemMoved(a, b)
                return true
            }

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}

            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, state: Int) {
                super.onSelectedChanged(vh, state)
                if (state == ItemTouchHelper.ACTION_STATE_DRAG && vh != null) {
                    vh.itemView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    vh.itemView.background = GradientDrawable().apply { setColor(lifted); cornerRadius = dp(14).toFloat() }
                    vh.itemView.elevation = dp(6).toFloat()
                }
            }

            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                vh.itemView.background = null
                vh.itemView.elevation = 0f
            }
        })
        touch.attachToRecyclerView(list)

        // tall enough for a long list, never taller than the screen allows
        val maxH = (ctx.resources.displayMetrics.heightPixels * 0.78f).toInt()
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            minOf(maxH, dp(64) * items.size + dp(8))))

        d.setContentView(root)
        d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        d.window?.let { w ->
            try {
                w.navigationBarColor = sheetBg
                if (android.os.Build.VERSION.SDK_INT >= 29) w.isNavigationBarContrastEnforced = false
            } catch (_: Throwable) {}
        }
        d.setOnDismissListener {
            val order = items.map { it.id }
            if (order == before) return@setOnDismissListener
            io.launch {
                try {
                    val db = AppDb.get(ctx.applicationContext)
                    db.withTransaction {
                        order.forEachIndexed { i, id -> db.bookmarkDao().updatePosition(id, i) }
                    }
                } catch (_: Exception) {}
                withContext(Dispatchers.Main) { onSaved() }
            }
        }
        d.show()
    }
}
