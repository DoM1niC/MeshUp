# Landing page meshup.3xd.eu

[🇩🇪 Deutsch](README.md) · 🇬🇧 English

Static, bilingual site (German under `/`, English under `/en/`) for MeshUp: plain
HTML/CSS, one small script for the menu and the image viewer; light/dark follows the system alone. No external resources, no
cookies, no trackers – the font is the device's own. Served by a small Node server
with no dependencies on the host `messenger`; TLS is handled by Caddy on the router.

```
site/
  index.html, en/index.html          home pages (hero, promises, marquee, without internet, calls, groups,
                                     communities, status, privacy band, on the go, computer, all features,
                                     how it works, download, FAQ, large footer)
  impressum.html, datenschutz.html   legal texts (website, app, desktop, mesh node – see below)
  en/imprint.html, en/privacy.html   English version of the legal texts
  404.html                           custom error page (absolute paths)
  bridge.html, en/bridge.html        unlinked page /bridge: get a connection to a MeshUp bridge (see below)
  assets/css/site.css                the entire design, colors as in the app (ui/theme/Theme.kt)
  assets/js/site.js                  menu and image viewer (defer), clears out the old meshup-theme entry
  assets/js/bridge.js                page /bridge: free slots, get a connection, QR code, countdown
  assets/img/                        og-de.png/og-en.png (share image 1200×630), manifest icons
  assets/screens/                    screenshots (supplied by a separate step, see below)
  favicon.svg, favicon.ico, apple-touch-icon.png, manifest.webmanifest, robots.txt, sitemap.xml
  server.js                          static server (Node built-ins only)
  provision.js                       API of the /bridge page, talks to the gateway's provision socket
  test/                              node --test site/test/  (server, page /bridge, metadata/SEO)
  tools/                             build.mjs, check.mjs, render-og.cjs, shoot.cjs, precompress.cjs, icons/, og/
  deploy/                            meshup-site.service, meshup-site.caddy, install.sh
```

## Viewing and checking

```bash
node site/server.js                 # http://127.0.0.1:8095
node --test site/test/              # server (traversal, MIME, 304 with content-based ETag, gzip/br also precompressed, /web/ CSP),
                                    # page /bridge (API with a mock provision socket) and metadata
node site/tools/precompress.cjs site/web   # .br/.gz next to the text files (build:web and install.sh do this themselves)
node site/tools/check.mjs           # local links, anchors, duplicate IDs, alt texts, hreflang, placeholders
node site/tools/check.mjs --external  # additionally fetch the download links
```

Screenshots of the site for visual inspection (headless Electron from `desktop/node_modules`, after
`cd desktop && npm ci`; data directory `desktop/build-test/site-check`):

```bash
node site/server.js &
env -u ELECTRON_RUN_AS_NODE desktop/node_modules/.bin/electron site/tools/shoot.cjs \
    --url http://127.0.0.1:8095 --out /tmp/site-shots
```

Per language, at 1440 and 390 px width, light and dark: the first screen and the full page, plus the
legal texts and the 404 page. The script reports horizontal overflow, console errors (CSP), failed
requests, and checks that light/dark follows the system (without a reload, old `meshup-theme` entry has no effect).

## Screenshots

Contract: `assets/screens/<gerät>-<szene>-<theme>-<sprache>.webp` with gerät ∈ {android, desktop},
theme ∈ {dark, light}, sprache ∈ {de, en}; plus, optionally, `assets/screens/screens.json` (a list with
`file`, `gerät`, `szene`, `theme`, `sprache`, `breite`, `höhe`, `alt_de`, `alt_en`).

- Required: `android-chats`, `android-chat`, `desktop-chat`, each in dark+light for de.
- Optional: android `group`, `status`, `call`, `offline`, `location`, `security`, `devices`; desktop `group`.

**After new or changed images:**

```bash
node site/tools/build.mjs           # builds the images in (placeholders <!-- screen:… --> in the pages)
env -u ELECTRON_RUN_AS_NODE desktop/node_modules/.bin/electron site/tools/render-og.cjs   # regenerate the share image
```

