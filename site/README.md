# Landingpage meshup.3xd.eu

🇩🇪 Deutsch · [🇬🇧 English](README.en.md)

Statische, zweisprachige Seite (Deutsch unter `/`, Englisch unter `/en/`) für MeshUp: reines
HTML/CSS, ein kleines Skript für Menü und Bildbetrachter; Hell/Dunkel folgt allein dem System. Keine externen Ressourcen, keine
Cookies, keine Tracker – Schrift ist die des Geräts. Ausgeliefert von einem kleinen Node-Server
ohne Abhängigkeiten auf dem Host `messenger`, TLS macht Caddy auf dem Router.

```
site/
  index.html, en/index.html          Startseiten (Hero, Versprechen, Laufband, Ohne Internet, Anrufe, Gruppen,
                                     Communitys, Status, Datenschutz-Band, Unterwegs, Computer, Alle Funktionen,
                                     So funktioniert's, Download, FAQ, große Fußzeile)
  impressum.html, datenschutz.html   Rechtstexte (Website, App, Desktop, Mesh-Node – siehe unten)
  en/imprint.html, en/privacy.html   englische Fassung der Rechtstexte
  404.html                           eigene Fehlerseite (absolute Pfade)
  bridge.html, en/bridge.html        nicht verlinkte Seite /bridge: Anbindung an eine MeshUp-Bridge holen (siehe unten)
  assets/css/site.css                ganzes Design, Farben wie in der App (ui/theme/Theme.kt)
  assets/js/site.js                  Menü und Bildbetrachter (defer), räumt den alten Eintrag meshup-theme weg
  assets/js/bridge.js                Seite /bridge: freie Plätze, Anbindung holen, QR-Code, Countdown
  assets/img/                        og-de.png/og-en.png (Teilen-Bild 1200×630), Manifest-Symbole
  assets/screens/                    Bildschirmfotos (liefert ein eigener Schritt, siehe unten)
  favicon.svg, favicon.ico, apple-touch-icon.png, manifest.webmanifest, robots.txt, sitemap.xml
  server.js                          statischer Server (Node-Bordmittel)
  provision.js                       API der Seite /bridge, spricht mit dem provision-Socket des Gateways
  test/                              node --test site/test/  (Server, Seite /bridge, Meta-Daten/SEO)
  tools/                             build.mjs, check.mjs, render-og.cjs, shoot.cjs, precompress.cjs, icons/, og/
  deploy/                            meshup-site.service, meshup-site.caddy, install.sh
```

## Ansehen und prüfen

```bash
node site/server.js                 # http://127.0.0.1:8095
node --test site/test/              # Server (Traversal, MIME, 304 mit ETag aus dem Inhalt, gzip/br auch vorkomprimiert, /web/-CSP),
                                    # Seite /bridge (API mit nachgebautem provision-Socket) und Meta-Daten
node site/tools/precompress.cjs site/web   # .br/.gz neben die Text-Dateien (macht build:web bzw. install.sh selbst)
node site/tools/check.mjs           # lokale Links, Anker, doppelte IDs, Alt-Texte, hreflang, Platzhalter
node site/tools/check.mjs --external  # dazu die Download-Links abrufen
```

Bildschirmfotos der Seite zur Sichtprüfung (unsichtbares Electron aus `desktop/node_modules`, nach
`cd desktop && npm ci`; Datenverzeichnis `desktop/build-test/site-check`):

```bash
node site/server.js &
env -u ELECTRON_RUN_AS_NODE desktop/node_modules/.bin/electron site/tools/shoot.cjs \
    --url http://127.0.0.1:8095 --out /tmp/site-shots
```

Je Sprache, 1440 und 390 px Breite, hell und dunkel: oberer Bildschirm und ganze Seite, dazu
Rechtstexte und 404. Das Skript meldet waagrechtes Überlaufen, Konsolenfehler (CSP), fehlgeschlagene
Anfragen und prüft, dass Hell/Dunkel dem System folgt (ohne Neuladen, alter Eintrag `meshup-theme` wirkungslos).

## Bildschirmfotos

Vertrag: `assets/screens/<gerät>-<szene>-<theme>-<sprache>.webp` mit gerät ∈ {android, desktop},
theme ∈ {dark, light}, sprache ∈ {de, en}; dazu optional `assets/screens/screens.json` (Liste mit
`file`, `gerät`, `szene`, `theme`, `sprache`, `breite`, `höhe`, `alt_de`, `alt_en`).

- Pflicht: `android-chats`, `android-chat`, `desktop-chat`, je dark+light auf de.
- Optional: android `group`, `status`, `call`, `offline`, `location`, `security`, `devices`; desktop `group`.

