'use strict';

/*
 * Sprachnachrichten weiterspielen wie in der App (ui.chat.VoiceChain) und bei WhatsApp: Nach dem Ende kommt die direkt
 * folgende, wenn sie ebenfalls eine Sprachnachricht desselben Absenders ist – eigene wie fremde, schon gehört oder nicht.
 * Alles dazwischen beendet die Kette: ein Text, ein Foto, eine Antwort (auch als Sprachnachricht) bzw. in Gruppen eine
 * Sprachnachricht von jemand anderem. „Einmal anhören“ startet nie von selbst; gelöschte, noch nicht gesendete und solche,
 * die das Handy erst laden muss, beenden die Kette ebenso.
 *
 * Läuft in der Oberfläche (window.MeshVoiceChain) und unter Node (test/voicechain.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshVoiceChain = api;
})(globalThis, () => {
  /** Nachrichtenart Sprachnachricht (wie KIND.VOICE in app.js). */
  const KIND_VOICE = 3;

  /** Was nach der Nachricht id spielt – aus msgs (älteste zuerst, wie S.msgs); null = Schluss. */
  function next(msgs, id) {
    const list = msgs || [];
    const index = list.findIndex((m) => m.id === id);
    if (index < 0 || index + 1 >= list.length) return null;
    const done = list[index];
    const m = list[index + 1];
    // Eigene gelten als ein Absender (auch vom Handy im Netz bzw. von einem anderen eigenen Gerät gesendet).
    const sameSender = !!m.outgoing === !!done.outgoing && (!!done.outgoing || m.senderKey === done.senderKey);
    const playable =
      m.kind === KIND_VOICE && !m.deleted && !m.viewOnce && !m.viewOnceElsewhere && !String(m.id).startsWith('pending-') && m.voice?.ready !== false;
    return sameSender && playable ? m : null;
  }

  return { next };
});
