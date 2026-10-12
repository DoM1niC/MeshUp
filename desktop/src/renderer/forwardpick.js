'use strict';

/*
 * Auswahl „Weiterleiten an …“ (forwardDialog in actions.js) ab Stufe 38 wie in der App (ForwardScreen,
 * ChatTargets.contactedFirst): oben „Zuletzt kontaktiert“ (Chats, in die man zuletzt selbst geschrieben bzw. angerufen hat),
 * darunter „Weitere Chats“ nach letzter Aktivität. Kontakte ohne Chat – MeshUp-Kontakte und Kontakte im Netz – stehen nur
 * beim Suchen da (Abschnitte mit searchOnly); ohne Suche sagt ein Hinweis unter der Liste, dass die Suche sie findet.
 *
 * Das Handy ordnet und sucht („forwardTargets“ mit layout: 'contacted'); hier steht nur, was der Computer fragt und was er
 * davon zeigt. „Neuer Chat“ (panels.js, loadNetTargets) fragt weiter ohne layout – er braucht die Netz-Abschnitte von
 * Stufe 15 mit allen Kontakten im Netz.
 *
 * Läuft in der Oberfläche (window.MeshForwardPick) und unter Node (test/forwardpick.test.js).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshForwardPick = api;
})(globalThis, () => {
  /** Wert von layout an „forwardTargets“ (DesktopProtocol.LAYOUT_CONTACTED). */
  const LAYOUT = 'contacted';

  /**
   * Anfrage „forwardTargets“: query wie bisher, for (etwa 'storyShare', Stufe 23) nur wenn gesetzt, layout nur mit
   * contacted – also nur, wenn das Handy Stufe 38 kann und die Auswahl keine eigene Art hat (for).
   */
  function request(query, { targetsFor = null, contacted = false } = {}) {
    const r = { query: String(query ?? '') };
    if (targetsFor) r.for = targetsFor;
    else if (contacted) r.layout = LAYOUT;
    return r;
  }

  /**
   * Was die Liste zeigt – aus der Antwort r des Handys und der Suche query:
   *  - sections: ohne Suche ohne die Abschnitte nur für die Suche (searchOnly), leere fallen weg
   *  - hint: „Kontakte ohne Chat … findest du über die Suche“ – nur mit contacted, ohne Suche und wenn das Handy solche Ziele
   *    kennt (searchHint) bzw. sie mitschickt
   *  - loading: Netz, dessen Kontaktliste noch kommt – mit contacted nur beim Suchen (wie die App), sonst wie bisher
   */
  function view(r, query, contacted) {
    const searching = String(query ?? '').trim() !== '';
    const all = Array.isArray(r?.sections) ? r.sections : [];
    const sections = all.filter((sec) => (searching || !contacted || !sec.searchOnly) && (sec.targets || []).length > 0);
    const hidden = all.some((sec) => sec.searchOnly && (sec.targets || []).length > 0);
    const hint = !!contacted && !searching && (r?.searchHint === true || hidden);
    const loading = r?.loading && (searching || !contacted) ? r.loading : null;
    return { sections, hint, loading };
  }

  return Object.freeze({ LAYOUT, request, view });
});
