package eu.threedns.meshup.data

import android.net.Uri
import android.util.Log
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.data.db.FeedLikeEntity
import eu.threedns.meshup.data.db.FeedPersonEntity
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.data.db.FeedScheduledEntity
import eu.threedns.meshup.data.db.FeedVoteEntity
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.GifMedia
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.MediaPreparation
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.PreparationCancelledException
import eu.threedns.meshup.files.PreparationProgress
import eu.threedns.meshup.files.VideoPresets
import eu.threedns.meshup.files.VideoTrim
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FeedAuthor
import eu.threedns.meshup.mesh.protocol.FeedBoost
import eu.threedns.meshup.mesh.protocol.FeedImage
import eu.threedns.meshup.mesh.protocol.FeedPoll
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.FeedReactionCount
import eu.threedns.meshup.mesh.protocol.FeedSignature
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
import eu.threedns.meshup.util.RateLimit
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.net.LinkPreviewFetcher
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.net.LinkPreviewImages
import eu.threedns.meshup.net.firstUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Feed (docs/feeds.md): eigene Beiträge an alle, die mir folgen, und die Beiträge derer, denen ich folge – ohne Server, über
 * dieselben versiegelten Umschläge wie Nachrichten und Status. Regeln ohne Datenbank in [Feeds].
 *
 * - **Folgen:** [follow] schickt [Payload.FeedFollow] an das Konto; dessen Hauptgerät merkt sich den Follower, bestätigt
 *   ([Payload.FeedFollowed]) und liefert die letzten Beiträge nach. Folgen darf jeder, der nicht blockiert ist.
 * - **Beiträge** gehen an alle Follower und – als eigene – an die anderen eigenen Geräte (Abgleich).
 * - **Kommentare** sind Beiträge mit [Payload.FeedPost.reply]: an die eigenen Follower und an den Verfasser des Beitrags; der
 *   reicht sie an seine Follower weiter, damit alle dieselbe Unterhaltung sehen.
 * - **Herzen** gehen nur an den Verfasser; er verteilt die Zahlen ([Payload.FeedStats]), nicht die Namen.
 * - **Umfragen** ([Payload.FeedPost.poll]) ebenso: Die Stimme ([Payload.FeedVote]) geht nur an den Verfasser, er zählt und
 *   verteilt die Zahlen je Antwort.
 * - **Fotos in hoher Qualität** ([FeedPrefs.hqPhotos]): im Umschlag Vorschauen, die Fotos selbst als P2P-Dateien wie Videos.
 * - **Geplante Beiträge** postet derselbe Wecker wie geplante Nachrichten ([ScheduledMessages], [ScheduledExtra]).
 */
