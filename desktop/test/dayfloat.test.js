'use strict';

// Schwebendes Datum beim Scrollen – dieselbe Regel wie FloatingDate.kt in der App (Liste 600 px, Streifen 40 px).
const test = require('node:test');
const assert = require('node:assert/strict');
const D = require('../src/renderer/dayfloat');

const DAY1 = 1758700000000;
const DAY2 = DAY1 + 86400000;
const BAND = 40;

/** Einträge von oben nach unten untereinander, der oberste bei top (Scrollstand). */
function column(top, ...items) {
  let y = top;
  return items.map((it) => {
    const out = { ...it, top: y };
    y += it.height;
    return out;
  });
}
const msg = (time, height = 100) => ({ height, time, separator: false });
const sep = (time, height = 30) => ({ height, time, separator: true });
const other = (height) => ({ height, time: null, separator: false });

test('Die oberste sichtbare Nachricht gibt den Tag vor – auch oben angeschnitten', () => {
  const items = column(-150, msg(DAY1 + 1), msg(DAY1 + 2), sep(DAY2), msg(DAY2), msg(DAY2), msg(DAY2), msg(DAY2));
  // Die erste liegt ganz über dem Rand, die zweite ragt 50 px herein.
  assert.equal(D.pick(items, 600, BAND), DAY1 + 2);
});

test('Weicht dem Trenner, solange er in den Streifen unter dem oberen Rand reicht', () => {
  // Oberkante des Trenners 20 px unter dem Rand: Die Pille läge halb über ihm.
  assert.equal(D.pick(column(-80, msg(DAY1), sep(DAY2), msg(DAY2, 600)), 600, BAND), null);
  // 30 px tiefer: wieder die Pille mit dem Tag darüber.
  assert.equal(D.pick(column(-50, msg(DAY1), sep(DAY2), msg(DAY2, 600)), 600, BAND), DAY1);
});

test('Keine Pille, wenn der Trenner des Tages oben steht – oder am Anfang des Chats darunter', () => {
  assert.equal(D.pick(column(-10, sep(DAY2), msg(DAY2), msg(DAY2), msg(DAY2), msg(DAY2), msg(DAY2), msg(DAY2)), 600, BAND), null);
  // „Ältere Nachrichten werden geladen …“ (ohne Tag) oben, der Trenner darunter 60 px tiefer.
  assert.equal(D.pick(column(0, other(60), sep(DAY1), msg(DAY1, 600)), 600, BAND), null);
});

test('Einträge ohne Tag oben zählen nicht, und ohne Sichtbares gibt es nichts', () => {
  assert.equal(D.pick(column(-20, other(50), msg(DAY2, 600)), 600, BAND), DAY2);
  assert.equal(D.pick([], 600, BAND), null);
  // Alles unter dem Rand der Liste.
  assert.equal(D.pick(column(700, msg(DAY1)), 600, BAND), null);
});

test('Ausblenden nach gut einer Sekunde', () => {
  assert.ok(D.LINGER_MS >= 1000 && D.LINGER_MS <= 1500);
});
