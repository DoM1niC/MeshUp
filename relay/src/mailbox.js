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
 *   {t:"mbox-open", id, key, push?, revoked?, ref}  Postfach einrichten bzw. erneuern (bei jedem Verbinden)
 *   {t:"mbox-close", ref}                           eigenes Postfach samt Inhalt löschen
 *   {t:"mbox-fetch", after?, afterAt?, ref}         abholen (ab dem Umschlag nach after, abgelegt um afterAt)
 *   {t:"mbox-ack", ids, ref}                        verarbeitet – sofort löschen
 *   {t:"mbox-put", id, label, token, env, wake?, slot?, ref}  Umschlag (Base64) ablegen
 * Node → Gerät:
 *   {t:"mbox-opened", ref, ok, count, bytes, wake, expires} bzw. {…, ok:false, error}
 *   {t:"mbox-closed", ref, removed}
 *   {t:"mbox-item", ref, id, at, env} … {t:"mbox-fetched", ref, count, more, busy?, retryAfter?}
 *   {t:"mbox-acked", ref, removed}
 *   {t:"mbox-stored", ref, status, wake?, retryAfter?}  stored, duplicate, denied, gone, full, too-large, invalid, limited
 *   {t:"mbox-new", count}                           an den verbundenen Besitzer, sobald etwas abgelegt wurde
 *
 * Gespeichert (unter <data>/mailbox, Verzeichnisse 0700, Dateien 0600, atomar geschrieben):
 *   boxes.json        je Postfach: id, owner (HMAC), Schlüssel und Push-Adresse versiegelt (ohne Geheimnis des Nodes
 *                     nicht lesbar), gesperrte Kennungen, Ablauf (auf Tage gerundet, 30 Tage nach dem letzten Einrichten)
 *   <id>/<Umschlag-ID>.mbx  ein Umschlag: „MBX1“ | u16 Länge | Kopf (JSON: at, exp, from, wake, slot?) | Umschlag
 *                     from = HMAC(Geheimnis, id ‖ label), 8 Byte – nur für die Kontingente je Absender
 * Beim Start fallen Abgelaufenes, Unbekanntes und halb Geschriebenes weg. Protokolliert wird nichts mit Schlüsseln,
 * Kennungen oder Adressen.
 *
 * Wecken: Nennt der Besitzer beim Einrichten seine Push-Adresse (nur Rechner, an die dieser Node wecken darf, siehe
 * wake.js), weckt ihn der Node nach einer Ablage – sofort, dann nach 2, 10, 30 Minuten, 2, 6 und 12 Stunden, solange
 * Weckendes wartet und er nicht verbunden ist. Bestätigungen (wake: false) wecken nie.
 *
 * Plätze (`slot`, Fähigkeit `slots` in mbox): Ein Umschlag mit Platz ersetzt beim Ablegen den bisherigen desselben Absenders mit
 * demselben Platz – für Hinweise, von denen nur der neueste zählt („zuletzt online“, die App legt ihn bei jedem Schließen neu
 * ab). So füllen sie das Postfach nicht. Ältere Nodes kennen keine Plätze; die App legt solche Umschläge dort nicht ab.
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { DailyQuota } = require('./directory');

const DAY_MS = 24 * 3600 * 1000;
const MINUTE_MS = 60000;
const FORMAT = 1;
const HEX32 = /^[0-9a-f]{32}$/;
const HEX64 = /^[0-9a-f]{64}$/;
const SLOT = /^[a-z]{1,16}$/;
const ITEM_FILE = /^([0-9a-f]{32})\.mbx$/;
const ITEM_MAGIC = Buffer.from('MBX1');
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
  fetchItems: 16, // je Abholung höchstens …
  fetchBytes: 1536 * 1024, // … und so viele Bytes (mindestens ein Umschlag)
  inFlightBytes: 16 * 1024 * 1024, // abgeholt, aber noch nicht an das Netz übergeben – alle zusammen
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
    fs.writeSync(fd, data);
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
    await handle.writeFile(data);
    await handle.sync();
  } finally {
    await handle.close();
  }
  await fs.promises.rename(tmp, file);
}

