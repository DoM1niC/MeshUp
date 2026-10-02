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
- **Anrufe:** Sprach- und Videoanrufe annehmen, ablehnen und selbst anrufen (Knöpfe im
  Chatkopf), Gruppenanrufe (nur Ton) starten und laufenden **beitreten**, stumm, Kamera an/aus,
  **Gerät wechseln** – mitten im Anruf aufs Handy geben oder hierher holen (siehe Anrufe)
- Tipp-Anzeige beim Gegenüber, Benachrichtigungen, Zähler am Symbol
- **Symbol im Infobereich** (Windows, Linux): Klick zeigt bzw. verbirgt das Fenster, roter Punkt bei
  ungelesenen Nachrichten (Windows zusätzlich an der Taskleiste). Schließen lässt MeshUp dort weiter
  laufen, „MeshUp beenden“ im Menü des Symbols beendet
- **Aktualisiert sich selbst** als AppImage und unter Windows (siehe Automatische Updates)

## Download (Nightly)

Nach jedem Push auf `main` gebaut, zusammen mit der APK im Release
[`nightly`](https://git.3dns.eu/dom1nic/meshup/releases/tag/nightly):

- **Linux:** [meshup-desktop-nightly-x86_64.AppImage](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-x86_64.AppImage)
  – ausführbar machen (`chmod +x meshup-desktop-nightly-x86_64.AppImage`) und starten
- **Windows:** [meshup-desktop-nightly-setup.exe](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-setup.exe)
  – nicht signiert, daher fragt SmartScreen beim ersten Mal nach („Weitere Informationen“ →
  „Trotzdem ausführen“)

Beide aktualisieren sich danach selbst (siehe unten). Für macOS gibt es kein fertiges Paket:
eine dmg lässt sich nur auf einem Mac bauen und signieren.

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
npx electron-builder --win nsis   # Windows-Installer unter Linux: braucht Wine samt wine32
```

## Automatische Updates

Die AppImage und die Windows-Installation aktualisieren sich selbst (`src/main/updater.js`,
electron-updater). Kurz nach dem Start und danach alle vier Stunden – nach einem Fehler schon
nach einer halben Stunde, nach dem Aufwachen sofort – liest MeshUp `latest-linux.yml` bzw.
`latest.yml` aus dem Release `nightly`. Ist dort eine höhere Version, lädt sie im Hintergrund
(die AppImage holt nur die geänderten Blöcke) und oben in der Chatliste bzw. über der
Kopplungskarte steht „Update bereit“. **Neu starten** installiert sofort, sonst geschieht es
beim nächsten Beenden („MeshUp beenden“ am Symbol im Infobereich – Schließen des Fensters
genügt dann nicht). Im Menü ⋮ stehen die Version und **Nach Updates suchen**
(`src/renderer/update.js`).

- Die Version ist `0.1.<Zahl der Commits auf main>` und steigt mit jedem Push; Major und Minor
  kommen aus `package.json`.
- Die Dateinamen tragen keine Version, die AppImage wird an Ort und Stelle ersetzt. Unter
  Windows installiert der Installer still über die vorhandene Installation.
- Nicht aktualisiert werden `npm start`, entpackte Builds und das deb-Paket (das gibt es nur
  über `npm run dist`).
- `MESHUP_NO_UPDATE=1` schaltet die Prüfung ab, `MESHUP_UPDATE_URL=<Adresse>` fragt einen
  anderen Server statt des Nightly-Releases.

Ausprobieren ohne Release: zwei Builds mit verschiedener Version und ein lokaler Server.

```bash
npx electron-builder --linux AppImage --publish never -c.extraMetadata.version=0.1.900 -c.directories.output=dist/alt
npx electron-builder --linux AppImage --publish never -c.extraMetadata.version=0.1.901 -c.directories.output=dist/neu
python3 -m http.server -d dist/neu 8080 &
MESHUP_UPDATE_URL=http://127.0.0.1:8080/ MESHUP_DATA_DIR=/tmp/meshup-test ./dist/alt/MeshUp-0.1.900.AppImage
```

Der Job `nightly-desktop` in [`.gitea/workflows/nightly.yml`](../.gitea/workflows/nightly.yml)
baut nach der APK (`npm ci`, `npm test`, Wine aus den Ubuntu-Paketen für den Windows-Installer)
und hängt AppImage, Installer, `latest*.yml` und die Blockmap an das Release; weitere Secrets
braucht er nicht.

## Anrufe

Der Anruf läuft im CallManager des Handys (Signalisierung, Verbindung zur Gegenseite,
Verschlüsselung); der Computer ist nur Mikrofon, Lautsprecher, Kamera und Bildschirm. Es klingelt
auf Handy und Computer – wo angenommen wird, laufen Ton und Bild, und das lässt sich mitten im
Anruf wechseln. Läuft der Anruf auf dem Handy, zeigt oben eine schmale Leiste „Anruf läuft auf
dem Handy · Hierher holen · Auflegen“; die Anrufansicht lässt sich ebenso zur Leiste
verkleinern (Esc). Anruf-Knöpfe gibt es nur, wenn die App auf dem Handy Anrufe über den Computer
kann (`calls` im Hello).

- **Ton** (`src/renderer/callaudio.js`, `callworklet.js`): AudioContext mit 16 kHz, Mikrofon mit
  Echo- und Rauschunterdrückung und automatischer Lautstärke. Ein AudioWorklet kodiert
  20-ms-Blöcke als IMA-ADPCM wie die App; vom Handy kommt der Ton je Teilnehmer in einen eigenen
  Jitterpuffer (wie `CallAudio.kt`/`JitterControl.kt`: 60 ms Vorlauf, bis 320 ms, Verdecken,
  Abbau von Überschuss in Sprechpausen) und wird gemischt; die Pegel zeigen, wer gerade spricht.
  Klingeln, Freizeichen (425 Hz wie in der App) und das Piepen beim Wiederverbinden werden mit
  WebAudio erzeugt.
- **Bild** (`src/renderer/callvideo.js`, nur 1:1): Kamera → WebCodecs-H.264 (Constrained
  Baseline, Annex B, Echtzeit) in der Größe des Profils (auf Vielfache von 16), SPS/PPS als
  `config` getrennt wie MediaCodec in der App, Fragmente nach `VideoPackets.kt`. Empfangene
  Fragmente setzt der VideoReassembler zusammen, der VideoDecoder dekodiert, gezeichnet wird mit
  der Drehung des Senders; eigene Vorschau gespiegelt in der Ecke. Bitrate wie `CallVideo.kt`:
  bei Stau (`callSlow`) oder verworfenem Bild auf 70 % (mindestens ein Viertel), danach langsam
  wieder hoch; Schlüsselbild auf Anforderung höchstens einmal pro Sekunde, sonst alle 2 s.
- **Hauptprozess** (`src/main/call.js`): Ton und Bild gehen als einfache Nachrichten statt RPC
  zwischen Verbindung und Oberfläche (je Teilnehmer 50 Tonpakete pro Sekunde). Während eines
  Anrufs drosselt Chromium die Oberfläche nicht und das System schläft nicht ein; ein eingehender
  Anruf zeigt das versteckte Fenster ohne Fokus zu stehlen, lässt es blinken und meldet sich
  als Systembenachrichtigung. Mikrofon und Kamera sind nur für die eigene Oberfläche freigegeben.

Die Formate müssen genau zu Android passen: `src/renderer/callcodec.js` enthält ADPCM,
Jitterpuffer, Videofragmente, Reassembler, Stau-Erkennung und Bitratenregelung;
`test/call-codec.test.js` prüft sie gegen Vektoren, die `tools/call-vectors.js` aus den
Kotlin-Quellen der App erzeugt (`test/call_vectors.json`).

## Sprache

Die Oberfläche folgt der Systemsprache: Deutsch, wenn das System auf Deutsch steht, sonst
Englisch (Standard). Die Texte stehen in `src/renderer/i18n.js` (`en` und `de`), die wenigen
Meldungen aus dem Hauptprozess in `src/main/main.js`. Was vom Handy kommt (Chatvorschau,
„zuletzt online“, Systemmeldungen), erscheint in der Sprache des Handys. Andere Sprache zum
Ausprobieren: `npm start -- --lang=de` bzw. `--lang=en-US`.

## Tests und Werkzeuge

```bash
npm test                                   # Noise, Kopplung, RPC, Updater, Anruf-Formate gegen die App
node tools/serve.js --addr 10.0.2.2:47475  # Server ohne Fenster, z. B. für den Android-Emulator
node tools/phone-sim.js '<Kopplungs-Link>' # simuliertes Handy mit Beispielchats
node tools/phone-sim.js '<Link>' --incoming --video  # … das nach 3 s per Video anruft (Echo)
node tools/call-e2e.js --shots /tmp/shots  # Anrufe Ende zu Ende: unsichtbares MeshUp + simuliertes Handy
node tools/call-vectors.js                 # test/call_vectors.json aus den Kotlin-Quellen neu erzeugen
```

`tools/call-e2e.js` startet MeshUp unsichtbar mit Kamera- und Mikrofon-Attrappe (Ports 47495 und
9353, änderbar mit `--port`/`--debug-port`), koppelt ein simuliertes Handy mit `calls: 1` und
spielt dessen CallManager: Anrufzustände, Ton als Sinus, Bild als H.264 aus ffmpeg. Geprüft wird
an der Leitung und über das DevTools-Protokoll – was der Computer sendet (dekodierbarer Ton mit
Pegel, Schlüsselbilder mit SPS/PPS), was er abspielt und zeichnet und ob er der Bedienung folgt.
`tools/call-vectors.js` braucht ein JDK und den Kotlin-Compiler aus dem Gradle-Cache.

Für Tests ohne sichtbares Fenster: `MESHUP_DATA_DIR` (eigener Datenordner),
`MESHUP_SCREENSHOT=datei.png` (Bildschirmfoto, dann beenden), `MESHUP_PORT`,
`MESHUP_EXTRA_ADDR` (zusätzliche Adresse im QR-Code), `MESHUP_PRINT_PAIRING=1` (Link
ausgeben), `MESHUP_OPEN_CHAT=<id>` (Chat nach dem Verbinden öffnen), `MESHUP_HIDDEN=1`
(Fenster nie zeigen, gezeichnet wird offscreen – zum Steuern über `--remote-debugging-port`),
`MESHUP_NO_TRAY=1` (kein Symbol im Infobereich) sowie `MESHUP_NO_UPDATE=1` und
`MESHUP_UPDATE_URL` (siehe Automatische Updates). Den Kopplungs-Link nimmt das Handy auch
als Deep Link an (`adb shell am start -a android.intent.action.VIEW -d '<Link>'`).

## Protokoll

Gleich wie in der Android-App (`desktop/DesktopLink.kt`, `DesktopBridge.kt`):

- QR-Code: `meshup://link?k=<Schlüssel>&s=<Geheimnis>&a=<host:port,…>&n=<Name>&v=1`
  (Base64url). Das Geheimnis gilt zehn Minuten und koppelt genau ein Handy.
- Das Handy verbindet sich per TCP (Standardport 47475) und sendet `MSHD` 0x01.
  Danach folgt Noise_XX_25519_ChaChaPoly_SHA256 mit dem Prolog `MeshUp-desktop/1`; jede
  Noise-Nachricht ist `u16-Länge | Bytes`. Nachricht 2 trägt `{name, app, version}`,
  Nachricht 3 `{name, secret|null, version, calls}` (`calls` = 1: Anrufe über den Computer).
  Ohne gültiges Geheimnis wird nur das schon gekoppelte Handy angenommen.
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
  - Anrufe (nur mit `calls` ≥ 1 im Hello): `callStart {chat, video}`, `callAccept {camera}`,
    `callDecline`, `callHangUp`, `callJoin {chat}`, `callTake`, `callTransfer`,
    `callMute {muted}`, `callCamera {on}`, `callSignal {type}` (8 = Schlüsselbild, 9 = Bitrate
    senken). Ton und Bild ohne `id`: `{t: "ca", d}` (u16 seq | ADPCM-Block) und `{t: "cv", f: […]}`
    (alle Fragmente eines Bildes)
  - Ereignisse vom Handy: `{t: "event", e: "chats" | "messages" | "profile" | "stories" |
    "progress", …}`; für Anrufe `call` (Stand oder `null`), `ca`/`cv` (Ton bzw. ein
    Videofragment von Teilnehmer `k`), `callKeyframe`, `callSlow`, `callVideoDrop`
  Ping alle 30 s, nach 90 s Stille gilt die Verbindung als tot.
- mDNS: `_meshup-desktop._tcp` mit TXT `k` = erste 16 Hex-Zeichen von SHA-256(Schlüssel).

Gespeichert wird nur der eigene Schlüssel (wenn möglich über den Schlüsselbund des Systems
verschlüsselt) und welches Handy gekoppelt ist – keine Chats.
