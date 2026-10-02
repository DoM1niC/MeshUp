# MeshUp am Computer

Electron-App, mit der man MeshUp am Computer nutzt – wie WhatsApp am Computer, aber ohne
Server. Die Chats bleiben auf dem Handy. Der Computer lauscht im lokalen Netz, das Handy
verbindet sich Ende-zu-Ende-verschlüsselt (Noise) und erledigt alles über dieselben Wege wie
in der App.

Was geht:
- Chats lesen und schreiben, antworten (Klick aufs Zitat springt hin), reagieren, **bearbeiten**
  (auch ↑ im leeren Feld), **löschen** für mich/alle, **weiterleiten**, Nachrichteninfo
- **Fotos, Videos und Dateien senden** – auswählen, hineinziehen oder mit **Strg+V aus der
  Zwischenablage einfügen** (Bildschirmfotos, Bilder aus dem Browser, im Dateimanager kopierte
  Dateien). Vorschau mit Bildunterschrift und Qualität wie in der App; mehrere werden ein Album
- **Bild kopieren** und **Speichern unter …**; Dateien öffnen und speichern, Videos mit Spulen
  abspielen (das Handy liefert sie in Stücken), Vollbild zum Durchblättern
- **Sprachnachrichten** aufnehmen (Opus; das Handy packt sie in Ogg um wie aus der App), Wellenform
- **Umfragen** erstellen und abstimmen, Stimmen ansehen
- Kartenausschnitt bei Standorten (vom Handy, wenn dort erlaubt)
- Chatinfo rechts (Kontakt, Gruppe mit Mitgliedern und Admin-Aktionen), Suche im Chat und über
  alle Chats, stummschalten, anheften, Favoriten, selbstlöschende Nachrichten, leeren, löschen,
  blockieren, Gruppe verlassen
- Neuer Chat mit Kontakten, **neue Gruppe**
- **Status:** ansehen und beantworten, eigene Text- und Fotostatus posten, Aufrufe sehen
- Tipp-Anzeige beim Gegenüber, Benachrichtigungen, Zähler am Symbol
- **Symbol im Infobereich** (Windows, Linux): Klick zeigt bzw. verbirgt das Fenster, roter Punkt bei
  ungelesenen Nachrichten (Windows zusätzlich an der Taskleiste). Schließen lässt MeshUp dort weiter
  laufen, „MeshUp beenden“ im Menü des Symbols beendet

Anrufe bleiben auf dem Handy.

## Starten

```bash
cd desktop
npm install
npm start
```

Koppeln: In MeshUp auf dem Handy **Menü ⋮ → Verknüpfte Geräte → Gerät hinzufügen** und den
QR-Code scannen. Handy und Computer müssen sich im selben Netz erreichen (WLAN, VPN,
Tailscale …). Das Handy findet den Computer danach auch bei neuer Adresse wieder (mDNS).

Installationspakete (AppImage/deb, unter Windows NSIS, unter macOS dmg):

```bash
npm run dist
```

## Sprache

Die Oberfläche folgt der Systemsprache: Deutsch, wenn das System auf Deutsch steht, sonst
Englisch (Standard). Die Texte stehen in `src/renderer/i18n.js` (`en` und `de`), die wenigen
Meldungen aus dem Hauptprozess in `src/main/main.js`. Was vom Handy kommt (Chatvorschau,
„zuletzt online“, Systemmeldungen), erscheint in der Sprache des Handys. Andere Sprache zum
Ausprobieren: `npm start -- --lang=de` bzw. `--lang=en-US`.

## Tests und Werkzeuge

```bash
npm test                                   # Noise gegen die cacophony-Testvektoren, Kopplung, RPC
node tools/serve.js --addr 10.0.2.2:47475  # Server ohne Fenster, z. B. für den Android-Emulator
node tools/phone-sim.js '<Kopplungs-Link>' # simuliertes Handy mit Beispielchats
```

