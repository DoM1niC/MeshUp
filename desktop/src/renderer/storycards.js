'use strict';
/* global MeshStoryLayers, t */

/*
 * Karten des Status-Editors als Bild: Wetter und Musik, gezeichnet wie WeatherCard.kt und MusicCard (StoryMusic.kt) in der App –
 * dieselben Maße, Farben und Symbole. Im Editor sind sie eine Ebene wie ein Sticker (storylayers.js cardLayer); breit 960 × 240
 * oder 1:1 960 × 960. Gezeichnet wird mit „MeshUp Roboto“ (storyeditor.js wartet, bis die Schrift da ist).
 *
 *   MeshStoryCards.weather({name, kind, celsius, low, high, night, fahrenheit}, square) → canvas
 *   MeshStoryCards.music({title, artist}, cover | null, square) → canvas
 */
const MeshStoryCards = (() => {
  const C = MeshStoryLayers.CARD;
  const ASCENT = MeshStoryLayers.STYLE.ASCENT;
  const DESCENT = MeshStoryLayers.STYLE.LINE_HEIGHT - ASCENT;
  const PAD = { weather: 32, weatherSquare: 64, music: 24, musicSquare: 56 };
  const SOFT = 'rgba(255, 255, 255, 0.878)';

  function sheet(square) {
    const el = document.createElement('canvas');
    el.width = C.WIDTH;
    el.height = square ? C.WIDTH : C.HEIGHT;
    const g = el.getContext('2d');
    g.textBaseline = 'alphabetic';
    g.imageSmoothingQuality = 'high';
    return { el, g };
  }

  // ------------------------------------------------------------------ Schrift

  const font = (size, bold) => `${bold ? 700 : 400} ${size}px "MeshUp Roboto", Roboto, "Noto Color Emoji", "Segoe UI Emoji", "Apple Color Emoji", sans-serif`;

  function widthOf(g, text, size, bold) {
    g.font = font(size, bold);
    return g.measureText(text).width;
  }

  /** Text wie StaticLayout ohne Rand: höchstens max Zeilen in der Breite room, das Ende mit „…“. → {rows, height, width, draw(x, y)} */
  function block(g, text, { size, bold = false, color = '#fff', room, max = 1 }) {
    const measure = (s) => widthOf(g, s, size, bold);
    let rows = text ? MeshStoryLayers.wrapLines(text, room, measure).map((l) => l.text) : [];
    if (rows.length > max) {
      // Der Rest gehört zur letzten Zeile, gekürzt mit „…“.
      const kept = rows.slice(0, max);
      const chars = MeshStoryLayers.graphemes(rows.slice(max - 1).join(' '));
      while (chars.length && measure(`${chars.join('').trimEnd()}…`) > room) chars.pop();
      kept[max - 1] = `${chars.join('').trimEnd()}…`;
      rows = kept;
    }
    const top = Math.round(ASCENT * size);
    const line = top + Math.round(DESCENT * size);
    return {
      rows,
      height: rows.length * line,
      width: Math.max(0, ...rows.map(measure)),
      draw(x, y) {
        g.font = font(size, bold);
        g.fillStyle = color;
        rows.forEach((row, i) => g.fillText(row, x, y + i * line + top));
      },
    };
  }

  function rounded(g, x, y, w, h, r) {
    g.beginPath();
    g.roundRect(x, y, w, h, r);
  }

  // ------------------------------------------------------------------ Wetter

  const KINDS = ['clear', 'partly_cloudy', 'cloudy', 'fog', 'wind', 'rain', 'sleet', 'snow', 'hail', 'thunder'];
  /** Himmel zur Wetterlage, dunkel genug für weiße Schrift: [Tag, Nacht]. */
  const SKY = {
    clear: [['#1566c4', '#3c8fdb'], ['#0b1437', '#2b3a7a']],
    partly_cloudy: [['#2a659f', '#5788b4'], ['#141b38', '#3a4569']],
    cloudy: [['#475869', '#6c7f90'], ['#1d2530', '#3c4858']],
    fog: [['#55616c', '#76838e'], ['#232a31', '#48525b']],
    wind: [['#33637a', '#55869b'], ['#14252f', '#35525f']],
    rain: [['#28455f', '#4d7090'], ['#101c2c', '#2d4560']],
    snow: [['#406285', '#688cae'], ['#1a2a45', '#44608a']],
    thunder: [['#2a2540', '#5a4b7a'], ['#15122a', '#3b3158']],
  };
  SKY.hail = SKY.rain;
  SKY.sleet = SKY.snow;

  const kindOf = (weather) => (KINDS.includes(weather?.kind) ? weather.kind : 'cloudy');

  /** Grad in der Einheit, die am Handy eingestellt ist. */
  const degrees = (celsius, fahrenheit) => `${Math.round(fahrenheit ? (celsius * 9) / 5 + 32 : celsius) + 0}°`.replace('-', '−');
  const rangeText = (w) => [w.high == null ? '' : `↑ ${degrees(w.high, w.fahrenheit)}`, w.low == null ? '' : `↓ ${degrees(w.low, w.fahrenheit)}`].filter(Boolean).join('  ');

  const ICON = {
    SUN: '#ffd93d',
    MOON: '#f1e3a0',
    CLOUD: '#e8eef2',
    CLOUD_BACK: '#b4c2cc',
    CLOUD_DARK: '#a9b8c3',
    DROP: '#63cdfa',
    FLAKE: '#ffffff',
    HAIL: '#b3e5fc',
    MIST: '#dde5ea',
    CLOUD_LOW: 'M20 52h30a10 10 0 0 0-2-19.8A14 14 0 0 0 22 36a8 8 0 0 0-2 16z',
    CLOUD_HIGH: 'M14 36h34a11 11 0 0 0-2.3-21.7A15 15 0 0 0 16 20a9 9 0 0 0-2 16z',
  };

  /** Wettersymbol im Stil von wetter.3xd.eu, gezeichnet auf einem Feld von 64 × 64, in das Quadrat x, y, size. */
  function weatherIcon(g, kind, night, x, y, size) {
    g.save();
    g.translate(x, y);
    g.scale(size / 64, size / 64);
    g.lineCap = 'round';
    const shape = (d, color) => {
      g.fillStyle = color;
      g.fill(new Path2D(d));
    };
    const outline = (d, color, width) => {
      g.strokeStyle = color;
      g.lineWidth = width;
      g.stroke(new Path2D(d));
    };
    const line = (x1, y1, x2, y2, color, width) => outline(`M${x1} ${y1}L${x2} ${y2}`, color, width);
    const dots = (color, radius, ...at) => {
      g.fillStyle = color;
      for (const [cx, cy] of at) {
        g.beginPath();
        g.arc(cx, cy, radius, 0, 2 * Math.PI);
        g.fill();
      }
    };
    const sun = (cx, cy, radius, from, to, width) => {
      for (let i = 0; i < 8; i++) {
        const dx = Math.cos((i * Math.PI) / 4);
        const dy = Math.sin((i * Math.PI) / 4);
        line(cx + dx * from, cy + dy * from, cx + dx * to, cy + dy * to, ICON.SUN, width);
      }
      dots(ICON.SUN, radius, [cx, cy]);
    };
    switch (kind) {
      case 'clear':
        if (night) shape('M36 12a20 20 0 1 0 16 32A16 16 0 0 1 36 12z', ICON.MOON);
        else sun(32, 32, 12, 18, 26, 3);
        break;
      case 'partly_cloudy':
        if (night) shape('M30 8a14 14 0 1 0 11 22A11 11 0 0 1 30 8z', ICON.MOON);
        else sun(26, 22, 10, 13, 17, 2.5);
        shape(ICON.CLOUD_LOW, ICON.CLOUD);
        break;
      case 'fog':
        for (const [px, py] of [[10, 24], [14, 32], [10, 40], [18, 48]]) line(px, py, 64 - px, py, ICON.MIST, 3);
        break;
      case 'wind':
        for (const d of ['M8 24h32a6 6 0 1 0-6-6', 'M12 34h36a5 5 0 1 1-5 5', 'M8 44h28a4 4 0 1 0-4-4']) outline(d, ICON.MIST, 3);
        break;
      case 'rain':
        for (const px of [22, 32, 42]) line(px, 42, px - 4, 54, ICON.DROP, 2.8);
        shape(ICON.CLOUD_HIGH, ICON.CLOUD_DARK);
        break;
      case 'sleet':
        for (const px of [20, 36]) line(px, 42, px - 2, 50, ICON.DROP, 2.5);
        dots(ICON.FLAKE, 2.7, [28, 50], [44, 48]);
        shape(ICON.CLOUD_HIGH, ICON.CLOUD_DARK);
        break;
      case 'snow':
        dots(ICON.FLAKE, 2.7, [20, 44], [32, 42], [44, 45], [26, 52], [38, 53]);
        shape(ICON.CLOUD_HIGH, ICON.CLOUD_BACK);
        break;
      case 'hail':
        dots(ICON.HAIL, 3.2, [20, 44], [32, 48], [44, 43], [26, 55]);
        shape(ICON.CLOUD_HIGH, ICON.CLOUD_DARK);
        break;
      case 'thunder':
        shape('M30 34L24 48L30 48L26 60L40 44L34 44L38 34z', ICON.SUN);
        shape(ICON.CLOUD_HIGH, ICON.CLOUD_DARK);
        break;
      default:
        shape('M28 38h24a9 9 0 0 0-2-17.8A12 12 0 0 0 27 24a7 7 0 0 0 1 14z', ICON.CLOUD_BACK);
        shape('M16 50h34a12 12 0 0 0-2.5-23.7A16 16 0 0 0 18 32a10 10 0 0 0-2 18z', ICON.CLOUD);
    }
    g.restore();
  }

  function weather(w, square) {
    const { el, g } = sheet(square);
    const kind = kindOf(w);
    const [from, to] = SKY[kind][w.night ? 1 : 0];
    const sky = g.createLinearGradient(0, 0, el.width, el.height);
    sky.addColorStop(0, from);
    sky.addColorStop(1, to);
    rounded(g, 0, 0, el.width, el.height, square ? 72 : 52);
    g.fillStyle = sky;
    g.fill();
    const name = w.name || '';
    const label = t(`weather_${kind}`);
    if (!square) {
      const pad = PAD.weather;
      const side = el.height - 2 * pad;
      weatherIcon(g, kind, w.night, pad, pad, side);
      const now = block(g, degrees(w.celsius, w.fahrenheit), { size: 116, bold: true, room: 400 });
      const nowLeft = pad + side + 20;
      now.draw(nowLeft, (el.height - now.height) / 2);
      const left = nowLeft + now.width + 32;
      const room = Math.trunc(el.width - left - pad);
      // Lange Ortsnamen kleiner auf zwei Zeilen statt abgeschnitten.
      const short = widthOf(g, name, 52, true) <= room;
      const lines = [
        block(g, name, { size: short ? 52 : 42, bold: true, room, max: short ? 1 : 2 }),
        block(g, label, { size: 38, color: SOFT, room }),
        block(g, rangeText(w), { size: 38, color: SOFT, room }),
      ].filter((l) => l.rows.length);
      let y = (el.height - lines.reduce((n, l) => n + l.height, 0)) / 2;
      for (const l of lines) {
        l.draw(left, y);
        y += l.height;
      }
      return el;
    }
    const pad = PAD.weatherSquare;
    const side = el.width;
    const room = side - 2 * pad;
    const place = block(g, name, { size: 76, bold: true, room, max: 2 });
    const about = block(g, label, { size: 54, color: SOFT, room });
    const range = block(g, rangeText(w), { size: 54, color: SOFT, room });
    const now = block(g, degrees(w.celsius, w.fahrenheit), { size: 250, bold: true, room });
    // Ohne Ortsnamen rückt die Wetterlage nach oben.
    const placeHeight = name ? place.height + 4 : 0;
    place.draw(pad, pad);
    about.draw(pad, pad + placeHeight);
    const rangeTop = side - pad - range.height;
    range.draw(pad, rangeTop);
    now.draw(pad, rangeTop - now.height);
    // Das Symbol rechts daneben, unter den Zeilen oben und höchstens so breit, wie neben der Temperatur Platz ist.
    const top = pad + placeHeight + about.height + 24;
    const size = Math.min(side - pad - top, room - now.width - 24, 440);
    weatherIcon(g, kind, w.night, side - pad - size, (top + side - pad - size) / 2, size);
    return el;
  }

  // ------------------------------------------------------------------ Musik

  function drawCover(g, cover, x, y, side, radius) {
    g.save();
    rounded(g, x, y, side, side, radius);
    g.clip();
    if (cover) {
      // Quadratisch aus der Mitte.
      const s = Math.min(cover.width, cover.height);
      g.drawImage(cover, (cover.width - s) / 2, (cover.height - s) / 2, s, s, x, y, side, side);
    } else {
      g.fillStyle = '#3a4150';
      g.fillRect(x, y, side, side);
      const note = block(g, '♪', { size: side * 0.55, bold: true, room: side });
      note.draw(x + (side - note.width) / 2, y + (side - note.height) / 2);
    }
    g.restore();
  }

  function music(track, cover, square) {
    const { el, g } = sheet(square);
    if (!square) {
      const pad = PAD.music;
      const side = el.height - 2 * pad;
      rounded(g, 0, 0, el.width, el.height, 52);
      g.fillStyle = 'rgba(20, 23, 28, 0.902)';
      g.fill();
      drawCover(g, cover, pad, pad, side, 32);
      const left = pad + side + 32;
      const room = Math.trunc(el.width - left - pad - 8);
      // Lange Titel („… (Extended Mix)“) kleiner auf zwei Zeilen statt abgeschnitten.
      const short = widthOf(g, track.title, 60, true) <= room;
      const lines = [
        block(g, track.title, { size: short ? 60 : 48, bold: true, room, max: short ? 1 : 2 }),
        block(g, track.artist || '', { size: short ? 46 : 40, color: 'rgba(255, 255, 255, 0.8)', room }),
      ].filter((l) => l.rows.length);
      let y = (el.height - lines.reduce((n, l) => n + l.height, 0) - (lines.length - 1) * 6) / 2;
      for (const l of lines) {
        l.draw(left, y);
        y += l.height + 6;
      }
      return el;
    }
    const pad = PAD.musicSquare;
    const side = el.width;
    drawCover(g, cover, 0, 0, side, 56);
    const room = side - 2 * pad;
    const title = block(g, track.title, { size: 72, bold: true, room, max: 2 });
    const artist = block(g, track.artist || '', { size: 50, color: 'rgba(255, 255, 255, 0.851)', room });
    const height = title.height + (artist.rows.length ? artist.height + 8 : 0);
    const top = side - pad - height;
    // Unten dunkel auslaufend, damit der Titel auf jedem Cover lesbar ist.
    const shade = g.createLinearGradient(0, top - 160, 0, side);
    shade.addColorStop(0, 'rgba(0, 0, 0, 0)');
    shade.addColorStop(0.45, 'rgba(0, 0, 0, 0.702)');
    shade.addColorStop(1, 'rgba(0, 0, 0, 0.902)');
    g.save();
    rounded(g, 0, 0, side, side, 56);
    g.clip();
    g.fillStyle = shade;
    g.fillRect(0, top - 160, side, side - top + 160);
    g.restore();
    title.draw(pad, top);
    if (artist.rows.length) artist.draw(pad, top + title.height + 8);
    return el;
  }

  return Object.freeze({ KINDS, SKY, ICON, PAD, weather, music, degrees });
})();
