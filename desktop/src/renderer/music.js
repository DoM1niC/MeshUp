'use strict';
/* global api, S, h, icon, t, toast, errorText, bytes, loadMedia, lazyImage, saveMessageFile, openMessageFile, fetchToPhone, phoneProgress,
   pauseVideos, downloadBar, speedLabel, VOICE_SPEEDS, MeshMusicInfo, setImageSource, MeshAudioDevices */

/*
 * Musik und andere Tondateien im Chat wie in der App: Cover (vom Handy aus den Tags oder das mitgeschickte
 * Vorschaubild, sonst eine Note in der Akzentfarbe), Titel und Interpret (sonst der Dateiname), runder Abspielknopf,
 * Leiste zum Spulen (Klicken, Ziehen, Pfeiltasten), Zeit und Geschwindigkeit wie bei Sprachnachrichten; darunter Typ
 * und Größe mit „Öffnen“ und „Speichern unter …“.
 *
 * Abgespielt wird mit <audio> über dieselbe Stück-Übertragung wie Videos (api.mediaStream, meshup-media://s/…): Es
 * spielt, sobald die ersten Stücke vom Handy da sind, Spulen holt die Stelle vor; hat das Handy die Datei selbst noch
 * nicht, lädt es sie und der Computer wartet darauf. Immer nur eine Tonquelle: Musik, Sprachnachrichten und Videos
 * halten sich gegenseitig an (pauseMusic aus app.js und video.js).
 */

const MI = MeshMusicInfo;
const MUSIC_SPEED_STORE = 'musicSpeed';
/** Der eine Spieler: {id, el (Audio), ms, m}; null, wenn nichts geladen ist. */
let musicNow = null;
let musicSpeed = null;
let musicFrame = 0;

function currentMusicSpeed() {
  if (musicSpeed == null) {
    try {
      const v = Number(localStorage.getItem(MUSIC_SPEED_STORE));
      musicSpeed = VOICE_SPEEDS.includes(v) ? v : 1;
    } catch {
      musicSpeed = 1;
    }
  }
  return musicSpeed;
}

/** Tondatei? Neuere Apps schicken file.music mit, sonst nach MIME und Dateiname. */
function isAudioFile(m) {
  return !!m.file?.music || MI.isAudio(m.file?.mime, m.file?.name);
}

/** Länge in ms: vom Handy (Tags oder Absender), sonst aus dem Spieler, sobald bekannt. */
function musicLength(m, a = null) {
  if (a && Number.isFinite(a.duration) && a.duration > 0) return a.duration * 1000;
  return m.file?.music?.ms || m.file?.ms || 0;
}

/** Vorschau in Zitaten und Antworten: „🎵 Titel – Interpret“ (ohne Tags der Dateiname). */
function musicPreview(m) {
  return `🎵 ${MI.line(m.file?.music?.title, m.file?.music?.artist, m.file?.name || t('file'))}`;
}

function musicEl(m) {
  const f = m.file || {};
  const info = f.music || {};
  const name = f.name || t('file');
  const cover = h('div', { class: 'mu-cover' }, icon('music'));
  // Cover aus den Tags (neuere Apps) bzw. das Vorschaubild, das der Absender mitschickte (auch ältere Apps).
  const coverParams = info.cover ? { message: m.id, cover: true } : f.thumb ? { message: m.id, thumb: true } : null;
  if (coverParams) {
    const key = `${m.id}#${info.cover ? 'cover' : 'thumb'}`;
    lazyImage(cover, key, () => loadMedia(key, coverParams, { urgent: false }), (url) => {
      const img = h('img', { alt: t('music_cover'), draggable: 'false' });
      setImageSource(img, url);
      cover.replaceChildren(img);
    });
  }
  const title = MI.title(info.title, name);
  const btn = h('button', { class: 'play', title: t('play') }, icon('play'));
  const seek = h(
    'div',
    { class: 'mu-seek', role: 'slider', tabindex: '0', 'aria-label': t('music_seek'), 'aria-valuemin': '0', 'aria-valuemax': '100', 'aria-valuenow': '0' },
    h('div', { class: 'mu-track' }, h('i', { class: 'mu-buf' }), h('i', { class: 'mu-done' })),
    h('span', { class: 'knob' }),
  );
  const speed = h('button', { class: 'speed', title: t('playback_speed') }, speedLabel(currentMusicSpeed()));
  const pct = Math.round(phoneProgress(f) * 100);
  const state = f.complete ? '' : f.wanted ? t('phone_loading', { pct }) : t('not_on_phone');
  const action = (name_, title_, fn) => h('button', { class: 'icon-btn small', title: title_, onclick: (e) => { e.stopPropagation(); fn(); } }, icon(name_));
  const actions = f.complete
    ? [action('open', t('open'), () => openMessageFile(m)), action('download', t('save_as'), () => saveMessageFile(m))]
    : f.wanted
      ? []
      : [action('download', t('download_to_phone'), () => fetchToPhone(m))];
  const el = h(
    'div',
    { class: 'music', 'data-music-id': m.id, 'data-ms': String(musicLength(m)) },
    h('div', { class: 'mu-head' }, cover, h('div', { class: 'mu-titles' }, h('div', { class: 'mu-title', title: name }, title), info.artist ? h('div', { class: 'mu-artist' }, info.artist) : null)),
    h('div', { class: 'mu-player' }, btn, h('div', { class: 'mu-main' }, seek, h('div', { class: 'mu-foot' }, h('span', { class: 'dur' }), speed))),
    h(
      'div',
      { class: 'mu-info' },
      h('span', { class: 'mu-details' }, [MI.label(f.name, f.mime, info.label), f.size ? bytes(f.size) : '', state].filter(Boolean).join(' · ')),
      h('div', { class: 'a-actions' }, actions),
    ),
    !f.complete && f.wanted ? h('div', { class: 'dl-bar phone' }, h('i', { style: { width: `${pct}%` } })) : null,
    downloadBar({ message: m.id }),
  );
  btn.onclick = (e) => {
    e.stopPropagation();
    toggleMusic(m);
  };
  speed.onclick = (e) => {
    e.stopPropagation();
    cycleMusicSpeed();
  };
  wireMusicSeek(seek, m);
  syncMusicEl(el);
  return el;
}

