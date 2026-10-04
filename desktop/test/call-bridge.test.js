'use strict';

// Anrufe im Hauptprozess (src/main/call.js) mit nachgebautem Fenster, Sitzung und Benachrichtigung.
const test = require('node:test');
const assert = require('node:assert/strict');
const { CallBridge, ScreenPicker, isWayland, screenChoice, VIDEO_BACKLOG } = require('../src/main/call');

const TEXTS = {
  CALL_VOICE: 'Eingehender Sprachanruf',
  CALL_VIDEO: 'Eingehender Videoanruf',
  CALL_GROUP: 'Eingehender Gruppenanruf',
  CALL_GROUP_FROM: 'Gruppenanruf von {name}',
  CALL_GROUP_VIDEO: 'Eingehender Gruppen-Videoanruf',
  CALL_GROUP_VIDEO_FROM: 'Gruppen-Videoanruf von {name}',
};

function setup({ backlog = 0, visible = true, focused = true, quiet = false, iconFor = null } = {}) {
  const sent = [];
  const ui = [];
  const notes = [];
  const power = { started: [], stopped: [] };
  const win = {
    visible,
    focused,
    shownInactive: 0,
    flashes: [],
    isDestroyed: () => false,
    isVisible() {
      return this.visible;
    },
    isMinimized: () => false,
    isFocused() {
      return this.focused;
    },
    showInactive() {
      this.shownInactive++;
      this.visible = true;
    },
    flashFrame(on) {
      this.flashes.push(on);
    },
    webContents: {
      throttling: [],
      send: (...args) => ui.push(args),
      setBackgroundThrottling(on) {
        this.throttling.push(on);
      },
    },
  };
  const session = { socket: { writableLength: backlog }, get backlog() { return this.socket.writableLength; }, trySend: (m) => sent.push(m) };
  class FakeNotification {
    static isSupported() {
      return true;
    }

    constructor(options) {
      this.options = options;
      this.closed = false;
      notes.push(this);
    }

    on() {}

    show() {
      this.shown = true;
    }

    close() {
      this.closed = true;
    }
  }
  let next = 0;
  const powerSaveBlocker = {
    start(type) {
      power.started.push(type);
      return ++next;
    },
    stop(id) {
      power.stopped.push(id);
    },
    isStarted: () => true,
  };
  const bridge = new CallBridge({ window: () => win, session: () => session, show: () => {}, texts: () => TEXTS, icon: 'icon.png', iconFor, quiet, throttle: true, Notification: FakeNotification, powerSaveBlocker });
  return { bridge, win, sent, ui, notes, power };
}

test('Ton und Bild vom Handy gehen als Bytes an die Oberfläche, nicht als Ereignis', () => {
  const { bridge, ui } = setup();
  assert.equal(bridge.onEvent({ t: 'event', e: 'ca', k: 'ab', d: Buffer.from([0, 1, 2]).toString('base64') }), true);
  assert.equal(bridge.onEvent({ t: 'event', e: 'cv', k: 'ab', d: Buffer.from([9]).toString('base64') }), true);
  assert.deepEqual(ui.map(([channel, kind, key, data]) => [channel, kind, key, [...data]]), [
    ['call-media', 'a', 'ab', [0, 1, 2]],
    ['call-media', 'v', 'ab', [9]],
  ]);
  assert.equal(bridge.onEvent({ t: 'event', e: 'chats', chats: [] }), false);
  assert.equal(bridge.onEvent({ t: 'event', e: 'callKeyframe' }), false);
});

test('Ton und Bild aus der Oberfläche gehen als ca/cv ans Handy; volle Leitung verwirft Bilder', () => {
  const { bridge, sent, ui } = setup();
  bridge.sendAudio(Uint8Array.from({ length: 165 }, (_, i) => i));
  bridge.sendAudio(new Uint8Array(2));
  bridge.sendVideo([Uint8Array.of(1, 2), Uint8Array.of(3)]);
  bridge.sendVideo([]);
  bridge.sendVideo(['kein Byte-Feld']);
  assert.equal(sent.length, 2);
  assert.equal(sent[0].t, 'ca');
  assert.equal(Buffer.from(sent[0].d, 'base64').length, 165);
  assert.deepEqual(sent[1], { t: 'cv', f: [Buffer.from([1, 2]).toString('base64'), Buffer.from([3]).toString('base64')] });
  assert.equal(ui.length, 0);

  const full = setup({ backlog: VIDEO_BACKLOG + 1 });
  full.bridge.sendVideo([Uint8Array.of(1)]);
  assert.equal(full.sent.length, 0);
  assert.deepEqual(full.ui, [['event', { t: 'event', e: 'callVideoDrop' }]]);
});

