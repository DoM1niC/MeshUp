'use strict';

// Anrufe im Hauptprozess (src/main/call.js) mit nachgebautem Fenster, Sitzung und Benachrichtigung.
const test = require('node:test');
const assert = require('node:assert/strict');
const { CallBridge, VIDEO_BACKLOG } = require('../src/main/call');

const TEXTS = { CALL_VOICE: 'Eingehender Sprachanruf', CALL_VIDEO: 'Eingehender Videoanruf', CALL_GROUP: 'Eingehender Gruppenanruf', CALL_GROUP_FROM: 'Gruppenanruf von {name}' };

function setup({ backlog = 0, visible = true, focused = true, quiet = false } = {}) {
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
  const session = { socket: { writableLength: backlog }, trySend: (m) => sent.push(m) };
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
  const bridge = new CallBridge({ window: () => win, session: () => session, show: () => {}, texts: () => TEXTS, icon: 'icon.png', quiet, throttle: true, Notification: FakeNotification, powerSaveBlocker });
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
