'use strict';

/**
 * Bridge-Link 1.28 (docs/netze.md „Einladungen in Gruppen“, „Einmal-Ansicht nur am Handy“, „Kommentare in Ankündigungsgruppen“)
 * durch das Gateway mit simulierter Bridge (fake-bridge.js) und simuliertem App-Gerät (sim-device.js):
 *
 *  - Das Gateway nennt groupinvite.v1, viewonceunavailable.v1 und threadreplies.v1 im hello (Nebenversion 28).
 *  - NetContent.groupInvite kommt als Payload.Message.groupInvite (GroupInviteInfo) samt Vorschaubild der Gruppe – live und im
 *    Verlauf; text bleibt der Hinweis des Connectors für ältere Apps; Unbrauchbares fällt weg.
 *  - join_invite geht an die Bridge (Frist 60 s, chatId der Antwort übersetzt); ohne groupinvite.v1 antwortet das Gateway.
 *  - notice view_once_unavailable kommt unverändert als NetNotice an (samt fromMe).
 *  - net.chat threadReplies kommt als NetChat.threadReplies (nur mit readOnly true; ohne bytegleich wie vorher).
 *  - Die Vektoren der Bridge (1.28) laufen 1:1 durch.
 */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { KeyPair } = require('../src/noise');
const { Relay } = require('../src/relay');
const { Gateway } = require('../src/gateway/gateway');
const { FEATURES } = require('../src/gateway/bridgelink');
const translate = require('../src/gateway/translate');
const payload = require('../src/mesh/payload');
const { requiredFeature, requestTimeout } = require('../src/gateway/bridges');
const { FakeBridge, SERVER } = require('./fake-bridge');
const { SimDevice, signedList, APP_FEATURES, NETWORKS } = require('./sim-device');

const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const plain = (x) => JSON.parse(JSON.stringify(x));

async function until(cond, timeoutMs = 5000, what = 'Bedingung') {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (await cond()) return;
    await wait(20);
  }
  throw new Error(`${what} nicht erfüllt`);
}

/** Kleines JPEG (SOI, APP0 „JFIF“) – sniffImage erkennt es als image/jpeg. */
const JPEG = Buffer.concat([Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10]), Buffer.from('JFIF\0'), crypto.randomBytes(40), Buffer.from([0xff, 0xd9])]);
const FALLBACK = 'Wir wandern!\n---\nThis invitation to join "Wandergruppe" expires at 2026-11-16 10:00:00 +0000 UTC. Reply to this message with !wa accept to accept the invite.';

