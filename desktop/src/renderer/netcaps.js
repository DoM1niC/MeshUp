'use strict';

/*
 * Was ein Netz-Chat laut Fähigkeiten seines Netzes kann – etwa ein Snapchat-Chat über die Bridge: Text, Antworten und
 * Reaktionen, aber keine Medien, Umfragen oder Bearbeiten. Das Handy schickt es an jedem Netz-Chat als netCaps
 * ({reply, react, edit, delete, poll, location, cards, images, videos, audio, voice, files, typing}, je true/false; aus den
 * Fähigkeiten der Bridge, networks.NetCaps in der App). Ohne neue Stufe: Ältere Handys schicken netCaps nicht – dann gilt
 * wie bisher alles; MeshUp-Chats ohnehin. Bearbeiten und Löschen für alle rechnet das Handy je Nachricht aus (canEdit,
 * canRevoke).
 *
 * Läuft in der Oberfläche (window.MeshNetCaps) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshNetCaps = api;
})(globalThis, () => {
  /** Alle bekannten Fähigkeiten (Schlüssel in netCaps). */
  const KEYS = Object.freeze(['reply', 'react', 'edit', 'delete', 'poll', 'location', 'cards', 'images', 'videos', 'audio', 'voice', 'files', 'typing']);

  /** Kann der Chat [what]? Nur ein ausdrückliches false sperrt – fehlt die Angabe, geht es. */
  function allows(chat, what) {
    if (!chat || !chat.network) return true;
    const caps = chat.netCaps;
    if (!caps || typeof caps !== 'object') return true;
    return caps[what] !== false;
  }

  /** Fotos oder Videos (Galerie, Einfügen von Bildern). */
  function media(chat) {
    return allows(chat, 'images') || allows(chat, 'videos');
  }

  /** Irgendein Anhang (Foto, Video, Audio, Datei) – sonst nimmt der Chat keine Dateien, auch nicht per Einfügen oder Ziehen. */
  function anyFile(chat) {
    return media(chat) || allows(chat, 'audio') || allows(chat, 'files');
  }

  /** Büroklammer zeigen: irgendein Anhang oder eine Umfrage. */
  function attach(chat) {
    return anyFile(chat) || allows(chat, 'poll');
  }

  /**
   * Nimmt der Chat diese Datei an? [as] wie im Sendedialog (image, video, file); Audiodateien gehen als Audio oder Datei.
   */
  function file(chat, as, mime) {
    if (as === 'image') return allows(chat, 'images') || allows(chat, 'files');
    if (as === 'video') return allows(chat, 'videos') || allows(chat, 'files');
    if (typeof mime === 'string' && mime.startsWith('audio/')) return allows(chat, 'audio') || allows(chat, 'files');
    return allows(chat, 'files');
  }

  /** Kennung des Stands – ändert er sich, zeichnet die Eingabezeile neu. */
  function signature(chat) {
    return chat?.network ? KEYS.map((k) => (allows(chat, k) ? '1' : '0')).join('') : '';
  }

  return Object.freeze({ KEYS, allows, media, anyFile, attach, file, signature });
});
