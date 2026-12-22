package com.zephyr.browser

import android.net.Uri
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

/**
 * Element hiding: puts the filter lists' `##` rules for the page's host into one
 * `<style>` element of the document. The CSS is built off the main thread and
 * cached per host by the engine; applying it again to the same document is a
 * no-op, so every WebView (on screen or not) can call it at first paint and at
 * load end.
 */
object CosmeticFilter {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun apply(view: WebView, pageUrl: String) {
        if (!pageUrl.startsWith("http")) return
        val host = try { Uri.parse(pageUrl).host?.lowercase(Locale.ROOT) } catch (_: Exception) { null } ?: return
        scope.launch {
            val css = AdBlockManager.elementHideCss(host)
            if (css.isEmpty()) return@launch
            val js = "(function(){try{var d=document,s=d.getElementById('zephyr-eh'),c=" + JSONObject.quote(css) +
                ";if(!s){s=d.createElement('style');s.id='zephyr-eh';(d.head||d.documentElement).appendChild(s);}" +
                "if(s.textContent!==c)s.textContent=c;}catch(e){}})();"
            withContext(Dispatchers.Main) {
                // the view may have moved on to another site while the CSS was built
                val now = try { view.url } catch (_: Exception) { null } ?: return@withContext
                if (Uri.parse(now).host?.lowercase(Locale.ROOT) == host) view.evaluateJavascript(js, null)
            }
        }
    }
}
