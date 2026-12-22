package com.zephyr.browser

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.webkit.WebSettings
import androidx.annotation.OptIn
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.SpeculativeLoadingConfig
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewStartUpConfig
import java.util.concurrent.Executors

/**
 * Page-load acceleration on top of WebView's own network stack (which already
 * speaks HTTP/3 over QUIC). Each part has its own switch in Settings → Speed:
 *
 *  - warm-up: WebView's start-up work runs on a background thread at app
 *    start, and a renderer process is spawned before the first tab needs one;
 *  - preconnect: DNS + TLS/QUIC handshake to the search engine when the
 *    address bar gets focus, and to the site a suggestion leads to while the
 *    user is still typing, so Enter starts with a ready connection;
 *  - speculative loading: pages' Speculation Rules (search results, news
 *    sites) may prefetch and prerender the next page, which then opens at once.
 *
 * Private tabs use their own profile, which is never warmed or preconnected.
 */
object SpeedEngine {

    private var startedUp = false
    private var profileConfigured = false
    private val preconnected = object : LinkedHashMap<String, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 32
    }

    /** At app start: WebView's start-up off the main thread, then a warm renderer. */
    @OptIn(WebViewCompat.ExperimentalAsyncStartUp::class)
    fun warmUp(context: Context) {
        if (!Prefs.speedWarmUp || startedUp) return
        startedUp = true
        val app = context.applicationContext
        // unsupported: WebView starts with the first tab, which then configures the profile
        try {
            val config = WebViewStartUpConfig.Builder(Executors.newSingleThreadExecutor()).build()
            WebViewCompat.startUpWebView(app, config, WebViewCompat.WebViewStartUpCallback { configureProfile() })
        } catch (_: Throwable) {}
    }

    /** Called once WebView is loaded (async start-up, or the first tab). Main thread. */
    @OptIn(Profile.ExperimentalWarmUpRendererProcess::class)
    fun configureProfile() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            android.os.Handler(Looper.getMainLooper()).post { configureProfile() }
            return
        }
        if (profileConfigured) return
        val profile = defaultProfile() ?: return
        profileConfigured = true
        try {
            if (Prefs.speedWarmUp && WebViewFeature.isFeatureSupported(WebViewFeature.WARM_UP_RENDERER_PROCESS))
                profile.warmUpRendererProcess()
        } catch (_: Throwable) {}
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.SPECULATIVE_LOADING_CONFIG))
                profile.setSpeculativeLoadingConfig(
                    SpeculativeLoadingConfig.Builder().setMaxPrefetches(4).setMaxPrerenders(2).build())
        } catch (_: Throwable) {}
    }

    /**
     * For each new tab WebView: configures the shared profile on the first one
     * (when WebView started without the async path), and lets its pages prerender
     * with Speculation Rules (never in private tabs).
     */
    @OptIn(WebSettingsCompat.ExperimentalSpeculativeLoading::class)
    fun onWebViewCreated(settings: WebSettings, privateTab: Boolean) {
        configureProfile()
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.SPECULATIVE_LOADING)) return
            WebSettingsCompat.setSpeculativeLoadingStatus(settings,
                if (Prefs.speedPrerender && !privateTab) WebSettingsCompat.SPECULATIVE_LOADING_PRERENDER_ENABLED
                else WebSettingsCompat.SPECULATIVE_LOADING_DISABLED)
        } catch (_: Throwable) {}
    }

    /** Opens a connection to [url]'s origin ahead of the navigation. Main thread; no-op in private mode. */
    @OptIn(Profile.ExperimentalPreconnect::class)
    fun preconnect(url: String, privateMode: Boolean) {
        if (!Prefs.speedPreconnect || privateMode) return
        val origin = try {
            val u = Uri.parse(url)
            if (u.scheme != "https" && u.scheme != "http") return
            u.scheme + "://" + (u.host ?: return) + (if (u.port > 0) ":" + u.port else "")
        } catch (_: Exception) { return }
        val now = System.currentTimeMillis()
        // a warm connection lasts tens of seconds: do not ask again for the same origin
        if ((preconnected[origin] ?: 0L) > now - 30_000) return
        preconnected[origin] = now
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PRECONNECT)) return
            defaultProfile()?.preconnect(origin)
        } catch (_: Throwable) {}
    }

    private fun defaultProfile(): Profile? = try {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
            ProfileStore.getInstance().getProfile(Profile.DEFAULT_PROFILE_NAME)
        else null
    } catch (_: Throwable) { null }
}
