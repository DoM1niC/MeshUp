'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const oggopus = require('../src/gateway/oggopus');

/** Ogg-Seite wie ein Muxer sie schreibt (ganze Pakete, CRC wie in Ogg). */
function page(packets, { serial = 0x1234, seq, granule, flags = 0 }) {
  const lacing = [];
  for (const p of packets) {
    let n = p.length;
    while (n >= 255) {
      lacing.push(255);
      n -= 255;
    }
    lacing.push(n);
  }
  const head = Buffer.alloc(27 + lacing.length);
  head.write('OggS', 0);
  head[5] = flags;
  head.writeBigInt64LE(BigInt(granule), 6);
  head.writeUInt32LE(serial, 14);
  head.writeUInt32LE(seq, 18);
  head[26] = lacing.length;
  Buffer.from(lacing).copy(head, 27);
  const out = Buffer.concat([head, ...packets]);
  out.writeUInt32LE(oggopus.crc32(out), 22);
  return out;
}

function opusHead(preSkip = 312) {
  const h = Buffer.alloc(19);
  h.write('OpusHead', 0);
  h[8] = 1;
  h[9] = 1;
  h.writeUInt16LE(preSkip, 10);
  h.writeUInt32LE(48000, 12);
  return h;
}

function opusTags() {
  const vendor = Buffer.from('libopus');
  const t = Buffer.alloc(8 + 4 + vendor.length + 4);
  t.write('OpusTags', 0);
  t.writeUInt32LE(vendor.length, 8);
  vendor.copy(t, 12);
  return t;
}

/** n Opus-Pakete à 20 ms (TOC: Konfiguration 15 = Hybrid 20 ms, ein Rahmen) mit unterscheidbarem Inhalt. */
function voicePackets(n) {
  return Array.from({ length: n }, (_, i) => Buffer.from([15 << 3, i & 0xff, (i >> 8) & 0xff, 0xaa]));
}

/** So schreibt Androids MediaRecorder: ein Paket je Seite, Granule ein Paket zu früh, kein EOS. */
function androidOgg(packets) {
  const pages = [page([opusHead()], { seq: 0, granule: 0, flags: 0x02 }), page([opusTags()], { seq: 1, granule: 0 })];
  packets.forEach((p, i) => pages.push(page([p], { seq: i + 2, granule: i * 960 })));
  return Buffer.concat(pages);
}

/** Seiten lesen und dabei die CRC prüfen. */
function readPages(buf) {
  const pages = [];
  let i = 0;
  while (i < buf.length) {
    assert.equal(buf.toString('latin1', i, i + 4), 'OggS');
    const nseg = buf[i + 26];
    const lacing = [...buf.subarray(i + 27, i + 27 + nseg)];
    const size = lacing.reduce((a, b) => a + b, 0);
    const raw = Buffer.from(buf.subarray(i, i + 27 + nseg + size));
    const crc = raw.readUInt32LE(22);
    raw.writeUInt32LE(0, 22);
    assert.equal(oggopus.crc32(raw), crc, 'CRC der Seite');
    const body = buf.subarray(i + 27 + nseg, i + 27 + nseg + size);
    const packets = [];
    let off = 0;
    let cur = 0;
    for (const s of lacing) {
      cur += s;
      if (s < 255) {
        packets.push(body.subarray(off, off + cur));
        off += cur;
        cur = 0;
      }
    }
    pages.push({ flags: buf[i + 5], granule: Number(buf.readBigInt64LE(i + 6)), seq: buf.readUInt32LE(i + 18), packets });
    i += 27 + nseg + size;
  }
  return pages;
}

test('Android-Aufnahme wird ein sauberes Ogg Opus (RFC 7845) mit denselben Paketen', () => {
  const packets = voicePackets(120); // 2,4 s
  const fixed = oggopus.remux(androidOgg(packets));
  const pages = readPages(fixed);
  // OpusHead allein auf der ersten Seite (BOS), OpusTags auf der zweiten, beide mit Granule 0.
  assert.equal(pages[0].flags, oggopus.FLAG_BOS);
  assert.equal(pages[0].packets.length, 1);
  assert.equal(pages[0].packets[0].toString('latin1', 0, 8), 'OpusHead');
  assert.equal(pages[1].granule, 0);
  assert.equal(pages[1].packets[0].toString('latin1', 0, 8), 'OpusTags');
  const audio = pages.slice(2);
  // Höchstens eine Sekunde je Seite, Granule = Samples bis zum Ende der Seite, EOS nur auf der letzten.
  assert.deepEqual(audio.map((p) => p.packets.length), [50, 50, 20]);
  assert.deepEqual(audio.map((p) => p.granule), [48000, 96000, 115200]);
  assert.deepEqual(audio.map((p) => p.flags), [0, 0, oggopus.FLAG_EOS]);
  assert.deepEqual(pages.map((p) => p.seq), pages.map((_, i) => i));
  // Die Opus-Pakete selbst sind unverändert und in derselben Reihenfolge.
  assert.deepEqual(audio.flatMap((p) => p.packets).map((p) => p.toString('hex')), packets.map((p) => p.toString('hex')));
  assert.equal(oggopus.durationMs(fixed), Math.round(((120 * 960 - 312) * 1000) / 48000));
});

test('eine echte Kürzung am Ende bleibt erhalten', () => {
  const packets = voicePackets(10);
  const pages = [page([opusHead()], { seq: 0, granule: 0, flags: 0x02 }), page([opusTags()], { seq: 1, granule: 0 })];
  pages.push(page(packets, { seq: 2, granule: 10 * 960 - 100, flags: 0x04 }));
  const out = readPages(oggopus.remux(Buffer.concat(pages)));
  assert.equal(out.at(-1).granule, 10 * 960 - 100);
  assert.equal(out.at(-1).flags, oggopus.FLAG_EOS);
});

test('Paketdauer nach dem TOC-Byte', () => {
  assert.equal(oggopus.packetSamples(Buffer.from([15 << 3])), 960); // Hybrid 20 ms
  assert.equal(oggopus.packetSamples(Buffer.from([1 << 3])), 960); // SILK 20 ms
  assert.equal(oggopus.packetSamples(Buffer.from([3 << 3])), 2880); // SILK 60 ms
  assert.equal(oggopus.packetSamples(Buffer.from([(31 << 3) | 1])), 1920); // CELT 20 ms, zwei Rahmen
  assert.equal(oggopus.packetSamples(Buffer.from([(16 << 3) | 3, 4])), 480); // CELT 2,5 ms, vier Rahmen
  assert.equal(oggopus.packetSamples(Buffer.alloc(0)), 0);
});

test('was kein Ogg Opus ist, bleibt unverändert', () => {
  const junk = Buffer.from('keine Sprachnachricht');
  assert.equal(oggopus.remux(junk), junk);
  const truncated = androidOgg(voicePackets(5)).subarray(0, 120);
  assert.equal(oggopus.remux(truncated), truncated);
  // Ogg Vorbis o. Ä.: anderer Kopf.
  const vorbis = Buffer.concat([page([Buffer.from('\x01vorbis-kopf')], { seq: 0, granule: 0, flags: 2 }), page([Buffer.from('x')], { seq: 1, granule: 0 }), page([Buffer.from('y')], { seq: 2, granule: 1 })]);
  assert.equal(oggopus.remux(vorbis), vorbis);
  assert.equal(oggopus.durationMs(junk), null);
});

test('bereits saubere Datei bleibt gleichwertig (zweimal umpacken ändert nichts mehr)', () => {
  const once = oggopus.remux(androidOgg(voicePackets(75)));
  assert.ok(oggopus.remux(once).equals(once));
});
