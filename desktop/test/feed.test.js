'use strict';

// Feed am Computer (Stufe 62): Regeln ohne Oberfläche (src/renderer/feedlogic.js) – dieselben wie in der App (data.Feeds,
// ui.feed) –, die Beispieldaten des simulierten Handys (tools/phone-sim.js DemoFeed) und die Einbindung in die Oberfläche.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const F = require('../src/renderer/feedlogic');
const C = require('../src/renderer/phonecompat');
const { DemoFeed, demoHandler } = require('../tools/phone-sim');

const read = (rel) => fs.readFileSync(path.join(__dirname, '..', 'src', rel), 'utf8');
const ANNA = 'b'.repeat(64);
const BEN = 'c'.repeat(64);

test('Stufe 62: Anfragen „feed“ und „feedMedia“, Funktion „feed“', () => {
  assert.ok(C.API_LEVEL >= 62);
  assert.equal(C.REQUEST_LEVEL.feed, 62);
  assert.equal(C.REQUEST_LEVEL.feedMedia, 62);
  assert.equal(C.FEATURE_LEVEL.feed, 62);
  assert.ok(!C.supports(61, 'feed'));
  assert.ok(C.supports(62, 'feed'));
  assert.ok(C.supports(null, 'feed'), 'unbekannte Stufe: bis das Gegenteil feststeht');
});

test('Geteilter Beitrag im Chat: nur der Link von meshup.3xd.eu/p/<Konto>/<ID>', () => {
  const url = F.shareUrl(ANNA, 'p-1');
  assert.equal(url, `https://meshup.3xd.eu/p/${ANNA}/p-1`);
  assert.deepEqual(F.parseShareUrl(url), { author: ANNA, id: 'p-1' });
  assert.deepEqual(F.parseShareUrl(`${url}?x=1#y`), { author: ANNA, id: 'p-1' });
  assert.equal(F.parseShareUrl(`https://meshup.3xd.eu/p/${ANNA}`), null);
  assert.equal(F.parseShareUrl(`https://meshup.3xd.eu/p/kurz/p1`), null);
  assert.equal(F.parseShareUrl(`https://example.org/p/${ANNA}/p1`), null);
  assert.equal(F.parseShareUrl(`${url}/mehr`), null);
  assert.equal(F.parseShareUrl(null), null);
  // Nachricht: an der Linkvorschau bzw. am Text erkannt; steht mehr im Text, bleibt er unter der Karte.
  assert.deepEqual(F.shareOf({ text: url, link: { url } }), { author: ANNA, id: 'p-1', onlyLink: true });
  assert.deepEqual(F.shareOf({ text: ` ${url}\n` }), { author: ANNA, id: 'p-1', onlyLink: true });
  assert.deepEqual(F.shareOf({ text: `Schau mal ${url}`, link: { url } }), { author: ANNA, id: 'p-1', onlyLink: false });
  assert.equal(F.shareOf({ text: `Schau mal ${url}` }), null, 'ohne Linkvorschau und mit weiterem Text bleibt es ein Link');
  assert.equal(F.shareOf({ text: 'https://3dns.eu', link: { url: 'https://3dns.eu' } }), null);
  assert.equal(F.shareOf({ text: url, deleted: true }), null);
  // Chatliste: statt des langen Links „Beitrag im Feed“.
  assert.equal(F.isShareText(` ${url} `), true);
  assert.equal(F.isShareText(`Schau mal ${url}`), false);
  assert.equal(F.isShareText(null), false);
});

test('Hashtags wie Feeds.tags: ab zwei Zeichen, klein, je einmal, nicht mitten im Wort', () => {
  assert.deepEqual(F.tags('Am See #Urlaub und #urlaub, #a zu kurz, x#nicht, ##auch_nicht #Über_2026'), ['urlaub', 'über_2026']);
  assert.deepEqual(F.tags(null), []);
  assert.deepEqual(F.tagRanges('#ab'), [{ start: 0, end: 3, tag: 'ab' }]);
});

test('Text in Stücken: Links und Hashtags anklickbar, „#“ in einem Link bleibt Teil des Links', () => {
  const parts = F.textParts('Hallo #Welt, siehe https://3dns.eu/a#teil. Ende');
  assert.deepEqual(parts, [
    { text: 'Hallo ' },
    { text: '#Welt', tag: 'welt' },
    { text: ', siehe ' },
    { text: 'https://3dns.eu/a#teil', url: 'https://3dns.eu/a#teil' },
    { text: '. Ende' },
  ]);
  assert.deepEqual(F.textParts('nur Text'), [{ text: 'nur Text' }]);
  assert.deepEqual(F.textParts(''), []);
  assert.equal(F.textParts('a #bc d').map((p) => p.text).join(''), 'a #bc d');
});

test('Filter-Chips: der gewählte bleibt vorn stehen', () => {
  assert.deepEqual(F.tagChips(['urlaub', 'arbeit'], null), ['urlaub', 'arbeit']);
  assert.deepEqual(F.tagChips(['urlaub', 'arbeit'], 'arbeit'), ['arbeit', 'urlaub']);
  assert.deepEqual(F.tagChips(['urlaub'], 'selten'), ['selten', 'urlaub']);
  assert.deepEqual(F.tagChips(undefined, null), []);
});

test('Geteilter Beitrag: Kopf und Ziel sind das Original', () => {
  const plain = { author: ANNA, id: 'p1', name: 'Anna', avatarId: 'a.jpg', at: 5, contact: true };
  const boost = { author: ANNA, id: 'b1', name: 'Anna', at: 9, boost: { author: BEN, id: 'o1', name: 'Ben', avatarId: null, at: 4, contact: false } };
  assert.deepEqual(F.head(plain), { key: ANNA, name: 'Anna', avatarId: 'a.jpg', at: 5, contact: true });
  assert.deepEqual(F.head(boost), { key: BEN, name: 'Ben', avatarId: null, at: 4, contact: false });
  assert.deepEqual(F.target(plain), { author: ANNA, id: 'p1' });
  assert.deepEqual(F.target(boost), { author: BEN, id: 'o1' });
  assert.equal(F.keyOf(boost), `${ANNA}/b1`);
  assert.deepEqual(F.fileRef(plain), { feed: `${ANNA}/p1` });
});

test('Reaktionen: Chips nur bei mehr als Herzen, antippen setzt bzw. nimmt zurück', () => {
  assert.deepEqual(F.reactionChips({ reactions: [] }), []);
  assert.deepEqual(F.reactionChips({ reactions: [{ emoji: '❤️', count: 3 }] }), [], 'nur Herzen: die Zahl am Herz genügt');
  assert.deepEqual(F.reactionChips({ reactions: [{ emoji: '❤️', count: 2 }, { emoji: '👍', count: 1 }], myReaction: '👍' }), [
    { emoji: '❤️', count: 2, mine: false },
    { emoji: '👍', count: 1, mine: true },
  ]);
  assert.deepEqual(F.reactionChips({ reactions: [{ emoji: '🎉', count: 1 }] }).length, 1);
  const p = { reactions: [{ emoji: '❤️', count: 2 }], likes: 2, myReaction: null };
  assert.equal(F.heartReaction(p), '❤️');
  assert.equal(F.heartReaction({ ...p, myReaction: '👍' }), null, 'das Herz nimmt die eigene Reaktion zurück');
  assert.equal(F.toggleReaction({ myReaction: '👍' }, '👍'), null);
  assert.equal(F.toggleReaction({ myReaction: '👍' }, '🎉'), '🎉');
  // Sofort sichtbar wie Feeds.switchReaction.
  const liked = F.withReaction(p, '❤️');
  assert.deepEqual([liked.likes, liked.myReaction, liked.reactions], [3, '❤️', [{ emoji: '❤️', count: 3 }]]);
  const switched = F.withReaction(liked, '👍');
  assert.deepEqual(switched.reactions, [{ emoji: '❤️', count: 2 }, { emoji: '👍', count: 1 }]);
  assert.equal(switched.likes, 3);
  const none = F.withReaction(F.withReaction({ reactions: [], likes: 0, myReaction: null }, '🎉'), null);
  assert.deepEqual([none.likes, none.myReaction, none.reactions], [0, null, []]);
});

test('Bildraster, Seitenverhältnis und Länge eines Videos', () => {
  assert.deepEqual([0, 1, 2, 3, 4, 7].map(F.gridKind), ['none', 'one', 'two', 'three', 'four', 'four']);
  assert.equal(F.ratio(1600, 1200), 1600 / 1200);
  assert.equal(F.ratio(100, 1000), 0.7);
  assert.equal(F.ratio(5000, 100), 2.4);
  // In Profilen flacher: Hochformat wird auf 1,6 beschnitten, Querformat bleibt.
  assert.equal(F.ratio(100, 1000, 1.5, true), 1.6);
  assert.equal(F.ratio(0, 0, 1.5, true), 1.6);
  assert.equal(F.ratio(2000, 1000, 1.5, true), 2);
  assert.equal(F.ratio(0, 0), 1.5);
  assert.equal(F.ratio(0, 0, 16 / 9), 16 / 9);
  assert.equal(F.videoTime(42000), '0:42');
  assert.equal(F.videoTime(185999), '3:05');
  assert.equal(F.videoTime(null), '0:00');
});

test('Folgen, Bezug eines Kommentars, Seiten', () => {
  assert.deepEqual([0, 1, 2].map((following) => F.followState({ following })), ['none', 'requested', 'following']);
  assert.equal(F.followState(null), 'none');
  const replies = [{ author: ANNA, id: 'c1', name: 'Anna', text: 'Erster' }, { author: BEN, id: 'c2', name: 'Ben', text: 'Zweiter', quote: { author: ANNA, id: 'c1', name: 'Anna B.' } }];
  assert.equal(F.quoteOf(replies[0], replies), null);
  assert.deepEqual(F.quoteOf(replies[1], replies), { name: 'Anna', text: 'Erster' });
  // Der Kommentar liegt hier nicht mehr: nur der Name.
  assert.deepEqual(F.quoteOf(replies[1], [replies[1]]), { name: 'Anna B.', text: null });
  const page1 = [{ author: ANNA, id: 'a', at: 3 }, { author: ANNA, id: 'b', at: 2 }];
  assert.deepEqual(F.cursorOf(page1), { beforeAt: 2, beforeId: 'b' });
  assert.deepEqual(F.cursorOf([]), {});
  assert.deepEqual(F.mergePage(page1, [{ author: ANNA, id: 'b', at: 2 }, { author: ANNA, id: 'c', at: 1 }]).map((p) => p.id), ['a', 'b', 'c']);
  assert.equal(F.refreshLimit(0), F.PAGE);
  assert.equal(F.refreshLimit(64), 64);
  assert.equal(F.refreshLimit(5000), F.MAX_PAGE);
});

test('Neuer Beitrag: Text, bis zu vier Fotos oder ein Video', () => {
  assert.equal(F.canPost('', 0, false), false);
  assert.equal(F.canPost('  ', 0, false), false);
  assert.equal(F.canPost('Hallo', 0, false), true);
  assert.equal(F.canPost('', 2, false), true);
  assert.equal(F.canPost('', 0, true), true);
  assert.equal(F.canPost('', 5, false), false);
  assert.equal(F.canPost('x'.repeat(F.MAX_TEXT + 1), 0, false), false);
  const photo = (n) => ({ name: `f${n}.jpg`, mime: 'image/jpeg' });
  const video = { name: 'v.mp4', mime: 'video/mp4' };
  assert.deepEqual(F.pickMedia({ images: [], video: null }, [photo(1), photo(2)]), { images: [photo(1), photo(2)], video: null, dropped: 0 });
  // Mehr als vier: der Rest fällt weg.
  const five = F.pickMedia({ images: [photo(1), photo(2)], video: null }, [photo(3), photo(4), photo(5)]);
  assert.deepEqual([five.images.length, five.dropped], [4, 1]);
  // Ein Video ersetzt die Fotos, Fotos ersetzen das Video.
  assert.deepEqual(F.pickMedia({ images: [photo(1)], video: null }, [video]), { images: [], video, dropped: 0 });
  assert.deepEqual(F.pickMedia({ images: [], video }, [photo(1)]), { images: [photo(1)], video: null, dropped: 0 });
  // Nichts Brauchbares: Was gewählt ist, bleibt.
  assert.deepEqual(F.pickMedia({ images: [photo(1)], video: null }, [{ name: 'x.pdf', mime: 'application/pdf' }]), { images: [photo(1)], video: null, dropped: 1 });
});

test('„Im Feed posten“ aus dem Chat: eine Textnachricht, bis zu vier Fotos oder ein Video', () => {
  const kindOf = (m) => m.media || null;
  const text = { id: 't', kind: 0, text: 'Hallo Welt' };
  const photo = (id, caption = '') => ({ id, kind: 1, media: 'image', text: caption });
  const video = { id: 'v', kind: 5, media: 'video', text: '' };
  assert.deepEqual(F.fromChat([text], kindOf), { text: 'Hallo Welt' });
  assert.equal(F.fromChat([{ ...text, deleted: true }], kindOf), null);
  assert.equal(F.fromChat([{ ...text, viewOnce: true }], kindOf), null);
  assert.equal(F.fromChat([{ id: 'p', kind: 7, text: 'Umfrage?' }], kindOf), null);
  const album = [photo('a'), photo('b', 'Am See'), photo('c')];
  assert.deepEqual(F.fromChat(album, kindOf), { media: album, video: false, text: 'Am See' });
  assert.equal(F.fromChat([...album, photo('d'), photo('e')], kindOf), null, 'höchstens vier Fotos');
  assert.deepEqual(F.fromChat([video], kindOf), { media: [video], video: true, text: '' });
  assert.equal(F.fromChat([video, photo('a')], kindOf), null, 'Fotos oder ein Video, nicht beides');
  assert.equal(F.fromChat([], kindOf), null);
});

test('Löschen: eigener Beitrag bzw. fremder Kommentar unter einem eigenen', () => {
  assert.equal(F.deleteKind({ mine: true, canDelete: true }), 'own');
  assert.equal(F.deleteKind({ mine: false, canDelete: true }), 'comment');
  assert.equal(F.deleteKind({ mine: false, canDelete: false }), null);
  assert.equal(F.deleteKind({ mine: false }), null);
});

test('Simuliertes Handy (DemoFeed): Zeitleiste seitenweise, Hashtag-Filter, Ausgeblendete fehlen', () => {
  const events = [];
  const handler = demoHandler(null, null, null, (m) => events.push(m));
  assert.throws(() => handler({ t: 'feed', action: 'timeline' }), /Unbekannte Anfrage/, 'ohne Feed wie ein älteres Handy');
  const feed = handler.addFeedDemo();
  const first = feed.handle({ action: 'timeline' });
  assert.equal(first.posts.length, 30);
  assert.equal(first.more, true);
  assert.equal(first.new, 2);
  assert.deepEqual(first.tags.slice(0, 1), ['urlaub']);
  assert.ok(first.posts.every((p) => !p.reply), 'keine Kommentare in der Zeitleiste');
  assert.ok(!first.posts.some((p) => p.author === DemoFeed.TOM), 'Ausgeblendete fehlen');
  const second = feed.handle({ action: 'timeline', ...F.cursorOf(first.posts) });
  assert.equal(second.more, false);
  assert.equal(F.mergePage(first.posts, second.posts).length, first.posts.length + second.posts.length);
  const tagged = feed.handle({ action: 'timeline', tag: 'urlaub' });
  assert.deepEqual(tagged.posts.map((p) => p.id), ['p1', 'p3']);
  // Einblenden: Toms Beitrag steht wieder da, das Ereignis „feed“ kam.
  feed.handle({ action: 'mute', key: DemoFeed.TOM, muted: false });
  assert.ok(feed.handle({ action: 'timeline', limit: 100 }).posts.some((p) => p.author === DemoFeed.TOM));
  assert.deepEqual(events.at(-1), { t: 'event', e: 'feed', new: 2 });
});

