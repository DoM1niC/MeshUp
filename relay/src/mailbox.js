'use strict';

/**
 * Postfach eines Mesh-Nodes: Ist ein Empfänger gerade nicht erreichbar, legt der Absender Umschläge, die er nicht zustellen
 * kann, beim Node des Empfängers ab; der Empfänger holt sie beim nächsten Verbinden ab, bestätigt, und der Node löscht sie
 * sofort. Abgelegt werden nur die Umschläge der App – Ende-zu-Ende-verschlüsselt (Noise_X an den Empfängerschlüssel), der
 * Absender steckt verschlüsselt darin. Der Node sieht je Umschlag nur Kopf (ID, Empfänger-Tag, Quittungs-Hash, Zeiten),
 * Größe und Zeitpunkt.
 *
 * Postfach: Der Empfänger richtet es angemeldet (Steuerverbindung, Noise) beim Node ein – mit einer Kennung [id] (16 Byte,
 * in der App aus einem eigenen Geheimnis und dem Schlüssel des Nodes abgeleitet, nicht aus dem eigenen Schlüssel) und
 * einem Postfach-Schlüssel [key] (32 Byte). Wem es gehört, merkt sich der Node nur als HMAC mit eigenem Geheimnis.
 *
 * Ablage-Token: Kontakte bekommen vom Empfänger – nur über den verschlüsselten Kanal (Profil, Node-Hinweis) – je Kontakt
 * eine Kennung [label] (16 Byte, für den Node ein Pseudonym) und das Token HMAC-SHA256(key, „MeshUp-mailbox-token/1“ ‖
 * label), gekürzt auf 16 Byte. Der Node prüft es mit dem Postfach-Schlüssel, ohne die Kontakte zu kennen; gesperrte
 * Kennungen (blockierte Kontakte) nennt der Empfänger beim Einrichten (`revoked`). Ein neuer Postfach-Schlüssel macht alle
 * bisherigen Token ungültig.
 *
 * Gerät → Node (nur, wenn der Node "mbox" in features nennt; ältere Nodes ignorieren die Nachrichten):
 *   {t:"mbox-open", id, key, push?, voip?, revoked?, ref}  Postfach einrichten bzw. erneuern (bei jedem Verbinden)
 *   {t:"mbox-close", ref}                           eigenes Postfach samt Inhalt löschen
 *   {t:"mbox-fetch", after?, afterAt?, ref}         abholen (ab dem Umschlag nach after, abgelegt um afterAt)
 *   {t:"mbox-ack", ids, ref}                        verarbeitet – sofort löschen
 *   {t:"mbox-put", id, label, token, env, wake?, slot?, ref}  Umschlag (Base64) ablegen
 *   {t:"mbox-fan", blob?|blobId?, items:[{id, label, token, env, wake?}], ref}  Sammel-Ablage (Fähigkeit `fan`, siehe unten)
 * Node → Gerät:
 *   {t:"mbox-opened", ref, ok, count, bytes, wake, voip, expires} bzw. {…, ok:false, error}
 *   {t:"mbox-closed", ref, removed}
 *   {t:"mbox-item", ref, id, at, env, blob?} … {t:"mbox-fetched", ref, count, more, busy?, retryAfter?}
 *   {t:"mbox-acked", ref, removed}
 *   {t:"mbox-stored", ref, status, wake?, retryAfter?}  stored, duplicate, denied, gone, full, too-large, invalid, limited
 *   {t:"mbox-fanned", ref, blob, status:[…], wake:[…], retryAfter?}  Sammel-Ablage: Blob (stored, duplicate, missing, unused,
 *                                                   too-large, invalid, limited, full) und je Eintrag wie mbox-stored
 *   {t:"mbox-new", count}                           an den verbundenen Besitzer, sobald etwas abgelegt wurde
 *
 * Gespeichert (unter <data>/mailbox, Verzeichnisse 0700, Dateien 0600, atomar geschrieben):
 *   boxes.json        je Postfach: id, owner (HMAC), Schlüssel, Push-Adresse und VoIP-Token versiegelt (ohne Geheimnis des
 *                     Nodes nicht lesbar), gesperrte Kennungen, Ablauf (auf Tage gerundet, 30 Tage nach dem letzten Einrichten)
 *   <id>/<Umschlag-ID>.mbx  ein Umschlag: „MBX1“ | u16 Länge | Kopf (JSON: at, exp, from, wake, slot?, blob?) | Umschlag
 *                     from = HMAC(Geheimnis, id ‖ label), 8 Byte – nur für die Kontingente je Absender
 *   blobs/<Blob-ID>.blob  Inhalt einer Sammel-Ablage, einmal für alle Einträge, die ihn nennen (gelöscht mit dem letzten)
 * Beim Start fallen Abgelaufenes, Unbekanntes und halb Geschriebenes weg. Protokolliert wird nichts mit Schlüsseln,
 * Kennungen oder Adressen.
 *
 * Wecken: Nennt der Besitzer beim Einrichten seine Push-Adresse (nur Rechner, an die dieser Node wecken darf, siehe
 * wake.js), weckt ihn der Node nach einer Ablage – sofort, dann nach 2, 10, 30 Minuten, 2, 6 und 12 Stunden, solange
 * Weckendes wartet und er nicht verbunden ist. Bestätigungen (wake: false) wecken nie.
 *
 * Anrufe (`voip`): Ein iPhone nennt beim Einrichten zusätzlich sein VoIP-Token (PushKit, Hex) – nur, wenn dieser Node selbst
 * über APNs weckt (apns.js). Fragt jemand wiederholt einen Tunnel zum Besitzer an, während der nicht da ist (ein Anruf),
 * schickt der Node darüber einen VoIP-Push (callwake.js); das Token gehört zum Postfach und fällt mit ihm weg.
 *
 * Plätze (`slot`, Fähigkeit `slots` in mbox): Ein Umschlag mit Platz ersetzt beim Ablegen den bisherigen desselben Absenders mit
 * demselben Platz – für Hinweise, von denen nur der neueste zählt („zuletzt online“, die App legt ihn bei jedem Schließen neu
 * ab). So füllen sie das Postfach nicht. Ältere Nodes kennen keine Plätze; die App legt solche Umschläge dort nicht ab.
 *
 * Sammel-Ablage (`fan`, docs/plan-sender-keys.md Etappe 1): Geht derselbe Inhalt an viele Geräte (Ankündigung, Gruppenstand),
 * verschlüsselt die App ihn einmal mit einem Schlüssel nur für diese Nachricht (Blob) und lädt ihn einmal hoch; je Empfänger-Gerät
 * kommt nur ein kleiner Umschlag mit, darin (Ende-zu-Ende) Schlüssel und Prüfsumme. Der Node legt jeden kleinen Umschlag wie mit
 * mbox-put in sein Postfach (Token je Eintrag geprüft) und liefert den Blob beim Abholen mit (`blob` in mbox-item). Blob-ID =
 * SHA-256(Blob)[0..16) – vom Node gerechnet, gleiche Blobs fallen zusammen. Weitere Anfragen mit demselben Blob dürfen statt
 * der Daten nur `blobId` nennen (fehlt er, heißt es `missing`). Gespeichert wird der Blob einmal; er zählt einmal für das
 * Kontingent der Adresse und den Gesamtspeicher, für jedes Postfach (und jeden Absender darin) aber mit – das Gerät muss ihn ja
 * laden. Für die Ratenbremse zählt eine Sammel-Ablage wie eine Ablage je angefangene 32 Einträge. Der Node sieht dabei in
 * einer Anfrage, in welche Postfächer eine Nachricht geht (nicht, wem sie gehören) – die App nutzt das nur mit eingeschaltetem
 * Postfach und nur für Geräte, deren Hinweis es erlaubt.
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { DailyQuota } = require('./directory');

/** VoIP-Token (PushKit) in Hex – wie TOKEN_PATTERN in apns.js (nicht von dort geladen: apns.js lädt relay.js, das dieses). */
const VOIP_TOKEN = /^[0-9a-f]{64,200}$/;

