package com.zephyr.browser.userscripts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.app.NotificationCompat
import com.zephyr.browser.MainActivity
import com.zephyr.browser.R
import com.zephyr.browser.TabManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * What a userscript can ask of the browser — the Tampermonkey API beyond
 * the page.
 *
 *  - storage of its own (GmStore), the same on every site;
 *  - GM_xmlhttpRequest made BY THE BROWSER: no CORS, but only to the hosts the
 *    script declares with `@connect` (or the page's own host);
 *  - GM_registerMenuCommand: the script's buttons in the browser menu;
 *  - GM_notification, GM_setClipboard, GM_openInTab.
 *
 * A userscript runs in the page itself, so the page could call this bridge too.
 * Two things keep it out:
 *  1. every call carries the calling script's TOKEN — random, made once per run
 *     of the app (ScriptInjector.tokenFor), and only ever written into that
 *     script's own wrapper; a call without a known token does nothing;
 *  2. the token never passes through anything the page can replace: [BOOT] runs
 *     before any page script, binds this bridge's methods into a frozen object,
 *     pins it on `window.__zgm` (not writable, not configurable) and removes the
 *     bridge's own name — so the page cannot put a spy where the token goes.
 */
class GmBridge(
    private val activity: MainActivity,
    private val tab: TabManager.Tab,
    private val webView: WebView,
) {
    class Command(val script: String, val caption: String, val id: String)

    private val app: Context = activity.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun script(token: String?) = ScriptInjector.scriptForToken(token)

    /** Whether the script of [token] runs on [url] (its @match / @include / @exclude and site list). */
    @JavascriptInterface
    fun runs(token: String?, url: String?): Boolean = ScriptInjector.runsOn(token, url.orEmpty())

    @JavascriptInterface
    fun get(token: String?, key: String?): String? {
        val s = script(token) ?: return null
        return GmStore.get(app, s.id, key ?: return null)
    }

    @JavascriptInterface
    fun set(token: String?, key: String?, json: String?) {
        val s = script(token) ?: return
        GmStore.set(app, s.id, key ?: return, json ?: "null")
    }

    @JavascriptInterface
    fun del(token: String?, key: String?) {
        val s = script(token) ?: return
        GmStore.delete(app, s.id, key ?: return)
    }

    @JavascriptInterface
    fun list(token: String?): String {
        val s = script(token) ?: return "[]"
        return JSONArray(GmStore.keys(app, s.id)).toString()
    }

    /** [detailsJson]: {method, url, headers, data, timeout, anonymous}; the answer goes to callback [cb]. */
    @JavascriptInterface
    fun xhr(token: String?, detailsJson: String?, cb: String?) {
        val s = script(token) ?: return
        val pageUrl = tab.pageUrlSnapshot
        val pageOrigin = com.zephyr.browser.Urls.originOf(pageUrl)
        io.launch {
            val result = try {
                val d = JSONObject(detailsJson ?: "{}")
                val connects = UserScriptMeta.parse(s.code).connects
                request(URL(d.getString("url")), d) { connectAllowed(connects, it.host, pageUrl) }
            } catch (t: Throwable) {
                failure(t.message ?: t.javaClass.simpleName, null)
            }
            deliver(cb, result.toString(), keep = false, forOrigin = pageOrigin)
        }
    }

    @JavascriptInterface
    fun menu(token: String?, caption: String?, cb: String?) {
        val s = script(token) ?: return
        if (caption.isNullOrBlank() || cb.isNullOrBlank()) return
        val name = UserScriptMeta.parse(s.code).name.ifBlank { s.name }
        main.post {
            if (tab.scriptCommands.size < 50) tab.scriptCommands.add(Command(name, caption.take(80), cb))
        }
    }

    @JavascriptInterface
    fun unmenu(token: String?, cb: String?) {
        script(token) ?: return
        main.post { tab.scriptCommands.removeAll { it.id == cb } }
    }

    @JavascriptInterface
    fun notify(token: String?, title: String?, text: String?) {
        val s = script(token) ?: return
        val now = System.currentTimeMillis()
        // a looping script must not flood the shade: one notification per script per 3 s
        if (now - (lastNotify[s.id] ?: 0L) < 3000) return
        lastNotify[s.id] = now
        postNotification(s.id, title.orEmpty().ifBlank { s.name }, text.orEmpty())
    }

    @JavascriptInterface
    fun clip(token: String?, text: String?) {
        script(token) ?: return
        main.post {
            try {
                (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("", text.orEmpty()))
            } catch (_: Exception) {}
        }
    }

    @JavascriptInterface
    fun open(token: String?, url: String?, background: Boolean) {
        script(token) ?: return
        val u = url?.takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: return
        main.post { activity.scriptUi.openTabFromScript(u, background) }
    }

    /**
     * Runs the callback [cb] the script registered (window.__zgmCb, see [BOOT]).
     * [forOrigin]: the page the answer belongs to; when the tab has moved on to
     * another site meanwhile, the answer is dropped rather than handed to it.
     */
    private fun deliver(cb: String?, json: String?, keep: Boolean, forOrigin: String? = null) {
        if (cb.isNullOrBlank()) return
        val js = "window.__zgmCb&&window.__zgmCb(" + JSONObject.quote(cb) + "," +
            (if (json == null) "null" else JSONObject.quote(json)) + "," + keep + ")"
        main.post {
            if (disposed) return@post
            if (forOrigin != null && com.zephyr.browser.Urls.originOf(webView.url) != forOrigin) return@post
            try { webView.evaluateJavascript(js, null) } catch (_: Exception) {}
        }
    }

    @Volatile private var disposed = false

    /** The tab's WebView is gone: requests in flight are cancelled and nothing more is delivered. */
    fun dispose() {
        disposed = true
        io.cancel()
    }

    /** A menu command tapped in the browser menu. */
    fun fire(command: Command) = deliver(command.id, null, keep = true)

    private fun failure(message: String, url: URL?): JSONObject =
        JSONObject().put("error", message).put("status", 0).put("readyState", 4)
            .also { if (url != null) it.put("finalUrl", url.toString()) }

    /**
     * Makes the request, following redirects by hand: each hop must pass [allowed]
     * (the script's @connect) and gets the cookies of its own host. Followed
     * automatically, a redirect from an allowed host could lead anywhere.
     */
    private fun request(start: URL, d: JSONObject, allowed: (URL) -> Boolean): JSONObject {
        var url = start
        var method = d.optString("method", "GET").uppercase().ifBlank { "GET" }
        var body = if (d.isNull("data")) null else d.optString("data")
        for (hop in 0..MAX_REDIRECTS) {
            if (url.protocol != "http" && url.protocol != "https") return failure("Zephyr: http(s) only", url)
            if (!allowed(url)) return failure("Zephyr: ${url.host} is not in this script's @connect", url)
            val c = open(url, method, body, d)
            try {
                val status = c.responseCode
                val location = c.getHeaderField("Location")
                if (status in 300..399 && location != null) {
                    url = URL(url, location)
                    if (status == 303 || (status in 301..302 && method == "POST")) { method = "GET"; body = null }
                    continue
                }
                return response(c, status)
            } finally {
                c.disconnect()
            }
        }
        return failure("Zephyr: too many redirects", url)
    }

    private fun open(url: URL, method: String, body: String?, d: JSONObject): HttpURLConnection {
        val c = com.zephyr.browser.Net.open(url)
        c.requestMethod = method
        val timeout = d.optInt("timeout", 0).takeIf { it in 1..60_000 } ?: 30_000
        c.connectTimeout = timeout
        c.readTimeout = timeout
        c.instanceFollowRedirects = false
        d.optJSONObject("headers")?.let { h -> for (k in h.keys()) c.setRequestProperty(k, h.optString(k)) }
        if (!d.optBoolean("anonymous", false)) {
            CookieManager.getInstance().getCookie(url.toString())?.let { c.setRequestProperty("Cookie", it) }
        }
        if (body != null && method != "GET" && method != "HEAD") {
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        return c
    }

    private fun response(c: HttpURLConnection, status: Int): JSONObject {
        val stream = if (status >= 400) c.errorStream else c.inputStream
        val text = stream?.use { input ->
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(16 * 1024)
            while (buf.size() < MAX_RESPONSE) {
                val n = input.read(chunk)
                if (n < 0) break
                buf.write(chunk, 0, n)
            }
            buf.toString(charsetOf(c.contentType))
        }.orEmpty()
        val headers = StringBuilder()
        for ((k, v) in c.headerFields) if (k != null) headers.append(k).append(": ").append(v.joinToString(", ")).append("\r\n")
        return JSONObject()
            .put("status", status)
            .put("statusText", c.responseMessage ?: "")
            .put("readyState", 4)
            .put("responseText", text)
            .put("response", text)
            .put("responseHeaders", headers.toString())
            .put("finalUrl", c.url.toString())
    }

    private fun charsetOf(contentType: String?): String =
        contentType?.substringAfter("charset=", "")?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() } ?: "UTF-8"

    private fun postNotification(scriptId: Long, title: String, text: String) {
        try {
            val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL,
                    app.getString(R.string.gm_notify_channel), NotificationManager.IMPORTANCE_DEFAULT))
            }
            val n = NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.im_scripts)
                .setContentTitle(title.take(80))
                .setContentText(text.take(200))
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(1000)))
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFY_BASE + (scriptId % 1000).toInt(), n)
        } catch (_: Throwable) {}
    }

    companion object {
        const val NAME = "ZephyrGM"
        private const val CHANNEL = "userscripts"
        private const val NOTIFY_BASE = 47000
        private const val MAX_RESPONSE = 5 * 1024 * 1024
        private const val MAX_REDIRECTS = 10
        private val lastNotify = java.util.concurrent.ConcurrentHashMap<Long, Long>()

        /**
         * `@connect` rules as Tampermonkey reads them: a host matches itself and its
         * subdomains, `*` allows every host, `self` the page's host. With no
         * `@connect` at all, only the page's own host.
         */
        fun connectAllowed(connects: List<String>, host: String, pageUrl: String): Boolean {
            val h = host.lowercase()
            val pageHost = try { android.net.Uri.parse(pageUrl).host?.lowercase() } catch (_: Exception) { null }
            if (h == pageHost) return true
            for (raw in connects) {
                val c = raw.trim().lowercase().removePrefix("*.")
                when {
                    c == "*" -> return true
                    c == "self" -> if (h == pageHost) return true
                    c.isNotEmpty() && (h == c || h.endsWith(".$c")) -> return true
                }
            }
            return false
        }

        /**
         * Document-start (before any page script): pins the bridge on `window.__zgm`
         * as a frozen object of bound methods, adds the callback registry
         * `__zgm.reg` / `window.__zgmCb`, and removes `window.ZephyrGM`. See the
         * class comment for why each step is needed.
         */
        const val BOOT = """(function(){try{
var b=window.ZephyrGM;if(!b||window.__zgm)return;
var bind=Function.prototype.bind,cbs={},n=0,rnd=Math.random,now=Date.now;
function m(k){return bind.call(b[k],b);}
var api={runs:m('runs'),get:m('get'),set:m('set'),del:m('del'),list:m('list'),xhr:m('xhr'),menu:m('menu'),
unmenu:m('unmenu'),notify:m('notify'),clip:m('clip'),open:m('open'),
reg:function(f){var id='c'+(++n)+'_'+rnd().toString(36).slice(2)+now().toString(36);cbs[id]=f;return id;}};
Object.freeze(api);
Object.defineProperty(window,'__zgm',{value:api,writable:false,configurable:false,enumerable:false});
var parse=JSON.parse;
Object.defineProperty(window,'__zgmCb',{value:function(id,j,keep){var f=cbs[id];if(!f)return;if(!keep)delete cbs[id];
try{f(j==null?undefined:parse(j));}catch(e){}},writable:false,configurable:false,enumerable:false});
try{delete window.ZephyrGM;}catch(e){}
}catch(e){}})();"""
    }
}
