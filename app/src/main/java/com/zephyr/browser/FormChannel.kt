package com.zephyr.browser

import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * What the form watchers (JsBridge FORM_WATCHER, PAYMENT_WATCHER, CARD_SAVE,
 * IDENTITY_WATCHER) report: a login submitted or focused, a card entered, a
 * payment or identity form found.
 *
 * A web message listener rather than a JavaScript interface: it is told which
 * frame and origin sent each message. Only the tab's own top-level page is
 * heard, so an embedded frame (an ad, a widget) cannot put a save-password or
 * save-card dialog on screen in the name of the site the user is on.
 */
object FormChannel {

    const val NAME = "zephyrForms"

    sealed class Event {
        class Login(val user: String, val pass: String) : Event()
        object LoginFocus : Event()
        object PaymentForm : Event()
        class Card(val number: String, val holder: String, val month: String, val year: String, val cvc: String) : Event()
        object IdentityForm : Event()
    }

    /** Listens on [wv]; [onEvent] runs on the main thread. Without listener support the forms are simply not watched. */
    fun attach(wv: WebView, onEvent: (Event) -> Unit) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        WebViewCompat.addWebMessageListener(wv, NAME, setOf("*")) { view, message, sourceOrigin, isMainFrame, _ ->
            if (!isMainFrame) return@addWebMessageListener
            if (sourceOrigin.toString() != Urls.originOf(view.url)) return@addWebMessageListener
            parse(message.data)?.let(onEvent)
        }
    }

    private fun parse(data: String?): Event? {
        val o = try { JSONObject(data ?: return null) } catch (_: Exception) { return null }
        return when (o.optString("t")) {
            "login" -> Event.Login(o.optString("u"), o.optString("p"))
            "loginFocus" -> Event.LoginFocus
            "payment" -> Event.PaymentForm
            "card" -> Event.Card(o.optString("n"), o.optString("h"), o.optString("m"), o.optString("y"), o.optString("c"))
            "identity" -> Event.IdentityForm
            else -> null
        }
    }
}
