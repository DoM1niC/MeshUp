'use strict';

// Threads wie bei Element (Matrix m.thread) am Computer, Stufe 36: Funktionsstufe (phonecompat.js), Fähigkeit der Netz-Chats
// (netcaps.js), die Regeln ohne Oberfläche (threads.js) und dass Oberfläche, Texte und Sendewege dazu passen.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const C = require('../src/renderer/phonecompat');
const N = require('../src/renderer/netcaps');
const T = require('../src/renderer/threads');
const M = require('../src/renderer/stickermask');

const SRC = path.join(__dirname, '../src');
const read = (f) => fs.readFileSync(path.join(SRC, f), 'utf8');

test('Stufe 36: Threads – „thread“, „threadClose“, „threadMore“, „threads“; ältere Handys ohne', () => {
  assert.ok(C.API_LEVEL >= 36);
  for (const t of ['thread', 'threadClose', 'threadMore', 'threads']) assert.equal(C.requiredLevel(t), 36, t);
  assert.equal(C.FEATURE_LEVEL.threads, 36);
  assert.ok(!C.supports(35, 'threads'), 'ältere Handys: keine Thread-Aktionen');
  assert.ok(C.supports(36, 'threads'));
  // Gesendet wird über die bisherigen Anfragen (nur das Feld thread kommt dazu), gelesen über „read“ mit root.
  for (const t of ['send', 'schedule', 'read']) assert.equal(C.requiredLevel(t), 1, t);
  for (const t of ['sendMedia', 'sendVoice', 'poll']) assert.equal(C.requiredLevel(t), 2, t);
  assert.equal(C.requiredLevel('scheduleMedia'), 30);
  assert.equal(C.requiredLevel('stickerSend'), 35);
});

test('netcaps: Threads in MeshUp-Chats ja, Broadcast-Listen und Status nein, Netz-Chats nur mit thread: true', () => {
  assert.ok(N.KEYS.includes('thread'));
  assert.equal(N.thread({ id: 'a', title: 'Anna' }), true, 'Einzelchat');
  assert.equal(N.thread({ id: 'g', group: true }), true, 'Gruppe');
  assert.equal(N.thread({ id: 'b', broadcast: true }), false, 'Broadcast-Liste');
  assert.equal(N.thread({ id: 'b', broadcast: true, netCaps: { thread: true } }), false);
  assert.equal(N.thread(null), false);
  const net = (caps) => ({ id: 'n', network: 'matrix', netLabel: 'Matrix', ...(caps === undefined ? {} : { netCaps: caps }) });
  assert.equal(N.thread(net({ thread: true })), true, 'Matrix: caps.thread ≥ 1');
  assert.equal(N.thread(net({ thread: false })), false, 'WhatsApp: keine Threads');
  assert.equal(N.thread(net({ reply: true })), false, 'Angabe fehlt: keine neuen Threads im Netz');
  assert.equal(N.thread(net(undefined)), false);
  assert.equal(N.thread({ ...net({ thread: true }), netKind: 'status' }), false, 'Status-Chat');
  // Ein MeshUp-Chat, für den das Handy ausdrücklich false sagt, auch nicht.
  assert.equal(N.thread({ id: 'x', netCaps: { thread: false } }), false);
  // Die übrigen Fähigkeiten bleiben, wie sie waren (fehlende Angabe = erlaubt).
  assert.equal(N.allows(net({ thread: false }), 'reply'), true);
});

test('Wurzel: immer die des Threads – keine verschachtelten Threads', () => {
  assert.equal(T.rootOf({ id: 'm1' }), 'm1');
  assert.equal(T.rootOf({ id: 'm2', thread: 'm1' }), 'm1');
  assert.equal(T.rootOf({ id: 'm3', thread: '' }), 'm3');
  assert.equal(T.rootOf(null), null);
  assert.equal(T.inThread({ id: 'm2', thread: 'm1' }), true);
  assert.equal(T.inThread({ id: 'm1' }), false);
});