Für Tests ohne sichtbares Fenster: `MESHUP_DATA_DIR` (eigener Datenordner),
`MESHUP_SCREENSHOT=datei.png` (Bildschirmfoto, dann beenden), `MESHUP_PORT`,
`MESHUP_EXTRA_ADDR` (zusätzliche Adresse im QR-Code), `MESHUP_PRINT_PAIRING=1` (Link
ausgeben), `MESHUP_OPEN_CHAT=<id>` (Chat nach dem Verbinden öffnen), `MESHUP_HIDDEN=1`
(Fenster nie zeigen, gezeichnet wird offscreen – zum Steuern über `--remote-debugging-port`)
und `MESHUP_NO_TRAY=1` (kein Symbol im Infobereich). Den Kopplungs-Link nimmt das Handy auch
als Deep Link an (`adb shell am start -a android.intent.action.VIEW -d '<Link>'`).

## Protokoll

Gleich wie in der Android-App (`desktop/DesktopLink.kt`, `DesktopBridge.kt`):

- QR-Code: `meshup://link?k=<Schlüssel>&s=<Geheimnis>&a=<host:port,…>&n=<Name>&v=1`
  (Base64url). Das Geheimnis gilt zehn Minuten und koppelt genau ein Handy.
- Das Handy verbindet sich per TCP (Standardport 47475) und sendet `MSHD` 0x01.
  Danach folgt Noise_XX_25519_ChaChaPoly_SHA256 mit dem Prolog `MeshUp-desktop/1`; jede
  Noise-Nachricht ist `u16-Länge | Bytes`. Nachricht 2 trägt `{name, app, version}`,
  Nachricht 3 `{name, secret|null, version}`. Ohne gültiges Geheimnis wird nur das schon
  gekoppelte Handy angenommen.
- Danach JSON in verschlüsselten Stücken (`u16-Länge | Chiffretext`, Klartext
  `Flag | ≤ 60000 Byte`, Bit 0 = letztes Stück, höchstens 16 MiB je Nachricht).
- Anfragen `{id, t, …}` → Antwort `{id, ok, …}` oder `{id, ok: false, error}`.
  Methoden (Handy: `desktop/DesktopApi.kt`):
  - Lesen: `profile`, `chats`, `avatar`, `open`, `close`, `more`, `around`, `media` (Bild,
    Sprachnachricht, Link-, Vorschau- und Kartenbild), `search`, `chatInfo`, `contacts`, `info`,
    `votes`, `reactors`, `fileInfo`, `fileChunk`
  - Schreiben: `send`, `react`, `read`, `typing`, `edit`, `delete`, `forward`, `retry`, `poll`,
    `vote`, `chatSet` (anheften, stumm, Favorit, Selbstlöschen), `clearChat`, `deleteChat`,
    `block`, `startChat`, `createGroup`, `group` (umbenennen, hinzufügen, entfernen, Admin,
    verlassen), `download` (Datei aufs Handy laden)
  - Dateien vom Computer: `upload` in Stücken (je ≤ 4 MiB, `{upload, name, offset, data}`), dann
    `sendMedia` (Fotos/Videos als Album in der gewählten Qualität, Dateien einzeln; läuft auf dem
    Handy weiter, Fortschritt als Ereignis), `sendVoice` (Opus in WebM → Ogg)
  - Status: `stories`, `storyMedia`, `storySeen`, `storyReply`, `storyPost`, `storyDelete`,
    `storyViews`
  - Ereignisse vom Handy: `{t: "event", e: "chats" | "messages" | "profile" | "stories" |
    "progress", …}`
  Ping alle 30 s, nach 90 s Stille gilt die Verbindung als tot.
- mDNS: `_meshup-desktop._tcp` mit TXT `k` = erste 16 Hex-Zeichen von SHA-256(Schlüssel).

Gespeichert wird nur der eigene Schlüssel (wenn möglich über den Schlüsselbund des Systems
verschlüsselt) und welches Handy gekoppelt ist – keine Chats.
