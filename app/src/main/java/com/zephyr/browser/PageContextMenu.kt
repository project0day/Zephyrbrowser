package com.zephyr.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.WebView
import android.widget.Toast
import com.zephyr.browser.ui.MenuSheets
import java.io.File

/** The sheet of a long press on a link or a picture. */
internal class PageContextMenu(private val activity: MainActivity) {

    fun showContextMenu(webView: WebView, hit: android.webkit.WebView.HitTestResult) {
        val url = hit.extra ?: return
        val isImage = hit.type == android.webkit.WebView.HitTestResult.IMAGE_TYPE ||
            hit.type == android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        val isLink = hit.type == android.webkit.WebView.HitTestResult.SRC_ANCHOR_TYPE ||
            hit.type == android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        if (!isImage && !isLink) return
        // A link's own address (for an image-link) and its text come from
        // requestFocusNodeHref, asynchronously — the sheet opens once they are in,
        // or after a short wait without them.
        if (isLink) {
            var opened = false
            val open: (String?, String?) -> Unit = { href, text ->
                if (!opened) {
                    opened = true
                    pendingHref = null
                    presentContextMenu(webView, url, isImage, href?.takeIf { it.startsWith("http") }, text)
                }
            }
            pendingHref = open
            webView.requestFocusNodeHref(hrefHandler.obtainMessage(MainActivity.MSG_FOCUS_HREF))
            activity.main.postDelayed({ open(null, null) }, 300)
        } else presentContextMenu(webView, url, isImage = true, href = null, text = null)
    }

    /** Receiver of the pending requestFocusNodeHref answer (see [showContextMenu]). */
    private var pendingHref: ((String?, String?) -> Unit)? = null

    private fun presentContextMenu(webView: WebView, hitUrl: String, isImage: Boolean, href: String?, text: String?) {
        val linkUrl = if (isImage) href else (href ?: hitUrl)
        if (Prefs.actionSheets) {
            com.zephyr.browser.ui.WebContextMenu.show(activity,
                imageUrl = if (isImage) hitUrl else null, linkUrl = linkUrl, linkText = text,
                referer = activity.tabs.current?.pageUrlSnapshot, userAgent = webView.settings.userAgentString)
        } else {
            if (isImage && linkUrl != null) MenuSheets.updateLinkForImageMenu(activity, linkUrl)
            MenuSheets.showContextMenu(activity, hitUrl, isImage, linkUrl != null, ::contextAction)
        }
    }

    private val hrefHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(m: Message) {
            if (m.what == MainActivity.MSG_FOCUS_HREF) pendingHref?.invoke(m.data.getString("url"), m.data.getString("title"))
        }
    }

    fun contextAction(action: String, url: String, linkUrl: String?) {
        when (action) {
            "open_new" -> { activity.tabs.newTab(url, activity.tabs.current?.incognito ?: false); }
            "open_bg" -> { activity.tabs.newTab(url, activity.tabs.current?.incognito ?: false, select = false) }
            "open_private" -> { activity.tabs.newTab(url, true) }
            "open" -> activity.navigate(url)
            "download" -> activity.downloads.startDownload(url)
            "copy" -> copyToClipboard(url)
            "copy_link" -> copyToClipboard(linkUrl ?: url)
            "share" -> activity.tools.shareLink(url, url)
            // The search runs on THIS image (Lens / Yandex / Bing by address)
            "search_image" -> activity.tabs.newTab(SearchEngines.imageSearchByUrl(Prefs.engineId, url), activity.tabs.current?.incognito ?: false)
            "copy_text" -> copyToClipboard(url)
            "open_external" -> try {
                activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(url)), activity.getString(R.string.ctx_open_external)))
            } catch (_: Exception) { Toast.makeText(activity, R.string.app_not_found, Toast.LENGTH_SHORT).show() }
            "copy_image", "share_image" -> withPageImage(url) { f ->
                val uri = WebImages.uriFor(activity, f)
                if (action == "copy_image") {
                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newUri(activity.contentResolver, "image", uri))
                    Toast.makeText(activity, R.string.ctx_image_copied, Toast.LENGTH_SHORT).show()
                } else {
                    activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = WebImages.mimeOf(f)
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, activity.getString(R.string.share_via)))
                }
            }
            "remind" -> com.zephyr.browser.tasks.RemindLater.ask(activity, url, activity.tabs.current?.title.orEmpty())
        }
    }

    /** The page image at [url] as a local file (cookies, referer and UA of the tab). */
    private fun withPageImage(url: String, use: (java.io.File) -> Unit) {
        WebImages.fetch(activity, url, activity.tabs.current?.pageUrlSnapshot,
            activity.tabs.current?.webView?.settings?.userAgentString) { f ->
            if (activity.isFinishing || activity.isDestroyed) return@fetch
            if (f == null) Toast.makeText(activity, R.string.ctx_image_failed, Toast.LENGTH_SHORT).show()
            else try { use(f) } catch (_: Exception) {
                Toast.makeText(activity, R.string.ctx_image_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun copyToClipboard(text: String) {
        try {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Zephyr", text))
            Toast.makeText(activity, R.string.copied, Toast.LENGTH_SHORT).show()
            if (Prefs.clipboardClear) {
                activity.main.postDelayed({
                    try { if (cm.primaryClip?.itemCount ?: 0 > 0) cm.clearPrimaryClip() } catch (_: Exception) {}
                }, 30000)
            }
        } catch (_: Exception) {}
    }
}
