package com.zephyr.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import com.zephyr.browser.ui.ZDialogBuilder
import com.zephyr.browser.db.BookmarkEntity
import com.zephyr.browser.db.PasswordEntity
import com.zephyr.browser.db.SitePermissionEntity
import com.zephyr.browser.ui.Anim
import com.zephyr.browser.ui.HomePageView
import com.zephyr.browser.ui.MenuSheets
import com.zephyr.browser.ui.SuggestionsAdapter
import com.zephyr.browser.ui.TabSwitcherView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import java.util.concurrent.Executors
import org.json.JSONObject
import org.json.JSONTokener

class MainActivity : AppCompatActivity() {

    companion object {
        /** v1.9.23: requestFocusNodeHref answer for the long-press sheet. */
        private const val MSG_FOCUS_HREF = 9001
        /** v1.9.22: how often idle tabs are checked for sleeping. */
        private const val SLEEP_CHECK_MS = 60_000L
        /**
         * v1.7.80: is the browser the window the user is actually looking at?
         *
         * Read from the assistant's IO threads to decide whether a finished
         * answer needs a status-bar notification, so it is deliberately a
         * plain volatile flag rather than anything that needs a lifecycle
         * owner or a main-thread hop.
         */
        @Volatile
        @JvmStatic
        var onScreen: Boolean = false
            private set

        /** v1.9.23: the window was re-themed from an assistant card → open the chat again. */
        private var reopenAiAfterRecreate = false

        const val EXTRA_ACTION = "zephyr.action"
        const val EXTRA_ENGINE = "engine"
        const val VOICE_RC = 501
        const val FILE_RC = 502
        const val AUTH_RC = 701   // v1.4.2 FIX 7: keyguard/biometric gate for login autofill
        const val CAMERA_PERM_RC = 503
        const val GEO_PERM_RC = 504
        const val MIC_PERM_RC = 505
        const val STARTUP_PERMS_RC = 717   // v1.7.1 FIX 3: one-time storage/media+notifications ask
        const val AI_ATTACH_RC = 730       // v1.7.25: photo/document picker for the AI chat
        const val AI_VOICE_RC = 731        // v1.7.26: dictation into the AI composer
        const val CAMERA_AI_RC = 733       // v1.7.76: camera as an input to the assistant
    }

    private val main = Handler(Looper.getMainLooper())
    private val ioScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    lateinit var tabs: TabManager
    /** v1.9.22: window.open() popups stay hidden until judged (see PopupGuard). */
    val popupGuard by lazy {
        PopupGuard(tabs) { Toast.makeText(this, R.string.popup_ad_blocked, Toast.LENGTH_SHORT).show() }
    }
    private lateinit var browserClient: BrowserClient
    private lateinit var chromeClient: ChromeClient

    // views
    private lateinit var rootView: FrameLayout
    private lateinit var topBar: LinearLayout
    private lateinit var omniboxPill: LinearLayout
    private lateinit var omniboxInput: com.zephyr.browser.ui.OmniboxEditText
    private lateinit var btnSiteSecurity: ImageButton
    private lateinit var imgFavicon: ImageView
    /** v1.9.23: the action buttons the bar layout put in the top bar (tinted with the bar). */
    private val barActionButtons = ArrayList<ImageButton>()
    private lateinit var tabCounter: TextView
    private lateinit var webContainer: FrameLayout
    private lateinit var homeView: HomePageView
    private lateinit var tabSwitcher: TabSwitcherView
    private lateinit var errorOverlay: LinearLayout
    private lateinit var fullscreenContainer: FrameLayout
    private lateinit var findBar: LinearLayout
    private lateinit var translateBar: com.zephyr.browser.ui.TranslateBar
    private lateinit var findInput: EditText
    private lateinit var findCount: TextView

    // suggestions panel
    private lateinit var suggestionsPanel: LinearLayout
    private lateinit var suggestionsList: androidx.recyclerview.widget.RecyclerView
    private var suggestionsAdapter: SuggestionsAdapter? = null

    // v1.7.8: Chrome-style INLINE url bar (the row appears BELOW the omnibox in the
    // suggestions area — NOT a bottom sheet; user: «не меню sheets делай, а сверху
    // строкой ниже ссылки, там же где подсказки, кнопки слева от самой ссылки»)
    private var urlOverlayPanel: LinearLayout? = null
    private var urlOverlayScrim: View? = null

    // v1.7.8: sniffed video candidates with parsed quality labels.
    // v1.7.9: kind — 0 = video with sound (muxed/progressive or plain file),
    // 1 = adaptive video WITHOUT its audio track (muxed in on download),
    // 2 = audio-only stream (needsAudio stays false; it IS the audio).
    // v1.7.25b: + probed metadata (real resolution, duration, preview frame) and
    // the embed-resolver state for kind 3 rows.
    class SniffedMedia(
        val url: String, val label: String, val isHls: Boolean, val size: Long,
        val needsAudio: Boolean = false, var audioUrl: String? = null, val kind: Int = 0
    ) {
        var width: Int = 0
        var height: Int = 0
        var durationMs: Long = 0L
        var thumb: android.graphics.Bitmap? = null
        /** 0 = not probed, 1 = probing, 2 = done */
        var probeState: Int = 0
        /** kind 3 only: 0 = untouched, 1 = resolving, 2 = done, 3 = nothing found */
        var resolveState: Int = 0
    }

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var cameraFile: File? = null
    private var lastGeoOrigin: String? = null
    private var lastGeoCallback: GeolocationPermissions.Callback? = null
    private var pendingPermissionRequest: PermissionRequest? = null
    private var findIndex = 0
    private var findTotal = 0

    private val pageHistoryUrls = ArrayDeque<String>()

    // v1.7.6: omnibox swipe-down gesture state
    private var omniboxSwipeDownY = 0f
    private var omniboxSwipeDownX = 0f
    private var omniboxSwipeFired = false

    // v1.7.6: double-tap page jump (top ↔ bottom) state
    private var dtapDownX = 0f
    private var dtapDownY = 0f
    private var dtapLastUpAt = 0L
    private var dtapLastUpX = 0f
    private var dtapLastUpY = 0f
    private var dtapLastUpClean = false

    /** Theme generation seen at onCreate; if it changes while we are paused → recreate(). */
    private var appliedThemeId = 0

    /** v1.7.21: in-process delivery sink for the panels (bookmarks / history).
     *  Registered for as long as THIS instance is alive — see PendingOpen. */
    private val panelSink: (String, Boolean) -> Boolean =
        { url, newTab -> openFromPanelDirect(url, newTab) }

    // ---------------- lifecycle ----------------

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.init(this)
        appliedThemeId = Prefs.themeSnapshot(this)
        setTheme(Prefs.themeStyle())
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // v1.7.1 FIX 3: polite one-time runtime permission ask (media/storage for
        // downloads + notifications on 13+). Flag-first → never re-asked; denial is
        // silent — the app fully works without these permissions.
        maybeAskStartupPermissions()
        AdBlockManager.init(this)
        FaviconLoader.init(this)
        SitePreviews.init(this)   // v1.9.21: home-card site snapshots
        DownloadEngine.init(this)
        tabs = TabManager(this)
        browserClient = BrowserClient(this)
        chromeClient = ChromeClient(this)
        bindViews()
        setupOmnibox()
        applyBarLayout()
        setupTabs()
        setupHome()
        setupTabSwitcher()
        setupFindBar()
        setupErrorOverlay()
        // v1.9.20: media notification → the page (all frames) of the tab that played
        MediaControls.init(this)
        MediaControls.commander = { id, cmd, arg ->
            val wv = tabs.tabs.firstOrNull { it.id == id }?.webView
            if (wv == null) MediaControls.clear(id)
            else {
                // «play» from the shade while the browser is in the background:
                // the WebView was suspended in onPause — wake it first
                if (cmd == "play") try { wv.onResume() } catch (_: Exception) {}
                wv.evaluateJavascript("window.__zMediaCmd&&window.__zMediaCmd('$cmd',$arg)", null)
            }
        }
        MediaControls.artProvider = { id ->
            tabs.tabs.firstOrNull { it.id == id }?.let {
                try { FaviconLoader.load(this, it.pageUrlSnapshot, it.title) } catch (_: Exception) { null }
            }
        }
        tabs.refreshDomainSettingsAsync()
        refreshSiteStylesAsync()   // v1.7.7: Stylus-like site styles cache
        com.zephyr.browser.proxy.ProxyHelper.applyFromPrefs(this)

        val crashed = CrashRecovery.consume(this)
        PrivateProfile.wipe()   // v1.9.27: no private session survives the process
        val restored = tabs.restoreSession()
        if (restored.isEmpty()) {
            tabs.newTab(Urls.DEFAULT_HOME, Prefs.alwaysIncognito, select = true)
            // v1.9.22: the last run crashed and the tabs were not restored by
            // themselves → offer them back
            if (crashed && Prefs.crashRestore && !Prefs.restoreTabs) main.post { offerCrashRestore() }
        } else {
            // v1.7.7 FIX (user: «свернул на экране вкладок — вернулся на главную»):
            // the session now remembers WHICH tab was current and whether the tab
            // switcher was on screen — restore the exact state, not just tab #1.
            tabs.select(tabs.restoreSelection(restored))
            if (tabs.restoreSwitcherOpen) {
                tabSwitcher.post { openTabSwitcher() }
            }
        }
        // v1.4.2 FIX 4: drop preview files of tabs that are no longer in the session
        tabs.sweepOrphanThumbnails()
        tabs.loadHomePreview()   // v1.9.22: the shared home-card picture
        // v1.9.22: saved previews decoded once the start has settled → the first
        // tab-switcher opening is instant
        main.postDelayed({ if (!isFinishing) tabs.prewarmThumbnails() }, 2500)
        // v1.7.21: the panels can now hand URLs straight into this live instance
        // (same process — no intent system involved in carrying the payload).
        PendingOpen.sink = panelSink
        // v1.9.27 (user: «открыл гугл, зашёл в настройки, назад — вместо гугла
        // страница kinogo, которую открывал из мессенджера»): Android re-creates
        // this activity with the intent it was LAST given — after recreate() (a
        // theme change in Settings), after the system destroyed it, and on a launch
        // from Recents. That intent was the messenger's link, so it was opened again
        // in a new tab and selected over the page the user was on (the tab switch
        // was traced to here). An intent is acted on only when it is new; the
        // restored session already holds whatever it opened.
        val replayed = savedInstanceState != null ||
            (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (!replayed) handleWidgetIntent(intent)
        maybeFirstRun()
        main.postDelayed(sleepTick, SLEEP_CHECK_MS)   // v1.9.22: idle tabs sleep
        main.postDelayed({ if (!isFinishing) maybeUpdateUserscripts() }, 15_000)   // v1.9.27: after the start settled
        if (!Prefs.firstRunDone) Prefs.setFirstRunDone()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // v1.9.4: Android does NOT update getIntent() by itself here — the
        // activity keeps returning the intent it was first created with, for
        // the rest of its life. Several things read getIntent() in onResume
        // (the tasks panel's "new" flag, a workflow hand-off, the Files launch
        // probe), so without this they either never see a new intent's extras
        // or act on stale ones a second time. onResume always follows
        // onNewIntent, which is precisely when that matters.
        setIntent(intent)
        handleWidgetIntent(intent)
    }

    private fun handleWidgetIntent(intent: Intent?) {
        if (intent == null) return
        // v1.9.22: the media notification was tapped → the tab that plays
        if (intent.action == MediaControls.ACTION_OPEN_TAB) {
            intent.action = null   // consumed: a later onResume must not repeat it
            main.post { showMediaTab() }
            return
        }
        // v1.7.54: tapping a reminder notification lands here — open Дела.
        // Consumed immediately so a later onResume does not re-open the panel.
        intent.getStringExtra("open_panel")?.let { p ->
            intent.removeExtra("open_panel")
            openPanel(p)
            return
        }
        val action = intent.getStringExtra(EXTRA_ACTION)
        val engineId = intent.getStringExtra(EXTRA_ENGINE) ?: Prefs.engineId
        when (action) {
            "voice" -> { startVoiceSearch(); return }
            "image" -> { openImageSearch(engineId); return }
            "ai" -> { openAiChat(engineId); return }
            // v1.7.7: QR scanner «найти в интернете» for plain scanned text
            "searchText" -> {
                val q = intent.getStringExtra("q") ?: return
                loadInCurrentTab(Urls.normalize(q) { s ->
                    SearchEngines.searchUrl(engineId, s) })
                return
            }
            "search" -> {
                if (tabs.current?.isHome == true) omniboxRequestFocus()
                return
            }
            // v1.7.91: the tasks widget. Tapping the card opens the list;
            // tapping the + goes straight to a new task, because "add one" is
            // what most people reach for the widget to do.
            "panel:tasks", "task:new" -> {
                startActivity(
                    Intent(this, com.zephyr.browser.panels.PanelsActivity::class.java)
                        .putExtra("panel", "tasks")
                        .putExtra("new", action == "task:new")
                )
                return
            }
            // v1.7.6: offline pages — open the saved archive (path) or the live URL
            "offline" -> {
                val path = intent.getStringExtra("path")
                val target = if (!path.isNullOrEmpty() && File(path).exists()) "file://$path"
                else intent.getStringExtra("url")?.takeIf { it.isNotEmpty() } ?: return
                tabs.newTab(target, Prefs.alwaysIncognito)
                navigate(target)
                return
            }
        }
        if (intent.action == Intent.ACTION_VIEW) {
            intent.dataString?.let { url ->
                // v1.7.7: shared site-style import — zephyr-style://import?d=domain&c=b64
                if (url.startsWith("zephyr-style://")) {
                    handleStyleImportIntent(url)
                    return
                }
                // v1.7.21: armored — a navigate() hiccup must never escape
                // onNewIntent (an uncaught exception here kills the process).
                try {
                    // v1.5.1: bookmarks/history send zephyr.newtab=true — a tap opens a
                    // dedicated tab instead of replacing whatever the current tab shows.
                    val wantNewTab = intent.getBooleanExtra("zephyr.newtab", false)
                    // v1.7.22 (user: «открывается, но экран белый»): navigate ONLY
                    // from a VISIBLE state. Every earlier fix still called
                    // newTab+navigate while MainActivity was STOPPED under the
                    // panels activity — on some shells a WebView created+loaded in
                    // a stopped activity never starts rendering → white tab. When
                    // not resumed: keep the pending record; onResume() — which
                    // ALWAYS follows onNewIntent/onCreate — performs the open
                    // while the window is actually on screen.
                    // v1.9.3 (user: «подтвердил email из почты — страница
                    // открылась в той же вкладке, где я был»).
                    //
                    // `zephyr.newtab` is set only by our OWN panels, so a link
                    // arriving from another app had it false and replaced
                    // whatever the user was looking at. In his case that was a
                    // registration form he had just filled in — gone, mid
                    // sign-up, with no way back to it.
                    //
                    // A link from another app is a new thing to look at, not a
                    // replacement for the current one; every browser opens it
                    // in its own tab. The exception is the home page, where
                    // there is nothing to preserve and a fresh tab would only
                    // leave an empty one behind.
                    //
                    // Decided HERE, before the resumed check, so the deferred
                    // path gets the same answer — otherwise a link that arrived
                    // while the window was covered would still overwrite the
                    // page, which is the same bug one branch later.
                    //
                    // v1.9.27 (user's screen recording: link from a messenger → the
                    // home screen lingered, Back led to home, only a second Back
                    // returned to the messenger): a home screen that COVERS a page is
                    // not empty — the link replaced that page in the same tab, became
                    // «the page opened from home», and Back went home instead of back
                    // to the app. Only a home with nothing under it is reused now.
                    val onHome = tabs.current?.let { it.isHome && it.pageUnderHome == null } ?: true
                    val openInNewTab = wantNewTab || !onHome
                    // v1.9.23 (user: «открыл ссылку из x.com, жму назад — хожу по
                    // всем сайтам, а не возвращаюсь в x.com»): a link from another
                    // app — not one of our own panels — marks its tab
                    // «Открыть в Zephyr» from the in-app browser window is the
                    // same link from the same app, only moved — it keeps the way back
                    val fromApp = (!wantNewTab && referrer?.host != packageName) ||
                        intent.getBooleanExtra(com.zephyr.browser.ctab.CustomTabActivity.EXTRA_FROM_APP, false)
                    // a panel's fallback intent: the panel left its name with the URL
                    val source = PendingOpen.source.takeIf { PendingOpen.url == url }
                    if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                        performPanelOpen(url, openInNewTab, source)
                        tabs.current?.fromApp = fromApp
                        PendingOpen.clear()
                    } else {
                        PendingOpen.put(url, openInNewTab, source)
                        pendingFromApp = fromApp
                    }
                } catch (_: Throwable) {}
                // v1.7.20: the intent DID arrive — drop the PendingOpen backup so
                // onResume() does not open it a second time (only when consumed;
                // the deferred path needs the record intact).
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) PendingOpen.clear()
            }
        }
        // v1.7.22: the old no-payload else branch (consumePendingOpen() right in
        // onNewIntent) is GONE — onNewIntent fires while we are still covered by
        // the panel (Stopped), i.e. the exact state that produced white tabs.
        // onResume() → consumePendingOpen() owns ALL deferred opens now.
    }

    /** v1.7.21→22: the channel for panel taps (bookmarks / history).
     *  PendingOpen.deliver() calls this on the live instance, same process.
     *  v1.7.22 (user: «закладки не открываются / белая вкладка»): the open is
     *  performed ONLY from a RESUMED state. When the panel taps us we are
     *  virtually always STOPPED under the panels activity — creating the tab
     *  and loadUrl() right here was the common denominator of ALL previous
     *  attempts (1.7.20 intent, 1.7.21 in-process) and the likely white-tab
     *  source. Returns true ONLY when applied; false keeps the pending record
     *  and the panel falls back to the ACTION_VIEW intent — onResume() then
     *  opens the URL while the window is really on screen. */
    private fun openFromPanelDirect(url: String, newTab: Boolean): Boolean = try {
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            performPanelOpen(url, newTab, PendingOpen.source)
            PendingOpen.clear()  // delivered — onResume's fallback must no-op
            true
        } else {
            false                // keep the record — onResume() opens it visibly
        }
    } catch (_: Throwable) {
        false
    }

    /** v1.7.22: the ONE open routine for panel taps — always runs while the
     *  activity is resumed and visible (from openFromPanelDirect when already
     *  resumed, and from consumePendingOpen on the deferred path). */
    private fun performPanelOpen(url: String, newTab: Boolean, source: String? = null) {
        closeTabSwitcher()   // the opened page must be VISIBLE, not behind the switcher
        // the page lands one step after the WebView's current entry (none in a new tab)
        val base = if (newTab) -1 else tabs.current?.webView?.copyBackForwardList()?.currentIndex ?: -1
        if (newTab) {
            tabs.newTab(url, Prefs.alwaysIncognito)
            navigate(url)
        } else {
            loadInCurrentTab(url)
        }
        tabs.current?.let { t ->
            t.returnPanel = source
            t.returnPanelIndex = base + 1
        }
    }

    /** v1.7.20: self-healing fallback for bookmark/history taps — see PendingOpen.
     *  v1.7.22: THE single deferred-open point — runs from onResume() only
     *  (activity resumed + visible). onNewIntent no longer consumes here, so
     *  the «open while stopped» white-tab path is unreachable by construction. */
    private fun consumePendingOpen() {
        val source = PendingOpen.source
        val (url, newTab) = PendingOpen.take() ?: return
        val fromApp = pendingFromApp
        pendingFromApp = false
        try {
            performPanelOpen(url, newTab, source)
            if (fromApp) tabs.current?.fromApp = true
        } catch (_: Exception) {}
    }

    /** v1.9.23: the deferred link came from another app (see Tab.fromApp). */
    private var pendingFromApp = false

    /** v1.7.7: zephyr-style://import?d=domain&c=urlsafe-base64-css — a style shared
     *  from another Zephyr opens the site-style editor pre-filled. */
    private fun handleStyleImportIntent(url: String) {
        try {
            val u = Uri.parse(url)
            val domain = u.getQueryParameter("d") ?: ""
            val cssB64 = u.getQueryParameter("c") ?: ""
            val css = String(android.util.Base64.decode(cssB64,
                android.util.Base64.URL_SAFE or android.util.Base64.DEFAULT), Charsets.UTF_8)
            if (domain.isNotEmpty() && css.isNotEmpty()) {
                MenuSheets.showSiteStyleEditor(this, domain, css)
            }
        } catch (_: Exception) {}
    }

    /**
     * Load into the tab the user is already on, creating one only when there
     * is none at all.
     *
     * v1.9.3: this was called `loadInNewOrCurrent`, which promised a behaviour
     * it never had — it opens no new tab. The name is why an external link was
     * routed through here in the first place, and why it quietly replaced the
     * page the user was on. External links now decide for themselves; this is
     * for navigations that genuinely belong in the current tab, such as a
     * voice search the user just spoke.
     */
    private fun loadInCurrentTab(url: String) {
        if (tabs.current == null) tabs.newTab(Urls.DEFAULT_HOME, Prefs.alwaysIncognito)
        navigate(url)
    }

    override fun onPause() {
        super.onPause()
        // v1.7.80: from here on, a finished answer is announced in the status
        // bar instead of only inside a window nobody is looking at
        onScreen = false
        main.removeCallbacks(nightTick)   // v1.7.6: stop the night-schedule minute ticker
        tabs.current?.let { tabs.captureThumbnail(it) }
        // v1.7.4 (user: "жму домой — звук ютуба играет дальше"): WebView.onPause()
        // suspends JS/layout but does NOT reliably stop HTML5 media — a YouTube
        // video kept playing audio in the background. Every tab's media elements
        // are paused from JS as well, and a fullscreen video is collapsed.
        // v1.9.22: except the media that is meant to go on — the video in the
        // picture-in-picture window, or with «background playback» on, the tab
        // that plays.
        val keep = mediaKeepAliveTab()
        // v1.9.26: from now on that tab is told it is still on screen (BackgroundPlay)
        keepPlayingTabId = keep?.id ?: -1L
        for (t in tabs.tabs) (t.webView as? com.zephyr.browser.ui.SelWebView)?.keepVisible = t === keep
        pauseAllMedia(except = keep)
        if (!isInPipMode() && pipTab == null) chromeClient.hideCustomViewIfShown()
        tabs.current?.let { if (it !== keep) it.webView?.onPause() }
        // v1.9.18 (user: «через минуты превью пропадают, заглушки с Z»): previews
        // lived only in memory until the switcher opened — Xiaomi unloads the app
        // in the background and they were gone. Changed ones go to disk now.
        for (t in tabs.tabs.toList()) if (t.thumbDirty && !t.incognito) tabs.persistThumbnail(t)
        tabs.saveSession()
        // v1.9.18 (user: «чтобы быстро не выходил из сессии»): WebView writes
        // cookies to disk only every ~30 s — a login made right before the app was
        // swiped away could be lost. Persist them the moment we leave the screen.
        try { android.webkit.CookieManager.getInstance().flush() } catch (_: Exception) {}
        AdBlockManager.flushBlocked()
    }

    override fun onResume() {
        super.onResume()
        onScreen = true
        keepPlayingTabId = -1L   // v1.9.26: pages see their real visibility again
        for (t in tabs.tabs) (t.webView as? com.zephyr.browser.ui.SelWebView)?.keepVisible = false
        takeStepUnderPanel()   // the panel did not open: the step is still owed
        runAfterLeave()        // v1.9.27: the browser came back before it was hidden
        // v1.9.22: the «toolbar in the site's color» switch may have changed in Settings
        refreshSiteColor(animate = false)
        // the answer is in front of the user now; the status bar copy is stale
        com.zephyr.browser.ai.AiReplyNotice.clear(this)
        // v1.7.31 FIX (user: «включил тумблер, а панель как была сверху, так и
        // осталась»): the Settings switch called applyBottomSearchBarPosition on
        // `activity as? MainActivity` — but that `activity` IS SettingsActivity,
        // so the cast quietly returned null and nothing ever moved. The browser
        // re-applies the choice itself every time it comes back to the front.
        applyBottomSearchBarPosition()
        // v1.7.41: the assistant's browser tools act through this activity
        com.zephyr.browser.ai.AiTools.host = this
        // v1.7.20: bookmark/history tap whose ACTION_VIEW intent was lost by the
        // shell — the panel left a fresh PendingOpen record; open it now.
        // (The normal onNewIntent path already cleared the record — no double open.)
        consumePendingOpen()
        // v1.9.27: a tab the «Недавно закрытые» panel asked back
        RecentlyClosed.pendingReopen?.let { RecentlyClosed.pendingReopen = null; reopenClosedTab(it) }
        // v1.7.12: Files launch probe — Settings/Menu write files_launch_probe.txt
        // right before starting FilesActivity; the activity deletes it in its first
        // line. If the file is still here (and fresh), the launch DIED before any
        // FilesActivity code ran (class load / super.onCreate) — surface the saved
        // crash report so the user can send the exact trace in one tap.
        try {
            val probe = java.io.File(filesDir, "files_launch_probe.txt")
            if (probe.exists()) {
                val ts = probe.readText().trim().toLongOrNull()
                probe.delete()
                if (ts != null && System.currentTimeMillis() - ts < 120_000) {
                    val crash = try {
                        java.io.File(filesDir, "last_crash.txt").takeIf { it.exists() }?.readText().orEmpty()
                    } catch (_: Exception) { "" }
                    val body = getString(R.string.files_probe_body) +
                        (if (crash.isNotBlank()) "\n\n" + crash.lineSequence().take(6).joinToString("\n") else "")
                    ZDialogBuilder(this)
                        .setTitle(R.string.files_probe_title)
                        .setMessage(body)
                        .setPositiveButton(R.string.crash_share_report) { _, _ -> shareCrashText(crash) }
                        .setNegativeButton(R.string.ok, null)
                        .show()
                }
            }
        } catch (_: Throwable) {}
        // theme changed in settings while we were paused → full re-theme
        val themeNow = Prefs.themeSnapshot(this)
        if (themeNow != appliedThemeId) {
            recreate()
            return
        }
        // v1.7.10 FIX 1d: on the home screen every WebView stays suspended —
        // resuming the one hidden behind the opaque home view would let the
        // auto-resuming players sound again (home = everything paused).
        if (homeView.visibility != View.VISIBLE) tabs.current?.webView?.onResume()
        // v1.9.22: onStop paused every WebView; the floating player is on screen too
        floatingTab?.webView?.let { try { it.onResume() } catch (_: Exception) {} }
        // v1.4.1: toolbar buttons / background / home settings may have changed in Settings —
        // apply them without a restart (user report: unchecked buttons stayed visible)
        recreateUi()
        // v1.7.6: night-mode schedule — checked right now, then every minute while
        // the browser is on screen (app theme + page appearance flip automatically).
        applyNightSchedule()
        main.postDelayed(nightTick, 60_000)
        if (homeView.visibility == View.VISIBLE) homeView.reload()
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacks(sleepTick)
        main.removeCallbacks(sessionSaveTask)
        // v1.7.21: this instance is going away — panels must fall back to the
        // classic ACTION_VIEW intent until a new MainActivity registers.
        if (PendingOpen.sink === panelSink) PendingOpen.sink = null
        // v1.7.10 FIX 1b/3c: drop pending delayed runnables (the media second
        // pass and the fullscreen bar re-asserts) — the activity is going away.
        suspendMediaSecondPass?.let { main.removeCallbacks(it) }
        fullscreenReassert1?.let { main.removeCallbacks(it) }
        fullscreenReassert2?.let { main.removeCallbacks(it) }
        // v1.7.15: selection read-aloud engine — stop and release
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null
        // v1.7.17: drop the floating-player overlay (the window belongs to THIS
        // activity's content view; the WebViews die with the process anyway —
        // do NOT destroy them here, closeTab/TabManager own that).
        detachFloatingUi()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            fullscreenContainer.visibility == View.VISIBLE -> chromeClient.hideCustomViewIfShown()
            // v1.7.8: the inline url bar closes first (like Chrome's suggestion drop);
            // v1.7.9: it also leaves edit mode (omnibox focus + keyboard go away)
            urlOverlayPanel?.visibility == View.VISIBLE -> {
                hideUrlBarOverlay()
                if (omniboxInput.hasFocus()) omniboxInput.clearFocus()
            }
            suggestionsPanel.visibility == View.VISIBLE -> hideSuggestions()
            errorOverlay.visibility == View.VISIBLE -> { errorOverlay.visibility = View.GONE }
            tabSwitcher.visibility == View.VISIBLE -> closeTabSwitcher()
            findBar.visibility == View.VISIBLE -> hideFindBar()
            // v1.9.23 (user: «жму назад — главная, ещё назад — предыдущая
            // вкладка, потом ещё предыдущая, и так бесконечно»): nothing is
            // left to go back to in this tab. It used to be CLOSED and the next
            // tab shown — so Back walked through every open tab, closing each.
            // As in Chrome and Kiwi, Back here leaves the browser and the tabs
            // stay; a tab that came from another app closes on its own path
            // (see historyBack) and returns to that app.
            else -> if (!historyBack()) moveTaskToBack(true)
        }
    }

    // ---------------- view wiring ----------------

    private fun bindViews() {
        rootView = findViewById(R.id.rootView)
        topBar = findViewById(R.id.topBar)
        omniboxPill = findViewById(R.id.omniboxPill)
        omniboxInput = findViewById(R.id.omniboxInput)
        btnSiteSecurity = findViewById(R.id.btnSiteSecurity)
        imgFavicon = findViewById(R.id.imgFavicon)
        tabCounter = findViewById(R.id.tabCounter)
        webContainer = findViewById(R.id.webContainer)
        homeView = findViewById(R.id.homeView)
        tabSwitcher = findViewById(R.id.tabSwitcher)
        errorOverlay = findViewById(R.id.errorOverlay)
        fullscreenContainer = findViewById(R.id.fullscreenContainer)
        findBar = findViewById(R.id.findBar)
        translateBar = com.zephyr.browser.ui.TranslateBar(this).apply {
            onPickLanguage = { pickTranslateLanguage() }
            onToggle = { toggleTranslation() }
            onClose = { tabs.current?.translateBarClosed = true; updateTranslateBar() }
        }
        findViewById<FrameLayout>(R.id.contentStage).addView(translateBar,
            com.zephyr.browser.ui.TranslateBar.layoutParams(this))
        findInput = findViewById(R.id.findInput)
        findCount = findViewById(R.id.findCount)
        findViewById<ImageButton>(R.id.btnHome).setOnClickListener { goHome() }
        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener { MenuSheets.showMainMenu(this) }
        tabCounter.setOnClickListener { openTabSwitcher() }
        btnSiteSecurity.setOnClickListener { showSiteInfo() }
        imgFavicon.setOnClickListener { showSiteInfo() }
        imgFavicon.isLongClickable = false
        btnSiteSecurity.isLongClickable = false

        // v1.7.5: edge-swipe navigation — floating arrow indicator over the content
        setupEdgeGestureIndicator()
        try { requestEdgeGestureExclusion() } catch (_: Exception) {}
        // v1.7.10 FIX 2d (user: «жесты назад/вперёд то работают то нет»): the
        // exclusion rects were only re-claimed on window focus — a rotation or
        // resize silently dropped them until the next focus change, so the
        // system back gesture ate the strips again. Re-claim on every root
        // layout pass (API 29+ only, guarded).
        rootView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                try { requestEdgeGestureExclusion() } catch (_: Exception) {}
            }
        }

        // suggestions panel (dropdown overlay directly below the top bar)
        suggestionsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            elevation = 12f
            // themed rounded background (was fully transparent over page content)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(ThemePalette.color(this@MainActivity, R.attr.zToolbar, 0xFF202124.toInt()))
                cornerRadius = dp(16).toFloat()
            }
            clipToOutline = true
        }
        suggestionsList = androidx.recyclerview.widget.RecyclerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@MainActivity)
            adapter = SuggestionsAdapter(this@MainActivity).also { suggestionsAdapter = it; wireSuggestionRows(it) }
        }
        suggestionsPanel.addView(suggestionsList)
        suggestionsPanel.visibility = View.GONE
        // FIX for v1.3.0 startup ClassCastException: the panel was previously added into the
        // vertical LinearLayout child of rootView, which rewrites LayoutParams to
        // LinearLayout.LayoutParams — the subsequent cast to FrameLayout.LayoutParams crashed.
        // Attach it to the contentStage FrameLayout instead: type matches AND the panel
        // now correctly overlays page content right below the top bar.
        findViewById<FrameLayout>(R.id.contentStage).addView(suggestionsPanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(6)
            marginStart = dp(8)
            marginEnd = dp(8)
        })

        updateTabCounter()
        applyBottomSearchBarPosition()
    }

    fun applyBottomSearchBarPosition() {
        applyNavBarColor()   // v1.9.17: bottom omnibox → nav bar matches the toolbar
        try {
            val parent = topBar.parent as? LinearLayout ?: return
            val contentStage = findViewById<View>(R.id.contentStage) ?: return
            val wantBottom = Prefs.bottomSearchBar
            val topIndex = parent.indexOfChild(topBar)
            val contentIndex = parent.indexOfChild(contentStage)
            val isBottomNow = topIndex > contentIndex
            if (wantBottom != isBottomNow) {
                parent.removeView(topBar)
                if (wantBottom) {
                    parent.addView(topBar)
                } else {
                    parent.addView(topBar, 0)
                }
            }
            // v1.7.31: the suggestion list lives inside the content stage — it has
            // to hang off the SAME edge as the bar, otherwise the omnibox sits at
            // the bottom while its suggestions drop from the top of the page.
            (suggestionsPanel.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                val g = if (wantBottom) Gravity.BOTTOM else Gravity.TOP
                if (lp.gravity != g) {
                    lp.gravity = g
                    lp.topMargin = if (wantBottom) 0 else dp(6)
                    lp.bottomMargin = if (wantBottom) dp(6) else 0
                    suggestionsPanel.layoutParams = lp
                }
            }
            // v1.9.23: the load line overlays the page on the bar's edge
            findViewById<View>(R.id.pageProgress)?.let { bar ->
                (bar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                    val g = if (wantBottom) Gravity.BOTTOM else Gravity.TOP
                    if (lp.gravity != g) { lp.gravity = g; bar.layoutParams = lp }
                }
            }
        } catch (_: Throwable) {}
    }

    private fun omniboxRequestFocus() {
        // v1.7.7: the input is non-focusable while browsing (tap → URL sheet);
        // editing requires flipping this on first
        omniboxInput.isFocusable = true
        omniboxInput.isFocusableInTouchMode = true
        omniboxInput.requestFocus()
        // v1.7.9: a programmatic focus does not reliably raise the IME while the
        // touch cycle is still settling — ask again from a post{} (SHOW_IMPLICIT)
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        omniboxInput.post { imm.showSoftInput(omniboxInput, InputMethodManager.SHOW_IMPLICIT) }
    }

    /** v1.7.7: public entry for the URL bottom sheet (edit button / URL row tap). */
    fun omniboxRequestFocusPublic() = omniboxRequestFocus()

    /**
     * v1.7.9 (user: «верни как было — ссылка выделяется и клавиатура доступна,
     * где я смогу сразу удалить ссылку и писать что хочу в поле ссылки! а то ты
     * только дал возможность выбирать снизу три кнопки»): a tap on the omnibox
     * does BOTH at once — enters the classic edit mode (raw URL, select-all,
     * keyboard) AND keeps the inline action row (share / copy / pencil)
     * visible below the omnibox while editing. The row hides together with the
     * suggestions when the input loses focus.
     */
    private fun enterOmniboxEdit() {
        omniboxRequestFocus()
        showUrlBarOverlay()
    }

    /**
     * v1.7.8: Chrome-style INLINE url bar — a compact row DIRECTLY BELOW the
     * omnibox, in the same place where search suggestions appear (user: «не
     * меню sheets — сверху строкой ниже ссылки, там же где подсказки появляются,
     * в том окне, кнопки слева от самой ссылки»). v1.7.16 (user: «эти опции
     * переставь вправо, а не влево»): the row now carries the URL text on
     * the LEFT (weight=1) and the actions [share] [copy] [pencil]
     * right-aligned; the ⋮ button is GONE (user: «эти три точки не нужны,
     * они дублируют уже три опции» — its popup only repeated copy/share).
     * v1.7.9: the row no longer REPLACES edit mode — it coexists with it (see
     * enterOmniboxEdit): the omnibox is selected+editable at the same time and
     * the suggestions dropdown is pushed BELOW the action row so both are usable.
     */
    fun showUrlBarOverlay() {
        val tab = tabs.current ?: return
        if (tab.isHome) { omniboxRequestFocus(); return }
        val url = tab.webView?.url ?: tab.pageUrlSnapshot
        if (url.isEmpty()) return
        if (urlOverlayPanel == null) buildUrlOverlay()
        val panel = urlOverlayPanel ?: return
        val scrim = urlOverlayScrim ?: return
        val row = panel.getChildAt(0) as? LinearLayout ?: return
        // (re)bind the URL text — v1.7.16: index 0, the URL now leads the row
        // and the three action buttons sit after it (right-aligned)
        (row.getChildAt(0) as? TextView)?.text = url
        panel.visibility = View.VISIBLE
        scrim.visibility = View.VISIBLE
        panel.bringToFront(); scrim.bringToFront(); panel.bringToFront()
        // v1.7.9: the action row lives in the suggestions area — push the
        // suggestions dropdown below it so nothing overlaps while editing
        try {
            val lp = suggestionsPanel.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.topMargin = dp(6) + dp(56)
                suggestionsPanel.layoutParams = lp
            }
        } catch (_: Exception) {}
        panel.post(object : Runnable {
            override fun run() {
                // retry until the row is actually measured (panel GONE → stop)
                if (panel.visibility != View.VISIBLE) return
                if (panel.height <= 0) { panel.post(this); return }
                try {
                    val lp = suggestionsPanel.layoutParams as? FrameLayout.LayoutParams ?: return
                    lp.topMargin = dp(6) + panel.height + dp(2)
                    suggestionsPanel.layoutParams = lp
                    suggestionsPanel.bringToFront()
                } catch (_: Exception) {}
            }
        })
        panel.translationY = -dp(14).toFloat()
        panel.alpha = 0f
        panel.animate().cancel()
        panel.animate().translationY(0f).alpha(1f)
            .setDuration(190)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.3f))
            .start()
    }

    private fun buildUrlOverlay() {
        val stage = findViewById<FrameLayout>(R.id.contentStage)
        // transparent scrim: first tap anywhere on the page closes the overlay
        // (v1.7.9: also leaves edit mode — the omnibox loses focus + keyboard)
        val scrim = View(this).apply {
            visibility = View.GONE
            isClickable = true
            setOnClickListener {
                hideUrlBarOverlay()
                omniboxInput.clearFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(omniboxInput.windowToken, 0)
            }
        }
        urlOverlayScrim = scrim
        stage.addView(scrim, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            elevation = 14f
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(ThemePalette.color(this@MainActivity, R.attr.zToolbar, 0xFF202124.toInt()))
                cornerRadius = dp(16).toFloat()
            }
            clipToOutline = true
            visibility = View.GONE
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // v1.7.9: dismiss=false keeps the row on screen (used by actions that do
        // NOT leave edit mode — copy / pencil). Dismissing actions also drop
        // the omnibox focus so the row does not linger without editing.
        fun circleBtn(iconRes: Int, desc: String, dismiss: Boolean = true, onClick: (View) -> Unit): ImageButton =
            ImageButton(this).apply {
                setImageResource(iconRes)
                background = com.zephyr.browser.ui.MenuSheets.roundedRipple(this@MainActivity, 22)
                setPadding(dp(11), dp(11), dp(11), dp(11))
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(2) }
                imageTintList = android.content.res.ColorStateList.valueOf(
                    com.zephyr.browser.settings.SettingsUi.color(this@MainActivity, R.attr.colorOnSurfaceVariant))
                contentDescription = desc
                setOnClickListener {
                    if (dismiss) {
                        hideUrlBarOverlay()
                        omniboxInput.clearFocus()
                    }
                    onClick(it)
                }
            }
        // v1.7.16 (user: «эти опции переставь вправо, а не влево»): the URL
        // text leads the row (weight=1) and the three actions — share, copy,
        // pencil — sit right-aligned after it; same circleBtn style and the
        // same dismiss semantics as v1.7.15. The ⋮ button was REMOVED
        // (user: «эти три точки не нужны, они дублируют уже три опции»).
        val urlText = TextView(this).apply {
            textSize = 15f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(android.content.res.ColorStateList.valueOf(
                com.zephyr.browser.settings.SettingsUi.color(this@MainActivity, R.attr.colorOnSurface)))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            isClickable = true
            // v1.7.9: the omnibox above already holds focus while this row is
            // visible — a tap on the URL text must not re-request focus or
            // close anything (the user edits directly in the omnibox field)
            setOnClickListener { }
        }
        row.addView(urlText)
        row.addView(circleBtn(R.drawable.ic_share, getString(R.string.nav_share)) {
            tabs.current?.let { shareLink(it.webView?.url ?: it.pageUrlSnapshot, it.title) }
        })
        // v1.7.9: copy does not interrupt editing — the row + keyboard stay
        row.addView(circleBtn(R.drawable.ic_copy, getString(R.string.menu_copy_link), dismiss = false) {
            copyCurrentLink()
        })
        // v1.7.9: redundant now (a tap on the omnibox already edits) but kept
        // working as a harmless fallback for muscle memory
        row.addView(circleBtn(R.drawable.ic_edit, getString(R.string.url_edit), dismiss = false) {
            enterOmniboxEdit()
        })
        panel.addView(row, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        urlOverlayPanel = panel
        stage.addView(panel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
            marginStart = dp(8)
            marginEnd = dp(8)
        })
    }

    fun hideUrlBarOverlay() {
        val panel = urlOverlayPanel ?: return
        panel.visibility = View.GONE
        urlOverlayScrim?.visibility = View.GONE
        // v1.7.9: restore the suggestions dropdown position (it was pushed
        // below the action row while the row was on screen)
        try {
            val lp = suggestionsPanel.layoutParams as? FrameLayout.LayoutParams
            if (lp != null && lp.topMargin != dp(6)) {
                lp.topMargin = dp(6)
                suggestionsPanel.layoutParams = lp
            }
        } catch (_: Exception) {}
    }

    /** Omnibox: text + cursor ALWAYS visible; tap anywhere in the pill focuses input; click selects-all (Chrome). */
    private fun setupOmnibox() {
        // v1.7.1 FIX 1: tap → FULL selection in one action (user report: tapping the URL
        // did not visibly select it). Plain selectAll() inside the click/focus callbacks was
        // undone by the framework: when an EditText gains focus BY TOUCH, Android's touch
        // handling repositions the cursor AFTER those callbacks run, silently clearing the
        // selection. setSelectAllOnFocus(true) covers the focus-gain path, and post{}
        // re-asserts the selection after the touch sequence settles (Chrome-style).
        omniboxInput.setSelectAllOnFocus(true)
        // v1.7.7→v1.7.9: the omnibox input is NOT focusable by touch, so a tap
        // is a CLICK — and that click now enters the classic edit mode (raw URL
        // + select-all + keyboard, like before v1.7.7) WHILE ALSO dropping the
        // inline action row below the omnibox (share / copy / ⋮ — see
        // enterOmniboxEdit). The row hides again when the input loses focus.
        omniboxInput.isFocusable = false
        omniboxInput.isFocusableInTouchMode = false
        omniboxInput.isClickable = true
        // v1.7.9: tap → edit mode + action row AT ONCE (user: «верни как было —
        // ссылка выделяется и клавиатура доступна… но кнопки снизу оставь»)
        omniboxInput.setOnClickListener { enterOmniboxEdit() }
        omniboxPill.setOnClickListener { enterOmniboxEdit() }
        omniboxInput.setOnFocusChangeListener { _, hasFocus ->
            paintOmnibox(editing = hasFocus)
            if (hasFocus) {
                // v1.4.2 FIX 1 (Chrome behavior): edit mode shows the RAW url (with %XX),
                // display mode shows the decoded pretty form
                val t = tabs.current
                if (t != null && !t.isHome && t.pageUrlSnapshot.isNotEmpty()) {
                    omniboxInput.setText(t.pageUrlSnapshot)
                }
                // v1.7.1 FIX 1: posted — setText() above resets the selection AND the
                // touch-driven cursor placement lands after this callback; re-assert async.
                omniboxInput.post { if (omniboxInput.text.isNotEmpty()) omniboxInput.selectAll() }
                omniboxFocusText = omniboxInput.text.toString()
                omniboxLastTyped = omniboxFocusText
                showSuggestions()
            } else {
                hideSuggestions()
                // v1.7.9: leaving edit mode also drops the inline action row
                hideUrlBarOverlay()
                updateOmniboxForTab(tabs.current)
                // v1.7.7: edit mode over → taps open the URL sheet again
                omniboxInput.isFocusable = false
                omniboxInput.isFocusableInTouchMode = false
            }
        }
        omniboxInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                submitOmnibox()
                true
            } else false
        }
        omniboxInput.doAfterTextChanged {
            // v1.9.27: the field's own completion edits are not typing
            if (!omniboxInput.hasFocus() || omniboxInput.applying) return@doAfterTextChanged
            val typed = omniboxInput.typedText
            val deleting = typed.length < omniboxLastTyped.length
            omniboxLastTyped = typed
            querySuggestions(typed, allowInline = !deleting)
        }
        // v1.7.6: SWIPE DOWN ON THE OMNIBOX → refresh (Chrome-style shortcut, toggle
        // in Settings → Жесты). Works on the pill AND the input while browsing
        // (input not focused); returning false keeps every normal touch behavior.
        val omniboxSwipe = View.OnTouchListener { _, ev ->
            if (!Prefs.omniboxSwipeRefresh) return@OnTouchListener false
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    omniboxSwipeDownY = ev.rawY; omniboxSwipeDownX = ev.rawX
                    omniboxSwipeFired = false
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!omniboxSwipeFired && !omniboxInput.hasFocus()) {
                        val dy = ev.rawY - omniboxSwipeDownY
                        val dx = kotlin.math.abs(ev.rawX - omniboxSwipeDownX)
                        if (dy > dp(28) && dy > dx * 2f) {
                            omniboxSwipeFired = true
                            reload()
                            return@OnTouchListener true
                        }
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> omniboxSwipeFired = false
            }
            false
        }
        omniboxPill.setOnTouchListener(omniboxSwipe)
        omniboxInput.setOnTouchListener(omniboxSwipe)
        // security icon state
        updateSecurityIcon()
    }

    fun submitOmnibox() {
        val text = omniboxInput.text.toString().trim()
        if (text.isEmpty()) return
        hideSuggestions()
        omniboxInput.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(omniboxInput.windowToken, 0)
        val engine = Prefs.currentEngine()
        navigate(Urls.normalize(text) { q -> SearchEngines.searchUrl(engine.id, q) })
    }

    /**
     * v1.9.23: lays the top bar out from [com.zephyr.browser.ui.BarLayout] —
     * the field, home, tabs, menu and the chosen actions, in the user's order.
     * The fixed views keep their identity (listeners, tints, theming); only
     * their place in the bar changes.
     */
    private fun applyBarLayout() {
        val fixed = mapOf(
            com.zephyr.browser.ui.BarLayout.PILL to (omniboxPill as View),
            com.zephyr.browser.ui.BarLayout.HOME to findViewById<View>(R.id.btnHome),
            com.zephyr.browser.ui.BarLayout.TABS to (tabCounter as View),
            com.zephyr.browser.ui.BarLayout.MENU to findViewById<View>(R.id.btnMenu),
        )
        fixed.values.forEach { topBar.removeView(it) }
        barActionButtons.forEach { topBar.removeView(it) }
        barActionButtons.clear()
        for (id in com.zephyr.browser.ui.BarLayout.items()) {
            val view = fixed[id] ?: barActionButton(id)?.also { barActionButtons += it } ?: continue
            topBar.addView(view)
        }
        applyIconTints()
    }

    private fun barActionButton(id: String): ImageButton? {
        val spec = slotSpec(id) ?: return null
        return ImageButton(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_nav_button)
            setImageResource(spec.first)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(9), dp(9), dp(9), dp(9))
            contentDescription = getString(spec.second)
            setOnClickListener { spec.third() }
        }
    }

    private fun slotSpec(id: String): Triple<Int, Int, () -> Unit>? = when (id) {
        "forward" -> Triple(R.drawable.ic_forward, R.string.nav_forward) { historyForward() }
        "reload" -> Triple(R.drawable.ic_reload, R.string.nav_reload) { reload() }
        "bookmarks" -> Triple(R.drawable.ic_bookmark, R.string.bookmarks) { openPanel("bookmarks") }
        "bookmark" -> Triple(R.drawable.ic_bookmark, R.string.bookmarks) { openPanel("bookmarks") }
        "search" -> Triple(R.drawable.ic_search, R.string.nav_search) { omniboxRequestFocus() }
        "voice" -> Triple(R.drawable.ic_mic, R.string.voice_search) { startVoiceSearch() }
        "share" -> Triple(R.drawable.ic_share, R.string.nav_share) { shareCurrent() }
        "history" -> Triple(R.drawable.ic_history, R.string.history) { openPanel("history") }
        "downloads" -> Triple(R.drawable.ic_download, R.string.downloads) { openPanel("downloads") }
        "reader" -> Triple(R.drawable.ic_reader, R.string.reader_mode) { openReader() }
        "incognito" -> Triple(R.drawable.ic_private, R.string.new_private_tab) { tabs.newTab(Urls.DEFAULT_HOME, true) }
        "desktop" -> Triple(R.drawable.ic_desktop, R.string.pc_mode) { toggleDesktopMode() }
        "find" -> Triple(R.drawable.ic_search, R.string.find_on_page) { showFindBar() }
        "translate" -> Triple(R.drawable.ic_translate, R.string.translate) { translateCurrent() }
        "ai" -> Triple(R.drawable.ic_ai, R.string.ai_chat) { openAiChat(Prefs.engineId) }
        "image" -> Triple(R.drawable.ic_camera, R.string.image_search) { openImageSearch(Prefs.engineId) }
        "addbookmark" -> Triple(R.drawable.ic_star_add, R.string.add_bookmark) { addBookmark() }
        // v1.6.0: the "print" slot was a DEAD action (empty lambda) — now opens the
        // page-source viewer; new slots: screenshot / pdf.
        "print" -> Triple(R.drawable.ic_script, R.string.page_source) { showPageSource() }
        "source" -> Triple(R.drawable.ic_script, R.string.page_source) { showPageSource() }
        "screenshot" -> Triple(R.drawable.ic_camera, R.string.menu_screenshot) { captureScreenshot() }
        "pdf" -> Triple(R.drawable.ic_download, R.string.menu_save_pdf) { saveAsPdf() }
        // v1.7.31 (user: «добавь Файлы — из панели нажму кнопку и сразу смогу
        // просматривать файлы на телефоне»): the toolbar slots were missing
        // several capabilities the menu already had.
        "burn" -> Triple(R.drawable.ic_fire, R.string.burn_title) { burnEverything() }
        "files" -> Triple(R.drawable.ic_folder, R.string.files_title) {
            startActivity(Intent(this, com.zephyr.browser.files.FilesActivity::class.java))
        }
        "video" -> Triple(R.drawable.ic_video, R.string.sniff_menu) { showVideoSheet() }
        "adblock" -> Triple(R.drawable.ic_block, R.string.menu_adblock) {
            startActivity(Intent(this, com.zephyr.browser.settings.SettingsActivity::class.java).apply {
                putExtra(com.zephyr.browser.settings.SettingsActivity.EXTRA_SCREEN, "adblock")
            })
        }
        "vpn" -> Triple(R.drawable.ic_vpn, R.string.menu_vpn) {
            startActivity(Intent(this, com.zephyr.browser.settings.SettingsActivity::class.java).apply {
                putExtra(com.zephyr.browser.settings.SettingsActivity.EXTRA_SCREEN, "proxy")
            })
        }
        "settings" -> Triple(R.drawable.ic_settings, R.string.menu_settings) {
            startActivity(Intent(this, com.zephyr.browser.settings.SettingsActivity::class.java))
        }
        "newtab" -> Triple(R.drawable.ic_add, R.string.menu_new_tab) { tabs.newTab(Urls.DEFAULT_HOME, Prefs.alwaysIncognito) }
        else -> null
    }

    private fun setupTabs() {
        tabs.listener = { tab -> onTabSwitched(tab) }
        tabs.listChanged = { onTabListChanged() }
    }

    /** v1.9.22: a background tab opened/closed. The current page stays
     *  attached: only the counters and lists follow. */
    private fun onTabListChanged() {
        if (floatingTab != null && tabs.tabs.none { it === floatingTab }) detachFloatingUi()
        updateTabCounter()
        if (tabSwitcher.visibility == View.VISIBLE) tabSwitcher.refresh()
    }

    /** True when [view] is the page on screen: page events of other WebViews
     *  (background tabs, popups, the floating player) must not drive the
     *  omnibox, the error page or the current tab's state. */
    fun isCurrentView(view: WebView): Boolean = tabs.current?.webView === view

    /**
     * v1.9.27 (user: «на утубе жму домой, домашняя открывается, но адрес утуба всё
     * ещё висел в адресной»): the page the home screen covers keeps running, and
     * YouTube's autoplay / SPA routes change its address by themselves. Such a page
     * must not take the tab back from the home screen: while home covers it, it is
     * only the page under home ([TabManager.Tab.pageUnderHome] reads the WebView).
     * Leaving home is always an explicit step (returnToPageUnderHome, navigate —
     * the page home waits for is [homeHeldFor] and drives the tab as usual).
     */
    private fun homeCovers(tab: TabManager.Tab): Boolean =
        tab.isHome && homeHeldFor !== tab && homeView.visibility == View.VISIBLE

    /** Page start of a WebView that is not on screen: only its own tab learns it
     *  (a home tab stays home — its WebView is the page under home). */
    fun onBackgroundPageStarted(view: WebView, url: String) {
        tabs.tabs.firstOrNull { it.webView === view }?.takeIf { !it.isHome }?.pageUrlSnapshot = url
    }

    private fun onTabSwitched(tab: TabManager.Tab?) {
        // every tab has its own translation state (and the home screen none)
        if (::translateBar.isInitialized) updateTranslateBar()
        // v1.7.17 floating player, guard 1: the floating tab was CLOSED somewhere
        // (switcher, close-all, group delete) — closeTab already destroyed its
        // WebView, so only the overlay window remains to clean up.
        if (floatingTab != null && tabs.tabs.none { it === floatingTab }) detachFloatingUi()
        // v1.7.17 floating player, guard 2: the floating tab is being SELECTED
        // (switcher tap, expand button, session restore). Tear the overlay down
        // FIRST — the normal flow below then re-attaches the SAME live WebView
        // (attachPageView wraps it in a fresh SmartPull: its parent is the
        // floating window, not a SwipeRefreshLayout).
        if (tab != null && tab === floatingTab) detachFloatingUi()
        webContainer.removeAllViews()
        hideError()
        if (tab == null) {
            showHome()
            return
        }
        tab.lastUsed = System.currentTimeMillis()
        if (tab.isHome) {
            showHome()
        } else {
            hideHome()
            val wv = tabs.ensureWebView(tab)
            wireWebView(wv, tab)
            // v1.7.6: the WebView is wrapped in a SwipeRefreshLayout (pull-to-refresh)
            attachPageView(wv)
            // apply per-site settings when host known
            tabs.applySettingsFor(wv, tab)
            // v1.5.0 FIX 7: quick cross-fade of the newly attached page
            Anim.fadeIn(wv, 120)
        }
        applyIncognitoUi(tab.incognito)
        updateOmniboxForTab(tab)
        updateTabCounter()
        if (tabSwitcher.visibility == View.VISIBLE) tabSwitcher.refresh()
        homeView.setIncognito(tab.incognito)
    }

    private fun wireWebView(wv: WebView, tab: TabManager.Tab) {
        if (wv.tag == null) {
            wv.tag = tab.id
            wv.webViewClient = browserClient
            wv.webChromeClient = chromeClient
            wv.addJavascriptInterface(ZephyrBridge(tab), "Zephyr")
            // v1.9.27: what userscripts ask of the browser (storage, requests, menu…)
            if (!tab.incognito) {
                val gm = com.zephyr.browser.userscripts.GmBridge(this, tab, wv)
                tab.gmBridge = gm
                wv.addJavascriptInterface(gm, com.zephyr.browser.userscripts.GmBridge.NAME)
            }
            wv.setDownloadListener { url, userAgent, contentDisposition, mime, size ->
                onDownloadRequested(url, userAgent, contentDisposition, mime, size)
            }
            // v1.7.5 (user: «при переводе страница на секунду становится белой»):
            // the WebView paints ITS OWN background before any page content — a
            // white base flashed through on every dark-page navigation and during
            // translation. The base now follows the effective page appearance.
            wv.setBackgroundColor(PageTheme.baseColor(tabs.effectiveAppearance(tab), tab.incognito))
            // v1.7.14 (user: «долгий тап по слову в Гугле не выделяет текст»):
            // on editable fields hitTestResult returns EDIT_TYPE (not UNKNOWN),
            // so the old "type != UNKNOWN → consume" branch returned true while
            // showContextMenu() bailed on its null extra — the native selection
            // flow never ran. Consume ONLY when we truly have a link/image.
            wv.setOnLongClickListener { view ->
                val hit = (view as WebView).hitTestResult
                val t = hit.type
                val isLink = t == android.webkit.WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                    t == android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                val isImage = t == android.webkit.WebView.HitTestResult.IMAGE_TYPE ||
                    t == android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                if ((isLink || isImage) && !hit.extra.isNullOrBlank()) {
                    com.zephyr.browser.ui.Haptics.longPress(view)
                    showContextMenu(view, hit)
                    true
                } else false   // EDIT/UNKNOWN/… → native selection & paste keep working
            }
        }
    }

    // ---------------- navigation ----------------

    fun navigate(url: String) {
        hideUrlBarOverlay()
        // v1.9.27: a typed / pasted userscript link opens the install window
        if (tabs.current?.incognito != true && com.zephyr.browser.userscripts.ScriptInstaller.isUserScriptUrl(url)) {
            offerUserscriptInstall(url); return
        }
        val tab = tabs.current ?: tabs.newTab(Urls.DEFAULT_HOME, Prefs.alwaysIncognito)
        if (url == Urls.DEFAULT_HOME) {
            tab.pageUrlSnapshot = url
            tab.startUrl = url
            showHome()
            updateOmniboxForTab(tab)
            return
        }
        // v1.9.24 (user: «с главной открыл закладку, жму назад — открывается
        // википедия, которую смотрел до этого, а должна главная»): the page the
        // home screen covered stays in the WebView's history, so Back skipped the
        // home screen. It is now remembered as the step before the opened page.
        val covered = tab.webView?.takeIf { homeView.visibility == View.VISIBLE && it.url?.startsWith("http") == true }
        if (covered != null) {
            tab.homeSlot = covered.copyBackForwardList().currentIndex + 1
            tab.homeSlotUrl = url
            tab.homeSlotBack = tab.homeLink == TabManager.HOME_AFTER   // home BEFORE a first page: nothing behind it
        }
        tab.homeLink = TabManager.HOME_NONE   // v1.9.22: a new page replaces the home entry
        // v1.9.27 (user: «открыл гугл, нажал домой, на домашней жму Яндекс —
        // открывается гугл, сверху загрузка, потом яндекс»): the home screen
        // covers the tab's previous page, and hiding it at once uncovered that
        // page for the whole load. As in Chrome, the home screen now stays until
        // the new page has something to draw (onPageCommitVisible).
        if (covered != null) holdHomeFor(tab) else hideHome()
        val wv = tabs.ensureWebView(tab)
        wireWebView(wv, tab)
        // v1.7.6: offline archives load via file:// — file access is granted ONLY
        // for paths inside our own offline dir, never for arbitrary file URLs.
        //
        // v1.7.70: the assistant's own workspace joins that short list, so an
        // HTML mini-app it wrote can actually open. Still a whitelist of two
        // directories, not a switch: a page from the open web must never be
        // able to read the phone's files, which is why this is not simply
        // enabled in TabManager.
        if (url.startsWith("file://")) {
            val offline = File(filesDir, "offline").absolutePath
            val apps = File(com.zephyr.browser.ai.AiWorkspace.root(), "Apps").absolutePath
            if (url.contains(offline) || url.contains(apps)) {
                wv.settings.allowFileAccess = true
            }
        }
        attachPageView(wv)
        // v1.7.39: the offline case is reported by the error overlay itself
        // (see onMainFrameError) — no second banner competing with it.
        showOfflineNotice(false)
        wv.loadUrl(url)
        tab.pageUrlSnapshot = url
        updateOmniboxForTab(tab)
    }

    // ---------------- v1.9.22: one history for Back / Forward / gestures ----------------
    // The home screen is not a WebView page. It is kept as one virtual entry next
    // to the page the tab's WebView still holds (Tab.homeLink), so the Back
    // button, the edge swipes and the Forward button all walk the same history —
    // and returning to the page is a re-attach of the live WebView, never a reload.

    /** Shows again the live page the home screen covers. */
    private fun returnToPageUnderHome(tab: TabManager.Tab): Boolean {
        val url = tab.pageUnderHome ?: return false
        // after a restart the page is only remembered (savedUnder): load it
        val live = tab.webView?.url?.startsWith("http") == true
        tab.homeLink = TabManager.HOME_NONE
        tab.savedUnder = null
        tab.pageUrlSnapshot = url
        // another tab (the «Продолжить» card): selecting it shows the page now
        if (tabs.current !== tab) tabs.select(tab) else onTabSwitched(tab)
        if (!live) navigate(url)
        return true
    }

    /** @return false when the current tab has no step back (home is its first). */
    /** v1.9.23: the smart menu's navigation row — the very paths the toolbar uses. */
    fun navBack() { historyBack() }
    fun navForward() { historyForward() }
    fun navReload() { reload() }

    private fun historyBack(): Boolean {
        val tab = tabs.current ?: return false
        // v1.9.27: the home screen still waits for the page tapped on it — Back
        // cancels that load and stays home. (The WebView still stands on the page
        // home covers, so a plain WebView step went one page further back than that.)
        if (homeHeldFor === tab) { cancelHomeHold(tab); return true }
        // v1.9.23 (user: «из истории открываю ссылку, жму назад — попадаю на
        // главную, а не в историю»): as in Chrome, the panel is the step before
        // the page opened from it. The usual step is taken underneath, and the
        // panel slides up over it.
        val panel = panelBehind(tab) ?: return historyStep(tab)
        // v1.9.24 (user: «жму назад — до того как попаду в историю, мелькает
        // главный экран»): the step was taken first, so the home screen (the step
        // before a tab's first page) showed while the panel was still opening.
        // The panel opens now; the step is taken once this screen is hidden.
        stepUnderPanel = tab
        openPanel(panel)
        return true
    }

    /** v1.9.27: what Back to the other app leaves for when the window is hidden. */
    private var afterLeave: (() -> Unit)? = null

    private fun runAfterLeave() {
        val job = afterLeave ?: return
        afterLeave = null
        try { job() } catch (_: Exception) {}
    }

    /** The tab whose Back step waits until the panel covers the browser. */
    private var stepUnderPanel: TabManager.Tab? = null

    /** Takes the step [historyBack] left for when the browser is out of sight. */
    private fun takeStepUnderPanel() {
        val tab = stepUnderPanel ?: return
        stepUnderPanel = null
        if (tab in tabs.tabs) historyStep(tab)
    }

    /** The panel the current page was opened from, when Back leaves that page. */
    private fun panelBehind(tab: TabManager.Tab): String? {
        val panel = tab.returnPanel ?: return null
        if (tab.isHome || tab.fromApp || !Prefs.backToPanel) return null
        val idx = tab.webView?.copyBackForwardList()?.currentIndex ?: return null
        if (idx > tab.returnPanelIndex) return null
        tab.returnPanel = null
        return panel
    }

    private fun historyStep(tab: TabManager.Tab): Boolean {
        if (tab.isHome) {
            // home between two pages: Back goes to the page before it
            if (tab.homeLink == TabManager.HOME_BEFORE && atHomeSlot(tab, 0) && tab.homeSlotBack) {
                tab.webView?.let { try { it.onResume() } catch (_: Exception) {}; it.goBack() }
                return returnToPageUnderHome(tab)
            }
            return tab.homeLink == TabManager.HOME_AFTER && returnToPageUnderHome(tab)
        }
        val wv = tab.webView
        // the page opened from the home screen: home is the step before it
        if (atHomeSlot(tab, 0)) {
            goHome(TabManager.HOME_BEFORE)
            return true
        }
        if (wv != null && wv.canGoBack()) {
            try { wv.onResume() } catch (_: Exception) {}
            wv.goBack()
            return true
        }
        // v1.9.23: the first page of a link from another app — back to that app,
        // the tab closes as in Chrome (the home screen is not a step of it)
        if (tab.fromApp && Prefs.backToApp) {
            tab.fromApp = false
            // v1.9.23 (user: «вернулся в x.com, открываю браузер — а там совсем
            // другая, предыдущая страница»): closing the link's tab selected
            // whatever tab was next, so the browser reopened on a page the user
            // had not been on. It reopens on the home screen; an older page is
            // kept under it (Back / «Продолжить»), not shown.
            //
            // v1.9.27 (user's screen recording: «мерцает» — the home screen showed
            // for a moment on the way back to the messenger): the tab was closed and
            // the home screen drawn BEFORE leaving, so the leave animation carried
            // the home screen. The browser leaves first; the tab is closed once the
            // window is out of sight (onStop), with the page still on screen until then.
            afterLeave = {
                if (tab in tabs.tabs) {
                    if (tabs.tabs.size > 1) {
                        tabs.closeTab(tab)
                        val home = tabs.tabs.firstOrNull { it.isHome && it.incognito == tab.incognito }
                        when {
                            home != null -> tabs.select(home)
                            tabs.current?.isHome == false -> goHome(TabManager.HOME_AFTER)
                        }
                    } else if (tabs.current === tab) goHome(TabManager.HOME_NONE)
                }
            }
            if (!moveTaskToBack(true)) runAfterLeave()   // nothing to go back to: close it now
            return true
        }
        // the first page of the tab: the home screen is the step before it
        goHome(TabManager.HOME_BEFORE)
        return true
    }

    /** @return false when there is no step forward. */
    private fun historyForward(): Boolean {
        val tab = tabs.current ?: return false
        if (tab.isHome) {
            // home between two pages: Forward goes to the page opened from it
            if (tab.homeLink == TabManager.HOME_AFTER && atHomeSlot(tab, -1)) {
                tab.webView?.let { try { it.onResume() } catch (_: Exception) {}; it.goForward() }
                return returnToPageUnderHome(tab)
            }
            return tab.homeLink == TabManager.HOME_BEFORE && returnToPageUnderHome(tab)
        }
        // the page before home: Forward shows home again
        if (atHomeSlot(tab, -1) && tab.homeSlotBack) {
            goHome(TabManager.HOME_AFTER)
            return true
        }
        val wv = tab.webView ?: return false
        if (!wv.canGoForward()) return false
        try { wv.onResume() } catch (_: Exception) {}
        wv.goForward()
        return true
    }

    /** v1.9.24: whether the tab's WebView stands at its home slot (+[offset]) and
     *  the slot still holds the page that was opened from home. */
    private fun atHomeSlot(tab: TabManager.Tab, offset: Int): Boolean {
        val slot = tab.homeSlot
        if (slot < 1) return false
        val list = tab.webView?.copyBackForwardList() ?: return false
        if (list.currentIndex != slot + offset) return false
        val item = list.getItemAtIndex(slot)
        val ok = item != null && (item.originalUrl == tab.homeSlotUrl || item.url == tab.homeSlotUrl)
        if (!ok) { tab.homeSlot = -1; tab.homeSlotUrl = null }   // that entry was replaced
        return ok
    }

    /** [link]: how the home screen relates to the page it now covers — Home
     *  button: on top of it (Back returns); Back from the first page: before it. */
    fun goHome(link: Int = TabManager.HOME_AFTER) {
        // the user went home: the tab is theirs now, no longer the other app's link
        tabs.current?.fromApp = false
        tabs.current?.let { it.homeLink = if (it.webView?.url?.startsWith("http") == true) link else TabManager.HOME_NONE }
        // v1.9.23: the page as the user leaves it is the «Продолжить» card's preview
        tabs.current?.takeIf { !it.isHome && !it.incognito && !Prefs.alwaysIncognito && Prefs.homeSitePreviews &&
            homeView.visibility != View.VISIBLE && tabSwitcher.visibility != View.VISIBLE }
            ?.webView?.let { wv -> wv.url?.takeIf { it.startsWith("http") }?.let { SitePreviews.capture(wv, it, force = true) } }
        hideSuggestions()
        omniboxInput.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(omniboxInput.windowToken, 0)
        closeTabSwitcher()
        hideFindBar()
        // v1.7.4: leaving a page for the home screen also stops its sound — the
        // media of the page we are leaving is paused before the home shows.
        // v1.7.17: the FLOATING tab keeps playing (that is the whole point of the
        // mini window — surf + listen/watch at the same time).
        pauseAllMedia(except = floatingTab)
        chromeClient.hideCustomViewIfShown()
        navigate(Urls.DEFAULT_HOME)
        updateTranslateBar()   // the home screen has no translation; the page keeps it for Back
    }

    /** v1.7.4: pauses every <video>/<audio> element in every live tab. Runs from
     *  onPause() (leaving the app) and goHome() — WebView.onPause() alone does
     *  not stop HTML5 media playback, so YouTube kept sounding in the background.
     *  v1.7.10 FIX 1a (user: «смотрю киного фильм, жму на дом — играет видео и
     *  звук, хотя я на домашней уже!»): the old script only touched the TOP
     *  document — kinogo-style players live in SAME-ORIGIN IFRAMES and/or
     *  auto-resume right after the pause event. [pauseMediaJs] now pauses media
     *  in the top document AND inside every reachable iframe, disables autoplay
     *  so a player cannot resurrect itself, and still pokes the YouTube
     *  #movie_player API (top document and iframes). */
    private fun pauseAllMedia(except: TabManager.Tab? = null) {
        try {
            val js = pauseMediaJs()
            for (t in tabs.tabs) {
                // v1.7.17: the floating player's media keeps playing when the
                // browser itself pauses things (home screen / background pass) —
                // only LEAVING THE APP (onPause default) pauses everything.
                if (except != null && t === except) continue
                val wv = t.webView ?: continue
                try { wv.evaluateJavascript(js, null) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    /** v1.7.10 FIX 1a: the media-pause script (see [pauseAllMedia]). */
    private fun pauseMediaJs(): String =
        "(function(){try{" +
            "function zp(d){try{var m=d.querySelectorAll('video,audio');" +
            "for(var i=0;i<m.length;i++){try{m[i].pause();" +
            "if(m[i].tagName==='VIDEO')m[i].autoplay=false;}catch(e){}}}catch(e){}}" +
            "zp(document);" +
            "try{var fr=document.querySelectorAll('iframe');" +
            "for(var j=0;j<fr.length;j++){" +
            "try{zp(fr[j].contentDocument);}catch(e){}" +
            "try{var d2=fr[j].contentDocument;if(d2){var mp=d2.getElementById('movie_player');" +
            "if(mp&&mp.pauseVideo)mp.pauseVideo();}}catch(e){}}" +
            "}catch(e){}" +
            "try{var p=document.getElementById('movie_player');" +
            "if(p&&p.pauseVideo)p.pauseVideo();}catch(e){}" +
            "}catch(e){}})();"

    // v1.7.10 FIX 1b: pending delayed second media-pause pass (see suspendBackgroundMedia)
    private var suspendMediaSecondPass: Runnable? = null

    /** v1.7.10 FIX 1b: the home screen is OPAQUE and covers every tab, but the
     *  WebViews behind it stay alive — after the first JS pass kinogo-style
     *  players either sat in iframes or auto-resumed on a timer and kept sounding.
     *  Called whenever the home screen becomes visible:
     *    1. re-runs [pauseAllMedia] (iframe-aware now),
     *    2. calls wv.onPause() on EVERY tab's WebView (home covers them all),
     *    3. posts a delayed (1200 ms) second JS pass for tabs that are STILL not
     *       visible — kills players that resurrect themselves after the pause.
     *  [attachPageView]/onPageStarted/onBackPressed resume a WebView the moment
     *  its page becomes visible again; [onDestroy] drops the pending pass. */
    private fun suspendBackgroundMedia() {
        // v1.7.17: the floating player is ON SCREEN (its overlay sits above the
        // home view) — its media and its WebView stay live.
        pauseAllMedia(except = floatingTab)
        try {
            for (t in tabs.tabs) {
                if (t === floatingTab) continue   // v1.7.17: keep the floated WebView running
                val wv = t.webView ?: continue
                try { wv.onPause() } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        suspendMediaSecondPass?.let { main.removeCallbacks(it) }
        val secondPass = Runnable {
            suspendMediaSecondPass = null
            try {
                val js = pauseMediaJs()
                for (t in tabs.tabs) {
                    if (isTabPageVisibleNow(t)) continue   // never pause what's on screen
                    val wv = t.webView ?: continue
                    try { wv.evaluateJavascript(js, null) } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
        }
        suspendMediaSecondPass = secondPass
        main.postDelayed(secondPass, 1200)
    }

    /** v1.7.10 FIX 1b: is this tab's page actually on screen right now? Home and
     *  the tab switcher cover all pages; a fullscreen video IS the current tab's
     *  page (its player must not be paused by the background pass). */
    private fun isTabPageVisibleNow(t: TabManager.Tab): Boolean {
        if (t === floatingTab) return true   // v1.7.17: the floating overlay IS on screen
        if (t !== tabs.current) return false
        if (t === homeHeldFor) return true   // v1.9.27: its page is about to show
        if (fullscreenContainer.visibility == View.VISIBLE) return true
        if (homeView.visibility == View.VISIBLE) return false
        if (tabSwitcher.visibility == View.VISIBLE) return false
        return true
    }

    private fun reload() {
        tabs.current?.webView?.reload()
            ?: tabs.current?.let { navigate(it.pageUrlSnapshot) }
    }

    private fun stopLoading() {
        tabs.current?.webView?.stopLoading()
    }

    private fun showHome() {
        // v1.6.0 FLASH FIX: the home view sits ON TOP of webContainer, and the old
        // Anim.fadeIn(homeView, 120) made it semi-transparent for 120 ms — the page
        // behind (e.g. YouTube) showed through right after pressing the home button
        // ("мелькает youtube"). The home view is now OPAQUE from the very first frame;
        // the motion moved INSIDE it (HomePageView.animateContentIn animates the
        // content column over an opaque background — nothing can bleed through).
        homeHeldFor = null   // v1.9.27: home asked for again — no longer waiting on a page
        homeView.alpha = 1f
        homeView.animate().cancel()
        homeView.visibility = View.VISIBLE
        homeView.reload()
        homeView.animateContentIn()
        // v1.7.10 FIX 1b: the home screen covers EVERY tab — suspend all the
        // WebViews behind it (JS pause + onPause + delayed second pass for
        // auto-resuming kinogo-style players; see suspendBackgroundMedia).
        suspendBackgroundMedia()
        applyNavBarColor()
        refreshSiteColor(animate = false)
    }

    /** v1.9.27: the tab whose new page the home screen waits for (see navigate). */
    private var homeHeldFor: TabManager.Tab? = null

    private fun holdHomeFor(tab: TabManager.Tab) {
        homeHeldFor = tab
        // the cancelled pause pass would otherwise stop media of the arriving page
        suspendMediaSecondPass?.let { main.removeCallbacks(it) }
        suspendMediaSecondPass = null
    }

    /** v1.9.27: the held page drew its first frame (or ended / failed) — show it. */
    private fun releaseHome() {
        if (homeHeldFor != null && homeHeldFor === tabs.current) hideHome()
        homeHeldFor = null
    }

    fun onPageCommitVisible() = releaseHome()

    /** v1.9.27: the page tapped on home will not show (Back, a download): the tab is
     *  home again, over the page it covered before. */
    private fun cancelHomeHold(tab: TabManager.Tab) {
        val wv = tab.webView
        goHome(TabManager.HOME_AFTER)   // showHome() ends the hold
        try { wv?.stopLoading() } catch (_: Exception) {}
    }

    private fun hideHome() {
        homeHeldFor = null
        homeView.visibility = View.GONE
        applyNavBarColor()
        refreshSiteColor(animate = false)
    }

    /**
     * v1.7.8 FIX (user: «жест свайпом вниз для обновления срабатывает даже если
     * снизу тяну вверх — срабатывает по всей траектории сверху вниз»). The plain
     * SwipeRefreshLayout only checks "can the child scroll up" — pages that
     * scroll inside inner containers (body fixed, div scrolls) always report
     * "at top", so ANY touch could start a refresh, even an upward one.
     * [SmartPullRefresh] additionally requires:
     *  - the page must be at top AT THE MOMENT THE TOUCH STARTS, and
     *  - the FIRST significant vertical movement of the gesture must be DOWNWARD.
     * Scrolling up first disarms the gesture for the whole touch, so a
     * bottom-of-page pull-up can never trigger a refresh.
     *
     * v1.7.15 (user: «на сайте чата потянуть вверх уже срабатывает обновление
     * страницы вместо прокрутки»): inner-container scroll pages now report
     * their state via Scripts.SCROLL_GATE (ZephyrBridge.reportScroll →
     * [MainActivity.pageInnerScroll]); the gesture is disarmed when any
     * ancestor of the touched element or the page itself is scrolled — a
     * mid-chat pull-up scrolls the chat instead of refreshing the page.
     *
     * v1.7.16 (user: «чуть приподнять вверх и вниз, потом опять вверх, очень
     * деликатно не отпуская тач — иначе обновление. На Гугл норм»): the
     * SCROLL_GATE report is ASYNC — the touchstart report lands a few ms
     * AFTER ACTION_DOWN already latched `armed`, so the value read at DOWN
     * was from the PREVIOUS touch (e.g. a tap on the chat input that sits
     * OUTSIDE the scroller → stale false → refresh armed on a scrolled
     * chat). The gate is therefore RE-CHECKED on every ACTION_MOVE and
     * disarms ONE-WAY (never re-arms mid-gesture): once the page reports
     * inner scroll, the whole remaining gesture belongs to the page. The
     * direction decision also stopped being hair-trigger: a deliberate
     * DOWNWARD pull needs 24dp of travel AND 1.5× vertical dominance (an
     * accidental diagonal dip while starting an upward scroll can no
     * longer arm the refresh), while UP still decides at 12dp so real
     * scrolling is never delayed.
     */
    private class SmartPull(private val act: MainActivity, val web: WebView) :
        androidx.swiperefreshlayout.widget.SwipeRefreshLayout(act) {
        private var armed = false
        private var firstDir = 0   // 0 unknown, 1 down, -1 up
        private var downY = 0f
        private var downX = 0f

        override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    // v1.7.15: !pageInnerScroll — the SCROLL_GATE JS says the
                    // page/element chain is scrolled inside → never arm here
                    armed = !web.canScrollVertically(-1) && !act.pageInnerScroll
                    firstDir = 0
                    downY = ev.rawY; downX = ev.rawX
                    return super.onInterceptTouchEvent(ev)   // let SRL record its own down
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    // v1.7.16 (user: «чуть приподнять вверх и вниз — очень
                    // деликатно, иначе обновление»): the SCROLL_GATE report
                    // is ASYNC — it can land a few ms AFTER ACTION_DOWN
                    // latched `armed` (the value read at DOWN was from the
                    // PREVIOUS touch, e.g. on the chat input outside the
                    // scroller). Re-check on every MOVE and disarm ONE-WAY
                    // (never re-arm mid-gesture): if the page now reports
                    // inner scroll, this whole gesture belongs to the page.
                    if (act.pageInnerScroll) { armed = false; firstDir = -1 }
                    if (firstDir == 0) {
                        val dy = ev.rawY - downY
                        val dx = kotlin.math.abs(ev.rawX - downX)
                        // v1.7.16: a deliberate DOWNWARD pull now needs 24dp
                        // of travel AND 1.5× vertical dominance (an accidental
                        // diagonal dip while starting an upward scroll can no
                        // longer arm the refresh); UP still decides at 12dp so
                        // real scrolling is never delayed.
                        if (dy > dp(24) || dy < -dp(12)) firstDir = if (dy > 0 && dy > dx * 1.5f) 1 else -1
                    }
                }
            }
            if (!armed || firstDir < 0) return false
            return super.onInterceptTouchEvent(ev)
        }

        /** v1.9.23: the page's inner-scroll report is async — if it says «scrolled»
         *  after the pull was already taken over, lifting the finger cancels the
         *  pull instead of reloading the page. */
        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_UP && act.pageInnerScroll) {
                val cancel = android.view.MotionEvent.obtain(ev).apply { action = android.view.MotionEvent.ACTION_CANCEL }
                val r = super.onTouchEvent(cancel)
                cancel.recycle()
                return r
            }
            return super.onTouchEvent(ev)
        }

        private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
    }

    private fun attachPageView(wv: WebView) {
        // v1.7.15: fresh-page assumption until SCROLL_GATE reports the real
        // inner-container scroll state (a tab switch to an already-loaded,
        // scrolled-inside page must not keep the previous page's state).
        pageInnerScroll = false
        val curParent = wv.parent as? ViewGroup
        val srl: SwipeRefreshLayout = if (curParent is SwipeRefreshLayout) curParent else {
            // v1.7.18 FIX (user: «жму раскрыть… выдает ошибку
            // illegalstateexception и вкладка пустая»): a WebView floated in the
            // mini window still hangs in the (orphaned) floating window — adding
            // it to a SmartPull then threw "child already has a parent". Release
            // ANY non-SRL parent before wrapping.
            curParent?.removeView(wv)
            SmartPull(this, wv).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                setOnChildScrollUpCallback { _, _ -> wv.canScrollVertically(-1) }
                setOnRefreshListener {
                    com.zephyr.browser.ui.Haptics.confirm(this)
                    reload()
                    postDelayed({ isRefreshing = false }, 1500)
                }
                addView(wv, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
        }
        srl.isEnabled = Prefs.pullToRefresh
        if (srl.parent == null) webContainer.addView(srl)
        // v1.7.10 FIX 1c: the home screen leaves every WebView suspended
        // (suspendBackgroundMedia) — the page being attached is on screen again
        // and MUST resume, or it would stay frozen (no JS timers, no media, no
        // rendering). Covers navigate() and onTabSwitched's page branch; the
        // popups too (they select a tab → attachPageView).
        try { wv.onResume() } catch (_: Exception) {}
        // v1.7.15: tab switch to an already-loaded page — the gate script did
        // not run again on its own (no fresh onPageFinished), so re-arm it;
        // the initial rep(document.body) reports the current scroll state.
        try { wv.evaluateJavascript(Scripts.SCROLL_GATE, null) } catch (_: Exception) {}
    }

    fun currentTabForThreads(): TabManager.Tab? = tabs.current

    fun lastKnownPageUrl(): String = tabs.current?.pageUrlSnapshot ?: ""

    // ---------------- WebViewClient callbacks (UI thread) ----------------

    fun handleUrlLoading(view: WebView, uri: Uri): Boolean {
        val url = uri.toString()
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme == "http" || scheme == "https") {
            // v1.9.27: Greasy Fork's «Install» — a userscript, offered for installing
            if (com.zephyr.browser.userscripts.ScriptInstaller.isUserScriptUrl(url)) {
                offerUserscriptInstall(url); return true
            }
            return maybeAppLink(url)
        }
        if (browserClient.isExternalScheme(uri)) {
            handleExternal(uri)
            return true
        }
        return false
    }

    /** v1.7.5 (user: «выбираю открыть в браузере — окно спрашивает ещё раз»):
     *  hosts the user opened IN THE BROWSER this session. Picking "Открыть в
     *  браузере" memorizes the host until the app restarts, so the redirect chain
     * right after the choice (youtube.com → consent.youtube.com / m.youtube.com)
     * can no longer re-trigger the ask-dialog a second time. */
    private val appLinkSessionBrowser = HashSet<String>()

    private fun maybeAppLink(url: String): Boolean {
        if (Prefs.openInApps == 1) return false
        val host = Urls.domainOf(url)
        if (host.isEmpty()) return false
        // v1.7.5: browser chosen for this host (or a parent) this session → straight to the WebView
        if (appLinkSessionBrowser.any { host == it || host.endsWith(".$it") }) return false
        // always hosts
        for (h in Prefs.appLinkAlways) {
            if (host == h || host.endsWith(".$h")) {
                launchExternalFor(url)
                return true
            }
        }
        for (h in Prefs.appLinkNever) {
            if (host == h || host.endsWith(".$h")) return false
        }
        val curated = browserClient.isCuratedAppHost(host, url)
        val handler = browserClient.findAppHandler(url)
        if (curated || handler != null) {
            if (Prefs.openInApps == 2) {
                launchExternalFor(url)
                return true
            }
            showOpenInAppDialog(url, host, handler)
            return true
        }
        return false
    }

    private fun launchExternalFor(url: String): Boolean {
        val uri = Uri.parse(url)
        val pair = browserClient.externalIntent(uri) ?: return false
        return try {
            startActivity(pair.first)
            true
        } catch (e: android.content.ActivityNotFoundException) {
            val fb = pair.second
            if (fb != null) {
                navigate(fb)
                true
            } else {
                Toast.makeText(this, R.string.app_not_found, Toast.LENGTH_SHORT).show()
                false
            }
        }
    }

    private fun showOpenInAppDialog(url: String, host: String, pkg: String?) {
        val appLabel = try {
            pkg?.let { packageManager.getApplicationLabel(packageManager.getApplicationInfo(it, 0)).toString() }
        } catch (_: Exception) { null } ?: getString(R.string.external_app)
        val box = CheckBox(this).apply {
            text = getString(R.string.dont_ask_again)
            setPadding(dp(8), dp(8), dp(8), 0)
        }
        ZDialogBuilder(this)
            .setTitle(getString(R.string.open_in_app_title, host))
            .setMessage(getString(R.string.open_in_app_msg, appLabel))
            .setView(box)
            .setPositiveButton(R.string.always) { _, _ ->
                Prefs.toggleAppLinkAlways(host, true)
                launchExternalFor(url)
            }
            .setNegativeButton(R.string.open_once) { _, _ -> launchExternalFor(url) }
            .setNeutralButton(R.string.open_in_browser) { _, _ ->
                if (box.isChecked) Prefs.toggleAppLinkNever(host, true)
                else appLinkSessionBrowser.add(host)   // v1.7.5: session memory — no re-ask
                navigate(url)
            }
            .show()
    }

    private fun handleExternal(uri: Uri) {
        val pair = browserClient.externalIntent(uri) ?: return
        try {
            startActivity(pair.first)
        } catch (_: Exception) {
            // FIX (user: Play page → "open in app" → the microG Companion page
            // opened instead of the app). Play pages pin their intent:// links
            // to com.android.vending. When that package is missing or cannot
            // handle the link (microG Companion, no Play Store), the fallback
            // below opened market://details?id=com.android.vending — the store
            // page of the PLAY STORE itself, the real app id lost. First try
            // the very same link unpinned: any app that handles it (alternative
            // stores for market://details?id=<app>) gets it via the chooser.
            if (pair.first.`package` != null) {
                val unpinned = Intent(pair.first).setPackage(null)
                try {
                    startActivity(unpinned)
                    return
                } catch (_: Exception) {}
            }
            if (pair.second != null) {
                navigate(pair.second!!)
            } else {
                // try market for package of intent://
                val pkg = pair.first.`package`
                    ?: (pair.first.getStringExtra("browser_fallback_url")?.let { null })
                if (pkg != null) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
                        return
                    } catch (_: Exception) {}
                }
                Toast.makeText(this, R.string.app_not_found, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun onPageStarted(url: String) {
        // v1.7.15: new page = fresh scroll state until SCROLL_GATE reports
        // (see pageInnerScroll / SmartPull)
        pageInnerScroll = false
        hideUrlBarOverlay()
        hideError()
        // v1.9.23 (user: «вышел из аккаунта, вернулся на логин — отпечаток не
        // выходит»): the «one autofill prompt per page» key lasts one page load
        autofillPromptKey = null
        val tab = tabs.current ?: return
        val underHome = homeCovers(tab)
        if (!underHome) tab.pageUrlSnapshot = url
        // v1.9.23: a new page has no translation — the flag used to outlive the
        // page, and «Перевести» on the next page tried to restore instead
        tab.translated = false
        tab.translating = false
        tab.translationTarget = ""
        tab.translateBarClosed = false
        updateTranslateBar()
        if (url != Urls.DEFAULT_HOME && !underHome) {
            tab.homeLink = TabManager.HOME_NONE   // v1.9.22: a page replaced the home entry
            // v1.7.10 FIX 1c: back/forward from the home screen drives the current
            // WebView DIRECTLY (goBack/goForward — attachPageView never runs on
            // that path), so a WebView the home screen left suspended must be
            // resumed right here or the returning page would be frozen.
            if (homeView.visibility == View.VISIBLE) {
                tab.webView?.let { wv -> try { wv.onResume() } catch (_: Exception) {} }
            }
            if (homeHeldFor !== tab) hideHome()   // v1.9.27: held until the page draws
        }
        if (!underHome) {
            updateOmniboxForTab(tab)
            updateSecurityIcon()
            loadFaviconFor(url)
        }
        val wv = tab.webView ?: return
        // v1.7.5: per-site appearance + per-site JS/images/popups are re-evaluated
        // on EVERY page start — navigating wikipedia→youtube now swaps the look.
        tabs.applySettingsFor(wv, tab)
        wv.evaluateJavascript(Scripts.BRIDGE, null)
        // v1.7.7: the inline translator must exist before the user taps «Перевести»
        // (it defines window.__zephyrTranslate / TrRestore / TrCb page-side).
        wv.evaluateJavascript(Scripts.PAGE_TRANSLATOR, null)
        if (Prefs.blockWebRTC) wv.evaluateJavascript(Scripts.BLOCK_WEBRTC, null)
        if (Prefs.doNotTrack) wv.evaluateJavascript(Scripts.DO_NOT_TRACK, null)
        // v1.7.2: userscript engine (Tampermonkey-style) — kick off the async script
        // cache on the first navigation, then inject scripts whose run-at is
        // document-start. Fully-qualified name: this file's import block is not
        // part of the allowed edit surface. Incognito tabs are skipped.
        com.zephyr.browser.userscripts.ScriptInjector.ensureLoaded(applicationContext)
        if (!tab.incognito) {
            com.zephyr.browser.userscripts.ScriptInjector.injectFor(url, "document-start")
                .takeIf { it.isNotEmpty() }?.let { wv.evaluateJavascript(it, null) }
        }
        // v1.7.3: YT adblock hooks MUST run before page scripts. v1.9.26: they are a
        // document-start script (TabManager); this late copy only serves WebViews
        // without document-start scripts. The script asks itself whether to run.
        if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            wv.evaluateJavascript(Scripts.YT_ADBLOCK, null)
        }
    }

    fun onPageFinished(view: WebView, url: String) {
        releaseHome()   // v1.9.27: a page that never reported a visible commit
        val tab = tabs.current ?: return
        val underHome = homeCovers(tab)
        if (!underHome) tab.pageUrlSnapshot = url
        scheduleSessionSave()   // v1.9.22: crash recovery has a fresh session
        if (url != Urls.DEFAULT_HOME && url != "about:blank") {
            recordHistory(url, tab.title.ifEmpty { url })
        }
        // v1.4.2 FIX 5: after a saveState restore the scroll offset is NOT part of the
        // bundle — put the tab back exactly where the user left it (once per restore).
        if (tab.pendingScrollRestore) {
            tab.pendingScrollRestore = false
            if (tab.scrollY > 0) {
                val y = tab.scrollY
                view.post { view.scrollTo(0, y) }
                // lazy/SPA pages grow after onPageFinished — apply once more when content is taller
                view.postDelayed({ if (kotlin.math.abs(view.scrollY - y) > 40) view.scrollTo(0, y) }, 600)
            }
        }
        if (!underHome) {
            updateOmniboxForTab(tab)
            updateSecurityIcon()
            loadFaviconFor(url)
        }
        AdBlockManager.flushBlocked()
        // v1.9.24: the page reports its bottom color itself (NavColor.HOOK, at
        // document start); this only covers WebViews without document-start scripts
        if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            view.evaluateJavascript(NavColor.HOOK, null)
            view.evaluateJavascript(PageTheme.HOOK, null)
        }
        // v1.9.21: snapshot for the home cards — only while the page is really on
        // screen (not under home / the switcher / fullscreen), never private
        // v1.9.23 (user: «на google … в превю нету, стоит буква G»): SPA sites
        // (Google search/images) change the address without a new load, so the
        // old `view.url == url` check skipped them — the snapshot now goes under
        // the address the page has at that moment
        if (!tab.incognito && !Prefs.alwaysIncognito && Prefs.homeSitePreviews) view.postDelayed({
            val now = view.url
            if (tabs.current === tab && now != null && now.startsWith("http") && homeView.visibility != View.VISIBLE &&
                tabSwitcher.visibility != View.VISIBLE && fullscreenContainer.visibility != View.VISIBLE)
                SitePreviews.capture(view, now)
        }, 1200)
        // inject page appearance + element hiding + favicon sniff
        val appearance = tabs.effectiveAppearance(tab)
        Scripts.appearanceCss(appearance).takeIf { it.isNotEmpty() }?.let { view.evaluateJavascript(it, null) }
        if (Prefs.adBlockMode > 0) {
            val css = AdBlockManager.elementHideCss(url)
            if (css.isNotEmpty()) {
                view.evaluateJavascript("(function(){try{var s=document.createElement('style');s.textContent=" +
                    JSONObject.quote(css) + ";(document.head||document.documentElement).appendChild(s);}catch(e){}})();", null)
            }
        }
        // v1.5.1: YouTube ad blocker — video ads share googlevideo.com hosts with real
        // content (network filters would break playback), so YT gets a dedicated JS
        // layer: CSS hiding + skip-clicking + fast-forward, behind its own toggle.
        // v1.7.3: Scripts.YT_ADBLOCK (v3) moved to onPageStarted — its fetch/XHR
        // empty-VAST hooks + JSON.parse surgery must precede every page script;
        // only the SponsorBlock injection below remains at document-idle.
        if (Prefs.adBlockMode > 0 && Prefs.youtubeAdBlock) {
            val host = Urls.domainOf(url).removePrefix("www.")
            val whitelisted = Prefs.adBlockWhitelist.any { host == it || host.endsWith(".$it") }
            if (!whitelisted && (host == "youtube.com" || host.endsWith(".youtube.com") ||
                host == "youtu.be" || host == "music.youtube.com")) {
                // v1.7.2: SponsorBlock — skip sponsored segments inside the video
                // (sponsor.ajay.app community database; acts only on watch pages).
                // Categories come from the user's Settings → AdBlock → SponsorBlock
                // toggles; all-off → no injection at all.
                Scripts.sponsorBlockJs(Prefs.sbSponsor, Prefs.sbSelfpromo, Prefs.sbInteraction, Prefs.sbIntro)
                    .takeIf { it.isNotEmpty() }?.let { view.evaluateJavascript(it, null) }
            }
        }
        // v1.7.2: userscript engine — run-at document-end and document-idle (the
        // default phase). onPageFinished ≈ idle; end runs right before it so
        // both timings stay Tampermonkey-compatible. Incognito tabs are skipped.
        if (!tab.incognito) {
            com.zephyr.browser.userscripts.ScriptInjector.injectFor(url, "document-end")
                .takeIf { it.isNotEmpty() }?.let { view.evaluateJavascript(it, null) }
            com.zephyr.browser.userscripts.ScriptInjector.injectFor(url, "document-idle")
                .takeIf { it.isNotEmpty() }?.let { view.evaluateJavascript(it, null) }
        }
        view.evaluateJavascript(Scripts.FAVICON_SNIFF, null)
        // v1.7.6: a finished page clears the pull-to-refresh spinner
        (view.parent as? SwipeRefreshLayout)?.isRefreshing = false
        if (!tab.incognito && !Prefs.alwaysIncognito) {
            view.evaluateJavascript(Scripts.FORM_WATCHER, null)
            view.evaluateJavascript(Scripts.PAYMENT_WATCHER, null)
            // v1.7.0: card SAVE watcher — Luhn-valid PAN submitted → "Сохранить карту?" offer
            view.evaluateJavascript(Scripts.CARD_SAVE, null)
            // v1.5.1: identity-form watcher → autofill PROFILE offer (name/email/phone/…)
            view.evaluateJavascript(Scripts.IDENTITY_WATCHER, null)
            // v1.4.2 FIX 7: the old SILENT maybeAutofill() call was removed — filling saved
            // credentials now goes exclusively through the gated flow:
            // password-field focus → chip dialog → biometric/PIN → inject.
        }
        if (tab.desktop) view.evaluateJavascript(Scripts.DESKTOP_VIEWPORT, null)
        // v1.7.7: Stylus-like user CSS for this domain + the video sniffer hook.
        // The style is cached per-host (same pattern as domain settings); the sniffer
        // hooks src setters + fetch/XHR for m3u8/mp4/webm and reports via the bridge.
        injectSiteStyle(view, url)
        if (Prefs.videoSniffer) view.evaluateJavascript(Scripts.MEDIA_SNIFFER, null)
        // v1.7.15: scroll-state gate for pull-to-refresh — UNCONDITIONAL (not
        // pref-gated): SmartPull needs the inner-container scroll state on
        // every page, chat SPAs first of all (see pageInnerScroll).
        try { view.evaluateJavascript(Scripts.SCROLL_GATE, null) } catch (_: Exception) {}
        updateTabCounter()
    }

    // ---------------- v1.7.7: site styles (Stylus-like) ----------------

    /** host → user CSS (enabled only); refreshed async like the domain-settings cache. */
    @Volatile private var styleCache = mapOf<String, String>()

    fun refreshSiteStylesAsync() {
        val ctx = applicationContext
        ioScope.launch {
            try {
                val map = HashMap<String, String>()
                for (s in ctx.db.siteStyleDao().allOnce()) {
                    if (s.enabled && s.css.isNotBlank()) map[s.domain] = s.css
                }
                styleCache = map
            } catch (_: Exception) {}
        }
    }

    private fun injectSiteStyle(view: WebView, url: String) {
        val host = Urls.domainOf(url).removePrefix("www.")
        if (host.isEmpty()) return
        val css = styleCache[host] ?: return
        view.evaluateJavascript("(function(){try{" +
            "var s=document.getElementById('__zephyrUserStyle');" +
            "if(!s){s=document.createElement('style');s.id='__zephyrUserStyle';" +
            "(document.head||document.documentElement).appendChild(s);}" +
            "s.textContent=" + JSONObject.quote(css) + ";" +
            "}catch(e){}})();", null)
    }

    /** Menu → «Стили сайта»: editor sheet for the current domain. */
    fun openSiteStyles() {
        val tab = tabs.current ?: return
        val url = tab.webView?.url ?: tab.pageUrlSnapshot
        val host = Urls.domainOf(url).removePrefix("www.")
        if (host.isEmpty()) {
            Toast.makeText(this, R.string.styles_need_site, Toast.LENGTH_SHORT).show()
            return
        }
        ioScope.launch {
            val existing = try { db.siteStyleDao().byDomain(host) } catch (_: Exception) { null }
            main.post { MenuSheets.showSiteStyleEditor(this@MainActivity, host, existing?.css ?: "") }
        }
    }

    /** Called by the style editor sheet: persists + live-applies the CSS. */
    fun saveSiteStyle(domain: String, css: String, enabled: Boolean, apply: Boolean) {
        ioScope.launch {
            try {
                if (css.isBlank()) db.siteStyleDao().delete(domain)
                else db.siteStyleDao().insert(com.zephyr.browser.db.SiteStyleEntity(
                    domain = domain, css = css, enabled = enabled))
            } catch (_: Exception) {}
            refreshSiteStylesAsync()
        }
        if (apply) {
            val wv = tabs.current?.webView ?: return
            // removal path: strip the tag, else inject/refresh
            if (css.isBlank() || !enabled) {
                wv.evaluateJavascript("(function(){try{var s=document.getElementById('__zephyrUserStyle');if(s)s.remove();}catch(e){}})();", null)
            } else {
                injectSiteStyle(wv, tabs.current?.webView?.url ?: tabs.current?.pageUrlSnapshot ?: "")
            }
        }
    }

    // ---------------- v1.7.7→v1.7.9: video sniffer ----------------

    /** Parsed media candidates found on the current page (deduped; the sheet
     *  re-sorts them for display). v1.7.9: adaptive (video-only / audio-only)
     *  YouTube streams are kept too — the sheet muxes video+audio on download. */
    private val foundMedia = ArrayDeque<SniffedMedia>()

    /** v1.7.15 (user: «на сайте чата потянуть вверх уже срабатывает обновление
     *  страницы вместо прокрутки — всё зависит от сайта»): SPA pages (z.ai chat
     *  etc.) scroll INSIDE inner containers, so the WebView itself always
     *  reports "at top" and SmartPull's canScrollVertically(-1) check armed the
     *  refresh while the chat history was scrolled mid-way. Scripts.SCROLL_GATE
     *  (injected on every page finish + attach) reports via
     *  ZephyrBridge.reportScroll whether the page itself or any ancestor of the
     *  touched element is scrolled — SmartPull then refuses to arm. Fresh-page
     *  assumption (false) until the JS reports otherwise. */
    @Volatile private var pageInnerScroll = false

    /** v1.7.14: belt-and-braces reopen cap for the self-refreshing video sheet
     *  (native dedupe already makes reopen loops impossible — the probe adds
     *  nothing new the second time, so foundMedia stops growing). */
    private var videoSheetReopens = 0

    /** YouTube itags that carry BOTH audio+video (progressive). */
    private val YT_MUXED = mapOf(
        18 to "360p", 22 to "720p", 37 to "1080p", 35 to "480p", 34 to "360p", 36 to "240p")

    /** v1.7.9: adaptive VIDEO-only itags → quality label (kind=1; the audio
     *  track is muxed in on download). Modern YouTube serves everything above
     *  360p ONLY like this — rejecting these itags is exactly why the sheet
     *  used to find "nothing" on current watch pages. */
    private val YT_VIDEO = mapOf(
        133 to "240p", 134 to "360p", 135 to "480p", 136 to "720p", 137 to "1080p",
        160 to "144p", 242 to "360p", 243 to "480p", 244 to "480p", 247 to "720p",
        248 to "1080p", 271 to "1440p", 313 to "2160p",
        298 to "720p60", 299 to "1080p60", 302 to "720p60", 303 to "1080p60",
        308 to "1440p60", 315 to "2160p60")

    /** v1.7.9: adaptive AUDIO-only itags → bitrate label (kind=2). */
    private val YT_AUDIO = mapOf(
        139 to "48 kbps", 140 to "128 kbps", 258 to "160 kbps", 256 to "192 kbps")

    /** v1.7.9: the shared audio track that adaptive (video-only) rows download
     *  together with their video stream — itag 140 preferred, then 139/258. */
    @Volatile private var bestAudioUrl: String? = null

    /** v1.7.9: YouTube itag of a googlevideo URL (null for everything else). */
    private fun ytItagOf(url: String): Int? = try {
        val u = Uri.parse(url)
        if (u.host?.lowercase()?.endsWith("googlevideo.com") == true)
            u.getQueryParameter("itag")?.toIntOrNull() else null
    } catch (_: Exception) { null }

    /** Preference rank of an audio-only googlevideo URL for the mux download. */
    private fun audioRank(url: String): Int = when (ytItagOf(url)) {
        140 -> 4; 139 -> 3; 258 -> 3; 256 -> 2; else -> 0
    }

    /**
     * v1.7.9: MSE players fetch googlevideo files in RANGE CHUNKS — the same
     * itag shows up as many different URLs (...&range=0-9999&...). Dropping the
     * range param turns a chunk URL back into the FULL-file URL (everything
     * else stays byte-for-byte identical, so signatures keep working).
     */
    private fun stripRangeParam(url: String): String {
        try {
            if (!url.contains("range=")) return url
            val q = url.indexOf('?')
            if (q < 0) return url
            val base = url.substring(0, q)
            val params = url.substring(q + 1).split('&')
                .filter { it.isNotEmpty() && !it.startsWith("range=") }
            return if (params.isEmpty()) base else base + "?" + params.joinToString("&")
        } catch (_: Exception) { return url }
    }

    /** Bridge entry — the page reported a playable/streamable media URL. */
    private fun onMediaFoundInternal(rawUrl: String) {
        if (rawUrl.length < 8 || !rawUrl.startsWith("http")) return
        // v1.7.9: chunked MSE requests become their full-file URL before parsing
        val url = if (rawUrl.contains("googlevideo.com")) stripRangeParam(rawUrl) else rawUrl
        val candidate = parseSniffed(url) ?: return
        main.post {
            // v1.7.9: remember the best audio-only track…
            if (candidate.kind == 2) {
                val cur = bestAudioUrl
                if (cur == null || audioRank(candidate.url) >= audioRank(cur)) {
                    bestAudioUrl = candidate.url
                    // …and attach it to every already-collected video-only row
                    foundMedia.forEach { if (it.kind == 1) it.audioUrl = bestAudioUrl }
                }
            } else if (candidate.kind == 1 && candidate.audioUrl == null) {
                candidate.audioUrl = bestAudioUrl
            }
            // v1.7.9: dedup — by exact URL always, googlevideo streams
            // additionally by ITAG (the same itag legitimately arrives with
            // different query params from different page paths)
            val itag = ytItagOf(candidate.url)
            foundMedia.removeAll { m ->
                m.url == candidate.url || (itag != null && ytItagOf(m.url) == itag)
            }
            foundMedia.addFirst(candidate)
            while (foundMedia.size > 12) foundMedia.removeLast()
        }
    }

    /** v1.7.15: bridge entry — the page reported a cross-origin iframe PLAYER
     *  source (see Scripts.MEDIA_PROBE / MEDIA_SNIFFER embeds()). Movie sites
     *  embed players from other origins; the DOM walk cannot enter them, so
     *  the sheet offers opening the player page in a new tab instead, where
     *  the sniffer then catches the direct media URLs. */
    private fun onEmbedFoundInternal(rawUrl: String) {
        if (rawUrl.length < 8 || !rawUrl.startsWith("http")) return
        try {
            // dedupe by exact URL + cap: max 5 embed rows, 12 rows total
            // (the same total cap onMediaFoundInternal keeps)
            if (foundMedia.any { it.url == rawUrl }) return
            if (foundMedia.count { it.kind == 3 } >= 5) return
            val host = (Uri.parse(rawUrl).host ?: "").removePrefix("www.")
            val candidate = SniffedMedia(rawUrl, getString(R.string.sniff_embed, host),
                isHls = false, size = 0, kind = 3)
            foundMedia.addFirst(candidate)
            while (foundMedia.size > 12) foundMedia.removeLast()
        } catch (_: Exception) {}
    }

    /** v1.7.8: raw URL → labeled candidate; null = junk to ignore.
     *  v1.7.9: googlevideo URLs now map through the FULL itag table — muxed,
     *  adaptive video (kind=1) and audio-only (kind=2) streams all survive. */
    private fun parseSniffed(url: String): SniffedMedia? {
        return try {
            val u = Uri.parse(url)
            val host = u.host?.lowercase() ?: ""
            val lower = url.lowercase()
            when {
                host.endsWith("googlevideo.com") -> {
                    // YouTube CDN — the itag decides what the stream carries
                    val itag = u.getQueryParameter("itag")?.toIntOrNull() ?: return null
                    val size = u.getQueryParameter("clen")?.toLongOrNull() ?: 0L
                    when {
                        YT_MUXED.containsKey(itag) ->
                            SniffedMedia(url, "YouTube · " + YT_MUXED[itag] + " · MP4",
                                isHls = false, size = size, kind = 0)
                        YT_VIDEO.containsKey(itag) ->
                            SniffedMedia(url, "YouTube · " + YT_VIDEO[itag],
                                isHls = false, size = size, needsAudio = true, kind = 1)
                        YT_AUDIO.containsKey(itag) ->
                            SniffedMedia(url, "YouTube · M4A · " + YT_AUDIO[itag],
                                isHls = false, size = size, kind = 2)
                        else -> null
                    }
                }
                lower.contains(".mpd") -> null   // DASH manifest — can't stitch without muxing
                lower.contains(".m3u8") -> SniffedMedia(url, "HLS поток", isHls = true, size = 0)
                lower.contains(".mp4") || lower.contains("videoplayback") && !host.endsWith("googlevideo.com") ->
                    SniffedMedia(url, "MP4 видео · " + host.removePrefix("www."), isHls = false, size = 0)
                lower.contains(".webm") -> SniffedMedia(url, "WebM видео · " + host.removePrefix("www."), isHls = false, size = 0)
                lower.contains(".m4v") -> SniffedMedia(url, "M4V видео · " + host.removePrefix("www."), isHls = false, size = 0)
                // v1.7.14: movie sites hand out these direct-link extensions too
                lower.contains(".mov") -> SniffedMedia(url, "MOV видео · " + host.removePrefix("www."), isHls = false, size = 0)
                lower.contains(".mkv") -> SniffedMedia(url, "MKV видео · " + host.removePrefix("www."), isHls = false, size = 0)
                lower.contains(".flv") -> SniffedMedia(url, "FLV видео · " + host.removePrefix("www."), isHls = false, size = 0)
                else -> null
            }
        } catch (_: Exception) { null }
    }

    /** v1.7.9: sheet ordering helpers — resolution from the label ("720p60"→720). */
    private fun sniffRes(m: SniffedMedia): Int =
        Regex("""(\d{3,4})p""").find(m.label)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** v1.7.9: bitrate from an audio-only label ("M4A · 128 kbps"→128). */
    private fun sniffKbps(m: SniffedMedia): Int =
        Regex("""(\d+)\s*kbps""").find(m.label)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /**
     * v1.7.8 (user: «кнопка выскакивает везде — что за чушь? поставь в попап с
     * возможностью убрать сниффер»): the floating pill is GONE. The sniffer now
     * lives in the main menu (row «Видео со страницы») and opens a premium sheet:
     * quality-labeled rows + download / external-player actions + the sniffer
     * toggle right inside. v1.7.14: every open fires a one-shot MEDIA_PROBE and
     * the sheet self-reopens once if the probe lands new finds. v1.7.15:
     * cross-origin iframe players appear as «Плеер · host» rows (kind 3 — the
     * pill opens the player in a new tab), the refresh row is rendered ALWAYS
     * (even on an empty sheet — "start playback, then retry"), and the empty
     * state explains that flow under the scanning line.
     */
    fun showVideoSheet(fromMenu: Boolean = true) {
        // v1.7.14 (user: «⋮ → Видео — пусто на киносайтах»): opening the sheet
        // fires a ONE-SHOT on-demand probe (Scripts.MEDIA_PROBE). The passive
        // sniffer pref governs only the always-on hooks — the sheet itself
        // always scans the current page on demand.
        if (fromMenu) videoSheetReopens = 0
        val wvProbe = tabs.current?.webView
        try { wvProbe?.evaluateJavascript(Scripts.MEDIA_PROBE, null) } catch (_: Exception) {}

        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        val onSurface = com.zephyr.browser.settings.SettingsUi.color(this, R.attr.colorOnSurface)
        val onVariant = com.zephyr.browser.settings.SettingsUi.color(this, R.attr.colorOnSurfaceVariant)
        val primary = com.zephyr.browser.settings.SettingsUi.color(this, R.attr.colorPrimary)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(20))
        }
        val host = Urls.domainOf(tabs.current?.webView?.url ?: tabs.current?.pageUrlSnapshot ?: "")
        root.addView(TextView(this).apply {
            text = getString(R.string.sniff_title)
            textSize = 17f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            setPadding(dp(4), 0, dp(4), 0)
        })
        val subLine = TextView(this).apply {
            text = if (host.isEmpty()) getString(R.string.sniff_sheet_sub)
            else getString(R.string.sniff_sheet_sub_site, host)
            textSize = 12.5f
            setPadding(dp(4), 0, dp(4), dp(10))
            setTextColor(onVariant)
        }
        root.addView(subLine)

        // rows live in their own column so background probes can refresh in place
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(listCol)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.58f).toInt()
            )
        }
        root.addView(scroll)

        val tab = tabs.current
        val pageUa = tab?.webView?.settings?.userAgentString
        val pageRef = tab?.pageUrlSnapshot
        val pageCookies = try { PrivateProfile.cookies(tabs.current?.incognito == true).getCookie(pageRef ?: "") } catch (_: Exception) { null }

        lateinit var rebuild: () -> Unit

        /** Background: real resolution + preview frame straight from the stream. */
        fun probeMeta(m: SniffedMedia) {
            if (m.probeState != 0 || m.kind == 3) return
            MediaThumbs.cached(m.url)?.let {
                m.width = it.width; m.height = it.height
                m.durationMs = it.durationMs; m.thumb = it.frame
                m.probeState = 2
                return
            }
            m.probeState = 1
            Thread {
                val meta = MediaThumbs.probe(m.url, pageUa, pageRef, pageCookies)
                main.post {
                    if (meta != null) {
                        m.width = meta.width; m.height = meta.height
                        m.durationMs = meta.durationMs; m.thumb = meta.frame
                    }
                    m.probeState = 2
                    if (sheet.isShowing) rebuild()
                }
            }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
        }

        /** Background: dig the real media links out of an iframe player page. */
        fun resolveEmbed(m: SniffedMedia) {
            if (m.resolveState != 0) return
            m.resolveState = 1
            rebuild()
            Thread {
                val found = EmbedResolver.resolve(m.url, pageRef, pageUa, pageCookies)
                main.post {
                    m.resolveState = if (found.isEmpty()) 3 else 2
                    for (f in found) {
                        if (foundMedia.any { it.url == f.url }) continue
                        val fHost = (Uri.parse(f.url).host ?: "").removePrefix("www.")
                        val label = buildString {
                            if (f.quality.isNotBlank()) append(f.quality).append(" · ")
                            append(if (f.isHls) "HLS" else f.url.substringAfterLast('.')
                                .substringBefore('?').uppercase().take(4))
                            if (fHost.isNotBlank()) append(" · ").append(fHost)
                        }
                        foundMedia.addFirst(SniffedMedia(f.url, label, isHls = f.isHls, size = 0, kind = 0))
                    }
                    while (foundMedia.size > 16) foundMedia.removeLast()
                    if (found.isNotEmpty()) {
                        Toast.makeText(
                            this@MainActivity,
                            getString(R.string.sniff_found_n, found.size),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    if (sheet.isShowing) rebuild()
                }
            }.apply { isDaemon = true }.start()
        }

        /** 16:9 preview tile: the probed frame, or a placeholder glyph. */
        fun thumbTile(m: SniffedMedia): View {
            val frame = android.widget.FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(92), dp(58)).apply { marginEnd = dp(12) }
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(com.zephyr.browser.settings.SettingsUi.color(this@MainActivity, R.attr.colorSurfaceVariant))
                }
                clipToOutline = true
            }
            val img = ImageView(this).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            val bmp = m.thumb
            if (bmp != null && !bmp.isRecycled) {
                img.setImageBitmap(bmp)
            } else {
                img.scaleType = ImageView.ScaleType.CENTER
                img.setImageResource(
                    when {
                        m.kind == 3 -> R.drawable.ic_website
                        m.kind == 2 -> R.drawable.ic_music_note
                        else -> R.drawable.ic_video
                    }
                )
                img.imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                if (m.probeState == 1) img.alpha = 0.35f
            }
            frame.addView(img)

            // duration chip in the corner, once we know it
            val dur = MediaThumbs.formatDuration(m.durationMs)
            if (dur.isNotEmpty()) frame.addView(TextView(this).apply {
                text = dur
                textSize = 9.5f
                setTextColor(android.graphics.Color.WHITE)
                setPadding(dp(4), dp(1), dp(4), dp(1))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(5).toFloat()
                    setColor(0xCC000000.toInt())
                }
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM or Gravity.END
                ).apply { bottomMargin = dp(4); marginEnd = dp(4) }
            })
            return frame
        }

        /** Small accent pill used for the download / open actions. */
        fun actionPill(labelRes: Int, iconRes: Int, onClick: () -> Unit): View =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(14), dp(8))
                background = com.zephyr.browser.settings.SettingsUi.roundedFill(this@MainActivity, dp(18))
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(6) }
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(iconRes)
                    imageTintList = android.content.res.ColorStateList.valueOf(
                        com.zephyr.browser.settings.SettingsUi.color(this@MainActivity, R.attr.colorOnPrimary))
                    layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(6) }
                })
                addView(TextView(this@MainActivity).apply {
                    text = getString(labelRes)
                    textSize = 12.5f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(com.zephyr.browser.settings.SettingsUi.color(this@MainActivity, R.attr.colorOnPrimary))
                })
                setOnClickListener { onClick() }
            }

        rebuild = fun() {
            listCol.removeAllViews()

            if (!Prefs.videoSniffer) {
                listCol.addView(TextView(this).apply {
                    text = getString(R.string.sniff_disabled_note)
                    textSize = 13.5f
                    setPadding(dp(4), 0, dp(4), dp(8))
                    setTextColor(onVariant)
                })
            }

            // v1.7.9 ordering: playable rows first by resolution, audio next,
            // unresolved players last.
            val ordered = foundMedia.toList().sortedWith(
                compareBy<SniffedMedia> { it.kind }
                    .thenByDescending {
                        when (it.kind) {
                            2 -> sniffKbps(it)
                            3 -> 0
                            else -> if (it.height > 0) it.height else sniffRes(it)
                        }
                    })

            if (ordered.isEmpty() && Prefs.videoSniffer) {
                listCol.addView(TextView(this).apply {
                    text = getString(R.string.sniff_scanning)
                    textSize = 13.5f
                    setPadding(dp(4), dp(6), dp(4), dp(4))
                    setTextColor(onVariant)
                })
                listCol.addView(TextView(this).apply {
                    text = getString(R.string.sniff_none_hint)
                    textSize = 12.5f
                    setPadding(dp(4), 0, dp(4), dp(8))
                    setTextColor(onVariant)
                })
            }

            for (m in ordered) {
                if (m.kind != 3) probeMeta(m)

                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    background = com.zephyr.browser.settings.SettingsUi.rounded(this@MainActivity, dp(18))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }
                card.addView(thumbTile(m))

                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                // title: the PROBED resolution wins over the guessed label
                val badge = MediaThumbs.resolutionBadge(m.width, m.height)
                val title = when {
                    m.kind == 3 -> m.label
                    badge.isNotEmpty() && !m.label.contains(badge) -> badge + " · " + m.label
                    else -> if (m.kind == 0 && m.label.startsWith("YouTube"))
                        m.label + " · " + getString(R.string.sniff_mux_badge) else m.label
                }
                textCol.addView(TextView(this).apply {
                    text = title
                    textSize = 14f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(onSurface)
                })
                // subtitle: exact pixels + size, else the bare url
                val bits = ArrayList<String>()
                if (m.width > 0 && m.height > 0) bits.add(m.width.toString() + "×" + m.height)
                if (m.size > 0) bits.add(android.text.format.Formatter.formatFileSize(this, m.size))
                if (bits.isEmpty()) bits.add(
                    m.url.substringAfter("//").let { if (it.length > 42) it.take(39) + "…" else it }
                )
                textCol.addView(TextView(this).apply {
                    text = bits.joinToString(" · ")
                    textSize = 11.5f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    setPadding(0, dp(2), 0, 0)
                    setTextColor(onVariant)
                })
                // adaptive / audio-only / resolver hints
                val hint = when {
                    m.kind == 1 -> getString(R.string.sniff_mux_needed)
                    m.kind == 2 -> getString(R.string.sniff_mux_audio_only)
                    m.kind == 3 && m.resolveState == 1 -> getString(R.string.sniff_resolving)
                    m.kind == 3 && m.resolveState == 3 -> getString(R.string.sniff_resolve_empty)
                    m.kind == 3 -> getString(R.string.sniff_resolve_hint)
                    else -> null
                }
                if (hint != null) textCol.addView(TextView(this).apply {
                    text = hint
                    textSize = 11.5f
                    maxLines = 2
                    setPadding(0, dp(1), 0, 0)
                    setTextColor(primary)
                })
                card.addView(textCol)

                if (m.kind == 3) {
                    // player page: try to dig the real links out of it, or open it
                    card.addView(ImageButton(this).apply {
                        setImageResource(R.drawable.ic_open_new)
                        background = com.zephyr.browser.ui.MenuSheets.roundedRipple(this@MainActivity, 22)
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                        imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                        contentDescription = getString(R.string.sniff_open_tab)
                        setOnClickListener {
                            sheet.dismiss()
                            openEmbedInTab(m.url)
                        }
                    })
                    if (m.resolveState != 1) card.addView(
                        actionPill(R.string.sniff_find_video, R.drawable.ic_search) { resolveEmbed(m) }
                    )
                } else {
                    card.addView(ImageButton(this).apply {
                        setImageResource(R.drawable.ic_play)
                        background = com.zephyr.browser.ui.MenuSheets.roundedRipple(this@MainActivity, 22)
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                        layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                        imageTintList = android.content.res.ColorStateList.valueOf(onVariant)
                        contentDescription = getString(R.string.sniff_open_player)
                        setOnClickListener {
                            try {
                                startActivity(android.content.Intent.createChooser(
                                    android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                                        setDataAndType(Uri.parse(m.url), "video/*")
                                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }, getString(R.string.sniff_open_player)))
                            } catch (_: Exception) {
                                Toast.makeText(this@MainActivity, R.string.app_not_found, Toast.LENGTH_SHORT).show()
                            }
                        }
                    })
                    card.addView(actionPill(R.string.dm_download, R.drawable.ic_download) {
                        sheet.dismiss()
                        if (m.kind == 1) enqueueMuxDownloadFor(m) else downloadMediaUrl(m.url, m.label, m.kind)
                    })
                }
                listCol.addView(card)
            }
        }
        rebuild()

        // auto-resolve the player rows as soon as the sheet opens — this is the
        // whole point: the user wants the VIDEO, not a link to the player page
        foundMedia.toList().filter { it.kind == 3 && it.resolveState == 0 }
            .take(3).forEach { resolveEmbed(it) }

        // sniffer toggle INSIDE the sheet (user: «с возможностью убрать этот сниффер»)
        val toggleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(4), 0)
            isClickable = true
        }
        val sw = com.google.android.material.materialswitch.MaterialSwitch(this).apply { isChecked = Prefs.videoSniffer }
        toggleRow.addView(TextView(this).apply {
            text = getString(R.string.sniff_toggle)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setTextColor(onSurface)
        })
        toggleRow.addView(sw)
        toggleRow.setOnClickListener { sw.toggle() }
        sw.setOnCheckedChangeListener { _, on -> Prefs.setVideoSniffer(on); rebuild() }
        root.addView(toggleRow)

        // «scan again» — re-probes the page in place, no sheet flicker
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
            background = com.zephyr.browser.ui.MenuSheets.roundedRipple(this@MainActivity, 18)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_refresh_list)
                setPadding(0, 0, dp(8), 0)
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
                imageTintList = android.content.res.ColorStateList.valueOf(primary)
            })
            addView(TextView(this@MainActivity).apply {
                text = getString(R.string.sniff_refresh)
                textSize = 14f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(primary)
            })
            setOnClickListener {
                try { tabs.current?.webView?.evaluateJavascript(Scripts.MEDIA_PROBE, null) } catch (_: Exception) {}
                main.postDelayed({ if (sheet.isShowing) rebuild() }, 900)
            }
        })

        sheet.setContentView(root)
        sheet.show()
        // v1.7.25b: results from the probe land through the bridge a moment
        // later — refresh the rows IN PLACE instead of reopening the sheet.
        main.postDelayed({ try { if (sheet.isShowing) rebuild() } catch (_: Exception) {} }, 900)
        main.postDelayed({ try { if (sheet.isShowing) rebuild() } catch (_: Exception) {} }, 2200)
    }

    /**
     * v1.7.26 (user: «нажал открыть — он открывает в новой вкладке и белый
     * экран»): an embedded player refuses to render as a TOP-LEVEL page — it
     * checks the Referer and serves a blank body to direct hits. Opening it in
     * a tab now replays the page it was embedded on as the Referer, which is
     * exactly what the player expects.
     */
    fun openEmbedInTab(embedUrl: String) {
        val referer = tabs.current?.pageUrlSnapshot
        val tab = tabs.newTab(embedUrl, tabs.current?.incognito ?: false)
        val wv = tabs.ensureWebView(tab)
        wireWebView(wv, tab)
        attachPageView(wv)
        hideHome()
        try {
            if (!referer.isNullOrBlank()) {
                wv.loadUrl(embedUrl, mapOf("Referer" to referer))
            } else {
                wv.loadUrl(embedUrl)
            }
        } catch (_: Exception) {
            try { wv.loadUrl(embedUrl) } catch (_: Exception) {}
        }
        tab.pageUrlSnapshot = embedUrl
    }

    /** Downloads a sniffed media URL (HLS → segment stitcher, direct → normal chain). */
    fun downloadMediaUrl(url: String, label: String = "", kind: Int = 0) {
        val tab = tabs.current
        val ua = tab?.webView?.settings?.userAgentString
        val referer = tab?.pageUrlSnapshot
        val cookies = try { PrivateProfile.cookies(tabs.current?.incognito == true).getCookie(url) } catch (_: Exception) { null }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        if (url.contains(".m3u8", ignoreCase = true)) {
            DownloadEngine.enqueueHls(url, "video_$stamp.ts", ua, cookies, referer)
            Toast.makeText(this, R.string.dl_started, Toast.LENGTH_SHORT).show()
        } else {
            // v1.7.8: youtube CDN hits get a meaningful name (the old chain saved
            // them as the useless "videoplayback" without extension).
            // v1.7.9: audio itags get an .m4a name; adaptive video names resolve
            // through the video table (used when no audio track was sniffed).
            val name = if (url.contains("googlevideo.com")) {
                val itag = Regex("""\bitag=(\d+)""").find(url)?.groupValues?.get(1)?.toIntOrNull()
                when {
                    kind == 2 || YT_AUDIO.containsKey(itag) -> "youtube_audio_$stamp.m4a"
                    else -> {
                        val q = YT_MUXED[itag] ?: YT_VIDEO[itag] ?: "video"
                        "youtube_${q}_$stamp.mp4"
                    }
                }
            } else {
                Urls.guessName(url).ifBlank { "video_$stamp" }.let {
                    if (it.contains('.')) it else "$it.mp4"
                }
            }
            startDownload(url, ua, null, name)
        }
    }

    /**
     * v1.7.9 (user: «Найденные видео — опция хорошая, но ничего не парсится»):
     * an ADAPTIVE (video-only) YouTube stream is downloaded together with the
     * best sniffed audio track — DownloadEngine.enqueueMuxDownload fetches both
     * and merges them into a single .mp4 (MediaMuxer).
     */
    private fun enqueueMuxDownloadFor(m: SniffedMedia) {
        val tab = tabs.current
        val ua = tab?.webView?.settings?.userAgentString
        val referer = tab?.pageUrlSnapshot
        val audio = m.audioUrl ?: bestAudioUrl
        if (audio == null) {
            // no audio track was sniffed on this page — download the video
            // alone rather than nothing (name says the quality)
            downloadMediaUrl(m.url, m.label, kind = 1)
            return
        }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val q = Regex("""(\d{3,4}p\d*)""").find(m.label)?.groupValues?.get(1) ?: "video"
        val name = "youtube_${q}_$stamp.mp4"
        val cookies = try { PrivateProfile.cookies(tabs.current?.incognito == true).getCookie(m.url) } catch (_: Exception) { null }
        DownloadEngine.enqueueMuxDownload(
            videoUrl = m.url,
            audioUrl = audio,
            fileName = name,
            userAgent = ua,
            cookies = cookies,
            referer = referer
        )
        Toast.makeText(this, R.string.sniff_mux_progress, Toast.LENGTH_SHORT).show()
    }

    fun onVisitedHistory(url: String) {
        val tab = tabs.current ?: return
        if (homeCovers(tab)) return   // the page under home changed its own address
        if (url.isNotEmpty() && url != Urls.DEFAULT_HOME) {
            // v1.9.23: an SPA route change (logout → /login) is a new page for the
            // autofill prompt as well
            if (url != tab.pageUrlSnapshot) autofillPromptKey = null
            tab.pageUrlSnapshot = url
            updateOmniboxForTab(tab)
            updateSecurityIcon()
        }
    }

    fun onReceivedTitle(title: String) {
        tabs.current?.let { it.title = title }
        // v1.7.5: the letter-avatar fallback uses the tab title's initial — refresh
        // the omnibox icon when the title lands (Google SERP → "G" instead of the
        // previous page's leftover).
        tabs.current?.pageUrlSnapshot?.takeIf { it.isNotEmpty() && it != Urls.DEFAULT_HOME }?.let { loadFaviconFor(it) }
    }

    private fun recordHistory(url: String, title: String) {
        val tab = tabs.current ?: return
        if (tab.incognito || Prefs.alwaysIncognito) return
        // v1.7.6: offline archives (file://) never land in history
        if (url.startsWith("file:") || url.startsWith("content:")) return
        if (pageHistoryUrls.isNotEmpty() && pageHistoryUrls.last() == url) return
        pageHistoryUrls.addLast(url)
        if (pageHistoryUrls.size > 400) pageHistoryUrls.removeFirst()
        ioScope.launch {
            try {
                this@MainActivity.db.historyDao().insert(com.zephyr.browser.db.HistoryEntity(url = url, title = title))
            } catch (_: Exception) {}
        }
    }

    /** v1.7.5: displayed-favicon key — the omnibox icon is re-set on EVERY call and
     *  the async network refresh can only land while its key is still current.
     *  (user: «на странице результатов Google иконка оставалась ютубовской до входа
     *  на сайт» — whatever path missed the refresh, the icon can no longer survive
     *  a navigation now: the synchronous letter-avatar/cache image is set first.) */
    private var displayedFaviconKey: String? = null

    private fun loadFaviconFor(url: String) {
        if (url == Urls.DEFAULT_HOME || url.isEmpty()) {
            displayedFaviconKey = null
            imgFavicon.visibility = View.GONE
            return
        }
        val key = FaviconLoader.keyFor(url)
        displayedFaviconKey = key
        // immediate: cached or letter avatar (colored!) — never tinted
        val bmp = FaviconLoader.load(this, url, tabs.current?.title ?: Urls.domainOf(url))
        imgFavicon.setImageBitmap(bmp)   // COLORED original favicon — no tint even in private mode
        imgFavicon.visibility = View.VISIBLE
        // v1.7.84: the network refresh asks a third party for this site's icon,
        // which tells that third party the domain is being visited. Two rules
        // follow, and neither existed before:
        //   · never in a private tab — a browsing mode that quietly announced
        //     every domain to an outside service would be lying to the user;
        //   · never when the user has turned it off.
        // The letter avatar and whatever WebView itself reports still work, so
        // switching this off costs appearance, not function.
        // v1.9.24: the letter drawn above is cached too — it used to count as "an
        // icon is there", so the real one was never fetched for that site again
        val privateTab = tabs.current?.incognito == true || Prefs.alwaysIncognito
        if (FaviconLoader.isLetter(url) && !privateTab) {
            ioScope.launch {
                FaviconLoader.loadOrFetch(this@MainActivity, url, tabs.current?.title)
                main.post { refreshFavicon(url) }
            }
        }
    }

    /** Shows the stored icon of [url] if the address bar still shows that site. */
    private fun refreshFavicon(url: String) {
        if (tabs.current?.pageUrlSnapshot != url || displayedFaviconKey != FaviconLoader.keyFor(url)) return
        imgFavicon.setImageBitmap(FaviconLoader.load(this, url, tabs.current?.title ?: ""))
    }

    /** v1.9.24: WebView reported the icon of [view]'s page (ChromeClient). */
    fun onFaviconChanged(view: WebView) {
        main.post {
            if (tabs.current?.webView === view) tabs.current?.pageUrlSnapshot?.let { refreshFavicon(it) }
        }
    }

    fun onMainFrameError(url: String, description: String, code: Int) {
        if (url == "about:blank") return
        releaseHome()   // v1.9.27: the error page replaces the held home screen
        // v1.7.39 (user: «появилось окно „Не удалось загрузить страницу", а
        // уведомления нет; жму Повторить — сзади мелькает белый фон и красный
        // баннер»): there were TWO error UIs fighting each other — this overlay
        // and a separate offline banner. One is enough, so the overlay itself
        // now states the real reason when the device is simply offline.
        if (!isOnline()) {
            showOfflineNotice(false)
            showError(getString(R.string.net_offline), getString(R.string.net_offline_hint))
        } else {
            showError(getString(R.string.err_cannot_load), "$description ($code)\n$url")
        }
    }

    fun onMainFrameHttpError(url: String, statusCode: Int) {
        if (statusCode >= 500 || statusCode == 404) {
            showError(getString(R.string.err_http, statusCode), url)
        }
    }

    /**
     * v1.7.50: the certificate warning, now with working buttons.
     *
     * The dialog is not cancellable: a tap beside it used to "close" the
     * warning while the page silently stayed blocked, which read as the
     * least-broken of three broken options. Either answer is now a real
     * decision on the live handler.
     */
    fun onSslError(handler: android.webkit.SslErrorHandler, pageUrl: String, errorUrl: String, error: Int) {
        var answered = false
        val reason = when (error) {
            android.net.http.SslError.SSL_EXPIRED -> getString(R.string.ssl_reason_expired)
            android.net.http.SslError.SSL_IDMISMATCH -> getString(R.string.ssl_reason_mismatch)
            android.net.http.SslError.SSL_UNTRUSTED -> getString(R.string.ssl_reason_untrusted)
            android.net.http.SslError.SSL_NOTYETVALID -> getString(R.string.ssl_reason_notyet)
            else -> getString(R.string.ssl_reason_other)
        }
        ZDialogBuilder(this)
            .setTitle(R.string.ssl_error_title)
            .setMessage(
                getString(R.string.ssl_error_msg, Urls.domainOf(errorUrl)) + "\n\n" + reason
            )
            .setCancelable(false)
            .setPositiveButton(R.string.continue_anyway) { _, _ ->
                if (answered) return@setPositiveButton
                answered = true
                // trusted for this session only — never persisted to disk
                sslAccepted.add(Urls.originOf(errorUrl))
                try { handler.proceed() } catch (_: Throwable) {}
            }
            .setNegativeButton(R.string.back_to_safety) { _, _ ->
                if (answered) return@setNegativeButton
                answered = true
                try { handler.cancel() } catch (_: Throwable) {}
                showError(getString(R.string.ssl_error_title), getString(R.string.ssl_blocked, Urls.domainOf(errorUrl)))
            }
            .setOnDismissListener {
                // a dismissal we did not handle must still release the handler,
                // otherwise the page hangs forever waiting for an answer
                if (!answered) {
                    answered = true
                    try { handler.cancel() } catch (_: Throwable) {}
                }
            }
            .show()
    }

    /** True while the user has accepted this origin's certificate this session. */
    fun isSslAccepted(url: String): Boolean = try {
        Urls.originOf(url) in sslAccepted
    } catch (_: Throwable) { false }

    private val sslAccepted = HashSet<String>()

    private fun showError(title: String, text: String) {
        errorOverlay.findViewById<TextView>(R.id.errorTitle).text = title
        errorOverlay.findViewById<TextView>(R.id.errorText).text = text
        errorOverlay.visibility = View.VISIBLE
        errorOverlay.bringToFront()
    }

    private fun hideError() {
        errorOverlay.visibility = View.GONE
    }

    // ---------------- v1.7.5: EDGE-SWIPE NAVIGATION GESTURES ----------------
    // (the promised feature from the 1.7.x roadmap — swipe from the left edge to
    // go BACK, from the right edge to go FORWARD, with a live arrow indicator).
    // Implemented in dispatchTouchEvent: events flow to the page UNCHANGED until
    // the gesture is confirmed (horizontal displacement beats vertical 2:1 and
    // passes the engage threshold) — only then the rest of the stream is consumed
    // so the page stops scrolling and the release performs the navigation.

    private var edgeDownX = -1f
    private var edgeDownY = -1f
    private var edgeSide = 0            // 0 none, 1 left(back), 2 right(forward)
    private var edgeTracking = false
    private var edgeConsumed = false
    /** v1.9.22: the swipe is past the point where letting go navigates (haptic tick once) */
    private var edgeArmed = false
    private var edgeIndicator: LinearLayout? = null

    /** Floating accent pill with a back/forward arrow, shown mid-edge while dragging.
     *  v1.7.6 (user: «убери тень у кнопок!»): elevation removed — the pill is now a
     *  FLAT rounded chip without the drop shadow. */
    private fun setupEdgeGestureIndicator() {
        val ind = LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER
            // v1.7.38 (user: «кнопки назад-вперёд крупные, сделай аккуратнее»):
            // 40dp chip with a 20dp glyph read as a button rather than a hint.
            // 28dp chip / 15dp glyph, and a softer fill.
            setPadding(dp(7), dp(7), dp(7), dp(7))
            elevation = 0f
            translationZ = 0f
            visibility = View.GONE
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(0xE6182A38.toInt())
            }
            addView(android.widget.ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_back)
                layoutParams = LinearLayout.LayoutParams(dp(15), dp(15))
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
            })
        }
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        lp.gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
        rootView.addView(ind, lp)
        edgeIndicator = ind
    }

    /** API 29+: claim the two edge strips from the system gesture zone.
     *  v1.7.10 FIX 2a: 38dp (was 28dp) — the system back gesture was still eating
     *  most of the detection strip; the detection strip itself is 34dp now. */
    private fun requestEdgeGestureExclusion() {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val w = dp(38)
            val h = rootView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            val rects = listOf(
                android.graphics.Rect(0, 0, w, h),
                android.graphics.Rect(rootView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels - w, 0,
                    (rootView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels), h)
            )
            rootView.setSystemGestureExclusionRects(rects)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && android.os.Build.VERSION.SDK_INT >= 29) {
            try { requestEdgeGestureExclusion() } catch (_: Exception) {}
        }
        // v1.7.11: canonical immersive defense — dialogs, the WebView's own media
        // controls, keyboard and video overlay transitions all churn window focus
        // and used to resurrect the status bar DURING fullscreen video with
        // nothing left to re-hide it («строка состояния не исчезает»).
        if (hasFocus) keepSystemBarsHiddenIfFullscreen()
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        try {
            if (handleEdgeGesture(ev)) return true
        } catch (_: Exception) {}
        try {
            trackDoubleTap(ev)   // v1.7.6: double-tap → top/bottom of page
        } catch (_: Exception) {}
        return super.dispatchTouchEvent(ev)
    }

    /** v1.7.6 (user: «двойной тап — топ/низ страницы»): two clean taps within 320 ms
     *  toggle the page between top and bottom. Skipped while the toolbar/sheets are
     *  hit, on the home screen, and on VIDEO sites — their players own double-tap
     *  gestures (YouTube seek ±10 s) which must keep working. */
    private fun trackDoubleTap(ev: android.view.MotionEvent) {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { dtapDownX = ev.x; dtapDownY = ev.y }
            android.view.MotionEvent.ACTION_UP -> {
                val cleanTap = kotlin.math.abs(ev.x - dtapDownX) < dp(18) &&
                    kotlin.math.abs(ev.y - dtapDownY) < dp(18)
                val now = android.os.SystemClock.uptimeMillis()
                val isDouble = cleanTap && dtapLastUpClean &&
                    now - dtapLastUpAt < 320 &&
                    kotlin.math.abs(ev.x - dtapLastUpX) < dp(48) &&
                    kotlin.math.abs(ev.y - dtapLastUpY) < dp(48)
                dtapLastUpAt = now; dtapLastUpX = ev.x; dtapLastUpY = ev.y
                dtapLastUpClean = cleanTap
                if (isDouble && doubleTapScrollAllowed(ev)) {
                    dtapLastUpClean = false   // no triple-tap chains
                    togglePageTopBottom()
                }
            }
        }
    }

    private fun doubleTapScrollAllowed(ev: android.view.MotionEvent): Boolean {
        if (!Prefs.doubleTapScroll) return false
        if (fullscreenContainer.visibility == View.VISIBLE ||
            tabSwitcher.visibility == View.VISIBLE ||
            suggestionsPanel.visibility == View.VISIBLE ||
            errorOverlay.visibility == View.VISIBLE) return false
        if (ev.y < topBar.bottom) return false   // toolbar taps never scroll pages
        val tab = tabs.current ?: return false
        if (tab.isHome) return false
        if (tab.webView == null) return false
        val host = Urls.domainOf(tab.pageUrlSnapshot).removePrefix("www.")
        val videoHosts = listOf("youtube.com", "youtu.be", "music.youtube.com", "youtube-nocookie.com",
            "vimeo.com", "twitch.tv", "rutube.ru", "vk.com", "vkvideo.ru", "tiktok.com", "dzen.ru", "ok.ru")
        return videoHosts.none { host == it || host.endsWith(".$it") }
    }

    private fun togglePageTopBottom() {
        val wv = tabs.current?.webView ?: return
        try {
            val contentH = (wv.contentHeight * wv.scale).toInt()
            val target = if (wv.scrollY > wv.height / 3) 0 else (contentH - wv.height).coerceAtLeast(0)
            wv.scrollTo(0, target)
        } catch (_: Exception) {}
    }

    /** Returns true when the gesture is CONFIRMED and the stream should be consumed. */
    private fun handleEdgeGesture(ev: android.view.MotionEvent): Boolean {
        if (!Prefs.edgeGestures) { resetEdgeGesture(); return false }
        // never in fullscreen video / tabs screen / error overlay
        if (fullscreenContainer.visibility == View.VISIBLE ||
            tabSwitcher.visibility == View.VISIBLE) { resetEdgeGesture(); return false }
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                // v1.7.10 FIX 2a: 26dp was too thin — on Android 10+ the system
                // back gesture ate most of the strip before this handler could
                // engage. Widened to 34dp (exclusion rect follows at 38dp).
                val edge = dp(34)
                val w = rootView.width
                // v1.7.10 FIX 2e: a touch that starts over the toolbar never
                // becomes an edge gesture — toolbar drags (omnibox, slot row)
                // belong to the toolbar, not to page back/forward.
                val overToolbar = ev.y < topBar.bottom
                edgeSide = when {
                    overToolbar -> 0
                    ev.x <= edge -> 1
                    ev.x >= w - edge -> 2
                    else -> 0
                }
                edgeTracking = edgeSide != 0
                edgeConsumed = false
                edgeDownX = ev.x
                edgeDownY = ev.y
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (!edgeTracking) return false
                val dx = ev.x - edgeDownX
                val dy = ev.y - edgeDownY
                // direction: left edge must swipe RIGHT (back), right edge swipe LEFT (forward)
                val dirOk = if (edgeSide == 1) dx > 0 else dx < 0
                val adx = kotlin.math.abs(dx)
                val ady = kotlin.math.abs(dy)
                // v1.7.93 (user: «в ПК режиме не всегда могу двигать страницу
                // влево-вправо»). In desktop mode the page is wider than the
                // screen and has to be panned sideways — and you grab near an
                // edge to do it, which is exactly where this gesture lives. The
                // drag was going to back/forward instead of the page, which is
                // why it worked from the middle and not from the sides.
                //
                // The page wins while it still has somewhere to scroll. Once it
                // reaches its edge the gesture engages as before, so nothing is
                // lost on an ordinary page — those cannot scroll sideways at
                // all, and this check is false for them from the start.
                if (edgeTracking && !edgeConsumed && dirOk) {
                    val wv = tabs.current?.webView
                    // left edge swipes right → the page would scroll LEFT
                    val towards = if (edgeSide == 1) -1 else 1
                    if (wv != null && wv.canScrollHorizontally(towards)) {
                        edgeTracking = false
                        return false
                    }
                }
                if (!edgeConsumed) {
                    // v1.7.10 FIX 2c: engage at 40dp with a slightly relaxed 1.8:1
                    // horizontal dominance (was 46dp / 2:1 — page scroll often won).
                    if (dirOk && adx > dp(40) && adx > ady * 1.8f) {
                        edgeConsumed = true
                        showEdgeIndicator()
                    } else if (ady > dp(30) && ady > adx * 1.4f) {
                        // v1.7.10 FIX 2b: only a CLEARLY VERTICAL drag cancels
                        // tracking (the page is scrolling). The old rule bailed on
                        // any 18dp wrong-direction jitter — that is exactly why the
                        // gestures "то работают, то нет". Wrong-way horizontal moves
                        // simply don't engage anymore.
                        edgeTracking = false
                    }
                }
                if (edgeConsumed) {
                    moveEdgeIndicator(adx)
                    val armed = adx > dp(84)
                    if (armed != edgeArmed) { edgeArmed = armed; if (armed) com.zephyr.browser.ui.Haptics.tick(rootView) }
                    return true
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                if (edgeConsumed) {
                    val dx = ev.x - edgeDownX
                    val fired = kotlin.math.abs(dx) > dp(84)
                    hideEdgeIndicator()
                    if (ev.actionMasked != android.view.MotionEvent.ACTION_CANCEL && fired) {
                        // v1.9.22: the same history as the Back button (home included)
                        if (edgeSide == 1) historyBack() else historyForward()
                    }
                    val consumed = edgeConsumed
                    resetEdgeGesture()
                    return consumed
                }
                resetEdgeGesture()
            }
        }
        return false
    }

    private fun resetEdgeGesture() {
        edgeTracking = false
        edgeConsumed = false
        edgeArmed = false
        edgeSide = 0
        hideEdgeIndicator()
    }

    private fun showEdgeIndicator() {
        val ind = edgeIndicator ?: return
        (ind.getChildAt(0) as? android.widget.ImageView)?.setImageResource(
            if (edgeSide == 1) R.drawable.ic_back else R.drawable.ic_forward)
        val lp = ind.layoutParams as FrameLayout.LayoutParams
        lp.gravity = android.view.Gravity.CENTER_VERTICAL or
            (if (edgeSide == 1) android.view.Gravity.START else android.view.Gravity.END)
        ind.layoutParams = lp
        ind.translationX = if (edgeSide == 1) -dp(8).toFloat() else dp(8).toFloat()
        ind.alpha = 1f
        ind.visibility = View.VISIBLE
        ind.animate().scaleX(1.15f).scaleY(1.15f).setDuration(120).start()
    }

    private fun moveEdgeIndicator(dist: Float) {
        val ind = edgeIndicator ?: return
        val clamped = dist.coerceAtMost(dp(110).toFloat())
        // the pill peeks out further the harder the drag; full peek = threshold met
        ind.translationX = if (edgeSide == 1) (-dp(8) + clamped * 0.35f)
        else (dp(8) - clamped * 0.35f)
        ind.scaleX = 1f + (clamped / 420f)
        ind.scaleY = 1f + (clamped / 420f)
    }

    private fun hideEdgeIndicator() {
        val ind = edgeIndicator ?: return
        ind.animate().alpha(0f).scaleX(1f).scaleY(1f).setDuration(130)
            .withEndAction { ind.visibility = View.GONE }.start()
    }

    private fun setupErrorOverlay() {
        errorOverlay.findViewById<Button>(R.id.btnErrorRetry).setOnClickListener {
            // v1.7.39: retrying while still offline used to reload anyway, which
            // flashed the WebView's own white error page behind this overlay on
            // every single tap. Check first, and just say so.
            if (!isOnline()) {
                errorOverlay.findViewById<TextView>(R.id.errorTitle).text =
                    getString(R.string.net_offline)
                errorOverlay.findViewById<TextView>(R.id.errorText).text =
                    getString(R.string.net_offline_hint)
                Toast.makeText(this, R.string.net_still_offline, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            hideError()
            reload()
        }
    }

    // ---------------- omnibox state ----------------

    private fun updateOmniboxForTab(tab: TabManager.Tab?) {
        if (tab == null || tab.isHome) {
            // v1.5.0 FIX 6: clear UNCONDITIONALLY. The old `!omniboxInput.hasFocus()`
            // guard left the PREVIOUS page's URL in the field when a new (incognito) home
            // tab opened while the omnibox was focused — github.com leaked into the
            // fresh incognito tab. Focus is never stolen here, only the text is cleared.
            val engine = Prefs.currentEngine()
            omniboxInput.hint = getString(R.string.omnibox_engine_hint, getString(engine.nameRes))
            omniboxInput.setText("")
            imgFavicon.visibility = View.GONE
        } else {
            val url = tab.pageUrlSnapshot
            // v1.4.2 FIX 1: percent-DECODED display URL (yandex.ru/search/?text=котики, not %D0%BA…)
            if (!omniboxInput.hasFocus()) omniboxInput.setText(Urls.prettyUrl(url))
            loadFaviconFor(url)
        }
        updateSecurityIcon()
    }

    private fun updateSecurityIcon() {
        val tab = tabs.current
        val url = tab?.pageUrlSnapshot ?: ""
        val secure = url.startsWith("https://")
        btnSiteSecurity.setImageResource(if (secure) R.drawable.ic_lock else R.drawable.ic_lock_open)
        btnSiteSecurity.visibility = if (tab == null || tab.isHome) View.GONE else View.VISIBLE
    }

    private fun updateTabCounter() {
        // v1.9.22: the counter counts only the tabs of the current mode — an incognito
        // window must not reveal (or be confused by) the number of normal tabs.
        val incognito = tabs.current?.incognito == true
        tabCounter.text = tabs.tabs.count { it.incognito == incognito }.toString()
    }

    // ---------------- incognito styling (TOR-like purple gradient) ----------------

    private fun applyIncognitoUi(incognito: Boolean) {
        if (incognito) {
            rootView.setBackgroundResource(R.drawable.bg_incognito_root)
            // v1.5.0 FIX 4: the toolbar is the TOP of the gradient (status bar tint
            // 0xFF2E1E4F continues seamlessly into it); was a flat #241A3D.
            topBar.setBackgroundResource(R.drawable.bg_incognito_bar)
            paintOmnibox(editing = omniboxInput.hasFocus())
            omniboxInput.setTextColor(0xFFEDE7FB.toInt())
            omniboxInput.setHintTextColor(0xFFB7A7DA.toInt())
            tabCounter.setTextColor(0xFFEDE7FB.toInt())
            // v1.6.0 PURPLE-LEAK FIX: setBackgroundResource(same resid) early-returns in
            // View (the existing drawable is kept) — so the purple tint set here SURVIVED
            // the switch back to a regular tab ("иконка вкладок фиолетовая"). The tint is
            // now applied EXPLICITLY (mutate!) in BOTH branches.
            tabCounter.setBackgroundResource(R.drawable.bg_tab_counter)
            tabCounter.background?.mutate()?.setTint(0xFF3B2B5E.toInt())
            // v1.5.0 FIX 4: system bars are part of the gradient now — clearly purple,
            // not the old flat grey-ish #1B1230.
            window.statusBarColor = 0xFF2E1E4F.toInt()
            window.navigationBarColor = 0xFF1F1740.toInt()
            setLightStatusIcons(false)   // dark purple bg → white icons
            setLightNavIcons(false)      // v1.6.0: nav bar icons too (was white-on-dark by luck)
            homeView.setIncognito(true)
            tabSwitcher.setIncognito(true)
        } else {
            rootView.setBackgroundResource(0)
            val bg = ThemePalette.color(this, R.attr.zBackground, 0xFFFFFFFF.toInt())
            rootView.setBackgroundColor(bg)
            topBar.setBackgroundColor(resolveThemeColor(R.attr.zToolbar))
            paintOmnibox(editing = omniboxInput.hasFocus())
            // v1.9.22: the views whose XML takes these colors from the theme follow
            // the user theme too (the address field, find bar, error page)
            omniboxInput.setTextColor(resolveThemeColor(R.attr.colorOnSurface))
            omniboxInput.setHintTextColor(resolveThemeColor(R.attr.colorOnSurfaceVariant))
            tabCounter.setTextColor(resolveThemeColor(R.attr.colorOnSurfaceVariant))
            // the user theme last: it overrides the defaults above (it used to be
            // overwritten by them — text in a custom-colored field kept theme colors)
            ThemePalette.active(this)?.let { t ->
                omniboxInput.setTextColor(ThemePalette.onColor(t.field))
                omniboxInput.setHintTextColor(ThemePalette.onColor(t.field, 0.6f))
                tabCounter.setTextColor(ThemePalette.onColor(t.toolbar, 0.8f))
                findBar.setBackgroundColor(t.toolbar)
                errorOverlay.setBackgroundColor(t.background)
            }
            // v1.6.0 PURPLE-LEAK FIX (see the incognito branch): clear the tint explicitly.
            tabCounter.setBackgroundResource(R.drawable.bg_tab_counter)
            tabCounter.background?.mutate()?.setTintList(null)
            window.statusBarColor = statusBarColorFor(bg)
            window.navigationBarColor = bg
            // v1.5.0 FIX 4: restore the THEME's status bar icon appearance
            // (light theme → dark icons, dark theme → white icons).
            setLightStatusIcons(themeUsesLightStatusIcons())
            // v1.6.0 NAV-BAR FIX: light themes got a LIGHT navigation bar with the
            // DEFAULT (white) nav icons — invisible buttons ("внизу кнопки белые и их
            // не видно"). Icon appearance now follows the theme, same as the status bar.
            setLightNavIcons(themeUsesLightStatusIcons())
            homeView.setIncognito(false)
            tabSwitcher.setIncognito(false)
            applyNavBarColor()
        }
        applyIconTints()
        // v1.9.22: the theme is painted — a site color goes on top of it
        chromeColor = 0
        siteColorFor(tabs.current).takeIf { it != 0 }?.let { paintSiteChrome(it); chromeColor = it }
        // v1.7.10 FIX 3b: incognito/theme repaints write statusBarColor /
        // systemUiVisibility and RESURRECTED the hidden status bar while a
        // fullscreen video was playing — re-assert the immersive hide then.
        keepSystemBarsHiddenIfFullscreen()
    }

    /** v1.5.0 FIX 4: status bar icon appearance. `light` = "light status bar" = DARK icons
     *  (light backgrounds); false → white icons (dark backgrounds). API 30+ uses
     *  WindowInsetsControllerCompat, older devices fall back to systemUiVisibility. */
    private fun setLightStatusIcons(light: Boolean) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = light
        } else {
            @Suppress("DEPRECATION")
            val flags = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (light)
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            else
                flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        }
        // v1.7.10 FIX 3b: this write can resurrect the hidden status bar during
        // fullscreen video — re-hide the bars if that is on screen.
        keepSystemBarsHiddenIfFullscreen()
    }

    /** v1.6.0: navigation bar icon appearance — the mirror of [setLightStatusIcons]
     *  for the BOTTOM system bar (API 26+; below that Android never light-styled nav). */
    private fun setLightNavIcons(light: Boolean) {
        if (Build.VERSION.SDK_INT >= 26) {
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightNavigationBars = light
            } else {
                @Suppress("DEPRECATION")
                val flags = window.decorView.systemUiVisibility
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = if (light)
                    flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                else
                    flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            }
        }
        // v1.7.10 FIX 3b: see keepSystemBarsHiddenIfFullscreen
        keepSystemBarsHiddenIfFullscreen()
    }

    /** v1.7.10 FIX 3: painting statusBarColor / systemUiVisibility from theme or incognito
     *  code paths resurrected the hidden status bar during fullscreen video. */
    private fun keepSystemBarsHiddenIfFullscreen() {
        if (fullscreenContainer.visibility != View.VISIBLE) return
        try {
            // v1.7.11: a theme/incognito repaint may also have re-tinted the bars
            // back to the theme color — repaint BLACK so a peeked bar always
            // matches the navigation bar (user: «не чёрная как панель навигации»).
            window.statusBarColor = android.graphics.Color.BLACK
            window.navigationBarColor = android.graphics.Color.BLACK
            // v1.7.12 nuclear-option re-asserts (idempotent + cheap): the window-
            // level status-bar hide and the black window background survive any
            // insets churn even when the hide above is defeated by the OEM ROM.
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.statusBars())
            c.hide(WindowInsetsCompat.Type.navigationBars())
            c.hide(WindowInsetsCompat.Type.systemBars())
        } catch (_: Exception) {}
    }

    /** The current theme's `windowLightStatusBar` (true = dark icons on light bg). */
    private fun themeUsesLightStatusIcons(): Boolean {
        ThemePalette.active(this)?.let { return !ThemePalette.isDarkColor(it.toolbar) }
        val ta = obtainStyledAttributes(Prefs.themeStyle(), intArrayOf(android.R.attr.windowLightStatusBar))
        val light = ta.getBoolean(0, false)
        ta.recycle()
        return light
    }

    private fun applyIconTints() {
        val tab = tabs.current
        val incognito = tab?.incognito == true
        // v1.9.22: on a user theme the icons follow its bar color (any color stays readable)
        val custom = ThemePalette.active(this)
        val tint = if (incognito) 0xFFB7A7DA.toInt() else custom?.let { ThemePalette.onColor(it.toolbar, 0.75f) } ?: resolveThemeColor(R.attr.colorOnSurfaceVariant)
        val lockTint = if (incognito) 0xFFEDE7FB.toInt() else custom?.let { ThemePalette.onColor(it.field, 0.75f) } ?: resolveThemeColor(R.attr.colorOnSurfaceVariant)
        findViewById<ImageButton>(R.id.btnHome).imageTintList = android.content.res.ColorStateList.valueOf(tint)
        findViewById<ImageButton>(R.id.btnMenu).imageTintList = android.content.res.ColorStateList.valueOf(tint)
        btnSiteSecurity.imageTintList = android.content.res.ColorStateList.valueOf(lockTint)
        barActionButtons.forEach { it.imageTintList = android.content.res.ColorStateList.valueOf(tint) }
        // favicon stays UNTINTED (colored original) — deliberate
    }

    /** v1.9.22 (user: «в инкогнито при тапе на поле цвет меняется на серый»): the
     *  address field's background for the mode in force — incognito, a user theme
     *  or the built-in theme — in display and in edit state. The focus change used
     *  to put the built-in edit drawable back whatever the mode was. */
    private fun paintOmnibox(editing: Boolean) {
        if (tabs.current?.incognito == true) {
            omniboxPill.setBackgroundResource(R.drawable.bg_incognito_omnibox)
            return
        }
        omniboxPill.setBackgroundResource(if (editing) R.drawable.bg_omnibox_edit else R.drawable.bg_omnibox)
        ThemePalette.active(this)?.let { omniboxPill.background?.mutate()?.setTint(it.field) }
        if (chromeColor != 0) omniboxPill.background?.mutate()?.setTint(siteFieldColor(chromeColor))
    }

    // ---------------- v1.9.22: toolbar in the site's color ----------------

    /** The site color painted on the chrome now (0 = the theme's own colors). */
    private var chromeColor = 0
    private var chromeAnim: android.animation.ValueAnimator? = null

    /** The color the chrome should wear for [tab]: its page's theme-color when the
     *  setting is on and a normal page is on screen (never home, private, fullscreen). */
    private fun siteColorFor(tab: TabManager.Tab?): Int {
        if (!Prefs.siteColor || tab == null || tab.incognito || tab.isHome) return 0
        // v1.9.24: under a page palette the site's declared color is not what shows
        if (PageTheme.palette(tabs.effectiveAppearance(tab)) != null) return 0
        if (homeView.visibility == View.VISIBLE || fullscreenContainer.visibility == View.VISIBLE) return 0
        return tab.themeColor
    }

    private fun siteFieldColor(bar: Int): Int =
        if (ThemePalette.isDarkColor(bar)) ThemePalette.mix(bar, 0xFFFFFFFF.toInt(), 0.14f)
        else ThemePalette.mix(bar, 0xFF000000.toInt(), 0.07f)

    /** Paints the toolbar, status bar, address field and icons in [bar]. */
    private fun paintSiteChrome(bar: Int) {
        topBar.setBackgroundColor(bar)
        window.statusBarColor = bar
        val field = siteFieldColor(bar)
        omniboxPill.background?.mutate()?.setTint(field)
        omniboxInput.setTextColor(ThemePalette.onColor(field))
        omniboxInput.setHintTextColor(ThemePalette.onColor(field, 0.6f))
        tabCounter.setTextColor(ThemePalette.onColor(bar, 0.85f))
        val tint = android.content.res.ColorStateList.valueOf(ThemePalette.onColor(bar, 0.75f))
        findViewById<ImageButton>(R.id.btnHome).imageTintList = tint
        findViewById<ImageButton>(R.id.btnMenu).imageTintList = tint
        btnSiteSecurity.imageTintList = android.content.res.ColorStateList.valueOf(ThemePalette.onColor(field, 0.75f))
        barActionButtons.forEach { it.imageTintList = tint }
        setLightStatusIcons(!ThemePalette.isDarkColor(bar))
    }

    /** Brings the chrome to the color the current page asks for — with a short
     *  cross-fade when [animate] (a page's color arriving), at once otherwise. */
    fun refreshSiteColor(animate: Boolean) {
        val want = siteColorFor(tabs.current)
        if (want == chromeColor) return
        // cleared first: a cancelled animation must not settle its old target
        chromeAnim?.let { old -> chromeAnim = null; old.cancel() }
        val themeBar = if (tabs.current?.incognito == true) 0 else resolveThemeColor(R.attr.zToolbar)
        val from = if (chromeColor != 0) chromeColor else themeBar
        val to = if (want != 0) want else themeBar
        chromeColor = want
        fun settle() { if (want == 0) applyIncognitoUi(tabs.current?.incognito == true) else paintSiteChrome(want) }
        if (!animate || from == 0 || to == 0) { settle(); return }
        chromeAnim = android.animation.ValueAnimator.ofArgb(from, to).apply {
            duration = 220
            addUpdateListener { paintSiteChrome(it.animatedValue as Int) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { if (chromeAnim === a) { chromeAnim = null; settle() } }
            })
            start()
        }
    }

    /** v1.9.22: through ThemePalette — a user theme paints the same chrome. */
    private fun resolveThemeColor(attr: Int): Int = ThemePalette.color(this, attr)

    /**
     * v1.9.23 (user: «в теме строка состояния не в цвет панели с поиском»): with
     * the address bar on top, the status bar continues it — the toolbar color
     * (the built-in themes have toolbar == background, a user theme may not).
     * With the bar at the bottom the page meets the status bar: [bg].
     * The tab switcher covers the toolbar with a page-colored surface
     * (user: «во вкладках строка состояния светлее фона») — [bg] while it is open.
     */
    private fun statusBarColorFor(bg: Int): Int =
        if (Prefs.bottomSearchBar || switcherVisible) bg else resolveThemeColor(R.attr.zToolbar)

    fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---------------- home & tab switcher ----------------

    private fun setupHome() {
        homeView.onNavigate = { url -> navigate(url) }
        homeView.onOpenInNewTab = { url -> tabs.newTab(url, tabs.current?.incognito == true || Prefs.alwaysIncognito) }
        homeView.onVoice = { startVoiceSearch() }
        homeView.onImageSearch = { openImageSearch(Prefs.engineId) }
        homeView.onAiChat = { openAiChat(Prefs.engineId) }
        homeView.onEngineClick = { showEnginePicker() }
        homeView.onTool = { id -> HomeTools.run(this, id) }
        // v1.9.22: «Continue» first offers the page this very tab left for the home
        // screen — it comes back live (same WebView, the film at the same minute).
        homeView.onContinue = { id ->
            tabs.tabs.firstOrNull { it.id == id }?.let { t ->
                if (t.isHome) returnToPageUnderHome(t) else tabs.select(t)
            }
        }
        // a tab that shows the home screen has a picture of the home screen as its
        // preview — its card uses the snapshot of the page instead
        homeView.continueThumb = { id ->
            tabs.tabs.firstOrNull { it.id == id }?.takeIf { !it.isHome }?.thumbnail?.takeIf { !it.isRecycled }
        }
        homeView.continueThumbAsync = { id, cb ->
            val t = tabs.tabs.firstOrNull { it.id == id }
            if (t == null) cb(null)
            else if (t.isHome) SitePreviews.get(t.pageUnderHome ?: "") { b -> cb(b) }
            // a bitmap that is NOT tab.thumbnail (decoded fresh from disk) → the card owns it
            else tabs.loadPersistedThumbnail(t) { b -> cb(b) }   // previews are never recycled now — sharing is safe
        }
        homeView.continueProvider = {
            // v1.9.23 (user: «жму на сайт в Продолжить, потом назад — а там другой
            // сайт, и так по кругу»): Back from a tab's first page covers it with
            // the home screen (HOME_BEFORE) — that page was skipped here, so the
            // card jumped to yet another tab each round. The page the home screen
            // of THIS tab covers comes first, whatever the link; then the most
            // recent other tab, a home-covered one included.
            val cur = tabs.current
            fun pageOf(t: TabManager.Tab): String? =
                if (t.isHome) t.pageUnderHome else t.pageUrlSnapshot.takeIf { it.startsWith("http") }
            val under = cur?.pageUnderHome
            if (cur != null && under != null) Triple(cur.id, cur.title, Urls.domainOf(under)) else
            tabs.tabs.asSequence()
                .filter { it !== cur && it.incognito == (cur?.incognito == true) }
                .mapNotNull { t -> pageOf(t)?.let { t to it } }
                .maxByOrNull { it.first.lastUsed }
                ?.let { (t, url) -> Triple(t.id, t.title, Urls.domainOf(url)) }
        }
    }

    private fun setupTabSwitcher() {
        tabSwitcher.onSelect = { tab, card ->
            // v1.9.22: the preview is taken BEFORE select() — leaving a tab refreshes
            // previews, and the card shows exactly this picture
            val shot = if (tab.isHome) tabs.homePreviewFor(tab.incognito) else tab.thumbnail
            val from = card?.takeIf { Prefs.tabAnimations }?.let { com.zephyr.browser.ui.TabZoom.boundsOf(it) }
            tabs.select(tab)
            closeTabSwitcher()
            if (from != null && shot != null && !shot.isRecycled) {
                val target: View = if (tab.isHome) homeView else webContainer
                // after this frame's layout: the page view has its final size
                target.post {
                    com.zephyr.browser.ui.TabZoom.play(
                        findViewById(android.R.id.content), from, target, shot, tabSwitcher.cardRadius)
                }
            }
        }
        tabSwitcher.onClose = { tab -> tabs.closeTab(tab)?.let { offerReopen(listOf(it)) } }
        tabSwitcher.onNewTab = { incognito -> tabs.newTab(Urls.DEFAULT_HOME, incognito); closeTabSwitcher() }
        // v1.7.4: header back arrow — a VISIBLE way out of the tabs screen
        tabSwitcher.onBack = { closeTabSwitcher() }
        // v1.7.7 (user: «при очистке главной можно было выбирать какие группы вкладок
        // очистить, какие нет»): «Закрыть все» is now a SELECTIVE checkbox dialog —
        // ungrouped tabs, every named group, and pinned tabs each get a row; pick
        // what dies and what survives. Pinned rows are unchecked by default.
        tabSwitcher.onCloseAll = fun(incognito: Boolean) {
            val section = if (incognito) tabs.privateTabs() else tabs.regularTabs()
            if (section.isEmpty()) {
                closeTabSwitcher(); return
            }
            val pinned = section.filter { it.pinned }
            val ungrouped = section.filter { !it.pinned && it.group.isEmpty() }
            val groups = section.filter { !it.pinned && it.group.isNotEmpty() }
                .groupBy { it.group }

            val labels = mutableListOf<String>()
            val buckets = mutableListOf<List<TabManager.Tab>>()
            if (ungrouped.isNotEmpty()) {
                labels.add(getString(R.string.ts_close_ungrouped, ungrouped.size)); buckets.add(ungrouped)
            }
            for ((name, tabsInGroup) in groups) {
                labels.add(getString(R.string.ts_close_group_fmt, name, tabsInGroup.size)); buckets.add(tabsInGroup)
            }
            if (pinned.isNotEmpty()) {
                labels.add(getString(R.string.ts_close_pinned, pinned.size)); buckets.add(pinned)
            }
            val checked = BooleanArray(labels.size) { it < labels.size - (if (pinned.isNotEmpty()) 1 else 0) }
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            for ((i, label) in labels.withIndex()) {
                box.addView(android.widget.CheckBox(this).apply {
                    text = label
                    textSize = 14.5f
                    isChecked = checked[i]
                    setPadding(dp(18), dp(10), dp(14), dp(10))
                    setOnCheckedChangeListener { _, c -> checked[i] = c }
                })
            }
            val scroll = android.widget.ScrollView(this).apply { addView(box) }
            ZDialogBuilder(this)
                .setTitle(R.string.ts_close_all)
                .setView(scroll)
                .setPositiveButton(R.string.delete) { _, _ ->
                    var closed = 0
                    val kept = ArrayList<RecentlyClosed.Entry>()
                    for ((i, b) in buckets.withIndex()) {
                        if (checked[i]) {
                            closed += b.size
                            for (t in b) tabs.closeTab(t, selectReplacement = false)?.let { kept += it }
                        }
                    }
                    // empty group REGISTRY entries of fully-closed groups are dropped too
                    for (gName in groups.keys) {
                        if (tabs.tabs.none { t -> t.group == gName }) tabs.groupNames.remove(gName)
                    }
                    if (tabs.current == null) tabs.newTab(Urls.DEFAULT_HOME, Prefs.alwaysIncognito)
                    tabs.saveSession()
                    closeTabSwitcher()
                    // v1.9.27: «Вернуть» brings the whole batch back
                    if (closed > 0) offerReopen(kept, getString(R.string.ts_closed_n, closed))
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        // v1.5.0 FIX 4: browsing the PRIVATE section inside the switcher re-tints the
        // system bars + toolbar purple while the switcher is open (home content is
        // hidden behind it, so a full applyIncognitoUi is safe here).
        tabSwitcher.onSectionChange = { inc -> applyIncognitoUi(inc) }
    }

    /** Logical switcher state — true while open; guards the async close animation. */
    private var switcherVisible = false

    fun openTabSwitcher() {
        hideUrlBarOverlay()
        switcherVisible = true
        tabs.switcherOpen = true   // v1.7.7: persisted — survives process death
        tabSwitcher.setSection(tabs.current?.incognito == true)
        // the status bar now meets the switcher, not the toolbar (statusBarColorFor)
        applyIncognitoUi(tabs.current?.incognito == true)
        // v1.4.1: freshen page previews right before showing — the current tab's WebView
        // is attached & sized, so its card gets a live screenshot (user report: "только домик")
        // v1.9.22 (user: «вкладки открываются с паузой»): only the page ON SCREEN can
        // be drawn — the other WebViews are detached (a blank capture, thrown away),
        // yet each one was rendered in software here, up to 8 of them. They were
        // captured when they were left (TabManager.select / onPause).
        tabs.current?.takeIf { !it.isHome }?.let { tabs.captureThumbnail(it) }
        // v1.5.0 FIX 3: the CURRENT home tab has no WebView — capture the home screen
        // itself so its card shows a real screenshot. MUST run before refresh() below;
        // other (non-current) home tabs fall back to the branded home mock in cards.
        if (tabs.current?.isHome == true && homeView.visibility == View.VISIBLE) {
            tabs.captureHomePreview(homeView, tabs.current?.incognito == true)
        }
        // v1.4.2 FIX 4: previews also go to disk → cards have images after an app restart
        for (t in tabs.tabs.toList()) if (t.thumbDirty) tabs.persistThumbnail(t)
        // v1.5.0 FIX 7: pop-in (fade + scale). Initial state is set BEFORE the view
        // becomes visible so the first frame is already faded/scaled.
        tabSwitcher.alpha = 0f
        tabSwitcher.scaleX = 0.96f
        tabSwitcher.scaleY = 0.96f
        tabSwitcher.visibility = View.VISIBLE
        tabSwitcher.bringToFront()
        tabSwitcher.playEntrance = true
        tabSwitcher.refresh()
        Anim.popIn(tabSwitcher, duration = 200, fromScale = 0.96f)
    }

    fun closeTabSwitcher() {
        switcherVisible = false
        tabs.switcherOpen = false   // v1.7.7: persisted — survives process death
        // v1.9.20: written after the fade — the tap must show the tab at once
        main.postDelayed({ tabs.saveSession() }, 250)
        if (tabSwitcher.visibility == View.VISIBLE) {
            // v1.5.0 FIX 7: fade out, then hide (withEndAction)
            Anim.fadeOut(tabSwitcher, 140) {
                if (!switcherVisible) tabSwitcher.visibility = View.GONE
            }
        } else {
            tabSwitcher.visibility = View.GONE
        }
        // Restore the CURRENT tab's chrome — the user may have been browsing the other
        // section in the switcher (onSectionChange temporarily re-tinted the bars).
        applyIncognitoUi(tabs.current?.incognito == true)
    }

    // ---------------- engine actions ----------------

    private fun showEnginePicker() {
        val engines = SearchEngines.builtIn
        val current = Prefs.engineId
        val names = engines.map { getString(it.nameRes) }.toTypedArray()
        val checked = engines.indexOfFirst { it.id == current }.let { if (it < 0) 0 else it }
        ZDialogBuilder(this)
            .setTitle(R.string.search_engine)
            .setSingleChoiceItems(names, checked) { d, which ->
                Prefs.setEngine(engines[which].id)
                d.dismiss()
                updateOmniboxForTab(tabs.current)
                homeView.reload()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * v1.7.55 (user on microG: «Голосовой поиск недоступен, у меня нет гугл-хлама»).
     *
     * Voice input on Android is a RecognitionService, and a de-Googled phone has
     * none — the intent simply has nobody to answer it, which is why the button
     * only ever produced "недоступен". So the system recogniser is now the
     * FIRST choice, not the only one: without it, the microphone is recorded
     * here and transcribed by the user's own AI provider (see [AiVoice]).
     */
    fun startVoiceSearch() {
        if (useSystemRecogniser()) {
            try {
                val i = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_search))
                }
                startActivityForResult(i, VOICE_RC)
                return
            } catch (_: Exception) { /* fall through to the on-device route */ }
        }
        voiceWithoutSystem(R.string.voice_search, VOICE_RC) { text ->
            loadInCurrentTab(Urls.normalize(text) { s -> SearchEngines.searchUrl(Prefs.engineId, s) })
        }
    }

    /**
     * v1.7.79: is the Google/system recogniser the one to use?
     *
     * It is the default wherever it exists — it is the best recogniser on the
     * phone and costs nothing — but a user who does not want to talk to Google
     * can now pin a different engine in Settings, and a user without Google
     * services falls through to the on-device model instead of a dead button.
     */
    private fun useSystemRecogniser(): Boolean =
        Prefs.voiceEngine != "offline" && Prefs.voiceEngine != "cloud" &&
            com.zephyr.browser.ai.AiVoice.systemAvailable(this)

    /**
     * Everything after the system recogniser: the downloaded offline model
     * first (no network, no account), then transcription through the user's
     * own AI provider, and if neither is set up, a dialog that says so and
     * opens the screen where it is fixed.
     *
     * Shared by the URL bar and the assistant composer so the two buttons can
     * never drift apart again — which they did once already.
     */
    private fun voiceWithoutSystem(titleRes: Int, rc: Int, onText: (String) -> Unit) {
        val offlineReady = Prefs.voiceEngine != "system" && Prefs.voiceEngine != "cloud" &&
            com.zephyr.browser.ai.AiVosk.ready(this)
        val cloudReady = Prefs.voiceEngine != "offline" &&
            com.zephyr.browser.ai.AiVoice.cloudReady()

        if (!offlineReady && !cloudReady) {
            ZDialogBuilder(this)
                .setTitle(titleRes)
                .setMessage(R.string.voice_setup_msg)
                .setPositiveButton(R.string.ok) { _, _ ->
                    startActivity(Intent(this, com.zephyr.browser.settings.SettingsActivity::class.java)
                        .putExtra("screen", "ai"))
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            // re-entering through the grant callback lands in this same branch
            if (rc == AI_VOICE_RC) pendingAiVoice = onText
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), rc)
            return
        }
        if (offlineReady) com.zephyr.browser.ai.AiVosk.listen(this, onText)
        else com.zephyr.browser.ai.AiVoice.listen(this, onText)
    }

    fun openImageSearch(engineId: String) {
        val engine = SearchEngines.byId(engineId)
        navigate(engine.imageSearchUrl)
    }

    /**
     * v1.7.25b FIX (user: «закрыл приложение, открыл вновь, жму ИИ — вообще не
     * открывается… открыл страницу — открылся»): the sheet used to be shown
     * ONLY from the evaluateJavascript callback. On a cold start the home page
     * has no WebView yet, so `webView?.evaluateJavascript` short-circuited on
     * the null-safe call — no exception, no callback, nothing happened. The
     * window now ALWAYS opens; the page text, when there is a page, is folded
     * in as soon as the callback answers (guarded against a double open).
     */
    /**
     * v1.9.23: «Применить» on a theme / home background card in the assistant.
     * A new app theme needs the window rebuilt (styles are fixed at creation);
     * the chat, closed by that, opens again on the same conversation. A
     * background alone repaints the home screen in place.
     */
    fun applyStyleFromAi(themeChanged: Boolean) {
        if (themeChanged) {
            // the chat's keyboard must be down first: a window rebuilt while the
            // IME is up is laid out short, and the home background stopped
            // halfway down the screen (user: «фон на два цвета разделён»)
            try {
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(window.decorView.windowToken, 0)
            } catch (_: Throwable) {}
            // the screen as it is now (chat included) is kept as a picture and
            // faded out over the rebuilt windows: old colors dissolve into new
            val chatWindow = com.zephyr.browser.ai.AiAssistantSheet.openWindow()
            com.zephyr.browser.ui.ThemeCrossfade.capture(this, chatWindow) {
                if (isFinishing || isDestroyed) return@capture
                com.zephyr.browser.ai.AiAssistantSheet.closeForRecreate()
                reopenAiAfterRecreate = chatWindow != null
                appliedThemeId = Prefs.themeSnapshot(this)
                recreate()
                // no activity transition: the crossfade is the transition
                @Suppress("DEPRECATION") overridePendingTransition(0, 0)
            }
        } else {
            homeView.reload()
        }
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        // v1.9.23: after a theme from an AI card — the chat comes back first,
        // then the activity, the owner of the picture, fades it out too
        if (reopenAiAfterRecreate) {
            reopenAiAfterRecreate = false
            main.post { if (!isFinishing) openAiChat("") }
        }
        com.zephyr.browser.ui.ThemeCrossfade.reveal(window, owner = true)
    }

    fun openAiChat(engineId: String) {
        val currentTab = tabs.current
        val url = currentTab?.pageUrlSnapshot ?: ""
        val title = currentTab?.title ?: ""
        val wv = currentTab?.webView
        if (wv == null || url.isBlank() || url.startsWith("about:")) {
            com.zephyr.browser.ai.AiAssistantSheet.show(this, url, title, "")
            return
        }
        var opened = false
        // never let a silent JS engine keep the assistant shut
        val fallback = Runnable {
            if (!opened) {
                opened = true
                com.zephyr.browser.ai.AiAssistantSheet.show(this, url, title, "")
            }
        }
        main.postDelayed(fallback, 700)
        try {
            wv.evaluateJavascript(
                "(function(){ return document.body ? document.body.innerText.substring(0, 3000) : ''; })()"
            ) { res ->
                if (opened) return@evaluateJavascript
                opened = true
                main.removeCallbacks(fallback)
                val pageText = res?.removeSurrounding("\"")
                    ?.replace("\\n", "\n")?.replace("\\t", " ") ?: ""
                com.zephyr.browser.ai.AiAssistantSheet.show(this, url, title, pageText)
            }
        } catch (_: Throwable) {
            main.removeCallbacks(fallback)
            fallback.run()
        }
    }

    // ---------------- v1.7.38: page-load progress + offline notice ----------------

    private var pageProgress: android.widget.ProgressBar? = null

    /**
     * v1.9.23 (user: «листаю mistral ai — сверху под панелью процесс загрузки»):
     * WebViews whose document is really loading, between onPageStarted and
     * onPageFinished. WebView also reports progress for same-document navigations
     * (history.replaceState / #hash changes a page makes while scrolling); those
     * are not loads and must not flash the bar.
     */
    private val documentLoads: MutableSet<WebView> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap())

    fun markDocumentLoad(view: WebView, loading: Boolean) {
        if (loading) documentLoads.add(view) else documentLoads.remove(view)
    }

    /** Progress of [view]: drives the bar only for the tab on screen and a real load. */
    fun onPageProgress(view: WebView, percent: Int) {
        if (!isCurrentView(view)) return
        if (percent < 100 && view !in documentLoads) return
        onPageProgress(percent)
    }
    private var offlineBar: LinearLayout? = null

    /**
     * Chrome-style hairline under the omnibox. Fills left to right while the
     * page loads, then fades out — the browser had no loading feedback at all.
     */
    private fun onPageProgress(percent: Int) {
        val bar = pageProgress ?: findViewById<android.widget.ProgressBar>(R.id.pageProgress)
            ?.also {
                pageProgress = it
                it.progressTintList = android.content.res.ColorStateList.valueOf(
                    com.zephyr.browser.settings.SettingsUi.accent(this))
                it.progressBackgroundTintList =
                    android.content.res.ColorStateList.valueOf(0x00000000)
            } ?: return
        if (percent in 1..99) {
            if (bar.visibility != View.VISIBLE) {
                // v1.9.22: the look is chosen per load — the setting and the accent
                // may have changed since the last one
                val accent = com.zephyr.browser.settings.SettingsUi.accent(this)
                if (Prefs.progressGlow) {
                    bar.progressDrawable = com.zephyr.browser.ui.GlowProgressDrawable(accent)
                } else if (bar.progressDrawable is com.zephyr.browser.ui.GlowProgressDrawable) {
                    bar.progressDrawable = androidx.core.content.ContextCompat.getDrawable(
                        this, android.R.drawable.progress_horizontal)
                    bar.progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x00000000)
                }
                bar.progressTintList = if (Prefs.progressGlow) null
                    else android.content.res.ColorStateList.valueOf(accent)
                bar.visibility = View.VISIBLE
                bar.alpha = 1f
                bar.progress = 0
            }
            bar.animate().cancel()
            // animate to the new value so the line glides instead of jumping
            android.animation.ObjectAnimator.ofInt(bar, "progress", bar.progress, percent)
                .setDuration(180).start()
        } else if (percent >= 100) {
            android.animation.ObjectAnimator.ofInt(bar, "progress", bar.progress, 100)
                .setDuration(120).start()
            bar.animate().alpha(0f).setStartDelay(160).setDuration(200)
                .withEndAction { bar.visibility = View.GONE; bar.progress = 0 }.start()
        }
    }

    /** True when the device currently has a usable network. */
    fun isOnline(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            // v1.7.39: INTERNET alone only means "this network is supposed to
            // have internet" — a Wi-Fi with no uplink still reports it.
            // VALIDATED is the one that means traffic actually gets through.
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: Throwable) { true }
    }

    /**
     * Slim banner under the omnibox: «Нет подключения к интернету».
     * Shown when a navigation is attempted offline, and auto-hidden the moment
     * connectivity is back.
     */
    fun showOfflineNotice(show: Boolean) {
        if (!show) {
            offlineBar?.let { bar ->
                bar.animate().alpha(0f).setDuration(180)
                    .withEndAction { bar.visibility = View.GONE }.start()
            }
            return
        }
        val parent = findViewById<FrameLayout>(R.id.contentStage) ?: return
        val bar = offlineBar ?: LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(0xF2B3261E.toInt())
            }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.ic_block)
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
                    .apply { marginEnd = dp(10) }
            })
            addView(TextView(this@MainActivity).apply {
                setText(R.string.net_offline)
                textSize = 13f
                setTextColor(0xFFFFFFFF.toInt())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(TextView(this@MainActivity).apply {
                setText(R.string.nav_reload)
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(0xFFFFFFFF.toInt())
                setPadding(dp(10), dp(4), dp(4), dp(4))
                isClickable = true
                setOnClickListener {
                    if (isOnline()) { showOfflineNotice(false); reload() }
                }
            })
            val lp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            ).apply { setMargins(dp(10), dp(10), dp(10), 0) }
            parent.addView(this, lp)
            offlineBar = this
        }
        bar.visibility = View.VISIBLE
        bar.alpha = 0f
        bar.animate().alpha(1f).setDuration(180).start()
        // disappear on its own once the network comes back
        main.postDelayed(object : Runnable {
            override fun run() {
                if (isFinishing) return
                if (isOnline()) showOfflineNotice(false)
                else if (bar.visibility == View.VISIBLE) main.postDelayed(this, 2000)
            }
        }, 2000)
    }

    fun shareCurrent() {
        val url = tabs.current?.pageUrlSnapshot ?: return
        shareLink(url, tabs.current?.title ?: url)
    }

    // ---------------- v1.6.0 new actions: screenshot / PDF / page source ----------------

    /**
     * v1.6.0: capture the VISIBLE page as a PNG, save it into the system
     * Pictures/Zephyr collection (MediaStore on API 29+, legacy path below) and
     * offer a share sheet right away.
     */
    fun captureScreenshot() {
        val wv = tabs.current?.webView
        if (wv == null || tabs.current?.isHome == true) {
            Toast.makeText(this, R.string.shot_need_page, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val bmp = android.graphics.Bitmap.createBitmap(wv.width, wv.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            wv.draw(canvas)
            val name = "zephyr_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            ioScope.launch {
                val uri = try { saveScreenshot(bmp, name) } catch (_: Exception) { null }
                main.post {
                    if (uri == null) {
                        Toast.makeText(this@MainActivity, R.string.shot_failed, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@MainActivity, R.string.shot_saved, Toast.LENGTH_SHORT).show()
                        try {
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "image/png"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            startActivity(Intent.createChooser(share, getString(R.string.menu_screenshot)))
                        } catch (_: Exception) {}
                    }
                }
            }
        } catch (_: Exception) {
            Toast.makeText(this, R.string.shot_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveScreenshot(bmp: android.graphics.Bitmap, name: String): Uri? {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= 29) put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Zephyr")
        }
        val resolver = contentResolver
        val collection =
            if (Build.VERSION.SDK_INT >= 29) android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = resolver.insert(collection, values) ?: return null
        resolver.openOutputStream(uri)?.use { out -> bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 95, out) }
        return uri
    }

    /** v1.6.0: save the current page as PDF through the system print pipeline. */
    fun saveAsPdf() {
        val wv = tabs.current?.webView
        if (wv == null || tabs.current?.isHome == true) {
            Toast.makeText(this, R.string.shot_need_page, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val pm = getSystemService(Context.PRINT_SERVICE) as android.print.PrintManager
            val jobName = (tabs.current?.title?.ifEmpty { Urls.domainOf(wv.url ?: "") }.takeIf { !it.isNullOrEmpty() } ?: "page")
            pm.print(jobName, wv.createPrintDocumentAdapter(jobName), android.print.PrintAttributes.Builder().build())
        } catch (_: Exception) {
            Toast.makeText(this, R.string.pdf_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** v1.6.0: page-source viewer — the old "print" menu action was a dead empty lambda. */
    fun showPageSource() {
        val wv = tabs.current?.webView
        if (wv == null || tabs.current?.isHome == true) {
            Toast.makeText(this, R.string.shot_need_page, Toast.LENGTH_SHORT).show()
            return
        }
        wv.evaluateJavascript("(function(){try{return document.documentElement.outerHTML;}catch(e){return '';}})();") { html ->
            val src = html?.removePrefix("\"")?.removeSuffix("\"")
                ?.replace("\\u003C", "<")?.replace("\\u003E", ">")?.replace("\\\"", "\"")
                ?.replace("\\n", "\n")?.replace("\\t", "\t")?.replace("\\\\", "\\") ?: ""
            if (src.isEmpty()) {
                Toast.makeText(this, R.string.shot_need_page, Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            val tv = TextView(this).apply {
                typeface = android.graphics.Typeface.MONOSPACE
                textSize = 11f
                setTextColor(resolveThemeColor(R.attr.colorOnSurface))
                setPadding(dp(16), dp(12), dp(16), dp(12))
                text = src.take(400_000)
                setTextIsSelectable(true)
            }
            ZDialogBuilder(this)
                .setTitle(R.string.page_source)
                .setView(android.widget.ScrollView(this).apply { addView(tv) })
                .setPositiveButton(R.string.copy) { _, _ ->
                    try {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("html", src))
                        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) {}
                }
                .setNegativeButton(R.string.close, null)
                .show()
        }
    }

    /** Menu: copy current page URL to clipboard (1.2.1 parity). */
    fun copyCurrentLink() {
        val url = tabs.current?.pageUrlSnapshot ?: return
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("url", url))
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {}
    }

    /** Menu: open current page in an external browser / default handler (1.2.1 parity). */
    fun openInExternalBrowser() {
        val url = tabs.current?.pageUrlSnapshot ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: Exception) {
            Toast.makeText(this, R.string.app_not_found, Toast.LENGTH_SHORT).show()
        }
    }

    /** Menu: pin a launcher shortcut to the current page (Android 8+, 1.2.1 parity). */
    fun addToHomeScreen() {
        val tab = tabs.current ?: return
        val url = tab.pageUrlSnapshot
        if (url.isEmpty() || tab.isHome) {
            Toast.makeText(this, R.string.add_home_need_page, Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT < 26) {
            Toast.makeText(this, R.string.add_home_not_supported, Toast.LENGTH_SHORT).show()
            return
        }
        val sm = try {
            getSystemService(android.content.pm.ShortcutManager::class.java)
        } catch (_: Exception) { null }
        if (sm == null || !sm.isRequestPinShortcutSupported) {
            Toast.makeText(this, R.string.add_home_not_supported, Toast.LENGTH_SHORT).show()
            return
        }

        val title = tab.title.ifEmpty { url }
        // v1.7.96 (user: «у ярлыка иконка моего браузера, можно чтобы была
        // иконка сайта»). Quite right: a row of shortcuts that all wear the
        // browser's own mark is a row you cannot read. The site's icon is
        // fetched first — off the main thread, because it may need the network
        // — and only then is the pin requested.
        ioScope.launch {
            val site = try { siteIconFor(url, title) } catch (_: Throwable) { null }
            val icon = try { shortcutIcon(site) } catch (_: Throwable) { null }
            main.post {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                        setPackage(packageName)
                    }
                    val info = android.content.pm.ShortcutInfo.Builder(this@MainActivity, "page_" + url.hashCode())
                        .setShortLabel(title.take(20))
                        .setLongLabel(title)
                        .setIcon(
                            icon ?: android.graphics.drawable.Icon
                                .createWithResource(this@MainActivity, R.mipmap.ic_launcher)
                        )
                        .setIntent(intent)
                        .build()
                    sm.requestPinShortcut(info, null)
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, R.string.add_home_not_supported, Toast.LENGTH_SHORT).show()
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
        return try { FaviconLoader.load(this, url, title) } catch (_: Throwable) { null }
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
            startActivity(Intent.createChooser(i, getString(R.string.share_via)))
        } catch (_: Exception) {}
    }

    /** v1.7.12: shares the raw crash-report text (Files launch probe dialog). */
    private fun shareCrashText(text: String) {
        try {
            startActivity(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_SUBJECT, "Zephyr 1.7.17 crash report")
                putExtra(android.content.Intent.EXTRA_TEXT, text.take(60_000))
            })
        } catch (_: Exception) {}
    }

    fun translateCurrent() {
        val tab = tabs.current ?: return
        val url = tab.pageUrlSnapshot
        if (url.isEmpty() || url == Urls.DEFAULT_HOME || url == "about:blank" || tab.isHome) {
            Toast.makeText(this, R.string.translate_home_blocked, Toast.LENGTH_SHORT).show()
            return
        }
        // v1.7.7 (user: «автоперевод всей страницы инъекционно, как Chrome, без
        // обёртки»): the Google-wrapper navigation is GONE. The page now translates
        // IN PLACE — a script collects visible text nodes, native batches them
        // through TranslationApi and swaps the text back. No navigation, no flash,
        // the original is one tap away (restore kept on the tab).
        if (tab.translated) {
            restoreOriginalText()
            return
        }
        pickTranslateLanguage()
    }

    /** v1.7.14: tapping a language only SELECTS it; «Перевести» starts the work.
     *  v1.9.23: the last language is preselected (else the app's own). */
    private fun pickTranslateLanguage() {
        val tab = tabs.current ?: return
        val langs = resources.getStringArray(R.array.translate_langs)
        val codes = resources.getStringArray(R.array.translate_lang_codes)
        val wanted = Prefs.translateLang.ifEmpty { java.util.Locale.getDefault().language }
        val def = codes.indexOf(wanted).takeIf { it >= 0 } ?: codes.indexOf("en").coerceAtLeast(0)
        var sel = def
        ZDialogBuilder(this)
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

    /** v1.9.23: the bar's button — original ↔ translation, in one tap. */
    private fun toggleTranslation() {
        val tab = tabs.current ?: return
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
    private fun updateTranslateBar() {
        if (!::translateBar.isInitialized) return
        val tab = tabs.current
        if (!Prefs.translateBar || tab == null || tab.isHome || tab.translationTarget.isEmpty() || tab.translateBarClosed) {
            translateBar.hide(); return
        }
        val name = languageName(tab.translationTarget)
        when {
            tab.translating -> translateBar.showProgress(name, tab.translateProgress)
            tab.translated -> translateBar.showTranslated(name)
            else -> translateBar.showOriginal(name)
        }
    }

    /** v1.7.7: injects the collector; chunks arrive via the bridge. */
    private fun startInlineTranslation(target: String) {
        val tab = tabs.current ?: return
        val wv = tab.webView ?: return
        tab.translationTarget = target
        tab.translating = true
        tab.translateProgress = -1
        tab.translateBarClosed = false
        wv.evaluateJavascript("(function(){try{window.__zephyrTranslate&&window.__zephyrTranslate(" +
            JSONObject.quote(target) + ");}catch(e){}})();", null)
        if (Prefs.translateBar) updateTranslateBar()
        else Toast.makeText(this, R.string.translating, Toast.LENGTH_SHORT).show()
    }

    /** v1.7.10 REWORK (user: «Перевод плохо работает и вообще переводит пару
     *  слов и все!»): the bridge now receives whole GROUPS of text (the injected
     *  collector batches ~1400 chars per call) and translates the ENTIRE batch
     *  with ONE HTTP round-trip via TranslationApi.translateBatch — a normal
     *  page used to fire 100-500 sequential requests (8s timeout each) and the
     *  user saw only the first few words change. Batches may still arrive in
     *  any order: each reply carries its own cbId, and the JS callback only
     *  touches its own groups. */
    private fun translateChunkInternal(jsonArray: String, cbId: Int) {
        val tab = tabs.current ?: return
        val target = tab.translationTarget.ifEmpty { "ru" }
        ioScope.launch {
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
            main.post {
                tab.webView?.evaluateJavascript(
                    "window.__zephyrTrCb&&window.__zephyrTrCb($cbId," + out.toString() + ");", null)
            }
        }
    }

    /** v1.7.10: live progress — the page script reports every finished batch;
     *  a single reused Toast shows «Перевод… N%» so the user sees it moving. */
    private var trProgressToast: Toast? = null
    private fun translationProgressInternal(done: Int, total: Int) {
        if (total <= 0) return
        val pct = (done * 100 / total).coerceIn(0, 100)
        if (Prefs.translateBar) {
            tabs.current?.translateProgress = pct
            updateTranslateBar()
            return
        }
        try {
            val t = trProgressToast ?: Toast.makeText(this, "", Toast.LENGTH_SHORT).also { trProgressToast = it }
            t.setText(getString(R.string.translate_progress_fmt, pct))
            t.show()
        } catch (_: Exception) {}
    }

    /** v1.7.7: the last chunk reported done → mark the tab translated. */
    fun translationFinished() {
        tabs.current?.let { it.translated = true; it.translating = false }
        trProgressToast?.cancel(); trProgressToast = null
        if (Prefs.translateBar) updateTranslateBar()
        else Toast.makeText(this, R.string.translated_done, Toast.LENGTH_SHORT).show()
    }

    /** v1.7.7: restores the original page text (originals kept by the injected script). */
    fun restoreOriginalText() {
        val wv = tabs.current?.webView ?: return
        wv.evaluateJavascript("(function(){try{window.__zephyrTrRestore&&window.__zephyrTrRestore();}catch(e){}})();", null)
        tabs.current?.let { it.translated = false; it.translating = false }
        updateTranslateBar()
    }

    // ---------------- v1.7.15: text-selection actions (SelWebView) ----------------

    /** v1.7.15 (user: «можно ещё добавить в браузере при выделении куска текста
     *  дополнительные функции: перевод выбранного итд, разные функции»):
     *  SelWebView appends Перевести / Найти / Поделиться / Вслух to the system
     *  text-selection ActionMode and routes the extracted selection here.
     *  action 0 = the JS could not capture the selection → toast, don't act. */
    fun onSelectionAction(action: Int, text: String) {
        when (action) {
            com.zephyr.browser.ui.SelWebView.ACT_TRANSLATE -> translateSelection(text)
            com.zephyr.browser.ui.SelWebView.ACT_SEARCH -> {
                // new tab with the CURRENT search engine (the same builder the
                // voice-search flow uses)
                tabs.newTab(SearchEngines.searchUrl(Prefs.engineId, text),
                    tabs.current?.incognito ?: false)
            }
            com.zephyr.browser.ui.SelWebView.ACT_SHARE -> {
                try {
                    val i = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    startActivity(Intent.createChooser(i, getString(R.string.share_via)))
                } catch (_: Exception) {}
            }
            com.zephyr.browser.ui.SelWebView.ACT_TTS -> speakSelection(text)
            // v1.7.48: the selection goes straight into the assistant, with the
            // question already written — no copy-paste dance
            com.zephyr.browser.ui.SelWebView.ACT_AI_EXPLAIN ->
                com.zephyr.browser.ai.AiAssistantSheet.askAbout(
                    this,
                    "Объясни простыми словами:\n\n«" + text.take(3000) + "»"
                )
            com.zephyr.browser.ui.SelWebView.ACT_AI ->
                com.zephyr.browser.ai.AiAssistantSheet.askAbout(this, text.take(3000), ask = true)
            else -> Toast.makeText(this, R.string.sel_empty, Toast.LENGTH_SHORT).show()
        }
    }

    /** v1.7.15: «Перевести» on a selection — one TranslationApi call on the IO
     *  scope (the same dispatch pattern translateChunkInternal uses); the result
     *  lands in a Material dialog with a one-tap copy. Capped at 2000 chars —
     *  the free endpoint's comfortable single-request size. */
    private fun translateSelection(text: String) {
        if (text.isEmpty()) {
            Toast.makeText(this, R.string.sel_empty, Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, R.string.sel_translating, Toast.LENGTH_SHORT).show()
        // v1.9.26: the language the page translation uses — the last one chosen,
        // else the app's own (it was always Russian)
        val target = Prefs.translateLang.ifEmpty { java.util.Locale.getDefault().language }
        val src = text.take(2000)
        ioScope.launch {
            val translated = try {
                com.zephyr.browser.TranslationApi.translate(src, target)
            } catch (_: Exception) { null }
            main.post {
                if (isFinishing) return@post
                if (translated.isNullOrEmpty()) {
                    Toast.makeText(this@MainActivity, R.string.sel_translate_failed, Toast.LENGTH_SHORT).show()
                } else {
                    ZDialogBuilder(this@MainActivity)
                        .setTitle(R.string.sel_translate_title)
                        .setMessage(translated)
                        .setPositiveButton(R.string.sel_copy_result) { _, _ -> copyToClipboard(translated) }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    /** v1.7.15: lazy TTS engine for «Вслух» on a selection. */
    private var tts: android.speech.tts.TextToSpeech? = null

    /** v1.7.15: reads the selection aloud (system TextToSpeech, default locale).
     *  First use initializes the engine asynchronously — the utterance starts
     *  from the init callback once it reports SUCCESS. */
    private fun speakSelection(text: String) {
        if (text.isEmpty()) {
            Toast.makeText(this, R.string.sel_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val speakNow: () -> Unit = {
            try {
                val engine = tts
                if (engine != null) {
                    try { engine.setLanguage(java.util.Locale.getDefault()) } catch (_: Exception) {}
                    engine.speak(text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "zephyr_sel")
                    Toast.makeText(this, R.string.sel_tts_on, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, R.string.sel_tts_fail, Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                Toast.makeText(this, R.string.sel_tts_fail, Toast.LENGTH_SHORT).show()
            }
        }
        val cur = tts
        if (cur != null) {
            speakNow()
        } else {
            try {
                tts = android.speech.tts.TextToSpeech(this) { status ->
                    // init callback arrives on a TTS thread — hop to main
                    main.post {
                        if (status == android.speech.tts.TextToSpeech.SUCCESS) speakNow()
                        else Toast.makeText(this, R.string.sel_tts_fail, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Exception) {
                Toast.makeText(this, R.string.sel_tts_fail, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Menu: clear current-site data (cookies, storage, cache) with confirmation. */
    /**
     * v1.7.38: the fire button (user: «добавить кнопку быстрое сгорание как у
     * duckduckgo»). One tap closes every tab and wipes the browsing trail —
     * history, cookies, cache, site storage, form data — then drops you on a
     * fresh home page.
     *
     * v1.7.55: WHAT it wipes is now the user's list (Настройки → Приватность →
     * Настроить кнопку) and the confirmation is a switch, so the button can be
     * either "ask me, then clear the trail" or a silent panic button. The
     * defaults are unchanged: the trail goes, bookmarks and passwords stay,
     * and anything heavier has to be switched on deliberately.
     */
    fun burnEverything() {
        if (!Prefs.burnConfirm) { doBurn(); return }
        ZDialogBuilder(this)
            .setTitle(R.string.burn_title)
            // the list is built from the user's own selection, so the warning
            // can never promise something different from what happens
            .setMessage(getString(R.string.burn_confirm_fmt, BurnOptions.summary(this)))
            .setPositiveButton(R.string.burn_go) { _, _ -> doBurn() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun doBurn() {
        BurnOptions.burn(this, ioScope)
        // a clean slate, whatever was selected
        try {
            if (tabs.tabs.isEmpty()) {
                tabs.newTab(Urls.DEFAULT_HOME, Prefs.alwaysIncognito)
                navigate(Urls.DEFAULT_HOME)
            }
        } catch (_: Throwable) {}
        Toast.makeText(this, R.string.burn_done, Toast.LENGTH_SHORT).show()
    }

    fun clearSiteDataCurrent() {
        val url = tabs.current?.pageUrlSnapshot ?: return
        if (url.isEmpty() || url == Urls.DEFAULT_HOME) return
        ZDialogBuilder(this)
            .setTitle(R.string.menu_clear_site)
            .setMessage(getString(R.string.clear_site_confirm))
            .setPositiveButton(R.string.delete) { _, _ -> clearSiteData(url) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---------------- context menu (rich, with icons) ----------------

    private fun showContextMenu(webView: WebView, hit: android.webkit.WebView.HitTestResult) {
        val url = hit.extra ?: return
        val isImage = hit.type == android.webkit.WebView.HitTestResult.IMAGE_TYPE ||
            hit.type == android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        val isLink = hit.type == android.webkit.WebView.HitTestResult.SRC_ANCHOR_TYPE ||
            hit.type == android.webkit.WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        if (!isImage && !isLink) return
        // v1.9.23: a link's own address (for an image-link) and its text come from
        // requestFocusNodeHref, asynchronously — the sheet opens once they are in,
        // or after a short wait without them. (The request used to be sent to the
        // plain `main` handler, so the link never arrived and «Открыть» on an
        // image-link opened the image.)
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
            webView.requestFocusNodeHref(hrefHandler.obtainMessage(MSG_FOCUS_HREF))
            main.postDelayed({ open(null, null) }, 300)
        } else presentContextMenu(webView, url, isImage = true, href = null, text = null)
    }

    /** Receiver of the pending requestFocusNodeHref answer (see [showContextMenu]). */
    private var pendingHref: ((String?, String?) -> Unit)? = null

    private fun presentContextMenu(webView: WebView, hitUrl: String, isImage: Boolean, href: String?, text: String?) {
        val linkUrl = if (isImage) href else (href ?: hitUrl)
        if (Prefs.actionSheets) {
            com.zephyr.browser.ui.WebContextMenu.show(this,
                imageUrl = if (isImage) hitUrl else null, linkUrl = linkUrl, linkText = text,
                referer = tabs.current?.pageUrlSnapshot, userAgent = webView.settings.userAgentString)
        } else {
            if (isImage && linkUrl != null) MenuSheets.updateLinkForImageMenu(this, linkUrl)
            MenuSheets.showContextMenu(this, hitUrl, isImage, linkUrl != null, ::contextAction)
        }
    }

    private val hrefHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(m: Message) {
            if (m.what == MSG_FOCUS_HREF) pendingHref?.invoke(m.data.getString("url"), m.data.getString("title"))
        }
    }

    fun contextAction(action: String, url: String, linkUrl: String?) {
        when (action) {
            "open_new" -> { tabs.newTab(url, tabs.current?.incognito ?: false); }
            "open_bg" -> { tabs.newTab(url, tabs.current?.incognito ?: false, select = false) }
            "open_private" -> { tabs.newTab(url, true) }
            "open" -> navigate(url)
            "download" -> startDownload(url)
            "copy" -> copyToClipboard(url)
            "copy_link" -> copyToClipboard(linkUrl ?: url)
            "share" -> shareLink(url, url)
            // v1.9.23: the search runs on THIS image (Lens / Yandex / Bing by address)
            "search_image" -> tabs.newTab(SearchEngines.imageSearchByUrl(Prefs.engineId, url), tabs.current?.incognito ?: false)
            "copy_text" -> copyToClipboard(url)
            "open_external" -> try {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(url)), getString(R.string.ctx_open_external)))
            } catch (_: Exception) { Toast.makeText(this, R.string.app_not_found, Toast.LENGTH_SHORT).show() }
            "copy_image", "share_image" -> withPageImage(url) { f ->
                val uri = WebImages.uriFor(this, f)
                if (action == "copy_image") {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newUri(contentResolver, "image", uri))
                    Toast.makeText(this, R.string.ctx_image_copied, Toast.LENGTH_SHORT).show()
                } else {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = WebImages.mimeOf(f)
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, getString(R.string.share_via)))
                }
            }
            "remind" -> com.zephyr.browser.tasks.RemindLater.ask(this, url, tabs.current?.title.orEmpty())
        }
    }

    /** v1.9.23: the page image at [url] as a local file (cookies, referer and UA of the tab). */
    private fun withPageImage(url: String, use: (java.io.File) -> Unit) {
        WebImages.fetch(this, url, tabs.current?.pageUrlSnapshot,
            tabs.current?.webView?.settings?.userAgentString) { f ->
            if (isFinishing || isDestroyed) return@fetch
            if (f == null) Toast.makeText(this, R.string.ctx_image_failed, Toast.LENGTH_SHORT).show()
            else try { use(f) } catch (_: Exception) {
                Toast.makeText(this, R.string.ctx_image_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun copyToClipboard(text: String) {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Zephyr", text))
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
            if (Prefs.clipboardClear) {
                main.postDelayed({
                    try { if (cm.primaryClip?.itemCount ?: 0 > 0) cm.clearPrimaryClip() } catch (_: Exception) {}
                }, 30000)
            }
        } catch (_: Exception) {}
    }

    // ---------------- downloads ----------------

    fun onDownloadRequested(url: String, userAgent: String?, contentDisposition: String?, mime: String?, size: Long) {
        // v1.9.27: a tile on home that turned out to be a file — no page is coming
        tabs.current?.takeIf { it === homeHeldFor }?.let { cancelHomeHold(it) }
        val fromHeader = Urls.parseContentDisposition(contentDisposition)
        val wv = tabs.current?.webView
        if (fromHeader != null || wv == null) {
            showDownloadDialog(url, userAgent, mime, size, fromHeader ?: Urls.guessName(url))
            return
        }
        // v1.9.27 (user: «качает без расширения, имя — зашифрованные символы»): the
        // name the page put on its download link (Scripts.BLOB_KEEP) — a blob:
        // address carries none, and WebView does not pass the download attribute
        wv.evaluateJavascript("(function(){try{return (window.__zDlNames||{})[" +
            org.json.JSONObject.quote(url) + "]||'';}catch(e){return '';}})()") { raw ->
            val given = try { org.json.JSONArray("[$raw]").optString(0) } catch (_: Exception) { "" }
                .substringAfterLast('/').substringAfterLast('\\').trim()
            showDownloadDialog(url, userAgent, mime, size, given.ifEmpty { Urls.guessName(url) })
        }
    }

    private fun showDownloadDialog(url: String, userAgent: String?, mime: String?, size: Long, suggested: String) {
        if (isFinishing) return
        val name = suggested.ifEmpty { "file" }
        val sizeText = if (size > 0) android.text.format.Formatter.formatFileSize(this, size) else getString(R.string.dl_unknown_size)
        ZDialogBuilder(this)
            .setTitle(R.string.dl_title)
            .setMessage(getString(R.string.dl_msg, name, sizeText))
            .setPositiveButton(R.string.dl_download_btn) { _, _ -> startDownload(url, userAgent, mime, name) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun startDownload(url: String, userAgent: String? = null, mime: String? = null, name: String = Urls.guessName(url)) {
        // v1.7.6 (user: «ссылки типа …/images?q=tbn:…»): query-only CDN URLs produce
        // useless names ("images"); extension-less generic names get a timestamped
        // image_ name — the engine's mime sniffing appends the real extension.
        val dlName = if (name.isBlank() || name == "file" || name == "images" || name == "image" || name == "get")
            "image_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        else name
        // v1.7.4: data: URIs (inline base64 images — what many modern sites hand to a
        // long-press "save image") never touch the network; they are decoded and
        // stored directly. The old engine died on them with «Загрузка не удалась».
        if (url.startsWith("data:", ignoreCase = true)) {
            val parsed = DownloadEngine.parseDataUri(url)
            if (parsed == null) {
                Toast.makeText(this, R.string.dl_failed, Toast.LENGTH_SHORT).show()
                return
            }
            val nm = if (dlName.isBlank() || dlName == "file") "image_" +
                java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
            else dlName
            DownloadEngine.enqueueBytes(url, nm, parsed.first, parsed.second, onFinish = { ok ->
                Toast.makeText(this, if (ok) R.string.dl_complete else R.string.dl_failed, Toast.LENGTH_SHORT).show()
            })
            return
        }
        // v1.7.4: blob: URLs only exist inside the page's JS context — the WebView
        // fetches the bytes and hands them to the native bridge as base64.
        if (DownloadEngine.isBlobUrl(url)) {
            downloadBlobViaPage(url, name, mime)
            return
        }
        val cookies = try { PrivateProfile.cookies(tabs.current?.incognito == true).getCookie(url) } catch (_: Exception) { null }
        val referer = tabs.current?.pageUrlSnapshot
        val ua = userAgent ?: tabs.current?.webView?.settings?.userAgentString
        val m = mime ?: DownloadEngine.guessMime(dlName)
        // v1.7.7 (user: «уведомление загрузка началась → загрузка не удалась → фото
        // скачал системный загрузчик»): the chain is now QUIET — the native attempt
        // no longer posts a failure notification while fallbacks are still running.
        // One progress notification stays alive; the single FINAL verdict is posted
        // by whichever stage actually finishes the job.
        DownloadEngine.enqueue(
            DownloadEngine.Request(url, dlName, m, ua, cookies, referer),
            quiet = true,
            onStarted = { entryId -> chainEntryIds[url] = entryId },
            onFinish = { ok ->
                if (ok) {
                    chainEntryIds.remove(url)
                    Toast.makeText(this, R.string.dl_complete, Toast.LENGTH_SHORT).show()
                } else if (url.startsWith("http")) {
                    // v1.7.5: retry the SAME URL INSIDE the page — the fetch runs on
                    // the real browser network stack (cookies, TLS fingerprint, HTTP/2),
                    // which is exactly what CDNs 403-ing our HttpURLConnection accept.
                    // v1.7.7: final resort — the SYSTEM downloader with its own network
                    // stack; its native notification is HIDDEN and our receiver posts
                    // the completion from Zephyr (feels like a Zephyr download).
                    downloadViaPageFetch(url, dlName, m)
                } else {
                    val quietId = chainEntryIds.remove(url)
                    if (quietId != null) {
                        DownloadEngine.finishQuiet(quietId, false, dlName, "", 0, m)
                    }
                    Toast.makeText(this, R.string.dl_failed, Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    /** v1.7.7: download-chain journal rows per URL (quiet notifications resolved later). */
    private val chainEntryIds = HashMap<String, Long>()

    /** v1.7.5: page-side fetch fallback — runs fetch(url) INSIDE the current page and
     *  delivers the payload via [ZephyrBridge.onFetchData]. Fires the system
     *  download manager if the fetch never reports back (CSP / dead page).
     *  v1.7.6 CORS FIX (gstatic photo downloads): the old fetch used
     *  credentials:'include' — public image CDNs answer Access-Control-Allow-Origin:*
     *  which is REJECTED together with credentials, so every thumbnail fetch died
     *  and fell through to the SYSTEM downloader («фотки скачались моим мобильным
     *  загрузчиком»!). The fetch now goes WITHOUT credentials first (works for
     *  ACAO:* hosts) and retries WITH credentials only if that fails. */
    private fun downloadViaPageFetch(url: String, name: String, mime: String?) {
        val wv = tabs.current?.webView
        if (wv == null) { downloadViaSystem(url, name, tabs.current?.pageUrlSnapshot); return }
        pendingFetchUrl = url
        val urlQ = org.json.JSONObject.quote(url)
        val nameQ = org.json.JSONObject.quote(name.ifBlank { "file" })
        val mimeQ = org.json.JSONObject.quote(mime ?: "")
        val js = "(function(){try{" +
            "function go(inc){return fetch(" + urlQ + ",inc?{credentials:'include'}:undefined)" +
            ".then(function(r){if(!r.ok)throw 0;return r.blob();});}" +
            "go(false).catch(function(){return go(true);})" +
            ".then(function(b){" +
            "if(b.size>14*1024*1024){try{window.Zephyr.onFetchData(" + urlQ + ",'','');}catch(e){}return;}" +
            "var fr=new FileReader();" +
            "fr.onload=function(){try{window.Zephyr.onFetchData(" + urlQ + "," + nameQ + "," + mimeQ + "," +
            "String(fr.result).split(',')[1]||'');}catch(e){}};" +
            "fr.onerror=function(){try{window.Zephyr.onFetchData(" + urlQ + ",'','');}catch(e){}};" +
            "fr.readAsDataURL(b);})" +
            ".catch(function(){try{window.Zephyr.onFetchData(" + urlQ + ",'','');}catch(e){}});}catch(e){}})();"
        wv.evaluateJavascript(js, null)
        Toast.makeText(this, R.string.dl_started, Toast.LENGTH_SHORT).show()
        // watchdog: 20 s without a report → hand the URL to the system downloader
        main.postDelayed({
            if (pendingFetchUrl == url) {
                pendingFetchUrl = null
                downloadViaSystem(url, name, tabs.current?.pageUrlSnapshot)
            }
        }, 20000)
    }

    /** v1.7.5 entry from the JS bridge — the page-side fetch reported back. */
    fun acceptFetchData(url: String, name: String, mime: String, b64: String) {
        if (pendingFetchUrl == url) pendingFetchUrl = null
        if (b64.isBlank() || name.isBlank()) {
            // v1.7.12: keep the REAL page-provided name (query-style photo URLs make
            // Urls.guessName produce junk like "images" with no extension) and tell
            // the system downloader which page asked for the file — anti-hotlink
            // CDNs 403 requests without a Referer.
            downloadViaSystem(url, name.ifBlank { Urls.guessName(url) }, tabs.current?.pageUrlSnapshot)
            return
        }
        val bytes = try {
            android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        } catch (_: Exception) {
            downloadViaSystem(url, name); return
        }
        if (bytes.isEmpty()) { downloadViaSystem(url, name); return }
        // v1.7.7: the page-fetch stage succeeded — resolve the chain's quiet row
        // with the success (a fresh row is created by enqueueBytes for the record).
        val quietId = chainEntryIds.remove(url)
        if (quietId != null) DownloadEngine.clearNotification(quietId)
        DownloadEngine.enqueueBytes("fetch:", name, mime, bytes, onFinish = { ok ->
            Toast.makeText(this, if (ok) R.string.dl_complete else R.string.dl_failed, Toast.LENGTH_SHORT).show()
        })
    }

    /** v1.7.5 LAST RESORT: the system DownloadManager (its own network stack, own
     *  notification). v1.7.6: the file now lands in the PUBLIC Downloads folder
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
                rq.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, safe)
            } catch (_: Exception) {
                rq.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safe)
                publicDir = true
            }
            tabs.current?.webView?.settings?.userAgentString?.let {
                try { rq.addRequestHeader("User-Agent", it) } catch (_: Exception) {}
            }
            try {
                PrivateProfile.cookies(tabs.current?.incognito == true).getCookie(url)?.let {
                    if (it.isNotBlank()) rq.addRequestHeader("Cookie", it)
                }
            } catch (_: Exception) {}
            // v1.7.12: anti-hotlink CDNs 403 the system downloader without a
            // Referer — pass the page URL along like the native engine does.
            if (!referer.isNullOrBlank()) {
                try { rq.addRequestHeader("Referer", referer) } catch (_: Exception) {}
            }
            val dm = getSystemService(DOWNLOAD_SERVICE) as android.app.DownloadManager
            val id = dm.enqueue(rq)
            ioScope.launch {
                try {
                    db.downloadDao().insert(com.zephyr.browser.db.DownloadEntry(
                        url = url, fileName = safe, mime = DownloadEngine.guessMime(safe),
                        path = "dm:$id", size = 0, status = 0))
                } catch (_: Exception) {}
            }
            // v1.7.7: resolve the QUIET chain row — the system stage took over; the
            // App.kt ACTION_DOWNLOAD_COMPLETE receiver finishes the journal entry and
            // posts the completion as a ZEPHYR notification (system one is hidden).
            val quietId = chainEntryIds.remove(url)
            if (quietId != null) DownloadEngine.clearNotification(quietId)
            Toast.makeText(this, R.string.dl_system_queued, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            val quietId = chainEntryIds.remove(url)
            if (quietId != null) {
                DownloadEngine.finishQuiet(quietId, false, safe, "", 0, DownloadEngine.guessMime(safe))
            } else {
                Toast.makeText(this, R.string.dl_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** URL of the download currently being retried inside the page (watchdog slot). */
    private var pendingFetchUrl: String? = null

    /** v1.7.4: fetches a blob: URL inside the page (the ONLY place it exists) and
     *  delivers the bytes to [com.zephyr.browser.MainActivity.ZephyrBridge.onBlobData]. */
    private fun downloadBlobViaPage(url: String, name: String, mime: String?) {
        val wv = tabs.current?.webView
        if (wv == null) {
            Toast.makeText(this, R.string.dl_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val urlQ = org.json.JSONObject.quote(url)
        val nameQ = org.json.JSONObject.quote(name.ifBlank { "file" })
        val mimeQ = org.json.JSONObject.quote(mime ?: "")
        // v1.9.27: the Blob the page kept (Scripts.BLOB_KEEP) first — the page may
        // have revoked the address already; a failure is REPORTED (empty payload →
        // «download failed») instead of the silent «started» and nothing after it
        val js = "(function(){function fail(){try{window.Zephyr.onBlobData(" + nameQ + "," + mimeQ + ",'');}catch(e){}}" +
            "try{var k=window.__zBlobs&&window.__zBlobs[" + urlQ + "];" +
            "(k?Promise.resolve(k):fetch(" + urlQ + ").then(function(r){return r.blob();}))" +
            ".then(function(b){var fr=new FileReader();" +
            "fr.onload=function(){try{window.Zephyr.onBlobData(" + nameQ + "," + mimeQ + "," +
            "String(fr.result).split(',')[1]||'');}catch(e){}};" +
            "fr.onerror=fail;fr.readAsDataURL(b);})" +
            ".catch(fail);}catch(e){fail();}})();"
        wv.evaluateJavascript(js, null)
        Toast.makeText(this, R.string.dl_started, Toast.LENGTH_SHORT).show()
    }

    /** v1.7.4: entry point from the JS bridge — a blob: payload fetched by the page. */
    fun acceptBlobDownload(name: String, mime: String, b64: String) {
        if (b64.isBlank()) {
            Toast.makeText(this, R.string.dl_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val bytes = try {
            android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.dl_failed, Toast.LENGTH_SHORT).show()
            return
        }
        if (bytes.isEmpty()) {
            Toast.makeText(this, R.string.dl_failed, Toast.LENGTH_SHORT).show()
            return
        }
        DownloadEngine.enqueueBytes("blob:", name, mime, bytes, onFinish = { ok ->
            Toast.makeText(this, if (ok) R.string.dl_complete else R.string.dl_failed, Toast.LENGTH_SHORT).show()
        })
    }

    // ---------------- find in page ----------------

    private fun setupFindBar() {
        findInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                doFind(true)
                true
            } else false
        }
        findViewById<ImageButton>(R.id.btnFindNext).setOnClickListener { doFind(true) }
        findViewById<ImageButton>(R.id.btnFindPrev).setOnClickListener { doFind(false) }
        findViewById<ImageButton>(R.id.btnFindClose).setOnClickListener { hideFindBar() }
    }

    fun showFindBar() {
        findBar.visibility = View.VISIBLE
        findInput.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(findInput, 0)
    }

    private fun hideFindBar() {
        findBar.visibility = View.GONE
        findInput.setText("")
        findCount.text = ""
        tabs.current?.webView?.evaluateJavascript("window.stop&&window.stop();", null)
        clearFind()
    }

    private fun clearFind() {
        tabs.current?.webView?.evaluateJavascript(
            "(function(){try{var z=document.getElementById('__zephyrFind');if(z){z.remove();}}catch(e){}})();", null)
    }

    private fun doFind(next: Boolean) {
        val q = findInput.text.toString()
        if (q.isEmpty()) return
        val wv = tabs.current?.webView ?: return
        wv.findAllAsync(q)
        wv.findNext(next)
        findCount.text = "?"
    }

    // ---------------- permissions & geo ----------------

    fun requestGeolocation(origin: String, callback: GeolocationPermissions.Callback) {
        lastGeoOrigin = origin
        lastGeoCallback = callback
        val originHost = Urls.domainOf(origin)
        ioScope.launch {
            var decision: Int? = null
            try { decision = db.sitePermissionDao().byOrigin(origin)?.location } catch (_: Exception) {}
            main.post {
                when (decision) {
                    1 -> geoRespond(true)
                    0 -> geoRespond(false)
                    else -> {
                        ZDialogBuilder(this@MainActivity)
                            .setTitle(R.string.geo_title)
                            .setMessage(getString(R.string.geo_msg, originHost))
                            .setPositiveButton(R.string.allow) { _, _ ->
                                rememberPermission(origin, "location", 1)
                                geoRespond(true)
                            }
                            .setNegativeButton(R.string.block) { _, _ ->
                                rememberPermission(origin, "location", 0)
                                geoRespond(false)
                            }
                            .show()
                    }
                }
            }
        }
    }

    private fun geoRespond(allow: Boolean) {
        val cb = lastGeoCallback ?: return
        val origin = lastGeoOrigin ?: return
        cb.invoke(origin, allow, false)
        if (allow) {
            // also needs app-level permission
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), GEO_PERM_RC)
            }
        }
    }

    fun requestWebPermission(request: PermissionRequest) {
        pendingPermissionRequest = request
        val perms = request.resources
        val needsCamera = perms.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
        val needsMic = perms.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
        val origin = (request.origin?.toString() ?: "").removeSuffix("/")
        if (!needsCamera && !needsMic) {
            request.deny()
            return
        }
        val what = when {
            needsCamera && needsMic -> getString(R.string.perm_camera_mic)
            needsCamera -> getString(R.string.perm_camera)
            else -> getString(R.string.perm_mic)
        }
        ZDialogBuilder(this)
            .setTitle(R.string.perm_title)
            .setMessage(getString(R.string.perm_msg, what, Urls.domainOf(origin)))
            .setPositiveButton(R.string.allow) { _, _ ->
                val appPerms = buildList {
                    if (needsCamera) add(Manifest.permission.CAMERA)
                    if (needsMic) add(Manifest.permission.RECORD_AUDIO)
                }
                val missing = appPerms.filter {
                    ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
                }
                if (missing.isEmpty()) {
                    pendingPermissionRequest?.grant(request.resources)
                } else {
                    requestPermissions(missing.toTypedArray(), if (needsCamera) CAMERA_PERM_RC else MIC_PERM_RC)
                }
            }
            .setNegativeButton(R.string.block) { _, _ -> pendingPermissionRequest?.deny() }
            .show()
    }

    fun cancelPermissionRequest(request: PermissionRequest?) {
        request?.deny()
        if (pendingPermissionRequest === request) pendingPermissionRequest = null
    }

    private fun rememberPermission(origin: String, field: String, value: Int) {
        ioScope.launch {
            try {
                val dao = db.sitePermissionDao()
                val existing = dao.byOrigin(origin)
                val updated = when (field) {
                    "location" -> (existing ?: SitePermissionEntity(origin)).copy(location = value)
                    "camera" -> (existing ?: SitePermissionEntity(origin)).copy(camera = value)
                    else -> (existing ?: SitePermissionEntity(origin)).copy(mic = value)
                }
                dao.insert(updated)
            } catch (_: Exception) {}
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        when (requestCode) {
            CAMERA_PERM_RC -> pendingPermissionRequest?.let {
                if (granted) it.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
                else it.deny()
            }
            MIC_PERM_RC -> pendingPermissionRequest?.let {
                if (granted) it.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                else it.deny()
            }
            // v1.7.55: the provider-side voice route asks for the microphone on
            // first use — carry on into it instead of making the user tap again
            VOICE_RC -> if (granted) startVoiceSearch()
            CAMERA_AI_RC -> if (granted) openAiCamera()
            // v1.7.69: the same resume for the AI composer microphone
            AI_VOICE_RC -> {
                val cb = pendingAiVoice
                pendingAiVoice = null
                if (granted && cb != null) startAiVoiceInput(cb)
            }
        }
    }

    /**
     * v1.7.1 FIX 3: one-time polite ask for the permissions a browser actually needs —
     * media/storage access for downloads and (on Android 13+) notifications. The
     * "asked_v171" flag is written BEFORE the ask, so this fires exactly once ever and
     * denial is final (and silent). Already-granted entries are filtered out; when the
     * platform auto-satisfies everything, no dialog is shown at all. No rationale UI —
     * the system dialog names the permissions itself.
     */
    private fun maybeAskStartupPermissions() {
        val sp = getSharedPreferences("zephyr_perms", Context.MODE_PRIVATE)
        if (sp.getBoolean("asked_v171", false)) return
        sp.edit().putBoolean("asked_v171", true).apply()
        val wanted = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)
            wanted.add(Manifest.permission.READ_MEDIA_IMAGES)
            wanted.add(Manifest.permission.READ_MEDIA_VIDEO)
        } else if (Build.VERSION.SDK_INT >= 29) {
            wanted.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        } else {
            wanted.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            wanted.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return
        ActivityCompat.requestPermissions(this, missing.toTypedArray(), STARTUP_PERMS_RC)
    }

    // ---------------- file chooser ----------------

    fun chooseFile(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams?) {
        fileCallback?.onReceiveValue(null)
        fileCallback = callback
        val intents = mutableListOf<Intent>()
        // gallery/documents
        Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*", "audio/*", "application/pdf", "text/*"))
        }.let { intents.add(it) }
        // camera capture
        try {
            cameraFile = File(cacheDir, "camera_${System.currentTimeMillis()}.jpg")
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", cameraFile!!)
            Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                clipData = ClipData.newRawUri("photo", uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.let { intents.add(it) }
        } catch (_: Exception) {}
        val chooser = Intent.createChooser(intents.removeAt(0), getString(R.string.choose_file))
        chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, intents.toTypedArray())
        try {
            startActivityForResult(chooser, FILE_RC)
        } catch (_: Exception) {
            fileCallback = null
        }
    }

    // ---------------- v1.7.25: AI chat attachments ----------------

    /** Set by the AI chat sheet right before it opens the system picker. */
    var aiAttachCallback: ((List<Uri>) -> Unit)? = null

    /** Open the system picker for the AI chat: images only, or any document. */
    /**
     * v1.7.76: the camera as an input to the assistant.
     *
     * Asks for the permission first when it is missing, because CameraX simply
     * shows a black preview otherwise and the user is left guessing.
     */
    fun openAiCamera() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), CAMERA_AI_RC)
            return
        }
        try {
            startActivity(Intent(this, com.zephyr.browser.ui.CameraAiActivity::class.java))
        } catch (_: Exception) {
            Toast.makeText(this, R.string.cam_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun pickAiAttachment(imagesOnly: Boolean, onPicked: (List<Uri>) -> Unit) {
        aiAttachCallback = onPicked

        // v1.7.78 (user: «в пункте изображения открывается внутренняя память,
        // а приложения галереи нет — так удобнее найти фото быстрее»).
        //
        // ACTION_OPEN_DOCUMENT speaks only to document providers, which is why
        // it showed a file tree and no gallery. For pictures the right verb is
        // GET_CONTENT through a chooser: the gallery, the photo apps and the
        // file browser all offer themselves, and the user picks the one they
        // think in.
        if (imagesOnly) {
            val get = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            try {
                startActivityForResult(
                    Intent.createChooser(get, getString(R.string.ai_attach_photo)),
                    AI_ATTACH_RC
                )
                return
            } catch (_: Exception) {
                // fall through to the document picker below
            }
        }

        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (imagesOnly) "image/*" else "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            // v1.7.69 FIX (user: «выбираешь Документы — а там и фото тоже»).
            // "image/*" was in this list, so the document picker offered the
            // whole gallery. Documents are documents; photos have their own
            // entry in the menu.
            if (!imagesOnly) putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "text/*", "application/pdf", "application/json",
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/zip", "application/xml", "text/csv"
                )
            )
        }
        try {
            startActivityForResult(i, AI_ATTACH_RC)
        } catch (_: Exception) {
            aiAttachCallback = null
            Toast.makeText(this, R.string.choose_file, Toast.LENGTH_SHORT).show()
        }
    }


    /** v1.7.26: dictate straight into the AI chat composer. */
    var aiVoiceCallback: ((String) -> Unit)? = null

    /**
     * v1.7.69 FIX (user: «на главном экране голос работает, а в диалоге ИИ
     * пишет „недоступен" — там две разные реализации?»).
     *
     * There were. v1.7.55 gave [startVoiceSearch] a fallback for phones without
     * Google's recogniser — record here, transcribe through the user's own AI
     * provider — and this one, written earlier and living a few lines away,
     * never got it. Fixing one button and not looking for the other was my
     * oversight; both now take the same route.
     */
    fun startAiVoiceInput(onText: (String) -> Unit) {
        if (useSystemRecogniser()) {
            aiVoiceCallback = onText
            try {
                startActivityForResult(
                    Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(
                            android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                        )
                        putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, getString(R.string.ai_voice))
                    }, AI_VOICE_RC
                )
                return
            } catch (_: Exception) {
                aiVoiceCallback = null
            }
        }
        voiceWithoutSystem(R.string.ai_voice, AI_VOICE_RC, onText)
    }

    /** Set while the microphone permission dialog is up for the AI composer. */
    private var pendingAiVoice: ((String) -> Unit)? = null

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            AUTH_RC -> {
                // v1.4.2 FIX 7: device credential confirmed → inject the saved login
                if (resultCode == Activity.RESULT_OK) performPendingAutofill()
                else { pendingAutofillTab = null; pendingAutofillCreds = null }
            }
            VOICE_RC -> {
                if (resultCode == Activity.RESULT_OK) {
                    data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                        ?.firstOrNull()?.let { spoken ->
                            navigate(Urls.normalize(spoken) { q -> SearchEngines.searchUrl(Prefs.engineId, q) })
                        }
                }
            }
            AI_VOICE_RC -> {
                val cb = aiVoiceCallback
                aiVoiceCallback = null
                if (resultCode == Activity.RESULT_OK) {
                    data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                        ?.firstOrNull()?.let { cb?.invoke(it) }
                }
            }
            AI_ATTACH_RC -> {
                val cb = aiAttachCallback
                aiAttachCallback = null
                val uris = ArrayList<Uri>()
                if (resultCode == Activity.RESULT_OK && data != null) {
                    data.clipData?.let { clip ->
                        for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
                    } ?: data.data?.let { uris.add(it) }
                }
                for (u in uris) {
                    try {
                        contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: Exception) {}
                }
                cb?.invoke(uris)
            }
            FILE_RC -> {
                var results: Array<Uri>? = null
                if (resultCode == Activity.RESULT_OK) {
                    if (data?.data != null) results = arrayOf(data.data!!)
                    else if (data?.clipData != null) {
                        val n = data.clipData!!.itemCount
                        results = (0 until n).map { data.clipData!!.getItemAt(it).uri }.toTypedArray()
                    } else if (cameraFile?.exists() == true) {
                        results = arrayOf(android.net.Uri.fromFile(cameraFile))
                    }
                }
                fileCallback?.onReceiveValue(results)
                fileCallback = null
            }
        }
    }

    // ---------------- v1.9.22: media outside the page, tab memory, recovery ----------------

    /** Asks the page (every frame) to show its video over the whole viewport,
     *  or to put it back. Used where the WebView is shown smaller than the page
     *  was laid out for: the floating player and the PiP window. */
    private fun setVideoFocus(wv: WebView, on: Boolean) {
        // focus mode pins the video to the top of the page in the window's shape
        // (the floating window shows that band — see FloatStage)
        val js = if (on) "window.__zMediaCmd&&window.__zMediaCmd('focuson',$floatAspect)"
                 else "window.__zMediaCmd&&window.__zMediaCmd('focusoff',0)"
        try { wv.evaluateJavascript(js, null) } catch (_: Exception) {}
    }

    private fun isInPipMode(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode

    /** v1.9.26: the tab whose page keeps «seeing» itself visible while the browser
     *  is away (read by the bridge from page threads; -1 = none). */
    @Volatile private var keepPlayingTabId = -1L

    /** The tab whose media goes on while the browser is not in front: the
     *  video in the PiP window, or with «background playback» the tab that plays. */
    private fun mediaKeepAliveTab(): TabManager.Tab? {
        // v1.9.26 (user: «при сворачивании появляется мини-плеер и ставится на
        // паузу»): the PiP window is only REQUESTED in onUserLeaveHint — onPause
        // comes before the system reports the mode, so the playing tab was paused
        // on its way into the window. The tab the window was asked for counts now.
        pipTab?.let { return it }
        if (isInPipMode()) return tabs.current
        if (!Prefs.bgPlayback) return null
        return tabs.tabs.firstOrNull { it.id == MediaControls.tabId && it.mediaPlaying }
            ?: tabs.tabs.firstOrNull { it.mediaPlaying }
    }

    /** The media notification was tapped: show the tab that plays. */
    private fun showMediaTab() {
        val tab = tabs.tabs.firstOrNull { it.id == MediaControls.tabId } ?: return
        if (tab === floatingTab) { expandFloatingPlayer(); return }
        if (tabSwitcher.visibility == View.VISIBLE) closeTabSwitcher()
        if (tabs.current === tab) onTabSwitched(tab) else tabs.select(tab)
    }

    // --- system picture-in-picture ---

    /** The tab shown in the PiP window (null when not in PiP). */
    private var pipTab: TabManager.Tab? = null
    /** The floating window's controls (and the close target) hidden while in PiP. */
    private val pipHiddenViews = ArrayList<View>()

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterPipIfPlaying()
    }

    /**
     * v1.9.26 (user: «видео играет, иду в настройки — мерцает, видео уходит в
     * плавающий, потом открываются настройки»): Android reports a user leave
     * also when the app opens a screen of its own, and the video was floated
     * and sent to PiP on the way to Settings. The browser's own screens are not
     * a leave — they are started as such (FLAG_ACTIVITY_NO_USER_ACTION), so
     * only Home / another app brings the PiP window. Every start path
     * (startActivity, result launchers) ends here.
     */
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        if (intent.component?.packageName == packageName || intent.`package` == packageName) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        }
        super.startActivityForResult(intent, requestCode, options)
    }

    /** Home pressed while a video plays → the video goes on in the system PiP window.
     *  v1.9.26 (user: «два плеера — оставь только плавающий»): there is ONE player.
     *  A video playing on the page (or in fullscreen) is floated first, exactly as
     *  the menu does, and the PiP window shows the floating player — the old
     *  separate path, which moved the whole page into the window, is gone. */
    private fun enterPipIfPlaying() {
        if (!Prefs.autoPip || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        // already in the window (Home pressed again while it shows): nothing to enter
        if (isInPipMode()) return
        if (floatingTab == null) {
            val tab = tabs.current ?: return
            if (!tab.mediaPlaying || tab.videoW <= 0) return
            val fullscreen = chromeClient.activeCustomView() != null
            if (!fullscreen && !isTabPageVisibleNow(tab)) return
            floatCurrentTab()
        }
        val tab = floatingTab ?: return
        if (!tab.mediaPlaying) return
        val r = floatAspectOf(tab).coerceIn(1 / 2.39f, 2.39f)
        val ratio = android.util.Rational((r * 1000).toInt(), 1000)
        pipTab = tab
        try {
            enterPictureInPictureMode(
                android.app.PictureInPictureParams.Builder().setAspectRatio(ratio).build())
        } catch (_: Exception) { pipTab = null }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        if (inPip) { showPipSurface(); return }
        hidePipSurface()
        // v1.9.27 (user: «развернуть из окна — открывается браузер с плавающим,
        // жму ещё раз — только тогда сайт; крестик на окне — видео играет
        // дальше»): leaving the system window is one of two things, told apart
        // by the lifecycle as Android documents it. ✕ closed it: the activity
        // stays stopped — the player is closed for good (media paused, the
        // floating player and the media card gone). Expand: the user wants the
        // video — straight back to its page, not to the floating player.
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            closeFloatingPlayer()
        } else {
            expandFloatingPlayer()
        }
    }

    private class PipFloatPlace(val lp: ViewGroup.LayoutParams, val x: Float, val y: Float)
    /** Where the floating window was before it filled the PiP window. */
    private var pipFloatPlace: PipFloatPlace? = null

    /** The floating window becomes the whole PiP window: only the video shows
     *  (its stage keeps the page laid out at full size — see FloatStage).
     *  v1.9.26 (user: «двигаю картинку в картинке — чёрный фон поверх видео»):
     *  set up once per PiP session — a second call saved the window it had
     *  itself made full-size as the place to return to. */
    private fun showPipSurface() {
        if (pipFloatPlace != null) return
        val fw = floatingWindow ?: return
        pipHiddenViews.clear()
        pipFloatPlace = PipFloatPlace(fw.layoutParams, fw.translationX, fw.translationY)
        for (i in 0 until fw.childCount) {
            val c = fw.getChildAt(i)
            if (c !== floatingStage && c.visibility == View.VISIBLE) { c.visibility = View.GONE; pipHiddenViews += c }
        }
        floatCloseTarget?.takeIf { it.visibility == View.VISIBLE }?.let { it.visibility = View.GONE; pipHiddenViews += it }
        fw.translationX = 0f
        fw.translationY = 0f
        fw.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    /** Back from PiP (expanded, or closed): the floating player returns to its corner. */
    private fun hidePipSurface() {
        pipHiddenViews.forEach { it.visibility = View.VISIBLE }
        pipHiddenViews.clear()
        pipTab = null
        val place = pipFloatPlace ?: return
        pipFloatPlace = null
        floatingWindow?.let { fw ->
            fw.layoutParams = place.lp
            fw.translationX = place.x
            fw.translationY = place.y
        }
    }

    override fun onStop() {
        super.onStop()
        takeStepUnderPanel()
        runAfterLeave()
        // The window is gone: the app was left, or the PiP window was closed.
        // Media stops unless «background playback» keeps the playing tab.
        val keep = mediaKeepAliveTab()
        pauseAllMedia(except = keep)
        for (t in tabs.tabs) if (t !== keep) t.webView?.let { try { it.onPause() } catch (_: Exception) {} }
    }

    // --- tab sleeping ---

    private val sleepTick: Runnable = object : Runnable {
        override fun run() {
            if (Prefs.tabSleep) tabs.sleepIdle(Prefs.tabSleepMinutes * 60_000L)
            main.postDelayed(this, SLEEP_CHECK_MS)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Memory is short (not merely «the app was hidden»): every tab not on
        // screen gives its WebView back. It comes back from its saved state.
        @Suppress("DEPRECATION")
        val pressure = level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (pressure && Prefs.tabSleep && ::tabs.isInitialized) tabs.sleepAllBackground()
    }

    /** A WebView's renderer died. Before, the CURRENT tab was closed whatever
     *  WebView it was. Now the dead one's tab just sleeps (history kept) and,
     *  when it is on screen, comes straight back. */
    fun onRenderGone(view: WebView): Boolean {
        val tab = tabs.tabs.firstOrNull { it.webView === view }
        if (tab == null) {
            try { (view.parent as? ViewGroup)?.removeView(view); view.destroy() } catch (_: Exception) {}
            return true
        }
        if (tab === floatingTab) detachFloatingUi()
        val onScreenTab = tab === tabs.current
        tabs.sleep(tab)
        if (onScreenTab) {
            Toast.makeText(this, R.string.renderer_crashed, Toast.LENGTH_SHORT).show()
            onTabSwitched(tab)
        }
        return true
    }

    // --- crash recovery ---

    private val sessionSaveTask = Runnable { tabs.saveSession() }

    /** The session file follows the pages, so a crash loses at most ~2 s. */
    private fun scheduleSessionSave() {
        main.removeCallbacks(sessionSaveTask)
        main.postDelayed(sessionSaveTask, 2000)
    }

    private fun offerCrashRestore() {
        if (isFinishing) return
        ZDialogBuilder(this)
            .setTitle(R.string.crash_restore_title)
            .setMessage(R.string.crash_restore_msg)
            .setPositiveButton(R.string.crash_restore_yes) { _, _ ->
                val start = tabs.current?.takeIf { it.isHome }   // the blank tab of this run
                val back = tabs.restoreSession(force = true)
                if (back.isEmpty()) return@setPositiveButton
                val sel = tabs.restoreSelection(back)
                tabs.select(sel)
                if (start != null && start !== sel) tabs.closeTab(start, selectReplacement = false, remember = false)
            }
            .setNegativeButton(R.string.crash_restore_no, null)
            .show()
    }

    // ---------------- popups & fullscreen ----------------

    fun createPopupWebView(parent: WebView?): WebView {
        val incognito = tabs.current?.incognito ?: false
        val opener = tabs.current
        // v1.9.22: born in the background; PopupGuard shows it once its first
        // URL is known not to be an ad (no opener: nothing to judge against)
        val tab = tabs.newTab("about:blank", incognito, select = opener == null)
        if (opener != null) popupGuard.register(tab, opener)
        val wv = tabs.ensureWebView(tab)
        wireWebView(wv, tab)
        return wv
    }

    // ---------------- v1.9.27: recently closed tabs ----------------

    /**
     * The «Вкладка закрыта · Вернуть» bar after the user closed tabs (Prefs.closedTabUndo).
     * The tabs are in RecentlyClosed either way; the bar is the quick way back.
     */
    fun offerReopen(entries: List<RecentlyClosed.Entry>, message: String? = null) {
        if (entries.isEmpty() || !Prefs.closedTabUndo) return
        val anchor: View = if (tabSwitcher.visibility == View.VISIBLE) tabSwitcher else webContainer
        com.google.android.material.snackbar.Snackbar
            .make(anchor, message ?: getString(R.string.rc_tab_closed), com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
            .setAction(R.string.rc_undo) {
                // back in their old order; the first one shown unless the switcher is open
                val inSwitcher = tabSwitcher.visibility == View.VISIBLE
                val back = entries.sortedBy { it.index }.mapNotNull { e ->
                    RecentlyClosed.take(this, e.id)?.let { tabs.reopenClosed(it, select = false) }
                }
                if (back.isEmpty()) return@setAction
                // the blank tab put in place of the closed ones has no reason to stay
                tabs.tabs.filter { it.isHome && it.pageUnderHome == null && it !in back && it.incognito == back[0].incognito }
                    .takeIf { tabs.tabs.size > it.size }?.forEach { tabs.closeTab(it, selectReplacement = false, remember = false) }
                if (!inSwitcher || tabs.current == null) tabs.select(back.last())
                tabs.saveSession()
            }
            .show()
    }

    /** Opens a closed tab again, in front. */
    fun reopenClosedTab(id: Long) {
        val e = RecentlyClosed.take(this, id) ?: return
        closeTabSwitcher()
        tabs.reopenClosed(e, select = true)
        tabs.saveSession()
    }

    /**
     * v1.9.27: the install window for a userscript link: what the script is, where
     * it runs, which hosts it may contact (@connect) and which libraries it loads
     * (@require) — the user decides with that in front of them. A script already
     * installed (same name + namespace) is updated in place, keeping its data.
     */
    fun offerUserscriptInstall(url: String) {
        if (tabs.current?.incognito == true) {
            Toast.makeText(this, R.string.us_no_private, Toast.LENGTH_SHORT).show(); return
        }
        Toast.makeText(this, R.string.scr_add_url_loading, Toast.LENGTH_SHORT).show()
        val app = applicationContext
        ioScope.launch {
            val code = com.zephyr.browser.userscripts.ScriptInstaller.fetch(url)
            val meta = code?.let { com.zephyr.browser.userscripts.UserScriptMeta.parse(it) }
            val same = meta?.let { com.zephyr.browser.userscripts.ScriptInstaller.findSame(app, it) }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (isFinishing) return@withContext
                if (code == null || meta == null || !code.contains("==UserScript==")) {
                    Toast.makeText(this@MainActivity, R.string.scr_add_url_failed, Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                showUserscriptInstall(code, meta, same)
            }
        }
    }

    private fun showUserscriptInstall(code: String, meta: com.zephyr.browser.userscripts.UserScriptMeta,
                                      same: com.zephyr.browser.db.ScriptEntity?) {
        val oldVer = same?.let { com.zephyr.browser.userscripts.UserScriptMeta.parse(it.code).version }
        val sb = StringBuilder()
        if (meta.version.isNotBlank()) sb.append(getString(R.string.us_version, meta.version))
        if (oldVer != null) sb.append("  ").append(getString(R.string.us_installed, oldVer.ifBlank { "?" }))
        val nl = "\n"
        val item = "\n• "
        if (meta.description.isNotBlank()) sb.append(nl + nl).append(meta.description)
        val where = (meta.matches + meta.includes).ifEmpty { listOf("*") }
        sb.append(nl + nl).append(getString(R.string.us_runs_on)).append(item).append(where.take(8).joinToString(item))
        if (where.size > 8) sb.append(nl + "…")
        if (meta.connects.isNotEmpty()) sb.append(nl + nl).append(getString(R.string.us_connects)).append(item)
            .append(meta.connects.take(8).joinToString(item) { if (it.trim() == "*") getString(R.string.us_any_site) else it })
        if (meta.requires.isNotEmpty()) sb.append(nl + nl).append(getString(R.string.us_requires)).append(item)
            .append(meta.requires.joinToString(item) { it.substringAfter("://").substringBefore('?') })
        sb.append(nl + nl).append(getString(R.string.us_trust))
        ZDialogBuilder(this)
            .setTitle(meta.name.ifBlank { getString(R.string.panel_scripts) })
            .setMessage(sb.toString())
            .setPositiveButton(if (same != null) R.string.us_update else R.string.us_install) { _, _ ->
                val app = applicationContext
                ioScope.launch {
                    val failed = com.zephyr.browser.userscripts.ScriptInstaller.prepareRequires(app, meta)
                    val ok = failed.isEmpty()
                    if (ok) com.zephyr.browser.userscripts.ScriptInstaller.install(app, code, same)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        Toast.makeText(this@MainActivity,
                            if (ok) getString(R.string.us_done, meta.name) else getString(R.string.us_require_failed),
                            Toast.LENGTH_LONG).show()
                        // the open page gets the script on its next load
                    }
                }
            }
            .setNeutralButton(R.string.us_code) { _, _ ->
                ZDialogBuilder(this)
                    .setTitle(meta.name)
                    .setView(android.widget.ScrollView(this).apply {
                        addView(TextView(this@MainActivity).apply {
                            text = code.take(200_000)
                            textSize = 11f
                            typeface = android.graphics.Typeface.MONOSPACE
                            setTextIsSelectable(true)
                            setPadding(dp(18), dp(8), dp(18), dp(8))
                        })
                    })
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** v1.9.27: once a day, userscripts with an update source get their newer version. */
    private fun maybeUpdateUserscripts() {
        if (!Prefs.scriptAutoUpdate) return
        val now = System.currentTimeMillis()
        if (now - Prefs.scriptUpdateAt < 24 * 3600_000L) return
        Prefs.setScriptUpdateAt(now)
        val app = applicationContext
        ioScope.launch {
            val n = try { com.zephyr.browser.userscripts.ScriptInstaller.checkUpdates(app) } catch (_: Throwable) { 0 }
            if (n > 0) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                Toast.makeText(app, getString(R.string.us_updated_n, n), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** v1.9.27: GM_openInTab — a script opens a page in a new tab. */
    fun openTabFromScript(url: String, background: Boolean) {
        val inc = tabs.current?.incognito == true
        if (background) {
            tabs.newTab(url, inc, select = false).needsInitialLoad = true
        } else {
            tabs.newTab(url, inc)
            navigate(url)
        }
    }

    /** v1.9.27: a userscript's menu command tapped in the browser menu. */
    fun runScriptCommand(c: com.zephyr.browser.userscripts.GmBridge.Command) {
        tabs.current?.gmBridge?.fire(c)
    }

    /** The «Недавно закрытые» panel (laid out like History). */
    fun showRecentlyClosed() = openPanel("recent")

    fun closePopup(webView: WebView) {
        tabs.tabs.firstOrNull { it.webView === webView }?.let { popupGuard.forget(it); tabs.closeTab(it, remember = false) }   // the page closed itself
    }

    // v1.7.10 FIX 3c: delayed re-asserts that re-hide the system bars while a
    // fullscreen video plays (removed in exitFullscreen / onDestroy).
    private var fullscreenReassert1: Runnable? = null
    private var fullscreenReassert2: Runnable? = null

    fun enterFullscreen(view: View) {
        // v1.9.23 (user: «жму плавающий — играет и тут же пауза, жму плей —
        // секунду играет и снова пауза»): the floated page is laid out in a
        // landscape mini viewport, and YouTube asks for fullscreen the moment
        // it plays there. Shown over the whole browser, that fullscreen was
        // dropped again and the player paused. A fullscreen that can only have
        // come from the floated page stays in the mini window — the same state
        // a float started from fullscreen is in.
        if (hostFullscreenInFloat(view)) return
        fullscreenContainer.removeAllViews()
        fullscreenContainer.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fullscreenContainer.visibility = View.VISIBLE
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enterFullscreenChrome()
        addFullscreenFloatButton()
    }

    /** v1.7.18: the immersive / flag / black-paint walls of enterFullscreen,
     *  extracted so expandFloatingVideo can put the SAME walls back up when the
     *  floated fullscreen video returns to the overlay (nothing else changed). */
    private fun enterFullscreenChrome() {
        // the fullscreen film keeps the screen awake (re-asserted — exitFullscreen
        // clears the flag and expandFloatingVideo comes through here)
        try { window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
        // v1.7.7 FIX (user: «фильм на весь экран — панель состояния и навигации не
        // уходят, вертикально смотреть неудобно»): a fullscreen video now enters
        // true immersive mode — status + navigation bars hide with the swipe-to-
        // reveal behavior, and the display cutout switches to shortEdges so the
        // video isn't clipped by a notch in landscape/portrait fullscreen.
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                val lp = window.attributes
                lp.layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                window.attributes = lp
            }
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } catch (_: Exception) {}
        // v1.7.12 NUCLEAR OPTION (user: «строка состояния всё ещё тёмная — в цвет
        // темы» after two immersive fixes): the insets hide alone can be defeated by
        // OEM ROMs, and a peeking/visible bar can render the WINDOW BACKGROUND
        // (theme color) when statusBarColor writes are ignored. Three more walls:
        // 1) FLAG_FULLSCREEN — the window-level status-bar hide that no insets
        //    churn can resurrect (works on every ROM);
        // 2) the WINDOW BACKGROUND itself painted black — a transparent bar can
        //    only ever show black through it;
        // 3) the fullscreen container paints black — letterboxed video shows
        //    black everywhere around it.
        try {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        } catch (_: Exception) {}
        try { fullscreenContainer.setBackgroundColor(android.graphics.Color.BLACK) } catch (_: Exception) {}
        // v1.7.11 FIX (user: «в полноэкранном строка состояния не ЧЁРНАЯ как панель
        // навигации, а тёмная — в цвет темы»): the window kept painting the THEME
        // color into statusBarColor (applyIncognitoUi) — so whenever the bar was
        // visible (peeked, or resurrected by a late clobber) it showed the theme
        // tint while the nav bar looked properly black. In fullscreen BOTH bars
        // are now painted pure BLACK with white icons — identical appearance,
        // exactly like the navigation bar.
        paintBarsForFullscreen()
        // v1.7.10 FIX 3c (user: «при полноэкранном строка состояния в тёмный
        // красится и не исчезает! а нижняя панель навигации всё правильно —
        // уходит»): page-load / theme / incognito callbacks firing right after the
        // video goes fullscreen re-write statusBarColor & systemUiVisibility and
        // resurrect the status bar one shot (the nav bar survived only because
        // nothing re-painted it). Two delayed re-asserts defeat those clobbers;
        // exitFullscreen and onDestroy remove the runnables so they can never
        // hide the bars AFTER the video ends.
        fullscreenReassert1?.let { main.removeCallbacks(it) }
        fullscreenReassert2?.let { main.removeCallbacks(it) }
        fullscreenReassert1 = Runnable { fullscreenReassert1 = null; keepSystemBarsHiddenIfFullscreen() }
            .also { main.postDelayed(it, 250) }
        fullscreenReassert2 = Runnable { fullscreenReassert2 = null; keepSystemBarsHiddenIfFullscreen() }
            .also { main.postDelayed(it, 1000) }
    }

    /** v1.7.17 (user: «добавь... плавающий плеер для видео будет удобно для
     *  серфинга и просмотра в тоже время видео или музыки»): a compact button
     *  over the fullscreen video (top-end, clear of the cutout) shrinks THIS
     *  tab into the draggable mini window. LAST child → draws above the video;
     *  exitFullscreen's removeAllViews drops it together with the video view.
     *  v1.7.18: extracted — expandFloatingVideo re-adds the button when the
     *  film returns to the overlay, so it can be minimized again. */
    private fun addFullscreenFloatButton() {
        try {
            val floatBtn = ImageButton(this).apply {
                tag = "floatBtn"
                setImageResource(R.drawable.ic_float_player)
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                contentDescription = getString(R.string.fl_float_hint)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(0x99000000.toInt())
                }
                layoutParams = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply {
                    marginEnd = dp(16)
                    topMargin = dp(48)   // below the status-bar/cutout zone
                }
                setOnClickListener { floatCurrentTab() }
            }
            fullscreenContainer.addView(floatBtn)
        } catch (_: Exception) {}
    }

    /** v1.7.11: while a fullscreen video plays, both system bars are painted
     *  BLACK (like the navigation bar) with white icons — no theme tint can
     *  leak into the peek scrim anymore. */
    private fun paintBarsForFullscreen() {
        try {
            window.statusBarColor = android.graphics.Color.BLACK
            window.navigationBarColor = android.graphics.Color.BLACK
        } catch (_: Exception) {}
        // white icons on the black bars (setLight* re-hides the bars too —
        // harmless: we're in fullscreen and WANT them hidden)
        setLightStatusIcons(false)
        setLightNavIcons(false)
    }

    /** v1.7.11: restores the REAL bar colors after fullscreen — incognito keeps
     *  its purple gradient pair, normal tabs get the theme background + the
     *  theme's icon appearance (mirrors applyIncognitoUi). */
    private fun restoreBarsAfterFullscreen() {
        try {
            if (tabs.current?.incognito == true) {
                window.statusBarColor = 0xFF2E1E4F.toInt()
                window.navigationBarColor = 0xFF1F1740.toInt()
                setLightStatusIcons(false)
                setLightNavIcons(false)
            } else {
                val bg = ThemePalette.color(this, R.attr.zBackground, 0xFFFFFFFF.toInt())
                window.statusBarColor = statusBarColorFor(bg)
                window.navigationBarColor = bg
                setLightStatusIcons(themeUsesLightStatusIcons())
                setLightNavIcons(themeUsesLightStatusIcons())
                applyNavBarColor()
            }
        } catch (_: Exception) {}
    }

    /**
     * v1.9.17 (user: «панель навигации в цвет верхней панели или под цвет
     * сайтов?»): the system navigation bar follows the PAGE — its bottom edge
     * color is sampled after load, so the bar reads as part of the site (like
     * Chrome edge-to-edge). Home → theme background; bottom omnibox → toolbar
     * color (the bar then sits right under it). Mode 1 = always toolbar color,
     * mode 2 = always background. Incognito and fullscreen keep their own paint.
     */
    fun applyNavBarColor() {
        try {
            if (fullscreenContainer.visibility == View.VISIBLE) return
            val tab = tabs.current
            if (tab?.incognito == true) return
            val bg = ThemePalette.color(this, R.attr.zBackground, 0xFFFFFFFF.toInt())
            val color = when {
                Prefs.navBarStyle == 1 || Prefs.bottomSearchBar -> resolveThemeColor(R.attr.zToolbar)
                Prefs.navBarStyle == 2 -> bg
                tab == null || homeView.visibility == View.VISIBLE || tab.isHome -> bg
                tab.siteColor != 0 && !PageTheme.isFilter(tabs.effectiveAppearance(tab)) -> tab.siteColor
                else -> bg
            } or 0xFF000000.toInt()
            window.navigationBarColor = color
            setLightNavIcons(androidx.core.graphics.ColorUtils.calculateLuminance(color) > 0.5)
        } catch (_: Exception) {}
    }

    fun exitFullscreen() {
        // v1.7.10 FIX 3c: cancel any pending bar re-assert FIRST — it would
        // re-hide the bars right after this exit shows them.
        fullscreenReassert1?.let { main.removeCallbacks(it) }
        fullscreenReassert2?.let { main.removeCallbacks(it) }
        fullscreenReassert1 = null
        fullscreenReassert2 = null
        // v1.7.18: the SITE ended fullscreen while the video was floated (player
        // finished / its own ✕ / navigation) — the float overlay (its live view
        // already removed by onHideCustomView) must come down with it.
        // v1.9.23: the page is in the window under the film — the window stays
        // and shows the page's video, as a float opened from the menu does
        if (floatingVideoMode) {
            floatingVideoMode = false
            val wv = floatingTab?.webView
            if (wv != null && wv.parent === floatingStage) setVideoFocus(wv, true)
            else detachFloatingUi()
        }
        fullscreenContainer.removeAllViews()
        fullscreenContainer.visibility = View.GONE
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // v1.7.7: restore the normal window — bars back, default cutout mode, and
        // the light/dark icon scheme the theme had before the video.
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                val lp = window.attributes
                lp.layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                window.attributes = lp
            }
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.show(WindowInsetsCompat.Type.systemBars())
            // v1.7.11: bars get their REAL colors back — incognito purple pair or
            // the theme background (was: flat !isDarkTheme() which ignored both
            // incognito and the theme's own light-bar attr).
            restoreBarsAfterFullscreen()
            // v1.7.12: bring the window back — clear FLAG_FULLSCREEN and restore the
            // theme window background (black leaked through the window background
            // otherwise, e.g. behind transparent bars after fullscreen).
            try {
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
                val wbg = if (tabs.current?.incognito == true) 0xFF241A3D.toInt() else run {
                    ThemePalette.color(this, R.attr.zBackground, 0xFFFFFFFF.toInt())
                }
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(wbg))
            } catch (_: Exception) {}
        } catch (_: Exception) {}
    }

    // ---------------- v1.7.17/1.7.18 floating player ----------------
    // (user: «добавь опцию как ты и предложил плавающий плеер для видео будет
    // удобно для серфинга и просмотра в тоже время видео или музыки») — a small
    // draggable window floats over the browser while the media keeps playing.
    //
    // v1.7.18 REWORK (user bug report):
    //  • «фильм с полноэкранного отключился и я в мини окне увидел сайт
    //    страницу» → a fullscreen video now floats AS THE VIDEO: the live
    //    fullscreen view (chromium custom view, site controls included) moves
    //    INTO the mini window — the film stays exactly as it was, nothing
    //    reloads, no page is shown. Chromium keeps its fullscreen state the
    //    whole time; the pending CustomViewCallback is honored on close.
    //  • «плавающий плеер очень мелкий увеличь его» → the window grew from
    //    42%×180dp-cap to 56% width (300dp cap), height-capped at 42%.
    //  • «жму раскрыть… выдает ошибку illegalstateexception и вкладка пустая»
    //    → the floated WebView kept the floating window as parent, so
    //    attachPageView's addView threw IllegalStateException; detach now
    //    releases every child (plus attachPageView is armored).
    //  • «должна полноэкрано вернуть меня в фильм ровно также как я и нажал
    //    кнопку свернуть» → expand moves the live view back into the fullscreen
    //    overlay and re-raises all the immersive walls.
    //  • «закрыть перетащив вниз по центру к кнопке крестик» → dragging shows a
    //    ✕ disc at bottom-center; dropping the window on it closes the player.

    /** The tab whose WebView / fullscreen video currently lives in the floating
     *  window (null = no floating player). Honored by: onTabSwitched,
     *  pauseAllMedia, suspendBackgroundMedia, isTabPageVisibleNow,
     *  TabManager.evictProtected. */
    private var floatingTab: TabManager.Tab? = null
    private var floatingWindow: FrameLayout? = null
    /** v1.7.18: true → the floating window hosts the LIVE FULLSCREEN VIDEO view
     *  (chromium custom view); false → the whole page (menu entry path). */
    private var floatingVideoMode = false
    /** v1.7.18: the drag-down-to-close ✕ disc (kept to remove it on detach). */
    private var floatCloseTarget: View? = null
    /** v1.9.23: the full-size, scaled-down stage the floated page lives on (see FloatStage). */
    private var floatingStage: com.zephyr.browser.ui.FloatStage? = null
    /** v1.9.23: play / pause in the window's chip — the focused video hides the site's own controls. */
    private var floatPlayBtn: ImageButton? = null

    /** Shrinks the current tab into the floating window — or expands it back
     *  when one already floats (toggle). Fully armored (house convention). */
    fun floatCurrentTab() {
        if (floatingTab != null) { expandFloatingPlayer(); return }
        try {
            // v1.7.18: fullscreen VIDEO floats as the video itself — the live
            // fullscreen view moves into the mini window (media keeps playing,
            // no reload, the site page never appears in the window).
            val cv = chromeClient.activeCustomView()
            if (cv != null) { floatFullscreenVideo(cv); return }
            val tab = tabs.current
            if (tab == null || tab.isHome || tab.webView == null) {
                Toast.makeText(this, R.string.fl_no_media, Toast.LENGTH_SHORT).show()
                return
            }
            val wv = tab.webView ?: return
            // the page keeps exactly this size in the floating window (FloatStage)
            val pageW = wv.width
            val pageH = wv.height
            // v1.9.23: moving the WebView detaches it for a moment, and YouTube
            // pauses a page that goes hidden — whatever played keeps playing
            rememberPlayback(wv)
            // Detach the page: the WebView out of its SwipeRefreshLayout, and the
            // (now empty) SmartPull out of the content stage. attachPageView later
            // re-wraps the WebView in a FRESH SmartPull (its parent is no SRL).
            (wv.parent as? ViewGroup)?.removeView(wv)
            webContainer.removeAllViews()
            val dm = resources.displayMetrics
            val marginX = dp(12)
            val topSafe = dp(24)     // status bar / cutout zone
            val bottomSafe = dp(80)  // nav bar / gesture area
            floatAspect = floatAspectOf(tab)
            val size = floatWindowSize(dm)
            val width = size.first
            val height = size.second
            val win = buildFloatWindow(dm, width, height, marginX, topSafe, bottomSafe)
            // v1.9.23 / v1.9.26: the page keeps its own size and is shown scaled
            // down, cropped to the video — laid out at the mini size, YouTube
            // took it for a PiP window and paused it (see FloatStage)
            val stage = com.zephyr.browser.ui.FloatStage(this, pageW, pageH, floatAspect)
            win.addView(stage, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            stage.addView(wv)
            floatingStage = stage
            attachFloatControls(win, width, height)
            // v1.9.22 (user: «в плавающем плеере сайт сверху или снизу, видео
            // приходится искать»): the page is laid out for the full screen, the
            // window shows a corner of it. The video is put over the whole window.
            setVideoFocus(wv, true)
            // android.R.id.content LAST → the window draws above EVERYTHING in the
            // activity (home view, tab switcher and error overlay included).
            (window.findViewById<View>(android.R.id.content) as? ViewGroup)?.addView(win)
            // state FIRST, animation second — nothing throwing sits between the
            // addView and the bookkeeping, so the overlay can never be orphaned.
            floatingWindow = win
            floatingTab = tab
            tabs.evictProtected = tab
            Anim.popIn(win, 200)
            // Switch the browser away: the omnibox/tab counter follow the new
            // current tab; the floated tab (and its media) stays live untouched.
            switchAwayFromFloated(tab)
            resumePlayback(wv)
        } catch (t: Throwable) {
            // armor-recovery: a mid-build failure must not leave the just-detached
            // page blank — run the standard re-attach for the tab we tried to float
            // (only when the overlay never came up).
            try {
                if (floatingTab == null) {
                    val cur = tabs.current
                    val curWv = cur?.webView
                    if (cur != null && !cur.isHome && curWv != null && curWv.parent == null) {
                        attachPageView(curWv)
                    }
                }
            } catch (_: Exception) {}
            try { Toast.makeText(this, t.javaClass.simpleName, Toast.LENGTH_SHORT).show() } catch (_: Exception) {}
        }
    }

    /** v1.7.18: a fullscreen video is on → the LIVE fullscreen view (site
     *  player with its own controls) becomes the floating window content. The
     *  page never shows, the film never leaves its state, the time keeps running. */
    /** See [enterFullscreen]. The chrome client is shared by every tab, so the
     *  request is taken as the floated page's only when no other page is on
     *  screen to have made it; otherwise it is an ordinary fullscreen. */
    private fun hostFullscreenInFloat(view: View): Boolean {
        val stage = floatingStage ?: return false
        val tab = floatingTab ?: return false
        if (floatingVideoMode) return false
        val wv = tab.webView ?: return false
        if (wv.parent !== stage) return false
        val cur = tabs.current
        if (cur != null && cur !== tab && !cur.isHome && isTabPageVisibleNow(cur)) return false
        (view.parent as? ViewGroup)?.removeView(view)
        // over the page, on the same stage (the controls chip stays above it)
        stage.addView(view)
        floatingVideoMode = true
        try { window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
        return true
    }

    private fun floatFullscreenVideo(cv: View) {
        try {
            val tab = tabs.current ?: return
            // 1) take the live fullscreen view out of the overlay. Chromium's
            //    fullscreen state and the pending CustomViewCallback stay ALIVE —
            //    a proper exit (callback fired) happens on close/tab-select.
            (cv.parent as? ViewGroup)?.removeView(cv)
            // 2) collapse the app-level fullscreen chrome (bars back for browsing)
            fullscreenContainer.visibility = View.GONE
            exitFullscreen()
            // the film keeps playing — the screen must not sleep mid-float
            try { window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
            // 3) the mini window around the live video view
            val dm = resources.displayMetrics
            val marginX = dp(12)
            val topSafe = dp(24)
            val bottomSafe = dp(80)
            floatAspect = floatAspectOf(tab)
            val size = floatWindowSize(dm)
            val width = size.first
            val height = size.second
            val win = buildFloatWindow(dm, width, height, marginX, topSafe, bottomSafe)
            // v1.9.23 (user: «из полного экрана жму плавающий — всё исчезает»):
            // the page goes into the window too, under the film. Left in the
            // browser it was detached by the switch-away below; the site took
            // that as hidden, paused and left fullscreen, and the window closed.
            val wv = tab.webView
            // the fullscreen player keeps its size; the window shows the film
            // in its middle (the page stays at its own size under it)
            val stage = com.zephyr.browser.ui.FloatStage(this, cv.width, cv.height, floatAspect, centered = true)
            win.addView(stage, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            if (wv != null) {
                rememberPlayback(wv)
                (wv.parent as? ViewGroup)?.removeView(wv)
                webContainer.removeAllViews()
                stage.addView(wv)
            }
            // the film on the same full-size stage — its viewport is the page's
            stage.addView(cv)
            floatingStage = stage
            attachFloatControls(win, width, height)
            (window.findViewById<View>(android.R.id.content) as? ViewGroup)?.addView(win)
            floatingWindow = win
            floatingTab = tab
            floatingVideoMode = true
            tabs.evictProtected = tab
            Anim.popIn(win, 200)
            // 4) switch away — browsing continues, the film floats along
            switchAwayFromFloated(tab)
            wv?.let { resumePlayback(it) }
        } catch (t: Throwable) {
            // armor-recovery: put the film back into the fullscreen overlay
            try {
                if (floatingTab == null) {
                    (cv.parent as? ViewGroup)?.removeView(cv)
                    fullscreenContainer.removeAllViews()
                    fullscreenContainer.addView(cv, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    fullscreenContainer.visibility = View.VISIBLE
                    enterFullscreenChrome()
                }
            } catch (_: Exception) {}
            try { Toast.makeText(this, t.javaClass.simpleName, Toast.LENGTH_SHORT).show() } catch (_: Exception) {}
        }
    }

    /** v1.7.18: comfortable mini size — the old 42% width / 180dp cap rendered a
     *  postage stamp (user: «плавающий плеер очень мелкий увеличь его»). */
    /** v1.9.18: the size the user last pinched to (0 = default) — the next
     *  floating window opens at it. */
    private var floatPrefWidth = 0

    private fun floatMaxWidth(dm: android.util.DisplayMetrics) = dm.widthPixels - dp(12) * 2

    /** v1.9.18: pinch step — scale around the window center, keep 16:9. */
    private fun resizeFloatWindow(win: FrameLayout, factor: Float) {
        val dm = resources.displayMetrics
        val lp = win.layoutParams ?: return
        val oldW = if (lp.width > 0) lp.width else win.width
        val oldH = if (lp.height > 0) lp.height else win.height
        val maxH = (dm.heightPixels * 0.6f).toInt()
        var w = (oldW * factor).toInt().coerceIn(dp(160), floatMaxWidth(dm))
        var h = floatHeightFor(w)
        if (h > maxH) { h = maxH; w = floatWidthFor(h) }
        if (w == oldW && h == oldH) return
        win.translationX -= (w - oldW) / 2f
        win.translationY -= (h - oldH) / 2f
        lp.width = w; lp.height = h
        win.layoutParams = lp
        floatPrefWidth = w
    }

    /** v1.9.18: after a pinch — pull the window back inside the screen. */
    private fun settleFloatWindow(win: FrameLayout) {
        val dm = resources.displayMetrics
        val w = win.layoutParams?.width?.takeIf { it > 0 } ?: win.width
        val h = win.layoutParams?.height?.takeIf { it > 0 } ?: win.height
        val tx = win.translationX.coerceIn(dp(12).toFloat(), (dm.widthPixels - w - dp(12)).toFloat().coerceAtLeast(dp(12).toFloat()))
        val ty = win.translationY.coerceIn(dp(24).toFloat(), (dm.heightPixels - h - dp(80)).toFloat().coerceAtLeast(dp(24).toFloat()))
        win.animate().translationX(tx).translationY(ty).setDuration(160).start()
    }

    /** v1.9.23: width / height of the floating window and its stage — the
     *  playing video's shape, so the film fills the window with no bars. */
    private var floatAspect = com.zephyr.browser.ui.FloatStage.DEFAULT_ASPECT

    private fun floatAspectOf(tab: TabManager.Tab): Float =
        if (tab.videoW > 0 && tab.videoH > 0)
            com.zephyr.browser.ui.FloatStage.clampAspect(tab.videoW.toFloat() / tab.videoH)
        else com.zephyr.browser.ui.FloatStage.DEFAULT_ASPECT

    private fun floatHeightFor(w: Int): Int = (w / floatAspect).toInt()
    private fun floatWidthFor(h: Int): Int = (h * floatAspect).toInt()

    private fun floatWindowSize(dm: android.util.DisplayMetrics): Pair<Int, Int> {
        if (floatPrefWidth > 0) {
            val w = floatPrefWidth.coerceIn(dp(160), floatMaxWidth(dm))
            return Pair(w, floatHeightFor(w))
        }
        var width = minOf(dm.widthPixels * 0.56f, dp(300).toFloat()).toInt()
        var height = floatHeightFor(width)
        val maxH = (dm.heightPixels * 0.42f).toInt()
        if (height > maxH) { height = maxH; width = floatWidthFor(height) }
        return Pair(width.coerceAtLeast(dp(120)), height.coerceAtLeast(dp(68)))
    }

    /** Rounded black container with elevation + outline clip, bottom-end initial
     *  position. Shared by the video and the page float path. */
    private fun buildFloatWindow(
        dm: android.util.DisplayMetrics, width: Int, height: Int,
        marginX: Int, topSafe: Int, bottomSafe: Int,
    ): FrameLayout {
        val corner = dp(16).toFloat()
        // v1.9.18 (user: «нельзя двумя пальцами увеличить или уменьшить»): the
        // window intercepts every TWO-finger gesture (one finger still reaches the
        // video/page controls) and resizes itself around the pinch center, 16:9,
        // from a small 160dp thumbnail up to the full screen width.
        var self: FrameLayout? = null
        val win = object : FrameLayout(this) {
            private var pinching = false
            private val scaler = android.view.ScaleGestureDetector(context,
                object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    override fun onScale(d: android.view.ScaleGestureDetector): Boolean {
                        self?.let { resizeFloatWindow(it, d.scaleFactor) }
                        return true
                    }
                })
            override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
                if (ev.pointerCount >= 2) { pinching = true; scaler.onTouchEvent(ev); return true }
                return super.onInterceptTouchEvent(ev)
            }
            @SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
                if (pinching) {
                    scaler.onTouchEvent(ev)
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_UP ||
                        ev.actionMasked == android.view.MotionEvent.ACTION_CANCEL) {
                        pinching = false
                        settleFloatWindow(this)
                    }
                    return true
                }
                return super.onTouchEvent(ev)
            }
        }
        self = win
        return win.apply {
            layoutParams = FrameLayout.LayoutParams(width, height)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.BLACK)
                cornerRadius = corner
            }
            elevation = dp(12).toFloat()
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, corner)
                }
            }
            clipToOutline = true   // the content stays inside the rounded corners
            // initial position: bottom-end, comfortably above the nav bar
            translationX = (dm.widthPixels - width - marginX).toFloat()
            translationY = (dm.heightPixels * 0.55f).coerceIn(
                topSafe.toFloat(), (dm.heightPixels - height - bottomSafe).toFloat())
        }
    }

    /** Control chip (top strip: drag handle + expand/close) and the
     *  drag-down-to-close ✕ disc. Shared by both float paths. */
    private fun attachFloatControls(win: FrameLayout, width: Int, height: Int) {
        val dm = resources.displayMetrics
        val marginX = dp(12)
        val topSafe = dp(24)
        val bottomSafe = dp(80)
        // the window may dip below the bottom bound so its center can reach the ✕
        fun dragMaxY() = (dm.heightPixels - (if (win.height > 0) win.height else height) * 0.35f).toFloat()

        // ---- drag-down-to-close target (v1.7.28: shared premium drop target) ----
        // user: «там кнопка X не красивая, сделай что-то лучше» — the flat grey
        // disc is replaced by com.zephyr.browser.ui.DragCloseTarget: frosted
        // disc + halo + caption, arming into a red gradient with a haptic tick.
        val content = window.findViewById<View>(android.R.id.content) as? ViewGroup
        val dropTarget = content?.let {
            com.zephyr.browser.ui.DragCloseTarget.attach(this, it, bottomMarginDp = 28)
        }
        floatCloseTarget = dropTarget?.view
        var armed = false
        fun setArmed(a: Boolean) {
            if (a == armed) return
            armed = a
            dropTarget?.setArmed(a)
        }
        fun discCenterOnScreen(): FloatArray? = dropTarget?.discCenter()

        // ---- top control chip: [expand][close], the strip is the drag handle ----
        var downRawX = 0f
        var downRawY = 0f
        var downTx = 0f
        var downTy = 0f
        var dragged = false
        val chip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x66000000)
                cornerRadius = dp(20).toFloat()
            }
            setPadding(dp(2), dp(2), dp(2), dp(2))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP)
            setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downRawX = ev.rawX; downRawY = ev.rawY
                        downTx = win.translationX; downTy = win.translationY
                        dragged = false
                        dropTarget?.show()
                        setArmed(false)
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val ddx = ev.rawX - downRawX
                        val ddy = ev.rawY - downRawY
                        if (!dragged && (abs(ddx) > dp(6) || abs(ddy) > dp(6))) dragged = true
                        win.translationX = (downTx + ddx).coerceIn(
                            marginX.toFloat(), (dm.widthPixels - win.width - marginX).toFloat())
                        win.translationY = (downTy + ddy).coerceIn(topSafe.toFloat(), dragMaxY())
                        // armed = the window center hovers over the ✕ disc
                        val c = discCenterOnScreen()
                        if (c != null) {
                            val loc = IntArray(2)
                            win.getLocationOnScreen(loc)
                            val wx = loc[0] + win.width / 2f
                            val wy = loc[1] + win.height / 2f
                            val dist = kotlin.math.hypot(wx - c[0].toDouble(), wy - c[1].toDouble())
                            setArmed(dist < (dropTarget?.catchRadius() ?: dp(84).toFloat()).toDouble())
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        // v1.7.18: capture BEFORE setArmed(false) resets the flag
                        val wasArmed = armed
                        dropTarget?.hide()
                        setArmed(false)
                        if (ev.actionMasked == android.view.MotionEvent.ACTION_UP && wasArmed) {
                            closeFloatingPlayer()
                            return@setOnTouchListener true
                        }
                        // snap to the nearest screen half (chrome-PiP feel) and
                        // back into the normal vertical band
                        val toLeft = win.translationX + win.width / 2f < dm.widthPixels / 2f
                        val targetX = if (toLeft) marginX.toFloat()
                            else (dm.widthPixels - win.width - marginX).toFloat()
                        val targetY = win.translationY.coerceIn(
                            topSafe.toFloat(), (dm.heightPixels - win.height - bottomSafe).toFloat())
                        win.animate().translationX(targetX).translationY(targetY)
                            .setDuration(180)
                            .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
                            .start()
                        true
                    }
                    else -> false
                }
            }
        }
        fun chipBtn(iconRes: Int, descRes: Int, onClick: () -> Unit): ImageButton =
            ImageButton(this).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                contentDescription = getString(descRes)
                background = null   // the chip is the visual container
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
                setOnClickListener { onClick() }
            }
        floatPlayBtn = chipBtn(
            if (floatingTab?.mediaPlaying == true) R.drawable.ic_player_pause else R.drawable.ic_player_play,
            R.string.media_pause
        ) { toggleFloatPlayback() }
        chip.addView(floatPlayBtn)
        chip.addView(chipBtn(R.drawable.ic_fullscreen, R.string.fl_expand) { expandFloatingPlayer() })
        chip.addView(chipBtn(R.drawable.ic_close, R.string.fl_close) { closeFloatingPlayer() })
        win.addView(chip)
    }

    /** The browser switches to the most recently used OTHER tab (or a fresh one)
     *  so the user keeps surfing while the media floats. */
    /** v1.9.22 (user: «сайт уходит в плеер и открывается мой другой сайт из
     *  вкладок»): behind the floating player comes the HOME screen, not some
     *  other tab: an empty home tab is reused, else one is opened. */
    /** v1.9.23: the chip's play / pause — through the site's own player API
     *  where there is one, so its state stays consistent. */
    private fun toggleFloatPlayback() {
        val tab = floatingTab ?: return
        val wv = tab.webView ?: return
        val play = !tab.mediaPlaying
        val js = "(function(p){try{var m=document.getElementById('movie_player');" +
            "if(m&&m.playVideo){p?m.playVideo():m.pauseVideo();return}" +
            "window.__zMediaCmd&&window.__zMediaCmd(p?'play':'pause',0)}catch(e){}})($play)"
        try { wv.evaluateJavascript(js, null) } catch (_: Exception) {}
    }

    /** v1.9.23: notes in the page whether its video plays, before the WebView is moved. */
    private fun rememberPlayback(wv: WebView) {
        try {
            wv.evaluateJavascript("(function(){try{var v=document.querySelector('video');" +
                "window.__zfPlay=!!(v&&!v.paused&&!v.ended);}catch(e){}})()", null)
        } catch (_: Exception) {}
    }

    /** v1.9.23: plays again what [rememberPlayback] found playing — twice, as a
     *  player may pause a beat after the page became visible again. */
    private fun resumePlayback(wv: WebView) {
        val js = "(function(){try{if(!window.__zfPlay)return;" +
            "var p=document.getElementById('movie_player');var v=document.querySelector('video');" +
            "if(v&&v.paused){if(p&&p.playVideo)p.playVideo();else v.play();}}catch(e){}})()"
        for (delay in longArrayOf(250L, 900L)) {
            main.postDelayed({ try { if (floatingTab?.webView === wv) wv.evaluateJavascript(js, null) } catch (_: Exception) {} }, delay)
        }
    }

    private fun switchAwayFromFloated(tab: TabManager.Tab) {
        val home = tabs.tabs.firstOrNull { it !== tab && it.isHome && it.incognito == tab.incognito }
        if (home != null) tabs.select(home)
        else tabs.newTab(Urls.DEFAULT_HOME, tab.incognito, select = true)
    }

    /** Returns the floating player to where it came from: the video mode goes
     *  back to the REAL fullscreen (exactly as before the minimize), the page
     *  mode re-attaches its tab through the standard switch flow (no reload). */
    fun expandFloatingPlayer() {
        val tab = floatingTab ?: return
        try {
            if (floatingVideoMode) expandFloatingVideo(tab) else expandFloatingPage(tab)
        } catch (t: Throwable) {
            try { Toast.makeText(this, t.javaClass.simpleName, Toast.LENGTH_SHORT).show() } catch (_: Exception) {}
        }
    }

    /** v1.7.18: the floated FULLSCREEN VIDEO returns to the real fullscreen —
     *  the live view moves back into the overlay and every immersive wall goes
     *  back up (user: «должна полноэкрано вернуть меня в фильм ровно также как
     *  я и нажал кнопку свернуть»). */
    private fun expandFloatingVideo(tab: TabManager.Tab) {
        val cv = chromeClient.activeCustomView()
        if (cv == null || tabs.tabs.none { it === tab }) {
            // the site ended fullscreen while floating — degrade to a plain expand
            detachFloatingUi()
            val wv = tab.webView
            if (wv == null || tabs.tabs.none { it === tab }) return
            if (tabs.current === tab) { hideHome(); attachPageView(wv) } else tabs.select(tab)
            return
        }
        // 1) the live video view out of the float window
        (cv.parent as? ViewGroup)?.removeView(cv)
        // 2) drop the overlay + clear the state WITHOUT touching the fullscreen
        //    state (no hideCustomViewIfShown here — the film stays "fullscreen")
        releaseFloatWindow()
        floatingTab = null
        tabs.evictProtected = null
        floatingVideoMode = false
        // 3) back into the fullscreen overlay + all the immersive walls
        fullscreenContainer.removeAllViews()
        fullscreenContainer.addView(cv, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fullscreenContainer.visibility = View.VISIBLE
        enterFullscreenChrome()
        addFullscreenFloatButton()
        // 4) select the video tab — omnibox and back navigation match the film
        if (tabs.tabs.none { it === tab }) return
        if (tabs.current !== tab) tabs.select(tab)
    }

    /** Page-mode expand: overlay off, same live WebView re-attached through the
     *  standard switch flow (no reload). */
    private fun expandFloatingPage(tab: TabManager.Tab) {
        val wv = tab.webView
        // Overlay down FIRST, then clear the state, then select — onTabSwitched's
        // normal flow re-attaches the WebView (detach released it from the
        // floating window, so attachPageView wraps it in a fresh SmartPull).
        detachFloatingUi()
        if (wv == null) return   // evicted while floating — nothing to re-attach
        if (tabs.tabs.none { it === tab }) return   // closed meanwhile
        if (tabs.current === tab) {
            // defensive: never left the tab (should not happen — floating always
            // switches away); re-attach inline because tabs.select would no-op.
            hideHome()
            attachPageView(wv)
        } else {
            tabs.select(tab)
        }
    }

    /** The ✕ chip button / drop-on-✕: pauses the media and drops the overlay,
     *  but KEEPS the tab (its WebView stays alive detached; picking the tab in
     *  the switcher later re-attaches the same live page via attachPageView). */
    fun closeFloatingPlayer() {
        if (floatingTab == null) return
        try {
            val tab = floatingTab
            if (floatingVideoMode) {
                // a PROPER fullscreen exit: onHideCustomView fires, the page is
                // notified, the pending callback is honored
                chromeClient.hideCustomViewIfShown()
            }
            tab?.webView?.let { wv ->
                try { wv.evaluateJavascript(pauseMediaJs(), null) } catch (_: Exception) {}
            }
            // v1.9.27: the player was closed, not paused — its card leaves the
            // shade too (a later pause report of this tab no longer brings it back)
            tab?.let { MediaControls.clear(it.id) }
            detachFloatingUi()
        } catch (t: Throwable) {
            try { Toast.makeText(this, t.javaClass.simpleName, Toast.LENGTH_SHORT).show() } catch (_: Exception) {}
        }
    }

    /** Takes the window off screen and lets go of everything it held — the
     *  page and the film leave the stage with their own geometry back. */
    private fun releaseFloatWindow() {
        try { floatingStage?.releaseAll() } catch (_: Exception) {}
        floatingStage = null
        floatPlayBtn = null
        try {
            floatingWindow?.let { win ->
                (win.parent as? ViewGroup)?.removeView(win)
                for (i in win.childCount - 1 downTo 0) win.removeViewAt(i)
            }
        } catch (_: Exception) {}
        try { floatCloseTarget?.let { (it.parent as? ViewGroup)?.removeView(it) } } catch (_: Exception) {}
        floatCloseTarget = null
        floatingWindow = null
    }

    /** Tears the overlay down and clears all floating state. v1.7.18: in video
     *  mode Chromium's fullscreen state goes down FIRST (proper callback); in
     *  every mode the floated children are RELEASED from the window — the old
     *  code left the WebView hanging in the removed window, and the next
     *  attachPageView addView threw IllegalStateException (user: «жму
     *  раскрыть… выдает ошибку illegalstateexception и вкладка пустая»). */
    private fun detachFloatingUi() {
        // v1.9.22: page mode — the page gets its normal layout back
        if (!floatingVideoMode) floatingTab?.webView?.let { setVideoFocus(it, false) }
        if (floatingVideoMode) {
            floatingVideoMode = false
            try { chromeClient.hideCustomViewIfShown() } catch (_: Exception) {}
        }
        releaseFloatWindow()
        floatingTab = null
        tabs.evictProtected = null
    }

    /** Unused since v1.7.11 (bar restore now mirrors applyIncognitoUi); kept for
     *  the next theme-aware feature that needs it. */
    @Suppress("unused")
    private fun isDarkTheme(): Boolean {
        val tv = intArrayOf(android.R.attr.isLightTheme)
        val ta = theme.obtainStyledAttributes(tv)
        val light = ta.getBoolean(0, true)
        ta.recycle()
        return !light
    }

    // ---------------- JS dialogs ----------------

    fun showJsDialog(isAlert: Boolean, message: String, result: JsResult) {
        val b = ZDialogBuilder(this)
            .setTitle(R.string.javascript)
            .setMessage(message)
            .setOnCancelListener { result.cancel() }
        if (isAlert) {
            b.setPositiveButton(android.R.string.ok) { _, _ -> result.confirm() }
        } else {
            b.setPositiveButton(android.R.string.ok) { _, _ -> result.confirm() }
                .setNegativeButton(android.R.string.cancel) { _, _ -> result.cancel() }
        }
        b.show()
    }

    fun showJsPrompt(message: String, defaultValue: String, result: JsPromptResult) {
        val input = EditText(this).apply {
            setText(defaultValue)
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        ZDialogBuilder(this)
            .setTitle(R.string.javascript)
            .setMessage(message)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ -> result.confirm(input.text.toString()) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> result.cancel() }
            .setOnCancelListener { result.cancel() }
            .show()
    }

    // ---------------- bridge ----------------

    inner class ZephyrBridge(private val tab: TabManager.Tab) {
        /** v1.9.20: a page (any frame) started / paused audible media → media notification.
         *  Private tabs never reach the shade or the lock screen. */
        @JavascriptInterface
        fun onMediaState(playing: Boolean, title: String?, artist: String?, artwork: String?,
                         duration: Double, position: Double, host: String?, videoW: Int, videoH: Int) {
            main.post {
                // v1.9.22: the tab always knows its own media (PiP, background
                // playback, sleeping); only the notification skips private tabs
                tab.mediaPlaying = playing
                if (tab === floatingTab) floatPlayBtn?.setImageResource(
                    if (playing) R.drawable.ic_player_pause else R.drawable.ic_player_play)
                if (videoW > 0 && videoH > 0) { tab.videoW = videoW; tab.videoH = videoH }
                else if (playing) { tab.videoW = 0; tab.videoH = 0 }
                if (tab.incognito || Prefs.alwaysIncognito) return@post
                MediaControls.onState(this@MainActivity, tab.id, playing, (title ?: "").take(200),
                    (artist ?: "").take(120), artwork ?: "", duration, position,
                    tab.title, Urls.domainOf(tab.pageUrlSnapshot).ifEmpty { host ?: "" })
            }
        }

        /** v1.9.26: BackgroundPlay.HOOK — whether this page keeps playing while the
         *  browser is away (then it reads as visible). */
        @JavascriptInterface
        fun keepPlaying(): Boolean = keepPlayingTabId == tab.id

        /** v1.9.22: COOKIE_HOOK asks which answer to give (0 off, 1 reject, 2 accept). */
        @JavascriptInterface
        fun cookieMode(): Int = Prefs.cookieBanners

        /** v1.9.26: whether / how JsBridge.YT_ADBLOCK runs in a document of [host]. */
        @JavascriptInterface
        fun ytAdMode(host: String?): Int = AdBlockManager.ytAdMode(host.orEmpty())

        /** v1.9.24: the palette PageTheme.HOOK paints [host] in ("" = none). */
        @JavascriptInterface
        fun pageTheme(host: String?): String = PageTheme.config(tabs.appearanceFor(host.orEmpty()))

        /** v1.9.24: the color above the page's bottom edge (NavColor.HOOK). */
        @JavascriptInterface
        fun onBottomColor(css: String?) {
            if (tab.incognito) return
            val c = SiteColor.parse(css)
            if (c == 0) return
            main.post {
                if (c == tab.siteColor) return@post
                tab.siteColor = c
                if (tab === tabs.current) applyNavBarColor()
            }
        }

        /** v1.9.22: the page's theme-color (SiteColor.HOOK); "" = none. */
        @JavascriptInterface
        fun onThemeColor(css: String?) {
            val c = SiteColor.parse(css)
            main.post {
                tab.themeColor = c
                if (tab === tabs.current) refreshSiteColor(animate = true)
            }
        }

        @JavascriptInterface
        fun onLoginSubmitted(user: String, pass: String) {
            val url = tab.pageUrlSnapshot
            // v1.9.16: an empty login no longer drops the offer (password-only steps)
            if (pass.isEmpty()) return
            if (tab.incognito || Prefs.alwaysIncognito || !Prefs.savePasswords) return
            val origin = Urls.originOf(url)
            if (origin.isEmpty()) return
            main.post { offerSavePassword(origin, user, pass) }
        }

        /**
         * v1.4.2 FIX 7: user FOCUSED a password field → offer to autofill.
         *
         * SECURITY (audit A-001): the argument is a signal only. It used to
         * select which saved credential was offered, which let any page ask for
         * somebody else's — see [offerLoginAutofill]. The lookup now uses the
         * tab's own origin, so what the page passes here cannot change the
         * answer; it is kept solely because an empty string still means "no
         * host", which is not worth a dialog.
         */
        @JavascriptInterface
        fun onLoginFocus(domain: String) {
            if (tab.incognito || Prefs.alwaysIncognito) return
            if (domain.isEmpty()) return
            main.post { offerLoginAutofill() }
        }

        /** v1.4.1: card/payment form detected on the page → offer quick fill. */
        @JavascriptInterface
        fun onPaymentForm() {
            if (tab.incognito || Prefs.alwaysIncognito) return
            main.post { maybeOfferPaymentFill() }
        }

        /**
         * v1.7.0: the CARD_SAVE watcher reported a Luhn-valid card number being
         * submitted (or filled, on SPA checkouts) → offer to save it encrypted.
         */
        @JavascriptInterface
        fun onCardSubmitted(number: String, holder: String, expMonth: String, expYear: String, cvc: String) {
            if (number.isEmpty()) return
            if (tab.incognito || Prefs.alwaysIncognito) return
            main.post { offerSaveCard(number, holder, expMonth, expYear, cvc) }
        }

        /** v1.5.1: identity form detected (name/email/phone/…) → offer PROFILE fill. */
        @JavascriptInterface
        fun onIdentityForm() {
            if (tab.incognito || Prefs.alwaysIncognito) return
            if (!Prefs.autofillEnabled) return
            main.post { offerIdentityAutofill() }
        }

        @JavascriptInterface
        fun notifyFavicon(href: String) {
            // v1.9.24: [href] is the ICON's address (often a CDN host) — it was
            // shown as if it were the site, i.e. another host's icon or letter.
            // It is now stored for the page's own site. Private tabs keep no icons.
            if (!href.startsWith("http") || tab.incognito || Prefs.alwaysIncognito) return
            main.post {
                val page = tab.pageUrlSnapshot
                if (!page.startsWith("http") || !FaviconLoader.isLetter(page)) return@post
                ioScope.launch {
                    if (FaviconLoader.fetchDeclared(page, href)) main.post { refreshFavicon(page) }
                }
            }
        }

        /** v1.7.4: the page fetched a blob: URL for us — hand the payload to the
         *  download engine (see downloadBlobViaPage). */
        @JavascriptInterface
        fun onBlobData(name: String, mime: String, b64: String) {
            main.post { acceptBlobDownload(name, mime, b64) }
        }

        /** v1.7.5: the page-side FETCH fallback reported (photo downloads that the
         *  native engine could not fetch — see downloadViaPageFetch). */
        @JavascriptInterface
        fun onFetchData(url: String, name: String, mime: String, b64: String) {
            main.post { acceptFetchData(url, name, mime, b64) }
        }

        /** v1.7.7: the media sniffer found a playable/streamable URL. */
        @JavascriptInterface
        fun onMediaFound(url: String) {
            main.post { onMediaFoundInternal(url) }
        }

        /** v1.7.15: the page reported whether the touched element chain can scroll up. */
        @JavascriptInterface
        fun reportScroll(canUp: Boolean) {
            main.post { pageInnerScroll = canUp }
        }

        /** v1.7.15: the sniffer found a cross-origin iframe PLAYER source
         *  (movie sites embed players from other origins — the DOM walk cannot
         *  enter them; native offers opening the player page in a new tab). */
        @JavascriptInterface
        fun onEmbedFound(url: String) {
            main.post { onEmbedFoundInternal(url) }
        }

        /** v1.7.7: inline page translation — a chunk of source strings. */
        @JavascriptInterface
        fun translateChunk(json: String, cbId: Int) {
            translateChunkInternal(json, cbId)
        }

        /** v1.7.10: inline page translation — live progress (batches done/total). */
        @JavascriptInterface
        fun translationProgress(done: Int, total: Int) {
            main.post { translationProgressInternal(done, total) }
        }

        /** v1.7.7: inline page translation — all chunks processed. */
        @JavascriptInterface
        fun translationFinished() {
            main.post { this@MainActivity.translationFinished() }
        }
    }

    // ---------------- v1.4.2 FIX 7: login autofill (focus → chip → keyguard → fill) ----------------

    private var pendingAutofillTab: TabManager.Tab? = null
    private var pendingAutofillCreds: Pair<String, String>? = null

    /**
     * v1.5.1: an identity form (>= 2 visible name/email/phone/address fields, no
     * password) was detected → offer to fill it with a saved autofill PROFILE.
     * This is what finally makes the "Автозаполнение" panel data actually DO
     * something — before v1.5.1 profiles were stored but never injected.
     */
    private var identityOfferShownFor: String? = null
    private fun offerIdentityAutofill() {
        val tab = tabs.current ?: return
        val pageUrl = tab.pageUrlSnapshot
        if (isFinishing) return
        // one offer per page (like the login/payment offers)
        if (identityOfferShownFor == pageUrl) return
        identityOfferShownFor = pageUrl
        ioScope.launch {
            val profiles = try {
                db.autofillDao().all().first()
            } catch (_: Exception) { emptyList() }
            if (profiles.isEmpty()) return@launch
            main.post {
                if (tabs.current?.id != tab.id || isFinishing) return@post
                val names = profiles.map { it.label }.toTypedArray()
                ZDialogBuilder(this@MainActivity)
                    // v1.7.98: message + list share one slot; the explanation
                    // would have hidden the profiles it is explaining.
                    .setCustomTitle(com.zephyr.browser.settings.SettingsUi.dialogTitle(
                        this@MainActivity,
                        getString(R.string.autofill_profile_title),
                        getString(R.string.autofill_profile_msg)))
                    .setItems(names) { _, which ->
                        val p = profiles[which]
                        try {
                            val fields = JSONObject(p.fields)
                            tab.webView?.evaluateJavascript(Scripts.profileFillScript(fields), null)
                            Toast.makeText(this@MainActivity, R.string.autofill_filled, Toast.LENGTH_SHORT).show()
                        } catch (_: Exception) {
                            Toast.makeText(this@MainActivity, R.string.autofill_fill_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton(R.string.not_now, null)
                    .show()
            }
        }
    }

    /** Saved credentials exist for the focused login form → offer a one-tap fill. */
    /**
     * SECURITY (audit A-001, fixed 1.8.1): the page must never choose WHOSE
     * password is offered.
     *
     * This took a `domain` straight from JavaScript — `Zephyr.onLoginFocus(host)`
     * — and looked a credential up with it whenever the real origin had none.
     * The query behind it is `origin LIKE '%domain%'`, wildcarded on both
     * sides, so the page did not even have to know what to ask for: calling
     * `Zephyr.onLoginFocus("a")` matched almost every saved entry and
     * `.firstOrNull()` handed one over.
     *
     * The rest wrote itself. A dialog appeared naming a site of the attacker's
     * choosing, and "Fill" typed a password saved for a bank into a form on
     * whatever page was open. The device-lock gate did not help: the user
     * unlocks because the dialog looks legitimate.
     *
     * The parameter is gone. A credential is now found only by the origin of
     * the page actually loaded in the tab, which the page cannot influence.
     */
    private fun offerLoginAutofill() {
        if (!Prefs.autofillEnabled || pendingAutofillTab != null) return
        val tab = tabs.current ?: return
        val origin = Urls.originOf(tab.pageUrlSnapshot)
        if (origin.isEmpty()) return
        val realDomain = Urls.domainOf(origin)
        ioScope.launch {
            val saved = try {
                db.passwordDao().byOrigin(origin)
                // a credential saved on a sibling host of the SAME registrable
                // domain still counts — but the domain comes from the loaded
                // page, never from the page's script, and must match exactly
                    ?: db.passwordDao().byDomain(realDomain)
                        .firstOrNull { Urls.domainOf(it.origin) == realDomain }
            } catch (_: Exception) { null } ?: return@launch
            val pass = try { VaultCrypto.decrypt(saved.passwordEnc) ?: "" } catch (_: Exception) { "" }
            if (pass.isEmpty()) return@launch
            val creds = saved.username to pass
            main.post {
                if (tabs.current?.id != tab.id || isFinishing) return@post
                // Kiwi-style: tap login field → fingerprint prompt → login+password filled.
                // One prompt per page (a dismissed prompt is not repeated on every field tap).
                val key = "${tab.id}|${tab.pageUrlSnapshot}"
                if (autofillPromptKey == key) return@post
                if (showBiometricAutofill(tab, saved.username, realDomain, creds)) {
                    autofillPromptKey = key
                    return@post
                }
                ZDialogBuilder(this@MainActivity)
                    .setTitle(R.string.autofill_offer_title)
                    .setMessage(getString(R.string.autofill_offer_msg, saved.username, realDomain))
                    .setPositiveButton(R.string.autofill_fill) { _, _ ->
                        requestAutofillFill(tab, creds)
                    }
                    .setNegativeButton(R.string.not_now, null)
                    .show()
            }
        }
    }

    private var autofillPromptKey: String? = null

    /** Shows the system fingerprint/face prompt; on success the saved login is typed into the page.
     *  Returns false when biometrics are not usable (caller falls back to the old dialog). */
    private fun showBiometricAutofill(tab: TabManager.Tab, user: String, domain: String,
                                      creds: Pair<String, String>): Boolean {
        val auth = if (android.os.Build.VERSION.SDK_INT >= 30)
            androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
        else androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
        val ok = try {
            androidx.biometric.BiometricManager.from(this).canAuthenticate(auth) ==
                androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
        } catch (_: Exception) { false }
        if (!ok) return false
        return try {
            val prompt = androidx.biometric.BiometricPrompt(this,
                androidx.core.content.ContextCompat.getMainExecutor(this),
                object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) {
                        if (tabs.current?.id == tab.id) {
                            tab.webView?.evaluateJavascript(Scripts.fillScript(creds.first, creds.second), null)
                        }
                    }
                })
            val info = androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                .setTitle(getString(R.string.autofill_offer_title))
                .setSubtitle(getString(R.string.autofill_bio_subtitle, user, domain))
                .setAllowedAuthenticators(auth)
                .apply { if (android.os.Build.VERSION.SDK_INT < 30) setNegativeButtonText(getString(R.string.not_now)) }
                .build()
            prompt.authenticate(info)
            true
        } catch (_: Exception) { false }
    }

    /** Gate the fill behind the device lock when one is set (biometric/PIN/pattern). */
    private fun requestAutofillFill(tab: TabManager.Tab, creds: Pair<String, String>) {
        val wv = tab.webView ?: return
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        if (km != null && km.isKeyguardSecure) {
            val i = try { km.createConfirmDeviceCredentialIntent(null, null) } catch (_: Exception) { null }
            if (i != null) {
                pendingAutofillTab = tab
                pendingAutofillCreds = creds
                try { startActivityForResult(i, AUTH_RC); return } catch (_: Exception) {}
            }
        }
        // no device lock (or dialog unavailable) → fill directly
        wv.evaluateJavascript(Scripts.fillScript(creds.first, creds.second), null)
    }

    private fun performPendingAutofill() {
        val tab = pendingAutofillTab
        val creds = pendingAutofillCreds
        pendingAutofillTab = null
        pendingAutofillCreds = null
        if (tab == null || creds == null) return
        tab.webView?.evaluateJavascript(Scripts.fillScript(creds.first, creds.second), null)
    }

    private fun offerSavePassword(origin: String, user: String, pass: String) {
        ioScope.launch {
            val existing = try { db.passwordDao().byOrigin(origin) } catch (_: Exception) { null }
            if (existing != null && existing.username == user) {
                // v1.9.23 (user: «пароль сменил, ввёл новый — не запросил сохранить
                // изменения»): same account, compare the PLAIN passwords — ciphertexts
                // carry a random IV, so the old ciphertext check rewrote the row on
                // every login and never asked. A changed password is now offered as
                // «Обновить пароль?»; a mistyped one is no longer stored silently.
                val stored = try { VaultCrypto.decrypt(existing.passwordEnc) } catch (_: Exception) { null }
                if (stored == pass) return@launch
                when (Prefs.passwordSiteMode(origin)) {
                    "never" -> return@launch
                    "always" -> { updateSavedPassword(existing, pass); return@launch }
                }
                main.post {
                    if (isFinishing) return@post
                    showSavePasswordSheet(origin, user, pass, update = true,
                        onSave = { ioScope.launch { updateSavedPassword(existing, pass) } },
                        onSkip = { })
                }
                return@launch
            }
            // v1.4.2 FIX 7: per-site save modes — "never" stays silent, "always" saves silently
            when (Prefs.passwordSiteMode(origin)) {
                "never" -> return@launch
                "always" -> {
                    try {
                        db.passwordDao().insert(
                            PasswordEntity(origin = origin, username = user, passwordEnc = VaultCrypto.encrypt(pass))
                        )
                    } catch (_: Exception) {
                        // v1.7.0: NEVER silent — surface crypto/DB failures to the user
                        main.post { if (!isFinishing) Toast.makeText(this@MainActivity, R.string.vault_encrypt_error, Toast.LENGTH_SHORT).show() }
                    }
                    return@launch
                }
            }
            main.post {
                if (isFinishing) return@post
                // v1.9.16 (user: «окно топорное и некрасивое»): modern bottom sheet
                showSavePasswordSheet(origin, user, pass,
                    onSave = { remember ->
                        ioScope.launch {
                            try {
                                db.passwordDao().insert(
                                    PasswordEntity(origin = origin, username = user, passwordEnc = VaultCrypto.encrypt(pass))
                                )
                            } catch (_: Exception) {
                                // v1.7.0: NEVER silent — this catch{} is why the user's "Да"
                                // (GitHub login) saved nothing in v1.3–v1.6.
                                main.post { if (!isFinishing) Toast.makeText(this@MainActivity, R.string.vault_encrypt_error, Toast.LENGTH_SHORT).show() }
                            }
                        }
                        if (remember) Prefs.setPasswordSiteMode(origin, "always")
                    },
                    onSkip = { remember ->
                        if (remember) Prefs.setPasswordSiteMode(origin, "never")
                    })
            }
        }
    }

    /** Re-encrypts [pass] into the saved row in place (no duplicate rows). */
    private suspend fun updateSavedPassword(existing: PasswordEntity, pass: String) {
        try {
            db.passwordDao().update(existing.copy(passwordEnc = VaultCrypto.encrypt(pass)))
        } catch (_: Exception) {
            // v1.7.0: NEVER silent — surface crypto/DB failures to the user
            main.post { if (!isFinishing) Toast.makeText(this@MainActivity, R.string.vault_encrypt_error, Toast.LENGTH_SHORT).show() }
        }
    }

    /**
     * v1.9.16: «Сохранить пароль?» bottom sheet — gradient key badge, site favicon +
     * domain, an account card (login + masked password with a reveal eye), a
     * «remember for this site» switch and two full-width pill buttons.
     */
    private fun showSavePasswordSheet(
        origin: String, user: String, pass: String,
        update: Boolean = false,
        onSave: (Boolean) -> Unit, onSkip: (Boolean) -> Unit
    ) {
        val ctx = this
        fun attr(a: Int, fb: Int): Int = try {
            val ta = theme.obtainStyledAttributes(intArrayOf(a)); val c = ta.getColor(0, fb); ta.recycle(); c
        } catch (_: Exception) { fb }
        val surface = attr(com.google.android.material.R.attr.colorSurface, 0xFFFFFFFF.toInt())
        val onSurface = attr(com.google.android.material.R.attr.colorOnSurface, 0xFF1B1B1F.toInt())
        val sub = attr(com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF5F6368.toInt())
        val accent = attr(androidx.appcompat.R.attr.colorPrimary, 0xFF6A4DFF.toInt())
        val teal = 0xFF14B8A6.toInt()
        val dark = androidx.core.graphics.ColorUtils.calculateLuminance(surface) < 0.4
        val tonal = if (dark) androidx.core.graphics.ColorUtils.blendARGB(surface, 0xFFFFFFFF.toInt(), 0.07f)
            else androidx.core.graphics.ColorUtils.blendARGB(surface, 0xFF000000.toInt(), 0.04f)
        val domain = Urls.domainOf(origin)

        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(ctx)
        var decided = false
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(20))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(surface)
                cornerRadii = floatArrayOf(dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat(), dp(28).toFloat(), 0f, 0f, 0f, 0f)
            }
        }
        // drag handle
        root.addView(View(ctx).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(3).toFloat(); setColor((sub and 0x00FFFFFF) or 0x55000000)
            }
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16)
            }
        })
        // header: key badge + title + site
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        head.addView(android.widget.FrameLayout(ctx).apply {
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, intArrayOf(accent, teal)
            ).apply { cornerRadius = dp(16).toFloat() }
            layoutParams = LinearLayout.LayoutParams(dp(50), dp(50))
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_key)
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                layoutParams = android.widget.FrameLayout.LayoutParams(dp(24), dp(24), android.view.Gravity.CENTER)
            })
        })
        val headCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14) }
        }
        headCol.addView(TextView(ctx).apply {
            text = getString(if (update) R.string.pw_update_title else R.string.save_password_title)
            textSize = 19f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        headCol.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
            addView(ImageView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(6) }
                try { setImageBitmap(FaviconLoader.load(ctx, origin, domain)) } catch (_: Exception) {}
            })
            addView(TextView(ctx).apply {
                text = domain; textSize = 13.5f; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(sub)
            })
        })
        head.addView(headCol)
        root.addView(head)

        // account card
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(8), dp(6))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(18).toFloat(); setColor(tonal)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) }
        }
        fun line(icon: Int, value: String, mono: Boolean): Pair<LinearLayout, TextView> {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                minimumHeight = dp(44)
            }
            row.addView(ImageView(ctx).apply {
                setImageResource(icon)
                imageTintList = android.content.res.ColorStateList.valueOf(sub)
                layoutParams = LinearLayout.LayoutParams(dp(19), dp(19)).apply { marginEnd = dp(12) }
            })
            val tv = TextView(ctx).apply {
                text = value; textSize = 15f; maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                setTextColor(onSurface)
                if (mono) letterSpacing = 0.12f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(tv)
            return row to tv
        }
        val masked = "•".repeat(pass.length.coerceIn(8, 14))
        val (userRow, _) = line(R.drawable.ic_user, user.ifEmpty { getString(R.string.pw_no_user) }, false)
        card.addView(userRow)
        val (pwRow, pwText) = line(R.drawable.ic_lock, masked, true)
        var shown = false
        pwRow.addView(ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_visibility)
            background = null
            imageTintList = android.content.res.ColorStateList.valueOf(sub)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            contentDescription = getString(R.string.pw_show)
            setOnClickListener {
                shown = !shown
                pwText.text = if (shown) pass else masked
                pwText.letterSpacing = if (shown) 0f else 0.12f
                setImageResource(if (shown) R.drawable.ic_visibility_off else R.drawable.ic_visibility)
            }
        })
        card.addView(pwRow)
        root.addView(card)

        // remember switch
        val remember = com.google.android.material.materialswitch.MaterialSwitch(ctx).apply {
            text = getString(R.string.save_remember_site)
            textSize = 14f
            setTextColor(onSurface)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10); marginStart = dp(4)
            }
        }
        // an update concerns an account already saved here — no per-site mode to pick
        if (!update) root.addView(remember)

        // buttons
        val btns = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) }
        }
        fun pill(textRes: Int, filled: Boolean, click: () -> Unit) = TextView(ctx).apply {
            text = getString(textRes)
            textSize = 15.5f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setTextColor(if (filled) 0xFFFFFFFF.toInt() else onSurface)
            background = if (filled) android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(accent, teal)
            ).apply { cornerRadius = dp(18).toFloat() }
            else android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(tonal) }
            foreground = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33FFFFFF), null,
                android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(0xFF000000.toInt()) })
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply {
                if (filled) marginStart = dp(10)
            }
            setOnClickListener { click() }
        }
        btns.addView(pill(R.string.not_now, false) {
            decided = true; onSkip(remember.isChecked); sheet.dismiss()
        })
        btns.addView(pill(if (update) R.string.pw_update else R.string.save, true) {
            decided = true; onSave(remember.isChecked); sheet.dismiss()
        })
        root.addView(btns)

        sheet.setContentView(root)
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        sheet.setOnDismissListener { if (!decided) { /* swiped away = «не сейчас» without remembering */ } }
        sheet.show()
    }

    private fun fillIfEmpty() { /* superseded by onLoginFocus autofill (v1.4.2 FIX 7) */ }

    // ---------------- payment quick fill (v1.4.1) ----------------

    /** A payment form was detected on the current page → offer saved cards / PayPal. */
    private fun maybeOfferPaymentFill() {
        if (!Prefs.payAutofill) return
        val wv = tabs.current?.webView ?: return
        ioScope.launch {
            val methods = try { db.paymentDao().allOnce() } catch (_: Exception) { emptyList() }
            main.post {
                if (methods.isEmpty()) {
                    // v1.7.0: no saved payment methods → stay SILENT. The old pay_none_saved
                    // toast fired on false-positive detections (github.com login page showed
                    // TWO absurd "нет сохраненных карт" popups) — with no cards saved there is
                    // simply nothing to offer; the Payments panel is reachable from the menu.
                    return@post
                }
                val names = methods.map {
                    if (it.kind == "paypal") it.label
                    else "${it.label}${if (it.expMonth > 0) " · %02d/%02d".format(it.expMonth, it.expYear % 100) else ""}"
                }.toTypedArray()
                ZDialogBuilder(this@MainActivity)
                    .setTitle(R.string.pay_quick_fill)
                    .setItems(names) { d, which ->
                        d.dismiss()
                        fillPayment(wv, methods[which])
                    }
                    .setNeutralButton(R.string.pay_manage, { d, _ ->
                        d.dismiss()
                        openPanel("payments")
                    })
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    /**
     * v1.7.0: a Luhn-valid card number was submitted/filled on the page (CARD_SAVE watcher)
     * → offer to store it in the encrypted payments vault. Dedup by last-4 digits so the
     * dialog never spams; every failure TOASTS (no silent catch — that is how v1.3–v1.6
     * lost password/card data). Save is always offered regardless of Prefs.payAutofill
     * (that toggle only gates FILLING); the user decides per-card via the dialog.
     */
    private fun offerSaveCard(number: String, holder: String, expMonth: String, expYear: String, cvc: String) {
        val digits = number.filter { it.isDigit() }
        if (digits.length !in 13..19) return
        val last4 = digits.takeLast(4)
        val month = expMonth.filter { it.isDigit() }.toIntOrNull() ?: 0
        val yearRaw = expYear.filter { it.isDigit() }.toIntOrNull() ?: 0
        val year = when {
            yearRaw in 1..99 -> 2000 + yearRaw   // 2-digit year → 20xx
            yearRaw > 99 -> yearRaw              // already 4-digit
            else -> 0
        }
        val cvv = cvc.trim()
        ioScope.launch {
            val existing = try { db.paymentDao().allOnce() } catch (_: Exception) { emptyList() }
            // dedup: same last-4 already saved → skip silently (no dialog spam)
            val dup = existing.any { card ->
                card.kind == "card" && (try { VaultCrypto.decrypt(card.numberEnc) ?: "" } catch (_: Exception) { "" })
                    .filter { it.isDigit() }.takeLast(4) == last4
            }
            if (dup) return@launch
            main.post {
                if (isFinishing) return@post
                val msg = getString(R.string.card_save_msg, last4)
                    .let { m -> if (holder.isNotBlank()) "$m\n$holder" else m }
                ZDialogBuilder(this@MainActivity)
                    .setTitle(R.string.card_save_title)
                    .setMessage(msg)
                    .setPositiveButton(R.string.save) { _, _ ->
                        ioScope.launch {
                            try {
                                db.paymentDao().insert(
                                    com.zephyr.browser.db.PaymentEntity(
                                        kind = "card",
                                        label = "•••• $last4",
                                        numberEnc = VaultCrypto.encrypt(digits),
                                        holder = holder.trim(),
                                        expMonth = month,
                                        expYear = year,
                                        cvvEnc = if (cvv.isNotEmpty()) VaultCrypto.encrypt(cvv) else "",
                                        billingZip = ""
                                    )
                                )
                                main.post {
                                    if (!isFinishing) Toast.makeText(this@MainActivity, R.string.card_saved, Toast.LENGTH_SHORT).show()
                                }
                            } catch (_: Exception) {
                                // v1.7.0: NEVER silent — encryption failure must be visible
                                main.post {
                                    if (!isFinishing) Toast.makeText(this@MainActivity, R.string.vault_encrypt_error, Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    .setNegativeButton(R.string.not_now, null)
                    .show()
            }
        }
    }

    /** Fill the detected card form with the chosen payment method (PAN/CVV decrypted in-memory only). */
    private fun fillPayment(wv: WebView, p: com.zephyr.browser.db.PaymentEntity) {
        ioScope.launch {
            val number = try { VaultCrypto.decrypt(p.numberEnc) ?: "" } catch (_: Exception) { "" }
            val cvv = try { VaultCrypto.decrypt(p.cvvEnc) ?: "" } catch (_: Exception) { "" }
            val js = Scripts.fillPaymentScript(
                number, p.holder,
                if (p.expMonth > 0) "%02d".format(p.expMonth) else "",
                if (p.expYear > 0) "%02d".format(p.expYear % 100) else "",
                cvv, p.billingZip, p.kind == "paypal"
            )
            main.post { wv.evaluateJavascript(js, null) }
        }
    }

    // ---------------- site info ----------------

    fun showSiteInfo() {
        val tab = tabs.current ?: return
        val url = tab.pageUrlSnapshot
        if (url == Urls.DEFAULT_HOME) return
        MenuSheets.showSiteInfo(this, url)
    }

    fun clearSiteData(url: String) {
        // v1.9.16: `setCookie(url, "")` removed nothing — real cleanup + reload
        val domain = SiteDataCleaner.baseDomain(url) ?: return
        SiteDataCleaner.clear(domain) {
            main.post { tabs.current?.webView?.reload() }
        }
        ioScope.launch { try { db.siteDataDao().deleteDomain(domain) } catch (_: Exception) {} }
        tabs.current?.webView?.clearCache(true)
        tabs.current?.webView?.clearFormData()
        Toast.makeText(this, R.string.site_data_cleared, Toast.LENGTH_SHORT).show()
    }

    // ---------------- desktop mode ----------------

    fun toggleDesktopMode() {
        val tab = tabs.current ?: return
        val on = !tab.desktop
        tabs.setDesktopMode(tab, on)
        if (on) {
            // swap m. -> www.
            val url = tab.pageUrlSnapshot
            val swapped = swapMobileHost(url)
            navigate(swapped)
            tab.webView?.evaluateJavascript(Scripts.DESKTOP_VIEWPORT, null)
        } else {
            navigate(tab.pageUrlSnapshot)
        }
        Toast.makeText(this, if (on) R.string.pc_mode_on else R.string.pc_mode_off, Toast.LENGTH_SHORT).show()
    }

    private fun swapMobileHost(url: String): String {
        return try {
            val uri = Uri.parse(url)
            val host = uri.host ?: return url
            val newHost = when {
                host.startsWith("m.") -> host.removePrefix("m.")
                host.startsWith("mobile.") -> host.removePrefix("mobile.")
                host == "m.wikipedia.org" -> "wikipedia.org"
                else -> host
            }
            url.replace(host, newHost, ignoreCase = true)
        } catch (_: Exception) { url }
    }

    // ---------------- reader ----------------

    fun openReader() {
        val tab = tabs.current ?: return
        val wv = tab.webView ?: return
        wv.evaluateJavascript(Scripts.READER_EXTRACT) { json ->
            try {
                val v = JSONTokener(json).nextValue()
                if (v is JSONObject && v.optInt("len", 0) > 350) {
                    MenuSheets.showReader(this, v)
                } else {
                    Toast.makeText(this, R.string.reader_unavailable, Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                Toast.makeText(this, R.string.reader_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ---------------- v1.7.7: reader library ----------------

    /** v1.7.7 (user: «Reader Mode++ — офлайн-библиотека красивых статей»): saves the
     *  EXTRACTED article (not an .mht) into reader_articles — the Library panel
     *  re-renders it in the premium reader typography, fully offline. */
    fun saveReaderArticle(json: JSONObject) {
        val tab = tabs.current ?: return
        val title = json.optString("title", "").ifEmpty { tab.title }
        val byline = json.optString("byline", "")
        val site = json.optString("siteName", "")
        val html = json.optString("html", "")
        val url = tab.pageUrlSnapshot
        if (html.isEmpty()) {
            Toast.makeText(this, R.string.reader_lib_fail, Toast.LENGTH_SHORT).show()
            return
        }
        ioScope.launch {
            try {
                val dupe = if (url.isNotEmpty()) db.readerArticleDao().byUrl(url) else null
                db.readerArticleDao().insert(com.zephyr.browser.db.ReaderArticleEntity(
                    title = title, byline = byline, site = site, url = url, html = html))
                main.post {
                    Toast.makeText(this@MainActivity, if (dupe != null) R.string.reader_lib_updated
                    else R.string.reader_lib_saved, Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                main.post { Toast.makeText(this@MainActivity, R.string.reader_lib_fail, Toast.LENGTH_SHORT).show() }
            }
        }
    }

    // ---------------- bookmarks ----------------

    fun addBookmark() {
        val tab = tabs.current ?: return
        val url = tab.pageUrlSnapshot
        if (url == Urls.DEFAULT_HOME) return
        val title = tab.title.ifEmpty { Urls.domainOf(url) }
        ioScope.launch {
            val exists = try { db.bookmarkDao().byUrl(url) } catch (_: Exception) { null }
            if (exists != null) {
                main.post { Toast.makeText(this@MainActivity, R.string.bm_exists, Toast.LENGTH_SHORT).show() }
                return@launch
            }
            // v1.5.1: the broken "save to private" checkbox is REMOVED — the private
            // bookmark group never worked and is gone from the panel as well.
            main.post {
                ZDialogBuilder(this@MainActivity)
                    .setTitle(R.string.add_bookmark)
                    .setMessage(url)
                    .setPositiveButton(R.string.save) { _, _ ->
                        ioScope.launch {
                            try {
                                db.bookmarkDao().insert(
                                    BookmarkEntity(title = title, url = url, incognito = false)
                                )
                            } catch (_: Exception) {}
                            main.post { Toast.makeText(this@MainActivity, R.string.bm_saved, Toast.LENGTH_SHORT).show() }
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    // ---------------- quick access ----------------

    // v1.7.3 (user: "для сайтов надо добавить опцию добавить в быстрый доступ! а то
    // приходится вручную вводить"): site-menu action that pins the current page as a
    // quick-access tile on the home screen (quick_sites table, rendered by HomePageView).
    // Mirrors addBookmark(): duplicate check on IO, name/url dialog on main, insert on IO.
    fun addToQuickAccess() {
        val tab = tabs.current ?: return
        val url = tab.pageUrlSnapshot
        if (url == Urls.DEFAULT_HOME) {
            Toast.makeText(this, R.string.quick_need_site, Toast.LENGTH_SHORT).show()
            return
        }
        val title = tab.title.ifEmpty { Urls.domainOf(url) }
        ioScope.launch {
            val exists = try { db.quickSiteDao().byUrl(url) } catch (_: Exception) { null }
            if (exists != null) {
                main.post { Toast.makeText(this@MainActivity, R.string.quick_exists, Toast.LENGTH_SHORT).show() }
                return@launch
            }
            main.post {
                // Same two-field dialog style as HomePageView's add/edit quick dialogs.
                val name = android.widget.EditText(this@MainActivity).apply {
                    hint = getString(R.string.home_add_title); setText(title)
                }
                val urlInput = android.widget.EditText(this@MainActivity).apply {
                    hint = getString(R.string.home_add_url); setText(url)
                }
                val box = android.widget.LinearLayout(this@MainActivity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    addView(name)
                    addView(urlInput)
                }
                ZDialogBuilder(this@MainActivity)
                    .setTitle(R.string.quick_dialog_title)
                    .setView(box)
                    .setPositiveButton(R.string.save) { _, _ ->
                        val t = name.text.toString().trim()
                        val u = urlInput.text.toString().trim()
                        if (t.isNotEmpty() && u.isNotEmpty()) {
                            ioScope.launch {
                                try {
                                    db.quickSiteDao().insert(
                                        com.zephyr.browser.db.QuickSiteEntity(
                                            title = t,
                                            url = if (u.startsWith("http")) u else "https://$u"
                                        )
                                    )
                                } catch (_: Exception) {}
                                main.post { Toast.makeText(this@MainActivity, R.string.quick_added, Toast.LENGTH_SHORT).show() }
                            }
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        }
    }

    // ---------------- v1.7.6: offline pages + selection translation ----------------

    /** v1.7.6 (user: «Оффлайн-страницы — кнопка сохранить для чтения без сети»):
     *  snapshots the CURRENT page as a WebView web-archive (.mht) into the private
     *  offline dir and journals it — the Offline panel lists and re-opens them
     *  (file access is granted only for this exact dir, see navigate()). */
    fun saveOffline() {
        val tab = tabs.current ?: return
        val wv = tab.webView
        if (wv == null || tab.isHome) {
            Toast.makeText(this, R.string.offline_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val url = tab.pageUrlSnapshot
        val title = tab.title.ifEmpty { url }
        val dir = File(filesDir, "offline").apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val file = File(dir, "page_$stamp.mht")
        try {
            wv.saveWebArchive(file.absolutePath, false) { savedPath ->
                val ok = savedPath != null && File(savedPath).length() > 0
                if (ok) {
                    ioScope.launch {
                        try {
                            db.offlinePageDao().insert(com.zephyr.browser.db.OfflinePageEntity(
                                title = title, url = url, path = file.absolutePath))
                        } catch (_: Exception) {}
                    }
                    Toast.makeText(this, R.string.offline_saved, Toast.LENGTH_SHORT).show()
                } else {
                    file.delete()
                    Toast.makeText(this, R.string.offline_failed, Toast.LENGTH_SHORT).show()
                }
            }
        } catch (_: Exception) {
            Toast.makeText(this, R.string.offline_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** v1.7.6 (user: «Переводчик без гугл-обёртки — перевод выделенного текста»):
     *  a "Перевести" item is injected into the TEXT-SELECTION action mode; the
     *  selected text is translated in-app (TranslationApi — no wrapper page, no
     *  navigation away) and shown in a dialog. */
    override fun onActionModeStarted(mode: android.view.ActionMode?) {
        super.onActionModeStarted(mode)
        if (mode == null) return
        try {
            mode.menu.add(0, 9990, 0, R.string.translate_selection)?.apply {
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_NEVER)
                setOnMenuItemClickListener {
                    translateSelection()
                    true
                }
            }
        } catch (_: Exception) {}
    }

    private fun translateSelection() {
        val wv = tabs.current?.webView ?: return
        wv.evaluateJavascript(
            "(function(){try{return window.getSelection?window.getSelection().toString():''}catch(e){return ''}})()") { raw ->
            val text = try {
                (org.json.JSONTokener(raw).nextValue() as? String) ?: ""
            } catch (_: Exception) { "" }
            val clean = text.trim()
            if (clean.isEmpty()) {
                Toast.makeText(this, R.string.translate_failed, Toast.LENGTH_SHORT).show()
            } else {
                showSelectionTranslation(clean)
            }
        }
    }

    private fun showSelectionTranslation(selected: String) {
        val body = TextView(this).apply {
            setPadding(dp(20), dp(8), dp(20), dp(8))
            textSize = 15f
            text = getString(R.string.translating)
            setTextIsSelectable(true)
            setTextColor(resolveThemeColor(R.attr.colorOnSurface))
        }
        var result: String? = null
        val dlg = ZDialogBuilder(this)
            .setTitle(R.string.translate)
            .setView(android.widget.ScrollView(this).apply { addView(body) })
            .setPositiveButton(R.string.translate_copy) { _, _ -> result?.let { copyToClipboard(it) } }
            .setNegativeButton(R.string.cancel, null)
            .show()
        ioScope.launch {
            val res = com.zephyr.browser.TranslationApi.translate(selected)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (!dlg.isShowing) return@withContext
                if (res == null) body.text = getString(R.string.translate_failed)
                else { result = res; body.text = res }
            }
        }
    }

    // ---------------- panels & settings ----------------

    fun openPanel(panel: String) {
        startActivity(Intent(this, com.zephyr.browser.panels.PanelsActivity::class.java).apply {
            putExtra("panel", panel)
            // v1.5.0 FIX 5: panels opened from an incognito tab are incognito-chromed
            putExtra(com.zephyr.browser.panels.PanelsActivity.EXTRA_INCOGNITO, tabs.current?.incognito == true)
        })
        // v1.5.0 FIX 7: panel slides up over the browser
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.panel_in, R.anim.hold)
    }

    // ---------------- suggestions ----------------

    /** Logical state of the suggestions dropdown — guards the async hide animation. */
    private var suggestionsShown = false

    private fun showSuggestions() {
        querySuggestions(omniboxInput.text.toString())
    }

    private fun hideSuggestions() {
        suggestionsShown = false
        if (suggestionsPanel.visibility != View.VISIBLE) return
        // v1.5.0 FIX 7: quick fade-out, then GONE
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
            // v1.5.0 FIX 7: slide-up + fade (was a hard visibility flip)
            Anim.slideUp(suggestionsPanel, distanceDp = 14f, duration = 180)
        }
    }

    private var suggestJob: kotlinx.coroutines.Job? = null
    /** v1.9.27: what the field held when it got focus (the page address) — while it
     *  is unchanged the dropdown shows the «empty field» suggestions */
    private var omniboxFocusText = ""
    /** v1.9.27: the user's last typed text — a shorter one means a deletion (no inline completion then) */
    private var omniboxLastTyped = ""

    private fun querySuggestions(text: String, allowInline: Boolean = false) {
        suggestJob?.cancel()
        val tab = tabs.current
        val incognito = tab?.incognito == true || Prefs.alwaysIncognito
        val zero = text.isBlank() || text == omniboxFocusText
        if (zero && (!Prefs.suggestZero || incognito)) {
            hideSuggestions()
            return
        }
        val q = text.trim()
        val sameMode = tabs.tabs.filter { it.incognito == (tab?.incognito == true) }
        val currentId = tab?.id ?: 0L
        val pageUrl = tab?.takeIf { !it.isHome }?.pageUrlSnapshot.orEmpty()
        suggestJob = ioScope.launch {
            fun publish(list: List<OmniboxSuggest.Item>, completion: String = "") = main.post {
                if (!omniboxInput.hasFocus()) return@post
                // a stale answer (the text changed meanwhile) is dropped
                val now = omniboxInput.typedText
                if (if (zero) !(now.isBlank() || now == omniboxFocusText) else now.trim() != q) return@post
                suggestionsAdapter?.submit(list)
                if (list.isEmpty()) hideSuggestions() else showSuggestionsPanel()
                if (completion.isNotEmpty()) omniboxInput.showCompletion(now, completion)
            }
            if (zero) {
                val items = mutableListOf<OmniboxSuggest.Item>()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { clipboardLinkRow() }?.let { items += it }
                items += OmniboxSuggest.zero(this@MainActivity, incognito, pageUrl)
                publish(items)
                return@launch
            }
            // 1) instant: history, bookmarks, open tabs (+ the inline completion)
            val local = OmniboxSuggest.local(this@MainActivity, q, incognito, sameMode, currentId,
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

    /** v1.9.27: a «copied link» row, judged from the clip's DESCRIPTION only — reading
     *  the clip itself would show Android's «pasted from clipboard» notice on every
     *  tap; the content is read when the user picks the row. Android 12+. */
    private fun clipboardLinkRow(): OmniboxSuggest.Item? {
        if (android.os.Build.VERSION.SDK_INT < 31) return null
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val d = cm.primaryClipDescription ?: return null
            if (d.classificationStatus != android.content.ClipDescription.CLASSIFICATION_COMPLETE) return null
            if (d.getConfidenceScore(android.view.textclassifier.TextClassifier.TYPE_URL) < 0.9f) return null
            OmniboxSuggest.Item(OmniboxSuggest.Kind.CLIPBOARD, getString(R.string.sugg_clipboard), "",
                subtitle = getString(R.string.sugg_clipboard_sub), group = OmniboxSuggest.G_CLIP)
        } catch (_: Exception) { null }
    }

    /** v1.9.27: one handler set for the dropdown rows. */
    private fun wireSuggestionRows(ad: SuggestionsAdapter) {
        ad.onPick = { s ->
            when (s.kind) {
                OmniboxSuggest.Kind.TAB -> {
                    hideSuggestions()
                    omniboxInput.clearFocus()
                    (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .hideSoftInputFromWindow(omniboxInput.windowToken, 0)
                    tabs.tabs.firstOrNull { it.id == s.tabId }?.let { tabs.select(it) }
                }
                OmniboxSuggest.Kind.CLIPBOARD -> {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    val t = try { cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() } catch (_: Exception) { null }
                    if (!t.isNullOrEmpty()) { omniboxInput.setText(t); submitOmnibox() }
                }
                else -> {
                    omniboxInput.setText(s.value)
                    omniboxInput.setSelection(omniboxInput.text.length)
                    submitOmnibox()
                }
            }
        }
        ad.onFill = { s ->
            val v = if (s.kind == OmniboxSuggest.Kind.SITE || s.kind == OmniboxSuggest.Kind.BOOKMARK) Urls.prettyUrl(s.value) else "${s.value} "
            omniboxInput.setText(v)
            omniboxInput.setSelection(omniboxInput.text.length)
        }
        ad.onRemove = { s ->
            ZDialogBuilder(this)
                .setTitle(R.string.sugg_remove_title)
                .setMessage(s.title)
                .setPositiveButton(R.string.sugg_remove) { _, _ ->
                    ioScope.launch {
                        try { for (u in s.sources) db.historyDao().deleteUrl(u) } catch (_: Exception) {}
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            if (omniboxInput.hasFocus()) querySuggestions(omniboxInput.typedText)
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }
    // ---------------- misc ----------------

    private fun maybeFirstRun() {
        if (Prefs.firstRunDone) return
        ZDialogBuilder(this)
            .setTitle(R.string.welcome_title)
            .setMessage(R.string.welcome_msg)
            .setPositiveButton(R.string.ok) { _, _ -> }
            .show()
    }

    /** v1.4.1: live page-appearance switching — re-injects the CSS into the CURRENT page
     *  (was only applied on next load: user report "из сепии на светлую не переключалось").
     *  v1.7.5: unified — injects OR REMOVES the look CSS and syncs darkening + the
     *  WebView base color. The per-site override (tab.appearance) wins over the global. */
    fun applyPageAppearance(appearance: Int) {
        // appearance param kept for call-site compatibility; the EFFECTIVE value is
        // recomputed (per-site override beats the freshly-set global default)
        applyAppearanceLive()
    }

    /** v1.7.5: applies the effective appearance of the current tab RIGHT NOW. */
    fun applyAppearanceLive() {
        val tab = tabs.current ?: return
        val wv = tab.webView ?: return
        val eff = tabs.effectiveAppearance(tab)
        val js = Scripts.appearanceCss(eff).ifEmpty {
            // no filter → REMOVE the style tag so the page resets
            "(function(){try{var s=document.getElementById('__zephyrLook');if(s)s.remove();}catch(e){}})();"
        }
        wv.evaluateJavascript(js, null)
        // v1.9.24: the palette (or none) switches on the open page at once
        wv.evaluateJavascript(PageTheme.liveJs(eff), null)
        try { tabs.applySettingsFor(wv, tab) } catch (_: Exception) {}
    }

    /** v1.7.5 (user: «взял сепию на википедии — на ютубе тоже сепия»): the menu
     *  appearance picker is PER-SITE — the choice lands in the site settings for
     *  the current domain; "как в настройках" clears the override. On the home
     *  page the picker edits the GLOBAL default instead.
     *  v1.7.6 FIX (user: «на википедии — Выбор действует только для сайта google.com»):
     *  the host now comes from the WebView's LIVE url — the old snapshot could still
     *  hold the previous page (google.com) right after a navigation, so the dialog
     *  named the wrong site. The home dialog also explains that it sets the default
     *  for ALL sites (that's why sepia chosen on Home later shows on YouTube). */
    fun showAppearancePicker() {
        // v1.7.7: the confusing per-site dialog («выбор действует только для сайта …
        // и кнопка Отмена») is replaced by the premium scope-aware sheet: theme
        // PREVIEW CARDS + explicit chips (Только этот сайт / Все сайты).
        com.zephyr.browser.ui.MenuSheets.showAppearancePickerSheet(this)
        return
    }

/** Writes the per-site appearance override for the current domain and applies it live. */
    fun setSiteAppearance(value: Int?) {
        val tab = tabs.current ?: return
        // v1.7.6: same LIVE-url host resolution as the picker
        val liveUrl = tab.webView?.url ?: tab.pageUrlSnapshot.ifEmpty { tab.startUrl }
        val host = Urls.domainOf(liveUrl)
        if (host.isEmpty()) { Prefs.setPageAppearance(value ?: 0); applyAppearanceLive(); return }
        tab.appearance = value ?: -1
        ioScope.launch {
            try {
                val dao = this@MainActivity.db.domainSettingsDao()
                val existing = dao.byDomain(host)
                dao.insert((existing ?: com.zephyr.browser.db.DomainSettingsEntity(domain = host)).copy(appearance = value))
                tabs.refreshDomainSettingsAsync()
            } catch (_: Exception) {}
        }
        applyAppearanceLive()
    }

    fun recreateUi() {
        applyIncognitoUi(tabs.current?.incognito == true)
        applyBarLayout()
        updateOmniboxForTab(tabs.current)
        updateTabCounter()
        homeView.reload()
        // v1.7.6: pull-to-refresh may have been (de)activated in Settings
        (tabs.current?.webView?.parent as? SwipeRefreshLayout)?.isEnabled = Prefs.pullToRefresh
    }

    // ---------------- v1.7.6: night mode by schedule ----------------

    /** Minute ticker (started in onResume, stopped in onPause). */
    private val nightTick: Runnable = object : Runnable {
        override fun run() {
            applyNightSchedule()
            main.postDelayed(this, 60_000)
        }
    }

    /** v1.7.6 (user: «Ночной режим по расписанию — тема приложения + страниц автоматически»):
     *  entering the night window saves the current day-time theme & page appearance,
     *  then applies the dark app theme + dark page look; leaving the window restores
     *  both. The theme flip uses the regular setters so every activity picks it up,
     *  and recreate() re-skins this one. */
    fun applyNightSchedule() {
        try {
            val inWindow = Prefs.isNightWindowNow()
            if (inWindow && !Prefs.nightActive) {
                val savedTheme = Prefs.themeId
                val savedAppearance = Prefs.pageAppearance
                Prefs.setNightActive(true, savedTheme, savedAppearance)
                Prefs.setTheme(1)
                Prefs.setPageAppearance(2)
                appliedThemeId = Prefs.themeSnapshot(this)
                applyAppearanceLive()
                recreate()
            } else if (!inWindow && Prefs.nightActive) {
                val restoreTheme = Prefs.nightSavedTheme
                val restoreAppearance = Prefs.nightSavedAppearance
                Prefs.setNightActive(false, 0, 0)
                Prefs.setTheme(restoreTheme)
                Prefs.setPageAppearance(restoreAppearance)
                appliedThemeId = Prefs.themeSnapshot(this)
                applyAppearanceLive()
                recreate()
            }
        } catch (_: Exception) {}
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            MenuSheets.showMainMenu(this)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

val Context.db: com.zephyr.browser.db.AppDb get() = com.zephyr.browser.db.AppDb.get(this)