test('Eingehender Anruf bei verstecktem Fenster: zeigen ohne Fokus, blinken, Benachrichtigung', () => {
  const { bridge, win, notes, power } = setup({ visible: false, focused: false });
  const call = { id: 'c1', phase: 'incoming', name: 'Ben', video: false, group: false, here: false };
  bridge.onEvent({ t: 'event', e: 'call', call });
  assert.equal(win.shownInactive, 1);
  assert.deepEqual(win.flashes, [true]);
  assert.equal(notes.length, 1);
  assert.equal(notes[0].options.title, 'Ben');
  assert.equal(notes[0].options.body, 'Eingehender Sprachanruf');
  assert.deepEqual(win.webContents.throttling, [false], 'während des Anrufs keine Drosselung');
  // Gleicher Anruf noch einmal gemeldet: nicht erneut.
  bridge.onEvent({ t: 'event', e: 'call', call: { ...call } });
  assert.equal(notes.length, 1);
  // Angenommen (hier, Video): Blinken und Benachrichtigung weg, Bildschirm bleibt an.
  bridge.onEvent({ t: 'event', e: 'call', call: { ...call, phase: 'connected', here: true, video: true } });
  assert.deepEqual(win.flashes, [true, false]);
  assert.equal(notes[0].closed, true);
  assert.deepEqual(power.started, ['prevent-display-sleep']);
  bridge.onEvent({ t: 'event', e: 'call', call: { ...call, phase: 'ended' } });
  assert.deepEqual(win.webContents.throttling, [false, true]);
  assert.deepEqual(power.stopped, [1]);
});

test('Gruppenanruf: Benachrichtigung mit Anrufer; sichtbares Fenster mit Fokus bleibt ruhig', () => {
  const group = setup({ visible: true, focused: false });
  group.bridge.onEvent({ t: 'event', e: 'call', call: { id: 'g', phase: 'incoming', name: 'Schweden', group: true, caller: 'Tom' } });
  assert.equal(group.notes[0].options.body, 'Gruppenanruf von Tom');
  assert.equal(group.win.shownInactive, 0);
  assert.deepEqual(group.win.flashes, [true]);

  const focused = setup({ visible: true, focused: true });
  focused.bridge.onEvent({ t: 'event', e: 'call', call: { id: 'c', phase: 'incoming', name: 'Ben' } });
  assert.equal(focused.notes.length, 0);
  assert.deepEqual(focused.win.flashes, []);

  const video = setup({ visible: true, focused: false });
  video.bridge.onEvent({ t: 'event', e: 'call', call: { id: 'gv', phase: 'incoming', name: 'Schweden', group: true, video: true, caller: 'Tom' } });
  assert.equal(video.notes[0].options.body, 'Gruppen-Videoanruf von Tom');
  const anonymous = setup({ visible: true, focused: false });
  anonymous.bridge.onEvent({ t: 'event', e: 'call', call: { id: 'gv', phase: 'incoming', name: 'Schweden', group: true, video: true, caller: null } });
  assert.equal(anonymous.notes[0].options.body, 'Eingehender Gruppen-Videoanruf');
});

/** Bild wie nativeImage: leer oder mit JPEG/PNG. */
const image = (empty) => ({ isEmpty: () => empty, toJPEG: () => Buffer.from('jpg'), toDataURL: () => 'data:image/png;base64,cG5n' });

function picker(sources, { ask = true, wayland = false } = {}) {
  const asked = [];
  const p = new ScreenPicker({
    getSources: async () => {
      if (sources instanceof Error) throw sources;
      return sources;
    },
    ownSource: () => 'window:7:0',
    ask: (request) => {
      asked.push(request);
      return ask;
    },
    wayland,
  });
  const run = (request = { videoRequested: true, securityOrigin: 'file:///', frame: { url: 'file:///app/index.html' } }) =>
    new Promise((resolve) => {
      p.handle(request, resolve);
    });
  return { p, asked, run };
}

