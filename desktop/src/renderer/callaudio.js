'use strict';
/* global MeshCallCodec, MeshAudioDevices */

/*
 * Ton eines Anrufs in der Oberfläche: AudioContext mit 16 kHz, Mikrofon mit Echo- und
 * Rauschunterdrückung und automatischer Lautstärke → AudioWorklet (callworklet.js) → Pakete ans
 * Handy; Pakete vom Handy → Worklet (Jitterpuffer je Teilnehmer, gemischt) → Lautsprecher.
 * Dazu die Töne – Klingeln, Freizeichen, Piepen beim Wiederverbinden –, erzeugt statt aus Dateien.
 *
 * Mikrofon und Lautsprecher aus Einstellungen → Audio (audiodevices.js). Wird dort während des Anrufs
 * umgestellt oder ein Headset abgezogen bzw. angesteckt, wechselt der Anruf das Mikrofon, ohne abzubrechen.
 */
const MeshCallAudio = (() => {
  // Ohne automatische Lautstärkeregelung: sie zieht Pausen hoch und lässt die Stimme pumpen.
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
  let onPacket = () => {};
  let onLevels = () => {};
  let last = null;

  function stopTracks(stream) {
    stream?.getTracks().forEach((track) => track.stop());
  }

  /**
   * Wiedergabe und Mikrofon starten (mehrfach aufrufbar). Liefert true, wenn das Mikrofon läuft –
   * ohne Mikrofon (verweigert, keins da) hört man trotzdem zu.
   */
  function start() {
    if (node) return Promise.resolve(micOk);
    if (starting) return starting;
    const gen = ++generation;
    starting = (async () => {
      let stream = null;
      try {
        stream = await MeshAudioDevices.mic(MIC);
      } catch (e) {
        console.warn('Mikrofon nicht verfügbar:', e?.name || e);
      }
      const context = MeshAudioDevices.context(new AudioContext({ sampleRate: MeshCallCodec.RATE, latencyHint: 'interactive' }));
      try {
        await context.audioWorklet.addModule('callcodec.js');
        await context.audioWorklet.addModule('callworklet.js');
        if (gen !== generation) throw new Error('abgebrochen');
        const worklet = new AudioWorkletNode(context, 'meshup-call', {
          numberOfInputs: 1,
          numberOfOutputs: 1,
          outputChannelCount: [1],
          channelCount: 1,
          channelCountMode: 'explicit',
        });
        worklet.port.onmessage = (e) => {
          if (e.data.type === 'packet') onPacket(e.data.data);
          else if (e.data.type === 'levels') {
            last = e.data;
            onLevels(e.data);
          }
        };
        const input = stream ? context.createMediaStreamSource(stream) : null;
        input?.connect(worklet);
        worklet.connect(context.destination);
        worklet.port.postMessage({ type: 'sending', on: sending });
        await context.resume();
        if (gen !== generation) throw new Error('abgebrochen');
        ctx = context;
        node = worklet;
        mic = stream;
        source = input;
        micOk = !!stream;
        watchMic(stream);
        return micOk;
      } catch (e) {
        stopTracks(stream);
        context.close().catch(() => {});
        if (gen !== generation) return false;
        throw e;
      } finally {
        if (gen === generation) starting = null;
      }
    })();
    return starting;
  }

  /** Alles aus: Mikrofon frei, kein Ton mehr. */
  function stop() {
    generation++;
    starting = null;
    switching = null;
    node?.port.postMessage({ type: 'stop' });
    node?.disconnect();
    source?.disconnect();
    stopTracks(mic);
    ctx?.close().catch(() => {});
    ctx = null;
    node = null;
    mic = null;
    source = null;
    micOk = false;
    last = null;
  }

  /** Endet die Spur (Gerät abgezogen), zum nächsten passenden Mikrofon wechseln – sonst bliebe der Anruf stumm. */
  function watchMic(stream) {
    stream?.getAudioTracks()[0]?.addEventListener('ended', () => {
      if (mic === stream) switchMic();
    });
  }

  /** Laufender Anruf: Mikrofon neu öffnen (anderes Gerät gewählt, angesteckt oder abgezogen) und ans Worklet hängen. */
  function switchMic() {
    if (!node || !ctx) return Promise.resolve(micOk);
    if (switching) return switching;
    const gen = generation;
    switching = (async () => {
      let stream = null;
      try {
        stream = await MeshAudioDevices.mic(MIC);
      } catch (e) {
        console.warn('Mikrofon nicht verfügbar:', e?.name || e);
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

  /** Eigenen Ton senden (verbunden und nicht stumm)? */
  function setSending(on) {
    if (sending === !!on) return;
    sending = !!on;
    node?.port.postMessage({ type: 'sending', on: sending });
  }

  /** Tonpaket von Teilnehmer k (seq | ADPCM-Block). Vor dem Start verworfen. */
  function receive(k, data) {
    node?.port.postMessage({ type: 'packet', k, data });
  }

  /** Teilnehmer ist weg: seinen Puffer freigeben. */
  function drop(k) {
    node?.port.postMessage({ type: 'drop', k });
  }

  /** Tonvorlauf (Jitterpuffer) für Teilnehmer k in ms, laut letztem Bericht des Worklets; 0 = (noch) kein Ton. */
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
    },
  };
})();

/**
 * Töne rund um den Anruf, erzeugt mit WebAudio: 'ring' (eingehend), 'ringback' (Freizeichen wie
 * in der App: 425 Hz, 1 s an, 4 s aus), 'reconnect' (nach 2 s alle 2,5 s zwei kurze Pieper, wie
 * TONE_PROP_BEEP2) oder null.
 */
const MeshCallTones = (() => {
  let ctx = null;
  let mode = null;
  let timer = null;
  let out = null;
  let idle = null;

  function context() {
    clearTimeout(idle);
    if (!ctx || ctx.state === 'closed') ctx = MeshAudioDevices.context(new AudioContext({ latencyHint: 'playback' }));
    ctx.resume().catch(() => {});
    return ctx;
  }

  /** Ein Ton: Frequenzen mit Lautstärke, Beginn und Dauer (Sekunden), weicher Anfang und Ende. */
  function tone(freqs, at, length, volume, decay = false) {
    const g = ctx.createGain();
    g.gain.setValueAtTime(0, at);
    g.gain.linearRampToValueAtTime(volume, at + 0.012);
    if (decay) g.gain.exponentialRampToValueAtTime(0.0008, at + length);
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
      },
    },
    ringback: {
      period: 5000,
      play(t) {
        tone([[425, 1]], t, 1, 0.12);
      },
    },
    reconnect: {
      delay: 2000,
      period: 2500,
      play(t) {
        tone([[400, 0.6], [1200, 0.4]], t, 0.04, 0.1);
        tone([[400, 0.6], [1200, 0.4]], t + 0.14, 0.04, 0.1);
      },
    },
  };

  function set(next) {
    const wanted = next && PATTERNS[next] ? next : null;
    if (wanted === mode) return;
    mode = wanted;
    clearTimeout(timer);
    timer = null;
    if (out) {
      // Laufende Töne kurz ausblenden statt abzuschneiden.
      const old = out;
      old.gain.setTargetAtTime(0, ctx.currentTime, 0.03);
      setTimeout(() => old.disconnect(), 300);
      out = null;
    }
    if (!mode) {
      // Gerät freigeben, wenn eine Weile nichts mehr klingt.
      clearTimeout(idle);
      idle = setTimeout(() => {
        if (mode || !ctx) return;
        ctx.close().catch(() => {});
        ctx = null;
      }, 3000);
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
    },
  };
})();
