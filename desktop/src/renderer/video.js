'use strict';
/* global api, S, h, icon, t, errorText, bytes, duration, loadMedia, lazyImage, MeshLocalCap, openViewer, openMessageFile, phoneProgress, MeshVideoState, pauseMusic, setImageSource, pauseLoudNote, msgById */

/*
 * Videos im Chat wie bei Telegram am Computer: Vorschaubild mit Play-Knopf, Dauer und Größe; ein Klick
 * spielt das Video direkt in der Blase ab (das Seitenverhältnis der Blase bleibt) – mit eigener
 * schlanker Leiste: Play/Pause, Fortschritt zum Spulen, Zeit, Ton, Vollbild. Vollbild übergibt den
 * laufenden Spieler an die Vollbildansicht (media.js), dort geht es an derselben Stelle weiter und
 * auf Wunsch ins echte Vollbild; beim Schließen kehrt er angehalten in die Blase zurück.
 *
 * Geladen wird im Hauptprozess (files.js, MediaStreams): Die Adresse spielt ab, sobald die ersten
 * Stücke vom Handy da sind, Spulen holt die Stelle vor; der Ring zeigt, wie weit die Datei ist, das ✕
 * bricht ab. Hat das Handy das Video selbst noch nicht, lädt es es und der Computer wartet darauf.
 *
 * Es läuft immer nur ein Video mit Ton (auch Sprachnachrichten halten an); was aus dem Bild scrollt,
 * hält an. Kurze Videos ohne Ton laufen wie GIFs stumm in Schleife – ob Ton dabei ist, merkt sich die
 * Oberfläche beim ersten Abspielen; danach starten sie von selbst, wenn sie ins Bild kommen.
 *
 * Neu gezeichnete Nachrichtenlisten (renderMessages) bekommen über videoBox() den laufenden Spieler
 * zurück statt eines neuen Vorschaubilds – im selben Durchgang umgehängt, spielt er einfach weiter.
 */

const VS = MeshVideoState;
/** Umfang des Ladekreises (r = 21 im viewBox 48). */
const RING_C = 2 * Math.PI * 21;
/** So lange bleibt die Leiste nach der letzten Mausbewegung stehen, während das Video läuft. */
const UI_HIDE_MS = 2500;
const AUDIO_STORE = 'videoaudio:';
/** So viele Videos merkt sich die Oberfläche, ob sie Ton haben (die ältesten gehen, localcap.js). */
const AUDIO_STORE_MAX = 1000;

/**
 * Spieler je Nachricht (in der Blase oder in der Vollbildansicht); viewer: der in der Vollbildansicht;
 * declined: abgebrochene – die starten auch als GIF nicht mehr von selbst.
 */
const VP = { players: new Map(), viewer: null, declined: new Set(), observer: null, root: null, frame: 0, fullscreenLeft: 0 };

/** Seitenverhältnis der Blase wie bei Fotos: aus dem Vorschaubild, in Grenzen, sonst 16:9. */
function videoRatio(f) {
  return f?.w > 0 && f?.h > 0 ? Math.min(1.9, Math.max(0.6, f.w / f.h)) : 16 / 9;
}

/** Ob das Video Ton hat: hier schon festgestellt, vom Handy gemeldet (file.audio) oder null. */
function knownAudio(m) {
  try {
    const v = MeshLocalCap.get(localStorage, AUDIO_STORE, m.id);
    if (v === '1' || v === '0') return v === '1';
  } catch {
    // gesperrt – dann eben nicht gemerkt
  }
  return typeof m.file?.audio === 'boolean' ? m.file.audio : null;
}

function rememberAudio(id, audio) {
  try {
    MeshLocalCap.set(localStorage, AUDIO_STORE, id, audio ? '1' : '0', AUDIO_STORE_MAX);
  } catch {
    // gesperrt
  }
}

const isGifVideo = (m, audio = knownAudio(m)) => VS.gifLike(m.file?.ms || 0, audio, m.file?.gif === true);