test('Simuliertes Handy (DemoFeed): Beitrag mit Kommentaren, Reagieren, Kommentieren, Löschen', () => {
  const handler = demoHandler(null, null, null, () => {});
  const feed = handler.addFeedDemo();
  const thread = feed.handle({ action: 'post', author: DemoFeed.LUCAS, post: 'p1' });
  assert.equal(thread.found, true);
  assert.equal(thread.post.images.length, 3);
  assert.deepEqual(thread.replies.map((r) => r.id), ['c1', 'c2']);
  assert.deepEqual(F.quoteOf(thread.replies[1], thread.replies), { name: 'Anna', text: 'Neid! Nächstes Jahr komme ich mit.' });
  assert.equal(feed.handle({ action: 'post', author: DemoFeed.MAMA, post: 'gibts-nicht' }).found, false);
  // Geteilter Beitrag: über das Original gefunden, Reaktionen gelten ihm.
  const boost = feed.handle({ action: 'post', author: DemoFeed.JANA, post: 'j1' });
  assert.equal(boost.post.id, 'b1');
  assert.equal(boost.post.boost.name, 'Jana Weber');
  feed.handle({ action: 'react', author: DemoFeed.LUCAS, post: 'p1', emoji: '👍' });
  const reacted = feed.handle({ action: 'post', author: DemoFeed.LUCAS, post: 'p1' }).post;
  assert.deepEqual([reacted.myReaction, reacted.likes], ['👍', 4]);
  feed.handle({ action: 'react', author: DemoFeed.LUCAS, post: 'p1', emoji: null });
  assert.equal(feed.handle({ action: 'post', author: DemoFeed.LUCAS, post: 'p1' }).post.myReaction, null);
  // Kommentar mit Bezug.
  const sent = feed.handle({ action: 'send', text: 'Bin dabei', reply: { author: DemoFeed.LUCAS, id: 'p1' }, quote: { author: DemoFeed.STEVEN, id: 'c2' } });
  const after = feed.handle({ action: 'post', author: DemoFeed.LUCAS, post: 'p1' });
  assert.equal(after.post.replies, 3);
  assert.deepEqual(after.replies.at(-1).quote, { author: DemoFeed.STEVEN, id: 'c2', name: 'Steven Burghardt' });
  feed.handle({ action: 'delete', post: sent.post });
  assert.equal(feed.handle({ action: 'post', author: DemoFeed.LUCAS, post: 'p1' }).post.replies, 2);
  // Fremder Kommentar unter meinem Beitrag: entfernen; unter fremden Beiträgen nicht.
  const mine = feed.handle({ action: 'post', author: DemoFeed.ME, post: 'p3' });
  assert.equal(mine.replies[0].canDelete, true);
  assert.equal(F.deleteKind(mine.replies[0]), 'comment');
  feed.handle({ action: 'delete', post: 'c3', author: DemoFeed.STEVEN });
  assert.equal(feed.handle({ action: 'post', author: DemoFeed.ME, post: 'p3' }).replies.length, 0);
  assert.throws(() => feed.handle({ action: 'delete', post: 'c2', author: DemoFeed.STEVEN }), /nicht möglich/);
  assert.throws(() => feed.handle({ action: 'send', text: ' ' }), /Kein Text/);
  assert.throws(() => feed.handle({ action: 'boost', author: DemoFeed.ME, post: 'p3' }), /nicht möglich/);
});

test('Simuliertes Handy (DemoFeed): Personen, Folgen, Posten mit Fotos, Teilen in einen Chat', async () => {
  const events = [];
  const handler = demoHandler(null, null, null, (m) => events.push(m));
  const feed = handler.addFeedDemo();
  const people = feed.handle({ action: 'people' });
  assert.deepEqual(people.following.map((p) => p.name), ['Lucas Brandt', 'Tom Kälkert']);
  assert.deepEqual(people.followers.map((p) => p.name), ['Lucas Brandt', 'Steven Burghardt']);
  assert.deepEqual(people.muted.map((p) => p.name), ['Tom Kälkert']);
  assert.equal(people.suggestions[0].following, 0, 'wem ich noch nicht folge zuerst');
  feed.handle({ action: 'follow', key: DemoFeed.MAMA, follow: true });
  assert.equal(F.followState(feed.handle({ action: 'author', key: DemoFeed.MAMA }).person), 'requested');
  // Wer darf mir folgen.
  assert.equal(people.policy, 'everyone');
  feed.handle({ action: 'policy', policy: 'contacts' });
  assert.equal(feed.handle({ action: 'people' }).policy, 'contacts');
  assert.throws(() => feed.handle({ action: 'policy', policy: 'niemand' }), /Ungültige Anfrage/);
  // „Jede Anfrage bestätigen“ ab Stufe 63.
  feed.handle({ action: 'policy', policy: 'approve' });
  assert.equal(feed.handle({ action: 'people' }).policy, 'approve');
  feed.api = 62;
  assert.throws(() => feed.handle({ action: 'policy', policy: 'approve' }), /Ungültige Anfrage/);
  feed.api = 63;
  feed.handle({ action: 'policy', policy: 'contacts' });
  feed.handle({ action: 'removeFollower', key: DemoFeed.STEVEN });
  const me = feed.handle({ action: 'author', key: DemoFeed.ME });
  assert.deepEqual([me.followers, me.following, me.person.mine], [1, 3, true]);
  // Posten mit zwei Fotos: erst „upload“, dann „feed“ send.
  for (const id of ['upload-0001', 'upload-0002']) await handler({ t: 'upload', upload: id, offset: 0, name: `${id}.png`, data: Buffer.from('bild').toString('base64') });
  const r = await handler({ t: 'feed', action: 'send', text: 'Zwei Fotos', uploads: [{ upload: 'upload-0001', size: 4, mime: 'image/png' }, { upload: 'upload-0002', size: 4, mime: 'image/png' }] });
  const posted = feed.handle({ action: 'post', author: DemoFeed.ME, post: r.post }).post;
  assert.equal(posted.images.length, 2);
  assert.equal((await handler({ t: 'feedMedia', image: posted.images[0].id })).data, Buffer.from('bild').toString('base64'));
  // Video eines Beitrags über die Datei-Anfragen.
  const info = await handler({ t: 'fileInfo', feed: `${DemoFeed.LUCAS}/p2` });
  assert.equal(info.complete, true);
  assert.ok((await handler({ t: 'fileChunk', feed: `${DemoFeed.LUCAS}/p2`, index: 0 })).data.length > 0);
  // In Chat teilen: eine Nachricht, deren Text nur der Link ist, mit Linkvorschau.
  const targets = (await handler({ t: 'forwardTargets', query: '' })).sections[0].targets.map((x) => x.id);
  assert.ok(targets.includes('aa11') && !targets.includes('bl11'));
  const shared = await handler({ t: 'feed', action: 'share', author: DemoFeed.LUCAS, post: 'p1', targets: ['aa11'] });
  assert.equal(shared.sent, 1);
  const last = (await handler({ t: 'open', chat: 'aa11' })).messages.at(-1);
  assert.deepEqual(F.shareOf(last), { author: DemoFeed.LUCAS, id: 'p1', onlyLink: true });
  // Angesehen: der Punkt geht aus.
  feed.handle({ action: 'seen' });
  assert.equal(events.at(-1).new, 0);
});

test('Oberfläche: Feed eingebunden, Texte auf Englisch und Deutsch', () => {
  const html = read('renderer/index.html');
  assert.ok(html.indexOf('feedlogic.js') < html.indexOf('feed.js'), 'Regeln vor der Oberfläche');
  assert.ok(html.indexOf('feed.js"') < html.indexOf('"app.js"'));
  const feed = read('renderer/feed.js');
  const i18n = read('renderer/i18n.js');
  const keys = new Set([...feed.matchAll(/'(feed_[a-z_]+)'/g)].map((m) => m[1]));
  for (const src of ['renderer/nav.js', 'renderer/actions.js']) for (const m of read(src).matchAll(/'(feed_[a-z_]+)'/g)) keys.add(m[1]);
  assert.ok(keys.size > 60);
  for (const key of keys) assert.equal(i18n.split(`\n    ${key}: `).length, 3, `${key} in en und de`);
  // Keine nativen Auswahlfelder, Dialoge über die vorhandenen Bausteine.
  assert.ok(!/<select|h\('select'/.test(feed));
  const app = read('renderer/app.js');
  assert.ok(app.includes("if (S.sideMode === 'feed') return side.replaceChildren(...feedSidebar().filter(Boolean));"));
  assert.ok(app.includes("} else if (m.e === 'feed') {"));
  assert.ok(app.includes('} else if (feedShareOf(m)) {'), 'Karte „Beitrag im Feed“ im Chat');
  const nav = read('renderer/nav.js');
  assert.ok(nav.includes("btn('feed', 'feed', t('feed_title')"));
  // Hochladen und Posten am Computer und im Browser, Bilder des Feeds auf der Platte.
  assert.ok(read('preload.js').includes("feedPost: (args) => ipcRenderer.invoke('feed-post', args)"));
  assert.ok(read('main/main.js').includes("handle('feed-post'"));
  assert.ok(read('web/api.js').includes('feedPost: call('));
});

test('Bilder des Feeds am Computer auf der Platte: nur mit einmaliger Kennung', () => {
  const { CachedRequests } = require('../src/main/files');
  const images = new CachedRequests({ file: () => '' }, { request: async () => ({}) });
  assert.ok(images.ref('feedMedia', { image: 'feed_bbbbbbbb_p1-0123456789ab.jpg' }));
  assert.ok(images.ref('feedMedia', { image: 'feed_bbbbbbbb_p1-0123456789ab_thumb.jpg' }));
  assert.ok(images.ref('feedMedia', { image: 'feed_bbbbbbbb_p1-0123456789ab_link.jpg' }));
  assert.equal(images.ref('feedMedia', { image: 'irgendwas.jpg' }), null);
  assert.equal(images.ref('media', { message: 'm1', image: 'feed_x-0123456789ab.jpg' }), null);
  assert.ok(images.ref('media', { message: 'm1' }), 'andere Anfragen wie bisher');
});

// ------------------------------------------------------------------ Stufe 63: Bearbeiten, GIFs, Zuschneiden, Erwähnungen, Hinweise

test('Stufe 63: Funktionen des Feeds, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 63);
  for (const f of ['feedEdit', 'feedMentions', 'feedGif', 'feedTrim', 'feedNotices']) {
    assert.equal(C.FEATURE_LEVEL[f], 63, f);
    assert.ok(!C.supports(62, f) && C.supports(63, f), f);
  }
  assert.equal(C.REQUEST_LEVEL.feed, 62, '„feed“ bleibt Stufe 62 – edit und mentionable sind Aktionen');
});

test('Stufe 63: Erwähnungen im Text – hervorgehoben, vor Hashtags und Links', () => {
  const text = 'Hallo @Anna B, schau #urlaub https://3dns.eu';
  const parts = F.textParts(text, [{ id: ANNA, start: 6, length: 7 }]);
  assert.deepEqual(parts.map((p) => p.text), ['Hallo ', '@Anna B', ', schau ', '#urlaub', ' ', 'https://3dns.eu']);
  assert.equal(parts[1].mention, ANNA);
  assert.equal(parts[3].tag, 'urlaub');
  assert.equal(parts[5].url, 'https://3dns.eu');
  // Ohne Erwähnungen wie bisher.
  assert.deepEqual(F.textParts(text), F.textParts(text, []));
  // Unbrauchbare Bereiche fallen weg: ohne „@“, hinter dem Text, überlappend, keine Zahl.
  assert.deepEqual(F.mentionRanges('Hi @Anna', [{ id: ANNA, start: 0, length: 2 }, { id: ANNA, start: 3, length: 50 }, { id: ANNA, start: 3, length: 5 }, { id: BEN, start: 4, length: 3 }, { id: BEN, start: '3', length: 5 }]), [{ start: 3, end: 8, mention: ANNA }]);
  // Eine Erwähnung, deren Name ein „#“ enthält, bleibt ganz Erwähnung.
  assert.deepEqual(F.textParts('@Team #eins hier', [{ id: BEN, start: 0, length: 11 }]).map((p) => [p.text, !!p.mention, !!p.tag]), [['@Team #eins', true, false], [' hier', false, false]]);
  assert.equal(F.mentionRanges('@a '.repeat(30), Array.from({ length: 30 }, (_, i) => ({ id: ANNA, start: i * 3, length: 2 }))).length, F.MAX_MENTIONS);
  // Follower aus „mentionable“ als Vorschläge (ich selbst nicht).
  assert.deepEqual(F.mentionPeople([{ key: ANNA, name: 'Anna', avatarId: 'a.jpg' }, { key: BEN, name: 'Ich', mine: true }, { key: 'kurz', name: 'X' }]), [{ id: ANNA, mentionName: 'Anna', name: 'Anna', detail: null, avatarId: 'a.jpg', me: false }]);
});

test('Stufe 63: Bearbeiten – nur eigene, kein Abbild; speichern nur mit Änderung', () => {
  const own = { mine: true, canEdit: true, text: 'Hallo', images: [], video: null, gif: null, boost: null };
  assert.ok(F.canEdit(own));
  assert.ok(!F.canEdit({ ...own, canEdit: false }), 'älteres Handy sagt es nicht');
  assert.ok(!F.canEdit({ ...own, mine: false }));
  assert.ok(!F.canEdit({ ...own, boost: { author: ANNA, id: 'o1' } }));
  assert.ok(!F.canSaveEdit(own, ' Hallo '), 'derselbe Text');
  assert.ok(F.canSaveEdit(own, 'Hallo Welt'));
  assert.ok(!F.canSaveEdit(own, '  '), 'ohne Text bliebe nichts');
  assert.ok(F.canSaveEdit({ ...own, images: [{ id: 'x' }] }, ''), 'mit Foto darf der Text weg');
  assert.ok(F.canSaveEdit({ ...own, gif: { w: 1, h: 1 } }, ''));
  assert.ok(!F.canSaveEdit(own, 'x'.repeat(F.MAX_TEXT + 1)));
  // Derselbe Text, aber eine Erwähnung kam dazu bzw. fiel weg: speicherbar; dieselben Erwähnungen: nicht.
  const withAt = { ...own, text: 'Hi @Anna', mentions: [{ id: ANNA, start: 3, length: 5 }] };
  assert.ok(!F.canSaveEdit(withAt, 'Hi @Anna', [{ id: ANNA, start: 3, length: 5 }]));
  assert.ok(F.canSaveEdit(withAt, 'Hi @Anna', []));
  assert.ok(F.canSaveEdit({ ...withAt, mentions: [] }, 'Hi @Anna', [{ id: ANNA, start: 3, length: 5 }]));
  assert.ok(!F.canSaveEdit(withAt, 'Hi @Anna', null), 'ohne Angabe zählt nur der Text');
});

