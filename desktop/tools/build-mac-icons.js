'use strict';

/**
 * Symbole für macOS aus dem Logo (dieselben Pfade wie das Ladebild in src/renderer/index.html), gezeichnet von Chromium:
 *
 *   src/assets/icon-mac.png              1024 × 1024 im Raster von Apple – Fläche 824 × 824 mit Rand und leichtem
 *                                        Schatten (Dock, Finder, Launchpad). icon.png ist randlos: Im Dock stünde es
 *                                        größer als alle anderen Symbole.
 *   src/assets/trayTemplate.png, @2x     Menüleiste (18 bzw. 36 px): die Sprechblase schwarz, das Netz ausgespart. macOS
 *                                        färbt „Template“-Bilder selbst – hell, dunkel, hervorgehoben.
 *
 *   npx electron tools/build-mac-icons.js
 */
const fs = require('node:fs');
const path = require('node:path');
const { app, BrowserWindow } = require('electron');

const ASSETS = path.join(__dirname, '..', 'src', 'assets');

/** Läuft in der Seite: zeichnet [kind] ('icon' | 'template') mit [size] Pixeln, liefert eine data:-Adresse (PNG). */
function draw(kind, size) {
  const BUBBLE = 'M12 2C6.48 2 2 6.03 2 11c0 2.39 1.05 4.56 2.75 6.17L4 22l4.32-2.16C9.47 20.27 10.71 20.5 12 20.5c5.52 0 10-4.03 10-9S17.52 2 12 2z';
  const MESH = 'M7.5 13.2 12 7.4l4.5 5.8z';
  const DOTS = [
    [7.5, 13.2],
    [12, 7.4],
    [16.5, 13.2],
  ];
  const canvas = document.createElement('canvas');
  canvas.width = size;
  canvas.height = size;
  const g = canvas.getContext('2d');
  if (kind === 'icon') {
    // Raster von Apple (ab Big Sur): 824 von 1024, Ecken etwa 22 %, Schatten nach unten.
    const s = size / 1024;
    const inset = 100 * s;
    const side = 824 * s;
    g.save();
    g.shadowColor = 'rgba(0, 0, 0, 0.3)';
    g.shadowBlur = 28 * s;
    g.shadowOffsetY = 12 * s;
    g.fillStyle = '#0078D4';
    g.beginPath();
    g.roundRect(inset, inset, side, side, 185 * s);
    g.fill();
    g.restore();
    // Wie das Ladebild: Fläche 108, Sprechblase translate(27.6 27.6) scale(2.2).
    const u = side / 108;
    g.translate(inset + 27.6 * u, inset + 27.6 * u);
    g.scale(2.2 * u, 2.2 * u);
    g.fillStyle = '#fff';
    g.fill(new Path2D(BUBBLE));
    g.strokeStyle = '#0078D4';
    g.lineWidth = 1.2;
    g.lineJoin = 'round';
    g.stroke(new Path2D(MESH));
    g.fillStyle = '#0078D4';
    for (const [x, y] of DOTS) {
      g.beginPath();
      g.arc(x, y, 2, 0, Math.PI * 2);
      g.fill();
    }
  } else {
    // Die Sprechblase reicht von 2 bis 22: auf die Fläche mit 1/18 Rand, das Netz ausgespart.
    const pad = size / 18;
    const u = (size - 2 * pad) / 20;
    g.translate(pad, pad);
    g.scale(u, u);
    g.translate(-2, -2);
    g.fillStyle = '#000';
    g.fill(new Path2D(BUBBLE));
    g.globalCompositeOperation = 'destination-out';
    g.lineWidth = 1.15;
    g.lineJoin = 'round';
    g.stroke(new Path2D(MESH));
    for (const [x, y] of DOTS) {
      g.beginPath();
      g.arc(x, y, 1.85, 0, Math.PI * 2);
      g.fill();
    }
  }
  return canvas.toDataURL('image/png');
}

async function main() {
  const win = new BrowserWindow({ show: false, webPreferences: { offscreen: true } });
  await win.loadURL('data:text/html,<!doctype html><title>icons</title>');
  const render = async (kind, size, name) => {
    const url = await win.webContents.executeJavaScript(`(${draw.toString()})(${JSON.stringify(kind)}, ${size})`);
    const file = path.join(ASSETS, name);
    fs.writeFileSync(file, Buffer.from(url.split(',')[1], 'base64'));
    console.log(`${name}: ${size} × ${size}`);
  };
  await render('icon', 1024, 'icon-mac.png');
  await render('template', 18, 'trayTemplate.png');
  await render('template', 36, 'trayTemplate@2x.png');
  win.destroy();
}

app.whenReady().then(main).then(
  () => app.exit(0),
  (e) => {
    console.error(e);
    app.exit(1);
  },
);
