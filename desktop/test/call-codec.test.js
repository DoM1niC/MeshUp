'use strict';

// Formate der Anrufe gegen die App: call_vectors.json kommt aus den Kotlin-Quellen
// (tools/call-vectors.js), dazu Abläufe, die es nur am Computer gibt.
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const test = require('node:test');
const assert = require('node:assert/strict');
const V = require('./call_vectors.json');
const C = require('../src/renderer/callcodec');

const bytes = (s) => new Uint8Array(Buffer.from(s, 'base64'));
const b64 = (b) => Buffer.from(b).toString('base64');

test('ADPCM: Blöcke, Encoderzustand und Dekodieren genau wie Adpcm.kt', () => {
  const a = V.adpcm;
  const pcm = Int16Array.from(a.pcm);
  const state = C.encoderState();
  a.blocks.forEach((block, i) => {
    const encoded = C.adpcmEncode(pcm.subarray(i * 320, i * 320 + 320), 320, state);
    assert.equal(b64(encoded), block, `Block ${i}`);
    const out = new Int16Array(320);
    assert.equal(C.adpcmDecode(encoded, 0, encoded.length, out), 320);
    assert.deepEqual(Array.from(out), a.decoded[i], `Dekodiert ${i}`);
  });
  assert.deepEqual([state.predictor, state.index], a.state);

  const odd = C.adpcmEncode(Int16Array.of(100, -200, 3000, -4000, 5), 5, { predictor: -1234, index: 17 });
  assert.equal(b64(odd), a.odd);
  const decode = (block, offset, length, size = 320) => {
    const out = new Int16Array(size);
    return Array.from(out.subarray(0, C.adpcmDecode(block, offset, length, out)));
  };
  const garbage = bytes(a.garbage);
  assert.deepEqual(decode(garbage, 0, garbage.length), a.garbageOut);
  const packet = bytes(a.packet);
  assert.deepEqual(decode(packet, 2, packet.length - 2), a.withOffset);
  const third = bytes(a.blocks[2]);
  assert.deepEqual(decode(third, 0, C.ADPCM_HEADER + 10), a.partial);
  const fifth = bytes(a.blocks[4]);
  assert.deepEqual(decode(fifth, 0, fifth.length, 7), a.small);
  assert.equal(C.adpcmDecode(bytes(a.blocks[1]), 0, 2, new Int16Array(320)), a.tooShort);
});

test('ADPCM: Sprache kommt brauchbar wieder heraus', () => {
  const state = C.encoderState();
  const decoded = [];
  const original = [];
  for (let b = 0; b < 10; b++) {
    const pcm = new Int16Array(320);
    for (let i = 0; i < 320; i++) {
      const t = (b * 320 + i) / 16000;
      pcm[i] = Math.round(9000 * Math.sin(2 * Math.PI * 300 * t) + 3000 * Math.sin(2 * Math.PI * 1100 * t));
    }
    const block = C.adpcmEncode(pcm, 320, state);
    assert.equal(block.length, 163);
    const out = new Int16Array(320);
    C.adpcmDecode(block, 0, block.length, out);
    original.push(...pcm);
    decoded.push(...out);
  }
  let signal = 0;
  let noise = 0;
  for (let i = 320; i < original.length; i++) {
    signal += original[i] ** 2;
    noise += (original[i] - decoded[i]) ** 2;
  }
  assert.ok(10 * Math.log10(signal / noise) > 20, 'Rauschabstand über 20 dB');
});

test('JitterControl: Vorlauf wächst, schrumpft und baut Überschuss ab wie in der App', () => {
  const j = new C.JitterControl();
  V.jitter.forEach((step, i) => {
    if (step[0] === 'p') {
      j.onPlayed(step[1]);
      assert.equal(j.target, step[2], `Schritt ${i}`);
    } else if (step[0] === 'u') {
      j.onUnderrun(step[1], step[2]);
      assert.equal(j.target, step[3], `Schritt ${i}`);
    } else {
      assert.equal(j.skip(step[1], step[2]), step[3], `Schritt ${i}`);
      assert.equal(j.target, step[4], `Schritt ${i}`);
      assert.equal(j.burstLimit, step[5], `Schritt ${i}`);
    }
  });
});

