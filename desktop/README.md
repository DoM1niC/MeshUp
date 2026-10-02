# MeshUp am Computer

Electron-App, mit der man MeshUp am Computer nutzt – wie WhatsApp am Computer, aber ohne
Server. Die Chats bleiben auf dem Handy. Der Computer lauscht im lokalen Netz, das Handy
verbindet sich Ende-zu-Ende-verschlüsselt (Noise) und beantwortet Anfragen: Chatliste,
Nachrichten, Senden, Reaktionen, Fotos und Sprachnachrichten.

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
ausgeben) und `MESHUP_OPEN_CHAT=<id>` (Chat nach dem Verbinden öffnen).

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
  Methoden: `profile`, `chats`, `avatar`, `open`, `close`, `more`, `send`, `react`, `read`,
  `media`. Ereignisse vom Handy: `{t: "event", e: "chats" | "messages" | "profile", …}`.
  Ping alle 30 s, nach 90 s Stille gilt die Verbindung als tot.
- mDNS: `_meshup-desktop._tcp` mit TXT `k` = erste 16 Hex-Zeichen von SHA-256(Schlüssel).

Gespeichert wird nur der eigene Schlüssel (wenn möglich über den Schlüsselbund des Systems
verschlüsselt) und welches Handy gekoppelt ist – keine Chats.
