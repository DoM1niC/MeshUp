'use strict';

/* global api, S, h, icon, t, canUse, toast, openSettingsPage, setRow, setInfo, renderSidebar */

/*
 * In einem Netz anmelden am Computer (Stufe 27, desktop/DesktopNetLogin.kt am Handy): Einstellungen → Verbundene Netze.
 * Vor allem für QR-Codes – Signal, WhatsApp, Telegram und Discord zeigen ihn an, die Handy-App des Netzes scannt ihn (am
 * selben Handy geht das nicht). Es sind dieselben Anmeldungen wie in der App: Handy und Computer sehen denselben Stand.
 *
 * Stand vom Handy: „netLogins“ bzw. das Ereignis „netLogins“ → {networks: [{bridge, bridgeName, network, name, online,
 * flows: [{id, name, text, phoneOnly}], logins: [{id, name, status, statusText}]}], active: [{bridge, network, name, flow,
 * process, error, step}]}. Schritte: display_and_wait (QR-Code als SVG bzw. Kopplungscode), user_input (Felder),
 * complete, error, cancelled; Web-Anmeldungen (cookies) gehen nur am Handy (phoneOnly).
 */
const MeshNetLogin = (() => {
  /** Letzter Stand vom Handy. */
  let state = { networks: [], active: [] };
  /** Bridge, deren Anmeldung der Dialog zeigt (null = kein Dialog). */
  let open = null;
  let overlay = null;
  let ticker = null;
  /** Eingaben im Formular – überstehen das Neuzeichnen, solange der Schritt derselbe bleibt. */
  let values = {};
  let valuesFor = '';
  let sent = false;

  const available = () => canUse('netLogin') && state.networks.length > 0;

  function load() {
    if (!canUse('netLogin')) return;
    api
      .rpc('netLogins')
      .then(update)
      .catch(() => {});
  }

  function update(m) {
    state = { networks: m?.networks || [], active: m?.active || [] };
    if (S.sideMode === 'settings') renderSidebar();
    renderDialog();
  }

  const activeFor = (bridge) => state.active.find((a) => a.bridge === bridge) || null;

  // ---------------------------------------------------------------- Seite in den Einstellungen

  /** Zeile in der Liste der Einstellungen (nur mit gekoppelter Bridge und einem Handy ab Stufe 27). */
  function settingsRow() {
    if (!available()) return null;
    const connected = state.networks.filter((n) => n.logins.some((l) => l.status === 'connected')).map((n) => n.name);
    return setRow({ iconName: 'bridge', title: t('settings_networks'), sub: connected.length ? connected.join(', ') : t('netlogin_settings_sub'), onClick: () => openSettingsPage('networks') });
  }

  /** Inhalt der Seite: je Netz die Logins mit Zustand und die Wege zum Anmelden. */
  function page() {
    if (!state.networks.length) return [h('p', { class: 'netlogin-note' }, t('netlogin_none_paired'))];
    const out = [];
    for (const n of state.networks) {
      out.push(h('div', { class: 'set-row set-heading' }, h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, n.name + (n.online ? '' : ` · ${t('netlogin_offline')}`)))));
      for (const l of n.logins) out.push(setInfo(l.name, l.statusText));
      const loggedIn = n.logins.some((l) => l.status !== 'logged_out');
      for (const f of n.flows) {
        out.push(
          setRow({
            iconName: f.phoneOnly ? 'phone' : 'add',
            title: t(loggedIn ? 'netlogin_another_with' : 'netlogin_start_with', { flow: f.name }),
            sub: f.phoneOnly ? t('netlogin_phone_only') : f.text || null,
            disabled: f.phoneOnly || !n.online,
            chevron: false,
            onClick: () => start(n, f),
          }),
        );
      }
    }
    out.push(h('p', { class: 'netlogin-note' }, t('netlogin_note')));
    return out;
  }

  // ---------------------------------------------------------------- Anmelden

  function start(n, f) {
    open = n.bridge;
    sent = false;
    values = {};
    api.rpc('netLoginStart', { bridge: n.bridge, network: n.network, flow: f.id }).catch((e) => {
      toast(e?.message || String(e));
      open = null;
      renderDialog();
    });
    renderDialog();
  }

  function close() {
    const bridge = open;
    open = null;
    renderDialog();
    if (bridge) api.rpc('netLoginClose', { bridge }).catch(() => {});
  }

  function submit(a) {
    sent = true;
    const input = {};
    for (const f of a.step.fields || []) input[f.id] = (values[f.id] || '').trim();
    api.rpc('netLoginSubmit', { bridge: a.bridge, process: a.process, input }).catch((e) => {
      sent = false;
      toast(e?.message || String(e));
      renderDialog();
    });
    renderDialog();
  }

  const matches = (f, v) => {
    if (f.options?.length) return f.options.some((o) => o.value === v.trim());
    if (!f.pattern) return true;
    try {
      return new RegExp(`^(?:${f.pattern})$`).test(v.trim());
    } catch {
      return true;
    }
  };
  const ready = (fields) => fields.every((f) => ((values[f.id] || '').trim() ? matches(f, values[f.id]) : f.optional));

  /** Inhalt des Dialogs je Schritt; Knöpfe des Schritts (etwa „Weiter“) kommen in [actions] – unten neben „Abbrechen“. */
  function body(a, actions) {
    const step = a?.step;
    if (a?.error && !step) return [h('p', { class: 'netlogin-error' }, a.error)];
    if (!step) return [h('p', { class: 'netlogin-wait' }, t('netlogin_waiting'))];
    if (step.phoneOnly) return [h('p', {}, t('netlogin_phone_only_text'))];
    const out = [];
    if (step.type === 'display_and_wait' && step.display?.type === 'qr') {
      out.push(h('p', {}, step.how || step.instructions || ''));
      if (step.display.qr) out.push(h('div', { class: 'netlogin-qr' }, h('img', { src: step.display.qr, alt: t('qr_alt') })));
      out.push(h('p', { class: 'netlogin-hint', 'data-expires': step.display.expiresAt || '' }, renewText(step.display.expiresAt)));
    } else if (step.type === 'display_and_wait') {
      out.push(h('p', {}, step.instructions || ''));
      out.push(h('div', { class: 'netlogin-code' }, step.display?.data || ''));
      out.push(h('p', { class: 'netlogin-hint', 'data-expires': step.display?.expiresAt || '' }, renewText(step.display?.expiresAt)));
    } else if (step.type === 'user_input') {
      const key = `${a.process}|${step.step}`;
      if (key !== valuesFor) {
        valuesFor = key;
        values = {};
        // Auswahl mit nur einer Möglichkeit: schon gewählt.
        for (const f of step.fields || []) if (f.options?.length === 1) values[f.id] = f.options[0].value;
        sent = false;
      }
      if (step.instructions) out.push(h('p', {}, step.instructions));
      const fields = step.fields || [];
      const button = h('button', { class: 'primary', onclick: () => submit(a) }, t('netlogin_continue'));
      const refresh = () => (button.disabled = sent || !ready(fields));
      for (const f of fields) {
        // Auswahlfeld (Discord: Weg der Zwei-Faktor-Anmeldung) – die Bridge nimmt nur einen der genannten Werte.
        if (f.options?.length) {
          const choices = f.options.map((o) =>
            h(
              'label',
              { class: 'netlogin-choice' },
              h('input', {
                type: 'radio',
                name: `netlogin-${f.id}`,
                value: o.value,
                checked: values[f.id] === o.value,
                onchange: () => {
                  values[f.id] = o.value;
                  refresh();
                },
              }),
              h('span', {}, o.label || o.value),
            ),
          );
          out.push(h('div', { class: 'netlogin-choices', role: 'radiogroup', 'aria-label': f.name }, h('span', {}, f.name), f.hint ? h('small', {}, f.hint) : null, ...choices));
          continue;
        }
        const secret = f.type === 'password' || f.type === '2fa_code';
        const input = h('input', {
          type: secret ? 'password' : f.type === 'email' ? 'email' : f.type === 'phone_number' ? 'tel' : 'text',
          value: values[f.id] || '',
          autocomplete: 'off',
          spellcheck: false,
          oninput: (e) => {
            values[f.id] = e.target.value;
            e.target.classList.toggle('invalid', !!e.target.value && !matches(f, e.target.value));
            refresh();
          },
          onkeydown: (e) => {
            if (e.key === 'Enter' && !button.disabled) submit(a);
          },
        });
        out.push(h('label', { class: 'netlogin-field' }, h('span', {}, f.optional ? t('netlogin_optional', { name: f.name }) : f.name), input, f.hint ? h('small', {}, f.hint) : null));
      }
      refresh();
      if (sent) out.push(h('p', { class: 'netlogin-wait' }, t('netlogin_waiting')));
      actions.push(button);
    } else if (step.type === 'complete') {
      out.push(h('p', {}, t('netlogin_done', { name: a.name })));
    } else {
      out.push(h('p', { class: 'netlogin-error' }, step.error?.message || step.instructions || t('netlogin_failed')));
    }
    if (a.error) out.push(h('p', { class: 'netlogin-error' }, a.error));
    return out;
  }

  function renewText(expiresAt) {
    if (!expiresAt) return '';
    const left = Math.max(0, Math.round((expiresAt - Date.now()) / 1000));
    return t('netlogin_renews', { s: left });
  }

  function renderDialog() {
    if (!open) {
      overlay?.remove();
      overlay = null;
      clearInterval(ticker);
      ticker = null;
      return;
    }
    const a = activeFor(open);
    const n = state.networks.find((x) => x.bridge === open && (!a || x.network === a.network));
    const name = a?.name || n?.name || '';
    const finished = a?.step && ['complete', 'error', 'cancelled'].includes(a.step.type);
    // Formular: nicht neu aufbauen, solange der Schritt bleibt (sonst verlöre das Eingabefeld den Fokus).
    const key = a?.step ? `${a.process}|${a.step.step}|${a.step.type}|${a.step.display?.data || ''}|${a.error || ''}|${sent}` : `wait|${a?.error || ''}`;
    if (overlay && overlay.dataset.key === key) return;
    const actions = [];
    const content = body(a, actions);
    const dialog = h(
      'div',
      { class: 'dialog netlogin', role: 'dialog' },
      h('h3', {}, t('netlogin_title', { name })),
      ...content,
      h('div', { class: 'buttons' }, h('button', { class: finished ? 'primary' : '', onclick: close }, t(finished ? 'netlogin_close' : 'cancel')), actions),
    );
    const next = h('div', { class: 'overlay', 'data-key': key, onclick: (e) => e.target === next && !a?.step?.type?.startsWith('user') && close() }, dialog);
    if (overlay) overlay.replaceWith(next);
    else document.body.append(next);
    overlay = next;
    next.querySelector('input')?.focus();
    if (!ticker) {
      // Restzeit des Codes jede Sekunde nachziehen (ohne neu aufzubauen).
      ticker = setInterval(() => {
        for (const p of overlay?.querySelectorAll('[data-expires]') || []) {
          const at = Number(p.dataset.expires);
          if (at) p.textContent = renewText(at);
        }
      }, 1000);
    }
  }

  // ---------------------------------------------------------------- Anbindung

  api.onEvent((m) => {
    if (m && m.e === 'netLogins') update(m);
  });
  // Je Sitzung einmal – und nur, wenn das Handy den Stand nicht ohnehin gleich schickt (Stufe 27, sessionpush.js). Bisher
  // kam die Anfrage bei jeder Änderung des Zustands.
  let loadedFor;
  const connected = (st) => {
    const since = st.link?.since ?? null;
    if (since === loadedFor) return;
    loadedFor = since;
    if (window.MeshSessionPush) window.MeshSessionPush.need('netLogins', since, load);
    else load();
  };
  api.onState((st) => {
    if (st && st.connected) connected(st);
    else {
      loadedFor = undefined;
      update({ networks: [], active: [] });
    }
  });
  api.state().then((st) => {
    if (st && st.connected) connected(st);
  });
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && open) close();
  });

  return Object.freeze({ settingsRow, page, available });
})();
