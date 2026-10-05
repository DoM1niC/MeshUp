'use strict';

/**
 * Sprachnachrichten als sauberes Ogg Opus (RFC 7845), bevor sie ins Netz gehen.
 *
 * Androids MediaRecorder (OutputFormat.OGG, AudioEncoder.OPUS) – so nimmt MeshUp auf – schreibt ein Ogg, das strenge
 * Abspieler ablehnen: ein Opus-Paket je Seite, die Granule-Position jeder Seite um ein Paket zu früh (die erste Audioseite
 * steht auf 0, obwohl sie schon 20 ms trägt) und kein Ende-Kennzeichen (EOS) auf der letzten Seite. Android und Chromium
 * spielen das ab, WhatsApp auf dem iPhone nicht.
 *
 * remux packt die Opus-Pakete unverändert in neue Seiten – nichts wird neu kodiert: OpusHead allein auf der ersten Seite
 * (BOS), OpusTags danach, Audio mit bis zu einer Sekunde je Seite, Granule-Position = Samples bis zum Ende des letzten
 * Pakets der Seite (gezählt ab Anfang samt pre-skip, wie RFC 7845 §4 es verlangt), EOS auf der letzten Seite. Eine echte
 * Kürzung am Ende (letzte Granule-Position mitten im letzten Paket) bleibt erhalten. Was kein einzelner Opus-Strom ist
 * oder sich nicht lesen lässt, kommt unverändert zurück.
 */

const CAPTURE = Buffer.from('OggS');
const HEADER = 27;
const FLAG_CONTINUED = 0x01;
const FLAG_BOS = 0x02;
const FLAG_EOS = 0x04;
/** Höchstens so viele Samples (48 kHz) Audio je Seite – wie opusenc (eine Sekunde). */
const MAX_PAGE_SAMPLES = 48000;
const MAX_SEGMENTS = 255;

/** CRC-32 von Ogg: Polynom 0x04C11DB7, ohne Spiegelung, Startwert 0, ohne Abschluss-XOR. */
const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let r = i << 24;
    for (let k = 0; k < 8; k++) r = r & 0x80000000 ? (r << 1) ^ 0x04c11db7 : r << 1;
    t[i] = r >>> 0;
  }
  return t;
})();

function crc32(buf) {
  let crc = 0;
  for (let i = 0; i < buf.length; i++) crc = ((crc << 8) ^ CRC_TABLE[((crc >>> 24) ^ buf[i]) & 0xff]) >>> 0;
  return crc;
}

/** Seiten eines Ogg-Stroms; null, wenn er sich nicht sauber lesen lässt. */
function readPages(buf) {
  const pages = [];
  let i = 0;
  while (i < buf.length) {
    if (i + HEADER > buf.length || !buf.subarray(i, i + 4).equals(CAPTURE) || buf[i + 4] !== 0) return null;
    const nseg = buf[i + 26];
    const bodyStart = i + HEADER + nseg;
    if (bodyStart > buf.length) return null;
    const segments = buf.subarray(i + HEADER, bodyStart);
    let size = 0;
    for (const s of segments) size += s;
    if (bodyStart + size > buf.length) return null;
    pages.push({
      flags: buf[i + 5],
      granule: buf.readBigInt64LE(i + 6),
      serial: buf.readUInt32LE(i + 14),
      segments,
      body: buf.subarray(bodyStart, bodyStart + size),
    });
    i = bodyStart + size;
  }
  return pages;
}

/** Pakete aus den Seiten (Lacing über Seitengrenzen hinweg); null bei einem angefangenen Paket am Ende. */
function readPackets(pages) {
  const packets = [];
  let parts = [];
  for (const p of pages) {
    let offset = 0;
    for (const s of p.segments) {
      parts.push(p.body.subarray(offset, offset + s));
      offset += s;
      if (s < 255) {
        packets.push(Buffer.concat(parts));
        parts = [];
      }
    }
  }
  return parts.length ? null : packets;
}

/** Samples (48 kHz) eines Opus-Pakets nach seinem TOC-Byte (RFC 6716 §3.1); 0, wenn es keins ist. */
function packetSamples(packet) {
  if (packet.length < 1) return 0;
  const toc = packet[0];
  const config = toc >> 3;
  let frame;
  if (config < 12) frame = [480, 960, 1920, 2880][config & 3]; // SILK: 10, 20, 40, 60 ms
  else if (config < 16) frame = config & 1 ? 960 : 480; // Hybrid: 10, 20 ms
  else frame = [120, 240, 480, 960][config & 3]; // CELT: 2,5 / 5 / 10 / 20 ms
  const code = toc & 3;
  let frames;
  if (code === 0) frames = 1;
  else if (code < 3) frames = 2;
  else {
    if (packet.length < 2) return 0;
    frames = packet[1] & 0x3f;
  }
  return frame * frames;
}

