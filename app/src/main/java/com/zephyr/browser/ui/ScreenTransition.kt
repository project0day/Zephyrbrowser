package com.zephyr.browser.ui

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import com.zephyr.browser.R

/**
 * How an activity enters and leaves, decided by whoever opens it.
 *
 * From the browser a panel rises from the bottom and sinks back down. Opened
 * from Settings, the same panel is one more settings screen: it comes in from
 * the right and goes back to the right, like every screen around it.
 */
object ScreenTransition {

    private const val EXTRA = "zephyr.transition"
    private const val SCREEN = "screen"

    /** Starts [intent] as a screen: in from the right, and back out to the right on finish. */
    fun open(from: Activity, intent: Intent) {
        intent.putExtra(EXTRA, SCREEN)
        from.startActivity(intent,
            ActivityOptions.makeCustomAnimation(from, R.anim.screen_in, R.anim.screen_out).toBundle())
    }

    /** The exit that matches how [activity] was opened; call right after super.finish(). */
    @Suppress("DEPRECATION")
    fun finish(activity: Activity) {
        if (activity.intent?.getStringExtra(EXTRA) == SCREEN)
            activity.overridePendingTransition(R.anim.screen_in_back, R.anim.screen_out_back)
        else
            activity.overridePendingTransition(R.anim.hold, R.anim.panel_out)
    }
}
