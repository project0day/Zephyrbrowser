package com.zephyr.browser

import android.Manifest
import android.content.Context
import android.webkit.PermissionRequest
import com.zephyr.browser.db.AppDb
import com.zephyr.browser.db.DomainSettingsEntity
import com.zephyr.browser.db.SitePermissionEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** The value of one site setting. Storage keeps [ASK] as null. */
object SiteState {
    const val ASK = -1
    const val BLOCK = 0
    const val ALLOW = 1
}

/**
 * Every per-site setting the browser enforces, as Chrome lists them in
 * Site settings. Each has a default for all sites ([SiteDefaults]) and
 * per-site exceptions:
 *  - permissions ([kind] != null) are kept per origin in [SitePermissionStore];
 *  - content settings ([kind] == null) are kept per domain in domain_settings,
 *    their defaults are the existing global switches.
 *
 * Web Notifications, NFC, USB, Bluetooth and Background Sync are absent:
 * Android WebView has no such APIs, so no site can use them here.
 */
enum class SiteSetting(
    val title: Int, val icon: Int, val about: Int,
    /** The values a default may take; a site exception may be any of them except [SiteState.ASK]. */
    val defaults: List<Int>,
    val kind: SitePermissionStore.Kind? = null,
) {
    LOCATION(R.string.ss_location, R.drawable.ic_location, R.string.ss_location_about,
        listOf(SiteState.ASK, SiteState.BLOCK), SitePermissionStore.Kind.LOCATION),
    CAMERA(R.string.ss_camera, R.drawable.ic_camera, R.string.ss_camera_about,
        listOf(SiteState.ASK, SiteState.BLOCK), SitePermissionStore.Kind.CAMERA),
    MIC(R.string.ss_mic, R.drawable.ic_mic, R.string.ss_mic_about,
        listOf(SiteState.ASK, SiteState.BLOCK), SitePermissionStore.Kind.MIC),
    MOTION(R.string.ss_motion, R.drawable.ic_screen_rotation, R.string.ss_motion_about,
        listOf(SiteState.ALLOW, SiteState.BLOCK), SitePermissionStore.Kind.MOTION),
    CLIPBOARD(R.string.ss_clipboard, R.drawable.ic_copy, R.string.ss_clipboard_about,
        listOf(SiteState.ALLOW, SiteState.BLOCK), SitePermissionStore.Kind.CLIPBOARD),
    SOUND(R.string.ss_sound, R.drawable.ic_speaker, R.string.ss_sound_about,
        listOf(SiteState.ALLOW, SiteState.BLOCK), SitePermissionStore.Kind.SOUND),
    DOWNLOADS(R.string.ss_downloads, R.drawable.ic_download, R.string.ss_downloads_about,
        listOf(SiteState.ASK, SiteState.ALLOW, SiteState.BLOCK), SitePermissionStore.Kind.DOWNLOADS),
    PROTECTED_MEDIA(R.string.ss_protected, R.drawable.ic_shield, R.string.ss_protected_about,
        listOf(SiteState.ASK, SiteState.BLOCK), SitePermissionStore.Kind.PROTECTED_MEDIA),
    JAVASCRIPT(R.string.ss_js, R.drawable.ic_script, R.string.ss_js_about, listOf(SiteState.ALLOW, SiteState.BLOCK)),
    IMAGES(R.string.ss_images, R.drawable.ic_image, R.string.ss_images_about, listOf(SiteState.ALLOW, SiteState.BLOCK)),
    POPUPS(R.string.ss_popups, R.drawable.ic_external, R.string.ss_popups_about, listOf(SiteState.ALLOW, SiteState.BLOCK)),
    COOKIES(R.string.ss_cookies, R.drawable.ic_cookie, R.string.ss_cookies_about, listOf(SiteState.ALLOW, SiteState.BLOCK)),
    DESKTOP(R.string.ss_desktop, R.drawable.ic_desktop, R.string.ss_desktop_about, listOf(SiteState.ALLOW, SiteState.BLOCK));

    val isPermission: Boolean get() = kind != null

    /** The state on a site: its exception, else the default. */
    fun effective(perms: SitePermissionEntity?, content: DomainSettingsEntity?): Int =
        exception(perms, content) ?: SiteDefaults.get(this)

    /** The site's own value, or null when it follows the default. */
    fun exception(perms: SitePermissionEntity?, content: DomainSettingsEntity?): Int? = when (this) {
        JAVASCRIPT -> content?.javaScript.state()
        IMAGES -> content?.images.state()
        POPUPS -> content?.popups.state()
        COOKIES -> content?.cookies.state()
        DESKTOP -> content?.desktop.state()
        else -> perms?.of(kind!!)
    }

    companion object {
        val PERMISSIONS = entries.filter { it.isPermission }
        val CONTENT = entries.filter { !it.isPermission }

        private fun Boolean?.state(): Int? = this?.let { if (it) SiteState.ALLOW else SiteState.BLOCK }
    }
}

