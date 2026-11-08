'use strict';

/*
 * Was ein Netz-Chat laut Fähigkeiten seines Netzes kann – etwa ein Snapchat-Chat über die Bridge: Text, Antworten und
 * Reaktionen, aber keine Medien, Umfragen oder Bearbeiten. Das Handy schickt es an jedem Netz-Chat als netCaps
 * ({reply, react, edit, delete, poll, location, cards, images, videos, audio, voice, files, typing}, je true/false; aus den
 * Fähigkeiten der Bridge, networks.NetCaps in der App). Ohne neue Stufe: Ältere Handys schicken netCaps nicht – dann gilt
 * wie bisher alles; MeshUp-Chats ohnehin. Bearbeiten und Löschen für alle rechnet das Handy je Nachricht aus (canEdit,
 * canRevoke). Ab Stufe 36 dazu thread (Threads, Bridge-Link thread.v1, caps.thread ≥ 1) – siehe thread(). Ab Stufe 48 dazu
 * viewOnce und viewOnceKinds („Einmal ansehen“ senden, Bridge-Link 1.24 viewoncesend.v1) – siehe viewOnce().
 *
 * Läuft in der Oberfläche (window.MeshNetCaps) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshNetCaps = api;
})(globalThis, () => {
  /** Alle bekannten Fähigkeiten (Schlüssel in netCaps). */
  const KEYS = Object.freeze(['reply', 'react', 'edit', 'delete', 'poll', 'location', 'cards', 'images', 'videos', 'audio', 'voice', 'files', 'typing', 'thread']);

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

  /**
   * Threads anbieten (Im Thread antworten)? MeshUp-Einzelchats und -Gruppen ja, Broadcast-Listen und der Status-Chat nie,
   * Netz-Chats nur mit ausdrücklichem thread: true (das Netz kann Threads, caps.thread ≥ 1) – anders als bei den übrigen
   * Fähigkeiten genügt hier das Fehlen der Angabe nicht. Ob das Handy Threads überhaupt kann (Stufe 36), prüft der Aufrufer.
   */
  function thread(chat) {
    if (!chat || chat.broadcast || chat.netKind === 'status') return false;
    const caps = chat.netCaps && typeof chat.netCaps === 'object' ? chat.netCaps : null;
    if (caps?.thread === false) return false;
    return chat.network ? caps?.thread === true : true;
  }

  /** Ohne viewOnceKinds: Fotos und Videos (wie die Bridge es meint). */
  const VIEW_ONCE_DEFAULT = Object.freeze(['image', 'video']);

  /**
   * „Einmal ansehen“ für ein Teil der Art [as] (image, video, voice wie im Sendedialog) anbieten? MeshUp-Chats ja (auch
   * Broadcast-Listen, wie in der App), der Status-Chat nie; Netz-Chats nur mit ausdrücklichem viewOnce: true
   * (Bridge und Netz können es, Stufe 48) und nur für die Arten in viewOnceKinds (fehlt = Fotos und Videos). Ob das Handy es
   * kann (Stufe 48), prüft der Aufrufer.
   */
  function viewOnce(chat, as) {
    if (!chat || chat.netKind === 'status') return false;
    if (!['image', 'video', 'voice'].includes(as)) return false;
    if (!chat.network) return true;
    const caps = chat.netCaps && typeof chat.netCaps === 'object' ? chat.netCaps : null;
    if (caps?.viewOnce !== true) return false;
    const kinds = Array.isArray(caps.viewOnceKinds) ? caps.viewOnceKinds : VIEW_ONCE_DEFAULT;
    return kinds.includes(as);
  }

  /** Kennung des Stands – ändert er sich, zeichnet die Eingabezeile neu. */
  function signature(chat) {
    return chat?.network ? KEYS.map((k) => (allows(chat, k) ? '1' : '0')).join('') : '';
  }

  return Object.freeze({ KEYS, allows, media, anyFile, attach, file, thread, viewOnce, signature });
});
