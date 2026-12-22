package com.zephyr.browser

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.WebView
import android.widget.Toast
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/** Downloads a page starts: the question, the queue, files only the page itself can read. */
internal class PageDownloads(private val activity: MainActivity) {

    fun onDownloadRequested(url: String, userAgent: String?, contentDisposition: String?, mime: String?, size: Long) {
        // A tile on home that turned out to be a file — no page is coming
        activity.tabs.current?.takeIf { it === activity.homeHeldFor }?.let { activity.cancelHomeHold(it) }
        val pageUrl = activity.tabs.current?.webView?.url.orEmpty()
        val policy = PagePolicy.downloads(pageUrl)
        if (policy == SiteState.BLOCK) {
            Toast.makeText(activity, activity.getString(R.string.ss_download_blocked, Urls.domainOf(pageUrl)), Toast.LENGTH_SHORT).show()
            return
        }
        val fromHeader = Urls.parseContentDisposition(contentDisposition)
        val wv = activity.tabs.current?.webView
        if (fromHeader != null || wv == null) {
            offerDownload(policy, url, userAgent, mime, size, fromHeader ?: Urls.guessName(url))
            return
        }
        // The name the page put on its download link (Scripts.BLOB_KEEP) — a blob:
        // address carries none, and WebView does not pass the download attribute
        wv.evaluateJavascript("(function(){try{return (window.__zDlNames||{})[" +
            org.json.JSONObject.quote(url) + "]||'';}catch(e){return '';}})()") { raw ->
            val given = try { org.json.JSONArray("[$raw]").optString(0) } catch (_: Exception) { "" }
                .substringAfterLast('/').substringAfterLast('\\').trim()
            offerDownload(policy, url, userAgent, mime, size, given.ifEmpty { Urls.guessName(url) })
        }
    }

    /** A site allowed to download (Settings → Site settings) skips the question. */
    private fun offerDownload(policy: Int, url: String, userAgent: String?, mime: String?, size: Long, name: String) {
        if (policy == SiteState.ALLOW) startDownload(url, userAgent, mime, name.ifEmpty { "file" })
        else showDownloadDialog(url, userAgent, mime, size, name)
    }

