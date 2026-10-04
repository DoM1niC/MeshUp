/*
 * MeshUp – Landingpage: Hell/Dunkel-Schalter, Menü und Lightbox für die Bildschirmfotos.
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

  // Lightbox für die Bildschirmfotos (figure.device img aus assets/screens, nicht das App-Symbol im Fensterrahmen): Antippen bzw. Enter öffnet das Bild groß in
  // einem <dialog>, mit Vor/Zurück (Pfeiltasten, Wischen), Zähler und Beschriftung. Gezeigt wird die gerade
  // aktive Fassung (currentSrc: hell bzw. dunkel). Das Bild-Markup erzeugt tools/build.mjs – hier wird
  // nichts daran geändert, nur Verhalten angehängt.
  document.addEventListener('DOMContentLoaded', function () {
    var imgs = Array.prototype.slice.call(document.querySelectorAll('figure.device img[src*="assets/screens/"]'));
    if (!imgs.length || typeof HTMLDialogElement !== 'function') return;
    var en = (root.getAttribute('lang') || '').indexOf('en') === 0;
    var t = en
      ? { open: 'Enlarge image', close: 'Close', prev: 'Previous image', next: 'Next image', of: 'of' }
      : { open: 'Bild vergrößern', close: 'Schließen', prev: 'Vorheriges Bild', next: 'Nächstes Bild', of: 'von' };

    function el(tag, cls, attrs) {
      var e = document.createElement(tag);
      if (cls) e.className = cls;
      for (var k in attrs || {}) e.setAttribute(k, attrs[k]);
      return e;
    }
    function icon(d) {
      var svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
      svg.setAttribute('viewBox', '0 0 24 24');
      svg.setAttribute('aria-hidden', 'true');
      svg.setAttribute('class', 'i');
      var p = document.createElementNS('http://www.w3.org/2000/svg', 'path');
      p.setAttribute('d', d);
      svg.appendChild(p);
      return svg;
    }

    var dialog = el('dialog', 'lightbox', { 'aria-label': t.open });
    var stage = el('div', 'lightbox-stage');
    var big = el('img', 'lightbox-img', { alt: '' });
    var caption = el('p', 'lightbox-caption');
    var counter = el('span', 'lightbox-count');
    var closeBtn = el('button', 'lightbox-btn lightbox-close', { type: 'button', 'aria-label': t.close, title: t.close });
    var prevBtn = el('button', 'lightbox-btn lightbox-prev', { type: 'button', 'aria-label': t.prev, title: t.prev });
    var nextBtn = el('button', 'lightbox-btn lightbox-next', { type: 'button', 'aria-label': t.next, title: t.next });
    closeBtn.appendChild(icon('M6 6l12 12M18 6L6 18'));
    prevBtn.appendChild(icon('M15 5l-7 7 7 7'));
    nextBtn.appendChild(icon('M9 5l7 7-7 7'));
    stage.appendChild(big);
    var bar = el('div', 'lightbox-bar');
    bar.appendChild(counter);
    bar.appendChild(caption);
    dialog.appendChild(closeBtn);
    dialog.appendChild(prevBtn);
    dialog.appendChild(stage);
    dialog.appendChild(nextBtn);
    dialog.appendChild(bar);
    document.body.appendChild(dialog);

    var index = 0;
    var opener = null;

    function captionOf(img) {
      // In der Galerie steht eine Bildunterschrift (figcaption) – sonst der Alt-Text.
      var outer = img.closest('li') || img.closest('figure');
      var fc = outer && outer.querySelector('figcaption');
      if (!fc) return img.getAttribute('alt') || '';
      // <figcaption><strong>Titel</strong>Text</figcaption> – der Titel steht als Block darüber.
      var title = fc.querySelector('strong');
      var all = fc.textContent.replace(/\s+/g, ' ').trim();
      if (!title) return all;
      var head = title.textContent.trim();
      var rest = all.slice(all.indexOf(head) + head.length).trim();
      return rest ? head + ' – ' + rest : head;
    }
    function show(i) {
      index = (i + imgs.length) % imgs.length;
      var img = imgs[index];
      big.src = img.currentSrc || img.src;
      big.alt = img.getAttribute('alt') || '';
      big.className = 'lightbox-img' + (img.closest('.device--desktop') ? ' lightbox-img--wide' : '');
      caption.textContent = captionOf(img);
      counter.textContent = index + 1 + ' ' + t.of + ' ' + imgs.length;
      var multi = imgs.length > 1;
      prevBtn.hidden = !multi;
      nextBtn.hidden = !multi;
    }
    function open(i, from) {
      opener = from || null;
      show(i);
      root.classList.add('lightbox-open');
      dialog.showModal();
      closeBtn.focus();
    }
    dialog.addEventListener('close', function () {
      root.classList.remove('lightbox-open');
      if (opener && opener.focus) opener.focus();
    });

    imgs.forEach(function (img, i) {
      img.classList.add('zoomable');
      img.setAttribute('tabindex', '0');
      img.setAttribute('role', 'button');
      img.setAttribute('aria-label', t.open + ': ' + (img.getAttribute('alt') || ''));
      img.addEventListener('click', function () {
        open(i, img);
      });
      img.addEventListener('keydown', function (e) {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          open(i, img);
        }
      });
    });

    closeBtn.addEventListener('click', function () {
      dialog.close();
    });
    prevBtn.addEventListener('click', function () {
      show(index - 1);
    });
    nextBtn.addEventListener('click', function () {
      show(index + 1);
    });
    // Tippen auf den dunklen Rand (nicht aufs Bild, die Knöpfe oder die Leiste) schließt.
    dialog.addEventListener('click', function (e) {
      if (e.target === dialog || e.target === stage) dialog.close();
    });
    dialog.addEventListener('keydown', function (e) {
      if (e.key === 'ArrowLeft') {
        e.preventDefault();
        show(index - 1);
      } else if (e.key === 'ArrowRight') {
        e.preventDefault();
        show(index + 1);
      }
    });
    // Wischen auf dem Handy.
    var startX = null;
    var startY = 0;
    stage.addEventListener('pointerdown', function (e) {
      startX = e.clientX;
      startY = e.clientY;
    });
    stage.addEventListener('pointerup', function (e) {
      if (startX === null) return;
      var dx = e.clientX - startX;
      var dy = e.clientY - startY;
      startX = null;
      if (Math.abs(dx) > 50 && Math.abs(dx) > Math.abs(dy) * 1.5) show(index + (dx < 0 ? 1 : -1));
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