**Nach neuen oder geänderten Bildern:**

```bash
node site/tools/build.mjs           # baut die Bilder ein (Platzhalter <!-- screen:… --> in den Seiten)
env -u ELECTRON_RUN_AS_NODE desktop/node_modules/.bin/electron site/tools/render-og.cjs   # Teilen-Bild neu
```

`build.mjs` schreibt je Platz ein `<picture>` (hell als `<img>`, dunkel als `<source>` mit
`prefers-color-scheme`), mit Breite/Höhe aus screens.json oder dem
WebP-Kopf. Die englische Seite nimmt `-en`, wenn vorhanden, sonst `-de`. Plätze (`SLOTS` in `build.mjs`): Hero
`hero-front` (chats) und `hero-back` (chat), je Abschnitt ein Handy – `offline`, `call`, `group`, `status`,
`security`, `location`, `devices` – sowie `desktop` (chat) und dahinter `desktop-back` (group). Fehlt eine Szene,
springt im Hero die nächste ein; in den Abschnitten bleibt die Bühne dann ohne Handy. Eine Galerie für übrige Szenen
(`<!-- screen:gallery -->`) ist optional, die Startseiten haben keine mehr. Der Abschnitt „Communitys“
(`#communitys` bzw. `#communities`, `.stage--community`) hat noch keinen Platz: Dort steht an Stelle des Handys ein
HTML-Nachbau des Reiters „Communitys“ (`.ui-community`). Kommt ein Bildschirmfoto dazu, einen Platz in `SLOTS` anlegen,
`<!-- screen:… -->` in beide Seiten setzen und den Nachbau samt `.stage--community .c0` entfernen.
Ohne jedes Bild geht das Skript von den Pflichtbildern aus. Außerdem setzt es `?v=<Prüfsumme>` an CSS,
JS und Bilder (der Server liefert solche Adressen ein Jahr unveränderlich aus), die Bildschirmfotos im JSON-LD und
das FAQPage-JSON-LD aus der sichtbaren FAQ. Nach Änderungen an CSS, JS oder FAQ also ebenfalls einmal
`build.mjs` ausführen und das Ergebnis committen; `install.sh` macht es vor dem Hochladen sowieso.

**Aufbau der Startseite** (Vorbild: die Gliederung großer Messenger-Seiten, Farben und Formen wie in der App): große
Überschriften, abwechselnde Abschnitte mit einer „Bühne“ (`.stage`: Fläche mit Netz-Grafik aus `<symbol id="mesh">`,
darin das Handy aus dem Platz) und schwebenden Ausschnitten der Oberfläche (`.ui-*`: Sprechblasen, Reaktionen,
eingehender Anruf, Umfrage, Sprachnachricht, Sicherheitsnummer, Funkgerät, Community, Einladung …). Die Ausschnitte sind reines HTML/CSS mit
den Farben der App, folgen hell/dunkel, sind `aria-hidden` (Schmuck zum Bild daneben) und nennen die Demo-Personen der
Bildschirmfotos (de: Lena, Jonas …, en: Emma, Noah …). Schmal rücken sie nach innen, `.opt-hide` entfällt unter 560 px.
Das Laufband wiederholt seine Einträge für die Endlosschleife (`aria-hidden`); bei „Bewegung reduzieren“ steht es und
bricht um. Datenschutz-Band und Fußzeile sind in beiden Designs dunkel. Funktionen, die bewusst nicht beworben werden
(Bridges/andere Netze), stehen nicht auf der Startseite.

`render-og.cjs` zeigt die Bildschirmfotos `android-chats`/`android-chat` (dark) im Handyrahmen des
Teilen-Bilds, ohne sie gezeichnete Beispiel-Chats; das Bild bleibt unter 300 KB (sonst ImageMagick).

Symbole neu erzeugen (rsvg-convert, ImageMagick): `sh site/tools/icons/render.sh`.

## Rechtstexte und Lizenz

- **Impressum und Datenschutzerklärung** sind ausgefüllt (Stand Oktober 2026), Deutsch maßgeblich, Englisch
  inhaltlich gleich. Die Datenschutzerklärung deckt auch die App, MeshUp Desktop, den Mesh-Node
  mesh-node1.3xd.eu, den Push-Server und die Update-Abfrage ab – jede Aussage ist aus Code bzw. READMEs
  belegt. **Ändert sich etwas daran** (neue Berechtigung, neuer Dienst, andere Protokollierung,
  geänderte Standardwerte oder Einstellungen), beide Sprachen anpassen und „Stand“ hochsetzen.
