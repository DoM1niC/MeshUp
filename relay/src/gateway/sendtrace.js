'use strict';

/**
 * Laufzeit einer Sendung in ein Netz, Stück für Stück – für das Log, wenn eine Nachricht am Handy lange „mit Uhr“ steht.
 * Die Uhr verschwindet erst, wenn die Bestätigung der Bridge (net-ack) zurück auf dem Handy ist; dazwischen liegen:
 *
 *   Handy → Gateway   Umschlag versiegelt (createdAt, Uhr des Handys) bis angekommen (Uhr des Gateways)
 *   Bridge            angekommen bis net.ack der Bridge (samt Hochladen eines Mediums vom Handy)
 *   zurück            net-ack eingereiht bis das Handy diesen Umschlag quittiert (DONE)
 *
 * Handy und Gateway haben verschiedene Uhren (das Gateway per NTP genau, Handys gehen oft Sekunden vor). Deshalb schätzt
 * SendTrace die Abweichung je Gerät aus allen Umschlägen, die es schickt (observe): Ankunft minus createdAt ist Laufzeit
 * minus Vorgehen der Handyuhr; das Kleinste davon (ein Umschlag, der sofort über eine stehende Verbindung kam) ist fast nur
 * die Abweichung. Das erste Stück wird so relativ dazu gemessen („≈“ im Log) – ohne genug Umschläge wie früher: geht die
 * Uhr des Handys vor, steht „?“. Nur das Gerät, das gesendet hat, zählt (andere eigene Geräte bekommen das net-ack auch).
 * Was nach [maxAgeMs] noch offen ist (Handy weg, Sendung abgelehnt), fällt still heraus.
 */

/** Je Gerät so viele Umschläge (bzw. so alte) für die Schätzung der Uhrabweichung. */
const SKEW_SAMPLES = 64;
const SKEW_WINDOW_MS = 6 * 3600 * 1000;
/** Ab so vielen Umschlägen gilt die Schätzung. */
const SKEW_MIN_SAMPLES = 3;
const MAX_DEVICES = 64;

class SendTrace {
  constructor({ now = () => Date.now(), maxAgeMs = 15 * 60 * 1000, maxEntries = 500 } = {}) {
    this.now = now;
    this.maxAgeMs = maxAgeMs;
    this.maxEntries = maxEntries;
    this.byTxn = new Map();
    this.byEnvelope = new Map(); // Umschlag des net-ack → txn
    this.samples = new Map(); // Gerät → [{at, raw}] (raw = Ankunft − createdAt)
  }

  /** Umschlag von [device] angekommen (jeder, nicht nur Sendungen): für die Schätzung der Uhrabweichung. */
  observe(device, createdAt, arrivedAt = this.now()) {
    if (!device || !Number.isFinite(createdAt) || !Number.isFinite(arrivedAt)) return;
    let list = this.samples.get(device);
    if (!list) {
      if (this.samples.size >= MAX_DEVICES) this.samples.delete(this.samples.keys().next().value);
      this.samples.set(device, (list = []));
    }
    list.push({ at: arrivedAt, raw: arrivedAt - createdAt });
    while (list.length > SKEW_SAMPLES || (list.length && arrivedAt - list[0].at > SKEW_WINDOW_MS)) list.shift();
  }

  /** Geschätzt: Ankunft − createdAt im besten Fall (≈ −Vorgehen der Handyuhr); null = zu wenige Umschläge. */
  offset(device) {
    const list = this.samples.get(device);
    if (!list || list.length < SKEW_MIN_SAMPLES) return null;
    return Math.min(...list.map((s) => s.raw));
  }

  /** Umschlag mit der Sendung [txn] von [device] angekommen; [createdAt] = versiegelt (Uhr des Handys). */
  start(txn, device, createdAt, arrivedAt = this.now()) {
    if (!txn || this.byTxn.has(txn)) return;
    this.sweep();
    if (this.byTxn.size >= this.maxEntries) this.drop(this.byTxn.keys().next().value);
    this.byTxn.set(txn, { device, createdAt, arrivedAt, ackedAt: 0, envelopes: [] });
  }

  /** net.ack der Bridge für [txn]; [envelopeIds] = die eingereihten Umschläge mit dem net-ack (je Gerät einer). */
  acked(txn, envelopeIds, at = this.now()) {
    const t = txn && this.byTxn.get(txn);
    if (!t || t.ackedAt) return;
    t.ackedAt = at;
    t.envelopes = envelopeIds || [];
    for (const id of t.envelopes) this.byEnvelope.set(id, txn);
  }

  /**
   * Gerät [device] hat Umschlag [envelopeId] quittiert. War es das net-ack einer gemessenen Sendung an ihren Absender:
   * {txn, toGateway, bridge, back, total} in ms, sonst null. Mit geschätzter Uhrabweichung zusätzlich clock (so viele ms geht
   * die Uhr des Handys vor, negativ: nach) – toGateway ist dann relativ zum schnellsten Umschlag. Ohne Schätzung
   * toGateway null bei unplausibler Uhr.
   */
  confirmed(envelopeId, device, at = this.now()) {
    const txn = this.byEnvelope.get(envelopeId);
    if (!txn) return null;
    const t = this.byTxn.get(txn);
    if (!t || t.device !== device) return null;
    this.drop(txn);
    const raw = t.arrivedAt - t.createdAt;
    const offset = this.offset(device);
    const bridge = t.ackedAt - t.arrivedAt;
    const back = at - t.ackedAt;
    if (offset != null) {
      const toGateway = Math.max(0, raw - offset);
      if (toGateway < this.maxAgeMs) return { txn, toGateway, bridge, back, total: toGateway + bridge + back, clock: -offset };
    }
    const plausible = raw >= 0 && raw < this.maxAgeMs;
    return {
      txn,
      toGateway: plausible ? raw : null,
      bridge,
      back,
      total: at - (plausible ? t.createdAt : t.arrivedAt),
    };
  }

  drop(txn) {
    const t = this.byTxn.get(txn);
    if (!t) return;
    for (const id of t.envelopes) this.byEnvelope.delete(id);
    this.byTxn.delete(txn);
  }

  sweep() {
    const now = this.now();
    for (const [txn, t] of this.byTxn) if (now - t.arrivedAt > this.maxAgeMs) this.drop(txn);
  }

  /**
   * Logzeile: „Sendung 2f7d8255 bestätigt: Handy→Gateway 0,3 s · Bridge 0,1 s · zurück 4,2 s (gesamt 4,6 s)“; mit geschätzter
   * Uhrabweichung „Handy→Gateway ≈0,3 s“ und – ab einer Sekunde – „, Handyuhr +12,4 s“ am Ende.
   */
  static describe(r) {
    const s = (ms) => (ms == null ? '?' : `${(ms / 1000).toFixed(1).replace('.', ',')} s`);
    const est = r.clock != null;
    const clock = est && Math.abs(r.clock) >= 1000 ? `, Handyuhr ${r.clock > 0 ? '+' : '−'}${s(Math.abs(r.clock))}` : '';
    return `Sendung ${String(r.txn).slice(0, 8)} bestätigt: Handy→Gateway ${est ? '≈' : ''}${s(r.toGateway)} · Bridge ${s(r.bridge)} · zurück ${s(r.back)} (gesamt ${s(r.total)}${clock})`;
  }
}

module.exports = { SendTrace };
