package com.zephyr.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL

/**
 * v1.9.20 (user: «системный плеер — чтобы, когда смотрю или слушаю, плеер попал
 * в шторку и мог паузу нажать»): a Chrome-style media notification.
 *
 * Pages report play / pause of their <video>/<audio> (every frame, so iframe
 * players too) through [MediaControls.MEDIA_HOOK] → ZephyrBridge.onMediaState.
 * This object keeps ONE system MediaSession for the tab that played last and
 * shows a MediaStyle notification: ⟲10 · play/pause · 10⟳ · ✕. The lock screen,
 * Bluetooth headsets and the shade's media card drive the same session.
 *
 * While something plays, [MediaPlaybackService] holds the notification in the
 * foreground so the system does not kill the browser mid-song; on pause the
 * service steps down and the card stays (swipe-able). Commands go back to the
 * page through [commander] (MainActivity), which forwards them into all frames.
 */
object MediaControls {
    private const val CHANNEL = "media_playback"
    const val NOTIF_ID = 7301
    const val ACTION = "com.zephyr.browser.MEDIA_ACTION"
    const val EXTRA_CMD = "cmd"
    const val ACTION_OPEN_TAB = "com.zephyr.browser.OPEN_MEDIA_TAB"

    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var session: MediaSession? = null

    @Volatile var tabId: Long = 0L; private set
    private var playing = false
    private var title = ""
    private var artist = ""
    private var artUrl = ""
    private var art: Bitmap? = null
    private var durationMs = 0L
    private var positionMs = 0L

    /** MainActivity: (tabId, command, argSeconds) → run it in that tab's page. */
    var commander: ((Long, String, Double) -> Unit)? = null
    /** MainActivity: fallback artwork (favicon / preview) for a tab. */
    var artProvider: ((Long) -> Bitmap?)? = null

    fun init(ctx: Context) {
        if (!::app.isInitialized) app = ctx.applicationContext
    }

    /** From the page (main thread). */
    fun onState(ctx: Context, tab: Long, isPlaying: Boolean, t: String, a: String, artwork: String,
                durSec: Double, posSec: Double, fallbackTitle: String, host: String) {
        init(ctx)
        // a paused report from ANOTHER tab never steals the card
        if (!isPlaying && tab != tabId) return
        val newTab = tab != tabId
        tabId = tab
        playing = isPlaying
        title = t.ifBlank { fallbackTitle }.ifBlank { host }
        artist = a.ifBlank { host }
        durationMs = if (durSec.isFinite() && durSec > 0) (durSec * 1000).toLong() else 0L
        positionMs = if (posSec.isFinite() && posSec > 0) (posSec * 1000).toLong() else 0L
        if (newTab || artwork != artUrl) {
            artUrl = artwork
            art = artProvider?.invoke(tab)
            if (artwork.startsWith("http")) loadArt(artwork)
        }
        publish()
    }

    /** The media tab was closed / navigated away / burned. */
    fun clear(tab: Long? = null) {
        if (tab != null && tab != tabId) return
        if (!::app.isInitialized) return
        tabId = 0L; playing = false
        try { session?.isActive = false; session?.release() } catch (_: Exception) {}
        session = null
        try { app.stopService(Intent(app, MediaPlaybackService::class.java)) } catch (_: Exception) {}
        try { nm().cancel(NOTIF_ID) } catch (_: Exception) {}
    }

    /** Notification buttons / session callbacks. */
    fun command(cmd: String) {
        val id = tabId
        if (id == 0L) return
        when (cmd) {
            "close" -> { commander?.invoke(id, "pause", 0.0); clear() }
            "toggle" -> commander?.invoke(id, if (playing) "pause" else "play", 0.0)
            "back" -> commander?.invoke(id, "seek", -10.0)
            "fwd" -> commander?.invoke(id, "seek", 10.0)
            else -> commander?.invoke(id, cmd, 0.0)
        }
    }

    // ---------------- internals ----------------

