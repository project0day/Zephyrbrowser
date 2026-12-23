package com.zephyr.browser

/**
 * The color of the page right above its bottom edge, for the system navigation
 * bar.
 *
 * It used to be sampled twice per load (at onPageFinished and 1.5 s later), so
 * single-page sites, pages restored by Back from the cache, pages whose bottom
 * changes while scrolling and tabs loaded in the background kept a stale or no
 * color. The page now reports it itself — like [SiteColor] — whenever it may
 * have changed, and only when it did.
 *
 * Every page goes on under the floating address bar and the navigation buttons
 * from its first frame: [hook] carries what they cover, so nothing moves once
 * the page is known. __zInsets keeps the page's start, its end and its own fixed
 * bars clear of ours. What is built to fill the window exactly (an app-like page
 * that scrolls inside) is made as much shorter by the page script itself: the
 * WebView never moves, so page and window cannot fall out of step.
 */
object NavColor {

    /** The page script; [top] and [bottom]: what our bars cover, px. [density] is given
     *  too: a new WebView's first document starts before devicePixelRatio is right. */
    fun hook(top: Int, bottom: Int, density: Float): String =
        SCRIPT.replace("Z_DENSITY", density.toString()).replace("Z_TOP", top.toString()).replace("Z_BOTTOM", bottom.toString())

