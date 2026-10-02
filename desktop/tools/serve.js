'use strict';

/**
 * Kopfloser Desktop-Server zum Testen mit einem echten Handy oder Emulator – ohne Electron:
 *
 *   node tools/serve.js [--addr 10.0.2.2:47475] [--dir /tmp/meshup-serve] [--send "Hallo vom Computer"]
 *
 * Gibt den Kopplungs-Link aus (als Deep-Link aufs Handy schicken oder als QR scannen), meldet
 * Verbindungen und Ereignisse und fragt nach dem Verbinden Profil und Chats ab. Mit --send geht
 * eine Nachricht in den ersten Chat.
 */
const os = require('node:os');
const path = require('node:path');
const { Store } = require('../src/main/store');
const { DesktopServer } = require('../src/main/link');

function arg(name, fallback = null) {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 ? process.argv[i + 1] : fallback;
}

(async () => {
  const dir = arg('dir', path.join(os.tmpdir(), 'meshup-serve'));
  const extra = (arg('addr', '') || '').split(',').filter(Boolean);
  const store = new Store(dir);
  const server = new DesktopServer({ identity: store.identity(), store, name: `Test · ${os.hostname()}`, port: Number(arg('port', 47475)), extraAddresses: extra });
  server.on('pairing', (p) => console.log(`\nKopplungs-Link (gültig bis ${new Date(p.expires).toLocaleTimeString('de-DE')}):\n${p.uri}\n`));
  server.on('rejected', (e) => console.log('Abgelehnt:', e.message));
  server.on('paired', (s) => console.log('Gekoppelt mit', s.phoneName));
  server.on('closed', (s) => console.log('Getrennt von', s.phoneName));
  server.on('session', async (session) => {
    console.log(`Verbunden mit ${session.phoneName} (${session.address})`);
    session.on('event', (m) => {
      const detail = m.e === 'chats' ? `${m.chats.length} Chats` : m.e === 'messages' ? `${m.messages.length} Nachrichten in ${m.chat}` : m.name;
      console.log(`Ereignis ${m.e}: ${detail}`);
    });
    try {
      const profile = await session.request('profile');
      console.log('Profil:', profile.name, profile.shortId);
      const { chats } = await session.request('chats');
      for (const c of chats) console.log(` · ${c.title}${c.group ? ' (Gruppe)' : ''}: ${c.lastText ?? ''} [${c.unread} ungelesen${c.status ? `, ${c.status}` : ''}]`);
      if (chats.length) {
        const open = await session.request('open', { chat: chats[0].id, limit: 20 });
        console.log(`Geöffnet: ${chats[0].title} mit ${open.messages.length} Nachrichten, letzte: ${JSON.stringify(open.messages.at(-1)?.text)}`);
        const text = arg('send');
        if (text) console.log('Gesendet:', await session.request('send', { chat: chats[0].id, text }));
      }
    } catch (e) {
      console.log('Fehler:', e.message);
    }
  });
  await server.start();
  console.log(`Lausche auf Port ${server.port}, Adressen: ${server.addresses().join(', ')}`);
  console.log(store.phone ? `Gekoppeltes Handy: ${store.phone.name}` : 'Noch kein Handy gekoppelt.');
})();
