'use strict';

/**
 * Besitzer der Bridge (Plan §4.4, §7.4): genau ein MeshUp-Konto A. Die Bridge ist ein **Kontakt** von A, kein Gerät –
 * sie steht nicht in der Geräteliste von A (sonst versiegelten alle Kontakte von A auch für sie), bekommt die Liste aber
 * wie jeder Kontakt und stellt damit an jedes Gerät einzeln zu.
 *
 * Gebunden wird A beim ersten gültigen Kontakt mit dem Kopplungsgeheimnis (pairing.js). Danach gilt: Senden dürfen nur
 * A selbst (Hauptgerät, D0 = A) und die Geräte der gültig signierten Liste von A; widerrufene – auch aus der Liste
 * verschwundene – bleiben dauerhaft gesperrt (devicelist.decide). Je Gerät merkt sich das Gateway Push-Adresse (Weckruf),
 * Fähigkeiten (Hello.features: versteht es Net*-Payloads?) und wann es zuletzt da war.
 *
 * Ablage: owners.json (siehe store.js).
 */
const devicelist = require('../mesh/devicelist');
const { JsonFile } = require('./store');

/** Merkmale im Hello (Payload.kt, Hello.FEATURE_*). */
const FEATURE_DEVICE_LISTS = 1;
const FEATURE_MULTI_DEVICE = 2;
const FEATURE_DEVICE_SYNC = 4;
const FEATURE_NETWORKS = 32;
// Gebündelte Net*-Payloads (Payload.NetBatch) – der Schnappschuss in wenigen Umschlägen statt in tausenden.
const FEATURE_NET_BATCH = 128;
/** Netz-Anrufe über eine Bridge (Stufe 3, Call-Link): nur solche Geräte bekommen CALL_SIGNAL/CALL_AUDIO vom Gateway. */
const FEATURE_NET_CALLS = 64;
/**
 * Einladungen zu Communitys als Anfrage (Payload.NetChat.invite, Bridge-Link 1.27 spaceinvite.v1): nur solche Geräte bekommen
 * den net.chat einer Einladung – ältere zeigten ihn als Community.
 */
const FEATURE_COMMUNITY_INVITES = 1024;

const KEY = /^[0-9a-f]{64}$/;
/** „Zuletzt da“ eines Geräts höchstens so oft eigens schreiben. */
const SEEN_SAVE_MS = 10 * 60 * 1000;

class Owner {
  constructor(file, { now = () => Date.now(), log = () => {} } = {}) {
    this.json = new JsonFile(file, { account: null, boundAt: 0, list: null, revoked: [], devices: {}, profileVersion: 1 });
    this.now = now;
    this.log = log;
    this.verified = null;
    /** Gerät → wann lastSeen zuletzt zum Schreiben anstand (seen). */
    this.seenSaved = new Map();
    this.reverify();
  }

  get data() {
    return this.json.data;
  }

  get account() {
    return this.data.account;
  }

  get bound() {
    return !!this.data.account;
  }

  /** Gespeicherte Liste beim Start erneut prüfen (Datei könnte verändert sein). */
  reverify() {
    this.verified = null;
    const l = this.data.list;
    if (!this.bound || !l) return;
    const r = devicelist.check(this.account, { body: Buffer.from(l.body, 'hex'), sig: Buffer.from(l.sig, 'hex') });
    if (r.valid) this.verified = r.list;
    else {
      this.log(`Gespeicherte Geräteliste ungültig (${r.reason}) – verworfen`);
      this.data.list = null;
      this.json.save();
    }
  }

  bind(account, { name = '' } = {}) {
    if (!KEY.test(account)) throw new Error('Konto ungültig');
    this.json.data = { account, boundAt: this.now(), name, list: null, revoked: [], devices: {}, profileVersion: (this.data.profileVersion || 1) + 1 };
    this.verified = null;
    this.json.saveNow();
    this.log(`Besitzer gebunden: ${account.slice(0, 12)}`);
  }

  unbind() {
    const old = this.account;
    this.json.data = { account: null, boundAt: 0, list: null, revoked: [], devices: {}, profileVersion: (this.data.profileVersion || 1) + 1 };
    this.verified = null;
    this.json.saveNow();
    if (old) this.log(`Kopplung mit ${old.slice(0, 12)} aufgehoben`);
  }

  /** Version der übernommenen Geräteliste (0 = keine). */
  get listVersion() {
    return this.verified?.version ?? 0;
  }

  /** Wirksame Geräte: aus der Liste ohne Widerrufene; ohne Liste nur A selbst. */
  devices() {
    if (!this.bound) return [];
    if (!this.verified) return [this.account];
    const revoked = new Set(this.data.revoked);
    return this.verified.devices.map((d) => d.key).filter((k) => k === this.account || !revoked.has(k));
  }

  isRevoked(device) {
    return device !== this.account && this.data.revoked.includes(device);
  }

