package com.zephyr.browser

import android.content.Context
import android.webkit.WebSettings

/**
 * v1.9.23: the browser's identity strings in one place — the tabs
 * ([TabManager]) and the in-app browser ([com.zephyr.browser.ctab.CustomTabActivity])
 * must present the same, regular Chromium browser to sites.
 */
object UserAgents {
    @Volatile private var cached: String? = null

    /** The real engine version (reduced UA format, exactly like Chrome for Android). */
    fun engineVersion(ctx: Context): String = cached ?: (try {
        Regex("Chrome/([\\d.]+)").find(WebSettings.getDefaultUserAgent(ctx.applicationContext))?.groupValues?.get(1)
    } catch (_: Throwable) { null } ?: "124.0.0.0").also { cached = it }

    fun engineMajor(ctx: Context): String = engineVersion(ctx).substringBefore('.')

    fun desktop(ctx: Context): String =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${engineMajor(ctx)}.0.0.0 Safari/537.36"

    fun mobile(ctx: Context): String =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/${engineMajor(ctx)}.0.0.0 Mobile Safari/537.36"
}
