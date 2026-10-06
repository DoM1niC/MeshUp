'use strict';
/* global renderSidebar, toast */

/*
 * „Beim Anmelden starten“ und „Im Infobereich starten“ (macOS: „Im Hintergrund starten“), beide Standard an, in
 * Einstellungen → Allgemein (Hauptprozess:
 * main/autostart.js – unter Linux die Datei in ~/.config/autostart, unter Windows und macOS das Anmeldeobjekt).
 * Wie desktopentry.js hängt sich der Schalter über das Ereignis „meshup-settings“ ein (nav.js); im Browser gibt
 * es window.meshupAutostart nicht, dann bleibt alles weg. Texte en/de, Sprache wie in i18n.js.
 */
(() => {
  const api = window.meshupAutostart;
  if (!api) return;

  const TEXTS = {
    en: {
      label: 'Start at login',
      hint: 'MeshUp starts by itself when you sign in to this computer',
      background: 'Start in the notification area',
      backgroundMac: 'Start in the background',
      backgroundHint: 'At login only the icon in the notification area appears, the window stays closed',
      backgroundHintMac: 'At login the window stays closed – open MeshUp from the Dock',
      backgroundNoTray: 'Only possible with an icon in the notification area',
      on: 'MeshUp now starts when you sign in',
      off: 'MeshUp no longer starts when you sign in',
      foreign: 'There is already an autostart entry for MeshUp that wasn’t made here – change it in your system settings',
      approval: 'Allow MeshUp in System Settings → General → Login Items',
      failed: 'Couldn’t change autostart',
    },
    de: {
      label: 'Beim Anmelden starten',
      hint: 'MeshUp startet von selbst, wenn du dich an diesem Computer anmeldest',
      background: 'Im Infobereich starten',
      backgroundMac: 'Im Hintergrund starten',
      backgroundHint: 'Beim Anmelden erscheint nur das Symbol im Infobereich, das Fenster bleibt zu',
      backgroundHintMac: 'Beim Anmelden bleibt das Fenster zu – MeshUp öffnest du über das Dock',
      backgroundNoTray: 'Geht nur mit Symbol im Infobereich',
      on: 'MeshUp startet jetzt beim Anmelden',
      off: 'MeshUp startet nicht mehr beim Anmelden',
      foreign: 'Es gibt schon einen Autostart-Eintrag für MeshUp, der nicht von hier stammt – ändere ihn in den Systemeinstellungen',
      approval: 'Erlaube MeshUp in den Systemeinstellungen unter Allgemein → Anmeldeobjekte',
      failed: 'Autostart ließ sich nicht ändern',
    },
  };
  const { lang = 'en' } = window.MeshI18n || {};
  const texts = Object.hasOwn(TEXTS, lang) ? TEXTS[lang] : TEXTS.en;
  const mac = /Mac/.test(navigator.platform);

  let st = null;

  async function toggle(enabled) {
    try {
      st = await api.set(enabled);
      if (st.foreign) toast(texts.foreign);
      else if (st.enabled !== enabled) toast(texts.failed);
      else if (enabled && st.approval) toast(texts.approval);
      else toast(st.enabled ? texts.on : texts.off);
    } catch {
      toast(texts.failed);
    }
  }

  async function setBackground(on) {
    try {
      st = await api.setBackground(on);
    } catch {
      toast(texts.failed);
    }
  }

  // Beim Öffnen der Seite frisch beim System nachfragen – der Eintrag lässt sich auch dort entfernen.
  // Höchstens alle paar Sekunden: Die Seite wird bei jeder Änderung der Seitenleiste neu gezeichnet.
  let refreshed = 0;
  function refresh() {
    if (Date.now() - refreshed < 3000) return;
    refreshed = Date.now();
    api
      .state()
      .then((fresh) => {
        const changed = JSON.stringify(fresh) !== JSON.stringify(st);
        st = fresh;
        if (changed && typeof renderSidebar === 'function') renderSidebar();
      })
      .catch(() => {});
  }

  // Schalter in Einstellungen → Allgemein (nav.js).
  document.addEventListener('meshup-settings', (e) => {
    if (e.detail.page !== 'general') return;
    if (!e.detail.probe) refresh();
    if (!st?.available) return;
    e.detail.add({ kind: 'toggle', cls: 'autostart-setting', title: texts.label, sub: texts.hint, checked: !!st.enabled, onChange: (on) => toggle(on) });
    const hint = !st.canHide ? texts.backgroundNoTray : mac ? texts.backgroundHintMac : texts.backgroundHint;
    e.detail.add({
      kind: 'toggle',
      cls: 'autostart-background-setting',
      title: mac ? texts.backgroundMac : texts.background,
      sub: hint,
      checked: !!st.background && !!st.canHide,
      disabled: !st.enabled || !st.canHide,
      onChange: (on) => setBackground(on),
    });
  });

  api
    .state()
    .then((initial) => {
      st = initial;
    })
    .catch(() => {});
})();