  /** Darf dieses Gerät für den Besitzer sprechen? */
  isOwnerDevice(device) {
    return this.bound && !this.isRevoked(device) && this.devices().includes(device);
  }

  /** Zustellziele (devicelist.deliveryTargets): bei nur einem Gerät ein Umschlag ohne Hülle an A. */
  targets() {
    if (!this.bound) return null;
    const devices = this.verified ? this.devices().map((key) => ({ key })) : null;
    return devicelist.deliveryTargets(this.account, devices, this.listVersion);
  }

  /**
   * Geräteliste von fromDevice übernehmen (Payload „devices“, Frame DEVICES oder Absender-Hülle „mdd“).
   * @returns {{changed: boolean, newlyRevoked: string[], reason?: string}}
   */
  receiveList(signed, fromDevice = null) {
    if (!this.bound || !signed) return { changed: false, newlyRevoked: [], reason: 'nicht gebunden' };
    const r = devicelist.check(this.account, signed);
    if (!r.valid) {
      this.log(`Geräteliste von ${String(fromDevice).slice(0, 8)} abgelehnt: ${r.reason}`);
      return { changed: false, newlyRevoked: [], reason: r.reason };
    }
    const d = devicelist.decide(r.list, { current: this.verified, revoked: new Set(this.data.revoked) });
    if (!d.accept) return { changed: false, newlyRevoked: [], reason: d.why };
    this.verified = r.list;
    this.data.list = { body: Buffer.from(signed.body).toString('hex'), sig: Buffer.from(signed.sig).toString('hex'), version: r.list.version };
    const newly = [...d.newlyRevoked];
    this.data.revoked = [...new Set([...this.data.revoked, ...newly])];
    for (const k of newly) delete this.data.devices[k];
    for (const dev of r.list.devices) {
      const info = this.device(dev.key);
      info.kind = dev.kind;
      info.primary = dev.primary;
    }
    this.json.saveNow();
    this.log(`Geräteliste Version ${r.list.version} übernommen: ${this.devices().length} Geräte${newly.length ? `, ${newly.length} widerrufen` : ''}`);
    return { changed: true, newlyRevoked: newly };
  }

  /** Angaben zu einem Gerät (angelegt, falls neu). */
  device(key) {
    if (!this.data.devices[key]) this.data.devices[key] = { push: null, features: 0, firstSeen: this.now(), lastSeen: 0, snapshotAt: 0 };
    return this.data.devices[key];
  }

  info(key) {
    return this.data.devices[key] || null;
  }

  setPush(key, url) {
    if (!this.isOwnerDevice(key)) return;
    const d = this.device(key);
    const next = typeof url === 'string' && url.length <= 512 ? url : null;
    if (d.push === next) return;
    d.push = next;
    this.json.save();
  }

  /** Fähigkeiten aus dem Hello (gilt so, wie es ist) bzw. aus Hüllen (kommen nur dazu). */
  setFeatures(key, features, { fromHello = false } = {}) {
    if (!this.isOwnerDevice(key)) return;
    const d = this.device(key);
    const next = fromHello ? features | 0 : d.features | features;
    if (next === d.features) return;
    d.features = next;
    this.json.save();
  }

  /**
   * Gerät war gerade da. Im Speicher genau; in owners.json nur grob (höchstens alle SEEN_SAVE_MS, sonst mit dem nächsten
   * Schreiben bzw. beim Beenden) – sonst schrieb jeder Umschlag eines Geräts die Datei neu.
   */
  seen(key) {
    if (!this.isOwnerDevice(key)) return;
    const now = this.now();
    this.device(key).lastSeen = now;
    if (now - (this.seenSaved.get(key) || 0) >= SEEN_SAVE_MS) {
      this.seenSaved.set(key, now);
      this.json.save();
    } else {
      this.json.touch();
    }
  }

  /** Versteht das Gerät die Net*-Payloads (Hello.FEATURE_NETWORKS)? */
  speaksNet(key) {
    return ((this.info(key)?.features ?? 0) & FEATURE_NETWORKS) !== 0;
  }

  /** Versteht das Gerät gebündelte Net*-Payloads (Hello.FEATURE_NET_BATCH, Payload.NetBatch)? */
  takesBatches(key) {
    return ((this.info(key)?.features ?? 0) & FEATURE_NET_BATCH) !== 0;
  }

  /** Nennt das Gerät alle Merkmale in bits (Hello.features)? 0 = keine nötig. */
  supports(key, bits) {
    return !bits || ((this.info(key)?.features ?? 0) & bits) === bits;
  }

  bumpProfile() {
    this.data.profileVersion = (this.data.profileVersion || 1) + 1;
    this.json.save();
    return this.data.profileVersion;
  }
}

module.exports = { Owner, FEATURE_DEVICE_LISTS, FEATURE_MULTI_DEVICE, FEATURE_DEVICE_SYNC, FEATURE_NETWORKS, FEATURE_NET_CALLS, FEATURE_NET_BATCH, FEATURE_COMMUNITY_INVITES };
