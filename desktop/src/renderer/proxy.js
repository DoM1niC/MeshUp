'use strict';
/* global S, h, t, icon, toast, renderSidebar, openSettingsPage, setToggle, setChoice, MeshProxy */

/*
 * Einstellungen → Proxy (nur am Computer; Hauptprozess: main/proxynet.js, Brücke window.meshupProxy aus preload.js). Wie in der
 * App: Schalter „Proxy verwenden“, Art SOCKS5 oder HTTP, Server, Port, optional Nutzername und Passwort, „Verbindung testen“
 * (über den Proxy zum Mesh-Node, mit Anmeldung dort). Ist er an, geht alles, was MeshUp an diesem Computer ins Internet
 * schickt, über ihn – ohne Rückfall auf direkt; das Handy im selben WLAN verbindet sich weiter direkt.
 *
 * Der Schalter gilt sofort (mit den eingegebenen Angaben); geänderte Felder übernimmt „Speichern“. Die Seite wird mit jeder
 * Änderung der Seitenleiste neu gezeichnet – der Entwurf (draft) bleibt hier, Fokus und Schreibmarke gehen mit.
 * Im Browser gibt es window.meshupProxy nicht: dann bleibt alles weg (und der Web-Build lässt die Datei ganz aus).
 * Die Regeln sind reine Logik (MeshProxy, unter Node getestet: test/proxy.test.js), die Oberfläche steht darunter.
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshProxy = api;
})(globalThis, () => {
  const TYPES = ['socks5', 'http'];

  /** Zustand aus dem Hauptprozess → Entwurf für die Felder (Port als Text). */
  function draftFrom(state) {
    const s = state || {};
    return {
      enabled: !!s.enabled,
      type: TYPES.includes(s.type) ? s.type : 'socks5',
      host: String(s.host || ''),
      port: s.port ? String(s.port) : '',
      username: String(s.username || ''),
      password: String(s.password || ''),
    };
  }

  /** Entwurf → Einstellung für den Hauptprozess. */
  function toSettings(draft, enabled = draft.enabled) {
    const port = String(draft.port || '').trim();
    return {
      enabled: !!enabled,
      type: TYPES.includes(draft.type) ? draft.type : 'socks5',
      host: String(draft.host || '').trim().replace(/^\[(.*)\]$/, '$1'),
      port: /^\d+$/.test(port) ? Number(port) : null,
      username: String(draft.username || ''),
      password: draft.username ? String(draft.password || '') : '',
    };
  }

  /** Was fehlt? null = alles da, sonst {field, key} (Feld und Text dazu). Wie proxy.js parseProxy, nur freundlicher. */
  function problem(draft) {
    const s = toSettings(draft);
    if (!s.host || /[\s/@?#]/.test(s.host)) return { field: 'host', key: 'proxy_need_host' };
    if (!Number.isInteger(s.port) || s.port < 1 || s.port > 65535) return { field: 'port', key: 'proxy_need_port' };
    if (!draft.username && draft.password) return { field: 'username', key: 'proxy_need_user' };
    if (s.type === 'http' && s.username.includes(':')) return { field: 'username', key: 'proxy_need_user_colon' };
    return null;
  }

  /** Weicht der Entwurf vom Gespeicherten ab (Speichern nötig)? */
  function dirty(draft, state) {
    const a = toSettings(draft);
    const b = toSettings(draftFrom(state));
    return ['type', 'host', 'port', 'username', 'password'].some((k) => a[k] !== b[k]);
  }

  /** Kurzform für die Zeile in den Einstellungen und den Schalter: „SOCKS5 · 127.0.0.1:9050“. */
  function label(state) {
    if (!state?.host || !state?.port) return '';
    const host = state.host.includes(':') ? `[${state.host}]` : state.host;
    return `${state.type === 'http' ? 'HTTP' : 'SOCKS5'} · ${host}:${state.port}`;
  }

  /** Unterzeile in der Liste der Einstellungen: [Textschlüssel, Parameter]. */
  function summary(state) {
    if (!state?.enabled) return ['proxy_sub_off', {}];
    if (!state.active) return ['proxy_broken', {}];
    return ['proxy_sub_on', { proxy: label(state) }];
  }

  /** Fehlercode aus proxy.js → Textschlüssel. */
  function errorKey(code) {
    return (
      {
        PROXY_UNREACHABLE: 'proxy_err_unreachable',
        PROXY_TIMEOUT: 'proxy_err_timeout',
        PROXY_AUTH: 'proxy_err_auth',
        PROXY_TARGET: 'proxy_err_target',
        PROXY_PROTOCOL: 'proxy_err_protocol',
        PROXY_INVALID: 'proxy_err_invalid',
      }[code] || 'proxy_err_failed'
    );
  }

  return { TYPES, draftFrom, toSettings, problem, dirty, label, summary, errorKey };
});