test('Stufe 63: GIF allein wie ein Video, Zuschnitt nur gültig', () => {
  const gif = { mime: 'image/gif', name: 'a.gif' };
  const png = { mime: 'image/png', name: 'a.png' };
  assert.ok(F.isGif('image/gif') && F.isGif('IMAGE/GIF; x=1') && !F.isGif('image/png') && !F.isGif(null));
  // Mit Stufe 63: das GIF ersetzt alles; ohne: ein Foto wie bisher.
  assert.deepEqual(F.pickMedia({ images: [png], video: null }, [gif, png], true, true), { images: [], video: gif, dropped: 1 });
  assert.deepEqual(F.pickMedia({ images: [], video: null }, [gif], true, false), { images: [gif], video: null, dropped: 0 });
  assert.equal(F.mediaKind({ gif: { w: 1 }, images: [{ id: 't' }], video: null }), 'gif');
  assert.equal(F.mediaKind({ video: { ms: 1 }, images: [] }), 'video');
  assert.equal(F.mediaKind({ images: [{ id: 'a' }] }), 'images');
  assert.equal(F.mediaKind({ images: [] }), null);
  assert.deepEqual(F.trimFields({ startMs: 5000.4, endMs: 11500 }), { trimStartMs: 5000, trimEndMs: 11500 });
  assert.deepEqual(F.trimFields(null), {});
  assert.deepEqual(F.trimFields({ startMs: 5, endMs: 5 }), {});
  assert.deepEqual(F.trimFields({ startMs: 0, endMs: F.MAX_VIDEO_MS + 1 }), {}, 'länger als ein Beitrag sein darf');
});

test('Stufe 63: Hinweise des Feeds als Benachrichtigung', () => {
  const base = { key: ANNA, name: 'Anna', avatarId: null };
  const comment = F.notice({ ...base, kind: 'comment', author: BEN, post: 'p1', text: ' Schön! ' });
  assert.deepEqual(comment, { act: null, title: 'feed_notice_comment', params: { name: 'Anna', emoji: '', count: 0 }, body: 'Schön!', target: { author: BEN, id: 'p1' }, tag: 'feed:comment:p1' });
  // Ohne Vorschau kein Text des Kommentars.
  assert.equal(F.notice({ ...base, kind: 'answer', author: BEN, post: 'p1', text: 'Geheim' }, false).body, '');
  // Reaktion: das Emoji steht im Titel, nicht im Text.
  const reaction = F.notice({ ...base, kind: 'reaction', author: BEN, post: 'p1', text: '👍' });
  assert.deepEqual([reaction.params.emoji, reaction.body], ['👍', '']);
  assert.equal(F.notice({ ...base, kind: 'reaction', author: BEN, post: 'p1', text: null }).params.emoji, F.DEFAULT_REACTION);
  // Mehrere Reaktionen auf denselben Beitrag: „… und 2 weitere haben reagiert“ – nur bei Reaktionen.
  const more = F.notice({ ...base, kind: 'reaction', author: BEN, post: 'p1', text: '👍', others: 2 });
  assert.deepEqual([more.title, more.params.count, more.tag], ['feed_notice_reaction_more', 2, 'feed:reaction:p1']);
  assert.equal(F.notice({ ...base, kind: 'comment', author: BEN, post: 'p1', text: 'a', others: 5 }).title, 'feed_notice_comment');
  // Knöpfe „Gefällt mir“/„Antworten“: am Kommentar von ANNA unter Beitrag p1 – beantwortet wird der Kommentar; ohne item keine.
  const acted = F.notice({ ...base, kind: 'comment', author: BEN, post: 'p1', text: 'a', item: 'c1' });
  assert.deepEqual(acted.act, { like: { author: ANNA, id: 'c1' }, send: { reply: { author: BEN, id: 'p1' }, quote: { author: ANNA, id: 'c1' } } });
  // Erwähnung in einem Beitrag selbst: Er wird kommentiert.
  assert.deepEqual(F.notice({ ...base, kind: 'mention', author: ANNA, post: 'p2', text: 'Hi', item: 'p2' }).act.send, { reply: { author: ANNA, id: 'p2' } });
  assert.equal(F.notice({ ...base, kind: 'comment', author: BEN, post: 'p1', text: 'a' }).act, null);
  assert.equal(F.notice({ ...base, kind: 'reaction', author: BEN, post: 'p1', text: '👍', item: 'c1' }).act, null);
  assert.deepEqual(F.noticeAction({ kind: 'like', like: { author: ANNA, id: 'c1', x: 1 } }), { kind: 'like', like: { author: ANNA, id: 'c1' } });
  assert.deepEqual(F.noticeAction({ kind: 'reply', text: ' Danke ', send: acted.act.send }), { kind: 'reply', text: 'Danke', send: acted.act.send });
  assert.equal(F.noticeAction({ kind: 'reply', text: 'x', send: { reply: { author: 'x', id: 'p1' } } }), null);
  assert.equal(F.noticeAction({ kind: 'like', like: { author: ANNA, id: '../x' } }), null);
  assert.equal(F.noticeAction({ kind: 'poke' }), null);
  // Neuer Follower: kein Beitrag – der Klick öffnet den Feed des Kontos.
  const follow = F.notice({ ...base, kind: 'follow', author: null, post: null, text: null });
  assert.deepEqual([follow.target, follow.tag, follow.body], [{ key: ANNA }, `feed:follow:${ANNA}`, '']);
  assert.equal(F.notice({ ...base, kind: 'mention', author: ANNA, post: 'p2', text: 'Hi @Ich' }).title, 'feed_notice_mention');
  // Folgeanfrage („möchte dir folgen“): wie ein neuer Follower – der Klick öffnet den Feed des Kontos.
  const request = F.notice({ ...base, kind: 'request', author: null, post: null, text: 'x' });
  assert.deepEqual([request.title, request.target, request.body, request.tag], ['feed_notice_request', { key: ANNA }, '', `feed:request:${ANNA}`]);
  // Unbrauchbares: unbekannte Art, kein Konto; ein ungültiger Beitrag führt zum Feed des Kontos.
  assert.equal(F.notice({ ...base, kind: 'poke' }), null);
  assert.equal(F.notice({ kind: 'follow', key: 'kurz' }), null);
  assert.deepEqual(F.notice({ ...base, kind: 'comment', author: BEN, post: '../x', text: 'a' }).target, { key: ANNA });
  assert.deepEqual(F.noticeTarget({ author: BEN, id: 'p1', key: undefined }), { author: BEN, id: 'p1' });
  assert.deepEqual(F.noticeTarget({ key: ANNA }), { key: ANNA });
  assert.equal(F.noticeTarget({ author: 'x', id: 'p1' }), null);
  assert.equal(F.noticeTarget(null), null);
  // Zahl an der Leiste.
  assert.deepEqual([F.freshCount(3), F.freshCount(0), F.freshCount(-2), F.freshCount('x'), F.freshCount(2.7)], [3, 0, 0, 0, 2]);
});

test('Simuliertes Handy (DemoFeed), Stufe 63: Bearbeiten, Erwähnungen, GIF, Zuschnitt, Hinweise', async () => {
  const events = [];
  const handler = demoHandler(null, null, null, (m) => events.push(m));
  const feed = handler.addFeedDemo();
  const own = () => feed.handle({ action: 'post', author: DemoFeed.ME, post: 'p3' }).post;
  assert.deepEqual([own().canEdit, own().editedAt, own().mentions, own().gif], [true, 0, [], null]);
  assert.equal(feed.handle({ action: 'post', author: DemoFeed.LUCAS, post: 'p1' }).post.canEdit, false);
  // Bearbeiten.
  feed.handle({ action: 'edit', post: 'p3', text: ' Neu gefasst ' });
  assert.equal(own().text, 'Neu gefasst');
  assert.ok(own().editedAt > 0);
  assert.equal(events.at(-1).e, 'feed');
  assert.throws(() => feed.handle({ action: 'edit', post: 'p1', text: 'x' }), /nicht gefunden/, 'fremder Beitrag');
  // Die Erwähnungen des neuen Texts gehen mit (nur Follower), ohne Angabe fallen sie weg.
  feed.handle({ action: 'edit', post: 'p3', text: 'Mit @Lucas Brandt', mentions: [{ id: DemoFeed.LUCAS, start: 4, length: 13 }, { id: DemoFeed.MAMA, start: 0, length: 3 }] });
  assert.deepEqual(own().mentions, [{ id: DemoFeed.LUCAS, start: 4, length: 13 }]);
  feed.handle({ action: 'edit', post: 'p3', text: '' });
  assert.equal(own().text, null, 'mit Foto darf der Text weg');
  assert.deepEqual(own().mentions, []);
  assert.throws(() => feed.handle({ action: 'edit', post: 'c1', text: ' ' }), /Kein Text/);
  // Erwähnen lässt sich, wer mir folgt.
  assert.deepEqual(feed.handle({ action: 'mentionable' }).people.map((p) => p.name), ['Lucas Brandt', 'Steven Burghardt']);
  const sent = feed.handle({ action: 'send', text: 'Hi @Lucas Brandt und @Mama', mentions: [{ id: DemoFeed.LUCAS, start: 3, length: 13 }, { id: DemoFeed.MAMA, start: 21, length: 5 }] });
  const withMention = feed.handle({ action: 'post', author: DemoFeed.ME, post: sent.post }).post;
  assert.deepEqual(withMention.mentions, [{ id: DemoFeed.LUCAS, start: 3, length: 13 }], 'Mama folgt mir nicht – bleibt Text');
  assert.equal(F.textParts(withMention.text, withMention.mentions)[1].mention, DemoFeed.LUCAS);
  // GIF: unverändert als Datei, am Beitrag gif statt video – Erwähnungen gehen auch dort mit.
  const bytes = Buffer.from('GIF89a-demo');
  await handler({ t: 'upload', upload: 'upload-gif1', offset: 0, name: 'a.gif', data: bytes.toString('base64') });
  const g = await handler({ t: 'feed', action: 'send', text: '@Lucas Brandt', mentions: [{ id: DemoFeed.LUCAS, start: 0, length: 13 }], uploads: [{ upload: 'upload-gif1', size: bytes.length, mime: 'image/gif' }] });
  const gifPost = feed.handle({ action: 'post', author: DemoFeed.ME, post: g.post }).post;
  assert.deepEqual([gifPost.video, gifPost.gif.size, F.mediaKind(gifPost)], [null, bytes.length, 'gif']);
  assert.deepEqual(gifPost.mentions, [{ id: DemoFeed.LUCAS, start: 0, length: 13 }]);
  assert.equal((await handler({ t: 'fileInfo', feed: `${DemoFeed.ME}/${g.post}` })).mime, 'image/gif');
  // Zuschnitt an einem Video; ohne Video bzw. zu lang: BAD_REQUEST.
  await handler({ t: 'upload', upload: 'upload-vid1', offset: 0, name: 'a.mp4', data: Buffer.from('video').toString('base64') });
  const v = await handler({ t: 'feed', action: 'send', text: 'Clip', uploads: [{ upload: 'upload-vid1', size: 5, mime: 'video/mp4' }], trimStartMs: 1000, trimEndMs: 4000 });
  assert.deepEqual(feed.posts.find((p) => p.id === v.post).trim, { startMs: 1000, endMs: 4000 });
  assert.equal(feed.handle({ action: 'post', author: DemoFeed.ME, post: v.post }).post.video.ms, 3000);
  assert.throws(() => feed.handle({ action: 'send', text: 'x', trimStartMs: 0, trimEndMs: 100 }), /Ungültige Anfrage/);
  // Hinweis.
  feed.notice({ kind: 'comment', key: DemoFeed.LUCAS, author: DemoFeed.ME, post: 'p3', text: 'Stark' });
  assert.deepEqual(events.at(-1), { t: 'event', e: 'feedNotice', kind: 'comment', key: DemoFeed.LUCAS, name: 'Lucas Brandt', avatarId: null, author: DemoFeed.ME, post: 'p3', text: 'Stark', others: 0 });
  assert.equal(F.notice(events.at(-1)).tag, 'feed:comment:p3');
  // Als Stufe 62: nichts davon.
  feed.api = 62;
  assert.equal(own().canEdit, undefined);
  assert.throws(() => feed.handle({ action: 'edit', post: 'p3', text: 'x' }), /Ungültige Anfrage/);
  assert.throws(() => feed.handle({ action: 'mentionable' }), /Ungültige Anfrage/);
  const count = events.length;
  feed.notice({ kind: 'follow', key: DemoFeed.STEVEN });
  assert.equal(events.length, count);
});

test('Oberfläche, Stufe 63: Bearbeiten, GIF, Zuschneiden, Erwähnungen und Hinweise eingebunden', () => {
  const feed = read('renderer/feed.js');
  const html = read('renderer/index.html');
  assert.ok(html.indexOf('mentionsuggest.js') < html.indexOf('"feed.js"'), 'mentionSources vor feed.js');
  assert.ok(html.indexOf('videotrim.js') < html.indexOf('"feed.js"'));
  assert.ok(feed.includes("MeshFeed.canEdit(p) && canUse('feedEdit')"));
  assert.ok(feed.includes("feedRpc('edit', { post: edit.id, text: next.text, ...(mentionsOn ? { mentions: next.mentions } : {}) })"));
  assert.ok(feed.includes("mentionSources.set(FEED_MENTIONS, () => feedRpc('mentionable')"));
  assert.ok(feed.includes('trimEditor(stage, file.url, { start: range, maxMs: MeshFeed.MAX_VIDEO_MS })'));
  assert.ok(feed.includes("MeshFeed.pickMedia(media, list, true, canUse('feedGif'))"));
  assert.ok(feed.includes('p.gif ? feedGifEl(p, inProfile) : p.video ? feedVideoEl(p, inProfile) : feedImagesEl(p, inProfile)'));
  const app = read('renderer/app.js');
  assert.ok(app.includes("} else if (m.e === 'feedNotice') {"));
  assert.ok(app.includes('api.onOpenFeed?.((v) => openFeedTarget(v));'));
  // Zahl statt Punkt an der Leiste.
  assert.ok(read('renderer/nav.js').includes("badge: section !== 'feed' ? MeshFeed.freshCount(FEED.fresh) : 0"));
  // Benachrichtigung und ihr Klick am Computer und im Browser; mentions und Zuschnitt gehen beim Posten mit.
  assert.ok(read('preload.js').includes("onOpenFeed: on('open-feed')"));
  const main = read('main/main.js');
  assert.ok(main.includes("win.webContents.send('open-feed', target)"));
  assert.ok(main.includes('const more = { ...mentionsOf({ mentions }), ...trimOf({ trimStartMs, trimEndMs }), ...feedPollOf(poll) };'));
  const web = read('web/api.js');
  assert.ok(web.includes("onOpenFeed: on('openFeed')") && web.includes("c.emit('openFeed', target)"));
  assert.ok(web.includes('const more = { ...mentionsOf({ mentions }), ...trimOf({ trimStartMs, trimEndMs }), ...feedPollOf(poll) };'));
  // Texte der Hinweise auf Englisch und Deutsch.
  const i18n = read('renderer/i18n.js');
  for (const kind of ['follow', 'request', 'accepted', 'comment', 'answer', 'reaction', 'reaction_more', 'mention']) assert.equal(i18n.split(`\n    feed_notice_${kind}: `).length, 3, kind);
  // Vorschläge aus einer anderen Quelle als den Mitgliedern eines Chats – dort ohne „@alle“.
  const suggest = read('renderer/mentionsuggest.js');
  assert.ok(suggest.includes('const mentionSources = new Map();') && suggest.includes('!mentionSources.has(chat)'));
});

