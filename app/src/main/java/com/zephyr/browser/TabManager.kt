package com.zephyr.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import kotlinx.coroutines.launch
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.zephyr.browser.ui.SelWebView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.ArrayDeque

/** Tab model + LRU-evicting manager. WebView access ONLY from UI thread. */
class TabManager(private val context: Context) {

    companion object {
        // v1.4.2 FIX 5: more live tabs kept in memory (6 → 8) before LRU eviction;
        // evicted tabs are restorable from savedState instead of reloading.
        /** v1.9.22: where the home screen sits in a tab's history next to the page
         *  its WebView still holds (see [Tab.homeLink]). */
        const val HOME_NONE = 0
        /** Home was opened ON TOP of the page (Home button): Back returns to it. */
        const val HOME_AFTER = 1
        /** Home is BEFORE the page (Back left its first page): Forward returns to it. */
        const val HOME_BEFORE = 2
    }

    class Tab(
        val id: Long,
        var startUrl: String,
        var incognito: Boolean = false
    ) {
        var webView: WebView? = null
        @Volatile var pageUrlSnapshot: String = startUrl   // read by Chromium threads for adblock
        var title: String = ""
        var faviconUrl: String? = null
        var scrollY: Int = 0
        var desktop: Boolean = false
        var appearance: Int = -1   // -1 = global default
        var lastUsed: Long = System.currentTimeMillis()
        var thumbnail: Bitmap? = null   // page preview for the tab switcher
        // v1.7.6: tab group name in the switcher ("" = ungrouped); persisted with the session
        var group: String = ""
        // v1.7.7: PINNED tab — first section in the switcher, never LRU-evicted,
        // skipped by "close all" unless explicitly selected in the group-aware dialog
        var pinned: Boolean = false
        // v1.7.7: inline page-translation state (originals are kept page-side)
        var translated: Boolean = false
        var translationTarget: String = ""
        /** v1.9.23: a translation is running (percent in [translateProgress], -1 = starting) */
        var translating: Boolean = false
        var translateProgress: Int = -1
        /** v1.9.23: the user closed the translate bar on this page */
        var translateBarClosed: Boolean = false
        // v1.4.2 FIX 5: WebView session snapshot — saved on LRU eviction, restored on select,
        // so switching back NEVER reloads the page (back/forward history is preserved too).
        var savedState: Bundle? = null
        // True while the tab has never been shown (session restore / evicted backup) and
        // still needs its initial loadUrl when its WebView is (re)created.
        var needsInitialLoad: Boolean = false
        var pendingScrollRestore: Boolean = false
        /** v1.9.17: page background sampled after load — the nav bar takes it (0 = unknown). */
        var siteColor: Int = 0
        /** v1.9.18: preview changed since it was last written to disk */
        var thumbDirty: Boolean = false
        /** v1.9.22: what the page's media last reported (MEDIA_HOOK). The video
         *  size is 0×0 for audio. Drives PiP, background playback and sleeping. */
        var mediaPlaying: Boolean = false
        /** v1.9.22: the color the page declares for the browser chrome (0 = none). */
        var themeColor: Int = 0
        var videoW: Int = 0
        var videoH: Int = 0
        /** v1.9.22: the WebView was rebuilt from savedState. Until its first page
         *  finishes it reads the HTTP cache first (a history navigation, the same as
         *  the Back button), so the page comes back at once instead of reloading. */
        var cacheFirst: Boolean = false
        /** v1.9.22: HOME_NONE / HOME_AFTER / HOME_BEFORE. The home screen is not a
         *  WebView page, so it is kept as one virtual history entry here. */
        var homeLink: Int = HOME_NONE
        /** v1.9.24: a page opened FROM the home screen while the home screen covered
         *  another page of this tab: home is a step between them, as in Chrome.
         *  [homeSlot] is the WebView history index of that opened page (-1 = none),
         *  [homeSlotUrl] the address it was opened with (the slot is gone once that
         *  entry is replaced), [homeSlotBack] whether a page lies before home. */
        var homeSlot: Int = -1
        var homeSlotUrl: String? = null
        var homeSlotBack: Boolean = false
        /** v1.9.22: the live page the home screen covers (null when there is none). */
        val pageUnderHome: String?
            get() = if (!isHome) null else webView?.url?.takeIf { it.startsWith("http") } ?: savedUnder
        /** v1.9.23: the page a home tab covered when the session was saved — only
         *  for the «Продолжить» card; the tab itself reopens on the home screen. */
        var savedUnder: String? = null
        /** v1.9.23: the tab was opened by a link from another app (Prefs.backToApp):
         *  Back from its first page closes it and returns to that app, as in Chrome. */
        var fromApp: Boolean = false
        /** v1.9.27: GM_registerMenuCommand buttons of the scripts on the open page */
        val scriptCommands = ArrayList<com.zephyr.browser.userscripts.GmBridge.Command>()
        /** v1.9.27: this tab's userscript bridge (null in private tabs) */
        var gmBridge: com.zephyr.browser.userscripts.GmBridge? = null
        /** v1.9.23: the panel this tab's page was opened from, and the WebView
         *  history index of that page — Back from it shows the panel again. */
        var returnPanel: String? = null
        var returnPanelIndex: Int = -1
        // v1.4.1 FIX: home state must track the CURRENT url, not the birth url —
        // `startUrl == DEFAULT_HOME` kept every new tab "home" forever, which blanked the
        // omnibox URL text and hid the lock icon even after navigating to a real site.
        val isHome: Boolean get() = pageUrlSnapshot == Urls.DEFAULT_HOME || pageUrlSnapshot.isEmpty() && startUrl == Urls.DEFAULT_HOME
    }

