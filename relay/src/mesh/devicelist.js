'use strict';

/**
 * Signierte Gerätelisten eines Kontos (mesh/protocol/DeviceList.kt, devices/DeviceListRules.kt):
 *
 *     body = {format: 1, account: A, version, issuedAt, devices: [{key, kind, flags, addedAt, proof}], revoked: [key …]}
 *     sig  = XEdDSA(A privat, "MeshUp-devices/1" ‖ body)
 *
 * Geprüft wird die Signatur über die Body-Bytes, wie sie unterwegs sind; dekodiert erst danach. Jedes Gerät außer A selbst
 * hat seiner Aufnahme zugestimmt: proof = XEdDSA(D privat, "MeshUp-device/1" ‖ A). Regeln wie in der App: genau ein
 * Hauptgerät, höchstens 4 Handys/Tablets und 2 Computer, höchstens 32 Widerrufe; eine höhere Version ersetzt die alte,
 * gleiche Version mit anderem Inhalt gilt nicht; Widerrufene (auch aus der Liste verschwundene) bleiben gesperrt, A nie.
 *
 * Die Bridge (Gateway) prüft so, welche Geräte des Besitzerkontos senden dürfen und an welche sie zustellt (Plan §7.4).
 * Kodiert wird der Body kanonisch wie DeviceListCodec.cbor (feste Längen, alle Felder, Bytes als Byte-Strings) – das
 * braucht nur der Simulator in den Tests.
 */
const { decode: decodeCbor, Writer } = require('./cbor');
const xeddsa = require('./xeddsa');

const FORMAT = 1;
const MAX_BODY_BYTES = 8 * 1024;
const MAX_HANDHELD = 4;
const MAX_DESKTOP = 2;
const MAX_REVOKED = 32;
const PRIMARY = 1;
const KIND = { PHONE: 1, TABLET: 2, DESKTOP: 3 };
const SIGNATURE_LABEL = Buffer.from('MeshUp-devices/1');
const PROOF_LABEL = Buffer.from('MeshUp-device/1');

const hex = (b) => Buffer.from(b).toString('hex');

function bytesOf(v) {
  if (Buffer.isBuffer(v)) return v;
  if (Array.isArray(v) && v.every((b) => Number.isInteger(b) && b >= -128 && b <= 255)) return Buffer.from(v.map((b) => b & 0xff));
  return null;
}

/** SignedDeviceList {body, sig} aus CBOR (Frame DEVICES); null bei kaputten Daten. */
function decodeSigned(bytes) {
  if (!bytes || bytes.length === 0 || bytes.length > MAX_BODY_BYTES + 256) return null;
  try {
    const v = decodeCbor(bytes);
    const body = bytesOf(v?.body);
    const sig = bytesOf(v?.sig);
    return body && sig ? { body, sig } : null;
  } catch {
    return null;
  }
}

/** Body dekodieren (erst nach verifySignature); null bei kaputten Daten. */
function decodeBody(bytes) {
  if (!bytes || bytes.length === 0 || bytes.length > MAX_BODY_BYTES) return null;
  try {
    const v = decodeCbor(bytes);
    const account = bytesOf(v.account);
    if (!Number.isInteger(v.format) || !account || !Array.isArray(v.devices)) return null;
    const devices = v.devices.map((d) => ({
      key: bytesOf(d.key),
      kind: Number.isInteger(d.kind) ? d.kind : KIND.PHONE,
      flags: Number.isInteger(d.flags) ? d.flags : 0,
      addedAt: Number(d.addedAt ?? 0),
      proof: d.proof == null ? null : bytesOf(d.proof),
    }));
    if (devices.some((d) => !d.key)) return null;
    const revoked = (v.revoked ?? []).map(bytesOf);
    if (revoked.some((r) => !r)) return null;
    return { format: v.format, account, version: Number(v.version), issuedAt: Number(v.issuedAt ?? 0), devices, revoked };
  } catch {
    return null;
  }
}

