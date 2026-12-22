package com.zephyr.browser

import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import android.widget.CheckBox
import android.widget.Toast
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.flow.first

/** Links that belong to other apps. */
internal class ExternalApps(private val activity: MainActivity) {

    fun handleUrlLoading(view: WebView, uri: Uri): Boolean {
        val url = uri.toString()
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme == "http" || scheme == "https") {
            // Greasy Fork's «Install» — a userscript, offered for installing
            if (com.zephyr.browser.userscripts.ScriptInstaller.isUserScriptUrl(url)) {
                activity.scriptUi.offerUserscriptInstall(url); return true
            }
            return maybeAppLink(url)
        }
        if (activity.browserClient.isExternalScheme(uri)) {
            handleExternal(uri)
            return true
        }
        return false
    }

    /**  hosts the user opened IN THE BROWSER this session. Picking "Open in
     *  browser" memorizes the host until the app restarts, so the redirect chain
     * right after the choice (youtube.com → consent.youtube.com / m.youtube.com)
     * can no longer re-trigger the ask-dialog a second time. */
    private val appLinkSessionBrowser = HashSet<String>()

    private fun maybeAppLink(url: String): Boolean {
        if (Prefs.openInApps == 1) return false
        val host = Urls.domainOf(url)
        if (host.isEmpty()) return false
        // Browser chosen for this host (or a parent) this session → straight to the WebView
        if (appLinkSessionBrowser.any { host == it || host.endsWith(".$it") }) return false
        // always hosts
        for (h in Prefs.appLinkAlways) {
            if (host == h || host.endsWith(".$h")) {
                launchExternalFor(url)
                return true
            }
        }
        for (h in Prefs.appLinkNever) {
            if (host == h || host.endsWith(".$h")) return false
        }
        val curated = activity.browserClient.isCuratedAppHost(host, url)
        val handler = activity.browserClient.findAppHandler(url)
        if (curated || handler != null) {
            if (Prefs.openInApps == 2) {
                launchExternalFor(url)
                return true
            }
            showOpenInAppDialog(url, host, handler)
            return true
        }
        return false
    }

    private fun launchExternalFor(url: String): Boolean {
        val uri = Uri.parse(url)
        val pair = activity.browserClient.externalIntent(uri) ?: return false
        return try {
            activity.startActivity(pair.first)
            true
        } catch (e: android.content.ActivityNotFoundException) {
            val fb = pair.second
            if (fb != null) {
                activity.navigate(fb)
                true
            } else {
                Toast.makeText(activity, R.string.app_not_found, Toast.LENGTH_SHORT).show()
                false
            }
        }
    }

    private fun showOpenInAppDialog(url: String, host: String, pkg: String?) {
        val appLabel = try {
            pkg?.let { activity.packageManager.getApplicationLabel(activity.packageManager.getApplicationInfo(it, 0)).toString() }
        } catch (_: Exception) { null } ?: activity.getString(R.string.external_app)
        val box = CheckBox(activity).apply {
            text = activity.getString(R.string.dont_ask_again)
            setPadding(activity.dp(8), activity.dp(8), activity.dp(8), 0)
        }
        ZDialogBuilder(activity)
            .setTitle(activity.getString(R.string.open_in_app_title, host))
            .setMessage(activity.getString(R.string.open_in_app_msg, appLabel))
            .setView(box)
            .setPositiveButton(R.string.always) { _, _ ->
                Prefs.toggleAppLinkAlways(host, true)
                launchExternalFor(url)
            }
            .setNegativeButton(R.string.open_once) { _, _ -> launchExternalFor(url) }
            .setNeutralButton(R.string.open_in_browser) { _, _ ->
                if (box.isChecked) Prefs.toggleAppLinkNever(host, true)
                else appLinkSessionBrowser.add(host)   // Session memory — no re-ask
                activity.navigate(url)
            }
            .show()
    }

    private fun handleExternal(uri: Uri) {
        val pair = activity.browserClient.externalIntent(uri) ?: return
        try {
            activity.startActivity(pair.first)
        } catch (_: Exception) {
            // FIX (user: Play page → "open in app" → the microG Companion page
            // opened instead of the app). Play pages pin their intent:// links
            // to com.android.vending. When that package is missing or cannot
            // handle the link (microG Companion, no Play Store), the fallback
            // below opened market://details?id=com.android.vending — the store
            // page of the PLAY STORE itself, the real app id lost. First try
            // the very same link unpinned: any app that handles it (alternative
            // stores for market://details?id=<app>) gets it via the chooser.
            if (pair.first.`package` != null) {
                val unpinned = Intent(pair.first).setPackage(null)
                try {
                    activity.startActivity(unpinned)
                    return
                } catch (_: Exception) {}
            }
            val fallback = UrlPolicy.webOrNull(pair.second)
            if (fallback != null) {
                activity.navigate(fallback)
            } else {
                // try market for package of intent://
                val pkg = pair.first.`package`
                    ?: (pair.first.getStringExtra("browser_fallback_url")?.let { null })
                if (pkg != null) {
                    try {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
                        return
                    } catch (_: Exception) {}
                }
                Toast.makeText(activity, R.string.app_not_found, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
