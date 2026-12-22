'use strict';

/**
 * Ablage des Gateways im Zustandsverzeichnis (systemd: StateDirectory, Modus 0700):
 *
 *   identity-b.json   Schlüssel B (X25519, privat) – wer ihn hat, ist die Bridge
 *   owners.json       Besitzerkonto A, zuletzt geprüfte Geräteliste, Widerrufe, je Gerät Push-Adresse und Fähigkeiten
 *   pairing.json      laufende Kopplung (nur Prüfsumme des Geheimnisses, Ablauf, Fehlversuche)
 *   state.json        Spiegel der Chats/Ghosts/Logins, hello je Bridge (GatewayState; dazu eine Kopie von hot.json und
 *                     links.json, Stand beim Schreiben – so liest ein älteres Gateway nach dem Zurückrollen alles wie früher)
 *   hot.json          offene Sendungen, zurückgehaltene Quittungen, Umfragen, Kompatibilitätsmodus (oft geändert, klein);
 *                     vor der Quittung eines Umschlags, der sie ändert, dauerhaft geschrieben (commitHot, mit fsync)
 *   links.json        je Bridge Instanz und letzte seq (vor jeder Bestätigung an die Bridge geschrieben, winzig)
 *   seen.json         zugestellte Umschläge an B (ID → Quittungsgeheimnis) für doppelt Ankommendes, 14 Tage
 *   sent-media/       eigene Sendungen mit Medium, je Sendung eine Datei (SentMediaStore), 3 Tage
 *   queue/<Gerät>/    Warteschlange je Gerät, verschlüsselt (queue.js)
 *
 * Geschrieben wird atomar (temporäre Datei + rename) mit Modus 0600, ohne Einrückung, und nur, was sich geändert hat.
 */
const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { KeyPair } = require('../noise');

/**
 * seen.json höchstens so oft schreiben. Ein Umschlag, dessen Quittung (DONE) verloren ging und der genau in diesem Fenster
 * vor einem Absturz kam, würde noch einmal verarbeitet – Sendungen schützt die txn bei der Bridge.
 */
const SEEN_SAVE_MS = 2000;

function ensureDir(dir) {
  fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
}

/** strict: Eine beschädigte Datei ist ein Fehler, statt mit fallback neu zu beginnen. */
function readJson(file, fallback, { strict = false } = {}) {
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8'));
  } catch (err) {
    if (err.code === 'ENOENT') return fallback;
    // Die Datei ist da, ließ sich aber nicht lesen (zu viele offene Dateien, Rechte, Plattenfehler): Das sagt nichts über ihren
    // Inhalt – mit fallback weiterzumachen hieße, sie gleich danach leer zu überschreiben.
    if (err.code) throw new Error(`${file} nicht lesbar: ${err.message}`);
    // Kaputte Datei nicht stillschweigend überschreiben: zur Seite legen und neu beginnen – außer der Aufrufer verbietet es.
    if (strict) throw new Error(`${file} ist beschädigt (${err.message}) – bitte aus einer Sicherung zurückholen; angefasst wurde sie nicht`);
    try {
      fs.renameSync(file, `${file}.kaputt-${Date.now()}`);
    } catch {
      // egal
    }
    return fallback;
  }
}

/** Atomar schreiben, ohne Einrückung (state.json war eingerückt ein Viertel größer – bei jedem Schreiben). */
function writeJsonAtomic(file, value) {
  writeTextAtomic(file, JSON.stringify(value));
}

function writeTextAtomic(file, text) {
  const tmp = `${file}.${process.pid}.tmp`;
  fs.writeFileSync(tmp, text, { mode: 0o600 });
  fs.renameSync(tmp, file);
}

/**
 * Atomar und dauerhaft schreiben, ohne die Ereignisschleife anzuhalten: temporäre Datei, fsync, rename, fsync des
 * Verzeichnisses. Für das, was vor einer Quittung auf der Platte stehen muss (GatewayState.commitHot) – nicht für alles:
 * Ein fsync kostet Millisekunden. Eigener Name der temporären Datei, damit ein gleichzeitiges writeTextAtomic nicht stört.
 */
