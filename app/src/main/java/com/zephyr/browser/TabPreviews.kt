package com.zephyr.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.view.View
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * The pictures of the tabs' pages, in memory ([TabManager.Tab.thumbnail]) and on
 * disk. Main thread only; files are touched in the background.
 *
 *  - A tab's picture is always its PAGE, also while the home screen covers it.
 *    Home tabs share one picture of the home screen.
 *  - A bitmap handed out is never recycled or changed: any view may keep it.
 *  - Private tabs stay in memory.
 */
class TabPreviews(private val context: Context) {

    private val main = Handler(Looper.getMainLooper())
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // one at a time, in order: a delete must not overtake the write before it
    private val writer = Dispatchers.IO.limitedParallelism(1)

    private val dir = File(context.filesDir, "thumbs")
    private fun image(id: Long) = File(dir, "$id.jpg")
    private fun legacyImage(id: Long) = File(dir, "$id.png")
    private fun address(id: Long) = File(dir, "$id.url")

    /** The page [tab] holds, under the home screen or not. */
    private fun pageOf(tab: TabManager.Tab): String =
        tab.pageUnderHome ?: tab.pageUrlSnapshot.ifEmpty { tab.startUrl }

    /** Takes the picture of [tab]'s page as it is on screen now. */
    fun capture(tab: TabManager.Tab) {
        if (tab.isHome) return
        val wv = tab.webView ?: return
        val shot = PageShot.of(wv, WIDTH, Bitmap.Config.RGB_565) ?: return   // half the memory of 32-bit
        val page = pageOf(tab)
        // an address just opened: the WebView still shows the page before it
        val arrived = Urls.domainOf(wv.url ?: "") == Urls.domainOf(page)
        if (!arrived || PageShot.isBlank(shot)) {
            // the last picture stays, unless it is of another site
            if (Urls.domainOf(tab.thumbnailUrl) != Urls.domainOf(page)) tab.thumbnail = null
            return
        }
        tab.thumbnail = shot
        tab.thumbnailUrl = page
        tab.thumbDirty = true
    }

    /** Writes the picture of [tab] to disk when it changed since the last write. */
    fun persist(tab: TabManager.Tab) {
        val shot = tab.thumbnail ?: return
        if (!tab.thumbDirty || tab.incognito) return
        tab.thumbDirty = false
        val page = tab.thumbnailUrl
        io.launch(writer) {
            try {
                dir.mkdirs()
                write(image(tab.id), shot)
                address(tab.id).writeText(page)
                legacyImage(tab.id).delete()
            } catch (_: Exception) { main.post { tab.thumbDirty = true } }
        }
    }

    /** Written aside and renamed: a reader never meets half a file. */
    private fun write(f: File, b: Bitmap) {
        val tmp = File(f.path + ".tmp")
        tmp.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        if (!tmp.renameTo(f)) { tmp.delete(); throw java.io.IOException("rename") }
    }

    private val waiting = HashMap<Long, MutableList<(Bitmap?) -> Unit>>()

    /**
     * The picture of [tab] from memory (at once) or from disk. Everyone who asks
     * while it is being decoded gets the same bitmap.
     */
    fun load(tab: TabManager.Tab, cb: (Bitmap?) -> Unit) {
        tab.thumbnail?.let { cb(it); return }
        if (tab.incognito) { cb(null); return }
        waiting[tab.id]?.let { it += cb; return }
        waiting[tab.id] = mutableListOf(cb)
        val page = pageOf(tab)
        io.launch {
            val shot = try { read(tab.id, page) } catch (_: Exception) { null }
            main.post {
                if (tab.thumbnail == null && shot != null) { tab.thumbnail = shot; tab.thumbnailUrl = page }
                waiting.remove(tab.id)?.forEach { it(tab.thumbnail) }
            }
        }
    }

    private fun read(id: Long, page: String): Bitmap? {
        val f = image(id).takeIf { it.exists() } ?: legacyImage(id).takeIf { it.exists() } ?: return null
        val of = address(id).takeIf { it.exists() }?.readText() ?: return null
        if (Urls.domainOf(of) != Urls.domainOf(page)) return null
        // 16-bit: half the memory, no visible difference at the size of a card
        val shot = BitmapFactory.decodeFile(f.path,
            BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) ?: return null
        return shot.takeUnless { PageShot.isBlank(it) }
    }

    /** Decodes the saved pictures ahead of the first opening of the switcher. */
    fun prewarm(tabs: List<TabManager.Tab>) {
        for (t in tabs) if (!t.isHome || t.pageUnderHome != null) load(t) { }
    }

    /** Memory is short: pictures safe on disk leave it and are read again when shown. */
    fun trim(tabs: List<TabManager.Tab>) {
        val held = tabs.filter { !it.incognito && it.thumbnail != null }.associateWith { it.thumbnail }
        held.keys.forEach { persist(it) }
        io.launch(writer) {   // after the writes above
            main.post { for ((t, shot) in held) if (!t.thumbDirty && t.thumbnail === shot) t.thumbnail = null }
        }
    }

    fun delete(tab: TabManager.Tab) {
        tab.thumbnail = null
        val id = tab.id
        io.launch(writer) { image(id).delete(); legacyImage(id).delete(); address(id).delete() }
    }

    /** Drops the files of tabs that no longer exist. */
    fun sweep(tabs: List<TabManager.Tab>) {
        val live = tabs.map { it.id }.toHashSet()
        io.launch(writer) {
            dir.listFiles()?.forEach { f ->
                if (f.name.substringBefore('.').toLongOrNull() !in live) f.delete()
            }
        }
    }

    // ---- the home screen ----

    private val homeFile = File(context.filesDir, "home_preview.jpg")
    private var home: Bitmap? = null
    private var homePrivate: Bitmap? = null   // in memory only

    fun homeShot(incognito: Boolean): Bitmap? = if (incognito) homePrivate else home

    fun captureHome(view: View, incognito: Boolean) {
        val shot = PageShot.of(view, WIDTH) ?: return
        if (incognito) { homePrivate = shot; return }
        home = shot
        io.launch(writer) { try { write(homeFile, shot) } catch (_: Exception) {} }
    }

    fun loadHome() {
        io.launch {
            val shot = try { homeFile.takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) } } catch (_: Exception) { null }
            main.post { if (home == null) home = shot }
        }
    }

    private companion object { const val WIDTH = 480 }
}
