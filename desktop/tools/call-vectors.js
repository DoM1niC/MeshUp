'use strict';

/**
 * Erzeugt test/call_vectors.json aus den Kotlin-Quellen der App (Adpcm.kt, JitterControl.kt,
 * VideoPackets.kt) und tools/CallVectors.kt. Braucht ein JDK und den Kotlin-Compiler, wie ihn
 * Gradle beim Bauen der App ohnehin in ~/.gradle ablegt:
 *
 *   node tools/call-vectors.js
 *
 * Nach Änderungen an den Formaten in der App neu erzeugen und die Tests laufen lassen.
 */
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { execFileSync } = require('node:child_process');

const ROOT = path.join(__dirname, '..');
const APP = path.join(ROOT, '..', 'app', 'src', 'main', 'java', 'eu', 'threedns', 'meshup', 'call');
const CACHE = path.join(process.env.GRADLE_USER_HOME || path.join(os.homedir(), '.gradle'), 'caches', 'modules-2', 'files-2.1');

const versionKey = (v) => v.split(/[.-]/).map((p) => (/^\d+$/.test(p) ? p.padStart(6, '0') : p)).join('.');

/** Pfad zu group/name-version.jar im Gradle-Cache; ohne Version die höchste vorhandene. */
function jar(group, name, version) {
  const base = path.join(CACHE, group, name);
  if (!fs.existsSync(base)) return null;
  const versions = version ? [version] : fs.readdirSync(base).sort((a, b) => versionKey(b).localeCompare(versionKey(a)));
  for (const v of versions) {
    const dir = path.join(base, v);
    if (!fs.existsSync(dir)) continue;
    for (const hash of fs.readdirSync(dir)) {
      const file = path.join(dir, hash, `${name}-${v}.jar`);
      if (fs.existsSync(file)) return file;
    }
  }
  return null;
}

function compilerClasspath() {
  const base = path.join(CACHE, 'org.jetbrains.kotlin', 'kotlin-compiler-embeddable');
  const versions = fs.existsSync(base) ? fs.readdirSync(base).sort((a, b) => versionKey(b).localeCompare(versionKey(a))) : [];
  for (const v of versions) {
    const parts = ['kotlin-compiler-embeddable', 'kotlin-stdlib', 'kotlin-script-runtime', 'kotlin-reflect', 'kotlin-daemon-embeddable'].map((n) => jar('org.jetbrains.kotlin', n, v));
    const extra = [jar('org.jetbrains.kotlinx', 'kotlinx-coroutines-core-jvm'), jar('org.jetbrains', 'annotations')];
    if (parts.every(Boolean) && extra.every(Boolean)) return { stdlib: parts[1], classpath: [...parts, ...extra].join(path.delimiter) };
  }
  throw new Error(`Kein Kotlin-Compiler in ${CACHE} – einmal die App mit Gradle bauen`);
}

const { stdlib, classpath } = compilerClasspath();
const out = fs.mkdtempSync(path.join(os.tmpdir(), 'meshup-call-vectors-'));
try {
  const sources = ['Adpcm.kt', 'JitterControl.kt', 'VideoPackets.kt'].map((f) => path.join(APP, f));
  execFileSync('java', ['-Xmx1g', '-cp', classpath, 'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-nowarn', '-classpath', stdlib, '-d', out, ...sources, path.join(__dirname, 'CallVectors.kt')], { stdio: 'inherit' });
  const json = execFileSync('java', ['-cp', [out, stdlib].join(path.delimiter), 'CallVectorsKt'], { maxBuffer: 64 * 1024 * 1024 }).toString('utf8');
  const target = path.join(ROOT, 'test', 'call_vectors.json');
  fs.writeFileSync(target, `${JSON.stringify(JSON.parse(json))}\n`);
  console.log(`${path.relative(ROOT, target)}: ${fs.statSync(target).size} Byte`);
} finally {
  fs.rmSync(out, { recursive: true, force: true });
}
