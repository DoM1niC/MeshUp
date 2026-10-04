#!/usr/bin/env node
// Prüft die Seiten: lokale Links und Anker, doppelte IDs, Alt-Texte, lang/hreflang, Platzhalter.
//
//   node site/tools/check.mjs                 # Fehler → Exit 1; Platzhalter nur als Hinweis
//   node site/tools/check.mjs --no-todo       # zusätzlich Fehler, solange Platzhalter (data-todo) da sind
//   node site/tools/check.mjs --external      # auch externe Links abrufen (HEAD, sonst GET)
//   node site/tools/check.mjs --root <ordner> # anderer Seitenordner
//   node site/tools/check.mjs --allow-missing-screens  # fehlende assets/screens/* nur melden

import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const args = process.argv.slice(2);
const rootArg = args.indexOf('--root');
const ROOT = rootArg >= 0 ? resolve(args[rootArg + 1]) : resolve(dirname(fileURLToPath(import.meta.url)), '..');
const NO_TODO = args.includes('--no-todo');
const EXTERNAL = args.includes('--external');
const ALLOW_MISSING_SCREENS = args.includes('--allow-missing-screens');
const SKIP_DIRS = new Set(['tools', 'test', 'deploy', 'node_modules']);
const SITE = 'https://meshup.3xd.eu';

const errors = [];
const notes = [];
const external = new Map(); // url → [seiten]

function htmlFiles(dir) {
  const out = [];
  for (const name of readdirSync(dir)) {
    if (name.startsWith('.')) continue;
    const p = join(dir, name);
    if (statSync(p).isDirectory()) {
      if (dir === ROOT && SKIP_DIRS.has(name)) continue;
      out.push(...htmlFiles(p));
    } else if (name.endsWith('.html')) out.push(p);
  }
  return out;
}

function stripComments(html) {
  return html.replace(/<!--[\s\S]*?-->/g, '');
}

function ids(html) {
  return [...stripComments(html).matchAll(/\sid="([^"]+)"/g)].map((m) => m[1]);
}