/** Tonpaket mit gleichbleibendem Wert (nach ADPCM ungefähr level). */
function tonePacket(seq, level, state = C.encoderState()) {
  return C.audioPacket(seq, C.adpcmEncode(new Int16Array(320).fill(level), 320, state));
}

test('Jitterpuffer: erst vorpuffern, dann der Reihe nach; Lücken verdecken, dann neu vorpuffern', () => {
  const jb = new C.JitterBuffer();
  const state = C.encoderState();
  let now = 1000;
  const take = () => {
    const f = jb.next(now);
    now += 20;
    return f;
  };
  jb.receive(tonePacket(0, 1000, state));
  jb.receive(tonePacket(1, 2000, state));
  assert.equal(take(), null, 'zwei Blöcke reichen noch nicht');
  jb.receive(tonePacket(2, 3000, state));
  const levels = [take(), take(), take()].map((f) => Math.round(C.meanLevel(f) / 100) * 100);
  assert.deepEqual(levels, [1000, 2000, 3000]);
  // Lücke: erst der letzte Block halb so laut, dann Stille, nach vier Fehlblöcken neu vorpuffern.
  const conceal = take();
  assert.ok(Math.abs(C.meanLevel(conceal) - 1500) < 60);
  assert.equal(take(), null);
  assert.equal(take(), null);
  assert.equal(take(), null);
  assert.equal(jb.primed, false);
  jb.receive(tonePacket(3, 4000, state));
  assert.equal(take(), null, 'nach dem Abriss wird wieder vorgepuffert');
  // Kurze Lücke: Vorlauf wächst um zwei Blöcke.
  assert.equal(jb.jitter.target, 5);
  for (let s = 4; s < 8; s++) jb.receive(tonePacket(s, 5000, state));
  assert.ok(take() !== null);
  assert.equal(jb.stats.concealed, 4);
});

test('Jitterpuffer: Altes nach Verbindungswechsel fällt weg, Überlauf der Nummer nicht', () => {
  const jb = new C.JitterBuffer();
  assert.ok(jb.receive(tonePacket(65534, 100)));
  assert.ok(jb.receive(tonePacket(65535, 100)));
  assert.ok(jb.receive(tonePacket(0, 100)), 'nach 65535 kommt 0');
  assert.ok(!jb.receive(tonePacket(65000, 100)), 'älteres Paket');
  assert.ok(jb.receive(tonePacket(0, 100)), 'gleiche Nummer bleibt (wie in der App)');
  assert.ok(!jb.receive(new Uint8Array(4)), 'zu kurz');
  assert.ok(!jb.receive(C.audioPacket(1, new Uint8Array(100))), 'kein ganzer 20-ms-Block');
  assert.equal(jb.queue.length, 4);
});

test('Jitterpuffer: nach einem Stoß nicht mehr als nötig und nie mehr als das Stoßlimit', () => {
  const jb = new C.JitterBuffer();
  for (let s = 0; s < 20; s++) jb.receive(tonePacket(s, 100 * (s + 1)));
  const first = jb.next(0);
  // Vorpuffern lässt nur die neuesten drei übrig; einer davon wird gespielt.
  assert.ok(Math.abs(C.meanLevel(first) - 1800) < 60);
  assert.equal(jb.queue.length, 2);
  for (let s = 20; s < 40; s++) jb.receive(tonePacket(s, 100));
  jb.next(20);
  assert.equal(jb.queue.length, jb.jitter.burstLimit - 1);
});

