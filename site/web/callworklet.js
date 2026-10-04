'use strict';
/* global MeshCallCodec, AudioWorkletProcessor, registerProcessor, sampleRate, currentFrame */

/*
 * Ton eines Anrufs im Audio-Thread, wie CallAudio.kt in der App: Das Mikrofon kommt in
 * 20-ms-Blöcken (16 kHz, 320 Abtastwerte) zu IMA-ADPCM und als Paket „seq | Block“ an die
 * Oberfläche, die es ans Handy gibt. Pakete vom Handy landen je Teilnehmer (k) in einem eigenen
 * Jitterpuffer; abgespielt wird die Summe. Dazu alle 100 ms die Pegel – für „spricht gerade“.
 *
 * Nachrichten von der Oberfläche: {type: 'packet', k, data} · {type: 'sending', on} ·
 * {type: 'drop', k} · {type: 'reset'} · {type: 'stop'}
 * An die Oberfläche: {type: 'packet', data} · {type: 'levels', mic, out, peers: [[k, Pegel, Statistik]]}
 */
const { FRAME, JitterBuffer, encoderState, adpcmEncode, audioPacket, meanLevel } = MeshCallCodec;

/** Pegel alle so viele Abtastwerte melden (100 ms). */
const LEVEL_EVERY = 1600;

class CallProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.alive = true;
    this.sending = false;
    this.seq = 0;
    this.encoder = encoderState();
    this.capture = new Int16Array(FRAME);
    this.filled = 0;
    this.micLevel = 0;
    this.outPeak = 0;
    this.peers = new Map();
    this.nextReport = 0;
    this.port.onmessage = (e) => this.onMessage(e.data);
  }

  onMessage(m) {
    switch (m?.type) {
      case 'packet': {
        let peer = this.peers.get(m.k);
        if (!peer) {
          peer = { buffer: new JitterBuffer(), frame: null, pos: FRAME, level: 0 };
          this.peers.set(m.k, peer);
        }
        peer.buffer.receive(m.data);
        break;
      }
      case 'sending':
        this.sending = !!m.on;
        break;
      case 'drop':
        this.peers.delete(m.k);
        break;
      case 'reset':
        this.peers.clear();
        break;
      case 'stop':
        this.alive = false;
        break;
      default:
    }
  }

  process(inputs, outputs) {
    const input = inputs[0] && inputs[0][0];
    if (input) this.record(input);
    const out = outputs[0] && outputs[0][0];
    if (out) this.play(out);
    if (currentFrame >= this.nextReport) {
      this.nextReport = currentFrame + LEVEL_EVERY;
      this.report();
    }
    return this.alive;
  }

  /** Mikrofon sammeln; ein voller 20-ms-Block geht kodiert hinaus (stumm: gar nichts, wie in der App). */
  record(input) {
    for (let i = 0; i < input.length; i++) {
      const v = input[i];
      this.capture[this.filled++] = v <= -1 ? -32768 : v >= 1 ? 32767 : Math.round(v * 32767);
      if (this.filled < FRAME) continue;
      this.filled = 0;
      this.micLevel = Math.max(this.micLevel, meanLevel(this.capture));
      if (!this.sending) continue;
      const packet = audioPacket(this.seq, adpcmEncode(this.capture, FRAME, this.encoder));
      this.seq = (this.seq + 1) & 0xffff;
      this.port.postMessage({ type: 'packet', data: packet }, [packet.buffer]);
    }
  }

  /** Alle Teilnehmer gemischt; jeder holt seinen nächsten Block, sobald der vorige gespielt ist. */
  play(out) {
    out.fill(0);
    for (const peer of this.peers.values()) {
      for (let i = 0; i < out.length; ) {
        if (peer.pos >= FRAME) {
          peer.frame = peer.buffer.next(((currentFrame + i) * 1000) / sampleRate);
          peer.pos = 0;
          if (peer.frame) peer.level = Math.max(peer.level, meanLevel(peer.frame));
        }
        const n = Math.min(out.length - i, FRAME - peer.pos);
        if (peer.frame) for (let j = 0; j < n; j++) out[i + j] += peer.frame[peer.pos + j] / 32768;
        peer.pos += n;
        i += n;
      }
    }
    for (let i = 0; i < out.length; i++) {
      const v = out[i] > 1 ? 1 : out[i] < -1 ? -1 : out[i];
      out[i] = v;
      const a = v < 0 ? -v : v;
      if (a > this.outPeak) this.outPeak = a;
    }
  }

  report() {
    const peers = [];
    for (const [k, peer] of this.peers) {
      const { stats, jitter, queue } = peer.buffer;
      peers.push([k, peer.level, { ...stats, target: jitter.target, queued: queue.length }]);
      peer.level = 0;
    }
    this.port.postMessage({ type: 'levels', mic: this.micLevel, out: this.outPeak, peers });
    this.micLevel = 0;
    this.outPeak = 0;
  }
}

registerProcessor('meshup-call', CallProcessor);
