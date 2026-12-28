'use strict';

/*
 * Bilder vom Handy laden – die Logik hinter loadMedia und loadAvatar (app.js), ohne DOM:
 *
 *   UrlCache  – geladene Bilder (Adresse, Größe, ggf. Blob) mit Obergrenze in Bytes und Einträgen; zuletzt Benutztes
 *               bleibt, Ältestes fliegt raus. blob:-Adressen werden dabei freigegeben – aber nur, wenn sie gerade nichts
 *               anzeigt (inUse); sonst später (sweep). Eine neue Fassung unter demselben Schlüssel (Live-Standort an
 *               neuer Stelle) ersetzt die alte, statt daneben liegen zu bleiben.
 *   LoadQueue – höchstens n Anfragen zugleich ans Handy, ausdrücklich Gewünschtes (Vollbild, Abspielen, Kopieren) vor dem,
 *               was nur ins Bild gescrollt ist; vorher lud jede neu gezeichnete Zeile alles auf einmal.
 *   whenVisible(el, fn) – fn, sobald el (gleich) zu sehen ist (IntersectionObserver); im Verlauf (withRoot) schon kurz
 *               bevor es ins Bild scrollt; ohne Beobachter sofort. rehome: die Liste wurde neu aufgebaut.
 *
 * Läuft in der Oberfläche (window.MeshMediaLoad) und unter Node (test/mediaload.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshMediaLoad = api;
})(globalThis, () => {
  /** Höchstens so viele Bytes Blobs hält die Oberfläche (Fotos, Vorschaubilder, Profilbilder, Karten …). */
  const MAX_BYTES = 64 * 1024 * 1024;
  /** … und so viele Einträge (auch Adressen ohne Blob, etwa meshup-media: am Computer). */
  const MAX_ENTRIES = 1500;
  /** Anfragen zugleich ans Handy. */
  const PARALLEL = 4;

  class UrlCache {
    /**
     * @param {{maxBytes?: number, maxEntries?: number, revoke?: (url: string) => void, inUse?: (url: string) => boolean}} options
     *   revoke: Adresse freigeben (URL.revokeObjectURL); inUse: zeigt gerade etwas diese Adresse?
     */
    constructor({ maxBytes = MAX_BYTES, maxEntries = MAX_ENTRIES, revoke = () => {}, inUse = () => false } = {}) {
      this.maxBytes = maxBytes;
      this.maxEntries = maxEntries;
      this.revoke = revoke;
      this.inUse = inUse;
      /** Schlüssel → {url, size, blob?, variant}; Reihenfolge = zuletzt benutzt hinten. */
      this.entries = new Map();
      /** Herausgenommen, aber noch angezeigt: später freigeben. */
      this.retired = new Set();
      this.bytes = 0;
    }

    get size() {
      return this.entries.size;
    }

    /** Eintrag (zuletzt benutzt nach hinten) oder null; variant: nur diese Fassung. */
    get(key, variant = undefined) {
      const e = this.entries.get(key);
      if (!e || (variant !== undefined && e.variant !== variant)) return null;
      this.entries.delete(key);
      this.entries.set(key, e);
      return e;
    }

    peek(key) {
      return this.entries.get(key) || null;
    }

    /** Neuer Eintrag; eine ältere Fassung unter demselben Schlüssel geht (freigegeben, sobald nicht mehr angezeigt). */
    set(key, entry) {
      const e = { url: entry.url, size: Math.max(0, Number(entry.size) || 0), blob: entry.blob || null, variant: entry.variant ?? null };
      const old = this.entries.get(key);
      if (old) {
        this.entries.delete(key);
        this.bytes -= old.size;
        if (old.url !== e.url) this.retire(old);
      }
      this.entries.set(key, e);
      this.bytes += e.size;
      this.trim(key);
      return e;
    }

    delete(key) {
      const e = this.entries.get(key);
      if (!e) return false;
      this.entries.delete(key);
      this.bytes -= e.size;
      this.retire(e);
      return true;
    }

    /** Älteste heraus, bis die Grenzen eingehalten sind; Angezeigtes rückt nach hinten (bleibt). keep: der neue Eintrag. */
    trim(keep = null) {
      let budget = this.entries.size;
      while ((this.bytes > this.maxBytes || this.entries.size > this.maxEntries) && budget-- > 0) {
        const [key, e] = this.entries.entries().next().value;
        this.entries.delete(key);
        if (key === keep || this.inUse(e.url)) {
          this.entries.set(key, e);
          continue;
        }
        this.bytes -= e.size;
        this.release(e);
      }
    }

    /** Ersetzt bzw. entfernt: frei, sobald nichts sie mehr zeigt. */
    retire(e) {
      if (this.inUse(e.url)) this.retired.add(e);
      else this.release(e);
    }

    release(e) {
      this.retired.delete(e);
      if (typeof e.url === 'string' && e.url.startsWith('blob:')) this.revoke(e.url);
    }

    /** Zurückgestellte freigeben, die nicht mehr angezeigt werden; Grenzen erneut prüfen. */
    sweep() {
      for (const e of [...this.retired]) if (!this.inUse(e.url)) this.release(e);
      this.trim();
    }

    /** Alles freigeben (abgemeldet). */
    clear() {
      for (const e of this.entries.values()) this.release(e);
      for (const e of [...this.retired]) this.release(e);
      this.entries.clear();
      this.bytes = 0;
    }
  }

  class LoadQueue {
    constructor(parallel = PARALLEL) {
      this.parallel = parallel;
      this.running = 0;
      this.urgent = [];
      this.lazy = [];
    }

    get waiting() {
      return this.urgent.length + this.lazy.length;
    }

    /** task() wenn ein Platz frei ist; urgent zuerst. Liefert dessen Ergebnis. */
    run(task, { urgent = false } = {}) {
      return new Promise((resolve, reject) => {
        (urgent ? this.urgent : this.lazy).push({ task, resolve, reject });
        this.pump();
      });
    }

    pump() {
      while (this.running < this.parallel && (this.urgent.length || this.lazy.length)) {
        const job = this.urgent.shift() || this.lazy.shift();
        this.running++;
        let result;
        try {
          result = Promise.resolve(job.task());
        } catch (e) {
          result = Promise.reject(e);
        }
        result.then(job.resolve, job.reject).finally(() => {
          this.running--;
          this.pump();
        });
      }
    }
  }

  /** Abstand, ab dem ein Element als „gleich zu sehen“ gilt: im Fenster bzw. in einer Liste (Verlauf) davor und dahinter. */
  const VIEWPORT_MARGIN = '300px 0px';
  const LIST_MARGIN = '600px 0px';
  /**
   * Beobachter je Liste (Wurzel) bzw. für das Fenster (null); dazu, was in einer Liste noch wartet (watching, für rehome) – nur
   * als WeakRef: Der Beobachter des Fensters lebt so lange wie die Oberfläche, und was neu gezeichnet wurde, bevor es je zu
   * sehen war (Zeilen und Bilder weiter unten in einer Liste), hinge sonst samt seinem DOM-Baum für immer daran. waiting:
   * Element → {list: [fn], ref}.
   */
  const observers = new WeakMap();
  let viewport = null;
  const watching = new WeakMap();
  const waiting = new WeakMap();
  /** Liste, deren Zeilen gerade gebaut werden (withRoot) – Bilder darin laden schon kurz bevor sie ins Bild scrollen. */
  let buildRoot = null;

  function observerFor(root) {
    const known = root ? observers.get(root) : viewport;
    if (known) return known;
    const io = new IntersectionObserver(
      (entries) => {
        for (const e of entries) {
          if (!e.isIntersecting) continue;
          io.unobserve(e.target);
          const entry = waiting.get(e.target);
          waiting.delete(e.target);
          watching.get(io)?.delete(entry?.ref);
          for (const f of entry?.list || []) f();
        }
      },
      { root: root || null, rootMargin: root ? LIST_MARGIN : VIEWPORT_MARGIN },
    );
    if (root) {
      watching.set(io, new Set());
      observers.set(root, io);
    } else {
      viewport = io;
    }
    return io;
  }

  /**
   * fn(), sobald el (gleich) zu sehen ist – einmal. Auch für Elemente, die erst noch eingehängt werden. root: die
   * scrollende Liste, in der el steht (Standard: die von withRoot, sonst das Fenster). Ohne IntersectionObserver (Node)
   * gleich.
   */
  function whenVisible(el, fn, root = buildRoot) {
    if (!el || typeof IntersectionObserver !== 'function') {
      fn();
      return;
    }
    const known = waiting.get(el);
    if (known) {
      known.list.push(fn);
      return;
    }
    const ref = new WeakRef(el);
    waiting.set(el, { list: [fn], ref });
    const io = observerFor(root);
    watching.get(io)?.add(ref);
    io.observe(el);
  }

  /** fn() bauen lassen, während Bilder darin zur Liste root gehören (whenVisible). */
  function withRoot(root, fn) {
    const prev = buildRoot;
    buildRoot = root;
    try {
      return fn();
    } finally {
      buildRoot = prev;
    }
  }

  /**
   * Die Liste wurde ersetzt: Was in from noch auf Sichtbarkeit wartet, zieht mit den Zeilen nach to um. Ohne to (anderer
   * Chat, die Zeilen sind weg) wird nur aufgeräumt.
   */
  function rehome(from, to) {
    const old = from && observers.get(from);
    if (!old || from === to) return;
    const refs = [...watching.get(old)];
    old.disconnect();
    observers.delete(from);
    if (!to) return;
    const io = observerFor(to);
    for (const ref of refs) {
      const el = ref.deref();
      if (!el || !waiting.has(el)) continue;
      watching.get(io).add(ref);
      io.observe(el);
    }
  }

  return { MAX_BYTES, MAX_ENTRIES, PARALLEL, UrlCache, LoadQueue, whenVisible, withRoot, rehome };
});
