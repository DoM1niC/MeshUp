'use strict';

/**
 * Weckruf ans Handy über seine Push-Adresse (UnifiedPush, etwa ntfy mit
 * push-gateway.messenger.3dns.eu, oder Firebase Cloud Messaging über den Mesh-Node:
 * https://mesh-node1.3xd.eu/fcm/<token>). Im Modus „Push statt Dauer-Dienst“ schläft MeshUp auf dem Handy
 * im Hintergrund; nach einem Weckruf startet es kurz und verbindet sich von selbst mit dem Computer
 * (und bleibt wach, solange er verbunden ist). Format wie PushManager.post in der App: POST mit
 * „wake“, ohne Inhalt, den der Push-Server lesen könnte. Die Adresse kommt verschlüsselt im Hello.
 *
 * Sparsam: Der erste Weckruf geht sofort raus, weitere mit wachsenden Abständen, bis sich das Handy
 * wieder meldet (reset). Von selbst (Zeitgeber, Verbindungsverlust) nur so oft, wie GAPS_MS lang ist –
 * hat das Handy den Computer etwa entfernt, wird es nicht ewig geweckt. Sitzt jemand am Computer
 * (Fenster geholt, aufgewacht), geht es mit dem längsten Abstand weiter.
 *
 * Geteilt mit MeshUp im Browser: Dort geht der POST nicht selbst raus (Content-Security-Policy, CORS),
 * sondern über den Mesh-Node (send, relay.js: RelayLink.wake) – die Abstände bleiben dieselben.
 */
const GAPS_MS = Object.freeze([0, 60000, 2 * 60000, 5 * 60000, 10 * 60000, 30 * 60000]);
const TIMEOUT_MS = 10000;
const WAKE_BODY = new TextEncoder().encode('wake');

/** Nur https-Adressen mit richtigem Hostnamen – wie PushManager.validEndpoint in der App. */
function validEndpoint(url) {
  if (typeof url !== 'string' || url.length > 512) return null;
  let u;
  try {
    u = new URL(url);
  } catch {
    return null;
  }
  const host = u.hostname.toLowerCase();
  if (u.protocol !== 'https:' || u.username || u.password) return null;
  if (!host.includes('.') || host === 'localhost' || host.endsWith('.local')) return null;
  if (/^[\d.]+$/.test(host) || host.includes(':') || host.startsWith('[')) return null;
  return url;
}

class PhoneWaker {
  /**
   * @param {{fetch?: typeof fetch, now?: () => number, timeoutMs?: number, send?: (url: string) => Promise<boolean>}} [options]
   *   send: Weckruf auf anderem Weg (Browser: über den Mesh-Node) statt selbst per fetch; true = gesendet.
   */
  constructor({ fetch = globalThis.fetch, now = Date.now, timeoutMs = TIMEOUT_MS, send = null } = {}) {
    this.fetch = fetch;
    this.now = now;
    this.timeoutMs = timeoutMs;
    this.send = send;
    this.count = 0;
    this.lastAt = 0;
    /** Letzter Weckruf für die Oberfläche: {at, ok} oder null. */
    this.last = null;
  }

  /** Darf jetzt wieder geweckt werden? user = jemand nutzt gerade den Computer. */
  due(user = false) {
    if (this.count === 0) return true;
    if (!user && this.count >= GAPS_MS.length) return false;
    const gap = GAPS_MS[Math.min(this.count, GAPS_MS.length - 1)];
    return this.now() - this.lastAt >= gap;
  }

  /** Das Handy hat sich gemeldet: Abstände von vorn. */
  reset() {
    this.count = 0;
    this.last = null;
  }

  /**
   * Weckt, wenn es fällig ist. Liefert true/false (gesendet/fehlgeschlagen) oder null (nicht fällig,
   * keine Adresse). user: jemand nutzt gerade den Computer.
   */
  async wake(endpoint, { user = false } = {}) {
    const url = validEndpoint(endpoint);
    if (!url || (!this.fetch && !this.send) || !this.due(user)) return null;
    this.count++;
    this.lastAt = this.now();
    let ok = false;
    try {
      if (this.send) {
        ok = !!(await this.send(url));
        this.last = { at: this.lastAt, ok };
        return ok;
      }
      const response = await this.fetch(url, {
        method: 'POST',
        headers: { 'Content-Type': 'application/octet-stream', TTL: '60', Urgency: 'high' },
        body: WAKE_BODY,
        redirect: 'manual',
        signal: AbortSignal.timeout(this.timeoutMs),
      });
      ok = response.status >= 200 && response.status < 300;
    } catch {
      ok = false;
    }
    this.last = { at: this.lastAt, ok };
    return ok;
  }
}

module.exports = { PhoneWaker, validEndpoint, GAPS_MS };
