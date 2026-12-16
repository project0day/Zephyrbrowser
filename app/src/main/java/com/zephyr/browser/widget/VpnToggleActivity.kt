package com.zephyr.browser.widget

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.zephyr.browser.R
import com.zephyr.browser.proxy.VpnController
import com.zephyr.browser.settings.SettingsActivity

/**
 * v1.9.22: what a tap on the VPN widget does — no screen of its own.
 *
 *  - VPN up or connecting → disconnect;
 *  - no profile yet → the VPN screen, to import one;
 *  - Android's VPN permission not given yet → its dialog, then connect;
 *  - else → connect the current profile.
 *
 * It is an activity (translucent, out of Recents) because only an activity may
 * show the permission dialog; it finishes as soon as the decision is made.
 */
class VpnToggleActivity : Activity() {

    private companion object { const val REQ_CONSENT = 41 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return   // recreated while the dialog is up
        if (VpnController.isActive) {
            VpnController.disconnect()
            finish(); return
        }
        if (VpnController.currentProfile() == null) {
            startActivity(Intent(this, SettingsActivity::class.java)
                .putExtra(SettingsActivity.EXTRA_SCREEN, "proxy")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish(); return
        }
        val consent = try { android.net.VpnService.prepare(this) } catch (_: Exception) { null }
        if (consent != null) {
            try { startActivityForResult(consent, REQ_CONSENT) }
            catch (_: Exception) {
                Toast.makeText(this, R.string.vpn_no_vpn_support, Toast.LENGTH_LONG).show(); finish()
            }
            return
        }
        connect()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CONSENT) return
        if (resultCode == RESULT_OK) connect()
        else { Toast.makeText(this, R.string.vpn_consent_denied, Toast.LENGTH_SHORT).show(); finish() }
    }

    private fun connect() {
        VpnController.currentProfile()?.let { VpnController.connect(it) }
        finish()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
