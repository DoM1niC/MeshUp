# MeshUp

Serverloser Peer-to-Peer-Messenger für Android im Stil von WhatsApp (Akzentfarbe: 3DNS-Blau).
Kein Server,
kein Konto, keine Telefonnummer nötig: Geräte finden sich über WLAN und Bluetooth LE,
Nachrichten reisen Ende-zu-Ende-verschlüsselt direkt oder über andere MeshUp-Geräte
(Mesh, Store-and-forward) zum Empfänger. Wer möchte, verknüpft seine Telefonnummer oder
E-Mail-Adresse, damit Freunde ihn aus ihrem Adressbuch finden – beim Mesh-Node landen davon nur
Prüfsummen.

## Funktionen

**Chats**
- Einzel- und Gruppenchats, Antworten (wischen), Löschen für mich/alle, Kopieren
- Häkchen wie gewohnt: 🕓 wartet · ✓ an ein Gerät übergeben · ✓✓ zugestellt · blaue ✓✓ gelesen
- **Nachrichteninfo** wie bei WhatsApp: die Nachricht als Blase auf dem Chat-Hintergrund, darunter
  „Gelesen“ und „Zugestellt“ mit Zeitpunkt („vor 53 Minuten“), bei Sprachnachrichten „Abgespielt“,
  bei „Einmal ansehen“ „Geöffnet“; in Gruppen je Mitglied („Gelesen von“, „Zugestellt an“, „Noch
  nicht zugestellt“). „Abgespielt“ meldet der Empfänger nur mit Lesebestätigungen. Dazu der
  **Zustellweg** je Empfänger mit Symbol: „über WLAN“, „über Bluetooth“, „über Mesh-Node
  (Internet)“, „über feste Adresse“ oder „über andere Geräte weitergereicht (2 Stationen), zuletzt
  über Bluetooth“ – wem das Handy den Umschlag direkt übergeben hat, weiß es selbst; kam er
  weitergereicht an, meldet der Empfänger Weg und Stationen verschlüsselt zurück (ältere Versionen
  nicht – dann gilt die eigene Angabe, ohne beides steht nichts da)
- Tipp-Anzeige, Ungelesen-Trenner, Datums-Chips, Entwürfe, Anheften, Stummschalten, Favoriten;
  beim Scrollen schwebt oben das Datum der obersten Nachricht (wie bei Element X, auch am Computer)
- Nachrichten aus 1–3 Emojis erscheinen groß ohne Blase; in Gruppen Profilbilder neben den
  Nachrichten; Links auch ohne „https://" („3dns.eu")
