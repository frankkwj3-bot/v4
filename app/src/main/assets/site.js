// V-70：無上師官網（suprememastertv.com/ch1/max/）播放模式用的小工具。
// 每次都重新注入，重複執行不會出錯。
(function () {
  if (window.__ltv) return;
  var FS = ['position', 'fixed', 'top', '0', 'left', '0', 'right', 'auto', 'bottom', 'auto',
    'width', '100vw', 'height', '100vh', 'max-width', 'none', 'max-height', 'none',
    'margin', '0', 'padding', '0', 'border', '0', 'z-index', '2147483647',
    'background', '#000', 'object-fit', 'contain', 'transform', 'none'];

  function fs(el) {
    if (!el || !el.style) return;
    for (var i = 0; i < FS.length; i += 2) el.style.setProperty(FS[i], FS[i + 1], 'important');
  }

  // 找畫面上最大的影片（包含同網域的 iframe 裡面）
  function findVideo() {
    var best = null, ba = 0;
    function scan(d, depth) {
      if (!d || depth > 3) return;
      try {
        var vs = d.querySelectorAll('video');
        for (var i = 0; i < vs.length; i++) {
          var r = vs[i].getBoundingClientRect();
          var a = Math.max(r.width * r.height, (vs[i].videoWidth || 0) * (vs[i].videoHeight || 0));
          if (!best || a > ba) { best = vs[i]; ba = a; }
        }
        var fr = d.querySelectorAll('iframe');
        for (var j = 0; j < fr.length; j++) {
          try { scan(fr[j].contentDocument, depth + 1); } catch (e) {}
        }
      } catch (e) {}
    }
    scan(document, 0);
    return best;
  }

  // 找不到影片（播放器在別的網域的 iframe 裡）：找最大的 iframe
  function bigFrame() {
    var fr = document.querySelectorAll('iframe'), best = null, ba = 0;
    for (var i = 0; i < fr.length; i++) {
      var r = fr[i].getBoundingClientRect(), a = r.width * r.height;
      if (a > ba) { ba = a; best = fr[i]; }
    }
    return ba > 60000 ? best : null;
  }

  // 按一下「即時播放」
  function clickPlay() {
    if (window.__ltvClicked) return;
    var el = document.querySelector('img[src*="btn-video"]');
    if (!el) {
      var all = document.querySelectorAll('a,button,div,span');
      for (var i = 0; i < all.length; i++) {
        var t = (all[i].innerText || '').trim();
        if (t === '即時播放' || t === '即时播放' || t === 'Live' || t === 'LIVE') { el = all[i]; break; }
      }
    }
    if (!el) return;
    window.__ltvClicked = true;
    var a = el.closest ? (el.closest('a') || el) : el;
    try { a.click(); } catch (e) {}
  }

  function full() {
    try { document.documentElement.style.setProperty('overflow', 'hidden', 'important'); } catch (e) {}
    try { document.body.style.setProperty('overflow', 'hidden', 'important'); } catch (e) {}
    var v = findVideo();
    if (v) {
      fs(v);
      // 影片在 iframe 裡：把那個 iframe 也放到全螢幕
      try {
        var w = v.ownerDocument.defaultView;
        while (w && w.frameElement) { fs(w.frameElement); w = w.parent; }
      } catch (e) {}
      if (!window.__ltvUserPaused) { v.muted = false; v.volume = 1; }
      window.__ltvFrame = false;
      return v;
    }
    var f = bigFrame();
    if (f) { fs(f); window.__ltvFrame = true; return null; }
    clickPlay();
    return null;
  }

  window.__ltv = {
    full: full,
    // 1 = 正在播放；0 = 沒在播
    check: function () {
      var v = full();
      if (v) {
        if (v.paused && !window.__ltvUserPaused) { try { v.play(); } catch (e) {} return '0'; }
        return (!v.paused && v.readyState >= 2) ? '1' : '0';
      }
      return window.__ltvFrame ? '1' : '0';
    },
    pause: function (p) {
      window.__ltvUserPaused = p;
      var v = findVideo();
      if (!v) return '-1';
      try { if (p) v.pause(); else v.play(); } catch (e) {}
      return '1';
    },
    // 回傳「比最新畫面慢幾秒」，不能跳回傳 -1
    seek: function (sec) {
      var v = findVideo();
      if (!v) return -1;
      try {
        var end = v.seekable && v.seekable.length ? v.seekable.end(v.seekable.length - 1) : v.duration;
        var start = v.seekable && v.seekable.length ? v.seekable.start(0) : 0;
        if (!(end > 0) || !isFinite(end)) return -1;
        var t = v.currentTime + sec;
        if (t > end - 2) t = end;
        if (t < start) t = start;
        v.currentTime = t;
        if (!window.__ltvUserPaused) v.play();
        return Math.round(end - t);
      } catch (e) { return -1; }
    }
  };
})();
