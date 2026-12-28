# MeshUp

🇩🇪 Deutsch · [🇬🇧 English](README.en.md)

Serverloser Peer-to-Peer-Messenger für Android und den Computer: Geräte finden sich über WLAN und
Bluetooth, Nachrichten reisen Ende-zu-Ende-verschlüsselt direkt oder über andere MeshUp-Geräte zum
Empfänger – ohne Server, ohne Konto, ohne Telefonnummer.

🌐 **[meshup.3xd.eu](https://meshup.3xd.eu)** – die Vorstellung mit Bildern, Download und häufigen Fragen

<p align="center">
  <img src="https://git.3dns.eu/dom1nic/meshup_landing/raw/branch/main/assets/screens/android-chats-dark-de.webp" width="180"
       alt="MeshUp auf Android: Chatliste mit Einzel- und Gruppenchats, Profilbildern, ungelesenen Nachrichten und angehefteten Chats (dunkles Design)">
  &nbsp;
  <img src="https://git.3dns.eu/dom1nic/meshup_landing/raw/branch/main/assets/screens/desktop-chat-dark-de.webp" width="624"
       alt="MeshUp am Computer: Chatliste und Gespräch mit Foto, Sprachnachricht und Antwort (dunkles Design)">
</p>

## Was MeshUp ausmacht

- **Kein Server:** Die Chats liegen nur auf den Geräten, Nachrichten gehen von Gerät zu Gerät.
  Mesh-Nodes vermitteln höchstens einen Tunnel und halten Nachrichten an gerade nicht erreichbare
  Geräte verschlüsselt bereit, bis sie abgeholt sind – Inhalte sehen sie nie.
- **Auch ohne Internet:** Geräte in der Nähe finden sich über WLAN und Bluetooth LE, andere
  MeshUp-Geräte tragen Nachrichten weiter (Mesh, Store-and-forward).
- **Ende-zu-Ende-verschlüsselt:** Noise für jede Verbindung und jede Nachricht, Sicherheitsnummer
  zum Prüfen, verschlüsseltes Backup ([so funktioniert es](docs/so-funktioniert-es.md)).
- **Ohne Konto und Telefonnummer:** Kontakte kommen per QR-Code, NFC oder Einladungslink dazu. Wer
  möchte, verknüpft Nummer oder E-Mail-Adresse, damit Freunde ihn aus ihrem Adressbuch finden –
  beim Mesh-Node landen davon nur Prüfsummen.
- **Ohne Google-Dienste:** läuft ohne Google-Play-Dienste; Standort direkt über Android, Karten von
  OpenStreetMap.
- **Ein ganzer Messenger:** Einzel- und Gruppenchats, Communitys mit Ankündigungen (ohne Server, bis 256 Mitglieder),
  Sprach- und Videoanrufe (auch in Gruppen), Status, Fotos, Videos und Dateien bis 2 GB, Standort und Live-Standort,
  Umfragen, Funkgerät und Notruf.
- **Wie gewohnt chatten:** Antworten, Reaktionen, Erwähnungen, Bearbeiten und Löschen für alle,
  Threads wie bei Element (ein Unterchat zu einer Nachricht, kompatibel mit Matrix), Sticker – auch
  selbst erstellt, das Motiv freigestellt direkt auf dem Gerät –, selbstlöschende Nachrichten,
  Direktantwort aus der Benachrichtigung sowie eigene Listen und Archiv in der Chatliste.
- **Privatsphäre:** Wer Profilbild, Info und „zuletzt online“ sieht, legt man selbst fest; einzelne
  Chats lassen sich hinter Fingerabdruck oder PIN sperren. Blockierte sehen wie bei WhatsApp weder
  Profilbild noch Info, Online-Status oder Status-Updates, ihre Nachrichten bleiben bei einem Haken –
  und auch der Mesh-Node verrät ihnen nicht, ob man da ist.
- **Ein Konto, mehrere Geräte:** dasselbe Konto auf mehreren Handys und Tablets, Chats und
  Einstellungen gleichen sich ab ([Mehrere Geräte](docs/mehrgeraete.md)).
- **Andere Netze in MeshUp (optional):** Mit einer eigenen Bridge liest und beantwortet man Chats aus
  WhatsApp, Signal, Matrix, Telegram, Discord, Snapchat, LinkedIn und Steam in MeshUp – samt Medien,
  Status und WhatsApp-Anrufen; die MeshUp-Verschlüsselung reicht bis zur eigenen Bridge, das ist
  ehrlich gekennzeichnet ([Verbundene Netze](docs/netze.md)).
- **Am Computer:** MeshUp Desktop für Linux, Windows und macOS, mit dem Handy per QR-Code gekoppelt – auch
  hier ohne Server ([desktop/README.md](desktop/README.md)).
- **Im Browser ohne Installation:** dieselbe Oberfläche unter https://meshup.3xd.eu/web/, das Handy
  verbindet sich durch einen Tunnel über den Mesh-Node, Ende-zu-Ende-verschlüsselt
  ([Details](desktop/README.md#meshup-im-browser)).
- **Mesh-Node:** erreicht Kontakte über das Internet, wenn WLAN und Bluetooth nicht reichen; einen
  eigenen Node kann jeder betreiben ([meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md)).
- **Push statt Dauer-Dienst:** Im Hintergrund schläft MeshUp und wird per UnifiedPush (z. B. ntfy)
  geweckt, auf Wunsch per Firebase Cloud Messaging; ohne Push hält ein Vordergrunddienst die
  Verbindung ([Push und Hintergrund](docs/push-und-hintergrund.md)).

Alle Funktionen im Einzelnen: [docs/funktionen.md](docs/funktionen.md).

## Download

📦 **Aktuelle Nightly:** [meshup-nightly.apk](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-nightly.apk)
💻 **Am Computer (Nightly):** [Linux – AppImage](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-x86_64.AppImage) · [Linux – AppImage (ARM)](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-arm64.AppImage) · [Windows – Installer](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-setup.exe) · [macOS – Apple Silicon](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-mac-arm64.dmg) · [macOS – Intel](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-mac-x64.dmg), aktualisieren sich selbst ([mehr](desktop/README.md#download-nightly))
📱 **iPhone und iPad (Beta):** [über TestFlight](https://testflight.apple.com/join/sGbMkua9) · [per Link in Safari installieren](https://git.3dns.eu/dom1nic/meshup_ios/src/branch/main/README.md#installieren) (für im Team registrierte Geräte) · [Quellcode](https://git.3dns.eu/dom1nic/meshup_ios)
🗂 **Alle Releases:** [git.3dns.eu/dom1nic/meshup/releases](https://git.3dns.eu/dom1nic/meshup/releases)

Nightlies entstehen nach jedem Push auf `main` (Android und Computer getrennt, siehe [docs/bauen.md](docs/bauen.md#nightly-gitea-actions)), sind mit dem Release-Keystore signiert und ersetzen eine bestehende
Installation in-place. Jeder Build bekommt als Versionscode seine Bauzeit (Minuten seit
1.1.2024) und heißt `nightly-JJJJMMTT-HHMM` – so ist jede Nightly eine neue, höhere Version,
die die App (und App-Stores) als Update erkennen. Installationen von `0.1.0` (vor dem
Update in der App) einmal von Hand aktualisieren. Ein Debug-Build hat eine andere Signatur
und muss vorher deinstalliert werden.

## Selbst bauen

Voraussetzungen: JDK 21, Android SDK mit Plattform 37.

```bash
./gradlew :app:assembleDebug        # APK: app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # Unit-Tests
```

Varianten, Signatur, Versionen und Nightly, Tests mit zwei Instanzen und die Bildschirmfotos stehen
in [docs/bauen.md](docs/bauen.md). Den Desktop-Client startet man nach
[desktop/README.md](desktop/README.md#starten), den Mesh-Node nach
[meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md#betrieb).

## Dokumentation

- [Funktionen](docs/funktionen.md) – alles, was die App kann: Chatliste und Chats, Status, Anrufe, Funkgerät,
  Notruf, Kontakte, Gruppen, Communitys, Datenschutz, Backup, Am Computer, Netz, Updates
- [MeshUp-Communitys](docs/communities-meshup.md) – Communitys ohne Server: signierter Stand, Ankündigungen, Einladungen,
  Grenzen
- [So funktioniert es](docs/so-funktioniert-es.md) – Zustellwege, Schlüssel und Verschlüsselung,
  Transporte, Mesh-Weiterleitung, Protokoll
- [Push und Hintergrund](docs/push-und-hintergrund.md) – Weckruf per UnifiedPush oder FCM,
  Vordergrunddienst, Akku, eigenes Firebase-Projekt
- [Mehrere Geräte](docs/mehrgeraete.md) – ein Konto auf mehreren Handys und Tablets
- [Verbundene Netze](docs/netze.md) – WhatsApp, Signal, Matrix & Co. über eine eigene Bridge:
  Koppeln, Logins, Netz-Chats, Medien, Status; Anrufe über die Bridge in [call-link.md](docs/call-link.md),
  Communitys in [communities.md](docs/communities.md), „Einmal ansehen“ senden in [viewonce-send.md](docs/viewonce-send.md)
- [Bauen und testen](docs/bauen.md) – Varianten, Signatur, Versionen, Nightly (CI), Tests,
  Demodaten und Bildschirmfotos
- [Grenzen und Hinweise](docs/grenzen.md) – was MeshUp nicht kann und wer welche Metadaten sieht
- [Projektaufbau](docs/projektaufbau.md) – wo im Repo was liegt
- [MeshUp am Computer](desktop/README.md) – der Desktop-Client: Download, Starten, Updates, Anrufe,
  Protokoll und Verbindung zum Handy
- [Mesh-Node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md) – der Server für Tunnel, Verzeichnis, Postfach und FCM-Weckrufe: Betrieb
  und Protokoll
- [Landingpage](https://git.3dns.eu/dom1nic/meshup_landing/src/branch/main/README.md) – meshup.3xd.eu: Aufbau, Bildschirmfotos, Server und Bereitstellung

## Lizenz

MeshUp ist Open Source unter der [GNU Affero General Public License 3.0](LICENSE) (oder einer späteren
Version, `AGPL-3.0-or-later`). Jeder darf den Code lesen, verändern, selbst bauen und weitergeben. Wer eine
veränderte Fassung weitergibt oder als Dienst im Netz betreibt – etwa einen eigenen Mesh-Node –, muss den geänderten
Quellcode ebenfalls unter der AGPL veröffentlichen. Andere Lizenzbedingungen, etwa für ein geschlossenes Produkt,
auf Anfrage (Kontakt siehe [Impressum](https://meshup.3xd.eu/impressum.html)).

Copyright © 2026 Dominic Schubert

Fremde Bibliotheken behalten ihre eigenen Lizenzen. Die Schriften des Status-Editors stehen unter der SIL Open Font License
(`docs/lizenzen/schriften.txt`).
