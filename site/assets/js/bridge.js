/*
 * MeshUp – Seite /bridge (bridge.html, en/bridge.html): Anbindung an die MeshUp-Bridges holen.
 *
 * Eine Anbindung gilt für ALLE angebotenen Netze (Vertrag „Mandanten“ v2): Die Seite zeigt die freien Plätze und die
 * Netze, die eine Anbindung umfasst (GET /api/bridge/capacity → {free, max, networks}), schickt nach dem Häkchen
 * POST /api/bridge/reserve {consent: true} und zeigt den Kopplungslink meshup://bridge?… als QR-Code, Knopf „In MeshUp
 * öffnen“ und „Link kopieren“ samt Countdown bis zum Ablauf. Bei welchen Netzen man sich anmeldet, wählt man danach in
 * MeshUp unter „Verbundene Netze“. Server: provision.js. Den QR-Code rechnet die Bibliothek „qrcode“ (MIT) aus MeshUp
 * im Browser (/web/qrcode.js, setzt window.MeshQrCode); gezeichnet wird hier als SVG ohne Inline-Stile (CSP). Es wird
 * nichts im Browser gespeichert.
 */
(function () {
  'use strict';

  var TEXT = {
    de: {
      loading: 'Freie Plätze werden geladen …',
      off: 'Zurzeit gibt es keine freien Plätze. Schau später wieder vorbei.',
      none: 'Zurzeit gibt es keine freien Plätze. Schau später wieder vorbei.',
      full: 'Alle Plätze sind belegt. Schau später wieder vorbei.',
      netsFull: 'Gerade sind bei allen Netzen die Plätze belegt. Schau später wieder vorbei.',
      closed: 'Zurzeit werden keine neuen Anbindungen vergeben. Schau später wieder vorbei.',
      unavailable: 'Die Bridge ist gerade nicht erreichbar. Bitte versuch es gleich noch einmal.',
      /** Hinter der großen Zahl der freien Plätze. */
      slots: function (free, max) {
        if (max > 0) return 'von ' + max + (max === 1 ? ' Platz frei' : ' Plätzen frei');
        return free === 1 ? 'Platz frei' : 'Plätze frei';
      },
      netFull: 'gerade voll',
      noSlots: 'Zurzeit gibt es keine freien Plätze.',
      consentMissing: 'Bitte lies die Hinweise und bestätige sie mit dem Häkchen.',
      busy: 'Anbindung wird angelegt …',
      ready: function (name) {
        return name ? 'Deine Anbindung an „' + name + '“ ist bereit' : 'Deine Anbindung ist bereit';
      },
      errors: {
        full: 'Inzwischen sind alle Plätze belegt. Die Anzeige ist neu geladen.',
        unknown: 'Zurzeit bietet keine Bridge Anbindungen an. Die Anzeige ist neu geladen.',
        closed: 'Zurzeit werden keine neuen Anbindungen vergeben.',
        off: 'Zurzeit werden keine neuen Anbindungen vergeben.',
        busy: 'Gerade sind zu viele Anbindungen offen. Bitte versuch es in ein paar Minuten noch einmal.',
        rate: 'Gerade wollen sehr viele eine Anbindung. Bitte versuch es später noch einmal.',
        limit: 'Von deinem Anschluss wurden gerade schon Anbindungen geholt.',
        consent: 'Bitte bestätige die Hinweise mit dem Häkchen.',
        unavailable: 'Die Bridge ist gerade nicht erreichbar. Bitte versuch es später noch einmal.',
        timeout: 'Die Bridge hat nicht rechtzeitig geantwortet. Bitte versuch es gleich noch einmal.',
        other: 'Das hat nicht geklappt. Bitte lade die Seite neu und versuch es noch einmal.',
      },
      retryIn: function (s) {
        if (s >= 7200) return ' Versuch es morgen wieder.';
        var min = Math.max(1, Math.ceil(s / 60));
        return min >= 90 ? ' Versuch es in etwa ' + Math.round(min / 60) + ' Stunden wieder.' : ' Versuch es in etwa ' + min + (min === 1 ? ' Minute' : ' Minuten') + ' wieder.';
      },
      copied: 'Link kopiert.',
      copyManual: 'Kopieren ging nicht – der Link ist unten markiert.',
      noQr: 'Der QR-Code ließ sich nicht erzeugen. Kopiere den Link oder öffne ihn auf dem Handy.',
    },
    en: {
      loading: 'Loading free slots …',
      off: 'There are no free slots right now. Please check back later.',
      none: 'There are no free slots right now. Please check back later.',
      full: 'All slots are taken. Please check back later.',
      netsFull: 'All networks are full right now. Please check back later.',
      closed: 'No new connections are being handed out right now. Please check back later.',
      unavailable: 'The bridge cannot be reached right now. Please try again in a moment.',
      slots: function (free, max) {
        if (max > 0) return 'of ' + max + (max === 1 ? ' slot free' : ' slots free');
        return free === 1 ? 'slot free' : 'slots free';
      },
      netFull: 'full right now',
      noSlots: 'There are no free slots right now.',
      consentMissing: 'Please read the notes and confirm them with the checkbox.',
      busy: 'Setting up your connection …',
      ready: function (name) {
        return name ? 'Your connection to “' + name + '” is ready' : 'Your connection is ready';
      },
      errors: {
        full: 'All slots have just been taken. The display has been reloaded.',
        unknown: 'No bridge is offering connections right now. The display has been reloaded.',
        closed: 'No new connections are being handed out right now.',
        off: 'No new connections are being handed out right now.',
        busy: 'Too many connections are open right now. Please try again in a few minutes.',
        rate: 'A lot of people want a connection right now. Please try again later.',
        limit: 'Connections have already been requested from your network.',
        consent: 'Please confirm the notes with the checkbox.',
        unavailable: 'The bridge cannot be reached right now. Please try again later.',
        timeout: 'The bridge did not answer in time. Please try again in a moment.',
        other: 'That did not work. Please reload the page and try again.',
      },
      retryIn: function (s) {
        if (s >= 7200) return ' Please try again tomorrow.';
        var min = Math.max(1, Math.ceil(s / 60));
        return min >= 90 ? ' Please try again in about ' + Math.round(min / 60) + ' hours.' : ' Please try again in about ' + min + (min === 1 ? ' minute.' : ' minutes.');
      },
      copied: 'Link copied.',
      copyManual: 'Copying did not work – the link is selected below.',
      noQr: 'The QR code could not be created. Copy the link or open it on your phone.',
    },
  };
  var LINK_PREFIX = 'meshup://bridge?';
  var SVG_NS = 'http://www.w3.org/2000/svg';

  var t = TEXT[(document.documentElement.lang || 'de').slice(0, 2)] || TEXT.de;
  var el = {};
  var offer = null; // {free, max, networks: [{network, name, free, max}]}
  var timer = null;
  var current = null; // {link, deadline}

  function $(id) {
    return document.getElementById(id);
  }

  function setStatus(text) {
    el.status.textContent = text;
    el.status.hidden = !text;
  }

  function showError(text) {
    el.error.textContent = text;
    el.error.hidden = !text;
  }

  async function getJson(url, init) {
    var res = null;
    var data = null;
    try {
      res = await fetch(url, init);
      data = await res.json();
    } catch (e) {
      data = null;
    }
    return { res: res, data: data && typeof data === 'object' ? data : null };
  }

  /** Ganze Zahl ≥ 0 (sonst 0). */
  function num(v) {
    var n = Number(v);
    return isFinite(n) && n > 0 ? Math.floor(n) : 0;
  }

  /** Lässt sich gerade eine Anbindung holen? Freie Plätze und mindestens ein Netz, bei dem man sich anmelden kann. */
  function canReserve() {
    return !!offer && offer.free > 0 && offer.networks.some(function (n) {
      return n.free > 0;
    });
  }

  function updateButton() {
    el.reserve.disabled = !canReserve();
  }

  /** Freie Plätze und die Netze, die eine Anbindung umfasst (Chips; ohne Platz mit „gerade voll“). */
  function renderOffer() {
    el.freeCount.textContent = String(offer.free);
    el.freeText.textContent = t.slots(offer.free, offer.max);
    el.free.classList.toggle('is-empty', offer.free <= 0);
    el.list.textContent = '';
    var someFull = false;
    offer.networks.forEach(function (n) {
      var li = document.createElement('li');
      li.className = 'net-chip';
      var tile = document.createElement('span');
      tile.className = 'net-tile';
      tile.setAttribute('aria-hidden', 'true');
      tile.textContent = n.name.charAt(0).toUpperCase();
      var name = document.createElement('span');
      name.className = 'net-name';
      name.textContent = n.name;
      li.appendChild(tile);
      li.appendChild(name);
      if (n.free <= 0) {
        someFull = true;
        li.classList.add('is-full');
        var full = document.createElement('span');
        full.className = 'net-full';
        full.textContent = t.netFull;
        li.appendChild(full);
      }
      el.list.appendChild(li);
    });
    el.someFull.hidden = !someFull || !canReserve();
    el.offer.hidden = false;
    updateButton();
  }

  async function loadCapacity() {
    setStatus(t.loading);
    el.offer.hidden = true;
    el.retry.hidden = true;
    el.reserve.disabled = true;
    offer = null;
    var r = await getJson('/api/bridge/capacity', { headers: { Accept: 'application/json' }, cache: 'no-store', credentials: 'same-origin' });
    var data = r.data;
    if (!data || data.ok !== true) {
      var off = data && data.error === 'off';
      setStatus(off ? t.off : t.unavailable);
      el.retry.hidden = off;
      return;
    }
    if (data.open === false) {
      setStatus(t.closed);
      el.retry.hidden = false;
      return;
    }
    var networks = (Array.isArray(data.networks) ? data.networks : []).filter(function (n) {
      return n && typeof n.network === 'string' && n.network;
    }).map(function (n) {
      return {
        network: n.network,
        name: typeof n.name === 'string' && n.name ? n.name : n.network,
        free: num(n.free),
        max: num(n.max),
      };
    });
    if (!networks.length) {
      setStatus(t.none);
      el.retry.hidden = false;
      return;
    }
    offer = { free: num(data.free), max: num(data.max), networks: networks };
    var ok = canReserve();
    setStatus(ok ? '' : offer.free > 0 ? t.netsFull : t.full);
    el.retry.hidden = ok;
    renderOffer();
  }

  function errorText(code, retryAfter) {
    var text = t.errors[code] || t.errors.other;
    if ((code === 'limit' || code === 'rate') && retryAfter > 0) text += t.retryIn(retryAfter);
    return text;
  }

  async function reserve() {
    showError('');
    if (!canReserve()) {
      showError(t.noSlots);
      return;
    }
    if (!el.consent.checked) {
      showError(t.consentMissing);
      el.consent.focus();
      return;
    }
    var label = el.reserve.textContent;
    el.reserve.disabled = true;
    el.reserve.setAttribute('aria-busy', 'true');
    el.reserve.textContent = t.busy;
    var r = await getJson('/api/bridge/reserve', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
      body: JSON.stringify({ consent: true }),
      cache: 'no-store',
      credentials: 'same-origin',
    });
    el.reserve.textContent = label;
    el.reserve.removeAttribute('aria-busy');
    updateButton();
    var data = r.data;
    if (data && data.ok === true && typeof data.link === 'string' && data.link.indexOf(LINK_PREFIX) === 0) {
      showResult(data);
      return;
    }
    var code = data && typeof data.error === 'string' ? data.error : r.res ? 'other' : 'unavailable';
    var retryAfter = r.res ? Number(r.res.headers.get('Retry-After')) || 0 : 0;
    showError(errorText(code, retryAfter));
    if (code === 'full' || code === 'unknown' || code === 'closed' || code === 'off') loadCapacity();
  }

  /** QR-Code als SVG: dunkle Module als ein Pfad (zeilenweise zusammengefasst), 4 Module Ruhezone, immer hell. */
  function renderQr(container, text) {
    container.textContent = '';
    var lib = window.MeshQrCode;
    var qr = null;
    try {
      qr = lib && typeof lib.create === 'function' ? lib.create(text, { errorCorrectionLevel: 'M' }) : null;
    } catch (e) {
      qr = null;
    }
    if (!qr || !qr.modules) {
      container.hidden = true;
      return false;
    }
    var n = qr.modules.size;
    var data = qr.modules.data;
    var m = 4;
    var dim = n + 2 * m;
    var d = '';
    for (var y = 0; y < n; y++) {
      var x = 0;
      while (x < n) {
        if (!data[y * n + x]) {
          x++;
          continue;
        }
        var len = 1;
        while (x + len < n && data[y * n + x + len]) len++;
        d += 'M' + (x + m) + ' ' + (y + m) + 'h' + len + 'v1h-' + len + 'z';
        x += len;
      }
    }
    var svg = document.createElementNS(SVG_NS, 'svg');
    svg.setAttribute('viewBox', '0 0 ' + dim + ' ' + dim);
    svg.setAttribute('shape-rendering', 'crispEdges');
    svg.setAttribute('aria-hidden', 'true');
    svg.setAttribute('focusable', 'false');
    var bg = document.createElementNS(SVG_NS, 'rect');
    bg.setAttribute('width', String(dim));
    bg.setAttribute('height', String(dim));
    bg.setAttribute('fill', '#ffffff');
    var path = document.createElementNS(SVG_NS, 'path');
    path.setAttribute('d', d);
    path.setAttribute('fill', '#111b21');
    svg.appendChild(bg);
    svg.appendChild(path);
    container.appendChild(svg);
    container.hidden = false;
    return true;
  }

  function pad(n) {
    return n < 10 ? '0' + n : String(n);
  }

  function tick() {
    if (!current) return;
    var left = Math.max(0, Math.round((current.deadline - Date.now()) / 1000));
    el.time.textContent = Math.floor(left / 60) + ':' + pad(left % 60);
    if (left <= 0) expire();
  }

  function stopTimer() {
    if (timer) clearInterval(timer);
    timer = null;
  }

  function showResult(data) {
    var expiresIn = Number(data.expiresIn);
    if (!(expiresIn > 0)) expiresIn = Math.max(0, Number(data.expiresAt) - Date.now()) || 30 * 60 * 1000;
    current = { link: data.link, deadline: Date.now() + expiresIn };
    el.resultTitle.textContent = t.ready(typeof data.name === 'string' ? data.name : '');
    el.open.setAttribute('href', data.link);
    el.linkText.value = data.link;
    el.copied.textContent = '';
    if (!renderQr(el.qr, data.link)) el.copied.textContent = t.noQr;
    el.form.hidden = true;
    el.expired.hidden = true;
    el.result.hidden = false;
    stopTimer();
    tick();
    timer = setInterval(tick, 1000);
    el.resultTitle.focus();
  }

  function expire() {
    stopTimer();
    current = null;
    el.qr.textContent = '';
    el.open.setAttribute('href', './');
    el.linkText.value = '';
    el.result.hidden = true;
    el.expired.hidden = false;
    el.expiredTitle.focus();
  }

  async function copy() {
    if (!current) return;
    try {
      await navigator.clipboard.writeText(current.link);
      el.copied.textContent = t.copied;
    } catch (e) {
      el.linkBox.open = true;
      el.linkText.focus();
      el.linkText.select();
      el.copied.textContent = t.copyManual;
    }
  }

  function again() {
    el.expired.hidden = true;
    el.form.hidden = false;
    showError('');
    loadCapacity();
    el.formTitle.focus();
  }

  document.addEventListener('DOMContentLoaded', function () {
    el = {
      form: $('bridge-form'),
      formTitle: $('bridge-form-title'),
      status: $('bridge-status'),
      offer: $('bridge-offer'),
      free: $('bridge-free'),
      freeCount: $('bridge-free-count'),
      freeText: $('bridge-free-text'),
      list: $('bridge-list'),
      someFull: $('bridge-some-full'),
      retry: $('bridge-retry'),
      consent: $('bridge-consent'),
      reserve: $('bridge-reserve'),
      error: $('bridge-error'),
      result: $('bridge-result'),
      resultTitle: $('bridge-result-title'),
      time: $('bridge-time'),
      qr: $('bridge-qr'),
      open: $('bridge-open'),
      copy: $('bridge-copy'),
      copied: $('bridge-copied'),
      linkBox: document.querySelector('.bridge-link'),
      linkText: $('bridge-link-text'),
      expired: $('bridge-expired'),
      expiredTitle: $('bridge-expired-title'),
      again: $('bridge-again'),
    };
    if (!el.form || !el.offer || !el.list) return;
    el.formTitle.setAttribute('tabindex', '-1');
    el.retry.addEventListener('click', loadCapacity);
    el.reserve.addEventListener('click', reserve);
    el.consent.addEventListener('change', function () {
      if (el.consent.checked) showError('');
    });
    el.copy.addEventListener('click', copy);
    el.again.addEventListener('click', again);
    // Link im Feld antippen: alles markieren.
    el.linkText.addEventListener('focus', function () {
      el.linkText.select();
    });
    loadCapacity();
  });
})();