function verifySignature(account, signed) {
  return (
    signed.body.length >= 1 &&
    signed.body.length <= MAX_BODY_BYTES &&
    signed.sig.length === xeddsa.SIGNATURE_SIZE &&
    xeddsa.verify(account, Buffer.concat([SIGNATURE_LABEL, signed.body]), signed.sig)
  );
}

function verifyProof(device, account, proof) {
  return !!proof && proof.length === xeddsa.SIGNATURE_SIZE && xeddsa.verify(device, Buffer.concat([PROOF_LABEL, account]), proof);
}

/**
 * Signatur und Aufbau einer Liste, die für Konto accountHex gelten soll (DeviceListRules.check).
 * @returns {{valid: true, list: {account, version, issuedAt, devices: [{key, kind, flags, addedAt, primary}], revoked: string[], signed}} | {valid: false, reason: string}}
 */
function check(accountHex, signed) {
  const invalid = (reason) => ({ valid: false, reason });
  if (!/^[0-9a-f]{64}$/.test(accountHex || '')) return invalid('Konto ungültig');
  const account = Buffer.from(accountHex, 'hex');
  if (!verifySignature(account, signed)) return invalid('Signatur passt nicht zum Konto');
  const body = decodeBody(signed.body);
  if (!body) return invalid('Aufbau ungültig');
  if (body.format !== FORMAT) return invalid(`Format ${body.format} unbekannt`);
  if (!body.account.equals(account)) return invalid('Liste eines anderen Kontos');
  if (!(body.version > 0)) return invalid(`Version ${body.version}`);
  if (body.devices.length === 0) return invalid('keine Geräte');
  if (body.devices.some((d) => d.key.length !== 32) || body.revoked.some((r) => r.length !== 32)) return invalid('Schlüssellänge');
  const devices = body.devices.map((d) => ({ key: hex(d.key), kind: d.kind, flags: d.flags, addedAt: d.addedAt, primary: (d.flags & PRIMARY) !== 0 }));
  const revoked = body.revoked.map(hex);
  const keys = new Set(devices.map((d) => d.key));
  if (keys.size !== devices.length) return invalid('Gerät doppelt');
  if (new Set(revoked).size !== revoked.length) return invalid('Widerruf doppelt');
  if (revoked.some((r) => keys.has(r))) return invalid('Gerät zugleich widerrufen');
  if (revoked.includes(accountHex)) return invalid('Konto widerrufen');
  if (revoked.length > MAX_REVOKED) return invalid(`${revoked.length} Widerrufe`);
  if (devices.filter((d) => d.primary).length !== 1) return invalid('nicht genau ein Hauptgerät');
  if (devices.filter((d) => d.kind === KIND.DESKTOP).length > MAX_DESKTOP) return invalid('zu viele Computer');
  if (devices.filter((d) => d.kind !== KIND.DESKTOP).length > MAX_HANDHELD) return invalid('zu viele Handys/Tablets');
  for (const d of body.devices) {
    if (d.key.equals(account)) continue;
    if (!verifyProof(d.key, account, d.proof)) return invalid(`Gerät ${hex(d.key).slice(0, 8)} ohne gültige Zustimmung`);
  }
  return { valid: true, list: { account: accountHex, version: body.version, issuedAt: body.issuedAt, devices, revoked, signed } };
}

/**
 * Gilt die geprüfte Liste incoming gegenüber dem bekannten Stand (DeviceListRules.decide)? known = {current, revoked:Set}.
 * Das Gateway kennt nur ein Konto – „gehört einem anderen Konto“ entfällt.
 * @returns {{accept: true, devices, newlyRevoked: Set<string>, ignored: Set<string>} | {accept: false, why: 'unchanged'|'outdated'|'conflict', reason?: string}}
 */
