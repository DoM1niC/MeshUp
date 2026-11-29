'use strict';

/**
 * Ende-zu-Ende-Test: Feed in MeshUp im Browser (Funktionsstufe 62), ohne Emulator – derselbe Aufbau wie web-e2e.js: ein
 * lokaler Mesh-Node mit WebSocket, der Web-Build hinter einem HTTP-Server mit der strengen CSP von meshup.3xd.eu, ein
 * unsichtbares Electron-Fenster, das ihn als gewöhnliche Webseite lädt, und das simulierte Handy mit dem Beispiel-Feed
 * (phone-sim.js DemoFeed), das sich über den Node verbindet. Die Oberfläche selbst prüft feed-e2e.js; hier, was im Browser
 * anders läuft (src/web/api.js): Bilder per „feedMedia“ als Blob, Posten mit Fotos (hochladen, dann „feed“ send), das Video
 * eines Beitrags über „fileInfo“/„fileChunk“, die Karte im Chat – alles unter der CSP.
 *
 *   node tools/feed-web-e2e.js [--dir <Datenordner>] [--http-port 47492] [--debug-port 9392] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const path = require('node:path');
const { KeyPair } = require('../src/shared/noise');
const { connectPhone, phoneAtRelay, parsePairing, demoHandler, DemoFeed, demoPng } = require('./phone-sim');
const { build } = require('./build-web');
const { Page, serveSite, startWindow, waitFor } = require('./web-harness');
const { Relay } = require('../../relay/src/relay');
const { KeyPair: RelayKeyPair } = require('../../relay/src/noise');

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

const { LUCAS, ME } = DemoFeed;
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

  const relay = new Relay({ identity: RelayKeyPair.generate(), name: 'e2e-node' });
  const relayPort = await relay.listen(0, '127.0.0.1');
  const wsPort = await relay.listenWs(0, '127.0.0.1', { origins: [`http://127.0.0.1:${httpPort}`] });
  const wsUrl = `ws://127.0.0.1:${wsPort}/ws`;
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
    phone = await phoneAtRelay({ host: '127.0.0.1', port: relayPort, identity: phoneKeys, watch: [pairing.key.toString('hex')] });
    const socket = await phone.tunnel(pairing.key.toString('hex'));
    conn = await connectPhone({ socket, desktopKey: pairing.key, identity: phoneKeys, secret: pairing.secret, name: 'Annas Handy', handler: demo, features: { api: 62, calls: 1, appVersion: '0.1.feed-web-e2e' } });
    conn.send({ t: 'event', e: 'chats', chats: (await demo({ t: 'chats' })).chats });
    await waitFor('Hauptansicht', () => page.eval(`S.layout === 'main' && S.app.connected && S.app.phoneApi === 62 && !!document.querySelector('#rail .rail-btn[data-section=feed]')`), 15000);
    check('Im Browser gekoppelt (über den Mesh-Node), Handy meldet Stufe 62', true);
    const has = (sel) => page.eval(`!!document.querySelector(${JSON.stringify(sel)})`);
    const text = (sel) => page.eval(`document.querySelector(${JSON.stringify(sel)})?.textContent ?? null`);
    const click = (sel) => page.eval(`(() => { const el = document.querySelector(${JSON.stringify(sel)}); if (!el) throw new Error('fehlt: ' + ${JSON.stringify(sel)}); el.click(); return true; })()`);

    feed.changed();
    await waitFor('Punkt am Feed', () => has('.rail-btn[data-section=feed] .rail-badge.dot'));
    check('Leiste: „Feed“ mit Punkt bei neuen Beiträgen', !(await page.eval("document.querySelector('.rail-btn[data-section=feed]').disabled")));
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

    // Schmal wie auf einem Handy im Browser.
    await page.send('Emulation.setDeviceMetricsOverride', { width: 390, height: 800, deviceScaleFactor: 1, mobile: true });
    await page.eval("closeChat(); showSection('feed'); true");
    await waitFor('Zeitleiste schmal', () => has('#feed-list .feed-card'));
    const narrow = await page.eval("(() => { const c = document.querySelector('#feed-list .feed-card').getBoundingClientRect(); return [Math.round(c.width), document.documentElement.scrollWidth <= window.innerWidth, !!document.querySelector('#rail .rail-btn[data-section=feed]')]; })()");
    check('Schmal (390 px): Karten füllen die Breite, „Feed“ in der Leiste unten', narrow[0] > 320 && narrow[1] && narrow[2], narrow.join(' '));
    await page.shot(shots && path.join(shots, 'feed-web-3-schmal.png'));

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
    relay.close();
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
