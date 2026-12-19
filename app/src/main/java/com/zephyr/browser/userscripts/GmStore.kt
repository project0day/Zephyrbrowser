package com.zephyr.browser.userscripts

import android.content.Context

/**
 * v1.9.27: GM_getValue / GM_setValue storage of a userscript, kept by the
 * browser (one private preferences file per script, keyed by its database id).
 *
 * It used to live in the PAGE's localStorage: the site could read and wipe it,
 * and a script saw different values on every site. Here a value is the script's
 * own, on every site, and only a call carrying the script's token reaches it
 * (see GmBridge). Values are stored as the JSON text the script gave.
 */
object GmStore {

    private fun prefs(ctx: Context, scriptId: Long) =
        ctx.getSharedPreferences("gm_store_$scriptId", Context.MODE_PRIVATE)

    fun get(ctx: Context, scriptId: Long, key: String): String? = prefs(ctx, scriptId).getString(key, null)

    fun set(ctx: Context, scriptId: Long, key: String, json: String) {
        // a script must not be able to fill the device: one value ≤ 1 MB
        if (json.length > 1_000_000) return
        prefs(ctx, scriptId).edit().putString(key, json).apply()
    }

    fun delete(ctx: Context, scriptId: Long, key: String) { prefs(ctx, scriptId).edit().remove(key).apply() }

    fun keys(ctx: Context, scriptId: Long): List<String> = prefs(ctx, scriptId).all.keys.toList()

    /** The script was deleted: its data goes with it. */
    fun clear(ctx: Context, scriptId: Long) {
        try {
            prefs(ctx, scriptId).edit().clear().commit()
            if (android.os.Build.VERSION.SDK_INT >= 24) ctx.deleteSharedPreferences("gm_store_$scriptId")
        } catch (_: Exception) {}
    }
}
