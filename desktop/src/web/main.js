'use strict';
/* global __MESHUP_RELAY__, __MESHUP_VERSION__ */

/**
 * Einstieg von MeshUp im Browser (https://meshup.3xd.eu/web/). Läuft vor der Oberfläche (src/renderer, im selben
 * app.js dahinter) und stellt window.meshup bereit – danach baut app.js alles auf wie am Computer.
 *
 * Hier außerdem, was es nur im Browser gibt: die Adresse des Mesh-Nodes (Standard beim Bauen festgelegt, zum
 * Testen ?relay=ws://127.0.0.1:…/ws – nur für diesen Aufruf, nicht gemerkt: ein fremder Link soll die Seite nicht
 * dauerhaft auf einen anderen Node stellen können), „nur ein Tab“ (tabs.js), die Bitte um Benachrichtigungen und
 * der Service Worker fürs App-Gerüst (PWA, ohne Nachrichten).
 */
const { WebClient } = require('./api');
const { TabLock } = require('./tabs');
const { webUpdater } = require('./update');

const NOTIFY_ASKED_KEY = 'meshup.notifyAsked';
const DEFAULT_RELAY = typeof __MESHUP_RELAY__ === 'string' ? __MESHUP_RELAY__ : 'wss://mesh-node1.3xd.eu/ws';
const VERSION = typeof __MESHUP_VERSION__ === 'string' ? __MESHUP_VERSION__ : 'dev';

// Neue Version auf dem Server: Banner „Neue Version · Neu laden“ wie das Update am Computer (renderer/update.js liest
// das gleich beim Laden – deshalb hier, bevor die Oberfläche startet).
window.meshupUpdate = webUpdater({ version: VERSION });

function storage(fn, fallback = null) {
  try {
    return fn();
  } catch {
    return fallback;
  }
}

/** Mesh-Node: ?relay=… (wss://, ws:// nur für localhost) für diesen Aufruf, sonst der beim Bauen festgelegte. */
function relayUrl() {
  const param = new URLSearchParams(location.search).get('relay');
  try {
    const u = new URL(param);
    if (u.protocol === 'wss:' || (u.protocol === 'ws:' && /^(localhost|127\.0\.0\.1|\[::1\])$/.test(u.hostname))) return param;
  } catch {
    // kein gültiger Mesh-Node angegeben
  }
  return DEFAULT_RELAY;
}

const t = (key, params) => window.MeshI18n?.t(key, params) ?? key;

function el(tag, props = {}, ...children) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (k === 'class') node.className = v;
    else if (k.startsWith('on')) node.addEventListener(k.slice(2), v);
    else node.setAttribute(k, v);
  }
  node.append(...children.filter((c) => c != null));
  return node;
}

/** Vollbild-Hinweis über der Oberfläche (anderer Tab, abgemeldet, Fehler). */
function cover({ title, text, button, onClick }) {
  // Der Ladebildschirm (renderer/boot.js) wartete auf Chats, die so nicht kommen.
  globalThis.MeshBoot?.done();
  document.querySelector('.web-cover')?.remove();
  const box = el(
    'div',
    { class: 'web-cover', role: 'dialog' },
    el('div', { class: 'web-cover-card' }, el('div', { class: 'web-cover-logo' }), el('h2', {}, title), el('p', {}, text), button ? el('button', { class: 'web-cover-btn', onclick: onClick }, button) : null),
  );
  document.body.append(box);
  return box;
}

/** Dezente Bitte um Benachrichtigungen (nur auf Klick fragt der Browser). */
function notificationPrompt(client) {
  if (typeof Notification !== 'function' || Notification.permission !== 'default') return;
  const asked = Number(storage(() => localStorage.getItem(NOTIFY_ASKED_KEY)) || 0);
  if (Date.now() - asked < 7 * 24 * 3600 * 1000) return;
  if (document.querySelector('.web-notify')) return;
  const bar = el(
    'div',
    { class: 'web-notify', role: 'status' },
    el('span', {}, t('web_notify_text')),
    el(
      'button',
      {
        class: 'web-notify-on',
        onclick: () => {
          bar.remove();
          Notification.requestPermission().finally(() => client.pushState());
        },
      },
      t('web_notify_on'),
    ),
    el(
      'button',
      {
        class: 'web-notify-later',
        onclick: () => {
          storage(() => localStorage.setItem(NOTIFY_ASKED_KEY, String(Date.now())));
          bar.remove();
        },
      },
      t('web_notify_later'),
    ),
  );
  document.body.append(bar);
}

async function main() {
  const client = new WebClient({ relayUrl: relayUrl(), version: VERSION });
  window.meshup = client.api;
  window.meshupWeb = { version: VERSION, relay: client.relayUrl };
  const tabs = new TabLock();

  client.on('logout', () => {
    tabs.drop();
    // Neu laden: frischer Schlüssel, neuer QR-Code – von der alten Kopplung bleibt nichts.
    location.replace(location.pathname + location.search);
  });
  // Ein anderes Handy wurde gekoppelt (api.js forgetAccount): neu laden – nichts vom bisherigen Konto bleibt in der Oberfläche.
  client.on('reset', () => location.reload());
  tabs.onTakenOver = () => {
    client.shutdown();
    // Der Speicher gehört jetzt dem anderen Tab: hier keine Entwürfe mehr schreiben (sonst überschrieb dieser Tab dessen
    // neuere – und nach dem Abmelden dort stand der alte Entwurf wieder im localStorage).
    client.drafts.discard();
    cover({ title: t('web_other_tab_title'), text: t('web_other_tab_text'), button: t('web_use_here'), onClick: () => location.reload() });
  };
  client.on('state', (st) => {
    if (st.paired) notificationPrompt(client);
  });

  if ('serviceWorker' in navigator && location.protocol !== 'file:') {
    navigator.serviceWorker.register('sw.js', { scope: './' }).catch((e) => console.warn('Service Worker:', e?.message || e));
  }

  let got = false;
  try {
    got = await tabs.tryAcquire();
  } catch (e) {
    console.warn('Tab-Sperre nicht verfügbar:', e?.message || e);
    got = true;
  }
  if (!got) {
    await new Promise((resolve) => {
      const box = cover({
        title: t('web_other_tab_title'),
        text: t('web_other_tab_text'),
        button: t('web_use_here'),
        onClick: async () => {
          box.querySelector('button').disabled = true;
          await tabs.takeOver();
          box.remove();
          resolve();
        },
      });
    });
  }
  try {
    await client.start();
  } catch (e) {
    console.error(e);
    cover({ title: t('web_start_failed'), text: String(e?.message || e), button: t('web_reload'), onClick: () => location.reload() });
  }
}

main();
