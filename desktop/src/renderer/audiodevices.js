'use strict';

/*
 * Audiogeräte dieses Computers bzw. Browsers (Einstellungen → Audio): welches Mikrofon aufnimmt und worüber MeshUp
 * spielt. Gilt für alles mit Ton – Sprachnachrichten (aufnehmen und abspielen), Anrufe samt Ruftönen, Videos,
 * Videonotizen, Musik und Status.
 *
 * Gemerkt wird je Richtung die deviceId und der Name: Chromium vergibt die ID je Ursprung fest, nach dem Löschen der
 * Website-Daten aber neu – dann findet der Name das Gerät wieder. Ist das gewählte Gerät gerade nicht da (Headset
 * ab), nimmt MeshUp das Standardgerät des Systems und kehrt zurück, sobald es wieder angeschlossen ist (devicechange).
 *
 * Aufnahme: mic() statt getUserMedia – mit dem gewählten Mikrofon, sonst (weg, belegt) mit dem Standardgerät.
 * Wiedergabe: HTMLMediaElement.setSinkId bzw. AudioContext.setSinkId. <audio>/<video> im Dokument fängt ein Lauscher
 * auf „loadstart“ und „play“ (Erfassungsphase) – neue Abspieler müssen dafür nichts tun; Elemente außerhalb des
 * Dokuments (new Audio() der Sprachnachrichten und der Musik) melden sich mit media(), AudioContexts (Anrufe, Ruftöne)
 * mit context(). Ohne setSinkId (Safari, manche Firefox) bleibt nur das Mikrofon zur Wahl.
 *
 * Namen und IDs liefert enumerateDevices erst, wenn die Seite das Mikrofon benutzen durfte – bis dahin wird die
 * gemerkte ID einfach versucht, und die Einstellungen fragen einmal nach („Geräte anzeigen“).
 *
 * Läuft in der Oberfläche (window.MeshAudioDevices) und unter Node (Tests: pick, choices, constraints).
 */
