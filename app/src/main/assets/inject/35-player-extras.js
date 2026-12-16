// 35-player-extras.js - player extras driven by YourTube Settings (PlayerExtras.kt):
//  * default quality / speed for every new video (YouTube's own menu still works afterwards)
//  * SponsorBlock: skips the received segments once, reports each skip to the app (toast)
//  * Return YouTube Dislike: shows the dislike count on the dislike pill
// Player WebView only.

(function () {
  if (window.top !== window || !/(^|\.)youtube\.com$/.test(location.hostname)) return;
  // Also on the film page (desktop, 36-film.js): default quality/speed and the tools sheet work the same there.
  if (TT_CONFIG.role !== 'player' && TT_CONFIG.role !== 'film') return;
  const TT = window.YourTube;
  if (!TT) return;

  const player = () => document.getElementById('movie_player');
  const video = () => document.querySelector('video');
  const currentId = () => new URLSearchParams(location.search).get('v') || '';
  const isAd = () => { const p = player(); return !!p && (p.classList.contains('ad-showing') || p.classList.contains('ad-interrupting')); };

  // --- default quality / speed ---------------------------------------------------------------
  const QUALITY_ORDER = ['highres', 'hd2880', 'hd2160', 'hd1440', 'hd1080', 'hd720', 'large', 'medium', 'small', 'tiny'];
  const QUALITY_HEIGHT = { highres: 4320, hd2880: 2880, hd2160: 2160, hd1440: 1440, hd1080: 1080, hd720: 720, large: 480, medium: 360, small: 240, tiny: 144 };
  let prefs = { quality: 'auto', speed: 1 };
  let appliedFor = '';
  // Nobody sees the picture (screen off, app in the background): see the battery section below.
  let background = false;
  let range = null; // quality range set last by the app: [lowest, highest]
  const setRange = (p, lo, hi) => { p.setPlaybackQualityRange(lo, hi); range = [lo, hi]; };
  const prefsKey = () => currentId() + '|' + prefs.quality + '|' + prefs.speed + '|' + background;

  function applyPrefs(force) {
    const id = currentId();
    const p = player();
    const v = video();
    if (!id || !p || !v || isAd()) return;
    const key = prefsKey();
    if (!force && key === appliedFor) return;
    let levelsMissing = false;
    try {
      const available = (p.getAvailableQualityLevels && p.getAvailableQualityLevels()) || [];
      // The requested quality, or the best available below it.
      const atMost = (want) => QUALITY_ORDER.slice(Math.max(0, QUALITY_ORDER.indexOf(want))).find((x) => available.includes(x));
      if (background) {
        if (v.paused) return; // again on the next 'playing'
        lowerQuality(p);
      } else if (prefs.quality && prefs.quality !== 'auto' && p.setPlaybackQualityRange) {
        const q = atMost(prefs.quality) || prefs.quality;
        setRange(p, q, q);
      } else if (prefs.autoFloor && p.setPlaybackQualityRange) {
        // "auto": YouTube's ABR starts at 240p/360p and climbs slowly. On Wi-Fi keep a floor and
        // let it choose freely above it (up to the best level of this video).
        const floor = atMost(prefs.autoFloor);
        // Upper end: what the screen can show (short side in device px), like the official app.
        const screenPx = Math.min(screen.width, screen.height) * (window.devicePixelRatio || 1);
        const best = QUALITY_ORDER.find((x) => available.includes(x) && (QUALITY_HEIGHT[x] || 0) <= screenPx * 1.1)
          || QUALITY_ORDER.slice().reverse().find((x) => available.includes(x));
        if (floor && best) {
          setRange(p, floor, best);
          TT.log('quality range ' + floor + '..' + best);
        }
        else levelsMissing = true; // not known yet - retried on the next 'playing'
      }
    } catch (e) { /* player not ready yet */ }
    // The element accepts speeds beyond YouTube's 2x menu limit.
    if (prefs.speed && Math.abs(v.playbackRate - prefs.speed) > 0.01) v.playbackRate = prefs.speed;
    if (key.split('|')[0] !== guardFor) {
      // YouTube loads the captions module and the audio tracks a few seconds after playback starts:
      // keep correcting for a short window per video, then leave the user's own choice alone.
      guardFor = key.split('|')[0];
      guardUntil = Date.now() + 10000;
    }
    if (!levelsMissing) appliedFor = key;
    TT.log('prefs applied: ' + key + (levelsMissing ? ' (quality levels not known yet)' : ''));
  }

  let guardFor = '';
  let guardUntil = 0;
  setInterval(() => {
    if (Date.now() > guardUntil || guardFor !== currentId() || isAd()) return;
    const p = player();
    if (!p) return;
    if (prefs.originalAudio) forceOriginalAudio(p);
    if (prefs.noAutoCaptions) disableCaptions(p);
  }, 500);

  /** Finds the (obfuscated) language info object of an audio track: the one with isAutoDubbed. */
  function trackInfo(track) {
    if (!track || typeof track !== 'object') return null;
    if ('isAutoDubbed' in track) return track;
    for (const k in track) {
      const v = track[k];
      if (v && typeof v === 'object' && !Array.isArray(v) && 'isAutoDubbed' in v) return v;
    }
    return null;
  }

  /** AI dubbing: switch back to the original-language track (the one YouTube marks as original/default). */
  function forceOriginalAudio(p) {
    try {
      const cur = trackInfo(p.getAudioTrack && p.getAudioTrack());
      if (!cur || !cur.isAutoDubbed) return;
      const tracks = (p.getAvailableAudioTracks && p.getAvailableAudioTracks()) || [];
      const original = tracks.find((t) => { const i = trackInfo(t); return i && !i.isAutoDubbed && (i.isDefault || /original/i.test(i.name || '')); })
        || tracks.find((t) => { const i = trackInfo(t); return i && !i.isAutoDubbed; });
      if (original && p.setAudioTrack) {
        p.setAudioTrack(original);
        TT.log('audio: switched from auto-dubbed to original');
      }
    } catch (e) { /* API not ready */ }
  }

  /** Captions that YouTube switches on by itself (account/region defaults) - off per video. */
  function disableCaptions(p) {
    try {
      const track = p.getOption && p.getOption('captions', 'track');
      if (track && track.languageCode) {
        p.setOption('captions', 'track', {});
        TT.log('captions: auto-enabled track ' + track.languageCode + ' turned off');
      }
    } catch (e) { /* captions module not loaded */ }
  }

  TT.on('player-prefs', (cmd) => {
    prefs = { quality: cmd.quality || 'auto', speed: cmd.speed || 1, originalAudio: !!cmd.originalAudio, noAutoCaptions: !!cmd.noAutoCaptions, autoFloor: cmd.autoFloor || '' };
    applyPrefs(true);
  });

  // --- battery: no full-quality picture while nobody sees it -----------------------------------
  // Background playback needs only the sound, but the WebView would keep downloading and decoding
  // e.g. 1080p60 with the screen off. The web player has no audio-only mode, so the picture drops
  // to the smallest quality (the sound is a separate stream and stays the same).
  const QUALITY_KEY = 'yt-player-quality';
  let before = null; // { id, range, playing } to go back to
  let backgroundTimer = 0;

  function lowerQuality(p) {
    if (!before) {
      // Differs from what the app set last: the user picked it in YouTube's own menu.
      const preferred = (p.getPreferredQuality && p.getPreferredQuality()) || 'auto';
      before = { id: currentId(), range: range && range[1] === preferred ? range : [preferred, preferred], playing: p.getPlaybackQuality() };
    }
    // YouTube remembers the quality for later videos; that must not become 144p.
    const stored = localStorage.getItem(QUALITY_KEY);
    // One fixed level: with the screen off YouTube never acts on a mere upper limit. Costs one short
    // gap (buffer is replaced), hence the delay before it is done.
    p.setPlaybackQualityRange('tiny', 'tiny');
    if (stored === null) localStorage.removeItem(QUALITY_KEY); else localStorage.setItem(QUALITY_KEY, stored);
    TT.log('background: picture down to the lowest quality (was ' + before.range.join('..') + ')');
  }

  function restoreQuality() {
    const p = player();
    const v = video();
    const b = before;
    if (!p || !v) return;
    const same = b.id === currentId(); // else: the next video started in the background
    const settle = () => {
      if (background || before !== b) return;
      before = null;
      if (same) setRange(p, b.range[0], b.range[1]);
      else { setRange(p, 'auto', 'auto'); applyPrefs(true); }
    };
    if (Math.min(v.videoHeight, v.videoWidth) > QUALITY_HEIGHT.small) { settle(); return; } // still buffered in full quality
    // One fixed level replaces the low-quality buffer at once; then the normal range applies again.
    const want = same && QUALITY_HEIGHT[b.playing] ? b.playing : 'hd720';
    const now = QUALITY_ORDER.slice(QUALITY_ORDER.indexOf(want)).find((x) => p.getAvailableQualityLevels().includes(x));
    if (now) p.setPlaybackQualityRange(now, now);
    setTimeout(settle, 4000);
    TT.log('foreground: picture back to ' + now);
  }

  TT.on('player-background', (cmd) => {
    clearTimeout(backgroundTimer);
    if (cmd.on) {
      // Not for a quick look at another app.
      backgroundTimer = setTimeout(() => { background = true; applyPrefs(false); }, 15000);
    } else if (background) {
      background = false;
      if (!before) return; // paused all the time: nothing was changed
      appliedFor = prefsKey();
      try { restoreQuality(); } catch (e) { TT.log('quality restore failed ' + e); }
    }
  });

  // --- tools from the native player sheet ----------------------------------------------------
  TT.on('player-tool', (cmd) => {
    const p = player();
    const v = video();
    if (!v) return;
    switch (cmd.action) {
      case 'loop': {
        const on = cmd.value === 'on';
        v.loop = on;
        try { p && p.setLoopVideo && p.setLoopVideo(on); } catch (e) { /* ignore */ }
        break;
      }
      case 'speed': v.playbackRate = parseFloat(cmd.value) || 1; break;
      case 'quality':
        try {
          setRange(p, cmd.value, cmd.value);
          appliedFor = prefsKey(); // the user's choice wins for this video
        } catch (e) { /* ignore */ }
        break;
      case 'seek-to':
        try { p.seekTo(parseFloat(cmd.value), true); } catch (e) { v.currentTime = parseFloat(cmd.value); }
        break;
      case 'seek-by':
        try { p.seekTo(Math.max(0, v.currentTime + parseFloat(cmd.value)), true); } catch (e) { v.currentTime += parseFloat(cmd.value); }
        break;
      case 'captions-off': disableCaptions(p); break;
      case 'zoom': { // fullscreen pinch: crop the video to fill the screen (YouTube rewrites inline sizes)
        if (!document.getElementById('tt-zoom-css')) {
          const s = document.createElement('style');
          s.id = 'tt-zoom-css';
          s.textContent = 'html.tt-zoom video.html5-main-video{width:100vw!important;height:100vh!important;left:0!important;top:0!important;object-fit:cover!important}';
          document.documentElement.appendChild(s);
        }
        document.documentElement.classList.toggle('tt-zoom', cmd.value === 'on');
        break;
      }
      case 'close-menu': // Back with a YouTube sheet open: close it like m.youtube's own back
        if (location.hash.includes('bottom-sheet')) history.back();
        else { const s = document.querySelector('ytw-scrim'); if (s) s.click(); }
        break;
    }
    TT.log('tool ' + cmd.action + ' ' + cmd.value);
  });
  for (const type of ['loadedmetadata', 'playing']) {
    document.addEventListener(type, (e) => { if (e.target instanceof HTMLVideoElement) setTimeout(() => applyPrefs(false), 300); }, true);
  }
  // A new video in the same page (autoplay, recommendation): YouTube resets speed/quality.
  window.addEventListener('tt:navigate', () => { appliedFor = ''; setTimeout(() => applyPrefs(false), 800); });

  // --- SponsorBlock ------------------------------------------------------------------------------
  let segments = { videoId: '', list: [], skipped: new Set() };

  TT.on('sponsor-segments', (cmd) => {
    segments = { videoId: cmd.videoId, list: cmd.segments || [], skipped: new Set(), marks: cmd.marks !== false };
    marksKey = '';
    clearPrompt(); // new segment list: indices of the old one mean nothing now
    drawMarks();
    TT.log('sponsorblock: ' + segments.list.length + ' segments for ' + cmd.videoId);
  });

  // Segment marks on YouTube's own seekbar while its controls are open (the native strip covers the
  // collapsed state). Same palette as the native strip (PlayerTools.kt).
  const SB_COLORS = { sponsor: '#00d400', selfpromo: '#ffff00', interaction: '#cc00ff', intro: '#00ffff', outro: '#0202ed',
    preview: '#008fd6', music_offtopic: '#ff9900', filler: '#7300ff' };
  let marksKey = '';
  function drawMarks() {
    const bar = document.querySelector('yt-chaptered-progress-bar-line');
    const v = video();
    const show = segments.marks && segments.videoId === currentId() && segments.list.length > 0;
    let layer = bar && bar.querySelector(':scope > .tt-sb-marks');
    if (!bar || !v || !show || !(v.duration > 0)) { if (layer) layer.remove(); marksKey = ''; return; }
    const key = segments.videoId + '|' + v.duration + '|' + segments.list.length;
    if (layer && key === marksKey) return;
    if (!layer) {
      layer = document.createElement('div');
      layer.className = 'tt-sb-marks';
      layer.style.cssText = 'position:absolute;inset:0;pointer-events:none;z-index:1';
      if (getComputedStyle(bar).position === 'static') bar.style.position = 'relative';
      bar.appendChild(layer);
    }
    layer.textContent = '';
    for (const s of segments.list) {
      const m = document.createElement('div');
      const l = Math.max(0, Math.min(1, s.start / v.duration)) * 100;
      const w = Math.max(0, Math.min(1, s.end / v.duration)) * 100 - l;
      m.style.cssText = 'position:absolute;top:0;bottom:0;left:' + l + '%;width:max(2px,' + w + '%);background:' + (SB_COLORS[s.category] || '#fff');
      layer.appendChild(m);
    }
    marksKey = key;
  }

  let controlsShown = null;
  let menuShown = null;
  let boxShown = null;
  // A YouTube menu / sheet over the player (gear, quality, speed, comments ...): m.youtube marks it
  // with #bottom-sheet and dims the page with a scrim. The app pauses its swipe gestures meanwhile.
  const menuOpen = () => location.hash.includes("bottom-sheet") ||
    [...document.querySelectorAll("ytw-scrim, .ytSpecBottomSheetLayoutHost")].some((e) => e.getBoundingClientRect().height > 0 && getComputedStyle(e).visibility !== "hidden");
  // While a video loads, show its thumbnail like the YouTube app does (instead of a blank box).
  // hq720 is 16:9 but missing on some old videos: then hqdefault.
  let posterFor = '';
  function setPoster() {
    const v = video(), id = currentId();
    if (!v || !id || posterFor === id) return;
    posterFor = id;
    const hd = 'https://i.ytimg.com/vi/' + id + '/hq720.jpg';
    const img = new Image();
    img.onload = () => { if (currentId() === id && video()) video().poster = hd; };
    img.onerror = () => { if (currentId() === id && video()) video().poster = 'https://i.ytimg.com/vi/' + id + '/hqdefault.jpg'; };
    img.src = hd;
  }

  setInterval(() => {
    setPoster();
    drawMarks(); // YouTube re-renders the bar (new video, chapters)
    const c = document.querySelector('.player-controls-content');
    const shown = !!c && !isAd() && getComputedStyle(c).visibility === 'visible' && c.getBoundingClientRect().height > 0;
    if (shown !== controlsShown) {
      controlsShown = shown;
      TT.post('player-controls', { visible: shown });
    }
    // Where the video sits in the page (CSS px). On wide screens (tablet, unfolded Fold) m.youtube
    // caps the player height and centres it, so it is not simply width * 9/16.
    const p = document.querySelector('#player-container-id') || document.querySelector('.html5-video-player');
    const r = p && p.getBoundingClientRect();
    const box = r && r.width > 0 && r.height > 0 ? [r.left, r.top, r.width, r.height].map(Math.round).join(',') : '';
    if (box !== boxShown) {
      boxShown = box;
      if (box) TT.post('player-box', { left: Math.round(r.left), top: Math.round(r.top), width: Math.round(r.width), height: Math.round(r.height) });
    }
    const menu = menuOpen();
    if (menu !== menuShown) {
      menuShown = menu;
      TT.post('player-menu', { open: menu });
    }
  }, 250);

  let prompted = -1; // index of the "button" segment the native skip button is shown for

  function seekTo(v, t) {
    const p = player();
    try { p && p.seekTo ? p.seekTo(t, true) : (v.currentTime = t); } catch (err) { v.currentTime = t; }
  }

  document.addEventListener('timeupdate', (e) => {
    const v = e.target;
    if (!(v instanceof HTMLVideoElement)) return;
    // Another video (or an ad) is playing: a prompt from the previous one must not stay up -
    // tapping it would seek this video to the old segment's end.
    if (isAd() || segments.videoId !== currentId() || segments.list.length === 0) { clearPrompt(); return; }
    const t = v.currentTime;
    let inButton = -1;
    segments.list.forEach((s, i) => {
      const inside = t >= s.start && t < s.end - 0.3;
      if (!inside) return;
      if (s.action === 'auto') {
        // once: seeking back into a skipped segment plays it (manual replay).
        if (s.once && segments.skipped.has(i)) return;
        segments.skipped.add(i);
        seekTo(v, s.end);
        TT.post('sponsor-skipped', { category: s.category, seconds: s.end - s.start });
      } else if (s.action === 'button') {
        inButton = i;
      }
    });
    if (inButton !== prompted) {
      prompted = inButton;
      const s = segments.list[inButton];
      TT.post('sponsor-prompt', s ? { category: s.category, end: s.end, videoId: segments.videoId } : {});
    }
  }, true);
  function clearPrompt() { if (prompted !== -1) { prompted = -1; TT.post('sponsor-prompt', {}); } }
  window.addEventListener('tt:navigate', clearPrompt);

  // --- Return YouTube Dislike ------------------------------------------------------------------
  let dislikes = { videoId: '', count: -1 };
  const lang = document.documentElement.lang || navigator.language || 'de';
  const compact = new Intl.NumberFormat(lang, { notation: 'compact', maximumFractionDigits: 1 });

  function applyDislikes() {
    if (dislikes.videoId !== currentId() || dislikes.count < 0) return;
    const btn = document.querySelector('button.tt-dislike');
    if (!btn) return;
    let label = btn.querySelector('.tt-pill-label');
    if (!label) {
      label = document.createElement('span');
      label.className = 'tt-pill-label';
      btn.appendChild(label);
    }
    const text = compact.format(dislikes.count);
    if (label.textContent !== text) label.textContent = text;
  }

  TT.on('dislikes', (cmd) => {
    dislikes = { videoId: cmd.videoId, count: cmd.count };
    applyDislikes();
  });
  // The action bar is (re)rendered by YouTube at any time; keep the label in place.
  setInterval(applyDislikes, 1000);

  // --- films: m.youtube refuses them ------------------------------------------------------------
  // Free films answer with UNPLAYABLE and a "watch in the YouTube app" deep link (mweb_to_native).
  // The app then plays them through a hidden desktop page laid over the player area (film mode).
  if (TT_CONFIG.role === 'player') {
    let filmFor = '';
    setInterval(() => {
      const id = currentId();
      if (!id || id === filmFor) return;
      let st = null;
      try { const p = player(); st = p && p.getPlayerResponse && p.getPlayerResponse().playabilityStatus; } catch (e) { return; }
      if (!st || st.status === 'OK') return;
      if (!JSON.stringify(st).includes('mweb_to_native')) return;
      filmFor = id;
      TT.log('film: ' + id + ' refused in mobile browsers (' + st.status + ')');
      TT.post('film-needed', { videoId: id });
    }, 500);
    window.addEventListener('tt:navigate', () => { filmFor = ''; });

    const filmCss = document.createElement('style');
    filmCss.id = 'tt-film-cover';
    filmCss.textContent = 'html.tt-film #movie_player { visibility: hidden !important; } '
      + 'html.tt-film #player-container-id, html.tt-film .player-container { background: #000 !important; }';
    (document.head || document.documentElement).appendChild(filmCss);
    TT.on('film-mode', (cmd) => document.documentElement.classList.toggle('tt-film', !!cmd.on));
  }
})();
