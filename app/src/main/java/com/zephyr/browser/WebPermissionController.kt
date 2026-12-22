package com.zephyr.browser

import android.app.Activity
import android.app.Dialog
import android.content.pm.PackageManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import androidx.core.content.ContextCompat
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What sites may use: location, camera, microphone and protected (DRM) media.
 *
 * A site's own answer applies first, then the default for all sites
 * (Settings → Site settings, see [SiteSetting]). When both say «ask», the
 * user is asked: Allow and Block are remembered for the site, «Only this time»
 * is not. Every dialog answers the request it was shown for. When a site is
 * allowed something the app itself lacks (camera, microphone, location),
 * Android's own permission is asked for first.
 */
class WebPermissionController(private val activity: Activity, private val requestCode: Int) {

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Open dialogs, so a request the page withdraws closes its own. */
    private val dialogs = HashMap<Any, Dialog>()

    /** What is waiting for Android's permission dialog: one at a time. */
    private var awaiting: (() -> Unit)? = null
    private var awaitingDenied: (() -> Unit)? = null

    // ---------------- camera, microphone, protected media ----------------

    fun onPermissionRequest(request: PermissionRequest) {
        val kinds = request.resources.mapNotNull { SitePermissionStore.Kind.ofResource(it) }.toSet()
        val origin = originOf(request.origin?.toString())
        if (kinds.isEmpty() || origin.isEmpty()) { request.deny(); return }
        decide(request, origin, kinds,
            grant = { allowed ->
                val resources = allowed.mapNotNull { it.resource }.toTypedArray()
                if (resources.isEmpty()) request.deny() else request.grant(resources)
            },
            deny = { request.deny() })
    }

    fun onPermissionRequestCanceled(request: PermissionRequest?) {
        if (request != null) dialogs.remove(request)?.dismiss()
    }

    // ---------------- location ----------------

    fun onGeolocationPrompt(rawOrigin: String, callback: GeolocationPermissions.Callback) {
        val origin = originOf(rawOrigin)
        if (origin.isEmpty()) { callback.invoke(rawOrigin, false, false); return }
        decide(callback, origin, setOf(SitePermissionStore.Kind.LOCATION),
            grant = { callback.invoke(rawOrigin, true, false) },
            deny = { callback.invoke(rawOrigin, false, false) })
    }

    fun onGeolocationPromptCanceled() {
        dialogs.keys.filterIsInstance<GeolocationPermissions.Callback>().forEach { dialogs.remove(it)?.dismiss() }
    }

    /** Forwarded from Activity.onRequestPermissionsResult for [requestCode]. */
    fun onAppPermissionResult(granted: Boolean) {
        val ok = awaiting
        val no = awaitingDenied
        awaiting = null
        awaitingDenied = null
        if (granted) ok?.invoke() else no?.invoke()
    }

    // ---------------- the decision ----------------

    /**
     * Remembered answers first; anything still open is asked in one dialog.
     * [grant] gets the kinds allowed (all of them, or those the site was not
     * blocked from), [deny] runs when nothing is allowed.
     */
    private fun decide(
        key: Any, origin: String, kinds: Set<SitePermissionStore.Kind>,
        grant: (Set<SitePermissionStore.Kind>) -> Unit, deny: () -> Unit,
    ) {
        io.launch {
            val saved = SitePermissionStore.get(activity, origin)
            withContext(Dispatchers.Main) {
                if (activity.isFinishing) { deny(); return@withContext }
                fun state(k: SitePermissionStore.Kind) =
                    saved.of(k) ?: SiteSetting.entries.first { it.kind == k }.let { SiteDefaults.get(it) }
                val allowed = kinds.filter { state(it) == SiteState.ALLOW }.toSet()
                val open = kinds.filter { state(it) == SiteState.ASK }.toSet()
                if (open.isEmpty()) {
                    finish(allowed, grant, deny)
                    return@withContext
                }
                ask(key, origin, open,
                    answer = { allow, remember ->
                        if (remember) SitePermissionStore.set(activity, origin, open, if (allow) SiteState.ALLOW else SiteState.BLOCK)
                        finish(if (allow) allowed + open else allowed, grant, deny)
                    },
                    dismissed = { finish(allowed, grant, deny) })
            }
        }
    }

    private fun finish(allowed: Set<SitePermissionStore.Kind>, grant: (Set<SitePermissionStore.Kind>) -> Unit, deny: () -> Unit) {
        if (allowed.isEmpty()) { deny(); return }
        val missing = allowed.mapNotNull { it.appPermission }
            .filter { ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) { grant(allowed); return }
        awaitingDenied?.invoke()   // a request still waiting for Android's dialog loses its turn
        awaiting = { grant(allowed) }
        awaitingDenied = deny
        activity.requestPermissions(missing.toTypedArray(), requestCode)
    }

    private fun ask(
        key: Any, origin: String, kinds: Set<SitePermissionStore.Kind>,
        answer: (allow: Boolean, remember: Boolean) -> Unit, dismissed: () -> Unit,
    ) {
        var answered = false
        val what = kinds.sortedBy { it.ordinal }.joinToString(", ") { activity.getString(it.label) }
        var msg = activity.getString(R.string.sp_request_msg, Urls.domainOf(origin), what)
        if (SitePermissionStore.Kind.PROTECTED_MEDIA in kinds) msg += "\n\n" + activity.getString(R.string.sp_protected_note)
        val dialog = ZDialogBuilder(activity)
            .setTitle(R.string.sp_title)
            .setMessage(msg)
            .setPositiveButton(R.string.allow) { _, _ -> answered = true; answer(true, true) }
            .setNeutralButton(R.string.sp_once) { _, _ -> answered = true; answer(true, false) }
            .setNegativeButton(R.string.block) { _, _ -> answered = true; answer(false, true) }
            .setOnDismissListener {
                dialogs.remove(key)
                if (!answered) dismissed()
            }
            .show()
        dialogs[key] = dialog
    }

    private fun originOf(raw: String?): String = Urls.originOf(raw?.removeSuffix("/"))
}
