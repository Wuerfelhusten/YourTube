// 32-shorts.js - Shorts in the feed WebView.
//  * A Short the user paused stays paused: m.youtube's own Shorts code calls playVideo() when the
//    comments (or another sheet) open, ~0.4 s after the tap on the comment button. Only a tap on
//    the video itself may resume it - like the official app.

(function () {
  if (window.top !== window || !/(^|\.)youtube\.com$/.test(location.hostname)) return;
  const TT = window.YourTube;
  if (!TT || TT_CONFIG.role !== 'feed') return;

  const onShorts = () => location.pathname.startsWith('/shorts');
  // m.youtube's tap-to-pause layer over the Short (buttons like comments are outside it).
  const PLAYER_TAP = '[class*="ShortsGestureOverlay"][class*="GestureArea"], video, .html5-video-player';

  let lastTapAt = 0;
  let lastTapOnPlayer = false;
  let held = null; // { video, src } paused by the user

  document.addEventListener('pointerdown', (e) => {
    lastTapAt = Date.now();
    lastTapOnPlayer = e.target instanceof Element && !!e.target.closest(PLAYER_TAP);
  }, true);
  const tappedPlayer = () => lastTapOnPlayer && Date.now() - lastTapAt < 1000;

  document.addEventListener('pause', (e) => {
    const v = e.target;
    if (!(v instanceof HTMLVideoElement) || !onShorts() || v.ended) return;
    if (tappedPlayer()) held = { video: v, src: v.currentSrc };
  }, true);

  document.addEventListener('play', (e) => {
    const v = e.target;
    if (!(v instanceof HTMLVideoElement) || !held) return;
    if (!onShorts() || held.video !== v || held.src !== v.currentSrc || tappedPlayer()) { held = null; return; }
    v.pause();
    TT.log('shorts: kept paused (YouTube resumed it without a tap on the video)');
  }, true);

  // Another Short / another page: nothing to hold any more.
  window.addEventListener('tt:navigate', () => { held = null; });

  // ---- Seeking while playing ----
  // m.youtube only makes the Shorts progress bar draggable while the Short is paused; while it plays
  // the bar is a read-only 3 px line at the bottom. A strip over that line lets the user drag it
  // anyway (like the official app): the bar grows, the time is shown, the video follows the finger.
  const css = document.createElement('style');
  css.textContent = `
    #tt-shorts-seek { position: fixed; left: 0; right: 0; bottom: 0; height: 28px; z-index: 2147483000;
      touch-action: none; display: none; -webkit-tap-highlight-color: transparent; }
    #tt-shorts-seek.on { display: block; }
    #tt-shorts-seek .bar { position: absolute; left: 0; right: 0; bottom: 5px; height: 4px;
      background: rgba(255,255,255,.35); opacity: 0; transition: opacity .12s; }
    #tt-shorts-seek .played { position: absolute; left: 0; top: 0; bottom: 0; background: #f03; }
    #tt-shorts-seek .dot { position: absolute; top: 50%; width: 14px; height: 14px; margin: -7px 0 0 -7px;
      border-radius: 50%; background: #f03; }
    #tt-shorts-seek.drag .bar { opacity: 1; }
    #tt-shorts-time { position: fixed; left: 0; right: 0; top: 42%; text-align: center; z-index: 2147483000;
      font: 600 32px/1.2 Roboto, Arial, sans-serif; color: #fff; text-shadow: 0 1px 6px rgba(0,0,0,.7);
      pointer-events: none; display: none; }
    #tt-shorts-time span { color: rgba(255,255,255,.7); }
  `;
  (document.head || document.documentElement).appendChild(css);

  let strip = null, played = null, dot = null, timeLabel = null, timeNow = null, timeTotal = null;
  // YouTube enforces Trusted Types: no innerHTML, only DOM calls.
  const el = (tag, cls, ...kids) => { const e = document.createElement(tag); if (cls) e.className = cls; e.append(...kids); return e; };
  function build() {
    if (strip && strip.isConnected) return;
    played = el('div', 'played');
    dot = el('div', 'dot');
    strip = el('div', '', el('div', 'bar', played, dot));
    strip.id = 'tt-shorts-seek';
    timeNow = document.createTextNode('');
    timeTotal = el('span', '');
    timeLabel = el('div', '', timeNow, timeTotal);
    timeLabel.id = 'tt-shorts-time';
    document.body.append(strip, timeLabel);
    strip.addEventListener('pointerdown', start);
    strip.addEventListener('pointermove', move);
    strip.addEventListener('pointerup', end);
    strip.addEventListener('pointercancel', end);
    // m.youtube's tap-to-pause / swipe handlers must not see these touches.
    for (const t of ['pointerdown', 'pointermove', 'pointerup', 'touchstart', 'touchmove', 'touchend', 'click']) {
      strip.addEventListener(t, (e) => e.stopPropagation());
    }
  }

  /** The Short that is on screen right now. */
  function activeVideo() {
    for (const v of document.querySelectorAll('video')) {
      const r = v.getBoundingClientRect();
      if (r.width && r.top < innerHeight / 2 && r.bottom > innerHeight / 2 && v.duration > 0) return v;
    }
    return null;
  }

  const fmt = (s) => { s = Math.max(0, Math.floor(s)); return Math.floor(s / 60) + ':' + String(s % 60).padStart(2, '0'); };
  let drag = null; // { video, t, lastSeek }

  function at(e) {
    const f = Math.min(1, Math.max(0, e.clientX / innerWidth));
    drag.t = f * drag.video.duration;
    played.style.width = f * 100 + '%';
    dot.style.left = f * 100 + '%';
    timeNow.data = fmt(drag.t) + ' ';
    timeTotal.textContent = '/ ' + fmt(drag.video.duration);
    // The picture follows the finger, but not with every move event.
    const now = Date.now();
    if (now - drag.lastSeek > 150) { drag.lastSeek = now; drag.video.currentTime = drag.t; }
  }
  function start(e) {
    const v = activeVideo();
    if (!v) return;
    e.preventDefault();
    try { strip.setPointerCapture(e.pointerId); } catch (x) {}
    drag = { video: v, t: v.currentTime, lastSeek: 0 };
    strip.classList.add('drag');
    timeLabel.style.display = 'block';
    at(e);
  }
  function move(e) { if (drag) at(e); }
  function end() {
    if (!drag) return;
    drag.video.currentTime = drag.t;
    TT.log('shorts: seeked to ' + fmt(drag.t));
    drag = null;
    strip.classList.remove('drag');
    timeLabel.style.display = 'none';
  }

  // Only while a Short plays: paused, YouTube's own (draggable) bar is there.
  setInterval(() => {
    if (!document.body) return;
    build();
    const v = onShorts() && activeVideo();
    const on = !!(v && (!v.paused || drag));
    strip.classList.toggle('on', on);
    if (!on && drag) end();
  }, 300);
})();