function ringEl(extra = '') {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 48 48');
  svg.setAttribute('class', `vp-ring ${extra}`.trim());
  svg.setAttribute('aria-hidden', 'true');
  for (const name of ['track', 'arc']) {
    const c = document.createElementNS(ns, 'circle');
    c.setAttribute('cx', '24');
    c.setAttribute('cy', '24');
    c.setAttribute('r', '21');
    c.setAttribute('class', name);
    svg.append(c);
  }
  return svg;
}

function setRing(svg, p) {
  if (!svg) return;
  svg.classList.toggle('indeterminate', !(p > 0));
  svg.querySelector('.arc').style.strokeDashoffset = String(VS.ringOffset(p > 0 ? p : 0.25, RING_C));
}

/** „0:08 · 1,2 MB“ bzw. „GIF · 1,2 MB“ unten links auf dem Vorschaubild. */
function idleMeta(m) {
  const f = m.file || {};
  const length = isGifVideo(m) ? t('gif') : f.ms ? duration(f.ms) : '';
  return [length, f.size ? bytes(f.size) : ''].filter(Boolean).join(' · ');
}

// ------------------------------------------------------------------ Blase

/** Video in der Blase: der Spieler, der dort gerade läuft, oder ein Vorschaubild. */
function videoBox(m) {
  const p = VP.players.get(m.id);
  if (p && p.place === 'bubble' && !p.dead) {
    p.m = m;
    observeBox(p.box);
    syncPlayer(p);
    return p.box;
  }
  return idleBox(m);
}

/** Vorschaubild mit Play-Knopf, Dauer und Größe; ein Klick spielt in der Blase ab. */
function idleBox(m) {
  const f = m.file || {};
  const pct = Math.round(phoneProgress(f) * 100);
  const img = h('img', { class: 'vp-thumb', alt: '' });
  const badge = f.complete ? icon('play') : f.wanted ? h('span', { class: 'pct' }, `${pct}%`) : icon('download');
  const box = h(
    'div',
    {
      class: 'image video',
      'data-vid': m.id,
      title: f.complete ? t('video_play') : f.wanted ? t('phone_loading', { pct }) : t('video_load_play'),
    },
    img,
    h('div', { class: 'play-badge' }, badge),
    h('div', { class: 'video-meta' }, icon('video'), h('span', {}, idleMeta(m))),
  );
  box.style.setProperty('--ratio', String(videoRatio(f)));
  box.onclick = (e) => {
    e.stopPropagation();
    startPlayer(createPlayer(m, box, 'bubble'));
  };
  if (f.thumb) lazyImage(box, `${m.id}#thumb`, () => loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }, { urgent: false }), (url) => setImageSource(img, url));
  observeBox(box);
  return box;
}

