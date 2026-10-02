'use strict';

/**
 * Anrufe im Hauptprozess. Der Anruf läuft im CallManager des Handys; der Computer ist nur
 * Mikrofon, Lautsprecher, Kamera und Bildschirm (Oberfläche: renderer/call.js). Hier:
 *
 *  - Ton und Bild zwischen Verbindung und Oberfläche als einfache Nachrichten statt RPC – 50
 *    Pakete pro Sekunde und Teilnehmer: vom Handy {t: 'event', e: 'ca'|'cv', k, d} → 'call-media'
 *    (Bytes), aus der Oberfläche 'call-audio'/'call-video' → {t: 'ca', d} bzw. {t: 'cv', f}.
 *  - Staut sich die Leitung zum Handy, wird ein Bild gar nicht erst gesendet; die Oberfläche
 *    bekommt dann dasselbe „callVideoDrop“ wie vom Handy (weniger Bitrate, weiter mit Schlüsselbild).
 *  - Während eines Anrufs drosselt Chromium die Oberfläche im Hintergrund nicht (Ton, Zeitgeber)
 *    und das System schläft nicht ein.
 *  - Eingehender Anruf bei verstecktem oder minimiertem Fenster: zeigen, ohne den Fokus zu
 *    stehlen, blinken und eine Systembenachrichtigung (geklingelt wird in der Oberfläche).
 *  - Der letzte Stand bleibt hier: Ein neues Fenster (macOS) bekommt ihn mit state().
 */
const electron = require('electron');

/** Wartet mehr auf der Leitung zum Handy, wird ein Bild verworfen statt die Verzögerung zu vergrößern. */
const VIDEO_BACKLOG = 512 * 1024;
const MAX_FRAGMENTS = 64;

class CallBridge {
  /**
   * @param {{window: () => import('electron').BrowserWindow | null, session: () => import('./link').Session | null,
   *          show: () => void, texts: () => Record<string, any>, icon: string, quiet: boolean, throttle: boolean}} options
   *   quiet = weder Fenster noch Benachrichtigung zeigen (Testläufe); throttle = Drosselung im
   *   Hintergrund außerhalb von Anrufen. Notification/powerSaveBlocker nur für Tests ersetzbar.
   */
  constructor({ window, session, show, texts, icon, quiet, throttle, Notification = electron.Notification, powerSaveBlocker = electron.powerSaveBlocker }) {
    this.Notification = Notification;
    this.power = powerSaveBlocker;
    this.window = window;
    this.session = session;
    this.show = show;
    this.texts = texts;
    this.icon = icon;
    this.quiet = quiet;
    this.throttle = throttle;
    this.active = false;
    this.current = null;
    this.ringing = null;
    this.note = null;
    this.blocker = null;
    this.blockerType = null;
  }

  webContents() {
    const win = this.window();
    return win && !win.isDestroyed() ? win.webContents : null;
  }

  /** Ereignis vom Handy; true = hier erledigt (Ton/Bild), sonst geht es wie gewohnt an die Oberfläche. */
  onEvent(m) {
    if (m.e === 'ca' || m.e === 'cv') {
      const wc = this.webContents();
      if (wc && typeof m.d === 'string') wc.send('call-media', m.e === 'ca' ? 'a' : 'v', String(m.k || ''), Buffer.from(m.d, 'base64'));
      return true;
    }
    if (m.e === 'call') this.onCall(m.call || null);
    return false;
  }

  /** Ein Tonpaket aus der Oberfläche (seq | ADPCM-Block). */
  sendAudio(bytes) {
    const session = this.session();
    if (!session || !(bytes instanceof Uint8Array) || bytes.length < 5 || bytes.length > 1024) return;
    session.trySend({ t: 'ca', d: Buffer.from(bytes).toString('base64') });
  }

  /** Alle Fragmente eines Videobildes aus der Oberfläche. */
  sendVideo(fragments) {
    const session = this.session();
    if (!session || !Array.isArray(fragments) || !fragments.length || fragments.length > MAX_FRAGMENTS) return;
    if (!fragments.every((f) => f instanceof Uint8Array)) return;
    if (session.socket.writableLength > VIDEO_BACKLOG) {
      this.webContents()?.send('event', { t: 'event', e: 'callVideoDrop' });
      return;
    }
    session.trySend({ t: 'cv', f: fragments.map((f) => Buffer.from(f).toString('base64')) });
  }

  /** Verbindung zum Handy weg: kein Anruf mehr hier. */
  reset() {
    this.onCall(null);
  }

  /** Laufender Anruf für ein neues Fenster, elapsed bis jetzt weitergezählt; sonst null. */
  snapshot() {
    if (!this.current) return null;
    const { call, at } = this.current;
    return call.elapsed == null ? call : { ...call, elapsed: call.elapsed + (Date.now() - at) };
  }

  onCall(call) {
    const active = !!call && call.phase !== 'ended';
    this.current = active ? { call, at: Date.now() } : null;
    const wc = this.webContents();
    if (active !== this.active) {
      this.active = active;
      wc?.setBackgroundThrottling(active ? false : this.throttle);
    }
    this.keepAwake(active && call.here ? (call.video ? 'prevent-display-sleep' : 'prevent-app-suspension') : null);
    const ringing = active && call.phase === 'incoming' ? call.id : null;
    if (ringing && ringing !== this.ringing) {
      this.ringing = ringing;
      this.attention(call);
    } else if (!ringing && this.ringing) {
      this.ringing = null;
      this.calm();
    }
  }

  keepAwake(type) {
    if (type === this.blockerType) return;
    if (this.blocker !== null && this.power.isStarted(this.blocker)) this.power.stop(this.blocker);
    this.blocker = type ? this.power.start(type) : null;
    this.blockerType = type;
  }

  /** Es klingelt: Fenster zeigen ohne Fokus zu stehlen bzw. blinken, dazu eine Benachrichtigung. */
  attention(call) {
    const win = this.window();
    const visible = !!win && !win.isDestroyed() && win.isVisible() && !win.isMinimized();
    const focused = visible && win.isFocused();
    if (win && !win.isDestroyed() && !this.quiet) {
      if (!win.isVisible()) win.showInactive();
      if (!focused) win.flashFrame(true);
    }
    if (focused || this.quiet || !this.Notification.isSupported()) return;
    const texts = this.texts();
    let body = call.video ? texts.CALL_VIDEO : texts.CALL_VOICE;
    if (call.group) body = call.caller ? texts.CALL_GROUP_FROM.replace('{name}', call.caller) : texts.CALL_GROUP;
    const note = new this.Notification({ title: String(call.name || 'MeshUp'), body, icon: this.icon, silent: true, urgency: 'critical', timeoutType: 'never' });
    note.on('click', () => this.show());
    note.show();
    this.note = note;
  }

  calm() {
    const win = this.window();
    if (win && !win.isDestroyed()) win.flashFrame(false);
    this.note?.close();
    this.note = null;
  }
}

module.exports = { CallBridge, VIDEO_BACKLOG };