async function writeTextDurable(file, text) {
  const tmp = `${file}.${process.pid}.commit.tmp`;
  const fh = await fs.promises.open(tmp, 'w', 0o600);
  try {
    await fh.writeFile(text);
    await fh.sync();
  } finally {
    await fh.close();
  }
  await fs.promises.rename(tmp, file);
  // Das Verzeichnis: sonst kann nach einem Stromausfall noch der alte Name gelten. Kann ein Dateisystem das nicht, bleibt es dabei.
  try {
    const dir = await fs.promises.open(path.dirname(file), 'r');
    try {
      await dir.sync();
    } finally {
      await dir.close();
    }
  } catch {
    // egal
  }
}

/** Änderungszeit einer Datei in ms oder null (fehlt). */
function mtimeOf(file) {
  try {
    return fs.statSync(file).mtimeMs;
  } catch {
    return null;
  }
}

/** Nach einem gescheiterten Schreiben (Platte voll) so lange warten; gemeldet wird es je Datei höchstens einmal je Minute. */
const WRITE_RETRY_MS = 5000;
const writeErrors = new Map();

/**
 * Atomar schreiben: 'ok', 'gone' (das Verzeichnis ist weg – Dienst beendet, Test aufgeräumt – und nichts mehr zu retten) oder
 * 'failed' (Platte voll, Plattenfehler): Der Stand ist nicht gespeichert, der Aufrufer versucht es später noch einmal. Früher
 * flog der Fehler aus einem Timer und beendete den Prozess – mit voller Platte bei jedem Neustart wieder.
 */
function writeQuietly(file, value) {
  try {
    writeJsonAtomic(file, value);
    writeErrors.delete(file);
    return 'ok';
  } catch (err) {
    if (err.code === 'ENOENT') return 'gone';
    const now = Date.now();
    if (now - (writeErrors.get(file) ?? -Infinity) >= 60000) {
      writeErrors.set(file, now);
      console.error(`${path.basename(file)} nicht gespeichert (${err.code || err.message}) – neuer Versuch folgt`);
    }
    fs.rmSync(`${file}.${process.pid}.tmp`, { force: true });
    return 'failed';
  }
}

/**
 * Eine JSON-Datei mit verzögertem Schreiben (save), Änderung ohne Eile (touch: mit dem nächsten Schreiben bzw. beim
 * Beenden) und sofortigem (saveNow). flush schreibt nur, wenn sich seit dem letzten Schreiben etwas geändert hat.
 */
class JsonFile {
  constructor(file, fallback, { delayMs = 200, strict = false } = {}) {
    this.file = file;
    this.data = readJson(file, fallback, { strict });
    this.delayMs = delayMs;
    this.timer = null;
    this.dirty = false;
  }

  save() {
    this.dirty = true;
    if (this.timer) return;
    this.timer = setTimeout(() => this.flush(), this.delayMs);
    this.timer.unref?.();
  }

  /** Geändert, aber nicht eilig (etwa „zuletzt benutzt“): geht mit dem nächsten Schreiben bzw. beim Beenden mit. */
  touch() {
    this.dirty = true;
  }

  /** Geändert und gleich schreiben. */
  saveNow() {
    this.dirty = true;
    this.flush();
  }

  /** Jetzt schreiben – nur, wenn sich etwas geändert hat. */
  flush() {
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
    if (!this.dirty) return;
    if (writeQuietly(this.file, this.data) !== 'failed') {
      this.dirty = false;
      return;
    }
    this.timer = setTimeout(() => this.flush(), WRITE_RETRY_MS);
    this.timer.unref?.();
  }
}

/** Was in hot.json steht (GatewayState): klein und oft geändert. */
const HOT_KEYS = ['outbox', 'held', 'polls', 'compat'];