    private val main = Handler(Looper.getMainLooper())

    /** v1.9.22: live WebViews kept before the least recently used one sleeps,
     *  by device memory (it was 8 on every phone: with 12 tabs a tab left a
     *  while ago reloaded). Memory pressure still puts background tabs to sleep
     *  (MainActivity.onTrimMemory → [sleepAllBackground]). */
    private val maxLive: Int = run {
        val mi = android.app.ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.getMemoryInfo(mi)
        val gb = mi.totalMem / (1024L * 1024 * 1024)
        when { gb < 3 -> 4; gb < 5 -> 8; gb < 7 -> 12; else -> 16 }
    }
    val tabs = mutableListOf<Tab>()
    var current: Tab? = null
    var listener: ((Tab?) -> Unit)? = null   // called on tab switch/create/close
    /** v1.9.22: the tab LIST changed but the current tab did not (a background
     *  tab opened or closed). Re-attaching the current page for that made it
     *  flash like a reload. */
    var listChanged: (() -> Unit)? = null
    // v1.7.17: the FLOATING-PLAYER tab (set by MainActivity while its WebView is
    // detached into the floating overlay window). LRU eviction would destroy
    // the playing WebView, killing the video/music
    // mid-playback — the floating tab is protected for as long as it floats.
    var evictProtected: Tab? = null

    // v1.7.7: registry of named groups — groups survive even while EMPTY (created
    // via the «Создать группу» button), persisted with the session
    val groupNames = mutableListOf<String>()
    /** Set while the tab switcher overlay is on screen — persisted so a process
     *  death while browsing the switcher restores the switcher, not the page. */
    var switcherOpen: Boolean = false

    private var seq = System.currentTimeMillis() / 1000

    fun newTab(url: String, incognito: Boolean, select: Boolean = true): Tab {
        val tab = Tab(++seq, url, incognito)
        tab.desktop = Prefs.desktopDefault   // honor the global toggle at birth
        // v1.9.26 (user: «новые вкладки не создаются — счёт встал на 32»): no cap
        // that silently closes the user's tabs. Memory is bounded where it is
        // spent — only [maxLive] tabs keep a WebView, the rest sleep (evictLRU).
        tabs.add(tab)
        if (select) { current = tab; tab.lastUsed = System.currentTimeMillis(); listener?.invoke(tab) }
        else listChanged?.invoke()
        return tab
    }

    fun restoreTab(url: String, incognito: Boolean, savedId: Long = 0): Tab {
        val id = if (savedId > 0) { seq = maxOf(seq, savedId); savedId } else ++seq
        val tab = Tab(id, url, incognito)
        // v1.4.2 FIX 5: restored session tabs load their URL the first time they are shown
        tab.needsInitialLoad = true
        tabs.add(tab)
        return tab
    }

    fun select(tab: Tab) {
        if (current === tab) return
        // capture preview of the tab we are leaving (for the switcher)
        // v1.9.20 (user: «вкладка открывается с паузой ~1 сек»): from the switcher
        // the previews were captured a moment ago when it opened — redrawing a
        // heavy page in software here was most of the delay
        if (!switcherOpen) current?.let { captureThumbnail(it) }
        current = tab
        tab.lastUsed = System.currentTimeMillis()
        ensureWebView(tab)
        listener?.invoke(tab)
    }

    /** [remember]: v1.9.27 — the tab goes to RecentlyClosed (false for tabs the
     *  user never chose to open: an ad popup, the blank start tab). Returns its
     *  entry there, or null. */
    fun closeTab(tab: Tab, selectReplacement: Boolean = true, remember: Boolean = true): RecentlyClosed.Entry? {
        MediaControls.clear(tab.id)   // v1.9.20: its media card goes with it
        val idx = tabs.indexOf(tab)
        val closed = if (!remember) null else RecentlyClosed.record(context, tab, idx, historyOf(tab))
        captureThumbnail(tab)
        deleteThumbnail(tab)   // v1.4.2 FIX 4: no orphaned preview files
        destroy(tab)
        tabs.remove(tab)
        tab.savedState = null
        if (current === tab) {
            // v1.9.22: `current` is set BEFORE the listener runs — the UI reads
            // tabs.current while switching (counter, mode); it used to still see
            // the closed tab (an incognito window showed the normal-tab count).
            // The replacement stays in the SAME mode: closing a normal tab must not
            // drop the user into a private one (or the reverse). The neighbour
            // after the closed position wins, else the one before; another mode
            // only when this one has no tabs left.
            val next = if (selectReplacement && tabs.isNotEmpty()) {
                val same = { t: Tab -> t.incognito == tab.incognito }
                tabs.drop(idx).firstOrNull(same)
                    ?: tabs.take(idx).lastOrNull(same)
                    ?: tabs.getOrNull(idx.coerceAtMost(tabs.size - 1)) ?: tabs.last()
            } else null
            current = next
            if (next != null) {
                ensureWebView(next)
                next.lastUsed = System.currentTimeMillis()
                listener?.invoke(next)
            }
        } else {
            // a background tab was closed: the current page stays attached
            listChanged?.invoke()
        }
        // v1.9.27: the private session ends with its last tab
        if (tab.incognito && tabs.none { it.incognito }) PrivateProfile.clear()
        return closed
    }

