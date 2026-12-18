package com.zephyr.browser

import android.content.Context
import android.graphics.Bitmap
import com.zephyr.browser.db.AppDb
import java.util.Locale

/**
 * v1.9.27 (user: «при тапе на адресную что я должен первым увидеть?»): what the
 * address-bar dropdown shows, built off the main thread. The order follows
 * Chrome: what the user ALREADY KNOWS comes before new searches.
 *
 * Empty field (or the page's own address, untouched):
 *   copied link · recent searches · recently visited sites
 * Typing — one block per kind, never interleaved (user: «подсказки вразброс»):
 *   best known site (also completed inline) · «search for …» with the engine's
 *   suggestions right under it · open tabs · matching history and bookmarks
 *
 * Sites are ranked by «frecency»: every visit counts, recent ones count more, and a
 * site whose address STARTS with the typed text beats one that only contains it.
 */
object OmniboxSuggest {

    enum class Kind { SEARCH, SUGGEST, SITE, BOOKMARK, TAB, RECENT_QUERY, CLIPBOARD }

    data class Item(
        val kind: Kind,
        val title: String,
        /** what a tap opens: an address, or the query text for SEARCH/SUGGEST/RECENT_QUERY */
        val value: String,
        /** the grey second line (empty = none) */
        val subtitle: String = "",
        /** rows of one group are drawn together; a thin line separates groups */
        val group: Int = 0,
        /** typed text to bold in the title and subtitle */
        val match: String = "",
        val icon: Bitmap? = null,
        val tabId: Long = 0,
        /** history addresses this row stands for (long-press removes them) */
        val sources: List<String> = emptyList(),
    )

    data class Result(val items: List<Item>, val completion: String = "")

    const val G_TOP = 0
    const val G_SEARCH = 1
    const val G_TABS = 2
    const val G_SITES = 3
    const val G_CLIP = 0
    const val G_RECENT_Q = 1
    const val G_RECENT_SITES = 2

    private const val SITES_TYPED = 5
    private const val SITES_RECENT = 5
    private const val QUERIES_RECENT = 3
    private const val NET_MAX = 4
    private const val TABS_MAX = 2

    /** A typed text that is an address, not words to search. */
    fun looksLikeUrl(q: String): Boolean =
        q.contains("://") || (!q.contains(' ') && q.contains('.') && q.length > 3)

    // ---------------------------------------------------------------- empty field

    suspend fun zero(ctx: Context, incognito: Boolean, currentUrl: String): List<Item> {
        if (incognito) return emptyList()
        val db = AppDb.get(ctx.applicationContext)
        val rows = try { db.historyDao().page(400, 0) } catch (_: Exception) { emptyList() }
        val out = mutableListOf<Item>()
        // recent searches (from history, so clearing history clears them too)
        val queries = LinkedHashMap<String, String>()
        for (h in rows) {
            if (queries.size >= QUERIES_RECENT) break
            val q = SearchEngines.queryOf(h.url) ?: continue
            queries.getOrPut(q.lowercase(Locale.ROOT)) { q }
        }
        for (q in queries.values) {
            out += Item(Kind.RECENT_QUERY, q, q, group = G_RECENT_Q, sources = allSources(rows, q))
        }
        // recently visited sites: one row per site, search pages left out
        val seen = HashSet<String>()
        val curHost = Urls.domainOf(currentUrl)
        for (h in rows) {
            if (out.count { it.kind == Kind.SITE } >= SITES_RECENT) break
            if (!h.url.startsWith("http") || SearchEngines.queryOf(h.url) != null) continue
            val host = Urls.domainOf(h.url)
            if (host.isEmpty() || host == curHost || !seen.add(host)) continue
            out += Item(Kind.SITE, h.title.ifBlank { host }, h.url, subtitle = Urls.prettyUrl(h.url),
                group = G_RECENT_SITES, icon = icon(ctx, h.url, h.title), sources = listOf(h.url))
        }
        return out
    }

    // ---------------------------------------------------------------- typing

