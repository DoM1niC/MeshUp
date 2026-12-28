'use strict';
/* global h, icon, t, duration, MeshI18n */

/*
 * Videos vor dem Senden bzw. Posten (sendview.js): ein eigener Player statt der Steuerleiste des Browsers – im Stil der
 * Videos im Chat (video.js): Play in der Mitte, unten Play/Pause, Zeit, Leiste zum Spulen und Ton – und der Editor zum
 * Zuschneiden wie in der App: Filmstreifen mit zwei Griffen (Anfang, Ende), Abspielkopf, die Auswahl läuft in Schleife.
 * Für einen Status höchstens maxMs (90 s ab Stufe 19, wie in der App); geschnitten wird auf dem Handy beim Umrechnen
 * (trimStartMs, trimEndMs – Stufe 19).
 */

/** Kleinste Auswahl beim Zuschneiden. */
const TRIM_MIN_MS = 1000;
/** Bilder im Filmstreifen. */
const STRIP_FRAMES = 10;
/** Balken der Wellenform eines Lieds. */
const WAVE_BARS = 96;

/** Länge kurz wie im Chat: 0:07, 1:30. */
function clipTime(ms) {
  return duration(Math.max(0, Math.round(ms)));
}

/** Im Editor genauer, auf Zehntel: 0:11,5 (Dezimalzeichen der Sprache). */
function trimTime(ms) {
  const tenths = Math.max(0, Math.round(ms / 100));
  const s = Math.floor(tenths / 10);
  const d = tenths % 10;
  const sep = (1.5).toLocaleString(MeshI18n.locale).charAt(1);
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}${d ? `${sep}${d}` : ''}`;
}

/**
 * Player für eine lokale Datei. range: {startMs, endMs} – nur dieser Abschnitt (Leiste und Zeit beziehen sich auf ihn,
 * am Ende geht es an den Anfang zurück). Die Größe rechnet er selbst aus (fit) – sonst ragt ein großes Video aus der Fläche.
 */
function localPlayer(url, { range = null, bar = true, loop = false } = {}) {
  const video = h('video', { src: url, playsinline: true, preload: 'metadata' });
  const done = h('i', { class: 'lp-done' });
  const knob = h('span', { class: 'lp-knob' });
  const seek = h('div', { class: 'lp-seek', role: 'slider', tabindex: '0', 'aria-label': t('video_seek'), 'aria-valuemin': '0', 'aria-valuemax': '100' }, h('div', { class: 'lp-track' }, done), knob);
  const time = h('span', { class: 'lp-time' }, '0:00');
  const playBtn = h('button', { class: 'lp-btn', type: 'button' });
  const muteBtn = h('button', { class: 'lp-btn', type: 'button' });
  const center = h('button', { class: 'lp-center', type: 'button', title: t('video_play'), 'aria-label': t('video_play') }, icon('play'));
  const barEl = bar ? h('div', { class: 'lp-bar' }, playBtn, time, seek, muteBtn) : null;
  const frame = h('div', { class: 'lp-frame' }, video, center, barEl);
  const el = h('div', { class: 'lp' }, frame);
  let r = range;

  const start = () => (r?.startMs || 0) / 1000;
  const end = () => (r?.endMs != null ? Math.min(r.endMs / 1000, video.duration || Infinity) : video.duration || 0);
  const span = () => Math.max(0.001, end() - start());

  function paint() {
    const p = Math.min(1, Math.max(0, (video.currentTime - start()) / span()));
    done.style.width = `${p * 100}%`;
    knob.style.left = `${p * 100}%`;
    seek.setAttribute('aria-valuenow', String(Math.round(p * 100)));
    time.textContent = `${clipTime((video.currentTime - start()) * 1000)} / ${clipTime(span() * 1000)}`;
    const playing = !video.paused && !video.ended;
    playBtn.replaceChildren(icon(playing ? 'pause' : 'play'));
    playBtn.title = t(playing ? 'pause' : 'video_play');
    playBtn.setAttribute('aria-label', playBtn.title);
    center.hidden = playing;
    muteBtn.replaceChildren(icon(video.muted ? 'muted' : 'volume'));
    muteBtn.title = t(video.muted ? 'video_unmute' : 'video_mute');
    muteBtn.setAttribute('aria-label', muteBtn.title);
    frame.classList.toggle('playing', playing);
  }

  function toggle() {
    if (video.paused || video.ended) {
      if (video.currentTime < start() || video.currentTime >= end() - 0.05) video.currentTime = start();
      video.play().catch(() => {});
    } else {
      video.pause();
    }
  }

  // Am Ende der Auswahl: zurück an den Anfang – in Schleife (Editor) bzw. angehalten (Vorschau).
  video.addEventListener('timeupdate', () => {
    if (r && video.currentTime >= end() - 0.03) {
      video.currentTime = start();
      if (!loop) video.pause();
    }
    paint();
  });
  video.addEventListener('ended', () => {
    video.currentTime = start();
    if (loop) video.play().catch(() => {});
    paint();
  });
  for (const ev of ['play', 'pause', 'volumechange', 'loadedmetadata', 'seeked']) video.addEventListener(ev, paint);
  video.addEventListener('loadedmetadata', () => {
    if (r) video.currentTime = start();
    fit();
  });
  center.onclick = (e) => {
    e.stopPropagation();
    toggle();
  };
  video.onclick = () => toggle();
  playBtn.onclick = () => toggle();
  muteBtn.onclick = () => {
    video.muted = !video.muted;
  };

  // Spulen: Klicken oder Ziehen auf der Leiste, Pfeiltasten je 5 s.
  const seekTo = (clientX) => {
    const b = seek.getBoundingClientRect();
    const p = Math.min(1, Math.max(0, (clientX - b.left) / b.width));
    video.currentTime = start() + p * span();
    paint();
  };
  seek.addEventListener('pointerdown', (e) => {
    seek.setPointerCapture(e.pointerId);
    seekTo(e.clientX);
    const move = (ev) => seekTo(ev.clientX);
    const up = () => {
      seek.removeEventListener('pointermove', move);
      seek.removeEventListener('pointerup', up);
    };
    seek.addEventListener('pointermove', move);
    seek.addEventListener('pointerup', up);
  });
  seek.addEventListener('keydown', (e) => {
    if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return;
    e.preventDefault();
    video.currentTime = Math.min(end(), Math.max(start(), video.currentTime + (e.key === 'ArrowLeft' ? -5 : 5)));
  });

  /** Größe nach dem Seitenverhältnis in die Fläche einpassen. */
  function fit() {
    const w = video.videoWidth;
    const hh = video.videoHeight;
    if (!w || !hh || !el.clientWidth || !el.clientHeight) return;
    const scale = Math.min(el.clientWidth / w, el.clientHeight / hh);
    frame.style.width = `${Math.floor(w * scale)}px`;
    frame.style.height = `${Math.floor(hh * scale)}px`;
  }
  const resize = new ResizeObserver(() => fit());
  resize.observe(el);
  paint();

  return {
    el,
    video,
    /** Anderer Abschnitt (Editor): Leiste und Schleife beziehen sich darauf. */
    setRange(next) {
      r = next;
      if (video.currentTime < start() || video.currentTime > end()) video.currentTime = start();
      paint();
    },
    destroy() {
      resize.disconnect();
      video.pause();
      video.removeAttribute('src');
      video.load();
    },
  };
}

/**
 * Editor zum Zuschneiden in host: oben der Player (Auswahl in Schleife), darunter der Filmstreifen mit den Griffen.
 * start: bisherige Auswahl {startMs, endMs} oder null; maxMs: höchstens so lang (Status), sonst null. onChange(info) bei
 * jeder Änderung (für die Anzeige im Kopf). sound: ein Lied statt eines Videos (Musik im Status, storypickers.js) – {view: Cover
 * und Titel statt des Bilds, waves: Promise der Wellenform statt des Filmstreifens, initialMs: Länge der ersten Auswahl}.
 */
function trimEditor(host, url, { start = null, maxMs = null, onChange = () => {}, sound = null } = {}) {
  const player = localPlayer(url, { loop: true });
  const canvas = h('canvas', { class: 'trim-frames' });
  const shadeL = h('div', { class: 'trim-shade left' });
  const shadeR = h('div', { class: 'trim-shade right' });
  const handleL = h('div', { class: 'trim-handle start', role: 'slider', tabindex: '0', 'aria-label': t('trim_start') }, h('i'));
  const handleR = h('div', { class: 'trim-handle end', role: 'slider', tabindex: '0', 'aria-label': t('trim_end') }, h('i'));
  const sel = h('div', { class: 'trim-sel' });
  const head = h('div', { class: 'trim-playhead' });
  const strip = h('div', { class: 'trim-strip' }, canvas, shadeL, shadeR, sel, head, handleL, handleR);
  const info = h('div', { class: 'trim-info' });
  host.replaceChildren(h('div', { class: `trim-editor${sound ? ' sound' : ''}` }, h('div', { class: 'trim-view' }, sound ? sound.view : player.el), strip, info));
  const video = player.video;
  let total = 0;
  let range = null;

  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));

  function setRange(next, keepEnd = false) {
    let { startMs, endMs } = next;
    startMs = clamp(startMs, 0, total - TRIM_MIN_MS);
    endMs = clamp(endMs, startMs + TRIM_MIN_MS, total);
    if (maxMs && endMs - startMs > maxMs) {
      if (keepEnd) startMs = endMs - maxMs;
      else endMs = startMs + maxMs;
    }
    range = { startMs: Math.round(startMs), endMs: Math.round(endMs) };
    player.setRange(range);
    paint();
  }

  function paint() {
    if (!total || !range) return;
    const l = (range.startMs / total) * 100;
    const r = (range.endMs / total) * 100;
    shadeL.style.width = `${l}%`;
    shadeR.style.width = `${100 - r}%`;
    sel.style.left = `${l}%`;
    sel.style.width = `${r - l}%`;
    handleL.style.left = `${l}%`;
    handleR.style.left = `${r}%`;
    handleL.setAttribute('aria-valuetext', trimTime(range.startMs));
    handleR.setAttribute('aria-valuetext', trimTime(range.endMs));
    const len = range.endMs - range.startMs;
    const whole = range.startMs <= 0 && range.endMs >= total;
    info.textContent = `${trimTime(range.startMs)} – ${trimTime(range.endMs)} · ${trimTime(len)}${maxMs && total > maxMs ? ` · ${t('trim_max', { time: clipTime(maxMs) })}` : ''}`;
    info.classList.toggle('at-max', !!maxMs && len >= maxMs - 50);
    onChange({ range: whole ? null : { ...range }, total });
    if (sound) waves();
  }

  // Abspielkopf mit der Zeit des Videos.
  const tickHead = () => {
    if (total) head.style.left = `${((video.currentTime * 1000) / total) * 100}%`;
    if (!video.paused) requestAnimationFrame(tickHead);
  };
  video.addEventListener('play', tickHead);
  video.addEventListener('seeked', tickHead);

  // Ziehen: Griffe ändern Anfang bzw. Ende, die Auswahl selbst verschiebt das Fenster, ein Klick daneben setzt den Kopf.
  let drag = null;
  strip.addEventListener('pointerdown', (e) => {
    if (!total || !range) return;
    const b = strip.getBoundingClientRect();
    const at = ((e.clientX - b.left) / b.width) * total;
    let kind = e.target.closest('.trim-handle')?.classList.contains('start') ? 'start' : e.target.closest('.trim-handle')?.classList.contains('end') ? 'end' : null;
    if (!kind && at > range.startMs && at < range.endMs) kind = 'move';
    if (!kind) {
      video.currentTime = clamp(at, range.startMs, range.endMs) / 1000;
      return;
    }
    e.preventDefault();
    strip.setPointerCapture(e.pointerId);
    video.pause();
    drag = { kind, x: e.clientX, width: b.width, from: { ...range } };
  });
  strip.addEventListener('pointermove', (e) => {
    if (!drag) return;
    const d = ((e.clientX - drag.x) / drag.width) * total;
    const f = drag.from;
    if (drag.kind === 'start') setRange({ startMs: f.startMs + d, endMs: f.endMs }, true);
    else if (drag.kind === 'end') setRange({ startMs: f.startMs, endMs: f.endMs + d });
    else {
      const len = f.endMs - f.startMs;
      const s = clamp(f.startMs + d, 0, total - len);
      setRange({ startMs: s, endMs: s + len });
    }
    // Beim Ziehen zeigt das Bild die Stelle des gezogenen Griffs.
    video.currentTime = (drag.kind === 'end' ? range.endMs - 50 : range.startMs) / 1000;
  });
  const stop = () => {
    if (!drag) return;
    drag = null;
    video.currentTime = range.startMs / 1000;
    // Ein Lied hört man sich an: nach dem Ziehen gleich ab dem neuen Anfang.
    if (sound) video.play().catch(() => {});
  };
  strip.addEventListener('pointerup', stop);
  strip.addEventListener('pointercancel', stop);
  // Tastatur an den Griffen: ←/→ je 0,5 s (mit Umschalt 5 s).
  for (const [handle, which] of [[handleL, 'start'], [handleR, 'end']]) {
    handle.addEventListener('keydown', (e) => {
      if (!range || (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight')) return;
      e.preventDefault();
      const d = (e.key === 'ArrowLeft' ? -1 : 1) * (e.shiftKey ? 5000 : 500);
      if (which === 'start') setRange({ startMs: range.startMs + d, endMs: range.endMs }, true);
      else setRange({ startMs: range.startMs, endMs: range.endMs + d });
    });
  }

  /** Filmstreifen: STRIP_FRAMES Bilder aus einer zweiten Kopie des Videos (die Vorschau bleibt, wo sie ist). */
  async function frames() {
    const probe = h('video', { src: url, muted: true, preload: 'auto', playsinline: true });
    await new Promise((resolve, reject) => {
      probe.addEventListener('loadeddata', resolve, { once: true });
      probe.addEventListener('error', reject, { once: true });
    });
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    const w = strip.clientWidth;
    const hh = strip.clientHeight;
    canvas.width = Math.round(w * dpr);
    canvas.height = Math.round(hh * dpr);
    const g = canvas.getContext('2d');
    const cell = canvas.width / STRIP_FRAMES;
    for (let i = 0; i < STRIP_FRAMES && host.isConnected; i++) {
      probe.currentTime = ((i + 0.5) / STRIP_FRAMES) * probe.duration;
      await new Promise((resolve) => probe.addEventListener('seeked', resolve, { once: true }));
      // Ausschnitt mittig wie object-fit: cover.
      const vw = probe.videoWidth;
      const vh = probe.videoHeight;
      const s = Math.max(cell / vw, canvas.height / vh);
      const sw = cell / s;
      const sh = canvas.height / s;
      g.drawImage(probe, (vw - sw) / 2, (vh - sh) / 2, sw, sh, i * cell, 0, cell, canvas.height);
    }
    probe.removeAttribute('src');
    probe.load();
  }

  /** Wellenform eines Lieds: je Balken eine Höhe 0…1, der gewählte Ausschnitt weiß; ohne Werte flach (WaveformView in der App). */
  let heights = null;
  function waves() {
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    const w = Math.round(strip.clientWidth * dpr);
    const hh = Math.round(strip.clientHeight * dpr);
    if (!w || !hh) return;
    canvas.width = w;
    canvas.height = hh;
    const g = canvas.getContext('2d');
    const cell = w / WAVE_BARS;
    for (let i = 0; i < WAVE_BARS; i++) {
      const at = ((i + 0.5) / WAVE_BARS) * total;
      const size = Math.max(dpr * 2, hh * 0.86 * (heights ? heights[i] : 0.35));
      g.fillStyle = range && at >= range.startMs && at <= range.endMs ? '#fff' : 'rgba(255, 255, 255, 0.55)';
      g.beginPath();
      g.roundRect(i * cell + cell * 0.19, (hh - size) / 2, cell * 0.62, size, cell * 0.31);
      g.fill();
    }
  }
  sound?.waves?.then((list) => {
    heights = list;
    if (host.isConnected) waves();
  });

  video.addEventListener(
    'loadedmetadata',
    () => {
      total = Math.round(video.duration * 1000);
      // Bisherige Auswahl, sonst alles – beim Status höchstens maxMs ab dem Anfang (wie in der App).
      setRange(start || { startMs: 0, endMs: Math.min(total, maxMs || total, sound?.initialMs || total) });
      if (sound) video.play().catch(() => {});
      else frames().catch(() => {});
    },
    { once: true },
  );

  return {
    get range() {
      return range && !(range.startMs <= 0 && range.endMs >= total) ? { ...range } : null;
    },
    /** Die Auswahl, auch wenn sie das Ganze umfasst (Musik); null, solange die Länge noch nicht bekannt ist. */
    get selection() {
      return range && { ...range };
    },
    player,
    destroy() {
      player.destroy();
    },
  };
}
