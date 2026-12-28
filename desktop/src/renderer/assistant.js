'use strict';

/* global api, S, h, icon, t, canUse, toast, errorText, dialog, overlayRoot, menuButton, currentChat, setChildren, renderSidebar, openSettingsPage, setRow, setToggle, setInfo,
   patchChat, pauseVideos, pauseMusic, b64ToBlob, toLocalInput, LOCALE, MeshAudioDevices, MeshAssistantState, MeshAway */

/*
 * KI am Computer wie in der App (Stufe 69, assistantstate.js, DesktopAssistant.kt am Handy):
 *
 *  - Einstellungen → KI-Assistent: alles außer Adresse und Token des KI-Servers – die trägt man am Handy ein, dort bleiben sie.
 *  - Je Chat in dessen Info, wann der Assistent antwortet; antwortet er auf jede Nachricht, steht das über dem Verlauf.
 *  - „In Text umwandeln“ an Sprachnachrichten: Erst der Klick schickt die Aufnahme vom Handy an den KI-Server.
 *  - „Vorlesen“ im Menü einer Nachricht: Der Ton kommt in Stücken übers Handy und spielt hier. Immer nur eine; jede andere
 *    Tonquelle (pauseVideos in video.js) und das Verlassen des Chats beenden es.
 *  - Einstellungen → Abwesenheit: die eigene eintragen und beenden (das Banner der anderen zeigt away.js).
 */
