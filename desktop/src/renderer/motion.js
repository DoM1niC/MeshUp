'use strict';
/* global floatTop, MeshI18n */

/*
 * Bewegung der Oberfläche wie bei WhatsApp Web: kurze, dezente Übergänge (nur transform und opacity) statt hartem
 * Umschalten. Hier liegen Schalter und Hilfen, die app.js, panels.js & Co. benutzen:
 *
 *  - Ein- und Ausblenden: Hereinkommendes animiert CSS (style.css, nur bei :root:not(.no-motion)); Weggehendes animiert
 *    leave() erst aus und nimmt es dann aus dem DOM. Solange es geht, trägt es .leaving, ist inert und hat keine id
 *    mehr – Abfragen nach dem offenen Menü bzw. Dialog finden es so nicht mehr (Umschalter wie ⋮ bleiben verlässlich).
 *  - Dialoge, Menüs, Vollbild & Co. bekommen beim Einhängen in <body> ein remove(), das erst ausblendet – die vielen
 *    Stellen, die overlay.remove() rufen, müssen davon nichts wissen.
 *  - show()/hide() für Elemente mit hidden (Hinweis unten, „Nach unten“, Sendekarte): erst ausblenden, dann hidden.
 *  - flip(): Einträge, die sich verschoben haben (Chatliste), gleiten von der alten an die neue Stelle.
 *  - Dialoge (Modals – Rückfragen, Auswahl, Vollbild, Status, Senden-Vorschau): Abdunkeln blendet ein und aus, der
 *    Inhalt wächst kurz von 0,96 auf 1. Solange einer offen ist, ist die Oberfläche darunter gesperrt (inert: kein
 *    Fokus, kein Klick, kein Scrollen); der Fokus geht hinein und beim Schließen zurück zu dem, was ihn geöffnet hat.
 *
 * Ohne Bewegung (System: prefers-reduced-motion, oder im Menü ⋮ „Animationen“ aus) trägt <html> die Klasse
 * .no-motion: nichts wird animiert, Weggehendes verschwindet sofort.
 */
