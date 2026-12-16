package com.zephyr.browser.settings

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.panels.PanelUi
import com.zephyr.browser.proxy.ProxyHelper
import com.zephyr.browser.proxy.VpnController
import com.zephyr.browser.proxy.VpnGeo
import com.zephyr.browser.proxy.VpnPing
import com.zephyr.browser.proxy.WireGuardManager
import com.zephyr.browser.ui.VpnMapView
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * v1.9.22 VPN & proxy screen.
 *
 *  - HERO: state line, a dotted world map (where you are → where sites see you;
 *    the dot flies to the server on connect), traffic/uptime and ONE big button;
 *  - scope: whole phone / browser only (a live tunnel restarts to apply it);
 *  - profiles: the radio marks the profile the button (and the home-screen
 *    widget) connects; ⋮ for share/delete; long press for multi-select;
 *  - protection: kill-switch, apps outside the VPN, the map itself (it is what
 *    asks ipwho.is for places — off means no lookups), IP/DNS leak check, log;
 *  - browser proxy: chips with inline host/port for HTTP, the Orbot card.
 *
 * The VPN itself — state, kill-switch, journal, "current profile" — is owned
 * by [VpnController]; this screen only shows it and sends it commands.
 */
class ProxyPrefsFragment : Fragment() {

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var col: LinearLayout

    private val uiPrefs by lazy { requireContext().getSharedPreferences("vpn_ui", Context.MODE_PRIVATE) }

    // hero (updated in place)
    private lateinit var stateDot: View
    private lateinit var stateTitle: TextView
    private lateinit var protoChip: TextView
    private lateinit var stateSub: TextView
    private lateinit var mapFrame: FrameLayout
    private lateinit var map: VpnMapView
    private lateinit var statsLine: TextView
    private lateinit var bigButton: TextView

    // scope segmented control
    private lateinit var segPhone: TextView
    private lateinit var segBrowser: TextView

    // profiles
    private lateinit var profilesList: LinearLayout
    private lateinit var selectionBar: LinearLayout
    private lateinit var selectionCount: TextView
    private val selected = mutableSetOf<String>()
    private var lastListSig: String? = null
    private lateinit var pingPill: View
    private var pinging = false

    // protection / proxy cards are rebuilt as a whole when they change
    private lateinit var protectionCard: LinearLayout
    private lateinit var proxyBox: LinearLayout

    /** Profile name → its server's place, as far as known (map dots, row badges). */
    private val serverPlaces = HashMap<String, VpnGeo.Place>()
    private var selfPlace: VpnGeo.Place? = null

    private var pendingConnect: File? = null

