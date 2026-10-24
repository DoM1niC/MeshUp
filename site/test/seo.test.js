'use strict';
// SEO- und Meta-Prüfung der Seiten: node --test site/test/
// Je Seite: lang, genau eine h1, Titel/Beschreibung (Länge), canonical, hreflang, OpenGraph, Twitter,
// JSON-LD (Syntax und Pflichtfelder), Bilder (vorhanden, Maße, Größe), Kopf ohne blockierende Skripte,
// Inline-Skript passt zum CSP-Hash. Dazu Manifest, Symbole, robots.txt und sitemap.xml.
// Bildschirmfotos unter assets/screens/ liefert ein eigener Schritt: fehlen sie, wird das gemeldet,
// aber nicht als Fehler gewertet.

const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { CSP } = require('../server.js');

const ROOT = path.resolve(__dirname, '..');
const SITE = 'https://meshup.3xd.eu';

const PAGES = {
  'index.html': { lang: 'de', url: `${SITE}/`, indexable: true },
  'en/index.html': { lang: 'en', url: `${SITE}/en/`, indexable: true },
  'impressum.html': { lang: 'de', url: `${SITE}/impressum.html` },
  'datenschutz.html': { lang: 'de', url: `${SITE}/datenschutz.html` },
  'en/imprint.html': { lang: 'en', url: `${SITE}/en/imprint.html` },
  'en/privacy.html': { lang: 'en', url: `${SITE}/en/privacy.html` },
  '404.html': { lang: 'de', notFound: true },
};

const read = (rel) => fs.readFileSync(path.join(ROOT, rel), 'utf8');
const stripComments = (html) => html.replace(/<!--[\s\S]*?-->/g, '');
const decode = (s) =>
  s.replace(/&nbsp;/g, ' ').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&amp;/g, '&');

function meta(html, attr, name) {
  const re = new RegExp(`<meta ${attr}="${name.replace(/[:]/g, '\\:')}" content="([^"]*)"`, 'g');
  return [...html.matchAll(re)].map((m) => decode(m[1]));
}

/** Breite/Höhe aus PNG-, WebP- oder ICO-Kopf. */
function imageSize(file) {
  const b = fs.readFileSync(file);
  if (b.readUInt32BE(0) === 0x89504e47) return { width: b.readUInt32BE(16), height: b.readUInt32BE(20) };
  if (b.toString('ascii', 0, 4) === 'RIFF' && b.toString('ascii', 8, 12) === 'WEBP') {
    const chunk = b.toString('ascii', 12, 16);
    if (chunk === 'VP8X') return { width: 1 + b.readUIntLE(24, 3), height: 1 + b.readUIntLE(27, 3) };
    if (chunk === 'VP8 ') return { width: b.readUInt16LE(26) & 0x3fff, height: b.readUInt16LE(28) & 0x3fff };
    if (chunk === 'VP8L') {
      return { width: 1 + (((b[22] & 0x3f) << 8) | b[21]), height: 1 + (((b[24] & 0x0f) << 10) | (b[23] << 2) | ((b[22] & 0xc0) >> 6)) };
    }
  }
  if (b.readUInt16LE(0) === 0 && b.readUInt16LE(2) === 1) {
    const sizes = [];
    for (let i = 0; i < b.readUInt16LE(4); i++) sizes.push(b[6 + i * 16] || 256);
    return { width: Math.max(...sizes), height: Math.max(...sizes), sizes };
  }
  return null;
}

function localFile(url) {
  return path.join(ROOT, decodeURIComponent(url.slice(SITE.length)));
}

const report = [];

