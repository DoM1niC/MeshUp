'use strict';

/**
 * Ende-zu-Ende-Test „Karte wie in der App“ (Stufe 24, renderer/map.js) am Computer ohne echtes Handy. Startet MeshUp
 * unsichtbar und koppelt ein simuliertes Handy (phone-sim.js): Im Chat mit Lucas ein fester Standort von ihm, er teilt
 * außerdem gerade live, und ich teile meinen. Geprüft wird über das DevTools-Protokoll:
 *
 *  - Klick aufs Kartenbild öffnet die Karte (nicht OpenStreetMap): Titel „Standort“, Kacheln vom Handy („mapTile“, auf der
 *    Platte gemerkt), Nadeln auf der Karte, rechts „Auf der Karte“ mit Status wie in der App, geöffneter Standort zuerst,
 *  - Zoomen mit Knopf und Mausrad, Verschieben mit der Maus (dann folgt die Karte niemandem mehr),
 *  - Klick auf Lucas in der Liste: gewählt, die Karte folgt ihm – bewegt er sich (Ereignis „liveMap“), gleitet sie mit,
 *  - „Beenden“ bei mir: „liveStop“ ans Handy, danach bin ich nicht mehr auf der Karte,
 *  - „Live-Standorte“ im Menü, solange jemand teilt; Escape schließt die Karte,
 *  - Kartenausschnitte am Handy aus: neutrales Raster mit Hinweis,
 *  - älteres Handy (Stufe 23): Kartenbild öffnet wie bisher OpenStreetMap, kein „Live-Standorte“.
 *
 *   node tools/map-e2e.js [--dir <absoluter Datenordner>] [--port 47567] [--debug-port 9425] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { KeyPair } = require('../src/main/noise');
const { connectPhone, parsePairing, demoHandler, demoPng } = require('./phone-sim');

const ROOT = path.join(__dirname, '..');
const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
};
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  console.log(`${ok ? '✔' : '✘'} ${name}${detail ? ` – ${detail}` : ''}`);
  return !!ok;
}

async function waitFor(what, fn, timeout = 8000, interval = 50) {
  const until = Date.now() + timeout;
  let last;
  for (;;) {
    try {
      last = await fn();
      if (last) return last;
    } catch (e) {
      last = e;
    }
    if (Date.now() > until) throw new Error(`Zeitüberschreitung: ${what}${last instanceof Error ? ` (${last.message})` : ''}`);
    await sleep(interval);
  }
}

/** Seite der Oberfläche über das DevTools-Protokoll (wie in story-e2e.js). */
class Page {
  static async open(port) {
    const target = await waitFor(
      'Seite der Oberfläche',
      async () => (await (await fetch(`http://127.0.0.1:${port}/json/list`)).json()).find((t) => t.type === 'page' && /index\.html$/.test(t.url)),
      30000,
      250,
    );
    const ws = new WebSocket(target.webSocketDebuggerUrl);
    await new Promise((resolve, reject) => {
      ws.onopen = resolve;
      ws.onerror = reject;
    });
    return new Page(ws);
  }

  constructor(ws) {
    this.ws = ws;
    this.next = 1;
    this.pending = new Map();
    this.problems = [];
    ws.onmessage = (e) => {
      const m = JSON.parse(e.data);
      if (m.method === 'Runtime.consoleAPICalled' && (m.params.type === 'error' || m.params.type === 'warning')) {
        this.problems.push(`${m.params.type}: ${m.params.args.map((a) => a.value ?? a.description ?? '').join(' ')}`);
      } else if (m.method === 'Runtime.exceptionThrown') {
        this.problems.push(`exception: ${m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text}`);
      }
      const p = this.pending.get(m.id);
      if (!p) return;
      this.pending.delete(m.id);
      if (m.error) p.reject(new Error(m.error.message));
      else p.resolve(m.result);
    };
  }

  send(method, params = {}) {
    const id = this.next++;
    this.ws.send(JSON.stringify({ id, method, params }));
    return new Promise((resolve, reject) => this.pending.set(id, { resolve, reject }));
  }

  async eval(expression) {
    const r = await this.send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (r.exceptionDetails) throw new Error(r.exceptionDetails.exception?.description || r.exceptionDetails.text);
    return r.result.value;
  }