/**
 * Zustand des Gateways (gateway.js, bridges.js, compat.js): ein Objekt im Speicher (data), auf der Platte drei Dateien,
 * damit nicht jede Kleinigkeit den ganzen Spiegel neu schreibt. Früher schrieb jede Bestätigung an eine Bridge (alle 50 ms
 * je Bridge) state.json synchron und eingerückt neu – 1,7 MB für zwei Zahlen, rund 10 GB am Tag.
 *
 *   state.json   alles wie bisher (Spiegel der Chats, Ghosts und Logins, hello je Bridge …), geschrieben nur, wenn sich der
 *                Spiegel ändert (save('mirror')) – mit einer Kopie von hot und links, Stand beim Schreiben
 *   hot.json     HOT_KEYS (save('hot'))
 *   links.json   je Bridge {instance, lastSeq} (saveLinks, sofort – vor dem ack an die Bridge)
 *
 * Laden: state.json wie bisher, auch im Format vor dieser Aufteilung. hot.json gilt, wenn sie mindestens so neu ist wie
 * state.json; sonst schrieb zuletzt ein älteres Gateway (Zurückrollen), und dessen state.json gilt. Ebenso links.json – bei
 * gleicher Instanz die höhere seq (beide Stände waren schon verarbeitet). Fehlt der Spiegel (state.json fehlt oder kaputt),
 * bleibt links.json unbeachtet: Ohne Instanz holt die Bridge-Verbindung dann einen Schnappschuss.
 */
class GatewayState {
  constructor(dir, { delayMs = 200 } = {}) {
    this.file = path.join(dir, 'state.json');
    this.hotFile = path.join(dir, 'hot.json');
    this.linksFile = path.join(dir, 'links.json');
    this.delayMs = delayMs;
    this.timer = null;
    this.dirty = { mirror: false, hot: false };
    /** commitHot: laufendes Schreiben, das nächste (wartet auf das laufende) und Zähler der Schreibvorgänge aus flush. */
    this.hotWriting = null;
    this.hotNext = null;
    this.hotFlushes = 0;
    /** links.json ist neuer als die Kopie in state.json (beim Beenden nachziehen, fürs Zurückrollen). */
    this.linksAhead = false;
    let stateAt = mtimeOf(this.file);
    const data = readJson(this.file, null);
    // Fehlt state.json oder ist sie kaputt (zur Seite gelegt), gelten hot.json und links.json unabhängig vom Alter.
    if (!data || typeof data !== 'object' || Array.isArray(data)) stateAt = null;
    this.data = data && typeof data === 'object' && !Array.isArray(data) ? data : {};
    const hotAt = mtimeOf(this.hotFile);
    if (hotAt != null && (stateAt == null || hotAt >= stateAt)) {
      const hot = readJson(this.hotFile, null);
      if (hot && typeof hot === 'object') for (const k of HOT_KEYS) if (k in hot) this.data[k] = hot[k];
    }
    const linksAt = mtimeOf(this.linksFile);
    const links = linksAt != null ? readJson(this.linksFile, null)?.bridges : null;
    if (links && this.data.bridges && typeof this.data.bridges === 'object') {
      const linksNewer = stateAt == null || linksAt >= stateAt;
      for (const [name, l] of Object.entries(links)) {
        const b = this.data.bridges[name];
        if (!b || !l || typeof l.instance !== 'string') continue;
        const cur = b.link || {};
        const seq = Number(l.lastSeq) || 0;
        if (l.instance === cur.instance) b.link = { instance: l.instance, lastSeq: Math.max(seq, Number(cur.lastSeq) || 0) };
        else if (linksNewer) b.link = { instance: l.instance, lastSeq: seq };
      }
    }
  }

  /**
   * Geändert – verzögert schreiben. part: 'mirror' (Spiegel → state.json), 'hot' (hot.json); ohne Angabe beides. Was
   * nichts ändert, ruft save gar nicht erst auf.
   */
  save(part = null) {
    if (part !== 'hot') this.dirty.mirror = true;
    if (part !== 'mirror') this.dirty.hot = true;
    if (this.timer) return;
    this.timer = setTimeout(() => this.flush(), this.delayMs);
    this.timer.unref?.();
  }

  /** Alles geändert und gleich schreiben (Umzug beim Laden). */
  saveNow() {
    this.save();
    this.flush();
  }

