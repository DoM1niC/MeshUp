'use strict';

/**
 * mDNS-Eintrag „_meshup-desktop._tcp“, damit das Handy den Computer auch nach einem
 * Adresswechsel (anderes WLAN, neue DHCP-Adresse) wiederfindet. TXT k = Kennung des Schlüssels.
 */
const { Bonjour } = require('bonjour-service');

function advertise({ name, port, discoveryId, onError }) {
  const bonjour = new Bonjour({}, (e) => onError?.(e));
  const service = bonjour.publish({
    // Die Kennung im Namen verhindert Namenskonflikte mit anderen Computern im Netz.
    name: `${name} (${discoveryId.slice(0, 4)})`,
    type: 'meshup-desktop',
    port,
    txt: { k: discoveryId, v: '1' },
  });
  service.on?.('error', (e) => onError?.(e));
  return {
    stop: () =>
      new Promise((resolve) => {
        bonjour.unpublishAll(() => bonjour.destroy(() => resolve()));
      }),
  };
}

module.exports = { advertise };