test('Bildschirm teilen: eine Quelle (Wayland: Auswahl des Systems) gilt direkt, fremde Seiten bekommen nichts', async () => {
  const { asked, run } = picker([{ id: 'screen:42:0', name: 'Bildschirm', thumbnail: image(true) }]);
  assert.deepEqual(await run(), { video: { id: 'screen:42:0', name: 'Bildschirm' } });
  assert.deepEqual(await run({ videoRequested: true, securityOrigin: 'https://example.org', frame: { url: 'https://example.org/' } }), {});
  assert.deepEqual(await run({ videoRequested: false, securityOrigin: 'file:///', frame: null }), {});
  assert.equal(asked.length, 0);
  // Abgebrochen (keine Quelle) bzw. desktopCapturer gescheitert: nichts.
  assert.deepEqual(await picker([]).run(), {});
  assert.deepEqual(await picker(new Error('kaputt')).run(), {});
});

test('Bildschirm teilen: mehrere Quellen – Auswahl in der Oberfläche, eigenes Fenster nicht dabei', async () => {
  const sources = [
    { id: 'screen:1:0', name: 'Bildschirm 1', thumbnail: image(false), appIcon: null },
    { id: 'window:7:0', name: 'MeshUp', thumbnail: image(false), appIcon: image(false) },
    { id: 'window:9:0', name: 'Folien', thumbnail: image(true), appIcon: image(false) },
  ];
  const { p, asked, run } = picker(sources);
  const pending = run();
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(asked.length, 1);
  assert.deepEqual(asked[0].sources, [
    { id: 'screen:1:0', name: 'Bildschirm 1', screen: true, thumbnail: `data:image/jpeg;base64,${Buffer.from('jpg').toString('base64')}`, icon: null },
    { id: 'window:9:0', name: 'Folien', screen: false, thumbnail: null, icon: 'data:image/png;base64,cG5n' },
  ]);
  p.answer(asked[0].id, 'window:9:0');
  assert.deepEqual(await pending, { video: { id: 'window:9:0', name: 'Folien' } });

  // Abbrechen, unbekannte Kennung, neu geladenes Fenster: nichts.
  const cancelled = run();
  await new Promise((resolve) => setImmediate(resolve));
  p.answer(asked[1].id, null);
  assert.deepEqual(await cancelled, {});
  const unknown = run();
  await new Promise((resolve) => setImmediate(resolve));
  p.answer(asked[2].id, 'window:7:0');
  assert.deepEqual(await unknown, {});
  const reloaded = run();
  await new Promise((resolve) => setImmediate(resolve));
  p.cancelAll();
  assert.deepEqual(await reloaded, {});
  p.answer(asked[3].id, 'screen:1:0');
  assert.equal(p.pending.size, 0);

  // Kein Fenster, das fragen könnte.
  assert.deepEqual(await picker(sources, { ask: false }).run(), {});
});

test('Wayland erkannt wie in WebRTC: Sitzung „wayland“ und WAYLAND_DISPLAY, nur unter Linux', () => {
  assert.equal(isWayland({ XDG_SESSION_TYPE: 'wayland', WAYLAND_DISPLAY: 'wayland-0' }, 'linux'), true);
  assert.equal(isWayland({ XDG_SESSION_TYPE: 'wayland' }, 'linux'), false);
  assert.equal(isWayland({ XDG_SESSION_TYPE: 'x11', WAYLAND_DISPLAY: 'wayland-0' }, 'linux'), false);
  assert.equal(isWayland({ WAYLAND_DISPLAY: 'wayland-0' }, 'linux'), false);
  assert.equal(isWayland({ XDG_SESSION_TYPE: 'wayland', WAYLAND_DISPLAY: 'wayland-0' }, 'win32'), false);
});

test('Bildschirm teilen: Entscheidung – Wayland nimmt die Wahl des Systems, sonst eigene Auswahl ab zwei', () => {
  const screen = { id: 'screen:61:0', name: 'Bildschirm' };
  const window = { id: 'window:61:0', name: 'Folien' };
  const own = { id: 'window:7:0', name: 'MeshUp' };
  // Wayland: Electron liefert nach dem Portal Bildschirm und Fenster – trotzdem keine zweite Auswahl.
  assert.deepEqual(screenChoice([screen, window], null, true), { source: screen });
  assert.deepEqual(screenChoice([window], null, true), { source: window });
  assert.deepEqual(screenChoice([], null, true), { source: null });
  // X11/Windows: eigene Auswahl ohne das eigene Fenster, eine Quelle gilt direkt.
  assert.deepEqual(screenChoice([screen, own, window], own.id, false), { ask: [screen, window] });
  assert.deepEqual(screenChoice([screen, own], own.id, false), { source: screen });
  assert.deepEqual(screenChoice([own], own.id, false), { source: null });
});