const DAY_MS = 24 * 3600 * 1000;
const MINUTE_MS = 60000;
const FORMAT = 1;
const HEX32 = /^[0-9a-f]{32}$/;
const HEX64 = /^[0-9a-f]{64}$/;
const SLOT = /^[a-z]{1,16}$/;
const ITEM_FILE = /^([0-9a-f]{32})\.mbx$/;
const ITEM_MAGIC = Buffer.from('MBX1');
const BLOB_FILE = /^([0-9a-f]{32})\.blob$/;
const BLOB_DIR = 'blobs';
/** Größte Steuernachricht einer Sammel-Ablage (Blob als Base64 samt Einträgen) – relay.js liest Nachrichten bis dahin. */
const MAX_FAN_MESSAGE = 2 * 1024 * 1024;
/** Einträge je angefangenem Block zählen für die Ratenbremse wie eine Ablage. */
const FAN_ITEMS_PER_PUT = 32;
const TOKEN_LABEL = Buffer.from('MeshUp-mailbox-token/1');
const ID_LABEL = Buffer.from('MeshUp-id/1');
/** version(1) | id(16) | tag(16) | ackHash(16) | createdAt(8) | expiresAt(8) | hops(1) – wie Envelope.kt. */
const ENVELOPE_HEADER = 66;
const MIN_ENVELOPE = ENVELOPE_HEADER + 48;
const MAX_CLOCK_SKEW_MS = DAY_MS;
const MAX_ENVELOPE_TTL_MS = 31 * DAY_MS;
/** So lange gilt ein Postfach nach dem letzten Einrichten (die App erneuert bei jedem Verbinden). */
const BOX_TTL_MS = 30 * DAY_MS;
/** Weckrufe nach einer Ablage: frühestens so bald wieder, danach in diesen Abständen. */
const MIN_WAKE_GAP_MS = 30000;
const WAKE_GAPS_MS = [2 * MINUTE_MS, 10 * MINUTE_MS, 30 * MINUTE_MS, 2 * 3600000, 6 * 3600000, 12 * 3600000];
const SAVE_DELAY_MS = 2000;

const DEFAULT_LIMITS = {
  days: 7, // Aufbewahrung höchstens
  maxEnvelope: 768 * 1024, // ein Umschlag (wie Envelope.MAX_SIZE in der App)
  boxItems: 300, // je Postfach
  boxBytes: 20 * 1024 * 1024,
  senderItems: 100, // je Absender-Kennung in einem Postfach
  senderBytes: 8 * 1024 * 1024,
  totalBytes: 200 * 1024 * 1024, // alle Postfächer zusammen
  maxBoxes: 10000,
  maxRevoked: 1000,
  putsPerMinute: 60, // je Verbindung
  fetchesPerMinute: 60, // je Verbindung
  bytesPerIpPerDay: 64 * 1024 * 1024, // abgelegt je Adresse (IPv6: /64) und Tag
  boxesPerIpPerDay: 200, // neue Postfächer je Adresse und Tag – sonst belegt ein Rechner alle (Schlüssel kosten nichts)
  fetchItems: 16, // je Abholung höchstens …
  fetchBytes: 1536 * 1024, // … und so viele Bytes (mindestens ein Umschlag)
  inFlightBytes: 16 * 1024 * 1024, // abgeholt, aber noch nicht an das Netz übergeben – alle zusammen …
  inFlightPerIp: 4 * 1024 * 1024, // … und je Adresse
  fetchStallMs: 120000, // so lange darf eine Abholung höchstens im Sendepuffer liegen – dann liest die Gegenseite nicht
  maxBlob: 768 * 1024, // Inhalt einer Sammel-Ablage (wie ein Umschlag)
  fanItems: 1024, // Einträge je Sammel-Ablage
  fanEnvelope: 16 * 1024, // ein kleiner Umschlag darin
};

const sha256 = (...parts) => {
  const h = crypto.createHash('sha256');
  for (const p of parts) h.update(p);
  return h.digest();
};

/** Ablage-Token zu einer Absender-Kennung: HMAC-SHA256(Postfach-Schlüssel, Label ‖ Kennung), 16 Byte. */
function mailboxToken(boxKey, label) {
  return crypto.createHmac('sha256', boxKey).update(TOKEN_LABEL).update(label).digest().subarray(0, 16);
}

/**
 * Kopf eines Umschlags prüfen (Envelope.kt): Version, Größe, ID passt zum Inhalt (wie EnvelopeCrypto.hasValidId), Zeiten
 * plausibel. Liefert {id, expiresAt} oder null.
 */
function parseEnvelope(env, now) {
  if (!Buffer.isBuffer(env) || env.length < MIN_ENVELOPE || env[0] !== 1) return null;
  const id = env.subarray(1, 17);
  const createdAt = Number(env.readBigInt64BE(49));
  const expiresAt = Number(env.readBigInt64BE(57));
  if (!(expiresAt > now) || createdAt > now + MAX_CLOCK_SKEW_MS || expiresAt > now + MAX_ENVELOPE_TTL_MS) return null;
  const expected = sha256(ID_LABEL, env.subarray(17, 33), env.subarray(33, 49), env.subarray(49, 65), env.subarray(66, 98)).subarray(0, 16);
  if (!crypto.timingSafeEqual(expected, id)) return null;
  return { id: id.toString('hex'), expiresAt };
}

/** Datei atomar schreiben: temporäre Datei, fsync, umbenennen (0600). */
function writeAtomic(file, data) {
  const tmp = `${file}.tmp`;
  const fd = fs.openSync(tmp, 'w', 0o600);
  try {
    // writeFileSync schreibt alles; writeSync darf mitten in den Daten aufhören und meldet das nur als Zahl.
    fs.writeFileSync(fd, data);
    fs.fsyncSync(fd);
  } finally {
    fs.closeSync(fd);
  }
  fs.renameSync(tmp, file);
}

async function writeAtomicAsync(file, data) {
  const tmp = `${file}.tmp`;
  const handle = await fs.promises.open(tmp, 'w', 0o600);
  try {
    try {
      await handle.writeFile(data);
      await handle.sync();
    } finally {
      await handle.close();
    }
    await fs.promises.rename(tmp, file);
  } catch (e) {
    // Halb Geschriebenes (Platte voll) nicht liegen lassen – es zählte nirgends mit.
    await fs.promises.rm(tmp, { force: true }).catch(() => {});
    throw e;
  }
}

/** Kurze Gleitfenster-Grenze je Verbindung (Zeitstempel der letzten Minute); [weight] Plätze auf einmal (Sammel-Ablage). */
function allow(times, limit, now, weight = 1) {
  while (times.length && now - times[0] >= MINUTE_MS) times.shift();
  if (times.length + weight > limit) {
    // So viele müssen erst aus dem Fenster fallen; mehr als das ganze Fenster: eine Minute.
    const free = times.length + weight - limit;
    const at = free <= times.length ? times[free - 1] : now;
    return Math.max(1, Math.ceil((at + MINUTE_MS - now) / 1000));
  }
  for (let i = 0; i < weight; i += 1) times.push(now);
  return 0;
}

