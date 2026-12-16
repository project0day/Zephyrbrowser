package com.zephyr.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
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
 * v1.9.21 (user: «на главном мини-превью сайтов — делается или будет топорно и
 * фризить?»): Opera/Samsung-style site snapshots for the home screen cards.
 *
 *  • ONE small JPEG per site (host), 320 px wide, the top of the page — taken
 *    once ~1.2 s after a page finished loading, refreshed at most every 3 h;
 *  • disk: filesDir/site_previews, capped at [MAX_FILES] (oldest dropped);
 *  • home reads them OFF the UI thread (memory LRU in front) → no jank;
 *  • never for private tabs; Settings → Главная → «Превью сайтов» turns the whole
 *    thing off (and deletes the files).
 */
object SitePreviews {
    private const val W = 320
    private const val RATIO = 0.6f
    private const val MAX_FILES = 120
    private const val REFRESH_MS = 3 * 3600 * 1000L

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

    /** Main thread, page on screen. Cheap no-op when a fresh snapshot exists,
     *  unless [force] (the user is leaving the page right now — that frame is the
     *  one the home card should show). */
    fun capture(wv: WebView, url: String, force: Boolean = false) {
        if (!::dir.isInitialized || !Prefs.homeSitePreviews || !url.startsWith("http")) return
        val k = key(url) ?: return
        val f = file(k)
        if (!force && mem.get(k) != null && f.exists() && System.currentTimeMillis() - f.lastModified() < REFRESH_MS) return
        if (!wv.isAttachedToWindow || wv.width <= 0 || wv.height <= 0) return
        try {
            val h = (W * RATIO).toInt()
            val bmp = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val s = W.toFloat() / wv.width
            c.scale(s, s)
            // same path as the tab previews (TabManager.captureThumbnail): draw()
            // paints the visible viewport at the canvas origin
            wv.draw(c)
            if (flat(bmp)) { bmp.recycle(); return }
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
            val b = try { if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null } catch (_: Exception) { null }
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

    /** a capture that is one flat color (page not painted yet) is useless */
    private fun flat(b: Bitmap): Boolean {
        val first = b.getPixel(0, 0)
        var y = 6
        while (y < b.height) {
            var x = 8
            while (x < b.width) {
                if (b.getPixel(x, y) != first) return false
                x += 24
            }
            y += 14
        }
        return true
    }
}
