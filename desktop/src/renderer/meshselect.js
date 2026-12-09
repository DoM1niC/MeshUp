'use strict';

/**
 * Auswahlfeld im Stil der Menüs statt <select>: Dessen aufgeklappte Liste zeichnet das System – hell, im dunklen Thema
 * kaum lesbar („Neue Community“, Sticker-Ziel). Hier ein Feld wie die Eingabefelder (.field) mit Pfeil, die Liste als
 * .menu mit Haken am gewählten Eintrag, über Dialogen.
 *
 *   const sel = meshSelect({ options: [{ value: '0', label: 'MeshUp' }, …], value: '0', ariaLabel, onChange })
 *   field: false = ohne den Stil der Eingabefelder (.field), etwa wenn className einen eigenen mitbringt
 *   sel.value            gewählter Wert (Text wie bei <select>); setzen ändert die Anzeige, ohne „change“
 *   sel.setOptions(list) neue Einträge (der gewählte bleibt, wenn es ihn noch gibt, sonst der erste)
 *   „change“-Ereignis bzw. onChange(value) bei einer Wahl durch den Nutzer
 *
 * Tastatur wie bei <select>: Pfeile, Enter bzw. Leertaste öffnen; in der Liste Pfeile, Pos1/Ende, Enter wählt,
 * Escape schließt nur die Liste (nicht den Dialog darunter), Tab schließt und geht weiter.
 */
function meshSelect({ options = [], value = null, ariaLabel = '', className = '', field = true, onChange = null } = {}) {
  let opts = [];
  let current = null;
  let menuEl = null;
  const label = h('span', { class: 'mesh-select-label' });
  const btn = h(
    'button',
    { type: 'button', class: `${field ? 'field ' : ''}mesh-select ${className}`.trim(), 'aria-haspopup': 'listbox', 'aria-expanded': 'false', 'aria-label': ariaLabel || null },
    label,
    icon('down', 'mesh-select-chevron'),
  );

  const norm = (list) => list.map((o) => ({ value: String(o.value), label: String(o.label ?? o.value), disabled: !!o.disabled }));
  const paint = () => {
    label.textContent = opts.find((o) => o.value === current)?.label ?? '';
  };
  const setOptions = (list) => {
    opts = norm(list || []);
    if (!opts.some((o) => o.value === current)) current = opts.find((o) => !o.disabled)?.value ?? null;
    paint();
  };

  function close(focusButton) {
    menuEl?.remove();
    menuEl = null;
    btn.setAttribute('aria-expanded', 'false');
    btn.classList.remove('open');
    if (focusButton) btn.focus();
  }

  function choose(v) {
    if (v === current) return;
    current = v;
    paint();
    btn.dispatchEvent(new Event('change'));
    onChange?.(v);
  }

  function keys(e) {
    const items = [...menuEl.querySelectorAll('button:not(:disabled)')];
    const i = items.indexOf(document.activeElement);
    if (e.key === 'Tab') {
      close(false);
      return;
    }
    if (e.key === 'ArrowDown') items[(i + 1) % items.length]?.focus();
    else if (e.key === 'ArrowUp') items[(i - 1 + items.length) % items.length]?.focus();
    else if (e.key === 'Home') items[0]?.focus();
    else if (e.key === 'End') items.at(-1)?.focus();
    else if (e.key === 'Escape') close(true);
    else return;
    e.preventDefault();
    e.stopPropagation();
  }

  function open() {
    closeFloating();
    const items = opts.map((o) => {
      const on = o.value === current;
      return h(
        'button',
        {
          type: 'button',
          role: 'option',
          class: on ? 'selected' : '',
          'aria-selected': String(on),
          disabled: o.disabled,
          onclick: (e) => {
            e.stopPropagation();
            close(true);
            choose(o.value);
          },
        },
        h('span', {}, o.label),
        on ? icon('check', 'mesh-select-check') : null,
      );
    });
    menuEl = h('div', { class: 'menu select-menu', role: 'listbox', 'aria-label': ariaLabel || null, onkeydown: keys }, items);
    placeNear(menuEl, btn, false);
    // So breit wie das Feld und bündig darunter (placeNear mittelt sonst).
    const r = btn.getBoundingClientRect();
    menuEl.style.minWidth = `${Math.round(r.width)}px`;
    menuEl.style.left = `${Math.round(Math.max(8, Math.min(r.left, window.innerWidth - menuEl.offsetWidth - 8)))}px`;
    menuEl.style.transformOrigin = `${Math.round(r.width / 2)}px 0`;
    btn.setAttribute('aria-expanded', 'true');
    btn.classList.add('open');
    (items.find((b) => b.classList.contains('selected')) || items.find((b) => !b.disabled))?.focus();
  }

  // stopPropagation: Der Klick liefe sonst bis zum Dokument, und das schließt alle Menüs – auch das eben geöffnete.
  btn.addEventListener('click', (e) => {
    e.stopPropagation();
    if (menuEl?.isConnected) close(true);
    else open();
  });
  btn.addEventListener('keydown', (e) => {
    if (!['ArrowDown', 'ArrowUp', 'Enter', ' '].includes(e.key)) return;
    e.preventDefault();
    e.stopPropagation();
    open();
  });

  Object.defineProperty(btn, 'value', {
    get: () => current ?? '',
    set: (v) => {
      const s = String(v);
      if (opts.some((o) => o.value === s)) {
        current = s;
        paint();
      }
    },
  });
  btn.setOptions = setOptions;
  setOptions(options);
  if (value != null) btn.value = value;
  return btn;
}
