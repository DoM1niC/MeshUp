'use strict';

/*
 * KI-Assistent, Sprachnachrichten als Text, Vorlesen und eigene Abwesenheit am Computer (Stufe 69, DesktopAssistant.kt am Handy):
 * was sich ohne Oberfläche prüfen lässt. Den Stand schickt das Handy als Ereignis „assistant“ – Adresse und Token des KI-Servers
 * sind nie dabei; mit ihm spricht nur das Handy. Die Oberfläche dazu ist assistant.js.
 *
 * Läuft in der Oberfläche (window.MeshAssistantState) und unter Node (Tests).
 */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.MeshAssistantState = api;
})(globalThis, () => {
  const MODES = Object.freeze(['off', 'called', 'every']);
  const EFFORTS = Object.freeze(['auto', 'off', 'low', 'medium', 'high', 'xhigh']);
  /** Wie AssistantRules.MAX_INSTRUCTIONS und Away.MAX_TEXT bzw. MAX_SPAN_MS der App. */
  const MAX_INSTRUCTIONS = 2000;
  const MAX_AWAY_TEXT = 200;
  const MAX_AWAY_MS = 366 * 24 * 3600_000;
  /** So viele umgewandelte Sprachnachrichten bleiben hier gemerkt; ältere kennt das Handy noch. */
  const MAX_TRANSCRIPTS = 200;
  /** Arten von Nachrichten, die sich vorlesen lassen: Text, Foto und Datei mit Bildunterschrift (KIND in app.js). */
  const SPEAKABLE = new Set([0, 1, 5]);
  const VOICE = 3;

  const text = (v) => (typeof v === 'string' ? v : '');

  /** Stand vom Handy; unbekannt bzw. ohne eingetragenen Server ist alles aus. */
  function read(m) {
    const complete = m?.complete === true;
    return {
      known: !!m,
      complete,
      primary: m?.primary !== false,
      enabled: complete && m.enabled === true,
      model: text(m?.model),
      instructions: text(m?.instructions),
      web: m?.web === true,
      effort: EFFORTS.includes(m?.effort) ? m.effort : 'auto',
      pictures: m?.pictures !== false,
      transcribe: complete && m.transcribe === true,
      speak: complete && m.speak === true,
      voice: text(m?.voice),
      problem: text(m?.problem) || null,
    };
  }

  /** Wann der Assistent in diesem Chat antwortet; null = hier gibt es keinen (ältere Handys nennen nichts). */
  function modeOf(chat) {
    return MODES.includes(chat?.assistant) ? chat.assistant : null;
  }

  /** Was sich in diesem Chat wählen lässt: „auf jede Nachricht“ nur in Einzelchats (AssistantRules.direct). */
  function modesFor(chat) {
    const direct = chat?.network ? chat.netKind === 'dm' : !!chat && !chat.group && !chat.broadcast;
    return direct ? MODES : MODES.filter((m) => m !== 'every');
  }

  /** Lässt sich m vorlesen? Wie im Menü der App: Text und Bildunterschriften, nichts Gelöschtes und kein „Einmal ansehen“. */
  function speakable(m) {
    return !!m && !m.deleted && !m.system && !m.viewOnce && SPEAKABLE.has(m.kind) && text(m.text).trim() !== '';
  }

  /** Sprachnachricht, die das Handy schon hat und die man behalten darf? */
  function transcribable(m) {
    return !!m && !m.deleted && !m.viewOnce && m.kind === VOICE && !!m.voice && m.voice.ready !== false;
  }

  /**
   * Umgewandelte Sprachnachrichten: je Nachricht {state: running | done | failed, text, reason, again}. Höchstens max, die am
   * längsten unberührten gehen zuerst – laufende nie (sonst verschwände der Fortschritt).
   */
  class Transcripts {
    constructor(max = MAX_TRANSCRIPTS) {
      this.max = max;
      this.map = new Map();
    }

    /** Stand zu m: der hier gemerkte, sonst was das Handy mit der Nachricht schickte; null = noch nichts. */
    of(m) {
      const own = this.map.get(m.id);
      if (own) return own;
      const known = text(m.voice?.transcript);
      return known ? { state: 'done', text: known } : null;
    }

    set(id, entry) {
      this.map.delete(id);
      if (!entry) return;
      this.map.set(id, entry);
      for (const [old, e] of this.map) {
        if (this.map.size <= this.max) break;
        if (e.state !== 'running' && old !== id) this.map.delete(old);
      }
    }
  }

  /**
   * Eingetragene Abwesenheit prüfen: from null = ab sofort. → {problem: null | 'missing' | 'before' | 'past' | 'long', away}; away =
   * {from, until, text}, wenn alles stimmt.
   */
  function checkAway(draft, now) {
    const from = Number.isFinite(draft?.from) ? draft.from : now;
    const until = draft?.until;
    const problem = !Number.isFinite(until) ? 'missing' : until <= from ? 'before' : until <= now ? 'past' : until - from > MAX_AWAY_MS ? 'long' : null;
    return { problem, away: problem ? null : { from, until, text: text(draft.text).replace(/\s*[\r\n]+\s*/g, ' ').trim().slice(0, MAX_AWAY_TEXT) } };
  }

  /** Eigene Abwesenheit aus der Antwort auf „away“ bzw. „awaySet“; null = keine oder schon vorbei. */
  function readAway(r, now) {
    if (!r || !Number.isFinite(r.from) || !Number.isFinite(r.until) || r.until <= now) return null;
    return { from: r.from, until: r.until, text: text(r.text) };
  }

  return { MODES, EFFORTS, MAX_INSTRUCTIONS, MAX_AWAY_TEXT, MAX_AWAY_MS, MAX_TRANSCRIPTS, read, modeOf, modesFor, speakable, transcribable, Transcripts, checkAway, readAway };
});
