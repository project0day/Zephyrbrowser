package com.zephyr.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import com.zephyr.browser.ui.ZDialogBuilder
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

class MainActivity : AppCompatActivity(), SystemBars.Host {

    override val systemBars by lazy { SystemBars(window, chrome.navHaze) { keepSystemBarsHiddenIfFullscreen() } }

    companion object {
        /** Height of the floating address bar, dp */
        internal const val FLOATING_BAR_H = 50
        /** RequestFocusNodeHref answer for the long-press sheet. */
        internal const val MSG_FOCUS_HREF = 9001
        /** How often idle tabs are checked for sleeping. */
        private const val SLEEP_CHECK_MS = 60_000L
        /**
         * Is the browser the window the user is actually looking at?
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

        /** The window was re-themed from an assistant card → open the chat again. */
        private var reopenAiAfterRecreate = false

        const val EXTRA_ACTION = "zephyr.action"
        const val EXTRA_ENGINE = "engine"
        const val VOICE_RC = 501
        const val FILE_RC = 502
        const val AUTH_RC = 701   // Keyguard/biometric gate for login autofill
        const val SITE_PERM_RC = 503
        const val STARTUP_PERMS_RC = 717   // One-time storage/media+notifications ask
        const val AI_ATTACH_RC = 730       // Photo/document picker for the AI chat
        const val AI_VOICE_RC = 731        // Dictation into the AI composer
        const val CAMERA_AI_RC = 733       // Camera as an input to the assistant
    }

    internal val main = Handler(Looper.getMainLooper())
    internal val ioScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    // ---------------- parts of the window, each with its own state ----------------
    internal val floating = FloatingPlayer(this)
    internal val forms = FormFill(this)
    internal val media = PageMedia(this)
    internal val gestures = PageGestures(this)
    internal val downloads = PageDownloads(this)
    internal val translation = PageTranslation(this)
    internal val tools = PageTools(this)
    internal val externalApps = ExternalApps(this)
    internal val suggestions = OmniboxSuggestions(this)
    internal val urlPanel = UrlPanel(this)
    internal val pip = PictureInPicture(this)
    internal val scriptUi = UserscriptUi(this)
    internal val contextMenu = PageContextMenu(this)
    internal val styles = PageStyles(this)
    internal val voice = VoiceAndImageSearch(this)
    internal val files = FilePicker(this)
    internal val chrome = BrowserChrome(this)

    lateinit var tabs: TabManager
    /** Window.open() popups stay hidden until judged (see PopupGuard). */
    val popupGuard by lazy {
        PopupGuard(tabs) { Toast.makeText(this, R.string.popup_ad_blocked, Toast.LENGTH_SHORT).show() }
    }
    internal lateinit var browserClient: BrowserClient
    internal lateinit var chromeClient: ChromeClient

    // views
    internal lateinit var rootView: FrameLayout
    internal lateinit var topBar: LinearLayout
    internal lateinit var omniboxPill: LinearLayout
    internal lateinit var omniboxInput: com.zephyr.browser.ui.OmniboxEditText
    internal lateinit var btnSiteSecurity: ImageButton
    private lateinit var imgFavicon: ImageView
    /** The action buttons the bar layout put in the top bar (tinted with the bar). */
    internal val barActionButtons = ArrayList<ImageButton>()
    internal lateinit var tabCounter: TextView
    internal lateinit var webContainer: FrameLayout
    internal lateinit var homeView: HomePageView
    internal lateinit var tabSwitcher: TabSwitcherView
    internal lateinit var errorOverlay: LinearLayout
    internal lateinit var fullscreenContainer: FrameLayout
    internal lateinit var findBar: LinearLayout
    internal lateinit var translateBar: com.zephyr.browser.ui.TranslateBar
    internal val translateBarReady: Boolean get() = ::translateBar.isInitialized
    private lateinit var findInput: EditText
    private lateinit var findCount: TextView

    // Sniffed video candidates with parsed quality labels. Kind — 0 = video with
    // sound (muxed/progressive or plain file), 1 = adaptive video WITHOUT its
    // audio track (muxed in on download), 2 = audio-only stream (needsAudio
    // stays false; it IS the audio). + probed metadata (real resolution,
    // duration, preview frame) and the embed-resolver state for kind 3 rows.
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

    /** What sites may use (location, camera, microphone, protected media). */
    val webPermissions by lazy { WebPermissionController(this, SITE_PERM_RC) }
    private var findIndex = 0
    private var findTotal = 0

    private val pageHistoryUrls = ArrayDeque<String>()

    // Omnibox swipe-down gesture state
    private var omniboxSwipeDownY = 0f
    private var omniboxSwipeDownX = 0f
    private var omniboxSwipeFired = false

    /** Theme generation seen at onCreate; if it changes while we are paused → recreate(). */
    private var appliedThemeId = 0
    // True from onCreate until the first onResume: the UI was just built from the
    // current settings, so that resume has nothing to re-apply.
    private var uiFreshFromCreate = false

    /** In-process delivery sink for the panels (bookmarks / history).
     *  Registered for as long as THIS instance is alive — see PendingOpen. */
    private val panelSink: (String, Boolean) -> Boolean =
        { url, newTab -> openFromPanelDirect(url, newTab) }

