package com.zephyr.browser

/**
 * v1.9.26 (user: «воспроизведение в фоне при свёрнутом браузере — YouTube и
 * сайт фильма играли бы, свернул — играет, открыл снова»): WebView itself keeps
 * a page's media playing when the browser is left; it is the SITES that pause —
 * YouTube and most film players stop on `visibilitychange` once the page is
 * hidden. With «background playback» on, the one tab that plays (see
 * MainActivity.mediaKeepAliveTab) keeps being told that it is visible while the
 * browser is away: `document.hidden` / `visibilityState` read as visible and the
 * hide event does not reach the page. Every frame gets it — film players sit in
 * iframes. Back in the browser, the page sees the real state again.
 *
 * The decision is the app's, asked per read through the bridge
 * (`Zephyr.keepPlaying()`), so nothing has to be switched inside the frames.
 */
object BackgroundPlay {

    const val HOOK = """
(function(){
  if (window.__zKeepVis) return;
  window.__zKeepVis = 1;
  function keep(){
    try { return !!(window.Zephyr && window.Zephyr.keepPlaying && window.Zephyr.keepPlaying()); }
    catch (e) { return false; }
  }
  var P = Document.prototype;
  function shield(name, shown){
    var d = Object.getOwnPropertyDescriptor(P, name);
    if (!d || !d.get) return;
    Object.defineProperty(P, name, {
      configurable: true, enumerable: d.enumerable,
      get: function(){ var real = d.get.call(this); return keep() ? shown : real; }
    });
  }
  shield('hidden', false);
  shield('webkitHidden', false);
  shield('visibilityState', 'visible');
  shield('webkitVisibilityState', 'visible');
  /* registered before any page script: the page's own listeners never hear it */
  function swallow(e){ if (keep()) e.stopImmediatePropagation(); }
  ['visibilitychange', 'webkitvisibilitychange'].forEach(function(t){
    window.addEventListener(t, swallow, true);
    document.addEventListener(t, swallow, true);
  });
})();
"""
}
