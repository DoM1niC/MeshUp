# MeshUp in the browser – `https://meshup.3xd.eu/web/`

[🇩🇪 Deutsch](README.md) · 🇬🇧 English

Built files of MeshUp in the browser (source code: `desktop/src/web`, `desktop/src/shared`,
`desktop/src/renderer`; described in [desktop/README.en.md](../../desktop/README.en.md#meshup-in-the-browser)).
Rebuild with `cd desktop && npm ci && npm run build:web` – this replaces everything in this folder except this
file. Do not change anything here; the files are built, not written by hand.

| File | Contents |
|---|---|
| `index.html` | Skeleton, loads only `app.css` and `app.js` (no inline scripts) |
| `app.js` | `src/web` bundled with esbuild (connection, Noise, QR code), followed by the UI from `src/renderer` – readable, not minified |
| `app.css` | `style.css` of the UI + `web.css` |
| `callcodec.js`, `callworklet.js` | AudioWorklet for calls (the browser loads these individually) |
| `emojidata.js`, `callmedia.js`, `mapview.js`, `qrcode.js` | lazily loaded parts (emoji data, calls, map, QR code) |
| `stickerview.js`, `stickertexts.js`, `stickerpanel.js`, `stickermask.js`, `stickereditor.js`, `stickers.css` | Stickers: image in the conversation, texts, picker, view, editor (lazily loaded) |
| `vendor/ort/…` | ONNX Runtime Web (MIT): `ort.wasm.min.js`, `ort-wasm-simd-threaded.mjs`, `ort-wasm-simd-threaded.wasm` (14 MB, `.br` just under 3 MB) – cutting out stickers, only on first use |
| `vendor/lottie_light.min.js` | lottie-web (MIT, without expressions) – Lottie stickers |
| `models/*.onnx`, `models/NOTICE.txt` | Models for cutting out (U²-Netp 2.2 MB, MagicTouch 5.9 MB; Apache-2.0), only on first use |
| `sw.js` | Service worker for the app shell only (cache name with checksum, network first, then cache) |
| `manifest.webmanifest`, `icon*.png`, `icon.svg` | installable as an app (PWA) |
| `*.br`, `*.gz` | precompressed versions of the text files (`site/tools/precompress.cjs`), not checked in – created by `npm run build:web` or `deploy/install.sh` |

## Serving

The landing page's Node server (`site/server.js`) serves the folder under `/web/` (`/web/` →
`index.html`) and already sets a dedicated rule for it (`PATH_RULES`, prefix `/web/`). The page needs exactly
this CSP – it cannot be made stricter, and it must not be loosened:

```
Content-Security-Policy: default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; img-src 'self' blob: data:; font-src 'self'; manifest-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'; connect-src 'self' wss://mesh-node1.3xd.eu; worker-src 'self' blob:; media-src 'self' blob:; upgrade-insecure-requests
Permissions-Policy: camera=(self), microphone=(self), display-capture=(self), geolocation=(), payment=(), usb=(), browsing-topics=()
X-Content-Type-Options: nosniff
Referrer-Policy: no-referrer
Cross-Origin-Opener-Policy: same-origin
Cache-Control: no-cache
```

(Any other server must set the same headers for all responses under `/web/`.)

- `connect-src` allows only our own mesh node: the WebSocket `wss://mesh-node1.3xd.eu/ws`. Wake-up calls go
  to the node over this WebSocket (`{t: "wake"}`), not via POST from the browser. A different node (custom
  build with `--relay`) must be added here.
- `img-src blob: data:` – photos and profile pictures from the phone arrive as `blob:`, the QR code as `data:`;
  `media-src blob:` – videos, music, voice messages; `worker-src 'self' blob:` – service worker.
- `script-src 'wasm-unsafe-eval'` only allows compiling WebAssembly – “Cut out” for stickers runs on ONNX
  Runtime Web in the browser (self-hosted under `vendor/`, one thread, no worker). `eval` and `new Function` remain
  forbidden (`'unsafe-eval'` is still absent). Without this directive, `WebAssembly.instantiate` fails on the CSP.
- The AudioWorklets for calls fall under `script-src 'self'`; the page needs camera, microphone, and screen sharing
  for calls and voice messages (`Permissions-Policy`), and the browser asks every time.
- MIME types: `.js`/`.mjs` → `text/javascript`, `.css` → `text/css`, `.webmanifest` → `application/manifest+json`,
  `.svg` → `image/svg+xml`, `.png` → `image/png`, `.html` → `text/html; charset=utf-8`, `.wasm` → `application/wasm`
  (served compressed, precompressed copy next to it), `.onnx` → `application/octet-stream` (uncompressed – weights
  hardly compress at all).
- `Cache-Control: no-cache` for everything (the file names carry no checksum); the service worker asks the
  network first anyway. The ETag is derived from the content (SHA-256): after a deploy, the server answers with 304 for
  unchanged files (fonts, icons). If a `.br` or `.gz` version that is not older sits next to a file,
  the server sends that instead of compressing it itself. No `HSTS` needed if Caddy on the router already sets it for `meshup.3xd.eu`.
- `README.md` does not need to be served (but it does no harm; there is nothing secret in it).

## What the mesh node needs for this

- A mesh node at or after the revision with `relay/src/ws.js` and `relay/src/wake.js` – the unit file
  `relay/deploy/meshup-relay.service` starts it with `--ws-port 47483 --fcm-hosts mesh-node1.3xd.eu
  --wake-hosts 3dns.eu,push-gateway.messenger.3dns.eu,ntfy.sh`; the origin defaults to `https://meshup.3xd.eu`
  (`--ws-origins`).
- Caddy on the router: `relay/deploy/meshup-fcm.caddy` (now also contains `handle /ws` →
  `127.0.0.1:47483`). For how to check it, see [relay/README.en.md](../../relay/README.en.md#setup-node-on-messenger-caddy-on-the-router).
- Phones need MeshUp at desktop level 9 or later (Nightly with “via the mesh node”); older ones report
  “Invalid code” when scanning – the pairing page points this out.

## Security

- End-to-end between browser and phone (Noise_XX, prologue `MeshUp-desktop/1`); inside the tunnel, the mesh node
  only passes ciphertext through.
- Pairing works only with the current secret from the QR code (ten minutes, one phone).
- The client's own key is stored non-exportable where possible (WebCrypto X25519) in IndexedDB, never in
  localStorage; “Sign out” deletes IndexedDB, localStorage, and the cache, and tells the phone.
- The code comes from `meshup.3xd.eu` on every visit – whoever controls the server controls the code.
  The UI points this out (pairing page, menu); this folder and the headers above are therefore
  security-relevant: no additional scripts, no third-party sources, do not loosen the CSP.
- On other people's or shared computers, sign out after use.
