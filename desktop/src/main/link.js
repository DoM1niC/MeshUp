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
   *          port?: number, extraAddresses?: string[], appVersion?: string, timing?: typeof TIMING}} options
   */
  constructor({ identity, store, name, port = DEFAULT_PORT, extraAddresses = [], appVersion = null, timing = TIMING }) {
    super({ identity, store, name, appVersion, timing });
    this.preferredPort = port;
    this.extraAddresses = extraAddresses;
    this.server = null;
    this.port = 0;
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
    this.server?.close();
  }

  addresses() {
    return [...new Set([...this.extraAddresses, ...localAddresses(this.port)])].slice(0, 8);
  }
}

module.exports = { DesktopServer, Session, Liveness, Reader, frame, discoveryId, linkError, MAGIC, PROLOGUE, DEFAULT_PORT, TIMING };
