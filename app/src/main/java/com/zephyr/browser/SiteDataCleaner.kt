package com.zephyr.browser

import android.net.Uri
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebStorage

/**
 * v1.9.16 (user: «данные сайтов при очистке не очищаются»): one place that really
 * wipes a site — every stored origin of the domain (bare, www., sub-domains,
 * https and http: localStorage, IndexedDB, Cache Storage, service workers) and
 * every cookie, host-only AND domain-wide (`Domain=.example.com`, which is what
 * logins use). Android has no per-domain cookie API, so cookies are overwritten
 * as already expired with each attribute combination a site could have used.
 * Must be called on the main thread (WebView APIs).
 */
object SiteDataCleaner {

    /** "https://www.example.com/x" or "www.example.com" → "example.com". */
    fun baseDomain(urlOrHost: String): String? {
        val s = urlOrHost.trim()
        if (s.isEmpty()) return null
        val host = try { Uri.parse(if (s.contains("://")) s else "https://$s").host } catch (_: Exception) { null }
            ?: return null
        return host.lowercase().removePrefix("www.").takeIf { it.contains('.') }
    }

    fun clear(domain: String, done: (() -> Unit)? = null) {
        val ws = try { WebStorage.getInstance() } catch (_: Exception) { null }
        if (ws != null) {
            for (h in listOf(domain, "www.$domain")) for (sch in listOf("https://", "http://")) {
                try { ws.deleteOrigin(sch + h) } catch (_: Exception) {}
            }
            try {
                @Suppress("DEPRECATION")
                ws.getOrigins(object : ValueCallback<Map<*, *>> {
                    override fun onReceiveValue(value: Map<*, *>) {
                        for (k in value.keys) {
                            val origin = k as? String ?: continue
                            val host = baseDomain(origin) ?: continue
                            if (host == domain || host.endsWith(".$domain")) {
                                try { ws.deleteOrigin(origin) } catch (_: Exception) {}
                            }
                        }
                        done?.invoke()
                    }
                })
            } catch (_: Exception) { done?.invoke() }
        } else done?.invoke()
        clearCookies(domain)
    }

    fun clearCookies(domain: String) {
        try {
            val cm = CookieManager.getInstance()
            val dead = "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
            for (h in listOf(domain, "www.$domain")) for (sch in listOf("https://", "http://")) {
                val url = sch + h
                try {
                    val raw = cm.getCookie(url) ?: continue
                    for (part in raw.split(';')) {
                        val name = part.substringBefore('=', "").trim()
                        if (name.isEmpty()) continue
                        cm.setCookie(url, name + dead)
                        cm.setCookie(url, "$name$dead; Domain=$domain")
                        cm.setCookie(url, "$name$dead; Domain=.$domain")
                        if (sch == "https://") {
                            cm.setCookie(url, "$name$dead; Secure")
                            cm.setCookie(url, "$name$dead; Domain=.$domain; Secure")
                        }
                    }
                } catch (_: Exception) {}
            }
            try { cm.flush() } catch (_: Exception) {}
        } catch (_: Exception) {}
    }
}