test('Videofragmente: Teilen und Lesen genau wie VideoPackets.kt', () => {
  for (const s of V.packets.split) {
    const f = s.frame;
    const frame = { ...f, timestampMs: f.ts, config: f.config === null ? null : bytes(f.config), data: bytes(f.data) };
    const packets = C.splitFrame(frame, s.maxPacket);
    assert.deepEqual(packets.map(b64), s.packets, s.name);
    for (const p of packets) assert.ok(p.length <= s.maxPacket);
  }
  assert.throws(() => C.splitFrame({ seq: 0, timestampMs: 0, keyframe: false, rotation: 0, width: 16, height: 16, config: null, data: new Uint8Array(1) }, 18));
  for (const [packet, expected] of V.packets.parse) {
    const p = C.parsePacket(bytes(packet));
    if (expected === null) {
      assert.equal(p, null, packet);
    } else {
      assert.equal(p.seq, expected.seq);
      assert.equal(p.timestampMs, expected.ts);
      assert.equal(p.flags, expected.flags);
      assert.equal(p.rotation, expected.rotation);
      assert.equal(p.index, expected.index);
      assert.equal(p.count, expected.count);
      assert.equal(p.width, expected.width);
      assert.equal(p.height, expected.height);
      assert.equal(p.keyframe, expected.keyframe);
      assert.equal(b64(p.payload), expected.payload);
    }
  }
  for (const [a, b, newer] of V.packets.isNewer) assert.equal(C.isNewer(a, b), newer, `${a} > ${b}`);
});

test('VideoReassembler: Reihenfolge, Lücken, Doppeltes, Veraltetes und Überlauf wie in der App', () => {
  let now = 0;
  const r = new C.VideoReassembler(() => now);
  V.reassembler.forEach((step, i) => {
    now = step.now;
    const label = `Schritt ${i} (${step.op} ${step.label || ''})`;
    if (step.op === 'accept') {
      const f = r.accept(bytes(step.packet));
      if (step.frame === null) {
        assert.equal(f, null, label);
      } else {
        assert.ok(f, label);
        assert.deepEqual(
          { seq: f.seq, ts: f.timestampMs, keyframe: f.keyframe, rotation: f.rotation, width: f.width, height: f.height, config: f.config && b64(f.config), data: b64(f.data) },
          step.frame,
          label,
        );
      }
    } else if (step.op === 'reset') {
      r.reset();
    } else {
      r.needKeyframe();
    }
    assert.equal(r.takeKeyframeRequest(), step.request, `${label}: Anforderung`);
  });
});

test('VideoDelayMonitor: Stau erkennen und höchstens alle zwei Sekunden melden', () => {
  let now = 0;
  const m = new C.VideoDelayMonitor(() => now);
  for (const step of V.delay) {
    if (step[0] === 'reset') {
      m.reset();
      continue;
    }
    now = step[0];
    assert.equal(m.onFrame(step[1]), step[2], `bei ${step[0]}`);
  }
  assert.ok(V.delay.some((s) => s[2] === true), 'Vektoren enthalten Meldungen');
});

test('Bitrate: senken, langsam wieder hoch, Schlüsselbild höchstens einmal pro Sekunde', () => {
  const rc = new C.BitrateControl(800000);
  assert.deepEqual(rc.adapt(1000), { changed: false, keyframe: false });
  rc.onRemoteSlow();
  assert.deepEqual(rc.adapt(10000), { changed: true, keyframe: false });
  assert.equal(rc.bitrate, 560000);
  rc.onRemoteSlow();
  assert.equal(rc.adapt(10200).changed, false, 'höchstens alle 500 ms senken');
  assert.equal(rc.bitrate, 560000);
  for (let t = 10600; t < 14000; t += 500) assert.ok(rc.lower(t));
  assert.equal(rc.bitrate, 200000, 'nie unter ein Viertel des Profils');
  const loweredAt = rc.lastLowerAt;
  assert.equal(rc.adapt(loweredAt + 4000).changed, false, 'erst nach mehr als 4 s ohne Senken');
  assert.ok(rc.adapt(loweredAt + 4001).changed);
  assert.equal(rc.bitrate, 230000);
  assert.equal(rc.adapt(loweredAt + 6001).changed, false, 'dann nur alle 2 s');
  assert.ok(rc.adapt(loweredAt + 6002).changed);
  assert.equal(rc.bitrate, 264500);
  let t = loweredAt + 6002;
  while (rc.bitrate < 800000) {
    t += 2001;
    rc.adapt(t);
  }
  assert.equal(rc.bitrate, 800000, 'bis zum Profilwert, nicht darüber');

  rc.requestKeyframe();
  assert.equal(rc.adapt(50000).keyframe, true);
  rc.requestKeyframe();
  assert.equal(rc.adapt(50500).keyframe, false);
  assert.equal(rc.adapt(51000).keyframe, true, 'aufgeschoben, nicht vergessen');
  rc.lower(60000);
  rc.onNewPath();
  assert.deepEqual(rc.adapt(60001), { changed: true, keyframe: true });
  assert.equal(rc.bitrate, 800000);
  rc.setProfile(350000);
  assert.equal(rc.bitrate, 350000);
});

