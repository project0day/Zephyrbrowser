package com.zephyr.browser

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * What the browser's own page scripts report: media playing, media and player
 * frames found, the page's colors and icon, inner scrolling, inline translation.
 *
 * A web message listener rather than a JavaScript interface, because it is
 * told which frame and origin sent each message: whatever changes the
 * browser's own UI (toolbar and navigation bar colors, the site icon, the
 * pull-to-refresh state) or makes it send text out (translation) is taken only
 * from the tab's top-level page. Media reports come from any frame, as video
 * players usually live in embedded frames.
 *
 * Scripts the browser must read synchronously before page scripts run
 * (ZephyrBridge: cookie mode, page theme, ad-block and site policy for a host)
 * stay on the JavaScript interface: they hand out settings, they take nothing in.
 */
object PageChannel {

    const val NAME = "zephyrPage"

    sealed class Event {
        class Media(
            val playing: Boolean, val title: String, val artist: String, val artwork: String,
            val duration: Double, val position: Double, val host: String, val videoW: Int, val videoH: Int,
        ) : Event()
        class MediaFound(val url: String) : Event()
        class EmbedFound(val url: String) : Event()
        class BottomColor(val css: String) : Event()
        object Painted : Event()
        class ThemeColor(val css: String) : Event()
        class Favicon(val url: String) : Event()
        class Scroll(val canUp: Boolean) : Event()
        class Translate(val json: String, val callback: Int) : Event()
        class TranslateProgress(val done: Int, val total: Int) : Event()
        object TranslateDone : Event()

        /** Accepted from embedded frames as well as the top-level page. */
        val anyFrame: Boolean get() = this is Media || this is MediaFound || this is EmbedFound
    }

    /** Listens on [wv]; [onEvent] runs on the main thread with the WebView it came from. */
    fun attach(wv: WebView, onEvent: (WebView, Event) -> Unit) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        WebViewCompat.addWebMessageListener(wv, NAME, setOf("*")) { view, message, sourceOrigin, isMainFrame, _ ->
            val e = parse(message.data) ?: return@addWebMessageListener
            if (!e.anyFrame) {
                if (!isMainFrame) return@addWebMessageListener
                if (sourceOrigin.toString() != Urls.originOf(view.url)) return@addWebMessageListener
            }
            onEvent(view, e)
        }
    }

    private fun parse(data: String?): Event? {
        val o = try { JSONObject(data ?: return null) } catch (_: Exception) { return null }
        return when (o.optString("t")) {
            "media" -> Event.Media(o.optBoolean("p"), o.optString("ti").take(200), o.optString("ar").take(120),
                o.optString("aw"), o.optDouble("d", 0.0), o.optDouble("pos", 0.0), o.optString("h"),
                o.optInt("w"), o.optInt("hh"))
            "mediaFound" -> Event.MediaFound(o.optString("u"))
            "embed" -> Event.EmbedFound(o.optString("u"))
            "painted" -> Event.Painted
            "bottomColor" -> Event.BottomColor(o.optString("c"))
            "themeColor" -> Event.ThemeColor(o.optString("c"))
            "favicon" -> Event.Favicon(o.optString("u"))
            "scroll" -> Event.Scroll(o.optBoolean("up"))
            "translate" -> Event.Translate(o.optString("j"), o.optInt("c"))
            "tprogress" -> Event.TranslateProgress(o.optInt("d"), o.optInt("n"))
            "tdone" -> Event.TranslateDone
            else -> null
        }
    }
}
