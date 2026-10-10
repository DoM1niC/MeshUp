# Landingpage meshup.3xd.eu

Statische, zweisprachige Seite (Deutsch unter `/`, Englisch unter `/en/`) für MeshUp: reines
HTML/CSS, ein kleines Skript für den Hell/Dunkel-Schalter. Keine externen Ressourcen, keine
Cookies, keine Tracker – Schrift ist die des Geräts. Ausgeliefert von einem kleinen Node-Server
ohne Abhängigkeiten auf dem Host `messenger`, TLS macht Caddy auf dem Router.

```
site/
  index.html, en/index.html          Startseiten (Hero, Versprechen, Funktionen, Desktop, Einblicke,
                                     So funktioniert's, Datenschutz, Download, FAQ)
  impressum.html, datenschutz.html   Rechtstexte (Website, App, Desktop, Mesh-Node – siehe unten)
  en/imprint.html, en/privacy.html   englische Fassung der Rechtstexte
  404.html                           eigene Fehlerseite (absolute Pfade)
  assets/css/site.css                ganzes Design, Farben wie in der App (ui/theme/Theme.kt)
  assets/js/site.js                  Hell/Dunkel-Schalter (defer)
  assets/img/                        og-de.png/og-en.png (Teilen-Bild 1200×630), Manifest-Symbole
  assets/screens/                    Bildschirmfotos (liefert ein eigener Schritt, siehe unten)
  favicon.svg, favicon.ico, apple-touch-icon.png, manifest.webmanifest, robots.txt, sitemap.xml
  server.js                          statischer Server (Node-Bordmittel)
  test/                              node --test site/test/  (Server, Meta-Daten/SEO)
  tools/                             build.mjs, check.mjs, render-og.cjs, shoot.cjs, precompress.cjs, icons/, og/
  deploy/                            meshup-site.service, meshup-site.caddy, install.sh
```

## Ansehen und prüfen

```bash
node site/server.js                 # http://127.0.0.1:8095
node --test site/test/              # Server (Traversal, MIME, 304 mit ETag aus dem Inhalt, gzip/br auch vorkomprimiert, /web/-CSP) und Meta-Daten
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
Anfragen und prüft den Design-Schalter.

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
`prefers-color-scheme`; der Schalter setzt deren `media`), mit Breite/Höhe aus screens.json oder dem
WebP-Kopf. Die englische Seite nimmt `-en`, wenn vorhanden, sonst `-de`. Fehlt eine Szene, springt die
nächste ein; die Galerie „Einblicke“ zeigt die optionalen Szenen und verschwindet, wenn keine da ist.
Ohne jedes Bild geht das Skript von den Pflichtbildern aus. Außerdem setzt es `?v=<Prüfsumme>` an CSS,
JS und Bilder (der Server liefert solche Adressen ein Jahr unveränderlich aus), das Inline-Skript fürs
Design (`THEME_INIT` in `server.js`, sein Hash steht in der CSP), die Bildschirmfotos im JSON-LD und
das FAQPage-JSON-LD aus der sichtbaren FAQ. Nach Änderungen an CSS, JS oder FAQ also ebenfalls einmal
`build.mjs` ausführen und das Ergebnis committen; `install.sh` macht es vor dem Hochladen sowieso.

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

- GET/HEAD (sonst 405), Verzeichnis → `index.html` (ohne Schrägstrich 301 auf `/pfad/`), ohne Endung
  → `.html`, eigene 404-Seite.
- Kein Path-Traversal (Segmente `..`, kodierte Schrägstriche, NUL), keine versteckten Dateien (außer
  `.well-known`), nichts aus `server.js`, `deploy/`, `test/`, `tools/`, `README.md`; Symlinks dürfen die
  Wurzel nicht verlassen.
- Cache: HTML, Manifest, XML, TXT `no-cache` mit ETag/Last-Modified (304); Adressen mit `?v=` ein Jahr
  `immutable`; sonst ein Tag.
- brotli/gzip nach Accept-Encoding für Text, im Speicher zwischengespeichert (höchstens 64 MB).
- Sicherheits-Header: CSP ohne fremde Quellen (Skripte nur von hier plus Hash des Inline-Skripts),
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
  `ProtectSystem=strict`, Systemaufruf-Filter, nur IPv4/IPv6, `MemoryMax=256M`. Der Caddy des
  Matrix-Stacks auf messenger bleibt unberührt.
- **router**: `deploy/meshup-site.caddy` nach
  `/etc/caddy/conf.d/services/messenger/meshup-site.caddy` (wird über den vorhandenen Import geladen):
  `http://` → `https://`, Wildcard-Zertifikat `*.3xd.eu`, `import hsts`, `import kompression`,
  `reverse_proxy http://10.0.0.8:8095 { import fwd }`.
- DNS für meshup.3xd.eu existiert bereits (CNAME auf 3xd.eu).
- Der Router-Caddy schreibt für diese Seite kein Zugriffsprotokoll; so steht es in Abschnitt 3.3 der
  Datenschutzerklärung. Wer dort ein `log` einträgt, muss die Datenschutzerklärung anpassen.