let seq = 0;
async function setup(t, { feature = true } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), `meshup-gw-wa128-${process.pid}-${seq++}-`));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'test-node' });
  const port = await relay.listen(0, '127.0.0.1');
  const bridge = new FakeBridge({ socketPath: path.join(dir, 'wa.sock') });
  bridge.features.push('readonly.v1', 'thread.v1', 'viewonceunavailable.v1', 'threadreplies.v1');
  if (feature) {
    bridge.features.push('groupinvite.v1');
    bridge.caps = { ...bridge.caps, inviteLinks: ['https://chat.whatsapp.com/'] };
  }
  await bridge.listen();
  const gw = new Gateway({ dataDir: path.join(dir, 'gw'), nodes: [`127.0.0.1:${port}`], name: 'Test-Bridge', compat: false, wakeInsecure: true, log: () => {}, bridgeSocket: bridge.socketPath });
  await gw.start();
  const B = gw.myKey;
  const aKeys = KeyPair.generate();
  const a = new SimDevice({ keys: aKeys, name: 'A', features: APP_FEATURES | NETWORKS, list: signedList(aKeys, 1, [{ keys: KeyPair.generate() }]), listVersion: 1 });
  t.after(async () => {
    a.close();
    await gw.stop();
    bridge.close();
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  await until(() => gw.bridges.list.every((c) => c.connected), 4000, 'Bridge-Link');
  await a.connectRelay(port, [B]);
  a.connectTo(B);
  await a.waitLink();
  await until(() => gw.peers.hasSession(a.key), 3000, 'Sitzung');
  const secret = Buffer.from(gw.startPairing().bridge.match(/s=([A-Za-z0-9_-]+)/)[1], 'base64url');
  a.send(B, { $type: 'net-pair', secret, name: 'A' });
  await a.waitFor((p) => p.$type === 'net-result' && p.id === 'net-pair' && p.ok, 4000, 'Kopplung');
  const hello = (await a.waitFor((p) => p.$type === 'net-hello' && p.connected)).payload;
  const dm = `!dm${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  bridge.emitDurable('net.chat', { chatId: dm, network: 'whatsapp', login: bridge.login, kind: 'dm', name: 'Anna', members: [{ id: bridge.owner, membership: 'join' }] });
  await until(() => gw.state.data.chats[dm], 3000, 'Chat im Spiegel');
  return { gw, B, a, bridge, hello, dm };
}

const cmd = (ctx, id, name, args) => ctx.a.send(ctx.B, { $type: 'net-cmd', id, cmd: name, args: JSON.stringify(args) });
const resultOf = async (ctx, id) => (await ctx.a.waitFor((p) => p.$type === 'net-result' && p.id === id, 4000, `Antwort ${id}`)).payload;
const eventOf = async (ctx, eventId) => (await ctx.a.waitFor((p) => p.$type === 'net-ev' && p.eventId === eventId, 6000, eventId)).payload;

test('1.28: Features im hello an die Bridge (Nebenversion 28) und in den Features des Gateways', async (t) => {
  for (const f of ['groupinvite.v1', 'viewonceunavailable.v1', 'threadreplies.v1']) assert.ok(FEATURES.includes(f), f);
  const ctx = await setup(t);
  const hello = ctx.bridge.hellos.at(-1);
  assert.ok(hello.minor >= 28, 'Gateway spricht mindestens 1.28');
  for (const f of ['groupinvite.v1', 'viewonceunavailable.v1', 'threadreplies.v1']) assert.ok(hello.features.includes(f), `Gateway nennt ${f}`);
  assert.ok(ctx.hello.features.includes('groupinvite.v1'), 'im NetHello');
});

test('Einladung in eine Gruppe: groupInvite samt Vorschaubild, text als Rückfall – live und im Verlauf', async (t) => {
  const ctx = await setup(t);
  const thumb = ctx.bridge.addMedia(JPEG, 'image/jpeg');
  const gi = { jid: '120363401234567890@g.us', code: 'AbCdEfGh1234', expiresAt: 1795255200000, name: 'Wandergruppe', inviter: '227100908883975@lid', thumb, caption: 'Wir wandern!' };
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.dm, eventId: '$inv1', sender: '@whatsapp_anna:x', at: Date.now(), inner: { type: 'msg', text: FALLBACK, groupInvite: gi } });
  const ev = await eventOf(ctx, '$inv1');
  const msg = payload.decodePayload(ev.inner);
  assert.equal(msg.text, FALLBACK, 'text bleibt für ältere Apps');
  const { thumbnail, ...rest } = msg.groupInvite;
  assert.deepEqual(plain(rest), { jid: gi.jid, code: gi.code, expiresAt: gi.expiresAt, name: gi.name, inviter: gi.inviter, parent: false, caption: gi.caption });
  assert.ok(Buffer.from(thumbnail).equals(JPEG), 'Vorschaubild der Gruppe');
  assert.equal(msg.link, null);

  // Verlauf: ebenfalls mit Bild (Linkvorschauen kommen dort ohne).
  const thumb2 = ctx.bridge.addMedia(JPEG, 'image/jpeg');
  ctx.bridge.emitDurable('net.backfill', {
    chatId: ctx.dm, forward: false, more: false,
    events: [{ network: 'whatsapp', chatId: ctx.dm, eventId: '$inv2', sender: '@whatsapp_anna:x', at: 1794650000000, silent: true, inner: { type: 'msg', text: FALLBACK, groupInvite: { ...gi, thumb: thumb2, parent: true } } }],
  });
  const bf = (await ctx.a.waitFor((p) => p.$type === 'net-bf' && p.chatId === ctx.dm, 6000, 'Verlauf')).payload;
  const old = payload.decodePayload(bf.events[0].inner);
  assert.equal(old.groupInvite.parent, true);
  assert.ok(Buffer.from(old.groupInvite.thumbnail).equals(JPEG), 'Vorschaubild im Verlauf');
});

test('join_invite geht an die Bridge (chatId übersetzt), ohne groupinvite.v1 antwortet das Gateway', async (t) => {
  const ctx = await setup(t);
  const joined = `!grp${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  ctx.bridge.commands = {
    join_invite: (args) => (args.link ? { pending: true } : args.code === 'voll' ? { error: { code: 'not_allowed', message: 'Die Gruppe ist voll.', retryable: false } } : { chatId: joined }),
  };
  const args = { chatId: ctx.dm, jid: '120363401234567890@g.us', code: 'AbCdEfGh1234', expiresAt: 1795255200000, inviter: '227100908883975@lid' };
  cmd(ctx, 'j1', 'join_invite', args);
  let r = await resultOf(ctx, 'j1');
  assert.equal(r.ok, true, JSON.stringify(r.error));
  assert.equal(JSON.parse(r.data).chatId, joined);
  cmd(ctx, 'j2', 'join_invite', { chatId: ctx.dm, link: 'https://chat.whatsapp.com/AbCdEfGh1234' });
  r = await resultOf(ctx, 'j2');
  assert.deepEqual(JSON.parse(r.data), { pending: true });
  cmd(ctx, 'j3', 'join_invite', { ...args, code: 'voll' });
  r = await resultOf(ctx, 'j3');
  assert.deepEqual([r.ok, r.error.code, r.error.message], [false, 'not_allowed', 'Die Gruppe ist voll.']);
  const sent = ctx.bridge.requests.filter((q) => q.t === 'net.cmd' && q.b.cmd === 'join_invite').map((q) => plain(q.b.args));
  assert.deepEqual(sent[0], args);
});

test('Bridge ohne groupinvite.v1: join_invite beantwortet das Gateway', async (t) => {
  const ctx = await setup(t, { feature: false });
  assert.ok(!ctx.hello.features.includes('groupinvite.v1'), 'nicht im NetHello');
  cmd(ctx, 'o1', 'join_invite', { chatId: ctx.dm, link: 'https://chat.whatsapp.com/x' });
  const r = await resultOf(ctx, 'o1');
  assert.deepEqual([r.ok, r.error.code], [false, 'unsupported']);
  assert.match(r.error.message, /groupinvite\.v1/);
  await wait(100);
  assert.ok(!ctx.bridge.requests.some((q) => q.t === 'net.cmd'), 'nichts an die Bridge');
});

test('Einmal-Ansicht nur am Handy: NetNotice view_once_unavailable, auch eigene (fromMe)', async (t) => {
  const ctx = await setup(t);
  const text = 'You received a view once message. For added privacy, you can only open it on the WhatsApp app.';
  ctx.bridge.emitDurable('net.event', { network: 'whatsapp', chatId: ctx.dm, eventId: '$vo1', sender: '@whatsapp_anna:x', at: Date.now(), inner: { type: 'notice', kind: 'view_once_unavailable', text } });
  ctx.bridge.emitDurable('net.event', {
    network: 'whatsapp', chatId: ctx.dm, eventId: '$vo2', sender: ctx.bridge.owner, at: Date.now(), fromMe: true,
    inner: { type: 'notice', kind: 'view_once_unavailable', text: 'You sent a view once message from another device.' },
  });
  const ev = await eventOf(ctx, '$vo1');
  assert.equal(ev.inner, null);
  assert.deepEqual(plain(ev.notice), { kind: 'view_once_unavailable', text });
  const own = await eventOf(ctx, '$vo2');
  assert.equal(own.fromMe, true);
  assert.equal(own.notice.kind, 'view_once_unavailable');
});

test('Kommentare in Ankündigungsgruppen: NetChat.threadReplies nur mit readOnly true', async (t) => {
  const ctx = await setup(t);
  const cag = `!cag${crypto.randomBytes(4).toString('hex')}:${SERVER}`;
  ctx.bridge.emitDurable('net.chat', {
    chatId: cag, network: 'whatsapp', login: ctx.bridge.login, kind: 'group', name: 'Sportverein', defaultSub: true, announce: true,
    readOnly: true, sendRole: 'admin', threadReplies: true, caps: { thread: 2 }, members: [{ id: ctx.bridge.owner, membership: 'join', role: 'member' }],
  });
  const nc = (await ctx.a.waitFor((p) => p.$type === 'net-chat' && p.chatId === cag, 4000, 'Ankündigungsgruppe')).payload;
  assert.deepEqual([nc.readOnly, nc.sendRole, nc.threadReplies], [true, 'admin', true]);
});

test('translate: groupInviteInfo prüft und kürzt, netChat.threadReplies bytegleich ohne Angabe, Feature und Frist', () => {
  assert.equal(translate.groupInviteInfo(null), null);
  assert.equal(translate.groupInviteInfo({ jid: '1@g.us' }), null, 'ohne code');
  assert.equal(translate.groupInviteInfo({ jid: 'a b', code: 'c' }), null, 'Leerraum in der JID');
  assert.deepEqual(translate.groupInviteInfo({ jid: '1@g.us', code: 'c', expiresAt: -5, name: '  ', inviter: 5, parent: 'ja', caption: '' }), { jid: '1@g.us', code: 'c' });
  const long = translate.groupInviteInfo({ jid: '1@g.us', code: 'c', name: 'n'.repeat(500), caption: 'x'.repeat(9000) });
  assert.ok(long.name.length <= 200 && long.caption.length === 4000);
  // An einer Nachricht mit Medium bzw. Linkvorschau keine Karte (Bild gehört dann der Vorschau).
  const ev = { eventId: '$e', at: 1, inner: { type: 'msg', text: 'x', groupInvite: { jid: '1@g.us', code: 'c' } } };
  assert.ok(translate.contentToPayload(ev).inner.groupInvite, 'Karte');
  assert.equal(translate.contentToPayload({ ...ev, inner: { ...ev.inner, media: { uri: 'mxc://x/y', kind: 'image' } } }).inner.groupInvite, undefined);

  const base = { chatId: '!g:x', network: 'whatsapp', kind: 'group', members: [] };
  const plainChat = translate.netChat(base);
  assert.equal(plainChat.threadReplies, false);
  const { threadReplies, ...rest } = plainChat;
  assert.deepEqual(payload.encodePayload(plainChat), payload.encodePayload(rest), 'ohne Angabe dieselben Bytes wie vor 1.28');
  assert.equal(translate.netChat({ ...base, threadReplies: true }).threadReplies, false, 'nur mit readOnly true');
  assert.equal(translate.netChat({ ...base, readOnly: true, threadReplies: true }).threadReplies, true);
  assert.equal(payload.decodePayload(payload.encodePayload(translate.netChat({ ...base, readOnly: true, threadReplies: true }))).threadReplies, true, 'Rundreise');

  assert.equal(requiredFeature('net.cmd', { cmd: 'join_invite', args: {} }), 'groupinvite.v1');
  assert.equal(requestTimeout('net.cmd', { cmd: 'join_invite', args: {} }), 60000);
  assert.equal(translate.describeContent({ type: 'notice', kind: 'view_once_unavailable', text: 'You received …' }), '① Einmal-Ansicht – nur am Handy zu öffnen');
});

/** Vektoren der Bridge (Bridge-Link 1.28, test/vectors/bridge-link.json). */
const BRIDGE = require('./vectors/bridge-link.json').filter((v) => /^1\.28 /.test(v.comment));

test('Vektoren der Bridge: hello, Einladungen, join_invite, Einmal-Ansicht und threadReplies', () => {
  assert.ok(BRIDGE.length >= 14, `${BRIDGE.length} Vektoren`);
  const hello = BRIDGE.find((v) => v.name === 'hello-bridge-groupinvite').decoded.b;
  for (const f of ['groupinvite.v1', 'viewonceunavailable.v1', 'threadreplies.v1']) assert.ok(hello.features.includes(f), f);
  assert.deepEqual(hello.bridge.networks[0].caps.inviteLinks, ['https://chat.whatsapp.com/']);
  const invites = BRIDGE.filter((v) => v.type === 'net.event' && v.decoded.b.inner.groupInvite);
  assert.equal(invites.length, 3);
  for (const v of invites) {
    const ev = v.decoded.b;
    const msg = translate.contentToPayload(ev, null, { previewImage: JPEG }).inner;
    assert.equal(msg.text, ev.inner.text, `${v.name}: text`);
    assert.equal(msg.groupInvite.jid, ev.inner.groupInvite.jid, v.name);
    assert.equal(msg.groupInvite.code, ev.inner.groupInvite.code, v.name);
    assert.equal(msg.groupInvite.expiresAt ?? 0, ev.inner.groupInvite.expiresAt ?? 0, v.name);
    assert.equal(!!msg.groupInvite.parent, !!ev.inner.groupInvite.parent, v.name);
    const back = payload.decodePayload(payload.encodePayload(msg, payload.BYTE_STRINGS));
    assert.equal(back.groupInvite.inviter, ev.inner.groupInvite.inviter, `${v.name} Rundreise`);
  }
  for (const v of BRIDGE.filter((x) => x.type === 'net.cmd')) assert.equal(requiredFeature('net.cmd', v.decoded.b), 'groupinvite.v1', v.name);
  const notices = BRIDGE.filter((v) => v.type === 'net.event' && v.decoded.b.inner.type === 'notice');
  assert.equal(notices.length, 2);
  for (const v of notices) assert.deepEqual(plain(translate.contentToPayload(v.decoded.b).notice), { kind: 'view_once_unavailable', text: v.decoded.b.inner.text });
  const chat = BRIDGE.find((v) => v.type === 'net.chat').decoded.b;
  const nc = translate.netChat(chat);
  assert.deepEqual([nc.readOnly, nc.sendRole, nc.threadReplies, nc.defaultSub], [true, 'admin', true, true]);
});
