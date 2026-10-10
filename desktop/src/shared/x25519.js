'use strict';

/**
 * X25519 (RFC 7748) für den Noise-Handshake – wie x25519 aus @noble/curves/ed25519.js, aber direkt über die
 * Montgomery-Leiter (abstract/montgomery.js). Der Einstieg über ed25519.js zog Edwards-Kurve, FROST, OPRF, Hash-to-Curve
 * und FFT mit in den Web-Build (gut 140 KB), gebraucht wird davon nichts. Gleiche Ergebnisse (test/noise.test.js mit den
 * Vektoren aus RFC 7748 und dem Handshake der App); nur das Erzeugen des eigenen öffentlichen Schlüssels läuft ohne die
 * Tabellen der Edwards-Kurve – einmal je Schlüssel, Millisekunden.
 */
const { montgomery } = require('@noble/curves/abstract/montgomery.js');
const { mod, pow2 } = require('@noble/curves/abstract/modular.js');

/** p = 2^255 − 19 */
const P = BigInt('0x7fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffed');
const _1n = BigInt(1);
const _2n = BigInt(2);
const _3n = BigInt(3);
const _5n = BigInt(5);

/** x^(2^252 − 3) und x^3 – Additionskette wie ed25519_pow_2_252_3 in @noble/curves. */
function pow2252m3(x) {
  const _10n = BigInt(10);
  const _20n = BigInt(20);
  const _40n = BigInt(40);
  const _80n = BigInt(80);
  const x2 = (x * x) % P;
  const b2 = (x2 * x) % P;
  const b4 = (pow2(b2, _2n, P) * b2) % P;
  const b5 = (pow2(b4, _1n, P) * x) % P;
  const b10 = (pow2(b5, _5n, P) * b5) % P;
  const b20 = (pow2(b10, _10n, P) * b10) % P;
  const b40 = (pow2(b20, _20n, P) * b20) % P;
  const b80 = (pow2(b40, _40n, P) * b40) % P;
  const b160 = (pow2(b80, _80n, P) * b80) % P;
  const b240 = (pow2(b160, _80n, P) * b80) % P;
  const b250 = (pow2(b240, _10n, P) * b10) % P;
  return { pow: (pow2(b250, _2n, P) * x) % P, b2 };
}

/** Skalar wie RFC 7748 Abschnitt 5 (ändert und liefert die übergebenen 32 Byte). */
function adjustScalarBytes(bytes) {
  bytes[0] &= 248;
  bytes[31] &= 127;
  bytes[31] |= 64;
  return bytes;
}

const x25519 = montgomery({
  P,
  type: 'x25519',
  // x^(p−2) = x^(2^255 − 21): Inverse über Fermat.
  powPminus2: (x) => {
    const { pow, b2 } = pow2252m3(x);
    return mod(pow2(pow, _3n, P) * b2, P);
  },
  adjustScalarBytes,
});

module.exports = { x25519 };
