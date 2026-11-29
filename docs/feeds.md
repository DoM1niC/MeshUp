# Feed (Beiträge an Follower)

Der Feed ist eigenständig neben dem Chat: Beiträge gehen an alle, die einem folgen – ohne Server, über dieselben versiegelten
Umschläge wie Nachrichten und Status. Stand 2026-11-29, Branch `feeds`: DB 60 (Migrationen 56 → 57 → … → 60), Fähigkeit
`Hello.FEATURE_FEEDS = 8192`. Bisher nur in der Android-App; Computer/Web und die Anbindung an ActivityPub (Mastodon & Co.)
folgen, siehe [Was noch fehlt](#was-noch-fehlt).

Code: `mesh/protocol/Payload.kt` (FeedPost, FeedFollow, FeedFollowed, FeedLike, FeedDelete, FeedStats), `data/Feeds.kt` (Regeln
ohne Datenbank, geprüft in `FeedsTest`), `data/FeedRepository.kt` (Abläufe), `data/db/FeedTables.kt` (Tabellen und Abfragen),
Oberfläche `ui/feed/`.

**Inhalt:** [Überblick](#überblick) · [Folgen](#folgen) · [Beiträge](#beiträge) · [Kommentare](#kommentare) ·
[Reaktionen](#reaktionen) · [Im Feed teilen](#im-feed-teilen) · [Feed und Chat](#feed-und-chat) · [Mehrere Geräte](#mehrere-geräte) ·
[Daten](#daten-db-60) · [Vertraulichkeit und Grenzen](#vertraulichkeit-und-grenzen) · [Was noch fehlt](#was-noch-fehlt)

## Überblick

| Teil | Was es ist |
|---|---|
| Beitrag | Text (bis 2000 Zeichen), bis zu vier Fotos oder ein Video, Linkvorschau zum ersten Link. Bleibt, bis der Verfasser ihn löscht |
| Folgen | Anfrage an ein Konto; dessen Hauptgerät bestätigt und liefert die letzten 20 Beiträge nach |
| Kommentar | Beitrag mit Verweis auf einen anderen; der Verfasser des kommentierten Beitrags reicht ihn an seine Follower weiter |
| Reaktion | ein Emoji je Konto und Beitrag – auch am eigenen –, nur an den Verfasser; der verteilt die Zahlen, nicht die Namen |
| Geteilter Beitrag | Abbild eines fremden Beitrags im eigenen Feed („… hat geteilt“) |

In der App steht der Feed im Reiter „Aktuelles“ neben dem Status (Schalter „Status · Feed“). Das Profil eines Kontakts zeigt
unter „Feed“ den Knopf „Folgen“ und seine drei neuesten Beiträge, dahinter „Alle Beiträge“. Ein Tipp auf Bild oder Name an einem
Beitrag bietet bei Kontakten „Profil öffnen“ und „Beiträge ansehen“ an.

## Folgen

`FeedFollow(follow, at)` geht an das Konto, dessen Feed gemeint ist. Folgen darf jeder, der nicht blockiert ist – ein Feed ist
öffentlich gemeint. Der Empfänger merkt sich den Follower (`feed_people.follower`); sein **Hauptgerät** antwortet mit
`FeedFollowed(at)` und liefert die letzten 20 eigenen Beiträge nach. Bis zur Antwort steht beim Anfragenden „Angefragt“ – die
nachgelieferten Beiträge nimmt er auch dann schon an. Hat das Gegenüber eine ältere Version, bleibt es bei „Angefragt“ (sie
verwirft den unbekannten Typ still).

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
Push.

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

## Im Feed teilen

„Im Feed teilen“ postet einen `FeedPost` mit `boost`: Konto, Name, ID, Zeit und Inhalt des Originals als Abbild. Reaktionen und
Kommentare an einem geteilten Beitrag gelten dem Original und gehen an dessen Verfasser.

## Feed und Chat

- **Aus dem Feed in den Chat:** „In Chat teilen“ schickt eine gewöhnliche Nachricht, deren Text nur der Link
  `https://meshup.3xd.eu/p/<Konto>/<ID>` ist, mit Linkvorschau (Verfasser, Text, erstes Bild). Diese Version zeigt daraus eine
  eigene Karte „Beitrag im Feed“ (ui.chat.MessageBubble, FeedShareCard) ohne den Link und öffnet beim Antippen den Beitrag in
  der App. Ältere Versionen und der Computer zeigen Link und Linkvorschau. Liegt der Beitrag beim Empfänger nicht (er folgt dem
  Verfasser nicht), steht dort ein Hinweis mit dem Weg zum Feed des Verfassers.
- **Aus dem Chat in den Feed:** Nachrichten auswählen → ⋮ → „Im Feed posten“ öffnet „Neuer Beitrag“ vorbelegt: mit einer
  Textnachricht, mit bis zu vier Fotos (samt Bildunterschrift des ersten) oder mit einem Video. Fotos und Videos kommen wie bei
  „Als Status posten“ aus der Nachricht bzw. ihrer fertig geladenen Datei (ui.stories.StoryFromChat); „Einmal ansehen“, Sticker
  und noch nicht geladene Dateien gehen nicht.

## Mehrere Geräte

Eigene Beiträge und ihr Löschen gehen im Abgleich (`Payload.Own`) an die anderen eigenen Geräte, ebenso „ich folge …“ und die
eigene Reaktion. Follower, Reaktionen anderer und Kommentare kommen an alle Geräte des Kontos; jedes zählt selbst. Bestätigen,
Nachliefern, Weiterreichen von Kommentaren und das Verteilen der Zahlen macht nur das Hauptgerät.

## Daten (DB 60)

| Tabelle | Inhalt |
|---|---|
| `feed_posts` | Beiträge, Kommentare (`replyAuthor`/`replyId`, `via` = weitergereicht von) und geteilte Beiträge (`boost…`); Schlüssel Konto + ID; `moreMedia` = weitere Fotos, `fileId`/`durationMs` = Video (seit DB 58), `quoteAuthor`/`quoteId` = Antwort auf einen Kommentar (seit DB 59), `likes`/`replies`/`reactions` = Stand laut Verfasser, `myReaction` = meine Reaktion |
| `feed_likes` | Reaktionen anderer auf eigene Beiträge (Konto, Emoji, Uhr) |
| `feed_people` | je Konto: folge ich ihm (0 nein, 1 angefragt, 2 ja), folgt er mir, jeweils mit Uhr; `muted` = ausgeblendet (seit DB 60) |

## Vertraulichkeit und Grenzen

- Transport und Ablage sind verschlüsselt wie bei Nachrichten, aber ein Beitrag ist **nicht vertraulich**: Jeder Follower kann
  ihn im Feed teilen oder in einen Chat schicken. Die App sagt das beim Verfassen.
- Geteilte Beiträge und weitergereichte Kommentare sind **nicht signiert**: Wer teilt bzw. weiterreicht, könnte Inhalt und
  Verfasser fälschen. Angezeigt wird deshalb immer, über wen der Beitrag kam. Signaturen des Verfassers sind der nächste Schritt
  und Voraussetzung für die Brücke zu ActivityPub.
- Ohne Server gibt es keine Suche und kein Entdecken über die eigenen Kontakte, Gruppen und geteilte Beiträge hinaus.
- Der Verfasser muss erreichbar sein (direkt, über einen Mesh-Node oder dessen Postfach), damit Folgen bestätigt wird.

## Was noch fehlt

- Computer/Web (Anzeige und Posten), Benachrichtigungen (neuer Follower, Kommentar, Reaktion), Erwähnungen.
- Video zuschneiden vor dem Posten, Umfragen, Bearbeiten; Aufräumen alter Beiträge; Feed im Backup und in der Kopplungsdatei eines neuen Geräts.
- Signaturen des Verfassers; Einstellung „Wer darf mir folgen“.
- Seite hinter `https://meshup.3xd.eu/p/…` für Empfänger ohne MeshUp.
- **Extern (ActivityPub):** Konten auf Mastodon-kompatiblen Instanzen (etwa shout.3dns.eu) über die Bridge einbinden – deren
  Zeitleiste im selben Feed, Folgen, Reaktionen, Antworten; danach optional MeshUp-Feeds nach außen folgbar machen.