- Annahmen, die nicht im Repository stehen: Der Router-Caddy führt kein Zugriffsprotokoll (Abschnitt 3.3,
  gilt auch für `/fcm/*` des Mesh-Nodes); die Systemprotokolle (Seiten-Server, Mesh-Node) haben keine
  feste Frist, sondern werden rotiert. Ändert sich das, die Abschnitte 3.2, 3.3 und 4.6 anpassen.
- Neue Platzhalter in Rechtstexten mit `class="todo"` bzw. `data-todo` markieren – `install.sh
  messenger` bricht dann ab (`--force` übergeht das bewusst), `check.mjs` meldet sie.
- **Lizenz:** AGPL-3.0-or-later (`LICENSE` im Repository, seit 7. Oktober 2026; vorher PolyForm Noncommercial).
  `license` steht im JSON-LD bei `#app` und `#source`, dazu die FAQ „Ist MeshUp Open Source?“, ein Satz in der
  Fußzeile der Startseiten und der Abschnitt „Lizenz“ im Impressum. Andere Lizenzbedingungen auf Anfrage.

## Web-Version (später)

Die Web-Version des Desktop-Clients soll unter `https://meshup.3xd.eu/web/` laufen, Dateien unter
`site/web/` (baut ein eigener Schritt). Vorbereitet:

- Knöpfe „Im Browser öffnen“ / „Open in browser“ im Hero und als Karte im Download-Bereich, mit
  `hidden` ausgeblendet und mit `<!-- WEB-CLIENT -->` markiert – zum Einschalten `hidden` entfernen und
  im JSON-LD bei `operatingSystem` „Web“ ergänzen.
- `server.js`, Tabelle `PATH_RULES`: unter `/web/` eigene CSP (`connect-src 'self'
  wss://mesh-node1.3xd.eu`, `worker-src 'self' blob:`, `media-src 'self' blob:`, `img-src 'self' blob:
  data:`), Kamera/Mikrofon/Bildschirm für die eigene Herkunft erlaubt, Cache `no-cache` (außer `?v=`).
  Braucht der Web-Client WebAssembly, dort `'wasm-unsafe-eval'` ergänzen.
- `/web/` steht noch nicht in der `sitemap.xml`.

## Server

`server.js` – nur Node-Bordmittel, `HOST`/`PORT` aus der Umgebung (Standard 127.0.0.1:8095), Wurzel
= Ordner der Datei bzw. `SITE_ROOT`.

- GET/HEAD (sonst 405; Ausnahme `/api/bridge/*` der Seite /bridge, siehe oben), Verzeichnis → `index.html` (ohne
  Schrägstrich 301 auf `/pfad/`), ohne Endung → `.html`, eigene 404-Seite.
- Kein Path-Traversal (Segmente `..`, kodierte Schrägstriche, NUL), keine versteckten Dateien (außer
  `.well-known`), nichts aus `server.js`, `deploy/`, `test/`, `tools/`, `README.md`; Symlinks dürfen die
  Wurzel nicht verlassen.
- Cache: HTML, Manifest, XML, TXT `no-cache` mit ETag/Last-Modified (304); Adressen mit `?v=` ein Jahr
  `immutable`; sonst ein Tag.
- brotli/gzip nach Accept-Encoding für Text, im Speicher zwischengespeichert (höchstens 64 MB).
- Sicherheits-Header: CSP ohne fremde Quellen (Skripte nur von hier, keine Inline-Skripte),
  `nosniff`, `Referrer-Policy: no-referrer`, `X-Frame-Options: DENY`, COOP/CORP, Permissions-Policy.
  HSTS setzt der Router.
- Protokoll: eine Zeile je Aufruf nach stdout (journald) – Methode, Pfad ohne Parameter, Status,
  Größe, Dauer; **keine IP-Adresse, kein User-Agent, kein Referrer**. `LOG_REQUESTS=0` schaltet ab.