    // ---------------- lifecycle ----------------

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.init(this)
        appliedThemeId = Prefs.themeSnapshot(this)
        setTheme(Prefs.themeStyle())
        // The system splash of the next cold start is painted in this theme's background
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            try { splashScreen.setSplashScreenTheme(Prefs.themeStyle()) } catch (_: Exception) {}
        }
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Polite one-time runtime permission ask (media/storage for downloads +
        // notifications on 13+). Flag-first → never re-asked; denial is silent —
        // the app fully works without these permissions.
        maybeAskStartupPermissions()
        AdBlockManager.init(this)
        FaviconLoader.init(this)
        SitePreviews.init(this)   // Home-card site snapshots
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
        // Media notification → the page (all frames) of the tab that played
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
        styles.refreshSiteStylesAsync()   // Stylus-like site styles cache
        com.zephyr.browser.proxy.ProxyHelper.applyFromPrefs(this)

        val crashed = CrashRecovery.consume(this)
        PrivateProfile.wipe()   // No private session survives the process
        val restored = tabs.restoreSession()
        nameRestoredTabs(restored)
        if (restored.isEmpty()) {
            tabs.newTab(Urls.DEFAULT_HOME, Prefs.alwaysIncognito, select = true)
            // The last run crashed and the tabs were not restored by
            // themselves → offer them back
            if (crashed && Prefs.crashRestore && !Prefs.restoreTabs) main.post { offerCrashRestore() }
        } else {
            // The session now remembers WHICH tab was current and whether the tab
            // switcher was on screen — restore the exact state, not just tab #1.
            val selected = tabs.restoreSelection(restored)
            // A home tab's page (what the home covers, for Back) is not part of the
            // first frame: it is created right after that frame is drawn.
            tabs.select(selected, deferHomePage = true)
            if (selected.isHome) window.decorView.doOnPreDraw { decor ->
                decor.post { if (!isFinishing && tabs.current === selected) tabs.ensureWebView(selected) }
            }
            if (tabs.restoreSwitcherOpen) {
                tabSwitcher.post { openTabSwitcher() }
            }
        }
        // Drop preview files of tabs that are no longer in the session
        tabs.previews.sweep(tabs.tabs)
        tabs.previews.loadHome()
        // Saved previews decoded once the start has settled → the first
        // tab-switcher opening is instant
        main.postDelayed({ if (!isFinishing) tabs.previews.prewarm(tabs.tabs) }, 2500)
        // The panels can now hand URLs straight into this live instance (same
        // process — no intent system involved in carrying the payload).
        PendingOpen.sink = panelSink
        // Android re-creates this activity with the intent it was LAST given — after
        // recreate() (a theme change in Settings), after the system destroyed it,
        // and on a launch from Recents. That intent was the messenger's link, so it
        // was opened again in a new tab and selected over the page the user was on
        // (the tab switch was traced to here). An intent is acted on only when it is
        // new; the restored session already holds whatever it opened.
        val replayed = savedInstanceState != null ||
            (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (!replayed) handleWidgetIntent(intent)
        maybeFirstRun()
        main.postDelayed(sleepTick, SLEEP_CHECK_MS)   // Idle tabs sleep
        main.postDelayed({ if (!isFinishing) scriptUi.maybeUpdateUserscripts() }, 15_000)   // After the start settled
        if (!Prefs.firstRunDone) Prefs.setFirstRunDone()
        uiFreshFromCreate = true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Android does NOT update getIntent() by itself here — the activity
        // keeps returning the intent it was first created with, for the rest
        // of its life. Several things read getIntent() in onResume (the tasks
        // panel's "new" flag, a workflow hand-off, the Files launch probe), so
        // without this they either never see a new intent's extras or act on
        // stale ones a second time. onResume always follows onNewIntent, which
        // is precisely when that matters.
        setIntent(intent)
        handleWidgetIntent(intent)
    }

    private fun handleWidgetIntent(intent: Intent?) {
        if (intent == null) return
        // Extras are commands only when the browser itself sent the intent;
        // from anyone else only a web link (or a shared site style) is taken.
        val internal = InternalEntry.isInternal(intent)
        if (internal && handleInternalCommand(intent)) return
        handleViewIntent(intent, internal)
    }

    /** A command from the browser's own widgets, notifications and screens. @return whether there was one. */
    private fun handleInternalCommand(intent: Intent): Boolean {
        // The media notification was tapped → the tab that plays
        if (intent.action == MediaControls.ACTION_OPEN_TAB) {
            intent.action = null   // consumed: a later onResume must not repeat it
            main.post { pip.showMediaTab() }
            return true
        }
        // Tapping a reminder notification lands here — open Tasks. Consumed
        // immediately so a later onResume does not re-open the panel.
        intent.getStringExtra("open_panel")?.let { p ->
            intent.removeExtra("open_panel")
            openPanel(p)
            return true
        }
        val action = intent.getStringExtra(EXTRA_ACTION)
        val engineId = intent.getStringExtra(EXTRA_ENGINE) ?: Prefs.engineId
        when (action) {
            "voice" -> { voice.startVoiceSearch(); return true }
            "image" -> { voice.openImageSearch(engineId); return true }
            "ai" -> { openAiChat(engineId); return true }
            // scanned text: a web address opens, anything else is searched for
            "searchText" -> {
                val q = intent.getStringExtra("q") ?: return true
                loadInCurrentTab(UrlPolicy.openOrSearch(q) { s -> SearchEngines.searchUrl(engineId, s) })
                return true
            }
            "search" -> {
                if (tabs.current?.isHome == true) omniboxRequestFocus()
                return true
            }
            // The tasks widget. Tapping the card opens the list; tapping the
            // + goes straight to a new task, because "add one" is what most
            // people reach for the widget to do.
            "panel:tasks", "task:new" -> {
                startActivity(
                    Intent(this, com.zephyr.browser.panels.PanelsActivity::class.java)
                        .putExtra("panel", "tasks")
                        .putExtra("new", action == "task:new")
                )
                return true
            }
            // Offline pages — open the saved archive (path) or the live URL
            "offline" -> {
                val path = intent.getStringExtra("path")
                val file = path?.takeIf { it.isNotEmpty() }?.let { File(it) }
                val target = if (file != null && file.exists() && UrlPolicy.isInside(this, file)) "file://$path"
                else UrlPolicy.webOrNull(intent.getStringExtra("url")) ?: return true
                tabs.newTab(target, Prefs.alwaysIncognito)
                navigate(target)
                return true
            }
        }
        return false
    }

    /** ACTION_VIEW: a link to open. [internal]: from the browser's own screens (may be a local file). */
    private fun handleViewIntent(intent: Intent, internal: Boolean) {
        if (intent.action == Intent.ACTION_VIEW) {
            intent.dataString?.let { raw ->
                // Shared site-style import — zephyr-style://import?d=domain&c=b64
                if (raw.startsWith("zephyr-style://")) {
                    handleStyleImportIntent(raw)
                    return
                }
                val url = (if (internal) UrlPolicy.internalOrNull(raw) else UrlPolicy.webOrNull(raw))
                    ?: return
                // Armored — a navigate() hiccup must never escape onNewIntent
                // (an uncaught exception here kills the process).
                try {
                    // Bookmarks/history send zephyr.newtab=true — a tap opens a
                    // dedicated tab instead of replacing whatever the current tab shows.
                    val wantNewTab = internal && intent.getBooleanExtra("zephyr.newtab", false)
                    // Navigate ONLY from a VISIBLE state. Every earlier fix still
                    // called newTab+navigate while MainActivity was STOPPED under
                    // the panels activity — on some shells a WebView
                    // created+loaded in a stopped activity never starts rendering
                    // → white tab. When not resumed: keep the pending record;
                    // onResume() — which ALWAYS follows onNewIntent/onCreate —
                    // performs the open while the window is actually on screen..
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
                    // (user's screen recording: link from a messenger → the home
                    // screen lingered, Back led to home, only a second Back returned
                    // to the messenger): a home screen that COVERS a page is not
                    // empty — the link replaced that page in the same tab, became
                    // «the page opened from home», and Back went home instead of back
                    // to the app. Only a home with nothing under it is reused now.
                    val onHome = tabs.current?.let { it.isHome && it.pageUnderHome == null } ?: true
                    val openInNewTab = wantNewTab || !onHome
                    // A link from another app — not one of our own panels — marks its
                    // tab "Open in Zephyr" from the in-app browser window is the
                    // same link from the same app, only moved — it keeps the way back
                    val fromApp = !internal ||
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
                // The intent DID arrive — drop the PendingOpen backup so
                // onResume() does not open it a second time (only when consumed;
                // the deferred path needs the record intact).
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) PendingOpen.clear()
            }
        }
        // The old no-payload else branch (consumePendingOpen() right in
        // onNewIntent) is GONE — onNewIntent fires while we are still covered by
        // the panel (Stopped), i.e. the exact state that produced white tabs.
        // onResume() → consumePendingOpen() owns ALL deferred opens now.
    }

    /** →22: the channel for panel taps (bookmarks / history).
     *  PendingOpen.deliver() calls this on the live instance, same process.
     *  The open is performed ONLY from a RESUMED state. When the panel taps
     *  us we are virtually always STOPPED under the panels activity —
     *  creating the tab and loadUrl() right here was the common denominator
     *  of ALL previous attempts (1.7.20 intent, 1.7.21 in-process) and the
     *  likely white-tab source. Returns true ONLY when applied; false keeps
     *  the pending record and the panel falls back to the ACTION_VIEW intent
     *  — onResume() then opens the URL while the window is really on screen. */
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

    /** The ONE open routine for panel taps — always runs while the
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

    /** Self-healing fallback for bookmark/history taps — see PendingOpen.
     *  THE single deferred-open point — runs from onResume() only (activity
     *  resumed + visible). onNewIntent no longer consumes here, so the «open
     *  while stopped» white-tab path is unreachable by construction. */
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

    /** The deferred link came from another app (see Tab.fromApp). */
    private var pendingFromApp = false

    /** Zephyr-style://import?d=domain&c=urlsafe-base64-css — a style shared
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
     * This was called `loadInNewOrCurrent`, which promised a behaviour it
     * never had — it opens no new tab. The name is why an external link was
     * routed through here in the first place, and why it quietly replaced the
     * page the user was on. External links now decide for themselves; this is
     * for navigations that genuinely belong in the current tab, such as a
     * voice search the user just spoke.
     */
    internal fun loadInCurrentTab(url: String) {
        if (tabs.current == null) tabs.newTab(Urls.DEFAULT_HOME, Prefs.alwaysIncognito)
        navigate(url)
    }

    override fun onPause() {
        super.onPause()
        // From here on, a finished answer is announced in the status bar
        // instead of only inside a window nobody is looking at
        onScreen = false
        main.removeCallbacks(nightTick)   // Stop the night-schedule minute ticker
        tabs.current?.let { tabs.capture(it) }
        // WebView.onPause() suspends JS/layout but does NOT reliably stop HTML5
        // media — a YouTube video kept playing audio in the background. Every
        // tab's media elements are paused from JS as well, and a fullscreen video
        // is collapsed. Except the media that is meant to go on — the video in
        // the picture-in-picture window, or with «background playback» on, the
        // tab that plays.
        val keep = pip.mediaKeepAliveTab()
        // From now on that tab is told it is still on screen (BackgroundPlay)
        pip.keepPlayingTabId = keep?.id ?: -1L
        for (t in tabs.tabs) (t.webView as? com.zephyr.browser.ui.SelWebView)?.keepVisible = t === keep
        pauseAllMedia(except = keep)
        if (!pip.isInPipMode() && pip.pipTab == null) chromeClient.hideCustomViewIfShown()
        tabs.current?.let { if (it !== keep) it.webView?.onPause() }
        // Previews lived only in memory until the switcher opened — Xiaomi
        // unloads the app in the background and they were gone. Changed ones go
        // to disk now.
        tabs.tabs.forEach { tabs.previews.persist(it) }
        tabs.saveSession()
        // WebView writes cookies to disk only every ~30 s — a login made right
        // before the app was swiped away could be lost. Persist them the moment we
        // leave the screen.
        try { android.webkit.CookieManager.getInstance().flush() } catch (_: Exception) {}
        AdBlockManager.flushBlocked()
    }

    override fun onResume() {
        super.onResume()
        onScreen = true
        pip.keepPlayingTabId = -1L   // Pages see their real visibility again
        for (t in tabs.tabs) (t.webView as? com.zephyr.browser.ui.SelWebView)?.keepVisible = false
        takeStepUnderPanel()   // the panel did not open: the step is still owed
        runAfterLeave()        // The browser came back before it was hidden
        // The «toolbar in the site's color» switch may have changed in Settings
        chrome.refreshSiteColor(animate = false)
        // the answer is in front of the user now; the status bar copy is stale
        com.zephyr.browser.ai.AiReplyNotice.clear(this)
        // The Settings switch called applyBottomSearchBarPosition on `activity
        // as? MainActivity` — but that `activity` IS SettingsActivity, so the
        // cast quietly returned null and nothing ever moved. The browser
        // re-applies the choice itself every time it comes back to the front.
        applyBottomSearchBarPosition()
        // The assistant's browser tools act through this activity
        com.zephyr.browser.ai.AiTools.host = this
        // Bookmark/history tap whose ACTION_VIEW intent was lost by the shell — the
        // panel left a fresh PendingOpen record; open it now. (The normal
        // onNewIntent path already cleared the record — no double open.)
        consumePendingOpen()
        // A tab the "Recently closed" panel asked back
        RecentlyClosed.pendingReopen?.let { RecentlyClosed.pendingReopen = null; reopenClosedTab(it) }
        // Files launch probe — Settings/Menu write files_launch_probe.txt right
        // before starting FilesActivity; the activity deletes it in its first line.
        // If the file is still here (and fresh), the launch DIED before any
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
                        .setPositiveButton(R.string.crash_share_report) { _, _ -> tools.shareCrashText(crash) }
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
        // On the home screen every WebView stays suspended — resuming the
        // one hidden behind the opaque home view would let the auto-resuming
        // players sound again (home = everything paused).
        if (homeView.visibility != View.VISIBLE) tabs.current?.webView?.onResume()
        // OnStop paused every WebView; the floating player is on screen too
        floating.floatingTab?.webView?.let { try { it.onResume() } catch (_: Exception) {} }
        // Toolbar buttons / background / home settings may have changed in Settings —
        // apply them without a restart (recreateUi reloads the home too). Right after
        // onCreate they are already applied: re-applying them only delayed the first frame.
        if (uiFreshFromCreate) uiFreshFromCreate = false else recreateUi()
        // Night-mode schedule — checked right now, then every minute while the
        // browser is on screen (app theme + page appearance flip automatically).
        applyNightSchedule()
        main.postDelayed(nightTick, 60_000)
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacks(sleepTick)
        main.removeCallbacks(sessionSaveTask)
        // This instance is going away — panels must fall back to the classic
        // ACTION_VIEW intent until a new MainActivity registers.
        if (PendingOpen.sink === panelSink) PendingOpen.sink = null
        // /3c: drop pending delayed runnables (the media second pass and the
        // fullscreen bar re-asserts) — the activity is going away.
        suspendMediaSecondPass?.let { main.removeCallbacks(it) }
        fullscreenReassert1?.let { main.removeCallbacks(it) }
        fullscreenReassert2?.let { main.removeCallbacks(it) }
        // Selection read-aloud engine — stop and release
        try { translation.tts?.stop(); translation.tts?.shutdown() } catch (_: Exception) {}
        translation.tts = null
        // Drop the floating-player overlay (the window belongs to THIS
        // activity's content view; the WebViews die with the process anyway —
        // do NOT destroy them here, closeTab/TabManager own that).
        floating.detachFloatingUi()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            fullscreenContainer.visibility == View.VISIBLE -> chromeClient.hideCustomViewIfShown()
            // The inline url bar closes first (like Chrome's suggestion drop); it also
            // leaves edit mode (omnibox focus + keyboard go away)
            urlPanel.urlOverlayPanel?.visibility == View.VISIBLE -> {
                urlPanel.hideUrlBarOverlay()
                if (omniboxInput.hasFocus()) omniboxInput.clearFocus()
            }
            suggestions.suggestionsPanel.visibility == View.VISIBLE -> suggestions.hideSuggestions()
            errorOverlay.visibility == View.VISIBLE -> { errorOverlay.visibility = View.GONE }
            tabSwitcher.visibility == View.VISIBLE -> closeTabSwitcher()
            findBar.visibility == View.VISIBLE -> hideFindBar()
            // Nothing is left to go back to in this tab. It used to be CLOSED
            // and the next tab shown — so Back walked through every open tab,
            // closing each. As in Chrome and Kiwi, Back here leaves the browser
            // and the tabs stay; a tab that came from another app closes on its
            // own path (see historyBack) and returns to that app.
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
            onPickLanguage = { translation.pickTranslateLanguage() }
            onToggle = { translation.toggleTranslation() }
            onClose = { tabs.current?.translateBarClosed = true; translation.updateTranslateBar() }
        }
        findViewById<FrameLayout>(R.id.contentStage).let { stage ->
            stage.addView(View(this).apply { background = chrome.topHaze }, stage.indexOfChild(errorOverlay) + 1,
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        findViewById<FrameLayout>(R.id.contentStage).addView(translateBar,
            com.zephyr.browser.ui.TranslateBar.layoutParams(this))
        chrome.watchInsets()
        findInput = findViewById(R.id.findInput)
        findCount = findViewById(R.id.findCount)
        findViewById<ImageButton>(R.id.btnHome).setOnClickListener { goHome() }
        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener { MenuSheets.showMainMenu(this) }
        tabCounter.setOnClickListener { openTabSwitcher() }
        btnSiteSecurity.setOnClickListener { showSiteInfo() }
        imgFavicon.setOnClickListener { showSiteInfo() }
        imgFavicon.isLongClickable = false
        btnSiteSecurity.isLongClickable = false

        // Edge-swipe navigation — floating arrow indicator over the content
        gestures.setupEdgeGestureIndicator()
        try { gestures.requestEdgeGestureExclusion() } catch (_: Exception) {}
        // The exclusion rects were only re-claimed on window focus — a
        // rotation or resize silently dropped them until the next focus
        // change, so the system back gesture ate the strips again. Re-claim on
        // every root layout pass (API 29+ only, guarded).
        rootView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                try { gestures.requestEdgeGestureExclusion() } catch (_: Exception) {}
            }
        }

        // suggestions panel (dropdown overlay directly below the top bar)
        suggestions.suggestionsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            elevation = 12f
            // themed rounded background (was fully transparent over page content)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(ThemePalette.color(this@MainActivity, R.attr.zToolbar, 0xFF202124.toInt()))
                cornerRadius = dp(16).toFloat()
            }
            clipToOutline = true
        }
        suggestions.suggestionsList = androidx.recyclerview.widget.RecyclerView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@MainActivity)
            adapter = SuggestionsAdapter(this@MainActivity).also { suggestions.suggestionsAdapter = it; suggestions.wireSuggestionRows(it) }
        }
        suggestions.suggestionsPanel.addView(suggestions.suggestionsList)
        suggestions.suggestionsPanel.visibility = View.GONE
        // FIX for startup ClassCastException: the panel was previously added into the vertical
        // LinearLayout child of rootView, which rewrites LayoutParams to
        // LinearLayout.LayoutParams — the subsequent cast to FrameLayout.LayoutParams crashed.
        // Attach it to the contentStage FrameLayout instead: type matches AND the panel now
        // correctly overlays page content right below the top bar.
        findViewById<FrameLayout>(R.id.contentStage).addView(suggestions.suggestionsPanel, FrameLayout.LayoutParams(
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
        chrome.placeBar()
        chrome.applyNavBarColor()   // Bottom omnibox → nav bar matches the toolbar
        try {
            val wantBottom = Prefs.bottomSearchBar
            // The suggestion list lives inside the content stage — it has to hang
            // off the SAME edge as the bar, otherwise the omnibox sits at the
            // bottom while its suggestions drop from the top of the page.
            (suggestions.suggestionsPanel.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                val g = if (wantBottom) Gravity.BOTTOM else Gravity.TOP
                val top = if (wantBottom) 0 else chrome.underBar()
                if (lp.gravity != g || urlPanel.urlOverlayPanel?.visibility != View.VISIBLE && lp.topMargin != top) {
                    lp.gravity = g
                    lp.topMargin = top
                    lp.bottomMargin = if (wantBottom) dp(6) else 0
                    suggestions.suggestionsPanel.layoutParams = lp
                }
            }
            // The load line overlays the page on the bar's edge
            findViewById<View>(R.id.pageProgress)?.let { bar ->
                (bar.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                    val g = if (wantBottom) Gravity.BOTTOM else Gravity.TOP
                    if (lp.gravity != g) { lp.gravity = g; bar.layoutParams = lp }
                }
            }
        } catch (_: Throwable) {}
    }

    internal fun omniboxRequestFocus() {
        // The input is non-focusable while browsing (tap → URL sheet); editing
        // requires flipping this on first
        omniboxInput.isFocusable = true
        omniboxInput.isFocusableInTouchMode = true
        omniboxInput.requestFocus()
        // A programmatic focus does not reliably raise the IME while the touch
        // cycle is still settling — ask again from a post{} (SHOW_IMPLICIT)
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        omniboxInput.post { imm.showSoftInput(omniboxInput, InputMethodManager.SHOW_IMPLICIT) }
    }

    /** Public entry for the URL bottom sheet (edit button / URL row tap). */
    fun omniboxRequestFocusPublic() = omniboxRequestFocus()

    /**
     * A tap on the omnibox does BOTH at once — enters the classic edit mode
     * (raw URL, select-all, keyboard) AND keeps the inline action row (share /
     * copy / pencil) visible below the omnibox while editing. The row hides
     * together with the suggestions when the input loses focus.
     */
    internal fun enterOmniboxEdit() {
        omniboxRequestFocus()
        urlPanel.showUrlBarOverlay()
    }

    /** Omnibox: text + cursor ALWAYS visible; tap anywhere in the pill focuses input; click selects-all (Chrome). */
    private fun setupOmnibox() {
        // Tap → FULL selection in one action (user report: tapping the URL did not visibly
        // select it). Plain selectAll() inside the click/focus callbacks was undone by the
        // framework: when an EditText gains focus BY TOUCH, Android's touch handling
        // repositions the cursor AFTER those callbacks run, silently clearing the selection.
        // setSelectAllOnFocus(true) covers the focus-gain path, and post{} re-asserts the
        // selection after the touch sequence settles (Chrome-style).
        omniboxInput.setSelectAllOnFocus(true)
        // →: the omnibox input is NOT focusable by touch, so a tap is a CLICK —
        // and that click now enters the classic edit mode (raw URL + select-all
        // + keyboard, like) WHILE ALSO dropping the inline action row below the
        // omnibox (share / copy / ⋮ — see enterOmniboxEdit). The row hides
        // again when the input loses focus.
        omniboxInput.isFocusable = false
        omniboxInput.isFocusableInTouchMode = false
        omniboxInput.isClickable = true
        // Tap → edit mode + action row AT ONCE
        omniboxInput.setOnClickListener { enterOmniboxEdit() }
        omniboxPill.setOnClickListener { enterOmniboxEdit() }
        omniboxInput.setOnFocusChangeListener { _, hasFocus ->
            chrome.paintOmnibox(editing = hasFocus)
            if (hasFocus) {
                // (Chrome behavior): edit mode shows the RAW url (with %XX), display mode
                // shows the decoded pretty form
                val t = tabs.current
                if (t != null && !t.isHome && t.pageUrlSnapshot.isNotEmpty()) {
                    omniboxInput.setText(t.pageUrlSnapshot)
                }
                // Posted — setText() above resets the selection AND the touch-driven cursor
                // placement lands after this callback; re-assert async.
                omniboxInput.post { if (omniboxInput.text.isNotEmpty()) omniboxInput.selectAll() }
                suggestions.omniboxFocusText = omniboxInput.text.toString()
                suggestions.omniboxLastTyped = suggestions.omniboxFocusText
                // most address-bar sessions end in a search: have its connection ready
                SpeedEngine.preconnect(Prefs.currentEngine().urlTemplate, suggestions.isPrivateNow())
                suggestions.showSuggestions()
            } else {
                suggestions.hideSuggestions()
                // Leaving edit mode also drops the inline action row
                urlPanel.hideUrlBarOverlay()
                updateOmniboxForTab(tabs.current)
                // Edit mode over → taps open the URL sheet again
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
            // The field's own completion edits are not typing
            if (!omniboxInput.hasFocus() || omniboxInput.applying) return@doAfterTextChanged
            val typed = omniboxInput.typedText
            val deleting = typed.length < suggestions.omniboxLastTyped.length
            suggestions.omniboxLastTyped = typed
            suggestions.querySuggestions(typed, allowInline = !deleting)
        }
        // SWIPE DOWN ON THE OMNIBOX → refresh (Chrome-style shortcut, toggle in
        // Settings → Gestures). Works on the pill AND the input while browsing (input
        // not focused); returning false keeps every normal touch behavior.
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
        suggestions.hideSuggestions()
        omniboxInput.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(omniboxInput.windowToken, 0)
        val engine = Prefs.currentEngine()
        navigate(Urls.normalize(text) { q -> SearchEngines.searchUrl(engine.id, q) })
    }

    /**
     * Lays the top bar out from [com.zephyr.browser.ui.BarLayout] — the field,
     * home, tabs, menu and the chosen actions, in the user's order. The fixed
     * views keep their identity (listeners, tints, theming); only their place
     * in the bar changes.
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
        chrome.applyIconTints()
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
        "voice" -> Triple(R.drawable.ic_mic, R.string.voice_search) { voice.startVoiceSearch() }
        "share" -> Triple(R.drawable.ic_share, R.string.nav_share) { tools.shareCurrent() }
        "history" -> Triple(R.drawable.ic_history, R.string.history) { openPanel("history") }
        "downloads" -> Triple(R.drawable.ic_download, R.string.downloads) { openPanel("downloads") }
        "reader" -> Triple(R.drawable.ic_reader, R.string.reader_mode) { tools.openReader() }
        "incognito" -> Triple(R.drawable.ic_private, R.string.new_private_tab) { tabs.newTab(Urls.DEFAULT_HOME, true) }
        "desktop" -> Triple(R.drawable.ic_desktop, R.string.pc_mode) { toggleDesktopMode() }
        "find" -> Triple(R.drawable.ic_search, R.string.find_on_page) { showFindBar() }
        "translate" -> Triple(R.drawable.ic_translate, R.string.translate) { translation.translateCurrent() }
        "ai" -> Triple(R.drawable.ic_ai, R.string.ai_chat) { openAiChat(Prefs.engineId) }
        "image" -> Triple(R.drawable.ic_camera, R.string.image_search) { voice.openImageSearch(Prefs.engineId) }
        "addbookmark" -> Triple(R.drawable.ic_star_add, R.string.add_bookmark) { tools.addBookmark() }
        // The "print" slot was a DEAD action (empty lambda) — now opens the
        // page-source viewer; new slots: screenshot / pdf.
        "print" -> Triple(R.drawable.ic_script, R.string.page_source) { tools.showPageSource() }
        "source" -> Triple(R.drawable.ic_script, R.string.page_source) { tools.showPageSource() }
        "screenshot" -> Triple(R.drawable.ic_camera, R.string.menu_screenshot) { tools.captureScreenshot() }
        "pdf" -> Triple(R.drawable.ic_download, R.string.menu_save_pdf) { tools.saveAsPdf() }
        // The toolbar slots were missing several capabilities the menu
        // already had.
        "burn" -> Triple(R.drawable.ic_fire, R.string.burn_title) { burnEverything() }
        "files" -> Triple(R.drawable.ic_folder, R.string.files_title) {
            startActivity(Intent(this, com.zephyr.browser.files.FilesActivity::class.java))
        }
        "video" -> Triple(R.drawable.ic_video, R.string.sniff_menu) { media.showVideoSheet() }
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

    /** A background tab opened/closed. The current page stays
     *  attached: only the counters and lists follow. */
    private fun onTabListChanged() {
        if (floating.floatingTab != null && tabs.tabs.none { it === floating.floatingTab }) floating.detachFloatingUi()
        updateTabCounter()
        if (tabSwitcher.visibility == View.VISIBLE) tabSwitcher.refresh()
    }

    /** True when [view] is the page on screen: page events of other WebViews
     *  (background tabs, popups, the floating player) must not drive the
     *  omnibox, the error page or the current tab's state. */
    fun isCurrentView(view: WebView): Boolean = tabs.current?.webView === view

    /**
     * The page the home screen covers keeps running, and YouTube's autoplay / SPA
     * routes change its address by themselves. Such a page must not take the tab
     * back from the home screen: while home covers it, it is only the page under
     * home ([TabManager.Tab.pageUnderHome] reads the WebView). Leaving home is
     * always an explicit step (returnToPageUnderHome, navigate — the page home
     * waits for is [homeHeldFor] and drives the tab as usual).
     */
    private fun homeCovers(tab: TabManager.Tab): Boolean =
        tab.isHome && homeHeldFor !== tab && homeView.visibility == View.VISIBLE

    /** Page start of a WebView that is not on screen: only its own tab learns it
     *  (a home tab stays home — its WebView is the page under home). */
    fun onBackgroundPageStarted(view: WebView, url: String) {
        tabs.tabs.firstOrNull { it.webView === view }?.takeIf { !it.isHome }?.pageUrlSnapshot = url
    }

    internal fun onTabSwitched(tab: TabManager.Tab?) {
        // every tab has its own translation state (and the home screen none)
        if (::translateBar.isInitialized) translation.updateTranslateBar()
        // Floating player, guard 1: the floating tab was CLOSED somewhere
        // (switcher, close-all, group delete) — closeTab already destroyed its
        // WebView, so only the overlay window remains to clean up.
        if (floating.floatingTab != null && tabs.tabs.none { it === floating.floatingTab }) floating.detachFloatingUi()
        // Floating player, guard 2: the floating tab is being SELECTED
        // (switcher tap, expand button, session restore). Tear the overlay down
        // FIRST — the normal flow below then re-attaches the SAME live WebView
        // (attachPageView wraps it in a fresh SmartPull: its parent is the
        // floating window, not a SwipeRefreshLayout).
        if (tab != null && tab === floating.floatingTab) floating.detachFloatingUi()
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
            // The WebView is wrapped in a SwipeRefreshLayout (pull-to-refresh)
            attachPageView(wv)
            // apply per-site settings when host known
            tabs.applySettingsFor(wv, tab)
            // Quick cross-fade of the newly attached page
            Anim.fadeIn(wv, 120)
        }
        chrome.applyChrome()
        updateOmniboxForTab(tab)
        updateTabCounter()
        if (tabSwitcher.visibility == View.VISIBLE) tabSwitcher.refresh()
    }

    internal fun wireWebView(wv: WebView, tab: TabManager.Tab) {
        if (wv.tag == null) {
            wv.tag = tab.id
            wv.webViewClient = browserClient
            wv.webChromeClient = chromeClient
            wv.addJavascriptInterface(ZephyrBridge(tab), "Zephyr")
            FormChannel.attach(wv) { forms.onFormEvent(tab, it) }
            PageChannel.attach(wv) { _, e -> onPageEvent(tab, e) }
            // What userscripts ask of the browser (storage, requests, menu…)
            if (!tab.incognito) {
                val gm = com.zephyr.browser.userscripts.GmBridge(this, tab, wv)
                tab.gmBridge = gm
                wv.addJavascriptInterface(gm, com.zephyr.browser.userscripts.GmBridge.NAME)
            }
            wv.setDownloadListener { url, userAgent, contentDisposition, mime, size ->
                downloads.onDownloadRequested(url, userAgent, contentDisposition, mime, size)
            }
            // The WebView paints ITS OWN background before any page content — a
            // white base flashed through on every dark-page navigation and during
            // translation. The base now follows the effective page appearance.
            tabs.paintBase(tab, wv)
            // On editable fields hitTestResult returns EDIT_TYPE (not UNKNOWN),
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
                    contextMenu.showContextMenu(view, hit)
                    true
                } else false   // EDIT/UNKNOWN/… → native selection & paste keep working
            }
        }
    }

    // ---------------- navigation ----------------

    fun navigate(url: String) {
        urlPanel.hideUrlBarOverlay()
        // A typed / pasted userscript link opens the install window
        if (tabs.current?.incognito != true && com.zephyr.browser.userscripts.ScriptInstaller.isUserScriptUrl(url)) {
            scriptUi.offerUserscriptInstall(url); return
        }
        val tab = tabs.current ?: tabs.newTab(Urls.DEFAULT_HOME, Prefs.alwaysIncognito)
        if (url == Urls.DEFAULT_HOME) {
            tab.pageUrlSnapshot = url
            tab.startUrl = url
            showHome()
            updateOmniboxForTab(tab)
            return
        }
        // The page the home screen covered stays in the WebView's history, so
        // Back skipped the home screen. It is now remembered as the step before
        // the opened page.
        val covered = tab.webView?.takeIf { homeView.visibility == View.VISIBLE && it.url?.startsWith("http") == true }
        if (covered != null) {
            tab.homeSlot = covered.copyBackForwardList().currentIndex + 1
            tab.homeSlotUrl = url
            tab.homeSlotReached = false
            tab.homeSlotEnd = tab.homeSlot
            tab.homeSlotOpenedAt = android.os.SystemClock.uptimeMillis()
            tab.homeSlotBack = tab.homeLink == TabManager.HOME_AFTER   // home BEFORE a first page: nothing behind it
        }
        tab.homeLink = TabManager.HOME_NONE   // A new page replaces the home entry
        // The home screen covers the tab's previous page, and hiding it at once
        // uncovered that page for the whole load. As in Chrome, the home screen
        // now stays until the new page has something to draw
        // (onPageCommitVisible).
        if (covered != null) holdHomeFor(tab) else hideHome()
        val wv = tabs.ensureWebView(tab)
        wireWebView(wv, tab)
        // Offline archives load via file:// — file access is granted ONLY for
        // paths inside our own offline dir, never for arbitrary file URLs.
        //
        // The assistant's own workspace joins that short list, so an HTML
        // mini-app it wrote can actually open. Still a whitelist of two
        // directories, not a switch: a page from the open web must never be
        // able to read the phone's files, which is why this is not simply
        // enabled in TabManager. Set on every navigation, so a tab that once
        // showed a saved page does not keep file access for whatever it loads
        // next.
        wv.settings.allowFileAccess = UrlPolicy.fileAccessAllowed(this, url)
        attachPageView(wv)
        // The offline case is reported by the error overlay itself (see
        // onMainFrameError) — no second banner competing with it.
        showOfflineNotice(false)
        wv.loadUrl(url)
        tab.pageUrlSnapshot = url
        updateOmniboxForTab(tab)
    }

    // One history for Back / Forward / gestures ---------------- The home screen is not a
    // WebView page. It is kept as one virtual entry next to the page the tab's WebView
    // still holds (Tab.homeLink), so the Back button, the edge swipes and the Forward
    // button all walk the same history — and returning to the page is a re-attach of the
    // live WebView, never a reload.

    /** Shows again the live page the home screen covers. */
    private fun returnToPageUnderHome(tab: TabManager.Tab): Boolean {
        val url = tab.pageUnderHome ?: return false
        // after a restart the page is only remembered (savedUnder): load it
        val live = tab.webView?.url?.startsWith("http") == true
        tab.homeLink = TabManager.HOME_NONE
        tab.savedUnder = null
        tab.pageUrlSnapshot = url
        // Another tab: selecting it shows the page now
        if (tabs.current !== tab) tabs.select(tab) else onTabSwitched(tab)
        if (!live) navigate(url)
        return true
    }

    /** @return false when the current tab has no step back (home is its first). */
    /** The smart menu's navigation row — the very paths the toolbar uses. */
    fun navBack() { historyBack() }
    fun navForward() { historyForward() }
    fun navReload() { reload() }

    internal fun historyBack(): Boolean {
        val tab = tabs.current ?: return false
        // The home screen still waits for the page tapped on it — Back cancels that
        // load and stays home. (The WebView still stands on the page home covers, so
        // a plain WebView step went one page further back than that.)
        if (homeHeldFor === tab) { cancelHomeHold(tab); return true }
        // As in Chrome, the panel is the step before the page opened from it.
        // The usual step is taken underneath, and the panel slides up over it.
        val panel = panelBehind(tab) ?: return historyStep(tab)
        // The step was taken first, so the home screen (the step before a tab's
        // first page) showed while the panel was still opening. The panel opens
        // now; the step is taken once this screen is hidden.
        stepUnderPanel = tab
        openPanel(panel)
        return true
    }

    /** What Back to the other app leaves for when the window is hidden. */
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
                return stepFromHome(tab, tab.homeSlot - 1)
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
        // The first page of a link from another app — back to that app, the tab
        // closes as in Chrome (the home screen is not a step of it)
        if (tab.fromApp && Prefs.backToApp) {
            tab.fromApp = false
            // Closing the link's tab selected whatever tab was next, so the
            // browser reopened on a page the user had not been on. It reopens
            // on the home screen; an older page is kept under it, not shown.
            //
            // The tab was closed and the home screen drawn BEFORE leaving, so the leave
            // animation carried the home screen. The browser leaves first; the tab is
            // closed once the window is out of sight (onStop), with the page still on
            // screen until then.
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

    /** Home stands between two pages of the tab, and the WebView is on the other one:
     *  home stays until the wanted page draws, or that other page would show. */
    private fun stepFromHome(tab: TabManager.Tab, index: Int): Boolean {
        val wv = tab.webView ?: return false
        val list = wv.copyBackForwardList()
        val at = index.coerceAtMost(list.size - 1)
        val url = list.getItemAtIndex(at)?.url ?: return false
        tab.homeLink = TabManager.HOME_NONE
        tab.savedUnder = null
        tab.pageUrlSnapshot = url
        holdHomeFor(tab)
        attachPageView(wv)
        wv.goBackOrForward(at - list.currentIndex)
        updateOmniboxForTab(tab)
        uncoverLater(wv, 2000)
        return true
    }

    /** @return false when there is no step forward. */
    internal fun historyForward(): Boolean {
        val tab = tabs.current ?: return false
        if (tab.isHome) {
            // home between two pages: Forward goes to the page opened from it
            if (tab.homeLink == TabManager.HOME_AFTER && atHomeSlot(tab, -1)) {
                return stepFromHome(tab, tab.homeSlotEnd)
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

    /** Whether the tab's WebView stands at its home slot (+[offset]) and
     *  the slot still holds the page that was opened from home. */
    private fun atHomeSlot(tab: TabManager.Tab, offset: Int): Boolean {
        val slot = tab.homeSlot
        if (slot < 1) return false
        val list = tab.webView?.copyBackForwardList() ?: return false
        if (if (offset == 0) list.currentIndex !in slot..tab.homeSlotEnd else list.currentIndex != slot + offset) return false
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
        // The page as the user leaves it is the "Continue" card's preview
        tabs.current?.takeIf { !it.isHome && homeView.visibility != View.VISIBLE && !switcherVisible }?.let { t ->
            tabs.capture(t)
            val shot = t.thumbnail
            if (shot != null && !t.incognito && !Prefs.alwaysIncognito) SitePreviews.offer(shot, t.thumbnailUrl)
        }
        suggestions.hideSuggestions()
        omniboxInput.clearFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(omniboxInput.windowToken, 0)
        closeTabSwitcher()
        hideFindBar()
        // Leaving a page for the home screen also stops its sound — the media of
        // the page we are leaving is paused before the home shows. The FLOATING
        // tab keeps playing (that is the whole point of the mini window — surf +
        // listen/watch at the same time).
        pauseAllMedia(except = floating.floatingTab)
        chromeClient.hideCustomViewIfShown()
        navigate(Urls.DEFAULT_HOME)
        translation.updateTranslateBar()   // the home screen has no translation; the page keeps it for Back
    }

    /** Pauses every <video>/<audio> element in every live tab. Runs from
     *  OnPause() (leaving the app) and goHome() — WebView.onPause() alone does
     *  not stop HTML5 media playback, so YouTube kept sounding in the background.
     *  FIX 1a: the old script only touched the TOP document — kinogo-style
     *  players live in SAME-ORIGIN IFRAMES and/or auto-resume right after the
     *  pause event. [pauseMediaJs] now pauses media in the top document AND
     *  inside every reachable iframe, disables autoplay so a player cannot
     *  resurrect itself, and still pokes the YouTube #movie_player API (top
     *  document and iframes). */
    private fun pauseAllMedia(except: TabManager.Tab? = null) {
        try {
            val js = pauseMediaJs()
            for (t in tabs.tabs) {
                // The floating player's media keeps playing when the browser
                // itself pauses things (home screen / background pass) — only
                // LEAVING THE APP (onPause default) pauses everything.
                if (except != null && t === except) continue
                val wv = t.webView ?: continue
                try { wv.evaluateJavascript(js, null) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    /** The media-pause script (see [pauseAllMedia]). */
    internal fun pauseMediaJs(): String =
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

    // Pending delayed second media-pause pass (see suspendBackgroundMedia)
    private var suspendMediaSecondPass: Runnable? = null

    /** The home screen is OPAQUE and covers every tab, but the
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
        // The floating player is ON SCREEN (its overlay sits above the home
        // view) — its media and its WebView stay live.
        pauseAllMedia(except = floating.floatingTab)
        try {
            for (t in tabs.tabs) {
                if (t === floating.floatingTab) continue   // Keep the floated WebView running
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

    /** Is this tab's page actually on screen right now? Home and
     *  the tab switcher cover all pages; a fullscreen video IS the current tab's
     *  page (its player must not be paused by the background pass). */
    internal fun isTabPageVisibleNow(t: TabManager.Tab): Boolean {
        if (t === floating.floatingTab) return true   // The floating overlay IS on screen
        if (t !== tabs.current) return false
        if (t === homeHeldFor) return true   // Its page is about to show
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
        // The home view sits ON TOP of webContainer, and the old Anim.fadeIn(homeView,
        // 120) made it semi-transparent for 120 ms — the page behind (e.g. YouTube)
        // showed through right after pressing the home button.
        // The home view is now OPAQUE from the very first frame; the motion moved
        // INSIDE it (HomePageView.animateContentIn animates the content column over an
        // opaque background — nothing can bleed through).
        homeHeldFor = null   // Home asked for again — no longer waiting on a page
        hideError()          // it belongs to the page, and lies above the home screen
        homeView.alpha = 1f
        homeView.animate().cancel()
        homeView.visibility = View.VISIBLE
        homeView.reload()
        homeView.animateContentIn()
        // The home screen covers EVERY tab — suspend all the WebViews behind
        // it (JS pause + onPause + delayed second pass for auto-resuming
        // kinogo-style players; see suspendBackgroundMedia).
        suspendBackgroundMedia()
        chrome.refreshSiteColor(animate = false)
        chrome.paintBars()
    }

    /** The tab whose new page the home screen waits for (see navigate). */
    internal var homeHeldFor: TabManager.Tab? = null
    /** Counts the holds, so that a late answer does not end the next one. */
    private var homeHold = 0
    /** The page waited for has begun; what ends before that is the page it replaces. */
    private var heldPageStarted = false

    private fun holdHomeFor(tab: TabManager.Tab) {
        homeHeldFor = tab
        homeHold++
        heldPageStarted = false
        // the cancelled pause pass would otherwise stop media of the arriving page
        suspendMediaSecondPass?.let { main.removeCallbacks(it) }
        suspendMediaSecondPass = null
    }

    /** The held page drew its first frame (or ended / failed) — show it. */
    private fun releaseHome() {
        if (homeHeldFor != null && homeHeldFor === tabs.current) hideHome()
        homeHeldFor = null
    }

    /** The document being shown is an error page of the WebView. */
    private var mainFrameFailed = false

    /** The new page has arrived, but the WebView goes on showing the old one until the new
     *  one has painted ([onPagePainted]); a page that never says so is not waited for long. */
    fun onPageArrived(view: WebView) = uncoverLater(view, 1500)

    /** What covers the page (home, the error screen) goes after [ms] at the latest. */
    private fun uncoverLater(view: WebView, ms: Long) {
        val hold = homeHold
        main.postDelayed({ if (hold == homeHold) uncover(view) }, ms)
    }

    private fun onPagePainted(view: WebView) {
        val hold = homeHold
        view.postVisualStateCallback(hold.toLong(), object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) { if (hold == homeHold) uncover(view) }
        })
    }

    private fun uncover(view: WebView) {
        if (!isCurrentView(view)) return
        releaseHome()
        if (!mainFrameFailed) hideError()
    }

    /** The page tapped on home will not show (Back, a download): the tab is
     *  home again, over the page it covered before. */
    internal fun cancelHomeHold(tab: TabManager.Tab) {
        val wv = tab.webView
        goHome(TabManager.HOME_AFTER)   // showHome() ends the hold
        try { wv?.stopLoading() } catch (_: Exception) {}
    }

    internal fun hideHome() {
        homeHeldFor = null
        homeView.visibility = View.GONE
        chrome.refreshSiteColor(animate = false)
        chrome.paintBars()
    }

    /**
     * . The plain SwipeRefreshLayout only checks "can the child scroll up" —
     * pages that scroll inside inner containers (body fixed, div scrolls) always
     * report "at top", so ANY touch could start a refresh, even an upward one.
     * [SmartPullRefresh] additionally requires:
     *  - the page must be at top AT THE MOMENT THE TOUCH STARTS, and
     *  - the FIRST significant vertical movement of the gesture must be DOWNWARD.
     * Scrolling up first disarms the gesture for the whole touch, so a
     * bottom-of-page pull-up can never trigger a refresh.
     *
     * Inner-container scroll pages now report their state via
     * Scripts.SCROLL_GATE (ZephyrBridge.reportScroll →
     * [MainActivity.pageInnerScroll]); the gesture is disarmed when any
     * ancestor of the touched element or the page itself is scrolled — a
     * mid-chat pull-up scrolls the chat instead of refreshing the page.
     *
     * The SCROLL_GATE report is ASYNC — the touchstart report lands a few ms
     * AFTER ACTION_DOWN already latched `armed`, so the value read at DOWN
     * was from the PREVIOUS touch (e.g. a tap on the chat input that sits
     * OUTSIDE the scroller → stale false → refresh armed on a scrolled
     * chat). The gate is therefore RE-CHECKED on every ACTION_MOVE and
     * disarms ONE-WAY (never re-arms mid-gesture): once the page reports
     * inner scroll, the whole remaining gesture belongs to the page. The
     * direction decision also stopped being hair-trigger: a deliberate
     * DOWNWARD pull needs 24dp of travel AND 1.5× vertical dominance (an
     * accidental diagonal dip while starting an upward scroll can no longer
     * arm the refresh), while UP still decides at 12dp so real scrolling is
     * never delayed.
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
                    // !pageInnerScroll — the SCROLL_GATE JS says the
                    // page/element chain is scrolled inside → never arm here
                    armed = !web.canScrollVertically(-1) && !act.pageInnerScroll
                    firstDir = 0
                    downY = ev.rawY; downX = ev.rawX
                    return super.onInterceptTouchEvent(ev)   // let SRL record its own down
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    // The SCROLL_GATE report is ASYNC — it can land a few
                    // ms AFTER ACTION_DOWN latched `armed` (the value read
                    // at DOWN was from the PREVIOUS touch, e.g. on the chat
                    // input outside the scroller). Re-check on every MOVE
                    // and disarm ONE-WAY (never re-arm mid-gesture): if the
                    // page now reports inner scroll, this whole gesture
                    // belongs to the page.
                    if (act.pageInnerScroll) { armed = false; firstDir = -1 }
                    if (firstDir == 0) {
                        val dy = ev.rawY - downY
                        val dx = kotlin.math.abs(ev.rawX - downX)
                        // A deliberate DOWNWARD pull now needs 24dp of travel
                        // AND 1.5× vertical dominance (an accidental diagonal
                        // dip while starting an upward scroll can no longer
                        // arm the refresh); UP still decides at 12dp so real
                        // scrolling is never delayed.
                        if (dy > dp(24) || dy < -dp(12)) firstDir = if (dy > 0 && dy > dx * 1.5f) 1 else -1
                    }
                }
            }
            if (!armed || firstDir < 0) return false
            return super.onInterceptTouchEvent(ev)
        }

        /** The page's inner-scroll report is async — if it says «scrolled»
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

    internal fun attachPageView(wv: WebView) {
        // Fresh-page assumption until SCROLL_GATE reports the real
        // inner-container scroll state (a tab switch to an already-loaded,
        // scrolled-inside page must not keep the previous page's state).
        pageInnerScroll = false
        val curParent = wv.parent as? ViewGroup
        val srl: SwipeRefreshLayout = if (curParent is SwipeRefreshLayout) curParent else {
            // A WebView floated in the mini window still hangs in the (orphaned)
            // floating window — adding it to a SmartPull then threw "child
            // already has a parent". Release ANY non-SRL parent before wrapping.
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
        // The home screen leaves every WebView suspended
        // (suspendBackgroundMedia) — the page being attached is on screen again
        // and MUST resume, or it would stay frozen (no JS timers, no media, no
        // rendering). Covers navigate() and onTabSwitched's page branch; the
        // popups too (they select a tab → attachPageView).
        try { wv.onResume() } catch (_: Exception) {}
        // Tab switch to an already-loaded page — the gate script did not run
        // again on its own (no fresh onPageFinished), so re-arm it; the
        // initial rep(document.body) reports the current scroll state.
        try { wv.evaluateJavascript(Scripts.SCROLL_GATE, null) } catch (_: Exception) {}
    }

    fun lastKnownPageUrl(): String = tabs.current?.pageUrlSnapshot ?: ""

    // ---------------- WebViewClient callbacks (UI thread) ----------------

    fun onPageStarted(url: String) {
        // New page = fresh scroll state until SCROLL_GATE reports (see
        // pageInnerScroll / SmartPull)
        pageInnerScroll = false
        urlPanel.hideUrlBarOverlay()
        // An error screen stays until this page draws: under it is the WebView's own
        // error page, or the home screen
        mainFrameFailed = false
        heldPageStarted = true
        // The «one autofill prompt per page» key lasts one page load
        forms.autofillPromptKey = null
        val tab = tabs.current ?: return
        val underHome = homeCovers(tab)
        if (!underHome) tab.pageUrlSnapshot = url
        // A new page has no translation — the flag used to outlive the page,
        // and "Translate" on the next page tried to restore instead
        tab.translated = false
        tab.translating = false
        tab.translationTarget = ""
        tab.translateBarClosed = false
        translation.updateTranslateBar()
        if (url != Urls.DEFAULT_HOME && !underHome) {
            tab.homeLink = TabManager.HOME_NONE   // A page replaced the home entry
            // Back/forward from the home screen drives the current WebView
            // DIRECTLY (goBack/goForward — attachPageView never runs on that
            // path), so a WebView the home screen left suspended must be resumed
            // right here or the returning page would be frozen.
            if (homeView.visibility == View.VISIBLE) {
                tab.webView?.let { wv -> try { wv.onResume() } catch (_: Exception) {} }
            }
            if (homeHeldFor !== tab) hideHome()   // Held until the page draws
        }
        if (!underHome) {
            updateOmniboxForTab(tab)
            updateSecurityIcon()
            loadFaviconFor(url)
        }
        val wv = tab.webView ?: return
        // Per-site appearance + per-site JS/images/popups are re-evaluated on
        // EVERY page start — navigating wikipedia→youtube now swaps the look.
        tabs.applySettingsFor(wv, tab)
        wv.evaluateJavascript(Scripts.BRIDGE, null)
        // The inline translator must exist before the user taps "Translate" (it
        // defines window.__zephyrTranslate / TrRestore / TrCb page-side).
        wv.evaluateJavascript(Scripts.PAGE_TRANSLATOR, null)
        if (Prefs.blockWebRTC) wv.evaluateJavascript(Scripts.BLOCK_WEBRTC, null)
        if (Prefs.doNotTrack) wv.evaluateJavascript(Scripts.DO_NOT_TRACK, null)
        // userscripts: WebViews without document-start scripts get them here (ScriptInjector)
        com.zephyr.browser.userscripts.ScriptInjector.ensureLoaded(applicationContext)
        if (!tab.incognito && !com.zephyr.browser.userscripts.ScriptInjector.usesDocumentStart) {
            com.zephyr.browser.userscripts.ScriptInjector.injectFor(url, "document-start")
                .takeIf { it.isNotEmpty() }?.let { wv.evaluateJavascript(it, null) }
        }
        // YT adblock hooks MUST run before page scripts. They are a document-start
        // script (TabManager); this late copy only serves WebViews without
        // document-start scripts. The script asks itself whether to run.
        if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            wv.evaluateJavascript(Scripts.YT_ADBLOCK, null)
        }
    }

    fun onPageFinished(view: WebView, url: String) {
        if (homeHeldFor != null && homeHeldFor === tabs.current && !heldPageStarted) return   // the old page, cut short
        uncoverLater(view, 800)   // a page that has nothing to paint
        val tab = tabs.current ?: return
        val underHome = homeCovers(tab)
        if (!underHome) tab.pageUrlSnapshot = url
        scheduleSessionSave()   // Crash recovery has a fresh session
        if (url != Urls.DEFAULT_HOME && url != "about:blank") {
            recordHistory(url, tab.title.ifEmpty { url })
        }
        // After a saveState restore the scroll offset is NOT part of the bundle — put
        // the tab back exactly where the user left it (once per restore).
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
        // The page reports its bottom color itself (NavColor.hook, at document
        // start); this only covers WebViews without document-start scripts
        if (!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
            view.evaluateJavascript(NavColor.hook(tabs.edges.first, tabs.edges.second, resources.displayMetrics.density), null)
            view.evaluateJavascript(PageTheme.HOOK, null)
        }
        // Snapshot for the home cards — only while the page is really on screen
        // (not under home / the switcher / fullscreen), never private: SPA sites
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
        // YouTube ad blocker — video ads share googlevideo.com hosts with real content
        // (network filters would break playback), so YT gets a dedicated JS layer: CSS
        // hiding + skip-clicking + fast-forward, behind its own toggle.
        // Scripts.YT_ADBLOCK (v3) moved to onPageStarted — its fetch/XHR empty-VAST
        // hooks + JSON.parse surgery must precede every page script; only the
        // SponsorBlock injection below remains at document-idle.
        if (Prefs.adBlockMode > 0 && Prefs.youtubeAdBlock) {
            val host = Urls.domainOf(url).removePrefix("www.")
            val whitelisted = Prefs.adBlockWhitelist.any { host == it || host.endsWith(".$it") }
            if (!whitelisted && (host == "youtube.com" || host.endsWith(".youtube.com") ||
                host == "youtu.be" || host == "music.youtube.com")) {
                // SponsorBlock — skip sponsored segments inside the video
                // (sponsor.ajay.app community database; acts only on watch pages).
                // Categories come from the user's Settings → AdBlock → SponsorBlock
                // toggles; all-off → no injection at all.
                Scripts.sponsorBlockJs(this, Prefs.sbSponsor, Prefs.sbSelfpromo, Prefs.sbInteraction, Prefs.sbIntro)
                    .takeIf { it.isNotEmpty() }?.let { view.evaluateJavascript(it, null) }
            }
        }
        // Userscript engine — run-at document-end and document-idle (the default
        // phase). onPageFinished ≈ idle; end runs right before it so both
        // timings stay Tampermonkey-compatible. Incognito tabs are skipped.
        if (!tab.incognito && !com.zephyr.browser.userscripts.ScriptInjector.usesDocumentStart) {
            com.zephyr.browser.userscripts.ScriptInjector.injectFor(url, "document-end")
                .takeIf { it.isNotEmpty() }?.let { view.evaluateJavascript(it, null) }
            com.zephyr.browser.userscripts.ScriptInjector.injectFor(url, "document-idle")
                .takeIf { it.isNotEmpty() }?.let { view.evaluateJavascript(it, null) }
        }
        view.evaluateJavascript(Scripts.FAVICON_SNIFF, null)
        // A finished page clears the pull-to-refresh spinner
        (view.parent as? SwipeRefreshLayout)?.isRefreshing = false
        if (!tab.incognito && !Prefs.alwaysIncognito) {
            view.evaluateJavascript(Scripts.FORM_WATCHER, null)
            view.evaluateJavascript(Scripts.PAYMENT_WATCHER, null)
            // Card SAVE watcher — Luhn-valid PAN submitted → "Save card?" offer
            view.evaluateJavascript(Scripts.CARD_SAVE, null)
            // Identity-form watcher → autofill PROFILE offer (name/email/phone/…)
            view.evaluateJavascript(Scripts.IDENTITY_WATCHER, null)
            // The old SILENT maybeAutofill() call was removed — filling saved credentials
            // now goes exclusively through the gated flow: password-field focus → chip
            // dialog → biometric/PIN → inject.
        }
        if (tab.desktop) view.evaluateJavascript(Scripts.DESKTOP_VIEWPORT, null)
        // Stylus-like user CSS for this domain + the video sniffer hook. The style is
        // cached per-host (same pattern as domain settings); the sniffer hooks src
        // setters + fetch/XHR for m3u8/mp4/webm and reports via the bridge.
        styles.injectSiteStyle(view, url)
        if (Prefs.videoSniffer) view.evaluateJavascript(Scripts.MEDIA_SNIFFER, null)
        // Scroll-state gate for pull-to-refresh — UNCONDITIONAL (not
        // pref-gated): SmartPull needs the inner-container scroll state on
        // every page, chat SPAs first of all (see pageInnerScroll).
        try { view.evaluateJavascript(Scripts.SCROLL_GATE, null) } catch (_: Exception) {}
        updateTabCounter()
    }

    // Site styles (Stylus-like) ----------------

    /** SPA pages (z.ai chat etc.) scroll INSIDE inner containers, so the
     *  WebView itself always reports "at top" and SmartPull's
     *  canScrollVertically(-1) check armed the refresh while the chat history
     *  was scrolled mid-way. Scripts.SCROLL_GATE (injected on every page finish
     *  + attach) reports via ZephyrBridge.reportScroll whether the page itself
     *  or any ancestor of the touched element is scrolled — SmartPull then
     *  refuses to arm. Fresh-page assumption (false) until the JS reports
     *  otherwise. */
    @Volatile private var pageInnerScroll = false

    fun onVisitedHistory(url: String) {
        val tab = tabs.current ?: return
        if (homeCovers(tab)) return   // the page under home changed its own address
        if (url.isNotEmpty() && url != Urls.DEFAULT_HOME) {
            // An SPA route change (logout → /login) is a new page for the autofill
            // prompt as well
            if (url != tab.pageUrlSnapshot) forms.autofillPromptKey = null
            tab.pageUrlSnapshot = url
            updateOmniboxForTab(tab)
            updateSecurityIcon()
        }
    }

    /** A title belongs to the tab of its WebView: background tabs load too. */
    fun onReceivedTitle(view: WebView, title: String) {
        tabs.tabs.firstOrNull { it.webView === view }?.title = title
        if (!isCurrentView(view)) return
        // The letter-avatar fallback uses the tab title's initial — refresh the
        // omnibox icon when the title lands (Google SERP → "G" instead of the
        // previous page's leftover).
        tabs.current?.pageUrlSnapshot?.takeIf { it.isNotEmpty() && it != Urls.DEFAULT_HOME }?.let { loadFaviconFor(it) }
    }

    private fun recordHistory(url: String, title: String) {
        val tab = tabs.current ?: return
        if (tab.incognito || Prefs.alwaysIncognito) return
        // Offline archives (file://) never land in history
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

    /** Displayed-favicon key — the omnibox icon is re-set on EVERY call and
     *  The async network refresh can only land while its key is still current. */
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
        // The network refresh asks a third party for this site's icon, which
        // tells that third party the domain is being visited. Two rules follow,
        // and neither existed before:
        //   · never in a private tab — a browsing mode that quietly announced
        //     every domain to an outside service would be lying to the user;
        //   · never when the user has turned it off.
        // The letter avatar and whatever WebView itself reports still work, so
        // switching this off costs appearance, not function. The letter drawn
        // above is cached too — it used to count as "an icon is there", so the
        // real one was never fetched for that site again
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

    /** WebView reported the icon of [view]'s page (ChromeClient). */
    fun onFaviconChanged(view: WebView) {
        main.post {
            if (tabs.current?.webView === view) tabs.current?.pageUrlSnapshot?.let { refreshFavicon(it) }
        }
    }

    fun onMainFrameError(url: String, description: String, code: Int) {
        if (url == "about:blank") return
        mainFrameFailed = true
        releaseHome()   // The error page replaces the held home screen
        if (tabs.current?.let { homeCovers(it) } == true) return   // the user has gone home meanwhile
        // There were TWO error UIs fighting each other — this overlay and a
        // separate offline banner. One is enough, so the overlay itself now
        // states the real reason when the device is simply offline.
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
     * The certificate warning, now with working buttons.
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
        errorOverlay.findViewById<View>(R.id.btnErrorRetry).isEnabled = true
        errorOverlay.visibility = View.VISIBLE
    }

    private fun hideError() {
        errorOverlay.visibility = View.GONE
    }

    // EDGE-SWIPE NAVIGATION GESTURES ---------------- (the promised feature from
    // the 1.7.x roadmap — swipe from the left edge to go BACK, from the right
    // edge to go FORWARD, with a live arrow indicator). Implemented in
    // dispatchTouchEvent: events flow to the page UNCHANGED until the gesture is
    // confirmed (horizontal displacement beats vertical 2:1 and passes the engage
    // threshold) — only then the rest of the stream is consumed so the page stops
    // scrolling and the release performs the navigation.

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && android.os.Build.VERSION.SDK_INT >= 29) {
            try { gestures.requestEdgeGestureExclusion() } catch (_: Exception) {}
        }
        // Canonical immersive defense — dialogs, the WebView's own media
        // controls, keyboard and video overlay transitions all churn window focus
        // and used to resurrect the status bar DURING fullscreen video with
        // nothing left to re-hide it.
        if (hasFocus) keepSystemBarsHiddenIfFullscreen()
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        try {
            if (gestures.handleEdgeGesture(ev)) return true
        } catch (_: Exception) {}
        try {
            gestures.trackDoubleTap(ev)   // Double-tap → top/bottom of page
        } catch (_: Exception) {}
        return super.dispatchTouchEvent(ev)
    }

    private fun setupErrorOverlay() {
        errorOverlay.findViewById<Button>(R.id.btnErrorRetry).setOnClickListener {
            // Retrying while still offline used to reload anyway, which flashed
            // the WebView's own white error page behind this overlay on every
            // single tap. Check first, and just say so.
            if (!isOnline()) {
                errorOverlay.findViewById<TextView>(R.id.errorTitle).text =
                    getString(R.string.net_offline)
                errorOverlay.findViewById<TextView>(R.id.errorText).text =
                    getString(R.string.net_offline_hint)
                Toast.makeText(this, R.string.net_still_offline, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            it.isEnabled = false   // until the answer: the page, or the error again
            reload()
        }
    }

    // ---------------- omnibox state ----------------

    private fun updateOmniboxForTab(tab: TabManager.Tab?) {
        if (tab == null || tab.isHome) {
            // Clear UNCONDITIONALLY. The old `!omniboxInput.hasFocus()` guard left the
            // PREVIOUS page's URL in the field when a new (incognito) home tab opened
            // while the omnibox was focused — github.com leaked into the fresh incognito
            // tab. Focus is never stolen here, only the text is cleared.
            val engine = Prefs.currentEngine()
            omniboxInput.hint = getString(R.string.omnibox_engine_hint, SearchEngines.label(this, engine))
            omniboxInput.setText("")
            imgFavicon.visibility = View.GONE
        } else {
            val url = tab.pageUrlSnapshot
            // Percent-DECODED display URL (yandex.ru/search/?text=котики (Cyrillic), not %D0%BA…)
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
        // The counter counts only the tabs of the current mode — an incognito window
        // must not reveal (or be confused by) the number of normal tabs.
        val incognito = tabs.current?.incognito == true
        tabCounter.text = tabs.tabs.count { it.incognito == incognito }.toString()
    }

    // ---------------- incognito styling (TOR-like purple gradient) ----------------

    /** Sessions saved before titles were kept: the history knows the pages' names. */
    private fun nameRestoredTabs(restored: List<TabManager.Tab>) {
        val nameless = restored.filter { it.title.isEmpty() && !it.incognito }
            .associateWith { it.pageUnderHome ?: it.pageUrlSnapshot.ifEmpty { it.startUrl } }
            .filterValues { it.startsWith("http") }
        if (nameless.isEmpty()) return
        ioScope.launch {
            val dao = com.zephyr.browser.db.AppDb.get(applicationContext).historyDao()
            val names = nameless.mapValues { (_, url) -> try { dao.titleOf(url) } catch (_: Exception) { null } }
            main.post { for ((t, name) in names) if (t.title.isEmpty() && !name.isNullOrBlank()) t.title = name }
        }
    }

    /** Painting statusBarColor / systemUiVisibility from theme or incognito
     *  code paths resurrected the hidden status bar during fullscreen video. */
    internal fun keepSystemBarsHiddenIfFullscreen() {
        if (!::fullscreenContainer.isInitialized || fullscreenContainer.visibility != View.VISIBLE) return
        try {
            // A theme/incognito repaint may also have re-tinted the bars back to
            // the theme color — repaint BLACK so a peeked bar always matches the
            // navigation bar.
            systemBars.setStatus(android.graphics.Color.BLACK)
            systemBars.setNav(android.graphics.Color.BLACK)
            // Nuclear-option re-asserts (idempotent + cheap): the window- level
            // status-bar hide and the black window background survive any insets
            // churn even when the hide above is defeated by the OEM ROM.
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.statusBars())
            c.hide(WindowInsetsCompat.Type.navigationBars())
            c.hide(WindowInsetsCompat.Type.systemBars())
        } catch (_: Exception) {}
    }

    fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---------------- home & tab switcher ----------------

    private fun setupHome() {
        homeView.onNavigate = { url -> navigate(url) }
        homeView.onOpenInNewTab = { url -> tabs.newTab(url, tabs.current?.incognito == true || Prefs.alwaysIncognito) }
        homeView.onVoice = { voice.startVoiceSearch() }
        homeView.onImageSearch = { voice.openImageSearch(Prefs.engineId) }
        homeView.onAiChat = { openAiChat(Prefs.engineId) }
        homeView.onEngineClick = { showEnginePicker() }
        homeView.onTool = { id -> HomeTools.run(this, id) }
        // «Continue» first offers the page this very tab left for the home screen —
        // it comes back live (same WebView, the film at the same minute).
        homeView.onContinue = { id ->
            tabs.tabs.firstOrNull { it.id == id }?.let { t ->
                if (t.isHome) returnToPageUnderHome(t) else tabs.select(t)
            }
        }
        // the tab's own picture; a page never seen by this browser session falls
        // back to the snapshot of its site
        homeView.continueThumb = { id, cb ->
            val t = tabs.tabs.firstOrNull { it.id == id }
            if (t == null) cb(null) else tabs.previews.load(t) { shot ->
                if (shot != null || t.incognito) cb(shot)
                else SitePreviews.get(t.pageUnderHome ?: t.pageUrlSnapshot, cb)
            }
        }
        homeView.continueProvider = {
            // Back from a tab's first page covers it with the home screen
            // (HOME_BEFORE) — that page was skipped here, so the card jumped to
            // yet another tab each round. The page the home screen of THIS tab
            // covers comes first, whatever the link; then the most recent other
            // tab, a home-covered one included.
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
            // The preview is taken BEFORE select() — leaving a tab refreshes
            // previews, and the card shows exactly this picture
            val shot = if (tab.isHome) tabs.previews.homeShot(tab.incognito) else tab.thumbnail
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
        // Header back arrow — a VISIBLE way out of the tabs screen
        tabSwitcher.onBack = { closeTabSwitcher() }
        // "Close all" is now a SELECTIVE checkbox dialog — ungrouped tabs, every
        // named group, and pinned tabs each get a row; pick what dies and what
        // survives. Pinned rows are unchecked by default.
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
                    // "Undo" brings the whole batch back
                    if (closed > 0) offerReopen(kept, getString(R.string.ts_closed_n, closed))
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        // The bars and the toolbar behind follow the section on screen
        tabSwitcher.onSectionChange = { chrome.applyChrome() }
    }

    /** Logical switcher state — true while open; guards the async close animation. */
    internal var switcherVisible = false

    fun openTabSwitcher() {
        urlPanel.hideUrlBarOverlay()
        switcherVisible = true
        tabs.switcherOpen = true   // Persisted — survives process death
        tabSwitcher.incognitoSection = tabs.current?.incognito == true
        chrome.applyChrome()
        // Only the page on screen can be drawn; the others were captured as they were left
        tabs.current?.let { cur ->
            if (!cur.isHome) tabs.capture(cur)
            else if (homeView.visibility == View.VISIBLE) tabs.previews.captureHome(homeView, cur.incognito)
        }
        tabs.tabs.forEach { tabs.previews.persist(it) }
        // Pop-in (fade + scale). Initial state is set BEFORE the view becomes
        // visible so the first frame is already faded/scaled.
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
        tabs.switcherOpen = false   // Persisted — survives process death
        // Written after the fade — the tap must show the tab at once
        main.postDelayed({ tabs.saveSession() }, 250)
        if (tabSwitcher.visibility == View.VISIBLE) {
            // Fade out, then hide (withEndAction)
            Anim.fadeOut(tabSwitcher, 140) {
                if (!switcherVisible) tabSwitcher.visibility = View.GONE
            }
        } else {
            tabSwitcher.visibility = View.GONE
        }
        chrome.applyChrome()
    }

    // ---------------- engine actions ----------------

    private fun showEnginePicker() {
        val engines = SearchEngines.choices()
        val current = Prefs.engineId
        val names = engines.map { SearchEngines.label(this, it) }.toTypedArray()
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
     * The sheet used to be shown ONLY from the evaluateJavascript callback. On
     * a cold start the home page has no WebView yet, so
     * `webView?.evaluateJavascript` short-circuited on the null-safe call — no
     * exception, no callback, nothing happened. The window now ALWAYS opens;
     * the page text, when there is a page, is folded in as soon as the
     * callback answers (guarded against a double open).
     */
    /**
     * "Apply" on a theme / home background card in the assistant. A new
     * app theme needs the window rebuilt (styles are fixed at creation); the
     * chat, closed by that, opens again on the same conversation. A background
     * alone repaints the home screen in place.
     */
    fun applyStyleFromAi(themeChanged: Boolean) {
        if (themeChanged) {
            // The chat's keyboard must be down first: a window rebuilt while the
            // IME is up is laid out short, and the home background stopped
            // halfway down the screen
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
        // After a theme from an AI card — the chat comes back first, then the
        // activity, the owner of the picture, fades it out too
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

    // Page-load progress + offline notice ----------------

    private var pageProgress: android.widget.ProgressBar? = null

    /**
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
                // The look is chosen per load — the setting and the accent may have
                // changed since the last one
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
            // INTERNET alone only means "this network is supposed to have
            // internet" — a Wi-Fi with no uplink still reports it. VALIDATED
            // is the one that means traffic actually gets through.
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: Throwable) { true }
    }

    /**
     * Slim banner under the omnibox: "No internet connection".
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
            ).apply { setMargins(dp(10), chrome.underBar() + dp(4), dp(10), 0) }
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

    /** Menu: clear current-site data (cookies, storage, cache) with confirmation. */
    /**
     * The fire button. One tap closes every tab and wipes the browsing trail
     * — history, cookies, cache, site storage, form data — then drops you on
     * a fresh home page.
     *
     * WHAT it wipes is now the user's list (Settings → Privacy →
     * Customize button) and the confirmation is a switch, so the button can be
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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        when (requestCode) {
            SITE_PERM_RC -> webPermissions.onAppPermissionResult(granted)
            // The provider-side voice route asks for the microphone on first
            // use — carry on into it instead of making the user tap again
            VOICE_RC -> if (granted) voice.startVoiceSearch()
            CAMERA_AI_RC -> if (granted) files.openAiCamera()
            // The same resume for the AI composer microphone
            AI_VOICE_RC -> {
                val cb = files.pendingAiVoice
                files.pendingAiVoice = null
                if (granted && cb != null) files.startAiVoiceInput(cb)
            }
        }
    }

    /**
     * One-time polite ask for the permissions a browser actually needs — media/storage
     * access for downloads and (on Android 13+) notifications. The "asked_v171" flag
     * is written BEFORE the ask, so this fires exactly once ever and denial is final
     * (and silent). Already-granted entries are filtered out; when the platform
     * auto-satisfies everything, no dialog is shown at all. No rationale UI — the
     * system dialog names the permissions itself.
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

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            AUTH_RC -> {
                // Device credential confirmed → inject the saved login
                if (resultCode == Activity.RESULT_OK) forms.performPendingAutofill()
                else { forms.pendingAutofillTab = null; forms.pendingAutofillCreds = null }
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
                val cb = files.aiVoiceCallback
                files.aiVoiceCallback = null
                if (resultCode == Activity.RESULT_OK) {
                    data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                        ?.firstOrNull()?.let { cb?.invoke(it) }
                }
            }
            AI_ATTACH_RC -> {
                val cb = files.aiAttachCallback
                files.aiAttachCallback = null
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
                    } else if (files.cameraFile?.exists() == true) {
                        results = arrayOf(android.net.Uri.fromFile(files.cameraFile))
                    }
                }
                files.fileCallback?.onReceiveValue(results)
                files.fileCallback = null
            }
        }
    }

    // Media outside the page, tab memory, recovery ----------------

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pip.enterPipIfPlaying()
    }

    /**
     * Android reports a user leave also when the app opens a screen of its own,
     * and the video was floated and sent to PiP on the way to Settings. The
     * browser's own screens are not a leave — they are started as such
     * (FLAG_ACTIVITY_NO_USER_ACTION), so only Home / another app brings the PiP
     * window. Every start path (startActivity, result launchers) ends here.
     */
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        if (intent.component?.packageName == packageName || intent.`package` == packageName) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        }
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        if (inPip) { pip.showPipSurface(); return }
        pip.hidePipSurface()
        // Leaving the system window is one of two things, told apart by the
        // lifecycle as Android documents it. ✕ closed it: the activity stays
        // stopped — the player is closed for good (media paused, the floating
        // player and the media card gone). Expand: the user wants the video —
        // straight back to its page, not to the floating player.
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            floating.closeFloatingPlayer()
        } else {
            floating.expandFloatingPlayer()
        }
    }

    override fun onStop() {
        super.onStop()
        takeStepUnderPanel()
        runAfterLeave()
        // The window is gone: the app was left, or the PiP window was closed.
        // Media stops unless «background playback» keeps the playing tab.
        val keep = pip.mediaKeepAliveTab()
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
        if (pressure && ::tabs.isInitialized && !switcherVisible) tabs.previews.trim(tabs.tabs)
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
        if (tab === floating.floatingTab) floating.detachFloatingUi()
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
        // Born in the background; PopupGuard shows it once its first URL is
        // known not to be an ad (no opener: nothing to judge against)
        val tab = tabs.newTab("about:blank", incognito, select = opener == null)
        if (opener != null) popupGuard.register(tab, opener)
        val wv = tabs.ensureWebView(tab)
        wireWebView(wv, tab)
        return wv
    }

    // Recently closed tabs ----------------

    /**
     * The "Tab closed · Undo" bar after the user closed tabs (Prefs.closedTabUndo).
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

    /** The "Recently closed" panel (laid out like History). */
    fun showRecentlyClosed() = openPanel("recent")

    fun closePopup(webView: WebView) {
        tabs.tabs.firstOrNull { it.webView === webView }?.let { popupGuard.forget(it); tabs.closeTab(it, remember = false) }   // the page closed itself
    }

    // Delayed re-asserts that re-hide the system bars while a fullscreen
    // video plays (removed in exitFullscreen / onDestroy).
    private var fullscreenReassert1: Runnable? = null
    private var fullscreenReassert2: Runnable? = null

    fun enterFullscreen(view: View) {
        // The floated page is laid out in a landscape mini viewport, and
        // YouTube asks for fullscreen the moment it plays there. Shown over
        // the whole browser, that fullscreen was dropped again and the player
        // paused. A fullscreen that can only have come from the floated page
        // stays in the mini window — the same state a float started from
        // fullscreen is in.
        if (floating.hostFullscreenInFloat(view)) return
        fullscreenContainer.removeAllViews()
        fullscreenContainer.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fullscreenContainer.visibility = View.VISIBLE
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enterFullscreenChrome()
        addFullscreenFloatButton()
    }

    /** The immersive / flag / black-paint walls of enterFullscreen,
     *  extracted so expandFloatingVideo can put the SAME walls back up when the
     *  floated fullscreen video returns to the overlay (nothing else changed). */
    internal fun enterFullscreenChrome() {
        // the fullscreen film keeps the screen awake (re-asserted — exitFullscreen
        // clears the flag and expandFloatingVideo comes through here)
        try { window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
        // A fullscreen video now enters true immersive mode — status + navigation
        // bars hide with the swipe-to- reveal behavior, and the display cutout
        // switches to shortEdges so the video isn't clipped by a notch in
        // landscape/portrait fullscreen.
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
        // The insets hide alone can be defeated by OEM ROMs, and a peeking/visible
        // bar can render the WINDOW BACKGROUND (theme color) when statusBarColor
        // writes are ignored. Three more walls:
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
        // The window kept painting the THEME color into statusBarColor
        // (applyChrome) — so whenever the bar was visible (peeked, or
        // resurrected by a late clobber) it showed the theme tint while the nav bar
        // looked properly black. In fullscreen BOTH bars are now painted pure BLACK
        // with white icons — identical appearance, exactly like the navigation bar.
        paintBarsForFullscreen()
        androidx.core.view.ViewCompat.requestApplyInsets(rootView)
        // Page-load / theme / incognito callbacks firing right after the video
        // goes fullscreen re-write statusBarColor & systemUiVisibility and
        // resurrect the status bar one shot (the nav bar survived only because
        // nothing re-painted it). Two delayed re-asserts defeat those clobbers;
        // exitFullscreen and onDestroy remove the runnables so they can never hide
        // the bars AFTER the video ends.
        fullscreenReassert1?.let { main.removeCallbacks(it) }
        fullscreenReassert2?.let { main.removeCallbacks(it) }
        fullscreenReassert1 = Runnable { fullscreenReassert1 = null; keepSystemBarsHiddenIfFullscreen() }
            .also { main.postDelayed(it, 250) }
        fullscreenReassert2 = Runnable { fullscreenReassert2 = null; keepSystemBarsHiddenIfFullscreen() }
            .also { main.postDelayed(it, 1000) }
    }

    /** A compact button over the fullscreen video (top-end, clear of the
     *  cutout) shrinks THIS tab into the draggable mini window. LAST child →
     *  draws above the video; exitFullscreen's removeAllViews drops it
     *  together with the video view. Extracted — expandFloatingVideo re-adds
     *  the button when the film returns to the overlay, so it can be minimized
     *  again. */
    internal fun addFullscreenFloatButton() {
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
                setOnClickListener { floating.floatCurrentTab() }
            }
            fullscreenContainer.addView(floatBtn)
        } catch (_: Exception) {}
    }

    /** While a fullscreen video plays, both system bars are painted
     *  BLACK (like the navigation bar) with white icons — no theme tint can
     *  leak into the peek scrim anymore. */
    private fun paintBarsForFullscreen() {
        try {
            systemBars.setStatus(android.graphics.Color.BLACK)
            systemBars.setNav(android.graphics.Color.BLACK)
        } catch (_: Exception) {}
        // white icons on the black bars (setLight* re-hides the bars too —
        // harmless: we're in fullscreen and WANT them hidden)
        chrome.setLightStatusIcons(false)
        chrome.setLightNavIcons(false)
    }

    // ---- the window under the system bars ----

    fun exitFullscreen() {
        // Cancel any pending bar re-assert FIRST — it would re-hide the
        // bars right after this exit shows them.
        fullscreenReassert1?.let { main.removeCallbacks(it) }
        fullscreenReassert2?.let { main.removeCallbacks(it) }
        fullscreenReassert1 = null
        fullscreenReassert2 = null
        // The SITE ended fullscreen while the video was floated (player finished
        // / its own ✕ / navigation) — the float overlay (its live view already
        // removed by onHideCustomView) must come down with it. The page is in
        // the window under the film — the window stays and shows the page's
        // video, as a float opened from the menu does
        if (floating.floatingVideoMode) {
            floating.floatingVideoMode = false
            val wv = floating.floatingTab?.webView
            if (wv != null && wv.parent === floating.floatingStage) pip.setVideoFocus(wv, true)
            else floating.detachFloatingUi()
        }
        fullscreenContainer.removeAllViews()
        fullscreenContainer.visibility = View.GONE
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Restore the normal window — bars back, default cutout mode, and the
        // light/dark icon scheme the theme had before the video.
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                val lp = window.attributes
                lp.layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                window.attributes = lp
            }
            val c = WindowInsetsControllerCompat(window, window.decorView)
            c.show(WindowInsetsCompat.Type.systemBars())
            // Bars get their REAL colors back — incognito purple pair or the
            // theme background (was: flat !isDarkTheme() which ignored both
            // incognito and the theme's own light-bar attr).
            chrome.paintBars()
            androidx.core.view.ViewCompat.requestApplyInsets(rootView)
            // Bring the window back — clear FLAG_FULLSCREEN and restore the theme
            // window background (black leaked through the window background
            // otherwise, e.g. behind transparent bars after fullscreen).
            try {
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
                val wbg = if (tabs.current?.incognito == true) PrivateColors.SURFACE else run {
                    ThemePalette.color(this, R.attr.zBackground, 0xFFFFFFFF.toInt())
                }
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(wbg))
            } catch (_: Exception) {}
        } catch (_: Exception) {}
    }

    // /1.7.18 floating player ---------------- — a small draggable window
    // floats over the browser while the media keeps playing.
    //
    // (user bug report):
    //  • a fullscreen film dropped out of fullscreen and the mini window showed the
    //    site's page → a fullscreen video now floats AS THE VIDEO: the live
    //    fullscreen view (chromium custom view, site controls included) moves
    //    INTO the mini window — the film stays exactly as it was, nothing
    //    reloads, no page is shown. Chromium keeps its fullscreen state the
    //    whole time; the pending CustomViewCallback is honored on close.
    //  • the floating player was too small → the window grew from
    //    42%×180dp-cap to 56% width (300dp cap), height-capped at 42%.
    //  • expand threw IllegalStateException and left the tab empty
    //    → the floated WebView kept the floating window as parent, so
    //    attachPageView's addView threw IllegalStateException; detach now
    //    releases every child (plus attachPageView is armored).
    //  • expand must return to the film in fullscreen exactly as it was when
    //    minimized → expand moves the live view back into the fullscreen
    //    overlay and re-raises all the immersive walls.
    //  • close by dragging down to a centre ✕ target → dragging shows a
    //    ✕ disc at bottom-center; dropping the window on it closes the player.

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
        /** BackgroundPlay.HOOK — whether this page keeps playing while the
         *  browser is away (then it reads as visible). */
        @JavascriptInterface
        fun keepPlaying(): Boolean = pip.keepPlayingTabId == tab.id

        /** COOKIE_HOOK asks which answer to give (0 off, 1 reject, 2 accept). */
        @JavascriptInterface
        fun cookieMode(): Int = Prefs.cookieBanners

        /** Whether / how JsBridge.YT_ADBLOCK runs in a document of [host]. */
        @JavascriptInterface
        fun ytAdMode(host: String?): Int = AdBlockManager.ytAdMode(host.orEmpty())

        /** What PagePolicy.SCRIPT blocks in a document of [host] (Settings → Site settings). */
        @JavascriptInterface
        fun pagePolicy(host: String?): String = PagePolicy.forHost(host.orEmpty().lowercase())

        /** Filter-list scriptlets for a document of [host], as data for Scriptlets.RUNTIME. */
        @JavascriptInterface
        fun scriptlets(host: String?): String = AdBlockManager.scriptletsJson(host.orEmpty())

        /** The palette PageTheme.HOOK paints [host] in ("" = none). */
        @JavascriptInterface
        fun pageTheme(host: String?): String = PageTheme.config(tabs.appearanceFor(host.orEmpty()))

        /** The page read a blob: URL for a download the user started (downloadBlobViaPage).
         *  [token] proves it is that download: a page cannot save files on its own. */
        @JavascriptInterface
        fun onBlobData(token: String, name: String, mime: String, b64: String) {
            main.post { if (downloads.pageDownloads.remove(token)) downloads.acceptBlobDownload(name, mime, b64) }
        }

        /** The page-side fetch fallback reported (downloadViaPageFetch); [token] as in [onBlobData]. */
        @JavascriptInterface
        fun onFetchData(token: String, url: String, name: String, mime: String, b64: String) {
            main.post { if (downloads.pageDownloads.remove(token)) downloads.acceptFetchData(url, name, mime, b64) }
        }
    }

    /** An event of the browser's page scripts (see [PageChannel]); main thread. */
    private fun onPageEvent(tab: TabManager.Tab, e: PageChannel.Event) {
        when (e) {
            is PageChannel.Event.Media -> {
                // the tab always knows its own media (PiP, background playback, sleeping);
                // only the notification skips private tabs
                tab.mediaPlaying = e.playing
                if (tab === floating.floatingTab) floating.floatPlayBtn?.setImageResource(
                    if (e.playing) R.drawable.ic_player_pause else R.drawable.ic_player_play)
                if (e.videoW > 0 && e.videoH > 0) { tab.videoW = e.videoW; tab.videoH = e.videoH }
                else if (e.playing) { tab.videoW = 0; tab.videoH = 0 }
                if (tab.incognito || Prefs.alwaysIncognito) return
                MediaControls.onState(this, tab.id, e.playing, e.title, e.artist, e.artwork, e.duration, e.position,
                    tab.title, Urls.domainOf(tab.pageUrlSnapshot).ifEmpty { e.host })
            }
            is PageChannel.Event.Painted -> tab.webView?.let { if (heldPageStarted) onPagePainted(it) }
            is PageChannel.Event.BottomColor -> {
                val c = SiteColor.parse(e.css)
                if (c != 0) tab.siteColor = c
                tab.pageTopInset = -1   // the report may come from a new document
                if (tab === tabs.current) chrome.paintBars()
            }
            is PageChannel.Event.ThemeColor -> {
                tab.themeColor = SiteColor.parse(e.css)
                if (tab === tabs.current) chrome.refreshSiteColor(animate = true)
            }
            is PageChannel.Event.Favicon -> {
                // the icon's own address is often a CDN: it is stored for the page's site.
                // Private tabs keep no icons.
                if (!e.url.startsWith("http") || tab.incognito || Prefs.alwaysIncognito) return
                val page = tab.pageUrlSnapshot
                if (!page.startsWith("http") || !FaviconLoader.isLetter(page)) return
                ioScope.launch {
                    if (FaviconLoader.fetchDeclared(page, e.url)) main.post { refreshFavicon(page) }
                }
            }
            is PageChannel.Event.MediaFound -> if (tab === tabs.current) media.onMediaFoundInternal(e.url)
            is PageChannel.Event.EmbedFound -> if (tab === tabs.current) media.onEmbedFoundInternal(e.url)
            is PageChannel.Event.Scroll -> if (tab === tabs.current) pageInnerScroll = e.canUp
            is PageChannel.Event.Translate -> translation.translateChunkInternal(tab, e.json, e.callback)
            is PageChannel.Event.TranslateProgress -> if (tab === tabs.current) translation.translationProgressInternal(e.done, e.total)
            PageChannel.Event.TranslateDone -> if (tab === tabs.current) translation.translationFinished()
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
        // `setCookie(url, "")` removed nothing — real cleanup + reload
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

    // ---------------- quick access ----------------

    /**  a "Translate" item is injected into the TEXT-SELECTION action mode; the
     *  selected text is translated in-app (TranslationApi — no wrapper page, no
     *  navigation away) and shown in a dialog. */
    override fun onActionModeStarted(mode: android.view.ActionMode?) {
        super.onActionModeStarted(mode)
        if (mode == null) return
        try {
            mode.menu.add(0, 9990, 0, R.string.translate_selection)?.apply {
                setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_NEVER)
                setOnMenuItemClickListener {
                    translation.translateSelection()
                    true
                }
            }
        } catch (_: Exception) {}
    }

    // ---------------- panels & settings ----------------

    fun openPanel(panel: String) {
        startActivity(Intent(this, com.zephyr.browser.panels.PanelsActivity::class.java).apply {
            putExtra("panel", panel)
            // Panels opened from an incognito tab are incognito-chromed
            putExtra(com.zephyr.browser.panels.PanelsActivity.EXTRA_INCOGNITO, tabs.current?.incognito == true)
        })
        // Panel slides up over the browser
        @Suppress("DEPRECATION") overridePendingTransition(R.anim.panel_in, R.anim.hold)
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

    fun recreateUi() {
        chrome.applyChrome()
        applyBarLayout()
        updateOmniboxForTab(tabs.current)
        updateTabCounter()
        homeView.reload()
        // Pull-to-refresh may have been (de)activated in Settings
        (tabs.current?.webView?.parent as? SwipeRefreshLayout)?.isEnabled = Prefs.pullToRefresh
    }

    // Night mode by schedule ----------------

    /** Minute ticker (started in onResume, stopped in onPause). */
    private val nightTick: Runnable = object : Runnable {
        override fun run() {
            applyNightSchedule()
            main.postDelayed(this, 60_000)
        }
    }

    /**  entering the night window saves the current day-time theme & page appearance,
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
                styles.applyAppearanceLive()
                recreate()
            } else if (!inWindow && Prefs.nightActive) {
                val restoreTheme = Prefs.nightSavedTheme
                val restoreAppearance = Prefs.nightSavedAppearance
                Prefs.setNightActive(false, 0, 0)
                Prefs.setTheme(restoreTheme)
                Prefs.setPageAppearance(restoreAppearance)
                appliedThemeId = Prefs.themeSnapshot(this)
                styles.applyAppearanceLive()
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

