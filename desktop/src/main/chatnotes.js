'use strict';

/**
 * Benachrichtigungen zu Nachrichten am Computer: je Chat höchstens eine – die nächste Nachricht ersetzt sie, gelesen
 * (am Handy oder hier) verschwindet sie (renderer/notifyrules.js entscheidet, wann). Unter Linux (libnotify) kann
 * Electron eine Benachrichtigung nicht ersetzen: Die alte wird geschlossen – das nimmt sie auch aus der Liste der
 * Arbeitsfläche (GNOME, KDE; Docks zählen dort mit) –, dann erscheint die neue. Windows und macOS ersetzen sie selbst
 * über die gleiche Kennung (id: Tag des Toasts bzw. identifier); dort bleibt die alte unangetastet, ein spätes
 * close() träfe sonst die neue mit derselben Kennung.
 *
 * Das Profilbild lädt kurz (notifyicon.js): begin() vor dem Laden, show() danach – wurde der Chat inzwischen gelesen
 * oder kam eine neuere Nachricht, erscheint die verspätete nicht mehr.
 */
const crypto = require('node:crypto');

/** Feste, kurze Kennung je Chat: Windows erlaubt als Tag höchstens 64 (ältere Versionen 16) Zeichen. */
function tagOf(chat) {
  return `c${crypto.createHash('sha256').update(String(chat)).digest('hex').slice(0, 15)}`;
}

class ChatNotifications {
  /**
   * @param {{create: (options: object, chat: string) => {on: Function, show: Function, close: Function},
   *          platform?: string}} options
   *   create baut eine Benachrichtigung (Electron: new Notification(options); in Tests bzw. mit MESHUP_NOTIFY_LOG
   *   nachgebaut).
   */
  constructor({ create, platform = process.platform }) {
    this.create = create;
    this.replaces = platform === 'win32' || platform === 'darwin';
    /** Chat → stehende Benachrichtigung (festgehalten, sonst räumt der Garbage Collector sie samt Klick weg). */
    this.notes = new Map();
    /** Chat → Kennung der letzten Anfrage, deren Profilbild noch lädt. */
    this.pending = new Map();
    this.seq = 0;
  }

  /**
   * Neue Nachricht in [chat] soll gemeldet werden (key: Nachricht, siehe notifyrules.messageKey). Liefert die Kennung
   * für show() – oder null, wenn genau diese Nachricht schon gemeldet ist.
   */
  begin(chat, key = null) {
    if (key && this.notes.get(chat)?.meshKey === key) return null;
    const ticket = ++this.seq;
    this.pending.set(chat, ticket);
    return ticket;
  }

  /** Zeigt die Benachrichtigung zu begin(); null, wenn sie inzwischen überholt ist (gelesen, neuere Nachricht). */
  show(chat, ticket, options, onClick, key = null) {
    if (ticket == null || this.pending.get(chat) !== ticket) return null;
    this.pending.delete(chat);
    const old = this.notes.get(chat);
    const note = this.create({ ...options, id: tagOf(chat) }, chat);
    note.meshKey = key;
    note.on('click', () => {
      this.forget(chat, note);
      onClick?.();
    });
    // Vom Nutzer weggeklickt, abgelaufen oder ersetzt.
    note.on('close', () => this.forget(chat, note));
    this.notes.set(chat, note);
    if (old && !this.replaces) old.close();
    note.show();
    return note;
  }

  forget(chat, note) {
    if (this.notes.get(chat) === note) this.notes.delete(chat);
  }

  /** Chat gelesen: Benachrichtigung schließen, eine noch ladende nicht mehr zeigen. true = es stand eine. */
  close(chat) {
    this.pending.delete(chat);
    const note = this.notes.get(chat);
    if (!note) return false;
    this.notes.delete(chat);
    note.close();
    return true;
  }

  /** Alle schließen (abgemeldet, Beenden). */
  closeAll() {
    this.pending.clear();
    const all = [...this.notes.values()];
    this.notes.clear();
    all.forEach((note) => note.close());
    return all.length;
  }

  /** Chats mit stehender Benachrichtigung. */
  open() {
    return [...this.notes.keys()];
  }
}

module.exports = { ChatNotifications, tagOf };
