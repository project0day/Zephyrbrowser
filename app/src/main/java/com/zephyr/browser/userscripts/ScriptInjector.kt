package com.zephyr.browser.userscripts

import android.content.Context
import com.zephyr.browser.Urls
import com.zephyr.browser.db.AppDb
import com.zephyr.browser.db.ScriptEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Userscript injection orchestrator (the piece that was missing in v1.7.1:
 * scripts were stored in Room but NEVER executed).
 *
 *  - Async cache: enabled scripts are read from Room once (IO dispatcher) into
 *    a volatile list; [refresh] re-reads it after every panel edit.
 *  - [ensureLoaded] kicks the first read off and is called from
 *    MainActivity.onPageStarted (covers app cold start) and from the scripts
 *    panel — it is idempotent and cheap.
 *  - [injectFor] builds ONE combined JavaScript string for a URL + run-at
 *    phase; MainActivity evaluates it via WebView.evaluateJavascript.
 *
 *  Scripts never run on non-http(s) pages (about:home, about:blank, data:),
 *  so internal pages and the Zephyr home are excluded by construction.
 *  Incognito tabs are skipped by the caller (MainActivity).
 *
 *  v1.9.27: the GM calls now go to the browser (GmBridge, GmStore) — see GM_HEAD.
 *  The notes below describe the page-side fallback.
 *
 *  GM API surface (Tampermonkey-compatible subset): GM_addStyle,
 *  GM_getValue / GM_setValue / GM_deleteValue / GM_listValues backed by
 *  localStorage under a per-script key prefix, GM_log, GM_xmlhttpRequest
 *  (minimal, page-context fetch — limited by CORS; cross-origin requests
 *  only succeed for servers that send permissive CORS headers, which is an
 *  accepted v1 limitation), GM.info / GM_info and unsafeWindow.
 *  Each script is wrapped in its own IIFE inside try/catch so one broken
 *  script can never kill the others.
 */
object ScriptInjector {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var appContext: Context? = null
    @Volatile private var scripts: List<ScriptEntity>? = null   // null = not loaded yet
    /** v1.9.27: each script's @require libraries, read from disk with the scripts */
    @Volatile private var requires: Map<Long, String> = emptyMap()
    @Volatile private var loadStarted = false

    /** Idempotent: starts the async DB read on first call. Safe from any thread. */
    fun ensureLoaded(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        if (scripts == null && !loadStarted) refresh()
    }

    /** Re-read enabled scripts from Room (call after any create/update/delete/toggle). */
    fun refresh() {
        val ctx = appContext ?: return
        loadStarted = true
        scope.launch {
            val list = try {
                AppDb.get(ctx).scriptDao().enabled()
            } catch (_: Exception) {
                emptyList()
            }
            requires = list.associate { s ->
                s.id to try { ScriptInstaller.requiresText(ctx, UserScriptMeta.parse(s.code)) } catch (_: Exception) { "" }
            }
            scripts = list
        }
    }

    /**
     * Combined JS for all enabled scripts that match [url] and declare this
     * [runAt] phase (document-start, document-end or document-idle). Empty
     * string when nothing applies — the caller skips the evaluateJavascript
     * round-trip entirely.
     */
    fun injectFor(url: String, runAt: String): String {
        if (!Urls.isHttp(url)) return ""            // never on internal pages
        val list = scripts ?: return ""             // cache not warm yet
        if (list.isEmpty()) return ""
        val parts = ArrayList<String>(list.size)
        for (s in list) {
            try {
                if (!s.enabled) continue                 // defensive: cache is loaded from enabled() only
                val meta = UserScriptMeta.parse(s.code)
                if (meta.runAt != runAt) continue
                if (!meta.matchesUrl(url)) continue
                if (!UserScriptMeta.domainsAllow(s.domains, url)) continue
                parts.add(wrapForExecution(s, meta))
            } catch (_: Exception) {
                // one broken script must never kill the others
            }
        }
        if (parts.isEmpty()) return ""
        return parts.joinToString("\n")
    }

