'use strict';

/**
 * Kleine echte Proxys für Tests (relay/test/proxy-dial.test.js, desktop/test/proxy*.test.js): SOCKS5 (RFC 1928/1929)
 * und HTTP CONNECT, beide nur auf 127.0.0.1. Sie lösen keine Namen auf – hosts ordnet Testnamen Adressen zu (sonst
 * „Rechner nicht erreichbar“) –, und merken sich jede Anfrage in seen: {host, port, atyp?, auth}. eager: Die Antwort des
 * Proxys und die ersten Bytes des Ziels gehen in einem Stück raus (prüft, dass dialViaProxy nichts verschluckt).
 * Dazu ein Testzertifikat für „tls.test“ (selbstsigniert, EC P-256, gültig bis 2126) und ein Echo-Server.
 */
const net = require('node:net');
const http = require('node:http');

const TLS_CERT = `-----BEGIN CERTIFICATE-----
MIIBcTCCARegAwIBAgIUOxVZc5QclBpzYOyZx88XTpe1l3EwCgYIKoZIzj0EAwIw
EzERMA8GA1UEAwwIdGxzLnRlc3QwIBcNMjYxMTEyMjEyOTA3WhgPMjEyNjEwMTky
MTI5MDdaMBMxETAPBgNVBAMMCHRscy50ZXN0MFkwEwYHKoZIzj0CAQYIKoZIzj0D
AQcDQgAEhYa+XITk81EDyMZP2j0ti3ZDlijc9EJVED5KUyZtHyOcMADXmjS8+z5P
icUgnBaMXOoYAbtzZvPNsbKzXJub26NHMEUwHQYDVR0OBBYEFCQynXyBueKD8ZIV
vQvvwkUe6tORMA8GA1UdEwEB/wQFMAMBAf8wEwYDVR0RBAwwCoIIdGxzLnRlc3Qw
CgYIKoZIzj0EAwIDSAAwRQIhAI9framZdewT4V9eWHa+iKJSEPFDWzyGGuRGP9Pr
TPcLAiBgaKDF2J7ahrvEvu5NEDAUzcLGbEG+ZpdHVUvpWII5uA==
-----END CERTIFICATE-----
`;
const TLS_KEY = `-----BEGIN PRIVATE KEY-----
MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgWFMrNO6iey50/+rH
vv7twoqqiqtJbWPT8qoJcc1fZBOhRANCAASFhr5chOTzUQPIxk/aPS2LdkOWKNz0
QlUQPkpTJm0fI5wwANeaNLz7Pk+JxSCcFoxc6hgBu3Nm882xsrNcm5vb
-----END PRIVATE KEY-----
`;

function listen(server) {
  return new Promise((resolve) => server.listen(0, '127.0.0.1', () => resolve(server.address().port)));
}

/** Liest genau n Bytes (pausierter Socket). */
function take(socket, n, state) {
  return new Promise((resolve, reject) => {
    const tryRead = () => {
      while (state.buf.length < n) {
        const chunk = socket.read();
        if (chunk === null) return;
        state.buf = Buffer.concat([state.buf, chunk]);
      }
      socket.off('readable', tryRead);
      socket.off('end', onEnd);
      const out = state.buf.subarray(0, n);
      state.buf = state.buf.subarray(n);
      resolve(out);
    };
    const onEnd = () => {
      socket.off('readable', tryRead);
      reject(new Error('Ende'));
    };
    socket.on('readable', tryRead);
    socket.once('end', onEnd);
    tryRead();
  });
}

/** Zieladresse für einen Namen bzw. ein Literal: hosts[name], IP-Literale nur, wenn literals erlaubt. */
function target(hosts, host, literals) {
  if (Object.hasOwn(hosts, host)) return hosts[host];
  if (literals && net.isIP(host)) return host;
  return null;
}

/** Verbindet zum Ziel; eager: erstes Stück des Ziels gleich mit der Antwort des Proxys zusammen schicken. */
function bridge(client, address, port, reply, eager, rest = Buffer.alloc(0)) {
  return new Promise((resolve) => {
    let connected = false;
    const upstream = net.connect({ host: address, port }, () => {
      connected = true;
      const go = () => {
        if (rest.length) upstream.write(rest);
        client.pipe(upstream);
        upstream.pipe(client);
        resolve(true);
      };
      if (!eager) {
        client.write(reply);
        go();
        return;
      }
      upstream.once('data', (first) => {
        client.write(Buffer.concat([reply, first]));
        go();
      });
    });
    // Vor dem Verbinden: der Aufrufer antwortet mit einem Fehler; danach ist die Verbindung einfach weg.
    upstream.on('error', () => {
      if (connected) client.destroy();
      resolve(false);
    });
    client.on('error', () => upstream.destroy());
    client.on('close', () => upstream.destroy());
  });
}

/**
 * SOCKS5-Proxy. users: {name: passwort} → Anmeldung Pflicht. hosts: {name: adresse}. literals: IP-Literale durchlassen
 * (Standard ja). silent: nimmt an, antwortet aber nie (Zeitüberschreitung).
 */