for (const [rel, cfg] of Object.entries(PAGES)) {
  test(`Meta-Daten: ${rel}`, (t) => {
    const raw = read(rel);
    const html = stripComments(raw);
    const head = html.slice(0, html.indexOf('</head>'));

    assert.match(html, new RegExp(`<html lang="${cfg.lang}"`), 'lang');
    assert.equal((html.match(/<h1[\s>]/g) || []).length, 1, 'genau eine <h1>');

    const title = decode((/<title>([^<]*)<\/title>/.exec(head) || [])[1] || '');
    assert.ok(title, 'Titel fehlt');
    const desc = meta(head, 'name', 'description')[0];
    report.push(`${rel}: Titel ${title.length} Zeichen${desc ? `, Beschreibung ${desc.length} Zeichen` : ''}`);
    if (!cfg.notFound) assert.ok(desc, 'Beschreibung fehlt');

    // Kopf: nur ein Stylesheet, Skripte nur mit src und defer/async (keine Inline-Skripte, die CSP erlaubt keine)
    assert.equal((head.match(/<link rel="stylesheet"/g) || []).length, 1, 'genau ein Stylesheet');
    for (const m of head.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script>/g)) {
      const attrs = m[1];
      if (/type="application\/ld\+json"/.test(attrs)) continue;
      assert.match(attrs, /\b(defer|async)\b/, `blockierendes Skript: <script${attrs}>`);
      assert.match(attrs, /\bsrc="/, 'Inline-Skript (CSP)');
    }
    assert.match(CSP, /script-src 'self';/, 'CSP: Skripte nur von hier, ohne Hash');
    // Hell/Dunkel folgt allein dem System: kein Schalter, nichts im Browser gespeichert
    assert.doesNotMatch(html, /id="theme-toggle"|data-theme|<script id="theme-init"/, 'kein eigener Design-Schalter');
    assert.match(head, /<meta name="color-scheme" content="light dark">/, 'color-scheme light dark');

    if (cfg.notFound) {
      assert.match(head, /<meta name="robots" content="noindex/);
      return;
    }

    const canonical = (/<link rel="canonical" href="([^"]+)">/.exec(head) || [])[1];
    assert.equal(canonical, cfg.url, 'canonical');
    const alternates = Object.fromEntries([...head.matchAll(/<link rel="alternate" hreflang="([^"]+)" href="([^"]+)">/g)].map((m) => [m[1], m[2]]));
    assert.ok(alternates.de && alternates.en, 'hreflang de/en');
    for (const href of Object.values(alternates)) assert.ok(href.startsWith(`${SITE}/`), `hreflang absolut: ${href}`);

    if (!cfg.indexable) {
      assert.match(head, /<meta name="robots" content="noindex, follow">/, 'Rechtstexte: noindex');
      return;
    }

    assert.ok(title.length >= 50 && title.length <= 60, `Titel ${title.length} Zeichen (50–60)`);
    assert.ok(desc.length >= 140 && desc.length <= 160, `Beschreibung ${desc.length} Zeichen (140–160)`);
    assert.equal(alternates['x-default'], `${SITE}/`, 'hreflang x-default');

    // OpenGraph
    const og = (k) => meta(head, 'property', `og:${k}`);
    assert.deepEqual(og('type'), ['website']);
    assert.deepEqual(og('site_name'), ['MeshUp']);
    assert.ok(og('title')[0] && og('description')[0], 'og:title/og:description');
    assert.deepEqual(og('url'), [cfg.url]);
    assert.deepEqual(og('locale'), [cfg.lang === 'de' ? 'de_DE' : 'en_US']);
    assert.deepEqual(og('locale:alternate'), [cfg.lang === 'de' ? 'en_US' : 'de_DE']);
    const image = og('image')[0];
    assert.ok(image && image.startsWith(`${SITE}/`), `og:image absolut: ${image}`);
    assert.ok(image.includes(`-${cfg.lang}.`), 'eigenes og:image je Sprache');
    assert.deepEqual(og('image:type'), ['image/png']);
    assert.deepEqual(og('image:width'), ['1200']);
    assert.deepEqual(og('image:height'), ['630']);
    assert.ok(og('image:alt')[0], 'og:image:alt');
    const ogFile = localFile(image);
    assert.ok(fs.existsSync(ogFile), `og:image fehlt: ${ogFile}`);
    const ogSize = imageSize(ogFile);
    assert.deepEqual([ogSize.width, ogSize.height], [1200, 630], 'og:image 1200×630');
    const kb = fs.statSync(ogFile).size / 1024;
    assert.ok(kb <= 300, `og:image ${kb.toFixed(0)} KB (≤ 300)`);
    report.push(`${rel}: og:image ${path.basename(ogFile)} ${ogSize.width}×${ogSize.height}, ${kb.toFixed(0)} KB`);

    // Twitter
    assert.deepEqual(meta(head, 'name', 'twitter:card'), ['summary_large_image']);
    assert.equal(meta(head, 'name', 'twitter:image')[0], image);
    assert.ok(meta(head, 'name', 'twitter:image:alt')[0], 'twitter:image:alt');

    // theme-color hell/dunkel, Manifest und Symbole
    assert.match(head, /<meta name="theme-color" content="#[0-9a-f]{6}" media="\(prefers-color-scheme: light\)">/);
    assert.match(head, /<meta name="theme-color" content="#[0-9a-f]{6}" media="\(prefers-color-scheme: dark\)">/);
    assert.match(head, /<link rel="manifest" href="(\.\.\/)?manifest\.webmanifest">/);
    assert.match(head, /<link rel="icon" href="(\.\.\/)?favicon\.ico" sizes="32x32">/);
    assert.match(head, /<link rel="icon" href="(\.\.\/)?favicon\.svg" type="image\/svg\+xml">/);
    assert.match(head, /<link rel="apple-touch-icon" href="(\.\.\/)?apple-touch-icon\.png">/);

    // JSON-LD
    const blocks = [...raw.matchAll(/<script type="application\/ld\+json"[^>]*>([\s\S]*?)<\/script>/g)].map((m) => JSON.parse(m[1]));
    const nodes = blocks.flatMap((b) => (b['@graph'] ? b['@graph'] : [b]));
    const byType = (type) => nodes.find((n) => [].concat(n['@type']).includes(type));
    const app = byType('SoftwareApplication');
    assert.ok(app, 'SoftwareApplication');
    for (const k of ['name', 'operatingSystem', 'applicationCategory', 'offers', 'downloadUrl', 'softwareVersion', 'url', 'screenshot']) {
      assert.ok(app[k] !== undefined, `SoftwareApplication.${k}`);
    }
    assert.equal(app.applicationCategory, 'CommunicationApplication');
    assert.equal(app.offers.price, '0');
    assert.equal(app.softwareVersion, 'Nightly');
    assert.ok(app.screenshot.length >= 1, 'Bildschirmfotos im JSON-LD');
    for (const u of app.screenshot) assert.ok(u.startsWith(`${SITE}/assets/screens/`), u);
    assert.ok(byType('WebSite'), 'WebSite');
    assert.ok(byType('Organization'), 'Organization');
    const source = byType('SoftwareSourceCode');
    assert.equal(source && source.codeRepository, 'https://git.3dns.eu/dom1nic/meshup');
    const faq = byType('FAQPage');
    assert.ok(faq, 'FAQPage');
    const details = (/<section[^>]*\sid="faq"[\s\S]*?<\/section>/.exec(html) || [''])[0].match(/<details>/g) || [];
    assert.equal(faq.mainEntity.length, details.length, 'FAQPage = sichtbare Fragen');
    for (const q of faq.mainEntity) assert.ok(q.name && q.acceptedAnswer && q.acceptedAnswer.text.length > 20, 'Frage/Antwort');
    report.push(`${rel}: JSON-LD ${nodes.length} Knoten, ${faq.mainEntity.length} FAQ-Einträge, ${app.screenshot.length} Bildschirmfotos`);

    // Bilder
    const imgs = [...html.matchAll(/<img\b([^>]*)>/g)].map((m) => m[1]);
    const prio = imgs.filter((a) => /fetchpriority="high"/.test(a));
    assert.equal(prio.length, 1, 'genau ein Bild mit fetchpriority="high" (Hero)');
    assert.doesNotMatch(prio[0], /loading="lazy"/, 'Hero-Bild nicht lazy');
    const missing = [];
    for (const a of imgs) {
      assert.match(a, /\salt="/, 'alt fehlt');
      const src = (/\ssrc="([^"]+)"/.exec(a) || [])[1];
      const file = path.resolve(path.dirname(path.join(ROOT, rel)), src.replace(/\?.*$/, ''));
      const isShot = src.includes('assets/screens/');
      if (!fs.existsSync(file)) {
        if (isShot) missing.push(path.basename(file));
        else assert.fail(`Bild fehlt: ${src}`);
        continue;
      }
      const w = (/\swidth="(\d+)"/.exec(a) || [])[1];
      const h = (/\sheight="(\d+)"/.exec(a) || [])[1];
      assert.ok(w && h, `width/height fehlen: ${src}`);
      if (!src.endsWith('.svg')) {
        const size = imageSize(file);
        assert.deepEqual([Number(w), Number(h)], [size.width, size.height], `Maße stimmen nicht: ${src}`);
      }
    }
    // Nur die beiden Hero-Handys laden sofort, alle anderen Bildschirmfotos lazy.
    const shotImgs = imgs.filter((a) => a.includes('assets/screens/'));
    const lazyShots = shotImgs.filter((a) => /loading="lazy"/.test(a)).length;
    assert.ok(shotImgs.length - lazyShots <= 2, `${shotImgs.length - lazyShots} Bildschirmfotos ohne loading="lazy" (höchstens die 2 im Hero)`);
    report.push(`${rel}: ${imgs.length} Bilder, davon ${lazyShots} Bildschirmfotos lazy${missing.length ? `; noch nicht geliefert: ${missing.join(', ')}` : ''}`);
    if (missing.length) t.diagnostic(`Bildschirmfotos fehlen noch (eigener Schritt): ${missing.join(', ')}`);
  });
}

