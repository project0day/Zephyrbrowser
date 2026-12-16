package com.zephyr.browser

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * v1.9.16 (user: «где метео?»): a tiny weather line for the Aurora home —
 * «☀ +4° Москва».
 *
 * v1.9.18 (user: «погода не обновляется»): wttr.in served observations that
 * were hours old (its upstream cache), so the chip looked frozen. Now:
 *  • the PLACE is the city the user picked, or — automatic — the city wttr.in
 *    guesses from the network address (cached 6 h; only the name is used);
 *  • the place is geocoded once (Open-Meteo geocoding, cached per name);
 *  • the WEATHER comes from Open-Meteo `current` (model data refreshed every
 *    15 min, no API key). wttr.in stays as a last-resort fallback.
 * Refreshed every 15 minutes; memory + disk cache so the chip shows instantly.
 */
object Weather {
    data class Now(val icon: String, val temp: String, val place: String)

    private const val TTL = 15 * 60 * 1000L
    private const val AUTO_PLACE_TTL = 6 * 3600 * 1000L
    @Volatile private var mem: Now? = null
    @Volatile private var memAt = 0L
    @Volatile private var memCity = ""

    private fun file(ctx: Context) = File(ctx.filesDir, "weather2.json")

    /** The user picked another city — drop the old reading. */
    fun invalidate(ctx: Context) {
        mem = null; memAt = 0L
        try { file(ctx).delete() } catch (_: Exception) {}
    }

    /** Last known value (memory → disk), or null. Cheap; safe on the main thread. */
    fun cached(ctx: Context): Now? {
        if (mem != null && memCity == Prefs.weatherCity) return mem
        return try {
            val f = file(ctx)
            if (!f.exists()) return null
            val o = JSONObject(f.readText())
            if (o.optString("city") != Prefs.weatherCity) return null
            val n = Now(o.optString("icon"), o.optString("temp"), o.optString("place"))
            if (n.temp.isEmpty()) return null
            mem = n; memAt = o.optLong("at"); memCity = o.optString("city")
            n
        } catch (_: Exception) { null }
    }

    fun isFresh(): Boolean = mem != null && memCity == Prefs.weatherCity &&
        System.currentTimeMillis() - memAt < TTL

    /** Blocking network fetch — call from a background dispatcher. */
    fun fetch(ctx: Context): Now? {
        if (isFresh()) return mem
        val city = Prefs.weatherCity
        val now = try { fetchOpenMeteo(ctx, city) } catch (_: Exception) { null }
            ?: try { fetchWttr(city) } catch (_: Exception) { null }
            ?: return mem
        mem = now; memAt = System.currentTimeMillis(); memCity = city
        try {
            file(ctx).writeText(JSONObject().apply {
                put("icon", now.icon); put("temp", now.temp); put("place", now.place)
                put("at", memAt); put("city", city)
            }.toString())
        } catch (_: Exception) {}
        return now
    }

    // ---------------- Open-Meteo ----------------

    private fun lang() = if (java.util.Locale.getDefault().language == "ru") "ru" else "en"

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 5000
        c.setRequestProperty("User-Agent", "curl/8.0")
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("http ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    /** Name of the city guessed from the network address (cached 6 h). */
    private fun autoPlace(ctx: Context): String {
        val f = File(ctx.filesDir, "weather_place.txt")
        try {
            if (f.exists() && System.currentTimeMillis() - f.lastModified() < AUTO_PLACE_TTL) {
                f.readText().trim().takeIf { it.isNotEmpty() }?.let { return it }
            }
        } catch (_: Exception) {}
        val raw = get("https://wttr.in/?format=%l").trim()
        if (raw.isEmpty() || raw.contains("<") || raw.length > 120) throw java.io.IOException("no place")
        val name = raw.substringBefore(',').trim()
        try { f.writeText(name) } catch (_: Exception) {}
        return name
    }

    private data class Geo(val lat: Double, val lon: Double, val name: String)

    private fun geocode(ctx: Context, name: String): Geo {
        val key = "geo_" + name.lowercase().hashCode()
        val f = File(ctx.filesDir, "$key.json")
        try {
            if (f.exists()) {
                val o = JSONObject(f.readText())
                return Geo(o.getDouble("lat"), o.getDouble("lon"), o.getString("name"))
            }
        } catch (_: Exception) {}
        val body = get("https://geocoding-api.open-meteo.com/v1/search?count=1&language=${lang()}&name=" +
            URLEncoder.encode(name, "UTF-8"))
        val r = JSONObject(body).optJSONArray("results")?.optJSONObject(0) ?: throw java.io.IOException("unknown city")
        val g = Geo(r.getDouble("latitude"), r.getDouble("longitude"), r.optString("name", name))
        try { f.writeText(JSONObject().put("lat", g.lat).put("lon", g.lon).put("name", g.name).toString()) } catch (_: Exception) {}
        return g
    }

    private fun fetchOpenMeteo(ctx: Context, city: String): Now {
        val place = city.ifEmpty { autoPlace(ctx) }
        val g = geocode(ctx, place)
        val body = get("https://api.open-meteo.com/v1/forecast?latitude=${g.lat}&longitude=${g.lon}" +
            "&current=temperature_2m,weather_code,is_day&timezone=auto")
        val cur = JSONObject(body).getJSONObject("current")
        val t = Math.round(cur.getDouble("temperature_2m")).toInt()
        val temp = (if (t > 0) "+$t" else "$t") + "°"
        return Now(icon(cur.optInt("weather_code"), cur.optInt("is_day", 1) == 1), temp, g.name)
    }

    /** WMO weather code → emoji. */
    private fun icon(code: Int, day: Boolean): String = when (code) {
        0 -> if (day) "☀️" else "🌙"
        1 -> if (day) "🌤️" else "🌙"
        2 -> "⛅"
        3 -> "☁️"
        45, 48 -> "🌫️"
        in 51..57 -> "🌦️"
        in 61..67, in 80..82 -> "🌧️"
        in 71..77, 85, 86 -> "🌨️"
        in 95..99 -> "⛈️"
        else -> "🌡️"
    }

    // ---------------- fallback: wttr.in ----------------

    private fun fetchWttr(city: String): Now? {
        val c = URLEncoder.encode(city, "UTF-8").replace("+", "%20")
        val raw = get("https://wttr.in/$c?format=%c|%t|%l&m&lang=${lang()}").trim()
        val p = raw.split('|')
        if (p.size < 3 || raw.contains("<") || raw.length > 200) return null
        val temp = p[1].trim().replace("°C", "°").replace("+0°", "0°")
        val place = p[2].trim().substringBefore(',').replaceFirstChar { it.uppercase() }
        if (temp.isEmpty()) return null
        return Now(p[0].trim(), temp, place)
    }
}
