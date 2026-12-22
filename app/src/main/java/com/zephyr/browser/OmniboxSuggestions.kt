package com.zephyr.browser

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import com.zephyr.browser.ui.ZDialogBuilder
import com.zephyr.browser.ui.Anim
import com.zephyr.browser.ui.SuggestionsAdapter
import kotlinx.coroutines.launch

/** The list under the address bar while typing. */
internal class OmniboxSuggestions(private val activity: MainActivity) {

    // suggestions panel
    lateinit var suggestionsPanel: LinearLayout
    lateinit var suggestionsList: androidx.recyclerview.widget.RecyclerView
    var suggestionsAdapter: SuggestionsAdapter? = null

    /** Logical state of the suggestions dropdown — guards the async hide animation. */
    private var suggestionsShown = false

    fun showSuggestions() {
        querySuggestions(activity.omniboxInput.text.toString())
    }

    fun hideSuggestions() {
        suggestionsShown = false
        if (suggestionsPanel.visibility != View.VISIBLE) return
        // Quick fade-out, then GONE
        Anim.fadeOut(suggestionsPanel, 120) {
            if (!suggestionsShown) suggestionsPanel.visibility = View.GONE
        }
    }

    private fun showSuggestionsPanel() {
        // wasHidden → a hide-animation may still be in flight; slideUp() cancels it
        val wasHidden = !suggestionsShown
        suggestionsShown = true
        if (suggestionsPanel.visibility != View.VISIBLE) {
            suggestionsPanel.visibility = View.VISIBLE
        }
        if (wasHidden) {
            // Slide-up + fade (was a hard visibility flip)
            Anim.slideUp(suggestionsPanel, distanceDp = 14f, duration = 180)
        }
    }

    private var suggestJob: kotlinx.coroutines.Job? = null
    /** What the field held when it got focus (the page address) — while it
     *  is unchanged the dropdown shows the «empty field» suggestions */
    var omniboxFocusText = ""
    /** The user's last typed text — a shorter one means a deletion (no inline completion then) */
    var omniboxLastTyped = ""

    fun querySuggestions(text: String, allowInline: Boolean = false) {
        suggestJob?.cancel()
        val tab = activity.tabs.current
        val incognito = tab?.incognito == true || Prefs.alwaysIncognito
        val zero = text.isBlank() || text == omniboxFocusText
        if (zero && (!Prefs.suggestZero || incognito)) {
            hideSuggestions()
            return
        }
        val q = text.trim()
        val sameMode = activity.tabs.tabs.filter { it.incognito == (tab?.incognito == true) }
        val currentId = tab?.id ?: 0L
        val pageUrl = tab?.takeIf { !it.isHome }?.pageUrlSnapshot.orEmpty()
        suggestJob = activity.ioScope.launch {
            fun publish(list: List<OmniboxSuggest.Item>, completion: String = "") = activity.main.post {
                if (!activity.omniboxInput.hasFocus()) return@post
                // a stale answer (the text changed meanwhile) is dropped
                val now = activity.omniboxInput.typedText
                if (if (zero) !(now.isBlank() || now == omniboxFocusText) else now.trim() != q) return@post
                suggestionsAdapter?.submit(list)
                if (list.isEmpty()) hideSuggestions() else showSuggestionsPanel()
                if (completion.isNotEmpty()) activity.omniboxInput.showCompletion(now, completion)
                preconnectLikelyTarget(q, completion, list)
            }
            if (zero) {
                val items = mutableListOf<OmniboxSuggest.Item>()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { clipboardLinkRow() }?.let { items += it }
                items += OmniboxSuggest.zero(activity, incognito, pageUrl)
                publish(items)
                return@launch
            }
            // 1) instant: history, bookmarks, open tabs (+ the inline completion)
            val local = OmniboxSuggest.local(activity, q, incognito, sameMode, currentId,
                tabsOn = Prefs.suggestTabs, inlineOn = Prefs.suggestInline && allowInline)
            publish(local.items, local.completion)
            // 2) the engine's suggestions — only when allowed, and never for addresses
            if (!Prefs.searchSuggestions || OmniboxSuggest.looksLikeUrl(q)) return@launch
            kotlinx.coroutines.delay(120)
            val net = SearchSuggest.fetch(Prefs.currentEngine(), q)
            if (net.isEmpty()) return@launch
            kotlinx.coroutines.yield()
            publish(OmniboxSuggest.withNetwork(local, q, net).items)
        }
    }

