package com.zephyr.browser.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import com.zephyr.browser.Prefs

/**
 * v1.9.22 (setting «Вибрация-отклик»): the app's one entry for touch feedback.
 * Goes through View.performHapticFeedback — no permission, and the system's own
 * "touch feedback" setting is honored as well as ours.
 */
object Haptics {

    /** A gesture passed its point of no return (edge swipe armed, pull armed). */
    fun tick(v: View?) = play(v,
        if (Build.VERSION.SDK_INT >= 27) HapticFeedbackConstants.KEYBOARD_PRESS
        else HapticFeedbackConstants.VIRTUAL_KEY)

    /** An action happened (tab closed, page refreshed). */
    fun confirm(v: View?) = play(v,
        if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
        else HapticFeedbackConstants.VIRTUAL_KEY)

    /** A long press opened something. */
    fun longPress(v: View?) = play(v, HapticFeedbackConstants.LONG_PRESS)

    private fun play(v: View?, kind: Int) {
        if (!Prefs.haptics || v == null) return
        try { v.performHapticFeedback(kind) } catch (_: Exception) {}
    }
}