/** Kurze Gleitfenster-Grenze je Verbindung (Zeitstempel der letzten Minute). */
function allow(times, limit, now) {
  while (times.length && now - times[0] >= MINUTE_MS) times.shift();
  if (times.length >= limit) return Math.max(1, Math.ceil((times[0] + MINUTE_MS - now) / 1000));
  times.push(now);
  return 0;
}

class Mailboxes {
  /**
   * @param {{dir: string|null, secret: Buffer, limits?: object, now?: () => number, log?: (m: string) => void,
   *          waker?: import('./wake').WakeProxy|null, meter?: import('./stats').NodeStats|null}} options
   *   dir: Datenordner des Postfachs (null: nur im Speicher – Tests); secret: aus dem privaten Schlüssel des Nodes; waker:
   *   Weckrufe an die Besitzer (ohne: keine); meter: öffentliche Statistik (nur Zähler).
   */
  constructor({ dir = null, secret, limits = {}, now = () => Date.now(), log = () => {}, waker = null, meter = null }) {
    if (!Buffer.isBuffer(secret) || secret.length < 32) throw new Error('Postfach braucht ein Geheimnis');
    this.dir = dir;
    this.secret = secret;
    this.limits = { ...DEFAULT_LIMITS, ...limits };
    this.now = now;
    this.log = log;
    this.waker = waker?.enabled ? waker : null;
    this.meter = meter;
    /** Abgelegte Bytes je Adresse (IPv6: /64) und Tag – nur im Speicher. */
    this.quota = new DailyQuota(this.limits.bytesPerIpPerDay, now);
    /** id → Postfach {id, owner, key, push, revoked, expires, items: Map, bytes, senders: Map, wake} */
    this.boxes = new Map();
    this.byOwner = new Map(); // owner (HMAC) → id
    /** Verbundene Besitzer: id → Steuerverbindung (für mbox-new, und wer da ist, wird nicht geweckt). */
    this.online = new Map();
    /** Je Verbindung: Zeitstempel der letzten Ablagen bzw. Abholungen (Gleitfenster einer Minute). */
    this.rates = new Map();
    this.total = 0; // belegte Bytes (Dateien), samt gerade geschriebener
    this.items = 0;
    this.inFlight = 0;
    this.counts = { stored: 0, duplicate: 0, replaced: 0, rejected: 0, fetched: 0, pickedUp: 0, expired: 0, woken: 0 };
    this.saveTimer = null;
    this.dirty = false;
  }

  /** Für Handshake-Nachricht 2 (`mbox`): Grenzen, die die App beim Ablegen braucht. */
  info() {
    return { v: 1, max: this.limits.maxEnvelope, days: this.limits.days, wake: !!this.waker, slots: true };
  }

  /** Für die öffentliche Statistik: nur Gesamtwerte. */
  usage() {
    return { items: this.items, bytes: this.total };
  }

