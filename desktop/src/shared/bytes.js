'use strict';

/**
 * Bytes für den Code, den Computer (Node/Electron) und Browser teilen (noise.js, link.js, relay.js).
 * Gearbeitet wird mit Uint8Array; unter Node kommen Buffer heraus (Buffer ist ein Uint8Array), damit
 * vorhandene Aufrufer weiter .toString('hex'), .equals() usw. nutzen können. Im Browser gibt es kein
 * Buffer – dort bleibt es bei Uint8Array.
 */
const NodeBuffer = typeof Buffer === 'function' ? Buffer : null;
const encoder = new TextEncoder();
const decoder = new TextDecoder();

/** Uint8Array (ohne Kopie) als Buffer unter Node, sonst unverändert. */
function wrap(u8) {
  if (!NodeBuffer || NodeBuffer.isBuffer(u8)) return u8;
  return NodeBuffer.from(u8.buffer, u8.byteOffset, u8.byteLength);
}

/** Neues, mit Nullen gefülltes Array. */
function alloc(n) {
  return wrap(new Uint8Array(n));
}

/** Kopie. */
function copy(bytes) {
  return wrap(new Uint8Array(bytes));
}

function concat(list) {
  let n = 0;
  for (const b of list) n += b.length;
  const out = new Uint8Array(n);
  let offset = 0;
  for (const b of list) {
    out.set(b, offset);
    offset += b.length;
  }
  return wrap(out);
}

function utf8(text) {
  return wrap(encoder.encode(String(text)));
}

function text(bytes) {
  return decoder.decode(bytes);
}

function hex(bytes) {
  let s = '';
  for (const b of bytes) s += b.toString(16).padStart(2, '0');
  return s;
}

function fromHex(s) {
  const str = String(s);
  if (str.length % 2 || /[^0-9a-f]/i.test(str)) throw new Error('Ungültiges Hex');
  const out = new Uint8Array(str.length / 2);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(str.slice(i * 2, i * 2 + 2), 16);
  return wrap(out);
}

const B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
const B64_INDEX = new Int16Array(128).fill(-1);
for (let i = 0; i < B64.length; i++) B64_INDEX[B64.charCodeAt(i)] = i;

/**
 * Base64 – Dateien gehen in Stücken von 1 MiB als Base64 durch die Verbindung, darum schnell: unter Node über
 * Buffer, im Browser über btoa in Blöcken.
 */
function base64(data) {
  if (NodeBuffer) return wrap(data).toString('base64');
  let binary = '';
  for (let i = 0; i < data.length; i += 0x8000) binary += String.fromCharCode.apply(null, data.subarray(i, i + 0x8000));
  return btoa(binary);
}

function fromBase64(s) {
  const clean = String(s).replace(/-/g, '+').replace(/_/g, '/').replace(/=+$/, '');
  if (/[^A-Za-z0-9+/]/.test(clean) || clean.length % 4 === 1) throw new Error('Ungültiges Base64');
  if (NodeBuffer) return NodeBuffer.from(clean, 'base64');
  const out = new Uint8Array(Math.floor((clean.length * 3) / 4));
  let bits = 0;
  let value = 0;
  let j = 0;
  for (let i = 0; i < clean.length; i++) {
    value = ((value << 6) | B64_INDEX[clean.charCodeAt(i)]) & 0xffffff;
    bits += 6;
    if (bits >= 8) {
      bits -= 8;
      out[j++] = (value >> bits) & 0xff;
    }
  }
  return out;
}

function base64url(bytes) {
  return base64(bytes).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

/** Gleich lang und gleich – in konstanter Zeit (für Geheimnisse). */
function equal(a, b) {
  if (!a || !b || a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
  return diff === 0;
}

function random(n) {
  const out = new Uint8Array(n);
  globalThis.crypto.getRandomValues(out);
  return wrap(out);
}

function readU16(bytes, offset = 0) {
  return (bytes[offset] << 8) | bytes[offset + 1];
}

module.exports = { wrap, alloc, copy, concat, utf8, text, hex, fromHex, base64, fromBase64, base64url, equal, random, readU16 };
