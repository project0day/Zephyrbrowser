package com.zephyr.browser.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.zephyr.browser.FaviconLoader
import com.zephyr.browser.DownloadEngine
import com.zephyr.browser.HomeStyle
import com.zephyr.browser.HomeTools
import com.zephyr.browser.HomeToolsEditor
import com.zephyr.browser.Prefs
import com.zephyr.browser.R
import com.zephyr.browser.SearchEngines
import com.zephyr.browser.Urls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Home page: search bar (engine/voice/image/AI), quick access grid, recents & bookmarks card grids.
 * Background (color or wallpaper photo) is a dedicated NON-INTERACTIVE layer BEHIND content — it
 * never intercepts touches and never covers UI elements. The recents/bookmarks feed direction is
 * customizable (Settings → Home screen): Prefs.homeFeedMode 0 = horizontal swipe rows (default),
 * 1 = vertical grid of wide list-style cards with a "see all" footer that opens the full
 * history/bookmarks panel. The WHOLE home layout is customizable (Settings → Home screen →
 * Home page) — Prefs.homeVariant: 0 standard (default), 1 minimal (search only), 2 large
 * live clock, 3 large sites grid, 4 custom page — the user's own HTML file (e.g.
 * file:///storage/emulated/0/index.html) or URL rendered in an embedded WebView. The Quick access
 * / Recent / Bookmarks toggles now apply to the clock (2) and sites-grid (3) variants too; variant
 * 1 stays search-only BY DESIGN (the clean look IS the variant).
 */
