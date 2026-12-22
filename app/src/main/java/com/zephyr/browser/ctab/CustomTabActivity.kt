package com.zephyr.browser.ctab

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import com.zephyr.browser.AdBlockManager
import com.zephyr.browser.MainActivity
import com.zephyr.browser.R
import com.zephyr.browser.Urls
import com.zephyr.browser.ai.AiUi
import com.zephyr.browser.ui.MenuSheets
import java.io.ByteArrayInputStream
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The «in-app browser» other apps open links in (Custom Tabs).
 *
 * It runs in the calling app's task: a slim bar (✕, title and site, ⋮) over
 * one page. The browser's own tabs, session and home are never touched;
 * Back past the first page, or ✕, simply returns to the app — which is what
 * the user expected from a link in X (see [com.zephyr.browser.LinkRouterActivity]).
 * "Open in Zephyr" hands the page over to the real browser.
 *
 * The bar takes the colour the calling app asks for (EXTRA_TOOLBAR_COLOR),
 * like every Custom Tab, falling back to the browser's own toolbar colour.
 */
class CustomTabActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var titleView: TextView
    private lateinit var hostView: TextView
    private lateinit var lockView: ImageView
    private lateinit var progress: ProgressBar
    private lateinit var stage: FrameLayout

    /** Read from the network thread by the ad filter. */
    @Volatile private var pageUrl = ""

    /** The page shown as on a computer (the desktop user agent). */
    private var desktop = false
    /** The page's text is translated in place (see Scripts.PAGE_TRANSLATOR). */
    private var translated = false
    private val io = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    private lateinit var findBar: LinearLayout
    private lateinit var findInput: EditText
    private lateinit var findCount: TextView

    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    private fun dp(v: Int) = MenuSheets.dp(this, v)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent?.dataString
        if (url.isNullOrEmpty()) { finish(); return }

        val barColor = intent.getIntExtra(EXTRA_TOOLBAR_COLOR, 0).takeIf { it != 0 }
            ?.let { it or 0xFF000000.toInt() }
            ?: MenuSheets.themedColor(this, R.attr.zToolbar)
        val onBar = if (ColorUtils.calculateLuminance(barColor) < 0.45) Color.WHITE else 0xFF1F1F1F.toInt()
        val onBarSub = ColorUtils.setAlphaComponent(onBar, 0xB0)
        @Suppress("DEPRECATION")
        window.statusBarColor = barColor
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            .isAppearanceLightStatusBars = onBar != Color.WHITE

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // ---- the bar ----
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(barColor)
            setPadding(dp(4), 0, dp(4), 0)
        }
        fun barButton(icon: Int, desc: Int, onClick: (View) -> Unit) = ImageButton(this).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(onBar)
            contentDescription = getString(desc)
            background = AiUi.ripple(this@CustomTabActivity, borderless = true)
            setOnClickListener(onClick)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        bar.addView(barButton(R.drawable.ic_close, R.string.close) { finishToApp() })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleView = TextView(this).apply {
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onBar)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        val hostRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        lockView = ImageView(this).apply {
            setImageResource(R.drawable.ic_lock)
            imageTintList = ColorStateList.valueOf(onBarSub)
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(4) }
        }
        hostView = TextView(this).apply {
            textSize = 12f
            setTextColor(onBarSub)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        hostRow.addView(lockView)
        hostRow.addView(hostView)
        texts.addView(titleView)
        texts.addView(hostRow)
        bar.addView(texts)
        bar.addView(barButton(R.drawable.ic_more_vert, R.string.menu_more) { showMenu(it) })
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(
                com.zephyr.browser.Prefs.accentOrDefault(MenuSheets.themedColor(this@CustomTabActivity, R.attr.colorPrimary)))
            progressBackgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        }
        root.addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)))
        findBar = buildFindBar(barColor, onBar, onBarSub)
        root.addView(findBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))

        // ---- the page ----
        web = WebView(this)
        configure(web)
        stage = FrameLayout(this)
        stage.addView(web, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> web.webChromeClient?.onHideCustomView()
                    findBar.visibility == View.VISIBLE -> closeFind()
                    web.canGoBack() -> web.goBack()
                    else -> finishToApp()
                }
            }
        })

        showAddress(url, null)
        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) web.loadUrl(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(wv: WebView) {
        val s = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mediaPlaybackRequiresUserGesture = true
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.setSupportZoom(true)
        s.allowFileAccess = false
        s.javaScriptCanOpenWindowsAutomatically = false
        // the same regular Chromium browser the tabs present (not the WebView's «wv» one)
        s.userAgentString = com.zephyr.browser.UserAgents.mobile(this)
        com.zephyr.browser.PageChannel.attach(wv) { _, e -> onPageEvent(e) }
        wv.setFindListener { active, total, done ->
            if (done) findCount.text = if (total == 0) "0/0" else "${active + 1}/$total"
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                val scheme = u.scheme?.lowercase()
                if (scheme == "http" || scheme == "https" || scheme == "about" || scheme == "data") return false
                openOutside(u.toString())
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (request.isForMainFrame) return null
                val u = request.url.toString()
                if (!u.startsWith("http")) return null
                return try {
                    if (AdBlockManager.shouldBlock(u, pageUrl))
                        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    else null
                } catch (_: Throwable) { null }
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                pageUrl = url
                translated = false
                showAddress(url, null)
                progress.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView, url: String) {
                pageUrl = url
                showAddress(url, view.title)
                progress.visibility = View.GONE
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress.progress = newProgress
                progress.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                showAddress(view.url ?: pageUrl, title)
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) { callback.onCustomViewHidden(); return }
                customView = view
                customCallback = callback
                stage.addView(view, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                }
            }

            override fun onHideCustomView() {
                val v = customView ?: return
                customView = null
                stage.removeView(v)
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                    .show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                customCallback?.onCustomViewHidden()
                customCallback = null
            }
        }
        // downloads belong to the browser: its engine, its list, its notification
        wv.setDownloadListener { url, _, _, _, _ -> openInBrowser(url, close = false) }
    }

    private fun showAddress(url: String, title: String?) {
        val host = Urls.domainOf(url).ifEmpty { url }
        hostView.text = host
        lockView.visibility = if (url.startsWith("https://")) View.VISIBLE else View.GONE
        titleView.text = title?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: host
    }

    private fun currentUrl(): String = web.url ?: pageUrl

    private fun showMenu(anchor: View) {
        val url = currentUrl()
        val target = com.zephyr.browser.TranslationApi.target()
        val lang = java.util.Locale.forLanguageTag(target).getDisplayLanguage(java.util.Locale.getDefault())
            .replaceFirstChar { it.titlecase(java.util.Locale.getDefault()) }
        CtabMenu(this).show(anchor,
            nav = listOf(
                CtabMenu.Nav(R.drawable.ic_arrow_back, R.string.smart_back, web.canGoBack()) { web.goBack() },
                CtabMenu.Nav(R.drawable.ic_forward, R.string.nav_forward, web.canGoForward()) { web.goForward() },
                CtabMenu.Nav(R.drawable.ic_reload, R.string.nav_reload) { web.reload() },
                CtabMenu.Nav(R.drawable.ic_copy, R.string.menu_copy_link) { copyLink(url) },
                CtabMenu.Nav(R.drawable.ic_share, R.string.menu_share) { share(url) },
            ),
            items = listOf(
                CtabMenu.Item(R.drawable.ic_external, getString(R.string.ctab_open_in_browser),
                    Urls.domainOf(url), accent = true) { openInBrowser(url, close = true) },
                if (translated) CtabMenu.Item(R.drawable.ic_translate, getString(R.string.smart_original)) { restoreOriginal() }
                else CtabMenu.Item(R.drawable.ic_translate, getString(R.string.translate), lang) { translatePage() },
                CtabMenu.Item(R.drawable.ic_search, getString(R.string.find_on_page)) { openFind() },
                CtabMenu.Item(R.drawable.ic_desktop, getString(R.string.pc_mode), checked = desktop) { toggleDesktop() },
                CtabMenu.Item(R.drawable.ic_download, getString(R.string.menu_save_pdf)) { saveAsPdf() },
                CtabMenu.Item(R.drawable.ic_open_new, getString(R.string.ctab_open_with)) { openWithOtherApp(url) },
            ))
    }

    private fun copyLink(url: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("url", url))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    private fun share(url: String) {
        try {
            startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null))
        } catch (_: Exception) {}
    }

    // ---- translation: the browser's in-place translator, fed by the same API ----

    private fun translatePage() {
        val target = com.zephyr.browser.TranslationApi.target()
        web.evaluateJavascript(com.zephyr.browser.Scripts.PAGE_TRANSLATOR, null)
        web.evaluateJavascript("(function(){try{window.__zephyrTranslate&&window.__zephyrTranslate(" +
            org.json.JSONObject.quote(target) + ");}catch(e){}})();", null)
        Toast.makeText(this, R.string.translating, Toast.LENGTH_SHORT).show()
    }

    private fun restoreOriginal() {
        web.evaluateJavascript("(function(){try{window.__zephyrTrRestore&&window.__zephyrTrRestore();}catch(e){}})();", null)
        translated = false
    }

    /** What the page translator reports (see PageChannel); the rest of the channel is the full browser's. */
    private fun onPageEvent(e: com.zephyr.browser.PageChannel.Event) {
        when (e) {
            is com.zephyr.browser.PageChannel.Event.Translate -> {
                val cbId = e.callback
                io.launch {
                    val srcs = ArrayList<String>()
                    try {
                        val arr = org.json.JSONArray(e.json)
                        for (i in 0 until arr.length()) srcs.add(arr.optString(i))
                    } catch (_: Exception) {}
                    val done = if (srcs.isEmpty()) emptyList() else com.zephyr.browser.TranslationApi.translateBatch(srcs)
                    // never fewer answers than asked: the page indexes them by position
                    val out = org.json.JSONArray()
                    for (i in srcs.indices) out.put(done.getOrElse(i) { srcs[i] })
                    runOnUiThread {
                        if (!isDestroyed) web.evaluateJavascript("window.__zephyrTrCb&&window.__zephyrTrCb($cbId,$out);", null)
                    }
                }
            }
            com.zephyr.browser.PageChannel.Event.TranslateDone -> {
                translated = true
                Toast.makeText(this, R.string.translated_done, Toast.LENGTH_SHORT).show()
            }
            else -> {}
        }
    }

    // ---- find on page ----

    private fun buildFindBar(barColor: Int, onBar: Int, onBarSub: Int): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(barColor)
            setPadding(dp(12), 0, dp(4), 0)
            visibility = View.GONE
        }
        findInput = EditText(this).apply {
            hint = getString(R.string.find_hint)
            setTextColor(onBar)
            setHintTextColor(onBarSub)
            background = null
            textSize = 15f
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    val q = s?.toString().orEmpty()
                    if (q.isEmpty()) { web.clearMatches(); findCount.text = "" } else web.findAllAsync(q)
                }
            })
            setOnEditorActionListener { _, _, _ -> web.findNext(true); true }
        }
        bar.addView(findInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        findCount = TextView(this).apply { setTextColor(onBarSub); textSize = 13f; setPadding(dp(8), 0, dp(4), 0) }
        bar.addView(findCount)
        fun btn(icon: Int, desc: Int, run: () -> Unit) = ImageButton(this).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(onBar)
            contentDescription = getString(desc)
            background = AiUi.ripple(this@CustomTabActivity, borderless = true)
            setOnClickListener { run() }
        }
        bar.addView(btn(R.drawable.ic_arrow_up, R.string.find_prev) { web.findNext(false) }, LinearLayout.LayoutParams(dp(44), dp(44)))
        bar.addView(btn(R.drawable.ic_arrow_down, R.string.find_next) { web.findNext(true) }, LinearLayout.LayoutParams(dp(44), dp(44)))
        bar.addView(btn(R.drawable.ic_close, R.string.close) { closeFind() }, LinearLayout.LayoutParams(dp(44), dp(44)))
        return bar
    }

    private fun openFind() {
        findBar.visibility = View.VISIBLE
        findInput.requestFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .showSoftInput(findInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeFind() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(findInput.windowToken, 0)
        findInput.setText("")
        web.clearMatches()
        findBar.visibility = View.GONE
    }

    // ---- desktop version, PDF, other apps ----

    private fun toggleDesktop() {
        desktop = !desktop
        web.settings.userAgentString =
            if (desktop) com.zephyr.browser.UserAgents.desktop(this) else com.zephyr.browser.UserAgents.mobile(this)
        web.reload()
        Toast.makeText(this, if (desktop) R.string.pc_mode_on else R.string.pc_mode_off, Toast.LENGTH_SHORT).show()
    }

    private fun saveAsPdf() {
        try {
            val pm = getSystemService(Context.PRINT_SERVICE) as android.print.PrintManager
            val name = web.title?.takeIf { it.isNotBlank() } ?: Urls.domainOf(currentUrl()).ifEmpty { "page" }
            pm.print(name, web.createPrintDocumentAdapter(name), android.print.PrintAttributes.Builder().build())
        } catch (_: Exception) {
            Toast.makeText(this, R.string.pdf_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** Another app that opens links (not this browser, which would just catch it again). */
    private fun openWithOtherApp(url: String) {
        try {
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
            startActivity(Intent.createChooser(view, getString(R.string.ctab_open_with)).putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(
                    android.content.ComponentName(this, com.zephyr.browser.LinkRouterActivity::class.java),
                    android.content.ComponentName(this, MainActivity::class.java))))
        } catch (_: Exception) {}
    }

    /** The page moves to the real browser, in a tab of its own. */
    private fun openInBrowser(url: String, close: Boolean) {
        try {
            startActivity(com.zephyr.browser.InternalEntry.intent(this)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse(url))
                .putExtra("zephyr.newtab", true)
                .putExtra(EXTRA_FROM_APP, close)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
        if (close) finish()
    }

    /** intent:, market:, tel: and the like belong to other apps. */
    private fun openOutside(raw: String) {
        try {
            val i = if (raw.startsWith("intent:")) Intent.parseUri(raw, Intent.URI_INTENT_SCHEME)
                    else Intent(Intent.ACTION_VIEW, Uri.parse(raw))
            i.addCategory(Intent.CATEGORY_BROWSABLE)
            i.component = null
            i.selector = null
            startActivity(i)
        } catch (_: Exception) {
            // an intent: link may name a web fallback
            try {
                val fallback = Intent.parseUri(raw, Intent.URI_INTENT_SCHEME)
                    .getStringExtra("browser_fallback_url")
                if (fallback != null && fallback.startsWith("http")) web.loadUrl(fallback)
            } catch (_: Exception) {}
        }
    }

    private fun finishToApp() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, R.anim.panel_out)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::web.isInitialized) web.saveState(outState)
    }

    override fun onPause() {
        super.onPause()
        if (::web.isInitialized) web.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.onResume()
    }

    override fun onDestroy() {
        io.cancel()
        if (::web.isInitialized) {
            try {
                (web.parent as? ViewGroup)?.removeView(web)
                web.stopLoading()
                web.destroy()
            } catch (_: Exception) {}
        }
        super.onDestroy()
    }

    companion object {
        /** The page was handed over from this window: its tab returns to the app on Back. */
        const val EXTRA_FROM_APP = "zephyr.fromapp"

        /** androidx.browser.customtabs.CustomTabsIntent.EXTRA_TOOLBAR_COLOR */
        private const val EXTRA_TOOLBAR_COLOR = "android.support.customtabs.extra.TOOLBAR_COLOR"
    }
}