/** Spieler der Nachricht – der laufende oder ein neuer (der alte hört dann auf). */
async function musicAudio(m) {
  if (musicNow?.id === m.id) return musicNow.el;
  stopMusic();
  const now = { id: m.id, el: null, ms: musicLength(m), m, loading: true };
  musicNow = now;
  syncAllMusic();
  let r;
  try {
    r = await api.mediaStream({ message: m.id }, m.file?.name || 'audio');
  } finally {
    now.loading = false;
  }
  if (musicNow !== now) throw Object.assign(new Error('superseded'), { name: 'AbortError' });
  // Außerhalb des Dokuments: beim Wiedergabegerät aus Einstellungen → Audio selbst anmelden.
  const a = MeshAudioDevices.media(new Audio(r.url));
  a.preservesPitch = true;
  a.playbackRate = currentMusicSpeed();
  now.el = a;
  a.onplay = () => {
    // Nie zwei Tonquellen zugleich: Videos mit Ton und Sprachnachrichten halten an.
    pauseVideos();
    if (S.audio && !S.audio.el.paused) S.audio.el.pause();
    syncAllMusic();
    startMusicLoop();
  };
  a.onpause = () => syncAllMusic();
  a.onended = () => {
    // Wie in der App: am Ende wieder am Anfang, bereit zum nächsten Mal.
    a.currentTime = 0;
    syncAllMusic();
  };
  a.onloadedmetadata = () => {
    now.ms = musicLength(m, a);
    syncAllMusic();
  };
  a.onprogress = () => paintMusicProgress();
  a.onerror = () => {
    if (musicNow !== now) return;
    const unsupported = a.error?.code === MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED || a.error?.code === MediaError.MEDIA_ERR_DECODE;
    toast(unsupported ? t('music_unsupported') : t('music_failed'));
    stopMusic();
  };
  return a;
}

async function toggleMusic(m) {
  try {
    if (musicNow?.id === m.id && musicNow.loading) return;
    const a = await musicAudio(m);
    if (a.paused) await a.play();
    else a.pause();
  } catch (e) {
    // Abgelöst (anderes Stück) bzw. nicht abspielbar – Letzteres meldet onerror.
    if (e?.name === 'AbortError' || e?.name === 'NotSupportedError') return;
    toast(t('music_failed_detail', { error: errorText(e) }));
    if (musicNow?.id === m.id && !musicNow.el) stopMusic();
  }
}

/** Anhalten – für Sprachnachrichten und Videos, die zu spielen beginnen (app.js, video.js). */
function pauseMusic() {
  if (musicNow?.el && !musicNow.el.paused) musicNow.el.pause();
}

function stopMusic() {
  const now = musicNow;
  musicNow = null;
  if (now?.el) {
    now.el.onpause = null;
    now.el.pause();
    now.el.removeAttribute('src');
    now.el.load();
  }
  syncAllMusic();
}

async function seekMusic(m, p) {
  try {
    const a = await musicAudio(m);
    const apply = () => {
      const total = musicLength(m, a) / 1000;
      if (total > 0) a.currentTime = Math.min(total, Math.max(0, p * total));
      paintMusicProgress();
    };
    if (a.readyState >= 1) apply();
    else a.addEventListener('loadedmetadata', apply, { once: true });
    if (a.paused) await a.play();
  } catch (e) {
    if (e?.name !== 'AbortError' && e?.name !== 'NotSupportedError') toast(t('music_failed_detail', { error: errorText(e) }));
  }
}