test('Geteilter Bildschirm: Flag Bit 2 im Kopf, gelesen und beim Zusammensetzen erhalten', () => {
  const config = Uint8Array.of(0, 0, 0, 1, 0x67, 0x42, 0xc0, 0x1e, 0, 0, 0, 1, 0x68, 0xce);
  const data = Uint8Array.from({ length: 40000 }, (_, i) => (i * 13) & 0xff);
  const frame = { seq: 7, timestampMs: 1234, keyframe: true, rotation: 0, width: 1280, height: 720, config, data, screen: true };
  const packets = C.splitFrame(frame, 16 * 1024);
  assert.equal(packets.length, 3);
  for (const p of packets) {
    assert.equal(p[8], C.FLAG_KEYFRAME | C.FLAG_CONFIG | C.FLAG_SCREEN, 'Flags wie VideoPackets.split');
    assert.equal(p[9], 0, 'Drehung 0');
    const parsed = C.parsePacket(p);
    assert.equal(parsed.screen, true);
    assert.equal(parsed.width, 1280);
    assert.equal(parsed.height, 720);
  }
  // Ohne screen bleibt das Bit frei (wie bisher und wie in der App).
  assert.equal(C.splitFrame({ ...frame, screen: false })[0][8], C.FLAG_KEYFRAME | C.FLAG_CONFIG);
  assert.equal(C.splitFrame({ ...frame, keyframe: false, config: null })[0][8], C.FLAG_SCREEN);
  const r = new C.VideoReassembler(() => 0);
  const out = packets.reverse().map((p) => r.accept(p)).filter(Boolean);
  assert.equal(out.length, 1);
  assert.equal(out[0].screen, true);
  assert.deepEqual(out[0].config, config);
  assert.deepEqual(out[0].data, data);
  // Ein Fragment mit anderen Flags gehört nicht zum selben Bild (VideoReassembler.matches).
  const mixed = C.splitFrame({ ...frame, seq: 8, keyframe: false, config: null }, 16 * 1024);
  const camera = C.splitFrame({ ...frame, seq: 8, keyframe: false, config: null, screen: false }, 16 * 1024);
  assert.equal(r.accept(mixed[0]), null);
  assert.equal(r.accept(camera[1]), null);
  assert.equal(r.accept(camera[2]), null);
  assert.equal(r.accept(mixed[1]), null);
  assert.ok(r.accept(mixed[2]), 'nur passende Fragmente ergeben das Bild');
});

test('Bildschirm-Profil aus dem Kamera-Profil und Größe wie VideoProfile.screen/screenSize', () => {
  const FAST = { width: 640, height: 480, fps: 24, bitrate: 800000, maxPacket: 49152 };
  const RELAY = { width: 480, height: 360, fps: 20, bitrate: 350000, maxPacket: 16384 };
  const GROUP = { width: 480, height: 360, fps: 20, bitrate: 450000, maxPacket: 49152 };
  const GROUP_RELAY = { width: 320, height: 240, fps: 15, bitrate: 200000, maxPacket: 16384 };
  assert.deepEqual(C.screenProfile(FAST), { width: 1280, height: 1280, fps: 12, bitrate: 1200000, maxPacket: 49152 });
  assert.deepEqual(C.screenProfile(RELAY), { width: 960, height: 960, fps: 8, bitrate: 600000, maxPacket: 16384 });
  assert.deepEqual(C.screenProfile(GROUP), { width: 960, height: 960, fps: 8, bitrate: 600000, maxPacket: 49152 });
  assert.deepEqual(C.screenProfile(GROUP_RELAY), { width: 720, height: 720, fps: 6, bitrate: 300000, maxPacket: 16384 });
  // Seitenverhältnis der Quelle, längere Seite begrenzt, Kanten auf Vielfache von 16 abgerundet.
  assert.deepEqual(C.screenSize(2560, 1440, 1280), { width: 1280, height: 720 });
  assert.deepEqual(C.screenSize(1920, 1080, 960), { width: 960, height: 528 });
  assert.deepEqual(C.screenSize(1366, 768, 1280), { width: 1280, height: 704 });
  assert.deepEqual(C.screenSize(1080, 2400, 720), { width: 320, height: 720 });
  assert.deepEqual(C.screenSize(800, 450, 1280), { width: 800, height: 448 }, 'kleiner als das Profil: nicht vergrößern');
  assert.deepEqual(C.screenSize(1280, 720, 720), { width: 720, height: 400 });
  assert.deepEqual(C.screenSize(3000, 20, 1280), { width: 1280, height: 16 }, 'mindestens 16');
});

