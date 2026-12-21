'use strict';

/**
 * Offline-Warteschlange je Gerät (Plan §5.9): Das Gateway ist immer online und hält für jedes Gerät des Besitzers die
 * versiegelten Umschläge, bis das Gerät sie quittiert (DONE) – höchstens bis zum Ablauf des Umschlags (14 Tage).
 *
 * Die Umschläge sind schon Ende-zu-Ende verschlüsselt (Noise X an das Gerät). Auf der Platte liegt trotzdem nichts im
 * Klaren – auch nicht Kopf, Größe der Inhalte oder ob ein Eintrag weckt: je Umschlag eine Datei
 * queue/<Gerät, 16 Hex>/<Umschlag-ID>.q mit ChaCha20-Poly1305 unter einem Schlüssel, der aus dem privaten Schlüssel B
 * abgeleitet ist (HMAC, „MeshUp-gateway-queue/1“), zufälliger Nonce, Gerät und ID als zusätzliche Daten.
 *
 *   Datei = nonce(12) | Chiffretext(u32 Kopflänge | Kopf-JSON | Umschlag) | Tag(16)
 *
 * Im Speicher steht nur ein Verzeichnis der Einträge (ID, Ablauf, Quittungs-Hash, weckt?, Größe).
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { ensureDir } = require('./store');

/** Umschläge ohne bekanntes Gerät (devices.json weg) so lange aufheben – länger lebt kein Umschlag. */
const ORPHAN_MS = 15 * 24 * 3600 * 1000;

const DEFAULT_MAX_PER_DEVICE = 20000;
const DEFAULT_MAX_BYTES_PER_DEVICE = 512 * 1024 * 1024;

class EnvelopeQueue {
  /**
   * @param {{dir: string, secret: Buffer, now?: () => number, maxPerDevice?: number, maxBytesPerDevice?: number, log?: Function}} o
   *   secret: privater Schlüssel B (daraus wird der Schlüssel der Ablage abgeleitet).
   */
  constructor({ dir, secret, now = () => Date.now(), maxPerDevice = DEFAULT_MAX_PER_DEVICE, maxBytesPerDevice = DEFAULT_MAX_BYTES_PER_DEVICE, log = () => {} }) {
    this.dir = dir;
    this.key = crypto.createHmac('sha256', secret).update('MeshUp-gateway-queue/1').digest();
    this.now = now;
    this.maxPerDevice = maxPerDevice;
    this.maxBytesPerDevice = maxBytesPerDevice;
    this.log = log;
    /** Gerät (64 Hex) → Map<ID, Eintrag> in Einfügereihenfolge. */
    this.devices = new Map();
    /** ID → Gerät (für DONE, das nur die ID nennt). */
    this.owner = new Map();
    /** Gerät → Summe der Umschlaggrößen (laufend geführt – enforceLimits summierte sonst bei jedem add alles neu). */
    this.sizes = new Map();
    ensureDir(dir);
    this.load();
  }

  folder(device) {
    return path.join(this.dir, device.slice(0, 16));
  }

  file(device, id) {
    return path.join(this.folder(device), `${id}.q`);
  }

  seal(device, id, header, envelope) {
    const head = Buffer.from(JSON.stringify(header));
    const plain = Buffer.concat([Buffer.alloc(4), head, envelope]);
    plain.writeUInt32BE(head.length, 0);
    const nonce = crypto.randomBytes(12);
    const c = crypto.createCipheriv('chacha20-poly1305', this.key, nonce, { authTagLength: 16 });
    c.setAAD(Buffer.from(`${device}:${id}`), { plaintextLength: plain.length });
    return Buffer.concat([nonce, c.update(plain), c.final(), c.getAuthTag()]);
  }

  open(device, id, bytes) {
    const nonce = bytes.subarray(0, 12);
    const body = bytes.subarray(12, bytes.length - 16);
    const d = crypto.createDecipheriv('chacha20-poly1305', this.key, nonce, { authTagLength: 16 });
    d.setAAD(Buffer.from(`${device}:${id}`), { plaintextLength: body.length });
    d.setAuthTag(bytes.subarray(bytes.length - 16));
    const plain = Buffer.concat([d.update(body), d.final()]);
    const len = plain.readUInt32BE(0);
    return { header: JSON.parse(plain.subarray(4, 4 + len).toString()), envelope: plain.subarray(4 + len) };
  }

