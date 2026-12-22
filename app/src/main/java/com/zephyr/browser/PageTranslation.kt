package com.zephyr.browser

import android.content.Intent
import android.widget.TextView
import android.widget.Toast
import com.zephyr.browser.ui.ZDialogBuilder
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.json.JSONTokener

/** Translation of the page and of selected text, and reading a selection aloud. */
internal class PageTranslation(private val activity: MainActivity) {

    fun translateCurrent() {
        val tab = activity.tabs.current ?: return
        val url = tab.pageUrlSnapshot
        if (url.isEmpty() || url == Urls.DEFAULT_HOME || url == "about:blank" || tab.isHome) {
            Toast.makeText(activity, R.string.translate_home_blocked, Toast.LENGTH_SHORT).show()
            return
        }
        // The Google-wrapper navigation is GONE. The page now translates IN PLACE —
        // a script collects visible text nodes, native batches them through
        // TranslationApi and swaps the text back. No navigation, no flash, the
        // original is one tap away (restore kept on the tab).
        if (tab.translated) {
            restoreOriginalText()
            return
        }
        pickTranslateLanguage()
    }

    /** Tapping a language only SELECTS it; "Translate" starts the work.
     *  The last language is preselected (else the app's own). */
    fun pickTranslateLanguage() {
        val tab = activity.tabs.current ?: return
        val langs = activity.resources.getStringArray(R.array.translate_langs)
        val codes = activity.resources.getStringArray(R.array.translate_lang_codes)
        val wanted = Prefs.translateLang.ifEmpty { java.util.Locale.getDefault().language }
        val def = codes.indexOf(wanted).takeIf { it >= 0 } ?: codes.indexOf("en").coerceAtLeast(0)
        var sel = def
        ZDialogBuilder(activity)
            .setTitle(R.string.translate)
            .setSingleChoiceItems(langs, def) { _, which -> sel = which }
            .setPositiveButton(R.string.translate_do) { _, _ ->
                Prefs.setTranslateLang(codes[sel])
                // another language over a translation: back to the original text first
                if (tab.translated) restoreOriginalText()
                startInlineTranslation(codes[sel])
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** The bar's button — original ↔ translation, in one tap. */
    fun toggleTranslation() {
        val tab = activity.tabs.current ?: return
        when {
            tab.translating -> Unit
            tab.translated -> restoreOriginalText()
            tab.translationTarget.isNotEmpty() -> startInlineTranslation(tab.translationTarget)
            else -> pickTranslateLanguage()
        }
    }

    private fun languageName(code: String): String {
        val l = java.util.Locale.getDefault()
        return java.util.Locale.forLanguageTag(code).getDisplayLanguage(l).replaceFirstChar { it.titlecase(l) }
    }

    /** The bar shows the current tab's translation state (nothing on the home screen). */
    fun updateTranslateBar() {
        if (!activity.translateBarReady) return
        val tab = activity.tabs.current
        if (!Prefs.translateBar || tab == null || tab.isHome || tab.translationTarget.isEmpty() || tab.translateBarClosed) {
            activity.translateBar.hide(); return
        }
        val name = languageName(tab.translationTarget)
        when {
            tab.translating -> activity.translateBar.showProgress(name, tab.translateProgress)
            tab.translated -> activity.translateBar.showTranslated(name)
            else -> activity.translateBar.showOriginal(name)
        }
    }

    /** Injects the collector; chunks arrive via the bridge. */
    private fun startInlineTranslation(target: String) {
        val tab = activity.tabs.current ?: return
        val wv = tab.webView ?: return
        tab.translationTarget = target
        tab.translating = true
        tab.translateProgress = -1
        tab.translateBarClosed = false
        wv.evaluateJavascript("(function(){try{window.__zephyrTranslate&&window.__zephyrTranslate(" +
            JSONObject.quote(target) + ");}catch(e){}})();", null)
        if (Prefs.translateBar) updateTranslateBar()
        else Toast.makeText(activity, R.string.translating, Toast.LENGTH_SHORT).show()
    }

    /** The bridge now receives whole GROUPS of text (the injected collector
     *  batches ~1400 chars per call) and translates the ENTIRE batch with ONE
     *  HTTP round-trip via TranslationApi.translateBatch — a normal page used to
     *  fire 100-500 sequential requests (8s timeout each) and the user saw only
     *  the first few words change. Batches may still arrive in any order: each
     *  reply carries its own cbId, and the JS callback only touches its own
     *  groups. */
    fun translateChunkInternal(tab: TabManager.Tab, jsonArray: String, cbId: Int) {
        val target = tab.translationTarget.ifEmpty { "ru" }
        activity.ioScope.launch {
            val srcs = mutableListOf<String>()
            try {
                val arr = org.json.JSONArray(jsonArray)
                for (i in 0 until arr.length()) srcs.add(arr.optString(i))
            } catch (_: Exception) {}
            val translated = if (srcs.isEmpty()) emptyList()
                else com.zephyr.browser.TranslationApi.translateBatch(srcs, target)
            // safety: never send fewer answers than asked (JS indexes by position)
            val out = org.json.JSONArray()
            for (i in srcs.indices) {
                val t = translated.getOrElse(i) { srcs[i] }
                out.put(t ?: srcs[i])
            }
            activity.main.post {
                tab.webView?.evaluateJavascript(
                    "window.__zephyrTrCb&&window.__zephyrTrCb($cbId," + out.toString() + ");", null)
            }
        }
    }

    /** Live progress — the page script reports every finished batch;
     *  a single reused Toast shows "Translating… N%" so the user sees it moving. */
    private var trProgressToast: Toast? = null
    fun translationProgressInternal(done: Int, total: Int) {
        if (total <= 0) return
        val pct = (done * 100 / total).coerceIn(0, 100)
        if (Prefs.translateBar) {
            activity.tabs.current?.translateProgress = pct
            updateTranslateBar()
            return
        }
        try {
            val t = trProgressToast ?: Toast.makeText(activity, "", Toast.LENGTH_SHORT).also { trProgressToast = it }
            t.setText(activity.getString(R.string.translate_progress_fmt, pct))
            t.show()
        } catch (_: Exception) {}
    }

    /** The last chunk reported done → mark the tab translated. */
    fun translationFinished() {
        activity.tabs.current?.let { it.translated = true; it.translating = false }
        trProgressToast?.cancel(); trProgressToast = null
        if (Prefs.translateBar) updateTranslateBar()
        else Toast.makeText(activity, R.string.translated_done, Toast.LENGTH_SHORT).show()
    }

    /** Restores the original page text (originals kept by the injected script). */
    fun restoreOriginalText() {
        val wv = activity.tabs.current?.webView ?: return
        wv.evaluateJavascript("(function(){try{window.__zephyrTrRestore&&window.__zephyrTrRestore();}catch(e){}})();", null)
        activity.tabs.current?.let { it.translated = false; it.translating = false }
        updateTranslateBar()
    }

    // Text-selection actions (SelWebView) ----------------

    /** SelWebView appends Translate / Find / Share / Read aloud to the system
     *  text-selection ActionMode and routes the extracted selection here.
     *  action 0 = the JS could not capture the selection → toast, don't act. */
    fun onSelectionAction(action: Int, text: String) {
        when (action) {
            com.zephyr.browser.ui.SelWebView.ACT_TRANSLATE -> translateSelection(text)
            com.zephyr.browser.ui.SelWebView.ACT_SEARCH -> {
                // new tab with the CURRENT search engine (the same builder the
                // voice-search flow uses)
                activity.tabs.newTab(SearchEngines.searchUrl(Prefs.engineId, text),
                    activity.tabs.current?.incognito ?: false)
            }
            com.zephyr.browser.ui.SelWebView.ACT_SHARE -> {
                try {
                    val i = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    activity.startActivity(Intent.createChooser(i, activity.getString(R.string.share_via)))
                } catch (_: Exception) {}
            }
            com.zephyr.browser.ui.SelWebView.ACT_TTS -> speakSelection(text)
            // The selection goes straight into the assistant, with the question
            // already written — no copy-paste dance
            com.zephyr.browser.ui.SelWebView.ACT_AI_EXPLAIN ->
                com.zephyr.browser.ai.AiAssistantSheet.askAbout(
                    activity,
                    activity.getString(R.string.ai_explain_prompt, text.take(3000))
                )
            com.zephyr.browser.ui.SelWebView.ACT_AI ->
                com.zephyr.browser.ai.AiAssistantSheet.askAbout(activity, text.take(3000), ask = true)
            else -> Toast.makeText(activity, R.string.sel_empty, Toast.LENGTH_SHORT).show()
        }
    }

    /** "Translate" on a selection — one TranslationApi call on the IO
     *  scope (the same dispatch pattern translateChunkInternal uses); the result
     *  lands in a Material dialog with a one-tap copy. Capped at 2000 chars —
     *  the free endpoint's comfortable single-request size. */
    fun translateSelection(text: String) {
        if (text.isEmpty()) {
            Toast.makeText(activity, R.string.sel_empty, Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(activity, R.string.sel_translating, Toast.LENGTH_SHORT).show()
        // The language the page translation uses — the last one chosen, else the
        // app's own (it was always Russian)
        val target = Prefs.translateLang.ifEmpty { java.util.Locale.getDefault().language }
        val src = text.take(2000)
        activity.ioScope.launch {
            val translated = try {
                com.zephyr.browser.TranslationApi.translate(src, target)
            } catch (_: Exception) { null }
            activity.main.post {
                if (activity.isFinishing) return@post
                if (translated.isNullOrEmpty()) {
                    Toast.makeText(activity, R.string.sel_translate_failed, Toast.LENGTH_SHORT).show()
                } else {
                    ZDialogBuilder(activity)
                        .setTitle(R.string.sel_translate_title)
                        .setMessage(translated)
                        .setPositiveButton(R.string.sel_copy_result) { _, _ -> activity.contextMenu.copyToClipboard(translated) }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    /** Lazy TTS engine for "Read aloud" on a selection. */
    var tts: android.speech.tts.TextToSpeech? = null

    /** Reads the selection aloud (system TextToSpeech, default locale).
     *  First use initializes the engine asynchronously — the utterance starts
     *  from the init callback once it reports SUCCESS. */
    private fun speakSelection(text: String) {
        if (text.isEmpty()) {
            Toast.makeText(activity, R.string.sel_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val speakNow: () -> Unit = {
            try {
                val engine = tts
                if (engine != null) {
                    try { engine.setLanguage(java.util.Locale.getDefault()) } catch (_: Exception) {}
                    engine.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "zephyr_sel")
                    Toast.makeText(activity, R.string.sel_tts_on, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(activity, R.string.sel_tts_fail, Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                Toast.makeText(activity, R.string.sel_tts_fail, Toast.LENGTH_SHORT).show()
            }
        }
        val cur = tts
        if (cur != null) {
            speakNow()
        } else {
            try {
                tts = android.speech.tts.TextToSpeech(activity) { status ->
                    // init callback arrives on a TTS thread — hop to main
                    activity.main.post {
                        if (status == android.speech.tts.TextToSpeech.SUCCESS) speakNow()
                        else Toast.makeText(activity, R.string.sel_tts_fail, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Exception) {
                Toast.makeText(activity, R.string.sel_tts_fail, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun translateSelection() {
        val wv = activity.tabs.current?.webView ?: return
        wv.evaluateJavascript(
            "(function(){try{return window.getSelection?window.getSelection().toString():''}catch(e){return ''}})()") { raw ->
            val text = try {
                (org.json.JSONTokener(raw).nextValue() as? String) ?: ""
            } catch (_: Exception) { "" }
            val clean = text.trim()
            if (clean.isEmpty()) {
                Toast.makeText(activity, R.string.translate_failed, Toast.LENGTH_SHORT).show()
            } else {
                showSelectionTranslation(clean)
            }
        }
    }

    private fun showSelectionTranslation(selected: String) {
        val body = TextView(activity).apply {
            setPadding(activity.dp(20), activity.dp(8), activity.dp(20), activity.dp(8))
            textSize = 15f
            text = activity.getString(R.string.translating)
            setTextIsSelectable(true)
            setTextColor(activity.chrome.resolveThemeColor(R.attr.colorOnSurface))
        }
        var result: String? = null
        val dlg = ZDialogBuilder(activity)
            .setTitle(R.string.translate)
            .setView(android.widget.ScrollView(activity).apply { addView(body) })
            .setPositiveButton(R.string.translate_copy) { _, _ -> result?.let { activity.contextMenu.copyToClipboard(it) } }
            .setNegativeButton(R.string.cancel, null)
            .show()
        activity.ioScope.launch {
            val res = com.zephyr.browser.TranslationApi.translate(selected)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (!dlg.isShowing) return@withContext
                if (res == null) body.text = activity.getString(R.string.translate_failed)
                else { result = res; body.text = res }
            }
        }
    }
}
