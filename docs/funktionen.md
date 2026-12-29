# Funktionen

Was MeshUp kann, Bereich für Bereich – die Kurzfassung steht in der [README](../README.md). Wie es
technisch funktioniert, beschreibt [So funktioniert es](so-funktioniert-es.md); wie MeshUp im
Hintergrund erreichbar bleibt, steht unter [Push und Hintergrund](push-und-hintergrund.md), ein Konto
auf mehreren Geräten unter [Mehrere Geräte](mehrgeraete.md) – auch wie ein Handy dazukommt, auf dem MeshUp schon mit
eigenem Konto läuft (Einstellungen → Konto → „Mit anderem Konto verknüpfen“).

Serverloser Peer-to-Peer-Messenger für Android im Stil von WhatsApp (Akzentfarbe: 3DNS-Blau).
Kein Server, kein Konto, keine Telefonnummer nötig: Geräte finden sich über WLAN und Bluetooth LE,
Nachrichten reisen Ende-zu-Ende-verschlüsselt direkt oder über andere MeshUp-Geräte
(Mesh, Store-and-forward) zum Empfänger. Wer möchte, verknüpft seine Telefonnummer oder
E-Mail-Adresse, damit Freunde ihn aus ihrem Adressbuch finden – beim Mesh-Node landen davon nur
Prüfsummen.

**Hoch- und Querformat wie bei WhatsApp:** Die App dreht überall mit; nur der Anruf- und der
Notruf-Bildschirm bleiben hochkant. Chatliste und Chat bleiben quer einspaltig (Blasen mit sinnvoller
Höchstbreite, Muster-Hintergrund randlos), Kontakt- und Gruppenprofil sind quer zweigeteilt (links groß
das Bild, rechts Name, Aktionen und Einträge), Status und Bildbetrachter zeigen das Medium in voller
Höhe, ein quer gehaltenes Video läuft im Vollbild. Leisten halten Abstand zur seitlichen
3-Tasten-Navigation und zur Kamera-Aussparung; die Tastatur öffnet quer ohne bildschirmfüllendes
Eingabefeld, und Text, Scrollstand, offene Dialoge sowie laufende Aufnahmen überstehen das Drehen.
Zeichnen und Text setzen im Status-Editor geht nur hochkant (der Status ist hochkant).

**Inhalt**

