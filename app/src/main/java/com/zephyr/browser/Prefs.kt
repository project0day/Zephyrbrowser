package com.zephyr.browser

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val Context.dataStore by preferencesDataStore(name = "zephyr_prefs")

/** App preferences: DataStore persistence + synchronous snapshot for UI/chromium threads. */
object Prefs {

    private object K {
        val engine = stringPreferencesKey("engine_id")
        val customEngineName = stringPreferencesKey("custom_engine_name")
        val customEngineUrl = stringPreferencesKey("custom_engine_url")
        val customEngines = stringPreferencesKey("custom_engines")
        val theme = intPreferencesKey("theme_id")
        val homeBgColor = intPreferencesKey("home_bg_color")
        val homeBgColor2 = intPreferencesKey("home_bg_color2")
        val homeBgAngle = intPreferencesKey("home_bg_angle")
        val wallpaperUri = stringPreferencesKey("wallpaper_uri")
        val homePhotoEvery = intPreferencesKey("home_photo_every")
        val homePhotoAt = longPreferencesKey("home_photo_at")
        val homeQuick = booleanPreferencesKey("home_quick")
        val homeRecents = booleanPreferencesKey("home_recents")
        val homeBookmarks = booleanPreferencesKey("home_bookmarks")
        val homeSearchBar = booleanPreferencesKey("home_search_bar")
        val homeTileSize = intPreferencesKey("home_tile_size")          // 0 small 1 medium 2 large
        val homeGridColumns = intPreferencesKey("home_grid_columns")    // 4 | 5 | 6
        val homeToolsColumns = intPreferencesKey("home_tools_columns")  // 1..10
        val homeFeedCount = intPreferencesKey("home_feed_count")        // FEED_COUNT_MIN..MAX
        val homeFeedColumns = intPreferencesKey("home_feed_columns")    // FEED_COLUMNS_MIN..MAX
        val homeToolsRound = booleanPreferencesKey("home_tools_round")
        val homeToolsPlateRound = booleanPreferencesKey("home_tools_plate_round")
        val payAutofill = booleanPreferencesKey("pay_autofill")
        val toolbarActions = stringPreferencesKey("toolbar_actions")
        val barLayout = stringPreferencesKey("bar_layout")
        val openInApps = intPreferencesKey("open_in_apps")              // 0 ask 1 never 2 always
        val appLinkAlways = stringSetPreferencesKey("applink_always")
        val appLinkNever = stringSetPreferencesKey("applink_never")
        val adBlockMode = intPreferencesKey("adblock_mode")             // 0 off 1 basic 2 balanced 3 strict
        val adBlockWhitelist = stringSetPreferencesKey("adblock_whitelist")
        val blockedTotal = longPreferencesKey("blocked_total")
        val blockedToday = longPreferencesKey("blocked_today")
        val blockedDay = intPreferencesKey("blocked_day")
        val jsEnabled = booleanPreferencesKey("js_enabled")
        val cookiesEnabled = booleanPreferencesKey("cookies_enabled")
        val thirdPartyCookies = booleanPreferencesKey("third_party_cookies")
        val imagesEnabled = booleanPreferencesKey("images_enabled")
        val popupsEnabled = booleanPreferencesKey("popups_enabled")
        val blockWebRTC = booleanPreferencesKey("block_webrtc")
        val alwaysIncognito = booleanPreferencesKey("always_incognito")
        val desktopDefault = booleanPreferencesKey("desktop_default")
        val restoreTabs = booleanPreferencesKey("restore_tabs")
        val pageAppearance = intPreferencesKey("page_appearance")       // PageTheme ids (0 system 1 light 2 dark 3 sepia 4 gray 5 contrast 6..11)
        val pageCustomBg = intPreferencesKey("page_custom_bg")
        val pageCustomFg = intPreferencesKey("page_custom_fg")
        val proxyType = intPreferencesKey("proxy_type")                 // 0 none 1 http 2 orbot 3 i2p
        val proxyHost = stringPreferencesKey("proxy_host")
        val proxyPort = intPreferencesKey("proxy_port")
        val language = stringPreferencesKey("language")                 // system|ru|en|fr
        val uaMode = intPreferencesKey("ua_mode")                       // 0 system 1 mobile 2 desktop 3 custom
        val customUa = stringPreferencesKey("custom_ua")
        val doNotTrack = booleanPreferencesKey("do_not_track")
        val pinHash = stringPreferencesKey("pin_hash")
        val pinSalt = stringPreferencesKey("pin_salt")
        val useBiometrics = booleanPreferencesKey("use_biometrics")
        val savePasswords = booleanPreferencesKey("save_passwords")
        val autofillEnabled = booleanPreferencesKey("autofill_enabled")
        // Per-site save modes — entries like "https://site.com=always" / "=never"
        val passwordSiteModes = stringSetPreferencesKey("password_site_modes")
        // Vault auto-lock (seconds; 0 = lock on leaving the panel) + custom accent color
        val vaultAutolock = intPreferencesKey("vault_autolock")
        val customAccent = intPreferencesKey("custom_accent")
        val clipboardClear = booleanPreferencesKey("clipboard_clear")
        // Edge-swipe navigation gestures + data backup
        val edgeGestures = booleanPreferencesKey("edge_gestures")
        val searchSuggestions = booleanPreferencesKey("search_suggestions")
        val suggestZero = booleanPreferencesKey("suggest_zero")
        val suggestInline = booleanPreferencesKey("suggest_inline")
        val suggestTabs = booleanPreferencesKey("suggest_tabs")
        val closedTabUndo = booleanPreferencesKey("closed_tab_undo")
        val scriptAutoUpdate = booleanPreferencesKey("script_auto_update")
        val scriptUpdateAt = longPreferencesKey("script_update_at")
        // YouTube ad-block (JS skip/hide), bookmarks view mode (0 list 1 grid),
        // main-menu horizontal tile + vertical row ordering (comma-separated action ids)
        val youtubeAdBlock = booleanPreferencesKey("youtube_ad_block")
        // speed: see Net and SpeedEngine
        val quicRequests = booleanPreferencesKey("quic_requests")
        // site settings defaults ("LOCATION=-1,CAMERA=0"), see SiteDefaults
        val siteDefaults = stringPreferencesKey("site_defaults")
        val speedWarmUp = booleanPreferencesKey("speed_warm_up")
        val speedPreconnect = booleanPreferencesKey("speed_preconnect")
        val speedPrerender = booleanPreferencesKey("speed_prerender")
        // SponsorBlock category toggles (which in-video segments to auto-skip)
        val sbSponsor = booleanPreferencesKey("sb_sponsor")
        val sbSelfpromo = booleanPreferencesKey("sb_selfpromo")
        val sbInteraction = booleanPreferencesKey("sb_interaction")
        val sbIntro = booleanPreferencesKey("sb_intro")
        val bmViewMode = intPreferencesKey("bm_view_mode")
        val menuTilesOrder = stringPreferencesKey("menu_tiles_order")
        val menuRowsOrder = stringPreferencesKey("menu_rows_order")
        val firstRunDone = booleanPreferencesKey("first_run_done")
        val saveTabs = stringPreferencesKey("save_tabs")
        // Built-in DNS selection + leak protection + VPN list sort
        val dnsProvider = intPreferencesKey("dns_provider")          // index into DnsCatalog (0 = system)
        val dnsCustomIp = stringPreferencesKey("dns_custom_ip")
        val dnsProtocol = intPreferencesKey("dns_protocol")          // 0 plain 1 DoT 2 DoH
        val dnsLeakProtection = booleanPreferencesKey("dns_leak_protection")
        val dnsPrivateMode = booleanPreferencesKey("dns_private_mode")
        val vpnSortMode = intPreferencesKey("vpn_sort_mode")         // 0 name 1 date
        // Pull-to-refresh + gesture shortcuts + night schedule + backup scope
        val pullToRefresh = booleanPreferencesKey("pull_to_refresh")
        val omniboxSwipeRefresh = booleanPreferencesKey("omnibox_swipe_refresh")
        val doubleTapScroll = booleanPreferencesKey("double_tap_scroll")
        val videoSniffer = booleanPreferencesKey("video_sniffer")
        val nightSchedule = booleanPreferencesKey("night_schedule")
        val nightStart = intPreferencesKey("night_start")             // minutes of day
        val nightEnd = intPreferencesKey("night_end")                 // minutes of day
        val nightActive = booleanPreferencesKey("night_active")       // schedule currently engaged
        val nightSavedTheme = intPreferencesKey("night_saved_theme")
        val nightSavedAppearance = intPreferencesKey("night_saved_appearance")
        val backupInclude = stringSetPreferencesKey("backup_include") // bm|quick|history|settings|vpn
        val autoBackup = booleanPreferencesKey("auto_backup")
        val lastBackupAt = longPreferencesKey("last_backup_at")
        // One-time menu migration flag (offline rows appended for existing installs)
        val menuV176Done = booleanPreferencesKey("menu_v176_done")
        val menuV1754Done = booleanPreferencesKey("menu_v1754_done")
        val menuV1771Done = booleanPreferencesKey("menu_v1771_done")
        // Download manager + Files v2 + dismissable hint banners
        val downloadDirUri = stringPreferencesKey("download_dir_uri")
        val filesGrid = booleanPreferencesKey("files_grid")
        val filesSort = intPreferencesKey("files_sort")              // 0 name 1 new 2 old 3 size 4 type
        val dismissedHints = stringSetPreferencesKey("dismissed_hints")
        val menuV178Done = booleanPreferencesKey("menu_v178_done")
        val menuV1731Done = booleanPreferencesKey("menu_v1731_done")
        // Files zoom, home feed direction, download scheduler (Wi-Fi only /
        // night-only window), payments gate
        val filesZoom = intPreferencesKey("files_zoom")               // 0..3
        val homeFeedMode = intPreferencesKey("home_feed_mode")        // 0 horizontal 1 vertical grid
        val dmWifiOnly = booleanPreferencesKey("dm_wifi_only")
        val dmNightOnly = booleanPreferencesKey("dm_night_only")
        val paymentsGate = booleanPreferencesKey("payments_gate")