- **Reaktionen** (👍 ❤️ 😂 😮 😢 🙏 und mehr) per langem Druck – die Leiste schwebt wie bei WhatsApp
  direkt über der Nachricht bzw. dem Album –, mit Übersicht, wer wie reagiert hat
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
  mehrere Chats („Weitergeleitet"); Dateien gehen als dasselbe P2P-Manifest weiter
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
  Art. Ältere Versionen bekommen statt des Mediums nur den Hinweis, MeshUp zu aktualisieren
- **Geplante Nachrichten:** langer Druck auf Senden → „Senden planen“, Tag und Uhrzeit im
  Material-3-Wähler; über dem Eingabefeld die geplanten des Chats (bearbeiten, löschen, sofort
  senden). Zum Zeitpunkt geht die Nachricht ganz normal raus – ist niemand erreichbar, wartet sie
  im Postausgang. Gesendet wird per AlarmManager, auch nach einem Neustart des Geräts: pünktlich mit
  „Wecker und Erinnerungen“ (SCHEDULE_EXACT_ALARM, die App fragt danach), sonst mit einem
  10-Minuten-Fenster; bei geöffneter App höchstens 30 Sekunden später
- **Linkvorschau:** der Absender lädt Titel, Beschreibung und Bild der Seite und schickt
  sie mit — Empfänger rufen die Seite nie selbst ab
- **Selbstlöschende Nachrichten** (24 Stunden, 7 oder 90 Tage) je Chat, Standard für neue Chats
- Fotos (Niedrig/Mittel/Hoch) mit Bildunterschrift, Vollbild mit Zoom, **EXIF-Details**
  (Kamera, Belichtung, Aufnahmezeit, ggf. Aufnahmeort); komprimierte Fotos tragen nur
  unbedenkliche Kameradaten, nie Standort oder Seriennummern
- **Alben:** bis zu 30 Fotos und Videos auf einmal auswählen, im Sendedialog durchblättern,
  entfernen oder ergänzen, je Teil eine eigene Bildunterschrift; im Chat als Raster wie bei
  WhatsApp (ab vier Teilen 2×2 mit „+N"), langes Drücken wählt das ganze Album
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
- Sprachnachrichten (Opus): halten zum Aufnehmen, links wischen zum Abbrechen, nach oben
  zum Einrasten; mitlaufende Wellenform beim Aufnehmen, 1×/1,5×/2×, automatisches Weiterspielen
- **Wellenform aus dem echten Signal** (Spitzen je 50 ms, Pegel in dB, Rauschboden abgezogen,
  64 Balken): Stille bleibt flach, leise und laute Stellen unterscheidbar; fließender Fortschritt,
  Antippen und Ziehen spult. Fehlt sie (ältere Versionen) oder ist sie im alten Format, rechnet
  die App sie aus der Tondatei nach (`audio/VoiceWaveform.kt`, am Computer `voicewave.js`)
- **Ohrhörer-Modus:** Handy ans Ohr → Näherungssensor schaltet Bildschirm aus und die
  Wiedergabe springt eine Sekunde zurück auf die Hörmuschel
- **Medien-Benachrichtigung** für Sprachnachrichten und Musik: anhalten, weiter und spulen – auch
  auf dem Sperrbildschirm und über Kopfhörer-Tasten; die Wiedergabe läuft beim Verlassen weiter
- **Benachrichtigungen wie bei WhatsApp:** je Chat genau eine mit Name, rundem Profilbild und
  den neuen Nachrichten (ab Android 11 als Unterhaltung), Antworten und „Als gelesen markieren“
  direkt darin; eine Zusammenfassung erst, wenn mehrere Chats offen sind

**Teilen, Shortcuts und Widgets**
- **An MeshUp teilen:** Text und Links, Fotos, Videos, Audio und beliebige Dateien aus anderen
  Apps (bis zu 30 auf einmal). „Senden an …“ zeigt, was geteilt wird, darunter „Mein Status“,
  die letzten Chats, Gruppen, Broadcast-Listen und Kontakte – mit Suche und Mehrfachauswahl. Ein Chat: der
  gewohnte Sendedialog mit Vorschau, Bildunterschrift und Qualitätswahl, Text landet im
  Eingabefeld, Dateien mit Bestätigung. Mehrere Chats: alles auf einmal im Hintergrund;
  Videos und Dateien werden dabei nur einmal vorbereitet und gehen mit demselben P2P-Manifest
  an alle. Geteilte Dateien kopiert MeshUp sofort in den eigenen Cache – das Leserecht der
  teilenden App endet, bevor im Hintergrund gesendet ist
- **Direct Share:** die letzten Chats stehen direkt im Teilen-Menü von Android, die Auswahl
  führt gleich in den Chat; eigener Eintrag **„Als Status teilen“** für Fotos, Videos und Text
  (mehrere nacheinander im Status-Editor)
- **Aus MeshUp teilen:** Texte, Fotos, Sprachnachrichten, fertig geladene Dateien und Videos,
  Kontakte und Termine (als .vcf bzw. .ics) sowie Standorte (als OpenStreetMap-Link) über das Teilen-Menü von Android – im
  Nachrichtenmenü, in der Lightbox und unter „Medien, Links und Doks“
- **App-Shortcuts:** langes Drücken aufs App-Symbol zeigt die letzten Chats mit rundem
  Profilbild; Nachrichten-Benachrichtigungen erscheinen als Unterhaltung
- **Widgets** im Stil der Google-Widgets (ab Android 12 in den Farben des Hintergrundbilds,
  davor in der Akzentfarbe): rund mit dem Profilbild eines Chats und Ungelesen-Plakette (ohne
  Auswahl das MeshUp-Symbol mit der Zahl ungelesener Chats), als Karte mit den letzten Chats
  und den Schnellknöpfen „Neuer Chat“ und „Status“, als Kontakt-Reihe mit Status-Ringen.
  Sie aktualisieren sich bei neuen Nachrichten, beim Lesen und bei neuen Profilbildern oder
  Status; „Vorschau in Widgets anzeigen“ lässt sich abschalten
- Pseudonym-Chats und blockierte Kontakte erscheinen nie in Shortcuts, Direct Share oder Widgets

**Status (Stories)**
- Fotos, Videos (bis 30 Sekunden, 720p) und Textstatus mit Hintergrundfarben und Schriften,
  24 Stunden sichtbar; Tab „Aktuelles" mit Ringen um die Profilbilder
- **Textstatus-Größe:** zwei Finger irgendwo auf der Fläche machen die Schrift (samt Emojis)
  größer oder kleiner, so weit der Text auf die Fläche passt; der Betrachter zeigt genau diese
  Größe (bei weniger Platz kleiner statt abgeschnitten), ältere Versionen ihre automatische
- Editor: Text und Emojis verschieben, zoomen, drehen und auf den Papierkorb ziehen – **wie bei
  Instagram** reicht ein Finger auf der Ebene, der zweite darf irgendwo liegen (beide daneben:
  die zuletzt berührte Ebene); kleine Ebenen mit großzügiger Trefferfläche, leichtes Einrasten
  mit Hilfslinien in der Mitte und bei 0°/90°, Schriftgröße beim Schreiben per Regler. Zeichnen
  mit Farben, Bildunterschrift – beim Senden genau wie in der Vorschau ins Foto bzw. ins Video
  eingebrannt
- Betrachter mit Balken, Tippen vor/zurück, Halten zum Anhalten; Antworten landen mit
  Status-Zitat im Chat, bei eigenen Status die Aufrufe
- **Tipp auf das Status-Zitat** einer Antwort öffnet den Status genau dort – in beide Richtungen,
  eigene mit Aufrufen und Likes, auch von stummgeschalteten Kontakten; zurück geht es in den Chat.
  Ist er abgelaufen oder gelöscht, steht im Zitat „Status nicht mehr verfügbar“
- **Gefällt mir:** Herz neben „Antworten“ – antippen liked (rot, springt kurz auf), nochmal
  nimmt es zurück; geht auch offline und wird nachgeschickt. Bei eigenen Status stehen in den
  Aufrufen rote Herzen bei allen, denen er gefällt, oben die Zahl der Likes neben der der
  Aufrufe – ohne eigene Benachrichtigung. Jede Änderung ist ein neuer „angesehen“-Umschlag mit
  späterem Zeitpunkt, die letzte gewinnt; ältere Versionen zählen ein Like als Aufruf
- **Stummschalten** einzelner Kontakte (langes Drücken in der Liste, ⋮ im Betrachter oder
  Schalter in der Kontaktinfo): Ihre Status stehen eingeklappt unter „Stummgeschaltet“ ganz
  unten, laufen nicht automatisch nach den anderen und zählen nicht zum Punkt am Tab; in der
  Chatliste und im Widget bekommen sie wie bei WhatsApp keinen Ring ums Profilbild. Ansehen,
  Aufrufe und Likes gehen weiter; rein lokal, der Kontakt erfährt nichts
- Wer den Status sieht: Meine Kontakte, außer …, nur teilen mit …; Videos kommen P2P in Blöcken
- Neue Kontakte sehen auch laufende Status von vor dem Hinzufügen (mit ihrer Restlaufzeit);
  gelöschte oder blockierte Kontakte verschwinden aus „Aktuelles"

**Große Dateien & Videos (P2P)**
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

**Standort**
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

**Anrufe**
- Sprachanrufe direkt über die verschlüsselte Verbindung (16-kHz-ADPCM, ~8 KB/s) – auch
  über Mesh-Nodes; schlafende Kontakte werden vorher per Push geweckt
- **Videoanrufe:** H.264 über dieselbe Verbindung (WLAN ≈ 640×480 bei 800 kbit/s, über
  Mesh-Nodes weniger, über Bluetooth nur Ton); eigenes Bild klein und verschiebbar, Kamera
  an/aus und wechseln, die Bitrate passt sich an; Rückfall auf Software-Codecs
- **Übersteht Netzwechsel und Funklöcher:** Die Anrufverbindung wird sekündlich geprüft;
  WLAN → Mobilfunk wechselt in rund einer Sekunde auf den Mesh-Node, nach einem Funkloch geht
  es sofort weiter. Bis zu 45 s „Verbindung wird wiederhergestellt“ mit leisem Piepen, danach
  gleichen beide Seiten verpasste Signale ab (aufgelegt, angenommen); zurück im selben WLAN
  wieder direkt. Bei wackligem Mobilfunk wächst der Jitterpuffer (60–320 ms) und schrumpft
  wieder, Verzögerung baut er in Sprechpausen ab
- **Gruppenanrufe** (Ton, bis 8 Teilnehmer): Jeder schickt seinen Ton direkt an jeden, jedes
  Gerät mischt selbst – kein Server dazwischen. Auswahl, wer angerufen wird; wer das Klingeln
  verpasst, tritt über „Gruppenanruf läuft · Beitreten“ im Gruppenchat später bei; ein Ring zeigt,
  wer gerade spricht; abgelehnt, besetzt, aufgelegt und Verbindungsabrisse je Teilnehmer
- **Gruppen-Videoanrufe** (bis 4 Teilnehmer): jedes Bild direkt an jeden, Raster mit einer Kachel
  je Teilnehmer; ein Profil für alle (480×360 bzw. 320×240 über Mesh-Nodes), der langsamste Weg
  entscheidet
- **Bildschirm teilen** im Video- und Gruppen-Videoanruf: läuft weiter, wenn man die App wechselt;
  die anderen sehen den Bildschirm ganz statt beschnitten
- Ausgabe: Hörmuschel, Lautsprecher, Bluetooth-Headset (SCO/LE Audio, Hörgeräte), Kabel/USB;
  ein Headset übernimmt beim Verbinden automatisch, beim Trennen geht es zurück
- Näherungssensor schaltet beim Telefonieren am Ohr den Bildschirm aus
- Anruf-Benachrichtigung mit Vollbild auf dem Sperrbildschirm, Anrufliste, verpasste Anrufe
- **Mehrere Geräte (Vorschau):** Es klingelt auf allen Handys und Tablets eines Kontos, schlafende
  werden je Gerät geweckt; wer zuerst annimmt, telefoniert, die anderen verstummen („Auf anderem
  Gerät angenommen“). Ablehnen auf einem Gerät beendet den Anruf überall, und telefoniert ein
  Gerät, ist das ganze Konto besetzt. Im Gruppenanruf (auch Video) tritt je Konto ein Gerät bei.
  Angerufene sehen immer das Konto, nie ein einzelnes Gerät; die Anrufliste stimmt auf allen
  Geräten (mit Dauer, zum Zurückrufen). Ältere App-Versionen kennen Zweitgeräte nicht – sie
  erreichen das Konto wie bisher über das Hauptgerät, und von einem Zweitgerät aus sagt die App,
  dass man sie vom Hauptgerät anruft

**Funkgerät (Push-to-Talk)**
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

**Notruf (SOS)**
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

**Kontakte**
- Hinzufügen per **QR-Code** (Kamera), **NFC** (Handys aneinanderhalten) oder
  **Einladungslink** über die Zwischenablage/Teilen; QR und NFC gelten als persönlich
  verifiziert
- Sicherheitsnummer (60 Ziffern) und Verifizieren per QR-Scan
- Profil mit Name, Info, **Profilbild und Banner mit Zuschneide-Editor**
- Kontaktanfragen von Unbekannten mit „Hinzufügen/Blockieren"
- **Kontakte aus dem Adressbuch finden (freiwillig):** Mit SIM-Karte fragt MeshUp einmal (bei
  der Einrichtung bzw. als Karte in der Chatliste), ob die eigene Nummer verknüpft werden soll –
  vorausgefüllt von der SIM, sonst von Hand, dazu optional eine E-Mail-Adresse. Unter
  Einstellungen > Konto > Telefonnummer und E-Mail ändern, entfernen oder „auffindbar“ abschalten.
  In „Neuer Chat“ zeigt „Kontakte aus deinem Adressbuch“ (nur auf Wunsch, mit Zugriff auf die
  Kontakte) alle, die eine dort gespeicherte Nummer oder Adresse verknüpft haben, mit dem Namen
  aus dem Adressbuch und „Anfrage senden“. Treffer sind unverifiziert; die Gegenseite sieht, dass
  die Anfrage über ihre Nummer kam, und entscheidet mit „Hinzufügen/Blockieren“

**Gruppen**
- Admins, Mitglieder hinzufügen/entfernen, umbenennen, verlassen
- **Gruppenbild und -banner** mit Zuschneide-Editor (Admins)
- **Einladungslink/QR-Code** für die Gruppe, zurücksetzbar
- **Anonym beitreten:** eigenes Pseudonym-Schlüsselpaar nur für diese Gruppe — kein
  Profilbild, kein Banner, keine Tipp-Signale, nicht mit der echten Identität verknüpfbar
- **Moderation:** Entfernen (Kick) und Sperren (Ban); beim Sperren eines anonymen
  Mitglieds wird der Einladungslink automatisch erneuert, damit es nicht mit neuem
  Pseudonym wiederkommt; Abgelehnte bekommen eine Rückmeldung

**Broadcast-Listen**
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

**Datenschutz**
- **Online und zuletzt online** wie bei WhatsApp (gegenseitig): „online" heißt App geöffnet
- Wer Profilbild/Banner und Info sieht: Alle, Meine Kontakte, Niemand – Änderungen wirken
  bei verbundenen Geräten sofort
- Lesebestätigungen und Tipp-Anzeige abschaltbar; wer mich zu Gruppen hinzufügen darf
- Unbekannte Anrufer stummschalten, blockierte Kontakte, laufende Live-Standorte
- Linkvorschauen und Kartenausschnitte (OpenStreetMap) einzeln abschaltbar
- Telefonnummer und E-Mail nur auf Wunsch: Sie bleiben auf dem Handy, der Mesh-Node bekommt nur
  langsame Prüfsummen (Argon2id); das Adressbuch wird nur gelesen, wenn man den Abgleich
  einschaltet, und Namen oder Nummern verlassen das Gerät nie

**Backup & Wiederherstellen** (Einstellungen > Chats > Chat-Backup)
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

**Am Computer (MeshUp Desktop)**
- Electron-App unter [`desktop/`](desktop/): Handy unter „Verknüpfte Geräte" per QR-Code
  koppeln, dann fast alles wie am Handy: schreiben, antworten, reagieren, bearbeiten, löschen,
  weiterleiten; **Fotos, Videos und Dateien senden** (auswählen, hineinziehen oder **mit Strg+V
  aus der Zwischenablage einfügen**), Bilder kopieren und speichern, Videos abspielen;
  Sprachnachrichten aufnehmen, Umfragen, Gruppen, Broadcast-Listen (anlegen, schreiben,
  Empfänger verwalten), Suche, Chatinfo, Nachrichteninfo (Leiste rechts, wie in der App, mit
  Zustellweg und dem Grund, warum eine Nachricht noch unterwegs ist – die Uhr an der Blase führt hin), Status
  ansehen, liken und posten,
  Nachrichten markieren (Stern) und die markierten ansehen (Hauptmenü bzw. Chatinfo),
  Nachrichten anpinnen und lösen (Leiste oben im Chat); „Einmal ansehen“ erscheint nur als
  Platzhalter „Auf dem Handy öffnen“ – das Medium verlässt das Handy nicht; Nachrichten planen
  (Rechtsklick auf Senden) und die geplanten bearbeiten, löschen oder sofort senden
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
  das Gerät mitten im Anruf wechseln (Handy ↔ Computer). Der Anruf läuft im Handy; der Computer
  ist Mikrofon, Lautsprecher, Kamera und Bildschirm
- **Notrufe am Computer:** Hinweisfenster mit Name, Text, Herkunft und Standort, dazu
  Systembenachrichtigung und Blinken – „Gesehen“ und „Ich komme“ antworten über das Handy
- **Symbol im Infobereich** (Windows, Linux) mit Punkt bei Ungelesenen; Schließen lässt MeshUp
  im Hintergrund weiterlaufen
- Kein Server: Das Handy verbindet sich im selben Netz (WLAN/VPN) Noise-verschlüsselt mit
  dem Computer und findet ihn per mDNS wieder; die Chats bleiben auf dem Handy
- **Verbindung, die hält:** Lebenszeichen in beide Richtungen – schläft das Handy, zeigt der
  Computer das binnen 20 bis 45 s („Handy schläft – verbinde neu …“); App öffnen, Bildschirm an
  oder Netzwechsel verbinden in wenigen Sekunden neu (alle Adressen gleichzeitig). Solange der
  Computer erreichbar ist, hält ein Vordergrunddienst die Verbindung, auch im Standby und ohne
  Änderung an der Akku-Optimierung („Mit Computer verbunden“, kurz „Verbindet mit …“, dann ehrlich
  „Computer … nicht erreichbar · zuletzt 14:52“). Mit Push schläft das Handy, wenn der Computer über
  10 Minuten weg ist – kommt er wieder, weckt er es; ohne Push bleibt der Dienst und sucht immer
  seltener. Am Computer gelesene Chats verschwinden aus den Benachrichtigungen des Handys
- **Klare Hinweise:** veraltete App auf dem Handy (mit Link zur Nightly, gesperrte Knöpfe statt
  „Unbekannte Anfrage“); ein Computer, der inzwischen mit einem anderen Handy gekoppelt ist
  („Entfernen“, kein Dauerversuch mehr); am Computer „Ein anderes Handy versucht sich zu
  verbinden“ mit „Neu koppeln“ ([Details](desktop/README.md#verbindung-zum-handy))
- Nightly als AppImage (Linux) und Installer (Windows), die sich selbst aktualisieren

**Netz**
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
  der Nähe“, Mesh-Node aus bzw. nicht erreichbar. Der Mesh-Node bewahrt nichts auf, er vermittelt
  nur Tunnel zwischen Geräten, die gerade online sind. Dieselben Gründe stehen je Empfänger in der
  Nachrichteninfo (auch am Computer); die Dienst-Benachrichtigung führt bei „Nachrichten für
  andere“ zur Erklärung
- **Mesh-Nodes** (Standard `mesh-node1.3xd.eu`): Kontakte über das Internet erreichen, wenn
  WLAN und Bluetooth nicht reichen. Der Node vermittelt nur Tunnel zwischen zwei Geräten,
  darin läuft die normale Noise-Verbindung; er sieht keine Inhalte. Gespeichert wird nur das
  freiwillige Verzeichnis (Prüfsummen von Telefonnummern bzw. E-Mail-Adressen, siehe
  [relay/README.md](relay/README.md#verzeichnis-kontakte-finden)). Eigene Nodes lassen sich
  eintragen, der Server liegt unter [`relay/`](relay/)
- **Netzwechsel in Sekunden:** Schaltet die Gegenseite WLAN oder Bluetooth ab, prüft MeshUp die
  alte Verbindung kurz per Ping und übernimmt den Tunnel über den Mesh-Node; nach einem
  Wechsel ins Mobilfunknetz verbindet sich die App sofort neu mit dem Node
- **Push statt Dauer-Dienst** (UnifiedPush, z. B. mit der App ntfy und dem Server
  `https://push-gateway.messenger.3dns.eu`): Im Hintergrund schläft MeshUp; wer einem
  schlafenden Kontakt schreibt oder ihn anruft, schickt an dessen Push-Adresse einen
  inhaltslosen Weckruf, das Gerät verbindet sich kurz und holt alles ab. Ohne ntfy auf Wunsch
  über **Firebase Cloud Messaging** (Einwilligung in der Einrichtung bzw. per Karte in der
  Chatliste, abschaltbar; nur mit Google-Play-Diensten oder microG – ohne läuft MeshUp wie
  bisher). Ohne Internet oder Mesh-Node weckt kein Push: dann läuft der Vordergrunddienst ganz
  normal weiter, bis beides 45 s stabil da ist. Ganz ohne Push läuft wie bisher ein
  Vordergrunddienst; Anrufe und Live-Standort behalten ihren eigenen Dienst
  ([Einrichtung FCM](#push-über-firebase-cloud-messaging))
- **Zwei unabhängige Schalter** (Einstellungen > Verbindungen): „Dauerhaft verbunden“ ist der
  Vordergrunddienst (ohne Push immer, mit Push nur ohne Internet bzw. Mesh-Node), „Per Push
  wecken“ verteilt die Push-Adresse und weckt auch ohne ihn – dann gibt es ohne Netz keinen
  Dauer-Dienst, nur einen Hinweis. Beides aus: im Hintergrund nichts
- **Dienst-Benachrichtigung ab Android 13 unnötig:** Android zeigt den laufenden Dienst unter
  „Aktive Apps“ in den Schnelleinstellungen; die Benachrichtigung ist ruhig, wegwischbar und
  mit einem Tipp ausschaltbar („Ausblenden“ bzw. Einstellungen > Verbindungen) – von selbst
  ausblenden darf eine App sie nicht. Ist „Dauerhaft verbunden“ an, aber die Akku-Optimierung
  wieder aktiv, sagt die Benachrichtigung das (eigener Kanal, „Akku-Optimierung ausschalten“),
  und beim nächsten Öffnen fragt MeshUp einmal nach: ausschalten (System-Dialog), stattdessen
  Push oder später
- Feste Adressen (host:port) für Netze ohne Gerätesuche, z. B. VPN/Tailscale/WireGuard

**Sprache**
- Englisch und Deutsch, nach Systemsprache oder pro App („App-Sprache" in den Einstellungen)

**Updates**
- **Update in der App:** MeshUp sieht beim Start (höchstens alle 6 Stunden) nach einer neueren
  Nightly und zeigt oben in der Chatliste „Update verfügbar (0.1.x)“ – im Hintergrund
  gestartet als Benachrichtigung mit „Aktualisieren“. Die APK lädt mit welliger
  Fortschrittsanzeige, wird per SHA-256, Paketname, Version und Signatur geprüft und nach
  Bestätigung durch Android installiert; Chats und Einstellungen bleiben erhalten
- Abgefragt wird nur die feste Release-Adresse, ohne Kennungen; „Automatisch nach Updates
  suchen“ und „Nach Updates suchen“ unter Einstellungen > Hilfe

## Download

📦 **Aktuelle Nightly:** [meshup-nightly.apk](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-nightly.apk)
💻 **Am Computer (Nightly):** [Linux – AppImage](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-x86_64.AppImage) · [Windows – Installer](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-setup.exe), aktualisieren sich selbst ([mehr](desktop/README.md#download-nightly))
🗂 **Alle Releases:** [git.3dns.eu/dom1nic/meshup/releases](https://git.3dns.eu/dom1nic/meshup/releases)

Nightlies werden automatisch nach jedem Push auf `main` gebaut (vorher laufen die
Unit-Tests), sind mit dem Release-Keystore signiert und ersetzen eine bestehende
Installation in-place. Jeder Build bekommt als Versionscode seine Bauzeit (Minuten seit
1.1.2024) und heißt `nightly-JJJJMMTT-HHMM` – so ist jede Nightly eine neue, höhere Version,
die die App (und App-Stores) als Update erkennen. Installationen von `0.1.0` (vor dem
Update in der App) einmal von Hand aktualisieren. Ein Debug-Build hat eine andere Signatur
und muss vorher deinstalliert werden.

## So funktioniert es

| Schicht | Umsetzung |
|---|---|
| Identität | X25519-Schlüsselpaar, privater Schlüssel per Android-Keystore (AES-GCM) verschlüsselt |
| Verbindung | Noise_XX_25519_ChaChaPoly_SHA256 über jeden Bytestrom; beide Seiten authentifiziert |
| Nachrichten | Umschläge mit Noise_X an den Empfängerschlüssel; Weiterleitende sehen nur ID, Empfänger-Tag, Quittungs-Hash, Ablaufzeit; Inhalt auf 128 Byte aufgefüllt |
| Zustellung | Quittungsgeheimnis (aus dem DH des Umschlags) beweist Zustellung; Weiterleitende verwerfen den Umschlag erst nach gültiger Quittung |
| Mesh | Inventar-Abgleich (INV/WANT/ENV), Quittungen (DONE) laufen durchs Netz zurück; Umschläge 14 Tage gültig, max. 12 Sprünge, Weiterleitungs-Speicher begrenzt; kam ein Umschlag weitergereicht an, meldet der Empfänger den Weg (Inhalt `route`: Umschlag-ID, letzte Strecke, Sprünge im Kopf) – der Absender zieht den zufälligen Startwert ab |
| WLAN | mDNS/DNS-SD `_meshup._tcp` + TCP (Port 47474) |
| Bluetooth | BLE-Advertising (Service-UUID + Kurz-ID + PSM) und unsichere L2CAP-Kanäle (ab Android 10) |
| Dateien | ChaCha20-Poly1305 je Block, SHA-256 je verschlüsseltem Block im Manifest; Manifest geht per Umschlag |
| Mesh-Node | Steuerverbindung mit Noise_XX (Port 47480); Erreichbarkeit nur bei gegenseitigem Beobachten; Tunnel per Einmal-Token, darin die normale Geräteverbindung |
| Verzeichnis | Nummer (E.164) bzw. E-Mail als Argon2id-Prüfsumme (8 MiB, 2 Durchläufe, festes Salz `MeshUp-directory/v1`), an den angemeldeten Schlüssel gebunden; wer zuerst einträgt, behält die Kennung, solange er erneuert (30 Tage); der Node speichert nur HMACs mit eigenem Geheimnis und begrenzt Abfragen je Schlüssel und Adresse |
| Push | Adresse (UnifiedPush bzw. `https://mesh-node1.3xd.eu/fcm/<FCM-Token>`) nur im verschlüsselten Profil an Kontakte; Weckruf ohne Inhalt und Absender (bei FCM eine Daten-Nachricht `{t:"wake"}` über den Mesh-Node); danach Verbindung über WLAN, Bluetooth oder Mesh-Node |
| Backup | Argon2id (64 MiB, 3 Durchläufe, Salz je Passwort) → X25519-Backup-Schlüssel; je Datei ephemerer X25519-Schlüssel, HKDF-SHA256 → Kopf- und Datenschlüssel; Kopf mit HMAC-SHA256, Inhalt (ZIP) in Stücken zu 64 KiB mit ChaCha20-Poly1305, Zähler-Nonce, letztes Stück markiert – falsches Passwort, Manipulation, Vertauschen und Abschneiden fallen auf. Format in `backup/BackupFormat.kt` |
| Funkgerät | Frames RADIO_SIGNAL (TALK/END, Vorrang wie Anruf-Signale) und RADIO_AUDIO (`txId \| seq \| ADPCM`, Vorrang wie Anrufton) über direkte Verbindungen; danach die Aufnahme als Opus-Sprachnachricht mit Funk-Kennzeichen |
| Notruf | An Notfallkontakte als Inhalt `sos` im Umschlag; an Geräte in der Nähe als Frame SOS: Stand mit ID und Zähler, mit dem Identitätsschlüssel per XEdDSA signiert (nur die Hop-Zahl nicht), höchstens 8 Sprünge, je Verbindung und je Absender begrenzt |
| Mehrgeräte (Vorschau) | Konto = bisheriger Schlüssel, jedes weitere Gerät hat einen eigenen; das Konto beglaubigt sie in einer signierten, versionierten Geräteliste (XEdDSA, Zustimmung jedes Geräts, Widerrufe dauerhaft), die nur Kontakte bekommen. Koppeln: Das neue Gerät zeigt einen QR-Code (Geräteschlüssel, Geheimnis, Adressen), das Hauptgerät verbindet sich über WLAN, Bluetooth oder Mesh-Node (Frames PAIR/PAIR_DATA) und schickt Profil, Kontakte, Gruppen und Verlauf wie ein Backup, aber an den Geräteschlüssel verschlüsselt und ohne Kontoschlüssel – Texte und Vorschaubilder oder auch Fotos und Sprachnachrichten in voller Größe (Größe je Auswahl vorher, in voller Größe nur über WLAN oder Bluetooth; Videos und Dateien lädt das neue Gerät per P2P). Bricht die Übertragung ab, setzt ein neuer Versuch hinter dem letzten geprüften Block fort (SHA-256 je Block, Teilstand an Schnappschuss und Konto gebunden, nach 48 Stunden neu); Fotos lassen sich später vom Hauptgerät nachladen (FETCH); was das Hauptgerät selbst nicht hat, bleibt über einen Neustart „nicht verfügbar“ (erneuter Versuch nach drei Tagen bzw. bei einem anderen Hauptgerät). Was ab dem Schnappschuss am Hauptgerät ankommt oder entsteht (Nachrichten, Reaktionen, Bearbeiten, Löschen, Gruppenstand, Lesestand, Kontakte, Einstellungen), bekommt das neue Gerät nachgeliefert: Abgleich und Brücke gehen schon während der Kopplung an das Gerät, das gerade gekoppelt wird; dessen Umschläge hält es bis zum Neustart als Zweitgerät zurück, weitergereichte Nachrichten kommen dann ohne Benachrichtigung. Laufende Status (eigene und von Kontakten) gehen dabei mit, der Zeitpunkt des Schnappschusses bleibt auf beiden Geräten gespeichert. Ein Vordergrunddienst („dataSync“) hält Koppeln, Nachladen und Abgleich auf beiden Seiten am Laufen, auch wenn die App im Hintergrund liegt. Lückenfüller (Frame `GAP`, nur zwischen eigenen Geräten): Bei jeder Verbindung – direkt vollständig, über den Mesh-Node nur Text – vergleichen beide je Chat und Tag Anzahl und Prüfsumme der Nachrichten samt Zustand (90 bzw. 30 Tage, gesendet laut Absender), liefern Fehlendes gezielt nach (gedeckelt je Runde, höchstens alle sechs Stunden, die erste Runde nach dem Koppeln sofort, von Hand unter Verknüpfte Geräte), gleichen gelöscht, bearbeitet, gelesen, abgespielt und Häkchen nach vorn an und tauschen die logischen Uhren von Kontakten, Chats, Gruppenstand und Broadcast-Listen (nie anonyme Gruppen), Einstellungen und Profil, wo sie abweichen. Nachgeliefertes behält seine Zeit und seinen Lesestand und benachrichtigt nie; „für mich gelöscht“ und geleerte Chats bleiben es. Zweitgeräte senden in der Absender-Hülle `mdd` samt Liste. Nachrichten auf allen Geräten: Wer die Liste kennt, versiegelt je Gerät einen eigenen Umschlag (✓ an irgendein Gerät, ✓✓ von einem geöffnet, blau auf einem gelesen); die eigenen Geräte gleichen Nachrichten, Bearbeiten, Löschen, Reaktionen, Stimmen, Anpinnen und Gruppenstand über `own` ab (logische Uhr: die letzte Änderung gewinnt). Was nur das Hauptgerät erreicht (ältere Version, veraltete Liste), reicht es weiter (`bridged`); ein Zweitgerät schickt älteren Gegenübern über das Hauptgerät, das als Konto neu versiegelt („Wartet auf dein Hauptgerät“). Push-Adresse und Tunnel am Mesh-Node je Gerät. Zustand abgleichen (Phase 4): Lesestand, „abgespielt“ und „Einmal ansehen“ geöffnet – Benachrichtigungen verschwinden auf allen Geräten, auch wenn das „gelesen“ vor der Nachricht ankommt –, Kontakte mit Alias, Blockierung und Löschen, angeheftet, stumm, Favorit, geleert und gelöscht, Nachrichtendauer, Profil, eigene Status samt Ansehen und Likes, Anrufliste (`own-call`, siehe unten), Häkchen (✓✓ über gesammelte Quittungen) und die Konto-Einstellungen, die auch beim Koppeln mitkommen; je Wert gewinnt die letzte Änderung nach einer logischen Uhr. Einen Live-Standort misst nur das Gerät, das ihn begonnen hat, die anderen zeigen ihn mit, „Beenden“ geht von jedem. Je Gerät bleiben Transporte, Hintergrund und Push, Benachrichtigungston, Design, Medienqualität, App-Sperre, Backup-Ordner, verknüpfte Computer und Entwürfe. Wer nur ein Gerät hat, schickt nichts davon. Gruppen, Pseudonyme, Broadcast-Listen (Phase 7): Gruppen lassen sich von jedem eigenen Gerät verwalten (anlegen, umbenennen, Bild, Mitglieder, Admins, Sperren, Anpinnen-Regel, Einladungslink – der Link nennt weiter das Konto); gegenüber älteren Mitgliedern über das Hauptgerät. Die eigenen Geräte gleichen den Gruppenstand als `own-group` mit einer logischen Uhr je Eintrag ab, so gelten gleichzeitige Admin-Aktionen beide; fehlt dem Stand bei den Mitgliedern (höchste Version, Format unverändert) danach etwas, schickt das Hauptgerät ihn neu. Beitrittsanfragen erscheinen auf allen Geräten (ohne Mehrgeräte-Hülle über die Brücke) und werden genau einmal entschieden: das Hauptgerät sofort, ein Zweitgerät bzw. ein verspätet erreichtes Hauptgerät nach kurzer Wartezeit, wenn bis dahin kein anderes entschieden hat. Anonyme Gruppen laufen auf allen eigenen Geräten: Das Pseudonym bleibt nach außen ein Schlüssel ohne Geräteliste (sie würde mit der Zahl der Geräte einen Fingerabdruck zur Liste des Kontos liefern); seinen privaten Schlüssel bekommt ein Gerät nur über eine direkte Verbindung in der Nähe (Frame PSEUDONYM, nie über einen Mesh-Node, nie in Umschlägen), frühestens zehn Minuten nach dem Beitritt und nach einer zufälligen Wartezeit ab dem Verbindungsaufbau. Danach reicht das Gerät, das einen Umschlag an das Pseudonym öffnet, ihn an die anderen weiter (`pseudo`, von P an einen Zustellschlüssel je Gerät, den nur die eigenen Geräte kennen – kein Konto- oder Geräteschlüssel, gesammelt und zufällig verzögert); frühere Nachrichten bleiben auf dem Gerät, das beigetreten ist. Broadcast-Listen gleichen sich ab (`own-broadcast`: Name und je Empfänger mit Uhr); die Kopien einer Rundnachricht nennen ihr Original, so steht es auf allen Geräten auch in der Liste. Hauptgerät übertragen (Verknüpfte Geräte, mit Fingerabdruck bzw. PIN): Der Kontoschlüssel geht nur über WLAN oder Bluetooth ans Zweitgerät, das A auch als Geräteschlüssel übernimmt (ältere Gegenüber und die Brücke merken nichts); das bisherige bleibt mit frischem Schlüssel Zweitgerät, ein Abbruch klärt sich beim nächsten Verbinden oder an der neuen Liste. Hauptgerät kaputt oder verloren: Ein Zweitgerät übernimmt mit dem Kontoschlüssel aus einem Backup des Hauptgeräts (neue Liste mit einer Version über alles Bekannte hinaus); bei Diebstahl ist ein neues Konto sicherer. Ein ersetztes Hauptgerät – auch nach dem Wiederherstellen seines Backups auf einem anderen Handy – erkennt die neuere Liste (eigene Geräte und Kontakte geben sie ihm, auch im selben WLAN: Eine zweite Verbindung desselben Schlüssels, die eine andere Liste nennt, bleibt vor dem Trennen kurz für den Listenvergleich offen), verbindet sich nicht mehr und bietet „Daten löschen“ an. Backups je Gerät mit eigener Kennung im Dateinamen, auf Zweitgeräten ohne Kontoschlüssel; nach dem Koppeln ein Backup des Hauptgeräts. Nur mit dem Schalter im Entwickler-Bereich (Hilfe) |
| Anrufe auf mehreren Geräten (Vorschau) | Signale, Ton und Bild gehen an Geräte, Teilnehmer sind Konten (Geräteliste). Wer anruft, schickt das OFFER an das Konto selbst (D0 = A, auch ältere Versionen) und an jedes verbundene Gerät mit der Fähigkeit `FEATURE_DEVICE_CALLS` im Hello, weckt die übrigen je Gerät und klingelt dort nach; das erste ACCEPT gewinnt, die anderen bekommen END mit Grund „anderswo angenommen“ (abgelehnt bzw. besetzt entsprechend – ein Gerät besetzt heißt: Konto besetzt). Die eigenen Geräte melden einander ihren Stand (CALL_SIGNAL `DEVICE_STATE`: telefoniert, frei, abgelehnt). Im Gruppenanruf lädt man alle passenden Geräte eines Mitglieds ein, je Konto tritt eins bei (zugleich zwei: das mit dem größeren Schlüssel geht); Teilnehmerlisten nennen weiter Konten, Zweitgeräte anderer Konten nur, wenn alle Mitglieder es verstehen. Wer den Anruf geführt hat, gleicht ihn danach über `own-call` ab |

Umschlag-IDs sind aus dem Inhalt abgeleitet (Empfänger-Tag, Quittungs-Hash, Zeiten,
Ephemeral-Schlüssel); Weiterleitende verwerfen Umschläge mit falscher ID. So kann niemand
einen fremden Umschlag mit gleicher ID vorwegnehmen und per eigener Quittung zensieren.
Eigene Umschläge starten mit zufälligem Hop-Zähler, Quittungen für Pseudonyme gehen
verzögert raus. Jede Verbindung hat eine begrenzte Warteschlange; große Inhalte werden
erst beim Senden geladen.

Neue Frame-Typen und Inhalte sind abwärtskompatibel: Ältere Versionen ignorieren unbekannte
Frames, ohne die Verbindung zu trennen, und verwerfen unbekannte Inhalte (der Umschlag wird
trotzdem quittiert); neue Felder haben Standardwerte und werden von älteren Versionen überlesen.

Die Noise-Implementierung ist gegen die offiziellen
[cacophony](https://github.com/haskell-cryptography/cacophony)-Testvektoren geprüft.

## Bauen

Voraussetzungen: JDK 21, Android SDK mit Plattform 37.

```bash
./gradlew :app:assembleDebug        # APK: app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # Unit-Tests (Noise-Vektoren, Protokoll, NFC-Tag, ADPCM, Videostufen, Backup-Format, Funk, Notruf …)
./gradlew :app:assemblePeer         # zweite Instanz „MeshUp B" (eigene Paket-ID) für Tests auf einem Gerät
./gradlew :app:assembleRelease      # Release mit R8: app/build/outputs/apk/release/
```

Versionsnummer: Die Nightly-CI setzt `MESHUP_VERSION_CODE` auf die Bauzeit (Minuten seit
1.1.2024 UTC) und `MESHUP_VERSION_NAME` auf `nightly-JJJJMMTT-HHMM`; lokal gilt die Anzahl der
Commits (`git rev-list --count HEAD`) mit dem Namen `dev-<Anzahl>`. Debug-Builds bieten kein Update
an (andere Signatur); zum Testen lässt es sich mit eigener Adresse einschalten, z. B.
`MESHUP_UPDATE_URL=http://10.0.2.2:8765/meshup-nightly.json ./gradlew :app:assembleDebug`
(Emulator → Rechner; Debug-Builds erlauben dafür Klartext-HTTP zu 10.0.2.2 und localhost).

### Signatur

Für eine eigene Release-Signatur `keystore.properties` anlegen (NICHT committen),
Vorlage: [keystore.properties.example](keystore.properties.example). Alternativ
`RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` und
`RELEASE_KEY_PASSWORD` in `local.properties` — so macht es die CI. Ohne beides wird der
Release-Build mit dem Debug-Key signiert.

### Nightly (Gitea Actions)

[.gitea/workflows/nightly.yml](.gitea/workflows/nightly.yml) läuft bei jedem Push auf
`main` (oder von Hand): Unit-Tests, signierte Release-APK, dann wird das Release
`nightly` neu angelegt und die APK angehängt. Dafür braucht das Repo die Secrets
`RELEASE_KEYSTORE_BASE64` (`base64 -w0 keystore.jks`), `RELEASE_STORE_PASSWORD`,
`RELEASE_KEY_ALIAS` und `RELEASE_KEY_PASSWORD`; optional `GITEA_TOKEN`, sonst nimmt der
Workflow das automatische Token.

Der Workflow hängt die APK unter festem Namen als `meshup-nightly.apk` an (fester Link) und
`meshup-nightly.json` für das Update in der App: versionCode,
versionName, Commit, APK-Name, Größe, SHA-256, Signaturzertifikat und Datum.

Danach baut der Job `nightly-desktop` den Desktop-Client (`npm ci`, `npm test`, Wine aus den
Ubuntu-Paketen für den Windows-Installer) und hängt AppImage, Windows-Installer und die
Update-Metadaten (`latest-linux.yml`, `latest.yml`, Blockmap) an dasselbe Release; der
Release-Text bekommt einen Abschnitt mit den Desktop-Links. Weitere Secrets braucht er nicht,
siehe [desktop/README.md](desktop/README.md#automatische-updates).

Alle Abhängigkeiten stehen in `gradle/libs.versions.toml` auf dem neuesten stabilen Stand
(Stand Oktober 2026), u. a. AGP 9.4, Kotlin 2.4, Compose BOM 2026.09, Navigation 3,
Room 3, Media3 1.11, BouncyCastle 1.86. Einzige Ausnahme ist Material 3 1.5.0-alpha29
(statt 1.4.0 aus der BOM) für die M3-Expressive-Komponenten; es zieht Compose UI/Foundation
1.13.0-alpha01 mit.

### Push über Firebase Cloud Messaging

Für Geräte ohne ntfy weckt MeshUp auf Wunsch über FCM. Den Weckruf an Google schickt der eigene
Mesh-Node (`mesh-node1.3xd.eu`, siehe [relay/README.md](relay/README.md#fcm-weckrufe)); die App
meldet dafür die Adresse `https://mesh-node1.3xd.eu/fcm/<FCM-Token>`. Einrichten:

1. In der [Firebase-Konsole](https://console.firebase.google.com) ein Projekt anlegen (Analytics
   nicht nötig) und zwei Android-Apps hinzufügen: **`eu.threedns.meshup`** (Debug, Release,
   Nightly) und **`eu.threedns.meshup.peer`** (Test-Instanz „MeshUp B“). Unter Projekteinstellungen >
   Cloud Messaging muss die „Firebase Cloud Messaging API (V1)“ aktiv sein (bei neuen Projekten
   Standard).
2. `google-services.json` herunterladen (nachdem beide Apps angelegt sind, enthält sie beide) und
   als **`app/google-services.json`** ablegen und committen – sie ist kein Geheimnis: Firebase
   beschreibt die Werte als öffentliche Kennungen, sie stehen ohnehin in jeder APK, und die
   Nightly-CI baut so ohne weiteres Secret. Optional den API-Schlüssel in der Google-Cloud-Konsole
   auf die beiden Paketnamen und die Signaturzertifikate beschränken.
3. Projekteinstellungen > Dienstkonten > „Neuen privaten Schlüssel generieren“: Diese JSON ist
   geheim – **nie committen**. Auf dem Router als `/etc/credstore/meshup-fcm.json` (root, 0600)
   ablegen, den Node aktualisieren und die Caddy-Route einrichten
   ([Schritte](relay/README.md#einrichten-auf-dem-router)).
4. Ohne diese Dateien: Der Build läuft für alle Varianten (das Google-Services-Plugin wird nicht
   genutzt; die App liest die JSON selbst). Fehlt die Datei oder darin der Paketname einer Variante,
   gibt es dort kein FCM – keine Frage, kein Schalter; der Node antwortet mit 503. Ohne
   Google-Play-Dienste fragt die App ebenfalls nicht und zeigt den Schalter ausgegraut.

Zum Testen geht auch eine andere Datei: `MESHUP_GOOGLE_SERVICES_JSON=<pfad> ./gradlew assembleDebug`.
Debug-Builds stellen FCM ohne Firebase-Projekt per adb nach (Token, Weckruf), siehe
`app/src/debug/java/eu/threedns/meshup/push/FcmDebugReceiver.kt`.

### Testen mit zwei Instanzen

`app-debug.apk` und `app-peer.apk` lassen sich auf demselben Gerät/Emulator
installieren. Beide finden sich per mDNS im selben Netz und verbinden sich automatisch.
Für eine dritte Instanz – etwa ein Gegenüber zu einem Konto auf debug und peer (Mehrgeräte) –
gibt es die Testvariante `peer2` (`app-peer2.apk`, „MeshUp C“, `eu.threedns.meshup.peer2`).
Debug-Builds schreiben die eigene Kontaktkarte ins Log (`adb logcat -s MeshUp`), z. B.
zum Hinzufügen per `adb shell am start -d "meshup://add?…"`.

„Kontakte finden“ lässt sich mit einem lokalen Mesh-Node ausprobieren:
`node relay/src/index.js --port 47581 --data /tmp/meshup-node`, dann in beiden Instanzen unter
Einstellungen > Verbindungen `10.0.2.2:47581` als Mesh-Node eintragen (Emulator → Rechner). Die
SIM des Emulators hat die Nummer `+1 555 521 <Konsolen-Port>`; Adressbuch-Einträge lassen sich
mit der Kontakte-App oder per `adb shell content insert --uri content://com.android.contacts/…`
anlegen. `adb logcat -s Discovery` zeigt, wie lange die Prüfsummen gedauert haben.

Teilen an MeshUp lässt sich ohne andere App ausprobieren, etwa mit
`adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "Hallo"`
oder mit einem Bild aus dem Medienspeicher (`--eu android.intent.extra.STREAM content://media/…`
und `-t image/jpeg`). Die App-Shortcuts zeigt `adb shell cmd shortcut get-shortcuts --user 0 eu.threedns.meshup`.

### Demodaten und Bildschirmfotos

Debug-Builds (nicht Release/Nightly) legen auf Wunsch Demodaten für Bildschirmfotos an – erfundene Kontakte mit
zufällig aussehenden, aber festen Schlüsseln, Gruppen, Verläufe über mehrere Tage (zugestellt/gelesen samt
Zustellweg), selbst gemalte Fotos und Profilbilder, Sprachnachrichten, Reaktionen, Umfrage, Visitenkarte, Standorte,
Status und Anrufliste, auf Deutsch oder Englisch. Alles geht über die DAOs der App, gesendet wird nichts; ein neuer
Lauf ersetzt die Demodaten des letzten, andere Chats bleiben
(`app/src/debug/java/eu/threedns/meshup/demo/`):

```bash
D="-a eu.threedns.meshup.DEBUG_DEMO -p eu.threedns.meshup -f 0x20"
adb shell am broadcast $D --es lang de --es theme dark   # bzw. lang en, theme light/system
adb shell am broadcast $D --es cmd clear                 # Demodaten entfernen
```

Die Bildschirmfotos für die Landingpage (`site/assets/screens/`) entstehen mit drei Werkzeugen:
`tools/screens-android.sh -s emulator-5660 -o <ordner>` stellt einen laufenden Emulator ein (1080×2340, 420 dpi,
Uhr 09:41, Demo-Modus der Statusleiste, keine Animationen), installiert `app-debug.apk` und `app-peer.apk` und
fotografiert alle Szenen in beiden Sprachen – im Videoanruf ist die zweite Instanz auf einem zweiten Display das
Gegenüber, mit der virtuellen Szene der Rückkamera (Emulator mit `-camera-back virtualscene` starten); danach setzt
es den Emulator zurück. `node desktop/tools/screens.js --out <ordner>` macht dasselbe für MeshUp am Computer
(unsichtbar, eigener Datenordner, simuliertes Handy mit denselben Demodaten, 1440×900 bei doppelter Pixeldichte).
`tools/screens-pack.py <ordner>` macht aus den PNGs WebP-Dateien unter 250 KB und schreibt `screens.json`
(Datei, Gerät, Szene, Design, Sprache, Größe, Alternativtexte, Quellen).

## Grenzen und Hinweise

- **Reichweite:** Nachrichten erreichen Kontakte über direkte Verbindungen, über andere
  MeshUp-Geräte im Mesh, über feste Adressen (z. B. VPN) oder über Mesh-Nodes im Internet.
  Ohne Mesh-Node müssen beide Geräte einander anders erreichen können.
- **Mesh-Nodes und Push** sehen Metadaten: Der Node weiß, welche Schlüssel gerade verbunden
  sind und wer wen beobachtet, der Push-Server, dass ein Gerät geweckt wird – mit FCM also
  Google (über das Token, ohne Absender) und der Mesh-Node, der den Weckruf weiterreicht.
  Inhalte sieht niemand davon. Alles lässt sich unter Einstellungen > Verbindungen abschalten.
- **Push im Schlaf ohne Netz:** Fällt das Internet weg, während MeshUp schläft, merkt Android
  das einer eingefrorenen App nicht sofort; MeshUp sieht im Schlaf etwa alle 15 Minuten nach
  (Android bündelt das, im Ruhemodus seltener). Den Vordergrunddienst aus dem Hintergrund zu
  starten, erlaubt Android nur ohne Akku-Optimierung oder mit „Wecker und Erinnerungen“ –
  ohne beides bleibt MeshUp dann bis zum nächsten Öffnen über WLAN/Bluetooth unerreichbar.
- **Kontakte finden ohne SMS-Bestätigung:** Es gibt keinen SMS-Dienst – der Mesh-Node kann
  nicht prüfen, wem eine Nummer gehört. Wer eine Nummer zuerst verknüpft und erneuert, behält
  sie (andere erst nach 30 Tagen ohne Erneuerung); eine von Hand eingegebene Nummer, die nicht
  zur SIM passt, trägt die App nur nach einem Hinweis ein. Treffer sind Vorschläge, nichts
  geschieht automatisch, die Gegenseite muss annehmen, und die Sicherheitsnummer zeigt, ob es
  wirklich die Person ist. Telefonnummern haben wenige Möglichkeiten: Wer einen Node betreibt,
  könnte mit viel Rechenzeit eingetragene Nummern durchprobieren; von außen bremsen die
  Kontingente des Nodes. Beim Nachschlagen sieht der Node die Prüfsummen aus dem Adressbuch des
  Fragenden (er speichert sie nicht). Gefunden wird nur, wer beim selben Node eingetragen ist.
- **Anrufe, Funkgerät und große Dateien** brauchen eine Verbindung zwischen beiden Geräten
  (direkt oder über einen Mesh-Node); über weitergeleitete Umschläge gehen nur Text, Fotos und
  Sprachnachrichten – beim Funkgerät die Aufnahme danach. Live geht ein Funkspruch an höchstens
  16 Mitglieder zugleich (je ~9 KB/s), in anonym beigetretenen Gruppen gibt es kein Funkgerät.
- **Notruf an Geräte in der Nähe** reicht nur so weit wie WLAN- und Bluetooth-Verbindungen
  zwischen MeshUp-Geräten (nicht über Mesh-Nodes) und höchstens acht Sprünge; er ersetzt keinen
  Anruf bei Rettungsdiensten. Wer ihn weiterreicht, sieht Name, Standort und Text. Die
  Signatur beweist, dass er vom Schlüssel im Notruf stammt – bei Fremden nicht, wer dahintersteht.
  Den Alarmton bei „Nicht stören“ erlaubt man in den Android-Einstellungen des Kanals „Notrufe“.
- **Anonymität:** In anonymen Gruppen sind große Dateien deaktiviert (die Blöcke liefen
  über Verbindungen mit der Hauptidentität). Geräte in direkter Funkreichweite sehen den
  Profilnamen aus dem Verbindungsaufbau.
- **Vorwärtsgeheimnis:** Umschläge nutzen pro Nachricht einen neuen ephemeren Schlüssel,
  aber keinen Double Ratchet; wird ein privater Schlüssel kompromittiert, sind
  mitgeschnittene Umschläge an ihn lesbar.
- **Gruppenbeitritt:** Wer über einen Link beitritt, akzeptiert den ersten Gruppenstand nur
  vom Admin aus dem Link. Wird man dagegen von jemandem *hinzugefügt*, gilt der erste
  empfangene Gruppenstand — ein böswilliges Mitglied, das ihn schneller zustellt als der
  echte Admin, könnte so eine Sitzung „vorbelegen". Abhilfe wären von Admins signierte
  Gruppenstände (offener Punkt).
- **Karten:** Kartenausschnitte kommen von den Kachelservern von OpenStreetMap — die sehen,
  welche Gegend angezeigt wird. Abschaltbar unter Datenschutz. Die Kartenbibliothek
  osmdroid (6.1.20) ist die neueste Version, das Projekt wird aber nicht mehr weiterentwickelt.
- **Backup:** Ohne Passwort lässt sich ein Backup nicht öffnen – es gibt keine Hintertür.
  Beim Wiederherstellen fehlt, was seit dem Backup dazukam; danach sollte MeshUp nur noch auf
  einem Gerät laufen. Ordner-Berechtigung und Backup-Schlüssel gelten je Gerät: nach dem
  Wiederherstellen auf einem neuen Handy das automatische Backup neu einrichten. Automatische
  Backups laufen als Job des Systems mit dessen Zeitlimit (etwa 10 Minuten); sehr große
  Mediensammlungen besser von Hand sichern. Über Cloud-Apps landet die Datei (verschlüsselt)
  bei deren Anbieter.
- **Live-Standort** läuft als Vordergrunddienst mit der Berechtigung „während der Nutzung";
  nach einem Neustart des Geräts nimmt die App ihn beim nächsten Öffnen wieder auf. Auf eine
  Anfrage teilen geht in der App und über „Teilen“ in der Benachrichtigung (startet der Dienst
  durch Antippen einer Benachrichtigung, darf er den Standort nutzen); vom Computer aus nur bei
  offener App, sonst bestätigt man auf dem Handy. Hintergrund-Standort fragt MeshUp nicht an.
- **Android 17:** Der Zugriff aufs lokale Netz ist eine eigene Berechtigung
  (`ACCESS_LOCAL_NETWORK`); die App fragt sie beim Start und im Tab „In der Nähe" an.
- **Bluetooth-LE-L2CAP** verhält sich je nach Hersteller unterschiedlich; WLAN ist der
  schnellere und robustere Weg.
- **Emulator:** Der Video-Decoder des Emulators scheitert ohne GPU-Beschleunigung; Player
  und Kompressor weichen dann automatisch auf Software-Decoder aus.

## Projektaufbau

```
app/src/main/java/eu/threedns/meshup/
  crypto/      Noise, Primitive, XEdDSA-Signaturen, Sicherheitsnummer
  mesh/        Engine, Protokoll (Umschlag, Inhalte), SecureLink, Transporte (TCP, BLE, Mesh-Node), Dienst
  data/        Room-3-Datenbank, Repository, Eingang, Ausgang, Identitäten, Einstellungen, Medien
  files/       P2P-Dateitransfer, Streaming-DataSource, Video-Kompression, Speichern auf dem Gerät
  location/    Standort (LocationManager), OSM-Kacheln, statische Karten, Live-Standort-Dienst
  net/         Linkvorschauen (Abruf und HTML-Parser)
  call/        Anrufsteuerung, Audio (ADPCM), Anruf-Dienst und -Bildschirm
  radio/       Funkgerät: Kanalvergabe, Ton (Aufnahme/Wiedergabe), Aufnahme als Sprachnachricht
  sos/         Notruf: Flutung, Auslösen/Empfangen, Standort-Dienst, Alarm, Vollbild
  audio/       Audio-Routing, Sprachnachrichten (Aufnahme/Wiedergabe), Näherungssensor
  contact/     Kontaktkarte, Gruppeneinladung, NFC (HCE-Tag + Leser)
  discovery/   Kontakte finden: Nummer/E-Mail normalisieren, Argon2id, Verzeichnis der Nodes, Adressbuch
  notifications/  Benachrichtigungen, Aktionen, Boot
  push/        Wecken per UnifiedPush oder FCM (Anmeldung, Weckrufe, Prüfung im Schlaf)
  share/       Teilen an MeshUp (Eingang, Zielauswahl, Senden an mehrere), Teilen nach außen, App-Shortcuts
  widget/      Startbildschirm-Widgets (Jetpack Glance) samt Auswahl des Chats
  update/      Update in der App (Nightly-Info, Download mit Prüfung, PackageInstaller-Session)
  backup/      Verschlüsseltes Backup: Containerformat, Inhalt und Wiederherstellen, Planung (JobScheduler)
  ui/          Compose-Oberfläche (Navigation 3), darin stories/ für Status, Editor und Betrachter
desktop/       MeshUp Desktop (Electron)
relay/         Mesh-Node-Server (Node.js, ohne Abhängigkeiten)
tools/         Bildschirmfotos für die Landingpage: Android-Szenen am Emulator, WebP und screens.json
```

## Lizenz

MeshUp ist quelloffen und frei für jede nicht-kommerzielle Nutzung – privat, für Forschung und
Lehre sowie durch gemeinnützige Organisationen, Bildungseinrichtungen und Behörden – unter der
[PolyForm Noncommercial License 1.0.0](LICENSE.md). Kommerzielle Nutzung nur nach Absprache
(Kontakt siehe [Impressum](https://meshup.3xd.eu/impressum.html)).

Fremde Bibliotheken behalten ihre eigenen Lizenzen.
