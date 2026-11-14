'use strict';

/*
 * Wann MeshUp am Computer (und im Browser) zu einer Nachricht benachrichtigt – wie bei WhatsApp Desktop. Grundlage ist
 * die Chatliste vom Handy (Ereignis „chats“ bzw. Anfrage „chats“): je Chat die Zahl der Ungelesenen, ob stumm, ob die
 * letzte Nachricht die eigene ist, deren Zeit und – von neueren Handys – ihre ID (lastId).
 *
 *   - Benachrichtigt wird nur zu neuen, ungelesenen, fremden Nachrichten in nicht stummen Chats – und nicht, wenn das
 *     Fenster den Chat gerade zeigt und vorn ist. Stumme Chats melden sich wie bei WhatsApp doch, sobald darin eine
 *     ungelesene Erwähnung von mir neu dazukommt (mention, Stufe 21 – persönlich oder „@alle“).
 *   - Je Nachricht höchstens einmal: Gemerkt werden die Nachrichten (Chat + lastId, ohne ID Zeit und Zahl), zu denen
 *     schon benachrichtigt wurde bzw. die das Handy schon als gelesen gemeldet hat. Der Merker übersteht ein neues
 *     Verbinden; doppelte oder verspätete Listen melden nichts zweimal.
 *   - Rückstau: Die erste Liste nach dem Verbinden enthält, was inzwischen auf dem Handy ankam. Dazu gibt es nur eine
 *     Benachrichtigung, wenn die Nachricht höchstens BACKLOG_MS vor dem Verbinden kam (beim ersten Verbinden nach dem
 *     Start außerdem erst nach dem Start) – alles Ältere hat das Handy längst gemeldet.
 *   - Je Chat eine Benachrichtigung, die die nächste Nachricht ersetzt. Gelesen – am Handy (Zahl fällt auf 0 bzw.
 *     sinkt), hier oder auf einem anderen Gerät –, stumm geschaltet oder aus der Liste verschwunden: Sie verschwindet.
 *   - Zähler am Symbol: Summe der Ungelesenen in nicht stummen Chats – wie die Chatliste und der Zähler der App.
 *
 * Nur die Regeln; zeigen und schließen tut die Oberfläche über window.meshup (Hauptprozess bzw. src/web/api.js).
 * Läuft in der Oberfläche (window.MeshNotify) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshNotify = api;
})(globalThis, () => {
  /** Rückstau nach dem Verbinden: Nachrichten, die höchstens so lange vor dem Verbinden kamen, gelten noch als neu. */
  const BACKLOG_MS = 60 * 1000;
  /** So viele Nachrichten merkt sich die Oberfläche (die ältesten fallen heraus). */
  const MAX_KEYS = 2000;

  const count = (n) => Math.max(0, Math.floor(Number(n) || 0));

  /**
   * Kennung der letzten Nachricht eines Chats: mit lastId genau diese Nachricht; ältere Handys schicken keine ID – dann
   * Zeit und Zahl der Ungelesenen (eine weitere Nachricht mit derselben Zeit ändert die Zahl). null ohne Nachricht.
   */
  function messageKey(c) {
    if (!c || typeof c.id !== 'string') return null;
    if (typeof c.lastId === 'string' && c.lastId) return `${c.id}\n${c.lastId}`;
    const time = Number(c.lastTime) || 0;
    return time > 0 ? `${c.id}\nt${time}#${count(c.unread)}` : null;
  }

  /** Zähler am Symbol: ungelesene Nachrichten in nicht stummen Chats. */
  function unreadTotal(chats) {
    return (Array.isArray(chats) ? chats : []).reduce((n, c) => (c && !c.muted ? n + count(c.unread) : n), 0);
  }

  class ChatNotifier {
    /**
     * @param {{backlogMs?: number, max?: number, startedAt?: number}} options
     *   startedAt: Start der Oberfläche (Uhr dieses Computers) – davor Angekommenes meldet das erste Verbinden nie.
     */
    constructor({ backlogMs = BACKLOG_MS, max = MAX_KEYS, startedAt = Date.now() } = {}) {
      this.backlogMs = backlogMs;
      this.max = max;
      this.startedAt = startedAt;
      /** Stand je Chat aus der letzten Liste: id → {unread, key, lastTime}; null = noch keine Liste. */
      this.known = null;
      /** Nachrichten (messageKey), zu denen schon benachrichtigt wurde bzw. die nicht (mehr) zu melden sind. */
      this.seen = new Set();
      /** Chats, zu denen gerade eine Benachrichtigung steht (soweit die Oberfläche das weiß). */
      this.shown = new Set();
      this.connectedAt = 0;
      this.backlog = false;
    }

    /**
     * Neue Verbindung zum Handy (auch eine, die eine alte ersetzt); at = seit wann (link.since). Die nächste Liste ist
     * ein Rückstau. Dieselbe Verbindung ein zweites Mal (Ereignis „session“ und danach der Zustand) zählt nicht.
     */
    connected(at = Date.now()) {
      const since = Number(at) || Date.now();
      if (since === this.connectedAt) return;
      this.connectedAt = since;
      this.backlog = true;
    }

    remember(key) {
      if (!key) return;
      this.seen.delete(key);
      this.seen.add(key);
      if (this.seen.size > this.max) this.seen.delete(this.seen.values().next().value);
    }

    /**
     * Neue Chatliste vom Handy. visible = Chat, den das Fenster gerade zeigt, während es vorn ist (sonst null).
     * Liefert {notify: [{chat, key, unread}], close: [Chat-IDs], badge} – notify mit dem Chat aus der Liste.
     */
    update(chats, { visible = null } = {}) {
      const list = (Array.isArray(chats) ? chats : []).filter((c) => c && typeof c.id === 'string');
      const first = this.known === null;
      const backlog = this.backlog || first;
      // Rückstau: was davor kam, hat das Handy schon gemeldet; beim ersten Verbinden auch nichts von vor dem Start.
      const since = this.connectedAt - this.backlogMs;
      const oldest = first ? Math.max(since, this.startedAt) : since;
      const before = this.known || new Map();
      const known = new Map();
      const notify = [];
      const close = [];
      for (const c of list) {
        const unread = count(c.unread);
        const key = messageKey(c);
        const lastTime = Number(c.lastTime) || 0;
        const prev = before.get(c.id);
        const mention = c.mention === true;
        known.set(c.id, { unread, key, lastTime, mention });
        // Stumm, aber eine Erwähnung von mir kam neu dazu: meldet sich trotzdem (nur diese, nicht jede weitere Nachricht).
        const quiet = c.muted && !(mention && !prev?.mention);
        // Gelesen (Zahl auf 0 bzw. gesunken) oder stumm geschaltet: Die Benachrichtigung des Chats verschwindet.
        if (this.shown.has(c.id) && (unread === 0 || (c.muted && !mention) || (prev && unread < prev.unread))) {
          this.shown.delete(c.id);
          close.push(c.id);
        }
        // Gelesen, eigene oder stumme: diese Nachricht nie (mehr) melden – auch nicht, wenn eine verspätete Liste sie
        // noch einmal als ungelesen zeigt.
        if (unread === 0 || c.lastOutgoing === true || quiet) {
          this.remember(key);
          continue;
        }
        if (!key || this.seen.has(key)) continue;
        // Live: Neu ist, was die Zahl erhöht – oder eine andere letzte Nachricht, nachdem dazwischen gelesen wurde.
        // Im Rückstau zählt jede noch nicht gemerkte Nachricht; dort entscheidet ihr Alter.
        const fresh = backlog || !prev || unread > prev.unread || (key !== prev.key && unread < prev.unread);
        if (!fresh) continue;
        this.remember(key);
        if (backlog && lastTime < oldest) continue;
        // Liste älter als die vorige (verspätete Antwort): nichts melden.
        if (prev && lastTime < prev.lastTime) continue;
        if (visible === c.id) continue;
        notify.push({ chat: c, key, unread });
        this.shown.add(c.id);
      }
      // Chat nicht mehr in der Liste (gelöscht, Bridge entkoppelt): seine Benachrichtigung auch nicht.
      for (const id of [...this.shown]) {
        if (!known.has(id)) {
          this.shown.delete(id);
          close.push(id);
        }
      }
      this.known = known;
      this.backlog = false;
      return { notify, close, badge: unreadTotal(list) };
    }

    /** Chat hier geöffnet: Seine Benachrichtigung ist erledigt; true = es stand eine (schließen). */
    opened(chat) {
      const key = this.known?.get(chat)?.key;
      this.remember(key);
      return this.shown.delete(chat);
    }

    /** Abgemeldet: alles vergessen. Liefert die Chats, deren Benachrichtigung noch steht. */
    reset() {
      const open = [...this.shown];
      this.known = null;
      this.seen.clear();
      this.shown.clear();
      this.connectedAt = 0;
      this.backlog = false;
      return open;
    }
  }

  /**
   * Gehört das dauerhaft Gemerkte der Oberfläche (app.js noteAccount) zu einem anderen Konto als dem jetzigen? known: der
   * Merker (Schlüssel des Handys bzw. „none“ = abgemeldet; null = noch nie gemerkt – dann gehört es zum jetzigen), now: jetzt.
   */
  function accountChanged(known, now) {
    return known != null && known !== '' && known !== now;
  }

  return Object.freeze({ BACKLOG_MS, MAX_KEYS, ChatNotifier, messageKey, unreadTotal, accountChanged });
});