function cycleMusicSpeed() {
  musicSpeed = VOICE_SPEEDS[(VOICE_SPEEDS.indexOf(currentMusicSpeed()) + 1) % VOICE_SPEEDS.length];
  if (musicNow?.el) musicNow.el.playbackRate = musicSpeed;
  try {
    localStorage.setItem(MUSIC_SPEED_STORE, String(musicSpeed));
  } catch {
    // nur für diese Sitzung
  }
  syncAllMusic();
}

/** Klicken springt, Ziehen zeigt die Stelle sofort und spult beim Loslassen; Pfeiltasten ±5 s, Leertaste spielt. */
function wireMusicSeek(seek, m) {
  const fraction = (e) => {
    const r = seek.getBoundingClientRect();
    return Math.min(1, Math.max(0, (e.clientX - r.left) / (r.width || 1)));
  };
  seek.addEventListener('pointerdown', (e) => {
    if (e.button !== 0) return;
    e.preventDefault();
    e.stopPropagation();
    const el = seek.closest('.music');
    seek.setPointerCapture(e.pointerId);
    el.classList.add('dragging');
    setMusicProgress(el, fraction(e));
    const move = (ev) => setMusicProgress(el, fraction(ev));
    const end = (ev) => {
      seek.removeEventListener('pointermove', move);
      seek.removeEventListener('pointerup', end);
      seek.removeEventListener('pointercancel', end);
      el.classList.remove('dragging');
      if (ev.type === 'pointerup') seekMusic(m, fraction(ev));
      else syncMusicEl(el);
    };
    seek.addEventListener('pointermove', move);
    seek.addEventListener('pointerup', end);
    seek.addEventListener('pointercancel', end);
  });
  seek.addEventListener('click', (e) => e.stopPropagation());
  seek.addEventListener('keydown', (e) => {
    if (e.key === ' ' || e.key === 'Enter') {
      e.preventDefault();
      toggleMusic(m);
    } else if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
      e.preventDefault();
      const a = musicNow?.id === m.id ? musicNow.el : null;
      const total = musicLength(m, a) / 1000;
      const now = a ? a.currentTime : 0;
      if (total > 0) seekMusic(m, Math.min(1, Math.max(0, (now + (e.key === 'ArrowLeft' ? -5 : 5)) / total)));
    }
  });
}

function setMusicProgress(el, p) {
  el.style.setProperty('--p', p.toFixed(4));
  el.querySelector('.mu-seek')?.setAttribute('aria-valuenow', String(Math.round(p * 100)));
}

/** Wie weit der Spieler die Datei schon hat (0…1) – heller Teil der Leiste. */
function bufferedShare(a, total) {
  if (!a || !(total > 0) || !a.buffered?.length) return 0;
  return Math.min(1, a.buffered.end(a.buffered.length - 1) / total);
}

/** Zustand eines Elements: aktiv, spielt, lädt, Fortschritt, Zeit, Geschwindigkeit. */
function syncMusicEl(el) {
  const now = musicNow;
  const active = !!now && now.id === el.dataset.musicId;
  const a = active ? now.el : null;
  const playing = !!a && !a.paused;
  el.classList.toggle('active', active);
  el.classList.toggle('playing', playing);
  el.classList.toggle('loading', active && !!now.loading);
  const btn = el.querySelector('.play');
  btn.replaceChildren(icon(playing ? 'pause' : 'play'));
  btn.title = t(playing ? 'pause' : 'play');
  el.querySelector('.speed').textContent = speedLabel(currentMusicSpeed());
  if (el.classList.contains('dragging')) return;
  const total = active ? musicLength(now.m, a) / 1000 : 0;
  setMusicProgress(el, a && total > 0 ? Math.min(1, a.currentTime / total) : 0);
  el.style.setProperty('--b', bufferedShare(a, total).toFixed(4));
  const length = active ? total * 1000 : Number(el.dataset.ms);
  el.querySelector('.dur').textContent = a && (playing || a.currentTime > 0) ? MI.progress(a.currentTime * 1000, length) : length > 0 ? MI.duration(length) : '';
}

function syncAllMusic() {
  for (const el of document.querySelectorAll('.music[data-music-id]')) syncMusicEl(el);
}

/** Fortschritt je Bild (timeupdate kommt nur etwa viermal je Sekunde). */
function paintMusicProgress() {
  const now = musicNow;
  if (!now?.el) return;
  const a = now.el;
  const total = musicLength(now.m, a) / 1000;
  for (const el of document.querySelectorAll(`.music[data-music-id="${CSS.escape(now.id)}"]`)) {
    if (el.classList.contains('dragging')) continue;
    setMusicProgress(el, total > 0 ? Math.min(1, a.currentTime / total) : 0);
    el.style.setProperty('--b', bufferedShare(a, total).toFixed(4));
    el.querySelector('.dur').textContent = MI.progress(a.currentTime * 1000, total * 1000);
  }
}

function startMusicLoop() {
  if (musicFrame) return;
  const step = () => {
    musicFrame = 0;
    paintMusicProgress();
    if (musicNow?.el && !musicNow.el.paused) musicFrame = requestAnimationFrame(step);
  };
  musicFrame = requestAnimationFrame(step);
}