/** The value every site gets unless it has its own. */
object SiteDefaults {

    fun get(s: SiteSetting): Int = when (s) {
        SiteSetting.JAVASCRIPT -> Prefs.jsEnabled.state()
        SiteSetting.IMAGES -> Prefs.imagesEnabled.state()
        SiteSetting.POPUPS -> Prefs.popupsEnabled.state()
        SiteSetting.COOKIES -> Prefs.cookiesEnabled.state()
        SiteSetting.DESKTOP -> Prefs.desktopDefault.state()
        else -> Prefs.siteDefaults[s.name]?.takeIf { it in s.defaults } ?: s.defaults.first()
    }

    fun set(s: SiteSetting, value: Int) {
        when (s) {
            SiteSetting.JAVASCRIPT -> Prefs.setJs(value == SiteState.ALLOW)
            SiteSetting.IMAGES -> Prefs.setImages(value == SiteState.ALLOW)
            SiteSetting.POPUPS -> Prefs.setPopups(value == SiteState.ALLOW)
            SiteSetting.COOKIES -> Prefs.setCookies(value == SiteState.ALLOW)
            SiteSetting.DESKTOP -> Prefs.setDesktopDefault(value == SiteState.ALLOW)
            else -> Prefs.setSiteDefaults(Prefs.siteDefaults + (s.name to value))
        }
    }

    private fun Boolean.state() = if (this) SiteState.ALLOW else SiteState.BLOCK
}

/**
 * Site exceptions for both stores, by the page address: reads and writes the
 * origin-keyed permissions and the domain-keyed content settings together.
 */
object SiteExceptions {

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun content(ctx: Context, domain: String): DomainSettingsEntity? =
        try { AppDb.get(ctx).domainSettingsDao().byDomain(domain) } catch (_: Exception) { null }

    /** Sets [s] for the site of [url] in the background; null returns it to the default. */
    fun set(ctx: Context, url: String, s: SiteSetting, value: Int?) {
        val app = ctx.applicationContext
        io.launch { update(app, url, s, value) }
    }

    suspend fun update(ctx: Context, url: String, s: SiteSetting, value: Int?) {
        val app = ctx.applicationContext
        val kind = s.kind
        if (kind != null) {
            SitePermissionStore.update(app, Urls.originOf(url), setOf(kind), value)
            return
        }
        val domain = Urls.domainOf(url)
        if (domain.isEmpty()) return
        val dao = AppDb.get(app).domainSettingsDao()
        val cur = try { dao.byDomain(domain) } catch (_: Exception) { null } ?: DomainSettingsEntity(domain)
        val b = value?.let { it == SiteState.ALLOW }
        val next = when (s) {
            SiteSetting.JAVASCRIPT -> cur.copy(javaScript = b)
            SiteSetting.IMAGES -> cur.copy(images = b)
            SiteSetting.POPUPS -> cur.copy(popups = b)
            SiteSetting.COOKIES -> cur.copy(cookies = b)
            SiteSetting.DESKTOP -> cur.copy(desktop = b)
            else -> cur
        }
        try {
            val empty = next.javaScript == null && next.images == null && next.popups == null &&
                next.cookies == null && next.desktop == null && next.appearance == null
            if (empty) dao.delete(next) else dao.insert(next)
        } catch (_: Exception) {}
    }

    /** Every site with at least one exception, by domain, with the settings it changes. */
    suspend fun sites(ctx: Context): Map<String, List<SiteSetting>> {
        val out = sortedMapOf<String, MutableList<SiteSetting>>()
        for (p in SitePermissionStore.all(ctx)) {
            val list = out.getOrPut(Urls.domainOf(p.origin)) { ArrayList() }
            SiteSetting.PERMISSIONS.filter { it.exception(p, null) != null }.forEach { if (it !in list) list += it }
        }
        val content = try { AppDb.get(ctx).domainSettingsDao().allOnce() } catch (_: Exception) { emptyList() }
        for (c in content) {
            val changed = SiteSetting.CONTENT.filter { it.exception(null, c) != null }
            if (changed.isNotEmpty()) out.getOrPut(c.domain) { ArrayList() } += changed
        }
        return out.filterValues { it.isNotEmpty() }
    }

