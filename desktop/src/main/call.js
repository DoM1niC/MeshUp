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
 *  - Bildschirm teilen: getDisplayMedia der Oberfläche landet in ScreenPicker – welcher
 *    Bildschirm bzw. welches Fenster, wählt der Nutzer (unter Wayland in der Auswahl des Systems).
 */
const electron = require('electron');

/** Wartet mehr auf der Leitung zum Handy, wird ein Bild verworfen statt die Verzögerung zu vergrößern. */
const VIDEO_BACKLOG = 512 * 1024;
const MAX_FRAGMENTS = 64;
/** Antwortet die Oberfläche so lange nicht auf die Auswahl, gilt sie als abgebrochen. */
const PICK_TIMEOUT_MS = 5 * 60 * 1000;

class CallBridge {
  /**
   * @param {{window: () => import('electron').BrowserWindow | null, session: () => import('./link').Session | null,
   *          show: () => void, texts: () => Record<string, any>, icon: string,
   *          iconFor?: (avatarId: string | null) => Promise<any>, quiet: boolean, throttle: boolean}} options
   *   iconFor = rundes Profilbild für die Benachrichtigung (notifyicon.js), sonst icon;
   *   quiet = weder Fenster noch Benachrichtigung zeigen (Testläufe); throttle = Drosselung im
   *   Hintergrund außerhalb von Anrufen. Notification/powerSaveBlocker nur für Tests ersetzbar.
   */
  constructor({ window, session, show, texts, icon, iconFor = null, quiet, throttle, Notification = electron.Notification, powerSaveBlocker = electron.powerSaveBlocker }) {
    this.Notification = Notification;
    this.iconFor = iconFor;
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
    if (call.group && call.caller) body = (call.video ? texts.CALL_GROUP_VIDEO_FROM : texts.CALL_GROUP_FROM).replace('{name}', call.caller);
    else if (call.group) body = call.video ? texts.CALL_GROUP_VIDEO : texts.CALL_GROUP;
    const show = (icon) => {
      // Inzwischen angenommen, abgelehnt oder vorbei: nicht mehr klingeln lassen.
      if (this.ringing !== call.id) return;
      const note = new this.Notification({ title: String(call.name || 'MeshUp'), body, icon: icon || this.icon, silent: true, urgency: 'critical', timeoutType: 'never' });
      note.on('click', () => this.show());
      note.show();
      this.note = note;
    };
    // Mit dem Profilbild des Anrufers bzw. der Gruppe; das Laden wartet höchstens kurz.
    const pending = this.iconFor?.(call.avatar || null);
    if (pending) pending.then(show, () => show(this.icon));
    else show(this.icon);
  }

  calm() {
    const win = this.window();
    if (win && !win.isDestroyed()) win.flashFrame(false);
    this.note?.close();
    this.note = null;
  }
}

/**
 * Läuft MeshUp unter Wayland? Dann nimmt Chromium für desktopCapturer das PipeWire-Portal, also die
 * Auswahl des Systems – erkannt wie in WebRTC (DesktopCapturer::IsRunningUnderWayland):
 * XDG_SESSION_TYPE ist „wayland“ und WAYLAND_DISPLAY gesetzt.
 */
function isWayland(env = process.env, platform = process.platform) {
  return platform === 'linux' && /^wayland/i.test(env.XDG_SESSION_TYPE || '') && !!env.WAYLAND_DISPLAY;
}

/**
 * Was aus den Quellen von desktopCapturer wird: {source} = direkt teilen (null = nichts), {ask} =
 * die eigene Auswahl mit diesen Quellen zeigen. Unter Wayland hat der Nutzer schon in der Auswahl
 * des Systems gewählt – das gilt, auch wenn Electron danach zwei Quellen liefert (Bildschirm und
 * Fenster); eine zweite Auswahl gibt es dort nie. Sonst (Windows, X11) ohne das eigene Fenster und
 * gefragt, sobald mehr als eine Quelle bleibt.
 */
