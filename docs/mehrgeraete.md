# Mehrere Geräte

Ein Konto auf mehreren Handys und Tablets: Jedes Gerät hat einen eigenen Schlüssel, Nachrichten und
Anrufe kommen auf allen an. Das neue Gerät wählt in der Einrichtung „Mit bestehendem Konto verknüpfen“
und zeigt einen QR-Code; das Hauptgerät scannt ihn unter Einstellungen → Verknüpfte Geräte → „Gerät
hinzufügen“. Wie bei WhatsApp stehen Computer und Handys dort zusammen: „Handys und Tablets“ zeigt immer die eigenen
Geräte (auch nur dieses als Hauptgerät), darunter „Computer“; ein Hinweis unter „Gerät hinzufügen“ sagt, wie ein neues
Handy dazukommt. Läuft MeshUp auf dem neuen Handy schon mit einem eigenen Konto, geht es dort über Einstellungen →
Konto → „Mit anderem Konto verknüpfen“ ([siehe unten](#handy-mit-eigenem-konto-hinzufügen)) – ohne App-Daten zu löschen
oder neu zu installieren.
Zurück zur [README](../README.md); die übrige Technik steht unter
[So funktioniert es](so-funktioniert-es.md).

**Inhalt:** [Konto und Geräteliste](#konto-und-geräteliste) · [Koppeln](#koppeln) ·
[Handy mit eigenem Konto hinzufügen](#handy-mit-eigenem-konto-hinzufügen) · [Lückenfüller](#lückenfüller) · [Nachrichten auf allen Geräten](#nachrichten-auf-allen-geräten) ·
[Zustand abgleichen](#zustand-abgleichen-phase-4) · [Sticker](#sticker-pakete-und-favoriten) ·
[Eigene Listen](#eigene-listen-der-chatliste) ·
[Gruppen, Pseudonyme und Broadcast-Listen](#gruppen-pseudonyme-und-broadcast-listen-phase-7) ·
[Hauptgerät übertragen oder ersetzen](#hauptgerät-übertragen-oder-ersetzen) · [Backups](#backups) ·
[Anrufe auf mehreren Geräten](#anrufe-auf-mehreren-geräten)

## Konto und Geräteliste

Konto = bisheriger Schlüssel, jedes weitere Gerät hat einen eigenen; das Konto beglaubigt sie in
einer signierten, versionierten Geräteliste (XEdDSA, Zustimmung jedes Geräts, Widerrufe dauerhaft),
die nur Kontakte bekommen.

## Koppeln

Das neue Gerät zeigt einen QR-Code (Geräteschlüssel, Geheimnis, Adressen), das Hauptgerät verbindet
sich über WLAN, Bluetooth oder Mesh-Node (Frames PAIR/PAIR_DATA) und schickt Profil, Kontakte,
Gruppen und Verlauf wie ein Backup, aber an den Geräteschlüssel verschlüsselt und ohne
Kontoschlüssel – Texte und Vorschaubilder oder auch Fotos und Sprachnachrichten in voller Größe
(Größe je Auswahl vorher, in voller Größe nur über WLAN oder Bluetooth; Videos und Dateien lädt das
neue Gerät per P2P).

Der Feed kommt mit derselben Datei: wem ich folge, wer mir folgt, Ausgeblendete, alle eigenen Beiträge
samt Kommentaren und Reaktionen und die neuesten 100 Beiträge der Zeitleiste – deren Fotos immer wie
sie sind (ihre Signatur gilt für genau diese Bytes), Videos per P2P. Einzelheiten in
[feeds.md](feeds.md#mehrere-geräte).

Bricht die Übertragung ab, setzt ein neuer Versuch hinter dem letzten geprüften Block fort (SHA-256
je Block, Teilstand an Schnappschuss und Konto gebunden, nach 48 Stunden neu); Fotos lassen sich
später vom Hauptgerät nachladen (FETCH); was das Hauptgerät selbst nicht hat, bleibt über einen
Neustart „nicht verfügbar“ (erneuter Versuch nach drei Tagen bzw. bei einem anderen Hauptgerät).

Was ab dem Schnappschuss am Hauptgerät ankommt oder entsteht (Nachrichten, Reaktionen, Bearbeiten,
Löschen, Gruppenstand, Lesestand, Kontakte, Einstellungen), bekommt das neue Gerät nachgeliefert:
Abgleich und Brücke gehen schon während der Kopplung an das Gerät, das gerade gekoppelt wird; dessen
Umschläge hält es bis zum Neustart als Zweitgerät zurück, weitergereichte Nachrichten kommen dann
ohne Benachrichtigung. Laufende Status (eigene und von Kontakten) gehen dabei mit, der Zeitpunkt des
Schnappschusses bleibt auf beiden Geräten gespeichert. Laufende Status aus den Netzen einer Bridge (WhatsApp …) schickt
das Gateway einem neuen Gerät nicht (nur Chats, Kontakte und Anmeldungen) – die reicht das Hauptgerät einmal je eigenem
Gerät nach (`own-net-story`, beim Koppeln bzw. für schon gekoppelte Geräte nach dem nächsten Start), samt „schon
angesehen“; Bilder klein im Inhalt, große und Videos holt das Gerät beim Gateway. Neue kommen danach vom Gateway selbst.

Ein Vordergrunddienst („dataSync“) hält Koppeln, Nachladen und Abgleich auf beiden Seiten am Laufen,
auch wenn die App im Hintergrund liegt.

## Handy mit eigenem Konto hinzufügen

Den QR-Code zum Verknüpfen zeigt nur ein Handy ohne Konto. Ist MeshUp dort schon mit einem eigenen Konto eingerichtet,
führt Einstellungen → Konto → **„Mit anderem Konto verknüpfen“** hin: Das bisherige Konto verschwindet dabei von diesem
Handy, danach startet die App neu und zeigt gleich den QR-Code, den das Hauptgerät des anderen Kontos unter Verknüpfte
Geräte → „Gerät hinzufügen“ scannt. Vorher fragt die App je nach Lage nach (Regeln in `devices.Relink`):

- **Einziges Gerät des Kontos** (Hauptgerät, höchstens Computer verknüpft): Warnung, dass Chats, Kontakte, Gruppen,
  Einstellungen und Schlüssel gelöscht werden und das Konto ohne Backup verloren ist (Kontakte erreichen die alte
  Kurz-ID nicht mehr); dazu der Stand des letzten Backups mit „Backup erstellen“, ggf. der Hinweis auf Computer und
  verbundene Netze, ein Haken „Ich weiß, dass …“ und „Löschen und verknüpfen“.
- **Zweitgerät:** dasselbe wie Verknüpfte Geräte → „Abmelden“ (Bitte ans Hauptgerät; antwortet es nicht, entfernt man
  das Gerät dort von Hand) – „Abmelden und verknüpfen“. Auf den anderen Geräten bleibt alles.
- **Ersetztes Hauptgerät** (ein anderes hat übernommen): nur löschen, das Konto läuft dort weiter.
- **Hauptgerät mit weiteren Handys oder Tablets:** gesperrt – ohne Hauptgerät könnten sie keine Geräte mehr
  hinzufügen oder entfernen. Erst unter Verknüpfte Geräte eines davon „Zum Hauptgerät machen“ (danach ist dieses Handy
  Zweitgerät, siehe oben) oder die anderen entfernen.
- Läuft gerade eine Kopplung, eine Übertragung des Hauptgeräts oder ein Backup, heißt es erst warten.

Bestätigt wird mit Fingerabdruck, Gesicht oder PIN, sofern das Handy eine Displaysperre hat (auch ohne App-Sperre).
Gelöscht wird wie beim Abmelden (`AccountReset`): erst vormerken, dann beim Push-Verteiler abmelden bzw. ein FCM-Token
löschen, Benachrichtigungen, geplante Jobs (automatisches Backup, Netzprüfung), die Freigabe des Backup-Ordners und die
Chat-Shortcuts entfernen; beim nächsten Start, bevor irgendetwas sie öffnet, Datenbank (samt eigener Geräteliste),
Dateien, Einstellungen, Teilstände, Cache und WebView-Daten beiseitelegen und im Hintergrund löschen und den
Keystore-Schlüssel verwerfen, mit dem Kontoschlüssel und Pseudonyme versiegelt waren. Danach entsteht ein frischer
Schlüssel wie nach einer Neuinstallation; die Einrichtung beginnt gleich mit „Mit bestehendem Konto verknüpfen“, zurück
geht es zur Begrüßung. Dasselbe Gründliche gilt jetzt auch beim Abmelden, Entfernen und für ein ersetztes Hauptgerät.

## Lückenfüller

Frame `GAP`, nur zwischen eigenen Geräten. Bei jeder Verbindung – direkt vollständig, über den
Mesh-Node nur Text – vergleichen beide je Chat und Tag Anzahl und Prüfsumme der Nachrichten samt
Zustand (90 bzw. 30 Tage, gesendet laut Absender), liefern Fehlendes gezielt nach (gedeckelt je
Runde, höchstens alle sechs Stunden, die erste Runde nach dem Koppeln sofort, von Hand unter
Verknüpfte Geräte), gleichen gelöscht, bearbeitet, gelesen, abgespielt und Häkchen nach vorn an und
tauschen die logischen Uhren von Kontakten, Chats, Gruppenstand, Broadcast-Listen und eigenen Listen (nie anonyme
Gruppen), Einstellungen und Profil, wo sie abweichen. Nachgeliefertes behält seine Zeit und seinen
Lesestand und benachrichtigt nie; „für mich gelöscht“ und geleerte Chats bleiben es.

## Nachrichten auf allen Geräten

Wer die Liste kennt, versiegelt je Gerät einen eigenen Umschlag (✓ an irgendein Gerät, ✓✓ von einem
geöffnet, blau auf einem gelesen); die eigenen Geräte gleichen Nachrichten, Bearbeiten, Löschen,
Reaktionen, Stimmen, Anpinnen und Gruppenstand über `own` ab (logische Uhr: die letzte Änderung
gewinnt).

Zweitgeräte senden in der Absender-Hülle `mdd` samt Liste. Was nur das Hauptgerät erreicht (ältere
Version, veraltete Liste), reicht es weiter (`bridged`); ein Zweitgerät schickt älteren Gegenübern
über das Hauptgerät, das als Konto neu versiegelt („Wartet auf dein Hauptgerät“). Push-Adresse und
Tunnel am Mesh-Node je Gerät.

## Zustand abgleichen (Phase 4)

Abgeglichen werden Lesestand, „abgespielt“ und „Einmal ansehen“ geöffnet – Benachrichtigungen
verschwinden auf allen Geräten, auch wenn das „gelesen“ vor der Nachricht ankommt (in Netz-Chats geht das „gelesen“
über das Gateway: es spiegelt es als `net-rr` mit „self“ an die anderen Geräte und weckt sie, wenn in dem Chat seit dem
letzten Mal eine Nachricht geweckt hat; die App räumt die Benachrichtigung dann still weg; ohne Lesebestätigungen schickt
die App `net-read` mit `mirrorOnly` – das Gateway (Merkmal `readmirror.v1` im NetHello) gibt es dann nur an die eigenen
Geräte weiter, nicht ins Netz) –, Kontakte mit
Alias, Blockierung und Löschen, angeheftet, stumm, Favorit, gesperrt, archiviert (seit DB 47), geleert und gelöscht, Nachrichtendauer,
Profil, eigene Status samt Ansehen und Likes, Anrufliste (`own-call`, siehe
[Anrufe](#anrufe-auf-mehreren-geräten); Löschen aus der Liste `own-call-delete`), Häkchen (✓✓ über gesammelte Quittungen) und die
Konto-Einstellungen, die auch beim Koppeln mitkommen (dazu Reihenfolge und „ausgeblendet“ der eingebauten Filter- und der
Netz-Chips, siehe [Eigene Listen](#eigene-listen-der-chatliste)); je Wert gewinnt die letzte Änderung nach einer logischen Uhr.

Einen Live-Standort misst nur das Gerät, das ihn begonnen hat, die anderen zeigen ihn mit, „Beenden“
geht von jedem. Je Gerät bleiben Transporte, Hintergrund und Push, Benachrichtigungston, Design,
Medienqualität, App-Sperre, Backup-Ordner, verknüpfte Computer und Entwürfe. Wer nur ein Gerät hat,
schickt nichts davon.

## Sticker-Pakete und Favoriten

Die eigene Sticker-Sammlung ist auf allen eigenen Handys dieselbe (`own-stickers`, `data/StickerSync.kt`, Regeln in
`devices/StickerSyncRules.kt`): Paket anlegen (auch per „Hinzufügen“ eines geteilten Pakets), umbenennen, löschen, Sticker
hinein, heraus und verschieben, die Reihenfolge der Pakete und Favoriten. Je Wert gewinnt die letzte Änderung nach der
logischen Uhr – Bestehen bzw. Löschen eines Pakets, Name, die Sticker darin samt Reihenfolge (als Ganzes), die Reihenfolge
der Pakete, je Sticker „Favorit“; die Uhren stehen in `own_clocks` (`stickerpack:<ID>[:name|:items]`, `stickerpacks:order`,
`stickerfav:<SHA-256>`). Ein gelöschtes Paket bleibt gelöscht, bis es irgendwo später wieder angelegt wird. „Zuletzt
benutzt“ bleibt je Gerät.

- **Medien:** Wer einen Sticker neu in ein Paket bzw. zu den Favoriten nimmt, schickt ihn gleich mit (WebP wie es ist,
  Lottie gepackt mit Standbild; je Umschlag bis 560 KiB, mehr in weiteren). Fehlt einem Gerät trotzdem einer, bittet es das
  Gerät, von dem der Abgleich kam, darum (`want`) – die Antwort bringt Medium und Favoriten-Stand; beim Start fragt jedes
  Gerät nach Stickern, die seine Pakete nennen, die aber fehlen.
- **Koppeln:** Tabellen `stickers`, `sticker_packs`, `sticker_pack_items` und `own_clocks` kommen mit dem Schnappschuss,
  die Dateien mit `files/stickers` – das neue Gerät hat denselben Stand.
- **Schon gekoppelte Geräte (Erstabgleich):** Was vor dem Abgleich entstand (ohne Uhren), schickt jedes Gerät einmal als
  Erstabgleich (`merge`); der Empfänger führt zusammen statt zu ersetzen – Sticker eines Pakets aus beiden Geräten (Reihenfolge
  des Absenders, dahinter die eigenen), Favoriten beider, eigener Name bleibt – und antwortet einmal mit seinem eigenen
  (`reply`). Hat er mehr als der Absender, schickt er das Paket mit neuer Uhr zurück; danach gilt überall dasselbe.
  Merkzeichen `stickers:snapshot` in `own_clocks` (kommt beim Koppeln mit, der Lückenfüller vergleicht es nicht).
- **Lückenfüller:** Die Uhren der Sammlung tauscht er wie alle anderen; was ein Gerät verpasst hat, kommt über eine direkte
  Verbindung nach (Medien dann per `want`). Paketnachrichten im Verlauf (geteilte Pakete) liefert er nur direkt, nie über
  den Mesh-Node.

## Eigene Listen der Chatliste

Eigene Listen („Neue Liste“ über der Chatliste, seit DB 48, `data/ChatLists.kt`, Regeln in `devices/ChatListSync.kt`) sind auf allen
eigenen Handys dieselben: Jede Änderung geht vollständig als `own-chat-list` (Name, Emoji, Farbe, Reihenfolge, die Chats
darin, gelöscht) an die anderen Geräte. Je Eintrag – Name, Emoji, Farbe, Reihenfolge, je Chat „drin“ – gewinnt die letzte
Änderung nach der logischen Uhr (`own_clocks`: `list:<ID>:l.name`, `…:l.m.<Chat>` usw.); benennt ein Gerät um, während das
andere Chats hinzufügt, gilt beides. Gelöscht bleibt gelöscht (Grabstein in `chat_lists`), auch wenn eine ältere Änderung
später ankommt. Chats stehen mit der ID darin, die auf allen eigenen Geräten gleich ist (Konto des Gegenübers, UUID einer
Gruppe bzw. Broadcast-Liste, `x:`-ID eines Netz-Chats); kennt ein Gerät einen Chat (noch) nicht, bleibt er in der Liste und
erscheint, sobald es ihn gibt. Wird ein Chat gelöscht, fällt er auf jedem Gerät aus allen Listen.

- **Koppeln:** Tabellen `chat_lists`, `chat_list_members` und die Uhren kommen mit dem Schnappschuss.
- **Lückenfüller:** Die Uhren der Listen tauscht er wie alle anderen; was ein Gerät verpasst hat, kommt als `own-chat-list`
  nach. Ältere Versionen verwerfen den Typ still.
- **Ordnen** („Listen ordnen“ in der App, „Nach links/rechts“ am Computer ab Stufe 53): `ChatListSync.reorder` gibt nur den
  verschobenen Listen eine neue Reihenfolge (`l.pos`) – die längste schon richtige Folge bleibt, die übrigen bekommen eine Zahl
  zwischen ihren Nachbarn, notfalls werden alle neu nummeriert. Je Liste gilt die spätere Änderung; ordnen zwei Geräte
  gleichzeitig, steht jede Liste dort, wohin sie zuletzt geschoben wurde.
- **Computer:** zeigen und ändern die Listen über das Handy (Stufe 45, `desktop/DesktopChatLists.kt`).
- **Alle Filter-Chips** (`devices/ChatFilterOrder.kt`): „Ungelesen“, „Favoriten“ und „Gruppen“ stehen mit den Listen in einer
  gemeinsamen Reihenfolge nach „Alle“ – eine Zahl für alle, sortiert wie `l.pos`. Die Listen behalten ihre Zahl in
  `own-chat-list`; die der eingebauten (feste Schlüssel `@unread`, `@favorites`, `@groups`) und ob sie ausgeblendet sind,
  gehen als Konto-Einstellung (`own-settings`, `data/AccountSync.kt`) mit eigener Uhr je Filter:
  `setting:chatFilterPos:@unread` = Zahl, `setting:chatFilterHidden:@groups` = 0/1. Gewählt wurde der vorhandene
  Einstellungs-Abgleich statt eines eigenen Typs: Er hat schon Uhr je Name, Lückenfüller und Koppeln (`AccountSettings`),
  ältere Versionen überlesen unbekannte Namen, und eingebaute Filter sind keine Listen (keine Chats, nicht löschbar).
  Ordnen gibt wie bisher nur den verschobenen Chips eine neue Zahl (`ChatListSync.reorder` über alle); hat niemand einen
  eingebauten verschoben, gilt seine Standardzahl weit vor jeder Liste – so stehen sie ohne Abgleich wie bisher vorn.
  Ältere Versionen ordnen nur die Listen untereinander; deren Reihenfolge bleibt überall gültig, die eingebauten
  behalten ihre Zahl. Neue Listen kommen hinter alle Chips. Der Computer bekommt Reihenfolge und Ausgeblendetes ab Stufe 54
  (`filters` an „chatLists“) und ändert sie über das Handy („chatFilterOrder“, „chatFilterHide“).
- **Netz-Chips** (WhatsApp, Signal, Telegram, Matrix …) gehören zur selben Reihenfolge: fester Schlüssel je Netz
  `@net:<Netz>` (die Netz-Kennung der Chats, etwa `@net:whatsapp`), abgeglichen wie die eingebauten –
  `setting:chatFilterPos:@net:whatsapp` = Zahl, `setting:chatFilterHidden:@net:signal` = 0/1, beim Koppeln in
  `AccountSettings` (höchstens 64 Netze). Anders als die eingebauten hat ein Netz keine Standardzahl: Ohne gespeicherte Zahl
  steht es wie bisher hinter allen anderen (in der Reihenfolge, in der die Chatliste die Netze nennt), und nichts geht in
  den Abgleich. Eine Zahl bekommt es erst, wenn es selbst verschoben wird – oder wenn etwas zwischen bzw. hinter die Netze
  ohne Zahl rückt; dann bekommen diese alle zugleich ihre gedachte Zahl, damit sie so stehen bleiben. Einen Netz-Chip gibt
  es nur, solange es Chats in dem Netz gibt; die Zahl eines Netzes ohne Chats bleibt gespeichert und gilt wieder, sobald
  es Chats hat. Ausgeblendet verschwindet nur der Chip – die Chats bleiben unter „Alle“; ein gewählter ausgeblendeter
  Netz-Chip gilt als „Alle“ (gemerkt bleibt er je Gerät). Ältere Versionen überlesen die Namen (unbekannter Schlüssel) und
  zeigen die Netze hinten. Der Computer bekommt die Netz-Schlüssel ab Stufe 55 in `filters`; ein Computer der Stufe 54
  überliest sie und schickt „chatFilterOrder“ ohne Netze – dann behalten die Netze ihren Platz.

## Gruppen, Pseudonyme und Broadcast-Listen (Phase 7)

Gruppen lassen sich von jedem eigenen Gerät verwalten (anlegen, umbenennen, Bild, Mitglieder,
Admins, Sperren, Anpinnen-Regel, Einladungslink – der Link nennt weiter das Konto); gegenüber
älteren Mitgliedern über das Hauptgerät. Die eigenen Geräte gleichen den Gruppenstand als
`own-group` mit einer logischen Uhr je Eintrag ab, so gelten gleichzeitige Admin-Aktionen beide;
fehlt dem Stand bei den Mitgliedern (höchste Version, Format unverändert) danach etwas, schickt das
Hauptgerät ihn neu. Beitrittsanfragen erscheinen auf allen Geräten (ohne Mehrgeräte-Hülle über die
Brücke) und werden genau einmal entschieden: das Hauptgerät sofort, ein Zweitgerät bzw. ein
verspätet erreichtes Hauptgerät nach kurzer Wartezeit, wenn bis dahin kein anderes entschieden hat.
Signierte Gruppenstände ([So funktioniert es](so-funktioniert-es.md#gruppenstand)) signiert ein
Zweitgerät mit seinem Geräteschlüssel und legt die Geräteliste des Kontos bei; Gründer und
Ernennungen kommen im Abgleich mit.

Anonyme Gruppen laufen auf allen eigenen Geräten: Das Pseudonym bleibt nach außen ein Schlüssel ohne
Geräteliste (sie würde mit der Zahl der Geräte einen Fingerabdruck zur Liste des Kontos liefern);
seinen privaten Schlüssel bekommt ein Gerät nur über eine direkte Verbindung in der Nähe (Frame
PSEUDONYM, nie über einen Mesh-Node, nie in Umschlägen), frühestens zehn Minuten nach dem Beitritt
und nach einer zufälligen Wartezeit ab dem Verbindungsaufbau. Danach reicht das Gerät, das einen
Umschlag an das Pseudonym öffnet, ihn an die anderen weiter (`pseudo`, von P an einen
Zustellschlüssel je Gerät, den nur die eigenen Geräte kennen – kein Konto- oder Geräteschlüssel,
gesammelt und zufällig verzögert); frühere Nachrichten bleiben auf dem Gerät, das beigetreten ist.

Broadcast-Listen gleichen sich ab (`own-broadcast`: Name und je Empfänger mit Uhr); die Kopien einer
Rundnachricht nennen ihr Original, so steht es auf allen Geräten auch in der Liste.

## Hauptgerät übertragen oder ersetzen

**Hauptgerät übertragen** (Verknüpfte Geräte, mit Fingerabdruck bzw. PIN): Der Kontoschlüssel geht
nur über WLAN oder Bluetooth ans Zweitgerät, das A auch als Geräteschlüssel übernimmt (ältere
Gegenüber und die Brücke merken nichts); das bisherige bleibt mit frischem Schlüssel Zweitgerät, ein
Abbruch klärt sich beim nächsten Verbinden oder an der neuen Liste.

**Hauptgerät kaputt oder verloren:** Ein Zweitgerät übernimmt mit dem Kontoschlüssel aus einem
Backup des Hauptgeräts (neue Liste mit einer Version über alles Bekannte hinaus); bei Diebstahl ist
ein neues Konto sicherer.

Ein ersetztes Hauptgerät – auch nach dem Wiederherstellen seines Backups auf einem anderen Handy –
erkennt die neuere Liste (eigene Geräte und Kontakte geben sie ihm, auch im selben WLAN: Eine zweite
Verbindung desselben Schlüssels, die eine andere Liste nennt, bleibt vor dem Trennen kurz für den
Listenvergleich offen), verbindet sich nicht mehr und bietet „Daten löschen“ an.

## Konto auf ein neues Handy umziehen

Einstellungen → Konto → Konto übertragen → **„Auf neues Handy umziehen“** (nur am Hauptgerät), auf dem neuen
Handy bei der Einrichtung **„Vom alten Handy übertragen“**. Das ganze Konto (wie ein Backup, Videos und Medien
abwählbar) geht direkt hinüber – ohne Datei und Passwort, verschlüsselt für den Geräteschlüssel des neuen Handys –,
danach setzt sich das alte zurück wie nach einer Neuinstallation (`devices/MoveProtocol.kt`, `MoveManager.kt`).

- **Verbinden:** Das neue Handy zeigt einen QR-Code (Geräteschlüssel, Geheimnis, WLAN-Adressen; auf Wunsch auch
  Name und Passwort eines **eigenen Hotspots**, LocalOnlyHotspot). Das alte scannt ihn – oder sucht per **„Mit Zahl
  verbinden“** neue Handys in der Nähe (WLAN, Bluetooth) und man tippt die **sechsstellige Zahl** ab, die das neue
  zeigt (Commitment-Verfahren wie bei Bluetooth: die Zahl hängt an beiden Schlüsseln und Zufallszahlen beider
  Seiten, das alte legt sich vorher fest; drei Versuche). Ist das neue Handy nicht im selben WLAN erreichbar, tritt
  das alte nach ein paar Sekunden dem Hotspot bei (Android fragt einmal nach). Die Daten gehen nie über den Mesh-Node.
  Gewählt werden nur Adressen im lokalen Netz; ein Code aus einem Link (`meshup://move?…`) startet nie von selbst, sondern
  fragt erst nach – ein Link aus einer Nachricht soll kein Konto wegschicken können.
- **Bestätigen:** Am alten Auswahl und Größe, Fingerabdruck bzw. PIN (wenn das Handy gesichert ist); am neuen
  „Konto … übernehmen?“. Ab der Bestätigung nimmt das alte Handy **keine Nachrichten mehr an** (keine Quittung,
  kein Abgleich, kein Abholen aus dem Postfach am Node) – sie bleiben bei den Absendern, im Postfach am Mesh-Node bzw. in der
  Warteschlange des Gateways und kommen auf dem neuen Handy an. Das hat denselben Geräteschlüssel (Kontoschlüssel): Der Node
  zieht beim ersten Einrichten den Inhalt des alten Postfachs in das neue um, das Gateway stellt nach Schlüssel zu – an Node
  und Bridge ist nichts anzupassen. Nach dem Festhalten geht das alte Handy sofort offline, damit sich beide am Node nicht
  gegenseitig verdrängen.
- **Festhalten:** Das neue packt das Konto aus und meldet sich bereit; erst dann merkt sich das alte das Zurücksetzen
  vor und bestätigt. Reißt die Verbindung vorher ab, setzt die Übertragung beim Neuverbinden fort (ohne neue
  Rückfrage); Zeitüberschreitung und Abriss gehen dabei nie als Abbruch hinüber. Ist alles übertragen, lässt sich am alten
  Handy nicht mehr abbrechen. Reißt sie genau zwischen „bereit“ und Bestätigung ab, startet das neue trotzdem mit dem Konto, und
  das alte fragt „Umzug fertig?“ – ein falsches „Nein“ fängt die Geräteliste ab (ersetztes Hauptgerät, siehe oben).

## Backups

Backups je Gerät mit eigener Kennung im Dateinamen, auf Zweitgeräten ohne Kontoschlüssel; nach dem
Koppeln ein Backup des Hauptgeräts. Der Feed ist ganz dabei ([feeds.md](feeds.md#backup)).

## Anrufe auf mehreren Geräten

Es klingelt auf allen Handys und Tablets eines Kontos, schlafende werden je Gerät geweckt; wer
zuerst annimmt, telefoniert, die anderen verstummen („Auf anderem Gerät angenommen“). Ablehnen auf
einem Gerät beendet den Anruf überall, und telefoniert ein Gerät, ist das ganze Konto besetzt. Im
Gruppenanruf (auch Video) tritt je Konto ein Gerät bei. Angerufene sehen immer das Konto, nie ein
einzelnes Gerät; die Anrufliste stimmt auf allen Geräten (mit Dauer, zum Zurückrufen). Ältere
App-Versionen kennen Zweitgeräte nicht – sie erreichen das Konto wie bisher über das Hauptgerät, und
von einem Zweitgerät aus sagt die App, dass man sie vom Hauptgerät anruft.

**Technisch:** Signale, Ton und Bild gehen an Geräte, Teilnehmer sind Konten (Geräteliste). Wer
anruft, schickt das OFFER an das Konto selbst (D0 = A, auch ältere Versionen) und an jedes verbundene Gerät mit der
Fähigkeit `FEATURE_DEVICE_CALLS` im Hello, weckt die übrigen je Gerät und klingelt dort nach; das
erste ACCEPT gewinnt, die anderen bekommen END mit Grund „anderswo angenommen“ (abgelehnt bzw.
besetzt entsprechend – ein Gerät besetzt heißt: Konto besetzt). Die eigenen Geräte melden einander
ihren Stand (CALL_SIGNAL `DEVICE_STATE`: telefoniert, frei, abgelehnt).

Im Gruppenanruf lädt man alle passenden Geräte eines Mitglieds ein, je Konto tritt eins bei
(zugleich zwei: das mit dem größeren Schlüssel geht); Teilnehmerlisten nennen weiter Konten,
Zweitgeräte anderer Konten nur, wenn alle Mitglieder es verstehen. Wer den Anruf geführt hat,
gleicht ihn danach über `own-call` ab.