    /** The sites that have their own value for [s]: (address to open the site by, value). */
    suspend fun of(ctx: Context, s: SiteSetting): List<Pair<String, Int>> {
        val kind = s.kind
        return if (kind != null) {
            SitePermissionStore.all(ctx).mapNotNull { p -> p.of(kind)?.let { p.origin to it } }
        } else {
            (try { AppDb.get(ctx).domainSettingsDao().allOnce() } catch (_: Exception) { emptyList() })
                .mapNotNull { c -> s.exception(null, c)?.let { "https://" + c.domain to it } }
        }.sortedBy { Urls.domainOf(it.first) }
    }

    /** Forgets every exception of the site of [url]. */
    suspend fun reset(ctx: Context, url: String) {
        val app = ctx.applicationContext
        val domain = Urls.domainOf(url)
        SitePermissionStore.all(app).filter { Urls.domainOf(it.origin) == domain }
            .forEach { SitePermissionStore.reset(app, it.origin) }
        for (s in SiteSetting.CONTENT) update(app, url, s, null)
    }
}

/**
 * Per-origin site permissions (scheme + host + port, as Chrome keeps them),
 * stored in site_permissions and mirrored in memory: page scripts and the
 * download path read them synchronously ([cached]).
 */
object SitePermissionStore {

    enum class Kind(val label: Int, val resource: String?, val appPermission: String?) {
        LOCATION(R.string.sp_location, null, Manifest.permission.ACCESS_FINE_LOCATION),
        CAMERA(R.string.sp_camera, PermissionRequest.RESOURCE_VIDEO_CAPTURE, Manifest.permission.CAMERA),
        MIC(R.string.sp_mic, PermissionRequest.RESOURCE_AUDIO_CAPTURE, Manifest.permission.RECORD_AUDIO),
        PROTECTED_MEDIA(R.string.sp_protected, PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID, null),
        MOTION(R.string.ss_motion, null, null),
        CLIPBOARD(R.string.ss_clipboard, null, null),
        SOUND(R.string.ss_sound, null, null),
        DOWNLOADS(R.string.ss_downloads, null, null);

        companion object {
            fun ofResource(r: String): Kind? = entries.firstOrNull { it.resource != null && it.resource == r }
        }
    }

    const val ALLOW = SiteState.ALLOW
    const val BLOCK = SiteState.BLOCK

    private val cache = ConcurrentHashMap<String, SitePermissionEntity>()
    @Volatile private var loaded = false
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Loads the table into memory; called at app start. */
    fun preload(ctx: Context) {
        val app = ctx.applicationContext
        io.launch { ensureLoaded(app) }
    }

    private suspend fun ensureLoaded(ctx: Context) {
        if (loaded) return
        try {
            AppDb.get(ctx).sitePermissionDao().allOnce().forEach { cache[it.origin] = it }
            loaded = true
        } catch (_: Exception) {}
    }

    /** From memory, for synchronous callers; null when the origin has nothing stored. */
    fun cached(origin: String): SitePermissionEntity? = cache[origin]

    suspend fun get(ctx: Context, origin: String): SitePermissionEntity {
        ensureLoaded(ctx)
        return cache[origin] ?: SitePermissionEntity(origin)
    }

    suspend fun all(ctx: Context): List<SitePermissionEntity> {
        ensureLoaded(ctx)
        return cache.values.filter { e -> Kind.entries.any { e.of(it) != null } }
    }

    /** Sets [kinds] of [origin] to [value] (null: back to the default), in the background. */
    fun set(ctx: Context, origin: String, kinds: Set<Kind>, value: Int?) {
        val app = ctx.applicationContext
        io.launch { update(app, origin, kinds, value) }
    }

    suspend fun update(ctx: Context, origin: String, kinds: Set<Kind>, value: Int?) {
        if (origin.isEmpty()) return
        ensureLoaded(ctx)
        var e = cache[origin] ?: SitePermissionEntity(origin)
        for (k in kinds) e = e.with(k, value)
        val dao = AppDb.get(ctx).sitePermissionDao()
        try {
            if (Kind.entries.all { e.of(it) == null }) { cache.remove(origin); dao.clear(origin) }
            else { cache[origin] = e; dao.insert(e) }
        } catch (_: Exception) {}
    }

    suspend fun reset(ctx: Context, origin: String) {
        cache.remove(origin)
        try { AppDb.get(ctx).sitePermissionDao().clear(origin) } catch (_: Exception) {}
    }
}

fun SitePermissionEntity.of(k: SitePermissionStore.Kind): Int? = when (k) {
    SitePermissionStore.Kind.LOCATION -> location
    SitePermissionStore.Kind.CAMERA -> camera
    SitePermissionStore.Kind.MIC -> mic
    SitePermissionStore.Kind.PROTECTED_MEDIA -> protectedMedia
    SitePermissionStore.Kind.MOTION -> motion
    SitePermissionStore.Kind.CLIPBOARD -> clipboard
    SitePermissionStore.Kind.SOUND -> sound
    SitePermissionStore.Kind.DOWNLOADS -> downloads
}

