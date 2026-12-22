package com.zephyr.browser

import org.json.JSONArray

/**
 * Scriptlets of AdGuard (`example.com#%#//scriptlet('name', 'arg')`) and uBlock
 * Origin (`example.com##+js(name, arg)`) filter lists: small fixed functions run
 * at document start that defuse what a site's own script does to show ads
 * (set a flag, abort a property read, prune ad fields out of JSON, refuse an ad
 * request…). Only the functions in [RUNTIME] exist; the lists supply names and
 * arguments as data, so a list can never run code of its own.
 *
 * Only site-specific rules are kept: generic scriptlets would run on every page.
 */
object Scriptlets {

    class Call(val name: String, val args: List<String>) {
        val key: String get() = name + "\u0000" + args.joinToString("\u0000")
    }

    private val ALIASES = mapOf(
        "set" to "set-constant", "set-constant" to "set-constant",
        "aopr" to "abort-on-property-read", "abort-on-property-read" to "abort-on-property-read",
        "aopw" to "abort-on-property-write", "abort-on-property-write" to "abort-on-property-write",
        "acs" to "abort-current-script", "acis" to "abort-current-script",
        "abort-current-script" to "abort-current-script", "abort-current-inline-script" to "abort-current-script",
        "json-prune" to "json-prune",
        "no-fetch-if" to "prevent-fetch", "prevent-fetch" to "prevent-fetch",
        "no-xhr-if" to "prevent-xhr", "prevent-xhr" to "prevent-xhr",
        "nostif" to "prevent-setTimeout", "no-setTimeout-if" to "prevent-setTimeout",
        "prevent-setTimeout" to "prevent-setTimeout", "setTimeout-defuser" to "prevent-setTimeout",
        "nosiif" to "prevent-setInterval", "no-setInterval-if" to "prevent-setInterval",
        "prevent-setInterval" to "prevent-setInterval", "setInterval-defuser" to "prevent-setInterval",
        "nano-stb" to "adjust-setTimeout", "nano-setTimeout-booster" to "adjust-setTimeout",
        "adjust-setTimeout" to "adjust-setTimeout",
        "nano-sib" to "adjust-setInterval", "nano-setInterval-booster" to "adjust-setInterval",
        "adjust-setInterval" to "adjust-setInterval",
        "ra" to "remove-attr", "remove-attr" to "remove-attr",
        "rc" to "remove-class", "remove-class" to "remove-class",
        "nowoif" to "prevent-window-open", "no-window-open-if" to "prevent-window-open",
        "window.open-defuser" to "prevent-window-open", "prevent-window-open" to "prevent-window-open",
        "aeld" to "prevent-addEventListener", "addEventListener-defuser" to "prevent-addEventListener",
        "prevent-addEventListener" to "prevent-addEventListener",
    )

    /** `'name', 'a', 'b'` (AdGuard: quoted) → a call, or null for an unknown scriptlet. */
    fun parseAdGuard(body: String): Call? {
        val args = ArrayList<String>()
        var i = 0
        while (i < body.length) {
            val q = body[i]
            if (q == '\'' || q == '"') {
                val sb = StringBuilder()
                i++
                while (i < body.length && body[i] != q) {
                    if (body[i] == '\\' && i + 1 < body.length) i++
                    sb.append(body[i]); i++
                }
                args.add(sb.toString())
            }
            i++
        }
        return call(args)
    }

