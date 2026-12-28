'use strict';
/* global h, icon, t, api, S, b64ToBlob, errorText, overlayRoot, closeFloating, trimEditor, clipTime, MeshMediaLoad, MeshStoryLayers */

/*
 * Wetter und Musik für den Status-Editor aussuchen (storyeditor.js), wie WeatherPicker.kt und MusicPicker.kt in der App. Beides
 * fragt das Handy ab (Stufe 68, „storyWeather“ und „storyMusic“ – phonecompat.js): Dort liegen Schalter, Adresse und Token, der
 * Computer bekommt nur Treffer, Wetter, Cover und den gewählten Titel. Gefragt wird nur, wenn hier jemand etwas sucht oder antippt.
 *
 *   MeshStoryPickers.weather() → Promise<{name, kind, celsius, low, high, night, fahrenheit} | null>
 *   MeshStoryPickers.music({current, maxMs, video}) → Promise<{track, cover, blob, range: {startMs, endMs}} | null>
 */
const MeshStoryPickers = (() => {
  /** Pause nach dem Tippen und kürzeste Suche wie in der App (der Wetterdienst erlaubt nur wenige Anfragen). */
  const WEATHER = { wait: 600, min: 3 };
  const MUSIC = { wait: 350, min: 2 };
  /** Der Titel lädt am Handy vom Musikserver: so oft nachfragen, ob er da ist. */
  const LOAD_POLL_MS = 400;
  const COVER = { list: 160, card: 800 };
  /** Wellenform nur bis zu dieser Länge (ein stundenlanger Mix bräuchte zu viel Speicher) – darüber bleibt sie flach. */
  const WAVE_MAX_SECONDS = 20 * 60;
  const WAVE_RATE = 8000;
  const WAVE_BARS = 96;

  /** Dialog, der genau einmal antwortet: Schließen, Esc und Klick daneben sind null. build({done, onClose}) → Inhalt. */
  function ask(cls, label, build) {
    closeFloating();
    return new Promise((resolve) => {
      const closers = [];
      const done = (value) => {
        if (!overlay.isConnected) return;
        overlay.remove();
        closers.forEach((fn) => fn());
        resolve(value);
      };
      const overlay = h('div', { class: 'overlay', onclick: (e) => e.target === overlay && done(null) });
      overlay.requestClose = () => done(null);
      overlay.append(h('div', { class: `dialog pick ${cls}`, role: 'dialog', 'aria-label': label }, ...build({ done, onClose: (fn) => closers.push(fn), open: () => overlay.isConnected })));
      overlayRoot().append(overlay);
      overlay.querySelector('input')?.focus();
    });
  }

  const header = (title, done, back = null) =>
    h(
      'div',
      { class: 'pick-head' },
      h('div', { class: 'sp-head' }, back ? h('button', { class: 'icon-btn', type: 'button', title: t('back'), 'aria-label': t('back'), onclick: back }, icon('back')) : null, h('h3', {}, title)),
      h('button', { class: 'icon-btn', type: 'button', title: t('close'), 'aria-label': t('close'), onclick: () => done(null) }, icon('close')),
    );
  const label = (text) => h('div', { class: 'list-label' }, text);
  const note = (text) => h('div', { class: 'empty-list' }, text);
  const spinner = () => h('div', { class: 'spinner center' });

  /** Suchfeld: search(text) nach einer kurzen Pause ab min Zeichen, sonst idle(); nur die Antwort auf die letzte Eingabe zählt. */
  function searchField(placeholder, { wait, min }, { search, idle }) {
    let timer = null;
    const input = h('input', { type: 'search', placeholder, 'aria-label': placeholder, maxlength: '100', spellcheck: 'false' });
    const run = (now) => {
      clearTimeout(timer);
      const text = input.value.trim();
      if (text.length < min) idle();
      else timer = setTimeout(() => search(text), now ? 0 : wait);
    };
    input.addEventListener('input', () => run(false));
    input.addEventListener('keydown', (e) => e.key === 'Enter' && run(true));
    return { input, el: h('label', { class: 'search' }, icon('search'), input), stop: () => clearTimeout(timer) };
  }

  // ------------------------------------------------------------------ Wetter

  function weather() {
    return ask('sp-weather', t('weather_pick_title'), ({ done, onClose, open }) => {
      let turn = 0;
      const list = h('div', { class: 'pick-list sp-list' });
      const row = (glyph, title, sub, fn) => h('button', { class: 'pick-row', type: 'button', onclick: fn }, h('span', { class: 'round-icon' }, icon(glyph)), h('span', { class: 'pick-title' }, title, sub ? h('small', {}, sub) : null));
      const placeRow = (p) => row('place', p.name, p.details, () => fetchWeather({ action: 'weather', name: p.name, details: p.details || '', lat: p.lat, lon: p.lon }));

      /** Standort und zuletzt gewählte Orte (sie liegen am Handy); message: Hinweis bzw. Fehler darüber. */
      function home(message = null) {
        turn++;
        const recent = S.storyTools?.weather?.places || [];
        list.replaceChildren(
          ...[
            message ? h('p', { class: 'pick-hint', role: 'alert' }, message) : null,
            // Den Standort bestimmt das Handy, erst auf diesen Klick und nur ungefähr; der Computer erfährt ihn nicht.
            row('myLocation', t('weather_here'), t('weather_here_summary'), () => fetchWeather({ action: 'here' })),
            recent.length ? label(t('weather_recent')) : null,
            ...recent.map(placeRow),
          ].filter(Boolean),
        );
      }

      async function fetchWeather(request) {
        const mine = ++turn;
        list.replaceChildren(spinner());
        try {
          const r = await api.rpc('storyWeather', request);
          if (open() && mine === turn) done(r.weather);
          // Gemerkt hat sich den Ort das Handy – die Liste kommt beim nächsten Öffnen des Editors, hier gleich dazu.
          if (r.places && S.storyTools?.weather) S.storyTools.weather.places = r.places;
        } catch (e) {
          if (open() && mine === turn) home(errorText(e));
        }
      }

      const field = searchField(t('weather_search'), WEATHER, {
        idle: () => home(),
        search: async (query) => {
          const mine = ++turn;
          list.replaceChildren(spinner());
          try {
            const { places } = await api.rpc('storyWeather', { action: 'search', query });
            if (open() && mine === turn) list.replaceChildren(...(places.length ? places.map(placeRow) : [note(t('weather_no_hits'))]));
          } catch (e) {
            if (open() && mine === turn) home(errorText(e));
          }
        },
      });
      onClose(field.stop);
      home();
      return [header(t('weather_pick_title'), done), field.el, list, h('p', { class: 'sp-source' }, t('weather_source'))];
    });
  }

  // ------------------------------------------------------------------ Musik

  /** Cover als Bild (null = keins); side: längste Seite, die der Server schicken soll. */
  async function coverOf(id, side) {
    const r = await api.rpc('storyMusic', { action: 'cover', track: id, side });
    return r?.data ? createImageBitmap(b64ToBlob(r.data, r.mime)) : null;
  }

  /** Höhen der Wellenform (0…1) aus den Bytes des Lieds; null, wenn es zu lang ist oder sich nicht lesen lässt. */
  async function wavesOf(bytes, seconds) {
    if (seconds > WAVE_MAX_SECONDS) return null;
    try {
      // Eine niedrige Abtastrate reicht für die Balken und spart Speicher. decodeAudioData nimmt sich den Puffer: Kopie.
      const audio = await new OfflineAudioContext(1, 1, WAVE_RATE).decodeAudioData(bytes.slice().buffer);
      const data = audio.getChannelData(0);
      const size = Math.max(1, Math.floor(data.length / WAVE_BARS));
      const peaks = Array.from({ length: WAVE_BARS }, (_, i) => {
        let sum = 0;
        for (let k = i * size; k < Math.min(data.length, (i + 1) * size); k++) sum += data[k] * data[k];
        return Math.sqrt(sum / size);
      });
      const top = Math.max(...peaks);
      return top > 0 ? peaks.map((p) => Math.max(0.08, p / top)) : null;
    } catch {
      return null;
    }
  }

  /**
   * Titel vom Handy holen: „load“ stößt es an und sagt, wie weit es ist (onProgress 0…1), danach kommt die Datei in Stücken wie
   * jede andere (fileInfo, fileChunk mit storyMusic) – nur für diese Ansicht, nichts bleibt am Computer liegen.
   */
  async function audioOf(track, { onProgress, open }) {
    for (;;) {
      const r = await api.rpc('storyMusic', { action: 'load', track: track.id, seconds: track.seconds || 0 });
      if (!open()) return null;
      if (r.ready) break;
      onProgress((r.progress || 0) * 0.7);
      await new Promise((resolve) => setTimeout(resolve, LOAD_POLL_MS));
    }
    const info = await api.rpc('fileInfo', { storyMusic: track.id });
    const bytes = new Uint8Array(info.size);
    let next = 0;
    let got = 0;
    const worker = async () => {
      while (next < info.chunks && open()) {
        const index = next++;
        const r = await api.rpc('fileChunk', { storyMusic: track.id, index });
        bytes.set(new Uint8Array(await b64ToBlob(r.data, '').arrayBuffer()), index * info.chunkSize);
        onProgress(0.7 + (0.3 * ++got) / info.chunks);
      }
    };
    await Promise.all([worker(), worker(), worker()]);
    return open() ? bytes : null;
  }

  /**
   * Titel und Ausschnitt wählen. current: schon gewählte Musik – dann gleich ihr Ausschnitt; maxMs: höchstens so lang (Länge des
   * Videos bzw. eines Status), video: für den Hinweis dazu.
   */
  function music({ current = null, maxMs = 90000, video = false } = {}) {
    return ask('sp-music', t('dnsmusic_pick_title'), ({ done, onClose, open }) => {
      let trim = null;
      let field = null;
      let turn = 0;
      const root = h('div', { class: 'sp-body' });
      const stopTrim = () => {
        const url = trim?.url;
        trim?.destroy();
        trim = null;
        if (url) URL.revokeObjectURL(url);
      };
      onClose(() => {
        field?.stop();
        stopTrim();
      });

      function trackRow(track) {
        const face = h('span', { class: 'sp-cover' }, icon('music'));
        MeshMediaLoad.whenVisible(face, () => {
          api
            .rpc('storyMusic', { action: 'cover', track: track.id, side: COVER.list })
            .then((r) => r?.data && open() && face.replaceChildren(h('img', { src: `data:${r.mime};base64,${r.data}`, alt: '' })))
            .catch(() => {});
        });
        const details = [track.artist, track.album && track.album !== track.title && track.album !== track.artist ? track.album : ''].filter(Boolean).join(' · ');
        return h(
          'button',
          { class: 'pick-row', type: 'button', onclick: () => part(track) },
          face,
          h('span', { class: 'pick-title' }, track.title, details ? h('small', {}, details) : null),
          track.seconds ? h('span', { class: 'sp-time' }, clipTime(track.seconds * 1000)) : null,
        );
      }

      /** Erste Seite: Suche, sonst was gerade läuft und die Lieblingssongs. */
      function choose() {
        stopTrim();
        const list = h('div', { class: 'pick-list sp-list' });
        const show = async (load, rows) => {
          const mine = ++turn;
          list.replaceChildren(spinner());
          try {
            const r = await load();
            if (open() && mine === turn) list.replaceChildren(...rows(r));
          } catch (e) {
            if (open() && mine === turn) list.replaceChildren(h('p', { class: 'pick-hint', role: 'alert' }, errorText(e)), h('div', { class: 'buttons' }, h('button', { type: 'button', onclick: () => show(load, rows) }, t('dnsmusic_retry'))));
          }
        };
        const start = () =>
          show(
            () => api.rpc('storyMusic', { action: 'start' }),
            (r) => [
              ...(r.now ? [label(t('dnsmusic_now')), trackRow(r.now)] : []),
              ...(r.liked?.length ? [label(t('dnsmusic_liked')), ...r.liked.map(trackRow)] : [note(t('dnsmusic_no_likes'))]),
            ],
          );
        field?.stop();
        field = searchField(t('dnsmusic_search'), MUSIC, {
          idle: start,
          search: (query) => show(() => api.rpc('storyMusic', { action: 'search', query }), (r) => (r.tracks.length ? r.tracks.map(trackRow) : [note(t('dnsmusic_no_hits'))])),
        });
        root.replaceChildren(header(t('dnsmusic_pick_title'), done), field.el, list);
        field.input.focus();
        start();
      }

      /** Zweite Seite: Titel laden, hören und den Ausschnitt wählen. have: die schon geladene Musik dazu. */
      async function part(track, have = null) {
        const mine = ++turn;
        field?.stop();
        const progress = h('progress', { max: '1', value: '0', 'aria-label': t('dnsmusic_loading') });
        const body = h('div', { class: 'sp-trim' }, h('div', { class: 'sp-load' }, spinner(), progress));
        root.replaceChildren(header(t('dnsmusic_trim_title'), done, () => choose()), body);
        const here = () => open() && mine === turn;
        try {
          // Ohne Cover geht es auch – dann steht eine Note auf der Karte.
          const cover = have ? have.cover : await coverOf(track.id, COVER.card).catch(() => null);
          const bytes = have ? new Uint8Array(await have.blob.arrayBuffer()) : await audioOf(track, { onProgress: (p) => (progress.value = p), open: here });
          if (!bytes || !here()) return;
          const blob = have ? have.blob : new Blob([bytes]);
          showTrim({ track, cover, blob, bytes, range: have?.range || null, body });
        } catch (e) {
          if (!here()) return;
          body.replaceChildren(h('p', { class: 'pick-hint', role: 'alert' }, errorText(e)), h('div', { class: 'buttons' }, h('button', { type: 'button', onclick: () => part(track, have) }, t('dnsmusic_retry'))));
        }
      }

      function showTrim({ track, cover, blob, bytes, range, body }) {
        const url = URL.createObjectURL(blob);
        const face = h('span', { class: 'sp-cover large' }, icon('music'));
        if (cover) {
          const c = h('canvas', { width: '240', height: '240' });
          const side = Math.min(cover.width, cover.height);
          c.getContext('2d').drawImage(cover, (cover.width - side) / 2, (cover.height - side) / 2, side, side, 0, 0, 240, 240);
          face.replaceChildren(c);
        }
        const play = h('button', { class: 'round-icon sp-play', type: 'button', title: t('video_play'), 'aria-label': t('video_play') }, icon('play'));
        const view = h('div', { class: 'sp-now' }, face, h('div', { class: 'sp-now-text' }, h('b', {}, track.title), h('span', {}, track.artist || '')), play);
        const host = h('div', { class: 'sp-trim-host' });
        const ok = h('button', { class: 'sp-use', type: 'button', disabled: true }, t('done'));
        body.replaceChildren(host, h('p', { class: 'sp-source' }, video ? t('dnsmusic_trim_video', { time: clipTime(maxMs) }) : t('dnsmusic_share_note')), h('div', { class: 'buttons' }, ok));
        // Passt der frühere Ausschnitt nicht mehr (das Video ist inzwischen kürzer), kürzt der Editor ihn.
        trim = trimEditor(host, url, { start: range, maxMs, sound: { view, waves: wavesOf(bytes, track.seconds || 0), initialMs: MeshStoryLayers.MUSIC_DEFAULT_MS } });
        trim.url = url;
        const audio = trim.player.video;
        audio.addEventListener('loadedmetadata', () => (ok.disabled = !Number.isFinite(audio.duration)));
        audio.addEventListener('error', () => {
          if (audio.src) body.replaceChildren(h('p', { class: 'pick-hint', role: 'alert' }, t('dnsmusic_unplayable')));
        });
        const sync = () => {
          play.replaceChildren(icon(audio.paused ? 'play' : 'pause'));
          play.title = t(audio.paused ? 'video_play' : 'pause');
          play.setAttribute('aria-label', play.title);
        };
        for (const ev of ['play', 'pause']) audio.addEventListener(ev, sync);
        play.onclick = () => (audio.paused ? audio.play().catch(() => {}) : audio.pause());
        ok.onclick = () => done({ track, cover, blob, range: trim.selection });
        ok.focus();
      }

      if (current) queueMicrotask(() => part(current.track, current));
      else queueMicrotask(choose);
      return [root];
    });
  }

  return Object.freeze({ weather, music, wavesOf });
})();
