package com.zephyr.browser

/**
 * The color a site declares for the browser chrome — `<meta name="theme-color">`,
 * honoring its `media` (light/dark) — reported to the app by the top frame of
 * every document, and again whenever a single-page site changes it. An empty
 * report means "no color": the chrome goes back to the theme.
 */
object SiteColor {

    const val HOOK = """
(function(){
  if (window.top !== window || window.__zTheme) return;
  window.__zTheme = 1;
  var last = null, ctx = null;
  function norm(c){
    try {
      ctx = ctx || document.createElement('canvas').getContext('2d');
      ctx.fillStyle = '#000'; ctx.fillStyle = c;
      return String(ctx.fillStyle);
    } catch (e) { return ''; }
  }
  function pick(){
    var c = '';
    var metas = document.querySelectorAll('meta[name="theme-color" i]');
    for (var i = 0; i < metas.length; i++) {
      var m = metas[i], media = m.getAttribute('media');
      if (media && !window.matchMedia(media).matches) continue;
      c = (m.getAttribute('content') || '').trim();
      if (c) break;
    }
    if (c) c = norm(c);
    if (c !== last) {
      last = c;
      try { window.zephyrPage&&window.zephyrPage.postMessage(JSON.stringify({t:'themeColor',c:String(c)})); } catch (e) {}
    }
  }
  function start(){
    pick();
    try {
      new MutationObserver(pick).observe(document.head || document.documentElement,
        { subtree: true, childList: true, attributes: true, attributeFilter: ['content', 'media', 'name'] });
    } catch (e) {}
    try { window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', pick); } catch (e) {}
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start);
  else start();
})();
"""

    /** `#rrggbb` or `rgba(r, g, b, a)` (the canvas' normal forms) → opaque ARGB,
     *  0 for none, unparsable or (mostly) transparent colors. */
    fun parse(css: String?): Int {
        val s = css?.trim().orEmpty()
        if (s.isEmpty()) return 0
        if (s.startsWith("#") && s.length == 7) {
            return s.substring(1).toLongOrNull(16)?.let { (0xFF000000 or it).toInt() } ?: 0
        }
        val m = Regex("""rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*(?:,\s*([\d.]+)\s*)?\)""").find(s) ?: return 0
        val a = m.groupValues[4].toFloatOrNull() ?: 1f
        if (a < 0.9f) return 0
        val (r, g, b) = m.destructured.let { Triple(it.component1().toInt(), it.component2().toInt(), it.component3().toInt()) }
        return (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
    }
}
