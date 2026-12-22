package com.zephyr.browser

import android.widget.TextView
import android.widget.Toast
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.launch

/** Installing, updating and calling userscripts. */
internal class UserscriptUi(private val activity: MainActivity) {

    /**
     * The install window for a userscript link: what the script is, where it runs,
     * which hosts it may contact (@connect) and which libraries it loads
     * (@require) — the user decides with that in front of them. A script already
     * installed (same name + namespace) is updated in place, keeping its data.
     */
    fun offerUserscriptInstall(url: String) {
        if (activity.tabs.current?.incognito == true) {
            Toast.makeText(activity, R.string.us_no_private, Toast.LENGTH_SHORT).show(); return
        }
        Toast.makeText(activity, R.string.scr_add_url_loading, Toast.LENGTH_SHORT).show()
        val app = activity.applicationContext
        activity.ioScope.launch {
            val code = com.zephyr.browser.userscripts.ScriptInstaller.fetch(url)
            val meta = code?.let { com.zephyr.browser.userscripts.UserScriptMeta.parse(it) }
            val same = meta?.let { com.zephyr.browser.userscripts.ScriptInstaller.findSame(app, it) }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (activity.isFinishing) return@withContext
                if (code == null || meta == null || !code.contains("==UserScript==")) {
                    Toast.makeText(activity, R.string.scr_add_url_failed, Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                showUserscriptInstall(code, meta, same)
            }
        }
    }

    /** [widened]: an update that asks for more than the installed version (ScriptInstaller.widens). */
    private fun showUserscriptInstall(code: String, meta: com.zephyr.browser.userscripts.UserScriptMeta,
                                      same: com.zephyr.browser.db.ScriptEntity?, widened: Boolean = false) {
        val oldVer = same?.let { com.zephyr.browser.userscripts.UserScriptMeta.parse(it.code).version }
        val sb = StringBuilder()
        if (widened) sb.append(activity.getString(R.string.us_update_wider)).append("\n\n")
        if (meta.version.isNotBlank()) sb.append(activity.getString(R.string.us_version, meta.version))
        if (oldVer != null) sb.append("  ").append(activity.getString(R.string.us_installed, oldVer.ifBlank { "?" }))
        val nl = "\n"
        val item = "\n• "
        if (meta.description.isNotBlank()) sb.append(nl + nl).append(meta.description)
        val where = (meta.matches + meta.includes).ifEmpty { listOf("*") }
        sb.append(nl + nl).append(activity.getString(R.string.us_runs_on)).append(item).append(where.take(8).joinToString(item))
        if (where.size > 8) sb.append(nl + "…")
        if (meta.connects.isNotEmpty()) sb.append(nl + nl).append(activity.getString(R.string.us_connects)).append(item)
            .append(meta.connects.take(8).joinToString(item) { if (it.trim() == "*") activity.getString(R.string.us_any_site) else it })
        if (meta.requires.isNotEmpty()) sb.append(nl + nl).append(activity.getString(R.string.us_requires)).append(item)
            .append(meta.requires.joinToString(item) { it.substringAfter("://").substringBefore('?') })
        sb.append(nl + nl).append(activity.getString(R.string.us_trust))
        ZDialogBuilder(activity)
            .setTitle(meta.name.ifBlank { activity.getString(R.string.panel_scripts) })
            .setMessage(sb.toString())
            .setPositiveButton(if (same != null) R.string.us_update else R.string.us_install) { _, _ ->
                val app = activity.applicationContext
                activity.ioScope.launch {
                    val failed = com.zephyr.browser.userscripts.ScriptInstaller.prepareRequires(app, meta)
                    val ok = failed.isEmpty()
                    if (ok) com.zephyr.browser.userscripts.ScriptInstaller.install(app, code, same)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        Toast.makeText(activity,
                            if (ok) activity.getString(R.string.us_done, meta.name) else activity.getString(R.string.us_require_failed),
                            Toast.LENGTH_LONG).show()
                        // the open page gets the script on its next load
                    }
                }
            }
            .setNeutralButton(R.string.us_code) { _, _ ->
                ZDialogBuilder(activity)
                    .setTitle(meta.name)
                    .setView(android.widget.ScrollView(activity).apply {
                        addView(TextView(activity).apply {
                            text = code.take(200_000)
                            textSize = 11f
                            typeface = android.graphics.Typeface.MONOSPACE
                            setTextIsSelectable(true)
                            setPadding(activity.dp(18), activity.dp(8), activity.dp(18), activity.dp(8))
                        })
                    })
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Once a day, userscripts with an update source get their newer version. */
    fun maybeUpdateUserscripts() {
        if (!Prefs.scriptAutoUpdate) return
        val now = System.currentTimeMillis()
        if (now - Prefs.scriptUpdateAt < 24 * 3600_000L) return
        Prefs.setScriptUpdateAt(now)
        val app = activity.applicationContext
        activity.ioScope.launch {
            val r = try { com.zephyr.browser.userscripts.ScriptInstaller.checkUpdates(app) } catch (_: Throwable) { null }
                ?: return@launch
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (r.updated > 0) Toast.makeText(app, activity.getString(R.string.us_updated_n, r.updated), Toast.LENGTH_SHORT).show()
                if (!activity.isFinishing) r.needReview.forEach { showUserscriptInstall(it.code, it.meta, it.installed, widened = true) }
            }
        }
    }

    /** GM_openInTab — a script opens a page in a new tab. */
    fun openTabFromScript(url: String, background: Boolean) {
        val inc = activity.tabs.current?.incognito == true
        if (background) {
            activity.tabs.newTab(url, inc, select = false).needsInitialLoad = true
        } else {
            activity.tabs.newTab(url, inc)
            activity.navigate(url)
        }
    }

    /** A userscript's menu command tapped in the browser menu. */
    fun runScriptCommand(c: com.zephyr.browser.userscripts.GmBridge.Command) {
        activity.tabs.current?.gmBridge?.fire(c)
    }
}