/** Datei zu einer lokalen Referenz; Verzeichnisse → index.html. */
function targetFile(page, ref) {
  const clean = ref.replace(/[?#].*$/, '');
  let p;
  if (clean.startsWith('/')) p = join(ROOT, clean);
  else if (clean === '') p = page;
  else p = resolve(dirname(page), clean);
  if (clean.endsWith('/') || (existsSync(p) && statSync(p).isDirectory())) p = join(p, 'index.html');
  return p;
}

const pages = htmlFiles(ROOT);
const idCache = new Map();
const idsOf = (file) => {
  if (!idCache.has(file)) idCache.set(file, existsSync(file) ? new Set(ids(readFileSync(file, 'utf8'))) : new Set());
  return idCache.get(file);
};

let todoTotal = 0;
for (const page of pages) {
  const rel = relative(ROOT, page);
  const raw = readFileSync(page, 'utf8');
  const html = stripComments(raw);

  // lang
  const lang = /<html[^>]*\slang="([^"]+)"/.exec(html);
  if (!lang) errors.push(`${rel}: <html> ohne lang`);

  // doppelte IDs
  const seen = new Set();
  for (const id of ids(html)) {
    if (seen.has(id)) errors.push(`${rel}: doppelte id="${id}"`);
    seen.add(id);
  }

  // Bilder mit alt
  for (const m of html.matchAll(/<img\b[^>]*>/g)) {
    if (!/\salt="/.test(m[0])) errors.push(`${rel}: <img> ohne alt: ${m[0].slice(0, 80)}`);
  }

  // Links und Quellen
  const refs = [];
  for (const m of html.matchAll(/\s(href|src)="([^"]*)"/g)) refs.push(m[2]);
  for (const m of html.matchAll(/\ssrcset="([^"]*)"/g)) {
    for (const part of m[1].split(',')) refs.push(part.trim().split(/\s+/)[0]);
  }
  for (const ref of refs) {
    if (!ref) {
      errors.push(`${rel}: leerer Link`);
      continue;
    }
    if (/^(https?:)?\/\//.test(ref)) {
      if (ref.startsWith(SITE)) continue; // kanonische Adressen dieser Seite
      if (!external.has(ref)) external.set(ref, []);
      external.get(ref).push(rel);
      continue;
    }
    if (/^(mailto:|tel:|data:|javascript:)/.test(ref)) {
      if (ref.startsWith('javascript:')) errors.push(`${rel}: javascript:-Link`);
      continue;
    }
    const file = targetFile(page, ref);
    const inRoot = file === ROOT || file.startsWith(ROOT + sep);
    if (!inRoot) {
      errors.push(`${rel}: Link verlässt die Seite: ${ref}`);
      continue;
    }
    if (!existsSync(file)) {
      const msg = `${rel}: fehlt: ${ref}`;
      if (ALLOW_MISSING_SCREENS && ref.includes('assets/screens/')) notes.push(msg);
      // Die Web-Version (site/web/) baut ein eigener Schritt; bis dahin sind ihre Knöpfe ausgeblendet.
      else if (/^(\/|(\.\.\/)*)web\//.test(ref) && !existsSync(join(ROOT, 'web'))) notes.push(`${msg} (Web-Version noch nicht da)`);
      else errors.push(msg);
      continue;
    }
    const hash = ref.includes('#') ? ref.slice(ref.indexOf('#') + 1) : '';
    if (hash && file.endsWith('.html') && !idsOf(file).has(decodeURIComponent(hash))) {
      errors.push(`${rel}: Anker fehlt: ${ref}`);
    }
  }

  // og:image/twitter:image auf dieser Domain müssen als Datei vorliegen
  for (const m of html.matchAll(/<meta (?:property|name)="(?:og:image|twitter:image)" content="([^"]+)">/g)) {
    if (m[1].startsWith(SITE) && !existsSync(join(ROOT, m[1].slice(SITE.length)))) errors.push(`${rel}: Vorschaubild fehlt: ${m[1]}`);
  }

  // hreflang-Gegenstücke vorhanden?
  for (const m of html.matchAll(/<link rel="alternate" hreflang="([^"]+)" href="([^"]+)">/g)) {
    const url = m[2];
    if (!url.startsWith(SITE)) continue;
    let p = url.slice(SITE.length) || '/';
    if (p.endsWith('/')) p += 'index.html';
    if (!existsSync(join(ROOT, p))) errors.push(`${rel}: hreflang ${m[1]} zeigt auf fehlende Seite ${url}`);
  }

  // Platzhalter (auch in Kommentaren egal – gezählt wird data-todo im Markup)
  const todos = (html.match(/\sdata-todo\b/g) || []).length;
  if (todos) {
    todoTotal += todos;
    notes.push(`${rel}: ${todos} Platzhalter (data-todo) noch auszufüllen`);
  }
}

// sitemap.xml
const sitemap = join(ROOT, 'sitemap.xml');
if (existsSync(sitemap)) {
  for (const m of readFileSync(sitemap, 'utf8').matchAll(/<loc>([^<]+)<\/loc>/g)) {
    let p = m[1].replace(SITE, '') || '/';
    if (p.endsWith('/')) p += 'index.html';
    if (!existsSync(join(ROOT, p))) errors.push(`sitemap.xml: ${m[1]} hat keine Seite`);
  }
}

if (EXTERNAL) {
  for (const [url, from] of external) {
    let status = 0;
    let note = '';
    for (const method of ['HEAD', 'GET']) {
      try {
        const res = await fetch(url, { method, redirect: 'follow', signal: AbortSignal.timeout(20_000) });
        status = res.status;
        if (method === 'GET') await res.body?.cancel();
        if (status < 400) break;
      } catch (e) {
        note = e.message;
      }
    }
    const line = `${status || 'Fehler'} ${url}${note ? ` (${note})` : ''}`;
    if (status >= 200 && status < 400) console.log(`ok   ${line}`);
    else errors.push(`extern nicht erreichbar: ${line} – in ${[...new Set(from)].join(', ')}`);
  }
}

console.log(`${pages.length} Seiten geprüft, ${external.size} externe Links${EXTERNAL ? ' abgerufen' : ''}.`);
for (const n of notes) console.log(`Hinweis: ${n}`);
if (NO_TODO && todoTotal) errors.push(`${todoTotal} Platzhalter in Impressum/Datenschutz – erst ausfüllen`);
for (const e of errors) console.error(`Fehler: ${e}`);
process.exit(errors.length ? 1 : 0);