(function (root, factory) {
  const api = factory(root);
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshAudioDevices = api;
})(globalThis, (root) => {
  const STORE = 'audioDevices';
  const KINDS = { input: 'audioinput', output: 'audiooutput' };
  /** Einträge von Chromium, die nur auf ein echtes Gerät zeigen („Standard – …“, unter Windows „Kommunikation – …“). */
  const ALIASES = new Set(['default', 'communications']);

  function real(devices, kind) {
    return devices.filter((d) => d.kind === kind && d.deviceId && !ALIASES.has(d.deviceId));
  }

  /** Ohne Erlaubnis nennt enumerateDevices weder IDs noch Namen (oder gar keine Geräte dieser Art). */
  function blindFor(devices, kind) {
    return real(devices, kind).length === 0;
  }

  /**
   * Gemerktes Gerät [pref] ({ id, label }) unter [devices] (enumerateDevices) wiederfinden: erst die ID, dann der Name.
   * '' = Standard des Systems – auch, wenn das Gerät nicht angeschlossen ist. Ohne Liste (keine Erlaubnis) die
   * gemerkte ID: Sie gilt weiter, und geht sie nicht, nimmt mic() bzw. setSinkId das Standardgerät.
   */
  function pick(pref, devices, kind) {
    if (!pref || (!pref.id && !pref.label)) return '';
    const own = real(devices, kind);
    if (!own.length) return pref.id || '';
    const byId = pref.id && own.find((d) => d.deviceId === pref.id);
    if (byId) return byId.deviceId;
    const byLabel = pref.label && own.find((d) => d.label === pref.label);
    return byLabel ? byLabel.deviceId : '';
  }

  /**
   * Zur Auswahl: die echten Geräte einer Art ({ id, label }, ohne die Verweise „Standard“/„Kommunikation“) und der Name
   * des Standardgeräts (Chromium: der Eintrag „default“ trägt „Standard – Name“; sonst ist das erste das Standardgerät).
   */
  function choices(devices, kind) {
    const own = real(devices, kind);
    const seen = new Set();
    const list = [];
    for (const d of own) {
      if (seen.has(d.deviceId)) continue;
      seen.add(d.deviceId);
      list.push({ id: d.deviceId, label: d.label || '' });
    }
    const alias = devices.find((d) => d.kind === kind && d.deviceId === 'default');
    let defaultLabel = '';
    if (alias?.label) {
      // Das längste Ende passt (es gibt „Mikrofon“ und „USB-Mikrofon“).
      const hit = list.filter((d) => d.label && alias.label.endsWith(d.label)).sort((a, b) => b.label.length - a.label.length)[0];
      defaultLabel = hit?.label || alias.label.replace(/^[^-–]+[-–]\s*/, '');
    } else if (!devices.some((d) => d.kind === kind && d.deviceId === 'default')) {
      defaultLabel = list[0]?.label || '';
    }
    return { list, defaultLabel };
  }

  /** Bedingungen für getUserMedia mit Gerät [id] ('' = Standard). */
  function constraints(audio, id) {
    const base = audio && typeof audio === 'object' ? audio : {};
    return id ? { ...base, deviceId: { exact: id } } : base;
  }

  /** Testton: kurzer Zweiklang als WAV (16 Bit, mono) – spielt wie jede Tondatei über setSinkId. */
  function chimeWav(rate = 24000) {
    const notes = [
      [880, 0, 0.32],
      [1318.51, 0.16, 0.5],
    ];
    const length = Math.round(rate * 0.75);
    const pcm = new Int16Array(length);
    for (let i = 0; i < length; i++) {
      const tt = i / rate;
      let v = 0;
      for (const [f, at, dur] of notes) {
        if (tt < at || tt > at + dur) continue;
        const local = tt - at;
        const env = Math.min(1, local / 0.01) * Math.exp((-4.5 * local) / dur);
        v += Math.sin(2 * Math.PI * f * local) * env * 0.28;
      }
      pcm[i] = Math.max(-1, Math.min(1, v)) * 32767;
    }
    const bytes = new Uint8Array(44 + pcm.length * 2);
    const view = new DataView(bytes.buffer);
    const text = (at, s) => [...s].forEach((c, k) => view.setUint8(at + k, c.charCodeAt(0)));
    text(0, 'RIFF');
    view.setUint32(4, 36 + pcm.length * 2, true);
    text(8, 'WAVE');
    text(12, 'fmt ');
    view.setUint32(16, 16, true);
    view.setUint16(20, 1, true);
    view.setUint16(22, 1, true);
    view.setUint32(24, rate, true);
    view.setUint32(28, rate * 2, true);
    view.setUint16(32, 2, true);
    view.setUint16(34, 16, true);
    text(36, 'data');
    view.setUint32(40, pcm.length * 2, true);
    new Int16Array(bytes.buffer, 44).set(pcm);
    return bytes;
  }

  const pure = { STORE, pick, choices, constraints, blindFor, chimeWav };
  const doc = root.document;
  const md = root.navigator?.mediaDevices;
  if (!doc || !md) return pure;

  // ---------------------------------------------------------------- im Browser bzw. in Electron

  /** Kann der Browser das Wiedergabegerät wählen (für <audio>/<video>)? Und für WebAudio (Anrufe, Ruftöne)? */
  const canOutput = typeof root.HTMLMediaElement === 'function' && typeof root.HTMLMediaElement.prototype.setSinkId === 'function';
  const canContextOutput = typeof root.AudioContext === 'function' && typeof root.AudioContext.prototype.setSinkId === 'function';

  let devices = [];
  let known = false;
  let refreshing = null;
  /** Falls localStorage gesperrt ist: wenigstens bis zum Neuladen. */
  let memory = null;
  const listeners = new Set();
  /** new Audio() außerhalb des Dokuments – schwach gehalten, sie verschwinden mit ihrer Nachricht. */
  const detached = new Set();
  const contexts = new Set();

  function norm(v) {
    return v && typeof v === 'object' && (v.id || v.label) ? { id: String(v.id || ''), label: String(v.label || '') } : null;
  }

  function prefs() {
    if (memory) return memory;
    try {
      const v = JSON.parse(root.localStorage.getItem(STORE) || '{}');
      return { input: norm(v.input), output: norm(v.output) };
    } catch {
      return { input: null, output: null };
    }
  }

  function compute() {
    const p = prefs();
    return { input: pick(p.input, devices, KINDS.input), output: canOutput || canContextOutput ? pick(p.output, devices, KINDS.output) : '' };
  }

  let resolved = compute();

  function emit(reason, inputChanged, outputChanged) {
    for (const cb of [...listeners]) {
      try {
        cb({ reason, inputChanged, outputChanged });
      } catch (e) {
        console.warn('Audiogeräte:', e);
      }
    }
  }

  function update(reason) {
    const next = compute();
    const inputChanged = next.input !== resolved.input;
    const outputChanged = next.output !== resolved.output;
    resolved = next;
    if (outputChanged) applyAll();
    emit(reason, inputChanged, outputChanged);
  }

  /** Geräteliste neu holen (beim Start, devicechange, nach erteilter Erlaubnis, beim Öffnen der Einstellungen). */
  function refresh() {
    if (refreshing) return refreshing;
    refreshing = (async () => {
      try {
        const list = await md.enumerateDevices();
        devices = list.map((d) => ({ kind: d.kind, deviceId: d.deviceId || '', label: d.label || '', groupId: d.groupId || '' }));
      } catch (e) {
        console.warn('Audiogeräte nicht lesbar:', e?.name || e);
      }
      known = true;
      update('devices');
      return devices;
    })().finally(() => {
      refreshing = null;
    });
    return refreshing;
  }

  /** Gerät für [dir] ('input' | 'output') merken; null = Standard des Systems. */
  function setDevice(dir, device) {
    if (!KINDS[dir]) return;
    const next = { ...prefs(), [dir]: device ? norm({ id: device.id, label: device.label }) : null };
    try {
      root.localStorage.setItem(STORE, JSON.stringify(next));
      memory = null;
    } catch {
      memory = next;
    }
    update('pref');
  }

  function sink(target) {
    if (!target || typeof target.setSinkId !== 'function') return;
    const id = resolved.output;
    const now = typeof target.sinkId === 'string' ? target.sinkId : '';
    if (now === id) return;
    // Geht das gewählte nicht (abgezogen, keine Erlaubnis), bleibt es beim Standardgerät.
    target.setSinkId(id).catch((e) => {
      console.warn('Wiedergabegerät nicht wählbar:', e?.name || e);
      if (id && now) target.setSinkId('').catch(() => {});
    });
  }

  function applyAll() {
    for (const el of doc.querySelectorAll('audio, video')) sink(el);
    for (const ref of [...detached]) {
      const el = ref.deref();
      if (el) sink(el);
      else detached.delete(ref);
    }
    for (const ctx of contexts) sink(ctx);
  }

  /** <audio>/<video> außerhalb des Dokuments (new Audio()) anmelden. Gibt das Element zurück. */
  function media(el) {
    if (!el) return el;
    detached.add(new WeakRef(el));
    sink(el);
    return el;
  }

  /** AudioContext, der hörbar spielt (Anruf, Ruftöne), anmelden. Gibt ihn zurück. */
  function context(ctx) {
    if (!ctx) return ctx;
    contexts.add(ctx);
    ctx.addEventListener?.('statechange', () => {
      if (ctx.state === 'closed') contexts.delete(ctx);
    });
    sink(ctx);
    return ctx;
  }

  /**
   * Mikrofon öffnen wie getUserMedia({ audio }) – mit dem gewählten Gerät. Ist es nicht da oder belegt, das
   * Standardgerät; nur eine verweigerte Erlaubnis geht als Fehler an den Aufrufer.
   */
  async function mic(audio = {}) {
    if (!known) await refresh();
    const id = resolved.input;
    let stream = null;
    if (id) {
      try {
        stream = await md.getUserMedia({ audio: constraints(audio, id) });
      } catch (e) {
        if (e?.name === 'NotAllowedError' || e?.name === 'SecurityError') throw e;
        console.warn('Gewähltes Mikrofon nicht verfügbar, nehme das Standardgerät:', e?.name || e);
      }
    }
    if (!stream) stream = await md.getUserMedia({ audio: constraints(audio, '') });
    // Erst mit Erlaubnis gibt es Namen und IDs.
    if (blindFor(devices, KINDS.input)) refresh();
    return stream;
  }

  /** Erlaubnis holen, damit die Liste Namen bekommt („Geräte anzeigen“). */
  async function unlock() {
    const stream = await md.getUserMedia({ audio: true });
    stream.getTracks().forEach((tr) => tr.stop());
    return refresh();
  }

  /** Für die Einstellungen: Listen, Standardnamen, Wahl und was der Browser kann. */
  function state() {
    const p = prefs();
    const inputs = choices(devices, KINDS.input);
    const outputs = choices(devices, KINDS.output);
    return {
      known,
      blind: known && blindFor(devices, KINDS.input),
      canOutput,
      canContextOutput,
      input: { ...inputs, pref: p.input, current: resolved.input },
      output: { ...outputs, pref: p.output, current: resolved.output },
    };
  }

  /** Bei jeder Änderung (Wahl, Geräte, Erlaubnis): cb({ reason, inputChanged, outputChanged }). Gibt „abmelden“ zurück. */
  function onChange(cb) {
    listeners.add(cb);
    return () => listeners.delete(cb);
  }

  /** Testton über das gewählte Wiedergabegerät. */
  async function testOutput() {
    const url = URL.createObjectURL(new Blob([chimeWav()], { type: 'audio/wav' }));
    const a = new Audio(url);
    const done = () => URL.revokeObjectURL(url);
    a.onended = done;
    a.onerror = done;
    if (canOutput && resolved.output) await a.setSinkId(resolved.output).catch(() => {});
    media(a);
    await a.play();
  }

  // Mikrofon-Test: Pegel für die Anzeige in den Einstellungen (onLevel 0..1), bis stop() oder [maxMs] um sind.
  let test = null;

  async function testInput(onLevel, maxMs = 30000) {
    stopTest();
    const own = { stopped: false };
    test = own;
    const stream = await mic({ echoCancellation: true, noiseSuppression: true, autoGainControl: false });
    if (own.stopped) {
      stream.getTracks().forEach((tr) => tr.stop());
      return;
    }
    const ctx = new AudioContext();
    const analyser = ctx.createAnalyser();
    analyser.fftSize = 2048;
    ctx.createMediaStreamSource(stream).connect(analyser);
    const samples = new Float32Array(analyser.fftSize);
    const started = performance.now();
    let level = 0;
    const tick = () => {
      if (own.stopped) return;
      analyser.getFloatTimeDomainData(samples);
      let peak = 0;
      for (let i = 0; i < samples.length; i++) peak = Math.max(peak, Math.abs(samples[i]));
      // Wie die Live-Wellenform: leise Stimmen sichtbar, schnell hoch, langsam zurück.
      const target = Math.min(1, Math.sqrt(peak) * 1.15);
      level = target > level ? target : level * 0.9 + target * 0.1;
      if (onLevel(level) === false || performance.now() - started > maxMs) return stopTest();
      own.raf = requestAnimationFrame(tick);
    };
    own.stop = () => {
      cancelAnimationFrame(own.raf);
      stream.getTracks().forEach((tr) => tr.stop());
      ctx.close().catch(() => {});
    };
    own.raf = requestAnimationFrame(tick);
  }

  function stopTest() {
    const cur = test;
    test = null;
    if (!cur) return;
    cur.stopped = true;
    cur.stop?.();
    emit('test', false, false);
  }

  const onMedia = (e) => {
    if (e.target instanceof root.HTMLMediaElement) sink(e.target);
  };
  doc.addEventListener('loadstart', onMedia, true);
  doc.addEventListener('play', onMedia, true);
  let changeTimer = null;
  md.addEventListener?.('devicechange', () => {
    // Headsets melden sich oft in Etappen – kurz sammeln.
    clearTimeout(changeTimer);
    changeTimer = setTimeout(() => refresh(), 300);
  });
  refresh();

  return Object.freeze({
    ...pure,
    canOutput,
    canContextOutput,
    refresh,
    state,
    setDevice,
    onChange,
    media,
    context,
    mic,
    unlock,
    testOutput,
    testInput,
    stopTest,
    get testing() {
      return !!test;
    },
    /** Gerade gewählte IDs ('' = Standard). */
    get inputId() {
      return resolved.input;
    },
    get outputId() {
      return resolved.output;
    },
  });
});
