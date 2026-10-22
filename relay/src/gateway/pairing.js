'use strict';

/**
 * Kopplung App ↔ Gateway (Plan §5.6, §7.4). `meshup-gateway pair` erzeugt ein Einmalgeheimnis (16 Byte), gültig
 * 10 Minuten und für genau ein Konto. Gespeichert wird nur seine Prüfsumme (pairing.json). Ausgegeben werden:
 *
 *  - der Kopplungslink für Apps mit Bridge-Unterstützung (P3):
 *      meshup://bridge?k=<B>&s=<Geheimnis>&a=<Adressen>&n=<Name>&v=1          (Base64url ohne Auffüllen)
 *    Die App schickt daraufhin NetPair(secret) an B.
 *  - für Apps ohne Bridge-Unterstützung (Übergang bis P3): die gewöhnliche Kontaktkarte meshup://add?k=<B>&n=<Name> und
 *    der Code, den man dem neuen Kontakt als erste Nachricht schickt: „/pair <Geheimnis>“.
 *
 * Wer zuerst ein gültiges Geheimnis schickt, wird Besitzer. Fünf falsche Versuche verbrauchen die Kopplung. Ist schon ein
 * Besitzer gebunden, gilt eine neue Kopplung nur mit --replace (dann ersetzt der neue Besitzer den alten).
 */
const crypto = require('node:crypto');
const { execFileSync } = require('node:child_process');
const { JsonFile } = require('./store');

const SECRET_BYTES = 16;
const DEFAULT_TTL_MS = 10 * 60 * 1000;
const MAX_ATTEMPTS = 5;

const b64url = (b) => Buffer.from(b).toString('base64url');
const sha256 = (b) => crypto.createHash('sha256').update(b).digest();

class Pairing {
  constructor(file, { now = () => Date.now(), log = () => {} } = {}) {
    this.json = new JsonFile(file, null);
    this.now = now;
    this.log = log;
  }

  /** Läuft gerade eine Kopplung? */
  get active() {
    const p = this.json.data;
    return !!p && p.expiresAt > this.now() && p.attempts < MAX_ATTEMPTS;
  }

  get replace() {
    return this.active && !!this.json.data.replace;
  }

  /** Neue Kopplung; liefert das Geheimnis (nur hier im Klartext). */
  start({ ttlMs = DEFAULT_TTL_MS, replace = false } = {}) {
    const secret = crypto.randomBytes(SECRET_BYTES);
    this.json.data = { hash: sha256(secret).toString('hex'), expiresAt: this.now() + ttlMs, attempts: 0, replace };
    this.json.saveNow();
    return { secret, expiresAt: this.json.data.expiresAt };
  }

  /** Datei neu lesen – `pair` kann sie von außen geschrieben haben, während der Dienst lief. */
  reload() {
    this.json = new JsonFile(this.json.file, null);
  }

  /**
   * Prüft ein Geheimnis (Buffer); verbraucht die Kopplung bei Erfolg. accept(): nach einem gültigen Geheimnis noch gefragt
   * (Mandanten: Ist das Konto hier schon angebunden?) – true oder ein Grund (etwa „taken“). Mit Grund bleibt die Kopplung
   * offen und es zählt nicht als Fehlversuch: {ok: false, refused: true, reason}.
   */
  verify(secret, accept = null) {
    if (!this.active) {
      this.reload();
      if (!this.active) return { ok: false, reason: 'Keine Kopplung aktiv (meshup-gateway pair)' };
    }
    const p = this.json.data;
    const ok = Buffer.isBuffer(secret) && secret.length === SECRET_BYTES && crypto.timingSafeEqual(sha256(secret), Buffer.from(p.hash, 'hex'));
    if (!ok) {
      p.attempts += 1;
      this.json.saveNow();
      this.log(`Kopplung: falsches Geheimnis (${p.attempts}/${MAX_ATTEMPTS})`);
      return { ok: false, reason: p.attempts >= MAX_ATTEMPTS ? 'Zu viele Fehlversuche – Kopplung neu starten' : 'Geheimnis falsch' };
    }
    if (accept) {
      const r = accept();
      if (r !== true) return { ok: false, refused: true, reason: typeof r === 'string' && r ? r : 'not_allowed' };
    }
    const replace = !!p.replace;
    this.json.data = null;
    this.json.saveNow();
    return { ok: true, replace };
  }

  cancel() {
    this.json.data = null;
    this.json.saveNow();
  }
}

/**
 * Geheimnis aus einer Textnachricht: „/pair <Code>“, ein eingefügter Kopplungslink (…&s=<Code>…) oder der Code allein.
 * null, wenn nichts darin aussieht wie ein Code.
 */
function secretFromText(text) {
  if (typeof text !== 'string') return null;
  const t = text.trim();
  const fromLink = /[?&]s=([A-Za-z0-9_-]{22})(?:&|$)/.exec(t);
  const fromCommand = /^\/(?:pair|koppeln)\s+([A-Za-z0-9_-]{22})\s*$/i.exec(t);
  const alone = /^([A-Za-z0-9_-]{22})$/.exec(t);
  const code = (fromLink || fromCommand || alone)?.[1];
  if (!code) return null;
  const bytes = Buffer.from(code, 'base64url');
  return bytes.length === SECRET_BYTES ? bytes : null;
}

/** Kopplungslinks und Code für die Ausgabe von `pair`. */
function links({ bridgeKey, secret, addresses = [], name }) {
  const k = b64url(bridgeKey);
  const s = b64url(secret);
  const n = encodeURIComponent(name.slice(0, 64)).replace(/\+/g, '%20');
  const a = addresses.length ? `&a=${addresses.map(encodeURIComponent).join(',')}` : '';
  return {
    bridge: `meshup://bridge?k=${k}&s=${s}${a}&n=${n}&v=1`,
    contact: `meshup://add?k=${k}&n=${n}`,
    code: `/pair ${s}`,
  };
}

/** QR-Code fürs Terminal mit `qrencode`, wenn vorhanden; sonst null (dann nur der Link). */
function terminalQr(text) {
  try {
    return execFileSync('qrencode', ['-t', 'UTF8', '-m', '2', text], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 5000 });
  } catch {
    return null;
  }
}

module.exports = { Pairing, secretFromText, links, terminalQr, SECRET_BYTES, DEFAULT_TTL_MS };
