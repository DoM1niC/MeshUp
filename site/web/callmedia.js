/*! MeshUp im Browser 0.1.0+9aa3eb0f – nachgeladen */

// ---- src/renderer/callaudio.js ----
"use strict";
const MeshCallAudio = (() => {
  const MIC = { echoCancellation: true, noiseSuppression: true, autoGainControl: false, channelCount: 1 };
  let ctx = null;
  let node = null;
  let mic = null;
  let source = null;
  let switching = null;
  let starting = null;
  let generation = 0;
  let sending = false;
  let micOk = false;
  let onPacket = () => {
  };
  let onLevels = () => {
  };
  let last = null;
  function stopTracks(stream) {
    stream?.getTracks().forEach((track) => track.stop());
  }
  function start() {
    if (node) return Promise.resolve(micOk);
    if (starting) return starting;
    const gen = ++generation;
    starting = (async () => {
      let stream = null;
      try {
        stream = await MeshAudioDevices.mic(MIC);
      } catch (e) {
        console.warn("Mikrofon nicht verfügbar:", e?.name || e);
      }
      const context = MeshAudioDevices.context(new AudioContext({ sampleRate: MeshCallCodec.RATE, latencyHint: "interactive" }));
      try {
        await context.audioWorklet.addModule("callcodec.js");
        await context.audioWorklet.addModule("callworklet.js");
        if (gen !== generation) throw new Error("abgebrochen");
        const worklet = new AudioWorkletNode(context, "meshup-call", {
          numberOfInputs: 1,
          numberOfOutputs: 1,
          outputChannelCount: [1],
          channelCount: 1,
          channelCountMode: "explicit"
        });
        worklet.port.onmessage = (e) => {
          if (e.data.type === "packet") onPacket(e.data.data);
          else if (e.data.type === "levels") {
            last = e.data;
            onLevels(e.data);
          }
        };
        const input = stream ? context.createMediaStreamSource(stream) : null;
        input?.connect(worklet);
        worklet.connect(context.destination);
        worklet.port.postMessage({ type: "sending", on: sending });
        await context.resume();
        if (gen !== generation) throw new Error("abgebrochen");
        ctx = context;
        node = worklet;
        mic = stream;
        source = input;
        micOk = !!stream;
        watchMic(stream);
        return micOk;
      } catch (e) {
        stopTracks(stream);
        context.close().catch(() => {
        });
        if (gen !== generation) return false;
        throw e;
      } finally {
        if (gen === generation) starting = null;
      }
    })();
    return starting;
  }
  function stop() {
    generation++;
    starting = null;
    switching = null;
    node?.port.postMessage({ type: "stop" });
    node?.disconnect();
    source?.disconnect();
    stopTracks(mic);
    ctx?.close().catch(() => {
    });
    ctx = null;
    node = null;
    mic = null;
    source = null;
    micOk = false;
    last = null;
  }
  function watchMic(stream) {
    stream?.getAudioTracks()[0]?.addEventListener("ended", () => {
      if (mic === stream) switchMic();
    });
  }
  function switchMic() {
    if (!node || !ctx) return Promise.resolve(micOk);
    if (switching) return switching;
    const gen = generation;
    switching = (async () => {
      let stream = null;
      try {
        stream = await MeshAudioDevices.mic(MIC);
      } catch (e) {
        console.warn("Mikrofon nicht verfügbar:", e?.name || e);
      }
      if (gen !== generation || !node || !ctx) {
        stopTracks(stream);
        return false;
      }
      source?.disconnect();
      stopTracks(mic);
      mic = stream;
      source = stream ? ctx.createMediaStreamSource(stream) : null;
      source?.connect(node);
      micOk = !!stream;
      watchMic(stream);
      return micOk;
    })().finally(() => {
      if (gen === generation) switching = null;
    });
    return switching;
  }
  MeshAudioDevices.onChange(({ inputChanged }) => {
    if (inputChanged && node) switchMic();
  });
  function setSending(on) {
    if (sending === !!on) return;
    sending = !!on;
    node?.port.postMessage({ type: "sending", on: sending });
  }
  function receive(k, data) {
    node?.port.postMessage({ type: "packet", k, data });
  }
  function drop(k) {
    node?.port.postMessage({ type: "drop", k });
  }
  function bufferMs(k) {
    const peer = last?.peers?.find((p) => p[0] === k);
    return peer ? (peer[2]?.target || 0) * 20 : 0;
  }
  return {
    start,
    stop,
    setSending,
    receive,
    drop,
    bufferMs,
    get running() {
      return !!node;
    },
    get micOk() {
      return micOk;
    },
    /** Letzte Pegel/Statistik aus dem Worklet (für Anzeige und Tests). */
    get last() {
      return last;
    },
    get sending() {
      return sending;
    },
    onPacket: (cb) => {
      onPacket = cb;
    },
    onLevels: (cb) => {
      onLevels = cb;
    }
  };
})();
const MeshCallTones = /* @__PURE__ */ (() => {
  let ctx = null;
  let mode = null;
  let timer = null;
  let out = null;
  let idle = null;
  function context() {
    clearTimeout(idle);
    if (!ctx || ctx.state === "closed") ctx = MeshAudioDevices.context(new AudioContext({ latencyHint: "playback" }));
    ctx.resume().catch(() => {
    });
    return ctx;
  }
  function tone(freqs, at, length, volume, decay = false) {
    const g = ctx.createGain();
    g.gain.setValueAtTime(0, at);
    g.gain.linearRampToValueAtTime(volume, at + 0.012);
    if (decay) g.gain.exponentialRampToValueAtTime(8e-4, at + length);
    else {
      g.gain.setValueAtTime(volume, at + length - 0.015);
      g.gain.linearRampToValueAtTime(0, at + length);
    }
    g.connect(out);
    for (const [freq, level] of freqs) {
      const osc = ctx.createOscillator();
      osc.frequency.value = freq;
      const mix = ctx.createGain();
      mix.gain.value = level;
      osc.connect(mix).connect(g);
      osc.start(at);
      osc.stop(at + length + 0.02);
    }
  }
  const PATTERNS = {
    // Aufsteigender Dreiklang mit Glockenklang, zweimal, dann Pause.
    ring: {
      period: 3200,
      play(t) {
        const notes = [659.25, 830.61, 987.77, 1318.51];
        for (let r = 0; r < 2; r++) {
          notes.forEach((f, i) => tone([[f, 1], [f * 2, 0.22], [f * 3, 0.06]], t + r * 0.9 + i * 0.13, 0.55, 0.16, true));
        }
      }
    },
    ringback: {
      period: 5e3,
      play(t) {
        tone([[425, 1]], t, 1, 0.12);
      }
    },
    reconnect: {
      delay: 2e3,
      period: 2500,
      play(t) {
        tone([[400, 0.6], [1200, 0.4]], t, 0.04, 0.1);
        tone([[400, 0.6], [1200, 0.4]], t + 0.14, 0.04, 0.1);
      }
    }
  };
  function set(next) {
    const wanted = next && PATTERNS[next] ? next : null;
    if (wanted === mode) return;
    mode = wanted;
    clearTimeout(timer);
    timer = null;
    if (out) {
      const old = out;
      old.gain.setTargetAtTime(0, ctx.currentTime, 0.03);
      setTimeout(() => old.disconnect(), 300);
      out = null;
    }
    if (!mode) {
      clearTimeout(idle);
      idle = setTimeout(() => {
        if (mode || !ctx) return;
        ctx.close().catch(() => {
        });
        ctx = null;
      }, 3e3);
      return;
    }
    context();
    out = ctx.createGain();
    out.connect(ctx.destination);
    const pattern = PATTERNS[mode];
    const current = mode;
    const tick = () => {
      if (mode !== current || !out) return;
      pattern.play(ctx.currentTime + 0.05);
      timer = setTimeout(tick, pattern.period);
    };
    timer = setTimeout(tick, pattern.delay || 0);
  }
  return {
    set,
    get mode() {
      return mode;
    }
  };
})();


