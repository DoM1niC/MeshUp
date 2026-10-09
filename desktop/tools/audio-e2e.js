'use strict';

/**
 * Ende-zu-Ende-Test der Audiogeräte am Computer (audiodevices.js, Einstellungen → Audio): Startet MeshUp unsichtbar mit
 * dem simulierten Handy und den Attrappen-Geräten von Chromium und prüft über das DevTools-Protokoll:
 *
 *  - Einstellungen → Audio listet Mikrofone und Wiedergabegeräte, vorn „Systemstandard (Name)“, ohne die Verweise
 *    „default“/„communications“,
 *  - gewähltes Wiedergabegerät: gemerkt, und jedes <audio>/<video> im Dokument, new Audio() außerhalb (Sprachnachrichten,
 *    Musik) und angemeldete AudioContexts (Anrufe, Ruftöne) spielen darüber; zurück auf Standard wieder überall,
 *  - gewähltes Mikrofon: mic() öffnet genau dieses Gerät; gemerkt, aber nicht angeschlossen → „nicht angeschlossen“
 *    und mic() nimmt das Standardgerät,
 *  - Mikrofon testen: Pegel bewegt sich, „Test beenden“ hält an; Testton spielt.
 *
 *   node tools/audio-e2e.js [--dir <Datenordner>] [--port 47735] [--debug-port 9593] [--shots <Ordner>]
 */
const fs = require('node:fs');
const path = require('node:path');
const { launch, waitFor, sleep } = require('./perf-bench');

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

const RADIOS = (name) => `[...document.querySelectorAll('input[name="${name}"]')].map((r) => ({ value: r.value, checked: r.checked, label: r.closest('label').textContent }))`;

