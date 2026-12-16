package com.zephyr.browser.proxy

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/**
 * v1.9.22: where things are, for the VPN screen's map.
 *
 *  - a profile's server: its Endpoint host → IP → place;
 *  - "you": this device's public address → place, looked up while NO tunnel is
 *    up (otherwise it would be the server's);
 *  - the exit: the public address seen THROUGH the tunnel once it is up — where
 *    sites really see you, which is what the map shows as the destination.
 *
 * Lookups go to ipwho.is over HTTPS (an address in, a city out; no key, no
 * account) and are cached in SharedPreferences "vpn_geo", so the screen asks at
 * most once per server and every few hours for "you". Nothing is asked when the
 * map is switched off (VPN screen → "Connection map"). Blocking: call off the
 * main thread.
 */
object VpnGeo {

    /** [ip]: the address the place was looked up for (empty in caches older than v1.9.23). */
    data class Place(val lat: Double, val lon: Double, val city: String, val cc: String, val ip: String = "")

    private const val PREFS = "vpn_geo"
    private const val SELF_TTL = 6 * 3600_000L
    private const val EXIT_TTL = 3600_000L

    fun mapEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences("vpn_ui", Context.MODE_PRIVATE).getBoolean("vpn_map", true)

    /** The host of a profile's first `Endpoint = host:port` (IPv6 in brackets too). */
    fun endpointHost(file: File): String? = try {
        file.readLines().asSequence()
            .map { it.trim() }
            .firstOrNull { it.lowercase().replace(" ", "").startsWith("endpoint=") }
            ?.substringAfter('=')?.substringBefore('#')?.trim()
            ?.let { ep ->
                if (ep.startsWith("[")) ep.substringAfter('[').substringBefore(']')
                else ep.substringBeforeLast(':')
            }?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) { null }

    /** Cached place of a profile's server, or null (no lookup here). */
    fun cachedServer(ctx: Context, file: File): Place? =
        endpointHost(file)?.let { read(ctx, "host:$it", Long.MAX_VALUE) }

    /** Place of a profile's server — cached, else looked up. */
    fun server(ctx: Context, file: File): Place? {
        val host = endpointHost(file) ?: return null
        read(ctx, "host:$host", Long.MAX_VALUE)?.let { return it }
        val ip = try { InetAddress.getByName(host).hostAddress } catch (_: Exception) { null } ?: return null
        return lookup("https://ipwho.is/$ip")?.also { write(ctx, "host:$host", it) }
    }

    /** "You": refreshed only while no tunnel is up, else the last known. */
    fun self(ctx: Context): Place? {
        // an entry without its address (pre-1.9.23) can't vouch for exits: refresh it
        val cached = read(ctx, "self", SELF_TTL)?.takeIf { it.ip.isNotEmpty() }
        if (cached != null || WireGuardManager.isActive()) return cached ?: read(ctx, "self", Long.MAX_VALUE)
        return lookup("https://ipwho.is/")?.also { write(ctx, "self", it) } ?: read(ctx, "self", Long.MAX_VALUE)
    }

    /**
     * Where sites see this device now, through the tunnel ([profile] keys the cache).
     *
     * v1.9.23 (user: a Canadian profile showed "you" as the exit). Two ways the
     * answer came from OUTSIDE the tunnel: the "you" lookup's kept-alive socket was
     * reused after the tunnel came up (an open TCP connection keeps its old route),
     * and the engine reports UP before the first handshake. So: no socket reuse
     * ([lookup]), wait for a handshake, and an answer equal to your own address is
     * not an exit at all — it is neither returned nor cached.
     */
    fun exit(ctx: Context, profile: String): Place? {
        cachedExit(ctx, profile)?.let { return it }
        if (!awaitHandshake()) return null
        val p = lookup("https://ipwho.is/") ?: return null
        if (p.ip.isEmpty() || p.ip == read(ctx, "self", Long.MAX_VALUE)?.ip) return null
        write(ctx, "exit:$profile", p)
        return p
    }

    /** Only answers that carry their address count: older entries can't prove they were tunnelled. */
    fun cachedExit(ctx: Context, profile: String): Place? {
        val p = read(ctx, "exit:$profile", EXIT_TTL) ?: return null
        val self = read(ctx, "self", Long.MAX_VALUE)
        return p.takeIf { it.ip.isNotEmpty() && it.ip != self?.ip }
    }

    /** Blocks up to ~15 s for the tunnel's first handshake; false if it never came or the tunnel went away. */
    private fun awaitHandshake(): Boolean {
        repeat(15) {
            if (WireGuardManager.state != WireGuardManager.STATE_CONNECTED) return false
            WireGuardManager.pollStats()
            if (WireGuardManager.handshakeAgoMs > 0) return true
            try { Thread.sleep(1000) } catch (_: InterruptedException) { return false }
        }
        return false
    }

    private fun lookup(url: String): Place? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 6000
        c.setRequestProperty("Accept", "application/json")
        // never pooled: a socket opened before the tunnel keeps its old route
        c.setRequestProperty("Connection", "close")
        c.useCaches = false
        val body = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        c.disconnect()
        val j = JSONObject(body)
        if (!j.optBoolean("success", false)) null
        else Place(j.getDouble("latitude"), j.getDouble("longitude"),
            j.optString("city", ""), j.optString("country_code", ""), j.optString("ip", ""))
    } catch (_: Exception) { null }

    private fun read(ctx: Context, key: String, ttl: Long): Place? {
        val v = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null) ?: return null
        val p = v.split('|')
        if (p.size < 5) return null
        val at = p[4].toLongOrNull() ?: return null
        if (System.currentTimeMillis() - at > ttl) return null
        return Place(p[0].toDoubleOrNull() ?: return null, p[1].toDoubleOrNull() ?: return null, p[2], p[3],
            p.getOrElse(5) { "" })
    }

    private fun write(ctx: Context, key: String, p: Place) {
        val city = p.city.replace('|', ' ')
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(key, "${p.lat}|${p.lon}|$city|${p.cc}|${System.currentTimeMillis()}|${p.ip}").apply()
    }
}
