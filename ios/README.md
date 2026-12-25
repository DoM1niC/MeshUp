# MeshUp für iOS

Eigenständiger iOS-Client in Swift und SwiftUI – mit eigener Identität, ohne WebView und ohne Umweg über das Handy. Er spricht
das MeshUp-Protokoll der Android-App (Noise, Umschläge, CBOR wie kotlinx, Mesh-Node, Postfach) und chattet mit ihr
Ende-zu-Ende-verschlüsselt. Stand: Einzelchats mit Text, Fotos und allem rund um Nachrichten, Gruppen, Broadcast-Listen,
Communitys, Status und Feed, Benachrichtigungen und Push, mehrere Geräte (Koppeln, Zweitgerät, Hauptgerät übertragen). Zurück
zur [README](../README.md); wie das Protokoll funktioniert, steht unter [So funktioniert es](../docs/so-funktioniert-es.md) und
in [relay/README.md](../relay/README.md).

**Inhalt:** [Stand](#stand) · [Grenzen von iOS](#grenzen-von-ios) ·
[Zusammenspiel mit Android](#zusammenspiel-mit-android) · [Aufbau](#aufbau) · [Installieren](#installieren) ·
[Bauen und starten](#bauen-und-starten) ·
[Ausprobieren ohne zweites Gerät](#ausprobieren-ohne-zweites-gerät) · [Tests](#tests) · [Annahmen](#annahmen)

## Stand

Maßstab ist [Funktionen](../docs/funktionen.md). „Android“ = gegen die echte Android-App im Emulator geprüft
(`AndroidInteropTests`, `tools/android-ui-interop.js`), „JS“ = gegen die Gegenstelle aus `relay/src/mesh` bzw. im Simulator.

| Bereich | Stand | Geprüft |
|---|---|---|
| Einrichtung, Identität im Schlüsselbund, Kontaktkarte als QR und Link (`meshup://add?…`; per Kamera gescannt oder per NFC vom Android-Handy gelesen = verifiziert), Kontaktanfragen (auch aus einer Gruppe heraus, mit Herkunft beim Empfänger), Sicherheitsnummer per QR-Scan prüfen, Blockieren | fertig | Android; Kontaktanfrage aus der Gruppe Kerntests |
| Einzelchat mit Text, Haken bis „gelesen“, Postfach in beide Richtungen, Zustellweg mit Quittung | fertig | Android |
| Antworten, Reaktionen, Bearbeiten, Löschen für alle/für mich, Weiterleiten, Umfragen (samt Ende), Anpinnen, selbstlöschende Nachrichten | fertig | Android (iOS → App, Bildschirmfoto); App → iOS nur Text steuerbar |
| Linkvorschau (vom Absender, LinkPresentation; im Entwurf als Karte über dem Eingabefeld, mit „×“ entfernbar), Threads als vollständiger Unterchat (Medien, Sticker, Standort, Sprachnachrichten, Reaktionen, Bearbeiten und Löschen der Antworten; eingehende geprüft wie die App), Erwähnungen in Gruppen (Vorschläge nach „@“ samt „@alle“, auch in Bildunterschriften, bleiben beim Bearbeiten) | fertig | Vektoren, JS, Kerntests (`MentionPeopleTests`, `GroupMediaMentionsTests`), UI-Test `ChatInputUITests` (Erwähnungen); Linkvorschau im Entwurf nur gebaut |
| Suche, Anheften/Archiv/Stumm, Entwürfe, Senden planen: Text (samt Antwort und Erwähnungen), Fotos, Videos, Alben, Dokumente und Audio (Bildunterschriften und Zeitpunkt bearbeiten, sofort senden) | fertig (nur auf dem Gerät) | Simulator, Speichertests, Kerntests (`ScheduledMediaTests`), UI-Test `ChatInputUITests` (Text mit Erwähnung, „Jetzt senden“); Planen von Medien in der Oberfläche nur gebaut |
| Chats wie die App: WhatsApp-Formatierung, Emoticons, große Emojis, Enter sendet, Datums-Chips, schwebendes Datum, Ungelesen-Trenner, Wischen zum Antworten, Markierte Nachrichten, Nachrichteninfo, Threads als Unterchat, Suche im Chat, Medien/Links/Doks, Chat-Hintergrund, Design und Akzentfarbe, Filter-Chips und eigene Listen, Vorschau per langem Druck, Anpinnen mit Dauer, Umfragen mit Ende, Sendedialog mit Zuschneiden, Zeichnen und Video schneiden, Sprachnachrichten am Ohr und nacheinander, Live-Karte | fertig | Kerntests, UI-Test `ChatUITests`, sonst nur gebaut |
| Chatliste und Chats verwalten wie die App: „Chat leeren“ (Chat-Menü, Kontaktinfo) und „Chat löschen“ (Auswahl in der Chatliste samt Archiv, gesperrte Chats; aktive Gruppen werden dabei verlassen, Broadcast-Listen verschwinden ganz, Einzel- und Netz-Chats bis zur nächsten Nachricht), beides auch auf den eigenen Geräten (`own-chat` mit `cleared`/`upTo`/`deleted`), Benachrichtigungen und Medien gehen mit; Mehrfachauswahl (anheften, stummschalten, archivieren, gelesen/ungelesen, löschen, Favoriten, zu Liste hinzufügen, sperren); „Listen ordnen“ und Chips ausblenden (mit „Rückgängig“), ein Chip je verbundenem Netz, Reihenfolge und Ausgeblendetes auf den eigenen Geräten abgeglichen (`chatFilterPos:`/`chatFilterHidden:`); Suche nach Namen mit Sprung zum Treffer; „@“ bei ungelesener Erwähnung; gesperrte Chats: Auswahl (entsperren, stummschalten, löschen), „Jetzt sperren“; Karte „Telefonnummer verknüpfen?“ | fertig | Vektoren (`IosChatFilterVectorsTest`), Regeltests der App (`ChatFilterOrderTest`, `ChatFilterNetworksTest`), Kerntests (`ChatDeleteTests`, `ChatFilterOrderTests`, Abgleich mit dem Tablet), UI-Test `ChatListUITests` |
| Mehrere Nachrichten auswählen („Auswählen“ im Menü: Antworten, Bearbeiten, Markieren, Kopieren, Weiterleiten, Teilen, Speichern, „Im Feed posten“, „Als Status posten“, Sticker-Aktionen, Löschen für mich bzw. für alle, Thread, Anpinnen, Umfrage beenden, Info), „Erneut senden“ fehlgeschlagener Nachrichten (rotes Ausrufezeichen), Großansicht aus dem Chat (wächst ab iOS 18 aus der Blase; alle Fotos und Videos des Chats zum Wischen und Zoomen, Absender, Antworten, Reagieren, Weiterleiten, Teilen, Sichern, Details, „Im Chat zeigen“), „Festlegen als“ Profilbild, Profilbanner, Gruppenbild, Gruppenbanner und Hintergrund, Leiste mit allen (bis zu drei) angepinnten Nachrichten (antippen springt hin und schaltet weiter), „In MeshUp schreiben“ an geteilten Visitenkarten | fertig | Kerntests (`ResendTests`, `SelectionTests`, `ThreadRulesTests`, `PinRulesTests`, `MediaViewerRulesTests`, `CardLookupTests` gegen einen lokalen Node), UI-Test `ChatViewUITests` (Auswahl und Löschen, Thread mit Antwort, Bearbeiten und Reaktion, Pin-Leiste); Großansicht, „Festlegen als“ und „In MeshUp schreiben“ in der Oberfläche nur gebaut |
| Sticker: Lottie (mit eigenem Zeichner, ohne fremden Code) und animierte WebP/APNG/GIF laufen im Chat, im Thread und groß; eigene Sticker mit Editor in zwei Schritten (Freistellen mit Vision, „Motiv wählen“, Zuschneiden, Radierer, Wiederherstellen, Rückgängig; weißer Rand, Emoji, Kopieren, Teilen, In Galerie), Favoriten, Zuletzt, Pakete (auch ordnen), Pakete teilen (Umschlag bzw. P2P-Datei) und hinzufügen; Abgleich eigener Geräte samt Lottie und Reihenfolge | fertig (Lottie ohne Text und Effekte; mit echten Telegram-/WhatsApp-Stickern nicht geprüft) | Kerntests (`LottieTests`, `StickerFramesTests`, `CutoutMaskTests`, `StickerPackingTests`, `StickerSync…Tests`, `StickerTests`), UI-Tests `StickerUITests`; Freistellen und „Motiv wählen“ mit Vision nur gebaut (gehen im Simulator nicht) |
| Fotos senden und empfangen (JPEG ≤ 1600 px, ≤ 350 KiB wie die App) | fertig | Vektoren |
| Videos und Videonachrichten, Alben (zwei nebeneinander, drei als eins plus zwei, ab vier 2×2 mit „+N“), eigene Kamera für Fotos, Videos (halten) und Videonotizen (vorn/hinten, Blitz bzw. helles Display, Zoom, Mediathek), Sprachnachrichten (Ogg/Opus mit Wellenform, festgestellt auch als „Einmal ansehen“), Dateien (Dialog „Datei senden?“ bzw. „Audio senden?“) und große Dateien über P2P, Musik, Einmal ansehen, Standort (auch live) und Standort-Anfrage, Kontakte (einzelne Felder abwählbar, mit Foto), Termine (aus dem Kalender mit Zeitzone und Wiederholung, oder selbst eingegeben); alle Medien auch in Gruppen (in anonymen Gruppen ohne große Dateien wie die App, Live-Standort nur im Einzelchat); Videos und Musik spielen schon, während die Datei noch lädt (auch mit Spulen); automatisches Laden über Mobilfunk je Art, „GIFs automatisch abspielen“ | fertig | Vektoren (`IosMediaVectorsTest`, `IosCardsVectorsTest` in beide Richtungen), Kerntests (zwei Swift-Clients, Dateien mit der JS-Gegenstelle, `GroupMediaMentionsTests`, `CardShareTests`, `FileStreamTests`, `AutoDownloadTests`), UI-Tests `ChatInputUITests` (Kontakt mit Feldwahl, „Termin zum Senden“) und `PlaybackUITests` (Abspielen während des Ladens, Einstellungen), sonst nur gebaut (Kamera und Aufnahme im Simulator nicht bedient) |
| Gruppen: signierte Stände (Format 1–4), Admins und Moderatoren, Einladungslink (`meshup://join?…`), Beitritt (auch anonym mit eigenem Pseudonym je Gruppe, das an eigene Geräte in der Nähe übergeht), Verlassen, nur Admins senden, wer anpinnen darf, Gruppenbild und -banner (mit Zuschneiden), Haken je Mitglied, Nachrichten vor dem Stand, Mitglied antippen (Gruppeninfo, Name über der Blase, Erwähnung): Kontakt-Info bzw. „Kontaktanfrage senden“ mit der Gruppe als Herkunft, Mitgliedersuche ab 15 Mitgliedern (ohne Akzente) | fertig, Schalter „Gruppenanrufe“ für Admins | Vektoren, Regeltests der App, mehrere Kerne, Simulator (`ChatListUITests`: Gruppenanrufe aus) |
| Sammel-Ablage (`FEATURE_SHARED_CONTENT`): was an mehrere geht (Gruppen- und Ankündigungsnachrichten, Steuerinhalte in Gruppen, Gruppen- und Community-Stände, Feed-Beiträge samt Änderungen und Zählständen), liegt einmal als Blob am Node, je Empfänger ein kleiner Verweis (`mbox-fan`); Empfang mit Blob, Zustellweg und Quittung für den ersetzten Umschlag | fertig (ohne Status; nur im Speicher) | Vektoren der App und des Nodes, Regeltests der App, mehrere Kerne, Ende-zu-Ende gegen Node und JS |
| Broadcast-Listen: bis 256 Empfänger, Original in der Liste und Kopie mit eigener ID je Empfänger (`bc_id`), schwächster Status, Bearbeiten und „Für alle löschen“ für alle Kopien, Name „N Empfänger“; alle Medien des Einzelchats (Fotos und Videos als Album, Dokumente, Sprachnachrichten, Standort, Kontakt, Termin, Videonotiz, „Einmal ansehen“ – ohne Live-Standort und Umfragen, wie die App), Medien nur einmal gespeichert, Empfängersuche, Megafon an der Kopie im Einzelchat; im Verlauf wie in einem Chat suchen, markieren, weiterleiten, Medien, Hintergrund, Senden planen, sperren, exportieren, leeren und löschen | fertig (nur auf diesem Gerät, wie die App) | Kerntests (drei Kerne; markieren, planen, exportieren, leeren), Simulator (Empfängersuche) |
| MeshUp-Communitys: Ankündigungsgruppe, Gruppen anlegen bzw. verknüpfen, Link (`meshup://community?…`), Einladungen (annehmen, ablehnen, zurückziehen), Beitritt per Link, Einladung oder Nachweis, Admins, Mitglieder entfernen und sperren, Verlassen, Auflösen, Reaktionen und Stimmen in Ankündigungen nur an die Admins (Zählstand, „N weitere Mitglieder“); Reiter mit einer Karte je Community (Ankündigungen, bis zu drei Gruppen, „Alle ansehen“), Suche ohne Akzente samt „Nachrichten in Communitys“, Chips „Alle“/„Ungelesen“, Aufgelöste am Ende; „Gruppen suchen“ ab 8 Einträgen, Mitglied antippen (Nachricht, Info), Bild zuschneiden und groß ansehen | fertig, auch am Zweitgerät (der Stand, Einladungen und Antworten darauf gehen an die eigenen Geräte), Einladungen auch als Benachrichtigung (Annehmen, Ablehnen) | Vektoren, Regeltests, mehrere Kerne, Simulator |
| Feed: Beiträge mit Fotos (auf Wunsch in voller Qualität als Datei), Videos und GIFs, Umfragen samt „Stimmen ansehen“, Linkvorschau mit Bild und Beschreibung, Video vor dem Posten zuschneiden, geplante Beiträge (auch bearbeiten), Entwurf, Erwähnungen (Vorschläge nach „@“ in Beitrag und Kommentar, antippbar, bleiben beim Bearbeiten), Folgen samt Anfragen, Feed-Einstellungen (wer folgen darf, Kontakten automatisch folgen, wie lange Beiträge anderer bleiben, Medien, Benachrichtigungen je Art), Reaktionen mit Zahl je Emoji und beliebigem Emoji (Katalog mit Suche und „Zuletzt verwendet“), Kommentare und Antworten, Teilen im Feed, „In Chat teilen“ (Karte im Chat öffnet den Beitrag), „Im Feed posten“ aus dem Chat, Feed im Kontaktprofil, Blockieren aus dem Beitrag, Bearbeiten, Löschen, Hashtags, „Folge mir“-Link (f=1), Feed in „Speicher verwalten“ | fertig, auf allen eigenen Geräten abgeglichen (Beiträge, Folgen, Reaktionen, Stimmen, „angesehen“) | Vektoren, Regeltests der App, mehrere Kerne, Simulator (`FeedUITests`: Beitrag, Entwurf, Teilen, Einstellungen, Speicher, geplanten Beitrag bearbeiten, beliebiges Emoji); Video zuschneiden nur gebaut |
| Benachrichtigungen mit Direktantwort und „Als gelesen markieren“, Fotos darin, Hintergrundabruf (`BGAppRefreshTask`); offene folgen dem Stand: weg, wenn gelesen, gelöscht, abgelaufen, Chat offen bzw. blockiert, im stummen Chat bleiben nur Erwähnungen, Status-Erwähnung weg, wenn angesehen, gelöscht oder abgelaufen, Feed-Hinweise mit dem Öffnen von Beitrag bzw. Profil, verpasster Anruf mit dem Öffnen des Chats; Einstellungen → Benachrichtigungen (an/aus, Warnung samt Weg zur Erlaubnis, wenn iOS nichts durchlässt), App-Sperre „Inhalt in Benachrichtigungen anzeigen“, ohne Inhalt bzw. im gesperrten Chat Nachrichten, Status-Erwähnungen und verpasste Anrufe ohne Namen (Anrufe ohne Knöpfe); Ersetztes meldet sich nie erneut; Benachrichtigungen bei Reaktionen auf eigene Nachrichten (Einzel- und Gruppenchats je abschaltbar, weg, wenn die Reaktion geht oder der Chat offen ist); Töne je Art (Einzelchats, Gruppenchats, Reaktionen, Klingelton – mitgelieferte Töne) | fertig | Kerntests (Regeln, Gruppen, Stand aus der Datenbank, Reaktionen, Töne), UI-Tests `NotificationUITests`, `SettingsCallsUITests`, sonst Simulator (Bau) |
| APNs-Push über den Mesh-Node (`relay/src/apns.js`) | fertig, `mesh-node1` seit 2026-12-25 mit Apple-Schlüssel | Node-Tests, Ende-zu-Ende mit Apple-Ersatz |
| Notification Service Extension (holt beim Weckruf selbst das Postfach ab und zeigt Absender, Text und Foto; ohne Inhalt bei „Inhalt in Benachrichtigungen anzeigen“ aus bzw. im gesperrten Chat), Teilen-Erweiterungen (an Chats, „Als Status teilen“), Widgets – gemeinsame Datenbank und Identität über App Group und Schlüsselbund-Gruppe | fertig (die Capabilities braucht die App-ID im Apple-Team, siehe [Push](#was-für-push-nötig-ist-apple-konto)) | Kerntests (`NotificationRulesTests`, Ziele und Manifest des Teilens), sonst nur gebaut (Simulator ohne Signatur ohne App Group) |
| Profilbild, Banner und Info mit Sichtbarkeit (Alle/Kontakte/Niemand), Kontaktinfo mit Geräten des Kontakts, gemeinsamen Gruppen, „Gruppe mit … erstellen“, „Zu Gruppen hinzufügen“, „Chat leeren“, Blockieren/Freigeben, „Kontakt löschen“ (wird zur unbekannten Nummer, auch auf den eigenen Geräten) und „Namen ändern“ | fertig | Vektoren, Kerntests, UI-Test `ChatListUITests` |
| Status (Text, Foto, Video bis 90 s als P2P-Datei mit Ton-Schalter): Angesehen von, Likes, Antworten, Teilen in Chats, Weiterleiten als Foto/Video, Speichern (auch Textstatus als Bild), Halten zum Anhalten, Editor für Fotos und Videos (Text mit Hervorhebung – Umrandung in drei Stärken oder Hintergrund, Deckkraft –, Emojis aus dem Katalog der App mit Suche und Zuletzt, Sticker, Zeichnen; Ebenen verschieben, zoomen, drehen, einrasten, Papierkorb; auf Videos eingebrannt), „Auch als WhatsApp-Status“ für Fotos und Videos, eigene Kamera (Foto, Video), Collage („Layout“, 2 bis 6 Fotos), Filter-Chips „Alle“/„MeshUp“/je Netz, aus „Angesehen von“ in den Chat, „Als Status posten“ aus dem Chat, Stumm, Status-Datenschutz, Erwähnungen senden (Textstatus und Bildunterschrift; im Betrachter hervorgehoben, Links und gespeicherte Kontakte antippbar), Linkvorschau (über Foto bzw. Video im Betrachter mit „×“ ausblendbar); Videos laufen schon, während sie laden | fertig | Vektoren, Kerntests, UI-Tests `StatusUITests` und `PlaybackUITests` (Kamera und Filter-Chips nur gebaut) |
| Anrufe 1:1: Sprache und Video (H.264), Wechsel zu Video, Wiederaufbau nach Abriss, CallKit, VoIP-Push über den Node, Anrufliste und Einträge im Chat, „Neuer Anruf“ mit Kontaktauswahl (auch über die Bridge anrufbare Netz-Chats); auf allen Geräten eines Kontos (`FEATURE_DEVICE_CALLS` 8): klingelt überall, das erste Annehmen gewinnt, Ablehnen beendet überall, besetzt gilt fürs ganze Konto, eigene Geräte melden einander ihren Anrufstand; Zoom und Objektivwechsel der eigenen Kamera („0,5× · 1× · 2× · 3×“ wie die App, hinten die virtuelle Kamera aus Ultraweitwinkel, Haupt- und Telekamera), Bildschirm teilen („Nur MeshUp“ in der App bzw. „Ganzer Bildschirm“ über die Broadcast-Erweiterung `MeshUpScreenShare`, mit `VideoProfile.screen` und `FLAG_SCREEN`, „Du teilst deinen Bildschirm · Teilen beenden“) | fertig | Vektoren (auch die Profile beim Teilen), Kerntests (zwei Swift-Clients über den Node, VoIP-Push mit Apple-Ersatz; Handy, Tablet und Anrufer als drei Kerne; `CameraZoomTests` portiert, Bildschirm teilen und Zoom zwischen zwei Kernen, Bild-Socket der Erweiterung), Node-Tests, Oberfläche im Simulator ohne Gegenstelle; Zoom, Teilen und Erweiterung nur gebaut |
| Funkgerät (Push-to-Talk) in Einzel- und Gruppenchats (bis 16 erreichbare Mitglieder), Aufnahme als Funk-Sprachnachricht | fertig | Vektoren, Kerntests (zwei bzw. drei Swift-Clients) |
| Notruf: Notfallkontakte, Standort, Antworten, Baken in der Nähe (WLAN und Bluetooth) | fertig | Vektoren, Kerntests |
| Gruppenanrufe (Ton bis 8, Video bis 4 Teilnehmer): Auswahl, Einladen (alle passenden Geräte eines Mitglieds, je Konto tritt eins bei), später Beitreten, Sprecher-Ring, Raster, „Groß anzeigen“ (Tipp auf eine Kachel mit Bild: groß oben, die anderen klein darunter bzw. im Querformat daneben; zurück beim Tipp, Gehen, Kamera aus oder Ende des Teilens), Bildschirm teilen wie im 1:1-Anruf (eigene Kachel mit Symbol), CallKit, Anrufliste mit Gruppe | fertig | Kerntests (drei Swift-Clients über den Node, `CallSpotlightTests`), Oberfläche nur gebaut |
| Anrufe in verbundenen Netzen über die eigene Bridge (`FEATURE_NET_CALLS` 64): Sprache und Video, ein- und ausgehend, Anrufliste und Hinweis im Chat aus den Ereignissen der Bridge | fertig | Kerntests mit nachgebildeter Bridge, Oberfläche nur gebaut |
| Videoqualität der Anrufe (Niedrig, Mittel, Hoch) | fertig | Kerntests (Profile) |
| App-Sperre (Face ID/Code), „Automatisch sperren“ (Sofort, Nach 1 Minute, Nach 30 Minuten) | fertig | Vektoren (Auswahl), Kerntests (`AppLockPolicyTests`), UI-Test `SettingsCallsUITests` |
| Datenschutz (zuletzt online/online, Lesebestätigungen, Tippen, wer zu Gruppen hinzufügt, unbekannte Anrufer stumm, Kartenausschnitte, Live-Standorte, Blockierte, Standard-Nachrichtendauer neuer Chats und Gruppen – auch im Abgleich eigener Geräte, beim Koppeln und Umziehen), Chat-Sperre (Face ID, Geheimcode; gesperrte Chats nicht in Widgets, Kurzbefehlen, Teilen-Vorschlägen, Teilen-Erweiterung, Weiterleiten und Mitteilungen mit Absender), Speicher verwalten | fertig | Vektoren (Geheimcode, Standard-Nachrichtendauer), Kerntests, Simulator (Einstellungsseiten, `SettingsCallsUITests`) |
| Chat exportieren (Text bzw. ZIP wie die App, Teilen oder Dateien) | fertig | Vektoren (Text, Namen, ZIP) |
| Backup im Format der App (Dateien, iCloud Drive, Teilen), automatisch täglich/wöchentlich in einen Ordner (BGProcessingTask, die neuesten N, auf Wunsch ohne empfangene Videos), Wiederherstellen in der Einrichtung und in den Einstellungen, „Konto übertragen“; Android-Backups kommen vollständig herüber – Kontakte, Chats und Gruppen (auch anonyme), Communitys, verbundene Netze ohne neue Kopplung, Status, Feed, Geplantes samt Medien, Anrufliste, Sticker, Chatlisten, Hintergründe, Notfallkontakte (Ausnahmen: [Annahmen](#annahmen)) | fertig; Android-Backups nicht mit der Datei eines echten Handys geprüft | Vektoren in beide Richtungen (`kotlin-backup-room.json`, `ios-backup-room.json`), Room-Schema 59 mit Prüfung jeder Tabelle, Kerntests (auch kaputte Dateien, voller Speicher, Fälligkeit, Namen, Aufräumen, ohne Videos), Simulator (Einstellungsseiten), Ablauf des Wiederherstellens nur gebaut |
| Konto umziehen direkt aufs neue Handy (Einrichtung „Vom alten Handy übertragen“, Einstellungen → Konto übertragen → „Auf neues Handy umziehen“): QR-Code oder sechsstellige Zahl, Auswahl mit bzw. ohne Medien und Videos, Bestätigung mit Face ID/Code, nur über WLAN oder Bluetooth (nie über den Node, nur lokale Adressen, Link fragt erst nach), Fortsetzen nach Abrissen, Festhalten erst nach STAGED; das alte Handy hält ab der Bestätigung (Engine, Postfach, Erweiterungen) und setzt sich danach zurück, das neue lädt mit „Konto umgezogen“. iPhone → iPhone, Android → iPhone (derselbe Weg wie ein Android-Backup: das ganze Konto, siehe Zeile darüber) und iPhone → Android (Umzugsdatei der App mit Room-Datenbank 59 und DataStore, im selben Umfang) | fertig (ohne eigenen Hotspot); iPhone ↔ Android nicht mit einem echten Android-Handy geprüft | Vektoren in beide Richtungen (`IosMoveVectorsTest`, `IosRoomVectorsTest`: Umzugsdatei des iPhones auf der JVM mit dem Code der App geöffnet), `MoveCodeTest` und `MoveSessionTest` portiert, ganzer Umzug zwischen zwei Kernen (`MoveFlowTests`: iPhone → iPhone, Android-Archiv → iPhone; `RoomFlowTests`: iPhone → nachgebildetes Android-Handy), UI-Test `MoveUITests` ohne Gegenstelle |
| Kontakte finden (Argon2id, Verzeichnis der Nodes, Adressbuch) | fertig | Vektoren, Ende-zu-Ende gegen den Node |
| Mehrere Geräte: eigene signierte Geräteliste (Hauptgerät), Gerätelisten von Kontakten, Umschläge je Gerät (`md`), Zweitgeräte von Kontakten direkt (`mdd`), Gruppenstände von Zweitgeräten; iPhone als Hauptgerät eigener Zweitgeräte: Abgleich in beide Richtungen (`own` mit Uhren), Lückenfüller (`GAP`), Brücke (`bridged`) und Weiterreichen, Geräteseite (Umbenennen, Entfernen, „Abgleich jetzt“); Koppeln iPhone → iPhone/iPad („Gerät hinzufügen“ am Hauptgerät, „Mit bestehendem Konto verknüpfen“ bei der Einrichtung: QR-Code, Kopplungsdatei mit Vorschaubildern oder voller Größe, Fortsetzen nach Abriss und nach einem Neustart der App, neue Liste, Vorab-Versiegeln an das koppelnde Gerät ab dem Schnappschuss); „Fotos in voller Größe laden“ am Zweitgerät (`FETCH` an das Hauptgerät, jedes eigene Gerät liefert über WLAN/Bluetooth, Fehlendes 3 Tage „nicht verfügbar“); iPhone-Hauptgerät → Android-Gerät (Kopplungsdatei der App mit Room-Datenbank 59, `Devices/Room/`); Android-Hauptgerät → iPhone/iPad (Kopplungsdatei der App, Room, geprüft und übernommen); iPhone/iPad als Zweitgerät (eigener Geräteschlüssel neben dem Konto, `mdd` mit Liste und Push, über das Hauptgerät an ältere Kontakte mit „Wartet auf dein Hauptgerät“, Brücke, eigener Abgleich und Lückenfüller, Feed mit Geräteschlüssel signiert, Backup ohne Kontoschlüssel, Sammel-Ablage, Abmelden mit Zustellquittung, entfernt → Daten löschen, Gruppen und Communitys gründen und verwalten samt Moderation – signiert mit dem Geräteschlüssel samt Liste, Beitrittsanfragen nach der Regel der App); Anrufe auf allen Geräten (`FEATURE_DEVICE_CALLS`); Pseudonyme anonymer Gruppen auf allen eigenen Geräten (`FEATURE_DEVICE_GROUPS`: Übergabe nur in der Nähe, Frame `PSEUDONYM`, danach Weiterreichen über `pseudo`); Hauptgerät übertragen („Zum Hauptgerät machen“ in beide Richtungen, nur über WLAN/Bluetooth, Face ID/Code, Abbrüche klären sich beim nächsten Verbinden), Hauptgerät übernehmen aus einem Backup des Hauptgeräts bzw. ohne Bestätigung, ersetztes Hauptgerät (erkennt die neuere Liste, auch über die zweite Verbindung, verbindet sich nicht mehr, „Daten löschen“), „Mit anderem Konto verknüpfen“ | fertig – Koppeln, Übertragen und Nachladen zwischen iPhone und Android nur über Vektoren und nachgebildete Gegenstellen geprüft | Vektoren in beide Richtungen (Listen, Signaturen, `md`, `mdd`, `own…`, `bridged`, `GAP`, Gruppen, Kopplung, Room-Kopplungsdatei in beide Richtungen (`IosPairRoomVectorsTest`, `IosRoomVectorsTest`), `FETCH` und Nachlade-Datei, Feed-Gerätesignaturen, Gruppen-, Moderations- und Community-Signaturen eines Zweitgeräts; `DEVICE_STATE`, `END` anderswo, `pseudo`, `PSEUDONYM`, Listen der Übertragung und Übernahme, HANDOVER-Nachrichten, HandoverExtras aus der App), Regeltests, Kopplungs- und Übertragungsprotokoll der App portiert, Kerntests (Tablet als Zweitgerät, auch der Anrufe, der Übergabe eines Pseudonyms und der Gruppen, Moderation und Communitys; ganze Kopplung zweier iOS-Kerne mit Betrieb als Zweitgerät und vorab Versiegeltem; Nachladen zwischen zwei Kernen; Android-Hauptgerät nachgebildet über das Kopplungsprotokoll, ebenso ein Android-Gerät am iPhone-Hauptgerät; Übertragen hin und zurück, Übernahme aus einem echten Backup, ersetztes Hauptgerät), UI-Test der Einstiege; nicht gegen die echte App gekoppelt oder übertragen |
| NFC: Kontaktkarte vom Android-Handy lesen („Mein Code“) | fertig, nur in diese Richtung (ein iPhone kann kein NFC-Tag sein) | nur gebaut (Simulator ohne NFC) |
| Desktop-Kopplung | nicht für iOS (siehe [Grenzen](#grenzen-von-ios)) | – |
| Widgets (Chat, Chats, Kontakte; Start- und Sperrbildschirm), Kurzbefehle und Siri (App Intents), Vorschläge im Teilen-Menü, App-Kurzbefehle am Symbol, Mitteilungen als Unterhaltung (Communication Notifications); ohne blockierte und gesperrte Chats | fertig | Kerntests (Schnappschuss), Oberfläche nur gebaut |
| Teilen an Chats (bis 30 Teile, „Zuletzt kontaktiert“ und „Weitere Chats“ mit Bildern, Bildunterschrift und Qualität je Foto/Video, ein Manifest für alle Chats, Vorschlag aus dem Teilen-Menü vorgewählt, Zeile „Mein Status“), „Als Status teilen“ (Text, Fotos und Videos, je im Status-Editor), Weiterleiten mit Bildern, Teilen aus MeshUp heraus | fertig (Text landet nicht im Eingabefeld: eine Erweiterung kann die App nicht öffnen) | Kerntests (Ziele, Manifest), Oberfläche nur gebaut |
| Verbundene Netze über die eigene Bridge: Kopplung (Link, QR-Code, `meshup://bridge?…`), Konten und Anmeldung (Eingaben, Code, QR-Code, Cookie-Login), Netz-Chats mit Medien, Mitgliedern, Lesemarken (in Matrix-Gruppen die Bilder der Leser unter der Nachricht und „Gelesen von N Personen“), eigenen Emoji der Netze (Steam, Discord, Matrix: als Bild im Text, groß und in Reaktionen), Online-Status, Einladungen (auch WhatsApp-Communitys), Umfragen, Blockieren, Status (anzeigen, antworten, eigene auch als WhatsApp-Status), Communitys im Community-Tab, Chatinfo wie die App (Medien, Markierte, stumm, archiviert, Favorit, Hintergrund, Sperre, exportieren, leeren, blockieren) mit Mitgliederverwaltung (hinzufügen aus den Kontakten, per Nummer oder ID, entfernen, bannen und entbannen, Einladungen zurückziehen, Admins und Moderatoren) und Gruppeneinstellungen, Communitys verwalten (anlegen, bearbeiten samt Bild, Gruppen anlegen, hinzufügen und herausnehmen, Mitglieder, einladen, Einladungslink, eingehende Einladungen), „Medien sofort laden“ und „Online-Status austauschen“, Suche und neuer Chat im Netz, „gelesen von allen“ in Gruppen, Medien ohne Prüfsummen, vergessene Medien-Angebote beim Gateway wiederherstellen (`media_restore`, `medialocate.v1`) bzw. „Im Netz nicht mehr vorhanden“ | fertig, auch Anrufe über die Bridge (ohne Anpinnen von Nachrichten – geht auch in der App nicht über die Bridge) | alle net-*-Vektoren byte-genau, Kerntests mit nachgebildeter Bridge, UI-Test `NetworksUITests` (Chatinfo, Mitglieder, Communitys, Schalter) gegen eine erfundene Bridge in der App; nicht gegen eine echte Bridge, der Rest der Oberfläche nur gebaut |
| Bluetooth LE (L2CAP wie die App; iPhone wählt Android an, iPhones finden sich über ein GATT-Merkmal) | fertig, nur im Vordergrund | Regeltests, nur gebaut (Simulator ohne Bluetooth) |
| WLAN (Bonjour `_meshup._tcp`, TCP 47474; Schalter „WLAN & Hotspot“), feste Adressen (host:port, etwa über VPN), Netzwechsel in Sekunden (NWPathMonitor, Ping der alten Verbindung, Tunnel übernimmt) | fertig | Listener gegen JS, Regeltests, Bonjour nur gebaut |
| Reiter „In der Nähe“: verbundene Konten (Chat, Anruf, Hinzufügen), Stand von WLAN, Bluetooth und Mesh-Node, eigene Nachrichten unterwegs je Chat mit Grund, „Warum noch nicht zugestellt?“ an der Uhr | fertig, mit Mesh-Weiterleitung für andere (solange die App offen ist) | Regel- und Speichertests, Weiterreichen über drei Kerne (`MeshRelayTests`); mit echten Geräten offen |
| Proxy (SOCKS5/HTTP CONNECT, Link einfügen, „Verbindung testen“, ohne Rückfall auf direkt, auch in den Erweiterungen), Nodes von Kontakten nutzen (Gast), Postfach abschaltbar | fertig | Kerntests mit Test-Proxy und zwei Kernen am Node |

Inhalte, die iOS noch nicht kennt (etwa aus neueren App-Versionen), zeigt es als Hinweis „in dieser Version noch
nicht unterstützt“ bzw. verwirft sie still wie ältere App-Versionen – der Umschlag wird trotzdem quittiert.

## Grenzen von iOS

- **Mesh-Weiterleitung nur, solange die App offen ist.** Das iPhone trägt wie die App verschlüsselte Umschläge anderer weiter
  (`Engine/MeshRelay.swift`, eigene Tabelle `carried_envelopes`, Grenze 16 MB bis 1 GB unter „Speicher und Daten“, abschaltbar;
  Hello `relay: true`) – aber iOS hält WLAN und Bluetooth im Hintergrund nicht offen, dann reicht es nichts weiter. Die
  Zustellgründe kennen kein „vor 3 Min. per Push geweckt“ – Weckrufe schickt der Node des Empfängers, sobald im Postfach etwas
  liegt.
- **Kein Dauer-Hintergrund.** iOS hält Verbindungen nicht offen, wenn die App nicht vorn ist. Beim Wechsel in den Hintergrund
  legt die App alles Wartende im Postfach der Empfänger ab (iOS gibt dafür rund 30 s), der Hintergrundabruf
  (`BGAppRefreshTask`, wann genau entscheidet iOS) holt das eigene Postfach und schickt Geplantes. Für „Antworten“ und „Als
  gelesen markieren“ an der Benachrichtigung (ebenso die Knöpfe an Feed und Einladungen und den Kurzbefehl „Nachricht senden“)
  weckt iOS die App nur kurz: Sie meldet erst fertig, wenn alles quittiert ist oder im Postfach des Empfängers liegt – höchstens
  20 s (`Messenger.deliverNow`). Verbindungen von vor dem Schlaf prüft sie dabei zuerst: Die Notification Service Extension meldet
  sich mit demselben Schlüssel am Node an, und der trennt dann die ältere.
- **Wecken nur über APNs.** Mit APNs am eigenen Node (`relay/src/apns.js`) nennt die App ihre Push-Adresse beim Einrichten
  des Postfachs und im Profil; der Node bzw. die Kontakte wecken darüber. Der Weckruf kommt ohne Inhalt (der Node kennt
  keinen) – die Notification Service Extension holt dann selbst das Postfach ab, verarbeitet es wie die App und zeigt
  Absender und Text. Reicht ihre Zeit nicht (rund 30 s) oder ist die App vorn, bleibt es bei „Neue Nachricht“; antippen öffnet
  die App, die abholt. App Group und Schlüsselbund-Gruppe dafür brauchen ein Apple-Team.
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
- **Mehrere Geräte:** Ein iPhone ist Hauptgerät seines Kontos – oder, mit „Mit bestehendem Konto verknüpfen“ von einem iPhone-
  oder Android-Hauptgerät gekoppelt, Zweitgerät (siehe unten). Das Hauptgerät signiert eine eigene Geräteliste (Version 1 beim
  ersten Start, nach dem Wiederherstellen eine Übernahme-Version), verteilt sie (Frame `DEVICES`, Umschlag `devices`) und nennt
  im Hello `FEATURE_DEVICE_LISTS`, `FEATURE_MULTI_DEVICE`, `FEATURE_DEVICE_SYNC`, `FEATURE_DEVICE_CALLS` und
  `FEATURE_DEVICE_GROUPS`: Kontakte mit mehreren Geräten bekommen jeden Inhalt je Gerät (`md`), ihre Zweitgeräte schreiben
  direkt (`mdd` mit angehängter Liste), Gruppenstände und Moderationen von Zweitgeräten gelten mit mitgeschickter Liste. Mit
  eigenen Zweitgeräten (Geräte der App in der eigenen Liste) gleicht es in beide Richtungen ab (`own`; je Wert gewinnt die
  letzte Änderung, logische Uhren): Nachrichten samt Bearbeiten, Löschen, Reaktionen, Stimmen, Anpinnen, Gelesen, Abgespielt und
  Einmal-Ansicht, Timer; Kontakte (Name, Blockieren; Entfernen nur empfangen), Chat-Schalter (angeheftet, stumm, Favorit,
  gesperrt, archiviert – Leeren und Löschen nur empfangen, iOS kann beides nicht), Profil, eigene Status samt Ansehen und Likes,
  Anrufliste, Konto-Einstellungen, eigene Chatlisten, Sticker, Broadcast-Listen und Gruppenstände mit Uhren. Anderswo Gelesenes
  verschwindet auch aus den Mitteilungen. Der Lückenfüller (Frame `GAP`, nur eigene Geräte) holt Verpasstes nach: Text 90 Tage,
  Medien 30 Tage, je Runde begrenzt, höchstens alle 6 Stunden, die erste, sobald sich ein neu gekoppeltes Gerät verbindet, von
  Hand mit „Abgleich jetzt“ auf der Geräteseite; Medien nur bis knapp 780 KiB je Stück (größere bleiben weg). Was Kontakte nur
  dem Hauptgerät schicken (ältere Versionen, veraltete Liste), reicht es als `bridged` weiter; was ein Zweitgerät an ältere
  Kontakte schreibt, versiegelt es als Konto neu (`relay`) und meldet die Zustellung zurück. Beitrittsanfragen entscheidet genau
  ein eigenes Gerät (`GroupSync.joinAction` der App): das Hauptgerät sofort (kam eine verspätet und gibt es weitere Geräte, nach
  15 s), ein Zweitgerät, das sie direkt bekam, nach 20 s – hat bis dahin ein anderes eigenes Gerät entschieden, bleibt es dabei;
  was über die Brücke kam, entscheidet das Hauptgerät. Eine Absage gilt für alle eigenen Geräte (keine zweite). Die Geräteseite
  listet die eigenen Geräte mit Stand und letztem Abgleich, benennt sie um (nur lokal) und entfernt sie (neue signierte Liste
  mit Widerruf). Anrufe klingeln auf
  allen Geräten eines Kontos, die das Merkmal nennen (schlafende per Push je Gerät); das erste Annehmen gewinnt, die anderen
  hören „Auf anderem Gerät angenommen“, Ablehnen beendet überall, und telefoniert ein eigenes Gerät, ist das ganze Konto besetzt
  (`DEVICE_STATE`). Ein Pseudonym (anonyme Gruppe) geht nur über eine direkte Verbindung in der Nähe (WLAN, Bluetooth, nie über
  den Mesh-Node) an ein eigenes Gerät, das `FEATURE_DEVICE_GROUPS` nennt – frühestens zehn Minuten nach dem Beitritt und nach
  einer zufälligen Wartezeit von 30 s bis 3 min ab dem Verbinden, also nur bei offener App auf beiden Seiten. Danach reichen die
  Geräte einander gesammelt (5–45 s) weiter, was an das Pseudonym ging und was sie als Pseudonym schickten (von P an einen
  Zustellschlüssel je Gerät, nie ins Postfach); frühere Nachrichten bleiben auf dem Gerät, das beigetreten ist. Anonyme Gruppen
  laufen nie über den Abgleich des Kontos und nicht über den Lückenfüller. Einen Live-Standort, den ein anderes eigenes Gerät
  teilt, zeigt iOS mit seinem Weg und kann ihn beenden, misst ihn aber nie selbst (`Location.device`). Laufende Status aus einem
  Netz (`own-net-story`) übergibt das Gerät mit der Bridge einmal je Zweitgerät (`net.storyHandoff`).
- **Eigene Geräte koppeln** (`Devices/Pairing/`, `Devices/Room/`): iPhone → iPhone/iPad, iPhone → Android und
  Android-Hauptgerät → iPhone/iPad. Einem iOS-Gerät (App-Version mit „ios-“ in INFO) schreibt ein iPhone-Hauptgerät eine
  iOS-Datenbank als Kopplungsdatei; einem Android-Gerät die Kopplungsdatei der App (`RoomArchive.writePair`, wie
  `PairingArchive.write`: Manifest mit `mode` „pair“ ohne `platform`, `account/settings.json` als `PendingSettings`, die
  Room-Datenbank Version 59 aus dem iOS-Speicher, Dateien wie `mediaCopy` – Vorschaubilder bzw. Fotos in voller Größe, Videos
  nie). Die App prüft die Plattform nicht und übernimmt sie wie ihre eigene. Beim iPhone bleiben dabei: anonyme Gruppen und
  Pseudonyme, Netz-Chats, Communitys selbst, Status, Notrufe, Live-Standorte, Inhalte von „Einmal ansehen“, Hintergründe,
  Hinweiszeilen (außer Anrufen; die App schreibt ihre eigenen), Entwürfe, Sterne, Geplantes und von fremden Feed-Beiträgen alle
  außer den neuesten 100 (wie `CLEANUP` und `feedCleanup` der App). Die Kopplungsdatei
  eines Android-Hauptgeräts (`AndroidPairImport.swift`) prüft iOS wie die App: an den Geräteschlüssel verschlüsselt, dieses
  Konto, `manifest.json` zuerst, Format und Room-Version höchstens 59 (neuere abgelehnt); es nimmt nur bekannte Einträge
  (`db/meshup.db`, `account/settings.json`, `files/…` der Ordner Profilbilder, Banner, Sticker, Emoji, Medien, Karten,
  Sprachnachrichten, Dateien, dazu die Feed-Zustände) – Schlüssel und Fremdes bleiben liegen; dann überträgt es die bereinigte
  Datenbank auf das iOS-Schema – Profil und die Konto-Einstellungen, die iOS kennt, Kontakte samt Nodes, Postfächern und
  Gerätelisten, Einzelchats, Gruppen und Broadcast-Listen mit Chat-Schaltern, den Verlauf über den Weg des Lückenfüllers (mit
  Reaktionen, Umfragen, Häkchen, Erwähnungen, Antworten, Threads, Alben, Dateiangeboten), geltende angepinnte Nachrichten,
  Anrufliste, eigene Sticker, Chatlisten, Feed (Folgen, Follower, Ausgeblendete, eigene Beiträge mit Kommentaren und Reaktionen,
  die neuesten der Zeitleiste; Signaturen geprüft) und die logischen Uhren. Was beim Hauptgerät bleibt: Chats aus Netzen
  (Bridge), Communitys, anonyme Gruppen und Pseudonyme, Status, Geplantes (wie `CLEANUP` der App), Hintergründe der Chats,
  Push-Adresse, Feed-Einstellungen und -Entwurf, eigene Emoji,
  Nachrichten blockierter Kontakte, Anruf- und Systemzeilen der App (jedes Gerät schreibt seine eigenen), die Originale von
  Rundnachrichten (nur die Kopien samt Liste) und abgelaufene Anpinnungen. Verbunden wird über die WLAN-Adressen im Code (nur
  lokale), Bonjour, Bluetooth oder einen Tunnel über den Mesh-Node; über den Node kommen nur Texte und Vorschaubilder. Was nur
  als Vorschau bzw. ohne Ton kam, merkt sich das Zweitgerät (`pair_missing`); „Fotos in voller Größe laden“ unter Verknüpfte
  Geräte holt es vom Hauptgerät (`Messenger+MediaFetch.swift` wie MediaFetch der App: `FETCH` mit höchstens 100 IDs, OFFER mit
  Inhalt FULL, Übertragung wie beim Koppeln, nur über WLAN/Bluetooth; dazu als Original gesendete Fotos wie jede P2P-Datei). Jedes
  eigene Gerät beantwortet `FETCH` eines eigenen Geräts (MediaServe: Nachlade-Datei `media.json` + `files/media|voice/…` an den
  Geräteschlüssel, `PairingMedia.swift`, oder gleich DONE), fremde bekommen CANCEL. Was das gefragte Gerät nicht hatte, zählt
  3 Tage nicht mit und wird erst dann bzw. bei einem anderen Gerät wieder angefragt (UnavailableMedia). Ab dem Schnappschuss
  versiegelt das Hauptgerät Abgleich, Brücke (still) und die laufenden Status vorab an das koppelnde Gerät
  (`Messenger+PairPreseal.swift`); sie kommen an, sobald es als Zweitgerät läuft. Ohne Datei für einen neuen Versuch fallen sie
  weg; ein fortsetzbarer Versuch bekommt sie weiter, auch nach einem Neustart. Status aus Netzen reicht iOS nicht vorab weiter
  (own-net-story kennt es nicht). Nach einem Neustart der App setzt das neue Gerät fort: der vorläufige Geräteschlüssel liegt
  im Schlüsselbund (`pair-device`), der Code bleibt derselbe, schon Übertragenes bleibt (höchstens 48 h, wie die Datei am
  Hauptgerät). Am neuen Gerät hält ein Übergangs-Kern ohne Datenbank alle Umschläge zurück; sie kommen beim Zweitgerät an.
- **Als Zweitgerät** (eigener Geräteschlüssel `device`, Konto `account` im Schlüsselbund): schreibt Kontakten mit
  Mehrgeräte-Version direkt (`mdd`, Liste bis zur Bestätigung, Push-Adresse), älteren über das Hauptgerät (`own` mit `relay`),
  empfängt `md` und die Brücke des Hauptgeräts, gleicht mit eigenen Geräten ab, Beitrittsanfragen entscheidet es nach der Regel
  der App (siehe oben). Bis das Hauptgerät einen Umschlag an ältere Kontakte abgeholt hat, zeigt die Nachrichteninfo „Wartet auf
  dein Hauptgerät“ (danach ✓). Feed-Beiträge und Kommentare signiert es wie die App mit dem Geräteschlüssel samt eigener, vom
  Konto
  signierter Liste; Gerätesignaturen anderer prüft iOS gegen deren Liste (ein widerrufenes Gerät gilt nicht). Weiterreichen von
  Kommentaren, Löschen und Bearbeiten an Follower, die Begrüßung neuer Follower und der gebündelte Stand (Likes, Kommentare,
  Umfrage) an die Follower bleiben beim Hauptgerät. Backup wie die App: ohne Kontoschlüssel, im Manifest `secondary` mit dem
  Geräteschlüssel – Wiederherstellen lehnt so ein Backup ab („Backup eines Zweitgeräts“). Was an mehrere geht, legt es in die
  Sammel-Ablage, der Verweis in derselben Absender-Hülle. „Abmelden“ schickt `devices-leave` ans Hauptgerät und wartet bis zu 12
  s auf dessen Quittung; erst dann löscht es alle Kontodaten (wie nach einem Umzug) – kam keine, sagt es, dass das Gerät am
  Hauptgerät unter „Verknüpfte Geräte“ zu entfernen ist, und löscht nach „OK“. Steht es nicht mehr in der Liste, fragt es nach
  und löscht ebenso. Gruppen und Communitys verwaltet es wie die App auf einem Zweitgerät
  (`Groups/Messenger+GroupDevices.swift`): Gründer neuer Gruppen und Communitys ist das Konto; Stände, Ernennungen und
  Moderationen signiert es mit dem Geräteschlüssel samt eigener Liste (signiert das Hauptgerät später als Konto, ersetzt es die
  Ernennungen des Zweitgeräts); Moderationen, ein neues Einladungsgeheimnis, Community-Stände und das Verlassen einer Gruppe
  gehen auch an die eigenen anderen Geräte. Nach einer Moderation zieht nur das Hauptgerät des Admins den neuen Stand nach,
  Zählstände der Ankündigungen verteilt nur das Hauptgerät des Verfassers.
- **Hauptgerät übertragen und übernehmen** (`Devices/Handover/`, Account/Handover*): Ein Neustart heißt auf iOS, den Kern
  anzuhalten und neu zu laden – die App beendet sich nicht; beim Laden wechseln die Schlüssel (vor dem Öffnen des Kerns). Bis
  dahin hält die Umzugs-Sperre den Kern an (nur PING und Kopplungs-Frames), endet die App vorher, übernimmt der nächste Start.
  Übertragen und die Rückfrage am Zielgerät laufen nur bei offener App (wie das Koppeln: etwas Zeit im Hintergrund); offene
  Stände klären sich beim nächsten Verbinden. Das Mailbox-Geheimnis entsteht beim Rollenwechsel neu (wie beim Koppeln). Ein
  Backup des Hauptgeräts auf einem Zweitgerät *wiederherzustellen* macht es nicht zum Hauptgerät (Schlüsselbund `device`/
  `account` hat Vorrang) – dafür gibt es „Hauptgerät übernehmen“, das aus dem Backup nur den Kontoschlüssel liest. Übertragen
  und Übernehmen fragen nicht nach der Plattform: Seit ein iPhone-Hauptgerät auch Android-Geräte koppelt, kann es das
  Hauptgerät an ein Android-Zweitgerät übertragen und umgekehrt (ein Android-Hauptgerät an ein gekoppeltes iPhone); übernehmen
  geht aus Backups beider. Geprüft sind die HANDOVER-Nachrichten, Listen, Versionen und HandoverExtras Byte für Byte gegen die
  App (`HandoverVectorTests`) und der ganze Ablauf zwischen zwei iOS-Kernen – nicht gegen die App selbst und nicht mit echten
  Geräten. „Mit anderem Konto
  verknüpfen“ löscht wie Abmelden (AccountReset) und öffnet danach „Mit bestehendem Konto verknüpfen“ (mit Erklärung und „Code
  anzeigen“, nicht gleich mit dem Code) – nur im selben Lauf der App (der Vermerk liegt im Speicher, weil das Zurücksetzen auch
  die UserDefaults löscht). Face ID/Code vor dem Übertragen und Löschen gibt es nur, wenn das Gerät gesichert ist.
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
- **Bildschirm teilen** außerhalb der App geht nur über die Broadcast Upload Extension `MeshUpScreenShare` mit App Group
  (also ein Apple-Team, App-ID `eu.threedns.meshup.ios.screenshare` mit der Gruppe `group.eu.threedns.meshup.ios`); gestartet
  wird sie über das Auswahlfeld des Systems („Übertragung starten“). Ohne sie (Simulator, ohne Signatur) gibt es nur „Nur
  MeshUp“ – das nimmt nur auf, solange MeshUp vorn ist; im Hintergrund bleibt bei der Gegenseite das letzte Bild stehen.
- **Konto umziehen:** Den Hotspot des neuen Handys betritt ein iPhone nicht selbst – `NEHotspotConfiguration` braucht die
  Berechtigung „Hotspot Configuration“ (also ein bezahltes Apple-Team und eine Begründung für die App-Prüfung). Nennt der Code
  einen Hotspot (Android als neues Handy), zeigt die Seite Name und Passwort; man verbindet sich unter Einstellungen → WLAN, die
  Seite wartet bis zu 3 Min. Ein iPhone als neues Handy kann keinen Hotspot öffnen (keine API) – beide müssen ins selbe WLAN,
  sonst findet Bluetooth sie (langsam). Vom iPhone auf ein Android-Handy schreibt das iPhone die Umzugsdatei der App
  (`RoomArchive.writeMove`, wie `AccountBackup.export`: Manifest, Kontoschlüssel, Pseudonyme mit ihrem Schlüssel, DataStore mit
  Profil, Konto-Einstellungen, Notfallkontakten und Hintergrund, Room-Datenbank 59, Dateien samt fertiger P2P-Dateien im Format
  der App); `stageImport` der App nimmt sie, weil sie die Plattform nicht prüft. Das iPhone setzt sich danach zurück – beim
  Umzug fehlt nur, was die Seite vorher nennt: Benachrichtigungen, Design, eigene Nodes, App-Sperre, der Geheimcode für
  gesperrte Chats (sie bleiben gesperrt, nur mit Face ID bzw. Gerätesperre; auch die App nimmt ihn in keine Datei auf) und
  „Kontakte finden“; ein eigener Live-Standort oder Notruf, der gerade läuft, endet. Lässt sich etwas aus der Datenbank nicht
  lesen, bricht der Umzug ab, statt es still wegzulassen. Von Android aufs iPhone geht der Umzug denselben Weg wie ein
  Android-Backup (`AndroidMoveImport`, siehe [Annahmen](#annahmen)). iPhone → iPhone nimmt die ganze Datenbank mit, dazu die
  Hintergründe der Chats (`ios/wallpaper-import/` in der Umzugsdatei und im Backup, `WallpaperHandover`). Beide
  Richtungen mit Android sind nur gegen nachgebildete Gegenstellen und den Code der App
  auf der JVM geprüft, nicht mit einem echten Android-Handy. Einen Vordergrunddienst gibt es nicht:
  Während des Umzugs bleibt der Bildschirm an; im Hintergrund bleiben rund 30 s, danach setzt der Umzug fort, sobald die App
  wieder vorn ist (das alte Handy versucht es 3 Min. lang). Neu starten kann sich eine iOS-App nicht: Das neue Handy lädt den
  Kern mit dem übernommenen Konto neu, das alte löscht Datenordner, Schlüssel und Einstellungen und zeigt die Einrichtung.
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
| Verbindung | `MSHU` 0x01, Noise_XX mit Prolog `MeshUp-link/1`, Hello `{name, relay: true (abschaltbar), features: 16383}` mit Info bzw. `aboutHidden` und Prüfsummen der Profilbilder – die Gerätebits `FEATURE_DEVICE_LISTS` (1), `FEATURE_MULTI_DEVICE` (2), `FEATURE_DEVICE_SYNC` (4), `FEATURE_DEVICE_CALLS` (8) und `FEATURE_DEVICE_GROUPS` (16) (siehe Mehrere Geräte), `FEATURE_NETWORKS` (32), `FEATURE_NET_CALLS` (64) und `FEATURE_NET_BATCH` (128) (net-* der eigenen Bridge, gebündelte Schnappschüsse), `FEATURE_GROUP_SIGNATURES` (256), `FEATURE_COMMUNITIES` (512), `FEATURE_COMMUNITY_INVITES` (1024), `FEATURE_SHARED_CONTENT` (2048, Sammel-Ablage), `FEATURE_ANNOUNCE_TALLY` (4096, Reaktionen und Stimmen in Ankündigungsgruppen nur an die Admins) und `FEATURE_FEEDS` (8192). Sonst behandelt die App ihn wie eine ältere Version und schickt nur, was jede versteht. Die Merkmale der Gegenstellen merkt sich der Kern (`peerFeatures`). Über WLAN, Bluetooth (L2CAP) und Mesh-Node gleich |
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
                              Netze), Bluetooth/ (Einstellung), Nearby/ („In der Nähe“, Zustellgründe), Connections/ (Proxy,
                              Gast-Nodes, Postfach), Contacts/ (Kontaktanfrage aus der Gruppe), Notifications/ (folgen dem
                              Stand, Einstellungen, Fotos), Account/ (Backup, Umzug, Koppeln, Hauptgerät übertragen), Calls/,
                              Status/
    Social/, Views/Social/    FeedModel und CommunityModel, Oberflächen für Broadcast-Listen, Feed und Communitys
  NotificationService/        Notification Service Extension: holt beim Weckruf das Postfach ab, zeigt Absender und Text
  ShareExtension/             Teilen-Erweiterung „An Chats teilen“ (Ziele, Bildunterschriften, Qualität)
  ShareStatus/                Teilen-Erweiterung „Als Status teilen“ (und ShareAdditions für beide Teilen-Erweiterungen)
  ScreenShare/                Broadcast-Erweiterung „Ganzer Bildschirm“ (Bildschirm teilen im Videoanruf, Bilder per Socket an die App)
  Widgets/                    Widget-Erweiterung (WidgetKit, eigener String Catalog)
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
      Community/              Communitys (MeshCommunities.kt, CommunityInvites.kt), Zählstände (Tallies.kt), Merkmale, Hinweise
      Feeds/                  Feed (Feeds.kt): Inhalte, Signaturen, Regeln, Zeitleiste
      Fan/                    Sammel-Ablage (SharedContent.kt, FanStore, FanPlan, MailboxRules): Blob, Verweis, Ablage, Empfang
      Chats/                  Umfragen, Live-Karte, Geplantes, Sticker, Emoticons und Formatierung, Chat-Links
      Lottie/                 Lottie-Sticker lesen, auswerten und zeichnen (Core Graphics)
      Stickers/               Bilder laufender Sticker, Packen, Standbilder, Maske des Sticker-Editors
      Media/                  Fotos, Videos, Sprachnachrichten (Opus), Karten; Dateien über P2P (FileTransfers, FileCrypto)
      Calls/                  Anrufe 1:1 und in Gruppen, auf allen Geräten eines Kontos, Signale, ADPCM, Funkgerät, Notruf
      Status/                 Status (StatusPayload, StoryRules), Videos als P2P-Datei
      Profile/, Contacts/     Profil, Bilder und Sichtbarkeit; Kontaktanfragen
      Privacy/                Datenschutz-Einstellungen, Chat-Sperre (Geheimcode)
      Notifications/          Regeln der Mitteilungen (folgen dem Stand), Gruppierung, Bilder
      Devices/                Mehrere Geräte: Gerätelisten, Routing (`md`/`mdd`), Abgleich (`own`), Lückenfüller (`GAP`),
                              Pairing/ (Koppeln, Android-Kopplungsdatei, Nachladen), Room/ (Datenbank der App lesen und
                              schreiben: Android-Backup, Umzug), Handover/ (Hauptgerät übertragen), Move/ (Umzug)
      Backup/, Archive/       Backup im Format der App (Android-Backups: Devices/Room/), Zeitplan; ZIP und Inflate
      Export/, Discovery/     Chat exportieren; Kontakte finden (Argon2id, Verzeichnis der Nodes)
      Share/, Shared/         Teilen-Ziele; App Group und Widget-Schnappschuss für die Erweiterungen
      Usage/                  Speicher verwalten
    Tests/MeshUpCoreTests/    Vektor-, Speicher- und Ende-zu-Ende-Tests; Vectors/kotlin-extra.json
    Tests/Interop/peer.js     Gegenstelle für die Ende-zu-Ende-Tests: lokaler Mesh-Node + Gerät mit relay/src/mesh
  tools/demo-peer.js          lokaler Mesh-Node mit einer Gegenstelle zum Ausprobieren im Simulator
  tools/android-ui-interop.js iOS-Simulator ↔ Android-Emulator über die Oberflächen beider Apps, mit Bildschirmfotos
  tools/vectors/gen.sh        erzeugt Vectors/*.json über die Tests in app/src/test/…/meshup/ios/ der Android-App
```

Keine Fremdabhängigkeiten: CryptoKit (X25519, ChaCha20-Poly1305, SHA-2, HMAC, Ed25519-Prüfung), Network.framework und SQLite
bringt das System mit. Nur das Signieren mit XEdDSA rechnet der Kern selbst (CryptoKit kann nicht mit einem gegebenen
Skalar signieren) – nach TweetNaCl, gemeinfrei, gegen die Vektoren der App geprüft. Im MVP wird damit noch nichts signiert.

## Installieren

Jeder Push auf `main`, der `ios/` betrifft, baut die App neu ([Workflow](../.gitea/workflows/ios.yml), `ziel=alles`): signiertes und
unsigniertes `.ipa` ans Release [`nightly`](https://git.3dns.eu/dom1nic/meshup/releases/tag/nightly), danach TestFlight. Dort
bekommen die Tester aller Gruppen der App „MeshUp“ den Build.

### Per Link in Safari (Ad Hoc)

Auf dem iPhone **in Safari** (nicht in Chrome oder einer anderen App) diese Adresse in die Adressleiste einfügen und öffnen:

```
itms-services://?action=download-manifest&url=https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/MeshUp-iOS-manifest.plist
```

iOS fragt, ob „git.3dns.eu“ die App „MeshUp“ installieren darf → **Installieren**; sie lädt dann im Hintergrund auf den
Home-Bildschirm. Der Link bleibt gleich und liefert immer die neueste Nightly. Gitea macht daraus keinen anklickbaren Link, daher
kopieren und einfügen (er steht auch im Text des Releases).

Das geht nur auf iPhones, die beim Bauen schon im Team registriert waren – das Ad-Hoc-Profil zählt die Geräte einzeln auf (dieselben
wie bei 3DNS Meet). Ein neues iPhone:

1. **Registrieren:** im Apple-Developer-Portal unter Certificates, Identifiers & Profiles › Devices › „+“ mit seiner UDID (der Finder
   am Mac zeigt sie beim Klick auf die graue Zeile unter dem Gerätenamen). Oder per USB an den Mac mit dem Runner, „Diesem Computer
   vertrauen“, Entwicklermodus einschalten und einen Lauf mit `ziel=iphone` starten – Xcode trägt es selbst ein.
2. **Neu bauen:** Lauf mit `ziel=ipa` starten. Ein älteres `.ipa` lässt sich auf dem neuen Gerät nicht installieren.

Wenn es nicht klappt:

- **„MeshUp“ kann nicht installiert werden** bzw. **„Integrität kann nicht überprüft werden“:** Das iPhone fehlt im Profil dieses
  Builds – die zwei Schritte oben.
- **Nichts passiert:** Die Adresse muss in Safari geöffnet werden; aus Notizen oder Chats heraus öffnet iOS sie nicht immer.
- **Bleibt bei „Warten …“ stehen:** WLAN prüfen und die Adresse erneut öffnen; das `.ipa` hat rund 40 MB.

### Unsigniert

`MeshUp-iOS-unsigned.ipa` aus demselben Release mit [Sideloadly](https://sideloadly.io) oder [AltStore](https://altstore.io) und der
eigenen Apple-ID signieren. Mit einer kostenlosen Apple-ID läuft die App 7 Tage; Push, Anrufe per VoIP-Push und die App-Gruppe (Teilen
aus anderen Apps, Widgets) fehlen, weil diese Berechtigungen dem Team der App gehören.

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
- **Antworten bei geschlossener App** (`UnattendedDeliveryTests`, ebenso gegen Node und Gegenstelle): „Als gelesen“ und Antwort liegen
  beim Fertigmelden im Postfach – frisch gestartet, nachdem die Erweiterung die Verbindung übernommen hat, und über Verbindungen,
  die stumm sind, aber noch offen aussehen.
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
  `wake.apns`, im Profil und beim Einrichten des Postfachs; Ablage bei abwesendem iOS weckt über APNs. Nach einem Neustart bleibt
  die Adresse, ohne neues Profil an die Kontakte (`testPushAddressSurvivesRestart`, `PushAddressTests`).
- **Speicher** (`StoreTests`): Chatliste, Gelesen, Haken nur nach vorn, Umschläge, Grabsteine, Neustart, Schlüsselbund.
- **Chatliste und Chats verwalten** (`ChatDeleteTests`, `ChatFilterOrderTests`, `ChatFilterVectorTests`): Leeren behält Chat
  und Einstellungen; Löschen blendet einen Einzelchat bis zur nächsten Nachricht aus und nimmt Einstellungen, Listen und
  Geplantes mit, eine aktive Gruppe wird verlassen; Leeren und Löschen gehen ans Tablet (Broadcast-Liste mit UUID), ein auf dem
  Tablet gelöschter Chat verschwindet hier nur ohne neuere Nachrichten; Kontakt löschen und „Namen ändern“, „@“, gemeinsame
  bzw. eigene Admin-Gruppen, Broadcast-Liste markieren, planen, exportieren und leeren, die Karte „Telefonnummer
  verknüpfen?“. `ChatFilterOrderTest` und `ChatFilterNetworksTest` der App portiert (ohne die Kopplungs-Fälle),
  `Vectors/kotlin-chatfilter.json` aus `IosChatFilterVectorsTest.kt` (Reihenfolge, Verschieben, Ausblenden, Kodierung).
  UI (`ChatListUITests`, ohne Gegenstelle): Kontakt aus einer Karte, Chat leeren, Kontaktinfo (gemeinsame Gruppen, „Gruppe
  mit … erstellen“, „Namen ändern“, „Kontakt löschen“), Entdecken-Karte, Auswahl und Löschen, Suche nach Namen, „Neuer Anruf“;
  in einer Gruppe „Gruppenanrufe“ aus, Chip ausblenden mit „Rückgängig“, „Listen ordnen“, Anheften über die Auswahl.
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
  Verwaltung (`NetManageTests`): die Regeln aus `NetMembersTest`, `NetModeratorsTest`, `CommunityMembersTest` und
  `NetCommunityTest` portiert (was Netz und Rolle zulassen, Aktionen am Mitglied, Reihenfolge und Suche, Namen, Links); mit
  nachgebildeter Bridge entfernen, ablehnen, per Nummer einladen, Gruppeneinstellungen, Community anlegen, Gruppe darin,
  verknüpfen, umbenennen, Einladungslink, Einladungen annehmen und ablehnen, beide Schalter. `NetworksUITests` bedient
  Chatinfo, Mitglieder, Communitys und Schalter im Simulator; die Bridge dazu spielt ein zweiter Kern in der App
  (`NetTestBridge`, nur Debug, Startargument `-MeshUpNetTestBridge YES`).
- **Mehrere Geräte** (`DeviceVectorTests`, `OwnSyncVectorTests`, `OwnSyncRulesTests`, `GapSyncTests`,
  `OwnSyncMessengerTests`): Vektoren aus `IosDevicesVectorsTest.kt` und `IosOwnSyncVectorsTest.kt`
  (`Vectors/kotlin-devices.json`, `Vectors/kotlin-ownsync.json`: Listen, Hüllen, `own…`, `bridged`, `GAP`) Byte für Byte; die
  Regeltests der App (Uhren, Kontakte, Chats, Einstellungen, Gruppen, Broadcast- und Chatlisten, Lückenfüller) portiert; ein
  Hauptgerät-Kern mit einem Tablet als zweitem Schlüssel seiner Liste: Abgleich in beide Richtungen, eigene Status, Brücke,
  Weiterreichen mit Rückmeldung, Absage einer Beitrittsanfrage, eine Runde des Lückenfüllers (Regeln und Speicher, ohne den
  Weg der Frames über eine Verbindung). Nicht gegen die echte App geprüft; die Geräteseite ist nur gebaut.
- **Koppeln und Zweitgerät** (`PairCodeTests`, `PairVectorTests`, `PairingSessionTests`, `PairingArchiveTests`, `PairFlowTests`,
  `SecondaryRoutingTests`, `FetchVectorTests`, `MediaFetchTests`, `MediaFetchFlowTests`, `PairPresealTests`; UI `PairUITests`):
  Vektoren aus `IosPairVectorsTest.kt` (`Vectors/kotlin-pair.json`: Codes und wie
  sie gelesen werden, mac, Nachweis, Nachrichten, PairContent, Manifest) Byte für Byte, `PairCodeTest` und `PairingSessionTest`
  der App portiert (Erfolg, Ablehnen auf beiden Seiten, Obergrenze, Widerruf, falsches Geheimnis, Lücken, manipulierte Liste,
  Auswahl, nur Mesh-Node, Fortsetzen, Abbrechen, Unterbrechen); Bereinigen und Vorschaubilder der Kopplungsdatei; ein ganzer
  Ablauf zweier iOS-Kerne über einen Speicher-Strom (Code, Rückfragen, Datei, neue Liste, Übernehmen als Zweitgerät, danach:
  Nachricht einer Kontaktin auf beiden Geräten, Brücke für einen älteren Kontakt, Zweitgerät schreibt beiden, Lückenfüller holt
  Späteres nach, Abmelden); ein iPhone-Hauptgerät koppelt ein nachgebildetes Android-Gerät (`RoomFlowTests`). Android-Hauptgerät → iPhone
  (`AndroidPairImportTests`): eine Room-Datenbank aus `IosPairRoomVectorsTest.kt` (`Vectors/kotlin-pair-room.json`, vom Schema
  der App erzeugt) samt Kopplungsdatei geprüft (fremder Geräteschlüssel bzw. fremdes Konto abgelehnt, nur erlaubte Einträge) und
  übernommen – die Ablehnung einer zu neuen Room-Version ist nicht eigens getestet; das Kopplungsprotokoll mit einer
  nachgebildeten Android-Gegenstelle (Hooks wie `PairingPrimary` der App) bis zum Übernehmen mit neuer Liste. Fortsetzen nach
  Neustart (`PairResumeTests`: derselbe Code, Schlüssel aus dem Schlüsselbund, schon Übertragenes bleibt, nach 48 h verworfen).
  Nachladen: Vektoren aus `IosFetchVectorsTest.kt` (`Vectors/kotlin-fetch.json`: FETCH mit 100 IDs, OFFER mit FULL, ACCEPT,
  DONE, CANCEL Byte für Byte, welche Pfade als volle Größe gelten, `media.json`, eine Nachlade-Datei der App, die iOS öffnet und
  in ein Zweitgerät übernimmt) und umgekehrt `Vectors/ios-fetch.json` (Nachlade-Datei des iOS-Cores, die der Kotlin-Test mit
  `readMedia` öffnet); `MediaFetchTest` und `UnavailableMediaTest` der App portiert; zwei Kerne über einen Speicher-Strom
  (Foto und Ton kommen in voller Größe, ohne Dateien DONE und „nicht verfügbar“, über den Mesh-Node und ohne Verbindung keine
  Anfrage, fremdes Gerät bekommt CANCEL). Vorab-Versiegeln (`PairPresealTests`): eigene Nachricht, Brücke und laufende Status
  kommen nach der neuen Liste an, abgebrochene Kopplung nimmt ihre Umschläge mit, fortsetzbarer Versuch nach dem Neustart,
  dazu ein ganzer Ablauf zweier Kerne. Dass ein Android-Hauptgerät einem iPhone liefert, ist nur über die Vektoren geprüft; der
  Abschnitt „Fotos in voller Größe laden“ ist nur gebaut (ein UI-Test bräuchte ein gekoppeltes Zweitgerät).
  Zweitgerät (`SecondaryRoutingTests`, `FeedDeviceSignatureTests`, `SecondaryBackupTests`): Feed-Signatur mit Geräteschlüssel
  gegen `IosFeedDeviceVectorsTest.kt` (`Vectors/kotlin-feed-device.json`) und zwischen Kernen, widerrufenes Gerät abgelehnt;
  Gruppen am Zweitgerät (`GroupDeviceVectorTests`, `SecondaryGroupsTests`): Stände, Ernennungen, Moderationen und
  Community-Stände mit Geräteschlüssel samt Liste byte-genau gegen `IosGroupDeviceVectorsTest.kt`
  (`Vectors/kotlin-group-device.json`), umgekehrt prüft die App die von iOS (`Vectors/ios-group-device.json`: `verify`,
  `GroupStateRules`, `verifyModeration`, `CommunityRules`, widerrufenes Gerät abgelehnt); fehlende, fremde und gefälschte
  Listen abgelehnt; mehrere Kerne (Hauptgerät, Tablet, zwei Kontakte): das Tablet gründet eine Gruppe, ernennt einen Admin,
  der selbst weitersigniert, einen Moderator, das Hauptgerät signiert danach als Konto; das Tablet moderiert als Konto in einer
  fremden Gruppe; eine Beitrittsanfrage an beide Geräte wird einmal entschieden, eine nur beim Tablet nach der Wartezeit, eine
  über die Brücke nicht; das Tablet tritt über einen Link bei (danach beide Geräte Mitglied); Community anlegen, ändern, Gruppe
  darin, Verlassen und Auflösen erreichen das jeweils andere Gerät. Die Wartezeiten (20 s, 15 s) sind in den Tests verkürzt, das
  verspätete Warten des Hauptgeräts nur als Regel geprüft;
  Backup ohne Kontoschlüssel und abgelehntes Wiederherstellen; Sammel-Ablage aus der Absender-Hülle samt Abholung beim Kontakt;
  „Wartet auf dein Hauptgerät“ bis zur Abholung; Abmelden ohne Quittung meldet „nicht zugestellt“. UI: Einstieg „Mit bestehendem
  Konto verknüpfen“ mit QR-Code und „Gerät hinzufügen“ am Hauptgerät (ohne Gegenstelle). Nur über Vektoren und nachgebildete
  Gegenstellen geprüft – nie mit einer echten App gekoppelt.
- **Android-Backup und Umzug Android ↔ iPhone** (`AndroidBackupTests`, `AndroidAccountImportTests`, `AndroidAccountVectorTests`,
  `RoomMoveRoundTripTests`, `RoomCoverageTests`; `IosBackupRoomVectorsTest.kt`): Ein Backup aus dem Code der App
  (`Vectors/kotlin-backup-room.json`: Passwort, Manifest, Pseudonyme, DataStore, Datenbank im echten Schema, Dateien) kommt als
  Backup und als Umzug mit derselben Datenbank an; was das iPhone daraus für ein Android-Handy schreibt
  (`Vectors/ios-backup-room.json`), vergleicht der Kotlin-Test Zeile für Zeile mit dem Anfang. Von Hand gebaute Backups prüfen je
  Bereich die Übernahme und noch einmal den Weg iPhone → Android → iPhone; dazu falsches Passwort, abgeschnittene Datei, neuere
  Datenbank, Zweitgerät, fremder Schlüssel, Pfade aus dem Ordner heraus, fehlende Medien, unbekannte Arten und kaputtes JSON
  (einzeln übersprungen), voller Speicher und Abbrechen – jeweils ohne dass sich am bisherigen Konto etwas ändert.
  `RoomCoverageTests` schlägt an, sobald `59.json` (oder ein neueres Schema) eine Tabelle enthält, über die noch nicht
  entschieden ist. `Vectors/ios-backup-room.json` schreibt
  `MESHUP_WRITE_IOS_VECTORS=1 swift test --filter AndroidAccountVectorTests/testMoveBackToAndroid`. Umwandeln geplanter Originale
  und die Hintergründe laufen in der App (`Chats/AndroidHandover.swift`) und sind nur gebaut.
- **Akzentfarben** (`AccentContrastTests`): Fälle aus `ThemeContrastTest` der App – helle Farben sind im hellen Design so weit
  abgedunkelt, dass Schrift und Knöpfe 4,5:1 erreichen; dunkle bleiben. Im dunklen Design gilt die gewählte Farbe selbst.
- **Tausch des Kontos** (`AccountSwapTests`, `Backup/AccountSwap.swift`): Nach Backup und Umzug ersetzt ein Schritt Datenbank, Dateien
  und Schlüssel. Der Test beendet ihn an jeder Stelle: Der nächste Start hat nach einem Umzug immer das ganze neue Konto, nach einem
  Backup das bisherige oder das neue, nie eine Mischung. Scheitert der Tausch (Schlüsselbund), bleibt das umgezogene Konto liegen, bis
  er gelingt – das alte Handy hat sich da schon zurückgesetzt –, außer hier ist inzwischen ein anderes Konto eingerichtet.
- **Room-Dateien fürs Android-Gerät** (`RoomSchemaTests`, `RoomExportTests`, `RoomArchiveTests`, `RoomFlowTests`;
  `IosRoomVectorsTest.kt`): Schema aus `59.json` erzeugt und gegen die Datei geprüft (Tabellen, Indizes, Prüfsumme,
  `user_version`; eine neuere App braucht `Migration(59, …)`); die Kopplungsdatei der App aus `kotlin-pair-room.json` und ein
  voller iOS-Speicher gehen iOS → Room → iOS ohne Verlust (bis auf benannte Ausnahmen); Kopplungs- und Umzugsdatei haben die
  Einträge in der Reihenfolge der App, das Manifest, `PendingSettings` und den DataStore wie die App; ohne Kontoschlüssel keine
  Umzugsdatei. Ganze Abläufe zwischen zwei Kernen: iPhone-Hauptgerät koppelt ein Android-Gerät, iPhone zieht auf ein
  Android-Handy um (beide nachgebildet: die Gegenstelle ist ein iOS-Kern mit der App-Version der App, der die Datei wie die App
  liest). `Vectors/ios-room.json` (Kopplungs- und Umzugsdatei des iPhones) öffnet `IosRoomVectorsTest.kt` auf der JVM mit
  sqlite-jdbc und dem Code der App: Manifest und Einstellungen, jeder Eintrag wie `stage` bzw. `stageImport` ihn nähme, Schema
  gegen `59.json`, Zeilen mit der Bedeutung der DAOs (Chat- und Nachrichtenarten, Umfragen, Erwähnungen, Sticker, GroupTrust,
  Geräteliste, Feed-Signatur), `feedCleanup` und `CLEANUP` ändern nichts, `rebaseStatements` erfasst jeden Pfad, nichts fehlt
  (`markMissing` nachgerechnet), DataStore über `PreferencesFileSerializer`, die P2P-Datei mit `FileTransfers.nonce`
  entschlüsselt. Nur mit Android-Context und daher nicht geprüft: `checkManifest` selbst (freier Speicher), `stage` und
  `stageImport`, `prepareDatabase`, `applyPending`, Room öffnen und hochwandern, `applyAccountSettings` – und nichts davon auf
  einem echten Android-Gerät.
- **Anrufe und Pseudonyme auf mehreren Geräten:** Anrufe auf allen Geräten (`DeviceCallsTests`, Handy, Tablet und Carl als Kerne
  über Speicher-Verbindungen): erstes Annehmen gewinnt, Ablehnen beendet überall, besetzt, Annehmen bzw. Ablehnen auf einem
  anderen eigenen Gerät, Gruppenanruf mit Einladung an alle Geräte. Pseudonyme auf allen eigenen Geräten
  (`PseudonymDevicesTests`, `MultiDeviceVectorTests` gegen `Vectors/kotlin-multidevice.json` aus
  `IosMultiDeviceVectorsTest.kt`): `PseudonymDevicesTest` der App portiert (Regeln, Wartezeiten, ein Umschlag an P, Abgleich
  ohne Konto- und Geräteschlüssel, Ziele, Stapel), `DEVICE_STATE`, `END` anderswo, `pseudo` und `PSEUDONYM` Byte für Byte; Kerne
  Anna (Handy und Tablet) und Carl: Übergabe in der Nähe samt Gruppe, Weiterreichen in beide Richtungen, das Tablet schreibt als
  Pseudonym, Angebote über den Mesh-Node bzw. von Fremden verworfen. Nicht gegen die echte App geprüft (nur die Vektoren).
- **Hauptgerät übertragen und übernehmen** (`HandoverVectorTests`, `HandoverRulesTests`, `RelinkTests`,
  `HandoverSessionTests`, `DeviceListsHandoverTests`, `HandoverFlowTests`): Vektoren aus `IosHandoverVectorsTest.kt`
  (`Vectors/kotlin-handover.json`: Listen der Übertragung und Übernahme samt Fällen, die nicht passen, Version der Übernahme,
  HANDOVER-Nachrichten, HandoverExtras, Namen, Antworten beim Klären) Byte für Byte; `HandoverTest`, `RelinkTest` und
  `HandoverSessionTest` der App portiert (Erfolg, Ablehnen, Abbrüche vor und nach dem Schlüssel, Klären beim Verbinden,
  Quittungsbremse); Gerätelisten bei Übertragung, Übernahme und Ersetzen, Listenvergleich über eine zweite Verbindung; mit
  zwei bis drei Kernen: Übertragen hin und zurück samt Neustart und Namen, Ablehnen, nur Mesh-Node, Übernahme aus einem echten
  Backup (die Kontaktin bekommt die neue Liste, das alte iPhone erfährt es über die zweite Verbindung und bleibt nach dem
  Neustart offline), Wiederherstellen leert den Stand. UI (`HandoverUITests`, ohne zweites Gerät): Ein Hauptgerät allein zeigt
  weder „Zum Hauptgerät machen“ noch „Hauptgerät übernehmen“; „Mit anderem Konto verknüpfen“ fragt mit Haken nach, löscht das
  Konto und öffnet „Mit Konto verknüpfen“. Face ID/Code überspringt der Test (`-MeshUpSkipAuthForTesting`, nur Debug – im
  Simulator ließe sich die Abfrage nicht bestätigen); Übertragen, Rückfrage am Zielgerät, Übernehmen, Hinweise und „Nicht mehr
  Hauptgerät“ sind in der Oberfläche nur gebaut, nicht bedient.
- **Bluetooth** (`BleLinkTests`): Service-Daten wie `BleTransport` der App, Fristen wie `ConnectSchedule`.
- **Broadcast, Feed, Communitys** (`SocialVectorTests`, `BroadcastTests`, `Feed*Tests`, `Community*Tests`, `Tall*Tests`):
  Vektoren aus `IosSocialVectorsTest.kt` (`Vectors/kotlin-social.json`, auch das Signieren), die Regeltests aus `FeedsTest`,
  `FeedExtrasTest`, `FeedAuthTest` und `TalliesTest` portiert; mehrere Kerne ohne Netz: Rundnachricht mit Kopien und Status,
  Folgen mit Anfrage, Beitrag, Like, Kommentar, Umfrage, alle Medien an eine Liste (nur einmal gespeichert,
  `BroadcastMediaTests`), Erwähnungen (Fälle aus `mention_cases.json`, `MentionEditingTests`), Einstellungen, Entwurf, Stimmen,
  Blockieren, geteilte Karten und Speicher (`FeedExtrasTests`); Abgleich von Feed und Community-Einladungen mit einem Tablet
  in beide Richtungen und gesammelte Ablage eines Beitrags (`FeedOwnSyncTests`, Vektoren aus `IosFeedSyncVectorsTest.kt` in
  `Vectors/kotlin-feedsync.json`), geplante Beiträge bearbeiten (`FeedScheduleEditTests`); Community anlegen, Gruppe darin, Einladung annehmen bzw.
  ablehnen, Beitritt mit Nachweis, über den Link, Verlassen als letzter Admin, Auflösen; Reaktionen und Stimmen in einer
  Ankündigungsgruppe (nur an die Admins, Zählstand an die Mitglieder, eigene nicht doppelt, Admins mit Namen, Endstand, anonymes
  Mitglied wie bisher). `CommunityUITests` legt im Simulator eine Community mit Gruppe an, zeigt den Link, öffnet die
  Ankündigungen und löst sie auf; `FeedUITests` sucht Empfänger einer Broadcast-Liste, postet mit Entwurf, öffnet „In Chat
  teilen“, kommentiert, stellt den Feed ein und zeigt ihn in „Speicher verwalten“; ein zweiter Test bearbeitet einen geplanten
  Beitrag und reagiert mit einem Emoji aus dem Katalog.
- **Sammel-Ablage** (`FanOutTests`, `FanMessengerTests`, `FanInteropTests`): `Vectors/kotlin-shared.json` aus
  `IosSharedVectorsTest.kt` (Payload.Shared, Blob und Verweis, Hinweise mit `shared`) und der Blob-ID-Vektor des Nodes
  byte-genau, die Regeln aus `SharedContentTest` und `FanOutTest` portiert (FanStore, FanPlan, Ergebnisse, Fingerabdruck);
  mehrere Kerne ohne Netz: Gruppennachricht per Blob, Grabstein, ✓✓ über den Zustellweg, falscher Blob, Pseudonyme und
  Einzelnachrichten wie bisher. Ende-zu-Ende gegen den Node aus `relay/src`: Swift schickt eine Gruppennachricht an zwei
  abwesende Mitglieder (eine `mbox-fan`-Anfrage, ein Blob, zwei Einträge) – die JS-Gegenstelle öffnet den Blob und quittiert
  über den Zustellweg, ein zweiter Swift-Client holt nach dem Neustart ab, beide ✓✓; andersherum legt die Gegenstelle wie die
  App gesammelt bei Swift ab (Zustellweg mit Quittung des ersetzten Umschlags, der gewöhnliche danach nur noch DONE).
- **Eingabefeld** (`MentionPeopleTests`, `GroupMediaMentionsTests`, `ScheduledMediaTests`, `CardShareTests`; UI
  `ChatInputUITests`): wer sich erwähnen lässt und die Vorschläge wie `MentionPeople` der App, Erwähnungen in Text,
  Bearbeiten, Bildunterschriften und Alben einer Gruppe über zwei Kerne, Medien in Gruppen (Datei, Karte, Standort, Live-Standort
  abgelehnt); geplante Medien wie `ScheduledMediaTest` und `SchedulingTest` der App (Reihenfolge, Album, Versuche,
  Bildunterschriften ändern, ein Ablauf über zwei Kerne); Kontakte und Termine wie `VCardTest`, `ICalTest` und `CardsTest`
  (Felder abwählen, Fotos weglassen, RRULE aus EventKit-Bausteinen, COUNT ab dem gewählten Vorkommen, VTIMEZONE).
  `Vectors/kotlin-cards.json` (`IosCardsVectorsTest.kt`: vCard, VTIMEZONE von sechs Zonen und ein Termin Zeile für Zeile wie die
  App) und umgekehrt `Vectors/ios-cards.json` (vCard und Termine des iOS-Cores, die der Kotlin-Test mit `VCard.parse` und
  `ICal.parse` liest; neu mit `MESHUP_WRITE_IOS_VECTORS=1 swift test --filter CardShareTests`). Im Simulator: Erwähnung samt
  „@alle“ in einer Gruppe, geplanter Text mit Erwähnung und „Jetzt senden“, Kontakt mit Feldwahl (Kontakt vorher mit
  `xcrun simctl addmedia <Gerät> <Datei>.vcf`), „Termin zum Senden“ mit dem ersten kommenden Termin (im Simulator ein Geburtstag
  der Kontakte, jährlich, samt „Wiederholung mitsenden“) und ein selbst eingegebener Termin (Kalender vorher mit
  `xcrun simctl privacy <Gerät> grant calendar eu.threedns.meshup.ios`). Kamera, Sprachnachricht „Einmal ansehen“, Linkvorschau
  im Entwurf, Planen von Medien und Serien mit COUNT aus EventKit sind in der Oberfläche nur gebaut.
- **Einstellungen und Anrufe dieser Runde** (`SettingsCallsVectorTests` gegen `Vectors/kotlin-settingscalls.json` aus
  `IosSettingsCallsVectorsTest.kt`: Name und Kodierung der Standard-Nachrichtendauer im Abgleich, Auswahl der Dauern und von
  „Automatisch sperren“, Profile und Größen beim Teilen des Bildschirms; `DefaultTimerTests`, `AppLockPolicyTests`,
  `LanSwitchTests`, `ReactionNoticeTests`, `NotificationTonesTests`, `CameraZoomTests` aus `CameraZoomTest.kt`,
  `CallSpotlightTests`, `ScreenFramesTests`, `ScreenShareCallTests`: zwei Kerne über WLAN, Teilen mit eigenem Profil und
  `FLAG_SCREEN` bei verdecktem Anrufbildschirm, Zoom-Stufen und 1× nach dem Kamerawechsel). `SettingsCallsUITests` im
  Simulator: Standard-Nachrichtendauer, „Automatisch sperren“, „WLAN & Hotspot“, Reaktionen und Töne je Art. Zoom, „Groß
  anzeigen“ und Bildschirm teilen in der Oberfläche sowie die Broadcast-Erweiterung sind nur gebaut (ohne Gegenstelle kein
  Anruf im Simulator, ohne Gerät keine Übertragung).
- **Chatverlauf** (`ResendTests`, `ThreadRulesTests`, `SelectionTests`, `PinRulesTests`, `MediaViewerRulesTests`,
  `CustomEmojisTests`, `CustomEmojiTextTests`, `NetReadMarksTests`, `CardLookupTests`; UI `ChatViewUITests`): Ports von
  `ResendTest`, `ThreadsTest`, `PinsTest`, `LightboxRulesTest`, `SetAsRulesTest`, `CustomEmojisTest`, `CustomEmojiTextTest` und
  `NetReadMarksTest` der App; dazu mehrere Kerne ohne Netz (Erneut senden direkt und in Gruppen, Medien und Antworten im
  Thread, Weiterleiten mehrerer, Pins mit Verdrängen und alten Änderungen, eigene Emoji und Leser über eine nachgebildete
  Bridge, die Felder `edit-net-emojis` und `react-net-emoji` aus `GatewayVectorsTest.kt`) und „In MeshUp schreiben“ gegen
  einen lokalen Node mit Verzeichnis. Im Simulator: zwei Nachrichten auswählen und für mich löschen, im Thread antworten,
  bearbeiten und reagieren, zwei angepinnte Nachrichten in der Leiste durchschalten. Großansicht, „Festlegen als“, eigene
  Emoji, Leser und „In MeshUp schreiben“ sind in der Oberfläche nur gebaut.
- **Status-Editor** (`StoryEditorTests`; UI `StatusUITests`): Hervorhebung, Kontrast und Ebenen (Treffer, Ziehen, Zoomen,
  Drehen, Einrasten, Papierkorb) wie `StoryHighlightTest`, `StoryContrastTest` und `StoryLayersTest` der App, Collage-Layouts wie
  `CollageTest`, Filter nach Netz, Erwähnungen wie `StoryMentionsTest` (Kürzen, nur Empfänger des Status) samt den
  `display`-Fällen aus `mention_cases.json`; zwei Kerne: die Erwähnung im Status kommt beim Erwähnten an. Im Simulator (Fotos
  und ein hochkant gedrehtes Video erzeugt die Debug-App selbst: `-MeshUpStatusTestPhotos N`, `-MeshUpStatusTestVideo YES`):
  Textstatus mit Erwähnung, Foto mit Text samt Hervorhebung (Umrandung, Stärke, Hintergrund, Deckkraft), Emoji aus der Suche
  verschoben und Bildunterschrift mit Erwähnung, Collage aus drei Fotos mit anderem Layout, Video mit eingebranntem Text
  (aufrecht, an derselben Stelle wie im Editor). Kamera, Filter-Chips (bräuchten Status aus einem Netz), Sticker im Editor,
  „Auch als WhatsApp-Status“ (Bridge) und „Als Status teilen“ sind in der Oberfläche nur gebaut.
- **Abspielen während des Ladens** (`FileStreamTests`, `AutoDownloadTests`; UI `PlaybackUITests`): zwei Kerne über einen
  Speicher-Strom, der Absender liefert nur die Blöcke, die der Test freigibt, langsam oder verfälscht. Lesen: Anfang vor dem
  Ende des Downloads, Vorspulen (die Stelle wird zuerst verlangt), Abbruch der Verbindung und Fortsetzen, Neustart, falsche
  Blöcke (verworfen und erneut verlangt, mit Prüfsummen und nur mit dem Schlüssel), Löschen; „Einmal ansehen“, Sprachnachrichten
  und Videonotizen gibt es nie als Strom. Mit dem echten AVPlayer: Musik (WAV) und Film mit dem Inhaltsverzeichnis am Ende, an der
  Lücke anhalten und weiterlaufen, Spulen hinter das Geladene, 19 Sekunden ohne Daten, unlesbares Format. Im Simulator schickt ein
  zweiter Kern in der Debug-App (`-MeshUpPlaybackTest YES`) Video, Musik, GIF und Videostatus, deren Blöcke langsam eintreffen:
  abspielen, bevor sie da sind, danach teilen; dazu die Schalter für Mobilfunk und GIFs samt Neustart. Ob das Telefon gerade
  im Mobilfunk ist, lässt sich im Simulator nicht umstellen – die Regel prüfen die Kerntests.
- **Vorgezogenes und Datenbankfehler** (`EarlyChangesTests`): die Fälle aus `PendingChangesTest` der App; Löschung, Bearbeitung und
  Umfrage-Ende vor der Nachricht im Einzelchat und in Gruppen; zurückgehaltene Gruppennachrichten und Netz-Nachrichten bei einer
  Datenbank, die nicht schreibt; abgebrochenes Senden wird „nicht gesendet“ und geht erneut hinaus. Nicht eigens getestet: Nachfragen
  nach über 256 Dateien und mehr als 500 wartende Umschläge an ein Gerät.
- **Sticker** (`LottieTests`, `StickerFramesTests`, `StickerPackingTests`, `CutoutMaskTests`, `StickerSyncRulesTests`,
  `StickerSyncMessengerTests`, `StickerTests`; UI `StickerUITests`): Lottie-Dateien aus dem Test, gezeichnete Bildpunkte abgelesen
  (Formen, Verläufe, Striche, Trim Path, Wiederholer, Masken, Track Mattes, Kompositionen, Zeitumrechnung, Kurven); kaputte,
  übergroße, im Kreis verweisende und absichtlich teure Dateien stürzen nicht ab und bleiben in ihrem Aufwand begrenzt. Bilder und
  Zeiten von GIF, APNG und animiertem WebP; zlib wie `java.util.zip` (mit Prüfsumme und Obergrenze); Maske wie `CutoutMaskTest`
  der App. Zwei Kerne: Lottie geht als Datei und im Paket; zwei eigene Geräte gleichen Pakete, Favoriten, Umbenennen, Löschen und
  Reihenfolge ab und holen fehlende Medien nach. Im Simulator schickt ein zweiter Kern (`-MeshUpStickerTest YES`) einen
  Lottie-Sticker, ein APNG und ein Foto: Beide laufen (zwei Aufnahmen verglichen), mit `-MeshUpStickerStill YES` stehen sie; Pakete
  ordnen und senden; Editor mit Radierer, Rückgängig, Wiederherstellen, Zuschneiden, Speichern, Kopieren, Teilen und Senden. Alle
  Lottie-Dateien sind selbst geschrieben – mit echten Stickern aus Telegram oder WhatsApp ist nichts geprüft. Freistellen und
  „Motiv wählen“ mit Vision gehen im Simulator nicht (nur gebaut), ebenso „In Galerie“.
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
- „Für alle gelöscht“, Bearbeitungen und Endstände von Umfragen, die vor ihrer Nachricht ankommen, merkt sich iOS wie die App
  (Tabelle `early_changes` statt der Dateien `pending-changes.json` und `pending-poll-closes.json`; 14 Tage, 2000 Änderungen, davon
  400 je Absender, 100 Endstände) und wendet sie mit denselben Prüfungen an, sobald sie kommt. Eingehendes, das die Datenbank nicht
  speichern konnte (voll, gesperrt), quittiert iOS nicht – auch nicht aus Netz-Chats, vom Abgleich eigener Geräte und beim
  Zurückhalten vor dem Gruppenstand –, es kommt also wieder. Als „nicht gesendet“ gilt nach dem Start, was seit über zwei Minuten
  aussteht und keinen Umschlag hat; mit weiteren eigenen Geräten prüft iOS das nicht (sie stellen womöglich noch zu).
- Gruppennachrichten von Nicht-Mitgliedern werden verworfen und quittiert; kommt eine Nachricht vor dem Gruppenstand, wartet sie
  (höchstens 14 Tage) und erscheint, sobald der Stand den Absender als Mitglied bestätigt.
- Gruppen: Stände und Moderationen, die das Zweitgerät eines Admins signiert hat, gelten mit einer mitgeschickten, vom Konto
  signierten Geräteliste, die das Gerät nennt (wie `GroupAuth.Verifier.deviceOf` der App); ein hier als widerrufen bekanntes
  Gerät zählt nicht. Die Listen, die Ernennungen durch Zweitgeräte brauchen, merkt sich iOS in den Vertrauensdaten der Gruppe
  bzw. Community (`GroupTrust.lists`, höchstens 8, im gespeicherten JSON – ohne Migration; ältere Daten ohne Listen lesen sich
  weiter).
- Anonyme Mitgliedschaft (Migration `groups-2-pseudonyms`): je Gruppe ein eigenes Schlüsselpaar, der private Schlüssel mit
  einem aus der Identität abgeleiteten Schlüssel versiegelt. Umschläge vom Pseudonym gehen nie ins Postfach; die Verbindung
  läuft immer mit der Hauptidentität, Umschläge an Pseudonyme werden im Inventar angeboten und zur Tarnung mit fremden
  angefordert (über den Mesh-Node mit den Grenzen der App), quittiert mit Verzögerung. Über den
  Mesh-Node bietet iOS nur Umschläge an Pseudonyme an, in der Nähe auch die fremden aus der Weiterleitung. In anonymen
  Gruppen legt iOS – strenger als die App – keine Kontakte für die anderen Mitglieder an; Pseudonym-Chats erscheinen nicht
  in Widgets, Kurzbefehlen und beim Teilen eines Status.
- Pseudonyme auf allen eigenen Geräten (Migration `groups-3-pseudonym-devices`: `pseudonym_devices`, `pseudonym_fanout`): Den
  privaten Zustellschlüssel versiegelt iOS wie das Pseudonym selbst (statt mit dem Keystore); was zum Weiterreichen wartet,
  liegt in der Datenbank (die App: Dateien). Umschläge des Abgleichs stehen mit dem Zielgerät als Empfänger in der Ablage und
  gehen direkt, über den Tunnel des Nodes oder über Geräte in der Nähe dorthin; von eigenen Geräten holt das
  Inventar über den Mesh-Node alles an eigene Identitäten ohne Tarnabruf (wie `ownDevice` der App). Der übernommene
  Gruppenstand nimmt auch Moderatoren, Beschreibung, Ankündigung und Anrufe mit (die App Mitglieder, Admins, Sperren und
  Bilder), Kontakte legt iOS unter dem Pseudonym keine an. Einen Gruppenstand, den ein anderes eigenes Gerät als P geschickt
  hat, führt iOS wie den Abgleich eigener Geräte zusammen (ohne Uhren des Kontos). Das Hello nennt dafür und für Anrufe auf
  allen Geräten `FEATURE_DEVICE_CALLS` (8) und `FEATURE_DEVICE_GROUPS` (16); keine neuen Einstellungen oder
  Info.plist-Schlüssel.
- Neue Tabellen bzw. Spalten liegen in eigenen Migrationen neben `Store.migrate()`: `broadcast-1` (Spalte `bc_id`, Listen),
  `broadcast-2` (Indizes für Medien der Kopien), `social-peers-1` (Merkmale der Gegenstellen), `feed-1` (Beiträge, Leute,
  Likes, Stimmen), `feed-2` (Video- und Fotodateien), `feed-3` (geplante Beiträge), `community-1` (`cm_communities`,
  `cm_admins`, `cm_groups`, `cm_invites`), `account-devices-2` (`device_revocations`, `device_list_shares`, `device_hints`),
  `account-devices-3` (`own_clocks`, `own_pending`, `own_relays`, `own_edits` für den Abgleich eigener Geräte).
- Abgleich eigener Geräte: Was sich an Konto-Einstellungen geändert hat, erkennt iOS am Unterschied zum letzten Stand
  (Einstellung `devices.snap.settings`), nicht an jeder einzelnen Stelle; den letzten Lauf des Lückenfüllers je Gerät merkt
  es sich in `devices.gap`, eigene Namen der Geräte in `devices.customNames` (nur auf diesem Gerät); eine anderswo
  abgelehnte Beitrittsanfrage gilt wie eine hier abgelehnte (`groups.rejected.<Schlüssel>`, eine Stunde). Das Warten vor der
  Entscheidung über eine Beitrittsanfrage liegt nur im Speicher (wie in der App) – endet die App vorher, entscheidet sie niemand
  mehr auf diesem Gerät. Die Bestätigung „zugestellt“ eigener Nachrichten geht gesammelt nach 3 s an die anderen Geräte
  (`own-receipts`), wie in der App.
- Koppeln: Die Kopplungsdatei iOS → iOS hat ein eigenes Format im Container der App (an den Geräteschlüssel verschlüsselt,
  `manifest.json` mit `mode` „pair“ und `platform` „ios“, `ios/pair.json` mit Gerätenamen und Zeitpunkt des Schnappschusses,
  `ios/meshup.sqlite`), bereinigt wie `CLEANUP` der App, auf das iOS-Schema übertragen; mit „Vorschaubildern“ werden die Fotos
  in der Datenbank verkleinert (480 px, JPEG 70) und Sprachnachrichten fallen weg. Einstellungen: `devices.pairedSince` (Gerät →
  Zeitpunkt des Schnappschusses, wie `pairedSince` der App), `devices.pairNotice` (einmal „Gerät verknüpft“); Schlüsselbund:
  `device`, `account`, bis zum Übernehmen `pair-device`; Ablage `pairing/` neben der Datenbank (Hauptgerät, höchstens 48 h),
  `pairing-in/` und `pair-staged/` am neuen Gerät. Nachladen: Was das gefragte Gerät nicht hatte, steht in
  `pair_missing` (`unavailable_device`, `unavailable_since`) statt in `media-unavailable.json` der App; die Arbeitsdateien
  liegen im Temp-Ordner (`pairing-fetch-<Gerät>/`); übernommen wird nur, was `pair_missing` noch führt, Fotos nur, wenn sie
  sich als Bild lesen lassen (höchstens 64 MiB je Datei). Das koppelnde Gerät fürs Vorab-Versiegeln kennt der Kern nur im
  Speicher; beim Start stellt `PairOutgoing.restore` es aus `pairing/out.state` wieder her. Keine neuen Hello-Bits, keine
  Info.plist-Schlüssel, keine neue Migration oder Einstellung dafür. Migrationen
  `account-devices-pair-1` (`pair_missing`: Fotos nur als Vorschau, Sprachnachrichten ohne Ton, dazu welches Gerät sie beim
  Nachladen nicht hatte) und `account-devices-pair-2` (`own_relay_waits`: was über das Hauptgerät an ältere Kontakte geht, bis
  es abgeholt ist – in der App `own_relays` mit `origin` null).
- Kopplungsdatei eines Android-Hauptgeräts: iOS übernimmt die Room-Datenbank bis Version 59 (`DB_VERSION` der App zum Zeitpunkt
  des Ports); eine neuere lehnt es ab wie die App eine zu neue Datei. Der Verlauf geht über den Lückenfüller-Weg
  (`gapApply`) – dieselben Regeln wie ein späterer Abgleich, also ohne Nachrichten blockierter Kontakte. `PendingSettings`
  wird nur gelesen, soweit iOS die Einstellung kennt; der Rest bleibt beim Hauptgerät.
- Android-Backup und Umzug vom Android-Handy (`AndroidMoveImport`, ein Weg): erst lesen und prüfen (Manifest vorn, Schlüssel passt,
  jede Datei im Ordner, bis zum Ende gelesen), dann in eine neue Datenbank übernehmen, erst zum Schluss tauschen – ein Fehler
  beim Schreiben verwirft alles. Was aus jeder Tabelle der App wird, steht in `RoomCoverage`. Es bleiben zurück: Einstellungen des
  alten Handys (Benachrichtigungen, Design, Nodes, App-Sperre), der Geheimcode (nicht im Backup), „Kontakte finden“, fremde
  Umschläge, die das alte Handy nur weiterträgt, Erwähnungen in Entwürfen und die Unternehmensangaben von Netz-Kontakten. Ohne
  neuen Schlüssel oder Zähler: Umschläge verschlüsselt MeshUp je mit eigenem flüchtigem Schlüssel, Ketten und Epochen gibt es
  nicht; wartende eigene gehen deshalb Byte für Byte unter ihrer ID weiter (wer sie vom alten Handy schon hat, erkennt sie), eine
  wartende Nachricht ohne Umschlag gilt als nicht gesendet. Pseudonyme versiegelt das iPhone neu mit dem Kontoschlüssel und
  legt für seine Zustellung eigene Schlüssel an; ohne passenden Schlüssel bleibt der Verlauf der anonymen Gruppe, aber sie ist
  verlassen. Nach einem **Backup** kann das alte Handy noch laufen: Überfälliges Geplantes bleibt als „Nicht gesendet“ stehen
  (Migration `scheduled-2`: Spalte `sch_held`; auch nach einem iOS-Backup), nach einem **Umzug** geht es normal hinaus.
  Geplante Fotos und Videos kommen als Originale (die App wandelt erst beim Senden um) und werden nach dem Start umgewandelt;
  misslingt es zweimal, stehen sie als „Nicht gesendet“ in der Liste. Ein eigener laufender Notruf oder Live-Standort endet,
  empfangene Notrufe gelten als gesehen, Benachrichtigungen gibt es aus dem Verlauf keine. Keine Hello-Bits, keine
  Info.plist-Schlüssel.
- Room-Datenbank fürs Android-Gerät (`Devices/Room/`): iOS schreibt Version 59 (`RoomSchema.swift`, erzeugt aus
  `app/schemas/…/59.json`: Tabellen und Indizes wie Room, `room_master_table` mit der Prüfsumme, `user_version` 59; ohne
  `android_metadata`, die legt Android beim Öffnen an). Ist die App weiter, wandert sie die Datei beim Öffnen mit ihren
  Migrationen hoch; eine ältere App lehnt sie mit NEWER_DATABASE ab („App aktualisieren“). Pfade stehen unter
  `/data/user/0/eu.threedns.meshup/files` (die App schreibt sie auf ihren Ordner um), eigene Bilder als
  `avatars/me_<Prüfsumme>.jpg`, Bilder fremder Feed-Leute als `feed_<16 Zeichen des Schlüssels>`. Fertige P2P-Dateien
  versiegelt iOS neu im Format der App (Block i an Stelle i·(Blockgröße+16), dieselbe ID, derselbe Schlüssel); misslingt das,
  steht die Datei als nicht geladen da. Der DataStore der Umzugsdatei trägt Profil, Konto-Einstellungen und `onboarded`, keine
  Push-Adresse; `feed-settings` und `feed-draft` schreibt iOS aus seinen Feed-Einstellungen. Ob ein Gerät Android ist, liest
  iOS an der App-Version in INFO (ohne „ios-“); `otherPlatform` (51) und `androidTarget` (53) bleiben als Gründe reserviert.
  Keine neue Migration, keine Hello-Bits, keine Info.plist-Schlüssel.
- Hauptgerät übertragen: Ablage `handover/` neben der Datenbank (`out.json`, `in.json`, `takeover.json` wie der
  HandoverStore der App; statt `replaced.json` und `reissue.json` die vorhandenen Einstellungen `devices.replaced` und
  `devices.takeover`); Schlüsselbund `handover-fresh` (frischer Geräteschlüssel des bisherigen Hauptgeräts bis zum Wechsel) und
  `handover-account` (Kopie des Kontoschlüssels am Zielgerät bzw. bei der Übernahme), beide fallen beim Zurücksetzen weg. Nach
  dem Wechsel übernimmt das neue Hauptgerät die Auffindbarkeit samt Kennungen (`discovery.*`) und die Namen der eigenen Geräte
  (`devices.names`, `devices.customNames`, auf die neuen Schlüssel umgestellt) und merkt sich die Push-Adressen beider Geräte;
  ein wiederhergestelltes Backup leert den Stand. Keine neuen Hello-Bits, keine Migration, keine Info.plist-Schlüssel. Fristen
  wie in der App (Rückfrage 5 min, Schlüssel 30 s, Bestätigung und Abschluss je 60 s, direkte Verbindung 30 s, Listenvergleich
  8 s, Quittung eines ABORT ohne Stand einmal je 60 s).
- Broadcast-Listen: Foto und Anhänge einer Rundnachricht (Ton, Vorschaubild, Einmal-Medium) speichert iOS nur einmal beim
  Original, die Kopien finden sie über `bc_id` – auch nachdem die Liste gelöscht ist; die Bytes gehen erst mit der letzten
  Kopie. Eine Datei hat für alle Empfänger ein Manifest und einen Schlüssel (die App legt sie ebenfalls nur einmal ab). „Einmal
  ansehen“ gilt am Original als geöffnet, wenn alle Kopien geöffnet sind. Umfragen, Live-Standort und die Bitte darum gehen
  wie in der App nicht an Listen.
- Feed: Der Entwurf des Composers ist nur Text (wie `feed-draft` der App, ohne Erwähnungen und Medien). Erwähnen lassen sich nur
  Follower – andere fielen beim Posten weg. „Im Feed posten“ steht im Menü einer Nachricht (ein Album zählt als eine) und in
  der Mehrfachauswahl, für einen Text, bis zu vier Fotos oder ein Video; ein Video nur, wenn es ganz geladen ist. „In Chat teilen“ geht wie
  in der App nicht in gesperrte, archivierte, verlassene und Pseudonym-Chats und nicht an Broadcast-Listen, dazu nicht in
  Netz-Chats (dort gibt es keine Karte); die Karte trägt das erste Foto, sonst das Vorschaubild des Videos bzw. das Linkbild.
  Blockieren aus einem Beitrag legt einen Verfasser, der kein Kontakt ist, als blockierten Kontakt an. Reaktionen: der Katalog
  des Status-Editors (gemeinsames „Zuletzt verwendet“), ohne Tastenkappen wie 1️⃣ – die nimmt die Regel der App nicht an.
  „Angesehen“ geht wie in der App höchstens einmal je Minute an die eigenen Geräte.
- Communitys: Reaktionen und Stimmen in Ankündigungsgruppen wie die App (`Community/Tallies.swift`). Die Platzhalter des
  Zählstands („#t:…“) stehen in den gespeicherten Reaktionen bzw. Stimmen der Nachricht (ohne Migration); das Entprellen beim
  Verfasser liegt nur im Speicher – ein geplanter Stand geht mit einem Neustart verloren, die nächste Reaktion bringt ihn. Wie in
  der App verteilt sie nur das Hauptgerät. Die Details öffnen sich über das Kontextmenü der Nachricht
  („Reaktionen“, „Stimmen ansehen“). Den Community-Stand bekommen die eigenen weiteren Geräte (dort zählt nur die Version),
  eigene Einladungen ohne Geheimnis und Stand, Antworten und Zurückziehen ebenso – übernommen wird still.
- Sammel-Ablage: gesammelt abgelegt werden Gruppen- und Ankündigungsnachrichten, Reaktionen und Stimmen von Admins, Zählstände
  der Ankündigungen, Steuerinhalte in Gruppen, Gruppenstände (ohne die für Admins, Moderatoren und neue Mitglieder),
  Community-Stände und der Feed (Beiträge, Änderungen, Zählstände) – Status nicht. Der Speicher dafür (`FanStore`, 32 MB, höchstens 6 Stunden) liegt wie in der App
  nur im Speicher; nach einem Neustart geht Wartendes einzeln ins Postfach. Den Zustellweg für den ersetzten Umschlag meldet
  iOS bei Einzel- und Gruppennachrichten (die App bei Nachrichten), bei anderen Inhalten nicht – deren gewöhnlicher Umschlag
  wartet beim Absender, bis eine direkte Verbindung ihn mit DONE erledigt.
- Benachrichtigungen (Notifier, NotificationGroups der App, MeshUpCore `Notifications/`): Aus einer Android-ID wird die Kennung,
  aus einer Gruppe der `threadIdentifier` – je Chat ein Stapel (iOS fasst selbst zusammen, eine Zusammenfassung, die beim
  Wegnehmen Kinder mitnimmt, gibt es nicht; darum wird nie umgehängt), ohne Inhalt alle in `~hidden`, Status-Erwähnungen in
  `~status-mentions`, Feed in `~feed`, Einladungen in `~community`, verpasste Anrufe am Chat. Was eine Benachrichtigung zeigt,
  steht zusätzlich in `userInfo` (die erste nach einem Weckruf trägt die Kennung des Weckrufs). Ersetzt wird still (ohne Ton,
  `interruptionLevel` passiv, im Vordergrund ohne Banner); dieselbe Nachricht, derselbe Anruf und weitere Reaktionen auf
  denselben Feed-Beitrag melden sich nie zweimal. Feed- und Einladungs-Benachrichtigungen
  (`Social/SocialNotifications.swift`) gehen ebenso über `NotificationContent.add`, ohne Inhalt ohne Namen, Text und Knöpfe.
- „Benachrichtigungen aus“ und „Inhalt in Benachrichtigungen anzeigen“ (App-Sperre) liegen in der App Group, damit die
  Notification Service Extension sie liest. Verwerfen kann sie einen Weckruf ohne Apples Filter-Berechtigung
  (`com.apple.developer.usernotifications.filtering`) nicht: Bei ausgeschalteten Benachrichtigungen kommt er still und ohne
  Inhalt, die App räumt ihn beim nächsten Nachsehen weg. Neue verpasste Anrufe kommen wie in der App auch dann (nur beim
  Ausschalten gehen die offenen). Ohne Inhalt zeigt iOS je Nachricht „MeshUp – Neue Nachricht“ statt einer
  Sammel-Benachrichtigung mit Zahl.
- Ein Zeitlimit für gezeigte Benachrichtigungen (`setTimeoutAfter`) kennt iOS nicht: Zum Ablauf eines Status bzw. einer
  selbstlöschenden Nachricht sieht die App selbst nach, ohne laufende App die Erweiterung beim nächsten Weckruf.
- Ohne iOS-Gegenstück: die Warnung „Anrufe erscheinen nicht im Vollbild“ (iOS zeigt Anrufe über CallKit, eine eigene Erlaubnis
  gibt es nicht), Kanäle je Chatart (der Kanal der Nachricht für die Benachrichtigungen ohne Inhalt), die Funk-Benachrichtigung
  (Funk spielt nur bei offenem Chat, siehe oben). Leert bzw. löscht ein anderes eigenes Gerät einen Chat, verschwinden hier nur die
  Benachrichtigungen seiner Nachrichten (über das Nachsehen), ein verpasster Anruf daraus bleibt; was eigene weitere Geräte
  gelesen haben, nimmt der Abgleich über `MessengerEvent.changed` weg. Ein verpasster
  Anruf aus einem gesperrten Chat öffnet beim Antippen den Chat wie dessen Nachrichten (in der App nur die App).
- Konto umziehen: Ein iPhone erkennt die Gegenseite an der App-Version in HELLO bzw. INFO (`app` beginnt mit „ios-“, wie im
  Manifest der Backups); alles andere gilt als Android. Eigene Gründe ab 50 (unerreichbar, hier läuft schon etwas, Backup
  läuft, Android als Ziel) zeigt nur das Gerät selbst – hinüber geht FAILED. Der Geräteschlüssel des neuen Handys liegt nur im
  Speicher (die Datei ist an ihn verschlüsselt): Ein Umzug übersteht kein Beenden der App, außer das Konto ist schon
  vorbereitet – dann übernimmt es der nächste Start. Umzugsdateien liegen neben der Datenbank (`move/`, `move-staged/`), die
  Marken `move-hold` und `move-reset` lassen auch die Erweiterungen halten. Gerätename im Code ist `UIDevice.current.name`
  (ohne Berechtigung nur „iPhone“). Ein laufender Anruf endet mit der Bestätigung. Keine neuen Hello-Merkmale, Migrationen
  oder Info.plist-Schlüssel.
- Nach jedem Übernehmen eines Kontos (Wiederherstellen in Einrichtung und Einstellungen, Umzug) fällt das Postfach-Geheimnis
  weg wie in der App: Das Gerät richtet ein neues Postfach ein, der Node zieht das frühere desselben Kontoschlüssels hinein
  (`relay/src/mailbox.js`). iOS-Backups enthalten `ios/mailbox.key` weiterhin, übernommen wird es nicht mehr.
- Eingabefeld: Erwähnungen gibt es wie in der App nur in Gruppen; in Netz-Chats und im Eingabefeld eines Threads schlägt iOS
  niemanden vor (Annahme). Im Entwurf eines Chats bleiben sie nicht gespeichert, und aus dem Entwurf in die erste
  Bildunterschrift gehen sie nicht mit. Die Linkvorschau im Entwurf lädt nach kurzer Pause (600 ms); ist sie beim Senden noch
  nicht da, holt sie das Senden selbst wie bisher, mit „×“ entfernt geht keine. Die Kamera ist eine eigene (`Media/Camera/`, AVFoundation: tippen für ein
  Foto, halten für ein Video, Videonotiz als dritter Modus – in anonymen Gruppen nur Fotos, denn Videos gingen als Datei); Fotos
  und Videos laufen danach durch den Sendedialog. Dokumente und Audio gehen erst durch den Dialog „Datei senden?“ bzw. „Audio senden?“ (Bildunterschrift, „Senden
  planen“). „Einmal ansehen“ für Sprachnachrichten gibt es wie in der App nur bei festgestellter Aufnahme.
- Medien in Gruppen: alles, was der Einzelchat sendet, geht mit den Gruppenregeln (wer senden darf, Mitglieder je Umschlag); in
  anonymen Gruppen keine Datei-Angebote (wie die App), Live-Standort und die Bitte darum nur im Einzelchat (Annahme – ihre
  Aktualisierungen laufen hier nur im Einzelchat). Dateien einer Gruppennachricht lädt iOS beim Absender der Nachricht.
- Geplante Medien (Migration `scheduled-1`: Spalten `sch_reply_to`, `sch_thread`, `sch_mentions`, `sch_media`, `sch_created`
  der Tabelle `scheduled`): vorbereitet wird beim Planen (wie bei geplanten Beiträgen) – Kopien in `scheduled/<ID>/` neben der
  Datenbank (ohne Datenbank im Temp-Ordner); zum Zeitpunkt gehen sie wie beim sofortigen Senden hinaus. Nach zwei begonnenen
  Versuchen geht eine geplante Nachricht nicht mehr von selbst, sie bleibt mit „Jetzt senden“ stehen.
- Kontakte teilen: iOS liest die Kontakte aus der Auswahl des Systems (`CNContactPickerViewController`, ohne Kontaktzugriff)
  statt aus einer eigenen Liste mit Suche; Notizen bleiben weg (wie die App), Apples eingebaute Bezeichnungen werden zu Arten,
  eigene bleiben Bezeichnung (X-ABLabel). Die vCard schreibt der Kern wie `VCard.write` der App.
- Termine aus dem Kalender: EventKit mit vollem Lesezugriff (`NSCalendarsFullAccessUsageDescription`, gefragt erst beim
  Öffnen von „Termin“; abgelehnt mit Weg in die Einstellungen). Die RRULE baut iOS aus den Bausteinen von EventKit (Ausnahmen
  einer Serie gehen wie in der App nicht mit); bei COUNT zählt iOS die übrigen Vorkommen in Fenstern von knapp vier Jahren (mehr
  erlaubt EventKit nicht), höchstens bis zum möglichen Ende der Serie. Die VTIMEZONE leitet iOS aus den Umstellungen im Jahr des
  Termins ab („letzter Sonntag“, wenn keine Woche mehr folgt, sonst „n-ter Sonntag“) – für die heute gültigen Regeln gleich der
  App (sechs Zonen in den Vektoren), bei Regeln wie „Sonntag ab dem 2.“ eine Näherung. Ohne Zone bzw. bei fester Abweichung
  bleibt UTC. Selbst eingeben bleibt möglich (auch ohne Kalenderzugriff); die App kennt das nicht.
- Chat löschen: Ein gelöschter Einzel- bzw. Netz-Chat steht mit Zeitpunkt in `cl_hidden_chats` (Migration `chatlist-1`) und fehlt in
  der Chatliste, bis danach eine Nachricht kommt oder man ihn öffnet (die App löscht die Konversation und legt sie dann neu an).
  iOS hat keine eigene Kontaktliste – jeder gespeicherte Kontakt ist ein Chat –, darum bleibt der Kontakt in den Auswahlen
  (neue Gruppe, Teilen, Status, „Neuer Anruf“, Suche nach Namen). Eine Gruppe wird ganz gelöscht, „Gruppe löschen“ nach dem
  Verlassen (Gruppeninfo, nur iOS) löscht wie „Chat löschen“. Leeren bzw. Löschen von einem anderen eigenen Gerät entfernt hier
  einen Chat nur, wenn danach nichts Geteiltes mehr darin steht (`removeChatFromOwnDevice` der App).
- Filter-Chips: Reihenfolge und Ausgeblendetes gehen jetzt wie in der App über die Kontoeinstellungen (`chatFilterPos:…`,
  `chatFilterHidden:…`); fehlen sie im gemerkten Stand, nimmt iOS die aktuellen Werte als Ausgangspunkt, damit kein Gerät die
  Vorgaben mit neuer Uhr verschickt. Neue eigene Listen kommen hinter alle Chips (`ChatFilterOrder.newPosition`).
- Mehrere Chats sperren fragt einmal nach Face ID bzw. Code. Der Sprung zu einem Suchtreffer gelingt innerhalb der geladenen
  (neuesten 500) Nachrichten. Eine gemeinsame Gruppe in der Kontaktinfo öffnet ihren Chat (die Gruppeninfo gibt es auf iOS nur
  am offenen Chat). Die Geräte eines Kontakts zeigt die Kontaktinfo wie die App nur zusammengefasst.
- Karte „Telefonnummer verknüpfen?“: iOS verrät keine SIM-Karte, die Karte erscheint deshalb nur auf dem iPhone und nur, solange
  weder Nummer noch E-Mail eingetragen sind; die Antwort steht in den Einstellungen des Kontos (`chatlist.discoveryAsked`, ohne
  Abgleich).
- „Neuer Anruf“: Antippen ruft per Sprache an wie die App; Videoanrufe beginnen im Chat. Eine Broadcast-Liste heißt im Export
  nach ihr („MeshUp-Chat mit …“); Sperren, Anheften usw. einer Liste gleicht iOS wie bisher nicht mit den eigenen Geräten ab.
- Keine neuen Hello-Merkmale oder Info.plist-Schlüssel; neue Migration `chatlist-1`.
- Vorschaubilder der Gruppen im Community-Stand rechnet iOS selbst mit ImageIO (mittig quadratisch, 96 px, JPEG bis 4 KiB) –
  nicht byte-gleich mit der App; der Stand trägt Bild und Prüfsumme zusammen, Empfänger prüfen nur, dass beide passen.
- Standard-Nachrichtendauer (`Privacy/Messenger+DefaultTimer.swift`): „neu“ ist ein Chat ohne Nachrichten, dessen Dauer nie
  gesetzt wurde (`timerAt` 0) – neue Kontakte (auch per Anfrage), Chats aus Gruppen sowie neue Gruppen und Communitys beginnen
  damit, wie die App; bestehende Chats bleiben. Abgleich eigener Geräte über `defaultDisappearingMs`, Koppeln und Umzug über
  `privacy_default_timer` wie die App (Vektoren in `kotlin-settingscalls.json`).
- „Automatisch sperren“ (`Privacy/AppLockPolicy.swift`, App `Account/AppLockDelay.swift`) zählt mit `ContinuousClock` ab dem
  Wechsel in den Hintergrund (läuft auch, wenn das Gerät schläft); ein zweiter Wechsel verschiebt den Beginn nicht. Den
  „Abstecher“ der App (3 Minuten frei nach Kamera, Dateiauswahl u. Ä.) braucht iOS nicht: Kamera, Fotos und Dateien öffnen dort
  in der App, die App geht dabei nicht in den Hintergrund. Die Wahl gilt nur auf diesem Gerät (wie die App).
- „WLAN & Hotspot“ aus (`Transport/Messenger+Lan.swift`): Bonjour, Listener und feste Adressen halten an, bestehende
  WLAN-Verbindungen schließen sofort (`MeshEngine.disconnect(kind:)`); den Hotspot der App gibt es auf iOS nicht, der Name
  folgt der App. Nur auf diesem Gerät.
- Reaktionen auf eigene Nachrichten (`Notifications/ReactionNotice.swift`): je Chat eine Benachrichtigung mit der neuesten
  Reaktion („Hat mit 👍 auf „…“ reagiert“, in Gruppen und Netz-Chats mit Namen davor), als Person der Reagierende; keine im
  offenen Chat, im stummen bzw. gesperrten Chat, von Blockierten, bei Systemzeilen und für eigene Reaktionen anderer eigener
  Geräte. Geht die Reaktion (zurückgenommen, Nachricht gelöscht oder abgelaufen) bzw. öffnet man den Chat, verschwindet
  sie (`NotificationRules`). Den Knopf „Als gelesen markieren“ der App hat sie nicht – Wegwischen genügt. Die Schalter je Art liegen
  in der Datenbank (`notify.reactions.direct`/`notify.reactions.groups`, nur dieses Gerät). Die Notification Service Extension
  zeigt sie ebenso (`Notifications/ReactionNotifications.swift` liegt in beiden Zielen).
- Töne je Art (`Notifications/NotificationTones.swift`, App `Notifications/NotificationSounds.swift`): iOS spielt für
  Benachrichtigungen nur Töne aus dem App-Bundle bzw. `Library/Sounds` (der App Group, damit auch die Erweiterung sie
  findet) – eigene Töne aus Dateien und die Töne des Systems wie in der App gibt es deshalb nicht, sondern fünf
  mitgebrachte Hinweistöne und drei Klingeltöne (`Resources/Sounds/*.caf`), dazu „Standard (iOS)“ und „Kein Ton“. Netz-Chats
  folgen Einzel- bzw. Gruppenchats; Feed, Communitys, Status und verpasste Anrufe behalten den Ton von iOS. Der Klingelton
  geht an CallKit (`ringtoneSound`, ab dem nächsten Anruf); „Kein Ton“ gibt es dort nicht, CallKit klingelt immer (stumm über
  den Schalter des iPhones). Lautstärke und Vibration je Art steuert iOS selbst.
- Zoom und Objektivwechsel (`Calls/CameraZoom.swift`, App `Calls/CallVideo.swift`): hinten läuft die virtuelle Kamera
  (`builtInTripleCamera`, sonst `builtInDualWideCamera`, `builtInDualCamera`, Hauptkamera); sie schaltet selbst zwischen den
  Objektiven um, ihre Umschaltpunkte (`virtualDeviceSwitchOverVideoZoomFactors`) werden zu den optischen Stufen der App, 1× ist
  die Hauptkamera. Vorn die Weitwinkelkamera mit 1× und 2× (Ausschnitt). Beim Kamerawechsel zurück auf 1× wie die App.
- „Groß anzeigen“ (`Calls/CallSpotlight.swift`) wie der Spotlight der App: ab drei Kacheln, nur für Bilder anderer; wer
  seinen Bildschirm teilt, erkennt iOS an `FLAG_SCREEN` im Bild.
- Bildschirm teilen (`Calls/CallManager+Screen.swift`, App `Calls/ScreenShare.swift`, Erweiterung `ScreenShare/`): Der Kern
  sendet beim Teilen mit `VideoProfile.screen` (wie `VideoProfile.screen` der App) und `FLAG_SCREEN`, auch bei verdecktem
  Anrufbildschirm, und meldet die Gegenseite mit VIDEO_ON neu an – kein neues Leitungsformat. Die Erweiterung verkleinert jedes
  Bild (höchstens 15 je Sekunde) auf höchstens 1280 Punkte und schickt es roh (NV12) über einen Unix-Socket im Ordner der App
  Group an die App (`ScreenFrameHeader`, nur zwischen den beiden Prozessen); kodiert wird in der App wie das Kamerabild.
  „Teilen beenden“ in der App trennt den Socket, die Erweiterung endet dann mit „Bildschirm teilen beendet“; ohne Videoanruf
  endet sie mit „Bildschirm teilen ist nicht möglich“. Ob iOS den H.264-Encoder der App im Hintergrund durchgehend zulässt,
  ist nur auf einem Gerät zu prüfen (im Simulator gibt es keine Übertragung); verweigert er, bleibt bei der Gegenseite das
  letzte Bild stehen, bis die App wieder vorn ist. Neues Ziel `MeshUpScreenShare` (`eu.threedns.meshup.ios.screenshare`,
  App Group wie die anderen Erweiterungen), keine neuen Info.plist-Schlüssel der App, Hello-Merkmale oder Migrationen.
- Chatverlauf – Auswahl: Der lange Druck gehört auf iOS dem Kontextmenü; die Auswahl beginnt dort mit „Auswählen“, danach
  schaltet Antippen um (ein Album zählt als eine Nachricht). Systemnachrichten und gelöschte lassen sich nicht auswählen.
  „Für alle löschen“ prüft in Netz-Chats keine Frist des Netzes (caps), wie bisher im Menü einer Nachricht.
- Threads: Medien, Sticker und Standort aus dem Thread tragen die Wurzel (`Messenger.outgoingThread`, TaskLocal); die
  Rückfall-Antwort eigener Thread-Nachrichten zeigt auf die Wurzel (die App nimmt die neueste im Thread). Umfragen und geplante
  Medien bietet die Thread-Ansicht nicht an; Anpinnen gibt es dort nicht (wie die App).
- Angepinnte Nachrichten (Migration `chatview.1-pins`: Tabelle `cv_pins` mit `chat`, `id`, `pinned_at`, `changed_at`; das
  Ende steht weiter in `messages.pinned_until`): höchstens drei, der vierte löst den ältesten, ältere Änderungen (`at` des
  Pins) überholen neuere nicht; die Leiste zeigt den zuletzt angepinnten zuerst. Hinweise im Verlauf („… hat eine Nachricht
  angepinnt“) schreibt iOS wie die App; antippen springt hin.
- Großansicht: Sie zeigt Fotos und Videos des Chats (ohne gelöschte, „Einmal ansehen“, Sticker und Videonachrichten) und lädt
  die Originaldatei eines Fotos nach; Videos im Verlauf spielen wie bisher direkt. „Festlegen als“ Gruppenbild bzw.
  -banner nur für Admins aktiver MeshUp-Gruppen (nicht in Netz-Chats), Hintergründe nur auf diesem Gerät.
- Eigene Emoji der Netze (Migration `chatview.2-emoji`: Spalten `cv_emojis` – Bereiche als JSON wie die App – und
  `cv_reaction_images` – Kurzname → Datei – in `messages`): Bilder liegen einmal je Inhalt im Ordner `emoji` neben der
  Datenbank, Verwaistes räumt der Kern höchstens täglich auf. `Reaction.emojiImage` und `Edit.emojis` liest der Kern direkt
  aus dem inneren Inhalt (`Payload` bleibt unverändert). Animierte zeigt iOS als Standbild; mitreagieren mit einem eigenen
  Emoji geht nicht (eigene Reaktionen bleiben gewöhnliche Emoji). Backup und Umzug nehmen Bilder und Bereiche mit, die
  Kopplungsdatei nicht – dort steht wieder „:name:“.
- Leser in Matrix-Gruppen: nur mit eingeschalteten eigenen Lesebestätigungen (wie die App); einen Leser antippen öffnet keine
  Info, weil iOS für Mitglieder eines Netzes keine eigene Info-Seite hat.
- Netz-Gruppen und Communitys verwalten: Angeboten wird wie in der App nur, was Bridge (`member.v1`, `community.v1` …), Netz
  (`caps`) und eigene Rolle zulassen; ohne Angabe zur Rolle entscheidet die Bridge. Die Schalter „Medien sofort laden“ und
  „Online-Status austauschen“ gelten für alle Netze, nicht je Netz, und nur auf diesem Gerät (`settings` `net.mediaAuto`,
  `net.presence`). Statt der eigenen Info-Seite der App öffnet ein Mitglied ein Blatt mit Kennungen, Info und Aktionen; Bilder
  der Community ändert „Community bearbeiten“ (dort gleich, nicht erst mit „Speichern“). Unternehmen und Datum der Info eines
  Kontakts zeigt iOS nicht. Name über der Blase und Erwähnungen in Netz-Gruppen öffnen dasselbe Blatt. Eingeladene und
  Gebannte stehen im gespeicherten JSON des Chats, eingehende Einladungen in `net_space_invites` (Migration
  `net.3-space-invites`). Keine neuen Hello-Merkmale oder Info.plist-Schlüssel, das Drahtformat bleibt.
- „In MeshUp schreiben“: Der Knopf steht direkt an der Karte in der Blase (die Details zeigt das System mit
  `CNContactViewController`); nachgeschlagen wird, sobald die Karte erscheint, das Ergebnis merkt sich die App bis zum Neustart.
  Keine neuen Hello-Merkmale oder Info.plist-Schlüssel.
- Status-Editor: Text in der Systemschrift (SF) statt Roboto; Größen, Umbruchbreite, Umrandung, Hintergrund, Schatten und Abstände
  rechnet iOS wie `StoryOverlays` der App, Zeilen brechen trotzdem nicht Pixel für Pixel gleich um. Ein Renderer (CoreText)
  zeichnet Vorschau und eingebranntes Bild. Gesten über UIKit (Ziehen, Zoomen und Drehen gleichzeitig, Einrasten mit Haptik).
  Die Bildunterschrift setzt keine Emoticons in Emojis um (die App tut es beim Tippen, wenn eingeschaltet).
- Kamera im Status: dieselbe eigene Kamera wie im Chat (Videos höchstens 90 s); ohne Kamera fehlen „Kamera“ und „Video“.
- Ebenen auf Videos brennt iOS beim Umwandeln ein (CoreImage-Komposition über `AVAssetExportSession`, 720p, Ausschnitt gleich
  mit), danach wie bisher Maße und Vorschaubild; ohne Ebenen und Ausschnitt bleibt die bisherige Umwandlung.
- Emoji-Katalog: iOS nimmt `app/src/main/assets/emoji_de.tsv` der App (Verweis in `project.yml`, keine Kopie) und lässt Emojis
  weg, die die Systemschrift nicht kennt; „Zuletzt verwendet“ (32) gilt nur auf diesem Gerät.
- „Als Status teilen“ öffnet für jedes Foto und Video nacheinander den Editor, der geteilte Text wird Bildunterschrift des ersten.
  Videos über 90 s schneidet die Erweiterung auf die ersten 90 s (ihr fehlt die Zuschneide-Ansicht der App). „Mein Status“ in
  der Teilen-Erweiterung an Chats bleibt ohne Editor (Text und Fotos). Für Videos nimmt „Als Status teilen“ jetzt
  `NSExtensionActivationSupportsMovieWithMaxCount` (30); sonst keine neuen Info.plist-Schlüssel, Hello-Merkmale oder
  Migrationen, das Drahtformat bleibt (Erwähnungen im Status stehen schon in `kotlin-status.json`).
- Filter-Chips im Status-Reiter erscheinen wie in der App nur, solange Status aus einem Netz da sind; die Netz-Chips tragen den
  Namen des Netzes. Collage: Tauschen per langem Drücken und Ziehen, Fotos mit ImageIO verkleinert (Seite 1600 bzw. ab vier
  Fotos 1200 px).
- Abspielen während des Ladens (`FileStream`, `FileStreamAsset`, `FilePlayer`): Reihenfolge wie `P2PDataSource` und der Planer der
  App – ab der Abspielstelle bis zum Ende, dann von vorn. AVPlayer liest an mehreren Stellen zugleich; jede offene Anfrage bekommt
  zuerst ihren Block. Fehlt einer, wartet die Wiedergabe ohne Frist (auch wenn gerade kein Gerät mit der Datei da ist: „warte auf ein
  Gerät mit der Datei“). Ein Block geht erst an den Player, wenn er geprüft ist (Prüfsumme bzw. Schlüssel); ein falscher wird
  verworfen und erneut verlangt. Klartext liegt bis zum Schluss nur im Speicher. Abspielen einer nicht geladenen Datei startet den
  Download auch im Mobilfunk, Schließen lässt ihn weiterlaufen. Teilen und Sichern gibt es erst, wenn alles da ist. In der Großansicht
  startet das Wischen zu einem Video keinen Download, erst das Abspielen.
- Eigenheiten von AVPlayer (gemessen): Ohne Daten gibt er beim Öffnen nach 10 bis 17 s auf – `FilePlayer` öffnet neu, sobald die
  fehlende Stelle da ist. Bei WAV liefe er stumm über eine Lücke hinweg und blockierte beim Spulen den Hauptthread; WAV mit ein oder
  zwei Kanälen bekommt er deshalb als QuickTime-Film mit hier erzeugtem Inhaltsverzeichnis (`WavMovie`, dieselben Tondaten), anderen
  unkomprimierten Ton (AIFF, CAF, Mehrkanal-WAV) erst ganz geladen.
- Sticker anzeigen: Eine Ansicht für alle Orte (`StickerView`). Animiertes läuft wie in der App im Chat, im Thread und groß immer –
  „GIFs automatisch abspielen“ gilt dort nur für GIFs; Sticker-Fach (mit Punkt an Animierten), Paketkarte und Status zeigen
  Standbilder. Bei „Bewegung reduzieren“ bzw. abgeschalteten animierten Bildern steht das Standbild (die App kennt das nicht).
  Gezeichnet wird im Hintergrund, höchstens zwei Bilder zugleich und 30 je Sekunde (15 im Stromsparmodus), nur was zu sehen ist; wer
  im Schnitt über 0,15 s je Bild braucht, bleibt stehen.
- Lottie (`Lottie/`): gezeichnet mit Core Graphics statt der Bibliothek der App. Es gehen Formebenen (Pfad, Rechteck, Ellipse, Stern,
  Füllung, Verlauf, Strich mit Muster, Trim Path, runde Ecken, Wiederholer, Pfade verbinden), Farbflächen, eingebettete Bilder,
  Kompositionen mit Zeitumrechnung, Masken, Track Mattes, Eltern und Mischmodi. Nicht: Textebenen, Effekte, Ausdrücke, 3D –
  sie fehlen im Bild; bleibt es dadurch ganz leer, steht das Vorschaubild bzw. Emoji da. Verweise auf fremde Bilder werden nie
  geladen. Grenzen in `LottieLimits` (2 MiB entpackt wie die App, 2000 Ebenen, 60 s, Aufwand je Bild). Gepackte Dateien (gzip wie
  `.tgs`, ZIP wie `.lottie`) entpackt iOS beim Hinzufügen; verschickt wird wie in der App immer das JSON.
- Sticker-Editor: Freistellen macht Vision (`VNGenerateForegroundInstanceMaskRequest`) statt der Modelle der App – kein Nachladen von
  MagicTouch. „Motiv wählen“ nimmt darum die von Vision getrennten Motive; der erste Tipp ersetzt die Auswahl, jeder weitere nimmt
  eins dazu. Anders als in der App wird gleich beim Öffnen freigestellt („Rückgängig“ holt das ganze Bild zurück). iOS schreibt kein
  WebP, eigene Sticker sind darum PNG.
- Abgleich der Sticker eigener Geräte (`StickerSyncRules`, Uhren wie `StickerSync` der App): Pakete, Einträge, Favoriten und die
  Reihenfolge der Pakete, Lottie zlib-gepackt mit Standbild, Medien nur auf Nachfrage bzw. beim ersten Mal und in Stücken; einem
  Eintrag darf das Medium fehlen – er erscheint, sobald es da ist. Neue Migration `stickers-2` (Spalte `my_stickers.st_still`,
  Standbild eines Lottie-Stickers); keine neuen Hello-Merkmale oder Info.plist-Schlüssel, das Drahtformat ist das der App.
- Automatisch laden über Mobilfunk (`AutoDownload`, `mobileAutoDownload` der App; ab Werk Fotos/GIFs und Sprach-/Videonachrichten/
  Audio): Als Mobilfunk gilt, was iOS als teuer (`isExpensive`: Mobilfunk, persönlicher Hotspot) oder eingeschränkt
  (`isConstrained`: Datensparmodus, auch im WLAN) meldet, ebenso kein Netz (nur Bluetooth). Die Auswahl gilt zusätzlich zu den 50 MB
  (Status 30 MB) und in Netz-Chats zu „Medien sofort laden“ (`net.mediaAuto`): Es lädt nur, was alle Regeln erlauben. Geprüft wird,
  wenn das Angebot eintrifft; was schon lädt, lädt auch im Mobilfunk weiter. Beide Einstellungen gelten wie in der App nur auf
  diesem Gerät (nicht im Abgleich eigener Geräte, nicht beim Koppeln). Keine neuen Migrationen, Hello-Merkmale oder
  Info.plist-Schlüssel, das Drahtformat bleibt.
