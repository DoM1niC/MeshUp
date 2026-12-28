'use strict';

// KI-Assistent, Sprachnachrichten als Text, Vorlesen und eigene Abwesenheit am Computer (Stufe 69): assistantstate.js und die Antworten
// des Handy-Simulators. Die Seite des Handys prüft DesktopLevel69Test.kt, die Oberfläche tools/assistant-e2e.js.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const A = require('../src/renderer/assistantstate.js');
const { demoHandler } = require('../tools/phone-sim');

const source = (f) => fs.readFileSync(path.join(__dirname, '..', 'src', 'renderer', f), 'utf8');
const ask = async (h, req) => h(req);

test('Ohne Stand oder ohne eingetragenen Server ist alles aus', () => {
  const none = A.read(null);
  assert.deepEqual([none.known, none.complete, none.enabled, none.transcribe, none.speak], [false, false, false, false, false]);
  const open = A.read({ complete: false, enabled: true, transcribe: true, speak: true });
  assert.deepEqual([open.known, open.enabled, open.transcribe, open.speak], [true, false, false, false]);
  const on = A.read({ complete: true, enabled: true, transcribe: true, speak: true, effort: 'xhigh', voice: 'emma', problem: '' });
  assert.deepEqual([on.enabled, on.transcribe, on.speak, on.effort, on.voice, on.problem], [true, true, true, 'xhigh', 'emma', null]);
  assert.equal(A.read({ effort: 'riesig' }).effort, 'auto', 'unbekannte Stufe eines neueren Handys');
  assert.equal(A.read({ primary: false }).primary, false);
});

test('Modus je Chat: „auf jede Nachricht“ nur in Einzelchats', () => {
  assert.equal(A.modeOf({ assistant: 'every' }), 'every');
  for (const c of [null, {}, { assistant: null }, { assistant: 'alle' }]) assert.equal(A.modeOf(c), null);
  assert.deepEqual(A.modesFor({}), ['off', 'called', 'every']);
  assert.deepEqual(A.modesFor({ network: 'whatsapp', netKind: 'dm' }), ['off', 'called', 'every']);
  for (const c of [{ group: true }, { broadcast: true }, { network: 'whatsapp', netKind: 'group', group: true }, { network: 'whatsapp' }]) assert.deepEqual(A.modesFor(c), ['off', 'called'], JSON.stringify(c));
});

test('Vorlesen und Umwandeln nur, wo es die App auch anbietet', () => {
  assert.ok(A.speakable({ kind: 0, text: 'Hallo' }));
  assert.ok(A.speakable({ kind: 1, text: 'Bildunterschrift' }));
  for (const m of [null, { kind: 0, text: '  ' }, { kind: 0, text: 'x', deleted: true }, { kind: 1, text: 'x', viewOnce: {} }, { kind: 7, text: 'Umfrage?' }, { kind: 2, system: true, text: 'x' }]) assert.ok(!A.speakable(m), JSON.stringify(m));
  assert.ok(A.transcribable({ kind: 3, voice: { ms: 1, ready: true } }));
  assert.ok(A.transcribable({ kind: 3, voice: { ms: 1 } }), 'ältere Angabe ohne ready');
  for (const m of [{ kind: 3, voice: { ready: false } }, { kind: 3, voice: {}, viewOnce: {} }, { kind: 3, voice: {}, deleted: true }, { kind: 3 }, { kind: 0, voice: {} }]) assert.ok(!A.transcribable(m), JSON.stringify(m));
});

test('Umgewandelte Texte: der eigene Stand vor dem der Nachricht, begrenzt, laufende bleiben', () => {
  const t = new A.Transcripts(3);
  assert.equal(t.of({ id: 'a', voice: {} }), null);
  assert.deepEqual(t.of({ id: 'a', voice: { transcript: 'vom Handy' } }), { state: 'done', text: 'vom Handy' });
  t.set('läuft', { state: 'running' });
  for (const id of ['1', '2', '3', '4']) t.set(id, { state: 'done', text: id });
  assert.deepEqual([...t.map.keys()], ['läuft', '3', '4']);
  assert.equal(t.of({ id: '1', voice: { transcript: 'eins' } }).text, 'eins', 'vergessen heißt: wieder vom Handy');
  t.set('4', null);
  assert.equal(t.of({ id: '4', voice: {} }), null);
  // Lauter laufende: nichts geht verloren, auch wenn es mehr werden als vorgesehen.
  for (const id of ['b', 'c', 'd', 'e']) t.set(id, { state: 'running' });
  assert.equal([...t.map.values()].filter((e) => e.state === 'running').length, 5);
});