class Mailboxes {
  /**
   * @param {{dir: string|null, secret: Buffer, limits?: object, now?: () => number, log?: (m: string) => void,
   *          waker?: import('./wake').WakeProxy|null, meter?: import('./stats').NodeStats|null}} options
   *   dir: Datenordner des Postfachs (null: nur im Speicher – Tests); secret: aus dem privaten Schlüssel des Nodes; waker:
   *   Weckrufe an die Besitzer (ohne: keine); meter: öffentliche Statistik (nur Zähler).
   */
  constructor({ dir = null, secret, limits = {}, now = () => Date.now(), log = () => {}, waker = null, meter = null, exempt = new Set() }) {
    if (!Buffer.isBuffer(secret) || secret.length < 32) throw new Error('Postfach braucht ein Geheimnis');
    this.dir = dir;
    this.secret = secret;
    this.limits = { ...DEFAULT_LIMITS, ...limits };
    this.now = now;
    this.log = log;
    this.waker = waker?.enabled ? waker : null;
    /** VoIP-Tokens annehmen: nur, wenn dieser Node selbst über APNs weckt. */
    this.voipEnabled = !!this.waker?.apns;
    this.meter = meter;
    /** Abgelegte Bytes je Adresse (IPv6: /64) und Tag – nur im Speicher. */
    this.quota = new DailyQuota(this.limits.bytesPerIpPerDay, now);
    this.newBoxes = new DailyQuota(this.limits.boxesPerIpPerDay, now);
    /** Adressen ohne Grenzen je Adresse (--exempt-addresses). */
    this.exempt = exempt;
    /** Blobs der Sammel-Ablagen: Blob-ID → {size, refs, data?} (data nur ohne Ordner, Tests). */
    this.blobs = new Map();
    /** id → Postfach {id, owner, key, push, voip, revoked, expires, items: Map, bytes, senders: Map, wake} */
    this.boxes = new Map();
    this.byOwner = new Map(); // owner (HMAC) → id
    /** Verbundene Besitzer: id → Steuerverbindung (für mbox-new, und wer da ist, wird nicht geweckt). */
    this.online = new Map();
    /** Je Verbindung: Zeitstempel der letzten Ablagen bzw. Abholungen (Gleitfenster einer Minute). */
    this.rates = new Map();
    this.total = 0; // belegte Bytes (Dateien), samt gerade geschriebener
    this.items = 0;
    this.inFlight = 0;
    this.inFlightByIp = new Map(); // Adresse → Bytes
    this.fetching = new Map(); // Verbindung → Freigabe ihrer Abholung, solange die nicht ganz an das Netz übergeben ist
    this.counts = { stored: 0, duplicate: 0, replaced: 0, rejected: 0, fetched: 0, pickedUp: 0, expired: 0, woken: 0, fanned: 0, fanItems: 0 };
    this.saveTimer = null;
    this.dirty = false;
  }

  /** Für Handshake-Nachricht 2 (`mbox`): Grenzen, die die App beim Ablegen braucht. */
  info() {
    return {
      v: 1,
      max: this.limits.maxEnvelope,
      days: this.limits.days,
      wake: !!this.waker,
      slots: true,
      fan: { v: 1, items: this.limits.fanItems, blob: this.limits.maxBlob, env: this.limits.fanEnvelope, message: MAX_FAN_MESSAGE },
    };
  }

  /** Für die öffentliche Statistik: nur Gesamtwerte. */
  usage() {
    return { items: this.items, bytes: this.total };
  }

  /** Für den Status (nur localhost): Gesamtwerte und Zähler. */
  stats() {
    return { boxes: this.boxes.size, items: this.items, bytes: this.total, blobs: this.blobs.size, ...this.counts };
  }

  // ---------------------------------------------------------------- Kryptografie

  mac(label, ...parts) {
    const h = crypto.createHmac('sha256', this.secret).update(label);
    for (const p of parts) h.update(p);
    return h.digest();
  }

  ownerOf(key) {
    return this.mac('mbox-owner', Buffer.from(key, 'hex')).subarray(0, 16).toString('hex');
  }

  /** Absender-Kennung im Postfach (nur für Kontingente): ohne Geheimnis des Nodes nicht auf das Label zurückzuführen. */
  senderOf(id, label) {
    return this.mac('mbox-from', Buffer.from(id, 'hex'), Buffer.from(label, 'hex')).subarray(0, 8).toString('hex');
  }

  /** Postfach-Schlüssel für die Datei: XOR mit einem Block aus dem Geheimnis des Nodes. */
  sealKey(id, key) {
    const pad = this.mac('mbox-key', Buffer.from(id, 'hex'));
    const out = Buffer.from(key);
    for (let i = 0; i < out.length; i++) out[i] ^= pad[i];
    return out.toString('hex');
  }

  /** Push-Adresse für die Datei: ChaCha20-Poly1305 mit einem Schlüssel aus dem Geheimnis des Nodes. */
  sealPush(push) {
    if (!push) return null;
    const nonce = crypto.randomBytes(12);
    const cipher = crypto.createCipheriv('chacha20-poly1305', this.mac('mbox-push'), nonce, { authTagLength: 16 });
    const body = Buffer.concat([cipher.update(push, 'utf8'), cipher.final()]);
    return Buffer.concat([nonce, body, cipher.getAuthTag()]).toString('base64');
  }

  openPush(sealed) {
    if (typeof sealed !== 'string' || !sealed) return null;
    try {
      const raw = Buffer.from(sealed, 'base64');
      const decipher = crypto.createDecipheriv('chacha20-poly1305', this.mac('mbox-push'), raw.subarray(0, 12), { authTagLength: 16 });
      decipher.setAuthTag(raw.subarray(raw.length - 16));
      return Buffer.concat([decipher.update(raw.subarray(12, raw.length - 16)), decipher.final()]).toString('utf8');
    } catch {
      return null;
    }
  }

  // ---------------------------------------------------------------- Laden, Speichern, Aufräumen

  boxDir(id) {
    return path.join(this.dir, id);
  }

  itemFile(id, itemId) {
    return path.join(this.dir, id, `${itemId}.mbx`);
  }

  blobFile(blobId) {
    return path.join(this.dir, BLOB_DIR, `${blobId}.blob`);
  }

  /** Ablauf eines Postfachs: auf das nächste volle Tagesende (UTC) gerundet – verrät nicht, wann genau erneuert wurde. */
  boxExpiry() {
    return Math.ceil((this.now() + BOX_TTL_MS) / DAY_MS) * DAY_MS;
  }

  newBox(id, owner, key, push, revoked, expires) {
    return { id, owner, key, push, voip: null, revoked, expires, items: new Map(), bytes: 0, senders: new Map(), wake: { last: 0, count: 0 }, lastAt: 0 };
  }

