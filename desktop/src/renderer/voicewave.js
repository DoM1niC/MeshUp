'use strict';

/*
 * Wellenform der Sprachnachrichten – genau wie VoiceWaveform.kt in der App (bitgleich, siehe
 * test/voicewave.test.js): Spitzen je 50-ms-Fenster → 64 Balken (je 0…255). Pegel in dB, je Balken
 * gemittelt, Rauschboden (15. Perzentil, 20…42 dB unter der lautesten Stelle) abgezogen, auf die
 * lauteste Stelle normiert und mit einer Kurve gespreizt; alles unter −54 dBFS bleibt flach.
 *
 * Ältere Versionen schickten 48 Balken mit der Spitze in dB (−50…0 dB, Maximum je Balken) – das sah
 * bei allem über ein paar Sekunden wie ein Block aus. Solche und fehlende Wellenformen rechnet die
 * Oberfläche aus der Tondatei nach (analyzeAudio mit WebAudio), bis dahin zeigt sie das alte Format
 * umgerechnet (fromLegacy).
 *
 * Läuft in der Oberfläche (window.MeshVoiceWave) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshVoiceWave = api;
})(globalThis, () => {
  const BARS = 64;
  const FRAME_MS = 50;
  const LEGACY_BARS = 48;
  const MIN_DB = -80;
  const SILENCE_DB = -54;
  const FLOOR_PERCENTILE = 0.15;
  const MIN_RANGE_DB = 20;
  const MAX_RANGE_DB = 42;
  const CURVE = 1.45;
  const LIVE_FLOOR_DB = -56;
  const LIVE_TOP_DB = -2;
  const LIVE_CURVE = 1.6;

  const clamp = (v, lo, hi) => (v < lo ? lo : v > hi ? hi : v);
  const toDb = (a) => (a > 0 ? Math.max(MIN_DB, 20 * Math.log10(a)) : MIN_DB);

  /** Spitzen (0…1) je Zeitfenster → Uint8Array mit bars Balken (0…255). */
  function fromFrames(frames, bars = BARS) {
    const n = frames.length;
    if (!n || bars <= 0) return new Uint8Array(Math.max(bars, 0));
    const db = new Float64Array(n);
    for (let k = 0; k < n; k++) db[k] = toDb(frames[k]);
    const values = new Float64Array(bars);
    for (let i = 0; i < bars; i++) {
      if (n >= bars) {
        const from = Math.floor((i * n) / bars);
        const to = Math.max(from + 1, Math.floor(((i + 1) * n) / bars));
        let sum = 0;
        for (let k = from; k < to; k++) sum += db[k];
        values[i] = sum / (to - from);
      } else {
        const p = clamp(((i + 0.5) * n) / bars - 0.5, 0, n - 1);
        const lo = Math.floor(p);
        const hi = Math.min(lo + 1, n - 1);
        values[i] = db[lo] + (db[hi] - db[lo]) * (p - lo);
      }
    }
    let top = -Infinity;
    for (const v of values) top = Math.max(top, v);
    const out = new Uint8Array(bars);
    if (top < SILENCE_DB) return out;
    const sorted = Float64Array.from(db).sort();
    const floorAt = sorted[Math.floor(FLOOR_PERCENTILE * (n - 1))];
    const range = clamp(top - floorAt, MIN_RANGE_DB, MAX_RANGE_DB);
    const floor = top - range;
    for (let i = 0; i < bars; i++) out[i] = Math.round(Math.pow(clamp((values[i] - floor) / range, 0, 1), CURVE) * 255);
    return out;
  }

  const allZero = (w) => {
    for (const v of w) if (v) return false;
    return true;
  };

  /** Fehlt, nur Nullen (Platzhalter) oder altes Format: aus der Tondatei neu berechnen. */
  function needsAnalysis(waveform) {
    return !waveform || !waveform.length || waveform.length === LEGACY_BARS || allZero(waveform);
  }

  /** Altes Format (Spitze −50…0 dB, Maximum je Balken) in die neue Darstellung; 0 hieß „nichts gemessen“. */
  function fromLegacy(waveform) {
    const frames = new Float32Array(waveform.length);
    for (let i = 0; i < waveform.length; i++) frames[i] = waveform[i] ? Math.pow(10, ((waveform[i] / 255) * 50 - 50) / 20) : 0;
    return fromFrames(frames);
  }

  /** Höhen 0…1 für die Anzeige; ohne brauchbare Wellenform flach. */
  function forDisplay(waveform) {
    if (!waveform || !waveform.length || allZero(waveform)) return new Float32Array(BARS);
    const bytes = waveform.length === LEGACY_BARS ? fromLegacy(waveform) : waveform;
    // Spitze auf voller Höhe (wie in der App): aus Netzen kamen Wellenformen teils viel zu flach an (WhatsApp 0…100).
    let peak = 1;
    for (const v of bytes) if (v > peak) peak = v;
    return Float32Array.from(bytes, (v) => v / peak);
  }

  /** Auf count Balken: beim Verkleinern gewichtet mitteln, beim Vergrößern interpolieren. */
  function resample(levels, count) {
    const n = levels.length;
    const out = new Float32Array(Math.max(0, count));
    if (count <= 0 || !n) return out;
    if (n === count) return Float32Array.from(levels);
    for (let j = 0; j < count; j++) {
      const a = (j * n) / count;
      const b = ((j + 1) * n) / count;
      if (b - a <= 1) {
        const p = clamp(((j + 0.5) * n) / count - 0.5, 0, n - 1);
        const lo = Math.floor(p);
        const hi = Math.min(lo + 1, n - 1);
        out[j] = levels[lo] + (levels[hi] - levels[lo]) * (p - lo);
      } else {
        let total = 0;
        let weight = 0;
        for (let i = Math.floor(a); i < b && i < n; i++) {
          const w = Math.min(b, i + 1) - Math.max(a, i);
          total += levels[i] * w;
          weight += w;
        }
        out[j] = total / weight;
      }
    }
    return out;
  }

  /** Pegel während der Aufnahme: Spitze 0…1 → Höhe 0…1 (−56…−2 dBFS, gespreizt, damit laute Silben nicht alle anschlagen). */
  function liveLevel(peak) {
    if (!(peak > 0)) return 0;
    const x = clamp((20 * Math.log10(peak) - LIVE_FLOOR_DB) / (LIVE_TOP_DB - LIVE_FLOOR_DB), 0, 1);
    return Math.pow(x, LIVE_CURVE);
  }

  /** Spitzen je 50-ms-Fenster aus dekodierten Kanälen (Float32Array je Kanal); ein halbes Fenster am Ende zählt. */
  function framesFromChannels(channels, sampleRate) {
    const length = channels.length ? channels[0].length : 0;
    const per = Math.max(1, Math.floor((sampleRate * FRAME_MS) / 1000));
    const count = Math.floor(length / per) + (length % per && (length % per) * 2 >= per ? 1 : 0);
    const out = new Float32Array(count);
    for (let f = 0; f < count; f++) {
      const end = Math.min(length, (f + 1) * per);
      let peak = 0;
      for (const data of channels) {
        for (let i = f * per; i < end; i++) {
          const a = Math.abs(data[i]);
          if (a > peak) peak = a;
        }
      }
      out[f] = peak;
    }
    return out;
  }

  /**
   * Wellenform aus einer Tondatei (Opus in Ogg oder WebM) mit WebAudio – nur in der Oberfläche.
   * Liefert null, wenn sie sich nicht dekodieren lässt.
   */
  async function analyzeAudio(buffer) {
    const Ctx = globalThis.OfflineAudioContext;
    if (!Ctx) return null;
    try {
      const audio = await new Ctx(1, 1, 48000).decodeAudioData(buffer);
      const channels = [];
      for (let c = 0; c < audio.numberOfChannels; c++) channels.push(audio.getChannelData(c));
      const frames = framesFromChannels(channels, audio.sampleRate);
      return frames.length ? fromFrames(frames) : null;
    } catch {
      return null;
    }
  }

  function toBase64(bytes) {
    let s = '';
    for (const b of bytes) s += String.fromCharCode(b);
    return btoa(s);
  }

  function fromBase64(b64) {
    try {
      return b64 ? Uint8Array.from(atob(b64), (c) => c.charCodeAt(0)) : null;
    } catch {
      return null;
    }
  }

  return {
    BARS,
    FRAME_MS,
    LEGACY_BARS,
    fromFrames,
    needsAnalysis,
    fromLegacy,
    forDisplay,
    resample,
    liveLevel,
    framesFromChannels,
    analyzeAudio,
    toBase64,
    fromBase64,
  };
});