test('Zitat nur bei echter Antwort, nicht beim Rückfall (replyFallback)', () => {
  assert.equal(T.showsQuote({ reply: { id: 'a' } }), true);
  assert.equal(T.showsQuote({ reply: { id: 'a' }, replyFallback: false }), true);
  assert.equal(T.showsQuote({ reply: { id: 'a' }, replyFallback: true }), false);
  assert.equal(T.showsQuote({ reply: null }), false);
  assert.equal(T.showsQuote({}), false);
});

test('Im Thread antworten bzw. Thread öffnen: wann es den Eintrag gibt', () => {
  const ok = { supported: true, allowed: true, callKind: 4 };
  const m = { id: 'm1', kind: 0, text: 'Hallo' };
  assert.equal(T.canThread(m, ok), true);
  assert.equal(T.action(m), 'reply');
  assert.equal(T.canThread(m, { ...ok, supported: false }), false, 'Handy älter als Stufe 36');
  assert.equal(T.canThread(m, { ...ok, allowed: false }), false, 'Broadcast-Liste bzw. Netz ohne Threads');
  assert.equal(T.canThread(m, { ...ok, inThreadView: true }), false, 'im Thread kein Thread');
  assert.equal(T.canThread({ ...m, system: true }, ok), false);
  assert.equal(T.canThread({ ...m, kind: 4 }, ok), false, 'Anruf');
  assert.equal(T.canThread({ ...m, id: 'pending-1' }, ok), false, 'eben gesendet, noch ohne ID');
  assert.equal(T.canThread({ ...m, story: { id: 's' } }, ok), false, 'Antwort auf einen Status');
  assert.equal(T.canThread({ ...m, deleted: true }, ok), false, 'gelöscht, ohne Antworten');
  // Gibt es den Thread schon, lässt er sich öffnen – auch ohne Fähigkeit (die Daten gewinnen) und an einer gelöschten Wurzel.
  const root = { ...m, deleted: true, threadInfo: { count: 2, unread: 1 } };
  assert.equal(T.canThread(root, { ...ok, allowed: false }), true);
  assert.equal(T.action(root), 'open');
  const reply = { id: 'm2', kind: 0, thread: 'm1' };
  assert.equal(T.canThread(reply, { ...ok, allowed: false }), true);
  assert.equal(T.action(reply), 'open');
  assert.equal(T.info({ threadInfo: { count: 0 } }), null, 'ohne Antworten keine Zusammenfassung');
});

test('Liste der Threads: Meine, neueste Aktivität zuerst, Ungelesenes, Haupt-Timeline', () => {
  const threads = [
    { root: 'a', count: 3, lastAt: 100, unread: 0, mine: true, rootMessage: { id: 'a' } },
    { root: 'b', count: 1, lastAt: 300, unread: 2, mine: false },
    { root: 'c', count: '5', lastAt: 200, unread: '1', mine: 1, lastSender: 'Ben', lastText: 'ok', lastKind: 0 },
    { count: 9, lastAt: 999 },
    null,
  ];
  assert.deepEqual(T.list(threads).map((x) => x.root), ['b', 'c', 'a']);
  assert.deepEqual(T.list(threads, 'mine').map((x) => x.root), ['c', 'a']);
  const c = T.list(threads).find((x) => x.root === 'c');
  assert.deepEqual([c.count, c.unread, c.mine, c.lastSender, c.rootMessage], [5, 1, true, 'Ben', null]);
  assert.equal(T.unread(threads), 3);
  assert.equal(T.unread(null), 0);
  // chat.unread zählt die Thread-Antworten mit.
  assert.equal(T.mainUnread(5, threads), 2);
  assert.equal(T.mainUnread(2, threads), 0, 'nie negativ');
  assert.equal(T.mainUnread(5, null), null, 'Liste fehlt: unbekannt');
  assert.deepEqual(T.list([]), []);
});

