'use strict';

/**
 * Ende-zu-Ende-Test der Bewegung am Computer (motion.js, app.js): Startet MeshUp unsichtbar mit dem simulierten Handy und
 * den Testdaten aus perf-bench.js (60 Chats, ein langer Verlauf mit Fotos) und prüft über das DevTools-Protokoll:
 *
 *  - Chatwechsel blendet den Verlauf ein (Zwischenwerte), ohne sichtbares Scrollen; zurück steht er sofort wieder bei der
 *    neuesten Nachricht (die Stelle wird bewusst nicht gemerkt, rememberChat); beim ersten Öffnen mit langsamem Handy
 *    erscheinen Platzhalter statt leerer Fläche,
 *  - neue Nachrichten (fremde und eigene) gleiten herein – nicht beim ersten Laden, beim Nachladen älterer (die Stelle
 *    hält genau) oder wenn eine Blase nur neu gezeichnet wird; Haken und Reaktion ändern dasselbe DOM-Element, die eigene
 *    Nachricht vom Handy übernimmt die Zeile der sofort gezeigten,
 *  - Chatliste: Ein Chat rückt nach oben und die anderen gleiten (FLIP, dieselben Elemente), Plakette ein und aus,
 *  - Menü ⋮ (Umschalter), Leiste rechts (Umschalter über den Kopf), Dialog und Hinweis blenden ein und aus und sind
 *    danach wirklich weg; „Nach unten“ weich bei kurzer, sofort bei großer Entfernung,
 *  - Fotos reservieren ihren Platz (die Zeile springt beim Laden nicht),
 *  - „weniger Bewegung“ im System und der Schalter „Animationen“ in Einstellungen → Chats: keine Animationen, Geschlossenes sofort weg,
 *  - schmales Fenster (Browser am Handy): Chatliste oder Gespräch mit Zurück-Pfeil.
 *
 * Mit --shots legt er Bildfolgen der wichtigsten Übergänge ab (hell und dunkel; Animationen angehalten bei 0, ⅓, ⅔, Ende).
 *
 *   node tools/motion-e2e.js --dir <absoluter Datenordner> [--port 47635] [--debug-port 9493] [--shots <Ordner>]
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

/** Laufende Animationen mit Ende (keine Ladekreise u. Ä. ohne Ende). */
const FINITE = `document.getAnimations().filter((a) => a.playState === 'running' && a.effect && a.effect.getComputedTiming().endTime !== Infinity)`;
/** Dasselbe ohne CSS-Übergänge (Farbwechsel beim Überfahren, Senden-Knopf) – nur Bewegung. */
const MOVING = `${FINITE}.filter((a) => !(a instanceof CSSTransition))`;
/** Warten, bis alle Animationen mit Ende durch sind. */
const SETTLE = `Promise.all(${FINITE}.map((a) => a.finished.catch(() => {}))).then(() => new Promise((r) => requestAnimationFrame(() => r(true))))`;
/** Ab dem nächsten Bild ms lang je Bild den Wert von expr sammeln (als Promise-Ausdruck). */
const sample = (expr, ms) => `new Promise((resolve) => {
  const out = [];
  const t0 = performance.now();
  const step = () => { out.push(${expr}); if (performance.now() - t0 < ${ms}) requestAnimationFrame(step); else resolve(out); };
  step();
  requestAnimationFrame(step);
})`;
const opacityOf = (sel) => `Number(getComputedStyle(document.querySelector(${JSON.stringify(sel)})).opacity)`;
const between = (list, lo, hi) => list.some((v) => v > lo && v < hi);
const brief = (list) => list.map((v) => (typeof v === 'number' ? v.toFixed(2) : String(v))).join(' ');

async function emulate(page, { dark = false, reduce = false } = {}) {
  await page.send('Emulation.setEmulatedMedia', {
    features: [
      { name: 'prefers-color-scheme', value: dark ? 'dark' : 'light' },
      { name: 'prefers-reduced-motion', value: reduce ? 'reduce' : 'no-preference' },
    ],
  });
}

/**
 * Bildfolge eines Übergangs: start() löst ihn aus (im Fenster), danach werden alle Animationen angehalten und bei 0, ⅓,
 * ⅔ und am Ende fotografiert. Am Schluss laufen sie zu Ende.
 */
async function frames(page, dir, name, start, clip = null) {
  if (!dir) return;
  await page.eval(`(() => { ${start}; window.__held = ${FINITE}; window.__held.forEach((a) => a.pause()); })()`);
  const ends = await page.eval('window.__held.map((a) => a.effect.getComputedTiming().endTime)');
  const total = Math.max(0, ...ends);
  for (const [i, f] of [0, 1 / 3, 2 / 3, 1].entries()) {
    await page.eval(`(() => { window.__held.forEach((a) => { a.currentTime = Math.min(${total * f}, a.effect.getComputedTiming().endTime - 0.01); }); return new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(() => r(true)))); })()`);
    const shot = await page.send('Page.captureScreenshot', { format: 'png', ...(clip ? { clip: { ...(await page.eval(clip)), scale: 1 } } : {}) });
    fs.writeFileSync(path.join(dir, `${name}-${i + 1}.png`), Buffer.from(shot.data, 'base64'));
  }
  await page.eval('window.__held.forEach((a) => a.finish())');
  await page.eval(SETTLE);
}

async function photo(page, dir, name, clip = null) {
  if (!dir) return;
  const shot = await page.send('Page.captureScreenshot', { format: 'png', ...(clip ? { clip: { ...(await page.eval(clip)), scale: 1 } } : {}) });
  fs.writeFileSync(path.join(dir, `${name}.png`), Buffer.from(shot.data, 'base64'));
}

const RECT = (sel) => `(() => { const r = document.querySelector(${JSON.stringify(sel)}).getBoundingClientRect(); return { x: Math.max(0, r.x), y: Math.max(0, r.y), width: r.width, height: r.height }; })()`;