(() => {
  const STORE = 'motion';
  const reduce = window.matchMedia('(prefers-reduced-motion: reduce)');
  /** Dauern in ms – dieselben wie --motion-* in style.css. */
  const DUR = { fast: 120, base: 180, slow: 240 };
  /** Wie Material 3 bzw. WhatsApp: schnell los, weich aus; zum Ausblenden umgekehrt. */
  const EASE = 'cubic-bezier(0.2, 0, 0, 1)';
  const EASE_IN = 'cubic-bezier(0.3, 0, 1, 1)';
  const removeNow = Element.prototype.remove;

  function userEnabled() {
    try {
      return localStorage.getItem(STORE) !== 'off';
    } catch {
      return true;
    }
  }

  /** Wird gerade animiert? Nur wenn weder das System noch der Schalter im Menü es abstellen. */
  function enabled() {
    return !reduce.matches && userEnabled();
  }

  function apply() {
    document.documentElement.classList.toggle('no-motion', !enabled());
  }

  function setEnabled(on) {
    try {
      if (on) localStorage.removeItem(STORE);
      else localStorage.setItem(STORE, 'off');
    } catch {
      // gesperrt – dann nur bis zum Neuladen
    }
    apply();
  }

  /** Ausblenden je nach Art des Elements (Keyframes für Element.animate). */
  function exitFrames(el) {
    const c = el.classList;
    if (c.contains('send-dialog')) return [{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'scale(0.98)' }];
    if (c.contains('panel')) return [{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'translateX(24px)' }];
    if (c.contains('toast')) return [{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'translateY(8px)' }];
    if (c.contains('reply-bar') || c.contains('sending-card')) return [{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'translateY(6px)' }];
    if (c.contains('to-bottom') || c.contains('badge')) return [{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'scale(0.6)' }];
    if (c.contains('menu') || c.contains('popover') || c.contains('emoji-panel')) return [{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'scale(0.97)' }];
    return [{ opacity: 1 }, { opacity: 0 }];
  }

  /** Inhalt eines Dialogs (Dialog, Status, Vollbild, Hinweis im Browser): schrumpft beim Ausblenden ein wenig mit. */
  function innerExit(el) {
    if (!el.matches('.overlay, .story-viewer, .viewer, .web-cover, .sos-overlay')) return null;
    const inner = el.querySelector(':scope > .dialog, :scope > .sv-frame, :scope > .v-body, :scope > .web-cover-card, :scope > .sos-dialog');
    return inner ? inner.animate([{ transform: 'none' }, { transform: 'scale(0.96)' }], { duration: DUR.fast, easing: EASE_IN, fill: 'forwards' }) : null;
  }

  /**
   * Erst ausblenden, dann entfernen. Kehrt sofort zurück; done() läuft, wenn es weg ist. Ohne Bewegung (oder nicht im
   * Dokument) sofort. Mehrfach aufgerufen zählt nur der erste Aufruf.
   */
  function leave(el, done = null) {
    if (!el) return;
    if (el.classList.contains('leaving')) return;
    const modal = isModal(el);
    if (!enabled() || !el.isConnected) {
      removeNow.call(el);
      if (modal) modalClosed(el);
      done?.();
      return;
    }
    el.classList.add('leaving');
    el.inert = true;
    // Auch per Skript ausgelöste Klicks lösen in einem gehenden Menü oder Dialog nichts mehr aus (kein Doppelklick).
    el.addEventListener('click', (e) => {
      e.stopImmediatePropagation();
      e.preventDefault();
    }, true);
    // Wer nach dem offenen Element sucht (getElementById, #panel …), findet das gehende nicht mehr.
    if (el.id) {
      el.dataset.leftId = el.id;
      el.removeAttribute('id');
    }
    // Ein Dialog gibt Oberfläche und Fokus schon beim Ausblenden zurück.
    if (modal) modalClosed(el);
    innerExit(el);
    const a = el.animate(exitFrames(el), { duration: DUR.fast, easing: EASE_IN, fill: 'forwards' });
    const finish = () => {
      removeNow.call(el);
      done?.();
    };
    a.finished.then(finish, finish);
  }

  /** remove() des Elements blendet erst aus (Dialoge, Menüs …); die echte Entfernung macht leave(). */
  function animateRemoval(el) {
    if (Object.hasOwn(el, 'remove')) return;
    Object.defineProperty(el, 'remove', { configurable: true, value: () => leave(el) });
  }

  /** Element mit hidden einblenden (kurz animiert, wenn es verborgen war); blendet es gerade aus, läuft das rückwärts. */
  function show(el, frames = null) {
    if (!el) return;
    const leaving = el._motion;
    if (leaving) {
      el._motion = null;
      // Noch sichtbar: Ausblenden rückwärts laufen lassen. Schon verborgen (von außen): neu einblenden.
      if (!el.hidden) {
        leaving.reverse();
        leaving.finished.then(() => leaving.cancel(), () => {});
        return;
      }
      leaving.cancel();
    }
    if (!el.hidden) return;
    el.hidden = false;
    if (enabled()) el.animate(frames || [...exitFrames(el)].reverse(), { duration: DUR.base, easing: EASE });
  }

  /** Element mit hidden ausblenden: erst animiert, dann hidden (sofort ohne Bewegung). done() danach. */
  function hide(el, done = null) {
    if (!el || el.hidden || el._motion) return;
    if (!enabled() || !el.isConnected) {
      el.hidden = true;
      done?.();
      return;
    }
    const a = el.animate(exitFrames(el), { duration: DUR.fast, easing: EASE_IN, fill: 'forwards' });
    el._motion = a;
    a.finished.then(
      () => {
        if (el._motion !== a) return;
        el._motion = null;
        el.hidden = true;
        a.cancel();
        done?.();
      },
      () => {},
    );
  }

  /** Einblenden per Element.animate (für Elemente, die per Code hinzukommen – neue Nachricht, neue Zeile). */
  function enter(el, frames, duration = DUR.base, delay = 0) {
    if (!el || !enabled()) return null;
    return el.animate(frames, { duration, delay, easing: EASE, fill: delay ? 'backwards' : 'none' });
  }

  /**
   * Verschobene Einträge gleiten an ihre neue Stelle (FLIP): before = Element → alte Oberkante (vor der Änderung
   * gemessen). Nur, was im sichtbaren Bereich von [viewport] liegt; Neue blenden ein.
   */
  function flip(items, before, viewport) {
    if (!enabled() || !before.size) return;
    // Erst alles messen, dann animieren – sonst erzwänge jede neue Animation ein eigenes Layout.
    const box = viewport.getBoundingClientRect();
    const rects = items.map((el) => el.getBoundingClientRect());
    items.forEach((el, i) => {
      const { top, height } = rects[i];
      if (top > box.bottom + 80 || top < box.top - 160) return;
      const old = before.get(el);
      const dy = old === undefined ? 0 : old - top;
      if (old !== undefined && Math.abs(dy) < 1) return;
      el._flip?.cancel();
      // Neu oder weit gesprungen (ein Chat rückt mit neuer Nachricht nach oben): blendet an seinem neuen Platz ein, statt
      // quer über die anderen zu fliegen – wie bei WhatsApp. Die übrigen gleiten um eine Zeile.
      if (old === undefined || Math.abs(dy) > height * 1.5) {
        el._flip = el.animate([{ opacity: 0, transform: 'translateY(-8px)' }, { opacity: 1, transform: 'none' }], { duration: DUR.slow, easing: EASE });
        return;
      }
      el._flip = el.animate([{ transform: `translateY(${dy}px)` }, { transform: 'none' }], { duration: DUR.slow, easing: EASE });
    });
  }

  // ---------------------------------------------------------------- Dialoge (Modals)

  /** Dialoge, die die Oberfläche darunter sperren und den Fokus übernehmen (direkt in <body>). */
  const MODALS = '.overlay, .viewer, .story-viewer, .send-dialog, .web-cover';
  /** Kurzlebiges, das nie Auslöser eines Dialogs ist: Ein Menüeintrag verschwindet mit seinem Menü. */
  const TRANSIENT = '.menu, .popover, .emoji-panel, .emoji-suggest, .leaving';
  /** Zuletzt fokussierte Elemente (neuestes zuletzt) – daraus der Auslöser eines Dialogs. */
  const focusTrail = [];
  document.addEventListener(
    'focusin',
    (e) => {
      if (!(e.target instanceof HTMLElement)) return;
      const i = focusTrail.indexOf(e.target);
      if (i >= 0) focusTrail.splice(i, 1);
      focusTrail.push(e.target);
      if (focusTrail.length > 12) focusTrail.shift();
    },
    true,
  );

  function isModal(el) {
    return el.parentNode === document.body && el.matches(MODALS);
  }

  /** Oberfläche darunter sperren, solange ein Dialog offen ist (einer, der gerade ausblendet, zählt nicht mehr). */
  function syncInert() {
    const root = document.getElementById('root');
    if (!root) return;
    const open = [...document.body.children].some((el) => el.matches(MODALS) && !el.classList.contains('leaving'));
    if (root.inert !== open) root.inert = open;
  }

  /** Wer den Dialog geöffnet hat: das zuletzt fokussierte Element außerhalb von ihm (Menüeinträge übersprungen). */
  function openerOf(modal) {
    for (let i = focusTrail.length - 1; i >= 0; i--) {
      const el = focusTrail[i];
      if (el.isConnected && !modal.contains(el) && !el.closest(TRANSIENT)) return el;
    }
    return null;
  }

  /**
   * Neuer Dialog: Oberfläche darunter sperren, Fokus hinein – ins erste Feld, sonst auf den ersten Knopf unten (bei
   * Rückfragen „Abbrechen“), sonst auf den Dialog selbst. Status und Vollbild bekommen ihn auf der Fläche (ein Feld dort
   * hielte den Status an). Hat der Dialog den Fokus schon selbst gesetzt, bleibt es dabei.
   */
  function modalOpened(modal) {
    modal._opener = openerOf(modal);
    syncInert();
    if (modal.contains(document.activeElement)) return;
    let target = null;
    if (!modal.matches('.story-viewer, .viewer')) {
      target = modal.querySelector('input:not([type="hidden"]):not([disabled]), textarea:not([disabled]), select:not([disabled])') || modal.querySelector('.buttons button:not([disabled])');
    }
    target ||= modal.querySelector(':scope > .dialog, :scope > [role="dialog"], :scope > .web-cover-card') || modal;
    if (!target.matches('input, textarea, select, button, a[href], [tabindex]')) target.tabIndex = -1;
    target.focus({ preventScroll: true });
  }

  /** Dialog geht: Oberfläche wieder frei, Fokus zurück zum Auslöser (sofern er noch da ist und nichts anderes ihn hat). */
  function modalClosed(modal) {
    syncInert();
    const opener = modal._opener;
    const active = document.activeElement;
    if (!opener?.isConnected || opener.closest('[inert]')) return;
    if (!active || active === document.body || modal.contains(active)) opener.focus({ preventScroll: true });
  }

  // Dialoge, Vollbild, Menüs, Reaktionen, die schwebende Emoji-Auswahl und die Hinweise im Browser hängen direkt in <body>:
  // ihr remove() blendet aus; Dialoge sperren dazu die Oberfläche und übernehmen den Fokus.
  const LAYERS = '.overlay, .viewer, .send-dialog, .story-viewer, .menu, .popover, .emoji-panel, .web-cover, .web-notify';
  new MutationObserver((records) => {
    for (const r of records) {
      for (const n of r.addedNodes) {
        if (!(n instanceof HTMLElement) || !n.matches(LAYERS)) continue;
        animateRemoval(n);
        if (n.matches(MODALS)) modalOpened(n);
      }
      // Auf anderem Weg entfernt (etwa beim Neuaufbau): die Sperre trotzdem nachziehen.
      if (r.removedNodes.length) syncInert();
    }
  }).observe(document.body, { childList: true });

  reduce.addEventListener('change', apply);
  apply();

  /** Schalter „Animationen“ im Menü ⋮ (wie der App-Menü-Eintrag aus desktopentry.js: vor „Entkoppeln“). */
  function extendMenu(menu) {
    if (!menu.querySelector('.menu-info') || menu.querySelector('.motion-menu')) return;
    const { t } = MeshI18n;
    const on = userEnabled();
    const item = document.createElement('button');
    item.className = 'motion-menu';
    item.setAttribute('role', 'menuitemcheckbox');
    item.setAttribute('aria-checked', String(on && !reduce.matches));
    // Stellt das System Bewegung ab (weniger Bewegung), gilt das – der Schalter ist dann gesperrt.
    item.disabled = reduce.matches;
    item.title = reduce.matches ? t('motion_system_off') : t('motion_hint');
    const label = document.createElement('span');
    label.textContent = t('motion');
    const state = document.createElement('span');
    state.className = 'motion-state';
    state.textContent = on && !reduce.matches ? t('on') : t('off');
    item.append(label, state);
    item.onclick = () => {
      // Erst umschalten: Ausgeschaltet verschwindet schon das Menü ohne Animation.
      setEnabled(!on);
      menu.remove();
    };
    menu.insertBefore(item, menu.querySelector('button.danger'));
    // Das Menü steht schon; mit der neuen Zeile darf es nicht aus dem Fenster ragen (Höhe ohne laufende Animation).
    const top = parseFloat(menu.style.top) || 0;
    if (top + menu.offsetHeight > window.innerHeight - 8) menu.style.top = `${Math.max(floatTop(), window.innerHeight - 8 - menu.offsetHeight)}px`;
  }

  new MutationObserver((records) => {
    for (const r of records) for (const n of r.addedNodes) if (n instanceof HTMLElement && n.classList.contains('menu')) extendMenu(n);
  }).observe(document.body, { childList: true });

  // Derselbe Schalter in Einstellungen → Chats (nav.js).
  document.addEventListener('meshup-settings', (e) => {
    if (e.detail.page !== 'chats') return;
    const { t } = MeshI18n;
    e.detail.add({
      kind: 'toggle',
      cls: 'motion-setting',
      title: t('motion'),
      sub: reduce.matches ? t('motion_system_off') : t('motion_hint'),
      checked: userEnabled() && !reduce.matches,
      disabled: reduce.matches,
      onChange: (on) => setEnabled(on),
    });
  });

  window.MeshMotion = Object.freeze({ DUR, EASE, EASE_IN, enabled, userEnabled, setEnabled, leave, animateRemoval, show, hide, enter, flip });
})();
