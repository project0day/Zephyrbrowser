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
        /** v1.9.23: search by an image's address (%s = encoded image URL); null → Google Lens */
        val imageByUrlTemplate: String? = null
    )

    val google = Engine("google", R.string.engine_google,
        "https://www.google.com/search?q=%s",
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

    /** v1.9.27: «search pages» of every built-in engine: (site name, path, query parameter) —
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

    /** v1.9.27: the words searched for, when [url] is a search engine's results page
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

    fun searchUrl(engineId: String, query: String): String =
        byId(engineId).urlTemplate.replace("%s", java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20"))

    /** «Найти похожее» for a page image: the engine's own reverse search, or Google Lens;
     *  an image with no public address (data:, blob:) opens the engine's image page. */
    fun imageSearchByUrl(engineId: String, imageUrl: String): String {
        val e = byId(engineId)
        if (!imageUrl.startsWith("http://", true) && !imageUrl.startsWith("https://", true)) return e.imageSearchUrl
        val t = e.imageByUrlTemplate ?: google.imageByUrlTemplate!!
        return t.replace("%s", java.net.URLEncoder.encode(imageUrl, "UTF-8"))
    }

    fun searchUrlTemplate(engineId: String): (String) -> String = { q -> searchUrl(engineId, q) }
}