test('Bildschirm teilen unter Wayland: zwei Quellen nach dem Portal – direkt geteilt, nie gefragt', async () => {
  const sources = [
    { id: 'window:61:0', name: 'Folien', thumbnail: image(true) },
    { id: 'screen:61:0', name: 'Bildschirm', thumbnail: image(true) },
  ];
  const { asked, run } = picker(sources, { wayland: true });
  assert.deepEqual(await run(), { video: { id: 'window:61:0', name: 'Folien' } });
  assert.equal(asked.length, 0);
  // Im Portal abgebrochen: nichts; fremde Seiten bekommen auch hier nichts.
  assert.deepEqual(await picker([], { wayland: true }).run(), {});
  assert.deepEqual(await picker(sources, { wayland: true }).run({ videoRequested: true, securityOrigin: 'https://example.org', frame: { url: 'https://example.org/' } }), {});
  // Unter X11 dieselben Quellen: eigene Auswahl.
  const x11 = picker(sources);
  const pending = x11.run();
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(x11.asked.length, 1);
  x11.p.answer(x11.asked[0].id, 'screen:61:0');
  assert.deepEqual(await pending, { video: { id: 'screen:61:0', name: 'Bildschirm' } });
});

test('Letzter Stand für ein neues Fenster, Dauer weitergezählt; beendet = keiner', async () => {
  const { bridge } = setup();
  assert.equal(bridge.snapshot(), null);
  bridge.onEvent({ t: 'event', e: 'call', call: { id: 'c', phase: 'incoming', name: 'Ben', elapsed: null } });
  assert.equal(bridge.snapshot().phase, 'incoming');
  bridge.onEvent({ t: 'event', e: 'call', call: { id: 'c', phase: 'connected', name: 'Ben', elapsed: 5000 } });
  await new Promise((resolve) => setTimeout(resolve, 30));
  assert.ok(bridge.snapshot().elapsed >= 5025);
  bridge.onEvent({ t: 'event', e: 'call', call: { id: 'c', phase: 'ended', name: 'Ben', elapsed: 5000 } });
  assert.equal(bridge.snapshot(), null);
});

test('Testlauf (quiet): weder Fenster noch Benachrichtigung', () => {
  const { bridge, win, notes } = setup({ visible: false, focused: false, quiet: true });
  bridge.onEvent({ t: 'event', e: 'call', call: { id: 'c', phase: 'incoming', name: 'Ben' } });
  assert.equal(win.shownInactive, 0);
  assert.deepEqual(win.flashes, []);
  assert.equal(notes.length, 0);
  bridge.reset();
  assert.deepEqual(win.webContents.throttling, [false, true]);
});

test('Eingehender Anruf: Benachrichtigung mit dem Profilbild – nicht mehr, wenn er inzwischen angenommen ist', async () => {
  const asked = [];
  let release;
  const iconFor = (id) => {
    asked.push(id);
    return new Promise((resolve) => {
      release = () => resolve(id ? `rund:${id}` : 'icon.png');
    });
  };
  const { bridge, notes } = setup({ visible: false, focused: false, iconFor });
  const call = { id: 'c7', phase: 'incoming', name: 'Mia', avatar: 'mia.jpg', video: true, group: false, here: false };
  bridge.onEvent({ t: 'event', e: 'call', call });
  assert.equal(notes.length, 0, 'wartet kurz aufs Bild');
  release();
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(asked, ['mia.jpg']);
  assert.equal(notes.length, 1);
  assert.equal(notes[0].options.icon, 'rund:mia.jpg');
  assert.equal(notes[0].options.title, 'Mia');

  // Ein zweiter Anruf wird angenommen, bevor das Bild da ist: keine verspätete Klingel-Benachrichtigung.
  bridge.onEvent({ t: 'event', e: 'call', call: { ...call, phase: 'ended' } });
  bridge.onEvent({ t: 'event', e: 'call', call: { ...call, id: 'c8', avatar: null } });
  bridge.onEvent({ t: 'event', e: 'call', call: { ...call, id: 'c8', avatar: null, phase: 'connected' } });
  release();
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(asked, ['mia.jpg', null]);
  assert.equal(notes.length, 1);
});
