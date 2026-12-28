'use strict';

/*
 * Was das Handy nach dem Verbinden von selbst schickt (DesktopBridge.run: Chatliste, Anrufliste ab Stufe 16, Live-Standorte
 * ab 24, Notrufe, Anmeldungen in Netzen ab 27, eigene Listen ab 45, Feed ab 62, KI-Assistent ab 69), muss die Oberfläche nicht noch einmal anfragen – bisher tat sie es für
 * jedes davon zusätzlich, Notrufe und Anmeldungen sogar bei jeder Änderung des Zustands.
 *
 * Angefragt wird nur noch, wenn das Ereignis ausbleibt: Hat die Oberfläche den Beginn der Sitzung selbst gesehen
 * (Ereignis „session“ vor allen anderen dieser Verbindung), wartet need() kurz auf das Ereignis und fragt erst danach.
 * Ist sie mitten in einer Sitzung geladen (Neuladen, neues Fenster), hat sie die ersten Ereignisse verpasst – dann gleich.
 * Ältere Handys, die etwas nicht von selbst schicken, bekommen so nach WAIT_MS die Anfrage wie bisher.
 *
 * Läuft in der Oberfläche (window.MeshSessionPush, an window.meshup gehängt) und unter Node (test/sessionpush.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshSessionPush = api.attach(root.meshup);
})(globalThis, () => {
  /** So lange auf ein Ereignis des Handys warten, bevor doch angefragt wird. */
  const WAIT_MS = 2500;
  /** Ereignisse, die das Handy beim Verbinden selbst schickt. */
  const PUSHED = new Set(['chats', 'calls', 'liveMap', 'sos', 'netLogins', 'chatLists', 'communityInvites', 'feed', 'assistant']);

  class SessionPush {
    constructor({ waitMs = WAIT_MS, timers = globalThis } = {}) {
      this.waitMs = waitMs;
      this.timers = timers;
      /** Beginn der Sitzung, deren Anfang die Oberfläche gesehen hat (link.since), sonst null. */
      this.since = null;
      this.seen = new Set();
    }

    /** Ereignis vom Handy (über window.meshup.onEvent). */
    event(m) {
      if (!m || typeof m.e !== 'string') return;
      if (m.e === 'session') {
        this.since = m.since ?? null;
        this.seen = new Set();
      } else if (PUSHED.has(m.e)) {
        this.seen.add(m.e);
      }
    }

    /** Kam name in dieser Sitzung schon? */
    has(name) {
      return this.seen.has(name);
    }

    /**
     * Stand von name für die Sitzung since (link.since aus dem Zustand) sicherstellen: Ist das Ereignis schon da oder
     * kommt es binnen waitMs, nichts tun; sonst fetch(). Mitten in einer Sitzung geladen: gleich fetch().
     */
    need(name, since, fetch) {
      if (since == null || since !== this.since) {
        fetch();
        return;
      }
      if (this.seen.has(name)) return;
      const seen = this.seen;
      this.timers.setTimeout(() => {
        if (this.since === since && this.seen === seen && !seen.has(name)) fetch();
      }, this.waitMs);
    }
  }

  /** Die eine Instanz der Oberfläche, an die Ereignisse von api gehängt. */
  function attach(api) {
    const push = new SessionPush();
    api?.onEvent?.((m) => push.event(m));
    return push;
  }

  return { WAIT_MS, PUSHED, SessionPush, attach };
});