  load() {
    const now = this.now();
    let n = 0;
    let orphans = 0;
    for (const sub of fs.readdirSync(this.dir, { withFileTypes: true })) {
      if (!sub.isDirectory()) continue;
      const folder = path.join(this.dir, sub.name);
      const entries = [];
      for (const name of fs.readdirSync(folder)) {
        if (!name.endsWith('.q')) continue;
        const id = name.slice(0, -2);
        const file = path.join(folder, name);
        try {
          // Zum Öffnen braucht es das volle Gerät (zusätzliche Daten); der Ordner nennt nur 16 Hex, devices.json den Rest.
          const device = this.deviceForFolder(sub.name);
          if (!device) {
            // devices.json fehlt oder ist kaputt: Die Umschläge sind deshalb nicht verloren – rememberFolder trägt das Gerät
            // beim nächsten Einreihen wieder ein, der nächste Start lädt sie. Erst nach ihrer Laufzeit fallen sie weg.
            if (fs.statSync(file).mtimeMs < now - ORPHAN_MS) fs.rmSync(file, { force: true });
            else orphans++;
            continue;
          }
          const raw = fs.readFileSync(file);
          const { header, envelope } = this.open(device, id, raw);
          if (header.expiresAt <= now) {
            fs.unlinkSync(file);
            continue;
          }
          entries.push({ device, id, ...header, size: envelope.length });
        } catch (err) {
          // Lesefehler des Systems (zu viele offene Dateien, Platte): Die Datei selbst kann in Ordnung sein.
          if (err.syscall) {
            this.log(`Warteschlange: ${name} gerade nicht lesbar (${err.code})`);
            continue;
          }
          this.log(`Warteschlange: ${name} unlesbar (${err.message}) – entfernt`);
          fs.rmSync(file, { force: true });
        }
      }
      entries.sort((a, b) => a.queuedAt - b.queuedAt || a.seq - b.seq);
      for (const e of entries) this.index(e.device, e);
      n += entries.length;
    }
    if (n) this.log(`Warteschlange: ${n} Umschläge geladen`);
    if (orphans) this.log(`Warteschlange: ${orphans} Umschläge ohne bekanntes Gerät (devices.json) aufgehoben`);
  }

  /** Volles Gerät zum Ordnernamen: Der Ordner nennt nur 16 Hex; die vollen Schlüssel stehen in devices.json daneben. */
  deviceForFolder(folderName) {
    if (!this.folders) {
      try {
        this.folders = JSON.parse(fs.readFileSync(path.join(this.dir, 'devices.json'), 'utf8'));
      } catch {
        this.folders = {};
      }
    }
    return this.folders[folderName] || null;
  }

  rememberFolder(device) {
    const name = device.slice(0, 16);
    if (!this.folders) this.deviceForFolder(name);
    if (this.folders[name] === device) return;
    this.folders[name] = device;
    const tmp = path.join(this.dir, `devices.json.${process.pid}.tmp`);
    fs.writeFileSync(tmp, JSON.stringify(this.folders), { mode: 0o600 });
    fs.renameSync(tmp, path.join(this.dir, 'devices.json'));
  }

  index(device, e) {
    if (!this.devices.has(device)) this.devices.set(device, new Map());
    const map = this.devices.get(device);
    const old = map.get(e.id);
    map.set(e.id, e);
    this.owner.set(e.id, device);
    this.sizes.set(device, (this.sizes.get(device) || 0) - (old?.size || 0) + e.size);
  }

  /** Summe der Umschlaggrößen eines Geräts. */
  bytes(device) {
    return this.sizes.get(device) || 0;
  }

  /**
   * Umschlag für ein Gerät ablegen. meta: {expiresAt, ackHash (hex), wake, kind, ref?} – ref verbindet ihn mit einer
   * Nachricht des Gateways (Zustellstand), kind ist nur zur Übersicht (net, compat, profile …).
   */
  add(device, id, envelope, meta) {
    this.rememberFolder(device);
    ensureDir(this.folder(device));
    this.seq = (this.seq || 0) + 1;
    const header = {
      expiresAt: meta.expiresAt,
      ackHash: meta.ackHash,
      wake: !!meta.wake,
      kind: meta.kind || '',
      ref: meta.ref ?? null,
      queuedAt: this.now(),
      seq: this.seq,
    };
    fs.writeFileSync(this.file(device, id), this.seal(device, id, header, envelope), { mode: 0o600 });
    this.index(device, { device, id, ...header, size: envelope.length });
    this.enforceLimits(device);
  }