  /**
   * Laden und aufräumen: Postfächer aus boxes.json (abgelaufene fallen weg), Umschläge aus den Verzeichnissen. Halb
   * geschriebene (.tmp), abgelaufene, kaputte und solche ohne Postfach werden gelöscht. Eine unlesbare boxes.json wird
   * beiseitegelegt – ihre Umschläge sind dann verwaist und fallen weg.
   */
  load() {
    if (!this.dir) return;
    fs.mkdirSync(this.dir, { recursive: true, mode: 0o700 });
    const file = path.join(this.dir, 'boxes.json');
    let data = null;
    try {
      data = JSON.parse(fs.readFileSync(file, 'utf8'));
    } catch (e) {
      // Gerade nicht lesbar (zu viele offene Dateien, Rechte): nicht mit leerer Liste weiter – sonst gälten alle Umschläge als verwaist.
      if (e.syscall && e.code !== 'ENOENT') throw new Error(`Postfach: ${file} nicht lesbar: ${e.message}`);
      if (e.code !== 'ENOENT') {
        const aside = `${file}.broken-${this.now()}`;
        try {
          fs.renameSync(file, aside);
        } catch {}
        this.log(`Postfach: boxes.json unlesbar, beiseitegelegt`);
      }
    }
    const now = this.now();
    if (data?.format === FORMAT && Array.isArray(data.boxes)) {
      for (const b of data.boxes) {
        if (!b || !HEX32.test(b.id) || !HEX32.test(b.owner) || !HEX64.test(b.key) || !(b.expires > now)) continue;
        const key = Buffer.from(this.sealKey(b.id, Buffer.from(b.key, 'hex')), 'hex');
        const revoked = new Set((Array.isArray(b.revoked) ? b.revoked : []).filter((l) => typeof l === 'string' && HEX32.test(l)).slice(0, this.limits.maxRevoked));
        const box = this.newBox(b.id, b.owner, key, this.openPush(b.push), revoked, b.expires);
        box.voip = this.voipEnabled ? this.openPush(b.voip) : null;
        this.boxes.set(b.id, box);
        this.byOwner.set(b.owner, b.id);
      }
    }
    let removed = 0;
    // Blobs der Sammel-Ablagen zuerst – die Einträge zählen danach ihre Verweise; ohne Verweis fallen sie weg.
    const blobDir = path.join(this.dir, BLOB_DIR);
    fs.mkdirSync(blobDir, { recursive: true, mode: 0o700 });
    for (const f of fs.readdirSync(blobDir)) {
      const m = BLOB_FILE.exec(f);
      const size = m ? fs.statSync(path.join(blobDir, f)).size : 0;
      if (!m || size <= 0) {
        fs.rmSync(path.join(blobDir, f), { force: true });
        continue;
      }
      this.blobs.set(m[1], { size, refs: 0 });
      this.total += size;
    }
    for (const entry of fs.readdirSync(this.dir, { withFileTypes: true })) {
      const full = path.join(this.dir, entry.name);
      if (entry.name === 'boxes.json.tmp') fs.rmSync(full, { force: true });
      // Nur, was nach einem Postfach aussieht – alles andere im Ordner bleibt unberührt.
      if (!entry.isDirectory() || !HEX32.test(entry.name)) continue;
      const box = this.boxes.get(entry.name);
      if (!box) {
        fs.rmSync(full, { recursive: true, force: true });
        continue;
      }
      for (const f of fs.readdirSync(full)) {
        const m = ITEM_FILE.exec(f);
        const item = m ? this.readHeader(path.join(full, f), m[1], now) : null;
        if (item === undefined) continue; // gerade nicht lesbar: liegen lassen, der nächste Start versucht es wieder
        if (!item || (item.blob && !this.blobs.has(item.blob))) {
          fs.rmSync(path.join(full, f), { force: true });
          removed += 1;
          continue;
        }
        this.addItem(box, item);
      }
    }
    for (const [id, blob] of [...this.blobs]) if (!blob.refs) this.unrefBlob(id, true);
    if (removed) this.log(`Postfach: ${removed} abgelaufene bzw. unvollständige Dateien entfernt`);
    this.persist(true);
  }

  /** Kopf einer Umschlag-Datei lesen; null = kaputt oder abgelaufen, undefined = Lesefehler des Systems. */
  readHeader(file, id, now) {
    let fd;
    try {
      fd = fs.openSync(file, 'r');
      const size = fs.fstatSync(fd).size;
      const head = Buffer.alloc(6);
      if (fs.readSync(fd, head, 0, 6, 0) !== 6 || !head.subarray(0, 4).equals(ITEM_MAGIC)) return null;
      const len = head.readUInt16BE(4);
      const json = Buffer.alloc(len);
      if (fs.readSync(fd, json, 0, len, 6) !== len) return null;
      const h = JSON.parse(json.toString('utf8'));
      if (!(h.exp > now) || !Number.isFinite(h.at) || typeof h.from !== 'string') return null;
      if (size - 6 - len < MIN_ENVELOPE) return null;
      const blob = typeof h.blob === 'string' && HEX32.test(h.blob) ? h.blob : null;
      return { id, at: h.at, exp: h.exp, from: h.from, wake: !!h.wake, slot: typeof h.slot === 'string' && SLOT.test(h.slot) ? h.slot : null, size, blob };
    } catch (e) {
      return e.syscall && e.code !== 'ENOENT' ? undefined : null;
    } finally {
      if (fd !== undefined) fs.closeSync(fd);
    }
  }

  /** Was ein Eintrag das Postfach kostet: die Datei und – bei einer Sammel-Ablage – der Blob, den der Besitzer mit lädt. */
  weightOf(item) {
    return item.size + (item.blob ? this.blobs.get(item.blob)?.size || 0 : 0);
  }

  /** [global] = auch Gesamtwerte und Blob-Verweise zählen (nicht beim Umziehen eines Postfachs, siehe move). */
  addItem(box, item, global = true) {
    box.items.set(item.id, item);
    box.lastAt = Math.max(box.lastAt, item.at);
    const weight = this.weightOf(item);
    box.bytes += weight;
    const s = box.senders.get(item.from) || { n: 0, bytes: 0 };
    s.n += 1;
    s.bytes += weight;
    box.senders.set(item.from, s);
    if (!global) return;
    this.total += item.size;
    this.items += 1;
    if (item.blob) this.blobs.get(item.blob).refs += 1;
  }

  dropItem(box, id) {
    const item = box.items.get(id);
    if (!item) return null;
    const weight = this.weightOf(item);
    box.items.delete(id);
    box.bytes -= weight;
    const s = box.senders.get(item.from);
    if (s) {
      s.n -= 1;
      s.bytes -= weight;
      if (s.n <= 0) box.senders.delete(item.from);
    }
    this.total -= item.size;
    this.items -= 1;
    if (this.dir) fs.promises.rm(this.itemFile(box.id, id), { force: true }).catch(() => {});
    if (item.blob) this.unrefBlob(item.blob);
    return item;
  }

  /**
   * Was für [box] gerade geschrieben wird (noch nicht in items): Anzahl und Gewicht, insgesamt und von Absender [from]. Ohne
   * das sähen viele gleichzeitige Ablagen alle denselben Stand und kämen zusammen an den Grenzen je Postfach und Absender vorbei.
   */
  writingOf(box, from) {
    const out = { n: 0, bytes: 0, fromN: 0, fromBytes: 0 };
    if (!box.writing) return out;
    for (const w of box.writing.values()) {
      out.n += 1;
      out.bytes += w.weight;
      if (w.from === from) {
        out.fromN += 1;
        out.fromBytes += w.weight;
      }
    }
    return out;
  }

  /**
   * Dateien eines nicht übernommenen Umschlags entfernen – auch die halb geschriebene und auch dort, wohin das Postfach
   * inzwischen umgezogen ist (move benennt den Ordner um, die Datei läge sonst ungezählt im neuen). Liegt dort inzwischen
   * derselbe Umschlag gültig (noch einmal abgelegt), bleibt er.
   */
  discard(box, itemId) {
    if (!this.dir) return;
    for (let b = box; b; b = b.movedTo) {
      const live = this.boxes.get(b.id);
      if (live?.items.has(itemId) || live?.writing?.has(itemId)) continue;
      const file = this.itemFile(b.id, itemId);
      fs.promises.rm(file, { force: true }).catch(() => {});
      fs.promises.rm(`${file}.tmp`, { force: true }).catch(() => {});
    }
  }

  /** Ein Verweis auf einen Blob weniger; beim letzten (bzw. mit [force], ohne Verweis) fällt er weg. */
  unrefBlob(blobId, force = false) {
    const blob = this.blobs.get(blobId);
    if (!blob) return;
    if (!force) blob.refs -= 1;
    if (blob.refs > 0) return;
    // Gerade für eine Sammel-Ablage in Arbeit: die räumt danach selbst auf.
    if (blob.writing) return;
    this.blobs.delete(blobId);
    this.total -= blob.size;
    if (this.dir) fs.promises.rm(this.blobFile(blobId), { force: true }).catch(() => {});
  }