        // User-reorderable Files tabs (stored as CSV of tab ids, e.g. "2,0,1"
        // = Storage first) + home page variant (0 standard, 1 minimal, 2 clock,
        // 3 sites grid, 4 custom page) and the custom page URL/path.
        val filesTabOrder = stringPreferencesKey("files_tab_order")   // "0,1,2" default
        val filesOverview = booleanPreferencesKey("files_overview")
        val filesMultiSelect = booleanPreferencesKey("files_multi_select")
        val tabsOpenAtCurrent = booleanPreferencesKey("tabs_open_at_current")
        val backToApp = booleanPreferencesKey("back_to_app")
        val backToPanel = booleanPreferencesKey("back_to_panel")
        val homeBookmarkOrder = booleanPreferencesKey("home_bookmark_order")
        val translateBar = booleanPreferencesKey("translate_bar")
        val selTranslate = booleanPreferencesKey("sel_translate")
        val translateLang = stringPreferencesKey("translate_lang")
        val aiFlatAnswers = booleanPreferencesKey("ai_flat_answers")
        val menuSmart = booleanPreferencesKey("menu_smart")
        val customTabs = booleanPreferencesKey("custom_tabs")
        val webDebug = booleanPreferencesKey("web_debug")
        val menuUsage = stringPreferencesKey("menu_usage")
        val aiTypewriter = booleanPreferencesKey("ai_typewriter")
        val colorSheet = booleanPreferencesKey("color_sheet")
        val recentColors = stringPreferencesKey("recent_colors")
        val adblockScreenV2 = booleanPreferencesKey("adblock_screen_v2")
        val homeVariant = intPreferencesKey("home_variant")            // a HomeStyle id
        val homeTools = stringPreferencesKey("home_tools")             // CSV of tool ids shown on the hub home
        val menuStyle = intPreferencesKey("menu_style")                // 0 compact list (Kiwi-like), 1 full screen
        val menuCustom = stringPreferencesKey("menu_custom")           // JSON array of user menu items
        val homeV2Seen = booleanPreferencesKey("home_v2_seen")         // One-time switch to the Aurora home
        val homeWeather = booleanPreferencesKey("home_weather")       // weather chip on the Aurora home
        val auroraStyle = intPreferencesKey("aurora_style")           // 0 aurora 1 sunset 2 ocean 3 forest 4 neon 5 mono 6 off
        val weatherCity = stringPreferencesKey("weather_city")       // "" = auto (by network address)
        val navBarStyle = intPreferencesKey("nav_bar_style")         // NAV_*
        val navHaze = booleanPreferencesKey("nav_haze")
        val navHazeStrength = intPreferencesKey("nav_haze_strength")
        val floatingBar = booleanPreferencesKey("floating_bar")
        val topHazeStrength = intPreferencesKey("top_haze_strength")
        val homeSitePreviews = booleanPreferencesKey("home_site_previews") // site snapshots on home cards
        val homeCardsBig = booleanPreferencesKey("home_cards_big")
        val incognitoWallpaper = booleanPreferencesKey("incognito_wallpaper")
        val bgPlayback = booleanPreferencesKey("bg_playback")
        val autoPip = booleanPreferencesKey("auto_pip")
        val cookieBanners = intPreferencesKey("cookie_banners")
        val tabSleep = booleanPreferencesKey("tab_sleep")
        val tabSleepMinutes = intPreferencesKey("tab_sleep_minutes")
        val crashRestore = booleanPreferencesKey("crash_restore")
        val instantBack = booleanPreferencesKey("instant_back")
        val tabAnimations = booleanPreferencesKey("tab_animations")
        val siteColor = booleanPreferencesKey("site_color")
        val progressGlow = booleanPreferencesKey("progress_glow")
        val progressRing = booleanPreferencesKey("progress_ring")
        val sslQuietSub = booleanPreferencesKey("ssl_quiet_subresources")
        val actionSheets = booleanPreferencesKey("action_sheets_v2")
        val dlSummary = booleanPreferencesKey("dl_summary")
        val dlGroupDays = booleanPreferencesKey("dl_group_days")
        val haptics = booleanPreferencesKey("haptics")
        val homeCustomUrl = stringPreferencesKey("home_custom_url")
        // Bottom search bar + AI Assistant settings
        val bottomSearchBar = booleanPreferencesKey("bottom_search_bar")
        val aiApiKey = stringPreferencesKey("ai_api_key")
        val aiEndpoint = stringPreferencesKey("ai_endpoint")
        val aiModel = stringPreferencesKey("ai_model")
        val aiPrompt = stringPreferencesKey("ai_prompt")
        // Multi-model support — JSON array of AI profiles + active index
        val aiProfiles = stringPreferencesKey("ai_profiles")
        val aiActiveProfile = intPreferencesKey("ai_active_profile")
        // Generation tuning + usage readout
        val aiTemperature = intPreferencesKey("ai_temperature")     // 0..200 = 0.00..2.00
        val aiMaxTokens = intPreferencesKey("ai_max_tokens")
        val aiHistoryDepth = intPreferencesKey("ai_history_depth")  // turns sent back
        val aiShowUsage = booleanPreferencesKey("ai_show_usage")
        val aiStreaming = booleanPreferencesKey("ai_streaming")
        val aiSendPageContext = booleanPreferencesKey("ai_send_page_context")
        val aiWebAccess = booleanPreferencesKey("ai_web_access")
        // Remote agent pairing
        val agentCode = stringPreferencesKey("agent_code")
        val agentServer = stringPreferencesKey("agent_server")
        val agentTimeoutSec = intPreferencesKey("agent_timeout_sec")
        val agentFallback = booleanPreferencesKey("agent_fallback")
        // Swarm — which profiles answer, and how they cooperate
        val swarmEnabled = booleanPreferencesKey("swarm_enabled")
        val swarmMembers = stringSetPreferencesKey("swarm_members")
        val swarmMode = intPreferencesKey("swarm_mode")
        // What the assistant is allowed to DO
        val aiToolsPage = booleanPreferencesKey("ai_tools_page")
        val aiToolsBrowser = booleanPreferencesKey("ai_tools_browser")
        val aiToolsData = booleanPreferencesKey("ai_tools_data")
        val aiTrustActions = booleanPreferencesKey("ai_trust_actions")
        val aiToolsModels = booleanPreferencesKey("ai_tools_models")
        val aiToolsDesign = booleanPreferencesKey("ai_tools_design")
        // Writing code + tasks
        val aiToolsWrite = booleanPreferencesKey("ai_tools_write")
        val aiWriteAnywhere = booleanPreferencesKey("ai_write_anywhere")
        val aiToolsTasks = booleanPreferencesKey("ai_tools_tasks")
        /** How many months the Tasks calendar shows at once. */
        val tasksSpan = intPreferencesKey("tasks_span")
        /** What the burn button wipes, and whether it asks first. */
        val burnTargets = stringSetPreferencesKey("burn_targets")
        val burnConfirm = booleanPreferencesKey("burn_confirm")
        /** Speech-to-text through an OpenAI-compatible provider. */
        val sttEndpoint = stringPreferencesKey("stt_endpoint")
        val sttModel = stringPreferencesKey("stt_model")
        val sttKey = stringPreferencesKey("stt_key")
        /**
         * Which recogniser the mic button uses — "auto" (system → offline
         * → cloud), "system", "offline", "cloud".
         */
        val voiceEngine = stringPreferencesKey("voice_engine")
        /** Language code of the downloaded offline model in use. */
        val voiceLang = stringPreferencesKey("voice_lang")
        /** Announce a finished answer while the app is backgrounded. */
        val aiReplyNotify = booleanPreferencesKey("ai_reply_notify")
        /**
         * Fetch site icons from a third-party icon service.
         *
         * Improves how tabs and bookmarks look, at the cost of telling that
         * service which domains are being opened. On by default, never used in
         * private tabs.
         */
        val faviconNetwork = booleanPreferencesKey("favicon_network")
        /** Durable facts the assistant carries between chats. */
        val aiMemory = stringPreferencesKey("ai_memory")
        val aiMemoryOn = booleanPreferencesKey("ai_memory_on")
        /** The assistant may write and install userscripts. */
        val aiToolsScripts = booleanPreferencesKey("ai_tools_scripts")
        /** The user own saved commands. See AiWorkflows. */
        val aiWorkflows = stringPreferencesKey("ai_workflows")
        /** The user business details and document numbering. */
        val aiBusiness = stringPreferencesKey("ai_business")
        val aiDocNumbers = stringPreferencesKey("ai_doc_numbers")
        /** Emoji and colour per template group. */
        val aiTemplateGroups = stringPreferencesKey("ai_template_groups")
        /** Profiles whose provider rejected the reasoning params. */
        val aiNoThinking = stringSetPreferencesKey("ai_no_thinking")
    }

    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ---- synchronous snapshot ----
    var engineId: String = "google"; private set
    var customEngines: List<SearchEngines.Custom> = emptyList(); private set
    var themeId: Int = 0; private set
    var homeBgColor: Int = 0; private set           // 0 = none
    var homeBgColor2: Int = 0; private set          // Gradient end color, 0 = plain color
    var homeBgAngle: Int = 0; private set           // Gradient direction (HomeBackground.DIRECTIONS)
    var wallpaperUri: String = ""; private set
    var homePhotoEvery: Int = 1; private set        // HomePhotos.EVERY_*
    var homePhotoAt: Long = 0L; private set         // when the shown photo was put up
    var homeQuick: Boolean = true; private set
    var homeRecents: Boolean = true; private set
    var homeBookmarks: Boolean = true; private set
    var homeSearchBar: Boolean = true; private set
    var homeTileSize: Int = 1; private set
    var homeGridColumns: Int = 4; private set
    /** Tools on the home screen — tiles per row, and round icons (else rounded squares). */
    var homeToolsColumns: Int = 4; private set
    /** Cards in the home «Recent» and «Bookmarks» rows (was a fixed 10). */
    var homeFeedCount: Int = FEED_COUNT_DEFAULT; private set
    /** Cards per row in the vertical Recent / Bookmarks grid. */
    var homeFeedColumns: Int = FEED_COLUMNS_DEFAULT; private set
    var homeToolsRound: Boolean = true; private set
    /** The translucent plate behind each tool — a circle (else the rounded card). */
    var homeToolsPlateRound: Boolean = false; private set
    var payAutofill: Boolean = true; private set
    var toolbarActions: String = "bookmark"; private set
    /** The browser bar's items in order (see ui.BarLayout); empty = carried over from toolbarActions. */
    var barLayout: String = ""; private set
    var openInApps: Int = 0; private set
    var appLinkAlways: Set<String> = emptySet(); private set
    var appLinkNever: Set<String> = emptySet(); private set
    var adBlockMode: Int = 2; private set
    var adBlockWhitelist: Set<String> = emptySet(); private set
    var blockedTotal: Long = 0; private set
    var blockedToday: Long = 0; private set
    var blockedDay: Int = -1; private set
    var jsEnabled: Boolean = true; private set
    var cookiesEnabled: Boolean = true; private set
    var thirdPartyCookies: Boolean = true; private set
    var imagesEnabled: Boolean = true; private set
    var popupsEnabled: Boolean = true; private set
    var blockWebRTC: Boolean = false; private set
    var alwaysIncognito: Boolean = false; private set
    var desktopDefault: Boolean = false; private set
    var restoreTabs: Boolean = true; private set
    var pageAppearance: Int = 0; private set
    var pageCustomBg: Int = 0xFF1E2230.toInt(); private set   // "Custom color" page background
    var pageCustomFg: Int = 0; private set                    // Its text (0 = picked for the background)
    var proxyType: Int = 0; private set
    var proxyHost: String = ""; private set
    var proxyPort: Int = 8118; private set
    var language: String = "system"; private set
    var uaMode: Int = 0; private set                 // 0 system 1 mobile 2 desktop 3 custom
    var customUa: String = ""; private set
    var doNotTrack: Boolean = false; private set
    var pinHash: String = ""; private set
    var pinSalt: String = ""; private set
    var useBiometrics: Boolean = false; private set
    var savePasswords: Boolean = true; private set
    var autofillEnabled: Boolean = true; private set
    // Origin → "always" (silent save) / "never" (no prompts); unset = ask
    var passwordSiteModes: Set<String> = emptySet(); private set
    // Vault auto-lock seconds (0 = on panel exit) and custom accent (0 = theme default)
    var vaultAutolock: Int = 60; private set
    /** The accent the user picked by hand (0 = none). */
    var userAccent: Int = 0; private set
    /** The accent in force — the hand-picked one, else the user theme's,
     *  else 0 (the built-in theme's own colorPrimary). */
    val customAccent: Int
        get() = if (userAccent != 0 || !::appContext.isInitialized) userAccent
            else ThemePalette.active(appContext)?.accent ?: 0
    var clipboardClear: Boolean = true; private set
    // Edge-swipe back/forward navigation (on by default)
    var edgeGestures: Boolean = true; private set
    var searchSuggestions: Boolean = true; private set
    /** Recent searches and sites when the address field is empty */
    var suggestZero: Boolean = true; private set
    /** A known site's address completed inline while typing */
    var suggestInline: Boolean = true; private set
    /** «switch to tab» rows for open tabs that match */
    var suggestTabs: Boolean = true; private set
    var closedTabUndo: Boolean = true; private set     // "Tab closed · Undo" bar
    var scriptAutoUpdate: Boolean = true; private set  // Userscripts update once a day
    var scriptUpdateAt: Long = 0L; private set
    var youtubeAdBlock: Boolean = true; private set
    var quicRequests: Boolean = true; private set
    var siteDefaults: Map<String, Int> = emptyMap(); private set
    var speedWarmUp: Boolean = true; private set
    var speedPreconnect: Boolean = true; private set
    var speedPrerender: Boolean = true; private set
    var sbSponsor: Boolean = true; private set
    var sbSelfpromo: Boolean = true; private set
    var sbInteraction: Boolean = false; private set
    var sbIntro: Boolean = false; private set
    var bmViewMode: Int = 0; private set          // 0 list, 1 grid
    var menuTilesOrder: String = "newtab,private,bookmarks,history,downloads"; private set
    // +vpn, screenshot, pdf in the default row order (13 more available in the menu editor) +dns
    // row (built-in DNS screen) after vpn +addquick ("add to quick access" home-screen tile) after
    // addbookmark
    var menuRowsOrder: String = "find,desktop,translate,reader,appearance,addbookmark,addquick,saveoffline,addhomescreen,screenshot,pdf,share,copylink,external,video,floating,ai,camai,tasks,templates,workspace,workflows,burn,adblock,vpn,clearsite,history,downloads,bookmarks,closeall,settings"; private set
    var firstRunDone: Boolean = false; private set
    var saveTabs: String = ""; private set
    // DNS + VPN list state
    var dnsProvider: Int = 0; private set             // 0 system, 1..10 catalog, 11 custom
    var dnsCustomIp: String = ""; private set
    var dnsProtocol: Int = 1; private set             // 0 plain 1 DoT 2 DoH
    var dnsLeakProtection: Boolean = true; private set
    var dnsPrivateMode: Boolean = false; private set  // DNS-only VPN active preference
    var vpnSortMode: Int = 0; private set             // 0 by name, 1 by date added
    // Pull-to-refresh / gesture shortcuts / night schedule / backup scope
    var pullToRefresh: Boolean = true; private set
    var omniboxSwipeRefresh: Boolean = true; private set
    var doubleTapScroll: Boolean = true; private set
    // Media sniffer
    var videoSniffer: Boolean = true; private set
    // Download manager + Files v2 + dismissable hints
    var downloadDirUri: String = ""; private set
    var filesGrid: Boolean = true; private set
    var filesSort: Int = 1; private set
    var filesZoom: Int = 0; private set            // 0..3 → grid span 2..5 / list text scale
    var homeFeedMode: Int = 0; private set         // 0 horizontal 1 vertical grid
    var dmWifiOnly: Boolean = false; private set
    var dmNightOnly: Boolean = false; private set
    var paymentsGate: Boolean = false; private set

