'use strict';

/**
 * CSS ohne verschluckte Klammern: Fehlt nach einer Regel das „}“, liest der Browser alles danach als verschachtelte Regeln
 * (CSS Nesting) – so griffen im November 2026 alle Stile der Communitys nicht mehr (style.css nach dem Zusammenführen
 * von Listen und Communitys). Geprüft wird: Klammern ausgeglichen, und eine Regel öffnet sich nie innerhalb einer
 * gewöhnlichen Regel (Verschachtelung nutzen wir nicht), nur innerhalb von @-Regeln wie @media, @supports oder @keyframes.
 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');

const FILES = ['src/renderer/style.css', 'src/renderer/stickers.css', 'src/web/web.css'].map((f) => path.join(__dirname, '..', f));

/** Fehler in css (Zeilennummern 1-basiert); leer = sauber. */
function cssProblems(css) {
  const problems = [];
  const stack = []; // je offener Block: { at: Boolean, line }
  let line = 1;
  let start = 0; // Anfang des aktuellen Selektors bzw. der @-Regel
  for (let i = 0; i < css.length; i++) {
    const ch = css[i];
    if (ch === '\n') line++;
    if (ch === '/' && css[i + 1] === '*') {
      const end = css.indexOf('*/', i + 2);
      const stop = end < 0 ? css.length : end + 2;
      for (let k = i; k < stop; k++) if (css[k] === '\n') line++;
      i = stop - 1;
      start = stop;
      continue;
    }
    if (ch === '"' || ch === "'") {
      const end = css.indexOf(ch, i + 1);
      i = end < 0 ? css.length : end;
      continue;
    }
    if (ch === '{') {
      const head = css.slice(start, i).trim();
      const parent = stack[stack.length - 1];
      if (parent && !parent.at) problems.push(`Zeile ${line}: „${head.slice(-60)}“ steht innerhalb der Regel ab Zeile ${parent.line} (fehlt dort „}“?)`);
      stack.push({ at: head.startsWith('@'), line });
      start = i + 1;
    } else if (ch === '}') {
      if (!stack.length) problems.push(`Zeile ${line}: „}“ ohne offene Regel`);
      stack.pop();
      start = i + 1;
    } else if (ch === ';') {
      start = i + 1;
    }
  }
  for (const open of stack) problems.push(`Zeile ${open.line}: Regel nicht geschlossen`);
  return problems;
}

for (const file of FILES) {
  test(`CSS ohne verschluckte Klammern: ${path.relative(path.join(__dirname, '..'), file)}`, () => {
    assert.deepEqual(cssProblems(fs.readFileSync(file, 'utf8')), []);
  });
}

test('Die Prüfung findet eine fehlende Klammer', () => {
  const broken = '.a {\n  color: red;\n.b {\n  color: blue;\n}\n';
  assert.ok(cssProblems(broken).length > 0);
  assert.deepEqual(cssProblems('@media (max-width: 9px) {\n  .a { color: red; }\n}\n.b { color: blue; }\n'), []);
  assert.deepEqual(cssProblems('@keyframes x {\n  from { opacity: 0; }\n  to { opacity: 1; }\n}\n'), []);
});