test('Wo eine Nachricht ohne thread suchen: Threads mit Antworten nach ihrer Zeit, neueste zuerst, begrenzt', () => {
  const threads = Array.from({ length: 15 }, (_, i) => ({ root: `r${i}`, count: i % 5 === 0 ? 0 : 2, lastAt: i * 10 }));
  const all = T.candidates(threads);
  assert.equal(all.length, 10);
  assert.equal(all[0].root, 'r14');
  assert.ok(all.every((x) => x.count > 0));
  assert.deepEqual(T.candidates(threads, 120).map((x) => x.root), ['r14', 'r13', 'r12']);
});

test('Ältere Antworten vorn einsortieren, ohne doppelte', () => {
  const cur = [{ id: 'c', time: 3 }, { id: 'd', time: 4 }];
  assert.deepEqual(T.prependOlder(cur, [{ id: 'a', time: 1 }, { id: 'b', time: 2 }, { id: 'c', time: 3 }]).map((m) => m.id), ['a', 'b', 'c', 'd']);
  assert.deepEqual(T.prependOlder(cur, []).map((m) => m.id), ['c', 'd']);
});

test('Signatur der Wurzeln: ändert sich mit Zahl, Ungelesenem und letzter Antwort', () => {
  const a = [{ id: 'm1', threadInfo: { count: 1, unread: 0, lastAt: 5 } }, { id: 'm2' }];
  const b = [{ id: 'm1', threadInfo: { count: 2, unread: 1, lastAt: 9 } }, { id: 'm2' }];
  assert.notEqual(T.signature(a), T.signature(b));
  assert.equal(T.signature([{ id: 'x' }]), T.signature([{ id: 'y' }]), 'ohne Threads gleich');
});

test('Benachrichtigung: Thread der letzten Nachricht, Ziel beim Klick', () => {
  assert.equal(T.lastThread({ id: 'c', lastThread: 'r1' }), 'r1');
  assert.equal(T.lastThread({ id: 'c', thread: 'r2' }), 'r2');
  assert.equal(T.lastThread({ id: 'c' }), null);
  assert.deepEqual(T.openTarget('c1'), { chat: 'c1', thread: null });
  assert.deepEqual(T.openTarget({ chat: 'c1', thread: 'r1' }), { chat: 'c1', thread: 'r1' });
  assert.deepEqual(T.openTarget({ chat: 'c1' }), { chat: 'c1', thread: null });
  assert.equal(T.openTarget({ thread: 'r1' }), null);
  assert.equal(T.openTarget(''), null);
});

test('Entwürfe je Ansicht: der Chat und jeder Thread darin für sich', () => {
  assert.equal(T.draftKey('c1'), 'c1');
  assert.equal(T.draftKey('c1', 'r1'), 'c1#thread:r1');
  assert.ok(T.draftOfChat('c1', 'c1'));
  assert.ok(T.draftOfChat('c1#thread:r1', 'c1'));
  assert.ok(!T.draftOfChat('c10', 'c1'));
  assert.ok(!T.draftOfChat('c2#thread:r1', 'c1'));
});

test('Sticker am Computer erstellen und gleich senden: thread nur zusammen mit send', () => {
  assert.equal(M.createParams({ upload: 'u', send: 'c1', replyTo: 'm', thread: 'r1' }).thread, 'r1');
  assert.equal(M.createParams({ upload: 'u', thread: 'r1' }).thread, undefined);
  assert.equal(M.createParams({ upload: 'u', send: 'c1' }).thread, undefined);
});