    /** Local part: instant (database only). [tabs] = open tabs of the SAME mode. */
    suspend fun local(
        ctx: Context, q: String, incognito: Boolean, tabs: List<TabManager.Tab>,
        currentTabId: Long, tabsOn: Boolean, inlineOn: Boolean,
    ): Result {
        val db = AppDb.get(ctx.applicationContext)
        val ql = q.lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()

        class Site(val url: String, var title: String, var score: Double, var bookmark: Boolean, val urls: MutableSet<String>)
        val sites = LinkedHashMap<String, Site>()
        fun keyOf(url: String) = url.removeSuffix("/").substringAfter("://").removePrefix("www.").lowercase(Locale.ROOT)

        try {
            for (h in db.historyDao().searchLimited(q, 300)) {
                if (!h.url.startsWith("http") || SearchEngines.queryOf(h.url) != null) continue
                val age = now - h.visitedAt
                val w = when {
                    age < DAY -> 1.0
                    age < 7 * DAY -> 0.7
                    age < 30 * DAY -> 0.4
                    else -> 0.2
                }
                val s = sites.getOrPut(keyOf(h.url)) { Site(h.url, h.title, 0.0, false, mutableSetOf()) }
                s.score += w
                s.urls += h.url
                if (s.title.isBlank()) s.title = h.title
            }
        } catch (_: Exception) {}
        try {
            for (b in db.bookmarkDao().allOnce()) {
                if (b.incognito && !incognito) continue
                if (!b.title.contains(q, true) && !b.url.contains(q, true)) continue
                val s = sites.getOrPut(keyOf(b.url)) { Site(b.url, b.title, 0.0, true, mutableSetOf()) }
                s.bookmark = true
                s.score += 2.0
                if (b.title.isNotBlank()) s.title = b.title
            }
        } catch (_: Exception) {}
        for (s in sites.values) {
            val host = Urls.domainOf(s.url)
            if (host.startsWith(ql)) s.score *= 3.0
            else if (s.title.lowercase(Locale.ROOT).split(' ', '-', '|', '—').any { it.startsWith(ql) }) s.score *= 1.5
            // the site's front page beats its deep pages
            if (s.url.substringAfter("://").substringAfter('/', "").isEmpty()) s.score *= 1.2
        }
        val ranked = sites.values.sortedByDescending { it.score }

        // inline completion: the best-known SITE whose name starts with the typed text
        var completion = ""
        var top: Item? = null
        if (inlineOn && !q.contains(' ') && !q.contains('/') && q.isNotEmpty()) {
            val bare = ql.removePrefix("https://").removePrefix("http://").removePrefix("www.")
            val hit = ranked.firstOrNull { Urls.domainOf(it.url).startsWith(bare) }
            if (hit != null && bare.isNotEmpty()) {
                val host = Urls.domainOf(hit.url)
                if (host.length > bare.length && ql.endsWith(bare)) {
                    completion = host.substring(bare.length)
                    top = Item(Kind.SITE, hit.title.ifBlank { host }, "https://$host", subtitle = host,
                        group = G_TOP, match = q, icon = icon(ctx, hit.url, hit.title), sources = hit.urls.toList())
                }
            }
        }

        val out = mutableListOf<Item>()
        top?.let { out += it }
        out += searchRow(ctx, q)
        if (tabsOn) {
            tabs.asSequence()
                .filter { it.id != currentTabId && !it.isHome }
                .filter { it.pageUrlSnapshot.contains(q, true) || it.title.contains(q, true) }
                .take(TABS_MAX)
                .forEach { t ->
                    val u = t.pageUrlSnapshot.ifEmpty { t.startUrl }
                    out += Item(Kind.TAB, t.title.ifBlank { Urls.domainOf(u) }, u,
                        subtitle = ctx.getString(R.string.sugg_switch_tab), group = G_TABS, match = q,
                        icon = icon(ctx, u, t.title), tabId = t.id)
                }
        }
        val topHost = top?.let { Urls.domainOf(it.value) }
        for (s in ranked) {
            if (out.count { it.group == G_SITES } >= SITES_TYPED) break
            if (topHost != null && keyOf(s.url) == topHost) continue
            out += Item(if (s.bookmark) Kind.BOOKMARK else Kind.SITE, s.title.ifBlank { Urls.domainOf(s.url) }, s.url,
                subtitle = Urls.prettyUrl(s.url), group = G_SITES, match = q,
                icon = icon(ctx, s.url, s.title), sources = s.urls.toList())
        }
        return Result(out, completion)
    }

    /** Puts the engine's suggestions into an already-built local result. */
    fun withNetwork(local: Result, q: String, net: List<String>): Result {
        val extra = net.asSequence()
            .filter { !it.equals(q, true) }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(NET_MAX)
            .map { Item(Kind.SUGGEST, it, it, group = G_SEARCH, match = q) }
            .toList()
        if (extra.isEmpty()) return local
        // right under «search for …», inside the search block
        val i = local.items.indexOfFirst { it.kind == Kind.SEARCH }.let { if (it < 0) 0 else it + 1 }
        return local.copy(items = local.items.subList(0, i) + extra + local.items.subList(i, local.items.size))
    }

    private fun searchRow(ctx: Context, q: String): Item {
        val engine = Prefs.currentEngine()
        return Item(Kind.SEARCH, q, q, subtitle = ctx.getString(R.string.suggestion_search, ctx.getString(engine.nameRes)),
            group = G_SEARCH)
    }

    private fun allSources(rows: List<com.zephyr.browser.db.HistoryEntity>, q: String): List<String> =
        rows.filter { SearchEngines.queryOf(it.url)?.equals(q, true) == true }.map { it.url }.distinct()

    private fun icon(ctx: Context, url: String, title: String?): Bitmap? =
        try { FaviconLoader.load(ctx, url, title) } catch (_: Exception) { null }

    private const val DAY = 24L * 60 * 60 * 1000
}
