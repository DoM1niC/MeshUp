#!/usr/bin/env node
// Bringt die Seiten auf Stand: Bildschirmfotos einbauen, ?v=<Prüfsumme> an CSS, JS und Bilder,
// das kleine Inline-Skript fürs Design (dessen Hash in der CSP von server.js steht), Bildschirmfotos
// im JSON-LD und das FAQPage-JSON-LD aus der sichtbaren FAQ.
//
//   node site/tools/build.mjs                   # Seiten aktualisieren
//   node site/tools/build.mjs --check           # nur prüfen (Exit 1, wenn etwas veraltet ist)
//   node site/tools/build.mjs --root <ordner>   # anderer Seitenordner (z. B. eine Vorschau-Kopie)
//
// Vertrag mit den Bildschirmfotos: assets/screens/<gerät>-<szene>-<theme>-<sprache>.webp,
// gerät ∈ {android, desktop}, theme ∈ {dark, light}, sprache ∈ {de, en}, dazu optional
// assets/screens/screens.json mit file, gerät, szene, theme, sprache, breite, höhe, alt_de, alt_en.
// Fehlen Breite/Höhe, liest das Skript sie aus dem WebP-Kopf; fehlen Alt-Texte, gelten die unten.
//
// In den Seiten stehen Platzhalter <!-- screen:NAME --> … <!-- /screen:NAME -->; dazwischen
// schreibt das Skript das passende <picture> (hell als <img>, dunkel als <source> mit
// prefers-color-scheme). Die englische Seite nimmt -en, wenn vorhanden, sonst -de. Fehlt eine Szene,
// springt die nächste aus der Liste ein, sonst bleibt der Platz leer. Eine Galerie für übrige Szenen
// (<!-- screen:gallery -->) ist optional; ohne Platzhalter entfällt sie.
// Ohne irgendein Bild unter assets/screens/ geht das Skript von den Pflichtbildern aus
// (android chats/chat und desktop chat, hell+dunkel, de) – so bleibt die Seite auch vor dem
// Zusammenführen mit den echten Bildern vollständig.

import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync, writeFileSync, openSync, readSync, closeSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

// Inline-Skript fürs Design: eine Quelle (server.js), dort steht auch sein Hash in der CSP.
const { THEME_INIT } = createRequire(import.meta.url)('../server.js');
const SITE_URL = 'https://meshup.3xd.eu';

const args = process.argv.slice(2);
const CHECK = args.includes('--check');
const QUIET = args.includes('--quiet');
const rootArg = args.indexOf('--root');
const ROOT = rootArg >= 0 ? resolve(args[rootArg + 1]) : resolve(dirname(fileURLToPath(import.meta.url)), '..');
const SCREENS = join(ROOT, 'assets', 'screens');

const PAGES = [
  { file: 'index.html', lang: 'de', prefix: '' },
  { file: 'en/index.html', lang: 'en', prefix: '../' },
];
// Seiten ohne Bildschirmfotos, nur ?v= für CSS/JS. bridge.html: nicht verlinkte Seite für eine Anbindung an eine
// MeshUp-Bridge (provision.js); ihr QR-Code kommt ungestempelt aus web/qrcode.js (MeshUp im Browser, eigener Build).
const OTHER_PAGES = ['impressum.html', 'datenschutz.html', 'en/imprint.html', 'en/privacy.html', '404.html', 'bridge.html', 'en/bridge.html'];

const NAME_RE = /^(android|desktop)-([a-z0-9]+)-(dark|light)-(de|en)\.webp$/;

