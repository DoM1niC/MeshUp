# MeshUp im Browser – `https://meshup.3xd.eu/web/`

🇩🇪 Deutsch · [🇬🇧 English](README.en.md)

Gebaute Dateien von MeshUp im Browser (Quelltext: `desktop/src/web`, `desktop/src/shared`,
`desktop/src/renderer`; Beschreibung in [desktop/README.md](../../desktop/README.md#meshup-im-browser)).
Neu bauen mit `cd desktop && npm ci && npm run build:web` – das ersetzt alles in diesem Ordner außer dieser
Datei. Nichts hier verändern; die Dateien sind gebaut, nicht von Hand geschrieben.

| Datei | Inhalt |
|---|---|
| `index.html` | Gerüst, lädt nur `app.css` und `app.js` (keine Inline-Skripte) |
| `app.js` | `src/web` mit esbuild gebündelt (Verbindung, Noise, QR-Code), dahinter die Oberfläche aus `src/renderer` – lesbar, nicht verkleinert |
| `app.css` | `style.css` der Oberfläche + `web.css` |
| `callcodec.js`, `callworklet.js` | AudioWorklet der Anrufe (lädt der Browser einzeln nach) |
| `emojidata.js`, `callmedia.js`, `mapview.js`, `qrcode.js` | nachgeladene Teile (Emoji-Daten, Anrufe, Karte, QR-Code) |
| `stickerview.js`, `stickertexts.js`, `stickerpanel.js`, `stickermask.js`, `stickereditor.js`, `stickers.css` | Sticker: Bild im Verlauf, Texte, Auswahl, Ansicht, Editor (nachgeladen) |
| `vendor/ort/…` | ONNX Runtime Web (MIT): `ort.wasm.min.js`, `ort-wasm-simd-threaded.mjs`, `ort-wasm-simd-threaded.wasm` (14 MB, `.br` knapp 3 MB) – Freistellen der Sticker, erst beim ersten Gebrauch |
| `vendor/lottie_light.min.js` | lottie-web (MIT, ohne Ausdrücke) – Lottie-Sticker |
| `models/*.onnx`, `models/NOTICE.txt` | Modelle zum Freistellen (U²-Netp 2,2 MB, MagicTouch 5,9 MB; Apache-2.0), erst beim ersten Gebrauch |
| `sw.js` | Service Worker nur fürs App-Gerüst (Cache-Name mit Prüfsumme, erst Netz, dann Cache) |
| `manifest.webmanifest`, `icon*.png`, `icon.svg` | installierbar als App (PWA) |
| `*.br`, `*.gz` | vorkomprimierte Fassungen der Text-Dateien (`site/tools/precompress.cjs`), nicht eingecheckt – `npm run build:web` bzw. `deploy/install.sh` legt sie an |

## Ausliefern

Der Node-Server der Landingpage (`site/server.js`) liefert den Ordner unter `/web/` aus (`/web/` →
`index.html`) und setzt dafür schon eine eigene Regel (`PATH_RULES`, Präfix `/web/`). Die Seite braucht genau
diese CSP – strenger geht nicht, lockern darf man sie nicht:

```
Content-Security-Policy: default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; img-src 'self' blob: data:; font-src 'self'; manifest-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; connect-src 'self' wss://mesh-node1.3xd.eu; worker-src 'self' blob:; media-src 'self' blob:; upgrade-insecure-requests
Permissions-Policy: camera=(self), microphone=(self), display-capture=(self), geolocation=(), payment=(), usb=(), browsing-topics=()
X-Content-Type-Options: nosniff
Referrer-Policy: no-referrer
Cross-Origin-Opener-Policy: same-origin
Cache-Control: no-cache
```

(Ein anderer Server muss dieselben Kopfzeilen für alle Antworten unter `/web/` setzen.)

- `connect-src` erlaubt nur den eigenen Mesh-Node: der WebSocket `wss://mesh-node1.3xd.eu/ws`. Weckrufe gehen
  über diesen WebSocket an den Node (`{t: "wake"}`), nicht per POST aus dem Browser. Ein anderer Node (eigener
  Build mit `--relay`) muss hier eingetragen werden.
- `img-src blob: data:` – Fotos und Profilbilder vom Handy kommen als `blob:`, der QR-Code als `data:`;
  `media-src blob:` – Videos, Musik, Sprachnachrichten; `worker-src 'self' blob:` – Service Worker.
- `script-src 'wasm-unsafe-eval'` erlaubt nur, WebAssembly zu übersetzen – „Freistellen“ der Sticker rechnet mit ONNX
  Runtime Web im Browser (selbst gehostet unter `vendor/`, ein Thread, kein Worker). `eval` und `new Function` bleiben
  verboten (`'unsafe-eval'` fehlt weiter). Ohne die Angabe scheitert `WebAssembly.instantiate` an der CSP.
- Die AudioWorklets der Anrufe fallen unter `script-src 'self'`; Kamera, Mikrofon und Bildschirm teilen
  braucht die Seite für Anrufe und Sprachnachrichten (`Permissions-Policy`), der Browser fragt jedes Mal.
- MIME-Typen: `.js`/`.mjs` → `text/javascript`, `.css` → `text/css`, `.webmanifest` → `application/manifest+json`,
  `.svg` → `image/svg+xml`, `.png` → `image/png`, `.html` → `text/html; charset=utf-8`, `.wasm` → `application/wasm`
  (komprimiert ausgeliefert, vorkomprimiert daneben), `.onnx` → `application/octet-stream` (unkomprimiert – Gewichte
  lassen sich kaum packen).
- `Cache-Control: no-cache` für alles (die Dateinamen tragen keine Prüfsumme); der Service Worker fragt ohnehin
  zuerst das Netz. Der ETag kommt aus dem Inhalt (SHA-256): Nach einem Deploy antwortet der Server für unveränderte
  Dateien (Schriften, Symbole) mit 304. Liegt neben einer Datei eine `.br`- bzw. `.gz`-Fassung, die nicht älter ist,
  liefert er diese statt selbst zu komprimieren. Kein `HSTS` nötig, wenn Caddy auf dem Router es für `meshup.3xd.eu` schon setzt.
- `README.md` muss nicht ausgeliefert werden (schadet aber nicht, es steht nichts Geheimes darin).

## Was der Mesh-Node dafür braucht

- Mesh-Node ab dem Stand mit `relay/src/ws.js` und `relay/src/wake.js` – Unit-Datei
  `relay/deploy/meshup-relay.service` startet ihn mit `--ws-port 47483 --fcm-hosts mesh-node1.3xd.eu
  --wake-hosts 3dns.eu,push-gateway.messenger.3dns.eu,ntfy.sh`; Herkunft standardmäßig `https://meshup.3xd.eu`
  (`--ws-origins`).
- Caddy auf dem Router: `relay/deploy/meshup-fcm.caddy` (enthält jetzt auch `handle /ws` →
  `127.0.0.1:47483`). Prüfen siehe [relay/README.md](../../relay/README.md#einrichten-node-auf-messenger-caddy-auf-dem-router).
- Handys brauchen MeshUp ab Desktop-Stufe 9 (Nightly mit „über den Mesh-Node“); ältere melden beim Scannen
  „Ungültiger Code“ – die Kopplungsseite sagt das dazu.

## Sicherheit

- Ende-zu-Ende zwischen Browser und Handy (Noise_XX, Prolog `MeshUp-desktop/1`); der Mesh-Node reicht im
  Tunnel nur Chiffretext durch.
- Gekoppelt wird nur mit dem aktuellen Geheimnis aus dem QR-Code (zehn Minuten, ein Handy).
- Der eigene Schlüssel liegt möglichst nicht exportierbar (WebCrypto X25519) in IndexedDB, nie im
  localStorage; „Abmelden“ löscht IndexedDB, localStorage und den Cache und sagt es dem Handy.
- Der Code kommt bei jedem Aufruf von `meshup.3xd.eu` – wer den Server kontrolliert, kontrolliert den Code.
  Die Oberfläche weist darauf hin (Kopplungsseite, Menü); dieser Ordner und die Kopfzeilen oben sind darum
  sicherheitsrelevant: keine weiteren Skripte, keine fremden Quellen, CSP nicht lockern.
- Auf fremden oder geteilten Computern nach der Nutzung abmelden.
