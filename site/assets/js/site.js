/*
 * MeshUp – Landingpage: Hell/Dunkel-Schalter und Menü.
 * Ohne Schalter folgt die Seite prefers-color-scheme. Wer umschaltet, dessen Wahl merkt sich der
 * Browser lokal (localStorage "meshup-theme") – nur, solange sie vom System abweicht. Es wird nichts
 * übertragen. Die Bildschirmfotos in <picture> folgen über das media-Attribut der dunklen <source>.
 * Wird mit defer geladen; das gespeicherte Design setzt schon vor dem ersten Zeichnen das kleine
 * Inline-Skript <script id="theme-init"> (Text und CSP-Hash in server.js).
 */
(function () {
  'use strict';

  var KEY = 'meshup-theme';
  var root = document.documentElement;
  var mq = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null;

  function systemTheme() {
    return mq && mq.matches ? 'dark' : 'light';
  }

  function storedTheme() {
    try {
      var v = window.localStorage.getItem(KEY);
      return v === 'dark' || v === 'light' ? v : null;
    } catch (e) {
      return null;
    }
  }

  function store(theme) {
    try {
      if (theme) window.localStorage.setItem(KEY, theme);
      else window.localStorage.removeItem(KEY);
    } catch (e) {
      /* Speicher gesperrt (privates Fenster) – dann gilt die Wahl nur für diese Seite. */
    }
  }

  /** theme: 'dark', 'light' oder null (System). */
  function apply(theme) {
    if (theme) root.setAttribute('data-theme', theme);
    else root.removeAttribute('data-theme');

    var media = theme === 'dark' ? 'all' : theme === 'light' ? 'not all' : '(prefers-color-scheme: dark)';
    var sources = document.querySelectorAll('source[data-scheme="dark"]');
    for (var i = 0; i < sources.length; i++) {
      if (sources[i].getAttribute('media') !== media) sources[i].setAttribute('media', media);
    }
    updateButton();
  }

  function effectiveTheme() {
    return root.getAttribute('data-theme') || systemTheme();
  }

  function updateButton() {
    var btn = document.getElementById('theme-toggle');
    if (!btn) return;
    var dark = effectiveTheme() === 'dark';
    // Beschriftung nennt, was ein Klick bewirkt.
    var label = dark ? btn.getAttribute('data-label-light') : btn.getAttribute('data-label-dark');
    if (label) {
      btn.setAttribute('aria-label', label);
      btn.setAttribute('title', label);
    }
  }

  document.addEventListener('DOMContentLoaded', function () {
    apply(storedTheme());
    var btn = document.getElementById('theme-toggle');
    if (!btn) return;
    btn.hidden = false;
    btn.addEventListener('click', function () {
      var next = effectiveTheme() === 'dark' ? 'light' : 'dark';
      if (next === systemTheme()) {
        store(null);
        apply(null);
      } else {
        store(next);
        apply(next);
      }
    });
  });

  // Menü (schmale Bildschirme, <details class="menu">): schließt beim Tippen daneben, nach der Wahl eines
  // Eintrags und mit Escape – sonst bliebe es offen, bis man das Menü-Symbol erneut trifft.
  document.addEventListener('DOMContentLoaded', function () {
    var menu = document.querySelector('details.menu');
    if (!menu) return;
    function close() {
      if (menu.open) menu.open = false;
    }
    document.addEventListener('pointerdown', function (e) {
      if (menu.open && !menu.contains(e.target)) close();
    });
    menu.addEventListener('click', function (e) {
      if (e.target.closest && e.target.closest('.menu-panel a')) close();
    });
    document.addEventListener('keydown', function (e) {
      if (e.key !== 'Escape' || !menu.open) return;
      close();
      var summary = menu.querySelector('summary');
      if (summary) summary.focus();
    });
  });

  if (mq) {
    var onChange = function () {
      // Weicht die gespeicherte Wahl nicht mehr vom System ab, gilt wieder das System.
      if (storedTheme() === systemTheme()) {
        store(null);
        apply(null);
      } else {
        updateButton();
      }
    };
    if (mq.addEventListener) mq.addEventListener('change', onChange);
    else if (mq.addListener) mq.addListener(onChange);
  }
})();