    /** A «copied link» row, judged from the clip's DESCRIPTION only — reading
     *  the clip itself would show Android's «pasted from clipboard» notice on every
     *  tap; the content is read when the user picks the row. Android 12+. */
    fun isPrivateNow(): Boolean = activity.tabs.current?.incognito == true || Prefs.alwaysIncognito

    /** The site Enter would most likely open: a typed address, the inline completion, or the top site row. */
    private fun preconnectLikelyTarget(typed: String, completion: String, list: List<OmniboxSuggest.Item>) {
        val target = when {
            completion.isNotEmpty() -> UrlPolicy.webOrNull(Urls.normalize(completion) { "" })
            typed.isNotEmpty() && OmniboxSuggest.looksLikeUrl(typed) -> UrlPolicy.webOrNull(Urls.normalize(typed) { "" })
            else -> list.firstOrNull { it.kind == OmniboxSuggest.Kind.SITE || it.kind == OmniboxSuggest.Kind.BOOKMARK }?.value
        } ?: return
        SpeedEngine.preconnect(target, isPrivateNow())
    }

    private fun clipboardLinkRow(): OmniboxSuggest.Item? {
        if (android.os.Build.VERSION.SDK_INT < 31) return null
        return try {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val d = cm.primaryClipDescription ?: return null
            if (d.classificationStatus != android.content.ClipDescription.CLASSIFICATION_COMPLETE) return null
            if (d.getConfidenceScore(android.view.textclassifier.TextClassifier.TYPE_URL) < 0.9f) return null
            OmniboxSuggest.Item(OmniboxSuggest.Kind.CLIPBOARD, activity.getString(R.string.sugg_clipboard), "",
                subtitle = activity.getString(R.string.sugg_clipboard_sub), group = OmniboxSuggest.G_CLIP)
        } catch (_: Exception) { null }
    }

    /** One handler set for the dropdown rows. */
    fun wireSuggestionRows(ad: SuggestionsAdapter) {
        ad.onPick = { s ->
            when (s.kind) {
                OmniboxSuggest.Kind.TAB -> {
                    hideSuggestions()
                    activity.omniboxInput.clearFocus()
                    (activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .hideSoftInputFromWindow(activity.omniboxInput.windowToken, 0)
                    activity.tabs.tabs.firstOrNull { it.id == s.tabId }?.let { activity.tabs.select(it) }
                }
                OmniboxSuggest.Kind.CLIPBOARD -> {
                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val t = try { cm.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString()?.trim() } catch (_: Exception) { null }
                    if (!t.isNullOrEmpty()) { activity.omniboxInput.setText(t); activity.submitOmnibox() }
                }
                else -> {
                    activity.omniboxInput.setText(s.value)
                    activity.omniboxInput.setSelection(activity.omniboxInput.text.length)
                    activity.submitOmnibox()
                }
            }
        }
        ad.onFill = { s ->
            val v = if (s.kind == OmniboxSuggest.Kind.SITE || s.kind == OmniboxSuggest.Kind.BOOKMARK) Urls.prettyUrl(s.value) else "${s.value} "
            activity.omniboxInput.setText(v)
            activity.omniboxInput.setSelection(activity.omniboxInput.text.length)
        }
        ad.onRemove = { s ->
            ZDialogBuilder(activity)
                .setTitle(R.string.sugg_remove_title)
                .setMessage(s.title)
                .setPositiveButton(R.string.sugg_remove) { _, _ ->
                    activity.ioScope.launch {
                        try { for (u in s.sources) activity.db.historyDao().deleteUrl(u) } catch (_: Exception) {}
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            if (activity.omniboxInput.hasFocus()) querySuggestions(activity.omniboxInput.typedText)
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }
}
