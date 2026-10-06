'use strict';
/* global floatTop, h, icon, toast */

/*
 * „Im App-Menü anzeigen“ im ⋮-Menü – nur wenn MeshUp unter Linux als AppImage läuft (Hauptprozess:
 * main/desktopentry.js legt meshup.desktop und die Symbole an bzw. entfernt sie). Eine eigene
 * Einstellungsseite gibt es nicht; im ⋮-Menü stehen schon Version und Updates. Das Symbol im
 * Infobereich taugt nicht als einziger Ort: Unter GNOME – wo das Problem auffällt – fehlt der
 * Infobereich ohne Erweiterung. Wie update.js hängt sich der Eintrag per MutationObserver in das
 * Menü aus app.js. Texte en/de, Sprache wie in i18n.js.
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

  /** Ergänzt das ⋮-Menü aus app.js (erkennbar an .menu-info) um den Schalter – vor „Entkoppeln“. */
  function extendMenu(menu) {
    if (!st?.available || !menu.querySelector('.menu-info') || menu.querySelector('.desktop-entry-menu')) return;
    const item = h(
      'button',
      {
        class: 'desktop-entry-menu',
        role: 'menuitemcheckbox',
        'aria-checked': st.enabled ? 'true' : 'false',
        title: texts.hint,
        onclick: () => {
          menu.remove();
          toggle(!st.enabled);
        },
      },
      h('span', {}, texts.label),
      icon('check'),
    );
    menu.insertBefore(item, menu.querySelector('button.danger'));
    // app.js hat das Menü schon platziert; mit der neuen Zeile darf es nicht aus dem Fenster ragen (Höhe ohne laufende
    // Einblend-Animation).
    const top = parseFloat(menu.style.top) || 0;
    if (top + menu.offsetHeight > window.innerHeight - 8) menu.style.top = `${Math.max(floatTop(), window.innerHeight - 8 - menu.offsetHeight)}px`;
  }

  new MutationObserver((records) => {
    for (const record of records) {
      for (const node of record.addedNodes) if (node instanceof HTMLElement && node.classList.contains('menu')) extendMenu(node);
    }
  }).observe(document.body, { childList: true });

  // Derselbe Schalter in Einstellungen → Hilfe und Info (nav.js).
  document.addEventListener('meshup-settings', (e) => {
    if (e.detail.page !== 'help' || !st?.available) return;
    e.detail.add({ kind: 'toggle', cls: 'desktop-entry-setting', title: texts.label, sub: texts.hint, checked: !!st.enabled, onChange: (on) => toggle(on) });
  });

  api
    .state()
    .then((initial) => {
      st = initial;
    })
    .catch(() => {});
})();
