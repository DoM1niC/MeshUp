# MeshUp

[🇩🇪 Deutsch](README.md) · 🇬🇧 English

Serverless peer-to-peer messenger for Android and the computer: devices find each other over Wi-Fi
and Bluetooth, and messages travel end-to-end encrypted to the recipient, either directly or via
other MeshUp devices – no server, no account, no phone number.

🌐 **[meshup.3xd.eu](https://meshup.3xd.eu/en/)** – the introduction with pictures, downloads and frequently asked questions

<p align="center">
  <img src="https://git.3dns.eu/dom1nic/meshup_landing/raw/branch/main/assets/screens/android-chats-dark-en.webp" width="180"
       alt="MeshUp on Android: chat list with one-to-one and group chats, profile pictures, unread messages and pinned chats (dark theme)">
  &nbsp;
  <img src="https://git.3dns.eu/dom1nic/meshup_landing/raw/branch/main/assets/screens/desktop-chat-dark-en.webp" width="624"
       alt="MeshUp on the computer: chat list and a conversation with a photo, a voice message and a reply (dark theme)">
</p>

## What sets MeshUp apart

- **No server:** Chats live only on the devices, and messages go from device to device. Mesh nodes
  at most relay a tunnel and hold messages for devices that are currently unreachable, encrypted,
  until they are picked up – they never see any content.
- **Works without internet:** Nearby devices find each other over Wi-Fi and Bluetooth LE, and other
  MeshUp devices carry messages onward (mesh, store-and-forward).
- **End-to-end encrypted:** Noise for every connection and every message, a safety number to
  verify, encrypted backup ([how it works](docs/so-funktioniert-es.md), German).
- **No account, no phone number:** Contacts are added by QR code, NFC or invite link. If you like,
  you can link your number or email address so friends find you from their address book – the mesh
  node only ever receives hashes of them.
- **No Google services:** runs without Google Play services; location straight from Android, maps
  from OpenStreetMap.
- **A complete messenger:** one-to-one and group chats, communities with announcements (no server, up to 256 members),
  voice and video calls (in groups too), status, photos, videos and files up to 2 GB, location and live location,
  polls, walkie-talkie and emergency call.
- **Chat the way you are used to:** replies, reactions, mentions, edit and delete for everyone,
  threads as in Element (a sub-chat on a message, compatible with Matrix), stickers – including
  your own, with the subject cut out right on the device –, disappearing messages, direct reply
  from the notification, plus custom lists and an archive in the chat list.
- **Privacy:** You decide who sees your profile picture, about text and "last seen"; individual
  chats can be locked behind fingerprint or PIN. As on WhatsApp, blocked contacts see neither
  profile picture nor about text, online status or status updates, and their messages stay at one
  check mark – and the mesh node does not tell them whether you are there either.
- **One account, several devices:** the same account on several phones and tablets, with chats and
  settings kept in sync ([Multiple devices](docs/mehrgeraete.md)).
- **Other networks in MeshUp (optional):** With a bridge of your own you read and answer chats from
  WhatsApp, Signal, Matrix, Telegram, Discord, Snapchat, LinkedIn and Steam in MeshUp – including
  media, status and WhatsApp calls; MeshUp's encryption reaches as far as your own bridge, and that
  is labeled honestly ([Connected networks](docs/netze.md)).
- **On the computer:** MeshUp Desktop for Linux, Windows and macOS, paired with the phone by QR
  code – again without a server ([desktop/README.en.md](desktop/README.en.md)).
- **In the browser, nothing to install:** the same interface at https://meshup.3xd.eu/web/; the
  phone connects through a tunnel via the mesh node, end-to-end encrypted
  ([details](desktop/README.en.md#meshup-in-the-browser)).
- **Mesh node:** reaches contacts over the internet when Wi-Fi and Bluetooth are not enough; anyone
  can run a node of their own ([meshup_node/README.en.md](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.en.md)).
- **Push instead of an always-on service:** In the background MeshUp sleeps and is woken by
  UnifiedPush (e.g. ntfy), or by Firebase Cloud Messaging if you prefer; without push, a foreground
  service keeps the connection ([Push and background](docs/push-und-hintergrund.md)).

Every feature in detail: [docs/funktionen.md](docs/funktionen.md) (the documents under `docs/` are
in German).

## Download

📦 **Latest nightly:** [meshup-nightly.apk](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-nightly.apk)
💻 **On the computer (nightly):** [Linux – AppImage](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-x86_64.AppImage) · [Linux – AppImage (ARM)](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-arm64.AppImage) · [Windows – installer](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-setup.exe) · [macOS – Apple Silicon](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-mac-arm64.dmg) · [macOS – Intel](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-mac-x64.dmg), they update themselves ([more](desktop/README.en.md#download-nightly))
📱 **iPhone and iPad (beta):** [through TestFlight](https://testflight.apple.com/join/sGbMkua9) · [source code](https://git.3dns.eu/dom1nic/meshup_ios)
🗂 **All releases:** [git.3dns.eu/dom1nic/meshup/releases](https://git.3dns.eu/dom1nic/meshup/releases)

Nightlies are built after every push to `main` (Android and computer separately, see [docs/bauen.md](docs/bauen.md#nightly-gitea-actions)), are signed with the release keystore and replace an existing
installation in place. Every build gets its build time as its version code (minutes since
January 1, 2024) and is named `nightly-YYYYMMDD-HHMM` – so each nightly is a new, higher version
that the app (and app stores) recognize as an update. Installations of `0.1.0` (from before the
in-app update) need to be updated by hand once. A debug build has a different signature and must
be uninstalled first.

## Building it yourself

Requirements: JDK 21, Android SDK with platform 37.

```bash
./gradlew :app:assembleDebug        # APK: app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # unit tests
```

Variants, signing, versions and nightly, tests with two instances and the screenshots are covered
in [docs/bauen.md](docs/bauen.md). To start the desktop client, see
[desktop/README.en.md](desktop/README.en.md#getting-started); for the mesh node, see
[meshup_node/README.en.md](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.en.md#operation).

## Documentation

The READMEs are available in English; the documents under `docs/` are in German.

- [Features](docs/funktionen.md) – everything the app can do: chat list and chats, status, calls, walkie-talkie,
  emergency call, contacts, groups, communities, privacy, backup, on the computer, network, updates
- [MeshUp communities](docs/communities-meshup.md) – communities without a server: signed state, announcements, invitations,
  limits
- [How it works](docs/so-funktioniert-es.md) – delivery paths, keys and encryption,
  transports, mesh forwarding, protocol
- [Push and background](docs/push-und-hintergrund.md) – wake-up via UnifiedPush or FCM,
  foreground service, battery, your own Firebase project
- [Multiple devices](docs/mehrgeraete.md) – one account on several phones and tablets
- [Connected networks](docs/netze.md) – WhatsApp, Signal, Matrix & co. through a bridge of your own:
  pairing, logins, network chats, media, status; calls through the bridge in [call-link.md](docs/call-link.md),
  communities in [communities.md](docs/communities.md), sending "view once" in [viewonce-send.md](docs/viewonce-send.md)
- [Building and testing](docs/bauen.md) – variants, signing, versions, nightly (CI), tests,
  demo data and screenshots
- [Limits and notes](docs/grenzen.md) – what MeshUp cannot do and who sees which metadata
- [Project layout](docs/projektaufbau.md) – what lives where in the repo
- [MeshUp on the computer](desktop/README.en.md) – the desktop client: download, running, updates, calls,
  protocol and the connection to the phone
- [Mesh node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.en.md) – the server for tunnels, directory, mailbox and FCM wake-ups: operation
  and protocol
- [Landing page](https://git.3dns.eu/dom1nic/meshup_landing/src/branch/main/README.en.md) – meshup.3xd.eu: structure, screenshots, server and deployment

## License

MeshUp is open source under the [GNU Affero General Public License 3.0](LICENSE) (or any later
version, `AGPL-3.0-or-later`). Anyone may read, modify, build and redistribute the code. If you distribute a
modified version or run it as a service on a network – a mesh node of your own, for example – you must publish the
modified source code under the AGPL as well. Other license terms, for a closed product for instance,
are available on request (for contact details see the [imprint](https://meshup.3xd.eu/en/imprint.html)).

Copyright © 2026 Dominic Schubert

Third-party libraries keep their own licenses.