  dropBox(box) {
    for (const id of [...box.items.keys()]) this.dropItem(box, id);
    this.boxes.delete(box.id);
    if (this.byOwner.get(box.owner) === box.id) this.byOwner.delete(box.owner);
    const client = this.online.get(box.id);
    if (client) this.online.delete(box.id);
    if (this.dir) fs.promises.rm(this.boxDir(box.id), { recursive: true, force: true }).catch(() => {});
    this.persist();
  }

  /** boxes.json schreiben – gebündelt ([SAVE_DELAY_MS]) bzw. sofort ([now]). */
  persist(now = false) {
    this.dirty = true;
    if (!this.dir) return;
    if (now) {
      clearTimeout(this.saveTimer);
      this.saveTimer = null;
      this.flush();
      return;
    }
    if (this.saveTimer) return;
    this.saveTimer = setTimeout(() => {
      this.saveTimer = null;
      this.flush();
    }, SAVE_DELAY_MS);
    this.saveTimer.unref?.();
  }

  flush() {
    if (!this.dir || !this.dirty) return;
    this.dirty = false;
    const boxes = [...this.boxes.values()].map((b) => ({
      id: b.id,
      owner: b.owner,
      key: this.sealKey(b.id, b.key),
      push: this.sealPush(b.push),
      ...(b.voip ? { voip: this.sealPush(b.voip) } : {}),
      revoked: [...b.revoked],
      expires: b.expires,
    }));
    try {
      writeAtomic(path.join(this.dir, 'boxes.json'), JSON.stringify({ format: FORMAT, boxes }));
    } catch (e) {
      this.dirty = true;
      this.log(`Postfach nicht gespeichert: ${e.message}`);
    }
  }

  close() {
    clearTimeout(this.saveTimer);
    this.saveTimer = null;
    this.flush();
  }

  // ---------------------------------------------------------------- Nachrichten

  /** Eine mbox-*-Nachricht der Steuerverbindung [client] (relay.js: Client mit key, address, send). */
  handle(client, m) {
    const ref = typeof m.ref === 'number' || typeof m.ref === 'string' ? m.ref : null;
    switch (m.t) {
      case 'mbox-open':
        client.send({ t: 'mbox-opened', ref, ...this.open(client, m) });
        break;
      case 'mbox-close':
        client.send({ t: 'mbox-closed', ref, removed: this.closeBox(client) });
        break;
      case 'mbox-fetch':
        this.fetch(client, m, ref);
        break;
      case 'mbox-ack':
        client.send({ t: 'mbox-acked', ref, removed: this.ack(client, m.ids) });
        break;
      case 'mbox-put':
        this.put(client, m).then(
          (r) => client.send({ t: 'mbox-stored', ref, ...r }),
          () => client.send({ t: 'mbox-stored', ref, status: 'invalid' }),
        );
        break;
      case 'mbox-fan':
        this.fan(client, m).then(
          (r) => client.send({ t: 'mbox-fanned', ref, ...r }),
          (e) => {
            this.log(`Postfach: Sammel-Ablage gescheitert (${e?.code || e?.message})`);
            client.send({ t: 'mbox-fanned', ref, blob: 'invalid', status: [], wake: [] });
          },
        );
        break;
      default:
        break;
    }
  }

  /** Steuerverbindung zu: nicht mehr „da“ für ihr Postfach. */
  disconnect(client) {
    this.rates.delete(client);
    this.fetching.get(client)?.();
    for (const [id, c] of this.online) if (c === client) this.online.delete(id);
  }

  rate(client, kind, limit, weight = 1) {
    let r = this.rates.get(client);
    if (!r) {
      r = { put: [], fetch: [] };
      this.rates.set(client, r);
    }
    return allow(r[kind], limit, this.now(), weight);
  }

  /** Postfach einrichten bzw. erneuern; gehört es schon einem anderen Schlüssel, nicht. */
  open(client, m) {
    if (typeof m.id !== 'string' || !HEX32.test(m.id) || typeof m.key !== 'string' || !HEX64.test(m.key)) return { ok: false, error: 'invalid' };
    const owner = this.ownerOf(client.key);
    const existing = this.boxes.get(m.id);
    if (existing && existing.owner !== owner) return { ok: false, error: 'taken' };
    const key = Buffer.from(m.key, 'hex');
    const push = this.waker && typeof m.push === 'string' && !this.waker.check(m.push).status ? m.push : null;
    const voip = this.voipEnabled && typeof m.voip === 'string' && VOIP_TOKEN.test(m.voip.toLowerCase()) ? m.voip.toLowerCase() : null;
    const revoked = new Set((Array.isArray(m.revoked) ? m.revoked : []).filter((l) => typeof l === 'string' && HEX32.test(l)).slice(0, this.limits.maxRevoked));
    const expires = this.boxExpiry();
    let box = existing;
    if (!box) {
      const previous = this.boxes.get(this.byOwner.get(owner));
      if (!previous && this.boxes.size >= this.limits.maxBoxes) return { ok: false, error: 'full' };
      if (!previous && !this.exempt.has(client.address)) {
        if (this.newBoxes.available(client.address) <= 0) return { ok: false, error: 'limited', retryAfter: this.newBoxes.retryAfter(client.address) };
        this.newBoxes.consume(client.address, 1);
      }
      box = this.newBox(m.id, owner, key, push, revoked, expires);
      box.voip = voip;
      if (previous) this.move(previous, box);
      this.boxes.set(box.id, box);
      this.byOwner.set(owner, box.id);
      if (this.dir) fs.mkdirSync(this.boxDir(box.id), { recursive: true, mode: 0o700 });
      this.persist();
    } else {
      const changed = !box.key.equals(key) || box.push !== push || box.voip !== voip || box.expires !== expires || box.revoked.size !== revoked.size || [...revoked].some((l) => !box.revoked.has(l));
      box.key = key;
      box.push = push;
      box.voip = voip;
      box.revoked = revoked;
      box.expires = expires;
      if (changed) this.persist();
    }
    this.online.set(box.id, client);
    box.wake = { last: 0, count: 0 };
    return { ok: true, count: box.items.size, bytes: box.bytes, wake: !!(this.waker && box.push), voip: !!box.voip, expires };
  }

  /** Neue Kennung desselben Besitzers (neues Geheimnis in der App): Inhalt mitnehmen, das alte Postfach fällt weg. */
  move(from, to) {
    if (this.dir) {
      try {
        fs.renameSync(this.boxDir(from.id), this.boxDir(to.id));
      } catch {
        fs.mkdirSync(this.boxDir(to.id), { recursive: true, mode: 0o700 });
      }
    }
    // Gesamtwerte und Blob-Verweise bleiben – nur die Zuordnung zum Postfach wechselt.
    for (const item of from.items.values()) this.addItem(to, item, false);
    // Für Ablagen, die gerade noch in das alte Postfach schreiben (discard).
    from.movedTo = to;
    this.boxes.delete(from.id);
    this.online.delete(from.id);
  }

  closeBox(client) {
    const box = this.boxes.get(this.byOwner.get(this.ownerOf(client.key)));
    if (!box) return 0;
    const n = box.items.size;
    this.dropBox(box);
    return n;
  }

