'use strict';
/* global api, S, h, icon, t, duration, loadMedia, lazyImage, setImageSource, phoneProgress, fetchToPhone, pauseVideos, pauseMusic,
   senderEl, reactionsEl, noteHeadEl, broadcastMark, statusTick, fmtTime, MeshVideoNoteState, MeshVideoState */

/*
 * Videonotizen im Chat wie in der App: ein großer Kreis ohne Blase, mit dünnem Rand in der Blasenfarbe, unten mittig die
 * Dauer, darunter rechts Uhrzeit und Haken. Die am weitesten sichtbare läuft stumm in Schleife (nie beim Scrollen, nie im
 * Hintergrund); ein Klick macht sie etwas größer, spielt sie mit Ton von vorn und lässt einen Ring außen herum laufen –
 * erneut geklickt hält sie an, am Ende ist sie wieder klein und stumm. Hat das Handy die Datei noch nicht, holt ein Klick
 * sie dorthin (mit Fortschritt wie bei Videos).
 *
 * Es gibt nur ein <video> für alle: Es hängt in der Notiz, die gerade läuft. Neu gezeichnete Zeilen bekommen über
 * noteBox() den laufenden Kreis zurück (wie videoBox() in video.js). Mit Ton gilt es als Tonquelle: Videos mit Ton,
 * Sprachnachrichten und Musik halten an – und umgekehrt (pauseVideos() hält auch die Videonotiz an).
 */

const VNS = MeshVideoNoteState;
/** Umfang des Rings (r = 48 im viewBox 100). */
const NOTE_RING_C = 2 * Math.PI * 48;
/** So lange nach dem letzten Scrollen bleibt die stumme angehalten. */
const NOTE_SCROLL_MS = 220;

/** player: das eine <video>; shares: sichtbare Notizen (id → { box, share }); failed: ließen sich nicht abspielen. */
const VN = { player: null, observer: null, root: null, shares: new Map(), failed: new Set(), want: null, scrolling: false, scrollTimer: 0, frame: 0 };

/** Videonotiz als Zeile: Absender (Gruppen), Weitergeleitet bzw. Zitat, Kreis, Uhrzeit und Haken, Reaktionen. */
function videoNoteEl(m, showSender) {
  const col = h('div', { class: 'note-col' });
  if (showSender) col.append(senderEl(m));
  const head = noteHeadEl(m);
  if (head) col.append(head);
  col.append(noteBox(m));
  const star = m.starred ? h('span', { class: 'star', title: t('starred') }, icon('star')) : null;
  col.append(h('div', { class: 'note-meta-row' }, h('span', { class: 'emoji-meta' }, star, broadcastMark(m), fmtTime.format(m.time), m.outgoing ? statusTick(m) : null)));
  const reactions = reactionsEl(m);
  if (reactions) col.append(reactions);
  return col;
}

/** Der Kreis: der, in dem gerade gespielt wird, oder ein neuer mit Vorschaubild. */
function noteBox(m) {
  const p = VN.player;
  if (p && p.id === m.id && p.wrap) {
    p.m = m;
    observeNote(p.wrap);
    syncNote(p.wrap, m);
    return p.wrap;
  }
  const img = h('img', { class: 'vnote-thumb', alt: '' });
  const ring = noteRing();
  const wrap = h(
    'div',
    { class: 'vnote-wrap', 'data-vnote': m.id, role: 'button', tabindex: '0' },
    h('div', { class: 'vnote' }, img, h('span', { class: 'vnote-badge' }), h('span', { class: 'vnote-time' })),
    ring,
  );
  wrap.addEventListener('click', (e) => {
    e.stopPropagation();
    tapNote(wrap);
  });
  wrap.addEventListener('keydown', (e) => {
    if (e.key !== 'Enter' && e.key !== ' ') return;
    e.preventDefault();
    tapNote(wrap);
  });
  if (m.file?.thumb) lazyImage(wrap, `${m.id}#thumb`, () => loadMedia(`${m.id}#thumb`, { message: m.id, thumb: true }, { urgent: false }), (url) => setImageSource(img, url));
  wrap._m = m;
  syncNote(wrap, m);
  observeNote(wrap);
  return wrap;
}

