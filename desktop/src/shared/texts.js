'use strict';

/**
 * Meldungen, die nicht aus der Oberfläche selbst kommen – Fehler der Verbindung zum Handy (Codes wie in
 * shared/link.js), Benachrichtigungen zu Anrufen und Notrufen, Infobereich. Geteilt zwischen dem Hauptprozess
 * am Computer (main.js) und MeshUp im Browser (src/web). Sprache wie in der Oberfläche (i18n.js): Deutsch bei
 * deutschem System, sonst Englisch.
 */
const TEXTS = Object.freeze({
  en: {
    NOT_CONNECTED: 'Phone not connected',
    NO_RESPONSE: 'Your phone isn’t responding',
    DISCONNECTED: 'Connection to your phone was lost',
    TOO_LARGE: 'Message too large',
    PHONE_ERROR: 'Something went wrong on your phone',
    FILE_INCOMPLETE: 'The file is still being downloaded to your phone — try again in a moment',
    FILE_GONE: 'File no longer available',
    FILE_UNSAFE: 'MeshUp doesn’t open programs and scripts directly – save the file instead',
    MEDIA: 'Photos and videos',
    TRAY_OPEN: 'Open MeshUp',
    TRAY_QUIT: 'Quit MeshUp',
    TRAY_UNREAD: { one: '{count} unread message', other: '{count} unread messages' },
    TRAY_HINT_TITLE: 'MeshUp keeps running',
    TRAY_HINT_BODY: 'You’ll still get new messages. Open MeshUp again from the icon in the notification area.',
    TRAY_HINT_BODY_MAC: 'You’ll still get new messages. Open MeshUp again from the icon in the menu bar or the Dock.',
    CALL_VOICE: 'Incoming voice call',
    CALL_VIDEO: 'Incoming video call',
    CALL_GROUP: 'Incoming group call',
    CALL_GROUP_FROM: 'Group call from {name}',
    CALL_GROUP_VIDEO: 'Incoming group video call',
    CALL_GROUP_VIDEO_FROM: 'Group video call from {name}',
    SOS_TITLE: '🆘 Emergency alert from {name}',
    SOS_BODY: 'Needs help',
    OUTDATED: 'MeshUp on your phone is too old for this – please update it',
    SILENT: 'Your phone stopped responding',
  },
  de: {
    NOT_CONNECTED: 'Handy nicht verbunden',
    NO_RESPONSE: 'Das Handy antwortet nicht',
    DISCONNECTED: 'Verbindung zum Handy getrennt',
    TOO_LARGE: 'Nachricht zu groß',
    PHONE_ERROR: 'Fehler auf dem Handy',
    FILE_INCOMPLETE: 'Die Datei wird gerade aufs Handy geladen – gleich noch einmal versuchen',
    FILE_GONE: 'Datei nicht mehr verfügbar',
    FILE_UNSAFE: 'Programme und Skripte öffnet MeshUp nicht direkt – die Datei stattdessen speichern',
    MEDIA: 'Fotos und Videos',
    TRAY_OPEN: 'MeshUp öffnen',
    TRAY_QUIT: 'MeshUp beenden',
    TRAY_UNREAD: { one: '{count} ungelesene Nachricht', other: '{count} ungelesene Nachrichten' },
    TRAY_HINT_TITLE: 'MeshUp läuft weiter',
    TRAY_HINT_BODY: 'Neue Nachrichten kommen weiter an. Öffnen lässt sich MeshUp wieder über das Symbol im Infobereich.',
    TRAY_HINT_BODY_MAC: 'Neue Nachrichten kommen weiter an. Öffnen lässt sich MeshUp wieder über das Symbol in der Menüleiste oder im Dock.',
    CALL_VOICE: 'Eingehender Sprachanruf',
    CALL_VIDEO: 'Eingehender Videoanruf',
    CALL_GROUP: 'Eingehender Gruppenanruf',
    CALL_GROUP_FROM: 'Gruppenanruf von {name}',
    CALL_GROUP_VIDEO: 'Eingehender Gruppen-Videoanruf',
    CALL_GROUP_VIDEO_FROM: 'Gruppen-Videoanruf von {name}',
    SOS_TITLE: '🆘 Notruf von {name}',
    SOS_BODY: 'Braucht Hilfe',
    OUTDATED: 'Dafür ist MeshUp auf dem Handy zu alt – bitte aktualisieren',
    SILENT: 'Das Handy antwortet nicht mehr',
  },
});

module.exports = { TEXTS };