function decide(incoming, known) {
  const current = known.current;
  if (current) {
    if (incoming.version < current.version) return { accept: false, why: 'outdated' };
    if (incoming.version === current.version) {
      return Buffer.from(incoming.signed.body).equals(Buffer.from(current.signed.body))
        ? { accept: false, why: 'unchanged' }
        : { accept: false, why: 'conflict', reason: `Version ${incoming.version} mit anderem Inhalt` };
    }
  }
  const account = incoming.account;
  const listed = new Set(incoming.devices.map((d) => d.key));
  const dropped = (current?.devices ?? []).map((d) => d.key).filter((k) => !listed.has(k));
  const blocked = new Set([...known.revoked, ...incoming.revoked, ...dropped]);
  const devices = incoming.devices.filter((d) => d.key === account || !blocked.has(d.key));
  if (devices.length === 0) return { accept: false, why: 'conflict', reason: 'kein wirksames Gerät' };
  const newlyRevoked = new Set([...incoming.revoked, ...dropped].filter((k) => k !== account && !known.revoked.has(k)));
  const effective = new Set(devices.map((d) => d.key));
  const ignored = new Set([...listed].filter((k) => !effective.has(k)));
  return { accept: true, devices, newlyRevoked, ignored };
}

/** Zustellziele wie DeliveryTargets.of: das Konto zuerst, dann die übrigen sortiert; single = ein Umschlag ohne Hülle. */
function deliveryTargets(account, devices, listVersion) {
  const keys = [...new Set((devices ?? []).map((d) => d.key))];
  if (keys.length === 0) return { account, keys: [account], listVersion: 0, single: true };
  const ordered = [...keys.filter((k) => k === account), ...keys.filter((k) => k !== account).sort()];
  return { account, keys: ordered, listVersion, single: ordered.length === 1 && ordered[0] === account };
}

// ---------------------------------------------------------------- Erzeugen (Simulator, Tests)

/** Kanonisch wie DeviceListCodec.encodeBody: feste Längen, alle Felder, Bytes als Byte-Strings, sortiert. */
function encodeBody(body) {
  const sorted = {
    ...body,
    devices: [...body.devices].sort((a, b) => Buffer.compare(a.key, b.key)),
    revoked: [...(body.revoked ?? [])].sort(Buffer.compare),
  };
  const w = new Writer();
  w.head(5, 6);
  w.text('format');
  w.int(sorted.format ?? FORMAT);
  w.text('account');
  w.bstr(sorted.account);
  w.text('version');
  w.int(sorted.version);
  w.text('issuedAt');
  w.int(sorted.issuedAt ?? 0);
  w.text('devices');
  w.head(4, sorted.devices.length);
  for (const d of sorted.devices) {
    w.head(5, 5);
    w.text('key');
    w.bstr(d.key);
    w.text('kind');
    w.int(d.kind ?? KIND.PHONE);
    w.text('flags');
    w.int(d.flags ?? 0);
    w.text('addedAt');
    w.int(d.addedAt ?? 0);
    w.text('proof');
    if (d.proof) w.bstr(d.proof);
    else w.nil();
  }
  w.text('revoked');
  w.head(4, sorted.revoked.length);
  for (const r of sorted.revoked) w.bstr(r);
  return w.result();
}

/** SignedDeviceList als CBOR (Frame DEVICES, Payload „devices“ trägt body und sig einzeln). */
function encodeSigned(signed) {
  const w = new Writer();
  w.head(5, 2);
  w.text('body');
  w.bstr(signed.body);
  w.text('sig');
  w.bstr(signed.sig);
  return w.result();
}

function sign(accountPrivateKey, body, random) {
  const bytes = encodeBody(body);
  return { body: bytes, sig: xeddsa.sign(accountPrivateKey, Buffer.concat([SIGNATURE_LABEL, bytes]), random) };
}

function proof(devicePrivateKey, account, random) {
  return xeddsa.sign(devicePrivateKey, Buffer.concat([PROOF_LABEL, account]), random);
}

module.exports = {
  decodeSigned,
  decodeBody,
  verifySignature,
  verifyProof,
  check,
  decide,
  deliveryTargets,
  encodeBody,
  encodeSigned,
  sign,
  proof,
  FORMAT,
  PRIMARY,
  KIND,
};