    /** v1.9.27: the tab's Back / Forward history, live or as it went to sleep. */
    private fun historyOf(tab: Tab): Bundle? {
        val wv = tab.webView ?: return tab.savedState
        return try { Bundle().also { wv.saveState(it) }.takeIf { !it.isEmpty } } catch (_: Exception) { null }
    }

    /** v1.9.27: brings a closed tab back where it stood, with its history when this
     *  process still has it (a reopened tab is restored as a slept one is). */
    fun reopenClosed(e: RecentlyClosed.Entry, select: Boolean = true): Tab {
        val tab = Tab(++seq, e.url, false)
        tab.title = e.title
        tab.group = e.group
        tab.desktop = e.desktop
        tab.savedState = e.state
        tab.needsInitialLoad = true
        tabs.add(if (e.index in 0..tabs.size) e.index else tabs.size, tab)
        if (select) { current = tab; tab.lastUsed = System.currentTimeMillis(); listener?.invoke(tab) }
        else listChanged?.invoke()
        return tab
    }

    fun regularTabs(): List<Tab> = tabs.filter { !it.incognito }
    fun privateTabs(): List<Tab> = tabs.filter { it.incognito }

    /** v1.7.7: every group that exists (registry + any tab still carrying the name). */
    fun allGroups(): List<String> =
        (groupNames + tabs.map { it.group }).filter { it.isNotEmpty() }.distinct().sorted()

    /** v1.7.7: creates a named group (visible even while empty) — returns false on dupes.
     *  v1.7.8 (user: «группы-папки с иконками и цветами — выбор эмодзи/цвета»):
     *  every group carries an EMOJI + COLOR badge. */
    class GroupMeta(val emoji: String, val color: Int)

    /** name → emoji + color (v1.7.8); survives restarts via the session JSON. */
    val groupMeta = HashMap<String, GroupMeta>()

    fun createGroup(name: String, emoji: String = "📁", color: Int = 0xFF10B981.toInt()): Boolean {
        val n = name.trim().take(32)
        if (n.isEmpty() || groupNames.contains(n)) return false
        groupNames.add(n)
        groupMeta[n] = GroupMeta(emoji, color)
        return true
    }

    fun renameGroup(old: String, new: String): Boolean {
        val n = new.trim().take(32)
        if (n.isEmpty() || n == old) return false
        if (groupNames.contains(n)) return false
        if (groupNames.remove(old)) groupNames.add(n)
        groupMeta.remove(old)?.let { groupMeta[n] = it }
        for (t in tabs) if (t.group == old) t.group = n
        return true
    }

    /** v1.7.8: change just the badge of an existing group. */
    fun setGroupMeta(name: String, emoji: String, color: Int) {
        if (!groupNames.contains(name) && tabs.none { it.group == name }) return
        groupMeta[name] = GroupMeta(emoji, color)
    }

    /** Removes the group REGISTRY entry; tabs keep the name only if [closeTabs] is false. */
    fun deleteGroup(name: String, closeTabs: Boolean) {
        groupNames.remove(name)
        groupMeta.remove(name)
        if (closeTabs) {
            tabs.toList().filter { it.group == name }.forEach { closeTab(it, selectReplacement = false) }
        } else {
            tabs.filter { it.group == name }.forEach { it.group = "" }
        }
    }

    fun ensureWebView(tab: Tab): WebView {
        tab.webView?.let { return it }
        val wv = createWebView(tab)
        tab.webView = wv
        // v1.4.2 FIX 5/6: bring an evicted/restored tab back WITHOUT a reload —
        // 1) restore the saved WebView state (back/forward list + current entry);
        // 2) only as a LAST resort load the URL (first show of a restored session tab).
        val st = tab.savedState
        var restored = false
        if (st != null) {
            try { wv.restoreState(st); restored = true } catch (_: Exception) {}
            tab.savedState = null
        }
        if (!restored && tab.needsInitialLoad) {
            val url = tab.pageUrlSnapshot.ifEmpty { tab.startUrl }
            if (url.isNotEmpty() && url != Urls.DEFAULT_HOME) wv.loadUrl(url)
        }
        if (restored) {
            tab.pendingScrollRestore = true
            if (Prefs.instantBack) {
                wv.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
                tab.cacheFirst = true
            }
        }
        tab.needsInitialLoad = false
        evictLRU()
        return wv
    }

    /** one notice per run when this WebView cannot isolate private tabs */
    private var privateWarned = false