// ---- src/renderer/callvideo.js ----
"use strict";
const MeshVideoCall = (() => {
  const C = MeshCallCodec;
  const CODEC = "avc1.42E01F";
  const KEYFRAME_INTERVAL_MS = 2e3;
  const ENCODE_QUEUE = 2;
  const DECODE_QUEUE = 6;
  const MAX_META = 32;
  const MAX_WAITING = 16;
  const MAX_SHOWN_AT = 120;
  const MAX_FAILURES = 3;
  const SCREEN_REPEAT_MS = 200;
  function centerCrop(rect, width, height) {
    const w = rect.width;
    const h = rect.height;
    let cw = w;
    let ch = h;
    if (w * height > h * width) cw = Math.round(h * width / height);
    else ch = Math.round(w * height / width);
    cw &= ~1;
    ch &= ~1;
    const x = rect.x + (w - cw >> 1) & ~1;
    const y = rect.y + (h - ch >> 1) & ~1;
    return { x, y, width: cw, height: ch };
  }
  function encodeSize(rect, profile) {
    const w = rect.width;
    const h = rect.height;
    if (!w || !h) return null;
    const pw = w >= h ? profile.width : profile.height;
    const ph = w >= h ? profile.height : profile.width;
    const scale = Math.min(1, pw / w, ph / h);
    const width = Math.floor(w * scale / 16) * 16;
    const height = Math.floor(h * scale / 16) * 16;
    if (width < 16 || height < 16) return null;
    return { width, height, rect: centerCrop(rect, width, height) };
  }
  function screenEncodeSize(rect, profile) {
    if (!rect.width || !rect.height) return null;
    const { width, height } = C.screenSize(rect.width, rect.height, Math.max(profile.width, profile.height));
    return { width, height, rect: centerCrop(rect, width, height) };
  }
  function screenConstraints(cameraProfile) {
    const p = C.screenProfile(cameraProfile);
    return { video: { width: { max: p.width }, height: { max: p.height }, frameRate: { max: p.fps } }, audio: false };
  }
  class VideoSender {
    /**
     * @param {{sendFrame: (fragments: Uint8Array[]) => void, onChange: () => void,
     *          onError: (kind: 'camera'|'send', error: any) => void, onScreenEnded: () => void}} hooks
     *   onScreenEnded: die Aufnahme des Bildschirms endete von außen (Fenster zu, über das System beendet).
     */
    constructor({ sendFrame, onChange, onError, onScreenEnded }) {
      this.sendFrame = sendFrame;
      this.onChange = onChange;
      this.onError = onError;
      this.onScreenEnded = onScreenEnded;
      this.started = performance.now();
      this.released = false;
      this.profile = null;
      this.cameraWanted = false;
      this.stream = null;
      this.cameraStarting = false;
      this.screen = null;
      this.screenLimits = "";
      this.sending = false;
      this.reader = null;
      this.readerTrack = null;
      this.repeatTimer = null;
      this.held = null;
      this.lastEncodeAt = -Infinity;
      this.encoder = null;
      this.encoderKey = "";
      this.encoderConfig = null;
      this.encoderSize = null;
      this.encoderProfile = null;
      this.encoderScreen = false;
      this.rate = null;
      this.seq = 0;
      this.nextFrameAt = 0;
      this.lastKeyAt = -Infinity;
      this.awaitingKeyframe = false;
      this.config = null;
      this.failures = 0;
      this.gaveUp = false;
      this.stats = { sent: 0, sentKeys: 0, dropped: 0, repeated: 0, bitrate: 0, size: null, screen: false };
    }
    /** Qualität für die aktuelle Verbindung; null = gerade kein Video (Bluetooth). */
    setProfile(profile) {
      const p = profile && profile.width > 0 && profile.height > 0 && profile.fps > 0 && profile.bitrate > 0 ? profile : null;
      this.profile = p;
      if (!p) this.releaseEncoder();
      else this.limitScreen();
    }
    /** Profil, mit dem gerade kodiert wird: das der Kamera bzw. beim Teilen das Bildschirm-Profil. */
    activeProfile() {
      if (!this.profile) return null;
      return this.screen ? C.screenProfile(this.profile) : this.profile;
    }
    /** Eigene Kamera an (auch für die Vorschau) oder aus. */
    setCamera(on) {
      this.cameraWanted = !!on && !this.released;
      this.syncCamera();
    }
    /** Kamera öffnen bzw. schließen; beim Bildschirm teilen bleibt sie zu (Gerät frei, Lampe aus). */
    syncCamera() {
      const want = this.cameraWanted && !this.screen;
      if (want && !this.stream && !this.cameraStarting) this.openCamera();
      else if (!want && (this.stream || this.cameraStarting)) this.closeCamera();
    }
    async openCamera() {
      this.cameraStarting = true;
      const p = this.profile || { width: 640, height: 480, fps: 24 };
      try {
        const stream = await navigator.mediaDevices.getUserMedia({
          video: { width: { ideal: p.width }, height: { ideal: p.height }, frameRate: { ideal: Math.max(24, p.fps) } }
        });
        if (this.released || !this.cameraWanted || this.screen || !this.cameraStarting) {
          stream.getTracks().forEach((track) => track.stop());
          return;
        }
        this.stream = stream;
        stream.getVideoTracks()[0]?.addEventListener("ended", () => {
          if (this.stream !== stream) return;
          this.closeCamera();
          this.onError("camera", new Error("Kamera beendet"));
        });
        if (this.sending) this.startReading();
        this.onChange();
      } catch (e) {
        if (this.cameraStarting && !this.released) {
          this.cameraWanted = false;
          this.onError("camera", e);
        }
      } finally {
        this.cameraStarting = false;
      }
    }
    closeCamera() {
      this.cameraStarting = false;
      if (!this.screen) {
        this.stopReading();
        this.releaseEncoder();
      }
      const stream = this.stream;
      this.stream = null;
      stream?.getTracks().forEach((track) => track.stop());
      if (stream) this.onChange();
    }
    /**
     * Bildschirm statt Kamera senden (MediaStream aus getDisplayMedia); null = zurück zur Kamera,
     * sofern sie gewünscht ist. Ein frischer Encoder beginnt mit einem Schlüsselbild.
     */
    setScreen(stream) {
      const next = stream && !this.released ? stream : null;
      if (next === this.screen) return;
      this.stopReading();
      this.releaseEncoder();
      const old = this.screen;
      this.screen = next;
      this.screenLimits = "";
      old?.getTracks().forEach((track) => track.stop());
      this.syncCamera();
      if (next) {
        next.getVideoTracks()[0]?.addEventListener("ended", () => {
          if (this.screen === next) this.onScreenEnded();
        });
        this.limitScreen();
      }
      if (this.sending) this.startReading();
      this.onChange();
    }
    /** Die Aufnahme nicht größer und nicht häufiger als nötig – das Profil kann während des Teilens wechseln. */
    limitScreen() {
      const track = this.screen?.getVideoTracks()[0];
      if (!track || !this.profile) return;
      const { video } = screenConstraints(this.profile);
      const key = JSON.stringify(video);
      if (key === this.screenLimits) return;
      this.screenLimits = key;
      track.applyConstraints(video).catch(() => {
      });
    }
    /** Nur senden, wenn verbunden, Kamera oder Bildschirm an und ein Profil da ist. */
    setSending(on) {
      const next = !!on && !this.released;
      if (this.sending === next) return;
      this.sending = next;
      if (next) {
        this.rate?.onNewPath();
        this.startReading();
      } else {
        this.stopReading();
        this.releaseEncoder();
      }
    }
    startReading() {
      const stream = this.screen || this.stream;
      const track = stream?.getVideoTracks()[0];
      if (this.reader || !track || track.readyState !== "live") return;
      const screen = stream === this.screen;
      const copy = track.clone();
      const reader = new MediaStreamTrackProcessor({ track: copy }).readable.getReader();
      this.reader = reader;
      this.readerTrack = copy;
      (async () => {
        try {
          for (; ; ) {
            const { value: frame, done } = await reader.read();
            if (done) break;
            if (this.reader !== reader) {
              frame.close();
              break;
            }
            this.onFrame(frame, screen);
          }
        } catch {
        }
      })();
      if (screen) this.repeatTimer = setInterval(() => this.repeat(), SCREEN_REPEAT_MS / 2);
    }
    stopReading() {
      const reader = this.reader;
      this.reader = null;
      reader?.cancel().catch(() => {
      });
      this.readerTrack?.stop();
      this.readerTrack = null;
      clearInterval(this.repeatTimer);
      this.repeatTimer = null;
      this.held?.close();
      this.held = null;
    }
    onFrame(frame, screen) {
      try {
        if (screen) {
          this.held?.close();
          this.held = frame.clone();
        }
        this.encode(frame, screen, performance.now());
      } finally {
        frame.close();
      }
    }
    /** Bildschirm steht still: das letzte Bild noch einmal, damit Empfänger (wieder) einsteigen können. */
    repeat() {
      const now = performance.now();
      if (!this.held || now - this.lastEncodeAt < SCREEN_REPEAT_MS) return;
      this.stats.repeated++;
      this.encode(this.held, true, now);
    }
    encode(frame, screen, now) {
      try {
        const p = this.activeProfile();
        if (!this.sending || this.released || this.gaveUp || !p) return;
        if (now < this.nextFrameAt) return;
        const interval = 1e3 / p.fps;
        this.nextFrameAt = Math.max(this.nextFrameAt + interval, now - interval / 2);
        const rect = frame.visibleRect || { x: 0, y: 0, width: frame.displayWidth, height: frame.displayHeight };
        const size = screen ? screenEncodeSize(rect, p) : encodeSize(rect, p);
        if (!size) return;
        const encoder = this.encoderFor(size, p, screen);
        if (!encoder || encoder.encodeQueueSize > ENCODE_QUEUE) return;
        const { changed, keyframe } = this.rate.adapt(now);
        if (changed) this.applyBitrate();
        const key = keyframe || now - this.lastKeyAt >= KEYFRAME_INTERVAL_MS;
        const input = new VideoFrame(frame, { visibleRect: size.rect, displayWidth: size.width, displayHeight: size.height, timestamp: Math.round((now - this.started) * 1e3) });
        try {
          encoder.encode(input, { keyFrame: key });
        } finally {
          input.close();
        }
        if (key) this.lastKeyAt = now;
        this.lastEncodeAt = now;
      } catch (e) {
        this.encoderFailed(e);
      }
    }
    encoderFor(size, p, screen) {
      const key = `${screen ? "screen" : "camera"} ${size.width}x${size.height}/${p.width}x${p.height}@${p.fps}/${p.bitrate}`;
      if (this.encoder && this.encoder.state !== "closed" && this.encoderKey === key) return this.encoder;
      this.releaseEncoder();
      if (this.rate) this.rate.setProfile(p.bitrate);
      else this.rate = new C.BitrateControl(p.bitrate);
      const encoder = new VideoEncoder({
        output: (chunk) => this.onEncoded(encoder, chunk),
        error: (e) => {
          if (this.encoder === encoder) this.encoderFailed(e);
        }
      });
      this.encoderConfig = {
        codec: CODEC,
        width: size.width,
        height: size.height,
        bitrate: this.rate.bitrate,
        framerate: p.fps,
        latencyMode: "realtime",
        bitrateMode: "constant",
        avc: { format: "annexb" },
        // Nach einem Fehler mit dem Software-Encoder weiter.
        ...this.failures > 0 ? { hardwareAcceleration: "prefer-software" } : {}
      };
      encoder.configure(this.encoderConfig);
      this.encoder = encoder;
      this.encoderKey = key;
      this.encoderSize = size;
      this.encoderProfile = p;
      this.encoderScreen = screen;
      this.config = null;
      this.awaitingKeyframe = false;
      this.lastKeyAt = -Infinity;
      this.stats.bitrate = this.rate.bitrate;
      this.stats.size = `${size.width}x${size.height}`;
      this.stats.screen = screen;
      return encoder;
    }
    applyBitrate() {
      if (!this.encoder || this.encoder.state !== "configured") return;
      this.encoderConfig = { ...this.encoderConfig, bitrate: this.rate.bitrate };
      this.encoder.configure(this.encoderConfig);
      this.stats.bitrate = this.rate.bitrate;
    }
    onEncoded(encoder, chunk) {
      if (encoder !== this.encoder || !this.sending) return;
      const key = chunk.type === "key";
      if (this.awaitingKeyframe && !key) return;
      const bytes = new Uint8Array(chunk.byteLength);
      chunk.copyTo(bytes);
      let data = bytes;
      if (key) {
        const split = C.splitConfig(bytes);
        if (split.config) this.config = split.config;
        data = split.data;
      }
      const frame = {
        seq: this.seq,
        timestampMs: Math.floor(chunk.timestamp / 1e3) >>> 0,
        keyframe: key,
        rotation: 0,
        width: this.encoderSize.width,
        height: this.encoderSize.height,
        config: key ? this.config : null,
        data,
        screen: this.encoderScreen
      };
      const packets = C.splitFrame(frame, this.encoderProfile?.maxPacket || C.MAX_PACKET);
      if (!packets.length) {
        this.onDropped();
        return;
      }
      this.sendFrame(packets);
      this.seq = this.seq + 1 >>> 0;
      if (key) this.awaitingKeyframe = false;
      this.stats.sent++;
      if (key) this.stats.sentKeys++;
      this.failures = 0;
    }
    encoderFailed(e) {
      console.warn("Video-Encoder gescheitert:", e?.message || e);
      this.releaseEncoder();
      if (++this.failures >= MAX_FAILURES && !this.gaveUp) {
        this.gaveUp = true;
        this.onError("send", e);
      }
    }
    releaseEncoder() {
      const encoder = this.encoder;
      this.encoder = null;
      this.encoderKey = "";
      if (encoder && encoder.state !== "closed") encoder.close();
    }
    /** Ein Empfänger braucht ein Schlüsselbild (höchstens eines pro Sekunde). */
    requestKeyframe() {
      this.rate?.requestKeyframe();
    }
    /** Bei einem Empfänger kommen die Bilder immer später an: Bitrate senken. */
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
    release() {
      if (this.released) return;
      this.released = true;
      this.sending = false;
      this.cameraWanted = false;
      this.stopReading();
      this.releaseEncoder();
      for (const stream of [this.stream, this.screen]) stream?.getTracks().forEach((track) => track.stop());
      this.stream = null;
      this.screen = null;
    }
  }
  class VideoReceiver {
    /**
     * @param {{sendSignal: (type: number) => void, onChange: () => void, onError: (kind: 'receive', error: any) => void}} hooks
     *   sendSignal geht an genau diesen Absender (KEYFRAME, VIDEO_SLOW).
     */
    constructor({ sendSignal, onChange, onError, audioBufferMs = () => 0 }) {
      this.sendSignal = sendSignal;
      this.onChange = onChange;
      this.onError = onError;
      this.audioBufferMs = audioBufferMs;
      this.released = false;
      this.reassembler = new C.VideoReassembler(() => performance.now());
      this.delays = new C.VideoDelayMonitor(() => performance.now());
      this.playout = new C.VideoPlayout();
      this.waiting = [];
      this.timer = null;
      this.decoder = null;
      this.decoderConfig = null;
      this.decoderSize = "";
      this.waitKey = true;
      this.meta = [];
      this.failures = 0;
      this.gaveUp = false;
      this.canvas = null;
      this.ctx = null;
      this.fill = "#0b141a";
      this.remote = null;
      this.stats = { fragmentsIn: 0, framesIn: 0, decoded: 0, drawn: 0, keyRequests: 0, slowReports: 0 };
      this.shownAt = [];
    }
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
        this.schedule(frame, this.playout.dueAt(frame.timestampMs, performance.now(), C.syncFor(this.audioBufferMs())));
      }
      if (this.reassembler.takeKeyframeRequest()) {
        this.stats.keyRequests++;
        this.sendSignal(C.SIGNAL.KEYFRAME);
      }
    }
    /** Bild zu seinem Zeitpunkt dekodieren (und damit zeigen); was schon dran ist, gleich. */
    schedule(frame, due) {
      if (!this.waiting.length && due <= performance.now()) {
        this.decode(frame);
        return;
      }
      this.waiting.push({ frame, due });
      if (this.waiting.length > MAX_WAITING) {
        this.waiting = [];
        this.needKeyframe();
        return;
      }
      this.flushLater();
    }
    flushLater() {
      if (this.timer || !this.waiting.length) return;
      this.timer = setTimeout(() => {
        this.timer = null;
        if (this.released) return;
        const now = performance.now();
        while (this.waiting.length && this.waiting[0].due <= now) this.decode(this.waiting.shift().frame);
        this.flushLater();
      }, Math.max(0, this.waiting[0].due - performance.now()));
    }
    dropWaiting() {
      this.waiting = [];
      if (this.timer) clearTimeout(this.timer);
      this.timer = null;
    }
    decode(frame) {
      if (this.gaveUp) return;
      const size = `${frame.width}x${frame.height}`;
      const restart = !this.decoder || this.decoder.state === "closed" || frame.keyframe && frame.config && (!C.sameBytes(frame.config, this.decoderConfig) || size !== this.decoderSize);
      if (restart) {
        if (!frame.keyframe) {
          this.needKeyframe();
          return;
        }
        if (!this.startDecoder(frame, size)) return;
      }
      if (this.waitKey && !frame.keyframe) return;
      if (this.decoder.decodeQueueSize >= DECODE_QUEUE) {
        this.needKeyframe();
        return;
      }
      const config = frame.config || this.decoderConfig;
      const data = frame.keyframe && config ? C.concatBytes(config, frame.data) : frame.data;
      const timestamp = frame.timestampMs * 1e3;
      this.meta.push({ timestamp, rotation: frame.rotation, width: frame.width, height: frame.height, screen: !!frame.screen });
      if (this.meta.length > MAX_META) this.meta.shift();
      try {
        this.decoder.decode(new EncodedVideoChunk({ type: frame.keyframe ? "key" : "delta", timestamp, data }));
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
        }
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
      this.failures = 0;
      let meta = null;
      while (this.meta.length && this.meta[0].timestamp <= videoFrame.timestamp) meta = this.meta.shift();
      const shown = meta ? { width: meta.width, height: meta.height, rotation: meta.rotation, screen: meta.screen } : this.remote || { width: videoFrame.displayWidth, height: videoFrame.displayHeight, rotation: 0, screen: false };
      try {
        this.draw(videoFrame, shown);
      } finally {
        videoFrame.close();
      }
      this.stats.decoded++;
      this.shownAt.push(performance.now());
      if (this.shownAt.length > MAX_SHOWN_AT) this.shownAt.shift();
      const r = this.remote;
      if (!r || r.width !== shown.width || r.height !== shown.height || r.rotation !== shown.rotation || r.screen !== shown.screen) {
        this.remote = shown;
        this.onChange();
      }
    }
    decoderFailed(e) {
      console.warn("Video-Decoder gescheitert:", e?.message || e);
      this.releaseDecoder(true);
      this.needKeyframe();
      if (++this.failures >= MAX_FAILURES && !this.gaveUp) {
        this.gaveUp = true;
        this.onError("receive", e);
      }
    }
    releaseDecoder(notify) {
      const decoder = this.decoder;
      this.decoder = null;
      this.decoderConfig = null;
      this.decoderSize = "";
      this.meta = [];
      this.waitKey = true;
      if (decoder && decoder.state !== "closed") decoder.close();
      if (notify && this.remote) {
        this.remote = null;
        this.onChange();
      }
    }
    /** Der Absender hat seine Kamera aus- oder auf Pause geschaltet: neu mit einem Schlüsselbild beginnen. */
    remoteStopped() {
      this.reassembler.reset();
      this.delays.reset();
      this.playout.reset();
      this.dropWaiting();
      this.releaseDecoder(true);
    }
    /** Wohin das Bild kommt (oder null). */
    attachCanvas(canvas) {
      if (canvas === this.canvas) return;
      this.canvas = canvas;
      this.ctx = null;
    }
    /**
     * Zeichnen wie VideoGeometry in der App: Ein geteilter Bildschirm erscheint immer ganz (fit);
     * eine Kamera füllt die Fläche, wenn beide hoch- bzw. querformatig sind, sonst ganz mit Rand
     * (scale). Ränder in der Hintergrundfarbe der Zeichenfläche. rotation = Grad im Uhrzeigersinn.
     */
    draw(videoFrame, shown) {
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
      if (!this.ctx) {
        this.ctx = canvas.getContext("2d", { alpha: false });
        this.fill = getComputedStyle(canvas).backgroundColor || "#0b141a";
      }
      const ctx = this.ctx;
      const rotation = shown.rotation;
      const fw = videoFrame.displayWidth;
      const fh = videoFrame.displayHeight;
      const turned = rotation % 180 !== 0;
      const sw = turned ? fh : fw;
      const sh = turned ? fw : fh;
      const fill = !shown.screen && sw < sh === w < h;
      const s = fill ? Math.max(w / sw, h / sh) : Math.min(w / sw, h / sh);
      ctx.setTransform(1, 0, 0, 1, 0, 0);
      ctx.fillStyle = this.fill;
      ctx.fillRect(0, 0, w, h);
      ctx.translate(w / 2, h / 2);
      ctx.rotate(rotation * Math.PI / 180);
      ctx.scale(s, s);
      ctx.drawImage(videoFrame, -fw / 2, -fh / 2, fw, fh);
      this.stats.drawn++;
    }
    release() {
      if (this.released) return;
      this.released = true;
      this.dropWaiting();
      this.releaseDecoder(false);
      this.canvas = null;
      this.ctx = null;
    }
  }
  class VideoCall {
    /**
     * @param {{sendFrame: (fragments: Uint8Array[]) => void, sendSignal: (key: string, type: number) => void,
     *          onChange: (key: string|null) => void, onError: (kind: 'camera'|'send'|'receive', error: any) => void,
     *          onScreenEnded: () => void, audioBufferMs?: (key: string) => number}} hooks  onChange(null) = eigenes Bild;
     *          audioBufferMs = Tonvorlauf je Absender (Lippensynchronität)
     */
    constructor({ sendFrame, sendSignal, onChange, onError, onScreenEnded, audioBufferMs = () => 0 }) {
      this.sendSignal = sendSignal;
      this.audioBufferMs = audioBufferMs;
      this.onChange = onChange;
      this.onError = onError;
      this.released = false;
      this.sender = new VideoSender({ sendFrame, onChange: () => onChange(null), onError, onScreenEnded });
      this.receivers = /* @__PURE__ */ new Map();
      this.canvases = /* @__PURE__ */ new Map();
    }
    /** Ein Fragment von Absender key. */
    receive(key, bytes) {
      if (this.released) return;
      let r = this.receivers.get(key);
      if (!r) {
        r = new VideoReceiver({
          sendSignal: (type) => this.sendSignal(key, type),
          onChange: () => this.onChange(key),
          onError: this.onError,
          audioBufferMs: () => this.audioBufferMs(key)
        });
        r.attachCanvas(this.canvases.get(key) || null);
        this.receivers.set(key, r);
      }
      r.receive(bytes);
    }
    receiver(key) {
      return this.receivers.get(key) || null;
    }
    /** Zeichenfläche für Absender key (null = nirgends zeichnen). */
    attachCanvas(key, canvas) {
      if (canvas) this.canvases.set(key, canvas);
      else this.canvases.delete(key);
      this.receivers.get(key)?.attachCanvas(canvas || null);
    }
    /** Ansicht verkleinert: weiter dekodieren (sonst bräuchte es danach ein Schlüsselbild), aber nicht zeichnen. */
    detachCanvases() {
      this.canvases.clear();
      for (const r of this.receivers.values()) r.attachCanvas(null);
    }
    /** Absender key hat seine Kamera ausgeschaltet. */
    remoteStopped(key) {
      this.receivers.get(key)?.remoteStopped();
    }
    /** Absender key ist nicht mehr dabei. */
    drop(key) {
      this.receivers.get(key)?.release();
      this.receivers.delete(key);
      this.canvases.delete(key);
    }
    release() {
      if (this.released) return;
      this.released = true;
      this.sender.release();
      for (const r of this.receivers.values()) r.release();
      this.receivers.clear();
      this.canvases.clear();
    }
  }
  return { VideoCall, VideoSender, VideoReceiver, encodeSize, screenEncodeSize, screenConstraints };
})();

