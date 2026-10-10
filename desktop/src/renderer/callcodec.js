'use strict';

/*
 * Formate und Regeln der Anrufe – genau wie in der App (app/…/meshup/call): IMA-ADPCM (Adpcm.kt),
 * Jitterpuffer (CallAudio.kt mit JitterControl.kt), Videofragmente (VideoPackets.kt) samt
 * VideoReassembler, VideoDelayMonitor und VideoPlayout, die Bitratenregelung aus VideoSender.kt, das Profil für
 * den geteilten Bildschirm (VideoProfile.kt) und was WebCodecs für H.264 braucht (NAL-Einheiten
 * trennen, Codec-Name aus dem SPS).
 *
 * Läuft unverändert in der Oberfläche (window.MeshCallCodec), im AudioWorklet (callworklet.js)
 * und unter Node (test/call-codec.test.js prüft gegen Vektoren aus dem Kotlin-Code).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshCallCodec = api;
})(globalThis, () => {
  const clamp = (v, lo, hi) => (v < lo ? lo : v > hi ? hi : v);

  // ---------------------------------------------------------------- IMA-ADPCM (Adpcm.kt)

  const STEPS = Int32Array.of(
    7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
    50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230,
    253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
    1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327,
    3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
    12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
  );
  const INDEX_TABLE = Int8Array.of(-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8);
  const ADPCM_HEADER = 3;

  /** Zustand des Encoders – läuft über die Blöcke weiter wie Adpcm.EncoderState. */
  function encoderState() {
    return { predictor: 0, index: 0 };
  }

  /** count Abtastwerte (Int16Array) → Block: predictor i16 LE | index u8 | Nibbles (erstes Sample unten). */
  function adpcmEncode(pcm, count, state) {
    const out = new Uint8Array(ADPCM_HEADER + ((count + 1) >> 1));
    out[0] = state.predictor & 0xff;
    out[1] = (state.predictor >> 8) & 0xff;
    out[2] = state.index;
    let predictor = state.predictor;
    let index = state.index;
    for (let i = 0; i < count; i++) {
      let step = STEPS[index];
      let diff = pcm[i] - predictor;
      let nibble = 0;
      if (diff < 0) {
        nibble = 8;
        diff = -diff;
      }
      let delta = step >> 3;
      if (diff >= step) {
        nibble |= 4;
        diff -= step;
        delta += step;
      }
      step >>= 1;
      if (diff >= step) {
        nibble |= 2;
        diff -= step;
        delta += step;
      }
      step >>= 1;
      if (diff >= step) {
        nibble |= 1;
        delta += step;
      }
      predictor = clamp(nibble & 8 ? predictor - delta : predictor + delta, -32768, 32767);
      index = clamp(index + INDEX_TABLE[nibble], 0, 88);
      const pos = ADPCM_HEADER + (i >> 1);
      out[pos] = i % 2 === 0 ? nibble : out[pos] | (nibble << 4);
    }
    state.predictor = predictor;
    state.index = index;
    return out;
  }

  /** Dekodiert einen Block aus block[offset, offset+length) nach out; liefert die Anzahl Abtastwerte. */
  function adpcmDecode(block, offset, length, out) {
    if (length < ADPCM_HEADER) return 0;
    let predictor = block[offset] | (block[offset + 1] << 8);
    if (predictor & 0x8000) predictor -= 0x10000;
    let index = clamp(block[offset + 2], 0, 88);
    const samples = Math.min(out.length, (length - ADPCM_HEADER) * 2);
    for (let i = 0; i < samples; i++) {
      const byte = block[offset + ADPCM_HEADER + (i >> 1)];
      const nibble = i % 2 === 0 ? byte & 0x0f : (byte >> 4) & 0x0f;
      const step = STEPS[index];
      let delta = step >> 3;
      if (nibble & 4) delta += step;
      if (nibble & 2) delta += step >> 1;
      if (nibble & 1) delta += step >> 2;
      predictor = clamp(nibble & 8 ? predictor - delta : predictor + delta, -32768, 32767);
      index = clamp(index + INDEX_TABLE[nibble], 0, 88);
      out[i] = predictor;
    }
    return samples;
  }

  // ---------------------------------------------------------------- Ton: Pakete und Jitterpuffer

  /** 16 kHz, 20-ms-Blöcke – wie CallAudio.RATE/FRAME. */
  const RATE = 16000;
  const FRAME = 320;
  const QUEUE = 64;
  /** Mittlerer Pegel, unter dem ein Block als Sprechpause gilt (≈ −40 dBFS). */
  const QUIET_LEVEL = 330;

  /** Tonpaket: seq (u16 BE) | ADPCM-Block. */
  function audioPacket(seq, block) {
    const packet = new Uint8Array(2 + block.length);
    packet[0] = (seq >> 8) & 0xff;
    packet[1] = seq & 0xff;
    packet.set(block, 2);
    return packet;
  }

  /** Mittlerer Betrag der Abtastwerte eines Blocks (0 … 32768). */
  function meanLevel(frame) {
    let sum = 0;
    for (let i = 0; i < frame.length; i++) sum += Math.abs(frame[i]);
    return frame.length ? sum / frame.length : 0;
  }

  const isQuiet = (frame) => meanLevel(frame) < QUIET_LEVEL;

  const JITTER = {
    MIN_FRAMES: 3,
    MAX_FRAMES: 16,
    LONG_GAP_MS: 1000,
    /** 10 s ohne Abriss, bevor der Vorlauf schrumpft. */
    CALM_FRAMES: 500,
    SLACK: 2,
    /** Überschuss erst nach 1 s abbauen, mitten im Satz erst nach 3 s; dazwischen ≥ 200 ms Abstand. */
    EXCESS_FRAMES: 50,
    FORCE_FRAMES: 150,
    SKIP_SPACING: 10,
    BURST_FRAMES: 6,
  };

  /**
   * Wie viel Vorlauf der Jitterpuffer hält, in 20-ms-Blöcken (JitterControl.kt): anfangs 60 ms,
   * nach Abrissen bis 320 ms, nach ruhiger Zeit wieder weniger; Überschuss wird abgebaut.
   */
  class JitterControl {
    constructor(minFrames = JITTER.MIN_FRAMES, maxFrames = JITTER.MAX_FRAMES) {
      this.minFrames = minFrames;
      this.maxFrames = maxFrames;
      this.target = minFrames;
      this.played = 0;
      this.lowest = Infinity;
      this.excess = 0;
    }

    /** Ab so viel Vorrat sofort verwerfen (Stoß nach einem Hänger). */
    get burstLimit() {
      return this.target + JITTER.BURST_FRAMES;
    }

    /** Der Puffer lief leer und bekam nach gapMs wieder etwas; refilled = es wurde neu vorgepuffert. */
    onUnderrun(gapMs, refilled) {
      this.played = 0;
      this.lowest = Infinity;
      if (gapMs > JITTER.LONG_GAP_MS) return;
      this.target = Math.min(this.maxFrames, this.target + (refilled ? 2 : 1));
    }

    /** Ein Block wurde abgespielt; queued = was danach noch wartet. */
    onPlayed(queued) {
      if (queued < this.lowest) this.lowest = queued;
      if (++this.played < JITTER.CALM_FRAMES) return;
      // Eine Weile ohne Abriss und nie knapp: einen Block weniger.
      if (this.lowest >= 2 && this.target > this.minFrames) this.target--;
      this.played = 0;
      this.lowest = Infinity;
    }

    /** Den nächsten Block auslassen, um aufgestaute Verzögerung abzubauen? quiet = Sprechpause. */
    skip(queued, quiet) {
      if (queued <= this.target + JITTER.SLACK) {
        this.excess = 0;
        return false;
      }
      this.excess++;
      if (this.excess < JITTER.EXCESS_FRAMES || (!quiet && this.excess < JITTER.FORCE_FRAMES)) return false;
      this.excess = JITTER.EXCESS_FRAMES - JITTER.SKIP_SPACING;
      return true;
    }
  }

  /**
   * Jitterpuffer eines Absenders wie CallAudio.receive/playback, nur gezogen statt geschoben: Die
   * Wiedergabe (AudioWorklet) holt mit next() den nächsten 20-ms-Block, sobald sie ihn braucht.
   * Verdecken: erster fehlender Block = letzter halb so laut, danach Stille; nach mehr als drei
   * Fehlblöcken wird neu vorgepuffert.
   */
  class JitterBuffer {
    constructor() {
      this.queue = [];
      this.lastSeq = -1;
      this.jitter = new JitterControl();
      this.primed = false;
      this.misses = 0;
      this.dryAt = null;
      this.last = null;
      this.stats = { received: 0, played: 0, concealed: 0, skipped: 0, dropped: 0 };
    }

    /** Ein Paket seq | ADPCM-Block. Nach einem Verbindungswechsel kommt evtl. Altes – das fällt weg. */
    receive(packet) {
      if (packet.length < 2 + ADPCM_HEADER) return false;
      const seq = (packet[0] << 8) | packet[1];
      if (this.lastSeq >= 0 && ((seq - this.lastSeq) & 0xffff) > 0x8000) return false;
      this.lastSeq = seq;
      const pcm = new Int16Array(FRAME);
      if (adpcmDecode(packet, 2, packet.length - 2, pcm) !== FRAME) return false;
      if (this.queue.length >= QUEUE) {
        this.queue.shift();
        this.stats.dropped++;
      }
      this.queue.push(pcm);
      this.stats.received++;
      return true;
    }

    /** Nächster Block zum Abspielen (Int16Array) oder null für Stille; now in ms. */
    next(now) {
      for (;;) {
        if (!this.primed) {
          if (this.dryAt !== null && this.queue.length > 0) {
            // Wieder Ton nach einem Abriss – war die Lücke kurz, braucht es mehr Vorlauf.
            this.jitter.onUnderrun(now - this.dryAt, true);
            this.dryAt = null;
          }
          if (this.queue.length < this.jitter.target) return null;
          while (this.queue.length > this.jitter.target) this.queue.shift(); // nach einem Stoß nicht mehr als nötig
          this.primed = true;
          this.misses = 0;
        }
        while (this.queue.length > this.jitter.burstLimit) this.queue.shift(); // Verzögerung begrenzen
        const frame = this.queue.shift();
        if (!frame) {
          // Kurze Lücken überbrücken: letzten Block leiser wiederholen, dann Stille.
          if (this.misses++ === 0) this.dryAt = now;
          if (this.misses > 3) this.primed = false;
          this.stats.concealed++;
          if (this.misses !== 1 || !this.last) return null;
          const prev = this.last;
          const half = new Int16Array(FRAME);
          for (let i = 0; i < FRAME; i++) half[i] = (prev[i] / 2) | 0;
          return half;
        }
        if (this.misses > 0) {
          this.jitter.onUnderrun(now - this.dryAt, false);
          this.misses = 0;
          this.dryAt = null;
        }
        if (this.jitter.skip(this.queue.length, isQuiet(frame))) {
          this.stats.skipped++;
          continue;
        }
        this.last = frame;
        this.jitter.onPlayed(this.queue.length);
        this.stats.played++;
        return frame;
      }
    }
  }

  // ---------------------------------------------------------------- Video: Fragmente (VideoPackets.kt)

  const VIDEO_HEADER = 18;
  const MAX_PACKET = 48 * 1024;
  const FLAG_KEYFRAME = 0x01;
  const FLAG_CONFIG = 0x02;
  /** Geteilter Bildschirm: der Empfänger zeigt ihn ganz (eingepasst) statt beschnitten. */
  const FLAG_SCREEN = 0x04;
  /** Obergrenze je Bild – schützt den Empfänger vor unsinnigen Anzahlen. */
  const MAX_FRAGMENTS = 64;
  const MAX_DIMENSION = 4096;
  const KEYFRAME_REQUEST_INTERVAL_MS = 1000;
  /** Fragmente eines Bildes, das so lange nicht fertig wird, kommen nicht mehr. */
  const STALE_MS = 2000;
  const MAX_PENDING = 8;
  /** Signale an die Gegenseite (CallSignal.KEYFRAME, CallSignal.VIDEO_SLOW). */
  const SIGNAL = { KEYFRAME: 8, VIDEO_SLOW: 9 };

  const u32 = (b, at) => ((b[at] << 24) | (b[at + 1] << 16) | (b[at + 2] << 8) | b[at + 3]) >>> 0;
  const u16 = (b, at) => (b[at] << 8) | b[at + 1];

  function putU32(b, at, v) {
    b[at] = (v >>> 24) & 0xff;
    b[at + 1] = (v >>> 16) & 0xff;
    b[at + 2] = (v >>> 8) & 0xff;
    b[at + 3] = v & 0xff;
  }

  function putU16(b, at, v) {
    b[at] = (v >> 8) & 0xff;
    b[at + 1] = v & 0xff;
  }

  /**
   * Teilt ein Bild {seq, timestampMs, keyframe, rotation, width, height, config, data, screen} in
   * Fragmente zu höchstens maxPacket Byte. Kopf (18 Byte, BE): u32 seq | u32 Zeit ms | u8 Flags |
   * u8 Drehung/90 | u16 Fragment | u16 Fragmente | u16 Breite | u16 Höhe. Flags: Bit 0 Schlüsselbild,
   * Bit 1 mit SPS/PPS, Bit 2 Bildschirm. Inhalt mit SPS/PPS: u16 Länge | SPS/PPS | Bild.
   * Leer, wenn das Bild zu groß ist (dann lieber verwerfen).
   */
  function splitFrame(frame, maxPacket = MAX_PACKET) {
    if (!(maxPacket > VIDEO_HEADER)) throw new Error('Paket zu klein');
    const config = frame.config && frame.config.length > 0 && frame.config.length <= 0xffff ? frame.config : null;
    const payloadSize = (config ? 2 + config.length : 0) + frame.data.length;
    const chunk = maxPacket - VIDEO_HEADER;
    const count = Math.max(1, Math.ceil(payloadSize / chunk));
    if (count > MAX_FRAGMENTS || frame.data.length === 0) return [];
    const payload = new Uint8Array(payloadSize);
    let offset = 0;
    if (config) {
      putU16(payload, 0, config.length);
      payload.set(config, 2);
      offset = 2 + config.length;
    }
    payload.set(frame.data, offset);
    const flags = (frame.keyframe ? FLAG_KEYFRAME : 0) | (config ? FLAG_CONFIG : 0) | (frame.screen ? FLAG_SCREEN : 0);
    const rotation = (((Math.trunc(frame.rotation / 90)) % 4) + 4) % 4;
    const out = [];
    for (let i = 0; i < count; i++) {
      const start = i * chunk;
      const n = Math.min(chunk, payloadSize - start);
      const packet = new Uint8Array(VIDEO_HEADER + n);
      putU32(packet, 0, frame.seq);
      putU32(packet, 4, frame.timestampMs);
      packet[8] = flags;
      packet[9] = rotation;
      putU16(packet, 10, i);
      putU16(packet, 12, count);
      putU16(packet, 14, frame.width);
      putU16(packet, 16, frame.height);
      packet.set(payload.subarray(start, start + n), VIDEO_HEADER);
      out.push(packet);
    }
    return out;
  }

  /** Ein Fragment lesen; null = ungültig. */
  function parsePacket(packet) {
    if (packet.length <= VIDEO_HEADER) return null;
    const index = u16(packet, 10);
    const count = u16(packet, 12);
    const rotation = packet[9];
    const width = u16(packet, 14);
    const height = u16(packet, 16);
    if (count < 1 || count > MAX_FRAGMENTS || index >= count || rotation > 3) return null;
    if (width < 1 || width > MAX_DIMENSION || height < 1 || height > MAX_DIMENSION) return null;
    const flags = packet[8];
    return {
      seq: u32(packet, 0),
      timestampMs: u32(packet, 4),
      flags,
      rotation: rotation * 90,
      index,
      count,
      width,
      height,
      payload: packet.subarray(VIDEO_HEADER),
      keyframe: (flags & FLAG_KEYFRAME) !== 0,
      screen: (flags & FLAG_SCREEN) !== 0,
    };
  }

  /** Ist die Nummer a neuer als b? Mit Überlauf bei 2³². */
  function isNewer(a, b) {
    const d = (a - b) >>> 0;
    return d !== 0 && d < 0x80000000;
  }

  /**
   * Setzt Bilder aus Fragmenten zusammen (VideoReassembler): Unvollständige und veraltete fallen
   * weg, nach einer Lücke geht es erst mit dem nächsten Schlüsselbild weiter – angefordert
   * höchstens einmal pro Sekunde. Fragmente dürfen in falscher Reihenfolge kommen.
   */
  class VideoReassembler {
    constructor(now = () => Date.now()) {
      this.now = now;
      this.pending = new Map();
      this.lastSeq = -1;
      this.waitingForKeyframe = true;
      this.keyframeWanted = false;
      this.lastRequestAt = 0;
      this.requested = false;
    }

    /** Ein Fragment von der Leitung; liefert ein vollständiges, dekodierbares Bild oder null. */
    accept(packet) {
      const p = parsePacket(packet);
      if (!p) return null;
      const t = this.now();
      // Schon geliefert oder älter als das zuletzt gelieferte Bild.
      if (this.lastSeq >= 0 && !isNewer(p.seq, this.lastSeq)) return null;
      for (const [seq, partial] of this.pending) if (t - partial.since > STALE_MS) this.pending.delete(seq);
      let partial = this.pending.get(p.seq);
      if (!partial) {
        if (this.pending.size >= MAX_PENDING) {
          let oldest = null;
          for (const [seq, other] of this.pending) if (oldest === null || other.since < this.pending.get(oldest).since) oldest = seq;
          this.pending.delete(oldest);
        }
        partial = { first: p, since: t, parts: new Array(p.count).fill(null), received: 0 };
        this.pending.set(p.seq, partial);
      }
      const f = partial.first;
      const matches = p.count === f.count && p.flags === f.flags && p.timestampMs === f.timestampMs && p.rotation === f.rotation && p.width === f.width && p.height === f.height;
      if (!matches || partial.parts[p.index] !== null) return null;
      partial.parts[p.index] = p.payload;
      partial.received++;
      if (partial.received < partial.parts.length) return null;

      this.pending.delete(p.seq);
      // Ältere, noch unvollständige Bilder sind jetzt wertlos.
      for (const seq of [...this.pending.keys()]) if (!isNewer(seq, p.seq)) this.pending.delete(seq);
      const frame = assemble(p.seq, partial);
      if (!frame) {
        this.needKeyframe();
        return null;
      }
      return this.deliver(frame);
    }

    deliver(frame) {
      const contiguous = this.lastSeq >= 0 && frame.seq === (this.lastSeq + 1) >>> 0;
      if (!frame.keyframe && (this.waitingForKeyframe || !contiguous)) {
        // Ohne das fehlende Bild wäre dieses nur Bildsalat.
        this.needKeyframe();
        return null;
      }
      this.lastSeq = frame.seq;
      if (frame.keyframe) {
        this.waitingForKeyframe = false;
        this.keyframeWanted = false;
      }
      return frame;
    }

    /** Bis zum nächsten Schlüsselbild nichts mehr liefern und eines anfordern (Lücke, Decoderfehler). */
    needKeyframe() {
      this.waitingForKeyframe = true;
      this.keyframeWanted = true;
    }

    /** Gegenseite hat ihr Bild ausgeschaltet: neu mit einem Schlüsselbild beginnen, ohne nachzufragen. */
    reset() {
      this.pending.clear();
      this.waitingForKeyframe = true;
      this.keyframeWanted = false;
    }

    /** Soll jetzt ein Schlüsselbild angefordert werden? Höchstens einmal pro Sekunde. */
    takeKeyframeRequest() {
      if (!this.keyframeWanted) return false;
      const t = this.now();
      if (this.requested && t - this.lastRequestAt < KEYFRAME_REQUEST_INTERVAL_MS) return false;
      this.requested = true;
      this.lastRequestAt = t;
      return true;
    }
  }

  function assemble(seq, partial) {
    const size = partial.parts.reduce((n, part) => n + part.length, 0);
    const payload = new Uint8Array(size);
    let at = 0;
    for (const part of partial.parts) {
      payload.set(part, at);
      at += part.length;
    }
    const first = partial.first;
    let offset = 0;
    let config = null;
    if (first.flags & FLAG_CONFIG) {
      if (payload.length < 2) return null;
      const len = u16(payload, 0);
      if (len === 0 || 2 + len >= payload.length) return null;
      config = payload.slice(2, 2 + len);
      offset = 2 + len;
    }
    return {
      seq,
      timestampMs: first.timestampMs,
      keyframe: first.keyframe,
      rotation: first.rotation,
      width: first.width,
      height: first.height,
      config,
      data: offset === 0 ? payload : payload.subarray(offset),
      screen: (first.flags & FLAG_SCREEN) !== 0,
    };
  }

  const DELAY = { WINDOW_MS: 10000, CONGESTED_MS: 400, SUSTAIN_MS: 500, REPORT_INTERVAL_MS: 2000 };

  /**
   * Erkennt Stau unterwegs (VideoDelayMonitor): Ankunft minus Aufnahmezeit, verglichen mit dem
   * kleinsten Wert der letzten Sekunden. Liegt der Abstand eine Weile deutlich darüber, soll die
   * Gegenseite die Bitrate senken. Meldet höchstens alle zwei Sekunden.
   */
  class VideoDelayMonitor {
    constructor(now = () => Date.now()) {
      this.now = now;
      this.window = [];
      this.congestedSince = -1;
      this.lastReport = 0;
      this.reported = false;
    }

    /** true = jetzt eine niedrigere Bitrate anfordern. */
    onFrame(timestampMs) {
      const t = this.now();
      const offset = t - timestampMs;
      const w = this.window;
      while (w.length && w[w.length - 1][1] >= offset) w.pop();
      w.push([t, offset]);
      while (w[0][0] < t - DELAY.WINDOW_MS) w.shift();
      const excess = offset - w[0][1];
      if (excess < DELAY.CONGESTED_MS / 2) {
        this.congestedSince = -1;
        return false;
      }
      if (excess < DELAY.CONGESTED_MS) return false;
      if (this.congestedSince < 0) this.congestedSince = t;
      if (t - this.congestedSince < DELAY.SUSTAIN_MS) return false;
      if (this.reported && t - this.lastReport < DELAY.REPORT_INTERVAL_MS) return false;
      this.reported = true;
      this.lastReport = t;
      return true;
    }

    reset() {
      this.window = [];
      this.congestedSince = -1;
    }
  }

  // ---------------------------------------------------------------- Ausgleichspuffer (VideoPlayout.kt)

  const PLAYOUT = {
    MAX_DELAY_MS: 150,
    BASE_WINDOW_MS: 10000,
    JITTER_WINDOW_MS: 3000,
    DECAY_PER_FRAME_MS: 2,
    RESET_MS: 2000,
    // Lippensynchronität: So viel braucht das Bild ungefähr mehr als der Ton (Encoder, Decoder); höchstens so lange wartet es.
    VIDEO_PIPELINE_MS: 60,
    MAX_SYNC_MS: 300,
  };

  /** Wartezeit für die Lippensynchronität bei audioBufferMs Tonvorlauf (Jitterpuffer des Absenders), wie VideoPlayout.syncFor. */
  function syncFor(audioBufferMs) {
    return Math.min(PLAYOUT.MAX_SYNC_MS, Math.max(0, (audioBufferMs || 0) - PLAYOUT.VIDEO_PIPELINE_MS));
  }

  /**
   * Wann ein eingehendes Bild zu zeigen ist (wie VideoPlayout.kt): im Takt seines Zeitstempels (Aufnahme beim Absender),
   * um so viel verzögert, wie die Ankunft zuletzt schwankte – höchstens maxDelayMs. Minimum von Ankunft − Zeitstempel
   * über BASE_WINDOW_MS = schnellster Weg, das Größte darüber in JITTER_WINDOW_MS = Verzögerung (sofort hoch, langsam
   * herunter); ein Sprung um mehr als RESET_MS beginnt neu. syncMs (syncFor): mindestens so lange warten, damit das Bild
   * nicht vor seinem Ton kommt – es zählt das Größere von Schwankung und Tonvorlauf.
   */
  class VideoPlayout {
    constructor(maxDelayMs = PLAYOUT.MAX_DELAY_MS) {
      this.maxDelayMs = maxDelayMs;
      this.base = [];
      this.jitter = [];
      this.delay = 0;
    }

    dueAt(timestampMs, arrival, syncMs = 0) {
      const offset = arrival - timestampMs;
      if (this.base.length && Math.abs(offset - this.base[0][1]) > PLAYOUT.RESET_MS) this.reset();
      const b = this.base;
      while (b.length && b[b.length - 1][1] >= offset) b.pop();
      b.push([arrival, offset]);
      while (b[0][0] < arrival - PLAYOUT.BASE_WINDOW_MS) b.shift();
      const fastest = b[0][1];
      const excess = offset - fastest;
      const j = this.jitter;
      while (j.length && j[j.length - 1][1] <= excess) j.pop();
      j.push([arrival, excess]);
      while (j[0][0] < arrival - PLAYOUT.JITTER_WINDOW_MS) j.shift();
      const wanted = Math.min(j[0][1], this.maxDelayMs);
      this.delay = wanted >= this.delay ? wanted : Math.max(wanted, this.delay - PLAYOUT.DECAY_PER_FRAME_MS);
      const sync = Math.min(PLAYOUT.MAX_SYNC_MS, Math.max(0, syncMs));
      return Math.max(arrival, timestampMs + fastest + Math.max(this.delay, sync));
    }

    reset() {
      this.base = [];
      this.jitter = [];
      this.delay = 0;
    }
  }

  // ---------------------------------------------------------------- Bitrate (VideoSender.kt)

  const RATE_CONTROL = { SYNC_INTERVAL_MS: 1000, LOWER_INTERVAL_MS: 500, RAISE_AFTER_MS: 4000, RAISE_INTERVAL_MS: 2000 };

  /**
   * Bitrate und Schlüsselbilder des Senders wie in VideoSender.adapt/lower: senken auf
   * max(Profil/4, ×0,7), höchstens alle 500 ms; nach 4 s ohne Senken alle 2 s ×1,15 bis zum
   * Profilwert; Schlüsselbild auf Anforderung höchstens einmal pro Sekunde.
   */
  class BitrateControl {
    constructor(profileBitrate) {
      this.profile = profileBitrate;
      this.bitrate = profileBitrate;
      this.lastLowerAt = -Infinity;
      this.lastRaiseAt = -Infinity;
      this.lastSyncAt = -Infinity;
      this.keyframeWanted = false;
      this.slowReported = false;
      this.newPath = false;
    }

    /** Neues Profil (andere Verbindung): wieder mit dessen Bitrate. */
    setProfile(profileBitrate) {
      if (profileBitrate === this.profile) return;
      this.profile = profileBitrate;
      this.bitrate = profileBitrate;
    }

    requestKeyframe() {
      this.keyframeWanted = true;
    }

    /** Bei der Gegenseite kommen die Bilder immer später an. */
    onRemoteSlow() {
      this.slowReported = true;
    }

    /** Neuer Weg zur Gegenseite: mit voller Bitrate und einem Schlüsselbild weiter. */
    onNewPath() {
      this.newPath = true;
      this.keyframeWanted = true;
    }

    /** Vor jedem Bild: {changed: Bitrate geändert, keyframe: jetzt ein Schlüsselbild}. */
    adapt(now) {
      let changed = false;
      if (this.newPath) {
        this.newPath = false;
        if (this.bitrate < this.profile) {
          this.bitrate = this.profile;
          changed = true;
        }
      }
      if (this.slowReported) {
        this.slowReported = false;
        if (this.lower(now)) changed = true;
      }
      // Langsam wieder hoch, solange es eine Weile ohne Stau lief.
      if (this.bitrate < this.profile && now - this.lastLowerAt > RATE_CONTROL.RAISE_AFTER_MS && now - this.lastRaiseAt > RATE_CONTROL.RAISE_INTERVAL_MS) {
        this.bitrate = Math.min(this.profile, Math.floor((this.bitrate * 115) / 100));
        this.lastRaiseAt = now;
        changed = true;
      }
      let keyframe = false;
      if (this.keyframeWanted && now - this.lastSyncAt >= RATE_CONTROL.SYNC_INTERVAL_MS) {
        this.keyframeWanted = false;
        this.lastSyncAt = now;
        keyframe = true;
      }
      return { changed, keyframe };
    }

    /** Senken; false = gerade erst gesenkt. */
    lower(now) {
      if (now - this.lastLowerAt < RATE_CONTROL.LOWER_INTERVAL_MS) return false;
      this.bitrate = Math.max(Math.floor(this.profile / 4), Math.floor((this.bitrate * 7) / 10));
      this.lastLowerAt = now;
      return true;
    }
  }

  // ---------------------------------------------------------------- Geteilter Bildschirm (VideoProfile.kt)

  /**
   * Profil für den geteilten Bildschirm aus dem Kamera-Profil des Anrufs (VideoProfile.screen):
   * Schrift muss lesbar bleiben – mehr Pixel, dafür wenige Bilder je Sekunde. width = height =
   * längere Seite. Nach der Größe wie im Protokoll: 640×480 → 1280, 12 fps, 1,2 Mbit; 480×360
   * (Mesh-Node, Gruppe) → 960, 8 fps, 600 kbit; 320×240 (Gruppe über Mesh-Node) → 720, 6 fps,
   * 300 kbit mit 16-KiB-Fragmenten.
   */
  function screenProfile(camera) {
    if (camera.width <= 320) return { width: 720, height: 720, fps: 6, bitrate: 300000, maxPacket: 16 * 1024 };
    const maxPacket = camera.maxPacket || MAX_PACKET;
    if (camera.width <= 480) return { width: 960, height: 960, fps: 8, bitrate: 600000, maxPacket };
    return { width: 1280, height: 1280, fps: 12, bitrate: 1200000, maxPacket };
  }

  /**
   * Größe für den Bildschirm-Encoder (VideoProfile.screenSize): Seitenverhältnis wie width×height,
   * längere Seite höchstens longSide, beide Kanten auf Vielfache von 16 abgerundet.
   */
  function screenSize(width, height, longSide) {
    const scale = Math.min(1, longSide / Math.max(width, height));
    return { width: Math.max(16, Math.trunc(width * scale) & ~15), height: Math.max(16, Math.trunc(height * scale) & ~15) };
  }

  // ---------------------------------------------------------------- H.264 (Annex B)

  /** NAL-Einheiten eines Annex-B-Stroms: [{type, start, end}] – start/end ohne Startcode. */
  function nalUnits(bytes) {
    const out = [];
    let i = 0;
    let begin = -1;
    while (i + 2 < bytes.length) {
      if (bytes[i] === 0 && bytes[i + 1] === 0 && bytes[i + 2] === 1) {
        if (begin >= 0) {
          let end = i;
          while (end > begin && bytes[end - 1] === 0) end--; // Nullen vor dem nächsten Startcode
          out.push({ type: bytes[begin] & 0x1f, start: begin, end });
        }
        i += 3;
        begin = i;
      } else {
        i++;
      }
    }
    if (begin >= 0 && begin < bytes.length) out.push({ type: bytes[begin] & 0x1f, start: begin, end: bytes.length });
    return out;
  }

  const START_CODE = Uint8Array.of(0, 0, 0, 1);

  function joinNals(bytes, units) {
    const size = units.reduce((n, u) => n + 4 + (u.end - u.start), 0);
    const out = new Uint8Array(size);
    let at = 0;
    for (const u of units) {
      out.set(START_CODE, at);
      out.set(bytes.subarray(u.start, u.end), at + 4);
      at += 4 + (u.end - u.start);
    }
    return out;
  }

  /**
   * Ausgabe des Encoders (Annex B) wie MediaCodec in der App: SPS/PPS (NAL 7/8) als config mit
   * Startcodes, getrennt vom Bild. config = null, wenn das Bild keine trägt.
   */
  function splitConfig(bytes) {
    const units = nalUnits(bytes);
    const config = units.filter((u) => u.type === 7 || u.type === 8);
    if (!config.length) return { config: null, data: bytes };
    return { config: joinNals(bytes, config), data: joinNals(bytes, units.filter((u) => u.type !== 7 && u.type !== 8)) };
  }

  /** Codec-Name für WebCodecs aus dem SPS, z. B. „avc1.42c01e“; null ohne SPS. */
  function codecFromSps(bytes) {
    if (!bytes) return null;
    const sps = nalUnits(bytes).find((u) => u.type === 7 && u.end - u.start >= 4);
    if (!sps) return null;
    const hex = (v) => v.toString(16).padStart(2, '0');
    return `avc1.${hex(bytes[sps.start + 1])}${hex(bytes[sps.start + 2])}${hex(bytes[sps.start + 3])}`;
  }

  function concatBytes(a, b) {
    const out = new Uint8Array(a.length + b.length);
    out.set(a, 0);
    out.set(b, a.length);
    return out;
  }

  function sameBytes(a, b) {
    if (a === b) return true;
    if (!a || !b || a.length !== b.length) return false;
    for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
    return true;
  }

  // ---------------------------------------------------------------- Base64 (für Node und Browser)

  function toBase64(bytes) {
    if (typeof Buffer !== 'undefined') return Buffer.from(bytes.buffer, bytes.byteOffset, bytes.byteLength).toString('base64');
    let s = '';
    for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    return btoa(s);
  }

  function fromBase64(text) {
    if (typeof Buffer !== 'undefined') return new Uint8Array(Buffer.from(text, 'base64'));
    const bin = atob(text);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  return {
    ADPCM_HEADER,
    RATE,
    FRAME,
    QUIET_LEVEL,
    JITTER,
    VIDEO_HEADER,
    MAX_PACKET,
    MAX_FRAGMENTS,
    FLAG_KEYFRAME,
    FLAG_CONFIG,
    FLAG_SCREEN,
    SIGNAL,
    encoderState,
    adpcmEncode,
    adpcmDecode,
    audioPacket,
    meanLevel,
    isQuiet,
    JitterControl,
    JitterBuffer,
    splitFrame,
    parsePacket,
    isNewer,
    VideoReassembler,
    VideoDelayMonitor,
    VideoPlayout,
    PLAYOUT,
    syncFor,
    BitrateControl,
    screenProfile,
    screenSize,
    nalUnits,
    splitConfig,
    codecFromSps,
    concatBytes,
    sameBytes,
    toBase64,
    fromBase64,
  };
});
