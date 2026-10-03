'use strict';

// Notrufe am Computer: Regeln der Anzeige (renderer/sos.js) und der Alarm im Hauptprozess (main/sos.js).
const test = require('node:test');
const assert = require('node:assert/strict');
const S = require('../src/renderer/sos');
const { SosBridge } = require('../src/main/sos');

/** Wie MeshI18n.t: Schlüssel und Werte zum Nachprüfen, Mehrzahl über count. */
const t = (key, params = {}) => [key, ...Object.entries(params).map(([k, v]) => `${k}=${v}`)].join('|');

const NOW = 1_800_000_000_000;
const alert = (over = {}) => ({
  id: 'a1'.repeat(16),
  name: 'Anna',
  text: 'Bein gebrochen',
  lat: 47.376887,
  lon: 8.541694,
  accuracy: 12,
  receivedAt: NOW - 3 * 60_000,
  locatedAt: NOW - 30_000,
  endedAt: 0,
  direct: false,
  nearby: true,
  hops: 2,
  response: 0,
  ...over,
});

test('Ansicht: Texte, Herkunft, Karte', () => {
  const v = S.view(alert(), NOW, t);
  assert.equal(v.title, 'sos_from|name=Anna');
  assert.equal(v.text, 'Bein gebrochen');
  assert.ok(v.quoted);
  assert.equal(v.source, 'sos_source_hops|count=2');
  assert.equal(v.when, 'sos_since|ago=sos_ago_minutes|count=3');
  assert.equal(v.located, 'sos_located|ago=sos_ago_now');
  assert.equal(v.map, 'https://www.openstreetmap.org/?mlat=47.37689&mlon=8.54169#map=16/47.37689/8.54169');
  assert.equal(v.ended, false);

  assert.equal(S.view(alert({ direct: true }), NOW, t).source, 'sos_source_contact');
  assert.equal(S.view(alert({ hops: 0 }), NOW, t).source, 'sos_source_nearby');
  const bare = S.view(alert({ text: null, lat: null, lon: null }), NOW, t);
  assert.equal(bare.text, 'sos_needs_help');
  assert.equal(bare.quoted, false);
  assert.equal(bare.map, null);
  assert.equal(bare.located, 'sos_no_location');
  assert.equal(S.view(alert({ endedAt: NOW }), NOW, t).when, 'sos_ended');
});

test('Zeitangaben', () => {
  assert.equal(S.ago(-5, t), 'sos_ago_now');
  assert.equal(S.ago(59_000, t), 'sos_ago_now');
  assert.equal(S.ago(60_000, t), 'sos_ago_minutes|count=1');
  assert.equal(S.ago(119 * 60_000, t), 'sos_ago_hours|count=1');
});

test('laufend und ungesehen', () => {
  const list = [alert(), alert({ id: 'b2'.repeat(16), endedAt: NOW }), null, { id: 7 }];
  assert.deepEqual(S.running(list).map((a) => a.id), ['a1'.repeat(16)]);
  assert.deepEqual(S.unseen(list, new Set(['a1'.repeat(16)])), []);
  assert.deepEqual(S.running(undefined), []);
});

function fakes({ visible = false } = {}) {
  const notes = [];
  class Notification {
    static isSupported() {
      return true;
    }
    constructor(options) {
      this.options = options;
      this.handlers = {};
      notes.push(this);
    }
    on(name, fn) {
      this.handlers[name] = fn;
    }
    show() {
      this.shown = true;
    }
  }
  const win = {
    visible,
    flashes: [],
    shownInactive: 0,
    isDestroyed: () => false,
    isVisible() {
      return this.visible;
    },
    isMinimized: () => false,
    showInactive() {
      this.shownInactive++;
      this.visible = true;
    },
    flashFrame(on) {
      this.flashes.push(on);
    },
  };
  let shows = 0;
  const texts = { SOS_TITLE: '🆘 Notruf von {name}', SOS_BODY: 'Braucht Hilfe' };
  return { notes, win, Notification, texts, shows: () => shows, show: () => shows++ };
}

test('Hauptprozess: neuer Notruf alarmiert einmal, auch bei verstecktem Fenster', () => {
  const f = fakes();
  const bridge = new SosBridge({ window: () => f.win, show: f.show, texts: () => f.texts, icon: 'x.png', quiet: false, Notification: f.Notification });
  const fresh = bridge.onEvent({ t: 'event', e: 'sos', alerts: [alert()] });
  assert.equal(fresh.length, 1);
  assert.equal(f.notes.length, 1);
  assert.equal(f.notes[0].options.title, '🆘 Notruf von Anna');
  assert.equal(f.notes[0].options.body, 'Bein gebrochen');
  assert.equal(f.notes[0].options.urgency, 'critical');
  assert.ok(f.notes[0].shown);
  assert.equal(f.win.shownInactive, 1);
  assert.deepEqual(f.win.flashes, [true]);
  f.notes[0].handlers.click();
  assert.equal(f.shows(), 1);

  // Dasselbe noch einmal (Update, neue Verbindung): kein zweiter Alarm.
  assert.equal(bridge.onEvent({ e: 'sos', alerts: [alert({ locatedAt: NOW })] }).length, 0);
  assert.equal(f.notes.length, 1);
  // Beendet gemeldet: kein Alarm, auch nicht für einen unbekannten.
  assert.equal(bridge.onEvent({ e: 'sos', alerts: [alert({ id: 'c3'.repeat(16), endedAt: NOW })] }).length, 0);
  assert.equal(f.notes.length, 1);
  // Ein zweiter Notruf ohne Text.
  bridge.onEvent({ e: 'sos', alerts: [alert(), alert({ id: 'd4'.repeat(16), name: 'Ben', text: null })] });
  assert.equal(f.notes.length, 2);
  assert.equal(f.notes[1].options.body, 'Braucht Hilfe');
  // Andere Ereignisse und Unsinn stören nicht.
  assert.deepEqual(bridge.onEvent({ e: 'chats', chats: [] }), []);
  assert.deepEqual(bridge.onEvent({ e: 'sos', alerts: 'kaputt' }), []);
});

test('Hauptprozess: im Testlauf (quiet) weder Fenster noch Benachrichtigung', () => {
  const f = fakes({ visible: true });
  const bridge = new SosBridge({ window: () => f.win, show: f.show, texts: () => f.texts, icon: 'x.png', quiet: true, Notification: f.Notification });
  assert.equal(bridge.onEvent({ e: 'sos', alerts: [alert()] }).length, 1);
  assert.equal(f.notes.length, 0);
  assert.equal(f.win.flashes.length, 0);
});

test('Hauptprozess: Notruf-Benachrichtigung mit dem Profilbild des Kontakts', async () => {
  const f = fakes();
  const asked = [];
  const iconFor = async (id) => (asked.push(id), id ? `rund:${id}` : 'x.png');
  const bridge = new SosBridge({ window: () => f.win, show: f.show, texts: () => f.texts, icon: 'x.png', iconFor, quiet: false, Notification: f.Notification });
  bridge.onEvent({ e: 'sos', alerts: [alert({ avatarId: 'anna.jpg' }), alert({ id: 'e5'.repeat(16), name: 'Fremd', avatarId: null })] });
  // Fenster und Blinken sofort, die Benachrichtigung, sobald das Bild da ist.
  assert.equal(f.win.shownInactive, 1);
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(asked, ['anna.jpg', null]);
  assert.deepEqual(
    f.notes.map((n) => n.options.icon),
    ['rund:anna.jpg', 'x.png'],
  );
  assert.equal(f.notes[0].options.title, '🆘 Notruf von Anna');
});