class FeedRepository(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val identities: Identities,
    private val outbox: Outbox,
    private val media: MediaFiles,
    private val scope: CoroutineScope,
    private val compressor: MediaCompressor,
    /** Videos umwandeln unter dem Vordergrunddienst, mit Fortschritt und „Abbrechen“ – wie beim Status. */
    private val prep: MediaPreparation,
    private val transfers: () -> FileTransfers,
    /** Hinweis an den Nutzer (Notifier.notifyFeed): Art, wer, Name laut Beitrag, Beitrag (Konto, ID) und Text bzw. Emoji. */
    /** Die eigene signierte Geräteliste (Zweitgerät) und widerrufene Geräte – für die Signaturen (data.FeedAuth). */
    private val ownList: () -> SignedDeviceList? = { null },
    private val isRevokedDevice: (String) -> Boolean = { false },
    /** [itemId]: der Kommentar bzw. Beitrag von [actor], um den es geht – darauf antworten und reagieren die Knöpfe der Benachrichtigung. */
    private val notify: suspend (kind: Int, actor: String, name: String?, postAuthor: String?, postId: String?, text: String?, others: Int, itemId: String?) -> Unit = { _, _, _, _, _, _, _, _ -> },
) {
    private val feed = db.feed()
    private val contacts = db.contacts()
    val myKey: String = identities.mainKey

    /** Folgen, Herzen und Zählen nacheinander (Handy und Abgleich können gleichzeitig ändern). */
    private val lock = Mutex()

    /** Ausstehende Stände eigener Beiträge an die Follower (gebündelt, [STATS_DELAY_MS]). */
    private val pendingStats = ConcurrentHashMap<String, Job>()

    /** Nachliefern und Hinweise beim Folgen bzw. weitergereichte Kommentare je Konto. */
    private val welcomes = RateLimit(Feeds.WELCOMES_PER_HOUR, 3600_000L)
    private val relays = RateLimit(Feeds.RELAYS_PER_HOUR, 3600_000L)

    private val seenFile = media.stateFile("feed-seen")

    /** Bis wann der Feed angesehen wurde (Empfangszeit) – für den Punkt am Reiter. */
    private val seenAt = MutableStateFlow(runCatching { seenFile.readText().trim().toLong() }.getOrDefault(0L))

    fun observeTimeline(limit: Int = TIMELINE_LIMIT): Flow<List<FeedPostEntity>> = feed.observeTimeline(limit)

    fun observeByAuthor(author: String, limit: Int = TIMELINE_LIMIT): Flow<List<FeedPostEntity>> = feed.observeByAuthor(author, limit)

    fun observePost(author: String, id: String): Flow<FeedPostEntity?> = feed.observe(author, id)

    fun observeReplies(author: String, id: String): Flow<List<FeedPostEntity>> = feed.observeReplies(author, id)

    fun observePeople(): Flow<List<FeedPersonEntity>> = feed.observePeople()

    /** Wer auf meinen Beitrag [id] reagiert hat, samt Emoji. */
    fun observeLikers(id: String): Flow<List<FeedLikeEntity>> = feed.observeLikers(id)

    /** Zahl der fremden Beiträge, die seit dem letzten Blick in den Feed kamen. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeNew(): Flow<Int> = seenAt.flatMapLatest { feed.observeNewSince(myKey, it) }

    fun markSeen() {
        val now = System.currentTimeMillis()
        val before = seenAt.value
        seenAt.value = now
        scope.launch(Dispatchers.IO) {
            runCatching { seenFile.writeText(now.toString()) }
            // Auch auf den anderen eigenen Geräten angesehen – höchstens einmal je Minute, nicht bei jedem neuen Beitrag im Bild.
            if (now - before > SEEN_SYNC_MS) syncOwn(myKey, Payload.FeedOwn(seenAt = now))
        }
    }

    private val prefsFile = media.stateFile("feed-settings")
    private val _prefs = MutableStateFlow(FeedPrefs.decode(runCatching { prefsFile.readText() }.getOrNull()))

    /** Einstellungen des Feeds auf diesem Gerät (Aufbewahrung, Videos, Benachrichtigungen). */
    val prefs: kotlinx.coroutines.flow.StateFlow<FeedPrefs> = _prefs

    fun setPrefs(change: (FeedPrefs) -> FeedPrefs) {
        val next = change(_prefs.value)
        _prefs.value = next
        scope.launch(Dispatchers.IO) { runCatching { prefsFile.writeText(next.encode()) } }
    }

    /** Zeitleiste mit Filter: [tag] = Hashtag (klein, ohne „#“), [query] = Suchtext; beides null = alles. */
    fun observeFiltered(tag: String?, query: String?, limit: Int): Flow<List<FeedPostEntity>> =
        feed.observeFiltered(tag?.let { "% $it %" }, query?.takeIf { it.isNotBlank() }?.let { Feeds.likePattern(it) }, limit)

    /** Die häufigsten Hashtags der neuesten Beiträge (Chips über der Zeitleiste). */
    fun observeTopTags(limit: Int = 12): Flow<List<String>> = feed.observeTaggedTexts().map { Feeds.topTags(it, limit) }

    /** Einmal nach dem Update: Hashtags der schon vorhandenen Beiträge eintragen. */
    suspend fun backfillTags() {
        feed.untagged().forEach { feed.setTags(it.authorKey, it.id, Feeds.encodeTags(Feeds.tags(it.text)) ?: "") }
    }

    /**
     * [key] wurde blockiert: Er folgt mir nicht mehr, ich ihm nicht mehr, und seine Beiträge und Kommentare verschwinden hier
     * (er erfährt es nicht; neue Anfragen und Kommentare von ihm werden ohnehin verworfen).
     */
    suspend fun onBlocked(key: String) {
        if (!Feeds.validKey(key)) return
        val under = feed.commentsBy(key, myKey)
        lock.withLock {
            val old = feed.person(key) ?: return@withLock
            val now = System.currentTimeMillis()
            feed.upsertPerson(
                old.copy(
                    follower = false, followerAt = Feeds.nextAt(old.followerAt, now), following = FeedFollowState.NONE,
                    followingAt = Feeds.nextAt(old.followingAt, now),
                ),
            )
        }
        remove(feed.allByAuthor(key) + feed.allVia(key))
        under.mapNotNull { it.replyId }.distinct().forEach { recount(it) }
    }

    private val draftFile = media.stateFile("feed-draft")

    /** Angefangener neuer Beitrag (nur Text) – bleibt, bis er gepostet oder geleert wird. */
    fun draft(): String = runCatching { draftFile.readText() }.getOrDefault("")

    fun saveDraft(text: String) {
        scope.launch(Dispatchers.IO) { runCatching { if (text.isBlank()) draftFile.delete() else draftFile.writeText(text.take(Feeds.MAX_TEXT)) } }
    }

    // ---------------------------------------------------------------- Geplante Beiträge

    /** Geplante Beiträge, die gerade gepostet werden – ihre Zeile bleibt bis zum Ende stehen ([startScheduled]). */
    private val postingScheduled: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val postingJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()

    /** Was der Wecker der geplanten Nachrichten für den Feed mit erledigt ([ScheduledMessages.extra]). */
    private val scheduledExtra = object : ScheduledExtra {
        // Nie eine leere Liste in „NOT IN“: ein Eintrag, den es nicht gibt.
        override suspend fun next(): Long? = feed.nextScheduled(postingScheduled.toList().ifEmpty { listOf("") }, FeedSchedule.MAX_ATTEMPTS)

        override suspend fun sendDue(now: Long): Int = feed.dueScheduled(now, FeedSchedule.MAX_ATTEMPTS).count { startScheduled(it) }

        override suspend fun awaitSending() {
            postingJobs.toList().joinAll()
        }

        override suspend fun ids(): Set<String> = feed.scheduledIds().toHashSet()
    }

    /**
     * Wecker und Kopien der geplanten Nachrichten: Derselbe Mechanismus postet die geplanten Beiträge – zum Zeitpunkt, auch
     * wenn die App nicht läuft, und nach einem Neustart des Geräts (BootReceiver). Setzt der AppContainer.
     */
    var planner: ScheduledMessages? = null
        set(value) {
            field = value
            value?.extra = scheduledExtra
        }

    /** Geplante Beiträge, der nächste zuerst – ohne die, die gerade gepostet werden. */
    val scheduled: Flow<List<FeedScheduledEntity>> = feed.observeScheduled().map { list -> list.filter { it.id !in postingScheduled } }

    /** Vorschaubild des ersten Fotos bzw. des Videos eines geplanten Beitrags (Pfad) oder null. */
    fun scheduledThumb(id: String): String? = planner?.files?.thumbOf(id)?.takeIf { it.isFile }?.absolutePath

    /**
     * Beitrag für [at] planen: Text, dazu bis zu [Feeds.MAX_IMAGES] Fotos oder ein Video bzw. GIF ([video], [gif], [clip]) und
     * auf Wunsch eine Umfrage ([pollOptions], Laufzeit [pollDays] Tage ab dem Posten, 0 = ohne Ende). Fotos und Video kommen
     * als Kopie in den App-Speicher ([ScheduledFiles]) – die Quelle darf bis dahin weg sein. Liefert die ID oder null (nichts
     * zu posten, Zeitpunkt ungültig); wirft, wenn sich eine Quelle nicht kopieren lässt. [replaces]: Bearbeiten – der geplante
     * Beitrag mit dieser ID fällt weg, sobald der neue steht (wird er gerade gepostet, bleibt alles, wie es ist: null).
     */
    suspend fun schedule(
        text: String,
        at: Long,
        images: List<Uri> = emptyList(),
        video: Uri? = null,
        gif: Boolean = false,
        clip: ClipRange? = null,
        mentions: List<Mention> = emptyList(),
        pollOptions: List<String> = emptyList(),
        pollDays: Int = 0,
        pollMulti: Boolean = false,
        replaces: String? = null,
    ): String? {
        if (replaces != null && (replaces in postingScheduled || feed.scheduled(replaces) == null)) return null
        val (body, spans) = Mentions.trimmed(text, mentions, Feeds.MAX_TEXT)
        val picked = if (video != null) emptyList() else images.take(Feeds.MAX_IMAGES)
        val options = pollOptions.map { it.trim() }.filter { it.isNotEmpty() }
        if (!FeedSchedule.valid(body, picked.size, video != null, options, at, System.currentTimeMillis())) return null
        val id = UUID.randomUUID().toString()
        val sources = picked.map { ScheduledFiles.Source(it, ScheduledMedia.IMAGE) } +
            listOfNotNull(video?.let { ScheduledFiles.Source(it, if (gif) ScheduledMedia.IMAGE else ScheduledMedia.VIDEO) })
        val files = planner?.files
        if (sources.isNotEmpty() && files == null) return null
        val parts = if (files == null || sources.isEmpty()) emptyList() else files.copyIn(id, sources)
        val content = FeedSchedule.Content(
            images = if (video == null) parts.map { it.file } else emptyList(),
            video = if (video != null) parts.firstOrNull()?.file else null,
            gif = gif && video != null,
            clipStartMs = clip?.startMs.takeIf { video != null && !gif },
            clipEndMs = clip?.endMs.takeIf { video != null && !gif },
            pollOptions = options,
            pollDays = pollDays.coerceIn(0, 30),
            pollMulti = pollMulti && options.isNotEmpty(),
            mentions = Mentions.encode(spans),
        )
        try {
            feed.upsertScheduled(FeedScheduledEntity(id, at, System.currentTimeMillis(), body, FeedSchedule.encode(content)))
        } catch (e: Exception) {
            files?.delete(id)
            throw e
        }
        // Bearbeitet: der alte fällt weg – außer er ging inzwischen raus (dann gilt der, und der neue wird nichts).
        if (replaces != null) {
            if (replaces in postingScheduled || feed.scheduled(replaces) == null) {
                feed.deleteScheduled(id)
                files?.delete(id)
                planner?.arm()
                return null
            }
            feed.deleteScheduled(replaces)
            files?.delete(replaces)
        }
        planner?.arm()
        return id
    }

    /**
     * Geplanten Beitrag [id] an Ort und Stelle ändern (Bearbeiten am Computer, desktop.DesktopFeeds.EDIT_SCHEDULED): Text,
     * Erwähnungen, Umfrage und Zeitpunkt. Die Kopien der Fotos bzw. des Videos bleiben samt Ausschnitt, wo sie sind
     * ([keepMedia]) – oder fallen weg; neue Medien gehen über [schedule] mit `replaces`. Die Versuche zählen danach neu (ein
     * „Nicht gepostet“ ist wieder geplant). false: Es gibt ihn nicht (mehr), er wird gerade gepostet – dann bleibt alles,
     * wie es ist – oder so lässt er sich nicht planen (nichts zu posten, Zeitpunkt ungültig).
     */
    suspend fun updateScheduled(
        id: String,
        text: String,
        at: Long,
        mentions: List<Mention> = emptyList(),
        pollOptions: List<String> = emptyList(),
        pollDays: Int = 0,
        pollMulti: Boolean = false,
        keepMedia: Boolean = true,
    ): Boolean {
        if (id in postingScheduled) return false
        val item = feed.scheduled(id) ?: return false
        val old = FeedSchedule.decode(item.content)
        val (body, spans) = Mentions.trimmed(text, mentions, Feeds.MAX_TEXT)
        val options = pollOptions.map { it.trim() }.filter { it.isNotEmpty() }
        val content = FeedSchedule.edited(old, keepMedia, options, pollDays, pollMulti, Mentions.encode(spans))
        if (!FeedSchedule.valid(body, content.images.size, content.video != null, options, at, System.currentTimeMillis())) return false
        // Was gerade rausgeht, wird nicht geändert (und seine Kopien bleiben, bis es gepostet ist).
        if (id in postingScheduled || feed.updateScheduled(id, at, body, FeedSchedule.encode(content)) == 0) return false
        if (id in postingScheduled) return false
        if (old.hasMedia && !content.hasMedia) planner?.files?.delete(id)
        planner?.arm()
        return true
    }

    /** Ein geplanter Beitrag zum Bearbeiten: was geplant ist, die Kopien der Fotos bzw. des Videos als Datei-URIs. */
    data class ScheduledDraft(
        val text: String,
        val at: Long,
        val images: List<Uri>,
        val video: Uri?,
        val content: FeedSchedule.Content,
    )

    /** Geplanten Beitrag [id] zum Bearbeiten laden; null, wenn es ihn nicht mehr gibt oder er gerade gepostet wird. */
    suspend fun scheduledDraft(id: String): ScheduledDraft? {
        if (id in postingScheduled) return null
        val item = feed.scheduled(id) ?: return null
        val content = FeedSchedule.decode(item.content)
        val dir = planner?.files?.dirOf(id)
        fun uri(name: String): Uri? = dir?.let { File(it, name) }?.takeIf { it.isFile }?.let(Uri::fromFile)
        return ScheduledDraft(item.text, item.sendAt, content.images.mapNotNull(::uri), content.video?.let(::uri), content)
    }

    /** Geplanten Beitrag löschen samt seinen Kopien – nicht mehr, wenn er gerade gepostet wird. */
    suspend fun cancelScheduled(id: String) {
        if (id in postingScheduled) return
        feed.deleteScheduled(id)
        planner?.files?.delete(id)
        planner?.arm()
    }

    /** Geplanten Beitrag sofort posten („Jetzt posten“) – auch einen, der von selbst nicht mehr versucht wird. Liefert, ob begonnen. */
    suspend fun postScheduledNow(id: String): Boolean {
        val item = feed.scheduled(id) ?: return false
        val started = startScheduled(item)
        planner?.arm()
        return started
    }

    /**
     * Posten anstoßen – nur einmal je Beitrag ([postingScheduled]). Die Zeile bleibt stehen, bis der Beitrag gepostet ist: Endet
     * der Prozess mittendrin (ein Video braucht Minuten), ist er beim nächsten Start noch da; der Versuch wird vorher gezählt.
     */
    private suspend fun startScheduled(item: FeedScheduledEntity): Boolean {
        if (!postingScheduled.add(item.id)) return false
        if (runCatching { feed.setScheduledAttempts(item.id, item.attempts + 1) }.getOrDefault(0) == 0) {
            postingScheduled -= item.id
            return false
        }
        // Ohne Medien gleich hier: Der Wecker (und der BootReceiver) wartet darauf, bevor Android die App wieder einfriert.
        if (!FeedSchedule.decode(item.content).hasMedia) {
            finishScheduled(item)
            return true
        }
        // Fotos verkleinern und Videos umwandeln dauert: im Hintergrund weiter ([ScheduledExtra.awaitSending]; Videos unter
        // dem Vordergrunddienst des Vorbereitens).
        val job = scope.launch { finishScheduled(item) }
        postingJobs += job
        job.invokeOnCompletion {
            postingJobs -= job
            // Auch wenn der Job nie lief (Scope schon beendet): Merker freigeben, die Zeile bleibt dann fällig.
            postingScheduled -= item.id
        }
        return true
    }

    private suspend fun finishScheduled(item: FeedScheduledEntity) {
        try {
            postScheduled(item)
        } finally {
            withContext(NonCancellable) {
                postingScheduled -= item.id
                // Blieb die Zeile stehen (Fehler), zeigt die Liste sie wieder – die Abfrage meldet sich nur bei einer Änderung.
                runCatching { feed.touchScheduled(item.id) }
                runCatching { planner?.arm() }
                planner?.onSent?.invoke()
            }
        }
    }

    /** Einen geplanten Beitrag posten, wie er sofort gepostet würde; danach sind Zeile und Kopien weg. */
    private suspend fun postScheduled(item: FeedScheduledEntity) {
        val content = FeedSchedule.decode(item.content)
        val files = planner?.files
        fun copy(name: String): Uri? =
            files?.dirOf(item.id)?.takeIf { '/' !in name && !name.startsWith(".") }?.let { File(it, name) }?.takeIf { it.isFile }?.let { Uri.fromFile(it) }
        try {
            val poll = if (content.hasPoll) Feeds.newPoll(content.pollOptions, content.pollDays, System.currentTimeMillis(), content.pollMulti) else null
            val mentions = Mentions.decode(content.mentions)
            val video = content.video?.let { copy(it) }
            // Fehlt die Kopie (etwa ein Backup ohne Medien wiederhergestellt), geht, was noch da ist.
            when {
                video != null && content.gif -> postGif(item.text, video, mentions = mentions, poll = poll)
                video != null -> postVideo(item.text, video, clip = content.clip, mentions = mentions, poll = poll)
                else -> post(item.text, content.images.mapNotNull { copy(it) }, mentions = mentions, poll = poll)
            }
        } catch (e: PreparationCancelledException) {
            // „Abbrechen“ in der Benachrichtigung: nicht von selbst erneut – er bleibt mit „Jetzt posten“ in der Liste.
            Log.i(TAG, "Geplanter Beitrag abgebrochen")
            runCatching { feed.setScheduledAttempts(item.id, FeedSchedule.MAX_ATTEMPTS) }
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Geplanter Beitrag nicht gepostet (Versuch ${item.attempts + 1})", e)
            return
        }
        withContext(NonCancellable) {
            runCatching { feed.deleteScheduled(item.id) }.onFailure { Log.w(TAG, "Geplanter Beitrag nicht ausgetragen", it) }
            files?.delete(item.id)
        }
    }

    init {
        // Frühere Ablage (Datei „feed-scheduled“, nur Text) einmal in die Tabelle übernehmen.
        scope.launch(Dispatchers.IO) {
            val file = media.stateFile("feed-scheduled")
            if (!file.isFile) return@launch
            runCatching {
                val now = System.currentTimeMillis()
                FeedSchedule.decodeLegacy(file.readText()).forEach { feed.upsertScheduled(FeedScheduledEntity(it.id, it.at, now, it.text.take(Feeds.MAX_TEXT))) }
                file.delete()
                planner?.arm()
            }.onFailure { Log.w(TAG, "Geplante Beiträge nicht übernommen", it) }
        }
    }

    private val policyFile = media.stateFile("feed-follow-policy")
    private val _followPolicy = MutableStateFlow(runCatching { policyFile.readText().trim().toInt() }.getOrDefault(FOLLOW_EVERYONE))

    /** Wer mir folgen darf: [FOLLOW_EVERYONE] (alle, die nicht blockiert sind) oder [FOLLOW_CONTACTS] (nur gespeicherte Kontakte). */
    val followPolicy: kotlinx.coroutines.flow.StateFlow<Int> = _followPolicy

    /** Gilt für neue Anfragen; wer schon folgt, bleibt (einzeln entfernen unter Personen → Follower). */
    fun setFollowPolicy(policy: Int) {
        _followPolicy.value = policy
        scope.launch(Dispatchers.IO) { runCatching { policyFile.writeText(policy.toString()) } }
    }

    /**
     * Aufräumen (einmal am Tag): fremde Beiträge, die länger als [KEEP_MS] hier liegen, samt Medien. Eigene Beiträge und die
     * Kommentare darunter bleiben, bis man sie löscht.
     */
    suspend fun cleanup(now: Long = System.currentTimeMillis()) {
        runCatching { backfillTags() }
        val days = _prefs.value.keepDays
        if (days <= 0) return
        val old = feed.oldForeign(myKey, now - days * 24L * 3600_000)
        if (old.isEmpty()) return
        remove(old, clearShared = false)
        Log.i(TAG, "${old.size} alte Beiträge aufgeräumt")
    }

    suspend fun get(author: String, id: String): FeedPostEntity? = feed.get(author, id)

    /** Der Beitrag selbst oder – liegt er hier nicht – ein Abbild, mit dem ihn jemand geteilt hat. */
    suspend fun resolve(author: String, id: String): FeedPostEntity? = feed.get(author, id) ?: feed.anyBoostOf(author, id)

    /**
     * „Speicher verwalten“ (storage.StorageUsage): die Beiträge anderer, an denen Medien hängen (Fotos, Video oder GIF,
     * Linkbild), samt diesen Dateien von diesem Gerät entfernen – nur hier, niemand erfährt es, und sie kommen nicht von selbst
     * wieder. Eigene Beiträge (auch geteilte Abbilder), die Kommentare unter eigenen Beiträgen und Beiträge ohne Medien bleiben;
     * ein Video geht erst, wenn kein verbliebener Beitrag es mehr zeigt. Liefert die Zahl der entfernten Beiträge.
     */
    suspend fun deleteForeignMedia(): Int {
        val posts = db.storage().foreignFeedPostsWithMedia(myKey)
        if (posts.isEmpty()) return 0
        remove(posts, clearShared = false)
        Log.i(TAG, "${posts.size} Beiträge anderer mit Medien von diesem Gerät entfernt")
        return posts.size
    }

    // ---------------------------------------------------------------- Posten

    /**
     * Neuer eigener Beitrag bzw. – mit [reply] – ein Kommentar. [images]: bis zu [Feeds.MAX_IMAGES] Fotos (verkleinert, bis alle
     * zusammen in einen Umschlag passen). [link]: die fertige Linkvorschau aus dem Editor; sonst wird sie hier geladen. Liefert
     * die ID oder null (nichts zu posten).
     */
    suspend fun post(
        text: String?,
        images: List<Uri> = emptyList(),
        link: LinkPreviewInfo? = null,
        reply: FeedRef? = null,
        quote: FeedRef? = null,
        /** Erwähnungen im [text] (Bereiche im ungekürzten Text); erwähnt bleibt nur, wer mir folgt – die anderen bleiben Text. */
        mentions: List<Mention> = emptyList(),
        /** Umfrage am Beitrag ([Feeds.newPoll]); die Frage ist der [text] – ohne Text und an Kommentaren gibt es keine. */
        poll: FeedPoll? = null,
        /**
         * Fotos als eigene Dateien in hoher Qualität (P2P wie Videos), im Umschlag nur je eine Vorschau; Vorgabe: die
         * Einstellung „Fotos in hoher Qualität“ ([FeedPrefs.hqPhotos]).
         */
        highQuality: Boolean = prefs.value.hqPhotos,
    ): String? {
        // [quote]: Antwort auf diesen Kommentar – nur unter einem Beitrag.
        val answered = quote.takeIf { reply != null }
        val (trimmed, spans) = Mentions.trimmed(text.orEmpty(), mentions, Feeds.MAX_TEXT)
        val body = trimmed.ifBlank { null }
        val audience = followers().toSet()
        val mentioned = if (body == null) emptyList() else Mentions.clean(spans.filter { it.id != Mention.ALL && it.id in audience }, body, Feeds.MAX_MENTIONS)
        val picked = images.take(Feeds.MAX_IMAGES)
        // Hohe Qualität: Im Umschlag reist je Foto nur eine kleine Vorschau, das Foto selbst als Datei ([preparePhotos]).
        val hq = highQuality && picked.isNotEmpty()
        val limit = if (hq) Feeds.PREVIEW_LIMIT else Feeds.imageLimit(picked.size)
        val encoded = withContext(Dispatchers.Default) {
            picked.map { uri -> media.encodeForMessage(uri, if (hq) MediaQuality.LOW else MediaQuality.MEDIUM, fits = { it.bytes.size <= limit }) }
        }
        if (body == null && encoded.isEmpty()) return null
        val question = pollFor(poll, body, reply)
        val preview = linkFor(body, link)
        val id = UUID.randomUUID().toString()
        val offers = if (hq) preparePhotos(id, picked) else emptyList()
        val now = System.currentTimeMillis()
        val first = encoded.firstOrNull()
        val more = encoded.drop(1)
        val auth = signOwn(FeedAuth.message(myKey, id, now, body, encoded.map { it.bytes }, null, reply, answered, question, offers))
        val entity = FeedPostEntity(
            authorKey = myKey,
            id = id,
            at = now,
            receivedAt = now,
            sentAt = now,
            auth = FeedAuth.encode(auth),
            text = body,
            mediaPath = first?.let { media.saveMessageImage(fileName(myKey, id), it.bytes) },
            width = first?.width ?: 0,
            height = first?.height ?: 0,
            moreMedia = saveMore(myKey, id, more.map { FeedImage(it.bytes, it.width, it.height) }),
            linkUrl = preview?.url,
            linkTitle = preview?.title,
            linkDescription = preview?.description,
            linkImagePath = preview?.image?.let { media.saveLinkImage(fileName(myKey, id), it) },
            replyAuthor = reply?.author,
            replyId = reply?.id,
            quoteAuthor = answered?.author,
            quoteId = answered?.id,
            mentions = Mentions.encode(mentioned),
            tags = Feeds.encodeTags(Feeds.tags(body)),
            pollOptions = Feeds.encodeOptions(question?.options.orEmpty()),
            pollEndsAt = question?.endsAt ?: 0,
            pollMulti = question?.multi == true,
            photoFiles = Feeds.encodeFiles(offers.map { it.fileId.toHex() }),
        )
        feed.insert(entity)
        val payload = Payload.FeedPost(
            id, now, body, image = first?.bytes, width = entity.width, height = entity.height, link = preview, reply = reply,
            images = more.map { FeedImage(it.bytes, it.width, it.height) }, quote = answered, auth = auth, mentions = mentioned,
            poll = question, photos = offers,
        )
        distribute(id, payload, extra = listOfNotNull(reply?.author), wake = noticed(reply, answered, mentioned))
        if (reply != null) commented(reply)
        return id
    }

    /**
     * Neuer eigener Beitrag bzw. Kommentar mit einem Video: umgewandelt wie ein Videostatus (mittlere Qualität, der Ton behält
     * seine kbit/s, höchstens [Feeds.MAX_VIDEO_MS] – ein längeres wird auf den Anfang gekürzt) und als P2P-Datei angeboten.
     * Liefert die ID oder null (Video nicht lesbar).
     */
    suspend fun postVideo(
        text: String?,
        uri: Uri,
        reply: FeedRef? = null,
        quote: FeedRef? = null,
        clip: ClipRange? = null,
        mentions: List<Mention> = emptyList(),
        /** Umfrage am Beitrag (wie bei [post]). */
        poll: FeedPoll? = null,
    ): String? = prep.item(PreparationProgress.Kind.VIDEO, null) { report ->
        prepareVideo(text, uri, reply, quote.takeIf { reply != null }, clip, mentions, poll, report)
    }

    /** Die Umfrage, wie sie mitgeht: nur brauchbar ([Feeds.validPoll]), nur mit Frage ([body]) und nicht an einem Kommentar. */
    private fun pollFor(poll: FeedPoll?, body: String?, reply: FeedRef?): FeedPoll? = Feeds.validPoll(poll).takeIf { body != null && reply == null }

    /**
     * „Fotos in hoher Qualität“: jedes Foto wie „Hoch“ im Chat (2560 px, MediaFiles.encodeForMessage) als P2P-Datei anbieten –
     * in der Reihenfolge der Fotos. Scheitert eins, bleibt von den anderen nichts liegen.
     */
    private suspend fun preparePhotos(id: String, uris: List<Uri>): List<FileOffer> {
        val done = ArrayList<FileOffer>()
        try {
            uris.forEachIndexed { i, uri ->
                val full = withContext(Dispatchers.Default) { media.encodeForMessage(uri, MediaQuality.HIGH) }
                done += transfers()
                    .prepareOutgoing(full.bytes.inputStream(), "Feed_${id.take(8)}_${i + 1}.jpg", "image/jpeg", full.bytes.size.toLong(), Feeds.envelopeTag(id))
                    .copy(width = full.width, height = full.height)
            }
        } catch (e: Throwable) {
            withContext(NonCancellable) { done.forEach { offer -> runCatching { transfers().delete(offer.fileId.toHex()) } } }
            throw e
        }
        return done
    }

    /** Text und Erwähnungen eines neuen eigenen Beitrags: gekürzt, erwähnt bleibt nur, wer mir folgt. */
    private suspend fun textAndMentions(text: String?, mentions: List<Mention>): Pair<String?, List<Mention>> {
        val (trimmed, spans) = Mentions.trimmed(text.orEmpty(), mentions, Feeds.MAX_TEXT)
        val body = trimmed.ifBlank { null } ?: return null to emptyList()
        val audience = followers().toSet()
        return body to Mentions.clean(spans.filter { it.id != Mention.ALL && it.id in audience }, body, Feeds.MAX_MENTIONS)
    }

    /**
     * Neuer eigener Beitrag bzw. Kommentar mit einem GIF: die Datei unverändert als P2P-Datei (bis [GifMedia.MAX_ANIMATED_BYTES]),
     * mit dem ersten Bild als Vorschau – sie läuft bei den Empfängern in Schleife wie im Chat. Ist [uri] gar keine Animation
     * (oder zu groß), geht sie als gewöhnliches Foto.
     */
    suspend fun postGif(
        text: String?,
        uri: Uri,
        reply: FeedRef? = null,
        quote: FeedRef? = null,
        mentions: List<Mention> = emptyList(),
        /** Umfrage am Beitrag (wie bei [post]). */
        poll: FeedPoll? = null,
    ): String? {
        val bytes = withContext(Dispatchers.IO) { media.readBytes(uri, GifMedia.MAX_ANIMATED_BYTES) }
        if (bytes == null || !GifMedia.looksAnimated(bytes.copyOf(minOf(bytes.size, 64)))) {
            return post(text, listOf(uri), reply = reply, quote = quote, mentions = mentions, poll = poll)
        }
        val answered = quote.takeIf { reply != null }
        val id = UUID.randomUUID().toString()
        val thumb = withContext(Dispatchers.IO) { compressor.thumbnail(uri, GifMedia.MIME) }
        val offer = transfers().prepareOutgoing(bytes.inputStream(), "Feed_$id.gif", GifMedia.MIME, bytes.size.toLong(), Feeds.envelopeTag(id)) { }
            .copy(thumbnail = thumb?.first, width = thumb?.second?.first ?: 0, height = thumb?.second?.second ?: 0)
        val (body, mentioned) = textAndMentions(text, mentions)
        val preview = linkFor(body, null)
        val question = pollFor(poll, body, reply)
        val now = System.currentTimeMillis()
        val auth = signOwn(FeedAuth.message(myKey, id, now, body, emptyList(), offer, reply, answered, question))
        feed.insert(
            FeedPostEntity(
                authorKey = myKey,
                id = id,
                at = now,
                receivedAt = now,
                sentAt = now,
                auth = FeedAuth.encode(auth),
                text = body,
                mediaPath = thumb?.first?.let { media.saveThumbnail(fileName(myKey, id), it) },
                width = offer.width,
                height = offer.height,
                fileId = offer.fileId.toHex(),
                linkUrl = preview?.url,
                linkTitle = preview?.title,
                linkDescription = preview?.description,
                linkImagePath = preview?.image?.let { media.saveLinkImage(fileName(myKey, id), it) },
                replyAuthor = reply?.author,
                replyId = reply?.id,
                quoteAuthor = answered?.author,
                quoteId = answered?.id,
                mentions = Mentions.encode(mentioned),
                tags = Feeds.encodeTags(Feeds.tags(body)),
                pollOptions = Feeds.encodeOptions(question?.options.orEmpty()),
                pollEndsAt = question?.endsAt ?: 0,
                pollMulti = question?.multi == true,
            ),
        )
        distribute(
            id, Payload.FeedPost(id, now, body, link = preview, reply = reply, file = offer, quote = answered, auth = auth, mentions = mentioned, poll = question),
            extra = listOfNotNull(reply?.author), wake = noticed(reply, answered, mentioned),
        )
        if (reply != null) commented(reply)
        return id
    }

    private suspend fun prepareVideo(
        text: String?,
        uri: Uri,
        reply: FeedRef?,
        quote: FeedRef?,
        requested: ClipRange?,
        mentions: List<Mention>,
        poll: FeedPoll?,
        report: (Float) -> Unit,
    ): String? {
        val onProgress = { p: Float -> report(p * 0.95f) }
        val info = withContext(Dispatchers.IO) { compressor.probe(uri) } ?: return null
        val plan = VideoPresets.plan(info, MediaQuality.MEDIUM)
            .copy(transcode = true, audioBitrate = VideoPresets.audioBitrateKeeping(info, MediaQuality.MEDIUM))
        val clip = VideoTrim.forStatus(requested, info.durationMs, Feeds.MAX_VIDEO_MS)
        val video = try {
            compressor.transcode(uri, info, plan, clip = clip, onProgress = onProgress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Hardware-Decoder gescheitert, versuche Software-Decoder: ${e.message}")
            compressor.transcode(uri, info, plan, softwareDecoder = true, clip = clip, onProgress = onProgress)
        }
        try {
            val id = UUID.randomUUID().toString()
            val fileUri = Uri.fromFile(video)
            val thumb = withContext(Dispatchers.IO) { compressor.thumbnail(fileUri, "video/mp4") }
            val probed = withContext(Dispatchers.IO) { compressor.probe(fileUri) }
            val input = withContext(Dispatchers.IO) { video.inputStream() }
            val offer = transfers().prepareOutgoing(input, "Feed_$id.mp4", "video/mp4", video.length(), Feeds.envelopeTag(id)) {
                report(0.95f + it * 0.05f)
            }.copy(
                thumbnail = thumb?.first,
                width = probed?.width ?: plan.width,
                height = probed?.height ?: plan.height,
                durationMs = (probed?.durationMs ?: clip?.lengthMs ?: info.durationMs).toInt(),
            )
            val (body, mentioned) = textAndMentions(text, mentions)
            val preview = linkFor(body, null)
            val question = pollFor(poll, body, reply)
            val now = System.currentTimeMillis()
            val auth = signOwn(FeedAuth.message(myKey, id, now, body, emptyList(), offer, reply, quote, question))
            val entity = FeedPostEntity(
                authorKey = myKey,
                id = id,
                at = now,
                receivedAt = now,
                sentAt = now,
                auth = FeedAuth.encode(auth),
                text = body,
                mediaPath = thumb?.first?.let { media.saveThumbnail(fileName(myKey, id), it) },
                width = offer.width,
                height = offer.height,
                fileId = offer.fileId.toHex(),
                durationMs = offer.durationMs,
                linkUrl = preview?.url,
                linkTitle = preview?.title,
                linkDescription = preview?.description,
                linkImagePath = preview?.image?.let { media.saveLinkImage(fileName(myKey, id), it) },
                replyAuthor = reply?.author,
                replyId = reply?.id,
                quoteAuthor = quote?.author,
                quoteId = quote?.id,
                mentions = Mentions.encode(mentioned),
                tags = Feeds.encodeTags(Feeds.tags(body)),
                pollOptions = Feeds.encodeOptions(question?.options.orEmpty()),
                pollEndsAt = question?.endsAt ?: 0,
                pollMulti = question?.multi == true,
            )
            feed.insert(entity)
            distribute(
                id, Payload.FeedPost(id, now, body, link = preview, reply = reply, file = offer, quote = quote, auth = auth, mentions = mentioned, poll = question),
                extra = listOfNotNull(reply?.author), wake = noticed(reply, quote, mentioned),
            )
            if (reply != null) commented(reply)
            return id
        } finally {
            video.delete()
        }
    }

    /** Signatur dieses Geräts für das eigene Konto (null: Zweitgerät ohne Geräteliste – der Beitrag geht dann unsigniert). */
    private fun signOwn(message: ByteArray): FeedSignature? = runCatching { FeedAuth.sign(myKey, message, identities.main, ownList()) }.getOrNull()

    /** Manifest des Videos von [post] – solange die Datei hier ganz liegt (eigenes bzw. schon geladenes). */
    private suspend fun videoOffer(post: FeedPostEntity): FileOffer? {
        val f = db.files().get(post.fileId ?: return null)?.takeIf { it.complete } ?: return null
        return FileOffer(
            fileId = f.fileId.hexToBytes(),
            name = f.name,
            mime = f.mime,
            size = f.size,
            chunkSize = f.chunkSize,
            key = f.key,
            hashes = f.hashes,
            thumbnail = media.read(post.mediaPath),
            width = post.width,
            height = post.height,
            durationMs = post.durationMs,
        )
    }

    /**
     * Datei-Angebote der Fotos von [post] in hoher Qualität, wie sie signiert wurden – aus dem, was hier gespeichert ist. Leer =
     * der Beitrag hat keine; null = eine Datei fehlt bzw. liegt (mit [complete]) hier noch nicht ganz.
     */
    private suspend fun photoOffers(post: FeedPostEntity, complete: Boolean): List<FileOffer>? =
        Feeds.decodeFiles(post.photoFiles).map { id ->
            val f = db.files().get(id)?.takeIf { !complete || it.complete } ?: return null
            FileOffer(fileId = f.fileId.hexToBytes(), name = f.name, mime = f.mime, size = f.size, chunkSize = f.chunkSize, key = f.key, hashes = f.hashes)
        }

    /**
     * Datei-Angebote der Fotos eines empfangenen Beitrags übernehmen: Sie laden nach den Regeln für Fotos (files.AutoDownload,
     * wie im Chat), sonst beim Öffnen. Liefert FeedPostEntity.photoFiles; null = eins taugt nicht – dann keins.
     */
    private suspend fun registerPhotos(offers: List<FileOffer>, postId: String): String? {
        val ids = ArrayList<String>()
        for (offer in offers) {
            val id = transfers().registerIncoming(offer.copy(thumbnail = null), Feeds.envelopeTag(postId), autoDownload = true)
            if (id == null) {
                releaseFiles(ids)
                return null
            }
            ids += id
        }
        return Feeds.encodeFiles(ids)
    }

    /** Dateien freigeben, die kein Beitrag (auch kein geteiltes Abbild), keine Nachricht und kein Status mehr zeigt. */
    private suspend fun releaseFiles(ids: List<String>) = transfers().deleteUnreferenced(ids)

    /** Weitere Fotos eines Beitrags ablegen (FeedPostEntity.moreMedia). */
    private fun saveMore(author: String, id: String, images: List<FeedImage>): String? = Feeds.encodeMedia(
        images.take(Feeds.MAX_IMAGES - 1).filter { it.bytes.size <= MediaFiles.MAX_IMAGE_BYTES * 2 }.mapIndexed { i, img ->
            Feeds.Media(media.saveMessageImage(fileName(author, id) + "-${i + 2}", img.bytes), img.width.coerceIn(0, 10_000), img.height.coerceIn(0, 10_000))
        },
    )

    /** Die weiteren Fotos eines gespeicherten Beitrags für den Versand. */
    private fun readMore(post: FeedPostEntity): List<FeedImage> =
        Feeds.decodeMedia(post.moreMedia).mapNotNull { m -> media.read(m.path)?.let { FeedImage(it, m.width, m.height) } }

    /** [post] im eigenen Feed teilen (bei einem schon geteilten das Original). Eigene lassen sich nicht teilen. */
    suspend fun boost(post: FeedPostEntity, comment: String? = null): String? {
        val note = Feeds.cleanText(comment)
        if (post.targetAuthor == myKey || post.isReply) return null
        // Ein Video lässt sich nur teilen, wenn es hier ganz liegt – wer teilt, hält die Blöcke für seine Follower bereit.
        val file = if (post.fileId != null) videoOffer(post) ?: return null else null
        // Ebenso Fotos in hoher Qualität: Die Dateien müssen hier ganz liegen.
        val photos = photoOffers(post, complete = true) ?: return null
        val poll = Feeds.pollOf(post)
        // Ohne die Signatur des Verfassers nähme niemand das Abbild an (Beiträge aus der Zeit vor den Signaturen).
        val origAuth = FeedAuth.decode(post.auth) ?: return null
        val origSentAt = post.sentAt
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val image = media.read(post.mediaPath)
        val more = readMore(post)
        val linkImage = media.read(post.linkImagePath)
        val name = post.boostName ?: nameOf(post.authorKey, post.authorName)
        // Bei einem Video ist das Bild sein Vorschaubild: Es reist im Manifest, nicht als Foto.
        val photo = image.takeIf { file == null }
        val entity = post.copy(
            authorKey = myKey,
            id = id,
            authorName = null,
            at = now,
            receivedAt = now,
            mediaPath = image?.let { if (file != null) media.saveThumbnail(fileName(myKey, id), it) else media.saveMessageImage(fileName(myKey, id), it) },
            moreMedia = saveMore(myKey, id, more),
            linkImagePath = linkImage?.let { media.saveLinkImage(fileName(myKey, id), it) },
            boostAuthor = post.targetAuthor,
            boostId = post.targetId,
            boostName = name,
            boostAt = if (post.isBoost) post.boostAt else post.at,
            via = null,
            comment = note,
            mentions = null,
            editedAt = 0,
        )
        feed.insert(entity)
        val link = entity.linkUrl?.let { LinkPreviewInfo(it, entity.linkTitle, entity.linkDescription, linkImage) }
        val payload = Payload.FeedPost(
            id, now, note,
            boost = FeedBoost(entity.boostAuthor!!, name, entity.boostId!!, origSentAt, entity.text, photo, entity.width, entity.height, link, more, file, origAuth, thumbOf(post.targetAuthor), poll, photos),
        )
        distribute(id, payload)
        return id
    }

    /** Eigenen Beitrag oder Kommentar löschen – auch bei allen, die ihn bekommen haben. */
    suspend fun delete(id: String) {
        val post = feed.get(myKey, id) ?: return
        remove(listOf(post))
        val targets = (followers() + listOfNotNull(post.replyAuthor)).distinct().filterNot { identities.isMine(it) }
        outbox.announce(outbox.sealToChat(null, targets, Payload.FeedDelete(listOf(id)), messageId = Feeds.envelopeTag(id), mirror = true).all)
        if (post.replyAuthor == myKey) post.replyId?.let { recount(it) }
    }

    /**
     * Text eines eigenen Beitrags bzw. Kommentars ändern (Fotos, Video und Bezug bleiben) – bei allen, die ihn bekommen haben.
     * Ein geteiltes Abbild lässt sich nicht bearbeiten; ohne Text muss etwas anderes zu zeigen bleiben. Liefert, ob geändert.
     */
    suspend fun edit(id: String, text: String?, mentions: List<Mention> = emptyList()): Boolean {
        val post = feed.get(myKey, id)?.takeIf { !it.isBoost } ?: return false
        val (body, mentioned) = textAndMentions(text, mentions)
        val encoded = Mentions.encode(mentioned)
        if (body == post.text && encoded == post.mentions || body == null && !Feeds.canLoseText(post)) return false
        val at = Feeds.nextAt(post.editedAt, System.currentTimeMillis())
        val auth = signOwn(messageOf(post, body))
        if (feed.setText(myKey, id, body, FeedAuth.encode(auth), at, encoded, Feeds.encodeTags(Feeds.tags(body))) == 0) return false
        edited(post, body)
        val targets = (followers() + listOfNotNull(post.replyAuthor)).distinct().filterNot { identities.isMine(it) }
        outbox.announce(
            outbox.sealToChat(null, targets, Payload.FeedEdit(id, body, at, auth, mentions = mentioned), messageId = Feeds.envelopeTag(id), mirror = true).all,
        )
        return true
    }

    /** Nach dem Bearbeiten: Karten, mit denen der Beitrag in Chats geteilt wurde, zeigen den neuen Text. */
    private suspend fun edited(post: FeedPostEntity, text: String?) {
        if (post.isReply) return
        runCatching { feed.updateShared(Feeds.shareUrl(post.authorKey, post.id), text?.take(eu.threedns.meshup.net.LinkPreview.MAX_DESCRIPTION_LENGTH)) }
    }

    /** Was der Verfasser von [post] signiert, wenn sein Text [text] lautet – aus dem, was hier gespeichert ist. */
    private suspend fun messageOf(post: FeedPostEntity, text: String?): ByteArray {
        val images = if (post.fileId != null) emptyList() else listOfNotNull(media.read(post.mediaPath)) + readMore(post).map { it.bytes }
        val reply = post.replyId?.let { FeedRef(post.replyAuthor ?: return@let null, it) }
        val quote = post.quoteId?.let { FeedRef(post.quoteAuthor ?: return@let null, it) }
        val sentAt = post.sentAt.takeIf { it > 0 } ?: post.at
        return FeedAuth.message(
            post.authorKey, post.id, sentAt, text, images, videoOffer(post), reply, quote,
            Feeds.pollOf(post), photoOffers(post, complete = false).orEmpty(),
        )
    }

    /** [sender] hat einen eigenen Beitrag bearbeitet – oder reicht die Änderung eines Kommentars unter seinem Beitrag weiter. */
    suspend fun receiveEdit(sender: String, p: Payload.FeedEdit) {
        if (!Feeds.validId(p.id) || p.at <= 0 || identities.isMine(sender)) return
        val author = p.author?.takeIf { it != sender } ?: sender
        if (!Feeds.validKey(author) || author == myKey) return
        val post = feed.get(author, p.id)?.takeIf { !it.isBoost && p.at > it.editedAt } ?: return
        val text = Feeds.cleanText(p.text)
        if (text == null && !Feeds.canLoseText(post)) return
        val valid = withContext(Dispatchers.Default) { FeedAuth.verify(author, p.auth, messageOf(post, p.text), isRevokedDevice) }
        // Weitergereicht (nicht vom Verfasser selbst): nur unter einem Beitrag des Weiterreichenden und nur mit gültiger Signatur.
        if (author != sender && (!valid || post.replyAuthor != sender)) return
        val mentions = Mentions.encode(Mentions.clean(p.mentions.filter { it.id != Mention.ALL }, text, Feeds.MAX_MENTIONS))
        if (feed.setText(author, p.id, text, FeedAuth.encode(p.auth.takeIf { valid }), p.at, mentions, Feeds.encodeTags(Feeds.tags(text))) == 0) return
        edited(post, text)
        // Kommentar unter einem meiner Beiträge: an meine Follower weiterreichen – signiert können sie es prüfen.
        if (post.replyAuthor == myKey && valid && identities.local.isPrimary) {
            val targets = followers().filter { it != sender && !identities.isMine(it) }
            outbox.announce(outbox.sealToChat(null, targets, p.copy(author = sender), messageId = Feeds.envelopeTag(p.id)).all)
        }
    }

    /** Eigenen Beitrag auf einem anderen eigenen Gerät bearbeitet. */
    suspend fun receiveOwnEdit(p: Payload.FeedEdit) {
        if (!Feeds.validId(p.id) || p.at <= 0) return
        val post = feed.get(myKey, p.id) ?: return
        val text = Feeds.cleanText(p.text)
        val mentions = Mentions.encode(Mentions.clean(p.mentions, text, Feeds.MAX_MENTIONS))
        if (feed.setText(myKey, p.id, text, FeedAuth.encode(p.auth), p.at, mentions, Feeds.encodeTags(Feeds.tags(text))) > 0) edited(post, text)
    }

    /**
     * Fremden Kommentar unter einem eigenen Beitrag entfernen: hier, bei den eigenen Followern und – zur Kenntnis – beim
     * Verfasser des Kommentars (bei ihm und seinen Followern bleibt sein eigener Beitrag bestehen; das entscheidet er).
     */
    suspend fun removeComment(comment: FeedPostEntity) {
        if (comment.replyAuthor != myKey || comment.authorKey == myKey) return
        remove(listOf(comment))
        comment.replyId?.let { recount(it) }
        val targets = followers().filterNot { identities.isMine(it) }
        outbox.announce(
            outbox.sealToChat(null, targets, Payload.FeedDelete(listOf(comment.id)), messageId = Feeds.envelopeTag(comment.id), mirror = true).all,
        )
    }

    /**
     * [wake]: Konten, bei denen der Beitrag einen Hinweis auslöst ([noticed]) – ihr Umschlag weckt per Push ([Feeds.noticeTag]),
     * alle anderen holen ihn beim nächsten Kontakt ab.
     */
    private suspend fun distribute(id: String, payload: Payload.FeedPost, extra: List<String> = emptyList(), wake: Set<String> = emptySet()) {
        val targets = (followers() + extra).distinct().filterNot { identities.isMine(it) }
        val (loud, quiet) = targets.partition { it in wake }
        val ids = ArrayList(outbox.sealToChat(null, quiet, payload, messageId = Feeds.envelopeTag(id), mirror = true).all)
        if (loud.isNotEmpty()) ids += outbox.sealToChat(null, loud, payload, messageId = Feeds.noticeTag(id), mirror = false).all
        outbox.announce(ids)
    }

    /** Wer zu einem eigenen Beitrag einen Hinweis bekommt: der Verfasser des kommentierten Beitrags, der des Kommentars, Erwähnte. */
    private fun noticed(reply: FeedRef?, answered: FeedRef?, mentioned: List<Mention>): Set<String> =
        buildSet {
            reply?.let { add(it.author) }
            answered?.let { add(it.author) }
            mentioned.forEach { add(it.id) }
        }

    /** Nach einem eigenen Kommentar: unter eigenen Beiträgen neu zählen, unter fremden sofort eins mehr zeigen. */
    private suspend fun commented(reply: FeedRef) {
        if (reply.author == myKey) recount(reply.id) else feed.bumpReplies(reply.author, reply.id, 1)
    }

    /** Die mir folgen, ohne Blockierte. */
    private suspend fun followers(): List<String> = feed.followers().filter { contacts.get(it)?.blocked != true }

    private val previewFetcher by lazy { LinkPreviewFetcher(LinkPreviewFetcher.USER_AGENT) }

    private suspend fun linkFor(text: String?, ready: LinkPreviewInfo?): LinkPreviewInfo? {
        val url = text?.let { firstUrl(it) } ?: return null
        if (!settings.settings.value.linkPreviews) return null
        ready?.takeIf { it.url == url }?.let { return Feeds.link(it, text) }
        val loaded = withTimeoutOrNull(LINK_WAIT_MS) { previewFetcher.fetch(url) } ?: return null
        return Feeds.link(LinkPreviewInfo(loaded.url, loaded.title, loaded.description, loaded.image), text)
    }

    // ---------------------------------------------------------------- Herzen

    /**
     * Auf [post] reagieren (bei einem geteilten am Original): [emoji] setzen bzw. – null – die eigene Reaktion zurücknehmen. Je
     * Konto gilt eine Reaktion; eine andere ersetzt die bisherige. Auch am eigenen Beitrag – dann zählt dieses Gerät selbst.
     */
    suspend fun setReaction(post: FeedPostEntity, emoji: String?) {
        val target = Feeds.target(post)
        val reaction = emoji?.let { Feeds.reaction(it) }
        if (target.author == myKey) {
            val payload = lock.withLock {
                val current = feed.get(myKey, target.id) ?: return
                if (current.myReaction == reaction) return
                val at = Feeds.nextAt(current.likedAt, System.currentTimeMillis())
                feed.setLiked(myKey, target.id, reaction != null, reaction, at)
                feed.upsertLike(FeedLikeEntity(target.id, myKey, reaction != null, at, reaction ?: Feeds.DEFAULT_REACTION))
                Payload.FeedLike(myKey, target.id, at, reaction != null, reaction)
            }
            recount(target.id)
            syncOwn(myKey, payload)
            return
        }
        val payload = lock.withLock {
            val current = feed.get(post.authorKey, post.id) ?: return
            if (current.myReaction == reaction) return
            val at = Feeds.nextAt(current.likedAt, System.currentTimeMillis())
            val shown = Feeds.switchReaction(current.reactions, current.myReaction, reaction)
            feed.setLiked(target.author, target.id, reaction != null, reaction, at)
            feed.showReactions(target.author, target.id, shown.sumOf { it.second }, Feeds.encodeReactions(shown))
            Payload.FeedLike(target.author, target.id, at, reaction != null, reaction)
        }
        // Eine Reaktion meldet sich beim Verfasser – sie weckt ihn; das Zurücknehmen nicht.
        val tag = if (reaction != null) Feeds.noticeTag(target.id) else Feeds.envelopeTag(target.id)
        outbox.announce(outbox.seal(target.author, payload, messageId = tag))
        syncOwn(target.author, payload)
    }

    // ---------------------------------------------------------------- Umfragen

    /**
     * In der Umfrage an [post] abstimmen (bei einem geteilten am Original): [mask] = die gewählten Antworten ([Feeds.maskOf];
     * [Feeds.NO_VOTES] nimmt die Stimme zurück). Je Konto gilt eine Stimme, die neue ersetzt die bisherige; bei Einfachauswahl
     * genau eine Antwort. Die Stimme geht nur an den Verfasser, der zählt und die Zahlen verteilt; am eigenen Beitrag zählt
     * dieses Gerät selbst. Nach dem Ende geht nichts mehr. Liefert, ob sich etwas geändert hat.
     */
    suspend fun vote(post: FeedPostEntity, mask: Int): Boolean {
        val target = Feeds.target(post)
        val own = target.author == myKey
        val now = System.currentTimeMillis()
        val payload = lock.withLock {
            val current = (if (own) feed.get(myKey, target.id) else feed.get(post.authorKey, post.id)) ?: return false
            val options = Feeds.decodeOptions(current.pollOptions).size
            val picked = Feeds.chosen(mask)
            val choice = Feeds.maskOf(picked)
            val before = current.myVote.coerceAtLeast(Feeds.NO_VOTES)
            if (picked.any { it >= options } || !current.pollMulti && picked.size > 1) return false
            if (before == choice || !Feeds.acceptVote(options, current.pollEndsAt, now, current.pollClosedAt)) return false
            val at = Feeds.nextAt(current.votedAt, now)
            feed.setVote(target.author, target.id, choice, at)
            if (own) {
                feed.upsertVote(FeedVoteEntity(target.id, myKey, choice, at))
            } else {
                // Sofort sichtbar, bis der Stand des Verfassers kommt.
                val shown = Feeds.switchVote(Feeds.decodeCounts(current.pollCounts, options), before, choice)
                feed.showPollCounts(target.author, target.id, Feeds.encodeCounts(shown), Feeds.switchVoters(current.pollVoters, before, choice))
            }
            Payload.FeedVote(target.author, target.id, picked.firstOrNull() ?: Feeds.NO_VOTE, at, if (current.pollMulti) picked else emptyList())
        }
        if (own) recount(target.id) else outbox.announce(outbox.seal(target.author, payload, messageId = Feeds.envelopeTag(target.id)))
        syncOwn(target.author, payload)
        return true
    }

    /** Stimme von [sender] in der Umfrage an einem meiner Beiträge – nur, solange sie läuft. */
    suspend fun receiveVote(sender: String, p: Payload.FeedVote) {
        if (p.author != myKey || !Feeds.validId(p.id) || identities.isMine(sender) || contacts.get(sender)?.blocked == true) return
        lock.withLock {
            val post = feed.get(myKey, p.id) ?: return
            val options = Feeds.decodeOptions(post.pollOptions).size
            val mask = Feeds.voteMask(p.option, p.options, post.pollMulti, options) ?: return
            if (!Feeds.acceptVote(options, post.pollEndsAt, System.currentTimeMillis(), post.pollClosedAt)) return
            if (!Feeds.newer(p.at, feed.vote(p.id, sender)?.at ?: 0)) return
            feed.upsertVote(FeedVoteEntity(p.id, sender, mask, p.at))
        }
        recount(p.id)
    }

    /** Anderswo abgestimmt bzw. die Stimme zurückgenommen. */
    suspend fun receiveOwnVote(p: Payload.FeedVote) {
        if (!Feeds.validKey(p.author) || !Feeds.validId(p.id) || p.at <= 0) return
        val known = resolve(p.author, p.id) ?: return
        val mask = Feeds.voteMask(p.option, p.options, known.pollMulti, Feeds.decodeOptions(known.pollOptions).size) ?: return
        feed.setVote(p.author, p.id, mask, p.at)
        // Am eigenen Beitrag zählt die eigene Stimme wie die der anderen mit.
        if (p.author != myKey) return
        lock.withLock {
            if (!Feeds.newer(p.at, feed.vote(p.id, myKey)?.at ?: 0)) return
            feed.upsertVote(FeedVoteEntity(p.id, myKey, mask, p.at))
        }
        recount(p.id)
    }

    /** Wer an meinem Beitrag [id] wie abgestimmt hat (nur am eigenen Beitrag gibt es dazu Zeilen), neueste Stimme zuerst. */
    fun observeVotes(id: String): Flow<List<FeedVoteEntity>> = feed.observeVotes(id)

    /**
     * Umfrage an meinem Beitrag [id] vorzeitig beenden: Der Stand jetzt ist der Endstand. Geht an alle Follower und die eigenen
     * Geräte, danach noch einmal der Stand. Liefert, ob sie dadurch beendet wurde (false: keine Umfrage oder schon zu Ende).
     */
    suspend fun endPoll(id: String): Boolean {
        val now = System.currentTimeMillis()
        val post = feed.get(myKey, id)?.takeIf { !it.isBoost && it.pollOptions != null } ?: return false
        if (Feeds.pollEnded(post, now) || feed.closePoll(myKey, id, now) == 0) return false
        val targets = followers().filterNot { identities.isMine(it) }
        outbox.announce(outbox.sealToChat(null, targets, Payload.FeedPollEnd(id, now), messageId = Feeds.envelopeTag(id), mirror = true).all)
        recount(id, force = true)
        return true
    }

    /** [sender] hat die Umfrage an seinem Beitrag vorzeitig beendet – auch an den Abbildern, mit denen er hier geteilt wurde. */
    suspend fun receivePollEnd(sender: String, p: Payload.FeedPollEnd) {
        if (!Feeds.validId(p.id) || p.at <= 0 || identities.isMine(sender)) return
        // Beendet ist beendet – auch wenn die Uhr des Verfassers vorgeht.
        feed.closePoll(sender, p.id, p.at.coerceAtMost(System.currentTimeMillis()))
    }

    /** Umfrage an einem eigenen Beitrag auf einem anderen eigenen Gerät beendet. */
    suspend fun receiveOwnPollEnd(p: Payload.FeedPollEnd) {
        if (!Feeds.validId(p.id) || p.at <= 0) return
        feed.closePoll(myKey, p.id, p.at.coerceAtMost(System.currentTimeMillis()))
    }

    // ---------------------------------------------------------------- Folgen

    /** Dem Konto [key] folgen: angefragt, bis es bestätigt. */
    suspend fun follow(key: String) = setFollowing(key, true, wake = true)

    /** Nicht mehr folgen: seine Beiträge verschwinden hier (Kommentare unter eigenen Beiträgen bleiben). */
    suspend fun unfollow(key: String) = setFollowing(key, false)

    /** [wake]: per Push wecken – beim Folgen von Hand (der andere bekommt einen Hinweis bzw. eine Anfrage), nicht beim automatischen. */
    private suspend fun setFollowing(key: String, follow: Boolean, wake: Boolean = false) {
        if (!Feeds.validKey(key) || identities.isMine(key)) return
        val payload = lock.withLock {
            val old = feed.person(key) ?: FeedPersonEntity(key)
            if ((old.following != FeedFollowState.NONE) == follow) return
            val at = Feeds.nextAt(old.followingAt, System.currentTimeMillis())
            feed.upsertPerson(old.copy(following = if (follow) FeedFollowState.REQUESTED else FeedFollowState.NONE, followingAt = at))
            Payload.FeedFollow(follow, at)
        }
        if (!follow) forget(key)
        outbox.announce(outbox.seal(key, payload, messageId = if (follow && wake) FOLLOW_NOTICE_TAG else FOLLOW_TAG))
        syncOwn(key, payload)
    }

    /**
     * „Kontakten automatisch folgen“ ([FeedPrefs.autoFollowContacts]): läuft, solange die App läuft, und folgt jedem
     * gespeicherten Kontakt, über dessen Feed noch nie entschieden wurde – beim Hinzufügen ebenso wie den schon vorhandenen.
     * Wem ich entfolgt habe, dem folgt es nicht wieder ([FeedPersonEntity.followingAt] ist dann gesetzt).
     */
    suspend fun autoFollow() {
        prefs.map { it.autoFollowContacts }.distinctUntilChanged()
            .flatMapLatest { on -> if (on) feed.observeUnfollowedContacts(eu.threedns.meshup.mesh.protocol.Hello.FEATURE_FEEDS) else kotlinx.coroutines.flow.emptyFlow() }
            .distinctUntilChanged()
            .collect { keys ->
                // Nicht mehr folgen, wenn die Einstellung inzwischen aus ist (die Liste kann von vorher sein).
                for (key in keys) if (prefs.value.autoFollowContacts) runCatching { setFollowing(key, true) }.onFailure { Log.w(TAG, "Automatisch folgen", it) }
            }
    }

    /** Follower [key] entfernen: Er bekommt keine neuen Beiträge mehr (erfährt es nicht; er kann erneut folgen). */
    suspend fun removeFollower(key: String) {
        lock.withLock {
            val old = feed.person(key) ?: return
            if (!old.follower) return
            feed.upsertPerson(old.copy(follower = false, followerAt = Feeds.nextAt(old.followerAt, System.currentTimeMillis())))
        }
        syncOwn(key, Payload.FeedOwn(follower = false))
    }

    /** Beiträge von [key] in der eigenen Zeitleiste ausblenden bzw. wieder zeigen – nur auf diesem Gerät, er erfährt es nicht. */
    suspend fun setMuted(key: String, muted: Boolean) {
        if (!Feeds.validKey(key) || identities.isMine(key)) return
        lock.withLock {
            val old = feed.person(key) ?: FeedPersonEntity(key)
            if (old.muted == muted) return
            feed.upsertPerson(old.copy(muted = muted))
        }
        syncOwn(key, Payload.FeedOwn(muted = muted))
    }

    /** Anderswo ausgeblendet bzw. wieder gezeigt ([key] = das Konto) oder der Feed dort angesehen. */
    suspend fun receiveOwnState(key: String?, p: Payload.FeedOwn) {
        if (p.seenAt > seenAt.value && p.seenAt <= System.currentTimeMillis() + 60_000) {
            seenAt.value = p.seenAt
            runCatching { seenFile.writeText(p.seenAt.toString()) }
        }
        if (key != null && !identities.isMine(key) && p.follower != null) {
            lock.withLock {
                val old = feed.person(key) ?: FeedPersonEntity(key)
                feed.upsertPerson(old.copy(follower = p.follower, requestAt = 0))
            }
        }
        val muted = p.muted ?: return
        if (key == null || identities.isMine(key)) return
        lock.withLock {
            val old = feed.person(key) ?: FeedPersonEntity(key)
            if (old.muted != muted) feed.upsertPerson(old.copy(muted = muted))
        }
    }

    /** Beiträge von [key] hier entfernen – außer seinen Kommentaren unter meinen Beiträgen. */
    private suspend fun forget(key: String) {
        remove(feed.allByAuthor(key).filter { it.replyAuthor != myKey } + feed.allVia(key))
    }

    /** Eigene Änderung (Folgen, Herz) an die anderen eigenen Geräte; [chat] = das betroffene Konto. */
    private suspend fun syncOwn(chat: String, payload: Payload) {
        val ids = runCatching { outbox.sealOwn(chat, Codec.encodePayload(payload)) }.getOrDefault(emptyList())
        outbox.announce(ids)
    }

    /**
     * Aus der Benachrichtigung (Notifier.notifyFeed) auf den Kommentar bzw. Beitrag [id] von [author] antworten: unter einem
     * Kommentar als Antwort an ihn, unter einem Beitrag als Kommentar. false = es gibt ihn nicht mehr oder nichts zu senden.
     */
    suspend fun answerFromNotice(author: String, id: String, text: String): Boolean {
        val item = feed.get(author, id) ?: return false
        val root = item.replyId?.let { FeedRef(item.replyAuthor ?: return false, it) }
        val sent = if (root != null) post(text, reply = root, quote = FeedRef(author, id)) else post(text, reply = FeedRef(author, id))
        return sent != null
    }

    /** Aus der Benachrichtigung „Gefällt mir“ ([Feeds.DEFAULT_REACTION]) – eine eigene Reaktion, die es schon gibt, bleibt. */
    suspend fun likeFromNotice(author: String, id: String): Boolean {
        val item = feed.get(author, id) ?: return false
        if (item.myReaction == null) setReaction(item, Feeds.DEFAULT_REACTION)
        return true
    }

    // ---------------------------------------------------------------- Empfangen

    /** [Payload.FeedFollow] von [sender]: Er folgt mir (nicht mehr). Bestätigt und nachgeliefert wird vom Hauptgerät. */
    suspend fun receiveFollow(sender: String, p: Payload.FeedFollow) {
        val contact = contacts.get(sender)
        if (identities.isMine(sender) || contact?.blocked == true) return
        // Nur Kontakte dürfen folgen (Einstellung): Fremde bleiben ohne Antwort bei „Angefragt“. Entfolgen geht immer.
        if (p.follow && _followPolicy.value == FOLLOW_CONTACTS && contact?.saved != true) return
        // Jede Anfrage bestätigen: merken und Bescheid sagen – bestätigt und nachgeliefert wird erst beim Annehmen.
        if (p.follow && _followPolicy.value == FOLLOW_APPROVE) {
            val asked = lock.withLock {
                val old = feed.person(sender) ?: FeedPersonEntity(sender)
                if (old.follower || !Feeds.newer(p.at, maxOf(old.followerAt, old.requestAt))) return@withLock false
                feed.upsertPerson(old.copy(requestAt = p.at))
                true
            }
            if (asked && welcomes.allow(sender, System.currentTimeMillis())) notice(Notifier.FEED_REQUEST, sender, null, null, null, null)
            return
        }
        val changed = lock.withLock {
            val old = feed.person(sender) ?: FeedPersonEntity(sender)
            if (!Feeds.newer(p.at, old.followerAt)) return@withLock false
            feed.upsertPerson(old.copy(follower = p.follow, followerAt = p.at, requestAt = 0))
            true
        }
        if (!changed || !p.follow) return
        // Wer in kurzer Folge immer wieder folgt, bekommt nur noch die Bestätigung: Jedes Folgen löste sonst einen Hinweis und
        // bis zu [Feeds.CATCH_UP] große Umschläge an ihn aus.
        val fresh = welcomes.allow(sender, System.currentTimeMillis())
        // Kontakte folgen einander von selbst – das ist keine Neuigkeit. Bescheid gibt es nur, wenn ein Fremder folgt.
        if (fresh && contact?.saved != true) notice(Notifier.FEED_FOLLOW, sender, null, null, null, null)
        if (identities.local.isPrimary) welcome(sender, p.at, posts = fresh)
    }

    /** Neuem Follower bestätigen und (mit [posts]) die letzten eigenen Beiträge nachliefern. */
    private suspend fun welcome(key: String, at: Long, approved: Boolean = false, posts: Boolean = true) {
        // Von Hand bestätigt: Der Anfragende bekommt einen Hinweis – das weckt ihn. Kontakte bekommen keinen, sie weckt es nicht.
        val loud = approved && contacts.get(key)?.saved != true
        val ids = ArrayList(outbox.seal(key, Payload.FeedFollowed(at, approved), messageId = if (loud) FOLLOW_NOTICE_TAG else FOLLOW_TAG))
        if (posts) feed.latestByAuthor(myKey, Feeds.CATCH_UP).sortedBy { it.at }.forEach { post ->
            ids += outbox.seal(key, payloadOf(post), messageId = Feeds.envelopeTag(post.id))
        }
        Log.i(TAG, "${key.take(8)} folgt jetzt; ${ids.size - 1} Beiträge nachgeliefert")
        outbox.announce(ids)
    }

    /** Offene Folge-Anfrage von [key] annehmen ([accept]) bzw. ablehnen – er erfährt nur das Annehmen. */
    suspend fun answerRequest(key: String, accept: Boolean) {
        val at = lock.withLock {
            val old = feed.person(key)?.takeIf { it.requestAt > 0 } ?: return
            feed.upsertPerson(old.copy(follower = accept, followerAt = if (accept) old.requestAt else old.followerAt, requestAt = 0))
            old.requestAt
        }
        if (accept) welcome(key, at, approved = true)
        syncOwn(key, Payload.FeedOwn(follower = accept))
    }

    /** Bestätigung von [sender]: aus „angefragt“ wird „folge ich“. */
    suspend fun receiveFollowed(sender: String, p: Payload.FeedFollowed) {
        val accepted = lock.withLock {
            val old = feed.person(sender) ?: return
            if (old.following != FeedFollowState.REQUESTED || p.at < old.followingAt) return@withLock false
            feed.upsertPerson(old.copy(following = FeedFollowState.FOLLOWING))
            true
        }
        // Von Hand bestätigt: Bescheid sagen – nur bei Fremden; mit Kontakten ist man ohnehin im Gespräch.
        if (accepted && p.approved && contacts.get(sender)?.saved != true) notice(Notifier.FEED_ACCEPTED, sender, null, null, null, null)
    }

    /** Beitrag, geteilter Beitrag oder Kommentar von [sender]. Liefert ihn, wenn er neu ist. */
    suspend fun receive(sender: String, p: Payload.FeedPost): FeedPostEntity? {
        if (contacts.get(sender)?.blocked == true) return null
        val following = (feed.person(sender)?.following ?: FeedFollowState.NONE) != FeedFollowState.NONE
        val now = System.currentTimeMillis()
        return when (Feeds.classify(p, sender, myKey, following)) {
            Feeds.Incoming.DROP -> null
            Feeds.Incoming.FOLLOWED -> store(sender, null, p, via = null, now = now)?.also {
                answered(it)
                // In einem Beitrag erwähnt: Bescheid sagen (nicht doppelt, wenn es schon die Antwort auf meinen Kommentar ist).
                if (it.quoteAuthor != myKey && Mentions.decode(it.mentions).any { m -> m.id == myKey }) {
                    notice(Notifier.FEED_MENTION, sender, null, it.replyAuthor ?: sender, it.replyId ?: it.id, it.text, it.id)
                }
            }
            Feeds.Incoming.RELAYED -> {
                val author = p.author ?: return null
                if (contacts.get(author.key)?.blocked == true) return null
                store(author.key, author.name.take(MAX_NAME).ifBlank { null }, p, via = sender, now = now)?.also { answered(it) }
            }
            Feeds.Incoming.COMMENT_ON_MINE -> {
                val reply = p.reply ?: return null
                // Nur unter Beiträgen, die es (noch) gibt.
                feed.get(myKey, reply.id) ?: return null
                val stored = store(sender, null, p, via = null, now = now) ?: return null
                recount(reply.id)
                if (stored.quoteAuthor == myKey) answered(stored) else notice(Notifier.FEED_COMMENT, sender, null, myKey, reply.id, stored.text, stored.id)
                // Weitergereicht wird nur, was der Verfasser signiert hat – sonst könnten es die Follower nicht prüfen.
                if (identities.local.isPrimary && stored.auth != null) relay(sender, p)
                stored
            }
        }
    }

    /** [comment] antwortet auf einen meiner Kommentare: Bescheid sagen (er hängt am Beitrag, dorthin führt der Hinweis). */
    private suspend fun answered(comment: FeedPostEntity) {
        if (comment.quoteAuthor != myKey || comment.authorKey == myKey) return
        notice(Notifier.FEED_ANSWER, comment.authorKey, comment.authorName, comment.replyAuthor, comment.replyId, comment.text, comment.id)
    }

    /** Hinweis an den Nutzer – nie für Ausgeblendete, und ein Fehler dabei stört den Empfang nicht. */
    private suspend fun notice(kind: Int, actor: String, name: String?, postAuthor: String?, postId: String?, text: String?, itemId: String? = null) {
        if (feed.person(actor)?.muted == true) return
        val p = _prefs.value
        val wanted = when (kind) {
            Notifier.FEED_FOLLOW, Notifier.FEED_REQUEST, Notifier.FEED_ACCEPTED -> p.notifyFollowers
            Notifier.FEED_COMMENT, Notifier.FEED_ANSWER -> p.notifyComments
            Notifier.FEED_REACTION -> p.notifyReactions
            else -> p.notifyMentions
        }
        if (!wanted) return
        // Reaktionen auf denselben Beitrag fassen sich zusammen: „Anna und 2 weitere …“ (eine Benachrichtigung je Beitrag).
        val others = if (kind == Notifier.FEED_REACTION && postId != null) (feed.countLikes(postId) - 1).coerceAtLeast(0) else 0
        runCatching { notify(kind, actor, name, postAuthor, postId, text, others, itemId) }.onFailure { Log.w(TAG, "Feed-Hinweis", it) }
    }

    /** Kommentar von [sender] unter einem meiner Beiträge an meine Follower weiterreichen. */
    private suspend fun relay(sender: String, p: Payload.FeedPost) {
        if (!relays.allow(sender, System.currentTimeMillis())) {
            Log.w(TAG, "Kommentar von ${sender.take(8)} nicht weitergereicht – zu viele in kurzer Zeit")
            return
        }
        val targets = followers().filter { it != sender && !identities.isMine(it) }
        if (targets.isEmpty()) return
        val relayed = p.copy(author = FeedAuthor(sender, nameOf(sender, null), thumbOf(sender)))
        // Antwort auf den Kommentar eines Followers: Er bekommt einen Hinweis – sein Umschlag weckt ([Feeds.noticeTag]).
        val (loud, quiet) = targets.partition { it == p.quote?.author }
        val ids = ArrayList(outbox.sealToChat(null, quiet, relayed, messageId = Feeds.envelopeTag(p.id)).all)
        if (loud.isNotEmpty()) ids += outbox.sealToChat(null, loud, relayed, messageId = Feeds.noticeTag(p.id)).all
        outbox.announce(ids)
    }

    private suspend fun store(author: String, authorName: String?, p: Payload.FeedPost, via: String?, now: Long): FeedPostEntity? {
        if (feed.get(author, p.id) != null) return null
        val boost = p.boost
        // Signatur des Verfassers: beim Abbild über die Felder des Originals. Was nicht direkt vom Verfasser kommt (Abbild,
        // weitergereichter Kommentar), gilt nur mit gültiger Signatur; direkt Empfangenes behält sie fürs spätere Teilen.
        val signedBy = boost?.author ?: author
        val signature = if (boost != null) boost.auth else p.auth
        val message = if (boost != null) {
            FeedAuth.message(
                boost.author, boost.id, boost.sentAt, boost.text, listOfNotNull(boost.image) + boost.images.map { it.bytes }, boost.file, null, null,
                boost.poll, boost.photos,
            )
        } else {
            FeedAuth.message(author, p.id, p.sentAt, p.text, listOfNotNull(p.image) + p.images.map { it.bytes }, p.file, p.reply, p.quote, p.poll, p.photos)
        }
        val valid = signedBy == myKey && boost == null && via == null && author == myKey ||
            withContext(Dispatchers.Default) { FeedAuth.verify(signedBy, signature, message, isRevokedDevice) }
        if (!valid && (boost != null || via != null)) {
            Log.w(TAG, "Beitrag ${p.id.take(8)} ohne gültige Signatur von ${signedBy.take(8)} verworfen")
            return null
        }
        val text = Feeds.cleanText(boost?.text ?: p.text)
        // Video: das Manifest merken (die Blöcke kommen P2P, kleine von selbst) – dann gibt es keine Fotos.
        val offer = (if (boost != null) boost.file else p.file)?.takeIf { it.mime.startsWith("video/") || GifMedia.isGifFile(it.mime) }
        val fileId = offer?.let { transfers().registerIncoming(it, Feeds.envelopeTag(p.id), autoDownload = it.size <= AUTO_DOWNLOAD_BYTES) }
        val imageBytes = (if (boost != null) boost.image else p.image)?.takeIf { fileId == null && it.size <= MediaFiles.MAX_IMAGE_BYTES * 2 }
        if (text == null && imageBytes == null && fileId == null) return null
        // Weitere Fotos gibt es nur nach einem ersten.
        val moreMedia = if (imageBytes != null) saveMore(author, p.id, boost?.images ?: p.images) else null
        val link = Feeds.link(boost?.link ?: p.link, text)
        val mediaPath = imageBytes?.let { media.saveMessageImage(fileName(author, p.id), it) }
            ?: offer?.takeIf { fileId != null }?.thumbnail?.takeIf { it.size <= 200 * 1024 }?.let { media.saveThumbnail(fileName(author, p.id), it) }
        val linkImagePath = link?.image?.let { media.saveLinkImage(fileName(author, p.id), it) }
        // Fotos in hoher Qualität: genau ein Angebot je Foto, sonst bleiben die Fotos aus dem Umschlag alles.
        val offers = if (boost != null) boost.photos else p.photos
        val imageCount = if (imageBytes != null) 1 + Feeds.decodeMedia(moreMedia).size else 0
        val photoFiles = if (Feeds.photoOffersFit(offers, imageCount)) registerPhotos(offers, p.id) else null
        // Umfrage: nur mit Frage und nicht an Kommentaren. An einem Abbild gilt, was hier zum Original schon bekannt ist.
        val poll = Feeds.validPoll(if (boost != null) boost.poll else p.poll).takeIf { text != null && p.reply == null }
        val known = if (boost != null && poll != null) resolve(boost.author, boost.id)?.takeIf { it.pollOptions != null } else null
        val entity = FeedPostEntity(
            authorKey = author,
            id = p.id,
            authorName = authorName,
            at = Feeds.clampTime(p.sentAt, now),
            receivedAt = now,
            text = text,
            mediaPath = mediaPath,
            width = (if (fileId != null) offer.width else boost?.width ?: p.width).coerceIn(0, 10_000),
            height = (if (fileId != null) offer.height else boost?.height ?: p.height).coerceIn(0, 10_000),
            fileId = fileId,
            durationMs = if (fileId != null) offer.durationMs.coerceIn(0, Feeds.MAX_RECEIVED_VIDEO_MS.toInt()) else 0,
            moreMedia = moreMedia,
            linkUrl = link?.url,
            linkTitle = link?.title,
            linkDescription = link?.description,
            linkImagePath = linkImagePath,
            replyAuthor = p.reply?.author,
            replyId = p.reply?.id,
            boostAuthor = boost?.author,
            boostId = boost?.id,
            boostName = boost?.name?.take(MAX_NAME)?.ifBlank { null },
            boostAt = boost?.let { Feeds.clampTime(it.sentAt, now) } ?: 0,
            via = via,
            quoteAuthor = p.quote?.author,
            quoteId = p.quote?.id,
            comment = if (boost != null) Feeds.cleanText(p.text) else null,
            sentAt = boost?.sentAt ?: p.sentAt,
            auth = FeedAuth.encode(signature.takeIf { valid }),
            // Nur am Beitrag selbst – ein Abbild trägt keine (sie wären dort nicht geprüft).
            mentions = if (boost == null) Mentions.encode(Mentions.clean(p.mentions.filter { it.id != Mention.ALL }, text, Feeds.MAX_MENTIONS)) else null,
            tags = Feeds.encodeTags(Feeds.tags(text)),
            pollOptions = Feeds.encodeOptions(poll?.options.orEmpty()),
            pollEndsAt = poll?.endsAt ?: 0,
            pollMulti = poll?.multi == true,
            // Vorzeitig beendet: was der Absender nennt bzw. was hier zum Original schon bekannt ist – nie später als jetzt.
            pollClosedAt = listOfNotNull(poll?.closedAt, known?.pollClosedAt).filter { it > 0 }.minOrNull()?.coerceAtMost(now) ?: 0,
            pollCounts = known?.pollCounts,
            pollVoters = known?.pollVoters ?: 0,
            myVote = known?.myVote ?: Feeds.NO_VOTES,
            votedAt = known?.votedAt ?: 0,
            photoFiles = photoFiles,
        )
        if (feed.insert(entity) == -1L) {
            media.delete(mediaPath)
            media.delete(linkImagePath)
            Feeds.decodeMedia(moreMedia).forEach { media.delete(it.path) }
            releaseFiles(Feeds.decodeFiles(photoFiles) + listOfNotNull(fileId))
            return null
        }
        // Verfasser, der hier kein Kontakt ist: Name und kleines Profilbild vom Teilenden bzw. Weiterreichenden merken.
        if (boost != null) learn(boost.author, boost.name, boost.avatar) else if (via != null) learn(author, authorName, p.author?.avatar)
        return entity
    }

    /** Reaktion von [sender] auf einen meiner Beiträge. */
    suspend fun receiveLike(sender: String, p: Payload.FeedLike) {
        if (p.author != myKey || !Feeds.validId(p.id) || identities.isMine(sender) || contacts.get(sender)?.blocked == true) return
        lock.withLock {
            feed.get(myKey, p.id) ?: return
            val old = feed.like(p.id, sender)
            if (!Feeds.newer(p.at, old?.at ?: 0)) return
            feed.upsertLike(FeedLikeEntity(p.id, sender, p.liked, p.at, Feeds.reaction(p.emoji)))
        }
        recount(p.id)
        if (p.liked) notice(Notifier.FEED_REACTION, sender, null, myKey, p.id, Feeds.reaction(p.emoji))
    }

    /** Stand eines Beitrags von [sender] (Herzen, Kommentare). */
    suspend fun receiveStats(sender: String, p: Payload.FeedStats) {
        if (!Feeds.validId(p.id) || identities.isMine(sender) || p.at <= 0) return
        val replies = p.replies.coerceIn(0, MAX_COUNT)
        // Je Emoji; ein Stand ohne Aufschlüsselung zählt alle als Herz.
        val counts = p.reactions.take(MAX_REACTION_KINDS).map { Feeds.reaction(it.emoji) to it.count.coerceIn(0, MAX_COUNT) }
            .groupBy({ it.first }, { it.second }).map { it.key to it.value.sum() }
            .ifEmpty { listOfNotNull((Feeds.DEFAULT_REACTION to p.likes.coerceIn(0, MAX_COUNT)).takeIf { it.second > 0 }) }
        val likes = counts.sumOf { it.second }.coerceIn(0, MAX_COUNT)
        val reactions = Feeds.encodeReactions(counts)
        // Umfrage: Stimmen je Antwort; ohne Angabe (keine Umfrage, ältere Version) bleibt der Stand, wie er ist.
        val votes = Feeds.encodeCounts(p.votes.take(Feeds.MAX_POLL_OPTIONS).map { it.coerceIn(0, MAX_COUNT) })
        val voters = p.voters.coerceIn(0, MAX_COUNT)
        feed.get(sender, p.id)?.takeIf { p.at > it.statsAt }?.let {
            feed.setStats(sender, p.id, likes, replies, reactions, p.at)
            if (votes != null) feed.setPollCounts(sender, p.id, votes, voters)
        }
        if (votes != null) feed.setBoostPollCounts(sender, p.id, votes, voters, p.at)
        feed.setBoostStats(sender, p.id, likes, replies, reactions, p.at)
    }

    /** [sender] hat eigene Beiträge gelöscht – oder Kommentare, die er weitergereicht hatte. */
    suspend fun receiveDelete(sender: String, d: Payload.FeedDelete) {
        val ids = d.ids.take(Feeds.MAX_DELETE).filter { Feeds.validId(it) }
        if (ids.isEmpty() || identities.isMine(sender)) return
        val own = ids.mapNotNull { feed.get(sender, it) }
        // Auch Kommentare anderer unter seinen Beiträgen: Die darf er entfernen – egal, auf welchem Weg sie hierher kamen.
        remove((own + feed.relayedBy(sender, ids) + feed.commentsUnder(sender, ids)).distinctBy { it.authorKey + "/" + it.id })
        // Kommentare unter meinen Beiträgen: neu zählen und das Löschen an meine Follower weiterreichen.
        val mine = own.filter { it.replyAuthor == myKey }
        if (mine.isEmpty()) return
        mine.mapNotNull { it.replyId }.distinct().forEach { recount(it) }
        if (!identities.local.isPrimary) return
        val targets = followers().filter { it != sender && !identities.isMine(it) }
        outbox.announce(outbox.sealToChat(null, targets, Payload.FeedDelete(mine.map { it.id }), messageId = Feeds.envelopeTag(mine.first().id)).all)
    }

    // ---------------------------------------------------------------- Von einem anderen eigenen Gerät

    /** Eigener Beitrag bzw. Kommentar, den ein anderes eigenes Gerät gepostet hat. */
    suspend fun receiveOwnPost(p: Payload.FeedPost) {
        if (!Feeds.validId(p.id) || p.author != null || !Feeds.hasContent(p)) return
        val stored = store(myKey, null, p, via = null, now = System.currentTimeMillis()) ?: return
        if (stored.replyAuthor == myKey) stored.replyId?.let { recount(it) }
    }

    suspend fun receiveOwnDelete(d: Payload.FeedDelete) {
        val ids = d.ids.take(Feeds.MAX_DELETE).filter { Feeds.validId(it) }
        // Eigene Beiträge – und fremde Kommentare, die ein anderes eigenes Gerät unter eigenen Beiträgen entfernt hat.
        val own = (ids.mapNotNull { feed.get(myKey, it) } + feed.commentsUnder(myKey, ids)).distinctBy { it.authorKey + "/" + it.id }
        remove(own)
        own.filter { it.replyAuthor == myKey }.mapNotNull { it.replyId }.distinct().forEach { recount(it) }
    }

    /** Anderswo gefolgt bzw. entfolgt ([key] = das Konto). Die Bestätigung des Kontos kommt an alle eigenen Geräte. */
    suspend fun receiveOwnFollow(key: String, p: Payload.FeedFollow) {
        if (!Feeds.validKey(key) || identities.isMine(key)) return
        lock.withLock {
            val old = feed.person(key) ?: FeedPersonEntity(key)
            if (!Feeds.newer(p.at, old.followingAt)) return
            feed.upsertPerson(old.copy(following = if (p.follow) FeedFollowState.FOLLOWING else FeedFollowState.NONE, followingAt = p.at))
        }
        if (!p.follow) forget(key)
    }

    /** Anderswo reagiert bzw. die Reaktion zurückgenommen. */
    suspend fun receiveOwnLike(p: Payload.FeedLike) {
        if (!Feeds.validKey(p.author) || !Feeds.validId(p.id) || p.at <= 0) return
        feed.setLiked(p.author, p.id, p.liked, if (p.liked) Feeds.reaction(p.emoji) else null, p.at)
        // Am eigenen Beitrag zählt die eigene Reaktion wie die der anderen mit.
        if (p.author != myKey) return
        lock.withLock {
            feed.get(myKey, p.id) ?: return
            if (!Feeds.newer(p.at, feed.like(p.id, myKey)?.at ?: 0)) return
            feed.upsertLike(FeedLikeEntity(p.id, myKey, p.liked, p.at, Feeds.reaction(p.emoji)))
        }
        recount(p.id)
    }

    // ---------------------------------------------------------------- Zählen

    /** Eigenen Beitrag [id] neu zählen und den Stand – gebündelt – an die Follower. */
    private suspend fun recount(id: String, force: Boolean = false) {
        val post = feed.get(myKey, id) ?: return
        val counts = feed.reactionCounts(id).map { it.emoji to it.count }
        val likes = counts.sumOf { it.second }
        val reactions = Feeds.encodeReactions(counts)
        val replies = feed.countReplies(myKey, id)
        val options = Feeds.decodeOptions(post.pollOptions).size
        val cast = if (options > 0) feed.votes(id) else emptyList()
        val votes = if (options > 0) Feeds.encodeCounts(Feeds.tally(options, cast)) else null
        // [force]: der Stand geht auch unverändert noch einmal raus (nach dem Beenden der Umfrage – als Endstand).
        if (!force && likes == post.likes && replies == post.replies && reactions == post.reactions && votes == post.pollCounts && cast.size == post.pollVoters) return
        val at = Feeds.nextAt(post.statsAt, System.currentTimeMillis())
        feed.setStats(myKey, id, likes, replies, reactions, at)
        if (options > 0) {
            feed.setPollCounts(myKey, id, votes, cast.size)
            // Auch an Abbildern meines Beitrags, die andere geteilt haben und die hier liegen.
            feed.setBoostPollCounts(myKey, id, votes, cast.size, Long.MAX_VALUE)
        }
        if (!identities.local.isPrimary) return
        pendingStats[id]?.cancel()
        pendingStats[id] = scope.launch {
            // Je mehr Follower, desto länger gesammelt: Ein Stand kostet einen Umschlag je Follower.
            delay(STATS_DELAY_MS + (feed.followers().size * STATS_DELAY_PER_FOLLOWER_MS).coerceAtMost(STATS_DELAY_MAX_MS))
            pendingStats.remove(id)
            val now = feed.get(myKey, id) ?: return@launch
            val targets = followers().filterNot { identities.isMine(it) }
            val answers = Feeds.decodeOptions(now.pollOptions).size
            val stats = Payload.FeedStats(
                id, now.likes, now.replies, now.statsAt, Feeds.decodeReactions(now.reactions).map { FeedReactionCount(it.first, it.second) },
                votes = if (answers > 0) Feeds.decodeCounts(now.pollCounts, answers) else emptyList(),
                voters = now.pollVoters,
            )
            runCatching { outbox.announce(outbox.sealToChat(null, targets, stats, messageId = Feeds.envelopeTag(id)).all) }
                .onFailure { Log.w(TAG, "Stand von ${id.take(8)} nicht verteilt", it) }
        }
    }

    // ---------------------------------------------------------------- Teilen in den Chat

    /** Text und Linkvorschau, mit denen [post] als gewöhnliche Nachricht in einen Chat geht ([Feeds.shareUrl]). */
    suspend fun shareMessage(post: FeedPostEntity): Pair<String, LinkPreviewInfo> {
        val name = if (post.isBoost) post.boostName ?: nameOf(post.targetAuthor, null) else nameOf(post.authorKey, post.authorName)
        val url = Feeds.shareUrl(post.targetAuthor, post.targetId)
        val image = withContext(Dispatchers.Default) {
            (media.read(post.mediaPath) ?: media.read(post.linkImagePath))?.let { runCatching { LinkPreviewImages.fit(it) }.getOrNull() }
        }
        // Ein Video (kein GIF) trägt „▶“ vor dem Text, damit die Karte im Chat es zu erkennen gibt.
        val isVideo = post.fileId?.let { db.files().get(it)?.mime?.startsWith("video/") } == true
        val text = if (isVideo) listOfNotNull("▶", post.text).joinToString(" ") else post.text
        return Feeds.shareText(url) to Feeds.sharePreview(url, name, text, image)
    }

    // ---------------------------------------------------------------- Hilfen

    /** Kleines Profilbild von [key], wie es hier vorliegt – zum Mitgeben beim Teilen und Weiterreichen. */
    private suspend fun thumbOf(key: String): ByteArray? = runCatching {
        withContext(Dispatchers.IO) { media.groupThumb(contacts.get(key)?.avatarPath, MAX_AVATAR_BYTES) }
    }.getOrNull()

    /**
     * [key] ist hier vielleicht kein Kontakt: als ungespeicherten Kontakt anlegen (wie Gruppenmitglieder) und – solange sein
     * eigenes Profil nie ankam – [name] und das mitgeschickte [avatar] eintragen. Sein echtes Profil ersetzt beides später.
     */
    private suspend fun learn(key: String, name: String?, avatar: ByteArray?) {
        if (!Feeds.validKey(key) || identities.isMine(key)) return
        runCatching {
            val known = contacts.get(key)
            val shown = name?.trim()?.take(MAX_NAME).orEmpty()
            if (known == null) contacts.insertIgnore(eu.threedns.meshup.data.db.ContactEntity(key = key, name = shown, createdAt = System.currentTimeMillis()))
            else if (shown.isNotEmpty()) feed.setStrangerName(key, shown)
            val bytes = avatar?.takeIf { it.isNotEmpty() && it.size <= MAX_AVATAR_BYTES * 2 && contacts.get(key)?.avatarPath == null } ?: return
            val (path, hash) = withContext(Dispatchers.IO) { media.saveAvatar("feed_" + key.take(16), bytes) }
            if (feed.setStrangerAvatar(key, path, hash) == 0) media.delete(path)
        }.onFailure { Log.w(TAG, "Profilbild von ${key.take(8)} nicht übernommen", it) }
    }

    /** Anzeigename von [key]: ich selbst, der Kontakt, sonst [hint] bzw. die Kurz-ID. */
    suspend fun nameOf(key: String, hint: String?): String {
        if (key == myKey) return settings.profile.value.name.ifBlank { "~" + key.take(8) }
        return contacts.get(key)?.displayName()?.ifBlank { null } ?: hint?.ifBlank { null } ?: ("~" + key.take(8))
    }

    private suspend fun payloadOf(post: FeedPostEntity): Payload.FeedPost {
        val file = videoOffer(post)
        val image = media.read(post.mediaPath).takeIf { post.fileId == null }
        val link = post.linkUrl?.let { LinkPreviewInfo(it, post.linkTitle, post.linkDescription, media.read(post.linkImagePath)) }
        val more = readMore(post)
        // In hoher Qualität gehen auch beim Nachliefern nur Vorschau und Angebot mit – die Datei holt sich, wer sie ansieht.
        val photos = photoOffers(post, complete = false).orEmpty()
        val poll = Feeds.pollOf(post)
        if (post.isBoost) {
            val boost = FeedBoost(
                post.boostAuthor!!, post.boostName.orEmpty(), post.boostId!!, post.sentAt.takeIf { it > 0 } ?: post.boostAt, post.text, image, post.width,
                post.height, link, more, file, FeedAuth.decode(post.auth), thumbOf(post.boostAuthor), poll, photos,
            )
            return Payload.FeedPost(post.id, post.at, post.comment, boost = boost)
        }
        // Eigene Beiträge aus der Zeit vor den Signaturen bekommen ihre jetzt (die Zeit von damals bleibt).
        val sentAt = post.sentAt.takeIf { it > 0 } ?: post.at
        val auth = FeedAuth.decode(post.auth)
            ?: signOwn(FeedAuth.message(myKey, post.id, sentAt, post.text, listOfNotNull(image) + more.map { it.bytes }, file, null, null, poll, photos))
        return Payload.FeedPost(
            post.id, sentAt, post.text, image = image, width = post.width, height = post.height, link = link, images = more, file = file, auth = auth,
            poll = poll, photos = photos,
        )
    }

    private suspend fun remove(list: List<FeedPostEntity>, clearShared: Boolean = true) {
        list.forEach { p ->
            media.delete(p.mediaPath)
            media.delete(p.linkImagePath)
            Feeds.decodeMedia(p.moreMedia).forEach { media.delete(it.path) }
            feed.delete(p.authorKey, p.id)
            // In Chats geteilt: Die Karte dort zeigt den Inhalt nicht weiter (ein Abbild lässt das Original unberührt).
            if (!p.isBoost && clearShared) {
                val url = Feeds.shareUrl(p.authorKey, p.id)
                runCatching {
                    feed.sharedImages(url).forEach { media.delete(it) }
                    feed.clearShared(url)
                }.onFailure { Log.w(TAG, "Karten im Chat nicht geleert", it) }
            }
            // Video und Fotos in hoher Qualität gehen erst mit dem letzten Beitrag, der sie zeigt (geteilte Abbilder nutzen
            // dieselbe Datei).
            releaseFiles(listOfNotNull(p.fileId) + Feeds.decodeFiles(p.photoFiles))
            if (p.authorKey == myKey) {
                feed.deleteLikes(p.id)
                feed.deleteVotes(p.id)
                // Kommentare unter einem eigenen Beitrag gehen mit.
                remove(feed.replies(myKey, p.id))
            }
        }
    }

    private fun fileName(author: String, id: String) = "feed_${author.take(8)}_$id"

    companion object {
        private const val TAG = "Feed"
        const val TIMELINE_LIMIT = 500

        /** Erste Seite der Zeitleiste und Schrittweite beim Nachladen. */
        const val TIMELINE_PAGE = 60
        const val FOLLOW_EVERYONE = 0
        const val FOLLOW_CONTACTS = 1

        /** Jede Anfrage einzeln bestätigen (Personen → Anfragen). */
        const val FOLLOW_APPROVE = 2

        /** So lange bleiben fremde Beiträge auf dem Gerät. */
        const val KEEP_MS = 90L * 24 * 3600_000
        private const val SEEN_SYNC_MS = 60_000L
        private const val FOLLOW_TAG = "feed:follow"
        private const val FOLLOW_NOTICE_TAG = "feednote:follow"
        private const val MAX_NAME = 80
        private const val MAX_COUNT = 1_000_000
        private const val MAX_AVATAR_BYTES = 8 * 1024
        private const val MAX_REACTION_KINDS = 24
        private const val LINK_WAIT_MS = 8_000L
        private const val STATS_DELAY_MS = 3_000L
        private const val STATS_DELAY_PER_FOLLOWER_MS = 200L
        private const val STATS_DELAY_MAX_MS = 57_000L
        private const val AUTO_DOWNLOAD_BYTES = 30L * 1024 * 1024
    }
}
