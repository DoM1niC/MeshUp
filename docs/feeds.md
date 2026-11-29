# Feed (Beiträge an Follower)

Der Feed ist eigenständig neben dem Chat: Beiträge gehen an alle, die einem folgen – ohne Server, über dieselben versiegelten
Umschläge wie Nachrichten und Status. Stand 2026-11-29, Branch `feeds`: DB 57 (eine Migration 56 → 57), Fähigkeit
`Hello.FEATURE_FEEDS = 8192`. In der Android-App und – über das Handy – am Computer und im Browser
([Computer und Web](#computer-und-web-stufe-62), seit Stufe 63 auch mit Bearbeiten, GIFs, Zuschneiden, Erwähnungen und
Benachrichtigungen, seit Stufe 64 mit Folge-Anfragen, „Folge mir“-Link, Suche, Einstellungen, Teilen mit Kommentar, Entwurf,
Blockieren und Videos in der Karte); die Anbindung an ActivityPub (Mastodon & Co.) folgt, siehe
[Was noch fehlt](#was-noch-fehlt).

Code: `mesh/protocol/Payload.kt` (FeedPost, FeedFollow, FeedFollowed, FeedLike, FeedDelete, FeedStats, FeedEdit, FeedOwn),
`data/Feeds.kt` (Regeln ohne Datenbank, geprüft in `FeedsTest`), `data/FeedAuth.kt` (Signaturen, `FeedAuthTest`), `data/FeedRepository.kt` (Abläufe), `data/db/FeedTables.kt` (Tabellen und Abfragen),
Oberfläche `ui/feed/`.

**Inhalt:** [Überblick](#überblick) · [Folgen](#folgen) · [Beiträge](#beiträge) · [Kommentare](#kommentare) ·
[Reaktionen](#reaktionen) · [Im Feed teilen](#im-feed-teilen) · [Feed und Chat](#feed-und-chat) · [Mehrere Geräte](#mehrere-geräte) ·
[Computer und Web](#computer-und-web-stufe-62) · [Signaturen](#signaturen) · [Benachrichtigungen](#benachrichtigungen) · [Daten](#daten-db-57) · [Backup](#backup) · [Speicher verwalten](#speicher-verwalten) · [Vertraulichkeit und Grenzen](#vertraulichkeit-und-grenzen) · [Was noch fehlt](#was-noch-fehlt)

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
  der App – ebenso der Computer und der Browser ab Stufe 62. Ältere Versionen zeigen Link und Linkvorschau. Liegt der Beitrag beim Empfänger nicht (er folgt dem
  Verfasser nicht), steht dort ein Hinweis mit dem Weg zum Feed des Verfassers.
- **Aus dem Chat in den Feed:** Nachrichten auswählen → ⋮ → „Im Feed posten“ öffnet „Neuer Beitrag“ vorbelegt: mit einer
  Textnachricht, mit bis zu vier Fotos (samt Bildunterschrift des ersten) oder mit einem Video. Fotos und Videos kommen wie bei
  „Als Status posten“ aus der Nachricht bzw. ihrer fertig geladenen Datei (ui.stories.StoryFromChat); „Einmal ansehen“, Sticker
  und noch nicht geladene Dateien gehen nicht.

## Mehrere Geräte

Eigene Beiträge und ihr Löschen gehen im Abgleich (`Payload.Own`) an die anderen eigenen Geräte, ebenso „ich folge …“ und die
eigene Reaktion. Follower, Reaktionen anderer und Kommentare kommen an alle Geräte des Kontos; jedes zählt selbst. Bestätigen,
Nachliefern, Weiterreichen von Kommentaren und das Verteilen der Zahlen macht nur das Hauptgerät.

**Neues eigenes Gerät koppeln:** Der Feed kommt mit der Kopplungsdatei (`devices/PairingArchive`, siehe
[mehrgeraete.md](mehrgeraete.md#koppeln)) – sie enthält ohnehin einen Schnappschuss der Datenbank, ein eigener Abgleich ist
dafür nicht nötig. Das neue Gerät hat danach:

- wem ich folge, wer mir folgt und wen ich ausgeblendet habe (`feed_people`); „Angefragt“ steht dort wie beim Abgleich als
  „folge ich“ – die Bestätigung des Kontos könnte unterwegs sein und ging dann nur an die Geräte von vorher;
- alle eigenen Beiträge, Kommentare und geteilten Abbilder, die Kommentare anderer darunter und die Reaktionen samt wer
  reagiert hat (`feed_likes`);
- die neuesten 100 Beiträge anderer aus der Zeitleiste (`PairingArchive.FEED_TIMELINE_LIMIT`) mit ihren Kommentaren, Zahlen und
  der eigenen Reaktion; ältere bleiben auf dem Hauptgerät;
- Fotos, Vorschau- und Linkbilder dieser Beiträge **wie sie sind**, auch bei „nur Vorschaubilder“: Die Signatur eines Beitrags
  gilt für genau diese Bytes, eine verkleinerte Fassung ließe sich weder teilen noch nachliefern;
- „angesehen bis“ und „Wer darf mir folgen“ (die Dateien `feed-seen` und `feed-follow-policy`).

Videos bleiben wie in Chats auf dem Hauptgerät: Ihr Manifest kommt mit, das neue Gerät zeigt sie als „nicht geladen“ und holt
die Blöcke per P2P. GIFs kommen nur mit „Fotos und Sprachnachrichten in voller Größe“ mit. Die Signaturen (`auth`, `sentAt`)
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
| `author` `{key, limit?, beforeAt?, beforeId?}` | Beiträge eines Kontos, `person`, beim eigenen `followers`/`following` |
| `post` `{author, post}` | ein Beitrag (oder ein Abbild davon) samt Kommentaren – oder `found: false` mit `person` |
| `people` | `following`, `followers`, `suggestions` (Kontakte), `muted` – ab Stufe 64 `requests` (offene Folge-Anfragen, neueste zuerst) |
| `send` `{text?, uploads?, reply?, quote?}` | Beitrag bzw. Kommentar/Antwort; bis zu vier Fotos oder ein Video (vorher „upload“) |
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
| `prefs` · `setPrefs` `{keepDays?, autoplayVideos?, notifyFollowers?, notifyComments?, notifyReactions?, notifyMentions?}` (Stufe 64) | Einstellungen des Feeds am Handy (`FeedPrefs`): `prefs`, `keepChoices`, `policy`; `setPrefs` ändert nur die genannten Felder (`keepDays` nur aus `keepChoices`, sonst BAD_REQUEST) |
| `draft` · `saveDraft` `{text}` (Stufe 64) | der angefangene neue Beitrag des Handys (`text`; leer = keiner) |
| `block` `{key}` (Stufe 64) | Konto blockieren (`ChatRepository.setBlocked`; das eigene: NOT_ALLOWED) |

Ein Beitrag heißt in Anfragen `author` + `post` („id“ ist die Nummer der Anfrage); in Antworten trägt er `author`, `id`, `name`,
`avatarId`, `mine`, `contact`, `at`, `text`, `images`, `video`, `link`, `reply`, `quote`, `boost`, `likes`, `replies`,
`reactions`, `myReaction`, `canBoost`, `canDelete` – ab Stufe 63 dazu `canEdit`, `editedAt`, `mentions` (`[{id, start, length}]`,
Bereiche im `text`) und `gif` (`{w, h, thumbId, size}` statt `video`, wenn die Datei des Beitrags ein GIF ist), ab Stufe 64
`comment` (eigener Text des Teilenden an einem geteilten Beitrag) und am `video` `ready` (liegt am Handy ganz vor) und
`size`; `timeline`, `author` und `post` nennen dazu `autoplay` („Videos automatisch abspielen“), Personen `requestAt`. Bilder (Fotos, Vorschaubild eines Videos, Bild der Linkvorschau) kommen per
`{t: "feedMedia", image}`, das Video eines Beitrags über die vorhandenen Datei-Anfragen („fileInfo“, „fileChunk“, „download“)
mit `feed: "<Konto>/<ID>"`.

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

Unterschiede zur App: „Im Feed posten“ gilt einer Nachricht bzw. ihrem Album (keine Mehrfachauswahl am Computer); beim Posten
eines Videos zeigt der Computer nur das Hochladen, nicht das Umwandeln am Handy (dort steht der Fortschritt in der
Benachrichtigung); Hinweise des Feeds, die eintreffen, während kein Computer verbunden ist, meldet nur das Handy; die
Einstellung „Inhalte verbergen“ des Handys gilt nicht für den Computer (dort entscheidet „Vorschau“ unter Einstellungen →
Benachrichtigungen); der „Folge mir“-Link lässt sich am Computer kopieren, nicht über das Teilen-Menü des Systems
weitergeben; der Entwurf wird beim Tippen mit kurzer Verzögerung gespeichert – wer gleichzeitig am Handy und am Computer
schreibt, behält den zuletzt gespeicherten Text; Videos über 20 MB laufen nicht von selbst in der Karte. Noch nur am Handy:
geplante Beiträge, Umfragen und Fotos in hoher Qualität (in der App gerade in Arbeit – der Computer folgt).
Geprüft mit `desktop/tools/feed-e2e.js` und `feed-web-e2e.js` (simuliertes Handy, `phone-sim.js` DemoFeed),
`DesktopLevel62Test`, `DesktopLevel63Test` und `DesktopLevel64Test` – nicht mit einem echten Handy.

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
- **Entwurf und geplante Beiträge:** Ein angefangener neuer Beitrag bleibt als Entwurf. Text-Beiträge lassen sich für später
  planen; gepostet wird, sobald die Zeit da ist **und die App läuft** (kein eigener Wecker).

## Signaturen

Jeder Beitrag trägt die Signatur seines Verfassers (`FeedPost.auth`, `data/FeedAuth.kt`): XEdDSA mit dem Geräteschlüssel wie bei
Gruppenständen – auf dem Hauptgerät ist das der Kontoschlüssel, ein Zweitgerät legt seine vom Konto signierte Geräteliste bei.
Signiert sind Konto, ID, Zeit, Text, die Prüfsummen der Fotos bzw. des Videos und die Bezüge (Beitrag, Kommentar); Linkvorschau
und Erwähnungen nicht (Link und Name stehen im Text).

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

## Daten (DB 57)

| Tabelle | Inhalt |
|---|---|
| `feed_posts` | Beiträge, Kommentare (`replyAuthor`/`replyId`, `via` = weitergereicht von) und geteilte Beiträge (`boost…`); Schlüssel Konto + ID; `moreMedia` = weitere Fotos, `fileId`/`durationMs` = Video, `quoteAuthor`/`quoteId` = Antwort auf einen Kommentar, `sentAt`/`auth` = Uhr und Signatur des Verfassers, `editedAt`, `mentions`, `likes`/`replies`/`reactions` = Stand laut Verfasser, `myReaction` = meine Reaktion |
| `feed_likes` | Reaktionen anderer auf eigene Beiträge (Konto, Emoji, Uhr) |
| `feed_people` | je Konto: folge ich ihm (0 nein, 1 angefragt, 2 ja), folgt er mir, jeweils mit Uhr; `muted` = ausgeblendet |

Dateien: Fotos (`feed_…jpg`), Vorschaubilder der Videos (`…_thumb.jpg`) und Linkbilder (`…_link.jpg`) liegen unter
`files/media`, Videos und GIFs als P2P-Datei unter `files/files` (Tabelle `files`, `messageId` = `feed:<ID>`). Zwei kleine
Zustände sind Dateien direkt im App-Ordner: `feed-seen` (angesehen bis) und `feed-follow-policy` (wer mir folgen darf).

## Backup

Das verschlüsselte Backup (`backup/AccountBackup`) sichert die Datenbank als Ganzes und die Ordner `media` und `files` – der
Feed ist damit vollständig dabei: Beiträge, Kommentare, Reaktionen, Follower, „folge ich“ und Ausgeblendete, Fotos, Vorschau-
und Linkbilder; Videos und GIFs wie in Chats (Videos auf Wunsch nicht – sie gelten nach dem Wiederherstellen als „nicht
geladen“ und kommen per P2P von Geräten, die sie noch haben). Dazu die beiden Zustandsdateien als Einträge `files/feed-seen`
und `files/feed-follow-policy` – im selben Archivformat (2); ältere Versionen überspringen unbekannte Einträge, ältere Backups
ohne sie stellen den Feed mit „alles neu“ bzw. „alle dürfen folgen“ wieder her.

Beim Wiederherstellen ziehen die Pfade der Beiträge in den App-Ordner des Geräts um (`mediaPath`, `linkImagePath`, jede Zeile
von `moreMedia`); fehlt eine Datei (Backup ohne Medien), bleibt der Beitrag mit dem, was noch da ist, statt eines toten Pfads.
Geprüft in `FeedBackupTest`.

## Speicher verwalten

Einstellungen → Speicher und Daten → Speicher verwalten zeigt den Feed als eigenen Posten: was Fotos, Vorschau- und Linkbilder,
Videos und GIFs der Beiträge belegen und wie viel davon zu Beiträgen anderer gehört. „Löschen“ (mit Rückfrage) entfernt die
Beiträge anderer, an denen Medien hängen, samt diesen Dateien von diesem Gerät (`FeedRepository.deleteForeignMedia`) – nur
hier, niemand erfährt es, und sie kommen nicht von selbst wieder. Es bleiben: eigene Beiträge und geteilte Abbilder, die
Kommentare unter eigenen Beiträgen, Beiträge ohne Medien und ein Video, solange ein verbliebener Beitrag es zeigt. Die Medien
des Feeds zählen im Balken oben zu den MeshUp-Medien.

## Vertraulichkeit und Grenzen

- Transport und Ablage sind verschlüsselt wie bei Nachrichten, aber ein Beitrag ist **nicht vertraulich**: Jeder Follower kann
  ihn im Feed teilen oder in einen Chat schicken. Die App sagt das beim Verfassen.
- Fremde Beiträge, die länger als 90 Tage auf dem Gerät liegen, räumt die App einmal am Tag auf; eigene bleiben.
- „Wer darf mir folgen“ (Personen → ⋮): alle, die nicht blockiert sind, oder nur gespeicherte Kontakte.
- Ohne Server gibt es keine Suche und kein Entdecken über die eigenen Kontakte, Gruppen und geteilte Beiträge hinaus.
- Der Verfasser muss erreichbar sein (direkt, über einen Mesh-Node oder dessen Postfach), damit Folgen bestätigt wird.

## Was noch fehlt

- Umfragen. Melden gibt es bewusst nicht: Ohne Server gibt es keine Stelle, die eine Meldung prüfen könnte – dafür Ausblenden,
  Blockieren und das Entfernen von Kommentaren unter eigenen Beiträgen.
- Fotos in voller Qualität: Alle Fotos eines Beitrags müssen in einen Umschlag passen (bei vier Fotos 160 KB je Foto). Fotos
  als eigene Dateien würden die Qualität heben, kämen dann aber nicht mehr über das Postfach eines Mesh-Nodes, sondern nur
  direkt vom Verfasser – das ist eine Abwägung, noch nicht entschieden. Ebenso „erst Text, Medien auf Abruf“ beim Nachliefern.
- Geplante Beiträge mit Fotos bzw. zu einer frei gewählten Zeit; Posten auch, wenn die App nicht läuft.
- Am Computer/Web (siehe „Computer und Web“, Unterschiede zur App): geplante Beiträge, Umfragen und Fotos in hoher Qualität,
  sobald die App sie hat; Hinweise nachreichen, die ohne verbundenen Computer eintrafen.
- **Extern (ActivityPub):** Konten auf Mastodon-kompatiblen Instanzen (etwa shout.3dns.eu) über die Bridge einbinden – deren
  Zeitleiste im selben Feed, Folgen, Reaktionen, Antworten; danach optional MeshUp-Feeds nach außen folgbar machen.
