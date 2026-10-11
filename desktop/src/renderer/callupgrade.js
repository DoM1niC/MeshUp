'use strict';

/*
 * Im laufenden Sprachanruf zu Video wechseln – was die Anrufansicht am Computer dafür zeigt (call.js), ohne DOM. Der Wechsel
 * läuft im CallManager des Handys (call.CallUpgrade, desktop.DesktopVideoSwitch, Funktionsstufe 32); das Ereignis „call“
 * trägt dazu canVideo („Video“ geht gerade), videoHint (warum nicht), videoRequest („sent“ = ich frage, „received“ = das
 * Gegenüber fragt) und videoNotice (kurz nach einer Ablehnung bzw. ohne Antwort). Anfragen: „callVideoRequest“ {cancel?}
 * und „callVideoAnswer“ {accept} – nur, wo Ton und Bild gerade laufen („here“).
 *
 * Läuft in der Oberfläche (window.MeshCallUpgrade) und unter Node (test/callupgrade.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshCallUpgrade = api;
})(globalThis, () => {
  /** Läuft der Anruf hier und ist er (noch) ein Sprachanruf im Gespräch bzw. kurz davor? */
  function voiceHere(c) {
    return !!c && !!c.here && !c.video && c.phase !== 'incoming' && c.phase !== 'ended';
  }

  /**
   * Knopf „Video“ im Sprachanruf; supported = Handy ab Stufe 32 (canUse('videoSwitch')). null = kein Knopf, sonst {kind}:
   * request (1:1: fragen), camera (Gruppe: Kamera an, ohne Rückfrage), cancel (meine Anfrage zurückziehen), accept (das
   * Gegenüber fragt gerade – wie „Wechseln“) oder locked mit hint (gesperrt, der Text sagt warum).
   */
  function videoButton(c, supported) {
    if (!supported || !voiceHere(c)) return null;
    if (c.videoRequest === 'sent') return { kind: 'cancel' };
    if (c.videoRequest === 'received') return { kind: 'accept' };
    if (c.canVideo) return { kind: c.group ? 'camera' : 'request' };
    return { kind: 'locked', hint: c.videoHint || null };
  }

  /** Karte „<Name> möchte zu einem Videoanruf wechseln“ (Wechseln / Ablehnen) – nur, wo der Anruf läuft. */
  function requestShown(c, supported) {
    return !!supported && voiceHere(c) && c.videoRequest === 'received';
  }

  /** Ich frage gerade: Vorschau der eigenen Kamera und „Warte auf …“. */
  function waiting(c) {
    return !!c && !c.video && c.videoRequest === 'sent' && c.phase !== 'ended';
  }

  /** Bild bzw. Vorschau hier: im Videoanruf und während meiner Anfrage. */
  function wantsVideo(c) {
    return !!c && (!!c.video || waiting(c));
  }

  /** Darf das eigene Bild hinaus? Erst im Videoanruf und verbunden – während der Anfrage bleibt es Vorschau. */
  function sending(c, sharing) {
    return !!c && !!c.video && c.phase === 'connected' && !!c.profile && (!!c.cameraOn || !!sharing);
  }

  /** Neuer Hinweis vom Handy (abgelehnt, keine Antwort) – einmal anzeigen; null = keiner bzw. schon gezeigt. */
  function newNotice(prev, c) {
    const notice = c?.videoNotice || null;
    if (!notice) return null;
    return !prev || prev.id !== c.id || prev.videoNotice !== notice ? notice : null;
  }

  return Object.freeze({ videoButton, requestShown, waiting, wantsVideo, sending, newNotice });
});