    /** Stable per-script identity for GM storage keys: hash of name + code. */
    private fun scriptId(s: ScriptEntity): String =
        "z" + Integer.toHexString((s.name + "|" + s.code).hashCode())

    private fun wrapForExecution(s: ScriptEntity, meta: UserScriptMeta): String {
        val id = scriptId(s)
        val nameJson = JSONObject.quote(if (meta.name.isNotBlank()) meta.name else s.name)
        val ver = if (meta.version.isNotBlank()) meta.version else "1.0"
        val body = UserScriptMeta.stripHeader(s.code).trim()
        val head = GM_HEAD
            .replace("%ZSID%", id)
            .replace("%ZTOK%", tokenFor(s))
            .replace("%ZNAMEJSON%", nameJson)
            .replace("%ZVER%", ver)
        // v1.9.27: @require libraries run first, inside the same wrapper (they see GM_*)
        val libs = requires[s.id].orEmpty()
        return head + "\n" + libs + "\n" + body + "\n" + GM_FOOT
    }

    // ---- v1.9.27: tokens (see GmBridge) ----

    private val tokens = java.util.concurrent.ConcurrentHashMap<String, Long>()       // token → script id
    private val tokenOfScript = java.util.concurrent.ConcurrentHashMap<Long, String>()
    private val rng = java.security.SecureRandom()

    /** The script's token for this run of the app (made on first use). */
    private fun tokenFor(s: ScriptEntity): String = tokenOfScript.getOrPut(s.id) {
        val b = ByteArray(16).also { rng.nextBytes(it) }
        b.joinToString("") { "%02x".format(it) }.also { tokens[it] = s.id }
    }

    /** The ENABLED script a bridge call comes from, or null for an unknown token. */
    fun scriptForToken(token: String?): ScriptEntity? {
        val id = tokens[token ?: return null] ?: return null
        return scripts?.firstOrNull { it.id == id && it.enabled }
    }

