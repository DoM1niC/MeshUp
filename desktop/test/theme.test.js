'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const css = fs.readFileSync(path.join(__dirname, '..', 'src', 'renderer', 'style.css'), 'utf8');

/** Deklarationen eines Blocks als Map – der Block beginnt mit `head {` und endet an der ersten schließenden Klammer. */
function block(head) {
  const at = css.indexOf(`${head} {`);
  assert.ok(at >= 0, `Block ${head} fehlt`);
  const body = css.slice(at + head.length + 2, css.indexOf('}', at));
  return new Map(
    body
      .split(';')
      .map((d) => d.replace(/\/\*[\s\S]*?\*\//g, '').trim())
      .filter(Boolean)
      .map((d) => {
        const i = d.indexOf(':');
        return [d.slice(0, i).trim(), d.slice(i + 1).trim()];
      }),
  );
}

test('Dunkles Design: „System“ (Medienabfrage) und „Dunkel“ (fest) haben dieselben Werte', () => {
  const system = block('  :root:not([data-theme="light"])');
  const fixed = block(':root[data-theme="dark"]');
  assert.ok(system.size > 30, `nur ${system.size} Werte`);
  assert.deepEqual([...fixed], [...system]);
});

test('Jede dunkle Farbe gibt es auch hell', () => {
  const light = block(':root');
  for (const name of block(':root[data-theme="dark"]').keys()) assert.ok(light.has(name) || name === '--shimmer', `${name} fehlt im hellen Design`);
});

test('Farben wie die App (Theme.kt): Flächen, Blasen und Akzent', () => {
  const light = block(':root');
  const dark = block(':root[data-theme="dark"]');
  assert.equal(light.get('--accent'), '#0078d4');
  assert.equal(dark.get('--accent'), '#4da6ff');
  assert.equal(dark.get('--panel'), '#0b141a', 'surface');
  assert.equal(dark.get('--bubble-in'), '#23282b');
  assert.equal(dark.get('--input'), '#1f2629', 'inputBar');
  assert.equal(dark.get('--fab'), '#f0f2f5', 'dunkel: Senden-Knopf fast weiß');
  assert.equal(light.get('--bubble-out'), '#d9ebff');
});