// ---------------------------------------------------------------- Stufe 64

test('Stufe 64: Funktionen des Feeds, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 64);
  for (const f of ['feedRequests', 'feedFollowLink', 'feedSearch', 'feedSettings', 'feedBoostComment', 'feedDraft', 'feedBlock', 'feedInlineVideo']) {
    assert.equal(C.FEATURE_LEVEL[f], 64, f);
    assert.ok(!C.supports(63, f), f);
    assert.ok(C.supports(64, f), f);
  }
  assert.equal(C.REQUEST_LEVEL.feed, 62, 'weiter die Anfrage „feed“ – nur neue Aktionen und Felder');
});

test('Stufe 64: Suchtext, Folge-Anfragen, Teilen mit Kommentar, Entwurf', () => {
  assert.equal(F.searchQuery('  See  '), 'See');
  assert.equal(F.searchQuery('   '), null);
  assert.equal(F.searchQuery(null), null);
  assert.equal(F.searchQuery('x'.repeat(300)).length, F.MAX_QUERY);
  // Anfragen: neueste zuerst; wer schon folgt bzw. kein Konto ist, fällt weg. Darunter die Follower ohne sie.
  const view = {
    requests: [{ key: ANNA, name: 'Anna', requestAt: 5 }, { key: BEN, name: 'Ben', requestAt: 9 }, { key: 'kurz', requestAt: 99 }, { key: 'd'.repeat(64), follower: true, requestAt: 50 }, null],
    followers: [{ key: 'e'.repeat(64) }, { key: ANNA }],
  };
  assert.deepEqual(F.requestsOf(view).map((p) => p.key), [BEN, ANNA]);
  assert.deepEqual(F.followersWithoutRequests(view).map((p) => p.key), ['e'.repeat(64)]);
  assert.deepEqual(F.requestsOf({}), []);
  assert.deepEqual(F.requestsOf(null), []);
  // Teilen mit Kommentar: nur mit Text ein Feld.
  assert.deepEqual(F.boostFields('  Lest das!  '), { comment: 'Lest das!' });
  assert.deepEqual(F.boostFields('   '), {});
  assert.deepEqual(F.boostFields(undefined), {});
  assert.equal(F.boostFields('x'.repeat(5000)).comment.length, F.MAX_TEXT);
  // Entwurf: nur Leerraum = keiner; sonst unverändert bis zur Höchstlänge.
  assert.equal(F.draftText('  \n '), '');
  assert.equal(F.draftText(' Hallo '), ' Hallo ');
  assert.equal(F.draftText('x'.repeat(5000)).length, F.MAX_TEXT);
  assert.equal(F.draftText(null), '');
});

test('Stufe 64: Video läuft nur fertig geladen, mit „automatisch abspielen“ und bis zur Höchstgröße in der Karte', () => {
  const p = { video: { ms: 4000, ready: true, size: 1000 } };
  assert.equal(F.inlineVideo(p, true), true);
  assert.equal(F.inlineVideo(p, false), false);
  assert.equal(F.inlineVideo(p, undefined), false, 'ältere Handys nennen autoplay nicht');
  assert.equal(F.inlineVideo({ video: { ready: false, size: 1000 } }, true), false);
  assert.equal(F.inlineVideo({ video: { ready: true } }, true), false, 'unbekannte Größe');
  assert.equal(F.inlineVideo({ video: { ready: true, size: F.VIDEO_INLINE_MAX + 1 } }, true), false);
  assert.equal(F.inlineVideo({ video: { ready: true, size: F.VIDEO_INLINE_MAX } }, true), true);
  assert.equal(F.inlineVideo({ video: { ready: true, size: 5 }, gif: { size: 5 } }, true), false);
  assert.equal(F.inlineVideo({ images: [] }, true), false);
});

test('Stufe 64: Einstellungen des Feeds und „Folge mir“-Link', () => {
  const prefs = F.prefsOf({ prefs: { keepDays: 30, autoplayVideos: false, notifyReactions: false }, keepChoices: [30, 90, 365, 0], policy: 'approve' });
  assert.deepEqual(prefs, { keepDays: 30, keepChoices: [30, 90, 365, 0], policy: 'approve', autoplayVideos: false, notifyFollowers: true, notifyComments: true, notifyReactions: false, notifyMentions: true, hqPhotos: false, autoFollowContacts: null });
  // Unbekanntes fällt auf die Vorgaben der App zurück.
  assert.deepEqual(F.prefsOf({ prefs: { keepDays: 7 }, policy: 'x' }), { keepDays: 90, keepChoices: [30, 90, 365, 0], policy: 'everyone', autoplayVideos: true, notifyFollowers: true, notifyComments: true, notifyReactions: true, notifyMentions: true, hqPhotos: false, autoFollowContacts: null });
  assert.deepEqual(F.prefsPatch('keepDays', 0), { keepDays: 0 });
  assert.equal(F.prefsPatch('keepDays', 7), null);
  assert.deepEqual(F.prefsPatch('notifyMentions', false), { notifyMentions: false });
  assert.equal(F.prefsPatch('notifyMentions', 'nein'), null);
  assert.equal(F.prefsPatch('policy', 'everyone'), null, '„Wer darf mir folgen“ bleibt die Aktion „policy“');
  // Link: nur die Kontaktkarte mit f=1.
  assert.equal(F.followLink(' meshup://add?k=abc_-1&n=Anna%20B&r=node.example%3A4433&f=1 '), 'meshup://add?k=abc_-1&n=Anna%20B&r=node.example%3A4433&f=1');
  assert.equal(F.followLink('meshup://add?k=abc&n=Anna'), null, 'ohne f=1 kein „Folge mir“');
  assert.equal(F.followLink('https://example.org/?f=1'), null);
  assert.equal(F.followLink('meshup://add?k=a b&f=1'), null);
  assert.equal(F.followLink(null), null);
});

test('Simuliertes Handy (DemoFeed), Stufe 64: Anfragen, Suche, Einstellungen, Kommentar beim Teilen, Entwurf, Blockieren', () => {
  const events = [];
  const feed = new DemoFeed({ emit: (m) => events.push(m), uploads: new Map(), profile: { name: 'Anna' }, chats: [], share: () => {} });
  const { LUCAS, NORA, STEVEN, ME } = DemoFeed;
  // Folge-Anfrage trifft ein: Hinweis, Zahl an der Zeitleiste, Liste unter „people“.
  feed.request(NORA, 1000);
  assert.ok(events.some((e) => e.e === 'feedNotice' && e.kind === 'request' && e.key === NORA));
  assert.equal(feed.handle({ action: 'timeline', limit: 1 }).requests, 1);
  let people = feed.handle({ action: 'people' });
  assert.deepEqual(F.requestsOf(people).map((p) => [p.key, p.name, p.requestAt]), [[NORA, 'Nora Lindqvist', 1000]]);
  assert.ok(!people.followers.some((p) => p.key === NORA), 'noch kein Follower');
  assert.equal(feed.handle({ action: 'author', key: ME }).requests, 1);
  assert.throws(() => feed.handle({ action: 'answerRequest', key: NORA }), /Ungültige Anfrage/);
  feed.handle({ action: 'answerRequest', key: NORA, accept: true });
  people = feed.handle({ action: 'people' });
  assert.deepEqual(people.requests, []);
  assert.ok(people.followers.some((p) => p.key === NORA && p.requestAt === 0));
  // Ablehnen: weder Anfrage noch Follower.
  feed.handle({ action: 'removeFollower', key: STEVEN });
  feed.request(STEVEN, 2000);
  feed.handle({ action: 'answerRequest', key: STEVEN, accept: false });
  people = feed.handle({ action: 'people' });
  assert.ok(!people.requests.length && !people.followers.some((p) => p.key === STEVEN));
  // Suche im Text, auch zusammen mit einem Hashtag; blättern bleibt.
  assert.deepEqual(feed.handle({ action: 'timeline', query: ' steg ' }).posts.map((p) => p.id), ['p2']);
  assert.deepEqual(feed.handle({ action: 'timeline', query: 'URLAUB', tag: 'schweden' }).posts.map((p) => p.id), ['p1']);
  assert.equal(feed.handle({ action: 'timeline', query: 'gibtesnicht' }).posts.length, 0);
  const older = feed.handle({ action: 'timeline', query: 'Älterer Beitrag', limit: 30 });
  assert.equal(older.posts.length, 30);
  assert.equal(older.more, true);
  assert.equal(feed.handle({ action: 'timeline', query: 'Älterer Beitrag', limit: 30, ...F.cursorOf(older.posts) }).posts.length, 4);
  // „Folge mir“-Link.
  assert.ok(F.followLink(feed.handle({ action: 'followLink' }).link));
  // Einstellungen lesen und ändern; Unsinn wird abgewiesen.
  assert.equal(F.prefsOf(feed.handle({ action: 'prefs' })).keepDays, 90);
  const set = feed.handle({ action: 'setPrefs', keepDays: 365, autoplayVideos: false });
  assert.equal(set.prefs.keepDays, 365);
  assert.equal(set.prefs.autoplayVideos, false);
  assert.equal(set.prefs.notifyComments, true);
  assert.equal(feed.handle({ action: 'timeline', limit: 1 }).autoplay, false);
  assert.throws(() => feed.handle({ action: 'setPrefs', keepDays: 7 }), /Ungültige Anfrage/);
  assert.throws(() => feed.handle({ action: 'setPrefs', notifyMentions: 'ja' }), /Ungültige Anfrage/);
  // Video: das Beispiel gilt als noch nicht geladen, hat aber eine Größe.
  const video = feed.handle({ action: 'post', author: LUCAS, post: 'p2' }).post.video;
  assert.equal(video.ready, false);
  assert.ok(video.size > 0);
  // Teilen mit Kommentar: am Abbild steht der Text des Teilenden, der Text bleibt der des Originals.
  const id = feed.handle({ action: 'boost', author: LUCAS, post: 'p1', comment: '  Lest das! ' }).post;
  const boosted = feed.handle({ action: 'post', author: ME, post: id }).post;
  assert.equal(boosted.comment, 'Lest das!');
  assert.match(boosted.text, /^Drei Tage am See/);
  assert.equal(feed.handle({ action: 'post', author: LUCAS, post: 'p1' }).post.comment, null);
  // Entwurf: derselbe wie am Handy.
  assert.equal(feed.handle({ action: 'draft' }).text, '');
  feed.handle({ action: 'saveDraft', text: 'Angefangen …' });
  assert.equal(feed.handle({ action: 'draft' }).text, 'Angefangen …');
  feed.handle({ action: 'saveDraft', text: '  ' });
  assert.equal(feed.handle({ action: 'draft' }).text, '');
  // Blockieren: folgt nicht mehr, Beiträge und Kommentare sind weg; das eigene Konto geht nicht.
  assert.throws(() => feed.handle({ action: 'block', key: ME }), /nicht möglich/);
  const before = feed.handle({ action: 'post', author: ME, post: 'p3' });
  assert.equal(before.replies.length, 1);
  feed.handle({ action: 'block', key: STEVEN });
  assert.equal(feed.handle({ action: 'post', author: ME, post: 'p3' }).replies.length, 0);
  assert.equal(feed.handle({ action: 'post', author: ME, post: 'p3' }).post.replies, 0);
  feed.handle({ action: 'block', key: LUCAS });
  people = feed.handle({ action: 'people' });
  assert.ok(![...people.following, ...people.followers, ...people.suggestions].some((p) => p.key === LUCAS));
  assert.ok(!feed.handle({ action: 'timeline', limit: 100 }).posts.some((p) => p.author === LUCAS));
  // Ältere Handy-App (Stufe 63): nichts davon – die neuen Aktionen sind unbekannt, die neuen Felder fehlen.
  feed.api = 63;
  for (const action of ['answerRequest', 'followLink', 'prefs', 'setPrefs', 'draft', 'saveDraft', 'block']) assert.throws(() => feed.handle({ action, key: NORA, accept: true }), /Ungültige Anfrage/, action);
  const old = feed.handle({ action: 'timeline', query: 'gibtesnicht' });
  assert.ok(old.posts.length > 0, 'query wird überlesen');
  assert.equal(old.requests, undefined);
  assert.equal(old.autoplay, undefined);
  assert.equal(feed.handle({ action: 'people' }).requests, undefined);
  assert.equal(feed.handle({ action: 'post', author: ME, post: id }).post.comment, undefined);
});

test('Oberfläche, Stufe 64: Anfragen, Link, Suche, Einstellungen, Kommentar, Entwurf, Blockieren, Video in der Karte', () => {
  const feed = read('renderer/feed.js');
  // Jede Neuerung hängt an ihrer Funktion – ältere Handys bekommen sie nicht angeboten.
  assert.ok(feed.includes("const requests = canUse('feedRequests') ? MeshFeed.requestsOf(view) : [];"));
  assert.ok(feed.includes("feedRpc('answerRequest', { key: p.key, accept })"));
  assert.ok(feed.includes("canUse('feedFollowLink') ? h('button', { class: 'feed-text-btn feed-link-btn'"));
  assert.ok(feed.includes("MeshFeed.followLink((await feedRpc('followLink')).link)"));
  assert.ok(feed.includes("...(FEED.query && canUse('feedSearch') ? { query: FEED.query } : {})"));
  assert.ok(feed.includes("if (!canUse('feedSearch')) return null;"));
  assert.ok(feed.includes("canUse('feedSettings') ? h('button', { class: 'icon-btn feed-settings-btn'"));
  assert.ok(feed.includes("feedRpc('setPrefs', patch)"));
  assert.ok(feed.includes("const withComment = canUse('feedBoostComment');"));
  assert.ok(feed.includes("feedRpc('boost', { author: p.author, post: p.id, ...(input ? MeshFeed.boostFields(input.value) : {}) })"));
  assert.ok(feed.includes("p.boost && p.comment ? h('div', { class: 'feed-boost-comment' }, feedTextEl(p.comment)) : null"));
  assert.ok(feed.includes("const drafting = !edit && !reply && !plan && !text && !files.length && canUse('feedDraft');"));
  assert.ok(feed.includes("feedRpc('saveDraft', { text: next })") && feed.includes("feedRpc('draft')"));
  assert.ok(feed.includes("!comment && !p.mine && canUse('feedBlock') ? item(t('feed_block', { name: p.name }), () => feedBlockDialog(p), true) : null"));
  assert.ok(feed.includes("feedRpc('block', { key: p.author })"));
  assert.ok(feed.includes("if (!canUse('feedInlineVideo')) return;") && feed.includes("if (mode === 'none') return;"));
  // Ausblenden steht weiter am Beitrag.
  assert.ok(feed.includes("!comment && !p.mine ? item(t('feed_mute', { name: p.name }), () => feedMute(p.author, true)) : null"));
  // Das Video in der Karte ist stumm und läuft in Schleife.
  assert.ok(feed.includes('video.muted = true;') && feed.includes('loop: true'));
  // QR-Code zum Link am Computer und im Browser.
  assert.ok(read('preload.js').includes("textQr: (text) => ipcRenderer.invoke('text-qr', text)"));
  assert.ok(read('main/main.js').includes("handle('text-qr'"));
  assert.ok(read('web/api.js').includes('textQr: call(async (text) => {'));
  // Texte auf Englisch und Deutsch.
  const i18n = read('renderer/i18n.js');
  for (const key of ['feed_request_wants', 'feed_request_accept', 'feed_request_decline', 'feed_follow_link', 'feed_follow_link_hint', 'feed_search_hint', 'feed_search_empty', 'feed_settings', 'feed_keep_title', 'feed_keep_days', 'feed_keep_forever', 'feed_autoplay', 'feed_notify_followers', 'feed_notify_comments', 'feed_notify_reactions', 'feed_notify_mentions', 'feed_boost_comment', 'feed_block', 'feed_block_confirm', 'feed_block_action', 'feed_draft_saved', 'feed_video_muted', 'feed_policy_approve_here']) {
    assert.equal(i18n.split(`\n    ${key}: `).length, 3, key);
  }
});

