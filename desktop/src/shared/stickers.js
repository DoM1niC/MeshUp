'use strict';

/**
 * Am Computer erstellter Sticker (Stufe 35, renderer/stickereditor.js) → Angaben für „stickerCreate“ – am Computer
 * (main/main.js) und im Browser (src/web/api.js) gleich: nur Gesetztes, Texte gekürzt. Ohne pack/newPack und ohne fav legt
 * das Handy ihn in die Favoriten; send = gleich in diesen Chat senden (replyTo nur dann).
 */
function stickerCreateParams({ upload, size, name, emoji, pack, newPack, fav, send, replyTo } = {}) {
  const p = { upload: String(upload), ...(Number(size) > 0 ? { size: Number(size) } : {}), name: String(name || 'sticker.webp').slice(0, 200) };
  if (emoji) p.emoji = String(emoji).slice(0, 32);
  if (pack) p.pack = String(pack);
  else if (newPack && String(newPack).trim()) p.newPack = String(newPack).trim().slice(0, 64);
  if (fav) p.fav = true;
  if (send) {
    p.send = String(send);
    if (replyTo) p.replyTo = String(replyTo);
  }
  return p;
}

module.exports = { stickerCreateParams };
