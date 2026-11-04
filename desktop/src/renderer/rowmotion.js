'use strict';

/**
 * Bewegung im Verlauf wie in der App (ChatScreen: animateItem, MessageItem: vanishing, AnimatedContent beim Löschen):
 *
 * - Gleiten (FLIP): Vor dem Umbau der Liste merkt sich [measure] die Oberkante der sichtbaren Zeilen; [glide] lässt danach
 *   jede verschobene Zeile von dort an ihren neuen Platz gleiten – beim Senden, Empfangen und Löschen. Ohne das sprang der
 *   Verlauf, wenn unten eine Blase dazukam oder die Zeit unter der vorigen wegfiel.
 * - Verschwinden („für mich gelöscht“): Sichtbare Zeilen, die aus der Liste fallen, bleiben kurz als Geist stehen, schrumpfen
 *   zur Seite des Absenders und verblassen; danach klappt ihre Höhe zu, die übrigen rücken weich nach ([ghosts], [vanish]).
 * - „Für alle gelöscht“: Die Blase verblasst und schrumpft, dann blendet „Diese Nachricht wurde gelöscht“ ein ([swapOut],
 *   [swapIn]).
 *
 * Reine Hilfen ohne Zustand der Oberfläche; ohne Bewegung (MeshMotion.enabled) tun sie nichts. In Node prüfbar (lageplan).
 */
(function () {
  /** Dauer: Schrumpfen bzw. Verblassen, Zuklappen der Lücke, Gleiten der übrigen. */
  const DUR = Object.freeze({ vanish: 200, collapse: 180, glide: 260, swapOut: 140, swapIn: 220 });
  const EASE = 'cubic-bezier(0.2, 0, 0, 1)';
  const EASE_IN = 'cubic-bezier(0.3, 0, 1, 1)';
  /** Zeilen, die nie als Geist bleiben (Ladekreis, Platzhalter, Tipp-Anzeige). */
  const NO_GHOST = new Set(['load-more', 'skeleton', 'typing']);

  const enabled = () => typeof MeshMotion === 'undefined' || MeshMotion.enabled();

  /** Oberkanten der Kinder von box, die im sichtbaren Bereich liegen (etwas Rand dazu): Element → px. */
  function measure(box) {
    const tops = new Map();
    if (!enabled() || !box) return tops;
    const view = box.getBoundingClientRect();
    for (const el of box.children) {
      const r = el.getBoundingClientRect();
      if (r.bottom < view.top - 40 || r.top > view.bottom + 40) continue;
      tops.set(el, r.top);
    }
    return tops;
  }

  /**
   * Verschobene Zeilen gleiten von ihrer alten Oberkante (before) an den neuen Platz. Neue (ohne alten Platz) und weit
   * gesprungene (mehr als eine Bildschirmhöhe – etwa nach „Ältere laden“) bleiben, wie sie sind.
   */
  function glide(box, before) {
    if (!enabled() || !before?.size) return;
    const view = box.getBoundingClientRect();
    const moves = [];
    for (const [el, old] of before) {
      if (!el.isConnected || el.parentNode !== box || el._ghost) continue;
      const dy = old - el.getBoundingClientRect().top;
      if (Math.abs(dy) < 1 || Math.abs(dy) > view.height) continue;
      moves.push([el, dy]);
    }
    for (const [el, dy] of moves) {
      el._glide?.cancel();
      el._glide = el.animate([{ transform: `translateY(${dy}px)` }, { transform: 'none' }], { duration: DUR.glide, easing: EASE });
    }
  }

  /**
   * Geister: Elemente, die in box stehen, aber nicht mehr in der neuen Liste (keep) sind, und noch zu sehen waren (before)
   * bzw. schon verschwinden (_ghost). Liefert die neue Liste mit ihnen an ihrer alten Stelle (vor dem nächsten bleibenden
   * Nachbarn) und die Geister, die neu zu verschwinden beginnen.
   */
  function ghosts(box, out, keep, before) {
    if (!enabled()) return { list: out, fresh: [] };
    const children = [...box.children];
    const fresh = [];
    const stay = new Map(); // Geist → nächster bleibender Nachbar (oder null = ans Ende)
    for (let i = 0; i < children.length; i++) {
      const el = children[i];
      if (keep.has(el)) continue;
      const already = !!el._ghost;
      if (!already && (!before.has(el) || NO_GHOST.has(el._key))) continue;
      let next = null;
      for (let j = i + 1; j < children.length; j++) {
        if (keep.has(children[j])) {
          next = children[j];
          break;
        }
      }
      stay.set(el, next);
      if (!already) fresh.push(el);
    }
    if (!stay.size) return { list: out, fresh };
    const list = [];
    const byNext = new Map();
    for (const [g, next] of stay) {
      if (!byNext.has(next)) byNext.set(next, []);
      byNext.get(next).push(g);
    }
    for (const el of out) {
      for (const g of byNext.get(el) || []) list.push(g);
      list.push(el);
    }
    for (const g of byNext.get(null) || []) list.push(g);
    return { list, fresh };
  }

  /**
   * Geist verschwinden lassen: schrumpfen zur Seite des Absenders und verblassen, dann die Höhe zuklappen und entfernen.
   * Klicks und Fokus gehen nicht mehr hinein.
   */
  function vanish(el) {
    if (el._ghost) return;
    el._ghost = true;
    el.inert = true;
    el.classList.add('vanishing');
    const origin = el.classList.contains('out') ? 'right center' : 'left center';
    el.style.transformOrigin = origin;
    el._glide?.cancel();
    const fade = el.animate([{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'scale(0.82)' }], {
      duration: DUR.vanish,
      easing: EASE_IN,
      fill: 'forwards',
    });
    const remove = () => el.remove();
    fade.finished.then(() => {
      if (!el.isConnected) return;
      const h = el.getBoundingClientRect().height;
      el.style.overflow = 'hidden';
      const close = el.animate(
        [
          { height: `${h}px`, marginTop: getComputedStyle(el).marginTop, marginBottom: getComputedStyle(el).marginBottom },
          { height: '0px', marginTop: '0px', marginBottom: '0px' },
        ],
        { duration: DUR.collapse, easing: EASE, fill: 'forwards' },
      );
      close.finished.then(remove, remove);
    }, remove);
  }

  /** „Für alle gelöscht“, Teil 1: die bisherige Blase verblasst und schrumpft; done() danach (auch abgebrochen). */
  function swapOut(el, done) {
    const target = el.querySelector('.msg-body') || el;
    target.style.transformOrigin = el.classList.contains('out') ? 'right center' : 'left center';
    const a = target.animate([{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'scale(0.85)' }], {
      duration: DUR.swapOut,
      easing: EASE_IN,
      fill: 'forwards',
    });
    el._swap = a;
    a.finished.then(() => done(true), () => done(false));
    return a;
  }

  /** „Für alle gelöscht“, Teil 2: „Diese Nachricht wurde gelöscht“ blendet ein und wächst auf. */
  function swapIn(el) {
    const target = el.querySelector('.msg-body') || el;
    target.style.transformOrigin = el.classList.contains('out') ? 'right center' : 'left center';
    return target.animate([{ opacity: 0, transform: 'scale(0.9)' }, { opacity: 1, transform: 'none' }], { duration: DUR.swapIn, easing: EASE });
  }

  const api = Object.freeze({ DUR, enabled, measure, glide, ghosts, vanish, swapOut, swapIn });
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  else window.MeshRowMotion = api;
})();
