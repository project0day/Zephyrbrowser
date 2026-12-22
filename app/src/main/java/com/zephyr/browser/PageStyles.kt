package com.zephyr.browser

import android.webkit.WebView
import android.widget.Toast
import com.zephyr.browser.ui.MenuSheets
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The user's own styles per site, and the page looks. */
internal class PageStyles(private val activity: MainActivity) {

    /** host → user CSS (enabled only); refreshed async like the domain-settings cache. */
    @Volatile private var styleCache = mapOf<String, String>()

    fun refreshSiteStylesAsync() {
        val ctx = activity.applicationContext
        activity.ioScope.launch {
            try {
                val map = HashMap<String, String>()
                for (s in ctx.db.siteStyleDao().allOnce()) {
                    if (s.enabled && s.css.isNotBlank()) map[s.domain] = s.css
                }
                styleCache = map
            } catch (_: Exception) {}
        }
    }

    fun injectSiteStyle(view: WebView, url: String) {
        val host = Urls.domainOf(url).removePrefix("www.")
        if (host.isEmpty()) return
        val css = styleCache[host] ?: return
        view.evaluateJavascript("(function(){try{" +
            "var s=document.getElementById('__zephyrUserStyle');" +
            "if(!s){s=document.createElement('style');s.id='__zephyrUserStyle';" +
            "(document.head||document.documentElement).appendChild(s);}" +
            "s.textContent=" + JSONObject.quote(css) + ";" +
            "}catch(e){}})();", null)
    }

    /** Menu → "Site styles": editor sheet for the current domain. */
    fun openSiteStyles() {
        val tab = activity.tabs.current ?: return
        val url = tab.webView?.url ?: tab.pageUrlSnapshot
        val host = Urls.domainOf(url).removePrefix("www.")
        if (host.isEmpty()) {
            Toast.makeText(activity, R.string.styles_need_site, Toast.LENGTH_SHORT).show()
            return
        }
        activity.ioScope.launch {
            val existing = try { activity.db.siteStyleDao().byDomain(host) } catch (_: Exception) { null }
            activity.main.post { MenuSheets.showSiteStyleEditor(activity, host, existing?.css ?: "") }
        }
    }

    /** Called by the style editor sheet: persists + live-applies the CSS. */
    fun saveSiteStyle(domain: String, css: String, enabled: Boolean, apply: Boolean) {
        activity.ioScope.launch {
            try {
                if (css.isBlank()) activity.db.siteStyleDao().delete(domain)
                else activity.db.siteStyleDao().insert(com.zephyr.browser.db.SiteStyleEntity(
                    domain = domain, css = css, enabled = enabled))
            } catch (_: Exception) {}
            refreshSiteStylesAsync()
        }
        if (apply) {
            val wv = activity.tabs.current?.webView ?: return
            // removal path: strip the tag, else inject/refresh
            if (css.isBlank() || !enabled) {
                wv.evaluateJavascript("(function(){try{var s=document.getElementById('__zephyrUserStyle');if(s)s.remove();}catch(e){}})();", null)
            } else {
                injectSiteStyle(wv, activity.tabs.current?.webView?.url ?: activity.tabs.current?.pageUrlSnapshot ?: "")
            }
        }
    }

    // →: video sniffer ----------------

    /** Live page-appearance switching — re-injects the CSS into the CURRENT page (was only
     *  applied on next load:). Unified — injects OR REMOVES the look CSS and syncs
     *  darkening + the WebView base color. The per-site override (tab.appearance) wins over
     *  the global. */
    fun applyPageAppearance(appearance: Int) {
        // appearance param kept for call-site compatibility; the EFFECTIVE value is
        // recomputed (per-site override beats the freshly-set global default)
        applyAppearanceLive()
    }

    /** Applies the effective appearance of the current tab RIGHT NOW. */
    fun applyAppearanceLive() {
        val tab = activity.tabs.current ?: return
        val wv = tab.webView ?: return
        val eff = activity.tabs.effectiveAppearance(tab)
        val js = Scripts.appearanceCss(eff).ifEmpty {
            // no filter → REMOVE the style tag so the page resets
            "(function(){try{var s=document.getElementById('__zephyrLook');if(s)s.remove();}catch(e){}})();"
        }
        wv.evaluateJavascript(js, null)
        // The palette (or none) switches on the open page at once
        wv.evaluateJavascript(PageTheme.liveJs(eff), null)
        try { activity.tabs.applySettingsFor(wv, tab) } catch (_: Exception) {}
    }


    /** The menu
     *  Appearance picker is PER-SITE — the choice lands in the site settings for the
     *  current domain; "as in settings" clears the override. On the home page the
     *  picker edits the GLOBAL default instead. FIX: the host now comes from the
     *  WebView's LIVE url — the old snapshot could still hold the previous page
     *  (google.com) right after a navigation, so the dialog named the wrong site. The
     *  home dialog also explains that it sets the default for ALL sites (that's why
     *  sepia chosen on Home later shows on YouTube). */
    fun showAppearancePicker() {
        // The confusing per-site dialog is replaced by the premium scope-aware
        // sheet: theme PREVIEW CARDS + explicit chips (This site only / All
        // sites).
        com.zephyr.browser.ui.MenuSheets.showAppearancePickerSheet(activity)
        return
    }

/** Writes the per-site appearance override for the current domain and applies it live. */
    fun setSiteAppearance(value: Int?) {
        val tab = activity.tabs.current ?: return
        // Same LIVE-url host resolution as the picker
        val liveUrl = tab.webView?.url ?: tab.pageUrlSnapshot.ifEmpty { tab.startUrl }
        val host = Urls.domainOf(liveUrl)
        if (host.isEmpty()) { Prefs.setPageAppearance(value ?: 0); applyAppearanceLive(); return }
        tab.appearance = value ?: -1
        activity.ioScope.launch {
            try {
                val dao = activity.db.domainSettingsDao()
                val existing = dao.byDomain(host)
                dao.insert((existing ?: com.zephyr.browser.db.DomainSettingsEntity(domain = host)).copy(appearance = value))
                activity.tabs.refreshDomainSettingsAsync()
            } catch (_: Exception) {}
        }
        applyAppearanceLive()
    }
}
