'use strict';

/**
 * Laufzeit einer Sendung in ein Netz, Stück für Stück – für das Log, wenn eine Nachricht am Handy lange „mit Uhr“ steht.
 * Die Uhr verschwindet erst, wenn die Bestätigung der Bridge (net-ack) zurück auf dem Handy ist; dazwischen liegen:
 *
 *   Handy → Gateway   Umschlag versiegelt (createdAt, Uhr des Handys) bis angekommen (Uhr des Gateways)
 *   Bridge            angekommen bis net.ack der Bridge (samt Hochladen eines Mediums vom Handy)
 *   zurück            net-ack eingereiht bis das Handy diesen Umschlag quittiert (DONE)
 *
 * Handy und Gateway haben verschiedene Uhren; geht die des Handys vor, wird das erste Stück negativ – dann steht „?“.
 * Nur das Gerät, das gesendet hat, zählt (andere eigene Geräte bekommen das net-ack auch). Was nach [maxAgeMs] noch
 * offen ist (Handy weg, Sendung abgelehnt), fällt still heraus.
 */
class SendTrace {
  constructor({ now = () => Date.now(), maxAgeMs = 15 * 60 * 1000, maxEntries = 500 } = {}) {
    this.now = now;
    this.maxAgeMs = maxAgeMs;
    this.maxEntries = maxEntries;
    this.byTxn = new Map();
    this.byEnvelope = new Map(); // Umschlag des net-ack → txn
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
   * {txn, toGateway, bridge, back, total} in ms (toGateway null bei unplausibler Uhr), sonst null.
   */
  confirmed(envelopeId, device, at = this.now()) {
    const txn = this.byEnvelope.get(envelopeId);
    if (!txn) return null;
    const t = this.byTxn.get(txn);
    if (!t || t.device !== device) return null;
    this.drop(txn);
    const toGateway = t.arrivedAt - t.createdAt;
    const plausible = toGateway >= 0 && toGateway < this.maxAgeMs;
    return {
      txn,
      toGateway: plausible ? toGateway : null,
      bridge: t.ackedAt - t.arrivedAt,
      back: at - t.ackedAt,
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

  /** Logzeile: „Sendung 2f7d8255 bestätigt: Handy→Gateway 0,3 s · Bridge 0,1 s · zurück 4,2 s (gesamt 4,6 s)“. */
  static describe(r) {
    const s = (ms) => (ms == null ? '?' : `${(ms / 1000).toFixed(1).replace('.', ',')} s`);
    return `Sendung ${String(r.txn).slice(0, 8)} bestätigt: Handy→Gateway ${s(r.toGateway)} · Bridge ${s(r.bridge)} · zurück ${s(r.back)} (gesamt ${s(r.total)})`;
  }
}

module.exports = { SendTrace };