- Statistik: **3DNS Analytics, serverseitig** (`analytics.js`, wie bei dom1nic.eu). Nach jeder ausgelieferten Seite
  (HTML, nicht `/web/`) meldet der Server den Aufruf an `https://analytics.3dns.eu/matomo.php` (Site-ID 100) – im
  Browser gibt es kein Skript, kein Cookie, keine fremde Anfrage. Mit Titel, Referrer ohne Parameter, User-Agent,
  Sprache und Besucher-IP (`cip`, aus `X-Real-IP` des Routers laut `TRUST_PROXY`), die 3DNS Analytics nur gekürzt
  speichert. Nicht gemeldet: Do Not Track, Global Privacy Control, Vorabladen, eigene Werkzeuge (User-Agent
  `MeshUp…`). `ANALYTICS_TOKEN` (= `ANALYTICS_SERVER_TOKEN` von 3DNS Analytics) steht auf messenger in
  `/etc/meshup-site.env` (0600); ohne Token ist die Statistik aus. Weitere Variablen: `ANALYTICS_SITE_ID`,
  `ANALYTICS_URL`, `ANALYTICS_HOSTS`. Die Datenschutzerklärung beschreibt das in Abschnitt 3.4.

## Seite /bridge (Anbindung an die MeshUp-Bridges, Beta)

Nicht verlinkte Seite `https://meshup.3xd.eu/bridge` (`bridge.html`, englisch `en/bridge.html`): Wer WhatsApp & Co.
in MeshUp nutzen will, holt sich dort einen Platz an den Bridges des Betreibers (Vertrag „Mandanten“ §3 in der Fassung
v2). **Eine Anbindung gilt für alle angebotenen Netze** – es gibt keine Netzauswahl. Die Seite zeigt die freien Plätze
und darunter als Chips die Netze, die eine Anbindung umfasst (Netze ohne freien Platz mit „gerade voll“), Hinweise mit
Häkchen (Bridge entschlüsselt beim Betreiber, inoffiziell/Sperrrisiko, Beta ohne Gewähr, Aufräumfristen) und nach
„Anbindung holen“ den Kopplungslink `meshup://bridge?…` als QR-Code, Knopf „In MeshUp öffnen“, „Link kopieren“ und
einen Countdown bis zum Ablauf (30 Minuten). In der App: Link antippen (öffnet „Verbundene Netze“ und koppelt) bzw. am
Computer den QR-Code mit dem Handy scannen (Einstellungen › Erweitert › Verbundene Netze › Bridge koppeln). Danach
meldet man sich dort bei den gewünschten Netzen an – innerhalb von 6 Stunden bei mindestens einem.

- **Nicht verlinkt, nicht indexiert:** `noindex, nofollow` im Kopf und als `X-Robots-Tag`, nicht in `sitemap.xml`,
  bewusst auch nicht in `robots.txt` (das verriete die Adresse); `Cache-Control: no-store`, CSP mit `connect-src 'self'`
  (`PATH_RULES` in `server.js`). Ob und wo die Seite verlinkt wird, entscheidet der Betreiber.
- **API** (`provision.js`, vor dem 405 in `server.js`):
  `GET /api/bridge/capacity` → `{ok, open, free, max, networks: [{network, name, free, max}]}` (5 s zwischengespeichert;
  `free`/`max` = Plätze für Konten, je Netz = wie viele Konten sich dort noch anmelden können; gleiche Netze werden
  zusammengefasst), `POST /api/bridge/reserve` mit `{"consent":true}` (ein Feld `bridge` wird ignoriert) →
  `{ok, link, expiresAt, expiresIn, name}`; Fehler als `{ok:false, error}`: `consent`/`json` 400, `origin` 403,
  `unknown` 404, `full` 409, `size` 413, `type` 415, `limit`/`rate` 429 (mit `Retry-After`),
  `off`/`unavailable`/`closed`/`busy` 503, `timeout` 504, `error` 502.
- **Gateway:** Der Server spricht mit dem provision-Socket des Gateways (`meshup-gateway --provision <pfad>
  --provision-group meshup-provision`, Vertrag v2 Gateway-Punkt 9): eine JSON-Zeile hin (`{"cmd":"capacity"}` bzw.
  `{"cmd":"reserve"}`), eine zurück, Zeitlimit 10 s. Weitergereicht werden nur die bekannten Felder; der Link muss mit
  `meshup://bridge?` beginnen. IDs, Konten oder Token kommen nie bei der Seite an.
- **Statistik:** Mit `ANALYTICS_*` meldet die API je geholter Anbindung das Ereignis „Bridge / Anbindung geholt“ bzw.
  bei vollem Gateway „Bridge / Keine Plätze frei“ – ohne Netz, mit denselben Regeln wie Seitenaufrufe (`analytics.js`).
- **Umgebung:** `BRIDGE_PROVISION=<Pfad zum Socket>` (Unit bzw. `/etc/meshup-site.env`); leer oder `off` = aus →
  503, die Seite sagt „zurzeit keine Plätze“. Die Unit hat dafür `SupplementaryGroups=meshup-provision` (legt
  `install.sh` an, falls es sie noch nicht gibt) und `AF_UNIX` in `RestrictAddressFamilies`; das Verzeichnis des Sockets
  muss für diese Gruppe durchsuchbar sein.
