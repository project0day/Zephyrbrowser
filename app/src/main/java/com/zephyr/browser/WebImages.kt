package com.zephyr.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * v1.9.23: a page image as a local file — for the long-press sheet's preview,
 * «Копировать изображение» and «Поделиться картинкой» (which used to share only
 * the address). One fetch per image: the file lives in cache/shared_images,
 * keyed by the URL, so the preview and the later copy/share reuse it.
 *
 * data: URIs are decoded; http(s) is fetched with the page's cookies, user
 * agent and referer, as the WebView itself would.
 */
object WebImages {

    private const val MAX_BYTES = 20L * 1024 * 1024
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private fun dir(ctx: Context) = File(ctx.cacheDir, "shared_images").apply { mkdirs() }

    /** Fetches [url] off the main thread; [done] runs on the main thread (null on failure). */
    fun fetch(ctx: Context, url: String, referer: String?, userAgent: String?, done: (File?) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val f = try { fetchBlocking(app, url, referer, userAgent) } catch (_: Throwable) { null }
            main.post { done(f) }
        }
    }

    /** Fetches and decodes a thumbnail no larger than [maxPx]; [done] on the main thread. */
    fun thumbnail(ctx: Context, url: String, referer: String?, userAgent: String?, maxPx: Int, done: (Bitmap?) -> Unit) {
        val app = ctx.applicationContext
        io.execute {
            val bmp = try { fetchBlocking(app, url, referer, userAgent)?.let { decode(it, maxPx) } } catch (_: Throwable) { null }
            main.post { done(bmp) }
        }
    }

    /** content:// URI other apps can read (FileProvider, cache-path). */
    fun uriFor(ctx: Context, f: File): Uri =
        FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)

    fun mimeOf(f: File): String = when (f.extension.lowercase()) {
        "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"
        "svg" -> "image/svg+xml"; "avif" -> "image/avif"; "bmp" -> "image/bmp"
        else -> "image/jpeg"
    }

    /** Once per process: files older than a day go (shares and copies are done by then). */
    private var pruned = false
    private fun prune(ctx: Context) {
        if (pruned) return
        pruned = true
        val cutoff = System.currentTimeMillis() - 24L * 3600_000
        dir(ctx).listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
    }

    private fun fetchBlocking(ctx: Context, url: String, referer: String?, ua: String?): File? {
        prune(ctx)
        val key = Integer.toHexString(url.hashCode()) + "_" + url.length
        dir(ctx).listFiles()?.firstOrNull { it.name.startsWith("img_$key.") && it.length() > 0 }?.let { return it }

        if (url.startsWith("data:", ignoreCase = true)) {
            val (mime, bytes) = DownloadEngine.parseDataUri(url) ?: return null
            return write(ctx, key, extFor(mime), bytes)
        }
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.instanceFollowRedirects = true
            ua?.let { c.setRequestProperty("User-Agent", it) }
            referer?.takeIf { it.startsWith("http") }?.let { c.setRequestProperty("Referer", it) }
            c.setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8")
            try { android.webkit.CookieManager.getInstance().getCookie(url) }
            catch (_: Throwable) { null }?.let { c.setRequestProperty("Cookie", it) }
            if (c.responseCode !in 200..299) return null
            if (c.contentLengthLong > MAX_BYTES) return null
            val bytes = c.inputStream.use { ins ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = ins.read(buf); if (n < 0) break
                    total += n; if (total > MAX_BYTES) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            val mime = c.contentType?.substringBefore(';')?.trim().orEmpty()
            return write(ctx, key, extFor(mime.ifEmpty { sniff(bytes) }), bytes)
        } finally {
            c.disconnect()
        }
    }

    private fun write(ctx: Context, key: String, ext: String, bytes: ByteArray): File? {
        if (bytes.isEmpty()) return null
        val f = File(dir(ctx), "img_$key.$ext")
        f.writeBytes(bytes)
        return f
    }

    private fun extFor(mime: String): String = when (mime.lowercase()) {
        "image/png" -> "png"; "image/gif" -> "gif"; "image/webp" -> "webp"
        "image/svg+xml" -> "svg"; "image/avif" -> "avif"; "image/bmp" -> "bmp"
        else -> "jpg"
    }

    private fun sniff(b: ByteArray): String = when {
        b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() -> "image/png"
        b.size > 6 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() -> "image/gif"
        b.size > 12 && b[8] == 'W'.code.toByte() && b[9] == 'E'.code.toByte() -> "image/webp"
        else -> "image/jpeg"
    }

    private fun decode(f: File, maxPx: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var s = 1
        while (o.outWidth / (s * 2) >= maxPx && o.outHeight / (s * 2) >= maxPx) s *= 2
        return BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })
    }
}