/** Oberfläche (nur im Fenster mit window.meshupProxy). */
const MeshProxyUi = (() => {
  if (typeof window === 'undefined' || !window.meshupProxy) return null;
  const api = window.meshupProxy;
  const P = MeshProxy;
  let state = null;
  let draft = null;
  /** Ergebnis von „Verbindung testen“: {ok, ms, node, name} bzw. {ok: false, code, node}; null = noch keins. */
  let result = null;
  let busy = false;
  let testing = false;

  /** Neu zeichnen, wenn die Einstellungen offen sind (dort steht der Zustand) – sonst nichts anfassen. */
  const redraw = () => {
    if (typeof S !== 'undefined' && S.sideMode === 'settings') renderSidebar();
  };
  const reload = () =>
    api
      .state()
      .then((s) => {
        state = s;
        redraw();
      })
      .catch(() => {});
  reload();
  api.onState((s) => {
    state = s;
    redraw();
  });

  function settingsRow() {
    const [key, params] = P.summary(state);
    return h(
      'button',
      {
        class: 'set-row',
        'data-icon': 'proxy',
        onclick: () => {
          draft = null;
          result = null;
          openSettingsPage('proxy');
        },
      },
      icon('proxy', 'set-icon'),
      h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, t('proxy_title')), h('span', { class: 'set-sub' }, t(key, params))),
      icon('right', 'set-chev'),
    );
  }

  async function save(settings, done) {
    busy = true;
    renderSidebar();
    try {
      const r = await api.set(settings);
      if (!r?.ok) {
        // Nicht gespeichert, gilt aber für diesen Lauf (main/proxynet.js PROXY_SAVE): Die Seite zeigt, was wirklich gilt.
        if (r?.state) {
          state = r.state;
          draft = P.draftFrom(state);
        }
        toast(t('proxy_save_failed', { reason: t(P.errorKey(r?.code)) }));
        return;
      }
      state = r.state;
      draft = P.draftFrom(state);
      toast(t(done));
    } catch {
      toast(t('proxy_save_failed', { reason: t('proxy_err_failed') }));
    } finally {
      busy = false;
      renderSidebar();
    }
  }

  function toggle(on) {
    if (on) {
      const p = P.problem(draft);
      if (p) {
        toast(t(p.key));
        renderSidebar(); // Schalter zurück
        focusField(p.field);
        return;
      }
    }
    save(P.toSettings(draft, on), on ? 'proxy_on' : 'proxy_off');
  }

  function saveFields() {
    const p = P.problem(draft);
    // Aus und leer: nichts zu prüfen (Angaben löschen). Sonst müssen sie stimmen.
    const empty = !draft.host && !draft.port && !draft.username && !draft.password;
    if (p && !(empty && !state?.enabled)) {
      toast(t(p.key));
      focusField(p.field);
      return;
    }
    save(P.toSettings(draft, !!state?.enabled), 'proxy_saved');
  }

  async function test() {
    const p = P.problem(draft);
    if (p) {
      toast(t(p.key));
      focusField(p.field);
      return;
    }
    testing = true;
    result = null;
    renderSidebar();
    try {
      result = await api.test(P.toSettings(draft, true));
    } catch {
      result = { ok: false, code: 'FAILED', node: state?.node || '' };
    } finally {
      testing = false;
      renderSidebar();
    }
  }

  function focusField(field) {
    queueMicrotask(() => document.querySelector(`[data-proxy-field="${field}"]`)?.focus());
  }

  /** Eingabezeile: Titel links, Feld rechts – der Wert lebt im Entwurf, nicht im Feld (Neuzeichnen). */
  function field(name, title, { type = 'text', placeholder = '', inputmode = null, autocomplete = 'off' } = {}) {
    const input = h('input', {
      class: 'proxy-input',
      type,
      value: draft[name],
      placeholder,
      autocomplete,
      spellcheck: 'false',
      'data-proxy-field': name,
      'aria-label': title,
      ...(inputmode ? { inputmode } : {}),
      oninput: (e) => {
        draft[name] = e.target.value;
        const saveButton = document.getElementById('proxy-save');
        if (saveButton) saveButton.disabled = busy || !P.dirty(draft, state);
      },
      onkeydown: (e) => {
        if (e.key === 'Enter') saveFields();
        else if (e.key === 'Escape') e.stopPropagation(); // gilt dem Feld, nicht dem Fenster
      },
    });
    return h('label', { class: 'set-row proxy-field' }, h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, title)), input);
  }

  function resultEl() {
    if (testing) return h('p', { class: 'proxy-result', role: 'status' }, t('proxy_testing'));
    if (!result) return null;
    if (result.ok) return h('p', { class: 'proxy-result ok', role: 'status' }, t('proxy_test_ok', { node: result.name || result.node, ms: result.ms }));
    return h('p', { class: 'proxy-result fail', role: 'status' }, t('proxy_test_fail', { node: result.node || state?.node || '', reason: t(P.errorKey(result.code)) }));
  }

  function page() {
    if (!state) {
      reload();
      return [h('p', { class: 'profile-hint' }, t('loading'))];
    }
    draft ??= P.draftFrom(state);
    // Neu gezeichnet, während jemand tippt: danach im selben Feld an derselben Stelle weiter.
    const focused = document.activeElement?.dataset?.proxyField || null;
    const caret = focused ? [document.activeElement.selectionStart, document.activeElement.selectionEnd] : null;
    if (focused) {
      queueMicrotask(() => {
        const el = document.querySelector(`[data-proxy-field="${focused}"]`);
        if (!el) return;
        el.focus();
        try {
          el.setSelectionRange(caret[0], caret[1]);
        } catch {
          // Feldart ohne Schreibmarke
        }
      });
    }
    const [subKey, subParams] = state.enabled ? (state.active ? ['proxy_use_on', { proxy: P.label(state) }] : ['proxy_broken', {}]) : ['proxy_use_off', {}];
    return [
      setToggle({ title: t('proxy_use'), sub: t(subKey, subParams), checked: !!state.enabled, disabled: busy, cls: state.enabled && !state.active ? 'proxy-broken' : '', onChange: toggle }),
      h('div', { class: 'list-label' }, t('proxy_server_label')),
      setChoice('proxy-type', draft.type, [['socks5', t('proxy_type_socks')], ['http', t('proxy_type_http')]], (v) => {
        draft.type = v;
        renderSidebar();
      }),
      field('host', t('proxy_host'), { placeholder: '127.0.0.1' }),
      field('port', t('proxy_port'), { placeholder: draft.type === 'http' ? '8080' : '9050', inputmode: 'numeric' }),
      h('div', { class: 'list-label' }, t('proxy_auth_label')),
      field('username', t('proxy_user'), { autocomplete: 'username' }),
      field('password', t('proxy_password'), { type: 'password', autocomplete: 'current-password' }),
      h(
        'div',
        { class: 'proxy-actions' },
        h('button', { class: 'pill proxy-save', id: 'proxy-save', disabled: busy || !P.dirty(draft, state), onclick: saveFields }, t('proxy_save')),
        h('button', { class: 'pill', disabled: testing, onclick: test }, icon('proxy'), t('proxy_test')),
      ),
      resultEl(),
      h('p', { class: 'profile-hint' }, t('proxy_hint')),
      h('p', { class: 'profile-hint' }, t('proxy_hint_tor')),
      h('p', { class: 'profile-hint' }, t('proxy_hint_phone')),
    ];
  }

  return { settingsRow, page };
})();
