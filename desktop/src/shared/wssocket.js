'use strict';

/**
 * Ein WebSocket des Browsers als „Socket“ wie net.Socket (on 'data'|'end'|'close'|'error', write, end,
 * destroy, writableLength) – damit der geteilte Code (link.js, relay.js) im Browser dieselben Bytes über den
 * Mesh-Node schickt wie am Computer über TCP. Jede write() wird eine Binär-Nachricht; der Node setzt daraus
 * wieder den Bytestrom zusammen (meshup_node, internal/ws). Läuft auch unter Node ≥ 22 (globales WebSocket) – so
 * prüfen die Tests die Browser-Variante gegen einen echten Mesh-Node.
 */
const bytes = require('./bytes');
const { Emitter } = require('./emitter');

const CONNECT_TIMEOUT_MS = 10000;

class WebSocketSocket extends Emitter {
  /**
   * Verbindet sich mit url (wss://…/ws bzw. ws://127.0.0.1:…/ws). label: Anzeige, woher die Verbindung kommt.
   * @returns {Promise<WebSocketSocket>}
   */
  static connect(url, { WebSocketImpl = globalThis.WebSocket, timeoutMs = CONNECT_TIMEOUT_MS, label = null } = {}) {
    return new Promise((resolve, reject) => {
      let ws;
      try {
        ws = new WebSocketImpl(url);
      } catch (e) {
        reject(e);
        return;
      }
      ws.binaryType = 'arraybuffer';
      const timer = setTimeout(() => {
        cleanup();
        try {
          ws.close();
        } catch {
          // schon zu
        }
        reject(Object.assign(new Error('Mesh-Node antwortet nicht'), { code: 'NODE_TIMEOUT' }));
      }, timeoutMs);
      const cleanup = () => {
        clearTimeout(timer);
        ws.onopen = null;
        ws.onerror = null;
        ws.onclose = null;
      };
      ws.onopen = () => {
        cleanup();
        resolve(new WebSocketSocket(ws, label || hostOf(url)));
      };
      ws.onerror = () => {
        cleanup();
        reject(Object.assign(new Error('Mesh-Node nicht erreichbar'), { code: 'NODE_UNREACHABLE' }));
      };
      ws.onclose = (e) => {
        cleanup();
        reject(Object.assign(new Error(`Mesh-Node hat abgelehnt (${e.code})`), { code: 'NODE_UNREACHABLE' }));
      };
    });
  }

  constructor(ws, label) {
    super();
    this.ws = ws;
    this.label = label;
    this.remoteAddress = label;
    this.remotePort = 0;
    this.destroyed = false;
    this.closeEmitted = false;
    ws.onmessage = (e) => {
      if (this.destroyed) return;
      const data = e.data instanceof ArrayBuffer ? new Uint8Array(e.data) : null;
      if (data?.length) this.emit('data', bytes.wrap(data));
    };
    ws.onerror = () => {
      if (!this.destroyed) this.emit('error', Object.assign(new Error('Verbindung zum Mesh-Node unterbrochen'), { code: 'NODE_LOST' }));
    };
    ws.onclose = () => this.finish();
  }

  get writable() {
    return !this.destroyed && this.ws.readyState === 1;
  }

  /** Was noch auf dem Weg zum Node wartet (Byte) – Anrufe verwerfen dann Bilder. */
  get writableLength() {
    return this.ws.bufferedAmount || 0;
  }

  write(data) {
    if (!this.writable) return false;
    this.ws.send(data);
    return true;
  }

  /** Letzte Bytes senden und schließen. */
  end(data) {
    if (data) this.write(data);
    if (this.destroyed) return;
    this.destroyed = true;
    try {
      this.ws.close(1000);
    } catch {
      // schon zu
    }
    // Das close-Ereignis des Browsers kommt erst, wenn der Node bestätigt; spätestens dann ist Schluss.
    setTimeout(() => this.finish(), 3000);
  }

  destroy(error) {
    if (error && !this.closeEmitted) this.emit('error', error);
    if (!this.destroyed) {
      this.destroyed = true;
      try {
        this.ws.close(1000);
      } catch {
        // schon zu
      }
    }
    this.finish();
  }

  setNoDelay() {
    return this;
  }

  finish() {
    this.destroyed = true;
    if (this.closeEmitted) return;
    this.closeEmitted = true;
    this.ws.onmessage = null;
    this.emit('end');
    this.emit('close');
  }
}

function hostOf(url) {
  try {
    return new URL(url).host;
  } catch {
    return 'Mesh-Node';
  }
}

module.exports = { WebSocketSocket, hostOf };