/** Aus dem Vorschaubild wird ein Spieler: Video, Mitte (Play/Ladekreis), Leiste, Ladeanzeige, Fehler. */
function createPlayer(m, box, place) {
  const video = h('video', { playsinline: true, preload: 'auto', disablepictureinpicture: true, disableremoteplayback: true });
  const fill = h('i', { class: 'vp-done' });
  const buffered = h('i', { class: 'vp-buf' });
  const seek = h(
    'div',
    { class: 'vp-seek', role: 'slider', tabindex: '0', 'aria-label': t('video_seek'), 'aria-valuemin': '0', 'aria-valuemax': '100', 'aria-valuenow': '0' },
    h('div', { class: 'vp-track' }, buffered, fill),
    h('span', { class: 'vp-knob' }),
  );
  const p = {
    id: m.id,
    m,
    box,
    video,
    place,
    seek,
    state: 'idle',
    ref: { message: m.id },
    name: m.file?.name || 'video.mp4',
    audio: knownAudio(m),
    size: m.file?.size || 0,
    received: 0,
    downloading: false,
    wantPlay: false,
    modes: {},
  };
  p.gif = isGifVideo(m, p.audio);
  p.center = h('button', { class: 'vp-center', type: 'button' });
  p.play = h('button', { class: 'vp-btn vp-play', type: 'button' });
  p.mute = h('button', { class: 'vp-btn vp-mute', type: 'button' });
  p.full = h('button', { class: 'vp-btn vp-full', type: 'button' });
  p.time = h('span', { class: 'vp-time' });
  p.gifLabel = h('span', { class: 'vp-gif-label' }, t('gif'));
  p.dlRing = ringEl('mini');
  p.dlText = h('span', { class: 'vp-dl-text' });
  p.dl = h('div', { class: 'vp-dl', hidden: true }, p.dlRing, p.dlText, h('button', { class: 'vp-dl-cancel', type: 'button', title: t('video_cancel'), onclick: (e) => { e.stopPropagation(); cancelVideo(p); } }, icon('close')));
  p.errorText = h('span', {});
  p.error = h(
    'div',
    { class: 'vp-error', hidden: true },
    p.errorText,
    h(
      'div',
      { class: 'vp-error-btns' },
      h('button', { type: 'button', onclick: (e) => { e.stopPropagation(); startPlayer(p); } }, t('video_retry')),
      h('button', { type: 'button', onclick: (e) => { e.stopPropagation(); openMessageFile(p.m); } }, t('open')),
    ),
  );
  p.bar = h('div', { class: 'vp-bar' }, p.play, p.time, seek, p.gifLabel, p.mute, p.full);
  box.onclick = null;
  box.removeAttribute('title');
  box.querySelector('.play-badge')?.remove();
  box.classList.add('vp');
  box.tabIndex = 0;
  box.setAttribute('aria-label', t('video'));
  box.append(video, p.center, p.dl, p.bar, p.error);
  wirePlayer(p);
  VP.players.set(m.id, p);
  return p;
}

function wirePlayer(p) {
  const { video, box } = p;
  video.addEventListener('playing', () => {
    p.state = 'playing';
    p.buffering = false;
    syncPlayer(p);
    showUi(p);
    startLoop();
  });
  video.addEventListener('pause', () => {
    if (p.state !== 'error' && video.src) p.state = video.ended && !video.loop ? 'ended' : 'paused';
    syncPlayer(p);
  });
  video.addEventListener('ended', () => {
    if (video.loop) return;
    p.state = 'ended';
    syncPlayer(p);
  });
  video.addEventListener('waiting', () => {
    p.buffering = true;
    syncPlayer(p);
  });
  video.addEventListener('canplay', () => {
    p.buffering = false;
    syncPlayer(p);
  });
  video.addEventListener('loadedmetadata', () => {
    if (video.videoWidth > 0 && video.videoHeight > 0) box.style.setProperty('--vratio', String(video.videoWidth / video.videoHeight));
    paint(p);
  });
  video.addEventListener('loadeddata', () => box.classList.add('has-frame'));
  video.addEventListener('timeupdate', () => {
    detectAudio(p);
    if (video.paused) paint(p);
  });
  for (const ev of ['durationchange', 'progress', 'seeked']) video.addEventListener(ev, () => paint(p));
  video.addEventListener('volumechange', () => syncPlayer(p));
  video.addEventListener('error', () => {
    if (p.state !== 'idle' && !p.dead && video.getAttribute('src')) showError(p, t('video_failed'));
  });

  box.addEventListener('click', (e) => {
    if (e.target.closest('.vp-bar, .vp-dl, .vp-error')) return;
    e.stopPropagation();
    box.focus({ preventScroll: true });
    if (p.state !== 'loading') toggleVideo(p);
  });
  box.addEventListener('dblclick', (e) => {
    if (e.target.closest('.vp-bar, .vp-dl, .vp-error, .vp-center')) return;
    e.stopPropagation();
    fullscreenVideo(p);
  });
  box.addEventListener('keydown', (e) => onVideoKey(p, e));
  box.addEventListener('mousemove', () => showUi(p));
  box.addEventListener('mouseleave', () => hideUiSoon(p, 400));
  p.center.addEventListener('click', (e) => {
    e.stopPropagation();
    box.focus({ preventScroll: true });
    if (p.state === 'loading') cancelVideo(p);
    else toggleVideo(p);
  });
  // Nach einem Klick auf die Leiste bekommt das Video den Fokus zurück – die Leertaste spielt dann weiter.
  const button = (el, fn) =>
    el.addEventListener('click', (e) => {
      e.stopPropagation();
      fn();
      box.focus({ preventScroll: true });
    });
  button(p.play, () => toggleVideo(p));
  button(p.mute, () => muteVideo(p));
  button(p.full, () => fullscreenVideo(p));
  wireSeek(p);
}

