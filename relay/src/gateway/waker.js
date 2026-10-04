'use strict';

/**
 * Weckrufe an schlafende Geräte des Besitzers (Plan §5.9): Wartet für ein Gerät etwas, das wecken darf, und ist es nicht
 * verbunden, geht ein inhaltsloser Weckruf an seine Push-Adresse – wie die App ihre Kontakte weckt (PushManager):
 * POST mit Inhalt „wake“, TTL 60, Urgency high, ohne Weiterleitungen. Die Adresse kommt aus Profile.pushEndpoint
 * (Hauptgerät), FromDevice.push (Zweitgeräte) bzw. dem Linkprofil. UnifiedPush/ntfy und die FCM-Adresse des Mesh-Nodes
 * (https://<node>/fcm/<Token>) sehen für das Gateway gleich aus – es braucht keine Google-Dienste.
 *
 * Höchstens ein Weckruf je Gerät alle 30 s; kommt in der Zeit Neues, folgt ein Weckruf, sobald die 30 s um sind (wenn es
 * dann noch schläft). Stille Einträge (stumme Chats, Status, Verlauf, Chat- und Kontaktstände) wecken nie. 404/410 heißt
 * „Adresse vergessen“. Nur https – außer mit insecure (Tests, lokaler ntfy); optional nur an erlaubte Rechner.
 */

const MIN_INTERVAL_MS = 30000;
const TIMEOUT_MS = 8000;
const WAKE_BODY = Buffer.from('wake');

class Waker {
  /**
   * @param {{fetch?: typeof fetch, now?: () => number, interval?: number, insecure?: boolean, hosts?: string[],
   *          log?: Function, onGone?: (device: string) => void}} o
   */
  constructor({ fetch = globalThis.fetch, now = () => Date.now(), interval = MIN_INTERVAL_MS, insecure = false, hosts = [], log = () => {}, onGone = () => {} } = {}) {
    this.fetch = fetch;
    this.now = now;
    this.interval = interval;
    this.insecure = insecure;
    this.hosts = hosts.map((h) => h.toLowerCase());
    this.log = log;
    this.onGone = onGone;
    /** Gerät → {at, timer} */
    this.state = new Map();
    this.counts = { sent: 0, failed: 0, skipped: 0 };
  }

  allowed(url) {
    let u;
    try {
      u = new URL(url);
    } catch {
      return false;
    }
    if (u.username || u.password) return false;
    if (u.protocol !== 'https:' && !(this.insecure && u.protocol === 'http:')) return false;
    const host = u.port ? `${u.hostname}:${u.port}` : u.hostname;
    return this.hosts.length === 0 || this.hosts.includes(host.toLowerCase()) || this.hosts.includes(u.hostname.toLowerCase());
  }

  /**
   * Gerät wecken, wenn erlaubt und nicht eben erst geweckt. stillNeeded() wird vor einem aufgeschobenen Weckruf gefragt
   * (schläft es noch, wartet noch etwas?).
   */
  wake(device, url, stillNeeded = () => true) {
    if (!url || !this.allowed(url)) {
      this.counts.skipped++;
      return false;
    }
    const s = this.state.get(device) || { at: -Infinity, timer: null };
    this.state.set(device, s);
    const wait = s.at + this.interval - this.now();
    if (wait > 0) {
      if (!s.timer) {
        s.timer = setTimeout(() => {
          s.timer = null;
          if (stillNeeded()) this.wake(device, url, stillNeeded);
        }, wait);
        s.timer.unref?.();
      }
      return false;
    }
    s.at = this.now();
    this.post(device, url);
    return true;
  }

  async post(device, url) {
    try {
      const res = await this.fetch(url, {
        method: 'POST',
        headers: { 'Content-Type': 'application/octet-stream', TTL: '60', Urgency: 'high' },
        body: WAKE_BODY,
        redirect: 'manual',
        signal: AbortSignal.timeout(TIMEOUT_MS),
      });
      if (res.status === 404 || res.status === 410) {
        this.counts.failed++;
        this.log(`Weckruf an ${device.slice(0, 8)}: Adresse ungültig (${res.status}) – vergessen`);
        this.onGone(device);
        return;
      }
      if (res.status >= 200 && res.status < 300) {
        this.counts.sent++;
        this.log(`Weckruf an ${device.slice(0, 8)} (${new URL(url).host}): ${res.status}`);
      }
      else {
        this.counts.failed++;
        this.log(`Weckruf an ${device.slice(0, 8)}: ${res.status}`);
      }
    } catch (err) {
      this.counts.failed++;
      this.log(`Weckruf an ${device.slice(0, 8)} fehlgeschlagen: ${err.message}`);
    }
  }

  /** Gerät ist verbunden: aufgeschobenen Weckruf vergessen. */
  connected(device) {
    const s = this.state.get(device);
    if (s?.timer) {
      clearTimeout(s.timer);
      s.timer = null;
    }
  }

  close() {
    for (const s of this.state.values()) if (s.timer) clearTimeout(s.timer);
  }
}

module.exports = { Waker, MIN_INTERVAL_MS };
