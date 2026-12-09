'use strict';

/**
 * Anrufe an iPhones, die gerade nicht verbunden sind: VoIP-Push über APNs (apns.js).
 *
 * iOS hält im Hintergrund keine Verbindung zum Node. Für einen Anruf weckt nur ein VoIP-Push (PushKit) die App – und jeden
 * muss sie sofort als Anruf melden (CallKit), sonst sperrt iOS ihr die Pushes. Der Node darf also nur bei einem Anruf pushen.
 * Erkannt wird der Anruf an den Tunnel-Anfragen: Im Anruf fragen die Apps (Android wie iOS) für das Gegenüber alle 5–6 s
 * einen Tunnel an (CALL_TUNNEL_RETRY_MS), sonst höchstens alle 30 s. Fragt derselbe Anrufer binnen 15 s mindestens zweimal
 * (wenigstens 2 s auseinander) vergeblich nach einem Gerät, dessen Postfach hier ein VoIP-Token kennt (mailbox.js), geht
 * ein VoIP-Push hinaus – je Paar höchstens einer je Minute, je Gerät höchstens 3 in 10 Minuten.
 *
 * Vergeblich heißt: Das Gerät ist nicht angemeldet – oder seine Steuerverbindung schweigt. iOS hält die App an, die
 * Verbindung bleibt aber noch eine Weile offen. Darum bekommt ein angemeldetes Ziel bei der ersten Anfrage ein ping; kam bis
 * zur nächsten Anfrage nichts zurück, zählen beide als vergeblich.
 *
 * Nur im Speicher; protokolliert wird nichts mit Schlüsseln. Apple sieht das Token und dass es klingeln soll, nicht wer
 * anruft. Grenze: Der Anrufer muss bei dem Node anfragen, bei dem das iPhone sein Postfach hat – Tunnel gehen nicht über
 * Nodes hinweg (die Apps fragen bei den Nodes des Gegenübers aus dessen Profil).
 */
const WINDOW_MS = 15000;
const MIN_GAP_MS = 2000;
const PAIR_GAP_MS = 60000;
const TARGET_WINDOW_MS = 10 * 60000;
const TARGET_MAX = 3;
const MAX_TRACKED = 10000;

class CallWaker {
  /**
   * @param {{mailbox: import('./mailbox').Mailboxes, apns: {voip: Function}, now?: () => number, log?: (m: string) => void}} options
   *   now: dieselbe Uhr wie Client.lastReceived in relay.js (Date.now) – Tests setzen eine eigene.
   */
  constructor({ mailbox, apns, now = () => Date.now(), log = () => {} }) {
    this.mailbox = mailbox;
    this.apns = apns;
    this.now = now;
    this.log = log;
    /** „Anrufer>Ziel“ → {misses: [Zeit], probeAt, pushedAt} */
    this.pairs = new Map();
    /** Ziel → Zeiten der letzten VoIP-Pushes */
    this.targets = new Map();
    this.counts = { pushed: 0, limited: 0, failed: 0 };
  }

  stats() {
    return { ...this.counts };
  }

  /**
   * Tunnel-Anfrage (connect) von [caller] an [key]; [target]: dessen Steuerverbindung (relay.js Client) oder null.
   * Liefert die Antwort von APNs, wenn ein VoIP-Push hinausging (Tests), sonst null.
   */
  connect(caller, key, target) {
    if (caller === key) return null;
    const voip = this.mailbox.voipFor(key);
    if (!voip) return null;
    const now = this.now();
    const id = `${caller}>${key}`;
    let pair = this.pairs.get(id);
    if (!pair) {
      if (this.pairs.size >= MAX_TRACKED) this.sweep();
      if (this.pairs.size >= MAX_TRACKED) return null;
      pair = { misses: [], probeAt: 0, pushedAt: 0 };
      this.pairs.set(id, pair);
    }
    pair.misses = pair.misses.filter((t) => now - t < WINDOW_MS);
    if (target && !target.closed) {
      if (pair.probeAt && target.lastReceived >= pair.probeAt) {
        // Hat geantwortet – das Gerät ist da; die App baut den Tunnel selbst auf.
        pair.misses = [];
        pair.probeAt = 0;
        return null;
      }
      if (!pair.probeAt || now - pair.probeAt >= WINDOW_MS) {
        pair.probeAt = now;
        target.send({ t: 'ping' });
        return null;
      }
      // Seit der letzten Anfrage keine Antwort: Die damalige zählt mit.
      if (!pair.misses.includes(pair.probeAt)) pair.misses.push(pair.probeAt);
    }
    const last = pair.misses[pair.misses.length - 1];
    if (last !== undefined && now - last < MIN_GAP_MS) return null;
    pair.misses.push(now);
    if (pair.misses.length < 2) return null;
    return this.push(id, pair, key, voip, now);
  }

  push(id, pair, key, voip, now) {
    pair.misses = [];
    pair.probeAt = 0;
    if (pair.pushedAt && now - pair.pushedAt < PAIR_GAP_MS) return null;
    const recent = (this.targets.get(key) || []).filter((t) => now - t < TARGET_WINDOW_MS);
    if (recent.length >= TARGET_MAX) {
      this.counts.limited += 1;
      this.targets.set(key, recent);
      return null;
    }
    recent.push(now);
    this.targets.set(key, recent);
    pair.pushedAt = now;
    return this.apns.voip(voip.token).then(
      (r) => {
        if (r.status === 200) this.counts.pushed += 1;
        else this.counts.failed += 1;
        // Token ungültig bzw. abgemeldet: vergessen, bis das Gerät ein neues nennt.
        if (r.status === 404 || r.status === 410) this.mailbox.forgetVoip(voip.box, voip.token);
        else if (r.status !== 200 && r.status !== 429) this.log(`VoIP-Push gescheitert (${r.status})`);
        return r;
      },
      () => {
        this.counts.failed += 1;
        return { status: 0 };
      },
    );
  }

  /** Alte Einträge entfernen (jede Minute aus relay.js). */
  sweep() {
    const now = this.now();
    for (const [id, p] of this.pairs) {
      const idle = Math.max(p.pushedAt ? p.pushedAt + PAIR_GAP_MS : 0, p.probeAt + WINDOW_MS, ...p.misses.map((t) => t + WINDOW_MS));
      if (idle <= now) this.pairs.delete(id);
    }
    for (const [key, times] of this.targets) {
      const kept = times.filter((t) => now - t < TARGET_WINDOW_MS);
      if (kept.length) this.targets.set(key, kept);
      else this.targets.delete(key);
    }
  }
}

module.exports = { CallWaker, WINDOW_MS, MIN_GAP_MS, PAIR_GAP_MS, TARGET_MAX };
