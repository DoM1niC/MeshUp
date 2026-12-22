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
  assert.equal(light.get('--text-2'), '#54656f', 'onSurfaceVariant');
  assert.equal(light.get('--field'), '#f0f2f5', 'surfaceVariant');
  assert.equal(dark.get('--panel'), '#0b141a', 'surface');
  assert.equal(dark.get('--fab'), '#f0f2f5', 'dunkel: Knopf „Neuer Chat“ fast weiß');
});

// Chat im Stil der App (M3 Expressive, lightChatColors/darkChatColors mit dem 3DNS-Blau, lerp in Oklab gerechnet): Grund mit
// einem Hauch Akzent, eingehende Blasen tonal, eigene im Akzent-Container, Eingabefeld und Datum wie die eingehende Blase.
test('Chatfarben wie die App (M3 Expressive)', () => {
  const light = block(':root');
  const dark = block(':root[data-theme="dark"]');
  const expect = {
    light: { '--wallpaper': '#f6faff', '--bubble-in': '#e7edf3', '--bubble-out': '#d3e4ff', '--quote-in': '#f5f8fa', '--quote-out': '#e9f2ff', '--system': '#e1f0ff', '--system-text': '#003966' },
    dark: { '--wallpaper': '#0d161f', '--bubble-in': '#202932', '--bubble-out': '#123b61', '--quote-in': '#12181f', '--quote-out': '#08253f', '--system': '#0f2942', '--system-text': '#b3d9ff' },
  };
  for (const [name, value] of Object.entries(expect.light)) assert.equal(light.get(name), value, `hell ${name}`);
  for (const [name, value] of Object.entries(expect.dark)) assert.equal(dark.get(name), value, `dunkel ${name}`);
  for (const theme of [light, dark]) {
    assert.equal(theme.get('--input'), theme.get('--bubble-in'), 'inputBar = bubbleIn');
    assert.equal(theme.get('--chip'), theme.get('--bubble-in'), 'dateChip = bubbleIn');
  }
});
