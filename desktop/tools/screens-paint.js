'use strict';

/**
 * Selbst gemalte Bilder für die Demodaten von screens.js – Motive wie in der App (app/src/debug/…/demo/DemoImages.kt):
 * Landschaften (See im Abendlicht, Nebelwald) und abstrakte Profilbilder, keine Fotos, keine Gesichter, keine fremden
 * Rechte. Kartenausschnitte setzt map() aus OSM-Kacheln zusammen.
 * Gemalt wird im Fenster der Oberfläche (Canvas 2D), screens.js schickt dazu PAINT_SOURCE per DevTools-Protokoll
 * hinein und bekommt JPEG-Daten (Base64) zurück. Gleicher Seed = gleiches Bild.
 */

function painter() {
  const rng = (seed) => {
    let a = seed >>> 0;
    return () => {
      a = (a + 0x6d2b79f5) >>> 0;
      let t = a;
      t = Math.imul(t ^ (t >>> 15), t | 1);
      t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
      return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
  };
  const hex = (c) => (typeof c === 'string' ? c : `#${(c >>> 0).toString(16).padStart(8, '0').slice(2)}`);
  const rgba = (c, a) => {
    const n = parseInt(hex(c).slice(1), 16);
    return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${a})`;
  };
  const mix = (a, b, t) => {
    const x = parseInt(hex(a).slice(1), 16);
    const y = parseInt(hex(b).slice(1), 16);
    const ch = (s) => Math.round(((x >> s) & 255) + (((y >> s) & 255) - ((x >> s) & 255)) * t);
    return `rgb(${ch(16)},${ch(8)},${ch(0)})`;
  };
  const vertical = (g, top, bottom, w, stops) => {
    const lg = g.createLinearGradient(0, top, 0, bottom);
    stops.forEach(([p, c]) => lg.addColorStop(p, c));
    g.fillStyle = lg;
    g.fillRect(0, top, w, bottom - top);
  };
  const glow = (g, x, y, r, color, alpha) => {
    const rg = g.createRadialGradient(x, y, 0, x, y, r);
    rg.addColorStop(0, rgba(color, alpha));
    rg.addColorStop(1, rgba(color, 0));
    g.fillStyle = rg;
    g.beginPath();
    g.arc(x, y, r, 0, Math.PI * 2);
    g.fill();
  };
  const ridge = (base, rough, r, detail = 8, peaks = 1) => {
    const n = (1 << detail) + 1;
    const y = new Float32Array(n);
    y[0] = base + (r() - 0.5) * rough;
    y[n - 1] = base + (r() - 0.5) * rough;
    let step = n - 1;
    let amp = rough * peaks;
    while (step > 1) {
      const half = step / 2;
      for (let i = half; i < n; i += step) y[i] = (y[i - half] + y[i + half]) / 2 + (r() - 0.5) * amp;
      amp *= 0.55;
      step = half;
    }
    return y;
  };
  const fillRidge = (g, w, ys, bottom, color) => {
    g.beginPath();
    g.moveTo(0, bottom);
    ys.forEach((y, i) => g.lineTo((w * i) / (ys.length - 1), y));
    g.lineTo(w, bottom);
    g.closePath();
    g.fillStyle = color;
    g.fill();
  };
  const pine = (g, x, ground, height, color) => {
    g.fillStyle = color;
    g.beginPath();
    const width = height * 0.42;
    for (let i = 0; i < 5; i++) {
      const top = ground - height + i * height * 0.17;
      const half = (width * (0.35 + i * 0.16)) / 2;
      g.moveTo(x, top);
      g.lineTo(x + half, top + height * 0.34);
      g.lineTo(x - half, top + height * 0.34);
      g.closePath();
    }
    g.fill();
    g.fillRect(x - height * 0.025, ground - height * 0.12, height * 0.05, height * 0.12);
  };
  const at = (ys, x, w) => ys[Math.max(0, Math.min(ys.length - 1, Math.floor((x / w) * (ys.length - 1))))];

  const scenes = {
    lake(g, w, h, r) {
      const horizon = h * 0.6;
      vertical(g, 0, horizon, w, [[0, '#1b2450'], [0.38, '#5b3a78'], [0.75, '#d9667a'], [1, '#ffb35c']]);
      g.filter = `blur(${h * 0.012}px)`;
      g.fillStyle = 'rgba(255,199,160,0.33)';
      for (let i = 0; i < 5; i++) {
        const y = h * (0.12 + r() * 0.3);
        const x = w * r();
        g.fillRect(x - w * 0.25, y, w * 0.5, h * 0.012);
      }
      g.filter = 'none';
      const sx = w * 0.62;
      const sy = horizon - h * 0.07;
      glow(g, sx, sy, h * 0.42, '#ffd08a', 0.4);
      glow(g, sx, sy, h * 0.16, '#ffe2a8', 0.67);
      g.fillStyle = '#fff1c9';
      g.beginPath();
      g.arc(sx, sy, h * 0.055, 0, Math.PI * 2);
      g.fill();
      const shapes = [
        [horizon - h * 0.16, h * 0.18, '#8a5a88'],
        [horizon - h * 0.09, h * 0.14, '#5c3f6e'],
        [horizon - h * 0.035, h * 0.08, '#35284c'],
      ].map(([b, ro, c]) => [ridge(b, ro, r), c]);
      shapes.forEach(([ys, c]) => fillRidge(g, w, ys, horizon, c));
      vertical(g, horizon, h, w, [[0, '#e89a72'], [0.45, '#6b4a7a'], [1, '#1e1f3e']]);
      g.save();
      g.translate(0, 2 * horizon);
      g.scale(1, -1);
      g.globalAlpha = 0.45;
      shapes.forEach(([ys, c]) => fillRidge(g, w, ys, horizon, c));
      g.restore();
      for (let i = 0; i < 46; i++) {
        const t = i / 46;
        const y = horizon + (h - horizon) * t * t + 4;
        const len = w * (0.02 + 0.16 * (1 - t)) * (0.4 + r());
        const x = sx + (r() - 0.5) * w * 0.12 * (1 + t * 2);
        g.strokeStyle = `rgba(255,226,170,${Math.max(0.12, 0.8 * (1 - t))})`;
        g.lineWidth = h * 0.004 * (1 + t);
        g.beginPath();
        g.moveTo(x - len / 2, y);
        g.lineTo(x + len / 2, y);
        g.stroke();
      }
      const shore = ridge(h * 0.93, h * 0.05, r, 6);
      fillRidge(g, w, shore, h, '#120f22');
      for (let i = 0; i < 9; i++) {
        const x = i < 5 ? w * (0.01 + i * 0.045 + r() * 0.02) : w * (0.82 + (i - 5) * 0.05 + r() * 0.02);
        pine(g, x, at(shore, x, w) + h * 0.01, h * (0.16 + r() * 0.14), '#0e0b1c');
      }
    },
    forest(g, w, h, r) {
      vertical(g, 0, h, w, [[0, '#f3e3c8'], [0.5, '#d9d2c3'], [1, '#b9c4bc']]);
      glow(g, w * 0.7, h * 0.25, h * 0.45, '#fff2d0', 0.53);
      for (let row = 0; row < 5; row++) {
        const t = row / 4;
        const ground = h * (0.5 + t * 0.42);
        const color = mix('#b6bdb6', '#1e3326', t);
        const hill = ridge(ground, h * 0.05, r, 6);
        fillRidge(g, w, hill, h, color);
        for (let x = -w * 0.02; x < w * 1.02; x += w * (0.025 + (1 - t) * 0.01 + r() * 0.03)) pine(g, x, at(hill, x, w) + h * 0.01, h * (0.12 + t * 0.22) * (0.7 + r() * 0.5), color);
        vertical(g, ground - h * 0.12, ground + h * 0.08, w, [[0, 'rgba(240,238,230,0)'], [0.6, 'rgba(240,238,230,0.33)'], [1, 'rgba(240,238,230,0)']]);
      }
    },
  };

  const motifs = {
    sun(g, s, from, to, r) {
      glow(g, s * 0.5, s * 0.46, s * 0.42, '#fff3c4', 0.4);
      g.fillStyle = '#fff0c2';
      g.beginPath();
      g.arc(s * 0.5, s * 0.46, s * 0.16, 0, Math.PI * 2);
      g.fill();
      fillRidge(g, s, ridge(s * 0.66, s * 0.12, r, 5), s, mix(to, '#000000', 0.25));
      fillRidge(g, s, ridge(s * 0.78, s * 0.08, r, 5), s, mix(to, '#000000', 0.5));
    },
    peak(g, s, from, to) {
      g.fillStyle = mix(to, '#000000', 0.35);
      g.beginPath();
      [[0.08, 0.82], [0.42, 0.3], [0.56, 0.48], [0.68, 0.38], [0.95, 0.82]].forEach(([x, y], i) => (i ? g.lineTo(x * s, y * s) : g.moveTo(x * s, y * s)));
      g.fill();
      g.fillStyle = 'rgba(255,255,255,0.95)';
      g.beginPath();
      [[0.42, 0.3], [0.51, 0.44], [0.46, 0.42], [0.41, 0.47], [0.35, 0.41]].forEach(([x, y], i) => (i ? g.lineTo(x * s, y * s) : g.moveTo(x * s, y * s)));
      g.fill();
      g.fillStyle = '#fff4d0';
      g.beginPath();
      g.arc(s * 0.74, s * 0.24, s * 0.07, 0, Math.PI * 2);
      g.fill();
    },
    flower(g, s) {
      g.fillStyle = 'rgba(255,255,255,0.95)';
      for (let k = 0; k < 8; k++) {
        g.save();
        g.translate(s / 2, s / 2);
        g.rotate((k * Math.PI) / 4);
        g.beginPath();
        g.ellipse(0, -s * 0.18, s * 0.07, s * 0.16, 0, 0, Math.PI * 2);
        g.fill();
        g.restore();
      }
      g.fillStyle = '#ffc542';
      g.beginPath();
      g.arc(s / 2, s / 2, s * 0.1, 0, Math.PI * 2);
      g.fill();
    },
    waves(g, s) {
      g.lineWidth = s * 0.06;
      g.lineCap = 'round';
      for (let k = 0; k < 4; k++) {
        g.strokeStyle = `rgba(255,255,255,${(240 - k * 45) / 255})`;
        const y = s * (0.32 + k * 0.13);
        g.beginPath();
        g.moveTo(s * 0.1, y);
        for (let i = 0; i < 4; i++) g.quadraticCurveTo(s * (0.2 + i * 0.2), y + (i % 2 ? s * 0.07 : -s * 0.07), s * (0.3 + i * 0.2), y);
        g.stroke();
      }
    },
    planet(g, s, from, to, r) {
      g.fillStyle = '#ffe3b3';
      g.beginPath();
      g.arc(s / 2, s / 2, s * 0.22, 0, Math.PI * 2);
      g.fill();
      g.save();
      g.translate(s / 2, s / 2);
      g.rotate(-0.35);
      g.strokeStyle = 'rgba(255,255,255,0.93)';
      g.lineWidth = s * 0.035;
      g.beginPath();
      g.ellipse(0, 0, s * 0.36, s * 0.08, 0, 0, Math.PI * 2);
      g.stroke();
      g.restore();
      g.fillStyle = '#ffffff';
      for (let i = 0; i < 12; i++) {
        g.beginPath();
        g.arc(s * r(), s * r(), s * 0.008, 0, Math.PI * 2);
        g.fill();
      }
    },
    leaf(g, s) {
      g.fillStyle = 'rgba(255,255,255,0.95)';
      g.beginPath();
      g.moveTo(s * 0.25, s * 0.78);
      g.bezierCurveTo(s * 0.2, s * 0.35, s * 0.55, s * 0.18, s * 0.8, s * 0.2);
      g.bezierCurveTo(s * 0.82, s * 0.5, s * 0.6, s * 0.8, s * 0.25, s * 0.78);
      g.fill();
    },
    moon(g, s, from, to, r) {
      g.fillStyle = '#fff4d6';
      g.beginPath();
      g.arc(s * 0.5, s * 0.5, s * 0.24, 0, Math.PI * 2);
      g.fill();
      const lg = g.createLinearGradient(0, 0, s, s);
      lg.addColorStop(0, hex(from));
      lg.addColorStop(1, hex(to));
      g.fillStyle = lg;
      g.beginPath();
      g.arc(s * 0.6, s * 0.42, s * 0.21, 0, Math.PI * 2);
      g.fill();
      g.fillStyle = '#ffffff';
      for (let i = 0; i < 9; i++) {
        g.beginPath();
        g.arc(s * (0.1 + r() * 0.8), s * (0.1 + r() * 0.8), s * (0.008 + r() * 0.01), 0, Math.PI * 2);
        g.fill();
      }
    },
    bokeh(g, s, from, to, r) {
      for (let i = 0; i < 9; i++) {
        g.fillStyle = `rgba(255,255,255,${(70 + r() * 90) / 255})`;
        g.beginPath();
        g.arc(s * r(), s * r(), s * (0.08 + r() * 0.16), 0, Math.PI * 2);
        g.fill();
      }
    },
    heart(g, s) {
      g.fillStyle = 'rgba(255,255,255,0.95)';
      g.beginPath();
      g.moveTo(s * 0.5, s * 0.78);
      g.bezierCurveTo(s * 0.12, s * 0.52, s * 0.2, s * 0.2, s * 0.5, s * 0.36);
      g.bezierCurveTo(s * 0.8, s * 0.2, s * 0.88, s * 0.52, s * 0.5, s * 0.78);
      g.fill();
    },
    music(g, s) {
      g.fillStyle = 'rgba(255,255,255,0.95)';
      g.beginPath();
      g.ellipse(s * 0.33, s * 0.67, s * 0.09, s * 0.07, 0, 0, Math.PI * 2);
      g.ellipse(s * 0.65, s * 0.59, s * 0.09, s * 0.07, 0, 0, Math.PI * 2);
      g.fill();
      g.fillRect(s * 0.385, s * 0.3, s * 0.035, s * 0.37);
      g.fillRect(s * 0.705, s * 0.22, s * 0.035, s * 0.37);
      g.beginPath();
      [[0.385, 0.3], [0.74, 0.22], [0.74, 0.3], [0.385, 0.38]].forEach(([x, y], i) => (i ? g.lineTo(x * s, y * s) : g.moveTo(x * s, y * s)));
      g.fill();
    },
    house(g, s, from, to) {
      g.fillStyle = 'rgba(255,255,255,0.95)';
      g.fillRect(s * 0.28, s * 0.48, s * 0.44, s * 0.3);
      g.beginPath();
      g.moveTo(s * 0.2, s * 0.5);
      g.lineTo(s * 0.5, s * 0.24);
      g.lineTo(s * 0.8, s * 0.5);
      g.fill();
      g.fillStyle = mix(to, '#000000', 0.2);
      g.fillRect(s * 0.45, s * 0.6, s * 0.1, s * 0.18);
    },
  };

  const grain = (g, w, h, r) => {
    for (let i = 0; i < (w * h) / 90; i++) {
      g.fillStyle = r() < 0.5 ? 'rgba(255,255,255,0.05)' : 'rgba(0,0,0,0.05)';
      g.fillRect(r() * w, r() * h, 1, 1);
    }
  };

  const jpeg = (canvas, q) => canvas.toDataURL('image/jpeg', q).split(',')[1];

  return {
    scene(name, w, h, seed) {
      const canvas = document.createElement('canvas');
      canvas.width = w;
      canvas.height = h;
      const g = canvas.getContext('2d');
      const r = rng(seed);
      scenes[name](g, w, h, r);
      grain(g, w, h, r);
      return jpeg(canvas, 0.88);
    },
    avatar(motif, from, to, size, seed) {
      const canvas = document.createElement('canvas');
      canvas.width = size;
      canvas.height = size;
      const g = canvas.getContext('2d');
      const lg = g.createLinearGradient(0, 0, size, size);
      lg.addColorStop(0, hex(from));
      lg.addColorStop(1, hex(to));
      g.fillStyle = lg;
      g.fillRect(0, 0, size, size);
      motifs[motif](g, size, from, to, rng(seed));
      return jpeg(canvas, 0.9);
    },
    /** Kartenausschnitt aus OSM-Kacheln (Base64-PNGs, 3×2 um die Mitte) – wie die Kartenvorschau des Handys. */
    async map(tiles, w, h, offsetX, offsetY) {
      const canvas = document.createElement('canvas');
      canvas.width = w;
      canvas.height = h;
      const g = canvas.getContext('2d');
      for (const t of tiles) {
        const img = new Image();
        img.src = `data:image/png;base64,${t.data}`;
        await img.decode();
        g.drawImage(img, t.x * 256 - offsetX, t.y * 256 - offsetY);
      }
      return jpeg(canvas, 0.86);
    },
  };
}

/** Quelltext für Runtime.evaluate: legt window.__paint an. */
const PAINT_SOURCE = `window.__paint = (${painter.toString()})();`;

module.exports = { PAINT_SOURCE };