  /** Bis zu fetchItems Umschläge bzw. fetchBytes nach [m.after] (Reihenfolge der Ablage), dann mbox-fetched. */
  async fetch(client, m, ref) {
    const box = this.boxes.get(this.byOwner.get(this.ownerOf(client.key)));
    const limited = this.rate(client, 'fetch', this.limits.fetchesPerMinute);
    if (limited) return client.send({ t: 'mbox-fetched', ref, count: 0, more: !!box?.items.size, busy: true, retryAfter: limited });
    if (!box || !box.items.size) return client.send({ t: 'mbox-fetched', ref, count: 0, more: false });
    const order = [...box.items.values()].sort((a, b) => a.at - b.at || (a.id < b.id ? -1 : 1));
    // Weiter nach dem zuletzt gelieferten Umschlag – auch, wenn er inzwischen bestätigt (gelöscht) ist (afterAt = seine Ablage).
    let start = 0;
    if (typeof m.after === 'string') {
      const i = order.findIndex((it) => it.id === m.after);
      if (i >= 0) start = i + 1;
      else if (Number.isFinite(m.afterAt)) {
        const j = order.findIndex((it) => it.at > m.afterAt || (it.at === m.afterAt && it.id > m.after));
        start = j < 0 ? order.length : j;
      }
    }
    const batch = [];
    let bytes = 0;
    for (let i = start; i < order.length && batch.length < this.limits.fetchItems; i += 1) {
      const weight = this.weightOf(order[i]);
      if (batch.length && bytes + weight > this.limits.fetchBytes) break;
      batch.push(order[i]);
      bytes += weight;
    }
    const more = start + batch.length < order.length;
    // Je Verbindung eine Abholung zur Zeit, je Adresse ein Teil des Ganzen: Wer anfragt und nicht liest, hielte sonst den Platz
    // aller anderen besetzt.
    const ip = client.address;
    const mine = this.inFlightByIp.get(ip) || 0;
    if (this.fetching.has(client) || this.inFlight + bytes > this.limits.inFlightBytes || (mine > 0 && mine + bytes > this.limits.inFlightPerIp && !this.exempt.has(ip))) {
      return client.send({ t: 'mbox-fetched', ref, count: 0, more: true, busy: true, retryAfter: 2 });
    }
    this.inFlight += bytes;
    this.inFlightByIp.set(ip, mine + bytes);
    const stalled = setTimeout(() => client.close(), this.limits.fetchStallMs);
    stalled.unref?.();
    const release = () => {
      if (this.fetching.get(client) !== release) return;
      this.fetching.delete(client);
      clearTimeout(stalled);
      this.inFlight -= bytes;
      const left = this.inFlightByIp.get(ip) - bytes;
      if (left > 0) this.inFlightByIp.set(ip, left);
      else this.inFlightByIp.delete(ip);
    };
    this.fetching.set(client, release);
    // Erst wenn alles an das Netz übergeben ist (oder die Verbindung weg), zählt es nicht mehr als unterwegs.
    let outstanding = 1;
    const flushed = () => {
      outstanding -= 1;
      if (outstanding === 0) release();
    };
    let sent = 0;
    try {
      for (const item of batch) {
        const env = await this.readEnvelope(box, item);
        if (!env) continue;
        // Sammel-Ablage: der Blob gleich mit – fehlt er, ist der Eintrag nutzlos und fällt weg.
        const blob = item.blob ? await this.readBlob(item.blob) : null;
        if (item.blob && !blob) {
          if (blob === null && box.items.get(item.id) === item) this.dropItem(box, item.id);
          continue;
        }
        outstanding += 1;
        const message = { t: 'mbox-item', ref, id: item.id, at: item.at, env: env.toString('base64') };
        if (blob) message.blob = blob.toString('base64');
        client.send(message, flushed);
        sent += 1;
      }
    } finally {
      flushed();
    }
    this.counts.fetched += sent;
    client.send({ t: 'mbox-fetched', ref, count: sent, more });
  }

  /** Umschlag aus der Datei (ohne Kopf); fehlt die Datei oder ist sie kaputt, fällt der Eintrag weg. */
  async readEnvelope(box, item) {
    if (!this.dir) return item.env || null;
    try {
      const raw = await fs.promises.readFile(this.itemFile(box.id, item.id));
      const len = raw.readUInt16BE(4);
      return raw.subarray(6 + len);
    } catch (e) {
      // Lesefehler des Systems (zu viele offene Dateien, Platte): Der Umschlag bleibt, die nächste Abholung bringt ihn.
      if (e.syscall && e.code !== 'ENOENT') return null;
      if (box.items.get(item.id) === item) this.dropItem(box, item.id);
      return null;
    }
  }

  /** Blob einer Sammel-Ablage; null = fehlt (Datei weg), undefined = gerade nicht lesbar. */
  async readBlob(blobId) {
    const blob = this.blobs.get(blobId);
    if (!blob) return null;
    if (!this.dir) return blob.data || null;
    try {
      return await fs.promises.readFile(this.blobFile(blobId));
    } catch (e) {
      return e.syscall && e.code !== 'ENOENT' ? undefined : null;
    }
  }

  /** Verarbeitet: sofort löschen. Nur im eigenen Postfach. */
  ack(client, ids) {
    const box = this.boxes.get(this.byOwner.get(this.ownerOf(client.key)));
    if (!box || !Array.isArray(ids)) return 0;
    let n = 0;
    for (const id of ids.slice(0, 1000)) {
      if (typeof id === 'string' && HEX32.test(id) && this.dropItem(box, id)) n += 1;
    }
    if (n) {
      this.counts.pickedUp += n;
      this.meter?.pickedUp(n);
    }
    // Abgeholt: Weckrufe fangen beim nächsten Mal wieder vorn an.
    box.wake = { last: 0, count: 0 };
    return n;
  }

  /** Umschlag-Datei schreiben; fehlt nur der Ordner des Postfachs (von Hand geleert, Sicherung ohne leere Ordner), ihn anlegen. */
  async writeItem(box, itemId, data) {
    try {
      await writeAtomicAsync(this.itemFile(box.id, itemId), data);
    } catch (e) {
      if (e.code !== 'ENOENT' || this.boxes.get(box.id) !== box) throw e;
      await fs.promises.mkdir(this.boxDir(box.id), { recursive: true, mode: 0o700 });
      await writeAtomicAsync(this.itemFile(box.id, itemId), data);
    }
  }

