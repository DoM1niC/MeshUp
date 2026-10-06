'use strict';

/*
 * Ladebildschirm wie bei WhatsApp Web: Logo, „Deine Chats werden geladen …“, Fortschrittsbalken und „Ende-zu-Ende-
 * verschlüsselt“. Das Gerüst steht schon in index.html (sichtbar, bevor das Skript da ist – im Browser ist app.js groß);
 * hier kommen Texte und Fortschritt dazu. app.js meldet die Schritte (step) und blendet ihn aus (done): beim Koppeln
 * sofort, sonst sobald die Chatliste vom Handy da ist – oder nach MAX_MS, wenn das Handy auf sich warten lässt (dann
 * erklärt der Hinweis in der Seitenleiste, worauf MeshUp wartet).
 */
(function (root) {
  const MAX_MS = 9000;
  const started = Date.now();
  let finished = false;
  let timer = null;

  const el = () => document.getElementById('boot');

  function texts() {
    const t = root.MeshI18n?.t || ((k) => k);
    const lock = document.getElementById('boot-lock');
    if (lock && !lock.textContent) lock.append(t('welcome_lock'));
  }

  /** Fortschritt 0 … 1 und was gerade passiert. Nie rückwärts: Ein neuer Stand vom Handy setzt den Balken nicht zurück. */
  function step(progress, text) {
    const boot = el();
    if (!boot || finished) return;
    texts();
    const bar = document.getElementById('boot-progress');
    const now = Number(bar?.dataset.p || 0);
    if (bar && progress > now) {
      bar.dataset.p = String(progress);
      bar.style.transform = `scaleX(${progress})`;
    }
    const title = document.getElementById('boot-title');
    if (title && text && title.textContent !== text) title.textContent = text;
    if (!timer) timer = setTimeout(() => done(), Math.max(0, started + MAX_MS - Date.now()));
  }

  /** Ausblenden – mit vollem Balken, wenn er schon lief; ohne Animation, wenn Bewegung aus ist. */
  function done() {
    const boot = el();
    if (!boot || finished) return;
    finished = true;
    clearTimeout(timer);
    const bar = document.getElementById('boot-progress');
    if (bar) bar.style.transform = 'scaleX(1)';
    if (document.documentElement.classList.contains('no-motion')) {
      boot.remove();
      return;
    }
    boot.classList.add('boot-out');
    const remove = () => boot.remove();
    // Nur das eigene Ausblenden zählt – nicht das Ende der Balken-Animation darin.
    boot.addEventListener('transitionend', (e) => e.target === boot && remove());
    setTimeout(remove, 600);
  }

  root.MeshBoot = Object.freeze({ step, done, get active() { return !finished && !!el(); } });
})(globalThis);
