package com.zephyr.browser

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Network search suggestions (OpenSearch JSON: ["query", ["s1", "s2", ...]]). */
object SearchSuggest {

    private val cache = object : LinkedHashMap<String, List<String>>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<String>>?) = size > 64
    }

    /** Blocking; call from a background thread. Never throws — returns empty on any failure. */
    fun fetch(engine: SearchEngines.Engine, query: String, max: Int = 6): List<String> {
        val tpl = engine.suggestTemplate ?: SearchEngines.duckduckgo.suggestTemplate ?: return emptyList()
        val q = query.trim()
        if (q.isEmpty() || q.length > 100) return emptyList()
        val key = engine.id + "\u0000" + q.lowercase()
        synchronized(cache) { cache[key]?.let { return it.take(max) } }
        return try {
            val url = tpl.replace("%s", URLEncoder.encode(q, "UTF-8"))
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 2500
            c.readTimeout = 2500
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126 Mobile Safari/537.36")
            c.setRequestProperty("Accept", "application/json")
            try {
                if (c.responseCode != 200) return emptyList()
                val ct = c.contentType ?: ""
                val cs = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE).find(ct)?.groupValues?.get(1) ?: "UTF-8"
                val body = c.inputStream.bufferedReader(charset(cs)).use { it.readText() }
                val arr = JSONArray(body)
                val list = arr.optJSONArray(1) ?: return emptyList()
                val out = ArrayList<String>()
                for (i in 0 until list.length()) {
                    val v = list.opt(i)
                    // Some engines return objects/arrays per item; take the plain string only.
                    val s = (v as? String)?.trim() ?: continue
                    if (s.isNotEmpty() && !s.equals(q, true)) out.add(s)
                }
                synchronized(cache) { cache[key] = out }
                out.take(max)
            } finally { c.disconnect() }
        } catch (_: Exception) { emptyList() }
    }
}