/** Klicken springt, Ziehen zeigt die Stelle sofort und spult beim Loslassen. */
function wireSeek(p) {
  const seek = p.seek;
  const at = (e) => {
    const r = seek.getBoundingClientRect();
    return VS.fraction(e.clientX, r.left, r.width);
  };
  seek.addEventListener('click', (e) => e.stopPropagation());
  seek.addEventListener('pointerdown', (e) => {
    if (e.button !== 0) return;
    e.preventDefault();
    e.stopPropagation();
    seek.setPointerCapture(e.pointerId);
    p.dragging = true;
    p.dragAt = at(e);
    p.box.classList.add('vp-dragging');
    paint(p);
    const move = (ev) => {
      p.dragAt = at(ev);
      paint(p);
    };
    const end = (ev) => {
      seek.removeEventListener('pointermove', move);
      seek.removeEventListener('pointerup', end);
      seek.removeEventListener('pointercancel', end);
      p.dragging = false;
      p.box.classList.remove('vp-dragging');
      if (ev.type === 'pointerup') seekVideo(p, at(ev));
      paint(p);
      showUi(p);
    };
    seek.addEventListener('pointermove', move);
    seek.addEventListener('pointerup', end);
    seek.addEventListener('pointercancel', end);
  });
}

function onVideoKey(p, e) {
  // Knöpfe der Leiste bedienen sich mit Leertaste und Enter selbst.
  if (e.target !== p.box && e.target !== p.seek) return;
  if (e.ctrlKey || e.metaKey || e.altKey) return;
  const action = VS.keyAction(e.key);
  if (!action) return;
  e.preventDefault();
  e.stopPropagation();
  showUi(p);
  const total = VS.lengthOf(p.video.duration, p.m.file?.ms);
  if (action.type === 'toggle') toggleVideo(p);
  else if (action.type === 'seek' && total > 0) seekVideo(p, VS.seekBy(p.video.currentTime, action.by, total) / total);
  else if (action.type === 'to') seekVideo(p, action.at);
  else if (action.type === 'mute') muteVideo(p);
  else if (action.type === 'full') fullscreenVideo(p);
}

// ------------------------------------------------------------------ Abspielen

/** Adresse vom Hauptprozess holen und abspielen, sobald genug da ist. */
async function startPlayer(p) {
  if (p.dead) return;
  if (!p.gif) pauseVideos(p);
  p.state = 'loading';
  p.wantPlay = true;
  p.buffering = false;
  syncPlayer(p);
  let r;
  try {
    r = await api.mediaStream(p.ref, p.name);
  } catch (e) {
    if (!p.dead && p.state === 'loading') showError(p, errorText(e));
    return;
  }
  if (p.dead || p.state !== 'loading') return;
  p.size = r.size || p.size;
  p.received = r.received || 0;
  p.downloading = !r.complete;
  p.video.loop = p.gif;
  p.video.muted = p.gif || !!p.userMuted;
  p.video.src = r.url;
  syncPlayer(p);
  // Inzwischen lief ein anderes an (oder es scrollte weg): bereit, aber nicht losspielen.
  if (!p.wantPlay) {
    p.state = 'paused';
    syncPlayer(p);
    return;
  }
  playVideo(p);
}