test('Manifest und Symbole', () => {
  const manifest = JSON.parse(read('manifest.webmanifest'));
  assert.equal(manifest.name, 'MeshUp');
  const want = { '192x192': false, '512x512': false, maskable: false };
  for (const icon of manifest.icons) {
    const file = path.join(ROOT, icon.src);
    assert.ok(fs.existsSync(file), icon.src);
    const size = imageSize(file);
    assert.equal(`${size.width}x${size.height}`, icon.sizes, icon.src);
    want[icon.sizes] = true;
    if (icon.purpose === 'maskable') want.maskable = true;
  }
  assert.deepEqual(want, { '192x192': true, '512x512': true, maskable: true });
  const apple = imageSize(path.join(ROOT, 'apple-touch-icon.png'));
  assert.deepEqual([apple.width, apple.height], [180, 180]);
  const ico = imageSize(path.join(ROOT, 'favicon.ico'));
  assert.ok(ico.sizes.includes(16) && ico.sizes.includes(32), 'favicon.ico mit 16 und 32 px');
  assert.match(read('favicon.svg'), /^<svg[^>]+viewBox=/);
});

test('robots.txt und sitemap.xml', () => {
  assert.match(read('robots.txt'), /^Sitemap: https:\/\/meshup\.3xd\.eu\/sitemap\.xml$/m);
  const sitemap = read('sitemap.xml');
  const locs = [...sitemap.matchAll(/<loc>([^<]+)<\/loc>/g)].map((m) => m[1]);
  assert.deepEqual(locs, [`${SITE}/`, `${SITE}/en/`]);
  assert.equal((sitemap.match(/hreflang="x-default"/g) || []).length, 2);
  assert.doesNotMatch(sitemap, /\/web\//, '/web/ noch nicht in der Sitemap');
});

test('Ergebnis', (t) => {
  for (const line of report) t.diagnostic(line);
});
