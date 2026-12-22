package com.zephyr.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Opera/Samsung-style site snapshots for the home screen cards.
 *
 *  • ONE small JPEG per site (host), 320 px wide, the top of the page — taken
 *    once ~1.2 s after a page finished loading, refreshed at most every 3 h;
 *  • disk: filesDir/site_previews, capped at [MAX_FILES] (oldest dropped);
 *  • home reads them OFF the UI thread (memory LRU in front) → no jank;
 *  • never for private tabs; Settings → Home → "Site previews" turns the whole
 *    thing off (and deletes the files).
 */
object SitePreviews {
    private const val W = 320
    private const val RATIO = 0.6f
    private const val MAX_FILES = 120
    private const val REFRESH_MS = 3 * 3600 * 1000L
    /** A card needs something to show: less than this share of detail is no picture. */
    private const val MIN_DETAIL = 0.02f

    private lateinit var dir: File
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = Handler(Looper.getMainLooper())
    private val mem = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    /** hosts known to have NO file — skips a disk probe per card */
    private val missing = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    fun init(ctx: Context) {
        if (!::dir.isInitialized) dir = File(ctx.filesDir, "site_previews").apply { mkdirs() }
    }

    private fun key(url: String): String? {
        val host = Urls.domainOf(url)
        return if (host.isEmpty()) null else FaviconLoader.keyFor(url)
    }

    private fun file(k: String) = File(dir, "$k.jpg")

    /** Main thread, page on screen. A snapshot that is still fresh
     *  is kept. */
    fun capture(wv: WebView, url: String) {
        if (!::dir.isInitialized || !Prefs.homeSitePreviews || !url.startsWith("http")) return
        val k = key(url) ?: return
        val f = file(k)
        if (mem.get(k) != null && f.exists() && System.currentTimeMillis() - f.lastModified() < REFRESH_MS) return
        offer(PageShot.of(wv, W) ?: return, url)
    }

    /** Makes the site's snapshot out of [shot], a picture of its page. */
    fun offer(shot: Bitmap, url: String) {
        if (!::dir.isInitialized || !Prefs.homeSitePreviews || !url.startsWith("http")) return
        val k = key(url) ?: return
        val f = file(k)
        try {
            val h = (shot.width * RATIO).toInt().coerceAtMost(shot.height)
            val strip = Bitmap.createBitmap(shot, 0, PageShot.detailTop(shot, h), shot.width, h)
            val bmp = if (strip.width == W) strip else Bitmap.createScaledBitmap(strip, W, h * W / strip.width, true)
            if (PageShot.isBlank(bmp, MIN_DETAIL)) return
            mem.put(k, bmp)
            missing.remove(k)
            io.launch {
                try {
                    f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 78, it) }
                    prune()
                } catch (_: Exception) { try { f.delete() } catch (_: Exception) {} }
            }
        } catch (_: Throwable) {}
    }

    /** Snapshot for a site, delivered on the main thread (null = none). */
    fun get(url: String, cb: (Bitmap?) -> Unit) {
        if (!::dir.isInitialized || !Prefs.homeSitePreviews) { cb(null); return }
        val k = key(url) ?: run { cb(null); return }
        mem.get(k)?.let { cb(it); return }
        if (k in missing) { cb(null); return }
        io.launch {
            val f = file(k)
            // a nearly empty one (saved by an earlier version) is worse than the icon
            val b = try { if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null } catch (_: Exception) { null }
                ?.takeUnless { PageShot.isBlank(it, MIN_DETAIL) }
            if (b != null) mem.put(k, b) else missing.add(k)
            main.post { cb(b) }
        }
    }

    /** Settings switch off / burn / history cleared. */
    fun clearAll() {
        mem.evictAll()
        missing.clear()
        if (!::dir.isInitialized) return
        io.launch { try { dir.listFiles()?.forEach { it.delete() } } catch (_: Exception) {} }
    }

    private fun prune() {
        val files = dir.listFiles() ?: return
        if (files.size <= MAX_FILES) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES).forEach { it.delete() }
    }
}
