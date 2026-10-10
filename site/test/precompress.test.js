'use strict';
// Vorkomprimieren für den Server (tools/precompress.cjs): node --test site/test/

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const zlib = require('node:zlib');
const { precompressDir } = require('../tools/precompress.cjs');

test('Text-Dateien bekommen .br und .gz, kleine und Bilder nicht; danach nur Neues, Verwaistes geht', () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-precompress-'));
  const js = 'console.log("MeshUp im Browser");\n'.repeat(400);
  fs.writeFileSync(path.join(dir, 'app.js'), js);
  fs.mkdirSync(path.join(dir, 'fonts'));
  fs.writeFileSync(path.join(dir, 'fonts', 'x.css'), 'body{font-family:Roboto}'.repeat(100));
  fs.writeFileSync(path.join(dir, 'klein.js'), 'x');
  fs.writeFileSync(path.join(dir, 'bild.png'), Buffer.alloc(4000, 7));
  const first = precompressDir(dir);
  assert.equal(first.written, 4, 'app.js und x.css, je br und gz');
  assert.equal(zlib.brotliDecompressSync(fs.readFileSync(path.join(dir, 'app.js.br'))).toString(), js);
  assert.equal(zlib.gunzipSync(fs.readFileSync(path.join(dir, 'app.js.gz'))).toString(), js);
  assert.ok(fs.existsSync(path.join(dir, 'fonts', 'x.css.br')), 'auch in Unterordnern');
  assert.ok(!fs.existsSync(path.join(dir, 'klein.js.br')), 'lohnt nicht');
  assert.ok(!fs.existsSync(path.join(dir, 'bild.png.br')), 'Bilder nicht');
  assert.equal(precompressDir(dir).written, 0, 'schon aktuell');
  fs.rmSync(path.join(dir, 'app.js'));
  const again = precompressDir(dir);
  assert.equal(again.removed, 2, 'verwaiste Fassungen weg');
  assert.ok(!fs.existsSync(path.join(dir, 'app.js.br')));
  fs.rmSync(dir, { recursive: true, force: true });
});