// ---------------------------------------------------------------- Stufe 65

test('Stufe 65: Funktionen des Feeds, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 65);
  for (const f of ['feedPolls', 'feedSchedule', 'feedHqPhotos']) {
    assert.equal(C.FEATURE_LEVEL[f], 65, f);
    assert.ok(!C.supports(64, f), f);
    assert.ok(C.supports(65, f), f);
  }
  assert.equal(C.REQUEST_LEVEL.feed, 62, 'weiter die Anfrage „feed“ – nur neue Aktionen und Felder');
});

test('Stufe 65: Umfrage – Zeilen, Abstimmen, Zurücknehmen, Ende, Antworten im Dialog', () => {
  const now = 1_800_000_000_000;
  const p = { author: ANNA, id: 'p1', poll: { options: ['See', 'Berge', 'Stadt'], counts: [3, 0, 1], total: 4, myVote: 2, endsAt: now + 1000, ended: false } };
  const poll = F.pollOf(p, now);
  // Ein Handy mit Stufe 65 nennt nichts von der Mehrfachauswahl: eine Einfachauswahl, die Abstimmenden sind die Summe.
  assert.deepEqual(poll, { options: ['See', 'Berge', 'Stadt'], counts: [3, 0, 1], total: 4, myVote: 2, endsAt: now + 1000, ended: false, multi: false, myVotes: [2], voters: 4, closedAt: 0, own: false });
  assert.deepEqual(F.pollRows(poll), [
    { text: 'See', count: 3, percent: 75, mine: false },
    { text: 'Berge', count: 0, percent: 0, mine: false },
    { text: 'Stadt', count: 1, percent: 25, mine: true },
  ]);
  // Eine andere Antwort ersetzt die bisherige, dieselbe noch einmal nimmt sie zurück.
  assert.equal(F.voteChoice(poll, 0), 0);
  assert.equal(F.voteChoice(poll, 2), null);
  assert.equal(F.voteChoice(poll, 3), undefined);
  assert.deepEqual(F.pollOf(F.withVote(p, 0, now), now).counts, [4, 0, 0]);
  assert.equal(F.pollOf(F.withVote(p, 0, now), now).myVote, 0);
  const none = F.pollOf(F.withVote(p, null, now), now);
  assert.deepEqual([none.counts, none.total, none.myVote], [[3, 0, 0], 3, -1]);
  // Ohne Stimmen: 0 %, keine Division durch null.
  assert.deepEqual(F.pollRows(F.pollOf({ poll: { options: ['A', 'B'] } }, now)).map((r) => r.percent), [0, 0]);
  // Beendet: laut Handy oder nach dessen Ende – dann geht nichts mehr; ohne Ende nie.
  assert.equal(F.pollOf(p, now + 1000).ended, true);
  assert.equal(F.pollOf({ poll: { ...p.poll, ended: true } }, now).ended, true);
  assert.equal(F.voteChoice(F.pollOf(p, now + 1000), 0), undefined);
  assert.equal(F.pollOf({ poll: { ...p.poll, endsAt: 0 } }, now * 2).ended, false);
  // Unbrauchbar: keine bzw. zu wenige Antworten; Unsinn in Zahlen und Stimme wird geglättet.
  assert.equal(F.pollOf({ poll: null }), null);
  assert.equal(F.pollOf({ poll: { options: ['Nur eine'] } }), null);
  assert.equal(F.pollOf({ text: 'ohne' }), null);
  const odd = F.pollOf({ poll: { options: ['A', 'B'], counts: [-3, 'x'], myVote: 9 } }, now);
  assert.deepEqual([odd.counts, odd.myVote], [[0, 0], -1]);
  assert.equal(F.withVote({ text: 'ohne' }, 0).poll, undefined);
  // Antworten aus dem Dialog wie Feeds.newPoll.
  assert.deepEqual(F.pollOptions([' Ja ', '', 'Nein\nvielleicht', '   ']), ['Ja', 'Nein vielleicht']);
  assert.equal(F.pollOptions(['Ja', ' ']), null);
  assert.equal(F.pollOptions(['1', '2', '3', '4', '5', '6', '7']), null);
  assert.equal(F.pollOptions(['x'.repeat(200), 'y'])[0].length, F.POLL_OPTION_MAX);
  assert.deepEqual(F.pollFields(['Ja', 'Nein'], 3), { poll: { options: ['Ja', 'Nein'], days: 3 } });
  assert.deepEqual(F.pollFields(['Ja', 'Nein'], 2), { poll: { options: ['Ja', 'Nein'], days: 0 } }, 'fremde Laufzeit: ohne Ende');
  assert.deepEqual(F.pollFields(['Ja'], 3), {});
  assert.deepEqual([...F.POLL_DAYS], [1, 3, 7, 0]);
  // Die Frage ist der Text: ohne ihn keine Umfrage.
  assert.equal(F.canPostPoll('Wohin?', ['See', 'Berge']), true);
  assert.equal(F.canPostPoll('  ', ['See', 'Berge']), false);
  assert.equal(F.canPostPoll('Wohin?', ['See']), false);
});

test('Stufe 65: geplante Beiträge – Schnellwahl, Zeitpunkt, Liste', () => {
  const noon = new Date(2026, 10, 29, 12, 0, 0).getTime();
  const choices = F.scheduleChoices(noon);
  assert.deepEqual(choices.map((c) => c.key), ['hour', 'tonight', 'tomorrow', 'day']);
  assert.equal(choices[0].at, noon + 3600000);
  assert.equal(new Date(choices[1].at).getHours(), 20);
  assert.equal(new Date(choices[1].at).getDate(), 29);
  assert.equal(new Date(choices[2].at).getHours(), 8);
  assert.equal(new Date(choices[2].at).getDate(), 30);
  assert.equal(choices[3].at, noon + 24 * 3600000);
  // Nach 20 Uhr gibt es „heute um 20 Uhr“ nicht mehr.
  const late = new Date(2026, 10, 29, 21, 30, 0).getTime();
  assert.deepEqual(F.scheduleChoices(late).map((c) => c.key), ['hour', 'tomorrow', 'day']);
  assert.ok(F.scheduleChoices(late).every((c) => c.at > late));
  // Zeitpunkt: in der Zukunft, höchstens ein Jahr hin.
  assert.equal(F.validScheduleTime(noon + 60000, noon), true);
  assert.equal(F.validScheduleTime(noon, noon), false);
  assert.equal(F.validScheduleTime(noon + 400 * 86400000, noon), false);
  assert.equal(F.validScheduleTime(NaN, noon), false);
  // Liste: nur Brauchbares, der nächste zuerst.
  const list = F.scheduledOf({
    scheduled: [
      { id: 's2', at: 2000, text: 'Später', images: 2, video: false, gif: false, poll: ['Ja', 'Nein'], thumbId: 'thumb-s2.jpg', failed: false },
      { id: 's1', at: 1000, text: '', images: 0, video: true, gif: false, poll: [], thumbId: null, failed: true },
      { id: '../x', at: 5 },
      { id: 's3' },
      null,
    ],
  });
  assert.deepEqual(list.map((s) => s.id), ['s1', 's2']);
  assert.deepEqual(list[1], { id: 's2', at: 2000, text: 'Später', images: 2, video: false, gif: false, poll: ['Ja', 'Nein'], thumbId: 'thumb-s2.jpg', failed: false, pollDays: 0, pollMulti: false, mentions: [], trim: null });
  assert.deepEqual(F.scheduledParts(list[1]), [{ kind: 'photos', count: 2 }, { kind: 'poll', count: 2 }]);
  assert.deepEqual(F.scheduledParts(list[0]), [{ kind: 'video', count: 1 }]);
  assert.deepEqual(F.scheduledParts({ images: 1 }), [{ kind: 'photo', count: 1 }]);
  assert.deepEqual(F.scheduledParts({ gif: true, images: 0 }), [{ kind: 'gif', count: 1 }]);
  assert.deepEqual(F.scheduledParts({ images: 0, poll: [] }), []);
  assert.deepEqual(F.scheduledOf({}), []);
  assert.deepEqual(F.scheduledOf({ scheduled: null }), []);
});

test('Stufe 65: Fotos in hoher Qualität – Schalter, volle Datei, Vorschau', () => {
  assert.equal(F.prefsOf({ prefs: { hqPhotos: true } }).hqPhotos, true);
  assert.equal(F.prefsOf({ prefs: {} }).hqPhotos, false, 'Vorgabe aus – auch bei einem Handy vor Stufe 65');
  assert.deepEqual(F.prefsPatch('hqPhotos', true), { hqPhotos: true });
  // „Kontakten automatisch folgen“: null, solange das Handy den Schalter nicht kennt.
  assert.equal(F.prefsOf({ prefs: { autoFollowContacts: false } }).autoFollowContacts, false);
  assert.deepEqual(F.prefsPatch('autoFollowContacts', false), { autoFollowContacts: false });
  assert.equal(F.prefsPatch('hqPhotos', 'ja'), null);
  const p = { author: ANNA, id: 'p1', images: [{ id: 'a', full: { ready: true, size: 2_000_000 } }, { id: 'b', full: { ready: false, size: 3_000_000 } }, { id: 'c', full: null }, { id: 'd' }] };
  assert.deepEqual(F.fullPhoto(p.images[0]), { ready: true, size: 2_000_000 });
  assert.deepEqual(F.fullPhoto(p.images[1]), { ready: false, size: 3_000_000 });
  assert.equal(F.fullPhoto(p.images[2]), null);
  assert.equal(F.fullPhoto(p.images[3]), null);
  assert.deepEqual(p.images.map((img) => F.photoPending(img)), [false, true, false, false]);
  assert.deepEqual(p.images.map((img) => F.inlinePhoto(img)), [true, false, false, false]);
  assert.equal(F.inlinePhoto({ full: { ready: true, size: F.PHOTO_INLINE_MAX + 1 } }), false, 'große Dateien erst im Vollbild');
  assert.deepEqual(F.photoRef(p, 1), { feed: `${ANNA}/p1`, photo: 1 });
});

