# Projektaufbau

Wo im Repo was liegt. Zurück zur [README](../README.md); die Teilprojekte haben eigene Beschreibungen:
[desktop/README.md](../desktop/README.md), [meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md) und
[meshup_landing](https://git.3dns.eu/dom1nic/meshup_landing/src/branch/main/README.md).

```
app/src/main/java/eu/threedns/meshup/
  crypto/      Noise, Primitive, XEdDSA-Signaturen, Sicherheitsnummer
  mesh/        Engine, Protokoll (Umschlag, Inhalte), SecureLink, Transporte (TCP, BLE, Mesh-Node), Dienst
  delivery/    Zustellweg und „Warum noch nicht zugestellt?“ (Gründe, Wegmeldungen)
  data/        Room-3-Datenbank, Repository, Eingang, Ausgang, Identitäten, Einstellungen, Medien
  files/       P2P-Dateitransfer, Streaming-DataSource, Video-Kompression, Speichern auf dem Gerät
  location/    Standort (LocationManager), OSM-Kacheln, statische Karten, Live-Standort-Dienst
  net/         Linkvorschauen (Abruf und HTML-Parser)
  integrations/  Dienste: 3DNS Music und Wetter (Karten im Status), KI-Assistent (Regeln, Sprachmodell, Sprache)
  call/        Anrufsteuerung, Audio (ADPCM), Anruf-Dienst und -Bildschirm
  radio/       Funkgerät: Kanalvergabe, Ton (Aufnahme/Wiedergabe), Aufnahme als Sprachnachricht
  sos/         Notruf: Flutung, Auslösen/Empfangen, Standort-Dienst, Alarm, Vollbild
  audio/       Audio-Routing, Sprachnachrichten (Aufnahme/Wiedergabe), Näherungssensor
  contact/     Kontaktkarte, Gruppeneinladung, NFC (HCE-Tag + Leser)
  groups/      Signierte Gruppenstände: Gründer in der ID, Ernennungen, Prüfen und Signieren, Annahme-Regeln
  cards/       Kontakte und Termine teilen: vCard und iCalendar lesen und schreiben, Karten im Chat
  discovery/   Kontakte finden: Nummer/E-Mail normalisieren, Argon2id, Verzeichnis der Nodes, Adressbuch
  desktop/     Verbindung zu MeshUp Desktop: Kopplung, Protokoll, Anrufe, verknüpfte Computer
  devices/     Mehrere Geräte: Gerätelisten, Koppeln, Abgleich, Hauptgerät übertragen
  notifications/  Benachrichtigungen, Aktionen, Boot
  push/        Wecken per UnifiedPush oder FCM (Anmeldung, Weckrufe, Prüfung im Schlaf)
  share/       Teilen an MeshUp (Eingang, Zielauswahl, Senden an mehrere), Teilen nach außen, App-Shortcuts
  widget/      Startbildschirm-Widgets (Jetpack Glance) samt Auswahl des Chats
  update/      Update in der App (Nightly-Info, Download mit Prüfung, PackageInstaller-Session)
  backup/      Verschlüsseltes Backup: Containerformat, Inhalt und Wiederherstellen, Planung (JobScheduler)
  export/      Chat exportieren: Textformat wie bei WhatsApp, ZIP mit Medien, Hintergrund und Teilen
  storage/     Speicher verwalten: Größen je Chat, Löschen nur auf diesem Gerät, Zwischenspeicher
  lock/        App-Sperre
  ui/          Compose-Oberfläche (Navigation 3), darin stories/ für Status, Editor und Betrachter
  util/        kleine Hilfen für Texte
desktop/       MeshUp Desktop (Electron) – src/web: dieselbe Oberfläche im Browser, src/shared: Protokoll für beide
docs/          Ausführliche Dokumentation (diese Dateien)
vectors/       Testvektoren, die App, Gateway und iOS-Kern gemeinsam prüfen (vectors/write.sh)
tools/         Mesh-Node für die Tests holen; Bildschirmfotos für die Landingpage: Android-Szenen am Emulator, WebP und screens.json
```

Eigene Repos:

| Repo | Inhalt |
|---|---|
| [meshup_node](https://git.3dns.eu/dom1nic/meshup_node) | Mesh-Node (Go) mit WebSocket-Zugang für den Browser, dazu das Gateway für verbundene Netze (`gateway/`, Node.js) |
| [meshup_ios](https://git.3dns.eu/dom1nic/meshup_ios) | MeshUp für iOS (Swift/SwiftUI): MeshUpCore und die App |
| [meshup_landing](https://git.3dns.eu/dom1nic/meshup_landing) | Landingpage meshup.3xd.eu samt MeshUp im Browser (`web/`, gebaut mit `npm run build:web` in `desktop/`) |
| [meshup_bridge](https://git.3dns.eu/dom1nic/meshup_bridge) | Bridge zu WhatsApp, Signal, Matrix & Co. |
