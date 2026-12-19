package com.zephyr.browser

import android.os.Handler
import android.os.Looper
import android.webkit.WebView

/**
 * v1.9.22 (user: «жму на плей — страница обновляется, со второго раза играет»).
 *
 * Players on movie sites catch the first tap with window.open(ad). Before,
 * the popup tab was selected at once and then closed when its URL turned out
 * to be an ad. The user saw the page swapped out and back, which looks like
 * a reload.
 *
 * Now a popup is born in the BACKGROUND. It is shown only when its first real
 * (http/https) URL is not on the ad-block lists. An ad popup is closed without
 * ever being shown. A popup that never navigates (the opener writes into
 * about:blank itself) is shown after [REVEAL_TIMEOUT_MS].
 */
class PopupGuard(
    private val tabs: TabManager,
    private val onAdBlocked: () -> Unit,
) {
    private class Pending(val opener: TabManager.Tab, val reveal: Runnable)

    private val pending = HashMap<Long, Pending>()
    private val main = Handler(Looper.getMainLooper())

    /** A popup [popup] was opened by [opener]: keep it hidden until judged. */
    fun register(popup: TabManager.Tab, opener: TabManager.Tab) {
        val reveal = Runnable { resolve(popup.id)?.let { if (popup in tabs.tabs) tabs.select(popup) } }
        pending[popup.id] = Pending(opener, reveal)
        main.postDelayed(reveal, REVEAL_TIMEOUT_MS)
    }

    fun isPending(tab: TabManager.Tab): Boolean = pending.containsKey(tab.id)

    /**
     * Call this for every main-frame page start, before anything else.
     * @return true if the page was an ad popup, which is now closed: the
     *   caller must not handle this event further.
     */
    fun onPageStarted(view: WebView, url: String): Boolean {
        if (pending.isEmpty()) return false
        val tab = tabs.tabs.firstOrNull { it.webView === view } ?: return false
        if (!pending.containsKey(tab.id)) return false
        if (!url.startsWith("http")) return false   // about:blank: wait for the real URL
        val p = resolve(tab.id) ?: return false
        if (AdBlockManager.shouldBlock(url, p.opener.pageUrlSnapshot, "document")) {
            AdBlockManager.onBlocked()
            try { view.stopLoading() } catch (_: Exception) {}
            // Destroy outside the WebView's own callback.
            main.post { if (tab in tabs.tabs) tabs.closeTab(tab, selectReplacement = false, remember = false) }
            onAdBlocked()
            return true
        }
        tabs.select(tab)
        return false
    }

    /** The popup was closed by someone else (window.close(), the user). */
    fun forget(tab: TabManager.Tab) { resolve(tab.id) }

    private fun resolve(id: Long): Pending? {
        val p = pending.remove(id) ?: return null
        main.removeCallbacks(p.reveal)
        return p
    }

    companion object {
        const val REVEAL_TIMEOUT_MS = 1500L
    }
}