function noteRing() {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 100 100');
  svg.setAttribute('class', 'vnote-ring');
  svg.setAttribute('aria-hidden', 'true');
  for (const name of ['track', 'arc']) {
    const c = document.createElementNS(ns, 'circle');
    c.setAttribute('cx', '50');
    c.setAttribute('cy', '50');
    c.setAttribute('r', '48');
    c.setAttribute('class', name);
    c.style.strokeDasharray = String(NOTE_RING_C);
    svg.append(c);
  }
  return svg;
}

/** Zustand → Klassen, Symbol in der Mitte, Zeit unten und Beschriftung. */
function syncNote(wrap, m = wrap._m) {
  wrap._m = m;
  const f = m.file || {};
  const p = VN.player?.wrap === wrap ? VN.player : null;
  const playing = !!p && !p.video.paused && !p.video.ended;
  const loud = !!p && p.loud;
  wrap.classList.toggle('ready', !!f.complete);
  wrap.classList.toggle('playing', playing);
  wrap.classList.toggle('loud', loud);
  wrap.classList.toggle('muted-play', playing && !loud);
  const pct = Math.round(phoneProgress(f) * 100);
  const badge = wrap.querySelector('.vnote-badge');
  // Mitte: noch nicht auf dem Handy → laden bzw. Prozent; mit Ton angehalten → Play; sonst nichts (sie läuft von selbst).
  const mode = !f.complete ? (f.wanted ? `pct:${pct}` : 'download') : loud && !playing ? 'play' : '';
  if (badge._mode !== mode) {
    badge._mode = mode;
    badge.replaceChildren(...(mode.startsWith('pct:') ? [h('span', { class: 'pct' }, `${pct}%`)] : mode ? [icon(mode)] : []));
  }
  badge.hidden = !mode;
  paintNoteTime(wrap, m);
  const label = `${t('video_note')}, ${duration(f.ms || 0)}`;
  wrap.setAttribute('aria-label', label);
  wrap.title = !f.complete ? (f.wanted ? t('phone_loading', { pct }) : t('video_load_play')) : loud && playing ? t('video_note_pause') : t('video_note_play');
}

/** Unten mittig: stumm die Länge (mit Symbol), mit Ton die Stelle; der Ring folgt der Stelle. */
function paintNoteTime(wrap, m = wrap._m) {
  const p = VN.player?.wrap === wrap ? VN.player : null;
  const f = m.file || {};
  const total = MeshVideoState.lengthOf(p?.video.duration, f.ms);
  const at = p?.loud ? p.video.currentTime || 0 : total;
  const time = wrap.querySelector('.vnote-time');
  const text = MeshVideoState.clock(at, total);
  const muted = !!p && !p.loud && !p.video.paused;
  if (time._text !== text || time._muted !== muted) {
    time._text = text;
    time._muted = muted;
    time.replaceChildren(...(muted ? [icon('muted'), h('span', { title: t('video_note_muted') }, text)] : [h('span', {}, text)]));
  }
  const arc = wrap.querySelector('.vnote-ring .arc');
  if (arc) arc.style.strokeDashoffset = String(MeshVideoState.ringOffset(p?.loud ? VNS.progress(p.video.currentTime, total) : 0, NOTE_RING_C));
}

// ------------------------------------------------------------------ Abspielen