    var filesTabOrder: String = "0,1,2"; private set  // CSV of Files tab ids
    var filesOverview: Boolean = true; private set    // Files opens on "Overview" (storage, categories, recent)
    var filesMultiSelect: Boolean = true; private set // Long-press selects files; bottom bar copy / zip / share / trash
    var webDebug: Boolean = false; private set         // Pages can be inspected from a computer (chrome://inspect)
    var customTabs: Boolean = true; private set        // Apps' in-app links open in a light window over the app (Custom Tabs)
    var menuSmart: Boolean = false; private set        // ⋮ opens the smart bottom menu instead of the standard card
    var menuUsage: String = ""; private set            // "id:count,…" — how often each menu action runs
    var aiFlatAnswers: Boolean = true; private set     // Assistant answers as plain text on the panel, no bubble
    var aiTypewriter: Boolean = true; private set      // A streamed answer is typed in at a steady pace
    var selTranslate: Boolean = true; private set        // "Translate" on a selection = the browser's translation
    var translateBar: Boolean = true; private set        // The floating translate bar over a translated page
    var translateLang: String = ""; private set          // The language last translated into ("" = the app's)
    var homeBookmarkOrder: Boolean = true; private set  // "Reorder" on the home bookmarks
    var backToPanel: Boolean = true; private set       // Back from a page opened in History / Bookmarks shows that panel again
    var backToApp: Boolean = true; private set         // Back from a link's first page returns to the app that sent it
    var tabsOpenAtCurrent: Boolean = true; private set // Tab switcher opens scrolled to the current tab
    var colorSheet: Boolean = true; private set        // Palette/spectrum/HEX sheet for every colour choice
    var recentColors: String = ""; private set         // CSV of RRGGBB, newest first
    var adblockScreenV2: Boolean = true; private set   // Redesigned "Ad blocking" screen
    var homeVariant: Int = HomeStyle.AURORA; private set  // one of HomeStyle
    var homeTools: String = "history,bookmarks,downloads,passwords,scripts,ai,qr,vpn"; private set
    var menuStyle: Int = 0; private set
    var menuCustom: String = "[]"; private set
    var homeWeather: Boolean = true; private set     // Weather chip
    var auroraStyle: Int = 0; private set            // Urora palette (6 = plain)
    var weatherCity: String = ""; private set        // Chosen city ("" = auto)
    /** The page goes on under the navigation buttons, veiled; off = a solid bar of [navBarStyle] */
    var navHaze: Boolean = true; private set
    /** How dense the veils are, 1..10 */
    var navHazeStrength: Int = 7; private set
    var topHazeStrength: Int = 9; private set
    /** The address bar is one pill over the page; off = a full-width bar above it */
    var floatingBar: Boolean = true; private set
    const val NAV_SITE = 0
    const val NAV_TOOLBAR = 1
    const val NAV_BACKGROUND = 2
    var navBarStyle: Int = NAV_SITE; private set
    var homeSitePreviews: Boolean = true; private set   // Site snapshots on home
    /** Recents / bookmarks on home as big-preview cards (else the compact ones). */
    var homeCardsBig: Boolean = true; private set
    /** The private home shows the user's photo background (else the purple). */
    var incognitoWallpaper: Boolean = true; private set
    var bgPlayback: Boolean = true; private set        // media keeps playing when the app is left
    var autoPip: Boolean = true; private set            // Home during a video → system picture-in-picture
    var cookieBanners: Int = 1; private set             // 0 off, 1 reject, 2 accept
    var tabSleep: Boolean = true; private set           // idle tabs give back their memory
    var tabSleepMinutes: Int = 30; private set
    var crashRestore: Boolean = true; private set       // offer the tabs back after a crash
    var instantBack: Boolean = true; private set        // back/forward cache + cache-first tab restore
    var tabAnimations: Boolean = true; private set      // a tab card grows into the page
    var siteColor: Boolean = false; private set          // toolbar + status bar take the site's theme-color
    var progressGlow: Boolean = true; private set       // shimmering accent load bar
    /** The load runs around the floating address bar; off = the line under it */
    var progressRing: Boolean = true; private set
    var actionSheets: Boolean = true; private set       // One action sheet for page long-press, downloads and files
    var sslQuietSub: Boolean = true; private set        // Bad-cert subresources blocked without a dialog
    var dlSummary: Boolean = true; private set          // Space summary on top of Downloads
    var dlGroupDays: Boolean = true; private set        // Finished downloads grouped by day
    var haptics: Boolean = true; private set            // light tick on gestures and tab actions
    var homeCustomUrl: String = ""; private set
    var dismissedHints: Set<String> = emptySet(); private set
    var nightSchedule: Boolean = false; private set
    var nightStart: Int = 1320; private set          // 22:00
    var nightEnd: Int = 360; private set             // 06:00
    var nightActive: Boolean = false; private set
    var nightSavedTheme: Int = 0; private set
    var nightSavedAppearance: Int = 0; private set
    var backupInclude: Set<String> = setOf("bm", "quick", "history", "settings", "vpn"); private set
    var autoBackup: Boolean = false; private set
    var lastBackupAt: Long = 0; private set
    // Bottom search bar + AI Assistant settings
    var bottomSearchBar: Boolean = false; private set
    private val aiApiKeyBox = SealedBox()
    val aiApiKey: String get() = aiApiKeyBox.value
    var aiEndpoint: String = "https://api.openai.com/v1/chat/completions"; private set
    var aiModel: String = "gpt-4o-mini"; private set
    var aiPrompt: String = "You are Zephyr AI Assistant, a helpful, fast, and concise web browsing companion."; private set
    // Saved AI model profiles (JSON array) + index of the active one
    private val aiProfilesBox = SealedBox()
    val aiProfiles: String get() = aiProfilesBox.value
    var aiActiveProfile: Int = 0; private set
    // Generation tuning + usage readout
    var aiTemperature: Int = 70; private set          // 0.70
    var aiMaxTokens: Int = 2048; private set
    var aiHistoryDepth: Int = 20; private set
    var aiShowUsage: Boolean = true; private set
    var aiStreaming: Boolean = true; private set
    var aiSendPageContext: Boolean = true; private set
    /** Let the assistant search the web and read pages. */
    var aiWebAccess: Boolean = true; private set
    // Remote agent pairing
    private val agentCodeBox = SealedBox()
    val agentCode: String get() = agentCodeBox.value
    var agentServer: String = "https://ntfy.sh"; private set
    var agentTimeoutSec: Int = 120; private set
    var agentFallback: Boolean = true; private set
    // Swarm
    var swarmEnabled: Boolean = false; private set
    var swarmMembers: Set<String> = emptySet(); private set
    /** 0 = chain (first who answers), 1 = council (everyone answers). */
    var swarmMode: Int = 0; private set
    // Assistant capabilities
    var aiToolsPage: Boolean = true; private set
    var aiToolsBrowser: Boolean = true; private set
    var aiToolsData: Boolean = true; private set
    /** Skip the per-action confirmation. Off by default, on purpose. */
    var aiTrustActions: Boolean = false; private set
    /** Let the assistant add/switch its own model profiles. */
    var aiToolsModels: Boolean = true; private set
    var aiToolsDesign: Boolean = true; private set   // The assistant designs themes / home backgrounds
    /** Create folders and write files in the assistant workspace. */
    var aiToolsWrite: Boolean = true; private set
    /** Let those writes leave Documents/Zephyr. Off by default, on purpose. */
    var aiWriteAnywhere: Boolean = false; private set
    /** Create and manage reminders. */
    var aiToolsTasks: Boolean = true; private set
    /** 1, 3, 6 or 12 months on one page. */
    var tasksSpan: Int = 1; private set
    /** Empty means «never configured» — BurnOptions falls back to its defaults. */
    var burnTargets: Set<String> = emptySet(); private set
    var burnConfirm: Boolean = true; private set
    /** Blank means «derive from the active AI profile» — see AiVoice.endpoint(). */
    var sttEndpoint: String = ""; private set
    var sttModel: String = ""; private set
    private val sttKeyBox = SealedBox()
    val sttKey: String get() = sttKeyBox.value
    var voiceEngine: String = "auto"; private set
    var voiceLang: String = ""; private set
    var aiReplyNotify: Boolean = true; private set
    var faviconNetwork: Boolean = true; private set
    /** JSON array of {id, t, at}. See AiMemory. */
    var aiMemory: String = ""; private set
    var aiMemoryOn: Boolean = true; private set
    var aiToolsScripts: Boolean = true; private set
    var aiWorkflows: String = ""; private set
    var aiBusiness: String = ""; private set
    var aiDocNumbers: String = ""; private set
    var aiTemplateGroups: String = ""; private set
    var aiNoThinking: Set<String> = emptySet(); private set

    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        // The first snapshot is read BEFORE anything else runs — the activity
        // used to build its screens and restore the session from the DEFAULT
        // values while DataStore was still loading in the background. One small
        // file, read once per process; later changes keep streaming in.
        val first = try {
            kotlinx.coroutines.runBlocking { appContext.dataStore.data.first() }
        } catch (_: Exception) { null }
        if (first != null) applySnapshot(first)
        if (first != null) sealLegacySecrets(first)
        scope.launch { reload() }
    }

    /**
     * A credential as the settings file holds it: sealed. It is opened on first
     * read, not at startup, since opening goes through the Keystore (about 10 ms
     * each, and most launches never read them).
     */
    private class SealedBox {
        @Volatile private var stored: String? = null
        @Volatile private var plain: String? = null

        val value: String get() = plain ?: SecretStore.open(stored).also { plain = it }

        /** The sealed value read from the settings file. */
        fun load(sealed: String?) {
            if (sealed != stored) { stored = sealed; plain = null }
        }

        /** A value the user just set; its sealed copy arrives through [load]. */
        fun setPlain(value: String) { plain = value }
    }

    /** The credentials this file holds; each is stored sealed (see [SecretStore]). */
    private val secretKeys get() = listOf(K.aiApiKey, K.aiProfiles, K.agentCode, K.sttKey)

    /** Seals credentials written in plain text by versions before SecretStore. */
    private fun sealLegacySecrets(p: androidx.datastore.preferences.core.Preferences) {
        val plain = secretKeys.filter { k -> p[k].let { !it.isNullOrEmpty() && !SecretStore.isSealed(it) } }
        if (plain.isEmpty()) return
        edit { e -> plain.forEach { k -> e[k] = SecretStore.seal(p[k].orEmpty()) } }
    }

    private suspend fun reload() {
        appContext.dataStore.data.collect { applySnapshot(it) }
    }

    private fun applySnapshot(p: androidx.datastore.preferences.core.Preferences) {
        run {
            engineId = p[K.engine] ?: "google"
            // the one engine of earlier versions becomes the first of the list
            customEngines = SearchEngines.Custom.listFrom(p[K.customEngines]).ifEmpty {
                val url = p[K.customEngineUrl].orEmpty()
                if (url.contains("%s")) listOf(SearchEngines.Custom("custom", p[K.customEngineName].orEmpty(), url))
                else emptyList()
            }
            themeId = p[K.theme] ?: 0
            homeBgColor = p[K.homeBgColor] ?: 0
            homeBgColor2 = p[K.homeBgColor2] ?: 0
            homeBgAngle = p[K.homeBgAngle] ?: 0
            wallpaperUri = p[K.wallpaperUri] ?: ""
            homePhotoEvery = (p[K.homePhotoEvery] ?: 1).coerceIn(0, 3)
            homePhotoAt = p[K.homePhotoAt] ?: 0L
            homeQuick = p[K.homeQuick] ?: true
            homeRecents = p[K.homeRecents] ?: true
            homeBookmarks = p[K.homeBookmarks] ?: true
            homeSearchBar = p[K.homeSearchBar] ?: true
            homeTileSize = p[K.homeTileSize] ?: 1
            homeGridColumns = p[K.homeGridColumns] ?: 4
            homeToolsColumns = (p[K.homeToolsColumns] ?: 4).coerceIn(TOOLS_COLUMNS_MIN, TOOLS_COLUMNS_MAX)
            homeFeedCount = (p[K.homeFeedCount] ?: FEED_COUNT_DEFAULT).coerceIn(FEED_COUNT_MIN, FEED_COUNT_MAX)
            homeFeedColumns = (p[K.homeFeedColumns] ?: FEED_COLUMNS_DEFAULT).coerceIn(FEED_COLUMNS_MIN, FEED_COLUMNS_MAX)
            homeToolsRound = p[K.homeToolsRound] ?: true
            homeToolsPlateRound = p[K.homeToolsPlateRound] ?: false
            payAutofill = p[K.payAutofill] ?: true
            toolbarActions = p[K.toolbarActions] ?: "bookmark"
            barLayout = p[K.barLayout] ?: ""
            openInApps = p[K.openInApps] ?: 0
            appLinkAlways = p[K.appLinkAlways] ?: emptySet()
            appLinkNever = p[K.appLinkNever] ?: emptySet()
            adBlockMode = p[K.adBlockMode] ?: 2
            adBlockWhitelist = p[K.adBlockWhitelist] ?: emptySet()
            blockedTotal = p[K.blockedTotal] ?: 0L
            blockedToday = p[K.blockedToday] ?: 0L
            blockedDay = p[K.blockedDay] ?: -1
            jsEnabled = p[K.jsEnabled] ?: true
            cookiesEnabled = p[K.cookiesEnabled] ?: true
            thirdPartyCookies = p[K.thirdPartyCookies] ?: true
            imagesEnabled = p[K.imagesEnabled] ?: true
            popupsEnabled = p[K.popupsEnabled] ?: true
            blockWebRTC = p[K.blockWebRTC] ?: false
            alwaysIncognito = p[K.alwaysIncognito] ?: false
            desktopDefault = p[K.desktopDefault] ?: false
            restoreTabs = p[K.restoreTabs] ?: true
            pageAppearance = p[K.pageAppearance] ?: 0
            pageCustomBg = p[K.pageCustomBg] ?: 0xFF1E2230.toInt()
            pageCustomFg = p[K.pageCustomFg] ?: 0
            proxyType = p[K.proxyType] ?: 0
            proxyHost = p[K.proxyHost] ?: ""
            proxyPort = p[K.proxyPort] ?: 8118
            language = p[K.language] ?: "system"
            uaMode = p[K.uaMode] ?: 0
            customUa = p[K.customUa] ?: ""
            doNotTrack = p[K.doNotTrack] ?: false
            pinHash = p[K.pinHash] ?: ""
            pinSalt = p[K.pinSalt] ?: ""
            useBiometrics = p[K.useBiometrics] ?: false
            savePasswords = p[K.savePasswords] ?: true
            autofillEnabled = p[K.autofillEnabled] ?: true
            passwordSiteModes = p[K.passwordSiteModes] ?: emptySet()
            vaultAutolock = p[K.vaultAutolock] ?: 60
            userAccent = p[K.customAccent] ?: 0
            clipboardClear = p[K.clipboardClear] ?: true
            edgeGestures = p[K.edgeGestures] ?: true
            searchSuggestions = p[K.searchSuggestions] ?: true
            suggestZero = p[K.suggestZero] ?: true
            suggestInline = p[K.suggestInline] ?: true
            suggestTabs = p[K.suggestTabs] ?: true
            closedTabUndo = p[K.closedTabUndo] ?: true
            scriptAutoUpdate = p[K.scriptAutoUpdate] ?: true
            scriptUpdateAt = p[K.scriptUpdateAt] ?: 0L
            youtubeAdBlock = p[K.youtubeAdBlock] ?: true
            quicRequests = p[K.quicRequests] ?: true
            siteDefaults = (p[K.siteDefaults] ?: "").split(',').mapNotNull { e ->
                val k = e.substringBefore('=', ""); val v = e.substringAfter('=', "").toIntOrNull()
                if (k.isEmpty() || v == null) null else k to v
            }.toMap()
            speedWarmUp = p[K.speedWarmUp] ?: true
            speedPreconnect = p[K.speedPreconnect] ?: true
            speedPrerender = p[K.speedPrerender] ?: true
            sbSponsor = p[K.sbSponsor] ?: true
            sbSelfpromo = p[K.sbSelfpromo] ?: true
            sbInteraction = p[K.sbInteraction] ?: false
            sbIntro = p[K.sbIntro] ?: false
            bmViewMode = p[K.bmViewMode] ?: 0
            menuTilesOrder = p[K.menuTilesOrder] ?: "newtab,private,bookmarks,history,downloads"
            menuRowsOrder = p[K.menuRowsOrder] ?: "find,desktop,translate,reader,appearance,addbookmark,addquick,saveoffline,addhomescreen,screenshot,pdf,share,copylink,external,video,floating,ai,camai,tasks,templates,workspace,workflows,burn,adblock,vpn,clearsite,history,downloads,bookmarks,closeall,settings"
            // One-time migration — surface the new "add to quick access" row for existing
            // installs (mutate() launches on the IO scope, same as every setter).
            if (!menuRowsOrder.contains("addquick")) {
                menuRowsOrder = if (menuRowsOrder.isEmpty()) "addquick" else menuRowsOrder + ",addquick"
                mutate(K.menuRowsOrder, menuRowsOrder)
            }
            // One-time — surface the offline-reading rows for existing installs
            // (flag-guarded, unlike addquick: users who delete the rows keep them deleted).
            if (p[K.menuV176Done] != true) {
                if (!menuRowsOrder.contains("saveoffline")) {
                    menuRowsOrder = if (menuRowsOrder.isEmpty()) "saveoffline,offline"
                    else menuRowsOrder + ",saveoffline,offline"
                }
                mutate(K.menuRowsOrder, menuRowsOrder)
                mutate(K.menuV176Done, true)
            }
            // One-time — surface "Tasks and reminders" for existing installs
            if (p[K.menuV1754Done] != true) {
                if (!menuRowsOrder.contains("tasks")) {
                    menuRowsOrder = if (menuRowsOrder.isEmpty()) "tasks"
                    else if (menuRowsOrder.contains(",settings")) menuRowsOrder.replace(",settings", ",tasks,settings")
                    else menuRowsOrder + ",tasks"
                }
                mutate(K.menuRowsOrder, menuRowsOrder)
                mutate(K.menuV1754Done, true)
            }
            // One-time — surface Templates, Projects and Scenarios. They were
            // registered but absent from the default order, so they existed only
            // for someone who went looking in Settings → Menu.
            if (p[K.menuV1771Done] != true) {
                for (id in listOf("templates", "workspace", "workflows", "camai")) {
                    if (!menuRowsOrder.contains(id)) {
                        menuRowsOrder = if (menuRowsOrder.isEmpty()) id
                        else if (menuRowsOrder.contains(",settings")) menuRowsOrder.replace(",settings", ",,settings")
                        else menuRowsOrder + ","
                    }
                }
                mutate(K.menuRowsOrder, menuRowsOrder)
                mutate(K.menuV1771Done, true)
            }
            // One-time — surface the "Videos on this page" row for existing installs
            if (p[K.menuV178Done] != true) {
                if (!menuRowsOrder.contains("video")) {
                    menuRowsOrder = if (menuRowsOrder.isEmpty()) "video"
                    else if (menuRowsOrder.contains(",settings,")) menuRowsOrder.replace(",settings,", ",video,settings,")
                    else menuRowsOrder + ",video"
                }
                mutate(K.menuRowsOrder, menuRowsOrder)
                mutate(K.menuV178Done, true)
            }
            // One-time — surface the ad blocker for existing installs.
            if (p[K.menuV1731Done] != true) {
                if (!menuRowsOrder.contains("adblock")) {
                    menuRowsOrder = when {
                        menuRowsOrder.isEmpty() -> "adblock"
                        menuRowsOrder.contains(",settings") ->
                            menuRowsOrder.replace(",settings", ",adblock,settings")
                        else -> "$menuRowsOrder,adblock"
                    }
                    mutate(K.menuRowsOrder, menuRowsOrder)
                }
                mutate(K.menuV1731Done, true)
            }
            downloadDirUri = p[K.downloadDirUri] ?: ""
            filesGrid = p[K.filesGrid] ?: true
            filesSort = p[K.filesSort] ?: 1
            filesZoom = p[K.filesZoom] ?: 0
            homeFeedMode = p[K.homeFeedMode] ?: 0
            dmWifiOnly = p[K.dmWifiOnly] ?: false
            dmNightOnly = p[K.dmNightOnly] ?: false
            paymentsGate = p[K.paymentsGate] ?: false
            filesTabOrder = p[K.filesTabOrder] ?: "0,1,2"
            filesOverview = p[K.filesOverview] ?: true
            filesMultiSelect = p[K.filesMultiSelect] ?: true
            tabsOpenAtCurrent = p[K.tabsOpenAtCurrent] ?: true
            backToApp = p[K.backToApp] ?: true
            backToPanel = p[K.backToPanel] ?: true
            homeBookmarkOrder = p[K.homeBookmarkOrder] ?: true
            translateBar = p[K.translateBar] ?: true
            selTranslate = p[K.selTranslate] ?: true
            translateLang = p[K.translateLang] ?: ""
            aiFlatAnswers = p[K.aiFlatAnswers] ?: true
            menuSmart = p[K.menuSmart] ?: false
            customTabs = p[K.customTabs] ?: true
            webDebug = p[K.webDebug] ?: false
            // Applied where the value is known — App.onCreate ran before this
            // first load, so a saved «on» never took effect after a restart
            applyWebDebug(webDebug)
            menuUsage = p[K.menuUsage] ?: ""
            aiTypewriter = p[K.aiTypewriter] ?: true
            colorSheet = p[K.colorSheet] ?: true
            recentColors = p[K.recentColors] ?: ""
            adblockScreenV2 = p[K.adblockScreenV2] ?: true
            // One-time move to the new Aurora home for everyone; afterwards the
            // user's choice is respected.
            if (p[K.homeV2Seen] != true) {
                homeVariant = HomeStyle.AURORA
                mutate(K.homeVariant, HomeStyle.AURORA)
                mutate(K.homeV2Seen, true)
            } else {
                homeVariant = HomeStyle.migrate(p[K.homeVariant] ?: HomeStyle.AURORA)
            }
            homeTools = p[K.homeTools] ?: "history,bookmarks,downloads,passwords,scripts,ai,qr,vpn"
            menuStyle = 0   // Full-screen menu removed
            menuCustom = p[K.menuCustom] ?: "[]"
            homeWeather = p[K.homeWeather] ?: true
            auroraStyle = (p[K.auroraStyle] ?: 0).coerceIn(0, 6)
            weatherCity = p[K.weatherCity] ?: ""
            navBarStyle = (p[K.navBarStyle] ?: NAV_SITE).coerceIn(NAV_SITE, NAV_BACKGROUND)
            navHaze = p[K.navHaze] ?: true
            navHazeStrength = (p[K.navHazeStrength] ?: 7).coerceIn(1, 10)
            floatingBar = p[K.floatingBar] ?: true
            topHazeStrength = (p[K.topHazeStrength] ?: 9).coerceIn(1, 10)
            homeSitePreviews = p[K.homeSitePreviews] ?: true
            homeCardsBig = p[K.homeCardsBig] ?: true
            incognitoWallpaper = p[K.incognitoWallpaper] ?: true
            bgPlayback = p[K.bgPlayback] ?: true   // On by default
            autoPip = p[K.autoPip] ?: true
            cookieBanners = (p[K.cookieBanners] ?: 1).coerceIn(0, 2)
            tabSleep = p[K.tabSleep] ?: true
            tabSleepMinutes = (p[K.tabSleepMinutes] ?: 30).coerceIn(5, 240)
            crashRestore = p[K.crashRestore] ?: true
            instantBack = p[K.instantBack] ?: true
            tabAnimations = p[K.tabAnimations] ?: true
            siteColor = p[K.siteColor] ?: false
            progressGlow = p[K.progressGlow] ?: true
            progressRing = p[K.progressRing] ?: true
            sslQuietSub = p[K.sslQuietSub] ?: true
            actionSheets = p[K.actionSheets] ?: true
            dlSummary = p[K.dlSummary] ?: true
            dlGroupDays = p[K.dlGroupDays] ?: true
            haptics = p[K.haptics] ?: true
            homeCustomUrl = p[K.homeCustomUrl] ?: ""
            dismissedHints = p[K.dismissedHints] ?: emptySet()
            firstRunDone = p[K.firstRunDone] ?: false
            saveTabs = p[K.saveTabs] ?: ""
            dnsProvider = p[K.dnsProvider] ?: 0
            dnsCustomIp = p[K.dnsCustomIp] ?: ""
            dnsProtocol = p[K.dnsProtocol] ?: 1
            dnsLeakProtection = p[K.dnsLeakProtection] ?: true
            dnsPrivateMode = p[K.dnsPrivateMode] ?: false
            vpnSortMode = p[K.vpnSortMode] ?: 0
            pullToRefresh = p[K.pullToRefresh] ?: true
            omniboxSwipeRefresh = p[K.omniboxSwipeRefresh] ?: true
            doubleTapScroll = p[K.doubleTapScroll] ?: true
            videoSniffer = p[K.videoSniffer] ?: true
            nightSchedule = p[K.nightSchedule] ?: false
            nightStart = p[K.nightStart] ?: 1320
            nightEnd = p[K.nightEnd] ?: 360
            nightActive = p[K.nightActive] ?: false
            nightSavedTheme = p[K.nightSavedTheme] ?: 0
            nightSavedAppearance = p[K.nightSavedAppearance] ?: 0
            backupInclude = p[K.backupInclude] ?: setOf("bm", "quick", "history", "settings", "vpn")
            autoBackup = p[K.autoBackup] ?: false
            lastBackupAt = p[K.lastBackupAt] ?: 0L
            bottomSearchBar = p[K.bottomSearchBar] ?: false
            aiApiKeyBox.load(p[K.aiApiKey])
            aiEndpoint = p[K.aiEndpoint] ?: "https://api.openai.com/v1/chat/completions"
            aiModel = p[K.aiModel] ?: "gpt-4o-mini"
            aiPrompt = p[K.aiPrompt] ?: "You are Zephyr AI Assistant, a helpful, fast, and concise web browsing companion."
            aiProfilesBox.load(p[K.aiProfiles])
            aiActiveProfile = p[K.aiActiveProfile] ?: 0
            aiTemperature = p[K.aiTemperature] ?: 70
            aiMaxTokens = p[K.aiMaxTokens] ?: 2048
            aiHistoryDepth = p[K.aiHistoryDepth] ?: 20
            aiShowUsage = p[K.aiShowUsage] ?: true
            aiStreaming = p[K.aiStreaming] ?: true
            aiSendPageContext = p[K.aiSendPageContext] ?: true
            aiWebAccess = p[K.aiWebAccess] ?: true
            agentCodeBox.load(p[K.agentCode])
            agentServer = p[K.agentServer] ?: "https://ntfy.sh"
            agentTimeoutSec = p[K.agentTimeoutSec] ?: 120
            agentFallback = p[K.agentFallback] ?: true
            swarmEnabled = p[K.swarmEnabled] ?: false
            swarmMembers = p[K.swarmMembers] ?: emptySet()
            swarmMode = p[K.swarmMode] ?: 0
            aiToolsPage = p[K.aiToolsPage] ?: true
            aiToolsBrowser = p[K.aiToolsBrowser] ?: true
            aiToolsData = p[K.aiToolsData] ?: true
            aiTrustActions = p[K.aiTrustActions] ?: false
            aiToolsModels = p[K.aiToolsModels] ?: true
            aiToolsDesign = p[K.aiToolsDesign] ?: true
            aiToolsWrite = p[K.aiToolsWrite] ?: true
            aiWriteAnywhere = p[K.aiWriteAnywhere] ?: false
            aiToolsTasks = p[K.aiToolsTasks] ?: true
            tasksSpan = p[K.tasksSpan] ?: 1
            burnTargets = p[K.burnTargets] ?: emptySet()
            burnConfirm = p[K.burnConfirm] ?: true
            sttEndpoint = p[K.sttEndpoint] ?: ""
            sttModel = p[K.sttModel] ?: ""
            sttKeyBox.load(p[K.sttKey])
            voiceEngine = p[K.voiceEngine] ?: "auto"
            voiceLang = p[K.voiceLang] ?: ""
            aiReplyNotify = p[K.aiReplyNotify] ?: true
            faviconNetwork = p[K.faviconNetwork] ?: true
            aiMemory = p[K.aiMemory] ?: ""
            aiMemoryOn = p[K.aiMemoryOn] ?: true
            aiToolsScripts = p[K.aiToolsScripts] ?: true
            aiWorkflows = p[K.aiWorkflows] ?: ""
            aiBusiness = p[K.aiBusiness] ?: ""
            aiDocNumbers = p[K.aiDocNumbers] ?: ""
            aiTemplateGroups = p[K.aiTemplateGroups] ?: ""
            aiNoThinking = p[K.aiNoThinking] ?: emptySet()
        }
    }

    fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        scope.launch { appContext.dataStore.edit(block) }
    }

    // convenience setters that also update the snapshot instantly for UI reactivity
    private fun <T> mutate(key: androidx.datastore.preferences.core.Preferences.Key<T>, value: T) {
        edit { it[key] = value }
    }

    fun setEngine(id: String) { engineId = id; mutate(K.engine, id) }
    fun setCustomEngines(list: List<SearchEngines.Custom>) {
        customEngines = list
        mutate(K.customEngines, SearchEngines.Custom.toJson(list))
    }
    fun setTheme(id: Int) {
        themeId = id
        mutate(K.theme, id)
        // synchronous mirror: valid at cold start before DataStore warms up
        try {
            appContext.getSharedPreferences("zephyr_ui", Context.MODE_PRIVATE)
                .edit().putInt("theme_id", id).apply()
        } catch (_: Exception) {}
    }

    /** Synchronous theme read valid in onCreate before DataStore emission (cold-start fix). */
    fun themeSnapshot(context: Context): Int = try {
        context.getSharedPreferences("zephyr_ui", Context.MODE_PRIVATE)
            .getInt("theme_id", 0)
    } catch (_: Exception) { 0 }
    fun setHomeBgColor(color: Int) { homeBgColor = color; mutate(K.homeBgColor, color) }
    fun setHomeBgColor2(color: Int) { homeBgColor2 = color; mutate(K.homeBgColor2, color) }
    fun setHomeBgAngle(dir: Int) { homeBgAngle = dir; mutate(K.homeBgAngle, dir) }
    fun setHomePhotoEvery(v: Int) { homePhotoEvery = v.coerceIn(0, 3); mutate(K.homePhotoEvery, homePhotoEvery) }
    fun setHomePhotoAt(at: Long) { homePhotoAt = at; mutate(K.homePhotoAt, at) }
    fun setWallpaper(uri: String) { wallpaperUri = uri; mutate(K.wallpaperUri, uri) }
    fun setToolbarActions(actions: String) { toolbarActions = actions; mutate(K.toolbarActions, actions) }
    fun setBarLayout(items: String) { barLayout = items; mutate(K.barLayout, items) }
    fun setOpenInApps(mode: Int) { openInApps = mode; mutate(K.openInApps, mode) }
    fun toggleAppLinkAlways(host: String, on: Boolean) {
        appLinkAlways = if (on) appLinkAlways + host else appLinkAlways - host
        mutate(K.appLinkAlways, appLinkAlways)
    }
    fun toggleAppLinkNever(host: String, on: Boolean) {
        appLinkNever = if (on) appLinkNever + host else appLinkNever - host
        mutate(K.appLinkNever, appLinkNever)
    }
    fun setAdBlockMode(mode: Int) { adBlockMode = mode; mutate(K.adBlockMode, mode) }
    fun toggleWhitelist(domain: String, on: Boolean) {
        adBlockWhitelist = if (on) adBlockWhitelist + domain else adBlockWhitelist - domain
        mutate(K.adBlockWhitelist, adBlockWhitelist)
    }
    fun setJs(on: Boolean) { jsEnabled = on; mutate(K.jsEnabled, on) }
    fun setCookies(on: Boolean) { cookiesEnabled = on; mutate(K.cookiesEnabled, on) }
    fun setThirdPartyCookies(on: Boolean) { thirdPartyCookies = on; mutate(K.thirdPartyCookies, on) }
    fun setImages(on: Boolean) { imagesEnabled = on; mutate(K.imagesEnabled, on) }
    fun setPopups(on: Boolean) { popupsEnabled = on; mutate(K.popupsEnabled, on) }
    fun setBlockWebRTC(on: Boolean) { blockWebRTC = on; mutate(K.blockWebRTC, on) }
    fun setAlwaysIncognito(on: Boolean) { alwaysIncognito = on; mutate(K.alwaysIncognito, on) }
    fun setDesktopDefault(on: Boolean) { desktopDefault = on; mutate(K.desktopDefault, on) }
    fun setRestoreTabs(on: Boolean) { restoreTabs = on; mutate(K.restoreTabs, on) }
    fun setPageAppearance(a: Int) { pageAppearance = a; mutate(K.pageAppearance, a) }
    fun setPageCustomBg(c: Int) { pageCustomBg = c; mutate(K.pageCustomBg, c) }
    fun setPageCustomFg(c: Int) { pageCustomFg = c; mutate(K.pageCustomFg, c) }
    fun setProxy(type: Int, host: String, port: Int) {
        proxyType = type; proxyHost = host; proxyPort = port
        edit { it[K.proxyType] = type; it[K.proxyHost] = host; it[K.proxyPort] = port }
    }
    fun setLanguage(tag: String) {
        language = tag
        mutate(K.language, tag)
        // synchronous mirror for attachBaseContext (read before DataStore warms up)
        try {
            appContext.getSharedPreferences("zephyr_lang", Context.MODE_PRIVATE).edit().putString("lang", tag).apply()
        } catch (_: Exception) {}
    }

    /** Synchronous language read valid during attachBaseContext. */
    fun languageSnapshot(context: Context): String = try {
        context.getSharedPreferences("zephyr_lang", Context.MODE_PRIVATE).getString("lang", "system") ?: "system"
    } catch (_: Exception) { "system" }
    fun setUaMode(mode: Int) { uaMode = mode; mutate(K.uaMode, mode) }
    fun setCustomUa(ua: String) { customUa = ua; mutate(K.customUa, ua) }
    fun setDoNotTrack(on: Boolean) { doNotTrack = on; mutate(K.doNotTrack, on) }

    fun setPin(hash: String, salt: String) { pinHash = hash; pinSalt = salt; edit { it[K.pinHash] = hash; it[K.pinSalt] = salt } }
    fun setUseBiometrics(on: Boolean) { useBiometrics = on; mutate(K.useBiometrics, on) }
    fun setSavePasswords(on: Boolean) { savePasswords = on; mutate(K.savePasswords, on) }
    fun setAutofill(on: Boolean) { autofillEnabled = on; mutate(K.autofillEnabled, on) }
    fun setYoutubeAdBlock(on: Boolean) { youtubeAdBlock = on; mutate(K.youtubeAdBlock, on) }
    fun setQuicRequests(on: Boolean) { quicRequests = on; mutate(K.quicRequests, on) }
    fun setSiteDefaults(map: Map<String, Int>) {
        siteDefaults = map
        mutate(K.siteDefaults, map.entries.joinToString(",") { it.key + "=" + it.value })
    }
    fun setSpeedWarmUp(on: Boolean) { speedWarmUp = on; mutate(K.speedWarmUp, on) }
    fun setSpeedPreconnect(on: Boolean) { speedPreconnect = on; mutate(K.speedPreconnect, on) }
    fun setSpeedPrerender(on: Boolean) { speedPrerender = on; mutate(K.speedPrerender, on) }
    fun setSbSponsor(on: Boolean) { sbSponsor = on; mutate(K.sbSponsor, on) }
    fun setSbSelfpromo(on: Boolean) { sbSelfpromo = on; mutate(K.sbSelfpromo, on) }
    fun setSbInteraction(on: Boolean) { sbInteraction = on; mutate(K.sbInteraction, on) }
    fun setSbIntro(on: Boolean) { sbIntro = on; mutate(K.sbIntro, on) }
    fun setBmViewMode(mode: Int) { bmViewMode = mode; mutate(K.bmViewMode, mode) }
    fun setMenuTilesOrder(order: String) { menuTilesOrder = order; mutate(K.menuTilesOrder, order) }
    fun setMenuRowsOrder(order: String) { menuRowsOrder = order; mutate(K.menuRowsOrder, order) }
    fun setDnsProvider(id: Int) { dnsProvider = id; mutate(K.dnsProvider, id) }
    fun setDnsCustomIp(ip: String) { dnsCustomIp = ip; mutate(K.dnsCustomIp, ip) }
    fun setDnsProtocol(p: Int) { dnsProtocol = p; mutate(K.dnsProtocol, p) }
    fun setDnsLeakProtection(on: Boolean) { dnsLeakProtection = on; mutate(K.dnsLeakProtection, on) }
    fun setDnsPrivateMode(on: Boolean) { dnsPrivateMode = on; mutate(K.dnsPrivateMode, on) }
    fun setVpnSortMode(mode: Int) { vpnSortMode = mode; mutate(K.vpnSortMode, mode) }

    /** Save-mode for a site: "always" | "never" | null (= ask every time). */
    fun passwordSiteMode(origin: String): String? =
        passwordSiteModes.firstOrNull { it.startsWith("$origin=") }?.substringAfter('=')

    fun setPasswordSiteMode(origin: String, mode: String) {
        passwordSiteModes = (passwordSiteModes.filter { !it.startsWith("$origin=") } + "$origin=$mode").toSet()
        mutate(K.passwordSiteModes, passwordSiteModes)
    }
    fun setClipboardClear(on: Boolean) { clipboardClear = on; mutate(K.clipboardClear, on) }
    fun setEdgeGestures(on: Boolean) { edgeGestures = on; mutate(K.edgeGestures, on) }


    /** Vault auto-lock delay in seconds: 0 = lock as soon as the panel closes. */
    fun setVaultAutolock(seconds: Int) { vaultAutolock = seconds; mutate(K.vaultAutolock, seconds) }

    /** Custom accent color (0 = use the theme's default accent). */
    fun setCustomAccent(color: Int) { userAccent = color; mutate(K.customAccent, color) }

    /** Custom accent when set, otherwise the theme-provided default. */
    fun accentOrDefault(default: Int): Int = if (customAccent != 0) customAccent else default

    fun setSearchSuggestions(on: Boolean) { searchSuggestions = on; mutate(K.searchSuggestions, on) }
    fun setSuggestZero(on: Boolean) { suggestZero = on; mutate(K.suggestZero, on) }
    fun setSuggestInline(on: Boolean) { suggestInline = on; mutate(K.suggestInline, on) }
    fun setSuggestTabs(on: Boolean) { suggestTabs = on; mutate(K.suggestTabs, on) }
    fun setClosedTabUndo(on: Boolean) { closedTabUndo = on; mutate(K.closedTabUndo, on) }
    fun setScriptAutoUpdate(on: Boolean) { scriptAutoUpdate = on; mutate(K.scriptAutoUpdate, on) }
    fun setScriptUpdateAt(t: Long) { scriptUpdateAt = t; mutate(K.scriptUpdateAt, t) }
    fun setFirstRunDone() { firstRunDone = true; mutate(K.firstRunDone, true) }
    fun setSaveTabs(json: String) { saveTabs = json; mutate(K.saveTabs, json) }
    fun setHomeToggles(quick: Boolean, recents: Boolean, bookmarks: Boolean) {
        homeQuick = quick; homeRecents = recents; homeBookmarks = bookmarks
        edit { it[K.homeQuick] = quick; it[K.homeRecents] = recents; it[K.homeBookmarks] = bookmarks }
    }
    fun setHomeSearchBar(on: Boolean) { homeSearchBar = on; mutate(K.homeSearchBar, on) }
    fun setBottomSearchBar(on: Boolean) { bottomSearchBar = on; mutate(K.bottomSearchBar, on) }
    fun setAiSettings(key: String, endpoint: String, model: String, prompt: String) {
        aiApiKeyBox.setPlain(key); aiEndpoint = endpoint; aiModel = model; aiPrompt = prompt
        edit {
            it[K.aiApiKey] = SecretStore.seal(key)
            it[K.aiEndpoint] = endpoint
            it[K.aiModel] = model
            it[K.aiPrompt] = prompt
        }
    }
    /** AI generation tuning + readout toggles. */
    fun setAiTemperature(v: Int) { aiTemperature = v.coerceIn(0, 200); mutate(K.aiTemperature, aiTemperature) }
    fun setAiMaxTokens(v: Int) { aiMaxTokens = v.coerceIn(256, 32768); mutate(K.aiMaxTokens, aiMaxTokens) }
    fun setAiHistoryDepth(v: Int) { aiHistoryDepth = v.coerceIn(2, 100); mutate(K.aiHistoryDepth, aiHistoryDepth) }
    fun setAiShowUsage(on: Boolean) { aiShowUsage = on; mutate(K.aiShowUsage, on) }
    fun setAiStreaming(on: Boolean) { aiStreaming = on; mutate(K.aiStreaming, on) }
    fun setAiSendPageContext(on: Boolean) { aiSendPageContext = on; mutate(K.aiSendPageContext, on) }
    fun setAiWebAccess(on: Boolean) { aiWebAccess = on; mutate(K.aiWebAccess, on) }
    fun setAgentCode(v: String) { agentCodeBox.setPlain(v); mutate(K.agentCode, SecretStore.seal(v)) }
    fun setAgentServer(v: String) { agentServer = v; mutate(K.agentServer, v) }
    fun setAgentTimeoutSec(v: Int) { agentTimeoutSec = v.coerceIn(10, 600); mutate(K.agentTimeoutSec, agentTimeoutSec) }
    fun setAgentFallback(on: Boolean) { agentFallback = on; mutate(K.agentFallback, on) }
    fun setSwarmEnabled(on: Boolean) { swarmEnabled = on; mutate(K.swarmEnabled, on) }
    fun setSwarmMembers(v: Set<String>) { swarmMembers = v; mutate(K.swarmMembers, v) }
    fun setSwarmMode(v: Int) { swarmMode = v.coerceIn(0, 1); mutate(K.swarmMode, swarmMode) }
    fun setAiToolsPage(on: Boolean) { aiToolsPage = on; mutate(K.aiToolsPage, on) }
    fun setAiToolsBrowser(on: Boolean) { aiToolsBrowser = on; mutate(K.aiToolsBrowser, on) }
    fun setAiToolsData(on: Boolean) { aiToolsData = on; mutate(K.aiToolsData, on) }
    fun setAiTrustActions(on: Boolean) { aiTrustActions = on; mutate(K.aiTrustActions, on) }
    fun setAiToolsModels(on: Boolean) { aiToolsModels = on; mutate(K.aiToolsModels, on) }
    fun setAiToolsDesign(on: Boolean) { aiToolsDesign = on; mutate(K.aiToolsDesign, on) }
    fun setAiToolsWrite(on: Boolean) { aiToolsWrite = on; mutate(K.aiToolsWrite, on) }
    fun setAiWriteAnywhere(on: Boolean) { aiWriteAnywhere = on; mutate(K.aiWriteAnywhere, on) }
    fun setAiToolsTasks(on: Boolean) { aiToolsTasks = on; mutate(K.aiToolsTasks, on) }
    fun setBurnTargets(v: Set<String>) { burnTargets = v; mutate(K.burnTargets, v) }
    fun setBurnConfirm(on: Boolean) { burnConfirm = on; mutate(K.burnConfirm, on) }
    fun setSttEndpoint(v: String) { sttEndpoint = v; mutate(K.sttEndpoint, v) }
    fun setSttModel(v: String) { sttModel = v; mutate(K.sttModel, v) }
    fun setSttKey(v: String) { sttKeyBox.setPlain(v); mutate(K.sttKey, SecretStore.seal(v)) }
    fun setVoiceEngine(v: String) { voiceEngine = v; mutate(K.voiceEngine, v) }
    fun setVoiceLang(v: String) { voiceLang = v; mutate(K.voiceLang, v) }
    fun setAiReplyNotify(on: Boolean) { aiReplyNotify = on; mutate(K.aiReplyNotify, on) }
    fun setFaviconNetwork(on: Boolean) { faviconNetwork = on; mutate(K.faviconNetwork, on) }
    fun setAiMemory(v: String) { aiMemory = v; mutate(K.aiMemory, v) }
    fun setAiMemoryOn(on: Boolean) { aiMemoryOn = on; mutate(K.aiMemoryOn, on) }
    fun setAiToolsScripts(on: Boolean) { aiToolsScripts = on; mutate(K.aiToolsScripts, on) }
    fun setAiWorkflows(v: String) { aiWorkflows = v; mutate(K.aiWorkflows, v) }
    fun setAiBusiness(v: String) { aiBusiness = v; mutate(K.aiBusiness, v) }
    fun setAiDocNumbers(v: String) { aiDocNumbers = v; mutate(K.aiDocNumbers, v) }
    fun setAiTemplateGroups(v: String) { aiTemplateGroups = v; mutate(K.aiTemplateGroups, v) }
    fun setTasksSpan(v: Int) { tasksSpan = if (v in intArrayOf(1, 3, 6, 12)) v else 1; mutate(K.tasksSpan, tasksSpan) }
    fun setAiNoThinking(v: Set<String>) { aiNoThinking = v; mutate(K.aiNoThinking, v) }

    /** Persist the saved AI model profiles (JSON array) and the active index. */
    fun setAiProfiles(json: String, active: Int) {
        aiProfilesBox.setPlain(json); aiActiveProfile = active
        edit {
            it[K.aiProfiles] = SecretStore.seal(json)
            it[K.aiActiveProfile] = active
        }
    }
    fun setHomeTileSize(size: Int) { homeTileSize = size; mutate(K.homeTileSize, size) }
    fun setHomeGridColumns(cols: Int) { homeGridColumns = cols; mutate(K.homeGridColumns, cols) }
    fun setHomeToolsColumns(cols: Int) {
        val c = cols.coerceIn(TOOLS_COLUMNS_MIN, TOOLS_COLUMNS_MAX); homeToolsColumns = c; mutate(K.homeToolsColumns, c)
    }
    fun setHomeFeedCount(n: Int) {
        val c = n.coerceIn(FEED_COUNT_MIN, FEED_COUNT_MAX); homeFeedCount = c; mutate(K.homeFeedCount, c)
    }
    fun setHomeFeedColumns(n: Int) {
        val c = n.coerceIn(FEED_COLUMNS_MIN, FEED_COLUMNS_MAX); homeFeedColumns = c; mutate(K.homeFeedColumns, c)
    }
    const val FEED_COLUMNS_MIN = 1
    const val FEED_COLUMNS_MAX = 6
    const val FEED_COLUMNS_DEFAULT = 3
    const val FEED_COUNT_MIN = 5
    const val FEED_COUNT_MAX = 100
    const val FEED_COUNT_DEFAULT = 30
    const val TOOLS_COLUMNS_MIN = 1
    const val TOOLS_COLUMNS_MAX = 10
    fun setHomeToolsRound(on: Boolean) { homeToolsRound = on; mutate(K.homeToolsRound, on) }
    fun setHomeToolsPlateRound(on: Boolean) { homeToolsPlateRound = on; mutate(K.homeToolsPlateRound, on) }
    fun setPayAutofill(on: Boolean) { payAutofill = on; mutate(K.payAutofill, on) }

    /** All app themes in gallery order (id → style res). 24 themes. */
    /** The XML style of the theme in use (built-in or the base of a user theme). */
    fun themeStyle(): Int = ThemePalette.styleFor(appContext, themeSnapshot(appContext))

    /** Daily blocked counter (called from flush on UI thread). */
    fun addBlockedToday(n: Long) {
        val today = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR)
        val todayCount = if (today != blockedDay) 0 else blockedToday
        blockedDay = today; blockedToday = todayCount + n; blockedTotal += n
        edit {
            it[K.blockedDay] = today
            it[K.blockedToday] = blockedToday
            it[K.blockedTotal] = blockedTotal
        }
    }


    // Setters ----------------

    fun setPullToRefresh(on: Boolean) { pullToRefresh = on; mutate(K.pullToRefresh, on) }
    fun setOmniboxSwipeRefresh(on: Boolean) { omniboxSwipeRefresh = on; mutate(K.omniboxSwipeRefresh, on) }
    fun setDoubleTapScroll(on: Boolean) { doubleTapScroll = on; mutate(K.doubleTapScroll, on) }
    fun setVideoSniffer(on: Boolean) { videoSniffer = on; mutate(K.videoSniffer, on) }
    fun setDownloadDirUri(uri: String) { downloadDirUri = uri; mutate(K.downloadDirUri, uri) }
    fun setFilesGrid(grid: Boolean) { filesGrid = grid; mutate(K.filesGrid, grid) }
    fun setFilesZoom(zoom: Int) { filesZoom = zoom.coerceIn(0, 3); mutate(K.filesZoom, filesZoom) }
    fun setHomeFeedMode(mode: Int) { homeFeedMode = mode; mutate(K.homeFeedMode, mode) }
    fun setDmWifiOnly(on: Boolean) { dmWifiOnly = on; mutate(K.dmWifiOnly, on) }
    fun setDmNightOnly(on: Boolean) { dmNightOnly = on; mutate(K.dmNightOnly, on) }
    fun setPaymentsGate(on: Boolean) { paymentsGate = on; mutate(K.paymentsGate, on) }

    // Parses "2,0,1" → [2,0,1]; anything broken falls back to [0,1,2]
    /** Files tabs that exist now: 0 downloads, 1 media, 2 storage, 3 overview. */
    fun filesTabsAvailable(): List<Int> = if (filesOverview) listOf(3, 0, 1, 2) else listOf(0, 1, 2)

    /** The user's tab order over [filesTabsAvailable]; a tab missing from the saved
     *  Order takes its default place — overview first. */
    fun filesTabOrderList(): List<Int> {
        val all = filesTabsAvailable()
        val saved = filesTabOrder.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in all }.distinct()
        val missing = all.filter { it !in saved }
        return if (3 in missing) listOf(3) + saved + (missing - 3) else saved + missing
    }
    fun setFilesTabOrder(order: List<Int>) {
        val v = order.filter { it in 0..3 }.distinct()
        filesTabOrder = if (v.isNotEmpty()) v.joinToString(",") else "0,1,2"
        mutate(K.filesTabOrder, filesTabOrder)
    }
    fun setFilesOverview(on: Boolean) { filesOverview = on; mutate(K.filesOverview, on) }
    fun setFilesMultiSelect(on: Boolean) { filesMultiSelect = on; mutate(K.filesMultiSelect, on) }
    fun setTabsOpenAtCurrent(on: Boolean) { tabsOpenAtCurrent = on; mutate(K.tabsOpenAtCurrent, on) }
    fun setBackToApp(on: Boolean) { backToApp = on; mutate(K.backToApp, on) }
    fun setBackToPanel(on: Boolean) { backToPanel = on; mutate(K.backToPanel, on) }
    fun setHomeBookmarkOrder(on: Boolean) { homeBookmarkOrder = on; mutate(K.homeBookmarkOrder, on) }
    fun setTranslateBar(on: Boolean) { translateBar = on; mutate(K.translateBar, on) }
    fun setSelTranslate(on: Boolean) { selTranslate = on; mutate(K.selTranslate, on) }
    fun setTranslateLang(code: String) { translateLang = code; mutate(K.translateLang, code) }
    fun setWebDebug(on: Boolean) {
        webDebug = on; mutate(K.webDebug, on)
        applyWebDebug(on)
    }

    /** Pages can be inspected from a computer while [on] (WebView is set on the main thread). */
    private fun applyWebDebug(on: Boolean) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try { android.webkit.WebView.setWebContentsDebuggingEnabled(on) } catch (_: Throwable) {}
        }
    }
    fun setCustomTabs(on: Boolean) { customTabs = on; mutate(K.customTabs, on) }
    fun setMenuSmart(on: Boolean) { menuSmart = on; mutate(K.menuSmart, on) }
    fun setMenuUsage(v: String) { menuUsage = v; mutate(K.menuUsage, v) }
    fun setAiFlatAnswers(on: Boolean) { aiFlatAnswers = on; mutate(K.aiFlatAnswers, on) }
    fun setAiTypewriter(on: Boolean) { aiTypewriter = on; mutate(K.aiTypewriter, on) }
    fun setColorSheet(on: Boolean) { colorSheet = on; mutate(K.colorSheet, on) }
    fun setRecentColors(csv: String) { recentColors = csv; mutate(K.recentColors, csv) }
    fun setAdblockScreenV2(on: Boolean) { adblockScreenV2 = on; mutate(K.adblockScreenV2, on) }
    fun setHomeTools(csv: String) { homeTools = csv; mutate(K.homeTools, csv) }
    fun setMenuStyle(v: Int) { menuStyle = v.coerceIn(0, 1); mutate(K.menuStyle, menuStyle) }
    fun setMenuCustom(json: String) { menuCustom = json; mutate(K.menuCustom, json) }
    fun setHomeVariant(v: Int) { homeVariant = HomeStyle.migrate(v); mutate(K.homeVariant, homeVariant) }
    fun setHomeWeather(on: Boolean) { homeWeather = on; mutate(K.homeWeather, on) }
    fun setAuroraStyle(v: Int) { auroraStyle = v.coerceIn(0, 6); mutate(K.auroraStyle, auroraStyle) }
    fun setWeatherCity(v: String) { weatherCity = v.trim(); mutate(K.weatherCity, weatherCity) }
    fun setNavBarStyle(v: Int) { navBarStyle = v.coerceIn(NAV_SITE, NAV_BACKGROUND); mutate(K.navBarStyle, navBarStyle) }
    fun setNavHaze(on: Boolean) { navHaze = on; mutate(K.navHaze, on) }
    fun setNavHazeStrength(v: Int) { navHazeStrength = v.coerceIn(1, 10); mutate(K.navHazeStrength, navHazeStrength) }
    fun setFloatingBar(on: Boolean) { floatingBar = on; mutate(K.floatingBar, on) }
    fun setTopHazeStrength(v: Int) { topHazeStrength = v.coerceIn(1, 10); mutate(K.topHazeStrength, topHazeStrength) }
    fun setHomeSitePreviews(on: Boolean) { homeSitePreviews = on; mutate(K.homeSitePreviews, on) }
    fun setHomeCardsBig(on: Boolean) { homeCardsBig = on; mutate(K.homeCardsBig, on) }
    fun setIncognitoWallpaper(on: Boolean) { incognitoWallpaper = on; mutate(K.incognitoWallpaper, on) }
    fun setBgPlayback(on: Boolean) { bgPlayback = on; mutate(K.bgPlayback, on) }
    fun setAutoPip(on: Boolean) { autoPip = on; mutate(K.autoPip, on) }
    fun setCookieBanners(mode: Int) { cookieBanners = mode.coerceIn(0, 2); mutate(K.cookieBanners, cookieBanners) }
    fun setTabSleep(on: Boolean) { tabSleep = on; mutate(K.tabSleep, on) }
    fun setTabSleepMinutes(m: Int) { tabSleepMinutes = m.coerceIn(5, 240); mutate(K.tabSleepMinutes, tabSleepMinutes) }
    fun setCrashRestore(on: Boolean) { crashRestore = on; mutate(K.crashRestore, on) }
    fun setInstantBack(on: Boolean) { instantBack = on; mutate(K.instantBack, on) }
    fun setTabAnimations(on: Boolean) { tabAnimations = on; mutate(K.tabAnimations, on) }
    fun setSiteColor(on: Boolean) { siteColor = on; mutate(K.siteColor, on) }
    fun setProgressGlow(on: Boolean) { progressGlow = on; mutate(K.progressGlow, on) }
    fun setProgressRing(on: Boolean) { progressRing = on; mutate(K.progressRing, on) }
    fun setSslQuietSub(on: Boolean) { sslQuietSub = on; mutate(K.sslQuietSub, on) }
    fun setActionSheets(on: Boolean) { actionSheets = on; mutate(K.actionSheets, on) }
    fun setDlSummary(on: Boolean) { dlSummary = on; mutate(K.dlSummary, on) }
    fun setDlGroupDays(on: Boolean) { dlGroupDays = on; mutate(K.dlGroupDays, on) }
    fun setHaptics(on: Boolean) { haptics = on; mutate(K.haptics, on) }
    fun setHomeCustomUrl(url: String) { homeCustomUrl = url.trim(); mutate(K.homeCustomUrl, homeCustomUrl) }
    fun setFilesSort(sort: Int) { filesSort = sort; mutate(K.filesSort, sort) }
    fun isHintDismissed(key: String): Boolean = key in dismissedHints
    fun dismissHint(key: String) {
        dismissedHints = dismissedHints + key
        mutate(K.dismissedHints, dismissedHints)
    }
    fun setNightSchedule(on: Boolean) { nightSchedule = on; mutate(K.nightSchedule, on) }
    fun setNightWindow(startMin: Int, endMin: Int) {
        nightStart = startMin; nightEnd = endMin
        edit { it[K.nightStart] = startMin; it[K.nightEnd] = endMin }
    }

    /** Engaged/disengaged by the night-schedule engine (MainActivity ticker). */
    fun setNightActive(active: Boolean, savedTheme: Int, savedAppearance: Int) {
        nightActive = active; nightSavedTheme = savedTheme; nightSavedAppearance = savedAppearance
        edit {
            it[K.nightActive] = active
            it[K.nightSavedTheme] = savedTheme
            it[K.nightSavedAppearance] = savedAppearance
        }
    }

    fun toggleBackupInclude(id: String, on: Boolean) {
        backupInclude = if (on) backupInclude + id else backupInclude - id
        mutate(K.backupInclude, backupInclude)
    }

    fun setAutoBackup(on: Boolean) { autoBackup = on; mutate(K.autoBackup, on) }
    fun setLastBackupAt(at: Long) { lastBackupAt = at; mutate(K.lastBackupAt, at) }

    /** Is "now" inside the configured night window (handles windows over midnight). */
    fun isNightWindowNow(): Boolean {
        if (!nightSchedule) return false
        val cal = java.util.Calendar.getInstance()
        val now = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        return if (nightStart <= nightEnd) now in nightStart..nightEnd
        else now >= nightStart || now < nightEnd
    }

    fun currentEngine(): SearchEngines.Engine {
        return SearchEngines.resolve(engineId)
    }
}
