package eu.threedns.meshup.desktop

import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.data.FeedPrefs
import eu.threedns.meshup.data.FeedSchedule
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.data.db.FeedLikeEntity
import eu.threedns.meshup.data.db.FeedPersonEntity
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.data.db.FeedScheduledEntity
import eu.threedns.meshup.data.db.FeedVoteEntity
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.util.Mentions
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Feed am Computer (Funktionsstufe 62, desktop/src/renderer/feed.js) – wie der Feed der App (docs/feeds.md, data.FeedRepository,
 * ui.feed). Ohne Android, damit es sich testen lässt; beantwortet in [DesktopApi]. Der Computer hält nichts selbst: Jede Ansicht
 * fragt das Handy, das Ereignis [EVENT] sagt, wann sie neu zu holen ist.
 *
 * [REQUEST] `{action, …}` – ein Beitrag heißt in Anfragen `author` (Konto) + `post` (seine ID; „id“ ist die Nummer der Anfrage):
 *  - [TIMELINE] `{limit?, beforeAt?, beforeId?, tag?}` → `{posts, more, tags, new}`: die Zeitleiste, neueste zuerst, seitenweise
 *    ([limit] höchstens [MAX_PAGE]; weiter mit `at`/`id` des letzten Beitrags). `tag` (klein, ohne „#“) filtert nach Hashtag,
 *    `tags` sind die häufigsten der ganzen Zeitleiste (Filter-Chips), `new` die Zahl neuer fremder Beiträge seit dem letzten Blick.
 *  - [AUTHOR] `{key, limit?, beforeAt?, beforeId?}` → `{person, posts, more, followers, following}`: Beiträge eines Kontos
 *    (ohne Kommentare); die beiden Zahlen nur beim eigenen Konto.
 *  - [POST] `{author, post}` → `{found: true, post, replies}` bzw. `{found: false, person}`: ein Beitrag (oder ein Abbild, mit
 *    dem ihn jemand geteilt hat) samt Kommentaren, älteste zuerst – sie gelten dem Original.
 *  - [PEOPLE] `{}` → `{following, followers, suggestions, muted, policy}`: je eine Liste von Personen (Vorschläge = gespeicherte,
 *    nicht blockierte MeshUp-Kontakte, wem ich noch nicht folge zuerst); `policy` = wer mir folgen darf ([POLICIES]).
 *  - [POLICY] `{policy}` → `{}`: „Wer darf mir folgen“ setzen – `everyone`, `contacts` oder `approve` (gilt für neue Anfragen).
 *  - [SEND] `{text?, uploads?: [{upload, size, mime?}], reply?: {author, id}, quote?: {author, id}}` → `{post}`: neuer Beitrag
 *    bzw. Kommentar (auch Kommentare und Antworten mit Fotos oder Video). Bis zu vier Fotos (vorher per „upload“) oder ein Video (`mime` video/… bzw. am Kopf der Datei erkannt –
 *    umgewandelt wie in der App, das dauert; der Computer wartet lange genug, geht die Verbindung vorher verloren, wird er
 *    trotzdem fertig). `quote` = Antwort auf diesen Kommentar. Fehler NO_TEXT (nichts zu posten), IMAGE, VIDEO, SEND_FAILED.
 *  - [REACT] `{author, post, emoji}` → `{}`: eigene Reaktion setzen, `emoji: null` nimmt sie zurück (auch am eigenen Beitrag).
 *  - [BOOST] `{author, post}` → `{post}`: im eigenen Feed teilen (NOT_ALLOWED: eigener Beitrag, Kommentar, Video noch nicht da).
 *  - [DELETE] `{post, author?}` → `{}`: eigenen Beitrag bzw. Kommentar bei allen löschen; mit `author` = Konto eines anderen
 *    dessen Kommentar unter einem eigenen Beitrag entfernen (bei mir und meinen Followern). Sonst NOT_ALLOWED.
 *  - [FOLLOW] `{key, follow}` → `{}`, [REMOVE_FOLLOWER] `{key}` → `{}`, [MUTE] `{key, muted}` → `{}` (ausblenden, nur am Handy
 *    und seinen Computern).
 *  - [SHARE] `{author, post, targets}` → wie „forward“ mit `targets` (`{sent, skipped, reason, chats, failed}`): als Nachricht
 *    mit Linkvorschau in Chats (Ziele aus „forwardTargets“; Broadcast-Listen und Chats unter einem Pseudonym fallen weg).
 *  - [LIKERS] `{post}` → `{likers: [{key, name, avatarId, emoji, at}]}`: wer auf meinen Beitrag reagiert hat.
 *  - [SEEN] `{}` → `{}`: Feed angesehen – der Punkt am Reiter der App und an der Leiste des Computers geht aus.
 *
 * Stufe 63 ([EXTRAS_API]) – was in der App seit Stufe 62 dazukam:
 *  - [EDIT] `{post, text, mentions?}` → `{}`: Text eines eigenen Beitrags bzw. Kommentars ändern (FeedRepository.edit; Fotos,
 *    Video und Bezug bleiben; `mentions` = die Erwähnungen im neuen Text, wie bei [SEND]). NOT_ALLOWED: nicht meiner bzw. ein geteiltes Abbild; NO_TEXT: ohne Text bliebe
 *    nichts zu zeigen. Am Beitrag stehen dazu `canEdit` und `editedAt` (0 = nie bearbeitet).
 *  - [MENTIONABLE] `{}` → `{people}`: wen ich in einem Beitrag erwähnen kann – meine Follower (nicht blockiert), nach Name.
 *  - [SEND] nimmt `mentions: [{id, start, length}]` (wie „send“ im Chat, [DesktopMentions.parse]; erwähnt bleibt, wer mir
 *    folgt), für ein Video `trimStartMs`/`trimEndMs` ([DesktopVideoTrim], höchstens
 *    [Feeds.MAX_VIDEO_MS]) und eine einzelne GIF-Datei (`mime` image/gif bzw. am Kopf erkannt): Sie geht unverändert als
 *    Datei (FeedRepository.postGif) und läuft bei den Empfängern in Schleife.
 *  - Am Beitrag `mentions: [{id, start, length}]` (Bereiche im `text`, ein Klick öffnet den Feed des Kontos) und
 *    `gif: {w, h, thumbId, size} | null` – die Datei per „fileInfo“/„fileChunk“ mit `feed` wie ein Video. Ein GIF steht
 *    nicht in `video`; sein erstes Bild steht zusätzlich in `images`, damit ältere Computer ein Standbild zeigen.
 *  - Ereignis [NOTICE] `{kind, key, name, avatarId, author, post, text, others}` ([noticeJson]): Hinweis wie die
 *    Benachrichtigung der App (Notifier.notifyFeed) – `kind` follow | request | comment | answer | reaction | mention, `key`/`name` = wer,
 *    `author` + `post` = der Beitrag, den ein Klick öffnet (null: der Feed von `key`), `text` = Text des Kommentars bzw. das
 *    Emoji, `others` = so viele weitere haben auf denselben Beitrag reagiert. Es gelten die Schalter des Handys unter Feed →
 *    Einstellungen (FeedPrefs: Follower, Kommentare, Reaktionen, Erwähnungen). Nur während der Verbindung, nichts wird
 *    nachgereicht.
 *
 * Stufe 64 ([MORE_API]) – was die App schon konnte, der Computer aber noch nicht:
 *  - [PEOPLE] nennt dazu `requests`: offene Folge-Anfragen (neueste zuerst; an der Person `requestAt`), [ANSWER_REQUEST]
 *    `{key, accept}` → `{}` nimmt eine an bzw. lehnt sie ab (FeedRepository.answerRequest). [TIMELINE] und – beim eigenen
 *    Konto – [AUTHOR] nennen ihre Zahl als `requests`.
 *  - [FOLLOW_LINK] `{}` → `{link}`: mein „Folge mir“-Link (Kontaktkarte mit `f=1`, [followLink]) – der Computer zeigt ihn
 *    als Link und QR-Code.
 *  - [TIMELINE] nimmt `query` (Suche im Text, höchstens [MAX_QUERY] Zeichen); `tag` und `query` fragen die Datenbank
 *    (FeedRepository.observeFiltered) wie in der App.
 *  - [PREFS] `{}` → `{prefs: {keepDays, autoplayVideos, notifyFollowers, notifyComments, notifyReactions, notifyMentions},
 *    keepChoices, policy}` und [SET_PREFS] `{keepDays?, autoplayVideos?, notify…?}` → dasselbe: die Einstellungen des Feeds
 *    am Handy (FeedPrefs; „Wer darf mir folgen“ bleibt [POLICY]). BAD_REQUEST: `keepDays` nicht aus `keepChoices`.
 *  - [BOOST] nimmt `comment`: Teilen mit eigenem Text; am Beitrag steht er als `comment` (über dem Original gezeigt).
 *  - [DRAFT] `{}` → `{text}` und [SAVE_DRAFT] `{text}` → `{}`: der angefangene neue Beitrag des Handys (nur Text; leer = keiner).
 *  - [BLOCK] `{key}` → `{}`: Konto blockieren (ChatRepository.setBlocked wie in der App – es folgt nicht mehr, ich ihm
 *    nicht mehr, seine Beiträge und Kommentare verschwinden). NOT_ALLOWED beim eigenen Konto.
 *  - Am Video eines Beitrags `ready` (liegt am Handy ganz vor) und `size` (Bytes, 0 = unbekannt); [TIMELINE], [AUTHOR] und
 *    [POST] nennen `autoplay` (FeedPrefs.autoplayVideos): Dann läuft ein fertiges Video stumm in Schleife in der Karte.
 *  - Das Ereignis [EVENT] kommt auch, wenn sich die Einstellungen des Feeds ändern.
 *
 * Stufe 65 ([PLAN_API]) – Umfragen, geplante Beiträge und Fotos in hoher Qualität (docs/feeds.md):
 *  - Am Beitrag `poll: {options, endsAt, counts, total, myVote, ended} | null` ([pollJson]; `myVote` −1 = keine Stimme,
 *    `endsAt` 0 = ohne Ende) – auch an geteilten Abbildern. [VOTE] `{author, post, option}` → `{changed}`: abstimmen, eine
 *    andere Antwort ersetzt die bisherige, `option: null` nimmt die Stimme zurück (FeedRepository.vote; an einem Abbild gilt
 *    sie dem Original). NOT_ALLOWED: der Beitrag hat keine Umfrage; nach dem Ende ändert sich nichts (`changed: false`).
 *  - [SEND] nimmt `poll: {options: [2 bis 6 Antworten], days}` ([pollOf]; `days` aus [Feeds.POLL_DAYS], 0 = ohne Ende) –
 *    nur mit Text (NO_TEXT) und nicht an einem Kommentar (BAD_REQUEST).
 *  - [SCHEDULE] `{text?, at, uploads?, mentions?, poll?, trimStartMs?, trimEndMs?}` → `{scheduled}`: Beitrag für `at` planen
 *    (FeedRepository.schedule – Text, bis zu vier Fotos, ein Video bzw. GIF, Umfrage; keine Kommentare). Die Uploads werden
 *    in den App-Speicher kopiert, gepostet wird über den Wecker der geplanten Nachrichten. Fehler: Zeitpunkt (Text von
 *    sched_error_time), NO_TEXT, UPLOAD.
 *  - [SCHEDULED] `{}` → `{scheduled: [{id, at, text, images, video, gif, poll, pollDays, thumbId, failed}], exactAlarms}`
 *    ([scheduledJson]; der nächste zuerst, ohne die, die gerade gepostet werden) – dieselbe Liste nennt [AUTHOR] beim
 *    eigenen Konto. [CANCEL_SCHEDULED] `{scheduled}` → `{}` löscht einen samt Kopien, [POST_SCHEDULED] `{scheduled}` → `{}`
 *    postet ihn sofort (SEND_FAILED: gibt es nicht bzw. geht schon raus).
 *  - [PREFS]/[SET_PREFS] kennen `hqPhotos` („Fotos in hoher Qualität“, FeedPrefs.hqPhotos) – beim Posten vom Computer gilt
 *    wie in der App die Einstellung des Handys. An jedem Foto eines solchen Beitrags `full: {ready, size}` (die Datei in
 *    voller Qualität; `ready` = liegt am Handy ganz vor); der Computer holt sie per „fileInfo“/„fileChunk“/„download“ mit
 *    `feed: "<author>/<id>"` und `photo: <Nummer des Fotos ab 0>` ([photoIndex]), sonst zeigt er die Vorschau (`id`).
 *  - Das Ereignis [EVENT] kommt auch, wenn sich die geplanten Beiträge ändern.
 *
 * Computer vor Stufe 65 überlesen `poll`, `full`, `hqPhotos` und `scheduled` (eine Umfrage steht dort als Text, ein Foto
 * als Vorschau); Handys vor Stufe 65 kennen die neuen Aktionen nicht und überlesen `poll` an [SEND] – der Computer bietet
 * das alles erst ab [PLAN_API] an.
 *
 * Stufe 66 ([POLLS_API]) – was die App seit Stufe 65 dazubekam (docs/feeds.md „Umfragen“, „Geplante Beiträge“):
 *  - Mehrfachauswahl: `poll` nennt dazu `multi`, `myVotes` (alle gewählten Antworten; `myVote` bleibt die erste davon),
 *    `voters` (wie viele Konten abgestimmt haben – bei Mehrfachauswahl die Basis der Anteile, [Feeds.voters]), `closedAt`
 *    (vom Verfasser vorzeitig beendet, 0 = nicht; dann ist auch `ended` wahr) und `own` (meine eigene Umfrage: beenden und
 *    Stimmen ansehen). [VOTE] nimmt `options: [Nummern]` – die ganze Stimme, leer nimmt sie zurück ([voteMask]); `option`
 *    gilt weiter (ältere Computer; an einer Mehrfachauswahl ersetzt sie die Stimme durch diese eine Antwort). `poll` an
 *    [SEND] und [SCHEDULE] nimmt `multi`.
 *  - [END_POLL] `{post}` → `{ended}`: die Umfrage an meinem Beitrag vorzeitig beenden (FeedRepository.endPoll; `ended:
 *    false` = war schon zu Ende). NOT_ALLOWED: nicht meiner, ein Abbild bzw. ohne Umfrage.
 *  - [VOTERS] `{post}` → `{options: [{text, voters: [{key, name, avatarId, at}]}], voters, multi}` ([votersJson]): wer an
 *    meinem Beitrag wie abgestimmt hat, je Antwort, neueste Stimme zuerst – das hat nur der Verfasser (sonst NOT_ALLOWED).
 *  - [EDIT_SCHEDULED] `{scheduled, text?, at, mentions?, poll?, media?, uploads?, trimStartMs?, trimEndMs?}` → `{scheduled}`:
 *    geplanten Beitrag ändern. Ohne `uploads` an Ort und Stelle (FeedRepository.updateScheduled): `media: "keep"` (Vorgabe)
 *    behält die Kopien der Fotos bzw. des Videos samt Ausschnitt, `"none"` entfernt sie. Mit `uploads` ersetzt ein neuer
 *    Plan den alten (FeedRepository.schedule mit `replaces`, wie der Editor der App) – `scheduled` ist dann die neue
 *    Kennung. SEND_FAILED: gibt es nicht mehr bzw. geht gerade raus; sonst die Fehler von [SCHEDULE].
 *  - Ein geplanter Beitrag ([scheduledJson]) nennt dazu `pollMulti`, `mentions` und `trimStartMs`/`trimEndMs`.
 *  - Das Ereignis [EVENT] kommt auch, wenn eine Datei des Feeds (Video, GIF, Foto in hoher Qualität) am Handy fertig
 *    geladen ist – `ready` am Video bzw. `full.ready` am Foto stimmt danach.
 *
 * Computer vor Stufe 66 überlesen die neuen Felder (eine Mehrfachauswahl sieht dort wie eine Einfachauswahl aus, die Anteile
 * beziehen sich auf die Summe der Kreuze); Handys vor Stufe 66 kennen die neuen Aktionen nicht und überlesen `options` und
 * `multi` – der Computer bietet das alles erst ab [POLLS_API] an.
 *
 * Beitrag ([postJson]): `{author, id, name, avatarId, mine, at, text, images: [{id, w, h}], video: {ms, w, h, thumbId} | null,
 * link: {url, title, description, imageId} | null, reply: {author, id} | null, quote: {author, id, name} | null, boost: {author, id,
 * name, avatarId, contact, at} | null, likes, replies, reactions: [{emoji, count}], myReaction, canBoost, canDelete, contact}`
 * – ab Stufe 64 dazu `comment` und am Video `ready`, `size`
 * (`contact`: der Verfasser ist ein gespeicherter Kontakt – „Profil öffnen“; `canDelete`: eigener Beitrag bzw. fremder Kommentar
 * unter einem eigenen). Bei einem geteilten Beitrag
 * sind `author`/`name` der, der teilt, und `boost` das Original (ihm gelten Reaktionen und Kommentare). Bilder (`images[].id`,
 * `thumbId`, `imageId`, `avatarId`) holt der Computer per [MEDIA] `{image}`; das Video per „fileInfo“/„fileChunk“/„download“ mit
 * `feed: "<author>/<id>"`.
 *
 * Person ([personJson]): `{key, name, avatarId, mine, contact, following (0 nein, 1 angefragt, 2 ja), follower, muted}` – ab
 * Stufe 64 dazu `requestAt`.
 *
 * Ereignis [EVENT] `{new}` beim Verbinden und bei jeder Änderung am Feed (Beiträge, Kommentare, Reaktionen, Folgen).
 *
 * Computer vor Stufe 64 überlesen `requests`, `comment`, `ready`, `size` und `autoplay`; Handys vor Stufe 64 kennen die
 * neuen Aktionen nicht (BAD_REQUEST) und überlesen `query` und `comment` – der Computer bietet das alles erst ab
 * [MORE_API] an.
 *
 * Ältere Computer (Stufe 62) bekommen [NOTICE] nicht und überlesen die neuen Felder; ältere Handys kennen die neuen Aktionen
 * nicht (BAD_REQUEST) – der Computer bietet sie erst ab [EXTRAS_API] an.
 *
 * Handys vor Stufe 62 kennen nichts davon – der Computer zeigt die Leiste „Feed“ dann gesperrt (phonecompat.js, `feed`), geteilte
 * Beiträge im Chat bleiben dort Link und Linkvorschau.
 */
internal object DesktopFeeds {
    /** Ab dieser Stufe des Handys gibt es den Feed am Computer (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 62

    const val REQUEST = "feed"
    const val EVENT = "feed"

    /** Bild eines Beitrags (Foto, Vorschaubild eines Videos, Bild der Linkvorschau): `{image}` → `{mime, data}`. */
    const val MEDIA = "feedMedia"

    const val TIMELINE = "timeline"
    const val AUTHOR = "author"
    const val POST = "post"
    const val PEOPLE = "people"
    const val SEND = "send"
    const val REACT = "react"
    const val BOOST = "boost"
    const val DELETE = "delete"
    const val FOLLOW = "follow"
    const val REMOVE_FOLLOWER = "removeFollower"
    const val MUTE = "mute"
    const val SHARE = "share"
    const val LIKERS = "likers"
    const val SEEN = "seen"
    const val POLICY = "policy"

    /**
     * Ab dieser Stufe: Bearbeiten ([EDIT]), Erwähnungen ([MENTIONABLE], `mentions`), GIFs, Videos zuschneiden und das Ereignis
     * [NOTICE] (phonecompat.js `feedEdit`, `feedMentions`, `feedGif`, `feedTrim`, `feedNotices`).
     */
    const val EXTRAS_API = 63
    const val EDIT = "edit"
    const val MENTIONABLE = "mentionable"

    /** Hinweis des Feeds (neuer Follower, Kommentar, Antwort, Reaktion, Erwähnung) – [noticeJson]. */
    const val NOTICE = "feedNotice"

    /**
     * Ab dieser Stufe: Folge-Anfragen ([ANSWER_REQUEST]), „Folge mir“-Link ([FOLLOW_LINK]), Suche (`query`), Einstellungen
     * ([PREFS], [SET_PREFS]), Teilen mit Kommentar, Entwurf ([DRAFT], [SAVE_DRAFT]), Blockieren ([BLOCK]) und Videos in der
     * Karte (phonecompat.js `feedRequests`, `feedFollowLink`, `feedSearch`, `feedSettings`, `feedBoostComment`, `feedDraft`,
     * `feedBlock`, `feedInlineVideo`).
     */
    const val MORE_API = 64
    const val ANSWER_REQUEST = "answerRequest"
    const val FOLLOW_LINK = "followLink"
    const val PREFS = "prefs"
    const val SET_PREFS = "setPrefs"
    const val DRAFT = "draft"
    const val SAVE_DRAFT = "saveDraft"
    const val BLOCK = "block"

    /**
     * Ab dieser Stufe: Umfragen ([VOTE], `poll`), geplante Beiträge ([SCHEDULE], [SCHEDULED], [CANCEL_SCHEDULED],
     * [POST_SCHEDULED]) und Fotos in hoher Qualität (`hqPhotos`, `full`) – phonecompat.js `feedPolls`, `feedSchedule`,
     * `feedHqPhotos`.
     */
    const val PLAN_API = 65
    const val VOTE = "vote"
    const val SCHEDULE = "schedule"
    const val SCHEDULED = "scheduled"
    const val CANCEL_SCHEDULED = "cancelScheduled"
    const val POST_SCHEDULED = "postScheduled"

    /**
     * Ab dieser Stufe: Mehrfachauswahl (`multi`, `myVotes`, `voters`, `options` an [VOTE]), Umfrage vorzeitig beenden
     * ([END_POLL]), Stimmen ansehen ([VOTERS]) und geplante Beiträge bearbeiten ([EDIT_SCHEDULED]) – phonecompat.js
     * `feedPollMulti`, `feedPollEnd`, `feedPollVoters`, `feedScheduleEdit`; dazu meldet [EVENT] fertig geladene Dateien
     * (`feedFileReady`).
     */
    const val POLLS_API = 66
    const val END_POLL = "endPoll"
    const val VOTERS = "voters"
    const val EDIT_SCHEDULED = "editScheduled"

    val ACTIONS = setOf(
        TIMELINE, AUTHOR, POST, PEOPLE, SEND, REACT, BOOST, DELETE, FOLLOW, REMOVE_FOLLOWER, MUTE, SHARE, LIKERS, SEEN, POLICY, EDIT, MENTIONABLE,
        ANSWER_REQUEST, FOLLOW_LINK, PREFS, SET_PREFS, DRAFT, SAVE_DRAFT, BLOCK,
        VOTE, SCHEDULE, SCHEDULED, CANCEL_SCHEDULED, POST_SCHEDULED,
        END_POLL, VOTERS, EDIT_SCHEDULED,
    )

    // ---------------------------------------------------------------- Stufe 65: Umfragen, geplante Beiträge, Fotos in hoher Qualität

    /**
     * Umfrage eines Beitrags für den Computer; null = keine. [now] entscheidet über „beendet“ (Uhr des Handys), [myKey] über
     * `own` (meine eigene Umfrage, kein Abbild – nur dort gibt es „Umfrage beenden“ und „Stimmen ansehen“).
     */
    fun pollJson(p: FeedPostEntity, now: Long, myKey: String? = null): JsonObject? {
        val options = Feeds.decodeOptions(p.pollOptions)
        if (options.isEmpty()) return null
        val counts = Feeds.decodeCounts(p.pollCounts, options.size)
        val mine = Feeds.chosen(p.myVote).filter { it in options.indices }
        return obj(
            "options" to JsonArray(options.map(::JsonPrimitive)),
            "endsAt" to p.pollEndsAt,
            "counts" to JsonArray(counts.map(::JsonPrimitive)),
            "total" to counts.sum(),
            "myVote" to (mine.firstOrNull() ?: Feeds.NO_VOTE),
            "ended" to Feeds.pollEnded(p, now),
            // Stufe 66: Mehrfachauswahl, vorzeitiges Ende, eigene Umfrage.
            "multi" to p.pollMulti,
            "myVotes" to JsonArray(mine.map(::JsonPrimitive)),
            "voters" to Feeds.voters(counts, p.pollVoters, p.pollMulti),
            "closedAt" to p.pollClosedAt.coerceAtLeast(0),
            "own" to (myKey != null && ownPoll(p, myKey)),
        )
    }

    /**
     * Stimme aus [VOTE] als Maske ([Feeds.maskOf]) für eine Umfrage mit [count] Antworten; null = Unsinn (BAD_REQUEST).
     * Stufe 66: `options: [Nummern]` ist die ganze Stimme (leer = zurücknehmen; mehrere nur bei Mehrfachauswahl, [multi]).
     * Ohne `options` gilt wie bisher `option` ([voteOption]) – eine Antwort bzw. keine.
     */
    fun voteMask(request: JsonObject, count: Int, multi: Boolean): Int? {
        val raw = request["options"]
        if (raw == null || raw is JsonNull) {
            val option = voteOption(request) ?: return null
            if (option == Feeds.NO_VOTE) return Feeds.NO_VOTES
            return if (option < count) Feeds.maskOf(listOf(option)) else null
        }
        val list = (raw as? JsonArray ?: return null).map { e -> (e as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull() ?: return null }
        if (list.any { it !in 0 until count } || list.distinct().size != list.size) return null
        if (!multi && list.size > 1) return null
        return Feeds.maskOf(list)
    }

    /** Kann ich die Umfrage an [p] beenden und ihre Stimmen ansehen? Nur am eigenen Beitrag mit Umfrage, nicht an einem Abbild. */
    fun ownPoll(p: FeedPostEntity, myKey: String): Boolean = p.authorKey == myKey && !p.isBoost && Feeds.decodeOptions(p.pollOptions).isNotEmpty()

    /**
     * Antwort auf [VOTERS]: je Antwort der Umfrage an [p], wer sie gewählt hat ([votes] wie FeedRepository.observeVotes –
     * neueste zuerst, ohne zurückgenommene), dazu wie viele Konten abgestimmt haben. Wie FeedParts.FeedVotersSheet.
     */
    fun votersJson(p: FeedPostEntity, votes: List<FeedVoteEntity>, face: (String) -> Face, register: (String) -> String): JsonObject {
        val options = Feeds.decodeOptions(p.pollOptions)
        val valid = votes.filter { v -> Feeds.validKey(v.voterKey) && Feeds.chosen(v.choice).any { it in options.indices } }
        return obj(
            "options" to JsonArray(
                options.mapIndexed { i, text ->
                    obj(
                        "text" to text,
                        "voters" to JsonArray(
                            valid.filter { i in Feeds.chosen(it.choice) }.map { v ->
                                val who = face(v.voterKey)
                                obj("key" to v.voterKey, "name" to who.name, "avatarId" to who.avatarPath?.let(register), "at" to v.at)
                            },
                        ),
                    )
                },
            ),
            "voters" to valid.size,
            "multi" to p.pollMulti,
        )
    }

    /** Was beim Ändern eines geplanten Beitrags ohne neue Uploads mit seinen Medien geschieht ([EDIT_SCHEDULED] `media`). */
    const val MEDIA_KEEP = "keep"
    const val MEDIA_NONE = "none"

    /** `media` aus [EDIT_SCHEDULED]: [MEDIA_KEEP] (auch ohne Angabe) oder [MEDIA_NONE]; null = Unsinn (BAD_REQUEST). */
    fun scheduledMedia(request: JsonObject): String? = when (val raw = request["media"]) {
        null, JsonNull -> MEDIA_KEEP
        else -> (raw as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it == MEDIA_KEEP || it == MEDIA_NONE }
    }

    /** Umfrage eines neuen Beitrags aus [SEND] bzw. [SCHEDULE]: Antworten, Laufzeit in Tagen (0 = ohne Ende) und (Stufe 66) Mehrfachauswahl. */
    data class PollDraft(val options: List<String>, val days: Int, val multi: Boolean = false)

    /** Platzhalter für eine Umfrage, die angegeben, aber unbrauchbar ist (BAD_REQUEST). */
    val INVALID_POLL = PollDraft(emptyList(), -1)

    /**
     * `poll: {options, days, multi?}`; null = keine, [INVALID_POLL] = da, aber unbrauchbar (keine 2 bis 6 Antworten laut
     * [Feeds.newPoll], `days` nicht aus [Feeds.POLL_DAYS]). Die Antworten bleiben, wie sie kamen – gesäubert wird beim Posten.
     */
    fun pollOf(request: JsonObject): PollDraft? {
        val o = when (val raw = request["poll"]) {
            null, JsonNull -> return null
            is JsonObject -> raw
            else -> return INVALID_POLL
        }
        val list = o["options"] as? JsonArray ?: return INVALID_POLL
        val options = list.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return INVALID_POLL }
        val days = if (o["days"].let { it == null || it is JsonNull }) 0 else o.int("days") ?: return INVALID_POLL
        if (days !in Feeds.POLL_DAYS || Feeds.newPoll(options, days, 0) == null) return INVALID_POLL
        // Stufe 66: Mehrfachauswahl – ohne Angabe (ältere Computer) eine Antwort je Konto.
        val multi = when (val raw = o["multi"]) {
            null, JsonNull -> false
            else -> (raw as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull() ?: return INVALID_POLL
        }
        return PollDraft(options, days, multi)
    }

    /**
     * Stimme aus [VOTE]: `option` fehlt bzw. null = zurücknehmen ([Feeds.NO_VOTE]), sonst die Nummer der Antwort (ab 0);
     * null = Unsinn (BAD_REQUEST).
     */
    fun voteOption(request: JsonObject): Int? {
        val raw = request["option"]
        if (raw == null || raw is JsonNull) return Feeds.NO_VOTE
        val p = raw as? JsonPrimitive ?: return null
        if (p.isString) return null
        return p.content.toIntOrNull()?.takeIf { it in 0 until Feeds.MAX_POLL_OPTIONS }
    }

    /** Zeitpunkt aus [SCHEDULE] (`at`, ms); null = fehlt. Ob er taugt, prüft data.Scheduling.isValid. */
    fun scheduleAt(request: JsonObject): Long? = request.long("at")

    /** Kennung eines geplanten Beitrags aus `scheduled` („id“ ist die Nummer der Anfrage); null = fehlt bzw. ungültig. */
    fun scheduledId(request: JsonObject): String? = request.str("scheduled")?.takeIf(Feeds::validId)

    /**
     * Ein geplanter Beitrag für die Liste „Geplant“ am Computer: Zeitpunkt, Text und was dranhängt. [thumbId] = Kennung des
     * Vorschaubilds für [MEDIA] oder null; `failed` = wird nicht mehr von selbst versucht („Jetzt posten“ versucht es wieder).
     */
    fun scheduledJson(item: FeedScheduledEntity, thumbId: String?): JsonObject {
        val content = FeedSchedule.decode(item.content)
        return obj(
            "id" to item.id,
            "at" to item.sendAt,
            "text" to item.text,
            "images" to content.images.size,
            "video" to (content.video != null && !content.gif),
            "gif" to (content.video != null && content.gif),
            "poll" to JsonArray(content.pollOptions.map(::JsonPrimitive)),
            "pollDays" to content.pollDays,
            "thumbId" to thumbId,
            "failed" to FeedSchedule.failed(item),
            // Stufe 66 – zum Bearbeiten: Mehrfachauswahl, Erwähnungen im Text und der Ausschnitt des Videos.
            "pollMulti" to (content.pollMulti && content.hasPoll),
            "mentions" to JsonArray(
                Mentions.clean(Mentions.decode(content.mentions), item.text, Feeds.MAX_MENTIONS).map { obj("id" to it.id, "start" to it.start, "length" to it.length) },
            ),
            "trimStartMs" to content.clip?.startMs,
            "trimEndMs" to content.clip?.endMs,
        )
    }

    /** Die Datei eines Fotos in hoher Qualität am Handy: liegt sie ganz vor, und wie groß ist sie (0 = unbekannt). */
    data class PhotoFile(val ready: Boolean, val size: Long)

    /** Nummer des Fotos aus `photo` an „fileInfo“/„fileChunk“/„download“ (neben `feed`); null = keine bzw. Unsinn. */
    fun photoIndex(request: JsonObject): Int? = request.int("photo")?.takeIf { it in 0 until Feeds.MAX_IMAGES }

    /** Steht `photo` an der Anfrage (dann ist ein Foto gemeint, nicht das Video des Beitrags)? */
    fun photoAsked(request: JsonObject): Boolean = request["photo"].let { it != null && it !is JsonNull }

    /** Datei-ID des Fotos [index] von [p] in hoher Qualität (FeedPostEntity.photoFiles) oder null. */
    fun photoFileId(p: FeedPostEntity, index: Int): String? = Feeds.decodeFiles(p.photoFiles).getOrNull(index)

    /** Längster Suchtext der Zeitleiste. */
    const val MAX_QUERY = 100

    /** Suchtext aus [TIMELINE] (Stufe 64): ohne Rand, höchstens [MAX_QUERY] Zeichen; null = keiner. */
    fun query(request: JsonObject): String? = request.str("query")?.trim()?.take(MAX_QUERY)?.takeIf { it.isNotEmpty() }

    /** Mein „Folge mir“-Link (Stufe 64) wie FeedViewModel.followLink: die Kontaktkarte mit `f=1`. */
    fun followLink(myKey: String, name: String, nodes: List<String>): String = ContactCard(myKey, name, nodes, follow = true).toUri()

    /** Einstellungen des Feeds für den Computer (Stufe 64, [PREFS]; ab Stufe 65 mit `hqPhotos`). */
    fun prefsJson(p: FeedPrefs, policy: Int): JsonObject = obj(
        "prefs" to obj(
            "keepDays" to p.keepDays,
            "autoplayVideos" to p.autoplayVideos,
            "notifyFollowers" to p.notifyFollowers,
            "notifyComments" to p.notifyComments,
            "notifyReactions" to p.notifyReactions,
            "notifyMentions" to p.notifyMentions,
            // Stufe 65: „Fotos in hoher Qualität“.
            "hqPhotos" to p.hqPhotos,
            // „Kontakten automatisch folgen“ – ohne eigene Stufe: Der Computer zeigt den Schalter, wenn das Feld da ist.
            "autoFollowContacts" to p.autoFollowContacts,
        ),
        "keepChoices" to JsonArray(FeedPrefs.KEEP_CHOICES.map(::JsonPrimitive)),
        "policy" to policyName(policy),
    )

    /**
     * Änderung aus [SET_PREFS] auf [old]: nur die genannten Felder; null = `keepDays` ist keine der Wahlmöglichkeiten bzw. ein
     * Schalter ist kein Wahrheitswert (BAD_REQUEST). Was der Computer nicht nennt (etwa „Fotos in hoher Qualität“ vor Stufe 65), bleibt.
     */
    fun prefsChange(request: JsonObject, old: FeedPrefs): FeedPrefs? {
        fun given(field: String) = request[field].let { it != null && it !is JsonNull }
        fun flag(field: String, now: Boolean): Boolean? = if (!given(field)) now else (request[field] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
        val keep = if (!given("keepDays")) old.keepDays else request.int("keepDays")?.takeIf { it in FeedPrefs.KEEP_CHOICES } ?: return null
        return old.copy(
            keepDays = keep,
            autoplayVideos = flag("autoplayVideos", old.autoplayVideos) ?: return null,
            notifyFollowers = flag("notifyFollowers", old.notifyFollowers) ?: return null,
            notifyComments = flag("notifyComments", old.notifyComments) ?: return null,
            notifyReactions = flag("notifyReactions", old.notifyReactions) ?: return null,
            notifyMentions = flag("notifyMentions", old.notifyMentions) ?: return null,
            // Stufe 65; Computer davor nennen das Feld nicht – dann bleibt es.
            hqPhotos = flag("hqPhotos", old.hqPhotos) ?: return null,
            autoFollowContacts = flag("autoFollowContacts", old.autoFollowContacts) ?: return null,
        )
    }

    /** Bekommt der Computer das Ereignis [NOTICE]? Ältere kennen es nicht. */
    fun noticeWanted(remoteApi: Int?): Boolean = (remoteApi ?: 0) >= EXTRAS_API

    /**
     * Hinweis, wie ihn FeedRepository meldet (Notifier.notifyFeed): Art, wer, Name laut Beitrag, Beitrag und Text bzw. Emoji;
     * [others] = so viele weitere haben auf denselben Beitrag reagiert („Anna und 2 weitere haben reagiert“). [itemId] = der
     * Kommentar bzw. Beitrag von [actor], um den es geht (Kommentar, Antwort, Erwähnung) – darauf zielen am Computer die Knöpfe
     * „Gefällt mir“ und „Antworten“ der Benachrichtigung.
     */
    data class Notice(
        val kind: Int, val actor: String, val name: String?, val postAuthor: String?, val postId: String?, val text: String?, val others: Int = 0,
        val itemId: String? = null,
    )

    /** Arten der Hinweise beim Namen (Notifier.FEED_FOLLOW … FEED_REQUEST; „request“ = möchte mir folgen, wartet auf Bestätigung). */
    val NOTICE_KINDS = mapOf(0 to "follow", 1 to "comment", 2 to "answer", 3 to "reaction", 4 to "mention", 5 to "request", 6 to "accepted")

    /** So viel Text eines Kommentars geht im Hinweis mit (wie die Benachrichtigung der App). */
    const val NOTICE_TEXT = 200

    /** Ereignis [NOTICE]; null = unbekannte Art bzw. ungültiges Konto. [face] = Name und Bild von [Notice.actor]. */
    fun noticeJson(n: Notice, face: Face, register: (String) -> String): JsonObject? {
        val kind = NOTICE_KINDS[n.kind] ?: return null
        if (!Feeds.validKey(n.actor)) return null
        val post = n.postId?.takeIf(Feeds::validId)
        val author = n.postAuthor?.takeIf(Feeds::validKey)
        return obj(
            "t" to "event",
            "e" to NOTICE,
            "kind" to kind,
            "key" to n.actor,
            "name" to face.name,
            "avatarId" to face.avatarPath?.let(register),
            "author" to author.takeIf { post != null },
            "post" to post.takeIf { author != null },
            "text" to n.text?.take(NOTICE_TEXT)?.takeIf { kind != "follow" && kind != "request" && kind != "accepted" && it.isNotBlank() },
            "others" to n.others.coerceAtLeast(0),
            "item" to n.itemId?.takeIf { Feeds.validId(it) && post != null && author != null && (kind == "comment" || kind == "answer" || kind == "mention") },
        )
    }

    /** Ist die hochgeladene Datei ein GIF? Nach `mime` bzw. am Kopf der Datei („GIF8“). */
    fun isGif(mime: String?, head: ByteArray): Boolean =
        mime?.substringBefore(';')?.trim()?.equals("image/gif", ignoreCase = true) == true ||
            (head.size >= 4 && head[0] == 'G'.code.toByte() && head[1] == 'I'.code.toByte() && head[2] == 'F'.code.toByte() && head[3] == '8'.code.toByte())

    /** Darf ich [p] bearbeiten? Eigene Beiträge und Kommentare, kein geteiltes Abbild (FeedRepository.edit). */
    fun canEdit(p: FeedPostEntity, myKey: String): Boolean = p.authorKey == myKey && !p.isBoost

    /** Erwähnungen eines Beitrags für den Computer: nur brauchbare Bereiche im Text (wie FeedParts.feedText). */
    fun mentionsJson(p: FeedPostEntity): JsonArray = JsonArray(
        Mentions.clean(Mentions.decode(p.mentions), p.text, Feeds.MAX_MENTIONS).map { obj("id" to it.id, "start" to it.start, "length" to it.length) },
    )

    /**
     * „Wer darf mir folgen“ beim Namen, wie der Computer es nennt → FeedRepository.FOLLOW_EVERYONE, FOLLOW_CONTACTS bzw.
     * FOLLOW_APPROVE („approve“ = jede Anfrage bestätigen; Computer bieten es ab Stufe 63 an, annehmen und ablehnen lässt sich
     * eine Anfrage dort ab Stufe 64, [ANSWER_REQUEST]).
     */
    val POLICIES = mapOf("everyone" to 0, "contacts" to 1, "approve" to 2)

    /** Name der gespeicherten Einstellung; Unbekanntes gilt als „alle“. */
    fun policyName(policy: Int): String = POLICIES.entries.firstOrNull { it.value == policy }?.key ?: "everyone"

    /** Einstellung aus [POLICY]; null = fehlt bzw. unbekannt (BAD_REQUEST). */
    fun policy(request: JsonObject): Int? = request.str("policy")?.let { POLICIES[it] }

    const val PAGE = 30
    const val MAX_PAGE = 100

    /** So viele Hashtags stehen als Filter-Chips über der Zeitleiste (wie ui.feed.FeedTab). */
    const val TOP_TAGS = 12

    /** Bekommt der Computer das Ereignis [EVENT]? Ältere kennen es nicht. */
    fun eventWanted(remoteApi: Int?): Boolean = (remoteApi ?: 0) >= API

    fun action(request: JsonObject): String? = request.str("action")?.takeIf { it in ACTIONS }

    fun limit(request: JsonObject): Int = (request.int("limit") ?: PAGE).coerceIn(1, MAX_PAGE)

    /** Stelle, hinter der die nächste Seite beginnt: Zeit und ID des letzten Beitrags der vorigen. */
    data class Cursor(val at: Long, val id: String)

    fun cursor(request: JsonObject): Cursor? {
        val at = request.long("beforeAt") ?: return null
        return Cursor(at, request.str("beforeId").orEmpty())
    }

    /** Hashtag-Filter der Anfrage: klein, ohne „#“; null = keiner. */
    fun tag(request: JsonObject): String? = request.str("tag")?.trim()?.removePrefix("#")?.lowercase()?.takeIf { it.isNotEmpty() }

    /**
     * Eine Seite aus [posts] (sortiert wie FeedDao.observeTimeline: neueste zuerst, bei gleicher Zeit nach ID): was hinter
     * [cursor] kommt, höchstens [limit] – und ob danach noch etwas folgt.
     */
    fun page(posts: List<FeedPostEntity>, cursor: Cursor?, limit: Int): Pair<List<FeedPostEntity>, Boolean> {
        val rest = if (cursor == null) posts else posts.filter { it.at < cursor.at || (it.at == cursor.at && it.id > cursor.id) }
        return rest.take(limit) to (rest.size > limit)
    }

    /** Beiträge mit dem Hashtag [tag]; null = alle (wie ui.feed.FeedLists.withTag). */
    fun withTag(posts: List<FeedPostEntity>, tag: String?): List<FeedPostEntity> = if (tag == null) posts else posts.filter { tag in Feeds.tags(it.text) }

    /** Verweis auf einen Beitrag aus den Feldern [authorField] und [idField]; null = fehlt bzw. ungültig. */
    fun ref(request: JsonObject, authorField: String = "author", idField: String = "post"): FeedRef? {
        val author = request.str(authorField)?.takeIf(Feeds::validKey) ?: return null
        val id = request.str(idField)?.takeIf(Feeds::validId) ?: return null
        return FeedRef(author, id)
    }

    /** Eingebetteter Verweis `{author, id}` (reply, quote); null = fehlt, [INVALID] = da, aber ungültig. */
    fun nestedRef(request: JsonObject, field: String): FeedRef? = when (val o = request[field]) {
        null, JsonNull -> null
        is JsonObject -> ref(o, "author", "id") ?: INVALID
        else -> INVALID
    }

    /** Platzhalter für einen Verweis, der angegeben, aber unbrauchbar ist (BAD_REQUEST). */
    val INVALID = FeedRef("", "")

    /** Konto aus `key`; null = fehlt bzw. kein MeshUp-Konto. */
    fun key(request: JsonObject): String? = request.str("key")?.takeIf(Feeds::validKey)

    /** Hochgeladene Datei eines neuen Beitrags. */
    data class Upload(val id: String, val size: Long?, val mime: String?)

    /** `uploads` aus [SEND]; null = keine Liste bzw. ein Eintrag ohne `upload` (BAD_REQUEST). Höchstens [Feeds.MAX_IMAGES]. */
    fun uploads(request: JsonObject): List<Upload>? {
        val list = when (val raw = request["uploads"]) {
            null, JsonNull -> return emptyList()
            is JsonArray -> raw
            else -> return null
        }
        val out = list.map { e ->
            val o = e as? JsonObject ?: return null
            Upload(o.str("upload") ?: return null, o.long("size"), o.str("mime"))
        }
        return out.takeIf { it.size <= Feeds.MAX_IMAGES }
    }

    /**
     * Reaktion aus [REACT]: `emoji` fehlt bzw. null = zurücknehmen (Ergebnis null), sonst das geprüfte Emoji ([Feeds.reaction],
     * Unsinn wird zum Herz wie in der App).
     */
    fun reaction(request: JsonObject): String? =
        (request["emoji"] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }?.let(Feeds::reaction)

    /** Name und Bild zu einem Konto – wie ui.feed.FeedLists.person. */
    class Face(val name: String, val avatarPath: String?, val contact: Boolean = false)

    /** Darf ich [p] löschen? Eigene Beiträge und Kommentare – und fremde Kommentare unter einem eigenen Beitrag (entfernen). */
    fun canDelete(p: FeedPostEntity, myKey: String): Boolean = p.authorKey == myKey || (p.isReply && p.replyAuthor == myKey)

    /**
     * Ein Beitrag für den Computer. [face] liefert Name und Bild zu einem Konto (mit dem Namen laut Beitrag als Ausweg),
     * [register] meldet ein Bild für [MEDIA] an und liefert seine Kennung.
     */
    fun postJson(
        p: FeedPostEntity,
        myKey: String,
        face: (key: String, hint: String?) -> Face,
        register: (String) -> String,
        /** Größe der Datei, wenn [FeedPostEntity.fileId] ein GIF ist (MIME image/gif) – sonst null: ein Video. */
        gifSize: Long? = null,
        /** Stufe 64: Das Video liegt am Handy ganz vor (FileEntity.complete bzw. own) – und wie groß es ist (0 = unbekannt). */
        videoReady: Boolean = false,
        videoSize: Long = 0,
        /** Stufe 65: die Dateien der Fotos in hoher Qualität in der Reihenfolge der Fotos (null = zu diesem Foto keine). */
        photoFiles: List<PhotoFile?> = emptyList(),
        /** Stufe 65: Uhr für „Umfrage beendet“. */
        now: Long = System.currentTimeMillis(),
    ): JsonObject {
        val who = face(p.authorKey, p.authorName)
        val gif = p.fileId != null && gifSize != null
        val video = p.fileId != null && !gif
        // Ein GIF zeigt älteren Computern sein erstes Bild als Foto.
        val images = if (video || p.mediaPath == null) emptyList() else listOf(Feeds.Media(p.mediaPath, p.width, p.height)) + if (gif) emptyList() else Feeds.decodeMedia(p.moreMedia)
        return obj(
            "author" to p.authorKey,
            "id" to p.id,
            "name" to who.name,
            "avatarId" to who.avatarPath?.let(register),
            "mine" to (p.authorKey == myKey),
            "at" to p.at,
            "text" to p.text,
            "images" to JsonArray(
                images.take(Feeds.MAX_IMAGES).mapIndexed { i, it ->
                    // Stufe 65: `full` = die Datei in voller Qualität (nie an einem GIF – dessen Datei ist das GIF selbst).
                    val full = photoFiles.getOrNull(i).takeIf { !gif }
                    obj("id" to register(it.path), "w" to it.width, "h" to it.height, "full" to full?.let { f -> obj("ready" to f.ready, "size" to f.size.coerceAtLeast(0)) })
                },
            ),
            "video" to if (video) obj("ms" to p.durationMs, "w" to p.width, "h" to p.height, "thumbId" to p.mediaPath?.let(register), "ready" to videoReady, "size" to videoSize.coerceAtLeast(0)) else null,
            "link" to p.linkUrl?.let { obj("url" to it, "title" to p.linkTitle, "description" to p.linkDescription, "imageId" to p.linkImagePath?.let(register)) },
            "reply" to p.replyId?.let { obj("author" to p.replyAuthor, "id" to it) },
            "quote" to p.quoteId?.let { id -> p.quoteAuthor?.let { obj("author" to it, "id" to id, "name" to face(it, null).name) } },
            "boost" to p.boostId?.let { id ->
                p.boostAuthor?.let { key ->
                    val original = face(key, p.boostName)
                    obj("author" to key, "id" to id, "name" to original.name, "avatarId" to original.avatarPath?.let(register), "contact" to original.contact, "at" to p.boostAt)
                }
            },
            "likes" to p.likes,
            "replies" to p.replies,
            "reactions" to JsonArray(Feeds.decodeReactions(p.reactions).map { (emoji, count) -> obj("emoji" to emoji, "count" to count) }),
            "myReaction" to p.myReaction,
            // Wie die App: teilen lässt sich, was nicht von mir stammt und kein Kommentar ist.
            "canBoost" to (p.targetAuthor != myKey && !p.isReply),
            "canDelete" to canDelete(p, myKey),
            "contact" to who.contact,
            // Stufe 63.
            "gif" to if (gif) obj("w" to p.width, "h" to p.height, "thumbId" to p.mediaPath?.let(register), "size" to gifSize) else null,
            "mentions" to mentionsJson(p),
            "editedAt" to p.editedAt,
            "canEdit" to canEdit(p, myKey),
            // Stufe 64: eigener Text des Teilenden an einem geteilten Beitrag – steht über dem Original.
            "comment" to p.comment?.takeIf { p.isBoost && it.isNotBlank() },
            // Stufe 65: Umfrage (an Kommentaren gibt es keine).
            "poll" to if (p.isReply) null else pollJson(p, now, myKey),
        )
    }

    fun personJson(key: String, myKey: String, face: Face, state: FeedPersonEntity?, contact: Boolean, register: (String) -> String): JsonObject = obj(
        "key" to key,
        "name" to face.name,
        "avatarId" to face.avatarPath?.let(register),
        "mine" to (key == myKey),
        "contact" to contact,
        "following" to (state?.following ?: FeedFollowState.NONE),
        "follower" to (state?.follower == true),
        "muted" to (state?.muted == true),
        // Stufe 64: offene Folge-Anfrage von diesem Konto (Uhr der Anfrage; 0 = keine).
        "requestAt" to (state?.requestAt?.takeIf { !state.follower } ?: 0L),
    )

    fun likerJson(like: FeedLikeEntity, face: Face, register: (String) -> String): JsonObject =
        obj("key" to like.likerKey, "name" to face.name, "avatarId" to face.avatarPath?.let(register), "emoji" to like.emoji, "at" to like.at)

    /**
     * Datei-Verweis `feed: "<author>/<id>"` an „fileInfo“, „fileChunk“ und „download“: das Video bzw. GIF eines Beitrags – mit
     * `photo` (Stufe 65, [photoIndex]) eins seiner Fotos in hoher Qualität.
     */
    fun fileRef(value: String?): FeedRef? {
        val parts = value?.split('/') ?: return null
        if (parts.size != 2 || !Feeds.validKey(parts[0]) || !Feeds.validId(parts[1])) return null
        return FeedRef(parts[0], parts[1])
    }

    /** Ereignis [EVENT]: [new] = neue fremde Beiträge seit dem letzten Blick in den Feed. */
    fun event(new: Int): JsonObject = obj("t" to "event", "e" to EVENT, "new" to new)
}