    /** `name, a, b` (uBO: unquoted, `\,` is a literal comma) → a call, or null. */
    fun parseUbo(body: String): Call? {
        val args = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < body.length) {
            val c = body[i]
            when {
                c == '\\' && i + 1 < body.length && body[i + 1] == ',' -> { sb.append(','); i++ }
                c == ',' -> { args.add(sb.toString().trim()); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        if (sb.isNotBlank() || args.isNotEmpty()) args.add(sb.toString().trim())
        return call(args)
    }

    private fun call(args: List<String>): Call? {
        val raw = args.firstOrNull()?.trim()?.removePrefix("ubo-")?.removeSuffix(".js") ?: return null
        val name = ALIASES[raw] ?: return null
        return Call(name, args.drop(1).take(4))
    }

    fun toJson(calls: List<Call>): String {
        val a = JSONArray()
        for (c in calls) a.put(JSONArray().put(c.name).apply { c.args.forEach { put(it) } })
        return a.toString()
    }

    /**
     * Document-start script for every frame: asks the browser which scriptlets
     * apply to this host (data only) and runs the matching built-in functions.
     */
    val RUNTIME = """
(function(){try{
if(window.__zsl)return;Object.defineProperty(window,'__zsl',{value:1});
var B=window.Zephyr;if(!B||!B.scriptlets)return;
var raw=B.scriptlets(location.hostname);if(!raw||raw==='[]')return;
var list=JSON.parse(raw);
function pat(s){if(!s)return null;if(s.length>2&&s[0]==='/'&&s[s.length-1]==='/'){try{return new RegExp(s.slice(1,-1))}catch(e){return null}}return{test:function(v){return String(v).indexOf(s)!==-1}}}
function val(v){switch(v){case'undefined':return undefined;case'false':return false;case'true':return true;case'null':return null;
case'noopFunc':return function(){};case'trueFunc':return function(){return true};case'falseFunc':return function(){return false};
case'emptyArr':return[];case'emptyObj':return{};case'':case'emptyStr':return'';case'yes':return'yes';case'no':return'no';
case'-1':return -1;}if(v!==""&&String(+v)===v&&+v>=0&&+v<=32767)return +v;return undefined}
function chain(path,onLeaf){var parts=path.split('.');
 (function walk(owner,i){var p=parts[i];if(owner==null)return;
  if(i===parts.length-1){onLeaf(owner,p);return}
  var cur=owner[p];if(cur&&(typeof cur==='object'||typeof cur==='function')){walk(cur,i+1);return}
  var held;try{Object.defineProperty(owner,p,{configurable:true,get:function(){return held},set:function(v){held=v;if(v&&(typeof v==='object'||typeof v==='function'))walk(v,i+1)}})}catch(e){}
 })(window,0)}
function abortErr(){return new ReferenceError('zephyr')}
function prune(o,paths){if(!o||typeof o!=='object')return o;
 paths.forEach(function(p){(function del(obj,parts){if(!obj||typeof obj!=='object')return;var k=parts[0];
  if(parts.length===1){if(k==='[]'||k==='*'){if(Array.isArray(obj))obj.length=0}else delete obj[k];return}
  if(k==='[]'||k==='*'){Object.keys(obj).forEach(function(kk){del(obj[kk],parts.slice(1))});return}
  del(obj[k],parts.slice(1))})(o,p.split('.'))});return o}
function has(o,paths){return paths.every(function(p){var c=o;var ps=p.split('.');for(var i=0;i<ps.length;i++){if(c==null||typeof c!=='object'||!(ps[i] in c))return false;c=c[ps[i]]}return true})}
function onDom(fn){if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',fn);else fn();
 try{new MutationObserver(function(){fn()}).observe(document.documentElement,{childList:true,subtree:true})}catch(e){}}
var S={
'set-constant':function(path,v){var value=val(v);chain(path,function(o,p){try{Object.defineProperty(o,p,{configurable:false,get:function(){return value},set:function(){}})}catch(e){}})},
'abort-on-property-read':function(path){chain(path,function(o,p){try{Object.defineProperty(o,p,{configurable:false,get:function(){throw abortErr()},set:function(){}})}catch(e){}})},
'abort-on-property-write':function(path){chain(path,function(o,p){try{Object.defineProperty(o,p,{configurable:false,get:function(){return undefined},set:function(){throw abortErr()}})}catch(e){}})},
'abort-current-script':function(path,search){var re=pat(search);chain(path,function(o,p){var held=o[p];
 function check(){var s=document.currentScript;if(s&&s instanceof HTMLScriptElement){var t=s.src||s.textContent||'';if(!re||re.test(t))throw abortErr()}}
 try{Object.defineProperty(o,p,{configurable:true,get:function(){check();return held},set:function(v){check();held=v}})}catch(e){}})},
'json-prune':function(props,req){var paths=(props||'').split(/\s+/).filter(Boolean),need=(req||'').split(/\s+/).filter(Boolean);
 function fix(o){if(paths.length&&(!need.length||has(o,need)))prune(o,paths);return o}
 var parse=JSON.parse;JSON.parse=function(){return fix(parse.apply(this,arguments))};
 if(window.Response){var rj=Response.prototype.json;Response.prototype.json=function(){return rj.apply(this,arguments).then(fix)}}},
'prevent-fetch':function(p){var re=pat(p||'/.^/');if(!window.fetch)return;var f=window.fetch;
 window.fetch=function(input){var u=typeof input==='string'?input:(input&&input.url)||'';if(p===''||p==='*'||re&&re.test(u))return Promise.resolve(new Response('',{status:200}));return f.apply(this,arguments)}},
'prevent-xhr':function(p){var re=pat(p||'/.^/');var X=XMLHttpRequest.prototype,open=X.open,send=X.send;
 X.open=function(m,u){this.__zb=(p===''||p==='*'||re&&re.test(u));return open.apply(this,arguments)};
 X.send=function(){if(!this.__zb)return send.apply(this,arguments);var x=this;
  Object.defineProperties(x,{readyState:{value:4},status:{value:200},responseText:{value:''},response:{value:''}});
  setTimeout(function(){try{x.dispatchEvent(new Event('readystatechange'));x.dispatchEvent(new Event('load'));x.dispatchEvent(new Event('loadend'))}catch(e){}},1)}},
'prevent-setTimeout':function(s,d){var re=pat(s),dl=d?+d:null,o=window.setTimeout;
 window.setTimeout=function(fn,ms){var t=String(fn);if((!re||re.test(t))&&(dl===null||isNaN(dl)||+ms===dl))return 0;return o.apply(this,arguments)}},
'prevent-setInterval':function(s,d){var re=pat(s),dl=d?+d:null,o=window.setInterval;
 window.setInterval=function(fn,ms){var t=String(fn);if((!re||re.test(t))&&(dl===null||isNaN(dl)||+ms===dl))return 0;return o.apply(this,arguments)}},
'adjust-setTimeout':function(s,d,b){var re=pat(s),dl=d?+d:1000,k=b?+b:0.05,o=window.setTimeout;
 window.setTimeout=function(fn,ms){var a=Array.prototype.slice.call(arguments);if((!re||re.test(String(fn)))&&+ms===dl)a[1]=ms*k;return o.apply(this,a)}},
'adjust-setInterval':function(s,d,b){var re=pat(s),dl=d?+d:1000,k=b?+b:0.05,o=window.setInterval;
 window.setInterval=function(fn,ms){var a=Array.prototype.slice.call(arguments);if((!re||re.test(String(fn)))&&+ms===dl)a[1]=ms*k;return o.apply(this,a)}},
'remove-attr':function(attrs,sel){var as=(attrs||'').split('|').filter(Boolean);if(!as.length)return;
 onDom(function(){try{document.querySelectorAll(sel||as.map(function(a){return'['+a+']'}).join(',')).forEach(function(el){as.forEach(function(a){el.removeAttribute(a)})})}catch(e){}})},
'remove-class':function(cls,sel){var cs=(cls||'').split('|').filter(Boolean);if(!cs.length)return;
 onDom(function(){try{document.querySelectorAll(sel||cs.map(function(c){return'.'+c}).join(',')).forEach(function(el){cs.forEach(function(c){el.classList.remove(c)})})}catch(e){}})},
'prevent-window-open':function(p){var re=pat(p),o=window.open;
 window.open=function(u){if(!re||re.test(String(u||'')))return null;return o.apply(this,arguments)}},
'prevent-addEventListener':function(type,s){var tr=pat(type),re=pat(s),o=EventTarget.prototype.addEventListener;
 EventTarget.prototype.addEventListener=function(t,fn){if((!tr||tr.test(t))&&(!re||re.test(String(fn))))return;return o.apply(this,arguments)}}
};
list.forEach(function(c){var f=S[c[0]];if(f){try{f.apply(null,c.slice(1))}catch(e){}}});
}catch(e){}})();
""".trimIndent()
}
