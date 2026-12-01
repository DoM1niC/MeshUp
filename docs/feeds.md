# Feed (Beiträge an Follower)

Der Feed ist eigenständig neben dem Chat: Beiträge gehen an alle, die einem folgen – ohne Server, über dieselben versiegelten
Umschläge wie Nachrichten und Status. Stand 2026-11-29, Branch `feeds`: DB 59 (Migrationen 56 → 57 `MIGRATION_FEEDS`, 58 → 59 `MIGRATION_FEED_POLLS` und
57 → 58 `MIGRATION_FEED_EXTRAS`), Fähigkeit
`Hello.FEATURE_FEEDS = 8192`. In der Android-App und – über das Handy – am Computer und im Browser
([Computer und Web](#computer-und-web-stufe-62), seit Stufe 63 auch mit Bearbeiten, GIFs, Zuschneiden, Erwähnungen und
Benachrichtigungen, seit Stufe 64 mit Folge-Anfragen, „Folge mir“-Link, Suche, Einstellungen, Teilen mit Kommentar, Entwurf,
Blockieren und Videos in der Karte, seit Stufe 65 mit Umfragen, geplanten Beiträgen und Fotos in hoher Qualität, seit Stufe 66
mit Mehrfachauswahl, „Umfrage beenden“, „Stimmen ansehen“ und dem Bearbeiten geplanter Beiträge); die Anbindung an ActivityPub (Mastodon & Co.) folgt, siehe
[Was noch fehlt](#was-noch-fehlt).

Code: `mesh/protocol/Payload.kt` (FeedPost, FeedFollow, FeedFollowed, FeedLike, FeedVote, FeedDelete, FeedStats, FeedEdit, FeedOwn),
`data/Feeds.kt` (Regeln ohne Datenbank, geprüft in `FeedsTest` und `FeedExtrasTest`), `data/FeedAuth.kt` (Signaturen, `FeedAuthTest`),
`data/FeedSchedule.kt` (geplante Beiträge), `data/FeedRepository.kt` (Abläufe), `data/db/FeedTables.kt` (Tabellen und Abfragen),
Oberfläche `ui/feed/`.

**Inhalt:** [Überblick](#überblick) · [Folgen](#folgen) · [Beiträge](#beiträge) · [Kommentare](#kommentare) ·
[Reaktionen](#reaktionen) · [Umfragen](#umfragen) · [Fotos in hoher Qualität](#fotos-in-hoher-qualität) ·
[Geplante Beiträge](#geplante-beiträge) · [Im Feed teilen](#im-feed-teilen) · [Feed und Chat](#feed-und-chat) · [Mehrere Geräte](#mehrere-geräte) ·
[Computer und Web](#computer-und-web-stufe-62) · [Signaturen](#signaturen) · [Benachrichtigungen](#benachrichtigungen) · [Daten](#daten-db-58) · [Backup](#backup) · [Speicher verwalten](#speicher-verwalten) · [Vertraulichkeit und Grenzen](#vertraulichkeit-und-grenzen) · [Was noch fehlt](#was-noch-fehlt)

## Überblick

| Teil | Was es ist |
|---|---|
| Beitrag | Text (bis 2000 Zeichen), bis zu vier Fotos oder ein Video, Linkvorschau zum ersten Link. Bleibt, bis der Verfasser ihn löscht |
| Folgen | Anfrage an ein Konto; dessen Hauptgerät bestätigt und liefert die letzten 20 Beiträge nach |
| Kommentar | Beitrag mit Verweis auf einen anderen; der Verfasser des kommentierten Beitrags reicht ihn an seine Follower weiter |
| Reaktion | ein Emoji je Konto und Beitrag – auch am eigenen –, nur an den Verfasser; der verteilt die Zahlen, nicht die Namen |
| Umfrage | 2 bis 6 Antworten an einem Beitrag, eine Stimme je Konto, auf Wunsch mit Ende; die Stimme geht nur an den Verfasser |
| Geteilter Beitrag | Abbild eines fremden Beitrags im eigenen Feed („… hat geteilt“) |

In der App steht der Feed im Reiter „Aktuelles“ neben dem Status (Schalter „Status · Feed“). Das Profil eines Kontakts zeigt
unter „Feed“ nur eine Zeile mit dem Knopf „Folgen“; Antippen öffnet seinen Feed mit allen Beiträgen. Ein Tipp auf Bild oder Name an einem
Beitrag bietet bei Kontakten „Profil öffnen“ und „Beiträge ansehen“ an.

## Folgen

`FeedFollow(follow, at)` geht an das Konto, dessen Feed gemeint ist. Folgen darf jeder, der nicht blockiert ist – ein Feed ist
öffentlich gemeint. Der Empfänger merkt sich den Follower (`feed_people.follower`); sein **Hauptgerät** antwortet mit
`FeedFollowed(at)` und liefert die letzten 20 eigenen Beiträge nach. Bis zur Antwort steht beim Anfragenden „Angefragt“ – die
nachgelieferten Beiträge nimmt er auch dann schon an. Hat das Gegenüber eine ältere Version, bleibt es bei „Angefragt“ (sie
verwirft den unbekannten Typ still).

**Kontakten automatisch folgen** (Feed-Einstellungen, Standard an; `FeedPrefs.autoFollowContacts`, `FeedRepository.autoFollow`):
Wer als Kontakt gespeichert ist oder wird, dem folgt die App von selbst – auch den schon vorhandenen Kontakten. Ausgenommen sind
Blockierte, Bridges, Konten, deren Version noch keinen Feed kennt, und alle, über deren Feed schon einmal entschieden wurde
(`followingAt` gesetzt): Wem man entfolgt hat, dem wird nicht wieder gefolgt. Am Computer und im Web steht der Schalter
ebenfalls in den Feed-Einstellungen, sobald das Handy ihn in `prefs` nennt (`autoFollowContacts`, ohne eigene Stufe).

„Nicht mehr folgen“ schickt `FeedFollow(false)` und entfernt die Beiträge des Kontos hier (seine Kommentare unter eigenen
Beiträgen bleiben). „Follower entfernen“ wirkt nur lokal: Er bekommt nichts Neues mehr und erfährt es nicht.

Je Richtung gewinnt die Änderung mit der späteren Uhr (`at`), egal in welcher Reihenfolge die Umschläge ankommen.

## Beiträge

`FeedPost` geht an alle Follower und – als eigener – an die anderen eigenen Geräte. Alle Fotos müssen mit in den Umschlag passen
(768 KB): zusammen höchstens 640 KB, bei vier Fotos also 160 KB je Foto; sie werden dafür verkleinert wie Chat-Fotos. Die
Linkvorschau erzeugt der Verfasser vor dem Verteilen (wie an Nachrichten), sofern Linkvorschauen eingeschaltet sind.

**Videos** werden wie ein Videostatus umgewandelt (mittlere Qualität, der Ton behält seine kbit/s, höchstens 3 Minuten – ein
längeres wird auf den Anfang gekürzt) und reisen als Manifest (`FeedPost.file`, mit Vorschaubild, Maßen und Dauer); die Blöcke
kommen P2P, bis 30 MB von selbst, sonst beim Abspielen. Ein geteiltes Video hält auch bereit, wer es teilt – teilen lässt es
sich deshalb erst, wenn es hier ganz geladen ist. Ein Beitrag hat Fotos oder ein Video, nicht beides.

Angenommen wird ein Beitrag nur von Konten, denen man folgt (`Feeds.classify`). Die Zeit ist die Uhr des Verfassers, höchstens
die Empfangszeit. `FeedDelete` löscht eigene Beiträge bei allen Followern. Feed-Umschläge (`feed:<id>`) wecken niemanden per
Push – außer dem, was beim Empfänger einen Hinweis auslöst (Reaktion, Kommentar, Antwort, Erwähnung, Folgen von Hand): Diese
Umschläge tragen `feednote:<id>` und wecken wie eine Nachricht. Das gilt für den Weckruf der App wie für den des Mesh-Nodes
nach der Ablage im Postfach (`MailboxRules.wakes`).

## Kommentare

Ein Kommentar ist ein `FeedPost` mit `reply` (Konto und ID des kommentierten Beitrags). Er geht an die eigenen Follower und an
den Verfasser des Beitrags. Dessen Hauptgerät reicht ihn an die eigenen Follower weiter – mit `author` = wer ihn schrieb –,
damit alle dieselbe Unterhaltung sehen. Weiterreichen darf nur der Verfasser des kommentierten Beitrags, und nur Kommentare
anderer. Kommentare sind einstufig: Auch eine **Antwort auf einen Kommentar** hängt am Beitrag (so bleibt die Zustellung
dieselbe) und nennt in `quote` den Kommentar, auf den sie antwortet – gezeigt als eingelassene Zeile über der Antwort.

Löschen: Eigene Kommentare löscht ihr Verfasser (`FeedDelete` an seine Follower und den Verfasser des Beitrags, der es
weiterreicht). Der Verfasser eines Beitrags kann auch **fremde Kommentare darunter entfernen**: bei sich und seinen Followern
(sie löschen jeden Kommentar mit dieser ID unter seinen Beiträgen). Beim Kommentierenden und dessen Followern bleibt der
Kommentar als dessen eigener Beitrag bestehen.

## Hashtags und Ausblenden

„#Wort“ (ab zwei Zeichen) in einem Beitrag ist ein Hashtag (`Feeds.tags`): antippen zeigt die Beiträge der eigenen Zeitleiste mit
diesem Tag; über der Zeitleiste stehen die häufigsten als Filter-Chips. Es gibt keine Suche über die eigene Zeitleiste hinaus –
ohne Server kennt ein Gerät nur, was es bekommen hat.

„Beiträge von … ausblenden“ (⋮ am Beitrag bzw. im Feed-Profil) nimmt die Beiträge eines Kontos aus der eigenen Zeitleiste
(`feed_people.muted`), ohne zu entfolgen; das Konto erfährt es nicht. Rückgängig unter Personen → ⋮ → „Ausgeblendete“. Gilt nur
auf diesem Gerät.

## Reaktionen

`FeedLike(author, id, at, liked, emoji)` geht nur an den Verfasser: ein Emoji je Konto und Beitrag (ohne Angabe das Herz), eine
andere Reaktion ersetzt die bisherige. Der Verfasser zählt je Emoji und verteilt den Stand gebündelt (nach 3 s) als
`FeedStats(id, likes, replies, at, reactions)` an seine Follower. Wer reagiert hat, sieht nur der Verfasser („Reaktionen“ im Menü
des Beitrags). In der App: Herz antippen = Herz setzen bzw. zurücknehmen, lange drücken oder das Smiley = Schnellleiste wie im
Chat; unter dem Beitrag stehen die Emoji mit Zahl.

## Umfragen

Ein Beitrag kann eine Umfrage tragen (`FeedPost.poll` = `FeedPoll(options, endsAt, multi, closedAt)`): 2 bis 6 Antworten, je
höchstens 80 Zeichen; die Frage ist der Text des Beitrags (ohne Text keine Umfrage, an Kommentaren keine). Im Editor: Symbol
„Umfrage“, Felder für die Antworten, der Schalter „Mehrfachauswahl“ und die Laufzeit 1 Tag, 3 Tage, 7 Tage oder ohne Ende
(`Feeds.POLL_DAYS`; das Ende zählt ab dem Posten, nach der Uhr des Verfassers).

Abstimmen läuft wie die Reaktionen: `FeedVote(author, id, option, at)` geht **nur an den Verfasser** – eine Stimme je Konto,
eine andere Antwort ersetzt die bisherige, `option = −1` nimmt sie zurück; die spätere Änderung nach `at` gewinnt. Der Verfasser
merkt sich die Stimmen (`feed_votes`), zählt je Antwort und verteilt den Stand mit `FeedStats.votes` (Zahlen in der Reihenfolge
der Antworten, gebündelt wie die Reaktionen). **Wer wie gestimmt hat, erfährt niemand außer dem Verfasser**: Er sieht es an
seinem Beitrag unter ⋮ → „Stimmen ansehen“ bzw. mit einem Tipp auf die Zahl der Stimmen (je Antwort die Namen,
`FeedVotersSheet`). Nach dem Ende nimmt der Verfasser keine Stimme mehr an, auch kein Zurücknehmen (`Feeds.acceptVote`); der
letzte Stand bleibt. Eine Benachrichtigung bei Stimmen gibt es nicht.

**Mehrfachauswahl** (`FeedPoll.multi`, signiert): Eine Stimme darf mehrere Antworten nennen (`FeedVote.options`; `option` ist
dann die erste davon bzw. −1) und ersetzt die bisherige als Ganzes. Gespeichert wird eine Stimme überall als Maske mit einem
Bit je Antwort (`Feeds.maskOf`/`chosen`; `feed_posts.myVote`, `feed_votes.choice`, 0 = keine). Die Anteile beziehen sich bei
Mehrfachauswahl auf alle, die abgestimmt haben (`FeedStats.voters` → `pollVoters`), nicht auf die Summe der Kreuze; darunter
steht „N Personen haben abgestimmt“.

**Vorzeitig beenden:** Der Verfasser kann seine Umfrage unter ⋮ → „Umfrage beenden“ schließen (`FeedRepository.endPoll`):
`FeedPollEnd(id, at)` geht an alle Follower und die eigenen Geräte, danach noch einmal der Stand als Endstand. Beim Empfänger
steht das Ende in `pollClosedAt` (nie später als seine eigene Uhr – beendet ist beendet), auch an Abbildern, mit denen der
Beitrag bei ihm geteilt wurde. Das Feld reist als `FeedPoll.closedAt` mit (Nachliefern an neue Follower, „Im Feed teilen“) und
ist als einziges der Umfrage **nicht signiert**, weil es sich nach dem Posten ändert – wer es fälscht, hält höchstens
jemanden vom Abstimmen ab; ob eine Stimme zählt, entscheidet allein der Verfasser.

Wer abstimmt, sieht seine Wahl sofort mitgezählt (`Feeds.switchVote`), bis der Stand des Verfassers kommt. Antworten und Ende
sind signiert (siehe [Signaturen](#signaturen)); ein geteiltes Abbild trägt die Umfrage mit (`FeedBoost.poll`), Stimmen daran
gelten dem Original und gehen an dessen Verfasser. Zwischen den eigenen Geräten gleicht sich die eigene Stimme ab (`FeedVote` im
Abgleich). Beim Bearbeiten bleibt die Umfrage, wie sie ist; der Text (die Frage) lässt sich ändern, aber nicht leeren.

In der Karte (`ui/feed/FeedParts.kt`, FeedPoll – im Stil der Umfragen im Chat): je Antwort eine antippbare Zeile, die der Anteil
füllt, mit Prozent und Zahl; die eigene Wahl ist hervorgehoben, noch einmal antippen nimmt sie zurück (bei Mehrfachauswahl
eckige Kästchen, jede Antwort schaltet für sich um). Darunter die Zahl der Stimmen und „Endet: …“, nach Ablauf oder vorzeitigem
Ende „Umfrage beendet“ (Zeilen gesperrt).

Ältere Versionen dieses Zweigs überlesen `poll` und zeigen nur den Text; `feed-vote` kennen sie nicht und verwerfen es still.
Stände von vor DB 59 kennen weder Mehrfachauswahl noch `feed-poll-end`: Eine Umfrage mit Mehrfachauswahl gilt dort nach dem
Teilen als nicht signiert, eine beendete läuft dem Anschein nach weiter (Stimmen zählt der Verfasser trotzdem nicht mehr).

## Fotos in hoher Qualität

Einstellung **„Fotos in hoher Qualität“** (Feed-Einstellungen → Medien, `FeedPrefs.hqPhotos`, Standard **aus**). Aus: alles wie
unter [Beiträge](#beiträge) – alle Fotos passen in den Umschlag und kommen auch über das Postfach eines Mesh-Nodes an.

An: Jedes Foto reist als eigene Datei wie ein Video (`FeedPost.photos`, je Foto ein `FileOffer` in der Reihenfolge der Fotos;
kodiert wie „Hoch“ im Chat: bis 2560 px, `MediaFiles.encodeForMessage(…, MediaQuality.HIGH)`). Im Umschlag bleibt je Foto eine
Vorschau (höchstens 64 KB, `Feeds.PREVIEW_LIMIT`), damit sofort etwas zu sehen ist. Die Dateien kommen **nur P2P**: nicht über
das Postfach eines Mesh-Nodes – Follower sehen das Foto erst in voller Qualität, wenn sie das Gerät des Verfassers (oder jemanden,
der die Datei schon hat) erreichen; bis dahin die Vorschau. So sagt es auch der Text an der Einstellung.

- **Empfänger:** Vorschau sofort. Die Dateien laden nach den Regeln für Fotos (`files/AutoDownload`, wie im Chat: im WLAN
  immer, über Mobilfunk nach der Einstellung), sonst beim Öffnen im Bildbetrachter. Karte und Bildbetrachter zeigen die volle
  Datei, sobald sie da ist (`feedPhotoPath`, entschlüsselte Kopie wie bei Originalfotos im Chat). Solange sie fehlt, trägt
  die Kachel unten rechts die Marke „HD“ – mit Fortschrittsring, während sie lädt (`feedPhotoPending`).
- **Angenommen** werden die Angebote nur, wenn es genau eins je Foto ist, jedes ein Bild bis 16 MB (`Feeds.photoOffersFit`) –
  sonst bleiben die Fotos aus dem Umschlag alles.
- **Teilen im Feed** reicht Vorschauen und Angebote weiter (`FeedBoost.photos`); wer teilt, hält die Dateien bereit – teilen
  lässt sich ein solcher Beitrag deshalb erst, wenn die Fotos hier ganz geladen sind (wie beim Video).
- **Nachliefern** an neue Follower: In diesem Modus gehen nur Vorschau und Angebot mit – „erst Vorschau, Medien auf Abruf“.
- **Aufräumen:** Die Datei geht mit dem letzten Beitrag, der sie zeigt (Löschen, Aufbewahrung, „Speicher verwalten“).

Ältere Versionen dieses Zweigs überlesen `photos` und behalten die Vorschauen.

## Geplante Beiträge

„Später posten“ im Editor (Uhr-Symbol): Schnellwahl (in 1 Stunde, heute 20 Uhr, morgen 8 Uhr, in 24 Stunden) oder **„Datum und
Uhrzeit wählen …“** mit der Material-3-Auswahl der geplanten Nachrichten (`ui.chat.ScheduleTimePicker`; höchstens ein Jahr im
Voraus). Planen lässt sich alles, was sich posten lässt: Text, bis zu vier Fotos, ein Video (mit Ausschnitt) oder GIF, und eine
Umfrage – nicht Kommentare.

- **Ablage:** Tabelle `feed_scheduled` (Text, Zeitpunkt, `content` als JSON: Dateinamen der Kopien, Ausschnitt, Antworten und
  Laufzeit der Umfrage, Erwähnungen – `FeedSchedule.Content`). Fotos und Video werden beim Planen in den App-Speicher kopiert
  (`filesDir/scheduled/<ID>/`, `ScheduledFiles` – dieselbe Ablage wie bei geplanten Nachrichten); die Quelle in der Galerie darf
  danach weg sein. Verkleinert, umgewandelt und signiert wird erst beim Posten: So gelten Zeit, Follower und die Einstellung
  „Fotos in hoher Qualität“ von dann, und die Laufzeit der Umfrage zählt ab dem Posten.
- **Posten:** Derselbe Mechanismus wie für geplante Nachrichten, kein zweiter daneben: `FeedRepository` hängt sich als
  `ScheduledExtra` an `ScheduledMessages`. Dessen **einer** AlarmManager-Wecker steht auf dem Früheren von nächster Nachricht
  und nächstem Beitrag (`Scheduling.earliest`), der `ScheduledSendReceiver` postet Fälliges auch, wenn die App nicht läuft, der
  `BootReceiver` stellt den Wecker nach einem Neustart des Geräts (und nach Updates) neu und holt Verpasstes nach, und der
  30-Sekunden-Takt im AppContainer schaut mit. Ohne „Wecker und Erinnerungen“ kann es bis zu 10 Minuten später werden (Hinweis
  mit „Erlauben“ über der Liste). Text und Umfrage gehen gleich im Wecker raus; Fotos und Videos im Hintergrund weiter (Videos
  unter dem Vordergrunddienst des Vorbereitens mit Fortschritt und „Abbrechen“).
- **Nichts geht verloren, nichts in Schleife:** Die Zeile bleibt, bis der Beitrag gepostet ist; der Versuch wird vorher gezählt
  (`attempts`). Nach einem Fehler oder einem Ende des Prozesses mittendrin wird einmal von selbst erneut gepostet, danach steht
  der Beitrag als „Nicht gepostet“ in der Liste (`FeedSchedule.MAX_ATTEMPTS = 2`) – „Jetzt posten“ versucht es wieder.
  „Abbrechen“ beim Umwandeln eines Videos führt gleich dorthin.
- **Liste „Geplant“** im eigenen Feed: Zeitpunkt, Vorschaubild, Text, was dranhängt (Fotos, Video, GIF, Umfrage), „Jetzt
  posten“, „Bearbeiten“ und „Löschen“ (löscht auch die Kopien).
- **Bearbeiten:** öffnet den Editor mit allem, was geplant ist (`FeedCompose.scheduledId`, `FeedRepository.scheduledDraft`):
  Text, Erwähnungen, Fotos bzw. Video (die Kopien, samt Ausschnitt), Umfrage. „Speichern“ behält den Zeitpunkt, die Uhr
  wählt einen neuen; liegt er schon hinter uns („Nicht gepostet“), fragt „Speichern“ nach einem neuen. Gespeichert wird als
  neuer Plan, der den alten ersetzt (`schedule(replaces = …)`) – geht der alte in dem Moment gerade raus, bleibt es bei ihm. Kopien ohne Zeile räumt der Start auf (`ScheduledMessages.sweepFiles`).
- **Frühere Ablage:** Die Datei `feed-scheduled` (nur Text) übernimmt `FeedRepository` beim ersten Start in die Tabelle.
- Geplantes bleibt auf dem Gerät, auf dem es geplant wurde (kein Abgleich, nicht in der Kopplungsdatei) – sonst ginge es
  doppelt raus. Im Backup ist es dabei (Datenbank und Ordner `scheduled`).

## Im Feed teilen

„Im Feed teilen“ postet einen `FeedPost` mit `boost`: Konto, Name, ID, Zeit und Inhalt des Originals als Abbild. Reaktionen,
Stimmen und Kommentare an einem geteilten Beitrag gelten dem Original und gehen an dessen Verfasser.

## Feed und Chat

- **Aus dem Feed in den Chat:** „In Chat teilen“ schickt eine gewöhnliche Nachricht, deren Text nur der Link
  `https://meshup.3xd.eu/p/<Konto>/<ID>` ist, mit Linkvorschau (Verfasser, Text, erstes Bild). Diese Version zeigt daraus eine
  eigene Karte „Beitrag im Feed“ (ui.chat.MessageBubble, FeedShareCard) ohne den Link und öffnet beim Antippen den Beitrag in
  der App – ebenso der Computer und der Browser ab Stufe 62. Ältere Versionen zeigen Link und Linkvorschau. Liegt der Beitrag beim Empfänger nicht (er folgt dem
  Verfasser nicht), steht dort ein Hinweis mit dem Weg zum Feed des Verfassers.
- **Aus dem Chat in den Feed:** Nachrichten auswählen → ⋮ → „Im Feed posten“ öffnet „Neuer Beitrag“ vorbelegt: mit einer
  Textnachricht, mit bis zu vier Fotos (samt Bildunterschrift des ersten) oder mit einem Video. Fotos und Videos kommen wie bei
  „Als Status posten“ aus der Nachricht bzw. ihrer fertig geladenen Datei (ui.stories.StoryFromChat); „Einmal ansehen“, Sticker
  und noch nicht geladene Dateien gehen nicht.

## Mehrere Geräte

Eigene Beiträge und ihr Löschen gehen im Abgleich (`Payload.Own`) an die anderen eigenen Geräte, ebenso „ich folge …“, die
eigene Reaktion und die eigene Stimme in einer Umfrage. Geplante Beiträge bleiben auf dem Gerät, auf dem sie geplant wurden. Follower, Reaktionen anderer und Kommentare kommen an alle Geräte des Kontos; jedes zählt selbst. Bestätigen,
Nachliefern, Weiterreichen von Kommentaren und das Verteilen der Zahlen macht nur das Hauptgerät.

**Neues eigenes Gerät koppeln:** Der Feed kommt mit der Kopplungsdatei (`devices/PairingArchive`, siehe
[mehrgeraete.md](mehrgeraete.md#koppeln)) – sie enthält ohnehin einen Schnappschuss der Datenbank, ein eigener Abgleich ist
dafür nicht nötig. Das neue Gerät hat danach:

- wem ich folge, wer mir folgt und wen ich ausgeblendet habe (`feed_people`); „Angefragt“ steht dort wie beim Abgleich als
  „folge ich“ – die Bestätigung des Kontos könnte unterwegs sein und ging dann nur an die Geräte von vorher;
- alle eigenen Beiträge, Kommentare und geteilten Abbilder, die Kommentare anderer darunter, die Reaktionen samt wer
  reagiert hat (`feed_likes`) und die Stimmen an eigenen Umfragen (`feed_votes`);
- die neuesten 100 Beiträge anderer aus der Zeitleiste (`PairingArchive.FEED_TIMELINE_LIMIT`) mit ihren Kommentaren, Zahlen und
  der eigenen Reaktion; ältere bleiben auf dem Hauptgerät;
- Fotos, Vorschau- und Linkbilder dieser Beiträge **wie sie sind**, auch bei „nur Vorschaubilder“: Die Signatur eines Beitrags
  gilt für genau diese Bytes, eine verkleinerte Fassung ließe sich weder teilen noch nachliefern;
- „angesehen bis“ und „Wer darf mir folgen“ (die Dateien `feed-seen` und `feed-follow-policy`).

Videos bleiben wie in Chats auf dem Hauptgerät: Ihr Manifest kommt mit, das neue Gerät zeigt sie als „nicht geladen“ und holt
die Blöcke per P2P. GIFs und Fotos in hoher Qualität kommen nur mit „Fotos und Sprachnachrichten in voller Größe“ mit (sonst
ihr Manifest – das neue Gerät zeigt die Vorschau und lädt nach). Geplante Beiträge kommen nicht mit (`feed_scheduled` wird in
der Kopplungsdatei geleert, die frühere Datei `feed-scheduled` gehört nicht mehr hinein). Die Signaturen (`auth`, `sentAt`)
reisen unverändert in der Datenbank. Geprüft in `PairingFeedTest` (Bereinigung gegen das echte Schema).

## Computer und Web (Stufe 62)

Der Computer-Client und MeshUp im Browser (dieselbe Oberfläche, `desktop/src/renderer/feed.js`, Regeln in `feedlogic.js`) zeigen
den Feed als eigenen Bereich in der Leiste links. Sie halten nichts selbst: Das Handy hat alle Daten und führt alles aus
(`desktop/DesktopFeeds.kt`, beantwortet in `DesktopApi` über `FeedRepository` – dieselben Wege wie in der App); jede Seite fragt
es, das Ereignis „feed“ `{new}` (beim Verbinden und bei jeder Änderung an Beiträgen, Kommentaren, Reaktionen oder am Folgen) sagt,
wann sie neu zu holen ist. Funktionsstufe 62 (`DesktopProtocol.API_LEVEL`, `phonecompat.js` `feed`); ältere Handys: Leiste
gesperrt, geteilte Beiträge im Chat bleiben Link und Linkvorschau.

| Anfrage `{t: "feed", action, …}` | Was sie tut |
|---|---|
| `timeline` `{limit?, beforeAt?, beforeId?, tag?, query?}` | Zeitleiste seitenweise (30, höchstens 100), `tag` filtert, `query` (Stufe 64) sucht im Text – beides fragt die Datenbank (`FeedRepository.observeFiltered`); dazu `tags` (die 12 häufigsten), `new` und ab Stufe 64 `requests` (Zahl offener Folge-Anfragen) |
| `author` `{key, limit?, beforeAt?, beforeId?}` | Beiträge eines Kontos, `person`, beim eigenen `followers`/`following` – ab Stufe 65 dort auch `scheduled` (Liste „Geplant“) und `exactAlarms` |
| `post` `{author, post}` | ein Beitrag (oder ein Abbild davon) samt Kommentaren – oder `found: false` mit `person` |
| `people` | `following`, `followers`, `suggestions` (Kontakte), `muted` – ab Stufe 64 `requests` (offene Folge-Anfragen, neueste zuerst) |
| `send` `{text?, uploads?, reply?, quote?, poll?}` | Beitrag bzw. Kommentar/Antwort; bis zu vier Fotos oder ein Video (vorher „upload“); ab Stufe 65 `poll` `{options, days}` (Umfrage – nur mit Text, nicht an Kommentaren) |
| `react` `{author, post, emoji}` | Reaktion setzen, `emoji: null` nimmt sie zurück |
| `boost` `{author, post, comment?}` · `delete` `{post, author?}` | Im Feed teilen (ab Stufe 64 mit eigenem Text `comment`) · löschen (mit `author` ein fremder Kommentar unter einem eigenen Beitrag) |
| `follow` `{key, follow}` · `removeFollower` `{key}` · `mute` `{key, muted}` | Folgen, Follower entfernen, ausblenden |
| `share` `{author, post, targets}` | In Chats teilen (Ziele aus „forwardTargets“; keine Broadcast-Listen, keine Pseudonym-Chats) |
| `likers` `{post}` · `seen` | Reaktionen an einem eigenen Beitrag · Feed angesehen (Punkt aus) |
| `policy` `{policy}` | „Wer darf mir folgen“: `everyone`, `contacts` oder (ab Stufe 63 angeboten) `approve` (der Stand steht in `people` als `policy`) |
| `edit` `{post, text, mentions?}` (Stufe 63) | Text eines eigenen Beitrags bzw. Kommentars ändern (kein geteiltes Abbild; ohne Text muss ein Foto, Video oder GIF bleiben) |
| `mentionable` (Stufe 63) | `people`: wen ich erwähnen kann – meine Follower, ohne Blockierte |
| `answerRequest` `{key, accept}` (Stufe 64) | offene Folge-Anfrage annehmen bzw. ablehnen (`FeedRepository.answerRequest`) |
| `followLink` (Stufe 64) | `link`: mein „Folge mir“-Link (Kontaktkarte `meshup://add?…&f=1`) |
| `prefs` · `setPrefs` `{keepDays?, autoplayVideos?, notifyFollowers?, notifyComments?, notifyReactions?, notifyMentions?, hqPhotos?}` (Stufe 64) | Einstellungen des Feeds am Handy (`FeedPrefs`): `prefs`, `keepChoices`, `policy`; `setPrefs` ändert nur die genannten Felder (`keepDays` nur aus `keepChoices`, sonst BAD_REQUEST); `hqPhotos` („Fotos in hoher Qualität“) ab Stufe 65 |
| `draft` · `saveDraft` `{text}` (Stufe 64) | der angefangene neue Beitrag des Handys (`text`; leer = keiner) |
| `block` `{key}` (Stufe 64) | Konto blockieren (`ChatRepository.setBlocked`; das eigene: NOT_ALLOWED) |
| `vote` `{author, post, option}` (Stufe 65) | in der Umfrage abstimmen (`FeedRepository.vote`): Nummer der Antwort ab 0, `null` nimmt die Stimme zurück → `{changed}`; ohne Umfrage NOT_ALLOWED, nach dem Ende `changed: false` |
| `schedule` `{text?, at, uploads?, mentions?, poll?, trimStartMs?, trimEndMs?}` (Stufe 65) | Beitrag für `at` planen (`FeedRepository.schedule`) → `{scheduled}`; Text, bis zu vier Fotos, ein Video bzw. GIF, Umfrage – kein Kommentar |
| `vote` `{author, post, options}` (Stufe 66) | die ganze Stimme als Liste der gewählten Antworten (`DesktopFeeds.voteMask`): mehrere nur bei Mehrfachauswahl, leer nimmt sie zurück; `option` gilt daneben weiter (ältere Computer) |
| `endPoll` `{post}` (Stufe 66) | die Umfrage an meinem Beitrag vorzeitig beenden (`FeedRepository.endPoll`) → `{ended}` (`false`: war schon zu Ende); nicht meiner, ein Abbild bzw. ohne Umfrage: NOT_ALLOWED |
| `voters` `{post}` (Stufe 66) | wer an meinem Beitrag wie abgestimmt hat (`FeedRepository.observeVotes`) → `{options: [{text, voters: [{key, name, avatarId, at}]}], voters, multi}` – neueste Stimme zuerst; nur der Verfasser, sonst NOT_ALLOWED |
| `editScheduled` `{scheduled, text?, at, mentions?, poll?, media?, uploads?, trimStartMs?, trimEndMs?}` (Stufe 66) | geplanten Beitrag ändern → `{scheduled}`. Ohne `uploads` an Ort und Stelle (`FeedRepository.updateScheduled`): `media: "keep"` (Vorgabe) behält die Kopien am Handy samt Ausschnitt, `"none"` entfernt sie. Mit `uploads` ersetzt ein neuer Plan den alten (`schedule(replaces = …)`), `scheduled` ist dann die neue Kennung. SEND_FAILED: gibt es nicht mehr bzw. geht gerade raus |
| `scheduled` · `cancelScheduled` `{scheduled}` · `postScheduled` `{scheduled}` (Stufe 65) | Liste „Geplant“ (`{scheduled: [{id, at, text, images, video, gif, poll, pollDays, thumbId, failed}], exactAlarms}`) · löschen samt Kopien · „Jetzt posten“ (SEND_FAILED: gibt es nicht bzw. geht schon raus) |

Ein Beitrag heißt in Anfragen `author` + `post` („id“ ist die Nummer der Anfrage); in Antworten trägt er `author`, `id`, `name`,
`avatarId`, `mine`, `contact`, `at`, `text`, `images`, `video`, `link`, `reply`, `quote`, `boost`, `likes`, `replies`,
`reactions`, `myReaction`, `canBoost`, `canDelete` – ab Stufe 63 dazu `canEdit`, `editedAt`, `mentions` (`[{id, start, length}]`,
Bereiche im `text`) und `gif` (`{w, h, thumbId, size}` statt `video`, wenn die Datei des Beitrags ein GIF ist), ab Stufe 64
`comment` (eigener Text des Teilenden an einem geteilten Beitrag) und am `video` `ready` (liegt am Handy ganz vor) und
`size`; `timeline`, `author` und `post` nennen dazu `autoplay` („Videos automatisch abspielen“), Personen `requestAt`. Ab
Stufe 65 dazu `poll` (`{options, endsAt, counts, total, myVote, ended}` bzw. null; `myVote` −1 = keine Stimme) und an jedem
Foto in `images` `full` (`{ready, size}` – die Datei in voller Qualität liegt am Handy ganz vor bzw. lädt noch; null: nur die
Vorschau). Bilder (Fotos bzw. ihre Vorschauen, Vorschaubild eines Videos oder geplanten Beitrags, Bild der Linkvorschau) kommen per
`{t: "feedMedia", image}`, das Video eines Beitrags über die vorhandenen Datei-Anfragen („fileInfo“, „fileChunk“, „download“)
mit `feed: "<Konto>/<ID>"` – mit `photo: <Nummer ab 0>` daneben die volle Datei eines Fotos. Ab Stufe 66 nennt `poll` dazu
`multi`, `myVotes` (alle gewählten Antworten; `myVote` bleibt die erste), `voters` (wie viele abgestimmt haben – die Basis
der Anteile bei Mehrfachauswahl), `closedAt` (vorzeitig beendet, 0 = nicht) und `own` (meine eigene Umfrage); `poll` an
`send`/`schedule` nimmt `multi`; ein geplanter Beitrag nennt `pollMulti`, `mentions` und `trimStartMs`/`trimEndMs`.

Was am Computer und im Browser geht – wie in der App: Zeitleiste mit Hashtag-Chips, Beitragskarte (Fotos im Raster mit Vollbild
zum Durchblättern, Video, Linkkarte, Reaktions-Chips, Herz und Schnellauswahl – auch am eigenen Beitrag), Beitrag mit
Kommentaren und Antworten samt Bezug (auch mit Fotos oder Video), Hashtag-Seite, Feed eines Kontos, Personen mit
„Ausgeblendete“, „Neuer Beitrag“ (Text, bis zu vier Fotos oder ein Video per Auswahl, Ablegen oder Einfügen), Im Feed teilen,
In Chat teilen, Löschen (auch fremde Kommentare unter eigenen Beiträgen), im Chat die Karte „Beitrag im Feed“ und „Im Feed
posten“ im Menü einer Nachricht, in der Info eines Kontakts die Zeile „Feed“ mit „Folgen“ und den neuesten Beiträgen; am Bild
eines Kontakts die Auswahl „Profil öffnen“ (sein Chat mit der Info) oder „Beiträge ansehen“; „Wer darf mir folgen“ unter
Personen → ⋮; in der Chatliste „Beitrag im Feed“ statt des Links, an der Karte eines gelöschten Beitrags „nicht mehr verfügbar“.

**Seit Stufe 63** (`DesktopFeeds.EXTRAS_API`; phonecompat.js `feedEdit`, `feedMentions`, `feedGif`, `feedTrim`, `feedNotices` –
keine neue Anfrage, nur Aktionen und Felder von „feed“ und ein Ereignis):

- **Bearbeiten:** ⋮ → „Bearbeiten“ an eigenen Beiträgen und Kommentaren öffnet den Dialog mit dem bisherigen Text
  (`edit`); an der Karte steht danach „· bearbeitet“ (`editedAt`). Fotos, Video und Bezug bleiben; die Erwähnungen wandern
  mit dem Text mit und gehen als `mentions` mit.
- **GIFs:** Eine GIF-Datei geht allein und unverändert mit (`send` erkennt sie am MIME-Typ bzw. am Kopf → `postGif`); die Karte
  lädt sie über die Datei-Anfragen und spielt sie in Schleife (bis 8 MB von selbst, sonst auf Klick; Klick → Vollbild).
- **Zuschneiden:** Schere an der Vorschau eines Videos – derselbe Editor wie beim Status (`videotrim.js`), höchstens 3 Minuten;
  `send` nimmt `trimStartMs`/`trimEndMs`, geschnitten wird am Handy beim Umwandeln.
- **Erwähnungen:** „@“ im Dialog und im Kommentarfeld schlägt die eigenen Follower vor (`mentionable`, `mentionsuggest.js`);
  `send` und `edit` nehmen `mentions` – wie in der App auch an Beiträgen mit Video oder GIF. Im Text hervorgehoben, ein
  Klick öffnet den Feed des Kontos.
- **Benachrichtigungen:** Das Handy reicht jeden Hinweis (dieselbe Stelle wie `Notifier.notifyFeed`, also nie für
  Ausgeblendete und nur für die Arten, die unter Feed → Einstellungen am Handy eingeschaltet sind) als Ereignis „feedNotice“
  `{kind, key, name, avatarId, author, post, text, others}` (`kind`: follow, request, comment, answer, reaction, mention) an
  verbundene Computer weiter – unabhängig davon, ob das Handy
  selbst Benachrichtigungen zeigen darf. Mehrere Reaktionen auf denselben Beitrag fassen sich zusammen (`others`: „Anna und 2
  weitere haben reagiert“). Der Computer bzw. Browser zeigt dazu eine Benachrichtigung nach seinen
  eigenen Einstellungen (aus bzw. ohne Text), je Beitrag und Art eine; ein Klick öffnet den Beitrag bzw. den Feed des Kontos.
  Keine, während der Feed offen und das Fenster vorn ist. Nur was während der Verbindung geschieht – nachgereicht wird nichts.
- An der Leiste steht die Zahl neuer Beiträge statt eines Punkts.

Handys mit Stufe 62 bieten nichts davon an (ein GIF geht dort als Foto); Computer mit Stufe 62 überlesen die neuen Felder und
zeigen ein GIF als Standbild.

**Seit Stufe 64** (`DesktopFeeds.MORE_API`; phonecompat.js `feedRequests`, `feedFollowLink`, `feedSearch`, `feedSettings`,
`feedBoostComment`, `feedDraft`, `feedBlock`, `feedInlineVideo` – wieder keine neue Anfrage, nur Aktionen und Felder von
„feed“), was die App schon konnte:

- **Folge-Anfragen:** Unter Personen → Follower stehen offene Anfragen obenan („Möchte dir folgen“, „Ablehnen“/„Annehmen“ →
  `answerRequest`), ihre Zahl am Reiter und am Knopf „Personen“ der Zeitleiste. Die Benachrichtigung „… möchte dir folgen“
  führt dorthin (solange der Computer läuft; nach einem Neustart öffnet sie wie bisher den Feed des Kontos).
- **„Folge mir“-Link:** im eigenen Feed – Dialog mit QR-Code (am Computer im Hauptprozess erzeugt, im Browser mit der
  nachgeladenen Bibliothek wie beim Koppeln), dem Link und „Link kopieren“ bzw. „Mit Text kopieren“.
- **Suche:** Feld über der Zeitleiste; gesucht wird am Handy (`query`), zusammen mit dem gewählten Hashtag-Chip. Escape leert
  sie. Auch der Hashtag-Filter fragt jetzt die Datenbank statt die geladene Zeitleiste zu durchsuchen.
- **Feed-Einstellungen:** Zahnrad über der Zeitleiste (und Personen → ⋮) – eine Seite im Stil der übrigen Einstellungen: „Wer
  darf mir folgen“, Aufbewahrung fremder Beiträge, „Videos automatisch abspielen“, Benachrichtigungen je Art. Es sind die
  Einstellungen des Handys; Änderungen dort erscheinen von selbst (das Ereignis „feed“ kommt auch dafür).
- **Teilen mit Kommentar:** „Im Feed teilen“ fragt mit einem Feld „Kommentar dazu (optional)“; an der Karte steht der Text
  des Teilenden über dem Original (`comment`).
- **Entwurf:** „Neuer Beitrag“ lädt den Entwurf des Handys (`draft`) und speichert beim Tippen (nach 1,5 s) und beim
  Schließen (`saveDraft`); Schließen fragt nur noch nach, wenn Fotos bzw. ein Video verloren gingen. Posten leert ihn. Nur
  für den schlichten neuen Beitrag – nicht für Kommentare, das Bearbeiten und vorbelegte Dialoge („Im Feed posten“).
- **Blockieren am Beitrag:** ⋮ → „… blockieren“ mit Rückfrage (`block`), direkt unter „Beiträge von … ausblenden“.
- **Videos in der Karte:** Ein Video, das am Handy ganz vorliegt (`ready`), läuft bei eingeschaltetem „Videos automatisch
  abspielen“ stumm in Schleife in der Karte, solange sie zu sehen ist; ein Klick öffnet den Player mit Ton. Der Computer
  holt es dafür ganz vom Handy – von selbst nur bis 20 MB (`MeshFeed.VIDEO_INLINE_MAX`), größere bleiben beim Vorschaubild.
- **Profilbilder fremder Verfasser** (geteilte Beiträge, weitergereichte Kommentare) brauchten nichts Neues: Namen und Bilder
  nimmt der Feed am Computer aus allen Kontakten des Handys, auch den ungespeicherten, die `FeedRepository.learn` anlegt.

Handys mit Stufe 63 bieten nichts davon an (Anfragen meldet der Computer dann nur, geteilt wird ohne Kommentar, Videos laufen
im Vollbild); Computer mit Stufe 63 überlesen die neuen Felder.

**Seit Stufe 65** (`DesktopFeeds.PLAN_API`; phonecompat.js `feedPolls`, `feedSchedule`, `feedHqPhotos` – wieder nur Aktionen
und Felder von „feed“), die drei Dinge, die bis dahin nur die App konnte:

- **Umfragen:** In der Karte wie in der App (im Stil der Umfragen im Chat) je Antwort eine Zeile, die der Anteil füllt, mit
  Prozent und Zahl; die eigene Wahl ist hervorgehoben, eine andere Antwort ersetzt sie, noch einmal anklicken nimmt sie
  zurück (`vote`, `option: null`). Darunter die Zahl der Stimmen und „Endet: …“, nach Ablauf „Umfrage beendet“ (Zeilen
  gesperrt). Auch an geteilten Abbildern – die Stimme gilt dem Original. Die eigene Wahl zählt sofort mit, bis das Handy
  den Stand schickt. In „Neuer Beitrag“ das Umfrage-Symbol: 2 bis 6 Antworten (je 80 Zeichen), Laufzeit 1 Tag, 3 Tage,
  7 Tage oder ohne Ende; ohne Text (die Frage) lässt sich nicht posten. Nicht an Kommentaren und nicht beim Bearbeiten.
- **Geplante Beiträge:** Die Uhr in „Neuer Beitrag“ öffnet „Später posten“: Schnellwahl (in 1 Stunde, heute 20 Uhr – nur
  solange das noch kommt –, morgen 8 Uhr, in 24 Stunden; nach der Uhr des Computers) oder „Datum und Uhrzeit wählen …“ mit
  dem Dialog der geplanten Nachrichten (`extras.js` `scheduleDialog`). Planen lässt sich Text, bis zu vier Fotos, ein Video
  (mit Ausschnitt) bzw. GIF und eine Umfrage (`schedule`; mit Dateien lädt der Computer erst hoch). Das Handy kopiert die
  Uploads in seinen Speicher (`ScheduledFiles`) und postet zum Zeitpunkt über denselben Wecker wie in der App – auch wenn
  dann kein Computer verbunden ist; verkleinert, umgewandelt und signiert wird erst dann. Im eigenen Feed steht die Liste
  „Geplant“ (aus `author`): Zeitpunkt, Vorschaubild, Text, was dranhängt, „Jetzt posten“ (`postScheduled`) und „Löschen“
  mit Rückfrage (`cancelScheduled`); ohne „Wecker und Erinnerungen“ am Handy der Hinweis „bis zu 10 Minuten später“. Was
  am Handy geplant wurde, steht ebenso da. Der Entwurf des Handys wird nach dem Planen geleert wie nach dem Posten.
- **Fotos in hoher Qualität:** Der Schalter steht in den Feed-Einstellungen unter „Medien“ mit demselben Hinweis wie in der
  App (nur von Gerät zu Gerät, bis dahin die Vorschau). Beim Posten und Planen vom Computer gilt die Einstellung des
  Handys – der Computer schickt dieselbe Anfrage wie sonst, das Handy bereitet Vorschau und Datei auf. Karte und Vollbild
  zeigen die volle Datei, sobald das Handy sie ganz hat (`full.ready`; über die Datei-Anfragen mit `feed` + `photo`) – in
  der Karte von selbst bis 8 MB (`MeshFeed.PHOTO_INLINE_MAX`), größere erst im Vollbild. Lädt sie am Handy noch, zeigt die
  Kachel die Vorschau mit einem dezenten „Vorschau“; das Vollbild zeigt die Vorschau mit „Volle Qualität lädt …“, stößt
  das Laden am Handy an (wie der Bildbetrachter der App) und fragt alle 3 s nach, höchstens 2 Minuten. „Speichern“ und
  „Kopieren“ im Vollbild nehmen die volle Datei, wenn sie geladen ist, sonst die Vorschau.

Handys mit Stufe 64 bieten nichts davon an (eine Umfrage steht dort als Text, ein Foto als Vorschau, die
Feed-Einstellungen lassen „Fotos in hoher Qualität“ unberührt); Computer mit Stufe 64 überlesen die neuen Felder.

**Seit Stufe 66** (`DesktopFeeds.POLLS_API`; phonecompat.js `feedPollMulti`, `feedPollEnd`, `feedPollVoters`,
`feedScheduleEdit`, `feedFileReady` – wieder nur Aktionen und Felder von „feed“), was die App seither dazubekam:

- **Mehrfachauswahl:** Die Karte zeigt sie wie die App – „Umfrage · Mehrfachauswahl“, eckige Kästchen statt runder
  Knöpfe, jede Antwort schaltet für sich um, die Anteile beziehen sich auf alle, die abgestimmt haben, darunter „N
  Personen haben abgestimmt“. `vote` schickt die ganze Stimme (`options`); die eigene Wahl zählt sofort mit (Kreuze und
  Abstimmende). In „Neuer Beitrag“ und beim Planen der Schalter „Mehrfachauswahl“ an der Umfrage (`multi`).
- **Umfrage vorzeitig beenden:** ⋮ am eigenen Beitrag → „Umfrage beenden“ mit Rückfrage (`endPoll`); danach „Umfrage
  beendet“, die Zeilen sind gesperrt – auch bei allen, die sie sehen (`closedAt`).
- **Stimmen ansehen:** ⋮ am eigenen Beitrag bzw. ein Klick auf die Zahl der Stimmen (`voters`) – je Antwort die Namen
  mit Bild, ein Klick öffnet den Feed des Kontos. Nur der Verfasser hat diese Liste.
- **Geplante Beiträge bearbeiten:** „Bearbeiten“ in der Liste „Geplant“ öffnet „Neuer Beitrag“ mit Text, Erwähnungen und
  Umfrage (samt Mehrfachauswahl und Laufzeit). „Speichern“ behält den Zeitpunkt, die Uhr wählt einen neuen; liegt er
  schon hinter uns („Nicht gepostet“), fragt „Speichern“ nach einem neuen. Die Fotos bzw. das Video liegen als Kopie am
  Handy und bleiben dort, solange man sie nicht anfasst (eine Kachel mit dem Vorschaubild und „Foto“, „3 Fotos“, „Video“
  …): `editScheduled` ändert die Zeile dann an Ort und Stelle (`FeedRepository.updateScheduled` – was gerade rausgeht,
  wird nicht geändert; die Versuche zählen neu). „Entfernen“ an der Kachel nimmt die Medien weg (`media: "none"`), neu
  gewählte Dateien ersetzen sie (hochladen, dann ersetzt wie im Editor der App ein neuer Plan den alten).
- **Fertig geladene Dateien:** Das Ereignis „feed“ kommt auch, wenn ein Video, ein GIF oder die volle Datei eines Fotos
  am Handy fertig geladen ist (`FileDao.observeFeedComplete`) – die Karte zieht von selbst nach.

Handys mit Stufe 65 bieten nichts davon an (jede Umfrage ist dort eine Einfachauswahl, „vote“ geht mit `option`); Computer
mit Stufe 65 überlesen die neuen Felder – eine Mehrfachauswahl sieht dort wie eine Einfachauswahl aus (Anteile an der
Summe der Kreuze), und eine Stimme von dort ersetzt die bisherige durch die eine Antwort.

**Große Dateien in der Karte** (unabhängig von der Stufe, `feedlogic.js` `photoMode`/`videoMode`): Von selbst holt die
Karte die volle Datei eines Fotos bis 8 MB und ein Video bis 20 MB (`PHOTO_INLINE_MAX`, `VIDEO_INLINE_MAX` – Schutz von
Speicher und Bandbreite). Was darüber liegt, bleibt nicht mehr stumm bei der Vorschau: An der Kachel steht ein Knopf mit
der Größe („HD · 12 MB“ bzw. „34 MB“ am Video); ein Klick lädt die Datei – Kreis und Anteil in Prozent am Knopf (Ereignis
„transfer“ des Computers) –, danach steht das volle Foto in der Karte bzw. läuft das Video stumm in ihr. Hat das Handy
die volle Datei eines Fotos selbst noch nicht, trägt die Kachel wie in der App die Marke „HD“ – am Computer als Knopf:
Ein Klick lässt das Handy sie laden (wie bisher nur das Vollbild), die Kachel zeigt sie, sobald sie da ist. Die
Anforderung übersteht das Neuzeichnen der Seite; nach einem Neustart des Computers gilt wieder die Grenze.

Unterschiede zur App: „Im Feed posten“ gilt einer Nachricht bzw. ihrem Album (keine Mehrfachauswahl am Computer); beim Posten
eines Videos zeigt der Computer nur das Hochladen, nicht das Umwandeln am Handy (dort steht der Fortschritt in der
Benachrichtigung); Hinweise des Feeds, die eintreffen, während kein Computer verbunden ist, meldet nur das Handy; die
Einstellung „Inhalte verbergen“ des Handys gilt nicht für den Computer (dort entscheidet „Vorschau“ unter Einstellungen →
Benachrichtigungen); der „Folge mir“-Link lässt sich am Computer kopieren, nicht über das Teilen-Menü des Systems
weitergeben; der Entwurf wird beim Tippen mit kurzer Verzögerung gespeichert – wer gleichzeitig am Handy und am Computer
schreibt, behält den zuletzt gespeicherten Text; Videos über 20 MB laufen nicht von selbst in der Karte. Bei Umfragen,
geplanten Beiträgen und Fotos in hoher Qualität: Die Schnellwahl „Später posten“ rechnet mit der Uhr des Computers; „Datum
und Uhrzeit“ ist das Feld des Computers (kein Material-3-Wähler), höchstens ein Jahr im Voraus prüft das Handy; beim Planen
eines Videos zeigt der Computer nur das Hochladen. Von selbst lädt das Handy die volle Datei eines Fotos nach seinen Regeln
für Fotos (WLAN bzw. Einstellung); der Computer stößt es im Vollbild und mit der Marke „HD“ an der Kachel an. Die Marke
„HD“ zeigt am Computer keinen Fortschritt des Ladens am Handy (nur „lädt“), erst den des Übertragens zum Computer; ein
Handy mit Stufe 65 meldet das Ende des Ladens nicht – dann fragt der Computer alle 3 s nach (höchstens 2 Minuten). Bei
Mehrfachauswahl, „Stimmen ansehen“ und dem Bearbeiten geplanter Beiträge: „Stimmen ansehen“ ist ein Dialog mit dem Stand
beim Öffnen (in der App zieht die Liste live nach). Beim Bearbeiten eines geplanten Beitrags zeigt der Computer die Kopien
am Handy als **eine** Kachel (Vorschaubild des ersten Fotos bzw. des Videos und was dranhängt), nicht jedes Foto einzeln:
Die Medien bleiben alle, fallen alle weg oder werden durch neu gewählte Dateien ersetzt – einzelne Fotos entfernen oder
dazunehmen und den Ausschnitt eines schon geplanten Videos ändern geht nur in der App (die Kopien liegen auf dem Handy,
der Computer hat sie nicht). Bleiben die Medien, behält der Beitrag seine Kennung; mit neuen Dateien bekommt er wie in der
App eine neue. Ein Computer mit Stufe 65 an einem Handy mit Stufe 66 zeigt eine Mehrfachauswahl wie eine Einfachauswahl.
Geprüft mit `desktop/tools/feed-e2e.js` und `feed-web-e2e.js` (simuliertes Handy, `phone-sim.js` DemoFeed),
`DesktopLevel62Test` bis `DesktopLevel66Test` – nicht mit einem echten Handy.

## Fremde Verfasser und Videos in der Karte

Wer einen Beitrag teilt oder einen Kommentar weiterreicht, gibt ein kleines Profilbild des Verfassers mit (`FeedBoost.avatar`,
`FeedAuthor.avatar`, höchstens 8 KB). Ist der Verfasser beim Empfänger kein Kontakt, legt die App ihn als ungespeicherten Kontakt
an (wie Gruppenmitglieder) und trägt Name und Bild ein – nur, solange sein eigenes Profil nie ankam; das ersetzt beides später.
Bild und Name sind nicht signiert, sie stammen vom Teilenden.

Ein Video, das schon ganz auf dem Gerät liegt, läuft in der Karte stumm in Schleife (Einstellung „GIFs automatisch abspielen“);
antippen öffnet den Player mit Ton. Sonst steht das Vorschaubild mit Abspielknopf dort.

## Folgen steuern, Entdecken, Einstellungen

- **Wer darf mir folgen** (Feed-Einstellungen): alle, nur gespeicherte Kontakte, oder „Jede Anfrage bestätigen“ – dann steht die
  Anfrage unter Personen → Follower mit „Annehmen“/„Ablehnen“ (`feed_people.requestAt`); bestätigt und nachgeliefert wird erst
  beim Annehmen. Zwischen den eigenen Geräten gleicht sich das über `FeedOwn.follower` ab.
- **„Folge mir“-Link** (eigener Feed): die Kontaktkarte `meshup://add?…&f=1` als Link und QR-Code – wer ihn öffnet, fügt das
  Konto hinzu und folgt gleich. Ältere Versionen überlesen `f` und fügen nur hinzu.
- **Blockieren** (auch am Beitrag): Das Konto folgt nicht mehr, ich ihm nicht mehr, seine Beiträge und Kommentare verschwinden.
- **Suche** im Text der Zeitleiste und Hashtag-Filter fragen die Datenbank (`feed_posts.tags`).
- **Feed-Einstellungen:** Aufbewahrung fremder Beiträge (30/90/365 Tage, für immer), Videos automatisch abspielen,
  Benachrichtigungen je Art. Mehrere Reaktionen auf denselben Beitrag fassen sich zu einer Benachrichtigung zusammen.
- **Teilen mit Kommentar:** Beim Teilen im Feed lässt sich ein eigener Text dazuschreiben (`FeedPost.text` neben `boost`,
  gespeichert als `comment`).
- **Entwurf:** Ein angefangener neuer Beitrag bleibt als Entwurf (nur der Text). Später posten: siehe
  [Geplante Beiträge](#geplante-beiträge).

## Signaturen

Jeder Beitrag trägt die Signatur seines Verfassers (`FeedPost.auth`, `data/FeedAuth.kt`): XEdDSA mit dem Geräteschlüssel wie bei
Gruppenständen – auf dem Hauptgerät ist das der Kontoschlüssel, ein Zweitgerät legt seine vom Konto signierte Geräteliste bei.
Signiert sind Konto, ID, Zeit, Text, die Prüfsummen der Fotos bzw. des Videos und die Bezüge (Beitrag, Kommentar); Linkvorschau
und Erwähnungen nicht (Link und Name stehen im Text).

Seit DB 58 außerdem – **nur, wenn vorhanden**: die Umfrage (Marke `poll`, Antworten, Ende) und die Datei-Angebote der Fotos in
hoher Qualität (Marke `photos`, je Angebot SHA-256 über Datei-ID ‖ Schlüssel ‖ Block-Prüfsummen, wie beim Video). Die Felder
hängen hinten an; ein Beitrag ohne sie ergibt dieselben signierten Bytes wie zuvor, bestehende Signaturen gelten weiter
(`FeedExtrasTest.postsWithoutPollOrPhotoFilesSignTheSameBytesAsBefore`). Die Vorschauen im Umschlag sind als Fotos mit signiert.
Die Zahlen einer Umfrage (`FeedStats`) sind wie die der Reaktionen nicht signiert – sie kommen direkt vom Verfasser.

- Direkt vom Verfasser Empfangenes ist schon durch den Umschlag belegt; die Signatur wird für späteres Teilen aufbewahrt.
- **Geteilte Beiträge** (`FeedBoost.auth` = Signatur des Originals) und **weitergereichte Kommentare** gelten nur mit gültiger
  Signatur – sonst werden sie verworfen. Wer teilt oder weiterreicht, kann also weder Inhalt noch Verfasser fälschen.
- Beiträge aus der Zeit vor den Signaturen lassen sich nicht im Feed teilen; eigene bekommen ihre Signatur beim Nachliefern.

## Bearbeiten und Erwähnungen

`FeedEdit(id, text, at, auth)` ändert den Text eines eigenen Beitrags bzw. Kommentars bei allen, die ihn bekommen haben (Fotos,
Video und Bezug bleiben; die neue Signatur gilt für den neuen Text; die spätere Änderung gewinnt). Kommentar-Änderungen reicht
der Verfasser des Beitrags weiter – dort gelten sie nur mit gültiger Signatur. Geteilte Abbilder ändern sich nicht mit.

`FeedPost.mentions` nennt erwähnte Follower („@Name“, Vorschläge beim Schreiben). Erwähnen lässt sich nur, wer den Beitrag
ohnehin bekommt – auch bei Video und GIF; beim Bearbeiten wandern die Erwähnungen mit dem Text mit (`FeedEdit.mentions`).

## Benachrichtigungen

Kanal „Feed“ (mittlere Wichtigkeit): neuer Follower, Kommentar unter einem eigenen Beitrag, Antwort auf einen eigenen Kommentar,
Reaktion, Erwähnung. Antippen öffnet den Beitrag bzw. den Feed des Kontos. Nie für ausgeblendete Konten.
„… folgt dir jetzt“ kommt nur, wenn ein Fremder folgt: Gespeicherte Kontakte folgen einander von selbst, dafür gibt es
keinen Hinweis (auch nicht am Computer und im Web). Eine Folge-Anfrage („… möchte dir folgen“) meldet sich immer.
„… hat deine Folge-Anfrage angenommen“ kommt, wenn ein Fremder die eigene Anfrage von Hand bestätigt (`FeedFollowed.approved`) –
nicht bei gespeicherten Kontakten und nicht, wenn das Folgen ohne Bestätigung gleich gilt.

Kommentar, Antwort und Erwähnung tragen am Handy zwei Knöpfe: **Gefällt mir** setzt ❤️ auf den Kommentar bzw. Beitrag (eine
eigene Reaktion, die es schon gibt, bleibt) und nimmt die Benachrichtigung weg; **Antworten** schreibt direkt aus der
Benachrichtigung – unter einem Kommentar als Antwort an ihn, unter einem Beitrag als Kommentar. Danach steht kurz „Antwort
gesendet“ da (Android hält eine Benachrichtigung nach einer Direktantwort fest, bis die App sie ersetzt). Die App verbindet sich
dafür kurz, auch wenn sie zu ist (`NotificationActionReceiver`, `FeedRepository.likeFromNotice`/`answerFromNotice`). Fassen
sich mehrere Kommentare unter demselben Beitrag zu einer Benachrichtigung zusammen, gelten die Knöpfe dem neuesten. Mit
verborgenen Inhalten (App-Sperre) gibt es keine Knöpfe.

Am Computer und im Web tragen dieselben Benachrichtigungen die Knöpfe ebenfalls (das Handy nennt dafür im Ereignis „feedNotice“
`item`, den Kommentar bzw. Beitrag): am Computer über Electron – „Gefällt mir“ als Knopf unter macOS, Windows und Linux (dort
nur, wenn der Benachrichtigungsdienst Knöpfe anbietet), „Antworten“ als Direktantwort unter macOS und Windows, unter Linux als
Knopf, der den Beitrag öffnet. Im Web gehen Knöpfe nur über den Service Worker (`sw.js`, „notificationclick“) und nur in
Browsern, die sie kennen (Chromium); „Antworten“ öffnet dort den Beitrag. Sonst bleibt es bei der einfachen Benachrichtigung.

## Daten (DB 59)

| Tabelle | Inhalt |
|---|---|
| `feed_posts` | Beiträge, Kommentare (`replyAuthor`/`replyId`, `via` = weitergereicht von) und geteilte Beiträge (`boost…`); Schlüssel Konto + ID; `moreMedia` = weitere Fotos, `fileId`/`durationMs` = Video, `quoteAuthor`/`quoteId` = Antwort auf einen Kommentar, `sentAt`/`auth` = Uhr und Signatur des Verfassers, `editedAt`, `mentions`, `likes`/`replies`/`reactions` = Stand laut Verfasser, `myReaction` = meine Reaktion; seit DB 58: `pollOptions` (Antworten, je Zeile eine), `pollEndsAt`, `pollCounts` (Stand „3,0,1“), `myVote`/`votedAt` = meine Stimme (Maske, ein Bit je Antwort; ≤ 0 = keine), seit DB 59 `pollMulti`, `pollVoters`, `pollClosedAt`; `photoFiles` = P2P-Dateien der Fotos in hoher Qualität (je Zeile eine Datei-ID, in der Reihenfolge der Fotos) |
| `feed_likes` | Reaktionen anderer auf eigene Beiträge (Konto, Emoji, Uhr) |
| `feed_votes` | Stimmen an Umfragen eigener Beiträge (Konto, `choice` = Maske der gewählten Antworten, 0 = zurückgenommen, Uhr) – nur beim Verfasser |
| `feed_scheduled` | geplante eigene Beiträge: `sendAt`, `text`, `content` (JSON, `FeedSchedule.Content`), `attempts` |
| `feed_people` | je Konto: folge ich ihm (0 nein, 1 angefragt, 2 ja), folgt er mir, jeweils mit Uhr; `muted` = ausgeblendet |

Dateien: Fotos bzw. ihre Vorschauen (`feed_…jpg`), Vorschaubilder der Videos (`…_thumb.jpg`) und Linkbilder (`…_link.jpg`)
liegen unter `files/media`, Videos, GIFs und Fotos in hoher Qualität als P2P-Datei unter `files/files` (Tabelle `files`,
`messageId` = `feed:<ID>`), Kopien geplanter Beiträge unter `files/scheduled/<ID>/`. Kleine Zustände sind Dateien direkt im
App-Ordner: `feed-seen` (angesehen bis), `feed-follow-policy` (wer mir folgen darf), `feed-settings` (Einstellungen, auch
„Fotos in hoher Qualität“) und `feed-draft` (Entwurf).

Die Migration 57 → 58 (`MIGRATION_FEED_EXTRAS`) fügt die sechs Spalten an `feed_posts` an und legt `feed_votes` und
`feed_scheduled` an; `FeedExtrasMigrationTest` vergleicht sie mit den exportierten Schema-Dateien (`app/schemas/…/58.json`).

## Backup

Das verschlüsselte Backup (`backup/AccountBackup`) sichert die Datenbank als Ganzes und die Ordner `media` und `files` – der
Feed ist damit vollständig dabei: Beiträge, Kommentare, Reaktionen, Umfragen samt Stimmen, Follower, „folge ich“ und
Ausgeblendete, Fotos, Vorschau- und Linkbilder; Videos, GIFs und Fotos in hoher Qualität wie in Chats (Videos auf Wunsch nicht
– sie gelten nach dem Wiederherstellen als „nicht geladen“ und kommen per P2P von Geräten, die sie noch haben); geplante
Beiträge (Tabelle und Ordner `scheduled`; in einem Backup ohne Medien fehlen ihre Kopien – gepostet wird dann, was noch da
ist). Dazu die Zustandsdateien (`AccountBackup.STATE_FILES`: `feed-seen`, `feed-follow-policy`, `feed-settings`, `feed-draft`)
als Einträge `files/<Name>` – im selben Archivformat (2); die frühere Datei `feed-scheduled` aus älteren Backups wird beim
Wiederherstellen noch angenommen (`LEGACY_STATE_FILES`) und danach in die Tabelle übernommen; ältere Versionen überspringen unbekannte Einträge, ältere Backups
ohne sie stellen den Feed mit „alles neu“ bzw. „alle dürfen folgen“ wieder her.

Beim Wiederherstellen ziehen die Pfade der Beiträge in den App-Ordner des Geräts um (`mediaPath`, `linkImagePath`, jede Zeile
von `moreMedia`); fehlt eine Datei (Backup ohne Medien), bleibt der Beitrag mit dem, was noch da ist, statt eines toten Pfads.
Geprüft in `FeedBackupTest`.

## Speicher verwalten

Einstellungen → Speicher und Daten → Speicher verwalten zeigt den Feed als eigenen Posten: was Fotos (auch die Dateien in
hoher Qualität, soweit geladen), Vorschau- und Linkbilder, Videos und GIFs der Beiträge belegen und wie viel davon zu Beiträgen anderer gehört. „Löschen“ (mit Rückfrage) entfernt die
Beiträge anderer, an denen Medien hängen, samt diesen Dateien von diesem Gerät (`FeedRepository.deleteForeignMedia`) – nur
hier, niemand erfährt es, und sie kommen nicht von selbst wieder. Es bleiben: eigene Beiträge und geteilte Abbilder, die
Kommentare unter eigenen Beiträgen, Beiträge ohne Medien und ein Video bzw. eine Foto-Datei, solange ein verbliebener Beitrag sie zeigt. Die Medien
des Feeds zählen im Balken oben zu den MeshUp-Medien.

## Vertraulichkeit und Grenzen

- Transport und Ablage sind verschlüsselt wie bei Nachrichten, aber ein Beitrag ist **nicht vertraulich**: Jeder Follower kann
  ihn im Feed teilen oder in einen Chat schicken. Die App sagt das beim Verfassen.
- Fremde Beiträge, die länger als 90 Tage auf dem Gerät liegen, räumt die App einmal am Tag auf; eigene bleiben.
- „Wer darf mir folgen“ (Personen → ⋮): alle, die nicht blockiert sind, oder nur gespeicherte Kontakte.
- Ohne Server gibt es keine Suche und kein Entdecken über die eigenen Kontakte, Gruppen und geteilte Beiträge hinaus.
- Der Verfasser muss erreichbar sein (direkt, über einen Mesh-Node oder dessen Postfach), damit Folgen bestätigt wird.

## Was noch fehlt

- Melden gibt es bewusst nicht: Ohne Server gibt es keine Stelle, die eine Meldung prüfen könnte – dafür Ausblenden,
  Blockieren und das Entfernen von Kommentaren unter eigenen Beiträgen.
- Umfragen: keine Benachrichtigung bei Stimmen; eine beendete Umfrage lässt sich nicht wieder öffnen. Das zeitliche Ende
  richtet sich nach der Uhr des Verfassers; ein Gerät mit falsch gehender Uhr zeigt „beendet“ zu früh oder zu spät an.
- Fotos in hoher Qualität: „Hoch“ wie im Chat (bis 2560 px), nicht das unveränderte Original. Das Nachliefern „erst
  Vorschau, Medien auf Abruf“ gilt nur für Beiträge, die in diesem Modus gepostet wurden; Videos kamen schon immer auf Abruf.
- Geplante Beiträge: Der Entwurf merkt sich weiter nur den Text.
- Am Computer/Web (siehe „Computer und Web“, Unterschiede zur App): Hinweise nachreichen, die ohne verbundenen Computer
  eintrafen; beim Bearbeiten eines geplanten Beitrags einzelne Fotos entfernen bzw. dazunehmen und den Ausschnitt eines
  schon geplanten Videos ändern (dort nur alle Medien behalten, entfernen oder ersetzen); der Fortschritt, mit dem das
  Handy die volle Datei eines Fotos lädt; „Stimmen ansehen“ zieht nicht live nach.
- Umfragen (auch Mehrfachauswahl, Beenden, Stimmen), Fotos in hoher Qualität und der Wecker für geplante Beiträge sind bisher
  nur gebaut und mit Unit-Tests geprüft, noch nicht auf Geräten erprobt – am Computer/Web (Stufen 65 und 66, auch das
  Bearbeiten geplanter Beiträge an Ort und Stelle und das Ereignis für fertig geladene Dateien) nur gegen das simulierte
  Handy, nicht gegen ein echtes.
- **Extern (ActivityPub):** Konten auf Mastodon-kompatiblen Instanzen (etwa shout.3dns.eu) über die Bridge einbinden – deren
  Zeitleiste im selben Feed, Folgen, Reaktionen, Antworten; danach optional MeshUp-Feeds nach außen folgbar machen.
