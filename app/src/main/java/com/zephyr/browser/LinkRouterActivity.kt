package com.zephyr.browser

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.zephyr.browser.ctab.CustomTabActivity

/**
 * v1.9.23: every http(s) link from outside lands here first, and nothing is
 * drawn. Two kinds of link arrive by the same ACTION_VIEW:
 *
 *  - a link an app hands to «the browser» → the browser ([MainActivity]),
 *    exactly as before;
 *  - a Custom Tab (the app's «in-app browser»: X, Telegram, Gmail… launch it
 *    with a session extra) → [CustomTabActivity], a light window inside the
 *    calling app's task. The browser's own tabs are not touched, and closing
 *    it lands back in the app (user: «ссылка из x.com открывается прямо в
 *    браузере, а должна во внутреннем, как в Kiwi»).
 *
 * This has to be a separate entry: MainActivity is singleTask, so starting it
 * at all already brings the browser's task to the front.
 */
class LinkRouterActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val src = intent
        try {
            if (src != null && isCustomTab(src) && Prefs.customTabs) {
                startActivity(Intent(src).setClass(this, CustomTabActivity::class.java))
            } else if (src != null) {
                // MainActivity tells a link from another app by its referrer;
                // the hop through here must not make every link look like ours
                val forward = Intent(src).setClass(this, MainActivity::class.java)
                if (!forward.hasExtra(Intent.EXTRA_REFERRER) && !forward.hasExtra(Intent.EXTRA_REFERRER_NAME)) {
                    forward.putExtra(Intent.EXTRA_REFERRER, referrer ?: Uri.parse("android-app://external"))
                }
                startActivity(forward)
            }
        } catch (_: Throwable) {}
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun isCustomTab(i: Intent): Boolean =
        i.action == Intent.ACTION_VIEW &&
            i.data?.scheme.let { it == "http" || it == "https" } &&
            i.hasExtra(EXTRA_SESSION)

    private companion object {
        /** androidx.browser.customtabs.CustomTabsIntent.EXTRA_SESSION */
        const val EXTRA_SESSION = "android.support.customtabs.extra.SESSION"
    }
}