  /**
   * Instanz und seq je Bridge (data.bridges[*].link) sofort schreiben – klein, vor jeder Bestätigung an die Bridge. Was
   * die bestätigten Nachrichten am Spiegel bzw. heißen Zustand änderten, geht vorher raus (wie früher: erst gespeichert,
   * dann bestätigt) – aber nur, wenn sich dort etwas geändert hat. false: nicht gespeichert (Platte voll) – nicht bestätigen.
   */
  saveLinks() {
    if (!this.flush()) return false;
    const bridges = {};
    for (const [name, b] of Object.entries(this.data.bridges || {})) {
      if (b?.link) bridges[name] = { instance: b.link.instance || '', lastSeq: Number(b.link.lastSeq) || 0 };
    }
    const written = writeQuietly(this.linksFile, { bridges });
    if (written === 'ok') this.linksAhead = true;
    return written !== 'failed';
  }

  /** Geänderte Teile jetzt schreiben; false, wenn das nicht ging (sie stehen dann weiter an). */
  flush() {
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
    if (this.dirty.hot) {
      this.hotFlushes++;
      this.dirty.hot = writeQuietly(this.hotFile, this.hotData()) === 'failed';
    }
    if (this.dirty.mirror) this.writeMirror();
    if (!this.dirty.hot && !this.dirty.mirror) return true;
    this.timer = setTimeout(() => this.flush(), WRITE_RETRY_MS);
    this.timer.unref?.();
    return false;
  }

  hotData() {
    const hot = {};
    for (const k of HOT_KEYS) if (this.data[k] !== undefined) hot[k] = this.data[k];
    return hot;
  }

  /**
   * Der heiße Zustand von jetzt steht dauerhaft in hot.json (fsync), sobald das Promise erfüllt ist – für Quittungen an die
   * Geräte: Was quittiert wird (eine Sendung in der Ausgangsliste), steht vorher auf der Platte. Geschrieben wird asynchron
   * (kein Stocken im Anruf) und gebündelt: Alle Aufrufe, während ein Schreiben läuft, teilen sich das nächste; jedes Promise
   * gilt erst nach einem Schreiben, das nach seinem Aufruf begann. Nichts geändert und nichts unterwegs: sofort. Scheitert
   * das Schreiben, scheitert das Promise (nicht quittieren) und die Änderung steht wieder zum Schreiben an.
   */
  commitHot() {
    if (!this.dirty.hot) return this.hotNext || this.hotWriting || Promise.resolve();
    this.hotNext ??= (this.hotWriting || Promise.resolve())
      .catch(() => {})
      .then(() => {
        this.hotNext = null;
        this.hotWriting = this.writeHot().finally(() => {
          this.hotWriting = null;
        });
        return this.hotWriting;
      });
    return this.hotNext;
  }

  async writeHot() {
    this.dirty.hot = false;
    const flushes = this.hotFlushes;
    try {
      await this.writeDurable(this.hotFile, JSON.stringify(this.hotData()));
    } catch (err) {
      // Steht weiter an (flush versucht es wieder).
      this.save('hot');
      throw err;
    }
    // Schrieb flush währenddessen einen neueren Stand, hat ihn das rename eben mit dem älteren überdeckt: gleich noch einmal.
    if (this.hotFlushes !== flushes && writeQuietly(this.hotFile, this.hotData()) === 'failed') {
      this.save('hot');
      throw new Error(`${path.basename(this.hotFile)} nicht gespeichert`);
    }
  }

  /** Eine Datei dauerhaft schreiben (Tests ersetzen es: Verzögerung, Fehler). */
  writeDurable(file, text) {
    return writeTextDurable(file, text);
  }

  writeMirror() {
    // Ganz, wie früher (mit hot und links): ein älteres Gateway liest die Datei nach dem Zurückrollen unverändert.
    const written = writeQuietly(this.file, this.data);
    this.dirty.mirror = written === 'failed';
    if (written === 'ok') this.linksAhead = false;
  }

  /** Beim Beenden: Geändertes schreiben; state.json bekommt die letzte seq mit (fürs Zurückrollen ohne Wiederholung). */
  close() {
    this.flush();
    if (this.linksAhead) this.writeMirror();
  }
}

/** Schlüssel B laden oder beim ersten Start erzeugen. */
function loadIdentity(dir) {
  ensureDir(dir);
  const file = path.join(dir, 'identity-b.json');
  try {
    return KeyPair.fromPrivate(Buffer.from(JSON.parse(fs.readFileSync(file, 'utf8')).key, 'hex'));
  } catch (err) {
    if (err.code !== 'ENOENT') throw new Error(`${file} unlesbar: ${err.message}`);
    const keys = KeyPair.generate();
    writeJsonAtomic(file, { key: keys.privateKey.toString('hex'), created: new Date().toISOString() });
    return keys;
  }
}

