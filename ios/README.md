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
| Einrichtung, Identität im Schlüsselbund, Kontaktkarte als QR und Link (`meshup://add?…`; per Kamera gescannt oder per NFC vom Android-Handy gelesen = verifiziert), Kontaktanfragen (auch aus einer Gruppe heraus, mit Herkunft beim Empfänger), Sicherheitsnummer per QR-Scan prüfen, Blockieren | fertig | Android; Kontaktanfrage aus der Gruppe Kerntests |
| Einzelchat mit Text, Haken bis „gelesen“, Postfach in beide Richtungen, Zustellweg mit Quittung | fertig | Android |
| Antworten, Reaktionen, Bearbeiten, Löschen für alle/für mich, Weiterleiten, Umfragen (samt Ende), Anpinnen, selbstlöschende Nachrichten | fertig | Android (iOS → App, Bildschirmfoto); App → iOS nur Text steuerbar |
| Linkvorschau (vom Absender, LinkPresentation), Threads (anzeigen, im Thread antworten), Erwähnungen (Format) | fertig | Vektoren, JS |
| Suche, Anheften/Archiv/Stumm, Entwürfe, Senden planen (bearbeiten, sofort senden) | fertig (nur auf dem Gerät) | Simulator, Speichertests |
| Chats wie die App: WhatsApp-Formatierung, Emoticons, große Emojis, Enter sendet, Datums-Chips, schwebendes Datum, Ungelesen-Trenner, Wischen zum Antworten, Markierte Nachrichten, Nachrichteninfo, Threads als Unterchat, Suche im Chat, Medien/Links/Doks, Chat-Hintergrund, Design und Akzentfarbe, Filter-Chips und eigene Listen, Vorschau per langem Druck, Anpinnen mit Dauer, Umfragen mit Ende, Sendedialog mit Zuschneiden, Zeichnen und Video schneiden, Sprachnachrichten am Ohr und nacheinander, Live-Karte | fertig | Kerntests, UI-Test `ChatUITests`, sonst nur gebaut |
| Sticker: eigene Sticker (Motiv freistellen mit Vision, weißer Rand, Emoji), Favoriten, Zuletzt, Pakete, Pakete teilen (Umschlag bzw. P2P-Datei) und hinzufügen | fertig (ohne Lottie, Radierer, Sticker im Status, Abgleich eigener Geräte) | Kerntests (zwei Swift-Clients über den Node), Oberfläche nur gebaut |
| Fotos senden und empfangen (JPEG ≤ 1600 px, ≤ 350 KiB wie die App) | fertig | Vektoren |
| Videos und Videonachrichten, Alben, Sprachnachrichten (Ogg/Opus mit Wellenform), Dateien und große Dateien über P2P, Musik, Einmal ansehen, Standort (auch live) und Standort-Anfrage, Kontakte, Termine | fertig (ohne Abspielen während des Ladens) | Vektoren (`IosMediaVectorsTest`), Kerntests (zwei Swift-Clients, Dateien mit der JS-Gegenstelle), Oberfläche nur gebaut |
| Gruppen: signierte Stände (Format 1–4), Admins und Moderatoren, Einladungslink (`meshup://join?…`), Beitritt, Verlassen, nur Admins senden, wer anpinnen darf, Gruppenbild, Haken je Mitglied, Nachrichten vor dem Stand | fertig (ohne anonyme Mitgliedschaft, Gruppenanrufe, Sammel-Ablage) | Vektoren, Regeltests der App, mehrere Kerne, Simulator |
| Broadcast-Listen: bis 256 Empfänger, Original in der Liste und Kopie mit eigener ID je Empfänger (`bc_id`), schwächster Status, Bearbeiten und „Für alle löschen“ für alle Kopien, Name „N Empfänger“ | fertig (nur auf diesem Gerät, wie die App) | Kerntests, Oberfläche nur gebaut |
| MeshUp-Communitys: Ankündigungsgruppe, Gruppen anlegen bzw. verknüpfen, Link (`meshup://community?…`), Einladungen (annehmen, ablehnen, zurückziehen), Beitritt per Link, Einladung oder Nachweis, Admins, Mitglieder entfernen und sperren, Verlassen, Auflösen | fertig (ohne Reaktionen nur an Admins, Abgleich eigener Geräte, Benachrichtigung bei Einladungen) | Vektoren, Regeltests, mehrere Kerne, Simulator |
| Feed: Beiträge mit Fotos, Umfragen und Linkvorschau, Folgen samt Anfragen, „Wer darf mir folgen“, Likes, Kommentare und Antworten, Teilen, Bearbeiten, Löschen, Hashtags, „Folge mir“-Link (f=1) | fertig (ohne Videos und Fotos in voller Qualität, Benachrichtigungen, geplante Beiträge, Abgleich eigener Geräte) | Vektoren, Regeltests der App, mehrere Kerne, Oberfläche nur gebaut |
| Benachrichtigungen mit Direktantwort und „Als gelesen markieren“, Fotos darin, weg nach dem Lesen, Hintergrundabruf (`BGAppRefreshTask`) | fertig | Simulator (Bau), Ereignisse und Bildregeln im Kern |
| APNs-Push über den Mesh-Node (`relay/src/apns.js`) | fertig, wartet auf Apple-Schlüssel | Node-Tests, Ende-zu-Ende mit Apple-Ersatz |
| Notification Service Extension, Share Extension | offen (brauchen App Group, also ein Apple-Team) | – |
| Profilbild, Banner und Info mit Sichtbarkeit (Alle/Kontakte/Niemand), Kontaktinfo | fertig | Vektoren, Kerntests, Oberfläche nur gebaut |
| Status (Text, Foto, Video bis 90 s als P2P-Datei mit Ton-Schalter): Angesehen von, Likes, Antworten, Teilen in Chats, Weiterleiten als Foto/Video, Speichern (auch Textstatus als Bild), Halten zum Anhalten, Zeichnen und Text auf Fotos (verschieben, zoomen, drehen, Papierkorb), aus „Angesehen von“ in den Chat, „Als Status posten“ aus dem Chat, Stumm, Status-Datenschutz, Erwähnungen | fertig (ohne Collage, Sticker im Status, Abspielen während des Ladens) | Vektoren, Kerntests, Oberfläche nur gebaut |
| Anrufe 1:1: Sprache und Video (H.264), Wechsel zu Video, Wiederaufbau nach Abriss, CallKit, VoIP-Push über den Node, Anrufliste und Einträge im Chat | fertig | Vektoren, Kerntests (zwei Swift-Clients über den Node, VoIP-Push mit Apple-Ersatz), Node-Tests, Oberfläche im Simulator ohne Gegenstelle |
| Funkgerät (Push-to-Talk) in Einzel- und Gruppenchats (bis 16 erreichbare Mitglieder), Aufnahme als Funk-Sprachnachricht | fertig | Vektoren, Kerntests (zwei bzw. drei Swift-Clients) |
| Notruf: Notfallkontakte, Standort, Antworten, Baken in der Nähe (WLAN und Bluetooth) | fertig | Vektoren, Kerntests |
| Gruppenanrufe (Ton bis 8, Video bis 4 Teilnehmer): Auswahl, Einladen, später Beitreten, Sprecher-Ring, Raster, CallKit, Anrufliste mit Gruppe | fertig (ohne Bildschirm teilen) | Kerntests (drei Swift-Clients über den Node), Oberfläche nur gebaut |
| Anrufe in verbundenen Netzen über die eigene Bridge (`FEATURE_NET_CALLS` 64): Sprache und Video, ein- und ausgehend, Anrufliste und Hinweis im Chat aus den Ereignissen der Bridge | fertig | Kerntests mit nachgebildeter Bridge, Oberfläche nur gebaut |
| Videoqualität der Anrufe (Niedrig, Mittel, Hoch) | fertig | Kerntests (Profile) |
| App-Sperre (Face ID/Code) | fertig | Simulator (Bau) |
| Datenschutz (zuletzt online/online, Lesebestätigungen, Tippen, wer zu Gruppen hinzufügt, unbekannte Anrufer stumm, Kartenausschnitte, Live-Standorte, Blockierte), Chat-Sperre (Face ID, Geheimcode; gesperrte Chats nicht in Widgets, Kurzbefehlen, Teilen-Vorschlägen, Teilen-Erweiterung, Weiterleiten und Mitteilungen mit Absender), Speicher verwalten | fertig | Vektoren (Geheimcode), Kerntests, Simulator (Einstellungsseiten) |
| Chat exportieren (Text bzw. ZIP wie die App, Teilen oder Dateien) | fertig | Vektoren (Text, Namen, ZIP) |
| Backup im Format der App (Dateien, iCloud Drive, Teilen), automatisch täglich/wöchentlich in einen Ordner (BGProcessingTask, die neuesten N, auf Wunsch ohne empfangene Videos), Wiederherstellen in der Einrichtung und in den Einstellungen – auch aus Android-Backups –, „Konto übertragen“ | fertig | Vektoren in beide Richtungen, Room-Schema 59, Kerntests (Fälligkeit, Namen, Aufräumen, ohne Videos), Simulator (Einstellungsseiten) |
| Kontakte finden (Argon2id, Verzeichnis der Nodes, Adressbuch) | fertig | Vektoren, Ende-zu-Ende gegen den Node |
| Mehrere Geräte: eigene signierte Geräteliste (Hauptgerät), Gerätelisten von Kontakten, Umschläge je Gerät (`md`), Zweitgeräte von Kontakten direkt (`mdd`), Gruppenstände von Zweitgeräten; iPhone als Hauptgerät eigener Zweitgeräte: Abgleich in beide Richtungen (`own` mit Uhren), Lückenfüller (`GAP`), Brücke (`bridged`) und Weiterreichen, Geräteseite (Umbenennen, Entfernen, „Abgleich jetzt“) | teilweise – eigene Geräte koppeln, Übergabe des Hauptgeräts und iPhone als Zweitgerät offen | Vektoren in beide Richtungen (Listen, Signaturen, `md`, `mdd`, `own…`, `bridged`, `GAP`, Gruppen), Regeltests der App portiert, Kerntests (Hauptgerät mit einem Tablet als zweitem Schlüssel seiner Liste), Geräteseite nur gebaut |
| NFC: Kontaktkarte vom Android-Handy lesen („Mein Code“) | fertig, nur in diese Richtung (ein iPhone kann kein NFC-Tag sein) | nur gebaut (Simulator ohne NFC) |
| Desktop-Kopplung | nicht für iOS (siehe [Grenzen](#grenzen-von-ios)) | – |
| Widgets (Chat, Chats, Kontakte; Start- und Sperrbildschirm), Kurzbefehle und Siri (App Intents), Vorschläge im Teilen-Menü, App-Kurzbefehle am Symbol, Mitteilungen als Unterhaltung (Communication Notifications); ohne blockierte und gesperrte Chats | fertig | Kerntests (Schnappschuss), Oberfläche nur gebaut |
| Teilen an Chats (bis 30 Teile, „Zuletzt kontaktiert“ und „Weitere Chats“ mit Bildern, Bildunterschrift und Qualität je Foto/Video, ein Manifest für alle Chats, Vorschlag aus dem Teilen-Menü vorgewählt, Zeile „Mein Status“), „Als Status teilen“ (Text, Fotos), Weiterleiten mit Bildern, Teilen aus MeshUp heraus | fertig (Text landet nicht im Eingabefeld: eine Erweiterung kann die App nicht öffnen) | Kerntests (Ziele, Manifest), Oberfläche nur gebaut |
| Verbundene Netze über die eigene Bridge: Kopplung (Link, QR-Code, `meshup://bridge?…`), Konten und Anmeldung (Eingaben, Code, QR-Code, Cookie-Login), Netz-Chats mit Medien, Mitgliedern, Lesemarken, Online-Status, Einladungen (auch WhatsApp-Communitys), Umfragen, Blockieren, Status (anzeigen, antworten, eigene auch als WhatsApp-Status), Communitys im Community-Tab, Suche und neuer Chat im Netz, „gelesen von allen“ in Gruppen, Medien ohne Prüfsummen | fertig, auch Anrufe über die Bridge (ohne Anpinnen von Nachrichten – geht auch in der App nicht über die Bridge) | alle net-*-Vektoren byte-genau, Kerntests mit nachgebildeter Bridge, Oberfläche nur gebaut |
| Bluetooth LE (L2CAP wie die App; iPhone wählt Android an, iPhones finden sich über ein GATT-Merkmal) | fertig, nur im Vordergrund | Regeltests, nur gebaut (Simulator ohne Bluetooth) |
| WLAN (Bonjour `_meshup._tcp`, TCP 47474), feste Adressen (host:port, etwa über VPN), Netzwechsel in Sekunden (NWPathMonitor, Ping der alten Verbindung, Tunnel übernimmt) | fertig | Listener gegen JS, Regeltests, Bonjour nur gebaut |
| Reiter „In der Nähe“: verbundene Konten (Chat, Anruf, Hinzufügen), Stand von WLAN, Bluetooth und Mesh-Node, eigene Nachrichten unterwegs je Chat mit Grund, „Warum noch nicht zugestellt?“ an der Uhr | fertig (keine Mesh-Weiterleitung für andere, siehe unten) | Regel- und Speichertests, Oberfläche nur gebaut |
| Proxy (SOCKS5/HTTP CONNECT, Link einfügen, „Verbindung testen“, ohne Rückfall auf direkt, auch in den Erweiterungen), Nodes von Kontakten nutzen (Gast), Postfach abschaltbar | fertig | Kerntests mit Test-Proxy und zwei Kernen am Node |

Inhalte, die iOS noch nicht kennt (etwa aus neueren App-Versionen), zeigt es als Hinweis „in dieser Version noch
nicht unterstützt“ bzw. verwirft sie still wie ältere App-Versionen – der Umschlag wird trotzdem quittiert.

## Grenzen von iOS

- **Keine Mesh-Weiterleitung für andere.** Das iPhone bewahrt keine Umschläge anderer auf (Hello `relay: false`): ohne
  Dauer-Hintergrund käme Weitergereichtes kaum an. „In der Nähe“ zeigt sie darum als „Aus“; eigene Nachrichten reisen
  trotzdem über andere Geräte, Mesh-Node und Postfach. Die Zustellgründe kennen kein „vor 3 Min. per Push geweckt“ – Weckrufe
  schickt der Node des Empfängers, sobald im Postfach etwas liegt.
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
- **Mehrere Geräte:** Das iPhone ist immer Hauptgerät seines Kontos. Es signiert eine eigene Geräteliste (Version 1 beim
  ersten Start, nach dem Wiederherstellen eine Übernahme-Version), verteilt sie (Frame `DEVICES`, Umschlag `devices`) und nennt
  im Hello `FEATURE_DEVICE_LISTS`, `FEATURE_MULTI_DEVICE` und `FEATURE_DEVICE_SYNC`: Kontakte mit mehreren Geräten bekommen
  jeden Inhalt je Gerät (`md`), ihre Zweitgeräte schreiben direkt (`mdd` mit angehängter Liste), Gruppenstände und
  Moderationen von Zweitgeräten gelten mit mitgeschickter Liste. Mit eigenen Zweitgeräten (Geräte der App in der eigenen
  Liste) gleicht es in beide Richtungen ab (`own`; je Wert gewinnt die letzte Änderung, logische Uhren): Nachrichten samt
  Bearbeiten, Löschen, Reaktionen, Stimmen, Anpinnen, Gelesen, Abgespielt und Einmal-Ansicht, Timer; Kontakte (Name,
  Blockieren; Entfernen nur empfangen), Chat-Schalter (angeheftet, stumm, Favorit, gesperrt, archiviert – Leeren und Löschen nur
  empfangen, iOS kann beides nicht), Profil, eigene Status samt Ansehen und Likes, Anrufliste, Konto-Einstellungen, eigene
  Chatlisten, Sticker, Broadcast-Listen und Gruppenstände mit Uhren. Anderswo Gelesenes verschwindet auch aus den
  Mitteilungen. Der Lückenfüller (Frame `GAP`, nur eigene Geräte) holt Verpasstes nach: Text 90 Tage, Medien 30 Tage, je
  Runde begrenzt, höchstens alle 6 Stunden, die erste Runde gleich nach dem Hinzufügen, von Hand mit „Abgleich jetzt“ auf der
  Geräteseite; Medien nur bis knapp 780 KiB je Stück (größere bleiben weg). Was Kontakte nur dem Hauptgerät schicken (ältere
  Versionen, veraltete Liste), reicht es als `bridged` weiter; was ein Zweitgerät an ältere Kontakte schreibt, versiegelt es
  als Konto neu (`relay`) und meldet die Zustellung zurück. Beitrittsanfragen entscheidet das iPhone sofort, eine Absage gilt
  für alle eigenen Geräte (keine zweite). Die Geräteseite listet die eigenen Geräte mit Stand und letztem Abgleich,
  benennt sie um (nur lokal) und entfernt sie (neue signierte Liste mit Widerruf). Nicht genannt: `FEATURE_DEVICE_CALLS`,
  `FEATURE_DEVICE_GROUPS`. Wie eine ältere App-Version überliest iOS im Abgleich: Status aus einem Netz (`own-net-story`),
  Pseudonyme, Communitys und Feeds, Live-Standort eines anderen Geräts, den Standard-Timer neuer Chats, die Einstellungen
  zu Linkvorschauen und Filtern der Chatliste, gepackte Lottie-Sticker und die Reihenfolge der Sticker-Pakete. Offen:
  eigene Geräte koppeln (PAIR, PAIR_DATA, Room-Schnappschuss – bis dahin kommt kein Zweitgerät in die Liste), ein
  Zweitgerät sein (eigener Geräteschlüssel neben dem Konto), Übergabe des Hauptgeräts und „Mit anderem Konto verknüpfen“.
- **Automatisches Backup** läuft als `BGProcessingTask`: Wann, entscheidet iOS (meist nachts am Ladegerät); reicht die Zeit
  nicht oder kam es nicht dazu, holt die App das fällige Backup beim nächsten Öffnen nach. Fortschritt zeigt nur die Seite
  Chat-Backup; ein Fehlschlag im Hintergrund kommt als stille Mitteilung. „Videos mitnehmen“ aus lässt nur empfangene Videos weg
  (sie kommen nach dem Wiederherstellen per P2P wieder); eigene bleiben drin, weil sie die Quelle für andere sind.
- **Anrufe** klingeln bei geschlossener App nur per VoIP-Push des eigenen Nodes (`relay/src/callwake.js`) – und nur, wenn der
  Anrufer über denselben Node geht. Der Weckruf des Anrufers an die Push-Adresse erscheint zusätzlich als „Neue Nachricht“.
- **Funkgerät** spielt nur bei offenem Chat im Vordergrund; „Im Hintergrund hören“ der App gibt es nicht (iOS hält die
  Verbindungen nicht offen). Was man nicht live hört, kommt als Funk-Sprachnachricht.
- **Notruf:** Baken in der Nähe über die direkten Verbindungen (WLAN und Bluetooth), nicht über den Mesh-Node; der Alarm ist
  eine normale Benachrichtigung – Ton trotz Stummschaltung (kritische Hinweise) bräuchte eine eigene Berechtigung von Apple.
- **Bildschirm teilen** im Anruf gibt es nicht: iOS teilt den Bildschirm außerhalb der App nur über eine Broadcast Upload
  Extension mit App Group (also ein Apple-Team).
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
| Verbindung | `MSHU` 0x01, Noise_XX mit Prolog `MeshUp-link/1`, Hello `{name, relay: false, features: 10208}` mit Info bzw. `aboutHidden` und Prüfsummen der Profilbilder – `FEATURE_NETWORKS` (32), `FEATURE_NET_CALLS` (64) und `FEATURE_NET_BATCH` (128) (net-* der eigenen Bridge, gebündelte Schnappschüsse), `FEATURE_GROUP_SIGNATURES` (256), `FEATURE_COMMUNITIES` (512), `FEATURE_COMMUNITY_INVITES` (1024) und `FEATURE_FEEDS` (8192); `FEATURE_ANNOUNCE_TALLY` (4096) nicht, `tally` verwirft iOS still. Sonst behandelt die App ihn wie eine ältere Version und schickt nur, was jede versteht. Die Merkmale der Gegenstellen merkt sich der Kern (`peerFeatures`). Über WLAN, Bluetooth (L2CAP) und Mesh-Node gleich |
| Frames | PING/PONG, ENVELOPE, INVENTORY → WANT (nur eigene), DONE, PROFILE_REQUEST/PROFILE (beantwortet höchstens alle 30 s; fragt selbst, wenn die Bild-Prüfsummen im Hello neu sind), PRESENCE, TYPING, Datei-Frames 0x50–0x53, Frames der eigenen Bridge 0x32–0x34; ABOUT als Antwortender (je nach Sichtbarkeit); Anrufe CALL_SIGNAL/CALL_AUDIO/CALL_VIDEO (0x40–0x42, ADPCM 16 kHz, H.264 mit 18-Byte-Kopf), Funkgerät 0x43/0x44, Notruf-Bake 0x60 (nur WLAN und Bluetooth). Unbekannte Frames ignoriert er, ohne zu trennen |
| Umschläge | Noise_X an den Empfängerschlüssel, Kopf als Prolog, Auffüllen auf 128 Byte, ID aus dem Inhalt, Quittungsgeheimnis; zufälliger Start-Hop 0–3; 14 Tage gültig |
| Inhalte | `msg` (Text, Foto, Medien, Antwort, Thread, Weitergeleitet, Linkvorschau, Umfrage, Erwähnungen, selbstlöschend, Status-Antwort, geteilter Status), `read`, `profile` (mit Profilbild, Banner, Info, `nodes`, `mailboxes`, `pushEndpoint`), `story`, `story-view`, `story-delete` (nur direkt, nie ins Postfach), `opened`, `loc`, `loc-answer`, `nodes`, `route`, `seen`, `delete`, `edit`, `react`, `vote`, `poll-close`, `timer`, `pin`, `link`, `md` (nur auspacken), `sos`, `sos-reply`, Gruppen: `group`, `groupmod`, `join` (auch mit Community-Nachweis bzw. Einladung), `join-rejected`, `leave` und die Gruppenvarianten der Inhalte; Communitys: `community`, `community-invite-answer`, `msg` mit `communityInvite` (`tally` nur lesen); Feed: `feed-post`, `-follow`, `-followed`, `-like`, `-vote`, `-poll-end`, `-delete`, `-edit`, `-own`, `-stats`; CBOR genau wie kotlinx (Maps unbestimmter Länge, Standardwerte fehlen, Medien als Zahlenliste). Unbekannte Inhalte: still verwerfen, quittieren |
| Mesh-Node | `MSHR` 0x01/0x02, Prolog `MeshUp-relay/1`, `gate`, `watch`, `connect`/`ready`/`incoming`/`decline`, `ping`; Postfach `mbox-open/fetch/ack/put` |
| Postfach | Kennung, Schlüssel, Label und Token per HMAC-SHA256 wie `MailboxKeys` (gemeinsamer Vektor mit App und Node) |

## Aufbau

```
ios/
  project.yml                 XcodeGen-Beschreibung; MeshUp.xcodeproj ist daraus erzeugt und liegt mit im Repo
  MeshUp.xcodeproj/           App und UI-Tests, hängt lokal von MeshUpCore ab
  MeshUp/                     App (SwiftUI): AppModel, Views (Einrichtung, Chatliste, Chat, Kontakt hinzufügen mit QR,
                              Sicherheitsnummer, Einstellungen), Resources (Symbol, Farben, String Catalogs de/en), Info.plist;
                              Intents/ (Widget-Schnappschuss, Kurzbefehle, Vorschläge, Teilen aus MeshUp), Networks/ (verbundene
                              Netze), Bluetooth/ (Einstellung), Nearby/ („In der Nähe“, Zustellgründe), Connections/ (Proxy,
                              Gast-Nodes, Postfach), Contacts/ (Kontaktanfrage aus der Gruppe), Notifications/ (Aufräumen, Fotos)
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
      Transport/              Steuerverbindung und Tunnel zum Mesh-Node (auch als Gast), WLAN (Bonjour, feste Adressen),
                              Bluetooth LE (L2CAP), Proxy, Netzwechsel
      Delivery/               Warum eine eigene Nachricht noch unterwegs ist (PendingReasons der App)
      Networks/               verbundene Netze: net-*-Inhalte, Speicher, Kopplung, Ereignisse, Cookie-Login-Regeln
      Engine/                 MeshEngine (Verbindungen, Umschläge, Quittungen), Mailbox (Postfach)
      Storage/                SQLite (Kontakte, Nachrichten, Umschläge, Grabsteine), Schlüsselbund, Identität
      Messenger.swift         Logik der Einzelchats (wie ChatRepository, IncomingHandler, Outbox der App)
      Groups/                 Gruppen: signierte Stände, Regeln, Beitritt, Moderation
      Broadcast/              Broadcast-Listen (Broadcasts.kt)
      Community/              Communitys (MeshCommunities.kt, CommunityInvites.kt), Merkmale der Gegenstellen, Hinweise
      Feeds/                  Feed (Feeds.kt): Inhalte, Signaturen, Regeln, Zeitleiste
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
  Sprachnachricht still als gehört) und schicken einen Notruf samt Antwort und Ende. `GroupCallInteropTests`: drei
  Swift-Clients in einer Gruppe – Einladen, Annehmen, Ablehnen, Beitreten, Auflegen, Gruppenanrufe aus, „Erneut anrufen“,
  Anrufliste mit Gruppe, Funk an alle Mitglieder. `NetCallInteropTests`: Anrufe über eine nachgebildete Bridge in beide
  Richtungen samt Ereignissen, Fehlern und „verpasst“ → „doch angenommen“. `GroupCallPrimitiveTests`: Teilnehmerliste,
  Videowechsel in Gruppe und Netz, Profile, gelöschte Anrufe bleiben gelöscht (`call_deletions`).
- **Push** (`testMailboxWakesViaApns`): Node mit APNs-Gateway, Apple durch einen HTTP/2-Server ersetzt – Push-Adresse aus
  `wake.apns`, im Profil und beim Einrichten des Postfachs; Ablage bei abwesendem iOS weckt über APNs.
- **Speicher** (`StoreTests`): Chatliste, Gelesen, Haken nur nach vorn, Umschläge, Grabsteine, Neustart, Schlüsselbund.
- **Gruppen** (`GroupVectorTests`, `Group*RulesTests`, `GroupFormatTests`, `GroupMessengerTests`): Vektoren aus
  `IosGroupVectorsTest.kt` byte-genau (auch das Signieren), die Regeltests der App portiert, mehrere Kerne ohne Netz
  (Anlegen, Haken je Mitglied, Moderation, Beitritt über Link, Austritt); `GroupUITests` legt im Simulator eine Gruppe an.
- **Verbundene Netze** (`NetVectorTests`, `NetworksMessengerTests`, `NetCookieLoginTests`): alle net-*-Vektoren aus
  `relay/test/vectors/kotlin.json` hin und zurück Byte für Byte (auch NetBatch, Einladungen, Frames 0x32–0x34); ein Kern mit
  nachgebildeter Bridge: Kopplung, Schnappschuss, Chats, Ereignisse, Senden mit Quittung, Bearbeiten, Reaktion, Lesen,
  Stumm/Anheften als Befehl, Kopplung aufheben; die Regeln des Cookie-Logins wie `CookieLogin` der App.
- **Mehrere Geräte** (`DeviceVectorTests`, `OwnSyncVectorTests`, `OwnSyncRulesTests`, `GapSyncTests`,
  `OwnSyncMessengerTests`): Vektoren aus `IosDevicesVectorsTest.kt` und `IosOwnSyncVectorsTest.kt`
  (`Vectors/kotlin-devices.json`, `Vectors/kotlin-ownsync.json`: Listen, Hüllen, `own…`, `bridged`, `GAP`) Byte für Byte; die
  Regeltests der App (Uhren, Kontakte, Chats, Einstellungen, Gruppen, Broadcast- und Chatlisten, Lückenfüller) portiert; ein
  Hauptgerät-Kern mit einem Tablet als zweitem Schlüssel seiner Liste: Abgleich in beide Richtungen, eigene Status, Brücke,
  Weiterreichen mit Rückmeldung, Absage einer Beitrittsanfrage, eine Runde des Lückenfüllers (Regeln und Speicher, ohne den
  Weg der Frames über eine Verbindung). Nicht gegen die echte App geprüft; die Geräteseite ist nur gebaut.
- **Bluetooth** (`BleLinkTests`): Service-Daten wie `BleTransport` der App, Fristen wie `ConnectSchedule`.
- **Broadcast, Feed, Communitys** (`SocialVectorTests`, `BroadcastTests`, `Feed*Tests`, `Community*Tests`): Vektoren aus
  `IosSocialVectorsTest.kt` (`Vectors/kotlin-social.json`, auch das Signieren), die Regeltests aus `FeedsTest`,
  `FeedExtrasTest` und `FeedAuthTest` portiert; mehrere Kerne ohne Netz: Rundnachricht mit Kopien und Status, Folgen mit
  Anfrage, Beitrag, Like, Kommentar, Umfrage; Community anlegen, Gruppe darin, Einladung annehmen bzw. ablehnen, Beitritt mit
  Nachweis, über den Link, Verlassen als letzter Admin, Auflösen. `CommunityUITests` legt im Simulator eine Community mit
  Gruppe an, zeigt den Link, öffnet die Ankündigungen und löst sie auf.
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
- Gruppen: Stände und Moderationen, die das Zweitgerät eines Admins signiert hat, gelten mit einer mitgeschickten, vom Konto
  signierten Geräteliste, die das Gerät nennt (wie `GroupAuth.Verifier.deviceOf` der App).
- Neue Tabellen bzw. Spalten liegen in eigenen Migrationen neben `Store.migrate()`: `broadcast-1` (Spalte `bc_id`, Listen),
  `social-peers-1` (Merkmale der Gegenstellen), `feed-1` (Beiträge, Leute, Likes, Stimmen), `community-1` (`cm_communities`,
  `cm_admins`, `cm_groups`, `cm_invites`), `account-devices-2` (`device_revocations`, `device_list_shares`, `device_hints`),
  `account-devices-3` (`own_clocks`, `own_pending`, `own_relays`, `own_edits` für den Abgleich eigener Geräte).
- Abgleich eigener Geräte: Was sich an Konto-Einstellungen geändert hat, erkennt iOS am Unterschied zum letzten Stand
  (Einstellung `devices.snap.settings`), nicht an jeder einzelnen Stelle; den letzten Lauf des Lückenfüllers je Gerät merkt
  es sich in `devices.gap`, eigene Namen der Geräte in `devices.customNames` (nur auf diesem Gerät); eine anderswo
  abgelehnte Beitrittsanfrage gilt wie eine hier abgelehnte (`groups.rejected.<Schlüssel>`, eine Stunde). Als Hauptgerät
  entscheidet iOS jede Beitrittsanfrage sofort (kein Warten wie bei einer verspäteten Anfrage auf einem Zweitgerät der App).
  Die Bestätigung „zugestellt“ eigener Nachrichten geht gesammelt nach 3 s an die anderen Geräte (`own-receipts`), wie in
  der App.
- Communitys: Reaktionen und Stimmen in Ankündigungsgruppen schickt iOS wie ältere App-Versionen an alle; den Zählstand
  (`tally`, `FEATURE_ANNOUNCE_TALLY`) verwirft es und nennt das Merkmal nicht. Bei Nachrichten, die ein Admin der App dafür
  markiert, sieht ein iOS-Mitglied deshalb nur die Reaktionen, die an alle gingen. Einladungen erscheinen nur im Reiter
  „Communitys“ (ohne Benachrichtigung); eigene weitere Geräte gleicht iOS nicht ab.
- Vorschaubilder der Gruppen im Community-Stand rechnet iOS selbst mit ImageIO (mittig quadratisch, 96 px, JPEG bis 4 KiB) –
  nicht byte-gleich mit der App; der Stand trägt Bild und Prüfsumme zusammen, Empfänger prüfen nur, dass beide passen.
