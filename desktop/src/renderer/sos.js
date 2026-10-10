'use strict';

/*
 * Notrufe am Computer. Das Handy meldet empfangene Notrufe mit dem Ereignis „sos“ (laufende und
 * kürzlich beendete; Felder wie in DesktopApi.sosJson). Hier: für jeden neuen Notruf ein
 * Hinweisfenster über allem – Name, Text, seit wann, woher, Standort (OpenStreetMap im Browser) –,
 * „Gesehen“ und „Ich komme“ gehen ans Handy, das Ende-zu-Ende antwortet. Solange ein Notruf läuft,
 * bleibt oben eine rote Leiste, die das Fenster wieder öffnet. Systembenachrichtigung und Blinken
 * des Fensters: main/sos.js.
 *
 * Die Regeln (Texte, Karte, was neu ist) laufen auch unter Node (test/sos.test.js).
 */
(function (root, factory) {
  const lib = factory();
  if (typeof module === 'object' && module.exports) module.exports = lib;
  else root.MeshSos = lib;
})(globalThis, () => {
  /** Antwort wie Payload.SosReply in der App. */
  const RESPONSE = { NONE: 0, SEEN: 1, COMING: 2 };

  const hasLocation = (a) => typeof a.lat === 'number' && typeof a.lon === 'number';

  /** Ort in OpenStreetMap (im Browser) – auf fünf Nachkommastellen, das sind etwa 1 m. */
  function mapUrl(lat, lon) {
    const la = lat.toFixed(5);
    const lo = lon.toFixed(5);
    return `https://www.openstreetmap.org/?mlat=${la}&mlon=${lo}#map=16/${la}/${lo}`;
  }

  /** „gerade eben“, „vor 3 Minuten“, „vor 2 Stunden“. */
  function ago(ms, t) {
    const minutes = Math.floor(Math.max(0, ms) / 60000);
    if (minutes < 1) return t('sos_ago_now');
    if (minutes < 60) return t('sos_ago_minutes', { count: minutes });
    return t('sos_ago_hours', { count: Math.floor(minutes / 60) });
  }

  /** Laufende Notrufe (endedAt 0). */
  function running(alerts) {
    return (Array.isArray(alerts) ? alerts : []).filter((a) => a && typeof a.id === 'string' && !(a.endedAt > 0));
  }

  /** Laufende Notrufe, die hier noch niemand gesehen hat (für das Hinweisfenster). */
  function unseen(alerts, seen) {
    return running(alerts).filter((a) => !seen.has(a.id));
  }

  /** Alles, was die Anzeige eines Notrufs braucht. */
  function view(a, now, t) {
    const ended = a.endedAt > 0;
    let source;
    if (a.direct) source = t('sos_source_contact');
    else if (a.hops > 0) source = t('sos_source_hops', { count: a.hops });
    else source = t('sos_source_nearby');
    return {
      title: t('sos_from', { name: a.name || '?' }),
      text: a.text || t('sos_needs_help'),
      quoted: !!a.text,
      source,
      when: ended ? t('sos_ended') : t('sos_since', { ago: ago(now - (a.receivedAt || now), t) }),
      located: hasLocation(a) ? t('sos_located', { ago: ago(now - (a.locatedAt || now), t) }) : t('sos_no_location'),
      map: hasLocation(a) ? mapUrl(a.lat, a.lon) : null,
      ended,
      response: a.response || RESPONSE.NONE,
    };
  }

  const lib = { RESPONSE, mapUrl, ago, running, unseen, view };
  if (typeof window !== 'undefined' && window.meshup && window.MeshI18n) start();
  return lib;

  // ---------------------------------------------------------------- Oberfläche

  function start() {
    const api = window.meshup;
    const { t } = window.MeshI18n;
    /** Zuletzt gemeldete Notrufe. */
    let alerts = [];
    /** Hinweisfenster geschlossen bzw. beantwortet – die Leiste bleibt. */
    const dismissed = new Set();
    /** Gerade wird geantwortet (Knöpfe gesperrt). */
    const busy = new Set();
    let ticker = null;

    const layer = el('div', { id: 'sos-layer' });
    document.body.append(layer);

    api.onEvent((m) => {
      if (m && m.e === 'sos') update(m.alerts);
    });
    // Je Sitzung einmal – und nur, wenn das Handy die Notrufe nicht ohnehin gleich schickt (sessionpush.js). Bisher kam
    // die Anfrage bei jeder Änderung des Zustands.
    let loadedFor;
    const connected = (st) => {
      const since = st.link?.since ?? null;
      if (since === loadedFor) return;
      loadedFor = since;
      if (window.MeshSessionPush) window.MeshSessionPush.need('sos', since, load);
      else load();
    };
    api.onState((st) => {
      if (st && st.connected) connected(st);
      else {
        loadedFor = undefined;
        update([]);
      }
    });
    api.state().then((st) => {
      if (st && st.connected) connected(st);
    });
    document.addEventListener('keydown', (e) => {
      const top = shown();
      if (e.key === 'Escape' && top) {
        dismissed.add(top.id);
        render();
      }
    });

    async function load() {
      try {
        const r = await api.rpc('sosAlerts');
        update(r.alerts);
      } catch {
        // Ältere App ohne Notruf: Es gibt nichts anzuzeigen.
      }
    }

    function update(list) {
      alerts = Array.isArray(list) ? list : [];
      render();
      if (running(alerts).length && !ticker) {
        ticker = setInterval(render, 30000);
      } else if (!running(alerts).length && ticker) {
        clearInterval(ticker);
        ticker = null;
      }
    }

    function shown() {
      return running(alerts).find((a) => !dismissed.has(a.id)) || null;
    }

    function render() {
      const now = Date.now();
      const active = running(alerts);
      const top = shown();
      const old = layer.querySelector('.sos-overlay:not(.leaving)');
      const overlay = top ? dialog(top, now) : null;
      layer.replaceChildren(...active.slice(0, 3).map((a) => pill(a)), ...(overlay ? [overlay] : []));
      // Das Hinweisfenster blendet beim Erscheinen ein und beim Schließen aus wie die anderen Dialoge (motion.js) – nicht
      // bei jedem Nachziehen (alle 30 s neu gezeichnet).
      const motion = window.MeshMotion;
      if (!motion) return;
      if (overlay && !old) {
        motion.enter(overlay, [{ opacity: 0 }, { opacity: 1 }]);
        motion.enter(overlay.firstChild, [{ opacity: 0, transform: 'scale(0.96)' }, { opacity: 1, transform: 'none' }]);
      } else if (!overlay && old) {
        layer.append(old);
        motion.leave(old);
      }
    }

    function pill(a) {
      return el(
        'button',
        {
          class: 'sos-pill',
          title: t('sos_view'),
          onclick: () => {
            dismissed.delete(a.id);
            render();
          },
        },
        el('span', { class: 'sos-badge' }, 'SOS'),
        el('span', { class: 'sos-pill-text' }, t('sos_from', { name: a.name || '?' })),
      );
    }

    function dialog(a, now) {
      const v = view(a, now, t);
      const close = () => {
        dismissed.add(a.id);
        render();
      };
      const reply = (kind) => respond(a, kind);
      const answered =
        v.response === RESPONSE.COMING ? t('sos_replied_coming') : v.response === RESPONSE.SEEN ? t('sos_replied_seen') : null;
      return el(
        'div',
        { class: 'sos-overlay', role: 'alertdialog', 'aria-modal': 'true', 'aria-label': v.title },
        el(
          'div',
          { class: 'sos-dialog' },
          el(
            'div',
            { class: 'sos-head' },
            el('div', { class: 'sos-label' }, t('sos_title')),
            el('div', { class: 'sos-name' }, v.title),
            el('div', { class: 'sos-meta' }, `${v.when} · ${v.source}`),
          ),
          el('div', { class: v.quoted ? 'sos-text quoted' : 'sos-text' }, v.text),
          el('div', { class: 'sos-location' }, v.located),
          answered ? el('div', { class: 'sos-answered' }, answered) : null,
          el(
            'div',
            { class: 'sos-replies' },
            el(
              'button',
              { class: 'sos-outline', disabled: busy.has(a.id) || v.response >= RESPONSE.SEEN, onclick: () => reply('seen') },
              t('sos_seen'),
            ),
            el(
              'button',
              { class: 'sos-primary', disabled: busy.has(a.id) || v.response >= RESPONSE.COMING, onclick: () => reply('coming') },
              t('sos_coming'),
            ),
          ),
          el(
            'div',
            { class: 'sos-actions' },
            v.map ? el('button', { class: 'sos-secondary', onclick: () => api.openExternal(v.map) }, t('sos_open_map')) : null,
            el('span', { class: 'sos-spacer' }),
            el('button', { class: 'sos-secondary', onclick: close }, t('sos_close')),
          ),
        ),
      );
    }

    async function respond(a, kind) {
      busy.add(a.id);
      render();
      try {
        // Nicht „id“: Das ist die Nummer der Anfrage (main/link.js).
        await api.rpc('sosRespond', { sos: a.id, kind });
        a.response = Math.max(a.response || 0, kind === 'coming' ? RESPONSE.COMING : RESPONSE.SEEN);
        dismissed.add(a.id);
      } catch (e) {
        const toast = document.getElementById('toast');
        if (toast) {
          toast.textContent = t('sos_reply_failed', { error: String(e?.message || e) });
          toast.hidden = false;
          setTimeout(() => (toast.hidden = true), 5000);
        }
      } finally {
        busy.delete(a.id);
        render();
      }
    }

    function el(tag, props, ...children) {
      const node = document.createElement(tag);
      for (const [k, v] of Object.entries(props || {})) {
        if (v == null || v === false) continue;
        if (k === 'class') node.className = v;
        else if (k.startsWith('on')) node.addEventListener(k.slice(2), v);
        else node.setAttribute(k, v === true ? '' : v);
      }
      for (const c of children) {
        if (c == null || c === false) continue;
        node.append(c instanceof Node ? c : document.createTextNode(String(c)));
      }
      return node;
    }
  }
});