- **Schutz:** nur von der eigenen Seite (`Sec-Fetch-Site: same-origin` bzw. passende `Origin`, für `reserve` Pflicht),
  `Content-Type: application/json`, Rumpf ≤ 1 KiB, Einwilligung (`consent: true`) Pflicht. Je Anschluss (IPv4-Adresse
  bzw. IPv6-/64) höchstens 2 Anbindungen je Stunde und 4 je Tag, dazu 10 Versuche je Stunde; insgesamt 30 je Stunde.
  Gezählt wird mit einem HMAC aus Adresse und Tagessalz, das nur im Arbeitsspeicher liegt und mit dem Tageswechsel (UTC)
  samt allen Zählern verschwindet. Die Adresse kommt wie bei der Statistik aus `X-Real-IP` nur vom Router
  (`TRUST_PROXY`), sonst zählt die Gegenstelle. Fehlgeschlagene Anforderungen (voll, Gateway weg) zählen nur als Versuch.
- **Protokoll:** wie sonst eine Zeile je Aufruf ohne IP-Adresse; dazu höchstens eine Warnung je Minute und Art, wenn das
  Gateway fehlt, nicht antwortet oder Unerwartetes schickt – ebenfalls ohne Besucherdaten.
- **QR-Code:** Bibliothek `qrcode` (MIT) aus MeshUp im Browser (`web/qrcode.js`, setzt `window.MeshQrCode`; ohne
  `?v=`, damit ein neuer Web-Build gleich greift), gezeichnet von `bridge.js` als SVG, immer dunkel auf hell. Fehlt die
  Datei, zeigt die Seite Link und Knöpfe ohne QR-Code.
- **Datenschutz:** Abschnitte 3.8 (Anforderung über die Seite) und 4.18 (Bridges) in beiden Sprachen – Entwurf, vor dem
  Einschalten juristisch prüfen lassen.

Lokal ausprobieren: ein Gateway mit `--provision /tmp/provision.sock` (oder ein kleiner Nachbau wie in
`test/bridge.test.js`), dann `BRIDGE_PROVISION=/tmp/provision.sock node site/server.js` und
`http://127.0.0.1:8095/bridge` öffnen.

## Bereitstellung

Nur vorbereitet – ausführen entscheidet der Betreiber. SSH-Hostnamen `messenger` und `router`
(root), abweichend per `MESSENGER_HOST`/`ROUTER_HOST`.

```bash
./site/deploy/install.sh messenger   # prüfen, nach /opt/meshup-site, Dienst meshup-site, Gesundheitsprüfung
./site/deploy/install.sh router      # Caddy-Snippet, caddy validate, reload, Prüfung von https://meshup.3xd.eu
```

- **messenger** (10.0.0.8, Arch Linux, Node unter `/usr/bin/node`): `install.sh` führt `build.mjs`,
  `check.mjs --no-todo` und die Tests aus, kopiert `site/` ohne `deploy/`, `test/`, `tools/`,
  `README.md` und Entwicklungsreste (rsync, sonst tar über ssh mit atomarem Austausch) nach
  `/opt/meshup-site`, installiert `deploy/meshup-site.service`, `enable` + `restart` und fragt
  `http://10.0.0.8:8095/` ab. Der Dienst läuft mit `DynamicUser`, nur lesend auf `/opt/meshup-site`,
  `ProtectSystem=strict`, Systemaufruf-Filter, nur IPv4/IPv6 und Unix-Sockets (provision-Socket des Gateways für
  `/bridge`; die Gruppe `meshup-provision` legt `install.sh` bei Bedarf an), `MemoryMax=256M`. Der Caddy des
  Matrix-Stacks auf messenger bleibt unberührt.
- **router**: `deploy/meshup-site.caddy` nach
  `/etc/caddy/conf.d/services/messenger/meshup-site.caddy` (wird über den vorhandenen Import geladen):
  `http://` → `https://`, Wildcard-Zertifikat `*.3xd.eu`, `import hsts`, `import kompression`,
  `reverse_proxy http://10.0.0.8:8095 { import fwd }`.
- DNS für meshup.3xd.eu existiert bereits (CNAME auf 3xd.eu).
- Der Router-Caddy schreibt für diese Seite kein Zugriffsprotokoll; so steht es in Abschnitt 3.3 der
  Datenschutzerklärung. Wer dort ein `log` einträgt, muss die Datenschutzerklärung anpassen.