// Plätze in der Reihenfolge, in der sie Szenen bekommen (bereits vergebene Szenen springen nicht doppelt ein).
// Die Startseite hat je Abschnitt eine „Bühne“ mit einem Platz; fehlt dessen Szene, bleibt die Bühne ohne Handy
// (die schwebenden Oberflächen-Ausschnitte stehen dann allein). desktop-back liegt halb verdeckt hinter desktop.
const SLOTS = [
  { name: 'hero-front', device: 'android', scenes: ['chats', 'chat'], cls: 'device--front', eager: true, priority: true },
  { name: 'hero-back', device: 'android', scenes: ['chat', 'group'], cls: 'device--back', eager: true },
  { name: 'offline', device: 'android', scenes: ['offline'] },
  { name: 'call', device: 'android', scenes: ['call'] },
  { name: 'group', device: 'android', scenes: ['group'] },
  { name: 'status', device: 'android', scenes: ['status'] },
  { name: 'security', device: 'android', scenes: ['security'] },
  { name: 'location', device: 'android', scenes: ['location'] },
  { name: 'desktop', device: 'desktop', scenes: ['chat', 'group'] },
  { name: 'desktop-back', device: 'desktop', scenes: ['group'], cls: 'device--behind' },
  { name: 'devices', device: 'android', scenes: ['devices'] },
];

// Galerie: optionale Szenen mit Bildunterschrift (von Hand formuliert) und Ersatz-Alt-Text.
const GALLERY = [
  ['android', 'group', {
    de: ['Gruppen', 'Mit Admins, Einladungslink und anonymem Beitritt.', 'Bildschirmfoto: Gruppenchat in MeshUp'],
    en: ['Groups', 'With admins, invite links and anonymous joining.', 'Screenshot: a group chat in MeshUp'],
  }],
  ['android', 'status', {
    de: ['Status', 'Fotos, Videos und Text für 24 Stunden.', 'Bildschirmfoto: Status-Übersicht in MeshUp'],
    en: ['Status', 'Photos, videos and text for 24 hours.', 'Screenshot: status updates in MeshUp'],
  }],
  ['android', 'call', {
    de: ['Anrufe', 'Sprache und Video direkt zwischen den Geräten.', 'Bildschirmfoto: Anruf in MeshUp'],
    en: ['Calls', 'Voice and video straight between devices.', 'Screenshot: a call in MeshUp'],
  }],
  ['android', 'offline', {
    de: ['Ohne Internet', 'Geräte in der Nähe über WLAN und Bluetooth.', 'Bildschirmfoto: Geräte in der Nähe, verbunden über WLAN und Bluetooth'],
    en: ['No internet needed', 'Nearby devices over Wi-Fi and Bluetooth.', 'Screenshot: nearby devices connected over Wi-Fi and Bluetooth'],
  }],
  ['android', 'location', {
    de: ['Live-Standort', 'Alle, die gerade mit dir teilen, auf einer Karte.', 'Bildschirmfoto: Live-Karte mit geteilten Standorten'],
    en: ['Live location', 'Everyone sharing with you on one map.', 'Screenshot: live map with shared locations'],
  }],
  ['android', 'security', {
    de: ['Sicherheitsnummer', 'Kontakte per QR-Code oder Nummer prüfen.', 'Bildschirmfoto: Sicherheitsnummer eines Kontakts'],
    en: ['Safety number', 'Verify contacts by QR code or number.', 'Screenshot: a contact’s safety number'],
  }],
  ['android', 'devices', {
    de: ['Mehrere Geräte', 'Ein Konto auf mehreren Handys.', 'Bildschirmfoto: verknüpfte Geräte in MeshUp'],
    en: ['Multiple devices', 'One account on several phones.', 'Screenshot: linked devices in MeshUp'],
  }],
  ['desktop', 'group', {
    de: ['Gruppen am Computer', 'Gruppenchat im Desktop-Client.', 'Bildschirmfoto: Gruppenchat in MeshUp Desktop'],
    en: ['Groups on the desktop', 'A group chat in the desktop client.', 'Screenshot: a group chat in MeshUp Desktop'],
  }],
];

const DEFAULT_ALT = {
  'android-chats': { de: 'Bildschirmfoto: Chatliste von MeshUp auf einem Android-Handy', en: 'Screenshot: MeshUp chat list on an Android phone' },
  'android-chat': { de: 'Bildschirmfoto: Unterhaltung in MeshUp mit Sprechblasen und Häkchen', en: 'Screenshot: a MeshUp conversation with message bubbles and ticks' },
  'desktop-chat': { de: 'Bildschirmfoto: MeshUp Desktop mit Chatliste und geöffneter Unterhaltung', en: 'Screenshot: MeshUp Desktop with chat list and an open conversation' },
};
for (const [device, scene, t] of GALLERY) DEFAULT_ALT[`${device}-${scene}`] = { de: t.de[2], en: t.en[2] };

