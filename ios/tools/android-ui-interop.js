#!/usr/bin/env node
'use strict';

/**
 * Oberflächen-Test iOS-App (Simulator) ↔ Android-App (Debug-Build im Emulator) über einen Mesh-Node aus relay/ auf diesem
 * Rechner – mit Bildschirmfotos beider Seiten. Android steuert dieses Skript über GroupTestReceiver (adb, nur Debug-Builds),
 * die iOS-Seite der UI-Test testChatWithAndroid. Nie gegen ein angeschlossenes Handy: SERIAL muss ein Emulator sein.
 *
 *   SERIAL=emulator-5580 node ios/tools/android-ui-interop.js <ordner-für-fotos> [simulator-id]
 *
 * Der Node lauscht auf 127.0.0.1; der Emulator erreicht ihn als 10.0.2.2, unter diesem Namen kennen ihn beide Apps, iOS wählt
 * ihn über 127.0.0.1 (-MeshUpNodeAlias). Voraussetzung: app-debug.apk installiert, iOS-App gebaut (build-for-testing).
 */
const { execFileSync, spawn } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const ROOT = path.resolve(__dirname, '../..');
const { Relay } = require(path.join(ROOT, 'relay/src/relay'));
const { KeyPair } = require(path.join(ROOT, 'relay/src/noise'));

const SERIAL = process.env.SERIAL || 'emulator-5580';
if (!SERIAL.startsWith('emulator-')) throw new Error('Nur gegen einen Emulator');
const OUT = path.resolve(process.argv[2] || '.');
const SIM = process.argv[3] || 'platform=iOS Simulator,name=iPhone 17';
const DERIVED = process.env.DERIVED || path.join(os.tmpdir(), 'meshup-ios-derived');
const PORT = Number(process.env.PORT || 47620);
const PKG = 'eu.threedns.meshup.debug';
const ADB = process.env.ADB || path.join(os.homedir(), 'Library/Android/sdk/platform-tools/adb');
const log = (...a) => console.log(new Date().toISOString().slice(11, 19), ...a);
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const adb = (...args) => execFileSync(ADB, ['-s', SERIAL, ...args], { encoding: 'utf8' });
const bc = (cmd, extras = []) => adb('shell', 'am', 'broadcast', '-a', 'eu.threedns.meshup.DEBUG_GROUP', '-p', PKG, '-f', '0x20', '--es', 'cmd', cmd, ...extras);

async function until(what, fn, timeoutMs = 60000, every = 1000) {
  const end = Date.now() + timeoutMs;
  for (;;) {
    const r = await fn();
    if (r) return r;
    if (Date.now() > end) throw new Error(`${what}: Zeit abgelaufen`);
    await wait(every);
  }
}

function messages(chat) {
  adb('logcat', '-c');
  bc('dump', ['--es', 'chat', chat]);
  execFileSync('sleep', ['1.5']);
  return adb('logcat', '-d', '-s', 'MeshUpTest:I').split('\n').filter((l) => l.includes(' msg '));
}

async function main() {
  fs.mkdirSync(OUT, { recursive: true });
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-ui-interop-'));
  const relay = new Relay({ identity: KeyPair.generate(), name: 'ui-interop', mailbox: { dir: path.join(dir, 'mailbox'), limits: {} } });
  await relay.listen(PORT, '127.0.0.1');
  const node = `10.0.2.2:${PORT}`;
  try {
    adb('shell', 'pm', 'clear', PKG);
    adb('logcat', '-c');
    bc('setup', ['--es', 'name', 'Android']);
    bc('net', ['--ez', 'lan', 'false', '--ez', 'bluetooth', 'false', '--es', 'nodes', node]);
    adb('shell', 'am', 'start', '-n', `${PKG}/eu.threedns.meshup.MainActivity`);
    const card = await until('Kontaktkarte der App', () => {
      const lines = adb('logcat', '-d', '-s', 'MeshUp:I').split('\n').filter((l) => l.includes('Kontaktkarte: meshup://add') && l.includes('&n=Android'));
      return lines.length ? lines[lines.length - 1].split('Kontaktkarte: ')[1].trim() : null;
    });
    // Mit Node in der Karte, wie sie die App im QR-Code zeigt.
    const link = `${card}&r=${encodeURIComponent(node)}`;
    log('Android:', link);
    const keyFile = path.join(OUT, 'ios-key.txt');
    fs.rmSync(keyFile, { force: true });
    const test = spawn('xcodebuild', [
      '-project', path.join(ROOT, 'ios/MeshUp.xcodeproj'), '-scheme', 'MeshUp', '-destination', SIM, '-derivedDataPath', DERIVED,
      '-only-testing:MeshUpUITests/MeshUpUITests/testChatWithAndroid', 'test-without-building',
    ], {
      env: {
        ...process.env,
        TEST_RUNNER_MESHUP_ANDROID_NODE: node,
        TEST_RUNNER_MESHUP_ANDROID_ALIAS: `${node}=127.0.0.1:${PORT}`,
        TEST_RUNNER_MESHUP_ANDROID_LINK: link,
        TEST_RUNNER_MESHUP_SCREENSHOT_DIR: OUT,
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let output = '';
    test.stdout.on('data', (d) => (output += d));
    test.stderr.on('data', (d) => (output += d));
    const finished = new Promise((r) => test.on('close', r));

    const iosKey = (await until('Schlüssel der iOS-App', () => fs.existsSync(keyFile) && fs.readFileSync(keyFile, 'utf8').trim(), 180000)).trim();
    log('iOS:', iosKey.slice(0, 16));
    bc('contact', ['--es', 'key', iosKey, '--es', 'name', 'iPhone']);
    await wait(3000);
    bc('send', ['--es', 'chat', iosKey, '--es', 'text', "'Hallo vom Android-Emulator! Schön, dass du da bist.'"]);
    await until('Nachricht vom iPhone auf Android', () => messages(iosKey).find((l) => l.includes('hier ist das iPhone')), 120000, 2000);
    // Chat öffnen: Android liest und bestätigt.
    adb('shell', 'am', 'start', '-n', `${PKG}/eu.threedns.meshup.MainActivity`, '-a', 'eu.threedns.meshup.OPEN_CHAT', '--es', 'conversation', iosKey);
    await wait(4000);
    fs.writeFileSync(path.join(OUT, 'android-chat-mit-ios.png'), execFileSync(ADB, ['-s', SERIAL, 'exec-out', 'screencap', '-p']));
    const status = await until('iOS hat gelesen (blau auf Android)', () => messages(iosKey).find((l) => l.includes('Hallo vom Android-Emulator') && /status=3\b/.test(l)), 60000, 2000);
    log('Android sieht:', status.split(' msg ')[1]);
    await wait(2000);
    fs.writeFileSync(path.join(OUT, 'android-chat-mit-ios-gelesen.png'), execFileSync(ADB, ['-s', SERIAL, 'exec-out', 'screencap', '-p']));
    const code = await finished;
    const summary = output.split('\n').filter((l) => /Test Case|Executed|TEST EXECUTE|error/.test(l)).join('\n');
    log(summary);
    if (code !== 0) throw new Error(`UI-Test fehlgeschlagen (${code})`);
    log('fertig – Fotos in', OUT);
  } finally {
    relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