    private fun nm() = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun loadArt(url: String) {
        Thread {
            val b = try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 5000
                val raw = c.inputStream.use { BitmapFactory.decodeStream(it) }
                c.disconnect()
                raw?.let { scale(it) }
            } catch (_: Exception) { null }
            if (b != null) main.post { if (artUrl == url) { art = b; publish() } }
        }.start()
    }

    private fun scale(b: Bitmap): Bitmap {
        val max = 512
        if (b.width <= max && b.height <= max) return b
        val s = max.toFloat() / maxOf(b.width, b.height)
        return Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
    }

    private fun ensureSession(): MediaSession {
        session?.let { return it }
        val s = MediaSession(app, "ZephyrMedia")
        s.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = command("play")
            override fun onPause() = command("pause")
            override fun onStop() = command("close")
            override fun onRewind() = command("back")
            override fun onFastForward() = command("fwd")
            override fun onSkipToPrevious() = command("back")
            override fun onSkipToNext() = command("fwd")
            override fun onSeekTo(pos: Long) {
                val id = tabId
                if (id != 0L) commander?.invoke(id, "seekto", pos / 1000.0)
            }
        })
        // v1.9.22: a tap opens the tab that plays (MainActivity reads [tabId])
        val open = Intent(app, MainActivity::class.java).setAction(ACTION_OPEN_TAB)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        s.setSessionActivity(PendingIntent.getActivity(app, 0, open,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        session = s
        return s
    }

    private fun pi(cmd: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(app, code,
            Intent(app, MediaActionReceiver::class.java).setAction(ACTION).putExtra(EXTRA_CMD, cmd),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun publish() {
        val s = ensureSession()
        s.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs)
            .apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
            .build())
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT or
                (if (durationMs > 0) PlaybackState.ACTION_SEEK_TO else 0L))
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                positionMs, if (playing) 1f else 0f)
            .build())
        s.isActive = true

        val n = build(s)
        if (playing) {
            // the service keeps the browser alive while it plays (also in the background)
            try {
                MediaPlaybackService.pending = n
                val i = Intent(app, MediaPlaybackService::class.java)
                if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i) else app.startService(i)
            } catch (_: Exception) {
                try { nm().notify(NOTIF_ID, n) } catch (_: Exception) {}
            }
        } else {
            MediaPlaybackService.stepDown()
            try { nm().notify(NOTIF_ID, n) } catch (_: Exception) {}
        }
    }

    private fun build(s: MediaSession): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            nm().createNotificationChannel(NotificationChannel(CHANNEL,
                app.getString(R.string.media_channel), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            })
        }
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(app, CHANNEL)
            else @Suppress("DEPRECATION") Notification.Builder(app)
        fun act(icon: Int, label: Int, cmd: String, code: Int) =
            Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(app, icon),
                app.getString(label), pi(cmd, code)).build()
        return b.setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(title)
            .setContentText(artist)
            .apply { art?.let { setLargeIcon(it) } }
            .setContentIntent(s.controller.sessionActivity)
            .setDeleteIntent(pi("close", 9))
            .setOngoing(playing)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(act(R.drawable.ic_player_replay, R.string.media_back10, "back", 1))
            .addAction(if (playing) act(R.drawable.ic_player_pause, R.string.media_pause, "pause", 2)
                       else act(R.drawable.ic_player_play, R.string.media_play, "play", 3))
            .addAction(act(R.drawable.ic_forward, R.string.media_fwd10, "fwd", 4))
            .addAction(act(R.drawable.ic_close, R.string.close, "close", 5))
            .setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken)
                .setShowActionsInCompactView(0, 1, 2))
            .build()
    }
}

/** Notification button presses → [MediaControls.command]. */
class MediaActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MediaControls.ACTION) return
        MediaControls.init(context)
        MediaControls.command(intent.getStringExtra(MediaControls.EXTRA_CMD) ?: return)
    }
}