test('Oberfläche: Skripte in der richtigen Reihenfolge, Texte auf Deutsch und Englisch, Sendewege mit thread', () => {
  const html = read('renderer/index.html');
  const pos = (f) => html.indexOf(`<script src="${f}"></script>`);
  assert.ok(pos('threads.js') > 0 && pos('threadview.js') > pos('threads.js'));
  for (const f of ['app.js', 'call.js']) assert.ok(pos('threadview.js') < pos(f), f);
  const i18n = read('renderer/i18n.js');
  for (const key of ['thread', 'threads', 'thread_reply', 'thread_open', 'thread_replies', 'thread_no_replies', 'thread_unread', 'thread_root_unavailable',
    'thread_back', 'thread_show_in_chat', 'thread_placeholder', 'threads_all', 'threads_filter_all', 'threads_filter_mine', 'threads_empty',
    'threads_empty_hint', 'threads_empty_mine']) {
    assert.equal(i18n.split(`\n    ${key}: `).length, 3, `${key} in en und de`);
  }
  // Was app.js aus threadview.js braucht, gibt es dort.
  const view = read('renderer/threadview.js');
  const globals = /\/\* global([\s\S]*?)\*\//.exec(read('renderer/app.js'))[1].split(',').map((s) => s.trim()).filter(Boolean);
  for (const name of ['threadActionFor', 'threadParams', 'threadRootNow', 'threadHeadEl', 'updateThreadHead', 'threadSummaryRow', 'threadSepEl',
    'threadReplyCount', 'leaveThread', 'closeThread', 'loadThread', 'loadMoreThread', 'openThread', 'onThreadMessagesEvent', 'onMainMessagesInThread',
    'markThreadRead', 'scheduleThreadList', 'refreshThreadBadge', 'threadListNow', 'threadsSupported']) {
    assert.ok(globals.includes(name), `${name} in app.js bekannt`);
    assert.match(view, new RegExp(`\\nfunction ${name}\\(|\\nasync function ${name}\\(`), `${name} in threadview.js`);
  }
  for (const name of ['threadsMenuEntry', 'renderThreadsPanel', 'findInThreads']) assert.match(view, new RegExp(`function ${name}\\(`), name);
  // Hauptprozess und Browser reichen thread an „sendMedia“, „scheduleMedia“ und „sendVoice“ weiter.
  for (const f of ['main/main.js', 'web/api.js']) {
    const src = read(f);
    assert.match(src, /scheduleMedia', \{ chat, quality, replyTo: replyTo \|\| null, \.\.\.inThread/, `${f}: scheduleMedia`);
    assert.match(src, /sendMedia', \{ chat, quality, replyTo: replyTo \|\| null, \.\.\.inThread/, `${f}: sendMedia`);
    assert.match(src, /sendVoice', \{[^}]*replyTo: replyTo \|\| null, \.\.\.\(thread \? \{ thread: String\(thread\) \} : \{\}\)/, `${f}: sendVoice`);
  }
  // Senden aus dem Thread: Text, Planen, Medien, Sprachnachricht, Umfrage, Sticker.
  assert.match(read('renderer/app.js'), /api\.rpc\('send', \{ chat, text, replyTo, \.\.\.threadParams\(thread\)/);
  assert.match(read('renderer/extras.js'), /api\.rpc\('schedule', \{ chat, text, at, replyTo, \.\.\.threadParams\(thread\)/);
  assert.match(read('renderer/sendview.js'), /api\.sendMedia\(\{ chat, items: list, quality, replyTo, \.\.\.threadParams\(thread\)/);
  // Sprachnachricht: thread steht in den Angaben, die sendVoiceMessage unverändert an api.sendVoice gibt (auch bei „Erneut senden“).
  assert.match(read('renderer/media.js'), /sendVoiceMessage\(\{[^}]*\.\.\.threadParams\(rec\.thread\)/);
  assert.match(read('renderer/media.js'), /await api\.sendVoice\(v\);/);
  assert.match(read('renderer/actions.js'), /api\.rpc\('poll', \{[^}]*\.\.\.threadParams\(thread\)/);
  assert.match(read('renderer/stickerpanel.js'), /api\.rpc\('stickerSend', \{ chat, sticker: s\.id, replyTo, \.\.\.threadParams\(thread\)/);
});