  /** Zu viele bzw. zu große Warteschlange: zuerst stille Einträge (Verlauf, Chats), dann die ältesten. */
  enforceLimits(device) {
    const map = this.devices.get(device);
    if (!map) return;
    const over = () => map.size > this.maxPerDevice || this.bytes(device) > this.maxBytesPerDevice;
    if (!over()) return;
    const order = [...map.values()].sort((a, b) => Number(a.wake) - Number(b.wake) || a.queuedAt - b.queuedAt);
    let dropped = 0;
    for (const e of order) {
      if (!over()) break;
      this.remove(e.id);
      dropped++;
    }
    this.log(`Warteschlange ${device.slice(0, 8)} voll – ${dropped} Umschläge verworfen`);
  }

  /** Umschlag-Bytes (entschlüsselt) oder null. */
  read(id) {
    const device = this.owner.get(id);
    if (!device) return null;
    try {
      return this.open(device, id, fs.readFileSync(this.file(device, id))).envelope;
    } catch (err) {
      // Nur weg, was fehlt oder sich nicht entschlüsseln lässt – ein Lesefehler des Systems geht vorüber.
      if (!err.syscall || err.code === 'ENOENT') this.remove(id);
      return null;
    }
  }

  entry(id) {
    const device = this.owner.get(id);
    return device ? this.devices.get(device)?.get(id) ?? null : null;
  }

  remove(id) {
    const device = this.owner.get(id);
    if (!device) return null;
    const e = this.devices.get(device)?.get(id) ?? null;
    this.devices.get(device)?.delete(id);
    this.owner.delete(id);
    if (e) this.sizes.set(device, Math.max(0, this.bytes(device) - e.size));
    fs.rmSync(this.file(device, id), { force: true });
    return e;
  }

  /** Einträge eines Geräts, älteste zuerst, ohne abgelaufene. */
  list(device) {
    const now = this.now();
    return [...(this.devices.get(device)?.values() ?? [])].filter((e) => e.expiresAt > now);
  }

  /**
   * Reihenfolge zum Senden ans Gerät: wie eingereiht, nachgeladener Verlauf (kind „backfill“) aber zuletzt. Der kommt in
   * großen Blöcken (Matrix: 49 Ereignisse je Seite), und das Gerät arbeitet in Reihenfolge ab – eine Bestätigung (net-ack)
   * dahinter ließ die Uhr an der eben gesendeten Nachricht Sekunden stehen.
   */
  sendOrder(device) {
    const list = this.list(device);
    return [...list.filter((e) => e.kind !== 'backfill'), ...list.filter((e) => e.kind === 'backfill')];
  }

  count(device) {
    return this.devices.get(device)?.size ?? 0;
  }

  /** Wartet für das Gerät etwas, das wecken darf (nicht still)? Seit when (Zeitpunkt des Einreihens). */
  wakeSince(device, since = 0) {
    return this.list(device).some((e) => e.wake && e.queuedAt >= since);
  }

  /** Alle Geräte mit Einträgen. */
  devicesWithEntries() {
    return [...this.devices.keys()].filter((d) => this.count(d) > 0);
  }

  /** Abgelaufene entfernen; liefert die entfernten Einträge. */
  sweep() {
    const now = this.now();
    const gone = [];
    for (const map of this.devices.values()) {
      for (const e of [...map.values()]) if (e.expiresAt <= now) gone.push(this.remove(e.id));
    }
    return gone.filter(Boolean);
  }

  /** Alles eines Geräts löschen (Gerät widerrufen, Kopplung aufgehoben). */
  clear(device) {
    for (const e of this.list(device)) this.remove(e.id);
    for (const id of [...(this.devices.get(device)?.keys() ?? [])]) this.remove(id);
  }

  stats() {
    const out = {};
    for (const [d, map] of this.devices) if (map.size) out[d.slice(0, 8)] = map.size;
    return out;
  }
}

module.exports = { EnvelopeQueue };
