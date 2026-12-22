package com.zephyr.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.zephyr.browser.ui.ZDialogBuilder
import com.zephyr.browser.db.BookmarkEntity
import com.zephyr.browser.ui.HomePageView
import com.zephyr.browser.ui.MenuSheets
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.json.JSONTokener

/** What the menu does with the open page: share, picture, PDF, source, shortcut, offline copy, lists. */
internal class PageTools(private val activity: MainActivity) {

    fun shareCurrent() {
        val url = activity.tabs.current?.pageUrlSnapshot ?: return
        shareLink(url, activity.tabs.current?.title ?: url)
    }

    // New actions: screenshot / PDF / page source ----------------

    /**
     * Capture the VISIBLE page as a PNG, save it into the system
     * Pictures/Zephyr collection (MediaStore on API 29+, legacy path below) and
     * offer a share sheet right away.
     */
    fun captureScreenshot() {
        val wv = activity.tabs.current?.webView
        if (wv == null || activity.tabs.current?.isHome == true) {
            Toast.makeText(activity, R.string.shot_need_page, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val bmp = android.graphics.Bitmap.createBitmap(wv.width, wv.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            wv.draw(canvas)
            val name = "zephyr_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            activity.ioScope.launch {
                val uri = try { saveScreenshot(bmp, name) } catch (_: Exception) { null }
                activity.main.post {
                    if (uri == null) {
                        Toast.makeText(activity, R.string.shot_failed, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(activity, R.string.shot_saved, Toast.LENGTH_SHORT).show()
                        try {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "image/png"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            activity.startActivity(Intent.createChooser(share, activity.getString(R.string.menu_screenshot)))
                        } catch (_: Exception) {}
                    }
                }
            }
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.shot_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveScreenshot(bmp: android.graphics.Bitmap, name: String): Uri? {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= 29) put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Zephyr")
        }
        val resolver = activity.contentResolver
        val collection =
            if (Build.VERSION.SDK_INT >= 29) android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = resolver.insert(collection, values) ?: return null
        resolver.openOutputStream(uri)?.use { out -> bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 95, out) }
        return uri
    }

    /** Save the current page as PDF through the system print pipeline. */
    fun saveAsPdf() {
        val wv = activity.tabs.current?.webView
        if (wv == null || activity.tabs.current?.isHome == true) {
            Toast.makeText(activity, R.string.shot_need_page, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val pm = activity.getSystemService(Context.PRINT_SERVICE) as android.print.PrintManager
            val jobName = (activity.tabs.current?.title?.ifEmpty { Urls.domainOf(wv.url ?: "") }.takeIf { !it.isNullOrEmpty() } ?: "page")
            pm.print(jobName, wv.createPrintDocumentAdapter(jobName), android.print.PrintAttributes.Builder().build())
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.pdf_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** Page-source viewer — the old "print" menu action was a dead empty lambda. */
    fun showPageSource() {
        val wv = activity.tabs.current?.webView
        if (wv == null || activity.tabs.current?.isHome == true) {
            Toast.makeText(activity, R.string.shot_need_page, Toast.LENGTH_SHORT).show()
            return
        }
        wv.evaluateJavascript("(function(){try{return document.documentElement.outerHTML;}catch(e){return '';}})();") { html ->
            val src = html?.removePrefix("\"")?.removeSuffix("\"")
                ?.replace("\\u003C", "<")?.replace("\\u003E", ">")?.replace("\\\"", "\"")
                ?.replace("\\n", "\n")?.replace("\\t", "\t")?.replace("\\\\", "\\") ?: ""
            if (src.isEmpty()) {
                Toast.makeText(activity, R.string.shot_need_page, Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            val tv = TextView(activity).apply {
                typeface = android.graphics.Typeface.MONOSPACE
                textSize = 11f
                setTextColor(activity.chrome.resolveThemeColor(R.attr.colorOnSurface))
                setPadding(activity.dp(16), activity.dp(12), activity.dp(16), activity.dp(12))
                text = src.take(400_000)
                setTextIsSelectable(true)
            }
            ZDialogBuilder(activity)
                .setTitle(R.string.page_source)
                .setView(android.widget.ScrollView(activity).apply { addView(tv) })
                .setPositiveButton(R.string.copy) { _, _ ->
                    try {
                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("html", src))
                        Toast.makeText(activity, R.string.copied, Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) {}
                }
                .setNegativeButton(R.string.close, null)
                .show()
        }
    }

    /** Menu: copy current page URL to clipboard (1.2.1 parity). */
    fun copyCurrentLink() {
        val url = activity.tabs.current?.pageUrlSnapshot ?: return
        try {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("url", url))
            Toast.makeText(activity, R.string.copied, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {}
    }

    /** Menu: open current page in an external browser / default handler (1.2.1 parity). */
    fun openInExternalBrowser() {
        val url = activity.tabs.current?.pageUrlSnapshot ?: return
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.app_not_found, Toast.LENGTH_SHORT).show()
        }
    }

    /** Menu: pin a launcher shortcut to the current page (Android 8+, 1.2.1 parity). */
    fun addToHomeScreen() {
        val tab = activity.tabs.current ?: return
        val url = tab.pageUrlSnapshot
        if (url.isEmpty() || tab.isHome) {
            Toast.makeText(activity, R.string.add_home_need_page, Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT < 26) {
            Toast.makeText(activity, R.string.add_home_not_supported, Toast.LENGTH_SHORT).show()
            return
        }
        val sm = try {
            activity.getSystemService(android.content.pm.ShortcutManager::class.java)
        } catch (_: Exception) { null }
        if (sm == null || !sm.isRequestPinShortcutSupported) {
            Toast.makeText(activity, R.string.add_home_not_supported, Toast.LENGTH_SHORT).show()
            return
        }

        val title = tab.title.ifEmpty { url }
        // . Quite right: a row of shortcuts that all wear the browser's own
        // mark is a row you cannot read. The site's icon is fetched first —
        // off the main thread, because it may need the network — and only then
        // is the pin requested.
        activity.ioScope.launch {
            val site = try { siteIconFor(url, title) } catch (_: Throwable) { null }
            val icon = try { shortcutIcon(site) } catch (_: Throwable) { null }
            activity.main.post {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        setPackage(activity.packageName)
                    }
                    val info = android.content.pm.ShortcutInfo.Builder(activity, "page_" + url.hashCode())
                        .setShortLabel(title.take(20))
                        .setLongLabel(title)
                        .setIcon(
                            icon ?: android.graphics.drawable.Icon
                                .createWithResource(activity, R.mipmap.ic_launcher)
                        )
                        .setIntent(intent)
                        .build()
                    sm.requestPinShortcut(info, null)
                } catch (_: Exception) {
                    Toast.makeText(activity, R.string.add_home_not_supported, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * The site's own icon, or the coloured letter avatar that stands in for it.
     *
     * Never null in practice: [FaviconLoader.load] falls back to the letter
     * avatar, which is still far more recognisable on a home screen than the
     * browser's mark repeated five times.
     */
    private fun siteIconFor(url: String, title: String): android.graphics.Bitmap? {
        // a sharper icon than the cache holds is worth one request — but only
        // when the user has left that switch on (see Settings → Privacy)
        if (Prefs.faviconNetwork && FaviconLoader.cached(url) == null) {
            try { FaviconLoader.fetchNetwork(url)?.let { FaviconLoader.store(url, it) } }
            catch (_: Throwable) {}
        }
        return try { FaviconLoader.load(activity, url, title) } catch (_: Throwable) { null }
    }

    /**
     * Dress a favicon as a launcher icon.
     *
     * A favicon is 32–64px of artwork meant to sit next to text, and a launcher
     * will happily scale it to 192 and show the blur. So it is drawn at a little
     * over half size on a light plate, which is what a launcher expects an
     * adaptive icon to look like: content in the middle, margin for the mask to
     * crop. Without the plate, every launcher shape would clip a square favicon
     * at its corners.
     */
    private fun shortcutIcon(site: android.graphics.Bitmap?): android.graphics.drawable.Icon? {
        if (site == null) return null
        val size = 192
        val out = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        // 56% leaves the 18/108 margin an adaptive icon reserves on each side,
        // so no launcher mask can bite into the artwork
        val inner = (size * 0.56f).toInt()
        val off = (size - inner) / 2
        canvas.drawBitmap(
            site,
            android.graphics.Rect(0, 0, site.width, site.height),
            android.graphics.Rect(off, off, off + inner, off + inner),
            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        )
        return if (Build.VERSION.SDK_INT >= 26) {
            android.graphics.drawable.Icon.createWithAdaptiveBitmap(out)
        } else {
            android.graphics.drawable.Icon.createWithBitmap(out)
        }
    }

    fun shareLink(url: String, title: String) {
        try {
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
                putExtra(Intent.EXTRA_TITLE, title)
            }
            activity.startActivity(Intent.createChooser(i, activity.getString(R.string.share_via)))
        } catch (_: Exception) {}
    }

    /** Shares the raw crash-report text (Files launch probe dialog). */
    fun shareCrashText(text: String) {
        try {
            activity.startActivity(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_SUBJECT, "Zephyr 1.7.17 crash report")
                putExtra(android.content.Intent.EXTRA_TEXT, text.take(60_000))
            })
        } catch (_: Exception) {}
    }

    fun openReader() {
        val tab = activity.tabs.current ?: return
        val wv = tab.webView ?: return
        wv.evaluateJavascript(Scripts.READER_EXTRACT) { json ->
            try {
                val v = JSONTokener(json).nextValue()
                if (v is JSONObject && v.optInt("len", 0) > 350) {
                    MenuSheets.showReader(activity, v)
                } else {
                    Toast.makeText(activity, R.string.reader_unavailable, Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                Toast.makeText(activity, R.string.reader_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Reader library ----------------

    /** Saves the
     *  EXTRACTED article (not an .mht) into reader_articles — the Library panel
     *  re-renders it in the premium reader typography, fully offline. */
    fun saveReaderArticle(json: JSONObject) {
        val tab = activity.tabs.current ?: return
        val title = json.optString("title", "").ifEmpty { tab.title }
        val byline = json.optString("byline", "")
        val site = json.optString("siteName", "")
        val html = json.optString("html", "")
        val url = tab.pageUrlSnapshot
        if (html.isEmpty()) {
            Toast.makeText(activity, R.string.reader_lib_fail, Toast.LENGTH_SHORT).show()
            return
        }
        activity.ioScope.launch {
            try {
                val dupe = if (url.isNotEmpty()) activity.db.readerArticleDao().byUrl(url) else null
                activity.db.readerArticleDao().insert(com.zephyr.browser.db.ReaderArticleEntity(
                    title = title, byline = byline, site = site, url = url, html = html))
                activity.main.post {
                    Toast.makeText(activity, if (dupe != null) R.string.reader_lib_updated
                    else R.string.reader_lib_saved, Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                activity.main.post { Toast.makeText(activity, R.string.reader_lib_fail, Toast.LENGTH_SHORT).show() }
            }
        }
    }

    fun addBookmark() {
        val tab = activity.tabs.current ?: return
        val url = tab.pageUrlSnapshot
        if (url == Urls.DEFAULT_HOME) return
        val title = tab.title.ifEmpty { Urls.domainOf(url) }
        activity.ioScope.launch {
            val exists = try { activity.db.bookmarkDao().byUrl(url) } catch (_: Exception) { null }
            if (exists != null) {
                activity.main.post { Toast.makeText(activity, R.string.bm_exists, Toast.LENGTH_SHORT).show() }
                return@launch
            }
            // The broken "save to private" checkbox is REMOVED — the private
            // bookmark group never worked and is gone from the panel as well.
            activity.main.post {
                ZDialogBuilder(activity)
                    .setTitle(R.string.add_bookmark)
                    .setMessage(url)
                    .setPositiveButton(R.string.save) { _, _ ->
                        activity.ioScope.launch {
                            try {
                                activity.db.bookmarkDao().insert(
                                    BookmarkEntity(title = title, url = url, incognito = false)
                                )
                            } catch (_: Exception) {}
                            activity.main.post { Toast.makeText(activity, R.string.bm_saved, Toast.LENGTH_SHORT).show() }
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    // Site-menu action that pins the current page as a quick-access tile on the home
    // screen (quick_sites table, rendered by HomePageView). Mirrors addBookmark():
    // duplicate check on IO, name/url dialog on main, insert on IO.
    fun addToQuickAccess() {
        val tab = activity.tabs.current ?: return
        val url = tab.pageUrlSnapshot
        if (url == Urls.DEFAULT_HOME) {
            Toast.makeText(activity, R.string.quick_need_site, Toast.LENGTH_SHORT).show()
            return
        }
        val title = tab.title.ifEmpty { Urls.domainOf(url) }
        activity.ioScope.launch {
            val exists = try { activity.db.quickSiteDao().byUrl(url) } catch (_: Exception) { null }
            if (exists != null) {
                activity.main.post { Toast.makeText(activity, R.string.quick_exists, Toast.LENGTH_SHORT).show() }
                return@launch
            }
            activity.main.post {
                // Same two-field dialog style as HomePageView's add/edit quick dialogs.
                val name = android.widget.EditText(activity).apply {
                    hint = activity.getString(R.string.home_add_title); setText(title)
                }
                val urlInput = android.widget.EditText(activity).apply {
                    hint = activity.getString(R.string.home_add_url); setText(url)
                }
                val box = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(activity.dp(8), activity.dp(4), activity.dp(8), activity.dp(4))
                    addView(name)
                    addView(urlInput)
                }
                ZDialogBuilder(activity)
                    .setTitle(R.string.quick_dialog_title)
                    .setView(box)
                    .setPositiveButton(R.string.save) { _, _ ->
                        val t = name.text.toString().trim()
                        val u = urlInput.text.toString().trim()
                        if (t.isNotEmpty() && u.isNotEmpty()) {
                            activity.ioScope.launch {
                                try {
                                    activity.db.quickSiteDao().insert(
                                        com.zephyr.browser.db.QuickSiteEntity(
                                            title = t,
                                            url = if (u.startsWith("http")) u else "https://$u"
                                        )
                                    )
                                } catch (_: Exception) {}
                                activity.main.post { Toast.makeText(activity, R.string.quick_added, Toast.LENGTH_SHORT).show() }
                            }
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    // Offline pages + selection translation ----------------

    /**  snapshots the CURRENT page as a WebView web-archive (.mht) into the private
     *  offline dir and journals it — the Offline panel lists and re-opens them
     *  (file access is granted only for this exact dir, see navigate()). */
    fun saveOffline() {
        val tab = activity.tabs.current ?: return
        val wv = tab.webView
        if (wv == null || tab.isHome) {
            Toast.makeText(activity, R.string.offline_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val url = tab.pageUrlSnapshot
        val title = tab.title.ifEmpty { url }
        val dir = File(activity.filesDir, "offline").apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val file = File(dir, "page_$stamp.mht")
        try {
            wv.saveWebArchive(file.absolutePath, false) { savedPath ->
                val ok = savedPath != null && File(savedPath).length() > 0
                if (ok) {
                    activity.ioScope.launch {
                        try {
                            activity.db.offlinePageDao().insert(com.zephyr.browser.db.OfflinePageEntity(
                                title = title, url = url, path = file.absolutePath))
                        } catch (_: Exception) {}
                    }
                    Toast.makeText(activity, R.string.offline_saved, Toast.LENGTH_SHORT).show()
                } else {
                    file.delete()
                    Toast.makeText(activity, R.string.offline_failed, Toast.LENGTH_SHORT).show()
                }
            }
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.offline_failed, Toast.LENGTH_SHORT).show()
        }
    }
}
