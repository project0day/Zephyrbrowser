package com.zephyr.browser

import android.content.Context
import java.io.File

/**
 * Which URLs may be opened, depending on where they came from.
 *
 * Only what the user types in the address bar may be anything at all. A URL
 * from another app, a link's fallback, a QR code or a script is a web page
 * or nothing: a `javascript:` URL loaded into a tab runs inside whatever
 * site that tab shows.
 */
object UrlPolicy {

    fun isWeb(url: String?): Boolean {
        val s = url?.trim() ?: return false
        return s.startsWith("http://", true) || s.startsWith("https://", true)
    }

    /** [url] when it is a web page, else null. */
    fun webOrNull(url: String?): String? = url?.trim()?.takeIf { isWeb(it) }

    /** A URL from one of the browser's own screens: a web page or a local file. */
    fun internalOrNull(url: String?): String? {
        val s = url?.trim() ?: return null
        return s.takeIf { isWeb(it) || it.startsWith("file://", true) }
    }

    /**
     * Free text that is meant to be searched or opened (QR codes, shared text):
     * a web address opens, anything else is searched for.
     */
    fun openOrSearch(text: String, search: (String) -> String): String {
        val url = Urls.normalize(text, search)
        return if (isWeb(url)) url else search(text.trim())
    }

    /** The folders whose files a tab may open with file access. */
    private fun fileRoots(ctx: Context): List<File> = listOf(
        File(ctx.filesDir, "offline"),
        File(com.zephyr.browser.ai.AiWorkspace.root(), "Apps"),
    )

    /** Whether a tab loading [url] gets file access: only for a file inside [fileRoots]. */
    fun fileAccessAllowed(ctx: Context, url: String): Boolean {
        if (!url.startsWith("file://", true)) return false
        val path = try { android.net.Uri.parse(url).path } catch (_: Exception) { null } ?: return false
        return isInside(ctx, File(path))
    }

    /** Whether [file] (after resolving `..` and links) lies inside one of [fileRoots]. */
    fun isInside(ctx: Context, file: File): Boolean {
        val target = try { file.canonicalPath } catch (_: Exception) { return false }
        return fileRoots(ctx).any { root ->
            val base = try { root.canonicalPath } catch (_: Exception) { return@any false }
            target.startsWith(base + File.separator)
        }
    }
}
