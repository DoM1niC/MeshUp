'use strict';

/**
 * Profilbilder in den Benachrichtigungen am Computer (Windows und Linux): Das Bild des Absenders bzw.
 * der Gruppe kommt vom Handy (Anfrage „avatar“), wird mittig quadratisch zugeschnitten, verkleinert
 * und rund ausgeschnitten – mit durchsichtigen Ecken, damit es überall rund aussieht (Windows zeigt
 * es als Logo des Toasts, GNOME und KDE links neben dem Text). Ohne Bild, wenn das Laden scheitert
 * oder zu lange dauert, bleibt es beim Symbol von MeshUp. macOS zeigt ohnehin nur das App-Symbol.
 */

/** Kantenlänge des runden Bildes; Windows und GNOME zeigen es mit 48–80 px, auf HiDPI doppelt. */
const SIZE = 128;

/**
 * Macht ein quadratisches Bild rund: Pixel außerhalb des Kreises werden durchsichtig, der Rand über
 * eine Pixelbreite geglättet. [pixels] hat 4 Byte je Pixel mit Alpha zuletzt (BGRA oder RGBA,
 * vormultipliziert wie bei NativeImage.toBitmap) – deshalb werden alle vier Kanäle skaliert.
 */
function circleMask(pixels, width, height) {
  const r = Math.min(width, height) / 2;
  const cx = width / 2;
  const cy = height / 2;
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const coverage = Math.min(1, Math.max(0, r + 0.5 - Math.hypot(x + 0.5 - cx, y + 0.5 - cy)));
      if (coverage === 1) continue;
      const i = (y * width + x) * 4;
      for (let c = 0; c < 4; c++) pixels[i + c] = Math.round(pixels[i + c] * coverage);
    }
  }
  return pixels;
}

/** Ergebnis von [promise] – oder null, wenn es länger als [ms] dauert (das Laden läuft dann weiter). */
function withTimeout(promise, ms) {
  let timer;
  const late = new Promise((resolve) => {
    timer = setTimeout(() => resolve(null), ms);
  });
  return Promise.race([promise, late]).finally(() => clearTimeout(timer));
}

class NotificationIcons {
  /**
   * @param {{nativeImage: typeof import('electron').nativeImage,
   *          request: (avatarId: string) => Promise<{data: string}> | null | undefined,
   *          fallback: any, timeoutMs?: number, max?: number}} options
   *   request fragt das Handy nach dem Bild (null = nicht verbunden), fallback = Symbol von MeshUp.
   */
  constructor({ nativeImage, request, fallback, timeoutMs = 1500, max = 64 }) {
    this.nativeImage = nativeImage;
    this.request = request;
    this.fallback = fallback;
    this.timeoutMs = timeoutMs;
    this.max = max;
    /** Avatar-ID (Dateiname auf dem Handy) → Promise des runden Bildes bzw. null. */
    this.cache = new Map();
  }

  /**
   * Rundes Profilbild zu [avatarId] – oder [fallback]. Wartet höchstens timeoutMs aufs Handy: Eine
   * Benachrichtigung soll nicht hängen; kommt das Bild später, hat es die nächste.
   */
  get(avatarId) {
    if (typeof avatarId !== 'string' || !avatarId) return Promise.resolve(this.fallback);
    let pending = this.cache.get(avatarId);
    if (!pending) {
      pending = this.load(avatarId);
      this.cache.set(avatarId, pending);
      if (this.cache.size > this.max) this.cache.delete(this.cache.keys().next().value);
      // Fehlgeschlagen: beim nächsten Mal neu versuchen.
      pending.then((icon) => {
        if (!icon && this.cache.get(avatarId) === pending) this.cache.delete(avatarId);
      });
    }
    return withTimeout(pending, this.timeoutMs).then((icon) => icon || this.fallback);
  }

  async load(avatarId) {
    try {
      const r = await this.request(avatarId);
      if (!r || typeof r.data !== 'string') return null;
      return this.round(Buffer.from(r.data, 'base64'));
    } catch {
      return null;
    }
  }

  /** JPEG bzw. PNG vom Handy → rundes Bild mit SIZE × SIZE Pixeln; null, wenn es sich nicht lesen lässt. */
  round(bytes) {
    const image = this.nativeImage.createFromBuffer(bytes);
    if (image.isEmpty()) return null;
    const { width, height } = image.getSize();
    const side = Math.min(width, height);
    const square = image
      .crop({ x: Math.floor((width - side) / 2), y: Math.floor((height - side) / 2), width: side, height: side })
      .resize({ width: SIZE, height: SIZE, quality: 'best' });
    const pixels = square.toBitmap();
    // Unerwartetes Pixelformat: lieber eckig als gar kein Bild.
    if (pixels.length !== SIZE * SIZE * 4) return square;
    return this.nativeImage.createFromBitmap(circleMask(pixels, SIZE, SIZE), { width: SIZE, height: SIZE });
  }

  /** Neue Verbindung zum Handy: Profilbilder können sich inzwischen geändert haben. */
  clear() {
    this.cache.clear();
  }
}

module.exports = { NotificationIcons, circleMask, SIZE };