/**
 * Zugestellte Umschläge an B: ID → [Quittungsgeheimnis, Ablauf]. Kommt ein Umschlag erneut (andere Verbindung, Neustart),
 * geht nur die Quittung noch einmal zurück – verarbeitet wird er nicht noch einmal.
 */
class SeenStore {
  constructor(file, now = () => Date.now(), { delayMs = SEEN_SAVE_MS } = {}) {
    // Jeder Umschlag an B ändert die Datei: gebündelt schreiben statt je Umschlag.
    this.json = new JsonFile(file, {}, { delayMs });
    this.now = now;
  }

  get(id) {
    const e = this.json.data[id];
    return e && e[1] > this.now() ? Buffer.from(e[0], 'hex') : null;
  }

  add(id, ackSecret, expiresAt) {
    this.json.data[id] = [ackSecret.toString('hex'), expiresAt, this.now()];
    this.json.save();
  }

  /** Zuletzt quittierte (seit since), neueste zuerst – für die Quittungen beim Verbindungsaufbau. */
  recent(since, limit = 1000) {
    return Object.entries(this.json.data)
      .filter(([, e]) => (e[2] || 0) >= since && e[1] > this.now())
      .sort((a, b) => (b[1][2] || 0) - (a[1][2] || 0))
      .slice(0, limit)
      .map(([id, e]) => [id, Buffer.from(e[0], 'hex')]);
  }

  sweep() {
    const now = this.now();
    let n = 0;
    for (const [id, e] of Object.entries(this.json.data)) {
      if (e[1] <= now) {
        delete this.json.data[id];
        n++;
      }
    }
    if (n) this.json.save();
  }
}

/**
 * Eigene Sendungen mit Medium, wie das Gerät sie geschickt hat (für das Echo an die anderen eigenen Geräte, gateway.js): je
 * Sendung eine Datei statt eines Eintrags in state.json. Dort lagen bis zu 20 MB (die Nachricht samt eingebettetem Bild),
 * und jedes Speichern des Zustands serialisierte alles neu – die Ereignisschleife stockte jedes Mal um 80 ms und mehr,
 * auch mitten im Anruf. Wann gesendet: Änderungszeit der Datei (Aufräumen ohne Lesen).
 */
class SentMediaStore {
  constructor(dir, now = () => Date.now()) {
    this.dir = dir;
    this.now = now;
    ensureDir(dir);
  }

  file(txn) {
    return path.join(this.dir, `${crypto.createHash('sha256').update(String(txn)).digest('hex').slice(0, 32)}.json`);
  }

  put(txn, inner, at = this.now()) {
    const file = this.file(txn);
    writeJsonAtomic(file, { txn: String(txn), inner });
    const t = new Date(at);
    fs.utimesSync(file, t, t);
  }

  /** {inner, at} oder null. */
  get(txn) {
    const file = this.file(txn);
    try {
      const at = fs.statSync(file).mtimeMs;
      const e = JSON.parse(fs.readFileSync(file, 'utf8'));
      return e?.txn === String(txn) && e.inner ? { inner: e.inner, at } : null;
    } catch {
      return null;
    }
  }

  /** Älter als [ttlMs] löschen; liefert, wie viele. */
  sweep(ttlMs) {
    const now = this.now();
    let n = 0;
    let names;
    try {
      names = fs.readdirSync(this.dir);
    } catch {
      return 0;
    }
    for (const name of names) {
      const file = path.join(this.dir, name);
      try {
        if (now - fs.statSync(file).mtimeMs > ttlMs) {
          fs.unlinkSync(file);
          n++;
        }
      } catch {
        // schon weg
      }
    }
    return n;
  }
}

module.exports = { ensureDir, readJson, writeJsonAtomic, writeTextAtomic, writeTextDurable, JsonFile, GatewayState, HOT_KEYS, loadIdentity, SeenStore, SentMediaStore };
