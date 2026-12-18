package com.zephyr.browser

import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * v1.9.27 (user: «вошёл на сайте в обычной вкладке, открыл ту же ссылку в инкогнито —
 * и я там залогинен!»): private tabs live in their OWN WebView profile.
 *
 * Android WebView keeps one cookie jar, one localStorage/IndexedDB and one HTTP cache
 * for the whole app, so a private tab used to see every login of the normal ones.
 * A named profile has its own copy of all of that: nothing crosses between the two
 * modes, in either direction. The profile is wiped when the last private tab closes
 * and again at every start (a killed process cannot leave a private session behind).
 *
 * Every call happens on the main thread, as the profile API requires.
 */
object PrivateProfile {
    private const val NAME = "zephyr_private"
    private const val TAG = "ZPrivate"

    /** The private profile's cookie jar once a private WebView exists (downloads read it). */
    @Volatile private var cookieJar: CookieManager? = null

    val supported: Boolean
        get() = try { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) } catch (_: Throwable) { false }

    /** Puts a fresh [wv] into the private profile. Must run before its first load.
     *  False when this WebView version cannot keep the modes apart. */
    fun attach(wv: WebView): Boolean {
        if (!supported) return false
        return try {
            val p = ProfileStore.getInstance().getOrCreateProfile(NAME)
            WebViewCompat.setProfile(wv, NAME)
            p.cookieManager.setAcceptCookie(Prefs.cookiesEnabled)
            cookieJar = p.cookieManager
            true
        } catch (t: Throwable) {
            Log.w(TAG, "attach failed", t)
            false
        }
    }

    /** The cookie jar a request made for a tab of this mode must use. */
    fun cookies(incognito: Boolean): CookieManager =
        (if (incognito) cookieJar else null) ?: CookieManager.getInstance()

    /** Keeps the private jar in step with the «cookies» setting. */
    fun setAcceptCookie(on: Boolean) {
        try { cookieJar?.setAcceptCookie(on) } catch (_: Throwable) {}
    }

    /** The last private tab closed: its cookies and site data go with it. */
    fun clear() {
        if (!supported) return
        try {
            val p = ProfileStore.getInstance().getProfile(NAME) ?: return
            p.cookieManager.removeAllCookies(null)
            p.cookieManager.flush()
            p.webStorage.deleteAllData()
            Log.i(TAG, "cleared")
        } catch (t: Throwable) { Log.w(TAG, "clear failed", t) }
    }

    /** At start, before any WebView exists: the whole profile (HTTP cache included)
     *  is deleted, so a session the process died with cannot come back. */
    fun wipe() {
        if (!supported) return
        try {
            val store = ProfileStore.getInstance()
            if (NAME in store.allProfileNames) {
                val ok = store.deleteProfile(NAME)
                Log.i(TAG, "wipe deleted=$ok")
                if (!ok) clear()
            }
        } catch (t: Throwable) { Log.w(TAG, "wipe failed", t); clear() }
        cookieJar = null
    }
}
