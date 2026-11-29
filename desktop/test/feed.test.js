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
