package com.zephyr.browser.panels

import android.widget.LinearLayout

/**
 * v1.9.23: what a panel fragment may ask of the activity hosting it.
 *
 * [actionSlot] is the end of the toolbar, level with the back button: a panel
 * puts its own actions there (Downloads: «Выбрать» and ⋮) instead of spending a
 * row of the screen on them, and clears it in onDestroyView.
 */
interface PanelHost {
    val actionSlot: LinearLayout
}