const MeshAssistant = (() => {
  const A = MeshAssistantState;
  let state = A.read(null);
  const transcripts = new A.Transcripts();
  /** Modelle bzw. Stimmen werden gerade geholt: 'models' | 'voices' | 'test' | null. */
  let loading = null;
  /** Ergebnis der letzten Abfrage, steht unter ihrer Zeile: {what, text}. */
  let result = null;

  const redraw = () => {
    if (S.sideMode === 'settings') renderSidebar();
  };

  // ---------------------------------------------------------------- Stand vom Handy

  function update(m) {
    state = A.read(m);
    if (!state.speak) stopSpeaking();
    for (const el of document.querySelectorAll('.v-text')) fillTranscript(el);
    redraw();
  }

  function load() {
    if (canUse('assistant')) api.rpc('assistant').then(update, () => {});
  }

  /** Einzelne Einstellungen ändern; das Handy antwortet mit dem neuen Stand. Scheitert es, springt der Schalter zurück. */
  function set(patch) {
    return api.rpc('assistantSet', patch).then(update, (e) => {
      toast(errorText(e));
      redraw();
    });
  }

  // ---------------------------------------------------------------- Auswahl und Eingabe

  /** Auswahl als Dialog: options [[Wert, Text]], note darunter; onPick erst mit „OK“. */
  function choose({ title, options, value, note = null, onPick }) {
    let picked = value;
    const close = () => overlay.remove();
    const overlay = h(
      'div',
      { class: 'overlay', onclick: (e) => e.target === overlay && close() },
      h(
        'div',
        { class: 'dialog', role: 'dialog', 'aria-label': title },
        h('h3', {}, title),
        h(
          'div',
          { class: 'radio-list', role: 'radiogroup', 'aria-label': title },
          options.map(([v, label]) => h('label', { class: 'radio-row' }, h('input', { type: 'radio', name: 'assistant-choice', value: v, checked: v === value, onchange: () => { picked = v; } }), h('span', {}, label))),
        ),
        note ? h('p', { class: 'assistant-note' }, note) : null,
        h('div', { class: 'buttons' }, h('button', { onclick: close }, t('cancel')), h('button', { onclick: () => { close(); if (picked !== value) onPick(picked); } }, t('ok'))),
      ),
    );
    overlayRoot().append(overlay);
    overlay.querySelector('input:checked')?.focus();
  }

  const modeLabel = (mode) => t(`assistant_mode_${mode}`);

  function modeDialog(c) {
    choose({
      title: t('assistant_title'),
      options: A.modesFor(c).map((m) => [m, modeLabel(m)]),
      value: A.modeOf(c) || 'off',
      note: t('assistant_mode_note'),
      onPick: (mode) =>
        api.rpc('assistantMode', { chat: c.id, mode }).then(
          (r) => {
            patchChat(c.id, { assistant: r.mode });
            refreshChat();
          },
          (e) => toast(errorText(e)),
        ),
    });
  }

  function instructionsDialog() {
    const area = h('textarea', { class: 'sched-text', rows: 6, maxlength: A.MAX_INSTRUCTIONS, placeholder: t('assistant_instructions_hint'), 'aria-label': t('assistant_instructions') });
    area.value = state.instructions;
    dialog({ title: t('assistant_instructions'), text: t('assistant_instructions_note'), extra: area, confirm: t('save'), onConfirm: () => set({ instructions: area.value.trim() }) });
    area.focus();
  }

  /** Modelle bzw. Stimmen vom KI-Server holen – zugleich die Probe, ob er antwortet. */
  async function fetchNames(what) {
    if (loading) return null;
    loading = what;
    result = null;
    redraw();
    try {
      return (await api.rpc('assistantLists', { list: what === 'voices' ? 'voices' : 'models' })).names || [];
    } catch (e) {
      result = { what, text: errorText(e) };
      return null;
    } finally {
      loading = null;
      redraw();
    }
  }

  async function pickModel() {
    const names = await fetchNames('models');
    if (names) choose({ title: t('assistant_model'), options: [['', t('assistant_model_default')], ...names.map((n) => [n, n])], value: state.model, onPick: (model) => set({ model }) });
  }

  async function pickVoice() {
    const names = await fetchNames('voices');
    if (names) choose({ title: t('speak_voice'), options: [['', t('speak_voice_default')], ...names.map((n) => [n, capital(n)])], value: state.voice, onPick: (voice) => set({ voice }) });
  }

  async function test() {
    const names = await fetchNames('test');
    if (!names) return;
    result = { what: 'test', text: t('assistant_test_ok', { models: names.join(', ') || '–' }) };
    redraw();
  }

  const capital = (s) => s.charAt(0).toUpperCase() + s.slice(1);

  // ---------------------------------------------------------------- Einstellungen → KI-Assistent

  function settingsRow() {
    if (!canUse('assistant')) return null;
    const chats = S.chats.filter((c) => A.modeOf(c) && A.modeOf(c) !== 'off').length;
    const sub = !state.enabled ? t('assistant_row_off') : chats ? t('assistant_row_on', { count: chats }) : t('assistant_row_none');
    return setRow({ iconName: 'sparkle', title: t('assistant_title'), sub, onClick: () => { result = null; openSettingsPage('assistant'); } });
  }

  function page() {
    if (!state.known) load();
    const s = state;
    const off = !s.complete;
    const note = (text, cls = '') => h('p', { class: `profile-hint${cls ? ` ${cls}` : ''}` }, text);
    const status = (what) => (loading === what ? t('assistant_checking') : result?.what === what ? result.text : null);
    const toggle = (field, title, sub) => setToggle({ title, sub: off ? t('assistant_server_missing') : sub, checked: s[field], disabled: off, onChange: (v) => set({ [field]: v }) });
    const chats = S.chats.filter((c) => A.modeOf(c) && A.modeOf(c) !== 'off');
    return [
      toggle('enabled', t('assistant_use'), t('assistant_use_summary')),
      s.enabled && s.problem ? setInfo(t('assistant_problem'), s.problem) : null,
      s.primary ? null : note(t('assistant_primary_only'), 'assistant-error'),
      h('div', { class: 'list-label' }, t('assistant_server')),
      off ? null : setRow({ title: t('assistant_model'), sub: status('models') || s.model || t('assistant_model_default'), disabled: !!loading, onClick: pickModel }),
      off ? null : setRow({ title: t('assistant_test'), sub: status('test') || t('assistant_test_summary'), chevron: false, disabled: !!loading, onClick: test }),
      note(t(off ? 'assistant_server_enter' : 'assistant_server_note')),
      h('div', { class: 'list-label' }, t('assistant_answers')),
      setRow({ title: t('assistant_instructions'), sub: s.instructions ? shorten(s.instructions) : t('assistant_instructions_none'), onClick: instructionsDialog }),
      setRow({
        title: t('assistant_effort'),
        sub: t(`assistant_effort_${s.effort}`),
        onClick: () => choose({ title: t('assistant_effort'), options: A.EFFORTS.map((e) => [e, t(`assistant_effort_${e}`)]), value: s.effort, note: t('assistant_effort_note'), onPick: (effort) => set({ effort }) }),
      }),
      setToggle({ title: t('assistant_pictures'), sub: t('assistant_pictures_summary'), checked: s.pictures, onChange: (pictures) => set({ pictures }) }),
      setToggle({ title: t('assistant_web'), sub: t('assistant_web_summary'), checked: s.web, onChange: (web) => set({ web }) }),
      h('div', { class: 'list-label' }, t('assistant_speech')),
      toggle('transcribe', t('transcribe_use'), t('transcribe_use_summary')),
      toggle('speak', t('speak_use'), t('speak_use_summary')),
      s.speak ? setRow({ title: t('speak_voice'), sub: status('voices') || (s.voice ? capital(s.voice) : t('speak_voice_default')), disabled: !!loading, onClick: pickVoice }) : null,
      note(t('assistant_speech_note')),
      h('div', { class: 'list-label' }, t('assistant_chats')),
      ...chats.map((c) => setRow({ title: c.title || '', sub: modeLabel(A.modeOf(c)), onClick: () => modeDialog(c) })),
      chats.length ? null : note(t('assistant_chats_none')),
      note(t('assistant_explain_mark')),
      note(t('assistant_explain_privacy')),
    ].filter(Boolean);
  }

  const shorten = (s) => (s.length > 140 ? `${s.slice(0, 140)}…` : s);

  // ---------------------------------------------------------------- im Chat: Zeile in der Info, Banner

  /** Zeile „KI-Assistent“ in der Info eines Chats; null, wenn es hier keinen gibt. */
  function infoAction(c) {
    const mode = canUse('assistant') ? A.modeOf(c) : null;
    if (!mode) return null;
    return h(
      'button',
      { class: 'info-action', id: 'assistant-info', onclick: () => modeDialog(currentChat() || c) },
      icon('sparkle'),
      h('div', { class: 'info-body' }, h('div', { class: 'info-text' }, t('assistant_title')), h('div', { class: 'info-sub' }, modeLabel(mode))),
    );
  }

  /** Banner über dem Verlauf, solange der Assistent auf jede Nachricht antwortet, und die Zeile in der offenen Info nachziehen. */
  function refreshChat() {
    const c = currentChat();
    const bar = document.getElementById('assistant-bar');
    if (bar) bar.hidden = A.modeOf(c) !== 'every';
    const row = document.getElementById('assistant-info');
    const next = row && c ? infoAction(c) : null;
    if (next && next.textContent !== row.textContent) row.replaceWith(next);
    // Die Seite „KI-Assistent“ listet die Chats auf.
    if (S.sideMode === 'settings' && S.settingsPage === 'assistant' && page.chats !== chatsSignature()) {
      page.chats = chatsSignature();
      renderSidebar();
    }
  }

  const chatsSignature = () => JSON.stringify(S.chats.filter((c) => A.modeOf(c) && A.modeOf(c) !== 'off').map((c) => [c.id, c.title, c.assistant]));

  /** Leisten für den Kopf des Gesprächs: „antwortet auf jede Nachricht“ und „Wird vorgelesen“. */
  function bars() {
    const c = currentChat();
    return [
      h('button', { class: 'assistant-bar', id: 'assistant-bar', type: 'button', hidden: A.modeOf(c) !== 'every', onclick: () => modeDialog(currentChat()) }, icon('sparkle'), h('span', {}, t('assistant_banner'))),
      h('div', { class: 'speak-bar', id: 'speak-bar', role: 'status', hidden: true }),
    ];
  }

  // ---------------------------------------------------------------- Sprachnachricht als Text

  /** Platz für den Text unter der Wellenform – leer und versteckt, solange es nichts zu zeigen gibt. */
  function transcriptEl(m) {
    const el = h('div', { class: 'v-text' });
    el._message = m;
    fillTranscript(el);
    return el;
  }

  function fillTranscript(el) {
    const m = el._message;
    if (!m) return;
    const now = A.transcribable(m) ? transcripts.of(m) : null;
    const act = (label) => h('button', { class: 'link-btn', type: 'button', onclick: (e) => { e.stopPropagation(); transcribe(m); } }, label);
    const parts = [];
    if (now?.state === 'running') parts.push(h('span', { class: 'v-text-note', role: 'status' }, t('transcribe_running')));
    else if (now?.state === 'done' && now.text) parts.push(...longText(now.text));
    else if (now?.state === 'done') parts.push(h('span', { class: 'v-text-note' }, t('transcribe_empty')));
    else if (now?.state === 'failed') {
      parts.push(h('span', { class: 'v-text-note', role: 'status' }, now.reason));
      if (now.again !== false && state.transcribe) parts.push(act(t('transcribe_retry')));
    } else if (state.transcribe && A.transcribable(m)) parts.push(act(t('transcribe_action')));
    el.hidden = !parts.length;
    setChildren(el, parts);
  }

  /** Wie in der App: gekürzt auf acht Zeilen, „Mehr anzeigen“ zeigt alles. */
  function longText(text) {
    const body = h('div', { class: 'v-text-body clamp', dir: 'auto' }, text);
    const more = h('button', { class: 'link-btn', type: 'button', hidden: true }, t('transcribe_more'));
    more.onclick = (e) => {
      e.stopPropagation();
      more.textContent = t(body.classList.toggle('clamp') ? 'transcribe_more' : 'transcribe_less');
    };
    // Erst im Dokument steht fest, ob etwas abgeschnitten ist.
    requestAnimationFrame(() => { more.hidden = body.scrollHeight <= body.clientHeight + 1; });
    return [body, more];
  }

  function setTranscript(id, entry) {
    transcripts.set(id, entry);
    for (const el of document.querySelectorAll('.v-text')) if (el._message?.id === id) fillTranscript(el);
  }

  async function transcribe(m) {
    if (transcripts.of(m)?.state === 'running') return;
    setTranscript(m.id, { state: 'running' });
    try {
      let r = await api.rpc('transcribe', { message: m.id, start: true });
      while (r.state === 'running') {
        await pause(POLL_MS);
        r = await api.rpc('transcribe', { message: m.id });
      }
      setTranscript(m.id, r.state === 'none' ? null : { state: r.state, text: r.text || '', reason: r.reason || '', again: r.again });
    } catch (e) {
      setTranscript(m.id, { state: 'failed', reason: errorText(e), again: true });
    }
  }

  /** Fertiger Text zu m, etwa für „Kopieren“ im Menü; sonst null. */
  function transcriptOf(m) {
    const now = A.transcribable(m) ? transcripts.of(m) : null;
    return now?.state === 'done' && now.text ? now.text : null;
  }

  /** Das Handy lässt eine Nachfrage selbst warten; die Pause bremst nur, falls es sofort antwortet. */
  const POLL_MS = 400;
  const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

  // ---------------------------------------------------------------- Vorlesen

  /** Was gerade vorgelesen wird: {chat, id, loading, error, el, url, done}; null = nichts. */
  let speaking = null;

  function menuItem(m) {
    return state.speak && canUse('assistant') && A.speakable(m) ? menuButton(t('speak_action'), 'volume', () => speak(m)) : null;
  }

  async function speak(m) {
    // Nie zwei Tonquellen zugleich – pauseVideos beendet auch ein laufendes Vorlesen.
    pauseVideos();
    pauseMusic();
    S.audio?.el.pause();
    const run = { chat: S.open, id: m.id, loading: true, error: null, el: null, url: null, done: null };
    speaking = run;
    drawSpeakBar();
    try {
      let next = part(run, 0);
      for (let i = 0; next; i++) {
        const sound = await next;
        if (speaking !== run) return;
        // Das folgende Stück entsteht, während dieses läuft; scheitert es, kommt der Fehler oben beim Warten an.
        next = i + 1 < sound.parts ? part(run, i + 1) : null;
        next?.catch(() => {});
        run.loading = false;
        drawSpeakBar();
        await play(run, sound);
        if (speaking !== run) return;
        run.loading = true;
        if (next) drawSpeakBar();
      }
      stopSpeaking();
    } catch (e) {
      if (speaking !== run) return;
      run.loading = false;
      run.error = errorText(e);
      drawSpeakBar();
    }
  }

  /** Stück i vom Handy, sobald es fertig ist; null, wenn das Vorlesen inzwischen beendet ist. */
  async function part(run, i) {
    while (speaking === run) {
      const r = await api.rpc('speak', { message: run.id, part: i });
      if (r.ready) return r;
      await pause(POLL_MS);
    }
    return null;
  }

  async function play(run, sound) {
    run.url = URL.createObjectURL(b64ToBlob(sound.data, sound.mime || 'audio/wav'));
    try {
      const a = MeshAudioDevices.media(new Audio(run.url));
      run.el = a;
      await new Promise((resolve, reject) => {
        run.done = resolve;
        a.onended = resolve;
        a.onerror = () => reject(new Error(t('speak_failed')));
        a.play().catch(reject);
      });
    } finally {
      release(run);
    }
  }

  function release(run) {
    if (run.el) {
      run.el.onended = null;
      run.el.onerror = null;
      run.el.pause();
      run.el.removeAttribute('src');
      run.el = null;
    }
    if (run.url) URL.revokeObjectURL(run.url);
    run.url = null;
    run.done = null;
  }

  function stopSpeaking() {
    const run = speaking;
    if (!run) return;
    speaking = null;
    const done = run.done;
    release(run);
    done?.();
    drawSpeakBar();
  }

  /** Neu gezeichnetes Gespräch: Gehört das Vorlesen zu einem anderen Chat, ist Schluss – sonst spräche es, ohne dass man sieht, warum. */
  function syncSpeaking() {
    if (speaking && speaking.chat !== S.open) stopSpeaking();
    else drawSpeakBar();
  }

  function drawSpeakBar() {
    const bar = document.getElementById('speak-bar');
    if (!bar) return;
    const run = speaking;
    bar.hidden = !run;
    bar.classList.toggle('failed', !!run?.error);
    setChildren(
      bar,
      run
        ? [
            icon(run.error ? 'info' : 'volume'),
            h('span', {}, run.error || t(run.loading ? 'speak_preparing' : 'speak_running')),
            h('button', { class: 'icon-btn', type: 'button', title: t(run.error ? 'close' : 'speak_stop'), 'aria-label': t(run.error ? 'close' : 'speak_stop'), onclick: stopSpeaking }, icon('close')),
          ]
        : [],
    );
  }

  // ---------------------------------------------------------------- Einstellungen → Abwesenheit

  /** Eigene Abwesenheit laut Handy ({from, until, text}, null = keine); undefined = noch nicht gefragt. */
  let away;
  let awayError = null;
  /** Entwurf auf der Seite: from null = ab sofort. */
  let draft = null;
  let saving = false;

  function loadAway() {
    api.rpc('away').then(
      (r) => {
        away = A.readAway(r, Date.now());
        awayError = null;
        draft = null;
        redraw();
      },
      (e) => {
        awayError = errorText(e);
        redraw();
      },
    );
  }

  const moment = (at) => MeshAway.moment(at, Date.now(), LOCALE);

  function awaySummary() {
    const now = Date.now();
    if (!away || away.until <= now) return t('away_off');
    return away.from <= now ? t('away_active', { until: moment(away.until) }) : t('away_planned', { from: moment(away.from), until: moment(away.until) });
  }

  function awayRow() {
    if (!canUse('awayEdit')) return null;
    if (away === undefined && awayError === null) {
      awayError = '';
      loadAway();
    }
    return setRow({ iconName: 'event', title: t('away_title'), sub: awaySummary(), onClick: () => { draft = null; loadAway(); openSettingsPage('away'); } });
  }

  function saveAway(params) {
    saving = true;
    redraw();
    api
      .rpc('awaySet', params)
      .then(
        (r) => {
          away = A.readAway(r, Date.now());
          draft = null;
          toast(awaySummary());
        },
        (e) => toast(errorText(e)),
      )
      .finally(() => {
        saving = false;
        redraw();
      });
  }

  function awayPage() {
    if (away === undefined) return [h('p', { class: 'profile-hint' }, awayError || t('loading'))];
    const current = away && away.until > Date.now() ? away : null;
    draft ??= { from: current?.from ?? null, until: current?.until ?? null, text: current?.text ?? '' };
    const hint = h('p', { class: 'profile-hint assistant-error', role: 'status' });
    const preview = h('div', { class: 'away-bar away-preview' });
    const save = h('button', { class: 'pill proxy-save', type: 'button' }, t(current ? 'away_update' : 'away_save'));
    /** Nur Hinweis, Vorschau und Knopf nachziehen – die Felder behalten Fokus und Schreibmarke. */
    const refresh = () => {
      const { problem, away: next } = A.checkAway(draft, Date.now());
      const same = !!current && !!next && draft.from === current.from && next.until === current.until && next.text === current.text;
      hint.textContent = problem && problem !== 'missing' ? t(`away_${problem}`) : '';
      hint.hidden = !hint.textContent;
      save.disabled = saving || !next || same;
      preview.hidden = !next;
      if (next) setChildren(preview, [h('div', {}, t('away_banner', { name: S.profile?.name || t('you'), from: moment(next.from), until: moment(next.until) })), next.text ? h('div', { class: 'away-text' }, next.text) : null].filter(Boolean));
    };
    save.onclick = () => {
      const { away: next } = A.checkAway(draft, Date.now());
      // „Ab sofort“ beginnt am Handy, wenn die Anfrage dort ankommt.
      if (next) saveAway({ ...(draft.from == null ? {} : { from: draft.from }), until: next.until, text: next.text });
    };
    const time = (key, label) =>
      h(
        'label',
        { class: 'set-row proxy-field' },
        h('span', { class: 'set-text' }, h('span', { class: 'set-title' }, label)),
        h('input', {
          type: 'datetime-local',
          class: 'proxy-input',
          'data-away': key,
          value: draft[key] == null ? '' : toLocalInput(draft[key]),
          oninput: (e) => {
            const at = new Date(e.target.value).getTime();
            draft[key] = Number.isFinite(at) ? at : null;
            refresh();
          },
        }),
      );
    const area = h('textarea', { class: 'sched-text', rows: 3, maxlength: A.MAX_AWAY_TEXT, placeholder: t('away_text_hint'), 'aria-label': t('away_text'), 'data-away': 'text', oninput: (e) => { draft.text = e.target.value; refresh(); } });
    area.value = draft.text;
    refresh();
    // Neu gezeichnet (etwa neues Profil vom Handy), während jemand tippt: im selben Feld weiter.
    const focused = document.activeElement?.dataset?.away;
    if (focused) queueMicrotask(() => document.querySelector(`[data-away="${focused}"]`)?.focus());
    return [
      setInfo(t('away_state'), awaySummary()),
      h('p', { class: 'profile-hint' }, t('away_explain')),
      h('div', { class: 'list-label' }, t('away_period')),
      time('from', t('away_from')),
      time('until', t('away_until')),
      h('p', { class: 'profile-hint' }, t('away_from_hint')),
      h('div', { class: 'list-label' }, t('away_text')),
      h('div', { class: 'away-message' }, area),
      hint,
      preview,
      h('div', { class: 'proxy-actions' }, save, current ? h('button', { class: 'pill', type: 'button', disabled: saving, onclick: () => saveAway({}) }, t('away_end')) : null),
    ];
  }

  return { update, load, settingsRow, page, awayRow, awayPage, infoAction, refreshChat, bars, transcriptEl, transcriptOf, menuItem, stopSpeaking, syncSpeaking };
})();