`build.mjs` writes a `<picture>` per slot (light as `<img>`, dark as `<source>` with
`prefers-color-scheme`), with width/height taken from screens.json or the
WebP header. The English page uses `-en` if present, otherwise `-de`. Slots (`SLOTS` in `build.mjs`): hero
`hero-front` (chats) and `hero-back` (chat), one phone per section – `offline`, `call`, `group`, `status`,
`security`, `location`, `devices` – as well as `desktop` (chat) and, behind it, `desktop-back` (group). If a scene is missing,
the next one steps in in the hero; in the sections the stage then stays without a phone. A gallery for leftover scenes
(`<!-- screen:gallery -->`) is optional; the home pages no longer have one. The “Communities” section
(`#communitys` or `#communities`, `.stage--community`) has no slot yet: in place of the phone there is an
HTML replica of the “Communities” tab (`.ui-community`). Once a screenshot is added, create a slot in `SLOTS`,
put `<!-- screen:… -->` into both pages, and remove the replica along with `.stage--community .c0`.
With no images at all, the script assumes the required images. It also appends `?v=<checksum>` to CSS,
JS, and images (the server serves such URLs as immutable for one year), and sets the screenshots in the JSON-LD and
the FAQPage JSON-LD from the visible FAQ. So after changes to CSS, JS, or the FAQ, likewise run
`build.mjs` once and commit the result; `install.sh` does it before uploading anyway.

**Structure of the home page** (modeled on the layout of the big messengers' sites, colors and shapes as in the app): large
headings, alternating sections with a “stage” (`.stage`: a surface with a mesh graphic from `<symbol id="mesh">`,
containing the phone from the slot) and floating snippets of the UI (`.ui-*`: chat bubbles, reactions,
incoming call, poll, voice message, safety number, walkie-talkie, community, invitation …). The snippets are plain HTML/CSS in
the app's colors, follow light/dark, are `aria-hidden` (decoration for the image next to them), and name the demo people from the
screenshots (de: Lena, Jonas …, en: Emma, Noah …). On narrow screens they move inward; `.opt-hide` is dropped below 560 px.
The marquee repeats its entries for the endless loop (`aria-hidden`); with “reduce motion” it stands still and
wraps. The privacy band and the footer are dark in both themes. Features that are deliberately not advertised
(bridges/other networks) do not appear on the home page.

`render-og.cjs` shows the screenshots `android-chats`/`android-chat` (dark) in the phone frame of the
share image, or drawn sample chats without them; the image stays below 300 KB (otherwise ImageMagick).

Regenerate the icons (rsvg-convert, ImageMagick): `sh site/tools/icons/render.sh`.

## Legal texts and license

- **Imprint and privacy policy** are filled in (as of October 2026); German is authoritative, English is
  identical in content. The privacy policy also covers the app, MeshUp Desktop, the mesh node
  mesh-node1.3xd.eu, the push server, and the update check – every statement is backed by code or
  READMEs. **If anything about this changes** (new permission, new service, different logging,
  changed defaults or settings), update both languages and bump the “as of” date.
- Assumptions that are not in the repository: the router's Caddy keeps no access log (section 3.3,
  also applies to `/fcm/*` of the mesh node); the system logs (site server, mesh node) have no
  fixed retention period but are rotated. If that changes, update sections 3.2, 3.3, and 4.6.
- Mark new placeholders in legal texts with `class="todo"` or `data-todo` – `install.sh
  messenger` then aborts (`--force` deliberately overrides this), and `check.mjs` reports them.
- **License:** AGPL-3.0-or-later (`LICENSE` in the repository, since October 7, 2026; previously PolyForm Noncommercial).
  `license` is set in the JSON-LD at `#app` and `#source`, plus the FAQ entry “Is MeshUp open source?”, a sentence in the
  footer of the home pages, and the “License” section in the imprint. Other license terms on request.

## Web version (later)

The web version of the desktop client is meant to run at `https://meshup.3xd.eu/web/`, with its files under
`site/web/` (built by a separate step). Already prepared:

- Buttons “Im Browser öffnen” / “Open in browser” in the hero and as a card in the download area, hidden with
  `hidden` and marked with `<!-- WEB-CLIENT -->` – to enable them, remove `hidden` and
  add “Web” to `operatingSystem` in the JSON-LD.
- `server.js`, table `PATH_RULES`: a separate CSP under `/web/` (`connect-src 'self'
  wss://mesh-node1.3xd.eu`, `worker-src 'self' blob:`, `media-src 'self' blob:`, `img-src 'self' blob:
  data:`), camera/microphone/screen allowed for the site's own origin, cache `no-cache` (except `?v=`).
  If the web client needs WebAssembly, add `'wasm-unsafe-eval'` there.
- `/web/` is not yet listed in `sitemap.xml`.

## Server

