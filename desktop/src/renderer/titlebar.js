'use strict';

/*
 * Eigene Titelleiste am Computer (nicht im Browser): Logo, „MeshUp“, das verbundene Handy als Pille und runde Knöpfe
 * zum Minimieren, Maximieren und Schließen – in den Farben des Designs (style.css, --rail) statt der Leiste des Systems.
 * Das Fenster ist dafür rahmenlos (titleBarStyle „hidden“, main/main.js), gezogen wird an der Leiste
 * (-webkit-app-region). Am Mac zeichnet das System die Ampelknöpfe links – dort nur Platz dafür.
 */
(function () {
  const win = window.meshupWindow;
  const api = window.meshup;
  const bar = document.getElementById('titlebar');
  if (!win || !api || !bar) return;
  const { t } = window.MeshI18n;
  const mac = win.platform === 'darwin';

  const PATHS = {
    minimize: 'M5 11h14v2H5z',
    maximize: 'M5 5h14v14H5V5zm2 2v10h10V7H7z',
    restore: 'M8 4h12v12h-2V6H8V4zM4 8h12v12H4V8zm2 2v8h8v-8H6z',
    close: 'M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z',
  };
  const NS = 'http://www.w3.org/2000/svg';
  const svg = (d) => {
    const s = document.createElementNS(NS, 'svg');
    s.setAttribute('viewBox', '0 0 24 24');
    s.setAttribute('aria-hidden', 'true');
    const p = document.createElementNS(NS, 'path');
    p.setAttribute('d', d);
    s.append(p);
    return s;
  };
  const el = (tag, cls, ...children) => {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    e.append(...children.filter(Boolean));
    return e;
  };
  const button = (cls, label, d, onClick) => {
    const b = el('button', `tb-btn ${cls}`, svg(d));
    b.type = 'button';
    b.title = label;
    b.setAttribute('aria-label', label);
    b.addEventListener('click', onClick);
    return b;
  };

  const logo = document.querySelector('#boot .boot-logo')?.cloneNode(true);
  logo?.setAttribute('class', 'tb-logo');
  const phone = el('span', 'tb-phone', el('i', 'tb-dot'), el('span', 'tb-phone-name'));
  const max = button('tb-max', t('window_maximize'), PATHS.maximize, () => win.toggleMaximize());
  bar.append(logo, el('span', 'tb-name', 'MeshUp'), phone, el('span', 'tb-space'));
  if (!mac) {
    bar.append(
      el(
        'span',
        'tb-btns',
        button('tb-min', t('window_minimize'), PATHS.minimize, () => win.minimize()),
        max,
        button('tb-close', t('close'), PATHS.close, () => win.close()),
      ),
    );
  }
  bar.classList.toggle('mac', mac);
  bar.hidden = false;
  document.body.classList.add('has-titlebar');

  function maximized(on) {
    max.replaceChildren(svg(on ? PATHS.restore : PATHS.maximize));
    max.title = t(on ? 'window_restore' : 'window_maximize');
    max.setAttribute('aria-label', max.title);
    bar.classList.toggle('maximized', !!on);
  }
  win.onMaximized(maximized);
  win.isMaximized().then(maximized, () => {});

  /** Pille: verbundenes Handy (grün), schläft bzw. Verbindung weg (gelb), wartet (grau); ungekoppelt ausgeblendet. */
  function state(st) {
    if (!st) return;
    phone.hidden = !st.paired;
    const link = st.link?.state || 'waiting';
    phone.className = `tb-phone${st.connected ? ' on' : link === 'sleeping' || link === 'lost' ? ' away' : ''}`;
    const name = st.phone?.name || t('phone');
    phone.querySelector('.tb-phone-name').textContent = st.connected ? name : `${name} · ${t('not_connected')}`;
    phone.title = st.connected ? `${name} · ${t('connected')}` : `${name} · ${t('not_connected')}`;
  }
  api.onState(state);
  api.state().then(state, () => {});
})();
