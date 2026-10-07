'use strict';

/**
 * Ende-zu-Ende-Test „Neue Version von MeshUp im Browser“ (src/web/update.js, renderer/update.js): Web-Build hinter der
 * strengen CSP wie auf meshup.3xd.eu, ein lokaler Mesh-Node, ein unsichtbares Electron-Fenster als gewöhnliche Webseite.
 *
 *  - gleiche Version in version.json: kein Hinweis,
 *  - neue Version auf dem Server: Banner „Neue Version“ mit der Version und „Neu laden“ (über der Kopplungskarte),
 *  - „Neu laden“ lädt die Seite neu; mit der neuen Version läuft sie danach ohne Hinweis.
 *
 *   node tools/web-update-e2e.js [--dir <Datenordner>] [--http-port 47492] [--debug-port 9392] [--keep] [--shots <Ordner>]
 */
const fs = require('node:fs');
const path = require('node:path');
const { build } = require('./build-web');
const { Page, serveSite, startWindow, waitFor, sleep } = require('./web-harness');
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

async function main() {
  fs.mkdirSync(path.join(ROOT, 'build-test'), { recursive: true });
  const dir = path.resolve(arg('dir', null) || fs.mkdtempSync(path.join(ROOT, 'build-test', 'web-update-')));
  const httpPort = Number(arg('http-port', 47492));
  const debugPort = Number(arg('debug-port', 9392));
  const shots = arg('shots', null) ? path.resolve(arg('shots')) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });

  const relay = new Relay({ identity: RelayKeyPair.generate(), name: 'e2e-node' });
  await relay.listen(0, '127.0.0.1');
  const wsPort = await relay.listenWs(0, '127.0.0.1', { origins: [`http://127.0.0.1:${httpPort}`] });
  const wsUrl = `ws://127.0.0.1:${wsPort}/ws`;
  const site = path.join(dir, 'site');
  const built = await build({ out: site, relay: 'wss://mesh-node1.3xd.eu/ws', quiet: true });
  const versionFile = path.join(site, 'version.json');
  check('Build legt version.json mit seiner Version an', JSON.parse(fs.readFileSync(versionFile, 'utf8')).version === built.version, built.version);
  const { server } = await serveSite(site, httpPort, wsUrl);
  const electron = startWindow({ url: `http://127.0.0.1:${httpPort}/web/?relay=${encodeURIComponent(wsUrl)}`, dir: path.join(dir, 'electron'), downloads: path.join(dir, 'downloads'), cdpPort: debugPort, log: path.join(dir, 'electron.log') });
  let page = null;
  try {
    page = await Page.open(debugPort);
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await waitFor('Kopplungsseite', () => page.eval("!!document.querySelector('.pair > .pair-card')"), 20000);
    const banner = () => page.eval("(() => { const b = document.querySelector('.update-banner'); return b ? { title: b.querySelector('strong')?.textContent, text: b.querySelector('.update-long')?.textContent, button: b.querySelector('.update-action')?.textContent } : null; })()");

    let r = await page.eval('window.meshupUpdate.check().then((x) => x.result)');
    check('Gleiche Version auf dem Server: aktuell, kein Hinweis', r === 'latest' && !(await banner()), r);

    const next = `${built.version.split('+')[0]}+neu00001`;
    fs.writeFileSync(versionFile, JSON.stringify({ version: next }));
    // Wie beim Zurückkommen in den Tab.
    await page.eval("document.dispatchEvent(new Event('visibilitychange'))");
    const b = await waitFor('Hinweis', banner, 8000).catch(() => null);
    check('Neue Version auf dem Server: „Neue Version“ mit Version und „Neu laden“', b?.title === 'Neue Version' && b.button === 'Neu laden' && b.text === `MeshUp ${next} ist da – neu laden, um sie zu nutzen.`, JSON.stringify(b));
    if (shots) await page.shot(path.join(shots, 'web-update.png'));

    // Nach dem Neuladen läuft die neue Version: Der Server meldet wieder die laufende.
    fs.writeFileSync(versionFile, JSON.stringify({ version: built.version }));
    await page.eval('window.__vorher = true');
    await page.eval("document.querySelector('.update-banner .update-action').click()");
    await sleep(1500);
    const after = await waitFor('neu geladen', () => page.eval("window.__vorher !== true && !!document.querySelector('.pair > .pair-card') ? performance.getEntriesByType('navigation')[0]?.type : null"), 20000).catch(() => null);
    check('„Neu laden“ lädt die Seite neu', after === 'reload', String(after));
    r = await page.eval('window.meshupUpdate.check().then((x) => x.result)');
    check('… danach aktuell, kein Hinweis', r === 'latest' && !(await banner()), r);

    check('Keine Fehler in der Seite', page.problems.length === 0, page.problems.slice(0, 3).join(' | '));
  } finally {
    page?.close();
    electron.quit();
    server.close();
    await relay.close?.();
    await sleep(500);
    if (!process.argv.includes('--keep') && !arg('dir', null)) fs.rmSync(dir, { recursive: true, force: true });
  }
  const failed = results.filter((x) => !x.ok);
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
