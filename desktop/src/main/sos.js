'use strict';

/**
 * Notrufe im Hauptprozess: Meldet das Handy einen neuen laufenden Notruf (Ereignis „sos“), zeigt
 * MeshUp das Fenster, ohne den Fokus zu stehlen, lässt es blinken und schickt eine dringende
 * Systembenachrichtigung – auch wenn das Fenster versteckt im Infobereich liegt. Jeder Notruf
 * alarmiert nur einmal (seine ID ist eindeutig), beendete gar nicht. Angezeigt wird er in der
 * Oberfläche (renderer/sos.js); dorthin geht das Ereignis weiter.
 */
const electron = require('electron');

class SosBridge {
  /**
   * @param {{window: () => import('electron').BrowserWindow | null, show: () => void,
   *          texts: () => Record<string, any>, icon: string,
   *          iconFor?: (avatarId: string | null) => Promise<any>, quiet: boolean}} options
   *   iconFor = rundes Profilbild für die Benachrichtigung (notifyicon.js), sonst icon;
   *   quiet = weder Fenster noch Benachrichtigung (Testläufe). Notification nur für Tests ersetzbar.
   */
  constructor({ window, show, texts, icon, iconFor = null, quiet, Notification = electron.Notification }) {
    this.window = window;
    this.show = show;
    this.texts = texts;
    this.icon = icon;
    this.iconFor = iconFor;
    this.quiet = quiet;
    this.Notification = Notification;
    /** Schon gemeldete Notrufe (IDs); bleibt über Verbindungsabbrüche hinweg. */
    this.known = new Set();
    this.notes = [];
  }

  /** Ereignis vom Handy; nie „erledigt“ – die Oberfläche bekommt es auch. Liefert die neu alarmierten Notrufe. */
  onEvent(m) {
    if (!m || m.e !== 'sos' || !Array.isArray(m.alerts)) return [];
    const fresh = [];
    for (const a of m.alerts) {
      if (!a || typeof a.id !== 'string' || this.known.has(a.id)) continue;
      this.known.add(a.id);
      if (a.endedAt > 0) continue;
      fresh.push(a);
    }
    if (this.known.size > 500) this.known = new Set([...this.known].slice(-200));
    fresh.forEach((a) => this.alarm(a));
    return fresh;
  }

  alarm(a) {
    if (this.quiet) return;
    const win = this.window();
    if (win && !win.isDestroyed()) {
      if (!win.isVisible() || win.isMinimized()) win.showInactive();
      win.flashFrame(true);
    }
    if (typeof this.Notification.isSupported === 'function' && !this.Notification.isSupported()) return;
    const texts = this.texts();
    const show = (icon) => {
      const note = new this.Notification({
        title: String(texts.SOS_TITLE).replace('{name}', a.name || '?'),
        body: a.text || texts.SOS_BODY,
        icon: icon || this.icon,
        urgency: 'critical',
        timeoutType: 'never',
      });
      note.on('click', () => this.show());
      note.show();
      // Festhalten, sonst räumt der Garbage Collector die Benachrichtigung samt Klick weg.
      this.notes.push(note);
      if (this.notes.length > 10) this.notes.shift();
    };
    // Mit dem Profilbild des Kontakts (bei Notrufen aus der Nähe meist keins); wartet höchstens kurz.
    const pending = this.iconFor?.(a.avatarId || null);
    if (pending) pending.then(show, () => show(this.icon));
    else show(this.icon);
  }
}

module.exports = { SosBridge };
