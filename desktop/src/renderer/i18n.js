'use strict';

/*
 * Texte der Oberfläche auf Englisch (Standard und Rückfall) und Deutsch. Die Sprache folgt dem
 * System: Deutsch, wenn navigator.language mit „de“ beginnt, sonst Englisch.
 *
 *   t('waiting_for', { phone: 'Pixel 9' })     → "Waiting for Pixel 9 …"
 *   t('code_expires', { count: 3 })            → Einzahl/Mehrzahl (one/other) nach Intl.PluralRules
 *   parts('pair_step_open', { app: element })  → ['Open ', element, ' on your phone'] für Hervorhebungen
 *
 * locale ist die Systemsprache für Datums- und Zahlenformate (z. B. en-GB), wenn sie zur
 * gewählten Sprache passt, sonst die Sprache selbst.
 */
(() => {
  const en = {
    // Kopplung
    pair_title: 'Use MeshUp on your computer',
    pair_step_open: 'Open {app} on your phone',
    pair_step_menu: 'Tap {menu} and then {linked}',
    pair_step_scan: 'Tap {add} and scan this code',
    menu: 'Menu',
    linked_devices: 'Linked devices',
    link_device: 'Link a device',
    pair_note:
      'Your phone and computer connect directly with end-to-end encryption, without any server. ' +
      'Both need to be on the same network (Wi-Fi or VPN). Your chats stay on your phone.',
    qr_alt: 'QR code for linking',
    code_expires: { one: 'This code expires in about {count} minute.', other: 'This code expires in about {count} minutes.' },
    new_code: 'Get a new code',
    addresses_title: 'Addresses your phone can use to reach this computer',
    no_network: 'No network connection',

    // Seitenleiste und Menü
    chats: 'Chats',
    waiting_for: 'Waiting for {phone} …',
    your_phone: 'your phone',
    offline_hint: 'Open MeshUp on your phone. Your phone and computer need to be on the same network.',
    search: 'Search',
    filter_all: 'All',
    filter_unread: 'Unread',
    filter_favorites: 'Favorites',
    filter_groups: 'Groups',
    phone: 'Phone',
    connected: 'connected',
    not_connected: 'not connected',
    this_computer: 'This computer: {name}',
    search_chats: 'Search chats',
    unlink: 'Unlink phone',
    unlink_title: 'Unlink phone?',
    unlink_text: 'This computer will lose access to your chats. To link it again, scan the QR code with your phone.',
    unlink_confirm: 'Unlink',
    cancel: 'Cancel',

    // Chatliste
    no_chats_found: 'No chats found',
    no_chats_yet: 'No chats yet',
    chats_when_connected: 'Your chats will appear once your phone is connected',
    typing: 'typing…',
    online: 'online',
    today: 'Today',
    yesterday: 'Yesterday',

    // Startbild ohne offenen Chat
    welcome_title: 'MeshUp on your computer',
    welcome_text: 'Send and receive messages without picking up your phone. It just needs to stay switched on and connected to the same network.',
    welcome_lock: 'End-to-end encrypted, no server',

    // Unterhaltung
    group: 'Group',
    scroll_down: 'Scroll to bottom',
    loading_older: 'Loading older messages…',
    edited: 'Edited',
    forwarded: 'Forwarded',
    deleted: 'This message was deleted',
    deleted_mine: 'You deleted this message',
    photo: 'Photo',
    photo_unavailable: 'Photo not available',
    play: 'Play',
    voice_message: 'Voice message ({duration})',
    voice_failed: 'Couldn’t play voice message: {error}',
    voice_call: 'Voice call',
    file: 'File',
    open_on_phone: 'open on your phone',
    location: 'Location',
    live_location_until: 'Live location until {time}',
    open_in_osm: 'Open in OpenStreetMap',
    reactions: 'Reactions',
    react: 'React',
    remove_reaction: 'Remove reaction',
    reply: 'Reply',

    // Eingabe
    message_placeholder: 'Message',
    composer_waiting: 'Waiting for your phone …',
    emoji: 'Emoji',
    you: 'You',
    cancel_reply: 'Cancel reply',
    send: 'Send',
    send_failed: 'Couldn’t send message: {error}',
    new_message: 'New message',
    load_failed: 'Couldn’t load chats: {error}',
  };

  const de = {
    // Kopplung
    pair_title: 'MeshUp am Computer nutzen',
    pair_step_open: 'Öffne {app} auf deinem Handy.',
    pair_step_menu: 'Tippe auf {menu} und dann auf {linked}.',
    pair_step_scan: 'Tippe auf {add} und scanne diesen Code.',
    menu: 'Menü',
    linked_devices: 'Verknüpfte Geräte',
    link_device: 'Gerät hinzufügen',
    pair_note:
      'Handy und Computer sprechen direkt und Ende-zu-Ende-verschlüsselt miteinander – ohne Server. ' +
      'Beide müssen im selben Netz sein (WLAN oder VPN). Deine Chats bleiben auf dem Handy.',
    qr_alt: 'QR-Code zum Koppeln',
    code_expires: { one: 'Der Code gilt noch etwa {count} Minute.', other: 'Der Code gilt noch etwa {count} Minuten.' },
    new_code: 'Neuen Code erzeugen',
    addresses_title: 'Adressen, unter denen das Handy diesen Computer erreicht',
    no_network: 'Keine Netzwerkverbindung',

    // Seitenleiste und Menü
    chats: 'Chats',
    waiting_for: 'Warte auf {phone} …',
    your_phone: 'dein Handy',
    offline_hint: 'Öffne MeshUp auf dem Handy. Handy und Computer müssen im selben Netz sein.',
    search: 'Suchen',
    filter_all: 'Alle',
    filter_unread: 'Ungelesen',
    filter_favorites: 'Favoriten',
    filter_groups: 'Gruppen',
    phone: 'Handy',
    connected: 'verbunden',
    not_connected: 'nicht verbunden',
    this_computer: 'Dieser Computer: {name}',
    search_chats: 'Chats durchsuchen',
    unlink: 'Handy abmelden',
    unlink_title: 'Handy abmelden?',
    unlink_text: 'Dieser Computer verliert den Zugriff auf deine Chats. Zum erneuten Verknüpfen scannst du den QR-Code wieder mit dem Handy.',
    unlink_confirm: 'Abmelden',
    cancel: 'Abbrechen',

    // Chatliste
    no_chats_found: 'Keine Chats gefunden',
    no_chats_yet: 'Noch keine Chats',
    chats_when_connected: 'Chats erscheinen, sobald das Handy verbunden ist',
    typing: 'schreibt …',
    online: 'online',
    today: 'Heute',
    yesterday: 'Gestern',

    // Startbild ohne offenen Chat
    welcome_title: 'MeshUp am Computer',
    welcome_text: 'Sende und empfange Nachrichten, ohne dein Handy in die Hand zu nehmen. Es muss dafür eingeschaltet und im selben Netz sein.',
    welcome_lock: 'Ende-zu-Ende-verschlüsselt, ohne Server',

    // Unterhaltung
    group: 'Gruppe',
    scroll_down: 'Nach unten',
    loading_older: 'Ältere Nachrichten werden geladen …',
    edited: 'Bearbeitet',
    forwarded: 'Weitergeleitet',
    deleted: 'Diese Nachricht wurde gelöscht',
    deleted_mine: 'Du hast diese Nachricht gelöscht',
    photo: 'Foto',
    photo_unavailable: 'Foto nicht verfügbar',
    play: 'Abspielen',
    voice_message: 'Sprachnachricht ({duration})',
    voice_failed: 'Sprachnachricht nicht abspielbar: {error}',
    voice_call: 'Sprachanruf',
    file: 'Datei',
    open_on_phone: 'auf dem Handy öffnen',
    location: 'Standort',
    live_location_until: 'Live-Standort bis {time}',
    open_in_osm: 'In OpenStreetMap öffnen',
    reactions: 'Reaktionen',
    react: 'Reagieren',
    remove_reaction: 'Reaktion entfernen',
    reply: 'Antworten',

    // Eingabe
    message_placeholder: 'Nachricht schreiben',
    composer_waiting: 'Warte auf das Handy …',
    emoji: 'Emoji',
    you: 'Du',
    cancel_reply: 'Antwort verwerfen',
    send: 'Senden',
    send_failed: 'Nicht gesendet: {error}',
    new_message: 'Neue Nachricht',
    load_failed: 'Laden fehlgeschlagen: {error}',
  };

  const system = String(navigator.language || 'en');
  const lang = /^de(-|$)/i.test(system) ? 'de' : 'en';
  const texts = lang === 'de' ? de : en;
  let locale = lang;
  try {
    if (system.toLowerCase().startsWith(lang)) locale = Intl.getCanonicalLocales(system)[0];
  } catch {
    // keine gültige Sprachangabe – dann eben nur die Sprache
  }
  const plural = new Intl.PluralRules(lang);
  const own = (dict, key) => (Object.hasOwn(dict, key) ? dict[key] : undefined);

  /** Rohtext zu key; bei Einträgen mit one/other entscheidet params.count. Fehlt er, Englisch. */
  function pick(key, params) {
    const text = own(texts, key) ?? own(en, key) ?? key;
    if (typeof text === 'string') return text;
    return text[plural.select(Number(params.count) || 0)] ?? text.other;
  }

  /** Übersetzter Text; {name} wird durch params.name ersetzt. */
  function t(key, params = {}) {
    return pick(key, params).replace(/\{(\w+)\}/g, (m, name) => (Object.hasOwn(params, name) ? String(params[name]) : m));
  }

  /** Wie t, aber als Liste – Platzhalter werden nicht zu Text, z. B. für fett gesetzte Elemente. */
  function parts(key, params = {}) {
    return pick(key, params)
      .split(/(\{\w+\})/)
      .filter(Boolean)
      .map((part) => {
        const name = /^\{(\w+)\}$/.exec(part)?.[1];
        return name && Object.hasOwn(params, name) ? params[name] : part;
      });
  }

  document.documentElement.lang = lang;
  window.MeshI18n = Object.freeze({ lang, locale, t, parts });
})();
