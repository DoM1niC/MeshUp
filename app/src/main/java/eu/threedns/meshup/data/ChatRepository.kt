package eu.threedns.meshup.data

import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.PollInfo
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.db.PollEntity
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.PluralsRes
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.audio.VoiceLimits
import eu.threedns.meshup.cards.CardPhotos
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.devices.GroupSync
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.CallDeletionEntity
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupBanEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.GroupTrustEntity
import eu.threedns.meshup.groups.GroupAuth
import eu.threedns.meshup.groups.GroupTrust
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.ReceiptEntity
import eu.threedns.meshup.data.db.ReceiptEnvelopeEntity
import eu.threedns.meshup.data.db.RequestState
import eu.threedns.meshup.data.db.quoteId
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.MediaExport
import eu.threedns.meshup.files.MediaPreparation
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.PreparationProgress
import eu.threedns.meshup.files.VideoPresets
import eu.threedns.meshup.files.VideoTrim
import eu.threedns.meshup.files.VideoNote
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.LocationInfo
import eu.threedns.meshup.mesh.protocol.LocationRequestInfo
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PayloadBudget
import eu.threedns.meshup.mesh.protocol.StickerPackShare
import eu.threedns.meshup.mesh.protocol.ProtocolException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import eu.threedns.meshup.net.firstUrl
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.util.Mentions
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Alles, was die Oberfläche mit Chats, Kontakten und Gruppen tut. */
class ChatRepository(
    private val db: AppDatabase,
    val identities: Identities,
    private val settings: SettingsRepository,
    private val media: MediaFiles,
    private val outbox: Outbox,
    private val compressor: MediaCompressor,
    private val export: MediaExport,
    /** Videos umwandeln und Dateien vorbereiten unter einem Vordergrunddienst, mit Fortschritt und „Abbrechen“. */
    val preparation: MediaPreparation,
    private val transfers: () -> FileTransfers,
) {
    val myKey: String = identities.mainKey

    /** Eigener Schlüssel in dieser Unterhaltung (Pseudonym bei anonymen Gruppen). */
    fun selfOf(conv: ConversationEntity): String = conv.selfKey ?: myKey

    /** null, wenn das Pseudonym dieser Unterhaltung fehlt — dann wird nichts gesendet. */
    private fun senderOf(conv: ConversationEntity): KeyPair? = identities.keyPair(conv.selfKey).also {
        if (it == null) android.util.Log.e("ChatRepository", "Pseudonym für ${conv.id} fehlt — sende nichts")
    }

    private val contacts = db.contacts()
    private val conversations = db.conversations()
    private val groups = db.groups()
    private val messages = db.messages()
    private val receipts = db.receipts()
    private val envelopes = db.envelopes()
    private val reactions = db.reactions()
    private val polls = db.polls()
    private val pins = db.pins()

    /** Rechnet fehlende oder alte Wellenformen von Sprachnachrichten aus der Tondatei nach. */
    val voiceWaves = eu.threedns.meshup.audio.VoiceWaveforms(messages)

    /** Mesh-Nodes der Gegenüber – für Gastverbindungen zu Kontakten mit anderen Nodes (mesh.GuestNodes). */
    val peerNodes = PeerNodes(db.peerNodes())

    /**
     * Mehrgeräte Phase 4: Zustand mit den anderen eigenen Geräten abgleichen (Kontakte, Chats, Lesestand, Profil, Anrufe).
     * Kommt nach dem Aufbau dazu (AppContainer); ohne weitere eigene Geräte schickt es nichts.
     */
    var ownState: OwnState? = null

    /**
     * Ein verpasster Anruf wurde eben ungelesen in Chat (ID) eingetragen ([logCall]). Der AppContainer liest ihn darüber gleich
     * mit, wenn man den Chat gerade unten vor sich hat (LiveRead) – sonst bliebe er ungelesen, bis man den Chat neu öffnet.
     */
    var onUnreadCall: ((String) -> Unit)? = null

    /**
     * Mehrgeräte Phase 7: Was dieses Gerät als Pseudonym in einer anonymen Gruppe schickt, an die anderen eigenen Geräte mit
     * demselben Pseudonym (nie im Abgleich des Kontos). Kommt nach dem Aufbau dazu; ohne solche Geräte schickt es nichts.
     */
    var pseudonyms: PseudonymFanout? = null

    /**
     * Gerätelisten (Mehrgeräte): Ein Zweitgerät signiert Gruppenstände mit seinem Geräteschlüssel und legt die eigene, vom
     * Konto signierte Liste bei; widerrufene Geräte zählen beim Prüfen nicht. Kommt nach dem Aufbau dazu (AppContainer).
     */
    var devices: eu.threedns.meshup.devices.DeviceLists? = null

    /**
     * Netze über eine Bridge (Plan „MeshUp-Bridges“): Was in einem Netz-Chat ([ConversationType.NETWORK]) geschieht – senden,
     * reagieren, bearbeiten, löschen, lesen –, geht als NetSend bzw. NetRead an die Bridge statt an Teilnehmer. Kommt nach dem
     * Aufbau dazu (AppContainer); ohne bleibt ein Netz-Chat stumm.
     */
    var networks: eu.threedns.meshup.networks.Networks? = null

    /**
     * MeshUp-Communitys (docs/communities-meshup.md): beigelegter Community-Stand für neue Mitglieder einer Gruppe der Community
     * und Abgleich nach eigenen Admin-Aktionen (Admins der Ankündigungsgruppe = Admins der Community, Mitglieder neuer Gruppen in
     * die Ankündigungsgruppe). Kommt nach dem Aufbau dazu (AppContainer).
     */
    var communities: MeshCommunities? = null

    // ---------------------------------------------------------------- Lesen

    fun chatList(): Flow<List<ChatListRow>> = conversations.observeList()

    /**
     * Die Chatliste für Beobachter, die sie dauernd brauchen (Startseite, Widgets, Computer): eine gemeinsame Abfrage für alle,
     * gedrosselt vor der Abfrage und nur bei echter Änderung weitergegeben ([ChatListSource]). Für einmaliges Lesen ([chatList]
     * mit first()) lieber [chatList] – das ist immer ganz frisch.
     */
    val sharedChatList: Flow<List<ChatListRow>> by lazy { ChatListSource(db).rows }
    fun conversation(id: String): Flow<ConversationEntity?> = conversations.observe(id)
    /** Alle Nachrichten eines Chats samt Thread-Antworten (Computer vor Stufe 36); der Chat zeigt [mainMessages] bzw. [threadMessages]. */
    fun messages(conversationId: String, limit: Int): Flow<List<MessageRow>> = messages.observeConversation(conversationId, limit)

    /** Haupt-Timeline ohne Thread-Antworten (data.Threads), neueste zuerst. */
    fun mainMessages(conversationId: String, limit: Int): Flow<List<MessageRow>> = messages.observeMain(conversationId, limit)

    /** Antworten im Thread [root] (ohne die Wurzel), neueste zuerst. */
    fun threadMessages(conversationId: String, root: String, limit: Int): Flow<List<MessageRow>> = messages.observeThread(conversationId, root, limit)

    /** Zusammenfassungen der Threads eines Chats (Zahl, letzte Antwort, Ungelesenes), neueste Aktivität zuerst. */
    fun threadSummaries(conversationId: String): Flow<List<eu.threedns.meshup.data.db.ThreadSummaryRow>> = messages.observeThreadSummaries(conversationId)

    /** Wie [threadSummaries], einmal (Computer). */
    suspend fun threadSummariesNow(conversationId: String): List<eu.threedns.meshup.data.db.ThreadSummaryRow> = messages.threadSummaries(conversationId)
    fun messageRow(id: String): Flow<MessageRow?> = messages.observeRow(id)

    /** Eine Nachricht mit Absender und Zitat wie im Chat, einmal. */
    suspend fun messageRowNow(id: String): MessageRow? = messages.row(id)
    fun media(conversationId: String): Flow<List<MessageEntity>> = messages.observeMedia(conversationId)
    fun mediaLinksDocs(conversationId: String): Flow<List<MessageEntity>> = messages.observeMediaLinksDocs(conversationId)
    fun viewerMedia(conversationId: String): Flow<List<eu.threedns.meshup.data.db.ViewerMediaRow>> = messages.observeViewerMedia(conversationId)
    fun commonGroups(key: String): Flow<List<ConversationEntity>> = conversations.observeGroupsOf(key)
    /**
     * Reaktionen, Umfragen und Stimmen eines Chats – ab [since] (Zeit der Nachricht): Der offene Chat nimmt die älteste geladene
     * Nachricht, dann läuft jede Änderung nur durch das geladene Fenster statt durch den ganzen Verlauf.
     */
    fun reactions(conversationId: String, since: Long = Long.MIN_VALUE): Flow<List<eu.threedns.meshup.data.db.ReactionEntity>> =
        reactions.observeForConversation(conversationId, since)
    fun polls(conversationId: String, since: Long = Long.MIN_VALUE): Flow<List<PollEntity>> = polls.observeForConversation(conversationId, since)
    fun pollVotes(conversationId: String, since: Long = Long.MIN_VALUE): Flow<List<PollVoteEntity>> = polls.observeVotesForConversation(conversationId, since)

    /** Dateien der Nachrichten eines Chats ab [since] (wie [reactions]). */
    fun files(conversationId: String, since: Long = Long.MIN_VALUE): Flow<List<eu.threedns.meshup.data.db.FileStatus>> =
        db.files().observeForConversation(conversationId, since)

    /**
     * Suche in allen Chats – samt .vcf/.ics, die als Datei kamen, nach den Namen bzw. dem Titel darin ([cardFileHits]). Einmal je
     * Eingabe (wie die Suche im Chat), nicht bei jeder Änderung der Datenbank neu: Sie läuft durch alle Nachrichten.
     */
    suspend fun searchMessages(query: String): List<eu.threedns.meshup.data.db.SearchHit> =
        CardFileSearch.merge(messages.searchAll(likePattern(query), plainLikePattern(query), looseLikePattern(query)), cardFileHits(null, query), SEARCH_ALL_LIMIT)

    /** Wie [searchMessages], nur in Chats einer Community (Netz bzw. MeshUp) – „Nachrichten in Communitys“ im Reiter Communitys. */
    suspend fun searchCommunityMessages(query: String): List<eu.threedns.meshup.data.db.SearchHit> =
        messages.searchCommunities(likePattern(query), plainLikePattern(query), looseLikePattern(query))

    /** Wie [searchMessages] als Flow mit genau einem Ergebnis (etwa für first()) – beobachtet die Datenbank nicht. */
    fun searchAll(query: String): Flow<List<eu.threedns.meshup.data.db.SearchHit>> = kotlinx.coroutines.flow.flow { emit(searchMessages(query)) }

    /**
     * Treffer der Textsuche in einem Chat (IDs, neueste zuerst) – auch .vcf/.ics als Datei nach den Namen darin. [timeline]: nur
     * in der Haupt-Timeline bzw. einem Thread (der Chat sucht, was er zeigt, data.Threads); der Computer sucht im ganzen Chat.
     */
    suspend fun search(conversationId: String, query: String, timeline: Timeline = Timeline.All): List<String> {
        if (query.isBlank()) return emptyList()
        val pattern = likePattern(query)
        val ids = when (timeline) {
            Timeline.All -> messages.search(conversationId, pattern, plainLikePattern(query), looseLikePattern(query))
            Timeline.Main -> messages.searchInMain(conversationId, pattern, plainLikePattern(query), looseLikePattern(query))
            is Timeline.Thread -> messages.searchInThread(conversationId, timeline.root, pattern, plainLikePattern(query), looseLikePattern(query))
        }
        val known = ids.toHashSet()
        val cardHits = cardFileHits(conversationId, query).filter { it.id !in known }
        val cards = if (timeline == Timeline.All || cardHits.isEmpty()) {
            cardHits
        } else {
            val inside = messages.getMany(cardHits.map { it.id }).filter { inTimeline(it, timeline) }.mapTo(HashSet()) { it.id }
            cardHits.filter { it.id in inside }
        }
        if (cards.isEmpty()) return ids
        val times = messages.getMany(ids).associate { it.id to it.timestamp }
        return (ids.map { it to (times[it] ?: 0L) } + cards.map { it.id to it.timestamp }).sortedByDescending { it.second }.map { it.first }
    }

    /**
     * .vcf- bzw. .ics-Dateien (fertig bzw. eigene, klein genug für eine Karte), in deren Namen bzw. Titel [query] steht –
     * als Treffer wie eine Karten-Nachricht ([CardFileSearch]). Gelesen wird je Datei einmal (CardReader merkt sie sich).
     */
    private suspend fun cardFileHits(conversationId: String?, query: String): List<eu.threedns.meshup.data.db.SearchHit> =
        messages.cardFiles(conversationId, Cards.MAX_FILE_BYTES.toLong()).mapNotNull { row ->
            if (!Cards.isCardFile(row.fileName, row.fileMime, row.fileSize)) return@mapNotNull null
            val card = eu.threedns.meshup.cards.CardReader.file(transfers(), row.fileId, row.fileName, row.fileMime, row.fileSize) ?: return@mapNotNull null
            row.hit.takeIf { CardFileSearch.matches(card.summary, query) }?.let { CardFileSearch.asCard(it, card.kind, card.summary) }
        }

    /** Position einer Nachricht von unten (0 = neueste) in [timeline] — zum Nachladen vor dem Hinspringen. */
    suspend fun positionOf(conversationId: String, messageId: String, timeline: Timeline = Timeline.All): Int = when (timeline) {
        Timeline.All -> messages.newerThan(conversationId, messageId)
        Timeline.Main -> messages.newerThanInMain(conversationId, messageId)
        is Timeline.Thread -> messages.newerThanInThread(conversationId, timeline.root, messageId)
    }

    /** Steht [m] in [timeline]? Die Wurzel eines Threads steht in der Haupt-Timeline und oben in ihrem Thread. */
    fun inTimeline(m: MessageEntity, timeline: Timeline): Boolean = when (timeline) {
        Timeline.All -> true
        Timeline.Main -> m.threadRootId == null
        is Timeline.Thread -> m.threadRootId == timeline.root || m.id == timeline.root
    }

    /** Kann der Chat Threads (data.Threads)? Broadcast-Listen nie, Netz-Chats nur mit caps.thread. */
    fun threadsAllowed(conv: ConversationEntity?): Boolean =
        Threads.allowedIn(conv, conv?.type == ConversationType.NETWORK && eu.threedns.meshup.networks.NetCaps.parse(conv.capabilities, conv.network).thread)

    /**
     * Thread einer neuen Nachricht in [conv] (data.Threads): Wurzel (nie verschachtelt), Antwortziel und ob es nur der Rückfall ist –
     * [replyTo] = echte Antwort im Thread, sonst die jüngste Nachricht des Threads bzw. die Wurzel. null = kein Thread bzw. der Chat
     * kann keine (dann [replyWithoutThread]).
     */
    private suspend fun threadLink(conv: ConversationEntity, thread: String?, replyTo: String?): Threads.Link? {
        val wanted = thread ?: return null
        if (conv.type != ConversationType.NETWORK && !threadsAllowed(conv)) return null
        val root = Threads.normalize(wanted, messages.get(wanted)?.takeIf { it.conversationId == conv.id })
        val network = conv.type == ConversationType.NETWORK
        val latest = messages.latestInThread(conv.id, root, confirmedOnly = network)
        // Netz-Chat ohne caps.thread: nur in einen Thread, der schon hereinkam (die Daten gewinnen) – ohne neue anzufangen.
        if (network && !threadsAllowed(conv) && (latest == null || conv.netKind == "channel")) return null
        return Threads.link(root, replyTo, latest.takeIf { replyTo == null })
    }

    /**
     * Antwortziel, wenn [thread] gewünscht war, der Chat aber keine Threads kann: in einem Netz-Chat ohne Threads eine Antwort auf
     * die Wurzel (so bleibt der Zusammenhang wie bei Geräten ohne Threads), in Broadcast-Listen nur [replyTo].
     */
    private fun replyWithoutThread(conv: ConversationEntity, thread: String?, replyTo: String?): String? =
        replyTo ?: thread?.takeIf { conv.type == ConversationType.NETWORK }
    fun adminGroups(): Flow<List<ConversationEntity>> = conversations.observeAdminGroups(myKey)
    fun contact(key: String): Flow<ContactEntity?> = contacts.observe(key)
    fun savedContacts(): Flow<List<ContactEntity>> = contacts.observeSaved()

    /** Chat → Zeit der letzten eigenen Nachricht („Zuletzt kontaktiert“ beim Teilen und Weiterleiten). */
    suspend fun lastOwnPerChat(): Map<String, Long> = messages.lastOwnPerChat().associate { it.id to it.at }
    fun allContacts(): Flow<List<ContactEntity>> = contacts.observeAll()
    fun contacts(keys: List<String>): Flow<List<ContactEntity>> = contacts.observeMany(keys)
    fun groupMembers(groupId: String): Flow<List<GroupMemberEntity>> = groups.observeMembers(groupId)
    /** Zustellstand je Empfänger – bei einer Rundnachricht der ihrer Kopien in den Einzelchats. */
    fun receipts(messageId: String): Flow<List<ReceiptEntity>> = receipts.observeForMessageOrCopies(messageId)

    /**
     * Lesestände der Mitglieder einer Matrix-Gruppe (networks.NetReadMarks), zuletzt gelesen zuerst. Leer, wo das Netz sie nicht
     * allen zeigt, und wie bei MeshUp, solange die eigenen Lesebestätigungen aus sind: Wer selbst keine sendet, sieht keine.
     */
    fun readMarks(conversationId: String): Flow<List<eu.threedns.meshup.data.db.NetReadMarkRow>> = flow {
        if (!eu.threedns.meshup.networks.NetReadMarks.shown(conversations.get(conversationId))) {
            emit(emptyList())
            return@flow
        }
        emitAll(
            settings.settings.map { it.readReceipts }.distinctUntilChanged().flatMapLatest { on ->
                if (on) db.net().observeReadMarks(conversationId) else flowOf(emptyList())
            },
        )
    }

    /** Eigene Sprachnachrichten des Chats, die alle Empfänger abgespielt haben (blaues Mikrofon wie bei WhatsApp); ab [since] wie [reactions]. */
    fun heardVoice(conversationId: String, since: Long = Long.MIN_VALUE): Flow<Set<String>> = flow {
        // Netz-Gruppe (Bridge-Link 1.20): Bestätigungen gibt es nur von denen, die etwas gemeldet haben – gehört haben müssen
        // alle Mitglieder, die beim Senden dabei waren (ohne einen selbst und eigene weitere Nummern), wie beim Blau der Haken.
        val conv = conversations.get(conversationId)
        val net = networks
        val rows = if (conv?.type == ConversationType.NETWORK && conv.peerKey == null && net != null) {
            receipts.observeNetHeardVoice(conversationId, since, net.ownKeysOf(conv))
        } else {
            receipts.observeHeardVoice(conversationId, since)
        }
        emitAll(rows.map { it.toSet() }.distinctUntilChanged())
    }

    /** Chatliste: letzte Nachrichten, die eigene Sprachnachrichten sind und die alle abgespielt haben (blaues Mikrofon wie [heardVoice]). */
    fun lastVoiceHeard(): Flow<Set<String>> = flow {
        val excluded = networks?.ownKeysAll() ?: listOf(myKey)
        emitAll(receipts.observeLastHeardVoice(excluded).map { it.toSet() }.distinctUntilChanged())
    }

    /** Zahl neben „Medien, Links und Doks“ (Kontaktinfo) – gezählt, nicht geladen. */
    fun mediaCount(conversationId: String): Flow<Int> = messages.observeGalleryTotal(conversationId)

    /** Vorschauleiste von „Medien, Links und Doks“: die neuesten [limit] Fotos und Videos mit Vorschaubild. */
    fun mediaStrip(conversationId: String, limit: Int = MEDIA_STRIP_LIMIT): Flow<List<MessageEntity>> = messages.observeMediaStrip(conversationId, limit)

    /**
     * Mehrgeräte, Zweitgerät: Empfänger dieser Nachricht, die nur das Hauptgerät erreicht (ältere App-Version) und für die
     * es den Umschlag noch nicht abgeholt hat – die Nachrichteninfo zeigt „Wartet auf dein Hauptgerät“.
     */
    fun waitingForPrimary(messageId: String): Flow<List<String>> = db.ownRelays().observeWaiting(messageId)
    val unreadChats: Flow<Int> = conversations.observeUnreadChats()

    suspend fun getConversation(id: String): ConversationEntity? = conversations.get(id)
    suspend fun getContact(key: String): ContactEntity? = contacts.get(key)
    suspend fun getMessage(id: String): MessageEntity? = messages.get(id)
    suspend fun members(groupId: String): List<GroupMemberEntity> = groups.members(groupId)

    suspend fun displayName(key: String): String {
        if (identities.isMine(key)) return Strings.get(R.string.data_you)
        // Kontakt in einem anderen Netz (x:…): Name laut Bridge.
        if (NetIds.isExternal(key)) return db.net().extContact(key)?.name?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.net_unknown_contact)
        return contacts.get(key)?.displayName() ?: fallbackName(key)
    }

    /** Profilbild hier zu [key]: MeshUp-Kontakt bzw. Kontakt in einem anderen Netz (x:…, Bild laut Bridge); null = keins. */
    suspend fun avatarPathOf(key: String): String? =
        if (NetIds.isExternal(key)) db.net().extContact(key)?.avatarPath else contacts.get(key)?.avatarPath

    // ---------------------------------------------------------------- Kontakte

    /**
     * Kontakt speichern (QR-Code, „In der Nähe“, Vorschlag aus dem Adressbuch). Liefert die
     * Konversations-ID. [viaDirectory]: über das Verzeichnis gefunden – steht in der Vorstellung. [nodes]: seine
     * Mesh-Nodes aus der Kontaktkarte (siehe mesh.NodeHints). [viaGroup]: Kontaktanfrage aus dieser MeshUp-Gruppe heraus
     * (ContactRequests.viaGroup) – steht ebenfalls in der Vorstellung.
     */
    suspend fun addContact(
        key: String,
        name: String,
        verified: Boolean,
        viaDirectory: Boolean = false,
        nodes: List<String> = emptyList(),
        viaGroup: String? = null,
    ): String {
        require(key.length == 64 && key != myKey) { "Ungültiger Schlüssel" }
        val now = System.currentTimeMillis()
        // Nodes aus der Kontaktkarte zuerst: Damit erreicht die Vorstellung ihn auch, wenn wir keinen Node teilen.
        if (nodes.isNotEmpty()) peerNodes.learn(key, nodes, eu.threedns.meshup.mesh.NodeHints.SOURCE_CARD, now = now)
        val existing = db.withWriteTransaction {
            val before = contacts.get(key)
            contacts.upsert(
                before?.copy(
                    saved = true,
                    verified = before.verified || verified,
                    name = before.name.ifBlank { name },
                ) ?: ContactEntity(key = key, name = name, saved = true, verified = verified, createdAt = now),
            )
            before
        }
        val isNew = conversations.get(key) == null
        val conv = ensureDirectConversation(key)
        // Damit die Gegenseite weiß, wer wir sind, auch bevor wir schreiben.
        if (existing?.saved != true) outbox.announce(outbox.introduce(key, viaDirectory, viaGroup))
        if (isNew) applyDefaultTimer(conv.id)
        // Mehrgeräte: auch auf den anderen eigenen Geräten gespeichert (und bestätigt, wenn es hier neu bestätigt ist).
        val newlyVerified = verified && existing?.verified != true
        if (existing?.saved != true || newlyVerified) {
            ownState?.contactChanged(key, saved = true, verified = true.takeIf { newlyVerified })
        }
        return conv.id
    }

    /**
     * Eigene Mesh-Nodes an alle, die unser Profil haben oder gespeichert sind ([Payload.Nodes]): klein, ohne Weckruf – geht mit
     * der nächsten Verbindung mit ([Outbox.RECEIPT_TAG]). So erreichen uns Kontakte auch nach einem Wechsel des Nodes. Nicht an
     * Bridges (die erreicht das Handy über ihre feste Adresse) und nicht an Blockierte.
     */
    suspend fun announceNodes(nodes: List<String>) {
        val bridges = db.net().bridges().mapTo(HashSet()) { it.key }
        val version = System.currentTimeMillis()
        val ids = mutableListOf<String>()
        val done = HashSet<String>()
        for (c in contacts.observeAll().first()) {
            if (c.blocked || identities.isMine(c.key) || !NetIds.isKey(c.key) || c.key in bridges) continue
            if (!c.saved && c.profileSentVersion <= 0) continue
            // Mit den eigenen Postfächern samt Ablage-Token nur für ihn (mesh.Mailbox).
            ids += outbox.seal(c.key, Payload.Nodes(nodes, version, outbox.mailboxHintsFor(c.key)), messageId = Outbox.RECEIPT_TAG)
            done += c.key
        }
        // Admins unserer Gruppen, denen wir das Postfach genannt haben (shareMailboxWithAdmins): auch ohne Profil.
        for (a in hintedAdmins()) {
            if (a in done || identities.isMine(a) || !NetIds.isKey(a) || contacts.get(a)?.blocked == true) continue
            ids += outbox.seal(a, Payload.Nodes(nodes, version, outbox.mailboxHintsFor(a)), messageId = Outbox.RECEIPT_TAG)
        }
        outbox.announce(ids)
    }

    /**
     * Eigene Abwesenheit eintragen, ändern oder beenden (null) und den Kontakten sagen ([Payload.Away]): an alle, die unser Profil
     * haben oder gespeichert sind – klein und ohne Weckruf wie [announceNodes]. Nicht an Bridges (Netze kennen das nicht) und
     * nicht an Blockierte. Die anderen eigenen Geräte übernehmen sie als Einstellung und schicken selbst nichts.
     */
    suspend fun setAway(away: Away?) {
        val info = settings.setAway(away).info() ?: return
        val bridges = db.net().bridges().mapTo(HashSet()) { it.key }
        val ids = mutableListOf<String>()
        for (c in contacts.observeAll().first()) {
            if (c.blocked || identities.isMine(c.key) || !NetIds.isKey(c.key) || c.key in bridges) continue
            if (!c.saved && c.profileSentVersion <= 0) continue
            ids += outbox.seal(c.key, Payload.Away(info), messageId = Outbox.RECEIPT_TAG)
        }
        outbox.announce(ids)
    }

    /** Admins, denen wir unser Postfach genannt haben (mesh.Mailbox.hintedAdmins) – setzt der AppContainer. */
    var hintedAdmins: () -> Set<String> = { emptySet() }
    var markHinted: (Collection<String>) -> Unit = {}

    /**
     * Sammel-Ablage (docs/plan-sender-keys.md Etappe 1): Wer eine Gruppe verwaltet, legt Ankündigungen und Gruppenstände nur in
     * Postfächer, deren Hinweis er hat – bisher nur von Mitgliedern, die ihm ihr Profil schickten (meist nur dem Admin, der sie
     * aufnahm). Deshalb nennt ein Mitglied jedem Admin seiner Gruppen einmal seine Postfächer ([Payload.Nodes], als Bestätigung:
     * ohne Weckruf); Änderungen bekommen sie danach mit [announceNodes]. Nicht an Blockierte, nicht mit ausgeschaltetem Postfach,
     * nicht an Admins, die schon unser Profil (samt Hinweis) haben.
     */
    suspend fun shareMailboxWithAdmins(admins: Collection<String>) {
        val s = settings.settings.value
        if (!s.mailboxEnabled || !s.meshNodesEnabled) return
        val known = hintedAdmins()
        val nodes = eu.threedns.meshup.mesh.NodeHints.advertised(s.meshNodesEnabled, s.meshNodes)
        val version = System.currentTimeMillis()
        val ids = mutableListOf<String>()
        val sent = mutableListOf<String>()
        for (a in admins.distinct()) {
            if (a in known || identities.isMine(a) || !NetIds.isKey(a)) continue
            val c = contacts.get(a)
            if (c?.blocked == true || (c != null && c.profileSentVersion > 0)) continue
            val hints = outbox.mailboxHintsFor(a)
            if (hints.isNullOrEmpty()) continue
            ids += outbox.seal(a, Payload.Nodes(nodes, version, hints), messageId = Outbox.RECEIPT_TAG)
            sent += a
        }
        if (sent.isEmpty()) return
        markHinted(sent)
        outbox.announce(ids)
    }

    /** Chat, den man selbst beginnt (Kontaktauswahl): neue Chats bekommen die Standard-Nachrichtendauer. */
    suspend fun startChat(key: String): String {
        val isNew = conversations.get(key) == null
        val conv = ensureDirectConversation(key)
        if (isNew) applyDefaultTimer(conv.id)
        return conv.id
    }

    private suspend fun applyDefaultTimer(conversationId: String) {
        val default = settings.settings.value.defaultDisappearingMs
        if (default > 0) setDisappearing(conversationId, default)
    }

    suspend fun renameContact(key: String, alias: String?) {
        val c = contacts.get(key) ?: return
        val clean = alias?.trim()?.ifBlank { null }?.take(MAX_NAME)
        db.changeContact(key) { it.copy(alias = clean, saved = true) }
        // Umbenennen speichert eine „unbekannte Nummer" – die Gegenseite erfährt es wie beim Hinzufügen.
        if (!c.saved) outbox.announce(outbox.introduce(key))
        ownState?.contactChanged(key, saved = true.takeIf { !c.saved }, alias = clean.orEmpty())
    }

    suspend fun setBlocked(key: String, blocked: Boolean) {
        // Kontakte in einem anderen Netz blockiert man dort (die App bietet es für sie nicht an).
        if (!NetIds.isKey(key)) return
        val c = db.withWriteTransaction {
            val before = contacts.get(key) ?: ContactEntity(key = key, name = "", createdAt = System.currentTimeMillis())
            contacts.upsert(before.copy(blocked = blocked))
            before
        }
        if (c.blocked != blocked) ownState?.contactChanged(key, blocked = blocked)
    }

    /**
     * Kontakt [key] wurde blockiert bzw. wieder freigegeben – hier, am Computer oder auf einem anderen eigenen Gerät (AppContainer
     * beobachtet die Liste). Blockiert sieht er wie bei WhatsApp weder Profilbild noch Info noch Online-Status: Bestehende
     * Verbindungen bekommen noch das eingeschränkte Profil und „offline“ und enden (neue weist die Engine ab), und ein Live-Standort
     * im Einzelchat endet. Das Hauptgerät schickt ihm zusätzlich das eingeschränkte Profil übers Mesh – mit neuer Version, sonst
     * nähme er es nicht an. Freigegeben bekommt er mit neuer Version wieder das volle.
     */
    suspend fun onBlockChanged(key: String, blocked: Boolean) {
        if (!NetIds.isKey(key) || identities.isMine(key)) return
        if (blocked) {
            outbox.shutOut(key)
            val now = System.currentTimeMillis()
            for (m in messages.ownLive(now)) if (m.conversationId == key) stopLiveLocation(m.id)
        }
        if (!identities.local.isPrimary) return
        val c = contacts.get(key) ?: return
        // Hatte er unser Profil nie, gibt es nichts zu löschen – und freigegeben stellen wir uns nicht ungefragt vor.
        if (c.profileSentVersion <= 0) return
        settings.bumpProfileVersion()
        settings.awaitProfile()
        outbox.profileIfNeeded(key)?.let { outbox.announce(it) }
    }

    suspend fun setVerified(key: String) {
        // Kein Schlüssel, keine Sicherheitsnummer: x:-Kontakte sind nie „bestätigt“ (Plan §7.5).
        if (!NetIds.isKey(key)) return
        val c = contacts.get(key) ?: return
        db.changeContact(key) { it.copy(verified = true, saved = true) }
        if (!c.saved) outbox.announce(outbox.introduce(key))
        ownState?.contactChanged(key, saved = true.takeIf { !c.saved }, verified = true)
    }

    /** Wie bei WhatsApp: der Chat bleibt, der Kontakt wird zur „unbekannten Nummer". */
    suspend fun deleteContact(key: String) {
        val c = contacts.get(key) ?: return
        db.changeContact(key) { it.copy(saved = false, alias = null, verified = false) }
        ownState?.contactChanged(key, saved = false, alias = "", verified = false)
    }

    suspend fun ensureContact(key: String, nameHint: String = ""): ContactEntity {
        contacts.get(key)?.let { return it }
        val c = ContactEntity(key = key, name = nameHint.take(MAX_NAME), createdAt = System.currentTimeMillis())
        // Kontakte in einem anderen Netz stehen in ext_contacts, nie in contacts (dort ist jeder ein Schlüssel).
        if (!NetIds.isKey(key)) return c
        contacts.insertIgnore(c)
        return contacts.get(key) ?: c
    }

    suspend fun ensureDirectConversation(key: String): ConversationEntity {
        // Ein Einzelchat gehört immer zu einem MeshUp-Schlüssel; Netz-Chats legt nur networks.Networks an.
        if (!NetIds.isKey(key)) throw IllegalArgumentException("Kein Einzelchat mit ${key.take(12)}: kein MeshUp-Schlüssel")
        conversations.get(key)?.let {
            // Gruppen-IDs sind UUIDs, Direktchat-IDs Schlüssel — eine Kollision wäre ein Angriff.
            check(it.type == ConversationType.DIRECT) { "Konversations-ID-Konflikt" }
            return it
        }
        ensureContact(key)
        val now = System.currentTimeMillis()
        val conv = ConversationEntity(
            id = key,
            type = ConversationType.DIRECT,
            peerKey = key,
            createdAt = now,
            lastActivity = now,
        )
        conversations.insertIgnore(conv)
        return conversations.get(key) ?: conv
    }

    // ---------------------------------------------------------------- Senden

    private suspend fun recipientsOf(conv: ConversationEntity): List<String> = when (conv.type) {
        ConversationType.DIRECT -> listOfNotNull(conv.peerKey)
        // Eine Broadcast-Liste schickt selbst nie etwas – jede Nachricht geht als Kopie über die Einzelchats.
        ConversationType.BROADCAST -> emptyList()
        // Netz-Chat: Die Teilnehmer (x:…) bekommen nie direkt etwas – alles geht als NetSend an die Bridge (networks.Networks).
        ConversationType.NETWORK -> emptyList()
        // Eine MeshUp-Community ist kein Chat – geschrieben wird in ihrer Ankündigungsgruppe.
        ConversationType.COMMUNITY -> emptyList()
        else -> if (conv.active) groups.members(conv.id).map { it.memberKey }.filter { !identities.isMine(it) } else emptyList()
    }

    /**
     * Chat für den Abgleich mit den eigenen anderen Geräten (Mehrgeräte): nicht für anonyme Gruppen (Pseudonyme bleiben
     * auf dem Gerät, das beigetreten ist) und Broadcast-Listen (nur auf diesem Gerät; ihre Kopien gleichen sich als
     * Einzelchat-Nachrichten ab).
     */
    private fun syncChatOf(conv: ConversationEntity): String? =
        // Netz-Chats gleichen sich über die Bridge ab (Echo an alle eigenen Geräte), nicht über Payload.Own.
        conv.id.takeIf { conv.selfKey == null && conv.type != ConversationType.BROADCAST && conv.type != ConversationType.NETWORK }

    /**
     * [payload] an alle im Chat – und als Abgleich an die eigenen anderen Geräte ([sync]); auf einem Zweitgerät an ältere
     * Gegenüber über das Hauptgerät. Liefert die Umschläge zum Verschicken.
     */
    private suspend fun sealToChat(
        conv: ConversationEntity,
        payload: Payload,
        sender: KeyPair,
        messageId: String? = null,
        ttlMillis: Long = eu.threedns.meshup.mesh.MeshEngine.ENVELOPE_TTL_MS,
        sync: Boolean = true,
        /** Nur an diese (etwa die Admins einer Ankündigungsgruppe, data.Tallies); null = alle im Chat. */
        only: List<String>? = null,
    ): List<String> {
        val recipients = only?.filter { !identities.isMine(it) } ?: recipientsOf(conv)
        val ids = outbox.sealToChat(if (sync) syncChatOf(conv) else null, recipients, payload, messageId, sender, ttlMillis).all
        // Anonyme Gruppe: an die anderen eigenen Geräte mit diesem Pseudonym (gesammelt, zeitlich entkoppelt).
        if (sync) conv.selfKey?.let { pseudonyms?.mirror(it, conv.id, payload) }
        return ids
    }

    /**
     * Textnachricht senden. Ohne fertige Vorschau [link] reicht [latePreview] sie für den ersten Link
     * hinterher nach ([addLinkPreview]) – auch beim Senden vom Computer oder aus der Benachrichtigung.
     * In Netz-Chats geht nachreichen nicht: Dort wartet die Nachricht kurz auf die Vorschau (Networks.sendText).
     * [keepDraft] = Entwurf im Chat stehen lassen (geplante Nachrichten). [mentions] = Erwähnungen in [text] (nur in Gruppen,
     * siehe [Mentions]) – sie rücken mit, wenn außen Leerraum wegfällt.
     */
    suspend fun sendText(
        conversationId: String,
        text: String,
        replyTo: String? = null,
        link: LinkPreviewInfo? = null,
        latePreview: Boolean = true,
        keepDraft: Boolean = false,
        mentions: List<Mention> = emptyList(),
        /** Im Thread mit dieser Wurzel (data.Threads); [replyTo] ist dann eine echte Antwort darin. */
        thread: String? = null,
    ): String? {
        val (body, spans) = Mentions.trimmed(text, mentions, MAX_TEXT)
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val preview = link?.takeIf { trimmed.contains(it.url.removePrefix("https://").removePrefix("http://").take(40)) }
        val id = sendMessage(
            conversationId, MessageKind.TEXT, body, null, replyTo,
            Extras(link = preview, keepDraft = keepDraft, latePreview = latePreview, mentions = spans, thread = thread),
        )
        if (id != null && preview == null && latePreview && conversations.get(conversationId)?.type != ConversationType.NETWORK) {
            firstUrl(trimmed)?.let { url -> onSentWithoutPreview?.invoke(id, url) }
        }
        return id
    }

    /** Eine Textnachricht mit Link ging ohne Vorschau raus (siehe LatePreviews). */
    var onSentWithoutPreview: ((messageId: String, url: String) -> Unit)? = null

    /** Standort senden; [liveForMs] > 0 = Live-Standort für diese Dauer. */
    /** Antwort auf einen Status: als Nachricht im Einzelchat mit dem Verfasser, mit Zitat des Status. */
    /**
     * Chat mit dem Verfasser eines Status (Status-Betrachter: Kopfzeile bzw. „Chat öffnen“): bei MeshUp-Kontakten der
     * Einzelchat (wird bei Bedarf angelegt), bei Status aus einem anderen Netz der Einzelchat dort. null = keiner möglich.
     */
    suspend fun chatForStory(authorKey: String, storyId: String): String? {
        if (NetIds.isExternal(authorKey)) {
            val story = db.stories().get(storyId)?.takeIf { it.authorKey == authorKey } ?: return null
            return networks?.directChatForStatus(story)?.id
        }
        ensureContact(authorKey)
        return ensureDirectConversation(authorKey).id
    }

    /**
     * Chat mit [viewerKey], der den eigenen Status [storyId] angesehen hat („Gesehen von“): MeshUp-Kontakte bekommen ihren
     * Einzelchat (bei Bedarf angelegt), Betrachter aus einem anderen Netz (P6) den Einzelchat dort (über die Bridge, wie bei
     * einer Erwähnung). null = kein Chat möglich – kein eigener Status, kein Betrachter davon, ich selbst.
     */
    suspend fun chatForViewer(storyId: String, viewerKey: String): String? {
        val story = db.stories().get(storyId)?.takeIf { it.authorKey == myKey } ?: return null
        if (viewerKey == myKey || db.stories().view(story.id, viewerKey) == null) return null
        return if (NetIds.isExternal(viewerKey)) networks?.directChatWith(viewerKey) else startChat(viewerKey)
    }

    suspend fun sendStoryReply(authorKey: String, storyId: String, text: String): String? {
        val trimmed = text.trim().takeIf { it.isNotEmpty() } ?: return null
        // Status aus einem anderen Netz (P6): Antwort mit Status-Zitat in den Einzelchat im Netz (über die Bridge).
        if (NetIds.isExternal(authorKey)) {
            val story = db.stories().get(storyId)?.takeIf { it.authorKey == authorKey } ?: return null
            return networks?.replyToStatus(story, trimmed.take(MAX_TEXT))
        }
        ensureContact(authorKey)
        val conv = ensureDirectConversation(authorKey)
        return sendMessage(conv.id, MessageKind.TEXT, trimmed.take(MAX_TEXT), null, null, Extras(storyId = storyId))
    }

    /**
     * Status in Chats teilen ([SharedStories]): je Chat eine Nachricht nur mit der ID des Status – die Vorschau sieht dort nur,
     * wer den Status sehen darf. Nur MeshUp-Status, die hier noch liegen, und nur in Chats mit dem eigenen Konto
     * ([SharedStories.canShareIn]); andere Chats zählen als übersprungen. Der Entwurf im Chat bleibt.
     */
    suspend fun shareStory(storyId: String, conversationIds: List<String>): ForwardResult {
        val targets = conversationIds.distinct()
        val story = db.stories().get(storyId)?.takeIf { SharedStories.canShare(it) && it.expiresAt > System.currentTimeMillis() }
            ?: return ForwardResult(0, targets.size, Strings.get(R.string.story_unavailable))
        var sent = 0
        var skipped = 0
        for (convId in targets) {
            val conv = conversations.get(convId)?.takeIf { SharedStories.canShareIn(it) }
            val id = conv?.let {
                sendMessage(it.id, MessageKind.STORY, SharedStories.fallbackText(), null, null, Extras(storyId = SharedStories.sharedId(story.id), keepDraft = true))
            }
            if (id != null) sent++ else skipped++
        }
        return ForwardResult(sent, skipped, null)
    }

    /**
     * Umfrage senden; null, wenn Frage, Antworten oder Ende nicht passen. [endsAt] = Ende der Laufzeit (in dieser Uhr,
     * null = ohne): in der Zukunft und höchstens ein Jahr hin. Zum Ende schickt [PollEnds] den Endstand von selbst.
     */
    suspend fun sendPoll(conversationId: String, question: String, options: List<String>, multiple: Boolean, endsAt: Long? = null, thread: String? = null): String? {
        val q = question.trim().take(Polls.MAX_QUESTION).takeIf { it.isNotEmpty() } ?: return null
        val clean = Polls.cleanOptions(options) ?: return null
        if (endsAt != null && !Polls.validEnd(endsAt, System.currentTimeMillis())) return null
        return sendMessage(conversationId, MessageKind.POLL, q, null, null, Extras(poll = PollInfo(clean, multiple, endsAt), thread = thread))
    }

    /**
     * Kontakte bzw. einen Termin als Karte senden (vorbereitet mit [Cards.prepareContacts], [Cards.prepareEvent] oder
     * [Cards.fromFile]). Die vCard bzw. das iCalendar liegt danach als Datei bei der Nachricht; ältere Versionen
     * bekommen den lesbaren Text ([Cards.fallback]). [messageId]: Platzhalter einer nicht vorbereiteten Datei ersetzen.
     */
    suspend fun sendCard(
        conversationId: String,
        card: Cards.Prepared,
        replyTo: String? = null,
        timestamp: Long? = null,
        messageId: String? = null,
        thread: String? = null,
    ): String? {
        if (card.kind != MessageKind.CONTACT && card.kind != MessageKind.EVENT) return null
        val attachment = Attachment(card.kind, card.data.toByteArray(Charsets.UTF_8))
        return sendMessage(conversationId, card.kind, card.summary, attachment, replyTo, Extras(timestamp = timestamp, id = messageId, thread = thread))
    }

    /** Nimmt der Chat Karten? Netz-Chats nur, wenn die Bridge sie kann (rich.v1); alle anderen ja. */
    private suspend fun takesCards(conversationId: String): Boolean {
        val conv = conversations.get(conversationId) ?: return true
        return conv.type != ConversationType.NETWORK || networks?.canSendCards(conv) == true
    }

    /**
     * Karte (Kontakte, Termin) an einen Chat. Kann ein Netz-Chat keine Karten (Bridge ohne rich.v1), geht sie als lesbarer
     * Text ([cardFallback]) – statt still zu fehlen (Weiterleiten, Teilen an mehrere Chats).
     */
    private suspend fun sendCardTo(conv: ConversationEntity, kind: Int, bytes: ByteArray, summary: String?, extras: Extras): String? {
        if (!takesCards(conv.id)) {
            val text = cardFallback(kind, bytes.toString(Charsets.UTF_8), summary).take(MAX_TEXT)
            return sendMessage(conv.id, MessageKind.TEXT, text, null, null, extras)
        }
        return sendMessage(conv.id, kind, summary, Attachment(kind, bytes), null, extras)
    }

    /** Lesbarer Text einer Karte für ältere Versionen – in der Sprache und Zeitzone dieses Geräts. */
    private fun cardFallback(kind: Int, data: String, summary: String?): String =
        Cards.fallback(Cards.Prepared(kind, data, summary.orEmpty()), AppTexts, Strings.locale.value, java.time.ZoneId.systemDefault(), CardPhotos::windowsZone)

    /**
     * Kleine .vcf- bzw. .ics-Datei als Karte (siehe [Cards.fromFile]) – null, wenn es keine ist; dann geht sie als
     * gewöhnliche Datei. Gelesen wird nur, was nach Name bzw. MIME-Typ eine sein kann.
     */
    private suspend fun cardFromFile(uri: Uri, nameOverride: String?, mimeOverride: String?): Cards.Prepared? = withContext(Dispatchers.IO) {
        val name = nameOverride ?: compressor.nameOf(uri)
        val mime = mimeOverride ?: compressor.mimeOf(uri)
        if (Cards.kindOfFile(name, mime) == null) return@withContext null
        val size = compressor.sizeOf(uri)
        if (size > Cards.MAX_FILE_BYTES) return@withContext null
        // Begrenzt von Hand gelesen ([readAtMost]): InputStream.readNBytes(int) gibt es erst ab Android 13.
        val bytes = runCatching { compressor.open(uri)?.use { it.readAtMost(Cards.MAX_FILE_BYTES + 1) } }.getOrNull() ?: return@withContext null
        Cards.fromFile(bytes, name, mime, CardPhotos::shrink, CardPhotos::windowsZone)
    }

    /** Eigene Stimme setzen (vollständige Auswahl; leer = zurückziehen) und an alle im Chat schicken – nur bis zum Ende. */
    suspend fun vote(messageId: String, choices: Set<Int>) {
        val m = messages.get(messageId) ?: return
        if (m.deleted || m.kind != MessageKind.POLL) return
        val conv = conversations.get(m.conversationId) ?: return
        if (conv.type == ConversationType.GROUP && !conv.active) return
        val me = selfOf(conv)
        val now = System.currentTimeMillis()
        // Prüfen und Speichern in einem Zug: Beendet der Ersteller gerade (closePoll), zählt die Stimme ganz oder gar nicht.
        val stored = db.withWriteTransaction<Boolean> {
            val poll = polls.get(messageId) ?: return@withWriteTransaction false
            if (poll.isEnded(now) || !Polls.validChoices(choices, poll.optionList().size, poll.multiple)) return@withWriteTransaction false
            val existing = polls.vote(messageId, me)
            if (existing != null && existing.choiceSet() == choices) return@withWriteTransaction false
            polls.upsertVote(PollVoteEntity(messageId, me, Polls.encodeChoices(choices), maxOf(now, (existing?.at ?: 0) + 1)))
            true
        }
        if (!stored) return
        // Netz-Chat: an die Bridge (sie zählt im Netz, das Echo erreicht die anderen eigenen Geräte).
        if (conv.type == ConversationType.NETWORK) {
            networks?.vote(conv, m, choices.sorted(), polls.vote(messageId, me)?.at ?: now)
            return
        }
        val sender = senderOf(conv) ?: return
        // Zeitstempel wie gespeichert (logische Uhr): so gewinnt die neueste Stimme auch zwischen den eigenen Geräten.
        val at = polls.vote(messageId, me)?.at ?: now
        val payload = Payload.Vote(messageId.substringBefore('~'), choices.sorted(), conv.id.takeIf { conv.type == ConversationType.GROUP }, at)
        outbox.announce(sealToChat(conv, payload, sender, only = tallyRecipients(conv, m)))
    }

    /**
     * Eigene Umfrage beenden – von Hand oder zum Ende der Laufzeit ([PollEnds], dann mit [closedAt] = Ende): den
     * Endstand festhalten und als [Payload.PollClose] an alle im Chat schicken, an die auch die Stimmen gehen. Was
     * danach ankommt, zählt nicht mehr. false, wenn es nicht (mehr) geht: fremd, gelöscht oder schon beendet.
     */
    suspend fun closePoll(messageId: String, closedAt: Long = System.currentTimeMillis()): Boolean {
        val m = messages.get(messageId) ?: return false
        if (m.kind != MessageKind.POLL) return false
        val conv = conversations.get(m.conversationId) ?: return false
        // Netz-Chats: Umfragen lassen sich dort nicht beenden (WhatsApp kennt das nicht).
        if (conv.type == ConversationType.NETWORK) return false
        // Endstand lesen und beenden in einem Zug – eine gleichzeitig ankommende Stimme ist ganz dabei oder gar nicht.
        val votes: List<PollVoteEntity> = db.withWriteTransaction<List<PollVoteEntity>?> {
            val poll = polls.get(messageId) ?: return@withWriteTransaction null
            if (!Polls.canClose(m.outgoing, m.deleted, poll.closedAt)) return@withWriteTransaction null
            polls.votes(messageId).takeIf { polls.close(messageId, closedAt) > 0 }
        } ?: return false
        // Gruppe verlassen: bleibt hier beendet, schicken lässt sich nichts mehr.
        if (conv.type == ConversationType.GROUP && !conv.active) return true
        val sender = senderOf(conv) ?: return true
        val payload = Payload.PollClose(messageId.substringBefore('~'), conv.id.takeIf { conv.type == ConversationType.GROUP }, closedAt, Polls.finalInfo(votes))
        outbox.announce(sealToChat(conv, payload, sender))
        return true
    }

    suspend fun sendLocation(conversationId: String, lat: Double, lon: Double, accuracy: Float, liveForMs: Long = 0, thread: String? = null): String? {
        val liveUntil = if (liveForMs > 0) System.currentTimeMillis() + liveForMs else 0
        return sendMessage(
            conversationId,
            MessageKind.LOCATION,
            null,
            null,
            null,
            Extras(location = LocationInfo(lat, lon, accuracy, liveUntil), thread = thread),
        )
    }

    // ---------------------------------------------------------------- Bitte um den Live-Standort

    /** Ergebnis von [requestLiveLocation]: neue Anfrage ([LocationRequests.Check.OK]) bzw. warum nicht; [messageId] auch die schon offene. */
    data class LocationRequestResult(val check: LocationRequests.Check, val messageId: String? = null)

    /** Anfragen nacheinander: Zwei schnelle Klicks ergeben nicht zwei offene Anfragen. */
    private val locationRequestLock = Mutex()

    /**
     * Im Einzelchat um den Live-Standort bitten ([LocationRequests]) – höchstens eine offene Anfrage je Chat, nicht bei
     * Blockierten und nicht, solange das Gegenüber ihn schon teilt. Geht als Textnachricht mit Anfrage hinaus; ältere
     * Versionen sehen nur den Text.
     */
    suspend fun requestLiveLocation(conversationId: String): LocationRequestResult = locationRequestLock.withLock {
        val conv = conversations.get(conversationId) ?: return@withLock LocationRequestResult(LocationRequests.Check.NOT_DIRECT)
        val now = System.currentTimeMillis()
        val peer = conv.peerKey.takeIf { conv.type == ConversationType.DIRECT }
        val open = peer?.let { messages.openOutgoingRequest(conv.id, now) }
        val check = LocationRequests.check(
            type = conv.type,
            blocked = peer != null && contacts.get(peer)?.blocked == true,
            openRequest = open != null,
            peerSharing = peer != null && messages.liveFrom(conv.id, peer, now) > 0,
        )
        if (check != LocationRequests.Check.OK) return@withLock LocationRequestResult(check, open?.id)
        val id = sendMessage(
            conv.id,
            MessageKind.LOCATION_REQUEST,
            LocationRequests.fallbackText(),
            null,
            null,
            Extras(requestUntil = now + LocationRequests.TTL_MS, keepDraft = true),
        )
        LocationRequestResult(if (id != null) LocationRequests.Check.OK else LocationRequests.Check.BLOCKED, id)
    }

    /**
     * Eingehende Anfrage ablehnen: hier „Du hast abgelehnt“, der Anfragende sieht „Abgelehnt“
     * ([Payload.LocationRequestAnswer]). false, wenn sie nicht (mehr) offen ist.
     */
    suspend fun declineLocationRequest(messageId: String): Boolean {
        val m = messages.get(messageId) ?: return false
        val now = System.currentTimeMillis()
        val conv = answerableRequestChat(m, now) ?: return false
        if (messages.answerRequest(m.id, RequestState.DECLINED) == 0) return false
        val sender = senderOf(conv) ?: return true
        val answer = Payload.LocationRequestAnswer(m.id.substringBefore('~'), Payload.LocationRequestAnswer.DECLINED, now)
        // Mehrgeräte: auch an die eigenen anderen Geräte – dort gilt die Anfrage dann ebenso als abgelehnt.
        outbox.announce(sealToChat(conv, answer, sender))
        return true
    }

    /**
     * Eingehende Anfrage mit dem eigenen Live-Standort beantworten: Live-Standort für [liveForMs] in genau diesem Chat
     * (wie aus dem Anhänge-Blatt, mit Verweis auf die Anfrage) und die Anfrage als geteilt markieren. Liefert die ID
     * des Live-Standorts, null, wenn die Anfrage nicht (mehr) offen ist. Den Vordergrunddienst startet der Aufrufer
     * ([eu.threedns.meshup.location.LiveLocationService]).
     */
    suspend fun shareLocationForRequest(messageId: String, lat: Double, lon: Double, accuracy: Float, liveForMs: Long): String? {
        if (!LocationRequests.validDuration(liveForMs)) return null
        val m = messages.get(messageId) ?: return null
        val now = System.currentTimeMillis()
        val conv = answerableRequestChat(m, now) ?: return null
        // Erst festhalten, dann senden: Tippt man in App und Benachrichtigung zugleich, wird nur einmal geteilt.
        if (messages.answerRequest(m.id, RequestState.SHARED) == 0) return null
        return sendMessage(
            conv.id,
            MessageKind.LOCATION,
            null,
            null,
            null,
            Extras(location = LocationInfo(lat, lon, accuracy, now + liveForMs), answersRequest = m.id.substringBefore('~')),
        )
    }

    /** Einzelchat einer offenen eingehenden Anfrage, auf die man antworten kann (nicht blockiert); sonst null. */
    private suspend fun answerableRequestChat(m: MessageEntity, now: Long): ConversationEntity? {
        if (!LocationRequests.canAnswer(m, now)) return null
        val conv = conversations.get(m.conversationId)?.takeIf { it.type == ConversationType.DIRECT } ?: return null
        val peer = conv.peerKey ?: return null
        return conv.takeIf { contacts.get(peer)?.blocked != true }
    }

    /**
     * Foto senden; [viewOnce] = „Einmal ansehen“ (ohne Bildunterschrift, nie im Album, ohne Kameradaten).
     * Scheitert schon das Vorbereiten oder wird es abgebrochen (Album abgebrochen), bleibt es als fehlgeschlagene
     * Nachricht stehen ([keepUnsent]). [mentions] = Erwähnungen in der Bildunterschrift (nur in Gruppen, [mentionsFor]).
     */
    suspend fun sendImage(
        conversationId: String,
        uri: Uri,
        caption: String?,
        replyTo: String? = null,
        quality: MediaQuality = MediaQuality.MEDIUM,
        album: AlbumInfo? = null,
        timestamp: Long? = null,
        viewOnce: Boolean = false,
        messageId: String? = null,
        mentions: List<Mention> = emptyList(),
        /** Im Thread mit dieser Wurzel (data.Threads). */
        thread: String? = null,
    ): String? {
        val id = messageId ?: UUID.randomUUID().toString()
        return try {
            sendImageNow(conversationId, uri, caption, replyTo, quality, album, timestamp, viewOnce, id, mentions, thread)
        } catch (e: Exception) {
            val (text, spans) = captionOf(caption, mentions, viewOnce)
            withContext(NonCancellable) {
                keepUnsent(id, conversationId, MessageKind.IMAGE, text, replyTo, album.takeIf { !viewOnce }, timestamp, viewOnce, uri, null, e, mentions = spans, thread = thread) { m ->
                    sendImage(conversationId, uri, caption, m.quoteId, quality, album, m.timestamp, viewOnce, m.id, mentions, m.threadRootId)
                }
            }
            throw e
        }
    }

    /**
     * Sticker senden ([Stickers], aus data.StickerStore): [bytes] = das WebP (bzw. bei [StickerInfo.lottie] das Lottie-JSON),
     * [still] = Standbild als Vorschau (WebP/PNG) für Datei-Angebote. Passt er samt Angaben in einen Umschlag, geht er wie ein
     * Foto (Payload.Message.image) – ältere Versionen zeigen dann ein Foto –, sonst (animiert bis 500 KiB, Lottie) als
     * Datei-Angebot. Ohne Text, ohne Album. Als Pseudonym nur im Umschlag (Dateien gehen dort nicht).
     */
    suspend fun sendSticker(
        conversationId: String,
        bytes: ByteArray,
        info: eu.threedns.meshup.mesh.protocol.StickerInfo,
        width: Int,
        height: Int,
        replyTo: String? = null,
        still: ByteArray? = null,
        /** Im Thread mit dieser Wurzel (data.Threads). */
        thread: String? = null,
    ): String? {
        val conv = conversations.get(conversationId) ?: return null
        val sticker = Stickers.encode(info.copy(id = Stickers.idOf(bytes)))
        if (!info.lottie) {
            val probe = Payload.Message(
                id = UUID.randomUUID().toString(),
                sentAt = System.currentTimeMillis(),
                groupId = conv.id.takeIf { conv.type == ConversationType.GROUP },
                image = bytes,
                imageWidth = width,
                imageHeight = height,
                replyTo = replyTo ?: thread,
                expiresInMs = conv.disappearingMs,
                sticker = Stickers.decode(sticker),
                thread = thread,
            )
            if (PayloadBudget.fits(probe)) {
                return sendMessage(conversationId, MessageKind.IMAGE, null, Attachment(MessageKind.IMAGE, bytes, width, height), replyTo, Extras(sticker = sticker, thread = thread))
            }
        }
        if (conv.selfKey != null) throw IllegalStateException(Strings.get(R.string.data_error_anonymous_large_files))
        if (conv.type == ConversationType.GROUP && !conv.active) return null
        if (conv.type == ConversationType.DIRECT && contacts.get(conv.peerKey!!)?.blocked == true) return null
        requireBroadcastTargets(conv)
        val id = UUID.randomUUID().toString()
        val mime = if (info.lottie) Stickers.MIME_LOTTIE else (Stickers.imageMime(bytes.copyOf(minOf(bytes.size, 64))) ?: Stickers.MIME_WEBP)
        val name = if (info.lottie) "sticker.json" else "sticker.${mime.substringAfter('/')}"
        val offer = transfers().prepareOutgoing(bytes.inputStream(), name, mime, bytes.size.toLong(), id).copy(
            thumbnail = still?.takeIf { it.size <= 160 * 1024 },
            width = width,
            height = height,
        )
        try {
            val thumbPath = offer.thumbnail?.let { media.saveThumbnail(id, it) }
            return sendFileMessage(conv, id, offer, null, thumbPath, replyTo, sticker = sticker, thread = thread)
        } catch (e: Exception) {
            withContext(NonCancellable) { deleteUnreferencedFiles(listOf(offer.fileId.toHex())) }
            throw e
        }
    }

    /**
     * Sticker-Paket in Chat [conversationId] teilen (data.StickerPacks, aufgerufen von StickerStore.sharePack): [full] = Paketdatei
     * mit allen Stickern. Passt sie samt Hinweis für ältere Versionen in einen Umschlag, geht sie darin; sonst als P2P-Datei wie ein
     * Video, und die Nachricht trägt nur die Vorschau ([preview], erst dann gebaut). Nicht in Netz-Chats (null), als Pseudonym
     * nur im Umschlag. [label] = Zeile der Nachricht („Sticker-Paket „Name““).
     */
    suspend fun sendStickerPack(
        conversationId: String,
        full: ByteArray,
        preview: suspend () -> ByteArray,
        label: String,
        fallback: String,
        replyTo: String? = null,
        /** Im Thread mit dieser Wurzel (data.Threads). */
        thread: String? = null,
    ): String? {
        val conv = conversations.get(conversationId) ?: return null
        if (conv.type == ConversationType.NETWORK) return null
        val probe = Payload.Message(
            id = UUID.randomUUID().toString(),
            sentAt = System.currentTimeMillis(),
            groupId = conv.id.takeIf { conv.type == ConversationType.GROUP },
            text = fallback,
            replyTo = replyTo ?: thread,
            expiresInMs = conv.disappearingMs,
            thread = thread,
            stickerPack = StickerPackShare(full),
        )
        if (PayloadBudget.fits(probe)) {
            return sendMessage(conv.id, MessageKind.STICKER_PACK, label, Attachment(MessageKind.STICKER_PACK, full), replyTo, Extras(keepDraft = true, thread = thread))
        }
        if (conv.selfKey != null) throw IllegalStateException(Strings.get(R.string.data_error_anonymous_large_files))
        if (full.size > StickerPacks.MAX_FILE_BYTES) throw IllegalStateException(Strings.get(R.string.sticker_pack_error_too_large))
        if (conv.type == ConversationType.GROUP && !conv.active) return null
        if (conv.type == ConversationType.DIRECT && contacts.get(conv.peerKey!!)?.blocked == true) return null
        requireBroadcastTargets(conv)
        val id = UUID.randomUUID().toString()
        val name = StickerPacks.decode(full)?.name ?: label
        val offer = transfers().prepareOutgoing(full.inputStream(), StickerPacks.fileName(name), StickerPacks.MIME, full.size.toLong(), id)
        try {
            val sent = sendMessage(conv.id, MessageKind.STICKER_PACK, label, Attachment(MessageKind.STICKER_PACK, preview()), replyTo, Extras(id = id, keepDraft = true, thread = thread, stickerPackFile = offer))
            if (sent == null) withContext(NonCancellable) { deleteUnreferencedFiles(listOf(offer.fileId.toHex())) }
            return sent
        } catch (e: Exception) {
            withContext(NonCancellable) { deleteUnreferencedFiles(listOf(offer.fileId.toHex())) }
            throw e
        }
    }

    /** Bildunterschrift samt Erwähnungen, wie sie mitgeht ([Mentions.caption]); „Einmal ansehen“ hat keine. */
    private fun captionOf(caption: String?, mentions: List<Mention>, viewOnce: Boolean): Pair<String?, List<Mention>> =
        if (viewOnce) null to emptyList() else Mentions.caption(caption, mentions, MAX_TEXT)

    private suspend fun sendImageNow(
        conversationId: String,
        uri: Uri,
        caption: String?,
        replyTo: String?,
        quality: MediaQuality,
        album: AlbumInfo?,
        timestamp: Long?,
        viewOnce: Boolean,
        id: String,
        mentions: List<Mention>,
        thread: String?,
    ): String? {
        val conv = conversations.get(conversationId) ?: return null
        // Als Pseudonym keine Kameradaten mitschicken — sie könnten das Gerät verraten. Bei „Einmal
        // ansehen“ auch nicht: Ort und Gerät sollen nicht länger leben als das Foto selbst.
        val anonymous = conv.selfKey != null
        val (text, spans) = captionOf(caption, mentions, viewOnce)
        val albumInfo = album.takeIf { !viewOnce }
        // So wird die Nachricht verschickt: Das Bild muss samt Bildunterschrift, Album und Kodierung in einen
        // Umschlag passen – sonst scheiterte das Versiegeln mit „Nachricht zu groß“.
        val probe = Payload.Message(
            id = UUID.randomUUID().toString(),
            sentAt = System.currentTimeMillis(),
            groupId = conv.id.takeIf { conv.type == ConversationType.GROUP },
            text = text,
            // Im Thread geht immer ein Antwortziel mit (echt oder Rückfall) – so lang wie eine ID.
            replyTo = replyTo ?: thread,
            expiresInMs = conv.disappearingMs,
            album = albumInfo,
            mentions = mentionsFor(conv, text, spans),
            thread = thread,
        )
        val image = withContext(Dispatchers.IO) {
            media.encodeForMessage(uri, quality, keepExif = !anonymous && !viewOnce) {
                PayloadBudget.fits(probe.copy(image = it.bytes, imageWidth = it.width, imageHeight = it.height))
            }
        }
        val attachment = Attachment(
            kind = MessageKind.IMAGE,
            bytes = image.bytes,
            width = image.width,
            height = image.height,
        )
        return sendMessage(
            conversationId, MessageKind.IMAGE, text, attachment, replyTo,
            Extras(album = albumInfo, timestamp = timestamp, viewOnce = viewOnce, id = id, mentions = spans, thread = thread),
        )
    }

    /**
     * Sprachnachricht aus einer fertigen Aufnahme; die Datei wird übernommen. [viewOnce] = „Einmal
     * anhören“; [radio] = Aufnahme eines Funkspruchs, dessen ID [messageId] schon im TALK an die
     * Mitglieder ging. Zu lang für einen Umschlag, geht sie als Datei ([VoiceLimits]).
     */
    suspend fun sendVoice(
        conversationId: String,
        recording: File,
        durationMs: Int,
        waveform: ByteArray,
        replyTo: String? = null,
        viewOnce: Boolean = false,
        radio: Boolean = false,
        messageId: String? = null,
        /** Im Thread mit dieser Wurzel (data.Threads). */
        thread: String? = null,
    ): String? {
        val bytes = withContext(Dispatchers.IO) { recording.readBytes().also { recording.delete() } }
        if (bytes.isEmpty() || bytes.size > VoiceLimits.MAX_FILE_BYTES) return null
        val conv = conversations.get(conversationId) ?: return null
        // Ohne Wellenform: Sie verriete vorab etwas über den Inhalt und bliebe stehen.
        return sendVoiceBytes(conv, messageId, bytes, durationMs, waveform.takeIf { !viewOnce }, replyTo, viewOnce, radio, thread = thread)
    }

    /**
     * Sprachnachricht im Umschlag, solange sie samt Kodierung hineinpasst – sonst wie ein Video als Datei-Angebot
     * mit Dauer und Wellenform ([VoiceLimits]); [offer] = schon vorhandenes Manifest (Weiterleiten). Als Pseudonym
     * gibt es keine Dateien: Dann bleibt es beim Umschlag, und eine zu lange steht als fehlgeschlagen da.
     */
    private suspend fun sendVoiceBytes(
        conv: ConversationEntity,
        messageId: String?,
        bytes: ByteArray,
        durationMs: Int,
        waveform: ByteArray?,
        replyTo: String?,
        viewOnce: Boolean,
        radio: Boolean,
        forwarded: Boolean = false,
        offer: FileOffer? = null,
        thread: String? = null,
    ): String? {
        val inline = offer == null && fitsInline(conv, bytes, durationMs, waveform, replyTo ?: thread, viewOnce, radio, thread)
        if (inline || conv.selfKey != null) {
            val attachment = Attachment(kind = MessageKind.VOICE, bytes = bytes, durationMs = durationMs, waveform = waveform)
            return sendMessage(conv.id, MessageKind.VOICE, null, attachment, replyTo, Extras(forwarded = forwarded, viewOnce = viewOnce, radio = radio, id = messageId, thread = thread))
        }
        if (conv.type == ConversationType.GROUP && !conv.active) return null
        if (conv.type == ConversationType.DIRECT && contacts.get(conv.peerKey!!)?.blocked == true) return null
        val id = messageId ?: UUID.randomUUID().toString()
        val file = offer ?: voiceOffer(id, bytes, durationMs)
        val now = System.currentTimeMillis()
        val recipients = recipientsOf(conv)
        val link = threadLink(conv, thread, replyTo)
        val entity = MessageEntity(
            id = id,
            conversationId = conv.id,
            senderKey = selfOf(conv),
            outgoing = true,
            kind = MessageKind.VOICE,
            // Abgespielt wird aus der eigenen Tondatei; die Blöcke holen sich die Empfänger.
            mediaPath = media.saveVoice(id, bytes),
            mediaDuration = durationMs,
            waveform = waveform,
            fileId = file.fileId.toHex(),
            played = true,
            replyToId = link?.replyTo ?: replyWithoutThread(conv, thread, replyTo),
            timestamp = now,
            sentAt = now,
            status = if (recipients.isEmpty()) MessageStatus.READ else MessageStatus.PENDING,
            forwarded = forwarded,
            expiresAt = if (conv.disappearingMs > 0) now + conv.disappearingMs else 0,
            viewOnce = viewOnce,
            threadRootId = link?.root,
            replyFallback = link?.fallback == true,
        )
        db.withWriteTransaction {
            messages.insertIgnore(entity)
            conversations.setLast(conv.id, id, now)
            conversations.setDraft(conv.id, null)
        }
        deliver(id, payloadFor(entity, conv, null, file = file), conv, recipients)
        return id
    }

    /** Passt die Sprachnachricht samt Kodierung in einen Umschlag (und nimmt der Empfänger sie so an)? */
    private fun fitsInline(
        conv: ConversationEntity,
        bytes: ByteArray,
        durationMs: Int,
        waveform: ByteArray?,
        replyTo: String?,
        viewOnce: Boolean,
        radio: Boolean,
        thread: String? = null,
    ): Boolean {
        if (bytes.size > MediaFiles.MAX_VOICE_BYTES) return false
        val probe = Payload.Message(
            id = UUID.randomUUID().toString(),
            sentAt = System.currentTimeMillis(),
            groupId = conv.id.takeIf { conv.type == ConversationType.GROUP },
            replyTo = replyTo,
            audio = bytes,
            audioDurationMs = durationMs,
            waveform = waveform,
            expiresInMs = conv.disappearingMs,
            radio = radio,
            thread = thread,
        )
        return PayloadBudget.fits(if (viewOnce) ViewOnce.wrap(probe, ViewOnce.Kind.VOICE) else probe)
    }

    /** Tondatei einer langen Sprachnachricht als Datei vorbereiten (verschlüsselt, in Blöcken). */
    private suspend fun voiceOffer(id: String, bytes: ByteArray, durationMs: Int): FileOffer {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.ROOT).format(java.util.Date())
        val offer = transfers().prepareOutgoing(bytes.inputStream(), VoiceLimits.fileName(stamp), VoiceLimits.MIME, bytes.size.toLong(), id)
        // Die Dauer auch im Manifest: Ältere Versionen zeigen sie dann an der Audiodatei.
        return offer.copy(durationMs = durationMs)
    }

    /**
     * Lange Sprachnachricht (als Datei gekommen) ist vollständig: als Tondatei ablegen, damit sie sich wie jede
     * andere abspielen lässt; die Blöcke bleiben für andere Empfänger. [fileId] null = alle, die noch fehlen
     * (beim Start). Die Wellenform rechnet [voiceWaves] nach, falls sie fehlt.
     */
    suspend fun materializeVoices(fileId: String? = null) {
        for (m in if (fileId == null) messages.voicesAwaitingAudio() else messages.voicesAwaitingAudioFor(fileId)) {
            val id = m.fileId ?: continue
            val f = db.files().get(id)?.takeIf { it.complete && it.size <= VoiceLimits.MAX_RECEIVED_FILE_BYTES } ?: continue
            val bytes = try {
                java.io.ByteArrayOutputStream(f.size.toInt()).also { transfers().export(id, it) }.toByteArray()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ChatRepository", "Sprachnachricht ${m.id} nicht lesbar", e)
                continue
            }
            val path = withContext(Dispatchers.IO) { media.saveVoice(m.id, bytes) }
            if (messages.setVoicePath(m.id, path) == 0) {
                // Inzwischen gelöscht oder schon da.
                media.delete(path)
                continue
            }
            voiceWaves.request(m.copy(mediaPath = path))
        }
    }

    /**
     * Große Datei (Dokument, Video, Original-Foto) P2P senden: verschlüsseln, in
     * Blöcke teilen, nur das Manifest geht per Umschlag. [onProgress] 0..1. Das Vorbereiten läuft unter dem
     * Vordergrunddienst ([MediaPreparation]); abgebrochen bleibt die Datei als „nicht gesendet“ stehen. [mentions] =
     * Erwähnungen in der Bildunterschrift (nur in Gruppen, [mentionsFor]).
     */
    suspend fun sendFile(
        conversationId: String,
        uri: Uri,
        caption: String? = null,
        replyTo: String? = null,
        nameOverride: String? = null,
        mimeOverride: String? = null,
        album: AlbumInfo? = null,
        timestamp: Long? = null,
        viewOnce: Boolean = false,
        messageId: String? = null,
        mentions: List<Mention> = emptyList(),
        /** Im Thread mit dieser Wurzel (data.Threads). */
        thread: String? = null,
        onProgress: (Float) -> Unit = {},
    ): String? {
        // Kleine .vcf- bzw. .ics-Datei ohne Bildunterschrift (vom Computer, aus „Dokument“, an MeshUp geteilt): als Karte –
        // ältere Empfänger lesen dann den Text statt einer Datei, die erst P2P kommen muss. Sonst wie jede Datei – auch in
        // einem Netz-Chat, dessen Bridge keine Karten kann (dann bekommt das Netz die Datei selbst).
        if (caption.isNullOrBlank() && album == null && !viewOnce && takesCards(conversationId)) {
            cardFromFile(uri, nameOverride, mimeOverride)?.let { card -> return sendCard(conversationId, card, replyTo, timestamp, messageId, thread) }
        }
        val id = messageId ?: UUID.randomUUID().toString()
        return try {
            preparation.item(PreparationProgress.kindOf(mimeOverride ?: compressor.mimeOf(uri)), conversationId) { report ->
                sendFileNow(conversationId, uri, caption, replyTo, nameOverride, mimeOverride, album, timestamp, viewOnce, id, mentions = mentions, thread = thread) {
                    onProgress(it)
                    report(it)
                }
            }
        } catch (e: Exception) {
            val (text, spans) = captionOf(caption, mentions, viewOnce)
            withContext(NonCancellable) {
                keepUnsent(id, conversationId, MessageKind.FILE, text, replyTo, album.takeIf { !viewOnce }, timestamp, viewOnce, uri, mimeOverride, e, mentions = spans, thread = thread) { m ->
                    sendFile(conversationId, uri, caption, m.quoteId, nameOverride, mimeOverride, album, m.timestamp, viewOnce, m.id, mentions, m.threadRootId)
                }
            }
            throw e
        }
    }

    private suspend fun sendFileNow(
        conversationId: String,
        uri: Uri,
        caption: String?,
        replyTo: String?,
        nameOverride: String?,
        mimeOverride: String?,
        album: AlbumInfo?,
        timestamp: Long?,
        viewOnce: Boolean,
        id: String,
        videoNote: Boolean = false,
        mentions: List<Mention> = emptyList(),
        thread: String? = null,
        onProgress: (Float) -> Unit,
    ): String? {
        val conv = conversations.get(conversationId) ?: return null
        if (conv.selfKey != null) throw IllegalStateException(Strings.get(R.string.data_error_anonymous_large_files))
        requireBroadcastTargets(conv)
        val rawName = nameOverride ?: compressor.nameOf(uri)
        // Sagt der gemeldete Typ nichts („application/octet-stream“), verrät eine Ton-Endung ihn (Musik aus Dateimanagern).
        val claimed = (mimeOverride ?: compressor.mimeOf(uri)).let { m -> if (AudioFiles.isVague(m)) AudioFiles.extensionMime(rawName) ?: m else m }
        // Typ nach dem Inhalt, wenn er dem gemeldeten widerspricht – sonst hielte der Empfänger ein Foto für ein Video.
        val mime = withContext(Dispatchers.IO) { compressor.contentMimeOf(uri, claimed) }
        val name = FileTransfers.sanitizeName(friendlyName(rawName, mime))
        val size = compressor.sizeOf(uri)
        // Musik: Dauer und Cover gehen mit – der Empfänger sieht beides schon vor dem Laden. Ältere Versionen
        // übergehen das bei Tondateien (Vorschaubilder zeigen sie nur bei Fotos und Videos).
        val audio = if (AudioFiles.isAudio(mime, name)) withContext(Dispatchers.IO) { compressor.probeAudio(uri) } else null
        val thumb = withContext(Dispatchers.IO) {
            if (audio != null) audio.coverJpeg(80)?.let { it to (0 to 0) } else compressor.thumbnail(uri, mime)
        }
        val video = if (mime.startsWith("video/")) withContext(Dispatchers.IO) { compressor.probe(uri) } else null
        // Foto als Datei („Original“): die echten Maße, nicht die des Vorschaubilds – sonst nannte WhatsApp über die Bridge
        // 480×315 statt 640×420 ([OfferSize]).
        val image = if (audio == null && mime.startsWith("image/")) withContext(Dispatchers.IO) { compressor.imageSize(uri) } else null
        val (width, height) = eu.threedns.meshup.files.OfferSize.of(video?.let { it.width to it.height }, image, thumb?.second)
        val input = withContext(Dispatchers.IO) { compressor.open(uri) } ?: return null
        val offer = transfers().prepareOutgoing(input, name, mime, size, id, onProgress).copy(
            // „Einmal ansehen“: kein Vorschaubild – weder beim Empfänger noch hier.
            thumbnail = thumb?.first?.takeIf { !viewOnce },
            width = width,
            height = height,
            durationMs = video?.durationMs?.toInt() ?: audio?.durationMs ?: 0,
            videoNote = videoNote && video != null && !viewOnce,
        )
        try {
            val thumbPath = thumb?.first?.takeIf { !viewOnce }?.let { media.saveThumbnail(id, it) }
            val (text, spans) = captionOf(caption, mentions, viewOnce)
            return sendFileMessage(
                conv,
                id,
                offer,
                text,
                thumbPath,
                replyTo,
                album = album.takeIf { !viewOnce },
                timestamp = timestamp,
                viewOnce = viewOnce,
                mentions = spans,
                thread = thread,
            )
        } catch (e: Exception) {
            // Nicht gesendet (auch abgebrochen): die eben verschlüsselte Datei nicht liegen lassen – hängt sie schon
            // an der Nachricht, bleibt sie.
            withContext(NonCancellable) { deleteUnreferencedFiles(listOf(offer.fileId.toHex())) }
            throw e
        }
    }

    /**
     * Die Fotoauswahl liefert oft nur Nummern („197.mp4"). Dann lieber
     * „Video_20261001_1621.mp4" — wie es Kameras auch tun.
     */
    private fun friendlyName(name: String?, mime: String): String {
        val base = name?.substringBeforeLast('.')
        if (!base.isNullOrBlank() && !base.all { it.isDigit() }) return name
        val prefix = when {
            mime.startsWith("video/") -> "Video"
            mime.startsWith("image/") -> "Foto"
            mime.startsWith("audio/") -> "Audio"
            else -> "Datei"
        }
        val ext = name?.substringAfterLast('.', "")?.takeIf { it.isNotBlank() }
            ?: android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.ROOT).format(java.util.Date())
        return "${prefix}_$stamp" + (ext?.let { ".$it" } ?: "")
    }

    /**
     * Video in der gewählten Stufe umkodieren (Bildrate bleibt) und P2P senden – unter dem Vordergrunddienst
     * ([MediaPreparation]), damit Android die App dabei nicht beendet. Scheitert es oder wird es abgebrochen
     * (✕ im Chat, „Abbrechen“ in der Benachrichtigung), bleibt es als „nicht gesendet“ stehen ([keepUnsent]).
     * [clip]: nur dieser Ausschnitt (Anfang und Ende im Video-Editor bzw. vom Computer gewählt), siehe [sendVideoNow].
     * [videoNote]: als Videonotiz – quadratisch umgewandelt, ohne Bildunterschrift, Album und Ausschnitt ([sendVideoNoteNow]);
     * [quality] gilt dann nicht. [mentions] = Erwähnungen in der Bildunterschrift (nur in Gruppen, [mentionsFor]).
     */
    suspend fun sendVideo(
        conversationId: String,
        uri: Uri,
        quality: MediaQuality,
        caption: String? = null,
        replyTo: String? = null,
        album: AlbumInfo? = null,
        timestamp: Long? = null,
        viewOnce: Boolean = false,
        messageId: String? = null,
        clip: ClipRange? = null,
        videoNote: Boolean = false,
        mentions: List<Mention> = emptyList(),
        /** Im Thread mit dieser Wurzel (data.Threads). */
        thread: String? = null,
        onProgress: (String, Float) -> Unit = { _, _ -> },
    ): String? {
        // Als Video gewählt, die Datei ist aber ein Foto (bewegtes Foto, falscher MIME des Anbieters): als Foto senden –
        // umgewandelt würde der eingebettete Clip, und der Empfänger sähe statt des Fotos ein fremdes kurzes Video.
        val head = withContext(Dispatchers.IO) { compressor.head(uri) }
        if (head != null && eu.threedns.meshup.files.MediaSniffer.sniff(head) == eu.threedns.meshup.files.MediaSniffer.Kind.IMAGE) {
            android.util.Log.i("ChatRepository", "Als Video gewählt, ist aber ein Foto – geht als Foto")
            return if (quality == MediaQuality.ORIGINAL && !viewOnce) {
                sendFile(conversationId, uri, caption, replyTo, album = album, timestamp = timestamp, messageId = messageId, mentions = mentions, thread = thread) {
                    onProgress(Strings.get(R.string.data_progress_preparing), it)
                }
            } else {
                sendImage(conversationId, uri, caption, replyTo, if (quality == MediaQuality.ORIGINAL) MediaQuality.HIGH else quality, album, timestamp, viewOnce, messageId, mentions, thread)
            }
        }
        val id = messageId ?: UUID.randomUUID().toString()
        return try {
            preparation.item(PreparationProgress.Kind.VIDEO, conversationId) { report ->
                if (videoNote) {
                    sendVideoNoteNow(conversationId, uri, replyTo, timestamp, id, onProgress, report, thread)
                } else {
                    sendVideoNow(conversationId, uri, quality, caption, replyTo, album, timestamp, viewOnce, id, clip, mentions, onProgress, report, thread)
                }
            }
        } catch (e: Exception) {
            withContext(NonCancellable) {
                if (videoNote) {
                    keepUnsent(id, conversationId, MessageKind.FILE, null, replyTo, null, timestamp, false, uri, "video/*", e, videoNote = true, thread = thread) { m ->
                        sendVideo(conversationId, uri, quality, null, m.quoteId, null, m.timestamp, false, m.id, videoNote = true, thread = m.threadRootId)
                    }
                } else {
                    val (text, spans) = captionOf(caption, mentions, viewOnce)
                    keepUnsent(id, conversationId, MessageKind.FILE, text, replyTo, album.takeIf { !viewOnce }, timestamp, viewOnce, uri, "video/*", e, mentions = spans, thread = thread) { m ->
                        sendVideo(conversationId, uri, quality, caption, m.quoteId, album, m.timestamp, viewOnce, m.id, clip, mentions = mentions, thread = m.threadRootId)
                    }
                }
            }
            throw e
        }
    }

    /**
     * Videonotiz ([VideoNote]): immer quadratisch umwandeln – auch für Netz-Chats, WhatsApp will es so –, eine zu lange
     * Aufnahme auf den Anfang gekürzt; dann wie jede Datei mit Vorschaubild und Kennzeichen am Angebot
     * ([FileOffer.videoNote]). Scheitert das Umwandeln auch mit Software-Decoder, geht nicht stattdessen die rohe Aufnahme
     * raus (nicht quadratisch) – die Nachricht bleibt als „nicht gesendet“ stehen.
     */
    private suspend fun sendVideoNoteNow(
        conversationId: String,
        uri: Uri,
        replyTo: String?,
        timestamp: Long?,
        id: String,
        onProgress: (String, Float) -> Unit,
        report: (Float) -> Unit,
        thread: String?,
    ): String? {
        val info = withContext(Dispatchers.IO) { compressor.probe(uri) }
            ?: throw java.io.IOException(Strings.get(R.string.data_error_video_note_unreadable))
        val clip = VideoNote.clip(info.durationMs)
        val label = Strings.get(R.string.data_progress_compressing_video)
        val onExport = { p: Float ->
            onProgress(label, p)
            report(p * TRANSCODE_SHARE)
        }
        val note = try {
            compressor.transcodeVideoNote(uri, info, clip, onProgress = onExport)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepository", "Videonotiz: Hardware-Decoder gescheitert, versuche Software-Decoder: ${e.message}")
            compressor.transcodeVideoNote(uri, info, clip, softwareDecoder = true, onProgress = onExport)
        }
        try {
            val name = friendlyName(compressor.nameOf(uri), "video/mp4").substringBeforeLast('.') + ".mp4"
            val preparing = Strings.get(R.string.data_progress_preparing)
            return sendFileNow(conversationId, Uri.fromFile(note), null, replyTo, name, "video/mp4", null, timestamp, false, id, videoNote = true, thread = thread) {
                onProgress(preparing, it)
                report(TRANSCODE_SHARE + it * (1 - TRANSCODE_SHARE))
            }
        } finally {
            note.delete()
        }
    }

    /**
     * [report]: Fortschritt des ganzen Videos für die Benachrichtigung – Umwandeln zählt fast alles, Verschlüsseln den Rest.
     *
     * Mit Ausschnitt [requested] (nicht das ganze Video, [VideoTrim.effective]) wird immer neu geschrieben: in einer Stufe,
     * die umwandelt, beim Umwandeln zugeschnitten; in „Original“ (bzw. wenn das Original schon kleiner wäre) mit
     * [MediaCompressor.trim] – nur das Ende weg wird bloß umgepackt, ab einem Anfang nur das Stück bis zum nächsten
     * Schlüsselbild neu umgewandelt. Scheitert das Zuschneiden, geht nicht stattdessen das ganze Video raus (es könnte
     * zeigen, was der Nutzer weggeschnitten hat) – die Nachricht bleibt als „nicht gesendet“ stehen.
     */
    private suspend fun sendVideoNow(
        conversationId: String,
        uri: Uri,
        quality: MediaQuality,
        caption: String?,
        replyTo: String?,
        album: AlbumInfo?,
        timestamp: Long?,
        viewOnce: Boolean,
        id: String,
        requested: ClipRange?,
        mentions: List<Mention>,
        onProgress: (String, Float) -> Unit,
        report: (Float) -> Unit,
        thread: String?,
    ): String? {
        val info = withContext(Dispatchers.IO) { compressor.probe(uri) }
        val clip = VideoTrim.effective(requested, info?.durationMs ?: 0L)
        val plan = info?.let { VideoPresets.plan(VideoTrim.trimmedInfo(it, clip), quality) }
        val preparing = Strings.get(R.string.data_progress_preparing)
        if (clip != null) return sendTrimmedVideo(conversationId, uri, info, plan, clip, caption, replyTo, album, timestamp, viewOnce, id, mentions, onProgress, report, thread)
        if (info == null || plan == null || !plan.transcode) {
            return sendFileNow(conversationId, uri, caption, replyTo, null, null, album, timestamp, viewOnce, id, mentions = mentions, thread = thread) {
                onProgress(preparing, it)
                report(it)
            }
        }
        val compressing = Strings.get(R.string.data_progress_compressing_video)
        val onCompress = { p: Float ->
            onProgress(compressing, p)
            report(p * TRANSCODE_SHARE)
        }
        val compressed = try {
            compressor.transcode(uri, info, plan, onProgress = onCompress)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepository", "Hardware-Decoder gescheitert, versuche Software-Decoder: ${e.message}")
            try {
                compressor.transcode(uri, info, plan, softwareDecoder = true, onProgress = onCompress)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Das Gerät kann das Format weder per Hardware noch per Software umkodieren: Original senden.
                android.util.Log.w("ChatRepository", "Komprimieren fehlgeschlagen, sende Original", e)
                val original = Strings.get(R.string.data_progress_compress_failed)
                return sendFileNow(conversationId, uri, caption, replyTo, null, null, album, timestamp, viewOnce, id, mentions = mentions, thread = thread) {
                    onProgress(original, it)
                    report(it)
                }
            }
        }
        try {
            val base = friendlyName(compressor.nameOf(uri), "video/mp4").substringBeforeLast('.')
            return sendFileNow(conversationId, Uri.fromFile(compressed), caption, replyTo, "$base.mp4", "video/mp4", album, timestamp, viewOnce, id, mentions = mentions, thread = thread) {
                onProgress(preparing, it)
                report(TRANSCODE_SHARE + it * (1 - TRANSCODE_SHARE))
            }
        } finally {
            compressed.delete()
        }
    }

    /** Zugeschnittenes Video ([sendVideoNow]): umwandeln bzw. in „Original“ schneiden, dann wie jede Datei senden. */
    private suspend fun sendTrimmedVideo(
        conversationId: String,
        uri: Uri,
        info: eu.threedns.meshup.files.VideoInfo?,
        plan: eu.threedns.meshup.files.VideoPlan?,
        clip: ClipRange,
        caption: String?,
        replyTo: String?,
        album: AlbumInfo?,
        timestamp: Long?,
        viewOnce: Boolean,
        id: String,
        mentions: List<Mention>,
        onProgress: (String, Float) -> Unit,
        report: (Float) -> Unit,
        thread: String?,
    ): String? {
        // Eine Stufe, die umwandelt: zugleich zuschneiden; „Original“ bzw. schon kleiner: nur schneiden.
        val compress = plan?.takeIf { it.transcode }
        val label = Strings.get(if (compress != null) R.string.data_progress_compressing_video else R.string.data_progress_trimming_video)
        val onExport = { p: Float ->
            onProgress(label, p)
            report(p * TRANSCODE_SHARE)
        }
        suspend fun export(softwareDecoder: Boolean): java.io.File =
            if (info != null && compress != null) {
                compressor.transcode(uri, info, compress, softwareDecoder = softwareDecoder, clip = clip, onProgress = onExport)
            } else {
                compressor.trim(uri, info, clip, softwareDecoder = softwareDecoder, onProgress = onExport)
            }
        val trimmed = try {
            export(softwareDecoder = false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepository", "Hardware-Decoder gescheitert, versuche Software-Decoder: ${e.message}")
            export(softwareDecoder = true)
        }
        try {
            val base = friendlyName(compressor.nameOf(uri), "video/mp4").substringBeforeLast('.')
            val preparing = Strings.get(R.string.data_progress_preparing)
            return sendFileNow(conversationId, Uri.fromFile(trimmed), caption, replyTo, "$base.mp4", "video/mp4", album, timestamp, viewOnce, id, mentions = mentions, thread = thread) {
                onProgress(preparing, it)
                report(TRANSCODE_SHARE + it * (1 - TRANSCODE_SHARE))
            }
        } finally {
            trimmed.delete()
        }
    }

    private suspend fun sendFileMessage(
        conv: ConversationEntity,
        id: String,
        offer: FileOffer,
        caption: String?,
        thumbPath: String?,
        replyTo: String?,
        forwarded: Boolean = false,
        album: AlbumInfo? = null,
        timestamp: Long? = null,
        viewOnce: Boolean = false,
        /** Erwähnungen in [caption] (geprüft gegen den Text, nur in Gruppen – [mentionsFor]). */
        mentions: List<Mention> = emptyList(),
        /** Sticker als Datei (großes animiertes WebP bzw. Lottie; MessageEntity.sticker als JSON); null = keiner. */
        sticker: String? = null,
        /** Im Thread mit dieser Wurzel (data.Threads). */
        thread: String? = null,
    ): String {
        if (!mayPost(conv)) throw IllegalStateException(Strings.get(R.string.community_admins_only_notice))
        val now = System.currentTimeMillis()
        val recipients = recipientsOf(conv)
        val broadcast = conv.type == ConversationType.BROADCAST
        val link = threadLink(conv, thread, replyTo)
        val reply = link?.replyTo ?: replyWithoutThread(conv, thread, replyTo)
        val targets = try {
            requireBroadcastTargets(conv)
        } catch (e: IllegalStateException) {
            // Liste inzwischen leer: Vorschaubild und Datei nicht liegen lassen.
            media.delete(thumbPath)
            deleteUnreferencedFiles(listOf(offer.fileId.toHex()))
            throw e
        }
        val entity = MessageEntity(
            id = id,
            conversationId = conv.id,
            senderKey = selfOf(conv),
            outgoing = true,
            kind = MessageKind.FILE,
            text = caption?.take(MAX_TEXT),
            mediaPath = thumbPath,
            mediaWidth = offer.width,
            mediaHeight = offer.height,
            mediaDuration = offer.durationMs,
            fileId = offer.fileId.toHex(),
            replyToId = reply,
            // Album: feste Reihenfolge, auch wenn Videos erst nach dem Umkodieren fertig werden.
            timestamp = timestamp ?: now,
            sentAt = now,
            status = if (recipients.isEmpty() && !broadcast) MessageStatus.READ else MessageStatus.PENDING,
            forwarded = forwarded,
            expiresAt = if (conv.disappearingMs > 0) now + conv.disappearingMs else 0,
            albumId = album?.id,
            albumIndex = album?.index ?: 0,
            viewOnce = viewOnce,
            broadcastId = id.takeIf { broadcast },
            // Videonotiz: steht am Angebot (auch beim Weiterleiten, siehe fileOfferFor) und geht so an die Empfänger.
            videoNote = VideoNote.accepts(offer, viewOnce = viewOnce),
            // GIF als Video: ebenso am Angebot (weitergeleitet aus einem Netz-Chat).
            gif = eu.threedns.meshup.files.GifMedia.acceptsVideo(offer, viewOnce = viewOnce),
            mentions = Mentions.encode(mentionsFor(conv, caption?.take(MAX_TEXT), mentions)),
            sticker = sticker.takeIf { !viewOnce },
            threadRootId = link?.root,
            replyFallback = link?.fallback == true,
        )
        val replaced = unsentRow(id)
        db.withWriteTransaction {
            if (replaced != null) messages.delete(listOf(id))
            messages.insertIgnore(entity)
            conversations.setLast(conv.id, id, now)
        }
        replaced?.mediaPath?.takeIf { it != thumbPath }?.let { media.delete(it) }
        val plain = Payload.Message(
            id = id,
            sentAt = now,
            groupId = conv.id.takeIf { conv.type == ConversationType.GROUP },
            text = entity.text,
            replyTo = reply,
            file = offer,
            forwarded = forwarded,
            expiresInMs = conv.disappearingMs,
            album = album,
            // Erwähnungen in der Bildunterschrift wie im Text einer Nachricht (ältere Versionen zeigen den Text).
            mentions = Mentions.decode(entity.mentions),
            sticker = Stickers.decode(entity.sticker),
            thread = entity.threadRootId,
            replyFallback = entity.replyFallback,
        )
        val payload = if (viewOnce) ViewOnce.wrap(plain, ViewOnce.Kind.VIDEO) else plain
        if (broadcast) {
            // Alle Kopien zeigen auf dieselbe Datei – die Blöcke liegen nur einmal hier.
            distribute(entity, targets, payload)
            return id
        }
        deliver(id, payload, conv, recipients)
        return id
    }

    /**
     * Für alle [recipients] versiegeln und verschicken. Passt der Inhalt nicht in einen Umschlag (oder geht
     * sonst etwas schief, etwa weil das Pseudonym fehlt), steht die Nachricht als fehlgeschlagen da – mit
     * „Erneut senden“ –, statt für immer als ausstehend zu hängen. [sync] = false: nur an [recipients], nicht noch einmal
     * an die eigenen anderen Geräte (Nachreichen an neue Gruppenmitglieder).
     */
    private suspend fun deliver(
        messageId: String,
        payload: Payload.Message,
        conv: ConversationEntity,
        recipients: List<String>,
        broadcast: eu.threedns.meshup.mesh.protocol.BroadcastRef? = null,
        sync: Boolean = true,
    ): Boolean {
        // Netz-Chat: als NetSend an die Bridge – sie verteilt das Echo an die anderen eigenen Geräte.
        if (conv.type == ConversationType.NETWORK) {
            if (!sync) return false
            val ok = networks?.sendMessage(conv, messageId, payload) == true
            if (!ok) messages.setStatus(messageId, MessageStatus.FAILED)
            return ok
        }
        // Ankündigungsgruppe: Als Admin sammeln wir Reaktionen und Stimmen zu eigenen Nachrichten und verteilen den Stand
        // (data.Tallies) – die Markierung sagt es den Mitgliedern (ältere überlesen sie).
        @Suppress("NAME_SHADOWING")
        val payload = if (conv.type == ConversationType.GROUP && conv.announce && conv.selfKey == null && !payload.tally && isAdmin(conv.id)) {
            payload.copy(tally = true)
        } else {
            payload
        }
        // Mehrgeräte: Auch ohne Empfänger (Gruppe nur mit mir) bekommen die eigenen anderen Geräte die Nachricht – in einer
        // anonymen Gruppe die mit demselben Pseudonym (Phase 7).
        val chat = syncChatOf(conv).takeIf { sync }
        if (recipients.isEmpty() && chat == null) {
            if (sync) conv.selfKey?.let { pseudonyms?.mirror(it, conv.id, payload) }
            return true
        }
        // Nachreichen ([sync] = false): Die Nachricht selbst ist längst unterwegs – scheitert es, bleibt ihr Stand, wie er ist.
        val sender = senderOf(conv) ?: run {
            if (sync) messages.setStatus(messageId, MessageStatus.FAILED)
            return false
        }
        val sealed = try {
            recipients.forEach { ensureContact(it) }
            outbox.sealToChat(chat, recipients, payload, messageId, sender, withProfile = true, broadcast = broadcast)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ProtocolException) {
                android.util.Log.w("ChatRepository", "Nachricht $messageId nicht versiegelt: ${e.message}")
            } else {
                android.util.Log.e("ChatRepository", "Nachricht $messageId nicht versiegelt", e)
            }
            if (!sync) return false
            envelopes.deleteOwnForMessages(listOf(messageId))
            db.ownRelays().deleteForMessages(listOf(messageId))
            messages.setStatus(messageId, MessageStatus.FAILED)
            return false
        }
        // Quittungen gelten je Umschlag; weitere Umschläge an Geräte desselben Empfängers stehen in receipt_envelopes.
        // Über das Hauptgerät erreichte Empfänger haben (noch) keinen eigenen Umschlag – ihr Stand kommt vom Hauptgerät.
        val rows = sealed.direct.map { (r, s) -> ReceiptEntity(messageId = messageId, recipientKey = r, envelopeId = s.main) } +
            sealed.viaPrimary.map { ReceiptEntity(messageId = messageId, recipientKey = it, envelopeId = null) }
        val deviceRows = sealed.direct.flatMap { (r, s) -> s.devices.map { ReceiptEnvelopeEntity(it, messageId, r) } }
        receipts.insertAll(rows)
        if (deviceRows.isNotEmpty()) receipts.insertDeviceEnvelopes(deviceRows)
        outbox.announce(sealed.all)
        if (sync) conv.selfKey?.let { pseudonyms?.mirror(it, conv.id, payload) }
        return true
    }

    // ---------------------------------------------------------------- Nicht gesendet

    /**
     * Foto, Video oder Datei, deren Vorbereitung scheiterte (Quelle nicht lesbar, Speicher voll …): Damit
     * lässt sich das Senden mit derselben ID neu anstoßen. Nur im Speicher – die Quelle (Fotoauswahl,
     * geteilte Datei) ist nach einem Neustart der App ohnehin meist nicht mehr lesbar.
     */
    private val unsent = java.util.concurrent.ConcurrentHashMap<String, Unsent>()

    private class Unsent(val source: Uri, val again: suspend (MessageEntity) -> String?) {
        /** Eigene Datei (vom Computer, umkodiert) schon aufgeräumt? Dann ist ein neuer Versuch sinnlos. */
        val gone: Boolean get() = source.scheme == "file" && source.path?.let { !File(it).exists() } != false
    }

    /** Platzhalter einer nicht vorbereiteten Nachricht mit dieser ID ([isUnsent]), der der echten Platz macht. */
    private suspend fun unsentRow(id: String): MessageEntity? = messages.get(id)?.takeIf { isUnsent(it) }

    /** Lässt sich die nicht gesendete Nachricht [id] noch einmal vorbereiten (Quelle gemerkt)? Dann deren Datei behalten. */
    fun canResend(id: String): Boolean = unsent[id]?.gone == false

    /** Wie ein Teil eines abgebrochenen Albums gesendet würde ([keepUnsentPart]). */
    enum class PartKind { IMAGE, VIDEO, FILE }

    /**
     * Album abgebrochen (✕ im Chat, „Abbrechen“ in der Benachrichtigung): Teile, die noch nicht dran waren, bleiben
     * als „nicht gesendet“ an ihrem Platz – „Erneut senden“ vervollständigt das Album. Liefert die ID des Platzhalters.
     */
    suspend fun keepUnsentPart(
        conversationId: String,
        uri: Uri,
        kind: PartKind,
        quality: MediaQuality,
        caption: String?,
        replyTo: String?,
        album: AlbumInfo?,
        timestamp: Long?,
        nameOverride: String? = null,
        mimeOverride: String? = null,
        clip: ClipRange? = null,
        mentions: List<Mention> = emptyList(),
        /** Im Thread mit dieser Wurzel (data.Threads). */
        thread: String? = null,
    ): String {
        val id = UUID.randomUUID().toString()
        val (text, spans) = captionOf(caption, mentions, viewOnce = false)
        val messageKind = if (kind == PartKind.IMAGE) MessageKind.IMAGE else MessageKind.FILE
        val mime = mimeOverride ?: if (kind == PartKind.VIDEO) "video/*" else null
        keepUnsent(id, conversationId, messageKind, text, replyTo, album, timestamp, false, uri, mime, eu.threedns.meshup.files.PreparationCancelledException(), mentions = spans, thread = thread) { m ->
            when (kind) {
                PartKind.IMAGE -> sendImage(conversationId, uri, caption, m.quoteId, quality, album, m.timestamp, false, m.id, mentions, m.threadRootId)
                PartKind.VIDEO -> sendVideo(conversationId, uri, quality, caption, m.quoteId, album, m.timestamp, false, m.id, clip, mentions = mentions, thread = m.threadRootId)
                PartKind.FILE -> sendFile(conversationId, uri, caption, m.quoteId, nameOverride, mimeOverride, album, m.timestamp, false, m.id, mentions, m.threadRootId)
            }
        }
        return id
    }

    /**
     * Vorbereiten gescheitert oder abgebrochen: als fehlgeschlagene Nachricht stehen lassen – an ihrem Platz im
     * Album, mit Vorschaubild, soweit es sich noch lesen lässt –, damit man sie wie jede andere erneut senden oder
     * löschen kann. [again] sendet sie neu (gleiche ID und Zeit), die Empfänger haben davon nie etwas gesehen. Bei
     * Fehlern, die ein neuer Versuch nicht behebt (zu groß, als Pseudonym nicht erlaubt), gibt es keinen Platzhalter.
     */
    private suspend fun keepUnsent(
        id: String,
        conversationId: String,
        kind: Int,
        caption: String?,
        replyTo: String?,
        album: AlbumInfo?,
        timestamp: Long?,
        viewOnce: Boolean,
        uri: Uri,
        mime: String?,
        error: Exception,
        videoNote: Boolean = false,
        /** Erwähnungen in [caption] – auch der Platzhalter zeigt sie (nur in Gruppen, [mentionsFor]). */
        mentions: List<Mention> = emptyList(),
        /** Im Thread mit dieser Wurzel – auch der Platzhalter steht dort (data.Threads). */
        thread: String? = null,
        again: suspend (MessageEntity) -> String?,
    ) {
        // Abbrechen ist auch eine IllegalStateException (CancellationException) – das behebt ein neuer Versuch sehr wohl.
        val cancelled = error is kotlinx.coroutines.CancellationException || error is eu.threedns.meshup.files.PreparationCancelledException
        if (!cancelled && (error is IllegalStateException || error is eu.threedns.meshup.files.FileTooLargeException)) return
        val conv = conversations.get(conversationId) ?: return
        val existing = messages.get(id)
        // Erst nach dem Versiegeln abgebrochen: Die Nachricht ist schon unterwegs.
        if (existing != null && !isUnsent(existing)) return
        if (cancelled) {
            android.util.Log.i("ChatRepository", "Vorbereiten von $id abgebrochen – bleibt als „nicht gesendet“ stehen")
        } else {
            android.util.Log.w("ChatRepository", "Vorbereiten von $id gescheitert – bleibt als „nicht gesendet“ stehen", error)
        }
        unsent[id] = Unsent(uri, again)
        if (existing != null) {
            // Auch der neue Versuch scheiterte: Der Platzhalter bleibt, wieder mit Ausrufezeichen statt Uhr.
            messages.setStatus(id, MessageStatus.FAILED)
            return
        }
        // „Einmal ansehen“ ohne Vorschaubild – auch hier nicht.
        val thumb = if (viewOnce) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching { compressor.thumbnail(uri, mime?.takeIf { !it.endsWith("*") } ?: compressor.mimeOf(uri)) }.getOrNull()
            }
        }
        val now = System.currentTimeMillis()
        val link = threadLink(conv, thread, replyTo)
        val entity = MessageEntity(
            id = id,
            conversationId = conv.id,
            senderKey = selfOf(conv),
            outgoing = true,
            kind = kind,
            text = caption,
            mediaPath = thumb?.let { media.saveThumbnail(id, it.first) },
            mediaWidth = thumb?.second?.first ?: 0,
            mediaHeight = thumb?.second?.second ?: 0,
            replyToId = link?.replyTo ?: replyWithoutThread(conv, thread, replyTo),
            threadRootId = link?.root,
            replyFallback = link?.fallback == true,
            timestamp = timestamp ?: now,
            // Nie versiegelt: daran erkennt [isUnsent] den Platzhalter.
            sentAt = 0,
            status = MessageStatus.FAILED,
            albumId = album?.id,
            albumIndex = album?.index ?: 0,
            viewOnce = viewOnce,
            // Auch nicht gesendet rund im Chat.
            videoNote = videoNote && kind == MessageKind.FILE,
            mentions = Mentions.encode(mentionsFor(conv, caption, mentions)),
        )
        db.withWriteTransaction {
            messages.insertIgnore(entity)
            conversations.setLast(conv.id, id, now)
        }
    }

    /**
     * Geplante Nachricht, die sich nicht senden ließ: als fehlgeschlagene Nachricht in den Chat, damit sie
     * nicht verloren geht – „Erneut senden“ versiegelt sie dann wie jede andere. null, wenn der Chat weg ist.
     */
    suspend fun addFailedText(conversationId: String, text: String, replyTo: String?, thread: String? = null): String? {
        val conv = conversations.get(conversationId) ?: return null
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val link = threadLink(conv, thread, replyTo)
        val entity = MessageEntity(
            id = id,
            conversationId = conv.id,
            senderKey = selfOf(conv),
            outgoing = true,
            kind = MessageKind.TEXT,
            text = text.trim().take(MAX_TEXT),
            replyToId = link?.replyTo ?: replyWithoutThread(conv, thread, replyTo),
            threadRootId = link?.root,
            replyFallback = link?.fallback == true,
            timestamp = now,
            sentAt = now,
            status = MessageStatus.FAILED,
            expiresAt = if (conv.disappearingMs > 0) now + conv.disappearingMs else 0,
        )
        db.withWriteTransaction {
            messages.insertIgnore(entity)
            conversations.setLast(conv.id, id, now)
        }
        return id
    }

    private class Attachment(
        val kind: Int,
        val bytes: ByteArray,
        val width: Int = 0,
        val height: Int = 0,
        val durationMs: Int = 0,
        val waveform: ByteArray? = null,
    )

    /** Zusätze einer ausgehenden Nachricht. */
    private class Extras(
        val forwarded: Boolean = false,
        val link: LinkPreviewInfo? = null,
        val location: LocationInfo? = null,
        val poll: PollInfo? = null,
        val storyId: String? = null,
        val album: AlbumInfo? = null,
        /** Feste Zeit (Album-Reihenfolge); null = jetzt. */
        val timestamp: Long? = null,
        /** „Einmal ansehen“ (Foto oder Sprachnachricht). */
        val viewOnce: Boolean = false,
        /** Entwurf im Chat nicht löschen – die Nachricht kam nicht aus dem Eingabefeld (geplant). */
        val keepDraft: Boolean = false,
        /** Textnachricht ohne fertige Vorschau: im Netz-Chat vor dem Senden laden (Networks.sendText). */
        val latePreview: Boolean = false,
        /** Sprachnachricht ist die Aufnahme eines Funkspruchs. */
        val radio: Boolean = false,
        /** Vorab vergebene Nachrichten-ID (Funkspruch); null = neue. */
        val id: String? = null,
        /** Bitte um den Live-Standort: läuft bis dahin (eigene Uhr). */
        val requestUntil: Long = 0,
        /** Live-Standort als Antwort auf diese Anfrage (ID beim Anfragenden). */
        val answersRequest: String? = null,
        /** Erwähnungen im Text bzw. in der Bildunterschrift (nur in Gruppen, siehe [mentionsFor]). */
        val mentions: List<Mention> = emptyList(),
        /** Foto ist ein Sticker (MessageEntity.sticker als JSON, siehe [sendSticker]). */
        val sticker: String? = null,
        /** Im Thread mit dieser Wurzel (data.Threads); das Antwortziel ist dann eine echte Antwort darin. */
        val thread: String? = null,
        /** Sticker-Paket als P2P-Datei (zu groß für den Umschlag, siehe [sendStickerPack]); die Nachricht trägt die Vorschau. */
        val stickerPackFile: FileOffer? = null,
    )

    /**
     * Erwähnungen, die mit [text] in [conv] gehen: nur in Gruppen (auch Netz-Gruppen) – wie bei WhatsApp nicht in
     * Einzelchats und nicht an Broadcast-Listen; geprüft gegen den Text.
     */
    private fun mentionsFor(conv: ConversationEntity, text: String?, mentions: List<Mention>): List<Mention> =
        if (conv.type == ConversationType.GROUP || conv.type == ConversationType.NETWORK && conv.peerKey == null) Mentions.clean(mentions, text) else emptyList()

    /**
     * Bin ich in [mentions] gemeint – unter der Identität, mit der ich in [conv] auftrete (Konto bzw. Pseudonym), oder als
     * „@alle“ ([Mentions.isMe])? Gilt auf jedem eigenen Gerät gleich: Die IDs nennen das Konto, nicht ein Gerät.
     */
    fun mentionsMe(conv: ConversationEntity, mentions: List<Mention>): Boolean =
        Mentions.mentionsMe(mentions, selfOf(conv), myKey, identities.local::isOwnKey)

    /**
     * Darf man in [conv] schreiben? In einer MeshUp-Gruppe mit „nur Admins senden“ (Ankündigungsgruppe einer Community bzw.
     * eingeschaltet) nur als Admin; sonst überall.
     */
    suspend fun mayPost(conv: ConversationEntity): Boolean =
        conv.type != ConversationType.GROUP || !conv.announce || isAdmin(conv.id) || isModerator(conv.id)

    /** Wie [mayPost] für den Chat [conversationId] (Computer, Oberfläche); unbekannt = ja. */
    suspend fun canPost(conversationId: String): Boolean = conversations.get(conversationId)?.let { mayPost(it) } ?: true

    private suspend fun sendMessage(
        conversationId: String,
        kind: Int,
        text: String?,
        attachment: Attachment?,
        replyTo: String?,
        extras: Extras = Extras(),
    ): String? {
        val conv = conversations.get(conversationId) ?: return null
        if (conv.type == ConversationType.GROUP && !conv.active) return null
        // „Nur Admins senden“ (Format 2): Mitglieder ohne Admin-Rechte schreiben hier nicht – die anderen verwürfen es ohnehin.
        if (!mayPost(conv)) return null
        if (conv.type == ConversationType.DIRECT && contacts.get(conv.peerKey!!)?.blocked == true) return null
        // Thread (data.Threads): Wurzel, Antwortziel und ob es nur der Rückfall für Geräte ohne Threads ist – nie an Status-Antworten.
        val thread = extras.thread.takeIf { extras.storyId == null }
        val inThread = threadLink(conv, thread, replyTo)
        val reply = inThread?.replyTo ?: replyWithoutThread(conv, thread, replyTo)
        // Netz-Chat: über die Bridge. Text direkt; Fotos, Sprachnachrichten, Standort, Umfragen und Karten wie hier
        // vorbereitet, dann als NetSend (deliver). Live-Standort, Umfragen mit Laufzeit und Funksprüche nimmt das Netz nicht
        // an; Kontakte und Termine nur, wenn die Bridge sie kann (rich.v1). „Einmal ansehen“ (Foto, Sprachnachricht) geht wie
        // an MeshUp-Kontakte – ob Bridge und Netz es können (viewoncesend.v1), prüft Networks.sendMessage und lässt die
        // Nachricht sonst mit Hinweis fehlschlagen.
        if (conv.type == ConversationType.NETWORK) {
            if (kind == MessageKind.TEXT && attachment == null) {
                return networks?.sendText(
                    conv, text.orEmpty(), reply, extras.id, keepDraft = extras.keepDraft, link = extras.link, latePreview = extras.latePreview,
                    mentions = extras.mentions, thread = inThread,
                )
            }
            val supported = (kind == MessageKind.IMAGE || kind == MessageKind.VOICE) && attachment != null ||
                kind == MessageKind.LOCATION && (extras.location?.liveUntil ?: 0L) == 0L ||
                kind == MessageKind.POLL && extras.poll != null && extras.poll.endsAt == null ||
                (kind == MessageKind.CONTACT || kind == MessageKind.EVENT) && attachment != null && networks?.canSendCards(conv) == true
            if (!supported || extras.radio) return null
        }
        // Broadcast-Liste: nur, wenn jemand sie bekommt – Umfragen und Live-Standorte gibt es dort nicht.
        val broadcast = conv.type == ConversationType.BROADCAST
        val targets = if (broadcast) broadcastTargets(conv) else emptyList()
        if (broadcast && (targets.isEmpty() || kind == MessageKind.POLL || (extras.location?.liveUntil ?: 0L) > 0)) return null
        // Dateien gehen als Pseudonym nicht (die Blöcke liefen über Verbindungen mit der Hauptidentität).
        if (extras.stickerPackFile != null && conv.selfKey != null) throw IllegalStateException(Strings.get(R.string.data_error_anonymous_large_files))
        val id = extras.id ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val mediaPath = attachment?.let {
            when (it.kind) {
                MessageKind.VOICE -> media.saveVoice(id, it.bytes)
                MessageKind.CONTACT, MessageKind.EVENT -> media.saveCard(id, it.bytes.toString(Charsets.UTF_8), contact = it.kind == MessageKind.CONTACT)
                MessageKind.STICKER_PACK -> media.saveStickerPack(id, it.bytes)
                else -> media.saveMessageImage(id, it.bytes)
            }
        }
        val link = extras.link
        val location = extras.location
        val recipients = recipientsOf(conv)
        val entity = MessageEntity(
            id = id,
            conversationId = conv.id,
            senderKey = selfOf(conv),
            outgoing = true,
            kind = kind,
            text = text,
            mediaPath = mediaPath,
            mediaWidth = attachment?.width ?: 0,
            mediaHeight = attachment?.height ?: 0,
            mediaDuration = attachment?.durationMs ?: 0,
            waveform = attachment?.waveform,
            played = true,
            fileId = extras.stickerPackFile?.takeIf { kind == MessageKind.STICKER_PACK }?.fileId?.toHex(),
            replyToId = reply,
            timestamp = extras.timestamp ?: now,
            sentAt = now,
            status = if (recipients.isEmpty() && !broadcast) MessageStatus.READ else MessageStatus.PENDING,
            forwarded = extras.forwarded,
            linkUrl = link?.url,
            linkTitle = link?.title,
            linkDescription = link?.description,
            linkImagePath = link?.image?.let { media.saveLinkImage(id, it) },
            latitude = location?.lat,
            longitude = location?.lon,
            accuracy = location?.accuracy ?: 0f,
            liveUntil = location?.liveUntil ?: 0,
            locationUpdatedAt = if (location != null) now else 0,
            expiresAt = if (conv.disappearingMs > 0) now + conv.disappearingMs else 0,
            storyId = extras.storyId,
            albumId = extras.album?.id,
            albumIndex = extras.album?.index ?: 0,
            viewOnce = extras.viewOnce && (kind == MessageKind.IMAGE || kind == MessageKind.VOICE),
            radio = extras.radio && kind == MessageKind.VOICE,
            broadcastId = id.takeIf { broadcast },
            requestUntil = extras.requestUntil.takeIf { kind == MessageKind.LOCATION_REQUEST } ?: 0,
            mentions = Mentions.encode(mentionsFor(conv, text, extras.mentions)),
            sticker = extras.sticker.takeIf { kind == MessageKind.IMAGE && !extras.viewOnce },
            threadRootId = inThread?.root,
            replyFallback = inThread?.fallback == true,
        )
        // Neuer Versuch nach gescheitertem Vorbereiten: Der Platzhalter macht der echten Nachricht Platz.
        val replaced = extras.id?.let { unsentRow(it) }
        db.withWriteTransaction {
            if (replaced != null) messages.delete(listOf(id))
            messages.insertIgnore(entity)
            extras.poll?.let { polls.insert(PollEntity(id, Polls.encodeOptions(it.options), it.multiple, endsAt = it.endsAt ?: 0)) }
            conversations.setLast(conv.id, id, now)
            // Standort und Karten kommen nicht aus dem Eingabefeld – dessen Entwurf bleibt.
            if (kind != MessageKind.LOCATION && kind != MessageKind.CONTACT && kind != MessageKind.EVENT && kind != MessageKind.STICKER_PACK && !extras.keepDraft && replaced == null) {
                conversations.setDraft(conv.id, null)
            }
        }
        replaced?.mediaPath?.takeIf { it != mediaPath }?.let { media.delete(it) }
        val payload = payloadFor(entity, conv, attachment?.bytes, extras.poll, file = extras.stickerPackFile.takeIf { kind == MessageKind.STICKER_PACK }).let { p ->
            // Live-Standort als Antwort auf eine Anfrage: mit Verweis darauf (ältere Versionen überlesen ihn).
            extras.answersRequest?.let { r -> p.copy(location = p.location?.copy(requestId = r)) } ?: p
        }.let { p ->
            // Album mit der Zahl der Teile und Videos (nicht in der Datenbank): Netze kündigen ein Album damit an.
            if (p.album != null && extras.album != null && p.album.id == extras.album.id) p.copy(album = extras.album) else p
        }
        if (broadcast) {
            distribute(entity, targets, payload)
            return id
        }
        deliver(id, payload, conv, recipients)
        return id
    }

    private fun payloadFor(m: MessageEntity, conv: ConversationEntity, bytes: ByteArray?, poll: PollInfo? = null, file: FileOffer? = null): Payload.Message {
        val plain = plainPayloadFor(m, conv, bytes, poll, file)
        // „Einmal ansehen“: das Medium in ein eigenes Feld, für ältere Versionen nur ein Hinweis.
        return ViewOnce.kindOf(m)?.let { ViewOnce.wrap(plain, it) } ?: plain
    }

    private fun plainPayloadFor(m: MessageEntity, conv: ConversationEntity, bytes: ByteArray?, poll: PollInfo?, file: FileOffer?): Payload.Message {
        val voice = m.kind == MessageKind.VOICE
        // Karte: vCard bzw. iCalendar ins eigene Feld, im Text die lesbare Fassung für ältere Versionen.
        val card = if (m.kind == MessageKind.CONTACT || m.kind == MessageKind.EVENT) bytes?.toString(Charsets.UTF_8) else null
        // Sticker-Paket: Paketdatei ins eigene Feld (das ganze Paket bzw. die Vorschau mit dem Datei-Angebot), im Text der Hinweis
        // für ältere Versionen.
        val pack = if (m.kind == MessageKind.STICKER_PACK && bytes != null) StickerPackShare(bytes, file) else null
        val packText = pack?.let { StickerPacks.decode(bytes)?.let { f -> StickerPacks.fallbackText(f.name, f.count) } }
        return Payload.Message(
            id = m.id,
            sentAt = m.sentAt,
            groupId = conv.id.takeIf { conv.type == ConversationType.GROUP },
            text = if (card != null) cardFallback(m.kind, card, m.text) else packText ?: m.text,
            image = bytes.takeIf { m.kind == MessageKind.IMAGE },
            imageWidth = m.mediaWidth,
            imageHeight = m.mediaHeight,
            replyTo = m.replyToId,
            // Lange Sprachnachrichten gehen als Datei – mit Dauer und Wellenform, ohne Tondaten im Umschlag.
            file = file.takeIf { m.kind == MessageKind.FILE || voice },
            audio = bytes.takeIf { voice },
            audioDurationMs = if (voice) m.mediaDuration else 0,
            waveform = m.waveform.takeIf { voice },
            forwarded = m.forwarded,
            link = m.linkUrl?.let { LinkPreviewInfo(it, m.linkTitle, m.linkDescription, media.read(m.linkImagePath)) },
            location = if (m.kind == MessageKind.LOCATION && m.latitude != null && m.longitude != null) {
                LocationInfo(m.latitude, m.longitude, m.accuracy, m.liveUntil)
            } else {
                null
            },
            expiresInMs = if (m.expiresAt > 0) (m.expiresAt - m.timestamp).coerceAtLeast(1) else 0,
            poll = poll.takeIf { m.kind == MessageKind.POLL },
            // Der Verfasser kennt seinen Status unter der ursprünglichen ID.
            storyId = m.storyId?.substringBefore('~')?.takeIf { m.kind != MessageKind.STORY },
            album = m.albumId?.let { AlbumInfo(it, m.albumIndex) },
            radio = m.radio && voice,
            locationRequest = if (m.kind == MessageKind.LOCATION_REQUEST) LocationRequestInfo(m.requestUntil) else null,
            vcard = card.takeIf { m.kind == MessageKind.CONTACT },
            ics = card.takeIf { m.kind == MessageKind.EVENT },
            // Erwähnungen nur, wo der Text der Nachricht ihr Text ist (nicht der Rückfall einer Karte).
            mentions = if (card == null && pack == null) Mentions.decode(m.mentions) else emptyList(),
            // Geteilter Status: nur die ID – die Vorschau baut jeder Empfänger aus seinem eigenen Status (SharedStories).
            sharedStory = m.storyId?.let(SharedStories::sharedId)?.takeIf { m.kind == MessageKind.STORY },
            // Sticker: Angaben neben dem Medium (Foto bzw. Datei); ältere Versionen zeigen ein Foto bzw. eine Datei.
            sticker = Stickers.decode(m.sticker)?.takeIf { m.kind == MessageKind.IMAGE || m.kind == MessageKind.FILE },
            // Thread (data.Threads): Ältere Versionen zeigen die Nachricht über replyTo als gewöhnliche Antwort.
            thread = m.threadRootId,
            replyFallback = Threads.fallback(m.replyFallback, m.replyToId, m.threadRootId),
            stickerPack = pack,
        )
    }

    // ---------------------------------------------------------------- Live-Standort

    /** Neue Position an alle Empfänger eines laufenden Live-Standorts. false = Freigabe vorbei. */
    suspend fun updateLiveLocation(messageId: String, lat: Double, lon: Double, accuracy: Float): Boolean {
        val m = messages.get(messageId) ?: return false
        val now = System.currentTimeMillis()
        if (!m.outgoing || m.kind != MessageKind.LOCATION || m.deleted || m.liveUntil <= now) return false
        messages.updateLocation(messageId, lat, lon, accuracy, now, m.liveUntil)
        sendLocationUpdate(m, Payload.LocationUpdate(messageId, lat, lon, accuracy, now, m.liveUntil))
        return true
    }

    suspend fun stopLiveLocation(messageId: String) {
        val m = messages.get(messageId) ?: return
        val now = System.currentTimeMillis()
        if (!m.outgoing || m.kind != MessageKind.LOCATION || m.liveUntil <= now) return
        val lat = m.latitude ?: return
        val lon = m.longitude ?: return
        messages.updateLocation(messageId, lat, lon, m.accuracy, now, now)
        sendLocationUpdate(m, Payload.LocationUpdate(messageId, lat, lon, m.accuracy, now, now))
    }

    suspend fun ownLiveLocations(): List<MessageEntity> = messages.ownLive(System.currentTimeMillis())

    fun observeOwnLiveLocations(): Flow<List<MessageEntity>> = messages.observeOwnLive()

    /**
     * Für die Karte: alle Live-Standorte, die nach [since] noch liefen – eigene und die, die
     * andere mit mir geteilt haben, aus allen Chats und Gruppen. Mehr nicht: nur, was wirklich
     * an mich ging (ohne blockierte Absender und verlassene Gruppen).
     */
    fun observeLiveMap(since: Long = System.currentTimeMillis()): Flow<List<eu.threedns.meshup.data.db.MapLocationRow>> =
        messages.observeLiveMap(since)

    /** Eine Standort-Nachricht mit Namen und Profilbild des Absenders (null, wenn gelöscht). */
    fun observeMapLocation(messageId: String): Flow<eu.threedns.meshup.data.db.MapLocationRow?> = messages.observeMapLocation(messageId)

    fun observeMessage(id: String): Flow<MessageEntity?> = messages.observe(id)

    /**
     * Nur die neueste Position zählt: noch nicht zugestellte ältere Updates werden ersetzt,
     * und die Umschläge leben nur kurz, damit sie das Mesh nicht verstopfen.
     */
    private suspend fun sendLocationUpdate(m: MessageEntity, update: Payload.LocationUpdate) {
        val conv = conversations.get(m.conversationId) ?: return
        val sender = senderOf(conv) ?: return
        val tag = "${m.id}#loc"
        // Auch das noch nicht zugestellte Update an die eigenen Geräte ersetzen – je Gerät wartet höchstens eines.
        envelopes.deleteOwnForMessages(listOf(tag, Outbox.OWN_TAG_PREFIX + tag))
        // Mehrgeräte Phase 4: Den Ort misst nur das Gerät, das den Live-Standort begonnen hat; die anderen eigenen Geräte
        // zeigen ihn mit (Abgleich), und „Beenden“ dort geht hierher zurück.
        outbox.announce(sealToChat(conv, update, sender, tag, LIVE_UPDATE_TTL_MS))
    }

    // ---------------------------------------------------------------- Weiterleiten & Speichern

    data class ForwardResult(val sent: Int, val skipped: Int, val reason: String?)

    /**
     * Nachrichten weiterleiten — als neue Nachrichten mit dem Hinweis „Weitergeleitet".
     * Große Dateien gehen als dasselbe Manifest weiter: Der Empfänger holt die Blöcke P2P
     * (auch von uns), nichts wird neu verschlüsselt. Ein Album bleibt ein Album ([ForwardAlbums]).
     */
    suspend fun forward(messageIds: List<String>, conversationIds: List<String>): ForwardResult {
        // Dieselbe Regel wie in der Oberfläche ([isForwardable]) – auch für Aufrufer, die IDs ungeprüft durchreichen (Computer):
        // „Einmal ansehen“ geht nie als gewöhnliches Foto weiter.
        val source = messages.getMany(messageIds)
            .filter { isForwardable(it) }
            .sortedBy { it.timestamp }
        val videos = source.filter { it.kind == MessageKind.FILE }
            .mapNotNullTo(HashSet()) { m -> m.id.takeIf { m.fileId?.let { id -> db.files().get(id) }?.mime?.startsWith("video/") == true } }
        var sent = 0
        var skipped = 0
        var reason: String? = null
        for (convId in conversationIds.distinct()) {
            val conv = conversations.get(convId) ?: continue
            // Je Ziel ein neues Album, die Teile in fester Reihenfolge (Zeit des ersten Teils + Position) wie beim Senden.
            val albums = ForwardAlbums.plan(source, { it.id in videos }) { UUID.randomUUID().toString() }
            val starts = HashMap<String, Long>()
            for ((i, m) in source.withIndex()) {
                val album = albums[i]
                val timestamp = album?.let { a -> starts.getOrPut(a.id) { System.currentTimeMillis() } + a.index }
                val id = try {
                    forwardOne(m, conv, album, timestamp)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reason = e.message
                    null
                }
                if (id != null) sent++ else skipped++
            }
        }
        return ForwardResult(sent, skipped, reason)
    }

    /** Eine Nachricht weiterleiten; [album] und [timestamp] für einen Teil eines weitergeleiteten Albums (siehe [forward]). */
    private suspend fun forwardOne(m: MessageEntity, conv: ConversationEntity, album: AlbumInfo? = null, timestamp: Long? = null): String? {
        val forwarded = Extras(
            forwarded = true,
            link = m.linkUrl?.let { LinkPreviewInfo(it, m.linkTitle, m.linkDescription, media.read(m.linkImagePath)) },
            album = album,
            timestamp = timestamp,
        )
        return when (m.kind) {
            MessageKind.TEXT -> sendMessage(conv.id, MessageKind.TEXT, m.text, null, null, forwarded)
            MessageKind.IMAGE -> {
                val bytes = media.read(m.mediaPath) ?: throw IllegalStateException(Strings.get(R.string.data_error_image_gone))
                // Als Pseudonym keine Kameradaten weitergeben.
                val clean = if (conv.selfKey != null) JpegMetadata.strip(bytes) else bytes
                // Sticker bleibt Sticker (ohne Text – wie beim Empfang).
                val extras = if (m.sticker != null) Extras(forwarded = true, sticker = m.sticker) else forwarded
                sendMessage(conv.id, MessageKind.IMAGE, m.text.takeIf { m.sticker == null }, Attachment(MessageKind.IMAGE, clean, m.mediaWidth, m.mediaHeight), null, extras)
            }
            MessageKind.VOICE -> {
                val bytes = media.read(m.mediaPath) ?: throw IllegalStateException(Strings.get(R.string.data_error_voice_gone))
                // Lange Sprachnachricht: dasselbe Manifest weiter, nichts wird neu verschlüsselt.
                val offer = m.fileId?.let { fileOfferFor(m)?.copy(thumbnail = null) }
                sendVoiceBytes(conv, null, bytes, m.mediaDuration, m.waveform, null, viewOnce = false, radio = false, forwarded = true, offer = offer)
            }
            MessageKind.LOCATION -> {
                val lat = m.latitude ?: return null
                val lon = m.longitude ?: return null
                // Ein Live-Standort geht als fester Standort (letzte Position) weiter.
                sendMessage(conv.id, MessageKind.LOCATION, null, null, null, Extras(forwarded = true, location = LocationInfo(lat, lon, m.accuracy)))
            }
            // Lottie-Sticker nimmt kein Netz an (die Bridge lehnt ab): dorthin das Standbild als Sticker.
            MessageKind.FILE -> if (conv.type == ConversationType.NETWORK && Stickers.decode(m.sticker)?.lottie == true) {
                val still = media.read(m.mediaPath) ?: throw IllegalStateException(Strings.get(R.string.sticker_error_unavailable))
                val info = Stickers.decode(m.sticker)!!
                sendSticker(conv.id, still, info.copy(id = null, lottie = false, animated = false), m.mediaWidth, m.mediaHeight)
            } else {
                forwardFile(m, conv, album = album, timestamp = timestamp)
            }
            MessageKind.CONTACT, MessageKind.EVENT -> {
                val bytes = media.read(m.mediaPath) ?: throw IllegalStateException(Strings.get(R.string.card_unavailable))
                sendCardTo(conv, m.kind, bytes, m.text, forwarded)
            }
            // Sticker-Paket: dieselbe Paketdatei bzw. dasselbe Manifest weiter – nie in Netz-Chats (sendMessage lehnt dort ab).
            MessageKind.STICKER_PACK -> if (conv.type == ConversationType.NETWORK) null else {
                val bytes = media.read(m.mediaPath) ?: throw IllegalStateException(Strings.get(R.string.sticker_pack_unavailable))
                val offer = m.fileId?.let { fileOfferFor(m)?.copy(thumbnail = null) ?: throw IllegalStateException(Strings.get(R.string.data_error_file_incomplete)) }
                sendMessage(conv.id, MessageKind.STICKER_PACK, m.text, Attachment(MessageKind.STICKER_PACK, bytes), null, Extras(forwarded = true, keepDraft = true, stickerPackFile = offer))
            }
            else -> null
        }
    }

    /**
     * Eine eben gesendete Datei (Video, Original-Foto, Dokument) ohne „Weitergeleitet“ an einen
     * weiteren Chat – beim Teilen an mehrere Chats. Wie beim Weiterleiten geht dasselbe
     * P2P-Manifest mit; nichts wird neu komprimiert oder verschlüsselt.
     */
    suspend fun sendFileCopy(messageId: String, conversationId: String, album: AlbumInfo? = null, timestamp: Long? = null): String? {
        // Ging das Original in einen Netz-Chat, trägt es nach der Bestätigung der Bridge deren Ereignis-ID – die eigene
        // Kennung bleibt in netTxn.
        val m = (messages.get(messageId) ?: db.net().byTxn(messageId))?.takeIf { !it.deleted } ?: return null
        val conv = conversations.get(conversationId) ?: return null
        // Wurde die Datei zur Karte (.vcf/.ics, siehe sendFile), bekommt auch der nächste Chat die Karte.
        if (m.kind == MessageKind.CONTACT || m.kind == MessageKind.EVENT) {
            val bytes = media.read(m.mediaPath) ?: return null
            return sendCardTo(conv, m.kind, bytes, m.text, Extras(timestamp = timestamp))
        }
        if (m.kind != MessageKind.FILE) return null
        return forwardFile(m, conv, forwarded = false, album = album, timestamp = timestamp)
    }

    private suspend fun forwardFile(
        m: MessageEntity,
        conv: ConversationEntity,
        forwarded: Boolean = true,
        album: AlbumInfo? = null,
        timestamp: Long? = null,
    ): String? {
        if (conv.selfKey != null) throw IllegalStateException(Strings.get(R.string.data_error_anonymous_large_files))
        if (conv.type == ConversationType.GROUP && !conv.active) return null
        if (conv.type == ConversationType.DIRECT && contacts.get(conv.peerKey!!)?.blocked == true) return null
        requireBroadcastTargets(conv)
        val f = db.files().get(m.fileId ?: return null) ?: throw IllegalStateException(Strings.get(R.string.data_error_file_gone))
        if (!f.complete) throw IllegalStateException(Strings.get(R.string.data_error_file_incomplete))
        val id = UUID.randomUUID().toString()
        val offer = fileOfferFor(m) ?: throw IllegalStateException(Strings.get(R.string.data_error_file_gone))
        val thumbPath = offer.thumbnail?.let { media.saveThumbnail(id, it) }
        return sendFileMessage(
            conv, id, offer, m.text.takeIf { m.sticker == null }, thumbPath, replyTo = null, forwarded = forwarded, album = album, timestamp = timestamp,
            sticker = m.sticker,
        )
    }

    /** Medium einer Nachricht in der Galerie, unter „Recordings" (Sprachnachrichten), „Music" (Tondateien) oder in „Download" ablegen. Liefert den Ordner. */
    suspend fun saveMedia(messageId: String): String? = withContext(Dispatchers.IO) {
        val m = messages.get(messageId)?.takeIf { !isViewOnce(it) && !isUnsent(it) } ?: return@withContext null
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(java.util.Date(m.timestamp))
        when (m.kind) {
            MessageKind.IMAGE -> m.mediaPath?.let { path ->
                // Name und Typ nach dem Inhalt: meist JPEG, aber etwa GIFs aus WhatsApp kommen als animiertes WebP bzw. GIF –
                // als „.jpg“ gespeichert zeigte die Galerie sie falsch bzw. nur als Standbild.
                val mime = File(path).inputStream().use { eu.threedns.meshup.files.MediaSniffer.imageMime(eu.threedns.meshup.files.MediaSniffer.head(it)) } ?: "image/jpeg"
                val ext = when (mime) {
                    "image/gif" -> "gif"
                    "image/webp" -> "webp"
                    "image/png" -> "png"
                    else -> "jpg"
                }
                export.save("MeshUp_$stamp.$ext", if (ext == "jpg") "image/jpeg" else mime, m.sentAt) { out -> File(path).inputStream().use { it.copyTo(out) } }
            }
            MessageKind.VOICE -> m.mediaPath?.let { path ->
                export.save("MeshUp_Sprachnachricht_$stamp.ogg", "audio/ogg") { out -> File(path).inputStream().use { it.copyTo(out) } }
            }
            MessageKind.FILE -> m.fileId?.let { transfers().saveToDevice(it) }
            else -> null
        }
    }

    /** Beliebiges Bild (z. B. Profilbild) speichern. */
    suspend fun saveImageFile(path: String): String? = withContext(Dispatchers.IO) {
        val file = File(path)
        if (!file.exists()) return@withContext null
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        val name = if (file.parentFile?.parentFile?.name == "open") file.name else "MeshUp_$stamp.jpg"
        export.save(name, android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "image/jpeg") { out ->
            file.inputStream().use { it.copyTo(out) }
        }
    }

    // ---------------------------------------------------------------- Reaktionen

    /** Eigene Reaktion setzen; dasselbe Emoji erneut oder null nimmt sie zurück. */
    suspend fun react(messageId: String, emoji: String?) {
        val m = messages.get(messageId) ?: return
        if (m.deleted || m.kind == MessageKind.SYSTEM || m.kind == MessageKind.CALL) return
        val conv = conversations.get(m.conversationId) ?: return
        if (conv.type == ConversationType.GROUP && !conv.active) return
        // In einer Broadcast-Liste sähe niemand die Reaktion – reagiert wird im Einzelchat.
        if (conv.type == ConversationType.BROADCAST) return
        if (conv.type == ConversationType.NETWORK) {
            networks?.react(conv, m, emoji)
            return
        }
        // Dieselbe Regel wie beim Empfang (IncomingHandler.onReaction): Was die anderen verwerfen, stünde sonst nur hier.
        if (emoji != null && (emoji.length > IncomingHandler.MAX_EMOJI || emoji.any { it.isLetter() })) return
        val me = selfOf(conv)
        val existing = reactions.get(messageId, me)
        // Logische Uhr: nie früher als die letzte bekannte Änderung – auch wenn sie von einem eigenen Gerät mit vorgehender Uhr kam.
        val now = eu.threedns.meshup.devices.LogicalClock.next(System.currentTimeMillis(), existing?.at)
        val value = emoji?.takeIf { it != existing?.emoji } ?: ""
        if (value.isEmpty()) reactions.delete(messageId, me) else reactions.upsert(eu.threedns.meshup.data.db.ReactionEntity(messageId, me, value, now))
        val sender = senderOf(conv) ?: return
        // Eingegangene Nachrichten mit doppelter ID liegen lokal als „id~absender“ — die anderen kennen nur die ID.
        val payload = Payload.Reaction(messageId.substringBefore('~'), value, conv.id.takeIf { conv.type == ConversationType.GROUP }, now)
        outbox.announce(sealToChat(conv, payload, sender, only = tallyRecipients(conv, m)))
    }

    /**
     * Ankündigungsgruppe (data.Tallies): Reaktion bzw. Stimme auf die Nachricht [m] nur an die Admins – wenn ihr Verfasser den Stand
     * verteilt. null = wie bisher an alle.
     */
    private suspend fun tallyRecipients(conv: ConversationEntity, m: MessageEntity): List<String>? {
        if (conv.type != ConversationType.GROUP || !conv.announce) return null
        val members = groups.members(conv.id)
        val me = selfOf(conv)
        val author = m.senderKey ?: return null
        val features = contacts.get(author)?.features ?: 0
        if (!Tallies.routeToAdmins(conv.announce, members.any { it.memberKey == me && it.admin }, conv.selfKey != null, m.outgoing, features)) return null
        val moderators = members.filter { it.moderator && !it.admin }.mapTo(HashSet()) { it.memberKey }
        return Tallies.recipients(members.filter { it.admin }.map { it.memberKey }, moderators, author).takeIf { it.isNotEmpty() }
    }

    /**
     * Verfasser einer Ankündigung (data.Tallies.distributes): Reaktionen bzw. Stimmen zu [messageId] haben sich geändert – den Stand
     * entprellt an alle schicken.
     */
    fun tallyChanged(messageId: String) = tallyDebounce.changed(messageId)

    private val tallyDebounce = Tallies.Debounce(
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO),
    ) { id -> sendTally(id) }

    /** Stand zu eigener Nachricht [messageId] an alle Mitglieder (Sammel-Ablage, ohne Weckruf-Sonderweg – wie jede Gruppennachricht). */
    private suspend fun sendTally(messageId: String) {
        val m = messages.get(messageId) ?: return
        if (!m.outgoing || m.deleted) return
        val conv = conversations.get(m.conversationId) ?: return
        if (conv.type != ConversationType.GROUP || !conv.active || !conv.announce || conv.selfKey != null) return
        val poll = if (m.kind == MessageKind.POLL) polls.get(messageId) else null
        val (votes, voters) = poll?.let { Tallies.voteCounts(polls.votes(messageId), it.optionList().size) } ?: (emptyList<Int>() to 0)
        val tally = Payload.Tally(
            messageId = messageId,
            groupId = conv.id,
            at = System.currentTimeMillis(),
            reactions = Tallies.reactionCounts(reactions.forMessage(messageId)),
            votes = votes,
            voters = voters,
        )
        val sender = senderOf(conv) ?: return
        // An die Mitglieder ohne Admin-Rolle – Admins bekommen die Reaktionen selbst und behalten die Namen.
        val members = groups.members(conv.id).filter { !it.admin }.map { it.memberKey }
        if (members.isEmpty()) return
        outbox.announce(sealToChat(conv, tally, sender, sync = false, only = members))
    }

    // ---------------------------------------------------------------- Markierte Nachrichten

    /** Markierte Nachrichten (Stern) aller Chats oder eines Chats. Nur lokal – die anderen erfahren davon nichts. */
    fun starred(conversationId: String? = null): Flow<List<eu.threedns.meshup.data.db.StarredRow>> = messages.observeStarred(conversationId)

    fun starredCount(conversationId: String): Flow<Int> = messages.observeStarredCount(conversationId)

    /** Stern setzen bzw. entfernen (siehe [canStar]). */
    suspend fun setStarred(ids: Collection<String>, starred: Boolean) {
        val targets = messages.getMany(ids.distinct()).filter { !starred || canStar(it) }.map { it.id }
        if (targets.isNotEmpty()) messages.setStarred(targets, if (starred) System.currentTimeMillis() else 0)
    }

    // ---------------------------------------------------------------- Einmal ansehen

    /**
     * Eingehendes „Einmal ansehen“ öffnen: gilt ab jetzt als geöffnet, und der Absender erfährt es
     * (nur mit Lesebestätigungen, wie bei WhatsApp). false = schon geöffnet, eigenes oder nicht mehr
     * da – dann wird nichts gezeigt. Das Medium löscht [purgeViewOnce] nach dem Schließen.
     */
    suspend fun openViewOnce(messageId: String): Boolean {
        val m = messages.get(messageId) ?: return false
        if (!isViewOnce(m) || m.outgoing || m.deleted || m.viewedAt > 0 || (m.mediaPath == null && m.fileId == null)) return false
        // Lange Sprachnachricht, deren Tondatei noch fehlt: erst laden.
        if (m.kind == MessageKind.VOICE && m.mediaPath == null) return false
        val now = System.currentTimeMillis()
        if (messages.markViewed(m.id, now) == 0) return false
        // Netz-Chat (Bridge-Link 1.21, viewonce.v1): „geöffnet“ über die Bridge ins Netz – die eigenen anderen Geräte erfahren
        // es vom Gateway (Networks.markOpened).
        val conv = conversations.get(m.conversationId)
        if (conv?.type == ConversationType.NETWORK) {
            networks?.markOpened(conv, m)
            return true
        }
        sendOpened(m, now)
        // Mehrgeräte: Auf den anderen eigenen Geräten ist es damit auch geöffnet – dort verschwindet das Medium ebenso.
        ownState?.openedHere(m)
        return true
    }

    /**
     * „Geöffnet“ bzw. „Abgespielt“ an den Absender – nur mit Lesebestätigungen und nicht an Blockierte
     * (wie bei WhatsApp).
     */
    private suspend fun sendOpened(m: MessageEntity, now: Long) {
        if (!settings.settings.value.readReceipts || m.senderKey.isEmpty() || contacts.get(m.senderKey)?.blocked == true) return
        val conv = conversations.get(m.conversationId) ?: return
        val me = senderOf(conv) ?: return
        // Eingegangene Nachrichten mit doppelter ID liegen lokal als „id~absender“ — der Absender kennt nur die ID.
        outbox.announce(outbox.seal(m.senderKey, Payload.Opened(listOf(m.id.substringBefore('~')), now), messageId = Outbox.RECEIPT_TAG, sender = me))
    }

    /** Medium einer „Einmal ansehen“-Nachricht löschen: nach dem Ansehen bzw. wenn es niemand mehr braucht. */
    suspend fun purgeViewOnce(messageId: String) {
        val m = messages.get(messageId)?.takeIf { isViewOnce(it) } ?: return
        messages.clearViewOnceMedia(m.id)
        deleteUnreferencedMedia(listOf(m.mediaPath), listOfNotNull(m.broadcastId))
        // Erst jetzt zeigt keine Nachricht mehr auf die Datei – dann verschwinden auch ihre Blöcke.
        m.fileId?.let { deleteUnreferencedFiles(listOf(it)) }
    }

    /** Beim Start: Was beim Ansehen liegen geblieben ist (App währenddessen beendet), jetzt löschen. */
    suspend fun purgeOpenedViewOnce() {
        messages.openedViewOnceWithMedia().forEach { purgeViewOnce(it.id) }
    }

    /** Regelmäßig: eigene „Einmal ansehen“ nach [ViewOnce.KEEP_OWN_MS] auch beim Absender löschen. */
    suspend fun sweepViewOnce(now: Long = System.currentTimeMillis()) {
        messages.staleOwnViewOnce(now - ViewOnce.KEEP_OWN_MS).forEach { purgeViewOnce(it.id) }
    }

    /** Ausgehend: Haben es alle Empfänger geöffnet, steht „Geöffnet“ dran – und das Medium ist auch hier weg. */
    suspend fun refreshOpened(messageId: String) {
        val m = messages.get(messageId)?.takeIf { isViewOnce(it) && it.outgoing } ?: return
        val rows = receipts.forMessage(m.id)
        val opened = rows.mapNotNull { it.openedAt }
        if (rows.isEmpty() || opened.size < rows.size) return
        messages.markViewed(m.id, opened.max())
        purgeViewOnce(m.id)
        // Kopie einer Rundnachricht: Haben alle ihre Kopie geöffnet, gilt das auch fürs Original.
        Broadcasts.masterIdOf(m)?.let { refreshBroadcastOpened(it) }
    }

    // ---------------------------------------------------------------- Angepinnte Nachrichten

    /** Angepinnte Nachrichten eines Chats, neueste zuerst (abgelaufene blendet die Oberfläche aus). */
    fun pinned(conversationId: String): Flow<List<eu.threedns.meshup.data.db.PinnedRow>> = pins.observe(conversationId)

    /** Darf ich in diesem Chat anpinnen bzw. lösen? (siehe [Pins.mayPin]) */
    suspend fun mayPin(conversationId: String): Boolean {
        val conv = conversations.get(conversationId) ?: return false
        // Broadcast-Listen: Anpinnen sähe niemand. Netz-Chats: Anpinnen im Netz kommt später (bis dahin nicht anbieten).
        if (conv.type == ConversationType.BROADCAST || conv.type == ConversationType.NETWORK) return false
        if (conv.type != ConversationType.GROUP) return conv.peerKey?.let { contacts.get(it)?.blocked } != true
        if (!conv.active) return false
        val me = groups.members(conv.id).firstOrNull { it.memberKey == selfOf(conv) } ?: return false
        return Pins.mayPin(group = true, member = true, admin = me.admin, adminsOnly = conv.pinAdminsOnly)
    }

    /**
     * Nachricht für alle im Chat anpinnen ([durationMs] aus [Pins.DURATIONS]) bzw. lösen (0). Beim
     * vierten Pin fällt der älteste weg – die anderen tun beim Empfang dasselbe. false = nicht erlaubt.
     */
    suspend fun setPinned(messageId: String, durationMs: Long): Boolean {
        val m = messages.get(messageId) ?: return false
        if (durationMs > 0 && (durationMs > Pins.MAX_DURATION_MS || !Pins.canPin(m))) return false
        val conv = conversations.get(m.conversationId) ?: return false
        if (!mayPin(conv.id)) return false
        val now = System.currentTimeMillis()
        val me = selfOf(conv)
        val existing = pins.get(m.id)
        if (durationMs <= 0 && (existing == null || existing.until <= now)) return true
        val at = maxOf(now, (existing?.changedAt ?: 0) + 1)
        db.withWriteTransaction {
            if (durationMs > 0) {
                Pins.displaced(pins.active(conv.id, now), m.id).forEach { pins.upsert(it.copy(until = 0, changedAt = at)) }
                pins.upsert(eu.threedns.meshup.data.db.PinEntity(m.id, conv.id, me, now, now + durationMs, at))
            } else {
                pins.upsert(existing!!.copy(byKey = me, until = 0, changedAt = at))
            }
        }
        if (durationMs > 0) addSystemMessage(conv.id, Pins.pinnedText(null), me, refersTo = m.id)
        val sender = senderOf(conv) ?: return true
        // Eingegangene Nachrichten mit doppelter ID liegen lokal als „id~absender“ — die anderen kennen nur die ID.
        val payload = Payload.Pin(m.id.substringBefore('~'), durationMs.coerceAtLeast(0), conv.id.takeIf { conv.type == ConversationType.GROUP }, at)
        outbox.announce(sealToChat(conv, payload, sender))
        return true
    }

    /** Gruppen: ob nur Admins anpinnen dürfen. Ändern dürfen das nur Admins; alle sehen einen Hinweis. */
    suspend fun setPinAdminsOnly(groupId: String, adminsOnly: Boolean) {
        val conv = conversations.get(groupId) ?: return
        if (conv.type != ConversationType.GROUP || !conv.active || conv.pinAdminsOnly == adminsOnly || !isAdmin(groupId)) return
        val before = groupSyncState(groupId)
        conversations.upsert(conv.copy(pinAdminsOnly = adminsOnly, groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, Pins.policyText(null, adminsOnly))
        broadcastGroup(groupId, before = before, touch = true)
    }

    // ---------------------------------------------------------------- Selbstlöschende Nachrichten & Favoriten

    suspend fun setDisappearing(conversationId: String, ms: Long) {
        val conv = conversations.get(conversationId) ?: return
        if (conv.disappearingMs == ms) return
        if (conv.type == ConversationType.GROUP && (!conv.active || !isAdmin(conversationId))) return
        // Broadcast-Listen: Es gilt die Einstellung jedes Einzelchats.
        if (conv.type == ConversationType.BROADCAST) return
        conversations.setDisappearing(conversationId, ms)
        addSystemMessage(conversationId, timerText(who = null, ms))
        val sender = senderOf(conv) ?: return
        // Mehrgeräte: logische Uhr, damit auf allen eigenen Geräten die letzte Umstellung gilt (ohne weitere Geräte 0).
        val at = if (syncChatOf(conv) != null) ownState?.timerStamp(conversationId) ?: 0 else 0
        val payload = Payload.ChatTimer(conversationId.takeIf { conv.type == ConversationType.GROUP }, ms, at)
        outbox.announce(sealToChat(conv, payload, sender))
    }

    /** Abgelaufene selbstlöschende Nachrichten entfernen (läuft regelmäßig im Hintergrund, auf jedem Gerät selbst). */
    suspend fun deleteExpired(now: Long = System.currentTimeMillis()) {
        messages.expiredIds(now).chunked(MAX_SQL_IDS).forEach { deleteForMe(it, sync = false) }
    }

    suspend fun setFavorite(conversationId: String, favorite: Boolean) {
        conversations.setFavorite(conversationId, favorite)
        ownState?.chatChanged(conversationId, favorite = favorite)
        // Netz-Chat (Bridge-Link 1.6): wenn möglich auch in den Favoriten des Netzes; sonst bleibt er Favorit nur hier.
        conversations.get(conversationId)?.takeIf { it.type == ConversationType.NETWORK }?.let { networks?.setChatFavorite(it, favorite) }
    }

    /**
     * Sprachnachricht abgespielt. Beim ersten Mal erfährt es der Absender: In seiner Nachrichteninfo
     * steht dann „Abgespielt“ (wie bei WhatsApp, nur mit Lesebestätigungen). „Einmal anhören“ meldet
     * das schon beim Öffnen ([openViewOnce]). In einem Netz-Chat geht es über die Bridge ins Netz, soweit
     * das Netz „abgespielt“ kennt (Networks.markPlayed, Bridge-Link 1.20) – bei WhatsApp wird das Mikrofon
     * beim Absender blau.
     */
    suspend fun markPlayed(messageId: String) {
        val m = messages.get(messageId) ?: return
        if (m.played) return
        messages.markPlayed(messageId)
        if (m.kind == MessageKind.VOICE && !m.outgoing && !m.deleted && !isViewOnce(m)) {
            val conv = conversations.get(m.conversationId)
            if (conv?.type == ConversationType.NETWORK) {
                networks?.markPlayed(conv, m)
                return
            }
            sendOpened(m, System.currentTimeMillis())
            // Mehrgeräte: auch auf den anderen eigenen Geräten abgespielt.
            ownState?.openedHere(m)
        }
    }

    /** Älteste ungelesene eingegangene Nachricht in [timeline] (ohne Hinweise) – über ihr steht der Trenner „N ungelesene“. */
    suspend fun oldestUnreadId(conversationId: String, timeline: Timeline = Timeline.All): String? = when (timeline) {
        Timeline.All -> messages.oldestUnreadId(conversationId)
        Timeline.Main -> messages.oldestUnreadInMainId(conversationId)
        is Timeline.Thread -> messages.oldestUnreadInThreadId(conversationId, timeline.root)
    }

    /** Zahl der Ungelesenen in [timeline] (für den Trenner beim Öffnen; [Timeline.All] = der Zähler des Chats ohne Markierung). */
    suspend fun unreadCount(conversationId: String, timeline: Timeline): Int = when (timeline) {
        Timeline.All -> messages.unreadCount(conversationId)
        Timeline.Main -> messages.unreadCountInMain(conversationId)
        is Timeline.Thread -> messages.unreadCountInThread(conversationId, timeline.root)
    }

    /**
     * Eingehende Nachrichten als gelesen markieren und ggf. Lesebestätigungen schicken. [notificationShown] = der Chat
     * zeigte beim Öffnen eine Benachrichtigung (Mehrgeräte: ohne Ungelesenes verschwindet sie trotzdem überall).
     * [clearNetMarker]: War ein Netz-Chat nur als ungelesen markiert, die Markierung auch im Netz aufheben.
     */
    suspend fun markRead(conversationId: String, notificationShown: Boolean = false, clearNetMarker: Boolean = true, timeline: Timeline = Timeline.All) {
        // Vorher: War der Netz-Chat als ungelesen markiert (etwa am Handy, Bridge-Link 1.6)?
        val before = if (clearNetMarker) conversations.get(conversationId)?.takeIf { it.type == ConversationType.NETWORK } else null
        // In einem Zug: Was zwischen Abfrage und Markieren ankommt (etwa beim Mitlesen, LiveRead), wäre sonst gelesen, ohne
        // dass es jemand bestätigt. Nur die Haupt-Timeline bzw. ein Thread (data.Threads): Der Zähler zählt danach, was in den
        // anderen Threads noch ungelesen ist – eine Markierung „ungelesen“ fällt dabei weg.
        var unreadBefore = 0
        val unread = db.withWriteTransaction {
            unreadBefore = messages.unreadCount(conversationId)
            when (timeline) {
                Timeline.All -> messages.unread(conversationId).also { list ->
                    conversations.clearUnread(conversationId)
                    if (list.isNotEmpty()) messages.markRead(conversationId)
                }
                Timeline.Main -> messages.unreadInMain(conversationId).also { list ->
                    if (list.isNotEmpty()) messages.markReadInMain(conversationId)
                    conversations.recountUnread(conversationId)
                }
                is Timeline.Thread -> messages.unreadInThread(conversationId, timeline.root).also { list ->
                    if (list.isNotEmpty()) messages.markReadInThread(conversationId, timeline.root)
                    conversations.recountUnread(conversationId)
                }
            }
        }
        // Als ungelesen markiert (Zähler über den ungelesenen Nachrichten): Lesen hebt die Markierung auch im Netz auf.
        if (before != null && eu.threedns.meshup.networks.NetChatState.hasMarker(before.unreadCount, unreadBefore)) networks?.clearMarkedUnread(before)
        if (unread.isEmpty()) {
            if (notificationShown) ownState?.seenHere(conversationId)
            return
        }
        val conv = conversations.get(conversationId) ?: return
        // Netz-Chat: „gelesen bis …“ an die Bridge – sie spiegelt es an die anderen eigenen Geräte und (mit
        // Lesebestätigungen) ins Netz. Lesebestätigungen an x:-Absender gehen nie als Umschlag.
        if (conv.type == ConversationType.NETWORK) {
            networks?.markRead(conv, unread, timeline)
            return
        }
        // Mehrgeräte: Die eigenen anderen Geräte erfahren es auch ohne Lesebestätigungen – dort gilt der Chat dann ebenso
        // als gelesen, und seine Benachrichtigung verschwindet.
        syncChatOf(conv)?.let { chat ->
            val ids = unread.filter { it.kind != MessageKind.SYSTEM && it.kind != MessageKind.CALL }.map { it.id }
            ids.chunked(MAX_READ_IDS).forEach { outbox.announce(outbox.syncOwn(chat, Payload.ReadReceipt(it, System.currentTimeMillis()))) }
        }
        // Anonyme Gruppe (Phase 7): ebenso an die anderen Geräte mit diesem Pseudonym – nie im Abgleich des Kontos.
        conv.selfKey?.let { p ->
            val ids = unread.filter { it.kind != MessageKind.SYSTEM && it.kind != MessageKind.CALL }.map { it.id }
            ids.chunked(MAX_READ_IDS).forEach { pseudonyms?.mirror(p, conv.id, Payload.ReadReceipt(it, System.currentTimeMillis())) }
        }
        if (!settings.settings.value.readReceipts) return
        val me = senderOf(conv) ?: return
        val now = System.currentTimeMillis()
        val ids = mutableListOf<String>()
        unread.filter { it.kind != MessageKind.SYSTEM && it.kind != MessageKind.CALL }.groupBy { it.senderKey }.forEach { (sender, list) ->
            if (!NetIds.isKey(sender) || contacts.get(sender)?.blocked == true) return@forEach
            for (chunk in list.chunked(MAX_READ_IDS)) {
                ids += outbox.seal(sender, Payload.ReadReceipt(chunk.map { it.id }, now), messageId = Outbox.RECEIPT_TAG, sender = me)
            }
        }
        outbox.announce(ids)
    }

    /**
     * Nachrichten nur hier löschen. [sync] = auch auf den eigenen anderen Geräten (Mehrgeräte: „Löschen“ wird
     * abgeglichen); abgelaufene selbstlöschende Nachrichten verschwinden auf jedem Gerät von selbst. [remember] = Mehrgeräte
     * Phase 5b: gelöscht merken, damit der Lückenfüller sie nicht von einem anderen eigenen Gerät zurückbringt.
     */
    suspend fun deleteForMe(ids: List<String>, sync: Boolean = true, remember: Boolean = sync) {
        ids.forEach { unsent.remove(it) }
        val list = messages.getMany(ids)
        // Hinweise und Anrufeinträge gibt es nur hier.
        val shared = list.filter { it.kind != MessageKind.SYSTEM && it.kind != MessageKind.CALL }.map { it.id }
        if (sync) shared.chunked(MAX_DELETE_IDS).forEach { outbox.announce(outbox.syncOwn(null, Payload.DeleteForMe(it))) }
        if (remember && shared.isNotEmpty()) ownState?.deletedHere(shared)
        // In einem Zug: Jeder einzelne Löschbefehl ließe sonst Chatliste und offenen Chat neu abfragen.
        db.withWriteTransaction {
            for (chunk in ids.chunked(MAX_SQL_IDS)) {
                reactions.deleteForMessages(chunk)
                polls.deleteVotesForMessages(chunk)
                polls.deleteForMessages(chunk)
                pins.deleteForMessages(chunk)
                envelopes.deleteOwnForMessages(chunk)
                db.ownRelays().deleteForMessages(chunk)
                receipts.deleteForMessages(chunk)
                receipts.deleteDeviceEnvelopes(chunk)
                messages.delete(chunk)
            }
        }
        deleteUnreferencedMedia(list.flatMap { listOf(it.mediaPath, it.linkImagePath) }, list.mapNotNull { it.broadcastId })
        deleteUnreferencedFiles(list.mapNotNull { it.fileId })
        refreshBroadcasts(list.mapNotNull { Broadcasts.masterIdOf(it) })
        list.map { it.conversationId }.distinct().forEach { refreshLast(it) }
        list.groupBy { it.conversationId }.forEach { (conv, gone) -> onMessagesDeleted?.invoke(conv, gone.map { it.id }) }
    }

    /**
     * Nachrichten wurden gelöscht ([ids] = null: der ganze Chat) – Benachrichtigungen, die sie noch zeigen,
     * passt der Notifier an (auch Reaktionen auf eigene Nachrichten).
     */
    var onMessagesDeleted: ((conversationId: String, ids: List<String>?) -> Unit)? = null

    /** Chat hier stummgeschaltet: Seine offene Benachrichtigung passt sich an (Notifier.onChatMuted). */
    var onChatMuted: ((conversationId: String) -> Unit)? = null

    /**
     * Nur eigene Nachrichten; die Empfänger ersetzen sie durch „Diese Nachricht wurde gelöscht". Bei
     * einer Rundnachricht auch jede Kopie bei ihrem Empfänger (die Kopien im Einzelchat gleich mit).
     */
    suspend fun deleteForEveryone(ids: List<String>) {
        val requested = messages.getMany(ids)
        // Fremde Nachrichten: nur als Admin bzw. Moderator einer MeshUp-Gruppe ([moderateDelete]).
        requested.filter { !it.outgoing && !it.deleted }.takeIf { it.isNotEmpty() }?.let { moderateDelete(it) }
        val copies = requested.filter { it.outgoing && !it.deleted && it.broadcastId == it.id }.flatMap { copiesOf(it.id) }
        val own = (requested + copies).distinctBy { it.id }.filter { it.outgoing && !it.deleted && it.kind != MessageKind.SYSTEM }
        if (own.isEmpty()) return
        val all = mutableListOf<String>()
        // Netz-Chats: an die Bridge; gelöscht zeigt sie die Nachricht erst mit dem Echo (bzw. sofort, wenn die Bridge fehlt).
        val types = own.map { it.conversationId }.distinct().associateWith { conversations.get(it)?.type }
        val (network, mesh) = own.partition { m -> types[m.conversationId] == ConversationType.NETWORK }
        network.groupBy { it.conversationId }.forEach { (convId, list) ->
            val conv = conversations.get(convId) ?: return@forEach
            networks?.delete(conv, list)
        }
        if (mesh.isEmpty()) return
        mesh.groupBy { it.conversationId }.forEach { (convId, list) ->
            val conv = conversations.get(convId) ?: return@forEach
            val sender = senderOf(conv) ?: return@forEach
            for (chunk in list.chunked(MAX_DELETE_IDS)) all += sealToChat(conv, Payload.Delete(chunk.map { it.id }), sender)
        }
        applyDeletedForEveryone(mesh)
        outbox.announce(all)
    }

    /**
     * Fremde Nachrichten [list] in MeshUp-Gruppen für alle löschen (docs/gruppen-moderatoren.md): Admins jede, Moderatoren (nur in
     * Gruppen mit signierter ID) die normaler Mitglieder. Payload.Delete wie für eigene; die Empfänger prüfen gegen ihren Stand
     * (IncomingHandler.onDelete), ältere Versionen nehmen nur eigene an. Liefert, wie viele gelöscht wurden.
     */
    suspend fun moderateDelete(list: List<MessageEntity>): Int {
        var n = 0
        val all = mutableListOf<String>()
        list.filter { !it.outgoing && !it.deleted && it.kind != MessageKind.SYSTEM }.groupBy { it.conversationId }.forEach { (convId, msgs) ->
            val conv = conversations.get(convId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return@forEach
            val members = groups.members(convId)
            val me = members.firstOrNull { it.memberKey == selfOf(conv) } ?: return@forEach
            val privileged = members.filter { it.admin || it.moderator }.map { it.memberKey }.toSet()
            val allowed = msgs.filter { m -> me.admin || (me.moderator && GroupStateCodec.isSignedId(convId) && m.senderKey !in privileged) }
            if (allowed.isEmpty()) return@forEach
            val sender = senderOf(conv) ?: return@forEach
            for (chunk in allowed.chunked(MAX_DELETE_IDS)) all += sealToChat(conv, Payload.Delete(chunk.map { it.id }), sender)
            applyDeletedByOthers(allowed)
            n += allowed.size
        }
        outbox.announce(all)
        return n
    }

    /** Darf ich die fremde Nachricht [m] (in einer MeshUp-Gruppe) für alle löschen? Admins jede, Moderatoren die normaler Mitglieder. */
    suspend fun mayModerateDelete(m: MessageEntity): Boolean {
        if (m.outgoing || m.deleted || m.kind == MessageKind.SYSTEM) return false
        val conv = conversations.get(m.conversationId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return false
        val members = groups.members(conv.id)
        val me = members.firstOrNull { it.memberKey == selfOf(conv) } ?: return false
        if (me.admin) return true
        if (!me.moderator || !GroupStateCodec.isSignedId(conv.id)) return false
        return members.none { it.memberKey == m.senderKey && (it.admin || it.moderator) }
    }

    /**
     * Eigene Nachrichten hier als „für alle gelöscht“ zeigen – nach dem eigenen Löschen und, Mehrgeräte, wenn ein anderes
     * eigenes Gerät sie gelöscht hat. Medien und Dateien gehen mit, noch nicht zugestellte Umschläge werden nicht mehr
     * ausgeliefert.
     */
    suspend fun applyDeletedForEveryone(own: List<MessageEntity>) {
        if (own.isEmpty()) return
        val ids = own.map { it.id }
        db.withWriteTransaction {
            for (chunk in ids.chunked(MAX_SQL_IDS)) {
                messages.markDeleted(chunk)
                // Noch nicht zugestellte Umschläge gar nicht erst ausliefern.
                envelopes.deleteOwnForMessages(chunk)
                db.ownRelays().deleteForMessages(chunk)
            }
        }
        // Mit dem Inhalt: Foto bzw. Sprachnachricht, Vorschau- und Linkbild, die Datei.
        deleteUnreferencedMedia(own.flatMap { listOf(it.mediaPath, it.linkImagePath) }, own.mapNotNull { it.broadcastId })
        deleteUnreferencedFiles(own.mapNotNull { it.fileId })
        // Einzelne Kopie im Einzelchat gelöscht: Der Sammelstatus richtet sich nach den übrigen.
        refreshBroadcasts(own.mapNotNull { Broadcasts.masterIdOf(it) })
        own.groupBy { it.conversationId }.forEach { (conv, gone) -> onMessagesDeleted?.invoke(conv, gone.map { it.id }) }
    }

    /**
     * Eingegangene Nachrichten, die ihr Absender für alle gelöscht hat – in MeshUp-Chats, in Netz-Chats (auch Admin-Löschen im
     * Netz) und vom Abgleich mit einem anderen eigenen Gerät: Sie zeigen „gelöscht“, und mit ihnen geht der ganze Inhalt – Text,
     * Foto bzw. Sprachnachricht, Vorschau- und Linkbild, Linktexte, Standort, Erwähnungen und die Datei samt laufender
     * Übertragung (sonst bliebe sie gewünscht und würde weiter bei anderen angefragt). Benachrichtigungen passt der Aufrufer an.
     */
    suspend fun applyDeletedByOthers(list: List<MessageEntity>) {
        if (list.isEmpty()) return
        db.withWriteTransaction { list.map { it.id }.chunked(MAX_SQL_IDS).forEach { messages.markDeleted(it) } }
        deleteUnreferencedMedia(list.flatMap { listOf(it.mediaPath, it.linkImagePath) }, list.mapNotNull { it.broadcastId })
        deleteUnreferencedFiles(list.mapNotNull { it.fileId })
    }

    /** Ausgang einer Bearbeitung – für eine passende Meldung (nur OK hat etwas geändert). */
    enum class EditResult { OK, UNCHANGED, EMPTY, TOO_LATE, UNSUPPORTED, FAILED }

    /** Wie [edit], nur ob es geklappt hat. */
    suspend fun editMessage(id: String, newText: String, newMentions: List<Mention> = emptyList()): Boolean =
        edit(id, newText, newMentions) == EditResult.OK

    /**
     * Eigene Textnachricht oder Bildunterschrift ändern – in MeshUp-Chats wie bei WhatsApp nur innerhalb von 15 Minuten, in
     * Netz-Chats so lange, wie das Netz es erlaubt (networks.NetCaps). Die Empfänger zeigen danach „Bearbeitet“.
     */
    suspend fun edit(id: String, newText: String, newMentions: List<Mention> = emptyList()): EditResult {
        val m = messages.get(id) ?: return EditResult.FAILED
        val (text, spans) = Mentions.trimmed(newText, newMentions, MAX_TEXT)
        val conv = conversations.get(m.conversationId) ?: return EditResult.FAILED
        val mentions = mentionsFor(conv, text, spans)
        // Nur die Erwähnungen geändert (etwa „@Anna“ jetzt als Erwähnung statt als Text): zählt auch als Änderung.
        val unchanged = text == m.text && Mentions.encode(mentions) == m.mentions
        if (text.isEmpty()) return EditResult.EMPTY
        if (unchanged) return EditResult.UNCHANGED
        // Netz-Chat: Zeitfenster laut Fähigkeiten des Chats (networks.NetCaps), gesendet wird an die Bridge.
        if (conv.type == ConversationType.NETWORK) {
            when (eu.threedns.meshup.networks.NetCaps.parse(conv.capabilities, conv.network).editBlock(m.sentAt)) {
                eu.threedns.meshup.networks.NetCaps.EditBlock.UNSUPPORTED -> return EditResult.UNSUPPORTED
                eu.threedns.meshup.networks.NetCaps.EditBlock.TOO_LATE -> return EditResult.TOO_LATE
                null -> Unit
            }
            if (m.kind != MessageKind.TEXT && System.currentTimeMillis() - m.sentAt > eu.threedns.meshup.networks.NetEdit.CAPTION_MAX_AGE_MS) return EditResult.TOO_LATE
            return if (networks?.edit(conv, m, text, mentions) == true) EditResult.OK else EditResult.FAILED
        }
        if (!canEdit(m)) return EditResult.TOO_LATE
        val now = System.currentTimeMillis()
        if (conv.type == ConversationType.BROADCAST) {
            // Rundnachricht: jede Kopie bei ihrem Empfänger ändern, dann das Original.
            for (copy in copiesOf(m.id)) {
                if (copy.deleted) continue
                conversations.get(copy.conversationId)?.let { editSingle(copy, it, text, now) }
            }
            applyEdit(m, text, now)
            return EditResult.OK
        }
        return if (editSingle(m, conv, text, now, mentions)) EditResult.OK else EditResult.FAILED
    }

    private suspend fun editSingle(m: MessageEntity, conv: ConversationEntity, text: String, now: Long, mentions: List<Mention> = emptyList()): Boolean {
        val sender = senderOf(conv) ?: return false
        // Logische Uhr: Eine Bearbeitung ist nie älter als die letzte bekannte (auch von einem anderen eigenen Gerät).
        val editedAt = eu.threedns.meshup.devices.LogicalClock.next(now, m.editedAt.takeIf { it > 0 })
        val payload = Payload.Edit(m.id, text, editedAt, mentions)
        val ids = sealToChat(conv, payload, sender)
        applyEdit(m, text, editedAt, mentions)
        outbox.announce(ids)
        return true
    }

    /**
     * Linkvorschau, die erst nach dem Senden fertig wurde: an die eigene Nachricht hängen und den
     * Empfängern nachreichen. Nur, solange die Nachricht noch so dasteht (nicht gelöscht, Link noch drin).
     */
    suspend fun addLinkPreview(id: String, link: LinkPreviewInfo) {
        val m = messages.get(id) ?: return
        if (!m.outgoing || m.deleted || m.kind != MessageKind.TEXT || m.linkUrl != null) return
        if (m.text?.let { firstUrl(it) } != link.url) return
        val conv = conversations.get(m.conversationId) ?: return
        if (conv.type == ConversationType.BROADCAST) {
            // Rundnachricht: am Original zeigen und jedem Empfänger zu seiner Kopie nachreichen –
            // das Linkbild liegt nur einmal auf der Platte.
            applyLinkPreview(m.id, link)
            val image = messages.get(m.id)?.linkImagePath
            for (copy in copiesOf(m.id)) {
                if (copy.deleted || copy.linkUrl != null || copy.text?.let { firstUrl(it) } != link.url) continue
                val direct = conversations.get(copy.conversationId) ?: continue
                val sender = senderOf(direct) ?: continue
                messages.setLink(copy.id, link.url, link.title, link.description, image)
                val payload = Payload.AddLinkPreview(copy.id, link)
                outbox.announce(sealToChat(direct, payload, sender))
            }
            return
        }
        val sender = senderOf(conv) ?: return
        applyLinkPreview(m.id, link)
        val payload = Payload.AddLinkPreview(m.id, link)
        outbox.announce(sealToChat(conv, payload, sender))
    }

    /** Linkvorschau an eine Nachricht hängen (eigene nachgeladen oder vom Absender nachgereicht). */
    suspend fun applyLinkPreview(id: String, link: LinkPreviewInfo) {
        messages.setLink(id, link.url, link.title, link.description, link.image?.let { media.saveLinkImage(id, it) })
    }

    /**
     * Neuer Text für eine Nachricht; eine Linkvorschau bleibt nur, wenn der Link noch drinsteht. [mentions] gehören zum neuen
     * Text (die bisherigen gelten nicht mehr); bin ich in einer eingegangenen jetzt gemeint, zählt das wie beim Empfang –
     * ohne neue Benachrichtigung.
     */
    suspend fun applyEdit(m: MessageEntity, text: String, editedAt: Long, mentions: List<Mention> = emptyList(), emojis: String? = null) {
        val conv = conversations.get(m.conversationId)
        val clean = conv?.let { mentionsFor(it, text, mentions) }.orEmpty()
        // Eigene Emoji eines Netzes (data.CustomEmojis, nur Netz-Chats): die neuen ersetzen die bisherigen – ohne gibt es keine mehr.
        messages.editText(m.id, text, editedAt, Mentions.encode(clean), !m.outgoing && conv != null && mentionsMe(conv, clean), emojis)
        if (m.linkUrl != null && firstUrl(text) != m.linkUrl) {
            messages.clearLink(m.id)
            deleteUnreferencedMedia(listOf(m.linkImagePath), listOfNotNull(m.broadcastId))
        }
        refreshLast(m.conversationId)
    }

    /**
     * Neues Medium einer Netz-Nachricht (Payload.Edit mit Medium, Bridge-Link 1.22 editmedia.v1 – etwa die HD-Fassung eines
     * WhatsApp-Fotos): trägt es ein und räumt das bisherige weg (Foto bzw. Vorschau und Datei, sofern nichts anderes mehr darauf
     * verweist). false = die Nachricht gibt es nicht mehr; das neue Medium räumt dann der Aufrufer weg.
     */
    suspend fun applyMediaEdit(m: MessageEntity, kind: Int, mediaPath: String?, width: Int, height: Int, duration: Int, fileId: String?, gif: Boolean): Boolean {
        if (messages.replaceMedia(m.id, kind, mediaPath, width, height, duration, fileId, gif) == 0) return false
        if (m.mediaPath != null && m.mediaPath != mediaPath) deleteUnreferencedMedia(listOf(m.mediaPath), listOfNotNull(m.broadcastId))
        if (m.fileId != null && m.fileId != fileId) deleteUnreferencedFiles(listOf(m.fileId))
        refreshLast(m.conversationId)
        return true
    }

    /** Chat leeren; [sync] = auch auf den anderen eigenen Geräten (bis zur letzten Nachricht, die es hier gab). */
    suspend fun clearChat(conversationId: String, sync: Boolean = true) {
        val conv = if (sync) conversations.get(conversationId) else null
        val upTo = if (conv != null) messages.latestSharedId(conversationId) else null
        // Fotos, Sprachnachrichten, Vorschau- und Linkbilder (sonst blieben die Linkbilder liegen).
        val paths = messages.mediaPaths(conversationId)
        val broadcasts = messages.broadcastIds(conversationId)
        val files = messages.fileIds(conversationId)
        db.withWriteTransaction {
            reactions.deleteForConversation(conversationId)
            polls.deleteVotesForConversation(conversationId)
            polls.deleteForConversation(conversationId)
            pins.deleteForConversation(conversationId)
            // Zustellstände blieben sonst für immer liegen (keine Fremdschlüssel). Eigene Umschläge, die noch unterwegs sind,
            // bleiben: Leeren gilt nur hier, zugestellt wird trotzdem – sie verfallen mit ihrer Laufzeit.
            receipts.deleteForConversation(conversationId)
            receipts.deleteDeviceEnvelopesForConversation(conversationId)
            messages.deleteConversation(conversationId)
            conversations.setLast(conversationId, null, 0)
            conversations.clearUnread(conversationId)
        }
        deleteUnreferencedMedia(paths, broadcasts)
        deleteUnreferencedFiles(files)
        onMessagesDeleted?.invoke(conversationId, null)
        // Einzelchat geleert: Die Originale in den Listen richten sich nach den übrigen Kopien.
        refreshBroadcasts(broadcasts)
        if (conv != null) ownState?.chatCleared(conv, upTo, deleted = false)
    }

    /**
     * Mehrgeräte Phase 4: Chat bis einschließlich [cutoff] (lokale Zeit) leeren, wie ein anderes eigenes Gerät ihn geleert
     * hat – was danach hier ankam, bleibt. Ohne erneuten Abgleich.
     */
    suspend fun clearChatUpTo(conversationId: String, cutoff: Long) {
        val ids = messages.idsUpTo(conversationId, cutoff)
        ids.chunked(400).forEach { deleteForMe(it, sync = false) }
        conversations.recountUnread(conversationId)
        if (messages.latestId(conversationId) == null) conversations.setLast(conversationId, null, 0)
    }

    /**
     * Mehrgeräte Phase 4: Chat, den ein anderes eigenes Gerät gelöscht hat, hier entfernen – nur wenn nach dem Leeren nichts
     * mehr darin steht als Hinweise dieses Geräts (etwa „Du hast die Gruppe verlassen“). Eine Gruppe verlässt hier niemand:
     * Das hat das andere Gerät für das Konto getan.
     */
    suspend fun removeChatFromOwnDevice(conversationId: String) {
        if (messages.latestSharedId(conversationId) != null) return
        deleteChat(conversationId, sync = false)
    }

    /**
     * Bilder, Sprachnachrichten, Vorschau- und Linkbilder gelöschter bzw. geänderter Nachrichten
     * löschen. Eine Rundnachricht teilt ihre Dateien mit allen Kopien in den Einzelchats: Gehören die
     * Nachrichten zu Rundnachrichten ([broadcasts] = deren broadcastId), bleibt jede Datei, an der noch
     * eine andere Nachricht derselben Rundnachricht hängt – erst die letzte nimmt sie mit. Andere
     * Dateien gehören nur einer Nachricht. Erst aufrufen, nachdem die Nachrichten geändert bzw. gelöscht sind.
     */
    private suspend fun deleteUnreferencedMedia(paths: Collection<String?>, broadcasts: Collection<String>) {
        val candidates = paths.filterNotNull().distinct()
        if (candidates.isEmpty()) return
        val used = broadcasts.distinct().chunked(400).flatMapTo(HashSet()) { messages.broadcastMedia(it) }
        candidates.filter { it !in used }.forEach { media.delete(it) }
    }

    /**
     * Eine Datei kann (z. B. weitergeleitet) an mehreren Nachrichten hängen — nur löschen, wenn keine mehr übrig ist. Gebündelt
     * über den Index auf fileId (vorher je Datei ein Lauf durch alle Nachrichten: Chat mit 2000 Dateien löschen ≈ 37 s).
     */
    private suspend fun deleteUnreferencedFiles(fileIds: Collection<String>) {
        for (chunk in fileIds.distinct().chunked(MAX_SQL_IDS)) {
            val used = messages.referencedFiles(chunk).toHashSet()
            chunk.filter { it !in used }.forEach { transfers().delete(it) }
        }
    }

    /** Chat löschen; [sync] = auch auf den anderen eigenen Geräten (eine aktive Gruppe wird dabei verlassen). */
    suspend fun deleteChat(conversationId: String, sync: Boolean = true) {
        val conv = conversations.get(conversationId) ?: return
        val upTo = if (sync) messages.latestSharedId(conversationId) else null
        if (sync && conv.type == ConversationType.GROUP && conv.active) leaveGroup(conversationId)
        clearChat(conversationId, sync = false)
        // Geplante Nachrichten gehen mit dem Chat (der Wecker findet dann nichts mehr und stellt sich neu).
        db.scheduled().deleteForConversation(conversationId)
        // Broadcast-Listen: nur die Liste – die Kopien in den Einzelchats bleiben.
        if (conv.type == ConversationType.GROUP || conv.type == ConversationType.BROADCAST) groups.deleteAll(conversationId)
        if (conv.type == ConversationType.GROUP) groups.deleteTrust(conversationId)
        // Netz-Gruppe: die Gebannten laut Netz (kommen mit dem nächsten NetChat wieder, falls es den Chat noch gibt), die Lesestände.
        if (conv.type == ConversationType.NETWORK) {
            groups.deleteBans(conversationId)
            db.net().deleteReadMarks(conversationId)
        }
        conversations.delete(conversationId)
        // Eigene Listen (data.ChatLists): Ein gelöschter Chat fällt aus allen – auch, wenn er später wieder entsteht.
        db.chatLists().removeChat(conversationId)
        // Gruppenbild und Banner (bzw. das Bild einer Netz-Gruppe) gehören nur diesem Chat.
        media.delete(conv.avatarPath)
        media.delete(conv.bannerPath)
        if (conv.type == ConversationType.GROUP) {
            media.deleteAvatar(conversationId)
            media.deleteBanner(conversationId)
        }
        // Eigener Hintergrund des Chats (data.ChatWallpapers): Zeile und Bild.
        db.chatWallpapers().get(conversationId)?.let { w ->
            db.chatWallpapers().delete(conversationId)
            w.image?.let { media.deleteChatWallpaper(it) }
        }
        if (sync) ownState?.chatCleared(conv, upTo, deleted = true)
    }

    /**
     * Archivieren bzw. zurückholen (wie bei WhatsApp): Der Chat verschwindet aus der Liste nach „Archiviert“ und bleibt dort,
     * auch wenn Neues kommt. Nur MeshUp-Einstellung (auch bei Netz-Chats), gleicht sich mit den eigenen Geräten ab.
     */
    suspend fun setArchived(conversationId: String, archived: Boolean) {
        conversations.setArchived(conversationId, archived)
        ownState?.chatChanged(conversationId, archived = archived)
    }

    suspend fun setPinned(conversationId: String, pinned: Boolean) {
        conversations.setPinned(conversationId, pinned)
        ownState?.chatChanged(conversationId, pinned = pinned)
        // Netz-Chat: auch im Netz (bei WhatsApp „Chat anheften“); scheitert es, gilt wieder der alte Stand.
        conversations.get(conversationId)?.takeIf { it.type == ConversationType.NETWORK }?.let { conv ->
            if (networks?.setChatPinned(conv, pinned) == false) conversations.setPinned(conversationId, !pinned)
        }
    }

    suspend fun setMuted(conversationId: String, muted: Boolean) {
        conversations.setMuted(conversationId, muted)
        ownState?.chatChanged(conversationId, muted = muted)
        conversations.get(conversationId)?.takeIf { it.type == ConversationType.NETWORK }?.let { conv ->
            if (networks?.setChatMuted(conv, muted) == false) conversations.setMuted(conversationId, !muted)
        }
        if (muted) onChatMuted?.invoke(conversationId)
    }

    /**
     * Als ungelesen markieren ([unread]) bzw. als gelesen – wie bei WhatsApp: Ein als ungelesen markierter Chat zählt als
     * ungelesen (mindestens 1), bis man ihn öffnet bzw. liest. Nur auf diesem Gerät; Netz-Chats auch im Netz (NetCommand
     * „mark_unread“) – scheitert das, gilt wieder der alte Stand. false = im Netz nicht übernommen.
     */
    suspend fun setMarkedUnread(conversationId: String, unread: Boolean): Boolean {
        // Broadcast-Listen: Dort kommt nichts herein.
        val conv = conversations.get(conversationId)?.takeIf { it.type != ConversationType.BROADCAST } ?: return false
        // Als gelesen: Dem Netz gibt diese Funktion selbst Bescheid (unten), nicht markRead noch einmal.
        if (unread) conversations.markUnread(conversationId) else markRead(conversationId, clearNetMarker = false)
        // Als gelesen: dem Netz nur Bescheid geben, wenn der Chat hier als ungelesen galt.
        if (conv.type != ConversationType.NETWORK || (!unread && conv.unreadCount == 0)) return true
        val ok = networks?.setChatMarkedUnread(conv, unread) == true
        // Zurück auf den Stand der Nachrichten (was inzwischen hereinkam, bleibt ungelesen).
        if (!ok && unread && conv.unreadCount == 0) conversations.recountUnread(conversationId)
        return ok
    }

    /** Entwurf samt seinen Erwähnungen (bleiben beim Wiederöffnen des Chats erhalten). */
    suspend fun saveDraft(conversationId: String, draft: String?, mentions: List<Mention> = emptyList()) {
        val text = draft?.ifBlank { null }
        conversations.setDraft(conversationId, text, Mentions.encode(Mentions.clean(mentions, text)))
    }

    private suspend fun refreshLast(conversationId: String) {
        conversations.setLast(conversationId, messages.latestId(conversationId), 0)
    }

    /** Zustand einer ausgehenden Nachricht aus den Empfängerständen ableiten; nie zurückstufen. */
    suspend fun refreshStatus(messageId: String) {
        val rows = receipts.forMessage(messageId)
        val computed = eu.threedns.meshup.devices.ReceiptStatus.of(rows.map { eu.threedns.meshup.devices.ReceiptStatus.Row(it.sentAt, it.deliveredAt, it.readAt) }) ?: return
        val current = messages.get(messageId) ?: return
        val next = eu.threedns.meshup.devices.ReceiptStatus.next(current.status, computed)
        if (next != current.status) messages.setStatus(messageId, next)
        // Kopie einer Rundnachricht: Sammelstatus des Originals nachziehen.
        Broadcasts.masterIdOf(current)?.let { refreshBroadcastStatus(it) }
    }

    /**
     * Nach dem Start: Nachrichten aus der Zeit davor ([startedAt]), deren Versand mittendrin abbrach (App beendet), stehen als
     * „nicht gesendet“ da – mit „Erneut senden“ –, statt für immer als ausstehend.
     */
    suspend fun failInterruptedSends(startedAt: Long) {
        val ids = messages.interruptedSends(startedAt - INTERRUPTED_WINDOW_MS, startedAt - 1)
        ids.forEach { markFailed(it) }
        if (ids.isNotEmpty()) android.util.Log.i("ChatRepository", "${ids.size} beim letzten Mal nicht fertig gesendete Nachrichten")
    }

    suspend fun markFailed(messageId: String) {
        val current = messages.get(messageId) ?: return
        if (current.status == MessageStatus.PENDING) messages.setStatus(messageId, MessageStatus.FAILED)
        Broadcasts.masterIdOf(current)?.let { refreshBroadcastStatus(it) }
    }

    /**
     * Fehlgeschlagene Nachricht erneut senden (Umschläge abgelaufen, zu groß, nie versiegelt) – mit derselben
     * ID, damit niemand sie doppelt bekommt, und nur an die, bei denen sie noch nicht ankam. Scheiterte schon
     * das Vorbereiten ([isUnsent]), wird das Medium neu vorbereitet, solange seine Quelle lesbar ist.
     * false = geht nicht mehr (Medium oder Datei gelöscht, App seitdem neu gestartet, Chat verlassen).
     */
    suspend fun retry(messageId: String): Resend {
        val m = messages.get(messageId) ?: return Resend.GONE
        if (!m.outgoing || m.deleted || m.kind == MessageKind.CALL || m.kind == MessageKind.SYSTEM) return Resend.GONE
        if (isUnsent(m)) {
            if (m.status != MessageStatus.FAILED) return Resend.SENT // läuft schon
            val source = unsent.remove(m.id)?.takeIf { !it.gone } ?: return Resend.GONE
            // Während des neuen Versuchs mit Uhr statt Ausrufezeichen.
            messages.setStatus(m.id, MessageStatus.PENDING)
            var cancelled = false
            val sent = try {
                source.again(m)
            } catch (e: kotlinx.coroutines.CancellationException) {
                unsent.putIfAbsent(m.id, source)
                withContext(kotlinx.coroutines.NonCancellable) { messages.setStatus(m.id, MessageStatus.FAILED) }
                throw e
            } catch (e: eu.threedns.meshup.files.PreparationCancelledException) {
                // „Abbrechen“ in der Benachrichtigung bzw. ✕ an der Karte im Chat: wieder „nicht gesendet“, ohne Fehlermeldung.
                cancelled = true
                null
            } catch (e: Exception) {
                // keepUnsent hat den Platzhalter schon wieder auf „fehlgeschlagen“ gesetzt.
                null
            }
            // Chat verlassen oder Kontakt blockiert: Der Platzhalter bleibt fehlgeschlagen stehen.
            if (sent == null) {
                messages.get(m.id)?.takeIf { it.sentAt == 0L && it.status == MessageStatus.PENDING }?.let { messages.setStatus(it.id, MessageStatus.FAILED) }
            }
            return when {
                sent != null -> Resend.SENT
                cancelled -> Resend.CANCELLED
                else -> Resend.FAILED
            }
        }
        val conv = conversations.get(m.conversationId) ?: return Resend.GONE
        if (conv.type == ConversationType.BROADCAST) {
            // Rundnachricht: nur die Kopien noch einmal, die nicht ankamen.
            val results = copiesOf(m.id).filter { it.status == MessageStatus.FAILED }.map { retry(it.id) }
            refreshBroadcastStatus(m.id)
            return when {
                Resend.SENT in results -> Resend.SENT
                Resend.FAILED in results -> Resend.FAILED
                Resend.CANCELLED in results -> Resend.CANCELLED
                else -> Resend.GONE
            }
        }
        if (conv.type == ConversationType.GROUP && !conv.active) return Resend.GONE
        if (conv.type == ConversationType.DIRECT && contacts.get(conv.peerKey!!)?.blocked == true) return Resend.GONE
        // Netz-Chat: dieselbe Sendung noch einmal an die Bridge (sie erkennt Wiederholungen an der Kennung).
        if (conv.type == ConversationType.NETWORK) {
            if (m.kind == MessageKind.TEXT) return if (networks?.resend(m) == true) Resend.SENT else Resend.FAILED
            val payload = retryPayload(m, conv) ?: return Resend.GONE
            return if (networks?.sendMessage(conv, m.id, payload) == true) Resend.SENT else Resend.FAILED
        }
        val payload = retryPayload(m, conv) ?: return Resend.GONE
        val delivered = receipts.forMessage(m.id).filter { it.deliveredAt != null }.map { it.recipientKey }.toSet()
        val targets = recipientsOf(conv).filter { it !in delivered }
        envelopes.deleteOwnForMessages(listOf(m.id))
        receipts.deleteUndelivered(m.id)
        receipts.deleteDeviceEnvelopes(listOf(m.id))
        db.ownRelays().deleteForMessages(listOf(m.id))
        if (targets.isEmpty()) {
            if (delivered.isEmpty()) messages.setStatus(m.id, MessageStatus.READ) else refreshStatus(m.id)
            return Resend.SENT
        }
        messages.setStatus(m.id, MessageStatus.PENDING)
        val sent = deliver(m.id, payload, conv, targets)
        // Kopie einer Rundnachricht: Sammelstatus des Originals nachziehen.
        Broadcasts.masterIdOf(m)?.let { refreshBroadcastStatus(it) }
        return if (sent) Resend.SENT else Resend.FAILED
    }

    /**
     * Neue Mitglieder [keys] von Gruppe [groupId], von denen dieses Gerät erst mit einem späteren Gruppenstand erfährt
     * (Version [since] = Zeit der Änderung beim Admin): Eigene Nachrichten, die seitdem nur an die alte Mitgliederliste
     * gingen, bekommen sie jetzt nachgereicht – mit derselben ID, nur an sie und nicht an die eigenen anderen Geräte (die
     * haben sie längst). Sonst fehlten einem neuen Mitglied genau die ersten Nachrichten nach seinem Beitritt. Welche und
     * wie viele: [GroupCatchUp]. Liefert die Zahl der nachgereichten Nachrichten.
     */
    suspend fun catchUpNewMembers(groupId: String, keys: Collection<String>, since: Long): Int {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return 0
        val members = groups.members(groupId).map { it.memberKey }.toSet()
        val fresh = keys.filter { it in members && !identities.isMine(it) }.distinct()
        if (fresh.isEmpty()) return 0
        val now = System.currentTimeMillis()
        var sent = 0
        for (m in messages.outgoingSince(groupId, GroupCatchUp.since(since, now), GroupCatchUp.MAX_MESSAGES)) {
            if (!GroupCatchUp.eligible(m)) continue
            val targets = GroupCatchUp.targets(fresh, receipts.forMessage(m.id).map { it.recipientKey }.toSet())
            if (targets.isEmpty()) continue
            val payload = retryPayload(m, conv) ?: continue
            if (deliver(m.id, payload, conv, targets, sync = false)) sent++
        }
        return sent
    }

    /**
     * Ergebnis von [retry]: wieder unterwegs, erneut gescheitert, nicht mehr möglich (Medium, Datei oder Chat weg)
     * oder beim neuen Vorbereiten abgebrochen (steht wieder als „nicht gesendet“ da – keine Fehlermeldung).
     */
    enum class Resend { SENT, FAILED, GONE, CANCELLED }

    /** Inhalt zum erneuten Senden; null, wenn das Medium nicht mehr da ist (z. B. „Einmal ansehen“ schon gelöscht). */
    private suspend fun retryPayload(m: MessageEntity, conv: ConversationEntity): Payload.Message? = when (m.kind) {
        MessageKind.IMAGE, MessageKind.CONTACT, MessageKind.EVENT -> media.read(m.mediaPath)?.let { payloadFor(m, conv, it) }
        // Sticker-Paket: Paketdatei bzw. Vorschau samt Angebot des ganzen Pakets (ohne Vorschaubild – die Vorschau ist die Paketdatei).
        MessageKind.STICKER_PACK -> media.read(m.mediaPath)?.let { bytes ->
            if (m.fileId == null) payloadFor(m, conv, bytes) else fileOfferFor(m)?.let { payloadFor(m, conv, bytes, file = it.copy(thumbnail = null)) }
        }
        MessageKind.VOICE -> voiceRetryPayload(m, conv)
        MessageKind.FILE -> fileOfferFor(m)?.let { payloadFor(m, conv, null, file = it) }
        else -> payloadFor(m, conv, null, polls.get(m.id)?.toInfo())
    }

    /**
     * Sprachnachricht erneut: als Datei, wenn sie schon eine ist – oder jetzt eine wird, weil sie nicht in einen
     * Umschlag passt (etwa von einer Version ohne lange Sprachnachrichten, dort „zu groß“ gescheitert).
     */
    private suspend fun voiceRetryPayload(m: MessageEntity, conv: ConversationEntity): Payload.Message? {
        val bytes = media.read(m.mediaPath) ?: return null
        if (m.fileId != null) return fileOfferFor(m)?.let { payloadFor(m, conv, null, file = it.copy(thumbnail = null)) }
        val inline = payloadFor(m, conv, bytes)
        if (conv.selfKey != null || (bytes.size <= MediaFiles.MAX_VOICE_BYTES && PayloadBudget.fits(inline))) return inline
        val offer = voiceOffer(m.id, bytes, m.mediaDuration)
        val hex = offer.fileId.toHex()
        messages.setFileId(m.id, hex)
        return payloadFor(m.copy(fileId = hex), conv, null, file = offer)
    }

    /** Manifest einer vollständig vorhandenen Datei – zum Weiterleiten und erneuten Senden; null, wenn sie weg ist. */
    private suspend fun fileOfferFor(m: MessageEntity): FileOffer? {
        val f = db.files().get(m.fileId ?: return null)?.takeIf { it.complete && File(it.path).exists() } ?: return null
        return FileOffer(
            fileId = f.fileId.hexToBytes(),
            name = f.name,
            mime = f.mime,
            size = f.size,
            chunkSize = f.chunkSize,
            key = f.key,
            hashes = f.hashes,
            thumbnail = media.read(m.mediaPath),
            width = m.mediaWidth,
            height = m.mediaHeight,
            durationMs = m.mediaDuration,
            videoNote = m.videoNote,
            gif = m.gif,
        )
    }

    // ---------------------------------------------------------------- Nachrichten (intern)

    /** Liefert false, wenn die Nachricht schon existiert. */
    suspend fun insertIncoming(message: MessageEntity, countUnread: Boolean): Boolean {
        var inserted = false
        db.withWriteTransaction {
            if (messages.insertIgnore(message) != -1L) {
                inserted = true
                conversations.setLast(message.conversationId, message.id, message.timestamp)
                if (countUnread) conversations.incrementUnread(message.conversationId)
            }
        }
        return inserted
    }

    /** Hinweis im Verlauf; [refersTo] = Nachricht, zu der ein Antippen springt (z. B. „… hat angepinnt“). */
    suspend fun addSystemMessage(conversationId: String, text: String, senderKey: String = "", refersTo: String? = null) {
        val now = System.currentTimeMillis()
        val m = MessageEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            senderKey = senderKey,
            outgoing = false,
            kind = MessageKind.SYSTEM,
            text = text,
            replyToId = refersTo,
            timestamp = now,
            sentAt = now,
            status = MessageStatus.READ,
            read = true,
        )
        db.withWriteTransaction {
            messages.insertIgnore(m)
            conversations.setLast(conversationId, m.id, now)
        }
    }

    // ---------------------------------------------------------------- Gruppen

    fun groupBans(groupId: String): Flow<List<GroupBanEntity>> = groups.observeBans(groupId)

    /**
     * Neue Gruppe [name] mit [memberKeys]. MeshUp-Communitys: [communityId] = gehört gleich zu dieser Community (parentId, im
     * signierten Stand), [announce] = nur Admins senden (Ankündigungsgruppe; dann auch Gruppenanrufe aus), [description] =
     * Beschreibung.
     */
    suspend fun createGroup(
        name: String,
        memberKeys: List<String>,
        communityId: String? = null,
        announce: Boolean = false,
        description: String? = null,
    ): String {
        // Signierte Gruppe (groups.GroupAuth): Die ID bindet das Konto als Gründer – jeder Stand braucht dann die Signatur eines
        // Admins mit Ernennung bis zum Gründer.
        val nonce = Crypto.randomBytes(GroupStateCodec.NONCE_SIZE)
        val groupId = GroupStateCodec.groupId(myKey.hexToBytes(), nonce)
        val now = System.currentTimeMillis()
        val me = settings.profile.value
        val members = buildList {
            add(GroupMemberEntity(groupId, myKey, me.name, admin = true))
            memberKeys.distinct().filter { it != myKey && NetIds.isKey(it) }.forEach { key ->
                add(GroupMemberEntity(groupId, key, contacts.get(key)?.displayName() ?: "", admin = false))
            }
        }
        db.withWriteTransaction {
            conversations.upsert(
                ConversationEntity(
                    id = groupId,
                    type = ConversationType.GROUP,
                    title = name.trim().take(MAX_NAME),
                    createdAt = now,
                    lastActivity = now,
                    groupVersion = now,
                    inviteSecret = Crypto.randomBytes(16).toHex(),
                    parentId = communityId,
                    announce = announce,
                    callsOff = eu.threedns.meshup.groups.GroupCalls.offForNew(announce),
                    description = description?.trim()?.take(GroupStateCodec.MAX_DESCRIPTION)?.ifBlank { null },
                ),
            )
            groups.upsertAll(members)
            groups.upsertTrust(GroupTrustEntity(groupId, GroupTrust(founder = myKey.hexToBytes(), nonce = nonce, lastBy = myKey).encode(), now))
        }
        addSystemMessage(groupId, Strings.get(R.string.data_sys_group_created_you, name.trim()))
        broadcastGroup(groupId, touch = true)
        applyDefaultTimer(groupId)
        return groupId
    }

    /** Beschreibung der Gruppe ändern (nur Admins, Format 2); leer = keine. */
    suspend fun setGroupDescription(groupId: String, description: String) {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return
        val text = description.trim().take(GroupStateCodec.MAX_DESCRIPTION).ifBlank { null }
        if (text == conv.description || !isAdmin(groupId)) return
        val before = groupSyncState(groupId)
        conversations.upsert(conv.copy(description = text, groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, Strings.get(if (text != null) R.string.data_sys_group_description_you else R.string.data_sys_group_description_removed_you))
        broadcastGroup(groupId, before = before, touch = true)
    }

    /**
     * „Nur Admins senden“ ein- bzw. ausschalten (nur Admins, Format 2). In der Ankündigungsgruppe einer Community bleibt es immer
     * an ([MeshCommunities.isAnnouncement]). Einschalten schaltet im selben Stand auch Gruppenanrufe aus (wer nur liest, ruft
     * nicht die ganze Gruppe an) – der Admin kann sie danach wieder einschalten; Ausschalten lässt sie, wie sie sind.
     */
    suspend fun setAnnounce(groupId: String, announce: Boolean) {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return
        if (conv.announce == announce || !isAdmin(groupId)) return
        if (!announce && communities?.isAnnouncement(groupId) == true) return
        val before = groupSyncState(groupId)
        conversations.upsert(conv.copy(announce = announce, callsOff = conv.callsOff || announce, groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, Strings.get(if (announce) R.string.data_sys_group_announce_on_you else R.string.data_sys_group_announce_off_you))
        if (announce && !conv.callsOff) addSystemMessage(groupId, Strings.get(R.string.data_sys_group_calls_off_you))
        broadcastGroup(groupId, before = before, touch = true)
    }

    /**
     * Gruppenanrufe ein- bzw. ausschalten (nur Admins, Format 3). Aus = niemand startet in der Gruppe einen Gruppenanruf, auch
     * Admins nicht; eingehende klingeln nicht (call.CallManager). Laufende Anrufe bleiben.
     */
    suspend fun setGroupCalls(groupId: String, allowed: Boolean) {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return
        if (conv.callsOff == !allowed || !isAdmin(groupId)) return
        val before = groupSyncState(groupId)
        conversations.upsert(conv.copy(callsOff = !allowed, groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, Strings.get(if (allowed) R.string.data_sys_group_calls_on_you else R.string.data_sys_group_calls_off_you))
        broadcastGroup(groupId, before = before, touch = true)
    }

    /**
     * Community der Gruppe setzen bzw. lösen (null) – als Admin der Gruppe, nur signierte Gruppen (MeshCommunities.link/unlink).
     * Liefert false, wenn es nicht geht.
     */
    suspend fun setGroupCommunity(groupId: String, communityId: String?): Boolean {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.active && it.selfKey == null } ?: return false
        if (!GroupStateCodec.isSignedId(groupId) || !isAdmin(groupId)) return false
        if (conv.parentId == communityId) return true
        val before = groupSyncState(groupId)
        conversations.upsert(conv.copy(parentId = communityId, groupVersion = nextVersion(conv)))
        broadcastGroup(groupId, before = before, touch = true)
        return true
    }

    suspend fun renameGroup(groupId: String, name: String) {
        val conv = conversations.get(groupId) ?: return
        val trimmed = name.trim().take(MAX_NAME)
        if (trimmed.isEmpty() || !isAdmin(groupId)) return
        val before = groupSyncState(groupId)
        conversations.upsert(conv.copy(title = trimmed, groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, Strings.get(R.string.data_sys_group_renamed_you, trimmed))
        broadcastGroup(groupId, before = before, touch = true)
    }

    suspend fun addMembers(groupId: String, keys: List<String>) {
        val conv = conversations.get(groupId) ?: return
        val admin = isAdmin(groupId)
        if (!admin && !isModerator(groupId)) return
        val existing = groups.members(groupId).map { it.memberKey }.toSet()
        // Ankündigungsgruppe einer MeshUp-Community: höchstens CommunityRules.MAX_MEMBERS (Fan-out je Ankündigung).
        val room = if (communities?.isAnnouncement(groupId) == true) (eu.threedns.meshup.groups.CommunityRules.MAX_MEMBERS - existing.size).coerceAtLeast(0) else Int.MAX_VALUE
        val added = keys.distinct().filter { it !in existing && !identities.isMine(it) && NetIds.isKey(it) }.take(room)
        if (added.isEmpty()) return
        if (!admin) {
            // Moderatoren: Gesperrte nehmen sie nur zusammen mit dem Entsperren auf.
            val banned = groups.bans(groupId).map { it.memberKey }.toSet()
            moderate(groupId, add = added, unban = added.filter { it in banned })
            return
        }
        val before = groupSyncState(groupId)
        groups.upsertAll(added.map { GroupMemberEntity(groupId, it, contacts.get(it)?.displayName() ?: "", false) })
        added.forEach { groups.deleteBan(groupId, it) }
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, Strings.get(R.string.data_sys_members_added_you, added.map { displayName(it) }.joinToString()))
        broadcastGroup(groupId, imagesFor = added, before = before, touch = true)
    }

    /** Gruppenbild und -banner ändern (nur Admins). */
    suspend fun updateGroupImages(groupId: String, avatar: ImageEdit, banner: ImageEdit) {
        var conv = conversations.get(groupId) ?: return
        if (conv.type != ConversationType.GROUP || !conv.active || !isAdmin(groupId)) return
        val before = groupSyncState(groupId)
        withContext(Dispatchers.IO) {
            when (avatar) {
                ImageEdit.Keep -> Unit
                ImageEdit.Remove -> {
                    media.deleteAvatar(groupId)
                    conv = conv.copy(avatarPath = null, avatarHash = null)
                }
                is ImageEdit.Set -> {
                    val (path, hash) = media.saveAvatar(groupId, media.encodeAvatar(avatar.bitmap))
                    conv = conv.copy(avatarPath = path, avatarHash = hash)
                }
            }
            when (banner) {
                ImageEdit.Keep -> Unit
                ImageEdit.Remove -> {
                    media.deleteBanner(groupId)
                    conv = conv.copy(bannerPath = null, bannerHash = null)
                }
                is ImageEdit.Set -> {
                    val (path, hash) = media.saveBanner(groupId, media.encodeBanner(banner.bitmap))
                    conv = conv.copy(bannerPath = path, bannerHash = hash)
                }
            }
        }
        // Das Kodieren der Bilder dauert: Was inzwischen nur hier geschah (neue Nachricht, Zähler, Entwurf), bleibt ([withLocalStateOf]).
        db.withWriteTransaction { conversations.upsert(conv.copy(groupVersion = nextVersion(conv)).withLocalStateOf(conversations.get(groupId))) }
        if (avatar !is ImageEdit.Keep) {
            addSystemMessage(
                groupId,
                Strings.get(if (conv.avatarHash != null) R.string.data_sys_group_icon_changed_you else R.string.data_sys_group_icon_removed_you),
            )
        }
        broadcastGroup(groupId, imagesChanged = true, before = before, touch = true)
    }

    /** Entfernen („Kick"): Über den Einladungslink kann die Person wieder beitreten. */
    suspend fun removeMember(groupId: String, key: String) {
        val conv = conversations.get(groupId) ?: return
        if (identities.isMine(key)) return
        // Moderatoren: eigene, signierte Aktion statt eines Gruppenstands (nur normale Mitglieder).
        if (!isAdmin(groupId)) {
            moderate(groupId, remove = listOf(key))
            return
        }
        val before = groupSyncState(groupId)
        val name = memberName(groupId, key)
        groups.delete(groupId, key)
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, Strings.get(R.string.data_sys_member_removed_you, name))
        // Der Entfernte bekommt den neuen Stand auch, damit er Bescheid weiß.
        broadcastGroup(groupId, extraRecipients = listOf(key), before = before, touch = true)
    }

    /** Sperren („Ban"): entfernen und Beitrittsanfragen dauerhaft ablehnen. */
    suspend fun banMember(groupId: String, key: String) {
        val conv = conversations.get(groupId) ?: return
        if (identities.isMine(key)) return
        if (!isAdmin(groupId)) {
            moderate(groupId, ban = listOf(key))
            return
        }
        val before = groupSyncState(groupId)
        val name = memberName(groupId, key)
        val wasMember = groups.members(groupId).any { it.memberKey == key }
        groups.delete(groupId, key)
        groups.upsertBans(listOf(GroupBanEntity(groupId, key, name, System.currentTimeMillis())))
        // Wer den Link kennt, könnte mit einem frischen Pseudonym wiederkommen — Link daher immer erneuern.
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv), inviteSecret = Crypto.randomBytes(16).toHex()))
        addSystemMessage(groupId, Strings.get(if (wasMember) R.string.data_sys_member_removed_banned_you else R.string.data_sys_member_banned_you, name))
        broadcastGroup(groupId, extraRecipients = if (wasMember) listOf(key) else emptyList(), before = before, touch = true)
    }

    suspend fun unbanMember(groupId: String, key: String) {
        val conv = conversations.get(groupId) ?: return
        if (!isAdmin(groupId)) {
            moderate(groupId, unban = listOf(key))
            return
        }
        val ban = groups.bans(groupId).firstOrNull { it.memberKey == key } ?: return
        val before = groupSyncState(groupId)
        groups.deleteBan(groupId, key)
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, Strings.get(R.string.data_sys_member_unbanned_you, ban.name.ifBlank { fallbackName(key) }))
        broadcastGroup(groupId, before = before, touch = true)
    }

    private suspend fun memberName(groupId: String, key: String): String =
        groups.members(groupId).firstOrNull { it.memberKey == key }?.name?.takeIf { it.isNotBlank() }
            ?: contacts.get(key)?.displayName() ?: fallbackName(key)

    suspend fun setAdmin(groupId: String, key: String, admin: Boolean) {
        val conv = conversations.get(groupId) ?: return
        if (!isAdmin(groupId)) return
        val member = groups.members(groupId).firstOrNull { it.memberKey == key } ?: return
        val before = groupSyncState(groupId)
        // Format 4: Admins sind keine Moderatoren (wer Admin wird, verliert die Rolle; zurückgestuft ist er normales Mitglied).
        groups.upsertAll(listOf(member.copy(admin = admin, moderator = false)))
        conversations.upsert(
            conv.copy(
                groupVersion = nextVersion(conv),
                // Neue Admins brauchen den Einladungslink — und den gibt es erst, wenn jemand ihn erzeugt hat.
                inviteSecret = conv.inviteSecret ?: Crypto.randomBytes(16).toHex(),
            ),
        )
        broadcastGroup(groupId, before = before, touch = true)
    }

    suspend fun leaveGroup(groupId: String) {
        var conv = conversations.get(groupId) ?: return
        if (!conv.active) return
        val me = selfOf(conv)
        handOverAdmin(conv, me)?.let { conv = it }
        val now = System.currentTimeMillis()
        val sender = senderOf(conv) ?: return
        // An die übrigen Mitglieder – und an die eigenen anderen Geräte, die die Gruppe dann ebenfalls verlassen.
        val ids = sealToChat(conv, Payload.GroupLeave(groupId, now), sender)
        // In einem Zug, und mit dem, was seit dem Lesen der Zeile nur hier geschah (das Versiegeln für alle dauert, [withLocalStateOf]).
        db.withWriteTransaction {
            groups.delete(groupId, me)
            conversations.upsert(conv.copy(active = false, inviteSecret = null).withLocalStateOf(conversations.get(groupId)))
        }
        addSystemMessage(groupId, Strings.get(R.string.data_sys_group_left_you))
        outbox.announce(ids)
        // Ankündigungsgruppe verlassen = Community verlassen (MeshCommunities): hier vergessen, wie auf den eigenen Geräten.
        if (conv.selfKey == null) communities?.ownLeft(groupId)
    }

    /**
     * Signierte Gruppe, der letzte Admin ([me]) geht: vorher alle übrigen Mitglieder zu Admins machen – signiert, mit Ernennung.
     * Die Mitglieder machen das bei einem Weggang ohne Admin zwar auch selbst (IncomingHandler.onGroupLeave), doch ohne
     * Ernennung nähmen Neulinge ihre Stände nicht an. Liefert die Gruppe danach (null = nichts geändert).
     */
    private suspend fun handOverAdmin(conv: ConversationEntity, me: String): ConversationEntity? {
        if (!GroupStateCodec.isSignedId(conv.id)) return null
        // Nur Admins senden (Ankündigungen): nie alle zu Admins – den Nachfolger bestimmt MeshCommunities.leave.
        if (conv.announce) return null
        val members = groups.members(conv.id)
        val others = members.filter { it.memberKey != me }
        if (others.isEmpty() || others.any { it.admin } || members.none { it.memberKey == me && it.admin }) return null
        val before = groupSyncState(conv.id)
        groups.upsertAll(others.map { it.copy(admin = true) })
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv), inviteSecret = conv.inviteSecret ?: Crypto.randomBytes(16).toHex()))
        broadcastGroup(conv.id, before = before, touch = true)
        return conversations.get(conv.id)
    }

    /** Gruppen, in denen man selbst (Hauptidentität) Admin ist – nach Namen. */
    suspend fun adminGroupList(): List<ConversationEntity> = conversations.adminGroups(myKey)

    suspend fun isAdmin(groupId: String): Boolean {
        val conv = conversations.get(groupId) ?: return false
        val me = selfOf(conv)
        return groups.members(groupId).any { it.memberKey == me && it.admin }
    }

    /**
     * Ist die eigene Identität Moderator der MeshUp-Gruppe [groupId] (Format 4, docs/gruppen-moderatoren.md)? Nur in Gruppen
     * mit signierter ID – nur dort gelten Moderations-Aktionen.
     */
    suspend fun isModerator(groupId: String): Boolean {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP } ?: return false
        if (!GroupStateCodec.isSignedId(groupId)) return false
        val me = selfOf(conv)
        return groups.members(groupId).any { it.memberKey == me && it.moderator && !it.admin }
    }

    /** Admin oder Moderator: darf normale Mitglieder entfernen, sperren, aufnehmen und fremde Nachrichten für alle löschen. */
    suspend fun canModerate(groupId: String): Boolean = isAdmin(groupId) || isModerator(groupId)

    /**
     * Mitglied [key] zum Moderator machen bzw. als Moderator entfernen (nur Admins, nur in Gruppen mit signierter ID; Admins
     * und die eigene Identität nicht). Moderatoren bekommen das Einladungsgeheimnis mit – es entsteht hier, falls es fehlt.
     */
    suspend fun setModerator(groupId: String, key: String, on: Boolean) {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return
        if (!GroupStateCodec.isSignedId(groupId) || !isAdmin(groupId) || identities.isMine(key)) return
        val member = groups.members(groupId).firstOrNull { it.memberKey == key && !it.admin } ?: return
        if (member.moderator == on) return
        val before = groupSyncState(groupId)
        groups.upsertAll(listOf(member.copy(moderator = on)))
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv), inviteSecret = conv.inviteSecret ?: Crypto.randomBytes(16).toHex()))
        val name = memberName(groupId, key)
        addSystemMessage(groupId, Strings.get(if (on) R.string.data_sys_moderator_on_you else R.string.data_sys_moderator_off_you, name))
        broadcastGroup(groupId, before = before, touch = true)
    }

    /**
     * Moderations-Aktion als Moderator (docs/gruppen-moderatoren.md, groups.GroupModRules): signieren, hier übernehmen, an alle
     * Mitglieder schicken – Entfernte bekommen sie auch, neue Mitglieder dazu den zuletzt angenommenen Admin-Stand (samt
     * Bildern), Moderatoren das Einladungsgeheimnis. Die eigenen anderen Geräte bekommen den neuen Stand. false = nicht erlaubt.
     */
    private suspend fun moderate(
        groupId: String,
        remove: List<String> = emptyList(),
        ban: List<String> = emptyList(),
        unban: List<String> = emptyList(),
        add: List<String> = emptyList(),
        /** Namen der Aufgenommenen (sonst laut Kontakt) und wer davon anonym beitritt (Beitrittsanfrage per Link). */
        names: Map<String, String> = emptyMap(),
        anonymous: Set<String> = emptySet(),
    ): Boolean {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return false
        if (!isModerator(groupId)) return false
        val keys = senderOf(conv) ?: return false
        val self = selfOf(conv)
        val members = groups.members(groupId)
        val bans = groups.bans(groupId)
        val known = eu.threedns.meshup.groups.GroupModRules.Known(
            version = conv.groupVersion,
            members = members.map { it.memberKey }.toSet(),
            admins = members.filter { it.admin }.map { it.memberKey }.toSet(),
            moderators = members.filter { it.moderator && !it.admin }.map { it.memberKey }.toSet(),
            banned = bans.map { it.memberKey }.toSet(),
        )
        val trust = groupTrust(groupId)
        val base = trust?.adminState?.let { runCatching { Codec.decodePayload(it) as? Payload.GroupUpdate }.getOrNull() }?.takeIf { it.groupId == groupId }
        val nodes = peerNodes.forKeys(add)
        val unsigned = Payload.GroupModeration(
            groupId = groupId,
            base = base?.version ?: conv.groupVersion,
            version = nextVersion(conv),
            remove = remove.distinct().map { it.hexToBytes() },
            ban = ban.distinct().map { GroupMember(it.hexToBytes(), memberName(groupId, it)) },
            unban = unban.distinct().map { it.hexToBytes() },
            // Anonyme ohne Nodes (sie könnten sie verraten).
            add = add.distinct().map { GroupMember(it.hexToBytes(), names[it] ?: contacts.get(it)?.displayName() ?: "", if (it in anonymous) emptyList() else nodes[it].orEmpty()) },
            anonymous = anonymous.filter { it in add }.map { it.hexToBytes() },
            by = self.hexToBytes(),
            sig = ByteArray(0),
        )
        eu.threedns.meshup.groups.GroupModRules.problem(unsigned, known)?.let {
            android.util.Log.w("ChatRepository", "Moderation in ${groupId.take(8)} nicht erlaubt: $it")
            return false
        }
        val deviceList = if (keys.publicKey.contentEquals(unsigned.by)) null else devices?.own?.signed
        val m = withContext(Dispatchers.Default) { GroupAuth.signModeration(unsigned, keys, deviceList) } ?: return false
        val changes = eu.threedns.meshup.groups.GroupModRules.changesOf(m, known)
        // Hier übernehmen – wie bei einem Admin mit „Du hast …“.
        val before = groupSyncState(groupId)
        val now = System.currentTimeMillis()
        db.withWriteTransaction {
            changes.removed.forEach { groups.delete(groupId, it) }
            if (changes.banned.isNotEmpty()) groups.upsertBans(changes.banned.map { (k, n) -> GroupBanEntity(groupId, k, n, now) })
            changes.unbanned.forEach { groups.deleteBan(groupId, it) }
            if (changes.added.isNotEmpty()) groups.upsertAll(changes.added.map { (k, a) -> GroupMemberEntity(groupId, k, a.name, false, anonymous = k in changes.anonymous) })
            // Was seit dem Lesen der Zeile nur hier geschah (das Signieren dauert), bleibt ([withLocalStateOf]).
            conversations.upsert(conv.copy(groupVersion = m.version).withLocalStateOf(conversations.get(groupId)))
        }
        val names = members.associate { it.memberKey to it.name.ifBlank { null } } + bans.associate { it.memberKey to it.name.ifBlank { null } }
        suspend fun nameOf(k: String) = names[k] ?: displayName(k)
        val removedOnly = changes.removed - changes.banned.keys
        if (removedOnly.isNotEmpty()) addSystemMessage(groupId, Strings.get(R.string.data_sys_member_removed_you, removedOnly.map { nameOf(it) }.joinToString()))
        changes.banned.keys.forEach { k ->
            addSystemMessage(groupId, Strings.get(if (k in known.members) R.string.data_sys_member_removed_banned_you else R.string.data_sys_member_banned_you, nameOf(k)))
        }
        changes.unbanned.forEach { addSystemMessage(groupId, Strings.get(R.string.data_sys_member_unbanned_you, nameOf(it))) }
        if (changes.added.isNotEmpty()) addSystemMessage(groupId, Strings.get(R.string.data_sys_members_added_you, changes.added.keys.map { displayName(it) }.joinToString()))
        // Senden: an alle, die vorher Mitglied waren (auch die Entfernten), und die Neuen.
        val moderatorKeys = known.moderators
        val avatarBytes = media.read(conv.avatarPath)
        val bannerBytes = media.read(conv.bannerPath)
        val all = mutableListOf<String>()
        (known.members + changes.added.keys).filter { !identities.isMine(it) }.forEach { r ->
            var p = m
            if (r in changes.added) {
                // Neue kennen die Gruppe nicht: Stand eines Admins (Kette bis zum Gründer) mit den Bildern; ohne ihn wirkt die
                // Aufnahme bei ihnen erst, wenn ein Admin-Gerät den nächsten Stand setzt.
                base?.let { b ->
                    val withImages = b.copy(
                        avatar = avatarBytes.takeIf { b.avatarHash != null && conv.avatarHash == b.avatarHash.toHex() },
                        banner = bannerBytes.takeIf { b.bannerHash != null && conv.bannerHash == b.bannerHash.toHex() },
                    )
                    p = listOf(p.copy(state = withImages), p.copy(state = b)).firstOrNull { PayloadBudget.fits(it) } ?: p.copy(state = b)
                }
                changes.added[r]?.let { a -> if (a.name.isNotBlank() && r !in changes.anonymous) ensureContact(r, a.name) }
            }
            if (r in moderatorKeys) conv.inviteSecret?.let { p = p.copy(invite = it.hexToBytes()) }
            all += outbox.sealWithProfile(r, p, sender = keys).all
        }
        outbox.announce(all)
        if (conv.selfKey == null) syncGroupToOwnDevices(groupId, before)
        android.util.Log.i("ChatRepository", "Moderation in ${groupId.take(8)}: -${changes.removed.size} +${changes.added.size} Sperren ${changes.banned.size}/${changes.unbanned.size}")
        return true
    }

    /**
     * Beitrittsanfrage per Link, die ein Moderator annimmt (IncomingHandler.decideJoin): aufnehmen als Moderations-Aktion –
     * der Neue bekommt den Admin-Stand beigelegt. false = nicht möglich (etwa ohne gemerkten Admin-Stand).
     */
    suspend fun acceptJoinAsModerator(groupId: String, key: String, name: String, anonymous: Boolean): Boolean {
        val banned = groups.bans(groupId).any { it.memberKey == key }
        if (banned) return false
        if (groupTrust(groupId)?.adminState == null) return false
        return moderate(groupId, add = listOf(key), names = mapOf(key to name), anonymous = if (anonymous) setOf(key) else emptySet())
    }

    /**
     * Admin-Gerät nach einer angenommenen Moderations-Aktion (IncomingHandler): neuer, admin-signierter Stand mit dem Ergebnis –
     * die Kette für neue Mitglieder bleibt so intakt, und ältere Versionen (kennen keine Moderation) holen auf. Nach Sperren
     * gibt es wie beim Admin selbst ein neues Einladungsgeheimnis. Nur, wenn seitdem kein neuerer Stand kam ([version]).
     */
    suspend fun republishModerated(groupId: String, version: Long, removed: Collection<String>, added: Collection<String>, renewInvite: Boolean) {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return
        if (conv.groupVersion != version || !isAdmin(groupId)) return
        val before = groupSyncState(groupId)
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv), inviteSecret = if (renewInvite) Crypto.randomBytes(16).toHex() else conv.inviteSecret))
        broadcastGroup(groupId, extraRecipients = removed.toList(), imagesFor = added, before = before, touch = true)
    }

    /**
     * Einladungslink — für Admins und (Format 4) Moderatoren: Der Link nennt den, der ihn teilt; er nimmt die Anfragen an.
     * Ein Moderator erzeugt kein neues Geheimnis (das ist Sache der Admins) – ohne bekanntes gibt es keinen Link.
     */
    suspend fun invite(groupId: String): GroupInvite? {
        val conv = conversations.get(groupId) ?: return null
        if (!conv.active) return null
        if (!isAdmin(groupId)) {
            if (!isModerator(groupId)) return null
            val secret = conv.inviteSecret ?: return null
            return GroupInvite(groupId, secret, selfOf(conv), conv.title ?: Strings.get(R.string.data_group))
        }
        val secret = conv.inviteSecret ?: Crypto.randomBytes(16).toHex().also {
            val before = groupSyncState(groupId)
            val p = conv.selfKey
            if (p != null && pseudonyms?.hasOtherDevices(p) == true) {
                // Pseudonym auf mehreren eigenen Geräten (Phase 7): Alle brauchen dasselbe Geheimnis, sonst wiese eines die
                // Anfragen über den Link des anderen ab – neuer Stand für alle.
                conversations.upsert(conv.copy(inviteSecret = it, groupVersion = nextVersion(conv)))
                broadcastGroup(groupId)
            } else {
                conversations.upsert(conv.copy(inviteSecret = it))
                // Mehrgeräte Phase 7: Die eigenen anderen Geräte brauchen dasselbe Geheimnis (Uhr am Einladungslink).
                if (p == null) syncGroupToOwnDevices(groupId, before)
            }
        }
        return GroupInvite(groupId, secret, selfOf(conv), conv.title ?: Strings.get(R.string.data_group))
    }

    /** Neuer Link — der alte gilt danach nicht mehr. */
    suspend fun resetInvite(groupId: String) {
        val conv = conversations.get(groupId) ?: return
        if (!isAdmin(groupId)) return
        val before = groupSyncState(groupId)
        conversations.upsert(conv.copy(inviteSecret = Crypto.randomBytes(16).toHex(), groupVersion = nextVersion(conv)))
        broadcastGroup(groupId, before = before, touch = true)
    }

    /**
     * Beitritt über einen Einladungslink. [anonymous] erzeugt ein Pseudonym nur
     * für diese Gruppe; [name] ist der Name, den die Gruppe sieht.
     */
    /**
     * Steht der Link [invite] im Widerspruch zu einer Gruppe, in der man schon ist? Dieselbe ID, aber der Admin aus dem Link ist
     * dort weder Admin noch Moderator – und die ID ist nicht signiert (alte Gruppen), sodass sich nicht prüfen lässt, welche
     * die echte ist: Entweder ist der Link alt bzw. gebaut, oder die vorhandene Gruppe wurde einem untergeschoben. Das
     * entscheidet der Nutzer ([joinGroup] mit replace), nicht ein Antippen.
     */
    suspend fun joinConflicts(invite: GroupInvite): Boolean {
        if (!GroupInvite.isValidGroupId(invite.groupId)) return false
        val existing = conversations.get(invite.groupId)?.takeIf { it.type == ConversationType.GROUP && it.active && it.groupVersion > 0 } ?: return false
        if (groups.members(existing.id).any { it.memberKey == invite.adminKey && (it.admin || it.moderator) }) return false
        return !(GroupStateCodec.isSignedId(existing.id) && groupTrust(existing.id)?.anchored(existing.id) == true)
    }

    /**
     * Über einen Einladungslink beitreten. Ist man schon in einer Gruppe mit dieser ID, deren Admins den aus dem Link nicht
     * kennen ([joinConflicts]), bleibt es bei der vorhandenen – außer mit [replace]: Dann wird sie verworfen und neu angefragt.
     */
    suspend fun joinGroup(invite: GroupInvite, name: String, anonymous: Boolean, inviteId: String? = null, replace: Boolean = false): String {
        require(GroupInvite.isValidGroupId(invite.groupId)) { "Ungültige Gruppen-ID" }
        val existing = conversations.get(invite.groupId)
        if (existing != null && existing.type != ConversationType.GROUP) error("Konversations-ID-Konflikt")
        if (existing != null && existing.active && existing.groupVersion > 0) {
            // Schon drin — aber nur, wenn es wirklich die Gruppe dieses Links ist (Admin aus dem Link).
            if (groups.members(existing.id).any { it.memberKey == invite.adminKey && (it.admin || it.moderator) }) return existing.id
            // Gruppe mit signierter ID: Die ID bindet den Gründer, ihr Stand hier ist bis zu ihm geprüft – unterschieben lässt sie
            // sich nicht. Ein alter Link (sein Admin ist abgesetzt oder gegangen) bzw. ein gebauter Link mit fremdem „Admin“ würfe
            // einen sonst aus der eigenen Gruppe: Mitglieder und Vertrauensdaten weg, und den nächsten Stand der echten Admins
            // lehnte der Platzhalter ab („nicht der Admin aus dem Link“).
            if (GroupStateCodec.isSignedId(existing.id) && groupTrust(existing.id)?.anchored(existing.id) == true) return existing.id
            // Unsignierte ID (alte Gruppen): Ob der Link alt bzw. gebaut ist oder die vorhandene Gruppe untergeschoben wurde, lässt
            // sich nicht prüfen. Ohne ausdrückliche Entscheidung ([replace], Rückfrage im Beitritts-Dialog) bleibt, was da ist –
            // ein Antippen wirft niemanden mehr aus seiner Gruppe.
            if (!replace) return existing.id
            groups.deleteAll(existing.id)
            groups.deleteTrust(existing.id)
        }
        val shownName = name.trim().take(MAX_NAME).ifBlank { settings.profile.value.name }
        val sender = if (anonymous) identities.createPseudonym(shownName, invite.groupId) else identities.main
        val selfKey = sender.publicKey.toHex().takeIf { anonymous }
        val now = System.currentTimeMillis()
        conversations.upsert(
            (existing ?: ConversationEntity(
                id = invite.groupId,
                type = ConversationType.GROUP,
                createdAt = now,
                lastActivity = now,
            )).copy(
                title = invite.name.ifBlank { Strings.get(R.string.data_group) },
                groupVersion = 0,
                active = false,
                selfKey = selfKey,
                // Nur dieser Admin darf den ersten Gruppenstand liefern (sonst könnte jeder die Gruppe kapern).
                peerKey = invite.adminKey,
            ),
        )
        addSystemMessage(
            invite.groupId,
            if (anonymous) Strings.get(R.string.data_sys_join_requested_anonymous, shownName) else Strings.get(R.string.data_sys_join_requested),
        )
        // [inviteId]: angenommene Einladung in eine Community (data.CommunityInvites) – der Einladende nimmt damit auch nach
        // „Link zurücksetzen“ auf.
        val request = Payload.JoinRequest(invite.groupId, invite.secret.hexToBytes(), shownName, anonymous, invite = inviteId?.takeIf { !anonymous })
        val (_, ids) = outbox.sealWithProfile(invite.adminKey, request, sender = sender)
        outbox.announce(ids)
        return invite.groupId
    }

    private fun nextVersion(conv: ConversationEntity) = maxOf(System.currentTimeMillis(), conv.groupVersion + 1)

    /**
     * Gruppenstand an alle Mitglieder. Gruppenbilder gehen nur mit, wenn sie sich geändert haben
     * ([imagesChanged]) oder an neue Mitglieder ([imagesFor]) — sonst nur ihr Hash.
     *
     * Mehrgeräte Phase 7: An die eigenen anderen Geräte geht der Stand als Payload.OwnGroup mit den Uhren je Eintrag; [touch]
     * = eine Admin-Aktion hier – was sich gegenüber [before] (null = neue Gruppe) geändert hat, bekommt eine neue Uhr.
     * [joined] = über den Einladungslink aufgenommen (die Beitrittsanfrage ist damit für alle eigenen Geräte entschieden).
     * In einer anonymen Gruppe geht der Stand stattdessen an die anderen Geräte mit dem Pseudonym.
     */
    suspend fun broadcastGroup(
        groupId: String,
        extraRecipients: List<String> = emptyList(),
        imagesFor: Collection<String> = emptyList(),
        imagesChanged: Boolean = false,
        before: GroupSync.State? = null,
        touch: Boolean = false,
        joined: List<String> = emptyList(),
    ) {
        val conv = conversations.get(groupId) ?: return
        val members = groups.members(groupId)
        val base = signGroupState(conv, groupUpdateOf(conv, members, groups.bans(groupId), memberNodes(members)))
        val adminKeys = members.filter { it.admin }.map { it.memberKey }.toSet()
        // Moderatoren nehmen Beitrittsanfragen per Link an – sie bekommen das Einladungsgeheimnis wie Admins.
        val inviteKeys = adminKeys + members.filter { it.moderator }.map { it.memberKey }
        val avatarBytes = media.read(conv.avatarPath)
        val bannerBytes = media.read(conv.bannerPath)
        val sender = senderOf(conv) ?: return
        // MeshUp-Communitys: Neue Mitglieder bekommen den Stand der Community beigelegt (so kennen sie sie gleich).
        val community = if (imagesFor.isNotEmpty() && conv.parentId != null && conv.selfKey == null) communities?.attachmentFor(conv) else null
        val all = mutableListOf<String>()
        (members.map { it.memberKey } + extraRecipients).distinct().filter { !identities.isMine(it) }.forEach { r ->
            val member = members.firstOrNull { it.memberKey == r }
            if (member?.anonymous != true) ensureContact(r, member?.name ?: "")
            var update = base
            if (r in inviteKeys) conv.inviteSecret?.let { update = update.copy(invite = it.hexToBytes()) }
            if (imagesChanged || r in imagesFor) update = update.copy(avatar = avatarBytes, banner = bannerBytes)
            if (community != null && r in imagesFor) {
                // Passt der Stand samt Bildern nicht mehr in einen Umschlag: erst ohne Bild der Community, dann ganz ohne.
                update = listOf(update.copy(community = community), update.copy(community = community.copy(avatar = null)))
                    .firstOrNull { PayloadBudget.fits(it) } ?: update
            }
            // Derselbe Stand an viele: für die Sammel-Ablage merken (mesh.FanStore) – Admins (Einladungsgeheimnis) und neue
            // Mitglieder (Bilder) bekommen ihren eigenen.
            all += outbox.sealWithProfile(r, update, sender = sender, fan = members.size > 2).all
        }
        // Die eigenen anderen Geräte sind als dasselbe Konto (bzw. Pseudonym) Mitglied – sie bekommen den Stand wie ein
        // Admin (mit Einladungsgeheimnis), neue Bilder mit.
        var own = base
        if (selfOf(conv) in inviteKeys) conv.inviteSecret?.let { own = own.copy(invite = it.hexToBytes()) }
        if (imagesChanged) own = own.copy(avatar = avatarBytes, banner = bannerBytes)
        val p = conv.selfKey
        if (p == null) {
            all += syncGroupState(conv, own, before, touch, joined)
        } else {
            pseudonyms?.mirror(p, groupId, own)
        }
        outbox.announce(all)
        // Eigene Admin-Aktion in einer Gruppe einer Community: Community-Stand nachziehen (MeshCommunities.groupChanged).
        if (touch && conv.parentId != null && p == null) runCatching { communities?.groupChanged(groupId) }
            .onFailure { android.util.Log.w("ChatRepository", "Community zu Gruppe ${groupId.take(8)} nicht nachgezogen", it) }
    }

    /**
     * Vollständiger Gruppenstand ohne Einladungsgeheimnis und ohne Bild-Bytes (nur ihr Hash). [nodes] = bekannte Mesh-Nodes der
     * Mitglieder ([memberNodes]) – damit sie einander auch ohne gemeinsamen Node erreichen.
     */
    private fun groupUpdateOf(
        conv: ConversationEntity,
        members: List<GroupMemberEntity>,
        bans: List<GroupBanEntity>,
        nodes: Map<String, List<String>> = emptyMap(),
    ) = Payload.GroupUpdate(
        groupId = conv.id,
        name = conv.title ?: "",
        members = members.map { GroupMember(it.memberKey.hexToBytes(), it.name, nodes[it.memberKey].orEmpty()) },
        admins = members.filter { it.admin }.map { it.memberKey.hexToBytes() },
        version = conv.groupVersion,
        anonymous = members.filter { it.anonymous }.map { it.memberKey.hexToBytes() },
        banned = bans.map { GroupMember(it.memberKey.hexToBytes(), it.name) },
        avatarHash = conv.avatarHash?.hexToBytes(),
        bannerHash = conv.bannerHash?.hexToBytes(),
        pinAdminsOnly = conv.pinAdminsOnly,
        // Format 2: immer mit „nur Admins senden“ (so erkennen Empfänger eine neue Version); Community nur bei signierten Gruppen.
        description = conv.description,
        announce = conv.announce,
        communityId = conv.parentId?.takeIf { GroupStateCodec.isSignedId(conv.id) },
        // Format 3: immer mit „Gruppenanrufe“.
        calls = !conv.callsOff,
        // Format 4: immer mit den Moderatoren (auch leer) – keine Admins.
        moderators = members.filter { it.moderator && !it.admin }.map { it.memberKey.hexToBytes() },
    )

    /**
     * Admin-signierter Stand [u] zum Merken (GroupTrust.adminState) – ohne Bilder, Geheimnis und beigelegte Community; ein
     * Moderator legt ihn neuen Mitgliedern bei (Payload.GroupModeration.state).
     */
    fun adminStateOf(u: Payload.GroupUpdate): ByteArray? =
        u.takeIf { it.auth?.sig != null }?.let { runCatching { Codec.encodePayload(it.copy(invite = null, avatar = null, banner = null, community = null)) }.getOrNull() }

    /** Vertrauensdaten der Gruppe [groupId] (groups.GroupTrust); null = keine gespeichert. */
    suspend fun groupTrust(groupId: String): GroupTrust? = GroupTrust.decode(groups.trust(groupId)?.data)

    suspend fun saveGroupTrust(groupId: String, trust: GroupTrust) {
        groups.upsertTrust(GroupTrustEntity(groupId, trust.encode(), System.currentTimeMillis()))
    }

    /** Hier als widerrufen bekannter Geräteschlüssel (Mehrgeräte) – zählt beim Prüfen signierter Gruppenstände nicht. */
    fun isRevokedDevice(key: String): Boolean = devices?.isRevokedDevice(key) == true

    /**
     * Gruppe mit signierter ID (groups.GroupAuth): Stand [u] als eigene Identität signieren – auf einem Zweitgerät mit dem
     * Geräteschlüssel und der eigenen Geräteliste, als Pseudonym mit dessen Schlüssel –, samt Ernennungen für alle Admins;
     * neue merkt sich das Gerät. Ist die eigene Identität dort kein Admin, nur die Vertrauensdaten ohne Signatur (für die
     * eigenen Geräte; Mitglieder lehnen das ab). Ältere Gruppen: unverändert.
     */
    private suspend fun signGroupState(conv: ConversationEntity, u: Payload.GroupUpdate): Payload.GroupUpdate {
        if (!GroupStateCodec.isSignedId(conv.id)) return u
        val trust = groupTrust(conv.id)?.takeIf { it.anchored(conv.id) }
        val founder = trust?.founder
        val nonce = trust?.nonce
        if (trust == null || founder == null || nonce == null) {
            android.util.Log.w("ChatRepository", "Gruppe ${conv.id.take(8)} ohne Gründer – Stand bleibt unsigniert")
            return u
        }
        val keys = senderOf(conv) ?: return u.copy(auth = trust.info())
        val self = selfOf(conv)
        val by = self.hexToBytes()
        val deviceList = if (keys.publicKey.contentEquals(by)) null else devices?.own?.signed
        val signed = withContext(Dispatchers.Default) {
            GroupAuth.sign(u, founder, nonce, GroupAuth.Signer(by, keys, deviceList), trust.certs, trust.lists, ::isRevokedDevice)
        }
        if (signed == null) {
            if (u.admins.any { it.contentEquals(by) }) android.util.Log.w("ChatRepository", "Gruppe ${conv.id.take(8)}: Stand nicht signiert (Geräteliste fehlt)")
            return u.copy(auth = trust.info())
        }
        if (signed.unchained.isNotEmpty()) {
            android.util.Log.w("ChatRepository", "Gruppe ${conv.id.take(8)}: ${signed.unchained.size} Admins ohne Ernennung bis zum Gründer")
        }
        val admins = u.admins.map { it.toHex() }.toSet()
        // Gruppe einer Community: der eigene Stand ist auch der Nachweis für Beitrittsanfragen über die Community.
        val state = if (u.communityId != null) Codec.encodePayload(eu.threedns.meshup.groups.CommunityRules.proofOf(signed.update)) else trust.state
        saveGroupTrust(conv.id, trust.copy(certs = signed.certs, lists = signed.lists, lastBy = self, state = state, adminState = adminStateOf(signed.update)).pruned(admins))
        return signed.update
    }

    /**
     * Mesh-Nodes der (nicht anonymen) Mitglieder für den Gruppenstand: die eigene Identität mit den eigenen Nodes, die anderen
     * mit dem, was wir von ihnen wissen. Anonyme bekommen nie welche – die Nodes könnten sie verraten.
     */
    private suspend fun memberNodes(members: List<GroupMemberEntity>): Map<String, List<String>> {
        val named = members.filter { !it.anonymous }
        val known = peerNodes.forKeys(named.map { it.memberKey }.filter { !identities.isMine(it) })
        val own = eu.threedns.meshup.mesh.NodeHints.advertised(settings.settings.value.meshNodesEnabled, settings.settings.value.meshNodes)
        return if (own.isNotEmpty() && named.any { it.memberKey == myKey }) known + (myKey to own) else known
    }

    /**
     * Mehrgeräte Phase 7: vollständiger Gruppenstand für ein anderes eigenes Gerät – mit Einladungsgeheimnis, wenn die eigene
     * Identität Admin ist, und mit den Bildern (für die Übergabe eines Pseudonyms).
     */
    suspend fun groupStateForOwnDevice(groupId: String): Payload.GroupUpdate? {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP } ?: return null
        val members = groups.members(groupId)
        var update = groupUpdateOf(conv, members, groups.bans(groupId))
            .copy(avatar = media.read(conv.avatarPath), banner = media.read(conv.bannerPath), auth = groupTrust(groupId)?.info())
        if (members.any { it.memberKey == selfOf(conv) && (it.admin || it.moderator) }) conv.inviteSecret?.let { update = update.copy(invite = it.hexToBytes()) }
        return update
    }

    /** Mehrgeräte Phase 7: Gruppenstand für den Abgleich (devices.GroupSync); null = keine Gruppe. */
    suspend fun groupSyncState(groupId: String): GroupSync.State? {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP } ?: return null
        return GroupSync.State(
            name = conv.title.orEmpty(),
            avatarHash = conv.avatarHash,
            bannerHash = conv.bannerHash,
            pinAdminsOnly = conv.pinAdminsOnly,
            invite = conv.inviteSecret,
            members = groups.members(groupId).associate { it.memberKey to GroupSync.Member(it.name, it.admin, it.anonymous, it.moderator && !it.admin) },
            bans = groups.bans(groupId).associate { it.memberKey to it.name },
            description = conv.description,
            announce = conv.announce,
            communityId = conv.parentId,
            calls = !conv.callsOff,
        )
    }

    /**
     * Gruppenstand [own] (wie an die Mitglieder, mit Geheimnis) als Payload.OwnGroup an die eigenen anderen Geräte; mit
     * [touch] bekommen die gegenüber [before] geänderten Einträge zuerst eine neue Uhr. Ohne weitere eigene Geräte nichts.
     */
    private suspend fun syncGroupState(
        conv: ConversationEntity,
        own: Payload.GroupUpdate,
        before: GroupSync.State?,
        touch: Boolean,
        joined: List<String> = emptyList(),
        rejected: List<String> = emptyList(),
    ): List<String> {
        val state = ownState?.takeIf { it.hasOthers() } ?: return emptyList()
        if (touch) groupSyncState(conv.id)?.let { state.touchItems(conv.id, GroupSync.changedItems(before, it), atLeast = conv.groupVersion) }
        val clocks = state.itemClocks(conv.id, GroupSync::validItem)
        val payload = Payload.OwnGroup(own, eu.threedns.meshup.devices.ItemMerge.clockList(clocks).take(GroupSync.MAX_CLOCKS), joined, rejected)
        return runCatching { outbox.syncOwn(conv.id, payload) }.getOrDefault(emptyList())
    }

    /**
     * Mehrgeräte Phase 7: Gruppenstand nur an die eigenen anderen Geräte – ohne neue Version, etwa für ein hier erzeugtes
     * Einladungsgeheimnis ([before] = Stand davor) oder eine hier abgelehnte Beitrittsanfrage ([rejected]).
     */
    suspend fun syncGroupToOwnDevices(groupId: String, before: GroupSync.State?, rejected: List<String> = emptyList()) {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.selfKey == null } ?: return
        val members = groups.members(groupId)
        var own = groupUpdateOf(conv, members, groups.bans(groupId)).copy(auth = groupTrust(groupId)?.info())
        if (members.any { it.memberKey == myKey && (it.admin || it.moderator) }) conv.inviteSecret?.let { own = own.copy(invite = it.hexToBytes()) }
        outbox.announce(syncGroupState(conv, own, before, touch = before != null, rejected = rejected))
    }

    /**
     * Mehrgeräte Phase 7: aktueller Gruppenstand nur an [key] (etwa wer schon aufgenommen ist und noch einmal anfragt) –
     * ohne neue Version, ohne Hinweis, an niemanden sonst.
     */
    suspend fun sendGroupStateTo(groupId: String, key: String) {
        val conv = conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.active } ?: return
        val members = groups.members(groupId)
        val member = members.firstOrNull { it.memberKey == key } ?: return
        var update = signGroupState(conv, groupUpdateOf(conv, members, groups.bans(groupId), memberNodes(members)))
            .copy(avatar = media.read(conv.avatarPath), banner = media.read(conv.bannerPath))
        if (member.admin || member.moderator) conv.inviteSecret?.let { update = update.copy(invite = it.hexToBytes()) }
        val sender = senderOf(conv) ?: return
        if (!member.anonymous) ensureContact(key, member.name)
        outbox.announce(outbox.sealWithProfile(key, update, sender = sender).all)
    }

    // ---------------------------------------------------------------- Broadcast-Listen

    /**
     * Neue Broadcast-Liste (siehe [Broadcasts]) mit gespeicherten, nicht blockierten Kontakten aus
     * [keys], höchstens [Broadcasts.MAX_RECIPIENTS]. Ohne [name] heißt sie automatisch „N Empfänger“.
     * Liefert die ID – null, wenn kein Empfänger übrig bleibt.
     */
    suspend fun createBroadcast(keys: List<String>, name: String? = null): String? {
        val recipients = broadcastCandidates(keys)
        if (recipients.isEmpty()) return null
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        db.withWriteTransaction {
            conversations.upsert(
                ConversationEntity(
                    id = id,
                    type = ConversationType.BROADCAST,
                    title = name?.trim()?.take(MAX_NAME)?.ifBlank { null },
                    createdAt = now,
                    lastActivity = now,
                ),
            )
            groups.upsertAll(recipients.map { GroupMemberEntity(id, it.key, it.displayName(), admin = false) })
        }
        addSystemMessage(id, Strings.plural(R.plurals.bc_sys_created, recipients.size, recipients.size))
        // Mehrgeräte Phase 7: die Liste auch auf den anderen eigenen Geräten.
        ownState?.broadcastChanged(id, before = null)
        return id
    }

    /** Liste umbenennen; leer = wieder automatisch „N Empfänger“. */
    suspend fun renameBroadcast(broadcastId: String, name: String) {
        val conv = conversations.get(broadcastId)?.takeIf { it.type == ConversationType.BROADCAST } ?: return
        val title = name.trim().take(MAX_NAME).ifBlank { null }
        if (title == conv.title) return
        val before = broadcastSyncState(broadcastId)
        conversations.upsert(conv.copy(title = title))
        ownState?.broadcastChanged(broadcastId, before)
    }

    /**
     * Empfänger neu festlegen („Empfänger bearbeiten“): Abgewählte fallen weg, neue kommen dazu
     * (nur gespeicherte, nicht blockierte Kontakte, bis [Broadcasts.MAX_RECIPIENTS]). Bisherige
     * Nachrichten bleiben, wie sie sind – wer neu dazukommt, bekommt erst die nächsten.
     */
    suspend fun setBroadcastRecipients(broadcastId: String, keys: List<String>) {
        conversations.get(broadcastId)?.takeIf { it.type == ConversationType.BROADCAST } ?: return
        val current = groups.members(broadcastId)
        val currentKeys = current.mapTo(HashSet()) { it.memberKey }
        val wanted = keys.toSet()
        val removed = current.filter { it.memberKey !in wanted }
        val room = Broadcasts.MAX_RECIPIENTS - (current.size - removed.size)
        val added = broadcastCandidates(keys.filter { it !in currentKeys }).take(room.coerceAtLeast(0))
        if (removed.isEmpty() && added.isEmpty()) return
        val before = broadcastSyncState(broadcastId)
        val removedNames = removed.map { m -> contacts.get(m.memberKey)?.displayName() ?: m.name.ifBlank { fallbackName(m.memberKey) } }
        db.withWriteTransaction {
            removed.forEach { groups.delete(broadcastId, it.memberKey) }
            groups.upsertAll(added.map { GroupMemberEntity(broadcastId, it.key, it.displayName(), admin = false) })
        }
        if (added.isNotEmpty()) addSystemMessage(broadcastId, Strings.get(R.string.bc_sys_added, Broadcasts.recipientLine(added.map { it.displayName() })))
        if (removed.isNotEmpty()) addSystemMessage(broadcastId, Strings.get(R.string.bc_sys_removed, Broadcasts.recipientLine(removedNames)))
        ownState?.broadcastChanged(broadcastId, before)
    }

    /** Mehrgeräte Phase 7: Broadcast-Liste für den Abgleich (devices.BroadcastSync); null = keine Liste. */
    suspend fun broadcastSyncState(broadcastId: String): eu.threedns.meshup.devices.BroadcastSync.State? {
        val conv = conversations.get(broadcastId)?.takeIf { it.type == ConversationType.BROADCAST } ?: return null
        return eu.threedns.meshup.devices.BroadcastSync.State(conv.title.orEmpty(), groups.members(broadcastId).associate { it.memberKey to it.name })
    }

    suspend fun addBroadcastRecipients(broadcastId: String, keys: List<String>) =
        setBroadcastRecipients(broadcastId, groups.members(broadcastId).map { it.memberKey } + keys)

    suspend fun removeBroadcastRecipient(broadcastId: String, key: String) =
        setBroadcastRecipients(broadcastId, groups.members(broadcastId).map { it.memberKey } - key)

    /** Gespeicherte, nicht blockierte Kontakte aus [keys] – in deren Reihenfolge, ohne Doppelte, höchstens [Broadcasts.MAX_RECIPIENTS]. */
    private suspend fun broadcastCandidates(keys: List<String>): List<ContactEntity> {
        val wanted = keys.distinct().filter { !identities.isMine(it) }.take(Broadcasts.MAX_RECIPIENTS)
        if (wanted.isEmpty()) return emptyList()
        val found = contacts.getMany(wanted).filter { it.saved && !it.blocked }.associateBy { it.key }
        return wanted.mapNotNull { found[it] }
    }

    /** Wer eine Rundnachricht dieser Liste bekommt (ohne Blockierte, siehe [Broadcasts.targets]). */
    private suspend fun broadcastTargets(conv: ConversationEntity): List<String> {
        val keys = groups.members(conv.id).map { it.memberKey }
        if (keys.isEmpty()) return emptyList()
        val blocked = contacts.getMany(keys).filter { it.blocked }.mapTo(HashSet()) { it.key }
        return Broadcasts.targets(keys, blocked, identities::isMine)
    }

    /** Für Dateien: vor dem Verschlüsseln prüfen, dass jemand sie bekommt. Leer bei anderen Chats. */
    private suspend fun requireBroadcastTargets(conv: ConversationEntity): List<String> {
        if (conv.type != ConversationType.BROADCAST) return emptyList()
        return broadcastTargets(conv).ifEmpty { throw IllegalStateException(Strings.get(R.string.bc_error_no_recipients)) }
    }

    /**
     * Rundnachricht verteilen: Das Original [master] steht schon in der Liste; jeder aus [targets]
     * bekommt eine Kopie ([Broadcasts.copyOf]) als gewöhnliche Direktnachricht, die auch in seinem
     * Einzelchat steht – mit eigener ID und eigenem Zustellstand. [payload] ist die Nachricht des
     * Originals (einmal gebaut); jede Kopie ändert daran nur ID, Zitat und Selbstlöschen. Bild,
     * Sprachnachricht, Vorschau- und Linkbild teilen sich alle (gelöscht wird erst mit der letzten,
     * siehe [deleteUnreferencedMedia]). Neue Einzelchats bekommen wie beim Chat-Beginn die
     * Standard-Nachrichtendauer. Scheitert eine Kopie, steht nur sie als fehlgeschlagen da.
     */
    private suspend fun distribute(master: MessageEntity, targets: List<String>, payload: Payload.Message) {
        withContext(Dispatchers.IO) {
            // Zitat: die Kopie der zitierten Rundnachricht beim jeweiligen Empfänger.
            val quotes = master.replyToId?.let { Broadcasts.copiesByRecipient(messages.broadcastFamily(it)) }.orEmpty()
            for (r in targets) {
                val direct = conversations.get(startChat(r)) ?: continue
                val copy = Broadcasts.copyOf(master, r, direct.disappearingMs, quotes[r])
                db.withWriteTransaction {
                    messages.insertIgnore(copy)
                    conversations.setLast(direct.id, copy.id, copy.timestamp)
                }
                // Mehrgeräte Phase 7: Die eigenen anderen Geräte erfahren mit der Kopie auch ihr Original in der Liste.
                val ref = eu.threedns.meshup.mesh.protocol.BroadcastRef(master.conversationId, master.id)
                deliver(copy.id, payload.copy(id = copy.id, replyTo = copy.replyToId, expiresInMs = direct.disappearingMs), direct, listOf(r), ref)
            }
        }
        refreshBroadcastStatus(master.id)
    }

    /** Die Kopien einer Rundnachricht in den Einzelchats (leer bei gewöhnlichen Nachrichten). */
    private suspend fun copiesOf(masterId: String): List<MessageEntity> =
        messages.broadcastFamily(masterId).filter { Broadcasts.isCopy(it) }

    /** Nach dem Löschen von Kopien: Sammelstatus und „Geöffnet“ der Originale nach den übrigen richten. */
    private suspend fun refreshBroadcasts(masterIds: Collection<String>) {
        masterIds.distinct().forEach {
            refreshBroadcastStatus(it)
            refreshBroadcastOpened(it)
        }
    }

    /** Mehrgeräte Phase 7: Original [masterId] nach einer von einem anderen eigenen Gerät übernommenen Kopie auffrischen. */
    suspend fun refreshBroadcast(masterId: String) = refreshBroadcasts(listOf(masterId))

    /** Sammelstatus des Originals aus seinen (nicht gelöschten) Kopien – siehe [Broadcasts.aggregate]. */
    private suspend fun refreshBroadcastStatus(masterId: String) {
        val family = messages.broadcastFamily(masterId)
        val master = family.firstOrNull { it.id == masterId }?.takeIf { it.outgoing && !it.deleted } ?: return
        val next = Broadcasts.aggregate(family.filter { Broadcasts.isCopy(it) && !it.deleted }.map { it.status }) ?: return
        if (next != master.status) messages.setStatus(masterId, next)
    }

    /** „Einmal ansehen“ an eine Liste: Haben alle ihre Kopie geöffnet, steht „Geöffnet“ am Original – und das Medium ist weg. */
    private suspend fun refreshBroadcastOpened(masterId: String) {
        val family = messages.broadcastFamily(masterId)
        family.firstOrNull { it.id == masterId }?.takeIf { isViewOnce(it) && it.outgoing && !it.deleted && it.viewedAt == 0L } ?: return
        val copies = family.filter { Broadcasts.isCopy(it) && !it.deleted }
        if (copies.isEmpty() || copies.any { it.viewedAt == 0L }) return
        messages.markViewed(masterId, copies.maxOf { it.viewedAt })
        purgeViewOnce(masterId)
    }

    // ---------------------------------------------------------------- Profil

    suspend fun updateProfile(name: String, about: String, avatar: ImageEdit, banner: ImageEdit) {
        var profile = settings.profile.value.copy(name = name.trim().take(MAX_NAME), about = about.trim().take(MAX_ABOUT))
        withContext(Dispatchers.IO) {
            when (avatar) {
                ImageEdit.Keep -> Unit
                ImageEdit.Remove -> {
                    media.deleteAvatar("me")
                    profile = profile.copy(avatarPath = null, avatarHash = null)
                }
                is ImageEdit.Set -> {
                    val (path, hash) = media.saveAvatar("me", media.encodeAvatar(avatar.bitmap))
                    profile = profile.copy(avatarPath = path, avatarHash = hash)
                }
            }
            when (banner) {
                ImageEdit.Keep -> Unit
                ImageEdit.Remove -> {
                    media.deleteBanner("me")
                    profile = profile.copy(bannerPath = null, bannerHash = null)
                }
                is ImageEdit.Set -> {
                    val (path, hash) = media.saveBanner("me", media.encodeBanner(banner.bitmap))
                    profile = profile.copy(bannerPath = path, bannerHash = hash)
                }
            }
        }
        settings.updateProfile(profile)
        outbox.broadcastProfile()
        // Mehrgeräte: Name, Info und Bilder auch auf den anderen eigenen Geräten.
        ownState?.profileChanged()
    }

    /**
     * Sichtbarkeit von Profilbild oder Info geändert: Direkt verbundene Geräte bekommen das Profil
     * sofort. Wer etwas nicht mehr sehen darf, bekommt das eingeschränkte Profil zusätzlich übers
     * Mesh — nicht erst mit der nächsten Nachricht. Es ist ohne Bilder und damit klein.
     */
    suspend fun onProfilePrivacyChanged() {
        settings.awaitProfile()
        outbox.broadcastProfile()
        val s = settings.settings.value
        val ids = mutableListOf<String>()
        for (c in contacts.observeAll().first()) {
            if (c.blocked || c.profileSentVersion <= 0 || identities.isMine(c.key)) continue
            if (outbox.visibleTo(c.key, s.profilePhotoVisibility) && outbox.visibleTo(c.key, s.aboutVisibility)) continue
            outbox.profileIfNeeded(c.key)?.let { ids += it }
        }
        outbox.announce(ids)
    }

    // ---------------------------------------------------------------- Anrufe

    /**
     * Anruf in die Anrufliste und den Chat. Gibt es ihn schon (dieselbe ID), wird er nie schlechter
     * ([eu.threedns.meshup.call.OwnCalls.logged]): Tritt man einem Gruppenanruf nach dem Klingeln noch bei, wird aus
     * „verpasst“ der Anruf mit Dauer; klingelt er danach noch einmal unbeantwortet, bleibt er geführt. Liefert, was nun
     * eingetragen ist – danach richtet sich „Verpasster Anruf“.
     */
    suspend fun logCall(new: CallEntity): CallEntity {
        val call = db.withWriteTransaction<CallEntity> {
            val existing = db.calls().get(new.id)
            eu.threedns.meshup.call.OwnCalls.logged(existing, new).also {
                // Aus der Anrufliste gelöscht: dort nicht wieder (der Hinweis im Chat bleibt wie sonst).
                if (it != existing && !isCallDeleted(it.id, it.startedAt)) db.calls().insert(it)
            }
        }
        // Gruppenanrufe stehen im Verlauf der Gruppe.
        val groupConv = call.groupId?.let { conversations.get(it) }
        val conv = groupConv ?: ensureDirectConversation(call.peerKey)
        // Videoanrufe mit eigenem Text; „Keine Antwort", „Abgelehnt" und Fehler sind für beide gleich.
        val text = Strings.get(
            if (groupConv != null) {
                when (call.status) {
                    CallStatus.MISSED -> if (call.outgoing) R.string.data_call_no_answer else R.string.data_group_call_missed
                    CallStatus.DECLINED -> R.string.data_group_call_declined
                    CallStatus.FAILED -> R.string.data_call_failed
                    else -> R.string.data_group_call
                }
            } else when (call.status) {
                CallStatus.MISSED -> when {
                    call.outgoing -> R.string.data_call_no_answer
                    call.video -> R.string.video_call_missed
                    else -> R.string.data_call_missed
                }
                CallStatus.DECLINED -> when {
                    call.outgoing -> R.string.data_call_declined
                    call.video -> R.string.video_call_declined
                    else -> R.string.data_call_declined_incoming
                }
                CallStatus.FAILED -> R.string.data_call_failed
                else -> if (call.video) R.string.video_call else R.string.data_call_voice
            },
        )
        val m = MessageEntity(
            id = "call-" + call.id,
            conversationId = conv.id,
            senderKey = if (call.outgoing) myKey else call.peerKey,
            outgoing = call.outgoing,
            kind = MessageKind.CALL,
            text = text,
            mediaDuration = call.durationSec,
            timestamp = call.startedAt,
            sentAt = call.startedAt,
            status = MessageStatus.READ,
            // Ein verpasster Anruf steht ungelesen am Chat, bis ihn jemand öffnet (OwnCalls.unread).
            read = !eu.threedns.meshup.call.OwnCalls.unread(call),
        )
        var fresh = false
        db.withWriteTransaction {
            // Denselben Anruf gibt es zweimal, wenn man einem Gruppenanruf nach dem Klingeln noch beitritt.
            if (messages.insertIgnore(m) != -1L) {
                if (!m.read) {
                    conversations.incrementUnread(conv.id)
                    fresh = true
                }
            } else {
                messages.updateCall(m.id, text, call.durationSec)
                // Doch noch geführt (später beigetreten, auf einem anderen eigenen Gerät angenommen): nicht mehr ungelesen.
                if (m.read && messages.setCallRead(m.id) > 0) conversations.recountUnread(conv.id)
            }
            conversations.setLast(conv.id, messages.latestId(conv.id), call.startedAt)
        }
        if (fresh) onUnreadCall?.invoke(conv.id)
        return call
    }

    /** Eintrag der Anrufliste (für den Abgleich der eigenen Geräte). */
    suspend fun getCall(id: String): CallEntity? = db.calls().get(id)

    /** „Anrufliste löschen“: alle Einträge bis zum jüngsten ([deleteCalls] mit upTo), auch auf den anderen eigenen Geräten. */
    suspend fun clearCallLog(): Int = db.calls().latestStart()?.let { deleteCalls(emptyList(), upTo = it) } ?: 0

    /** Aus der Anrufliste gelöscht ([deleteCalls])? Dann trägt ihn nichts wieder ein. */
    suspend fun isCallDeleted(id: String, startedAt: Long): Boolean =
        eu.threedns.meshup.call.OwnCalls.deleted(db.calls().deletedAt(id), db.calls().deletedAt(CallDeletionEntity.ALL), startedAt)

    /**
     * Anrufe aus der Anrufliste löschen – [ids] bzw. mit [upTo] > 0 alle, die bis dahin begannen („Anrufliste löschen“, [upTo]
     * = Beginn des jüngsten Eintrags, so bleibt ein gerade laufender Anruf). Nur die Liste: Die Hinweise in den Chats bleiben,
     * wie bei WhatsApp. Gemerkt (call_deletions), damit sie kein verspäteter Abgleich und kein Verlauf einer Bridge
     * zurückbringt; mit [sync] auch auf den anderen eigenen Geräten (Payload.OwnCallDelete). Liefert, wie viele weg sind.
     */
    suspend fun deleteCalls(ids: Collection<String>, upTo: Long = 0, sync: Boolean = true): Int {
        val list = ids.filter { it.isNotBlank() && it.length <= MAX_CALL_ID }.distinct().take(MAX_CALL_DELETE)
        if (list.isEmpty() && upTo <= 0) return 0
        val now = System.currentTimeMillis()
        val gone = db.withWriteTransaction<Int> {
            var n = 0
            if (upTo > 0) {
                n += db.calls().deleteUpTo(upTo)
                val before = db.calls().deletedAt(CallDeletionEntity.ALL) ?: 0
                if (upTo > before) db.calls().rememberDeleted(listOf(CallDeletionEntity(CallDeletionEntity.ALL, upTo)))
            }
            list.chunked(MAX_SQL_IDS).forEach { chunk ->
                n += db.calls().delete(chunk)
                db.calls().rememberDeleted(chunk.map { CallDeletionEntity(it, now) })
            }
            n
        }
        if (sync) {
            runCatching {
                val sent = outbox.syncOwn(null, Payload.OwnCallDelete(list, upTo))
                if (sent.isNotEmpty()) outbox.announce(sent)
            }.onFailure { android.util.Log.w("ChatRepository", "Gelöschte Anrufe an die eigenen Geräte", it) }
        }
        return gone
    }

    companion object {
        const val MAX_NAME = 64
        const val MAX_ABOUT = 140
        const val MAX_TEXT = 8000

        /** Höchstens so viele Anrufe auf einmal aus der Anrufliste löschen (so viele zeigt sie, CallDao.observeAll). */
        const val MAX_CALL_DELETE = 300

        /** Längste Anruf-ID (auch Netz-Anrufe „x:…“), die [deleteCalls] annimmt. */
        private const val MAX_CALL_ID = 512

        /** Höchstens so viele IDs je IN-Liste (ältere SQLite-Versionen erlauben 999 Parameter je Anweisung). */
        const val MAX_SQL_IDS = 400

        /** So viele IDs je Löschung bzw. Lesebestätigung nehmen Empfänger und eigene Geräte an (IncomingHandler, OwnSync). */
        private const val MAX_DELETE_IDS = 200
        private const val MAX_READ_IDS = 500

        /** So weit zurück sucht [failInterruptedSends] – älteres ist ohnehin abgelaufen (MeshEngine.ENVELOPE_TTL_MS: 14 Tage). */
        private const val INTERRUPTED_WINDOW_MS = 30 * 24 * 3600_000L

        /** Live-Standort-Updates sind nach einer Stunde wertlos. */
        private const val LIVE_UPDATE_TTL_MS = 3600_000L

        /**
         * Anteil des Umwandelns am Vorbereiten eines Videos (für den Fortschritt in der Benachrichtigung): Ein 2-min-Video
         * in 1080p braucht zum Umwandeln Minuten, zum Verschlüsseln des Ergebnisses (~35 MB) nur Sekunden.
         */
        private const val TRANSCODE_SHARE = 0.95f

        private val FORWARDABLE = setOf(
            MessageKind.TEXT,
            MessageKind.IMAGE,
            MessageKind.VOICE,
            MessageKind.FILE,
            MessageKind.LOCATION,
            MessageKind.CONTACT,
            MessageKind.EVENT,
            MessageKind.STICKER_PACK,
        )

        /**
         * „Einmal ansehen“ (siehe [ViewOnce]): Solche Nachrichten verlassen die App nie – kein
         * Weiterleiten, Speichern, Kopieren oder Teilen, und auch sonst nichts, was das Medium
         * außerhalb des einmaligen Ansehens zeigt. Wer Nachrichten aus MeshUp hinausgibt, prüft das hier.
         */
        fun isViewOnce(m: MessageEntity): Boolean = m.viewOnce

        fun isForwardable(m: MessageEntity) = !m.deleted && m.kind in FORWARDABLE && !isViewOnce(m) && !isUnsent(m)

        /** Markieren geht bei allem, was jemand geschrieben oder geschickt hat – nicht bei Hinweisen, Anrufen und „Einmal ansehen“. */
        fun canStar(m: MessageEntity) = !m.deleted && m.kind != MessageKind.SYSTEM && m.kind != MessageKind.CALL && !isViewOnce(m) && !isUnsent(m)

        /**
         * Platzhalter für ein Foto, Video oder eine Datei, deren Vorbereitung scheiterte ([keepUnsent]): eigene
         * Nachricht, die nie versiegelt wurde (sentAt = 0) – fehlgeschlagen oder gerade im neuen Versuch (Uhr).
         * Ihr Bild ist nur eine Vorschau.
         */
        fun isUnsent(m: MessageEntity) = m.outgoing && m.sentAt == 0L && !m.deleted

        /** Fehlgeschlagen und noch nicht gelöscht – dann zeigt die Blase das rote Ausrufezeichen. */
        fun isFailed(m: MessageEntity) = m.outgoing && !m.deleted && m.status == MessageStatus.FAILED &&
            m.kind != MessageKind.SYSTEM && m.kind != MessageKind.CALL

        /** Wie bei WhatsApp: eigene Texte und Bildunterschriften, bis 15 Minuten nach dem Senden. */
        const val EDIT_WINDOW_MS = 15 * 60_000L

        /**
         * Trägt die Nachricht einen Text, den man ändern kann? Eine Textnachricht, ein Foto oder ein Video bzw. eine Datei mit
         * Bildunterschrift – keine Sticker und Videonotizen.
         */
        fun hasEditableText(m: MessageEntity) = when (m.kind) {
            MessageKind.TEXT -> true
            MessageKind.IMAGE -> m.sticker == null
            MessageKind.FILE -> m.sticker == null && !m.videoNote && !m.text.isNullOrBlank()
            else -> false
        }

        /** Eigene Nachricht in einem MeshUp-Chat noch bearbeiten? In Netz-Chats entscheidet networks.NetEdit. */
        fun canEdit(m: MessageEntity, now: Long = System.currentTimeMillis()) =
            m.outgoing && !m.deleted && !isViewOnce(m) && !isUnsent(m) && hasEditableText(m) && now - m.timestamp in 0..EDIT_WINDOW_MS

        fun fallbackName(key: String) = "~" + key.take(8)

        /** LIKE-Muster für eine Suche: Platzhalter im Suchtext maskieren. */
        /** Höchstens so viele Treffer der Suche in allen Chats (wie MessageDao.searchAll). */
        private const val SEARCH_ALL_LIMIT = 100

        fun likePattern(query: String): String =
            "%" + query.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

        /**
         * LIKE-Muster ohne Markierungszeichen der Formatierung (TextFormat.searchable) – für den Vergleich mit dem Text ohne
         * sie: „fett kursiv“ findet „*fett* _kursiv_“. Bleibt ohne sie nichts übrig („*“), dasselbe wie [likePattern].
         */
        fun plainLikePattern(query: String): String = likePattern(plainQuery(query))

        /** Suchtext ohne Markierungszeichen (Grundlage von [plainLikePattern] und [looseLikePattern]). */
        private fun plainQuery(query: String): String =
            eu.threedns.meshup.util.TextFormat.searchable(query).trim().takeIf { it.isNotEmpty() } ?: query

        /**
         * Vorauswahl für [plainLikePattern] (MessageDao, TEXT_MATCH): dieselben Zeichen, je durch „%“ getrennt – „hallo“ wird
         * „%h%a%l%l%o%“. Steht der Suchtext im Text ohne Markierungen, kommen seine Zeichen im Text in dieser Reihenfolge vor;
         * so laufen die teuren REPLACE nur noch für wenige Nachrichten. Getrennt wird nach Unicode-Zeichen (nie mitten in
         * einem Ersatzpaar), Platzhalter sind maskiert wie in [likePattern].
         */
        fun looseLikePattern(query: String): String {
            val base = plainQuery(query).trim()
            val parts = ArrayList<String>(base.length)
            var i = 0
            while (i < base.length) {
                val next = base.offsetByCodePoints(i, 1)
                parts += base.substring(i, next).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
                i = next
            }
            return "%" + parts.joinToString("%") + "%"
        }

        /** So viele Fotos und Videos zeigt die Vorschauleiste der Kontaktinfo. */
        const val MEDIA_STRIP_LIMIT = 20

        /** Wählbare Dauern für selbstlöschende Nachrichten. */
        val TIMER_OPTIONS = listOf(0L, 24 * 3600_000L, 7 * 24 * 3600_000L, 90 * 24 * 3600_000L)

        private const val HOUR_MS = 3600_000L
        private const val DAY_MS = 24 * HOUR_MS

        /** Dauer zur Auswahl, z. B. „Aus“, „24 Stunden“, „7 Tage“. */
        fun timerLabel(ms: Long, texts: TextSource = AppTexts): String = when {
            ms <= 0 -> texts.get(R.string.data_timer_off)
            ms % DAY_MS == 0L && ms / DAY_MS > 1 -> count(texts, R.plurals.data_timer_days, ms / DAY_MS)
            ms % HOUR_MS == 0L -> count(texts, R.plurals.data_timer_hours, ms / HOUR_MS)
            else -> count(texts, R.plurals.data_timer_minutes, ms / 60_000L)
        }

        /** Systemnachricht zu einer geänderten Nachrichtendauer; [who] = null heißt: man selbst. */
        fun timerText(who: String?, ms: Long, texts: TextSource = AppTexts): String {
            if (ms <= 0) return if (who == null) texts.get(R.string.data_timer_off_you) else texts.get(R.string.data_timer_off_other, who)
            // Im Satz eigene Form für Tage („nach 7 Tagen“); ein Tag heißt wie in der Auswahl „24 Stunden“.
            val after = if (ms % DAY_MS == 0L && ms / DAY_MS > 1) count(texts, R.plurals.data_timer_after_days, ms / DAY_MS) else timerLabel(ms, texts)
            return if (who == null) texts.get(R.string.data_timer_on_you, after) else texts.get(R.string.data_timer_on_other, who, after)
        }

        private fun count(texts: TextSource, @PluralsRes id: Int, n: Long): String = n.toInt().let { texts.plural(id, it, it) }

        /**
         * Verpasster oder abgelehnter Anruf (rotes Symbol im Verlauf)? Der Text aus [logCall] steht in
         * der Sprache, die beim Speichern galt: erkannt werden die Texte der aktuellen Sprache, die
         * deutschen (ältere Versionen) und die englischen (nach einem Sprachwechsel).
         */
        fun isMissedCall(m: MessageEntity, texts: TextSource = AppTexts): Boolean {
            if (m.kind != MessageKind.CALL) return false
            val text = m.text ?: return false
            return MISSED_CALL_TEXTS.any { texts.get(it) == text } ||
                text.contains("Verpasst") || text == "Keine Antwort" || text.contains("abgelehnt", ignoreCase = true) ||
                text.contains("missed", ignoreCase = true) || text == "No answer" || text.contains("declined", ignoreCase = true)
        }

        private val MISSED_CALL_TEXTS = listOf(
            R.string.data_call_no_answer,
            R.string.data_call_missed,
            R.string.data_call_declined,
            R.string.data_call_declined_incoming,
            R.string.data_group_call_missed,
            R.string.data_group_call_declined,
        )
    }
}

fun ContactEntity.displayName(): String =
    alias?.takeIf { it.isNotBlank() } ?: name.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(key)

/** Änderung eines Profilbilds im Profil-Editor. */
sealed interface ImageEdit {
    data object Keep : ImageEdit
    data object Remove : ImageEdit
    class Set(val bitmap: Bitmap) : ImageEdit
}