test('H.264: SPS/PPS als config abtrennen und Codec-Name aus dem SPS', () => {
  const sps = [0x67, 0x42, 0xc0, 0x1e, 0xda, 0x02, 0x80];
  const pps = [0x68, 0xce, 0x3c, 0x80];
  const idr = [0x65, 0x88, 0x84, 0x00, 0x33];
  const idr2 = [0x65, 0x00, 0xa1];
  const stream = Uint8Array.from([0, 0, 0, 1, 0x09, 0xf0, 0, 0, 0, 1, ...sps, 0, 0, 1, ...pps, 0, 0, 0, 1, ...idr, 0, 0, 1, ...idr2]);
  const units = C.nalUnits(stream);
  assert.deepEqual(units.map((u) => u.type), [9, 7, 8, 5, 5]);
  const { config, data } = C.splitConfig(stream);
  assert.deepEqual(Array.from(config), [0, 0, 0, 1, ...sps, 0, 0, 0, 1, ...pps]);
  assert.deepEqual(Array.from(data), [0, 0, 0, 1, 0x09, 0xf0, 0, 0, 0, 1, ...idr, 0, 0, 0, 1, ...idr2]);
  assert.equal(C.codecFromSps(config), 'avc1.42c01e');
  assert.equal(C.codecFromSps(data), null);
  const delta = Uint8Array.from([0, 0, 0, 1, 0x41, 0x9a, 0x02]);
  assert.deepEqual(C.splitConfig(delta), { config: null, data: delta });
  assert.ok(C.sameBytes(C.concatBytes(Uint8Array.of(1), Uint8Array.of(2, 3)), Uint8Array.of(1, 2, 3)));
});

test('Base64 hin und zurück', () => {
  const b = Uint8Array.from({ length: 70000 }, (_, i) => (i * 7) & 0xff);
  assert.deepEqual(C.fromBase64(C.toBase64(b)), b);
  assert.deepEqual(C.fromBase64(C.toBase64(b.subarray(5, 9))), b.subarray(5, 9));
});

/**
 * callvideo.js ist ein Skript der Oberfläche (WebCodecs); hier mit nachgebautem VideoDecoder, der
 * jedes Bild sofort „dekodiert“. decoders sammelt die angelegten Decoder.
 */
function loadVideo() {
  const decoders = [];
  class FakeDecoder {
    constructor({ output }) {
      this.output = output;
      this.state = 'unconfigured';
      this.decodeQueueSize = 0;
      this.chunks = [];
      decoders.push(this);
    }

    configure(config) {
      this.config = config;
      this.state = 'configured';
    }

    decode(chunk) {
      this.chunks.push(chunk);
      this.output({ timestamp: chunk.timestamp, displayWidth: this.config.codedWidth, displayHeight: this.config.codedHeight, close() {} });
    }

    close() {
      this.state = 'closed';
    }
  }
  const context = vm.createContext({
    MeshCallCodec: C,
    performance,
    console,
    setInterval,
    clearInterval,
    window: {},
    VideoDecoder: FakeDecoder,
    EncodedVideoChunk: class {
      constructor(init) {
        Object.assign(this, init);
      }
    },
  });
  const code = fs.readFileSync(path.join(__dirname, '..', 'src', 'renderer', 'callvideo.js'), 'utf8');
  return { MV: vm.runInContext(`${code}\nMeshVideoCall`, context), decoders };
}

