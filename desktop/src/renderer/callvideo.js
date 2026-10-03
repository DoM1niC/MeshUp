'use strict';
/* global MeshCallCodec */

/*
 * Bild eines Videoanrufs (nur 1:1), wie CallVideo.kt in der App. Senden: Kamera → H.264 mit
 * WebCodecs (Constrained Baseline, Annex B, Echtzeit) → SPS/PPS als config abgetrennt →
 * Fragmente nach VideoPackets → Handy. Empfangen: Fragmente zusammensetzen → VideoDecoder →
 * Zeichenfläche, gedreht wie vom Sender angegeben. Die Bitrate folgt der Leitung wie in der App:
 * senken bei Stau oder verworfenen Bildern, danach langsam wieder hoch.
 */
const MeshVideoCall = (() => {
  const C = MeshCallCodec;
  const CODEC = 'avc1.42E01F';
  /** Schlüsselbild spätestens alle 2 s – so steigt ein Empfänger auch ohne Nachfrage bald ein. */
  const KEYFRAME_INTERVAL_MS = 2000;
  /** Mehr Bilder warten nicht im Encoder bzw. Decoder; sonst wächst nur die Verzögerung. */
  const ENCODE_QUEUE = 2;
  const DECODE_QUEUE = 6;
  const MAX_META = 32;
  const MAX_FAILURES = 3;

  /**
   * Größe für den Encoder: Kamerabild in das Profil eingepasst (Querformat wie in der App, ein
   * hochkant liegendes Bild entsprechend), auf Vielfache von 16 abgerundet; dazu der mittige
   * Ausschnitt der Kamera im selben Seitenverhältnis (gerade Werte – sonst passt die Farbebene nicht).
   */
  function encodeSize(rect, profile) {
    const w = rect.width;
    const h = rect.height;
    if (!w || !h) return null;
    const pw = w >= h ? profile.width : profile.height;
    const ph = w >= h ? profile.height : profile.width;
    const scale = Math.min(1, pw / w, ph / h);
    const width = Math.floor((w * scale) / 16) * 16;
    const height = Math.floor((h * scale) / 16) * 16;
    if (width < 16 || height < 16) return null;
    let cw = w;
    let ch = h;
    if (w * height > h * width) cw = Math.round((h * width) / height);
    else ch = Math.round((w * height) / width);
    cw &= ~1;
    ch &= ~1;
    const x = (rect.x + ((w - cw) >> 1)) & ~1;
    const y = (rect.y + ((h - ch) >> 1)) & ~1;
    return { width, height, rect: { x, y, width: cw, height: ch } };
  }

  class VideoCall {
    /**
     * @param {{sendFrame: (fragments: Uint8Array[]) => void, sendSignal: (type: number) => void,
     *          onChange: () => void, onError: (kind: 'camera'|'send'|'receive', error: any) => void}} hooks
     */
    constructor({ sendFrame, sendSignal, onChange, onError }) {
      this.sendFrame = sendFrame;
      this.sendSignal = sendSignal;
      this.onChange = onChange;
      this.onError = onError;
      this.started = performance.now();
      this.released = false;
      // Senden
      this.profile = null;
      this.cameraWanted = false;
      this.stream = null;
      this.cameraStarting = false;
      this.sending = false;
      this.reader = null;
      this.readerTrack = null;
      this.encoder = null;
      this.encoderKey = '';
      this.encoderConfig = null;
      this.encoderSize = null;
      this.rate = null;
      this.seq = 0;
      this.nextFrameAt = 0;
      this.lastKeyAt = -Infinity;
      this.awaitingKeyframe = false;
      this.config = null;
      this.encodeFailures = 0;
      this.sendGaveUp = false;
      // Empfangen
      this.reassembler = new C.VideoReassembler(() => performance.now());
      this.delays = new C.VideoDelayMonitor(() => performance.now());
      this.decoder = null;
      this.decoderConfig = null;
      this.decoderSize = '';
      this.waitKey = true;
      this.meta = [];
      this.decodeFailures = 0;
      this.receiveGaveUp = false;
      this.canvas = null;
      this.ctx = null;
      /** Was gerade von der Gegenseite zu sehen ist: {width, height, rotation} oder null. */
      this.remote = null;
      this.stats = { sent: 0, sentKeys: 0, dropped: 0, fragmentsIn: 0, framesIn: 0, decoded: 0, drawn: 0, keyRequests: 0, slowReports: 0, bitrate: 0, size: null };
    }

    // ---------------------------------------------------------------- Senden

    /** Qualität für die aktuelle Verbindung; null = gerade kein Video (Bluetooth). */
    setProfile(profile) {
      const p = profile && profile.width > 0 && profile.height > 0 && profile.fps > 0 && profile.bitrate > 0 ? profile : null;
      this.profile = p;
      if (!p) this.releaseEncoder();
    }

    /** Eigene Kamera an (auch für die Vorschau) oder aus. */
    setCamera(on) {
      this.cameraWanted = !!on && !this.released;
      if (this.cameraWanted && !this.stream && !this.cameraStarting) this.openCamera();
      else if (!this.cameraWanted && (this.stream || this.cameraStarting)) this.closeCamera();
    }

    async openCamera() {
      this.cameraStarting = true;
      const p = this.profile || { width: 640, height: 480, fps: 24 };
      try {
        const stream = await navigator.mediaDevices.getUserMedia({
          video: { width: { ideal: p.width }, height: { ideal: p.height }, frameRate: { ideal: Math.max(24, p.fps) } },
        });
        if (this.released || !this.cameraWanted || !this.cameraStarting) {
          stream.getTracks().forEach((track) => track.stop());
          return;
        }
        this.stream = stream;
        stream.getVideoTracks()[0]?.addEventListener('ended', () => {
          if (this.stream !== stream) return;
          this.closeCamera();
          this.onError('camera', new Error('Kamera beendet'));
        });
        if (this.sending) this.startReading();
        this.onChange();
      } catch (e) {
        if (this.cameraStarting && !this.released) {
          this.cameraWanted = false;
          this.onError('camera', e);
        }
      } finally {
        this.cameraStarting = false;
      }
    }

    closeCamera() {
      this.cameraStarting = false;
      this.stopReading();
      this.releaseEncoder();
      const stream = this.stream;
      this.stream = null;
      stream?.getTracks().forEach((track) => track.stop());
      if (stream) this.onChange();
    }

    /** Nur senden, wenn verbunden, die Kamera an und ein Profil da ist. */
    setSending(on) {
      const next = !!on && !this.released;
      if (this.sending === next) return;
      this.sending = next;
      if (next) {
        // Wieder (oder erstmals) senden: volle Bitrate, frischer Encoder beginnt mit einem Schlüsselbild.
        this.rate?.onNewPath();
        if (this.stream) this.startReading();
      } else {
        this.stopReading();
        this.releaseEncoder();
      }
    }

    startReading() {
      const track = this.stream?.getVideoTracks()[0];
      if (this.reader || !track || track.readyState !== 'live') return;
      // Eigene Kopie der Spur: Abbrechen des Lesens beendet sie, die Vorschau bleibt.
      const copy = track.clone();
      const reader = new MediaStreamTrackProcessor({ track: copy }).readable.getReader();
      this.reader = reader;
      this.readerTrack = copy;
      (async () => {
        try {
          for (;;) {
            const { value: frame, done } = await reader.read();
            if (done) break;
            if (this.reader !== reader) {
              frame.close();
              break;
            }
            this.onCameraFrame(frame);
          }
        } catch {
          // Kamera beendet oder Lesen abgebrochen.
        }
      })();
    }

    stopReading() {
      const reader = this.reader;
      this.reader = null;
      reader?.cancel().catch(() => {});
      this.readerTrack?.stop();
      this.readerTrack = null;
    }

    onCameraFrame(frame) {
      try {
        const p = this.profile;
        if (!this.sending || this.released || this.sendGaveUp || !p) return;
        const now = performance.now();
        // Bildrate begrenzen (Kameras liefern meist 30/s), ohne nach Pausen nachzuholen.
        if (now < this.nextFrameAt) return;
        const interval = 1000 / p.fps;
        this.nextFrameAt = Math.max(this.nextFrameAt + interval, now - interval / 2);
        const size = encodeSize(frame.visibleRect || { x: 0, y: 0, width: frame.displayWidth, height: frame.displayHeight }, p);
        if (!size) return;
        const encoder = this.encoderFor(size, p);
        if (!encoder || encoder.encodeQueueSize > ENCODE_QUEUE) return;
        const { changed, keyframe } = this.rate.adapt(now);
        if (changed) this.applyBitrate();
        const key = keyframe || now - this.lastKeyAt >= KEYFRAME_INTERVAL_MS;
        // Anzeigegröße ausdrücklich: Liefert die Aufnahme verkleinert (Anzeige kleiner als der sichtbare
        // Bereich, z. B. 480×360 aus 640×480), scheitert Chromium sonst beim Ausschnitt.
        const input = new VideoFrame(frame, { visibleRect: size.rect, displayWidth: size.width, displayHeight: size.height, timestamp: Math.round((now - this.started) * 1000) });
        try {
          encoder.encode(input, { keyFrame: key });
        } finally {
          input.close();
        }
        if (key) this.lastKeyAt = now;
      } catch (e) {
        this.encoderFailed(e);
      } finally {
        frame.close();
      }
    }

    encoderFor(size, p) {
      const key = `${size.width}x${size.height}/${p.width}x${p.height}@${p.fps}/${p.bitrate}`;
      if (this.encoder && this.encoder.state !== 'closed' && this.encoderKey === key) return this.encoder;
      this.releaseEncoder();
      if (this.rate) this.rate.setProfile(p.bitrate);
      else this.rate = new C.BitrateControl(p.bitrate);
      const encoder = new VideoEncoder({
        output: (chunk) => this.onEncoded(encoder, chunk),
        error: (e) => {
          if (this.encoder === encoder) this.encoderFailed(e);
        },
      });
      this.encoderConfig = {
        codec: CODEC,
        width: size.width,
        height: size.height,
        bitrate: this.rate.bitrate,
        framerate: p.fps,
        latencyMode: 'realtime',
        bitrateMode: 'constant',
        avc: { format: 'annexb' },
        // Nach einem Fehler mit dem Software-Encoder weiter.
        ...(this.encodeFailures > 0 ? { hardwareAcceleration: 'prefer-software' } : {}),
      };
      encoder.configure(this.encoderConfig);
      this.encoder = encoder;
      this.encoderKey = key;
      this.encoderSize = size;
      this.awaitingKeyframe = false;
      this.lastKeyAt = -Infinity;
      this.stats.bitrate = this.rate.bitrate;
      this.stats.size = `${size.width}x${size.height}`;
      return encoder;
    }

    applyBitrate() {
      if (!this.encoder || this.encoder.state !== 'configured') return;
      this.encoderConfig = { ...this.encoderConfig, bitrate: this.rate.bitrate };
      this.encoder.configure(this.encoderConfig);
      this.stats.bitrate = this.rate.bitrate;
    }

    onEncoded(encoder, chunk) {
      if (encoder !== this.encoder || !this.sending) return;
      const key = chunk.type === 'key';
      // Nach einem verworfenen Bild wären die folgenden für den Empfänger nur Bildsalat.
      if (this.awaitingKeyframe && !key) return;
      const bytes = new Uint8Array(chunk.byteLength);
      chunk.copyTo(bytes);
      let data = bytes;
      if (key) {
        // Wie MediaCodec in der App: SPS/PPS getrennt vom Bild, mit jedem Schlüsselbild.
        const split = C.splitConfig(bytes);
        if (split.config) this.config = split.config;
        data = split.data;
      }
      const frame = {
        seq: this.seq,
        timestampMs: Math.floor(chunk.timestamp / 1000) >>> 0,
        keyframe: key,
        rotation: 0,
        width: this.encoderSize.width,
        height: this.encoderSize.height,
        config: key ? this.config : null,
        data,
      };
      const packets = C.splitFrame(frame, this.profile?.maxPacket || C.MAX_PACKET);
      if (!packets.length) {
        this.onDropped();
        return;
      }
      this.sendFrame(packets);
      this.seq = (this.seq + 1) >>> 0;
      if (key) this.awaitingKeyframe = false;
      this.stats.sent++;
      if (key) this.stats.sentKeys++;
      this.encodeFailures = 0;
    }

    encoderFailed(e) {
      console.warn('Video-Encoder gescheitert:', e?.message || e);
      this.releaseEncoder();
      if (++this.encodeFailures >= MAX_FAILURES && !this.sendGaveUp) {
        this.sendGaveUp = true;
        this.onError('send', e);
      }
    }

    releaseEncoder() {
      const encoder = this.encoder;
      this.encoder = null;
      this.encoderKey = '';
      if (encoder && encoder.state !== 'closed') encoder.close();
    }

    /** Die Gegenseite braucht ein Schlüsselbild (höchstens eines pro Sekunde). */
    requestKeyframe() {
      this.rate?.requestKeyframe();
    }

    /** Bei der Gegenseite kommen die Bilder immer später an: Bitrate senken. */
    onRemoteSlow() {
      this.rate?.onRemoteSlow();
    }

    /** Das Handy (oder die eigene Leitung) wurde ein Bild nicht los: weniger Bitrate, weiter mit Schlüsselbild. */
    onDropped() {
      this.stats.dropped++;
      if (!this.rate) return;
      this.awaitingKeyframe = true;
      this.rate.requestKeyframe();
      if (this.rate.lower(performance.now())) this.applyBitrate();
    }

    // ---------------------------------------------------------------- Empfangen

    /** Ein Fragment vom Handy. */
    receive(bytes) {
      if (this.released) return;
      this.stats.fragmentsIn++;
      const frame = this.reassembler.accept(bytes);
      if (frame) {
        this.stats.framesIn++;
        if (this.delays.onFrame(frame.timestampMs)) {
          this.stats.slowReports++;
          this.sendSignal(C.SIGNAL.VIDEO_SLOW);
        }
        this.decode(frame);
      }
      if (this.reassembler.takeKeyframeRequest()) {
        this.stats.keyRequests++;
        this.sendSignal(C.SIGNAL.KEYFRAME);
      }
    }

    decode(frame) {
      if (this.receiveGaveUp) return;
      const size = `${frame.width}x${frame.height}`;
      const restart =
        !this.decoder ||
        this.decoder.state === 'closed' ||
        (frame.keyframe && frame.config && (!C.sameBytes(frame.config, this.decoderConfig) || size !== this.decoderSize));
      if (restart) {
        if (!frame.keyframe) {
          this.needKeyframe();
          return;
        }
        if (!this.startDecoder(frame, size)) return;
      }
      if (this.waitKey && !frame.keyframe) return;
      if (this.decoder.decodeQueueSize >= DECODE_QUEUE) {
        // Decoder kommt nicht nach: verwerfen und mit dem nächsten Schlüsselbild weiter.
        this.needKeyframe();
        return;
      }
      const config = frame.config || this.decoderConfig;
      const data = frame.keyframe && config ? C.concatBytes(config, frame.data) : frame.data;
      const timestamp = frame.timestampMs * 1000;
      this.meta.push({ timestamp, rotation: frame.rotation, width: frame.width, height: frame.height });
      if (this.meta.length > MAX_META) this.meta.shift();
      try {
        this.decoder.decode(new EncodedVideoChunk({ type: frame.keyframe ? 'key' : 'delta', timestamp, data }));
      } catch (e) {
        this.decoderFailed(e);
        return;
      }
      if (frame.keyframe) this.waitKey = false;
    }

    needKeyframe() {
      this.waitKey = true;
      this.reassembler.needKeyframe();
    }

    startDecoder(frame, size) {
      this.releaseDecoder(false);
      const codec = C.codecFromSps(frame.config) || C.codecFromSps(frame.data) || CODEC;
      const decoder = new VideoDecoder({
        output: (videoFrame) => this.onDecoded(decoder, videoFrame),
        error: (e) => {
          if (this.decoder === decoder) this.decoderFailed(e);
        },
      });
      try {
        decoder.configure({ codec, codedWidth: frame.width, codedHeight: frame.height, optimizeForLatency: true });
      } catch (e) {
        this.decoder = decoder;
        this.decoderFailed(e);
        return false;
      }
      this.decoder = decoder;
      this.decoderConfig = frame.config;
      this.decoderSize = size;
      this.meta = [];
      this.waitKey = true;
      return true;
    }

    onDecoded(decoder, videoFrame) {
      if (decoder !== this.decoder) {
        videoFrame.close();
        return;
      }
      this.decodeFailures = 0;
      let meta = null;
      while (this.meta.length && this.meta[0].timestamp <= videoFrame.timestamp) meta = this.meta.shift();
      const shown = meta
        ? { width: meta.width, height: meta.height, rotation: meta.rotation }
        : this.remote || { width: videoFrame.displayWidth, height: videoFrame.displayHeight, rotation: 0 };
      try {
        this.draw(videoFrame, shown.rotation);
      } finally {
        videoFrame.close();
      }
      this.stats.decoded++;
      const r = this.remote;
      if (!r || r.width !== shown.width || r.height !== shown.height || r.rotation !== shown.rotation) {
        this.remote = shown;
        this.onChange();
      }
    }

    decoderFailed(e) {
      console.warn('Video-Decoder gescheitert:', e?.message || e);
      this.releaseDecoder(true);
      this.needKeyframe();
      if (++this.decodeFailures >= MAX_FAILURES && !this.receiveGaveUp) {
        this.receiveGaveUp = true;
        this.onError('receive', e);
      }
    }

    releaseDecoder(notify) {
      const decoder = this.decoder;
      this.decoder = null;
      this.decoderConfig = null;
      this.decoderSize = '';
      this.meta = [];
      this.waitKey = true;
      if (decoder && decoder.state !== 'closed') decoder.close();
      if (notify && this.remote) {
        this.remote = null;
        this.onChange();
      }
    }

    /** Gegenseite hat ihre Kamera aus- oder auf Pause geschaltet: neu mit einem Schlüsselbild beginnen. */
    remoteStopped() {
      this.reassembler.reset();
      this.delays.reset();
      this.releaseDecoder(true);
    }

    /** Wohin das Bild der Gegenseite kommt (oder null). */
    attachCanvas(canvas) {
      if (canvas === this.canvas) return;
      this.canvas = canvas;
      this.ctx = null;
    }

    /**
     * Zeichnen wie VideoGeometry.scale in der App: Hoch- auf Hochformat (bzw. quer auf quer) füllt
     * die Fläche, sonst erscheint das Bild ganz mit Rand. rotation = Grad im Uhrzeigersinn.
     */
    draw(videoFrame, rotation) {
      const canvas = this.canvas;
      if (!canvas || !canvas.isConnected) return;
      const dpr = window.devicePixelRatio || 1;
      const w = Math.round(canvas.clientWidth * dpr);
      const h = Math.round(canvas.clientHeight * dpr);
      if (!w || !h) return;
      if (canvas.width !== w || canvas.height !== h) {
        canvas.width = w;
        canvas.height = h;
      }
      const ctx = this.ctx || (this.ctx = canvas.getContext('2d', { alpha: false }));
      const fw = videoFrame.displayWidth;
      const fh = videoFrame.displayHeight;
      const turned = rotation % 180 !== 0;
      const sw = turned ? fh : fw;
      const sh = turned ? fw : fh;
      const fill = sw < sh === w < h;
      const s = fill ? Math.max(w / sw, h / sh) : Math.min(w / sw, h / sh);
      ctx.setTransform(1, 0, 0, 1, 0, 0);
      ctx.fillStyle = '#0b141a';
      ctx.fillRect(0, 0, w, h);
      ctx.translate(w / 2, h / 2);
      ctx.rotate((rotation * Math.PI) / 180);
      ctx.scale(s, s);
      ctx.drawImage(videoFrame, -fw / 2, -fh / 2, fw, fh);
      this.stats.drawn++;
    }

    release() {
      if (this.released) return;
      this.released = true;
      this.sending = false;
      this.cameraWanted = false;
      this.stopReading();
      this.releaseEncoder();
      const stream = this.stream;
      this.stream = null;
      stream?.getTracks().forEach((track) => track.stop());
      this.releaseDecoder(false);
      this.canvas = null;
      this.ctx = null;
    }
  }

  return { VideoCall, encodeSize };
})();