    private fun createWebView(tab: Tab): WebView {
        // v1.7.15: SelWebView — text-selection ActionMode with the extra actions
        // (Перевести / Найти / Поделиться / Вслух). The context TabManager holds
        // IS the MainActivity that constructed it; the safe cast keeps every
        // other caller shape working. Everything below still treats it as a
        // plain WebView (it is one).
        val wv = SelWebView(context) { action, text ->
            (context as? MainActivity)?.onSelectionAction(action, text)
        }
        // v1.9.27: a private tab gets its own cookies / site data / cache (PrivateProfile)
        // — set before anything else touches the WebView
        if (tab.incognito && !PrivateProfile.attach(wv) && !privateWarned) {
            privateWarned = true
            android.widget.Toast.makeText(context, R.string.private_not_isolated, android.widget.Toast.LENGTH_LONG).show()
        }
        wv.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        val s: WebSettings = wv.settings
        s.javaScriptCanOpenWindowsAutomatically = false
        s.setSupportMultipleWindows(true)
        s.mediaPlaybackRequiresUserGesture = true
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.setSupportZoom(true)
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = true
        // User-Agent: DEFAULT (system WebView mobile UA) unless desktop/custom explicitly set.
        // v1.3.2 bug: unconditional desktopUA() made Google serve PC pages with the toggle OFF.
        s.userAgentString = uaFor(tab)
        applyBrowserIdentity(s, tab.desktop || Prefs.uaMode == 2)
        // v1.9.16: many "supported browser" checks test `window.chrome`, which every
        // Chromium browser exposes but a bare WebView does not — provide the basic
        // object at document start (only when the page has none).
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(wv, CHROME_SHIM, setOf("*"))
                // v1.9.20: play/pause reports for the media notification (all frames)
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(wv, MEDIA_HOOK, setOf("*"))
                // v1.9.22: cookie banners answered (mode read per page, see CookieBanners.kt)
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(wv, COOKIE_HOOK, setOf("*"))
                // v1.9.22: the site's theme-color for the toolbar (SiteColor.kt)
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(wv, SiteColor.HOOK, setOf("*"))
                // v1.9.24: the page's bottom color for the navigation bar (NavColor.kt)
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(wv, NavColor.HOOK, setOf("*"))
                // v1.9.24: page looks by palette (PageTheme.kt) — before the first paint
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(wv, PageTheme.HOOK, setOf("*"))
                // v1.9.26: the playing tab stays «visible» while the browser is away (BackgroundPlay.kt)
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(wv, BackgroundPlay.HOOK, setOf("*"))
                // v1.9.27: files a page builds in JS stay readable for the download (Scripts.BLOB_KEEP)
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(wv, Scripts.BLOB_KEEP, setOf("*"))
                // v1.9.27: the userscript bridge pinned before any page script (GmBridge.BOOT);
                // private tabs run no userscripts and get no bridge
                if (!tab.incognito) androidx.webkit.WebViewCompat.addDocumentStartJavaScript(wv,
                    com.zephyr.browser.userscripts.GmBridge.BOOT, setOf("*"))
                // v1.9.26: the YouTube ad blocker before the player's first line (JsBridge.YT_ADBLOCK)
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(wv, Scripts.YT_ADBLOCK,
                    setOf("https://youtube.com", "https://*.youtube.com"))
            }
        } catch (_: Throwable) {}
        // v1.9.22: back/forward cache — Back and Forward show the page exactly
        // as it was left (scroll, playing video, typed text), no reload.
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.BACK_FORWARD_CACHE)) {
                WebSettingsCompat.setBackForwardCacheEnabled(s, Prefs.instantBack)
            }
        } catch (_: Throwable) {}
        applySettingsFor(wv, tab)
        return wv
    }

    fun applySettingsFor(wv: WebView, tab: Tab) {
        val s = wv.settings
        val host = Urls.domainOf(tab.pageUrlSnapshot.ifEmpty { tab.startUrl })
        val ds = runBlockingDomain(host)
        // v1.7.5: PER-SITE page appearance (user: «взял сепию на википедии — на ютубе
        // она тоже сепия, вернуть не получалось»). domain_settings.appearance wins,
        // no override → the global pref. "System/Light" now really resets (the old
        // menu picker injected an EMPTY script for them, so the sepia style tag
        // stayed in the DOM forever — that was the leak).
        tab.appearance = ds?.appearance ?: -1
        val eff = effectiveAppearance(tab)
        // v1.9.24: dark looks are PageTheme palettes now — WebView's own darkening
        // stacked on top of them (and on the old invert filter) undid each other
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, false)
            }
        } catch (_: Exception) {}
        wv.setBackgroundColor(PageTheme.baseColor(eff, tab.incognito))
        val js = ds?.javaScript ?: Prefs.jsEnabled
        val images = ds?.images ?: Prefs.imagesEnabled
        val popups = ds?.popups ?: Prefs.popupsEnabled
        // per-domain desktop override (site settings)
        if (ds?.desktop == true && !tab.desktop) {
            tab.desktop = true
            s.userAgentString = desktopUA()
        }
        s.javaScriptEnabled = js
        s.loadsImagesAutomatically = images
        s.blockNetworkImage = !images
        s.javaScriptCanOpenWindowsAutomatically = popups
        s.setSupportMultipleWindows(true)
        try {
            CookieManager.getInstance().setAcceptCookie(Prefs.cookiesEnabled)
            PrivateProfile.setAcceptCookie(Prefs.cookiesEnabled)
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, Prefs.thirdPartyCookies)
        } catch (_: Exception) {}
    }

    // v1.9.16 (user: «сайт не поддерживает наш браузер» — Clerk/Turnstile sign-up
    // said "Please try again from a supported browser"): the stock WebView UA carries
    // "; wv" + "Version/4.0", Client Hints advertise the "Android WebView" brand and
    // every request has X-Requested-With: <package>. Bot-protection treats that as an
    // embedded in-app view. We now present as a regular Chromium browser using the
    // REAL engine version (reduced UA format, exactly like Chrome for Android).
    private val engineVersion: String get() = UserAgents.engineVersion(context)
    private val engineMajor: String get() = UserAgents.engineMajor(context)

    private val CHROME_SHIM = """
        (function(){try{
          if(typeof window.chrome==='undefined'){
            var c={app:{isInstalled:false,
                InstallState:{DISABLED:'disabled',INSTALLED:'installed',NOT_INSTALLED:'not_installed'},
                RunningState:{CANNOT_RUN:'cannot_run',READY_TO_RUN:'ready_to_run',RUNNING:'running'},
                getDetails:function(){return null;},getIsInstalled:function(){return false;}},
              runtime:{},
              csi:function(){return {startE:Date.now(),onloadT:Date.now(),pageT:0,tran:15};},
              loadTimes:function(){return {requestTime:Date.now()/1000,startLoadTime:Date.now()/1000,
                commitLoadTime:Date.now()/1000,finishDocumentLoadTime:0,finishLoadTime:0,
                firstPaintTime:0,navigationType:'Other',wasFetchedViaSpdy:true,
                wasNpnNegotiated:true,npnNegotiatedProtocol:'h2',connectionInfo:'h2'};}};
            Object.defineProperty(window,'chrome',{value:c,writable:true,configurable:true,enumerable:true});
          }
        }catch(e){}})();
    """.trimIndent()

    fun desktopUA(): String = UserAgents.desktop(context)

    fun mobileUA(): String = UserAgents.mobile(context)

    /** Resolve the UA for a tab: explicit desktop > UA-mode pref (custom/mobile/desktop/system). */
    fun uaFor(tab: Tab): String? = when {
        tab.desktop -> desktopUA()
        Prefs.uaMode == 1 -> mobileUA()
        Prefs.uaMode == 2 -> desktopUA()
        Prefs.uaMode == 3 -> Prefs.customUa.ifEmpty { null }
        else -> mobileUA()   // v1.9.16: clean browser UA instead of the raw WebView one
    }

    /** Client Hints + X-Requested-With hardening (no-ops on WebViews without the features). */
    fun applyBrowserIdentity(s: WebSettings, desktop: Boolean) {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, emptySet())
            }
        } catch (_: Throwable) {}
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                fun bv(brand: String, major: String, full: String) =
                    androidx.webkit.UserAgentMetadata.BrandVersion.Builder()
                        .setBrand(brand).setMajorVersion(major).setFullVersion(full).build()
                val meta = androidx.webkit.UserAgentMetadata.Builder()
                    .setBrandVersionList(listOf(
                        bv("Chromium", engineMajor, engineVersion),
                        bv("Not_A Brand", "24", "24.0.0.0")
                    ))
                    .setFullVersion(engineVersion)
                    .setPlatform(if (desktop) "Linux" else "Android")
                    .setPlatformVersion(if (desktop) "" else android.os.Build.VERSION.RELEASE)
                    .setModel("")
                    .setMobile(!desktop)
                    .build()
                WebSettingsCompat.setUserAgentMetadata(s, meta)
            }
        } catch (_: Throwable) {}
    }

    fun setDesktopMode(tab: Tab, on: Boolean) {
        tab.desktop = on
        val wv = tab.webView ?: return
        // uaFor respects the fresh tab.desktop value
        wv.settings.userAgentString = uaFor(tab)
        applyBrowserIdentity(wv.settings, on)
    }

    /** Capture a scaled page preview of the tab's WebView (called on switch/close/pause). */
    fun captureThumbnail(tab: Tab) {
        val wv = tab.webView ?: return
        if (tab.isHome) { tab.thumbnail = null; return }
        // v1.9.18 (user: «на главном было превью фильма, потом пропало — я включал
        // плавающий плеер»): the floated WebView is a 16:9 mini window, and once it
        // is closed it hangs detached — both drew an empty frame that REPLACED the
        // good preview. The floating tab is skipped, and a blank capture (a single
        // flat color: detached view, video surface) never overwrites a real one.
        if (tab === evictProtected) return
        try {
            if (wv.width <= 0 || wv.height <= 0) return
            val w = 480
            val h = (wv.height * (w.toFloat() / wv.width)).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.scale(w.toFloat() / wv.width, h.toFloat() / wv.height)
            wv.draw(canvas)
            if (isBlank(bmp) && tab.thumbnail?.isRecycled == false) { bmp.recycle(); return }
            // v1.9.18: the old preview is NOT recycled — the home card, a switcher
            // card or a pending disk write may still hold it (crash: «recycled
            // bitmap»; lost previews). The GC frees it once nobody does.
            tab.thumbnail = bmp
            tab.thumbDirty = true
        } catch (_: Exception) {}
    }

    /** true when a capture is one flat color (nothing real was drawn). */
    private fun isBlank(b: Bitmap): Boolean {
        val first = b.getPixel(0, 0)
        val stepX = (b.width / 9).coerceAtLeast(1)
        val stepY = (b.height / 13).coerceAtLeast(1)
        var y = stepY / 2
        while (y < b.height) {
            var x = stepX / 2
            while (x < b.width) {
                val p = b.getPixel(x, y)
                if (kotlin.math.abs(((p shr 16) and 0xFF) - ((first shr 16) and 0xFF)) > 10 ||
                    kotlin.math.abs(((p shr 8) and 0xFF) - ((first shr 8) and 0xFF)) > 10 ||
                    kotlin.math.abs((p and 0xFF) - (first and 0xFF)) > 10) return false
                x += stepX
            }
            y += stepY
        }
        return true
    }

    /**
     * v1.5.0 FIX 3: capture the HOME screen (no WebView there) as the tab preview.
     * captureThumbnail() keeps returning null for home tabs — this sibling method is
     * called by MainActivity.openTabSwitcher() for the CURRENT home tab so its card
     * shows a real screenshot instead of the branded home mock.
     * UI thread only (draws a live view).
     */
    /** v1.9.22 (user: «превью домашней то фон, то макет — выбери одно»): every
     *  home tab looks the same, so they share ONE picture of the home screen.
     *  It is taken whenever the switcher opens over the home screen, kept on
     *  disk, and loaded at start; until the very first capture the cards use
     *  the branded mock. Home tabs never keep a preview of their own. */
    var homePreview: Bitmap? = null
        private set
    /** The incognito home screen looks different (purple), so it has its own
     *  picture — kept in memory only, never written to disk. */
    var homePreviewIncognito: Bitmap? = null
        private set

    fun homePreviewFor(incognito: Boolean): Bitmap? =
        if (incognito) homePreviewIncognito else homePreview
    private fun homePreviewFile() = File(context.filesDir, "home_preview.jpg")

    fun captureHomePreview(view: android.view.View, incognito: Boolean) {
        try {
            if (view.width <= 0 || view.height <= 0) return
            val w = 480
            val h = (view.height * (w.toFloat() / view.width)).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.scale(w.toFloat() / view.width, h.toFloat() / view.height)
            view.draw(canvas)
            if (incognito) { homePreviewIncognito = bmp; return }
            homePreview = bmp
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                try { homePreviewFile().outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) } } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    fun loadHomePreview() {
        if (homePreview != null) return
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            val b = try { homePreviewFile().takeIf { it.exists() }?.let { android.graphics.BitmapFactory.decodeFile(it.absolutePath) } } catch (_: Exception) { null }
            if (b != null) main.post { if (homePreview == null) homePreview = b }
        }
    }

    /** Freshen previews of every LIVE tab (called when the switcher opens). */
    fun captureAllThumbnails() {
        for (t in tabs) {
            if (t.webView != null) captureThumbnail(t)
        }
    }

    // ---------------- v1.4.2 FIX 4: thumbnails persisted to filesDir/thumbs/<tabId>.png ----------------
    // Survive LRU eviction AND app restarts (tab ids are saved with the session).

    private fun thumbsDir(): File = File(context.filesDir, "thumbs").apply { mkdirs() }
    private fun thumbFile(id: Long): File = File(thumbsDir(), "$id.png")
    private fun thumbUrlFile(id: Long): File = File(thumbsDir(), "$id.url")

    /** Async write of the tab's in-memory preview to disk (fire-and-forget).
     *  v1.5.1 PRIVACY FIX: incognito previews are NEVER written to disk —
     *  the private section shows a blurred teaser instead of a real screenshot. */
    fun persistThumbnail(tab: Tab) {
        val bmp = tab.thumbnail ?: return
        val f = thumbFile(tab.id)
        if (tab.incognito) {
            // also sweep any stale file left by earlier versions
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                try { if (f.exists()) f.delete() } catch (_: Exception) {}
            }
            return
        }
        // v1.7.5: the URL is written next to the image — loadPersistedThumbnail only
        // trusts a file whose recorded URL matches (stale previews from a re-used
        // tab id could otherwise put ANOTHER site's screenshot on a fresh tab card).
        val url = tab.pageUrlSnapshot.ifEmpty { tab.startUrl }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
                thumbUrlFile(tab.id).writeText(url)
                tab.thumbDirty = false
            } catch (_: Exception) { f.delete() }
        }
    }

    /** Async load of a persisted preview — cb on the MAIN thread (null if none).
     *  v1.5.1: incognito tabs never have persisted previews. */
    fun loadPersistedThumbnail(tab: Tab, cb: (Bitmap?) -> Unit) {
        if (tab.thumbnail != null) { cb(tab.thumbnail); return }
        if (tab.incognito) { cb(null); return }
        val f = thumbFile(tab.id)
        val expectedUrl = tab.pageUrlSnapshot.ifEmpty { tab.startUrl }
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            var bmp: Bitmap? = null
            try {
                if (f.exists()) {
                    // v1.7.5: sidecar URL check — a preview from a DIFFERENT page
                    // (e.g. an old id collision) is discarded instead of shown.
                    val uf = thumbUrlFile(tab.id)
                    val ok = if (uf.exists()) {
                        try { Urls.domainOf(uf.readText()) == Urls.domainOf(expectedUrl) } catch (_: Exception) { false }
                    } else {
                        // pre-1.7.5 file without a sidecar: only trusted for NON-home
                        // tabs — a fresh home tab must never inherit an old screenshot.
                        expectedUrl != Urls.DEFAULT_HOME
                    }
                    // v1.9.22: 16-bit — half the memory; a card-sized preview shows no difference
                    if (ok) bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath,
                        android.graphics.BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
                }
            } catch (_: Exception) {}
            val result = bmp
            main.post {
                // v1.9.20: keep the decoded preview — every switcher rebuild (closing a
                // tab rebuilds the grid) showed placeholders, then the images: flicker
                if (result != null && tab.thumbnail == null && !tab.incognito) tab.thumbnail = result
                cb(result)
            }
        }
    }

    /** v1.9.22: decodes the saved previews of the session ahead of time (after the
     *  start has settled), so the first opening of the tab switcher shows every
     *  card with its picture at once instead of filling them in one by one. */
    fun prewarmThumbnails() {
        for (t in tabs.toList()) {
            if (t.thumbnail == null && !t.isHome && !t.incognito) loadPersistedThumbnail(t) { }
        }
    }

    private fun deleteThumbnail(tab: Tab) {
        val f = thumbFile(tab.id)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try { if (f.exists()) f.delete() } catch (_: Exception) {}
        }
    }

    /** Delete preview files that belong to no live tab (startup sweep). */
    fun sweepOrphanThumbnails() {
        val dir = File(context.filesDir, "thumbs")
        if (!dir.isDirectory) return
        val liveIds = tabs.map { it.id }.toHashSet()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try { dir.listFiles()?.forEach { f ->
                val n = f.name.substringBefore('.').toLongOrNull()
                if (n == null || n !in liveIds) f.delete()
            } } catch (_: Exception) {}
        }
    }

    fun effectiveAppearance(tab: Tab): Int = if (tab.appearance >= 0) tab.appearance else Prefs.pageAppearance

    /** v1.9.24: the look of [host] — its own setting, else the global one (any thread). */
    fun appearanceFor(host: String): Int = runBlockingDomain(host)?.appearance ?: Prefs.pageAppearance

    /** v1.9.22: called for every finished main-frame load of [view]. */
    fun onPageFinished(view: WebView) {
        val tab = tabs.firstOrNull { it.webView === view } ?: return
        if (tab.cacheFirst) {
            tab.cacheFirst = false
            view.settings.cacheMode = WebSettings.LOAD_DEFAULT
        }
    }

    /** Can [tab] give its WebView back right now? Never the page on screen, a
     *  pinned tab, the floating player or a tab that is playing media. */
    private fun canSleep(tab: Tab): Boolean =
        tab.webView != null && tab !== current && !tab.pinned &&
            tab !== evictProtected && !tab.mediaPlaying

    /**
     * Free [tab]'s WebView and keep everything needed to bring it back as it
     * was: preview, scroll offset and the WebView state (back/forward list).
     * Selecting it again goes through [ensureWebView], which restores the
     * state. This is the one way a tab gives its memory back: LRU overflow,
     * idle sleep, system memory pressure and a dead renderer all use it.
     */
    fun sleep(tab: Tab) {
        val wv = tab.webView ?: return
        tab.scrollY = wv.scrollY
        captureThumbnail(tab)
        persistThumbnail(tab)   // v1.4.2 FIX 4: preview survives eviction
        // v1.4.2 FIX 5: snapshot WebView state BEFORE destroying it — selecting the
        // tab again restores the session (history kept).
        try {
            val b = Bundle()
            wv.saveState(b)
            if (!b.isEmpty) tab.savedState = b
        } catch (_: Exception) {}
        tab.needsInitialLoad = true   // backup path if restoreState fails
        tab.mediaPlaying = false
        destroy(tab)
    }

    /** v1.9.22: tabs not used for [idleMs] give their memory back. */
    fun sleepIdle(idleMs: Long): Int {
        val now = System.currentTimeMillis()
        val victims = tabs.filter { canSleep(it) && now - it.lastUsed >= idleMs }
        victims.forEach { sleep(it) }
        return victims.size
    }

    /** v1.9.22: the system is short of memory: every tab that may sleep does. */
    fun sleepAllBackground(): Int {
        val victims = tabs.filter { canSleep(it) }
        victims.forEach { sleep(it) }
        return victims.size
    }

    private fun evictLRU() {
        val live = tabs.filter { it.webView != null }.sortedByDescending { it.lastUsed }
        if (live.size <= maxLive) return
        for (victim in live.drop(maxLive)) if (canSleep(victim)) sleep(victim)
    }

    private fun destroy(tab: Tab) {
        val wv = tab.webView ?: return
        try {
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.onPause()
            wv.clearHistory()
            wv.destroy()
        } catch (_: Exception) {}
        tab.webView = null
    }

    fun destroyAll() {
        MediaControls.clear()
        tabs.toList().forEach {
            deleteThumbnail(it)
            destroy(it)
        }
        tabs.clear()
        current = null
    }

    // domain settings cache (host -> settings); refreshed by MainActivity on changes
    @Volatile private var domainCache = mapOf<String, com.zephyr.browser.db.DomainSettingsEntity?>()
    private val domainPending = ArrayDeque<String>()

    fun refreshDomainSettingsAsync() {
        val ctx = context.applicationContext
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                val map = HashMap<String, com.zephyr.browser.db.DomainSettingsEntity?>()
                for (d in ctx.db.domainSettingsDao().allOnce()) map[d.domain] = d
                domainCache = map
            } catch (_: Exception) {}
        }
    }

    private fun runBlockingDomain(host: String): com.zephyr.browser.db.DomainSettingsEntity? {
        if (host.isEmpty()) return null
        domainCache[host]?.let { return it }
        // best suffix match
        for ((d, v) in domainCache) {
            if (host.endsWith(".$d")) return v
        }
        return null
    }

    fun domainSettingFor(host: String): com.zephyr.browser.db.DomainSettingsEntity? = runBlockingDomain(host)

    // ---------------- session persistence ----------------
    // v1.7.7 FIX (user: «свернул браузер на экране вкладок — вернулся на главную»):
    // the OLD save went through DataStore's ASYNC editor — a process kill right after
    // onPause could land BEFORE the write, wiping the whole session (fresh start = home).
    // The session is now ALSO written to a plain file SYNCHRONOUSLY (few KB, sub-ms),
    // and it carries the CURRENT tab id + the switcher-open flag + pinned flags + the
    // group registry, so a kill anywhere restores the exact state (page or switcher).

    private fun sessionFile(): File = File(context.filesDir, "session.json")

    fun saveSession() {
        try {
            val arr = JSONArray()
            // v1.9.27: private tabs are never written to disk — they end with the
            // process (their profile is wiped at the next start anyway)
            for (t in tabs) {
                if (t.incognito) continue
                arr.put(JSONObject().apply {
                    put("id", t.id)   // v1.4.2 FIX 4: stable ids → persisted thumbnails match after restart
                    // v1.9.23 (user: «нажал домой, закрыл браузер — открывается
                    // гугл, а не домашняя»): the tab is saved as what it SHOWS; the
                    // page under the home screen goes in its own field, for the
                    // «Продолжить» card only
                    put("url", t.pageUrlSnapshot.ifEmpty { t.startUrl })
                    t.pageUnderHome?.let { put("under", it) }
                    put("lu", t.lastUsed)   // v1.9.23: «Продолжить» = the most recent tab, also after a restart
                    put("incognito", t.incognito)
                    put("desktop", t.desktop)
                    if (t.group.isNotEmpty()) put("g", t.group)   // v1.7.6: tab groups
                    if (t.pinned) put("p", true)   // v1.7.7: pinned tabs
                    // position memory: where the user stopped reading (live WebView first, else last known)
                    val sy = try { t.webView?.scrollY ?: t.scrollY } catch (_: Exception) { t.scrollY }
                    if (sy > 0) put("sy", sy)
                })
            }
            val root = JSONObject().apply {
                put("tabs", arr)
                current?.takeIf { !it.incognito }?.let { put("cur", it.id) }   // v1.7.7: WHICH tab was open
                put("sw", switcherOpen)              // v1.7.7: switcher on screen?
                val gs = JSONArray()
                for (g in groupNames) gs.put(g)
                put("groups", gs)                    // v1.7.7: empty-group registry
                // v1.7.8: emoji+color badges: {name: [emoji, colorInt]}
                if (groupMeta.isNotEmpty()) {
                    val gm = JSONObject()
                    for ((name, meta) in groupMeta) {
                        val pair = JSONArray()
                        pair.put(meta.emoji); pair.put(meta.color)
                        gm.put(name, pair)
                    }
                    put("gm", gm)
                }
            }
            val json = root.toString()
            android.util.Log.i("ZSession", "save tabs=${arr.length()}")
            Prefs.setSaveTabs(json)   // legacy copy (DataStore) kept for downgrade safety
            try {
                val f = sessionFile()
                val tmp = File(f.absolutePath + ".tmp")
                tmp.writeText(json)          // atomic-ish: write temp, then rename
                if (!tmp.renameTo(f)) { f.writeText(json); tmp.delete() }
            } catch (_: Exception) {}
        } catch (_: Exception) {}
    }

    /** v1.7.7: id of the tab that should be selected after a restore (0 = first non-private). */
    var restoreCurrentId: Long = 0
    /** v1.7.7: whether the switcher overlay was on screen when the session was saved. */
    var restoreSwitcherOpen: Boolean = false

    /** v1.9.27 (user: «закрыл инкогнито — открылась первая вкладка, википедия»):
     *  the tab to show after a restore — the saved current one, else the normal tab
     *  used LAST (not the first in the list), else whatever there is. */
    fun restoreSelection(restored: List<Tab>): Tab =
        restored.firstOrNull { it.id == restoreCurrentId && !it.incognito }
            ?: restored.filter { !it.incognito }.maxByOrNull { it.lastUsed }
            ?: restored.first()

    /** [force]: restore even when «restore tabs» is off (crash recovery). */
    fun restoreSession(force: Boolean = false): List<Tab> {
        android.util.Log.i("ZSession", "restore flag=${Prefs.restoreTabs} file=${sessionFile().exists()} len=${try { sessionFile().length() } catch (_: Exception) { -1 }}")
        if (!Prefs.restoreTabs && !force) return emptyList()
        var json = ""
        try {
            val f = sessionFile()
            if (f.exists()) json = f.readText()
        } catch (_: Exception) {}
        if (json.isEmpty()) json = Prefs.saveTabs   // pre-1.7.7 sessions (bare array)
        if (json.isEmpty()) return emptyList()
        return try {
            val (arr, root) = if (json.trimStart().startsWith("[")) {
                JSONArray(json) to null
            } else {
                val r = JSONObject(json)
                // FIX: JSONArray(JSONArray) throws "Not a primitive array" on new
                // Android → every restore failed and all tabs were lost.
                (r.optJSONArray("tabs") ?: return emptyList()) to r
            }
            val restored = mutableListOf<Tab>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val t = restoreTab(o.optString("url"), o.optBoolean("incognito"), o.optLong("id", 0))
                t.desktop = o.optBoolean("desktop", Prefs.desktopDefault)
                t.group = o.optString("g", "")   // v1.7.6: tab groups survive restarts
                t.pinned = o.optBoolean("p", false)   // v1.7.7: pinned tabs survive restarts
                t.scrollY = o.optInt("sy", 0)
                t.pendingScrollRestore = t.scrollY > 0
                t.lastUsed = o.optLong("lu", t.lastUsed)
                t.savedUnder = o.optString("under").takeIf { it.startsWith("http") }
                restored.add(t)
            }
            if (root != null) {
                restoreCurrentId = root.optLong("cur", 0)
                restoreSwitcherOpen = root.optBoolean("sw", false)
                val gs = root.optJSONArray("groups")
                if (gs != null) for (i in 0 until gs.length()) {
                    val g = gs.optString(i)
                    if (g.isNotEmpty() && !groupNames.contains(g)) groupNames.add(g)
                }
                // v1.7.8: group badges
                val gm = root.optJSONObject("gm")
                if (gm != null) {
                    for (key in gm.keys()) {
                        val pair = gm.optJSONArray(key) ?: continue
                        if (pair.length() >= 2) groupMeta[key] = GroupMeta(
                            pair.optString(0, "📁"), pair.optLong(1, 0xFF10B981.toInt().toLong()).toInt())
                    }
                }
            }
            android.util.Log.i("ZSession", "restored ${restored.size} cur=$restoreCurrentId")
            restored
        } catch (e: Exception) { android.util.Log.w("ZSession", "restore failed", e); emptyList() }
    }
}