function playVideo(p) {
  if (!p.gif) {
    pauseVideos(p);
    if (S.audio && !S.audio.el.paused) S.audio.el.pause();
    pauseMusic();
  }
  p.wantPlay = true;
  p.video.play()?.catch((e) => {
    // Angehalten, bevor es losging (anderes Video, weggescrollt) – kein Fehler.
    if (p.dead || e?.name === 'AbortError') return;
    showError(p, t('video_failed'));
  });
}

function toggleVideo(p) {
  if (p.dead) return;
  if (p.state === 'idle' || p.state === 'error' || !p.video.getAttribute('src')) {
    startPlayer(p);
  } else if (p.video.paused || p.video.ended) {
    if (p.video.ended) p.video.currentTime = 0;
    playVideo(p);
  } else {
    p.wantPlay = false;
    p.video.pause();
  }
}

function seekVideo(p, at) {
  const v = p.video;
  const apply = () => {
    const total = VS.lengthOf(v.duration, p.m.file?.ms);
    if (total > 0) v.currentTime = Math.min(total, Math.max(0, at * total));
    if (p.state === 'ended' && at < 1) p.state = 'paused';
    paint(p);
    syncPlayer(p);
  };
  if (v.readyState >= 1) apply();
  else v.addEventListener('loadedmetadata', apply, { once: true });
}

function muteVideo(p) {
  if (p.gif || p.audio === false) return;
  p.video.muted = !p.video.muted;
  p.userMuted = p.video.muted;
}

/** In der Blase: Vollbildansicht (läuft dort weiter); dort: echtes Vollbild an und aus. */
function fullscreenVideo(p) {
  if (p.place === 'bubble') {
    openViewer(p.id);
  } else if (document.fullscreenElement) {
    document.exitFullscreen().catch(() => {});
  } else {
    p.box.requestFullscreen?.().catch(() => {});
  }
}

/** Alle Videos mit Ton anhalten (außer except) – auch die, die gerade erst laden; ebenso eine Videonotiz mit Ton (videonote.js). */
function pauseVideos(except = null) {
  if (typeof pauseLoudNote === 'function') pauseLoudNote();
  // Eine vorgelesene Nachricht endet, sobald etwas anderes spielt (assistant.js).
  if (typeof MeshAssistant !== 'undefined') MeshAssistant.stopSpeaking();
  for (const q of VP.players.values()) {
    if (q === except || q.gif) continue;
    q.wantPlay = false;
    if (!q.video.paused) q.video.pause();
  }
}

/** Laden abbrechen: Übertragung weg, zurück zum Vorschaubild. */
function cancelVideo(p) {
  VP.declined.add(p.id);
  api.cancelMedia(p.ref, p.name).catch(() => {});
  if (VP.viewer === p) {
    // In der Vollbildansicht bleibt das Vorschaubild mit Play-Knopf stehen.
    p.state = 'idle';
    p.downloading = false;
    p.received = 0;
    p.video.removeAttribute('src');
    p.video.load();
    p.box.classList.remove('has-frame');
    syncPlayer(p);
    return;
  }
  destroyPlayer(p, true);
}

function showError(p, text) {
  p.state = 'error';
  p.wantPlay = false;
  p.errorText.textContent = text;
  syncPlayer(p);
}

/** Spieler aufgeben (Blase verschwunden, abgebrochen); restore: wieder das Vorschaubild hinstellen. */
function destroyPlayer(p, restore = false) {
  if (VP.players.get(p.id) === p) VP.players.delete(p.id);
  if (VP.viewer === p) VP.viewer = null;
  p.dead = true;
  clearTimeout(p.uiTimer);
  VP.observer?.unobserve(p.box);
  p.video.pause();
  p.video.removeAttribute('src');
  p.video.load();
  if (restore && p.box.isConnected) p.box.replaceWith(idleBox(p.m));
}

/** Nach dem Neuzeichnen: Spieler, deren Blase nicht mehr da ist (anderer Chat, gelöscht), aufräumen. */
function sweepVideos() {
  for (const p of [...VP.players.values()]) if (!p.box.isConnected) destroyPlayer(p);
}