    // GM sandbox prologue. Placeholders: %ZSID%, %ZTOK%, %ZNAMEJSON%, %ZVER% — the
    // user code itself is appended AFTER these replacements, so user text can never
    // collide with them. No dollar signs in this literal (Kotlin raw strings
    // interpolate dollar signs).
    //
    // v1.9.27: with the bridge pinned by GmBridge.BOOT (window.__zgm) the GM
    // calls go to the browser: storage of the script's own, xmlHttpRequest without
    // CORS (@connect hosts), menu commands, notifications, clipboard, new tabs.
    // Without it (a WebView with no document-start scripts) the old page-side
    // versions remain. The token goes only into direct calls of __zgm's frozen,
    // bound functions — nothing on the way can be replaced by the page.
    //
    // Measured on YouTube (CDP): onPageFinished fires several times for one
    // document, so a script ran 3x — the document now remembers which scripts
    // ran in it (once per document, like Tampermonkey). And pages that require
    // Trusted Types (YouTube) threw on every innerHTML a script set: extensions
    // run in an isolated world where that rule does not apply, a WebView has no
    // such world — so a pass-through default policy is created, only on pages
    // where a userscript actually runs, and only if the page has none.
    private const val GM_HEAD = """
(function(){
"use strict";
var __zd=document;
if(__zd.__zus&&__zd.__zus["%ZSID%"])return;
try{if(!__zd.__zus)Object.defineProperty(__zd,"__zus",{value:{},enumerable:false});__zd.__zus["%ZSID%"]=1;}catch(e){}
try{var __tt=window.trustedTypes;if(__tt&&__tt.createPolicy&&!__tt.defaultPolicy)__tt.createPolicy("default",{createHTML:function(s){return s;},createScript:function(s){return s;},createScriptURL:function(s){return s;}});}catch(e){}
var __zt="%ZTOK%",__zg=window.__zgm||null,__zp="zgm:%ZSID%:";
function __ls(){try{return window.localStorage;}catch(e){return null;}}
var GM={
 info:{script:{name:%ZNAMEJSON%,version:"%ZVER%"},scriptHandler:"Zephyr",scriptHandlerVersion:"1.9.27"},
 addStyle:function(css){try{var s=document.createElement("style");s.textContent=String(css);(document.head||document.documentElement).appendChild(s);return s;}catch(e){return null;}},
 getValue:function(k,d){try{var r=__zg?__zg.get(__zt,String(k)):__ls().getItem(__zp+k);if(r===null||r===undefined)return d;return JSON.parse(r);}catch(e){return d;}},
 setValue:function(k,v){try{var j=JSON.stringify(v===undefined?null:v);if(__zg)__zg.set(__zt,String(k),j);else __ls().setItem(__zp+k,j);}catch(e){}},
 deleteValue:function(k){try{if(__zg)__zg.del(__zt,String(k));else __ls().removeItem(__zp+k);}catch(e){}},
 listValues:function(){try{if(__zg)return JSON.parse(__zg.list(__zt)||"[]");var a=[],l=__ls();for(var i=0;i<l.length;i++){var key=l.key(i);if(key&&key.indexOf(__zp)===0)a.push(key.substring(__zp.length));}return a;}catch(e){return [];}},
 log:function(){try{var a=["[ZephyrUS]"].concat(Array.prototype.slice.call(arguments));console.log.apply(console,a);}catch(e){}},
 registerMenuCommand:function(caption,fn){try{if(!__zg||typeof fn!=="function")return null;var id=__zg.reg(fn);__zg.menu(__zt,String(caption),id);return id;}catch(e){return null;}},
 unregisterMenuCommand:function(id){try{if(__zg)__zg.unmenu(__zt,String(id));}catch(e){}},
 notification:function(a,b){try{if(!__zg)return;var o=(a&&typeof a==="object")?a:{text:a,title:b};__zg.notify(__zt,String(o.title||""),String(o.text||""));}catch(e){}},
 setClipboard:function(t){try{if(__zg)__zg.clip(__zt,String(t));}catch(e){}},
 openInTab:function(u,o){try{if(!__zg)return;var bg=o===true||!!(o&&(o.active===false||o.loadInBackground));__zg.open(__zt,String(new URL(u,location.href)),bg);}catch(e){}}
};
GM.xmlHttpRequest=function(d){
 try{
  if(!d||!d.url)return;
  if(__zg){
   var id=__zg.reg(function(r){try{var f=r&&r.error?d.onerror:d.onload;if(f)f(r);if(d.onloadend)d.onloadend(r);}catch(e){}});
   __zg.xhr(__zt,JSON.stringify({method:d.method||"GET",url:String(new URL(d.url,location.href)),headers:d.headers||{},
    data:d.data==null?null:String(d.data),timeout:d.timeout||0,anonymous:!!d.anonymous}),id);
   return;
  }
  var m=(d.method||"GET").toUpperCase();
  var o={method:m,headers:d.headers||{}};
  if(m!=="GET"&&m!=="HEAD"&&d.data!=null){o.body=typeof d.data==="string"?d.data:String(d.data);}
  fetch(d.url,o).then(function(r){
   r.text().then(function(t){
    try{if(d.onload)d.onload({status:r.status,readyState:4,responseText:t,responseURL:d.url,finalUrl:d.url});}catch(e){}
   });
  }).catch(function(err){try{if(d.onerror)d.onerror({error:err&&err.message?err.message:String(err)});}catch(e){}});
 }catch(e){}
};
var GM_addStyle=GM.addStyle,GM_getValue=GM.getValue,GM_setValue=GM.setValue,
    GM_deleteValue=GM.deleteValue,GM_listValues=GM.listValues,GM_log=GM.log,
    GM_xmlhttpRequest=GM.xmlHttpRequest,GM_info=GM.info,unsafeWindow=window,
    GM_registerMenuCommand=GM.registerMenuCommand,GM_unregisterMenuCommand=GM.unregisterMenuCommand,
    GM_notification=GM.notification,GM_setClipboard=GM.setClipboard,GM_openInTab=GM.openInTab;
GM.xmlhttpRequest=GM.xmlHttpRequest;
try{
"""

    private const val GM_FOOT = """
}catch(__ze){try{console.warn("[ZephyrUS]",__ze);}catch(__e2){}}
})();
"""
}
