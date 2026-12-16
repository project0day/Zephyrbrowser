package com.zephyr.browser

import org.json.JSONObject

/**
 * v1.9.24 (user: «хочу сайт в тёмном режиме — они как-то плохо всё отрабатывают;
 * больше цветов, а лучше выбрать на свой вкус»): page looks by PALETTE.
 *
 * The old dark look stacked two mechanisms that undid each other — WebView's
 * algorithmic darkening and a CSS `invert(1)` filter on <html> — so pages came
 * out light, negative, or with broken fixed headers; it also arrived only after
 * the load (white flash) and was lost by single-page sites.
 *
 * Now a page script ([HOOK], at document start, every frame) recolors what the
 * page paints: backgrounds, text and borders are moved into the palette by their
 * lightness (colored ones keep their hue), images and video stay untouched. A
 * site that is already dark is left alone under a dark palette. It follows the
 * page as it changes (MutationObserver) and switches live via [liveJs].
 *
 * Appearance ids are stored in prefs and per-site settings, so the old ones
 * keep their numbers: 0 system, 1 light, 2 dark, 3 sepia, 4 gray, 5 contrast;
 * new: 6 black (AMOLED), 7 night blue, 8 forest, 9 mint, 10 sky, 11 custom.
 */
object PageTheme {

    const val SYSTEM = 0
    const val LIGHT = 1
    const val DARK = 2
    const val SEPIA = 3
    const val GRAY = 4
    const val CONTRAST = 5
    const val BLACK = 6
    const val NIGHT_BLUE = 7
    const val FOREST = 8
    const val MINT = 9
    const val SKY = 10
    const val CUSTOM = 11
    const val COUNT = 12

    /** The order of the pickers: dark looks, light looks, filters, own color. */
    val ORDER = intArrayOf(SYSTEM, LIGHT, DARK, BLACK, NIGHT_BLUE, FOREST, SEPIA, MINT, SKY, GRAY, CONTRAST, CUSTOM)

    fun nameRes(a: Int): Int = when (a) {
        LIGHT -> R.string.appearance_light
        DARK -> R.string.appearance_dark
        SEPIA -> R.string.appearance_sepia
        GRAY -> R.string.appearance_gray
        CONTRAST -> R.string.appearance_contrast
        BLACK -> R.string.appearance_black
        NIGHT_BLUE -> R.string.appearance_night_blue
        FOREST -> R.string.appearance_forest
        MINT -> R.string.appearance_mint
        SKY -> R.string.appearance_sky
        CUSTOM -> R.string.appearance_custom
        else -> R.string.appearance_system
    }

    data class Palette(val bg: Int, val fg: Int)

    /** The palette of [a]; null for looks that don't recolor (system, light, filters). */
    fun palette(a: Int): Palette? = when (a) {
        DARK -> Palette(0xFF16181D.toInt(), 0xFFE3E5E8.toInt())
        BLACK -> Palette(0xFF000000.toInt(), 0xFFD9D9D9.toInt())
        NIGHT_BLUE -> Palette(0xFF0E1726.toInt(), 0xFFD3DEEE.toInt())
        FOREST -> Palette(0xFF101C16.toInt(), 0xFFD2E4D8.toInt())
        SEPIA -> Palette(0xFFF4ECD8.toInt(), 0xFF433422.toInt())
        MINT -> Palette(0xFFE4F2EA.toInt(), 0xFF1B3326.toInt())
        SKY -> Palette(0xFFE6EEF8.toInt(), 0xFF172638.toInt())
        CUSTOM -> Prefs.pageCustomBg.let { bg -> Palette(bg, Prefs.pageCustomFg.takeIf { it != 0 } ?: autoText(bg)) }
        else -> null
    }