    private fun showDownloadDialog(url: String, userAgent: String?, mime: String?, size: Long, suggested: String) {
        if (activity.isFinishing) return
        val name = suggested.ifEmpty { "file" }
        val sizeText = if (size > 0) android.text.format.Formatter.formatFileSize(activity, size) else activity.getString(R.string.dl_unknown_size)
        ZDialogBuilder(activity)
            .setTitle(R.string.dl_title)
            .setMessage(activity.getString(R.string.dl_msg, name, sizeText))
            .setPositiveButton(R.string.dl_download_btn) { _, _ -> startDownload(url, userAgent, mime, name) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun startDownload(url: String, userAgent: String? = null, mime: String? = null, name: String = Urls.guessName(url)) {
        // Query-only CDN URLs produce useless names ("images"); extension-less
        // generic names get a timestamped image_ name — the engine's mime sniffing
        // appends the real extension.
        val dlName = if (name.isBlank() || name == "file" || name == "images" || name == "image" || name == "get")
            "image_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        else name
        // Data: URIs (inline base64 images — what many modern sites hand to a
        // long-press "save image") never touch the network; they are decoded and
        // stored directly. The old engine died on them with "Download failed".
        if (url.startsWith("data:", ignoreCase = true)) {
            val parsed = DownloadEngine.parseDataUri(url)
            if (parsed == null) {
                Toast.makeText(activity, R.string.dl_failed, Toast.LENGTH_SHORT).show()
                return
            }
            val nm = if (dlName.isBlank() || dlName == "file") "image_" +
                java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            else dlName
            DownloadEngine.enqueueBytes(url, nm, parsed.first, parsed.second, onFinish = { ok ->
                Toast.makeText(activity, if (ok) R.string.dl_complete else R.string.dl_failed, Toast.LENGTH_SHORT).show()
            })
            return
        }
        // Blob: URLs only exist inside the page's JS context — the WebView fetches
        // the bytes and hands them to the native bridge as base64.
        if (DownloadEngine.isBlobUrl(url)) {
            downloadBlobViaPage(url, name, mime)
            return
        }
        val cookies = try { PrivateProfile.cookies(activity.tabs.current?.incognito == true).getCookie(url) } catch (_: Exception) { null }
        val referer = activity.tabs.current?.pageUrlSnapshot
        val ua = userAgent ?: activity.tabs.current?.webView?.settings?.userAgentString
        val m = mime ?: DownloadEngine.guessMime(dlName)
        // The chain is now QUIET — the native attempt no longer posts a failure
        // notification while fallbacks are still running. One progress notification
        // stays alive; the single FINAL verdict is posted by whichever stage
        // actually finishes the job.
        DownloadEngine.enqueue(
            DownloadEngine.Request(url, dlName, m, ua, cookies, referer),
            quiet = true,
            onStarted = { entryId -> chainEntryIds[url] = entryId },
            onFinish = { ok ->
                if (ok) {
                    chainEntryIds.remove(url)
                    Toast.makeText(activity, R.string.dl_complete, Toast.LENGTH_SHORT).show()
                } else if (url.startsWith("http")) {
                    // Retry the SAME URL INSIDE the page — the fetch runs on the real
                    // browser network stack (cookies, TLS fingerprint, HTTP/2), which is
                    // exactly what CDNs 403-ing our HttpURLConnection accept. Final
                    // resort — the SYSTEM downloader with its own network stack; its
                    // native notification is HIDDEN and our receiver posts the
                    // completion from Zephyr (feels like a Zephyr download).
                    downloadViaPageFetch(url, dlName, m)
                } else {
                    val quietId = chainEntryIds.remove(url)
                    if (quietId != null) {
                        DownloadEngine.finishQuiet(quietId, false, dlName, "", 0, m)
                    }
                    Toast.makeText(activity, R.string.dl_failed, Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    /** Download-chain journal rows per URL (quiet notifications resolved later). */
    private val chainEntryIds = HashMap<String, Long>()

    /** Page-side fetch fallback — runs fetch(url) INSIDE the current page and
     *  Delivers the payload via [ZephyrBridge.onFetchData]. Fires the system download
     *  manager if the fetch never reports back (CSP / dead page). CORS FIX (gstatic
     *  photo downloads): the old fetch used credentials:'include' — public image CDNs
     *  answer Access-Control-Allow-Origin:* which is REJECTED together with
     *  credentials, so every thumbnail fetch died and fell through to the SYSTEM
     *  downloader. The fetch now goes WITHOUT credentials first (works for ACAO:*
     *  hosts) and retries WITH credentials only if that fails. */
    private fun downloadViaPageFetch(url: String, name: String, mime: String?) {
        val wv = activity.tabs.current?.webView
        if (wv == null) { downloadViaSystem(url, name, activity.tabs.current?.pageUrlSnapshot); return }
        pendingFetchUrl = url
        val token = newPageDownloadToken()
        val tokQ = org.json.JSONObject.quote(token)
        val urlQ = org.json.JSONObject.quote(url)
        val nameQ = org.json.JSONObject.quote(name.ifBlank { "file" })
        val mimeQ = org.json.JSONObject.quote(mime ?: "")
        val report = "window.Zephyr.onFetchData(" + tokQ + "," + urlQ + ","
        val fail = "try{" + report + nameQ + "," + mimeQ + ",'');}catch(e){}"
        val js = "(function(){try{" +
            "function go(inc){return fetch(" + urlQ + ",inc?{credentials:'include'}:undefined)" +
            ".then(function(r){if(!r.ok)throw 0;return r.blob();});}" +
            "go(false).catch(function(){return go(true);})" +
            ".then(function(b){" +
            "if(b.size>14*1024*1024){" + fail + "return;}" +
            "var fr=new FileReader();" +
            "fr.onload=function(){try{" + report + nameQ + "," + mimeQ + "," +
            "String(fr.result).split(',')[1]||'');}catch(e){}};" +
            "fr.onerror=function(){" + fail + "};" +
            "fr.readAsDataURL(b);})" +
            ".catch(function(){" + fail + "});}catch(e){}})();"
        wv.evaluateJavascript(js, null)
        Toast.makeText(activity, R.string.dl_started, Toast.LENGTH_SHORT).show()
        // watchdog: 20 s without a report → hand the URL to the system downloader
        activity.main.postDelayed({
            if (pendingFetchUrl == url) {
                pendingFetchUrl = null
                pageDownloads.remove(token)   // a late answer from the page must not save it twice
                downloadViaSystem(url, name, activity.tabs.current?.pageUrlSnapshot)
            }
        }, 20000)
    }

    /** Entry from the JS bridge — the page-side fetch reported back. */
    fun acceptFetchData(url: String, name: String, mime: String, b64: String) {
        if (pendingFetchUrl == url) pendingFetchUrl = null
        if (b64.isBlank()) {
            // Keep the REAL page-provided name (query-style photo URLs make
            // Urls.guessName produce junk like "images" with no extension) and tell
            // the system downloader which page asked for the file — anti-hotlink
            // CDNs 403 requests without a Referer.
            downloadViaSystem(url, name.ifBlank { Urls.guessName(url) }, activity.tabs.current?.pageUrlSnapshot)
            return
        }
        val bytes = try {
            android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        } catch (_: Exception) {
            downloadViaSystem(url, name); return
        }
        if (bytes.isEmpty()) { downloadViaSystem(url, name); return }
        // The page-fetch stage succeeded — resolve the chain's quiet row with the
        // success (a fresh row is created by enqueueBytes for the record).
        val quietId = chainEntryIds.remove(url)
        if (quietId != null) DownloadEngine.clearNotification(quietId)
        DownloadEngine.enqueueBytes("fetch:", name, mime, bytes, onFinish = { ok ->
            Toast.makeText(activity, if (ok) R.string.dl_complete else R.string.dl_failed, Toast.LENGTH_SHORT).show()
        })
    }

    /** The system DownloadManager (its own network stack, own
     *  Notification). The file now lands in the PUBLIC Downloads folder
     * (the old app-external target was undiscoverable for the user) and the row is
     * journaled in our Downloads panel — App.kt's ACTION_DOWNLOAD_COMPLETE receiver
     * finalizes it when the system finishes. */
    private fun downloadViaSystem(url: String, name: String, referer: String? = null) {
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "file" }
        try {
            val rq = android.app.DownloadManager.Request(Uri.parse(url))
                .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_HIDDEN)
                .setTitle(safe)
                .setMimeType(DownloadEngine.guessMime(safe))
                .setDescription(url.take(80))
            var publicDir = false
            try {
                rq.setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, safe)
            } catch (_: Exception) {
                rq.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safe)
                publicDir = true
            }
            activity.tabs.current?.webView?.settings?.userAgentString?.let {
                try { rq.addRequestHeader("User-Agent", it) } catch (_: Exception) {}
            }
            try {
                PrivateProfile.cookies(activity.tabs.current?.incognito == true).getCookie(url)?.let {
                    if (it.isNotBlank()) rq.addRequestHeader("Cookie", it)
                }
            } catch (_: Exception) {}
            // Anti-hotlink CDNs 403 the system downloader without a Referer
            // — pass the page URL along like the native engine does.
            if (!referer.isNullOrBlank()) {
                try { rq.addRequestHeader("Referer", referer) } catch (_: Exception) {}
            }
            val dm = activity.getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
            val id = dm.enqueue(rq)
            activity.ioScope.launch {
                try {
                    activity.db.downloadDao().insert(com.zephyr.browser.db.DownloadEntry(
                        url = url, fileName = safe, mime = DownloadEngine.guessMime(safe),
                        path = "dm:$id", size = 0, status = 0))
                } catch (_: Exception) {}
            }
            // Resolve the QUIET chain row — the system stage took over; the App.kt
            // ACTION_DOWNLOAD_COMPLETE receiver finishes the journal entry and posts
            // the completion as a ZEPHYR notification (system one is hidden).
            val quietId = chainEntryIds.remove(url)
            if (quietId != null) DownloadEngine.clearNotification(quietId)
            Toast.makeText(activity, R.string.dl_system_queued, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            val quietId = chainEntryIds.remove(url)
            if (quietId != null) {
                DownloadEngine.finishQuiet(quietId, false, safe, "", 0, DownloadEngine.guessMime(safe))
            } else {
                Toast.makeText(activity, R.string.dl_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** URL of the download currently being retried inside the page (watchdog slot). */
    private var pendingFetchUrl: String? = null

    /** Fetches a blob: URL inside the page (the ONLY place it exists) and
     *  delivers the bytes to [com.zephyr.browser.MainActivity.ZephyrBridge.onBlobData]. */
    private fun downloadBlobViaPage(url: String, name: String, mime: String?) {
        val wv = activity.tabs.current?.webView
        if (wv == null) {
            Toast.makeText(activity, R.string.dl_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val tokQ = org.json.JSONObject.quote(newPageDownloadToken())
        val urlQ = org.json.JSONObject.quote(url)
        val nameQ = org.json.JSONObject.quote(name.ifBlank { "file" })
        val mimeQ = org.json.JSONObject.quote(mime ?: "")
        // The Blob the page kept (Scripts.BLOB_KEEP) first — the page may have
        // revoked the address already; a failure is REPORTED (empty payload →
        // «download failed») instead of the silent «started» and nothing after it
        val js = "(function(){function fail(){try{window.Zephyr.onBlobData(" + tokQ + "," + nameQ + "," + mimeQ + ",'');}catch(e){}}" +
            "try{var k=window.__zBlobs&&window.__zBlobs[" + urlQ + "];" +
            "(k?Promise.resolve(k):fetch(" + urlQ + ").then(function(r){return r.blob();}))" +
            ".then(function(b){var fr=new FileReader();" +
            "fr.onload=function(){try{window.Zephyr.onBlobData(" + tokQ + "," + nameQ + "," + mimeQ + "," +
            "String(fr.result).split(',')[1]||'');}catch(e){}};" +
            "fr.onerror=fail;fr.readAsDataURL(b);})" +
            ".catch(fail);}catch(e){fail();}})();"
        wv.evaluateJavascript(js, null)
        Toast.makeText(activity, R.string.dl_started, Toast.LENGTH_SHORT).show()
    }

    /** Entry point from the JS bridge — a blob: payload fetched by the page. */
    fun acceptBlobDownload(name: String, mime: String, b64: String) {
        if (b64.isBlank()) {
            Toast.makeText(activity, R.string.dl_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val bytes = try {
            android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        } catch (_: Exception) {
            Toast.makeText(activity, R.string.dl_failed, Toast.LENGTH_SHORT).show()
            return
        }
        if (bytes.isEmpty()) {
            Toast.makeText(activity, R.string.dl_failed, Toast.LENGTH_SHORT).show()
            return
        }
        DownloadEngine.enqueueBytes("blob:", name, mime, bytes, onFinish = { ok ->
            Toast.makeText(activity, if (ok) R.string.dl_complete else R.string.dl_failed, Toast.LENGTH_SHORT).show()
        })
    }

    /** Tokens of the page-side downloads in flight: one each, used once. */
    val pageDownloads = HashSet<String>()

    private fun newPageDownloadToken(): String {
        if (pageDownloads.size > 32) pageDownloads.clear()
        return java.util.UUID.randomUUID().toString().also { pageDownloads.add(it) }
    }

    // Login autofill (focus → chip → keyguard → fill) ----------------
}
