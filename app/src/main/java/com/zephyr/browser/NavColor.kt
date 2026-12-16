package com.zephyr.browser

/**
 * v1.9.24 (user: «панель навигации не всегда красится в цвет фона сайта»): the
 * color of the page right above its bottom edge, for the system navigation bar.
 *
 * It used to be sampled twice per load (at onPageFinished and 1.5 s later), so
 * single-page sites, pages restored by Back from the cache, pages whose bottom
 * changes while scrolling and tabs loaded in the background kept a stale or no
 * color. The page now reports it itself — like [SiteColor] — whenever it may
 * have changed, and only when it did.
 */
object NavColor {

    const val HOOK = """
(function(){
  if (window.top !== window || window.__zNavColor) return;
  window.__zNavColor = 1;
  var last = null, timer = 0;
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
    try {
      if (document.visibilityState === 'hidden' || !document.documentElement) return;
      var el = document.elementFromPoint(innerWidth / 2, innerHeight - 2);
      var c = bg(el) || bg(document.body) || bg(document.documentElement);
      if (!c) {
        var cs = getComputedStyle(document.documentElement).colorScheme || '';
        c = (cs.indexOf('dark') >= 0 && cs.indexOf('light') < 0) ? 'rgb(18, 18, 18)' : 'rgb(255, 255, 255)';
      }
      if (c !== last) { last = c; window.Zephyr.onBottomColor(c); }
    } catch (e) {}
  }
  function soon(ms){ if (timer) clearTimeout(timer); timer = setTimeout(pick, ms || 250); }
  function start(){
    pick();
    try {
      new MutationObserver(function(){ soon(400); }).observe(document.documentElement,
        { subtree: true, childList: true, attributes: true, attributeFilter: ['class', 'style'] });
    } catch (e) {}
  }
  addEventListener('scroll', function(){ soon(250); }, { passive: true, capture: true });
  addEventListener('resize', function(){ soon(250); });
  addEventListener('load', function(){ soon(50); });
  addEventListener('pageshow', function(){ last = null; soon(50); });
  addEventListener('popstate', function(){ soon(300); });
  addEventListener('hashchange', function(){ soon(300); });
  document.addEventListener('visibilitychange', function(){ if (document.visibilityState === 'visible') { last = null; soon(50); } });
  try { matchMedia('(prefers-color-scheme: dark)').addEventListener('change', function(){ soon(50); }); } catch (e) {}
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();
})();
"""
}