/** Holds the media notification in the foreground while something plays. */
class MediaPlaybackService : Service() {
    companion object {
        @Volatile var pending: Notification? = null
        @Volatile private var instance: MediaPlaybackService? = null

        /** Paused → leave the foreground but KEEP the card (swipe-able). */
        fun stepDown() {
            val s = instance ?: return
            try {
                if (Build.VERSION.SDK_INT >= 24) s.stopForeground(STOP_FOREGROUND_DETACH)
                else @Suppress("DEPRECATION") s.stopForeground(false)
            } catch (_: Exception) {}
            s.stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        val n = pending
        if (n == null) { stopSelf(); return START_NOT_STICKY }
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(MediaControls.NOTIF_ID, n,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(MediaControls.NOTIF_ID, n)
        } catch (_: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }
}

/** v1.9.20: injected at document start into EVERY frame (iframe players too).
 *  Reports play/pause/ended of audible media to Zephyr.onMediaState and runs
 *  commands from the notification: window.__zMediaCmd(cmd, arg) acts on this
 *  frame's media and forwards the command to all child frames by postMessage.
 *  v1.9.27 (user: «на главной утуба, где только поиск, при сворачивании
 *  открывается плавающий плеер»): measured, m.youtube.com reuses the watched
 *  video's element for the muted feed preview — it resets the source
 *  ("emptied", no "pause") and plays muted, so the tab kept «playing». Playing
 *  now means audible right now, re-checked on emptied and volumechange too. */
const val MEDIA_HOOK = """(function(){if(window.__zMedia)return;window.__zMedia=1;
var last=null;
function meta(){var t='',a='',art='';try{var m=navigator.mediaSession&&navigator.mediaSession.metadata;
if(m){t=m.title||'';a=m.artist||'';if(m.artwork&&m.artwork.length)art=m.artwork[m.artwork.length-1].src||'';}}catch(e){}
if(!t){try{if(window.top===window)t=document.title||'';}catch(e){}}return [t,a,art];}
function aud(v){return !v.paused&&!v.ended&&!v.muted&&v.volume>0&&!(isFinite(v.duration)&&v.duration>0&&v.duration<4);}
function rep(v){try{var Z=window.Zephyr;if(!Z||!Z.onMediaState)return;var m=meta();
var vd=v.tagName==='VIDEO';
Z.onMediaState(aud(v),m[0],m[1],m[2],isFinite(v.duration)?v.duration:0,v.currentTime||0,location.host,vd?(v.videoWidth||16):0,vd?(v.videoHeight||9):0);}catch(e){}}
function on(e){var v=e.target;if(!v||!v.tagName)return;var tg=v.tagName;if(tg!=='VIDEO'&&tg!=='AUDIO')return;
if(aud(v)){last=v;rep(v);}else if(v===last)rep(v);}
['play','playing','pause','ended','emptied','volumechange'].forEach(function(n){document.addEventListener(n,on,true);});
var pipCss='[data-zf-focus]{position:fixed!important;left:0!important;top:0!important;right:auto!important;bottom:auto!important;width:100vw!important;height:calc(100vw * var(--zf-r,0.5625))!important;max-width:none!important;max-height:none!important;margin:0!important;transform:none!important;z-index:2147483647!important;background:#000!important;object-fit:contain!important}'+
'[data-zf-anc]{transform:none!important;filter:none!important;contain:none!important;will-change:auto!important;perspective:none!important;z-index:auto!important;backdrop-filter:none!important}';
function pipStyle(el,a){var st=document.getElementById('__zf_pip');
if(!st){st=document.createElement('style');st.id='__zf_pip';st.textContent=pipCss;(document.head||document.documentElement).appendChild(st);}
el.setAttribute('data-zf-focus','');try{el.style.setProperty('--zf-r',String(1/Math.min(2.39,Math.max(0.5625,+a||16/9))));}catch(e){}for(var a=el.parentElement;a&&a!==document.documentElement;a=a.parentElement)a.setAttribute('data-zf-anc','');}
function pipOff(){var n=document.querySelectorAll('[data-zf-focus],[data-zf-anc]');for(var i=0;i<n.length;i++){n[i].removeAttribute('data-zf-focus');n[i].removeAttribute('data-zf-anc');try{n[i].style.removeProperty('--zf-r');}catch(e){}}
var st=document.getElementById('__zf_pip');if(st)st.remove();}
function pipUp(a){if(window.parent!==window){try{window.parent.postMessage({__zpf:1,a:a},'*');}catch(e){}}}
function pick(){if(last&&last.isConnected)return last;var all=document.querySelectorAll('video,audio');
for(var i=0;i<all.length;i++){if(!all[i].paused)return all[i];}return null;}
window.__zMediaCmd=function(c,arg){var v=pick();
if(v){try{if(c==='play')v.play();else if(c==='pause')v.pause();
else if(c==='seek')v.currentTime=Math.max(0,(v.currentTime||0)+arg);
else if(c==='seekto')v.currentTime=Math.max(0,arg);
else if(c==='focuson'&&v.tagName==='VIDEO'){pipStyle(v,arg);pipUp(arg);}}catch(e){}}
if(c==='focusoff')pipOff();
for(var j=0;j<window.frames.length;j++){try{window.frames[j].postMessage({__zm:c,a:arg},'*');}catch(e){}}};
window.addEventListener('message',function(e){var d=e.data;
if(d&&typeof d==='object'&&d.__zpf){var fr=document.querySelectorAll('iframe');for(var k=0;k<fr.length;k++){if(fr[k].contentWindow===e.source){pipStyle(fr[k],d.a);pipUp(d.a);break;}}return;}
if(d&&typeof d==='object'&&d.__zm&&e.source===window.parent)window.__zMediaCmd(d.__zm,d.a);});
})();"""