/** Fortschritt einer Übertragung vom Handy (media.js, onTransfer). */
function videoTransfer(ev) {
  const p = ev.ref?.message ? VP.players.get(ev.ref.message) : null;
  if (!p || p.dead) return;
  if (ev.done) {
    p.downloading = false;
    if (!ev.failed) p.received = p.size;
    else if (ev.cancelled && p.state === 'loading') return destroyPlayer(p, true);
    else if (p.state === 'loading') showError(p, t('video_failed'));
  } else {
    p.downloading = true;
    p.received = ev.received || 0;
    if (ev.total > 0) p.size = ev.total;
  }
  syncLoad(p);
  return undefined;
}

/** Ton erkannt (beim ersten Abspielen): merken; kurze ohne Ton laufen ab jetzt wie GIFs. */
function detectAudio(p) {
  if (p.audio !== null) return;
  const v = p.video;
  const audio = VS.hasAudio({ audioBytes: v.webkitAudioDecodedByteCount, videoBytes: v.webkitVideoDecodedByteCount, time: v.currentTime, muted: v.muted });
  if (audio === null) return;
  p.audio = audio;
  rememberAudio(p.id, audio);
  if (isGifVideo(p.m, audio)) {
    p.gif = true;
    v.loop = true;
    v.muted = true;
  }
  syncPlayer(p);
}

// ------------------------------------------------------------------ Anzeige

/** Leiste einblenden; während das Video läuft, verschwindet sie nach UI_HIDE_MS wieder. */
function showUi(p) {
  p.box.classList.add('vp-ui');
  hideUiSoon(p, UI_HIDE_MS);
}

function hideUiSoon(p, ms) {
  clearTimeout(p.uiTimer);
  p.uiTimer = setTimeout(() => {
    // Wer mit der Tastatur auf der Leiste spult, behält sie.
    if (!p.video.paused && !p.dragging && document.activeElement !== p.seek) p.box.classList.remove('vp-ui');
  }, ms);
}

/** Inhalt nur tauschen, wenn sich etwas geändert hat (syncPlayer kommt oft). */
function swap(p, key, el, mode, build) {
  if (p.modes[key] === mode) return;
  p.modes[key] = mode;
  el.replaceChildren(...[].concat(build()));
}

/** Zustand → Klassen, Symbole und Texte. */
function syncPlayer(p) {
  const v = p.video;
  const playing = !v.paused && !v.ended;
  const started = p.state !== 'idle' && p.state !== 'loading';
  const box = p.box;
  box.classList.toggle('vp-loading', p.state === 'loading');
  box.classList.toggle('vp-started', started);
  box.classList.toggle('vp-playing', playing);
  box.classList.toggle('vp-ended', p.state === 'ended');
  box.classList.toggle('vp-buffering', !!p.buffering && playing);
  box.classList.toggle('vp-gif', !!p.gif);
  box.classList.toggle('vp-failed', p.state === 'error');
  box.classList.toggle('vp-viewer', p.place === 'viewer');
  p.error.hidden = p.state !== 'error';
  const center = p.state === 'loading' ? 'loading' : p.buffering && playing ? 'buffering' : p.state === 'ended' ? 'ended' : 'play';
  swap(p, 'center', p.center, center, () => {
    if (center === 'loading') {
      p.ring = ringEl();
      return [p.ring, icon('close')];
    }
    p.ring = null;
    if (center === 'buffering') return h('span', { class: 'spinner' });
    return icon(center === 'ended' ? 'replay' : 'play');
  });
  p.center.title = center === 'loading' ? t('video_cancel') : center === 'ended' ? t('video_replay') : t('play');
  p.center.setAttribute('aria-label', p.center.title);
  swap(p, 'play', p.play, playing ? 'pause' : 'play', () => icon(playing ? 'pause' : 'play'));
  p.play.title = t(playing ? 'pause' : 'play');
  const silent = p.audio === false;
  const muted = v.muted || silent;
  swap(p, 'mute', p.mute, muted ? 'off' : 'on', () => icon(muted ? 'muted' : 'volume'));
  p.mute.title = silent ? t('video_no_audio') : t(v.muted ? 'video_unmute' : 'video_mute');
  p.mute.disabled = silent;
  p.mute.hidden = !!p.gif;
  p.gifLabel.hidden = !p.gif;
  const inFullscreen = !!document.fullscreenElement && document.fullscreenElement === box;
  swap(p, 'full', p.full, inFullscreen ? 'exit' : 'enter', () => icon(inFullscreen ? 'fullscreenExit' : 'fullscreen'));
  p.full.title = t(inFullscreen ? 'video_exit_fullscreen' : 'video_fullscreen');
  syncLoad(p);
  paint(p);
}

