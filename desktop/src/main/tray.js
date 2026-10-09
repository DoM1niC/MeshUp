'use strict';

/**
 * Symbol im Infobereich (Windows, Linux) bzw. in der Menüleiste (macOS): Fenster zeigen bzw. verbergen, ungelesene
 * Nachrichten als Punkt am Symbol und im Tooltip, Beenden. Schließt man das Fenster, läuft MeshUp dort weiter –
 * Benachrichtigungen kommen also weiter an. Unter Windows zeigt die Taskleiste die Zahl zusätzlich als kleines Overlay.
 *
 * macOS: einfarbiges „Template“-Bild (assets/trayTemplate.png, @2x) – das System färbt es wie die anderen Symbole der
 * Menüleiste (hell, dunkel, hervorgehoben); farbige Punkte gibt es dort nicht, die Zahl der Ungelesenen steht als Text
 * daneben. Ein Klick öffnet das Menü, wie bei Menüleisten-Apps üblich.
 */
const { Tray, Menu, nativeImage } = require('electron');

const DOT = { r: 0xea, g: 0x00, b: 0x38 };

/**
 * Kopie von [image] mit rundem Punkt oben rechts (BGRA, mit weichem Rand und weißem Ring).
 * [full] = Punkt über das ganze Bild (für das Windows-Overlay).
 */
function withDot(image, full = false) {
  const { width, height } = image.getSize();
  const src = full ? Buffer.alloc(width * height * 4) : image.toBitmap();
  const out = Buffer.from(src);
  const radius = full ? width / 2 - 0.5 : Math.max(3, width * 0.24);
  const cx = full ? width / 2 : width - radius - 0.5;
  const cy = full ? height / 2 : radius + 0.5;
  const ring = full ? 0 : Math.max(1, width / 16);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const d = Math.hypot(x + 0.5 - cx, y + 0.5 - cy);
      const outer = Math.min(1, Math.max(0, radius + ring + 0.5 - d));
      if (outer <= 0) continue;
      const inner = Math.min(1, Math.max(0, radius + 0.5 - d));
      const i = (y * width + x) * 4;
      // Weißer Ring, darin der rote Punkt; über das vorhandene Bild gelegt.
      const r = 255 * (1 - inner) + DOT.r * inner;
      const g = 255 * (1 - inner) + DOT.g * inner;
      const b = 255 * (1 - inner) + DOT.b * inner;
      const a = outer;
      out[i] = Math.round(out[i] * (1 - a) + b * a);
      out[i + 1] = Math.round(out[i + 1] * (1 - a) + g * a);
      out[i + 2] = Math.round(out[i + 2] * (1 - a) + r * a);
      out[i + 3] = Math.round(255 * a + out[i + 3] * (1 - a));
    }
  }
  return nativeImage.createFromBitmap(out, { width, height });
}

/** Text neben dem Symbol in der Menüleiste: die Zahl der Ungelesenen, ab 100 „99+“, ohne Ungelesene nichts. */
function unreadTitle(count) {
  const n = Math.max(0, Math.floor(Number(count) || 0));
  return n === 0 ? '' : n > 99 ? '99+' : String(n);
}

class AppTray {
  /**
   * @param {{icon: string, macIcon?: string, texts: {open: string, quit: string, unread: (n: number) => string, title: string},
   *          onToggle: () => void, onShow: () => void, onQuit: () => void, platform?: string}} options
   *   macIcon: Template-Bild für die Menüleiste (macOS).
   */
  constructor({ icon, macIcon, texts, onToggle, onShow, onQuit, platform = process.platform }) {
    this.texts = texts;
    this.onShow = onShow;
    this.onQuit = onQuit;
    this.unread = 0;
    this.mac = platform === 'darwin';
    if (this.mac) {
      // createFromPath lädt die @2x-Fassung daneben mit; als Template färbt macOS das Bild selbst.
      const template = nativeImage.createFromPath(macIcon);
      template.setTemplateImage(true);
      this.icons = { plain: template, dot: template };
    } else {
      const size = platform === 'win32' ? 16 : 24;
      const base = nativeImage.createFromPath(icon).resize({ width: size, height: size, quality: 'best' });
      this.icons = { plain: base, dot: withDot(base) };
      this.overlay = withDot(nativeImage.createFromPath(icon).resize({ width: 16, height: 16 }), true);
    }
    this.tray = new Tray(this.icons.plain);
    // Am Mac öffnet ein Klick das Menü (setContextMenu) – „MeshUp öffnen“ steht darin ganz oben.
    if (!this.mac) this.tray.on('click', onToggle);
    this.update();
  }

  /** Ungelesene Nachrichten (ohne stummgeschaltete Chats). */
  setUnread(count) {
    const n = Math.max(0, Number(count) || 0);
    if (n === this.unread) return;
    this.unread = n;
    this.update();
  }

  update() {
    const { texts, unread } = this;
    this.tray.setImage(unread > 0 ? this.icons.dot : this.icons.plain);
    this.tray.setToolTip(unread > 0 ? `${texts.title} – ${texts.unread(unread)}` : texts.title);
    // Menüleiste: die Zahl neben dem Symbol (Ziffern fester Breite, damit nichts springt).
    if (this.mac) this.tray.setTitle(unreadTitle(unread), { fontType: 'monospacedDigit' });
    this.tray.setContextMenu(
      Menu.buildFromTemplate([
        { label: texts.open, click: this.onShow },
        ...(unread > 0 ? [{ label: texts.unread(unread), enabled: false }] : []),
        { type: 'separator' },
        { label: texts.quit, click: this.onQuit },
      ]),
    );
  }

  /** Windows: Zahl als Overlay am Taskleisten-Symbol. */
  applyOverlay(win) {
    if (process.platform !== 'win32' || !win || win.isDestroyed()) return;
    win.setOverlayIcon(this.unread > 0 ? this.overlay : null, this.unread > 0 ? this.texts.unread(this.unread) : '');
  }

  destroy() {
    this.tray.destroy();
  }
}

module.exports = { AppTray, withDot, unreadTitle };