test('Simuliertes Handy (DemoFeed), Stufe 65: Umfrage, Planen, Fotos in hoher Qualität', async () => {
  const handler = demoHandler();
  const feed = handler.addFeedDemo();
  const { LUCAS, ME } = DemoFeed;
  const events = [];
  feed.emit = (m) => events.push(m);
  // Umfrage anlegen: nur mit Text, nicht an einem Kommentar, 2 bis 6 Antworten, Laufzeit aus der Auswahl.
  assert.throws(() => feed.handle({ action: 'send', text: '', poll: { options: ['Ja', 'Nein'], days: 1 } }), /Kein Text/);
  assert.throws(() => feed.handle({ action: 'send', text: 'Frage', poll: { options: ['Ja'], days: 1 } }), /Ungültige Anfrage/);
  assert.throws(() => feed.handle({ action: 'send', text: 'Frage', poll: { options: ['Ja', 'Nein'], days: 2 } }), /Ungültige Anfrage/);
  assert.throws(() => feed.handle({ action: 'send', text: 'Frage', reply: { author: LUCAS, id: 'p1' }, poll: { options: ['Ja', 'Nein'], days: 1 } }), /Ungültige Anfrage/);
  const before = Date.now();
  const id = feed.handle({ action: 'send', text: 'Wohin nächstes Jahr?', ...F.pollFields(['See ', '', 'Berge'], 3) }).post;
  let post = feed.handle({ action: 'post', author: ME, post: id }).post;
  assert.deepEqual(post.poll.options, ['See', 'Berge']);
  assert.deepEqual([post.poll.counts, post.poll.total, post.poll.myVote, post.poll.ended], [[0, 0], 0, -1, false]);
  assert.ok(post.poll.endsAt >= before + 3 * 86400000);
  // Abstimmen, ändern, zurücknehmen – am eigenen Beitrag und an einem fremden; Unsinn wird abgewiesen.
  feed.arrive({ author: LUCAS, id: 'poll1', text: 'Grillen am Samstag?', poll: { options: ['Ja', 'Nein', 'Vielleicht'], counts: [2, 1, 0], endsAt: 0, myVote: -1 } });
  assert.deepEqual(feed.handle({ action: 'vote', author: LUCAS, post: 'poll1', option: 1 }), { changed: true });
  assert.deepEqual(F.pollOf(feed.handle({ action: 'post', author: LUCAS, post: 'poll1' }).post).counts, [2, 2, 0]);
  assert.deepEqual(feed.handle({ action: 'vote', author: LUCAS, post: 'poll1', option: 1 }), { changed: false }, 'dieselbe Antwort ändert nichts');
  feed.handle({ action: 'vote', author: LUCAS, post: 'poll1', option: 0 });
  post = feed.handle({ action: 'post', author: LUCAS, post: 'poll1' }).post;
  assert.deepEqual([post.poll.counts, post.poll.myVote], [[3, 1, 0], 0]);
  feed.handle({ action: 'vote', author: LUCAS, post: 'poll1', option: null });
  post = feed.handle({ action: 'post', author: LUCAS, post: 'poll1' }).post;
  assert.deepEqual([post.poll.counts, post.poll.myVote], [[2, 1, 0], -1]);
  assert.throws(() => feed.handle({ action: 'vote', author: LUCAS, post: 'poll1', option: 3 }), /Ungültige Anfrage/);
  assert.throws(() => feed.handle({ action: 'vote', author: LUCAS, post: 'poll1', option: '1' }), /Ungültige Anfrage/);
  assert.throws(() => feed.handle({ action: 'vote', author: LUCAS, post: 'p1', option: 0 }), /nicht möglich/);
  // Geteiltes Abbild: trägt die Umfrage mit, die Stimme daran gilt dem Original.
  const boost = feed.handle({ action: 'boost', author: LUCAS, post: 'poll1' }).post;
  feed.handle({ action: 'vote', author: ME, post: boost, option: 2 });
  assert.equal(feed.handle({ action: 'post', author: LUCAS, post: 'poll1' }).post.poll.myVote, 2);
  assert.deepEqual(feed.handle({ action: 'post', author: ME, post: boost }).post.poll.counts, [2, 1, 1]);
  // Beendet: Es ändert sich nichts mehr.
  feed.arrive({ author: LUCAS, id: 'poll2', text: 'Vorbei', poll: { options: ['A', 'B'], counts: [1, 0], endsAt: Date.now() - 1000, myVote: -1 } });
  assert.equal(feed.handle({ action: 'post', author: LUCAS, post: 'poll2' }).post.poll.ended, true);
  assert.deepEqual(feed.handle({ action: 'vote', author: LUCAS, post: 'poll2', option: 0 }), { changed: false });

  // Planen: Zeitpunkt in der Zukunft, Text bzw. Fotos, Umfrage; die Liste steht auch am eigenen Feed.
  assert.throws(() => feed.handle({ action: 'schedule', text: 'Zu spät', at: Date.now() - 1000 }), /Zukunft/);
  assert.throws(() => feed.handle({ action: 'schedule', text: 'Zu weit', at: Date.now() + 400 * 86400000 }), /Zukunft/);
  assert.throws(() => feed.handle({ action: 'schedule', text: ' ', at: Date.now() + 60000 }), /Kein Text/);
  assert.throws(() => feed.handle({ action: 'schedule', text: 'x', at: Date.now() + 60000, reply: { author: LUCAS, id: 'p1' } }), /Ungültige Anfrage/);
  const at = Date.now() + 3600000;
  const s1 = feed.handle({ action: 'schedule', text: 'Später mit Umfrage', at, poll: { options: ['Ja', 'Nein'], days: 7 } }).scheduled;
  for (const up of ['upload-s001', 'upload-s002']) await handler({ t: 'upload', upload: up, offset: 0, name: `${up}.png`, data: Buffer.from('bild').toString('base64') });
  const s2 = (await handler({ t: 'feed', action: 'schedule', text: '', at: at - 60000, uploads: [{ upload: 'upload-s001', size: 4 }, { upload: 'upload-s002', size: 4 }] })).scheduled;
  let planned = F.scheduledOf(feed.handle({ action: 'scheduled' }));
  assert.deepEqual(planned.map((s) => s.id), [s2, s1], 'der nächste zuerst');
  assert.deepEqual(F.scheduledParts(planned[0]), [{ kind: 'photos', count: 2 }]);
  assert.deepEqual(F.scheduledParts(planned[1]), [{ kind: 'poll', count: 2 }]);
  assert.ok(planned[0].thumbId, 'Vorschaubild des ersten Fotos');
  assert.equal((await handler({ t: 'feedMedia', image: planned[0].thumbId })).data, Buffer.from('bild').toString('base64'));
  assert.equal(feed.handle({ action: 'scheduled' }).exactAlarms, true);
  assert.deepEqual(F.scheduledOf(feed.handle({ action: 'author', key: ME })).map((s) => s.id), [s2, s1]);
  assert.equal(feed.handle({ action: 'author', key: LUCAS }).scheduled, null);
  assert.ok(!feed.handle({ action: 'timeline', limit: 100 }).posts.some((p) => p.text === 'Später mit Umfrage'), 'noch nicht gepostet');
  // „Jetzt posten“: Der Beitrag steht im Feed (die Laufzeit der Umfrage zählt ab jetzt), die Zeile ist weg.
  feed.handle({ action: 'postScheduled', scheduled: s1 });
  const posted = feed.handle({ action: 'timeline', limit: 100 }).posts.find((p) => p.text === 'Später mit Umfrage');
  assert.deepEqual(posted.poll.options, ['Ja', 'Nein']);
  assert.ok(posted.poll.endsAt > Date.now() + 6 * 86400000);
  assert.throws(() => feed.handle({ action: 'postScheduled', scheduled: s1 }), /fehlgeschlagen/);
  // Löschen; der Wecker postet Fälliges.
  feed.handle({ action: 'cancelScheduled', scheduled: s2 });
  assert.deepEqual(feed.handle({ action: 'scheduled' }).scheduled, []);
  await assert.rejects(async () => handler({ t: 'feedMedia', image: planned[0].thumbId }), /nicht gefunden/);
  feed.handle({ action: 'schedule', text: 'Vom Wecker', at: Date.now() + 5000 });
  assert.equal(feed.runDue(Date.now() + 1000), 0);
  assert.equal(feed.runDue(Date.now() + 6000), 1);
  assert.ok(feed.handle({ action: 'author', key: ME }).posts.some((p) => p.text === 'Vom Wecker'));
  assert.ok(events.some((e) => e.e === 'feed'), 'Ereignis „feed“ bei jeder Änderung');

  // Fotos in hoher Qualität: Schalter in den Einstellungen; ist er an, tragen eigene Fotos die volle Datei.
  assert.equal(feed.handle({ action: 'prefs' }).prefs.hqPhotos, false);
  await handler({ t: 'upload', upload: 'upload-n001', offset: 0, name: 'n.png', data: Buffer.from('normal').toString('base64') });
  const plain = (await handler({ t: 'feed', action: 'send', text: 'Ohne', uploads: [{ upload: 'upload-n001', size: 6 }] })).post;
  assert.equal(feed.handle({ action: 'post', author: ME, post: plain }).post.images[0].full, null);
  assert.equal(feed.handle({ action: 'setPrefs', hqPhotos: true }).prefs.hqPhotos, true);
  assert.throws(() => feed.handle({ action: 'setPrefs', hqPhotos: 'ja' }), /Ungültige Anfrage/);
  await handler({ t: 'upload', upload: 'upload-h001', offset: 0, name: 'h.png', data: Buffer.from('hohe-qualitaet').toString('base64') });
  const hq = (await handler({ t: 'feed', action: 'send', text: 'Mit', uploads: [{ upload: 'upload-h001', size: 14 }] })).post;
  assert.deepEqual(feed.handle({ action: 'post', author: ME, post: hq }).post.images[0].full, { ready: true, size: 14 });
  const ref = F.photoRef({ author: ME, id: hq }, 0);
  assert.equal((await handler({ t: 'fileInfo', ...ref })).complete, true);
  assert.equal(Buffer.from((await handler({ t: 'fileChunk', ...ref, index: 0 })).data, 'base64').toString(), 'hohe-qualitaet');
  await assert.rejects(async () => handler({ t: 'fileInfo', feed: `${ME}/${hq}`, photo: 1 }));
  await assert.rejects(async () => handler({ t: 'fileInfo', feed: `${ME}/${hq}` }), /Handy/, 'ohne photo: das Video – ein Foto-Beitrag hat keins');
  // Fremdes Foto, dessen Datei am Handy noch lädt: Vorschau; „download“ stößt das Laden an; danach die volle Datei.
  feed.arrive({ author: LUCAS, id: 'hq1', text: 'Panorama', images: [{ id: 'feed_hq1-0123456789ab.jpg', w: 800, h: 600 }] });
  feed.addHqPhoto(LUCAS, 'hq1', 0, Buffer.from('volles-foto'), false);
  let image = feed.handle({ action: 'post', author: LUCAS, post: 'hq1' }).post.images[0];
  assert.equal(F.photoPending(image), true);
  const lucasRef = F.photoRef({ author: LUCAS, id: 'hq1' }, 0);
  assert.equal((await handler({ t: 'fileInfo', ...lucasRef })).complete, false);
  await handler({ t: 'download', ...lucasRef });
  assert.equal((await handler({ t: 'fileInfo', ...lucasRef })).wanted, true);
  await assert.rejects(async () => handler({ t: 'fileChunk', ...lucasRef, index: 0 }), /vollständig/);
  feed.photoArrived(LUCAS, 'hq1', 0);
  image = feed.handle({ action: 'post', author: LUCAS, post: 'hq1' }).post.images[0];
  assert.equal(F.inlinePhoto(image), true);
  assert.equal(Buffer.from((await handler({ t: 'fileChunk', ...lucasRef, index: 0 })).data, 'base64').toString(), 'volles-foto');

  // Ältere Handy-App (Stufe 64): nichts davon – die Aktionen sind unbekannt, die Felder fehlen, poll an „send“ wird überlesen.
  feed.api = 64;
  for (const action of ['vote', 'schedule', 'scheduled', 'cancelScheduled', 'postScheduled']) {
    assert.throws(() => feed.handle({ action, author: LUCAS, post: 'poll1', option: 0, text: 'x', at: Date.now() + 60000, scheduled: 's1' }), /Ungültige Anfrage/, action);
  }
  const old = feed.handle({ action: 'post', author: LUCAS, post: 'poll1' }).post;
  assert.equal(old.poll, undefined);
  assert.equal(old.text, 'Grillen am Samstag?', 'die Umfrage steht dort als Text');
  assert.equal(feed.handle({ action: 'post', author: ME, post: hq }).post.images[0].full, undefined);
  assert.equal(feed.handle({ action: 'prefs' }).prefs.hqPhotos, undefined);
  assert.equal(feed.handle({ action: 'setPrefs', hqPhotos: false, notifyMentions: false }).prefs.notifyMentions, false);
  feed.api = 65;
  assert.equal(feed.handle({ action: 'prefs' }).prefs.hqPhotos, true, 'ein älterer Stand lässt „Fotos in hoher Qualität“ unberührt');
  feed.api = 64;
  assert.equal(feed.handle({ action: 'author', key: ME }).scheduled, undefined);
  const noPoll = feed.handle({ action: 'send', text: 'Ohne Umfrage', poll: { options: ['Ja', 'Nein'], days: 1 } }).post;
  feed.api = 65;
  assert.equal(feed.handle({ action: 'post', author: ME, post: noPoll }).post.poll, null);
});

