package com.zephyr.browser

import android.content.Context
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * v1.9.27 (user: «добавь Недавние вкладки»): the tabs the user closed, newest
 * first, as Chrome keeps them.
 *
 * Each entry holds the page and the tab's place (position, group, desktop
 * mode). While the process lives it also holds the WebView's saved state, so a
 * reopened tab gets its Back / Forward history back, not only its last page.
 * Only the page part is written to disk ([FILE]); after a restart a closed tab
 * reopens on its last page.
 *
 * Private tabs are never recorded: a private session leaves nothing behind.
 * The list is history, so clearing history (Settings, the burn button) clears
 * it too ([clear]). Settings clear it from a worker thread — hence @Synchronized.
 */
object RecentlyClosed {

    class Entry(
        val id: Long,
        val url: String,
        val title: String,
        val closedAt: Long,
        /** where the tab stood among the tabs when it was closed */
        val index: Int,
        val group: String,
        val desktop: Boolean,
        /** WebView.saveState of the tab — this process only */
        val state: Bundle?,
    )

    /** The entry the «Недавно закрытые» panel asked to reopen. The browser takes
     *  it in onResume — like every panel open, only while its window is visible
     *  (a WebView attached in a stopped activity may never render). */
    @Volatile var pendingReopen: Long? = null

    private const val MAX = 25
    private const val FILE = "closed_tabs.json"

    private val entries = ArrayList<Entry>()
    private var loaded = false
    private var seq = 0L

    /** Newest first. */
    @Synchronized fun all(context: Context): List<Entry> { load(context); return entries.toList() }

    @Synchronized fun isEmpty(context: Context): Boolean { load(context); return entries.isEmpty() }

    /** Records a closed tab; returns its entry, or null when it is not kept. */
    @Synchronized fun record(context: Context, tab: TabManager.Tab, index: Int, state: Bundle?): Entry? {
        if (tab.incognito) return null
        val url = (tab.webView?.url ?: tab.pageUrlSnapshot).takeIf { it.startsWith("http") } ?: return null
        load(context)
        val e = Entry(++seq, url, tab.title.ifEmpty { url }, System.currentTimeMillis(),
            index, tab.group, tab.desktop, state)
        entries.add(0, e)
        while (entries.size > MAX) entries.removeAt(entries.size - 1)
        save(context)
        return e
    }

    /** Removes [id] from the list and hands it over (the caller reopens it). */
    @Synchronized fun take(context: Context, id: Long): Entry? {
        load(context)
        val e = entries.firstOrNull { it.id == id } ?: return null
        entries.remove(e)
        save(context)
        return e
    }

    @Synchronized fun clear(context: Context) {
        entries.clear()
        loaded = true
        try { File(context.filesDir, FILE).delete() } catch (_: Exception) {}
    }

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = File(context.filesDir, FILE)
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                entries.add(Entry(++seq, o.getString("u"), o.optString("t"), o.optLong("at"),
                    o.optInt("i", -1), o.optString("g"), o.optBoolean("d"), null))
            }
        } catch (_: Exception) {}
    }

    private fun save(context: Context) {
        try {
            val arr = JSONArray()
            for (e in entries) arr.put(JSONObject().put("u", e.url).put("t", e.title).put("at", e.closedAt)
                .put("i", e.index).put("g", e.group).put("d", e.desktop))
            File(context.filesDir, FILE).writeText(arr.toString())
        } catch (_: Exception) {}
    }
}
