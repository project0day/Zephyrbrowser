package com.zephyr.browser.userscripts

import android.content.Context
import com.zephyr.browser.db.AppDb
import com.zephyr.browser.db.ScriptEntity
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Getting userscripts in and keeping them current, as Tampermonkey does.
 *
 *  - [fetch]: the script text from its URL (a `.user.js` link, an update URL).
 *  - `@require` libraries are downloaded when the script is installed or
 *    updated and kept as files ([REQ_DIR]); the injector puts them in front of
 *    the script ([requiresText]). Only https: a library is code that runs on
 *    every matching page, and a plain-http one could be swapped on the way.
 *  - [findSame]: the installed copy of the same script (name + namespace), so an
 *    install of a newer version updates it in place — same id, so its GM storage
 *    is kept.
 *  - [checkUpdates]: for every script with an @updateURL / @downloadURL, the
 *    newer @version replaces the old (Prefs.scriptAutoUpdate, once a day).
 *
 * Everything here does network or disk work: call it off the main thread.
 */
object ScriptInstaller {

    private const val REQ_DIR = "us_require"
    private const val MAX_SCRIPT = 2 * 1024 * 1024
    private const val UA = "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36"

    /** Is this a link to a userscript (what Greasy Fork's «Install» opens)? */
    fun isUserScriptUrl(url: String): Boolean {
        val path = try { URL(url).path } catch (_: Exception) { return false }
        // https only: over plain http anyone on the way could swap the code
        return url.startsWith("https://") && path.endsWith(".user.js", ignoreCase = true)
    }

    /** The text at [url], or null. */
    fun fetch(url: String): String? = try {
        val c = com.zephyr.browser.Net.open(url)
        try {
            c.connectTimeout = 15000
            c.readTimeout = 25000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", UA)
            if (c.responseCode !in 200..299) null
            else c.inputStream.use { input ->
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                while (buf.size() < MAX_SCRIPT) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    buf.write(chunk, 0, n)
                }
                buf.toString("UTF-8").takeIf { it.isNotBlank() }
            }
        } finally { c.disconnect() }
    } catch (_: Exception) { null }

    /** Downloads the script's @require libraries that are not on disk yet.
     *  @return the URLs that could not be loaded (the script would break without them). */
    fun prepareRequires(ctx: Context, meta: UserScriptMeta): List<String> {
        val failed = ArrayList<String>()
        for (u in meta.requires) {
            if (!u.startsWith("https://")) { failed += u; continue }
            val f = requireFile(ctx, u)
            if (f.exists() && f.length() > 0) continue
            val text = fetch(u)
            if (text == null) failed += u else try { f.writeText(text) } catch (_: Exception) { failed += u }
        }
        return failed
    }

    /** The @require libraries of [meta], in order, as one block of code ("" when none). */
    fun requiresText(ctx: Context, meta: UserScriptMeta): String {
        if (meta.requires.isEmpty()) return ""
        val sb = StringBuilder()
        for (u in meta.requires) {
            val f = requireFile(ctx, u)
            if (f.exists()) try { sb.append(f.readText()).append("\n;\n") } catch (_: Exception) {}
        }
        return sb.toString()
    }

    private fun requireFile(ctx: Context, url: String): File {
        val dir = File(ctx.filesDir, REQ_DIR).apply { mkdirs() }
        val h = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)
        return File(dir, "$h.js")
    }

    /** The installed copy of the script [meta] describes (same name and namespace). */
    suspend fun findSame(ctx: Context, meta: UserScriptMeta): ScriptEntity? {
        if (meta.name.isBlank()) return null
        return AppDb.get(ctx).scriptDao().allOnce().firstOrNull {
            val m = UserScriptMeta.parse(it.code)
            m.name == meta.name && m.namespace == meta.namespace
        }
    }

    /** Installs [code], or updates [existing] in place (same id: its storage stays). */
    suspend fun install(ctx: Context, code: String, existing: ScriptEntity?): ScriptEntity {
        val meta = UserScriptMeta.parse(code)
        val dao = AppDb.get(ctx).scriptDao()
        val position = existing?.position ?: ((dao.allOnce().maxOfOrNull { it.position } ?: -1) + 1)
        val e = ScriptEntity(
            id = existing?.id ?: 0L,
            name = meta.name.ifBlank { existing?.name ?: "script" },
            code = code,
            enabled = existing?.enabled ?: true,
            domains = existing?.domains ?: "*",
            position = position,
        )
        val id = dao.insert(e)
        ScriptInjector.refresh()
        return e.copy(id = if (existing != null) existing.id else id)
    }

    /** Is [a] a newer version than [b]? ("1.10" > "1.9"; parts compared as numbers). */
    fun newer(a: String, b: String): Boolean {
        val pa = a.split('.', '-', '_').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.', '-', '_').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** A newer version that reaches further than the installed one: the user decides. */
    class Review(val code: String, val meta: UserScriptMeta, val installed: ScriptEntity)

    class UpdateResult(val updated: Int, val needReview: List<Review>)

    /**
     * Whether [new] may do more than [old]: run on more sites, reach more hosts
     * with GM_xmlhttpRequest, or load more libraries. Such an update is not
     * installed silently; the author may have changed, or the account been taken over.
     */
    fun widens(old: UserScriptMeta, new: UserScriptMeta): Boolean {
        val oldWhere = old.matches + old.includes
        val newWhere = new.matches + new.includes
        return (oldWhere.isNotEmpty() && newWhere.isEmpty()) ||
            !oldWhere.containsAll(newWhere) ||
            !new.excludes.containsAll(old.excludes) ||
            !old.connects.containsAll(new.connects) ||
            !old.requires.containsAll(new.requires)
    }

    /**
     * Updates every script whose source offers a newer @version. An update that
     * [widens] the script's reach is returned for review instead of installed.
     */
    suspend fun checkUpdates(ctx: Context): UpdateResult {
        var updated = 0
        val review = ArrayList<Review>()
        for (s in AppDb.get(ctx).scriptDao().allOnce()) {
            val meta = UserScriptMeta.parse(s.code)
            val source = meta.updateUrl.ifBlank { meta.downloadUrl }
            if (!source.startsWith("https://") || meta.version.isBlank()) continue
            // the .meta.js update URL carries only the header — enough to compare
            val head = fetch(source) ?: continue
            val remote = UserScriptMeta.parse(head)
            if (remote.name != meta.name || !newer(remote.version, meta.version)) continue
            // Greasy Fork's @updateURL is the .meta.js (the header only); the code is at @downloadURL
            val full = if (!source.endsWith(".meta.js", ignoreCase = true)) head
                else fetch(meta.downloadUrl.takeIf { it.startsWith("https://") } ?: continue) ?: continue
            val fullMeta = UserScriptMeta.parse(full)
            if (fullMeta.name != meta.name || !newer(fullMeta.version, meta.version)) continue
            if (widens(meta, fullMeta)) { review.add(Review(full, fullMeta, s)); continue }
            if (prepareRequires(ctx, fullMeta).isNotEmpty()) continue   // keep the working version
            install(ctx, full, s)
            updated++
        }
        return UpdateResult(updated, review)
    }
}