test('Oberfläche, Stufe 65: Umfrage, „Später posten“, Liste „Geplant“, Fotos in hoher Qualität', () => {
  const feed = read('renderer/feed.js');
  // Jede Neuerung hängt an ihrer Funktion – ältere Handys bekommen sie nicht angeboten.
  assert.ok(feed.includes("if (!canUse('feedPolls')) return null;"));
  assert.ok(feed.includes("feedRpc('vote', { author: p.author, post: p.id, "));
  assert.ok(feed.includes('patchFeedPost(MeshFeed.withVotes(p, votes));'), 'die eigene Wahl zählt sofort mit');
  assert.ok(feed.includes('comment ? null : feedPollEl(p),'), 'Umfrage in der Karte, nicht an Kommentaren');
  assert.ok(feed.includes("const pollsOn = !edit && !reply && canUse('feedPolls');"));
  assert.ok(feed.includes("const scheduleOn = !edit && !reply && canUse('feedSchedule');"));
  assert.ok(feed.includes('...(poll && pollsOn ? MeshFeed.pollFields(poll.options, poll.days, '));
  assert.ok(feed.includes("await feedRpc('schedule', { text: body, at, ...extra });"));
  assert.ok(feed.includes('await api.feedPost({ text: body, files: list, at, ...extra });'));
  assert.ok(feed.includes("if (!canUse('feedSchedule')) return null;"));
  assert.ok(feed.includes("feedRpc('postScheduled', { scheduled: s.id })") && feed.includes("feedRpc('cancelScheduled', { scheduled: s.id })"));
  assert.ok(feed.includes('me ? feedScheduledEls(view) : null,'), 'Liste „Geplant“ nur im eigenen Feed');
  // Derselbe Zeitwahl-Dialog wie bei geplanten Nachrichten.
  assert.ok(feed.includes("scheduleDialog({ title, text: preview, captions: [], confirm: t('feed_schedule_confirm'), onConfirm: (ms) => pick(ms) });"));
  assert.ok(feed.includes("function feedScheduleDialog(onPick, preview = '', title = t('feed_schedule')) {"));
  assert.ok(read('renderer/extras.js').includes('function scheduleDialog({ title, text, at, editText, captions, confirm, onConfirm })'));
  // Fotos in hoher Qualität: Schalter mit dem ehrlichen Hinweis, volle Datei über die Datei-Anfragen, Vorschau mit Hinweis.
  assert.ok(feed.includes("canUse('feedHqPhotos') ? toggle('hqPhotos', t('feed_hq'), t('feed_hq_sub')) : null,"));
  assert.ok(feed.includes("return canUse('feedHqPhotos') ? MeshFeed.fullPhoto(p.images?.[i]) : null;"));
  assert.ok(feed.includes('const ref = MeshFeed.photoRef(p, i);'));
  assert.ok(feed.includes("const title = t(mode === 'pending' ? 'feed_hq_pending' : 'feed_hq_load');"), 'Marke „HD“ als Knopf, solange die volle Datei fehlt');
  assert.ok(feed.includes("...(feedFullOf(p, i) ? { view: (still) => feedPhotoView(p, i, still) } : {}),"));
  assert.ok(read('renderer/media.js').includes('body.replaceChildren(c.view(() => current === m));'));
  // Posten bzw. Planen mit Fotos am Computer und im Browser: poll und at gehen mit, at plant.
  for (const file of ['main/main.js', 'web/api.js']) {
    const src = read(file);
    assert.ok(src.includes('function feedPollOf(poll) {'), file);
    assert.ok(src.includes("action: 'schedule', text: text || null, at: Number(at), uploads, ...more }"), file);
    assert.ok(src.includes('...feedPollOf(poll) };'), file);
  }
  // Keine nativen Auswahlfelder, Texte auf Englisch und Deutsch.
  assert.ok(!/<select|h\('select'/.test(feed));
  const i18n = read('renderer/i18n.js');
  for (const key of [
    'feed_poll', 'feed_poll_add', 'feed_poll_remove', 'feed_poll_hint', 'feed_poll_option', 'feed_poll_option_remove', 'feed_poll_option_add', 'feed_poll_duration', 'feed_poll_1day', 'feed_poll_days', 'feed_poll_no_end',
    'feed_poll_ended', 'feed_poll_ends', 'feed_poll_share', 'feed_poll_vote', 'feed_poll_unvote', 'feed_schedule', 'feed_schedule_hour', 'feed_schedule_tonight', 'feed_schedule_tomorrow', 'feed_schedule_day',
    'feed_schedule_pick', 'feed_schedule_confirm', 'feed_schedule_done', 'feed_schedule_failed', 'feed_scheduled', 'feed_scheduled_at', 'feed_scheduled_failed', 'feed_scheduled_now', 'feed_scheduled_posting',
    'feed_scheduled_photo', 'feed_scheduled_photos', 'feed_scheduled_video', 'feed_scheduled_gif', 'feed_scheduled_delete_confirm', 'feed_scheduled_exact_hint', 'feed_settings_media', 'feed_hq', 'feed_hq_sub',
    'feed_hq_pending', 'feed_hq_loading', 'feed_hq_unavailable',
  ]) {
    assert.equal(i18n.split(`\n    ${key}: `).length, 3, key);
  }
  // Der Hinweis sagt, was der Schalter kostet: nur von Gerät zu Gerät, bis dahin die Vorschau.
  assert.match(i18n, /feed_hq_sub: 'Fotos reisen dann als eigene Dateien direkt von Gerät zu Gerät – nicht über das Postfach eines Mesh-Nodes\./);
});

// ---------------------------------------------------------------- Stufe 66

test('Stufe 66: Funktionen des Feeds, keine neue Anfrage', () => {
  assert.ok(C.API_LEVEL >= 66);
  for (const f of ['feedPollMulti', 'feedPollEnd', 'feedPollVoters', 'feedScheduleEdit', 'feedFileReady']) {
    assert.equal(C.FEATURE_LEVEL[f], 66, f);
    assert.ok(!C.supports(65, f), f);
    assert.ok(C.supports(66, f), f);
  }
  assert.equal(C.REQUEST_LEVEL.feed, 62, 'weiter die Anfrage „feed“ – nur neue Aktionen und Felder');
});

test('Stufe 66: Mehrfachauswahl – Maske der eigenen Stimme, Anteile an den Abstimmenden, Umschalten', () => {
  const now = 1_800_000_000_000;
  const p = { author: ANNA, id: 'p1', poll: { options: ['Salat', 'Brot', 'Getränke'], counts: [3, 2, 1], total: 6, myVote: 0, myVotes: [2, 0], multi: true, voters: 4, endsAt: 0, ended: false, closedAt: 0, own: false } };
  const poll = F.pollOf(p, now);
  assert.deepEqual([poll.multi, poll.myVotes, poll.myVote, poll.voters, poll.total, poll.own, poll.ended], [true, [0, 2], 0, 4, 6, false, false]);
  // Die Anteile beziehen sich auf alle, die abgestimmt haben – nicht auf die Summe der Kreuze.
  assert.deepEqual(F.pollRows(poll), [
    { text: 'Salat', count: 3, percent: 75, mine: true },
    { text: 'Brot', count: 2, percent: 50, mine: false },
    { text: 'Getränke', count: 1, percent: 25, mine: true },
  ]);
  // Ältere Stände nennen die Zahl der Abstimmenden nicht: mindestens so viele wie die meistgewählte Antwort Stimmen hat.
  assert.equal(F.pollOf({ poll: { ...p.poll, voters: 0 } }, now).voters, 3);
  assert.deepEqual(F.pollRows(F.pollOf({ poll: { ...p.poll, voters: 1 } }, now)).map((r) => r.percent), [100, 67, 33]);
  // Jede Antwort schaltet für sich um; die ganze Stimme geht als Liste.
  assert.deepEqual(F.voteNext(poll, 1), [0, 1, 2]);
  assert.deepEqual(F.voteNext(poll, 0), [2]);
  assert.deepEqual(F.voteNext(F.pollOf({ poll: { ...p.poll, myVotes: [1] } }, now), 1), []);
  assert.equal(F.voteNext(poll, 3), undefined);
  assert.equal(F.voteNext(F.pollOf({ poll: { ...p.poll, closedAt: now - 1 } }, now), 1), undefined, 'vorzeitig beendet: nichts mehr');
  // Einfachauswahl: eine Antwort ersetzt die bisherige, dieselbe noch einmal nimmt sie zurück.
  const single = F.pollOf({ poll: { options: ['A', 'B'], counts: [1, 0], myVote: 0 } }, now);
  assert.deepEqual([single.multi, single.myVotes, single.voters], [false, [0], 1]);
  assert.deepEqual(F.voteNext(single, 1), [1]);
  assert.deepEqual(F.voteNext(single, 0), []);
  // Eine Einfachauswahl kennt nur eine Antwort – auch wenn das Handy Unsinn nennt.
  assert.deepEqual(F.pollOf({ poll: { options: ['A', 'B'], myVotes: [0, 1, 7, 'x'] } }, now).myVotes, [0]);
  // Felder für „vote“: ab Stufe 66 die ganze Stimme, sonst wie bisher eine Antwort bzw. null.
  assert.deepEqual(F.voteFields([0, 2], true), { options: [0, 2] });
  assert.deepEqual(F.voteFields([], true), { options: [] });
  assert.deepEqual(F.voteFields([1], false), { option: 1 });
  assert.deepEqual(F.voteFields([], false), { option: null });
  // Sofort mitgezählt: Kreuze und Abstimmende.
  let next = F.pollOf(F.withVotes(p, [0, 1, 2], now), now);
  assert.deepEqual([next.counts, next.voters, next.myVotes, next.myVote], [[3, 3, 1], 4, [0, 1, 2], 0]);
  next = F.pollOf(F.withVotes(p, [], now), now);
  assert.deepEqual([next.counts, next.voters, next.myVotes, next.myVote], [[2, 2, 0], 3, [], -1]);
  const fresh = { poll: { options: ['A', 'B'], counts: [1, 1], multi: true, voters: 2, myVotes: [] } };
  next = F.pollOf(F.withVotes(fresh, [0, 1], now), now);
  assert.deepEqual([next.counts, next.voters], [[2, 2], 3], 'wer neu abstimmt, zählt als eine Person');
  assert.deepEqual(F.pollOf(F.withVote(fresh, 1, now), now).myVotes, [1]);
  // Vorzeitig beendet und eigene Umfrage.
  assert.equal(F.pollOf({ poll: { options: ['A', 'B'], endsAt: now + 86400000, closedAt: now - 5 } }, now).ended, true);
  assert.equal(F.pollOf({ poll: { options: ['A', 'B'], own: true } }, now).own, true);
  // Beim Verfassen: multi nur genannt, wenn es an ist.
  assert.deepEqual(F.pollFields(['Ja', 'Nein'], 3, true), { poll: { options: ['Ja', 'Nein'], days: 3, multi: true } });
  assert.deepEqual(F.pollFields(['Ja', 'Nein'], 3, false), { poll: { options: ['Ja', 'Nein'], days: 3 } });
});

test('Stufe 66: Stimmen ansehen – je Antwort die Namen', () => {
  const view = F.votersOf({
    options: [
      { text: 'See', voters: [{ key: BEN, name: 'Ben', avatarId: null, at: 30 }, { key: ANNA, name: 'Anna', avatarId: 'anna.jpg', at: 20 }, { key: 'kaputt', name: 'X' }, null] },
      { text: 'Berge', voters: [] },
      { text: 'Stadt', voters: [{ key: BEN, name: ' ', avatarId: null, at: 30 }] },
      { voters: [{ key: ANNA, name: 'Anna' }] },
    ],
    voters: 2,
    multi: true,
  });
  assert.deepEqual(view.groups.map((g) => [g.text, g.people.map((v) => v.name)]), [['See', ['Ben', 'Anna']], ['Stadt', ['?']]], 'nur Antworten mit Stimmen');
  assert.equal(view.groups[0].people[1].avatarId, 'anna.jpg');
  assert.equal(view.voters, 2);
  assert.deepEqual(F.votersOf(null), { groups: [], voters: 0 });
  assert.deepEqual(F.votersOf({ options: [{ text: 'A', voters: [] }], voters: 0 }), { groups: [], voters: 0 });
});

test('Stufe 66: geplanten Beitrag bearbeiten – Vorbelegung und Felder', () => {
  const [s] = F.scheduledOf({
    scheduled: [{
      id: 's1', at: 5000, text: 'Hallo @Anna', images: 0, video: true, gif: false, poll: ['Ja', 'Nein'], pollDays: 7, pollMulti: true, thumbId: 'thumb-s1.jpg', failed: false,
      mentions: [{ id: ANNA, start: 6, length: 5 }, { id: 'kaputt', start: 0, length: 1 }], trimStartMs: 1000, trimEndMs: 9000,
    }],
  });
  assert.deepEqual([s.pollDays, s.pollMulti, s.mentions, s.trim], [7, true, [{ id: ANNA, start: 6, length: 5 }], { startMs: 1000, endMs: 9000 }]);
  assert.deepEqual(F.scheduledDraft(s), { text: 'Hallo @Anna', mentions: [{ id: ANNA, start: 6, length: 5 }], poll: { options: ['Ja', 'Nein'], days: 7, multi: true }, at: 5000, kept: true });
  // Nur Text, von einem Handy vor Stufe 66 (nennt nichts davon).
  const [plain] = F.scheduledOf({ scheduled: [{ id: 's2', at: 1, text: 'Nur Text', images: 0, video: false, gif: false, poll: [] }] });
  assert.deepEqual([plain.pollDays, plain.pollMulti, plain.mentions, plain.trim], [0, false, [], null]);
  assert.deepEqual(F.scheduledDraft(plain), { text: 'Nur Text', mentions: [], poll: null, at: 1, kept: false });
  assert.equal(F.scheduledHasMedia(plain), false);
  assert.equal(F.scheduledHasMedia({ images: 2 }), true);
  assert.equal(F.scheduledHasMedia({ images: 0, gif: true }), true);
  // Die Kopien am Handy bleiben oder fallen weg – neue Dateien gehen als uploads mit.
  assert.deepEqual(F.editScheduledFields('s1', true), { scheduled: 's1', media: 'keep' });
  assert.deepEqual(F.editScheduledFields('s1', false), { scheduled: 's1', media: 'none' });
});

test('Stufe 66: große Dateien – von selbst, auf Klick, am Handy noch nicht da', () => {
  const MB = 1024 * 1024;
  assert.equal(F.photoMode({ id: 'a' }), 'none');
  assert.equal(F.photoMode({ id: 'a', full: null }), 'none');
  assert.equal(F.photoMode({ id: 'a', full: { ready: false, size: 2 * MB } }), 'pending');
  assert.equal(F.photoMode({ id: 'a', full: { ready: true, size: 2 * MB } }), 'auto');
  assert.equal(F.photoMode({ id: 'a', full: { ready: true, size: F.PHOTO_INLINE_MAX } }), 'auto');
  assert.equal(F.photoMode({ id: 'a', full: { ready: true, size: F.PHOTO_INLINE_MAX + 1 } }), 'click', 'größer: Knopf mit Größe statt stumm bei der Vorschau');
  assert.equal(F.photoMode({ id: 'a', full: { ready: true, size: 12 * MB } }, true), 'auto', 'angefordert: Die Grenze gilt nicht mehr');
  assert.equal(F.photoMode({ id: 'a', full: { ready: false, size: 12 * MB } }, true), 'pending');
  const video = (size, ready = true) => ({ author: ANNA, id: 'v1', video: { ms: 1000, ready, size } });
  assert.equal(F.videoMode(video(5 * MB), true), 'auto');
  assert.equal(F.videoMode(video(F.VIDEO_INLINE_MAX + 1), true), 'click');
  assert.equal(F.videoMode(video(0), true), 'click', 'Größe unbekannt: nicht von selbst, aber auf Klick');
  assert.equal(F.videoMode(video(90 * MB), true, true), 'auto');
  assert.equal(F.videoMode(video(5 * MB), false), 'none', '„Videos automatisch abspielen“ aus: Klick öffnet den Player');
  assert.equal(F.videoMode(video(5 * MB, false), true), 'none', 'am Handy noch nicht da');
  assert.equal(F.videoMode({ ...video(5 * MB), gif: {} }, true), 'none');
  assert.equal(F.videoMode({ author: ANNA, id: 'x' }, true), 'none');
  // Fortschritt: Kennung der Übertragung wie der Verweis der Datei-Anfragen.
  const p = { author: ANNA, id: 'p1' };
  assert.equal(F.transferKey(F.fileRef(p)), `${ANNA}/p1`);
  assert.equal(F.transferKey(F.photoRef(p, 2)), `${ANNA}/p1#2`);
  assert.equal(F.transferKey({ message: 'm1' }), null);
  assert.equal(F.transferKey(null), null);
  assert.equal(F.transferPercent({ received: 512, total: 2048 }), 25);
  assert.equal(F.transferPercent({ received: 5000, total: 2048 }), 100);
  assert.equal(F.transferPercent({ received: 10, total: 0 }), null);
  assert.equal(F.transferPercent({ done: true }), null);
});

test('Simuliertes Handy (DemoFeed), Stufe 66: Mehrfachauswahl, Umfrage beenden, Stimmen, geplanten Beitrag bearbeiten', async () => {
  const handler = demoHandler();
  const feed = handler.addFeedDemo();
  const { LUCAS, STEVEN, ME } = DemoFeed;
  const events = [];
  feed.emit = (m) => events.push(m);
  assert.equal(feed.api, 66);
  const pollOf = (author, id) => feed.handle({ action: 'post', author, post: id }).post.poll;
  // Fremde Umfrage mit Mehrfachauswahl: mehrere Antworten, die neue Stimme ersetzt die bisherige als Ganzes.
  feed.arrive({ author: LUCAS, id: 'multi1', text: 'Was bringt ihr mit?', poll: { options: ['Salat', 'Brot', 'Getränke'], counts: [2, 1, 0], endsAt: 0, myVote: -1, multi: true, voters: 2 } });
  assert.deepEqual([pollOf(LUCAS, 'multi1').multi, pollOf(LUCAS, 'multi1').voters, pollOf(LUCAS, 'multi1').own], [true, 2, false]);
  assert.deepEqual(feed.handle({ action: 'vote', author: LUCAS, post: 'multi1', ...F.voteFields([0, 2], true) }), { changed: true });
  let poll = pollOf(LUCAS, 'multi1');
  assert.deepEqual([poll.counts, poll.voters, poll.myVotes, poll.myVote, poll.total], [[3, 1, 1], 3, [0, 2], 0, 5]);
  assert.deepEqual(F.pollRows(F.pollOf({ poll })).map((r) => [r.percent, r.mine]), [[100, true], [33, false], [33, true]]);
  assert.deepEqual(feed.handle({ action: 'vote', author: LUCAS, post: 'multi1', options: [2, 0] }), { changed: false }, 'dieselbe Stimme ändert nichts');
  feed.handle({ action: 'vote', author: LUCAS, post: 'multi1', options: [1] });
  poll = pollOf(LUCAS, 'multi1');
  assert.deepEqual([poll.counts, poll.voters, poll.myVotes], [[2, 2, 0], 3, [1]]);
  feed.handle({ action: 'vote', author: LUCAS, post: 'multi1', options: [] });
  poll = pollOf(LUCAS, 'multi1');
  assert.deepEqual([poll.counts, poll.voters, poll.myVotes, poll.myVote], [[2, 1, 0], 2, [], -1]);
  // Unsinn: außerhalb der Antworten, doppelt, keine Liste; mehrere an einer Einfachauswahl.
  for (const options of [[3], [0, 0], ['1'], 1]) assert.throws(() => feed.handle({ action: 'vote', author: LUCAS, post: 'multi1', options }), /Ungültige Anfrage/, JSON.stringify(options));
  feed.arrive({ author: LUCAS, id: 'single1', text: 'Nur eins', poll: { options: ['A', 'B'], counts: [0, 0], endsAt: 0, myVote: -1 } });
  assert.throws(() => feed.handle({ action: 'vote', author: LUCAS, post: 'single1', options: [0, 1] }), /Ungültige Anfrage/);
  feed.handle({ action: 'vote', author: LUCAS, post: 'single1', options: [1] });
  assert.deepEqual([pollOf(LUCAS, 'single1').myVotes, pollOf(LUCAS, 'single1').voters], [[1], 1]);
  // Abwärtskompatibel: option allein (ältere Computer) – auch an einer Mehrfachauswahl eine Antwort.
  feed.handle({ action: 'vote', author: LUCAS, post: 'multi1', option: 2 });
  assert.deepEqual(pollOf(LUCAS, 'multi1').myVotes, [2]);

  // Eigene Umfrage mit Mehrfachauswahl: anlegen, Stimmen treffen ein, ansehen, vorzeitig beenden.
  assert.throws(() => feed.handle({ action: 'send', text: 'Frage', poll: { options: ['Ja', 'Nein'], days: 1, multi: 'ja' } }), /Ungültige Anfrage/);
  const own = feed.handle({ action: 'send', text: 'Wer kommt wann?', ...F.pollFields(['Freitag', 'Samstag', 'Sonntag'], 3, true) }).post;
  poll = pollOf(ME, own);
  assert.deepEqual([poll.multi, poll.own, poll.voters, poll.closedAt, poll.ended], [true, true, 0, 0, false]);
  assert.equal(feed.voteArrived(own, LUCAS, [0, 1]), true);
  assert.equal(feed.voteArrived(own, STEVEN, [1]), true);
  feed.handle({ action: 'vote', author: ME, post: own, options: [2] });
  poll = pollOf(ME, own);
  assert.deepEqual([poll.counts, poll.voters, poll.myVotes], [[1, 2, 1], 3, [2]]);
  const voters = F.votersOf(feed.handle({ action: 'voters', post: own }));
  assert.deepEqual(voters.groups.map((g) => [g.text, g.people.map((v) => v.name)]), [['Freitag', ['Lucas Brandt']], ['Samstag', ['Steven Burghardt', 'Lucas Brandt']], ['Sonntag', [feed.nameOf(ME)]]]);
  assert.equal(voters.voters, 3);
  // Nur der Verfasser: an einer fremden Umfrage, einem Beitrag ohne Umfrage bzw. einem unbekannten nicht.
  for (const action of ['voters', 'endPoll']) {
    assert.throws(() => feed.handle({ action, post: 'multi1' }), /nicht gefunden/, action);
    assert.throws(() => feed.handle({ action, post: 'p3' }), /nicht möglich/, action);
    assert.throws(() => feed.handle({ action }), /Ungültige Anfrage/, action);
  }
  assert.deepEqual(feed.handle({ action: 'endPoll', post: own }), { ended: true });
  poll = pollOf(ME, own);
  assert.ok(poll.ended && poll.closedAt > 0 && poll.endsAt > Date.now(), 'beendet, obwohl die Laufzeit noch nicht um ist');
  assert.deepEqual(feed.handle({ action: 'endPoll', post: own }), { ended: false }, 'nur einmal');
  assert.deepEqual(feed.handle({ action: 'vote', author: ME, post: own, options: [0] }), { changed: false }, 'der Endstand bleibt');
  assert.equal(feed.voteArrived(own, LUCAS, [2]), false);
  assert.equal(F.votersOf(feed.handle({ action: 'voters', post: own })).voters, 3, 'die Stimmen lassen sich weiter ansehen');

  // Geplanten Beitrag bearbeiten: an Ort und Stelle – die Kopien bleiben oder fallen weg.
  const at = Date.now() + 3600000;
  for (const up of ['upload-e001', 'upload-e002']) await handler({ t: 'upload', upload: up, offset: 0, name: `${up}.png`, data: Buffer.from('bild').toString('base64') });
  const s1 = (await handler({ t: 'feed', action: 'schedule', text: 'Erst so', at, uploads: [{ upload: 'upload-e001', size: 4 }, { upload: 'upload-e002', size: 4 }] })).scheduled;
  let [s] = F.scheduledOf(feed.handle({ action: 'scheduled' }));
  assert.deepEqual([s.images, s.pollMulti, s.mentions, s.trim], [2, false, [], null]);
  assert.deepEqual(feed.handle({ action: 'editScheduled', ...F.editScheduledFields(s1, true), text: 'Dann so', at: at + 60000, ...F.pollFields(['Ja', 'Nein'], 7, true) }), { scheduled: s1 });
  [s] = F.scheduledOf(feed.handle({ action: 'scheduled' }));
  assert.deepEqual([s.id, s.text, s.at, s.images, s.poll, s.pollDays, s.pollMulti, !!s.thumbId], [s1, 'Dann so', at + 60000, 2, ['Ja', 'Nein'], 7, true, true]);
  // Ohne Text geht es nur, solange Fotos bleiben – und nie mit Umfrage.
  assert.throws(() => feed.handle({ action: 'editScheduled', scheduled: s1, media: 'keep', text: '', at, poll: { options: ['Ja', 'Nein'], days: 1 } }), /Kein Text/);
  assert.throws(() => feed.handle({ action: 'editScheduled', scheduled: s1, media: 'none', text: ' ', at }), /Kein Text/);
  assert.deepEqual(feed.handle({ action: 'editScheduled', scheduled: s1, text: '', at }), { scheduled: s1 }, 'media fehlt: behalten');
  assert.deepEqual(F.scheduledOf(feed.handle({ action: 'scheduled' })).map((x) => [x.text, x.images, x.poll]), [['', 2, []]]);
  const thumb = F.scheduledOf(feed.handle({ action: 'scheduled' }))[0].thumbId;
  assert.deepEqual(feed.handle({ action: 'editScheduled', ...F.editScheduledFields(s1, false), text: 'Nur noch Text', at }), { scheduled: s1 });
  [s] = F.scheduledOf(feed.handle({ action: 'scheduled' }));
  assert.deepEqual([s.text, s.images, s.thumbId], ['Nur noch Text', 0, null]);
  await assert.rejects(async () => handler({ t: 'feedMedia', image: thumb }), /nicht gefunden/, 'die Kopien sind weg');
  // Neue Dateien ersetzen den Plan samt Medien (neue Kennung, wie schedule(replaces) der App).
  await handler({ t: 'upload', upload: 'upload-e003', offset: 0, name: 'neu.png', data: Buffer.from('neues-bild').toString('base64') });
  const s2 = (await handler({ t: 'feed', action: 'editScheduled', scheduled: s1, text: 'Mit neuem Foto', at, uploads: [{ upload: 'upload-e003', size: 10 }] })).scheduled;
  assert.notEqual(s2, s1);
  assert.deepEqual(F.scheduledOf(feed.handle({ action: 'scheduled' })).map((x) => [x.id, x.text, x.images]), [[s2, 'Mit neuem Foto', 1]]);
  // Unsinn und Verschwundenes.
  assert.throws(() => feed.handle({ action: 'editScheduled', scheduled: s1, text: 'x', at }), /fehlgeschlagen/, 'den alten gibt es nicht mehr');
  assert.throws(() => feed.handle({ action: 'editScheduled', scheduled: s2, text: 'x', at: Date.now() - 1000 }), /Zukunft/);
  assert.throws(() => feed.handle({ action: 'editScheduled', scheduled: s2, text: 'x', at, media: 'replace' }), /Ungültige Anfrage/);
  assert.throws(() => feed.handle({ action: 'editScheduled', text: 'x', at }), /Ungültige Anfrage/);
  // Ein „Nicht gepostet“ ist nach dem Bearbeiten wieder geplant.
  feed.scheduled[0].failed = true;
  feed.handle({ action: 'editScheduled', scheduled: s2, text: 'Noch einmal', at: at + 1000 });
  assert.equal(F.scheduledOf(feed.handle({ action: 'scheduled' }))[0].failed, false);
  assert.ok(events.filter((e) => e.e === 'feed').length >= 8, 'Ereignis „feed“ bei jeder Änderung');

  // Ältere Handy-App (Stufe 65): nichts davon – die Aktionen sind unbekannt, die Felder fehlen, options und multi werden überlesen.
  feed.api = 65;
  for (const action of ['endPoll', 'voters', 'editScheduled']) assert.throws(() => feed.handle({ action, post: own, scheduled: s2, text: 'x', at }), /Ungültige Anfrage/, action);
  const old = pollOf(LUCAS, 'multi1');
  assert.deepEqual(Object.keys(old).sort(), ['counts', 'ended', 'endsAt', 'myVote', 'options', 'total']);
  assert.equal(F.pollOf({ poll: old }).multi, false, 'ohne Angabe eine Einfachauswahl');
  assert.equal(pollOf(ME, own).ended, false, 'ein vorzeitiges Ende kennt die ältere App nicht');
  assert.deepEqual(Object.keys(feed.handle({ action: 'scheduled' }).scheduled[0]).includes('pollMulti'), false);
  feed.handle({ action: 'vote', author: LUCAS, post: 'single1', ...F.voteFields([0], false) });
  assert.equal(pollOf(LUCAS, 'single1').myVote, 0);
  const plain = feed.handle({ action: 'send', text: 'Alt', ...F.pollFields(['Ja', 'Nein'], 1, true) }).post;
  feed.api = 66;
  assert.equal(pollOf(ME, plain).multi, false);
});

test('Oberfläche, Stufe 66: Mehrfachauswahl, Umfrage beenden, Stimmen ansehen, geplante Beiträge bearbeiten, große Dateien auf Klick', () => {
  const feed = read('renderer/feed.js');
  // Jede Neuerung hängt an ihrer Funktion – ältere Handys bekommen sie nicht angeboten.
  assert.ok(feed.includes("feedRpc('vote', { author: p.author, post: p.id, ...MeshFeed.voteFields(votes, canUse('feedPollMulti')) })"));
  assert.ok(feed.includes("ownPoll && canUse('feedPollVoters') ? item(t('feed_poll_votes_view'), () => feedVotersDialog(p)) : null,"));
  assert.ok(feed.includes("ownPoll && !poll.ended && canUse('feedPollEnd') ? item(t('feed_poll_end'), () => feedEndPollDialog(p)) : null,"));
  assert.ok(feed.includes("feedRpc('endPoll', { post: p.id })") && feed.includes("feedRpc('voters', { post: p.id })"));
  assert.ok(feed.includes("title: t('feed_poll_end_title'),") && feed.includes("text: t('feed_poll_end_text'),"), 'Beenden nur mit Rückfrage');
  assert.ok(feed.includes("const multiOn = canUse('feedPollMulti');"));
  assert.ok(feed.includes("multiOn ? setToggle({ title: t('feed_poll_multi'), sub: t('feed_poll_multi_sub'), checked: poll.multi === true, cls: 'feed-poll-multi'"));
  assert.ok(feed.includes('...(poll && pollsOn ? MeshFeed.pollFields(poll.options, poll.days, multiOn && poll.multi === true) : {}),'));
  assert.ok(feed.includes("const plan = scheduled && !edit && !reply && scheduleOn && canUse('feedScheduleEdit') ? scheduled : null;"));
  assert.ok(feed.includes("canUse('feedScheduleEdit') ? h('button', { class: 'pill outline feed-scheduled-edit'"));
  assert.ok(feed.includes("await feedRpc('editScheduled', { ...MeshFeed.editScheduledFields(plan.id, kept), text: body, at, ...extra });"));
  assert.ok(feed.includes('await api.feedPost({ text: body, files: list, at, scheduled: plan.id, ...extra });'));
  // „Speichern“ behält den Zeitpunkt; ist er vorbei, braucht es einen neuen.
  assert.ok(feed.includes('MeshFeed.validScheduleTime(plan.at) ? submit(plan.at) : pickTime()'));
  // Eckige Kästchen und „N Personen haben abgestimmt“ bei Mehrfachauswahl.
  assert.ok(feed.includes("poll.multi ? t('feed_poll_voters_n', { count: poll.voters }) : t('votes_n', { count: poll.total })"));
  assert.ok(feed.includes("...(poll.multi ? { role: 'checkbox', 'aria-checked': String(r.mine) } : { 'aria-pressed': String(r.mine) }),"));
  const css = read('renderer/style.css');
  assert.match(css, /\.feed-poll\.multi \.poll-mark \{\n {2}border-radius: 6px;\n\}/);
  // Große Dateien: Knopf mit Größe neben der Kachel, Fortschritt über das Ereignis „transfer“ – keine Sackgasse mehr.
  assert.ok(feed.includes('const mode = MeshFeed.photoMode(img, wanted);') && feed.includes('const mode = MeshFeed.videoMode(p, FEED.autoplay, wanted);'));
  assert.ok(feed.includes("label: size > 0 ? bytes(size) : t('feed_video_load'),"));
  assert.ok(feed.includes("const cell = h('div', { class: 'feed-cell' }, tile);"), 'der Knopf liegt neben der Kachel, nicht in ihr');
  assert.ok(feed.includes('function onFeedTransfer(ev) {'));
  assert.ok(read('renderer/media.js').includes("if (ev.kind === 'download' && ev.ref?.feed) {\n    onFeedTransfer(ev);"));
  assert.match(css, /\.feed-media\.grid-three \.feed-cell:first-child \{\n {2}grid-column: 1 \/ -1;\n\}/);
  assert.ok(!css.includes('.feed-tile:first-child'), 'jede Kachel ist das erste Kind ihrer Zelle');
  // Posten bzw. Planen mit Fotos am Computer und im Browser: multi geht mit, scheduled ersetzt die Medien eines geplanten Beitrags.
  for (const file of ['main/main.js', 'web/api.js']) {
    const src = read(file);
    assert.ok(src.includes("...(poll.multi === true ? { multi: true } : {})"), file);
    assert.ok(src.includes("if (at != null && scheduled) return session.request('feed', { action: 'editScheduled', scheduled: String(scheduled), text: text || null, at: Number(at), uploads, ...more }, 300000);"), file);
  }
  // Keine nativen Auswahlfelder, Texte auf Englisch und Deutsch.
  assert.ok(!/<select|h\('select'/.test(feed));
  const i18n = read('renderer/i18n.js');
  for (const key of [
    'feed_hq_mark', 'feed_hq_size', 'feed_hq_load', 'feed_video_load', 'feed_video_load_title', 'feed_load_percent', 'feed_poll_multi', 'feed_poll_multi_sub', 'feed_poll_multi_label', 'feed_poll_voters_n',
    'feed_poll_votes_view', 'feed_poll_votes_option', 'feed_poll_no_votes', 'feed_poll_end', 'feed_poll_end_title', 'feed_poll_end_text', 'feed_scheduled_edit', 'feed_scheduled_retime', 'feed_scheduled_saved',
    'feed_scheduled_save_failed', 'feed_scheduled_discard', 'feed_scheduled_overdue', 'feed_scheduled_media_kept', 'feed_scheduled_media_remove', 'feed_scheduled_media_replaced',
  ]) {
    assert.equal(i18n.split(`\n    ${key}: `).length, 3, key);
  }
  // Jeder im Feed benutzte Text ist in beiden Sprachen da.
  for (const key of new Set([...feed.matchAll(/\bt\('(feed_[a-z0-9_]+)'/g)].map((m) => m[1]))) {
    assert.equal(i18n.split(`\n    ${key}: `).length, 3, key);
  }
  assert.match(i18n, /feed_poll_voters_n: \{ one: '\{count\} Person hat abgestimmt', other: '\{count\} Personen haben abgestimmt' \},/);
  assert.match(i18n, /feed_poll_end_text: 'Der Stand jetzt wird zum Endstand\. Danach kann niemand mehr abstimmen oder seine Stimme ändern\.',/);
});

test('Geladene Seiten: höchstens MAX_VIEWS, die offenen bleiben, die am längsten nicht geladenen gehen', () => {
  const views = new Map();
  const open = ['timeline:', 'thread:a/0'];
  for (const key of open) F.storeView(views, key, { posts: [] }, open);
  for (let i = 1; i <= 200; i++) F.storeView(views, `thread:a/${i}`, { post: i }, open);
  assert.equal(views.size, F.MAX_VIEWS);
  for (const key of open) assert.ok(views.has(key), `${key} ist offen`);
  assert.ok(views.has('thread:a/200') && !views.has('thread:a/100'));
  // Neu geladen zählt als neu.
  const oldest = [...views.keys()].find((k) => !open.includes(k));
  F.storeView(views, oldest, { post: 'neu' }, open);
  F.storeView(views, 'thread:b/1', {}, open);
  assert.equal(views.get(oldest).post, 'neu');
});
