package eu.threedns.meshup.ui.chat

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.audio.PlaybackState
import eu.threedns.meshup.audio.VoiceAnalyzer
import eu.threedns.meshup.audio.VoiceWaveform
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.files.PreparationJobs
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.PreparationProgress
import eu.threedns.meshup.files.TransferInfo
import eu.threedns.meshup.files.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.NetReadMarkRow
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.networks.NetAvatars
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import eu.threedns.meshup.net.LinkPreview
import eu.threedns.meshup.net.LinkPreviewFetcher
import eu.threedns.meshup.net.firstUrl
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
import kotlinx.coroutines.delay
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Broadcasts
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.ContactRequests
import eu.threedns.meshup.data.MentionPeople
import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.util.Strings

data class ChatHeader(
    val title: String,
    val subtitle: String,
    val avatarPath: String?,
    val isGroup: Boolean,
    val online: Boolean,
    val transport: TransportKind?,
    /** Jemand schreibt gerade — der Untertitel erscheint dann in der Akzentfarbe. */
    val typing: Boolean = false,
    /** Dabei wird eine Sprachnachricht aufgenommen – die Tipp-Blase zeigt dann das Mikro. */
    val recording: Boolean = false,
    /** Broadcast-Liste: Megafon statt Profilbild, Untertitel = Empfänger. */
    val isBroadcast: Boolean = false,
)

/**
 * Zustand des offenen Chats – bzw. mit [threadRoot] eines Threads darin (data.Threads, wie bei Element): derselbe Chat-Bildschirm
 * als Unterchat mit der Wurzel oben. Dann zeigt er nur den Thread, liest nur ihn und schickt alles (Text, Medien, Sprachnachrichten,
 * Umfragen, Planen …) in ihn.
 */
class ChatViewModel(private val c: AppContainer, val conversationId: String, val threadRoot: String? = null) : ViewModel(), MediaPreviewSource {
    private val repo = c.repository
    val myKey = c.myKey

    /** Was dieser Bildschirm zeigt: die Haupt-Timeline bzw. den Thread [threadRoot]. */
    val timeline: eu.threedns.meshup.data.Timeline = eu.threedns.meshup.data.Timeline.of(threadRoot)

    /** Eigener Schlüssel in diesem Chat (Pseudonym in anonymen Gruppen). */
    val selfKey: String get() = conversation.value?.selfKey ?: myKey

    /** Name, unter dem man in einer anonymen Gruppe auftritt — sonst null. */
    val anonymousName: StateFlow<String?> by lazy {
        combine(conversation, members) { conv, list ->
            conv?.selfKey?.let { key -> list.firstOrNull { it.memberKey == key }?.name ?: Strings.get(R.string.chat_anonymous) }
        }.state(null)
    }

