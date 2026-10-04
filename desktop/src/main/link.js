'use strict';

/**
 * Verbindung zum Handy im lokalen Netz. Der Computer lauscht per TCP, das Handy verbindet sich (es kennt
 * Adresse und Schlüssel aus dem QR-Code oder findet uns per mDNS). Protokoll, Kopplung, Sitzung und
 * Lebenszeichen stehen in src/shared/link.js – derselbe Code läuft in MeshUp im Browser, wo die
 * Verbindungen als Tunnel über den Mesh-Node kommen. Hier nur der TCP-Teil: Port, Adressen für den QR-Code.
 */
const net = require('node:net');
const os = require('node:os');
const { LinkEndpoint, Session, Liveness, Reader, frame, discoveryId, linkError, MAGIC, PROLOGUE, TIMING } = require('../shared/link');
const { RelayLink } = require('../shared/relay');

const DEFAULT_PORT = 47475;

/** Eigene IPv4-Adressen im lokalen Netz (für den QR-Code). */
function localAddresses(port) {
  const out = [];
  for (const list of Object.values(os.networkInterfaces())) {
    for (const a of list || []) {
      if (a.family === 'IPv4' && !a.internal) out.push(`${a.address}:${port}`);
    }
  }
  return out;
}

/**
 * Lauscht auf Verbindungen vom Handy (Ereignisse siehe LinkEndpoint: 'session', 'paired', 'pairing', 'closed',
 * 'rejected', 'unlinked', 'push').
 */
class DesktopServer extends LinkEndpoint {
  /**
   * @param {{identity: import('./noise').KeyPair, store: import('./store').Store, name: string,
   *          port?: number, extraAddresses?: string[], appVersion?: string, timing?: typeof TIMING, relay?: string|null}} options
   *   relay: „host:port“ eines Mesh-Nodes – dann ist der Computer auch unterwegs erreichbar (Vorschau, startRelay).
   */
  constructor({ identity, store, name, port = DEFAULT_PORT, extraAddresses = [], appVersion = null, timing = TIMING, relay = null }) {
    super({ identity, store, name, appVersion, timing, relay });
    this.preferredPort = port;
    this.extraAddresses = extraAddresses;
    this.server = null;
    this.port = 0;
    this.relayLink = null;
  }

  async start() {
    this.server = net.createServer((socket) => {
      this.accept(socket).catch((e) => {
        socket.destroy();
        this.emit('rejected', e);
      });
    });
    try {
      await this.listen(this.preferredPort);
    } catch (e) {
      if (e.code !== 'EADDRINUSE') throw e;
      await this.listen(0); // Port belegt: irgendeinen freien nehmen, steht ja im QR-Code und im mDNS-Eintrag.
    }
    this.port = this.server.address().port;
    this.rotateSecret();
  }

  listen(port) {
    return new Promise((resolve, reject) => {
      const onError = (e) => reject(e);
      this.server.once('error', onError);
      this.server.listen(port, () => {
        this.server.off('error', onError);
        resolve();
      });
    });
  }

  stop() {
    super.stop();
    this.relayLink?.stop();
    this.server?.close();
  }

  /**
   * Computer unterwegs (Vorschau): zusätzlich am Mesh-Node relay angemeldet (TCP wie die App), mit dem eigenen
   * Schlüssel. Das gekoppelte Handy (ab Stufe 9) beobachtet uns dort und verbindet sich durch einen Tunnel, wenn
   * es uns im lokalen Netz nicht findet – darin dasselbe Protokoll. Der QR-Code trägt dann zusätzlich r=1.
   */
  startRelay(dial = null) {
    if (!this.relay || this.relayLink) return this.relayLink;
    const i = this.relay.lastIndexOf(':');
    const host = i > 0 ? this.relay.slice(0, i).replace(/^\[|\]$/g, '') : this.relay;
    const port = i > 0 ? Number(this.relay.slice(i + 1)) : 47480;
    this.relayLink = new RelayLink({
      identity: this.identity,
      dial:
        dial ||
        (() =>
          new Promise((resolve, reject) => {
            const socket = net.connect({ host, port });
            socket.once('connect', () => resolve(socket));
            socket.once('error', reject);
          })),
      onTunnel: (socket) =>
        this.accept(socket).catch((e) => {
          socket.destroy();
          this.emit('rejected', e);
        }),
    });
    const watch = () => this.relayLink.watch(this.store.phone ? [this.store.phone.key] : []);
    this.on('paired', watch);
    this.on('unlinked', watch);
    this.on('pairing', watch);
    watch();
    this.relayLink.start();
    return this.relayLink;
  }

  addresses() {
    return [...new Set([...this.extraAddresses, ...localAddresses(this.port)])].slice(0, 8);
  }
}

module.exports = { DesktopServer, Session, Liveness, Reader, frame, discoveryId, linkError, MAGIC, PROLOGUE, DEFAULT_PORT, TIMING };
