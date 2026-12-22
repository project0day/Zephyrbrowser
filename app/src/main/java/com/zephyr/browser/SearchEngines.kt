package com.zephyr.browser

/** Search engines with per-engine ecosystem URLs (search / image search / AI chat). */
object SearchEngines {

    data class Engine(
        val id: String,
        val nameRes: Int,
        val urlTemplate: String,      // %s = encoded query
        val imageSearchUrl: String,   // page to open for "search by image"
        val aiChatUrl: String,        // engine-consistent AI assistant
        val suggestTemplate: String? = null,
        /** Search by an image's address (%s = encoded image URL); null → Google Lens */
        val imageByUrlTemplate: String? = null,
        /** The name the user gave their own engine; built-in ones use [nameRes]. */
        val title: String? = null
    )

    /** An engine the user added: [url] holds %s where the words go. */
    data class Custom(val id: String, val name: String, val url: String) {
        companion object {
            fun listFrom(json: String?): List<Custom> = try {
                val a = org.json.JSONArray(json ?: "[]")
                List(a.length()) { a.getJSONObject(it) }
                    .map { Custom(it.getString("id"), it.optString("name"), it.getString("url")) }
                    .filter { it.url.contains("%s") }
            } catch (_: Exception) { emptyList() }

            fun toJson(list: List<Custom>): String = org.json.JSONArray().apply {
                list.forEach { put(org.json.JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)) }
            }.toString()
        }
    }

    val google = Engine("google", R.string.engine_google,
        // the labels a browser's own search carries: without them Google answers
        // a bare ?q= with a thinner, differently filtered page
        "https://www.google.com/search?q=%s&oq=%s&sourceid=chrome-mobile&ie=UTF-8",
        "https://lens.google.com/",
        "https://gemini.google.com/app",
        "https://suggestqueries.google.com/complete/search?client=firefox&q=%s",
        "https://lens.google.com/uploadbyurl?url=%s")

    val yandex = Engine("yandex", R.string.engine_yandex,
        "https://yandex.ru/search/?text=%s",
        "https://yandex.ru/images/",
        "https://alice.yandex.ru/",
        "https://suggest.yandex.ru/suggest/ff?part=%s",
        "https://yandex.ru/images/search?rpt=imageview&url=%s")

    val duckduckgo = Engine("duckduckgo", R.string.engine_duckduckgo,
        "https://duckduckgo.com/?q=%s",
        "https://duckduckgo.com/?q=&iax=images&ia=images",
        "https://duck.ai/?origin=funnel_home_searchresults",
        "https://duckduckgo.com/ac/?q=%s&type=list")

    val bing = Engine("bing", R.string.engine_bing,
        "https://www.bing.com/search?q=%s",
        "https://www.bing.com/images?q=",
        "https://copilot.microsoft.com/",
        "https://api.bing.com/osjson.aspx?query=%s",
        "https://www.bing.com/images/search?view=detailv2&iss=sbi&q=imgurl:%s")

    val brave = Engine("brave", R.string.engine_brave,
        "https://search.brave.com/search?q=%s",
        "https://search.brave.com/images?q=",
        "https://search.brave.com/chat",
        "https://search.brave.com/api/suggest?q=%s")

    val startpage = Engine("startpage", R.string.engine_startpage,
        "https://www.startpage.com/sp/search?query=%s",
        "https://www.startpage.com/isp/image-search?query=",
        "https://duck.ai/?origin=funnel_home_searchresults")

    val ecosia = Engine("ecosia", R.string.engine_ecosia,
        "https://www.ecosia.org/search?q=%s",
        "https://www.ecosia.org/images?q=",
        "https://www.ecosia.org/chat",
        "https://ac.ecosia.org/autocomplete?q=%s&type=list")

    val builtIn = listOf(google, yandex, duckduckgo, bing, brave, startpage, ecosia)

    fun byId(id: String?): Engine = builtIn.firstOrNull { it.id == id } ?: google

    /** The engines the user added in Settings. */
    fun customs(): List<Engine> = Prefs.customEngines.map {
        Engine(it.id, R.string.engine_custom, it.url, "https://lens.google.com/",
            "https://duck.ai/?origin=funnel_home_searchresults", title = it.name)
    }

    /** Every engine the user can pick: the built-in ones, then their own. */
    fun choices(): List<Engine> = builtIn + customs()

    /** The engine for [id], the user's own ones included; an unknown id is Google. */
    fun resolve(id: String?): Engine = customs().firstOrNull { it.id == id } ?: byId(id)

    /** An engine's name as shown: the user's own go by the name they gave them. */
    fun label(ctx: android.content.Context, engine: Engine): String =
        engine.title?.takeIf { it.isNotBlank() } ?: ctx.getString(engine.nameRes)

    /** «search pages» of every built-in engine: (site name, path, query parameter) —
     *  the site name is compared without its country ending (google.ru = google.com). */
    private val resultPages: List<Triple<String, String, String>> by lazy {
        builtIn.mapNotNull { e ->
            try {
                val t = android.net.Uri.parse(e.urlTemplate.replace("%s", "ZQZ"))
                val param = t.queryParameterNames.firstOrNull { t.getQueryParameter(it) == "ZQZ" } ?: return@mapNotNull null
                Triple(siteName(t.host), (t.path ?: "").trimEnd('/'), param)
            } catch (_: Exception) { null }
        }
    }

    private fun siteName(host: String?): String =
        (host ?: "").lowercase().removePrefix("www.").substringBeforeLast('.')

    /** The words searched for, when [url] is a search engine's results page
     *  (recent searches in the address-bar dropdown are read from history). */
    fun queryOf(url: String): String? {
        if (!url.startsWith("http")) return null
        return try {
            val u = android.net.Uri.parse(url)
            val name = siteName(u.host)
            val path = (u.path ?: "").trimEnd('/')
            val page = resultPages.firstOrNull { it.first == name && it.second == path } ?: return null
            u.getQueryParameter(page.third)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) { null }
    }

    /** Query parameters search sites name the words in, most common first. */
    private val QUERY_PARAMS = listOf("q", "query", "text", "search", "s", "p", "wd", "k", "keywords", "term")

    /**
     * A search template (an address with %s for the words) from what a person
     * pastes: a template as is, an OpenSearch {searchTerms} address, a results
     * page of any search ("…/search?q=cats"), or a bare site, which gets the
     * usual /search?q=. Null when no query can be found in it.
     */
    fun templateFrom(input: String): String? {
        var s = input.trim()
        if (s.isEmpty()) return null
        if (!s.contains("://")) s = "https://" + s
        s = s.replace("{searchTerms}", "%s")
        val uri = try { android.net.Uri.parse(s) } catch (_: Exception) { return null }
        val scheme = uri.scheme?.lowercase()
        if ((scheme != "https" && scheme != "http") || uri.host.isNullOrBlank()) return null
        if (s.contains("%s")) return s
        val param = QUERY_PARAMS.firstOrNull { uri.getQueryParameter(it) != null }
        if (param != null) {
            val b = uri.buildUpon().clearQuery()
            for (name in uri.queryParameterNames) {
                if (name == param) continue
                for (v in uri.getQueryParameters(name)) b.appendQueryParameter(name, v)
            }
            val rest = b.build().toString()
            return rest + (if (rest.contains('?')) "&" else "?") + param + "=%s"
        }
        val path = uri.path.orEmpty()
        if (uri.query == null && (path.isEmpty() || path == "/")) return uri.scheme + "://" + uri.host + "/search?q=%s"
        return null
    }

    fun searchUrl(engineId: String, query: String): String =
        resolve(engineId).urlTemplate.replace("%s", java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20"))

    /** "Find similar" for a page image: the engine's own reverse search, or Google Lens;
     *  an image with no public address (data:, blob:) opens the engine's image page. */
    fun imageSearchByUrl(engineId: String, imageUrl: String): String {
        val e = byId(engineId)
        if (!imageUrl.startsWith("http://", true) && !imageUrl.startsWith("https://", true)) return e.imageSearchUrl
        val t = e.imageByUrlTemplate ?: google.imageByUrlTemplate!!
        return t.replace("%s", java.net.URLEncoder.encode(imageUrl, "UTF-8"))
    }

    fun searchUrlTemplate(engineId: String): (String) -> String = { q -> searchUrl(engineId, q) }
}
