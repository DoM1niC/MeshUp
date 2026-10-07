'use strict';

/**
 * Neue Version von MeshUp im Browser erkennen – dieselbe Schnittstelle wie der Updater am Computer (preload.js
 * „meshupUpdate“), damit renderer/update.js das Banner „Neue Version · Neu laden“ und „Nach Updates suchen“ in
 * Einstellungen → Hilfe und Info zeigt. Eine offene Seite läuft sonst mit ihrem alten Code weiter, bis man sie neu lädt.
 *
 * Der Build legt version.json neben die Seite (tools/build-web.js); sie wird ohne Zwischenspeicher gelesen – beim Start
 * (nach [firstDelayMs]), alle [everyMs], wenn der Tab wieder sichtbar wird bzw. das Netz zurück ist, und auf Wunsch.
 * Weicht die Version dort von der laufenden ab, ist ein Update „ready“; „install“ lädt die Seite neu (der Service Worker
 * holt zuerst das Netz, sw.js).
 *
 * Zustand wie am Computer: {enabled, web: true, version, next, status: 'idle' | 'ready', error, reason}.
 */
function webUpdater({ version, url = 'version.json', fetchImpl = (...a) => fetch(...a), reload = () => location.reload(), firstDelayMs = 30000, everyMs = 15 * 60000, win = typeof window === 'undefined' ? null : window, doc = typeof document === 'undefined' ? null : document } = {}) {
  // Entwicklungsstand ohne Build (file://, „dev“): keine Updates.
  const enabled = !!version && version !== 'dev';
  let state = { enabled, web: true, version, next: null, status: 'idle', error: null, reason: enabled ? null : 'dev' };
  const listeners = new Set();
  let running = null;

  const set = (next) => {
    state = { ...state, ...next };
    for (const cb of listeners) {
      try {
        cb(state);
      } catch {
        // ein Zuhörer darf die anderen nicht aufhalten
      }
    }
  };

  /** Version auf dem Server lesen; {result: 'latest' | 'available' | 'error' | 'disabled', error?, state}. */
  async function check() {
    if (!enabled) return { result: 'disabled', state };
    if (running) return running;
    running = (async () => {
      let remote;
      try {
        const res = await fetchImpl(url, { cache: 'no-store' });
        if (!res.ok) throw Object.assign(new Error(`HTTP ${res.status}`), { code: res.status === 404 ? 'NO_FEED' : 'FAILED' });
        remote = String((await res.json())?.version || '');
        if (!remote) throw Object.assign(new Error('ohne Version'), { code: 'NO_FEED' });
      } catch (e) {
        const error = e?.code || 'OFFLINE';
        // Ein schon gefundenes Update bleibt stehen, auch wenn die nächste Abfrage scheitert.
        if (state.status !== 'ready') set({ error });
        return { result: 'error', error, state };
      }
      if (remote === version) {
        set({ status: 'idle', next: null, error: null });
        return { result: 'latest', state };
      }
      set({ status: 'ready', next: remote, error: null });
      return { result: 'available', state };
    })();
    try {
      return await running;
    } finally {
      running = null;
    }
  }

  if (enabled && win) {
    win.setTimeout(() => check(), firstDelayMs);
    win.setInterval(() => check(), everyMs);
    win.addEventListener('online', () => check());
    doc?.addEventListener('visibilitychange', () => doc.visibilityState === 'visible' && check());
  }

  return {
    state: async () => state,
    onState: (cb) => {
      listeners.add(cb);
      return () => listeners.delete(cb);
    },
    check,
    install: async () => {
      if (state.status !== 'ready') return false;
      reload();
      return true;
    },
  };
}

module.exports = { webUpdater };