class HomePageView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var onNavigate: (String) -> Unit = {}
    /** A card's long-press menu → «Open in new tab». */
    var onOpenInNewTab: (String) -> Unit = {}
    var onVoice: () -> Unit = {}
    var onImageSearch: () -> Unit = {}
    var onAiChat: () -> Unit = {}
    var onEngineClick: () -> Unit = {}

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main)

    // background layer (non-interactive)
    private var bgLayer: ImageView = ImageView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        scaleType = ImageView.ScaleType.CENTER_CROP
        isClickable = false
        isFocusable = false
        isLongClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        contentDescription = null
    }
    private var bgColorView: View = View(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        isClickable = false
        isFocusable = false
    }
    // Readability scrim over photo/HEX backgrounds — soft black gradient (40% → 0)
    // that sits BEHIND home content so tiles/text stay legible on any photo.
    private var scrimView: View = View(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        isClickable = false
        isFocusable = false
        visibility = View.GONE
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x66000000.toInt(), 0x33000000.toInt(), 0x00000000.toInt()))
    }

    // content
    private var scroll: ScrollView
    private var contentColumn: LinearLayout
    private var searchPill: LinearLayout
    private var searchInput: EditText
    private var engineLogo: ImageView
    private var privateBanner: LinearLayout
    private var privateTitle: TextView
    private var quickSection: LinearLayout
    private var quickRows: MutableList<LinearLayout> = mutableListOf()   // Grid rows (N columns)
    private var recentsSection: LinearLayout
    private var recentsRow: LinearLayout
    private var recentsSwipe: android.widget.HorizontalScrollView
    private var bookmarksSection: LinearLayout
    private var bookmarksRow: LinearLayout
    private var bookmarksSwipe: android.widget.HorizontalScrollView

    private var incognito = false
    private var quickSites: List<com.zephyr.browser.db.QuickSiteEntity> = emptyList()
    private var recents: List<com.zephyr.browser.db.HistoryEntity> = emptyList()
    private var bookmarks: List<com.zephyr.browser.db.BookmarkEntity> = emptyList()

    // The style the column is built for (a HomeStyle id). init{} builds the
    // standard structure, so it starts at STANDARD.
    private var lastBuiltVariant = HomeStyle.STANDARD
    // «Tiles» shows remove badges while editing
    private var tilesEditing = false
    // «Control»: the column its panels are rebuilt into
    private var pultBox: LinearLayout? = null
    // where «Focus» and «Photo» show the weather
    private var weatherSlot: LinearLayout? = null
    private var clockTicker: android.os.Handler? = null
    // «Clock» writes the full date; «Focus» and «Photo» a short one
    private var clockFullDate = true
    private var clockTime: TextView? = null
    private var clockDate: TextView? = null
    private var customWeb: android.webkit.WebView? = null
    private var lastLoadedCustom: String? = null
    // Load-error card over the custom page (removed by onPageStarted)
    private var customErrorOverlay: TextView? = null

    /** The clock styles' 30-second refresh loop (single ticker, never stacked). */
    private val clockTick = object : Runnable {
        override fun run() {
            updateClock()
            clockTicker?.postDelayed(this, 30_000L)
        }
    }

    init {
        // layer 0: background color + wallpaper (both non-interactive, behind everything)
        addView(bgColorView)
        addView(bgLayer)
        // Scrim directly above the background, below the content
        addView(scrimView)

        // layer 1: content
        scroll = ScrollView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            isFillViewport = true
            clipToPadding = false
        }
        contentColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(dp(16), dp(24), dp(16), dp(28))
        }
        scroll.addView(contentColumn)
        addView(scroll)

        // private-mode banner
        privateBanner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // Hidden until the mode is known — built visible, it flashed
            // "Private mode" on a normal start before setIncognito ran
            visibility = View.GONE
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(12), dp(16), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(16) }
        }
        privateTitle = TextView(context).apply {
            text = context.getString(R.string.home_private_title)
            textSize = 20f
            setTextColor(0xFFEDE7FB.toInt())
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        privateBanner.addView(privateTitle)
        privateBanner.addView(TextView(context).apply {
            text = context.getString(R.string.home_private_subtitle)
            textSize = 13f
            setTextColor(0xFFB7A7DA.toInt())
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
        })
        contentColumn.addView(privateBanner)

        // Search bar
        searchPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBackground()
            setPadding(dp(14), dp(4), dp(6), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val engineLogo = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            contentDescription = context.getString(R.string.home_pick_engine)
            setImageResource(R.drawable.ic_search)
        }
        engineLogo.setOnClickListener { onEngineClick() }
        searchInput = EditText(context).apply {
            hint = context.getString(R.string.home_search_hint)
            textSize = 15f
            background = null
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO) { submitSearch(); true } else false
            }
        }
        this.engineLogo = engineLogo
        searchPill.addView(engineLogo)
        searchPill.addView(searchInput)
        fun quickBtn(iconRes: Int, descRes: Int, action: () -> Unit): ImageButton {
            val b = ImageButton(context).apply {
                setImageResource(iconRes)
                background = circularRipple()
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(9), dp(9), dp(9), dp(9))
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
                contentDescription = context.getString(descRes)
                setOnClickListener { action() }
            }
            return b
        }
        searchPill.addView(quickBtn(R.drawable.ic_camera, R.string.image_search) { onImageSearch() })
        searchPill.addView(quickBtn(R.drawable.ic_mic, R.string.voice_search) { onVoice() })
        searchPill.addView(quickBtn(R.drawable.ic_ai, R.string.ai_chat) { onAiChat() })
        // tap on pill background focuses the input; text & hint always visible
        searchPill.setOnClickListener {
            searchInput.requestFocus()
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                ?.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
        }
        contentColumn.addView(searchPill)

        // Sections ( quick = N-column GRID; recents/bookmarks = horizontal SWIPE rows)
        quickSection = section(R.string.home_quick_access)
        contentColumn.addView(quickSection)

        recentsSection = section(R.string.home_recents)
        recentsRow = tilesRow()
        recentsSwipe = horizontalSwipeRow(recentsRow)
        recentsSection.addView(recentsSwipe)
        contentColumn.addView(recentsSection)

        bookmarksSection = section(R.string.home_bookmarks)
        bookmarksRow = tilesRow()
        bookmarksSwipe = horizontalSwipeRow(bookmarksRow)
        bookmarksSection.addView(bookmarksSwipe)
        contentColumn.addView(bookmarksSection)

        applyBackground()
    }

    /**
     * The wallpaper layer keeps its FIRST measured size when the window resizes (soft
     * keyboard). Without this, adjustResize + CENTER_CROP re-cropped/zoomed the photo on
     * every omnibox tap.
     */
    private var stableW = -1
    private var stableH = -1

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (stableW < 0 && width > 0 && height > 0) {
            stableW = width
            stableH = height
        }
        if (stableW > 0 && (width != stableW || height != stableH)) {
            // window resized (keyboard) → pin the background to the original rect
            bgLayer.layout(bgLayer.left, bgLayer.top, bgLayer.left + stableW, bgLayer.top + stableH)
            bgColorView.layout(0, 0, stableW, stableH)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // A layout change may transiently detach/reattach this view — revive the clock
        if (HomeStyle.hasClock(lastBuiltVariant)) startClockTicker()
        if (HomeStyle.isHub(lastBuiltVariant)) startDlTicker()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // ONLY stop timers here. This view lives for the whole app lifetime
        // (MainActivity's homeView), so the single cached custom WebView is kept —
        // destroying it on a transient detach would blank the custom home page.
        stopClockTicker()
        stopDlTicker()
    }

    /** Horizontally swipeable row. */
    private fun horizontalSwipeRow(inner: LinearLayout): android.widget.HorizontalScrollView =
        android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            clipToPadding = false
            addView(inner)
        }

    // ---------------- public API ----------------

    fun setIncognito(value: Boolean) {
        if (incognito == value) { tintPrivate(); return }
        incognito = value
        applyBackground()
        tintPrivate()
        reload()
    }

    /**
     * Home CONTENT entrance — the scroll container rises 14dp and fades in over an
     * ALREADY-OPAQUE home background. This replaces the old whole-view fadeIn which
     * made the home semi-transparent for its first 120 ms (the page behind — e.g.
     * YouTube — flashed through right after pressing the home button).
     */
    fun animateContentIn() {
        val dp14 = 14f * resources.displayMetrics.density
        // Custom page — fade the embedded WebView itself (no native content column)
        val custom = customWeb
        if (custom != null && custom.visibility == View.VISIBLE) {
            custom.animate().cancel()
            custom.alpha = 0f
            custom.animate().alpha(1f)
                .setDuration(240)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.3f))
                .start()
            return
        }
        scroll.animate().cancel()
        scroll.alpha = 0f
        scroll.translationY = dp14
        scroll.animate().alpha(1f).translationY(0f)
            .setDuration(240)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.3f))
            .start()
    }

    fun reload() {
        applyEngineLabel()
        applyBackground()   // Fix: background state must refresh every time home shows
        syncVariantStructure()   // style switch + custom page refresh
        // the hub blocks need no database: they draw in this same frame
        rebuildHub()
        // the last snapshot draws the sites and feeds at once (with the current
        // settings); the fresh read redraws them only if the data changed
        val cached = HomeData.latest
        if (cached != null) showData(cached) else applySectionToggles()
        io.launch {
            val fresh = HomeData.load(context.applicationContext)
            withContext(kotlinx.coroutines.Dispatchers.Main) { if (fresh != shownData) showData(fresh) }
        }
    }

    // the snapshot the sections were last drawn from
    private var shownData: HomeData.Snapshot? = null

    private fun showData(data: HomeData.Snapshot) {
        shownData = data
        quickSites = data.quick
        recents = data.recents
        bookmarks = data.bookmarks
        rebuildQuick()
        rebuildRecents()
        rebuildBookmarks()
        applySectionToggles()
    }

    // ---------------- background (BEHIND content, non-interactive) ----------------

    private fun applyBackground() {
        // A private home keeps the user's photo (Settings → Privacy); the purple
        // stays for everything else
        val privatePhoto = incognito && Prefs.incognitoWallpaper && Prefs.wallpaperUri.isNotEmpty()
        if (incognito && !privatePhoto) {
            bgColorView.setBackgroundResource(R.drawable.bg_incognito_root)
            bgLayer.setImageDrawable(null)
            scrimView.visibility = View.GONE
            return
        }
        if (privatePhoto) {
            // the purple under the photo, while it decodes
            bgColorView.setBackgroundResource(R.drawable.bg_incognito_root)
            scrimView.visibility = View.VISIBLE
            loadWallpaper(Prefs.wallpaperUri)
            return
        }
        // Plain color or gradient (HomeBackground), else the theme surface
        bgColorView.background = HomeBackground.drawable() ?: android.graphics.drawable.ColorDrawable(surfaceColor())
        // «Photo» needs a picture: its own scene until the user picks one
        if (currentVariant() == HomeStyle.PHOTO && Prefs.wallpaperUri.isEmpty()) bgColorView.background = HomeStyleKit.defaultScene()
        applyAuroraIfHub()   // "Aurora" background for the hub home
        // A photo background → the readability scrim comes on. Only for a photo. A
        // colour (or gradient) is exactly what the user picked; the scrim darkened
        // its top and turned one colour into two.
        scrimView.visibility = if (Prefs.wallpaperUri.isNotEmpty()) View.VISIBLE else View.GONE
        val path = Prefs.wallpaperUri
        if (path.isNotEmpty()) loadWallpaper(path) else bgLayer.setImageDrawable(null)
    }

    /** Decodes the photo background off the main thread, from the local copy in filesDir. */
    private fun loadWallpaper(path: String) {
        io.launch {
            // Fix: decode at up to 2× screen width — CENTER_CROP consumes only ~55% of
            // the width for portrait photos, so 1080-target decodes looked blurry
            val target = (resources.displayMetrics.widthPixels * 2).coerceAtLeast(1440)
            val bmp = decodeSampled(path, target)
            withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (Prefs.wallpaperUri == path) bgLayer.setImageBitmap(bmp)
            }
        }
    }

    private fun decodeSampled(source: String, target: Int): Bitmap? {
        return try {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openSource(source)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            while (opts.outWidth / sample > target * 2) sample *= 2
            val dec = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            openSource(source)?.use { android.graphics.BitmapFactory.decodeStream(it, null, dec) }
        } catch (_: Exception) { null }
    }

    /** Local copied wallpaper (plain path) or legacy content uri. */
    private fun openSource(source: String): java.io.InputStream? = try {
        if (source.startsWith("content:")) context.contentResolver.openInputStream(android.net.Uri.parse(source))
        else java.io.File(source).inputStream()
    } catch (_: Exception) { null }

    // ---------------- search ----------------

    private fun applyEngineLabel() {
        val engine = Prefs.currentEngine()
        val host = engine.urlTemplate.substringAfter("://").substringBefore("/")
        searchInput.hint = context.getString(R.string.omnibox_engine_hint, host)
        // async favicon fetch — direct HTTP, not FaviconLoader.fetchNetwork (that one
        // calls Urls.domainOf(url) first and would return "google.com" instead of $host).
        io.launch {
            var bmp: Bitmap? = null
            try {
                val url = java.net.URL("https://www.google.com/s2/favicons?sz=64&domain=$host")
                val conn = com.zephyr.browser.Net.open(url)
                    conn.connectTimeout = 5000
                    conn.readTimeout = 5000
                    if (conn.responseCode == 200)
                        bmp = android.graphics.BitmapFactory.decodeStream(conn.inputStream)
            } catch (_: Exception) {}
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (bmp != null) engineLogo.setImageBitmap(bmp)
                else engineLogo.setImageResource(R.drawable.ic_search)
            }
        }
    }

    private fun submitSearch() {
        val text = searchInput.text.toString().trim()
        if (text.isEmpty()) return
        searchInput.setText("")
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(windowToken, 0)
        val engine = Prefs.currentEngine()
        onNavigate(Urls.normalize(text) { q -> SearchEngines.searchUrl(engine.id, q) })
    }

    // ---------------- sections ----------------

    private fun section(titleRes: Int): LinearLayout {
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(24) }
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12); leftMargin = dp(2) }
        }

        // Redesign: clean uppercase label (no emoji badge), like the mockups
        header.addView(TextView(context).apply {
            text = context.getString(titleRes).uppercase()
            textSize = 12f
            letterSpacing = 0.07f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(if (incognito) 0xFFB7A7DA.toInt() else onSurfaceVariantColor())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(2) }
        })
        wrap.addView(header)
        return wrap
    }

    private fun tilesRow(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        )
    }

    private fun applySectionToggles() {
        // Variant-aware visibility. Branch 0 (else) is the ORIGINAL logic kept
        // byte-for-byte — the default layout for all existing users never changes. The
        // section toggles now apply to EVERY native variant (0/2/3) — clock and
        // sites-grid homes honor the Quick access / Recent / Bookmarks switches
        // exactly like the standard home (mirror of branch 0's semantics). Variant 1
        // (minimal) keeps its clean search-only look BY DESIGN; variant 4 is the user's
        // own page (the embedded WebView covers everything).
        when (lastBuiltVariant) {
            1 -> {   // minimal: search only — nothing else, not even the private banner
                quickSection.visibility = View.GONE
                recentsSection.visibility = View.GONE
                bookmarksSection.visibility = View.GONE
                privateBanner.visibility = View.GONE
                searchPill.visibility = if (Prefs.homeSearchBar) View.VISIBLE else View.GONE
            }
            2 -> {   // clock: sections follow the toggles, same semantics as variant 0
                quickSection.visibility = if (Prefs.homeQuick) View.VISIBLE else View.GONE
                recentsSection.visibility = if (Prefs.homeRecents && !incognito) View.VISIBLE else View.GONE
                bookmarksSection.visibility = if (Prefs.homeBookmarks) View.VISIBLE else View.GONE
                privateBanner.visibility = if (incognito) View.VISIBLE else View.GONE
                searchPill.visibility = if (Prefs.homeSearchBar) View.VISIBLE else View.GONE
            }
            3 -> {   // sites grid: the LARGE grid IS the variant — always visible
                quickSection.visibility = View.VISIBLE
                recentsSection.visibility = if (Prefs.homeRecents && !incognito) View.VISIBLE else View.GONE
                bookmarksSection.visibility = if (Prefs.homeBookmarks) View.VISIBLE else View.GONE
                privateBanner.visibility = if (incognito) View.VISIBLE else View.GONE
                searchPill.visibility = if (Prefs.homeSearchBar) View.VISIBLE else View.GONE
            }
            HomeStyle.HUB, HomeStyle.TILES -> {   // the feeds follow the toggles; «Tiles» is its sites
                quickSection.visibility =
                    if (Prefs.homeQuick || lastBuiltVariant == HomeStyle.TILES) View.VISIBLE else View.GONE
                recentsSection.visibility = if (Prefs.homeRecents && !incognito) View.VISIBLE else View.GONE
                bookmarksSection.visibility = if (Prefs.homeBookmarks) View.VISIBLE else View.GONE
                privateBanner.visibility = if (incognito) View.VISIBLE else View.GONE
                searchPill.visibility = if (Prefs.homeSearchBar) View.VISIBLE else View.GONE
            }
            HomeStyle.PULT -> {   // its panels follow the toggles themselves
                privateBanner.visibility = if (incognito) View.VISIBLE else View.GONE
                rebuildPult()
            }
            HomeStyle.FOCUS, HomeStyle.PHOTO, HomeStyle.ZEN -> {   // no feeds by design
                quickSection.visibility = if (Prefs.homeQuick) View.VISIBLE else View.GONE
                privateBanner.visibility = if (incognito) View.VISIBLE else View.GONE
                searchPill.visibility = if (Prefs.homeSearchBar) View.VISIBLE else View.GONE
                rebuildWeatherSlot()
            }
            4 -> {   // custom page: the embedded WebView covers everything
                scroll.visibility = View.GONE
                customWeb?.visibility = View.VISIBLE
            }
            else -> {   // 0 standard — EXACTLY as before
                quickSection.visibility = if (Prefs.homeQuick) View.VISIBLE else View.GONE
                recentsSection.visibility = if (Prefs.homeRecents && !incognito) View.VISIBLE else View.GONE
                bookmarksSection.visibility = if (Prefs.homeBookmarks) View.VISIBLE else View.GONE
                privateBanner.visibility = if (incognito) View.VISIBLE else View.GONE
                // Search bar can be fully hidden (Settings → Home screen)
                searchPill.visibility = if (Prefs.homeSearchBar) View.VISIBLE else View.GONE
            }
        }
    }

    // Home page variants ----------------

    /** Effective variant: «custom» with a BLANK target falls back to the standard layout. */
    private fun currentVariant(): Int {
        val v = HomeStyle.migrate(Prefs.homeVariant)
        return if (v == HomeStyle.CUSTOM && Prefs.homeCustomUrl.isBlank()) HomeStyle.STANDARD else v
    }

    /**
     * Structural switch between the five home layouts. Runs on every reload but only
     * REBUILDS when the variant actually changed; the custom WebView is created once
     * and cached forever (no flicker between home shows). Fully armored — ANY
     * device-specific failure rebuilds the STANDARD layout and toasts the
     * exception class name, so the home screen itself can never crash or stay blank.
     * Variants 0/1 render exactly as. Variants 2/3 now ALSO stack the recents &
     * bookmarks sections below the quick sites (toggle-driven visibility via
     * applySectionToggles) — the sections are single instances re-added after
     * contentColumn.removeAllViews(), so this can never double-add them.
     */
    private fun syncVariantStructure() {
        try {
            val variant = currentVariant()
            // Staying in variant 4: keep the loaded target fresh (user may edit the path).
            // A failed custom page already rebuilt variant 0 — stop right here.
            if (variant == 4 && !loadCustomHome()) return
            if (variant == lastBuiltVariant) {
                // revive the clock if a transient detach/reattach killed its ticker
                if (HomeStyle.hasClock(variant) && clockTicker == null) startClockTicker()
                if (HomeStyle.isHub(variant) && dlHandler == null) startDlTicker()
                return
            }
            stopClockTicker()
            // detach everything, then re-attach only what the new variant shows
            contentColumn.removeAllViews()
            contentColumn.gravity = if (variant == HomeStyle.FOCUS) Gravity.CENTER_VERTICAL else Gravity.TOP
            contentColumn.setPadding(dp(16), dp(when (variant) {
                HomeStyle.MINIMAL -> 72
                HomeStyle.PHOTO -> 40
                HomeStyle.PULT -> 16
                else -> 24
            }), dp(16), dp(28))
            weatherSlot = null
            setSearchTopMargin(0)
            // the styles that title their sites sit them closer to what is above
            (quickSection.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(when (variant) {
                HomeStyle.TILES -> 4
                HomeStyle.PHOTO, HomeStyle.ZEN -> 0
                else -> 24
            })
            when (variant) {
                1 -> {   // minimal: wordmark + search only — clean and airy
                    contentColumn.addView(homeWordmark())
                    contentColumn.addView(searchPill)
                }
                2 -> {   // clock: live clock + date, search + all sections (toggle-driven)
                    contentColumn.addView(privateBanner)
                    contentColumn.addView(clockBlock())
                    contentColumn.addView(searchPill)
                    contentColumn.addView(quickSection)
                    // Feeds stack below the clock too — visibility comes from
                    // applySectionToggles() (Quick access / Recent / Bookmarks)
                    contentColumn.addView(recentsSection)
                    contentColumn.addView(bookmarksSection)
                }
                3 -> {   // sites grid: search + LARGE grid of ALL quick sites + feeds
                    contentColumn.addView(privateBanner)
                    contentColumn.addView(searchPill)
                    contentColumn.addView(quickSection)
                    // Feeds below the big grid — toggle-driven, same as variant 0
                    contentColumn.addView(recentsSection)
                    contentColumn.addView(bookmarksSection)
                }
                4 -> {   // custom page: the embedded WebView replaces the native column
                    scroll.visibility = View.GONE
                    customWeb?.visibility = View.VISIBLE   // Self-consistent even after a fallback
                }
                5 -> {   // hub: continue card + chosen tools + live download + feeds
                    addHubViews(withSearch = false)
                }
                HomeStyle.HUB -> addHubViews(withSearch = true)
                HomeStyle.FOCUS -> {   // big clock, search and a few sites, centred
                    contentColumn.addView(privateBanner)
                    contentColumn.addView(styleClock(variant))
                    setSearchTopMargin(28)
                    contentColumn.addView(searchPill)
                    contentColumn.addView(quickSection)
                }
                HomeStyle.TILES -> {   // search, coloured site cards, feeds
                    contentColumn.addView(privateBanner)
                    contentColumn.addView(searchPill)
                    contentColumn.addView(quickSection)
                    contentColumn.addView(recentsSection)
                    contentColumn.addView(bookmarksSection)
                }
                HomeStyle.PULT -> {   // sites, tools and recent pages in panels; the address bar searches
                    contentColumn.addView(privateBanner)
                    if (pultBox == null) pultBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    contentColumn.addView(pultBox)
                }
                HomeStyle.ZEN -> {   // the clock alone in the middle; sites and search under the thumb
                    contentColumn.addView(privateBanner)
                    contentColumn.addView(View(context), LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                    contentColumn.addView(styleClock(variant))
                    contentColumn.addView(View(context), LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                    contentColumn.addView(quickSection)
                    setSearchTopMargin(22)
                    contentColumn.addView(searchPill)
                }
                HomeStyle.PHOTO -> {   // clock on top, sites and search at the bottom
                    contentColumn.addView(privateBanner)
                    contentColumn.addView(styleClock(variant))
                    contentColumn.addView(View(context), LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
                    contentColumn.addView(quickSection)
                    setSearchTopMargin(16)
                    contentColumn.addView(searchPill)
                }
                else -> ensureVariant0()
            }
            if (variant != 4) {
                scroll.visibility = View.VISIBLE
                customWeb?.visibility = View.GONE   // cached, not destroyed
                removeCustomErrorOverlay()   // Stale error card must not cover the native home
            }
            lastBuiltVariant = variant
            if (HomeStyle.hasClock(variant)) startClockTicker()
            if (HomeStyle.isHub(variant)) startDlTicker() else stopDlTicker()
        } catch (t: Throwable) {
            // No variant may EVER take the home screen down
            fallbackToVariant0(t)
        }
    }

    /** Variant-0 (standard) structure — shared by the switch and the crash fallback. */
    private fun ensureVariant0() {
        // 0 standard — the original structure, unchanged
        contentColumn.addView(privateBanner)
        contentColumn.addView(searchPill)
        contentColumn.addView(quickSection)
        contentColumn.addView(recentsSection)
        contentColumn.addView(bookmarksSection)
    }

    /**
     * Armor: a variant switch failed on this device → stop the clock, rebuild the
     * standard layout and toast "Home page: <Exception>" so a user
     * report pinpoints the cause. Every step is itself guarded — the fallback can
     * never become the thing that crashes the home screen.
     */
    private fun fallbackToVariant0(t: Throwable) {
        try {
            stopClockTicker()
            removeCustomErrorOverlay()
            contentColumn.removeAllViews()
            contentColumn.gravity = Gravity.TOP
            setSearchTopMargin(0)
            ensureVariant0()
            scroll.visibility = View.VISIBLE
            customWeb?.visibility = View.GONE   // cached, not destroyed
            lastBuiltVariant = HomeStyle.STANDARD
        } catch (_: Throwable) {}
        try {
            Toast.makeText(context, context.getString(R.string.home_page_variant) + ": " +
                t.javaClass.simpleName, Toast.LENGTH_LONG).show()
        } catch (_: Throwable) {}
    }

    private fun setSearchTopMargin(dpValue: Int) {
        (searchPill.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(dpValue)
    }

    /** Variant 1: Zephyr wordmark above the lone search pill. */
    private fun homeWordmark(): TextView = TextView(context).apply {
        text = context.getString(R.string.app_name)
        textSize = 34f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        letterSpacing = 0.02f
        gravity = Gravity.CENTER
        setTextColor(if (incognito) 0xFFEDE7FB.toInt() else onSurfaceColor())
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(20) }
    }

    /** Variant 2: large live clock (HH:MM) + full local date, built ONCE and reused. */
    private fun clockBlock(): LinearLayout {
        val block = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(8), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(18) }
        }
        clockTime = TextView(context).apply {
            tag = "clock"   // excluded from the tintPrivate walk — recolored explicitly
            textSize = 60f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            letterSpacing = 0.01f
            gravity = Gravity.CENTER
            setTextColor(if (incognito) 0xFFEDE7FB.toInt() else onSurfaceColor())
        }
        clockDate = TextView(context).apply {
            tag = "clock"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(if (incognito) 0xFFB7A7DA.toInt() else onSurfaceVariantColor())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        block.addView(clockTime)
        block.addView(clockDate)
        clockFullDate = true
        updateClock()
        return block
    }

    private fun updateClock() {
        val time = clockTime ?: return
        val now = java.util.Date()
        time.text = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(now)
        val locale = java.util.Locale.getDefault()
        clockDate?.text = if (clockFullDate) java.text.DateFormat.getDateInstance(java.text.DateFormat.FULL, locale).format(now)
        else java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), locale).format(now)
    }

    /**
     * The clock of «Focus» (large and centred, the weather after the date) and of
     * «Photo» (left-aligned in white, the weather in a glass card beside it).
     */
    private fun styleClock(style: Int): View {
        val photo = style == HomeStyle.PHOTO
        val time = if (photo) HomeStyleKit.photoText(context, "", 64f, light = true)
        else TextView(context).apply {
            tag = "clock"
            textSize = if (style == HomeStyle.ZEN) 92f else 76f
            typeface = android.graphics.Typeface.create(
                if (style == HomeStyle.ZEN) "sans-serif-thin" else "sans-serif-light", android.graphics.Typeface.NORMAL)
            setTextColor(hubTextColor())
        }
        time.includeFontPadding = false
        time.letterSpacing = -0.02f
        val date = if (photo) HomeStyleKit.photoText(context, "", 14f, soft = true)
        else TextView(context).apply {
            tag = "clock"
            textSize = 14f
            setTextColor(hubSubColor())
        }
        clockTime = time
        clockDate = date
        clockFullDate = false
        val slot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            isClickable = true
            if (photo) {
                background = HomeStyleKit.glass(context, 18)
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }
        }
        weatherSlot = slot
        updateClock()
        if (photo) {
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(time)
                addView(date, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) })
            }
            return LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                isBaselineAligned = false
                addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(slot, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) })
            }
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(time)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(date)
                addView(slot)
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) })
        }
    }

    private fun startClockTicker() {
        stopClockTicker()   // never stack tickers across variant switches / reattach
        clockTicker = android.os.Handler(android.os.Looper.getMainLooper())
        clockTick.run()
    }

    private fun stopClockTicker() {
        clockTicker?.removeCallbacks(clockTick)
        clockTicker = null
    }

    /** The weather next to the clock: after the date in «Focus», a glass card in «Photo». */
    private fun rebuildWeatherSlot() {
        val slot = weatherSlot ?: return
        slot.removeAllViews()
        slot.visibility = View.GONE
        if (!Prefs.homeWeather || incognito) return
        val photo = lastBuiltVariant == HomeStyle.PHOTO
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        slot.addView(holder)
        watchWeather(holder) { w ->
            holder.removeAllViews()
            slot.visibility = if (w == null) View.GONE else View.VISIBLE
            if (w == null) return@watchWeather
            if (photo) {
                holder.addView(HomeStyleKit.photoText(context, (w.icon + " " + w.temp).trim(), 20f))
                if (w.place.isNotEmpty()) holder.addView(HomeStyleKit.photoText(context, w.place, 11f, soft = true))
            } else {
                holder.addView(TextView(context).apply {
                    tag = "clock"
                    text = "  ·  " + (w.icon + " " + w.temp).trim()
                    textSize = 14f
                    setTextColor(hubSubColor())
                })
            }
            slot.setOnClickListener { openWeather(w) }
        }
    }

    private fun openWeather(w: com.zephyr.browser.Weather.Now) {
        val q = context.getString(R.string.home_weather_query) + if (w.place.isNotEmpty()) " " + w.place else ""
        onNavigate(SearchEngines.searchUrl(Prefs.currentEngine().id, q))
    }

    /**
     * Shows the cached weather at once, then a fresh one, and checks again every
     * 15 minutes while [anchor] stays attached.
     */
    private fun watchWeather(anchor: View, show: (com.zephyr.browser.Weather.Now?) -> Unit) {
        val app = context.applicationContext
        show(com.zephyr.browser.Weather.cached(app))
        fun refresh() {
            if (!com.zephyr.browser.Weather.isFresh()) io.launch {
                val w = com.zephyr.browser.Weather.fetch(app)
                withContext(kotlinx.coroutines.Dispatchers.Main) { if (anchor.isAttachedToWindow) show(w) }
            }
        }
        refresh()
        val tick = object : Runnable {
            override fun run() {
                if (!anchor.isAttachedToWindow) return
                if (isShown) refresh()
                anchor.postDelayed(this, WEATHER_REFRESH_MS)
            }
        }
        anchor.postDelayed(tick, WEATHER_REFRESH_MS)
    }

    // Variant 4: custom page (embedded WebView) ----------------

    /**
     * User-typed target → loadable URL: file:///http(s):// pass through unchanged,
     * "/storage/…" becomes a file:// URL, anything else is treated as a web host.
     */
    private fun normalizeCustomHome(input: String): String {
        val s = input.trim()
        return when {
            s.isEmpty() -> s
            s.startsWith("file://", true) || s.startsWith("http://", true) ||
                s.startsWith("https://", true) -> s
            s.startsWith("/") -> "file://" + s
            else -> "https://" + s
        }
    }

    /**
     * Lazily builds the embedded home WebView ONCE (never recreated → no flicker)
     * — armored: a device-specific construction failure degrades to the standard
     * layout. Returns false when that fallback already ran.
     */
    @Suppress("DEPRECATION")
    private fun ensureCustomWebView(): Boolean {
        if (customWeb != null) return true
        return try {
            customWeb = android.webkit.WebView(context).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // the user's local page may load sibling assets/JS from the same folder
                settings.allowFileAccess = true
                settings.allowFileAccessFromFileURLs = true
                // SECURITY (audit A-002, fixed 1.8.1): allowUniversalAccess-
                // FromFileURLs used to be on here too, and it is a different
                // permission entirely. The line above is what lets a local page
                // read its own sibling files — the feature this is for. The
                // universal one additionally lets a file:// document make
                // cross-ORIGIN requests, which turns "read local files" into
                // "read local files and post them to any server".
                //
                // Nobody needs that to load a stylesheet. A user who points
                // their home page at an .html they downloaded from somewhere
                // was handing it the app's entire readable storage plus a way
                // out. Off, and the sibling-asset case still works.
                settings.mediaPlaybackRequiresUserGesture = false
                // NO Zephyr JS bridge here — this is plain user content, not a browser tab.
                webViewClient = object : android.webkit.WebViewClient() {
                    override fun onPageStarted(
                        view: android.webkit.WebView, url: String, favicon: android.graphics.Bitmap?
                    ) {
                        // Any new navigation clears the previous load-error card
                        removeCustomErrorOverlay()
                    }
                    override fun shouldOverrideUrlLoading(
                        view: android.webkit.WebView, request: android.webkit.WebResourceRequest
                    ): Boolean {
                        val url = request.url.toString()
                        return if (url.startsWith("http://") || url.startsWith("https://")) {
                            onNavigate(url)   // hand off to the normal browser tab flow
                            true
                        } else {
                            false   // file:// (and others) stay INSIDE the embedded page
                        }
                    }
                    // MAIN-frame load failure → readable error card instead of a dead
                    // white screen (API 23+; subframe/iframe errors are ignored).
                    override fun onReceivedError(
                        view: android.webkit.WebView, request: android.webkit.WebResourceRequest,
                        error: android.webkit.WebResourceError
                    ) {
                        if (request.isForMainFrame) {
                            showCustomError(error.description?.toString() ?: "", request.url.toString())
                        }
                    }
                    // legacy callback (no WebResourceRequest on it): on M+ Chromium still
                    // fires it for main-frame errors — handled as main-frame, idempotent
                    // with the modern one above.
                    override fun onReceivedError(
                        view: android.webkit.WebView, errorCode: Int, description: String?, failingUrl: String?
                    ) {
                        showCustomError(description ?: "", failingUrl ?: "")
                    }
                    // (optional hardening): main-frame HTTP 4xx/5xx → error card too
                    override fun onReceivedHttpError(
                        view: android.webkit.WebView, request: android.webkit.WebResourceRequest,
                        errorResponse: android.webkit.WebResourceResponse
                    ) {
                        if (request.isForMainFrame) {
                            showCustomError("HTTP " + errorResponse.statusCode, request.url.toString())
                        }
                    }
                }
            }
            addView(customWeb)   // topmost layer of this FrameLayout, above the scroll
            true
        } catch (t: Throwable) {
            customWeb = null   // a half-built view must not be cached as "ready"
            fallbackToVariant0(t)
            false
        }
    }

    /**
     * Loads the custom target only when it differs from the last loaded one.
     * Armored — returns false when the custom page failed on this device (the
     * standard fallback has already been rebuilt by then).
     */
    private fun loadCustomHome(): Boolean {
        return try {
            val target = normalizeCustomHome(Prefs.homeCustomUrl)
            if (target.isEmpty()) return true   // blank target ⇒ currentVariant() says variant 0
            if (!ensureCustomWebView()) return false
            if (lastLoadedCustom != target) {
                lastLoadedCustom = target
                customWeb?.loadUrl(target)
            }
            true
        } catch (t: Throwable) {
            // the custom page must NEVER take the home screen down
            fallbackToVariant0(t)
            false
        }
    }

    /**
     * Small dark-readable card pinned to the top of the custom page when its MAIN
     * frame fails to load — error description, the URL that failed and a
     * "check the file" line (home_custom_missing). Cleared by onPageStarted.
     */
    private fun showCustomError(desc: String, url: String) {
        try {
            removeCustomErrorOverlay()
            val card = TextView(context).apply {
                tag = "customError"   // fixed dark palette — excluded from the tintPrivate walk
                textSize = 13f
                setLineSpacing(dp(3).toFloat(), 1f)
                setTextColor(0xFFF3F1F6.toInt())
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    // near-opaque dark card — readable over any home background/theme
                    setColor(0xEE1C1B22.toInt())
                    setStroke(dp(1), 0x40FFFFFF)
                }
                text = listOf(desc, url, context.getString(R.string.home_custom_missing))
                    .filter { it.isNotBlank() }.joinToString("\n")
            }
            customErrorOverlay = card
            addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP).apply {
                    topMargin = dp(64); marginStart = dp(24); marginEnd = dp(24)
                })
        } catch (_: Throwable) {}
    }

    /** Drops the load-error card (next navigation / variant switch / fallback). */
    private fun removeCustomErrorOverlay() {
        try {
            customErrorOverlay?.let { (it.parent as? ViewGroup)?.removeView(it) }
            customErrorOverlay = null
        } catch (_: Throwable) {}
    }

    // ---------------- quick access ----------------

    private fun rebuildQuick() {
        if (lastBuiltVariant == HomeStyle.PULT) { rebuildPult(); return }
        stripSectionBody(quickSection)
        val style = lastBuiltVariant
        // «Focus», «Tiles» and «Photo» title their sites themselves
        quickSection.getChildAt(0)?.visibility = when (style) {
            HomeStyle.FOCUS, HomeStyle.TILES, HomeStyle.PHOTO, HomeStyle.ZEN -> View.GONE
            else -> View.VISIBLE
        }
        when (style) {
            HomeStyle.HUB -> buildIconGrid()
            HomeStyle.TILES -> buildColorTiles()
            HomeStyle.FOCUS -> buildSiteChips()
            HomeStyle.PHOTO -> buildGlassDock()
            HomeStyle.ZEN -> buildRoundRow()
            else -> buildClassicGrid()
        }
    }

    // ---- «Control» and «Calm» ----

    private fun panelFill(): Int = when {
        incognito -> 0x663B2B5E
        isDarkSurface() -> 0x14FFFFFF
        else -> 0xFFFFFFFF.toInt()
    }

    private fun plateFill(): Int = when {
        incognito -> 0x26FFFFFF
        isDarkSurface() -> 0x1CFFFFFF
        else -> 0x0F000000
    }

    private fun siteName(site: com.zephyr.browser.db.QuickSiteEntity) =
        HomeStyleKit.shortName(site.title, Urls.domainOf(site.url))

    private fun addSiteItem(sizeDp: Int): View = HomeStyleKit.roundItem(context,
        context.getString(R.string.home_add_site),
        HomeStyleKit.glyphPlate(context, R.drawable.ic_add, sizeDp, plateFill(), hubSubColor()),
        hubSubColor(), onOpen = { addQuickDialog() })

    /** «Calm»: the first four sites as large round plates. */
    private fun buildRoundRow() {
        val sites = quickSites.take(ZEN_SITES)
        val cells = sites.map { site ->
            HomeStyleKit.roundItem(context, siteName(site),
                HomeStyleKit.sitePlate(context, FaviconLoader.load(context, site.url, site.title), 60, plateFill()),
                hubTextColor(), onOpen = { onNavigate(site.url) }, onLong = { editQuickDialog(site) })
        } + if (sites.size < ZEN_SITES) listOf(addSiteItem(60)) else emptyList()
        placeInGrid(cells, ZEN_SITES, 8, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    /** «Control»: the panels of sites, tools and recent pages, as the toggles allow. */
    private fun rebuildPult() {
        val box = pultBox ?: return
        box.removeAllViews()
        val ink = hubTextColor()
        val soft = hubSubColor()
        val accent = if (incognito) 0xFFEDE7FB.toInt() else accentColor()
        fun addPanel(title: String, action: String? = null, onAction: (() -> Unit)? = null): LinearLayout {
            val p = HomeStyleKit.panel(context, panelFill())
            applyCardShadow(p)
            p.addView(HomeStyleKit.panelTitle(context, title, soft, action, accent, onAction))
            box.addView(p, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { if (box.childCount > 0) topMargin = dp(14) })
            return p
        }
        if (Prefs.homeQuick) {
            val p = addPanel(context.getString(R.string.home_sites))
            val cells = quickSites.map { site ->
                HomeStyleKit.roundItem(context, siteName(site),
                    HomeStyleKit.sitePlate(context, FaviconLoader.load(context, site.url, site.title), PULT_PLATE, plateFill()),
                    ink, onOpen = { onNavigate(site.url) }, onLong = { editQuickDialog(site) })
            } + addSiteItem(PULT_PLATE)
            placeInGrid(cells, PULT_COLUMNS, 6, LinearLayout.LayoutParams.WRAP_CONTENT, into = p)
        }
        val tools = HomeTools.selected()
        val tp = addPanel(context.getString(R.string.home_tools), context.getString(R.string.home_tools_change)) {
            HomeToolsEditor.show(context) { rebuildPult() }
        }
        placeInGrid(tools.map { t ->
            HomeStyleKit.roundItem(context, context.getString(t.label),
                HomeStyleKit.glyphPlate(context, t.icon, PULT_PLATE, plateFill(),
                    if (incognito) 0xFFEDE7FB.toInt() else com.zephyr.browser.settings.SettingsUi.badgeColor(t.icon)),
                ink, onOpen = { onTool(t.id) })
        }, PULT_COLUMNS, 6, LinearLayout.LayoutParams.WRAP_CONTENT, into = tp)
        val pages = if (Prefs.homeRecents && !incognito) recents.take(PULT_RECENTS) else emptyList()
        if (pages.isNotEmpty()) {
            val p = addPanel(context.getString(R.string.home_recents))
            for (h in pages) p.addView(HomeStyleKit.recentRow(context, h.title.ifBlank { Urls.domainOf(h.url) },
                FaviconLoader.load(context, h.url, h.title), whenText(h.visitedAt), ink, soft, plateFill()) {
                onNavigate(h.url)
            })
        }
    }

    /** "14:02" today, a short date before. */
    private fun whenText(at: Long): String = android.text.format.DateUtils.formatDateTime(context, at,
        if (android.text.format.DateUtils.isToday(at)) android.text.format.DateUtils.FORMAT_SHOW_TIME
        else android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_MONTH)

    /** The grid of the classic styles: fixed-width tiles, «Sites grid» larger. */
    private fun buildClassicGrid() {
        // Configurable grid — columns (4/5/6) × tile size (S/M/L) variant 3:
        // LARGE grid of ALL quick sites — 3 columns phone / 4 tablet, tiles
        // sized to fill the row, 42dp icons + 13sp labels.
        val variant = currentVariant()
        val columns: Int
        val tileW: Int
        val iconDp: Int
        if (variant == 3) {
            val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
            columns = if (widthDp < 420) 3 else 4
            tileW = (((widthDp - 32) / columns).toInt() - 10).coerceAtLeast(80)
            iconDp = 42
        } else {
            columns = Prefs.homeGridColumns.coerceIn(4, 6)
            val (w, i) = when (Prefs.homeTileSize) {
                0 -> 64 to 32
                2 -> 92 to 48
                else -> 76 to 40
            }
            tileW = w
            iconDp = i
        }
        quickSection.removeViews(1, (quickSection.childCount - 1).coerceAtLeast(0))
        quickRows.clear()
        fun newRow(): LinearLayout {
            val r = tilesRow()
            quickSection.addView(r)
            quickRows.add(r)
            return r
        }
        var row = newRow()
        var placed = 0
        val sites = quickSites
        // Variant 3 draws bigger labels + generous tile padding (defaults = look)
        val labelSp = if (variant == 3) 13f else 11f
        val padTop = if (variant == 3) 16 else 10
        val padBottom = if (variant == 3) 10 else 8
        for (site in sites) {
            if (placed > 0 && placed % columns == 0) row = newRow()
            row.addView(tile(site.title, site.url, iconDp, { editQuickDialog(site) }, { onNavigate(site.url) },
                labelSp, padTop, padBottom), classicCell(tileW))
            placed++
        }
        if (placed % columns == 0 && placed > 0) row = newRow()
        row.addView(addTile(iconDp, R.string.home_add_site) { addQuickDialog() }, classicCell(tileW))
    }

    private fun classicCell(widthDp: Int) = LinearLayout.LayoutParams(dp(widthDp), LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { marginEnd = dp(10) }

    /** A row whose cells share the width equally. */
    private fun cellRow(gapDp: Int, topDp: Int): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        isBaselineAligned = false
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(topDp) }
        setPadding(-dp(gapDp / 2), 0, -dp(gapDp / 2), 0)
    }

    /**
     * Lays [cells] out in rows of [columns] equal cells; the last row is padded
     * with empty cells so every column keeps its width.
     */
    private fun placeInGrid(cells: List<View>, columns: Int, gapDp: Int, cellHeight: Int,
                            into: LinearLayout = quickSection) {
        cells.chunked(columns).forEachIndexed { r, rowCells ->
            val row = cellRow(gapDp, if (r == 0) 0 else gapDp)
            for (c in 0 until columns) {
                val v = rowCells.getOrNull(c) ?: View(context)
                row.addView(v, LinearLayout.LayoutParams(0, cellHeight, 1f).apply {
                    marginStart = dp(gapDp / 2); marginEnd = dp(gapDp / 2)
                })
            }
            into.addView(row)
        }
    }

    /** «Hub»: the icon grid; columns and icon size come from Settings → Home. */
    private fun buildIconGrid() {
        val columns = Prefs.homeGridColumns.coerceIn(4, 6)
        val iconDp = when (Prefs.homeTileSize) { 0 -> 32; 2 -> 48; else -> 40 }
        val cells = quickSites.map { site ->
            tile(site.title, site.url, iconDp, { editQuickDialog(site) }, { onNavigate(site.url) }, labelLines = 1)
        } + addTile(iconDp, R.string.home_add_site) { addQuickDialog() }
        placeInGrid(cells, columns, 10, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    /** «Tiles»: a titled grid of coloured site cards, with an edit mode to remove them. */
    private fun buildColorTiles() {
        val title = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, 0, dp(12))
        }
        title.addView(TextView(context).apply {
            tag = "accent"
            text = context.getString(R.string.home_my_sites)
            textSize = 22f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            setTextColor(hubTextColor())
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (quickSites.isNotEmpty()) title.addView(TextView(context).apply {
            tag = "accent"
            text = context.getString(if (tilesEditing) R.string.done else R.string.edit)
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(if (incognito) 0xFFEDE7FB.toInt() else accentColor())
            setPadding(dp(12), dp(6), dp(4), dp(6))
            setOnClickListener { tilesEditing = !tilesEditing; rebuildQuick() }
        })
        quickSection.addView(title)
        if (quickSites.isEmpty()) tilesEditing = false
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val columns = if (widthDp < 420) 3 else 4
        val cells = quickSites.map { site ->
            HomeStyleKit.colorTile(context, HomeStyleKit.shortName(site.title, Urls.domainOf(site.url)), Urls.domainOf(site.url),
                FaviconLoader.load(context, site.url, site.title), tilesEditing,
                onOpen = { onNavigate(site.url) },
                onEdit = { editQuickDialog(site) },
                onRemove = { removeQuickSite(site) })
        } + HomeStyleKit.addTile(context, context.getString(R.string.home_add_site), hubSubColor(),
            if (incognito) 0xFFEDE7FB.toInt() else accentColor()) { addQuickDialog() }
        placeInGrid(cells, columns, 12, dp(104))
    }

    private fun removeQuickSite(site: com.zephyr.browser.db.QuickSiteEntity) {
        io.launch {
            try { AppDb().quickSiteDao().delete(site) } catch (_: Exception) {}
            withContext(kotlinx.coroutines.Dispatchers.Main) { reload() }
        }
    }

    /** «Focus»: the first four sites as chips, two per row. */
    private fun buildSiteChips() {
        val fill = when {
            incognito -> 0x803B2B5E.toInt()
            isDarkSurface() -> 0x1FFFFFFF
            else -> 0xFFFFFFFF.toInt()
        }
        val cells: List<View> = quickSites.take(FOCUS_SITES).map { site ->
            HomeStyleKit.siteChip(context, HomeStyleKit.shortName(site.title, Urls.domainOf(site.url)),
                FaviconLoader.load(context, site.url, site.title),
                fill, hubTextColor(), onOpen = { onNavigate(site.url) }, onEdit = { editQuickDialog(site) })
        }.ifEmpty {
            listOf(HomeStyleKit.siteChip(context, context.getString(R.string.home_add_site), null,
                fill, hubTextColor(), onOpen = { addQuickDialog() }, onEdit = { addQuickDialog() }))
        }
        cells.forEach { applyCardShadow(it) }
        placeInGrid(cells, 2, 10, LinearLayout.LayoutParams.WRAP_CONTENT)
    }

    /** «Photo»: up to five sites as round glass buttons in a glass dock. */
    private fun buildGlassDock() {
        val sites = quickSites.take(PHOTO_SITES)
        val dock = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            background = HomeStyleKit.glass(context, 26)
            setPadding(dp(8), dp(14), dp(8), dp(12))
        }
        val cells: List<View> = sites.map { site ->
            HomeStyleKit.glassSite(context, HomeStyleKit.shortName(site.title, Urls.domainOf(site.url)),
                FaviconLoader.load(context, site.url, site.title),
                onOpen = { onNavigate(site.url) }, onEdit = { editQuickDialog(site) })
        } + if (sites.size < PHOTO_SITES) listOf(HomeStyleKit.glassSite(context,
            context.getString(R.string.home_add_site), null,
            onOpen = { addQuickDialog() }, onEdit = { addQuickDialog() })) else emptyList()
        // the buttons share the dock evenly, however many there are
        for (cell in cells) dock.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        quickSection.addView(dock)
    }

    private fun addQuickDialog() {
        val name = EditText(context).apply { hint = context.getString(R.string.home_add_title) }
        val url = EditText(context).apply { hint = context.getString(R.string.home_add_url) }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        box.addView(name)
        box.addView(url)
        ZDialogBuilder(context)
            .setTitle(R.string.home_add_site)
            .setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val t = name.text.toString().trim()
                val u = url.text.toString().trim()
                if (t.isNotEmpty() && u.isNotEmpty()) {
                    io.launch {
                        try {
                            AppDb().quickSiteDao().insert(
                                com.zephyr.browser.db.QuickSiteEntity(title = t, url = if (u.startsWith("http")) u else "https://$u")
                            )
                        } catch (_: Exception) {}
                        withContext(kotlinx.coroutines.Dispatchers.Main) { reload() }
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun editQuickDialog(site: com.zephyr.browser.db.QuickSiteEntity) {
        val name = EditText(context).apply { setText(site.title) }
        val url = EditText(context).apply { setText(site.url) }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        box.addView(name)
        box.addView(url)
        ZDialogBuilder(context)
            .setTitle(R.string.bm_edit)
            .setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                io.launch {
                    try {
                        AppDb().quickSiteDao().delete(site)
                        AppDb().quickSiteDao().insert(
                            com.zephyr.browser.db.QuickSiteEntity(title = name.text.toString().trim().ifEmpty { site.title },
                                url = url.text.toString().trim().ifEmpty { site.url }, position = site.position)
                        )
                    } catch (_: Exception) {}
                    withContext(kotlinx.coroutines.Dispatchers.Main) { reload() }
                }
            }
            .setNeutralButton(R.string.delete) { _, _ ->
                io.launch {
                    try { AppDb().quickSiteDao().delete(site) } catch (_: Exception) {}
                    withContext(kotlinx.coroutines.Dispatchers.Main) { reload() }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun AppDb(): com.zephyr.browser.db.AppDb = com.zephyr.browser.db.AppDb.get(context.applicationContext)

    // ---------------- recents & bookmarks ----------------

    private fun rebuildRecents() {
        // Feed mode — 0 = horizontal swipe row (unchanged), 1 = vertical wide-card grid
        stripSectionBody(recentsSection)
        val items = recents.filter { it.url != Urls.DEFAULT_HOME }.take(Prefs.homeFeedCount)
        if (Prefs.homeFeedMode == 1) {
            buildWideGrid(recentsSection, items.map { h ->
                FeedItem(h.title.ifEmpty { Urls.domainOf(h.url) }, h.url, h.visitedAt, { it.historyDao().deleteUrl(h.url) })
            })
            if (items.isNotEmpty()) recentsSection.addView(feedFooter(R.string.home_recent_more, "history"))
        } else {
            recentsRow.removeAllViews()
            for (h in items) recentsRow.addView(card(h.title.ifEmpty { Urls.domainOf(h.url) }, h.url, h.visitedAt) {
                it.historyDao().deleteUrl(h.url)
            })
            if (items.isNotEmpty()) recentsRow.addView(moreCard(R.string.home_recent_more, "history"))
            recentsSection.addView(recentsSwipe)
        }
        if (items.isEmpty()) recentsSection.visibility = View.GONE
    }

    private fun rebuildBookmarks() {
        // Same two feed modes as recents; the strip also clears any old "bmEmpty" text
        stripSectionBody(bookmarksSection)
        // The grid shows every bookmark
        val items = if (Prefs.homeFeedMode == 1) bookmarks else bookmarks.take(Prefs.homeFeedCount)
        if (Prefs.homeFeedMode == 1) {
            buildWideGrid(bookmarksSection, items.map { b ->
                FeedItem(b.title.ifEmpty { Urls.domainOf(b.url) }, b.url, 0L, { it.bookmarkDao().delete(b) }, reorderable = true)
            })
        } else {
            bookmarksRow.removeAllViews()
            for (b in items) bookmarksRow.addView(card(b.title.ifEmpty { Urls.domainOf(b.url) }, b.url, reorderable = true) {
                it.bookmarkDao().delete(b)
            })
            if (items.size >= Prefs.homeFeedCount) bookmarksRow.addView(moreCard(R.string.panel_bookmarks, "bookmarks"))
            bookmarksSection.addView(bookmarksSwipe)
        }
        if (items.isEmpty()) {
            bookmarksSection.addView(TextView(context).apply {
                text = context.getString(R.string.empty_list)
                textSize = 12f
                tag = "bmEmpty"
                setPadding(dp(4), dp(4), dp(4), dp(4))
            })
        }
    }

    /** Drops a section's body (everything below the header) before a rebuild. */
    private fun stripSectionBody(section: LinearLayout) {
        if (section.childCount > 1) section.removeViews(1, section.childCount - 1)
    }

    /**
     * Vertical feed: rows of N wide list-style cards stacked top→down (3
     * columns below 420dp screen width, 4 above); cells share the row width
     * equally (weight 1), so the grid always fills the content column.
     */
    /** One card of a home feed, with what «Delete» in its long-press menu removes. */
    private class FeedItem(val title: String, val url: String, val visitedAt: Long,
                           val remove: suspend (com.zephyr.browser.db.AppDb) -> Unit,
                           val reorderable: Boolean = false)

    /**
     * The vertical feed is a grid of preview cards; the columns come from Settings
     * → Home, and the preview keeps a 4:3 shape whatever the column width. Narrow
     * cells drop the second text line.
     */
    private fun buildWideGrid(section: LinearLayout, items: List<FeedItem>) {
        val columns = Prefs.homeFeedColumns
        val gap = 8
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val cellDp = ((widthDp - 32 - gap * (columns - 1)) / columns).toInt()
        val previewDp = (cellDp * 0.75f).toInt().coerceIn(48, 220)
        val compact = cellDp < 96
        var row: LinearLayout? = null
        items.forEachIndexed { index, item ->
            if (index % columns == 0) {
                val r = tilesRow().apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(10) }
                }
                row = r
                section.addView(r)
            }
            val cell = withMenu(
                if (columns == 1) listCard(item) else bigCard(item.title, item.url, item.visitedAt, previewDp, compact),
                item.url, item.remove, item.reorderable)
            row?.addView(cell, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = if (index % columns == columns - 1) 0 else dp(gap)
            })
        }
        // the last row keeps its cells the same width as the rows above
        val left = items.size % columns
        if (left != 0) repeat(columns - left) { i ->
            row?.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply {
                marginEnd = if (i == columns - left - 1) 0 else dp(gap)
            })
        }
    }

    /**
     * One card per row is a list row — the page's snapshot (or its icon) on the
     * left, the title in two lines, the full address, and when it was visited.
     */
    private fun listCard(item: FeedItem): View {
        val url = item.url
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(12), dp(8))
            background = cardBackground(radius = 18)
            isClickable = true
            isFocusable = true
            setOnClickListener { Anim.press(this); onNavigate(url) }
        }
        val icon = FaviconLoader.load(context, url, item.title)
        val thumb = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(62))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(if (incognito) 0x666E5A96.toInt()
                    else onSurfaceVariantColor() and 0x00FFFFFF or 0x1A000000.toInt())
            }
            clipToOutline = true
        }
        val iv = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(icon)
        }
        thumb.addView(iv)
        if (!incognito && Prefs.homeSitePreviews) com.zephyr.browser.SitePreviews.get(url) { shot ->
            if (shot == null || shot.isRecycled) return@get
            thumb.removeView(iv)
            thumb.addView(ImageView(context).apply {
                setImageBitmap(shot)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            })
            thumb.addView(ImageView(context).apply {
                setImageBitmap(icon)
                setPadding(dp(2), dp(2), dp(2), dp(2))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xF2FFFFFF.toInt()) }
                layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.START).apply {
                    leftMargin = dp(5); bottomMargin = dp(5)
                }
            })
        }
        cell.addView(thumb)
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(TextView(context).apply {
            text = item.title
            textSize = 14f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(onSurfaceColor())
            setLineSpacing(dp(1).toFloat(), 1f)
        })
        texts.addView(TextView(context).apply {
            text = url.removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
            textSize = 11.5f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            setTextColor(onSurfaceVariantColor())
            setPadding(0, dp(3), 0, 0)
        })
        if (item.visitedAt > 0) texts.addView(TextView(context).apply {
            text = android.text.format.DateUtils.getRelativeTimeSpanString(
                item.visitedAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
                android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE)
            textSize = 11f
            maxLines = 1
            setTextColor(accentColor())
            setPadding(0, dp(2), 0, 0)
        })
        cell.addView(texts)
        return cell
    }

    /**
     * Vertical feed footer: soft pill that opens the FULL panel (PanelsActivity hosts
     * history & bookmarks) — same intent as MainActivity.openPanel.
     */
    private fun openPanel(panel: String) {
        try {
            context.startActivity(Intent(context, com.zephyr.browser.panels.PanelsActivity::class.java).apply {
                putExtra(com.zephyr.browser.panels.PanelsActivity.EXTRA_PANEL, panel)
                putExtra(com.zephyr.browser.panels.PanelsActivity.EXTRA_INCOGNITO, incognito)
            })
            (context as? android.app.Activity)?.let { act ->
                @Suppress("DEPRECATION")
                act.overridePendingTransition(R.anim.panel_in, R.anim.hold)
            }
        } catch (_: Exception) {}
    }

    /** The last card of a swipe row — the whole list in its panel. */
    private fun moreCard(labelRes: Int, panel: String): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = cardBackground(radius = 20)
        layoutParams = LinearLayout.LayoutParams(dp(96), LinearLayout.LayoutParams.MATCH_PARENT).apply { marginEnd = dp(12) }
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(labelRes)
        setOnClickListener { Anim.press(this); openPanel(panel) }
        val tint = if (incognito) 0xFFEDE7FB.toInt() else accentColor()
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            imageTintList = android.content.res.ColorStateList.valueOf(tint)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(tint and 0x00FFFFFF or 0x24000000) }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        })
        addView(TextView(context).apply {
            text = context.getString(labelRes)
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 2
            setTextColor(tint)
            setPadding(dp(6), dp(8), dp(6), 0)
        })
    }

    private fun feedFooter(labelRes: Int, panel: String): View {
        val btn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(if (incognito) 0x403B2B5E.toInt()
                    else accentColor() and 0x00FFFFFF or 0x14000000.toInt())
            }
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
            setOnClickListener {
                Anim.press(this)
                openPanel(panel)
            }
        }
        btn.addView(TextView(context).apply {
            tag = "accent"
            text = context.getString(labelRes)
            textSize = 12.5f
            maxLines = 1
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            letterSpacing = 0.02f
            setTextColor(if (incognito) 0xFFEDE7FB.toInt() else accentColor())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        btn.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            layoutParams = LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginStart = dp(4) }
            imageTintList = android.content.res.ColorStateList.valueOf(
                if (incognito) 0xFFEDE7FB.toInt() else accentColor())
        })
        return btn
    }

    // ---------------- tile / card views ----------------

    private fun faviconView(url: String, title: String): ImageView {
        val iv = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        iv.setImageBitmap(FaviconLoader.load(context, url, title))
        return iv
    }

    /**
     * Small square tile with favicon + 2-line label (quick access; size configurable).
     * LabelSp / padTopDp / padBottomDp params let the sites-grid variant draw bigger
     * labels with generous padding — defaults keep the look.
     */
    private fun tile(title: String, url: String, iconDp: Int, onLong: () -> Unit, onTap: () -> Unit,
                     labelSp: Float = 11f, padTopDp: Int = 10, padBottomDp: Int = 8, labelLines: Int = 2): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(padTopDp), dp(6), dp(padBottomDp))
            background = cardBackground(radius = 16)
            isClickable = true
            isFocusable = true
            setOnClickListener { onTap() }
            setOnLongClickListener { onLong(); true }
        }
        val iconWrap = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(iconDp), dp(iconDp))
        }
        iconWrap.addView(faviconView(url, title), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ).apply { gravity = Gravity.CENTER })
        col.addView(iconWrap)
        col.addView(TextView(context).apply {
            text = title
            textSize = labelSp
            maxLines = labelLines
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        return col
    }

    private fun addTile(iconDp: Int, textRes: Int, onClick: () -> Unit): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(10), dp(6), dp(8))
            background = cardBackground(radius = 16)
            isClickable = true
            setOnClickListener { onClick() }
        }
        col.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_add)
            layoutParams = LinearLayout.LayoutParams(dp((iconDp * 0.6f).toInt()), dp((iconDp * 0.6f).toInt()))
        })
        col.addView(TextView(context).apply {
            text = context.getString(textRes)
            textSize = 10f
            maxLines = 2
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        return col
    }

    /**
     * Large card with favicon + title + host (recents/bookmarks, Chrome-like thumbnails).
     * FIXED geometry — every card is exactly the same width AND height (1-line-clamped
     * preview strip + 2-line title block + 1-line domain), so a "YouTube" tile can never
     * end up smaller/taller than a "Wikipedia" one.
     */
    private fun card(title: String, url: String, visitedAt: Long = 0L, reorderable: Boolean = false,
                     remove: suspend (com.zephyr.browser.db.AppDb) -> Unit): View =
        withMenu(if (Prefs.homeCardsBig) bigCard(title, url, visitedAt) else smallCard(title, url), url, remove, reorderable)

    private fun withMenu(v: View, url: String, remove: suspend (com.zephyr.browser.db.AppDb) -> Unit,
                         reorderable: Boolean = false): View = v.apply {
        isLongClickable = true
        setOnLongClickListener { cardMenu(it, url, remove, reorderable); true }
    }

    /**  open in a new tab, or delete — the page's visits from history (Recent) or
     *  the bookmark (Bookmarks); the section is rebuilt from the database. */
    private fun cardMenu(anchor: View, url: String, remove: suspend (com.zephyr.browser.db.AppDb) -> Unit,
                         reorderable: Boolean = false) {
        anchor.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        val menu = android.widget.PopupMenu(context, anchor)
        menu.menu.add(0, 1, 0, R.string.bm_open_new_tab)
        // Bookmarks can be put in the user's own order (BookmarkOrderSheet)
        if (reorderable && Prefs.homeBookmarkOrder) menu.menu.add(0, 3, 1, R.string.bm_order_title)
        menu.menu.add(0, 2, 2, R.string.delete)
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> onOpenInNewTab(url)
                3 -> BookmarkOrderSheet.show(context) { reload() }
                2 -> io.launch {
                    try { remove(com.zephyr.browser.db.AppDb.get(context.applicationContext)) } catch (_: Exception) {}
                    withContext(kotlinx.coroutines.Dispatchers.Main) { reload() }
                }
            }
            true
        }
        menu.show()
    }

    /**
     * The page's snapshot across the whole top of the card, the site's icon in
     * a white disc on its corner, then the title in two lines and «site ·
     * when». Without a snapshot (none yet, previews off, private) the top
     * shows the icon large on a tint of the site's own colour.
     */
    private fun bigCard(title: String, url: String, visitedAt: Long, previewDp: Int = 100, compact: Boolean = false): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground(radius = 20)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(148), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(12)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { Anim.press(this); onNavigate(url) }
        }
        val icon = FaviconLoader.load(context, url, title)
        val tint = try {
            // the icon's average colour: the bitmap shrunk to one pixel
            if (icon == null) 0xFF5F6368.toInt()
            else android.graphics.Bitmap.createScaledBitmap(icon, 1, 1, true).getPixel(0, 0) or 0xFF000000.toInt()
        } catch (_: Throwable) { 0xFF5F6368.toInt() }
        val preview = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(previewDp))
            background = GradientDrawable().apply { setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(tint, 0x40)) }
        }
        val bigDp = (previewDp * 0.4f).toInt().coerceIn(20, 48)
        val big = ImageView(context).apply {
            setImageBitmap(icon)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(dp(bigDp), dp(bigDp), Gravity.CENTER)
        }
        preview.addView(big)
        col.addView(preview)
        if (!incognito && Prefs.homeSitePreviews) com.zephyr.browser.SitePreviews.get(url) { shot ->
            if (shot == null || shot.isRecycled) return@get
            preview.removeView(big)
            preview.addView(ImageView(context).apply {
                setImageBitmap(shot)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            })
            preview.addView(ImageView(context).apply {
                setImageBitmap(icon)
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xF2FFFFFF.toInt()) }
                elevation = dp(2).toFloat()
                val badge = if (compact) 18 else 24
                layoutParams = FrameLayout.LayoutParams(dp(badge), dp(badge), Gravity.BOTTOM or Gravity.START).apply {
                    leftMargin = dp(if (compact) 5 else 8); bottomMargin = dp(if (compact) 5 else 8)
                }
            })
        }
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            if (compact) setPadding(dp(6), dp(5), dp(6), dp(6)) else setPadding(dp(10), dp(9), dp(10), dp(10))
        }
        texts.addView(TextView(context).apply {
            text = title
            textSize = if (compact) 11f else 12.5f
            maxLines = if (compact) 1 else 2
            minLines = if (compact) 1 else 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(onSurfaceColor())
            setLineSpacing(dp(1).toFloat(), 1f)
        })
        val host = Urls.domainOf(url)
        texts.addView(TextView(context).apply {
            text = if (visitedAt > 0) host + " · " + android.text.format.DateUtils.getRelativeTimeSpanString(
                visitedAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
                android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE) else host
            textSize = 11f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(onSurfaceVariantColor())
            visibility = if (compact) View.GONE else View.VISIBLE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) }
        })
        col.addView(texts)
        return col
    }

    private fun smallCard(title: String, url: String): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(8))
            background = cardBackground(radius = 18)
            layoutParams = LinearLayout.LayoutParams(dp(112), dp(132)).apply {
                marginEnd = dp(12)
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { Anim.press(this); onNavigate(url) }   // Gentle press feedback
        }
        // fixed-height preview strip with the centered favicon (a mini "screenshot" look)
        val preview = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(54)).apply {
                bottomMargin = dp(8)
            }
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(onSurfaceVariantColor() and 0x00FFFFFF or 0x14000000.toInt())
            }
            clipToOutline = true
        }
        val iv = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        iv.setImageBitmap(FaviconLoader.load(context, url, title))
        preview.addView(iv)
        col.addView(preview)
        // The site's snapshot fills the strip; the favicon shrinks into a badge in
        // the corner
        if (!incognito && Prefs.homeSitePreviews) com.zephyr.browser.SitePreviews.get(url) { shot ->
            if (shot == null || shot.isRecycled) return@get
            preview.addView(ImageView(context).apply {
                setImageBitmap(shot)
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            }, 0)
            iv.layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = dp(5); bottomMargin = dp(5)
            }
            iv.setPadding(dp(2), dp(2), dp(2), dp(2))
            iv.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xF2FFFFFF.toInt())
            }
            iv.elevation = dp(2).toFloat()
        }
        col.addView(TextView(context).apply {
            text = title
            textSize = 12f
            maxLines = 2
            minLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(onSurfaceColor())
            setLineSpacing(dp(2).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(34))
        })
        col.addView(TextView(context).apply {
            text = Urls.domainOf(url)
            textSize = 10f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(onSurfaceVariantColor())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        })
        return col
    }

    // ---------------- styling helpers ----------------

    private fun tintPrivate() {
        val (fg, sub) = if (incognito) 0xFFB7A7DA.toInt() to 0xFFEDE7FB.toInt()
        else onSurfaceVariantColor() to onSurfaceColor()
        fun walk(v: View) {
            // Keep the section accent bar in sync with the mode palette
            if (v.tag == "sectionDot") {
                (v.background as? GradientDrawable)?.setColor(
                    if (incognito) 0xFFB7A7DA.toInt() else accentColor())
            }
            if (v is TextView && v !== searchInput && v.tag != "accent" && v.tag != "clock" && v.tag != "customError") {
                if (v.parent === bookmarksSection && v.tag == "bmEmpty") v.setTextColor(if (incognito) 0xFFB7A7DA.toInt() else sub)
                else if (v.textSize < 13f) v.setTextColor(if (incognito) 0xFFB7A7DA.toInt() else sub)
                else v.setTextColor(if (incognito) 0xFFEDE7FB.toInt() else fg)
            }
            if (v is ImageButton) {
                v.imageTintList = android.content.res.ColorStateList.valueOf(if (incognito) 0xFFB7A7DA.toInt() else sub)
            }
            if (v is ImageView && v.parent is LinearLayout && v.parent !== searchInput.parent) {
                // tint the small add icon; favicons stay un-tinted (colored originals)
                if (v.drawable?.constantState == context.getDrawable(R.drawable.ic_add)?.constantState) {
                    v.imageTintList = android.content.res.ColorStateList.valueOf(if (incognito) 0xFFB7A7DA.toInt() else sub)
                }
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(this)
        // The clock block follows the mode palette (time strong, date subtle)
        if (lastBuiltVariant != HomeStyle.PHOTO) {
            clockTime?.setTextColor(if (incognito) 0xFFEDE7FB.toInt() else onSurfaceColor())
            clockDate?.setTextColor(if (incognito) 0xFFB7A7DA.toInt() else onSurfaceVariantColor())
        }
        searchInput.setTextColor(if (incognito) 0xFFEDE7FB.toInt() else fg)
        searchInput.setHintTextColor(if (incognito) 0x88B7A7DA.toInt() else sub)
        (engineLogo.parent as? LinearLayout)?.background = pillBackground()
    }

    private fun pillBackground(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(24).toFloat()
        if (incognito) {
            setColor(0xFF3B2B5E.toInt())
            setStroke(dp(1), 0xFF6E5A96.toInt())
        } else {
            // Same rule as the tiles — themed surface at high alpha (90%), never
            // hardcoded white
            setColor(if (Prefs.homeBgColor != 0 || Prefs.wallpaperUri.isNotEmpty())
                surfaceColor() and 0x00FFFFFF or 0xE6000000.toInt() else surfaceVariantColor())
            setStroke(dp(1), outlineColor() and 0x00FFFFFF or 0x33000000)
        }
    }

    private fun cardBackground(radius: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radius).toFloat()
        if (incognito) {
            setColor(0x803B2B5E.toInt())
        } else {
            if (Prefs.homeBgColor != 0 || Prefs.wallpaperUri.isNotEmpty()) {
                // NEVER hardcode white — theme surface at ~78% alpha works on light AND
                // dark photos and follows all 12 themes; soft outline for edges.
                setColor(surfaceColor() and 0x00FFFFFF or 0xC7000000.toInt())
            } else {
                setColor(surfaceVariantColor())
            }
        }
    }

    private fun circularRipple(): android.graphics.drawable.Drawable {
        val mask = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33000000) }
        return android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x331A73E8), null, mask)
    }

    /** Theme accent (section markers, feed footer) — matches the omnibox ripple blue. */
    private fun accentColor(): Int = themeColor(R.attr.colorPrimary, 0xFF1A73E8.toInt())

    private fun surfaceColor(): Int = themeColor(android.R.attr.windowBackground, if (incognito) 0xFF241A3D.toInt() else 0xFFFFFFFF.toInt())
    private fun surfaceVariantColor(): Int = themeColor(R.attr.colorSurfaceVariant, 0xFFF1F3F4.toInt())
    private fun onSurfaceColor(): Int = themeColor(R.attr.colorOnSurface, 0xFF202124.toInt())
    private fun onSurfaceVariantColor(): Int = themeColor(R.attr.colorOnSurfaceVariant, 0xFF5F6368.toInt())
    private fun outlineColor(): Int = themeColor(com.google.android.material.R.attr.colorOutline, 0xFF747775.toInt())

    private fun themeColor(attr: Int, fallback: Int): Int = com.zephyr.browser.ThemePalette.overrideFor(context, attr) ?: try {
        val ta = context.theme.obtainStyledAttributes(intArrayOf(attr))
        val c = ta.getColor(0, fallback)
        ta.recycle()
        c
    } catch (_: Exception) { fallback }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    // Variant 5: "Aurora" hub home ----------------
    //
    // Mockup "Zephyr — redesign v2": aurora background, greeting + protection chips,
    // "Continue" card with the page preview, the user's tools in gradient badges,
    // the live download with a progress ring, then the classic feeds. No outlines:
    // cards are separated by a soft tonal fill (dark) or a light shadow (light).

    var onTool: (String) -> Unit = {}
    var onContinue: (Long) -> Unit = {}
    /** (tabId, title, host) of the tab to offer under "Continue", or null. */
    var continueProvider: () -> Triple<Long, String, String>? = { null }
    /** Preview bitmap of that tab (may be null → branded letter tile). */
    var continueThumb: (Long) -> android.graphics.Bitmap? = { null }
    /** Disk fallback — delivers a PRIVATE bitmap on the main thread. */
    var continueThumbAsync: ((Long, (android.graphics.Bitmap?) -> Unit) -> Unit)? = null

    private var hubHello: LinearLayout? = null
    private var hubContinue: LinearLayout? = null
    private var hubTools: LinearLayout? = null
    private var hubDownload: LinearLayout? = null
    private var dlTitle: TextView? = null
    private var dlSub: TextView? = null
    private var dlRing: RingView? = null
    private var dlHandler: android.os.Handler? = null
    private val dlTick = object : Runnable {
        override fun run() {
            if (HomeStyle.isHub(lastBuiltVariant) && isShown) refreshDownloadCard()
            dlHandler?.postDelayed(this, 800L)
        }
    }

    private fun startDlTicker() {
        stopDlTicker()
        dlHandler = android.os.Handler(android.os.Looper.getMainLooper()).also { it.postDelayed(dlTick, 400L) }
    }

    private fun stopDlTicker() {
        dlHandler?.removeCallbacksAndMessages(null)
        dlHandler = null
    }

    private fun isDarkSurface(): Boolean =
        incognito || androidx.core.graphics.ColorUtils.calculateLuminance(surfaceColor()) < 0.4

    private fun usesPlainBg(): Boolean = Prefs.homeBgColor == 0 && Prefs.wallpaperUri.isEmpty()

    /** Soft aurora: three large blurred colour blobs over the theme surface. */
    private fun auroraDrawable(): android.graphics.drawable.Drawable {
        val dark = isDarkSurface()
        val w = resources.displayMetrics.widthPixels.toFloat().coerceAtLeast(600f)
        fun blob(color: Int, alpha: Int, cx: Float, cy: Float, r: Float) = GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            colors = intArrayOf((color and 0x00FFFFFF) or (alpha shl 24), color and 0x00FFFFFF)
            setGradientCenter(cx, cy)
            gradientRadius = r
        }
        val (c1, c2, c3) = auroraPalette(Prefs.auroraStyle)
        return android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.ColorDrawable(surfaceColor()),
            blob(c1, if (dark) 0x66 else 0x2E, 0f, 0f, w * 1.05f),
            blob(c2, if (dark) 0x3A else 0x22, 1f, 0.22f, w * 0.95f),
            blob(c3, if (dark) 0x2A else 0x16, 0.5f, 1.05f, w * 1.1f)
        ))
    }

    /** Aurora palettes (Settings → Home). */
    private fun auroraPalette(style: Int): Triple<Int, Int, Int> = when (style) {
        1 -> Triple(0xFFFF7A3D.toInt(), 0xFFFFC14D.toInt(), 0xFFE83E8C.toInt())   // sunset
        2 -> Triple(0xFF1C8FE0.toInt(), 0xFF14C8B4.toInt(), 0xFF4F5BFF.toInt())   // ocean
        3 -> Triple(0xFF11A37F.toInt(), 0xFF9BD34D.toInt(), 0xFF0FA3A3.toInt())   // forest
        4 -> Triple(0xFFD6409F.toInt(), 0xFF00E5FF.toInt(), 0xFF7A4DFF.toInt())   // neon
        5 -> Triple(0xFF8A90A6.toInt(), 0xFF5D637A.toInt(), 0xFFB0B5C6.toInt())   // mono
        else -> Triple(accentColor(), 0xFF14C8B4.toInt(), 0xFFFF50AA.toInt())     // aurora
    }

    /** Called from applyBackground(): aurora only for the hub on a plain (non-photo) background. */
    private fun applyAuroraIfHub() {
        if (incognito || !usesPlainBg() || !HomeStyle.isHub(currentVariant()) || Prefs.auroraStyle == 6) return
        bgColorView.background = auroraDrawable()
    }

    /** Hub card: tonal glass on dark, white + soft shadow on light; old style over photos. */
    private fun hubCardBg(radius: Int): GradientDrawable {
        if (incognito || !usesPlainBg()) return cardBackground(radius)
        return GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat()
            setColor(if (isDarkSurface()) 0x12FFFFFF else
                androidx.core.graphics.ColorUtils.blendARGB(surfaceColor(), 0xFFFFFFFF.toInt(), 0.85f))
        }
    }

    private fun applyCardShadow(v: View) {
        if (incognito || !usesPlainBg() || isDarkSurface()) { v.elevation = 0f; return }
        v.elevation = dp(2).toFloat()
        v.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            v.outlineSpotShadowColor = 0x33141830
            v.outlineAmbientShadowColor = 0x22141830
        }
    }

    private fun hubCard(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = hubCardBg(22)
        applyCardShadow(this)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(14) }
    }

    private fun hubTextColor(): Int = if (incognito) 0xFFEDE7FB.toInt() else onSurfaceColor()
    private fun hubSubColor(): Int = if (incognito) 0xFFB7A7DA.toInt() else onSurfaceVariantColor()
    private fun accent2(): Int = 0xFF14C8B4.toInt()

    /** Gradient-filled text span (accent → teal) for the greeting's last word. */
    private class GradientSpan(private val c1: Int, private val c2: Int) :
        android.text.style.CharacterStyle(), android.text.style.UpdateAppearance {
        override fun updateDrawState(tp: android.text.TextPaint) {
            tp.shader = android.graphics.LinearGradient(0f, 0f, tp.textSize * 5f, 0f, c1, c2,
                android.graphics.Shader.TileMode.CLAMP)
        }
    }

    /** Uppercase section label used by the hub. */
    private fun hubLabel(text: String, action: String? = null, onAction: (() -> Unit)? = null): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(20) }
            addView(TextView(context).apply {
                this.text = text.uppercase()
                textSize = 12f
                letterSpacing = 0.07f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                tag = "accent"
                setTextColor(hubSubColor())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (action != null) addView(TextView(context).apply {
                this.text = action
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                tag = "accent"
                setTextColor(if (incognito) 0xFFB7A7DA.toInt() else accentColor())
                setPadding(dp(8), dp(4), dp(4), dp(4))
                setOnClickListener { onAction?.invoke() }
            })
        }

    /**
     * Adds the hub blocks: «Aurora» goes hello → continue → tools → download →
     * sites → feeds; «Hub» puts the search and the sites right under the hello.
     */
    private fun addHubViews(withSearch: Boolean) {
        contentColumn.addView(privateBanner)
        if (hubHello == null) hubHello = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(2), dp(4), 0)
        }
        if (hubContinue == null) hubContinue = hubCard().apply { visibility = View.GONE }
        if (hubDownload == null) hubDownload = buildDownloadCard()
        if (hubTools == null) hubTools = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        contentColumn.addView(hubHello)
        if (withSearch) {
            setSearchTopMargin(16)
            contentColumn.addView(searchPill)
            contentColumn.addView(quickSection)
        }
        contentColumn.addView(hubContinue)
        contentColumn.addView(hubTools)
        contentColumn.addView(hubDownload)
        if (!withSearch) contentColumn.addView(quickSection)
        contentColumn.addView(recentsSection)
        contentColumn.addView(bookmarksSection)
    }

    private fun rebuildHub() {
        if (!HomeStyle.isHub(lastBuiltVariant)) return
        applyAuroraIfHub()
        rebuildHello()
        rebuildContinueCard()
        rebuildToolsGrid()
        hubDownload?.let { it.background = hubCardBg(22); applyCardShadow(it) }
        refreshDownloadCard()
    }

    private fun rebuildHello() {
        val box = hubHello ?: return
        box.removeAllViews()
        box.visibility = if (incognito) View.GONE else View.VISIBLE
        if (incognito) return
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val greet = context.getString(when (h) {
            in 5..11 -> R.string.home_greet_morning
            in 12..16 -> R.string.home_greet_day
            in 17..22 -> R.string.home_greet_evening
            else -> R.string.home_greet_night
        })
        val sp = android.text.SpannableString(greet)
        val cut = greet.lastIndexOf(' ').let { if (it < 0) 0 else it + 1 }
        sp.setSpan(GradientSpan(accentColor(), accent2()), cut, greet.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        box.addView(TextView(context).apply {
            text = sp
            textSize = 26f
            tag = "accent"
            letterSpacing = -0.02f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            setTextColor(hubTextColor())
        })
        val chips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        // ONE protection chip (status + counter) → protection settings, and a
        // weather chip next to it → the forecast.
        val on = Prefs.adBlockMode > 0
        val blocked = Prefs.blockedTotal
        val protText = if (on && blocked > 0)
            context.getString(R.string.home_protect_on) + " · " + java.text.NumberFormat.getIntegerInstance().format(blocked)
        else context.getString(if (on) R.string.home_protect_on else R.string.home_protect_off)
        chips.addView(chip(protText, dotColor = if (on) 0xFF2EE6A0.toInt() else 0xFFFF7B6B.toInt()) { onTool("privacy") })
        if (Prefs.homeWeather) {
            val wChip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            chips.addView(wChip)
            fun showWeather(w: com.zephyr.browser.Weather.Now?) {
                wChip.removeAllViews()
                if (w == null) return
                val label = (w.icon + " " + w.temp + if (w.place.isNotEmpty()) "  " + w.place else "").trim()
                wChip.addView(chip(label) { openWeather(w) })
            }
            watchWeather(wChip) { showWeather(it) }
        }
        box.addView(android.widget.HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        })
    }

    private fun chip(text: String, dotColor: Int = 0, iconRes: Int = 0, click: () -> Unit): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(5), dp(11), dp(5))
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat()
                setColor(if (isDarkSurface()) 0x16FFFFFF else
                    (accentColor() and 0x00FFFFFF) or 0x14000000)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
            isClickable = true
            setOnClickListener { click() }
            if (dotColor != 0) addView(View(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dotColor) }
                layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply { marginEnd = dp(6) }
            })
            if (iconRes != 0) addView(ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = android.content.res.ColorStateList.valueOf(hubTextColor())
                layoutParams = LinearLayout.LayoutParams(dp(13), dp(13)).apply { marginEnd = dp(5) }
            })
            addView(TextView(context).apply {
                this.text = text
                textSize = 12f
                tag = "accent"
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(hubTextColor())
            })
        }

    private fun gradientBg(radius: Int, c1: Int, c2: Int) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(c1, c2)).apply {
            cornerRadius = dp(radius).toFloat()
        }

    private companion object {
        /** Size of the «Continue» preview. */
        const val THUMB_W = 104
        const val THUMB_H = 78
        const val FOCUS_SITES = 4
        const val PHOTO_SITES = 5
        const val ZEN_SITES = 4
        const val PULT_COLUMNS = 4
        const val PULT_PLATE = 48
        const val PULT_RECENTS = 5
        const val WEATHER_REFRESH_MS = 15 * 60 * 1000L
    }

    private fun rebuildContinueCard() {
        val card = hubContinue ?: return
        card.removeAllViews()
        card.background = hubCardBg(22)
        applyCardShadow(card)
        val info = try { continueProvider() } catch (_: Exception) { null }
        if (info == null) { card.visibility = View.GONE; return }
        val (id, title, host) = info
        card.visibility = View.VISIBLE
        card.setPadding(dp(10), dp(10), dp(12), dp(10))
        card.isClickable = true
        card.foreground = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x22888888), null,
            GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(0xFF000000.toInt()) })
        card.setOnClickListener { onContinue(id) }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

        val thumbBox = android.widget.FrameLayout(context).apply {
            background = gradientBg(14, 0xFF26305A.toInt(), 0xFF4A3590.toInt())
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(THUMB_W), dp(THUMB_H))
        }
        // («Canvas: trying to use a recycled bitmap»): the tab's thumbnail is
        // recycled when a new capture replaces it — the card used to draw that
        // same object. It now owns a small private copy.
        val bmp = try {
            continueThumb(id)?.takeIf { !it.isRecycled }?.let { src ->
                val w = dp(THUMB_W * 2).coerceAtMost(src.width)
                val h = (src.height * w.toFloat() / src.width.coerceAtLeast(1)).toInt().coerceAtLeast(1)
                android.graphics.Bitmap.createScaledBitmap(src, w, h, true).let { if (it === src) src.copy(src.config ?: android.graphics.Bitmap.Config.ARGB_8888, false) else it }
            }
        } catch (_: Exception) { null }
        fun thumbView(b: android.graphics.Bitmap) = ImageView(context).apply {
            setImageBitmap(b)
            scaleType = ImageView.ScaleType.MATRIX
            val s = dp(THUMB_W).toFloat() / b.width.coerceAtLeast(1)
            imageMatrix = android.graphics.Matrix().apply { setScale(s, s) }
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT)
        }
        if (bmp != null && !bmp.isRecycled) {
            thumbBox.addView(thumbView(bmp))
        } else {
            // No preview in memory (after a restart / an evicted tab) → the one
            // saved on disk replaces the letter as soon as it is decoded
            continueThumbAsync?.invoke(id) { disk ->
                if (disk != null && !disk.isRecycled && thumbBox.isAttachedToWindow) {
                    thumbBox.removeAllViews()
                    thumbBox.addView(thumbView(disk))
                }
            }
            thumbBox.addView(TextView(context).apply {
                text = (host.firstOrNull() ?: 'Z').uppercaseChar().toString()
                textSize = 22f
                tag = "accent"
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(0xFFFFFFFF.toInt())
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT)
            })
        }
        row.addView(thumbBox)

        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(12); marginEnd = dp(10) }
        }
        col.addView(TextView(context).apply {
            text = context.getString(R.string.home_continue).uppercase()
            textSize = 11f; letterSpacing = 0.07f
            tag = "accent"
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(if (incognito) 0xFFB7A7DA.toInt() else accentColor())
        })
        col.addView(TextView(context).apply {
            text = title.ifBlank { host }
            textSize = 15f; maxLines = 1
            tag = "accent"
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(hubTextColor())
            setPadding(0, dp(3), 0, 0)
        })
        col.addView(TextView(context).apply {
            text = host; textSize = 12.5f; maxLines = 1
            tag = "accent"
            setTextColor(hubSubColor())
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(col)
        row.addView(android.widget.FrameLayout(context).apply {
            background = gradientBg(12, accentColor(), accent2())
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_forward)
                imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                layoutParams = android.widget.FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)
            })
        })
        card.addView(row)
    }

    /** Gradient pair per tool icon: a lighter top-left tone of the stable badge hue. */
    private fun badgePair(iconRes: Int): Pair<Int, Int> {
        val c = com.zephyr.browser.settings.SettingsUi.badgeColor(iconRes)
        return androidx.core.graphics.ColorUtils.blendARGB(c, 0xFFFFFFFF.toInt(), 0.22f) to c
    }

    private fun rebuildToolsGrid() {
        val sec = hubTools ?: return
        sec.removeAllViews()
        sec.addView(hubLabel(context.getString(R.string.home_tools), context.getString(R.string.home_tools_change)) {
            HomeToolsEditor.show(context) { rebuildToolsGrid() }
        })
        val tools = HomeTools.selected()
        // Both are settings now
        val cols = Prefs.homeToolsColumns
        val round = Prefs.homeToolsRound
        // The translucent plate behind each tool can be a circle around the icon
        val plateRound = Prefs.homeToolsPlateRound
        // The plate is sized from the column and the icon from the plate, with a
        // margin that shrinks with it — at 10 per row the plate hugs the icon
        // instead of framing a dot
        val cellDp = (resources.displayMetrics.widthPixels / resources.displayMetrics.density - 32f) / cols
        val plateW = cellDp - 8f                                 // the cell's 4 dp margins
        val plateD = plateW.coerceAtMost(78f)                    // a round plate's diameter
        val inset = ((if (plateRound) plateD else plateW) * 0.16f).coerceIn(3f, 13f)
        val badge = ((if (plateRound) plateD else plateW) - 2 * inset).toInt().coerceIn(14, 52)
        val glyph = badge / 2
        // too narrow for a readable word: the icon alone (its name stays for TalkBack)
        val showLabel = cellDp >= 44f
        val labelSize = when { cellDp >= 80f -> 12.5f; cellDp >= 60f -> 11.5f; else -> 10f }
        var row: LinearLayout? = null
        var n = 0
        fun cell(iconRes: Int, label: String, click: () -> Unit): View {
            val c = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                if (plateRound) {
                    // the plate is drawn around the icon below; the cell itself is bare
                    setPadding(dp(0), dp(6), dp(0), dp(4))
                    foreground = android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(0x22888888), null, null)
                } else {
                    background = hubCardBg((plateW * 0.24f).toInt().coerceIn(8, 20))
                    applyCardShadow(this)
                    setPadding(0, dp(inset.toInt()), 0, dp(inset.toInt()))
                    foreground = android.graphics.drawable.RippleDrawable(
                        android.content.res.ColorStateList.valueOf(0x22888888), null,
                        GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xFF000000.toInt()) })
                }
                setOnClickListener { click() }
                contentDescription = label
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                }
            }
            val (c1, c2) = badgePair(iconRes)
            val icon = android.widget.FrameLayout(context).apply {
                background = gradientBg(badge / 3, c1, c2).apply { if (round) shape = GradientDrawable.OVAL }
                addView(ImageView(context).apply {
                    setImageResource(iconRes)
                    imageTintList = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
                    layoutParams = android.widget.FrameLayout.LayoutParams(dp(glyph), dp(glyph), Gravity.CENTER)
                })
            }
            if (plateRound) {
                // never wider than the column (10 per row leaves ~30 dp)
                val plate = plateD.toInt()
                c.addView(android.widget.FrameLayout(context).apply {
                    background = hubCardBg(plate / 2).apply { shape = GradientDrawable.OVAL }
                    applyCardShadow(this)
                    layoutParams = LinearLayout.LayoutParams(dp(plate), dp(plate))
                    addView(icon, android.widget.FrameLayout.LayoutParams(dp(badge), dp(badge), Gravity.CENTER))
                })
            } else {
                c.addView(icon, LinearLayout.LayoutParams(dp(badge), dp(badge)))
            }
            c.addView(TextView(context).apply {
                text = label; textSize = labelSize; maxLines = 1; gravity = Gravity.CENTER
                visibility = if (showLabel) View.VISIBLE else View.GONE
                tag = "accent"
                ellipsize = android.text.TextUtils.TruncateAt.END
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(hubTextColor())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(if (plateRound) 5 else 7) }
            })
            return c
        }
        fun place(v: View) {
            if (n % cols == 0) {
                row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    setPadding(dp(-4), 0, dp(-4), 0)
                }
                sec.addView(row)
            }
            row?.addView(v)
            n++
        }
        // no "Add" tile: "Edit" in the section label opens the same editor
        for (t in tools) place(cell(t.icon, context.getString(t.label)) { onTool(t.id) })
        // pad the last row so tiles keep their column width
        while (n % cols != 0) place(View(context).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(1), 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        })
    }

    /** Circular progress ring with the percentage in the middle (indeterminate = spinning arc). */
    private inner class RingView(ctx: Context) : View(ctx) {
        var fraction = -1f
            set(v) { field = v; invalidate() }
        private val track = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; strokeWidth = dp(4).toFloat()
        }
        private val arc = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE; strokeWidth = dp(4).toFloat()
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
        private val txt = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            textSize = 11f * resources.displayMetrics.scaledDensity
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        private val rect = android.graphics.RectF()
        private var spin = 0f
        override fun onDraw(c: android.graphics.Canvas) {
            val sw = arc.strokeWidth
            rect.set(sw / 2, sw / 2, width - sw / 2, height - sw / 2)
            track.color = if (isDarkSurface()) 0x1AFFFFFF else 0x14000000
            c.drawOval(rect, track)
            arc.shader = android.graphics.SweepGradient(width / 2f, height / 2f,
                intArrayOf(accentColor(), accent2(), accentColor()), null)
            txt.color = hubTextColor()
            if (fraction < 0f) {
                spin = (spin + 9f) % 360f
                c.drawArc(rect, spin - 90f, 90f, false, arc)
                postInvalidateOnAnimation()
            } else {
                c.drawArc(rect, -90f, 360f * fraction.coerceIn(0f, 1f), false, arc)
                val y = height / 2f - (txt.descent() + txt.ascent()) / 2f
                c.drawText("${(fraction * 100).toInt()}%", width / 2f, y, txt)
            }
        }
    }

    private fun buildDownloadCard(): LinearLayout = hubCard().apply {
        visibility = View.GONE
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        isClickable = true
        setOnClickListener { onTool("downloads") }
        dlRing = RingView(context).apply { layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)) }
        addView(dlRing)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(12) }
        }
        dlTitle = TextView(context).apply {
            textSize = 14.5f
            tag = "accent"
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        dlSub = TextView(context).apply {
            textSize = 12.5f
            tag = "accent"
            maxLines = 1
            setPadding(0, dp(2), 0, 0)
        }
        col.addView(dlTitle); col.addView(dlSub)
        addView(col)
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            imageTintList = android.content.res.ColorStateList.valueOf(onSurfaceVariantColor())
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        })
    }

    /** Polls the download engine and shows the active transfer (name, %, size) — hidden when idle. */
    private fun refreshDownloadCard() {
        val card = hubDownload ?: return
        io.launch {
            val rows = try {
                com.zephyr.browser.db.AppDb.get(context.applicationContext).downloadDao().running()
            } catch (_: Exception) { emptyList() }
            var shown: com.zephyr.browser.db.DownloadEntry? = null
            var live: DownloadEngine.Live? = null
            var count = 0
            for (r in rows) {
                val l = DownloadEngine.progressOf(r.id) ?: continue
                count++
                if (shown == null || (live?.waiting == true && !l.waiting)) { shown = r; live = l }
            }
            withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (shown == null || live == null) { card.visibility = View.GONE; return@withContext }
                card.visibility = View.VISIBLE
                val total = if (live.total > 0) live.total else shown.totalBytes
                val done = live.downloaded
                val sizeFmt = { b: Long -> android.text.format.Formatter.formatFileSize(context, b) }
                val more = if (count > 1) "  ·  " + context.getString(R.string.home_dl_more, count - 1) else ""
                dlTitle?.text = shown.fileName.ifBlank { context.getString(R.string.dl_title) }
                dlTitle?.setTextColor(hubTextColor())
                dlSub?.setTextColor(hubSubColor())
                if (total > 0) {
                    dlRing?.fraction = (done.toDouble() / total).coerceIn(0.0, 1.0).toFloat()
                    dlSub?.text = sizeFmt(done) + " / " + sizeFmt(total) + more
                } else {
                    dlRing?.fraction = -1f
                    dlSub?.text = (if (live.waiting && live.reason.isNotEmpty()) live.reason else sizeFmt(done)) + more
                }
            }
        }
    }
}