function notePlayer() {
  if (VN.player) return VN.player;
  const video = h('video', { class: 'vnote-video', playsinline: true, preload: 'auto', disablepictureinpicture: true, disableremoteplayback: true });
  video.muted = true;
  const p = { video, id: null, m: null, wrap: null, loud: false };
  const sync = () => {
    if (p.wrap) syncNote(p.wrap);
  };
  video.addEventListener('playing', () => {
    p.wrap?.classList.add('has-frame');
    sync();
    startNoteLoop();
  });
  video.addEventListener('pause', sync);
  video.addEventListener('loadeddata', () => p.wrap?.classList.add('has-frame'));
  video.addEventListener('ended', () => onNoteEnded(p));
  video.addEventListener('error', () => {
    if (!p.id || !video.getAttribute('src')) return;
    VN.failed.add(p.id);
    detachNote();
  });
  VN.player = p;
  return p;
}

/** Notiz m im Kreis wrap abspielen – stumm in Schleife bzw. mit Ton von vorn (loud). */
async function attachNote(m, wrap, loud) {
  const p = notePlayer();
  if (loud) {
    // Nie zwei Tonquellen zugleich (hält auch eine andere Videonotiz mit Ton an).
    pauseVideos();
    if (S.audio && !S.audio.el.paused) S.audio.el.pause();
    pauseMusic();
  }
  if (p.id !== m.id) {
    detachNote();
    p.id = m.id;
    p.m = m;
    p.wrap = wrap;
    wrap.querySelector('.vnote').append(p.video);
    setNoteLoud(p, loud);
    let r;
    try {
      r = await api.mediaStream({ message: m.id }, m.file?.name || 'video.mp4');
    } catch {
      if (p.id === m.id) {
        VN.failed.add(m.id);
        detachNote();
      }
      return;
    }
    // Inzwischen eine andere gewählt (oder weggescrollt).
    if (p.id !== m.id) return;
    p.video.src = r.url;
  } else if (p.wrap !== wrap) {
    p.wrap = wrap;
    wrap.querySelector('.vnote').append(p.video);
  }
  setNoteLoud(p, loud);
  if (loud) p.video.currentTime = 0;
  p.video.play()?.catch(() => {});
  syncNote(wrap, m);
}

function setNoteLoud(p, loud) {
  p.loud = loud;
  p.video.muted = !loud;
  p.video.loop = !loud;
  if (p.wrap) syncNote(p.wrap);
}

/** Video aus dem Kreis nehmen; der Kreis zeigt wieder das Vorschaubild. */
function detachNote() {
  const p = VN.player;
  if (!p || !p.id) return;
  const wrap = p.wrap;
  p.video.pause();
  p.video.removeAttribute('src');
  p.video.load();
  p.video.remove();
  p.id = null;
  p.m = null;
  p.wrap = null;
  p.loud = false;
  if (wrap) {
    wrap.classList.remove('has-frame');
    syncNote(wrap);
  }
}

/** Klick: noch nicht auf dem Handy → dorthin holen; läuft sie mit Ton → anhalten bzw. weiter; sonst mit Ton von vorn. */
function tapNote(wrap) {
  const m = wrap._m;
  const f = m.file || {};
  if (!f.complete) {
    if (!f.wanted) fetchToPhone(m);
    return;
  }
  const p = VN.player;
  if (p && p.id === m.id && p.loud) {
    if (p.video.paused || p.video.ended) {
      pauseVideos();
      if (p.video.ended) p.video.currentTime = 0;
      p.video.play()?.catch(() => {});
    } else {
      p.video.pause();
    }
    return;
  }
  VN.failed.delete(m.id);
  attachNote(m, wrap, true);
}

/** Mit Ton zu Ende: wieder klein und stumm – in Schleife, wenn sie die gewählte ist, sonst angehalten. */
function onNoteEnded(p) {
  if (!p.loud) return;
  setNoteLoud(p, false);
  if (VN.want === p.id) {
    p.video.currentTime = 0;
    p.video.play()?.catch(() => {});
  } else {
    p.video.pause();
  }
}

/** Andere Tonquelle beginnt (pauseVideos in video.js): eine Videonotiz mit Ton hält an. */
function pauseLoudNote() {
  const p = VN.player;
  if (p?.loud && !p.video.paused) p.video.pause();
}

