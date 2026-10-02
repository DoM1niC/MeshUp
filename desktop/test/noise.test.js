'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const vector = require('./noise_xx_vector.json');
const { KeyPair, HandshakeState, EMPTY } = require('../src/main/noise');

const hex = (s) => Buffer.from(s, 'hex');

test('Noise_XX stimmt mit den cacophony-Testvektoren überein', () => {
  const init = new HandshakeState({
    initiator: true,
    prologue: hex(vector.init_prologue),
    s: KeyPair.fromPrivate(hex(vector.init_static)),
    e: KeyPair.fromPrivate(hex(vector.init_ephemeral)),
  });
  const resp = new HandshakeState({
    initiator: false,
    prologue: hex(vector.resp_prologue),
    s: KeyPair.fromPrivate(hex(vector.resp_static)),
    e: KeyPair.fromPrivate(hex(vector.resp_ephemeral)),
  });
  let initCiphers = null;
  let respCiphers = null;
  vector.messages.forEach((m, i) => {
    const payload = hex(m.payload);
    const expected = hex(m.ciphertext);
    if (!init.finished) {
      const [sender, receiver] = i % 2 === 0 ? [init, resp] : [resp, init];
      assert.deepEqual(sender.writeMessage(payload), expected, `Handshake-Nachricht ${i}`);
      assert.deepEqual(receiver.readMessage(expected), payload, `Handshake-Payload ${i}`);
      if (init.finished) {
        assert.deepEqual(init.handshakeHash, hex(vector.handshake_hash));
        assert.deepEqual(resp.handshakeHash, hex(vector.handshake_hash));
        initCiphers = init.split();
        respCiphers = resp.split();
      }
    } else {
      const [send, recv] = i % 2 === 0 ? [initCiphers.send, respCiphers.recv] : [respCiphers.send, initCiphers.recv];
      assert.deepEqual(send.encryptWithAd(EMPTY, payload), expected, `Transport-Nachricht ${i}`);
      assert.deepEqual(recv.decryptWithAd(EMPTY, expected), payload);
    }
  });
  assert.ok(init.finished && resp.finished);
});

test('Gegenseite kennt danach den statischen Schlüssel', () => {
  const a = KeyPair.generate();
  const b = KeyPair.generate();
  const prologue = Buffer.from('MeshUp-desktop/1');
  const init = new HandshakeState({ initiator: true, prologue, s: a });
  const resp = new HandshakeState({ initiator: false, prologue, s: b });
  resp.readMessage(init.writeMessage());
  assert.equal(init.readMessage(resp.writeMessage(Buffer.from('hallo'))).toString(), 'hallo');
  assert.equal(resp.readMessage(init.writeMessage(Buffer.from('{"x":1}'))).toString(), '{"x":1}');
  assert.deepEqual(init.remoteStaticKey, b.publicKey);
  assert.deepEqual(resp.remoteStaticKey, a.publicKey);
});

test('Manipulierter Chiffretext wird abgelehnt', () => {
  const prologue = Buffer.from('MeshUp-desktop/1');
  const init = new HandshakeState({ initiator: true, prologue, s: KeyPair.generate() });
  const resp = new HandshakeState({ initiator: false, prologue, s: KeyPair.generate() });
  resp.readMessage(init.writeMessage());
  const msg = resp.writeMessage(Buffer.from('geheim'));
  msg[msg.length - 1] ^= 1;
  assert.throws(() => init.readMessage(msg));
});

test('Falscher Prolog scheitert', () => {
  const init = new HandshakeState({ initiator: true, prologue: Buffer.from('A'), s: KeyPair.generate() });
  const resp = new HandshakeState({ initiator: false, prologue: Buffer.from('B'), s: KeyPair.generate() });
  resp.readMessage(init.writeMessage());
  assert.throws(() => init.readMessage(resp.writeMessage()));
});
