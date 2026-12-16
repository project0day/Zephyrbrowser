package com.zephyr.browser

import org.json.JSONArray
import org.json.JSONObject

/** User-defined menu items (Settings → Меню): a link or a small JavaScript snippet. */
object MenuCustom {

    data class Item(val title: String, val kind: String, val value: String, val icon: String) {
        val isScript get() = kind == "js"
    }

    /** drawable names usable as item icons (all exist in res/drawable). */
    val ICONS = listOf("ic_website", "ic_star_add", "ic_globe", "ic_script", "ic_bookmark",
        "ic_ai", "ic_user", "ic_calendar", "ic_download", "ic_video", "ic_key", "ic_grid")

    fun load(): List<Item> = try {
        val a = JSONArray(Prefs.menuCustom)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val t = o.optString("t"); val v = o.optString("v")
            if (t.isBlank() || v.isBlank()) null
            else Item(t, o.optString("k", "url"), v, o.optString("i", "ic_website"))
        }
    } catch (_: Exception) { emptyList() }

    fun save(items: List<Item>) {
        val a = JSONArray()
        for (it in items) a.put(JSONObject().put("t", it.title).put("k", it.kind).put("v", it.value).put("i", it.icon))
        Prefs.setMenuCustom(a.toString())
    }

    fun iconRes(ctx: android.content.Context, name: String): Int {
        val id = ctx.resources.getIdentifier(name, "drawable", ctx.packageName)
        return if (id != 0) id else R.drawable.ic_website
    }

    fun run(activity: MainActivity, item: Item) {
        if (item.isScript) {
            activity.tabs.current?.webView?.evaluateJavascript(item.value, null)
        } else {
            val url = Urls.normalize(item.value) { q -> SearchEngines.searchUrl(Prefs.engineId, q) }
            activity.tabs.newTab(url, activity.tabs.current?.incognito == true)
        }
    }
}