  /** Umschlag ablegen; liefert {status, wake?, retryAfter?}. */
  async put(client, m) {
    const reject = (status, extra = {}) => {
      this.counts.rejected += 1;
      return { status, ...extra };
    };
    const limited = this.rate(client, 'put', this.limits.putsPerMinute);
    if (limited) return reject('limited', { retryAfter: limited });
    if (typeof m.id !== 'string' || !HEX32.test(m.id) || typeof m.label !== 'string' || !HEX32.test(m.label) || typeof m.token !== 'string' || !HEX32.test(m.token) || typeof m.env !== 'string') {
      return reject('invalid');
    }
    const slot = m.slot ?? null;
    if (slot !== null && (typeof slot !== 'string' || !SLOT.test(slot))) return reject('invalid');
    const box = this.boxes.get(m.id);
    const now = this.now();
    if (!box || box.expires <= now) return reject('gone');
    if (box.revoked.has(m.label) || !crypto.timingSafeEqual(mailboxToken(box.key, Buffer.from(m.label, 'hex')), Buffer.from(m.token, 'hex'))) {
      return reject('denied');
    }
    if (m.env.length > Math.ceil(this.limits.maxEnvelope / 3) * 4 + 4) return reject('too-large');
    const env = Buffer.from(m.env, 'base64');
    if (env.length > this.limits.maxEnvelope) return reject('too-large');
    const parsed = parseEnvelope(env, now);
    if (!parsed) return reject('invalid');
    const wake = !!(this.waker && box.push);
    if (box.items.has(parsed.id) || box.writing?.has(parsed.id)) {
      this.counts.duplicate += 1;
      return { status: 'duplicate', wake };
    }
    const from = this.senderOf(box.id, m.label);
    const exp = Math.min(parsed.expiresAt, now + this.limits.days * DAY_MS);
    // Je Postfach streng steigend: Die Reihenfolge der Ablage ist die des Abholens (auch zwei in derselben Millisekunde).
    const at = Math.max(now, box.lastAt + 1);
    box.lastAt = at;
    const header = Buffer.from(JSON.stringify(slot ? { at, exp, from, wake: m.wake !== false, slot } : { at, exp, from, wake: m.wake !== false }));
    const size = 6 + header.length + env.length;
    const sender = box.senders.get(from) || { n: 0, bytes: 0 };
    // Was der neue Umschlag ersetzt (derselbe Absender, derselbe Platz), zählt für die Kontingente nicht mehr mit.
    const replaced = slot ? [...box.items.values()].filter((it) => it.from === from && it.slot === slot) : [];
    const freed = replaced.reduce((n, it) => n + it.size, 0);
    // Was gerade noch geschrieben wird, zählt mit – sonst kämen viele Ablagen auf einmal an den Grenzen vorbei.
    const busy = this.writingOf(box, from);
    if (
      box.items.size - replaced.length + busy.n >= this.limits.boxItems ||
      box.bytes - freed + busy.bytes + size > this.limits.boxBytes ||
      sender.n - replaced.length + busy.fromN >= this.limits.senderItems ||
      sender.bytes - freed + busy.fromBytes + size > this.limits.senderBytes ||
      this.total - freed + size > this.limits.totalBytes
    ) {
      return reject('full');
    }
    if (this.quota.available(client.address) < size) return reject('limited', { retryAfter: this.quota.retryAfter(client.address) });
    this.quota.consume(client.address, size);
    const item = { id: parsed.id, at, exp, from, wake: m.wake !== false, slot, size };
    box.writing = box.writing || new Map();
    box.writing.set(item.id, { from, weight: size });
    this.total += size;
    try {
      if (this.dir) {
        const head = Buffer.alloc(6);
        ITEM_MAGIC.copy(head, 0);
        head.writeUInt16BE(header.length, 4);
        await this.writeItem(box, item.id, Buffer.concat([head, header, env]));
      } else {
        item.env = env;
      }
    } catch (e) {
      this.log(`Postfach: Umschlag nicht gespeichert (${e.code || e.message})`);
      box.writing.delete(item.id);
      this.discard(box, item.id);
      // Scheiterte es, weil das Postfach inzwischen weg oder umgezogen ist (Ordner fort), heißt das nicht „voll“.
      if (this.boxes.get(box.id) !== box) return { status: 'gone' };
      return reject('full');
    } finally {
      this.total -= size;
      box.writing.delete(item.id);
    }
    // Inzwischen gelöscht (Postfach geschlossen) oder umgezogen (neue Kennung)? Dann die Datei wieder weg.
    if (this.boxes.get(box.id) !== box) {
      this.discard(box, item.id);
      return { status: 'gone' };
    }
    this.addItem(box, item);
    // Platz: Ältere desselben Absenders fallen weg (auch einer, der gleichzeitig geschrieben wurde – es bleibt der jüngste).
    if (slot) {
      for (const it of [...box.items.values()]) {
        if (it !== item && it.from === from && it.slot === slot && it.at < item.at && this.dropItem(box, it.id)) this.counts.replaced += 1;
      }
    }
    this.counts.stored += 1;
    this.meter?.deposited(1);
    const owner = this.online.get(box.id);
    if (owner && !owner.closed) owner.send({ t: 'mbox-new', count: box.items.size });
    else if (item.wake) this.wakeOwner(box, false);
    return { status: 'stored', wake };
  }

  /**
   * Sammel-Ablage: ein Blob (Daten in `blob` oder Verweis `blobId` auf einen schon gespeicherten) und je Empfänger-Gerät ein
   * kleiner Umschlag mit Postfach, Label und Token – jeder Eintrag geprüft wie mbox-put. Liefert {blob, status, wake, retryAfter?}.
   */
  async fan(client, m) {
    const items = Array.isArray(m.items) ? m.items : null;
    const fail = (blob, extra = {}) => {
      this.counts.rejected += 1;
      return { blob, status: (items || []).map(() => blob), wake: (items || []).map(() => false), ...extra };
    };
    if (!items || !items.length || items.length > this.limits.fanItems) return fail('invalid');
    const limited = this.rate(client, 'put', this.limits.putsPerMinute, Math.ceil(items.length / FAN_ITEMS_PER_PUT));
    if (limited) return fail('limited', { retryAfter: limited });
    const now = this.now();

    // Blob: neu (Daten), schon da (gleiche Daten bzw. Verweis) oder fehlt.
    let blobId;
    let data = null;
    if (typeof m.blob === 'string') {
      if (m.blob.length > Math.ceil(this.limits.maxBlob / 3) * 4 + 4) return fail('too-large');
      data = Buffer.from(m.blob, 'base64');
      if (data.length > this.limits.maxBlob) return fail('too-large');
      if (data.length < 17) return fail('invalid');
      blobId = sha256(data).subarray(0, 16).toString('hex');
    } else if (typeof m.blobId === 'string' && HEX32.test(m.blobId)) {
      blobId = m.blobId;
      if (!this.blobs.has(blobId)) return fail('missing');
    } else {
      return fail('invalid');
    }
    const known = this.blobs.get(blobId);
    const blobSize = known ? known.size : data.length;

    // Einträge prüfen wie mbox-put; der Blob zählt für jedes Postfach (und jeden Absender darin) mit.
    const status = items.map(() => 'invalid');
    const wakes = items.map(() => false);
    const accepted = [];
    const pending = new Map(); // Postfach → {ids, n, bytes, from: Map(from → {n, bytes})} dieser Anfrage
    let fileBytes = 0;
    for (let i = 0; i < items.length; i += 1) {
      const it = items[i];
      if (!it || typeof it.id !== 'string' || !HEX32.test(it.id) || typeof it.label !== 'string' || !HEX32.test(it.label) || typeof it.token !== 'string' || !HEX32.test(it.token) || typeof it.env !== 'string') continue;
      const box = this.boxes.get(it.id);
      if (!box || box.expires <= now) {
        status[i] = 'gone';
        continue;
      }
      if (box.revoked.has(it.label) || !crypto.timingSafeEqual(mailboxToken(box.key, Buffer.from(it.label, 'hex')), Buffer.from(it.token, 'hex'))) {
        status[i] = 'denied';
        continue;
      }
      if (it.env.length > Math.ceil(this.limits.fanEnvelope / 3) * 4 + 4) {
        status[i] = 'too-large';
        continue;
      }
      const env = Buffer.from(it.env, 'base64');
      if (env.length > this.limits.fanEnvelope) {
        status[i] = 'too-large';
        continue;
      }
      const parsed = parseEnvelope(env, now);
      if (!parsed) continue;
      wakes[i] = !!(this.waker && box.push);
      const here = pending.get(box) || { ids: new Set(), n: 0, bytes: 0, from: new Map() };
      if (box.items.has(parsed.id) || box.writing?.has(parsed.id) || here.ids.has(parsed.id)) {
        status[i] = 'duplicate';
        this.counts.duplicate += 1;
        continue;
      }
      const from = this.senderOf(box.id, it.label);
      const exp = Math.min(parsed.expiresAt, now + this.limits.days * DAY_MS);
      const at = Math.max(now, box.lastAt + 1);
      const header = Buffer.from(JSON.stringify({ at, exp, from, wake: it.wake !== false, blob: blobId }));
      const size = 6 + header.length + env.length;
      const weight = size + blobSize;
      const sender = box.senders.get(from) || { n: 0, bytes: 0 };
      const mine = here.from.get(from) || { n: 0, bytes: 0 };
      // Auch hier zählt mit, was andere Ablagen gerade noch in dieses Postfach schreiben.
      const busy = this.writingOf(box, from);
      if (
        box.items.size + busy.n + here.n >= this.limits.boxItems ||
        box.bytes + busy.bytes + here.bytes + weight > this.limits.boxBytes ||
        sender.n + busy.fromN + mine.n >= this.limits.senderItems ||
        sender.bytes + busy.fromBytes + mine.bytes + weight > this.limits.senderBytes
      ) {
        status[i] = 'full';
        continue;
      }
      box.lastAt = at;
      here.ids.add(parsed.id);
      here.n += 1;
      here.bytes += weight;
      mine.n += 1;
      mine.bytes += weight;
      here.from.set(from, mine);
      pending.set(box, here);
      fileBytes += size;
      accepted.push({ i, box, header, env, item: { id: parsed.id, at, exp, from, wake: it.wake !== false, slot: null, size, blob: blobId } });
    }
    if (!accepted.length) {
      this.counts.rejected += 1;
      return { blob: known ? 'duplicate' : 'unused', status, wake: wakes };
    }
    // Kontingente: der Blob einmal (Adresse, Gesamtspeicher), dazu die kleinen Umschläge.
    const cost = (known ? 0 : blobSize) + fileBytes;
    const rejectAll = (s, extra = {}) => {
      for (const a of accepted) status[a.i] = s;
      this.counts.rejected += 1;
      return { blob: s, status, wake: wakes, ...extra };
    };
    if (this.total + cost > this.limits.totalBytes) return rejectAll('full');
    if (this.quota.available(client.address) < cost) return rejectAll('limited', { retryAfter: this.quota.retryAfter(client.address) });
    this.quota.consume(client.address, cost);

    // Schreiben: erst der Blob (einmal), dann die Einträge. Solange geschrieben wird, fällt der Blob nicht weg.
    const blob = known || { size: blobSize, refs: 0 };
    blob.writing = (blob.writing || 0) + 1;
    if (!known) {
      this.blobs.set(blobId, blob);
      this.total += blobSize;
    }
    for (const a of accepted) {
      a.box.writing = a.box.writing || new Map();
      a.box.writing.set(a.item.id, { from: a.item.from, weight: a.item.size + blobSize });
    }
    this.total += fileBytes;
    const written = [];
    const failed = [];
    try {
      if (!known) {
        if (this.dir) await writeAtomicAsync(this.blobFile(blobId), data);
        else blob.data = data;
      }
      // In kleinen Gruppen parallel – je Datei atomar wie mbox-put.
      for (let k = 0; k < accepted.length; k += 16) {
        const group = accepted.slice(k, k + 16);
        const results = await Promise.allSettled(
          group.map(async (a) => {
            if (this.dir) {
              const head = Buffer.alloc(6);
              ITEM_MAGIC.copy(head, 0);
              head.writeUInt16BE(a.header.length, 4);
              await this.writeItem(a.box, a.item.id, Buffer.concat([head, a.header, a.env]));
            } else {
              a.item.env = a.env;
            }
          }),
        );
        results.forEach((r, j) => {
          if (r.status === 'fulfilled') written.push(group[j]);
          else {
            status[group[j].i] = 'full';
            failed.push(group[j]);
          }
        });
      }
    } catch (e) {
      this.log(`Postfach: Blob nicht gespeichert (${e.code || e.message})`);
      written.length = 0;
      for (const a of accepted) status[a.i] = 'full';
    } finally {
      this.total -= fileBytes;
      for (const a of accepted) a.box.writing.delete(a.item.id);
      blob.writing -= 1;
      if (!blob.writing) delete blob.writing;
    }
    for (const a of failed) this.discard(a.box, a.item.id);
    let stored = 0;
    const touched = new Set();
    for (const a of written) {
      // Inzwischen gelöscht (Postfach geschlossen) oder umgezogen (neue Kennung)? Dann die Datei wieder weg.
      if (this.boxes.get(a.box.id) !== a.box) {
        this.discard(a.box, a.item.id);
        status[a.i] = 'gone';
        continue;
      }
      this.addItem(a.box, a.item);
      status[a.i] = 'stored';
      stored += 1;
      touched.add(a.box);
    }
    // Kein Eintrag geblieben (und keiner von früher): der Blob ist nutzlos.
    if (!blob.refs) this.unrefBlob(blobId, true);
    this.counts.stored += stored;
    this.counts.fanned += 1;
    this.counts.fanItems += stored;
    if (stored) this.meter?.deposited(stored);
    for (const box of touched) {
      const owner = this.online.get(box.id);
      if (owner && !owner.closed) owner.send({ t: 'mbox-new', count: box.items.size });
      else if ([...box.items.values()].some((it) => it.blob === blobId && it.wake)) this.wakeOwner(box, false);
    }
    return { blob: known ? 'duplicate' : 'stored', status, wake: wakes };
  }