async function startSocksProxy({ users = null, hosts = {}, literals = true, eager = false, silent = false } = {}) {
  const seen = [];
  const sockets = new Set();
  const server = net.createServer(async (client) => {
    sockets.add(client);
    client.on('close', () => sockets.delete(client));
    client.on('error', () => {});
    if (silent) return;
    const state = { buf: Buffer.alloc(0) };
    try {
      const [ver, n] = await take(client, 2, state);
      if (ver !== 5) return client.destroy();
      const methods = [...(await take(client, n, state))];
      let auth = null;
      if (users) {
        if (!methods.includes(2)) return client.end(Buffer.from([5, 0xff]));
        client.write(Buffer.from([5, 2]));
        const [, ulen] = await take(client, 2, state);
        const user = (await take(client, ulen, state)).toString();
        const [plen] = await take(client, 1, state);
        const pass = (await take(client, plen, state)).toString();
        const ok = Object.hasOwn(users, user) && users[user] === pass;
        client.write(Buffer.from([1, ok ? 0 : 1]));
        if (!ok) return client.end();
        auth = user;
      } else {
        if (!methods.includes(0)) return client.end(Buffer.from([5, 0xff]));
        client.write(Buffer.from([5, 0]));
      }
      const [, cmd, , atyp] = await take(client, 4, state);
      let host;
      if (atyp === 1) host = [...(await take(client, 4, state))].join('.');
      else if (atyp === 4) {
        const b = await take(client, 16, state);
        host = Array.from({ length: 8 }, (_, i) => b.readUInt16BE(i * 2).toString(16)).join(':');
        host = net.isIP(host) ? new URL(`http://[${host}]`).hostname.slice(1, -1) : host;
      } else {
        const [len] = await take(client, 1, state);
        host = (await take(client, len, state)).toString();
      }
      const port = (await take(client, 2, state)).readUInt16BE(0);
      seen.push({ host, port, atyp, auth });
      const ok = Buffer.from([5, 0, 0, 1, 127, 0, 0, 1, 0, 0]);
      if (cmd !== 1) return client.end(Buffer.from([5, 7, 0, 1, 0, 0, 0, 0, 0, 0]));
      const address = target(hosts, host, literals);
      if (!address) return client.end(Buffer.from([5, 4, 0, 1, 0, 0, 0, 0, 0, 0]));
      if (!(await bridge(client, address, port, ok, eager, state.buf))) client.end(Buffer.from([5, 5, 0, 1, 0, 0, 0, 0, 0, 0]));
    } catch {
      client.destroy();
    }
  });
  const port = await listen(server);
  return {
    port,
    seen,
    url: (auth = '') => `socks5://${auth ? `${auth}@` : ''}127.0.0.1:${port}`,
    close: () => {
      for (const s of sockets) s.destroy();
      server.close();
    },
  };
}

/** HTTP-Proxy nur mit CONNECT (Klartext-Anfragen in Proxy-Form lehnt er mit 405 ab). users: {name: passwort}. */
async function startHttpProxy({ users = null, hosts = {}, literals = true, eager = false } = {}) {
  const seen = [];
  const sockets = new Set();
  const server = http.createServer((req, res) => {
    seen.push({ plain: req.url });
    res.writeHead(405).end();
  });
  server.on('connection', (s) => {
    sockets.add(s);
    s.on('close', () => sockets.delete(s));
  });
  server.on('connect', async (req, client, head) => {
    client.on('error', () => {});
    let auth = null;
    if (users) {
      const m = /^Basic (.+)$/.exec(req.headers['proxy-authorization'] || '');
      const [user, ...rest] = m ? Buffer.from(m[1], 'base64').toString().split(':') : [];
      if (!m || !Object.hasOwn(users, user) || users[user] !== rest.join(':')) {
        client.end('HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm="test"\r\nContent-Length: 0\r\n\r\n');
        seen.push({ target: req.url, denied: true });
        return;
      }
      auth = user;
    }
    const m = /^(\[[^\]]+\]|[^:]+):(\d+)$/.exec(req.url);
    const host = m ? m[1].replace(/^\[(.*)\]$/, '$1') : '';
    const port = m ? Number(m[2]) : 0;
    seen.push({ host, port, target: req.url, hostHeader: req.headers.host, auth });
    const address = target(hosts, host, literals);
    if (!address) return client.end('HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n');
    if (!(await bridge(client, address, port, Buffer.from('HTTP/1.1 200 Connection established\r\n\r\n'), eager, head))) {
      client.end('HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n');
    }
  });
  const port = await listen(server);
  return {
    port,
    seen,
    url: (auth = '') => `http://${auth ? `${auth}@` : ''}127.0.0.1:${port}`,
    close: () => {
      for (const s of sockets) s.destroy();
      server.close();
    },
  };
}

/** Echo-Server; greeting: gleich nach dem Verbinden senden. connections zählt die Verbindungen. */
async function startEcho({ greeting = null } = {}) {
  const sockets = new Set();
  const counter = { connections: 0 };
  const server = net.createServer((s) => {
    counter.connections++;
    sockets.add(s);
    s.on('close', () => sockets.delete(s));
    s.on('error', () => {});
    if (greeting) s.write(greeting);
    s.pipe(s);
  });
  const port = await listen(server);
  return Object.assign(counter, {
    port,
    close: () => {
      for (const s of sockets) s.destroy();
      server.close();
    },
  });
}

module.exports = { startSocksProxy, startHttpProxy, startEcho, listen, TLS_CERT, TLS_KEY };