    private fun <T> Flow<T>.state(initial: T): StateFlow<T> = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initial)

    private val limit = MutableStateFlow(PAGE)

    val conversation: StateFlow<ConversationEntity?> = repo.conversation(conversationId).state(null)

    /**
     * Beendete Ankündigungsgruppe einer aufgelösten MeshUp-Community (docs/communities-meshup.md „Löschen“): statt „kein Mitglied
     * mehr“ der Hinweis, dass die Community aufgelöst wurde.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val communityDissolved: StateFlow<Boolean> = conversation.flatMapLatest { conv ->
        val parent = conv?.parentId?.takeIf { conv.type == ConversationType.GROUP && !conv.active && conv.announce }
        if (parent == null) flowOf(false) else repo.conversation(parent).map { it?.type == ConversationType.COMMUNITY && !it.active }
    }.state(false)

    private val _loaded = MutableStateFlow(false)

    /** Erste Seite geladen — vorher zeigt der Chat nichts, damit die Liste unten (beim Neuesten) beginnt. */
    val loaded: StateFlow<Boolean> = _loaded
    /**
     * Älteste Zeit des geladenen Fensters (data.ChatWindow): Reaktionen, Umfragen, Stimmen, Dateien und „angehört“ beobachten
     * nur ab da statt über den ganzen Verlauf. null = noch nichts geladen.
     */
    private val windowStart = MutableStateFlow<Long?>(null)

    /** Wie viele Nachrichten die begrenzte Abfrage zuletzt lieferte (im Thread: Antworten ohne die Wurzel) – für [canLoadMore]. */
    @Volatile
    private var windowRows = 0

    /**
     * Haupt-Timeline (ohne Thread-Antworten) bzw. im Thread seine Antworten, neueste zuerst – und, sobald alle geladen sind, die
     * Wurzel als älteste (nur aus diesem Chat; fehlt sie, zeigt die Liste „Ursprüngliche Nachricht nicht verfügbar“).
     */
    val messages: StateFlow<List<MessageRow>> = limit.flatMapLatest { lim ->
        val window = if (threadRoot == null) {
            repo.mainMessages(conversationId, lim)
        } else {
            combine(repo.threadMessages(conversationId, threadRoot, lim), repo.messageRow(threadRoot)) { replies, root ->
                windowRows = replies.size
                val own = root?.takeIf { it.message.conversationId == conversationId }
                if (replies.size < lim && own != null) replies + own else replies
            }
        }
        window.onEach { rows ->
            val counted = if (threadRoot == null) rows.size.also { windowRows = it } else windowRows
            val oldest = if (threadRoot == null) rows.lastOrNull() else rows.lastOrNull { it.message.id != threadRoot }
            windowStart.value = eu.threedns.meshup.data.ChatWindow.since(windowStart.value, oldest?.message?.timestamp, counted, lim)
        }
    }
        .onEach { rows ->
            // Sprachnachrichten ohne brauchbare Wellenform: aus der Tondatei nachrechnen (einmal je Nachricht).
            repo.voiceWaves.requestAll(rows.map { it.message })
            unreadKnown.await()
            _loaded.value = true
        }
        .state(emptyList())
    val peer: StateFlow<ContactEntity?> = conversation
        .flatMapLatest { conv -> conv?.peerKey?.let { repo.contact(it) } ?: flowOf(null) }
        .state(null)
    val members: StateFlow<List<GroupMemberEntity>> = repo.groupMembers(conversationId).state(emptyList())

    /** Kontakte der Gruppenmitglieder bzw. der Empfänger einer Broadcast-Liste (Bild, aktueller Name). */
    private val memberContacts: StateFlow<Map<String, ContactEntity>> = members
        .map { list -> list.map { it.memberKey } }
        .distinctUntilChanged()
        .flatMapLatest { keys -> if (keys.isEmpty()) flowOf(emptyList()) else repo.contacts(keys) }
        .map { list -> list.associateBy { it.key } }
        .state(emptyMap())

    /** Netz-Gruppe (Chat über eine Bridge ohne Gegenüber): Der Verlauf zeigt wie in Gruppen das Bild jedes Absenders. */
    private val netGroup: Flow<Boolean> = conversation.map { NetAvatars.isNetGroup(it?.type, it?.peerKey) }.distinctUntilChanged()

    /**
     * Matrix-Gruppe (networks.NetReadMarks): wer bis zu welcher Nachricht gelesen hat, je Nachricht, zuletzt gelesen zuerst –
     * die Profilbilder unter der Nachricht wie bei Element. Leer in anderen Chats und mit eigenen Lesebestätigungen aus.
     */
    val readMarks: StateFlow<Map<String, List<NetReadMarkRow>>> =
        repo.readMarks(conversationId).map { list -> list.groupBy { it.messageId } }.flowOn(Dispatchers.Default).state(emptyMap())

    /** Leser mit Lesestand (x:-IDs) – auch ihre Bilder zeigt der Verlauf. */
    private val readers: Flow<List<String>> = readMarks.map { marks -> marks.values.flatten().map { it.readerKey }.distinct().sorted() }.distinctUntilChanged()

    /** Absender der geladenen Nachrichten einer Netz-Gruppe (x:-IDs) – ihre Bilder zeigt der Verlauf gerade. */
    private val netSenders: Flow<List<String>> = combine(netGroup, messages) { group, rows ->
        if (!group) emptyList() else NetAvatars.netIds(rows.filter { !it.message.outgoing }.map { it.message.senderKey })
    }.distinctUntilChanged()

    /**
     * Kontakte im Netz der Mitglieder und Absender einer Netz-Gruppe: Ihre Bilder liegen in ext_contacts, nicht bei den
     * MeshUp-Kontakten (Fehlerbericht: in WhatsApp-Gruppen nur Initialen).
     */
    private val netPeople: Flow<Map<String, ExtContactEntity>> = combine(netGroup, members, netSenders, readers) { group, list, senders, readers ->
        if (!group) emptyList() else NetAvatars.netIds(list.map { it.memberKey } + senders + readers)
    }.distinctUntilChanged()
        .flatMapLatest { ids -> NetAvatars.observe(ids, c.db.net()::observeExtContactsIn) }
        .map { list -> list.associateBy { it.id } }

    /**
     * Wen man in diesem Chat erwähnen kann bzw. wer in den Blasen erwähnt ist (MentionPeople) – nur in Gruppen und
     * Netz-Gruppen; sonst leer. Anonyme Mitglieder nur mit ihrem Namen in der Gruppe.
     */
    val mentionPeople: StateFlow<Map<String, MentionPerson>> = combine(conversation, members, memberContacts, netPeople) { conv, list, contacts, ext ->
        val group = conv?.type == ConversationType.GROUP || conv?.type == ConversationType.NETWORK && conv.peerKey == null
        if (!group) emptyMap() else MentionPeople.of(list, contacts, ext, c.identities::isMine, c.networks::identifiersOf)
    }
        .flowOn(Dispatchers.Default)
        .state(emptyMap())

    /** Bin ich mit [id] gemeint (meine Identität in diesem Chat bzw. „@alle“, util.Mentions.isMe)? */
    fun isMe(id: String): Boolean = Mentions.isMe(id, selfKey, myKey, c.identities.local::isOwnKey)

    /** Profilbilder der Gruppenmitglieder (soweit sie sie mit uns teilen) – in Netz-Gruppen die der Kontakte im Netz. */
    val memberAvatars: StateFlow<Map<String, String?>> = combine(memberContacts, netPeople, netSenders, readers) { contacts, ext, senders, readers ->
        // Geholt wird erst, was zu sehen ist: die Bilder der Absender im geladenen Verlauf und der Leser darunter.
        // Networks.ensureAvatar holt nur fehlende, jedes nur einmal gleichzeitig und nach einem Fehlschlag erst nach einer Pause wieder.
        for (key in senders + readers) ext[key]?.let { c.networks.ensureAvatar(it) }
        NetAvatars.merge(contacts.mapValues { it.value.avatarPath }, ext)
    }
        // Nicht im Hauptthread: ensureAvatar schaut nach den Dateien, und ext_contacts ändert sich oft (Online-Status).
        .flowOn(Dispatchers.Default)
        .state(emptyMap())

    /**
     * Broadcast-Liste, die niemanden erreicht – ohne Empfänger oder alle blockiert: Dann steht statt
     * des Eingabefelds dieser Hinweis (Text-ID). Sonst null, auch solange noch nichts geladen ist.
     */
    val broadcastNotice: StateFlow<Int?> = combine(conversation, repo.groupMembers(conversationId), memberContacts) { conv, list, contacts ->
        when {
            conv?.type != ConversationType.BROADCAST -> null
            list.isEmpty() -> R.string.bc_no_recipients_notice
            list.all { contacts[it.memberKey]?.blocked == true } -> R.string.bc_all_blocked_notice
            else -> null
        }
    }.state(null)
    val playback: StateFlow<PlaybackState> = c.voicePlayer.state
    val recordingLevels = c.voiceRecorder.levels
    val recordingElapsed = c.voiceRecorder.elapsed
    val settings = c.settings.settings
    /** Abfrage ab der ältesten geladenen Nachricht ([windowStart]); neu nur, wenn sich diese Zeit ändert (beim Nachladen). */
    private fun <T> windowed(source: (Long) -> Flow<T>): Flow<T> = windowStart.filterNotNull().distinctUntilChanged().flatMapLatest(source)

    val files: StateFlow<Map<String, FileStatus>> =
        windowed { since -> repo.files(conversationId, since) }.map { list -> list.associateBy { it.fileId } }.state(emptyMap())
    val transfers: StateFlow<Map<String, TransferInfo>> = c.transfers.progress
    val reactions: StateFlow<Map<String, List<ReactionEntity>>> =
        windowed { since -> repo.reactions(conversationId, since) }.map { list -> list.groupBy { it.messageId } }.state(emptyMap())
    val polls: StateFlow<Map<String, eu.threedns.meshup.data.db.PollEntity>> =
        windowed { since -> repo.polls(conversationId, since) }.map { list -> list.associateBy { it.messageId } }.state(emptyMap())
    val pollVotes: StateFlow<Map<String, List<eu.threedns.meshup.data.db.PollVoteEntity>>> =
        windowed { since -> repo.pollVotes(conversationId, since) }.map { list -> list.groupBy { it.messageId } }.state(emptyMap())

    /**
     * Netz-Chat, dessen Umfrageergebnisse über die Bridge kommen (Bridge-Link 1.21, pollresults.v1 – Telegram): je Umfrage das
     * zuletzt geholte Ergebnis (nur im Speicher); null = in diesem Chat nicht (dann zählen die einzelnen Stimmen).
     */
    val netPollResults: StateFlow<Map<String, eu.threedns.meshup.networks.NetPollResult>?> =
        combine(conversation, c.networks.pollResults) { conv, results -> results.takeIf { c.networks.hasPollResults(conv) } }.state(null)

    /** Ergebnis einer solchen Umfrage nachfragen – höchstens alle 30 s je Umfrage, mit [force] sofort („Stimmen ansehen“). */
    fun refreshPollResults(messageId: String, force: Boolean = false) = c.networks.refreshPollResults(conversationId, messageId, force)

    /** Eigene Sprachnachrichten, die alle Empfänger abgespielt haben – das Mikrofon an der Blase wird blau. */
    val heardVoice: StateFlow<Set<String>> = windowed { since -> repo.heardVoice(conversationId, since) }.state(emptySet())

    /** Status, auf die geladene Nachrichten zeigen (Antworten auf einen Status, geteilte Status) – nicht alle Status. */
    private val storyIds: Flow<List<String>> =
        messages.map { rows -> rows.mapNotNull { it.message.storyId }.distinct().sorted() }.distinctUntilChanged()

    /** Status nach ID – für Antworten auf einen Status (Zitat mit Vorschau) und geteilte Status (data.SharedStories). */
    val stories: StateFlow<Map<String, eu.threedns.meshup.data.db.StoryEntity>> = storyIds
        .flatMapLatest { ids ->
            when {
                ids.isEmpty() -> flowOf(emptyList())
                // Sehr viele (weit zurückgeladen): dann eben alle, statt die Liste der Parameter zu sprengen.
                ids.size > MAX_STORY_IDS -> c.stories.observeAll()
                else -> c.db.stories().observeByIds(ids)
            }
        }
        .map { list -> list.associateBy { it.id } }.state(emptyMap())

    /**
     * Kontakte nach Schlüssel – für geteilte Status: Name und Bild des Verfassers, und ob er blockiert ist. Nur die Verfasser
     * der Status oben, nicht alle Kontakte (die änderten sich mit jeder Online-Meldung).
     */
    val contactsByKey: StateFlow<Map<String, eu.threedns.meshup.data.db.ContactEntity>> = stories
        .map { byId -> byId.values.map { it.authorKey }.distinct().sorted() }
        .distinctUntilChanged()
        .flatMapLatest { keys -> if (keys.isEmpty()) flowOf(emptyList()) else repo.contacts(keys) }
        .map { list -> list.associateBy { it.key } }.state(emptyMap())

    // Im App-Bereich wie Fotos und Dateien: Wer gleich nach dem Senden den Chat verlässt, bricht es nicht ab.
    fun sendPoll(question: String, options: List<String>, multiple: Boolean, endsAt: Long? = null) =
        c.appScope.launch(Dispatchers.Main.immediate) { repo.sendPoll(conversationId, question, options, multiple, endsAt, threadRoot) }

    // ---------------------------------------------------------------- Threads (data.Threads)

    /** Threads dieses Chats (Zusammenfassungen unter den Wurzeln, „Threads“ im Menü, ungelesene Antworten). */
    val threadSummaries: StateFlow<List<eu.threedns.meshup.data.db.ThreadSummaryRow>> =
        repo.threadSummaries(conversationId).flowOn(Dispatchers.Default).state(emptyList())

    /** Zusammenfassung je Wurzel. */
    val threadsByRoot: StateFlow<Map<String, eu.threedns.meshup.data.db.ThreadSummaryRow>> =
        threadSummaries.map { list -> list.associateBy { it.root } }.state(emptyMap())

    /** Ungelesene Antworten in allen Threads des Chats (Zahl an „Threads“, Punkt am ⋮). */
    val threadUnread: StateFlow<Int> = threadSummaries.map { list -> list.sumOf { it.unread } }.distinctUntilChanged().state(0)

    /** Kann dieser Chat Threads (MeshUp-Chats ja, Broadcast-Listen nie, Netz-Chats laut caps.thread)? */
    val threadsAllowed: StateFlow<Boolean> = conversation.map { repo.threadsAllowed(it) }.distinctUntilChanged().state(false)

    /** Wurzel des Threads, in dem [messageId] steht (null = Haupt-Timeline bzw. unbekannt) – für Sprünge in den Thread. */
    suspend fun threadOf(messageId: String): String? = repo.getMessage(messageId)?.takeIf { it.conversationId == conversationId }?.threadRootId

    /** Steht [messageId] dort, wo dieser Bildschirm ist (Haupt-Timeline bzw. dieser Thread samt Wurzel)? null = unbekannt. */
    suspend fun isHere(messageId: String): Boolean? =
        repo.getMessage(messageId)?.takeIf { it.conversationId == conversationId }?.let { repo.inTimeline(it, timeline) }

    /** Eigene Umfrage beenden: Endstand an alle im Chat (siehe ChatRepository.closePoll). */
    fun closePoll(messageId: String) = viewModelScope.launch { repo.closePoll(messageId) }

    fun vote(messageId: String, choices: Set<Int>) = viewModelScope.launch { repo.vote(messageId, choices) }

    // ---------------------------------------------------------------- Suche im Chat

    /** null = keine Suche aktiv. */
    val searchQuery = MutableStateFlow<String?>(null)
    val searchResults: StateFlow<List<String>> = searchQuery
        .debounce(200)
        .mapLatest { q -> if (q.isNullOrBlank()) emptyList() else repo.search(conversationId, q, timeline) }
        .state(emptyList())
    val searchIndex = MutableStateFlow(0)

    /** Sorgt dafür, dass [messageId] in der geladenen Liste steckt (ältere Seiten nachladen). */
    suspend fun ensureLoaded(messageId: String) {
        val position = repo.positionOf(conversationId, messageId, timeline)
        if (position >= limit.value - 5) limit.value = position + PAGE / 2
    }

    fun react(messageId: String, emoji: String?) = viewModelScope.launch { repo.react(messageId, emoji) }

    fun setStarred(ids: List<String>, starred: Boolean) = viewModelScope.launch { repo.setStarred(ids, starred) }

    // ---------------------------------------------------------------- Angepinnte Nachrichten

    /** Uhr für abgelaufene Pins – sie verschwinden ohne neue Daten aus der Leiste. */
    private val clock = kotlinx.coroutines.flow.flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(PIN_CLOCK_MS)
        }
    }

    /** Laufende angepinnte Nachrichten, neueste zuerst. */
    val pins: StateFlow<List<eu.threedns.meshup.data.db.PinnedRow>> =
        combine(repo.pinned(conversationId), clock) { list, now -> list.filter { it.pinUntil > now } }.state(emptyList())

    /** Darf ich hier anpinnen und lösen? Gruppen können das auf Admins beschränken. */
    val canPin: Boolean
        get() {
            val conv = conversation.value ?: return false
            // Broadcast-Listen und Netz-Chats (Anpinnen im Netz kommt später): nicht anbieten.
            if (conv.type == ConversationType.BROADCAST || conv.type == ConversationType.NETWORK) return false
            if (conv.type != ConversationType.GROUP) return peer.value?.blocked != true
            if (!conv.active) return false
            val me = members.value.firstOrNull { it.memberKey == selfKey } ?: return false
            return eu.threedns.meshup.data.Pins.mayPin(group = true, member = true, admin = me.admin, adminsOnly = conv.pinAdminsOnly)
        }

    /** Anpinnen ([durationMs] > 0) bzw. lösen (0); [onResult] false = nicht erlaubt. */
    fun setPinned(messageId: String, durationMs: Long, onResult: (Boolean) -> Unit = {}) = viewModelScope.launch {
        onResult(repo.setPinned(messageId, durationMs))
    }

    /** Bearbeiten; [onResult] bekommt die Meldung, falls es nicht geklappt hat (null = geändert bzw. nichts zu ändern). */
    fun editMessage(messageId: String, text: String, mentions: List<Mention> = emptyList(), onResult: (String?) -> Unit) = viewModelScope.launch {
        onResult(editProblem(repo.edit(messageId, text, mentions)))
    }

    /** Meldung zu einer gescheiterten Bearbeitung – in Netz-Chats mit Namen und Frist des Netzes. */
    private fun editProblem(result: ChatRepository.EditResult): String? {
        val net = conversation.value?.takeIf { it.type == eu.threedns.meshup.data.db.ConversationType.NETWORK }
        val name = net?.let { c.networks.displayName(it.network) }.orEmpty()
        return when (result) {
            ChatRepository.EditResult.OK, ChatRepository.EditResult.UNCHANGED, ChatRepository.EditResult.EMPTY -> null
            ChatRepository.EditResult.TOO_LATE -> if (net != null) {
                val maxAge = eu.threedns.meshup.networks.NetCaps.parse(net.capabilities, net.network).editMaxAgeMs
                Strings.get(R.string.net_edit_too_late, name, ChatRepository.timerLabel(maxAge))
            } else {
                Strings.get(R.string.chat_edit_too_late)
            }
            ChatRepository.EditResult.UNSUPPORTED -> Strings.get(R.string.net_edit_unsupported, name)
            ChatRepository.EditResult.FAILED -> Strings.get(R.string.chat_edit_failed)
        }
    }

    data class Preparing(val label: String, val progress: Float)

    /** Was dieser Chat selbst gerade vorbereitet (mit den genauen Schritten vom ChatRepository). */
    private val _preparing = MutableStateFlow<Preparing?>(null)

    /**
     * Fortschrittskarte über dem Eingabefeld: was dieser Chat selbst vorbereitet, sonst was sonst für ihn läuft –
     * nach dem Wiederkommen (etwa über die Benachrichtigung „Video wird vorbereitet …“), bei „Erneut senden“, vom
     * Computer oder aus dem Teilen an diesen Chat. Der Stand wird bei jeder Änderung frisch gelesen, nicht
     * zwischengespeichert – so bleibt die Karte nicht stehen, wenn es gerade fertig wurde.
     */
    val preparing: StateFlow<Preparing?> = combine(_preparing, c.mediaPrep.changes) { own, _ ->
        own ?: c.mediaPrep.progressIn(conversationId)?.let { Preparing(PreparationProgress.label(it, eu.threedns.meshup.data.AppTexts), it.fraction) }
    }.state(null)
    private var prepareJob: Job? = null
    val myAvatar = c.settings.profile.map { it.avatarPath }.state(c.settings.profile.value.avatarPath)
    val myName = c.settings.profile.map { it.name }.state(c.settings.profile.value.name)

    private data class Live(
        val peers: List<eu.threedns.meshup.mesh.ConnectedPeer>,
        val typing: Map<String, eu.threedns.meshup.mesh.TypingState>,
        val presence: Map<String, eu.threedns.meshup.mesh.PeerPresence>,
        val settings: eu.threedns.meshup.data.AppSettings,
        /** Nur damit der Kopf bei einem Sprachwechsel neu gebildet wird. */
        val locale: java.util.Locale,
    )

    private val live = combine(c.engine.peers, c.engine.typing, c.engine.presence, c.settings.settings, Strings.locale, ::Live)

    private val baseHeader: Flow<ChatHeader> = combine(conversation, peer, members, memberContacts, live) { conv, contact, members, contacts, live ->
        val (peers, typing, presence, settings, _) = live
        val isGroup = conv?.type == ConversationType.GROUP
        if (conv?.type == ConversationType.NETWORK) {
            // Netz-Chat: Name laut Bridge, Untertitel „über …“ (siehe [header]); keine Präsenz, kein Profilbild (kommt später).
            ChatHeader(
                title = conv.title?.takeIf { it.isNotBlank() } ?: conv.peerKey?.let { repo.displayName(it) } ?: Strings.get(R.string.chat_group),
                subtitle = "",
                avatarPath = null,
                isGroup = conv.peerKey == null,
                online = false,
                transport = null,
            )
        } else if (conv?.type == ConversationType.BROADCAST) {
            // Wie bei WhatsApp: Name der Liste („3 Empfänger“), darunter die Empfänger.
            val names = members.map { m -> contacts[m.memberKey]?.displayName() ?: m.name.ifBlank { ChatRepository.fallbackName(m.memberKey) } }
            ChatHeader(
                title = Broadcasts.title(conv.title, members.size),
                subtitle = Broadcasts.recipientLine(names),
                avatarPath = null,
                isGroup = false,
                online = false,
                transport = null,
                isBroadcast = true,
            )
        } else if (isGroup) {
            val active = typing.filter { it.value.groupId == conversationId }
            val recorders = active.filter { it.value.recording }.keys
            val typers = active.keys - recorders
            val nameOf = { k: String -> members.firstOrNull { it.memberKey == k }?.name ?: Strings.get(R.string.chat_someone) }
            val names = members.filter { !c.identities.isMine(it.memberKey) }.map { m -> m.name.ifBlank { "~" + m.memberKey.take(8) } }
            val subtitle = when {
                !conv.active && conv.groupVersion == 0L -> Strings.get(R.string.chat_header_waiting)
                !conv.active && conv.groupVersion == -1L -> Strings.get(R.string.chat_header_rejected)
                !conv.active && communityDissolved.value -> Strings.get(R.string.chat_header_dissolved)
                !conv.active -> Strings.get(R.string.chat_header_not_member)
                // Wie bei WhatsApp: Aufnehmen hat Vorrang vor Tippen.
                recorders.isNotEmpty() -> Strings.plural(R.plurals.chat_header_group_recording, recorders.size, recorders.joinToString { nameOf(it) })
                typers.isNotEmpty() -> Strings.plural(R.plurals.chat_header_group_typing, typers.size, typers.joinToString { nameOf(it) })
                else -> (names + Strings.get(R.string.chat_you)).joinToString()
            }
            val someoneTyping = conv.active && active.isNotEmpty()
            ChatHeader(
                conv.title ?: Strings.get(R.string.chat_group), subtitle, conv.avatarPath, true, false, null,
                typing = someoneTyping, recording = someoneTyping && recorders.isNotEmpty(),
            )
        } else {
            val key = conv?.peerKey
            // Mehrgeräte: verbunden mit irgendeinem Gerät des Kontos (das beste zuerst).
            val link = peers.filter { it.account == key }.maxByOrNull { it.transport.medium }
            val peerTyping = key != null && typing[key]?.groupId == null && typing.containsKey(key)
            val subtitle = when {
                peerTyping && typing[key]?.recording == true -> Strings.get(R.string.chat_header_recording)
                peerTyping -> Strings.get(R.string.chat_header_typing)
                else -> eu.threedns.meshup.ui.components.PresenceText.status(key, contact, presence, settings)
            }
            ChatHeader(
                title = contact?.displayName() ?: key?.let { "~" + it.take(8) } ?: "",
                subtitle = subtitle,
                avatarPath = contact?.avatarPath,
                isGroup = false,
                online = link != null,
                transport = link?.transport,
                typing = peerTyping,
                recording = peerTyping && typing[key]?.recording == true,
            )
        }
    }

    /** Netz-Einzelchat: das Gegenüber (Profilbild vom Gateway, siehe Networks.ensureAvatar; „zuletzt online“). */
    private val netPeer: Flow<eu.threedns.meshup.data.db.ExtContactEntity?> = conversation.flatMapLatest { conv ->
        if (conv?.type != ConversationType.NETWORK || conv.peerKey == null) {
            flowOf(null)
        } else {
            c.db.net().observeExtContact(conv.peerKey).onEach { x -> x?.let { c.networks.ensureAvatar(it) } }
        }
    }.distinctUntilChanged()

    /**
     * Profilbild für den Kopf: im Netz das der Gruppe bzw. des Gegenübers; eine Ankündigungsgruppe ohne eigenes Bild (Netz wie
     * MeshUp) zeigt das ihrer Community – wie bei WhatsApp. Für MeshUp-Gruppen nur dieser Ersatz, sonst null.
     */
    private val headerAvatar: Flow<String?> = combine(conversation, netPeer, c.db.conversations().observeCommunityAvatar(conversationId)) { conv, peer, community ->
        when {
            conv?.type == ConversationType.GROUP -> conv.avatarPath ?: community
            conv?.type != ConversationType.NETWORK -> null
            conv.peerKey == null -> conv.avatarPath ?: community
            else -> peer?.avatarPath
        }
    }.distinctUntilChanged()

    /**
     * Online-Status des Gegenübers im Netz (Bridge-Link 1.4), mit dem Kontakt und den Einstellungen dazu; [live]: Das Netz meldet
     * ihn live (dann kein gemerktes „zuletzt online“ als Ersatz, siehe NetPresenceRules.stored).
     */
    private data class NetLive(
        val presence: Map<String, eu.threedns.meshup.networks.NetPresenceView>,
        val peer: eu.threedns.meshup.data.db.ExtContactEntity?,
        val settings: eu.threedns.meshup.data.AppSettings,
        val live: Boolean,
    )

    private val netLivePresence: Flow<Boolean> = combine(conversation, c.networks.presenceNets) { conv, nets ->
        conv != null && c.networks.livePresence(conv.bridgeKey, conv.network, nets)
    }.distinctUntilChanged()

    private val netLive = combine(c.networks.presence, netPeer, c.settings.settings, netLivePresence, ::NetLive)

    /**
     * Kopf des Chats; in Netz-Chats mit „schreibt …“ (NET_SIGNAL), im Einzelchat mit dem Online-Status wie bei
     * MeshUp-Kontakten (NET_PRESENCE, sonst „über …“), in Gruppen „über …“ und den Teilnehmern.
     */
    val header: StateFlow<ChatHeader> = combine(baseHeader, c.networks.typing, c.networks.networkNames, headerAvatar, netLive) { h, typing, _, avatar, live ->
        val conv = conversation.value?.takeIf { it.type == ConversationType.NETWORK }
            ?: return@combine if (h.isGroup && h.avatarPath == null && avatar != null) h.copy(avatarPath = avatar) else h
        val via = Strings.get(R.string.net_badge_via, c.networks.displayName(conv.network))
        val t = typing[conv.id]
        val subtitle = when {
            t != null && conv.peerKey == null && t.user != null ->
                Strings.plural(if (t.recording) R.plurals.chat_header_group_recording else R.plurals.chat_header_group_typing, 1, repo.displayName(t.user))
            t != null -> Strings.get(if (t.recording) R.string.chat_header_recording else R.string.chat_header_typing)
            conv.peerKey == null -> {
                val names = members.value.filter { !c.identities.isMine(it.memberKey) }.map { m -> m.name.takeIf { it.isNotBlank() } ?: repo.displayName(m.memberKey) }
                if (names.isEmpty()) via else "$via · " + (names + Strings.get(R.string.chat_you)).joinToString()
            }
            c.networks.presenceAllowed(live.settings) -> netPresenceLine(live.presence[conv.peerKey], live.peer, live.settings, live.live).ifEmpty { via }
            else -> via
        }
        h.copy(subtitle = subtitle, typing = t != null, recording = t?.recording == true, avatarPath = avatar)
    }.state(ChatHeader("", "", null, false, false, null))

    /** Netz-Chat: ältere Nachrichten werden geladen bzw. es gibt keine älteren (beim Hochscrollen, Networks.requestBackfill). */
    val netBackfill: StateFlow<eu.threedns.meshup.networks.Networks.BackfillView?> =
        c.networks.backfill.map { it[conversationId] }.state(null)

    /** Verlauf wird übertragen (NetSync der Bridge dieses Chats); null = nicht. */
    val netSync: StateFlow<eu.threedns.meshup.networks.Networks.SyncView?> =
        combine(c.networks.sync, conversation) { sync, conv -> conv?.bridgeKey?.let { sync[it] }?.takeIf { it.active } }.state(null)

    /** Netz-Chat: Die Bridge kann Kontakte und Termine senden (Bridge-Link 1.3, rich.v1) und das Netz laut Fähigkeiten auch. */
    val netCards: StateFlow<Boolean> = combine(conversation, c.db.net().observeBridges()) { conv, bridges ->
        val chat = conv?.takeIf { it.type == ConversationType.NETWORK } ?: return@combine false
        bridges.firstOrNull { it.key == chat.bridgeKey }?.let { c.networks.cardsAllowed(it, chat) } == true
    }.state(false)

    /** Netz-Chat: Die Bridge ändert auch Bildunterschriften (Bridge-Link 1.32, networks.NetEdit). */
    val netCaptionEdit: StateFlow<Boolean> = combine(conversation, c.db.net().observeBridges()) { conv, bridges ->
        val chat = conv?.takeIf { it.type == ConversationType.NETWORK } ?: return@combine false
        bridges.firstOrNull { it.key == chat.bridgeKey }?.let { eu.threedns.meshup.networks.NetCaps.captionEdit(c.networks.networkCaps(it, chat.network)) } == true
    }.state(false)

    /**
     * Was sich in diesem Netz-Chat als „Einmal ansehen“ senden lässt (Bridge-Link 1.24, viewoncesend.v1 und caps.viewOnceSend
     * des Netzes, networks.NetViewOnce.sendKinds); leer = nichts – auch in MeshUp-Chats, dort geht ohnehin alles.
     */
    val netViewOnce: StateFlow<Set<eu.threedns.meshup.data.ViewOnce.Kind>> = combine(conversation, c.db.net().observeBridges()) { conv, bridges ->
        val chat = conv?.takeIf { it.type == ConversationType.NETWORK } ?: return@combine emptySet()
        c.networks.viewOnceKinds(bridges.firstOrNull { it.key == chat.bridgeKey }, chat)
    }.state(emptySet())

    /** Probleme mit Medien laut Gateway (Datei-ID → Hinweis), etwa „nicht mehr auf dem Server“. */
    val mediaProblems: StateFlow<Map<String, eu.threedns.meshup.networks.Networks.MediaProblem>> = c.networks.mediaProblems

    /** Ältere Nachrichten nachladen – oben im Netz-Chat angekommen. */
    fun loadOlderFromNetwork() {
        conversation.value?.takeIf { it.type == ConversationType.NETWORK }?.let { c.networks.requestBackfill(it) }
    }

    /** Medium beim Handy nachfordern (der Server des Netzes hat es nicht mehr). */
    fun requestNetMedia(fileId: String) = c.networks.requestMedia(fileId)

    /** Ungelesene beim Öffnen — für den Trenner „N ungelesene Nachrichten". */
    var unreadAtOpen: Int = 0
        private set

    /**
     * Älteste davon: Über ihr steht der Trenner – fest, auch wenn im offenen Chat weitere ankommen (sonst rückte er mit
     * jeder neuen Nachricht nach unten, vor die neueste).
     */
    var firstUnreadAtOpen: String? = null
        private set
    private val unreadKnown = kotlinx.coroutines.CompletableDeferred<Unit>()

    init {
        viewModelScope.launch {
            // Nur, was dieser Bildschirm zeigt (Haupt-Timeline bzw. Thread) – Ungelesenes in Threads zählt dort mit.
            unreadAtOpen = runCatching { repo.unreadCount(conversationId, timeline) }.getOrNull() ?: 0
            if (unreadAtOpen > 0) firstUnreadAtOpen = runCatching { repo.oldestUnreadId(conversationId, timeline) }.getOrNull()
            unreadKnown.complete(Unit)
        }
    }

    fun onVisible() {
        c.activeChatOwner = this
        c.activeConversation.value = conversationId
        visible = true
        // Netz-Chat: „schaut hin“ an die Bridge (Online-Status, Bridge-Link 1.4); andere Chats überliest Networks.
        c.networks.watch(watchSource, conversationId)
        updateLiveRead()
        // Mehrgeräte: Zeigte der Chat eine Benachrichtigung, verschwindet sie auch auf den anderen eigenen Geräten.
        val shown = c.notifier.showing(conversationId)
        c.notifier.cancelConversation(conversationId)
        // Ein verpasster Anruf aus diesem Chat ist damit gesehen.
        c.notifier.cancelMissedCall(conversationId)
        // Erst gelesen markieren, wenn die Zahl für den Trenner feststeht.
        viewModelScope.launch {
            unreadKnown.await()
            // Den Chat öffnen liest nur die Haupt-Timeline, einen Thread nur ihn (data.Threads, wie bei Element).
            repo.markRead(conversationId, notificationShown = shown, timeline = timeline)
        }
    }

    fun onHidden() {
        // Chat und sein Thread sind derselbe Chat: Nur wer ihn gesetzt hat, nimmt ihn weg (der Thread öffnet sich vor dem Ende des Chats).
        if (c.activeChatOwner === this) {
            c.activeChatOwner = null
            if (c.activeConversation.value == conversationId) c.activeConversation.value = null
        }
        visible = false
        c.networks.watch(watchSource, null)
        updateLiveRead()
        stopTyping()
    }

    /** Quelle für Networks.watch – je Chat (und Thread) eigen, damit sich Wechsel zwischen Chats nicht in die Quere kommen. */
    private val watchSource = "app:chat:$conversationId" + (threadRoot?.let { ":$it" } ?: "")

    // ---------------------------------------------------------------- Mitlesen (LiveRead)

    /** Chat zu sehen (zwischen onVisible und onHidden, also RESUMED). */
    private var visible = false

    /** Die Liste steht unten und rückt bei neuen Nachrichten selbst vor (ChatScreen). */
    private var following = true

    /** Sieht man den Chat und steht unten? Dann gilt Neues gleich als gelesen. */
    private val reading = MutableStateFlow(false)

    /** Die Liste meldet, ob man unten steht ([eu.threedns.meshup.data.LiveRead.follows]). */
    fun setFollowing(follows: Boolean) {
        following = follows
        updateLiveRead()
    }

    private fun updateLiveRead() {
        val on = visible && following
        c.liveRead.setReading(conversationId, on, threadRoot)
        reading.value = on
    }

    /**
     * Gibt es dort, wo dieser Bildschirm ist, Ungelesenes? Haupt-Timeline: der Zähler des Chats ohne die ungelesenen
     * Thread-Antworten; Thread: seine ungelesenen Antworten bzw. die Wurzel.
     */
    private val unreadHere: kotlinx.coroutines.flow.Flow<Boolean> = if (threadRoot == null) {
        combine(conversation, threadUnread) { conv, inThreads -> (conv?.unreadCount ?: 0) > inThreads }
    } else {
        combine(threadsByRoot, messages) { byRoot, rows ->
            (byRoot[threadRoot]?.unread ?: 0) > 0 || rows.any { it.message.id == threadRoot && !it.message.read }
        }
    }

    init {
        // Wieder unten (oder zurück im Chat), während Ungelesenes da ist – etwa angekommen, als man weiter oben las: jetzt
        // gelesen und bestätigt. Was ankommt, während man schon unten steht, erledigt der Empfang selbst (LiveRead.READ).
        viewModelScope.launch {
            unreadKnown.await()
            combine(reading, unreadHere) { on, unread -> on && unread }
                .distinctUntilChanged()
                .collect { if (it) c.liveRead.readSoon(conversationId, threadRoot) }
        }
    }

    fun loadMore() {
        if (windowRows >= limit.value) limit.value += PAGE
    }

    val canLoadMore: Boolean get() = windowRows >= limit.value

    // ---------------------------------------------------------------- Senden

    fun sendText(text: String, replyTo: String?, mentions: List<Mention> = emptyList()) {
        stopTyping()
        val preview = _linkPreview.value?.takeIf { it.url == firstUrl(text) }?.preview
        val link = preview?.let { LinkPreviewInfo(it.url, it.title, it.description, it.image) }
        // Noch nicht fertig: Die Vorschau kommt hinterher – außer man hat sie weggeklickt.
        val late = firstUrl(text) != dismissedUrl
        previewJob?.cancel()
        _linkPreview.value = null
        dismissedUrl = null
        // Im App-Bereich: Wer gleich nach dem Senden den Chat verlässt, bricht es nicht ab (Reihenfolge wie bisher im Hauptthread).
        c.appScope.launch(Dispatchers.Main.immediate) {
            repo.sendText(conversationId, text, replyTo, link, latePreview = late, mentions = mentions, thread = threadRoot)
        }
    }

    // ---------------------------------------------------------------- Geplante Nachrichten

    /** Geplante Nachrichten dieses Chats (im Thread nur die für ihn, in der Haupt-Timeline die ohne Thread), die nächste zuerst. */
    val scheduled: StateFlow<List<eu.threedns.meshup.data.db.ScheduledMessageEntity>> =
        c.scheduler.observe(conversationId).map { list -> list.filter { it.threadRootId == threadRoot } }.state(emptyList())

    /** Text aus dem Eingabefeld (samt Erwähnungen) für [at] planen; [onResult] false = Zeitpunkt ungültig. */
    fun schedule(text: String, replyTo: String?, at: Long, mentions: List<Mention> = emptyList(), onResult: (Boolean) -> Unit) {
        stopTyping()
        previewJob?.cancel()
        _linkPreview.value = null
        dismissedUrl = null
        viewModelScope.launch { onResult(c.scheduler.schedule(conversationId, text, replyTo, at, mentions, threadRoot) != null) }
    }

    /**
     * Fotos und Videos aus dem Sendedialog für [at] planen – mehrere als Album, je mit Bildunterschrift, in [quality] (Videos samt
     * Ausschnitt), [viewOnce] nur für ein einzelnes. Die Kopien entstehen jetzt ([scheduleSources]); umgewandelt wird zum
     * Zeitpunkt wie beim sofortigen Senden.
     */
    fun scheduleMedia(
        items: List<PendingMedia>,
        quality: MediaQuality,
        viewOnce: Boolean,
        replyTo: String?,
        at: Long,
        onResult: (Boolean) -> Unit,
        onError: (String) -> Unit,
    ): Job? = scheduleSources(
        items.map { item ->
            eu.threedns.meshup.data.ScheduledFiles.Source(
                uri = item.uri,
                kind = if (item.video) eu.threedns.meshup.data.ScheduledMedia.VIDEO else eu.threedns.meshup.data.ScheduledMedia.IMAGE,
                caption = item.caption.takeIf { !viewOnce },
                clip = item.clip.takeIf { item.video },
                mentions = Mentions.encode(item.mentions).takeIf { !viewOnce },
            )
        },
        quality, viewOnce, replyTo, at, onResult, onError,
    )

    /** Geteilte Dateien (bzw. eine Tondatei aus „Audio“) für [at] planen; [caption] samt [mentions] an der ersten. */
    fun scheduleFiles(
        items: List<Triple<Uri, String?, String?>>,
        caption: String?,
        replyTo: String?,
        at: Long,
        onResult: (Boolean) -> Unit,
        onError: (String) -> Unit,
        mentions: List<Mention> = emptyList(),
    ): Job? = scheduleSources(
        items.mapIndexed { i, (uri, name, mime) ->
            eu.threedns.meshup.data.ScheduledFiles.Source(
                uri, eu.threedns.meshup.data.ScheduledMedia.FILE, caption.takeIf { i == 0 }, name = name, mime = mime,
                mentions = Mentions.encode(mentions).takeIf { i == 0 },
            )
        },
        MediaQuality.ORIGINAL, false, replyTo, at, onResult, onError,
    )

    /**
     * Kopieren und vormerken – im App-Bereich wie das Senden (verlässt man den Chat, läuft es weiter), mit der Karte
     * „Wird geplant …“ samt ✕. [onResult] false = Zeitpunkt inzwischen vorbei bzw. Chat weg; scheitert das Kopieren (Quelle
     * nicht lesbar, Speicher voll), meldet es [onError].
     */
    private fun scheduleSources(
        sources: List<eu.threedns.meshup.data.ScheduledFiles.Source>,
        quality: MediaQuality,
        viewOnce: Boolean,
        replyTo: String?,
        at: Long,
        onResult: (Boolean) -> Unit,
        onError: (String) -> Unit,
    ): Job? {
        if (sources.isEmpty()) return null
        val previous = previousJob()
        val label = Strings.get(R.string.sched_media_preparing)
        if (previous == null) _preparing.value = Preparing(label, 0f)
        prepareJob = c.appScope.launch {
            awaitPrevious(previous)
            _preparing.value = Preparing(label, 0f)
            try {
                val id = c.scheduler.scheduleMedia(conversationId, sources, quality, viewOnce, replyTo, at, threadRoot) { _preparing.value = Preparing(label, it) }
                onResult(id != null)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatViewModel", "Planen fehlgeschlagen", e)
                onError(Strings.get(R.string.sched_media_failed, e.message ?: e::class.simpleName.toString()))
            } finally {
                _preparing.value = null
            }
        }
        return prepareJob
    }

    fun updateScheduled(id: String, text: String, at: Long, onResult: (Boolean) -> Unit) =
        viewModelScope.launch { onResult(c.scheduler.update(id, text, at)) }

    /** Bildunterschriften (je Teil) und Zeitpunkt geplanter Medien ändern. */
    fun updateScheduledMedia(id: String, captions: List<String?>, at: Long, onResult: (Boolean) -> Unit) =
        viewModelScope.launch { onResult(c.scheduler.updateMedia(id, captions, at)) }

    /** Vorschaubild einer geplanten Nachricht mit Medien (Pfad; fehlt die Datei, zeigt die Liste ein Symbol). */
    fun scheduledThumb(id: String): String = c.scheduler.files.thumbOf(id).path

    fun deleteScheduled(id: String) = viewModelScope.launch { c.scheduler.delete(id) }

    fun sendScheduledNow(id: String) = viewModelScope.launch { c.scheduler.sendNow(id) }

    /** Exakte Wecker erlaubt? Sonst gehen geplante Nachrichten bis zu 10 Minuten später raus. */
    fun canScheduleExact(): Boolean = c.scheduler.canScheduleExact()

    // ---------------------------------------------------------------- Linkvorschau

    /** Vorschau zum Link im Eingabefeld; [preview] null = lädt noch oder nichts gefunden. */
    data class DraftPreview(val url: String, val loading: Boolean, val preview: LinkPreview?)

    private val _linkPreview = MutableStateFlow<DraftPreview?>(null)
    val linkPreview: StateFlow<DraftPreview?> = _linkPreview
    private var previewJob: Job? = null
    private var dismissedUrl: String? = null
    private val previewCache = HashMap<String, LinkPreview>()
    private val fetcher by lazy { LinkPreviewFetcher(LinkPreviewFetcher.USER_AGENT) }

    private fun updatePreview(text: String) {
        val url = firstUrl(text)?.takeIf { c.settings.settings.value.linkPreviews }
        if (url == null || url == dismissedUrl) {
            previewJob?.cancel()
            _linkPreview.value = null
            return
        }
        if (_linkPreview.value?.url == url) return
        previewJob?.cancel()
        previewCache[url]?.let {
            _linkPreview.value = DraftPreview(url, false, it)
            return
        }
        _linkPreview.value = DraftPreview(url, loading = true, preview = null)
        previewJob = viewModelScope.launch {
            delay(600)
            // Nur Erfolge merken — nach einem Netzfehler soll derselbe Link es erneut versuchen dürfen.
            val result = fetcher.fetch(url)
            if (result != null) previewCache[url] = result
            _linkPreview.value = result?.let { DraftPreview(url, false, it) }
        }
    }

    /** Vorschau verwerfen — für diesen Link nicht erneut laden. */
    fun dismissPreview() {
        dismissedUrl = _linkPreview.value?.url
        previewJob?.cancel()
        _linkPreview.value = null
    }

    // Im App-Bereich: Wer gleich nach dem Senden den Chat verlässt, bricht das Komprimieren nicht ab.
    fun sendImage(
        uri: Uri,
        caption: String?,
        replyTo: String?,
        quality: MediaQuality,
        onError: (String) -> Unit,
        viewOnce: Boolean = false,
        mentions: List<Mention> = emptyList(),
    ): Job =
        c.appScope.launch {
            runCatching { repo.sendImage(conversationId, uri, caption, replyTo, quality, viewOnce = viewOnce, mentions = mentions, thread = threadRoot) }
                .onFailure { onError(Strings.get(R.string.chat_send_image_failed)) }
        }

    /**
     * Foto oder Video in der gewählten Qualität senden. [viewOnce] = „Einmal ansehen“: Fotos gehen dann
     * immer als Bild in der Nachricht (Original würde zur Datei, die man öffnen und speichern könnte).
     * [clip]: zugeschnittenes Video, nur dieser Ausschnitt. [mentions]: Erwähnungen in der Bildunterschrift (in Gruppen).
     * Liefert das Senden (null, wenn noch eine andere Vorbereitung läuft).
     */
    fun sendMedia(
        uri: Uri,
        video: Boolean,
        quality: MediaQuality,
        caption: String?,
        replyTo: String?,
        onError: (String) -> Unit,
        viewOnce: Boolean = false,
        clip: eu.threedns.meshup.files.ClipRange? = null,
        mentions: List<Mention> = emptyList(),
    ): Job? {
        // GIF: unverändert als Datei, sonst wird ein Standbild (JPEG) daraus – nicht in anonymen Gruppen (ohne Dateien) und
        // nicht als „Einmal ansehen“ (geht immer als Bild in der Nachricht).
        val gif = !video && !viewOnce && !isAnonymous && isGif(uri)
        if (!video && !gif && (quality != MediaQuality.ORIGINAL || viewOnce)) {
            return sendImage(uri, caption, replyTo, if (quality == MediaQuality.ORIGINAL) MediaQuality.HIGH else quality, onError, viewOnce, mentions)
        }
        return runPreparing(onError) {
            if (video) {
                repo.sendVideo(conversationId, uri, quality, caption, replyTo, viewOnce = viewOnce, clip = clip, mentions = mentions, thread = threadRoot) { label, p ->
                    _preparing.value = Preparing(label, p)
                }
            } else {
                repo.sendFile(conversationId, uri, caption, replyTo, mentions = mentions, thread = threadRoot) {
                    _preparing.value = Preparing(Strings.get(R.string.chat_preparing), it)
                }
            }
        }
    }

    /**
     * Videonotiz aus der eigenen Kamera (ui.camera): quadratisch umgewandelt und als Video mit Kennzeichen gesendet
     * (ChatRepository.sendVideo mit videoNote) – ohne Stufe, Bildunterschrift und Album; auch in Netz-Chats, dort geht das
     * Kennzeichen mit dem Datei-Angebot an die Bridge. Gesendet ist die Aufnahme im Cache überflüssig; scheitert es, bleibt
     * sie für „Erneut senden“ liegen.
     */
    fun sendVideoNote(uri: Uri, replyTo: String?, onError: (String) -> Unit): Job? = runPreparing(onError) {
        val id = repo.sendVideo(conversationId, uri, MediaQuality.MEDIUM, replyTo = replyTo, videoNote = true, thread = threadRoot) { label, p ->
            _preparing.value = Preparing(label, p)
        }
        if (id != null) eu.threedns.meshup.files.CameraFiles.delete(c.app, uri)
    }

    /** Ist [uri] eine GIF-Datei? Am MIME des Anbieters, sonst an den ersten Bytes. */
    private fun isGif(uri: Uri): Boolean = runCatching {
        val type = c.app.contentResolver.getType(uri)
        if (type != null && type != "application/octet-stream") return@runCatching eu.threedns.meshup.files.GifMedia.isGifFile(type)
        c.app.contentResolver.openInputStream(uri)?.use { s ->
            val head = ByteArray(6)
            s.read(head) == head.size && eu.threedns.meshup.files.GifMedia.looksLikeGif(head)
        } == true
    }.getOrDefault(false)

    // ---------------------------------------------------------------- Einmal ansehen

    /** Eingehendes „Einmal ansehen“ öffnen; false = schon geöffnet oder nicht mehr da. */
    suspend fun openViewOnce(messageId: String): Boolean = repo.openViewOnce(messageId)

    /** Nach dem Ansehen: Medium löschen – auch wenn man den Chat gleich verlässt. */
    fun closeViewOnce(messageId: String) {
        c.appScope.launch {
            // Erst den Player freigeben lassen, dann die Datei löschen.
            delay(VIEW_ONCE_RELEASE_MS)
            repo.purgeViewOnce(messageId)
        }
    }

    /**
     * Mehrere Fotos/Videos als Album: nacheinander in fester Reihenfolge (Zeitstempel Start + Index),
     * damit sie bei allen als ein Raster erscheinen. Läuft weiter, auch wenn man den Chat verlässt – mit
     * Videos oder Originalen unter dem Vordergrunddienst („2 von 5“, MediaPreparation).
     * Scheitert ein Teil, gehen die übrigen trotzdem raus; was fehlt, meldet [onError] am Ende.
     * Abgebrochen (✕, „Abbrechen“ in der Benachrichtigung) bleiben die übrigen Teile als „nicht gesendet“ stehen.
     */
    fun sendAlbum(items: List<PendingMedia>, quality: MediaQuality, replyTo: String?, onError: (String) -> Unit, viewOnce: Boolean = false): Job? {
        if (items.isEmpty()) return null
        if (items.size == 1) {
            // „Einmal ansehen“ gibt es nur für ein einzelnes Foto bzw. Video, ohne Bildunterschrift.
            return items[0].let { sendMedia(it.uri, it.video, quality, it.caption.takeIf { !viewOnce }, replyTo, onError, viewOnce, it.clip, it.mentions.takeIf { !viewOnce }.orEmpty()) }
        }
        val previous = previousJob()
        val albumId = java.util.UUID.randomUUID().toString()
        val start = System.currentTimeMillis()
        if (previous == null) _preparing.value = Preparing(Strings.get(R.string.chat_preparing), 0f)
        prepareJob = c.appScope.launch {
            var failed = 0
            var reason: String? = null
            // Mit der Zahl der Teile und Videos: WhatsApp kündigt ein Album damit vor dem ersten Bild an (über die Bridge).
            val videos = items.count { it.video }
            fun albumOf(index: Int) = eu.threedns.meshup.mesh.protocol.AlbumInfo(albumId, index, items.size, videos)
            // Abgebrochen: Teile, die noch nicht dran waren, kommen als „nicht gesendet“ an ihren Platz.
            suspend fun keepRest(from: Int) = withContext(kotlinx.coroutines.NonCancellable) {
                items.withIndex().drop(from).forEach { (index, item) ->
                    val kind = when {
                        item.video -> ChatRepository.PartKind.VIDEO
                        quality == MediaQuality.ORIGINAL -> ChatRepository.PartKind.FILE
                        else -> ChatRepository.PartKind.IMAGE
                    }
                    runCatching {
                        repo.keepUnsentPart(
                            conversationId, item.uri, kind, quality, item.caption, null, albumOf(index), start + index, clip = item.clip, mentions = item.mentions,
                            thread = threadRoot,
                        )
                    }
                }
            }
            try {
                awaitPrevious(previous)
            } catch (e: kotlinx.coroutines.CancellationException) {
                keepRest(0)
                throw e
            }
            val send: suspend (PreparationJobs.Batch?) -> Unit = { batch ->
                var next = 0
                try {
                    items.forEachIndexed { index, item ->
                        next = index + 1
                        batch?.at(index)
                        val album = albumOf(index)
                        val reply = replyTo.takeIf { index == 0 }
                        val step = Strings.get(R.string.album_progress, index + 1, items.size)
                        _preparing.value = Preparing(step, index.toFloat() / items.size)
                        val id = try {
                            when {
                                item.video -> repo.sendVideo(
                                    conversationId, item.uri, quality, item.caption, reply, album, start + index, clip = item.clip, mentions = item.mentions,
                                    thread = threadRoot,
                                ) { label, p ->
                                    _preparing.value = Preparing("$step · $label", p)
                                }
                                quality == MediaQuality.ORIGINAL || (!isAnonymous && isGif(item.uri)) ->
                                    repo.sendFile(conversationId, item.uri, item.caption, reply, album = album, timestamp = start + index, mentions = item.mentions, thread = threadRoot) {
                                        _preparing.value = Preparing(step, it)
                                    }
                                else -> repo.sendImage(conversationId, item.uri, item.caption, reply, quality, album, start + index, mentions = item.mentions, thread = threadRoot)
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Nicht abbrechen: die übrigen Teile gehen trotzdem raus.
                            android.util.Log.w("ChatViewModel", "Album-Teil ${index + 1}/${items.size} nicht gesendet", e)
                            reason = e.message ?: e::class.simpleName
                            null
                        }
                        if (id == null) failed++
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Der laufende Teil steht schon als „nicht gesendet“ da.
                    keepRest(next)
                    throw e
                }
            }
            try {
                // Fotos allein sind gleich fertig; mit Videos oder Originalen kann es dauern.
                if (items.any { it.video } || quality == MediaQuality.ORIGINAL) {
                    c.mediaPrep.batch(PreparationProgress.Kind.MEDIA, conversationId, items.size) { send(it) }
                } else {
                    send(null)
                }
            } catch (e: eu.threedns.meshup.files.PreparationCancelledException) {
                // Über die Benachrichtigung abgebrochen – die Teile stehen als „nicht gesendet“ im Chat.
            } finally {
                _preparing.value = null
            }
            if (failed > 0) {
                onError(Strings.get(R.string.album_send_failed, failed, items.size, reason ?: Strings.get(R.string.chat_not_possible)))
            }
        }
        return prepareJob
    }

    fun sendDocument(uri: Uri, onError: (String) -> Unit) {
        runPreparing(onError) {
            repo.sendFile(conversationId, uri, thread = threadRoot) { _preparing.value = Preparing(Strings.get(R.string.chat_preparing), it) }
        }
    }

    /**
     * An MeshUp geteilte Dateien nacheinander senden, [caption] samt ihren Erwähnungen [mentions] an der ersten. Läuft wie
     * ein Album im App-Bereich weiter, auch wenn man den Chat verlässt.
     */
    fun sendFiles(items: List<eu.threedns.meshup.share.SharedItem>, caption: String?, mentions: List<Mention> = emptyList(), onError: (String) -> Unit): Job? {
        if (items.isEmpty()) return null
        // Zusammen mit Fotos/Videos geteilt: deren Vorbereitung (z. B. Komprimieren) läuft evtl. noch.
        val previous = previousJob()
        if (previous == null) _preparing.value = Preparing(Strings.get(R.string.chat_preparing), 0f)
        prepareJob = c.appScope.launch {
            awaitPrevious(previous)
            try {
                c.mediaPrep.batch(PreparationProgress.Kind.MEDIA, conversationId, items.size) { batch ->
                    var next = 0
                    try {
                        items.forEachIndexed { index, item ->
                            next = index + 1
                            batch.at(index)
                            val step = if (items.size > 1) Strings.get(R.string.album_progress, index + 1, items.size) else Strings.get(R.string.chat_preparing)
                            _preparing.value = Preparing(step, 0f)
                            // Leerraum außen schneidet das Senden ab – die Erwähnungen rücken dabei mit.
                            repo.sendFile(
                                conversationId,
                                item.uri,
                                caption.takeIf { index == 0 },
                                nameOverride = item.name,
                                mimeOverride = item.mime,
                                mentions = mentions.takeIf { index == 0 }.orEmpty(),
                                thread = threadRoot,
                            ) { _preparing.value = Preparing(step, it) }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        withContext(kotlinx.coroutines.NonCancellable) {
                            items.drop(next).forEach { item ->
                                runCatching {
                                    repo.keepUnsentPart(
                                        conversationId, item.uri, ChatRepository.PartKind.FILE, MediaQuality.ORIGINAL, null, null, null, null, item.name, item.mime,
                                        thread = threadRoot,
                                    )
                                }
                            }
                        }
                        throw e
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                errorText(e)?.let(onError)
            } finally {
                _preparing.value = null
            }
        }
        return prepareJob
    }

    /** Vorbereitung dieses Chats, die noch läuft (etwa ein Video, das umgewandelt wird). */
    private fun previousJob(): Job? = prepareJob?.takeIf { it.isActive }

    /**
     * Neues kommt nach der vorigen Vorbereitung dran, statt abgewiesen zu werden – Auswahl, Texte und eine frisch aufgenommene
     * Videonotiz wären sonst weg. „Abbrechen“ während des Wartens bricht auch die vorige Vorbereitung ab.
     */
    private suspend fun awaitPrevious(previous: Job?) {
        try {
            previous?.join()
        } catch (e: kotlinx.coroutines.CancellationException) {
            previous?.cancel()
            throw e
        }
    }

    /** Meldung für die Snackbar; null, wenn es nichts zu melden gibt (abgebrochen – steht als „nicht gesendet“ im Chat). */
    private fun errorText(e: Exception): String? = when (e) {
        is eu.threedns.meshup.files.PreparationCancelledException -> null
        is eu.threedns.meshup.files.FileTooLargeException -> e.message ?: Strings.get(R.string.chat_file_too_large)
        is IllegalStateException -> e.message ?: Strings.get(R.string.chat_not_possible)
        else -> Strings.get(R.string.chat_send_failed, e.message ?: e::class.simpleName.toString())
    }

    /**
     * Ein Foto/Video/Dokument vorbereiten und senden – im App-Bereich: Verlässt man den Chat, läuft es weiter
     * (Video umwandeln mit Benachrichtigung und Vordergrunddienst, MediaPreparation).
     */
    private fun runPreparing(onError: (String) -> Unit, block: suspend () -> Unit): Job? {
        val previous = previousJob()
        if (previous == null) _preparing.value = Preparing(Strings.get(R.string.chat_preparing), 0f)
        prepareJob = c.appScope.launch {
            awaitPrevious(previous)
            _preparing.value = Preparing(Strings.get(R.string.chat_preparing), 0f)
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                errorText(e)?.let(onError)
            } finally {
                _preparing.value = null
            }
        }
        return prepareJob
    }

    /**
     * ✕ an der Fortschrittskarte: wie „Abbrechen“ in der Benachrichtigung, nur für diesen Chat – was dran war, bleibt
     * als „nicht gesendet“ stehen. Zeigt die Karte, was anderswo angestoßen wurde (Chat wieder geöffnet, „Erneut
     * senden“, Computer), trifft es das.
     */
    fun cancelPreparing() {
        val own = prepareJob?.takeIf { it.isActive }
        if (own != null) own.cancel() else c.mediaPrep.cancel(conversationId)
        _preparing.value = null
    }

    fun download(fileId: String) = viewModelScope.launch { c.transfers.startDownload(fileId) }

    fun pauseDownload(fileId: String) = viewModelScope.launch { c.transfers.pauseDownload(fileId) }

    suspend fun decryptedPath(fileId: String): String = c.transfers.decryptedCopy(fileId).absolutePath

    suspend fun shareableUri(fileId: String): Uri = c.transfers.shareableUri(fileId)

    /** Datei auf dem Gerät ablegen; liefert die Meldung für die Snackbar. */
    suspend fun saveFile(fileId: String): String = eu.threedns.meshup.files.MediaExport.savedMessage(c.transfers.saveToDevice(fileId))

    override suspend fun probeVideo(uri: Uri): VideoInfo? = withContext(Dispatchers.IO) { c.compressor.probe(uri) }

    override suspend fun sizeOf(uri: Uri): Long = withContext(Dispatchers.IO) { c.compressor.sizeOf(uri) }

    override suspend fun thumbnail(uri: Uri, mime: String): android.graphics.Bitmap? = withContext(Dispatchers.IO) {
        c.compressor.thumbnail(uri, mime, 1080)?.first?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
    }

    fun mimeOf(uri: Uri): String = c.compressor.mimeOf(uri)

    /** Foto oder Video nach dem Inhalt – bewegte Fotos meldet mancher Galerie-Anbieter als Video. */
    suspend fun isVideo(uri: Uri): Boolean =
        withContext(Dispatchers.IO) { c.compressor.kindOf(uri) == eu.threedns.meshup.files.MediaSniffer.Kind.VIDEO }

    val isAnonymous: Boolean get() = conversation.value?.selfKey != null

    fun saveDraft(text: String, mentions: List<Mention> = emptyList()) {
        // Thread: eigener Entwurf, nur im Speicher (der gespeicherte Entwurf des Chats gehört der Haupt-Timeline).
        if (threadRoot != null) {
            ThreadDrafts.put(conversationId, threadRoot, text, mentions)
            return
        }
        viewModelScope.launch { repo.saveDraft(conversationId, text, mentions) }
    }

    // ---------------------------------------------------------------- Sprachnachrichten

    private var recordingSignal: Job? = null

    /**
     * Aufnahme beginnen. Lange Sprachnachrichten gehen als Datei ([eu.threedns.meshup.audio.VoiceLimits]), als
     * Pseudonym ist nach rund drei Minuten Schluss. [onNearLimit] kommt kurz vor dem Ende (Restsekunden, Höchstdauer),
     * [onLimit] am Ende – dann wird gesendet.
     */
    fun startRecording(onLimit: () -> Unit, onNearLimit: (secondsLeft: Int, limitMs: Int) -> Unit = { _, _ -> }): Boolean {
        c.voicePlayer.stop()
        // Laufende Musik käme sonst über den Lautsprecher mit in die Aufnahme.
        c.musicPlayer.pause()
        val anonymous = conversation.value?.selfKey != null
        val limit = eu.threedns.meshup.audio.VoiceLimits.recordingLimitMs(anonymous)
        val started = c.voiceRecorder.start(viewModelScope, onLimit, limit, eu.threedns.meshup.audio.VoiceLimits.recordingLimitBytes(anonymous))
        if (started) {
            announceRecording()
            watchLimit(limit, onNearLimit)
        }
        return started
    }

    private var limitWatch: Job? = null

    private fun watchLimit(limitMs: Int, onNearLimit: (Int, Int) -> Unit) {
        limitWatch?.cancel()
        limitWatch = viewModelScope.launch {
            val at = c.voiceRecorder.elapsed.first { it >= limitMs - eu.threedns.meshup.audio.VoiceLimits.WARN_BEFORE_MS }
            if (c.voiceRecorder.isRecording) onNearLimit(((limitMs - at) / 1000).toInt().coerceAtLeast(1), limitMs)
        }
    }

    /**
     * Wie „schreibt …“: Solange aufgenommen wird, sieht die Gegenseite „nimmt Sprachnachricht auf …“.
     * Das Signal läuft nach 6 s ab, deshalb alle 3 s erneut. Nie als Pseudonym, nur wenn eingeschaltet.
     */
    private fun announceRecording() {
        if (conversation.value?.selfKey != null || !c.settings.settings.value.typingIndicators) return
        recordingSignal?.cancel()
        recordingSignal = viewModelScope.launch {
            while (c.voiceRecorder.isRecording) {
                val recipients = recipients()
                if (recipients.isNotEmpty()) c.engine.sendTyping(recipients, groupId(), typing = true, recording = true)
                delay(RECORDING_SIGNAL_MS)
            }
        }
    }

    private fun endRecordingSignal() {
        val job = recordingSignal ?: return
        recordingSignal = null
        job.cancel()
        lastTypingSent = 0
        c.engine.sendTyping(recipients(), groupId(), false)
    }

    /** send = false verwirft die Aufnahme; [viewOnce] = „Einmal anhören“. */
    fun stopRecording(send: Boolean, replyTo: String?, viewOnce: Boolean = false) {
        limitWatch?.cancel()
        endRecordingSignal()
        if (!send) {
            c.voiceRecorder.cancel()
            return
        }
        val rec = c.voiceRecorder.stop() ?: return
        // Im App-Bereich: Das Senden löscht die Aufnahme gleich nach dem Einlesen – bräche es ab, weil man den Chat sofort
        // verlässt, wäre die Sprachnachricht weg.
        c.appScope.launch(Dispatchers.Main.immediate) {
            // Hat das Mikrofon keine Pegel gemeldet, die Wellenform aus der fertigen Datei rechnen.
            val waveform = if (VoiceWaveform.needsAnalysis(rec.waveform)) {
                withContext(Dispatchers.IO) { VoiceAnalyzer.analyze(rec.file) } ?: rec.waveform
            } else {
                rec.waveform
            }
            repo.sendVoice(conversationId, rec.file, rec.durationMs, waveform, replyTo, viewOnce, thread = threadRoot)
        }
    }

    val isRecording: Boolean get() = c.voiceRecorder.isRecording

    /** Sprachnachricht bzw. Tondatei abspielen oder anhalten; liefert einen Hinweis, wenn das nicht geht. */
    fun togglePlay(row: MessageRow): String? {
        val m = row.message
        if (m.kind == MessageKind.FILE) return playMusic(row, null)
        val path = m.mediaPath ?: return null
        continueAfterVoice()
        c.voicePlayer.toggle(m.id, path, m.mediaDuration)
        return null
    }

    fun seek(row: MessageRow, fraction: Float): String? {
        val m = row.message
        if (m.kind == MessageKind.FILE) return playMusic(row, fraction)
        val path = m.mediaPath ?: return null
        // Auch über die Wellenform gestartet (antippen, ziehen) – bisher spielte dann nur diese eine bzw. ging es mit der
        // Liste eines anderen Chats weiter.
        continueAfterVoice()
        c.voicePlayer.seek(m.id, fraction, path, m.mediaDuration)
        return null
    }

    /** Am Ende der Sprachnachricht mit der direkt folgenden ungehörten aus diesem Chat weiter ([playNextAfter]). */
    private fun continueAfterVoice() {
        c.voicePlayer.onCompleted = { finished -> playNextAfter(finished) }
    }

    fun cycleSpeed(row: MessageRow? = null) {
        if (row?.message?.kind == MessageKind.FILE) c.musicPlayer.cycleSpeed() else c.voicePlayer.cycleSpeed()
    }

    /**
     * Wie bei WhatsApp: direkt folgende Sprachnachrichten desselben Absenders weiterspielen ([VoiceChain]) – eine Antwort
     * dazwischen, auch als Sprachnachricht, beendet die Kette.
     */
    private fun playNextAfter(messageId: String) {
        val next = VoiceChain.next(messages.value, messageId) ?: return
        val path = next.mediaPath ?: return
        c.voicePlayer.toggle(next.id, path, next.mediaDuration)
    }

    // ---------------------------------------------------------------- Musik (Tondateien)

    /**
     * Tondatei abspielen, anhalten bzw. an [fraction] spulen – auch, während sie noch lädt (der Player zieht die nötigen
     * Blöcke vor). In anonymen Gruppen gibt es keine Dateien zum Laden.
     */
    private fun playMusic(row: MessageRow, fraction: Float?): String? {
        val m = row.message
        val fileId = m.fileId ?: return null
        val f = files.value[fileId]
        if (f != null && !f.complete && !f.own && isAnonymous) return Strings.get(R.string.chat_anonymous_files)
        val hint = c.audioTags.cached(fileId)?.durationMs?.takeIf { it > 0 } ?: m.mediaDuration
        if (fraction == null) c.musicPlayer.toggle(m.id, fileId, f?.name, hint) else c.musicPlayer.seek(m.id, fileId, f?.name, fraction, hint)
        return null
    }

    /** Vorschau im Sendedialog: Tags, Name, Größe und Typ der gewählten Tondatei. */
    suspend fun audioPreview(uri: Uri): AudioPreview = withContext(Dispatchers.IO) {
        val name = c.compressor.nameOf(uri) ?: uri.lastPathSegment.orEmpty()
        AudioPreview(name, c.compressor.mimeOf(uri), c.compressor.sizeOf(uri), c.compressor.probeAudio(uri))
    }

    // ---------------------------------------------------------------- Tippen

    private var lastTypingSent = 0L

    fun onTextChanged(text: String) {
        updatePreview(text)
        // Tipp-Signale laufen über direkte Verbindungen mit der Hauptidentität — als Pseudonym nie senden.
        if (conversation.value?.selfKey != null || !c.settings.settings.value.typingIndicators) return
        // Netz-Chat: als NET_SIGNAL an die Bridge (die Teilnehmer sind keine MeshUp-Geräte).
        conversation.value?.takeIf { it.type == ConversationType.NETWORK }?.let { conv ->
            val now = System.currentTimeMillis()
            if (text.isNotEmpty() && now - lastTypingSent > 3000) {
                lastTypingSent = now
                c.networks.sendTyping(conv, true)
            } else if (text.isEmpty() && lastTypingSent > 0) {
                stopTyping()
            }
            return
        }
        val recipients = recipients()
        if (recipients.isEmpty()) return
        val now = System.currentTimeMillis()
        if (text.isNotEmpty() && now - lastTypingSent > 3000) {
            lastTypingSent = now
            c.engine.sendTyping(recipients, groupId(), true)
        } else if (text.isEmpty() && lastTypingSent > 0) {
            stopTyping()
        }
    }

    private fun stopTyping() {
        if (lastTypingSent == 0L || conversation.value?.selfKey != null) return
        lastTypingSent = 0
        conversation.value?.takeIf { it.type == ConversationType.NETWORK }?.let { conv ->
            c.networks.sendTyping(conv, false)
            return
        }
        c.engine.sendTyping(recipients(), groupId(), false)
    }

    private fun groupId() = conversationId.takeIf { conversation.value?.type == ConversationType.GROUP }

    private fun recipients(): List<String> {
        val conv = conversation.value ?: return emptyList()
        return when (conv.type) {
            ConversationType.GROUP -> members.value.map { it.memberKey }.filter { !c.identities.isMine(it) }
            // Netz-Chats: niemand direkt (Tippen geht als NET_SIGNAL an die Bridge).
            ConversationType.NETWORK -> emptyList()
            else -> listOfNotNull(conv.peerKey)
        }
    }

    // ---------------------------------------------------------------- Aktionen

    /** Fremde Nachricht [m] als Admin bzw. Moderator der Gruppe für alle löschen dürfen? (ChatRepository.mayModerateDelete) */
    suspend fun mayModerateDelete(m: eu.threedns.meshup.data.db.MessageEntity): Boolean = repo.mayModerateDelete(m)

    /**
     * Löschen – im App-Bereich, damit es auch geschieht, wenn man den Chat gleich verlässt. [delayMs]: erst danach („Für mich
     * löschen“ blendet die Blasen vorher sichtbar aus).
     */
    fun delete(ids: Collection<String>, forEveryone: Boolean, delayMs: Long = 0) {
        val list = ids.toList()
        c.appScope.launch(Dispatchers.Main.immediate) {
            if (delayMs > 0) delay(delayMs)
            if (forEveryone) repo.deleteForEveryone(list) else repo.deleteForMe(list)
        }
    }

    /** Zeile der Nachricht [messageId] aus diesem Chat (Antwort bzw. Bearbeitung nach einem Neuaufbau zurückholen); null = weg. */
    suspend fun rowOf(messageId: String): MessageRow? = repo.messageRowNow(messageId)?.takeIf { it.message.conversationId == conversationId }

    /**
     * Fehlgeschlagene Nachrichten erneut senden (beim Album alle fehlgeschlagenen Teile). Läuft im App-Bereich
     * weiter – ein Video wird dabei womöglich neu komprimiert. [onResult] bekommt, was nicht klappte.
     */
    fun retry(ids: List<String>, onResult: (failed: Int, gone: Int) -> Unit) {
        c.appScope.launch {
            val results = try {
                if (ids.size > 1) {
                    // Album: ein Vorgang („2 von 3“) – der Vordergrunddienst läuft durch, statt zwischen den Teilen zu enden.
                    c.mediaPrep.batch(PreparationProgress.Kind.MEDIA, conversationId, ids.size) { batch ->
                        ids.mapIndexed { index, id ->
                            batch.at(index)
                            repo.retry(id)
                        }
                    }
                } else {
                    ids.map { repo.retry(it) }
                }
            } catch (e: eu.threedns.meshup.files.PreparationCancelledException) {
                // Über die Benachrichtigung abgebrochen: Was noch fehlt, steht wieder als „nicht gesendet“ da.
                return@launch
            }
            val failed = results.count { it == eu.threedns.meshup.data.ChatRepository.Resend.FAILED }
            val gone = results.count { it == eu.threedns.meshup.data.ChatRepository.Resend.GONE }
            if (failed > 0 || gone > 0) withContext(Dispatchers.Main) { onResult(failed, gone) }
        }
    }

    /** Medien der Nachrichten speichern; liefert die Meldung für die Snackbar. */
    suspend fun saveMedia(ids: List<String>): String {
        val folders = ids.map { repo.saveMedia(it) }
        val ok = folders.filterNotNull()
        return when {
            ok.isEmpty() -> Strings.get(R.string.chat_save_failed)
            ids.size == 1 -> eu.threedns.meshup.files.MediaExport.savedMessage(ok.first())
            ok.size < ids.size -> Strings.get(R.string.chat_saved_partial, ok.size, ids.size)
            else -> Strings.plural(R.plurals.chat_saved_media, ok.size, ok.size)
        }
    }

    fun stopLive(messageId: String) = viewModelScope.launch { repo.stopLiveLocation(messageId) }

    // ---------------------------------------------------------------- Bitte um den Live-Standort

    /** Um den Live-Standort des Gegenübers bitten (siehe ChatRepository.requestLiveLocation). */
    fun requestLiveLocation(onResult: (ChatRepository.LocationRequestResult) -> Unit) =
        viewModelScope.launch { onResult(repo.requestLiveLocation(conversationId)) }

    fun declineLocationRequest(messageId: String) = viewModelScope.launch { repo.declineLocationRequest(messageId) }

    private val _locatingRequest = MutableStateFlow<String?>(null)

    /** Anfrage, für die nach „Teilen“ gerade gemessen wird – die Blase zeigt „Standort wird bestimmt …“. */
    val locatingRequest: StateFlow<String?> = _locatingRequest

    /** Anfrage mit dem eigenen Live-Standort beantworten: messen, teilen, Vordergrunddienst an (die App ist ja offen). */
    fun shareLocationForRequest(messageId: String, durationMs: Long, onResult: (eu.threedns.meshup.location.LocationRequestShare.Result) -> Unit) {
        if (_locatingRequest.value != null) return
        _locatingRequest.value = messageId
        viewModelScope.launch {
            try {
                val result = eu.threedns.meshup.location.LocationRequestShare.share(c.app, repo, messageId, durationMs)
                if (result == eu.threedns.meshup.location.LocationRequestShare.Result.SHARED) eu.threedns.meshup.location.LiveLocationService.start(c.app)
                onResult(result)
            } finally {
                _locatingRequest.value = null
            }
        }
    }

    /** Selbstlöschende Nachrichten: im Direktchat immer, in Gruppen nur als Admin. */
    val canChangeTimer: Boolean
        get() {
            val conv = conversation.value ?: return false
            if (conv.type == ConversationType.BROADCAST) return false
            if (conv.type != ConversationType.GROUP) return true
            val me = selfKey
            return conv.active && members.value.any { it.memberKey == me && it.admin }
        }

    fun setDisappearing(ms: Long) = viewModelScope.launch { repo.setDisappearing(conversationId, ms) }

    suspend fun nameOf(key: String): String = repo.displayName(key)

    fun startCall(video: Boolean = false): String? {
        val conv = conversation.value ?: return Strings.get(R.string.desktop_error_chat_not_found)
        // Netz-Chat (WhatsApp …): über die Bridge – Video nur, wo sie es für den Chat anbietet (Stufe 4).
        if (conv.type == ConversationType.NETWORK) return c.calls.startNetCall(conv, video = video)
        val key = conv.peerKey ?: return Strings.get(R.string.desktop_error_chat_not_found)
        return c.calls.startCall(key, video)
    }

    /** Netz-Chat, der sich über seine Bridge anrufen lässt (Einzelchat, Bridge mit call.v2, Fähigkeit „call“ des Chats). */
    val netCallable: StateFlow<Boolean> = combine(conversation, c.networks.callBridges) { conv, _ -> c.networks.canCall(conv) }.state(false)

    /** … auch als Videoanruf (Stufe 4, caps.call.video des Chats). */
    val netVideoCallable: StateFlow<Boolean> = combine(conversation, c.networks.callBridges) { conv, _ -> c.networks.canVideoCall(conv) }.state(false)

    /** Einzelchat mit einer gekoppelten Bridge selbst – dort gibt es keine Anrufknöpfe (die Bridge ist kein Gesprächspartner). */
    val isBridgeChat: StateFlow<Boolean> =
        combine(conversation, c.db.net().observeBridges()) { conv, bridges -> conv?.peerKey != null && bridges.any { it.key == conv.peerKey } }.state(false)

    /** Gruppenanruf mit [members], mit [video] als Gruppen-Videoanruf. Liefert eine Fehlermeldung oder null. */
    suspend fun startGroupCall(members: Collection<String>, video: Boolean = false): String? =
        c.calls.startGroupCall(conversationId, members, video = video)

    /** Dem laufenden Gruppenanruf dieser Gruppe beitreten. */
    suspend fun joinGroupCall(): String? = c.calls.joinGroupCall(conversationId)

    /** Wen man in dieser Gruppe anrufen kann: alle außer mir und Pseudonymen. */
    fun callableMembers(): List<GroupMemberEntity> = members.value.filter { !it.anonymous && !c.identities.isMine(it.memberKey) }

    /** Laufender Gruppenanruf in dieser Gruppe, dem ich beitreten kann; null = keiner (oder ich bin drin). */
    val ongoingCall: StateFlow<eu.threedns.meshup.call.OngoingGroupCall?> =
        combine(c.calls.ongoingGroupCalls, c.calls.state) { calls, s -> calls[conversationId]?.takeIf { s?.callId != it.callId } }.state(null)

    /** War der Anruf hinter diesem Chat-Eintrag ein Videoanruf? Dann wird auch per Video zurückgerufen. */
    suspend fun wasVideoCall(messageId: String): Boolean =
        c.db.calls().get(messageId.removePrefix("call-"))?.video == true

    fun addContact() = viewModelScope.launch {
        val key = conversation.value?.peerKey?.takeIf { eu.threedns.meshup.networks.NetIds.isKey(it) } ?: return@launch
        repo.addContact(key, peer.value?.name ?: "", verified = false)
    }

    /**
     * Mitglied [key] dieser Gruppe angetippt (Erwähnung, Bild am Absender): erst „Kontaktanfrage senden“ anbieten statt gleich
     * der Kontakt-Info (data.ContactRequests – kein gespeicherter Kontakt, nicht blockiert, nicht anonym, ich nicht als
     * Pseudonym hier)?
     */
    fun offersContactRequest(key: String): Boolean = ContactRequests.offer(
        conversation.value,
        members.value.firstOrNull { it.memberKey == key },
        memberContacts.value[key],
        c.identities.isMine(key),
    )

    /**
     * Kontaktanfrage an das Mitglied [key]: als Kontakt speichern und vorstellen, mit dieser Gruppe als Herkunft
     * (Payload.Profile.viaGroup). [onSent] erst danach; prüft die Regel noch einmal mit dem frischen Stand.
     */
    fun sendContactRequest(key: String, onSent: () -> Unit) = viewModelScope.launch {
        val conv = conversation.value
        val member = members.value.firstOrNull { it.memberKey == key }
        val contact = repo.getContact(key)
        if (member == null || !ContactRequests.offer(conv, member, contact, c.identities.isMine(key))) return@launch
        val name = contact?.name?.takeIf { it.isNotBlank() } ?: member.name
        runCatching { repo.addContact(key, name, verified = false, viaGroup = ContactRequests.viaGroup(conv)) }
            .onSuccess { onSent() }
            .onFailure { android.util.Log.w("ChatViewModel", "Kontaktanfrage an ${key.take(8)} gescheitert", it) }
    }

    fun setBlocked(blocked: Boolean) = viewModelScope.launch {
        conversation.value?.peerKey?.let { repo.setBlocked(it, blocked) }
    }

    fun setMuted(muted: Boolean) = viewModelScope.launch { repo.setMuted(conversationId, muted) }

    fun clearChat() = viewModelScope.launch { repo.clearChat(conversationId) }

    suspend fun draft(): String? = if (threadRoot != null) ThreadDrafts.get(conversationId, threadRoot)?.first else repo.conversation(conversationId).first()?.draft

    /** Entwurf samt seinen Erwähnungen; null = keiner. */
    suspend fun draftWithMentions(): Pair<String, List<Mention>>? =
        if (threadRoot != null) {
            ThreadDrafts.get(conversationId, threadRoot)
        } else {
            repo.conversation(conversationId).first()?.let { conv -> conv.draft?.let { it to Mentions.decode(conv.draftMentions) } }
        }

    override fun onCleared() {
        onHidden()
        super.onCleared()
    }

    companion object {
        private const val PAGE = 150
        private const val RECORDING_SIGNAL_MS = 3_000L
        private const val PIN_CLOCK_MS = 30_000L
        private const val VIEW_ONCE_RELEASE_MS = 500L

        /** Höchstens so viele Status-IDs je Abfrage (jede steht zweimal darin; ältere SQLite: 999 Parameter). */
        private const val MAX_STORY_IDS = 400
    }
}

/**
 * Entwürfe in Threads (data.Threads): nur im Speicher, je Chat und Wurzel – der gespeicherte Entwurf des Chats (Chatliste,
 * Mehrgeräte) bleibt der der Haupt-Timeline. Höchstens [MAX] (die ältesten fallen weg).
 */
internal object ThreadDrafts {
    private const val MAX = 32
    private val drafts = object : LinkedHashMap<String, Pair<String, List<Mention>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, List<Mention>>>?): Boolean = size > MAX
    }

    private fun key(conversationId: String, root: String) = conversationId + "\u0000" + root

    @Synchronized
    fun put(conversationId: String, root: String, text: String, mentions: List<Mention>) {
        if (text.isBlank()) drafts.remove(key(conversationId, root)) else drafts[key(conversationId, root)] = text to mentions
    }

    @Synchronized
    fun get(conversationId: String, root: String): Pair<String, List<Mention>>? = drafts[key(conversationId, root)]
}

/**
 * Ein ausgewähltes Foto oder Video vor dem Senden, mit eigener Bildunterschrift. Gedreht bzw. zugeschnitten zeigt [uri]
 * auf das bearbeitete Foto; [original] und [edit] halten fest, woraus es entstand – erneut bearbeitet wird vom Original aus.
 * Ein Video bleibt [uri]; zugeschnitten steht der Ausschnitt in [clip] (Anfang und Ende, geschnitten wird beim Senden).
 * [mentions]: Erwähnungen („@Name“) in [caption] – in Gruppen wie im Eingabefeld gewählt (util.Mentions).
 */
data class PendingMedia(
    val uri: Uri,
    val video: Boolean,
    val caption: String? = null,
    val original: Uri? = null,
    val edit: eu.threedns.meshup.files.PhotoEdit? = null,
    val clip: eu.threedns.meshup.files.ClipRange? = null,
    val mentions: List<Mention> = emptyList(),
)

/**
 * „online“ bzw. „zuletzt online …“ für das Gegenüber eines Netz-Einzelchats: der Online-Status laut Bridge, solange er bekannt
 * ist (auch „verborgen“), sonst – nur in Netzen ohne Live-Status ([live], siehe NetPresenceRules.stored) – das zuletzt
 * gemerkte „zuletzt online“ des Kontakts; leer = nichts zu sagen.
 */
internal fun netPresenceLine(
    p: eu.threedns.meshup.networks.NetPresenceView?,
    peer: eu.threedns.meshup.data.db.ExtContactEntity?,
    s: eu.threedns.meshup.data.AppSettings,
    live: Boolean,
): String = eu.threedns.meshup.ui.components.PresenceText.netStatus(p, eu.threedns.meshup.networks.NetPresenceRules.stored(peer?.lastSeen ?: 0, live), s)