/** Ladekreis, Ladeanzeige beim Abspielen und Text unten links. */
function syncLoad(p) {
  const total = p.size || p.m.file?.size || 0;
  const share = total > 0 ? Math.min(1, (p.received || 0) / total) : 0;
  setRing(p.ring, share);
  const progress = total > 0 ? `${bytes(p.received || 0)} / ${bytes(total)}` : '';
  const f = p.m.file || {};
  const phone = f.complete ? '' : t('phone_loading', { pct: Math.round(phoneProgress(f) * 100) });
  const meta = p.box.querySelector('.video-meta span');
  if (meta) meta.textContent = p.state === 'loading' ? [progress, phone].filter(Boolean).join(' · ') : idleMeta(p.m);
  p.dl.hidden = !(p.downloading && (p.state === 'playing' || p.state === 'paused' || p.state === 'ended'));
  if (!p.dl.hidden) {
    setRing(p.dlRing, share);
    p.dlText.textContent = progress;
  }
}

/** Fortschritt, Puffer und Zeit; während das Video läuft je Bild (startLoop). */
function paint(p) {
  const v = p.video;
  const total = VS.lengthOf(v.duration, p.m.file?.ms);
  const now = p.dragging ? p.dragAt * total : v.currentTime || 0;
  const at = total > 0 ? Math.min(1, now / total) : 0;
  const ranges = Array.from({ length: v.buffered.length }, (_, i) => [v.buffered.start(i), v.buffered.end(i)]);
  const buffered = total > 0 ? Math.min(1, VS.bufferedEnd(ranges, v.currentTime || 0) / total) : 0;
  p.box.style.setProperty('--vp', at.toFixed(4));
  p.box.style.setProperty('--vb', buffered.toFixed(4));
  const text = `${VS.clock(now, total)} / ${VS.clock(total, total)}`;
  if (p.time.textContent === text) return;
  p.time.textContent = text;
  p.seek.setAttribute('aria-valuenow', String(Math.round(at * 100)));
  p.seek.setAttribute('aria-valuetext', text);
}

function startLoop() {
  if (VP.frame) return;
  const step = () => {
    VP.frame = 0;
    let running = false;
    for (const p of VP.players.values()) {
      if (p.video.paused) continue;
      paint(p);
      running = true;
    }
    if (running) VP.frame = requestAnimationFrame(step);
  };
  VP.frame = requestAnimationFrame(step);
}

// ------------------------------------------------------------------ Sichtbarkeit

/** Beobachter für den Gesprächsbereich – neu, wenn der Bereich neu gebaut wurde. */
function observeBox(box) {
  const root = document.getElementById('messages');
  if (!root) return;
  if (VP.root !== root) {
    VP.observer?.disconnect();
    VP.root = root;
    VP.observer = new IntersectionObserver(onVisibility, { root, threshold: Array.from({ length: 21 }, (_, i) => i / 20) });
  }
  VP.observer.observe(box);
}