fun SitePermissionEntity.with(k: SitePermissionStore.Kind, v: Int?): SitePermissionEntity = when (k) {
    SitePermissionStore.Kind.LOCATION -> copy(location = v)
    SitePermissionStore.Kind.CAMERA -> copy(camera = v)
    SitePermissionStore.Kind.MIC -> copy(mic = v)
    SitePermissionStore.Kind.PROTECTED_MEDIA -> copy(protectedMedia = v)
    SitePermissionStore.Kind.MOTION -> copy(motion = v)
    SitePermissionStore.Kind.CLIPBOARD -> copy(clipboard = v)
    SitePermissionStore.Kind.SOUND -> copy(sound = v)
    SitePermissionStore.Kind.DOWNLOADS -> copy(downloads = v)
}

/**
 * What a page may do that only a script can enforce (motion sensors,
 * clipboard, sound): [SCRIPT] runs at document start and asks
 * [forHost] once per document.
 */
object PagePolicy {

    /** Letters for the blocked features: m motion, c clipboard, s sound. "" = nothing blocked. */
    fun forHost(host: String): String {
        if (host.isEmpty()) return ""
        val perms = SitePermissionStore.cached("https://$host") ?: SitePermissionStore.cached("http://$host")
        val sb = StringBuilder()
        if (SiteSetting.MOTION.effective(perms, null) == SiteState.BLOCK) sb.append('m')
        if (SiteSetting.CLIPBOARD.effective(perms, null) == SiteState.BLOCK) sb.append('c')
        if (SiteSetting.SOUND.effective(perms, null) == SiteState.BLOCK) sb.append('s')
        return sb.toString()
    }

    /** Download decision for a page at [pageUrl]: ASK, ALLOW or BLOCK. */
    fun downloads(pageUrl: String): Int =
        SiteSetting.DOWNLOADS.effective(SitePermissionStore.cached(Urls.originOf(pageUrl)), null)

    val SCRIPT = """
(function(){try{
if(window.__zpp)return;Object.defineProperty(window,'__zpp',{value:1});
var B=window.Zephyr;if(!B||!B.pagePolicy)return;
var f=B.pagePolicy(location.hostname)||'';if(!f)return;
var add=EventTarget.prototype.addEventListener;
if(f.indexOf('m')>=0){
 var mev={devicemotion:1,deviceorientation:1,deviceorientationabsolute:1};
 EventTarget.prototype.addEventListener=function(t){if(this===window&&mev[t])return;return add.apply(this,arguments)};
 ['ondevicemotion','ondeviceorientation','ondeviceorientationabsolute'].forEach(function(p){try{Object.defineProperty(window,p,{configurable:false,get:function(){return null},set:function(){}})}catch(e){}});
 ['Accelerometer','Gyroscope','LinearAccelerationSensor','AbsoluteOrientationSensor','RelativeOrientationSensor','GravitySensor','Magnetometer'].forEach(function(n){try{if(window[n])Object.defineProperty(window,n,{configurable:false,value:undefined})}catch(e){}});
}
if(f.indexOf('c')>=0&&navigator.clipboard){
 var no=function(){return Promise.reject(new DOMException('Blocked','NotAllowedError'))};
 ['read','readText','write','writeText'].forEach(function(m){try{Object.defineProperty(navigator.clipboard,m,{configurable:false,value:no})}catch(e){}});
 document.addEventListener('copy',function(e){e.stopImmediatePropagation()},true);
 document.addEventListener('paste',function(e){if(!e.isTrusted)e.stopImmediatePropagation()},true);
}
if(f.indexOf('s')>=0){
 var P=HTMLMediaElement.prototype,dm=Object.getOwnPropertyDescriptor(P,'muted');
 var mute=function(el){try{dm.set.call(el,true)}catch(e){}};
 var play=P.play;P.play=function(){mute(this);return play.apply(this,arguments)};
 try{Object.defineProperty(P,'muted',{configurable:true,get:function(){return dm.get.call(this)},set:function(){mute(this)}})}catch(e){}
 document.addEventListener('play',function(e){if(e.target instanceof HTMLMediaElement)mute(e.target)},true);
 ['AudioContext','webkitAudioContext'].forEach(function(n){var C=window[n];if(!C)return;
  window[n]=function(){var c=new C(arguments[0]);try{c.suspend()}catch(e){}c.resume=function(){return Promise.resolve()};return c};
  window[n].prototype=C.prototype});
}
}catch(e){}})();
""".trimIndent()
}