/** Objekte aus dem vm-Kontext haben einen eigenen Prototyp – für deepEqual in einfache umwandeln. */
const plain = (x) => JSON.parse(JSON.stringify(x));

test('Gruppen-Video: je Absender eigene Nummernfolge, eigener Decoder, Signale an genau diesen Absender', () => {
  const { MV, decoders } = loadVideo();
  const signals = [];
  const changes = [];
  const call = new MV.VideoCall({ sendFrame: () => {}, sendSignal: (key, type) => signals.push([key, type]), onChange: (key) => changes.push(key), onError: () => {}, onScreenEnded: () => {} });
  const config = Uint8Array.of(0, 0, 0, 1, 0x67, 0x42, 0xc0, 0x1e, 0xda, 0, 0, 0, 1, 0x68, 0xce);
  const packet = (seq, { keyframe = false, screen = false, width = 640, height = 480 } = {}) =>
    C.splitFrame({ seq, timestampMs: seq * 50, keyframe, rotation: screen ? 0 : 90, width, height, config: keyframe ? config : null, data: Uint8Array.of(0, 0, 0, 1, keyframe ? 0x65 : 0x41, seq & 0xff), screen })[0];
  // Zeichenfläche schon vor dem ersten Fragment hinterlegt (Kachel steht, Bild kommt noch).
  const canvas = { isConnected: false };
  call.attachCanvas('a1', canvas);
  // Beide Absender zählen ab 0 – gemischt angekommen stört das niemanden.
  for (let seq = 0; seq < 3; seq++) {
    call.receive('a1', packet(seq, { keyframe: seq === 0 }));
    call.receive('b2', packet(seq, { keyframe: seq === 0 }));
  }
  const a = call.receiver('a1');
  const b = call.receiver('b2');
  assert.equal(a.canvas, canvas, 'Fläche aus attachCanvas');
  assert.equal(b.canvas, null);
  assert.equal(decoders.length, 2, 'ein Decoder je Absender');
  assert.deepEqual([a.stats.framesIn, a.stats.decoded, b.stats.framesIn, b.stats.decoded], [3, 3, 3, 3]);
  assert.deepEqual(plain(a.remote), { width: 640, height: 480, rotation: 90, screen: false });
  assert.deepEqual(signals, []);
  assert.deepEqual(changes, ['a1', 'b2']);
  // Lücke nur bei b2: Schlüsselbild genau dort anfordern, a1 läuft weiter.
  call.receive('b2', packet(4));
  call.receive('a1', packet(3));
  call.receive('a1', packet(4));
  assert.deepEqual(signals, [['b2', C.SIGNAL.KEYFRAME]]);
  assert.equal(a.stats.decoded, 5);
  assert.equal(b.stats.decoded, 3);
  call.receive('b2', packet(5, { keyframe: true }));
  assert.equal(b.stats.decoded, 4, 'mit dem Schlüsselbild geht es weiter');
  // a1 teilt jetzt den Bildschirm: neues Bild mit Flag – angezeigt wird es eingepasst.
  call.receive('a1', packet(5, { keyframe: true, screen: true, width: 1280, height: 720 }));
  assert.deepEqual(plain(a.remote), { width: 1280, height: 720, rotation: 0, screen: true });
  assert.equal(decoders.length, 3, 'neue Größe: neuer Decoder');
  // Kamera aus: Bild weg, danach neu mit einem Schlüsselbild, ohne nachzufragen; gegangen: Empfänger weg.
  call.remoteStopped('a1');
  assert.equal(a.remote, null);
  assert.equal(decoders[2].state, 'closed');
  call.receive('a1', packet(6, { keyframe: true }));
  assert.equal(a.stats.decoded, 7);
  assert.deepEqual(signals, [['b2', C.SIGNAL.KEYFRAME]]);
  call.drop('b2');
  assert.equal(call.receiver('b2'), null);
  assert.equal(decoders[1].state, 'closed');
  call.release();
  assert.ok(decoders.every((d) => d.state === 'closed'));
});

