'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { eventDates, webUrl, birthdayText } = require('../src/renderer/cards');

test('Karten: ganztägige Termine nach Datum (lokal, Ende ausschließlich), sonst nach Zeitpunkt', () => {
  const allDay = eventDates({ allDay: true, startDate: '2026-12-24', endDate: '2026-12-27', start: 0, end: 0 });
  assert.equal(allDay.start.getFullYear(), 2026);
  assert.equal(allDay.start.getMonth(), 11);
  assert.equal(allDay.start.getDate(), 24);
  assert.equal(allDay.end.getDate(), 27);
  assert.equal(allDay.start.getHours(), 0, 'Mitternacht der eigenen Zone – kein Versatz durch UTC');
  const timed = eventDates({ allDay: false, start: Date.parse('2026-10-06T12:00:00Z'), end: Date.parse('2026-10-06T13:00:00Z') });
  assert.equal(timed.end - timed.start, 3600000);
  // Ohne Ende: Beginn.
  const open = eventDates({ allDay: false, start: 5 });
  assert.equal(open.end.getTime(), 5);
});

test('Karten: Webadressen nur http(s), ohne Schema mit https://, Port ist kein Schema', () => {
  assert.equal(webUrl('https://example.com/a'), 'https://example.com/a');
  assert.equal(webUrl('example.com'), 'https://example.com');
  assert.equal(webUrl('example.com:8080/x'), 'https://example.com:8080/x');
  assert.equal(webUrl('javascript:alert(1)'), null);
  assert.equal(webUrl('file:///etc/passwd'), null);
});

test('Karten: Geburtstag als Datum wie in der App, ohne Jahr nur Tag und Monat', () => {
  assert.equal(birthdayText('1985-04-12', 'de-DE'), '12. April 1985');
  assert.equal(birthdayText('--02-29', 'de-DE'), '29. Februar');
  assert.equal(birthdayText('1985-04-12', 'en-US'), 'April 12, 1985');
  // Unbekanntes Format bleibt, wie es kam.
  assert.equal(birthdayText('irgendwann', 'de-DE'), 'irgendwann');
});