`server.js` – Node built-ins only, `HOST`/`PORT` from the environment (default 127.0.0.1:8095), root
= the file's directory or `SITE_ROOT`.

- GET/HEAD (otherwise 405; exception: `/api/bridge/*` of the /bridge page, see above), directory → `index.html` (without a
  trailing slash, 301 to `/path/`), no extension → `.html`, custom 404 page.
- No path traversal (`..` segments, encoded slashes, NUL), no hidden files (except
  `.well-known`), nothing from `server.js`, `deploy/`, `test/`, `tools/`, `README.md`; symlinks must not leave the
  root.
- Cache: HTML, manifest, XML, TXT `no-cache` with ETag/Last-Modified (304); URLs with `?v=` one year
  `immutable`; otherwise one day.
- brotli/gzip according to Accept-Encoding for text, cached in memory (64 MB at most).
- Security headers: CSP without third-party sources (scripts only from here, no inline scripts),
  `nosniff`, `Referrer-Policy: no-referrer`, `X-Frame-Options: DENY`, COOP/CORP, Permissions-Policy.
  HSTS is set by the router.
- Log: one line per request to stdout (journald) – method, path without parameters, status,
  size, duration; **no IP address, no user agent, no referrer**. `LOG_REQUESTS=0` turns it off.
- Statistics: **3DNS Analytics, server-side** (`analytics.js`, as on dom1nic.eu). After every page served
  (HTML, not `/web/`), the server reports the page view to `https://analytics.3dns.eu/matomo.php` (site ID 100) – in the
  browser there is no script, no cookie, no third-party request. Sent along: title, referrer without parameters, user agent,
  language, and visitor IP (`cip`, from the router's `X-Real-IP` according to `TRUST_PROXY`), which 3DNS Analytics only
  stores truncated. Not reported: Do Not Track, Global Privacy Control, prefetching, our own tools (user agent
  `MeshUp…`). `ANALYTICS_TOKEN` (= `ANALYTICS_SERVER_TOKEN` of 3DNS Analytics) is stored on messenger in
  `/etc/meshup-site.env` (0600); without a token, statistics are off. Further variables: `ANALYTICS_SITE_ID`,
  `ANALYTICS_URL`, `ANALYTICS_HOSTS`. The privacy policy describes this in section 3.4.

## Page /bridge (connection to the MeshUp bridges, beta)

Unlinked page `https://meshup.3xd.eu/bridge` (`bridge.html`, English `en/bridge.html`): anyone who wants to use WhatsApp & co.
in MeshUp gets a slot on the operator's bridges there (contract “Tenants” §3, version
v2). **One connection covers all networks on offer** – there is no network selection. The page shows the free slots
and, below them, the networks a connection includes as chips (networks without a free slot marked “full right now”), notes with
check marks (bridge decrypts at the operator's end, unofficial/risk of a ban, beta without warranty, cleanup deadlines), and, after
“Get a connection”, the pairing link `meshup://bridge?…` as a QR code, the buttons “Open in MeshUp” and “Copy link”, and
a countdown until it expires (30 minutes). In the app: tap the link (opens “Connected networks” and pairs) or, on the
computer, scan the QR code with the phone (Settings › Advanced › Connected networks › Pair bridge). After that,
you sign in to the networks you want there – to at least one of them within 6 hours.

- **Not linked, not indexed:** `noindex, nofollow` in the head and as `X-Robots-Tag`, not in `sitemap.xml`,
  and deliberately not in `robots.txt` either (that would give the address away); `Cache-Control: no-store`, CSP with
  `connect-src 'self'` (`PATH_RULES` in `server.js`). Whether and where the page gets linked is up to the operator.
- **API** (`provision.js`, ahead of the 405 in `server.js`):
  `GET /api/bridge/capacity` → `{ok, open, free, max, networks: [{network, name, free, max}]}` (cached for 5 s;
  `free`/`max` = slots for accounts; per network = how many more accounts can sign in there; identical networks are
  merged), `POST /api/bridge/reserve` with `{"consent":true}` (a `bridge` field is ignored) →
  `{ok, link, expiresAt, expiresIn, name}`; errors as `{ok:false, error}`: `consent`/`json` 400, `origin` 403,
  `unknown` 404, `full` 409, `size` 413, `type` 415, `limit`/`rate` 429 (with `Retry-After`),
  `off`/`unavailable`/`closed`/`busy` 503, `timeout` 504, `error` 502.
- **Gateway:** The server talks to the gateway's provision socket (`meshup-gateway --provision <path>
  --provision-group meshup-provision`, contract v2, gateway item 9): one JSON line out (`{"cmd":"capacity"}` or
  `{"cmd":"reserve"}`), one back, timeout 10 s. Only the known fields are passed on; the link must start with
  `meshup://bridge?`. IDs, accounts, or tokens never reach the site.
- **Statistics:** With `ANALYTICS_*`, the API reports the event „Bridge / Anbindung geholt“ for each connection obtained, or
  „Bridge / Keine Plätze frei“ when the gateway is full – without the network, under the same rules as page views (`analytics.js`).
- **Environment:** `BRIDGE_PROVISION=<path to the socket>` (unit or `/etc/meshup-site.env`); empty or `off` = disabled →
  503, the page says “no free slots right now”. For this, the unit has `SupplementaryGroups=meshup-provision` (created by
  `install.sh` if it does not exist yet) and `AF_UNIX` in `RestrictAddressFamilies`; the socket's directory
  must be searchable for that group.
- **Protection:** only from the site itself (`Sec-Fetch-Site: same-origin` or a matching `Origin`, mandatory for `reserve`),
  `Content-Type: application/json`, body ≤ 1 KiB, consent (`consent: true`) mandatory. Per connection line (IPv4 address
  or IPv6 /64) at most 2 connections per hour and 4 per day, plus 10 attempts per hour; 30 per hour in total.
  Counting uses an HMAC of the address and a daily salt that lives only in memory and disappears at the change of day (UTC)
  together with all counters. As with the statistics, the address comes from `X-Real-IP` only when sent by the router
  (`TRUST_PROXY`); otherwise the remote peer counts. Failed requests (full, gateway gone) count only as an attempt.
- **Log:** as usual, one line per request without an IP address; plus at most one warning per minute and kind when the
  gateway is missing, does not respond, or sends something unexpected – likewise without visitor data.
- **QR code:** the `qrcode` library (MIT) from MeshUp in the browser (`web/qrcode.js`, sets `window.MeshQrCode`; without
  `?v=`, so that a new web build takes effect right away), drawn by `bridge.js` as SVG, always dark on light. If the
  file is missing, the page shows the link and buttons without a QR code.
- **Privacy:** sections 3.8 (request via the page) and 4.18 (bridges) in both languages – a draft; have it reviewed by a
  lawyer before switching it on.

To try it locally: a gateway with `--provision /tmp/provision.sock` (or a small mock like the one in
`test/bridge.test.js`), then `BRIDGE_PROVISION=/tmp/provision.sock node site/server.js` and
open `http://127.0.0.1:8095/bridge`.

## Deployment

Prepared only – whether to run it is the operator's decision. SSH host names `messenger` and `router`
(root); override with `MESSENGER_HOST`/`ROUTER_HOST`.

```bash
./site/deploy/install.sh messenger   # check, copy to /opt/meshup-site, service meshup-site, health check
./site/deploy/install.sh router      # Caddy snippet, caddy validate, reload, check of https://meshup.3xd.eu
```

- **messenger** (10.0.0.8, Arch Linux, Node at `/usr/bin/node`): `install.sh` runs `build.mjs`,
  `check.mjs --no-todo`, and the tests, copies `site/` without `deploy/`, `test/`, `tools/`,
  `README.md`, and development leftovers (rsync, otherwise tar over ssh with an atomic swap) to
  `/opt/meshup-site`, installs `deploy/meshup-site.service`, runs `enable` + `restart`, and queries
  `http://10.0.0.8:8095/`. The service runs with `DynamicUser`, read-only on `/opt/meshup-site`,
  `ProtectSystem=strict`, a system call filter, only IPv4/IPv6 and Unix sockets (the gateway's provision socket for
  `/bridge`; `install.sh` creates the group `meshup-provision` if needed), `MemoryMax=256M`. The Caddy of the
  Matrix stack on messenger remains untouched.
- **router**: `deploy/meshup-site.caddy` goes to
  `/etc/caddy/conf.d/services/messenger/meshup-site.caddy` (loaded via the existing import):
  `http://` → `https://`, wildcard certificate `*.3xd.eu`, `import hsts`, `import kompression`,
  `reverse_proxy http://10.0.0.8:8095 { import fwd }`.
- DNS for meshup.3xd.eu already exists (CNAME to 3xd.eu).
- The router's Caddy writes no access log for this site; that is what section 3.3 of the
  privacy policy states. Anyone who adds a `log` there must update the privacy policy.