test('Bildschirm-Encoder: Größe aus der Aufnahme, mittiger Ausschnitt, Vorgaben für getDisplayMedia', () => {
  const { MV } = loadVideo();
  const p = C.screenProfile({ width: 480, height: 360, fps: 20, bitrate: 450000, maxPacket: 49152 });
  assert.deepEqual(plain(MV.screenEncodeSize({ x: 0, y: 0, width: 1280, height: 720 }, p)), { width: 960, height: 528, rect: { x: 0, y: 8, width: 1280, height: 704 } });
  assert.deepEqual(plain(MV.screenEncodeSize({ x: 0, y: 0, width: 960, height: 540 }, p)), { width: 960, height: 528, rect: { x: 0, y: 6, width: 960, height: 528 } });
  assert.deepEqual(plain(MV.screenEncodeSize({ x: 0, y: 0, width: 1280, height: 720 }, C.screenProfile({ width: 640, height: 480 })).rect), { x: 0, y: 0, width: 1280, height: 720 });
  assert.equal(MV.screenEncodeSize({ x: 0, y: 0, width: 0, height: 720 }, p), null);
  assert.deepEqual(plain(MV.screenConstraints({ width: 320, height: 240, fps: 15, bitrate: 200000, maxPacket: 16384 })), { video: { width: { max: 720 }, height: { max: 720 }, frameRate: { max: 6 } }, audio: false });
  // Kamera unverändert: in das Profil eingepasst, mittiger Ausschnitt im selben Seitenverhältnis.
  assert.deepEqual(plain(MV.encodeSize({ x: 0, y: 0, width: 640, height: 480 }, { width: 480, height: 360 })), { width: 480, height: 352, rect: { x: 0, y: 6, width: 640, height: 468 } });
});

test('VideoPlayout: gleichmäßige Ankunft sofort, schwankende im Takt der Aufnahme (wie VideoPlayoutTest.kt)', () => {
  const steady = new C.VideoPlayout();
  for (let i = 0; i < 50; i++) assert.equal(steady.dueAt(i * 40, 1000 + i * 40), 1000 + i * 40);
  assert.equal(steady.delay, 0);

  const p = new C.VideoPlayout();
  const wobble = [0, 60, 10, 50, 0, 30, 60, 5, 40, 20];
  const due = [];
  for (let i = 0; i < 100; i++) due.push(p.dueAt(i * 40, 1000 + i * 40 + wobble[i % wobble.length]));
  const steps = due.slice(20).slice(1).map((d, i) => d - due[20 + i]);
  assert.ok(steps.every((s) => s >= 38 && s <= 42), String(steps));
  assert.equal(p.delay, 60);

  const capped = new C.VideoPlayout(150);
  capped.dueAt(0, 1000);
  capped.dueAt(40, 1440);
  assert.equal(capped.delay, 150);
  let t = 80;
  for (; t < 3600; t += 40) capped.dueAt(t, 1000 + t);
  const before = capped.delay;
  capped.dueAt(t, 1000 + t);
  assert.ok(before < 150);
  assert.equal(capped.delay, before - C.PLAYOUT.DECAY_PER_FRAME_MS);

  const late = new C.VideoPlayout(50);
  late.dueAt(0, 1000);
  assert.equal(late.dueAt(40, 1340), 1340);

  const jump = new C.VideoPlayout();
  jump.dueAt(0, 1000);
  jump.dueAt(40, 1100);
  assert.equal(jump.dueAt(0, 5000), 5000);
  assert.equal(jump.delay, 0);
});

test('VideoPlayout: Bild wartet auf seinen Ton (Lippensynchronität, wie VideoPlayoutTest.kt)', () => {
  assert.equal(C.syncFor(200), 140);
  assert.equal(C.syncFor(60), 0);
  assert.equal(C.syncFor(2000), C.PLAYOUT.MAX_SYNC_MS);
  const p = new C.VideoPlayout();
  for (let i = 0; i < 20; i++) {
    const arrival = 1000 + i * 40;
    assert.equal(p.dueAt(i * 40, arrival, 140), arrival + 140);
  }
  // Schwankung größer als der Tonvorlauf: die zählt, nicht beides zusammen.
  const q = new C.VideoPlayout();
  q.dueAt(0, 1000, 20);
  assert.equal(q.dueAt(40, 1140, 20), 1140);
  assert.equal(q.dueAt(80, 1080, 20), 1180);
});