  // ---------------------------------------------------------------- Wecken und Aufräumen

  /** Besitzer wecken – nach einer Ablage sofort (höchstens alle 30 s), sonst nach Plan ([WAKE_GAPS_MS], [scheduled]). */
  wakeOwner(box, scheduled) {
    if (!this.waker || !box.push) return;
    const now = this.now();
    const w = box.wake;
    if (scheduled) {
      // Noch nie geweckt (etwa nach einem Neustart des Nodes, oder er war bei der Ablage verbunden und holte nicht ab): gleich.
      const gap = WAKE_GAPS_MS[Math.min(Math.max(0, w.count - 1), WAKE_GAPS_MS.length - 1)];
      if (w.last && now - w.last < gap) return;
    } else if (w.last && now - w.last < MIN_WAKE_GAP_MS) {
      return;
    }
    if (w.retryAt > now) return;
    const before = { last: w.last, count: w.count };
    w.last = now;
    w.count += 1;
    this.waker.wake(box.push, { client: `mbox:${box.id}`, address: 'mailbox', internal: true }).then((r) => {
      if (r?.status === 'limited') {
        // Nicht hinausgegangen: zählt nicht – sonst hieße der nächste Versuch laut Plan erst in Stunden.
        if (box.wake === w && w.last === now) Object.assign(w, before, { retryAt: now + (r.retryAfter || 60) * 1000 });
        return;
      }
      this.counts.woken += 1;
      // Adresse ungültig oder abgemeldet: vergessen, bis der Besitzer eine neue nennt.
      if (r?.status === 'gone' && this.boxes.get(box.id) === box) {
        box.push = null;
        this.persist();
      }
    });
  }

  /**
   * Für einen Anruf (callwake.js): VoIP-Token des Geräts mit dem Schlüssel [key], sofern es hier ein Postfach hat – sonst null.
   */
  voipFor(key) {
    if (!this.voipEnabled || typeof key !== 'string' || !/^[0-9a-f]{64}$/.test(key)) return null;
    const box = this.boxes.get(this.byOwner.get(this.ownerOf(key)));
    if (!box?.voip) return null;
    return { box, token: box.voip };
  }

  /** Apple kennt das VoIP-Token nicht (mehr): vergessen, bis das Gerät ein neues nennt. */
  forgetVoip(box, token) {
    if (this.boxes.get(box.id) !== box || box.voip !== token) return;
    box.voip = null;
    this.persist();
  }

  /** Abgelaufene Umschläge und Postfächer entfernen, fällige Weckrufe schicken (jede Minute, siehe relay.js). */
  sweep() {
    const now = this.now();
    for (const box of [...this.boxes.values()]) {
      if (box.expires <= now) {
        this.dropBox(box);
        continue;
      }
      let waiting = false;
      for (const item of [...box.items.values()]) {
        if (item.exp <= now) {
          this.dropItem(box, item.id);
          this.counts.expired += 1;
        } else if (item.wake) {
          waiting = true;
        }
      }
      if (waiting && !this.online.has(box.id)) this.wakeOwner(box, true);
    }
    this.quota.sweep();
    this.newBoxes.sweep();
  }
}

module.exports = { Mailboxes, mailboxToken, parseEnvelope, DEFAULT_LIMITS: { ...DEFAULT_LIMITS }, MAX_FAN_MESSAGE };