- [Chats](#chats): [Chatliste](#chatliste) · [Nachrichten](#nachrichten) · [Fotos, Videos und Musik](#fotos-videos-und-musik) ·
  [Sticker](#sticker) · [Threads](#threads) · [Sprachnachrichten und Wiedergabe](#sprachnachrichten-und-wiedergabe) ·
  [Benachrichtigungen](#benachrichtigungen)
- [Teilen, Shortcuts und Widgets](#teilen-shortcuts-und-widgets)
- [Status (Stories)](#status-stories)
- [Große Dateien und Videos (P2P)](#große-dateien-und-videos-p2p)
- [Standort](#standort)
- [Anrufe](#anrufe)
- [Funkgerät (Push-to-Talk)](#funkgerät-push-to-talk)
- [Notruf (SOS)](#notruf-sos)
- [Kontakte](#kontakte)
- [Gruppen](#gruppen)
- [Communitys](#communitys)
- [Broadcast-Listen](#broadcast-listen)
- [Datenschutz](#datenschutz)
- [Backup und Wiederherstellen](#backup-und-wiederherstellen)
- [Speicher verwalten](#speicher-verwalten)
- [Am Computer (MeshUp Desktop)](#am-computer-meshup-desktop)
- [Netz](#netz)
- [Musik und KI-Assistent](#musik-und-ki-assistent)
- [Sprache](#sprache)
- [Updates](#updates)

## Chats

### Chatliste

- **Aufbau wie bei WhatsApp, im Stil von M3 Expressive:** große Titelleiste, die beim Scrollen einklappt; Filter-Chips mit
  Haken und Zahlen – „Alle“ vorn, dann „Ungelesen“, „Favoriten“, „Gruppen“, je Netz mit Chats ein Chip (WhatsApp, Signal …)
  und die eigenen Listen in frei wählbarer Reihenfolge (siehe unten; Netze zunächst hinter den Listen), am Ende „+“ für eine
  neue Liste. Der schwebende Knopf
  unten öffnet ein Menü (Neuer Chat, Neue Gruppe, Broadcast, Kontakt). Netz-Chats tragen das Symbol ihres Netzes am
  Profilbild
- **Wischen** auf einem Chat: nach rechts gelesen bzw. ungelesen, nach links archivieren bzw. aus dem Archiv holen (mit
  „Rückgängig“). Langes Drücken wählt aus; die Auswahl hat unten eine schwebende Leiste (Anheften, Stumm, Archivieren,
  Gelesen, Löschen, ⋮)
- **Archivieren** wie bei WhatsApp (seit DB 47): Archivierte Chats stehen unter „Archiviert“ oben in der Liste (eigene
  Ansicht), bleiben archiviert, auch wenn neue Nachrichten kommen, und zählen nicht am Reiter „Chats“; die Suche findet sie.
  Archiviert ist ein Chat auf allen eigenen Geräten ([Mehrgeräte](mehrgeraete.md#zustand-abgleichen-phase-4)) und am Computer
  ab Funktionsstufe 44. Das Archiv eines Netzes („In WhatsApp archivieren“ in der Netz-Info) ist davon unabhängig
- **Vorschau eines Chats:** langes Drücken aufs Profilbild zeigt die letzten Nachrichten als kleine Blasen, ohne den Chat zu
  öffnen – nichts gilt als gelesen („Nur Vorschau – gilt nicht als gelesen“), darunter „Chat öffnen“. Am Computer beim
  Verweilen mit der Maus auf Profilbild, Name oder letzter Nachricht
- **Eigene Listen** wie „Neue Liste“ bei WhatsApp, nur in MeshUp: über der Chatliste nach „Gruppen“ ein Chip je Liste
  (Emoji davor, dezent in der Listenfarbe), dann die Netze und am Ende „+“. „+“ öffnet „Neue Liste erstellen“ –
  Listenname mit Emoji und Farbe (zehn feste Farben), eigene Vorschläge (Familie, Freunde, Arbeit, Wichtig, Später lesen,
  Verein, Nachbarn, Schule – Antippen übernimmt Name und Farbe) und „Enthalten“: Einzelchats, Gruppen, Broadcast-Listen
  und Netz-Chats (etwa WhatsApp). Ein Chat kann in mehreren Listen sein; langes Drücken auf eine Liste: bearbeiten,
  „Listen ordnen“ bzw. löschen, in der Auswahl der Chatliste und im Archiv „Zu Liste hinzufügen“. Die gewählte Liste bleibt
  gewählt wie die übrigen Filter (gelöscht: wieder „Alle“), gelöschte Chats fallen aus allen Listen. Listen gelten auf allen
  eigenen Handys ([Mehrgeräte](mehrgeraete.md#eigene-listen-der-chatliste)) und am Computer (Funktionsstufe 45, ordnen ab
  53), nie in einem Netz (DB 48)
- **Alle Filter-Chips ordnen** wie bei WhatsApp: „Alle“ bleibt vorn, „+“ hinten; „Ungelesen“, „Favoriten“, „Gruppen“, die
  Netz-Chips (WhatsApp, Signal, Telegram, Matrix …) und die eigenen Listen stehen dazwischen in einer gemeinsamen, frei
  wählbaren Reihenfolge (etwa die eigene Liste vor „Ungelesen“ oder WhatsApp ganz vorn). Ein Netz, das noch nie verschoben
  wurde, steht wie bisher hinter den Listen; einen Netz-Chip gibt es weiterhin nur, solange es Chats in dem Netz gibt.
  Langes Drücken auf jeden Chip außer „Alle“ – auch mit nur einer eigenen Liste – bietet „Listen ordnen“ (bei „Ungelesen“,
  „Favoriten“, „Gruppen“ und den Netzen dazu „Ausblenden“, bei Listen bearbeiten und löschen), ebenso das ⋮-Menü der
  Chatliste. Die Seite „Listen ordnen“ zeigt alle diese Chips mit Ziehgriff (TalkBack: „Nach oben“/„Nach unten“), die
  eingebauten mit Symbol, die Netze mit neutralem Netz-Symbol (keine fremden Logos), Namen und Zahl ihrer Chats, beide mit
  einem Auge zum Aus- und Einblenden, die Listen mit Emoji bzw. Farbe und Zahl der Chats. Ausgeblendete erscheinen nicht
  über der Chatliste; war einer gewählt, gilt „Alle“ (gemerkt bleibt er). **Ein ausgeblendetes Netz verliert nur seinen
  Chip** – seine Chats bleiben unter „Alle“ (Unterzeile „Ausgeblendet – Chats unter „Alle““, nach dem Ausblenden ein
  Hinweis mit „Rückgängig“). Reihenfolge und Ausgeblendetes gelten auf allen eigenen Handys
  ([Mehrgeräte](mehrgeraete.md#eigene-listen-der-chatliste)) und am Computer (Funktionsstufe 54, Netz-Chips ab 55)
- Communitys stehen nicht in der Chatliste, sondern im eigenen Reiter (siehe [Communitys](#communitys)); ihre Gruppen und
  Ankündigungen schon

### Nachrichten

- Einzel- und Gruppenchats, Antworten (wischen), Löschen für mich/alle, Kopieren
- Häkchen wie gewohnt: 🕓 wartet · ✓ an ein Gerät übergeben · ✓✓ zugestellt · blaue ✓✓ gelesen –
  auch sofort, wenn die Nachricht in einen offenen Chat kommt und man dort unten in der Liste steht
  (wie bei WhatsApp; auch in Gruppen und Netz-Chats); liest man weiter oben, zählt der Pfeil nach
  unten die neuen, bis man wieder unten ist. Wer aus der Benachrichtigung antwortet, hat gelesen
- **Nachrichteninfo** wie bei WhatsApp: die Nachricht als Blase auf dem Chat-Hintergrund, darunter
  „Gelesen“ und „Zugestellt“ mit Zeitpunkt („vor 53 Minuten“), bei Sprachnachrichten „Abgespielt“,
  bei „Einmal ansehen“ „Geöffnet“; in Gruppen je Mitglied („Gelesen von“, „Zugestellt an“, „Noch
  nicht zugestellt“). „Abgespielt“ meldet der Empfänger nur mit Lesebestätigungen. Dazu der
  **Zustellweg** je Empfänger mit Symbol: „über WLAN“, „über Bluetooth“, „über Mesh-Node
  (Internet)“, „über feste Adresse“, „über andere Geräte weitergereicht (2 Stationen), zuletzt
  über Bluetooth“ oder „im Postfach des Mesh-Nodes abgelegt“ – wem das Handy den Umschlag direkt
  übergeben hat, weiß es selbst; kam er weitergereicht oder aus dem Postfach an, meldet der
  Empfänger Weg und Stationen verschlüsselt zurück (ältere Versionen nicht – dann gilt die eigene
  Angabe, ohne beides steht nichts da)
- Tipp-Anzeige, Ungelesen-Trenner, Datums-Chips, Entwürfe, Anheften, Stummschalten, Favoriten;
  beim Scrollen schwebt oben das Datum der obersten Nachricht (wie bei Element X, auch am Computer)
- **Textformatierung wie bei WhatsApp**, mit derselben Auszeichnung: `*fett*`, `_kursiv_`,
  `~durchgestrichen~`, ```` ```Monospace``` ```` (auch über Zeilen), `` `Code` ``, Zeilen mit „> “ als
  Zitat, „- “ bzw. „* “ als Aufzählung, „1. “ als nummerierte Liste. Markierungen gelten nur an
  Wortgrenzen (nicht in „2*3*4“ oder „snake_case_name“) und nicht über Zeilen (außer ```), lassen sich
  verschachteln und sind in der Blase, in Zitaten und Vorschauen ausgeblendet; Links bleiben
  anklickbar. Im Eingabefeld formatiert eine Live-Vorschau mit schwächeren Markierungen,
  Fett/Kursiv/Durchgestrichen/Monospace stehen im Menü der Textauswahl (am Computer Strg+B/I,
  Strg+Umschalt+X/M und eine kleine Leiste). Benachrichtigungen zeigen keine Markierungen, die Suche
  findet Text auch ohne sie, Kopieren nimmt den Klartext samt Markierungen. Die Zeichen stehen als
  Klartext in der Nachricht – ältere Versionen zeigen sie einfach (`util/TextFormat.kt`, am Computer
  `textformat.js`, gemeinsame Testfälle in `app/src/test/resources/text_format_cases.json`)
- **Emoticons werden zu Emojis** wie bei WhatsApp Web und Telegram: `:)` 🙂, `:D` 😀, `xD` 😆, `;)` 😉,
  `:(` 🙁, `:'(` 😢, `:P` 😛, `;P` 😜, `:O` 😮, `:*` 😘, `<3` ❤️, `</3` 💔, `:|` 😐, `:/` 😕, `B)`/`8)` 😎,
  `^^` 😊, `:S` 😖, `>:(` 😠, `o.O` 😳, `O:)` 😇, `3:)` 😈, `(y)` 👍, `(n)` 👎 (die meisten auch mit Nase
  `:-)`). Ersetzt wird ein Emoticon als ganzes Wort, sobald ein getipptes Leerzeichen bzw. ein
  Zeilenumbruch es abschließt, und beim Senden, was davon noch dasteht (etwa am Ende) – nicht in
  „Hallo:)“, „:Data“, „8:30“, Links oder Code (auch noch offenem), „8)“/„B)“ nicht in Listen oder offener
  Klammer. Die Rücktaste gleich danach holt das Emoticon zurück (dort bleibt es dann), Eingefügtes und
  der Text einer bearbeiteten Nachricht bleiben, wie sie sind. Im Eingabefeld (auch beim Bearbeiten), in
  Antworten auf einen Status, im Antwortfeld der Bildansicht, im Text-Status und in Bildunterschriften
  (Fotos/Videos im Sendedialog, geteilte Dateien, Foto-Status); abschaltbar unter Einstellungen → Chats bzw. im
  ⋮-Menü am Computer. In der App ersetzt
  das Feld (`TextFieldState`) im selben Schritt wie die Eingabe – auch schnell getippte oder gewischte
  Zeichen gehen nicht verloren –, und was getippt war, übersteht Drehen und hell/dunkel
  (`util/Emoticons.kt`, `ui/components/EmoticonTyping.kt`, am Computer `emoticons.js`, gemeinsame Tabelle
  und Testfälle in `app/src/test/resources/emoticon_cases.json`)
- **Enter zum Senden** (Einstellungen → Chats): Die Senden-Taste der Bildschirmtastatur schickt ab; mit einer
  Hardware-Tastatur (Bluetooth/USB, Chromebook, Tablet mit Tastatur) wie bei WhatsApp Enter, Umschalt+Enter macht
  einen Zeilenumbruch. Strg+Enter sendet immer, auch wenn Enter umbricht. Im Eingabefeld, beim Bearbeiten (Enter
  speichert, ebenso beim Bearbeiten einer geplanten Nachricht), in Antworten auf einen Status und im Antwortfeld der
  Bildansicht (dort sendet die Senden-Taste der
  Bildschirmtastatur wie bisher immer); leeres Feld: Enter tut nichts. In der Bildunterschrift des Sendedialogs
  (Fotos/Videos, geteilte Dateien) sendet Enter wie die Senden-Taste, auch ohne Bildunterschrift
  (`ui/chat/EnterKey.kt`). Im Text-Status bricht Enter immer um. Suchfelder: Enter bzw. die Lupe schließt die
  Tastatur; Gruppenname: Enter legt die Gruppe an bzw. speichert den neuen Namen, ebenso beim Umbenennen einer
  Broadcast-Liste, eines Kontakts oder eines Geräts. Beim Umbenennen und im Profil steht der Cursor am Ende des
  bisherigen Texts
- Nachrichten aus 1–3 Emojis erscheinen groß ohne Blase; in Gruppen Profilbilder neben den
  Nachrichten; Links auch ohne „https://" („3dns.eu")
- **Erwähnungen** in Gruppen wie bei WhatsApp: „@“ am Wortanfang öffnet direkt über dem Eingabefeld eine Karte mit
  „@alle“ (Erklärung darunter) und den Mitgliedern ohne einen selbst (Profilbild bzw. Initialen, Name, in Netz-Gruppen die
  Nummer), gefiltert nach dem Weitergetippten; gewählt steht „@Name “ im Text – der Name, unter dem das Mitglied in der
  Gruppe heißt (bei Pseudonymen nie etwas von der echten Identität). Die Erwähnung wandert beim Weitertippen mit, die
  Rücktaste in sie hinein löscht sie ganz, Tippen darin macht sie zu Text; Entwürfe, Bearbeiten und geplante Nachrichten
  behalten sie, Weiterleiten nicht. In der Blase hervorgehoben (die eigene und „@alle“ stärker) und mit dem eigenen Namen
  für die Person, antippbar → Kontakt-Info (bei MeshUp-Nutzern, die kein gespeicherter Kontakt sind, erst das Blatt mit
  „Kontaktanfrage senden“, siehe [Kontakte](#kontakte)); wer erwähnt ist, bekommt die Benachrichtigung auch in stummen
  Gruppen (mit „@“), die Chatliste zeigt ein „@“ vor der Zahl, solange die Erwähnung ungelesen ist – auf allen eigenen
  Geräten. Im
  Protokoll `Payload.Message.mentions` bzw. `Payload.Edit.mentions` (`util/Mentions.kt`); ältere Versionen zeigen den
  Text. Über eine Bridge bei WhatsApp und Matrix als echte Erwähnung (`mentions.v1`, siehe netze.md), am Computer ab
  Funktionsstufe 21. Ebenso in der Bildunterschrift des Sendedialogs (Fotos, Videos und Dateien, im Album je Teil):
  dieselbe Karte direkt über dem Feld, die Erwähnungen gehen wie bei Text in `Payload.Message.mentions` mit dem Foto bzw.
  dem Datei-Angebot, über eine Bridge an der Bildunterschrift; am Computer und im Browser ab Funktionsstufe 29 (ältere
  Handys senden dort nur den Text)
- **Reaktionen** (👍 ❤️ 😂 😮 😢 🙏 und mehr) per langem Druck – die Leiste schwebt wie bei WhatsApp
  direkt über der Nachricht bzw. dem Album –, mit Übersicht, wer wie reagiert hat
- **Eigene Emoji der Netze** (Steam-Emoticons, später Discord-/Matrix-Emoji; Bridge-Link 1.19): als kleines Bild in
  Zeilenhöhe im Text, groß, wenn die Nachricht nur aus Emoji besteht, und in den Reaktionen – statt „:name:“; auch am
  Computer (Stufe 41). Einzelheiten unter [Netze](netze.md#eigene-emoji-custom-emoji)
- **Umfragen** wie bei WhatsApp: „Abstimmung erstellen" mit 2–12 Optionen (per Ziehgriff
  umsortieren), eine oder mehrere wählbar; in der Blase Auswahlkreise, Profilbilder der Wählenden
  und dicke Balken (eigene Wahl in der Akzentfarbe); „Stimmen ansehen" öffnet die
  Abstimmungsdetails mit Stern bei den meisten Stimmen und Zeitpunkt („vor 5 Min."); Stimmen
  lassen sich ändern. Laufzeit „Endet“ (Nie, 1 Stunde, 1 Tag, 3 Tage, 1 Woche oder eigenes Datum) und
  „Umfrage beenden“ für die eigenen (Details oder Menü der Nachricht): Ab dem Ende stimmt kein Gerät
  mehr ab (jedes nach seiner Uhr, „Beendet“), zum Ende schickt das Gerät des Erstellers von selbst den
  Endstand – die anderen übernehmen ihn verbindlich („Endergebnis“), auch wenn unterwegs Stimmen
  fehlten; kommt er vor der Umfrage an, wartet er bis zu 14 Tage auf sie. Ältere Versionen zeigen die
  Umfrage wie bisher und verwerfen den Endstand still
- **Kontakte und Termine teilen** wie bei WhatsApp: „Kontakt“ im Anhänge-Blatt wählt einen oder
  mehrere Kontakte aus dem Adressbuch (gefragt wird erst beim Antippen; abgelehnt führt ein Knopf in
  die Einstellungen, ein einzelner Kontakt geht auch ohne Erlaubnis über die Kontakte-App), in der
  Vorschau lassen sich Nummern, E-Mail, Adresse, Foto … abwählen; „Termin“ zeigt die kommenden
  Termine des Kalenders mit Suche, wiederkehrende wahlweise mit Wiederholung. Im Chat eine
  Visitenkarte (Foto bzw. Initialen, Firma, erste Nummer, „+2 weitere“) bzw. ein Kalenderblatt mit
  der Zeit in der eigenen Zeitzone (Hinweis, wenn die des Termins abweicht); Details mit Anrufen,
  SMS, E-Mail, Karte, „Zu Kontakten hinzufügen“ und „Zum Kalender hinzufügen“ (ohne Berechtigung)
  sowie „Als .vcf/.ics speichern“; steht eine Nummer im Verzeichnis der Mesh-Nodes, auch „In MeshUp
  schreiben“. Empfangene .vcf-/.ics-Dateien werden ebenfalls zur Karte – mit Namen bzw. Titel in
  Chatliste, Benachrichtigung und Suche –, kleine selbst geschickte auch. Ältere Versionen bekommen
  den Kontakt bzw. Termin als lesbaren Text
- **Weiterleiten** von Texten, Fotos, Sprachnachrichten, Standorten, Kontakten, Terminen und großen Dateien an
  mehrere Chats („Weitergeleitet"); Dateien gehen als dasselbe P2P-Manifest weiter. Die Auswahl (auch beim Teilen)
  zeigt oben „Zuletzt kontaktiert“ – die Chats, in die man selbst zuletzt geschrieben bzw. angerufen hat –, darunter
  „Weitere Chats“; Kontakte ohne Chat (MeshUp und Netze) findet die Suche. Am Computer und im Browser genauso
  (Handy ab Stufe 38)
- **Suche** im Chat (mit Treffer-Navigation) und über alle Chats
- **Markierte Nachrichten** (Stern, nur auf dem eigenen Gerät): im Nachrichtenmenü markieren
  oder die Markierung entfernen, kleiner Stern an der Blase; Übersicht „Markierte Nachrichten"
  im Hauptmenü und je Chat in der Chat- bzw. Gruppeninfo – Antippen springt zur Nachricht
- **Angepinnte Nachrichten** für alle im Chat: im Nachrichtenmenü für 24 Stunden, 7 oder 30 Tage
  anpinnen (bis zu drei, eine vierte löst die älteste ab), Leiste oben im Chat – Antippen springt
  hin und zeigt danach die nächste, Lösen über ⋮ bzw. das Menü; Hinweis im Verlauf. In Gruppen
  dürfen Admins immer anpinnen, die anderen je nach Einstellung in der Gruppeninfo (Standard: alle).
  Ältere Versionen ignorieren angepinnte Nachrichten einfach
- **Einmal ansehen** für Fotos, Videos und Sprachnachrichten: Schalter mit der Eins im Sendedialog
  bzw. bei der eingerasteten Aufnahme. Der Empfänger sieht nur „Foto“, „Video“ oder
  „Sprachnachricht“ mit der Eins, öffnet es genau einmal (Bildschirmfotos gesperrt), danach ist das
  Medium bei ihm gelöscht; der Absender sieht „Geöffnet“ (wie bei WhatsApp nur mit
  Lesebestätigungen) und kann es selbst nicht mehr öffnen. Weiterleiten, Speichern, Kopieren,
  Markieren und Anpinnen gehen nicht, in Galerie, Chatliste und Benachrichtigung erscheint nur die
  Art. Ältere Versionen bekommen statt des Mediums nur den Hinweis, MeshUp zu aktualisieren. In Netz-Chats
  (WhatsApp, Signal, Telegram über die eigene Bridge) geht es ebenso, wo Bridge und Netz es können
  (Bridge-Link 1.24, `viewoncesend.v1`, [Vertrag](viewonce-send.md)) – sonst fehlt der Schalter. Vom Computer aus senden
  geht ab Funktionsstufe 48 (ein einzelnes Foto bzw. Video, siehe [Am Computer](#am-computer-meshup-desktop)); öffnen
  lässt sich eine Einmal-Ansicht nur am Handy
- **Einmal-Ansichten aus WhatsApp**: WhatsApp schickt sie nur ans Handy – MeshUp zeigt statt des englischen Hinweises eine Zeile
  im Stil der Einmal-Ansicht: „Einmalansicht – Nur am Handy in WhatsApp zu öffnen“ bzw. „Von einem anderen Gerät gesendet“
  (Bridge-Link 1.28, DB 54, am Computer ab Funktionsstufe 52)
- **Geplante Nachrichten:** langer Druck auf Senden → „Senden planen“, Tag und Uhrzeit im
  Material-3-Wähler; über dem Eingabefeld die geplanten des Chats (bearbeiten, löschen, sofort
  senden). Zum Zeitpunkt geht die Nachricht ganz normal raus – ist niemand erreichbar, wartet sie
  im Postausgang. Gesendet wird per AlarmManager, auch nach einem Neustart des Geräts: pünktlich mit
  „Wecker und Erinnerungen“ (SCHEDULE_EXACT_ALARM, die App fragt danach), sonst mit einem
  10-Minuten-Fenster; bei geöffneter App höchstens 30 Sekunden später
- **Fotos, Videos und Dateien planen:** ebenso im Sendedialog für Fotos und Videos (auch mehrere als
  Album, je mit Bildunterschrift, Qualität, zugeschnittene Videos, „Einmal ansehen“), für geteilte
  Dateien und für Musik („Audio“) – langer Druck auf Senden. Die Dateien kommen bis zum Senden als
  Kopie in den App-Speicher (die Quelle darf inzwischen weg sein; Backups mit Medien nehmen sie
  mit); komprimiert, umgewandelt und zugeschnitten wird erst zum Zeitpunkt, genau wie beim
  sofortigen Senden – auch in Netz-Chats über die Bridge, Videos unter der Benachrichtigung
  „wird vorbereitet“. In der Liste mit Vorschaubild bzw. Symbol; bearbeiten lassen sich Zeitpunkt
  und Bildunterschriften. Nach dem Senden oder Löschen sind die Kopien weg, verwaiste räumt die
  App beim Start auf. Sprachnachrichten nicht: Die eingerastete Aufnahme kennt keine Vorschau, aus
  der man sie in Ruhe planen könnte. Geplantes liegt nur auf diesem Gerät
- **Linkvorschau:** der Absender lädt Titel, Beschreibung und Bild der Seite und schickt
  sie mit — Empfänger rufen die Seite nie selbst ab
- **Selbstlöschende Nachrichten** (24 Stunden, 7 oder 90 Tage) je Chat, Standard für neue Chats
- **Chat exportieren** wie bei WhatsApp (⋮ im Chat, Kontakt-, Gruppen- und Netz-Info): „Ohne Medien“
  ergibt eine Textdatei „MeshUp-Chat mit Anna.txt“, „Medien einbeziehen“ ein ZIP mit dem Text und
  den Fotos, Videos, Sprachnachrichten, Dateien, Kontakten (.vcf) und Terminen (.ics). Jede
  Nachricht als „[11.10.26, 14:03:22] Anna: Text“ – Datum, Uhrzeit (12/24 Stunden) und Zeitzone
  wie auf dem Gerät eingestellt, weitere Zeilen darunter, Hinweise ohne Namen, Medien als
  „<Medien ausgeschlossen>“ bzw. „<angehängt: IMG-20261011-MU0001.jpg>“ (Dateien behalten ihren
  Namen), Umfragen wie bei WhatsApp („UMFRAGE:“, „OPTION: Pizza (2 Stimmen)“), Standorte als
  OpenStreetMap-Link, Kontakte und Termine lesbar, Gelöschtes und Bearbeitetes markiert. Vorab
  steht die ungefähre Größe da; sehr große Exporte (über 1 GB) fragt die App nach, bei zu wenig
  freiem Speicher fängt sie gar nicht erst an. Der Export läuft im Hintergrund unter derselben
  Benachrichtigung wie das Vorbereiten von Videos („Chat wird exportiert … 45 %“, Abbrechen),
  schreibt Seite für Seite bzw. Block für Block (nie alles im Speicher) und endet mit „Teilen“
  (Teilen-Blatt von Android) oder „Speichern unter …“; der Dialog lässt sich zwischendurch
  schließen. Fertige Exporte liegen nur im Cache und werden nach spätestens einem Tag gelöscht.
  „Einmal ansehen“ geht nie mit (weder Medium noch Bildunterschrift); in anonym beigetretenen
  Gruppen steht man unter dem Pseudonym und die anderen unter ihrem Namen in der Gruppe – nichts
  vom eigenen Profil, keine eigenen Spitznamen. Medien, die nicht (ganz) auf dem Gerät liegen,
  stehen als „<nicht auf diesem Gerät>“ im Text
- **Hintergrund je Chat** wie „Chat-Design“ bei WhatsApp: in der Chat- bzw. Gruppeninfo unter
  „Hintergrund“ ein eigenes Bild (mit dem Zuschneide-Editor), eine Farbe, Muster an/aus und Abdunkeln
  im dunklen Design – mit Vorschau; „Standard verwenden“ nimmt wieder den aus Einstellungen →
  Darstellung. Gilt wie dieser nur auf diesem Gerät und für helles und dunkles Design zugleich. Die
  Bilder liegen im App-Speicher (`wallpaper/chats`), gehen mit „Standard verwenden“ bzw. dem Chat
  und kommen in jedes Backup; beim Koppeln eines weiteren Handys bleiben sie hier

### Fotos, Videos und Musik

- Fotos (Niedrig/Mittel/Hoch) mit Bildunterschrift, Vollbild mit Zoom, **EXIF-Details**
  (Kamera, Belichtung, Aufnahmezeit, ggf. Aufnahmeort); komprimierte Fotos tragen nur
  unbedenkliche Kameradaten, nie Standort oder Seriennummern
- **Alben:** bis zu 30 Fotos und Videos auf einmal auswählen, im Sendedialog durchblättern,
  entfernen oder ergänzen, je Teil eine eigene Bildunterschrift; im Chat als Raster wie bei
  WhatsApp (ab vier Teilen 2×2 mit „+N"), langes Drücken wählt das ganze Album
- **Frontblitz in der Kamera** wie bei Snapchat: mit der Frontkamera schaltet der Blitz-Knopf oben rechts
  das Licht vom Bildschirm – weißer Rahmen um den Sucher (bei der Videonotiz alles weiß um den Kreis),
  weich nach innen auslaufend, bei voller Helligkeit; beim Foto wird der Bildschirm zum Auslösen kurz
  ganz weiß und die Belichtung darauf eingestellt (`ui/camera/CameraScreen.kt`). Bei Video und
  Videonotiz bleibt das Licht während der Aufnahme an
- **Fotos vor dem Senden zuschneiden und drehen:** im Sendedialog (Galerie, Kamera, Teilen) oben
  „Zuschneiden und drehen“ – Rahmen an Ecken und Kanten ziehen oder verschieben, um 90° drehen, frei
  oder mit festem Seitenverhältnis (Original, Quadrat, 4:3, 3:4, 16:9, 9:16); erneut geöffnet geht es
  vom Original aus weiter, „Zurücksetzen“ holt es zurück. Gerechnet wird in voller Größe (bis 4096 px),
  auch „Original“ geht dann als bearbeitetes Foto
- **Videos vor dem Senden ansehen:** im Sendedialog (Galerie, Kamera, Teilen) spielt Play das Video mit
  Ton ab, Tippen aufs Bild hält an, die Zeitleiste über der Qualitätswahl spult (auch angehalten mit
  Bild an der Stelle); nur die gezeigte Seite hat einen Player, Wischen, Schließen, Senden oder die
  App im Hintergrund halten an
- **Videos zuschneiden** (Anfang und Ende): im Sendedialog oben die Schere „Video zuschneiden“ – darin
  das Video, das die Auswahl in Schleife spielt, darunter ein Filmstreifen mit zwei Griffen und dem
  Abspielkopf; dazwischen ziehen verschiebt die Auswahl, Tippen springt hin, oben „0:12 – 1:42 · 1:30“.
  Die Vorschau im Sendedialog spielt danach nur den Ausschnitt, die Größen je Stufe rechnen mit ihm
  (Schere an der Miniatur). Geschnitten wird beim Senden: in einer umwandelnden Stufe beim Umwandeln,
  in „Original“ ohne Qualitätsverlust – nur das Ende weg wird umgepackt, ab einem Anfang nur das Stück
  bis zum nächsten Schlüsselbild neu berechnet. Scheitert das Schneiden, geht nicht das ganze Video
  raus, es bleibt „nicht gesendet“. Mit Bedienungshilfen sind die Griffe Regler mit Zeitangabe
- **Lightbox:** alle Fotos und Videos eines Chats seitlich durchwischen; Videos spielen nur,
  solange ihre Seite zu sehen ist
- **Medien speichern** in Galerie (Pictures/Movies/MeshUp), Recordings, Music oder Download
- **Musik und andere Audiodateien** (MP3, WAV auch 24 Bit/48 kHz, M4A/AAC, Ogg Opus/Vorbis, FLAC)
  direkt im Chat abspielen: Blase mit Cover, Titel und Interpret aus den Tags (sonst Dateiname),
  Spulen, Zeit, 1×/1,5×/2×, Typ und Größe; „Speichern“ legt sie unter Music/MeshUp ab, dazu
  „Öffnen mit …“. Noch nicht geladene spielen schon während des Ladens; Dauer und Cover gehen beim
  Senden mit. Immer nur eine Tonquelle: Musik, Sprachnachrichten und Videos halten sich gegenseitig
  an; Audiofokus, Abziehen der Kopfhörer und Anrufe halten die Musik an. Chatliste, Benachrichtigung,
  Zitat und Antwort zeigen „🎵 Titel – Interpret“ (bis die Datei da ist bzw. ohne Tags den Dateinamen)
- **„Medien, Links und Doks"** je Chat

### Sticker

- **Im Chat wie bei WhatsApp:** ohne Blase, etwa 160 dp groß und durchsichtig auf dem Chat-Hintergrund, Zeit und Häkchen
  als kleine Pille darunter; Antwort bzw. „Weitergeleitet“ stehen klein darüber. Statische und animierte WebP (animierte
  laufen in Schleife), aus Netzen auch PNG/APNG/GIF und **Lottie** (Telegram, WhatsApp – gerendert mit lottie-android;
  bis zum Laden das Standbild). Chatliste, Benachrichtigung, Zitat und Angepinntes zeigen „😀 Sticker“. Sticker gehören
  nicht in „Medien, Links und Doks“ und nicht in die Lightbox.
- **Antippen** öffnet ein Blatt mit dem Sticker groß, Emoji, Paket und Ersteller sowie „Zu Favoriten“ bzw. „Aus Favoriten
  entfernen“ und „Zu Sticker-Paket hinzufügen“. **Langer Druck:** Reaktion, Antworten, Weiterleiten, Löschen, im ⋮-Menü
  „Zu Favoriten“ und „Zu Sticker-Paket hinzufügen“ (kein Speichern als Foto, kein Bearbeiten).
- **Sticker-Reiter** im Emoji-Fach (oben „Emoji | Sticker“): „Erstellen“ (Galerie oder Kamera), Emojis der eigenen Sticker als
  Filter, „Zuletzt benutzt“, Favoriten und eigene Pakete; Antippen sendet (auch als Antwort). Langer Druck auf einen Sticker:
  senden, zu/aus Favoriten, in ein Paket, aus dem Paket entfernen, darin nach vorn/hinten, aus „Zuletzt“ entfernen. Pakete
  anlegen („Neues Paket“), über ihr ⋮-Menü teilen, umbenennen, verschieben und löschen (bis 120 Sticker je Paket). Derselbe
  Reiter steht im Status-Editor – dort legt Antippen den Sticker aufs Bild (siehe [Status](#status-stories)).
- **Sticker-Pakete teilen** wie bei WhatsApp: im Sticker-Reiter eines Chats ⋮ am Paket → „Paket teilen“ schickt das ganze
  Paket als Karte in diesen Chat (Einzelchat, Gruppe, Broadcast-Liste; weiterleiten wie jede Nachricht). Die Karte zeigt die
  ersten vier Sticker, „Sticker-Paket“, Name, Zahl und Ersteller, darunter **„Hinzufügen“** – das legt das Paket bei den eigenen
  Stickern an (alle Sticker, auch auf den anderen eigenen Handys) und zeigt danach „Hinzugefügt“. Dasselbe Paket zweimal
  hinzugefügt bleibt eins (die Paket-ID hier ist aus Absender und seiner Paket-ID abgeleitet – ein Absender trifft nie ein
  eigenes Paket). Jeder Sticker wird beim Hinzufügen geprüft (Typ, Größe, SHA-256 nachgerechnet), unbrauchbare fallen weg.
  **Netz-Chats** (WhatsApp & Co.) bieten das nicht an – die Netze kennen keine geteilten Pakete; Weiterleiten dorthin
  überspringt die Paketkarte.
  - **Übertragung:** `Payload.Message.stickerPack` (`StickerPackShare`) mit der Paketdatei (`StickerPackFile`, CBOR: ID, Name,
    Ersteller, Sticker als `StickerData` – WebP/PNG wie sie sind, Lottie gepackt mit Standbild). Passt sie in den Umschlag
    (etwa ein Dutzend eigene Sticker), geht sie darin – auch übers Postfach des Mesh-Nodes; größere Pakete (bis 24 MB) gehen
    als P2P-Datei wie Videos (`application/x-meshup-stickers`), die Nachricht trägt dann nur die Vorschau (die ersten vier
    Sticker verkleinert). Pakete bis 5 MB laden von selbst, größere beim Tippen auf „Hinzufügen“ (danach fügt die Karte sie
    von selbst hinzu). In anonymen Gruppen nur im Umschlag.
  - **Ältere Versionen** überlesen das Feld und zeigen den Text „Sticker-Paket „Name“ mit 12 Stickern – zum Hinzufügen MeshUp
    aktualisieren“. In der App ist es Art `STICKER_PACK` (Chatliste, Benachrichtigung, Zitat und Suche: „Sticker-Paket
    „Name““, die Paketdatei liegt in `media/`); Lückenfüller und Koppeln nehmen sie mit.
- **Sticker erstellen – Motiv ausschneiden:** im Sticker-Reiter „Erstellen“, auf einem Foto im Chat (Auswahl → ⋮ „Motiv
  ausschneiden“), im Bildbetrachter (⋮) und im Sendedialog für ein Foto („Als Sticker“). Der Editor zeigt das Motiv auf
  Schachbrett:
  - **„Freistellen“** stellt das Motiv automatisch frei – auf dem Gerät, ohne Google-Dienste (siehe unten). Mehrere Motive:
    **„Motiv wählen“** und antippen; mit MagicTouch schneidet ein Tipp genau das Motiv unter dem Finger aus, weitere Tipps
    nehmen Motive dazu.
  - **„Zuschneiden“** frei (Ecken aufziehen) oder quadratisch, drehen.
  - **Radierer** und **Wiederherstellen** mit Pinselgröße zum Nacharbeiten, **Rückgängig** (bis 12 Schritte).
  - **„Weiter“:** fertiger Sticker in der Vorschau, **weißer Rand** (Sticker-Look) ein/aus, Emoji zuordnen (für die Suche),
    Ziel Favoriten oder ein Paket (auch neu), dann **Senden** (aus einem Chat) bzw. **Speichern**; dazu **Kopieren** (PNG mit
    Transparenz in die Zwischenablage), **Teilen** und **In Galerie** (PNG).
  - Ausgabe immer WebP 512×512 mit Transparenz, das Motiv mit kleinem Rand eingepasst, höchstens 100 KiB (Qualität passt sich
    an; einfarbige Motive verlustfrei).
- **Freistellen auf dem Gerät:** LiteRT (TensorFlow Lite 1.4.2, Apache-2.0, eigenständig – nicht die Play-Services-Variante)
  mit zwei quelloffenen Modellen:
  - **U²-Netp** (Apache-2.0, nach TFLite konvertiert, fp16, 2,3 MB) ist eingebaut und schätzt das Motiv – gut bei klaren
    Motiven, schwächer bei Haaren und unruhigen Hintergründen.
  - **MediaPipe MagicTouch** (Apache-2.0, 6,2 MB) zeichnet die Kanten genau nach (Haare, Fell) und macht „Motiv antippen“
    möglich. Es wird beim ersten Gebrauch im Editor geladen („Modell laden“, mit Fortschritt und Abbrechen) von
    `https://meshup.3xd.eu/models/magic_touch_512.tflite`, geprüft gegen eine fest eingebaute SHA-256 und unter
    `filesDir/models` abgelegt (nicht im Backup). Ohne es (offline) bleibt U²-Netp allein.
  - Automatisch rechnen beide zusammen: U²-Netp findet die Motive (bis zu drei Flächen), MagicTouch schneidet je Fläche an
    bis zu drei Punkten im Inneren aus, es zählt die Maske, die die Fläche am besten trifft (`cutout/CutoutPipeline.kt`).
    Verglichen wurden U²-Netp, U²-Net, IS-Net, BiRefNet-lite, silueta und MagicTouch an zwölf Fotos (Personen, Tiere,
    Gegenstände, Logo, Essen): BiRefNet ist am besten, aber 224 MB groß und auf dem Handy viel zu langsam; die Kombination
    kommt ihm bei zehn der zwölf Fotos nahe. NC-lizenzierte Modelle (etwa BRIA RMBG) kommen nicht in Frage.
  - Gerechnet wird im Hintergrund (Handy: wenige hundert Millisekunden), große Fotos werden geglättet verkleinert, die Maske
    hochskaliert und an den Kanten weich gehalten. Die Laufzeit liegt nur für ARM (arm64-v8a, armeabi-v7a) in der APK
    (~7 MB), x86_64 nur in den Testbauten; ohne sie gehen Radierer und Zuschneiden trotzdem. Lizenzhinweise:
    `app/src/main/assets/cutout/NOTICE.txt`.
- **Protokoll:** `Payload.Message.sticker` (`StickerInfo`: SHA-256 als ID, Emoji, animiert, Lottie, Paket-ID, -Name,
  Ersteller, Beschreibung). Das Medium reist wie ein Foto im Umschlag (`image`), zu große (animiert bis 500 KiB, Lottie) als
  Datei-Angebot – kleine laden von selbst, sobald sie zu sehen sind. Ältere Versionen zeigen ein Foto bzw. eine Datei.
  Weiterleiten, Abgleich der eigenen Geräte und Lückenfüller nehmen das Feld mit; in Netz-Chats geht ein Sticker als Sticker
  (Bridge-Link `sticker.v1`, siehe [Netze](netze.md#sticker)), Lottie dort als Standbild.
- **Gespeichert** auf dem Gerät (Tabellen `stickers`, `sticker_packs`, `sticker_pack_items`; Dateien in `filesDir/stickers`,
  benannt nach der ID); die 30 zuletzt gesendeten bleiben, was weder Favorit noch in einem Paket ist, räumt die App weg.
  **Backups** nehmen Sticker und Pakete immer mit, beim **Koppeln** eines weiteren Geräts kommen sie mit; danach gleichen sich
  Pakete (anlegen, umbenennen, löschen, Sticker hinein, heraus und verschieben, Reihenfolge) und Favoriten zwischen den eigenen
  Handys ab, samt der Sticker selbst – „Zuletzt benutzt“ bleibt je Gerät (siehe
  [Mehrere Geräte](mehrgeraete.md#sticker-pakete-und-favoriten)).
- **Am Computer und im Browser** (Handy ab Funktionsstufe 35): Sticker stehen im Chat ohne Blase und durchsichtig, animierte
  und Lottie-Sticker (lottie-web) laufen von selbst; ein Klick zeigt den Sticker groß mit „Zu Favoriten“, im Menü gibt es „Zu
  Sticker-Paket hinzufügen“. Der Reiter „Sticker“ der Emoji-Auswahl hat „Zuletzt benutzt“, Favoriten und Pakete vom Handy und
  eine Suche nach Emoji oder Wort; ein Klick sendet, auch als Antwort. **Sticker erstellen** geht auch dort: Bild wählen,
  hineinziehen, einfügen oder „Motiv ausschneiden“ im Menü eines Fotos; „Freistellen“ arbeitet wie in der App (U²-Netp und
  MagicTouch als ONNX mit onnxruntime-web, gerechnet im Fenster bzw. Browser selbst – kein Bild geht an einen Server), ein
  Klick aufs Motiv schneidet genau dieses aus; dazu Zuschneiden, Radierer und weißer Rand, dann Emoji und Ziel und Speichern
  oder Senden – das Handy speichert den Sticker als WebP 512 × 512. Im Browser kommen Rechenteil und Modelle (gut 11 MB) erst
  beim ersten Freistellen, der Start der Web-App wächst um gut 1 KB (komprimiert). Ältere Handys bzw. Computer: kein
  Sticker-Reiter, Sticker erscheinen als Foto bzw. Datei. **Geteilte Sticker-Pakete** zeigt der Computer (Handy ab
  Funktionsstufe 39) als Karte wie in der App – die ersten Sticker, Name, Zahl und „Hinzufügen“ (das Paket landet bei den
  Stickern auf dem Handy; kam es als Datei, lädt das Handy es erst). Ältere Handys bzw. Computer: der Text „Sticker-Paket
  „Name““.
- **Noch nicht:** animierte Sticker selbst erstellen; ein Paket vom Computer aus teilen (das geht im Sticker-Reiter am Handy).

### Threads

- **Wie bei Element (Matrix `m.thread`):** Ein Thread hängt an einer Nachricht der Haupt-Timeline (der **Wurzel**); seine
  Antworten stehen in einem eigenen **Unterchat** statt im Verlauf. **Langer Druck** auf eine Nachricht → im ⋮-Menü der
  Auswahl als erster Eintrag „Im Thread antworten“ (bzw. „Thread öffnen“, wenn es schon Antworten gibt). Keine
  verschachtelten Threads: Auf eine Nachricht in einem Thread antwortet man in dessen Thread.
- **Thread-Ansicht = derselbe Chat:** dieselbe Timeline und Eingabeleiste – Text, Antworten (wischen), Fotos, Videos, Dateien,
  Kamera, Sprachnachricht, Videonotiz, Sticker, GIF, Umfrage, Standort, Kontakt, Termin, Erwähnungen, Bearbeiten, Reaktionen,
  Anpinnen, Markieren, Weiterleiten, Planen. Kopf „Thread“ mit dem Chatnamen darunter, ganz oben die Wurzel als volle
  Nachricht, darunter „N Antworten“, dann die Antworten. ⋮: „Im Chat zeigen“ (springt zur Wurzel) und „Alle Threads“.
- **Unter der Wurzel** steht wie bei Element eine Zusammenfassung: Symbol, „3 Antworten“, Bild, Name und Vorschau der letzten
  Antwort, Zeit und ein Punkt für Ungelesenes; Antippen öffnet den Thread. Ist die Wurzel unbekannt (älter als der Verlauf),
  zeigt der Thread „Ursprüngliche Nachricht nicht verfügbar“, gelöscht „Nachricht gelöscht“.
- **„Threads“** im ⋮-Menü der Chat-Kopfleiste (mit der Zahl ungelesener Thread-Nachrichten; ein Punkt am ⋮ zeigt sie schon
  vorher): alle Threads des Chats, neueste Aktivität zuerst, Filter „Alle Threads“ / „Meine Threads“ (darin geschrieben oder
  Wurzel von mir).
- **Gelesen wie bei Element:** Thread-Nachrichten zählen zum Ungelesen-Zähler des Chats. Den Chat öffnen liest nur die
  Haupt-Timeline, einen Thread öffnen nur ihn (erst dann gehen Lesebestätigungen an die Absender). „Als gelesen markieren“
  aus der Chatliste, der Benachrichtigung bzw. vom Computer liest alles. Mitlesen (unten in der Liste) gilt je Timeline – eine
  Thread-Nachricht, während man die Haupt-Timeline sieht, bleibt still ungelesen.
- **Benachrichtigungen** nennen Thread-Nachrichten mit „🧵“; Antippen öffnet den Thread, die Direktantwort landet darin. Sprünge
  aus der Suche, von markierten und angepinnten Nachrichten, aus einem Zitat oder der Benachrichtigung öffnen den Thread und
  springen dort hin; die Suche im Chat sucht in dem, was er zeigt (Haupt-Timeline bzw. Thread).
- **Protokoll:** `Payload.Message.thread` (ID der Wurzel) und `replyFallback` (am Ende der Nachricht; Standardwerte werden nicht
  kodiert). `replyTo` einer Thread-Nachricht ist eine echte Antwort im Thread oder – mit `replyFallback` – nur der Rückfall für
  Geräte ohne Threads (die jüngste ältere Nachricht des Threads bzw. die Wurzel), wie `m.in_reply_to` mit `is_falling_back` in
  Matrix. Ältere Versionen zeigen Thread-Nachrichten so als gewöhnliche Antworten im Verlauf – nichts geht verloren. Bearbeiten,
  Löschen, Reaktionen, Anpinnen und Lesebestätigungen zielen wie sonst auf die Nachricht; Weitergeleitetes verliert seinen
  Thread. Keine Threads in Broadcast-Listen und an Status-Antworten.
- **Netz-Chats:** nur, wo das Netz laut Fähigkeiten Threads kann (`caps.thread` ≥ 1, etwa Matrix und Discord) – über die
  Bridge (Bridge-Link 1.17, `thread.v1`) als echte Threads; WhatsApp sieht eine Antwort auf den Rückfall. Kommen trotzdem
  Thread-Nachrichten herein, zeigt die App sie als Thread.
- **Mitgenommen:** Abgleich der eigenen Geräte und Lückenfüller, Planen (auch Medien) im Thread, Backup und Koppeln (die
  Datenbank, Schema 42 mit `messages.threadRootId`/`replyFallback` und dem Index für Haupt-Timeline, Thread und
  Zusammenfassungen), Chat-Export (Thread-Antworten mit „(im Thread „…“)“ vor dem Text).
- **Am Computer und im Browser** (Handy ab Funktionsstufe 36): Thread-Zusammenfassung unter der Wurzel, „Im Thread antworten“
  im Nachrichtenmenü und beim Überfahren, der Thread im Hauptbereich (Kopf „← Thread · Chatname“) und die Liste der Threads
  in der rechten Seitenleiste. Ältere Computer sehen alle Nachrichten chronologisch, Thread-Antworten als Antworten.

### Sprachnachrichten und Wiedergabe

- Sprachnachrichten (Opus): halten zum Aufnehmen, links wischen zum Abbrechen, nach oben
  zum Einrasten; mitlaufende Wellenform beim Aufnehmen, 1×/1,5×/2×, automatisches Weiterspielen.
  Während der Aufnahme (auch eingerastet) bleibt das Display an – sie bricht nicht durch Standby ab –, ebenso
  beim Abspielen von Sprachnachrichten und angetippten Videonotizen (am Ohr schaltet der Näherungssensor ab),
  beim Aufnehmen von Videos und Videonotizen in der Kamera, beim Ansehen von Videos und Status und beim
  Bearbeiten eines Video-Status – jeweils nur, solange wirklich etwas läuft: Pausiert, zu Ende oder im Sucher vor
  der Aufnahme gilt wieder die eingestellte Bildschirmzeit
- **Sprachblase wie bei WhatsApp:** rundes Profilbild mit Mikrofon (in der App immer rechts, am Computer bei
  eigenen links; in Gruppen der Absender), großes Dreieck ohne Kreis, Wellenform mit Positions-Punkt über die ganze übrige Breite, darunter Dauer,
  Uhrzeit und Haken; gut drei Viertel der Bildschirmbreite (auf Tablets gedeckelt, am Computer gut 330 px). Beim
  Abspielen ersetzt die Tempo-Pille (1×/1,5×/2×) das Bild. Das Mikrofon ist grün, solange eine eingehende ungehört
  ist, an eigenen grau, bis alle Empfänger sie abgespielt haben (aus deren Quittungen), danach blau bzw. in der
  Akzentfarbe; Funksprüche tragen die Antenne
- **Wellenform aus dem echten Signal** (Spitzen je 50 ms, Pegel in dB, Rauschboden abgezogen,
  64 Balken): Stille bleibt flach, leise und laute Stellen unterscheidbar; fließender Fortschritt,
  Antippen und Ziehen spult. Fehlt sie (ältere Versionen) oder ist sie im alten Format, rechnet
  die App sie aus der Tondatei nach (`audio/VoiceWaveform.kt`, am Computer `voicewave.js`)
- **Ohrhörer-Modus:** Handy ans Ohr → Näherungssensor schaltet Bildschirm aus und die
  Wiedergabe springt eine Sekunde zurück auf die Hörmuschel
- **Medien-Benachrichtigung** für Sprachnachrichten und Musik: anhalten, weiter und spulen – auch
  auf dem Sperrbildschirm und über Kopfhörer-Tasten; die Wiedergabe läuft beim Verlassen weiter

### Benachrichtigungen

- **Benachrichtigungen wie bei WhatsApp:** je Chat genau eine mit Name, rundem Profilbild und
  den neuen Nachrichten (ab Android 11 als Unterhaltung), Antworten und „Als gelesen markieren“
  direkt darin; eine Zusammenfassung erst, wenn mehrere Chats offen sind
- **Fotos in der Benachrichtigung:** empfangene Fotos zeigt sie als Bild – eingeklappt klein rechts, aufgeklappt groß,
  die Bildunterschrift darunter (auch aus WhatsApp & Co.). Als Datei geschickte Fotos erst mit ihrer Vorschau, fertig
  geladen mit dem ganzen Bild; nicht bei „Einmal ansehen“ und nicht mit verborgenem Inhalt (App-Sperre). Android liest
  eine verkleinerte, richtig gedrehte Kopie (`notifications/NotificationImages.kt`)

## Teilen, Shortcuts und Widgets

- **An MeshUp teilen:** Text und Links, Fotos, Videos, Audio und beliebige Dateien aus anderen
  Apps (bis zu 30 auf einmal). „Senden an …“ zeigt, was geteilt wird, darunter „Mein Status“,
  die letzten Chats, Gruppen, Broadcast-Listen und Kontakte – mit Suche und Mehrfachauswahl. Ein Chat: der
  gewohnte Sendedialog mit Vorschau, Bildunterschrift und Qualitätswahl, Text landet im
  Eingabefeld, Dateien mit Bestätigung. Mehrere Chats: alles auf einmal im Hintergrund;
  Videos und Dateien werden dabei nur einmal vorbereitet und gehen mit demselben P2P-Manifest
  an alle. Geteilte Dateien kopiert MeshUp sofort in den eigenen Cache – das Leserecht der
  teilenden App endet, bevor im Hintergrund gesendet ist. „Senden an …“ übersteht, dass Android die
  App im Hintergrund beendet (Speicher, entzogene Berechtigung): Kopien bzw. geteilte Adressen liegen im
  gespeicherten Zustand der Seite (`share/ShareSnapshot.kt`); ist nichts mehr zu retten, schließt sie
  gleich mit „Teilen abgebrochen – bitte erneut teilen“. Ebenso der Sendedialog danach – im Chat (Fotos/Videos,
  Dateien) wie für mehrere Chats: Nach dem Neustart ist er mit denselben Teilen, Bildunterschriften und derselben
  Qualität wieder da, auch nach normaler Auswahl aus Galerie, Büroklammer oder Kamera, solange die Fotos noch
  lesbar sind (`ui/chat/SendDialogSnapshot.kt`, `ui/chat/SendDialogs.kt`)
- **Direct Share:** die Chats – Kontakte und Gruppen –, in die man selbst zuletzt geschrieben oder angerufen hat, stehen
  direkt im Teilen-Menü von Android (auch wenn das am Computer oder aus der Benachrichtigung war); Gruppen, in denen nur
  andere schreiben, füllen höchstens freie Plätze auf. Die Auswahl führt gleich in den Chat; eigener Eintrag **„Als Status teilen“** für Fotos, Videos und Text
  (mehrere nacheinander im Status-Editor). Kommt ein Profilbild erst später an (auch unter demselben Namen neu
  geholt), bekommt der Eintrag – ebenso die Unterhaltung in der Benachrichtigung – das Foto statt der Initialen
- **Profilbilder beim Teilen und Weiterleiten:** Fehlt einem WhatsApp-Kontakt ohne Chat das Bild, weil MeshUp seine
  Adresse noch nicht kennt, fragt die gezeigte Zeile die Bridge einmal nach seiner Info (die das Bild mitmeldet) und
  holt es dann; WhatsApp-Gruppen holen ein verlorenes Bild beim nächsten Abgleich neu
- **Aus MeshUp teilen:** Texte, Fotos, Sprachnachrichten, fertig geladene Dateien und Videos,
  Kontakte und Termine (als .vcf bzw. .ics) sowie Standorte (als OpenStreetMap-Link) über das Teilen-Menü von Android – im
  Nachrichtenmenü, in der Lightbox und unter „Medien, Links und Doks“
- **App-Shortcuts:** langes Drücken aufs App-Symbol zeigt dieselben Chats mit rundem
  Profilbild; Nachrichten-Benachrichtigungen erscheinen als Unterhaltung
- **Widgets** im Stil der Google-Widgets (ab Android 12 in den Farben des Hintergrundbilds,
  davor in der Akzentfarbe): rund mit dem Profilbild eines Chats und Ungelesen-Plakette (ohne
  Auswahl das MeshUp-Symbol mit der Zahl ungelesener Chats), als Karte mit den letzten Chats
  und den Schnellknöpfen „Neuer Chat“ und „Status“, als Kontakt-Reihe mit Status-Ringen.
  Sie aktualisieren sich bei neuen Nachrichten, beim Lesen und bei neuen Profilbildern oder
  Status; „Vorschau in Widgets anzeigen“ lässt sich abschalten
- Pseudonym-Chats und blockierte Kontakte erscheinen nie in Shortcuts, Direct Share oder Widgets

## Status (Stories)

- Fotos, Videos (bis 90 Sekunden wie bei WhatsApp, 720p) und Textstatus mit Hintergrundfarben und Schriften,
  24 Stunden sichtbar; Tab „Aktuelles" mit Ringen um die Profilbilder
- **Status-Videos zuschneiden:** Schere oben im Editor – Anfang und Ende wählen wie im Sendedialog, die
  Auswahl wird nie länger als 90 s (an der Grenze bleibt der Griff stehen, das Handy tickt, Rahmen und
  Hinweis leuchten kurz auf). Ein längeres Video öffnet den Zuschnitt gleich, mit den ersten 90 s;
  die Vorschau im Editor spielt nur den Ausschnitt. Ältere Versionen zeigen 90-s-Status ganz (der
  Betrachter richtet sich nach dem Video selbst)
- **Textstatus gestalten** wie bei Instagram (Android, `ui/stories/StoryCanvas.kt`): Der Textstatus öffnet denselben Editor wie
  ein Foto, nur auf einer Farbfläche – Schreiben, zeichnen, Emojis, Sticker, Fotos und Musik als Ebenen, beliebig viele Texte.
  Hintergrund sind Farben und Verläufe (Palette). Ein Tipp auf eine freie Stelle schreibt einen weiteren Text
  - **Schlichter Text auf einer Farbe** (eine der drei Grundschriften, nichts dazu) geht weiter als echter Textstatus hinaus: Links
    bleiben antippbar, mit Linkvorschau, auch als WhatsApp-Status ist es dort ein Textstatus
  - **Alles andere** wird ein Bild, mit Musik ein Video. Das sehen Empfänger, ältere Versionen, Computer, iPhone und andere Netze ohne
    Neues genau wie in der Vorschau. Stehen Links oder Erwähnungen darin, kommt der Text zusätzlich als Bildunterschrift mit
  - ✕ und Zurück fragen nach, bevor ein begonnener Status verworfen wird
  - Der Betrachter zeigt die Größe älterer Textstatus wie gewählt (bei weniger Platz kleiner statt abgeschnitten)
- **Textstatus am Computer und im Browser** wie in der App: eine Farbfläche im Status-Editor (siehe unten), die sich gleich zum
  Schreiben öffnet – die Schrift so groß wie später (automatisch nach Länge, kleiner statt abgeschnitten), Strg+Enter postet.
  Schlichter Text bleibt auch dort ein echter Textstatus. Erwähnungen und die Linkvorschau als Entwurf gibt es dort noch nicht –
  die Vorschau holt das Handy beim Posten (`desktop/src/renderer/panels.js` textStatusDialog)
- **Sticker im Status:** Das Emoji-Werkzeug im Editor hat die Reiter „Emoji | Sticker“ wie das
  Emoji-Fach im Chat (der zuletzt gewählte bleibt). Antippen legt einen Sticker aus „Zuletzt benutzt“, Favoriten oder
  eigenen Paketen als Ebene aufs Bild (längste Seite 40 % der Bildbreite); er lässt sich wie ein Emoji verschieben, drehen,
  vergrößern und wegziehen und wird beim Senden eingebrannt – Empfänger, ältere Versionen, der Computer und ein
  „Auch als WhatsApp-Status“ sehen ihn ohne Neues. Animierte Sticker erscheinen mit ihrem ersten Bild. „Erstellen“ öffnet
  „Sticker erstellen“; nach dem Speichern liegt der neue Sticker gleich auf dem Status (Bild, Ebenen und Striche bleiben,
  `StoryDraft`). Verwendete Sticker rücken in „Zuletzt benutzt“ nach vorn.
- Editor: Text, Emojis und Sticker verschieben, zoomen, drehen und auf den Papierkorb ziehen – **wie bei
  Instagram** reicht ein Finger auf der Ebene, der zweite darf irgendwo liegen (beide daneben:
  die zuletzt berührte Ebene); kleine Ebenen mit großzügiger Trefferfläche, leichtes Einrasten
  mit Hilfslinien in der Mitte und bei 0°/90°. Bildunterschrift – beim Senden genau wie in der Vorschau ins Foto bzw.
  ins Video eingebrannt (Vorschau und Einbrennen nutzen denselben Zeichencode, `ui/stories/StoryOverlays.kt`)
- **Zeichnen:** Stift, Marker (durchscheinend), Neon und Radierer, Strichbreite per Regler links, Farben samt eigener, Rückgängig.
  Zeichnungen liegen unter Text und Stickern
- **Text formatieren** (Status-Editor, Reiter über der Tastatur):
  - **Schrift:** Klassisch, Serifen, Handschrift und sieben beigelegte (Plakat, Schreibmaschine, Pinsel, Comic, Elegant, Rund, Pixel;
    SIL Open Font License, siehe [`lizenzen/schriften.txt`](lizenzen/schriften.txt))
  - **Schnitt und Ausrichtung:** links, mittig, rechts; fett, kursiv, unterstrichen, durchgestrichen
  - **Farbe:** 27 Farben und eine eigene über zwei Leisten (Farbton, hell bis dunkel)
  - **Effekt:** Umrandung, Hintergrund (abgerundeter Kasten hinter jeder Zeile), Neon oder Schatten, jeweils mit Farbe, Stärke und
    Deckkraft. Die Farbe passt sich der Schrift an, bis man selbst eine wählt (`ui/stories/StoryHighlight.kt`)
  - **Größe** per Regler links oder mit zwei Fingern
- Betrachter mit Balken, Tippen vor/zurück, Halten zum Anhalten – wie bei WhatsApp und Instagram läuft der Status
  beim Loslassen nur weiter, ohne zu blättern (`ui/stories/StoryTaps.kt`); Antworten landen mit
  Status-Zitat im Chat, bei eigenen Status die Aufrufe. Im Querformat stehen neben „Antworten“ wie bei
  WhatsApp Schnell-Emojis (😂 😮 😍 😢 👏 🔥) – antippen schickt das Emoji als Antwort. Das Antwortfeld schließt
  Zurück (Wischgeste oder Taste) oder ein Tipp bzw. Wischen daneben – der Betrachter bleibt offen, der Status läuft
  weiter, Geschriebenes bleibt stehen
- **Ton der Video-Status** wie bei WhatsApp: Lautsprecher-Symbol oben (auch bei Status aus einem anderen Netz).
  Steht das Handy auf lautlos oder Vibration, sind Status-Videos immer stumm – bis man aufs Symbol tippt oder die
  Lauter-Taste drückt; das gilt nur, solange der Betrachter offen ist, und wird nicht gemerkt. Ist das Handy laut, gilt
  die gemerkte Wahl (anfangs mit Ton); nur dann wird Umschalten gemerkt, auch über Neustarts (live, auch beim
  Umschalten des Klingelmodus während des Ansehens). Stumm holt sich das Video keinen Audiofokus, laufende Musik spielt
  weiter. Am Computer Klick bzw. Taste M, gemerkt im Browser-Speicher (einen Klingelmodus gibt es dort nicht); sperrt der
  Browser Ton ohne Klick, läuft es stumm, ein Klick schaltet ihn ein
- **Speichern** (⋮ im Betrachter, am Computer das Download-Symbol): eigene und fremde Status, auch aus
  einem anderen Netz – Fotos nach „Pictures/MeshUp“, Videos nach „Movies/MeshUp“ (ohne
  Speicherberechtigung), Textstatus als Bild (PNG 1080 × 1920, so wie angezeigt). Ein Video auf Abruf,
  das noch nicht da ist, wird gespeichert, sobald es geladen ist. Der Verfasser erfährt davon nichts
- **Weiterleiten** (⋮ im Betrachter, neben „In Chat teilen“): Der Status geht als ganz normales Foto bzw. Video in die
  gewählten Chats – für alle, die den Inhalt selbst haben möchten. Dieselbe Auswahl wie beim Weiterleiten von Nachrichten,
  auch Chats in WhatsApp und anderen Netzen; die Bildunterschrift geht mit, Videos unverändert (nicht neu komprimiert),
  Textstatus als Bild wie beim Speichern. Anders als beim Teilen sehen ihn dort alle, auch nach 24 Stunden. Muss ein
  Video erst noch geladen werden, geht es raus, sobald es da ist (`ui/stories/StoryForward.kt`). Auch am Computer und
  im Browser (⋮ im Betrachter, Stufe 23) – das Handy schickt den Status, Textstatus rendert es als Bild
- **Erwähnungen im Status** wie bei WhatsApp: In der Bildunterschrift bzw. im Textstatus öffnet „@“ die Vorschläge – alle,
  die den Status sehen dürfen (Status-Datenschutz); wer erwähnt ist, bekommt eine Benachrichtigung „… hat dich in einem
  Status erwähnt“, die den Status öffnet. Im Betrachter sind Erwähnungen hervorgehoben (die eigene stärker) und führen zur
  Kontakt-Info (`ui/stories/StoryMentions.kt`, `Payload.Story.mentions`). Ältere Versionen zeigen „@Name“ als Text
- **Layout (Collage)** wie bei WhatsApp: „Layout“ beim neuen Status, 2 bis 6 Fotos auswählen – je nach Anzahl mehrere
  Raster, jedes Foto im Feld verschieben und zoomen, lange drücken und ziehen tauscht zwei Felder; „Fertig“ ergibt ein Bild
  im Hochformat für den Status-Editor (Bildunterschrift, Zeichnen, Erwähnungen) (`ui/stories/StoryCollageScreen.kt`)
- **Als Status posten** aus dem Chat: Fotos und Videos im Chat (auch Fotos als Datei) per langem Drücken → ⋮ → „Als
  Status posten“ in den Status-Editor – wie aus der Galerie, mit Bildunterschrift, Zeichnen und Zuschnitt; mehrere
  ausgewählte werden je ein eigener Status (`ui/stories/StoryFromChat.kt`). Nur, was ganz auf dem Handy liegt, nicht bei
  „Einmal ansehen“. Am Computer und im Browser per Rechtsklick auf die Nachricht: Die Datei kommt vom Handy in die
  Status-Ansicht wie bei „Fotos & Videos“ (Videos ab Stufe 18, ohne neue Anfrage)
- **Status-Editor am Computer und im Browser** wie in der App: Foto, Video oder Farbfläche schwarz und groß in der Mitte, oben links
  Schließen, rechts runde Werkzeuge – Hintergrund (Farbfläche), **Musik**, **Wetter**, **Foto**, **Emojis und Sticker**, **Text**,
  **Zeichnen**, Rückgängig, Zuschneiden bzw. Video zuschneiden; unten Bildunterschrift, „Status (…)“, „Auch als WhatsApp-Status“ und
  der runde Senden-Knopf. Schriften, Farben, Effekte, Pinsel, Verläufe und Karten sind dieselben wie oben, gezeichnet mit denselben
  Maßen (`desktop/src/renderer/storylayers.js`, `storycards.js`)
  - Ebenen mit der Maus ziehen (rastet in der Mitte ein, unten erscheint der Papierkorb), am Griff unten rechts bzw. mit dem Mausrad
    vergrößern, am Griff oben bzw. mit Umschalt + Mausrad drehen (rastet bei 0°/90° ein, Alt hält es aus). Ein Klick schreibt Text neu
    bzw. wechselt eine Karte zwischen breit und 1:1. Per Tastatur wählt Tab die Ebenen, Pfeiltasten verschieben, + und − ändern die
    Größe, [ und ] drehen, Entf entfernt, Strg+Z macht rückgängig
  - Fotos und Farbflächen zeichnet der Computer fertig – das geht mit jeder Version am Handy. Bei Videos legt das Handy das Bild beim
    Umwandeln darüber (ab Funktionsstufe 68); an ältere gehen nur Text mit Umrandung oder Hintergrund, Emojis, Sticker und Stift
    (ab Stufe 40), davor bleibt das Video ohne Ebenen
  - **Wetter und Musik** fragt das Handy ab (Stufe 68): Es gelten seine Schalter, Orte und sein Zugang zu 3DNS Music; Adresse und
    Token bleiben dort. „Aktueller Standort“ ist der des Handys, der Computer erfährt nur Ortsnamen und Wetter
    (`desktop/DesktopStoryTools.kt`)
  - Zuschneiden und drehen geht wie in der App nur, solange nichts auf dem Bild liegt. Wer etwas Angefangenes schließt, wird gefragt
- **Status-Übersicht am Computer** wie in der App: Ring je Status ums Profilbild (ungesehene im Farbverlauf, gesehene
  grau), ohne eigenen Status nur das Bild mit „+“, unter „Mein Status“ die Zeit des letzten; sobald Status aus einem
  anderen Netz da sind, Chips „Alle“, „MeshUp“ und je Netz
- **Speichern und Weiterleiten erlauben** (Status-Datenschutz, auch am Computer): Schalter, ob Kontakte die eigenen
  Status speichern und weiterleiten dürfen (Standard an). Er geht mit jedem neuen Status mit (`noSave` im Status),
  gilt also ab dem nächsten; ist er aus, bieten MeshUp und der Computer bei diesen Status weder „Speichern“ noch
  „Weiterleiten“ an, „In Chat teilen“ bleibt (dort geht nur die ID mit). Nur eine Bitte an die Apps der Empfänger –
  Bildschirmfotos verhindert er nicht, ältere Versionen bieten Speichern weiter an, und für den Status bei WhatsApp
  und anderen Netzen gelten deren Regeln. Abgeglichen mit den eigenen Geräten
- **Tipp auf das Status-Zitat** einer Antwort öffnet den Status genau dort – in beide Richtungen,
  eigene mit Aufrufen und Likes, auch von stummgeschalteten Kontakten; zurück geht es in den Chat.
  Ist er abgelaufen oder gelöscht, steht im Zitat „Status nicht mehr verfügbar“
- **Status in Chats teilen** (⋮ im Betrachter → „In Chat teilen“, eigene und fremde MeshUp-Status): Chats und
  Kontakte wählen, im Chat erscheint eine Vorschau im Hochformat wie bei Instagram – Verfasser oben, Bildunterschrift
  unten, bei Videos ein Abspielsymbol; antippen öffnet den Status. **Datenschutz:** In der Nachricht steht nur die ID
  des Status, kein Name, kein Bild, kein Text. Die Vorschau baut jedes Gerät aus dem Status, den es selbst vom Verfasser
  bekommen hat – wer ihn nach den Status-Einstellungen nicht sehen darf (oder wenn er abgelaufen, gelöscht bzw. der
  Verfasser blockiert ist), sieht „Status nicht verfügbar“ ohne Namen, erfährt also nicht, von wem er ist. Teilen geht
  nicht in Netz-Chats und nicht als Pseudonym (sonst verriete die Vorschau, wer dahinter steckt); ältere Versionen
  zeigen „Hat einen Status geteilt“. Am Computer erscheint er als Status-Zitat, das ihn öffnet (`data/SharedStories.kt`).
  Teilen geht auch am Computer und im Browser (⋮ im Betrachter, ab Stufe 23 mit dem Handy)
- **Gefällt mir:** Herz neben „Antworten“ – antippen liked (rot, springt kurz auf), nochmal
  nimmt es zurück; geht auch offline und wird nachgeschickt. Bei eigenen Status stehen in den
  Aufrufen rote Herzen bei allen, denen er gefällt, oben die Zahl der Likes neben der der
  Aufrufe – ohne eigene Benachrichtigung. Jede Änderung ist ein neuer „angesehen“-Umschlag mit
  späterem Zeitpunkt, die letzte gewinnt; ältere Versionen zählen ein Like als Aufruf
- **Aus „Gesehen von“ in den Chat:** Antippen eines Betrachters in der Liste der Aufrufe öffnet wie bei WhatsApp den
  Chat mit ihm – bei MeshUp-Kontakten den Einzelchat, bei Betrachtern aus einem anderen Netz den Einzelchat dort (über
  die Bridge bei Bedarf angelegt) (`ChatRepository.chatForViewer`). Am Computer und im Browser per Klick, ab
  Funktionsstufe 33 auch bei Betrachtern aus einem anderen Netz (ältere Handys: nur MeshUp-Kontakte)
- **Stummschalten** einzelner Kontakte (langes Drücken in der Liste, ⋮ im Betrachter oder
  Schalter in der Kontaktinfo): Ihre Status stehen eingeklappt unter „Stummgeschaltet“ ganz
  unten, laufen nicht automatisch nach den anderen und zählen nicht zum Punkt am Tab; in der
  Chatliste und im Widget bekommen sie wie bei WhatsApp keinen Ring ums Profilbild. Ansehen,
  Aufrufe und Likes gehen weiter; rein lokal, der Kontakt erfährt nichts
- **Links im Status:** Links im Text-Status und in Bildunterschriften sind anklickbar wie im Chat
  (öffnen im Browser statt zu blättern; solange der Browser vorn ist, hält der Status an). Mit
  eingeschalteten Linkvorschauen lädt der Editor wie das Eingabefeld des Chats die Vorschau zum
  ersten Link und zeigt sie als Entwurf (× verwirft sie); sie geht mit dem Status mit – lädt sie
  noch bzw. kommt der Status vom Computer, holt das Handy sie vor dem Verteilen (höchstens 8 s),
  denn ein Status lässt sich danach nicht mehr ändern. Im Betrachter der Apps steht sie als Karte
  (Bild, Titel, Beschreibung, Domain) mittig über dem Text; der Text ist dann kleiner, Links darin
  stehen gekürzt auf farbigem Grund (ohne „https://“, der Name des Servers immer ganz). Über Fotos und
  Videos, bei langem Text und wenig Höhe ist die Karte klein mit dem Bild daneben. Am Computer und im
  Browser steht sie unter dem Text bzw. über der Bildunterschrift; ältere Versionen zeigen nur den Text
- **Musik im Status (3DNS Music, freiwillig):** Ist unter Einstellungen > Erweitert > 3DNS Music ein
  Server eingetragen (`https://music.warez.3dns.eu` steht schon da und lässt sich ändern), hat der Status-Editor einen Noten-Knopf. Die Auswahl
  zeigt „Läuft gerade“ und die Lieblingssongs, mit Suche nach Titel, Künstler und Album. Danach wählt
  man den **Ausschnitt** wie beim Zuschneiden eines Videos: Wellenform des Liedes mit zwei Griffen,
  Verschieben im Ganzen oder sekundenweise, die Auswahl läuft in Schleife (Vorschlag 30 Sekunden,
  höchstens 90, unter einem Video höchstens dessen Länge). Aus Text bzw. Foto wird damit ein **Video mit
  Ton** (H.264/AAC, MP4), bei einem Video ersetzt die Musik den Ton – so hören sie alle, auch mit
  älteren Versionen, am Computer, unter iOS und in WhatsApp. Cover, Titel und Künstler sind als Karte ins
  Bild eingebrannt, eine Ebene wie ein Sticker (verschieben, vergrößern, drehen; im Papierkorb ist auch die
  Musik weg). **Ein Tipp auf die Karte wechselt zwischen breit und dem Cover im Format 1:1**, hin und zurück.
  Links und Erwähnungen im Text stehen zusätzlich antippbar darunter, ohne Linkvorschau. Verschickt wird nur
  der Ausschnitt, nie die Adresse des Servers. Auswählen geht in der Android-App und, übers Handy, am Computer und im Browser
- **Wetter im Status:** Der Sonnen-Knopf im Status-Editor legt eine Karte mit Ort, Temperatur, Wetterlage und Höchst- und
  Tiefstwert aufs Bild, wie die Musikkarte breit oder im Format 1:1 (Tipp wechselt) und ebenso eingebrannt. Den Ort sucht man, nimmt
  einen der letzten vier oder den aktuellen Standort (einmalig, ungefähr). Grad Celsius oder Fahrenheit je nach Gerät. Die Daten
  kommen von [wetter.3xd.eu](https://wetter.3xd.eu) (Deutscher Wetterdienst, Open-Meteo; Orte OpenStreetMap), ohne Konto und
  Schlüssel. Gefragt wird erst, wenn man einen Ort sucht oder antippt; der Standort geht auf etwa einen Kilometer gerundet hin. Ab
  Werk an, abschaltbar unter Einstellungen > Erweitert („Wetter im Status“; das vergisst auch die letzten Orte)
  (`integrations/WeatherServer.kt`, `ui/stories/WeatherCard.kt`)
- Wer den Status sieht: Meine Kontakte, außer …, nur teilen mit …; Videos kommen P2P in Blöcken
- Neue Kontakte sehen auch laufende Status von vor dem Hinzufügen (mit ihrer Restlaufzeit);
  gelöschte oder blockierte Kontakte verschwinden aus „Aktuelles"

## Große Dateien und Videos (P2P)

- Dokumente und Videos bis 2 GB, in verschlüsselten Blöcken von Gerät zu Gerät
  (BitTorrent-ähnlich: jedes Gerät, das Blöcke hat, liefert mit)
- **P2P-Videoplayer** (Media3/ExoPlayer) streamt schon während des Ladens; Spulen zieht
  die Blöcke an der neuen Stelle vor
- **Komprimieren vor dem Senden** in Niedrig (480p) / Mittel (720p) / Hoch (1080p) /
  Original: Bitrate wird aus Auflösung und Bildrate berechnet, die **Bildrate bleibt**
  (Media3 Transformer, H.264/AAC); geschätzte Dateigröße je Stufe vorab sichtbar
- **Umwandeln, auch wenn man die App verlässt:** Dauert das Umwandeln eines Videos oder das
  Vorbereiten einer großen Datei länger als zwei Sekunden, läuft es als Vordergrunddienst weiter
  (ab Android 15 „Medienverarbeitung“, darunter „Datensynchronisierung“) – lautlose Benachrichtigung
  „Video wird vorbereitet … 45 %“ mit Fortschrittsbalken, „2 von 5“ bei Alben und mehreren Videos,
  **Abbrechen** (die Nachricht bleibt als „nicht gesendet“ mit „Erneut senden“); Antippen öffnet
  den Chat mit derselben Fortschrittskarte. Kurze Clips, die gleich fertig sind, kommen ohne
  Benachrichtigung aus. Teilen an mehrere Chats, Status-Videos und Videos vom Computer laufen unter
  derselben Benachrichtigung; mit App-Sperre ohne Chat-Namen

## Standort

- Aktuellen Standort oder **Live-Standort** (15 Minuten, 1 oder 8 Stunden) senden;
  Vordergrunddienst überträgt gedrosselt, „Teilen beenden" jederzeit
- **Live-Karte:** alle, die gerade ihren Live-Standort mit dir teilen (aus allen Chats und
  Gruppen), dazu dein eigener – mit „aktualisiert vor …" und Entfernung; Antippen zentriert
  und verfolgt die Person, veraltete Positionen werden grau. Über die Standort-Nachricht oder
  „Live-Standorte" im Menü (solange jemand teilt)
- Karte im Material-3-Expressive-Stil: Profilbild-Nadeln, Puls für laufende Live-Standorte,
  Genauigkeitskreis, eigener Standort als blauer Punkt, Marker gleiten zur neuen Position,
  im Dunkelmodus dunkle Karte; die Blase zeigt Live-Abzeichen und die Restzeit
- Schneller und sparsamer: sofort die letzte bekannte Position, dann genauer; Ausreißer und
  ungenaue Messungen fallen weg; beim Live-Teilen GPS nur in Bewegung, sonst WLAN/Mobilfunk
- Kartenvorschau in der Blase und Vollbildkarte (OpenStreetMap, osmdroid), „In Karten-App
  öffnen"; Standort direkt über Android, ohne Google-Dienste
- **Live-Standort anfragen** (Einzelchats) über das Chat-Menü oder die Standortwahl: „Du hast um
  den Live-Standort gebeten“ mit Stand – wartet, geteilt, abgelehnt oder nach 24 Stunden abgelaufen;
  je Chat höchstens eine offene Anfrage. Das Gegenüber sieht „Anna möchte deinen Live-Standort
  sehen“ mit **Teilen** (15 Minuten, 1 oder 8 Stunden) und **Ablehnen**, die Benachrichtigung
  „📍 bittet um deinen Live-Standort“ – mit erteilter Standortberechtigung gleich mit „Teilen ·
  1 Stunde“. Ältere Versionen bekommen einen Text mit dem Weg zum Teilen; teilen sie von Hand,
  gilt die Anfrage als erledigt
- **Karte am Computer und im Browser** (Stufe 24): Ein Klick auf einen Standort öffnet dieselbe Karte wie in der App
  statt OpenStreetMap im Browser – Profilbild-Nadeln, Puls, Genauigkeitskreise, blauer Punkt, gleitende Marker, dunkle
  Karte; rechts „Auf der Karte“ mit Status, Entfernung und „Beenden“ für die eigene Freigabe. „Live-Standorte“ im Menü,
  solange jemand teilt. Die Kacheln holt das Handy (aus seinem Kachel-Speicher, „Kartenausschnitte laden“ gilt auch
  hier), der Computer lädt nichts selbst aus dem Netz. Der blaue Punkt ist der Standort des Computers (nur nach
  Erlaubnis, bleibt dort), sonst die eigene Freigabe (`desktop/DesktopMap.kt`, `renderer/map.js`)

## Anrufe

- Sprachanrufe direkt über die verschlüsselte Verbindung (16-kHz-ADPCM, ~8 KB/s) – auch
  über Mesh-Nodes; schlafende Kontakte werden vorher per Push geweckt
- **Videoanrufe:** H.264 über dieselbe Verbindung (WLAN ≈ 640×480 bei 800 kbit/s, über
  Mesh-Nodes weniger, über Bluetooth nur Ton); eigenes Bild klein und verschiebbar, Kamera
  an/aus und wechseln, die Bitrate passt sich an; Rückfall auf Software-Codecs
- **Im Sprachanruf zu Video wechseln** wie bei WhatsApp: „Video“ in der Anrufansicht fragt das Gegenüber – die eigene
  Kamera läuft schon als Vorschau, mit „Warte auf Anna …“ und „Abbrechen“. Drüben steht „Ben möchte zu einem Videoanruf
  wechseln“ mit **Wechseln** und **Ablehnen** – über der Anrufansicht, in der Leiste oben in der App (verkleinert) und in
  der Anruf-Benachrichtigung, mit Anklopf-Ton und kurzem Vibrieren (aus WhatsApp ist eine Anfrage nach etwa 5 s wieder
  weg). Angenommen läuft der Anruf auf beiden Seiten als Videoanruf weiter (beide Kameras an, über den
  Lautsprecher, danach wie gewohnt einzeln aus- und einschaltbar); in Anrufliste und Chat steht dann ein Videoanruf.
  Abgelehnt bzw. nach 30 s ohne Antwort bleibt es beim Ton, mit kurzem Hinweis beim Fragenden. Fragen beide zugleich,
  wechseln beide. Ohne Kamera-Berechtigung fragt man nicht; eine Anfrage lässt sich trotzdem annehmen (dann ohne eigenes
  Bild). Geht es nicht, ist „Video“ ausgegraut und sagt warum: Gegenüber mit älterem MeshUp, Netz ohne Video, Bluetooth,
  noch nicht verbunden. **Im Gruppen-Sprachanruf** schaltet „Video“ die eigene Kamera ein und macht ohne Rückfrage einen
  Gruppen-Videoanruf daraus – bei höchstens 4 Teilnehmern und wenn alle es können. Auch am Computer und im Browser
  (Funktionsstufe 32); Ablauf in [call-link.md](call-link.md#8-abläufe)
- **Bei Android angemeldet (Telecom, ohne Google-Dienste):** Kommt während eines MeshUp-Anrufs ein Telefonat oder ein
  Anruf aus einer anderen App (WhatsApp, Signal …), klopft er nur an. Annehmen hält den MeshUp-Anruf: kein Ton in beide
  Richtungen, das Gegenüber sieht „In der Warteschleife“ (in Gruppen „Gehalten“ an der Kachel), hier steht „Gehalten“
  mit **Fortsetzen** (Android hält dafür das andere Gespräch an). Ein MeshUp-Anruf während eines Telefonats hält beim
  Annehmen das Telefonat. Annehmen und Auflegen gehen auch über Headset, Auto und Uhr; den Tonweg führt dann Android.
  Ohne Telecom (manche Tablets) läuft alles wie bisher. Am Computer und im Browser: „Gehalten“ mit Fortsetzen
- **Übersteht Netzwechsel und Funklöcher:** Die Anrufverbindung wird sekündlich geprüft;
  WLAN → Mobilfunk wechselt in rund einer Sekunde auf den Mesh-Node, nach einem Funkloch geht
  es sofort weiter. Bis zu 45 s „Verbindung wird wiederhergestellt“ mit leisem Piepen, danach
  gleichen beide Seiten verpasste Signale ab (aufgelegt, angenommen); zurück im selben WLAN
  wieder direkt. Bei wackligem Mobilfunk wächst der Jitterpuffer (60–320 ms) und schrumpft
  wieder, Verzögerung baut er in Sprechpausen ab
- **Gruppenanrufe** (Ton, bis 8 Teilnehmer): Jeder schickt seinen Ton direkt an jeden, jedes
  Gerät mischt selbst – kein Server dazwischen. Auswahl, wer angerufen wird; wer das Klingeln
  verpasst, tritt über „Gruppenanruf läuft · Beitreten“ im Gruppenchat später bei – dann ist er
  nicht mehr verpasst: Benachrichtigung weg, Anrufliste und Chat zeigen ihn als beigetreten mit
  Dauer, auch auf den anderen eigenen Geräten und beim Beitreten am Computer; klingelt derselbe
  Anruf später noch einmal unbeantwortet, bleibt er beigetreten; ein Ring zeigt,
  wer gerade spricht; abgelehnt, besetzt, aufgelegt und Verbindungsabrisse je Teilnehmer
- **Gruppen-Videoanrufe** (bis 4 Teilnehmer): jedes Bild direkt an jeden, Raster mit einer Kachel
  je Teilnehmer; ein Profil für alle (480×360 bzw. 320×240 über Mesh-Nodes), der langsamste Weg
  entscheidet
- **Bildschirm teilen** im Video- und Gruppen-Videoanruf: läuft weiter, wenn man die App wechselt;
  die anderen sehen den Bildschirm ganz statt beschnitten
- **Anrufansicht wie bei WhatsApp:** dunkel mit dem Kritzelmuster des Chats (auch im hellen
  Design), großes Profilbild, unten eine Karte mit Lautsprecher, Video, Stumm, Mehr (Audioausgabe),
  Chat bzw. Bildschirm teilen und Auflegen; Farben aus Akzent bzw. Material You
- **Verkleinern** (Knopf oben links oder Zurück): Der Anruf läuft weiter, oben in der App steht
  eine Leiste „Name – 00:42“ mit Stumm und Auflegen – in Chatliste, Chats, Anrufen und
  Einstellungen, auch bei eingehenden und Gruppenanrufen; Antippen öffnet den Anruf wieder
- Ausgabe: Hörmuschel, Lautsprecher, Bluetooth-Headset (SCO/LE Audio, Hörgeräte), Kabel/USB;
  ein Headset übernimmt beim Verbinden automatisch, beim Trennen geht es zurück
- Freizeichen (425 Hz), solange es beim Gegenüber klingelt – über die gewählte Ausgabe; der
  Lautsprecher bleibt an, auch wenn es länger klingelt
- Näherungssensor schaltet beim Telefonieren am Ohr den Bildschirm aus
- **Rückfrage vor dem Anrufen:** Die Anruf-Knöpfe oben im Chat (Sprache, Video, Anruf und Videoanruf über WhatsApp) fragen erst
  „Anna anrufen?“ – wie ein Anruf-Eintrag im Verlauf; ein versehentliches Antippen klingelt so nicht beim Gegenüber
- Anruf-Benachrichtigung mit Vollbild auf dem Sperrbildschirm, Anrufliste, verpasste Anrufe
- **Anrufliste löschen** wie bei WhatsApp: lange auf einen Anruf tippen wählt ihn aus (weiteres Tippen wählt mehr), der
  Papierkorb oben löscht sie – eine Zeile „Anna (3)“ mit allen drei Anrufen; im Menü ⋮ des Reiters „Anrufliste löschen“
  (mit Rückfrage). Nur die Liste: Die Hinweise in den Chats bleiben. Gelöschte merkt sich die App (`call_deletions`), damit
  sie weder ein verspäteter Abgleich eines anderen eigenen Geräts noch der Verlauf einer Bridge zurückbringt; das Löschen
  gilt auch auf den anderen eigenen Geräten (`own-call-delete`). Am Computer: Rechtsklick auf einen Anruf bzw. ⋮ über der
  Liste (Stufe 37). In WhatsApp & Co. selbst bleibt die Anrufliste, wie sie ist (die Bridges bieten das nicht an).
- **Verpasster Anruf** mit den Knöpfen **Anrufen** und **Nachricht** (wie bei WhatsApp): „Anrufen“ ruft
  gleich zurück – nach einem verpassten Videoanruf per Video, sonst per Sprache; nach einem verpassten
  Gruppenanruf tritt es dem noch laufenden bei bzw. öffnet „Gruppenanruf starten“ im Gruppenchat.
  „Nachricht“ öffnet den Chat. Beide nehmen die Benachrichtigung weg; auf dem Sperrbildschirm fragt
  Android vorher nach dem Entsperren, fehlende Mikrofon-/Kamera-Berechtigung fragt der Anrufbildschirm
  wie sonst ab. Mit App-Sperre ruft es erst nach dem Entsperren zurück – und nur innerhalb einer Minute
  nach dem Antippen, sonst bleibt nur der Chat offen. Andere Apps können darüber keinen Anruf auslösen.
  Anrufe über WhatsApp und blockierte Kontakte: nur „Nachricht“
- **Videoanrufe mit WhatsApp-Kontakten** über die eigene Bridge (Stufe 4), wo sie es für den Chat anbietet
  (`caps.call.video`): Videoknopf neben „Über WhatsApp anrufen“, eingehend „WhatsApp-Videoanruf“; das Bild läuft wie bei
  MeshUp-Videoanrufen über das Gateway zur Bridge, die H.264 nur umverpackt. Nimmt das Gegenüber nur mit Ton an, geht es
  als Sprachanruf weiter. Auch hier lässt sich ein laufender Sprachanruf **zu Video wechseln** (in beide Richtungen), wenn
  die Bridge es für den Anruf anbietet. Auch am Computer und im Browser
- **Mehrere Geräte:** Es klingelt auf allen Handys und Tablets eines Kontos, wer zuerst
  annimmt, telefoniert – Einzelheiten unter [Mehrere Geräte](mehrgeraete.md#anrufe-auf-mehreren-geräten)

## Funkgerät (Push-to-Talk)

- **Standardmäßig aus** – einschalten unter Einstellungen > Chats > Funkgerät. Ausgeschaltet
  gibt es keinen Funk-Knopf; Funksprüche anderer kommen dann nur als Sprachnachricht an
- In Einzel- und Gruppenchats: Antenne in der Chat-Leiste, dann **Knopf halten und sprechen** –
  alle erreichbaren Mitglieder hören dich sofort, oben im Chat steht „Anna spricht …“. Geht
  auch ganz ohne Internet über WLAN, Bluetooth oder einen Mesh-Node; Ton wie im Anruf (ADPCM,
  Echo- und Rauschunterdrückung), Wiedergabe über den Lautsprecher wie bei einem Funkgerät
- **Halbduplex:** Wer spricht, hat den Kanal, alle anderen sehen „belegt“. Drücken zwei
  gleichzeitig, entscheidet auf allen Geräten dieselbe Regel (wer in einer früheren Sekunde
  gedrückt hat, sonst der kleinere Schlüssel); der Verlierer hört sofort auf
- **Kein Funkspruch geht verloren:** Nach dem Loslassen kommt die Aufnahme als Sprachnachricht
  mit Funk-Kennzeichen bei allen Mitgliedern an (Ende-zu-Ende, auch über das Mesh). Wer live
  zugehört hat, bekommt sie still als gehört; wer offline war, telefonierte oder den Chat zu
  hatte, bekommt sie mit Benachrichtigung. Ältere Versionen sehen eine normale Sprachnachricht
- Empfang bei offenem Chat sofort; mit **„Im Hintergrund hören“** (je Chat) auch bei
  geschlossener App – die Verbindung bleibt dann offen (Vordergrunddienst mit
  Medienwiedergabe, „Anna spricht …“ als Benachrichtigung). Während eines Anrufs schweigt der Funk

## Notruf (SOS)

- **Standardmäßig aus** – einschalten unter Einstellungen > Notruf. Ausgeschaltet gibt es keinen
  Knopf, keine Verknüpfung und keine Notrufe von Fremden; Notrufe von Kontakten, die dich als
  Notfallkontakt gewählt haben, kommen trotzdem an
- **SOS-Knopf** oben auf der Startseite und als Verknüpfung am App-Symbol (lange drücken);
  gegen versehentliches Auslösen **3 Sekunden halten**, optional mit kurzem Text
- Geht mit Standort an die **Notfallkontakte** (Einstellungen > Notruf) – Ende-zu-Ende, auch
  über das Mesh und Mesh-Nodes, schlafende werden per Push geweckt – und **nur mit ausdrücklicher
  Zustimmung** an **alle Geräte in der Nähe**, auch Fremde: Sie reichen den Notruf über WLAN und
  Bluetooth weiter (Flutung mit eindeutiger ID, Hop-Grenze, Ratenbegrenzung, signiert)
- Der Standort wird alle paar Minuten aktualisiert (in Bewegung öfter), bis du beendest
- Empfänger: Vollbild auch über dem Sperrbildschirm, Alarmton auf eigenem Kanal (wiederholt sich
  bis zur Reaktion), Karte mit beiden Standorten, Entfernung und Richtung, **„Gesehen“** und
  **„Ich komme“** (auch direkt aus der Benachrichtigung), Navigation; du siehst, wer kommt
- Notrufe aus der Nähe anzeigen bzw. weiterreichen lässt sich abschalten; MeshUp Desktop zeigt
  eingehende Notrufe ebenfalls an

## Kontakte

- Hinzufügen per **QR-Code** (Kamera), **NFC** (Handys aneinanderhalten) oder
  **Einladungslink** über die Zwischenablage/Teilen; QR und NFC gelten als persönlich
  verifiziert
- Sicherheitsnummer (60 Ziffern) und Verifizieren per QR-Scan
- Profil mit Name, Info, **Profilbild und Banner mit Zuschneide-Editor**
- Profilbilder haben einen eigenen Zwischenspeicher (Fotos im Chat verdrängen sie nicht) und werden in wenigen Stufen
  geladen, die sich Chatliste, Sprachnachrichten und „Senden an …“ teilen. Solange ein Bild lädt, bleibt der Kreis leer –
  nicht erst die Initialen und dann das Foto; kommt die Datei später an, erscheint sie ohne neues Öffnen
- Kontaktanfragen von Unbekannten mit „Hinzufügen/Blockieren"
- **Kontaktanfrage aus einer Gruppe heraus:** Wer in einer MeshUp-Gruppe eine Erwähnung oder das Bild am Absender eines
  Mitglieds antippt, das kein gespeicherter Kontakt ist, bekommt ein Blatt mit Profilbild, Name, „Nicht in deinen
  Kontakten“ und „Kontaktanfrage senden“ (speichert den Kontakt und stellt sich vor wie beim Hinzufügen; danach „Kontaktanfrage
  an … gesendet“), „Nachricht schreiben“ und „Kontakt-Info“ – gespeicherte Kontakte öffnen wie bisher gleich die Kontakt-Info.
  Nie bei einem selbst, anonymen Mitgliedern, Blockierten, Kontakten in anderen Netzen und nie in einer Gruppe, in der man
  selbst als Pseudonym auftritt (die Anfrage käme vom echten Konto und verriete es). Der Empfänger liest „Anna hat dich über
  die Gruppe „Familie“ als Kontakt hinzugefügt“ – den Gruppennamen aus seiner eigenen Datenbank und nur, wenn er die Gruppe
  kennt und Anna dort Mitglied ist, sonst wie bisher „… hat dich als Kontakt hinzugefügt“ (`Payload.Profile.viaGroup`,
  ältere Versionen überlesen es; Regeln in `data/ContactRequests.kt`). Am Computer und im Browser ab Funktionsstufe 31 eine
  Karte an der Erwähnung bzw. am Absender mit denselben Aktionen, „Kontaktanfrage senden“ auch in der Info zum Mitglied;
  ältere Handys öffnen wie bisher gleich die Info
- **Abwesenheit** (Einstellungen > Erweitert > Abwesenheit): Zeitraum von – bis und auf Wunsch ein kurzer
  Text (höchstens 200 Zeichen). So lange steht bei den Kontakten im Einzelchat ein kleines Banner „Anna
  ist abwesend: 2. Jan., 14:00 – 5. Jan., 09:30“ mit dem Text darunter; es kommt und geht von selbst,
  auch am Computer und im Browser. Nur ein Hinweis: Nachrichten kommen an wie immer, automatisch
  geantwortet wird nicht. Sie geht an gespeicherte Kontakte und an alle, die das eigene Profil haben,
  nicht an Blockierte; neue Kontakte erfahren sie mit dem Profil (`Payload.Away`,
  `Payload.Profile.away`, `data/Away.kt`). Ohne Weckruf: Schlafende Geräte bekommen sie mit der nächsten
  Verbindung. Sie gilt auf allen eigenen Geräten. Kontakte in verbundenen Netzen sehen sie nicht, ältere
  Versionen überlesen sie. Eintragen, ändern und beenden geht auch am Computer und im Browser
  (Einstellungen > Abwesenheit, ab Stufe 69)
- **Kontakte aus dem Adressbuch finden (freiwillig):** Mit SIM-Karte fragt MeshUp einmal (bei
  der Einrichtung bzw. als Karte in der Chatliste), ob die eigene Nummer verknüpft werden soll –
  vorausgefüllt von der SIM, sonst von Hand, dazu optional eine E-Mail-Adresse. Unter
  Einstellungen > Konto > Telefonnummer und E-Mail ändern, entfernen oder „auffindbar“ abschalten.
  In „Neuer Chat“ zeigt „Kontakte aus deinem Adressbuch“ (nur auf Wunsch, mit Zugriff auf die
  Kontakte) alle, die eine dort gespeicherte Nummer oder Adresse verknüpft haben, mit dem Namen
  aus dem Adressbuch und „Anfrage senden“. Treffer sind unverifiziert; die Gegenseite sieht, dass
  die Anfrage über ihre Nummer kam, und entscheidet mit „Hinzufügen/Blockieren“

## Gruppen

- Admins, Mitglieder hinzufügen/entfernen, umbenennen, verlassen
- **Signierter Gruppenstand:** In neuen Gruppen signiert jeder Admin seine Änderungen; niemand ohne
  Admin-Rechte kann einem Mitglied oder Neuling eine falsche Gruppe unterschieben (Einzelheiten unter
  [So funktioniert es](so-funktioniert-es.md#gruppenstand)). Geht der letzte Admin, macht er vorher
  alle übrigen zu Admins
- **Gruppenbild und -banner** mit Zuschneide-Editor (Admins)
- **Beschreibung** und **„Nur Admins dürfen senden“** (Admins, Gruppeninfo): Mitglieder sehen dann statt der Eingabe „Nur
  Admins können Nachrichten senden“; Nachrichten anderer verwerfen neuere Versionen auch beim Empfang (Reaktionen und
  Umfrage-Stimmen bleiben erlaubt)
- **„Gruppenanrufe“ ein/aus** (Admins, Gruppeninfo, seit DB 56): Aus heißt, niemand startet in der Gruppe einen Gruppenanruf
  (auch Admins nicht) – kein Anrufknopf, eingehende klingeln nicht. In Ankündigungsgruppen ist es von Anfang an aus, „Nur Admins
  dürfen senden“ schaltet es mit aus (wieder einschalten geht); am Computer ab Stufe 56
- **Ohne Schreibrecht in Netz-Chats** (über die eigene Bridge, Bridge-Link 1.25): Wo das eigene Konto nicht schreiben darf –
  WhatsApp-Gruppen mit „nur Admins senden“, Ankündigungen und Kanäle, Signal, Telegram-Kanäle, Matrix-Räume mit hoher
  Schreibstufe oder Stummschaltung, Discord-Kanäle ohne Senderecht –, steht statt der Eingabe ein Hinweis: „Nur Admins können
  Nachrichten senden“, „Nur Admins und Moderatoren …“, bei Matrix „Schreiben erst ab Stufe … – du hast …“, sonst „Du darfst
  in diesem Chat nicht schreiben“. Alle Hinweise statt der Eingabe (auch blockiert, kein Mitglied mehr) stehen als Pille an
  der Stelle des Eingabefelds. Am Computer ab Funktionsstufe 49; Einzelheiten unter [netze.md](netze.md#schreibrechte)
- **Einladungen in WhatsApp-Gruppen als Karte** (Bridge-Link 1.28, DB 54): Bild der Gruppe, Name, „Einladung zur WhatsApp-Gruppe“,
  Text, Ablauf und „Beitreten“ – danach öffnet sich der Chat der Gruppe; abgelaufene und eigene Einladungen gesperrt. Unter
  Nachrichten mit einem Einladungslink (chat.whatsapp.com) steht „Gruppe beitreten“. Am Computer ab Funktionsstufe 52;
  Einzelheiten unter [netze.md](netze.md#communitys)
- Gruppen lassen sich zu einer **Community** bündeln, siehe [Communitys](#communitys)
- **Einladungslink/QR-Code** für die Gruppe, zurücksetzbar
- **Anonym beitreten:** eigenes Pseudonym-Schlüsselpaar nur für diese Gruppe — kein
  Profilbild, kein Banner, keine Tipp-Signale, nicht mit der echten Identität verknüpfbar
- **Moderation:** Entfernen (Kick) und Sperren (Ban); beim Sperren eines anonymen
  Mitglieds wird der Einladungslink automatisch erneuert, damit es nicht mit neuem
  Pseudonym wiederkommt; Abgelehnte bekommen eine Rückmeldung
- **Mitglieder suchen:** ab 15 Mitgliedern steht über der Liste der Gruppeninfo ein Suchfeld (Name und Kennung bzw.
  Nummer, ohne Groß/Klein und Akzente, live, Admins bleiben vorn; „Keine Mitglieder gefunden“) – in MeshUp- und
  Netz-Gruppen, in der App und am Computer (`util/MemberSearch.kt`, `membersearch.js`, gemeinsame Fälle)
- **Netz-Gruppen (WhatsApp, Matrix) verwalten** wie bei WhatsApp: Antippen bzw. langer Druck auf ein Mitglied →
  „Nachricht an …“, „Info anzeigen“, als Admin „Aus der Gruppe entfernen“ und in Matrix „Bannen“ (mit Grund); Rückfrage,
  Kreis am Mitglied, bis der neue Stand da ist, Fehler mit der Meldung der Bridge. „Mitglieder hinzufügen“ (Kontakte des
  Netzes bzw. per Nummer oder Kennung), sobald das Netz es erlaubt – in Matrix oft für alle. Gebannte mit „Entbannen“,
  Eingeladene mit „Zurückziehen“. Große Gruppen zeigen die Zahl aller Mitglieder und „… und 234 weitere“. Am Computer
  ab Funktionsstufe 22 (siehe netze.md, Bridge-Link 1.14)
- **Info zu einem Mitglied:** Antippen eines Mitglieds (als Admin im Menü „Info anzeigen“), seines Namens bzw. Bilds im
  Verlauf oder einer Erwähnung öffnet seine Kontakt-Info bzw. Netz-Info – in der App und am Computer bzw. im Browser
  (dort rechts neben dem Chat, ab Funktionsstufe 26, ohne dafür einen Chat anzulegen). Nicht zu anonymen Mitgliedern.
  Ist das Mitglied kein gespeicherter Kontakt, kommt im Verlauf erst „Kontaktanfrage senden“ (siehe
  [Kontakte](#kontakte))

## Communitys

Eine Community fasst Gruppen zu einem Thema zusammen, mit einer **Ankündigungsgruppe** für alle Mitglieder – wie bei
WhatsApp. MeshUp hat eigene Communitys ohne Server und zeigt die aus verbundenen Netzen (WhatsApp-Communities und
Matrix-Spaces über die eigene Bridge) mit denselben Bausteinen.

- **Reiter „Communitys“** unten zwischen „Aktuelles“ und „Anrufe“: oben offene Einladungen, darunter je Community eine Gruppe
  im Stil der Einstellungen – Kopf mit Bild (abgerundetes Quadrat), Name und „Community · N Gruppen“, „Ankündigungen“
  (Megafon, letzte Nachricht, Zeit, Ungelesene), bis zu drei beigetretene Gruppen und „Alle ansehen“; ohne Communitys eine
  kurze Erklärung. „Neue Community“ unten bzw. im Menü ⋮ – zuerst MeshUp, darunter Netze, die es können
- **Suchen und filtern:** oben ein Suchfeld (Name, Beschreibung, Namen der Gruppen – bei MeshUp-Communitys auch Gruppen, in
  denen man nicht ist) und ab zwei Communitys Chips „Alle“, „Ungelesen“ und – aus mehr als einer Quelle – „MeshUp“ und je Netz
  einer, jeweils mit der Zahl der Communitys mit Ungelesenem. Gesucht wird ohne Groß/Klein, Akzente und Umlaute („sud“ findet
  „Süd“, „strasse“ findet „Straße“ – so sucht jetzt auch die Chatliste nach Namen), Treffer sind hervorgehoben; passen Gruppen,
  zeigt die Karte genau diese statt der neuesten. Darunter „Nachrichten in Communitys“ (ab zwei Zeichen); nichts gefunden:
  „Filter zurücksetzen“. Aufgelöste MeshUp-Communitys stehen am Ende und zählen nicht als ungelesen. Ab acht Gruppen hat die
  Seite einer Community ein eigenes Suchfeld. Am Computer gleich (Esc leert die Suche, Strg+F springt hinein, der Chip bleibt
  gemerkt); nicht beigetretene Gruppen und die Nachrichtensuche nur in Communitys ab Funktionsstufe 57
- **Seite einer Community:** Bild (antippen zeigt es groß), Name, Beschreibung, „Mitglieder“ und „Gruppen in dieser
  Community“ – beigetretene und die übrigen mit Mitgliederzahl, „Beitreten“, wo das geht; nach dem Beitritt zu einer
  Community öffnet sich ihre Seite. Admins fügen Gruppen hinzu (neu bzw. eigene vorhandene), entfernen sie aus der Community
  und ändern unter „Community bearbeiten“ Name, Beschreibung und Bild
- **Nur Admins senden:** In den Ankündigungen schreiben nur Admins; alle anderen sehen statt der Eingabe „Nur Admins können
  Nachrichten senden“ und dürfen weiter reagieren und abstimmen. In jeder MeshUp-Gruppe lässt sich das in der Gruppeninfo
  einschalten (siehe [Gruppen](#gruppen)), in Netz-Chats gilt, was das Netz erlaubt ([Schreibrechte](netze.md#schreibrechte))
- **Keine Gruppenanrufe in Ankündigungen** (MeshUp): standardmäßig aus, Admins können sie in der Gruppeninfo einschalten
  ([Gruppen](#gruppen))
- **Reaktionen und Stimmen in Ankündigungen** (MeshUp): Mitglieder schicken ihre Reaktion bzw. Umfrage-Stimme nur an die
  Admins; der Verfasser verteilt einen Stand mit Zählern ohne Namen („N weitere Mitglieder“, bis zu einer Minute verzögert),
  Admins sehen weiter die Namen, die eigene Reaktion ist sofort da. Am Computer ebenso. Einzelheiten:
  [MeshUp-Communitys](communities-meshup.md#nur-admins-senden), [Grenzen](grenzen.md)
- **Kommentare in WhatsApp-Ankündigungsgruppen** (Bridge-Link 1.28, DB 54): In der Ankündigungsgruppe einer Community steht
  ohne Admin-Rechte in der Haupt-Timeline weiter „Nur Admins …“, im Thread einer Ankündigung aber die Eingabe – die Antwort kommt
  bei WhatsApp als Kommentar an. Am Computer ab Funktionsstufe 52
- **MeshUp-Communitys** ohne Server (seit DB 50): „Neue Community“ legt die Community samt Ankündigungsgruppe an; Admins
  erstellen Gruppen darin bzw. fügen eigene hinzu, bearbeiten Name, Beschreibung und Bild und laden per Link bzw. QR-Code
  ein. Mitglieder sehen alle Gruppen der Community (auch nicht beigetretene mit Mitgliederzahl) und treten per Anfrage bei;
  wer neu in eine Gruppe der Community kommt, kommt von selbst in die Ankündigungen. Wer Admin ist und welche Gruppen
  dazugehören, steht in einem von den Admins signierten Stand. „Community verlassen“ (auf Wunsch samt Gruppen; die
  Ankündigungen verlassen heißt ebenso); auf allen eigenen Geräten und am Computer ab Funktionsstufe 47. Vertrag:
  [MeshUp-Communitys](communities-meshup.md)
- **Communitys aus anderen Netzen** (über die eigene Bridge, Bridge-Link 1.23, `community.v1`, seit DB 49): WhatsApp-Communities
  und Matrix-Spaces stehen im selben Reiter; als Admin anlegen, Gruppen hinzufügen und lösen, „Nur Admins dürfen senden“ bzw.
  „… die Gruppeninfo ändern“ und Admins ernennen – angeboten wird nur, was das Netz kann (`caps.communityCmds`, Matrix-Spaces
  können weniger als WhatsApp). Einer Gruppe einer WhatsApp-Community beitreten geht über die Bridge nicht („am Handy in
  WhatsApp beitreten“). Am Computer ab Funktionsstufe 46. Vertrag: [communities.md](communities.md), Überblick unter
  [Netze](netze.md#communitys)
- **Mitglieder** (MeshUp, WhatsApp und Matrix-Spaces): „N Mitglieder“ auf der Seite der Community mit Admins und Moderatoren
  oben (Kennzeichen „Admin“ bzw. „Moderator“; Moderatoren gibt es nur bei Matrix), „Alle ansehen“ mit Suche, Antippen öffnet
  Nachricht bzw. Info; „Mitglieder einladen“ mit „Kontakte einladen“ (bei Netzen „Kontakte hinzufügen“) und „Einladungslink“
  (QR-Code, teilen, bei WhatsApp und MeshUp zurücksetzbar) – bei Netzen über die Bridge (Bridge-Link 1.26, DB 52), am Computer
  ab Funktionsstufe 50. Vertrag: [communities.md](communities.md#mitglieder-sehen-und-einladen-communitymembersv1),
  [MeshUp-Communitys](communities-meshup.md#mitglieder)
- **Einladungen als Anfrage** (MeshUp und Matrix-Spaces, seit DB 53): Wer eingeladen wird, sieht oben im Reiter
  „Communitys“ eine Karte „Einladung zu …“ (Bild, von wem, Mitglieder, Beschreibung bzw. Netz) mit „Annehmen“ und
  „Ablehnen“, dazu eine Benachrichtigung im Kanal „Einladungen“ (ebenfalls mit „Annehmen“ und „Ablehnen“) und am Computer
  dieselbe Karte (ab Funktionsstufe 51). MeshUp: „Kontakte einladen“ schickt Einladungen statt direkt hinzuzufügen,
  Eingeladene stehen mit „Eingeladen“ bzw. „Abgelehnt“ in der Mitgliederliste (zurückziehen möglich), Einladungen gelten
  30 Tage und gleichen sich über die eigenen Geräte ab; Matrix: Die Bridge nimmt Einladungen in Spaces nicht mehr still an
  (Bridge-Link 1.27). WhatsApp fügt ohne Zustimmung hinzu. Vertrag: [MeshUp-Communitys](communities-meshup.md#einladungen),
  [communities.md](communities.md#einladungen-in-spaces-spaceinvitev1)
- **Community löschen** (MeshUp, nur Admins, seit DB 55, am Computer ab Funktionsstufe 53): „Community löschen“ unten auf
  der Seite der Community, mit Rückfrage, was passiert – die Community wird für alle aufgelöst, die Ankündigungen enden (niemand schreibt mehr, der Verlauf bleibt), die Gruppen
  bleiben als normale Gruppen. Mitglieder sehen „Community wurde aufgelöst“ (Reiter, Seite, Ankündigungen) und nehmen sie mit
  „Aus der Liste entfernen“ heraus. Ältere Versionen sehen die Community ohne Gruppen weiter. Vertrag:
  [MeshUp-Communitys](communities-meshup.md#löschen)
- **Aus Community entfernen** (Admins, am Computer ab Funktionsstufe 53): im Blatt eines Mitglieds mit Rückfrage – MeshUp
  aus den Ankündigungen, auf Wunsch auch aus den Gruppen der Community, in denen man Admin ist, und mit Sperre; Matrix-Spaces aus dem Space (Stufe zum Entfernen,
  Bridge-Link 1.29); WhatsApp-Communities nicht (kein belastbarer Weg über die Bridge – Mitglieder dort aus den einzelnen
  Gruppen entfernen). Vertrag: [communities.md](communities.md#mitglieder-entfernen-bridge-link-129),
  [MeshUp-Communitys](communities-meshup.md#mitglieder-entfernen)
- **Bilder nicht beigetretener Gruppen** auf der Seite der Community: MeshUp als kleines Vorschaubild im Community-Stand, Matrix
  laut `/hierarchy` über die Bridge (Bridge-Link 1.29); WhatsApp zeigt den Platzhalter
- **Grenzen der MeshUp-Communitys:** höchstens 256 Mitglieder in der Ankündigungsgruppe und 50 Gruppen je Community – jede
  Nachricht geht einzeln verschlüsselt an jedes Mitglied (für gerade nicht erreichbare lädt die App denselben Inhalt per
  Sammel-Ablage nur einmal zum Mesh-Node hoch). Anonym beitreten geht nicht; Bilder nicht beigetretener Gruppen gibt es nur als kleines Vorschaubild, wenn ein
  Admin der Community das Bild kennt; Löschen ist endgültig und braucht keine Zustimmung der übrigen Admins
  ([alle Grenzen](communities-meshup.md#grenzen))

## Broadcast-Listen

- „Neuer Broadcast“ im Menü der Chatliste: bis 256 Kontakte (Suche, Zähler), Name automatisch
  „N Empfänger“, umbenennbar; Empfänger bearbeiten, Liste löschen – die Einzelchats bleiben
- Jede Nachricht geht einzeln als gewöhnliche Direktnachricht an jeden Empfänger: Sie sehen
  einander nicht, Antworten landen im Einzelchat, ältere Versionen merken nichts. Die Kopie steht
  mit kleinem Megafon auch im eigenen Einzelchat; Fotos und Sprachnachrichten liegen trotzdem nur
  einmal auf der Platte
- Text, Fotos, Videos, Dateien, Sprachnachrichten, Standort und „Einmal ansehen“; die Haken zeigen
  den Sammelstatus (den schwächsten), die Nachrichteninfo den Stand je Empfänger; Bearbeiten und
  „Für alle löschen“ wirken auf alle Kopien
- Wer dich nicht als Kontakt gespeichert hat, sieht die Nachricht wie eine von Unbekannten – mit
  „Hinzufügen/Blockieren“

## Datenschutz

- **Chats sperren** wie bei WhatsApp: langer Druck auf einen Chat → Menü → „Chat sperren“ bzw. der
  Schalter in Chat-, Gruppen-, Broadcast- und Netz-Info – bestätigt mit Fingerabdruck, Gesicht oder
  Displaysperre. Gesperrte Chats stehen nicht mehr in der Chatliste, sondern unter **„Gesperrte
  Chats“** ganz oben; der Eintrag öffnet sich erst nach dem Ausweisen, danach sind alle gesperrten
  Chats offen, bis man MeshUp verlässt (ein Abstecher in Galerie oder Kamera zählt nicht). Wer einen
  gesperrten Chat auf anderem Weg öffnet (Kontakte, Anrufliste, Erwähnung, Status), steht vor
  derselben Sperre; „Zuletzt verwendet“ zeigt ihn ab Android 13 nicht. In der Liste „Gesperrte
  Chats“: entsperren, stummschalten, löschen, „Jetzt sperren“ – und **„Gesperrte Chats
  ausblenden“** mit einem **Geheimcode**: Dann verschwindet auch der Eintrag, und nur der Code in
  der Suche der Chatliste führt hin. Gespeichert wird nur ein gesalzener PBKDF2-Hash, nur auf diesem
  Handy (nicht im Backup, nicht auf anderen eigenen Handys). Zu finden auch unter Einstellungen →
  Datenschutz → „Gesperrte Chats“
  - Gesperrte Chats verraten sich nicht: Benachrichtigungen nur „Neue Nachricht“ bzw. „3 neue
    Nachrichten“ ohne Absender, Inhalt, Bild und Antworten (Reaktionen gar nicht), nicht in der Zahl
    am Reiter „Chats“, nicht in App-Shortcuts, Teilen-Zielen von Android und Widgets (auf den
    Startbildschirm gezogene Shortcuts werden neutral und deaktiviert), nicht in der Suche über alle
    Chats, bei markierten Nachrichten und Live-Standorten, nicht unter „Zuletzt“ beim Teilen und
    Weiterleiten (dort erst nach „Gesperrte Chats zeigen“), in „Speicher verwalten“ nur als eine Zeile
    „Gesperrte Chats“ (einzeln nach dem Entsperren), nicht in der Benachrichtigung beim Vorbereiten bzw.
    Exportieren. „Chat exportieren“ fragt bei einem gesperrten Chat noch einmal nach Fingerabdruck bzw.
    PIN. Wie bei WhatsApp zeigt die **Anrufliste** Anrufe weiter mit Namen – die Chatsperre sperrt keine
    Anrufe
  - Gesperrt ist ein Chat auf allen eigenen Handys (Mehrgeräte-Abgleich); Backups nehmen die Sperre
    mit, den Geheimcode nicht – nach dem Wiederherstellen steht „Gesperrte Chats“ wieder oben.
    Verknüpfte Computer sehen gesperrte Chats gar nicht (ab Stufe 34 mit Hinweis)
- **Online und zuletzt online** wie bei WhatsApp (gegenseitig): „online" heißt App geöffnet
- Wer Profilbild/Banner und Info sieht: Alle, Meine Kontakte, Niemand – Änderungen wirken
  bei verbundenen Geräten sofort
- Lesebestätigungen und Tipp-Anzeige abschaltbar; wer mich zu Gruppen hinzufügen darf
- Unbekannte Anrufer stummschalten, blockierte Kontakte, laufende Live-Standorte
- **Blockieren** wie bei WhatsApp: Der Blockierte sieht kein Profilbild, keinen Banner, keine Info, nicht
  „online“ und kein „zuletzt online“ mehr – auch bei „Alle“. Verbundene Geräte löschen das Bisherige sofort,
  sonst kommt das eingeschränkte Profil übers Mesh nach; laufende Status verschwinden bei ihm, ein Live-Standort
  im Einzelchat endet. Danach verbindet sich die App nicht mehr mit seinen Geräten; auch der Mesh-Node verrät ihm
  nicht, ob man da ist (Tunnel erst nach Zusage, Ablehnen sieht aus wie „nicht da“). Seine Einzelnachrichten bleiben
  bei ihm bei einem Haken, Anrufe von ihm klingeln bei ihm einfach weiter. In gemeinsamen Gruppen sieht er weiter
  Namen und Nachrichten. Baut sein Handy in der Nähe selbst eine Verbindung auf (WLAN, Bluetooth), sieht er vor dem
  Trennen nur den Namen – die Info geht erst nach dem Erkennen hinaus und nur an wen sie sehen darf
- **Blockieren in anderen Netzen** (WhatsApp, Signal, Telegram, LinkedIn über die eigene Bridge, Bridge-Link 1.21): im
  Netz-Einzelchat über Menü bzw. Netz-Info, bei Telegram & Co. mit „Auch melden“; blockiert steht statt der Eingabe „Du hast
  … blockiert“. Der Stand gleicht sich mit dem Netz ab (auch am Handy dort blockiert). Am Computer ab Funktionsstufe 42.
  Dazu in „Neuer Chat“ die **Suche im Netz** (Telegram, LinkedIn, Discord): „Weitere Treffer in …“ unter den Kontakten
- Linkvorschauen und Kartenausschnitte (OpenStreetMap) einzeln abschaltbar
- Telefonnummer und E-Mail nur auf Wunsch: Sie bleiben auf dem Handy, der Mesh-Node bekommt nur
  langsame Prüfsummen (Argon2id); das Adressbuch wird nur gelesen, wenn man den Abgleich
  einschaltet, und Namen oder Nummern verlassen das Gerät nie

## Backup und Wiederherstellen

Zu finden unter Einstellungen > Chats > Chat-Backup.

- Es gibt keinen Server, der etwas aufhebt – darum ein **verschlüsseltes Backup** mit allem, was
  das Konto ausmacht: Schlüssel samt Pseudonymen, Kontakte, Gruppen, Chats (Schnappschuss der
  Datenbank), Einstellungen, Profilbilder, Fotos, Sprachnachrichten und Dateien; **Videos auf
  Wunsch nicht**, mit Größenhinweis
- **Von Hand** in eine selbst gewählte Datei (Speicherkarte, USB-Stick, Cloud-App – über das
  Speicherzugriffs-Framework von Android) oder **automatisch** täglich bzw. wöchentlich in einen
  gewählten Ordner; die neuesten N Backups bleiben, ältere dieses Kontos werden gelöscht.
  Fortschritt und Fehler als Benachrichtigung, „Jetzt sichern“ jederzeit
- **Backup-Passwort** mit Mindestanforderungen (10 Zeichen, nicht nur Ziffern, keine Folgen,
  Wiederholungen oder Allerweltswörter), Stärkeanzeige und „Passwort prüfen“. MeshUp speichert
  das Passwort nie – nur einen daraus abgeleiteten öffentlichen Schlüssel, mit dem sich Backups
  verschlüsseln, aber nicht öffnen lassen
- **Wiederherstellen** beim Einrichten („Aus Backup wiederherstellen“) oder in den
  Einstellungen (mit Warnung): Passwort prüfen, entschlüsseln, Datenbank, Dateien und Schlüssel
  in einem Schritt tauschen, neu starten – danach gleiche Kurz-ID, gleiche Kontakte und Chats.
  „Konto übertragen“ erzeugt Dateien im selben Format
- **Direkt aufs neue Handy umziehen** (Konto übertragen → „Auf neues Handy umziehen“, beim Einrichten „Vom alten
  Handy übertragen“): QR-Code scannen oder per sechsstelliger Zahl verbinden, über WLAN, einen eigenen Hotspot des
  neuen Handys oder Bluetooth; ohne Datei und Passwort. Das alte Handy setzt sich danach zurück
  ([Details](mehrgeraete.md#konto-auf-ein-neues-handy-umziehen))
- **Vor „Mit anderem Konto verknüpfen“** (Einstellungen → Konto: dieses Handy wird weiteres Gerät eines anderen
  Kontos, das bisherige verschwindet von hier) zeigt die Rückfrage den Stand des letzten Backups mit „Backup
  erstellen“ – ist dieses Handy das einzige Gerät des Kontos, ist es ohne Backup danach verloren
  ([Details](mehrgeraete.md#handy-mit-eigenem-konto-hinzufügen))

## Speicher verwalten

Zu finden unter Einstellungen > Speicher und Daten > Speicher verwalten – wie bei WhatsApp.

- **Belegung oben:** ein Balken mit den MeshUp-Medien, dem übrigen MeshUp (App, Datenbank, Cache),
  Apps und sonstigem und dem freien Platz des Geräts, darunter die Zahlen
- **Elemente prüfen und löschen:** „Größer als 5 MB“ und „Weitergeleitet“, darunter alle **Chats nach
  Größe** (mit Vorschau-, Link- und Kartenbildern). Antippen zeigt die Medien als Raster mit Größe
  (Videos mit Dauer), sortiert nach Neueste, Älteste oder Größte; Fotos und Videos öffnen die
  Lightbox, lange drücken bzw. bei laufender Auswahl antippen wählt aus („Alle auswählen“)
- **Löschen nur auf diesem Gerät** (mit Bestätigung und freigegebener Größe): Die Nachrichten bleiben.
  Ein Foto wird zum Platzhalter (wie nach einem Backup ohne die Datei); Videos, Dokumente und lange
  Sprachnachrichten gelten wieder als „nicht geladen“ – ihr Vorschaubild bleibt, Antippen lädt sie
  erneut von Geräten, die sie noch haben (P2P). Nie gelöscht: „Einmal ansehen“, Vorschauen vom
  Koppeln eines Zweitgeräts (die lädt es noch in voller Größe nach), eigene Dateien, die noch nicht
  zugestellt sind, Dateien eines Status, Kopien geplanter Nachrichten und alles, worauf außer den
  gewählten Nachrichten noch etwas zeigt (etwa Kopien einer Rundnachricht)
- **Zwischenspeicher** getrennt mit Größe und „Leeren“: Kartenkacheln, Profilbilder aus Netzen (holt
  die App wieder, sobald sie zu sehen sind), Vorschaubilder für den Computer und Benachrichtigungen,
  temporäre Dateien (entschlüsselte Kopien, Reste von Bearbeiten, Kamera, Aufnahmen, Weiterleiten
  und Hochladen, alte Exporte). Was gerade benutzt werden könnte, ist jünger und bleibt; Geteiltes,
  das noch gesendet wird, Koppeln und Nachladen der eigenen Geräte, Backups und Updates fasst die
  Seite nicht an
- **Feed** als eigener Posten: was die Medien der Beiträge belegen und wie viel davon zu Beiträgen
  anderer gehört. „Löschen“ entfernt die Beiträge anderer mit Fotos, Videos, GIFs oder Linkbildern von
  diesem Gerät (sie kommen nicht von selbst wieder); eigene Beiträge und die Kommentare darunter
  bleiben ([feeds.md](feeds.md#speicher-verwalten))
- **Schnell trotz vieler Medien:** gezählt wird im Hintergrund aus der Datenbank (Dateien mit ihrer
  Größe von dort), Fotos und Sprachnachrichten über gemerkte Dateigrößen – gemessen wird nur, was neu
  ist. Das letzte Ergebnis steht beim Öffnen sofort da

## Am Computer (MeshUp Desktop)

Download, Starten, Updates und das Protokoll zwischen Handy und Computer beschreibt
[desktop/README.md](../desktop/README.md). Was eine neuere App auf dem Handy braucht, steht mit ihrer Funktionsstufe
dabei (aktuell Stufe 69); mit älterer App ist es gesperrt und sagt warum.

- Electron-App unter [`desktop/`](../desktop/): Handy unter „Verknüpfte Geräte" per QR-Code
  koppeln, dann fast alles wie am Handy: schreiben, antworten, reagieren, bearbeiten, löschen,
  weiterleiten; **Fotos, Videos und Dateien senden** (auswählen, hineinziehen oder **mit Strg+V
  aus der Zwischenablage einfügen**), Bilder kopieren und speichern, Videos abspielen;
  Sprachnachrichten aufnehmen, Umfragen, Gruppen, Broadcast-Listen (anlegen, schreiben,
  Empfänger verwalten), Suche, Chatinfo, Nachrichteninfo (Leiste rechts, wie in der App, mit
  Zustellweg und dem Grund, warum eine Nachricht noch unterwegs ist – die Uhr an der Blase führt hin), Status
  ansehen, liken, speichern und posten,
  Nachrichten markieren (Stern) und die markierten ansehen (Hauptmenü bzw. Chatinfo),
  Nachrichten anpinnen und lösen (Leiste oben im Chat); „Einmal ansehen“ erscheint nur als
  Platzhalter „Auf dem Handy öffnen“ – das Medium verlässt das Handy nicht; senden lässt es sich aus der
  Sendeansicht (die Eins in der Bildunterschrift, ab Funktionsstufe 48 des Handys); Nachrichten planen
  (Rechtsklick auf Senden) und die geplanten bearbeiten, löschen oder sofort senden – auch Fotos,
  Videos und Dateien (Rechtsklick auf Senden im Sendedialog, ab Funktionsstufe 30 des Handys; in
  der Liste mit Vorschaubild, bearbeiten lassen sich Zeitpunkt und Bildunterschriften)
- **Chatliste wie in der App** (Funktionsstufe 44): Filter-Chips mit Zahlen und je Netz, „Archiviert“ oben mit eigener
  Ansicht, „Archivieren“ bzw. „Aus dem Archiv holen“ im Menü zum Chat (⌄ bzw. Rechtsklick) mit „Rückgängig“, „+“ als Menü
  (Neuer Chat, Gruppe, Broadcast). **Vorschau eines Chats:** kurz mit der Maus auf Profilbild, Name oder letzter Nachricht
  verweilen zeigt die letzten Nachrichten neben der Zeile, ohne den Chat zu öffnen oder als gelesen zu markieren, darunter
  „Chat öffnen“ (am Touchscreen langes Drücken aufs Bild); Uhrzeit, Zähler und ⌄ lösen sie nicht aus
- **Eigene Listen** (Funktionsstufe 45) wie in der App: Chips nach „Gruppen“, „+“ öffnet „Neue Liste erstellen“ in der
  Seitenleiste (Gruppenstil der Einstellungen, Emoji-Auswahl, Farbwahl, „Personen oder Gruppen hinzufügen“), Rechtsklick
  bzw. langes Drücken auf eine Liste: „Liste bearbeiten“, „Nach links“/„Nach rechts“ (ab Funktionsstufe 53, Reihenfolge der
  Chips auf allen eigenen Geräten) und „Liste löschen“, im Menü zum Chat (⌄ bzw. Rechtsklick, auch im Archiv) „Zu Liste
  hinzufügen“ mit Häkchen. Die gewählte Liste merkt sich der Computer wie die übrigen Filter. Gespeichert wird auf dem
  Handy; gesperrte Chats bleiben in ihren Listen, ohne dass der Computer sie sieht. Mit einer älteren App auf dem Handy:
  keine Listen-Chips, „+“ gesperrt mit Hinweis
- **Alle Filter-Chips ordnen** (ab Funktionsstufe 54 des Handys): die Chips in der Reihenfolge vom Handy – „Alle“ vorn,
  dann „Ungelesen“, „Favoriten“, „Gruppen“ und die Listen gemischt, ausgeblendete nicht. „Nach links“/„Nach rechts“ am
  Rechtsklick-Menü jedes dieser Chips (auch mit nur einer Liste), an „Ungelesen“/„Favoriten“/„Gruppen“ dazu „Ausblenden“;
  ausgeblendete blendet das Menü der übrigen eingebauten bzw. von „Alle“ wieder ein. War ein ausgeblendeter Filter
  gewählt, gilt „Alle“. Ab Funktionsstufe 55 gehören die Netz-Chips dazu: an ihrem Platz vom Handy, mit „Nach
  links“/„Nach rechts“ und „Ausblenden“ (nur der Chip – die Chats bleiben unter „Alle“, Hinweis mit „Rückgängig“). Mit
  einer Handy-App der Stufe 54 stehen die Netze fest hinten, mit Stufe 53 lassen sich nur die Listen untereinander ordnen
- **Communitys** in der Leiste links nach „Anrufe“ (Netz-Communitys ab Funktionsstufe 46, MeshUp-Communitys ab 47):
  Übersicht und Seite einer Community wie in der App, das Bild per Klick groß; Admins legen an, fügen Gruppen hinzu bzw.
  entfernen sie und bearbeiten Name, Beschreibung und Bild. Mitglieder sehen und einladen ab Stufe 50, Einladungen als
  Karte oben in der Leiste mit „Annehmen“/„Ablehnen“ und Zähler am Symbol ab Stufe 51, Community löschen, Mitglieder aus
  der Community entfernen und Bilder nicht beigetretener Gruppen ab Stufe 53 (siehe [Communitys](#communitys)).
  Reaktionen und Stimmen anderer in MeshUp-Ankündigungen zeigt er wie die App als „N weitere Mitglieder“
- **Ohne Schreibrecht** (Funktionsstufe 49): In Netz-Chats, in denen das eigene Konto nicht schreiben darf, und in Gruppen,
  in denen nur Admins senden, steht statt der Eingabe derselbe Hinweis wie in der App; in WhatsApp-Ankündigungsgruppen im
  Thread einer Ankündigung die Eingabe für Kommentare (Funktionsstufe 52)
- **WhatsApp-Einladungen und Einmal-Ansichten** (Funktionsstufe 52): Einladungen in Gruppen als Karte mit „Beitreten“,
  „Gruppe beitreten“ unter Einladungslinks, Einmal-Ansichten aus WhatsApp als „Nur am Handy in WhatsApp zu öffnen“
- **Status per Ziehen & Ablegen:** Fotos und Videos auf die Status-Übersicht ziehen („Fotos oder Videos hier ablegen für
  einen neuen Status“) öffnet dieselbe Ansicht wie „Fotos & Videos“ – mehrere werden je ein eigener Status; andere Dateien
  nicht. Ein offener Chat daneben nimmt Dateien weiter selbst an
- **Gesperrte Chats** gibt es am Computer nicht: Das Handy lässt sie aus Chatliste, Suche,
  Benachrichtigungen, markierten Nachrichten, Live-Standorten und Weiterleiten heraus (für jeden
  Computer); ab Funktionsstufe 34 steht über der Chatliste „Gesperrte Chats sind nur auf dem Handy
  sichtbar“ – nicht, wenn sie am Handy ausgeblendet sind. Ein offener Chat, der gesperrt wird, schließt sich
- **Aufbau wie WhatsApp Web:** Leiste links mit Chats, Status, Anrufe, Communitys, Einstellungen und Profil (im
  Browser am Handy unten), Ladebildschirm beim Start, Farben und Schrift (Roboto) wie die App, am Computer eine
  eigene Titelleiste im Design, Auswahlfelder (etwa das Netz bei „Neue Community“) als Liste im Stil der Menüs statt der
  Systemliste – hell wie dunkel lesbar, Tastatur wie gewohnt; **Einstellungen** (Design System/Hell/Dunkel als eigener Punkt oben, Benachrichtigungen mit bzw. ohne
  Vorschau, verknüpftes Handy, Tastaturkürzel), **eigenes Profil bearbeiten** (Name, Info, Profilbild),
  **Anrufliste** wie in der App und **Medien, Links und Doks** in der Kontakt- bzw. Gruppeninfo;
  **Neuer Chat** auch mit Kontakten aus WhatsApp; Fotos vor dem Senden **zuschneiden und drehen**, Videos mit eigenem Player und **Video-Editor
  zum Zuschneiden** (Abschnitt wählen), Status über ein
  Menü wie bei WhatsApp Web, mit Video und **Status-Datenschutz**; Foto- und Video-Status im **Status-Editor wie in der
  App** mit Text, Emojis, Stickern, Fotos, Zeichnen, Wetter und Musik (siehe [Status](#status-stories))
- **Videos direkt im Chat** wie bei Telegram am Computer: Klick aufs Vorschaubild spielt in der
  Blase ab, mit eigener Leiste (Play/Pause, Spulen, Zeit, Ton, Vollbild – läuft in der
  Vollbildansicht an derselben Stelle weiter). Noch nicht geladene Videos streamen vom Handy:
  Ladekreis mit Fortschritt, Wiedergabe sobald die ersten Stücke da sind, Spulen holt die Stelle
  vor, abbrechen jederzeit. Immer nur ein Video mit Ton, Wegscrollen hält an, kurze Videos ohne Ton
  laufen wie GIFs stumm in Schleife; Leertaste spielt bzw. hält an, Escape verlässt das Vollbild
- **Anrufe am Computer:** Sprach- und Videoanrufe annehmen und selbst anrufen, Gruppenanrufe
  als Sprach- oder Videoanruf starten (Auswahl, wer angerufen wird) und laufenden beitreten –
  im Gruppen-Video ein Raster mit Kachel je Teilnehmer –, den **Bildschirm teilen** (ganzer
  Bildschirm oder ein Fenster, unter Wayland über die Auswahl des Systems), stumm, Kamera an/aus,
  das Gerät mitten im Anruf wechseln (Handy ↔ Computer), im Sprachanruf zu Video wechseln bzw. eine
  Anfrage annehmen oder ablehnen (Funktionsstufe 32, siehe Anrufe). Der Anruf läuft im Handy; der Computer
  ist Mikrofon, Lautsprecher, Kamera und Bildschirm
- **Audiogeräte am Computer und im Browser** (Einstellungen → Audio): Mikrofon und Wiedergabegerät (Lautsprecher,
  Kopfhörer) wählen – gilt für Sprachnachrichten, Anrufe samt Klingeln und Freizeichen, Videos, Videonotizen, Musik und
  Status; mit „Mikrofon testen“ (Pegel) und „Testton abspielen“. Fehlt das gewählte Gerät, nimmt MeshUp das
  Standardgerät und wechselt zurück, sobald es wieder da ist – im Anruf auch mittendrin
  ([Details](../desktop/README.md))
- **Notrufe am Computer:** Hinweisfenster mit Name, Text, Herkunft und Standort, dazu
  Systembenachrichtigung und Blinken – „Gesehen“ und „Ich komme“ antworten über das Handy
- **Symbol im Infobereich** (Windows, Linux) mit Punkt bei Ungelesenen; Schließen lässt MeshUp
  im Hintergrund weiterlaufen
- **Beim Anmelden starten** (Windows, Linux, macOS), Standard an: MeshUp startet im Infobereich –
  nur das Symbol erscheint, Benachrichtigungen kommen trotzdem; abschaltbar unter Einstellungen → Allgemein
- Kein Server: Das Handy verbindet sich im selben Netz (WLAN/VPN) Noise-verschlüsselt mit
  dem Computer und findet ihn per mDNS wieder; die Chats bleiben auf dem Handy
- **Verbindung, die hält:** Lebenszeichen in beide Richtungen – schläft das Handy, zeigt der
  Computer das binnen 20 bis 45 s („Handy schläft – verbinde neu …“); App öffnen, Bildschirm an
  oder Netzwechsel verbinden in wenigen Sekunden neu (alle Adressen gleichzeitig). Solange der
  Computer erreichbar ist, hält ein Vordergrunddienst die Verbindung, auch im Standby und ohne
  Änderung an der Akku-Optimierung („Mit Computer verbunden“, kurz „Verbindet mit …“, dann ehrlich
  „Computer … nicht erreichbar · zuletzt 14:52“). Im Standby bleibt das Handy genau so lange wach,
  wie am Computer etwas passiert (Anfrage, neue Nachricht, neu verbinden) – Antworten kommen nicht
  erst mit dem nächsten Lebenszeichen an, und ein Browser-Tab im Hintergrund fällt nicht mehr aus
  der Verbindung. Mit Push schläft das Handy, sobald der Computer
  weg ist – kommt er wieder, weckt er es. Kennt er die aktuelle Push-Adresse noch nicht, sagt
  „Verknüpfte Geräte“, wie er sie bekommt; ohne Push
  sucht der Dienst immer seltener, höchstens einen Tag lang. Am Computer gelesene Chats verschwinden
  aus den Benachrichtigungen des Handys
- **Klare Hinweise:** veraltete App auf dem Handy (mit Link zur Nightly, gesperrte Knöpfe statt
  „Unbekannte Anfrage“); ein Computer, der inzwischen mit einem anderen Handy gekoppelt ist
  („Entfernen“, kein Dauerversuch mehr); am Computer „Ein anderes Handy versucht sich zu
  verbinden“ mit „Neu koppeln“ ([Details](../desktop/README.md#verbindung-zum-handy))
- **Im Browser ohne Installation:** dieselbe Oberfläche unter `https://meshup.3xd.eu/web/` (wie WhatsApp
  Web, als App installierbar). Das Handy verbindet sich durch einen Tunnel über den Mesh-Node,
  Ende-zu-Ende-verschlüsselt wie im lokalen Netz; Schlüssel nicht exportierbar im Browser, nur ein Tab,
  Anrufe in Chromium-Browsern, „Abmelden“ löscht alles ([Details](../desktop/README.md#meshup-im-browser))
- Nightly als AppImage (Linux), Installer (Windows) und dmg für Mac (Apple Silicon und Intel), die sich selbst
  aktualisieren. Am Mac mit der eigenen Titelleiste rund um die Ampelknöpfe und einem einfarbigen Symbol in der
  Menüleiste (Zahl der Ungelesenen daneben) – gebaut auf dem eigenen Mac-Runner ([Details](../desktop/README.md#macos))

## Netz

- Tab „In der Nähe": verbundene Geräte, Transportstatus und **Mesh-Weiterleitung** – Antippen
  erklärt, warum das Handy verschlüsselte Nachrichten anderer aufbewahrt und weiterreicht (lesen
  kann sie niemand, gelöscht werden sie, sobald sie angekommen oder abgelaufen sind), wie viel
  Platz sie belegen dürfen (mit Weg in die Einstellungen) und welche **eigenen Nachrichten noch
  unterwegs** sind: je Chat Anzahl, seit wann, Ablauf (Umschläge gelten 14 Tage) und der
  wahrscheinliche Grund. „Mesh-Weiterleitung“ und „weiterreichen“ heißt es für das Mesh,
  „Weiterleiten“ bleibt das Weiterleiten an einen anderen Chat
- **Warum noch nicht zugestellt?** Die Uhr an einer eigenen Nachricht antippen (langes Drücken
  wählt weiter aus): Ein Blatt nennt den Grund, den die App aus dem ableitet, was sie weiß –
  „Verbunden über WLAN – wird gerade zugestellt“, „Ben wurde vor 3 Min. per Push geweckt – kommt
  an, sobald sich das Handy meldet“, „Ben ist nicht per Push weckbar – kommt an, sobald Ben
  MeshUp öffnet oder ein anderes Gerät sie mitbringt“, „Kein Internet – wartet auf ein Gerät in
  der Nähe“, Mesh-Node aus bzw. nicht erreichbar, „Im Postfach des Mesh-Nodes von Ben abgelegt –
  kommt an, sobald sich das Handy dort meldet“. Dieselben Gründe stehen je Empfänger in der
  Nachrichteninfo (auch am Computer); die Dienst-Benachrichtigung führt bei „Nachrichten für
  andere“ zur Erklärung
- **Postfach auf dem Mesh-Node** (Einstellungen > Verbindungen, Standard an): Ist ein Kontakt gerade
  nicht verbunden, legt MeshUp seine Nachrichten nach einer Sekunde verschlüsselt im Postfach des
  Mesh-Nodes ab, an dem sein Handy hängt (sein Node oder als Gast); das zählt als ✓ wie „an ein
  Gerät übergeben“ – die Uhr steht also nur noch ohne Internet, ohne Mesh-Node oder bei Kontakten
  ohne Postfach länger. Der Node weckt ihn, er holt beim
  Verbinden ab, und der Node löscht sofort; ✓✓ kommt mit seiner Zustellmeldung. Gilt für Text,
  Fotos, Sprachnachrichten und Steuernachrichten in Einzelchats und Gruppen (je Gerät des Empfängers
  ein Umschlag, nie doppelt zugestellt), nicht für Status und große Dateien. Umgekehrt holt MeshUp
  beim Verbinden mit dem eigenen Node und nach einem Weckruf ab, was für einen selbst dort liegt.
  Kontakte bekommen dafür im Profil ein Ablage-Token nur für sie; blockierte nicht mehr. Der Node
  sieht keine Inhalte und speichert keine Absender, nur Größe und Zeitpunkt unter einer
  Postfach-Kennung (und die eigene Push-Adresse, um zu wecken) – Einzelheiten unter
  [meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md#postfach)
- **Mesh-Nodes** (Standard `mesh-node1.3xd.eu`): Kontakte über das Internet erreichen, wenn
  WLAN und Bluetooth nicht reichen. Der Node vermittelt nur Tunnel zwischen zwei Geräten,
  darin läuft die normale Noise-Verbindung; er sieht keine Inhalte. Gespeichert wird nur das
  freiwillige Verzeichnis (Prüfsummen von Telefonnummern bzw. E-Mail-Adressen, siehe
  [meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md#verzeichnis-kontakte-finden)) und – wo der Betreiber es
  anbietet – das Postfach (verschlüsselte Umschläge bis zur Abholung). Eigene Nodes lassen sich
  eintragen, der Server liegt unter [meshup_node](https://git.3dns.eu/dom1nic/meshup_node). Kontakte mit einem anderen Node bleiben
  erreichbar: Die Apps nennen einander ihre Nodes (QR-Code, Profil, Gruppen), und wo es keinen
  gemeinsamen gibt, verbindet sich MeshUp bei Bedarf kurz als Gast mit dem Node des Kontakts
  („Nodes von Kontakten nutzen“, abschaltbar – der fremde Node sieht dabei die IP-Adresse)
- **Proxy** (Einstellungen > Verbindungen > Proxy, je Gerät, nicht im Backup): SOCKS5 oder HTTP,
  wahlweise mit Nutzername und Passwort; ein Link wie `socks5://nutzer:passwort@host:port` füllt
  alle Felder. Darüber geht alles, was die App ins Internet schickt – Mesh-Nodes (auch die von
  Kontakten), Netze über ihr Gateway samt Anmeldeseite, Linkvorschauen, Karten, App-Updates und
  Weckrufe. Den Namen des Ziels löst der Proxy auf (kein DNS am Gerät, `.onion` geht über Tor –
  Orbot: SOCKS5, 127.0.0.1, Port 9050). Ist der Proxy nicht erreichbar, geht nichts direkt
  („Proxy nicht erreichbar“). Direkt bleiben WLAN, Bluetooth, der Computer im selben Netz und
  Nodes mit lokaler IP-Adresse; Push über die ntfy-App bzw. Google und Links im Browser liegen
  außerhalb von MeshUp. „Verbindung testen“ prüft den Weg zum Node, bevor man einschaltet. Am
  Computer gibt es dieselbe Seite ([desktop/README.md](../desktop/README.md)), für Node und
  Gateway die Option `--proxy` ([meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md)), für die Bridges `proxy:`
  in ihrer Config
- **Netzwechsel in Sekunden:** Schaltet die Gegenseite WLAN oder Bluetooth ab, prüft MeshUp die
  alte Verbindung kurz per Ping und übernimmt den Tunnel über den Mesh-Node; nach einem
  Wechsel ins Mobilfunknetz verbindet sich die App sofort neu mit dem Node
- **Push und Hintergrund:** Im Hintergrund schläft MeshUp und wird bei Bedarf per UnifiedPush oder
  Firebase Cloud Messaging geweckt; ohne Push hält ein Vordergrunddienst die Verbindung. Die beiden
  Schalter, die Dienst-Benachrichtigung und die Akku-Optimierung stehen unter
  [Push und Hintergrund](push-und-hintergrund.md)
- Feste Adressen (host:port) für Netze ohne Gerätesuche, z. B. VPN/Tailscale/WireGuard

## Musik und KI-Assistent

Beides ist freiwillig, aus und unter Einstellungen > Erweitert zu finden. Man trägt die Adresse des Servers (die von 3DNS steht
schon da) und ein API-Token ein; „Verbindung testen“ sagt, ob beides stimmt. Adresse und Token bleiben auf
diesem Gerät (das Token mit dem Schlüssel des Android Keystore verschlüsselt), nicht im Backup und nicht
auf den anderen eigenen Geräten. Nur https; Weiterleitungen folgt die App nicht, damit das Token nie an
einen anderen Server geht. Ist ein Proxy eingeschaltet, gehen die Anfragen darüber.

- **3DNS Music:** Musik im Status, siehe [Status](#status-stories)
- **KI-Assistent:** antwortet in Chats, in denen man ihn einschaltet (Zeile „KI-Assistent“ in der Info von
  Kontakt, Gruppe oder Netz-Chat) – auch in WhatsApp, Signal, Matrix und den anderen verbundenen Netzen.
  Server ist 3DNS LLM (`https://llm.3dns.eu/v1`, voreingetragen) oder jeder mit OpenAI-Schnittstelle (`/v1/chat/completions`)
  - **Nur auf Zuruf:** Jemand im Chat schreibt „@ki“ (auch „@ai“, „@llm“) oder antwortet auf eine
    Nachricht des Assistenten, auch mit einer Sprachnachricht. Das gilt auch für eigene Nachrichten, auch vom Computer
  - **Auf jede Nachricht:** nur in Einzelchats. Kommen mehrere kurz nacheinander, gibt es eine Antwort;
    schreibt man selbst, bevor er fertig ist, schweigt er. Über dem Chat steht dann ein Hinweis
  - Antworten kommen vom eigenen Konto und beginnen immer mit 🤖. Auf so gekennzeichnete Nachrichten
    antwortet er nie, damit sich zwei Assistenten nicht endlos schreiben; höchstens 20 Antworten je Chat
    und Stunde. Auf Nachrichten, die älter als 15 Minuten sind oder vor dem Einschalten kamen, antwortet
    er nicht
  - Ans Modell gehen die letzten 24 Nachrichten des Chats bzw. Threads mit Namen, nichts zum einmaligen Ansehen, dazu feste
    Regeln (keine Zusagen, nicht als Mensch ausgeben) und eigene Anweisungen. Antwortet jemand auf eine Nachricht, steht sie als
    Zitat dabei. „Websuche erlauben“ nutzt die öffentlichen Werkzeuge eines 3DNS-LLM-Servers
  - **Bilder ansehen** (an, abschaltbar): Wer ihn nach einem Bild fragt – als Antwort darauf, in der Bildunterschrift oder kurz
    danach – bekommt eine Antwort dazu. Auf ein Bild ohne Text antwortet er nie. Höchstens drei Bilder je Antwort, verkleinert auf
    1280 Pixel und ohne Kameradaten; Sticker und Einmal-Fotos nie. Versteht das Modell keine Bilder, antwortet er ohne sie
  - **Sprachnachrichten:** Ist „Sprachnachrichten in Text“ an (siehe unten), antwortet er auch auf Gesprochenes. Er wandelt die
    Aufnahme erst um und antwortet dann mit Text; bei Stille oder Musik schweigt er. Lange Aufnahmen, die noch nicht geladen sind,
    lädt er dafür. Fragt ihn jemand nach einer Sprachnachricht, hört er sich die zitierte und die neuesten davor an, höchstens drei
    je Antwort. Nicht auf Sprachnachrichten von vor dem Einschalten, weitergeleitete, zum einmaligen Anhören und Funksprüche, die
    schon live zu hören waren. Ein gesprochenes „KI“ erkennt er nicht als Zuruf
  - **Nachdenken (Effort):** Automatisch, Aus, Niedrig, Mittel, Hoch, Sehr hoch (`reasoning_effort`); bei den hohen Stufen wartet die
    App länger auf die Antwort
  - Nicht in anonymen Gruppen, Broadcast-Listen, Communitys, Kanälen und ohne Schreibrecht. Er läuft nur auf
    dem Hauptgerät; im Hintergrund hält eine laufende Antwort die App wach (`integrations/`)
- **Sprachnachrichten in Text** (unter KI-Assistent, aus): Sprachnachrichten bekommen den Knopf „In Text umwandeln“. Erst beim Antippen
  – oder wenn der Assistent in diesem Chat darauf antwortet – geht die Aufnahme an den Server (`/v1/audio/transcriptions`); der Text
  steht dann in der Blase, lässt sich kopieren, bleibt auf diesem Gerät und verschwindet mit der Nachricht. Nicht für
  Einmal-Sprachnachrichten
- **Nachrichten vorlesen** (unter KI-Assistent, aus): Nachricht gedrückt halten, ⋮ → „Vorlesen“ (`/v1/audio/speech`). Lange Texte kommen in
  Stücken, damit es bald losgeht; Emojis und Formatierungszeichen fallen weg. Oben im Chat steht eine Leiste zum Beenden, die Stimme
  wählt man aus der Liste des Servers. Beides geht auch mit ausgeschaltetem Assistenten und auf jedem Gerät
- **Am Computer und im Browser** (Einstellungen > KI-Assistent, ab Stufe 69): dieselben Schalter, Modell, Anweisungen, Nachdenken und
  Stimme, der Modus je Chat in der Info samt Hinweis über dem Chat, „In Text umwandeln“ und „Vorlesen“ im Menü einer Nachricht. Mit dem
  KI-Server spricht immer das Handy: Adresse und Token trägt man nur dort ein, der Computer erfährt sie nicht, auch nicht aus
  Fehlermeldungen (`desktop/DesktopAssistant.kt`, `desktop/src/renderer/assistant.js`)

## Sprache

- Englisch und Deutsch, nach Systemsprache oder pro App („App-Sprache" in den Einstellungen)

## Updates

- **Update in der App:** MeshUp sieht beim Öffnen (höchstens alle 15 Minuten, im Hintergrund
  alle 6 Stunden) nach einer neueren Nightly, fragt bei jedem Öffnen „Update verfügbar (0.1.x)“
  und zeigt es oben in der Chatliste – im Hintergrund gestartet als Benachrichtigung mit
  „Aktualisieren“. „In 6 Std. erinnern“ bzw. „Später“ setzt Hinweis und Karte 6 Stunden aus.
  Die APK lädt mit welliger Fortschrittsanzeige, wird per SHA-256, Paketname, Version und
  Signatur geprüft und installiert; Chats und Einstellungen bleiben erhalten
- **Automatisch installieren** (Standard an): neue Versionen lädt MeshUp im WLAN selbst und
  installiert sie, sobald die App im Hintergrund ist und kein Anruf läuft – ab Android 12 ohne
  Rückfrage, wenn MeshUp schon Installationsquelle ist, sonst nach Bestätigung durch Android
- Abgefragt wird nur die feste Release-Adresse, ohne Kennungen; „Automatisch nach Updates
  suchen“, „Updates automatisch installieren“ und „Nach Updates suchen“ unter Einstellungen > Hilfe
