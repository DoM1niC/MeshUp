'use strict';

// Startet Electron mit dieser App. ELECTRON_RUN_AS_NODE (z. B. aus einer VS-Code-Umgebung geerbt)
// würde Electron als reines Node laufen lassen – dann fehlt jede Oberfläche.
const { spawn } = require('node:child_process');
const path = require('node:path');

const env = { ...process.env };
delete env.ELECTRON_RUN_AS_NODE;
const child = spawn(require('electron'), [path.join(__dirname, '..'), ...process.argv.slice(2)], { stdio: 'inherit', env });
child.on('exit', (code, signal) => process.exit(signal ? 1 : code ?? 0));