/** Aus dem Bild gescrollt: anhalten. GIF-artige laufen beim Zurückkommen weiter bzw. von selbst an. */
function onVisibility(entries) {
  for (const e of entries) {
    const box = e.target;
    const share = e.isIntersecting ? VS.visibleShare(e.intersectionRect.height, e.boundingClientRect.height, e.rootBounds?.height || 0) : 0;
    const p = VP.players.get(box.dataset.vid);
    if (p && p.box === box) {
      if (p.place !== 'bubble' || p.dead) continue;
      if (share < VS.PAUSE_SHARE) {
        if (p.wantPlay || !p.video.paused) {
          p.autoPaused = true;
          p.wantPlay = false;
          p.video.pause();
        }
      } else if (share >= VS.RESUME_SHARE && p.gif && p.autoPaused) {
        p.autoPaused = false;
        playVideo(p);
      }
    } else if (!p && share >= VS.RESUME_SHARE) {
      autoGif(box);
    }
  }
}

/** Bekannt GIF-artiges Video im Bild: stumm in Schleife starten (nur kleine, die das Handy hat). */
function autoGif(box) {
  const m = msgById(box.dataset.vid);
  if (!m || !box.isConnected || VP.players.has(m.id) || VP.declined.has(m.id)) return;
  const f = m.file || {};
  if (!f.complete || (f.size || 0) > VS.GIF_AUTO_MAX_BYTES || !isGifVideo(m)) return;
  startPlayer(createPlayer(m, box, 'bubble'));
}

// ------------------------------------------------------------------ Vollbildansicht (media.js)

/**
 * Video für die Vollbildansicht: der Spieler aus der Blase – er läuft an derselben Stelle weiter, in
 * der Blase steht solange das Vorschaubild – oder ein neuer, der gleich startet.
 */
function viewerVideo(m) {
  let p = VP.players.get(m.id);
  if (p && !p.dead) {
    if (p.place === 'bubble' && p.box.isConnected) p.box.replaceWith(idleBox(m));
    p.m = m;
  } else {
    p = createPlayer(m, idleBox(m), 'viewer');
    startPlayer(p);
  }
  p.place = 'viewer';
  VP.viewer = p;
  // GIF-artige laufen im Vollbild immer (stumm in Schleife) – auch wenn sie in der Blase gerade angehalten waren
  // (weggescrollt).
  if (p.gif && !p.dead && p.state !== 'loading' && (p.video.paused || p.video.ended)) {
    p.autoPaused = false;
    if (p.video.getAttribute('src')) playVideo(p);
    else startPlayer(p);
  }
  syncPlayer(p);
  requestAnimationFrame(() => {
    if (p.box.isConnected) p.box.focus({ preventScroll: true });
  });
  return p.box;
}

/**
 * Vollbildansicht schließt oder blättert weiter: Das Video hält an – immer, auch wenn es aus der Blase kam (sonst
 * liefe es nach dem Schließen unsichtbar weiter). Der Spieler geht angehalten zurück in seine Blase oder wird
 * aufgegeben, wenn es dort keine gibt (Album, nicht geladen).
 */
function leaveViewerVideo() {
  const p = VP.viewer;
  if (!p) return;
  VP.viewer = null;
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  p.wantPlay = false;
  p.autoPaused = false;
  p.video.pause();
  const slot = document.querySelector(`#messages .image.video[data-vid="${CSS.escape(p.id)}"]`);
  if (p.dead || !slot || slot === p.box || p.state === 'idle') {
    destroyPlayer(p);
    return;
  }
  p.place = 'bubble';
  slot.replaceWith(p.box);
  observeBox(p.box);
  syncPlayer(p);
}

/** Leertaste in der Vollbildansicht. */
function toggleViewerVideo() {
  if (!VP.viewer) return false;
  toggleVideo(VP.viewer);
  return true;
}

/**
 * Escape in der Vollbildansicht: erst das echte Vollbild verlassen. Gleich danach ankommende Escapes
 * gehören noch dazu (manche Systeme verlassen das Vollbild selbst und reichen die Taste weiter).
 */
function videoEscape() {
  if (document.fullscreenElement) {
    document.exitFullscreen().catch(() => {});
    return true;
  }
  return performance.now() - VP.fullscreenLeft < 400;
}

document.addEventListener('fullscreenchange', () => {
  if (!document.fullscreenElement) VP.fullscreenLeft = performance.now();
  for (const p of VP.players.values()) syncPlayer(p);
});
