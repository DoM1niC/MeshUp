# Verbundene Netze (über eine eigene Bridge)

Optional und bewusst unauffällig: Wer eine eigene Bridge betreibt (`meshup-bridge`, eigenes Repo, Go,
AGPL, plus das Gateway im Mesh-Node-Code, siehe [meshup_node](https://git.3dns.eu/dom1nic/meshup_node/src/branch/main/README.md), „Gateway“),
liest und beantwortet Chats aus einem anderen Netz – zunächst WhatsApp – in MeshUp. Ohne gekoppelte
Bridge zeigt die App davon nichts: keine Plakette, kein Filter, kein Benachrichtigungskanal.

**Inhalt:** [Ehrliche Kennzeichnung](#ehrliche-kennzeichnung) · [Koppeln](#koppeln) ·
[Logins](#logins) · [Netz-Chats](#netz-chats) · [Medien](#medien) · [Verlauf](#verlauf) ·
[Neuer Chat, Kontakte, Info](#neuer-chat-kontakte-info) · [Status](#status) · [Datenmodell](#datenmodell) ·
[Weiche für x:-IDs](#weiche-für-x-ids) · [Computer](#computer) · [Was noch fehlt](#was-noch-fehlt)

## Ehrliche Kennzeichnung

Die MeshUp-Verschlüsselung (Noise X bzw. XX) reicht bis zur eigenen Bridge. Dort entschlüsselt die
Bridge, ab dort gilt die Verschlüsselung des Netzes. Die Bridge sieht Inhalte, der Betreiber des
Netzes Metadaten. Deshalb haben Kontakte in anderen Netzen **keine Sicherheitsnummer**, kein
„bestätigt“; Anrufe mit WhatsApp-Kontakten laufen über die eigene Bridge (Bridge-Link 1.15 `call.v2`, siehe unten);
Netz-Chats tragen statt „Ende-zu-Ende-verschlüsselt“ den
Hinweis „Über …: Die MeshUp-Verschlüsselung reicht bis zu deiner Bridge“ und eine Plakette „über
WhatsApp“ mit neutralem Symbol (kein Logo).

## Koppeln

Einstellungen → Erweitert → **Verbundene Netze** → „Bridge koppeln“ (QR-Code von
`meshup-gateway pair`) oder den Link `meshup://bridge?k=<B>&s=<Geheimnis>&a=<Adressen>&n=<Name>&v=1`
öffnen bzw. einfügen. Die App legt B als gespeicherten, bestätigten Kontakt an (ohne Chat in der
Liste), schickt Vorstellung und Geräteliste und dann `NetPair(Geheimnis)`. Das Gateway bindet beim
ersten gültigen Geheimnis das Konto als Besitzer und antwortet mit `NetResult("net-pair")`,
`NetHello` (mit `owner`) und dem Schnappschuss (Zustände, Chats, Ghosts). Erst dann gilt die Bridge
als gekoppelt.

Nur von Bridges in der Tabelle `bridges` (also selbst gekoppelten) nimmt die App Net*-Payloads an;
alles andere verwirft sie wie eine ältere Version. Ein weiteres eigenes Gerät koppelt mit einem neuen
Link (das Gateway erkennt es an der Geräteliste und schickt den Schnappschuss). Die App nennt
`Hello.FEATURE_NETWORKS` (32); erst dann schickt das Gateway Net*-Payloads statt Text.

„Kopplung aufheben“ schickt `NetUnpair` und entfernt hier Logins, Kontakte und Chats dieser Bridge –
im Netz selbst ändert sich nichts.

## Logins

Je Login zeigt die Seite den Zustand in Worten: verbunden, verbindet, unterbrochen, **Handy seit X
Tagen offline** (die Bridge meldet `wa-phone-offline` nach 12 Tagen; die App schätzt den Zeitpunkt),
abgemeldet, gesperrt, veraltet. „Neu verbinden“ und „Abmelden“ (`NetLogout`) gibt es je Login, dazu
Versionen der Bridge und ihrer Netzbibliotheken; ist deren Release älter als 45 Tage oder meldet ein
Login `client-outdated`, warnt die Seite „veraltet“.

Der **Login-Renderer** ist netzneutral und zeigt, was die Bridge als Schritt schickt (`NetLoginStep`):

| Schritt | Anzeige |
|---|---|
| `user_input` | Formular mit den Feldern der Bridge (Telefonnummer mit Telefon-Tastatur, Prüfung nach Muster; Felder mit `options` als Auswahl, etwa der Weg der Zwei-Faktor-Anmeldung bei Discord) |
| `display_and_wait` | QR-Code (zxing, erneuert sich mit jedem Schritt) bzw. Kopplungscode groß mit „… öffnen“ und „Code kopieren“ |
| `cookies`, `webauthn` | Erklärung (Web-Anmeldung bzw. Passkey kann eine fremde App nicht) |
| `complete` | „verbunden“, die Chats folgen |
| `error`, `cancelled` | Text der Bridge, erneut versuchen; nach einem abgelehnten Kopplungscode der QR-Weg |

Bei WhatsApp ist der **Kopplungscode** Standard (WhatsApp läuft meist auf demselben Handy) – mit dem
Weg in WhatsApp: Einstellungen → Verknüpfte Geräte → Gerät hinzufügen → „Stattdessen mit
Telefonnummer verknüpfen“. Sehr neue Nummern bekommen keinen Kopplungscode; dann den QR-Code auf
einem Tablet oder am Computer zeigen. Verlassen der Seite bricht den Vorgang ab
(`NetLoginCancel`), ein bestehender Login bleibt unberührt.

## Netz-Chats

- **Chatliste:** gemischt mit den MeshUp-Chats, mit Plakette; Filter-Chip je Netz mit Chats (neutrales Netz-Symbol, keine
  fremden Logos) – frei sortierbar zwischen „Ungelesen“, „Favoriten“, „Gruppen“ und den eigenen Listen und ausblendbar (nur
  der Chip, die Chats bleiben unter „Alle“), auf allen eigenen Handys gleich und am Computer ab Stufe 55
  ([Mehrgeräte](mehrgeraete.md#eigene-listen-der-chatliste)). Status-Sammelchat und
  Communities stehen nicht in der Liste (die Status stehen im Tab „Aktuelles“, siehe [Status](#status)). WhatsApp-Communities
  verwalten (anlegen, Gruppen hinzufügen und lösen, „nur Admins senden“, Gruppeninfo, Admins): Bridge-Link 1.23
  `community.v1`, Vertrag in [communities.md](communities.md).
- **Senden:** Text, Antworten, Reaktionen, Bearbeiten und Löschen gehen als `NetSend` an die Bridge
  (`inner` = der gewohnte Payload). Zeitfenster für Bearbeiten und Löschen kommen aus den Fähigkeiten
  des Chats (`NetChat.caps`, bei WhatsApp 15 Minuten bzw. 48 Stunden; fehlen sie im Raumzustand, fragt die
  Bridge den Netz-Client); ohne Angabe gilt, was MeshUp selbst kann. Der Text unter einem Bild, Video oder einer Datei lässt sich ebenso ändern
  (Bridge-Link 1.32, `caps.captionEdit`; der Edit trägt dann `caption`), höchstens 48 Stunden lang: Die Bridge muss das Medium
  noch vorhalten, sonst lehnt sie mit `too_old` ab. Fotos, Videos, Dateien und
  Sprachnachrichten siehe [Medien](#medien); Standort, Kontakte, Termine und Umfragen siehe
  [Standort, Karten, Umfragen](#standort-karten-umfragen).
- **Haken:** ✓ = `NetAck` der Bridge, ✓✓ = `deliveredTo` (beim Gegenüber angekommen), blau =
  `NetReceipt` (gelesen; wie bei MeshUp nur mit eigenen Lesebestätigungen). Die Nachricht trägt
  danach die Ereignis-ID der Bridge, die ursprüngliche Kennung bleibt in `netTxn`. Lehnt die Bridge
  ab, steht der Grund am Ausrufezeichen („nicht im Netz angemeldet“ …).
- **Nachrichteninfo** (App und Computer) zeigt nur, was das Netz meldet, mit Plakette „über WhatsApp“: im Einzelchat
  „Gelesen“, „Zugestellt“ und „Gesendet“ mit Zeit, in Gruppen „Gelesen von“ je Mitglied mit Profilbild. Gespeichert wird
  wie bei MeshUp-Nachrichten in `receipts` (Empfänger = `x:`-ID des Ghosts): `NetReceipt` mit der Zeit des Netzes, je Leser
  „bis zu dieser Nachricht“ – rückwärts höchstens bis zu seiner letzten Bestätigung bzw. Nachricht und eine Woche (der
  Verlauf kennt keine Bestätigungen); Zustellungen aus `deliveredTo` mit der Zeit, zu der das Gateway sie bekam (`NetAck.at`).
  Was WhatsApp über bridgev2 nicht liefert, steht als Hinweis da statt erfunden: Zustellungen in Gruppen und „Abgespielt“
  bei Sprachnachrichten (mautrix-whatsapp übergeht beides). Blaue Häkchen ohne gespeicherte Zeit (ältere Nachrichten)
  heißen „Zeitpunkt nicht bekannt“.
- **Lesen** in der App schickt `NetRead`; das Gateway spiegelt es als `NetReceipt` an die anderen
  eigenen Geräte. **Tippen** geht in beide Richtungen als Frame `NET_SIGNAL` (0x32).
- **Echo:** Was man auf einem anderen eigenen Gerät oder auf dem Handy im Netz schreibt, kommt als
  `NetEvent(fromMe)` und erscheint als ausgehend.
- **Benachrichtigungen** im eigenen Kanal „Netze (über Bridge)“, angelegt erst mit der ersten Bridge;
  stumme Chats wecken nicht. Mit dem Profilbild des Kontakts bzw. der Gruppe.
- **Stumm, Anheften, Archiv** gehen als `NetCommand` (`mute`, `pin`, `archive`) ins Netz und kommen mit `NetChat`
  auf alle eigenen Geräte; scheitert es, gilt wieder der alte Stand und der Chat sagt warum. Das Archiv im Netz
  (`netArchived`, „In WhatsApp archiviert“ in der Netz-Info) ist unabhängig vom Archiv der MeshUp-Chatliste (seit DB 47,
  `conversations.archived`, nur in MeshUp und auf den eigenen Geräten): Ein nur im Netz archivierter Chat bleibt in der
  Liste, ein in MeshUp archivierter bleibt im Netz, wie er ist.
- **Favoriten** sind eine MeshUp-Einstellung wie bei jedem Chat (Filter „Favoriten“) und gleichen sich mit den
  eigenen anderen Geräten ab (`OwnChat`); WhatsApps eigene Favoritenliste (App-State „favorites“) übernimmt die
  Bridge nicht – mautrix und whatsmeow werten sie nicht aus. Kontakte ohne Chat lassen sich nicht favorisieren
  (MeshUp kennt Favoriten nur je Chat).
- **Profilbilder** von Kontakten und Gruppen holt die App mit `NetCommand avatar` beim Gateway (Gruppen und
  Einzelchats gleich, andere Kontakte, sobald sie gezeigt werden – Mitglieder einer Gruppe, sobald ihre Zeile in der
  Gruppeninfo zu sehen ist bzw. sie im geladenen Verlauf oder mit einer neuen Nachricht als Absender auftauchen, Letzteres
  nur, wenn die Benachrichtigung das Bild zeigen kann, also nicht in stummen Chats; das Bild steht dann neben ihren
  Nachrichten und in der Gruppeninfo, am Computer ebenso). Kommt ein Bild nicht (etwa eine nicht mehr lieferbare URI),
  versucht die App es erst nach einer Pause wieder – zehn Minuten, nach jedem weiteren Fehlschlag doppelt so lange, höchstens
  sechs Stunden; ein neues Bild beginnt von vorn. Ein neues Bild im Netz kommt als neue URI in
  `NetChat`/`NetGhost` und wird nachgezogen – auch bei Kontakten ohne Chat, die schon ein Bild hatten (sonst bliebe die
  alte Datei stehen). Es ist schon das große Bild: mautrix-whatsapp holt Profil- und Gruppenbilder immer in voller Größe
  (bis 640 × 640), nie die Vorschau. Antippen des Bildes in der Netz-Info öffnet es im Vollbild (derselbe Betrachter
  wie bei MeshUp-Kontakten), am Computer ebenso per Klick in der Kontakt-, Gruppen- und Netz-Info. Macht ein Kontakt
  sein Bild erst später sichtbar, meldet WhatsApp das nicht; die Bridge prüft das Bild deshalb beim Öffnen von Chat bzw.
  Info (höchstens alle 5 Minuten je Kontakt).
- **Online-Status** (Bridge-Link 1.4, `presence.v1`): Im Kopf eines Einzelchats und in der Netz-Info steht „online“
  bzw. „zuletzt online heute um 14:03“ wie bei MeshUp-Kontakten (dieselben Texte und Regeln der Gegenseitigkeit,
  „schreibt …“ geht vor), sonst „über WhatsApp“. Solange die App im Vordergrund einen Netz-Chat oder seine Info zeigt
  bzw. der Computer mit dem Chat fokussiert ist, meldet das Gerät das alle 30 s (Frame `NET_WATCH`, 0x34); das Gateway
  fasst alle Geräte zusammen und schickt `net.cmd presence` an die Bridge. Dann ist man in WhatsApp „online“ (wie
  WhatsApp Web; **solange zeigt das Handy keine WhatsApp-Benachrichtigungen**), und die Bridge abonniert den
  Online-Status des Gegenübers. Nach dem Verlassen bleibt man noch 45 s online, dann „offline“. Der Status kommt als
  Frame `NET_PRESENCE` (0x33) nur an verbundene Geräte – er weckt nie und wird nicht aufgehoben. WhatsApp schickt ihn
  nur, wenn der Kontakt „zuletzt online/online“ freigibt und man es selbst auch tut. Schalter unter Verbundene Netze:
  „Online-Status austauschen“ (Standard an, je Gerät); wer in MeshUp „zuletzt online“ niemandem und „online“ nur
  denselben zeigt, tauscht ihn auch mit WhatsApp nicht aus. Nach dem Verlassen eines Chats ist der Stand unbekannt (ohne
  Abo käme kein „offline“ mehr), und Meldungen für Chats, in die niemand schaut, nimmt die App nicht an – außer in
  Netzen, die den Stand aller Kontakte laufend melden (NetHello-Caps `presenceAll`, etwa Steam): Dort bleibt er stehen.
  Reißt die Verbindung zur Bridge ab, verwirft die App ihren Stand; nach dem Verbinden schickt das Gateway den frischen
  (die Bridge wiederholt ihn alle 5 Minuten und gleich, wenn sich ein Gateway verbindet). Bis eine Meldung da ist, steht
  in Netzen mit Online-Status „über …“ – kein gemerktes „zuletzt online“, das veraltet sein könnte; „zuletzt online“
  merkt sich die App nur, wie das Netz es nennt (nie aus „online“ abgeleitet). Steam zeigt dazu „spielt …“,
  „abwesend“ bzw. „beschäftigt“; „abwesend“ (ohne laufendes Spiel) bekommt in der Chatliste keinen Online-Punkt. Den
  Info-Text eines Steam-Freunds (dort der laufende Stand des Spiels, einen Profiltext gibt Steam nicht) zeigen Netz-Info
  und Computer nur, solange er online ist, und nicht, wenn er nur das Spiel aus der Zeile darüber wiederholt
  (`NetPresenceRules.about`); eine offene Netz-Info am Computer folgt dem Online-Status, ohne sie neu zu öffnen.
- **Linkvorschau** (Bridge-Link 1.7, `preview.v1`): Wie bei WhatsApp erzeugt der Absender die Vorschau. Eigene
  Nachrichten nehmen die Vorschau aus dem Eingabefeld mit; ist sie noch nicht fertig (schnell gesendet, vom Computer,
  aus der Benachrichtigung), lädt die App sie vor dem Senden – die Nachricht steht so lange mit Uhr da, höchstens
  10 s, dann geht sie notfalls ohne (nachreichen wie in MeshUp-Chats kann WhatsApp nicht). Die Bridge gibt sie als
  `com.beeper.linkpreviews` an mautrix-whatsapp, das Titel, Beschreibung und Vorschaubild in die WhatsApp-Nachricht legt.
  Vorschauen aus WhatsApp kommen mit Bild (große Vorschaubilder verkleinert die App), aus dem Verlauf ohne Bild.
- **Alben** (Bridge-Link 1.8, `album.v1`): Mehrere Fotos und Videos, als Album gesendet, kommen bei WhatsApp als Album an.
  Die App gibt dafür jedem Teil die Zahl der Teile und der Videos mit (`AlbumInfo.count`/`videos`; ältere Versionen
  überlesen sie) – WhatsApp kündigt ein Album mit diesen Zahlen an, bevor das erste Bild kommt. Alben aus WhatsApp (vom
  eigenen Handy oder von Kontakten) erscheinen als Raster, in App und am Computer; Teile, die später kommen, reihen sich
  an ihrer Position ein. Ohne `album.v1` bei der Bridge (oder aus älteren App-Versionen ohne Zahlen) gehen die Teile
  einzeln wie bisher.
- **Erwähnungen** (Bridge-Link 1.13, `mentions.v1`): `Payload.Message.mentions` bzw. `Payload.Edit.mentions` der App ⇄
  `NetContent.mentionSpans` (`{id, start, length}` in UTF-16-Einheiten des Texts samt „@“) – id = Ghost-ID aus
  `NetChat.members`, die Besitzer-ID der Bridge (in der App: man selbst) bzw. „*“ für „@alle“; dazu `NetContent.mentions`
  mit den IDs ohne „*“. Die App speichert die IDs wie in MeshUp-Gruppen (x:-ID bzw. das eigene Konto) und rechnet beim
  Senden zurück. Das Gateway gibt beides nur an eine Bridge mit `mentions.v1` weiter – sonst geht nur der Text mit dem
  „@Name“; eingehend rücken Erwähnungen in Bildunterschriften hinter die Medienbeschreibung, Bearbeitungen und das Echo
  an die eigenen Geräte tragen sie ebenso. Ausgehend gilt dasselbe für Bildunterschriften: Foto, Video, Datei bzw. Teil
  eines Albums aus dem Sendedialog tragen `mentions` wie eine Textnachricht, das Gateway setzt sie nach dem Hochladen als
  `mentionSpans` an den NetContent mit `media` und `text`. Bei WhatsApp setzt die Bridge den Namen samt „@“ in den Text
  (ein Ghost ohne Namen erscheint als „@Nummer“, mehrfache Leerzeichen können zu einem werden), bei Matrix wird `@room` zu
  „@alle“. Ausnahme: sehr große Dateien, die die Bridge an WhatsApp am Connector vorbei hochlädt (ab 16 MiB), tragen die
  Bildunterschrift nur als Text – die Erwähnung wird dort keine echte.
- **Mitglieder verwalten** (Bridge-Link 1.14, `member.v1`): `NetCommand member` mit `args {chatId, member, action,
  reason?}` (`member` = Ghost-ID aus `NetChat.members`, `action` = `kick`, `ban`, `unban`, `invite`); die Bridge antwortet
  erst, wenn das Netz fertig ist (bis 25 s), mit `{chatId}`, der neue Stand kommt als `NetChat`. Angeboten wird, was die
  Bridge kann (`member.v1` im NetHello), was der Chat erlaubt (`caps.member_actions`, Stufe ≥ 1, auch als Kommazahl;
  `unban` gilt mit `ban`, wenn es fehlt) und – soweit bekannt – meine Rolle zulässt: Entfernen, Bannen, Entbannen und
  Einladung zurückziehen (`kick` an einem Eingeladenen) nur als Admin (`role` admin bzw. owner; ohne Rolle trotzdem),
  Hinzufügen bzw. Einladen immer, wenn `invite` erlaubt ist. Fehler zeigt die App mit der Meldung der Bridge
  (`not_allowed`, `unsupported`, `not_found`); das Gateway reicht sie ohne „code: “ davor durch. Gebannte
  (`membership: ban`) landen in `group_bans`, Eingeladene (`invite`) nur im Speicher – beide zählen nicht als
  Mitglieder. `NetChat.memberCount` ist die Zahl aller Mitglieder (`conversations.netMemberCount`, DB 31), wenn die
  Liste gekürzt ist (höchstens 1000, Admins und Aktive zuerst). Fällt eine Matrix-Gruppe auf zwei Personen, wird sie
  zum Einzelchat (`kind: dm`) – das Gruppenbild geht dann. Code: `networks/NetMembers.kt`, `ui/networks/NetMembersUi.kt`.
- **Blockieren** (Bridge-Link 1.21, `block.v1`): In Netz-Einzelchats (WhatsApp, Signal, Telegram, LinkedIn – wo das Netz
  `networks[].caps.block` meldet) bieten Menü ⋮ und Netz-Info „Blockieren“ bzw. „Freigeben“ an – wie bei MeshUp-Kontakten
  mit Rückfrage, in Netzen mit `caps.blockSpam` (nicht WhatsApp) dazu „Auch melden“. `NetCommand block` mit `args {chatId,
  block, reportSpam?}` → `{chatId, blocked}` (bis 60 s); der Stand steht danach in `conversations.netBlocked` (DB 46) und
  kommt mit jedem `NetChat.blocked` neu – auch, wenn im Netz selbst (etwa am WhatsApp-Handy) blockiert wurde. Blockiert
  steht statt der Eingabe „Du hast … blockiert. Tippe zum Freigeben.“; meldet der Chat `no_unblock`, gibt es kein Freigeben
  (der Hinweis sagt, dass es nur im Netz geht). Fehler zeigt die App mit der Meldung der Bridge (`unsupported` – etwa
  Melden bei WhatsApp, dann ist nicht blockiert worden –, `not_found`, `not_allowed`). Code: `networks/NetBlock.kt`,
  `ui/networks/NetBlockUi.kt`.
- **Nutzersuche** (Bridge-Link 1.21, `search.v1`): In Netzen, deren Suche mehr findet als die Kontaktliste
  (`networks[].caps.search` – Telegram, LinkedIn, Discord; WhatsApp nicht), stehen in „Neuer Chat“ nach mindestens 2
  Zeichen (entprellt 400 ms) unter den Kontakten des Netzes die Treffer der Bridge als „Weitere Treffer in …“ – ohne die,
  die schon darüber stehen. `NetCommand search_users` mit `args {network, query}` → `{results[]}` (höchstens 50, Einträge
  wie bei `contacts`, `chatId` nur bei schon bestehendem Einzelchat). Antippen öffnet den bestehenden Chat bzw. beginnt ihn
  über `create_dm` mit der Ghost-ID. Netze ohne Kontaktliste (Discord, LinkedIn) stehen mit Suche jetzt auch in „Neuer
  Chat“. Code: `networks/NetSearch.kt`, `ui/networks/NetNewChat.kt`.
- **Anrufe** (Bridge-Link 1.9, `call.v1`, Stufe 2 „sichtbar“): Statt des englischen Hinweises („Incoming call. Use the
  WhatsApp app to answer.“) kommen Anrufe wie eigene: in der **Anrufliste** mit Plakette „über WhatsApp“ (Videoanrufe mit
  Kamerasymbol) und im **Chat** als Anrufeintrag in der App-Sprache – „Eingehender Sprachanruf“ (klingelt am Handy),
  „Sprachanruf · am Handy angenommen“ (mit Dauer, sobald das Gespräch endet), „Verpasster Videoanruf“, „Sprachanruf · am
  Handy abgelehnt“, eigene Anrufe vom Handy mit Dauer bzw. „Keine Antwort“. Ein Anruf ist ein Eintrag, der seinen Zustand
  wechselt (`NetEvent.call`, `networks.NetCalls`; Anrufliste: `CallEntity.groupId` = der Netz-Chat, auch im Einzelchat).
  Verpasste Anrufe benachrichtigen wie verpasste MeshUp-Anrufe (mit „über WhatsApp“; nicht in stummen Chats, nicht für
  Anrufe, die schon länger als 15 min zurückliegen) – mit „Nachricht“ und, wenn der Chat anrufbar ist, „Anrufen“.
  Ältere App-Versionen zeigen je Anruf einen Hinweis (am ersten Ereignis, vom Gateway), ein Gateway ohne `call.v1`
  bekommt den Hinweis der Bridge wie bisher.
- **Anrufe führen** (Bridge-Link 1.15 `call.v2`, Stufe 3; Video Stufe 4): Die Bridge ist für MeshUp eine Anruf-Gegenstelle
  (Ablauf und Rahmen in [call-link.md](call-link.md)). Eingehende WhatsApp-Anrufe **klingeln in MeshUp** wie eigene
  (Vollbild auf dem Sperrbildschirm, „WhatsApp-Anruf“ bzw. „WhatsApp-Videoanruf“) und lassen sich annehmen oder ablehnen;
  ausgehend „Über WhatsApp anrufen“ im Chat, in der Anrufliste und als Rückruf. Anrufbar ist ein Einzelchat, wenn die
  Bridge `call.v2` nennt und der Chat in seinen Fähigkeiten `call` mit audio trägt (`NetCalls.callable`); Video, wo er
  `caps.call.video` nennt – nimmt das Gegenüber nur mit Ton an, geht es als Sprachanruf weiter. **Wechsel zu Video** im
  laufenden Sprachanruf wie bei WhatsApp, in beide Richtungen: Die Bridge sagt in OFFER bzw. ACCEPT `upgrade`, wenn der
  WhatsApp-Anruf Video kann; dann bietet MeshUp „Video“ an (nur, wo der Chat `caps.call.video` nennt), fragt per
  `VIDEO_REQUEST` und zeigt eine Anfrage aus WhatsApp mit „Wechseln“ / „Ablehnen“ (`VIDEO_ACCEPT` bzw. `VIDEO_DECLINE`,
  [call-link.md](call-link.md#4-callsignal-frame-0x40)); das Bild läuft danach wie bei Videoanrufen. Der Verlauf kommt weiter
  von der Bridge, mit „· in MeshUp angenommen / abgelehnt / geführt“ (`NetCall.here`). Auch am Computer und im Browser
  (Stufe 25). Gruppenanrufe in WhatsApp-Gruppen gehen nicht.

## Medien

- **Empfangen:** Bilder, Sticker und Sprachnachrichten bis 600 KiB stehen gleich in der Nachricht (mit Maßen,
  Dauer und Wellenform). Größere Bilder, Videos, GIFs (als mp4), Video-Notizen, Dateien und lange
  Sprachnachrichten kommen als Datei-Angebot des Gateways mit Vorschaubild – **ohne Block-Prüfsummen**, weil die
  Bridge das Medium erst holt, wenn ein Gerät es annimmt; `FileTransfers` prüft dann jeden Block über den AEAD-Tag
  (`registerIncoming(verifyByKey)`) und rechnet die Prüfsummen nach, sobald die Datei da ist (weiterleitbar).
  Bilder ohne Vorschaubild (etwa aus dem Verlauf, wenn die Bridge keins hatte) bekommen eine, sobald sie geladen
  sind. Sticker – auch animierte und Lottie – kommen als Sticker, siehe [Sticker](#sticker).
- **HD-Fassung und neues Medium per Bearbeitung** (Bridge-Link 1.22, `editmedia.v1`): WhatsApp schickt ein HD-Foto bzw.
  -Video zweimal – erst die normale Fassung, Sekunden später die HD-Fassung, die die Bridge als Bearbeitung weitergibt; danach
  gilt nur noch deren Medien-URI (ein Angebot auf die alte scheiterte mit „Version mismatch, media was likely replaced“).
  Das Gateway bereitet das neue Medium wie an einer Nachricht vor und schickt `Payload.Edit` mit `image` bzw. `file` und
  `hideEdited`; die App tauscht das Medium aus (`networks/NetMediaEdit.kt`, `Networks.replaceMedia`) und zeigt kein
  „Bearbeitet“. Kommt die HD-Fassung als Angebot, bleibt das normale Foto die Vorschau, bis sie geladen ist. Ebenso wird
  ein Platzhalter zur später entschlüsselten Nachricht, und Telegram kann das Medium einer Nachricht tauschen (sichtbar
  bearbeitet). Eine geänderte Bildunterschrift trägt kein Medium (dieselbe URI).
- **Inline-Abruf gleich nach dem Eintreffen:** Die Bridge schickt ein Ereignis, bevor bridgev2 die Nachricht speichert – ein
  sofortiger Abruf scheitert dann mit `no_such_event` („message not found“). Das Gateway versucht es nach 0,4 und 1,2 s erneut,
  bevor es ein Datei-Angebot macht.
- **Vorschau großer Fotos:** Ein Foto, das als Angebot kam, zeigt bis zum Laden das Vorschaubild des Netzes (bei WhatsApp gut
  100 Pixel, verschwommen); ist es geladen, ersetzt eine Vorschau aus der Datei es (`Networks.onFileComplete`).
- **Sofort oder auf Abruf:** Einstellung „Medien sofort laden“ unter Verbundene Netze, Standard wie in
  MeshUp-Chats (bis 50 MB von selbst). Aus: erst auf Antippen – bis dahin holt auch die Bridge nichts von WhatsApp.
  Der Verlauf lädt nie von selbst.
- **Nicht mehr auf dem Server:** Meldet das Gateway `NetResult("file:<id>")` mit `media_expired`, steht unter der
  Blase „Nicht mehr auf dem Server des Netzes“ mit „Beim Handy nachfordern“ (`NetCommand media_request`).
  WhatsApp-Handys antworten darauf oft erst, wenn WhatsApp dort offen ist. Antwortet das Handy nicht binnen 30 s,
  sagt das Gateway `state: "waiting"` und wartet bis zu 24 h weiter. Sobald das Medium da ist, lädt es von selbst.
  **Seit Herbst 2026 bei WhatsApp zwecklos:** Das Handy lädt alte Medien zwar neu hoch, verschlüsselt sie aber mit
  einem neuen Schlüssel, den kein verknüpftes Gerät erfährt (am 2026-12-16 nachgeprüft; whatsapp-rust #2133). Das
  Gateway meldet deshalb `media_phone_only` („Nicht geladen: nur noch in WhatsApp auf dem Handy …“, ohne Knopf).
  Wünscht der Computer das Medium (dort gibt es den Knopf nicht), fordert die App es gleich selbst nach.
- **Alte Medien:** Kommt auf die Frage nach einem gewünschten Medium nichts – kein Block, kein Hinweis –, kennt das
  Gateway das Angebot nicht mehr (bis Dezember 2026 vergaß es Angebote nach 30 Tagen ohne Abruf). Die App lässt es dann
  wiederherstellen (`NetCommand media_restore` mit Datei-ID, Schlüssel und Nachricht; nur mit `medialocate.v1`, bisher
  WhatsApp) und lädt weiter. Gibt es die Nachricht bei der Bridge nicht mehr, steht „Im Netz nicht mehr vorhanden“ da.
- **Senden:** wie in MeshUp-Chats vorbereitet (Qualität aus dem Sendedialog, Videos umkodiert, lange
  Sprachnachrichten als Datei) und als `NetSend` mit dem gewohnten `Message`-Payload; Datei-Angebote holt sich das
  Gateway mit dem Datei-Protokoll von diesem Gerät. „Einmal ansehen“ siehe nächster Punkt.
- **Einmal ansehen senden** (Bridge-Link 1.24, `viewoncesend.v1`, Vertrag: [viewonce-send.md](viewonce-send.md)): WhatsApp
  direkt (Foto, Video, Sprachnachricht), Signal (Foto, Video) und Telegram (Foto, Video, Sprachnachricht, nur Einzelchats);
  „geöffnet“ vom Kontakt kommt bei WhatsApp und Signal, nicht bei Telegram. Der Schalter mit der
  Eins im Sendedialog (ein einzelnes Foto bzw. Video) und bei der eingerasteten Sprachaufnahme erscheint in Netz-Chats nur,
  wenn die Bridge `viewoncesend.v1` in `NetHello.features` nennt und das Netz `caps.viewOnceSend: true` hat – und nur für
  die Arten aus `caps.viewOnceKinds` (`"image"`, `"video"`, `"voice"`; fehlt = Fotos und Videos); nicht, wenn der Chat
  `caps.viewOnceSend: false` meldet (Telegram-Gruppen, Kanäle, eigener Chat); nie im Status-Chat, in
  Kanälen und Communitys (`networks/NetViewOnce.sendKinds`). Gesendet wird wie an einen MeshUp-Kontakt: `NetSend.inner` ist
  ein `Payload.Message` mit `id` = `txn`, ohne `groupId`, das Medium nur in `viewOnce` (`ViewOnceMedia`: Foto als JPEG in
  `image` mit `width`/`height`; kurze Sprachnachricht als Ogg/Opus in `audio` mit `audioDurationMs`; Video als `file` –
  `FileOffer` mit `video/mp4`, ohne Vorschaubild, die Blöcke holt das Gateway wie sonst per Datei-Protokoll; lange
  Sprachnachricht als `file` mit `audio/ogg` und `audioDurationMs` in `ViewOnceMedia`; `limitCount`/`limitMs` 0). Anders als
  an MeshUp-Kontakte **ohne `text`** (kein Hinweis für ältere Versionen, keine Bildunterschrift) und ohne `mentions`,
  `image`/`audio`/`file`/`album`/`link` oben leer; `replyTo`, `thread`/`replyFallback` und `expiresInMs` bleiben
  (`NetViewOnce.forNet`). Das Gateway macht daraus `net.send` mit `viewOnce: true`. Kann das Netz bzw. der Chat es nicht
  (App-seitig vorab geprüft in `Networks.sendMessage`, oder `net.ack` mit `unsupported`), steht die Nachricht als
  fehlgeschlagen da – Grund „WhatsApp nimmt „Einmal ansehen“ in diesem Chat nicht an“ (Antippen → „Erneut senden“ bzw.
  löschen). Das Echo der Bridge (`fromMe` mit `txn`) trifft die eigene Sendung (`Networks.ownEcho`): Sie bekommt die
  Ereignis-ID, es entsteht keine zweite; sie bleibt eine gesendete Einmal-Ansicht, die man selbst nicht öffnen kann. Andere
  eigene Geräte bekommen das Echo als eigene Einmal-Ansicht (nicht von selbst geladen). `net.receipt` mit `opened` eines
  Kontakts → im Einzelchat „Geöffnet“ und das eigene Medium ist weg (wie bei MeshUp-Kontakten; in Gruppen nach 14 Tagen).
- **Einmal ansehen nur am Handy** (Bridge-Link 1.28, `viewonceunavailable.v1`; Spalte `messages.netViewOnceElsewhere` seit
  DB 54): WhatsApp schickt Einmal-Ansichten nicht an verknüpfte Geräte; statt des englischen Hinweises von mautrix-whatsapp
  („You received a view once message …“) kommt ein `NetNotice` mit `kind: view_once_unavailable`. Die App zeigt dann eine
  Zeile vom Absender im Stil der Einmal-Ansicht (gestricheltes Eins-Symbol, `ui/chat/ViewOnceUi.kt`
  `ViewOnceElsewhereContent`): „Einmalansicht – Nur am Handy in WhatsApp zu öffnen“ bzw. bei eigenen, am Handy verschickten
  (`fromMe`) „Von einem anderen Gerät gesendet“; sie zählt wie eine Nachricht (ungelesen, Benachrichtigung). Ältere Apps
  zeigen den englischen Hinweis als Systemzeile wie bisher.
- **Einmal ansehen empfangen** (Bridge-Link 1.21, `viewonce.v1` – Signal und Telegram, WhatsApp schon vorher mit
  `NetContent.viewOnce`): Das Gateway legt das vorbereitete Medium wie bei MeshUp-Kontakten in `Message.viewOnce`
  (`ViewOnceMedia`, ohne Vorschaubild und Bildunterschrift; im Text nur der Hinweis für ältere Apps, die das Medium so nie zu
  sehen bekommen). Die App zeigt die gewohnte Einmal-Ansicht (`networks/NetViewOnce.kt`, `ui/chat/ViewOnceUi.kt`); ein großes
  Foto kommt als Datei-Angebot mit `image/…`, bleibt ein Foto und wird nur zum Ansehen entschlüsselt. `viewLimit {count?,
  timeMs?}` des Netzes geht als `ViewOnceMedia.limitCount`/`limitMs` mit – nur zur Anzeige („10 s sichtbar“) und nur im
  Speicher (keine Spalte). Öffnen: `NetRead` mit `opened` (genau diese Nachricht, wie `played`; ohne Lesebestätigungen nur
  `mirrorOnly`), das Gateway schickt `net.read` mit `opened` nur an eine Bridge mit `viewonce.v1` und spiegelt es an die
  anderen eigenen Geräte – dort ist das Medium dann auch weg. Am Handy im Netz geöffnet bzw. im Netz abgelaufen: statt einer
  Löschung nur `net.receipt` mit `opened` vom Besitzer (Telegram mit Zeitgrenze erst nach Ablauf – auch wenn MeshUp schon
  geöffnet hat; darauf verlässt sich die App beim eigenen Öffnen nicht) → `NetReceipt.opened` → hier geöffnet, das Medium
  weg. WhatsApp bekommt `opened` als „abgespielt“-Quittung. Öffnet ein Kontakt eine eigene, steht im Einzelchat „Geöffnet“.
  Weckt nie; ältere Apps im Kompatibilitätsmodus sehen es nicht als „gelesen“.

## Sticker

Bridge-Link 1.1 (`NetContent.sticker`, `media.kind: sticker`), seit 1.16 mit Feature `sticker.v1`: Angaben in
`stickerMeta` (`emoji` – ein Emoji, `label` – Beschreibung für Screenreader bzw. Ersatztext, `packId`, `packName`,
`publisher`, `animated`, `lottie`), Lottie als entpacktes JSON und in den Fähigkeiten der Netze `caps.stickerSend` (WhatsApp,
Matrix, Signal, Telegram). Beides schickt die Bridge nur, wenn das Gateway `sticker.v1` nennt. In der App ist ein Sticker
eine Nachricht mit `Message.sticker` (`StickerInfo`: `id` = SHA-256 des Mediums als Hex, `emoji`, `animated`, `lottie`,
`packId`, `packName`, `publisher`, `label`); das Medium reist wie ein Foto in `image` bzw. als Datei-Angebot in `file`.
Ältere Apps überlesen `sticker` und zeigen ein Foto bzw. eine Datei.

- **Empfangen:** WebP-Sticker (statisch und animiert), bei Discord auch PNG/APNG und GIF, bis 600 KiB legt das Gateway
  wie Bilder in die Nachricht, dazu `sticker` mit `id` (SHA-256 der Bytes), Emoji, Beschreibung und Paket aus
  `stickerMeta` und `animated` (aus `stickerMeta`, sonst am Bild erkannt: WebP mit VP8X-Animations-Bit, APNG mit `acTL`,
  GIF mit Schleifen-Angabe). Die Maße (`w`/`h`) reicht es durch, wie sie kommen – oft eine Anzeigegröße des Netzes
  (WhatsApp 190, Telegram bis 256), keine Pixel. Ohne Text – auch wenn das Netz das Emoji als Text schickt (es wird dann
  zum Emoji des Stickers). Größer, zu groß für den Umschlag oder im Verlauf: Datei-Angebot (`image/webp`,
  mit Vorschaubild) mit `sticker`; `id` nur, wenn das Gateway die Bytes schon hatte, sonst null (die App rechnet nach).
- **Lottie** (Telegram .tgs, WhatsApp .was – von einer Bridge mit `sticker.v1` als `application/x-lottie+json`, entpackt,
  ohne `size`; ein Standbild in `media.thumb` nur, wenn das Netz eins hat): immer ein Datei-Angebot „sticker.json“
  (`application/x-lottie+json`) mit dem Standbild als Vorschau, falls vorhanden, `sticker.lottie` und `animated`, Text
  „Sticker“ – ältere Apps sähen sonst nur eine Datei; die neue App blendet den Text bei Stickern aus. Weil die Größe fehlt,
  holt das Gateway Lottie gleich ganz (Grenze 2 MiB beim Holen) und bietet es aus seinem Speicher an; größer oder im
  Verlauf ohne Größe: Beschreibung.
- **Rückfälle:** Lottie in alten Formaten (ohne `sticker.v1`: `video/lottie+json`, `application/was`, gzip) und Sticker
  ohne Größe im Verlauf kommen als Beschreibung „😀 Sticker“ bzw. „Sticker“ – so auch im Kompatibilitätsmodus. Sticker als
  Video (WebM) kommen wie andere Medien, ohne `sticker`. Das Gateway liest tolerant: `sticker` auch als Objekt mit
  den Angaben, `emojis` als Liste, Pakete als `pack {id, name, publisher}`, IDs auch als Zahl; fehlt `stickerMeta`, ist es
  ein Sticker ohne Emoji, Beschreibung und Paket.
- **Senden:** Ein Sticker aus MeshUp (`Message.sticker`, WebP in `image` bzw. als Datei-Angebot) geht als `sticker: true`
  mit `media.kind: sticker`, `image/webp`, 512 × 512, ohne Text an die Bridge; Antwort, Weiterleitung und Timer bleiben. Kann
  die Bridge `sticker.v1`, gehen Emoji, Beschreibung (`label`), Paket, Ersteller und `animated` als `stickerMeta` mit. Ob das Netz bzw. der Chat
  Sticker nimmt, entscheidet die Bridge (`caps.stickerSend`, vom Gateway unverändert an die App gereicht); sonst schickt sie
  ein Bild. Lottie-Sticker (weitergeleitet aus einem Netz) lehnt das Gateway ab (`unsupported`); ein Sticker, der kein WebP
  ist, geht als Foto. Die anderen eigenen Geräte bekommen im Echo den Sticker, wie das Gerät ihn schickte (dieselbe Datei,
  dieselbe `id`) – auch wenn das Netz ein Bild bekam.

## Eigene Emoji (Custom Emoji)

Bridge-Link 1.19, Feature `emoji.v1` (Stand 2026-10-24): Steam-Emoticons – später auch Discord- und Matrix-Emoji – zeigt
MeshUp als kleines Bild statt als „:name:“. Der Kurzname steht immer im Text (Rückfall für ältere Versionen, Kopieren,
Zitat, Chatliste, Benachrichtigung und Suche nehmen ihn so); dazu schickt das Gateway je Stelle einen Bereich mit Bild:

- **Protokoll:** `Message.emojis` bzw. `Edit.emojis` = Liste von `CustomEmoji {start, length, name, image?, animated}` –
  Bereich in UTF-16-Einheiten des Texts (wie Erwähnungen), dort steht genau `name`; `image` (PNG, GIF, WebP, APNG, höchstens
  256 KiB) nur am ersten Eintrag eines Namens je Nachricht, spätere nehmen das Bild des ersten früheren mit demselben Namen.
  Eine Bearbeitung ersetzt die Emoji der Nachricht (leer = keine mehr). `Reaction.emojiImage`: Die Reaktion ist ein eigenes
  Emoji – `emoji` ist dann sein Kurzname und bleibt die Kennung (Zählen, Zusammenfassen, Zurücknehmen mit leerem `emoji`).
  Alle Felder sind optional und stehen am Ende der Klassen; ältere Apps überlesen sie.
- **Empfang** (`data/CustomEmojis.kt`, `networks/Networks.kt`): nur aus Netz-Chats, von MeshUp-Kontakten überliest die App die
  Felder. Bereiche außerhalb des Texts, überlappend, leer oder mit anderem Text an der Stelle fallen weg, höchstens 100 je
  Nachricht; ein Bild, das sich nicht dekodieren lässt (Maße höchstens 2048 px), ebenfalls – der Text bleibt. Die App schickt
  selbst nie welche; reagiert man mit demselben Kurznamen, geht er wie jede Reaktion als `emoji` hinaus.
- **Ablage:** jedes Bild einmal, nach Inhalt benannt (`filesDir/emoji/<SHA-256>.<png|gif|webp|jpg>`); an der Nachricht die
  Bereiche als JSON (`messages.emojis`: `start`, `length`, `name`, `file`, `w`, `h`, `animated`), an der Reaktion der Dateiname
  (`reactions.emojiImage`), DB 44 (`MIGRATION_CUSTOM_EMOJI`). Verwaiste Bilder räumt der StorageJanitor auf; der Ordner geht
  in jedes Backup und beim Koppeln mit (klein). Netz-Chats gleichen sich nicht über die eigenen Geräte ab – jedes Gerät
  bekommt die Emoji vom Gateway selbst.
- **Anzeige:** im Text als Bild in Zeilenhöhe (1,25 × Schrift, Seitenverhältnis wie das Bild), auch in formatierten Stellen
  und neben Links und Erwähnungen (mit anders angezeigten Namen rücken die Bereiche mit); besteht die Nachricht nur aus bis
  zu drei Emoji (auch gemischt mit gewöhnlichen), groß wie Emoji-only. GIF und animiertes WebP laufen wie GIFs im Chat (mit
  „GIFs automatisch abspielen“), APNG bleibt ein Standbild. In Reaktionen (Leiste unter der Blase, „Wer hat reagiert“,
  Vollbild) das Bild, TalkBack liest den Kurznamen. Fehlt ein Bild (etwa nach dem Koppeln ohne), steht wieder „:name:“ da.
- **Computer** (Stufe 41): siehe [Computer](#computer).

## Standort, Karten, Umfragen

Bridge-Link 1.3 (Feature `rich.v1`, P7). Was die App aus einem Netz bekommt, sieht aus wie in MeshUp-Chats.

- **Standort:** als Standortblase mit OSM-Karte (`Message.location`), mit Name und Anschrift, wenn das Netz sie
  mitschickt (`LocationInfo.name`, `address`); sie stehen im Text der Nachricht und unter der Karte. Vorher kam ein
  WhatsApp-Standort als Textblase „📍 Standort: …“ an – das Gateway schrieb seine Beschreibung in den Text, und die
  App zeigte bei Text eine Textblase. Senden: „Standort“ im Anhänge-Blatt, nur der aktuelle Standort.
- **Live-Standort:** Ein verknüpftes Gerät (wie die Bridge oder WhatsApp Web) bekommt nur die Startnachricht mit
  Position und Beschriftung; die laufenden Positionen schickt das Handy nur an Handys. Die App zeigt deshalb die
  Startposition als „Live-Standort (in WhatsApp)“ mit dem Hinweis, dass nur WhatsApp auf dem Handy den aktuellen
  Ort zeigt (`LocationInfo.liveInNetwork`, in der Datenbank `liveUntil = -1`, nie „läuft“). Einen eigenen
  Live-Standort nimmt WhatsApp von verknüpften Geräten nicht an: „Live-Standort teilen“ ist in Netz-Chats gesperrt,
  mit Hinweis; das Gateway lehnt ihn auch selbst ab (`unsupported`).
- **Kontakte (vCard):** als Visitenkarte (eine oder mehrere, `Message.vcard`); senden aus dem Anhänge-Blatt wie in
  MeshUp-Chats – bei WhatsApp als Kontakt bzw. Kontaktliste direkt über whatsmeow, weil mautrix-whatsapp vCards nur
  empfangen kann.
- **Termine:** WhatsApp-Events kommen als Terminkarte (`Message.ics`, ein VEVENT mit Name, Beginn, Ende, Ort,
  Beschreibung, abgesagte mit ❌). Senden: als echter WhatsApp-Termin (Name, Beschreibung, Ort, Beginn, Ende), bei
  `link.calendar_send: file` bzw. wenn das scheitert als .ics-Datei mit lesbarer Zeile (Titel, Tag, Uhrzeit, Ort).
- **Umfragen:** als MeshUp-Umfrage mit Stimmen und Live-Ergebnis; abstimmen und eigene Umfragen erstellen gehen über
  die Bridge (höchstens 12 Antworten à 100 Zeichen). Laufzeit und Beenden kennt WhatsApp nicht – in Netz-Chats
  ausgeblendet. Stimmen tragen im Netz die IDs der Antworten (bei WhatsApp der SHA-256 des Textes); das Gateway
  merkt sich die IDs je Umfrage und übersetzt in den Index der Antwort (`Payload.Vote`) und zurück.
- **Umfrageergebnisse über die Bridge** (Bridge-Link 1.21, `pollresults.v1`, Netz-Fähigkeit `pollResults` – Telegram, wo
  Stimmen nicht einzeln kommen): Die App fragt mit `NetCommand poll_results` `{chatId, eventId}` nach – beim Anzeigen einer
  solchen Umfrage im offenen Chat höchstens alle 30 s je Umfrage, beim Öffnen von „Stimmen ansehen“ und ~2 s nach einer
  eigenen Stimme sofort. Die Bridge antwortet `{closed, totalVoters, answers [{id, voters, chosen}]}`, das Gateway ergänzt je
  Antwort `index` (Stelle der Option, über die gemerkten Options-IDs; unbekannt -1 – dann nach der Reihenfolge, wenn die Zahl
  passt). Das Ergebnis hält die App nur im Speicher (`networks/NetPollResults.kt`, kein DB-Schema): Balken und Zahlen daraus,
  „Anonym · N Stimmen“ aus `totalVoters`, eigene Wahl aus `chosen` (eine neuere eigene Stimme aus MeshUp zählt gleich mit),
  „Beendet“ bei `closed`; Wählende ohne Namen und Bilder, die Details zeigen nur die Zahlen. Ohne `pollresults.v1` beim
  Gateway oder ohne die Fähigkeit des Netzes bleibt alles wie bisher (einzelne Stimmen).
- Kontakte und Termine bietet das Anhänge-Blatt nur an, wenn die Bridge `rich.v1` meldet (`NetHello.features`);
  Standort und Umfragen nach den Fähigkeiten des Chats (`location_message`, `poll`). Sticker: siehe [Sticker](#sticker).

## Verlauf

- Was die Bridge nach dem Verbinden aus dem History-Sync schickt (`NetBackfill`), sortiert die App still in die
  Chats (keine Benachrichtigungen, als gelesen). Den Fortschritt zeigt „Verlauf wird übertragen … 12 von 40
  Chats“ unter Verbundene Netze und oben in den Netz-Chats (`NetSync` des Gateways).
- **Ältere Nachrichten auf Abruf:** Oben im Chat angekommen fragt die App die Bridge (`NetCommand backfill`); sie
  kommen als `NetBackfill` (rückwärts), bei WhatsApp ggf. erst, wenn das Handy geantwortet hat. Gibt es nichts
  Älteres, steht „Keine älteren Nachrichten im Netz“ da und die App fragt eine Stunde nicht mehr.

## Neuer Chat, Kontakte, Info

- **Neuer Chat:** Mit gekoppelter Bridge und verbundenem Login schwebt unten in „Kontakt auswählen“ eine Leiste
  (Material 3 Expressive) mit einem Chip je Netz – „MeshUp“, „WhatsApp“, „Matrix“ … (Namen, keine Logos), der gewählte
  gefüllt; bei vielen Netzen scrollt sie seitlich und blendet an den Rändern aus. Antippen oder seitlich Wischen wechselt das
  Netz, so stehen Hunderte Kontakte etwa bei Matrix nicht unter den eigenen. Daneben die Suche (Name, Nummer, Matrix-ID im
  gewählten Netz); beim Scrollen nach unten schrumpft die Leiste auf den Such-Knopf. Je Netz: „Neuer Chat per Telefonnummer“
  bzw. „per Matrix-ID“ (`create_dm`), Favoriten des Netzes und die Kontaktliste der Bridge (`contacts`) im Gruppenstil, ab
  20 Kontakten nach Anfangsbuchstaben gegliedert (Umlaute beim Grundbuchstaben, Ziffern und Emojis unter „#“ am Ende,
  `ui/contacts/ContactLetters.kt`), mit Schnellscroller (Griff rechts, Buchstabenblase beim Ziehen). Unter dem Namen steht
  die Nummer bzw. Matrix-ID; fehlende Profilbilder kommen, sobald die Zeile zu sehen ist. Netze, in denen sich so kein
  Chat beginnen lässt – ohne Kontaktliste (NetHello-Caps `contacts: false` bzw. `contacts` antwortet „unsupported“), ohne
  Telefonnummer und ohne Kennung, etwa Discord und LinkedIn –, bekommen keinen Chip. Beim Anrufen dasselbe mit den
  anrufbaren Netz-Chats. Der Chat steht sofort da, `NetChat` ergänzt ihn. **Am Computer und im Browser** dieselbe Leiste
  unten in „Neuer Chat“ (`contactletters.js`, gleiche Regeln), ohne Änderung am Handy (Stufe 15/17).
- **Senden an … und Weiterleiten** (in der App): oben „Zuletzt kontaktiert“ – bis 8 Chats, in die man selbst zuletzt
  geschrieben bzw. angerufen hat, MeshUp und Netze gemischt (Chats, in denen nur andere schreiben, rücken so nicht nach
  oben) –, darunter „Weitere Chats“ nach letzter Aktivität. Kontakte ohne Chat (MeshUp und Netze) erscheinen nur beim
  Suchen; ein Hinweis unter der Liste sagt das. **Am Computer und im Browser** dasselbe beim Weiterleiten von Nachrichten
  und Status ab Stufe 38 (`forwardTargets` mit `layout: "contacted"`, `renderer/forwardpick.js`); mit älterem Handy die
  Abschnitte von Stufe 15, „Neuer Chat“ am Computer fragt weiter ohne `layout`. Beim Suchen
  stehen Netz-Einzelchats und die Kontaktliste der
  Bridge (für die Auswahl zehn Minuten im Speicher, `NetContactBook`) im Abschnitt „Über WhatsApp“ – mit Profilbild,
  Nummer und Plakette, nichts doppelt; die Suche findet Namen und Nummern („0170 123“ findet „+49 170 1234567“). Ein
  Kontakt ohne Chat bekommt ihn beim Senden über `create_dm` (mehrere gleichzeitig, aus der Auswahl höchstens 15 s statt
  45 s); scheitert das (Nummer nicht im Netz, „WhatsApp-Bridge antwortet nicht“), sagt es ein Hinweis, die übrigen Ziele
  bekommen es trotzdem. Kommt der Hinweis erst, wenn MeshUp nicht mehr zu sehen ist, steht er still im Kanal „Senden im
  Hintergrund“ (ohne Erlaubnis für Benachrichtigungen beim nächsten Öffnen). Favoriten stehen in „Über WhatsApp“ oben:
  Netz-Chats, die in MeshUp Favorit sind, und Kontakte mit `favorite: true` in der Antwort auf `contacts` (optional, etwa
  die Favoriten in WhatsApp – liefert die Bridge es nicht, gelten nur die eigenen). Die Bridge selbst ist dort kein Ziel. Karten an
  eine Bridge ohne `rich.v1` gehen als lesbarer Text, eine geteilte .vcf/.ics als Datei. Netz-Chats stehen auch in der
  Direktfreigabe von Android (Gruppen wie Einzelchats).
- **Netz-Info:** Profilbild, Telefonnummer (lesbar formatiert), Info-Text („About“) samt Datum, Unternehmen und
  „zuletzt online“ – nur, was das Netz liefert. Beim Öffnen fragt die App die Bridge (`ghost_info`; die Bridge fragt
  WhatsApp höchstens alle drei Stunden je Kontakt, prüft dabei aber das Profilbild); die Info kommt als `NetGhost` an
  alle eigenen Geräte. Mit dem Online-Status (siehe oben) steht dort live „online“ bzw. „zuletzt online …“.

## Communitys

WhatsApp-Communities und Matrix-Spaces über die Bridge (Vertrag `community.v1`, Bridge-Link 1.23,
[communities.md](communities.md); App: `networks/NetCommunity.kt` für die Regeln, `NetCommunities.kt` für die Befehle,
Oberfläche in `ui/communities/`). MeshUp-eigene Communitys ohne Bridge (DB 50, Computer ab Stufe 47) stehen im selben
Reiter – die Übersicht hängt nur an `NetCommunity.Block`, nicht am Netz; ihr Vertrag steht in
[communities-meshup.md](communities-meshup.md), die Übersicht für Nutzer unter [Funktionen](funktionen.md#communitys).

- **Anzeige** (auch ohne `community.v1`): Eine Community ist ein `NetChat` mit `kind: space` (Name, `topic` =
  Beschreibung, Bild), ihre Gruppen tragen `parent`. Die Chatliste zeigt die Gruppen und die Ankündigungen normal (wie bei
  WhatsApp), nur den Space nicht. Die Ankündigungsgruppe erkennt die App an `defaultSub`, ältere Bridges an der Kennung
  „…+cag“ ihrer Fähigkeiten.
- **Reiter „Communitys“** unten zwischen „Aktuelles“ und „Anrufe“: je Community eine Gruppe im Stil der Einstellungen –
  Kopf mit Bild (abgerundetes Quadrat), Name und „Community · N Gruppen“, „Ankündigungen“ (Megafon auf getönter Fläche,
  letzte Nachricht, Zeit, Ungelesene), bis zu drei beigetretene Gruppen, „Alle ansehen“. Antippen öffnet den Chat; ohne
  Communitys eine kurze Erklärung.
- **Seite einer Community**: Bild, Name, Beschreibung, „Community · N Gruppen“ und „Gruppen in dieser Community“ –
  beigetretene und (über `community_groups`) die übrigen. Beitreten geht bei WhatsApp über die Bridge nicht (whatsmeow nur
  per Einladungslink, `community_join` antwortet `unsupported`): Solche Gruppen stehen mit „am Handy in WhatsApp
  beitreten“ da; „Beitreten“ erscheint nur, wo das Netz `community_join` in `caps.communityCmds` nennt (früher
  `caps.communityJoin`, siehe [communities.md](communities.md#feature)).
- **Verwalten** – nur mit `community.v1` im NetHello und `caps.community` des Netzes, als Admin (`selfAdmin`): „Neue
  Community“ (FAB bzw. ⋮; Name, bei WhatsApp höchstens 25 Zeichen laut whatsmeow, Beschreibung, bei mehreren Netzen bzw.
  Nummern mit `network`/`login`), „Gruppen hinzufügen“ (neue Gruppe mit mindestens einem Kontakt aus dem Netz:
  `create_group` mit `parent`; vorhandene eigene Gruppe desselben Logins, in der ich Admin bin und die zu keiner Community
  gehört: `community_link`), „Aus der Community entfernen“ (Rückfrage, `community_unlink`), „Community bearbeiten“ (Name,
  Beschreibung, Bild – `group_info`, das Bild mittig quadratisch auf 640 px als JPEG, Base64, höchstens 512 KiB). Die
  Bridge antwortet bis 60 s, die App wartet 70 s.
- **Nur Admins**: In Gruppen mit `announce` (jede Ankündigungsgruppe) steht für Nicht-Admins statt der Eingabe „Nur Admins
  können Nachrichten senden“. Die Netz-Info zeigt die Beschreibung, die Community der Gruppe und für Admins die Schalter
  „Nur Admins dürfen senden“ (nicht an der Ankündigungsgruppe) und „Nur Admins dürfen die Gruppeninfo ändern“
  (`group_settings`); am Mitglied „Zum Admin machen“ bzw. „Als Admin entfernen“ (`member` mit `promote`/`demote`), bei Matrix
  seit Bridge-Link 1.30 auch „Zum Moderator machen“ bzw. „Als Moderator entfernen“ (`moderator`/`unmoderator`, Stufe 50; nur
  wo `communityCmds` die Namen nennt – [communities.md](communities.md#moderatoren-ernennen-bridge-link-130-member-moderatorunmoderator)).
- Fehler: `not_admin` („Das dürfen nur Admins“), `rate_limited` (WhatsApp bremst), `too_large` (Bild), sonst die Meldung
  der Bridge.
- **Mitglieder** (seit Bridge-Link 1.26, `communitymembers.v1`, `caps.communityMembers`; Vertrag in
  [communities.md](communities.md#mitglieder-sehen-und-einladen-communitymembersv1); App: `networks/CommunityMembers.kt`,
  `ui/communities/CommunityMembersUi.kt`): Die Seite einer Community zeigt „N Mitglieder“ (`memberCount` des space) mit den
  ersten fünf – ich, Admins, Moderatoren (Matrix: Stufe 50 bis unter 100, `members[].role` `moderator`, gespeichert in
  `group_members.moderator`, DB 52), dann nach Namen – und „Alle ansehen“ (Liste mit Suche; Eingeladene bei Matrix zuletzt).
  Antippen: „Nachricht an …“ bzw. „Info anzeigen“ wie in der Gruppeninfo. Bei WhatsApp kommen die Mitglieder aller Gruppen der
  Community (die Bridge fragt `GetLinkedGroupsParticipants` ab), bei Matrix die des Space; ohne das Feature kennt die Bridge
  nur einen Teil (meist die Admins) – dann steht ein Hinweis da.
- **Mitglieder einladen** (nur, was das Netz kann; WhatsApp nur Admins, Matrix nach der Stufe im Space): „Kontakte
  hinzufügen“ (Kontakte des Netzes, je Person `member` mit `invite` am space – WhatsApp fügt direkt hinzu, Matrix lädt ein)
  und „Einladungslink“ (`community_invite_link`: QR-Code, kopieren, teilen; „Zurücksetzen“ nur bei WhatsApp; Matrix gibt die
  matrix.to-Adresse des Space und sagt dazu, wenn nur Eingeladene hineinkommen). MeshUp-Communitys: Mitglieder der
  Ankündigungsgruppe, Kontakte einladen (als Anfrage, [communities-meshup.md](communities-meshup.md#einladungen)) und der
  Community-Link ([communities-meshup.md](communities-meshup.md#mitglieder)).
- **Einladungen in Spaces** (seit Bridge-Link 1.27, `spaceinvite.v1`, `caps.spaceInvites`; Vertrag in
  [communities.md](communities.md#einladungen-in-spaces-spaceinvitev1)): Einladungen in Matrix-Spaces nimmt die Bridge nicht
  mehr still an – sie stehen oben im Reiter „Communitys“ als Anfrage („Annehmen“ = `community_invite_accept`, „Ablehnen“ =
  `community_invite_decline`), mit Benachrichtigung im Kanal „Einladungen“. Räume bleiben bei `auto_accept_invites`. WhatsApp
  fügt ohne Zustimmung hinzu (keine Anfrage möglich).
- **Einladungen in Gruppen** (seit Bridge-Link 1.28, `groupinvite.v1`, netzabhängig: WhatsApp; `docs/bridge-link.md` §5.24 der
  Bridge; App: `networks/NetGroupInvites.kt`, `ui/chat/NetInviteUi.kt`, Spalte `messages.netInvite` seit DB 54): Eine Einladung,
  die jemand in einem WhatsApp-Chat schickt (`GroupInviteMessage`), kommt als `Payload.Message.groupInvite` (`GroupInviteInfo`:
  `jid`, `code`, `expiresAt` in ms, `name`, `inviter`, `parent` = Community, `caption`, `thumbnail` – das Gateway holt das Bild
  der Gruppe wie das einer Linkvorschau, auch im Verlauf). Die Blase zeigt eine Karte: Bild bzw. Platzhalter, Name, „Einladung
  zur WhatsApp-Gruppe“ bzw. „… -Community“, Text des Einladenden, „Gültig bis …“ und „Beitreten“. Abgelaufene („Abgelaufen –
  bitte um eine neue Einladung“) und eigene („Deine Einladung“) sind gesperrt. „Beitreten“ = `NetCommand join_invite` mit
  `{chatId, jid, code, expiresAt, inviter}` (chatId = Chat der Einladung, bestimmt den Login); Antwort `{chatId}` → die App
  legt den Chat vorläufig an und öffnet ihn, `{pending: true}` → „Beitrittsanfrage gestellt – ein Admin muss dich freigeben.“
  Fehler mit der Meldung der Bridge (abgelaufen, zurückgezogen, voll, von einem Admin entfernt …). Text der Nachricht (Chatliste,
  Suche, Zitate, Benachrichtigung): „Einladung zur WhatsApp-Gruppe „Name““ und der Text. Ältere Apps zeigen den Hinweis der
  Bridge („… Reply to this message with !wa accept …“).
- **Einladungslinks** (dasselbe Feature, `networks[].caps.inviteLinks`, bei WhatsApp `https://chat.whatsapp.com/`): Unter einer
  eingehenden Textnachricht mit so einem Link steht „Gruppe beitreten“ – `join_invite {chatId, link}`; bei Gruppen mit
  Beitrittsanfragen kommt `pending`.
- **Kommentare in Ankündigungsgruppen** (seit Bridge-Link 1.28, `threadreplies.v1`, siehe [Schreibrechte](#schreibrechte)):
  Mitglieder dürfen Ankündigungen im Thread kommentieren – im Thread steht die Eingabe, in der Haupt-Timeline weiter „Nur
  Admins …“.
- **Aus der Community entfernen und Bilder nicht beigetretener Gruppen** (seit Bridge-Link 1.29, ohne eigenes Feature; Vertrag
  in [communities.md](communities.md#mitglieder-entfernen-bridge-link-129)): „Aus Community entfernen“ am Mitglied nur, wo das
  Netz `remove` in `caps.communityCmds` nennt (Matrix-Spaces: `member` mit `kick` am Space); WhatsApp-Communities nicht.
  `community_groups` trägt je nicht beigetretener Gruppe mit Bild `avatar`
  ([Bilder](communities.md#bilder-nicht-beigetretener-gruppen-bridge-link-129), bei WhatsApp nicht – dort der Platzhalter).
  MeshUp-Communitys lassen sich außerdem löschen ([communities-meshup.md](communities-meshup.md#löschen), DB 55).

## Schreibrechte

Wo das eigene Konto in einem Netz-Chat nicht schreiben darf, steht statt der Eingabeleiste ein Hinweis (Bridge-Link 1.25,
`readonly.v1`, `docs/bridge-link.md` §5.21 der Bridge; App: `networks/NetWriteAccess.kt`, Spalten `netReadOnly`,
`netSendRole`, `netSendLevel`, `netOwnLevel` seit DB 51).

- **Vertrag**: `NetChat.readOnly` – `true`/`false` an Einzelchats und Gruppen, sobald Gateway und Bridge `readonly.v1`
  kennen; `null` = unbekannt (ältere Bridge). Nur bei `readOnly: true` wegen der Stufen: `sendRole` (`admin`, `moderator`)
  und bei Matrix `sendLevel`/`ownLevel`. Die Bridge rechnet streng aus den Stufen des Netzes – eigene Stufe unter der für
  Nachrichten (ein Matrix-Moderator mit 50 schreibt in einem Raum mit Schreibstufe 50), dazu Ankündigungsgruppen ohne
  Admin-Rechte, verlassene bzw. entfernte Chats und bei Discord das Recht „Nachrichten senden“. Jede Änderung der Rechte
  kommt als neues `NetChat`.
- **Texte** (en + de, wie am Computer): `sendRole` admin → „Nur Admins können Nachrichten senden“, moderator → „Nur Admins
  und Moderatoren können Nachrichten senden“, sonst (auch mit Stufen ohne Rolle, ohne Zahlen) „Kein Recht, hier zu
  schreiben“ (bei `announce` ohne `selfAdmin` notfalls „Nur Admins …“).
  Ohne `readOnly` bleibt es beim bisherigen „Nur Admins …“ bei `announce` ohne `selfAdmin` (community.v1).
- **Anzeige**: Der Hinweis steht als Pille an der Stelle des Eingabefelds (gleiche Fläche, Rundung und Höhe wie die
  Eingabeleiste, Schloss vorn, M3 Expressive) – ohne Anhängen, Kamera, Aufnahme und Emoji. Dieselbe Pille zeigen jetzt alle
  Hinweise statt der Eingabe (blockiert, kein Mitglied mehr, Beitritt abgelehnt, Warten auf Aufnahme, MeshUp-Gruppen mit
  „nur Admins senden“), mit eigenem Symbol. Reagieren und Umfrage-Stimmen bleiben wie bisher – darüber entscheidet das Netz.
- **Antworten im Thread trotz `readOnly`** (seit Bridge-Link 1.28, `threadreplies.v1`; Spalte `conversations.netThreadReplies`
  seit DB 54): In der Ankündigungsgruppe einer WhatsApp-Community ohne Admin-Rechte meldet die Bridge neben `readOnly: true`
  (`sendRole: admin`) auch `NetChat.threadReplies: true` – nur, wenn der Chat Threads kann (`caps.thread` ≥ 1, bei
  mautrix-whatsapp 2). `NetWriteAccess.notice(c, inThread)` gibt dann in der Thread-Ansicht keinen Hinweis: Dort steht die
  Eingabe, eine Antwort geht als `NetSend` mit `thread` = Ankündigung und wird bei WhatsApp ein **Kommentar** (mautrix-whatsapp
  verschlüsselt sie mit `EncryptComment`; ohne Thread ginge sie als Ankündigung und scheiterte). Grenzen: Die Ankündigung muss
  der Bridge bekannt sein (älter als der Verlauf → scheitert); eine echte Antwort im Thread verliert ihr Zitat (WhatsApp kennt
  in Ankündigungsgruppen keine Antworten); Kontakte, Termine, Videonotizen, Sticker, Einmal-Ansichten, Alben und große Medien
  gehen am Connector vorbei und lehnt die Bridge im Kommentar ab („Als Kommentar zu einer Ankündigung gehen nur Text, Fotos,
  Videos, Dateien, Sprachnachrichten, Standorte und Umfragen.“). Live noch nicht erprobt.
- **Je Netz**: verlässlich bei Matrix (echte Stufen), WhatsApp (Gruppen mit „nur Admins senden“, Ankündigungsgruppen,
  Kanäle) und Signal; Telegram weitgehend (Kanäle, Gruppen mit gesperrtem Senden; eigene Einschränkungen nicht immer);
  Discord nur in Server-Kanälen und erst mit dem nächsten Melden des Chats; LinkedIn, Snapchat und Steam kennen keine
  Schreibrechte.

## Status

Die Status der Kontakte im Netz (bei WhatsApp das Sammel-Portal „WhatsApp Status Broadcast“ der Bridge, `NetChat` mit
`kind: status`; bei Signal die Storys, nur empfangen) stehen im Tab „Aktuelles“ zwischen den MeshUp-Status – Bridge-Link 1.2, Feature `status.v1`, siehe
`docs/bridge-link.md` §5.1 der Bridge.

- **Empfangen:** als `NetEvent` mit `Payload.Story` im Status-Chat; Verfasser ist der Kontakt im Netz (`x:`-ID) mit
  seinem Profilbild und der Plakette „über WhatsApp“. Text-Status mit der Hintergrundfarbe aus WhatsApp (jede Farbe,
  nicht nur die zehn von MeshUp) und der Schrift (WhatsApps Schriften auf normal, Serifen, Schreibschrift abgebildet;
  die Bridge liest beides aus der Rohnachricht, weil msgconv es verwirft). Fotos bis 600 KiB stehen gleich im Status,
  größere und Videos kommen als Datei-Angebot mit Vorschaubild – Videos erst, wenn man sie abspielt. Ein Status läuft 24
  Stunden **ab der Zeit von WhatsApp**; gelöschte verschwinden. Wie MeshUp-Status wecken sie nicht und benachrichtigen
  nicht (das Gateway gibt sie still beim nächsten Kontakt mit, der Umschlag lebt nur so lange wie der Status). Gibt es
  Status aus einem Netz, zeigt die Liste Filter (Alle, MeshUp, je Netz); die Chatliste zeigt den Ring auch um Einzelchats
  im Netz.
- **Stummschalten** wie bei MeshUp-Kontakten (langes Drücken bzw. ⋮ im Betrachter), mit den eigenen Geräten abgeglichen.
  Ins Netz geht es nicht: whatsmeow hat für den App-Zustand `userStatusMute` keinen Baustein.
- **Ansehen** meldet WhatsApp „gesehen“ – genau für diesen Status (`NetRead` im Status-Chat; die Bridge schickt eine
  Lesebestätigung an `status@broadcast` mit dem Verfasser als `participant`) und nur mit eigenen Lesebestätigungen, wie
  bei WhatsApp. Auf einem anderen eigenen Gerät angesehen (gespiegeltes `NetRead`) gilt er hier auch als gesehen.
- **Antworten:** Eine Antwort auf einen Status aus dem Netz geht als Nachricht mit Status-Zitat in den Einzelchat mit dem
  Kontakt (`replyTo` = Status; die Bridge setzt `ContextInfo.remoteJID = status@broadcast`); gibt es den Chat noch nicht,
  legt die Bridge ihn an (`create_dm` mit der Ghost-ID). Antworten von Kontakten auf eigene Status zeigen das Status-Zitat.
  **Likes** gibt es bei Status aus dem Netz nicht – WhatsApp kennt keine Reaktionen auf Status (die Bridge lehnt sie ab);
  im Betrachter fehlt das Herz.
- **Senden:** Ist eine Bridge gekoppelt, deren Netz Status senden darf (`caps.statusSend` im NetHello), steht im Editor
  für Text-, Foto- und Videostatus der Schalter **„Auch als WhatsApp-Status“** mit dem Hinweis: Wer ihn bei WhatsApp
  sieht, bestimmt die Status-Privatsphäre von WhatsApp – die MeshUp-Auswahl (Kontakte/außer/nur) gilt nur für MeshUp
  (derselbe Hinweis im Status-Datenschutz). Vorbelegt wird er unter Verbundene Netze mit **„Status standardmäßig auch an
  WhatsApp“** (Standard aus). Der Status geht **über jede eigene Nummer** (jeden Login des Netzes, der nicht abgemeldet
  ist) als `NetSend` mit `Payload.Story` in deren Status-Chat – jeder Login hat seinen eigenen; fehlt einer noch, legt
  `NetCommand status_chat` mit `login` ihn an. Die erste Sendung trägt die Status-ID als Kennung, jede weitere
  `<Status-ID>~<Login>` (die Bridge erkennt Doppeltes an der Kennung). Text mit Hintergrund und Schrift über den Durchgriff
  der Bridge, Foto und Video – dieselbe Datei wie für MeshUp-Kontakte, das Gateway holt sie nur einmal – vom Gateway
  hochgeladen. Lehnt die Bridge für eine Nummer ab, geht er über die anderen; über keine, bleibt er ein MeshUp-Status mit
  Hinweis (bei mehreren Nummern mit der Nummer). Wohin er ging, steht in `story_net_links` (je Status-Chat Kennung und
  Ereignis-ID); `stories.netChatId`/`netEventId` spiegeln die erste bestätigte. **Löschen** löscht ihn über jede Nummer
  auch bei WhatsApp. **„Gesehen von“** zeigt die Betrachter aus WhatsApp (Lesebestätigungen in allen seinen
  Status-Chats) mit Namen, Profilbild und Plakette zwischen den MeshUp-Betrachtern – die eigenen weiteren Nummern nicht.
  Eine ältere Bridge kennt `login` nicht und nennt nur den Status-Chat ihres Standard-Logins; dann geht er wie früher nur
  über diese Nummer.
- **Linkvorschau** (Bridge-Link 1.10, `statuspreview.v1`): Text-Status tragen ihre Linkvorschau in beide Richtungen –
  im Status-Chat `NetContent.preview` mit denselben Feldern wie an Nachrichten (`preview.v1`), nur an Text-Status, nicht an
  Fotos und Videos. Aus WhatsApp holt das Gateway das Vorschaubild per `media.get` und legt es in `Payload.Story.link` (große
  Bilder verkleinert die App); die App zeigt die Karte wie bei MeshUp-Status. Eigene Text-Status mit Vorschau gehen mit ihr
  nach WhatsApp: Die App gibt `link` nur an eine Bridge mit `statuspreview.v1`, das Gateway lädt das Bild vorher per
  `media.put` hoch und nennt das Feature im hello (Bridge-Link 1.10). Ohne das Feature geht der Status ohne Vorschau.
- **Am Handy gepostet** (Feature `status.own` der Bridge): Ein eigener Status, der direkt in WhatsApp gepostet wurde,
  kommt als `NetEvent` mit `fromMe` und **ohne** `txn` – die App legt ihn als eigenen Status an (`network` gesetzt, lokale
  ID wie bei Status aus dem Netz). Er steht unter „Mein Status“ mit dem Hinweis **„In WhatsApp gepostet“**, „Gesehen von“
  und Antworten mit Status-Zitat kommen aus WhatsApp; an MeshUp-Kontakte geht er nie (wer ihn sieht, bestimmt WhatsApp),
  die anderen eigenen Geräte bekommen ihn von der Bridge. **Löschen** fragt „Diesen Status auch bei WhatsApp löschen?“
  und schickt ein `NetSend` mit `Payload.Delete`; ist die Bridge gerade nicht als Ziel da, wird er nur in MeshUp entfernt
  (Hinweis im Dialog), lehnt die Bridge ab, sagt es der Status-Tab. Am Handy gelöscht verschwindet er (Delete im
  Status-Chat). Ein über MeshUp gesendeter Status erscheint dadurch nicht doppelt: Sein Echo trägt die `txn` und verknüpft
  nur den vorhandenen. Hat man zwei WhatsApp-Nummern an derselben Bridge, meldet die Bridge den Status der einen bei der
  anderen nicht als Kontakt-Status – er steht nur einmal als eigener da. Zitate von Status im Netz sind über die
  Ereignis-ID genau zugeordnet; dort zählt die Richtung nicht (Antwort von der einen eigenen Nummer auf den Status der
  anderen).

## Datenmodell

DB-Version 22 (`MIGRATION_NETWORKS`): Tabellen `bridges`, `net_logins`, `ext_contacts`;
`ConversationType.NETWORK` (3) mit `network`, `bridgeKey`, `remoteChatId`, `netKind`, `parentId`,
`capabilities`; `messages.netTxn` (mit Index) und `netError`; `stories.network`. DB 23 (`MIGRATION_NET_INFO`):
`ext_contacts.avatarPath`, `about`, `aboutAt`, `business`, `lastSeen`, `infoAt`, `conversations.netArchived`. DB 24
(`MIGRATION_NET_STORIES`): `stories.netChatId` (Status-Chat der Bridge) und `netEventId` (Ereignis-ID) – bei Status aus
dem Netz immer, bei eigenen, die auch dorthin gingen; lokale ID eines Status aus dem Netz: `n` + Prüfsumme aus Bridge und
Ereignis-ID (`networks/NetStories.kt`). DB 27 (`MIGRATION_STORY_NET_LINKS`): `story_net_links` – je eigenem
MeshUp-Status und Status-Chat (eigener Nummer) die Kennung der Sendung und die Ereignis-ID; bisherige Verknüpfungen kommen
mit. DB 28 (`MIGRATION_STORY_LINKS`): `stories.linkUrl`, `linkTitle`, `linkDescription`, `linkImagePath` – die
Linkvorschau eines Status (aus MeshUp wie aus dem Netz). DB 44 (`MIGRATION_CUSTOM_EMOJI`): `messages.emojis` und
`reactions.emojiImage` – eigene Emoji der Netze (siehe [Eigene Emoji](#eigene-emoji-custom-emoji)). DB 46
(`MIGRATION_NET_BLOCKED`): `conversations.netBlocked` – Kontakt eines Netz-Einzelchats im Netz blockiert (Bridge-Link 1.21).
DB 49 (`MIGRATION_COMMUNITIES`): `conversations.netAnnounce`, `netLocked`, `netDefaultSub`, `netSelfAdmin`, `netTopic` –
Communitys (siehe oben). DB 51 (`MIGRATION_NET_READ_ONLY`): `conversations.netReadOnly`, `netSendRole`, `netSendLevel`,
`netOwnLevel` – [Schreibrechte](#schreibrechte) (Bridge-Link 1.25). DB 52 (`MIGRATION_MEMBER_ROLES`):
`group_members.moderator` – Rollen der Mitglieder einer Community (Bridge-Link 1.26). DB 53 (`MIGRATION_COMMUNITY_INVITES`):
Tabelle `community_invites` – Einladungen zu MeshUp-Communitys und in Matrix-Spaces (Bridge-Link 1.27, Spalten in
[communities-meshup.md](communities-meshup.md#daten-db-53)). DB 54 (`MIGRATION_NET_WA_EXTRAS`): `messages.netInvite`,
`messages.netViewOnceElsewhere`, `conversations.netThreadReplies` – Einladungen in Gruppen, Einmal-Ansicht nur am Handy,
Kommentare (Bridge-Link 1.28). DB 55 (`MIGRATION_COMMUNITY_GAPS`): `community_groups.avatarHash`, `avatarPath` – Bilder nicht
beigetretener Gruppen (MeshUp und Bridge-Link 1.29). DB 50 (MeshUp-Communitys) betrifft keine Netze.
Chat-IDs
`x:<b8>:<raum>`, Kontakte `x:<b8>:<netz>:<id>` (`networks/NetIds.kt`), Teilnehmer in
`group_members` mit `x:`-IDs bzw. dem eigenen Konto.

## Weiche für x:-IDs

`NetIds.isExternal()` bzw. `isKey()` trennen: Ein `x:`-ID wird nie in Bytes umgewandelt, nie als
Empfänger eines Umschlags benutzt (Outbox), nie dem Mesh-Node gemeldet (Beobachten, Tunnel), nie
angerufen, nie in eine Geräteliste, ein Profil, eine Sicherheitsnummer oder den Abgleich der eigenen
Geräte (`Payload.Own`, OwnState) gesteckt; Blockieren (in MeshUp) und Bestätigen gibt es für sie nicht – blockiert wird
im Netz über die Bridge (`block.v1`, siehe oben) –, die Kontaktinfo zeigt die Netz-Info. Netz-Chats gleichen sich über die Bridge ab, nicht über den Abgleich.

## Computer

Desktop-API Stufe 10: Chats tragen `network`, `netLabel` und `netKind` (`peerKey` dann leer), der
Computer zeigt die Plakette (auch in „Weiterleiten an …“), keine Anrufknöpfe und in der Chatinfo die Kennzeichnung. Lesen und
Schreiben laufen über dieselben Anfragen wie bei anderen Chats. Stufe 11: Medien in Netz-Chats senden und
anzeigen bzw. abspielen (über das Handy, dieselben Anfragen wie sonst; mit älterer App gesperrt), Chatinfo mit
Profilbild, Telefonnummer, Info-Text, Unternehmen und „zuletzt online“. Stufe 12: Status aus dem Netz im
Status-Bereich (Plakette, kein Herz, Antwort wie in der App), eigene mit „auch bei WhatsApp“, Betrachter aus dem Netz mit
Plakette und der Schalter „Auch als WhatsApp-Status“ im Text- und im Foto-Dialog (`storyPost` mit `alsoNet`); Standort
mit Name und Anschrift bzw. als „Live-Standort (in WhatsApp)“, Umfragen erstellen (ohne Laufzeit) und abstimmen, Kontakte
und Termine als Karten. Stufe 13: Online-Status im Kopf eines Netz-Einzelchats und in seiner Info (`status`); der
Computer meldet mit `netWatch`, dass er (Fenster fokussiert) in einen Netz-Chat schaut. Profilbilder in den Infos öffnen
sich per Klick groß (auch bei MeshUp-Kontakten und Gruppen; braucht keine neue Stufe). Ohne neue Stufe: am Handy
gepostete eigene Status mit „in WhatsApp gepostet“ (`network`, `netLabel` an eigenen Status), beim Löschen der Hinweis
„auch bei WhatsApp“ bzw. „nur in MeshUp“ und `netDeleted` in der Antwort auf `storyDelete`. Ebenso ohne neue Stufe: Status
tragen ihre Linkvorschau als `link` (`url`, `title`, `description`, `imageId` – das Bild per „avatar“).
Stufe 15: „Weiterleiten an …“ wie in der App auch an Kontakte ohne Chat – die Auswahl kommt vom Handy (`forwardTargets`: Zuletzt, Kontakte, „Über
WhatsApp“ mit den Kontakten der Bridge, Suche nach Namen und Nummern auf dem Handy), `forward` mit `targets` legt fehlende
Chats an (MeshUp-Kontakte, über die Bridge `create_dm`) und nennt in der Antwort, was nicht ging (`failed`). Ohne neue
Stufe: Anrufeinträge tragen `call` (`missed`, `sec`) – der Computer zeigt verpasste bzw. abgelehnte Anrufe rot und die
Dauer darunter, auch für Anrufe aus WhatsApp. Ebenfalls ohne neue Stufe: Teilnehmer in der Chatinfo einer Netz-Gruppe mit
`key` und `avatarId` (das Handy holt fehlende Bilder der ersten 64 und wartet höchstens zwei Sekunden darauf), eingegangene
Nachrichten in Gruppen und Netz-Gruppen mit `senderAvatarId` – der Computer zeigt das Bild am Absender auch ohne
Einzelchat mit ihm.
Stufe 38: „Weiterleiten an …“ am Computer wie die App heute – `forwardTargets` mit `layout: "contacted"` liefert oben
„Zuletzt kontaktiert“ (`contacted`: bis 8 Chats, in die man selbst zuletzt geschrieben bzw. angerufen hat), darunter
„Weitere Chats“ (`chats`, nach letzter Aktivität); MeshUp-Kontakte und Kontakte im Netz ohne Chat kommen nur mit Suche
(Abschnitte mit `searchOnly: true`), ohne Suche sagt `searchHint`, dass es sie gibt – der Computer zeigt dann den Hinweis
„Kontakte ohne Chat – in MeshUp und in deinen Netzen – findest du über die Suche“. Ohne `layout` (ältere Computer,
„Neuer Chat“) bleibt die Antwort wie in Stufe 15.
Stufe 41: eigene Emoji der Netze – Nachrichten tragen `emojis` (`[{start, length, name, id, animated, w, h}]`, `id` = SHA-256
des Bildes), Reaktionen und `reactors` `image`; das Bild holt der Computer mit `{t: "customEmoji", emoji: id}` (am Computer
nach Inhalt auf der Platte gemerkt) und zeigt es als `<img class="custom-emoji" alt=":name:" title=":name:">` im Text, groß
wie Emoji-only und in Reaktionen. Ältere Computer zeigen den Kurznamen.
Stufe 42: Blockieren und Nutzersuche im Netz (Bridge-Link 1.21, `desktop/DesktopNetBlock.kt`, `renderer/netblock.js`) –
Netz-Einzelchats tragen `netBlocked` und in `netCaps` `block`, `blockSpam`, `noUnblock`; `{t: "netBlock", chat, block,
reportSpam?}` → `{blocked}` bzw. `{pending: true}`. Menü der Chatliste, ⋮ im Chat und Netz-Info bieten „Blockieren“ bzw.
„Nicht mehr blockieren“ an, blockiert steht statt der Eingabe der Hinweis. „Neuer Chat“: `{t: "netSearch", query,
network?}` → `{query, networks: [{network, label, targets, loading?, error?}]}` – Treffer im Format von „forwardTargets“,
gestartet mit `startTarget`; mit leerer Suche erfährt der Computer, wo sich suchen lässt (Chip auch ohne Kontakte).

Stufe 43: Umfrageergebnisse über die Bridge (Telegram) – Umfragen tragen `netResults` und `results` (`{closed, totalVoters,
answers: [{index, voters, chosen}]}`), `voters`, `count` und `mine` kommen schon daraus, `recent` ist leer; „votes“ liefert
je Antwort `count` ohne Wählende. Der Computer fragt beim Anzeigen mit `{t: "pollResults", message}` nach (höchstens alle 30 s
je Umfrage, `desktop/src/renderer/netpolls.js`) und zeigt „Anonym · N Stimmen“ und „Beendet“. Einmal-Ansichten aus Signal und
Telegram brauchen am Computer nichts Neues (`viewOnce` wie bisher, geöffnet wird am Handy).

Stufe 46: Communitys (`desktop/DesktopCommunities.kt`, `renderer/communities.js`) – Leiste „Communitys“ nach „Anrufe“ mit
Übersicht und Seite wie in der App. Ein Computer ab dieser Stufe bekommt in „chats“ auch die Spaces (seine Chatliste trennt
sie ab), Netz-Chats tragen `parent`, `announce`, `locked`, `defaultSub`, `selfAdmin`, `topic` und `netCaps.community`;
„chatInfo“ nennt `topic`, `community` und `groupSettings`, memberActions `promote`/`demote`. `{t: "community", action, …}`
mit networks, create, groups, join, link, unlink, linkable, contacts, createGroup, settings, info; was länger als 15 s
dauert, antwortet mit `pending`. Mit älterem Handy ist die Leiste gesperrt. Prüfung: `tools/community-e2e.js`.

Stufe 47: MeshUp-Communitys ohne Bridge in derselben Leiste (`community: true` in „chats“, „community“ mit `mesh: true`) –
siehe [communities-meshup.md](communities-meshup.md#computer-stufe-47).

Stufe 48: „Einmal ansehen“ vom Computer senden (`desktop/DesktopViewOnce.kt`, `renderer/sendview.js`, `renderer/netcaps.js`) –
die Eins rechts in der Bildunterschrift der Sendeansicht, nur für ein einzelnes Foto bzw. Video; in MeshUp-Chats immer, in
Netz-Chats nur, wenn deren `netCaps` `viewOnce: true` nennen (`viewOnceKinds` = welche Arten, wie `caps.viewOnceKinds`). An:
Bildunterschrift gesperrt, Hinweis darüber, „Original“ gesperrt. „sendMedia“ und „scheduleMedia“ tragen dann `viewOnce:
true`; das Handy sendet ohne Bildunterschrift, Fotos in „Hoch“, und lehnt ab, was nicht geht (Fehler VIEW_ONCE). Mit älterem
Handy fehlt der Schalter. Prüfung: `tools/viewonce-e2e.js`.

Stufe 49: Schreibrechte (`desktop/DesktopWriteAccess.kt`, `renderer/communities.js` `writeNotice`, Bridge-Link 1.25) –
Netz-Chats in „chats“ tragen `readOnly` (das Handy entscheidet wie `NetWriteAccess`, auch für Bridges ohne `readOnly`) und bei
`true` `writeNotice` (`admins`, `moderators`, `level`, `denied`), bei `level` dazu `sendLevel` und `ownLevel`. Der Computer
zeigt statt der Eingabe denselben Text wie die App und schaltet bei neuem Stand im offenen Chat um. Mit älterem Handy (ohne
`readOnly`) wie bisher „Nur Admins …“ bei `announce` ohne `selfAdmin`. Prüfung: `tools/readonly-e2e.js`.

Stufe 50: Mitglieder einer Community (`desktop/DesktopCommunities.kt`, `renderer/communities.js`) – auf der Seite der Community
„Mitglieder einladen“ (Kontakte hinzufügen, Einladungslink kopieren bzw. zurücksetzen) und „N Mitglieder“ mit Kennzeichen
„Admin“/„Moderator“, „Alle ansehen“ mit Suche, Klick auf ein Mitglied: „Nachricht an …“ bzw. „Info anzeigen“ (über den
Einzelchat). „community“ mit `members` (→ {members, count, partial, canInvite, canInviteLink}), `addMembers`, `inviteLink` und
`memberChat`; für Netz- und MeshUp-Communitys. Mit älterem Handy keine Mitglieder. Prüfung: `tools/community-e2e.js`,
`tools/mesh-community-e2e.js`.

Stufe 51: Einladungen zu Communitys als Anfrage (`desktop/DesktopCommunityInvites.kt`, `renderer/communities.js`) – oben in der
Leiste „Communitys“ je Einladung eine Karte „Einladung zu {Community}“ (Bild, „von {Name}“, Mitglieder, Netz, Beschreibung)
mit „Ablehnen“/„Annehmen“, angenommen „Beitritt angefragt“; Zähler offener Einladungen am Symbol der Leiste. Ereignis
„communityInvites“ {invites: [{id, community, name, description, avatarId, members, from, fromName, network, state}]} (auch als
„community“ `invites`), „community“ `inviteAnswer` {invite, accept} und `inviteRevoke` {chat, member}. Bei MeshUp-Communitys
„Kontakte einladen“ (`addMembers` → {added, invited, failed}) und Eingeladene mit „Eingeladen“/„Abgelehnt“ in den Mitgliedern
(`members` mit `declined`), ihr Menü zieht die Einladung zurück bzw. blendet „Abgelehnt“ aus. MeshUp und Matrix-Spaces
(Bridge-Link 1.27). Mit älterem Handy nichts davon. Prüfung: `tools/mesh-community-e2e.js`.

Stufe 52: WhatsApp-Erweiterungen aus Bridge-Link 1.28 (`desktop/DesktopNetInvites.kt`, `renderer/netinvite.js`) – Einladung in
eine Gruppe als Karte (Nachricht mit `netInvite` {name, parent, caption, expiresAt, expired, joinable, image}, Bild über „media“
{message, thumb}), „Beitreten“ = „joinInvite“ {message} (→ {chat} öffnet den Chat der Gruppe bzw. {pending}), unter
Einladungslinks „Gruppe beitreten“ („joinInvite“ {chat, link}; `netCaps.joinInvite`/`inviteLinks`), Einmal-Ansicht nur am
Handy (`viewOnceElsewhere`) und in der Ankündigungsgruppe mit `threadReplies` im Thread die Eingabe. Mit älterem Handy nur der
Text. Prüfung: `tools/netinvite-e2e.js`.

Stufe 53: am Mitglied einer Netz-Community „Aus Community entfernen“ („community“ `removeInfo`, `removeMember` – nur mit
`remove` in `netCaps.communityCmds`, Bridge-Link 1.29) und Bilder nicht beigetretener Gruppen (`avatarId` an `groups`); dazu für
MeshUp-Communitys Löschen und Entfernen ([communities-meshup.md](communities-meshup.md#löschen)) und Listen ordnen. Stufe 54
(alle Filter-Chips ordnen) und Stufe 55 (auch die Netz-Chips ordnen und ausblenden, Schlüssel `@net:<Netz>`) stehen unter
[Mehrgeräte](mehrgeraete.md#eigene-listen-der-chatliste).

## Was noch fehlt

Kontakte zusammenführen, Optionen der Bridge und QR-Login am Computer (P8); bei WhatsApp-Communities Beitreten über die
Community (whatsmeow kann einer Gruppe einer WhatsApp-Community nur per Einladungslink beitreten – dafür gibt es seit
Bridge-Link 1.28 die Einladungskarte und „Gruppe beitreten“ unter Links), Community löschen bzw. verlassen, Beitrittsanfragen und
Mitglieder aus der Community entfernen (bei Matrix-Spaces geht Entfernen seit Bridge-Link 1.29; Einladungslinks und Einladen
seit 1.26, siehe [communities.md](communities.md)). Nicht möglich: eigenen Live-Standort senden, laufende Positionen eines Live-Standorts empfangen
(WhatsApp schickt sie nicht an verknüpfte Geräte), Umfragen mit Laufzeit.