    /** Readable text for [bg]: its own hue, far toward white or black. */
    fun autoText(bg: Int): Int =
        if (ThemePalette.isDarkColor(bg)) ThemePalette.mix(bg, 0xFFFFFFFF.toInt(), 0.86f)
        else ThemePalette.mix(bg, 0xFF000000.toInt(), 0.84f)

    fun isFilter(a: Int) = a == GRAY || a == CONTRAST

    /** What the WebView paints before the page (no white flash under a dark look). */
    fun baseColor(a: Int, incognito: Boolean): Int = when {
        incognito -> 0xFF241A3D.toInt()
        else -> palette(a)?.bg ?: 0xFFFFFFFF.toInt()
    }

    /** The configuration [HOOK] asks for: `{"bg":"#…","fg":"#…"}`, "" for none. */
    fun config(a: Int): String {
        val p = palette(a) ?: return ""
        return JSONObject().put("bg", hex(p.bg)).put("fg", hex(p.fg)).toString()
    }

    /** Switches the open page's look now (its frames follow on the next load). */
    fun liveJs(a: Int): String =
        "(function(){try{window.__zLook&&window.__zLook(${config(a).ifEmpty { "null" }});}catch(e){}})();"

    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    const val HOOK = """
(function(){
  if (window.__zLook) return;
  var SVG = 'http://www.w3.org/2000/svg';
  var SKIP = {HTML:1,HEAD:1,IMG:1,VIDEO:1,CANVAS:1,PICTURE:1,IFRAME:1,FRAME:1,SCRIPT:1,STYLE:1,NOSCRIPT:1,
    OBJECT:1,EMBED:1,LINK:1,META:1,TITLE:1,BR:1,SOURCE:1,TRACK:1,TEMPLATE:1};
  var P = null, active = false, st = null, obs = null;
  var orig = new WeakMap(), outs = new Set(), queue = [], queued = new Set(), scheduled = false;

  function parse(s){
    var m = /rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:\s*[,\/]\s*([\d.]+)(%?))?/.exec(s || '');
    if (!m) return null;
    var a = m[4] == null ? 1 : (m[5] ? parseFloat(m[4]) / 100 : +m[4]);
    return [+m[1], +m[2], +m[3], a];
  }
  function hex(h){ return [parseInt(h.substr(1,2),16), parseInt(h.substr(3,2),16), parseInt(h.substr(5,2),16), 1]; }
  function hsl(c){
    var r = c[0]/255, g = c[1]/255, b = c[2]/255, mx = Math.max(r,g,b), mn = Math.min(r,g,b);
    var l = (mx + mn) / 2, h = 0, s = 0, d = mx - mn;
    if (d) {
      s = l > 0.5 ? d / (2 - mx - mn) : d / (mx + mn);
      h = mx === r ? (g - b) / d + (g < b ? 6 : 0) : mx === g ? (b - r) / d + 2 : (r - g) / d + 4;
      h *= 60;
    }
    return [h, s, l];
  }
  function rgbOf(h, s, l){
    function f(n){ var k = (n + h / 30) % 12, a = s * Math.min(l, 1 - l);
      return 255 * (l - a * Math.max(-1, Math.min(k - 3, 9 - k, 1))); }
    return [f(0), f(8), f(4)];
  }
  /* the exact text getComputedStyle gives back, so our own colors are recognized */
  function out(c, a){
    var r = Math.round(c[0]), g = Math.round(c[1]), b = Math.round(c[2]);
    a = Math.round(a * 1000) / 1000;
    var s = a >= 1 ? 'rgb(' + r + ', ' + g + ', ' + b + ')' : 'rgba(' + r + ', ' + g + ', ' + b + ', ' + a + ')';
    outs.add(s);
    return s;
  }
  function mix(a, b, w){ return [a[0] + (b[0]-a[0]) * w, a[1] + (b[1]-a[1]) * w, a[2] + (b[2]-a[2]) * w]; }
  function neutral(x){ return x[1] < 0.22 || x[2] > 0.94 || x[2] < 0.06; }
  /* lo: how close to the page's own background a color is (1 = the same) */
  function lo(x){ return P.inv ? 1 - x[2] : x[2]; }

  function mapBg(c){
    var x = hsl(c), k = 1 - lo(x);
    if (neutral(x)) return out(mix(P.bg, P.fg, k * 0.3), c[3]);
    return out(rgbOf(x[0], Math.min(x[1], 0.7), P.lb + (P.lf - P.lb) * (0.12 + k * 0.25)), c[3]);
  }
  function mapFg(c){
    var x = hsl(c), t = 1 - lo(x);
    if (x[1] < 0.25 || x[2] < 0.08 || x[2] > 0.95) return out(mix(P.bg, P.fg, 0.6 + 0.4 * t), c[3]);
    return out(rgbOf(x[0], Math.min(x[1], 0.85), P.dark ? 0.72 : 0.34), c[3]);
  }
  function mapBorder(c){
    var x = hsl(c);
    return out(mix(P.bg, P.fg, 0.14 + (1 - lo(x)) * 0.3), c[3]);
  }

  function textual(el){
    if (el.namespaceURI === SVG) return true;
    var t = el.tagName;
    if (t === 'INPUT' || t === 'TEXTAREA' || t === 'SELECT' || t === 'BUTTON' || t === 'A') return true;
    for (var n = el.firstChild; n; n = n.nextSibling) if (n.nodeType === 3 && /\S/.test(n.data)) return true;
    return false;
  }
  function plan(el){
    var cs = getComputedStyle(el), w = [];
    if (el.namespaceURI !== SVG) {
      var b = parse(cs.backgroundColor), hasBg = b && b[3] > 0.05 && !outs.has(cs.backgroundColor);
      if (hasBg) w.push(['background-color', mapBg(b)]);
      var bi = cs.backgroundImage;
      if (bi && bi !== 'none' && bi.indexOf('gradient') >= 0 && bi.indexOf('url(') < 0) {
        var g = parse(bi);
        w.push(['background-image', 'none']);
        if (g && !hasBg) w.push(['background-color', mapBg(g)]);
      }
      if (cs.borderTopWidth !== '0px' || cs.borderBottomWidth !== '0px' || cs.borderLeftWidth !== '0px' || cs.borderRightWidth !== '0px') {
        var bc = parse(cs.borderTopColor);
        if (bc && bc[3] > 0.05 && !outs.has(cs.borderTopColor)) w.push(['border-color', mapBorder(bc)]);
      }
    }
    /* an inherited color is already ours — mapping it again would dim it */
    if (textual(el) && !outs.has(cs.color)) { var f = parse(cs.color); if (f) w.push(['color', mapFg(f)]); }
    return w;
  }
  function write(el, w){
    if (!w.length) return;
    var saved = [];
    for (var i = 0; i < w.length; i++) {
      var p = w[i][0], old = el.style.getPropertyValue(p), pri = el.style.getPropertyPriority(p);
      el.style.setProperty(p, w[i][1], 'important');
      saved.push([p, old, pri, el.style.getPropertyValue(p)]);
    }
    orig.set(el, saved);
  }
  /* puts the page's own inline values back — unless the page has changed them since */
  function restore(el){
    var s = orig.get(el);
    if (!s) return;
    orig.delete(el);
    for (var i = 0; i < s.length; i++) {
      if (el.style.getPropertyValue(s[i][0]) !== s[i][3]) continue;
      if (s[i][1]) el.style.setProperty(s[i][0], s[i][1], s[i][2]); else el.style.removeProperty(s[i][0]);
    }
  }

  function push(el){ if (!queued.has(el)) { queued.add(el); queue.push(el); } }
  function enqueue(el, deep){
    if (!el || el.nodeType !== 1) return;
    push(el);
    if (deep) { var all = el.getElementsByTagName('*'); for (var i = 0; i < all.length; i++) push(all[i]); }
    schedule();
  }
  /* v1.9.24: the next task, not the next frame — WebView gives no frames to a
     page it does not draw (a tab loading in the background, the browser
     paused, a link opened from another app), and the queue waited there: the
     page stayed white until it was shown, or for good */
  var tick = null;
  try { tick = new MessageChannel(); tick.port1.onmessage = function(){ run(); }; } catch (e) {}
  function schedule(){
    if (scheduled) return;
    scheduled = true;
    if (tick) tick.port2.postMessage(0); else setTimeout(run, 0);
  }
  /* works through the queue for ~30 ms, then yields to the page */
  function run(){
    scheduled = false;
    if (!active) { queue = []; queued.clear(); return; }
    var until = Date.now() + 30;
    while (queue.length && Date.now() < until) step();
    if (obs) obs.takeRecords();   /* our own style writes are not page changes */
    if (queue.length) schedule();
  }
  function step(){
    var batch = queue.splice(0, 400), els = [], i;
    for (i = 0; i < batch.length; i++) {
      var e = batch[i];
      queued.delete(e);
      if (!e.isConnected || SKIP[e.tagName]) continue;
      if (e.namespaceURI === SVG && e.tagName.toLowerCase() !== 'svg') continue;
      els.push(e);
    }
    for (i = 0; i < els.length; i++) restore(els[i]);
    var plans = [];
    for (i = 0; i < els.length; i++) plans.push(plan(els[i]));   /* all reads, then all writes */
    for (i = 0; i < els.length; i++) write(els[i], plans[i]);
  }

  /* the page's own base color: our base style off and our inline colors on
     <body> taken back for the measurement — the recheck used to read our own
     dark color, take the page for a dark site and switch the look off */
  function baseColor(){
    st.disabled = true;
    var body = document.body, mine = body && orig.get(body), held = [], i;
    if (mine) for (i = 0; i < mine.length; i++) {
      var pr = mine[i][0];
      if (pr !== 'background-color' && pr !== 'background-image') continue;
      held.push([pr, body.style.getPropertyValue(pr), body.style.getPropertyPriority(pr)]);
      if (mine[i][1]) body.style.setProperty(pr, mine[i][1], mine[i][2]); else body.style.removeProperty(pr);
    }
    var c = null, b = body && parse(getComputedStyle(body).backgroundColor);
    if (b && b[3] > 0.5) c = b;
    else { var h = parse(getComputedStyle(document.documentElement).backgroundColor); if (h && h[3] > 0.5) c = h; }
    if (!c) {
      var cs = getComputedStyle(document.documentElement).colorScheme || '';
      c = (cs.indexOf('dark') >= 0 && cs.indexOf('light') < 0) ? [18, 18, 18, 1] : [255, 255, 255, 1];
    }
    for (i = 0; i < held.length; i++) body.style.setProperty(held[i][0], held[i][1], held[i][2]);
    if (obs) obs.takeRecords();
    st.disabled = false;
    return hsl(c)[2];
  }
  /* v1.9.24 (user: «на google при обновлении мерцание»): recoloring starts as
     soon as <body> exists and new elements are recolored in the mutation
     callback itself — before the frame that would show them in their own
     colors. It used to wait for DOMContentLoaded, and pages that stream
     (Google search) flashed their white blocks first. */
  function begin(){
    if (!active || obs) return;
    var base = baseColor();
    if (P.dark && base < 0.4) { stop(); return; }   /* the site is dark already */
    P.inv = base < 0.4;
    obs = new MutationObserver(function(recs){
      for (var i = 0; i < recs.length; i++) {
        var r = recs[i];
        if (r.type === 'childList') {
          for (var j = 0; j < r.addedNodes.length; j++) {
            var n = r.addedNodes[j];
            if (n.nodeType === 3) { if (n.parentElement && !orig.has(n.parentElement)) enqueue(n.parentElement, false); }   /* text arrives after its element */
            else if (n.tagName === 'STYLE' || n.tagName === 'LINK') sheetsChanged(); else enqueue(n, true);
          }
        }
        else enqueue(r.target, r.target.getElementsByTagName('*').length < 1500);
      }
      run();   /* now, before the next paint (the rest right after) */
    });
    obs.observe(document.documentElement, { subtree: true, childList: true, attributes: true, attributeFilter: ['class', 'style'] });
    enqueue(document.body, true);
    run();
    /* styles that arrive later (async CSS, as on Wikipedia) recolor elements
       without any DOM change — every stylesheet that loads brings a new pass */
    if (!sheetsHooked) {   /* once per document: a live palette switch begins again */
      sheetsHooked = true;
      document.addEventListener('load', function(e){
        var t = e.target;
        if (t && t.tagName === 'LINK' && /stylesheet/i.test(t.rel || '')) sheetsChanged();
      }, true);
      addEventListener('load', sheetsChanged);
    }
    /* the page's own styles may have arrived after <body>: look at its base again */
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', recheck, { once: true });
  }
  var sheetsTimer = 0, sheetsHooked = false;
  function sheetsChanged(){
    if (sheetsTimer) clearTimeout(sheetsTimer);
    sheetsTimer = setTimeout(function(){
      sheetsTimer = 0;
      if (active && document.body) enqueue(document.body, true);
    }, 60);
  }
  function recheck(){
    if (!active) return;
    var base = baseColor();
    if (P.dark && base < 0.4) { stop(); return; }
    if ((base < 0.4) !== P.inv) {
      P.inv = base < 0.4;
      var all = document.body ? document.body.getElementsByTagName('*') : [];
      for (var i = 0; i < all.length; i++) restore(all[i]);
      if (document.body) restore(document.body);
      if (obs) obs.takeRecords();
      enqueue(document.body, true);
    }
  }
  function whenBody(){
    if (document.body) { begin(); return; }
    var wait = new MutationObserver(function(){
      if (!document.body) return;
      wait.disconnect();
      begin();
    });
    wait.observe(document, { childList: true, subtree: true });
    document.addEventListener('DOMContentLoaded', function(){ wait.disconnect(); begin(); }, { once: true });
  }
  function start(cfg){
    if (!cfg || !cfg.bg) return;
    var bg = hex(cfg.bg), fg = hex(cfg.fg);
    P = { bg: bg, fg: fg, lb: hsl(bg)[2], lf: hsl(fg)[2] };
    P.dark = P.lb < P.lf;
    out(bg, 1);   /* the forced <body> background is ours, not the page's */
    active = true;
    st = document.createElement('style');
    st.id = '__zLookBase';
    st.textContent = 'html{background-color:' + cfg.bg + '!important;color-scheme:' + (P.dark ? 'dark' : 'light') + '}' +
      'body{background-color:' + cfg.bg + '!important}';
    /* at document start <html> may not exist yet */
    if (document.documentElement) (document.head || document.documentElement).appendChild(st);
    else {
      var wait = new MutationObserver(function(){
        if (!document.documentElement) return;
        wait.disconnect();
        if (st && active) document.documentElement.appendChild(st);
      });
      wait.observe(document, { childList: true });
    }
    whenBody();
  }
  function stop(){
    active = false;
    if (obs) { obs.disconnect(); obs = null; }
    queue = []; queued.clear();
    var all = document.getElementsByTagName('*');
    for (var i = 0; i < all.length; i++) restore(all[i]);
    if (st) { st.remove(); st = null; }
  }
  window.__zLook = function(cfg){ stop(); start(cfg); };
  try {
    var raw = window.Zephyr && window.Zephyr.pageTheme ? window.Zephyr.pageTheme(location.hostname) : '';
    if (raw) start(JSON.parse(raw));
  } catch (e) {}
})();
"""
}
