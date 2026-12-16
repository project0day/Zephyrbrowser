package com.zephyr.browser.proxy

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * v1.9.22: the app's one owner of "the VPN" above the tunnel engine.
 *
 * The VPN screen, the home-screen widget and the toggle activity all go through
 * it, so they agree on which profile is "the" profile, see the same state and
 * the same journal. What used to live inside the VPN screen and therefore
 * stopped the moment it closed — the kill-switch (auto-reconnect) and the
 * connection journal — lives here, for as long as the process does.
 *
 * Settings stay where they were: SharedPreferences "vpn_ui".
 */
object VpnController {

    private const val PREFS = "vpn_ui"
    private const val MAX_RECONNECTS = 5
    private const val RECONNECT_GAP_MS = 4_000L

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<(String) -> Unit>()
    private val journal = ArrayDeque<String>()

    private var lastState = WireGuardManager.STATE_IDLE
    private var reconnects = 0
    private var lastReconnectAt = 0L

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        WireGuardManager.onStateChanged = { st -> main.post { onState(st) } }
    }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------------- state ----------------

    val state: String get() = WireGuardManager.state
    val isActive: Boolean get() = WireGuardManager.isActive()

    /** Main-thread listener for every state change (the VPN screen). */
    fun addListener(l: (String) -> Unit) { listeners.add(l) }
    fun removeListener(l: (String) -> Unit) { listeners.remove(l) }

    private fun onState(st: String) {
        if (st == lastState) return
        log("$lastState → $st" + (WireGuardManager.activeProfile?.let { " · $it" } ?: ""))
        val wasUp = lastState == WireGuardManager.STATE_CONNECTED
        lastState = st
        if (st == WireGuardManager.STATE_CONNECTED) reconnects = 0
        if (wasUp && st == WireGuardManager.STATE_FAILED) maybeReconnect()
        com.zephyr.browser.widget.VpnWidgetProvider.updateAll(app)
        for (l in listeners.toList()) try { l(st) } catch (_: Throwable) {}
    }

    // ---------------- profile ----------------

    fun profiles(): List<File> = WireGuardManager.listConfigs(app)

    /** The profile the big button connects: the one chosen last, else the first. */
    fun currentProfile(): File? {
        val path = prefs().getString("last_path", null)
            ?.takeIf { prefs().getString("last_kind", "wg") == "wg" }
        path?.let { File(it) }?.takeIf { it.isFile }?.let { return it }
        return profiles().firstOrNull()
    }

    fun choose(file: File) {
        prefs().edit().putString("last_kind", "wg").putString("last_path", file.absolutePath).apply()
        com.zephyr.browser.widget.VpnWidgetProvider.updateAll(app)
    }

    // ---------------- connect / disconnect ----------------

    /** True when Android still has to show its "allow VPN" dialog (needs an activity). */
    fun needsConsent(): Boolean = try {
        android.net.VpnService.prepare(app) != null
    } catch (_: Throwable) { true }

    /** Connect [file] (consent must already be granted). */
    fun connect(file: File) {
        choose(file)
        WireGuardManager.connectAsync(app, file)
    }

    /**
     * Bring [file] up in place of whatever runs now — another profile picked, or a
     * setting the tunnel only reads at start (scope, excluded apps) changed. The
     * engine runs both steps on one executor, so "down" always finishes first.
     */
    fun restart(file: File) {
        if (isActive) WireGuardManager.disconnect(app)
        connect(file)
    }

    fun disconnect() {
        reconnects = MAX_RECONNECTS   // a deliberate stop is never "repaired"
        WireGuardManager.disconnect(app)
    }

    /** Kill-switch: a tunnel that was up and FAILED (dead tunnel, no handshake,
     *  engine error) comes back by itself — a few times, a few seconds apart. */
    private fun maybeReconnect() {
        if (!prefs().getBoolean("vpn_kill_switch", false)) return
        if (reconnects >= MAX_RECONNECTS || needsConsent()) return
        val gap = RECONNECT_GAP_MS - (System.currentTimeMillis() - lastReconnectAt)
        main.postDelayed({
            if (WireGuardManager.state != WireGuardManager.STATE_FAILED) return@postDelayed
            val f = currentProfile() ?: return@postDelayed
            reconnects++
            lastReconnectAt = System.currentTimeMillis()
            log("kill-switch: #$reconnects")
            WireGuardManager.connectAsync(app, f)
        }, gap.coerceAtLeast(0))
    }

    // ---------------- journal ----------------

    private fun log(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(journal) {
            journal.addLast("$ts  $msg")
            while (journal.size > 60) journal.removeFirst()
        }
    }

    fun journal(): String = synchronized(journal) { journal.joinToString("\n") }
}