  async mouse(type, x, y, extra = {}) {
    await this.send('Input.dispatchMouseEvent', { type, x, y, button: 'left', buttons: type === 'mouseReleased' ? 0 : 1, clickCount: 1, ...extra });
  }

  async key(key, code = key) {
    const vk = { Escape: 27 }[key] || 0;
    await this.send('Input.dispatchKeyEvent', { type: 'keyDown', key, code, windowsVirtualKeyCode: vk, nativeVirtualKeyCode: vk });
    await this.send('Input.dispatchKeyEvent', { type: 'keyUp', key, code, windowsVirtualKeyCode: vk, nativeVirtualKeyCode: vk });
    await sleep(80);
  }

  async shot(dir, name, dark = false) {
    if (!dir) return;
    await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' }] });
    await this.eval('LIVE.view?.refresh()');
    await sleep(dark ? 700 : 500);
    const r = await this.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(dir, `${name}${dark ? '-dunkel' : ''}.png`), Buffer.from(r.data, 'base64'));
    if (dark) {
      await this.send('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: 'light' }] });
      await this.eval('LIVE.view?.refresh()');
    }
  }

  close() {
    this.ws.close();
  }
}

/** Handy mit Standorten im Chat mit Lucas (aa11) und laufenden Live-Standorten; merkt sich Anfragen. */
function mapPhone() {
  const demo = demoHandler();
  const now = Date.now();
  const min = 60000;
  const lucas = 'a1'.repeat(32);
  const me = 'ab'.repeat(32);
  const state = {
    lucas: { lat: 52.5208, lon: 13.4094, updated: now - 3 * min },
    own: true,
    mapsOff: false,
    push: null,
  };
  const msg = (id, o) => ({ id, outgoing: false, sender: 'Lucas Brandt', senderKey: lucas, senderAvatarId: null, kind: 6, text: '', time: now - 20 * min, status: 3, deleted: false, forwarded: false, system: false, image: null, voice: null, file: null, link: null, location: null, reply: null, reactions: [], ...o });
  const messages = () => [
    msg('loc1', { text: 'Café am Kanal\nPaul-Lincke-Ufer 42, Berlin', location: { lat: 52.4945, lon: 13.4268, accuracy: 12, live: false, until: 0, inNetwork: false, updated: 0 } }),
    msg('live1', { time: now - 15 * min, location: { lat: state.lucas.lat, lon: state.lucas.lon, accuracy: 20, live: true, until: now + 45 * min, inNetwork: false, updated: state.lucas.updated } }),
  ];
  const live = () => [
    { message: 'live1', chat: 'aa11', key: lucas, name: 'Lucas Brandt', avatarId: null, own: false, lat: state.lucas.lat, lon: state.lucas.lon, accuracy: 20, updated: state.lucas.updated, until: now + 45 * min },
    ...(state.own ? [{ message: 'own1', chat: 'bb22', key: me, name: 'Anna', avatarId: null, own: true, lat: 52.5163, lon: 13.3777, accuracy: 15, updated: now - min, until: now + 60 * min }] : []),
  ];
  const rpcs = [];
  const handler = async (req) => {
    rpcs.push(req);
    switch (req.t) {
      case 'open':
        if (req.chat === 'aa11') return { chat: req.chat, messages: messages() };
        return demo(req);
      case 'media':
        // Kartenbild in der Blase (map: true).
        if (req.map) return { mime: 'image/png', data: demoPng(160, 75, [214, 222, 206]).toString('base64') };
        return demo(req);
      case 'mapTile': {
        if (state.mapsOff) throw Object.assign(new Error('Kartenausschnitte sind ausgeschaltet'), { code: 'MAPS_OFF' });
        const { z, x, y } = req;
        if (!(z >= 0 && z <= 19 && x >= 0 && y >= 0 && x < 2 ** z && y < 2 ** z)) throw Object.assign(new Error('Ungültige Anfrage'), { code: 'BAD_REQUEST' });
        // Schachbrett, damit man Kacheln auf dem Bild sieht.
        const shade = (x + y) % 2 ? [226, 232, 220] : [206, 218, 230];
        return { mime: 'image/png', data: demoPng(256, 256, shade).toString('base64') };
      }
      case 'liveMap':
        return { live: live() };
      case 'liveStop':
        state.own = false;
        setTimeout(() => state.push?.(), 50);
        return {};
      default:
        return demo(req);
    }
  };
  return { handler, rpcs, state, live, lucas };
}