async function main() {
  const dir = path.resolve(arg('dir', path.join(ROOT, 'build-test', 'motion-e2e')));
  const port = Number(arg('port', 47635));
  const debugPort = Number(arg('debug-port', 9493));
  const shots = arg('shots', null) ? path.resolve(arg('shots')) : null;
  if (shots) fs.mkdirSync(shots, { recursive: true });
  const { page, phone, state, close } = await launch({ dir, port, debugPort, width: 1100, height: 720 });
  const pushMessages = (list) => phone.send({ t: 'event', e: 'messages', chat: 'long1', messages: list, pins: [], canPin: true, scheduled: [] });
  const pushChats = () => phone.send({ t: 'event', e: 'chats', chats: state.chats });
  try {
    await emulate(page);
    await page.eval(SETTLE);
    check('Animationen an (kein .no-motion)', await page.eval("!document.documentElement.classList.contains('no-motion') && MeshMotion.enabled()"));

    // ------------------------------------------------------------ Chatwechsel
    await page.eval("openChat('g1')");
    await waitFor('g1 offen', () => page.eval("!!document.querySelector('.msg[data-id=\"m5\"]')"));
    await page.eval(SETTLE);
    // Erstes Öffnen des langen Verlaufs mit langsamem Handy: Platzhalter, erst nach einem Moment sichtbar.
    state.delay.open = 900;
    const skeleton = await page.eval(`(() => {
      openChat('long1');
      const sk = document.querySelector('#messages .msg-skeleton');
      const at = (ms) => new Promise((r) => setTimeout(() => r(sk && sk.isConnected ? getComputedStyle(sk).visibility + '/' + Number(getComputedStyle(sk).opacity).toFixed(2) : 'weg'), ms));
      return Promise.all([at(60), at(700)]).then(([early, late]) => ({ present: !!sk, bubbles: sk ? sk.querySelectorAll('.sk-bubble').length : 0, early, late }));
    })()`);
    check('Erstes Öffnen, Handy langsam: Platzhalter-Blasen statt leerer Fläche', skeleton.present && skeleton.bubbles >= 4 && skeleton.late === 'visible/1.00', JSON.stringify(skeleton));
    check('… erscheinen erst nach einem Moment (schnelle Antworten blitzen nicht)', /^hidden|\/0\.00$/.test(skeleton.early), skeleton.early);
    if (shots) await photo(page, shots, 'platzhalter-verlauf', RECT('#conversation'));
    await waitFor('long1 offen', () => page.eval("!!document.querySelector('.msg[data-id=\"L599\"]')"), 8000);
    state.delay.open = 0;
    check('Antwort da: Platzhalter weg, Verlauf unten', await page.eval("!document.querySelector('.msg-skeleton') && (() => { const b = document.getElementById('messages'); return b.scrollHeight - b.scrollTop - b.clientHeight < 2; })()"));
    check('… erstes Laden ohne Einblenden einzelner Zeilen', await page.eval("[...document.querySelectorAll('#messages > .msg')].every((el) => !el.getAnimations().length)"));
    await page.eval(SETTLE);

    // Zurück zu g1 (gemerkt): Einblenden mit Zwischenwerten, sofort unten, ohne sichtbares Scrollen.
    const toG1 = await page.eval(`(() => {
      openChat('g1');
      const box = document.getElementById('messages');
      return ${sample("[Number(getComputedStyle(document.getElementById('messages')).opacity), (() => { const b = document.getElementById('messages'); return Math.round(b.scrollHeight - b.scrollTop - b.clientHeight); })(), !!document.querySelector('.msg[data-id=\"m5\"]')]", 260)};
    })()`);
    const ops = toG1.map((f) => f[0]);
    check('Chatwechsel: Verlauf blendet ein (Zwischenwerte, am Ende ganz)', between(ops, 0.05, 0.95) && ops.at(-1) === 1, brief(ops.slice(0, 10)));
    check('… Inhalt sofort da (gemerkt, ohne aufs Handy zu warten)', toG1[0][2], JSON.stringify(toG1[0]));
    check('… steht vom ersten Bild an unten (kein sichtbares Scrollen)', toG1.every((f) => f[1] < 2), toG1.map((f) => f[1]).join(' ').slice(0, 120));
    await page.eval(SETTLE);
    await frames(page, shots, 'chatwechsel', "openChat('long1')", RECT('#conversation'));
    // Ohne Bildfolgen hat frames() nichts getan: der lange Verlauf muss trotzdem offen sein.
    await page.eval("openChat('long1')");
    await page.eval(SETTLE);

    // Im langen Verlauf hochscrollen, wechseln, zurück: steht wieder bei der neuesten Nachricht – die Stelle wird bewusst
    // nicht gemerkt (rememberChat, „Chatwechsel steht immer bei der neuesten Nachricht“).
    const gapOf = "(() => { const b = document.getElementById('messages'); return Math.round(b.scrollHeight - b.scrollTop - b.clientHeight); })()";
    await page.eval("document.getElementById('messages').scrollTop = 900");
    await sleep(150);
    const up = await page.eval(gapOf);
    await page.eval("openChat('g1')");
    await page.eval(SETTLE);
    const back = await page.eval(`(() => { openChat('long1'); return ${gapOf}; })()`);
    check('Zurück: wieder bei der neuesten Nachricht (keine gemerkte Stelle)', up > 200 && back < 2, `vorher ${up} px über dem Ende, zurück ${back} px`);
    await page.eval(SETTLE);
    await sleep(300);
    const afterRpc = await page.eval(gapOf);
    check('… bleibt unten, wenn die Antwort des Handys kommt', afterRpc < 2, `${afterRpc} px über dem Ende`);

    // Ältere nachladen: Stelle hält genau, ohne Einblenden.
    await page.eval("document.getElementById('messages').scrollTop = document.getElementById('messages').scrollHeight");
    await sleep(200);
    const beforeMore = await page.eval("(() => { const b = document.getElementById('messages'); b.scrollTop = 300; return { n: S.msgs.length, a: scrollAnchor(b) }; })()");
    await page.eval("loadMore()");
    await waitFor('ältere geladen', async () => (await page.eval('S.msgs.length')) > beforeMore.n, 5000);
    await sleep(100);
    const afterMore = await page.eval("({ n: S.msgs.length, a: scrollAnchor(document.getElementById('messages')), anim: [...document.querySelectorAll('#messages > .msg')].filter((el) => el.getAnimations().length).length })");
    check('Ältere nachgeladen: Stelle hält genau', afterMore.a.key === beforeMore.a.key && Math.abs(afterMore.a.offset - beforeMore.a.offset) < 1.5, `${beforeMore.n} → ${afterMore.n} Nachrichten, ${JSON.stringify(beforeMore.a)} → ${JSON.stringify(afterMore.a)}`);
    check('… ohne Einblenden der älteren Zeilen', afterMore.anim === 0, `${afterMore.anim} animiert`);

    // ------------------------------------------------------------ Neue Nachrichten, gezieltes Aktualisieren
    await page.eval("document.getElementById('messages').scrollTop = document.getElementById('messages').scrollHeight");
    await sleep(200);
    const latest = () => state.long.slice(-80).map((m) => ({ ...m }));
    const out = state.long.findLast((m) => m.outgoing);
    await page.eval(`(() => { window.__out = document.querySelector('.msg[data-id="${out.id}"]'); window.__other = document.querySelector('.msg[data-id="L598"]'); })()`);
    out.status = 2;
    pushMessages(latest());
    await waitFor('Haken zugestellt', () => page.eval(`S.msgs.find((m) => m.id === '${out.id}')?.status === 2`));
    out.status = 3;
    pushMessages(latest());
    await waitFor('Haken gelesen', () => page.eval(`!!document.querySelector('.msg[data-id="${out.id}"] .meta .tick.read')`));
    const tick = await page.eval(`(() => { const el = document.querySelector('.msg[data-id="${out.id}"]'); return { same: el === window.__out, other: document.querySelector('.msg[data-id="L598"]') === window.__other, rowAnim: el.getAnimations().length }; })()`);
    check('Haken ändert sich: dieselbe Blase (gleiches DOM-Element), nur der Haken neu', tick.same && tick.rowAnim === 0, JSON.stringify(tick));
    check('… die anderen Blasen bleiben ebenfalls stehen', tick.other);
    out.reactions = [{ emoji: '❤️', count: 1, mine: false }];
    pushMessages(latest());
    await waitFor('Reaktion', () => page.eval(`!!document.querySelector('.msg[data-id="${out.id}"] .reactions')`));
    // Die Zeile wird höher und darf dabei an ihren Platz gleiten (rowmotion.js, nur transform) – eingeblendet wird sie nicht.
    const react = await page.eval(`(() => {
      const el = document.querySelector('.msg[data-id="${out.id}"]');
      const fades = el.getAnimations().filter((a) => a.effect?.getKeyframes?.().some((k) => k.opacity !== undefined)).length;
      return { same: el === window.__out, fades };
    })()`);
    check('Reaktion: dieselbe Zeile, ohne Einblenden', react.same && react.fades === 0, JSON.stringify(react));

    // Fremde neue Nachricht: gleitet herein.
    const incoming = { ...state.long.at(-1), id: 'NEU1', outgoing: false, sender: 'Tom Kälkert', senderKey: 'dd44', kind: 0, text: 'Bin gleich da!', time: Date.now(), reply: null, reactions: [], image: null, voice: null };
    state.long.push(incoming);
    pushMessages(latest());
    const slide = await page.eval(`new Promise((resolve) => {
      const seen = [];
      const t0 = performance.now();
      const step = () => {
        const el = document.querySelector('.msg[data-id="NEU1"]');
        if (el) seen.push(Number(getComputedStyle(el).opacity));
        // Bis die Animation durch ist (Deckkraft 1) bzw. höchstens 1,5 s – nicht eine feste Zahl Bilder: Je nach Last beginnt
        // sie ein, zwei Bilder später.
        if (performance.now() - t0 < 1500 && (seen.length < 4 || seen.at(-1) < 1)) requestAnimationFrame(step);
        else resolve(seen);
      };
      requestAnimationFrame(step);
    })`);
    check('Neue Nachricht gleitet herein (Zwischenwerte)', between(slide, 0.05, 0.95) && slide.at(-1) === 1, brief(slide));
    check('… und der Verlauf steht unten', await page.eval('(() => { const b = document.getElementById("messages"); return b.scrollHeight - b.scrollTop - b.clientHeight < 2; })()'));
    await page.eval(SETTLE);

    // Eigene Nachricht: sofort da und gleitet herein; die echte vom Handy übernimmt dieselbe Zeile ohne zweites Einblenden.
    await page.eval("document.getElementById('input').focus()");
    await page.send('Input.insertText', { text: 'Ich auch' });
    await page.eval("send()");
    const pending = await page.eval(`(() => { const el = [...document.querySelectorAll('#messages > .msg')].at(-1); window.__pending = el; return { id: el.dataset.id, anim: el.getAnimations().length }; })()`);
    check('Eigene Nachricht: sofort da und gleitet herein', pending.id.startsWith('pending-') && pending.anim > 0, JSON.stringify(pending));
    await page.eval(SETTLE);
    const real = { ...out, id: 'ECHT1', kind: 0, image: null, voice: null, text: 'Ich auch', time: Date.now(), status: 1, reactions: [] };
    state.long.push(real);
    pushMessages(latest());
    await waitFor('echte Nachricht', () => page.eval("!!document.querySelector('.msg[data-id=\"ECHT1\"]')"));
    const takeover = await page.eval("(() => { const el = document.querySelector('.msg[data-id=\"ECHT1\"]'); return { same: el === window.__pending, anim: el.getAnimations().length, pending: !!document.querySelector('.msg[data-id^=\"pending-\"]') }; })()");
    check('… die echte vom Handy übernimmt dieselbe Zeile, ohne zweites Einblenden', takeover.same && takeover.anim === 0 && !takeover.pending, JSON.stringify(takeover));
    await page.eval(SETTLE);

    // ------------------------------------------------------------ Gleiten, Löschen (rowmotion.js, wie in der App)
    // Neue Nachricht unten: die bisherigen Zeilen gleiten nach oben (transform), statt zu springen.
    state.long.push({ ...incoming, id: 'NEU2', text: 'Und noch was', time: Date.now() });
    pushMessages(latest());
    await waitFor('NEU2', () => page.eval("!!document.querySelector('.msg[data-id=\"NEU2\"]')"));
    const glided = await page.eval(`(() => {
      const el = document.querySelector('.msg[data-id="ECHT1"]');
      return el.getAnimations().some((a) => a.effect?.getKeyframes?.().some((k) => String(k.transform || '').includes('translateY')));
    })()`);
    check('Neue Nachricht: die übrigen gleiten an ihren Platz', glided);
    await page.eval(SETTLE);
    // „Für mich gelöscht“: die Zeile bleibt kurz, schrumpft und verblasst, dann ist sie weg.
    state.long.splice(state.long.findIndex((m) => m.id === 'ECHT1'), 1);
    pushMessages(latest());
    const vanish = await page.eval(`new Promise((resolve) => {
      const seen = [];
      const t0 = performance.now();
      const step = () => {
        const el = document.querySelector('.msg[data-id="ECHT1"]');
        seen.push(el ? [el.classList.contains('vanishing'), Number(getComputedStyle(el).opacity)] : null);
        if (el && performance.now() - t0 < 2000) requestAnimationFrame(step);
        else resolve({ seen: seen.slice(0, 40), ms: Math.round(performance.now() - t0) });
      };
      requestAnimationFrame(step);
    })`);
    const fadeOps = vanish.seen.filter(Boolean).map((x) => x[1]);
    check('„Für mich gelöscht“: Zeile verblasst sichtbar (Zwischenwerte) und ist danach weg',
      vanish.seen[0]?.[0] === true && between(fadeOps, 0.05, 0.95) && vanish.seen.at(-1) === null && vanish.ms < 1200, `${vanish.ms} ms, ${brief(fadeOps)}`);
    // „Für alle gelöscht“: Blase blendet aus, dann „gelöscht“ ein – dieselbe Zeile.
    await page.eval(SETTLE);
    await page.eval(`window.__neu2 = document.querySelector('.msg[data-id="NEU2"]')`);
    const neu2 = state.long.find((m) => m.id === 'NEU2');
    Object.assign(neu2, { deleted: true, text: null });
    pushMessages(latest());
    const swap = await page.eval(`new Promise((resolve) => {
      const seen = [];
      const t0 = performance.now();
      const step = () => {
        const el = document.querySelector('.msg[data-id="NEU2"]');
        const body = el?.querySelector('.msg-body');
        seen.push([!!el?.querySelector('.text.deleted'), body ? Number(getComputedStyle(body).opacity) : -1]);
        if (performance.now() - t0 < 900) requestAnimationFrame(step);
        else resolve({ seen, same: el === window.__neu2 });
      };
      requestAnimationFrame(step);
    })`);
    const firstDeleted = swap.seen.findIndex((x) => x[0]);
    const outOps = swap.seen.slice(0, firstDeleted).map((x) => x[1]);
    const inOps = swap.seen.slice(firstDeleted).map((x) => x[1]);
    check('„Für alle gelöscht“: alte Blase blendet aus, dann „gelöscht“ ein – dieselbe Zeile',
      swap.same && firstDeleted > 0 && between(outOps, 0.05, 0.95) && between(inOps, 0.05, 0.95) && inOps.at(-1) === 1, `aus ${brief(outOps)} · ein ${brief(inOps)}`);
    // Netz-Chat: Die Bridge bestätigt eine eigene Sendung und benennt sie um (txn = alte ID) – dieselbe Zeile, kein Geist.
    await page.eval(SETTLE);
    state.long.push({ ...real, id: 'TX1', text: 'Über die Bridge', time: Date.now(), status: 0 });
    pushMessages(latest());
    await waitFor('TX1', () => page.eval("!!document.querySelector('.msg[data-id=\"TX1\"]')"));
    await page.eval(SETTLE);
    await page.eval(`window.__tx = document.querySelector('.msg[data-id="TX1"]')`);
    Object.assign(state.long.find((m) => m.id === 'TX1'), { id: 'EV1', txn: 'TX1', status: 1 });
    pushMessages(latest());
    await waitFor('EV1', () => page.eval("!!document.querySelector('.msg[data-id=\"EV1\"]')"));
    const renamed = await page.eval(`(() => {
      const el = document.querySelector('.msg[data-id="EV1"]');
      const fades = el.getAnimations().filter((a) => a.effect?.getKeyframes?.().some((k) => k.opacity !== undefined)).length;
      return { same: el === window.__tx, ghosts: document.querySelectorAll('#messages > .vanishing').length, fades };
    })()`);
    check('Netz-Chat: umbenannt nach der Bestätigung – dieselbe Zeile, ohne Aus- und Einblenden', renamed.same && renamed.ghosts === 0 && renamed.fades === 0, JSON.stringify(renamed));
    await frames(page, shots, 'neue-nachricht', `(() => { const m = { ...S.msgs.at(-1), kind: 0, image: null, voice: null, reply: null, id: 'BILD1', outgoing: false, sender: 'Lucas Brandt', senderKey: 'aa11', text: 'Super, bis gleich 👋', time: Date.now(), reactions: [], status: 3 }; S.msgs = [...S.msgs, m]; renderMessages(false, { animate: true }); })()`, RECT('#conversation'));

    // ------------------------------------------------------------ Fotos reservieren ihren Platz
    const photos = await page.eval(`(() => {
      const boxes = [...document.querySelectorAll('#messages .image:not(.video)')];
      return boxes.map((b) => ({ h: Math.round(b.getBoundingClientRect().height), img: !!b.querySelector('img')?.complete }));
    })()`);
    check('Fotos: Platz vorab reserviert (Seitenverhältnis), keine Höhe 0', photos.length > 0 && photos.every((p) => p.h > 60), JSON.stringify(photos.slice(0, 5)));
    const fresh = await page.eval(`new Promise((resolve) => {
      // Neues Foto, das noch niemand geladen hat: Höhe vor und nach dem Laden, Einblenden.
      const m = { ...S.msgs.find((x) => x.kind === 1), id: 'L4', time: Date.now() };
      MEDIA.cache.delete('L4#p');
      const row = messageRow(m, null, true, false, true, new Map());
      document.getElementById('messages').append(row);
      // Fotos laden, sobald sie zu sehen sind (mediaload.js): ins Bild holen.
      row.scrollIntoView({ block: 'center' });
      const box = row.querySelector('.image');
      const before = Math.round(box.getBoundingClientRect().height);
      const img = box.querySelector('img');
      const done = () => setTimeout(() => { const r = { before, after: Math.round(box.getBoundingClientRect().height), fade: img.classList.contains('fade-img'), loaded: img.classList.contains('loaded') }; row.remove(); resolve(r); }, 350);
      if (img.complete && img.src) done(); else img.addEventListener('load', done, { once: true });
      setTimeout(done, 3000);
    })`);
    check('… neu geladenes Foto: Zeile springt nicht und blendet ein', fresh.before > 60 && fresh.before === fresh.after && fresh.fade && fresh.loaded, JSON.stringify(fresh));

    // ------------------------------------------------------------ „Nach unten“
    await page.eval("document.getElementById('messages').scrollTop = document.getElementById('messages').scrollHeight - document.getElementById('messages').clientHeight - 700");
    await waitFor('Knopf „Nach unten“', () => page.eval("!document.getElementById('to-bottom').hidden"), 3000);
    await page.eval(SETTLE);
    const near = await page.eval(`(() => { document.getElementById('to-bottom').click(); return ${sample("(() => { const b = document.getElementById('messages'); return Math.round(b.scrollHeight - b.scrollTop - b.clientHeight); })()", 900)}; })()`);
    check('„Nach unten“ bei kurzer Entfernung: weich (Zwischenwerte), am Ende unten', between(near, 20, 680) && near.at(-1) < 2, brief(near.slice(0, 12)));
    await waitFor('Knopf weg', () => page.eval("document.getElementById('to-bottom').hidden"), 3000);
    check('… der Knopf blendet danach aus und ist verborgen', true);
    // Weit oben, aber nicht so weit, dass Älteres nachlädt.
    await page.eval("document.getElementById('messages').scrollTop = 200");
    await waitFor('Knopf „Nach unten“', () => page.eval("!document.getElementById('to-bottom').hidden"), 3000);
    await page.eval(SETTLE);
    const far = await page.eval(`(() => { const b = document.getElementById('messages'); const vh = b.clientHeight; const from = b.scrollHeight - b.clientHeight - b.scrollTop; document.getElementById('to-bottom').click(); return ${sample("(() => { const b = document.getElementById('messages'); return Math.round(b.scrollHeight - b.scrollTop - b.clientHeight); })()", 900)}.then((list) => ({ vh, from, list })); })()`);
    check('… bei großer Entfernung: sofort fast unten, nur das letzte Stück weich', far.from > 4 * far.vh && far.list[1] <= far.vh + 2 && far.list.at(-1) < 2, `von ${far.from} px: ${brief(far.list.slice(0, 8))}`);
    await page.eval(SETTLE);

    // ------------------------------------------------------------ Chatliste: nach oben rücken (FLIP), Plakette
    await page.eval("document.getElementById('chat-list').scrollTop = 0");
    const row = (id) => `[...document.querySelectorAll('#chat-list .chat-row')].find((el) => el._chat === '${id}')`;
    await page.eval(`window.__x3 = ${row('x3')}; window.__first = document.querySelector('#chat-list .chat-row')`);
    const i3 = state.chats.findIndex((c) => c.id === 'x3');
    const moved = { ...state.chats[i3], lastText: 'Ganz neu!', lastTime: Date.now(), unread: 0 };
    state.chats = [moved, ...state.chats.filter((c) => c.id !== 'x3')];
    pushChats();
    await waitFor('x3 oben', () => page.eval("document.querySelector('#chat-list .chat-row')._chat === 'x3'"));
    const flip = await page.eval(`(() => {
      const rows = [...document.querySelectorAll('#chat-list .chat-row')].slice(0, 6);
      return { same: rows[0] === window.__x3, sameFirst: rows.includes(window.__first), animated: rows.filter((el) => el.getAnimations().some((a) => a.playState === 'running')).length };
    })()`);
    check('Chat rückt nach oben: dieselben Zeilen-Elemente, die anderen gleiten (FLIP)', flip.same && flip.sameFirst && flip.animated >= 3, JSON.stringify(flip));
    await page.eval(SETTLE);
    // Plakette: neue Chatliste mit Ungelesenen (wie onChats), dann gelesen – im Fenster ausgelöst, damit nichts verpasst wird.
    const unread = (n) => `(() => { S.chats = S.chats.map((c) => (c.id === 'x3' ? { ...c, unread: ${n} } : c)); renderChatList(); const b = ${row('x3')}.querySelector('.badge'); return { badge: !!b, text: b?.textContent || '', anim: b ? b.getAnimations().length : 0, leaving: !!b?.classList.contains('leaving') }; })()`;
    const badgeIn = await page.eval(unread(2));
    check('Ungelesen: Plakette erscheint mit kurzer Skalierung', badgeIn.badge && badgeIn.text === '2' && badgeIn.anim > 0 && !badgeIn.leaving, JSON.stringify(badgeIn));
    await page.eval(SETTLE);
    const badgeOut = await page.eval(unread(0));
    await sleep(350);
    check('Gelesen: Plakette schrumpft weg und ist danach weg', badgeOut.leaving && badgeOut.anim > 0 && (await page.eval(`!${row('x3')}.querySelector('.badge')`)), JSON.stringify(badgeOut));
    const x8 = state.chats.findIndex((c) => c.id === 'x8');
    await frames(page, shots, 'chatliste-umsortieren', `(() => { const c = { ...S.chats[${x8}], lastText: 'Neue Nachricht', lastTime: Date.now(), unread: 1 }; S.chats = [c, ...S.chats.filter((x) => x.id !== 'x8')]; renderChatList(); })()`, RECT('#sidebar'));
    state.chats = await page.eval('S.chats');

    // ------------------------------------------------------------ Menü ⋮ im Chatkopf (Umschalter)
    await page.eval("document.getElementById('conv-menu').click()");
    const menu = await page.eval("(() => { const m = document.querySelector('.menu.chat-menu'); return { open: !!m, anim: m ? m.getAnimations().length : 0, origin: m?.style.transformOrigin || '' }; })()");
    check('Menü ⋮: öffnet mit Einblenden aus der Ecke am Knopf', menu.open && menu.anim > 0 && /100%|0px|\d+px 0/.test(menu.origin), JSON.stringify(menu));
    await page.eval(SETTLE);
    await page.eval("document.getElementById('conv-menu').click()");
    const closing = await page.eval("({ leaving: !!document.querySelector('.menu.chat-menu.leaving'), open: !!document.querySelector('.menu.chat-menu:not(.leaving)') })");
    check('… zweiter Klick schließt (blendet aus)', closing.leaving && !closing.open, JSON.stringify(closing));
    await sleep(300);
    check('… danach wirklich aus dem DOM', await page.eval("!document.querySelector('.menu')"));
    await page.eval("document.getElementById('conv-menu').click()");
    await page.eval("document.getElementById('conv-menu').click()");
    await page.eval("document.getElementById('conv-menu').click()");
    check('… schnell hintereinander: auf, zu, auf – offen ist genau eins', await page.eval("document.querySelectorAll('.menu.chat-menu:not(.leaving)').length === 1"));
    await page.eval('closeFloating()');
    await sleep(300);
    await frames(page, shots, 'menue-auf', "document.getElementById('conv-menu').click()", RECT('#conversation'));
    await frames(page, shots, 'menue-zu', 'closeFloating()', RECT('#conversation'));

    // ------------------------------------------------------------ Leiste rechts (Umschalter über den Kopf) – in der Gruppe
    // „Schweden 2026“, deren Info das simulierte Handy kennt.
    await page.eval("openChat('g1')");
    await page.eval(SETTLE);
    await page.eval("document.querySelector('.conv-who').click()");
    await waitFor('Leiste', () => page.eval("!!document.getElementById('panel')"));
    check('Leiste rechts: gleitet herein', await page.eval("document.getElementById('panel').getAnimations().length > 0 && document.querySelector('.app').classList.contains('with-panel')"));
    await page.eval(SETTLE);
    await page.eval("document.querySelector('.conv-who').click()");
    const panelClosing = await page.eval("({ leaving: !!document.querySelector('.panel.leaving'), id: !!document.getElementById('panel'), cls: document.querySelector('.app').classList.contains('with-panel') })");
    check('… erneuter Klick auf den Kopf schließt: gleitet hinaus, Spalte bleibt so lange', panelClosing.leaving && !panelClosing.id && panelClosing.cls, JSON.stringify(panelClosing));
    await sleep(350);
    check('… danach weg (kein .panel, keine Spalte)', await page.eval("!document.querySelector('.panel') && !document.querySelector('.app').classList.contains('with-panel')"));
    await page.eval("openPanel('info'); closePanel(); openPanel('search')");
    await sleep(350);
    check('… schnell wieder geöffnet: genau eine Leiste', await page.eval("document.querySelectorAll('.panel').length === 1 && !!document.getElementById('chat-search')"));
    await page.eval('closePanel()');
    await sleep(350);
    await frames(page, shots, 'leiste-auf', "openPanel('info')");
    await sleep(300);
    await frames(page, shots, 'leiste-zu', 'closePanel()');

    // ------------------------------------------------------------ Dialoge (Modals)
    const CONFIRM = "dialog({ title: 'Chat leeren?', text: 'Alle Nachrichten in diesem Chat werden gelöscht.', confirm: 'Leeren', danger: true, onConfirm: () => {} })";
    // Auslöser mit Fokus (wie nach einem Klick auf einen Knopf im Kopf).
    await page.eval("document.getElementById('conv-search').focus()");
    const grow = await page.eval(`(() => {
      ${CONFIRM};
      return ${sample("[Number(getComputedStyle(document.querySelector('.overlay')).opacity), (() => { const m = /matrix\\(([^,]+)/.exec(getComputedStyle(document.querySelector('.overlay .dialog')).transform); return m ? Number(m[1]) : 1; })()]", 260)};
    })()`);
    check('Dialog: Abdunkeln blendet ein, Inhalt wächst von 0,96 auf 1', between(grow.map((f) => f[0]), 0.05, 0.95) && grow.some((f) => f[1] >= 0.955 && f[1] < 0.99) && grow.at(-1)[0] === 1 && grow.at(-1)[1] === 1, grow.slice(0, 8).map((f) => `${f[0].toFixed(2)}/${f[1].toFixed(3)}`).join(' '));
    const opened = await page.eval("({ focus: document.activeElement?.textContent || document.activeElement?.className, inModal: !!document.activeElement?.closest('.overlay'), inert: document.getElementById('root').inert })");
    check('… Fokus geht hinein (bei Rückfragen auf „Abbrechen“), Oberfläche darunter gesperrt', opened.inModal && opened.focus === 'Abbrechen' && opened.inert === true, JSON.stringify(opened));
    await page.eval(SETTLE);
    await page.send('Input.dispatchKeyEvent', { type: 'rawKeyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27 });
    await page.send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27 });
    const escaped = await page.eval("(() => { const o = document.querySelector('.overlay'); return { leaving: !!o?.classList.contains('leaving'), anim: o ? o.getAnimations().length : 0, inert: document.getElementById('root').inert, focus: document.activeElement?.id || '' }; })()");
    check('Escape schließt mit Animation, Oberfläche sofort wieder frei, Fokus zurück zum Auslöser', escaped.leaving && escaped.anim > 0 && escaped.inert === false && escaped.focus === 'conv-search', JSON.stringify(escaped));
    await sleep(300);
    check('… danach wirklich aus dem DOM', await page.eval("!document.querySelector('.overlay')"));
    await page.eval(CONFIRM);
    await page.eval(SETTLE);
    await page.eval("document.querySelector('.overlay .buttons button').click()");
    check('Abbrechen: blendet aus', await page.eval("!!document.querySelector('.overlay.leaving')"));
    await sleep(300);
    await page.eval(CONFIRM);
    await page.eval(SETTLE);
    await page.eval("(() => { const o = document.querySelector('.overlay'); o.dispatchEvent(new MouseEvent('click', { bubbles: true })); })()");
    check('Klick daneben: blendet aus', await page.eval("!!document.querySelector('.overlay.leaving')"));
    await sleep(300);
    check('… danach wirklich aus dem DOM, nichts mehr gesperrt', await page.eval("!document.querySelector('.overlay') && !document.getElementById('root').inert"));
    // Vollbild eines Fotos: Abdunkeln und Bild wachsen, Escape blendet aus.
    await page.eval("openChat('long1')");
    await page.eval(SETTLE);
    await page.eval("openViewer(S.msgs.findLast((m) => m.kind === 1 && !m.deleted).id)");
    check('Vollbild: blendet ein, das Bild wächst', await page.eval("document.querySelector('.viewer').getAnimations().length > 0 && document.querySelector('.viewer > .v-body').getAnimations().length > 0 && document.getElementById('root').inert"));
    await page.eval(SETTLE);
    await page.send('Input.dispatchKeyEvent', { type: 'rawKeyDown', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27 });
    await page.send('Input.dispatchKeyEvent', { type: 'keyUp', key: 'Escape', code: 'Escape', windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27 });
    check('… Escape: blendet aus', await page.eval("!!document.querySelector('.viewer.leaving') && !document.getElementById('root').inert"));
    await sleep(300);
    check('… danach weg', await page.eval("!document.querySelector('.viewer')"));
    if (shots) {
      await frames(page, shots, 'vollbild-auf', "openViewer(S.msgs.findLast((m) => m.kind === 1 && !m.deleted).id)");
      await page.eval("document.querySelector('.viewer')?.closeViewer?.()");
      await sleep(300);
    }
    // Senden-Vorschau (Anhang): blendet ein, ✕ blendet aus.
    await page.eval("openSendDialog([{ name: 'Notizen.txt', size: 1200, mime: 'text/plain', as: 'file', caption: '' }])");
    const sd = await page.eval("({ anim: document.querySelector('.send-dialog').getAnimations().length, focus: document.activeElement?.className })");
    check('Senden-Vorschau: blendet ein, Fokus in der Bildunterschrift', sd.anim > 0 && sd.focus === 'sd-caption', JSON.stringify(sd));
    await page.eval(SETTLE);
    await page.eval("document.querySelector('.send-dialog .sd-head .icon-btn').click()");
    check('… ✕ blendet aus', await page.eval("!!document.querySelector('.send-dialog.leaving')"));
    await sleep(300);
    check('… danach weg', await page.eval("!document.querySelector('.send-dialog')"));
    await frames(page, shots, 'dialog-auf', "dialog({ title: 'Chat leeren?', text: 'Alle Nachrichten in diesem Chat werden gelöscht.', confirm: 'Leeren', danger: true, onConfirm: () => {} })");
    await page.eval("document.querySelector('.overlay')?.remove()");
    await sleep(300);
    await page.eval("toast('Text kopiert')");
    check('Hinweis: blendet ein', await page.eval("!document.getElementById('toast').hidden && document.getElementById('toast').getAnimations().length > 0"));
    await page.eval("MeshMotion.hide(document.getElementById('toast'))");
    await sleep(300);
    check('… und wieder aus (danach verborgen)', await page.eval("document.getElementById('toast').hidden"));

    // ------------------------------------------------------------ Seitenleiste: Neuer Chat gleitet herein
    // Nicht auf showStatus warten (es lädt die Status vom Handy) – geprüft wird das erste Bild nach dem Wechsel.
    check('Seitenleiste: Status gleitet herein', await page.eval(`(() => { showStatus(); return new Promise((r) => requestAnimationFrame(() => r([...document.getElementById('sidebar').children].some((el) => el.getAnimations().length)))); })()`));
    await page.eval(SETTLE);
    await page.eval("S.sideMode = 'chats'; renderSidebar()");
    await page.eval(SETTLE);

    // Suchfeld: neuer Stand vom Handy zeichnet die Seitenleiste neu – man tippt weiter.
    await page.eval("document.getElementById('search').focus()");
    await page.send('Input.insertText', { text: 'Kon' });
    phone.send({ t: 'event', e: 'profile', name: 'Anna', about: 'Neu', key: 'ab'.repeat(32), shortId: 'abcd1234', avatarId: null });
    await sleep(300);
    const search = await page.eval("({ focused: document.activeElement?.id === 'search', value: document.getElementById('search').value, caret: document.getElementById('search').selectionStart })");
    check('Suchfeld: Neuzeichnen der Seitenleiste nimmt den Fokus nicht weg', search.focused && search.value === 'Kon' && search.caret === 3, JSON.stringify(search));
    await page.eval("(() => { const s = document.getElementById('search'); s.value = ''; s.dispatchEvent(new Event('input')); s.blur(); })()");

    // ------------------------------------------------------------ Dunkel: Bildfolgen
    if (shots) {
      await emulate(page, { dark: true });
      await sleep(400);
      await page.eval(SETTLE);
      await frames(page, shots, 'dunkel-chatwechsel', "openChat('long1')", RECT('#conversation'));
      await page.eval("openChat('g1')");
      await page.eval(SETTLE);
      await frames(page, shots, 'dunkel-menue-auf', "document.getElementById('conv-menu').click()", RECT('#conversation'));
      await page.eval('closeFloating()');
      await sleep(300);
      await frames(page, shots, 'dunkel-leiste-auf', "openPanel('info')");
      await page.eval('closePanel()');
      await sleep(300);
      await frames(page, shots, 'dunkel-dialog-auf', "dialog({ title: 'Chat leeren?', text: 'Alle Nachrichten in diesem Chat werden gelöscht.', confirm: 'Leeren', danger: true, onConfirm: () => {} })");
      await page.eval("document.querySelector('.overlay')?.remove()");
      await sleep(300);
      state.delay.open = 1500;
      await page.eval("S.msgCache.delete('bb22'); void openChat('bb22')");
      await sleep(700);
      await photo(page, shots, 'dunkel-platzhalter-verlauf', RECT('#conversation'));
      await sleep(1200);
      state.delay.open = 0;
      await emulate(page, { dark: false });
      await sleep(400);
    }

    // ------------------------------------------------------------ Schmales Fenster (Browser am Handy)
    await page.send('Emulation.setDeviceMetricsOverride', { width: 390, height: 760, deviceScaleFactor: 1, mobile: true });
    await page.eval("openChat('g1')");
    await sleep(400);
    const narrow = await page.eval("({ side: getComputedStyle(document.getElementById('sidebar')).display, conv: getComputedStyle(document.getElementById('conversation')).display, back: getComputedStyle(document.querySelector('.conv-back')).display, width: Math.round(document.getElementById('conversation').getBoundingClientRect().width) })");
    check('Schmal: Gespräch füllt das Fenster, Chatliste verborgen, Zurück-Pfeil im Kopf', narrow.side === 'none' && narrow.conv !== 'none' && narrow.back !== 'none' && narrow.width === 390, JSON.stringify(narrow));
    await photo(page, shots, 'schmal-gespraech');
    await page.eval("document.querySelector('.conv-back').click()");
    await sleep(400);
    const list = await page.eval("({ side: getComputedStyle(document.getElementById('sidebar')).display, conv: getComputedStyle(document.getElementById('conversation')).display, open: S.open })");
    check('… Zurück: Chatliste', list.side !== 'none' && list.conv === 'none' && list.open === null, JSON.stringify(list));
    await photo(page, shots, 'schmal-liste');
    await page.send('Emulation.setDeviceMetricsOverride', { width: 1100, height: 720, deviceScaleFactor: 1, mobile: false });
    await page.eval("openChat('long1')");
    await page.eval(SETTLE);

    // ------------------------------------------------------------ Weniger Bewegung
    await emulate(page, { reduce: true });
    await sleep(200);
    check('Weniger Bewegung (System): .no-motion an <html>', await page.eval("document.documentElement.classList.contains('no-motion') && !MeshMotion.enabled()"));
    await page.eval("document.getElementById('conv-menu').click()");
    check('… Menü ohne Animation', await page.eval(`!!document.querySelector('.menu.chat-menu') && ${MOVING}.length === 0`), String(await page.eval(`${MOVING}.map((a) => a.animationName || a.id || a.effect.target?.className).join(',')`)));
    await page.eval("document.getElementById('conv-menu').click()");
    check('… geschlossen sofort weg', await page.eval("!document.querySelector('.menu')"));
    await page.eval("openPanel('info')");
    await page.eval('closePanel()');
    check('… Leiste rechts sofort zu', await page.eval("!document.querySelector('.panel') && !document.querySelector('.app').classList.contains('with-panel')"));
    await page.eval(CONFIRM);
    const calmDialog = await page.eval(`({ anim: ${MOVING}.length, inert: document.getElementById('root').inert })`);
    await page.eval("document.querySelector('.overlay .buttons button').click()");
    check('… Dialog ohne Animation auf und sofort wieder zu (Sperre auch)', calmDialog.anim === 0 && calmDialog.inert && (await page.eval("!document.querySelector('.overlay') && !document.getElementById('root').inert")), JSON.stringify(calmDialog));
    const calm = await page.eval(`(() => { openChat('g1'); const a = ${MOVING}.length; openChat('long1'); return a + ${MOVING}.length; })()`);
    check('… Chatwechsel ohne Einblenden', calm === 0, `${calm} Animationen`);
    const plain = { ...state.long.at(-1), id: 'NEU2', outgoing: false, sender: 'Tom Kälkert', senderKey: 'dd44', text: 'Ohne Bewegung', time: Date.now(), reactions: [], reply: null, kind: 0, image: null, voice: null };
    state.long.push(plain);
    pushMessages(latest());
    await waitFor('NEU2', () => page.eval("!!document.querySelector('.msg[data-id=\"NEU2\"]')"));
    check('… neue Nachricht ohne Hereingleiten', await page.eval("document.querySelector('.msg[data-id=\"NEU2\"]').getAnimations().length === 0"));
    await emulate(page, { reduce: false });
    await sleep(200);

    // ------------------------------------------------------------ Schalter „Animationen“ in Einstellungen → Chats
    const SWITCH = "document.querySelector('#sidebar .motion-setting input')";
    const motionSetting = () => page.eval(`(() => { const i = ${SWITCH}; if (!i) return null; const row = i.closest('.set-row'); return { text: row.querySelector('.set-title').textContent, sub: row.querySelector('.set-sub')?.textContent || '', checked: i.checked, disabled: i.disabled }; })()`);
    await page.eval("showSection('settings'); openSettingsPage('chats')");
    const item = await motionSetting();
    check('Einstellungen → Chats: Schalter „Animationen“ (an)', item && item.text === 'Animationen' && item.checked && !item.disabled, JSON.stringify(item));
    if (shots) await photo(page, shots, 'einstellungen-animationen', RECT('#sidebar'));
    await page.eval(`${SWITCH}.click()`);
    await sleep(100);
    check('… ausgeschaltet: .no-motion, gemerkt', await page.eval("document.documentElement.classList.contains('no-motion') && localStorage.getItem('motion') === 'off'"));
    check('… Schalter steht auf aus', (await motionSetting())?.checked === false);
    await page.eval("showSection('chats'); document.querySelector('#sidebar .side-head .icon-btn:last-child').click()");
    check('… Menü ⋮ dann ohne Animation – und ohne den Schalter (der steht nur in den Einstellungen)', await page.eval(`!!document.querySelector('.menu:not(.leaving)') && ${MOVING}.length === 0 && !document.querySelector('.menu .motion-menu')`));
    await page.eval("closeFloating(); showSection('settings'); openSettingsPage('chats')");
    await page.eval(`${SWITCH}.click()`);
    await sleep(100);
    check('… wieder an', await page.eval("!document.documentElement.classList.contains('no-motion') && localStorage.getItem('motion') === null"));
    await emulate(page, { reduce: true });
    await page.eval("showSection('settings'); openSettingsPage('chats')");
    const reduced = await motionSetting();
    check('… bei „weniger Bewegung“ im System gesperrt mit Hinweis', !!reduced && reduced.disabled && /System/.test(reduced.sub), JSON.stringify(reduced));
    await page.eval("showSection('chats')");
    await emulate(page, { reduce: false });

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