  /** Für den Status (nur localhost): Gesamtwerte und Zähler. */
  stats() {
    return { boxes: this.boxes.size, items: this.items, bytes: this.total, ...this.counts };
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

  /** Ablauf eines Postfachs: auf das nächste volle Tagesende (UTC) gerundet – verrät nicht, wann genau erneuert wurde. */
  boxExpiry() {
    return Math.ceil((this.now() + BOX_TTL_MS) / DAY_MS) * DAY_MS;
  }

  newBox(id, owner, key, push, revoked, expires) {
    return { id, owner, key, push, revoked, expires, items: new Map(), bytes: 0, senders: new Map(), wake: { last: 0, count: 0 }, lastAt: 0 };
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
        this.boxes.set(b.id, this.newBox(b.id, b.owner, key, this.openPush(b.push), revoked, b.expires));
        this.byOwner.set(b.owner, b.id);
      }
    }
    let removed = 0;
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
        if (!item) {
          fs.rmSync(path.join(full, f), { force: true });
          removed += 1;
          continue;
        }
        this.addItem(box, item);
      }
    }
    if (removed) this.log(`Postfach: ${removed} abgelaufene bzw. unvollständige Dateien entfernt`);
    this.persist(true);
  }

  /** Kopf einer Umschlag-Datei lesen; null = kaputt oder abgelaufen. */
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
      return { id, at: h.at, exp: h.exp, from: h.from, wake: !!h.wake, slot: typeof h.slot === 'string' && SLOT.test(h.slot) ? h.slot : null, size };
    } catch {
      return null;
    } finally {
      if (fd !== undefined) fs.closeSync(fd);
    }
  }

  addItem(box, item) {
    box.items.set(item.id, item);
    box.lastAt = Math.max(box.lastAt, item.at);
    box.bytes += item.size;
    const s = box.senders.get(item.from) || { n: 0, bytes: 0 };
    s.n += 1;
    s.bytes += item.size;
    box.senders.set(item.from, s);
    this.total += item.size;
    this.items += 1;
  }

  dropItem(box, id) {
    const item = box.items.get(id);
    if (!item) return null;
    box.items.delete(id);
    box.bytes -= item.size;
    const s = box.senders.get(item.from);
    if (s) {
      s.n -= 1;
      s.bytes -= item.size;
      if (s.n <= 0) box.senders.delete(item.from);
    }
    this.total -= item.size;
    this.items -= 1;
    if (this.dir) fs.promises.rm(this.itemFile(box.id, id), { force: true }).catch(() => {});
    return item;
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
      default:
        break;
    }
  }

  /** Steuerverbindung zu: nicht mehr „da“ für ihr Postfach. */
  disconnect(client) {
    this.rates.delete(client);
    for (const [id, c] of this.online) if (c === client) this.online.delete(id);
  }

  rate(client, kind, limit) {
    let r = this.rates.get(client);
    if (!r) {
      r = { put: [], fetch: [] };
      this.rates.set(client, r);
    }
    return allow(r[kind], limit, this.now());
  }

  /** Postfach einrichten bzw. erneuern; gehört es schon einem anderen Schlüssel, nicht. */
  open(client, m) {
    if (typeof m.id !== 'string' || !HEX32.test(m.id) || typeof m.key !== 'string' || !HEX64.test(m.key)) return { ok: false, error: 'invalid' };
    const owner = this.ownerOf(client.key);
    const existing = this.boxes.get(m.id);
    if (existing && existing.owner !== owner) return { ok: false, error: 'taken' };
    const key = Buffer.from(m.key, 'hex');
    const push = this.waker && typeof m.push === 'string' && !this.waker.check(m.push).status ? m.push : null;
    const revoked = new Set((Array.isArray(m.revoked) ? m.revoked : []).filter((l) => typeof l === 'string' && HEX32.test(l)).slice(0, this.limits.maxRevoked));
    const expires = this.boxExpiry();
    let box = existing;
    if (!box) {
      const previous = this.boxes.get(this.byOwner.get(owner));
      if (!previous && this.boxes.size >= this.limits.maxBoxes) return { ok: false, error: 'full' };
      box = this.newBox(m.id, owner, key, push, revoked, expires);
      if (previous) this.move(previous, box);
      this.boxes.set(box.id, box);
      this.byOwner.set(owner, box.id);
      if (this.dir) fs.mkdirSync(this.boxDir(box.id), { recursive: true, mode: 0o700 });
      this.persist();
    } else {
      const changed = !box.key.equals(key) || box.push !== push || box.expires !== expires || box.revoked.size !== revoked.size || [...revoked].some((l) => !box.revoked.has(l));
      box.key = key;
      box.push = push;
      box.revoked = revoked;
      box.expires = expires;
      if (changed) this.persist();
    }
    this.online.set(box.id, client);
    box.wake = { last: 0, count: 0 };
    return { ok: true, count: box.items.size, bytes: box.bytes, wake: !!(this.waker && box.push), expires };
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
    for (const item of from.items.values()) this.addItem(to, item);
    this.total -= from.bytes;
    this.items -= from.items.size;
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
      if (batch.length && bytes + order[i].size > this.limits.fetchBytes) break;
      batch.push(order[i]);
      bytes += order[i].size;
    }
    const more = start + batch.length < order.length;
    if (this.inFlight + bytes > this.limits.inFlightBytes) {
      return client.send({ t: 'mbox-fetched', ref, count: 0, more: true, busy: true, retryAfter: 2 });
    }
    this.inFlight += bytes;
    // Erst wenn alles an das Netz übergeben ist (oder die Verbindung weg), zählt es nicht mehr als unterwegs.
    let outstanding = 1;
    const flushed = () => {
      outstanding -= 1;
      if (outstanding === 0) this.inFlight -= bytes;
    };
    let sent = 0;
    try {
      for (const item of batch) {
        const env = await this.readEnvelope(box, item);
        if (!env) continue;
        outstanding += 1;
        client.send({ t: 'mbox-item', ref, id: item.id, at: item.at, env: env.toString('base64') }, flushed);
        sent += 1;
      }
    } finally {
      flushed();
    }
    this.counts.fetched += sent;
    client.send({ t: 'mbox-fetched', ref, count: sent, more });
  }

  /** Umschlag aus der Datei (ohne Kopf); fehlt die Datei, fällt der Eintrag weg. */
  async readEnvelope(box, item) {
    if (!this.dir) return item.env || null;
    try {
      const raw = await fs.promises.readFile(this.itemFile(box.id, item.id));
      const len = raw.readUInt16BE(4);
      return raw.subarray(6 + len);
    } catch {
      if (box.items.get(item.id) === item) this.dropItem(box, item.id);
      return null;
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
    if (
      box.items.size - replaced.length + (box.writing?.size || 0) >= this.limits.boxItems ||
      box.bytes - freed + size > this.limits.boxBytes ||
      sender.n - replaced.length >= this.limits.senderItems ||
      sender.bytes - freed + size > this.limits.senderBytes ||
      this.total - freed + size > this.limits.totalBytes
    ) {
      return reject('full');
    }
    if (this.quota.available(client.address) < size) return reject('limited', { retryAfter: this.quota.retryAfter(client.address) });
    this.quota.consume(client.address, size);
    const item = { id: parsed.id, at, exp, from, wake: m.wake !== false, slot, size };
    box.writing = box.writing || new Set();
    box.writing.add(item.id);
    this.total += size;
    try {
      if (this.dir) {
        const head = Buffer.alloc(6);
        ITEM_MAGIC.copy(head, 0);
        head.writeUInt16BE(header.length, 4);
        await writeAtomicAsync(this.itemFile(box.id, item.id), Buffer.concat([head, header, env]));
      } else {
        item.env = env;
      }
    } catch (e) {
      this.log(`Postfach: Umschlag nicht gespeichert (${e.code || e.message})`);
      return reject('full');
    } finally {
      this.total -= size;
      box.writing.delete(item.id);
    }
    // Inzwischen gelöscht (Postfach geschlossen)? Dann die Datei wieder weg.
    if (this.boxes.get(box.id) !== box) {
      if (this.dir) fs.promises.rm(this.itemFile(box.id, item.id), { force: true }).catch(() => {});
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
    w.last = now;
    w.count += 1;
    this.counts.woken += 1;
    this.waker.wake(box.push, { client: `mbox:${box.id}`, address: 'mailbox' }).then((r) => {
      // Adresse ungültig oder abgemeldet: vergessen, bis der Besitzer eine neue nennt.
      if (r?.status === 'gone' && this.boxes.get(box.id) === box) {
        box.push = null;
        this.persist();
      }
    });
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
  }
}

module.exports = { Mailboxes, mailboxToken, parseEnvelope, DEFAULT_LIMITS: { ...DEFAULT_LIMITS } };