    private val consentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()) { res ->
        val f = pendingConnect
        pendingConnect = null
        if (f == null) return@registerForActivityResult
        if (res.resultCode == android.app.Activity.RESULT_OK) VpnController.restart(f)
        else context?.let { Toast.makeText(it, R.string.vpn_consent_denied, Toast.LENGTH_SHORT).show() }
    }

    private val confImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) importConf(uris) }

    private val stateListener: (String) -> Unit = { st ->
        render()
        reloadProfiles()
        if (st == WireGuardManager.STATE_CONNECTED) lookupExit()
    }

    /** 1 s ticker for traffic and uptime — runs only while the tunnel is up and the screen is visible. */
    private val ticker = object : Runnable {
        override fun run() {
            if (!isAdded || !VpnController.isActive) return
            WireGuardManager.pollStats()
            renderStats()
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val act = activity as? SettingsActivity ?: return View(context)
        val ctx = requireContext()
        val root = act.buildScreen(R.string.set_proxy)
        col = SettingsUi.screen(ctx)
        root.addView(SettingsUi.scrollOf(col), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        build(ctx)
        return root
    }

    override fun onStart() {
        super.onStart()
        VpnController.addListener(stateListener)
        render()
        reloadProfiles()
        loadPlaces()
        // servers not measured yet in this process (the rest keep their value)
        io.launch {
            val fresh = VpnController.profiles().filter { VpnPing.cached(it) == null }
            if (fresh.isNotEmpty()) withContext(Dispatchers.Main) { pingProfiles(fresh) }
        }
    }

    /** v1.9.23: measures the servers of [files], a few at a time, and redraws the
     *  list as answers come. Not while a tunnel is up — the echo would go through it. */
    private fun pingProfiles(files: List<File>, manual: Boolean = false) {
        val ctx = context ?: return
        if (!VpnPing.enabled(ctx) || files.isEmpty()) return
        if (VpnController.isActive) {
            if (manual) Toast.makeText(ctx, R.string.vpn_ping_tunnel_up, Toast.LENGTH_SHORT).show()
            return
        }
        if (pinging) return
        pinging = true
        io.launch {
            try {
                files.chunked(PING_PARALLEL).forEach { batch ->
                    batch.map { f -> async { VpnPing.measure(f) } }.awaitAll()
                    withContext(Dispatchers.Main) { reloadProfiles() }
                }
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { pinging = false }
            }
        }
    }

    override fun onStop() {
        VpnController.removeListener(stateListener)
        ui.removeCallbacks(ticker)
        super.onStop()
    }

    override fun onDestroy() {
        io.cancel()
        super.onDestroy()
    }

    // =====================================================================
    // Layout (built once)
    // =====================================================================

    private fun build(ctx: Context) {
        col.removeAllViews()
        if (!ProxyHelper.proxySupported()) {
            col.addView(SettingsUi.gradientCard(ctx, getString(R.string.proxy_not_supported),
                getString(R.string.about_engine), intArrayOf(0xFFEA580C.toInt(), 0xFFEC4899.toInt())) { })
        }
        addHero(ctx)
        addScope(ctx)
        addProfiles(ctx)
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.vpn_section_protection)))
        protectionCard = SettingsUi.groupCard(ctx)
        col.addView(protectionCard)
        fillProtection(ctx)
        col.addView(SettingsUi.sectionHeader(ctx, getString(R.string.proxy_browser_section)))
        proxyBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(proxyBox)
        fillProxy(ctx)
    }

    // ---------------- hero ----------------

    private fun addHero(ctx: Context) {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(10), dp(10), dp(10), dp(10))
            }
            background = GradientDrawable().apply {
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(0xFF221E2E.toInt(), 0xFF14121B.toInt())
                cornerRadius = dp(24).toFloat()
            }
        }
        col.addView(card)

        // state row: ● title ......... [WG]
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        stateDot = View(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(GREY) }
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(8) }
        }
        row.addView(stateDot)
        stateTitle = TextView(ctx).apply {
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(stateTitle)
        protoChip = TextView(ctx).apply {
            textSize = 10.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xCCFFFFFF.toInt())
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply { setColor(0x1FFFFFFF); cornerRadius = dp(10).toFloat() }
        }
        row.addView(protoChip)
        card.addView(row)

        stateSub = TextView(ctx).apply {
            textSize = 12.5f
            setTextColor(0x99FFFFFF.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(17), dp(2), 0, 0)
            setOnClickListener { showJournal() }
        }
        card.addView(stateSub)

        map = VpnMapView(ctx).apply {
            landColor = 0x38FFFFFF
            accent = SettingsUi.accent(ctx)
        }
        mapFrame = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(176)).apply { topMargin = dp(12) }
            background = GradientDrawable().apply { setColor(0x14FFFFFF); cornerRadius = dp(18).toFloat() }
            clipToOutline = true
            addView(map, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        card.addView(mapFrame)

        statsLine = TextView(ctx).apply {
            textSize = 12.5f
            setTextColor(0xB3FFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }
        card.addView(statsLine)

        bigButton = TextView(ctx).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52))
            background = GradientDrawable().apply { cornerRadius = dp(26).toFloat() }
            foreground = PanelUi.ripple(ctx)
            isClickable = true
            setOnClickListener { onBigButton() }
        }
        card.addView(bigButton)
        applyMapVisibility()
    }

    private fun applyMapVisibility() {
        mapFrame.visibility = if (VpnGeo.mapEnabled(requireContext())) View.VISIBLE else View.GONE
    }

    // ---------------- scope ----------------

    private fun addScope(ctx: Context) {
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(12), 0, dp(12), dp(4))
            }
            background = GradientDrawable().apply {
                setColor(SettingsUi.themedColor(ctx, R.attr.colorSurface, 0xFFFFFFFF.toInt()))
                cornerRadius = dp(18).toFloat()
            }
        }
        fun seg(textRes: Int, browserOnly: Boolean) = TextView(ctx).apply {
            text = getString(textRes)
            gravity = Gravity.CENTER
            textSize = 13.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8), dp(9), dp(8), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            isClickable = true
            setOnClickListener { setScope(browserOnly) }
        }
        segPhone = seg(R.string.vpn_scope_phone, false)
        segBrowser = seg(R.string.vpn_scope_browser, true)
        box.addView(segPhone)
        box.addView(segBrowser)
        col.addView(box)
        col.addView(SettingsUi.note(ctx, R.string.vpn_browser_only_sum))
        renderScope()
    }

    private fun setScope(browserOnly: Boolean) {
        if (uiPrefs.getBoolean("browser_only", false) == browserOnly) return
        uiPrefs.edit().putBoolean("browser_only", browserOnly).apply()
        renderScope()
        restartIfActive()
    }

    private fun renderScope() {
        val ctx = context ?: return
        val on = uiPrefs.getBoolean("browser_only", false)
        val accent = SettingsUi.accent(ctx)
        val onText = SettingsUi.themedColor(ctx, R.attr.colorOnSurface)
        val offText = SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant)
        for ((v, active) in listOf(segPhone to !on, segBrowser to on)) {
            v.background = if (active) GradientDrawable().apply {
                setColor((accent and 0x00FFFFFF) or 0x2E000000)
                cornerRadius = dp(14).toFloat()
            } else null
            v.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            v.setTextColor(if (active) onText else offText)
        }
    }

    /** A setting the tunnel reads only at start changed: bring it back up with it. */
    private fun restartIfActive() {
        if (!VpnController.isActive) return
        val f = VpnController.currentProfile() ?: return
        VpnController.restart(f)
        context?.let { Toast.makeText(it, R.string.vpn_applied_reconnect, Toast.LENGTH_SHORT).show() }
    }

    // =====================================================================
    // Hero rendering
    // =====================================================================

    private fun render() {
        val ctx = context ?: return
        if (!this::bigButton.isInitialized) return
        val st = VpnController.state
        val current = VpnController.currentProfile()
        val accent = SettingsUi.accent(ctx)

        val (title, dot) = when (st) {
            WireGuardManager.STATE_CONNECTING -> getString(R.string.vpn_state_connecting) to AMBER
            WireGuardManager.STATE_CONNECTED -> getString(R.string.vpn_state_connected) to GREEN
            WireGuardManager.STATE_FAILED -> getString(R.string.vpn_state_failed) to RED
            else -> getString(R.string.vpn_state_idle) to GREY
        }
        stateTitle.text = title
        (stateDot.background as? GradientDrawable)?.setColor(dot)

        val profileName = if (VpnController.isActive) WireGuardManager.activeProfile ?: current?.nameWithoutExtension
                          else current?.nameWithoutExtension
        val proto = when {
            VpnController.isActive -> if (WireGuardManager.usingAmnezia) "AWG" else "WG"
            current != null -> null
            else -> null
        }
        protoChip.text = proto ?: ""
        protoChip.visibility = if (proto != null) View.VISIBLE else View.GONE

        stateSub.text = when {
            st == WireGuardManager.STATE_FAILED ->
                (WireGuardManager.lastError ?: "") + " · " + getString(R.string.vpn_log_hint)
            profileName != null -> {
                val city = placeFor(profileName)?.let { label(it) }
                listOfNotNull(profileName, city).joinToString(" · ")
            }
            else -> getString(R.string.vpn_no_profile_hint)
        }

        // big button
        val (text, bg, fg) = when (st) {
            WireGuardManager.STATE_CONNECTING -> Triple(getString(R.string.cancel), 0x2EFBBF24, AMBER)
            WireGuardManager.STATE_CONNECTED -> Triple(getString(R.string.vpn_disconnect), 0x1FFFFFFF, WHITE)
            WireGuardManager.STATE_FAILED -> Triple(getString(R.string.vpn_retry), accent, WHITE)
            else -> Triple(
                getString(if (current == null) R.string.vpn_import_conf else R.string.vpn_connect),
                accent, WHITE)
        }
        bigButton.text = text
        bigButton.setTextColor(fg)
        (bigButton.background as? GradientDrawable)?.setColor(bg)

        // map
        map.setPhase(when (st) {
            WireGuardManager.STATE_CONNECTING -> VpnMapView.CONNECTING
            WireGuardManager.STATE_CONNECTED -> VpnMapView.CONNECTED
            else -> VpnMapView.IDLE
        })
        val target = profileName?.let { placeFor(it) }
        map.setPlaces(selfPlace, getString(R.string.vpn_you),
            target, target?.let { label(it) } ?: (profileName ?: ""),
            serverPlaces.values.toList())

        renderStats()
        ui.removeCallbacks(ticker)
        if (VpnController.isActive) ui.postDelayed(ticker, 1000)
    }

    private fun renderStats() {
        val ctx = context ?: return
        statsLine.text = if (VpnController.state == WireGuardManager.STATE_CONNECTED) {
            val rx = Formatter.formatShortFileSize(ctx, WireGuardManager.bytesIn)
            val tx = Formatter.formatShortFileSize(ctx, WireGuardManager.bytesOut)
            val since = WireGuardManager.upSince
            val up = if (since > 0) DateUtils.formatElapsedTime((System.currentTimeMillis() - since) / 1000) else "—"
            "↓ $rx     ↑ $tx     ⏱ $up"
        } else if (VpnController.state == WireGuardManager.STATE_CONNECTING) {
            getString(R.string.vpn_hero_connecting)
        } else {
            getString(R.string.vpn_hero_hint)
        }
    }

    /** Where the map's dot goes for [profile]: the exit seen through the tunnel, else its server. */
    private fun placeFor(profile: String): VpnGeo.Place? {
        val ctx = context ?: return null
        if (!VpnGeo.mapEnabled(ctx)) return null
        if (VpnController.state == WireGuardManager.STATE_CONNECTED &&
            WireGuardManager.activeProfile.equals(profile, ignoreCase = true)) {
            VpnGeo.cachedExit(ctx, profile)?.let { return it }
        }
        return serverPlaces[profile]
    }

    private fun label(p: VpnGeo.Place): String =
        listOf(p.city, p.cc).filter { it.isNotBlank() }.joinToString(", ")

    // =====================================================================
    // Geo lookups (IO; only when the map is on)
    // =====================================================================

    private fun loadPlaces() {
        val ctx = context?.applicationContext ?: return
        if (!VpnGeo.mapEnabled(ctx)) return
        io.launch {
            val files = VpnController.profiles()
            // cached first, so the map is right immediately
            val cached = files.mapNotNull { f -> VpnGeo.cachedServer(ctx, f)?.let { f.nameWithoutExtension to it } }
            withContext(Dispatchers.Main) {
                cached.forEach { (n, p) -> serverPlaces[n] = p }
                render()
            }
            val me = VpnGeo.self(ctx)
            val fresh = files.mapNotNull { f -> VpnGeo.server(ctx, f)?.let { f.nameWithoutExtension to it } }
            withContext(Dispatchers.Main) {
                if (!isAdded) return@withContext
                selfPlace = me
                fresh.forEach { (n, p) -> serverPlaces[n] = p }
                render()
                lastListSig = null
                reloadProfiles()
            }
            if (VpnController.state == WireGuardManager.STATE_CONNECTED) lookupExit()
        }
    }

    private fun lookupExit() {
        val ctx = context?.applicationContext ?: return
        if (!VpnGeo.mapEnabled(ctx)) return
        val prof = WireGuardManager.activeProfile ?: return
        io.launch {
            VpnGeo.exit(ctx, prof) ?: return@launch
            withContext(Dispatchers.Main) { if (isAdded) render() }
        }
    }

    // =====================================================================
    // Commands
    // =====================================================================

    private fun onBigButton() {
        when (VpnController.state) {
            WireGuardManager.STATE_CONNECTING, WireGuardManager.STATE_CONNECTED -> VpnController.disconnect()
            else -> {
                val f = VpnController.currentProfile()
                if (f == null) pickConf() else connect(f)
            }
        }
    }

    /** Connect [file] — asking Android's VPN consent first when needed. */
    private fun connect(file: File) {
        val ctx = context ?: return
        VpnController.choose(file)
        try {
            val prep = android.net.VpnService.prepare(ctx)
            if (prep != null) {
                pendingConnect = file
                consentLauncher.launch(prep)
            } else {
                VpnController.restart(file)
            }
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(ctx, R.string.vpn_no_vpn_support, Toast.LENGTH_LONG).show()
        }
        render()
    }

    private fun showJournal() {
        val ctx = context ?: return
        val text = buildString {
            append(VpnController.journal().ifEmpty { getString(R.string.vpn_log_empty) })
            val err = WireGuardManager.lastError
            if (VpnController.state == WireGuardManager.STATE_FAILED && !err.isNullOrEmpty()) append("\n\n").append(err)
        }
        ZDialogBuilder(ctx)
            .setTitle(R.string.vpn_log_title)
            .setMessage(text)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    // =====================================================================
    // Profiles
    // =====================================================================

    private fun addProfiles(ctx: Context) {
        // header: title ...... [⤓ Import .conf]
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, dp(14), 0)
        }
        header.addView(SettingsUi.sectionHeader(ctx, getString(R.string.vpn_profiles_all)).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        fun pill(icon: Int, label: String, onClick: () -> Unit) = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor((SettingsUi.accent(ctx) and 0x00FFFFFF) or 0x24000000)
                cornerRadius = dp(14).toFloat()
            }
            foreground = PanelUi.ripple(ctx)
            isClickable = true
            setOnClickListener { onClick() }
            addView(ImageView(ctx).apply {
                setImageResource(icon)
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15))
                imageTintList = ColorStateList.valueOf(SettingsUi.accent(ctx))
            })
            addView(TextView(ctx).apply {
                text = label
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(5), 0, 0, 0)
                maxLines = 1
                setTextColor(SettingsUi.accent(ctx))
            })
        }
        pingPill = pill(R.drawable.ic_timer, getString(R.string.vpn_ping_button)) {
            pingProfiles(VpnController.profiles(), manual = true)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }
            visibility = if (VpnPing.enabled(ctx)) View.VISIBLE else View.GONE
        }
        header.addView(pingPill)
        header.addView(pill(R.drawable.ic_download, getString(R.string.vpn_import_conf)) { pickConf() })
        col.addView(header)

        selectionBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(4), dp(6), dp(4))
            background = GradientDrawable().apply {
                setColor(SettingsUi.themedColor(ctx, R.attr.colorPrimaryContainer, 0x337C5CE0))
                cornerRadius = dp(16).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(12), 0, dp(12), dp(8))
            }
            visibility = View.GONE
        }
        selectionCount = TextView(ctx).apply {
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        selectionBar.addView(selectionCount)
        fun barBtn(icon: Int, desc: String, tint: Int, onClick: () -> Unit) = ImageButton(ctx).apply {
            setImageResource(icon)
            background = PanelUi.ripple(ctx)
            setPadding(dp(9), dp(9), dp(9), dp(9))
            imageTintList = ColorStateList.valueOf(tint)
            contentDescription = desc
            setOnClickListener { onClick() }
        }
        selectionBar.addView(barBtn(R.drawable.ic_check, getString(R.string.vpn_select_all),
            SettingsUi.accent(ctx)) { selectAll() })
        selectionBar.addView(barBtn(R.drawable.ic_delete, getString(R.string.vpn_delete_selected),
            RED) { confirmDeleteSelected() })
        selectionBar.addView(barBtn(R.drawable.ic_close, getString(android.R.string.cancel),
            SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant)) { exitSelection() })
        col.addView(selectionBar)

        profilesList = SettingsUi.groupCard(ctx)
        col.addView(profilesList)
    }

    /** [ping]: ms, [VpnPing.NO_ANSWER], or null (not measured / ping off). */
    private data class ProfileRow(val file: File, val amnezia: Boolean, val broken: Boolean, val ping: Int?) {
        val name: String get() = file.nameWithoutExtension
    }

    private fun loadRows(ctx: Context): List<ProfileRow> {
        val pingOn = VpnPing.enabled(ctx)
        val rows = VpnController.profiles().map { f ->
            val check = WireGuardManager.validate(ctx, f)
            ProfileRow(f, check.amnezia && check.error == null, check.error != null,
                if (pingOn) VpnPing.cached(f) else null)
        }
        return when (Prefs.vpnSortMode) {
            1 -> rows.sortedByDescending { it.file.lastModified() }
            else -> rows.sortedBy { it.name.lowercase() }
        }
    }

    private fun reloadProfiles() {
        val ctx = context ?: return
        io.launch {
            val rows = loadRows(ctx)
            val current = VpnController.currentProfile()?.absolutePath
            val sig = rows.joinToString("|") {
                "${it.name}:${it.broken}:${selected.contains(it.file.absolutePath)}:${serverPlaces[it.name]}:${it.ping}"
            } + "|cur=$current|st=${VpnController.state}:${WireGuardManager.activeProfile}"
            withContext(Dispatchers.Main) {
                if (!isAdded || sig == lastListSig) return@withContext
                lastListSig = sig
                profilesList.removeAllViews()
                if (rows.isEmpty()) {
                    profilesList.addView(PanelUi.emptyView(ctx, R.string.vpn_empty))
                    return@withContext
                }
                rows.forEachIndexed { idx, r ->
                    if (idx > 0) profilesList.addView(SettingsUi.rowDivider(ctx))
                    profilesList.addView(profileRow(ctx, r, r.file.absolutePath == current))
                }
            }
        }
    }

    private fun isRunning(r: ProfileRow) = VpnController.isActive &&
        WireGuardManager.activeProfile.equals(r.name, ignoreCase = true)

    private fun profileRow(ctx: Context, r: ProfileRow, isCurrent: Boolean): View {
        val running = isRunning(r)
        val inSelection = selected.contains(r.file.absolutePath)
        val place = serverPlaces[r.name]
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(4), dp(10))
            background = PanelUi.ripple(ctx)
            isClickable = true
            isLongClickable = true
        }

        // badge: country code when known, else the protocol
        val badgeText = place?.cc?.takeIf { it.isNotBlank() } ?: if (r.amnezia) "AWG" else "WG"
        row.addView(TextView(ctx).apply {
            text = badgeText
            gravity = Gravity.CENTER
            textSize = if (badgeText.length > 2) 10f else 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (r.amnezia) 0xFF6D28D9.toInt() else 0xFF881337.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) }
        })

        row.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(ctx).apply {
                text = r.name
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setTextColor(SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
            })
            addView(TextView(ctx).apply {
                val proto = if (r.amnezia) "AmneziaWG" else "WireGuard"
                val where = place?.let { label(it) } ?: VpnGeo.endpointHost(r.file)
                text = when {
                    r.broken -> getString(R.string.vpn_unparsed)
                    running -> listOfNotNull(getString(R.string.vpn_state_connected), where).joinToString(" · ")
                    else -> listOfNotNull(proto, where).joinToString(" · ")
                }
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (running) GREEN else SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
                setPadding(0, dp(2), 0, 0)
            })
        })

        if (inSelection || selected.isNotEmpty()) {
            row.addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = ColorStateList.valueOf(if (inSelection) GREEN else 0x00000000)
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(12) }
            })
        } else {
            r.ping?.let { ms -> row.addView(pingChip(ctx, ms)) }
            // radio: the profile the big button and the widget connect
            row.addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    val c = if (isCurrent) SettingsUi.accent(ctx)
                            else SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant)
                    setStroke(dp(if (isCurrent) 6 else 2), c)
                }
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(2) }
            })
            row.addView(ImageButton(ctx).apply {
                setImageResource(R.drawable.ic_more_vert)
                background = PanelUi.ripple(ctx)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                imageTintList = ColorStateList.valueOf(SettingsUi.themedColor(ctx, R.attr.colorOnSurfaceVariant))
                contentDescription = r.name
                setOnClickListener { profileMenu(ctx, r) }
            })
        }

        fun toggleSelf() {
            val p = r.file.absolutePath
            if (!selected.remove(p)) selected.add(p)
            refreshSelectionBar()
            reloadProfiles()
        }
        row.setOnLongClickListener { toggleSelf(); true }
        row.setOnClickListener {
            when {
                selected.isNotEmpty() -> toggleSelf()
                // tapping another profile while a tunnel runs switches to it
                VpnController.isActive && !running -> connect(r.file)
                else -> { VpnController.choose(r.file); render(); reloadProfiles() }
            }
        }
        return row
    }

    /** «42 ms» — green / amber / red by distance; «—» when the server did not answer. */
    private fun pingChip(ctx: Context, ms: Int): View {
        val c = when {
            ms == VpnPing.NO_ANSWER -> GREY
            ms <= PING_FAST_MS -> GREEN
            ms <= PING_SLOW_MS -> AMBER
            else -> RED
        }
        return TextView(ctx).apply {
            text = if (ms == VpnPing.NO_ANSWER) "—" else getString(R.string.vpn_ping_ms, ms)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            setTextColor(c)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                setColor((c and 0x00FFFFFF) or 0x26000000)
                cornerRadius = dp(10).toFloat()
            }
            contentDescription = if (ms == VpnPing.NO_ANSWER) getString(R.string.vpn_ping_none) else text
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(10) }
        }
    }

    private fun profileMenu(ctx: Context, r: ProfileRow) {
        val running = isRunning(r)
        val actions = arrayOf(
            getString(if (running) R.string.vpn_disconnect else R.string.vpn_connect),
            getString(R.string.vpn_share),
            getString(R.string.delete))
        ZDialogBuilder(ctx)
            .setTitle(r.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> if (running) VpnController.disconnect() else connect(r.file)
                    1 -> shareConfig(ctx, r.file)
                    2 -> confirmDelete(ctx, listOf(r.file))
                }
            }
            .show()
    }

    private fun refreshSelectionBar() {
        selectionBar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        selectionCount.text = getString(R.string.vpn_selected_fmt, selected.size)
    }

    private fun selectAll() {
        selected.clear()
        VpnController.profiles().forEach { selected.add(it.absolutePath) }
        refreshSelectionBar()
        reloadProfiles()
    }

    private fun exitSelection() {
        selected.clear()
        refreshSelectionBar()
        reloadProfiles()
    }

    private fun confirmDeleteSelected() {
        val ctx = context ?: return
        confirmDelete(ctx, selected.map { File(it) })
    }

    private fun confirmDelete(ctx: Context, files: List<File>) {
        if (files.isEmpty()) return
        val msg = if (files.size == 1) getString(R.string.vpn_delete_confirm)
                  else getString(R.string.vpn_delete_selected_msg, files.size)
        ZDialogBuilder(ctx)
            .setMessage(msg)
            .setPositiveButton(R.string.delete) { _, _ ->
                val running = WireGuardManager.activeProfile
                if (VpnController.isActive && files.any { it.nameWithoutExtension.equals(running, ignoreCase = true) }) {
                    VpnController.disconnect()
                }
                files.forEach { try { it.delete() } catch (_: Exception) {} }
                selected.clear()
                refreshSelectionBar()
                Toast.makeText(ctx, R.string.vpn_deleted, Toast.LENGTH_SHORT).show()
                com.zephyr.browser.widget.VpnWidgetProvider.updateAll(ctx)
                render()
                reloadProfiles()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun shareConfig(ctx: Context, file: File) {
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, null))
        } catch (_: Exception) {}
    }

    private fun pickConf() {
        try {
            confImportLauncher.launch(arrayOf("*/*", "text/plain", "application/octet-stream"))
        } catch (_: Exception) {}
    }

    /** v1.9.23: several files at once (and .zip sets) — one summary at the end. */
    private fun importConf(uris: List<Uri>) {
        val ctx = context ?: return
        io.launch {
            val added = ArrayList<File>()
            var lastNote: String? = null
            var lastError: String? = null
            var failed = 0
            for (uri in uris) {
                val files = try {
                    WireGuardManager.importConfigs(ctx, uri, queryName(ctx, uri))
                } catch (t: Throwable) {
                    failed++; lastError = t.message ?: ""; continue
                }
                for (file in files) {
                    val res = WireGuardManager.validate(ctx, file)
                    if (res.error != null) {
                        file.delete(); failed++; lastError = res.error
                    } else {
                        added.add(file)
                        lastNote = when {
                            res.amnezia -> getString(R.string.vpn_wg_amnezia_note)
                            res.skipped > 0 -> getString(R.string.vpn_wg_skipped_fmt, res.skipped)
                            else -> null
                        }
                    }
                }
            }
            val msg = when {
                added.isEmpty() -> getString(R.string.vpn_wg_invalid, lastError ?: "")
                added.size == 1 && failed == 0 -> listOfNotNull(
                    getString(R.string.vpn_imported, added[0].nameWithoutExtension), lastNote).joinToString(" · ")
                failed == 0 -> getString(R.string.vpn_imported_many, added.size)
                else -> getString(R.string.vpn_imported_partial, added.size, failed)
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                if (!isAdded) return@withContext
                com.zephyr.browser.widget.VpnWidgetProvider.updateAll(ctx)
                render()
                reloadProfiles()
                loadPlaces()
                if (added.isNotEmpty()) pingProfiles(added)
            }
        }
    }

    private fun queryName(ctx: Context, uri: Uri): String = try {
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else uri.lastPathSegment ?: "profile"
        } ?: "profile"
    } catch (_: Exception) { "profile" }

    // =====================================================================
    // Protection card
    // =====================================================================

    private fun fillProtection(ctx: Context) {
        val card = protectionCard
        card.removeAllViews()
        val rows = listOf<View>(
            SettingsUi.switchRow(ctx, R.drawable.ic_shield, getString(R.string.vpn_kill_switch),
                getString(R.string.vpn_kill_switch_sum), uiPrefs.getBoolean("vpn_kill_switch", false)) {
                uiPrefs.edit().putBoolean("vpn_kill_switch", it).apply()
            },
            SettingsUi.clickRowSummary(ctx, R.drawable.ic_widgets, getString(R.string.vpn_split_apps),
                splitAppsSummary()) { showSplitAppsDialog() },
            SettingsUi.switchRow(ctx, R.drawable.ic_location, getString(R.string.vpn_map_toggle),
                getString(R.string.vpn_map_toggle_sum), VpnGeo.mapEnabled(ctx)) {
                uiPrefs.edit().putBoolean("vpn_map", it).apply()
                applyMapVisibility()
                if (it) loadPlaces() else { serverPlaces.clear(); lastListSig = null; reloadProfiles() }
                render()
            },
            SettingsUi.switchRow(ctx, R.drawable.ic_timer, getString(R.string.vpn_ping_toggle),
                getString(R.string.vpn_ping_toggle_sum), VpnPing.enabled(ctx)) {
                uiPrefs.edit().putBoolean("vpn_ping", it).apply()
                pingPill.visibility = if (it) View.VISIBLE else View.GONE
                lastListSig = null
                reloadProfiles()
                if (it) pingProfiles(VpnController.profiles().filter { f -> VpnPing.cached(f) == null })
            },
            SettingsUi.clickRowSummary(ctx, R.drawable.ic_search, getString(R.string.vpn_check_ip),
                getString(R.string.vpn_check_ip_sum)) { openInBrowser(LEAK_TEST_URL) },
            SettingsUi.clickRowSummary(ctx, R.drawable.ic_history, getString(R.string.vpn_log_title),
                getString(R.string.vpn_log_hint)) { showJournal() },
        )
        rows.forEachIndexed { i, v ->
            if (i > 0) card.addView(SettingsUi.rowDivider(ctx))
            card.addView(v)
        }
    }

    private fun excludedApps(): MutableSet<String> =
        uiPrefs.getStringSet("vpn_excluded_apps", emptySet())?.toMutableSet() ?: mutableSetOf()

    private fun splitAppsSummary(): String {
        val n = excludedApps().size
        return if (n == 0) getString(R.string.vpn_split_apps_sum)
        else getString(R.string.vpn_split_count_fmt, n)
    }

    private fun showSplitAppsDialog() {
        val ctx = context ?: return
        io.launch {
            val pm = ctx.packageManager
            val apps = pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .mapNotNull { ri ->
                    val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                    if (pkg == ctx.packageName) return@mapNotNull null   // the browser stays routed
                    pkg to (ri.loadLabel(pm)?.toString() ?: pkg)
                }
                .distinctBy { it.first }
                .sortedBy { it.second.lowercase() }
            withContext(Dispatchers.Main) {
                if (!isAdded) return@withContext
                if (apps.isEmpty()) {
                    Toast.makeText(ctx, R.string.vpn_split_empty, Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                val chosen = excludedApps()
                ZDialogBuilder(ctx)
                    .setTitle(R.string.vpn_split_title)
                    .setMultiChoiceItems(apps.map { it.second }.toTypedArray(),
                        apps.map { chosen.contains(it.first) }.toBooleanArray()) { _, which, checked ->
                        if (checked) chosen.add(apps[which].first) else chosen.remove(apps[which].first)
                    }
                    .setPositiveButton(R.string.ok) { _, _ ->
                        uiPrefs.edit().putStringSet("vpn_excluded_apps", chosen).apply()
                        fillProtection(ctx)
                        restartIfActive()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun openInBrowser(url: String) {
        val ctx = context ?: return
        com.zephyr.browser.PendingOpen.put(url, true)
        val delivered = com.zephyr.browser.PendingOpen.deliver(url, true)
        startActivity(Intent(ctx, com.zephyr.browser.MainActivity::class.java).apply {
            if (!delivered) {
                action = Intent.ACTION_VIEW
                data = Uri.parse(url)
                putExtra("zephyr.newtab", true)
            }
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
    }

    // =====================================================================
    // Browser proxy
    // =====================================================================

    private fun fillProxy(ctx: Context) {
        val box = proxyBox
        box.removeAllViews()
        val type = Prefs.proxyType
        val names = listOf(R.string.proxy_none, R.string.proxy_http, R.string.proxy_orbot, R.string.proxy_i2p)

        val chips = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), 0, dp(12), 0)
        }
        names.forEachIndexed { idx, res ->
            val on = idx == type
            chips.addView(TextView(ctx).apply {
                text = getString(res)
                textSize = 13f
                maxLines = 1
                typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (on) WHITE else SettingsUi.themedColor(ctx, R.attr.colorOnSurface))
                setPadding(dp(14), dp(8), dp(14), dp(8))
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(if (on) SettingsUi.accent(ctx)
                             else SettingsUi.themedColor(ctx, R.attr.colorSurface, 0xFFFFFFFF.toInt()))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                isClickable = true
                setOnClickListener { setProxyType(ctx, idx) }
            })
        }
        box.addView(HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        })

        when (type) {
            1 -> box.addView(httpFields(ctx))
            2 -> box.addView(SettingsUi.gradientCard(ctx, getString(R.string.proxy_orbot),
                getString(R.string.proxy_orbot_note),
                intArrayOf(0xFF4C1D95.toInt(), 0xFF7C3AED.toInt())) {
                if (!ProxyHelper.openOrbot(ctx)) Toast.makeText(ctx, R.string.app_not_found, Toast.LENGTH_SHORT).show()
            })
        }
    }

    private fun setProxyType(ctx: Context, which: Int) {
        if (which == Prefs.proxyType) return
        Prefs.setProxy(which, Prefs.proxyHost, Prefs.proxyPort)
        // HTTP waits for its host/port; every other mode applies at once
        if (which != 1 || Prefs.proxyHost.isNotBlank()) ProxyHelper.applyFromPrefs(ctx)
        if (which == 2) maybeOrbot(ctx)
        fillProxy(ctx)
    }

    private fun httpFields(ctx: Context): View {
        val card = SettingsUi.groupCard(ctx).apply { setPadding(dp(14), dp(10), dp(10), dp(10)) }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun field(hint: Int, value: String, weight: Float, numeric: Boolean) = EditText(ctx).apply {
            this.hint = getString(hint)
            setText(value)
            textSize = 14f
            isSingleLine = true
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER
                        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(SettingsUi.themedColor(ctx, R.attr.colorSurfaceVariant, 0x14000000))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
                marginEnd = dp(8)
            }
        }
        val host = field(R.string.proxy_host, Prefs.proxyHost, 1f, false)
        val port = field(R.string.proxy_port, Prefs.proxyPort.takeIf { it > 0 }?.toString() ?: "", 0.42f, true)
        row.addView(host)
        row.addView(port)
        row.addView(TextView(ctx).apply {
            text = getString(R.string.proxy_apply_short)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(WHITE)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(SettingsUi.accent(ctx))
            }
            isClickable = true
            setOnClickListener {
                val h = host.text.toString().trim()
                if (h.isEmpty()) { host.requestFocus(); return@setOnClickListener }
                Prefs.setProxy(1, h, port.text.toString().trim().toIntOrNull() ?: 8080)
                ProxyHelper.applyFromPrefs(ctx)
                Toast.makeText(ctx, R.string.proxy_applied, Toast.LENGTH_SHORT).show()
            }
        })
        card.addView(row)
        return card
    }

    private fun maybeOrbot(ctx: Context) {
        if (ProxyHelper.orbotInstalled(ctx)) return
        ZDialogBuilder(ctx)
            .setMessage(R.string.proxy_orbot_missing)
            .setPositiveButton(R.string.ok) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${ProxyHelper.ORBOT_PKG}")))
                } catch (_: Exception) {}
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun dp(v: Int): Int = requireContext().dp(v)

    private companion object {
        const val LEAK_TEST_URL = "https://ipleak.net/"
        const val WHITE = 0xFFFFFFFF.toInt()
        const val GREY = 0xFF8A8F98.toInt()
        const val GREEN = 0xFF2BC8A4.toInt()
        const val AMBER = 0xFFFBBF24.toInt()
        const val RED = 0xFFEF4444.toInt()
        const val PING_PARALLEL = 6
        const val PING_FAST_MS = 120
        const val PING_SLOW_MS = 300
    }
}