function screenChoice(sources, own, wayland) {
  if (wayland) return { source: sources[0] || null };
  const offered = sources.filter((s) => s.id !== own);
  return offered.length > 1 ? { ask: offered } : { source: offered[0] || null };
}

/**
 * Bildschirm teilen (session.setDisplayMediaRequestHandler): Was soll getDisplayMedia liefern?
 * desktopCapturer.getSources() zeigt unter Wayland die Auswahl des Systems (Portal, PipeWire); die
 * dort gewählte Quelle gilt direkt. Unter Windows und X11 kommen alle Bildschirme und Fenster; dann
 * wählt man in der Oberfläche (call.js) mit Vorschaubildern (screenChoice). Das eigene Fenster steht
 * dort nicht zur Wahl, andere Seiten als die eigene Oberfläche bekommen nichts.
 */
class ScreenPicker {
  /**
   * @param {{getSources: () => Promise<import('electron').DesktopCapturerSource[]>, ownSource: () => string|null,
   *          ask: (request: {id: number, sources: object[]}) => boolean, wayland?: boolean}} options
   *   ask zeigt die Auswahl in der Oberfläche; false = geht gerade nicht (kein Fenster). wayland =
   *   desktopCapturer zeigt die Auswahl des Systems (isWayland).
   */
  constructor({ getSources, ownSource, ask, wayland = false }) {
    this.getSources = getSources;
    this.ownSource = ownSource;
    this.ask = ask;
    this.wayland = wayland;
    this.next = 1;
    this.pending = new Map();
  }

  /** Handler für setDisplayMediaRequestHandler. */
  async handle(request, callback) {
    const reply = (source) => {
      try {
        callback(source ? { video: { id: source.id, name: source.name } } : {});
      } catch {
        // Seite inzwischen weg.
      }
    };
    let origin = String(request?.securityOrigin || '');
    try {
      origin = String(request?.frame?.url || origin);
    } catch {
      // Rahmen schon weg – dann zählt der Ursprung der Anfrage.
    }
    if (!request?.videoRequested || !origin.startsWith('file://')) return reply(null);
    let choice;
    try {
      choice = screenChoice(await this.getSources(), this.ownSource(), this.wayland);
    } catch (e) {
      console.warn('Bildschirm-Quellen nicht verfügbar:', e?.message || e);
      return reply(null);
    }
    if (!choice.ask) return reply(choice.source);
    const sources = choice.ask;
    const id = this.next++;
    const chosen = await new Promise((resolve) => {
      const timer = setTimeout(() => this.answer(id, null), PICK_TIMEOUT_MS);
      this.pending.set(id, (sourceId) => {
        clearTimeout(timer);
        resolve(sources.find((s) => s.id === sourceId) || null);
      });
      if (!this.ask({ id, sources: sources.map(describeSource) })) this.answer(id, null);
    });
    reply(chosen);
  }

  /** Antwort der Oberfläche: Kennung der Quelle oder null (abgebrochen). */
  answer(id, sourceId) {
    const done = this.pending.get(id);
    if (!done) return;
    this.pending.delete(id);
    done(typeof sourceId === 'string' ? sourceId : null);
  }

  /** Fenster neu geladen oder geschlossen: offene Auswahlen gelten als abgebrochen. */
  cancelAll() {
    for (const id of [...this.pending.keys()]) this.answer(id, null);
  }
}

/** Quelle für die Auswahl in der Oberfläche; Vorschau als JPEG, Programmsymbol als PNG (data:-Adressen). */
function describeSource(s) {
  const image = (img, jpeg) => {
    if (!img || typeof img.isEmpty !== 'function' || img.isEmpty()) return null;
    return jpeg ? `data:image/jpeg;base64,${img.toJPEG(75).toString('base64')}` : img.toDataURL();
  };
  return { id: s.id, name: String(s.name || ''), screen: String(s.id).startsWith('screen:'), thumbnail: image(s.thumbnail, true), icon: image(s.appIcon, false) };
}

module.exports = { CallBridge, ScreenPicker, isWayland, screenChoice, VIDEO_BACKLOG };
