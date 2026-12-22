package com.zephyr.browser

import android.content.Context
import android.net.http.HttpEngine
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * One way out for the browser's own HTTP requests (downloads, filter lists,
 * userscripts, AI, favicons…).
 *
 *  - The proxy chosen in Settings (own, Orbot, I2P) applies to them as it does
 *    to pages: a user on Tor must not leak these requests past it.
 *  - Without a proxy, on Android 14+ they go through the platform's HttpEngine
 *    (Cronet): HTTP/3 over QUIC, HTTP/2, Brotli, a shared connection pool and
 *    0-RTT resumption. Older systems use [HttpURLConnection].
 */
object Net {

    private lateinit var appContext: Context
    @Volatile private var engine: Any? = null   // HttpEngine; Any keeps the class off old systems

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** True while app requests may use QUIC (no proxy in between, system has HttpEngine). */
    fun quicAvailable(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && Prefs.quicRequests && proxy() == null

    fun open(url: String): HttpURLConnection = open(URL(url))

    fun open(url: URL): HttpURLConnection {
        proxy()?.let { return url.openConnection(it) as HttpURLConnection }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && Prefs.quicRequests &&
            (url.protocol == "https" || url.protocol == "http")) {
            quicEngine()?.let { return it.openConnection(url) as HttpURLConnection }
        }
        return url.openConnection() as HttpURLConnection
    }

    /** The browser's proxy as a [Proxy], or null when requests go direct. */
    private fun proxy(): Proxy? {
        val (host, port) = when (Prefs.proxyType) {
            0 -> return null
            2 -> "127.0.0.1" to com.zephyr.browser.proxy.ProxyHelper.ORBOT_HTTP_PORT
            3 -> "127.0.0.1" to com.zephyr.browser.proxy.ProxyHelper.I2P_HTTP_PORT
            else -> Prefs.proxyHost to Prefs.proxyPort
        }
        if (host.isEmpty() || port <= 0) return null
        return Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port))
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun quicEngine(): HttpEngine? {
        (engine as? HttpEngine)?.let { return it }
        return synchronized(this) {
            (engine as? HttpEngine) ?: try {
                val dir = File(appContext.cacheDir, "net").apply { mkdirs() }
                HttpEngine.Builder(appContext)
                    .setStoragePath(dir.absolutePath)
                    .setEnableQuic(true)
                    .setEnableHttp2(true)
                    .setEnableBrotli(true)
                    // remembers which hosts speak QUIC, so the next start skips the TCP race
                    .setEnableHttpCache(HttpEngine.Builder.HTTP_CACHE_DISK_NO_HTTP, 0)
                    .build().also { engine = it }
            } catch (_: Throwable) { null }
        }
    }
}
