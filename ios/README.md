# MeshUp für iOS

Eigenständiger iOS-Client in Swift und SwiftUI – mit eigener Identität, ohne WebView und ohne Umweg über das Handy. Er
spricht das MeshUp-Protokoll der Android-App (Noise, Umschläge, CBOR wie kotlinx, Mesh-Node, Postfach) und chattet mit ihr
Ende-zu-Ende-verschlüsselt. Stand: Einzelchats mit Text, Fotos und allem rund um Nachrichten, Gruppen, Broadcast-Listen,
Communitys, Status und Feed, Benachrichtigungen und Push. Zurück zur [README](../README.md); wie das Protokoll
funktioniert, steht unter [So funktioniert es](../docs/so-funktioniert-es.md) und in [relay/README.md](../relay/README.md).

**Inhalt:** [Stand](#stand) · [Grenzen von iOS](#grenzen-von-ios) ·
[Zusammenspiel mit Android](#zusammenspiel-mit-android) · [Aufbau](#aufbau) · [Bauen und starten](#bauen-und-starten) ·
[Ausprobieren ohne zweites Gerät](#ausprobieren-ohne-zweites-gerät) · [Tests](#tests) · [Annahmen](#annahmen)

## Stand

Maßstab ist [Funktionen](../docs/funktionen.md). „Android“ = gegen die echte Android-App im Emulator geprüft
(`AndroidInteropTests`, `tools/android-ui-interop.js`), „JS“ = gegen die Gegenstelle aus `relay/src/mesh` bzw. im Simulator.

| Bereich | Stand | Geprüft |
|---|---|---|
| Einrichtung, Identität im Schlüsselbund, Kontaktkarte als QR und Link (`meshup://add?…`), Kontaktanfragen, Blockieren | fertig | Android |
| Einzelchat mit Text, Haken bis „gelesen“, Postfach in beide Richtungen, Zustellweg mit Quittung | fertig | Android |
| Antworten, Reaktionen, Bearbeiten, Löschen für alle/für mich, Weiterleiten, Umfragen (samt Ende), Anpinnen, selbstlöschende Nachrichten | fertig | Android (iOS → App, Bildschirmfoto); App → iOS nur Text steuerbar |
| Linkvorschau (vom Absender, LinkPresentation), Threads (anzeigen, im Thread antworten), Erwähnungen (Format) | fertig | Vektoren, JS |
| Suche, Anheften/Archiv/Stumm, Entwürfe, Senden planen | fertig (nur auf dem Gerät) | Simulator, Speichertests |
| Fotos senden und empfangen (JPEG ≤ 1600 px, ≤ 350 KiB wie die App) | fertig | Vektoren |
| Videos, Alben, Sprachnachrichten, Dateien/P2P, Musik, Sticker | offen | – |
| Gruppen: signierte Stände (Format 1–4), Admins und Moderatoren, Einladungslink (`meshup://join?…`), Beitritt (auch anonym mit eigenem Pseudonym je Gruppe), Verlassen, nur Admins senden, wer anpinnen darf, Gruppenbild und -banner (mit Zuschneiden), Haken je Mitglied, Nachrichten vor dem Stand, Mitglied antippen (Gruppeninfo, Name über der Blase, Erwähnung): Kontakt-Info bzw. „Kontaktanfrage senden“ mit der Gruppe als Herkunft, Mitgliedersuche ab 15 Mitgliedern (ohne Akzente) | fertig (ohne Gruppenanrufe) | Vektoren, Regeltests der App, mehrere Kerne, Simulator |
| Sammel-Ablage (`FEATURE_SHARED_CONTENT`): was an mehrere geht (Gruppen- und Ankündigungsnachrichten, Steuerinhalte in Gruppen, Gruppen- und Community-Stände), liegt einmal als Blob am Node, je Empfänger ein kleiner Verweis (`mbox-fan`); Empfang mit Blob, Zustellweg und Quittung für den ersetzten Umschlag | fertig (ohne Feed und Status; nur im Speicher) | Vektoren der App und des Nodes, Regeltests der App, mehrere Kerne, Ende-zu-Ende gegen Node und JS |
| Broadcast-Listen: bis 256 Empfänger, Original in der Liste und Kopie mit eigener ID je Empfänger (`bc_id`), schwächster Status, Bearbeiten und „Für alle löschen“ für alle Kopien, Name „N Empfänger“; alle Medien des Einzelchats (Fotos und Videos als Album, Dokumente, Sprachnachrichten, Standort, Kontakt, Termin, Videonotiz, „Einmal ansehen“ – ohne Live-Standort und Umfragen, wie die App), Medien nur einmal gespeichert, Empfängersuche, Megafon an der Kopie im Einzelchat | fertig (nur auf diesem Gerät, wie die App) | Kerntests (drei Kerne), Simulator (Empfängersuche) |
| MeshUp-Communitys: Ankündigungsgruppe, Gruppen anlegen bzw. verknüpfen, Link (`meshup://community?…`), Einladungen (annehmen, ablehnen, zurückziehen), Beitritt per Link, Einladung oder Nachweis, Admins, Mitglieder entfernen und sperren, Verlassen, Auflösen, Reaktionen und Stimmen in Ankündigungen nur an die Admins (Zählstand, „N weitere Mitglieder“); Reiter mit einer Karte je Community (Ankündigungen, bis zu drei Gruppen, „Alle ansehen“), Suche ohne Akzente samt „Nachrichten in Communitys“, Chips „Alle“/„Ungelesen“, Aufgelöste am Ende; „Gruppen suchen“ ab 8 Einträgen, Mitglied antippen (Nachricht, Info), Bild zuschneiden und groß ansehen | fertig (ohne Abgleich eigener Geräte, Benachrichtigung bei Einladungen) | Vektoren, Regeltests, mehrere Kerne, Simulator |
| Feed: Beiträge mit Fotos (auf Wunsch in voller Qualität als Datei), Videos und GIFs, Umfragen samt „Stimmen ansehen“, Linkvorschau mit Bild und Beschreibung, geplante Beiträge, Entwurf, Erwähnungen (Vorschläge nach „@“ in Beitrag und Kommentar, antippbar, bleiben beim Bearbeiten), Folgen samt Anfragen, Feed-Einstellungen (wer folgen darf, Kontakten automatisch folgen, wie lange Beiträge anderer bleiben, Medien, Benachrichtigungen je Art), Reaktionen mit Zahl je Emoji, Kommentare und Antworten, Teilen im Feed, „In Chat teilen“ (Karte im Chat öffnet den Beitrag), „Im Feed posten“ aus dem Chat, Feed im Kontaktprofil, Blockieren aus dem Beitrag, Bearbeiten, Löschen, Hashtags, „Folge mir“-Link (f=1), Feed in „Speicher verwalten“ | fertig (ohne Video zuschneiden, geplante Beiträge bearbeiten, Abgleich eigener Geräte) | Vektoren, Regeltests der App, mehrere Kerne, Simulator (`FeedUITests`: Beitrag, Entwurf, Teilen, Einstellungen, Speicher) |
| Benachrichtigungen mit Direktantwort, Hintergrundabruf (`BGAppRefreshTask`) | fertig | Simulator (Bau), Ereignisse im Kern |
| APNs-Push über den Mesh-Node (`relay/src/apns.js`) | fertig, wartet auf Apple-Schlüssel | Node-Tests, Ende-zu-Ende mit Apple-Ersatz |
| Notification Service Extension, Share Extension | offen (brauchen App Group, also ein Apple-Team) | – |
| Profilbild, Banner und Info mit Sichtbarkeit (Alle/Kontakte/Niemand), Kontaktinfo | fertig | Vektoren, Kerntests, Oberfläche nur gebaut |
| Status (Text, Foto; Video nur Vorschaubild): Angesehen von, Likes, Antworten, Teilen in Chats, Stumm, Status-Datenschutz, Erwähnungen | fertig | Vektoren, Kerntests, Oberfläche nur gebaut |
| Anrufe 1:1: Sprache und Video (H.264), Wechsel zu Video, Wiederaufbau nach Abriss, CallKit, VoIP-Push über den Node, Anrufliste und Einträge im Chat | fertig | Vektoren, Kerntests (zwei Swift-Clients über den Node, VoIP-Push mit Apple-Ersatz), Node-Tests, Oberfläche im Simulator ohne Gegenstelle |
| Funkgerät (Push-to-Talk) in Einzelchats, Aufnahme als Funk-Sprachnachricht | fertig | Vektoren, Kerntests (zwei Swift-Clients) |
| Notruf: Notfallkontakte, Standort, Antworten, Baken in der Nähe (WLAN) | fertig | Vektoren, Kerntests |
| Gruppenanrufe, Funkgerät in Gruppen | offen (braucht Gruppen) | – |
| App-Sperre (Face ID/Code) | fertig | Simulator (Bau) |
| Datenschutz (zuletzt online/online, Lesebestätigungen, Tippen, Blockierte), Chat-Sperre (Face ID, Geheimcode), Speicher verwalten | fertig | Vektoren (Geheimcode), Kerntests, Oberfläche nur gebaut |
| Chat exportieren (Text bzw. ZIP wie die App, Teilen oder Dateien) | fertig | Vektoren (Text, Namen, ZIP) |
| Backup im Format der App (Dateien, iCloud Drive, Teilen), Wiederherstellen in der Einrichtung – auch aus Android-Backups | fertig | Vektoren in beide Richtungen, Room-Schema 59, Oberfläche nur gebaut |
| Kontakte finden (Argon2id, Verzeichnis der Nodes, Adressbuch) | fertig | Vektoren, Ende-zu-Ende gegen den Node |
| Mehrere Geräte: Gerätelisten von Kontakten prüfen, deren Zweitgeräte (über ihr Hauptgerät) | teilweise – eigene Geräte koppeln offen | Vektoren (Listen, `md`, `mdd`, `devices`) |
| NFC | offen | – |
| Desktop-Kopplung | nicht für iOS (siehe [Grenzen](#grenzen-von-ios)) | – |
| Widgets (Chat, Chats, Kontakte; Start- und Sperrbildschirm), Kurzbefehle und Siri (App Intents), Vorschläge im Teilen-Menü, Mitteilungen als Unterhaltung (Communication Notifications) | fertig | Kerntests (Schnappschuss), Oberfläche nur gebaut |
| Teilen an Chats (bis 30 Teile, Vorschlag aus dem Teilen-Menü vorgewählt, Zeile „Mein Status“), „Als Status teilen“ (Text, Fotos), Teilen aus MeshUp heraus | fertig | nur gebaut |
| Verbundene Netze über die eigene Bridge: Kopplung (Link, QR-Code, `meshup://bridge?…`), Konten und Anmeldung (Eingaben, Code, QR-Code, Cookie-Login), Netz-Chats mit Medien, Mitgliedern, Lesemarken, Online-Status, Einladungen (auch WhatsApp-Communitys), Umfragen, Blockieren | fertig (ohne Anrufe, Netz-Status, Community-Ansicht, Suche und neuer Chat im Netz) | alle net-*-Vektoren byte-genau, Kerntests mit nachgebildeter Bridge, Oberfläche nur gebaut |
| Bluetooth LE (L2CAP wie die App; iPhone wählt Android an, iPhones finden sich über ein GATT-Merkmal) | fertig, nur im Vordergrund | Regeltests, nur gebaut (Simulator ohne Bluetooth) |
| WLAN (Bonjour `_meshup._tcp`, TCP 47474) | fertig | Listener gegen JS, Bonjour nur gebaut |

Inhalte, die iOS noch nicht kennt (Sprachnachricht, Datei, Standort …), zeigt es als Hinweis „in dieser Version noch
nicht unterstützt“ bzw. verwirft sie still wie ältere App-Versionen – der Umschlag wird trotzdem quittiert.

## Grenzen von iOS

- **Kein Dauer-Hintergrund.** iOS hält Verbindungen nicht offen, wenn die App nicht vorn ist. Beim Wechsel in den Hintergrund
  legt die App alles Wartende im Postfach der Empfänger ab (iOS gibt dafür rund 30 s), der Hintergrundabruf
  (`BGAppRefreshTask`, wann genau entscheidet iOS) holt das eigene Postfach und schickt Geplantes.
- **Wecken nur über APNs.** Mit APNs am eigenen Node (`relay/src/apns.js`) nennt die App ihre Push-Adresse beim Einrichten
  des Postfachs und im Profil; der Node bzw. die Kontakte wecken darüber. iOS zeigt dann eine Benachrichtigung „Neue
  Nachricht“ ohne Inhalt (der Node kennt keinen); antippen öffnet die App, die abholt. Eine Notification Service Extension, die
  schon vorher abholt und den Text zeigt, bräuchte eine App Group (Schlüsselbund und Datenbank teilen) – also ein Apple-Team.
- **Bluetooth nur im Vordergrund.** Das iPhone sucht den MeshUp-Dienst (`6d657368-7570-4c32-8000-…`), liest Kurz-ID und
  L2CAP-PSM aus den Service-Daten der Android-App und öffnet einen L2CAP-Kanal, darin dieselbe Geräteverbindung (Noise) wie
  über WLAN. iOS kann keine Service-Daten werben: Android-Geräte wählen ein iPhone deshalb nicht an – es wählt immer das
  iPhone. Zwei iPhones finden sich über ein lesbares GATT-Merkmal (`…-8001-…`, gleiches Format). Ohne die Hintergrundmodi
  `bluetooth-central`/`bluetooth-peripheral` (bewusst nicht gesetzt: ohne laufende Verbindungen, Lebenszeichen und Postfach im
  Hintergrund brächten sie nur Werbung ins „Overflow“-Feld, die Android nicht sieht, und eine Begründung für die App-Prüfung)
  ruhen Suche, Werbung und Kanäle, sobald die App nicht vorn ist; offene Kanäle reißen dann nach spätestens 75 s ab. Ein
  Mesh wie auf Android (weiterreichen im Hintergrund) geht damit nicht.
- **WLAN** braucht die Freigabe für das lokale Netz (`NSLocalNetworkUsageDescription`, `NSBonjourServices`) und läuft nur im
  Vordergrund.
- **Desktop und Browser:** MeshUp am Computer spiegelt ein Handy, das als Gegenstelle ständig erreichbar sein muss (LAN bzw.
  Tunnel über den Node, dazu das ganze Desktop-Protokoll aus `desktop/`). iOS hält im Hintergrund weder Listener noch
  Verbindungen offen – das iPhone wäre nur bei offener App erreichbar. Darum gibt es die Desktop-Kopplung für iOS nicht.
- **Mehrere Geräte:** Das iPhone ist immer das einzige Gerät seines Kontos und nennt im Hello kein `FEATURE_MULTI_DEVICE`;
  die App erreicht es darum wie eine ältere Version, Zweitgeräte von Kontakten schreiben über ihr Hauptgerät. Gerätelisten
  von Kontakten prüft und speichert der Kern (`Devices/`). Offen: eigene Geräte koppeln (PAIR, Schnappschuss), Listen
  signieren, die Hülle je Gerät (`md`) und der Abgleich der eigenen Geräte.
- **Anrufe** klingeln bei geschlossener App nur per VoIP-Push des eigenen Nodes (`relay/src/callwake.js`) – und nur, wenn der
  Anrufer über denselben Node geht. Der Weckruf des Anrufers an die Push-Adresse erscheint zusätzlich als „Neue Nachricht“.
- **Funkgerät** spielt nur bei offenem Chat im Vordergrund; „Im Hintergrund hören“ der App gibt es nicht (iOS hält die
  Verbindungen nicht offen). Was man nicht live hört, kommt als Funk-Sprachnachricht.
- **Notruf:** Baken in der Nähe nur über WLAN (kein Bluetooth-Mesh); der Alarm ist eine normale Benachrichtigung – Ton trotz
  Stummschaltung (kritische Hinweise) bräuchte eine eigene Berechtigung von Apple.
- **Schlüsselbund:** Die Identität überlebt das Löschen der App (so verhält sich iOS). Nach dem Neuinstallieren gilt derselbe
  Schlüssel – Chats und Kontakte sind weg, die App fragt erneut nach dem Namen.

### Was für Push nötig ist (Apple-Konto)

1. Im Apple-Entwicklerkonto die App-ID `eu.threedns.meshup.ios` mit „Push Notifications“ anlegen und unter „Keys“ einen
   APNs-Schlüssel (`.p8`) erzeugen; Key-ID und Team-ID notieren.
2. In Xcode unter „Signing & Capabilities“ das Team wählen (`DEVELOPMENT_TEAM` in `project.yml`, dann `xcodegen generate`);
   `MeshUp/MeshUp.entitlements` enthält schon `aps-environment` (development – für TestFlight/App Store setzt Xcode beim Export
   production).
3. Am Mesh-Node `--apns-port`, `--apns-hosts`, `--apns-key`, `--apns-team`, `--apns-key-id` setzen (Xcode-Builds:
   `--apns-sandbox on`) und in Caddy `/apns/*` weiterreichen – siehe [relay/README.md](../relay/README.md#apns-weckrufe-iphone).
   Ohne diese Angaben läuft alles wie bisher, nur ohne Wecken.
4. Anrufe (VoIP-Push über PushKit) brauchen nichts weiter: derselbe Schlüssel, Topic `eu.threedns.meshup.ios.voip`,
   Hintergrundmodus `voip` steht schon in `project.yml`.

## Zusammenspiel mit Android

| Schicht | Was der iOS-Client tut |
|---|---|
| Verbindung | `MSHU` 0x01, Noise_XX mit Prolog `MeshUp-link/1`, Hello `{name, relay: false, features: 16288}` mit Info bzw. `aboutHidden` und Prüfsummen der Profilbilder – `FEATURE_NETWORKS` (32) und `FEATURE_NET_BATCH` (128) (net-* der eigenen Bridge, gebündelte Schnappschüsse), `FEATURE_GROUP_SIGNATURES` (256), `FEATURE_COMMUNITIES` (512), `FEATURE_COMMUNITY_INVITES` (1024), `FEATURE_SHARED_CONTENT` (2048, Sammel-Ablage), `FEATURE_ANNOUNCE_TALLY` (4096, Reaktionen und Stimmen in Ankündigungsgruppen nur an die Admins) und `FEATURE_FEEDS` (8192). Sonst behandelt die App ihn wie eine ältere Version und schickt nur, was jede versteht. Die Merkmale der Gegenstellen merkt sich der Kern (`peerFeatures`). Über WLAN, Bluetooth (L2CAP) und Mesh-Node gleich |
| Frames | PING/PONG, ENVELOPE, INVENTORY → WANT (nur eigene), DONE, PROFILE_REQUEST/PROFILE (beantwortet höchstens alle 30 s; fragt selbst, wenn die Bild-Prüfsummen im Hello neu sind), PRESENCE, TYPING, Datei-Frames 0x50–0x53, Frames der eigenen Bridge 0x32–0x34; ABOUT als Antwortender (je nach Sichtbarkeit); Anrufe CALL_SIGNAL/CALL_AUDIO/CALL_VIDEO (0x40–0x42, ADPCM 16 kHz, H.264 mit 18-Byte-Kopf), Funkgerät 0x43/0x44, Notruf-Bake 0x60 (nur WLAN und Bluetooth). Unbekannte Frames ignoriert er, ohne zu trennen |
| Umschläge | Noise_X an den Empfängerschlüssel, Kopf als Prolog, Auffüllen auf 128 Byte, ID aus dem Inhalt, Quittungsgeheimnis; zufälliger Start-Hop 0–3; 14 Tage gültig |
| Inhalte | `msg` (Text, Foto, Medien, Antwort, Thread, Weitergeleitet, Linkvorschau, Umfrage, Erwähnungen, selbstlöschend, Status-Antwort, geteilter Status), `read`, `profile` (mit Profilbild, Banner, Info, `nodes`, `mailboxes`, `pushEndpoint`), `story`, `story-view`, `story-delete` (nur direkt, nie ins Postfach), `opened`, `loc`, `loc-answer`, `nodes`, `route`, `seen`, `delete`, `edit`, `react`, `vote`, `poll-close`, `timer`, `pin`, `link`, `md` (nur auspacken), `shared` (nur aus dem Postfach, mit Blob), `sos`, `sos-reply`, Gruppen: `group`, `groupmod`, `join` (auch mit Community-Nachweis bzw. Einladung), `join-rejected`, `leave` und die Gruppenvarianten der Inhalte; Communitys: `community`, `community-invite-answer`, `msg` mit `communityInvite`, `tally` (Zählstand einer Ankündigung) und `msg` mit `tally`; Feed: `feed-post`, `-follow`, `-followed`, `-like`, `-vote`, `-poll-end`, `-delete`, `-edit`, `-own`, `-stats`; CBOR genau wie kotlinx (Maps unbestimmter Länge, Standardwerte fehlen, Medien als Zahlenliste). Unbekannte Inhalte: still verwerfen, quittieren |
| Mesh-Node | `MSHR` 0x01/0x02, Prolog `MeshUp-relay/1`, `gate`, `watch`, `connect`/`ready`/`incoming`/`decline`, `ping`; Postfach `mbox-open/fetch/ack/put`, Sammel-Ablage `mbox-fan` (nur bei Nodes mit `mbox.fan` im Handshake, sonst einzeln wie bisher), Blob am `mbox-item` |
| Postfach | Kennung, Schlüssel, Label und Token per HMAC-SHA256 wie `MailboxKeys` (gemeinsamer Vektor mit App und Node); eigene Hinweise mit `shared: true` (nimmt Sammel-Ablagen an), einmal neu gemeldet (Fingerabdruck mit `shared;`) |
| Sammel-Ablage | Blob = ChaCha20-Poly1305 mit Zufallsschlüssel, Nonce 0, AD `MeshUp-shared/1`; Blob-ID = SHA-256[0..16) (gemeinsamer Vektor mit App und Node); je Empfänger ein Umschlag mit `shared` (Blob-ID, Schlüssel, Größe, `replaces` + `ack` des gewöhnlichen Umschlags). Der gewöhnliche bleibt beim Absender, geht 10 Minuten nicht über Tunnel am Node und fällt mit der Quittung aus dem Zustellweg weg; kommt er doch noch, nur DONE. Nie von bzw. an Pseudonyme |

## Aufbau

```
ios/
  project.yml                 XcodeGen-Beschreibung; MeshUp.xcodeproj ist daraus erzeugt und liegt mit im Repo
  MeshUp.xcodeproj/           App und UI-Tests, hängt lokal von MeshUpCore ab
  MeshUp/                     App (SwiftUI): AppModel, Views (Einrichtung, Chatliste, Chat, Kontakt hinzufügen mit QR,
                              Sicherheitsnummer, Einstellungen), Resources (Symbol, Farben, String Catalogs de/en), Info.plist;
                              Intents/ (Widget-Schnappschuss, Kurzbefehle, Vorschläge, Teilen aus MeshUp), Networks/ (verbundene
                              Netze), Bluetooth/ (Einstellung)
  Widgets/                    Widget-Erweiterung (WidgetKit, eigener String Catalog)
  ShareStatus/                Teilen-Erweiterung „Als Status teilen“ (und ShareAdditions für beide Teilen-Erweiterungen)
                              Sicherheitsnummer, Einstellungen), Resources (Symbol, Farben, String Catalogs de/en), Info.plist
    Social/, Views/Social/    FeedModel und CommunityModel, Oberflächen für Broadcast-Listen, Feed und Communitys
  MeshUpUITests/              UI-Tests im Simulator (Einrichtung, Kontaktkarte, Chat mit der Demo-Gegenstelle)
  MeshUpCore/                 Swift Package – der Kern, auf dem Mac mit `swift test` prüfbar
    Sources/MeshUpCore/
      Crypto/                 CryptoKit-Bausteine, Noise (XX, X), Ed25519-Rechnung und XEdDSA, Sicherheitsnummer
      Protocol/               CBOR wie kotlinx, Payload, Hello und Signale, Umschlag, Kontaktkarte, Node-Adressen, Postfach-Schlüssel
      Link/                   Bytestrom (Network.framework), SecureLink
      Transport/              Steuerverbindung und Tunnel zum Mesh-Node, WLAN (Bonjour), Bluetooth LE (L2CAP)
      Networks/               verbundene Netze: net-*-Inhalte, Speicher, Kopplung, Ereignisse, Cookie-Login-Regeln
      Engine/                 MeshEngine (Verbindungen, Umschläge, Quittungen), Mailbox (Postfach)
      Storage/                SQLite (Kontakte, Nachrichten, Umschläge, Grabsteine), Schlüsselbund, Identität
      Messenger.swift         Logik der Einzelchats (wie ChatRepository, IncomingHandler, Outbox der App)
      Groups/                 Gruppen: signierte Stände, Regeln, Beitritt, Moderation
      Broadcast/              Broadcast-Listen (Broadcasts.kt)
      Community/              Communitys (MeshCommunities.kt, CommunityInvites.kt), Zählstände (Tallies.kt), Merkmale, Hinweise
      Feeds/                  Feed (Feeds.kt): Inhalte, Signaturen, Regeln, Zeitleiste
      Fan/                    Sammel-Ablage (SharedContent.kt, FanStore, FanPlan, MailboxRules): Blob, Verweis, Ablage, Empfang
    Tests/MeshUpCoreTests/    Vektor-, Speicher- und Ende-zu-Ende-Tests; Vectors/kotlin-extra.json
    Tests/Interop/peer.js     Gegenstelle für die Ende-zu-Ende-Tests: lokaler Mesh-Node + Gerät mit relay/src/mesh
  tools/demo-peer.js          lokaler Mesh-Node mit einer Gegenstelle zum Ausprobieren im Simulator
  tools/android-ui-interop.js iOS-Simulator ↔ Android-Emulator über die Oberflächen beider Apps, mit Bildschirmfotos
  tools/vectors/gen.sh        erzeugt Vectors/*.json über die Tests in app/src/test/…/meshup/ios/ der Android-App
```

Keine Fremdabhängigkeiten: CryptoKit (X25519, ChaCha20-Poly1305, SHA-2, HMAC, Ed25519-Prüfung), Network.framework und SQLite
bringt das System mit. Nur das Signieren mit XEdDSA rechnet der Kern selbst (CryptoKit kann nicht mit einem gegebenen
Skalar signieren) – nach TweetNaCl, gemeinfrei, gegen die Vektoren der App geprüft. Im MVP wird damit noch nichts signiert.

## Bauen und starten

Voraussetzungen: Xcode 26 oder neuer (gebaut mit Xcode 27.1), iOS 17 auf dem Gerät; für die Ende-zu-Ende-Tests Node.js ≥ 22.

```bash
cd ios/MeshUpCore && swift test                    # Kern: Vektoren, Speicher, Ende-zu-Ende gegen lokalen Mesh-Node
cd ios && xcodebuild -project MeshUp.xcodeproj -scheme MeshUp \
  -destination 'platform=iOS Simulator,name=iPhone 17' build   # App für den Simulator
cd ios && xcodegen generate                        # Projekt neu erzeugen (nur nach Änderungen an project.yml oder Dateien)
```

Oder `ios/MeshUp.xcodeproj` in Xcode öffnen und starten. Für ein echtes Gerät in Xcode unter „Signing & Capabilities“ ein
Team wählen; die Bundle-ID ist `eu.threedns.meshup.ios`. Der Standard-Node ist `mesh-node1.3xd.eu:47480` (in den
Einstellungen änderbar).

## Ausprobieren ohne zweites Gerät

`tools/demo-peer.js` startet einen Mesh-Node mit Postfach auf `127.0.0.1` und eine Gegenstelle „Anna“, die wie die App spricht
(Protokoll aus `relay/src/mesh`): Sie nimmt Tunnel an, begrüßt jeden neuen Kontakt, bestätigt das Lesen und antwortet.

```bash
node ios/tools/demo-peer.js --port 47499          # gibt den Einladungslink aus
xcrun simctl launch booted eu.threedns.meshup.ios -MeshUpNode 127.0.0.1:47499 -MeshUpAllowLocalNodes YES
```

Dann in der App „Kontakt hinzufügen“ → „Scannen“ → Link einfügen. `-MeshUpNode` und `-MeshUpAllowLocalNodes` wertet nur der
Debug-Build aus; ohne sie verbindet sich die App mit dem eingestellten Node. `-MeshUpResetForTesting YES` (ebenfalls nur
Debug) löscht beim Start Identität und Datenbank – für die UI-Tests.

## Tests

- **Vektoren** (`CryptoVectorTests`, `ProtocolVectorTests`): gegen `relay/test/vectors/kotlin.json` (erzeugt von
  `GatewayVectorsTest.kt` der App), `relay/test/noise_xx_vector.json` (cacophony) und `Vectors/kotlin-extra.json` – Noise XX
  und X, XEdDSA (Signieren und Prüfen), Umschläge, Inhalte und Hello Byte für Byte, SecureLink samt Drahtformat,
  Sicherheitsnummer, Kontaktkarten, Postfach-Schlüssel. Die Dateien unter `Vectors/` schreiben
  die Tests in `app/src/test/java/eu/threedns/meshup/ios/` der Android-App (echtes kotlinx-serialization-cbor, benannte
  Argumente); ohne `MESHUP_WRITE_VECTORS` vergleichen sie nur, so schlägt die Android-CI an, wenn sich ein Format ändert.
  Neu erzeugen mit `tools/vectors/gen.sh`, danach `swift test`. `kotlin-extra.json`: Profil mit Nodes und Postfach,
  Node-Hinweis, Zustellweg, „zuletzt online“, Info, das Hello dieses Clients, Sicherheitsnummern und Kontaktkarten (auch
  „Folge mir“, f=1). Neue Bereiche bekommen eine eigene Datei samt eigenem Test (`IosVectors.check`), etwa `kotlin-status.json`
  (`IosStatusVectorsTest`: Status als Text, Foto und Video, Angesehen/Like, Löschen, Antwort und geteilter Status, Profil,
  Hello und LinkProfile mit Bildern, ABOUT).
- **Ende-zu-Ende** (`RelayInteropTests`): startet per Node.js einen Mesh-Node aus `relay/src` mit Postfach auf einem freien
  lokalen Port und eine Gegenstelle mit dem JavaScript-Protokoll (`Tests/Interop/peer.js`). Geprüft: Kontakt per Karte mit
  Vorstellung durch den Tunnel, Nachrichten in beide Richtungen mit DONE, ✓✓ und gelesen, Postfach der Gegenstelle (Swift
  legt ab, sie holt ab und meldet den Zustellweg über Swifts Postfach zurück), Swifts Postfach (abholen bei `mbox-new`,
  Zustellweg ins Postfach der Gegenstelle), zwei Swift-Clients samt Neustart des Empfängers, der WLAN-Listener (direkte
  TCP-Verbindung ohne Bonjour). Ohne Node.js werden diese Tests übersprungen. Nie gegen einen öffentlichen Node.
- **Gegen die Android-App** (`AndroidInteropTests`, nur mit `MESHUP_ANDROID_SERIAL=emulator-…`): Debug-APK im Emulator,
  gesteuert über ihren Test-Empfänger (`GroupTestReceiver`, `adb shell am broadcast`), Mesh-Node aus `relay/` auf diesem
  Rechner. Kontakt in beide Richtungen, Text hin und zurück, ✓✓ und „gelesen“ beidseitig, Postfach in beide Richtungen bei
  gestoppter Gegenseite; Antwort, Reaktion, Bearbeiten, Löschen für alle, Umfrage mit Stimme, Anpinnen, Timer.
  Der Node lauscht auf 127.0.0.1, der Emulator erreicht ihn als `10.0.2.2`; unter diesem Namen kennen ihn beide Apps (Loopback
  nähmen sie in Postfach-Hinweisen nicht an), der iOS-Kern wählt ihn über 127.0.0.1 (`nodeAliases`, in der App
  `-MeshUpNodeAlias 10.0.2.2:47620=127.0.0.1:47620`, nur Debug). Mit der Oberfläche beider Apps und Bildschirmfotos:
  `SERIAL=emulator-5580 node ios/tools/android-ui-interop.js <ordner>`.
- **Anrufe, Funkgerät, Notruf** (`CallVectorTests` gegen `Vectors/kotlin-calls.json` aus `IosCallVectorsTest.kt`,
  `CallPrimitiveTests`, `SosFloodTests`, `CallInteropTests`): Signale, ADPCM, Video-Pakete, Funk und Baken Byte für Byte; zwei
  Swift-Clients über einen lokalen Node rufen sich an (Ton in beide Richtungen, Wechsel zu Video samt Bild, Ablehnen, Besetzt,
  Verpasst, Abriss und neuer Weg), wecken ein abwesendes iPhone per VoIP-Push (Apple ersetzt), funken (live, belegt,
  Sprachnachricht still als gehört) und schicken einen Notruf samt Antwort und Ende.
- **Push** (`testMailboxWakesViaApns`): Node mit APNs-Gateway, Apple durch einen HTTP/2-Server ersetzt – Push-Adresse aus
  `wake.apns`, im Profil und beim Einrichten des Postfachs; Ablage bei abwesendem iOS weckt über APNs.
- **Speicher** (`StoreTests`): Chatliste, Gelesen, Haken nur nach vorn, Umschläge, Grabsteine, Neustart, Schlüsselbund.
- **Gruppen** (`GroupVectorTests`, `Group*RulesTests`, `GroupFormatTests`, `GroupMessengerTests`): Vektoren aus
  `IosGroupVectorsTest.kt` byte-genau (auch das Signieren), die Regeltests der App portiert, mehrere Kerne ohne Netz
  (Anlegen, Haken je Mitglied, Moderation, Beitritt über Link, Austritt); `GroupUITests` legt im Simulator eine Gruppe an.
  Anonym beitreten (`AnonymousRulesTests`, `AnonymousGroupTests`): `InventoryRulesTest` und `CoverRulesTest` der App portiert;
  mehrere Kerne: Beitritt unter dem Pseudonym, Nachrichten in beide Richtungen, Admin und Mitglieder sehen nur das Pseudonym,
  Sperren erneuert den Link, Austritt, anonymer Admin, Zustellung an das Pseudonym über das Inventar einer Verbindung.
- **Verbundene Netze** (`NetVectorTests`, `NetworksMessengerTests`, `NetCookieLoginTests`): alle net-*-Vektoren aus
  `relay/test/vectors/kotlin.json` hin und zurück Byte für Byte (auch NetBatch, Einladungen, Frames 0x32–0x34); ein Kern mit
  nachgebildeter Bridge: Kopplung, Schnappschuss, Chats, Ereignisse, Senden mit Quittung, Bearbeiten, Reaktion, Lesen,
  Stumm/Anheften als Befehl, Kopplung aufheben; die Regeln des Cookie-Logins wie `CookieLogin` der App.
- **Bluetooth** (`BleLinkTests`): Service-Daten wie `BleTransport` der App, Fristen wie `ConnectSchedule`.
- **Broadcast, Feed, Communitys** (`SocialVectorTests`, `BroadcastTests`, `Feed*Tests`, `Community*Tests`, `Tall*Tests`):
  Vektoren aus `IosSocialVectorsTest.kt` (`Vectors/kotlin-social.json`, auch das Signieren), die Regeltests aus `FeedsTest`,
  `FeedExtrasTest`, `FeedAuthTest` und `TalliesTest` portiert; mehrere Kerne ohne Netz: Rundnachricht mit Kopien und Status,
  Folgen mit Anfrage, Beitrag, Like, Kommentar, Umfrage, alle Medien an eine Liste (nur einmal gespeichert, `BroadcastMediaTests`),
  Erwähnungen (Fälle aus `mention_cases.json`, `MentionEditingTests`), Einstellungen, Entwurf, Stimmen, Blockieren, geteilte
  Karten und Speicher (`FeedExtrasTests`); Community anlegen, Gruppe darin, Einladung annehmen bzw. ablehnen,
  Beitritt mit Nachweis, über den Link, Verlassen als letzter Admin, Auflösen; Reaktionen und Stimmen in einer
  Ankündigungsgruppe (nur an die Admins, Zählstand an die Mitglieder, eigene nicht doppelt, Admins mit Namen, Endstand, anonymes
  Mitglied wie bisher). `CommunityUITests` legt im Simulator eine Community mit Gruppe an, zeigt den Link, öffnet die
  Ankündigungen und löst sie auf; `FeedUITests` sucht Empfänger einer Broadcast-Liste, postet mit Entwurf, öffnet „In Chat
  teilen“, kommentiert, stellt den Feed ein und zeigt ihn in „Speicher verwalten“.
- **Sammel-Ablage** (`FanOutTests`, `FanMessengerTests`, `FanInteropTests`): `Vectors/kotlin-shared.json` aus
  `IosSharedVectorsTest.kt` (Payload.Shared, Blob und Verweis, Hinweise mit `shared`) und der Blob-ID-Vektor des Nodes byte-genau,
  die Regeln aus `SharedContentTest` und `FanOutTest` portiert (FanStore, FanPlan, Ergebnisse, Fingerabdruck); mehrere Kerne
  ohne Netz: Gruppennachricht per Blob, Grabstein, ✓✓ über den Zustellweg, falscher Blob, Pseudonyme und Einzelnachrichten wie
  bisher. Ende-zu-Ende gegen den Node aus `relay/src`: Swift schickt eine Gruppennachricht an zwei abwesende Mitglieder (eine
  `mbox-fan`-Anfrage, ein Blob, zwei Einträge) – die JS-Gegenstelle öffnet den Blob und quittiert über den Zustellweg, ein
  zweiter Swift-Client holt nach dem Neustart ab, beide ✓✓; andersherum legt die Gegenstelle wie die App gesammelt bei Swift ab
  (Zustellweg mit Quittung des ersetzten Umschlags, der gewöhnliche danach nur noch DONE).
- **UI** (`MeshUpUITests`): Einrichtung und eigene Kontaktkarte; mit Demo-Node zusätzlich der ganze Chat:

```bash
node ios/tools/demo-peer.js --port 47499 --link-file /tmp/meshup-link.txt &
cd ios && TEST_RUNNER_MESHUP_DEMO_NODE=127.0.0.1:47499 TEST_RUNNER_MESHUP_DEMO_LINK="$(cat /tmp/meshup-link.txt)" \
  xcodebuild -project MeshUp.xcodeproj -scheme MeshUp -destination 'platform=iOS Simulator,name=iPhone 17' test
```

## Annahmen

Was sich aus Code und Doku nicht eindeutig ergab und deshalb angenommen ist (im Code mit „Annahme“ markiert):

- Ein Gerät, das im Hello nur `FEATURE_GROUP_SIGNATURES` nennt (`features` 256), bekommt von der App alles, was ein
  Einzelchat braucht, ohne Mehrgeräte-Hülle – mit `features` 0 an der echten App im Emulator bestätigt, mit 256 aus dem Code
  gelesen (die App nutzt das Merkmal nur für den Hinweis beim Ernennen eines Admins, dass ältere Versionen nicht signieren).
- Ohne APNs am Node richtet die App ihr Postfach ohne Push-Adresse ein; der Node meldet Absendern dann `wake: false` – geweckt
  wird niemand, abgeholt beim nächsten Öffnen bzw. Hintergrundabruf.
- „Zuletzt online“ teilt der Client nicht (Presence ohne `lastActiveAgoMs`), Lesebestätigungen schickt er immer.
- Gruppennachrichten von Nicht-Mitgliedern werden verworfen und quittiert; kommt eine Nachricht vor dem Gruppenstand, wartet sie
  (höchstens 14 Tage) und erscheint, sobald der Stand den Absender als Mitglied bestätigt.
- Gruppen: Stände, die das Zweitgerät eines Admins signiert hat, nimmt iOS nicht an (es kennt keine Gerätelisten); ohne
  Admin-Signatur gilt dann der bisherige Stand, bis ein Admin selbst einen schickt.
- Anonyme Mitgliedschaft (Migration `groups-2-pseudonyms`): je Gruppe ein eigenes Schlüsselpaar, der private Schlüssel mit
  einem aus der Identität abgeleiteten Schlüssel versiegelt. Umschläge vom Pseudonym gehen nie ins Postfach; die Verbindung
  läuft immer mit der Hauptidentität, Umschläge an Pseudonyme werden im Inventar angeboten und zur Tarnung mit fremden
  angefordert (über den Mesh-Node mit den Grenzen der App), quittiert mit Verzögerung. iOS leitet nicht weiter und bietet
  deshalb nur Umschläge an Pseudonyme an. In anonymen Gruppen legt iOS – strenger als die App – keine Kontakte für die
  anderen Mitglieder an; Pseudonym-Chats erscheinen nicht in Widgets, Kurzbefehlen und beim Teilen eines Status.
- Neue Tabellen bzw. Spalten liegen in eigenen Migrationen neben `Store.migrate()`: `broadcast-1` (Spalte `bc_id`, Listen),
  `broadcast-2` (Indizes für Medien der Kopien), `social-peers-1` (Merkmale der Gegenstellen), `feed-1` (Beiträge, Leute,
  Likes, Stimmen), `feed-2` (Video- und Fotodateien), `feed-3` (geplante Beiträge), `community-1` (`cm_communities`,
  `cm_admins`, `cm_groups`, `cm_invites`).
- Broadcast-Listen: Foto und Anhänge einer Rundnachricht (Ton, Vorschaubild, Einmal-Medium) speichert iOS nur einmal beim
  Original, die Kopien finden sie über `bc_id` – auch nachdem die Liste gelöscht ist; die Bytes gehen erst mit der letzten
  Kopie. Eine Datei hat für alle Empfänger ein Manifest und einen Schlüssel (die App legt sie ebenfalls nur einmal ab). „Einmal
  ansehen“ gilt am Original als geöffnet, wenn alle Kopien geöffnet sind. Umfragen, Live-Standort und die Bitte darum gehen
  wie in der App nicht an Listen.
- Feed: Der Entwurf des Composers ist nur Text (wie `feed-draft` der App, ohne Erwähnungen und Medien). Erwähnen lassen sich nur
  Follower – andere fielen beim Posten weg. „Im Feed posten“ steht im Menü einer einzelnen Nachricht (ein Album zählt mit bis
  zu vier Fotos als eine) statt in der Mehrfachauswahl der App; ein Video nur, wenn es ganz geladen ist. „In Chat teilen“ geht
  wie in der App nicht in gesperrte, archivierte, verlassene und Pseudonym-Chats und nicht an Broadcast-Listen, dazu nicht in
  Netz-Chats (dort gibt es keine Karte); die Karte trägt das erste Foto, sonst das Vorschaubild des Videos bzw. das Linkbild. Blockieren aus einem Beitrag legt einen Verfasser,
  der kein Kontakt ist, als blockierten Kontakt an.
- Communitys: Reaktionen und Stimmen in Ankündigungsgruppen wie die App (`Community/Tallies.swift`). Die Platzhalter des
  Zählstands („#t:…“) stehen in den gespeicherten Reaktionen bzw. Stimmen der Nachricht (ohne Migration); das Entprellen beim
  Verfasser liegt nur im Speicher – ein geplanter Stand geht mit einem Neustart verloren, die nächste Reaktion bringt ihn. iOS
  verteilt immer als Hauptgerät (keine weiteren eigenen Geräte). Die Details öffnen sich über das Kontextmenü der Nachricht
  („Reaktionen“, „Stimmen ansehen“). Einladungen erscheinen nur im Reiter „Communitys“ (ohne Benachrichtigung); eigene weitere
  Geräte gleicht iOS nicht ab.
- Sammel-Ablage: gesammelt abgelegt werden Gruppen- und Ankündigungsnachrichten, Reaktionen und Stimmen von Admins, Zählstände
  der Ankündigungen, Steuerinhalte in Gruppen, Gruppenstände (ohne die für Admins, Moderatoren und neue Mitglieder) und
  Community-Stände – Feed und Status nicht. Der Speicher dafür (`FanStore`, 32 MB, höchstens 6 Stunden) liegt wie in der App
  nur im Speicher; nach einem Neustart geht Wartendes einzeln ins Postfach. Den Zustellweg für den ersetzten Umschlag meldet
  iOS bei Einzel- und Gruppennachrichten (die App bei Nachrichten), bei anderen Inhalten nicht – deren gewöhnlicher Umschlag
  wartet beim Absender, bis eine direkte Verbindung ihn mit DONE erledigt.
- Vorschaubilder der Gruppen im Community-Stand rechnet iOS selbst mit ImageIO (mittig quadratisch, 96 px, JPEG bis 4 KiB) –
  nicht byte-gleich mit der App; der Stand trägt Bild und Prüfsumme zusammen, Empfänger prüfen nur, dass beide passen.