/** Eine Ogg-Seite mit diesen Paketen (jedes ganz auf dieser Seite). */
function writePage(packets, { serial, seq, granule, flags }) {
  const lacing = [];
  for (const p of packets) {
    let n = p.length;
    while (n >= 255) {
      lacing.push(255);
      n -= 255;
    }
    lacing.push(n);
  }
  const head = Buffer.alloc(HEADER + lacing.length);
  CAPTURE.copy(head, 0);
  head[4] = 0;
  head[5] = flags;
  head.writeBigInt64LE(BigInt(granule), 6);
  head.writeUInt32LE(serial, 14);
  head.writeUInt32LE(seq, 18);
  head.writeUInt32LE(0, 22);
  head[26] = lacing.length;
  Buffer.from(lacing).copy(head, HEADER);
  const page = Buffer.concat([head, ...packets]);
  page.writeUInt32LE(crc32(page), 22);
  return page;
}

function segmentsOf(packet) {
  return Math.floor(packet.length / 255) + 1;
}

/**
 * Ogg Opus neu verpackt (siehe oben); bei allem, was kein lesbarer, einzelner Opus-Strom ist, [input] unverändert.
 * Pakete, die nicht auf eine Seite passen (über 255 Segmente), kommen in der Praxis bei Sprache nicht vor – dann ebenfalls
 * unverändert.
 */
function remux(input) {
  const buf = Buffer.isBuffer(input) ? input : Buffer.from(input || []);
  try {
    const pages = readPages(buf);
    if (!pages || pages.length < 3) return input;
    const serial = pages[0].serial;
    if (pages.some((p) => p.serial !== serial)) return input;
    const packets = readPackets(pages);
    if (!packets || packets.length < 3) return input;
    const [head, tags, ...audio] = packets;
    if (head.length < 19 || !head.subarray(0, 8).equals(Buffer.from('OpusHead'))) return input;
    if (!tags.subarray(0, 8).equals(Buffer.from('OpusTags'))) return input;
    if ([head, tags, ...audio].some((p) => segmentsOf(p) > MAX_SEGMENTS)) return input;
    const samples = audio.map(packetSamples);
    if (samples.some((n) => n <= 0)) return input;
    const total = samples.reduce((a, b) => a + b, 0);
    // Echte Kürzung am Ende: die letzte Granule-Position liegt mitten im letzten Paket.
    const last = Number(pages[pages.length - 1].granule);
    const end = last > total - samples[samples.length - 1] && last < total ? last : total;

    const out = [];
    let seq = 0;
    out.push(writePage([head], { serial, seq: seq++, granule: 0, flags: FLAG_BOS }));
    out.push(writePage([tags], { serial, seq: seq++, granule: 0, flags: 0 }));
    let page = [];
    let segs = 0;
    let pageSamples = 0;
    let done = 0;
    const flush = (isLast) => {
      out.push(writePage(page, { serial, seq: seq++, granule: isLast ? end : done, flags: isLast ? FLAG_EOS : 0 }));
      page = [];
      segs = 0;
      pageSamples = 0;
    };
    audio.forEach((p, k) => {
      const s = segmentsOf(p);
      if (page.length && (segs + s > MAX_SEGMENTS || pageSamples + samples[k] > MAX_PAGE_SAMPLES)) flush(false);
      page.push(p);
      segs += s;
      pageSamples += samples[k];
      done += samples[k];
    });
    flush(true);
    return Buffer.concat(out);
  } catch {
    return input;
  }
}

/** Dauer in ms nach den Paketen (ohne pre-skip); null, wenn es kein lesbares Ogg Opus ist. */
function durationMs(input) {
  const buf = Buffer.isBuffer(input) ? input : Buffer.from(input || []);
  const pages = readPages(buf);
  const packets = pages && readPackets(pages);
  if (!packets || packets.length < 3 || !packets[0].subarray(0, 8).equals(Buffer.from('OpusHead'))) return null;
  const preSkip = packets[0].readUInt16LE(10);
  const total = packets.slice(2).reduce((a, p) => a + packetSamples(p), 0);
  return Math.max(0, Math.round(((total - preSkip) * 1000) / 48000));
}

module.exports = { remux, durationMs, packetSamples, crc32, FLAG_BOS, FLAG_EOS, FLAG_CONTINUED };