async function main() {
  const dir = path.resolve(arg('dir', path.join(ROOT, 'build-test', 'audio-e2e')));
  const port = Number(arg('port', 47735));
  const debugPort = Number(arg('debug-port', 9593));
  const shots = arg('shots', null) ? path.resolve(arg('shots')) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const photo = async (name) => {
    if (!shots) return;
    const shot = await page.send('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(shots, `${name}.png`), Buffer.from(shot.data, 'base64'));
  };
  const { page, close } = await launch({ dir, port, debugPort, width: 1100, height: 760, args: ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream'] });
  try {
    await page.eval("localStorage.removeItem('audioDevices')");
    await page.eval("showSection('settings')");
    check('Einstellungen: Zeile „Audio“', await page.eval("[...document.querySelectorAll('.set-row .set-title')].some((e) => e.textContent === 'Audio')"));
    await page.eval("openSettingsPage('audio')");
    await waitFor('Geräteliste', () => page.eval(`document.querySelectorAll('input[name="audio-in"]').length > 1`), 10000);
    const devices = await page.eval("navigator.mediaDevices.enumerateDevices().then((l) => l.map((d) => ({ kind: d.kind, id: d.deviceId, label: d.label })))");
    const inputs = await page.eval(RADIOS('audio-in'));
    const outputs = await page.eval(RADIOS('audio-out'));
    const realIn = devices.filter((d) => d.kind === 'audioinput' && !['default', 'communications'].includes(d.id));
    const realOut = devices.filter((d) => d.kind === 'audiooutput' && !['default', 'communications'].includes(d.id));
    check('Mikrofone: Systemstandard vorn, dann jedes Gerät einmal', inputs[0]?.value === '' && /Systemstandard/.test(inputs[0].label) && inputs.length === realIn.length + 1, inputs.map((r) => r.label).join(' | '));
    check('… Systemstandard ausgewählt', inputs[0]?.checked === true);
    check('Wiedergabe: Systemstandard vorn, dann jedes Gerät einmal', outputs[0]?.value === '' && outputs.length === realOut.length + 1, outputs.map((r) => r.label).join(' | '));
    await photo('audio-standard');

    // ------------------------------------------------------------ Wiedergabe
    if (realOut.length) {
      const target = realOut[realOut.length - 1];
      await page.eval(`document.querySelector('input[name="audio-out"][value="${target.id}"]').click()`);
      await waitFor('Wiedergabe gemerkt', () => page.eval(`MeshAudioDevices.outputId === ${JSON.stringify(target.id)}`), 5000);
      const stored = await page.eval("JSON.parse(localStorage.getItem('audioDevices')).output");
      check('Wiedergabegerät gemerkt (ID und Name)', stored.id === target.id && stored.label === target.label, JSON.stringify(stored));
      check('… und ausgewählt', await page.eval(`document.querySelector('input[name="audio-out"][value="${target.id}"]').checked`));
      const sinks = await page.eval(`(async () => {
        const url = URL.createObjectURL(new Blob([MeshAudioDevices.chimeWav()], { type: 'audio/wav' }));
        const inDoc = document.createElement('video');
        inDoc.muted = true;
        document.body.append(inDoc);
        inDoc.src = url;
        const detached = MeshAudioDevices.media(new Audio(url));
        const ctx = MeshAudioDevices.context(new AudioContext());
        const early = new Audio(url);
        document.body.append(early);
        await new Promise((r) => setTimeout(r, 400));
        const out = { inDoc: inDoc.sinkId, detached: detached.sinkId, ctx: typeof ctx.sinkId === 'string' ? ctx.sinkId : 'info', early: early.sinkId };
        window.__audioTest = { inDoc, detached, ctx, early, url };
        return out;
      })()`);
      check('<video> im Dokument spielt über das gewählte Gerät', sinks.inDoc === target.id, JSON.stringify(sinks));
      check('new Audio() außerhalb (Sprachnachricht, Musik) ebenso', sinks.detached === target.id);
      check('AudioContext (Anruf, Ruftöne) ebenso', sinks.ctx === target.id);
      check('… auch ein <audio>, das nur ins Dokument gehängt wurde', sinks.early === target.id);
      await page.eval("document.querySelector('input[name=\"audio-out\"][value=\"\"]').click()");
      await waitFor('zurück auf Standard', () => page.eval("MeshAudioDevices.outputId === ''"), 5000);
      await sleep(300);
      const back = await page.eval("(() => { const t = window.__audioTest; return { inDoc: t.inDoc.sinkId, detached: t.detached.sinkId, ctx: t.ctx.sinkId }; })()");
      check('Zurück auf Systemstandard: überall wieder Standard', back.inDoc === '' && back.detached === '' && back.ctx === '', JSON.stringify(back));
      check('… und nichts mehr gemerkt', await page.eval("JSON.parse(localStorage.getItem('audioDevices')).output === null"));
      const played = await page.eval("MeshAudioDevices.testOutput().then(() => true, (e) => String(e))");
      check('Testton spielt', played === true, String(played));
    } else {
      check('Attrappen-Wiedergabegeräte vorhanden', false, JSON.stringify(devices));
    }

    // ------------------------------------------------------------ Mikrofon
    if (realIn.length > 1) {
      const target = realIn[realIn.length - 1];
      await page.eval(`document.querySelector('input[name="audio-in"][value="${target.id}"]').click()`);
      await waitFor('Mikrofon gemerkt', () => page.eval(`MeshAudioDevices.inputId === ${JSON.stringify(target.id)}`), 5000);
      const used = await page.eval("MeshAudioDevices.mic({ echoCancellation: true }).then((s) => { const id = s.getAudioTracks()[0].getSettings().deviceId; s.getTracks().forEach((t) => t.stop()); return id; })");
      check('mic() öffnet das gewählte Mikrofon', used === target.id, used === target.id ? target.label : `${used} statt ${target.id}`);
      // Gemerkt, aber nicht angeschlossen (Headset ab).
      await page.eval(`localStorage.setItem('audioDevices', JSON.stringify({ input: { id: 'weg', label: 'Headset (abgezogen)' }, output: null })); MeshAudioDevices.refresh()`);
      await waitFor('neu gezeichnet', () => page.eval(`[...document.querySelectorAll('input[name="audio-in"]')].some((r) => r.value === 'weg')`), 5000);
      const missing = await page.eval(RADIOS('audio-in'));
      const row = missing.find((r) => r.value === 'weg');
      check('Nicht angeschlossenes Gerät bleibt ausgewählt mit „nicht angeschlossen“', !!row && row.checked && /Headset \(abgezogen\) – nicht angeschlossen/.test(row.label), JSON.stringify(row));
      const fallback = await page.eval("MeshAudioDevices.mic({}).then((s) => { const ok = s.getAudioTracks().length === 1; s.getTracks().forEach((t) => t.stop()); return ok; }, (e) => String(e))");
      check('… mic() nimmt dann das Standardgerät', fallback === true, String(fallback));
      await photo('audio-nicht-angeschlossen');
      await page.eval("document.querySelector('input[name=\"audio-in\"][value=\"\"]').click()");
      await waitFor('Mikrofon Standard', () => page.eval("MeshAudioDevices.inputId === ''"), 5000);
    } else {
      check('Mehrere Attrappen-Mikrofone vorhanden', false, JSON.stringify(devices));
    }

    // ------------------------------------------------------------ Mikrofon testen
    await page.eval("[...document.querySelectorAll('.audio-test .pill')].find((b) => /Mikrofon testen/.test(b.textContent)).click()");
    await waitFor('Test läuft', () => page.eval('MeshAudioDevices.testing'), 5000);
    await waitFor('Knopf „Test beenden“', () => page.eval("[...document.querySelectorAll('.audio-test .pill')].some((b) => /Test beenden/.test(b.textContent))"), 5000);
    const levels = await page.eval(`new Promise((resolve) => {
      const out = [];
      const t0 = performance.now();
      const step = () => {
        const bar = document.getElementById('audio-meter-bar');
        const m = bar && /scaleX\\(([\\d.]+)\\)/.exec(bar.style.transform);
        out.push(m ? Number(m[1]) : 0);
        if (performance.now() - t0 < 1500) requestAnimationFrame(step); else resolve(out);
      };
      step();
    })`);
    const peak = Math.max(...levels);
    check('Pegel bewegt sich beim Testen', peak > 0.05, `höchstens ${peak.toFixed(2)}`);
    await photo('audio-test');
    await page.eval("[...document.querySelectorAll('.audio-test .pill')].find((b) => /Test beenden/.test(b.textContent)).click()");
    await waitFor('Test aus', () => page.eval('!MeshAudioDevices.testing'), 5000);
    check('„Test beenden“ hält an', await page.eval("[...document.querySelectorAll('.audio-test .pill')].some((b) => /Mikrofon testen/.test(b.textContent))"));
    // Seite verlassen beendet einen laufenden Test.
    await page.eval("[...document.querySelectorAll('.audio-test .pill')].find((b) => /Mikrofon testen/.test(b.textContent)).click()");
    await waitFor('Test läuft wieder', () => page.eval('MeshAudioDevices.testing'), 5000);
    await page.eval("openSettingsPage(null)");
    check('Seite verlassen beendet den Test', await page.eval('!MeshAudioDevices.testing'));

    const problems = page.problems.filter((p) => !/Electron Security Warning/.test(p));
    check('Keine Fehler in der Oberfläche', problems.length === 0, problems.slice(0, 5).join(' | '));
  } finally {
    await close();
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