async function main() {
  const dir = arg('dir', null) || fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-map-e2e-'));
  fs.mkdirSync(dir, { recursive: true });
  const port = Number(arg('port', 47567));
  const debugPort = Number(arg('debug-port', 9425));
  const shots = arg('shots', null);
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const log = fs.createWriteStream(path.join(dir, 'electron.log'));
  const env = { ...process.env, MESHUP_HIDDEN: '1', MESHUP_NO_TRAY: '1', MESHUP_NO_UPDATE: '1', MESHUP_PRINT_PAIRING: '1', MESHUP_DATA_DIR: path.join(dir, 'data'), MESHUP_PORT: String(port) };
  delete env.ELECTRON_RUN_AS_NODE;
  const child = spawn(require('electron'), [ROOT, `--remote-debugging-port=${debugPort}`, '--lang=de'], { env, stdio: ['ignore', 'pipe', 'pipe'] });
  child.stderr.pipe(log);
  const exited = new Promise((resolve) => child.once('exit', resolve));
  const pairing = new Promise((resolve, reject) => {
    let text = '';
    child.stdout.on('data', (d) => {
      log.write(d);
      text += d;
      const m = /PAIRING (\S+)/.exec(text);
      if (m) resolve(m[1]);
    });
    child.once('exit', (code) => reject(new Error(`Electron beendet (${code})`)));
  });
  let page = null;
  let phone = null;
  try {
    const link = parsePairing(await pairing);
    const sim = mapPhone();
    const identity = KeyPair.generate();
    const connect = async (secret, api) => {
      phone = await connectPhone({ address: `127.0.0.1:${port}`, desktopKey: link.key, identity, secret, name: 'Simuliertes Handy', handler: sim.handler, features: { calls: 1, api, appVersion: `0.1.sim${api}` } });
      // Wie DesktopBridge: Live-Standorte nur an Computer ab Stufe 24 – gleich beim Verbinden und bei jeder Änderung.
      sim.state.push = api >= 24 ? () => phone.send({ t: 'event', e: 'liveMap', live: sim.live() }) : null;
      sim.state.push?.();
    };
    await connect(link.secret, 24);
    page = await Page.open(debugPort);
    await page.send('Runtime.enable');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1200, height: 760, deviceScaleFactor: 1, mobile: false });
    await page.send('Emulation.setFocusEmulationEnabled', { enabled: true });
    await waitFor('verbunden', () => page.eval('S.app?.connected === true'), 15000);
    await page.eval('MeshMotion.setEnabled(false)');
    await waitFor('Live-Standorte vom Handy', () => page.eval('LIVE.rows.length === 2'), 8000);
    await page.eval("openChat('aa11')");
    await waitFor('Standorte im Chat', () => page.eval("!!document.querySelector('.msg[data-id=\"loc1\"] .location a.map')"), 10000);

    // ------------------------------------------------------------ Karte zu einem Standort
    const bubbleTitle = await page.eval("document.querySelector('.msg[data-id=\"loc1\"] .location a.map').title");
    check('Kartenbild in der Blase: „Karte öffnen“', bubbleTitle === 'Karte öffnen', bubbleTitle);
    await page.eval("document.querySelector('.msg[data-id=\"loc1\"] .location a.map').click()");
    const view = await waitFor('Karte offen', () => page.eval("(() => { const v = document.querySelector('.map-view'); return v ? { title: v.querySelector('.mv-title').textContent, rows: [...v.querySelectorAll('.mv-row')].map((r) => [r.dataset.id, r.querySelector('.mv-name').textContent, r.querySelector('.mv-status').textContent, r.querySelector('.mv-dist')?.textContent || null]) } : null; })()"), 5000);
    check('Klick aufs Kartenbild: die Karte, Titel „Standort“', view.title === 'Standort', view.title);
    const ids = view.rows.map((r) => r[0]);
    check('… geöffneter Standort zuerst, dann Lucas live, ich zuletzt', JSON.stringify(ids) === JSON.stringify(['msg:loc1', `live:${sim.lucas}`, 'me']), JSON.stringify(ids));
    // Von heute nur die Uhrzeit, sonst mit Datum (kurz nach Mitternacht) – wie in der App.
    check('… fester Standort: „Geteilt <Zeit> · ±12 m“', /^Geteilt (\d{2}\.\d{2}\.\d{2} )?\d{1,2}:\d{2} · ±12 m$/.test(view.rows[0][2]), view.rows[0][2]);
    check('… Lucas: „Live bis <Zeit> · aktualisiert vor 3 Min.“', /^Live bis \d{1,2}:\d{2} · aktualisiert vor 3 Min\.$/.test(view.rows[1][2]), view.rows[1][2]);
    check('… ich: „Du“, „Live geteilt bis <Zeit>“, Entfernungen von mir aus', view.rows[2][1] === 'Du' && /^Live geteilt bis /.test(view.rows[2][2]) && /km$/.test(view.rows[0][3] || ''), JSON.stringify(view.rows[2]) + ' ' + view.rows[0][3]);
    const tiles = await waitFor('Kacheln geladen', () => page.eval("(() => { const imgs = [...document.querySelectorAll('.map-view .mv-tile img')]; return imgs.length >= 4 && imgs.every((i) => i.complete && i.naturalWidth === 256) ? { n: imgs.length, src: imgs[0].src.split(':')[0] } : null; })()"), 10000).catch(() => null);
    const tileReqs = sim.rpcs.filter((r) => r.t === 'mapTile');
    check('Kacheln vom Handy („mapTile“), gezeigt aus dem Speicher des Computers', !!tiles && tileReqs.length >= 4 && tiles.src === 'meshup-media', JSON.stringify({ tiles, requests: tileReqs.length }));
    check('… nur gültige Kacheln, keine doppelt angefragt', tileReqs.every((r) => Number.isInteger(r.z) && r.z >= 3 && r.z <= 19) && new Set(tileReqs.map((r) => `${r.z}/${r.x}/${r.y}`)).size === tileReqs.length, String(tileReqs.length));
    // Erster Ausschnitt wie in der App: der Standort und wer in der Nähe ist (alle drei liegen in Berlin).
    const pins = await page.eval(`(() => {
      const v = LIVE.view;
      const g = v.canvas.getContext('2d');
      return [...v.items.values()].map((it) => {
        const p = MeshMapMath.toScreen(v.cam, v.w, v.h, it.marker.lat, it.marker.lon);
        const y = it.marker.kind === 'self' ? p.y : p.y - 30;
        const px = g.getImageData(Math.round(p.x * v.dpr), Math.round(y * v.dpr), 1, 1).data;
        return { id: it.marker.id, inside: p.x > 0 && p.x < v.w && p.y > 0 && p.y < v.h, alpha: px[3] };
      });
    })()`);
    check('Nadeln und mein Punkt auf der Karte, alle im ersten Ausschnitt', pins.length === 3 && pins.every((p) => p.inside && p.alpha > 200), JSON.stringify(pins));
    await page.shot(shots, 'karte-standort');
    await page.shot(shots, 'karte-standort', true);

    // ------------------------------------------------------------ Zoomen und Verschieben
    const cam = () => page.eval('({ ...LIVE.view.cam, follow: LIVE.view.followId })');
    let before = await cam();
    await page.eval("document.querySelector('.mv-controls .icon-btn[aria-label=\"Vergrößern\"]').click()");
    await sleep(400);
    let after = await cam();
    check('„Vergrößern“: eine Stufe näher', Math.abs(after.zoom - (Math.round(before.zoom) + 1)) < 1e-6, `${before.zoom.toFixed(2)} → ${after.zoom.toFixed(2)}`);
    const box = await page.eval("(() => { const r = document.querySelector('.mv-map').getBoundingClientRect(); return { x: r.left + r.width / 2, y: r.top + r.height / 2 }; })()");
    before = await cam();
    await page.send('Input.dispatchMouseEvent', { type: 'mouseWheel', x: box.x, y: box.y, deltaX: 0, deltaY: -200 });
    await sleep(200);
    after = await cam();
    check('Mausrad: näher heran', after.zoom > before.zoom + 0.2, `${before.zoom.toFixed(2)} → ${after.zoom.toFixed(2)}`);
    before = await cam();
    await page.mouse('mousePressed', box.x, box.y);
    for (let i = 1; i <= 5; i++) await page.mouse('mouseMoved', box.x - i * 30, box.y - i * 10);
    await page.mouse('mouseReleased', box.x - 150, box.y - 50);
    after = await cam();
    check('Ziehen: die Karte wandert mit (nach Osten und Süden)', after.lon > before.lon && after.lat < before.lat, JSON.stringify({ before, after }));

    // ------------------------------------------------------------ Lucas folgen
    await page.eval(`document.querySelector('.mv-row[data-id="live:${sim.lucas}"]').click()`);
    await sleep(900);
    const sel = await page.eval("({ selected: LIVE.view.selectedId, follow: LIVE.view.followId, row: document.querySelector('.mv-row.selected')?.dataset.id })");
    check('Lucas in der Liste gewählt: markiert, die Karte folgt ihm', sel.selected === `live:${sim.lucas}` && sel.follow === `live:${sim.lucas}` && sel.row === sel.selected, JSON.stringify(sel));
    sim.state.lucas = { lat: 52.5302, lon: 13.4152, updated: Date.now() };
    sim.state.push();
    await sleep(1500);
    const follow = await page.eval(`(() => { const v = LIVE.view; const it = v.items.get('live:${sim.lucas}'); const p = MeshMapMath.toScreen(v.cam, v.w, v.h, it.lat, it.lon); return { x: Math.round(p.x - v.w / 2), y: Math.round(p.y - v.h / 2), lat: it.lat, status: document.querySelector('.mv-row[data-id="live:${sim.lucas}"] .mv-status').textContent }; })()`);
    check('… er bewegt sich: Nadel gleitet hin, die Karte geht mit', Math.abs(follow.x) <= 2 && Math.abs(follow.y - 25) <= 3 && Math.abs(follow.lat - 52.5302) < 1e-6, JSON.stringify(follow));
    check('… Status jetzt „aktualisiert gerade eben“', /aktualisiert gerade eben$/.test(follow.status), follow.status);
    await page.shot(shots, 'karte-folgen');

    // ------------------------------------------------------------ Eigene Freigabe beenden
    await page.eval("document.querySelector('.mv-row[data-id=\"me\"] .mv-stop').click()");
    const stop = await waitFor('liveStop', () => sim.rpcs.find((r) => r.t === 'liveStop'), 5000).catch(() => null);
    check('„Beenden“ bei mir: „liveStop“ ans Handy (alle eigenen)', !!stop && stop.message == null, JSON.stringify(stop));
    const gone = await waitFor('ich weg', () => page.eval("!document.querySelector('.mv-row[data-id=\"me\"]')"), 5000).catch(() => false);
    check('… danach bin ich nicht mehr auf der Karte', gone);
    await page.key('Escape');
    check('Escape schließt die Karte', !(await page.eval("!!document.querySelector('.map-view')")));
    // Der Browser nennt die Erlaubnis erst, wenn die Karte schon wieder zu ist: Dann darf die Ortung nicht mehr anlaufen.
    const watches = await page.eval(`(async () => {
      let started = 0;
      let answer;
      navigator.permissions.query = () => new Promise((resolve) => (answer = resolve));
      navigator.geolocation.watchPosition = () => ++started;
      navigator.geolocation.clearWatch = () => started--;
      const openAndAnswer = async (closeFirst) => {
        openLiveMap();
        if (closeFirst) LIVE.view.close();
        answer({ state: 'granted' });
        await new Promise((r) => setTimeout(r, 50));
        const running = started;
        LIVE.view?.close();
        return running;
      };
      const out = [await openAndAnswer(false), await openAndAnswer(true), started];
      delete navigator.permissions.query;
      delete navigator.geolocation.watchPosition;
      delete navigator.geolocation.clearWatch;
      return out.join();
    })()`);
    check('Karte zu, bevor die Erlaubnis bekannt ist: keine Ortung läuft weiter', watches === '1,0,0', watches);

    // ------------------------------------------------------------ Live-Standorte im Menü
    await page.eval("document.querySelector('#side-menu, .side-head .icon-btn[aria-label=\"Menü\"], .side-head .menu-btn')?.click() || openMainMenu(document.querySelector('.side-head .icon-btn'))");
    const items = await waitFor('Menü', () => page.eval("(() => { const m = document.querySelector('.menu.main-menu:not(.leaving)'); return m ? [...m.querySelectorAll('button span')].map((s) => s.textContent) : null; })()"), 3000);
    check('Menü: „Live-Standorte“, solange jemand teilt', items.includes('Live-Standorte'), items.join('|'));
    await page.eval("[...document.querySelectorAll('.menu.main-menu button')].find((b) => b.textContent === 'Live-Standorte').click()");
    const overview = await waitFor('Übersicht', () => page.eval("(() => { const v = document.querySelector('.map-view'); return v ? { title: v.querySelector('.mv-title').textContent, rows: [...v.querySelectorAll('.mv-row')].map((r) => r.dataset.id), count: v.querySelector('.mv-count').textContent } : null; })()"), 5000);
    check('… öffnet „Live-Standorte“ mit allen, die teilen', overview.title === 'Live-Standorte' && JSON.stringify(overview.rows) === JSON.stringify([`live:${sim.lucas}`]) && overview.count === '1', JSON.stringify(overview));
    await page.shot(shots, 'live-standorte');

    // ------------------------------------------------------------ Kartenausschnitte am Handy aus
    sim.state.mapsOff = true;
    await page.eval('LIVE.view.moveTo({ lat: -33.86, lon: 151.21, zoom: 12 }, false)');
    const off = await waitFor('Hinweis', () => page.eval("(() => { const n = document.querySelector('.mv-off'); return n && !n.hidden ? { text: n.textContent, raster: document.querySelector('.mv-map').classList.contains('tiles-off'), tiles: document.querySelectorAll('.mv-tile').length } : null; })()"), 5000).catch(() => null);
    check('Kartenausschnitte am Handy aus: Raster mit Hinweis, keine Kacheln', off?.raster && off.tiles === 0 && /ausgeschaltet/.test(off.text), JSON.stringify(off));
    await page.shot(shots, 'karte-aus');
    await page.key('Escape');
    sim.state.mapsOff = false;

    // ------------------------------------------------------------ Älteres Handy (Stufe 23)
    phone.close();
    await waitFor('getrennt', () => page.eval('S.app?.connected === false'), 15000);
    await connect(null, 23);
    await waitFor('Stufe 23', () => page.eval('S.app?.connected === true && S.app?.phoneApi === 23'), 15000);
    await page.eval("openChat('aa11')");
    await waitFor('Chat wieder da', () => page.eval("!!document.querySelector('.msg[data-id=\"loc1\"] .location a.map')"), 10000);
    const old = await page.eval("({ title: document.querySelector('.msg[data-id=\"loc1\"] .location a.map').title, url: document.querySelector('.msg[data-id=\"loc1\"] .location a.map').dataset.url, live: liveRunning() })");
    check('Stufe 23: Kartenbild öffnet OpenStreetMap wie bisher, kein „Live-Standorte“', old.title === 'In OpenStreetMap öffnen' && /openstreetmap\.org/.test(old.url) && old.live === false, JSON.stringify(old));

    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
    check('Keine Fehler oder Warnungen in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
  } finally {
    phone?.close();
    page?.close();
    child.kill('SIGTERM');
    const done = await Promise.race([exited.then(() => true), sleep(5000).then(() => false)]);
    if (!done) child.kill('SIGKILL');
    log.end();
    if (!process.argv.includes('--keep') && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  }
  const failed = results.filter((r) => !r.ok);
  console.log(`\n${results.length - failed.length}/${results.length} Prüfungen bestanden`);
  return failed.length ? 1 : 0;
}

main().then(
  (code) => process.exit(code),
  (e) => {
    console.error('Abbruch:', e.stack || e.message);
    process.exit(2);
  },
);