const GALLERY_TEXT = {
  de: {
    id: 'einblicke', eyebrow: 'Einblicke', title: 'So sieht MeshUp aus',
    lead: 'Ein paar Bildschirme aus der App – zum Durchwischen.', region: 'Bildschirmfotos',
  },
  en: {
    id: 'screens', eyebrow: 'A closer look', title: 'What MeshUp looks like',
    lead: 'A few screens from the app – swipe or scroll for more.', region: 'Screenshots',
  },
};

function log(...m) {
  if (!QUIET) console.log(...m);
}

function warn(...m) {
  console.warn('Warnung:', ...m);
}

function esc(s) {
  return String(s).replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

function hashFile(path) {
  return createHash('sha256').update(readFileSync(path)).digest('hex').slice(0, 10);
}

/** Breite und Höhe aus dem WebP-Kopf (VP8, VP8L, VP8X); null, wenn unbekannt. */
export function webpSize(path) {
  const b = Buffer.alloc(30);
  const fd = openSync(path, 'r');
  try {
    readSync(fd, b, 0, 30, 0);
  } finally {
    closeSync(fd);
  }
  if (b.toString('ascii', 0, 4) !== 'RIFF' || b.toString('ascii', 8, 12) !== 'WEBP') return null;
  const chunk = b.toString('ascii', 12, 16);
  if (chunk === 'VP8X') {
    return { width: 1 + b.readUIntLE(24, 3), height: 1 + b.readUIntLE(27, 3) };
  }
  if (chunk === 'VP8 ' && b[23] === 0x9d && b[24] === 0x01 && b[25] === 0x2a) {
    return { width: b.readUInt16LE(26) & 0x3fff, height: b.readUInt16LE(28) & 0x3fff };
  }
  if (chunk === 'VP8L' && b[20] === 0x2f) {
    const width = 1 + (((b[22] & 0x3f) << 8) | b[21]);
    const height = 1 + (((b[24] & 0x0f) << 10) | (b[23] << 2) | ((b[22] & 0xc0) >> 6));
    return { width, height };
  }
  return null;
}

function pick(obj, ...keys) {
  for (const k of keys) if (obj[k] !== undefined && obj[k] !== null && obj[k] !== '') return obj[k];
  return undefined;
}

/** Verfügbare Bilder: screens.json und alles, was unter assets/screens/ nach dem Namensmuster liegt. */
function loadScreens() {
  const byFile = new Map();
  const manifest = join(SCREENS, 'screens.json');
  if (existsSync(manifest)) {
    let data;
    try {
      data = JSON.parse(readFileSync(manifest, 'utf8'));
    } catch (e) {
      throw new Error(`screens.json ist kein gültiges JSON: ${e.message}`);
    }
    const list = Array.isArray(data) ? data : Array.isArray(data.screens) ? data.screens : [];
    for (const raw of list) {
      const file = String(pick(raw, 'file', 'datei') || '').replace(/^.*\//, '');
      const m = NAME_RE.exec(file);
      if (!m) {
        warn(`screens.json: „${file}“ passt nicht zum Namensmuster – übergangen`);
        continue;
      }
      byFile.set(file, {
        file,
        device: pick(raw, 'gerät', 'geraet', 'device') || m[1],
        scene: pick(raw, 'szene', 'scene') || m[2],
        theme: pick(raw, 'theme') || m[3],
        lang: pick(raw, 'sprache', 'lang', 'language') || m[4],
        width: Number(pick(raw, 'breite', 'width')) || undefined,
        height: Number(pick(raw, 'höhe', 'hoehe', 'height')) || undefined,
        alt_de: pick(raw, 'alt_de'),
        alt_en: pick(raw, 'alt_en'),
      });
    }
  }
  if (existsSync(SCREENS)) {
    for (const file of readdirSync(SCREENS)) {
      const m = NAME_RE.exec(file);
      if (!m) continue;
      if (!byFile.has(file)) byFile.set(file, { file, device: m[1], scene: m[2], theme: m[3], lang: m[4] });
    }
  }
  const screens = [];
  for (const s of byFile.values()) {
    const path = join(SCREENS, s.file);
    if (!existsSync(path)) {
      warn(`${s.file} steht in screens.json, fehlt aber unter assets/screens/ – übergangen`);
      continue;
    }
    if (!s.width || !s.height) {
      const size = webpSize(path);
      if (size) Object.assign(s, size);
    }
    s.hash = hashFile(path);
    screens.push(s);
  }
  if (screens.length === 0) {
    warn('keine Bildschirmfotos unter assets/screens/ – nehme die Pflichtbilder an (ohne Maße und Prüfsumme)');
    for (const [device, scene] of [['android', 'chats'], ['android', 'chat'], ['desktop', 'chat']]) {
      for (const theme of ['light', 'dark']) {
        screens.push({ file: `${device}-${scene}-${theme}-de.webp`, device, scene, theme, lang: 'de', assumed: true });
      }
    }
  }
  return screens;
}

/** Bild je Theme für Gerät+Szene in der Sprache der Seite (en → -en, sonst -de). */
function variants(screens, device, scene, lang) {
  const out = {};
  for (const theme of ['light', 'dark']) {
    const order = lang === 'en' ? ['en', 'de'] : ['de'];
    for (const l of order) {
      const hit = screens.find((s) => s.device === device && s.scene === scene && s.theme === theme && s.lang === l);
      if (hit) {
        out[theme] = hit;
        break;
      }
    }
  }
  return out.light || out.dark ? out : null;
}

function altFor(v, device, scene, lang) {
  const entry = v.light || v.dark;
  const fromJson = lang === 'en' ? entry.alt_en || v.dark?.alt_en : entry.alt_de || v.dark?.alt_de;
  return fromJson || DEFAULT_ALT[`${device}-${scene}`]?.[lang] || (lang === 'en' ? 'Screenshot of MeshUp' : 'Bildschirmfoto von MeshUp');
}

function src(prefix, s) {
  return `${prefix}assets/screens/${s.file}${s.hash ? `?v=${s.hash}` : ''}`;
}

function dims(s) {
  return s.width && s.height ? ` width="${s.width}" height="${s.height}"` : '';
}

function pictureHtml(v, alt, prefix, { eager = false, priority = false } = {}, indent = '') {
  const base = v.light || v.dark;
  const load = eager ? (priority ? ' fetchpriority="high"' : '') : ' loading="lazy"';
  const img = `<img src="${src(prefix, base)}" alt="${esc(alt)}"${dims(base)} decoding="async"${load}>`;
  if (v.light && v.dark) {
    return [
      `${indent}<picture>`,
      `${indent}  <source media="(prefers-color-scheme: dark)" srcset="${src(prefix, v.dark)}" data-scheme="dark"${dims(v.dark)}>`,
      `${indent}  ${img}`,
      `${indent}</picture>`,
    ].join('\n');
  }
  return `${indent}${img}`;
}

function deviceHtml(device, v, alt, prefix, opts = {}, indent = '') {
  if (device === 'desktop') {
    return [
      `${indent}<figure class="device device--desktop${opts.cls ? ` ${opts.cls}` : ''}">`,
      `${indent}  <div class="window-bar" aria-hidden="true"><img src="${prefix}favicon.svg" alt="" width="18" height="18"><span>MeshUp</span><span class="window-controls"><span></span><span></span><span></span></span></div>`,
      pictureHtml(v, alt, prefix, opts, `${indent}  `),
      `${indent}</figure>`,
    ].join('\n');
  }
  return [
    `${indent}<figure class="device device--phone${opts.cls ? ` ${opts.cls}` : ''}">`,
    pictureHtml(v, alt, prefix, opts, `${indent}  `),
    `${indent}</figure>`,
  ].join('\n');
}

function galleryHtml(items, lang, prefix) {
  if (items.length === 0) return '';
  const t = GALLERY_TEXT[lang];
  const lis = items.map(({ device, scene, v, text }) => {
    const [title, caption] = text[lang];
    return [
      `        <li${device === 'desktop' ? ' class="wide"' : ''}>`,
      `          <figure>`,
      deviceHtml(device, v, altFor(v, device, scene, lang), prefix, {}, '            '),
      `            <figcaption><strong>${esc(title)}</strong>${esc(caption)}</figcaption>`,
      `          </figure>`,
      `        </li>`,
    ].join('\n');
  });
  return [
    `<section class="section" id="${t.id}" aria-labelledby="${t.id}-title">`,
    `  <div class="container">`,
    `    <div class="section-head">`,
    `      <span class="eyebrow">${esc(t.eyebrow)}</span>`,
    `      <h2 id="${t.id}-title">${esc(t.title)}</h2>`,
    `      <p class="lead">${esc(t.lead)}</p>`,
    `    </div>`,
    `    <section class="gallery-scroll" aria-label="${esc(t.region)}" tabindex="0">`,
    `      <ul class="gallery">`,
    ...lis,
    `      </ul>`,
    `    </section>`,
    `  </div>`,
    `</section>`,
  ].join('\n');
}

function replaceSlot(html, name, content, page) {
  const re = new RegExp(`(<!-- screen:${name} -->)[\\s\\S]*?(<!-- /screen:${name} -->)`);
  if (!re.test(html)) {
    warn(`${page}: Platzhalter screen:${name} fehlt`);
    return html;
  }
  return html.replace(re, (_, a, b) => `${a}\n${content ? `${content}\n` : ''}${b}`);
}

/** ?v=<Prüfsumme> an site.css, site.js und bridge.js (relativ oder absolut referenziert). */
function stampAssets(html) {
  const css = hashFile(join(ROOT, 'assets/css/site.css'));
  const js = hashFile(join(ROOT, 'assets/js/site.js'));
  let out = html
    .replace(/((?:href)="[^"]*?assets\/css\/site\.css)(?:\?v=[0-9a-f]+)?"/g, `$1?v=${css}"`)
    .replace(/((?:src)="[^"]*?assets\/js\/site\.js)(?:\?v=[0-9a-f]+)?"/g, `$1?v=${js}"`);
  if (existsSync(join(ROOT, 'assets/js/bridge.js'))) {
    const bridge = hashFile(join(ROOT, 'assets/js/bridge.js'));
    out = out.replace(/((?:src)="[^"]*?assets\/js\/bridge\.js)(?:\?v=[0-9a-f]+)?"/g, `$1?v=${bridge}"`);
  }
  return out;
}

function buildPage(page, screens) {
  const path = join(ROOT, page.file);
  if (!existsSync(path)) {
    warn(`${page.file} fehlt – übergangen`);
    return null;
  }
  let html = readFileSync(path, 'utf8');
  const used = new Set();
  const report = [];
  for (const slot of SLOTS) {
    let content = '';
    for (const scene of slot.scenes) {
      const key = `${slot.device}-${scene}`;
      if (used.has(key)) continue;
      const v = variants(screens, slot.device, scene, page.lang);
      if (!v) continue;
      used.add(key);
      content = deviceHtml(slot.device, v, altFor(v, slot.device, scene, page.lang), page.prefix, slot);
      report.push(`${slot.name}=${key}(${[v.light && v.light.lang + '/hell', v.dark && v.dark.lang + '/dunkel'].filter(Boolean).join(', ')})`);
      break;
    }
    if (!content) report.push(`${slot.name}=–`);
    html = replaceSlot(html, slot.name, content, page.file);
  }
  const items = [];
  for (const [device, scene, text] of GALLERY) {
    const key = `${device}-${scene}`;
    if (used.has(key)) continue;
    const v = variants(screens, device, scene, page.lang);
    if (v) items.push({ device, scene, v, text });
  }
  // Galerie für übrige Szenen nur, wenn die Seite einen Platz dafür hat (die Startseite zeigt alle in Abschnitten).
  if (html.includes('<!-- screen:gallery -->')) {
    report.push(`Galerie=${items.length ? items.map((i) => `${i.device}-${i.scene}`).join(',') : '–'}`);
    html = replaceSlot(html, 'gallery', galleryHtml(items, page.lang, page.prefix), page.file);
  } else {
    if (items.length) report.push(`ungenutzt=${items.map((i) => `${i.device}-${i.scene}`).join(',')}`);
    items.length = 0;
  }

  // Bildschirmfotos im JSON-LD: die verwendeten, je Szene das helle (sonst das dunkle).
  const shots = [];
  for (const key of used) {
    const [device, scene] = key.split('-');
    const v = variants(screens, device, scene, page.lang);
    const s = v && (v.light || v.dark);
    if (s) shots.push(`${SITE_URL}/assets/screens/${s.file}`);
  }
  for (const i of items) shots.push(`${SITE_URL}/assets/screens/${(i.v.light || i.v.dark).file}`);
  html = html.replace(/("screenshot":\s*)\[[^\]]*\]/, (_, a) => `${a}${JSON.stringify(shots)}`);

  html = setFaqJsonLd(html, page.file);
  return { path, html: finish(html), report };
}

function decodeEntities(s) {
  return s
    .replace(/&nbsp;/g, '\u00a0')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&amp;/g, '&');
}

function plain(html) {
  return decodeEntities(html.replace(/<\/p>\s*<p>/g, ' ').replace(/<[^>]+>/g, '')).replace(/\s+/g, ' ').trim();
}

/** FAQPage-JSON-LD aus den <details> im Abschnitt id="faq" – so stimmt es immer mit der Seite überein. */
function setFaqJsonLd(html, label) {
  const section = /<section[^>]*\sid="faq"[\s\S]*?<\/section>/.exec(html);
  if (!section) return html;
  const entities = [];
  for (const m of section[0].matchAll(/<details>\s*<summary>([\s\S]*?)<\/summary>\s*<div>([\s\S]*?)<\/div>\s*<\/details>/g)) {
    entities.push({ '@type': 'Question', name: plain(m[1]), acceptedAnswer: { '@type': 'Answer', text: plain(m[2]) } });
  }
  if (!entities.length) {
    warn(`${label}: keine FAQ-Einträge gefunden`);
    return html;
  }
  const json = JSON.stringify({ '@context': 'https://schema.org', '@type': 'FAQPage', mainEntity: entities }, null, 2).replace(/<\//g, '<\\/');
  const re = /(<script type="application\/ld\+json" id="ld-faq">)[\s\S]*?(<\/script>)/;
  if (!re.test(html)) {
    warn(`${label}: <script id="ld-faq"> fehlt`);
    return html;
  }
  return html.replace(re, (_, a, b) => `${a}\n${json}\n${b}`);
}

/** Inline-Skript fürs Design setzen (Inhalt muss genau zum CSP-Hash in server.js passen). */
function setThemeInit(html) {
  return html.replace(/(<script id="theme-init">)[\s\S]*?(<\/script>)/g, (_, a, b) => `${a}${THEME_INIT}${b}`);
}

function finish(html) {
  return stampAssets(setThemeInit(html));
}

function main() {
  const screens = loadScreens();
  let stale = 0;
  const write = (path, html, label) => {
    const old = readFileSync(path, 'utf8');
    if (old === html) return;
    stale++;
    if (CHECK) log(`veraltet: ${label}`);
    else {
      writeFileSync(path, html);
      log(`aktualisiert: ${label}`);
    }
  };
  for (const page of PAGES) {
    const r = buildPage(page, screens);
    if (!r) continue;
    log(`${page.file}: ${r.report.join(' · ')}`);
    write(r.path, r.html, page.file);
  }
  for (const file of OTHER_PAGES) {
    const path = join(ROOT, file);
    if (!existsSync(path)) continue;
    write(path, finish(readFileSync(path, 'utf8')), file);
  }
  if (CHECK && stale) {
    console.error(`${stale} Seite(n) veraltet – node site/tools/build.mjs ausführen`);
    process.exit(1);
  }
  if (!stale) log('alles aktuell');
}

main();
