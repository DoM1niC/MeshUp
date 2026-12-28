# MeshUp am Computer

🇩🇪 Deutsch · [🇬🇧 English](README.en.md)

Electron-App, mit der man MeshUp am Computer nutzt – wie WhatsApp am Computer, aber ohne
Server. Die Chats bleiben auf dem Handy. Der Computer lauscht im lokalen Netz, das Handy
verbindet sich Ende-zu-Ende-verschlüsselt (Noise) und erledigt alles über dieselben Wege wie
in der App.

Dieselbe Oberfläche gibt es auch **ohne Installation im Browser** unter
[`https://meshup.3xd.eu/web/`](https://meshup.3xd.eu/web/) – wie WhatsApp Web; das Handy verbindet sich
dann durch einen Tunnel über den Mesh-Node (siehe [MeshUp im Browser](#meshup-im-browser)).

Was geht:
- Chats lesen und schreiben, antworten (Klick aufs Zitat springt hin), reagieren, **bearbeiten**
  (auch ↑ im leeren Feld), **löschen** für mich/alle, **weiterleiten** (wie in der App oben „Zuletzt kontaktiert“,
  darunter „Weitere Chats“, Kontakte ohne Chat über die Suche – Handy ab Stufe 38), Nachrichteninfo (mit Zustellweg
  und dem Grund, warum eine Nachricht noch unterwegs ist; ein Klick auf die Uhr an der Blase öffnet sie –
  ältere Apps liefern beides nicht, dann bleibt es beim bisherigen Text); nicht
  gesendete Nachrichten tragen wie bei WhatsApp ein rotes Ausrufezeichen – ein Klick darauf sendet
  sie über das Handy **erneut** (beim Album alle nicht gesendeten Teile) oder löscht sie. Rechts neben
  dem Eingabefeld wie bei Element X: leer ein schlichtes Mikrofon, sobald Text da ist der runde
  Senden-Knopf (blendet kurz ein; Rechtsklick: „Senden planen“); der Entwurf bleibt je Chat erhalten
- **Emojis** wie bei Element bzw. Discord: Der Smiley-Knopf öffnet eine Auswahl mit Suche (Name, Kurzcode und
  Suchbegriffe, englisch und deutsch), Kategorien als Leiste (Klick springt hin, beim Scrollen hervorgehoben),
  „Zuletzt verwendet“ nach Häufigkeit und Aktualität, wählbarer Hautfarbe und unten Name und `:kurzcode:` zum
  Emoji unter der Maus; Tastatur: Tab, Pfeiltasten, Enter, Esc. Im Eingabefeld schlägt `:` plus zwei Zeichen
  am Wortanfang passende Emojis vor (`:bee` → 🐝 `:bee:`, 🍺 `:beer:`, 🍻 `:beers:`, 🪲 `:beetle:` …; ↑/↓, Enter
  oder Tab, Esc – Enter sendet dann nicht), `:bee:` wird sofort zu 🐝 (Strg+Z holt den Kurzcode zurück); nicht
  in URLs oder Uhrzeiten wie 12:30. Auch beim Bearbeiten, im Text-Status und in Antworten auf einen Status.
  Reagieren mit jedem Emoji über „+“ neben den schnellen Reaktionen (siehe [Emojis](#emojis))
- **Sticker** wie bei WhatsApp (Handy ab Stufe 35): im Chat ohne Blase, durchsichtig, animierte WebP und Lottie laufen
  von selbst; Klick zeigt ihn groß mit „Zu Favoriten“, im Menü auch „Zu Sticker-Paket hinzufügen“. Reiter „Sticker“ in
  der Emoji-Auswahl (Zuletzt benutzt, Favoriten, Pakete vom Handy, Suche nach Emoji bzw. Wort) – ein Klick sendet.
  **Sticker erstellen** am Computer: Bild wählen, hineinziehen, einfügen oder „Motiv ausschneiden“ an einem Foto,
  „Freistellen“ automatisch bzw. ein Klick aufs Motiv (rechnet im Fenster selbst, nichts geht an einen Server),
  zuschneiden, radieren, weißer Rand (siehe [Sticker](#sticker)). **Geteilte Sticker-Pakete** (Handy ab Stufe 39) als Karte
  mit den ersten Stickern und „Hinzufügen“
- **Eigene Emoji der Netze** (Handy ab Stufe 41): Steam-Emoticons (später Discord-/Matrix-Emoji) erscheinen als kleines Bild
  in Zeilenhöhe im Text, groß, wenn die Nachricht nur aus Emoji besteht, und in den Reaktionen – statt „:name:“ (der steht
  im Tooltip und beim Kopieren)
- **Threads** wie bei Element bzw. Matrix `m.thread` (Handy ab Stufe 36): „Im Thread antworten“ im Nachrichtenmenü
  (⌄/Rechtsklick) und als Symbol beim Überfahren; unter der Wurzel eine Zusammenfassung („3 Antworten“, letzte Antwort,
  Ungelesen-Punkt). Der Thread ersetzt die Timeline (Kopf „← Thread · Chatname“, oben die Wurzel) – mit derselben
  Eingabeleiste samt Anhängen, Ziehen & Ablegen, Sprachnachricht, Sticker, Umfrage und Planen. Menü ⋮ → „Threads“ (mit
  Zahl der ungelesenen Antworten) zeigt rechts alle Threads des Chats, „Alle“ bzw. „Meine“. Gelesen wird je Thread;
  Antworten mit `replyFallback` (nur der Rückfall für Geräte ohne Threads) zeigen kein Zitat (`renderer/threads.js`,
  `renderer/threadview.js`)
- **Fotos, Videos und Dateien senden** – auswählen, hineinziehen oder mit **Strg+V aus der
  Zwischenablage einfügen** (Bildschirmfotos, Bilder aus dem Browser, im Dateimanager kopierte
  Dateien). Vorschau wie bei WhatsApp Web (`renderer/sendview.js`) über dem Gespräch – Chatkopf und Chatliste bleiben
  zu sehen: oben die Werkzeuge (**Zuschneiden und drehen** wie in der App – Rahmen mit Griffen, Drittel-Linien, 90°
  drehen, frei, 1:1, 4:3, 3:4 oder 16:9; Qualität; Teil entfernen), in der Mitte groß das Teil, darunter die
  Bildunterschrift als Pille mit Emoji-Auswahl, unten alle Teile mit „+“ und der runde Senden-Knopf; mehrere werden ein
  Album. Zugeschnitten geht eine neue Bilddatei hinaus (PNG bleibt PNG, sonst JPEG), das Original bleibt zum erneuten
  Bearbeiten. Videos mit eigenem Player (`renderer/videotrim.js`, im Stil der Videos im Chat) und **Video zuschneiden**
  (Stufe 19): Filmstreifen mit Griffen für Anfang und Ende, die Auswahl läuft in Schleife, Zeit auf Zehntel; für einen
  Status höchstens so lang, wie das Handy erlaubt (`storyVideoMaxMs`). Geschnitten wird auf dem Handy beim Umrechnen
  (`trimStartMs`, `trimEndMs` an `sendMedia` bzw. `storyPost`)
- **Bild kopieren** und **Speichern unter …**; Dateien öffnen und speichern, Vollbild zum Durchblättern
- **Videos direkt im Chat** wie bei Telegram am Computer: Vorschaubild mit Dauer und Größe, ein Klick
  spielt in der Blase ab (das Seitenverhältnis bleibt) mit eigener schlanker Leiste – Play/Pause,
  Spulen per Klick oder Ziehen, Zeit, Ton an/aus und Vollbild: Das übergibt an die Vollbildansicht,
  dort läuft das Video an derselben Stelle weiter (und auf Wunsch im echten Vollbild); beim Schließen
  (✕, Klick daneben, Escape) hält es an und steht an der Stelle in der Blase. Noch nicht geladene Videos streamen: Der Ladekreis zeigt den
  Fortschritt, abgespielt wird, sobald die ersten Stücke vom Handy da sind, Spulen holt die Stelle vor,
  ✕ bricht ab. Hat das Handy das Video selbst noch nicht, lädt es es, und der Computer wartet darauf.
  Danach liegt es im Zwischenspeicher und spielt auch ohne Handy. Es läuft immer nur ein Video mit Ton
  (auch Sprachnachrichten, Status und Anrufe halten es an), Wegscrollen hält an; kurze Videos ohne Ton
  laufen wie GIFs stumm in Schleife und beim nächsten Mal von selbst – gleich beim ersten Mal, wenn das
  Handy schon meldet, dass ein Video keinen Ton hat (`file.audio`: liest es aus der Datei, sobald sie
  ganz dort ist, und merkt es sich bis zum Neustart). Alben öffnen die Vollbildansicht
  mit demselben Spieler, Antworten zeigen ein zitiertes Video mit Vorschaubild. Tastatur, wenn das
  Video den Fokus hat: Leertaste oder K spielt bzw. hält an, ←/→ spulen 5 s, M schaltet den Ton, F
  Vollbild; Escape verlässt das Vollbild
- **GIFs** laufen wie in der App stumm in Schleife – GIF-Dateien (die Blase lädt die Datei, bis 8 MiB; größere zeigen
  das Vorschaubild) und GIFs als Video (`file.gif`, etwa aus WhatsApp), in der Blase und im Vollbild; vom Computer
  gesendete GIFs gehen unverändert als Datei
- **Bilder laden sparsam** (`renderer/mediaload.js`): erst, wenn sie (gleich) zu sehen sind, höchstens vier Anfragen
  zugleich, Gewünschtes (Vollbild, Abspielen) zuerst; Fotos in Blase, Album, Zitat und Übersicht verkleinert vom Handy
  (`media` mit `preview`). Am Computer liegen Fotos, Vorschaubilder, Profilbilder, Status und Sprachnachrichten im
  Zwischenspeicher auf der Platte (`media-cache`, `meshup-media:`) und kommen auch nach einem Neustart ohne das Handy;
  im Speicher der Oberfläche höchstens 64 MiB, Freigabe, sobald nichts sie mehr zeigt
- **Im Hintergrund** (Infobereich, minimiert, Tab dahinter) pflegt die Oberfläche nur den Stand, die Benachrichtigungen
  und den Zähler; gezeichnet wird beim Sichtbarwerden. Nach einer Minute schließt sie den offenen Chat am Handy und
  öffnet ihn beim Zurückkommen wieder – nie als gelesen (blaue Haken nur, wenn das Fenster vorn ist)
- **Musik und andere Audiodateien** im Chat wie in der App: Cover, Titel und Interpret (das Handy
  liest die Tags und schickt sie als `file.music` mit, das Cover über `media` mit `cover`; ältere
  Apps nicht – dann zählen MIME und Dateiname), Spulen per Klick, Ziehen oder ←/→, Zeit und
  1×/1,5×/2×; „Öffnen“ und „Speichern unter …“. Abgespielt wird über dieselbe Stück-Übertragung wie
  Videos, also schon während des Ladens; nur eine Tonquelle zugleich (Musik, Sprachnachrichten und
  Videos halten sich gegenseitig an). Im Sendedialog lässt sich eine Tondatei vorab anhören;
  Chatliste und Zitate zeigen „🎵 Titel – Interpret“
- **Sprachnachrichten** aufnehmen (Opus; das Handy packt sie in Ogg um wie aus der App) mit
  mitlaufender Wellenform – wie in der App bis 30 Minuten, in anonymen Gruppen (keine Dateien) 3 Minuten
  mit festen 16 kbit/s, 15 s vorher ein Hinweis, am Ende wird gesendet (`src/renderer/voicelimits.js`); abspielen mit fließendem Fortschritt, Spulen durch Klicken oder Ziehen und
  Geschwindigkeit 1×/1,5×/2×. Hier abgespielt gilt sie auch auf dem Handy als gehört. Die Wellenform
  rechnet `src/renderer/voicewave.js` genau wie die App; fehlt sie oder ist sie im alten Format
  (ältere App), wird sie hier aus der Tondatei nachgerechnet und gemerkt. „Speichern unter …“ im Menü
  der Nachricht legt sie als Ogg/Opus ab, benannt wie in der App (`MeshUp_Sprachnachricht_JJJJMMTT_HHMMSS.ogg`,
  auch Funksprüche; nicht bei „Einmal ansehen“), im Browser als Download
- **Umfragen** im Stil der App: abstimmen mit Auswahlkreisen, Profilbildern und Balken,
  Abstimmungsdetails mit Zeitpunkt (offen live: neue Stimmen erscheinen gleich), erstellen mit
  umsortierbaren Optionen – eine angefangene fragt beim Schließen erst „Umfrage verwerfen?“. Ab
  Stufe 6 mit Laufzeit („Endet“, die Blase sperrt sich zum Ende nach der Uhr des Computers) und
  „Umfrage beenden“ für eigene (Menü der Nachricht, Details); danach „Endergebnis“
- Kartenausschnitt bei Standorten (vom Handy, wenn dort erlaubt)
- **Live-Standort anfragen** (Handy ab Stufe 7): Blasen „Du hast um den Live-Standort gebeten“ bzw.
  „Anna möchte deinen Live-Standort sehen“ mit Stand (wartet, geteilt, abgelehnt, abgelaufen – nach der
  Uhr des Computers); anfragen im Anhang-Menü (Einzelchats), ablehnen und teilen mit Dauer wie in der App.
  Den Standort erlaubt Android dem Handy nur bei offener App – sonst steht „Auf dem Handy bestätigen“ da,
  und das Handy zeigt eine Benachrichtigung mit „Teilen“
- **Kontakte und Termine** als Karten wie in der App (vom Handy fertig gelesen, Feld `card`):
  Visitenkarte mit Foto bzw. Initialen, Firma und erster Nummer, mehrere gestapelt; Termin als
  Kalenderblatt mit Zeit in der eigenen Zone (und der Zeit dort, wenn seine Zone abweicht). Details
  mit allen Feldern (Klick kopiert), „Kontakt speichern (.vcf)“ und „Zum Kalender (.ics)“ (öffnet
  die Standard-App); empfangene .vcf-/.ics-Dateien ebenso. Vom Computer geschickte .vcf- und
  .ics-Dateien macht das Handy zu Karten
- Chatinfo rechts (Kontakt, Gruppe mit Mitgliedern und Admin-Aktionen), Suche im Chat und über
  alle Chats, stummschalten, anheften, Favoriten, selbstlöschende Nachrichten, leeren, löschen,
  blockieren, Gruppe verlassen
- **Menü zum Chat in der Chatliste** wie bei WhatsApp am Computer (`src/renderer/chatmenu.js`):
  Rechtsklick auf die Zeile, Pfeil ⌄ beim Überfahren, Kontextmenü-Taste bzw. Umschalt+F10 – Info,
  stummschalten, anheften, als gelesen bzw. ungelesen markieren, Favorit, blockieren, Gruppe
  verlassen, leeren, löschen (mit Rückfrage); bei Chats über eine Bridge nur, was dorthin geht
  (dazu „Archivieren“ im anderen Netz). Ungelesen und Archivieren brauchen Stufe 14 auf dem Handy
- **Chatliste wie in der App** (Handy ab Stufe 44, `src/renderer/chatlist.js`): Filter-Chips mit Haken und Zahlen, dazu je
  Netz ein Chip; „Archiviert“ oben mit eigener Ansicht („Archivierte Chats bleiben archiviert, auch wenn neue Nachrichten
  kommen“), „Archivieren“ bzw. „Aus dem Archiv holen“ im Menü zum Chat mit „Rückgängig“ – in MeshUp, auch bei Netz-Chats,
  unabhängig von „In … archivieren“ im Netz; „+“ als Menü (Neuer Chat, Gruppe, Broadcast)
- **Vorschau eines Chats** wie in der App (`src/renderer/app.js`): Kurz mit der Maus auf Profilbild, Name oder letzter
  Nachricht verweilen zeigt die letzten Nachrichten als kleine Blasen neben der Zeile, ohne den Chat zu öffnen – „more“ liest
  nur, nichts gilt als gelesen, der offene Chat am Handy bleibt; darunter „Chat öffnen“. Am Touchscreen langes Drücken aufs
  Bild; Uhrzeit, Zähler und ⌄ lösen sie nicht aus
- **Eigene Listen** (Handy ab Stufe 45, `src/renderer/chatlists.js`): nach „Gruppen“ ein Chip je Liste (Emoji, Listenfarbe),
  am Ende „+“ für „Neue Liste erstellen“ in der Seitenleiste (Name mit Emoji, zehn Farben, Vorschläge, „Personen oder
  Gruppen hinzufügen“); Rechtsklick bzw. langes Drücken auf eine Liste: bearbeiten bzw. löschen, „Zu Liste hinzufügen“ im
  Menü zum Chat (ordnen ab Stufe 53, alle Filter-Chips ab Stufe 54, auch die Netz-Chips ab Stufe 55 – siehe unten).
  Gespeichert auf dem Handy und auf allen
  eigenen Handys gleich ([Mehrgeräte](../docs/mehrgeraete.md#eigene-listen-der-chatliste))
- **Markierte Nachrichten:** Stern im Nachrichtenmenü setzen oder entfernen; alle markierten über
  das Menü ⋮, die eines Chats in der Chatinfo – ein Klick springt zur Nachricht
- **Angepinnte Nachrichten:** Leiste oben im Chat (Klick springt hin, × löst), anpinnen für
  24 Stunden, 7 oder 30 Tage und lösen im Nachrichtenmenü – erlaubt ist, was das Handy erlaubt
- **Einmal ansehen:** nur ein Platzhalter („Foto“ mit der Eins, „Auf dem Handy öffnen“ bzw.
  „Geöffnet“); das Handy liefert solche Medien gar nicht erst an den Computer aus. Senden geht ab
  Funktionsstufe 48 des Handys aus der Sendeansicht: die Eins rechts in der Bildunterschrift (ein
  einzelnes Foto bzw. Video, ohne Bildunterschrift, nie im Original) – in Netz-Chats nur, wo `netCaps.viewOnce`
  es erlaubt (`viewOnceKinds`, Bridge-Link 1.24 `viewoncesend.v1`); `viewOnce: true` an „sendMedia“/„scheduleMedia“
- **Ohne Schreibrecht:** In Netz-Chats, in denen das eigene Konto nicht schreiben darf, steht statt der Eingabe derselbe
  Hinweis wie in der App – „Nur Admins können Nachrichten senden“, „Nur Admins und Moderatoren …“, bei Matrix „Schreiben
  erst ab Stufe … – du hast …“, sonst „Du darfst in diesem Chat nicht schreiben“ (ab Funktionsstufe 49 des Handys:
  `readOnly`, `writeNotice`, `sendLevel`, `ownLevel` an „chats“; Bridge-Link 1.25 `readonly.v1`). Ältere Handys: wie
  bisher „Nur Admins …“ in Gruppen mit `announce`
- **Communitys** (ab Funktionsstufe 46 des Handys, MeshUp-Communitys ab 47, `src/renderer/communities.js`): Leiste
  „Communitys“ nach „Anrufe“ mit Übersicht wie in der App (je Community Kopf mit eckigem Bild, „Ankündigungen“, bis zu drei
  Gruppen, „Alle ansehen“) und der Seite einer Community (Beschreibung, alle Gruppen, Klick aufs Bild zeigt es groß wie ein
  Profilbild). „Neue Community“ oben und im Menü ⋮ – zuerst MeshUp, darunter Netze, die es können; Admins fügen Gruppen
  hinzu (neu mit Kontakten bzw. vorhanden), entfernen sie und bearbeiten Bild, Name und Beschreibung. In Gruppen, in denen
  nur Admins senden, steht statt der Eingabe der Hinweis; die Gruppeninfo hat die Schalter und am Mitglied „Zum Admin
  machen“/„Als Admin entfernen“. Ältere Handys: Leiste gesperrt bzw. ohne MeshUp-Communitys
- **Mitglieder einer Community** (ab Funktionsstufe 50 des Handys, `src/renderer/communities.js`): auf der Seite der
  Community „Mitglieder einladen“ (Kontakte hinzufügen, Einladungslink kopieren bzw. zurücksetzen – nur, was das Netz
  kann) und „N Mitglieder“ mit Kennzeichen „Admin“/„Moderator“ und „Alle ansehen“ mit Suche; Klick auf ein Mitglied →
  „Nachricht an …“ bzw. „Info anzeigen“. MeshUp-, WhatsApp- und Matrix-Communitys (Bridge-Link 1.26
  `communitymembers.v1`); „community“ mit `members`, `addMembers`, `inviteLink`, `memberChat`
- **Einladungen zu Communitys** (ab Funktionsstufe 51 des Handys, `src/renderer/communities.js`): oben in der Leiste
  „Communitys“ je Einladung eine Karte „Einladung zu {Community}“ mit „Ablehnen“/„Annehmen“ (MeshUp und Matrix-Spaces,
  Bridge-Link 1.27), Zähler am Symbol; „Kontakte einladen“ einer MeshUp-Community schickt Einladungen, Eingeladene stehen mit
  „Eingeladen“/„Abgelehnt“ in den Mitgliedern (Menü: zurückziehen bzw. ausblenden). Ereignis „communityInvites“, „community“
  mit `invites`, `inviteAnswer`, `inviteRevoke`
- **WhatsApp-Einladungen, Einmalansicht und Kommentare** (ab Funktionsstufe 52 des Handys, `src/renderer/netinvite.js`,
  Bridge-Link 1.28): Einladung in eine WhatsApp-Gruppe bzw. -Community als Karte (Bild der Gruppe, Name, „Einladung zur
  WhatsApp-Gruppe“, Text, „Gültig bis …“, „Beitreten“ – öffnet danach den Chat; abgelaufene und eigene gesperrt), unter
  eingehenden Nachrichten mit Einladungslink „Gruppe beitreten“ („joinInvite“ {message} bzw. {chat, link}); Einmal-Ansichten,
  die WhatsApp nur ans Handy schickt, als Zeile „Einmalansicht – Nur am Handy in WhatsApp zu öffnen“ bzw. „Von einem anderen
  Gerät gesendet“; in der Ankündigungsgruppe einer Community ohne Admin-Rechte im Thread die Eingabe (Kommentare,
  `threadReplies`), in der Haupt-Timeline weiter „Nur Admins …“. Prüfung: `tools/netinvite-e2e.js`
- **Abwesenheit des Gegenübers** (ab Funktionsstufe 67 des Handys, `src/renderer/away.js`): MeshUp-Einzelchats tragen `away`
  {from, until, text}; so lange steht über dem Verlauf ein kleines Banner „… ist abwesend: von – bis“ mit dem Text darunter.
  Beginn und Ende bestimmt der Computer selbst. Eintragen geht nur in der Android-App. E2E: `tools/away-e2e.js`
- **Lücken bei Listen und Communitys** (ab Funktionsstufe 53 des Handys, `src/renderer/chatlists.js`, `communities.js`):
  „Nach links“/„Nach rechts“ am Listen-Chip („chatListOrder“); MeshUp-Community löschen („Community löschen“ mit Rückfrage,
  „community“ `dissolve`; aufgelöst: Hinweis und „Aus der Liste entfernen“, `dismiss`); am Mitglied „Aus Community entfernen“
  (`removeInfo`, `removeMember` – MeshUp, bei Netzen nur mit `remove` in `communityCmds`, Bridge-Link 1.29); Bilder nicht
  beigetretener Gruppen (`avatarId` an `groups`). E2E: `tools/lists-e2e.js`, `tools/mesh-community-e2e.js`,
  `tools/community-e2e.js`
- **Alle Filter-Chips ordnen** wie bei WhatsApp (ab Funktionsstufe 54 des Handys, `src/renderer/chatlists.js`,
  `chatlist.js`): „chatLists“ und das Ereignis tragen `filters` {order, hidden} – „Ungelesen“, „Favoriten“, „Gruppen“
  (`@unread`, `@favorites`, `@groups`) und die Listen in einer Reihenfolge nach „Alle“, ausgeblendete eingebaute. Die Chips
  stehen in dieser Reihenfolge; Rechtsklick auf jeden außer „Alle“: „Nach links“/„Nach rechts“ („chatFilterOrder“ {order}
  mit allen Schlüsseln), an eingebauten „Ausblenden“ („chatFilterHide“ {filter, hidden}); deren Menü und das von „Alle“
  blenden Ausgeblendete wieder ein. Ein ausgeblendeter gewählter Filter gilt als „Alle“ (gemerkt bleibt er). Handys der
  Stufe 53 schicken keine `filters`: eingebaute vorn, nur Listen ordnen („chatListOrder“). E2E: `tools/lists-e2e.js`
- **Netz-Chips ordnen und ausblenden** (ab Funktionsstufe 55 des Handys, Funktion `chatNetFilters`): `filters.order` nennt
  auch die Netze mit Chats (fester Schlüssel `@net:<Netz>`, etwa `@net:whatsapp`) an ihrem Platz, `filters.hidden` auch
  ausgeblendete Netze. Der Computer stellt seine Netz-Chips (Netze mit Chats in der Liste) dorthin; ein Netz ohne Platz
  steht wie bisher hinten. Rechtsklick auf einen Netz-Chip: „Nach links“/„Nach rechts“ (dieselbe „chatFilterOrder“ mit
  den Netz-Schlüsseln) und „Ausblenden“ („chatFilterHide“ {filter: „@net:…“}) – nur der Chip geht, die Chats bleiben unter
  „Alle“ (Hinweis mit „Rückgängig“); „Alle“ und die Menüs der übrigen blenden ihn wieder ein. Ein gewählter ausgeblendeter
  Netz-Chip gilt als „Alle“ (gemerkt bleibt er); ein gemerkter Netz-Chip gilt wie bisher nur, solange das Netz Chats hat.
  Keine neue Anfrage. Mit Handy-Stufe 54 stehen die Netze fest hinter den Listen, ohne Menü; ein Computer der Stufe 54
  überliest die Netz-Schlüssel, das Handy lässt die Netze dann an ihrem Platz. E2E: `tools/lists-e2e.js` (Stufe 54 und 55)
- **Gruppenanrufe ein/aus** (ab Funktionsstufe 56 des Handys, Funktion `groupCalls`): MeshUp-Gruppen in „chats“ tragen
  `callsOff` – dann kein Gruppenanruf-Knopf im Chatkopf (auch für Admins) und kein „Erneut anrufen“ in der Anrufliste.
  Admins sehen in der Gruppeninfo unter „Gruppeneinstellungen“ den Schalter „Gruppenanrufe“ (auch in Ankündigungsgruppen,
  dort zunächst aus; „chatInfo“ `groupSettings.calls`/`canCalls`, „community“ `settings {chat, calls}`). Ältere Handys: kein
  Schalter, Knöpfe wie bisher. E2E: `tools/mesh-community-e2e.js`
- **Suche in den Communitys** (Übersicht ohne neue Stufe; ab Funktionsstufe 57 des Handys, Funktion `communitySearch`, auch
  nicht beigetretene Gruppen und Nachrichten nur aus Community-Chats): Suchfeld und Chips „Alle“, „Ungelesen“, „MeshUp“ und je
  Netz einer (mit Zahl der Communitys mit Ungelesenem; der Chip bleibt in localStorage gemerkt), gefaltet gesucht
  (`textfold.js`: „sud“ findet „Süd“ – auch die Namenssuche der Chatliste), Treffer in Namen hervorgehoben, passende Gruppen
  statt der neuesten in der Karte, „Nachrichten in Communitys“ („search“ mit `communities: true`), „Filter zurücksetzen“, Esc
  leert die Suche, Strg+F springt hinein; aufgelöste MeshUp-Communitys am Ende. Ab acht Gruppen hat die Seite einer Community
  ein Suchfeld. MeshUp-Communitys tragen ab Stufe 57 `groupNames` (`[{id, name}]`). E2E: `tools/mesh-community-e2e.js`
- **Feed** (ab Funktionsstufe 62 des Handys, `src/renderer/feed.js`, Regeln in `feedlogic.js`; [Feed](../docs/feeds.md#computer-und-web-stufe-62)):
  Leiste „Feed“ nach „Status“ (Zahl neuer Beiträge) mit der Zeitleiste wie in der App – oben „Was gibt’s Neues?“ und die
  Hashtag-Chips als Filter, Beiträge als Karten: Fotos im Raster (1–4, Klick → Vollbild zum Durchblättern), Video mit Abspielknopf
  und Länge, Linkkarte, Reaktions-Chips, Herz und Schnellauswahl (Rechtsklick aufs Herz bzw. Smiley, „+“ = alle Emoji),
  Kommentieren, „Im Feed teilen“, „In Chat teilen“ (Auswahl wie beim Weiterleiten), ⋮ mit „Reaktionen“, „Löschen“ (auch fremde
  Kommentare unter eigenen Beiträgen) und „Beiträge von … ausblenden“. Seiten: Beitrag mit Kommentaren (Antworten mit Bezug,
  Enter sendet, Fotos bzw. Video über das Bild-Symbol oder Einfügen), Feed eines Kontos (Folgen/Angefragt/Folge ich, ausblenden,
  Chat öffnen), Personen (Folge ich · Follower · Kontakte, ⋮ → Ausgeblendete und „Wer darf mir folgen“, Follower entfernen), Hashtag; Esc führt eine Seite
  zurück. „Neuer Beitrag“ als Dialog: Text (2000 Zeichen), bis zu vier Fotos oder ein Video per Auswahl, Ablegen (auch auf die
  Zeitleiste) oder Einfügen – Fotos verkleinert das Handy, ein Video wandelt es um (der Dialog wartet nicht darauf). Im Chat
  wird eine Nachricht, deren Link ein geteilter Beitrag ist, zur Karte „Beitrag im Feed“ (Klick öffnet ihn im Feed), das Menü
  einer Nachricht bietet „Im Feed posten“ (Text, bis zu vier Fotos eines Albums, ein Video), die Info eines Kontakts zeigt
  „Feed“ mit „Folgen“ und seinen drei neuesten Beiträgen. Der Computer hält nichts selbst: Jede Seite fragt das Handy („feed“
  mit `action`), das Ereignis „feed“ sagt, wann neu zu holen ist. Ältere Handys: Leiste gesperrt, geteilte Beiträge bleiben
  Link und Linkvorschau (phonecompat.js, `feed`). **Ab Stufe 63** wie in der App seither: eigene Beiträge und Kommentare
  **bearbeiten** (⋮ → „Bearbeiten“, an der Karte „· bearbeitet“; Fotos, Video und Bezug bleiben, Erwähnungen wandern mit),
  **GIFs** posten (eine Datei allein, unverändert) und in der Karte in Schleife abspielen (Klick → Vollbild), ein **Video vor
  dem Posten zuschneiden** (Schere an der Vorschau, derselbe Editor wie beim Status, höchstens 3 Minuten), **Follower
  erwähnen** („@“ schlägt sie vor – im Dialog und im Kommentarfeld; im Text hervorgehoben, ein Klick öffnet den Feed des
  Kontos) und **Benachrichtigungen** zu neuen Followern, Folgeanfragen, Kommentaren, Antworten, Reaktionen und
  Erwähnungen (Ereignis „feedNotice“; wofür, bestimmen die Schalter des Handys unter Feed → Einstellungen, ob und mit Text
  die Einstellungen → Benachrichtigungen dieses Computers; je Beitrag und Art eine, ein
  Klick öffnet den Beitrag bzw. den Feed des Kontos; nicht, während der Feed offen und vorn ist; nur was während der
  Verbindung geschieht). Handys mit Stufe 62: nichts davon, ein GIF geht als Foto (phonecompat.js `feedEdit`, `feedMentions`,
  `feedGif`, `feedTrim`, `feedNotices`). **Ab Stufe 64**, was die App schon konnte: **Folge-Anfragen** annehmen bzw.
  ablehnen (Personen → Follower, obenan; Zahl am Reiter und an „Personen“; die Benachrichtigung „… möchte dir folgen“ führt
  dorthin), der **„Folge mir“-Link** im eigenen Feed (QR-Code, Link kopieren), **Suche** über der Zeitleiste (am Handy
  gesucht, Escape leert), **Feed-Einstellungen** des Handys (Zahnrad: wer mir folgen darf, Aufbewahrung, Videos automatisch,
  Benachrichtigungen je Art), **Teilen mit Kommentar** (Feld im Dialog, an der Karte über dem Original), der **Entwurf** des
  Handys in „Neuer Beitrag“ (lädt, speichert beim Tippen und Schließen, Posten leert), **„… blockieren“** am Beitrag (mit
  Rückfrage) und **Videos in der Karte** (am Handy fertig geladen und „automatisch abspielen“ an: stumm in Schleife, bis
  20 MB; Klick → Player mit Ton). Handys mit Stufe 63: nichts davon (phonecompat.js `feedRequests`, `feedFollowLink`,
  `feedSearch`, `feedSettings`, `feedBoostComment`, `feedDraft`, `feedBlock`, `feedInlineVideo`). **Ab Stufe 65:**
  **Umfragen** (in der Karte je Antwort eine Zeile mit Balken, Prozent und Zahl; abstimmen, ändern, noch einmal anklicken
  nimmt die Stimme zurück, „Umfrage beendet“ sperrt – auch an geteilten Abbildern; in „Neuer Beitrag“ das Umfrage-Symbol:
  2 bis 6 Antworten, Laufzeit 1/3/7 Tage oder ohne Ende, die Frage ist der Text), **geplante Beiträge** (Uhr in „Neuer
  Beitrag“ → „Später posten“: in 1 Stunde, heute 20 Uhr, morgen 8 Uhr, in 24 Stunden oder Datum und Uhrzeit mit dem Dialog
  der geplanten Nachrichten; Text, Fotos, Video bzw. GIF, Umfrage – das Handy kopiert die Uploads und postet zum Zeitpunkt,
  auch ohne Computer; im eigenen Feed die Liste „Geplant“ mit Zeit, Vorschaubild, „Jetzt posten“ und „Löschen“) und **Fotos
  in hoher Qualität** (Schalter unter Feed-Einstellungen → Medien mit demselben Hinweis wie in der App; beim Posten vom
  Computer gilt die Einstellung des Handys; Karte und Vollbild zeigen die volle Datei, sobald das Handy sie hat – in der
  Karte von selbst bis 8 MB –, sonst die Vorschau mit „Vorschau“ an der Kachel bzw. „Volle Qualität lädt …“ im Vollbild,
  das das Laden am Handy anstößt). Handys mit Stufe 64: nichts davon – eine Umfrage steht als Text da, ein Foto als
  Vorschau (phonecompat.js `feedPolls`, `feedSchedule`, `feedHqPhotos`). **Ab Stufe 66**, was die App seither dazubekam:
  **Mehrfachauswahl** (eckige Kästchen, jede Antwort schaltet für sich um, Anteile bezogen auf alle, die abgestimmt
  haben, „N Personen haben abgestimmt“; Schalter „Mehrfachauswahl“ beim Verfassen und Planen), die eigene **Umfrage
  vorzeitig beenden** (⋮ → „Umfrage beenden“, mit Rückfrage), **„Stimmen ansehen“** (⋮ bzw. ein Klick auf die Zahl der
  Stimmen: je Antwort die Namen – nur der Verfasser) und **geplante Beiträge bearbeiten** („Bearbeiten“ in der Liste
  „Geplant“: Text, Erwähnungen, Umfrage, Zeitpunkt; die Kopien der Fotos bzw. des Videos am Handy bleiben, fallen weg
  oder werden durch neue Dateien ersetzt – einzelne Fotos entfernen geht nur in der App). Handys mit Stufe 65: nichts
  davon (phonecompat.js `feedPollMulti`, `feedPollEnd`, `feedPollVoters`, `feedScheduleEdit`). **Große Dateien:** Was die
  Karte nicht von selbst lädt (Foto in hoher Qualität über 8 MB, Video über 20 MB, ein Foto, dessen volle Datei das
  Handy selbst noch nicht hat), trägt einen Knopf mit der Größe bzw. die Marke „HD“ – ein Klick lädt es mit Fortschritt
  in die Karte. E2E: `tools/feed-e2e.js`, im Browser `tools/feed-web-e2e.js`
- **KI-Assistent und Abwesenheit (ab Stufe 69):** Einstellungen > KI-Assistent (Schalter, Modell, Anweisungen, Nachdenken, Stimme,
  „Verbindung testen“), der Modus je Chat in der Info, „In Text umwandeln“ unter Sprachnachrichten, „Vorlesen“ im Menü einer Nachricht
  und Einstellungen > Abwesenheit zum Eintragen, Ändern und Beenden. Fragen an den KI-Server stellt nur das Handy; Adresse und Token
  kommen nie an den Computer (`src/renderer/assistant.js`, `assistantstate.js`). Handys mit Stufe 68: nichts davon (phonecompat.js
  `assistant`, `awayEdit`). E2E: `tools/assistant-e2e.js`
- **Geplante Nachrichten:** Rechtsklick auf Senden → „Senden planen“ (Datum und Uhrzeit); über dem
  Eingabefeld „Geplant: n“, rechts die Liste zum Bearbeiten, Löschen und sofort Senden. Gesendet
  wird vom Handy zum Zeitpunkt – auch wenn der Computer dann aus ist
- **Gruppeninfo:** ab 15 Mitgliedern ein Suchfeld „Mitglieder suchen“ (Name und Nummer bzw. Kennung, ohne Akzente,
  wie in der App); Netz-Gruppen zeigen die Zahl aller Mitglieder, große Matrix-Räume mit „… und 234 weitere
  Mitglieder“. Ab Stufe 22 wie in der App **Mitglieder verwalten**: Klick auf ein Mitglied → „Nachricht an …“,
  „Aus der Gruppe entfernen“, in Matrix „Bannen“ (mit Grund), „Mitglieder hinzufügen“ (Kontakte des Netzes bzw. per
  Nummer oder Kennung), Gebannte mit „Entbannen“, Eingeladene mit „Zurückziehen“
- **Info zu einem Mitglied** (ab Stufe 26) wie „Info anzeigen“ in der App: Klick auf ein Mitglied in der Gruppeninfo
  (als Admin bzw. mit Verwaltungsrechten im Menü „Info anzeigen“), auf Name oder Bild am Absender im Verlauf oder auf
  eine Erwähnung öffnet rechts die Info – bei MeshUp-Mitgliedern Kurzkennung, Info, gemeinsame Gruppen und Blockieren,
  bei Kontakten im Netz Plakette, Nummer und Online-Status; oben „Nachricht“ (bei MeshUp-Mitgliedern auch Sprach- und
  Videoanruf). Der Einzelchat entsteht erst beim Klick auf „Nachricht“; „Zurück“ führt zur Gruppeninfo mit Suche und
  Stelle. Nicht zu mir und nicht zu anonymen Mitgliedern. Ältere Handys: Klick öffnet wie bisher den Chat samt Info
- Neuer Chat mit Kontakten – ab Stufe 17 auch mit **Kontakten aus WhatsApp** (Abschnitt „Über WhatsApp“, der Chat
  entsteht über die Bridge wie beim Weiterleiten) –, **neue Gruppe**
- **Status:** ansehen, beantworten und liken (Herz neben „Antworten“), eigene Text- und
  Foto-Status posten – über „+“ oben bzw. „Mein Status“ (Menü „Fotos & Videos“, „Text“, „Aus der Zwischenablage“) in
  derselben Ansicht wie beim Senden (zuschneiden, mehrere auf einmal, je einer ein Status); ab Stufe 18 auch
  **Video-Status** und der **Status-Datenschutz** wie in der App (Meine Kontakte, … außer, Nur teilen mit; ⋮ oben bzw.
  die Pille unten links). Aufrufe samt Likes sehen; stummgeschaltete Kontakte eingeklappt ganz unten
  (Rechtsklick auf einen Status: stummschalten bzw. aufheben). Im Betrachter führen **Avatar und Name** eines fremden
  Status in den Chat mit dem Verfasser, ebenso „Chat öffnen“ im Menü ⋮ (dort auch Stummschalten) – ab Stufe 20 auch bei
  Status aus WhatsApp (der Einzelchat dort entsteht über die Bridge), ältere Handys nur bei MeshUp-Kontakten; Menü,
  Rückfrage und die Suche nach dem Chat halten den Status an. Klick auf das Status-Zitat einer
  Antwort öffnet den Status genau dort (sonst „Status nicht mehr verfügbar“). Solange ein Status offen ist, schaltet der
  Bildschirm nicht ab (am Computer powerSaveBlocker, im Browser Screen Wake Lock). Unterwegs zeigt „Mein Status“ wie die
  App einen Ring mit „Wird hochgeladen … %“ bzw. „Wird gesendet … %“. Lädt ein Foto-Status noch, steht die Zeit still
  (Ladekreis, nach 6 s „Dein Handy braucht etwas länger …“); schlägt es fehl, „Erneut versuchen“. Das nächste Foto lädt
  schon vorher. Die Übersicht wie in der App: ein Bogen je Status ums Profilbild (ungesehene im Farbverlauf, gesehene
  grau), Chips „Alle“, „MeshUp“ und je Netz, sobald Status aus einem anderen Netz da sind. **Ziehen & Ablegen:** Fotos und
  Videos auf die Status-Übersicht (bzw. die leere Seite daneben, solange kein Chat offen ist) ziehen zeigt „Fotos oder
  Videos hier ablegen für einen neuen Status“ und öffnet beim Ablegen dieselbe Ansicht wie „Fotos & Videos“ (mehrere werden
  je ein Status, Videos ab Stufe 18); andere Dateien nur mit dem Hinweis „Nur Fotos und Videos können ein Status werden“.
  Ein offener Chat daneben nimmt Dateien weiter selbst an
- **Status-Editor wie in der App** (`renderer/storyeditor.js`, Maße, Farben und Schriften in `renderer/storylayers.js`, Karten in
  `renderer/storycards.js`, Auswahl von Wetter und Musik in `renderer/storypickers.js`): Foto, Video oder – beim Textstatus – eine
  Farbfläche 9:16, schwarz und groß, oben rechts runde Werkzeuge
  - **Text:** beliebig viele, zehn Schriften, Schnitt und Ausrichtung, 27 Farben und eine eigene, Umrandung, Hintergrund, Neon oder
    Schatten mit Farbe, Stärke und Deckkraft, Größe am Regler links. Klick auf einen Text schreibt ihn neu, auf der Farbfläche
    schreibt ein Klick daneben einen weiteren
  - **Zeichnen:** Stift, Marker, Neon, Radierer, Strichbreite am Regler; Rückgängig (Strg+Z)
  - **Emojis, Sticker, Fotos, Wetter und Musik** als Ebenen. Wetter und Musik fragt das Handy ab (ab Stufe 68; die Schalter unter
    Einstellungen → Erweitert am Handy gelten auch hier); der Computer bekommt nur das Ergebnis, nie Adresse oder Token des
    Musikservers. Klick auf eine Karte wechselt zwischen breit und 1:1
  - **Ebenen** ziehen (rastet in der Mitte ein; unten auf den Papierkorb entfernt), am Griff bzw. mit dem Mausrad vergrößern, am
    oberen Griff bzw. mit Umschalt + Mausrad drehen (rastet bei 0°/90° ein, Alt hält es aus); per Tastatur Tab, Pfeiltasten, + − und
    [ ], Enter, Entf. Zuschneiden nur, solange nichts darauf liegt. Wer etwas Angefangenes schließt, wird vorher gefragt
  - **Was hinausgeht:** Fotos und Farbflächen zeichnet der Computer mit derselben Routine fertig, die auch die Vorschau zeichnet
    (`paintAll`), und schickt ein gewöhnliches Foto – das geht mit jedem Handy. Schlichter Text auf einer Farbe bleibt ein echter
    Textstatus; Texte mit Link stehen zusätzlich in der Bildunterschrift. Mit Musik macht das Handy ein Video daraus. Über ein Video
    legt es ab Stufe 68 das mitgeschickte durchsichtige Bild; an Handys der Stufen 40 bis 67 gehen Ebenen als Daten im bisherigen
    Umfang (Text mit Umrandung oder Kasten, Emojis, Sticker, Stift), darunter sind sie bei Videos gesperrt
- **Anrufe:** Sprach- und Videoanrufe annehmen, ablehnen und selbst anrufen (Knöpfe im
  Chatkopf), Gruppenanrufe als Sprach- oder **Videoanruf** starten (Auswahl wie in der App) und
  laufenden **beitreten**, **Bildschirm teilen**, stumm, Kamera an/aus, **Gerät wechseln** –
  mitten im Anruf aufs Handy geben oder hierher holen (siehe Anrufe)
- Tipp-Anzeige beim Gegenüber, Benachrichtigungen, Zähler am Symbol; was man am Computer liest,
  verschwindet auch aus den Benachrichtigungen des Handys. Benachrichtigungen zu Nachrichten,
  Anrufen und Notrufen zeigen unter Windows und Linux das **Profilbild** des Absenders bzw. der
  Gruppe, rund ausgeschnitten (ohne Profilbild das Symbol von MeshUp)
- **Benachrichtigungen wie bei WhatsApp Desktop** (`renderer/notifyrules.js`, `main/chatnotes.js`):
  nur zu neuen, ungelesenen, fremden Nachrichten in nicht stummen Chats, nicht zum offenen Chat bei
  Fenster vorn; je Nachricht höchstens einmal (gemerkt über die ID der letzten Nachricht, `lastId`,
  auch über ein neues Verbinden hinweg); kein **Rückstau** – nach dem Verbinden nur, was höchstens eine
  Minute vorher ankam. Je Chat **eine** Benachrichtigung, die nächste Nachricht ersetzt sie (Windows
  und macOS über dieselbe Kennung, Linux schließt die alte). **Am Handy gelesen** (oder hier, stumm
  geschaltet, Chat weg): Sie verschwindet – auch aus der Liste der Arbeitsfläche, deren Zahl Docks
  wie Ubuntu Dock und Dash to Dock zeigen. **Zähler am Symbol** = ungelesene Nachrichten in nicht
  stummen Chats, wie in der App: macOS im Dock, Linux über die LauncherEntry-Schnittstelle (passend zu
  `meshup.desktop`), bei 0 weg. Getrennt vom Handy bleibt der letzte Stand stehen (wie die Chatliste);
  abgemeldet bzw. beendet verschwinden Zähler und Benachrichtigungen
- **Notrufe:** Empfängt das Handy einen Notruf (von einem Kontakt oder aus der Nähe), zeigt MeshUp
  ihn sofort – Hinweisfenster mit Name, Text, Herkunft und Standort (OpenStreetMap im Browser),
  „Gesehen“ und „Ich komme“ antworten über das Handy; dazu Systembenachrichtigung und Blinken, auch
  wenn das Fenster versteckt ist (siehe Notrufe)
- **Symbol im Infobereich** (Windows, Linux): Klick zeigt bzw. verbirgt das Fenster, roter Punkt bei
  ungelesenen Nachrichten (Windows zusätzlich an der Taskleiste). Schließen lässt MeshUp dort weiter
  laufen, „MeshUp beenden“ im Menü des Symbols beendet. **Am Mac in der Menüleiste:** einfarbiges Symbol
  (Template – macOS färbt es wie die anderen, hell wie dunkel; `src/assets/trayTemplate.png`, @2x), daneben die Zahl
  der Ungelesenen; ein Klick öffnet das Menü (MeshUp öffnen, Ungelesene, Beenden), das Dock zeigt die Zahl ebenfalls
- **Aktualisiert sich selbst** als AppImage, unter Windows und am Mac (siehe Automatische Updates)
- **Im App-Menü und Dock** auch als AppImage unter Linux: trägt sich selbst ein, damit das Dock das
  richtige Symbol zeigt und sich MeshUp anheften lässt; abschaltbar unter Einstellungen → Allgemein (siehe Linux: AppImage im
  App-Menü und Dock)
- **Beim Anmelden starten** (Linux, Windows, macOS), Standard an: MeshUp startet **im Infobereich** – nur das Symbol
  erscheint (am Mac im Dock), das Fenster bleibt zu, Benachrichtigungen kommen trotzdem. Beides abschaltbar unter
  Einstellungen → Allgemein (siehe Autostart)
- **Verbindung, die hält:** Schläft das Handy oder verschwindet es, merkt der Computer das binnen
  20 bis 45 Sekunden und sagt es ehrlich („Handy schläft – verbinde neu …“); nach dem Aufwachen
  verbindet sich das Handy in wenigen Sekunden neu. Im Push-Modus weckt der Computer ein
  schlafendes Handy selbst (siehe Verbindung zum Handy)
- **Veraltete App auf dem Handy:** klarer Hinweis mit Link zur Nightly, nicht verfügbare Knöpfe
  sind gesperrt und sagen warum; **anderes Handy:** dezenter Hinweis und „Neu koppeln“
- **Aufbau wie WhatsApp Web** (`renderer/nav.js`): links eine Leiste mit Chats (Zahl der Chats mit Ungelesenem),
  Status (Punkt bei neuen), Feed (Punkt bei neuen Beiträgen), Anrufe (Zahl neuer verpasster) und Communitys (Zahl offener
  Einladungen), unten Einstellungen
  und das eigene Profilbild – im
  schmalen Fenster wird sie zur Leiste unten wie in der App. Beim Start ein **Ladebildschirm** (`renderer/boot.js`:
  Logo, „Deine Chats werden geladen …“ bzw. „Verbinde mit …“, Fortschritt, „Ende-zu-Ende-verschlüsselt“), bis die
  Chatliste vom Handy da ist – höchstens 9 s, dann erklärt der Hinweis links, worauf MeshUp wartet. Farben wie die App
  (`ui/theme/Theme.kt`, hell und dunkel), Schrift Roboto wie die App (mitgeliefert in `renderer/fonts/`, siehe
  Lizenzhinweise). Am Computer eine **eigene Titelleiste** im Design (`renderer/titlebar.js`): Logo, Name und runde
  Knöpfe zum Minimieren, Maximieren und Schließen (am Mac die Ampel des Systems). **Auswahlfelder** (etwa das Netz bei
  „Neue Community“, das Ziel im Sticker-Editor) zeichnet MeshUp selbst statt der Systemliste von `<select>`
  (`renderer/meshselect.js`): Feld wie die Eingabefelder, Liste im Stil der Menüs mit Haken am gewählten Eintrag, auch über
  Dialogen, hell wie dunkel lesbar; Tastatur wie bei `<select>` (Pfeile, Pos1/Ende, Enter, Escape schließt nur die Liste)
- **Einstellungen** (Leiste links): **Design** als eigener Punkt oben (System, Hell, Dunkel – darunter steht, was
  gerade gilt; bis 2026-10 unter „Chats“), Emoticons → Emojis, Animationen; Benachrichtigungen an
  bzw. aus und mit bzw. ohne Text der Nachricht (im Browser dazu die Erlaubnis der Seite); das verknüpfte Handy (neu
  koppeln, entkoppeln bzw. abmelden), Tastaturkürzel, Hilfe und Info (Version, Updates, Lizenz); am Computer dazu
  Allgemein (Beim Anmelden starten, Im Infobereich starten, Im App-Menü anzeigen). Gemerkt auf
  diesem Computer bzw. in diesem Browser
- **Audio** (Einstellungen → Audio, `src/renderer/audiodevices.js`): Aufnahme- und Wiedergabegerät wählen – Mikrofon
  bzw. Lautsprecher oder Kopfhörer, vorn „Systemstandard (Name)“. Gilt für alles mit Ton: Sprachnachrichten aufnehmen und
  abspielen, Anrufe samt Klingel- und Freizeichen, Videos, Videonotizen, Musik und Status. Darunter „Mikrofon testen“ mit
  Pegel und „Testton abspielen“. Gemerkt werden ID und Name (findet das Gerät auch nach neuer ID wieder); ist das gewählte
  nicht angeschlossen, steht es als „nicht angeschlossen“ da und MeshUp nimmt das Standardgerät, bis es wieder da ist.
  Während eines Anrufs wechselt das Mikrofon mit, ohne dass der Anruf abbricht (auch beim Ab- und Anstecken eines
  Headsets). Im Browser fragt die Seite einmal nach dem Mikrofon, damit sie die Geräte nennen kann; ohne
  `setSinkId` (Safari) bleibt nur das Mikrofon zur Wahl, ohne `AudioContext.setSinkId` (Firefox) laufen Anrufe über das
  Standardgerät
- **Profil bearbeiten** (Stufe 16): Name, Info und Profilbild (hochladen, entfernen, ansehen) – das Handy speichert und
  verteilt sie wie der Profil-Editor der App; dazu die MeshUp-ID zum Kopieren
- **Anrufliste** (Stufe 16) wie in der App: Richtung als Pfeil, verpasste rot, gleiche hintereinander als „(2)“, Dauer;
  Klick öffnet den Chat, rechts erneut anrufen. Neue verpasste zählt die Leiste links
- **Medien, Links und Doks** (Stufe 16, `renderer/gallery.js`) in der Kontakt-, Gruppen- und Netz-Info: Anzahl und die
  neuesten Fotos, ein Klick öffnet die Übersicht in der Leiste rechts – Fotos und Videos nach Monaten (Vollbild zum
  Blättern, „Im Chat zeigen“), Dokumente (öffnen, speichern) und Links (mit Vorschaubild); seitenweise vom Handy – Bilder nur
  für sichtbare Kacheln und höchstens vier zugleich, sonst liefen Anfragen ins Zeitlimit; was nicht kommt, zeigt ein
  Symbol (Klick: noch einmal)
- **Flüssig wie WhatsApp Web** (`renderer/motion.js`): Chatwechsel, neue Nachrichten, Menüs, Dialoge, Hinweise,
  die Leiste rechts und die Emoji-Auswahl blenden kurz ein und aus (nur transform/opacity, 120–240 ms); rückt
  ein Chat nach oben, gleitet die Chatliste nach, Plaketten erscheinen und verschwinden weich. Ein schon geöffneter
  Chat steht beim Zurückwechseln sofort da, an der gemerkten Stelle; beim ersten Öffnen Platzhalter statt leerer
  Fläche. Neue Stände vom Handy zeichnen nur, was sich geändert hat (ein neuer Haken tauscht nur den Haken – Hover,
  Textauswahl und laufende Wiedergabe bleiben). Folgt „weniger Bewegung“ des Systems und lässt sich in den
  Einstellungen (Chats) unter „Animationen“ abschalten. Im Browser auch am Handy benutzbar (schmales Fenster: Chatliste oder Gespräch)

## Download (Nightly)

Nach jedem Push auf `main` gebaut, zusammen mit der APK im Release
[`nightly`](https://git.3dns.eu/dom1nic/meshup/releases/tag/nightly):

- **Linux:** [meshup-desktop-nightly-x86_64.AppImage](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-x86_64.AppImage)
  bzw. für ARM (arm64/aarch64, etwa Raspberry Pi 4/5 oder Snapdragon-Laptops)
  [meshup-desktop-nightly-arm64.AppImage](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-arm64.AppImage)
  – ausführbar machen (`chmod +x meshup-desktop-nightly-*.AppImage`) und starten; beim
  ersten Start trägt sie sich ins App-Menü ein (siehe [Linux: AppImage im App-Menü und Dock](#linux-appimage-im-app-menü-und-dock))
- **Windows:** [meshup-desktop-nightly-setup.exe](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-setup.exe)
  – nicht signiert, daher fragt SmartScreen beim ersten Mal nach („Weitere Informationen“ →
  „Trotzdem ausführen“)

- **Mac:** [Apple Silicon (arm64)](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-mac-arm64.dmg)
  bzw. [Intel (x64)](https://git.3dns.eu/dom1nic/meshup/releases/download/nightly/meshup-desktop-nightly-mac-x64.dmg)
  – MeshUp in „Programme“ ziehen. Ohne Developer-ID-Zertifikat ist die App nur ad hoc signiert: einmal im Terminal
  `xattr -cr /Applications/MeshUp.app`, danach startet sie normal. macOS fragt beim ersten Mal nach Mikrofon, Kamera,
  lokalem Netz und dem Schlüsselbund („MeshUp Safe Storage“ – damit schützt MeshUp seinen Schlüssel); ad hoc signiert
  fragt es nach jedem Update erneut nach dem Schlüsselbund, mit Developer ID nicht. Gebaut auf dem eigenen Mac-Runner
  (siehe [macOS](#macos)), daher manchmal etwas später fertig als Linux und Windows

Alle aktualisieren sich danach selbst (siehe unten).

## Starten

```bash
cd desktop
npm install
npm start
```

Koppeln: In MeshUp auf dem Handy **Menü ⋮ → Verknüpfte Geräte → Gerät hinzufügen** und den
QR-Code scannen. Handy und Computer müssen sich im selben Netz erreichen (WLAN, VPN,
Tailscale …). Das Handy findet den Computer danach auch bei neuer Adresse wieder (mDNS).

Installationspakete (AppImage/deb, unter Windows NSIS, unter macOS dmg und zip):

```bash
npm run dist
npx electron-builder --win nsis   # Windows-Installer unter Linux: braucht Wine samt wine32
npx electron-builder --mac --config electron-builder.mac.cjs   # am Mac: dmg + zip für arm64 und x64, ad hoc signiert
```

Am Mac nicht aus einem Ordner von OneDrive, iCloud & Co. bauen: Deren Finder-Metadaten an den Dateien lässt codesign
scheitern („resource fork, Finder information, or similar detritus not allowed“).

## Linux: AppImage im App-Menü und Dock

Eine AppImage bringt keine `.desktop`-Datei mit. GNOME, KDE und Co. ordnen ein Fenster aber über
seine Wayland-app_id bzw. X11-WM_CLASS einer `.desktop`-Datei zu – ohne sie zeigt das Dock nur ein
Standardsymbol, und anheften geht nicht. Darum (`src/main/desktopentry.js`):

- **Fenster-ID:** `desktopName` in `package.json` ist `meshup.desktop`. Electron setzt daraus
  `CHROME_DESKTOP`, die Wayland-app_id `meshup` und unter X11 `WM_CLASS` = `"meshup", "meshup"`
  (nachgeprüft mit Electron 44: `WAYLAND_DEBUG` zeigt `set_app_id("meshup")`, `xprop` die WM_CLASS).
  `StartupWMClass=meshup` deckt X11 ab, unter Wayland passt zusätzlich der Dateiname zur app_id.
- **Beim Start als AppImage** legt MeshUp an bzw. bringt auf den neuen Stand (`$XDG_DATA_HOME`,
  Standard `~/.local/share`):
  - `applications/meshup.desktop` – Name, Comment (en/de), `Exec="<Pfad der AppImage>" %U`
    (Leerzeichen und Sonderzeichen nach der Desktop Entry Spec maskiert), `TryExec`, `Icon=meshup`,
    `StartupWMClass=meshup`, `Categories=Network;InstantMessaging;Chat;`, `Terminal=false`,
    `StartupNotify=true`. Kein `MimeType=x-scheme-handler/meshup`: `meshup://link?…` steht nur im
    Kopplungs-QR-Code für das Handy; der Computer kann mit solchen Links nichts anfangen.
  - `icons/hicolor/<n>x<n>/apps/meshup.png` für 48, 64, 128, 256 und 512 (aus `src/assets/icon.png`)
    und `icons/hicolor/scalable/apps/meshup.svg`.

  Geschrieben wird nur, wenn sich der Pfad der AppImage oder das Symbol ändern – nach einem Auto-Update
  meist gar nicht; wird die AppImage verschoben, zieht der nächste Start nach (bis dahin blendet
  `TryExec` den alten Eintrag aus). Danach werden `update-desktop-database` und
  `gtk-update-icon-cache` aufgerufen, falls installiert und ihr Cache dort schon existiert – einen neuen
  Cache legt MeshUp nicht an, weil GTK dessen Alter nur am obersten Ordner misst und ein ungepflegter
  Cache später Symbole anderer Programme verstecken würde. Fehler landen nur im Protokoll.
- **Abschalten:** Einstellungen → Allgemein → **Im App-Menü anzeigen** (aus) oder `MESHUP_NO_DESKTOP_INTEGRATION=1`
  – beides entfernt Eintrag und Symbole wieder. Das Symbol im Infobereich wäre der falsche Ort dafür,
  denn GNOME zeigt den Infobereich ohne Erweiterung gar nicht. Wer
  die AppImage schon mit AppImageLauncher oder Gear Lever einbindet, schaltet es hier aus. Eine
  `meshup.desktop` ohne `X-MeshUp-AppImage=true` (also nicht von MeshUp) bleibt unangetastet.
- **Nicht** angelegt wird im deb-Paket (es installiert seine eigene `/usr/share/applications/meshup.desktop`
  mit `StartupWMClass=meshup` und `Icon=meshup-desktop` – `linux.syncDesktopName`), beim Entwickeln
  (`npm start`), in Testläufen (`MESHUP_HIDDEN`, `MESHUP_SCREENSHOT`) und wenn `APPIMAGE` nur geerbt
  ist, etwa aus dem Terminal von VSCodium (selbst eine AppImage). Zum Testen gibt es
  `MESHUP_DESKTOP_INTEGRATION=1` – wirkt nur zusammen mit einem eigenen, absoluten `XDG_DATA_HOME`.
- **Fenster- und Infobereichssymbol:** Fenster und Infobereich tragen `src/assets/icon.png` (das
  Fenster unter X11 als `_NET_WM_ICON` in 512 px – das zeigen Alt+Tab und Fensterlisten); unter
  Wayland gibt es kein Fenstersymbol, dort kommt es aus der `.desktop`-Datei.

## Autostart

Einstellungen → Allgemein → **Beim Anmelden starten** (`src/main/autostart.js`, Schalter in
`src/renderer/autostart.js`). **Standard an:** Beim ersten Start (Merker `autostartDefault` in `flags.json`) schaltet
MeshUp den Autostart einmal ein – auch nach einem Update von einer Fassung ohne Autostart. Danach gilt nur noch die
Einstellung, ausgeschaltet bleibt aus. Ob er an ist, liest MeshUp jedes Mal beim System nach – wer den Eintrag dort
entfernt, sieht das auch hier.

- **Linux:** `autostart/meshup.desktop` in `$XDG_CONFIG_HOME` (Standard `~/.config`), das starten GNOME, KDE, Xfce & Co.
  beim Anmelden. `Exec="<Pfad der AppImage>" --autostart` (im deb-Paket `/opt/MeshUp/meshup`), `TryExec`,
  `Icon=meshup`, `StartupWMClass=meshup`, `StartupNotify=false`, `X-GNOME-Autostart-enabled=true`,
  `X-MeshUp-Autostart=true`. Wird die AppImage verschoben, zieht der nächste Start `Exec` nach. In der Arbeitsfläche
  abgeschaltet (KDE `Hidden=true`, GNOME `X-GNOME-Autostart-enabled=false`) gilt als aus. Eine `meshup.desktop` ohne
  `X-MeshUp-Autostart=true` bleibt unangetastet (der Schalter meldet das). Nicht verfügbar beim Entwickeln
  (`npm start`) und aus einer AppImage ohne gültige `APPIMAGE` – der Pfad unter `/tmp/.mount_…` gilt nur bis zum
  Beenden.
- **Windows:** Eintrag unter `…\CurrentVersion\Run` über `app.setLoginItemSettings` (mit `--autostart`); im
  Task-Manager deaktiviert gilt als aus, Einschalten gibt ihn wieder frei.
- **macOS:** Anmeldeobjekt über `app.setLoginItemSettings` (ab macOS 13 SMAppService – muss es erst in den
  Systemeinstellungen erlaubt werden, sagt MeshUp das). Beim Anmelden gestartet erkennt MeshUp an `wasOpenedAtLogin`.
- **Im Infobereich starten** (am Mac „Im Hintergrund starten“; Standard an, Merker `autostartShowWindow` in
  `flags.json`): Nach dem Autostart bleibt
  das Fenster zu, MeshUp läuft mit dem Symbol im Infobereich (am Mac im Dock) und benachrichtigt wie gewohnt. Ohne
  Symbol im Infobereich ist der Schalter gesperrt – das Fenster ginge sonst nie auf. Entschieden wird erst beim Start,
  Umschalten schreibt den Eintrag nicht neu. Ruft der Autostart ein schon laufendes MeshUp auf, bleibt es, wie es ist.
- Zum Testen: `MESHUP_AUTOSTART_TEST=1` mit eigenem, absolutem `XDG_CONFIG_HOME` und `MESHUP_AUTOSTART_EXEC=<Pfad>`
  (Linux, auch ohne Paket und in unsichtbaren Läufen).

## Proxy

Einstellungen → **Proxy** (nur am Computer, nicht im Browser): Schalter „Proxy verwenden“, Art **SOCKS5** oder **HTTP**
(CONNECT), Server, Port, optional Nutzername und Passwort, „Verbindung testen“ (meldet sich über den Proxy am Mesh-Node an –
mit einem Wegwerf-Schlüssel, so antwortet sicher der Node). Für Tor: SOCKS5, `127.0.0.1`, Port 9050 (Tor Browser 9150).
Gespeichert in `proxy.json` im Datenordner (0600), das Passwort mit dem Schlüsselbund des Systems verschlüsselt, wo möglich.

- **Was darüber geht:** alles, was MeshUp an diesem Computer selbst ins Internet schickt – die Verbindung zum Mesh-Node
  („Computer unterwegs“, Steuer- und Datenverbindungen), Weckrufe ans Handy, Updates (electron-updater), und was Chromium
  sonst lädt. Das Ziel geht als Name an den Proxy (SOCKS5 Adressart 3 bzw. `CONNECT host:port`): kein DNS am Computer.
- **Direkt bleibt:** das Handy im selben WLAN (es verbindet sich zu uns; mDNS), Loopback und Links, die im Browser des
  Systems aufgehen.
- **Fail-closed:** Ist der Proxy an, gibt es keinen Rückfall auf direkt – ist er nicht erreichbar (oder die Angabe
  unvollständig), geht nichts raus. Umschalten gilt sofort: Verbindungen zum Node und Tunnel gehen zu und bauen sich auf
  dem neuen Weg neu auf.
- **Aufbau:** `src/main/proxy.js` ist eine wörtliche Kopie von `meshup_node/gateway/src/proxy.js` (SOCKS5 nach RFC 1928/1929, HTTP
  CONNECT, fetch über den Proxy; `test/proxy.test.js` hält beide gleich). `src/main/proxynet.js` hält Einstellung und Wege:
  Node.js im Hauptprozess direkt über `proxy.js`; Chromium kann SOCKS5 nicht mit Anmeldung, deshalb zeigen alle Sitzungen
  (auch die von electron-updater und Abrufe ohne Sitzung, `app.setProxy`) auf einen Weiterleiter auf `127.0.0.1:<zufällig>`,
  der über `proxy.js` tunnelt. Er verlangt zufällige Zugangsdaten, die nur MeshUp kennt (Ereignis `login`) – andere
  Programme am Rechner nutzen ihn nicht als offenen Zugang zum Proxy. Seite: `src/renderer/proxy.js`.

## Automatische Updates

Die AppImage, die Windows-Installation und die Mac-App aktualisieren sich selbst (`src/main/updater.js`,
electron-updater). Kurz nach dem Start und danach alle vier Stunden – nach einem Fehler schon
nach einer halben Stunde, nach dem Aufwachen sofort – liest MeshUp `latest-linux.yml` (auf arm64
`latest-linux-arm64.yml`), `latest.yml` bzw. `latest-mac.yml` aus dem Release `nightly`. Ist dort eine höhere Version, lädt sie im Hintergrund
(die AppImage holt nur die geänderten Blöcke) und oben in der Chatliste bzw. über der
Kopplungskarte steht „Update bereit“. **Neu starten** installiert sofort, sonst geschieht es
beim nächsten Beenden („MeshUp beenden“ am Symbol im Infobereich – Schließen des Fensters
genügt dann nicht). Im Menü ⋮ stehen die Version und **Nach Updates suchen**
(`src/renderer/update.js`).

- Die Version ist `0.1.<Zahl der Commits auf main>` und steigt mit jedem Push; Major und Minor
  kommen aus `package.json`.
- Die Dateinamen tragen keine Version, die AppImage wird an Ort und Stelle ersetzt. Unter
  Windows installiert der Installer still über die vorhandene Installation.
- Nicht aktualisiert werden `npm start`, entpackte Builds und das deb-Paket (das gibt es nur
  über `npm run dist`).
- **Mac:** Mit Developer ID signiert installiert Squirrel.Mac wie üblich. Ad hoc signiert (ohne Zertifikat) spielt
  Squirrel.Mac nichts ein – dann lädt und prüft electron-updater das zip (sha512) wie sonst, und nach dem Beenden tauscht
  ein kleines Skript das Bündel aus und öffnet MeshUp wieder (`src/main/macupdate.js`, aus Unified Remote Manager;
  Protokoll in `~/Library/Logs/MeshUp/update.log`). Das geht nur, wo MeshUp schreiben darf: aus dem Disk-Image oder
  in Quarantäne (App Translocation) gestartet, steht in Einstellungen → Hilfe „MeshUp in den Ordner Programme ziehen“.
  Ein Intel-Build auf Apple Silicon wechselt dabei zum passenden.
- `MESHUP_NO_UPDATE=1` schaltet die Prüfung ab, `MESHUP_UPDATE_URL=<Adresse>` fragt einen
  anderen Server statt des Nightly-Releases.

Ausprobieren ohne Release: zwei Builds mit verschiedener Version und ein lokaler Server.

```bash
npx electron-builder --linux AppImage --publish never -c.extraMetadata.version=0.1.900 -c.directories.output=dist/alt
npx electron-builder --linux AppImage --publish never -c.extraMetadata.version=0.1.901 -c.directories.output=dist/neu
python3 -m http.server -d dist/neu 8080 &
MESHUP_UPDATE_URL=http://127.0.0.1:8080/ MESHUP_DATA_DIR=/tmp/meshup-test ./dist/alt/MeshUp-0.1.900.AppImage
```

Der Workflow „Desktop Nightly“ ([`.gitea/workflows/desktop.yml`](../.gitea/workflows/desktop.yml)) läuft
unabhängig von der App und nur von Hand (`npm ci`, `npm test`, Wine aus den
Ubuntu-Paketen für den Windows-Installer), und hängt AppImage, Installer, `latest*.yml` und die Blockmap an das
Release `nightly`; weitere Secrets braucht er nicht.

## macOS

Der Workflow „Desktop Nightly macOS“ ([`.gitea/workflows/desktop-mac.yml`](../.gitea/workflows/desktop-mac.yml),
nach dem Vorbild von Unified Remote Manager) läuft nach jedem Push auf `main`, der `desktop/` betrifft, und von Hand
auf dem eigenen Runner `macos-arm64` – getrennt von „Desktop Nightly“, damit Linux und Windows nicht auf den Mac warten. Er baut dmg und zip für Apple Silicon und Intel
(`electron-builder.mac.cjs` über `package.json` → `build`) und hängt sie mit `latest-mac.yml` und den Blockmaps an das
Release `nightly` (eigener Abschnitt im Release-Text, mit Commit und Datum).

- **Signieren:** Mit den Secrets `MAC_CSC_LINK` (Developer-ID-Zertifikat als .p12, base64) und `MAC_CSC_KEY_PASSWORD`
  legt der Workflow einen eigenen Schlüsselbund an und signiert mit Hardened Runtime (`mac/entitlements.plist`: JIT,
  Mikrofon, Kamera); mit `APPLE_ID`, `APPLE_APP_SPECIFIC_PASSWORD`, `APPLE_TEAM_ID` und der Variable
  `MAC_NOTARIZE=true` auch notarisiert. Ohne Zertifikat ad hoc („-“) – Apple Silicon startet gar nicht signierten Code
  nicht.
- **Datenschutz-Rückfragen:** Mikrofon, Kamera und lokales Netz (Bonjour `_meshup-desktop._tcp`) mit eigenem Text auf
  Englisch (`build.mac.extendInfo`) und Deutsch (`mac/de.lproj/InfoPlist.strings`).
- **Symbole:** `src/assets/icon-mac.png` im Raster von Apple (Fläche 824 von 1024, Schatten) für Dock und Finder, dazu
  das Template-Symbol der Menüleiste – beide zeichnet `npx electron tools/build-mac-icons.js` aus den Pfaden des Logos.
- **Titelleiste:** wie unter Windows und Linux die eigene Leiste im Design; die Ampelknöpfe des Systems sitzen darin
  (`trafficLightPosition` 14/12, mittig in der 40 px hohen Leiste), Logo und Name gleich daneben. Im Vollbild blendet
  macOS die Ampel aus, dann rückt die Leiste nach links.
- **Menüleiste und Dock:** Schließen des Fensters lässt MeshUp in der Menüleiste weiterlaufen (einmal ein Hinweis
  dazu), ein Klick aufs Dock öffnet es wieder; ⌘Q beendet.

## Anrufe

Der Anruf läuft im CallManager des Handys (Signalisierung, Verbindung zur Gegenseite,
Verschlüsselung); der Computer ist nur Mikrofon, Lautsprecher, Kamera und Bildschirm. Es klingelt
auf Handy und Computer – wo angenommen wird, laufen Ton und Bild, und das lässt sich mitten im
Anruf wechseln. Läuft der Anruf auf dem Handy, zeigt oben eine schmale Leiste „Anruf läuft auf
dem Handy · Hierher holen · Auflegen“; die Anrufansicht lässt sich ebenso zur Leiste
verkleinern (Esc). Anruf-Knöpfe gibt es nur, wenn die App auf dem Handy Anrufe über den Computer
kann (`calls` im Hello).

- **Ton** (`src/renderer/callaudio.js`, `callworklet.js`): AudioContext mit 16 kHz, Mikrofon mit
  Echo- und Rauschunterdrückung und automatischer Lautstärke. Ein AudioWorklet kodiert
  20-ms-Blöcke als IMA-ADPCM wie die App; vom Handy kommt der Ton je Teilnehmer in einen eigenen
  Jitterpuffer (wie `CallAudio.kt`/`JitterControl.kt`: 60 ms Vorlauf, bis 320 ms, Verdecken,
  Abbau von Überschuss in Sprechpausen) und wird gemischt; die Pegel zeigen, wer gerade spricht.
  Klingeln, Freizeichen (425 Hz wie in der App) und das Piepen beim Wiederverbinden werden mit
  WebAudio erzeugt.
- **Bild** (`src/renderer/callvideo.js`, wie `VideoSender.kt`/`VideoReceiver.kt`): Ein Sender
  für das eigene Bild – Kamera → WebCodecs-H.264 (Constrained Baseline, Annex B, Echtzeit) in der
  Größe des Profils (auf Vielfache von 16), SPS/PPS als `config` getrennt wie MediaCodec in der
  App, Fragmente nach `VideoPackets.kt`. Im Gruppen-Videoanruf geht dasselbe Bild einmal ans
  Handy, das es an alle verteilt; das Profil schickt das Handy mit (der langsamste Weg
  entscheidet: 480×360 bzw. über Mesh-Nodes 320×240). Empfangen wird je Absender (`k` aus `cv`)
  mit eigenem VideoReassembler, Decoder und eigener Stau-Erkennung; Schlüsselbild bzw. „bitte
  langsamer“ gehen per `callSignal {type, to}` an genau diesen Absender. Gezeichnet wird mit der
  Drehung des Senders – Kamerabilder füllen die Fläche, geteilte Bildschirme (Flag Bit 2)
  erscheinen ganz mit Rändern. Bitrate wie in der App: bei Stau (`callSlow`) oder verworfenem
  Bild auf 70 % (mindestens ein Viertel), danach langsam wieder hoch; Schlüsselbild auf
  Anforderung höchstens einmal pro Sekunde, sonst alle 2 s.
- **Gruppen-Video** (`src/renderer/call.js`): Raster wie in der App – ich zuerst, dann wer drin
  ist, je zwei Kacheln pro Reihe (4:3, so groß wie die Fläche hergibt); eine Kachel zeigt das Bild
  oder Profilbild und Namen, beim Sprechen einen Ring, bei mir das Stumm-Symbol. Wer noch klingelt
  oder verbindet, steht klein darunter. Gestartet wird über eine Auswahl wie `GroupCallDialog`
  (`callStart {chat, video, members}`; Videoanrufe mit höchstens vier, das Handy prüft nach),
  beigetreten wie bisher – ob mit Bild, sagt der Stand vom Handy.
- **Bildschirm teilen** (1:1 und Gruppe): `getDisplayMedia` → `ScreenPicker` im Hauptprozess
  (`session.setDisplayMediaRequestHandler`). Unter Wayland (`XDG_SESSION_TYPE=wayland` und
  `WAYLAND_DISPLAY`, wie WebRTC) zeigt `desktopCapturer` die Auswahl des Systems (PipeWire-Portal)
  und die gewählte Quelle gilt direkt – auch wenn Electron danach Bildschirm und Fenster liefert,
  eine zweite, eigene Auswahl gibt es dort nie (`screenChoice`); unter Windows und X11 wählt
  man Bildschirm oder Fenster in einem eigenen Dialog mit Vorschaubildern (das MeshUp-Fenster
  selbst steht nicht zur Wahl), unter macOS 15+ in der Auswahl des Systems. Kodiert wird mit dem
  Bildschirm-Profil aus dem Kamera-Profil (640×480 → längere Seite 1280, 12 fps, 1,2 Mbit;
  480×360 → 960/8/600 kbit; 320×240 → 720/6/300 kbit in 16-KiB-Fragmenten), Seitenverhältnis wie
  die Quelle, Flag Bit 2, Drehung 0; steht der Bildschirm still, wird das letzte Bild nach 200 ms
  wiederholt. Dazu `callCamera {on: true, screen: true}`; Beenden (Knopf, Hinweis „Du teilst
  deinen Bildschirm · Teilen beenden“ oder von außen) schaltet zurück zur Kamera bzw. aus.
- **Hauptprozess** (`src/main/call.js`): Ton und Bild gehen als einfache Nachrichten statt RPC
  zwischen Verbindung und Oberfläche (je Teilnehmer 50 Tonpakete pro Sekunde). Während eines
  Anrufs drosselt Chromium die Oberfläche nicht und das System schläft nicht ein; ein eingehender
  Anruf zeigt das versteckte Fenster ohne Fokus zu stehlen, lässt es blinken und meldet sich
  als Systembenachrichtigung. Mikrofon, Kamera und Bildschirm sind nur für die eigene Oberfläche
  freigegeben.

Die Formate müssen genau zu Android passen: `src/renderer/callcodec.js` enthält ADPCM,
Jitterpuffer, Videofragmente, Reassembler, Stau-Erkennung, Bitratenregelung und das
Bildschirm-Profil;
`test/call-codec.test.js` prüft sie gegen Vektoren, die `tools/call-vectors.js` aus den
Kotlin-Quellen der App erzeugt (`test/call_vectors.json`).

## Notrufe

Das Handy meldet empfangene Notrufe mit dem Ereignis `sos` (laufende und die der letzten Stunde;
Felder wie in `DesktopApi.sosJson`) und beantwortet `sosAlerts` (Stand beim Verbinden) und
`sosRespond` (`{sos, kind: 'seen'|'coming'}` – nicht `id`, das ist die Nummer der Anfrage).

- **Hauptprozess** (`src/main/sos.js`): Jeder neue laufende Notruf alarmiert genau einmal – Fenster
  zeigen ohne Fokus, Blinken, dringende Systembenachrichtigung; beendete gar nicht.
- **Oberfläche** (`src/renderer/sos.js`): Hinweisfenster über allem, solange ein Notruf läuft eine
  rote Pille oben, die es wieder öffnet. Escape oder „Schließen“ blendet es aus, die Antwort
  schickt das Handy Ende-zu-Ende an die Person in Not.

Ältere Handy-Versionen kennen `sosAlerts` nicht – die Oberfläche zeigt dann einfach nichts.

## Emojis

Auswahl und Vorschläge stehen in `src/renderer/emojipicker.js`, Suche, Ranking, das `:`-Muster und „Zuletzt
verwendet“ ohne DOM in `src/renderer/emoji.js` (Unit-Tests in `test/emoji.test.js`), die Daten in
`src/renderer/emojidata.js`. Dieselben Dateien laufen im Browser (Teil von `app.js`).

- **Daten:** `tools/build-emoji.js` erzeugt `emojidata.js` (eingecheckt, 277 KiB, gzip 84 KiB) aus
  [emojibase-data](https://emojibase.dev) (devDependency, 17.0.0 = Unicode Emoji 17.0): je Emoji die
  vollqualifizierte Form wie `emoji-test.txt` (👍 ohne U+FE0F, wie in den schnellen Reaktionen), Gruppe,
  Emoji-Version, Name englisch und deutsch, Kurzcodes wie Slack (iamcal), GitHub und emojibase (`:bee:`,
  `:thumbsup:`/`:+1:`, `:joy:`, `:flag_de:`), Suchbegriffe (CLDR-Annotationen) englisch und deutsch und die
  fünf Hautfarben. Die CLDR-Kurzcodes (`:thumbs_up:`, `:daumen_hoch:`, `:biene:`) leitet `emoji.js` aus den
  Namen ab; Umlaute zählen auch ohne („kafer“ findet den Marienkäfer).
- **Gruppen** wie bei WhatsApp: Smileys & Menschen, Tiere & Natur, Essen & Trinken, Aktivitäten, Reisen &
  Orte, Gegenstände, Symbole, Flaggen – davor „Zuletzt verwendet“ (bis 32, Nutzungen mit 14 Tagen
  Halbwertszeit; gemerkt wird die gelbe Grundform, die gewählte Hautfarbe kommt beim Anzeigen dazu). Beides
  und die Hautfarbe liegen im localStorage (`emojiRecent`, `emojiSkin`), im Browser löscht „Abmelden“ sie mit.
- **Nur, was die Schrift kann:** In den Daten steht alles bis Emoji 17.0. Beim ersten Öffnen prüft die
  Oberfläche je Emoji-Version ab 11.0 ein neues Emoji auf einer Canvas (in Farbe und als ein Zeichen?) und
  blendet neuere Versionen aus; Hautfarben, die erst später kamen (🤝 ab 14.0), fallen auf die gelbe Form
  zurück. Eine feste Grenze passte nirgends: Noto Color Emoji unter Linux ist meist aktuell (2.051 kennt
  17.0), Segoe UI Emoji unter Windows 11 hinkt ein bis zwei Versionen hinterher, Windows 10 bleibt bei 12
  bis 13 – fest auf 13 begrenzt fehlte unter Linux viel, fest auf 17 zeigte Windows leere Kästchen.
- **Ranking** der Suche und der Vorschläge: exakter Kurzcode, Kurzcode beginnt so (kürzere zuerst), Teil
  eines Kurzcodes (`:lady_beetle:` bei „bee“), Wort im Namen, Suchbegriff, ab 4 Zeichen auch mitten im Namen
  („Marienkäfer“); innerhalb gleich guter Treffer zuletzt Verwendete zuerst.
- **`:`-Muster:** vor dem `:` nur Textanfang, Leerraum, öffnende Klammer bzw. Anführung oder ein Emoji
  (`:bee::bee:` hintereinander), danach mindestens 2 Zeichen aus Buchstaben, Ziffern, `_`, `+`, `-` – so
  bleiben `https://…`, `12:30` und `Wort:Wort` stumm. Eine Liste gibt es nur, wenn ein Treffer so beginnt
  wie das Getippte (Kurzcode, Teil davon oder Wort im Namen, Rang bis `MeshEmoji.PREFIX_TIER`), und nicht bei
  Großbuchstaben – Kurzcodes sind klein, `:Data` ist ein Wort mit Doppelpunkt davor, Enter sendet dann. Enter
  übernimmt nur einen solchen Treffer (oder einen mit ↑/↓ gewählten), Esc schließt und das Getippte bleibt. Eingefügt wird per `insertText` (Strg+Z, Entwurf und
  Senden-Knopf wie beim Tippen); nur der getippte schließende `:` ersetzt, Einfügen aus der Zwischenablage
  nicht.
- **Emoticons** (`src/renderer/emoticons.js`, dieselbe Logik wie `util/Emoticons.kt` in der App, gemeinsame
  Tabelle und Fälle in `app/src/test/resources/emoticon_cases.json`, Unit-Tests in `test/emoticons.test.js`):
  `:)` → 🙂, `:D` → 😀, `<3` → ❤️ … als ganzes Wort, sobald ein getipptes Leerzeichen bzw. ein Zeilenumbruch
  es abschließt; beim Senden (`MeshEmoticons.finishField` in `send`, Speichern, Planen, Status) auch, was noch
  dasteht. Nicht in Code, Links, `8:30`, `:Data`; Rücktaste gleich danach oder Strg+Z holt das Emoticon zurück.
  `attachEmojiSuggest` hängt es an jedes Feld mit Vorschlägen; ein Emoticon wie `:-P` zeigt dort keine Liste.
  Bildunterschriften im Sendedialog (`media.js`, je Teil beim Wechsel und beim Senden abgeschlossen) und beim
  Foto-Status (`photoStatusDialog`) nutzen `MeshEmoticons.attach` direkt.
  Eingefügter oder vorbelegter Text (Entwurf, Bearbeiten) bleibt; das Gedächtnis übersteht das Neuzeichnen
  des Eingabefelds, solange der Text gleich ist. Abschaltbar im ⋮-Menü (localStorage `emoticons`).

## Sticker

Ab Stufe 35 des Handys (`phonecompat.js`, Funktion `stickers`); ältere Handys schicken kein `sticker` – dann bleiben
Sticker Fotos bzw. Dateien wie bisher. Damit der Start (im Browser `app.js`/`app.css`) kaum wächst, steht dort nur der
Rahmen im Verlauf (`src/renderer/sticker.js`: Platz, Emoji, Pille, Menü-Weiche; zwei Regeln in `style.css`), die Reiter
in der Emoji-Auswahl, „Motiv ausschneiden“ und die Texte „Sticker“ und „Motiv ausschneiden“. Alles andere kommt erst bei
Bedarf (`renderer/lazy.js`, am Computer ebenso): das Bild im Verlauf (`stickerview.js`, mit dem ersten sichtbaren Sticker),
die übrigen Texte (`stickertexts.js` über `MeshI18n.add`), Auswahl, Ansicht, Menüpunkte und Pakete samt Vertrag
(`stickerpanel.js`), der Editor (`stickereditor.js`), das Rechnen dazu (`stickermask.js`, Unit-Tests in
`test/stickermask.test.js`), ihre Stile (`stickers.css`) und – über `MeshLazy.file` – ONNX Runtime Web und lottie-web.

- **Im Chat:** Das Handy schickt Sticker als Foto (Art 1) bzw. Datei (Art 5: großes animiertes WebP, Lottie) mit
  `sticker {id, emoji, animated, lottie, pack, fav, ready, label}`. Gezeigt werden sie ohne Blase, 160 px, durchsichtig
  auf dem Hintergrund des Chats, Uhrzeit und Haken als Pille darunter; Ersatztext ist `label` aus dem Netz, sonst
  „😀 Sticker“. Das Medium kommt über `media` mit `sticker: true` (am Computer auf der Platte gemerkt wie Fotos); ist es
  noch nicht auf dem Handy (`ready: false`), zeigt die Blase das Standbild, fragt einmal (das Handy lädt dann) und holt es,
  sobald die Nachricht mit `ready: true` wiederkommt. Lottie (auch gzip wie Telegram-Sticker) spielt `lottie_light` als SVG
  in Schleife, nur solange der Sticker zu sehen ist. Zitate und die Antwort-Leiste zeigen „😀 Sticker“ (ohne Vorschaubild),
  die Chatliste den Text vom Handy. Menü: Antworten, Reagieren, Markieren, Anpinnen, Weiterleiten, Info, Löschen – nichts
  für Fotos (kopieren, speichern, als Status); „Zu Favoriten“ bzw. „Aus Favoriten entfernen“ und „Zu Sticker-Paket
  hinzufügen“ (Paket wählen oder neues) kommen nachgeladen ins offene Menü. Klick: Sticker groß mit Emoji, Paket und
  Ersteller.
- **Geteilte Pakete** (Stufe 39, `phonecompat.js` Funktion `stickerPacks`): Paketnachrichten (Art 12) tragen `stickerPack
  {name, count, publisher, previews, added, ready}`; `sticker.js` (`stickerPackEl`) zeigt sie als Karte wie Kontakte bzw.
  Termine – die ersten Sticker (über `media` mit `pack: i`), „Sticker-Paket“, Name, Zahl und „Hinzufügen“ (`stickerPackAdd`;
  kam das Paket als Datei, lädt das Handy es erst – FILE_INCOMPLETE, dann noch einmal). Ältere Handys schicken nur den Text
  „Sticker-Paket „Name““. Teilen geht nur am Handy (Sticker-Reiter, ⋮ am Paket).
- **Auswahl:** Reiter Emoji | Sticker unten in der Emoji-Auswahl am Eingabefeld (der zuletzt offene bleibt gemerkt,
  `emojiPanelKind`). „Zuletzt benutzt“, Favoriten und die Pakete vom Handy (`stickers`, Bilder einzeln über
  `stickerMedia` – animierte bzw. Lottie mit `still` als Standbild, unter der Maus laufen sie). Suche nach Emoji (ohne
  Varianten und Hautfarbe) bzw. Wort über die Emoji-Suche („Hund“ → 🐶). Klick sendet (`stickerSend`) – als Antwort,
  wenn eine offen ist; Rechtsklick: zu bzw. aus den Favoriten. Das Ereignis `stickers` verwirft die Liste.
- **Erstellen** (`stickereditor.js`, wie „Sticker erstellen“ in der App): Bild wählen, hineinziehen oder einfügen (Strg+V,
  am Computer auch im Dateimanager kopierte Bilder), bzw. „Motiv ausschneiden“ im Menü eines Fotos. Vorschau
  auf Schachbrett; **Freistellen** wie die App: U²-Netp findet die Motive, MagicTouch schneidet jedes an seinen Saatpunkten
  aus (Flächen über 0,5, je bis zu drei Saatpunkte aus der Abstandstransformation, beste Überdeckung, sonst U²-Netp –
  `MeshStickerMask.autoMask`). Ein Klick ins Bild schneidet das Motiv dort aus (MagicTouch; der erste Klick nach dem
  Freistellen ersetzt, weitere fügen hinzu). Dazu **Zuschneiden** (frei bzw. quadratisch, `cropEditor` aus `sendview.js`),
  **Radierer** und **Wiederherstellen** mit Pinselgröße, **weißer Rand**, Rückgängig (Strg+Z). „Weiter“: 512 × 512 mit
  Durchsichtigkeit, Motiv mit kleinem Rand eingepasst, WebP mit sinkender Qualität bis 100 KiB (Browser ohne
  WebP-Kodierer wie Safari: PNG – das Handy bringt ihn ohnehin auf WebP 512 ≤ 100 KiB); Emoji zuordnen, Ziel (Favoriten,
  Paket, neues Paket), dann „Speichern“ bzw. „Senden“ in den offenen Chat – `upload` (der Sticker ist klein, ein Stück
  über `api.rpc`) und `stickerCreate` (Angaben aus `MeshStickerMask.createParams`).
- **Modelle** (`src/renderer/models/`, Lizenzhinweise in `NOTICE.txt`): `u2netp_320_fp16w.onnx` (U²-Netp, 2,2 MB,
  Eingabe 1 × 3 × 320 × 320, RGB/255 mit mean/std, Ausgabe schon Sigmoid) und `magic_touch_512.onnx` (MediaPipe
  MagicTouch, 5,9 MB, 1 × 4 × 512 × 512: RGB/255 und als vierte Ebene ein Kreis mit Radius 5 um den Tipp). Beide nach
  ONNX konvertiert, Gewichte FP16, gerechnet in FP32. Eingaben: das ganze Bild (bzw. der Zuschnitt) auf das Quadrat
  gestreckt, geglättet verkleinert (halbieren, dann `imageSmoothingQuality: 'high'`), Durchsichtiges auf Weiß. Was davon
  abhängt (Dateien, Größen, Normierung, Schritte der Automatik), steht nur in `MeshStickerMask.MODELS` und `AUTO`.
  Einthreadig in WebAssembly: Freistellen gut 2–3 s, ein Klick aufs Motiv unter 1 s.
- **ONNX Runtime Web** (1.30, MIT) und **lottie-web** (5.13, MIT) sind devDependencies; `tools/vendor.js` kopiert die
  nötigen Dateien nach `src/renderer/vendor/` (nicht eingecheckt – `npm ci`/`npm install` über `postinstall`, `npm test`,
  `npm start`): `ort.wasm.min.js` (global `ort`), der Emscripten-Teil `ort-wasm-simd-threaded.mjs` (per `import()`) und die
  WASM-Datei (14 MB), dazu `lottie_light.min.js`. electron-builder packt sie mit `src/**`; der Web-Build kopiert sie aus
  `node_modules`. Ein Thread, kein Worker, kein Proxy: Ohne Cross-Origin-Isolation gibt es kein `SharedArrayBuffer`, und
  die CSP erlaubt keine Worker. Die Bytes von WASM und Modellen reicht die Oberfläche selbst herein
  (`env.wasm.wasmBinary`): am Computer liest sie der Hauptprozess (`api.assetBytes`, nur `vendor/` und `models/` – die
  CSP der Oberfläche kennt kein `connect-src`), im Browser `fetch` vom eigenen Server (mit Fortschritt beim ersten Mal).
- **CSP:** `script-src 'self' 'wasm-unsafe-eval'` – am Computer in `src/renderer/index.html`, im Browser in
  `server.js` in meshup_landing (und `tools/web-harness.js`). Erlaubt nur, WebAssembly zu übersetzen (ohne dies scheitert
  `WebAssembly.instantiate` an der CSP); `eval` und `new Function` bleiben verboten, lottie_light braucht keins.

```bash
node --test test/stickermask.test.js test/phonesim-stickers.test.js   # Rechnen (auch mit den echten Modellen), Simulator
node tools/sticker-e2e.js --shots build-test/sticker-shots            # Ende zu Ende: Computer (Electron) und Browser (Web-Build)
node tools/phone-sim.js '<QR-Inhalt>' --api 35 --stickers             # zum Ausprobieren: Sticker von „Lucas“, Favoriten, Paket
```

## Sprache

Die Oberfläche folgt der Systemsprache: Deutsch, wenn das System auf Deutsch steht, sonst
Englisch (Standard). Die Texte stehen in `src/renderer/i18n.js` (`en` und `de`), die wenigen
Meldungen aus dem Hauptprozess in `src/main/main.js`. Was vom Handy kommt (Chatvorschau,
„zuletzt online“, Systemmeldungen), erscheint in der Sprache des Handys. Andere Sprache zum
Ausprobieren: `npm start -- --lang=de` bzw. `--lang=en-US`.

## MeshUp im Browser

Die Oberfläche aus `src/renderer` läuft unverändert bzw. minimal angepasst auch als gewöhnliche Webseite:
[`https://meshup.3xd.eu/web/`](https://meshup.3xd.eu/web/), ohne Installation, als PWA installierbar. Statt
Preload und Hauptprozess stellt `src/web` dieselbe `window.meshup`-Schnittstelle bereit (Funktionen wie
in `src/preload.js`); Protokoll und Kryptografie sind derselbe Code wie am Computer (`src/shared`).

```bash
npm run build:web                  # → ../../meshup-landing/web (index.html, app.js, app.css, Worklets, sw.js, Manifest, Symbole)
node tools/build-web.js --out <Ordner> --relay wss://mein-node.example/ws   # anderer Mesh-Node als Standard
node tools/web-e2e.js --dir "$PWD/build-test/web-e2e" --shots build-test/web-e2e/shots  # Ende zu Ende (Ports 47490, 9390)
node tools/web-live.js             # eigener Mesh-Node + Seite zum Ausprobieren mit echtem Handy/Emulator
```

**Wie das Handy den Browser erreicht.** Browser können weder lauschen noch TCP. Der Browser meldet sich darum
per WebSocket am Mesh-Node an (`wss://mesh-node1.3xd.eu/ws`, Steuerverbindung `MSHR` 0x01 mit seinem eigenen
Schlüssel, siehe [meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md#websocket-meshup-im-browser)) und beobachtet das
gekoppelte Handy; das Handy (ab Stufe 9) beobachtet den Browser über seine ohnehin bestehende Verbindung zum
Node. Ist der Browser da, fragt das Handy einen Tunnel an (`connect`), beide öffnen die Datenverbindung
(`MSHR` 0x02 + Token), und darin läuft das **unveränderte MSHD-Protokoll** – das Handy ist wie im lokalen Netz
der Noise-Initiator, Kopplung, Anfragen, Ereignisse und Lebenszeichen sind dieselben. Der QR-Code des Browsers
hat keine Adressen, dafür `r=1` („über Node“). Neu laden, Netzwechsel, Funkloch: Der Browser meldet sich von
selbst wieder an, das Handy sieht das sofort und baut einen neuen Tunnel. Das Handy muss „Mesh-Nodes“ an haben
und denselben Node nutzen (Standard `mesh-node1.3xd.eu:47480` = `wss://mesh-node1.3xd.eu/ws`).

**Was anders ist als am Computer:**
- Eigener Schlüssel im Browser, möglichst **nicht exportierbar** (WebCrypto X25519, nur `deriveBits`) in
  IndexedDB – die Seite kann ihn benutzen, aber nicht auslesen; Diffie-Hellman damit läuft asynchron
  (`writeMessageAsync`/`readMessageAsync` in `src/shared/noise.js`, dieselben Schritte wie synchron). Browser
  ohne WebCrypto-X25519 bekommen einen rohen Schlüssel, ebenfalls nur in IndexedDB. Gerätename fürs Handy
  z. B. „Browser (Firefox, Linux)“; unter „Verknüpfte Geräte“ mit Weltkugel und „Über Mesh-Node“.
- **Nur ein Tab** hält die Verbindung (Web Locks; der Node kennt je Schlüssel nur eine Steuerverbindung). Ein
  zweiter Tab zeigt „MeshUp ist in einem anderen Tab geöffnet – Hier verwenden“; das übernimmt die Verbindung,
  der erste zeigt dann denselben Hinweis.
- Entwürfe überstehen das Neuladen (localStorage), Einstellungen der Oberfläche ebenso; geladene Fotos,
  Videos und Dateien bleiben **nur im Speicher** (Dateien höchstens 128 MiB, große gehen nach „Speichern“ gleich
  wieder; Bilder höchstens 64 MiB – älteste zuerst raus) – nichts davon in IndexedDB. Nur Profilbilder (ihre Kennung
  trägt die Prüfsumme des Bildes) bleiben übers Neuladen im Cache Storage (`meshup-web-avatars`, höchstens 400,
  `src/web/avatars.js`); „Abmelden“ löscht sie mit. Videos und Musik spielen, sobald sie ganz geladen sind (am
  Computer schon während des Ladens).
- **Kleiner Start:** Emoji-Daten, Ton und Bild der Anrufe, die Karte, der QR-Code (nur zum Koppeln) und die Sticker
  (Auswahl, Editor, ONNX Runtime samt WASM, Modelle, lottie-web – siehe [Sticker](#sticker)) stehen in eigenen Dateien und
  kommen erst beim ersten Gebrauch (`renderer/lazy.js`, `tools/build-web.js`); WASM-Datei und Modelle stehen nicht im
  Gerüst des Service Workers (nur wer freistellt, lädt sie), die WASM-Datei liegt vorkomprimiert daneben. X25519 kommt ohne den
  Rest von `@noble/curves/ed25519.js`. Der Server liefert vorkomprimierte `.br`/`.gz`-Fassungen (beim Bauen angelegt) mit
  einem ETag aus dem Inhalt; der Service Worker legt das Gerüst einmal je Version ab.
- Dateien: Auswahl, Ziehen & Ablegen, Einfügen von Bildern; abgelegte Dateien werden beim Senden stückweise
  gelesen. „Speichern unter …“ und „Öffnen“ werden Downloads des Browsers (Bilder, PDFs, Videos öffnet er im
  neuen Tab).
- Benachrichtigungen über die Notification API – erst nach Erlaubnis; die Seite fragt dezent unten links
  („Einschalten“/„Später“). Dieselben Regeln wie am Computer: je Chat eine (Tag `chat-…`, meldet sich beim
  Ersetzen wieder), am Handy gelesen verschwindet sie. Zähler im Tab-Titel und, als installierte App, am Symbol
  (Badging API).
- **Anrufe** laufen mit demselben Code wie am Computer (getUserMedia, AudioWorklet aus `callcodec.js` und
  `callworklet.js`, WebCodecs mit `MediaStreamTrackProcessor`), also in Chrome, Edge, Brave und anderen
  Chromium-Browsern – Sprach- und Videoanruf samt Bildschirm teilen (die Auswahl macht der Browser). Firefox
  und Safari haben `MediaStreamTrackProcessor` nicht im Fenster: Dort sind die Knöpfe gesperrt und sagen
  „in diesem Browser nicht verfügbar“ (dieselbe Sperre wie bei einer zu alten App). Während eines
  Videoanrufs bleibt der Bildschirm an (Screen Wake Lock).
- **Weckruf:** Ein POST an die Push-Adresse des Handys geht aus dem Browser nicht (CSP erlaubt nur den
  Mesh-Node, Push-Server antworten selten mit CORS). Der Browser bittet stattdessen den Node
  (`{t: "wake", push}`, [meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md#weckrufe-für-den-browser)); die Abstände sind
  dieselben wie am Computer (`src/shared/wake.js`). Darf der Node an diese Adresse nicht wecken (Rechner nicht
  freigegeben), bestätigt der Browser dem Handy `{t: "pushOk", push: null}` – das Handy hält die Verbindung
  dann wie ohne Push, statt einzuschlafen.
- Kein Infobereich, keine automatischen Updates (der Code kommt bei jedem Laden frisch von der Seite), kein
  Autostart.
- **Abmelden** (Menü ⋮): Das Handy bekommt `{t: "unlinked"}` und vergisst den Browser (ab Stufe 9), danach
  löscht der Browser alles: IndexedDB (Schlüssel, Handy), localStorage, Cache des Service Workers. Neu geladen
  hat er einen neuen Schlüssel und zeigt einen neuen QR-Code.
- PWA: `manifest.webmanifest`, Service Worker (`sw.js`) nur fürs App-Gerüst – erst das Netz, der Cache nur ohne
  Netz; Nachrichten und Dateien laufen über den WebSocket und kommen nie in einen Cache.
- Mesh-Node: Standard beim Bauen (`--relay`), zum Testen `?relay=ws://127.0.0.1:…/ws` (ws:// nur für localhost,
  nur für diesen Aufruf, nicht gemerkt). Die CSP der Seite muss den Node erlauben (siehe `web/README.md` in meshup_landing).

**Computer unterwegs (Vorschau).** Derselbe Weg geht auch für MeshUp am Computer: Mit
`MESHUP_RELAY=mesh-node1.3xd.eu:47480` meldet er sich zusätzlich (per TCP) am Mesh-Node an, der QR-Code trägt
neben den Adressen `r=1`, und ein Handy ab Stufe 9 verbindet sich durch einen Tunnel, wenn es den Computer im
lokalen Netz nicht findet. Ein Schalter in der Oberfläche fehlt noch.

## Sicherheit

- **Ende-zu-Ende:** Zwischen Handy und Computer bzw. Browser läuft immer Noise_XX_25519_ChaChaPoly_SHA256 mit
  dem Prolog `MeshUp-desktop/1`. Der Mesh-Node reicht im Tunnel nur Chiffretext durch; er sieht, welche
  Schlüssel verbunden sind, wer wen beobachtet (nur gegenseitig gemeldet) und wann Tunnel entstehen – keine
  Inhalte. Für Weckrufe aus dem Browser sieht er die Push-Adresse des Handys (wie bei FCM ohnehin das Token).
- **Kopplung nur mit aktuellem Geheimnis:** 16 Byte aus dem QR-Code, zehn Minuten gültig, koppelt genau ein
  Handy; danach gilt nur noch dessen Schlüssel. Alle anderen bekommen `{t: "rejected"}`. Der Browser nimmt
  Tunnel nur nach diesem Handshake an.
- **Schlüssel:** am Computer über den Schlüsselbund des Systems verschlüsselt (Electron `safeStorage`), im
  Browser nicht exportierbar in IndexedDB (siehe oben) – nie im localStorage, nie im Netz.
- **Code von der Seite:** MeshUp im Browser lädt seinen Code bei jedem Aufruf von `https://meshup.3xd.eu`. Wer
  die Seite (oder den Server) kontrolliert, kontrolliert den Code – das ist bei jeder Web-App so. Die
  Oberfläche sagt das auf der Kopplungsseite und im Menü („Code von …“); wer das nicht möchte, nimmt die
  Electron-App. Der Code ist lesbar gebaut (nicht verkleinert) und nennt seine Version (`<meta name="meshup-version">`).
- **Strenge CSP, keine Inline-Skripte, nichts Fremdes:** Alles liegt unter `/web/`, verbunden wird nur mit
  dem eigenen Mesh-Node; die vollständige CSP steht in `web/README.md` in meshup_landing. Der Node prüft zusätzlich die
  Herkunft (Origin) der WebSocket-Verbindungen.
- **Fremde oder geteilte Computer:** nach der Nutzung abmelden – das löscht Schlüssel, Kopplung,
  Einstellungen, Entwürfe und den Cache in diesem Browser, und das Handy vergisst den Browser. Am Handy lässt
  sich jeder verknüpfte Computer bzw. Browser unter „Verknüpfte Geräte“ jederzeit abmelden.

## Tests und Werkzeuge

```bash
npm test                                   # Noise, Kopplung, RPC, Updater, App-Menü und Autostart unter Linux (.desktop-Datei, Escaping, Idempotenz), Anruf-Formate und Wellenform gegen die App, Notrufe, Video-Streaming, geteilter Protokoll-Code (Node und Browser), Web-Build, kein „null“ als Text in der Oberfläche, Emoji-Suche und „:“-Muster
npm run build:web                          # MeshUp im Browser bauen (→ ../../meshup-landing/web)
node tools/web-e2e.js --shots /tmp/shots   # MeshUp im Browser Ende zu Ende: lokaler Mesh-Node, Seite mit CSP, simuliertes Handy über den Node
node tools/proxy-e2e.js [--shots <Ordner>]  # Proxy: Node und Chromium nur über einen Test-SOCKS5-Proxy, Einstellungen → Proxy, testen, aus/an (Ports 47627, 9485, 9486)
node tools/web-live.js                     # eigener Mesh-Node + Seite zum Ausprobieren mit echtem Handy (Emulator: Mesh-Node 10.0.2.2:47580)
node tools/serve.js --addr 10.0.2.2:47475  # Server ohne Fenster, z. B. für den Android-Emulator
node tools/phone-sim.js '<Kopplungs-Link>' # simuliertes Handy mit Beispielchats und Umfragen
node tools/phone-sim.js '<Link>' --incoming --video  # … das nach 3 s per Video anruft (Echo)
node tools/phone-sim.js '<Link>' --incoming --video --group  # … Gruppen-Videoanruf (Echo je Teilnehmer)
node tools/phone-sim.js '<Link>' --old      # … mit der ersten Desktop-Version der App (Stufe 1)
node tools/phone-sim.js '<Link>' --api 16   # … mit Stufe 16: Medien, Links und Doks je Chat, Anrufliste, Profil bearbeiten
node tools/phone-sim.js '<Link>' --api 18   # … mit Stufe 18: Video- und Fotostatus posten, Status-Datenschutz
node tools/phone-sim.js '<Link>' --api 19   # … mit Stufe 19: Videos zuschneiden (Status und sendMedia)
node tools/phone-sim.js '<Link>' --api 20 --stories  # … mit Stufe 20 und fremden Status: aus dem Status in den Chat
node tools/phone-sim.js '<Link>' --silent-after 5 --keys sim.key  # … das nach 5 s verstummt
node tools/call-e2e.js --shots /tmp/shots  # Anrufe Ende zu Ende: unsichtbares MeshUp + simuliertes Handy
node tools/voice-e2e.js --shots /tmp/shots # Sprachnachrichten Ende zu Ende (Sprache als Mikrofon-Attrappe)
node tools/phone-sim.js '<Link>' --sos     # … das nach 2 s einen Notruf meldet (endet nach einer Minute)
node tools/sos-e2e.js --shots /tmp/shots   # Notrufe Ende zu Ende (Ports 47515 und 9373)
node tools/video-e2e.js --shots build-test/shots  # Videos im Chat Ende zu Ende (Videos aus ffmpeg)
node tools/music-e2e.js --dir "$PWD/build-test/music" --shots build-test/shots  # Musik im Chat: Formate, Spulen, eine Tonquelle, Speichern (Ports 47556, 9414)
node tools/poll-e2e.js --dir "$PWD/build-test/poll" --shots build-test/shots  # Umfragen: verwerfen?, Details live, Laufzeit, beenden (Ports 47545, 9403)
node tools/locreq-e2e.js --dir "$PWD/build-test/locreq" --shots build-test/shots  # Live-Standort anfragen: teilen, auf dem Handy bestätigen, ablehnen, Ablauf, ältere App (Ports 47547, 9405)
node tools/notify-e2e.js --dir "$PWD/build-test/notify" --shots build-test/shots  # Benachrichtigungen mit rundem Profilbild, kein Rückstau, je Nachricht eine, am Handy gelesen → geschlossen und Zähler 0, blaue Haken eigener Nachrichten (Ports 47525, 9383)
node tools/story-e2e.js --dir "$PWD/build-test/story" --shots build-test/shots  # Status-Zitat öffnet den Status (Ports 47565, 9423)
node tools/feed-e2e.js --dir "$PWD/build-test/feed" --shots build-test/shots  # Feed (Stufen 62 bis 66): Zeitleiste, Karten, Reaktionen, Kommentare mit Bezug und Foto, Hashtags, Personen, Posten, Teilen, Karte im Chat, Bearbeiten, Erwähnen, GIF, Video zuschneiden (braucht ffmpeg), Benachrichtigungen, Suche, Folge-Anfragen, „Folge mir“-Link, Einstellungen, Teilen mit Kommentar, Entwurf, Blockieren, Video in der Karte, Umfragen, „Später posten“ und „Geplant“, Fotos in hoher Qualität, Mehrfachauswahl, Stimmen ansehen, Umfrage beenden, geplanten Beitrag bearbeiten, große Dateien auf Klick, ältere App (Ports 47562, 9562)
node tools/feed-web-e2e.js --dir "$PWD/build-test/feed-web" --shots build-test/shots  # Feed im Browser: Web-Build unter der CSP über einen lokalen Mesh-Node – Bilder, Posten mit Foto, Video, Karte im Chat, Bearbeiten, Erwähnen, GIF, Zuschneiden (braucht ffmpeg), Benachrichtigung, Video in der Karte, Suche, QR-Code zum „Folge mir“-Link, Einstellungen, Entwurf, Blockieren, Folge-Anfrage, Umfrage, Planen mit Foto, Foto in hoher Qualität als Blob, Mehrfachauswahl, Stimmen ansehen, Umfrage beenden, geplanten Beitrag mit neuer Datei bearbeiten, großes Foto auf Klick (Ports 47492, 9392; frischer --dir, sonst ist der Browser schon gekoppelt)
node tools/story-media-e2e.js --dir "$PWD/build-test/story-media" --shots build-test/shots  # Status: Ton und Speichern; lesbar auf Hellem – weißes Foto und Video mit Verlauf und Schatten, helle Textstatus mit dunkler Schrift und dunklen Symbolen (Ports 47512, 9512)
node tools/story-editor-e2e.js --dir "$PWD/build-test/story-editor" --shots build-test/shots  # Status-Editor (Stufe 68): Text, Schriften, Effekte, Emoji, Sticker, Foto, Zeichnen, Papierkorb, Tastatur, Farbfläche, Wetter, Musik, Verwerfen, Video; gesendetes Bild gegen die Vorschau verglichen; ältere Handys (67, 39) (Ports 47647, 9647)
node tools/card-e2e.js --dir "$PWD/build-test/card" --shots build-test/shots  # Kontakte und Termine als Karten, speichern, öffnen (Ports 47555, 9413)
node tools/msginfo-e2e.js --dir "$PWD/build-test/msginfo" --shots build-test/shots  # Nachrichteninfo: Grund und Zustellweg, Uhr an der Blase (Ports 47575, 9433)
node tools/panel-e2e.js --dir "$PWD/build-test/panel" --shots build-test/shots  # Lange Listen rechts und links scrollen (Gruppeninfo & Co.), auch bei 820 × 560 (Ports 47585, 9443)
node tools/dayfloat-e2e.js --dir "$PWD/build-test/dayfloat" --shots build-test/shots  # Schwebendes Datum beim Scrollen: erscheint, weicht dem Trenner, blendet aus (Ports 47576, 9434)
node tools/scroll-e2e.js --dir "$PWD/build-test/scroll" --shots build-test/shots  # Unten bleibt unten: Öffnen und erneutes Öffnen mit Link-Vorschauen, Karte und Foto (Bilder sofort und verzögert), je Frame gemessen; Bildplatz der Link-Karte; Nachwachsendes und andere Schrift; Gegenproben hochgescrollt, „Ältere laden“, neue Nachrichten, Chatwechsel; --app <Ordner> gegen einen älteren Stand (Ports 47657, 9517)
node tools/composer-e2e.js --dir "$PWD/build-test/composer" --shots build-test/shots  # Mikrofon ↔ Senden-Knopf wie bei Element X: Tippen, Emoji, Senden, Entwurf, Bearbeiten (Ports 47595, 9453)
node tools/format-e2e.js --dir "$PWD/build-test/format" --shots build-test/shots  # Formatierung wie bei WhatsApp: Blase, Zitat, Chatliste, Strg+B/I/Umschalt+X/M, Formatleiste, Benachrichtigung ohne Markierungen, XSS als Text (Ports 47615, 9473)
node tools/desktopentry-e2e.js --dir "$PWD/build-test/desktopentry" --shots build-test/shots  # App-Menü und Autostart unter Linux: unsichtbar wie aus einer AppImage (Attrappe, XDG_DATA_HOME/XDG_CONFIG_HOME im Testordner) – .desktop-Datei, Symbole, Schalter unter Einstellungen → Allgemein, Autostart-Datei, Start mit --autostart, verschobene AppImage, zweiter Start, Abschalten (Ports 47625, 9483)
node tools/audio-e2e.js --dir "$PWD/build-test/audio" --shots build-test/shots  # Audiogeräte: Liste mit Systemstandard, Wiedergabegerät für <audio>/<video>, new Audio() und AudioContext, zurück auf Standard, gewähltes Mikrofon, „nicht angeschlossen“ mit Rückfall, Mikrofon testen, Testton (Ports 47735, 9593)
node tools/motion-e2e.js --dir "$PWD/build-test/motion" --shots build-test/shots  # Bewegung: Chatwechsel (gemerkte Stelle, Platzhalter), neue Nachrichten, Haken/Reaktion ohne Neuaufbau, Chatliste (FLIP), Menü ⋮, Leiste, Dialog, „Nach unten“, „weniger Bewegung“, Schalter „Animationen“, schmales Fenster; Bildfolgen hell/dunkel (Ports 47635, 9493)
node tools/gif-e2e.js [--shots build-test/shots]   # GIFs: als Video stumm in Schleife, GIF-Dateien animiert (fileInfo/fileChunk), Dateizeile ohne Vorschaubild unterwegs, Neuzeichnen ohne neue Anfragen, Vollbild, Fotos verkleinert (preview), Übersicht hängt Seiten an (Ports 47931, 9931)
node tools/perf-bench.js --dir "$PWD/build-test/perf" [--app <älterer desktop-Ordner>]  # Leistung: Chatliste, Chatwechsel, Ereignisse und Scrollen im langen Verlauf (600 Nachrichten) – Hauptthread-Zeit, Layouts, neue Elemente (Ports 47640, 9640)
node tools/mention-e2e.js --dir "$PWD/build-test/mention" --shots build-test/shots  # Erwähnungen in Gruppen (Stufe 21): „@“ in der Chatliste, Blase mit eigenen Namen und stärkerer eigener Erwähnung, Klick → Chat mit Info, Vorschläge über dem Feld (zuerst „@alle“, ohne mich, gefiltert; Enter/Tab/Klick ohne Senden, Esc), Rücktaste löscht ganz, Senden/Bearbeiten mit mentions, Entwurf, kein „@“ im Einzelchat bzw. mit älterer App, hell/dunkel (Ports 47665, 9525)
node tools/emoji-e2e.js --dir "$PWD/build-test/emoji" --shots build-test/shots  # Emoji-Auswahl und „:“-Vorschläge: Suche, Kategorien, Zuletzt verwendet, Hautfarbe, Tastatur, :bee → 🐝 ohne Senden, :bee: sofort, nichts bei 12:30/URLs/:Data/:data (Enter sendet), Esc lässt das Wort stehen, Bearbeiten, Status, Reaktionen, hell/dunkel (Ports 47645, 9503)
node tools/emoticons-e2e.js --dir "$PWD/build-test/emoticons" --shots build-test/shots  # Emoticons → Emojis: Leerzeichen/Umschalt+Enter, Senden am Ende, Rücktaste und Strg+Z holen zurück, nichts in Links/8:30/Code, :-P und :Data ohne Vorschläge, :bee: einmal, Neuzeichnen, Bearbeiten, Text-Status, Bildunterschriften (Sendedialog, Foto-Status), Schalter im ⋮-Menü (Ports 47571, 9571)
node tools/memberinfo-e2e.js --dir "$PWD/build-test/memberinfo" --shots build-test/shots  # Info zu einem Gruppenmitglied (Stufe 26): Menü des Admins mit „Info anzeigen“, ohne Admin direkt, nicht zu mir bzw. anonymen, Name/Bild am Absender und Erwähnung → Info, „Nachricht“ mit und ohne Einzelchat, kein Chat beim Ansehen, WhatsApp-Gruppe mit und ohne Verwaltung, „Zurück“ mit Suche und Stelle, Esc, Chatwechsel, Stufe 21 wie bisher, hell/dunkel (Ports 47571, 9571)
node tools/netmember-e2e.js --dir "$PWD/build-test/netmember" --shots build-test/shots  # Mitglieder in Gruppen (Stufe 22): Zahl aller (memberCount) und „… und 1194 weitere“, Suche ab 15 Mitgliedern (ohne Akzente, Nummer, keine Treffer, Reihenfolge), Menü am Mitglied (Nachricht, entfernen, bannen mit Grund), Kreis, Neuladen mit stehender Suche, Entbannen, Einladung zurückziehen, Fehler der Bridge als Hinweis, hinzufügen aus den Kontakten bzw. per Kennung, MeshUp-Gruppe mit Suche, ältere App ohne Verwaltung (Ports 47552, 9552)
node tools/netavatar-e2e.js --dir "$PWD/build-test/netavatar" --shots build-test/shots  # Profilbilder in WhatsApp-Gruppen: am Absender (auch Sprachnachricht) und bei den Teilnehmern der Gruppeninfo, ohne Bild Initialen, ältere App wie bisher (Ports 47548, 9548)
node tools/chatmenu-e2e.js --dir "$PWD/build-test/chatmenu" --shots build-test/shots  # Menü zum Chat in der Chatliste: Rechtsklick an der Maus, Pfeil beim Überfahren, Tastatur, Einträge je Art Chat (auch über eine Bridge), jede Aktion mit Anfrage und gezielt nachgezogener Zeile (FLIP beim Anheften), Rückfragen, Löschen des offenen Chats, ältere App ausgegraut (Ports 47310, 9310)
node tools/build-emoji.js                  # src/renderer/emojidata.js aus emojibase-data neu erzeugen (nach einem Update; --check prüft nur)
node tools/screens.js --out build-test/screens-out  # Bildschirmfotos für die Landingpage: Demodaten, 1440 × 900 bei 2×, de/en, hell/dunkel (Ports 47596, 9406); --scenes "chat group gallery menu send crop statusvideo settings settings-chats profile calls" nimmt weitere Bereiche mit auf
node tools/phone-sim.js '<Link>' --videos  # simuliertes Handy mit Videos im Chat „Mama“
node tools/call-vectors.js                 # test/call_vectors.json aus den Kotlin-Quellen neu erzeugen
```

`tools/call-e2e.js` startet MeshUp unsichtbar mit Kamera- und Mikrofon-Attrappe (Ports 47495 und
9353, änderbar mit `--port`/`--debug-port`), koppelt ein simuliertes Handy mit `calls: 1` und
spielt dessen CallManager: Anrufzustände, Ton als Sinus, Bild als H.264 aus ffmpeg – im
Gruppen-Videoanruf drei Absender mit je eigenem Strom. Geprüft wird an der Leitung und über das
DevTools-Protokoll – was der Computer sendet (dekodierbarer Ton mit Pegel, Schlüsselbilder mit
SPS/PPS, geteilter Bildschirm mit Flag Bit 2 in der Größe des Profils), was er abspielt und
zeichnet (je Absender, geteilte Bildschirme eingepasst), wohin Signale gehen (`to`) und ob er
der Bedienung folgt. Bildschirm teilen läuft dabei über Chromiums Testquelle statt eines echten
Bildschirms (`MESHUP_FAKE_SCREEN=1`) und ohne `--use-fake-ui-for-media-stream` – so gehen
Kamera, Mikrofon und Bildschirm durch die echten Freigaben der App.
`tools/call-vectors.js` braucht ein JDK und den Kotlin-Compiler aus dem Gradle-Cache.

`tools/web-e2e.js` (Ports 47490 und 9390, Mesh-Node und WebSocket auf freien Ports) baut die Seite, liefert
sie mit der strengen CSP aus und lädt sie in einem unsichtbaren Electron-Fenster als gewöhnliche Webseite – ohne
Preload (`tools/web-e2e-window.js`). Das simulierte Handy meldet sich wie die App per TCP am Node an und
verbindet sich durch Tunnel. Geprüft: QR-Code und Hinweise, nicht exportierbarer Schlüssel in IndexedDB,
Kopplung, Chatliste, Senden und Empfangen, Sprach- und Videoanruf (Mikrofon und Kamera simuliert Chromium,
Echo vom Handy), Benachrichtigung, Bild, Datei (2 MiB in Stücken) und Sprachnachricht (Menü „Speichern
unter …“, Ogg aus ffmpeg) herunterladen, Neuladen → wieder
verbunden ohne Geheimnis, Entwurf bleibt, Weckruf über den Node, zweiter Tab mit „Hier verwenden“, Abmelden
(Handy bekommt `unlinked`, neuer Schlüssel, nichts mehr gespeichert), keine Fehler in der Seite.
`tools/web-live.js` startet Mesh-Node (TCP 47580 auf allen Adressen, WebSocket 47583), Seite (47590) und mit
`--window` ein unsichtbares Fenster, steuerbar über `http://127.0.0.1:47591` (`/state`, `/run`, `/shot`) – so
lief auch der Test mit der echten App im Emulator (Mesh-Node in der App auf `10.0.2.2:47580`, Kopplungs-Link
als Deep Link).

`tools/voice-e2e.js` (Ports 47535, 9393 und 9394) nimmt als Mikrofon eine Sprachaufnahme
(`--audio`, sonst espeak-ng oder Töne aus ffmpeg) und zeigt Sprachnachrichten mit neuer, alter
(48 Balken) und ohne Wellenform. Geprüft wird, dass alte und fehlende nach dem Laden der Tondatei
genau so nachgerechnet werden wie unter Node, die Blase wie bei WhatsApp aufgebaut ist (Breite, Profilbild links bzw.
rechts, Dauer und Uhrzeit darunter, Farbe des Mikrofons je Zustand samt `voice.heard`, Tempo-Pille statt des Bilds,
Gruppe mit Initialen der Absender), der Fortschritt je Bild läuft, Ziehen spult und die
gesendete Wellenform zur gesendeten Aufnahme passt; dazu `played` beim ersten Abspielen einer
ungehörten Nachricht und das rote Ausrufezeichen nicht gesendeter Nachrichten (`retry`, Löschen),
„Speichern unter …“ im Menü (gleiche Bytes, gültiges Ogg/Opus laut ffprobe, Name wie in der App, Funkspruch ja,
„Einmal ansehen“ nein; ohne Dialog in `<dir>/saved`) und der Kopf des Gesprächs: „nimmt Sprachnachricht auf …“,
danach ohne Online-Status nur der Name – nicht „null“. In
einer anonymen Gruppe nimmt er mit verkürzten Grenzen auf (Hinweis, von selbst gesendet, feste 16 kbit/s
laut ffprobe); `--anon-full` nimmt die echten 3 Minuten auf und prüft, dass das Ogg in einen Umschlag
passt. Mit `--before --root <älterer Stand>` nimmt
er dort nur auf und macht Bildschirmfotos (Vergleich vorher/nachher).

`tools/video-e2e.js` (Ports 47555 und 9413) erzeugt mit ffmpeg kurze Videos (H.264 + AAC, ein
hohes, eins ohne Ton, ein langes mit fester Bitrate) samt Vorschaubild und gibt sie über das
simulierte Handy in Stücken wie `DesktopApi.kt` heraus – manche langsam, eins erst, nachdem das Handy
es „geladen“ hat. Geprüft wird über das DevTools-Protokoll und an der Leitung: Abspielen in der Blase
(`currentTime` steigt, Größe bleibt), Spulen per Maus und Tastatur, Leertaste, Ton, nur ein Video
zugleich, Weiterlaufen beim Neuzeichnen der Liste, Anhalten beim Wegscrollen, Übergabe an die
Vollbildansicht (dasselbe Element, gleiche Stelle) und Escape, Streaming (spielt nach wenigen von
vielen Stücken, Fortschritt, Spulen ans Ende während des Ladens, danach im Zwischenspeicher, jedes
Stück nur einmal), Abbrechen (keine weiteren Stücke, halbe Datei weg), GIF-artige (selbst erkannt und
vom Handy gemeldet), Album und Zitat; dazu, dass der Knopf „Nach unten“ nichts verdeckt (Antwort- und
Bearbeiten-Leiste, Sendekarte, geplante Nachrichten, Pin-Leiste).
Echtes Vollbild wird nur angefragt – das unsichtbare Fenster bleibt unsichtbar. Videos und
Datenordner liegen unter `build-test/` (nicht unter `/tmp`, das im Arbeitsspeicher liegt) und werden
danach gelöscht, außer mit `--keep` oder eigenem `--dir`.

`tools/music-e2e.js` (Ports 47556 und 9414) erzeugt mit ffmpeg Tondateien – MP3 mit Tags und Cover,
WAV mit 16 und 24 Bit, FLAC, Ogg Opus und Vorbis, M4A, WMA – und prüft die Audio-Blase: Tags bzw.
Dateiname, Cover (`cover` und `thumb`), Abspielen jedes Formats, Spulen per Maus und Tastatur,
Geschwindigkeit, Hinweis bei WMA, Laden über das Handy, nur eine Tonquelle (Sprachnachricht, Video),
„Speichern unter …“ und „Öffnen“ ohne Dialog (`MESHUP_SAVE_DIR`, `MESHUP_OPEN_LOG`) und den Spieler im
Sendedialog.

Für Tests ohne sichtbares Fenster: `MESHUP_DATA_DIR` (eigener Datenordner),
`MESHUP_SCREENSHOT=datei.png` (Bildschirmfoto, dann beenden), `MESHUP_PORT`,
`MESHUP_EXTRA_ADDR` (zusätzliche Adresse im QR-Code), `MESHUP_PRINT_PAIRING=1` (Link
ausgeben), `MESHUP_OPEN_CHAT=<id>` (Chat nach dem Verbinden öffnen), `MESHUP_HIDDEN=1`
(Fenster nie zeigen, gezeichnet wird offscreen – zum Steuern über `--remote-debugging-port`),
`MESHUP_NO_TRAY=1` (kein Symbol im Infobereich), `MESHUP_NOTIFY_LOG=datei.jsonl` (Benachrichtigungen
nicht zeigen, sondern als JSON-Zeilen in die Datei schreiben, das Profilbild als PNG daneben, dazu
`{t: 'close'}` beim Schließen und `{t: 'badge'}` für den Zähler am Symbol – ohne diese Variable zeigt
ein unsichtbarer Lauf keine; den Zähler am Dock setzen Testläufe nie), `MESHUP_OPEN_LOG=datei.jsonl` (Dateien nicht mit
der Standard-App öffnen, sondern ihren Pfad als JSON-Zeile schreiben), `MESHUP_SAVE_DIR=<Ordner>`
(„Speichern unter“ ohne Dialog in diesen Ordner), `MESHUP_FAKE_SCREEN=1` (Bildschirm teilen mit
Testbild statt echtem Bildschirm, ohne Auswahl des Systems) sowie `MESHUP_NO_UPDATE=1` und
`MESHUP_UPDATE_URL` (siehe Automatische Updates). Den Kopplungs-Link nimmt das Handy auch
als Deep Link an (`adb shell am start -a android.intent.action.VIEW -d '<Link>'`).

## Protokoll

Gleich wie in der Android-App (`desktop/DesktopLink.kt`, `DesktopBridge.kt`):

- QR-Code: `meshup://link?k=<Schlüssel>&s=<Geheimnis>&a=<host:port,…>&n=<Name>&v=1`
  (Base64url). Das Geheimnis gilt zehn Minuten und koppelt genau ein Handy. `r=1`: auch über den
  Mesh-Node erreichbar (MeshUp im Browser: nur `r=1`, ohne `a`; Handy ab Stufe 9).
- Das Handy verbindet sich per TCP (Standardport 47475) – bzw. durch einen Tunnel über den Mesh-Node – und
  sendet `MSHD` 0x01.
  Danach folgt Noise_XX_25519_ChaChaPoly_SHA256 mit dem Prolog `MeshUp-desktop/1`; jede
  Noise-Nachricht ist `u16-Länge | Bytes`. Nachricht 2 trägt `{name, app, version, api,
  appVersion, kind?}` (`kind: "browser"` für MeshUp im Browser), Nachricht 3 `{name, secret|null, version, calls, api, appVersion, push}`
  (`calls` = 1: Anrufe über den Computer; die übrigen Felder siehe Verbindung zum Handy).
  Ohne gültiges Geheimnis wird nur das schon gekoppelte Handy angenommen; alle anderen bekommen
  vor dem Schließen `{t: "rejected", reason}`.
- Danach JSON in verschlüsselten Stücken (`u16-Länge | Chiffretext`, Klartext
  `Flag | ≤ 60000 Byte`, Bit 0 = letztes Stück, höchstens 16 MiB je Nachricht).
- Anfragen `{id, t, …}` → Antwort `{id, ok, …}` oder `{id, ok: false, error, code}` (`code`
  ab Stufe 4, z. B. `UNKNOWN_REQUEST`; ältere Apps schicken nur den Text).
  Methoden (Handy: `desktop/DesktopApi.kt`):
  - Lesen: `profile`, `chats`, `avatar`, `open`, `close`, `more`, `around`, `media` (Bild,
    Sprachnachricht, Link-, Vorschau- und Kartenbild; mit `card: true` die vCard bzw. ICS einer
    Karten-Nachricht samt Dateiname), `search`, `chatInfo`, `contacts`, `info`,
    `votes`, `reactors`, `fileInfo`, `fileChunk` (mit `wait`: ein Stück, das das Handy selbst noch
    lädt, vorziehen und kurz darauf warten – zum Streamen; ältere Apps antworten sofort mit Fehler,
    dann fragt der Computer nach einer Sekunde wieder)
  - Schreiben: `send`, `react`, `read`, `played` (Sprachnachricht hier abgespielt), `typing`,
    `edit`, `delete`, `forward`, `retry`, `poll` (ab Stufe 6 mit `endsAt`), `vote`, `pollClose`
    (eigene Umfrage beenden, Stufe 6), `locationRequest`, `locationDecline` und `locationShare
    {message, duration}` (Bitte um den Live-Standort, Stufe 7; Antwort `started` oder `confirmOnPhone`),
    `chatSet` (anheften, stumm, Favorit,
    Selbstlöschen), `clearChat`, `deleteChat`, `block`, `startChat`, `createGroup`, `group`
    (umbenennen, hinzufügen, entfernen, Admin, verlassen), `broadcast` (Broadcast-Liste anlegen,
    umbenennen, Empfänger hinzufügen und entfernen, löschen), `download` (Datei aufs Handy laden)
  - Dateien vom Computer: `upload` in Stücken (je ≤ 4 MiB, `{upload, name, offset, data}`), dann
    `sendMedia` (Fotos/Videos als Album in der gewählten Qualität, Dateien einzeln; läuft auf dem
    Handy weiter, Fortschritt als Ereignis), `sendVoice` (Opus in WebM → Ogg)
  - Status: `stories` (eigene mit `views`/`likes`, fremde mit `liked`, je Kontakt `muted`),
    `storyMedia`, `storySeen`, `storyReply`, `storyPost`, `storyDelete`, `storyViews` (je Aufruf
    `liked`), `storyLike {story, liked}`, `storyMute {key, muted}`; Antworten auf einen Status
    tragen in der Nachricht `storyId` und `storyGone` (abgelaufen, gelöscht oder nicht zu sehen)
  - Anrufe (nur mit `calls` ≥ 1 im Hello): `callStart {chat, video, members?}` (Gruppe: wer
    angerufen wird), `callAccept {camera}`, `callDecline`, `callHangUp`, `callJoin {chat}`,
    `callTake`, `callTransfer`, `callMute {muted}`, `callCamera {on, screen?}` (`screen` = der
    geteilte Bildschirm statt der Kamera), `callSignal {type, to}` (8 = Schlüsselbild, 9 = Bitrate
    senken; im Gruppenanruf an Absender `to`). Ton und Bild ohne `id`: `{t: "ca", d}` (u16 seq |
    ADPCM-Block) und `{t: "cv", f: […]}` (alle Fragmente eines Bildes; geteilter Bildschirm mit
    Flag Bit 2)
  - Stufe 16 – Medien eines Chats, Anrufliste, eigenes Profil (wie in der App):
    - `gallery {chat, tab, beforeTime?, beforeId?, limit?}` → `{chat, items, more, counts?}`: „Medien, Links und
      Doks“ eines Chats (`tab` = `media` Fotos und Videos, `docs` übrige Dateien, `links` Nachrichten mit
      Linkvorschau – ein Foto mit Link steht in beiden), ohne Gelöschtes und „Einmal ansehen“. Neueste zuerst
      nach (`time`, `id`), `limit` 60 (höchstens 200); die nächste Seite beginnt hinter `time`/`id` des letzten
      Eintrags (`beforeTime`/`beforeId`), `more` = es gibt ältere. Jeder Eintrag ist die Nachricht wie in `open`
      (`id`, `kind`, `time`, `outgoing`, `sender`, `image`, `file`, `link`, `album` …) samt `chat`. `counts` =
      `{media, docs, links, total}` nur auf der ersten Seite (`total` = die Zahl neben „Medien, Links und Doks“).
      Bilder, Vorschaubilder, Linkbilder und Dateien wie im Chat über `media`, `fileInfo`, `fileChunk`,
      `download` – für Nachrichten jedes Chats. Fehler: `CHAT_MISSING`, `CHAT_NOT_FOUND` (auch Chats, die die
      Chatliste nicht zeigt), `BAD_REQUEST` (unbekannter Reiter)
    - `calls {limit?}` → `{calls: [{id, chat, peerKey, title, avatarId, group, network, netLabel, outgoing,
      status, missed, video, time, sec}]}`: Anrufliste wie im Reiter „Anrufe“, neueste zuerst (`limit` 100,
      höchstens 300). `status` = `answered`, `missed` (eingehend verpasst), `unanswered` (ausgehend, keine
      Antwort), `declined` oder `failed`; `missed` = eingehend und nicht angenommen (rot); `chat` = Chat zum
      Öffnen (Einzelchat, Gruppe bzw. Netz-Chat), null, wenn es ihn nicht mehr gibt; `peerKey` nur bei
      Einzelanrufen mit MeshUp-Kontakten; `network`/`netLabel` bei Anrufen in einem anderen Netz (zurückrufen
      nur am Handy); `time` Beginn in ms, `sec` Dauer
    - `profileSet {name?, about?, avatarUpload?, avatarSize?, avatarRemove?}` → `{}`: eigenes Profil wie im
      Profil-Editor der App (Name höchstens 64, Info höchstens 140 Zeichen, getrimmt; an Kontakte und eigene
      Geräte). Das Profilbild kommt vorher per `upload` (`avatarUpload` = dessen ID, mit `avatarSize` prüft
      das Handy, ob es ganz da ist); nicht quadratische Bilder schneidet das Handy mittig zu – besser schneidet
      der Computer selbst zu. Danach kommt das Ereignis `profile` (mit neuer `avatarId`). Fehler: `NAME_EMPTY`,
      `UPLOAD`, `IMAGE`, `BAD_REQUEST` (`avatarUpload` und `avatarRemove` zugleich); bei einem Fehler ändert
      sich nichts
  - Stufe 17 – Neuer Chat auch mit Kontakten im Netz: `startTarget {target}` → `{chat}` mit der ID eines Ziels aus
    `forwardTargets`; ein bestehender Chat bleibt, ein MeshUp-Kontakt bekommt seinen auf dem Handy, ein Kontakt im
    Netz über die Bridge (create_dm, höchstens 15 s) – derselbe Weg wie beim Weiterleiten. Fehler `BAD_REQUEST`,
    `CHAT_NOT_FOUND`, `START_FAILED` (mit dem Grund der Bridge)
  - Stufe 18 – Status am Computer erstellen wie in der App (Handy: `desktop/DesktopStories.kt`):
    - Videostatus: `storyPost {upload, size, caption?, alsoNet?, mime}` mit `mime` = `video/…` (oder einer Datei, die
      am Kopf ein Video ist: MP4, MOV, 3GP, WebM, AVI) → `{story}`. Das Handy nimmt denselben Weg wie ein in der App
      gewähltes Video: umwandeln (720p), länger als 30 s (seit Stufe 19 90 s) auf den Anfang kürzen (es gibt keinen
      Fehler für lange Videos), Vorschaubild, an alle, die den Status sehen dürfen, mit `alsoNet` auch als Status im
      Netz der Bridge. Die Antwort kommt erst, wenn er verteilt ist – das Umwandeln dauert, also lange warten (Minuten);
      reißt die Verbindung vorher ab, wird er trotzdem fertig und erscheint mit dem Ereignis `stories`. Am Handy läuft
      dabei die Benachrichtigung „Status wird vorbereitet …“ mit „Abbrechen“. Fehler: `VIDEO` (nicht lesbar),
      `SEND_FAILED` (gescheitert bzw. am Handy abgebrochen – dann „Abgebrochen“), `UPLOAD`. Fotos (`mime` `image/…`
      oder ohne) wie bisher. Ältere Handys läsen ein Video als Foto (`IMAGE`) – darum die Funktion `storyVideo` in
      `phonecompat.js`
    - Im Profil (ohne eigene Stufe) `storyVideoMaxMs` = 30000 (seit Stufe 19 90000): so lang wird ein Videostatus
      höchstens, für den Hinweis „wird auf die ersten … gekürzt“
    - `storyPrivacy` → `{mode, except, only}`: „Status-Datenschutz“ wie in der App, `mode` = `contacts` („Meine
      Kontakte“), `except` („Meine Kontakte außer …“) oder `only` („Nur teilen mit …“); beide Listen (Schlüssel der
      Kontakte) kommen immer, so wie das Handy sie gespeichert hat
    - `storyPrivacySet {mode, except?, only?}` → `{}`: gespeichert wie in der App und mit den eigenen Geräten
      abgeglichen. Es zählt nur die Liste der gewählten Art (die andere bleibt); fehlt sie, bleibt die gespeicherte.
      Angeboten werden die gespeicherten, nicht blockierten Kontakte – dieselben wie in `contacts` ohne `blocked`,
      daher Namen und Bilder; andere Schlüssel fallen weg, außer sie standen schon in der Liste. Leer ist erlaubt
      („Nur teilen mit …“ ohne Auswahl: niemand). Kontakte in anderen Netzen gehören nicht dazu – dort gilt die
      Status-Privatsphäre des Netzes. Fehler: `BAD_REQUEST` (unbekannte Art, Liste kein Array). Ein Ereignis gibt es
      nicht – der Computer fragt beim Öffnen des Status-Editors neu
  - Stufe 19 – Videos zuschneiden wie in der App (Handy: `desktop/DesktopVideoTrim.kt`), ohne neue Anfrage, nur Felder:
    - `storyPost` mit einem Video und die Videos (`as: "video"`) in den `items` von `sendMedia` nehmen `trimStartMs` und
      `trimEndMs`: Anfang und Ende des Ausschnitts in ms im Quellvideo, je optional, Zahlen (Bruchteile werden
      gerundet). Ohne Anfang ab 0, ohne Ende bis zum Schluss – beim Status höchstens 90 s ab dem Anfang. Das Handy
      prüft gegen die Länge, die es selbst misst: 0 ≤ Anfang < Ende ≤ Länge (ein Ende bis 500 ms dahinter gilt als
      Ende – Browser messen anders), beim Status Ende − Anfang ≤ 90000. Fehler: `BAD_REQUEST` (ungültig, keine Zahl,
      Zuschnitt an einem Foto oder einer Datei), `VIDEO` (Länge nicht lesbar). `sendMedia` prüft alle Teile, bevor
      etwas gesendet wird; `storyPost` verwirft den Upload bei einem Fehler
    - Geschnitten wird wie in der App: Status umgewandelt (720p) und zugeschnitten; im Chat in einer umwandelnden
      Stufe beim Umwandeln, in `original` ohne Qualitätsverlust (nur das Ende weg: umgepackt; ab einem Anfang nur das
      Stück bis zum nächsten Schlüsselbild neu). Ohne die Felder wie bisher (Status: die ersten 90 s, Chat: ganz)
    - Im Profil `storyVideoMaxMs` = 90000: Status-Videos bis 90 s
    - Ältere Handys überlesen die Felder und schicken das ganze Video (Status: dessen Anfang) – darum die Funktion
      `videoTrim` in `phonecompat.js`; Zuschneiden erst ab dieser Stufe anbieten
  - Stufe 20 – aus dem Status in den Chat wie im Betrachter der App (Handy: `desktop/DesktopStories.kt`): `storyChat
    {story}` → `{chat}`, der Chat mit dem Verfasser eines fremden Status (`ChatRepository.chatForStory`) – bei
    MeshUp-Kontakten der Einzelchat (bei Bedarf angelegt), bei Status aus einem anderen Netz der Einzelchat dort (über
    die Bridge angelegt, falls es ihn noch nicht gibt, höchstens 15 s). Fehler: `STORY_NOT_FOUND`, `NOT_ALLOWED`
    (eigener Status), `START_FAILED` (kein Chat möglich, etwa Bridge nicht erreichbar). Ältere Handys: bei
    MeshUp-Kontakten `startChat {key}`, bei Status aus einem anderen Netz nicht angeboten (Funktion `storyChat` in
    `phonecompat.js`, Weg in `storymedia.js` `chatWay`)
  - Stufe 26 – Info zu einem Gruppenmitglied wie „Info anzeigen“ in der App (Handy: `desktop/DesktopMemberInfo.kt`):
    `memberInfo {chat, member}` → wie `chatInfo` eines Einzelchats (MeshUp-Kontakt bzw. Kontakt im Netz) samt `chat` =
    dem Einzelchat, wenn es ihn schon gibt – ohne einen anzulegen. Fehler `NOT_ALLOWED` (kein Mitglied, ich, anonym).
    Ohne Stufe dazu `chat` an `chatInfo` eines Einzelchats. Ältere Handys: Klick auf ein Mitglied, seinen Namen am
    Absender bzw. eine Erwähnung öffnet den Chat samt Info über `mentionChat` (Funktion `memberInfo` in `phonecompat.js`)
  - Stufe 22 – Mitglieder einer Netz-Gruppe verwalten wie in der Netz-Info der App (Handy: `desktop/DesktopNetMembers.kt`,
    Bridge-Link 1.14): `chatInfo` nennt `memberActions` (kick, ban, unban, invite, revoke), `reason`, `banned` und
    `invited`; `netMember {chat, member | identifier, action, reason?}` → `{}` bzw. `{pending: true}` (Fehler
    `MEMBER_FAILED` mit der Meldung der Bridge, `NOT_ALLOWED`, `BAD_REQUEST`), `netMemberCandidates {chat}` →
    `{contacts, phone, byId, idHint}`. Ohne Stufe dazu `memberCount` (Zahl aller Mitglieder großer Gruppen). Ältere
    Handys: keine Verwaltung (Funktion `netMembers` in `phonecompat.js`)
  - Stufe 28 – Teil-Updates statt ganzer Listen (Handy: `desktop/DesktopDiff.kt`, Computer: `renderer/partial.js`): `chats`
    mit `partial: true` (nur geänderte bzw. neue Chats, `order` = alle IDs), `messages` mit `partial: true` (geänderte
    bzw. neue Nachrichten, `removed` = gelöschte IDs); das erste `chats` einer Verbindung und die Antwort auf `open` sind
    ganz, Unverändertes schickt das Handy nicht mehr. Ohne Stufe dazu: `open` mit `read: false` (nicht als gelesen
    markieren – der Computer öffnet den Chat nach dem Verbinden bzw. aus dem Hintergrund, ohne dass jemand hinsieht) und
    `media` mit `preview` (Foto verkleinert, längste Seite in Pixeln; Blase, Album, Zitat und Übersicht nehmen 640)
  - Stufe 29 – Erwähnungen in Bildunterschriften (Handy: `desktop/DesktopMentions.kt`, Computer: `renderer/sendview.js`),
    ohne neue Anfrage, nur ein Feld: Jeder Teil in `items` von `sendMedia` nimmt `mentions` (`[{id, start, length}]` wie
    bei `send`) in seiner `caption`; das Handy kürzt den Leerraum außen und rückt die Bereiche mit, in Gruppen und
    Netz-Gruppen gehen sie mit dem Foto bzw. der Datei. Der Sendedialog zeigt dafür nach „@“ dieselben Vorschläge wie das
    Eingabefeld (`mentionsuggest.js`). Ältere Handys überlesen das Feld – dort keine Vorschläge in der Bildunterschrift
    (Funktion `captionMentions` in `phonecompat.js`)
  - Stufe 38 – Weiterleiten mit „Zuletzt kontaktiert“ wie in der App (Handy: `ChatTargets.contactedFirst`, Computer:
    `renderer/forwardpick.js`), ohne neue Anfrage, nur ein Feld: `forwardTargets` mit `layout: "contacted"` liefert die
    Abschnitte `contacted` (bis 8 Chats, in die man zuletzt selbst geschrieben bzw. angerufen hat) und `chats` (die übrigen
    nach letzter Aktivität); Kontakte ohne Chat (`contacts`, `network`) nur mit Suche, als Abschnitte mit `searchOnly:
    true` – ohne Suche fehlen sie, `searchHint: true` sagt dann, dass es sie gibt (Hinweis unter der Liste). „Neuer Chat“
    und „In Chat teilen“ (Status, `for: "storyShare"`) fragen ohne `layout`. Ältere Handys überlesen das Feld – dann die
    Abschnitte von Stufe 15 (Funktion `forwardContacted` in `phonecompat.js`)
  - Stufe 40 – Status-Editor wie in der App (Handy: `desktop/DesktopStoryOverlays.kt`, Computer: `renderer/storyeditor.js`,
    `renderer/storylayers.js`), ohne neue Anfrage, nur Felder: `storyPost` mit einem Foto bzw. Video nimmt `overlays` =
    Ebenen von hinten nach vorn `[{kind: "text"|"emoji"|"sticker", text?, sticker?, color, x, y, scale, rotation, size,
    highlight?}]` (Mitte `x`/`y` 0…1 im fertigen Bild, `rotation` Grad im Uhrzeigersinn, `size` Schriftgröße vom Regler
    0,5…3, `scale` 0,3…6, `color` ARGB mit Vorzeichen wie ein Kotlin-Int, `highlight` = `{kind: "none"|"outline"|"box",
    color?, alpha?, weight?: "thin"|"medium"|"thick"}` – ohne `color` automatisch im Kontrast, `sticker` = ID aus
    `stickers`) und `strokes` = `[{color, width, points: [[x, y], …]}]` (`width` relativ zur Bildbreite). Das Handy liest
    nachsichtig (Unbekanntes fällt weg, Zahlen auf ihre Grenzen; höchstens 40 Ebenen, Text bis 700 Zeichen, 200 Striche
    mit je 2000 Punkten – der Computer vereinfacht Striche vorher) und brennt sie wie sein Editor ein: ins Foto in dessen
    Auflösung (höchstens 2048 px, auf Weiß) bzw. als Overlay ins Video im Seitenverhältnis des Videos; der Zuschnitt der
    Stufe 19 bleibt, Sticker, die es auf dem Handy nicht (mehr) gibt, fallen weg. Ältere Handys überlesen die Felder –
    darum die Funktion `storyEditor` in `phonecompat.js`; die Werkzeuge erst ab dieser Stufe
  - Stufe 41 – eigene Emoji der Netze (Steam-Emoticons, Discord-/Matrix-Emoji; Handy: `desktop/DesktopCustomEmojis.kt`,
    `data/CustomEmojis.kt`, Computer: `renderer/customemoji.js`, gezeichnet in `renderer/textformat.js`): Nachrichten tragen
    `emojis` = `[{start, length, name, id, animated, w, h}]` (Bereiche im Rohtext wie `mentions`, dort steht der Kurzname
    „:name:“; `id` = SHA-256 des Bildes, `w`/`h` seine Maße), Reaktionen und `reactors` `image` (= `id`, `emoji` ist dann der
    Kurzname); `{t: "customEmoji", emoji: id}` → `{mime, data}` liefert das Bild (PNG, GIF, WebP bzw. JPEG – am Computer
    nach Inhalt auf der Platte gemerkt wie Sticker, `main/files.js`). Der Computer zeigt es als
    `<img class="custom-emoji" alt=":name:" title=":name:">` in Zeilenhöhe im Text (Formatierung, Links und Erwähnungen
    bleiben; mit anders angezeigten Namen rücken die Bereiche mit), groß wie Emoji-only und in Reaktionen; fehlt das Bild,
    steht wieder der Kurzname da. Ältere Handys schicken nichts davon, ältere Computer überlesen die Felder (Funktion
    `customEmoji` in `phonecompat.js`)
  - Stufen 42–55 (aktuell 55, `DesktopProtocol.API_LEVEL` bzw. `API_LEVEL` in `phonecompat.js`) stehen bei ihrer Funktion:
    42 Blockieren und Nutzersuche im Netz, 43 Umfrageergebnisse über die Bridge, 46 Netz-Communitys, 48 „Einmal ansehen“
    senden, 49 Schreibrechte, 50 Mitglieder einer Community, 51 Einladungen zu Communitys, 52 WhatsApp-Einladungen,
    Einmal-Ansicht nur am Handy und Kommentare – alle in [Netze › Computer](../docs/netze.md#computer); 44 Chatliste im
    M3-Stil und Archiv (`archived` an „chats“, „chatSet“ mit `archived`), 45 eigene Listen, 53 Listen ordnen, 54 alle
    Filter-Chips ordnen bzw. ausblenden und 55 auch die Netz-Chips
    ([Mehrgeräte](../docs/mehrgeraete.md#eigene-listen-der-chatliste)), 47 MeshUp-Communitys
    ([MeshUp-Communitys](../docs/communities-meshup.md#computer-stufe-47)), 53 außerdem Community löschen, aus der Community
    entfernen und Bilder nicht beigetretener Gruppen ([Löschen](../docs/communities-meshup.md#löschen),
    [Mitglieder entfernen](../docs/communities-meshup.md#mitglieder-entfernen)); zusammengefasst auch oben unter „Was geht“
  - Stufe 62: Feed – `{t: "feed", action, …}` mit `timeline` (`limit`, `beforeAt`, `beforeId`, `tag` →
    `{posts, more, tags, new}`), `author` (`key` → `{person, posts, more, followers, following}`), `post` (`author`, `post` →
    `{found, post, replies}` bzw. `{found: false, person}`), `people` (→ `{following, followers, suggestions, muted}`), `send`
    (`text`, `uploads: [{upload, size, mime}]`, `reply`, `quote` → `{post}`; bis zu vier Fotos oder ein Video, vorher per
    „upload“), `react` (`emoji` bzw. null), `boost`, `delete` (`post`, mit `author` ein fremder Kommentar unter einem eigenen
    Beitrag), `follow` (`key`, `follow`), `removeFollower`, `mute` (`key`, `muted`), `share` (`targets` wie „forward“),
    `likers`, `seen`, `policy` (wer darf mir folgen: `everyone`/`contacts`); Bilder per `{t: "feedMedia", image}` (am Computer auf der Platte gemerkt, `main/files.js`), das Video
    eines Beitrags per „fileInfo“/„fileChunk“/„download“ mit `feed: "<Konto>/<ID>"`; Ereignis „feed“ `{new}` beim Verbinden
    und bei jeder Änderung. Felder der Beiträge und Personen in `DesktopFeeds.kt`; siehe [Feed](../docs/feeds.md#computer-und-web-stufe-62)
  - Stufe 63: Feed wie in der App seit Stufe 62 – keine neue Anfrage, nur Aktionen und Felder von „feed“: `edit`
    (`post`, `text`, `mentions` → `{}`; eigener Beitrag bzw. Kommentar, kein geteiltes Abbild – sonst NOT_ALLOWED, ohne Text und ohne
    Medien NO_TEXT) und `mentionable` (→ `{people}`: meine Follower); `send` nimmt `mentions: [{id, start, length}]`
    (erwähnt bleibt, wer mir folgt), für ein Video `trimStartMs`/`trimEndMs` (höchstens 3 Minuten, sonst
    BAD_REQUEST) und eine einzelne GIF-Datei (`mime` image/gif bzw. am Kopf erkannt – unverändert als Datei). Am Beitrag
    dazu `canEdit`, `editedAt` (0 = nie), `mentions` und `gif: {w, h, thumbId, size} | null` (statt `video`; das erste Bild
    steht zusätzlich in `images`, damit Computer mit Stufe 62 ein Standbild zeigen; die Datei per „fileInfo“/„fileChunk“ mit
    `feed`). Ereignis „feedNotice“ `{kind: follow|request|comment|answer|reaction|mention, key, name, avatarId, author, post, text, others}`
    nur an Computer ab Stufe 63 und nur während der Verbindung. Ältere Handys: der Computer bietet nichts davon an
    (phonecompat.js `feedEdit`, `feedMentions`, `feedGif`, `feedTrim`, `feedNotices`)
  - Stufe 64: Feed – was die App schon konnte, wieder nur Aktionen und Felder von „feed“: `answerRequest`
    (`key`, `accept` → `{}`; `people` nennt dazu `requests`, Personen `requestAt`, `timeline` und der eigene `author` die Zahl
    `requests`), `followLink` (→ `{link}`: Kontaktkarte mit `f=1`), `prefs` und `setPrefs` (`keepDays`, `autoplayVideos`,
    `notifyFollowers`, `notifyComments`, `notifyReactions`, `notifyMentions` → `{prefs, keepChoices, policy}`; `keepDays` nur
    aus `keepChoices`, sonst BAD_REQUEST), `draft` (→ `{text}`) und `saveDraft` (`text`), `block` (`key`; das eigene Konto
    NOT_ALLOWED). `timeline` nimmt `query` (Suche im Text; `tag` und `query` fragt das Handy in der Datenbank ab), `boost`
    nimmt `comment` (am Beitrag `comment`). Am `video` eines Beitrags `ready` und `size`, an `timeline`/`author`/`post`
    `autoplay`; das Ereignis „feed“ kommt auch bei geänderten Einstellungen. Der QR-Code zum Link entsteht am Computer
    (`text-qr` im Hauptprozess, im Browser `textQr` mit der nachgeladenen Bibliothek). Ältere Handys: der Computer bietet
    nichts davon an (phonecompat.js `feedRequests`, `feedFollowLink`, `feedSearch`, `feedSettings`, `feedBoostComment`,
    `feedDraft`, `feedBlock`, `feedInlineVideo`); ältere Computer überlesen die Felder
  - Stufe 65: Feed – Umfragen, geplante Beiträge, Fotos in hoher Qualität, wieder nur Aktionen und Felder von
    „feed“: am Beitrag `poll` (`{options, endsAt, counts, total, myVote, ended}`, `myVote` −1 = keine Stimme), `vote`
    (`author`, `post`, `option` – `null` nimmt die Stimme zurück → `{changed}`; ohne Umfrage NOT_ALLOWED), `send` nimmt
    `poll` (`{options, days}`: 2 bis 6 Antworten, `days` 1, 3, 7 oder 0 = ohne Ende; nur mit Text, nicht an Kommentaren);
    `schedule` (`text`, `at`, `uploads`, `mentions`, `poll`, `trimStartMs`/`trimEndMs` → `{scheduled}`), `scheduled`
    (→ `{scheduled: [{id, at, text, images, video, gif, poll, pollDays, thumbId, failed}], exactAlarms}` – dieselbe Liste
    nennt `author` beim eigenen Konto), `cancelScheduled` und `postScheduled` (`scheduled`); `prefs`/`setPrefs` kennen
    `hqPhotos`; an jedem Foto `full` (`{ready, size}` – die Datei in voller Qualität, per „fileInfo“/„fileChunk“/„download“
    mit `feed: "<Konto>/<ID>"` und `photo: <Nummer ab 0>`). Das Ereignis „feed“ kommt auch bei geänderten geplanten
    Beiträgen. Mit Fotos bzw. Video lädt der Computer erst hoch (`feed-post` im Hauptprozess, im Browser `feedPost`: mit
    `at` wird geplant statt gepostet). Ältere Handys: der Computer bietet nichts davon an (phonecompat.js `feedPolls`,
    `feedSchedule`, `feedHqPhotos`); ältere Computer überlesen die Felder
  - Stufe 66: Feed – Mehrfachauswahl, Umfrage beenden, Stimmen ansehen, geplante Beiträge bearbeiten, wieder nur
    Aktionen und Felder von „feed“: `poll` nennt dazu `multi`, `myVotes`, `voters` (wie viele abgestimmt haben), `closedAt`
    und `own`; `vote` nimmt `options` (Liste der gewählten Antworten als ganze Stimme, leer nimmt sie zurück – `option` gilt
    weiter), `poll` an `send`/`schedule` nimmt `multi`; `endPoll` (`post` → `{ended}`) und `voters` (`post` → `{options:
    [{text, voters: [{key, name, avatarId, at}]}], voters, multi}`) nur am eigenen Beitrag mit Umfrage (sonst
    NOT_ALLOWED); `editScheduled` (`scheduled`, `text`, `at`, `mentions`, `poll`, `media: "keep" | "none"`, `uploads`,
    `trimStartMs`/`trimEndMs` → `{scheduled}`: ohne `uploads` an Ort und Stelle, mit `uploads` ersetzt ein neuer Plan den
    alten – `feed-post` im Hauptprozess bzw. `feedPost` im Browser nehmen dafür `scheduled`); ein geplanter Beitrag nennt
    `pollMulti`, `mentions`, `trimStartMs`/`trimEndMs`. Das Ereignis „feed“ kommt auch, wenn eine Datei des Feeds am Handy
    fertig geladen ist. Ältere Handys: der Computer bietet nichts davon an (phonecompat.js `feedPollMulti`, `feedPollEnd`,
    `feedPollVoters`, `feedScheduleEdit`, `feedFileReady`); ältere Computer überlesen die Felder
  - Stufe 67: Abwesenheit des Gegenübers – `away` (`{from, until, text}`) an MeshUp-Einzelchats in „chats“, siehe oben
  - Stufe 68 (aktuell): Status-Editor wie in der App (Handy: `desktop/DesktopStoryTools.kt`): `storyTools` → `{weather: {enabled,
    places}, music: {enabled}}` (Schalter des Handys, zuletzt gewählte Orte ohne Koordinaten); `storyWeather` (`action: "search"`,
    `query` → `{places: [{name, details, lat, lon}]}`; `"weather"` mit einem Ort bzw. `"here"` für den ungefähren Standort des Handys
    → `{weather: {name, kind, celsius, low, high, night, fahrenheit}, places}`); `storyMusic` (`"start"` → `{now, liked}`, `"search"`
    → `{tracks}`, `"cover"` mit `track`, `side` → `{mime, data}`, `"load"` mit `track`, `seconds` → `{ready, progress}`, danach die
    Datei per „fileInfo“/„fileChunk“ mit `storyMusic: <Titel>`); „storyPost“ nimmt `overlay` + `overlaySize` (Upload: durchsichtiges
    PNG über dem Video), `music` (`{track, startMs, endMs}`) und `linkCard: false`. Fehler `WEATHER_OFF`, `MUSIC_OFF`, sonst
    `TOOL_FAILED` mit dem Text des Handys. Warum über das Handy: Dort liegen Schalter, Orte und Zugang, der Dienst sieht nur eine
    Adresse, und die Seite im Browser darf nach ihrer CSP ohnehin nirgendwo sonst anfragen (wie bei der Karte, Stufe 24)
  - Was das Handy nach dem Verbinden selbst schickt (`chats`, `calls`, `liveMap`, `sos`, `netLogins`), fragt der Computer
    nicht noch einmal an – nur, wenn es binnen 2,5 s ausbleibt bzw. die Oberfläche mitten in der Sitzung geladen wurde
    (`renderer/sessionpush.js`)
  - Ereignisse vom Handy: `{t: "event", e: "chats" | "messages" | "profile" | "stories" |
    "progress" | "calls" | "storyUpload", …}` (`calls`: Anrufliste wie die Antwort auf `calls`, die neuesten 100, beim
    Verbinden und bei jeder Änderung – nur an Computer ab Stufe 16; `storyUpload`: Fortschritt eines eigenen Status beim
    Vorbereiten, `progress` 0…1 bzw. `null` = fertig, auch für Status vom Handy – ohne neue Stufe); für Anrufe `call` (Stand oder `null`, mit `profile`, `screenSharing` und im
    Gruppenanruf `participants[].camera`), `ca`/`cv` (Ton bzw. ein Videofragment von Teilnehmer
    `k`, je Absender eigene Nummern), `callKeyframe`, `callSlow`, `callVideoDrop`
  Lebenszeichen mit `{t: "ping"}`/`{t: "pong"}`, siehe Verbindung zum Handy.
- mDNS: `_meshup-desktop._tcp` mit TXT `k` = erste 16 Hex-Zeichen von SHA-256(Schlüssel).

## Verbindung zum Handy

Alles ist in beide Richtungen abwärtskompatibel: Neue Felder übergehen ältere Gegenstellen, was
eine ältere Gegenstelle nicht schickt, wird erschlossen.

- **Lebenszeichen** (`src/shared/link.js`, Liveness; auf dem Handy `LinkLiveness` in
  `DesktopProtocol.kt`): Es zählt nur, was ankommt – Node rechnete beim Socket-Timeout auch das
  eigene Schreiben mit, die eigenen Pings hielten ein verstummtes Handy früher ewig „verbunden“.
  Der Computer sendet spätestens alle 10 s (Fenster vorn, Anruf, offene Anfrage) bzw. 25 s selbst
  etwas und trennt nach 20 s bzw. 45 s ohne alles vom Handy; das Handy pingt nach 25 s Stille und
  trennt nach 60 s. Große eigene Sendungen verlängern die Frist (gerechnet mit 32 KiB/s), denn die
  Antwort steht hinter den Daten. Nach dem Ruhezustand, beim Holen des Fensters und bei Anfragen
  nach mehr als 5 s Stille fragt der Computer nach (Antwort binnen 6 s). **Stille allein trennt nicht
  mehr, wenn die eigene Uhr nicht lief:** Kommt die Prüfung am Computer mehr als 5 s zu spät (Browser
  drosseln die Zeitgeber eines Tabs im Hintergrund auf einen je Minute, im Ruhezustand stehen sie),
  fragt er nach und trennt erst, wenn darauf bis zur nächsten Prüfung nichts kam – vorher fiel ein
  Tab im Hintergrund bei schlafendem Handy etwa jede Minute aus der Verbindung. Das Handy fragt nach
  60 s Stille ebenfalls erst nach (`LinkLiveness.Action.PROBE`, Antwort binnen 5 s).
- **Schneller Reconnect** (Handy): Kommt die App in den Vordergrund, geht der Bildschirm an,
  wechselt das Netz oder kommt ein Weckruf, verbindet es sofort neu bzw. prüft die Verbindung
  (Antwort binnen 4 s); die Wartezeit fängt dann wieder bei 2 s an, die mDNS-Suche startet neu.
  Alle bekannten Adressen werden gleichzeitig angewählt (leicht versetzt), der Handshake läuft nur
  über die erste, die antwortet.
- **Im Standby flott** (Handy, `LinkAwake.kt`): Im Doze laufen Zeitgeber nicht, und ein Paket weckt die
  CPU nur für einen Augenblick. Ein Partial-WakeLock („MeshUp:desktop“) hält sie deshalb wach, solange
  die Verbindung etwas zu tun hat – und nur dann: bis eine Anfrage beantwortet ist und 3 s danach
  (Folgeanfragen), 1 s je Ereignis an den Computer (sammeln, senden), beim Verbinden, in kurzen
  Pausen bis 5 s (neu verbinden nach einem Abriss, die ersten Fehlversuche) und während einer
  Nachfrage. Ein verbundener, unbenutzter Computer hält das Handy nicht wach; sein Ping kostet wie
  bisher nur die Zeit bis zum Pong. Vorher kamen Antworten und neue Nachrichten im Standby oft erst
  mit dem nächsten Ping an (bis 25 s), und aus einer Sekunde Wartezeit wurden Minuten.
- **Sitzungsende ohne Hängen** (Handy): Vorbei ist eine Sitzung, sobald die Leitung zu ist – jede
  ihrer Aufgaben, die scheitert, schließt sie sofort. Auf das Aufräumen wartet die Schleife höchstens
  2 s, dann verbindet sie neu. Vorher wartete sie ohne Frist: Hing eine Anfrage des Computers fest,
  galt er weiter als „verbunden“, und bis zum Neustart der App gab es keinen neuen Versuch.
- **Anklopfen am Mesh-Node** (Browser): Ist das Handy am Node, aber nicht verbunden, schickt die Seite
  ihr `watch` erneut (sichtbar: beim Zurückkommen und jede Minute). Der Node meldet sie dem Handy dann
  noch einmal als erreichbar, und das Handy verbindet sofort bzw. prüft eine Sitzung, die es noch für
  offen hält (`RelayTransport.linkAnnounced`) – jede Meldung zählt, nicht nur der Wechsel von „weg“ zu
  „da“. Ältere Apps übergehen die wiederholte Meldung.
- **Im Standby verbunden** (Handy): Solange ein Computer verbunden ist, hält der Vordergrunddienst
  (`MeshService`, Typ connectedDevice) die App wach – auch im Push-Modus und ohne „Im Hintergrund
  erreichbar“, nach dem Neustart des Handys ebenso. Ein Vordergrunddienst darf auch im Doze ins Netz;
  eine Ausnahme von der Akku-Optimierung braucht es nicht. Ist der Computer weg, entscheidet
  `LinkKeepAwake` (`LinkPresence.kt`): Mit Push, dessen aktuelle Adresse der Computer beim letzten
  Verbinden bekam (ab Stufe 4) bzw. während der Verbindung bestätigt hat (ab Stufe 8), läuft der Dienst noch
  10 Minuten nach dem letzten Lebenszeichen, dann
  schläft die App – kommt der Computer wieder, weckt er sie. Kennt er die aktuelle Adresse nicht (nie mit
  Push verbunden, Adresse seitdem neu), wartet der Dienst höchstens 30 Minuten, und „Verknüpfte Geräte“
  sagt, dass MeshUp am Computer einmal laufen muss, während die App offen ist – vorher lief der Dienst
  dann ohne Ende, ein ausgeschalteter Computer hielt das Handy dauernd unter „Aktive Apps“. Ohne Push
  sucht der Dienst weiter, sonst fände der Computer das Handy erst beim Öffnen der App wieder – höchstens
  einen Tag lang; die Versuche werden dabei seltener (höchstens jede Minute, ab 10 Minuten alle 5, ab
  einer Stunde alle 15 Minuten). Ohne Lebenszeichen (nie gesehen) und abgewiesene Computer zählen nicht.
  Netzwechsel, App öffnen, Weckruf und ein Fund per mDNS versuchen sofort, „Bildschirm an“ einmal.
  Schalter „Im Hintergrund verbunden bleiben“ (an) aus: nur, solange ein Computer verbunden ist, und
  fünf Minuten danach.
- **Ehrliche Anzeige** (Handy): Die dezente Benachrichtigung sagt „Mit Computer verbunden“, die ersten
  90 s ohne Verbindung „Verbindet mit „Name“ …“, danach „Computer „Name“ nicht erreichbar · zuletzt 14:52“
  – und nichts zum Computer, wenn der Dienst aus anderen Gründen läuft. „Verknüpfte Geräte“ zeigt
  „Verbunden“, „Verbindet …“ bzw. „Nicht erreichbar seit 14:52“. „Zuletzt“ ist das letzte Lebenszeichen
  des Computers (gespeichert beim Verbinden, alle 5 Minuten und beim Trennen).
- **Zurück im Netz ohne Weckruf** (Handy): Wechselt das WLAN, versucht es die laufende App sofort.
  Schläft sie im Push-Modus, friert Android sie nach etwa einer Minute ein; dann kommt der
  Netzwechsel-Rückruf nicht an (im Emulator gemessen). Darum sieht die Prüfung im Schlaf (etwa alle
  15 Minuten, siehe `BackgroundWake.kt`) 10 s lang nach. Steht die Verbindung, startet der Dienst – aus
  dem Hintergrund über einen exakten Wecker („Wecker und Erinnerungen“). Ohne den kappt Android die
  Verbindung nach Sekunden (Hintergrund ohne Dienst); der Computer merkt das und weckt das Handy per
  Push, dann darf der Dienst starten.
- **Weckruf** (`src/main/wake.js`): Mit „Push statt Dauer-Dienst“ meldet das Handy im Hello seine
  Push-Adresse (`push`). Ist es nicht verbunden, schickt der Computer einen Weckruf wie die App an
  Kontakte – kurz nach dem Start und nach einem Verlust, nach dem Ruhezustand, beim Holen des
  Fensters, dann mit wachsenden Abständen (1, 2, 5, 10, 30 min) und auf Knopfdruck („Handy
  wecken“). Das Handy startet daraufhin und verbindet sich. Von selbst gehen je Verlust höchstens
  sechs Weckrufe raus, danach nur noch, wenn jemand am Computer sitzt (höchstens alle 30 min).
  Ändert sich die Adresse während der Verbindung (Push ein- oder ausgeschaltet, neues FCM-Token,
  andere ntfy-Adresse), schickt ein Handy ab Stufe 8 `{t: "push", push}`; der Computer speichert sie
  und bestätigt mit `{t: "pushOk", push}` – erst dann verlässt sich das Handy darauf und lässt nach
  einem Verlust den Dauer-Dienst weg. Ältere Computer überlesen die Nachricht.
- **Absage**: Ein Handy, das der Computer nicht (mehr) kennt, bekommt verschlüsselt
  `{t: "rejected", reason}` – `unknown-phone` (ein anderes ist gekoppelt), `not-paired` (gar keins)
  oder `pairing-expired` (Code abgelaufen). Das Handy zeigt das unter „Verknüpfte Geräte“ mit
  „Entfernen“ und versucht es nur noch alle 30 Minuten, sofort erst nach neuem QR-Scan. Ältere
  Computer ohne Absage erkennt es an drei sofortigen Abbrüchen in Folge. Der Computer zeigt
  dezent „Ein anderes Handy (Name) versucht sich zu verbinden“ mit „Neu koppeln“: Der QR-Code
  erscheint, das bisherige Handy bleibt gekoppelt, bis das neue gescannt hat. Meldet man den
  Computer am Handy ab, während er verbunden ist, schickt das Handy `{t: "unlinked"}` – der
  Computer vergisst es dann und zeigt wieder den QR-Code. Umgekehrt genauso: Meldet man am Computer das
  Handy ab (im Browser: „Abmelden“), bekommt es `{t: "unlinked"}` und vergisst ab Stufe 9 den Computer.
- **Funktionsstufe** (`api` im Hello, `src/renderer/phonecompat.js`, `DesktopProtocol.kt`):
  1 Chats lesen und schreiben, 2 Fotos, Videos, Dateien, Sprachnachrichten, Umfragen, Bearbeiten,
  Chats verwalten, Gruppen, Kontakte, Suche, Status, 3 Anrufe (`calls`), 4 Fehlercodes, Absage,
  Weckruf-Adresse, Lebenszeichen, 5 Broadcast-Listen (`broadcast`), 6 Umfragen mit Laufzeit und
  beenden (`poll` mit `endsAt`, `pollClose`), 7 Bitte um den Live-Standort (`locationRequest`,
  `locationShare`, `locationDecline`, Blasen der Art 8), 8 neue Push-Adresse während der Verbindung
  (`push`, `pushOk`), 9 über den Mesh-Node (QR-Code mit `r=1`, Tunnel), `{t: "unlinked"}` auch vom Computer
  ans Handy und `{t: "pushOk", push: null}`, wenn der Computer eine Adresse nicht wecken kann (10 bis 15 siehe
  `phonecompat.js`), 16 Medien eines Chats, Anrufliste und eigenes Profil (`gallery`, `calls` samt Ereignis,
  `profileSet`), 17 Neuer Chat mit Kontakten im Netz (`startTarget`), 18 Status am Computer erstellen wie in der App
  (Videostatus über `storyPost` mit `mime`, `storyPrivacy`, `storyPrivacySet`), 19 Videos zuschneiden (`trimStartMs`,
  `trimEndMs`), 20 aus dem Status in den Chat (`storyChat`). Ohne `api` gilt `calls` als Stufe 3, sonst fragt der Computer
  einmal mit einer Suche ohne Text nach (Stufe 2) – „Unbekannte Anfrage“ heißt Stufe 1. Ist die App
  auf dem Handy für eine Funktion zu alt, sagt das der Hinweis oben in der Chatliste (mit Version
  und Link zur Nightly), die Knöpfe sind gesperrt, und statt „Unbekannte Anfrage“ heißt es „Dafür
  ist MeshUp auf dem Handy zu alt – bitte aktualisieren“.

Gespeichert wird nur der eigene Schlüssel (wenn möglich über den Schlüsselbund des Systems
verschlüsselt) und welches Handy gekoppelt ist – keine Chats.

## Lizenzhinweise (NOTICE)

Die Schrift Roboto in `src/renderer/fonts/` (variabel, lateinisch samt Erweiterungen, aus dem npm-Paket
`@fontsource-variable/roboto` 5.3.0) steht unter der SIL Open Font License 1.1 – Copyright 2011 The Roboto Project Authors
(https://github.com/googlefonts/roboto-classic); der vollständige Lizenztext liegt daneben in `LICENSE-Roboto.txt` und
wird mit MeshUp im Browser unter `fonts/` ausgeliefert.

Die Schriften des Status-Editors (`story-*.woff2`, Noto Serif und Dancing Script aus den npm-Paketen `@fontsource-variable/noto-serif`
und `@fontsource-variable/dancing-script` 6.0.1) stehen ebenfalls unter der SIL Open Font License 1.1; Urheber und Lizenztext in
`LICENSE-Status-Schriften.txt` daneben.

Die Emoji-Daten in `src/renderer/emojidata.js` (und damit im `app.js` von MeshUp im Browser) stammen aus
emojibase-data; dessen Namen und Suchbegriffe aus dem Unicode CLDR. Beide Hinweise stehen auch im Kopf der Datei.

emojibase-data (https://emojibase.dev):

```
MIT License

Copyright (c) 2017-2019 Miles Johnson

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

Unicode CLDR (https://cldr.unicode.org): Unicode License v3 (SPDX `Unicode-3.0`), Copyright © 1991-2025
Unicode, Inc. – der vollständige Text steht im Kopf von `src/renderer/emojidata.js`.

Für die Sticker (erst bei Bedarf geladen, siehe [Sticker](#sticker)):

- **ONNX Runtime Web** 1.30.0 (https://github.com/microsoft/onnxruntime, npm `onnxruntime-web`): MIT License,
  Copyright (c) Microsoft Corporation. Die WebAssembly-Datei enthält weitere Teile unter eigenen Lizenzen (u. a. ONNX,
  Protocol Buffers, Eigen, Abseil, FlatBuffers – https://github.com/microsoft/onnxruntime/blob/main/ThirdPartyNotices.txt).
  Text in `src/renderer/vendor/ort/LICENSE.txt` (von `tools/vendor.js` angelegt, im Browser unter `vendor/ort/`).
- **lottie-web** 5.13.0 (https://github.com/airbnb/lottie-web, `lottie_light`): MIT License, Copyright (c) 2015 Bodymovin –
  Text in `src/renderer/vendor/LICENSE-lottie-web.md`.
- **U²-Netp** (U²-Net, Xuebin Qin u. a., https://github.com/xuebinqin/U-2-Net): Apache License 2.0 – nach ONNX
  konvertiert, Gewichte FP16 (`src/renderer/models/u2netp_320_fp16w.onnx`).
- **MagicTouch** (MediaPipe, Google LLC, Model Card https://storage.googleapis.com/mediapipe-assets/Model%20Card%20MagicTouch.pdf):
  Apache License 2.0 – aus TensorFlow Lite nach ONNX konvertiert, Gewichte FP16 (`src/renderer/models/magic_touch_512.onnx`).
  Hinweise zu beiden Modellen in `src/renderer/models/NOTICE.txt`, der Lizenztext daneben in `LICENSE-Apache-2.0.txt`
  (beides auch im Browser unter `models/`).
