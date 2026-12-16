package com.zephyr.browser.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.zephyr.browser.R
import com.zephyr.browser.proxy.VpnController
import com.zephyr.browser.proxy.VpnGeo
import com.zephyr.browser.proxy.WireGuardManager

/**
 * v1.9.22: the VPN widget. A tap opens [VpnToggleActivity] — an activity,
 * because the first connection needs Android's "allow VPN" dialog, which only an
 * activity may show. The widget is repainted by VpnController on every state
 * change, so it never polls.
 */
class VpnWidgetProvider : AppWidgetProvider() {

    companion object {
        fun updateAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context) ?: return
            val ids = try {
                mgr.getAppWidgetIds(ComponentName(context, VpnWidgetProvider::class.java))
            } catch (_: Exception) { return }
            if (ids.isEmpty()) return
            val views = build(context)
            for (id in ids) try { mgr.updateAppWidget(id, views) } catch (_: Exception) {}
        }

        private fun build(ctx: Context): RemoteViews {
            val st = VpnController.state
            val profile = VpnController.currentProfile()
            val name = WireGuardManager.activeProfile ?: profile?.nameWithoutExtension
            // the city where sites see you (exit), else the server's, else the profile name
            val city = name?.let { n ->
                VpnGeo.cachedExit(ctx, n)?.city?.takeIf { it.isNotEmpty() }
                    ?: profile?.let { VpnGeo.cachedServer(ctx, it)?.city }?.takeIf { it.isNotEmpty() }
            }
            val (disc, title, sub) = when (st) {
                WireGuardManager.STATE_CONNECTED -> Triple(R.drawable.widget_vpn_dot_on,
                    ctx.getString(R.string.vw_title_on), city ?: name ?: "")
                WireGuardManager.STATE_CONNECTING -> Triple(R.drawable.widget_vpn_dot_busy,
                    ctx.getString(R.string.vpn_state_connecting), name ?: "")
                WireGuardManager.STATE_FAILED -> Triple(R.drawable.widget_vpn_dot_fail,
                    ctx.getString(R.string.vpn_state_failed), ctx.getString(R.string.vw_tap_to_retry))
                else -> Triple(R.drawable.widget_vpn_dot_off,
                    ctx.getString(R.string.vw_title_off),
                    if (profile == null) ctx.getString(R.string.vw_no_profile)
                    else city ?: profile.nameWithoutExtension)
            }
            val tap = PendingIntent.getActivity(ctx, 0,
                Intent(ctx, VpnToggleActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return RemoteViews(ctx.packageName, R.layout.widget_vpn).apply {
                setInt(R.id.vwDisc, "setBackgroundResource", disc)
                setTextViewText(R.id.vwTitle, title)
                setTextViewText(R.id.vwSub, sub)
                setOnClickPendingIntent(R.id.vwRoot, tap)
            }
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        updateAll(context)
    }
}
