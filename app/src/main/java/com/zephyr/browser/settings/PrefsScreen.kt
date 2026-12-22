package com.zephyr.browser.settings

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.fragment.app.Fragment

/**
 * A settings screen: a toolbar with [title] over a scrolling column that
 * [build] fills. Screens that show one part of a larger area take that part
 * as the [section] argument, so one class owns the area and its sub-screens.
 */
abstract class PrefsScreen : Fragment() {

    companion object {
        const val ARG_SECTION = "section"

        fun <T : PrefsScreen> T.withSection(section: String?): T = apply {
            if (section != null) arguments = Bundle().apply { putString(ARG_SECTION, section) }
        }
    }

    protected val section: String? get() = arguments?.getString(ARG_SECTION)
    protected val settings: SettingsActivity? get() = activity as? SettingsActivity

    /** The column [build] fills; set while the view exists. */
    protected var column: LinearLayout? = null
        private set

    protected abstract fun title(ctx: Context): String
    protected abstract fun build(ctx: Context, col: LinearLayout)

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val act = settings ?: return View(context)
        val ctx = requireContext()
        val root = act.buildScreen(title(ctx))
        val col = SettingsUi.screen(ctx)
        root.addView(SettingsUi.scrollOf(col), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        column = col
        build(ctx, col)
        return root
    }

    override fun onDestroyView() {
        column = null
        super.onDestroyView()
    }

    /** Re-fills the screen in place after a choice that changes several rows; keeps the scroll. */
    protected fun rebuild() {
        val col = column ?: return
        if (!isAdded) return
        val scroll = SettingsUi.scrollOf(col)
        val y = scroll.scrollY
        col.removeAllViews()
        build(requireContext(), col)
        SettingsUi.autoGroup(col)
        scroll.post { scroll.scrollTo(0, y) }
    }

    /** A row that opens the settings screen [screen]. */
    protected fun navRow(ctx: Context, icon: Int, title: String, summary: String, screen: String): View =
        SettingsUi.clickRowSummary(ctx, icon, title, summary) { settings?.openScreen(screen) }

    protected fun navRow(ctx: Context, icon: Int, titleRes: Int, summaryRes: Int, screen: String): View =
        navRow(ctx, icon, ctx.getString(titleRes), ctx.getString(summaryRes), screen)

    protected fun header(ctx: Context, titleRes: Int): View = SettingsUi.sectionHeader(ctx, ctx.getString(titleRes))
}
