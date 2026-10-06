'use strict';

/*
 * Update-Hinweis der Oberfläche (Hauptprozess: main/updater.js). Läuft neben app.js, ohne es
 * anzufassen: ein Banner oben in der Seitenleiste bzw. über der Kopplungskarte, im ⋮-Menü die
 * Version und „Nach Updates suchen“. app.js baut Seitenleiste, Kopplungsseite und Menü bei jedem
 * Rendern neu auf; MutationObserver hängen die Teile dann wieder ein. Texte en/de, Sprache wie
 * in i18n.js.
 */
(() => {
  const api = window.meshupUpdate;
  if (!api) return;

  const TEXTS = {
    en: {
      downloading_title: 'Downloading update',
      downloading_text: 'MeshUp {version} · {percent}',
      ready_title: 'Update ready',
      ready_text: 'MeshUp {version} will be installed when you restart.',
      restart: 'Restart',
      restarting: 'Restarting…',
      failed_title: 'Update failed',
      retry: 'Retry',
      dismiss: 'Dismiss',
      version: 'MeshUp {version}',
      menu_check: 'Check for updates',
      menu_restart: 'Restart to update',
      menu_downloading: 'Downloading update… {percent}',
      checking: 'Checking for updates…',
      up_to_date: 'MeshUp is up to date ({version})',
      check_failed: 'Couldn’t check for updates: {error}',
      install_failed: 'Couldn’t install the update',
      off_dev: 'Development build – no automatic updates',
      off_off: 'Automatic updates are turned off',
      off_unsupported: 'Automatic updates only for the AppImage and the Windows installer',
      error_OFFLINE: 'can’t reach the update server',
      error_NO_FEED: 'currently not available on the server',
      error_CORRUPT: 'the download was damaged',
      error_FAILED: 'something went wrong',
    },
    de: {
      downloading_title: 'Update wird geladen',
      downloading_text: 'MeshUp {version} · {percent}',
      ready_title: 'Update bereit',
      ready_text: 'MeshUp {version} wird beim Neustart installiert.',
      restart: 'Neu starten',
      restarting: 'Wird neu gestartet …',
      failed_title: 'Update fehlgeschlagen',
      retry: 'Wiederholen',
      dismiss: 'Ausblenden',
      version: 'MeshUp {version}',
      menu_check: 'Nach Updates suchen',
      menu_restart: 'Neu starten und aktualisieren',
      menu_downloading: 'Update wird geladen … {percent}',
      checking: 'Suche nach Updates …',
      up_to_date: 'MeshUp ist aktuell ({version})',
      check_failed: 'Updatesuche fehlgeschlagen: {error}',
      install_failed: 'Update konnte nicht installiert werden',
      off_dev: 'Entwicklungsversion – keine automatischen Updates',
      off_off: 'Automatische Updates sind aus',
      off_unsupported: 'Automatische Updates nur für AppImage und Windows-Installer',
      error_OFFLINE: 'Update-Server nicht erreichbar',
      error_NO_FEED: 'auf dem Server gerade nicht verfügbar',
      error_CORRUPT: 'Download beschädigt',
      error_FAILED: 'unbekannter Fehler',
    },
  };
  const { lang = 'en', locale = 'en' } = window.MeshI18n || {};
  const texts = Object.hasOwn(TEXTS, lang) ? TEXTS[lang] : TEXTS.en;
  const t = (key, params = {}) =>
    (texts[key] ?? TEXTS.en[key] ?? key).replace(/\{(\w+)\}/g, (m, name) => (Object.hasOwn(params, name) ? String(params[name] ?? '') : m));
  const percentFormat = new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 0 });
  const percent = (p) => percentFormat.format((Number(p) || 0) / 100);
  const reason = (code) => t(`error_${code || 'FAILED'}`);

  const ICONS = {
    download: 'M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z',
    restart:
      'M12 5V2L8 6l4 4V7c3.31 0 6 2.69 6 6 0 2.97-2.17 5.43-5 5.91v2.02c3.95-.49 7-3.85 7-7.93 0-4.42-3.58-8-8-8zm-6 8c0-1.65.67-3.15 1.76-4.24L6.34 7.34A7.95 7.95 0 0 0 4 13c0 4.08 3.05 7.44 7 7.93v-2.02c-2.83-.48-5-2.94-5-5.91z',
    error: 'M11 15h2v2h-2zm0-8h2v6h-2zm.99-5C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z',
    retry: 'M17.65 6.35A7.958 7.958 0 0 0 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08A5.99 5.99 0 0 1 12 18c-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z',
    close: 'M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z',
  };

  function el(tag, props, ...children) {
    const node = document.createElement(tag);
    for (const [k, v] of Object.entries(props || {})) {
      if (v == null || v === false) continue;
      if (k === 'class') node.className = v;
      else if (k === 'style') Object.assign(node.style, v); // CSSOM statt Attribut, sonst greift die CSP
      else if (k.startsWith('on')) node.addEventListener(k.slice(2), v);
      else node.setAttribute(k, v === true ? '' : v);
    }
    node.append(...children.flat().filter((c) => c != null && c !== false));
    return node;
  }

  function icon(name) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('class', 'icon');
    svg.setAttribute('aria-hidden', 'true');
    const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
    path.setAttribute('d', ICONS[name]);
    svg.append(path);
    return svg;
  }

  let toastTimer = null;
  /** Hinweis unten in der Mitte – dasselbe Element wie in app.js, blendet wie dort ein und aus (motion.js). */
  function toast(text, ms = 3500) {
    const box = document.getElementById('toast');
    if (!box) return;
    clearTimeout(toastTimer);
    const motion = window.MeshMotion;
    const hide = () => (motion ? motion.hide(box) : (box.hidden = true));
    if (!text) {
      hide();
      return;
    }
    box.textContent = text;
    if (motion) motion.show(box);
    else box.hidden = false;
    toastTimer = setTimeout(hide, ms);
  }

  let st = null; // letzter Zustand aus dem Hauptprozess
  let dismissed = null; // ausgeblendeter Hinweis (Zustand und Version)
  let restarting = false;
  const banner = el('div', { class: 'update-banner' });
  const noteKey = () => `${st.status}:${st.next}`;
  const showBanner = () => !!st?.enabled && st.status !== 'idle' && dismissed !== noteKey();

  function render() {
    if (!st) return;
    banner.dataset.status = st.status;
    const close = el(
      'button',
      {
        class: 'update-icon-btn',
        title: t('dismiss'),
        'aria-label': t('dismiss'),
        onclick: () => {
          dismissed = noteKey();
          place();
        },
      },
      icon('close'),
    );
    if (st.status === 'downloading') {
      banner.replaceChildren(
        el('div', { class: 'update-icon' }, icon('download')),
        el(
          'div',
          { class: 'update-text' },
          el('strong', {}, t('downloading_title')),
          el('span', {}, t('downloading_text', { version: st.next, percent: percent(st.percent) })),
          el('div', { class: 'update-progress', role: 'progressbar', 'aria-valuenow': st.percent, 'aria-valuemin': 0, 'aria-valuemax': 100 }, el('i', { style: { width: `${st.percent}%` } })),
        ),
      );
    } else if (st.status === 'ready') {
      banner.replaceChildren(
        el('div', { class: 'update-icon' }, icon('restart')),
        el(
          'div',
          { class: 'update-text', title: t('ready_text', { version: st.next }) },
          el('strong', {}, t('ready_title')),
          // in der schmalen Seitenleiste nur die Version, auf der Kopplungsseite der ganze Satz
          el('span', { class: 'update-short' }, t('version', { version: st.next })),
          el('span', { class: 'update-long' }, t('ready_text', { version: st.next })),
        ),
        el('button', { class: 'update-action', disabled: restarting, onclick: install }, restarting ? t('restarting') : t('restart')),
        // Beim Neustart ohne ✕ – leere Plätze heraus, replaceChildren machte aus null sonst den Text „null“.
        ...(restarting ? [] : [close]),
      );
    } else if (st.status === 'failed') {
      banner.replaceChildren(
        el('div', { class: 'update-icon' }, icon('error')),
        el('div', { class: 'update-text' }, el('strong', {}, t('failed_title')), el('span', {}, reason(st.error))),
        el('button', { class: 'update-icon-btn', title: t('retry'), 'aria-label': t('retry'), onclick: () => check() }, icon('retry')),
        close,
      );
    }
  }

  /** Hängt das Banner an die passende Stelle oder nimmt es weg; ändert nichts, wenn es schon passt. */
  function place() {
    const head = showBanner() && document.querySelector('#sidebar > .side-head');
    const card = showBanner() && !head && document.querySelector('.pair > .pair-card');
    if (head) {
      if (head.nextElementSibling !== banner) head.after(banner);
    } else if (card) {
      if (card.previousElementSibling !== banner) card.before(banner);
    } else if (banner.isConnected) {
      banner.remove();
    }
    banner.classList.toggle('in-pair', !!card);
  }

  /** Ergänzt das ⋮-Menü aus app.js um Version und Updatesuche. */
  function extendMenu(menu) {
    const info = menu.querySelector('.menu-info');
    if (!info || !st || menu.querySelector('.update-menu')) return;
    info.append(el('div', { class: 'update-version' }, t('version', { version: st.version })));
    if (!st.enabled) {
      info.append(el('div', {}, t(`off_${st.reason}`)));
    } else {
      const downloading = st.status === 'downloading';
      const label = st.status === 'ready' ? t('menu_restart') : downloading ? t('menu_downloading', { percent: percent(st.percent) }) : t('menu_check');
      const action = st.status === 'ready' ? install : check;
      const item = el(
        'button',
        {
          class: 'update-menu',
          disabled: downloading,
          onclick: () => {
            menu.remove();
            action();
          },
        },
        label,
      );
      menu.insertBefore(item, menu.querySelector('button.danger'));
    }
    // app.js hat das Menü schon platziert; mit den neuen Zeilen darf es nicht aus dem Fenster ragen. Gemessen ohne die
    // laufende Einblend-Animation (offsetWidth/offsetHeight statt des skalierten Rechtecks).
    const top = parseFloat(menu.style.top) || 0;
    const left = parseFloat(menu.style.left) || 0;
    if (top + menu.offsetHeight > window.innerHeight - 8) menu.style.top = `${Math.max(floatTop(), window.innerHeight - 8 - menu.offsetHeight)}px`;
    if (left + menu.offsetWidth > window.innerWidth - 8) menu.style.left = `${Math.max(8, window.innerWidth - 8 - menu.offsetWidth)}px`;
  }

  function apply(next) {
    if (!next) return;
    st = next;
    if (st.status !== 'ready') restarting = false;
    render();
    place();
  }

  async function check() {
    dismissed = null;
    toast(t('checking'), 60000);
    try {
      const { result, error, state } = await api.check();
      apply(state);
      if (result === 'latest') toast(t('up_to_date', { version: state.version }));
      else if (result === 'error') toast(t('check_failed', { error: reason(error) }), 6000);
      else if (result === 'disabled') toast(t(`off_${state.reason}`));
      else toast(null); // Update gefunden oder schon unterwegs: das Banner zeigt es
    } catch (e) {
      toast(t('check_failed', { error: String(e?.message || e) }), 6000);
    }
  }

  async function install() {
    restarting = true;
    render();
    let ok = false;
    try {
      ok = await api.install();
    } catch {
      ok = false;
    }
    if (!ok) {
      restarting = false;
      render();
      toast(t('install_failed'), 6000);
    }
  }

  // Version und Updatesuche auch in Einstellungen → Hilfe und Info (nav.js).
  document.addEventListener('meshup-settings', (e) => {
    if (e.detail.page !== 'help' || !st) return;
    if (!st.enabled) {
      e.detail.add({ kind: 'info', title: t('version', { version: st.version }), value: t(`off_${st.reason}`) });
      return;
    }
    const downloading = st.status === 'downloading';
    const label = st.status === 'ready' ? t('menu_restart') : downloading ? t('menu_downloading', { percent: percent(st.percent) }) : t('menu_check');
    e.detail.add({ kind: 'button', iconName: 'download', title: label, sub: t('version', { version: st.version }), disabled: downloading, onClick: st.status === 'ready' ? install : check });
  });

  new MutationObserver(place).observe(document.getElementById('root'), { childList: true, subtree: true });
  new MutationObserver((records) => {
    for (const record of records) {
      for (const node of record.addedNodes) if (node instanceof HTMLElement && node.classList.contains('menu')) extendMenu(node);
    }
  }).observe(document.body, { childList: true });

  api.onState(apply);
  api.state().then((initial) => st || apply(initial));
})();