function startNoteLoop() {
  if (VN.frame) return;
  const step = () => {
    VN.frame = 0;
    const p = VN.player;
    if (!p?.wrap || p.video.paused) return;
    paintNoteTime(p.wrap);
    VN.frame = requestAnimationFrame(step);
  };
  VN.frame = requestAnimationFrame(step);
}

// ------------------------------------------------------------------ Sichtbarkeit

/** Beobachter für den Gesprächsbereich – neu, wenn der Bereich neu gebaut wurde; dort auch die Größe der Kreise. */
function observeNote(wrap) {
  const root = document.getElementById('messages');
  if (!root) return;
  if (VN.root !== root) {
    VN.observer?.disconnect();
    VN.root = root;
    VN.shares.clear();
    VN.observer = new IntersectionObserver(onNoteVisibility, { root, threshold: Array.from({ length: 21 }, (_, i) => i / 20) });
    root.addEventListener('scroll', onNoteScroll, { passive: true });
    sizeNotes();
  }
  VN.observer.observe(wrap);
}

function sizeNotes() {
  const root = VN.root;
  if (root) root.style.setProperty('--vnote-d', `${VNS.diameter(root.clientWidth, root.clientHeight)}px`);
}

function onNoteVisibility(entries) {
  for (const e of entries) {
    const id = e.target.dataset.vnote;
    const share = e.isIntersecting ? VNS.share(e.intersectionRect.height, e.boundingClientRect.height, e.rootBounds?.height || 0) : 0;
    if (share > 0) VN.shares.set(id, { wrap: e.target, share });
    else if (VN.shares.get(id)?.wrap === e.target) VN.shares.delete(id);
  }
  decideNotes();
}

/** Beim Scrollen hält die stumme an und läuft danach (bzw. eine andere) weiter. */
function onNoteScroll() {
  VN.scrolling = true;
  clearTimeout(VN.scrollTimer);
  VN.scrollTimer = setTimeout(() => {
    VN.scrolling = false;
    decideNotes();
  }, NOTE_SCROLL_MS);
  decideNotes();
}

/** Welche läuft: angetippte weiter, solange sie zu sehen ist; sonst die am weitesten sichtbare, fertig auf dem Handy. */
function decideNotes() {
  const seen = [...VN.shares.entries()].filter(([, v]) => v.wrap.isConnected).map(([id, v]) => ({ id, share: v.share, wrap: v.wrap }));
  const playable = seen.filter((s) => s.wrap._m?.file?.complete && !VN.failed.has(s.id));
  const want = VN.scrolling || document.hidden ? null : VNS.pick(playable);
  VN.want = want;
  const p = VN.player;
  if (p?.id && p.loud) {
    const s = seen.find((x) => x.id === p.id);
    if (s && VNS.keeps(s.share) && !document.hidden) return;
    // Weggescrollt bzw. Fenster verdeckt: Ton aus, wieder klein.
    setNoteLoud(p, false);
  }
  if (!want) {
    if (p?.id) {
      if (seen.some((x) => x.id === p.id)) p.video.pause();
      else detachNote();
    }
    return;
  }
  if (p?.id === want) {
    if (p.video.paused) p.video.play()?.catch(() => {});
    return;
  }
  const target = seen.find((x) => x.id === want);
  if (target) attachNote(target.wrap._m, target.wrap, false);
}

/** Nach dem Neuzeichnen: Kreise, die nicht mehr da sind (anderer Chat, gelöscht), loslassen. */
function sweepVideoNotes() {
  for (const [id, v] of [...VN.shares.entries()]) if (!v.wrap.isConnected) VN.shares.delete(id);
  const p = VN.player;
  if (p?.wrap && !p.wrap.isConnected) detachNote();
}

document.addEventListener('visibilitychange', () => decideNotes());
window.addEventListener('resize', () => sizeNotes());
