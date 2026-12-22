package com.zephyr.browser

import android.content.Context
import android.content.Intent

/**
 * The browser's own way into [MainActivity].
 *
 * MainActivity is exported (launcher, links), so any app can send it an
 * intent. Commands such as «open this panel» or «open this saved file» must
 * come only from the browser itself, so they go through the non-exported
 * alias `.InternalEntry` (see the manifest): only this app can start it, and
 * MainActivity trusts an intent's extras only when it arrived that way.
 */
object InternalEntry {

    private const val CLASS = "com.zephyr.browser.InternalEntry"

    /** An intent to MainActivity that it will treat as the browser's own. */
    fun intent(ctx: Context): Intent = Intent().setClassName(ctx.packageName, CLASS)

    fun isInternal(intent: Intent?): Boolean = intent?.component?.className == CLASS
}
