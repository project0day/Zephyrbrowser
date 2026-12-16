package com.zephyr.browser.ui

import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zephyr.browser.Prefs

/**
 * v1.9.22 (user: one theme for every window): the app's single dialog builder.
 * Material dialogs colour their buttons with the XML theme's colorPrimary, which
 * cannot follow a runtime accent (the user's accent or a custom theme's). This
 * builder creates the dialog, then gives its buttons the accent — every dialog
 * of the app goes through it, so none is left in the base-theme colour.
 */
class ZDialogBuilder(context: Context) : MaterialAlertDialogBuilder(context) {

    override fun create(): AlertDialog {
        val dialog = super.create()
        val accent = Prefs.customAccent
        if (accent != 0) {
            // builds the content now (show() then reuses it), so the buttons exist
            dialog.create()
            for (which in BUTTONS) {
                val b = dialog.getButton(which) ?: continue
                b.setTextColor(accent)
                (b as? MaterialButton)?.rippleColor =
                    ColorStateList.valueOf((accent and 0x00FFFFFF) or 0x33000000)
            }
        }
        return dialog
    }

    private companion object {
        val BUTTONS = intArrayOf(
            DialogInterface.BUTTON_POSITIVE,
            DialogInterface.BUTTON_NEGATIVE,
            DialogInterface.BUTTON_NEUTRAL,
        )
    }
}
