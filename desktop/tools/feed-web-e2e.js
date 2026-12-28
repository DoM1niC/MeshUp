'use strict';

/**
 * Ende-zu-Ende-Test: Feed in MeshUp im Browser (Funktionsstufen 62 bis 66), ohne Emulator – derselbe Aufbau wie web-e2e.js: ein
 * lokaler Mesh-Node mit WebSocket, der Web-Build hinter einem HTTP-Server mit der strengen CSP von meshup.3xd.eu, ein
 * unsichtbares Electron-Fenster, das ihn als gewöhnliche Webseite lädt, und das simulierte Handy mit dem Beispiel-Feed
 * (phone-sim.js DemoFeed), das sich über den Node verbindet. Die Oberfläche selbst prüft feed-e2e.js; hier, was im Browser
 * anders läuft (src/web/api.js): Bilder per „feedMedia“ als Blob, Posten mit Fotos (hochladen, dann „feed“ send), das Video
 * eines Beitrags über „fileInfo“/„fileChunk“, die Karte im Chat – und ab Stufe 63 Bearbeiten, Erwähnen (mentions über
 * feedPost), ein GIF (als Blob geladen und abgespielt), ein Video zuschneiden und das Ziel einer Benachrichtigung; ab Stufe
 * 64 das Video in der Karte (als Blob), der QR-Code zum „Folge mir“-Link (nachgeladene Bibliothek), Suche, Folge-Anfrage
 * aus der Benachrichtigung, Feed-Einstellungen, Teilen mit Kommentar, Entwurf und Blockieren; ab Stufe 65 Umfrage (abstimmen,
 * anlegen), „Später posten“ mit Foto (hochladen, dann „feed“ schedule) samt Liste „Geplant“ und Fotos in hoher Qualität
 * (Schalter, volle Datei als Blob in Karte und Vollbild, Marke „HD“ solange das Handy sie nicht hat); ab Stufe 66
 * Mehrfachauswahl, „Stimmen ansehen“, „Umfrage beenden“, einen geplanten Beitrag bearbeiten (auch mit neuer Datei, als Bytes
 * hochgeladen) und ein Foto über 8 MB auf Klick mit Fortschritt – alles unter der CSP.
 *
 *   node tools/feed-web-e2e.js [--dir <Datenordner>] [--http-port 47492] [--debug-port 9392] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const path = require('node:path');
const { KeyPair } = require('../src/shared/noise');
const { connectPhone, phoneAtRelay, parsePairing, demoHandler, DemoFeed, demoPng } = require('./phone-sim');
const { build } = require('./build-web');
const { Page, serveSite, startWindow, waitFor } = require('./web-harness');
const { startMeshNode } = require('./mesh-node');
const { watchFiles, openFiles } = require('./page-files');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✔' : '✘'} ${name}${detail ? ` – ${detail}` : ''}`);
  return !!ok;
}

const { LUCAS, NORA, TOM, ME } = DemoFeed;
const card = (author, id) => `#feed-list [data-post="${author}/${id}"]`;

async function main() {
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'feed-web-e2e-')));
  fs.mkdirSync(dir, { recursive: true });
  const httpPort = Number(arg('http-port', 47492));
  const debugPort = Number(arg('debug-port', 9392));
  const shots = arg('shots', null) ? path.resolve(arg('shots')) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const downloads = path.join(dir, 'downloads');
  fs.mkdirSync(downloads, { recursive: true });

  const node = await startMeshNode({ name: 'e2e-node', ws: true, origins: [`http://127.0.0.1:${httpPort}`] });
  const wsUrl = `ws://127.0.0.1:${node.wsPort}/ws`;
  const site = path.join(dir, 'site');
  const built = await build({ out: site, relay: 'wss://mesh-node1.3xd.eu/ws', minify: false });
  const { server } = await serveSite(site, httpPort, wsUrl);
  check('Web-Build enthält den Feed', built.files.includes('app.js') && /src\/renderer\/feed\.js ----/.test(fs.readFileSync(path.join(site, 'app.js'), 'utf8')));
  const electron = startWindow({ url: `http://127.0.0.1:${httpPort}/web/?relay=${encodeURIComponent(wsUrl)}`, dir: path.join(dir, 'electron'), downloads, cdpPort: debugPort, log: path.join(dir, 'electron.log') });

  let conn = null;
  const demo = demoHandler(null, null, null, (m) => conn?.send(m));
  const feed = demo.addFeedDemo();
  const last = (action) => feed.requests.filter((r) => r.action === action).at(-1) || null;
  const phoneKeys = KeyPair.generate();
  let phone = null;
  let page = null;
  try {
    page = await Page.open(debugPort);
    await page.reload();
    const st = await waitFor('QR-Code', () => page.eval(`window.meshup.state().then((s) => s.paired === false && s.relay.state === 'online' && s)`), 20000);
    const pairing = parsePairing(st.pairing.uri);
    phone = await phoneAtRelay({ host: '127.0.0.1', port: node.port, identity: phoneKeys, watch: [pairing.key.toString('hex')] });
    const socket = await phone.tunnel(pairing.key.toString('hex'));
    conn = await connectPhone({ socket, desktopKey: pairing.key, identity: phoneKeys, secret: pairing.secret, name: 'Annas Handy', handler: demo, features: { api: 66, calls: 1, appVersion: '0.1.feed-web-e2e' } });
    conn.send({ t: 'event', e: 'chats', chats: (await demo({ t: 'chats' })).chats });
    await waitFor('Hauptansicht', () => page.eval(`S.layout === 'main' && S.app.connected && S.app.phoneApi === 66 && !!document.querySelector('#rail .rail-btn[data-section=feed]')`), 15000);
    check('Im Browser gekoppelt (über den Mesh-Node), Handy meldet Stufe 66', true);
    const has = (sel) => page.eval(`!!document.querySelector(${JSON.stringify(sel)})`);
    const text = (sel) => page.eval(`document.querySelector(${JSON.stringify(sel)})?.textContent ?? null`);
    const click = (sel) => page.eval(`(() => { const el = document.querySelector(${JSON.stringify(sel)}); if (!el) throw new Error('fehlt: ' + ${JSON.stringify(sel)}); el.click(); return true; })()`);

    await watchFiles(page);
    feed.changed();
    await waitFor('Zahl am Feed', async () => (await text('.rail-btn[data-section=feed] .rail-badge')) === '2');
    check('Leiste: „Feed“ mit der Zahl neuer Beiträge', !(await page.eval("document.querySelector('.rail-btn[data-section=feed]').disabled")));
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has(card(LUCAS, 'p1')));
    check('Zeitleiste im Browser', (await page.eval("document.querySelectorAll('#feed-list .feed-card').length")) === 30);
    const blob = await waitFor('Fotos', () => page.eval(`(() => { const imgs = [...document.querySelectorAll('${card(LUCAS, 'p1')} .feed-tile img')]; return imgs.length === 3 && imgs.every((i) => i.complete && i.naturalWidth > 0) && imgs[0].src; })()`), 10000);
    check('Fotos per „feedMedia“ als blob:-Adresse (CSP)', /^blob:/.test(blob), String(blob).slice(0, 30));
    await page.shot(shots && path.join(shots, 'feed-web-1-zeitleiste.png'));

    // Reagieren und Kommentieren.
    await click(`${card(LUCAS, 'p2')} .feed-heart`);
    await waitFor('Herz', () => last('react')?.emoji === '❤️');
    check('Reagieren: ❤️ ans Handy', last('react').post === 'p2');
    await click(`${card(LUCAS, 'p1')} .feed-body`);
    await waitFor('Beitrag', () => has('#feed-list.feed-thread .feed-card.comment'));
    await page.eval("(() => { const i = document.getElementById('feed-comment'); i.value = 'Aus dem Browser'; i.dispatchEvent(new Event('input')); i.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true })); return true; })()");
    await waitFor('Kommentar', () => last('send')?.text === 'Aus dem Browser');
    await waitFor('Kommentar steht da', () => page.eval("document.querySelectorAll('#feed-list .feed-card.comment').length === 3"));
    check('Kommentieren: „send“ mit reply, Kommentar erscheint', last('send').reply?.id === 'p1');

    // Vollbild.
    await click(`${card(LUCAS, 'p1')} .feed-tile`);
    await waitFor('Vollbild', () => page.eval("(() => { const i = document.querySelector('.viewer .v-body img'); return !!i && i.complete && i.naturalWidth > 0; })()"), 8000);
    check('Fotos im Vollbild', (await text('.viewer .v-info b')) === 'Lucas Brandt');
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");

    // Posten mit Foto: im Browser als Bytes hochgeladen (src/web/api.js feedPost).
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has('.feed-prompt'));
    await click('.feed-prompt');
    await waitFor('Dialog', () => has('.dialog.feed-compose'));
    const png = demoPng(40, 30, [60, 120, 220]).toString('base64');
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(png)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'web.png', { type: 'image/png' })); document.querySelector('.feed-compose-overlay').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); const i = document.querySelector('.feed-compose-text'); i.value = 'Aus dem Browser gepostet'; i.dispatchEvent(new Event('input')); return true; })()`);
    await waitFor('Vorschau', () => has('.feed-drafts .feed-draft img'));
    await page.shot(shots && path.join(shots, 'feed-web-2-neuer-beitrag.png'));
    await click('.feed-compose .feed-post');
    await waitFor('gepostet', () => last('send')?.text === 'Aus dem Browser gepostet', 10000);
    const posted = feed.posts.find((p) => p.text === 'Aus dem Browser gepostet');
    check('Posten mit Foto: hochgeladen, „send“ mit upload', last('send').uploads?.length === 1 && posted?.images.length === 1 && feed.images.get(posted.images[0].id)?.length === Buffer.from(png, 'base64').length);
    await waitFor('Beitrag oben', () => page.eval(`(() => { const i = document.querySelector('${card(ME, posted.id)} .feed-tile img'); return !!i && i.complete && i.naturalWidth > 0; })()`), 8000);
    check('Der eigene Beitrag steht mit seinem Foto in der Zeitleiste', true);

    // Video eines Beitrags: im Browser ganz geladen, dann aus dem Speicher.
    await click(`${card(LUCAS, 'p2')} .feed-video`);
    await waitFor('Video', () => page.eval("/^blob:/.test(document.querySelector('.viewer video.v-custom')?.src || '')"), 10000);
    check('Video: per „fileInfo“/„fileChunk“ mit feed geladen (blob:)', true);
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");

    // In Chat teilen und die Karte im Chat.
    await click(`${card(LUCAS, 'p1')} .feed-share`);
    await waitFor('Auswahl', () => has('.dialog.pick .pick-row[data-id="aa11"]'));
    await click('.dialog.pick .pick-row[data-id="aa11"]');
    await click('.dialog.pick .pick-footer .send');
    await waitFor('geteilt', () => last('share')?.post === 'p1');
    await page.eval("openChat('aa11')");
    await waitFor('Karte im Chat', () => has('#messages .feed-share-card'));
    check('Im Chat: Karte „Beitrag im Feed“', /Beitrag im Feed/.test(await text('#messages .feed-share-card')));
    await click('#messages .feed-share-card');
    await waitFor('Beitrag im Feed', () => has(`#feed-list.feed-thread [data-post="${LUCAS}/p1"]`));
    check('Klick auf die Karte öffnet den Beitrag', true);

    // ------------------------------------------------------------ Stufe 63
    const D = '.overlay:not(.leaving)';
    await page.eval("closeChat(); showSection('feed'); true");
    await waitFor('Zeitleiste', () => has(card(ME, 'p3')));
    // Bearbeiten.
    await click(`${card(ME, 'p3')} .feed-more`);
    await page.eval("[...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent.trim() === 'Bearbeiten').click()");
    await waitFor('Bearbeiten-Dialog', () => has(`${D} .dialog.feed-compose.edit`));
    await page.eval(`(() => { const i = document.querySelector('${D} .feed-compose-text'); i.value = 'Im Browser bearbeitet'; i.dispatchEvent(new Event('input')); return true; })()`);
    await click(`${D} .feed-compose .feed-post`);
    await waitFor('edit', () => last('edit')?.text === 'Im Browser bearbeitet');
    await waitFor('bearbeitet', () => has(`${card(ME, 'p3')} .feed-edited`));
    check('Bearbeiten: „edit“ ans Handy, Karte „bearbeitet“', last('edit').post === 'p3');
    await waitFor('Dialog zu', async () => !(await has(`${D} .dialog.feed-compose`)));

    // Erwähnen und Foto zusammen: mentions gehen über feedPost (src/web/api.js) mit.
    await click('.feed-prompt');
    await waitFor('Dialog', () => has(`${D} .dialog.feed-compose`));
    await page.eval(`(() => { const i = document.querySelector('${D} .feed-compose-text'); i.focus(); i.value = '@Luc'; i.setSelectionRange(4, 4); i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()`);
    await waitFor('Vorschläge', () => has('#mention-suggest .ms-item'));
    await click('#mention-suggest .ms-item');
    await waitFor('eingesetzt', () => page.eval(`document.querySelector('${D} .feed-compose-text').value === '@Lucas Brandt '`));
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(png)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'web2.png', { type: 'image/png' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('Vorschau', () => has(`${D} .feed-drafts .feed-draft img`));
    await click(`${D} .feed-compose .feed-post`);
    await waitFor('gepostet', () => last('send')?.text === '@Lucas Brandt', 10000);
    check('Erwähnen mit Foto: „send“ mit upload und mentions', last('send').uploads?.length === 1 && JSON.stringify(last('send').mentions) === JSON.stringify([{ id: LUCAS, start: 0, length: 13 }]), JSON.stringify(last('send').mentions));
    await waitFor('Erwähnung in der Karte', () => has(`#feed-list .feed-text a.feed-mention[data-mention="${LUCAS}"]`));
    check('Karte: Erwähnung hervorgehoben', true);
    await waitFor('Dialog zu', async () => !(await has(`${D} .dialog.feed-compose`)));

    // GIF: unverändert hochgeladen, im Browser als Blob geladen und im Bild-Element abgespielt.
    const gifBytes = 'R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7';
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has(`${D} .dialog.feed-compose`));
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(gifBytes)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'tanz.gif', { type: 'image/gif' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('GIF-Vorschau', () => has(`${D} .feed-drafts .feed-draft.gif img`));
    await click(`${D} .feed-compose .feed-post`);
    await waitFor('GIF gepostet', () => last('send')?.uploads?.[0]?.mime === 'image/gif', 10000);
    const gifPost = await waitFor('GIF-Beitrag', () => feed.posts.find((p) => p.gif));
    const gifSrc = await waitFor('GIF läuft', () => page.eval(`(() => { const b = document.querySelector('${card(ME, gifPost.id)} .feed-gif'); const i = b?.querySelector('img'); return !!b && b.dataset.gif === '1' && !!i && i.complete && i.naturalWidth > 0 && i.src; })()`), 10000);
    check('GIF: als Datei gepostet, per „fileInfo“/„fileChunk“ geladen (blob:) und abgespielt', /^blob:/.test(gifSrc) && feed.file(`${ME}/${gifPost.id}`)?.mime === 'image/gif', String(gifSrc).slice(0, 30));
    await waitFor('Dialog zu', async () => !(await has(`${D} .dialog.feed-compose`)));

    // Video zuschneiden: der Editor läuft im Browser mit der blob:-Adresse der gewählten Datei.
    const clip = path.join(dir, 'feed-6s.mp4');
    require('node:child_process').execFileSync('ffmpeg', ['-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=160x120:rate=10:duration=6', '-pix_fmt', 'yuv420p', '-c:v', 'libx264', '-preset', 'ultrafast', clip]);
    const mp4 = fs.readFileSync(clip).toString('base64');
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has(`${D} .dialog.feed-compose`));
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(mp4)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'clip.mp4', { type: 'video/mp4' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('Video-Vorschau', () => has(`${D} .feed-draft.video .feed-draft-trim`));
    await click(`${D} .feed-draft-trim`);
    await waitFor('Editor', () => page.eval(`/^0:00 – 0:06/.test(document.querySelector('${D} .feed-trim .trim-info')?.textContent || '')`), 10000);
    await page.eval(`(() => { const e = document.querySelector('${D} .feed-trim .trim-handle.end'); for (let i = 0; i < 4; i++) e.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowLeft', bubbles: true })); return true; })()`);
    await click(`${D} .feed-trim .feed-trim-done`);
    await waitFor('Abschnitt an der Kachel', async () => (await text(`${D} .feed-draft .feed-trim-range`)) === '0:00 – 0:04');
    await click(`${D} .feed-compose .feed-post`);
    await waitFor('Video gepostet', () => last('send')?.uploads?.[0]?.mime === 'video/mp4', 15000);
    check('Video zuschneiden: „send“ mit trimStartMs 0 und trimEndMs 4000', last('send').trimStartMs === 0 && last('send').trimEndMs === 4000, JSON.stringify({ s: last('send').trimStartMs, e: last('send').trimEndMs }));

    // ------------------------------------------------------------ Stufe 64
    await waitFor('Dialog zu', async () => !(await has(`${D} .dialog.feed-compose`)));
    // Video in der Karte: im Browser ganz geladen (blob:), stumm in Schleife.
    const videoPost = await waitFor('Video-Beitrag', () => feed.posts.find((x) => x.author === ME && x.video && x.trim));
    await waitFor('Karte mit Video', () => has(`${card(ME, videoPost.id)} .feed-video`), 8000);
    const inlineSrc = await waitFor('Video in der Karte', () => page.eval(`(() => { const v = document.querySelector('${card(ME, videoPost.id)} .feed-video[data-inline] video.feed-inline-video'); return !!v && v.muted && v.loop && v.src; })()`), 12000);
    const inlinePlays = await waitFor('Video läuft', () => page.eval(`(() => { const b = document.querySelector('${card(ME, videoPost.id)} .feed-video'); const v = b?.querySelector('video'); return !!v && b.dataset.playing === '1' && v.currentTime > 0; })()`), 10000).catch(() => false);
    check('Video in der Karte: per „fileInfo“/„fileChunk“ geladen (blob:), läuft stumm in Schleife', /^blob:/.test(inlineSrc) && inlinePlays === true, `${String(inlineSrc).slice(0, 20)} läuft=${inlinePlays}`);

    // Suche: fragt das Handy mit query.
    await page.eval("(() => { const i = document.getElementById('feed-search'); i.focus(); i.value = 'steg'; i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()");
    await waitFor('Treffer', async () => last('timeline')?.query === 'steg' && (await page.eval("document.querySelectorAll('#feed-list .feed-card').length === 1")), 8000);
    check('Suche: „timeline“ mit query, nur der Treffer', await has(card(LUCAS, 'p2')));
    await page.eval("document.getElementById('feed-search').dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); true");
    await waitFor('Suche geleert', () => page.eval("document.querySelectorAll('#feed-list .feed-card').length >= 30"), 8000);

    // „Folge mir“-Link: der QR-Code kommt mit der nachgeladenen Bibliothek (qrcode.js) – unter der CSP.
    await page.eval(`openFeedProfile('${ME}'); true`);
    await waitFor('eigener Feed', () => has('.feed-hero .feed-link-btn'), 8000);
    await click('.feed-hero .feed-link-btn');
    await waitFor('Link-Dialog', () => has(`${D} .dialog.feed-link-dialog .feed-link-field`), 8000);
    const followLink = await page.eval(`document.querySelector('${D} .feed-link-field').value`);
    await waitFor('QR-Code', () => page.eval(`(() => { const i = document.querySelector('${D} .feed-link-qr'); return !!i && /^data:image\\/svg/.test(i.src) && i.complete && i.naturalWidth > 0; })()`), 10000);
    check('„Folge mir“-Link: Link vom Handy (f=1) und QR-Code im Browser', /^meshup:\/\/add\?k=[A-Za-z0-9_-]+&n=Anna&f=1$/.test(followLink), followLink);
    await page.shot(shots && path.join(shots, 'feed-web-4-folge-mir.png'));
    await click(`${D} .dialog.feed-link-dialog .pick-head .icon-btn`);

    // Teilen mit Kommentar.
    await click('.rail-btn[data-section=feed]');
    await waitFor('Zeitleiste', () => has(card(LUCAS, 'p2')));
    await page.eval(`[...document.querySelectorAll('${card(LUCAS, 'p2')} .feed-action')][1].click()`);
    await waitFor('Kommentarfeld', () => has(`${D} .feed-boost-comment-input`));
    await page.eval(`(() => { const i = document.querySelector('${D} .feed-boost-comment-input'); i.value = 'Aus dem Browser geteilt'; i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()`);
    await click(`${D} .dialog .buttons button:last-child`);
    await waitFor('geteilt', () => last('boost')?.comment === 'Aus dem Browser geteilt');
    await waitFor('Kommentar an der Karte', async () => (await text('#feed-list .feed-card .feed-boost-comment')) === 'Aus dem Browser geteilt', 8000);
    check('Teilen mit Kommentar: „boost“ mit comment, der Text steht über dem Original', true);

    // Entwurf des Handys.
    feed.draft = 'Am Handy angefangen';
    await click('.feed-prompt');
    await waitFor('Entwurf geladen', () => page.eval(`document.querySelector('${D} .feed-compose-text')?.value === 'Am Handy angefangen'`), 8000);
    await page.eval(`(() => { const i = document.querySelector('${D} .feed-compose-text'); i.value = 'Im Browser weitergeschrieben'; i.dispatchEvent(new Event('input', { bubbles: true })); document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); return true; })()`);
    await waitFor('Entwurf am Handy', () => feed.draft === 'Im Browser weitergeschrieben', 8000);
    check('Entwurf: geladen, beim Schließen ohne Rückfrage am Handy gespeichert', !(await has(`${D} .dialog`)));
    feed.draft = '';

    // Feed-Einstellungen.
    await click('.side-head .feed-settings-btn');
    await waitFor('Einstellungen', () => has('.settings-list.feed-settings .feed-pref-notifyReactions input'), 8000);
    await click('.feed-settings .feed-pref-notifyReactions input');
    await waitFor('Schalter', () => last('setPrefs')?.notifyReactions === false && feed.prefs.notifyReactions === false, 8000);
    await click('.feed-settings input[name="feed-keep"][value="0"]');
    await waitFor('Aufbewahrung', () => feed.prefs.keepDays === 0, 8000);
    check('Feed-Einstellungen: Schalter und Aufbewahrung gehen ans Handy („setPrefs“)', true);
    await page.shot(shots && path.join(shots, 'feed-web-5-einstellungen.png'));
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); true");
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline'));

    // Blockieren am Beitrag.
    feed.handle({ action: 'mute', key: TOM, muted: false });
    feed.requests.pop();
    feed.changed();
    await waitFor('Toms Beitrag', () => has(card(TOM, 'p4')), 8000);
    await click(`${card(TOM, 'p4')} .feed-more`);
    await page.eval("[...document.querySelectorAll('.menu:not(.leaving) button')].find((b) => b.textContent.trim() === 'Tom Kälkert blockieren').click()");
    await waitFor('Rückfrage', () => has(`${D} .dialog .buttons button.danger`));
    await click(`${D} .dialog .buttons button.danger`);
    await waitFor('blockiert', async () => last('block')?.key === TOM && !(await has(card(TOM, 'p4'))), 8000);
    check('Blockieren am Beitrag: Rückfrage, „block“ ans Handy, Beiträge weg', feed.blocked.has(TOM));

    // Hinweise: Ereignis „feedNotice“ → Benachrichtigung des Browsers (hier eine Attrappe mit Erlaubnis) → Klick öffnet den Beitrag.
    await page.eval("(() => { window.__notes = []; window.Notification = class { constructor(title, o) { this.title = title; this.o = o; window.__notes.push(this); } close() {} static get permission() { return 'granted'; } }; showSection('chats'); return true; })()");
    feed.notice({ kind: 'comment', key: LUCAS, author: ME, post: 'p3', text: 'Aus dem Netz' });
    await waitFor('Benachrichtigung', () => page.eval('window.__notes.length === 1'));
    const noted = await page.eval('(() => { const n = window.__notes[0]; return { title: n.title, body: n.o.body, tag: n.o.tag }; })()');
    check('Hinweis: Benachrichtigung des Browsers mit Titel, Text und Kennung', noted.title === 'Lucas Brandt hat deinen Beitrag kommentiert' && noted.body === 'Aus dem Netz' && noted.tag === 'feed:comment:p3', JSON.stringify(noted));
    await page.eval('window.__notes[0].onclick(); true');
    await waitFor('Beitrag aus der Benachrichtigung', () => has(`#feed-list.feed-thread [data-post="${ME}/p3"]`));
    check('Klick auf die Benachrichtigung öffnet den Beitrag im Bereich „Feed“', (await page.eval('S.sideMode')) === 'feed');
    // Mit `item` und einem Browser, der Knöpfe kann: über den Service Worker (hier nachgebaut), mit „Gefällt mir“/„Antworten“;
    // der Knopf kommt als Nachricht des Service Workers zurück und setzt ❤️ auf den Kommentar.
    await page.eval("(() => { const sw = navigator.serviceWorker; window.__swNotes = []; window.Notification.maxActions = 2; Object.defineProperty(sw, 'controller', { get: () => ({}), configurable: true }); Object.defineProperty(sw, 'ready', { get: () => Promise.resolve({ showNotification: (title, o) => { window.__swNotes.push({ title, o }); return Promise.resolve(); } }), configurable: true }); return true; })()");
    feed.notice({ kind: 'comment', key: LUCAS, author: ME, post: 'p2', text: 'Mit Knopf', item: 'c1' });
    await waitFor('Benachrichtigung mit Knöpfen', () => page.eval('window.__swNotes.length === 1'));
    const acted = await page.eval('(() => { const n = window.__swNotes[0]; return { body: n.o.body, actions: n.o.actions.map((a) => a.action + ":" + a.title).join(","), plain: window.__notes.length }; })()');
    check('Hinweis mit `item`: Benachrichtigung über den Service Worker mit „Gefällt mir“ und „Antworten“', acted.body === 'Mit Knopf' && acted.actions === 'like:Gefällt mir,reply:Antworten' && acted.plain === 1, JSON.stringify(acted));
    await page.eval("navigator.serviceWorker.dispatchEvent(new MessageEvent('message', { data: { t: 'meshup-feed-note', action: 'like', note: window.__swNotes[0].o.data } })); true");
    await waitFor('„Gefällt mir“ aus der Benachrichtigung', () => last('react')?.post === 'c1' && last('react')?.author === LUCAS, 8000);
    await page.eval("(() => { window.Notification.maxActions = 0; return true; })()");
    feed.notice({ kind: 'follow', key: LUCAS });
    await waitFor('zweite Benachrichtigung', () => page.eval('window.__notes.length === 2'));
    await page.eval('window.__notes[1].onclick(); true');
    await waitFor('Feed des Kontos', async () => (await has('#feed-list.feed-profile .feed-hero')) && /Lucas Brandt/.test((await text('.feed-hero h2')) || ''));
    check('Neuer Follower: Klick öffnet den Feed des Kontos', (await page.eval('window.__notes[1].title')) === 'Lucas Brandt folgt dir jetzt');
    // Stufe 64: Folge-Anfrage – der Klick auf die Benachrichtigung führt zu Personen → Follower; dort annehmen.
    await page.eval("showSection('chats'); true");
    feed.request(NORA);
    await waitFor('Benachrichtigung zur Anfrage', () => page.eval('window.__notes.length === 3'));
    await page.eval('window.__notes[2].onclick(); true');
    await waitFor('Anfrage', () => has(`.feed-request-row[data-key="${NORA}"]`), 8000);
    await page.shot(shots && path.join(shots, 'feed-web-6-anfrage.png'));
    await click(`.feed-request-row[data-key="${NORA}"] .feed-request-accept`);
    await waitFor('angenommen', async () => last('answerRequest')?.accept === true && feed.people.get(NORA).follower === true && !(await has('.feed-request-row')), 8000);
    check('Folge-Anfrage: Benachrichtigung „… möchte dir folgen“ → Personen → Follower → „Annehmen“', (await page.eval('window.__notes[2].title')) === 'Nora Lindqvist möchte dir folgen');

    // ---------------------------------------------------------------- Stufe 65
    await page.eval("showSection('feed'); true");
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline .feed-card'));
    // Umfrage: anzeigen, abstimmen, zurücknehmen.
    const pollRows = (sel) => page.eval(`[...document.querySelectorAll('${sel} .feed-poll .poll-opt')].map((b) => [b.querySelector('.poll-text').textContent, b.querySelector('.feed-poll-count b').textContent, b.querySelector('.feed-poll-count span').textContent, b.classList.contains('mine') ? 1 : 0].join('/')).join('|')`);
    feed.arrive({ author: LUCAS, id: 'poll1', text: 'Grillen am Samstag?', poll: { options: ['Ja', 'Nein'], counts: [1, 1], endsAt: 0, myVote: -1 } });
    await waitFor('Umfrage', () => has(`${card(LUCAS, 'poll1')} .feed-poll`));
    await click(`${card(LUCAS, 'poll1')} .poll-opt[data-option="0"]`);
    await waitFor('Stimme', async () => JSON.stringify(last('vote')?.options) === '[0]' && (await pollRows(card(LUCAS, 'poll1'))) === 'Ja/67 %/2/1|Nein/33 %/1/0');
    check('Umfrage im Browser: Zeilen mit Prozent und Zahl, „vote“ ans Handy', (await text(`${card(LUCAS, 'poll1')} .feed-poll-foot`)) === '3 Stimmen');
    await click(`${card(LUCAS, 'poll1')} .poll-opt[data-option="0"]`);
    await waitFor('zurückgenommen', async () => JSON.stringify(last('vote')?.options) === '[]' && (await pollRows(card(LUCAS, 'poll1'))) === 'Ja/50 %/1/0|Nein/50 %/1/0');
    check('Umfrage: Stimme zurückgenommen', true);
    await page.shot(shots && path.join(shots, 'feed-web-7-umfrage.png'));
    // „Später posten“ mit Foto und Umfrage: hochladen, dann „feed“ schedule – nichts wird gepostet.
    const C = `${D} .dialog.feed-compose`;
    const field = (sel, value) => page.eval(`(() => { const i = document.querySelector(${JSON.stringify(sel)}); if (!i) throw new Error('fehlt: ' + ${JSON.stringify(sel)}); i.focus(); i.value = ${JSON.stringify(value)}; i.dispatchEvent(new Event('input', { bubbles: true })); return true; })()`);
    await click('.side-head .feed-new');
    await waitFor('Dialog', () => has(C));
    await field(`${C} .feed-compose-text`, 'Später aus dem Browser?');
    await click(`${C} .feed-add-poll`);
    await waitFor('Felder', () => page.eval(`document.querySelectorAll('${C} .feed-poll-input').length === 2`));
    await page.eval(`(() => { const f = document.querySelectorAll('${C} .feed-poll-input'); ['Ja', 'Nein'].forEach((v, i) => { f[i].value = v; f[i].dispatchEvent(new Event('input', { bubbles: true })); }); return true; })()`);
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(png)}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'spaeter.png', { type: 'image/png' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('Vorschau', () => has(`${C} .feed-drafts .feed-draft`));
    const planFrom = Date.now();
    await click(`${C} .feed-later`);
    await waitFor('Zeitwahl', () => has(`${D} .dialog.feed-schedule [data-choice="day"]`));
    await click(`${D} .dialog.feed-schedule [data-choice="day"]`);
    await waitFor('geplant', () => last('schedule')?.text === 'Später aus dem Browser?', 15000);
    const planned = last('schedule');
    check('Planen im Browser: Foto hochgeladen, „schedule“ mit at, poll und uploads', planned.at >= planFrom + 86400000 && planned.uploads.length === 1 && JSON.stringify(planned.poll) === JSON.stringify({ options: ['Ja', 'Nein'], days: 1 }) && feed.scheduled.length === 1 && !feed.posts.some((x) => x.text === 'Später aus dem Browser?'), JSON.stringify(planned));
    await waitFor('Dialog zu', async () => !(await has(D)));
    await page.eval(`openFeedProfile('${ME}'); true`);
    await waitFor('Liste „Geplant“', () => has('#feed-list .feed-scheduled .feed-scheduled-row'));
    const thumb = await waitFor('Vorschaubild', () => page.eval("(() => { const i = document.querySelector('#feed-list .feed-scheduled-thumb img'); return i && i.complete && i.naturalWidth > 0 && i.src; })()"));
    check('Geplant im eigenen Feed: Zeit, Text, „Foto · Umfrage“, Vorschaubild als blob:', /^blob:/.test(thumb) && /^Wird gepostet: morgen, /.test(await text('#feed-list .feed-scheduled-when')) && (await text('#feed-list .feed-scheduled-parts')) === 'Foto · Umfrage');
    await page.shot(shots && path.join(shots, 'feed-web-8-geplant.png'));
    await click('#feed-list .feed-scheduled-now');
    await waitFor('gepostet', async () => !!last('postScheduled') && !(await has('#feed-list .feed-scheduled')) && feed.posts.some((x) => x.text === 'Später aus dem Browser?'));
    check('„Jetzt posten“: Zeile weg, Beitrag mit Umfrage im Feed', !!feed.posts.find((x) => x.text === 'Später aus dem Browser?').poll);
    // Fotos in hoher Qualität: Schalter; die volle Datei kommt als Blob über die Datei-Anfragen.
    await page.eval("openFeedPage({ kind: 'settings' }); true");
    await waitFor('Schalter', () => has('.feed-settings .feed-pref-hqPhotos input'));
    await click('.feed-settings .feed-pref-hqPhotos input');
    await waitFor('hqPhotos', () => last('setPrefs')?.hqPhotos === true && feed.prefs.hqPhotos === true);
    check('Feed-Einstellungen: „Fotos in hoher Qualität“ geht ans Handy', /nicht über das Postfach eines Mesh-Nodes/.test(await text('.feed-settings .feed-pref-hqPhotos .set-sub')));
    await page.eval("showSection('feed'); true");
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline .feed-card'));
    feed.images.set('feed_hq1-0123456789ab.jpg', demoPng(80, 60, [10, 120, 200]));
    feed.addHqPhoto(LUCAS, 'hq1', 0, demoPng(400, 300, [10, 120, 200]), false);
    feed.arrive({ author: LUCAS, id: 'hq1', text: 'Panorama in hoher Qualität', images: [{ id: 'feed_hq1-0123456789ab.jpg', w: 800, h: 600 }] });
    const tile = `${card(LUCAS, 'hq1')} .feed-tile`;
    await waitFor('Vorschau', () => page.eval(`document.querySelector('${tile} img')?.naturalWidth === 80`));
    check('Datei am Handy noch nicht da: Vorschau mit der Marke „HD“ an der Kachel', (await text(`${card(LUCAS, 'hq1')} .feed-cell > .feed-load .feed-load-label`)) === 'HD');
    await click(tile);
    await waitFor('Hinweis im Vollbild', () => page.eval("document.querySelector('.viewer .feed-hq-loading')?.hidden === false"));
    await waitFor('Laden am Handy angestoßen', () => feed.photos.get(`${LUCAS}/hq1#0`).wanted === true);
    feed.photoArrived(LUCAS, 'hq1', 0);
    const full = await waitFor('volle Datei im Vollbild', () => page.eval("(() => { const v = document.querySelector('.viewer .feed-photo-view'); const i = v?.querySelector('img'); return v?.dataset.full === '1' && i.naturalWidth === 400 && i.src; })()"), 15000);
    check('Vollbild: erst Vorschau mit Hinweis, dann die volle Datei als blob: (fileInfo/fileChunk mit feed + photo)', /^blob:/.test(full));
    await page.shot(shots && path.join(shots, 'feed-web-9-foto-voll.png'));
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); true");
    await waitFor('Vollbild zu', async () => !(await has('.viewer')));
    await waitFor('volle Datei in der Karte', () => page.eval(`(() => { const t = document.querySelector('${tile}'); return t?.dataset.full === '1' && t.querySelector('img').naturalWidth === 400 && !t.parentElement.querySelector('.feed-load'); })()`));
    check('Karte: die volle Datei, die Marke „HD“ ist weg', true);

    // ---------------------------------------------------------------- Stufe 66
    // Mehrfachauswahl: mehrere Antworten, „vote“ mit der ganzen Stimme; Anteile an den Abstimmenden.
    feed.arrive({ author: LUCAS, id: 'poll3', text: 'Was bringt ihr mit?', poll: { options: ['Salat', 'Brot'], counts: [1, 1], endsAt: 0, myVote: -1, multi: true, voters: 1 } });
    const poll3 = card(LUCAS, 'poll3');
    await waitFor('Mehrfachauswahl', () => has(`${poll3} .feed-poll.multi`));
    await click(`${poll3} .poll-opt[data-option="0"]`);
    await waitFor('erste Antwort', () => JSON.stringify(last('vote')?.options) === '[0]');
    await click(`${poll3} .poll-opt[data-option="1"]`);
    await waitFor('zweite Antwort', async () => JSON.stringify(last('vote')?.options) === '[0,1]' && (await pollRows(poll3)) === 'Salat/100 %/2/1|Brot/100 %/2/1');
    check('Mehrfachauswahl im Browser: eckige Kästchen, mehrere Antworten, „2 Personen haben abgestimmt“', (await text(`${poll3} .feed-poll-foot`)) === '2 Personen haben abgestimmt' && (await text(`${poll3} .feed-poll-label`)) === 'Umfrage · Mehrfachauswahl' && (await page.eval(`getComputedStyle(document.querySelector('${poll3} .poll-mark')).borderTopLeftRadius`)) === '6px');
    // Eigene Umfrage: Stimmen ansehen, vorzeitig beenden.
    const ownPoll = feed.handle({ action: 'send', text: 'Wann passt es?', poll: { options: ['Freitag', 'Samstag'], days: 3, multi: true } }).post;
    feed.changed();
    feed.voteArrived(ownPoll, LUCAS, [0, 1]);
    const own = card(ME, ownPoll);
    await waitFor('eigene Umfrage mit Stimme', () => has(`${own} .feed-poll-votes`));
    await click(`${own} .feed-poll-votes`);
    await waitFor('Stimmen ansehen', () => has(`${D}.feed-voters-overlay .feed-voter-row`));
    const voters = await page.eval(`[...document.querySelectorAll('${D}.feed-voters-overlay .feed-voters-option, ${D}.feed-voters-overlay .feed-row-name')].map((e) => e.textContent).join('|')`);
    check('Stimmen ansehen im Browser: je Antwort die Namen', voters === 'Freitag · 1|Lucas Brandt|Samstag · 1|Lucas Brandt' && last('voters').post === ownPoll, voters);
    await page.shot(shots && path.join(shots, 'feed-web-10-stimmen.png'));
    await page.eval("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); true");
    await waitFor('Dialog zu', async () => !(await has(D)));
    await click(`${own} .feed-more`);
    await page.eval("(() => { const b = [...document.querySelectorAll('.menu:not(.leaving) button')].find((x) => x.textContent.trim() === 'Umfrage beenden'); if (!b) throw new Error('Menüeintrag fehlt'); b.click(); return true; })()");
    await waitFor('Rückfrage', () => page.eval(`document.querySelector('${D} .dialog h3')?.textContent === 'Umfrage beenden?'`));
    await page.eval(`document.querySelector('${D} .dialog .buttons button:last-child').click(); true`);
    await waitFor('beendet', async () => last('endPoll')?.post === ownPoll && (await has(`${own} .feed-poll.ended`)));
    check('Umfrage beenden im Browser: Rückfrage, „endPoll“, die Karte ist gesperrt', (await text(`${own} .feed-poll-label`)) === 'Umfrage beendet' && (await page.eval(`[...document.querySelectorAll('${own} .poll-opt')].every((b) => b.disabled)`)));
    // Geplanten Beitrag bearbeiten: neuer Text an Ort und Stelle; eine neue Datei geht als Bytes hoch und ersetzt die Kopie.
    feed.uploads.set('upload-web-plan', { name: 'plan.png', bytes: Buffer.from(png, 'base64') });
    const planAt = Date.now() + 3 * 3600000;
    const planId = feed.handle({ action: 'schedule', text: 'Geplant im Browser', at: planAt, uploads: [{ upload: 'upload-web-plan' }] }).scheduled;
    await page.eval(`openFeedProfile('${ME}'); true`);
    await waitFor('Bearbeiten', () => has(`#feed-list .feed-scheduled-row[data-scheduled="${planId}"] .feed-scheduled-edit`));
    await click(`#feed-list .feed-scheduled-row[data-scheduled="${planId}"] .feed-scheduled-edit`);
    await waitFor('Dialog', () => has(`${C}.planned .feed-draft.kept`));
    await waitFor('Vorschaubild der Kopie', () => page.eval(`/^blob:/.test(document.querySelector('${C} .feed-draft.kept img')?.src || '')`));
    await field(`${C} .feed-compose-text`, 'Im Browser bearbeitet');
    await click(`${C} .feed-post`);
    await waitFor('gespeichert', () => last('editScheduled')?.text === 'Im Browser bearbeitet');
    check('Geplanten Beitrag bearbeiten im Browser: „editScheduled“ – Zeitpunkt und Kopie bleiben', last('editScheduled').scheduled === planId && last('editScheduled').at === planAt && last('editScheduled').media === 'keep' && feed.scheduled.find((x) => x.id === planId).files.length === 1);
    await waitFor('Dialog zu', async () => !(await has(D)));
    await waitFor('Zeile zieht nach', async () => (await text(`#feed-list .feed-scheduled-row[data-scheduled="${planId}"] .feed-scheduled-text`)) === 'Im Browser bearbeitet');
    await click(`#feed-list .feed-scheduled-row[data-scheduled="${planId}"] .feed-scheduled-edit`);
    await waitFor('Dialog', () => has(`${C}.planned .feed-draft.kept`));
    const newPng = demoPng(64, 48, [20, 200, 120]);
    await page.eval(`(() => { const bytes = Uint8Array.from(atob(${JSON.stringify(newPng.toString('base64'))}), (c) => c.charCodeAt(0)); const dt = new DataTransfer(); dt.items.add(new File([bytes], 'neu.png', { type: 'image/png' })); document.querySelector('.feed-compose-overlay:not(.leaving)').dispatchEvent(new DragEvent('drop', { dataTransfer: dt, bubbles: true, cancelable: true })); return true; })()`);
    await waitFor('neue Vorschau', async () => (await has(`${C} .feed-draft:not(.kept)`)) && !(await has(`${C} .feed-draft.kept`)));
    await page.shot(shots && path.join(shots, 'feed-web-11-geplant-bearbeiten.png'));
    await click(`${C} .feed-post`);
    await waitFor('ersetzt', () => last('editScheduled')?.uploads?.length === 1, 15000);
    const replaced = feed.scheduled.find((x) => x.text === 'Im Browser bearbeitet');
    check('Neue Datei im Browser: als Bytes hochgeladen, „editScheduled“ mit uploads – der neue Plan ersetzt den alten', last('editScheduled').scheduled === planId && feed.scheduled.length === 1 && replaced.id !== planId && replaced.files[0].bytes.length === newPng.length);
    await waitFor('Dialog zu', async () => !(await has(D)));
    feed.handle({ action: 'cancelScheduled', scheduled: replaced.id });
    // Große Datei auf Klick: Foto über 8 MB – Knopf mit Größe, Fortschritt, danach das volle Foto als blob: in der Karte.
    await page.eval("showSection('feed'); true");
    await waitFor('Zeitleiste', () => has('#feed-list.feed-timeline .feed-card'));
    feed.images.set('feed_big1-0123456789ab.jpg', demoPng(60, 40, [200, 90, 30]));
    feed.addHqPhoto(LUCAS, 'big1', 0, Buffer.concat([demoPng(300, 200, [200, 90, 30]), Buffer.alloc(9 * 1024 * 1024)]), true);
    feed.arrive({ author: LUCAS, id: 'big1', text: 'Sehr großes Foto', images: [{ id: 'feed_big1-0123456789ab.jpg', w: 900, h: 600 }] });
    const bigCell = `${card(LUCAS, 'big1')} .feed-cell`;
    await waitFor('Vorschau', () => page.eval(`document.querySelector('${bigCell} .feed-tile img')?.naturalWidth === 60`));
    const bigLabel = await waitFor('Knopf', () => text(`${bigCell} > .feed-load .feed-load-label`));
    check('Foto über 8 MB im Browser: Vorschau mit Knopf „HD · 9 MB“', /^HD · 9(,\d)? MB$/.test(bigLabel), bigLabel);
    await page.eval(`window.__feedPct = []; window.__feedOrig = onFeedTransfer; onFeedTransfer = (ev) => { window.__feedOrig(ev); const b = document.querySelector('${bigCell} > .feed-load'); if (b) window.__feedPct.push(b.querySelector('.feed-load-pct').textContent); }; true`);
    await click(`${bigCell} > .feed-load`);
    const bigSrc = await waitFor('volles Foto', () => page.eval(`(() => { const t = document.querySelector('${bigCell} .feed-tile'); const i = t?.querySelector('img'); return t?.dataset.full === '1' && i.naturalWidth === 300 && !document.querySelector('${bigCell} > .feed-load') && i.src; })()`), 60000);
    const pct = await page.eval('window.__feedPct');
    check('Auf Klick im Browser: Fortschritt am Knopf, danach das volle Foto als blob: in der Karte', /^blob:/.test(bigSrc) && pct.some((x) => /^\d+ %$/.test(x)), JSON.stringify(pct.slice(0, 4)));
    await page.eval('onFeedTransfer = window.__feedOrig; true');
    await page.shot(shots && path.join(shots, 'feed-web-12-grosses-foto.png'));

    // Schmal wie auf einem Handy im Browser.
    await page.send('Emulation.setDeviceMetricsOverride', { width: 390, height: 800, deviceScaleFactor: 1, mobile: true });
    await page.eval("closeChat(); showSection('feed'); true");
    await waitFor('Zeitleiste schmal', () => has('#feed-list .feed-card'));
    const narrow = await page.eval("(() => { const c = document.querySelector('#feed-list .feed-card').getBoundingClientRect(); return [Math.round(c.width), document.documentElement.scrollWidth <= window.innerWidth, !!document.querySelector('#rail .rail-btn[data-section=feed]')]; })()");
    check('Schmal (390 px): Karten füllen die Breite, „Feed“ in der Leiste unten', narrow[0] > 320 && narrow[1] && narrow[2], narrow.join(' '));
    await page.shot(shots && path.join(shots, 'feed-web-3-schmal.png'));

    await waitFor('Dateien freigegeben', async () => !(await openFiles(page)).length, 5000).catch(() => {});
    const held = await openFiles(page);
    check('Gepostete bzw. verworfene Dateien bleiben nicht im Speicher der Seite', held.length === 0, held.join(', '));

    const problems = page.problems.filter((p) => !/Verbindung abgelehnt|Service Worker/.test(p));
    check('Keine Fehler in der Seite', problems.length === 0, problems.slice(0, 3).join(' | '));
    const csp = await page.eval('window.__csp');
    check('Keine Verstöße gegen die CSP', csp.length === 0, csp.slice(0, 3).join(' | '));
  } catch (e) {
    check('Ablauf', false, e.message);
    await page?.shot(path.join(dir, 'fehler.png')).catch(() => {});
  } finally {
    page?.close();
    conn?.close();
    phone?.close();
    electron.quit();
    server.close();
    await node.close();
  }
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} Prüfungen bestanden`);
  if (!process.argv.includes('--keep') && !failed.length && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  process.exit(failed.length ? 1 : 0);
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
