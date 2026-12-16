package com.zephyr.browser.proxy

import android.content.Context
import java.io.File
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * v1.9.23: how fast each profile's server answers, for the VPN screen's list.
 *
 * A WireGuard server only answers a handshake made with the profile's keys, so
 * the check is an ICMP echo to the Endpoint host — the system `ping` binary,
 * which Android lets any app run. It tells whether the server is up and how far
 * it is, not whether the keys are still valid; a server that drops ICMP shows
 * as «no answer» even if the tunnel works.
 *
 * While a tunnel is up the echo would travel through it (twice the distance),
 * so the screen measures only while disconnected; results stay cached for the
 * process. Switched off with VPN screen → «Server ping». Blocking: call off the
 * main thread.
 */
object VpnPing {

    /** ms of the last answer, or [NO_ANSWER]. Keyed by the Endpoint host. */
    const val NO_ANSWER = -1

    private const val TIMEOUT_S = 2
    private val results = ConcurrentHashMap<String, Int>()

    fun enabled(ctx: Context): Boolean =
        ctx.getSharedPreferences("vpn_ui", Context.MODE_PRIVATE).getBoolean("vpn_ping", true)

    /** The last measured value of a profile, or null when not measured yet. */
    fun cached(file: File): Int? = VpnGeo.endpointHost(file)?.let { results[it] }

    /** Measures a profile's server now; null when the profile has no Endpoint. */
    fun measure(file: File): Int? {
        val host = VpnGeo.endpointHost(file) ?: return null
        val ms = echo(host) ?: NO_ANSWER
        results[host] = ms
        return ms
    }

    private fun echo(host: String): Int? {
        val addr = try { InetAddress.getByName(host) } catch (_: Exception) { return null }
        val bin = if (addr is java.net.Inet6Address) "/system/bin/ping6" else "/system/bin/ping"
        val p = try {
            ProcessBuilder(bin, "-n", "-c", "1", "-W", TIMEOUT_S.toString(), addr.hostAddress ?: return null)
                .redirectErrorStream(true).start()
        } catch (_: Exception) { return null }
        return try {
            if (!p.waitFor(TIMEOUT_S + 2L, TimeUnit.SECONDS)) return null
            val out = p.inputStream.bufferedReader().use { it.readText() }
            TIME_RE.find(out)?.groupValues?.get(1)?.toDoubleOrNull()?.let { Math.round(it).toInt().coerceAtLeast(1) }
        } catch (_: Exception) {
            null
        } finally {
            p.destroy()
        }
    }

    private val TIME_RE = Regex("""time[=<]\s*([0-9.]+)\s*ms""")
}