    private const val SCRIPT = """
(function(){
  if (window.top !== window || window.__zNavColor) return;
  window.__zNavColor = 1;
  var last = null, timer = 0, long = false;
  var padT = 0, padB = 0, moved = new Map();
  function tell(o){ window.zephyrPage&&window.zephyrPage.postMessage(JSON.stringify(o)); }
  function scrolls(){
    var d = document.scrollingElement || document.documentElement;
    // a page locked under its own dialog is still the scrolling page
    if (long && document.body && getComputedStyle(document.body).position === 'fixed') return true;
    // two marks: the page is resized in answer, which must not flip it back
    long = d.scrollHeight - padT - padB > innerHeight * (long ? 1.05 : 1.2);
    return long;
  }
  // built to fill the window: with our strips added its last rows would be out of reach
  var fitted = new Map();
  function fit(){
    var b = document.body, h = document.documentElement;
    if (!b || !padT && !padB) return;
    if (scrolls()) { fitted.forEach(function(m, e){ free(e, m); }); fitted.clear(); return; }
    if (Math.abs(h.offsetHeight - innerHeight) <= 2) own('height', 'calc(100% - ' + padT + 'px)');
    var size = 'calc(100dvh - ' + (padT + padB) + 'px)';
    [0.1, 0.5, 0.9].forEach(function(x){ [0.5, 0.75].forEach(function(y){
      var line = [];
      for (var e = document.elementFromPoint(innerWidth * x, innerHeight * y); e && e.nodeType === 1 && e !== h; e = e.parentElement) {
        if (getComputedStyle(e).position === 'fixed') line = []; else line.unshift(e);
      }
      // from the outside in: what is a share of its parent follows by itself
      line.forEach(function(e){
        if (fitted.has(e) || Math.abs(e.offsetHeight - innerHeight) > 2) return;
        var m = { set: {}, old: {} };
        write(e, m, 'min-height', '0px'); write(e, m, 'height', size); write(e, m, 'max-height', size);
        fitted.set(e, m);
      });
    }); });
  }

    // gives back what is still ours; a value the site set since then stays
  function free(e, m){
    for (var p in m.set) if (e.style.getPropertyValue(p) === m.set[p]) {
      if (m.old[p][0]) e.style.setProperty(p, m.old[p][0], m.old[p][1]); else e.style.removeProperty(p);
    }
    moved.delete(e);
  }
  function put(e, m, p, v){ write(e, m, p, Math.round(v) + 'px'); }
  function write(e, m, p, v){
    m.old[p] = [e.style.getPropertyValue(p), e.style.getPropertyPriority(p)];
    e.style.setProperty(p, v, 'important');
    m.set[p] = e.style.getPropertyValue(p);
  }
  // fixed with no edge given: it stays where the page put it, already clear of our bar
  function inFlow(e){
    try { var s = e.computedStyleMap(); return String(s.get('top')) === 'auto' && String(s.get('bottom')) === 'auto'; }
    catch (x) { return false; }
  }
  // whether the window is what [e] is fixed (or sticks) to
  function byWindow(e, sticky){
    for (var p = e.parentElement; p && p !== document.body && p !== document.documentElement; p = p.parentElement) {
      var s = getComputedStyle(p);
      if (sticky ? (s.overflowY !== 'visible' && s.overflowY !== 'clip') : (s.transform !== 'none' || s.filter !== 'none')) return false;
    }
    return true;
  }
  // the site may animate the edge we move: neither the reading nor the move may be
  function still(e, s, run){
    if (!/all|top|bottom|inset|height/.test(s.transitionProperty) || !/[1-9]/.test(s.transitionDuration)) return run();
    var v = e.style.getPropertyValue('transition'), p = e.style.getPropertyPriority('transition');
    e.style.setProperty('transition', 'none', 'important');
    run();
    e.offsetTop;
    if (v) e.style.setProperty('transition', v, p); else e.style.removeProperty('transition');
  }
  function shift(e){
    if (e === document.body || e === document.documentElement) return;
    var m = moved.get(e), s = getComputedStyle(e), pos = s.position;
    if (!m && pos !== 'fixed' && pos !== 'sticky') return;
    var cls = String(e.getAttribute('class'));
    if (m) {
      var same = m.cls === cls && m.pos === pos && m.t === padT && m.b === padB;
      for (var p in m.set) if (e.style.getPropertyValue(p) !== m.set[p]) same = false;
      if (same) return;
    }
    // a site that keeps answering our move with its own wins until the page settles
    var n = (tries.get(e) || 0) + 1;
    tries.set(e, n);
    if (n > 30) return;
    if (m) still(e, s, function(){ free(e, m); place(e, cls); });
    else place(e, cls);
  }
  function place(e, cls){
    var s = getComputedStyle(e), sticky = s.position === 'sticky';
    if (!sticky && s.position !== 'fixed' || s.display === 'none' || parseInt(s.zIndex) < 0) return;
    var h = innerHeight, t = parseFloat(s.top), b = parseFloat(s.bottom);
    var atTop = t >= -1 && t < h * 0.35, atBottom = b >= -1 && b < h * 0.2;
    if (!atTop && !atBottom || !byWindow(e, sticky) || !sticky && inFlow(e)) return;
    still(e, s, function(){ move(e, cls, s, sticky, h, t, b, atTop, atBottom); });
  }
  function move(e, cls, s, sticky, h, t, b, atTop, atBottom){
    var m = { cls: cls, pos: s.position, t: padT, b: padB, set: {}, old: {} };
    if (sticky) {
      if (atTop) put(e, m, 'top', t + padT);
      if (atBottom) put(e, m, 'bottom', b + padB);
    } else if (t < 2 && b < 2) {   // the whole window: a dialog, a menu
      put(e, m, 'top', t + padT); put(e, m, 'bottom', b + padB);
      put(e, m, 'max-height', h - t - b - padT - padB);
    } else if (atTop) put(e, m, 'top', t + padT);
    else put(e, m, 'bottom', b + padB);
    moved.set(e, m);
  }
  // what may turn into a bar while the page scrolls; checked before every paint that could show it
  var bars = [], tries = new Map(), seen = null, frame = 0;
  function quick(){
    if (!padT && !padB || !document.body) return;
    pad();
    moved.forEach(function(m, e){ if (e.isConnected) shift(e); else moved.delete(e); });
    for (var i = 0; i < bars.length; i++) shift(bars[i]);
    for (var e = document.elementFromPoint(innerWidth / 2, padT / 2); e && e.nodeType === 1; e = e.parentElement) shift(e);
  }
  function scan(all){
    if (!padT && !padB || !document.body) return;
    quick();
    var l = document.querySelectorAll(all ? 'body *'
      : 'header,nav,footer,[role="banner"],[role="dialog"],[class*="header" i],[class*="navbar" i],[class*="topbar" i],[class*="sticky" i],[class*="fixed" i]');
    for (var i = 0; i < l.length && i < (all ? 4000 : 200); i++) shift(l[i]);
    if (!all) {
      bars = [];
      for (i = 0; i < l.length && bars.length < 40; i++) if (l[i].offsetWidth > innerWidth * 0.6 && l[i].offsetHeight < innerHeight * 0.5) bars.push(l[i]);
    }
    // whatever lies at the edges, whatever its name
    [2, padT / 2, padT + 2, innerHeight - padB - 2, innerHeight - 2].forEach(function(y){
      [0.1, 0.5, 0.9].forEach(function(x){
        for (var e = document.elementFromPoint(innerWidth * x, y); e && e.nodeType === 1; e = e.parentElement) shift(e);
      });
    });
  }
  // sites rewrite the style of <html>: ours is put back
  function own(p, v){
    if (!document.documentElement) return;
    var h = document.documentElement.style;
    if (!v) { if (h.getPropertyValue(p) && h.getPropertyPriority(p)) h.removeProperty(p); }
    else if (h.getPropertyValue(p) !== v || !h.getPropertyPriority(p)) h.setProperty(p, v, 'important');
  }
  function pad(){
    if (!document.documentElement) return;
    own('margin-top', padT ? padT + 'px' : ''); own('scroll-padding-top', padT ? padT + 'px' : '');
    own('box-sizing', padB ? 'border-box' : '');
    own('padding-bottom', padB ? padB + 'px' : ''); own('position', padT ? 'relative' : '');
  }
  var topPx = 0, bottomPx = 0;
  window.__zInsets = function(t, b){ topPx = t; bottomPx = b; measure(); };
  function measure(){
    // a page laid out wider than the screen (desktop sites) is shown smaller, our bars are
    // not; until it is loaded the scale is not to be trusted, and a pinch is no reason
    var v = window.visualViewport;
    var k = Z_DENSITY * (document.readyState === 'complete' && v && v.scale < 1 ? v.scale : 1);
    var t = Math.round(topPx / k), b = Math.round(bottomPx / k), first = !padT && !padB;
    if (t !== padT || b !== padB) {
      padT = t; padB = b;
      fitted.forEach(function(m, e){ free(e, m); });
      fitted.clear();
      own('height', '');
    }
    pad();
    if (!padT && !padB) moved.forEach(function(m, e){ still(e, getComputedStyle(e), function(){ free(e, m); }); });
    else { fit(); scan(first); }
  }
  function opaque(c){ return c && c !== 'transparent' && !/rgba\([^)]*,\s*0(\.0+)?\)$/.test(c); }
  function bg(e){
    for (; e && e.nodeType === 1; e = e.parentElement) {
      var c = getComputedStyle(e).backgroundColor;
      if (opaque(c)) return c;
    }
    return '';
  }
  function pick(){
    timer = 0;
    tries.clear();
    try {
      if (document.visibilityState === 'hidden' || !document.documentElement) return;
      var el = document.elementFromPoint(innerWidth / 2, innerHeight - 2);
      var c = bg(el) || bg(document.body) || bg(document.documentElement);
      if (!c) {
        var cs = getComputedStyle(document.documentElement).colorScheme || '';
        c = (cs.indexOf('dark') >= 0 && cs.indexOf('light') < 0) ? 'rgb(18, 18, 18)' : 'rgb(255, 255, 255)';
      }
      if (c !== last) { last = c; tell({t:'bottomColor',c:String(c)}); }
      fit();
      scan(false);
      scan(false);
    } catch (e) {}
  }
  function soon(ms){ if (timer) clearTimeout(timer); timer = setTimeout(pick, ms || 250); }
  function start(){
    pick();
    try {
      seen = new MutationObserver(function(){
        soon(400);
        if (frame) return;
        frame = requestAnimationFrame(function(){   // once, before the change is painted
          frame = 0;
          try { fit(); quick(); } catch (e) {}
          seen.takeRecords();   // our own writes are no news
        });
      });
      seen.observe(document.documentElement,
        { subtree: true, childList: true, attributes: true, attributeFilter: ['class', 'style'] });
    } catch (e) {}
  }
  addEventListener('scroll', function(){ quick(); soon(250); }, { passive: true, capture: true });
  addEventListener('resize', function(){ soon(250); });
  addEventListener('load', function(){ setTimeout(measure, 0); soon(50); setTimeout(function(){ scan(true); }, 300); setTimeout(function(){ scan(true); }, 1800); });
  addEventListener('pageshow', function(){ last = null; soon(50); });
  addEventListener('popstate', function(){ soon(300); });
  addEventListener('hashchange', function(){ soon(300); });
  document.addEventListener('visibilitychange', function(){ if (document.visibilityState === 'visible') { last = null; soon(50); } });
  try { matchMedia('(prefers-color-scheme: dark)').addEventListener('change', function(){ soon(50); }); } catch (e) {}
  __zInsets(Z_TOP, Z_BOTTOM);
  // what covers the old page waits for this: the WebView goes on showing the old one until then
  function painted(){ tell({t:'painted'}); }
  try { new PerformanceObserver(function(l, o){ o.disconnect(); painted(); }).observe({ type: 'paint', buffered: true }); } catch (e) {}
  addEventListener('pageshow', function(e){ if (e.persisted) requestAnimationFrame(painted); });
  // this may run before the document has its root
  if (!document.documentElement) new MutationObserver(function(l, o){
    if (document.documentElement) { o.disconnect(); pad(); }
  }).observe(document, { childList: true });
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();
})();
"""
}