test('Abwesenheit: Zeitraum prüfen, ohne Beginn ab sofort', () => {
  const now = 1_000_000;
  assert.deepEqual(A.checkAway({ from: null, until: 2_000_000, text: ' Im\nUrlaub ' }, now), { problem: null, away: { from: now, until: 2_000_000, text: 'Im Urlaub' } });
  assert.equal(A.checkAway({ from: null, until: null }, now).problem, 'missing');
  assert.equal(A.checkAway({ from: 3_000_000, until: 2_000_000 }, now).problem, 'before');
  assert.equal(A.checkAway({ from: 5, until: 6 }, now).problem, 'past');
  assert.equal(A.checkAway({ from: now, until: now + A.MAX_AWAY_MS + 1 }, now).problem, 'long');
  assert.equal(A.checkAway({ from: null, until: 2_000_000, text: 'x'.repeat(500) }, now).away.text.length, A.MAX_AWAY_TEXT);
  assert.deepEqual(A.readAway({ from: 5, until: 2_000_000 }, now), { from: 5, until: 2_000_000, text: '' });
  for (const r of [null, {}, { from: 5, until: now }, { from: 'x', until: 'y' }]) assert.equal(A.readAway(r, now), null);
});

test('Grenzen wie in der App', () => {
  const app = path.join(__dirname, '..', '..', 'app', 'src', 'main', 'java', 'eu', 'threedns', 'meshup');
  // Im Container liegt nicht die ganze App.
  if (!fs.existsSync(path.join(app, 'data', 'Away.kt'))) return;
  assert.match(fs.readFileSync(path.join(app, 'data', 'Away.kt'), 'utf8'), new RegExp(`MAX_TEXT = ${A.MAX_AWAY_TEXT}\\b`));
  assert.match(fs.readFileSync(path.join(app, 'integrations', 'AssistantRules.kt'), 'utf8').replaceAll('_', ''), new RegExp(`INSTRUCTIONS = ${A.MAX_INSTRUCTIONS}\\b`.replaceAll('_', '')));
});

test('Jeder Text der Seite steht in beiden Sprachen', () => {
  const used = new Set([...source('assistant.js').matchAll(/\bt\('([a-z_]+)'/g)].map((m) => m[1]));
  for (const m of A.MODES) used.add(`assistant_mode_${m}`);
  for (const e of A.EFFORTS) used.add(`assistant_effort_${e}`);
  for (const p of ['before', 'past', 'long']) used.add(`away_${p}`);
  const i18n = source('i18n.js');
  for (const key of used) assert.equal(i18n.match(new RegExp(`^    ${key}:`, 'gm'))?.length, 2, key);
});

test('Simulator: Einstellungen, Modus je Chat und Listen', async () => {
  const events = [];
  const h = demoHandler(null, null, null, (m) => events.push(m));
  assert.ok(!('assistant' in (await ask(h, { t: 'chats' })).chats[0]), 'ausgeschaltet nennt kein Chat einen Modus');
  assert.equal((await ask(h, { t: 'assistantSet', enabled: true })).enabled, true);
  assert.equal(events.find((e) => e.e === 'assistant').enabled, true);
  const { chats } = await ask(h, { t: 'chats' });
  assert.equal(chats.find((c) => c.id === 'g1').assistant, 'off');
  await assert.rejects(ask(h, { t: 'assistantMode', chat: 'g1', mode: 'every' }), { code: 'NOT_ALLOWED' });
  assert.deepEqual(await ask(h, { t: 'assistantMode', chat: 'aa11', mode: 'every' }), { mode: 'every' });
  assert.equal(events.at(-1).chats.find((c) => c.id === 'aa11').assistant, 'every');
  assert.deepEqual((await ask(h, { t: 'assistantLists', list: 'voices' })).names, ['emma', 'jonas']);
  h.assistant.fail = 'Server nicht erreichbar';
  await assert.rejects(ask(h, { t: 'assistantLists', list: 'models' }), { code: 'TOOL_FAILED' });
});

test('Simulator: umwandeln, vorlesen, Abwesenheit', async () => {
  const h = demoHandler();
  await assert.rejects(ask(h, { t: 'transcribe', message: 'a4', start: true }), { code: 'ASSISTANT_OFF' });
  await ask(h, { t: 'assistantSet', transcribe: true, speak: true });
  h.assistant.texts.set('a4', 'Bin gleich da');
  assert.deepEqual(await ask(h, { t: 'transcribe', message: 'a4' }), { state: 'none' });
  assert.deepEqual(await ask(h, { t: 'transcribe', message: 'a4', start: true }), { state: 'running' });
  assert.deepEqual(await ask(h, { t: 'transcribe', message: 'a4' }), { state: 'done', text: 'Bin gleich da' });

  assert.deepEqual(await ask(h, { t: 'speak', message: 'a2', part: 0 }), { parts: 2, ready: false });
  const sound = await ask(h, { t: 'speak', message: 'a2', part: 0 });
  assert.equal(Buffer.from(sound.data, 'base64').toString('latin1', 0, 4), 'RIFF');

  assert.deepEqual(await ask(h, { t: 'away' }), {});
  const until = Date.now() + 3600_000;
  assert.equal((await ask(h, { t: 'awaySet', until, text: 'Urlaub' })).until, until);
  await assert.rejects(ask(h, { t: 'awaySet', until: 5 }), { code: 'BAD_REQUEST' });
  assert.equal((await ask(h, { t: 'away' })).text, 'Urlaub');
  assert.deepEqual(await ask(h, { t: 'awaySet' }), {});
});
