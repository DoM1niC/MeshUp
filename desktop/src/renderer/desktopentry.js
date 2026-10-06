'use strict';
/* global h, icon, toast */

/*
 * „Im App-Menü anzeigen“ in Einstellungen → Allgemein – nur wenn MeshUp unter Linux als AppImage
 * läuft (Hauptprozess: main/desktopentry.js legt meshup.desktop und die Symbole an bzw. entfernt sie).
 * Das Symbol im Infobereich taugt nicht als einziger Ort: Unter GNOME – wo das Problem auffällt – fehlt
 * der Infobereich ohne Erweiterung. Wie update.js hängt sich der Schalter über das Ereignis
 * „meshup-settings“ ein (nav.js). Texte en/de, Sprache wie in i18n.js.
 */
(() => {
  const api = window.meshupDesktopEntry;
  if (!api) return;

  const TEXTS = {
    en: {
      label: 'Show in app menu',
      hint: 'Adds MeshUp with its icon to the app menu and dock, so you can pin it',
      on: 'MeshUp is now in the app menu',
      off: 'MeshUp was removed from the app menu',
      failed: 'Couldn’t change the app menu entry',
    },
    de: {
      label: 'Im App-Menü anzeigen',
      hint: 'Trägt MeshUp mit Symbol ins App-Menü und Dock ein – so lässt es sich anheften',
      on: 'MeshUp steht jetzt im App-Menü',
      off: 'MeshUp wurde aus dem App-Menü entfernt',
      failed: 'Eintrag im App-Menü ließ sich nicht ändern',
    },
  };
  const { lang = 'en' } = window.MeshI18n || {};
  const texts = Object.hasOwn(TEXTS, lang) ? TEXTS[lang] : TEXTS.en;

  let st = null;

  async function toggle(enabled) {
    try {
      st = await api.set(enabled);
      toast(st.enabled ? texts.on : texts.off);
    } catch {
      toast(texts.failed);
    }
  }

  // Schalter in Einstellungen → Allgemein, unter dem Autostart (nav.js).
  document.addEventListener('meshup-settings', (e) => {
    if (e.detail.page !== 'general' || !st?.available) return;
    e.detail.add({ kind: 'toggle', cls: 'desktop-entry-setting', title: texts.label, sub: texts.hint, checked: !!st.enabled, onChange: (on) => toggle(on) });
  });

  api
    .state()
    .then((initial) => {
      st = initial;
    })
    .catch(() => {});
})();
