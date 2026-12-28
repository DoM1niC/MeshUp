package eu.threedns.meshup.networks

import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.VoiceLimits
import eu.threedns.meshup.cards.CardPhotos
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.CustomEmojis
import eu.threedns.meshup.data.IncomingHandler
import eu.threedns.meshup.data.LiveRead
import eu.threedns.meshup.data.Threads
import eu.threedns.meshup.data.Timeline
import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.data.NetStatusSink
import eu.threedns.meshup.data.Polls
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.StoryRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.BridgeEntity
import eu.threedns.meshup.data.db.CommunityInviteEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.data.db.GroupBanEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.NetLoginEntity
import eu.threedns.meshup.data.db.NetReadMarkEntity
import eu.threedns.meshup.data.db.PollEntity
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.data.db.ReceiptEntity
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.data.db.StoryNetLinkEntity
import eu.threedns.meshup.data.optionList
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.NetSignalHandler
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.NetCall
import eu.threedns.meshup.mesh.protocol.NetError
import eu.threedns.meshup.mesh.protocol.NetPresence
import eu.threedns.meshup.mesh.protocol.NetSignal
import eu.threedns.meshup.mesh.protocol.NetWatch
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.net.LinkPreview
import eu.threedns.meshup.net.LinkPreviewFetcher
import eu.threedns.meshup.net.LinkPreviewImages
import eu.threedns.meshup.net.LinkPreviewParser
import eu.threedns.meshup.net.firstUrl
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Mentions
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Netze über eine Bridge (Plan „MeshUp-Bridges“ §4–§8, P3/P4): Kopplung, Logins und Netz-Chats.
 *
 * Die Bridge B ist ein gewöhnlicher Kontakt des Kontos (kein Gerät). Ihre Net*-Payloads nimmt die App nur von Bridges an, die
 * man selbst über ihren Kopplungslink gekoppelt hat (Tabelle bridges); alles andere bleibt, wie es eine ältere Version
 * täte: still verworfen. Was ein Netz-Chat schickt, geht als NetSend an die Bridge – nie an die Teilnehmer, die nur `x:`-IDs
 * sind ([NetIds]). Quelle der Wahrheit ist die Bridge: Eine eigene Sendung heißt „gesendet“ mit ihrer Bestätigung (NetAck
 * bzw. Echo), „zugestellt“ mit deliveredTo und „gelesen“ mit NetReceipt; das Echo erreicht auch die anderen eigenen Geräte.
 *
 * Medien (P5): Kleine Bilder und Sprachnachrichten kommen in der Nachricht, größere als Datei-Angebot des Gateways – oft ohne
 * Block-Prüfsummen, weil die Bridge sie erst auf Abruf holt (FileTransfers prüft dann über den Schlüssel). Ob gleich geladen
 * wird, entscheidet die Einstellung „Medien sofort/auf Abruf“; der Verlauf lädt nie von selbst. Gesendet wird wie in
 * MeshUp-Chats vorbereitet ([sendMessage]) – das Gateway lädt Datei-Angebote von hier und reicht sie an die Bridge.
 *
 * Status (P6): Die Status der Kontakte kommen im Status-Chat der Bridge (NetChat kind „status“, nicht in der Chatliste)
 * und landen bei den MeshUp-Status ([StoryRepository.receiveNet]) – mit dem Ghost als Verfasser, ohne Benachrichtigung.
 * Ansehen meldet „gesehen“ (NetRead), Antworten gehen als Nachricht mit replyTo = Status in den Einzelchat, eigene Status
 * auf Wunsch auch ins Netz ([postStatus]); Aufrufe eigener Status kommen als NetReceipt im Status-Chat.
 *
 * P7 (Bridge-Link 1.3, rich.v1): Standorte mit Name und Adresse, der Beginn eines Live-Standorts im Netz (nur die
 * Startposition, [MessageEntity.liveUntil] = [LIVE_IN_NETWORK]), Kontakte und Termine als Karten, Umfragen mit Stimmen
 * in beide Richtungen (ohne Laufzeit und Beenden). Einen eigenen Live-Standort nimmt das Netz von verknüpften Geräten nicht.
 *
 * Online-Status (Bridge-Link 1.4, presence.v1): Solange die App im Vordergrund einen Netz-Chat bzw. seine Info zeigt oder
 * ein verknüpfter Computer mit dem Chat im Vordergrund ist ([watch]), meldet sie das der Bridge alle 30 s (Frame NET_WATCH).
 * Dann ist man im Netz „online“ (wie bei WhatsApp Web – das Handy zeigt so lange keine WhatsApp-Benachrichtigungen) und
 * sieht den Online-Status des Gegenübers ([presence], Frame NET_PRESENCE, nur im Speicher). Abschaltbar
 * ([AppSettings.netPresence]); wer seinen Online-Status in MeshUp niemandem zeigt, zeigt ihn auch dort nicht.
 *
 * Chat-Zustand aus dem Netz (Bridge-Link 1.6): „im Netz als ungelesen markiert“ (etwa am Handy) gilt wie „Als ungelesen
 * markieren“ in MeshUp (Zähler mindestens 1, [ChatRepository.setMarkedUnread]); Lesen nimmt es zurück, auch im Netz
 * ([clearMarkedUnread]). Favoriten des Netzes (favorites.v1) führt [onChat] mit den MeshUp-Favoriten zusammen: Eine
 * Änderung im Netz gilt auch hier, eine Änderung hier geht – wenn die Bridge es kann – ins Netz ([setChatFavorite]). Der
 * Login eines Chats
 * ([ConversationEntity.netLogin]) zeigt bei zwei eigenen Logins, über welche Nummer ein Status gepostet wurde.
 */
class Networks(
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val outbox: Outbox,
    private val notifier: Notifier,
    private val settings: SettingsRepository,
    private val engine: () -> MeshEngine,
    /** Mitlesen im offenen Chat: Neues gilt gleich als gelesen, „gelesen bis …“ geht gebündelt an die Bridge. */
    private val liveRead: LiveRead,
    private val scope: CoroutineScope,
    private val media: MediaFiles,
    private val transfers: () -> FileTransfers,
    private val stories: StoryRepository,
) : NetSignalHandler, NetStatusSink {
    private val net = db.net()
    private val messages = db.messages()
    private val conversations = db.conversations()
    private val receipts = db.receipts()
    private val myKey get() = repo.myKey
    private val json = Json { ignoreUnknownKeys = true }

    /** Einladungen in Spaces als Anfrage (Bridge-Link 1.27, data.CommunityInvites); setzt der AppContainer. */
    var invites: eu.threedns.meshup.data.CommunityInvites? = null

    /** Schlüssel der Bridges (auch noch nicht bestätigter Kopplungen) – für Frames im Netzwerk-Thread. */
    private val bridgeKeys = ConcurrentHashMap.newKeySet<String>()

    /** Ein Login-Vorgang einer Bridge, wie ihn der Login-Renderer zeigt (flüchtig, nur im Speicher). */
    data class LoginView(
        val network: String,
        val flow: String,
        /** Letzter Schritt der Bridge; null, solange er noch nicht da ist. */
        val step: Payload.NetLoginStep? = null,
        /** Fehler beim Starten bzw. Übermitteln (Antwort der Bridge, NetResult). */
        val error: String? = null,
        /** Vorgang bei der Bridge (aus ihrer Antwort bzw. dem ersten Schritt); null = noch unbekannt. */
        val process: String? = null,
        /** Schritte anderer Vorgänge (Vorgang → letzter Schritt), falls die Antwort der Bridge erst noch kommt ([LoginSteps]). */
        val early: Map<String, Payload.NetLoginStep> = emptyMap(),
    )

    private val _logins = MutableStateFlow<Map<String, LoginView>>(emptyMap())

    /** Laufende Logins je Bridge (Schlüssel B). */
    val logins: StateFlow<Map<String, LoginView>> = _logins.asStateFlow()

    /** Jemand tippt in einem Netz-Chat: [user] = x:-ID (null = unbekannt), bis [until] (eigene Uhr). */
    data class Typing(val user: String?, val recording: Boolean, val until: Long)

    private val _typing = MutableStateFlow<Map<String, Typing>>(emptyMap())

    /** Tippen in Netz-Chats je Chat (App-ID). */
    val typing: StateFlow<Map<String, Typing>> = _typing.asStateFlow()

    /** Fehler, die der offene Chat als Hinweis zeigt (Chat-ID, Text). */
    data class Problem(val conversationId: String, val text: String)

    private val _problems = MutableSharedFlow<Problem>(extraBufferCapacity = 8)
    val problems: SharedFlow<Problem> = _problems.asSharedFlow()

    /** Eigene Bearbeitungen, Reaktionen und Löschungen, deren Bestätigung noch aussteht (Kennung → Art, Nachricht). */
    private class PendingOp(
        val kind: Int,
        val conversationId: String,
        val messageId: String,
        val previous: String?,
        /** Bearbeiten: Erwähnungen der vorigen Fassung (util.Mentions.encode) – kommen beim Zurücknehmen wieder. */
        val previousMentions: String? = null,
        /** Bearbeiten: eigene Emoji des Netzes der vorigen Fassung (data.CustomEmojis.encode) – ebenso. */
        val previousEmojis: String? = null,
    )

    private val pending = ConcurrentHashMap<String, PendingOp>()

    /** Befehle an die Bridge, deren Antwort (NetResult mit derselben ID) jemand abwartet. */
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Payload.NetResult>>()

    /** Fortschritt des Verlaufs je Bridge (NetSync): „Verlauf wird übertragen … 12 von 40 Chats“. */
    data class SyncView(val active: Boolean, val chats: Int, val chatsDone: Int, val messages: Long, val at: Long)

    private val _sync = MutableStateFlow<Map<String, SyncView>>(emptyMap())
    val sync: StateFlow<Map<String, SyncView>> = _sync.asStateFlow()

    /** Problem mit einem Medium laut Gateway (Datei-ID → Code und Text), etwa „nicht mehr auf dem Server“. */
    data class MediaProblem(val code: String, val text: String, val requesting: Boolean = false)

    private val _mediaProblems = MutableStateFlow<Map<String, MediaProblem>>(emptyMap())
    val mediaProblems: StateFlow<Map<String, MediaProblem>> = _mediaProblems.asStateFlow()

    /** Ältere Nachrichten eines Netz-Chats werden geladen ([loading]) bzw. es gibt keine älteren mehr ([done]). */
    data class BackfillView(val loading: Boolean, val done: Boolean = false, val at: Long = System.currentTimeMillis())

    private val _backfill = MutableStateFlow<Map<String, BackfillView>>(emptyMap())
    val backfill: StateFlow<Map<String, BackfillView>> = _backfill.asStateFlow()

    /** Profilbilder: höchstens zwei Abrufe gleichzeitig, jede URI nur einmal unterwegs. */
    private val avatarPermits = Semaphore(2)
    private val avatarsInFlight = ConcurrentHashMap.newKeySet<String>()

    /** Kontakt-Info für gezeigte Kontakte ohne bekannte Bildadresse ([ensureShownAvatar]): höchstens drei Anfragen zugleich. */
    private val shownInfoPermits = Semaphore(3)

    /** Profilbilder, die nicht kamen: erst nach einer Pause wieder holen (je Besitzer und Bild, siehe [NetAvatarBackoff]). */
    private val avatarBackoff = NetAvatarBackoff(android.os.SystemClock::elapsedRealtime)

    /** Meine Rolle je Netz-Gruppe (App-ID) laut letztem NetChat seit dem Start; "" = ohne Angabe ([NetMembers.ownRole]). */
    private val ownRoles = ConcurrentHashMap<String, String>()

    /** Ghost-IDs zu Mitgliedern, deren x:-ID eine Prüfsumme ist und sich nicht umkehren lässt ([NetIds.ghostIdOf]). */
    private val memberGhosts = ConcurrentHashMap<String, String>()

    /** Zähler je Netz-Chat (App-ID): wächst mit jedem gespeicherten NetChat – darauf wartet [memberAction]. */
    private val chatVersions = MutableStateFlow<Map<String, Long>>(emptyMap())

    private val _memberOps = MutableStateFlow<Map<String, Map<String, String>>>(emptyMap())

    /**
     * Mitglieder-Aktionen, deren Ergebnis bzw. neuer Stand noch aussteht: Chat (App-ID) → Mitglied (x:-ID) → Aktion. Solange
     * dreht in der Gruppeninfo der Kreis am Mitglied.
     */
    val memberOps: StateFlow<Map<String, Map<String, String>>> = _memberOps.asStateFlow()

    private val _blockOps = MutableStateFlow<Set<String>>(emptySet())

    /** Netz-Einzelchats (App-ID), in denen Blockieren bzw. Freigeben gerade läuft ([setNetBlocked], Bridge-Link 1.21). */
    val blockOps: StateFlow<Set<String>> = _blockOps.asStateFlow()

    /** Ein eingeladenes, noch nicht beigetretenes Mitglied einer Netz-Gruppe (Matrix): x:-ID und Name. */
    data class Invited(val key: String, val name: String)

    private val _invited = MutableStateFlow<Map<String, List<Invited>>>(emptyMap())

    /**
     * Eingeladene je Netz-Gruppe (App-ID) laut letztem NetChat seit dem Start – nur im Speicher (Abschnitt „Eingeladen“ der
     * Info, Einladung zurückziehen); sie zählen nicht als Mitglieder.
     */
    val invited: StateFlow<Map<String, List<Invited>>> = _invited.asStateFlow()

    init {
        scope.launch { runCatching { net.bridges().forEach { bridgeKeys += it.key } } }
    }

    /** Anzeigenamen der Netze aller Bridges (Netz-ID → Name laut Bridge, etwa „whatsapp“ → „WhatsApp“). */
    val networkNames: StateFlow<Map<String, String>> = net.observeBridges()
        .map { list -> list.flatMap { networksOf(it) }.associate { it.id to it.displayName } }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /**
     * Wohin eigene Status auch gehen können (P6): Bridge und Netz, das Status senden darf, mit seinem Namen – und die Logins
     * (eigenen Nummern) darin, über die er geht: jede bekommt ihn.
     */
    data class StatusTarget(val bridgeKey: String, val network: String, val displayName: String, val logins: List<String> = emptyList())

    /** Ziele für eigene Status (meist keins oder eins: WhatsApp über die eigene Bridge, mit einer oder mehreren Nummern). */
    val statusTargets: StateFlow<List<StatusTarget>> = combine(net.observeBridges(), net.observeLogins()) { bridges, logins ->
        bridges.flatMap { b ->
            val features = runCatching { json.decodeFromString(ListSerializer(String.serializer()), b.features) }.getOrDefault(emptyList())
            networksOf(b).mapNotNull { n ->
                val own = logins.filter { it.bridgeKey == b.key && it.network == n.id }
                if (!NetStories.canSend(b.pairedAt > 0, features, n.caps, own.map { it.state })) return@mapNotNull null
                val name = n.displayName.ifBlank { n.id.replaceFirstChar { c -> c.titlecase() } }
                StatusTarget(b.key, n.id, name, own.filter { NetStories.loginCanSend(it.state) }.map { it.loginId }.distinct())
            }
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Eigene Status, die das Netz nicht annahm: Text für einen Hinweis im Status-Tab. */
    private val _statusProblems = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val statusProblems: SharedFlow<String> = _statusProblems.asSharedFlow()

    /**
     * Bridges, die Anrufe führen (NetHello „call.v2“, Stufe 3) – für Abfragen im Netzwerk-Thread und ohne Datenbank
     * (CallManager, Knöpfe). Ohne call.v2 bleibt alles wie vorher: keine Knöpfe, kein Klingeln.
     */
    val callBridges: StateFlow<Set<String>> = net.observeBridges()
        .map { list -> list.filter { it.pairedAt > 0 && CALL_MEDIA in featuresOf(it) }.mapTo(HashSet()) { it.key } }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, emptySet())

    /** Führt die Bridge [bridgeKey] Anrufe? */
    fun supportsCallMedia(bridgeKey: String?): Boolean = bridgeKey != null && bridgeKey in callBridges.value

    /**
     * Netze mit Online-Status (Bridge mit presence.v1, Netz mit Fähigkeit „presence“), Schlüssel „Bridge/Netz“ → meldet es den
     * Stand aller Kontakte laufend (NetCaps.presenceAll, etwa Steam)? null = Bridges noch nicht gelesen. Ohne Datenbank – für
     * eingehende Meldungen und die Zeile im Kopf.
     */
    val presenceNets: StateFlow<Map<String, Boolean>?> = net.observeBridges()
        .map { list ->
            list.filter { PRESENCE in featuresOf(it) }.flatMap { b ->
                networksOf(b).filter { NetCaps.presence(it.caps) }.map { "${b.key}/${it.id}" to NetCaps.presenceAll(it.caps) }
            }.toMap()
        }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Meldet die Bridge [bridgeKey] im Netz [network] den Online-Status live (siehe [presenceNets])? */
    fun livePresence(bridgeKey: String?, network: String?, nets: Map<String, Boolean>? = presenceNets.value): Boolean =
        bridgeKey != null && network != null && nets?.containsKey("$bridgeKey/$network") == true

    /** Lässt sich der Netz-Chat [conv] aus MeshUp anrufen (nur Sprache, Einzelchat, Bridge mit call.v2, Fähigkeit „call“)? */
    fun canCall(conv: ConversationEntity?): Boolean = NetCalls.callable(conv, supportsCallMedia(conv?.bridgeKey))

    /** … auch als Videoanruf (Stufe 4, caps.call.video)? */
    fun canVideoCall(conv: ConversationEntity?): Boolean = NetCalls.videoCallable(conv, supportsCallMedia(conv?.bridgeKey))

    /** Ein Netz-Chat, den man aus MeshUp anrufen kann – für die Auswahl „Anrufen“ und die Anrufliste. */
    data class CallTarget(val conversationId: String, val name: String, val avatarPath: String?, val network: String?, val peerKey: String)

    /**
     * Alle anrufbaren Netz-Chats (nach Namen); leer, solange keine Bridge Anrufe führt – dann wird auch nichts abgefragt. Nur
     * solange jemand zusieht (Anrufliste, Auswahl „Anrufen“): Die Abfrage liefe sonst bei jeder Nachricht neu.
     */
    val callTargets: StateFlow<List<CallTarget>> = callBridges
        .flatMapLatest { bridges ->
            if (bridges.isEmpty()) {
                flowOf(emptyList())
            } else {
                net.observeDms().map { rows ->
                    rows.filter { NetCalls.callable(it.conversation, it.conversation.bridgeKey in bridges) }.map { r ->
                        val c = r.conversation
                        CallTarget(
                            conversationId = c.id,
                            name = c.title?.takeIf { it.isNotBlank() } ?: r.peerName?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(c.peerKey.orEmpty()),
                            avatarPath = r.peerAvatarPath ?: c.avatarPath,
                            network = c.network,
                            peerKey = c.peerKey.orEmpty(),
                        )
                    }.sortedBy { it.name.lowercase() }
                }
            }
        }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Name eines Netzes für Plakette und Texte; ohne Angabe der Bridge das Netz selbst, großgeschrieben. */
    fun displayName(network: String?): String =
        network?.let { n -> networkNames.value[n]?.takeIf { it.isNotBlank() } ?: n.replaceFirstChar { it.titlecase() } } ?: Strings.get(R.string.net_generic)

    // ---------------------------------------------------------------- Kopplung

    sealed class PairResult {
        data object Sent : PairResult()
        data object Invalid : PairResult()

        /** Diese Bridge ist schon gekoppelt. */
        data object Already : PairResult()

        /** Der Link ist der eigene Schlüssel bzw. ein eigenes Gerät. */
        data object Own : PairResult()
    }

    /**
     * Bridge über ihren Kopplungslink koppeln: B als Kontakt (ohne Chat), Zeile in bridges, Vorstellung und NetPair an B.
     * Die Antwort (NetResult „net-pair“, danach NetHello und der Schnappschuss) bestätigt die Kopplung ([BridgeEntity.pairedAt]).
     */
    suspend fun pair(link: String): PairResult {
        val p = BridgePairing.parse(link, Strings.get(R.string.net_bridge_default_name)) ?: return PairResult.Invalid
        val key = p.keyHex
        if (repo.identities.isMine(key) || key == repo.identities.local.deviceId) return PairResult.Own
        val now = System.currentTimeMillis()
        val existing = net.bridge(key)
        if (existing != null && existing.pairedAt > 0) {
            // Noch einmal anstoßen (z. B. ein zweites eigenes Gerät): Die Bridge antwortet mit dem Schnappschuss.
            send(key, Payload.NetPair(p.secret, settings.profile.value.name))
            return PairResult.Already
        }
        net.upsertBridge(
            (existing ?: BridgeEntity(key = key, name = p.name, ownerAccount = myKey, createdAt = now)).copy(
                name = p.name,
                addresses = p.addresses.joinToString(","),
                pairError = null,
            ),
        )
        bridgeKeys += key
        // B als Kontakt: gespeichert und bestätigt (Schlüssel aus dem QR-Code), ohne Chat in der Liste.
        val contact = db.contacts().get(key)
        db.contacts().upsert(
            contact?.copy(saved = true, verified = true, blocked = false, name = contact.name.ifBlank { p.name })
                ?: ContactEntity(key = key, name = p.name, saved = true, verified = true, createdAt = now),
        )
        repo.ownState?.contactChanged(key, saved = true, verified = true)
        // Vorstellung (Push-Adresse) und Geräteliste zuerst, dann das Geheimnis.
        val ids = runCatching { outbox.introduce(key) }.getOrDefault(emptyList()) +
            outbox.seal(key, Payload.NetPair(p.secret, settings.profile.value.name), ttlMillis = PAIR_TTL_MS)
        outbox.announce(ids)
        notifier.ensureNetworkChannel()
        Log.i(TAG, "Kopplung mit Bridge ${key.take(8)} angestoßen")
        return PairResult.Sent
    }

    /**
     * Kopplung aufheben: NetUnpair an die Bridge, dann hier alles vergessen – Logins, Kontakte im Netz und die Netz-Chats dieser
     * Bridge (im Netz selbst ändert sich nichts). B bleibt ein gewöhnlicher, nicht mehr gespeicherter Kontakt.
     */
    suspend fun unpair(bridgeKey: String) {
        val b = net.bridge(bridgeKey) ?: return
        if (b.pairedAt > 0) send(bridgeKey, Payload.NetUnpair(System.currentTimeMillis()))
        forget(bridgeKey)
        Log.i(TAG, "Kopplung mit Bridge ${bridgeKey.take(8)} aufgehoben")
    }

    private suspend fun forget(bridgeKey: String) {
        runCatching { stories.forgetBridge(NetIds.bridgeTag(bridgeKey)) }.onFailure { Log.w(TAG, "Status der Bridge aufräumen", it) }
        for (c in net.chats(bridgeKey)) repo.deleteChat(c.id, sync = false)
        net.deleteLogins(bridgeKey)
        // Geholte Profilbilder der Kontakte im Netz gehen mit (die Bilder der Netz-Chats nimmt deleteChat mit).
        runCatching { net.extAvatarPaths(bridgeKey).forEach { media.delete(it) } }.onFailure { Log.w(TAG, "Profilbilder der Bridge", it) }
        net.deleteExtContacts(bridgeKey)
        net.deleteBridge(bridgeKey)
        bridgeKeys -= bridgeKey
        _logins.update { it - bridgeKey }
        repo.deleteContact(bridgeKey)
    }

    // ---------------------------------------------------------------- Logins

    fun startLogin(bridgeKey: String, network: String, flow: String, override: String? = null) {
        _logins.update { it + (bridgeKey to LoginView(network, flow)) }
        scope.launch { send(bridgeKey, Payload.NetLoginStart(flow, network, override), ttl = LOGIN_TTL_MS) }
    }

    fun submitLogin(bridgeKey: String, process: String, input: Map<String, String>) {
        _logins.update { m -> m[bridgeKey]?.let { m + (bridgeKey to it.copy(error = null)) } ?: m }
        scope.launch { send(bridgeKey, Payload.NetLoginSubmit(process, input), ttl = LOGIN_TTL_MS) }
    }

    /** Cookie-Login (Bridge-Link 1.11): die gesammelten Werte (Feld-ID → Wert) an die Bridge. */
    fun submitCookies(bridgeKey: String, process: String, cookies: Map<String, String>) {
        _logins.update { m -> m[bridgeKey]?.let { m + (bridgeKey to it.copy(error = null)) } ?: m }
        scope.launch { send(bridgeKey, Payload.NetLoginSubmit(process, cookies = cookies), ttl = LOGIN_TTL_MS) }
    }

    /** Login abbrechen – ein bestehender Login der Bridge bleibt davon unberührt. */
    fun cancelLogin(bridgeKey: String) {
        val process = _logins.value[bridgeKey]?.let { it.process ?: it.step?.process }
        _logins.update { it - bridgeKey }
        if (process != null) scope.launch { send(bridgeKey, Payload.NetLoginCancel(process), ttl = LOGIN_TTL_MS) }
    }

    /**
     * Login-Vorgang schließen (Computer, DesktopNetLogin): Ist er fertig (complete, error, cancelled) oder gescheitert, nur
     * hier vergessen – die Bridge hat ihn schon beendet; sonst wie [cancelLogin].
     */
    fun closeLogin(bridgeKey: String) {
        val view = _logins.value[bridgeKey] ?: return
        if (view.step?.type in FINAL_STEPS || (view.error != null && view.process == null)) {
            _logins.update { it - bridgeKey }
        } else {
            cancelLogin(bridgeKey)
        }
    }

    /** Abmelden: entfernt das verknüpfte Gerät im Netz. */
    /**
     * Gerade entfernte Logins („Bridge/Login“ → Zeitpunkt): späte Zustände der Bridge beim Abmelden legen sie nicht wieder
     * an – nur kurz, damit eine neue Anmeldung desselben Kontos (bei WhatsApp dieselbe ID) wieder ankommt.
     */
    private val removedLogins = ConcurrentHashMap<String, Long>()

    /**
     * Konto ganz entfernen: bei der Bridge abmelden – bridgev2 löscht den Login dort samt Verknüpfung im Netz – und hier
     * vergessen; mit [deleteChats] auch seine Chats in MeshUp. Kennt die Bridge den Login nicht mehr (schon weg), ist das
     * gleich: Er verschwindet trotzdem aus der App.
     */
    suspend fun removeLogin(bridgeKey: String, loginId: String, deleteChats: Boolean) {
        val login = net.login(bridgeKey, loginId)
        val chats = if (deleteChats && login != null) chatsOfLogin(login) else emptyList()
        removedLogins["$bridgeKey/$loginId"] = System.currentTimeMillis()
        send(bridgeKey, Payload.NetLogout(loginId))
        net.deleteLogin(bridgeKey, loginId)
        for (id in chats) runCatching { repo.deleteChat(id) }.onFailure { Log.w(TAG, "Chat ${id.take(12)} nicht gelöscht", it) }
        Log.i(TAG, "Login ${loginId.take(12)} von Bridge ${bridgeKey.take(8)} entfernt (${chats.size} Chats gelöscht)")
    }

    /** Chats eines Logins; ältere ohne bekannten Login gehören dazu, wenn es im Netz dieser Bridge sonst keinen Login gibt. */
    suspend fun chatsOfLogin(login: NetLoginEntity): List<String> {
        val alone = net.loginsOf(login.bridgeKey).none { it.loginId != login.loginId && it.network == login.network }
        return net.netChatsOfLogin(login.bridgeKey, login.network, login.loginId, orphans = alone)
    }

    // ---------------------------------------------------------------- Eingang

    /** Ist [key] eine (gekoppelte oder gerade koppelnde) Bridge? */
    fun isBridge(key: String): Boolean = key in bridgeKeys

    /**
     * Net*-Payload von Kontakt [senderKey]. Nur von einer Bridge, die man selbst gekoppelt hat; jeder ihrer Inhalte bestätigt
     * die Kopplung. Liefert false, wenn der Absender keine Bridge ist (dann wie bei einer älteren Version still verworfen).
     */
    suspend fun onPayload(senderKey: String, p: Payload): Boolean {
        val bridge = net.bridge(senderKey) ?: run {
            Log.w(TAG, "${p::class.simpleName} von ${senderKey.take(8)} – keine gekoppelte Bridge, verworfen")
            return false
        }
        val now = System.currentTimeMillis()
        // Nur das NetResult einer gescheiterten Kopplung bestätigt sie nicht.
        val pairFailed = p is Payload.NetResult && p.id == PAIR_ID && !p.ok
        var b = bridge.copy(lastSeen = now)
        if (b.pairedAt == 0L && !pairFailed) {
            b = b.copy(pairedAt = now, pairError = null)
            Log.i(TAG, "Bridge ${senderKey.take(8)} gekoppelt")
        }
        // „Zuletzt gesehen“ erst nach einer Minute neu schreiben: bridges gehört zur Chatliste – jede Net-Payload ließ sie
        // sonst neu abfragen. Andere Änderungen (Kopplung) gleich.
        if (b.copy(lastSeen = bridge.lastSeen) != bridge || now - bridge.lastSeen >= IncomingHandler.LAST_SEEN_STEP_MS) net.upsertBridge(b)
        when (p) {
            is Payload.NetHello -> onHello(b, p)
            is Payload.NetResult -> onResult(b, p)
            is Payload.NetState -> onState(b, p)
            is Payload.NetLoginStep -> onLoginStep(b, p)
            is Payload.NetChat -> onChat(b, p)
            is Payload.NetChatGone -> {
                // Einladung in einen Space erledigt (angenommen, abgelehnt, zurückgezogen – Bridge-Link 1.27).
                invites?.netGone(NetIds.chat(b.key, p.chatId))
                repo.deleteChat(NetIds.chat(b.key, p.chatId), sync = false)
            }
            is Payload.NetGhost -> onGhost(b, p)
            is Payload.NetEvent -> onEvent(b, p, backfill = false)
            is Payload.NetBackfill -> {
                // Je [BACKFILL_CHUNK] Ereignisse eine Transaktion statt je Ereignis eine (bis 2000 je Payload) – jede ließe sonst
                // Chatliste und offenen Chat neu abfragen. Der Verlauf ist still: keine Benachrichtigung, kein Netz dazwischen.
                p.events.take(MAX_BACKFILL).chunked(BACKFILL_CHUNK).forEach { chunk ->
                    db.withWriteTransaction { chunk.forEach { onEvent(b, it.copy(chatId = p.chatId), backfill = true) } }
                }
                // Ältere Nachrichten auf Abruf (rückwärts): der Chat lädt nicht mehr.
                if (!p.forward && !p.more) _backfill.update { m -> m - NetIds.chat(b.key, p.chatId) }
            }
            is Payload.NetReceipt -> onReceipt(b, p)
            is Payload.NetAck -> onAck(b, p)
            is Payload.NetSync -> _sync.update { it + (b.key to SyncView(p.active, p.chats, p.chatsDone, p.messages, now)) }
            // Nur Geräte → Bridge; von einer Bridge sinnlos.
            else -> Unit
        }
        return true
    }

    private suspend fun onHello(b: BridgeEntity, h: Payload.NetHello) {
        net.upsertBridge(
            b.copy(
                version = h.version,
                gateway = h.gateway,
                upstream = json.encodeToString(MapSerializer(String.serializer(), String.serializer()), h.upstream),
                sourceUrl = h.sourceUrl,
                networks = json.encodeToString(ListSerializer(eu.threedns.meshup.mesh.protocol.NetNetwork.serializer()), h.networks),
                features = json.encodeToString(ListSerializer(String.serializer()), h.features),
                connected = h.connected,
                remoteOwner = h.owner.ifBlank { b.remoteOwner },
                // Sonst bliebe der Name aus dem Kopplungslink stehen, auch wenn der Betreiber das Gateway umbenennt.
                name = h.name.trim().take(MAX_BRIDGE_NAME).ifBlank { b.name },
            ),
        )
    }

    private suspend fun onResult(b: BridgeEntity, r: Payload.NetResult) {
        // Antwort auf einen eigenen Befehl, auf die jemand wartet.
        waiting.remove(r.id)?.let {
            it.complete(r)
            return
        }
        if (r.id.startsWith(FILE_RESULT)) {
            val fileId = r.id.removePrefix(FILE_RESULT)
            if (r.ok) {
                _mediaProblems.update { it - fileId }
                runCatching { transfers().startDownload(fileId) }
            } else {
                _mediaProblems.update { it + (fileId to MediaProblem(r.error?.code ?: "internal", mediaErrorText(r.error))) }
                // Nicht mehr auf dem Server: nicht weiter fragen, bis jemand „Beim Handy nachfordern“ wählt – am Computer gibt es
                // das nicht, ein von dort gewünschtes Medium wird deshalb gleich nachgefordert (einmal, [wantedByComputer]).
                if (r.error?.code == "media_expired") {
                    if (requestWhenExpired.remove(fileId)) requestMedia(fileId) else runCatching { transfers().pauseDownload(fileId) }
                }
            }
            return
        }
        when (r.id) {
            PAIR_ID -> if (!r.ok) {
                net.upsertBridge(b.copy(pairError = errorText(r.error)))
                Log.w(TAG, "Kopplung mit Bridge ${b.key.take(8)} abgelehnt: ${r.error?.code}")
            }
            LOGIN_START_ID, LOGIN_SUBMIT_ID -> if (!r.ok) {
                _logins.update { m -> m[b.key]?.let { m + (b.key to it.copy(error = errorText(r.error))) } ?: m }
            } else if (r.id == LOGIN_START_ID) {
                // Antwort {process}: Ab jetzt zählen nur noch Schritte dieses Vorgangs.
                val process = r.data?.let { runCatching { json.parseToJsonElement(it).jsonObject["process"]?.jsonPrimitive?.content }.getOrNull() }
                if (process != null) _logins.update { m -> m[b.key]?.let { m + (b.key to LoginSteps.onStarted(it, process)) } ?: m }
            }
            LOGOUT_ID -> if (!r.ok) Log.w(TAG, "Abmelden bei Bridge ${b.key.take(8)} fehlgeschlagen: ${r.error?.code}")
        }
    }

    private suspend fun onState(b: BridgeEntity, s: Payload.NetState) {
        val now = System.currentTimeMillis()
        val at = s.at.takeIf { it in 1..now } ?: now
        val old = net.login(b.key, s.login)
        // Entfernt (removeLogin) bzw. bei der Bridge schon gelöscht: nicht wieder anlegen (LoginRemoval).
        val key = "${b.key}/${s.login}"
        val removedAt = removedLogins[key]
        if (LoginRemoval.ignore(known = old != null, state = s.state, removedAt = removedAt, now = now)) return
        if (removedAt != null) removedLogins.remove(key)
        net.upsertLogin(
            NetLoginEntity(
                bridgeKey = b.key,
                loginId = s.login,
                network = s.network,
                remoteName = s.remoteName ?: old?.remoteName,
                remoteProfile = s.phone ?: old?.remoteProfile,
                state = s.state,
                stateError = s.error?.ifBlank { null },
                stateMessage = s.message?.ifBlank { null },
                // Seit Bridge-Link 1.1 meldet die Bridge den Zeitpunkt selbst; sonst schätzt die App ihn.
                phoneLastSeen = s.phoneLastSeen.takeIf { it in 1..now } ?: NetStatus.phoneLastSeenFor(s.error, at, old?.phoneLastSeen ?: 0),
                updatedAt = at,
            ),
        )
    }

    private fun onLoginStep(b: BridgeEntity, s: Payload.NetLoginStep) {
        // Neu angemeldet (auch dasselbe Konto kurz nach „Konto entfernen“): seine Zustände gelten wieder.
        if (s.type == "complete") s.loginId?.let { removedLogins.remove("${b.key}/$it") }
        _logins.update { m ->
            val view = m[b.key]
            val next = LoginSteps.onStep(view, s)
            if (next == null || next == view) m else m + (b.key to next)
        }
    }

    /**
     * [conv] (aus einem NetChat gebaut) mit dem, was nur dieses Gerät an einem Chat ändert, aus [current] – der Zeile, wie sie
     * jetzt in der Datenbank steht: letzte Nachricht und Aktivität, Zähler, Entwurf, gesperrt, archiviert. Stumm, angeheftet,
     * Favorit und Selbstlöschen kommen dagegen mit dem NetChat aus dem Netz und bleiben, wie [conv] sie hat.
     */
    private fun keepDeviceState(conv: ConversationEntity, current: ConversationEntity?): ConversationEntity =
        if (current == null) {
            conv
        } else {
            conv.copy(
                lastActivity = current.lastActivity,
                lastMessageId = current.lastMessageId,
                unreadCount = current.unreadCount,
                draft = current.draft,
                draftMentions = current.draftMentions,
                locked = current.locked,
                archived = current.archived,
            )
        }

    /** Bild eines Netz-Chats entfernen: nur diese beiden Spalten, an der Zeile von jetzt (nicht an einer früher gelesenen). */
    private suspend fun setAvatarState(id: String, path: String?, hash: String?) {
        db.withWriteTransaction { conversations.get(id)?.let { conversations.upsert(it.copy(avatarPath = path, avatarHash = hash)) } }
    }

    private suspend fun onChat(b: BridgeEntity, c: Payload.NetChat) {
        // Einladung in einen Space (Bridge-Link 1.27, spaceinvite.v1): kein Chat, sondern eine Anfrage im Reiter „Communitys“.
        c.invite?.let { inv ->
            onSpaceInvite(b, c, inv)
            return
        }
        val id = NetIds.chat(b.key, c.chatId)
        val existing = conversations.get(id)
        if (existing != null && existing.type != ConversationType.NETWORK) return
        val now = System.currentTimeMillis()
        val dm = c.kind == KIND_DM
        val peer = c.dmWith?.takeIf { dm }?.let { NetIds.ghost(b.key, c.network, it) }
        val local = c.userLocal
        val muted = local?.mutedUntil?.let { it == -1L || it > now }
        // Favorit im Netz (Bridge-Link 1.6): nur eine Änderung dort zählt – null = Bridge kennt die Favoriten nicht.
        val netFavorite = local?.favorite
        val conv = (existing ?: ConversationEntity(id = id, type = ConversationType.NETWORK, createdAt = now, lastActivity = 0)).copy(
            type = ConversationType.NETWORK,
            peerKey = peer,
            title = c.name?.takeIf { it.isNotBlank() }?.take(ChatRepository.MAX_NAME) ?: existing?.title,
            network = c.network,
            bridgeKey = b.key,
            remoteChatId = c.chatId,
            netKind = c.kind,
            parentId = c.parent?.let { NetIds.chat(b.key, it) },
            capabilities = c.caps ?: existing?.capabilities,
            disappearingMs = c.disappearingMs.coerceAtLeast(0),
            active = c.members.isEmpty() || c.members.any { NetIds.isOwner(it.id, b.remoteOwner) && it.membership == "join" },
            // NetChat ist immer der ganze Stand: ohne userLocal ist nichts gesetzt (auch nicht mehr stumm bzw. angeheftet).
            muted = muted ?: false,
            pinned = local?.pinned ?: false,
            netArchived = local?.archived ?: false,
            netLogin = c.login?.takeIf { it.isNotBlank() } ?: existing?.netLogin,
            netFavorite = netFavorite ?: existing?.netFavorite ?: false,
            favorite = NetChatState.favorite(existing?.favorite ?: false, existing?.netFavorite ?: false, netFavorite),
            // Seit Bridge-Link 1.14: alle Mitglieder, auch wenn die Liste gekürzt ist (0 = keine Angabe).
            netMemberCount = c.memberCount.coerceAtLeast(0),
            // Seit Bridge-Link 1.21 (block.v1): Kontakt im Netz blockiert – nur in Einzelchats.
            netBlocked = dm && c.blocked,
            // Communitys (community.v1, NetCommunity): nur Admins senden bzw. ändern die Info, Ankündigungsgruppe, ich Admin
            // (laut Bridge bzw. meiner Rolle in der Mitgliederliste – ältere Bridges kennen selfAdmin nicht), Beschreibung.
            netAnnounce = !dm && c.announce,
            netLocked = !dm && c.locked,
            netDefaultSub = c.defaultSub,
            netSelfAdmin = !dm && (c.selfAdmin || NetMembers.isAdmin(c.members.firstOrNull { NetIds.isOwner(it.id, b.remoteOwner) }?.role)),
            netTopic = c.topic?.trim()?.takeIf { it.isNotEmpty() }?.take(NetCommunity.MAX_TOPIC),
        ).let {
            // Schreibrechte (Bridge-Link 1.25, readonly.v1): darf ich hier schreiben, und wenn nicht, wer darf – null = unbekannt.
            NetWriteAccess.copyFrom(it, c)
        }
        val members = c.members.filter { it.membership == "join" }.take(MAX_MEMBERS).map { m ->
            val key = if (NetIds.isOwner(m.id, b.remoteOwner)) myKey else NetIds.ghost(b.key, c.network, m.id)
            // Admin auch als „owner“ o. Ä. (NetMembers.roleOf) – die Bridge nennt bisher „admin“ bzw. „member“.
            GroupMemberEntity(id, key, m.name.orEmpty().take(ChatRepository.MAX_NAME), admin = NetMembers.isAdmin(m.role), moderator = NetMembers.isModerator(m.role))
        }
        // Gebannte (Bridge-Link 1.14, etwa in Matrix-Räumen): Abschnitt „Gebannt“ der Gruppeninfo, in group_bans wie bei MeshUp-Gruppen.
        val banned = c.members.filter { it.membership == NetMembers.MEMBERSHIP_BAN && !NetIds.isOwner(it.id, b.remoteOwner) }.take(MAX_MEMBERS)
        // Meine Rolle laut Bridge (fehlt sie, darf ich vielleicht trotzdem – NetMembers.ownRole) und die Ghost-IDs zu x:-IDs,
        // die sich nicht umkehren lassen – beides für die Mitgliederverwaltung.
        ownRoles[id] = c.members.firstOrNull { NetIds.isOwner(it.id, b.remoteOwner) }?.role.orEmpty()
        val invitedNow = c.members.filter { it.membership == NetMembers.MEMBERSHIP_INVITE && !NetIds.isOwner(it.id, b.remoteOwner) }.take(MAX_MEMBERS).map { m ->
            Invited(NetIds.ghost(b.key, c.network, m.id), m.name.orEmpty().take(ChatRepository.MAX_NAME))
        }.distinctBy { it.key }
        _invited.update { if (invitedNow.isEmpty()) it - id else it + (id to invitedNow) }
        for (m in c.members.take(MAX_MEMBERS)) {
            if (NetIds.isOwner(m.id, b.remoteOwner)) continue
            val key = NetIds.ghost(b.key, c.network, m.id)
            if (NetIds.ghostIdOf(key) != m.id) memberGhosts[key] = m.id
        }
        // NetChat kommt oft unverändert (bei jedem Abgleich): nur schreiben, was sich geändert hat – jeder Schreibvorgang ließe
        // Chatliste und offenen Chat neu abfragen.
        db.withWriteTransaction {
            // Was seit dem Lesen von [existing] nur hier am Gerät geschah (neue Nachricht, Zähler, Entwurf, Sperre, Archiv), bleibt:
            // Die Zeile geht als Ganzes zurück, und diese Spalten kennt die Bridge nicht ([keepDeviceState]).
            val current = conversations.get(id)
            val row = keepDeviceState(conv, current)
            if (row != current) conversations.upsert(row)
            // Seit wann jemand zählt, wenn eigene Nachrichten erst blau werden, sobald alle gelesen haben (NetReceipts).
            val oldMembers = db.groups().members(id)
            val previous = oldMembers.associate { it.memberKey to it.joinedAt }
            val joined = NetReceipts.joinedAt(previous, members.map { it.memberKey }, mark = net.newestTimestamp(id) ?: 0)
            val newMembers = members.map { it.copy(joinedAt = joined[it.memberKey] ?: 0) }
            if (NetChatState.rowsChanged(oldMembers, newMembers) { it.memberKey }) {
                db.groups().deleteAll(id)
                if (newMembers.isNotEmpty()) db.groups().upsertAll(newMembers)
            }
            val oldBans = db.groups().bans(id)
            val bannedAt = oldBans.associate { it.memberKey to it.bannedAt }
            val newBans = banned.map { m ->
                val key = NetIds.ghost(b.key, c.network, m.id)
                GroupBanEntity(id, key, m.name.orEmpty().take(ChatRepository.MAX_NAME), bannedAt[key] ?: now)
            }
            if (NetChatState.rowsChanged(oldBans, newBans) { it.memberKey }) {
                db.groups().deleteBans(id)
                if (newBans.isNotEmpty()) db.groups().upsertBans(newBans)
            }
            // Im Netz als ungelesen markiert (etwa am Handy, Bridge-Link 1.6): wie „Als ungelesen markieren“ hier – der Chat
            // zählt als ungelesen (mindestens 1), bis man ihn liest. Im Netz aufgehoben: nur diese Markierung zurücknehmen
            // (Zähler zurück auf die ungelesenen Nachrichten), echtes Ungelesenes bleibt.
            if (local?.markedUnread == true) {
                conversations.markUnread(id)
            } else if (NetChatState.hasMarker(row.unreadCount, messages.unreadCount(id))) {
                conversations.recountUnread(id)
            }
        }
        // Neuer Stand gespeichert: Wer auf ihn wartet (Mitglieder-Aktion), schaut nach.
        chatVersions.update { it + (id to ((it[id] ?: 0L) + 1)) }
        // Teilnehmer, die die Bridge (noch) nicht als Ghost gemeldet hat: wenigstens mit dem Namen aus der Mitgliederliste. In
        // einem Zug und nur neue (IGNORE) – statt je Mitglied einer Abfrage und eines eigenen Schreibvorgangs (bis 1024).
        val ghosts = c.members.take(MAX_MEMBERS).filter { !NetIds.isOwner(it.id, b.remoteOwner) && !it.name.isNullOrBlank() }.map { m ->
            ExtContactEntity(NetIds.ghost(b.key, c.network, m.id), b.key, c.network, m.id, name = m.name, updatedAt = now)
        }
        if (ghosts.isNotEmpty()) db.withWriteTransaction { ghosts.chunked(ChatRepository.MAX_SQL_IDS).forEach { net.insertExtContactsIgnore(it) } }
        // Gelesen bis …: auf einem anderen Gerät bzw. im Netz gelesen.
        local?.readUpTo?.let { upTo -> find(upTo)?.let { markIncomingRead(conv, it.timestamp) } }
        // Profilbild: Gruppen haben ihr eigenes, Einzelchats zeigen das des Gegenübers (es kommt mit dessen NetGhost). Wird eine
        // Gruppe zum Einzelchat (Matrix: nur noch zwei Personen), geht das Gruppenbild.
        if (dm && existing?.peerKey == null && existing?.avatarPath != null) {
            media.deleteAvatar(avatarOwner(id))
            net.setChatAvatarPath(id, null)
            setAvatarState(id, path = null, hash = null)
        }
        if (!dm) {
            val uri = c.avatar?.takeIf { it.startsWith("mxc://") }
            val stamp = uri?.let { avatarStamp(it) }
            when {
                uri == null && existing?.avatarPath != null -> {
                    media.deleteAvatar(avatarOwner(id))
                    net.setChatAvatarPath(id, null)
                    setAvatarState(id, path = null, hash = null)
                }
                // Auch, wenn die Datei verloren ging – sonst stünde die Gruppe in Chatliste und „Senden an …“ für immer ohne Bild.
                uri != null && (existing?.avatarHash != stamp || existing?.avatarPath?.let { java.io.File(it).exists() } != true) -> {
                    db.withWriteTransaction { conversations.get(id)?.let { conversations.upsert(it.copy(avatarHash = stamp)) } }
                    fetchAvatar(b.key, uri, id) { path -> net.setChatAvatarPath(id, path) }
                }
            }
        } else if (peer != null) {
            net.extContact(peer)?.let { ensureAvatar(it) }
        }
    }

    /**
     * Einladung [inv] in den Space [c] (Bridge-Link 1.27): als Anfrage speichern (data.CommunityInvites.netInvite), ihr Bild holen.
     * Räume (keine Spaces) meldet die Bridge nie so; gibt es den Chat schon, ist es keine Einladung mehr.
     */
    private suspend fun onSpaceInvite(b: BridgeEntity, c: Payload.NetChat, inv: eu.threedns.meshup.mesh.protocol.NetInvite) {
        val store = invites ?: return
        if (c.kind != NetCommunity.KIND_SPACE) return
        val id = NetIds.chat(b.key, c.chatId)
        if (conversations.get(id) != null) return
        val now = System.currentTimeMillis()
        val inviter = inv.by?.takeIf { it.isNotBlank() && !NetIds.isOwner(it, b.remoteOwner) }?.let { NetIds.ghost(b.key, c.network, it) }
        val name = inv.byName?.trim()?.takeIf { it.isNotEmpty() }?.take(ChatRepository.MAX_NAME) ?: inviter?.let { net.extContact(it)?.name }.orEmpty()
        val row = store.netInvite(
            CommunityInviteEntity(
                id = id, communityId = id, outgoing = false, peerKey = inviter.orEmpty(), peerName = name,
                name = c.name?.trim()?.takeIf { it.isNotEmpty() }?.take(ChatRepository.MAX_NAME) ?: Strings.get(R.string.community_title),
                description = c.topic?.trim()?.takeIf { it.isNotEmpty() }?.take(NetCommunity.MAX_TOPIC),
                members = c.memberCount.coerceAtLeast(0), network = c.network, bridgeKey = b.key, remoteChatId = c.chatId,
                avatarUri = c.avatar?.takeIf { it.startsWith("mxc://") }, sentAt = inv.at.takeIf { it in 1..now } ?: now, until = 0, updatedAt = now,
            ),
        )
        val uri = row.avatarUri
        if (uri != null && (row.avatarPath == null || !java.io.File(row.avatarPath).exists())) {
            fetchAvatar(b.key, uri, eu.threedns.meshup.data.CommunityInvites.owner(id)) { path -> store.setNetAvatar(id, uri, path) }
        }
    }

    /**
     * Einladung in einen Space annehmen bzw. ablehnen (data.CommunityInvites.accept/decline): Befehl an die Bridge. "" = ging,
     * sonst die Meldung.
     */
    suspend fun answerSpaceInvite(row: CommunityInviteEntity, accept: Boolean): String {
        val bridge = row.bridgeKey ?: return errorText(null)
        val chat = row.remoteChatId ?: return errorText(null)
        val r = command(
            bridge,
            if (accept) NetCommunity.INVITE_ACCEPT else NetCommunity.INVITE_DECLINE,
            buildJsonObject { put("chatId", chat) },
            timeoutMs = NetCommunities.TIMEOUT_MS,
        )
        return if (r?.ok == true) "" else errorText(r?.error)
    }

    private suspend fun onGhost(b: BridgeEntity, g: Payload.NetGhost) {
        val id = NetIds.ghost(b.key, g.network, g.ghostId)
        val old = net.extContact(id)
        val avatar = g.avatar?.takeIf { it.isNotBlank() }
        // Neues Profilbild: das alte bleibt bis zum neuen stehen, wird aber neu geholt.
        val avatarChanged = avatar != old?.avatar
        val info = g.infoAt > 0
        val contact = ExtContactEntity(
            id = id,
            bridgeKey = b.key,
            network = g.network,
            remoteUserId = g.ghostId,
            name = g.name?.takeIf { it.isNotBlank() }?.take(ChatRepository.MAX_NAME) ?: old?.name,
            avatar = avatar,
            identifiers = json.encodeToString(ListSerializer(String.serializer()), g.identifiers.take(16)),
            isBot = g.isBot,
            linkedContactKey = old?.linkedContactKey,
            updatedAt = System.currentTimeMillis(),
            avatarPath = if (avatar == null) null else old?.avatarPath,
            // Info nur übernehmen, wenn die Bridge sie abgefragt hat (sonst bleibt der letzte Stand).
            about = if (info) g.about?.take(MAX_ABOUT) else old?.about,
            aboutAt = if (info) g.aboutAt.coerceAtLeast(0) else old?.aboutAt ?: 0,
            business = if (info) g.business?.take(ChatRepository.MAX_NAME) else old?.business,
            // Der Online-Status (Bridge-Link 1.4) kann Neueres wissen als die letzte Abfrage.
            lastSeen = if (info) maxOf(g.lastSeen.coerceAtLeast(0), old?.lastSeen ?: 0) else old?.lastSeen ?: 0,
            infoAt = if (info) g.infoAt else old?.infoAt ?: 0,
        )
        net.upsertExtContact(contact)
        if (avatar == null && old?.avatarPath != null) media.deleteAvatar(avatarOwner(id))
        // Profilbild gleich holen, wenn der Kontakt in der Chatliste steht (Einzelchat) – sonst erst, wenn er gezeigt wird
        // (Teilnehmer der Gruppeninfo, Absender im Verlauf und neuer Nachrichten einer Netz-Gruppe, siehe NetAvatars).
        // Hatte er schon ein Bild, auch ohne Chat neu holen: ensureAvatar ließe die alte Datei sonst für immer stehen (sie
        // existiert ja), auch in „Neuer Chat“ und beim späteren Öffnen eines Chats. Beim ersten Abgleich lädt das nichts.
        if (avatar != null && (avatarChanged || old?.avatarPath == null) && (net.chatWith(id) != null || old?.avatarPath != null)) {
            ensureAvatar(contact, force = true)
        }
    }

    /** Absender eines Ereignisses: das eigene Konto oder die x:-ID des Ghosts. */
    private fun senderOf(b: BridgeEntity, ev: Payload.NetEvent, network: String): String =
        if (ev.fromMe || NetIds.isOwner(ev.sender, b.remoteOwner)) myKey else NetIds.ghost(b.key, ev.network.ifBlank { network }, ev.sender)

    private suspend fun onEvent(b: BridgeEntity, ev: Payload.NetEvent, backfill: Boolean) {
        val convId = NetIds.chat(b.key, ev.chatId)
        val conv = conversations.get(convId)?.takeIf { it.type == ConversationType.NETWORK } ?: placeholderChat(b, ev, convId)
        // Login nachtragen, solange NetChat ihn noch nicht genannt hat (etwa der Status-Chat, der sich selten ändert).
        if (conv.netLogin == null && !ev.login.isNullOrBlank()) net.fillNetLogin(conv.id, ev.login)
        val sender = senderOf(b, ev, conv.network.orEmpty())
        val inner = ev.inner?.let { runCatching { Codec.decodePayload(it) }.getOrNull() }
        if (conv.netKind == NetStories.KIND_STATUS || inner is Payload.Story) {
            onStatusEvent(b, conv, ev, inner, sender)
            if (ev.fromMe && ev.txn != null) finishOp(ev.txn, ok = true, error = null)
            return
        }
        val quiet = backfill || ev.silent
        // Anruf im Netz (Bridge-Link 1.9): der Hinweis daneben ist nur für ältere Versionen.
        ev.call?.let { call ->
            onCall(b, conv, ev, call, sender, quiet)
            return
        }
        // Erwähnungen (Bridge-Link 1.13, mentions.v1): IDs der Bridge → wie in der App (x:-ID bzw. das eigene Konto).
        val network = ev.network.ifBlank { conv.network ?: NETWORK_FALLBACK }
        when (inner) {
            // Einmal-Ansicht (Bridge-Link 1.21, viewonce.v1): Medium aus viewOnce wie bei MeshUp-Kontakten (ViewOnce.unwrap);
            // steckt nicht genau eins drin, bleibt der Hinweis für ältere Versionen als Text.
            is Payload.Message -> eu.threedns.meshup.data.ViewOnce.unwrap(inner).let { plain ->
                onMessage(conv, ev, plain ?: inner, sender, quiet, backfill, fromNet(b, network, inner.mentions), once = inner.viewOnce.takeIf { plain != null })
            }
            is Payload.Edit -> onEdit(conv, ev, inner, sender, fromNet(b, network, inner.mentions))
            is Payload.Delete -> onDelete(conv, ev, inner, sender)
            is Payload.Reaction -> onReaction(conv, ev, inner, sender, quiet)
            is Payload.Vote -> onVote(conv, ev, inner, sender)
            is Payload.ChatTimer -> {
                conversations.setDisappearing(conv.id, inner.disappearingMs.coerceAtLeast(0))
                if (!backfill) repo.addSystemMessage(conv.id, ChatRepository.timerText(if (sender == myKey) null else repo.displayName(sender), inner.disappearingMs))
            }
            // Einmal-Ansicht, die nur am Handy aufgeht (Bridge-Link 1.28): als Zeile vom Absender, nicht als Systemhinweis.
            null -> ev.notice?.let { n ->
                if (n.kind == NOTICE_VIEW_ONCE_ELSEWHERE) onViewOnceElsewhere(conv, ev, sender, quiet, backfill) else onNotice(conv, ev, n, quiet)
            }
            else -> Log.d(TAG, "Netz-Ereignis ${inner::class.simpleName} wird noch nicht gezeigt")
        }
        if (ev.fromMe && ev.txn != null) finishOp(ev.txn, ok = true, error = null)
    }

    /**
     * Ereignis im Status-Chat (P6): Status eines Kontakts → bei den Status ablegen; Echo eines eigenen (txn = Status-ID) →
     * mit der Ereignis-ID verknüpfen; eigener ohne txn (status.own: im Netz selbst gepostet, etwa am Handy) → als eigener
     * Status „in WhatsApp gepostet“; gelöscht → weg. Anderes (Hinweise) zeigt der Status-Chat nicht – er steht nicht in
     * der Chatliste.
     */
    private suspend fun onStatusEvent(b: BridgeEntity, conv: ConversationEntity, ev: Payload.NetEvent, inner: Payload?, sender: String) {
        val network = ev.network.ifBlank { conv.network ?: NETWORK_FALLBACK }
        when (inner) {
            is Payload.Story -> if (sender == myKey && ev.txn != null) {
                stories.linkNet(ev.txn, conv.id, ev.eventId)
            } else {
                stories.receiveNet(b.key, sender, network, conv.id, ev.eventId, ev.at, inner)
                // Profilbild des Verfassers für die Statusliste holen, falls es fehlt.
                if (sender != myKey) net.extContact(sender)?.let { ensureAvatar(it) }
            }
            is Payload.Delete -> stories.receiveNetDelete(conv.id, inner.ids)
            else -> Log.d(TAG, "Ereignis im Status-Chat übergangen: ${inner?.let { it::class.simpleName } ?: ev.notice?.kind}")
        }
    }

    /** Ereignis in einem Chat, den die Bridge (noch) nicht gemeldet hat: vorläufiger Netz-Chat, NetChat ergänzt ihn. */
    private suspend fun placeholderChat(b: BridgeEntity, ev: Payload.NetEvent, id: String): ConversationEntity {
        val now = System.currentTimeMillis()
        val conv = ConversationEntity(
            id = id,
            type = ConversationType.NETWORK,
            createdAt = now,
            lastActivity = 0,
            network = ev.network.ifBlank { null },
            bridgeKey = b.key,
            remoteChatId = ev.chatId,
        )
        conversations.insertIgnore(conv)
        return conversations.get(id) ?: conv
    }

    /** Nachricht über ihre ID (Ereignis-ID) oder – eigene, noch unbestätigte – über ihre Kennung. */
    private suspend fun find(id: String): MessageEntity? = messages.get(id) ?: net.byTxn(id)

    private fun timeOf(at: Long, now: Long): Long = at.takeIf { it > 0 }?.coerceAtMost(now) ?: now

    /**
     * Erwähnungen aus dem Netz ([Payload.Message.mentions] mit IDs der Bridge) → IDs wie in der App: der Besitzer der Bridge
     * wird das eigene Konto, ein Ghost seine x:-ID, „*“ (alle) bleibt; anderes fällt weg.
     */
    private fun fromNet(b: BridgeEntity, network: String, mentions: List<Mention>): List<Mention> = mentions.mapNotNull { m ->
        when {
            m.id == Mention.ALL -> m
            NetIds.isOwner(m.id, b.remoteOwner) -> m.copy(id = myKey)
            NetIds.isGhostId(m.id) -> m.copy(id = NetIds.ghost(b.key, network, m.id))
            else -> null
        }
    }

    /**
     * Erwähnungen der App (x:-IDs, das eigene Konto, „*“) → IDs der Bridge des Chats [conv] (Ghost-IDs aus NetChat.members,
     * Besitzer-ID für mich). Wen die Bridge nicht kennt, der fällt weg – sein „@Name“ steht trotzdem im Text.
     */
    private suspend fun toNet(conv: ConversationEntity, mentions: List<Mention>): List<Mention> {
        if (mentions.isEmpty()) return mentions
        val owner = conv.bridgeKey?.let { net.bridge(it) }?.remoteOwner.orEmpty()
        return mentions.mapNotNull { m ->
            when {
                m.id == Mention.ALL -> m
                m.id == myKey -> owner.takeIf { it.isNotEmpty() }?.let { m.copy(id = it) }
                NetIds.isExternal(m.id) -> (net.extContact(m.id)?.remoteUserId ?: NetIds.ghostIdOf(m.id))?.let { m.copy(id = it) }
                else -> null
            }
        }
    }

    private suspend fun onMessage(
        conv: ConversationEntity,
        ev: Payload.NetEvent,
        m: Payload.Message,
        sender: String,
        quiet: Boolean,
        backfill: Boolean,
        mentions: List<Mention> = emptyList(),
        /** Einmal-Ansicht (NetViewOnce): das Medium steckt schon in [m], hier nur die Angaben dazu. */
        once: eu.threedns.meshup.mesh.protocol.ViewOnceMedia? = null,
    ) {
        val now = System.currentTimeMillis()
        val viewOnce = once != null
        // Echo einer eigenen Sendung (von hier oder einem anderen eigenen Gerät): Ereignis-ID übernehmen, „gesendet“ (ownEcho).
        if (ev.fromMe && ev.txn != null) {
            ownEcho(ev, net.byTxn(ev.txn))?.let { mine ->
                rekey(mine.id, ev.eventId)
                net.advance(ev.eventId, MessageStatus.SENT)
                return
            }
        }
        if (messages.get(ev.eventId) != null) return
        // Netz-Gruppe: Bild des Absenders holen, falls es fehlt – für die Benachrichtigung (onGhost lädt es gleich nur bei
        // Einzelchats; den offenen Verlauf versorgt der Chat selbst). Nicht beim Nachladen älterer Nachrichten und nicht in
        // stummen Chats (siehe NetAvatars.fetchOnArrival).
        if (NetAvatars.fetchOnArrival(conv.peerKey == null, sender == myKey, quiet, conv.muted)) net.extContact(sender)?.let { ensureAvatar(it) }
        val plain = m.file == null && m.image == null && m.audio == null
        val location = m.location?.takeIf { plain && it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
        // Umfrage und Karten (P7) wie in MeshUp-Chats: nur als reine Nachricht, sonst bleibt der lesbare Text.
        val pollOptions = m.poll?.takeIf { plain && location == null && !m.text.isNullOrBlank() }?.let { Polls.cleanOptions(it.options) }
        val card = if (plain && location == null && pollOptions == null && (m.vcard != null || m.ics != null)) Cards.receive(m.vcard, m.ics, CardPhotos::windowsZone) else null
        // Einladung in eine Gruppe (Bridge-Link 1.28, groupinvite.v1): Karte mit „Beitreten“ statt des Hinweistexts der Bridge.
        val invite = if (plain && location == null && pollOptions == null && card == null) NetGroupInvites.accept(m.groupInvite) else null
        val text = when {
            invite != null -> NetGroupInvites.summary(invite, inviteLabel(conv.network, invite.parent))
            card != null -> card.summary
            pollOptions != null -> m.text?.trim()?.take(Polls.MAX_QUESTION)
            location != null -> locationText(location, m.text)
            m.poll != null -> listOfNotNull(m.text?.let { "📊 $it" }, m.poll.options.joinToString(" / ").takeIf { it.isNotEmpty() }).joinToString("\n")
            else -> m.text
        }?.take(ChatRepository.MAX_TEXT)
        // Medien (P5): Bild bzw. Sprachnachricht in der Nachricht, größere als Datei-Angebot des Gateways (oft ohne
        // Prüfsummen – die Bridge holt es erst auf Abruf). Der Verlauf lädt nie von selbst.
        val fileId = m.file?.let { offer ->
            // Eigene Einmal-Ansicht (vom Handy im Netz): lässt sich hier nicht öffnen – nicht von selbst laden.
            val auto = !backfill && settings.settings.value.netMediaAuto && offer.size <= IncomingHandler.AUTO_DOWNLOAD_BYTES && !(viewOnce && sender == myKey)
            transfers().registerIncoming(offer, ev.eventId, auto, verifyByKey = offer.hashes.isEmpty())
        }
        val voice = m.audio != null && m.audio.size <= MediaFiles.MAX_VOICE_BYTES
        val voiceFile = fileId != null && VoiceLimits.isVoiceFile(m.file.mime, m.file.size, m.audioDurationMs, inlineAudio = m.audio != null)
        val mediaPath = when {
            voice -> media.saveVoice(ev.eventId, m.audio)
            m.image != null -> media.saveMessageImage(ev.eventId, m.image)
            m.file?.thumbnail != null && m.file.thumbnail.size <= MAX_THUMBNAIL && !voiceFile -> media.saveThumbnail(ev.eventId, m.file.thumbnail)
            card != null -> media.saveCard(ev.eventId, card.data, contact = card.kind == MessageKind.CONTACT)
            // Bild der Gruppe einer Einladung (die Karte zeigt es, die Art bleibt Text).
            invite != null -> m.groupInvite?.thumbnail?.takeIf { it.size <= NetGroupInvites.MAX_THUMBNAIL }?.let { media.saveThumbnail(ev.eventId, it) }
            else -> null
        }
        if (text.isNullOrBlank() && location == null && mediaPath == null && fileId == null) return
        // Sticker aus dem Netz (Gateway, sticker.v1): nur mit Bild bzw. Datei-Angebot – sonst bleibt es ein Bild bzw. Text.
        val sticker = if (!viewOnce && !voice && !voiceFile && card == null) eu.threedns.meshup.data.Stickers.accept(m.sticker, m.image, m.file?.takeIf { fileId != null }) else null
        // Linkvorschau aus dem Netz (Bridge-Link 1.7, preview.v1): nur an reinem Text, wie in MeshUp-Chats. Das Vorschaubild
        // von WhatsApp kann größer sein als die eigenen – dann hier verkleinern.
        val link = m.link?.takeIf {
            plain && location == null && pollOptions == null && card == null && !text.isNullOrBlank() && it.url.length <= MAX_LINK_URL &&
                LinkPreviewParser.httpUrl(it.url) != null && (!it.title.isNullOrBlank() || !it.description.isNullOrBlank() || it.image != null)
        }
        val linkImagePath = link?.image?.let { if (it.size <= MAX_LINK_IMAGE) it else LinkPreviewImages.fitOrNull(it) }?.let { media.saveLinkImage(ev.eventId, it) }
        // Antwort auf einen Status (P6): auf einen eigenen (vom Kontakt) bzw. auf den eines Kontakts (eigene Antwort, etwa
        // von einem anderen eigenen Gerät) – dann zeigt die Blase das Status-Zitat statt eines Zitats.
        val story = m.replyTo?.let { stories.byNetEvent(it) }
        val fromMe = sender == myKey
        // Thread (Bridge-Link 1.17, thread.v1, data.Threads): Ereignis-ID der Wurzel → lokale ID; keine verschachtelten Threads.
        // Kommt sie, zeigt die App den Thread – auch ohne caps.thread (die Daten gewinnen).
        val thread = Threads.incoming(m.thread, ev.eventId, story = story != null)?.let { root -> Threads.normalize(root, find(root)) }
        val reply = if (story != null) null else m.replyTo?.let { find(it)?.id ?: it }
        // Wie in MeshUp-Chats (LiveRead): Mitgelesenes erst ungelesen (ohne Zähler) speichern, damit markRead es bestätigt –
        // im offenen Thread bzw. in der offenen Haupt-Timeline.
        val arrival = liveRead.arrival(conv.id, thread)
        val read = fromMe || backfill
        // Album aus dem Netz (Bridge-Link 1.8, album.v1): nur Fotos und Videos; spätere Teile reihen sich neben die
        // schon empfangenen desselben Absenders ein.
        val album = m.album?.takeIf { albumOk(it) && !viewOnce && (mediaPath != null || fileId != null) && !voice && !voiceFile && card == null && sticker == null }
        val timestamp = albumTimestamp(album?.let { messages.albumMember(conv.id, it.id, sender) }, album?.index ?: 0, timeOf(ev.at, now))
        // Erwähnungen nur in Netz-Gruppen und nur am Text der Nachricht (nicht an Standort, Umfrage, Karte).
        val spans = if (conv.peerKey == null && card == null && pollOptions == null && location == null && m.poll == null && sticker == null) Mentions.clean(mentions, text) else emptyList()
        // Eigene Emoji des Netzes (Steam-Emoticons, Discord-/Matrix-Emoji): ebenso nur am Text bzw. an der Bildunterschrift, wie er
        // kam – nur hier, aus Netz-Chats; von MeshUp-Kontakten überliest die App sie (IncomingHandler).
        val emojis = if (card == null && pollOptions == null && location == null && m.poll == null && sticker == null) customEmojis(m.emojis, text) else null
        val entity = MessageEntity(
            id = ev.eventId,
            conversationId = conv.id,
            senderKey = sender,
            outgoing = fromMe,
            kind = when {
                // Einmal-Ansicht: ein großes Foto (Angebot mit image/…) bleibt ein Foto.
                once != null -> NetViewOnce.kind(once, voice || voiceFile)
                voiceFile -> MessageKind.VOICE
                fileId != null -> MessageKind.FILE
                voice -> MessageKind.VOICE
                // Vor dem Foto: Auch die Karte bzw. das Bild einer Einladung liegt als Datei in mediaPath.
                invite != null -> MessageKind.TEXT
                card != null -> card.kind
                mediaPath != null -> MessageKind.IMAGE
                location != null -> MessageKind.LOCATION
                pollOptions != null -> MessageKind.POLL
                else -> MessageKind.TEXT
            },
            // Der Text eines Stickers ist nur der Hinweis für ältere Versionen (Lottie: „Sticker“).
            text = text.takeIf { sticker == null },
            mediaPath = mediaPath,
            mediaWidth = if (fileId != null && !voiceFile) m.file.width else m.imageWidth,
            mediaHeight = if (fileId != null && !voiceFile) m.file.height else m.imageHeight,
            mediaDuration = when {
                voice -> m.audioDurationMs.coerceIn(0, 30 * 60_000)
                voiceFile -> m.audioDurationMs.coerceIn(0, VoiceLimits.MAX_RECEIVED_MS)
                fileId != null -> m.file.durationMs.coerceAtLeast(0)
                else -> 0
            },
            fileId = fileId,
            waveform = if (voice || voiceFile) m.waveform?.take(WAVEFORM_MAX)?.toByteArray() else null,
            // Eigene Sprachnachrichten (vom Handy im Netz bzw. aus dem Verlauf) gelten als gehört.
            played = fromMe || backfill,
            replyToId = reply,
            storyId = story?.id,
            timestamp = timestamp,
            sentAt = ev.at.takeIf { it > 0 } ?: timestamp,
            status = if (fromMe) MessageStatus.SENT else MessageStatus.DELIVERED,
            read = read,
            forwarded = m.forwarded,
            latitude = location?.lat.takeIf { mediaPath == null && fileId == null },
            longitude = location?.lon.takeIf { mediaPath == null && fileId == null },
            accuracy = location?.accuracy?.coerceIn(0f, 100_000f) ?: 0f,
            // Live-Standort im Netz: nur die Startposition – gekennzeichnet, nie „live“ (die Positionen sieht nur das Netz).
            liveUntil = if (location?.liveInNetwork == true) LIVE_IN_NETWORK else 0,
            locationUpdatedAt = if (location != null) timestamp else 0,
            expiresAt = if (m.expiresInMs > 0) timestamp + m.expiresInMs.coerceAtMost(MAX_TIMER_MS) else 0,
            netTxn = ev.txn,
            linkUrl = link?.url,
            linkTitle = link?.title?.trim()?.take(LinkPreview.MAX_TITLE_LENGTH)?.ifEmpty { null },
            linkDescription = link?.description?.trim()?.take(LinkPreview.MAX_DESCRIPTION_LENGTH)?.ifEmpty { null },
            linkImagePath = linkImagePath,
            albumId = album?.id,
            albumIndex = album?.index ?: 0,
            // Videonotiz aus dem Netz (WhatsApp „PTV“), sobald das Gateway das Kennzeichen am Datei-Angebot mitschickt.
            videoNote = fileId != null && eu.threedns.meshup.files.VideoNote.accepts(m.file, voiceFile, viewOnce),
            gif = fileId != null && eu.threedns.meshup.files.GifMedia.acceptsVideo(m.file, voiceFile, viewOnce),
            viewOnce = viewOnce,
            mentions = Mentions.encode(spans),
            // Ich bin gemeint (mein Konto bzw. „@alle“) – auf jedem eigenen Gerät gleich, die Bridge nennt sie alle gleich.
            mentionsMe = !fromMe && repo.mentionsMe(conv, spans),
            sticker = sticker?.let(eu.threedns.meshup.data.Stickers::encode),
            threadRootId = thread,
            replyFallback = Threads.fallback(m.replyFallback, reply, thread),
            emojis = emojis,
            netInvite = invite?.let(NetGroupInvites::encode),
        )
        var inserted = false
        db.withWriteTransaction {
            if (messages.insertIgnore(entity) != -1L) {
                inserted = true
                if (!read && arrival != LiveRead.Arrival.READ) conversations.incrementUnread(conv.id)
                if (pollOptions != null) db.polls().insert(PollEntity(entity.id, Polls.encodeOptions(pollOptions), m.poll.multiple))
            }
            // Verlauf kommt nicht unbedingt in der richtigen Reihenfolge: zuletzt ist die neueste Nachricht.
            conversations.setLast(conv.id, messages.latestId(conv.id), timestamp)
        }
        if (!inserted) {
            media.delete(mediaPath)
            media.delete(linkImagePath)
            return
        }
        // Einmal-Ansicht: Grenze laut Netz für die Anzeige merken (nur im Speicher).
        once?.let { viewLimits.put(entity.id, it) }
        // Ohne brauchbare Wellenform: aus der Tondatei nachrechnen; lange Sprachnachricht schon da → gleich abspielbar.
        if ((voice || voiceFile) && !viewOnce) repo.voiceWaves.request(entity)
        if (voiceFile) repo.materializeVoices(fileId)
        if (fromMe) return
        when {
            // Mitgelesen: gleich gelesen – „gelesen bis …“ (NetRead) gebündelt an die Bridge, sofern Lesebestätigungen an sind.
            !backfill && arrival == LiveRead.Arrival.READ -> liveRead.readSoon(conv.id, thread)
            // Offen, aber man liest weiter oben: ungelesen ohne Benachrichtigung.
            !backfill && arrival == LiveRead.Arrival.SILENT -> Unit
            !quiet -> notifier.notifyConversation(conv.id)
        }
    }

    private suspend fun onEdit(conv: ConversationEntity, ev: Payload.NetEvent, e: Payload.Edit, sender: String, mentions: List<Mention> = emptyList()) {
        val m = find(e.id)?.takeIf { it.conversationId == conv.id && !it.deleted } ?: return
        // Nur der Absender bearbeitet (die Bridge prüft das im Netz; hier gegen Verwechslungen).
        if (m.senderKey != sender) return
        val editedAt = e.editedAt.takeIf { it > 0 } ?: ev.at
        if (editedAt <= m.editedAt) return
        val text = e.text.take(ChatRepository.MAX_TEXT)
        // Neues Medium (Bridge-Link 1.22, editmedia.v1): etwa die HD-Fassung, die WhatsApp nach dem Foto schickt.
        val current = if (e.hasMedia && replaceMedia(m, e)) find(m.id) ?: return else m
        // Eigene Emoji des Netzes: Die Bearbeitung ersetzt sie (an Karten, Umfragen und Standorten gibt es keine).
        val emojis = if (current.kind == MessageKind.TEXT || current.kind == MessageKind.IMAGE || current.kind == MessageKind.FILE) customEmojis(e.emojis, text) else null
        // Nur nachgereicht (hideEdited – HD-Fassung, später entschlüsselt): der neue Text, aber nicht „bearbeitet“.
        repo.applyEdit(current, text, if (e.hideEdited) m.editedAt else editedAt, mentions, emojis)
        if (!m.outgoing && !e.hideEdited) notifier.onMessagesEdited(conv.id, listOf(m.id))
    }

    /**
     * Neues Medium einer Bearbeitung (Payload.Edit mit image bzw. file, Bridge-Link 1.22 editmedia.v1 – etwa die HD-Fassung eines
     * WhatsApp-Fotos; was daraus wird, sagt [NetMediaEdit]). true = ersetzt.
     */
    private suspend fun replaceMedia(m: MessageEntity, e: Payload.Edit): Boolean {
        val offer = e.file
        val plan = NetMediaEdit.plan(m, e, thumbnailOk = offer?.thumbnail?.let { it.size <= MAX_THUMBNAIL } == true) ?: return false
        val fileId = offer?.let {
            val auto = settings.settings.value.netMediaAuto && it.size <= IncomingHandler.AUTO_DOWNLOAD_BYTES
            transfers().registerIncoming(it, m.id, auto, verifyByKey = it.hashes.isEmpty()) ?: return false
        }
        val mediaPath = when (plan.preview) {
            NetMediaEdit.Preview.IMAGE -> media.saveMessageImage(m.id, e.image!!)
            NetMediaEdit.Preview.KEEP -> m.mediaPath
            NetMediaEdit.Preview.THUMBNAIL -> media.saveThumbnail(m.id, offer!!.thumbnail!!)
            NetMediaEdit.Preview.NONE -> null
        }
        if (!repo.applyMediaEdit(m, plan.kind, mediaPath, plan.width, plan.height, plan.durationMs, fileId, plan.gif)) {
            if (mediaPath != m.mediaPath) media.delete(mediaPath)
            fileId?.let { transfers().deleteUnreferenced(listOf(it)) }
            return false
        }
        Log.d(TAG, "Netz: neues Medium für ${m.id.take(10)} (${offer?.let { "Angebot ${it.size} Byte" } ?: "Foto"}${if (e.hideEdited) ", nachgereicht" else ""})")
        return true
    }

    /**
     * Eigene Emoji des Netzes an einem Text (Payload.Message.emojis bzw. Edit.emojis, nur vom Gateway): geprüft und die Bilder
     * gespeichert ([CustomEmojis]) – als JSON für messages.emojis, null = keine. Was sich nicht prüfen oder dekodieren lässt,
     * fällt weg; der Text mit „:name:“ bleibt.
     */
    private fun customEmojis(list: List<eu.threedns.meshup.mesh.protocol.CustomEmoji>, text: String?): String? {
        if (list.isEmpty()) return null
        return CustomEmojis.encode(CustomEmojis.store(CustomEmojis.accept(list, text), media::saveCustomEmoji))
    }

    /** Bild einer Reaktion mit eigenem Emoji des Netzes (Payload.Reaction.emojiImage) gespeichert; null = keins bzw. unbrauchbar. */
    private fun reactionImage(image: ByteArray?): String? {
        val mime = CustomEmojis.imageMime(image) ?: return null
        return runCatching { media.saveCustomEmoji(image!!, mime) }.getOrNull()?.file
    }

    /**
     * Bild eines eigenen Emojis, mit dem schon jemand auf [messageId] reagiert hat ([emoji] = Kurzname) – für die eigene Reaktion
     * mit demselben Kurznamen (mitgemacht); null = keins.
     */
    private suspend fun knownReactionImage(messageId: String, emoji: String): String? =
        if (emoji.isEmpty()) null else db.reactions().forMessage(messageId).firstOrNull { it.emoji == emoji && it.emojiImage != null }?.emojiImage

    private suspend fun onDelete(conv: ConversationEntity, ev: Payload.NetEvent, d: Payload.Delete, sender: String) {
        val list = d.ids.take(MAX_IDS).mapNotNull { find(it) }.filter { it.conversationId == conv.id && !it.deleted }
        if (list.isEmpty()) return
        // Eigene wie im eigenen Löschen; die anderer (auch Admin-Löschen im Netz) zeigen „gelöscht“.
        val (own, others) = list.partition { it.outgoing }
        if (own.isNotEmpty()) repo.applyDeletedForEveryone(own)
        // Mit dem ganzen Inhalt: Foto bzw. Sprachnachricht, Vorschau- und Linkbild, die Datei (sonst bliebe sie gewünscht und
        // würde weiter angefragt), Linktexte, Standort, Erwähnungen.
        repo.applyDeletedByOthers(others)
        if (others.isNotEmpty()) notifier.onMessagesDeleted(conv.id, others.map { it.id })
        Log.d(TAG, "Netz: ${list.size} Nachricht(en) gelöscht (von ${if (sender == myKey) "mir" else "Kontakt"})")
    }

    /**
     * Reaktion im Netz-Chat. Auf eine eigene Nachricht von jemand anderem: Benachrichtigung wie in MeshUp-Chats
     * ([Notifier.notifyReaction]) – nicht im Verlauf, nicht still und nicht, solange man den Chat vor sich hat.
     */
    private suspend fun onReaction(conv: ConversationEntity, ev: Payload.NetEvent, r: Payload.Reaction, sender: String, quiet: Boolean) {
        val m = find(r.messageId)?.takeIf { it.conversationId == conv.id } ?: return
        val at = r.at.takeIf { it > 0 } ?: ev.at
        val existing = db.reactions().get(m.id, sender)
        if (existing != null && existing.at > at) return
        if (r.emoji.isEmpty()) {
            db.reactions().delete(m.id, sender)
            // Zurückgenommen: Die Benachrichtigung darüber verschwindet.
            if (existing != null) notifier.onReactionRemoved(conv.id, m.id, sender)
            return
        }
        // Eigenes Emoji des Netzes (Gateway): Der Kurzname bleibt die Kennung – länger als ein gewöhnliches Emoji.
        val image = r.emojiImage?.let(::reactionImage)
        val emoji = r.emoji.take(if (r.emojiImage != null) CustomEmojis.MAX_NAME else 16)
        db.reactions().upsert(ReactionEntity(m.id, sender, emoji, at, image ?: r.emojiImage?.let { knownReactionImage(m.id, emoji) }))
        if (m.outgoing && sender != myKey && existing?.emoji != emoji && !quiet && liveRead.arrival(conv.id) == LiveRead.Arrival.NOTIFY) {
            notifier.notifyReaction(conv.id, sender, emoji, eu.threedns.meshup.notifications.reactionPreview(m), m.id)
        }
    }

    /**
     * Stimme in einer Umfrage des Chats ([Payload.Vote] mit dem Index der Antworten; das Gateway übersetzt die IDs des
     * Netzes): vollständige Auswahl je Person, leer = zurückgezogen, nur neuere ersetzen ältere.
     */
    private suspend fun onVote(conv: ConversationEntity, ev: Payload.NetEvent, v: Payload.Vote, sender: String) {
        val m = find(v.pollId)?.takeIf { it.conversationId == conv.id && it.kind == MessageKind.POLL && !it.deleted } ?: return
        val at = v.at.takeIf { it > 0 } ?: ev.at
        db.withWriteTransaction<Unit> {
            val poll = db.polls().get(m.id) ?: return@withWriteTransaction
            if (v.choices.size > Polls.MAX_OPTIONS || !Polls.validChoices(v.choices, poll.optionList().size, poll.multiple)) return@withWriteTransaction
            val existing = db.polls().vote(m.id, sender)
            if (existing != null && existing.at > at) return@withWriteTransaction
            db.polls().upsertVote(PollVoteEntity(m.id, sender, Polls.encodeChoices(v.choices), at))
        }
    }

    /** Text unter einem Standort: Name, Anschrift und Beschriftung (ohne den alten Rückfalltext „📍 Standort: …“). */
    private fun locationText(l: eu.threedns.meshup.mesh.protocol.LocationInfo, text: String?): String? =
        listOfNotNull(l.name, l.address, text?.takeUnless { it.startsWith("📍 ") })
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString("\n")
            .ifEmpty { null }

    /**
     * Anruf im Netz (Bridge-Link 1.9, call.v1): ein Zustand des Anrufs – Eintrag in der Anrufliste und im Chat wie bei eigenen
     * Anrufen ([NetCalls]), bei „verpasst“ die Benachrichtigung verpasster Anrufe; sagt das Netz später, der Anruf sei doch
     * angenommen worden, verschwindet sie wieder. Seit Stufe 3 (call.v2) klingelt die App für Einzelchats selbst (über den
     * CallManager); der Eintrag kommt trotzdem nur von hier, mit [NetCall.here] für Anrufe in MeshUp. Lässt sich der Chat
     * anrufen ([canCall]), ruft „Anrufen“ in der Benachrichtigung über die Bridge zurück.
     */
    private suspend fun onCall(b: BridgeEntity, conv: ConversationEntity, ev: Payload.NetEvent, call: NetCall, sender: String, quiet: Boolean) {
        if (!NetCalls.valid(call)) {
            Log.d(TAG, "Anruf im Netz mit unbekanntem Zustand übergangen: ${call.state}")
            return
        }
        val now = System.currentTimeMillis()
        val id = NetIds.call(b.key, ev.chatId, call.id)
        val outgoing = sender == myKey
        // Gruppe: laut Bridge, oder der Chat ist keiner zu zweit (solange NetChat fehlt, gilt der Anruf als Einzelanruf).
        val group = call.group || (conv.netKind != null && conv.netKind != KIND_DM)
        val peer = if (group) sender else conv.peerKey ?: sender
        val local = db.calls().get(id)
        val entity = NetCalls.entity(id, call, local, peer, outgoing, timeOf(call.startedAt.takeIf { it > 0 } ?: ev.at, now), conv.id) ?: return
        val spec = NetCalls.text(call, outgoing, group)
        val text = spec.kind?.let { Strings.get(spec.res, Strings.get(it)) } ?: Strings.get(spec.res)
        val m = MessageEntity(
            id = "call-$id",
            conversationId = conv.id,
            senderKey = if (outgoing) myKey else sender,
            outgoing = outgoing,
            kind = MessageKind.CALL,
            text = text,
            mediaDuration = entity.durationSec,
            timestamp = entity.startedAt,
            sentAt = entity.startedAt,
            status = MessageStatus.READ,
            // Ein verpasster Anruf steht ungelesen am Chat wie bei MeshUp-Anrufen – nicht, was still nachkommt (Verlauf).
            read = quiet || !eu.threedns.meshup.call.OwnCalls.unread(entity),
        )
        var fresh = false
        db.withWriteTransaction {
            // Aus der Anrufliste gelöscht (etwa erneut im Verlauf der Bridge): dort nicht wieder, der Hinweis im Chat wie sonst.
            if (!repo.isCallDeleted(entity.id, entity.startedAt)) db.calls().insert(entity)
            if (messages.insertIgnore(m) != -1L) {
                if (!m.read) {
                    conversations.incrementUnread(conv.id)
                    fresh = true
                }
            } else {
                messages.updateCall(m.id, text, entity.durationSec)
                // Das Netz sagt später, der Anruf sei doch angenommen worden: nicht mehr ungelesen.
                if (!eu.threedns.meshup.call.OwnCalls.unread(entity) && messages.setCallRead(m.id) > 0) conversations.recountUnread(conv.id)
            }
            conversations.setLast(conv.id, messages.latestId(conv.id), entity.startedAt)
        }
        if (fresh && liveRead.arrival(conv.id) == LiveRead.Arrival.READ) liveRead.readSoon(conv.id)
        when {
            NetCalls.notifies(local, call, outgoing, quiet || conv.muted) -> {
                val contact = if (group) null else net.extContact(peer)
                val name = conv.title?.takeIf { it.isNotBlank() } ?: contact?.name?.takeIf { it.isNotBlank() } ?: repo.displayName(peer)
                val avatar = if (group) conv.avatarPath else contact?.avatarPath ?: conv.avatarPath
                notifier.showMissedCall(
                    conv.id, name, avatar, entity.startedAt, entity.video, group, via = displayName(conv.network),
                    netCallable = !group && canCall(conv),
                )
            }
            local?.status == CallStatus.MISSED && entity.status != CallStatus.MISSED -> notifier.cancelMissedCall(conv.id)
        }
        Log.d(TAG, "Anruf im Netz: ${call.state}${if (outgoing) " (eigener)" else ""}${if (call.here) " (in MeshUp)" else ""}")
    }

    /** „Einladung zur WhatsApp-Gruppe“ bzw. „… -Community“ (Bridge-Link 1.28). */
    private fun inviteLabel(network: String?, community: Boolean): String =
        Strings.get(if (community) R.string.net_invite_community else R.string.net_invite_group, displayName(network))

    /**
     * Einmal-Ansicht, die nur im Netz aufgeht (Bridge-Link 1.28, NetNotice „view_once_unavailable“ – WhatsApp schickt sie nicht an
     * verknüpfte Geräte): eine Zeile vom Absender im Stil der Einmal-Ansicht (MessageEntity.netViewOnceElsewhere) – empfangen
     * „nur am Handy zu öffnen“, eigene (fromMe, am Handy verschickt) „von einem anderen Gerät gesendet“. Zählt wie eine Nachricht
     * (ungelesen, Benachrichtigung).
     */
    private suspend fun onViewOnceElsewhere(conv: ConversationEntity, ev: Payload.NetEvent, sender: String, quiet: Boolean, backfill: Boolean) {
        if (messages.get(ev.eventId) != null) return
        val now = System.currentTimeMillis()
        val fromMe = sender == myKey
        val text = Strings.get(if (fromMe) R.string.net_vo_elsewhere_own else R.string.net_vo_elsewhere, displayName(conv.network))
        val arrival = liveRead.arrival(conv.id, null)
        val read = fromMe || backfill
        val timestamp = timeOf(ev.at, now)
        val m = MessageEntity(
            id = ev.eventId,
            conversationId = conv.id,
            senderKey = sender,
            outgoing = fromMe,
            kind = MessageKind.TEXT,
            text = text.take(ChatRepository.MAX_TEXT),
            timestamp = timestamp,
            sentAt = ev.at.takeIf { it > 0 } ?: timestamp,
            status = if (fromMe) MessageStatus.SENT else MessageStatus.DELIVERED,
            read = read,
            netTxn = ev.txn,
            netViewOnceElsewhere = true,
        )
        var inserted = false
        db.withWriteTransaction {
            if (messages.insertIgnore(m) != -1L) {
                inserted = true
                if (!read && arrival != LiveRead.Arrival.READ) conversations.incrementUnread(conv.id)
            }
            conversations.setLast(conv.id, messages.latestId(conv.id), timestamp)
        }
        if (!inserted || fromMe) return
        when {
            !backfill && arrival == LiveRead.Arrival.READ -> liveRead.readSoon(conv.id, null)
            !backfill && arrival == LiveRead.Arrival.SILENT -> Unit
            !quiet -> notifier.notifyConversation(conv.id)
        }
    }

    private suspend fun onNotice(conv: ConversationEntity, ev: Payload.NetEvent, n: eu.threedns.meshup.mesh.protocol.NetNotice, quiet: Boolean) {
        if (messages.get(ev.eventId) != null || (n.text.isBlank() && n.kind != "live_location")) return
        val now = System.currentTimeMillis()
        val text = when (n.kind) {
            "call" -> Strings.get(R.string.net_notice_call, n.text)
            // Live-Standort, dessen Position die Bridge nicht kennt: Hinweis mit der Beschriftung.
            "live_location" -> Strings.get(R.string.net_notice_live_location, displayName(conv.network)) + n.text.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty()
            else -> n.text
        }
        val m = MessageEntity(
            id = ev.eventId,
            conversationId = conv.id,
            senderKey = "",
            outgoing = false,
            kind = MessageKind.SYSTEM,
            text = text.take(ChatRepository.MAX_TEXT),
            timestamp = timeOf(ev.at, now),
            sentAt = ev.at,
            status = MessageStatus.READ,
            read = true,
        )
        db.withWriteTransaction {
            messages.insertIgnore(m)
            conversations.setLast(conv.id, messages.latestId(conv.id), m.timestamp)
        }
        if (!quiet && n.kind == "call") Log.i(TAG, "Anruf im Netz – Hinweis im Chat")
    }

    private suspend fun onReceipt(b: BridgeEntity, r: Payload.NetReceipt) {
        val conv = conversations.get(NetIds.chat(b.key, r.chatId))?.takeIf { it.type == ConversationType.NETWORK } ?: return
        if (conv.netKind == NetStories.KIND_STATUS) {
            // Status (P6): eigener auf einem anderen Gerät angesehen bzw. jemand hat einen eigenen angesehen („Gesehen von“).
            when {
                NetIds.isOwner(r.reader, b.remoteOwner) || r.reader == "self" -> stories.receiveNetSeen(r.upTo)
                !r.delivered && NetIds.isGhostId(r.reader) -> {
                    // Eigene weitere Nummer (der Status ging über alle): sie zählt nicht als „Gesehen von“.
                    val viewer = NetIds.ghost(b.key, conv.network ?: NETWORK_FALLBACK, r.reader)
                    if (viewer !in ownKeys(b)) stories.receiveNetView(r.upTo, viewer, r.at)
                }
            }
            return
        }
        val m = find(r.upTo)?.takeIf { it.conversationId == conv.id } ?: return
        if (r.opened && !r.delivered) {
            onOpened(b, conv, r, m)
            return
        }
        if (r.played && !r.delivered) {
            onPlayed(b, conv, r, m)
            return
        }
        if (NetIds.isOwner(r.reader, b.remoteOwner) || r.reader == "self") {
            // Auf einem anderen eigenen Gerät (bzw. im Netz) gelesen – bis zu dieser Nachricht in ihrer Timeline (data.Threads).
            markIncomingRead(conv, m.timestamp, m.threadRootId)
        } else if (r.delivered) {
            net.advance(m.id, MessageStatus.DELIVERED)
            recordReceipt(b, conv, r, m, delivered = true)
        } else if (settings.settings.value.readReceipts) {
            // Wie bei MeshUp: Wer selbst keine Lesebestätigungen sendet, sieht auch keine.
            recordReceipt(b, conv, r, m, delivered = false)
            moveReadMark(b, conv, r, m)
            // Einzelchat: blau, sobald das Gegenüber gelesen hat; Gruppe: erst, wenn alle gelesen haben.
            if (conv.peerKey == null) groupReadUpTo(b, conv, m.timestamp) else net.readUpTo(conv.id, m.timestamp)
        }
    }

    /**
     * Matrix-Gruppe ([NetReadMarks.shown]): Lesestand des Lesers auf [m] vorrücken – für die Profilbilder an der Nachricht wie
     * bei Element, an jeder Nachricht, nicht nur an eigenen. Nur in der Haupt-Timeline und nur nach vorn; eigene weitere
     * Konten zählen nicht.
     */
    private suspend fun moveReadMark(b: BridgeEntity, conv: ConversationEntity, r: Payload.NetReceipt, m: MessageEntity) {
        if (!NetReadMarks.shown(conv) || m.threadRootId != null || !NetIds.isGhostId(r.reader)) return
        val reader = NetIds.ghost(b.key, conv.network ?: NETWORK_FALLBACK, r.reader)
        if (!NetReadMarks.advances(net.readMark(conv.id, reader)?.messageTime, m.timestamp) || reader in ownKeys(b)) return
        net.upsertReadMark(NetReadMarkEntity(conv.id, reader, m.id, m.timestamp, NetReceipts.timeOf(r.at, System.currentTimeMillis())))
    }

    /**
     * „Abgespielt“ (Bridge-Link 1.20, played.v1) – genau die Nachricht [m]. Selbst (auf dem Handy bzw. einem anderen eigenen
     * Gerät) abgespielt: hier ebenso, das grüne Mikrofon wird blau. Ein Kontakt hat eine eigene abgespielt: wie bei MeshUp nur
     * mit eigenen Lesebestätigungen – festgehalten als „geöffnet“ (receipts.openedAt, damit auch gelesen); das Mikrofon wird
     * blau, wenn alle sie gehört haben (ChatRepository.heardVoice), die Nachrichteninfo zeigt „Abgespielt“.
     */
    private suspend fun onPlayed(b: BridgeEntity, conv: ConversationEntity, r: Payload.NetReceipt, m: MessageEntity) {
        if (NetIds.isOwner(r.reader, b.remoteOwner) || r.reader == "self") {
            if (!m.outgoing && !m.played) messages.markPlayed(m.id)
            return
        }
        if (!m.outgoing || m.deleted || !settings.settings.value.readReceipts || !NetIds.isGhostId(r.reader)) return
        val reader = NetIds.ghost(b.key, conv.network ?: NETWORK_FALLBACK, r.reader)
        val at = NetReceipts.timeOf(r.at, System.currentTimeMillis())
        db.withWriteTransaction {
            receipts.insertAll(listOf(ReceiptEntity(m.id, reader, envelopeId = null)))
            receipts.markOpened(m.id, reader, at)
        }
    }

    /**
     * Sprachnachricht [m] in MeshUp abgespielt (Bridge-Link 1.20, played.v1): Das Netz erfährt es wie bei WhatsApp (beim
     * Absender wird das Mikrofon blau) – nur mit Lesebestätigungen; die eigenen anderen Geräte immer (mirrorOnly, gespiegelt
     * vom Gateway). Nur, wenn das Netz „abgespielt“ kennt ([reportsPlayed]) – ein älteres Gateway nähme es als „gelesen“.
     */
    suspend fun markPlayed(conv: ConversationEntity, m: MessageEntity) {
        if (m.outgoing || conv.netKind == NetStories.KIND_STATUS || !reportsPlayed(conv)) return
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        val mirrorOnly = !settings.settings.value.readReceipts
        if (mirrorOnly && net.bridge(bridge)?.let { READ_MIRROR in featuresOf(it) } != true) return
        send(bridge, Payload.NetRead(chat, m.id, System.currentTimeMillis(), mirrorOnly = mirrorOnly, played = true))
    }

    /** Meldet das Netz des Netz-Chats [conv] „abgespielt“ und nimmt es an (Bridge-Link 1.20 und caps „played“ des Netzes)? */
    suspend fun reportsPlayed(conv: ConversationEntity): Boolean {
        val b = conv.bridgeKey?.let { net.bridge(it) } ?: return false
        return PLAYED in featuresOf(b) && NetCaps.played(networkCaps(b, conv.network))
    }

    /** Man selbst in Netz-Chat [conv]: das eigene Konto und eigene weitere Nummern bei seiner Bridge (für „alle haben …“). */
    suspend fun ownKeysOf(conv: ConversationEntity): List<String> = conv.bridgeKey?.let { net.bridge(it) }?.let { ownKeys(it) } ?: listOf(myKey)

    // ---------------------------------------------------------------- Bridge-Link 1.21: Einmal-Ansicht, Umfrageergebnisse

    /** Grenzen der Einmal-Ansichten laut Netz (viewLimit, nur zur Anzeige, nur im Speicher – NetViewOnce). */
    private val viewLimits = NetViewOnce.Limits()

    /** Grenze laut Netz für die Einmal-Ansicht [messageId] (wie oft bzw. wie lange nach dem Öffnen); null = keine bekannt. */
    fun viewLimitOf(messageId: String): NetViewOnce.Limits.Limit? = viewLimits.get(messageId)

    /**
     * „Geöffnet“ einer Einmal-Ansicht (Bridge-Link 1.21, viewonce.v1) – genau die Nachricht [m]. Eine eingegangene: selbst
     * geöffnet (am Handy im Netz bzw. auf einem anderen eigenen Gerät) oder im Netz abgelaufen – die Bridge schickt dann statt
     * einer Löschung nur diese Quittung (vom Besitzer; Telegram mit Zeitgrenze erst nach Ablauf, auch wenn hier geöffnet
     * wurde): hier ebenso geöffnet, das Medium ist weg. Ein Kontakt hat eine eigene geöffnet: wie „abgespielt“ nur mit eigenen
     * Lesebestätigungen als „geöffnet“ festgehalten; im Einzelchat steht dann „Geöffnet“ an der Blase.
     */
    private suspend fun onOpened(b: BridgeEntity, conv: ConversationEntity, r: Payload.NetReceipt, m: MessageEntity) {
        val at = NetReceipts.timeOf(r.at, System.currentTimeMillis()).coerceAtLeast(1)
        if (!m.outgoing) {
            if (m.viewOnce && m.viewedAt == 0L && messages.markViewed(m.id, at) > 0) repo.purgeViewOnce(m.id)
            return
        }
        if (!m.outgoing || m.deleted || !settings.settings.value.readReceipts || !NetIds.isGhostId(r.reader)) return
        val reader = NetIds.ghost(b.key, conv.network ?: NETWORK_FALLBACK, r.reader)
        db.withWriteTransaction {
            receipts.insertAll(listOf(ReceiptEntity(m.id, reader, envelopeId = null)))
            receipts.markOpened(m.id, reader, at)
        }
        // Eigene Einmal-Ansicht (viewoncesend.v1) im Einzelchat geöffnet: „Geöffnet“ – und wie bei MeshUp-Kontakten ist das
        // Medium dann auch hier weg (in Gruppen erst nach ViewOnce.KEEP_OWN_MS, wer alles öffnet, weiß nur das Netz).
        if (m.viewOnce && conv.peerKey != null && messages.markViewed(m.id, at) > 0) repo.purgeViewOnce(m.id)
    }

    /**
     * Einmal-Ansicht [m] in MeshUp geöffnet (Bridge-Link 1.21, viewonce.v1): Das Netz erfährt es (Signal und Telegram
     * verbrauchen das Medium auch dort, WhatsApp zeigt „Geöffnet“ beim Absender) – wie „abgespielt“ nur mit
     * Lesebestätigungen; die eigenen anderen Geräte immer (mirrorOnly, gespiegelt vom Gateway), dort ist das Medium dann auch
     * weg. Solche Nachrichten macht nur ein Gateway, das `opened` kennt – es schickt es nur an eine Bridge mit viewonce.v1.
     */
    suspend fun markOpened(conv: ConversationEntity, m: MessageEntity) {
        if (m.outgoing || !m.viewOnce || conv.type != ConversationType.NETWORK) return
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        val mirrorOnly = !settings.settings.value.readReceipts
        if (mirrorOnly && net.bridge(bridge)?.let { READ_MIRROR in featuresOf(it) } != true) return
        send(bridge, Payload.NetRead(chat, m.id, System.currentTimeMillis(), mirrorOnly = mirrorOnly, opened = true))
    }

    /** Ergebnisse der Netz-Umfragen über die Bridge (pollresults.v1) je Nachrichten-ID – nur im Speicher (NetPollResults). */
    private val pollCache = NetPollResultCache()
    val pollResults: StateFlow<Map<String, NetPollResult>> = pollCache.results

    /**
     * Kommen die Ergebnisse der Umfragen in [conv] über die Bridge (Bridge-Link 1.21: pollresults.v1 und caps „pollResults“
     * des Netzes – Telegram, wo Stimmen nicht einzeln kommen)?
     */
    suspend fun hasPollResults(conv: ConversationEntity?): Boolean {
        if (conv?.type != ConversationType.NETWORK) return false
        val b = conv.bridgeKey?.let { net.bridge(it) } ?: return false
        return POLL_RESULTS in featuresOf(b) && NetCaps.pollResults(networkCaps(b, conv.network))
    }

    /**
     * Ergebnis der Umfrage [messageId] in [conv] bei der Bridge nachfragen (`net.cmd poll_results`) – höchstens alle 30 s je
     * Umfrage, mit [force] sofort („Stimmen ansehen“, nach einer eigenen Stimme). Liefert das neue bzw. das zuletzt bekannte
     * Ergebnis (null = keins).
     */
    suspend fun fetchPollResults(conv: ConversationEntity, messageId: String, force: Boolean = false): NetPollResult? {
        val known = pollCache.results.value[messageId]
        if (!hasPollResults(conv)) return known
        val bridge = conv.bridgeKey ?: return known
        val chat = conv.remoteChatId ?: return known
        val poll = db.polls().get(messageId) ?: return known
        if (!pollCache.claim(messageId, System.currentTimeMillis(), force)) return known
        val r = command(bridge, NetPollResults.CMD, NetPollResults.args(chat, messageId), POLL_RESULTS_TIMEOUT_MS)
        if (r?.ok != true) {
            Log.i(TAG, "Umfrageergebnis ${messageId.take(10)}: ${r?.error?.code ?: "keine Antwort"}")
            return known
        }
        val result = NetPollResults.parse(dataOf(r), poll.optionList().size, System.currentTimeMillis()) ?: return known
        pollCache.put(messageId, result)
        return pollCache.results.value[messageId]
    }

    /** Wie [fetchPollResults], ohne zu warten – beim Anzeigen im Chat bzw. am Computer. */
    fun refreshPollResults(conversationId: String, messageId: String, force: Boolean = false) {
        scope.launch { conversations.get(conversationId)?.let { fetchPollResults(it, messageId, force) } }
    }

    /** Wie [ownKeysOf] für alle Bridges zusammen (Chatliste: die x:-IDs tragen die Bridge, mischen sich also nicht). */
    suspend fun ownKeysAll(): List<String> = (listOf(myKey) + net.bridges().flatMap { ownKeys(it) }).distinct()

    /**
     * Netz-Gruppe nach einer Lesebestätigung (bis [upTo]): eigene Nachrichten blau, soweit alle gelesen haben, die beim
     * Senden schon dabei waren – ohne einen selbst und eigene weitere Nummern ([NetReceipts.newestReadByAll]). Kennt die
     * App keine Mitglieder, wie bisher: gelesen, sobald einer gelesen hat.
     */
    private suspend fun groupReadUpTo(b: BridgeEntity, conv: ConversationEntity, upTo: Long) {
        val pending = receipts.netUnreadOwn(conv.id, upTo, NetReceipts.MAX_MESSAGES)
        if (pending.isEmpty()) return
        val excluded = ownKeys(b)
        if (receipts.netGroupCounted(conv.id, excluded) == 0) {
            net.readUpTo(conv.id, upTo)
            return
        }
        NetReceipts.newestReadByAll(pending) { t -> !receipts.netGroupUnread(conv.id, t, excluded) }?.let { net.readUpTo(conv.id, it) }
    }

    /** Man selbst bei einer Bridge: das eigene Konto und eigene weitere Nummern (andere Logins desselben Besitzers) als x:-IDs. */
    private suspend fun ownKeys(b: BridgeEntity): List<String> {
        val logins = net.logins(b.key)
        val ghosts = NetReceipts.ownLoginGhosts(logins).map { (network, ghostId) -> NetIds.ghost(b.key, network, ghostId) }
        val byPhone = NetReceipts.ownPhoneIdentifiers(logins).flatMap { net.extContactsWithIdentifier(b.key, it) }
        return (listOf(myKey) + ghosts + byPhone).distinct()
    }

    /**
     * Für die Nachrichteninfo ([NetReceipts]): „Leser hat bis [upTo] gelesen“ (bzw. bekommen) je eigener Nachricht festhalten,
     * mit der Zeit des Netzes – die gemeldete und die davor, die die Bestätigung noch abdeckt. In Gruppen je Mitglied.
     */
    private suspend fun recordReceipt(b: BridgeEntity, conv: ConversationEntity, r: Payload.NetReceipt, upTo: MessageEntity, delivered: Boolean) {
        if (!NetIds.isGhostId(r.reader)) return
        val reader = NetIds.ghost(b.key, conv.network ?: NETWORK_FALLBACK, r.reader)
        val from = NetReceipts.coversFrom(
            upTo.timestamp,
            lastConfirmed = receipts.netLastConfirmed(conv.id, reader, delivered, since = upTo.timestamp - NetReceipts.WINDOW_MS),
            lastFromReader = receipts.netLastFrom(conv.id, reader, upTo.timestamp),
        )
        val ids = receipts.netUnconfirmed(conv.id, reader, from, upTo.timestamp, delivered, NetReceipts.MAX_MESSAGES).toMutableList()
        // Die gemeldete Nachricht gilt immer, auch wenn der Leser danach schon geschrieben hat.
        if (upTo.outgoing && !upTo.deleted && upTo.kind != MessageKind.SYSTEM && upTo.id !in ids) ids += upTo.id
        confirm(ids, listOf(reader), NetReceipts.timeOf(r.at, System.currentTimeMillis()), delivered)
    }

    /** Bestätigung von [readers] für die eigenen Nachrichten [ids] (receipts, ohne Umschlag); Früheres bleibt stehen. */
    private suspend fun confirm(ids: List<String>, readers: List<String>, at: Long, delivered: Boolean) {
        if (ids.isEmpty() || readers.isEmpty()) return
        db.withWriteTransaction {
            receipts.insertAll(ids.flatMap { id -> readers.map { ReceiptEntity(id, it, envelopeId = null) } })
            for (id in ids) for (reader in readers) {
                if (delivered) receipts.markDeliveredFor(id, reader, at) else receipts.markRead(id, reader, at)
            }
        }
    }

    /**
     * Eingegangene bis [upTo] gelesen – in der Timeline der gemeldeten Nachricht: [thread] null = Haupt-Timeline, sonst dieser
     * Thread (wie Matrix-Lesebestätigungen je Thread). Ein Netz ohne Threads meldet immer die Haupt-Timeline.
     */
    private suspend fun markIncomingRead(conv: ConversationEntity, upTo: Long, thread: String? = null) {
        val shown = messages.unreadForNotification(conv.id, READ_SYNC_SCAN).map { it.id }
        val marked = if (thread == null) net.markReadUpToInMain(conv.id, upTo) else net.markReadUpToInThread(conv.id, thread, upTo)
        if (marked == 0) return
        conversations.recountUnread(conv.id)
        // Wie bei MeshUp-Chats (OwnState.applyRead): die Benachrichtigung weg bzw. still nur noch mit dem, was ungelesen
        // bleibt – nicht neu gepostet (das klingelte noch einmal und holte eine weggewischte zurück).
        if (!messages.hasUnread(conv.id)) {
            notifier.cancelConversation(conv.id)
        } else {
            val still = messages.unreadForNotification(conv.id, READ_SYNC_SCAN).mapTo(HashSet()) { it.id }
            notifier.onMessagesDeleted(conv.id, shown.filter { it !in still })
        }
    }

    private suspend fun onAck(b: BridgeEntity, a: Payload.NetAck) {
        // Eigener Status (P6, txn = Status-ID): angekommen bzw. abgelehnt – dann bleibt er nur in MeshUp, mit Hinweis.
        val statusChat = NetIds.chat(b.key, a.chatId)
        if (a.txn != null && conversations.get(statusChat)?.netKind == NetStories.KIND_STATUS) {
            val deleting = statusDeletes.remove(a.txn)
            if (a.ok) {
                if (deleting == null) stories.linkNet(a.txn, statusChat, a.eventId)
            } else if (deleting != null) {
                // In MeshUp schon gelöscht, im Netz nicht: dort bleibt er bestehen.
                Log.w(TAG, "Status im Netz nicht gelöscht: ${a.error?.code}")
                val conv = conversations.get(statusChat)
                _statusProblems.tryEmit(Strings.get(R.string.net_status_delete_failed, statusTargetName(b.key, conv?.network ?: deleting, conv?.netLogin), errorText(a.error)))
            } else if (stories.netFailed(a.txn, statusChat)) {
                Log.w(TAG, "Status ${a.txn.take(8)} von der Bridge abgelehnt: ${a.error?.code}")
                val conv = conversations.get(statusChat)
                _statusProblems.tryEmit(Strings.get(R.string.net_status_failed, statusTargetName(b.key, conv?.network, conv?.netLogin), errorText(a.error)))
            }
            finishOp(a.txn, a.ok, a.error)
            return
        }
        val m = a.txn?.let { net.byTxn(it) ?: messages.get(it) } ?: a.eventId?.let { messages.get(it) }
        if (m != null && m.outgoing && m.kind != MessageKind.SYSTEM) {
            if (a.ok) {
                val id = a.eventId?.takeIf { it.isNotBlank() }?.also { rekey(m.id, it) } ?: m.id
                net.advance(id, if (a.deliveredTo.isNotEmpty()) MessageStatus.DELIVERED else MessageStatus.SENT)
                // Nachrichteninfo: zugestellt an … (nur Einzelchats; das Netz nennt keine Zeit, es gilt die des Gateways).
                if (a.deliveredTo.isNotEmpty()) {
                    val network = conversations.get(m.conversationId)?.network ?: NETWORK_FALLBACK
                    val readers = a.deliveredTo.filter { NetIds.isGhostId(it) && !NetIds.isOwner(it, b.remoteOwner) }.map { NetIds.ghost(b.key, network, it) }
                    confirm(listOf(id), readers.distinct(), NetReceipts.timeOf(a.at, System.currentTimeMillis()), delivered = true)
                }
            } else {
                // Einmal-Ansicht, die das Netz bzw. der Chat nicht annimmt (viewoncesend.v1): sagen, woran es lag.
                val reason = if (m.viewOnce && a.error?.code == UNSUPPORTED) viewOnceUnsupportedText(conversations.get(m.conversationId)?.network) else errorText(a.error)
                net.fail(m.id, reason)
                Log.w(TAG, "Sendung ${m.id.take(8)} von der Bridge ${b.key.take(8)} abgelehnt: ${a.error?.code}")
            }
        }
        a.txn?.let { finishOp(it, a.ok, a.error) }
    }

    /** Eine eigene Sendung trägt ab jetzt die Ereignis-ID der Bridge – samt allem, was auf sie verweist. */
    private suspend fun rekey(old: String, new: String) {
        if (old == new) return
        // Vor dem Schreiben: Was die Nachricht gerade zeigt (Lightbox, Nachrichteninfo), folgt ihr zur neuen ID, statt sich zu schließen.
        eu.threedns.meshup.data.MessageRekeys.note(old, new)
        if (messages.get(new) != null) {
            // Schon unter der neuen ID da (Echo und Bestätigung kreuzten sich): die alte Fassung fällt weg.
            if (messages.get(old) != null) messages.delete(listOf(old))
            return
        }
        val sent = messages.get(old)
        db.withWriteTransaction {
            net.rekeyMessage(old, new)
            // Antworten nur im Chat der Sendung und ab ihrer Zeit (über den Index statt durch alle Nachrichten) – ebenso die
            // Nachrichten in ihrem Thread (data.Threads).
            if (sent != null) {
                net.rekeyReplies(old, new, sent.conversationId, sent.timestamp)
                net.rekeyThreads(old, new, sent.conversationId, sent.timestamp)
            }
            net.rekeyScheduledThreads(old, new)
            net.rekeyLast(old, new)
            net.rekeyReactions(old, new)
            net.deleteReactionsOf(old)
            net.rekeyPins(old, new)
            net.rekeyFiles(old, new)
            net.rekeyPolls(old, new)
            net.rekeyPollVotes(old, new)
            receipts.rekey(old, new)
            receipts.deleteForMessages(listOf(old))
        }
    }

    // ---------------------------------------------------------------- Ausgang (P4)

    /**
     * Text in einen Netz-Chat; liefert die ID der Nachricht (= Kennung der Sendung, bis die Bridge sie bestätigt). [story]:
     * Antwort auf diesen Status (P6) – die Blase zeigt das Status-Zitat, die Bridge bekommt replyTo = Status.
     *
     * Linkvorschau (Bridge-Link 1.7, preview.v1): Bei WhatsApp erzeugt der Absender sie und schickt sie mit; nachreichen
     * wie in MeshUp-Chats geht im Netz nicht. [link] = die fertige Vorschau aus dem Eingabefeld. Fehlt sie und ist
     * [latePreview] gesetzt (schnell gesendet, vom Computer, aus der Benachrichtigung), lädt die App sie hier – die
     * Nachricht steht so lange mit Uhr da, höchstens [NET_PREVIEW_WAIT_MS] – und sendet dann, notfalls ohne.
     */
    suspend fun sendText(
        conv: ConversationEntity,
        text: String,
        replyTo: String?,
        id: String? = null,
        keepDraft: Boolean = false,
        story: StoryEntity? = null,
        link: LinkPreviewInfo? = null,
        latePreview: Boolean = false,
        mentions: List<Mention> = emptyList(),
        /** Thread (data.Threads, ChatRepository.threadLink): Wurzel und ob [replyTo] nur der Rückfall ist; null = kein Thread. */
        thread: Threads.Link? = null,
    ): String? {
        val bridge = conv.bridgeKey ?: return null
        val chat = conv.remoteChatId ?: return null
        val caps = NetCaps.parse(conv.capabilities, conv.network)
        // Erwähnungen nur in Netz-Gruppen; sie rücken mit, wenn außen Leerraum wegfällt.
        val (body, spans) = Mentions.trimmed(text, mentions.takeIf { conv.peerKey == null && story == null }.orEmpty(), if (caps.maxTextLength > 0) caps.maxTextLength else ChatRepository.MAX_TEXT)
        if (body.isEmpty()) return null
        val txn = id ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        // Im Thread (nur mit caps.thread, siehe ChatRepository.threadsAllowed) geht das Antwortziel immer mit: echt oder als Rückfall.
        val inThread = thread?.takeIf { story == null }
        val reply = replyTo?.takeIf { (caps.reply || inThread != null) && story == null }
        // Nur für den ersten Link im Text und nur, wenn die Bridge Vorschauen weiterreicht.
        val url = if (story == null && canSendPreviews(bridge)) firstUrl(body) else null
        val ready = link?.takeIf { url != null && it.url == url }
        val m = MessageEntity(
            id = txn,
            conversationId = conv.id,
            senderKey = myKey,
            outgoing = true,
            kind = MessageKind.TEXT,
            text = body,
            replyToId = reply,
            storyId = story?.id,
            timestamp = now,
            sentAt = now,
            status = MessageStatus.PENDING,
            netTxn = txn,
            linkUrl = ready?.url,
            linkTitle = ready?.title,
            linkDescription = ready?.description,
            linkImagePath = ready?.image?.let { media.saveLinkImage(txn, it) },
            mentions = Mentions.encode(spans),
            threadRootId = inThread?.root,
            replyFallback = Threads.fallback(inThread?.fallback == true, reply, inThread?.root),
        )
        db.withWriteTransaction {
            messages.insertIgnore(m)
            conversations.setLast(conv.id, txn, now)
            if (!keepDraft) conversations.setDraft(conv.id, null)
        }
        val payload = Payload.Message(
            id = txn,
            sentAt = now,
            text = body,
            replyTo = story?.netEventId ?: reply,
            link = ready,
            mentions = toNet(conv, spans),
            thread = m.threadRootId,
            replyFallback = m.replyFallback,
        )
        val wait = url.takeIf { ready == null && latePreview && settings.settings.value.linkPreviews }
        if (wait == null) {
            if (!sendNet(bridge, chat, txn, payload)) messages.setStatus(txn, MessageStatus.FAILED)
            return txn
        }
        // Im App-Bereich: Wer gleich den Chat verlässt, bricht das Senden nicht ab.
        scope.launch {
            val late = withTimeoutOrNull(NET_PREVIEW_WAIT_MS) { previewFetcher.fetch(wait) }
                ?.let { LinkPreviewInfo(it.url, it.title, it.description, it.image) }
            // Inzwischen gelöscht (oder verworfen): nicht mehr senden.
            val still = messages.get(txn)?.takeIf { !it.deleted } ?: return@launch
            if (late != null && still.linkUrl == null) repo.applyLinkPreview(txn, late)
            if (!sendNet(bridge, chat, txn, payload.copy(link = late))) messages.setStatus(txn, MessageStatus.FAILED)
        }
        return txn
    }

    /** Lädt Vorschauen für Nachrichten, die ohne fertige Vorschau in einen Netz-Chat gehen ([sendText]). */
    private val previewFetcher by lazy { LinkPreviewFetcher() }

    /** Reicht die Bridge Linkvorschauen ins Netz weiter (Bridge-Link 1.7, preview.v1)? */
    private suspend fun canSendPreviews(bridgeKey: String): Boolean = net.bridge(bridgeKey)?.let { PREVIEW in featuresOf(it) } == true

    /** Reicht die Bridge Linkvorschauen an Text-Status ins Netz weiter (Bridge-Link 1.10, statuspreview.v1)? */
    private suspend fun canSendStatusPreviews(bridgeKey: String): Boolean = net.bridge(bridgeKey)?.let { STATUS_PREVIEW in featuresOf(it) } == true

    /** Fehlgeschlagene Textnachricht erneut an die Bridge (dieselbe Kennung – die Bridge erkennt Wiederholungen). */
    suspend fun resend(m: MessageEntity): Boolean {
        val conv = conversations.get(m.conversationId)?.takeIf { it.type == ConversationType.NETWORK } ?: return false
        val bridge = conv.bridgeKey ?: return false
        val chat = conv.remoteChatId ?: return false
        if (!m.outgoing || m.kind != MessageKind.TEXT || m.text.isNullOrBlank()) return false
        val txn = m.netTxn ?: m.id
        db.withWriteTransaction { messages.setStatus(m.id, MessageStatus.PENDING) }
        val replyTo = m.replyToId ?: m.storyId?.let { stories.get(it)?.netEventId }
        // Die Vorschau geht beim neuen Versuch wieder mit.
        val link = m.linkUrl?.takeIf { canSendPreviews(bridge) }?.let { LinkPreviewInfo(it, m.linkTitle, m.linkDescription, media.read(m.linkImagePath)) }
        val mentions = toNet(conv, Mentions.decode(m.mentions))
        val payload = Payload.Message(
            id = txn,
            sentAt = m.sentAt,
            text = m.text,
            replyTo = replyTo,
            link = link,
            mentions = mentions,
            thread = m.threadRootId,
            replyFallback = Threads.fallback(m.replyFallback, replyTo, m.threadRootId),
        )
        val ok = sendNet(bridge, chat, txn, payload)
        if (!ok) messages.setStatus(m.id, MessageStatus.FAILED)
        return ok
    }

    /**
     * Nachricht mit Medium (Foto, Sprachnachricht, Datei-Angebot, Standort) – vorbereitet wie in MeshUp-Chats
     * (ChatRepository) – als NetSend an die Bridge; [id] ist die Kennung der Sendung. Datei-Angebote lädt das Gateway von
     * hier (FILE_QUERY), bevor es sie an die Bridge reicht.
     */
    suspend fun sendMessage(conv: ConversationEntity, id: String, payload: Payload.Message): Boolean {
        val bridge = conv.bridgeKey ?: return false
        val chat = conv.remoteChatId ?: return false
        val existing = messages.get(id)
        val txn = existing?.netTxn ?: id
        net.prepareSend(id, txn)
        // Einmal-Ansicht (Bridge-Link 1.24, viewoncesend.v1): nur, wo Bridge und Netz sie können (NetViewOnce.sendKinds) – sonst
        // gleich fehlgeschlagen mit Hinweis, wie wenn die Bridge `unsupported` antwortet; nie stattdessen dauerhaft sichtbar.
        if (!NetViewOnce.allowed(payload, viewOnceKinds(conv))) {
            net.fail(id, viewOnceUnsupportedText(conv.network))
            return false
        }
        // Netz-Chats haben keine Gruppen-ID; Erwähnungen mit den IDs der Bridge. Einmal-Ansichten ohne Text (NetViewOnce.forNet).
        val ok = sendNet(bridge, chat, txn, NetViewOnce.forNet(payload.copy(groupId = null, id = txn, mentions = toNet(conv, payload.mentions))))
        if (!ok) messages.setStatus(id, MessageStatus.FAILED)
        return ok
    }

    /**
     * Was sich im Netz-Chat [conv] als Einmal-Ansicht senden lässt (Bridge-Link 1.24, [NetViewOnce.sendKinds]: viewoncesend.v1
     * der Bridge [b], caps.viewOnceSend/viewOnceKinds des Netzes, caps.viewOnceSend des Chats); leer = nichts, auch für MeshUp-Chats.
     */
    fun viewOnceKinds(b: BridgeEntity?, conv: ConversationEntity): Set<eu.threedns.meshup.data.ViewOnce.Kind> =
        if (b == null || conv.type != ConversationType.NETWORK) emptySet() else NetViewOnce.sendKinds(featuresOf(b), networkCaps(b, conv.network), conv.netKind, conv.capabilities)

    /** [viewOnceKinds] mit der gespeicherten Bridge des Chats. */
    suspend fun viewOnceKinds(conv: ConversationEntity): Set<eu.threedns.meshup.data.ViewOnce.Kind> = viewOnceKinds(conv.bridgeKey?.let { net.bridge(it) }, conv)

    /** „WhatsApp nimmt „Einmal ansehen“ hier nicht an“ – an der fehlgeschlagenen Nachricht. */
    fun viewOnceUnsupportedText(network: String?): String = Strings.get(R.string.vo_net_unsupported, displayName(network))

    /** Eigene Stimme (schon gespeichert, siehe ChatRepository.vote) an die Bridge; [at] wie gespeichert. */
    suspend fun vote(conv: ConversationEntity, m: MessageEntity, choices: List<Int>, at: Long): Boolean {
        val bridge = conv.bridgeKey ?: return false
        val chat = conv.remoteChatId ?: return false
        val txn = UUID.randomUUID().toString()
        pending[txn] = PendingOp(OP_VOTE, conv.id, m.id, null)
        val sent = sendNet(bridge, chat, txn, Payload.Vote(m.id, choices, at = at))
        // Ergebnisse über die Bridge (pollresults.v1): kurz danach neu fragen – die Stimme muss erst im Netz ankommen.
        if (sent && hasPollResults(conv)) {
            scope.launch {
                delay(NetPollResults.AFTER_VOTE_MS)
                fetchPollResults(conv, m.id, force = true)
            }
        }
        return sent
    }

    /** Kann die Bridge dieses Chats Kontakte und Termine senden (Bridge-Link 1.3, rich.v1) – und das Netz laut Fähigkeiten? */
    suspend fun canSendCards(conv: ConversationEntity): Boolean = conv.bridgeKey?.let { net.bridge(it) }?.let { cardsAllowed(it, conv) } == true

    /** [canSendCards] mit schon geladener Bridge [b] (siehe [NetCaps.cards]). */
    fun cardsAllowed(b: BridgeEntity, conv: ConversationEntity): Boolean =
        NetCaps.cards(RICH in featuresOf(b), networkCaps(b, conv.network), NetCaps.parse(conv.capabilities, conv.network))

    /** Fähigkeiten des Netzes [network] laut NetHello der Bridge [b] (NetNetwork.caps, JSON); null = keine Angabe. */
    fun networkCaps(b: BridgeEntity, network: String?): String? = networksOf(b).firstOrNull { it.id == network }?.caps

    /** Optionale Teile des Bridge-Links einer Bridge (aus NetHello). */
    fun featuresOf(b: BridgeEntity): List<String> =
        runCatching { json.decodeFromString(ListSerializer(String.serializer()), b.features) }.getOrDefault(emptyList())

    suspend fun react(conv: ConversationEntity, m: MessageEntity, emoji: String?) {
        val caps = NetCaps.parse(conv.capabilities, conv.network)
        if (!caps.reaction || m.deleted || m.kind == MessageKind.SYSTEM) return
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        val existing = db.reactions().get(m.id, myKey)
        val now = eu.threedns.meshup.devices.LogicalClock.next(System.currentTimeMillis(), existing?.at)
        val value = emoji?.takeIf { it != existing?.emoji } ?: ""
        // Mit dem Kurznamen eines eigenen Emojis des Netzes, mit dem schon jemand reagiert hat: dasselbe Bild.
        if (value.isEmpty()) db.reactions().delete(m.id, myKey) else db.reactions().upsert(ReactionEntity(m.id, myKey, value, now, knownReactionImage(m.id, value)))
        val txn = UUID.randomUUID().toString()
        pending[txn] = PendingOp(OP_REACT, conv.id, m.id, existing?.emoji)
        sendNet(bridge, chat, txn, Payload.Reaction(m.id, value, at = now))
    }

    /** Eigene Nachricht oder Bildunterschrift bearbeiten ([NetEdit]) – im Zeitfenster laut Fähigkeiten des Chats; [mentions] mit den IDs der App. */
    suspend fun edit(conv: ConversationEntity, m: MessageEntity, text: String, mentions: List<Mention> = emptyList()): Boolean {
        if (!NetEdit.can(m, NetCaps.parse(conv.capabilities, conv.network), captionEdit(conv))) return false
        val bridge = conv.bridgeKey ?: return false
        val chat = conv.remoteChatId ?: return false
        val editedAt = eu.threedns.meshup.devices.LogicalClock.next(System.currentTimeMillis(), m.editedAt.takeIf { it > 0 })
        val txn = UUID.randomUUID().toString()
        pending[txn] = PendingOp(OP_EDIT, conv.id, m.id, m.text, m.mentions, m.emojis)
        repo.applyEdit(m, text, editedAt, mentions)
        return sendNet(bridge, chat, txn, Payload.Edit(m.id, text, editedAt, toNet(conv, mentions), caption = m.kind != MessageKind.TEXT))
    }

    /** Ändert die Bridge dieses Chats auch Bildunterschriften ([NetCaps.captionEdit])? */
    suspend fun captionEdit(conv: ConversationEntity): Boolean =
        conv.bridgeKey?.let { net.bridge(it) }?.let { NetCaps.captionEdit(networkCaps(it, conv.network)) } == true

    /** Eigene Nachrichten für alle löschen – im Zeitfenster laut Fähigkeiten des Chats. */
    suspend fun delete(conv: ConversationEntity, list: List<MessageEntity>) {
        val caps = NetCaps.parse(conv.capabilities, conv.network)
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        val own = list.filter { it.outgoing && !it.deleted && caps.canDelete(it.sentAt) }
        if (own.isEmpty()) return
        // Noch nicht bestätigte Sendungen kennt das Netz nicht – die nur hier löschen.
        val (confirmed, unconfirmed) = own.partition { it.status != MessageStatus.PENDING && it.status != MessageStatus.FAILED }
        if (confirmed.isNotEmpty()) {
            val txn = UUID.randomUUID().toString()
            pending[txn] = PendingOp(OP_DELETE, conv.id, confirmed.first().id, null)
            sendNet(bridge, chat, txn, Payload.Delete(confirmed.map { it.id }))
        }
        repo.applyDeletedForEveryone(own)
        if (unconfirmed.isNotEmpty()) Log.d(TAG, "${unconfirmed.size} unbestätigte Sendung(en) nur hier gelöscht")
    }

    /**
     * Gelesen bis zur neuesten eingegangenen Nachricht – an die Bridge (sie spiegelt es an die anderen eigenen Geräte). Je
     * Timeline wie Matrix-Lesebestätigungen je Thread (data.Threads): die Haupt-Timeline bis zu ihrer neuesten, ein Thread bis
     * zu seiner; der ganze Chat ([Timeline.All]) meldet beides – die Haupt-Timeline und jeden Thread mit Gelesenem.
     */
    suspend fun markRead(conv: ConversationEntity, unread: List<MessageEntity>, timeline: Timeline = Timeline.All) {
        if (unread.isEmpty()) return
        // Still: weg bzw. nur noch mit dem, was ungelesen bleibt (etwa in einem Thread) – nicht neu gepostet.
        notifier.onMessagesRead(conv.id, unread.map { it.id })
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        // Ohne Lesebestätigungen erfährt das Netz nichts – die eigenen anderen Geräte schon (nur mit readmirror.v1, ein
        // älteres Gateway gäbe es sonst doch als Lesebestätigung weiter).
        val mirrorOnly = !settings.settings.value.readReceipts
        if (mirrorOnly && net.bridge(bridge)?.let { READ_MIRROR in featuresOf(it) } != true) return
        val newest = when (timeline) {
            Timeline.Main -> listOfNotNull(net.newestIncomingInMain(conv.id))
            is Timeline.Thread -> listOfNotNull(net.newestIncomingInThread(conv.id, timeline.root))
            Timeline.All -> {
                val threads = unread.mapNotNull { it.threadRootId }.distinct()
                val main = net.newestIncomingInMain(conv.id)?.takeIf { unread.any { m -> m.threadRootId == null } }
                (listOfNotNull(main) + threads.mapNotNull { net.newestIncomingInThread(conv.id, it) }).ifEmpty { listOfNotNull(net.newestIncoming(conv.id)) }
            }
        }
        val now = System.currentTimeMillis()
        for (m in newest.distinctBy { it.id }) send(bridge, Payload.NetRead(chat, m.id, now, mirrorOnly = mirrorOnly))
    }

    /** „tippt …“ bzw. „nimmt auf …“ in einem Netz-Chat – nur über eine bestehende Verbindung zur Bridge. */
    fun sendTyping(conv: ConversationEntity, typing: Boolean, recording: Boolean = false) {
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        if (!NetCaps.parse(conv.capabilities, conv.network).typing) return
        val body = Codec.cbor.encodeToByteArray(NetSignal.serializer(), NetSignal(chat, typing, recording = recording && typing))
        engine().sendNetSignal(bridge, body)
    }

    override fun onNetSignal(peerKey: String, body: ByteArray) {
        if (peerKey !in bridgeKeys) return
        val s = runCatching { Codec.cbor.decodeFromByteArray(NetSignal.serializer(), body) }.getOrNull() ?: return
        val convId = NetIds.chat(peerKey, s.chatId)
        val now = System.currentTimeMillis()
        // Eigenes Tippen (auf dem Handy im Netz) nicht anzeigen.
        if (s.user != null && NetIds.isOwner(s.user)) return
        _typing.update {
            if (s.typing) {
                val ttl = s.timeoutMs.takeIf { it in 1..MAX_TYPING_MS } ?: TYPING_MS
                it + (convId to Typing(s.user?.let { u -> NetIds.ghost(peerKey, NetIds.networkOf(u) ?: NETWORK_FALLBACK, u) }, s.recording, now + ttl))
            } else {
                it - convId
            }
        }
        if (s.typing) scheduleTypingExpiry()
    }

    private var typingSweep: Job? = null

    private fun scheduleTypingExpiry() {
        if (typingSweep?.isActive == true) return
        typingSweep = scope.launch {
            while (_typing.value.isNotEmpty()) {
                delay(1000)
                val now = System.currentTimeMillis()
                _typing.update { m -> m.filterValues { it.until > now } }
            }
        }
    }

    // ---------------------------------------------------------------- Online-Status (Bridge-Link 1.4, presence.v1)

    /** x:-ID des Kontakts → Online-Status laut Bridge (nur im Speicher; nur, solange der Austausch an ist). */
    private val _presence = MutableStateFlow<Map<String, NetPresenceView>>(emptyMap())
    val presence: StateFlow<Map<String, NetPresenceView>> = _presence.asStateFlow()

    /**
     * Ein Netz-Chat, in den gerade jemand schaut, so wie die Bridge ihn kennt. [keep]: Das Netz meldet den Online-Status
     * aller Kontakte laufend (NetCaps.presenceAll, etwa Steam) – nach dem Verlassen bleibt er stehen.
     */
    private data class WatchTarget(val bridgeKey: String, val chatId: String, val peer: String?, val keep: Boolean = false)

    /** Wer gerade in welchen Netz-Chat schaut: Quelle („app:chat:…“, „app:info:…“, „desktop:…“) → Chat-ID der App. */
    private val watchers = ConcurrentHashMap<String, String>()

    /** An die Bridge gemeldet: Chat-ID der App → Ziel. */
    private val reported = ConcurrentHashMap<String, WatchTarget>()
    private val watchMutex = Mutex()
    private var watchBeat: Job? = null

    init {
        // Online-Status ein- bzw. ausgeschaltet (auch über den Datenschutz): gleich ab- bzw. anmelden.
        scope.launch {
            settings.settings.map { presenceAllowed(it) }.distinctUntilChanged().drop(1).collect { allowed ->
                if (!allowed) _presence.value = emptyMap()
                syncWatches()
            }
        }
        // Verbindung zur Bridge (wieder) da: „schaut hin“ gleich melden, nicht erst beim nächsten Takt. Weg: Ihr Online-Stand
        // gilt nicht mehr (Änderungen kämen nicht an) – sonst stünde nach dem Zurückkehren in die App kurz ein alter da, etwa
        // „abwesend“ samt Spiel eines Steam-Freunds, der längst offline ist. Nach dem Verbinden schickt das Gateway den frischen.
        scope.launch {
            var before = emptySet<String>()
            engine().peers.map { list -> list.map { it.key }.toSet() }.distinctUntilChanged().collect { keys ->
                for (gone in before - keys) _presence.update { NetPresenceRules.withoutBridge(it, gone) }
                before = keys
                for (target in reported.values.toSet()) if (target.bridgeKey in keys) sendWatch(target, true)
            }
        }
    }

    /** Online-Status austauschen? Eingeschaltet – und nicht, wer seinen Online-Status in MeshUp niemandem zeigt. */
    fun presenceAllowed(s: eu.threedns.meshup.data.AppSettings = settings.settings.value): Boolean = NetPresenceRules.allowed(s)

    /** Kann die Bridge dieses Chats den Online-Status (presence.v1)? */
    suspend fun supportsPresence(bridgeKey: String?): Boolean = bridgeKey?.let { net.bridge(it) }?.let { PRESENCE in featuresOf(it) } == true

    /**
     * [source] schaut in den Netz-Chat [conversationId] bzw. in keinen mehr (null). Die App meldet sich, solange sie im
     * Vordergrund den Chat oder seine Info zeigt; ein Computer, solange sein Fenster mit dem Chat fokussiert ist.
     */
    fun watch(source: String, conversationId: String?) {
        val changed = if (conversationId == null) watchers.remove(source) != null else watchers.put(source, conversationId) != conversationId
        if (!changed) return
        // Hinschauen gleich melden, Wegschauen erst nach einer kurzen Pause: Beim Wechsel vom Chat in seine Info meldet sich
        // die eine Ansicht ab, bevor die andere sich anmeldet – sonst hieße das „weg“ und gleich wieder „da“.
        val wait = if (conversationId == null) WATCH_SETTLE_MS else 0L
        synchronized(watchers) {
            watchSync?.cancel()
            watchSync = scope.launch {
                if (wait > 0) delay(wait)
                withContext(NonCancellable) { syncWatches() }
            }
        }
    }

    private var watchSync: Job? = null

    /** Gewünschte Chats mit dem Gemeldeten abgleichen: neu angesehene sofort melden, verlassene sofort abmelden. */
    private suspend fun syncWatches() = watchMutex.withLock {
        val wanted = HashMap<String, WatchTarget>()
        if (presenceAllowed()) {
            for (convId in watchers.values.toSet()) {
                val conv = conversations.get(convId)?.takeIf { it.type == ConversationType.NETWORK && it.netKind !in HIDDEN_KINDS } ?: continue
                val bridge = conv.bridgeKey ?: continue
                val chat = conv.remoteChatId ?: continue
                val b = net.bridge(bridge) ?: continue
                if (PRESENCE !in featuresOf(b)) continue
                wanted[convId] = WatchTarget(bridge, chat, conv.peerKey, keep = NetCaps.presenceAll(networkCaps(b, conv.network)))
            }
        }
        val plan = NetPresenceRules.plan(reported.toMap(), wanted)
        for (convId in plan.stop) {
            val target = reported.remove(convId) ?: continue
            sendWatch(target, false)
            if (!target.keep) leavePresence(target.peer)
        }
        for (convId in plan.start) {
            val target = wanted.getValue(convId)
            reported[convId] = target
            sendWatch(target, true)
        }
        if (reported.isNotEmpty() && watchBeat?.isActive != true) {
            watchBeat = scope.launch {
                while (reported.isNotEmpty()) {
                    delay(WATCH_REPEAT_MS)
                    for (target in reported.values.toSet()) sendWatch(target, true)
                }
            }
        }
    }

    private fun sendWatch(target: WatchTarget, watching: Boolean) {
        val body = Codec.cbor.encodeToByteArray(NetWatch.serializer(), NetWatch(target.chatId, watching))
        engine().sendNetWatch(target.bridgeKey, body)
    }

    /**
     * Niemand schaut mehr in den Einzelchat mit [peer]: Ohne Abo käme kein „offline“ mehr – ein „online“ gälte sonst ewig, also
     * gilt der Stand als unbekannt. Kein selbst ausgedachtes „zuletzt online“ (das hieße bei Kontakten, die es verbergen,
     * mehr zu zeigen als das Netz). Nicht in Netzen, die den Stand aller Kontakte laufend melden (WatchTarget.keep): Dort stimmt
     * er weiter – sonst stünde etwa ein Steam-Freund nach dem Schreiben als offline da, bis die Bridge den Stand wiederholt.
     */
    private suspend fun leavePresence(peer: String?) {
        peer ?: return
        if (reported.values.any { it.peer == peer }) return
        if (_presence.value[peer] == null) return
        _presence.update { it - peer }
    }

    override fun onNetPresence(peerKey: String, body: ByteArray) {
        if (peerKey !in bridgeKeys || !presenceAllowed()) return
        val p = runCatching { Codec.cbor.decodeFromByteArray(NetPresence.serializer(), body) }.getOrNull() ?: return
        if (!NetIds.isGhostId(p.ghostId) || NetIds.isOwner(p.ghostId)) return
        val network = NetIds.networkOf(p.ghostId) ?: NETWORK_FALLBACK
        val id = NetIds.ghost(peerKey, network, p.ghostId)
        val all = presenceNets.value?.let { it["$peerKey/$network"] }
        if (!NetPresenceRules.accept(all, watched = reported.values.any { it.peer == id })) return
        val now = System.currentTimeMillis()
        val view = NetPresenceRules.view(p, now)
        _presence.update { it + (id to view) }
        // „Zuletzt online“ für später festhalten – nur, was das Netz selbst nennt: Aus „online“ eine eigene Zeit zu machen,
        // zeigte bei Kontakten, die „zuletzt online“ verbergen (aber „online“ zeigen), beim nächsten Öffnen kurz ein „zuletzt
        // online …“, das es im Netz nicht gibt. Offline ohne Zeit (verborgen): ein gemerktes gilt nicht mehr.
        if (!p.online) {
            scope.launch {
                runCatching {
                    if (view.lastSeen > 0) net.touchExtLastSeen(id, view.lastSeen, minStep = IncomingHandler.LAST_SEEN_STEP_MS) else net.clearExtLastSeen(id)
                }
            }
        }
    }

    // ---------------------------------------------------------------- Status (P6)

    /**
     * Status-Chat der Bridge in diesem Netz für [login] (jede eigene Nummer hat ihren eigenen) – schon gemeldet oder auf
     * Anfrage angelegt (NetCommand „status_chat“ mit login). Ältere Bridges überlesen login und nennen ihn nicht: Dann ist es
     * der Chat ihres Standard-Logins – [postStatus] schickt in jeden Chat nur einmal.
     */
    private suspend fun statusChat(target: StatusTarget, login: String): ConversationEntity? {
        NetStories.statusChatFor(net.statusChats(target.bridgeKey, target.network), login, target.logins.size)?.let { return it }
        val r = command(target.bridgeKey, "status_chat", buildJsonObject { put("network", target.network); put("login", login) })
        val data = dataOf(r)?.takeIf { r?.ok == true }
        val chatId = data?.str("chatId")
        if (chatId == null) {
            Log.w(TAG, "Status-Chat bei Bridge ${target.bridgeKey.take(8)} nicht angelegt: ${r?.error?.code ?: "keine Antwort"}")
            return null
        }
        val id = NetIds.chat(target.bridgeKey, chatId)
        conversations.insertIgnore(
            ConversationEntity(
                id = id,
                type = ConversationType.NETWORK,
                createdAt = System.currentTimeMillis(),
                lastActivity = 0,
                network = target.network,
                bridgeKey = target.bridgeKey,
                remoteChatId = chatId,
                netKind = NetStories.KIND_STATUS,
            ),
        )
        data.str("login")?.takeIf { it.isNotBlank() }?.let { net.fillNetLogin(id, it) }
        return conversations.get(id)
    }

    /** Name eines Status-Ziels für Hinweise – bei mehreren eigenen Nummern mit der Nummer („WhatsApp (…2414)“). */
    private suspend fun statusTargetName(bridgeKey: String?, network: String?, login: String?): String {
        val name = displayName(network)
        val label = bridgeKey?.let { NetChatState.loginLabel(login, network, net.logins(it)) } ?: return name
        return "$name ($label)"
    }

    /**
     * Eigenen Status auch als Status im Netz (Schalter „Auch als WhatsApp-Status“). Die Kennung der Sendung ist die
     * Status-ID: Bestätigung und Echo verknüpfen ihn mit der Ereignis-ID der Bridge (Löschen, Aufrufe, Antworten). Wer ihn im
     * Netz sieht, bestimmt dessen Status-Privatsphäre – die MeshUp-Auswahl gilt dort nicht. Die Linkvorschau geht nur an
     * Text-Status und nur an eine Bridge mit [STATUS_PREVIEW] mit (Bridge-Link 1.10).
     */
    override suspend fun postStatus(storyId: String, payload: Payload.Story): Boolean {
        val chats = mutableSetOf<String>()
        var sent = false
        // Über jede eigene Nummer: Jeder Login hat seinen Status-Chat, jede Sendung ihre eigene Kennung.
        for (target in statusTargets.value) {
            for (login in target.logins) {
                val chat = statusChat(target, login)
                val remote = chat?.remoteChatId
                if (chat == null || remote == null) {
                    _statusProblems.tryEmit(Strings.get(R.string.net_status_failed, statusTargetName(target.bridgeKey, target.network, login), Strings.get(R.string.net_error_no_answer)))
                    continue
                }
                if (!chats.add(chat.id)) continue
                val txn = NetStories.statusTxn(storyId, if (chats.size == 1) null else login)
                stories.markNetPending(storyId, chat.id, txn)
                val link = payload.link?.takeIf { payload.kind == StoryKind.TEXT && canSendStatusPreviews(target.bridgeKey) }
                if (!sendNet(target.bridgeKey, remote, txn, payload.copy(link = link))) {
                    stories.netFailed(txn, chat.id)
                    continue
                }
                sent = true
                Log.i(TAG, "Status ${storyId.take(8)} auch an ${target.displayName} (Login …${login.takeLast(4)})")
            }
        }
        return sent
    }

    /**
     * Eigenen Status auch im Netz löschen (nur, wenn die Bridge ihn kennt – sonst kennt das Netz ihn nicht). Lehnt die Bridge
     * ab, sagt der Status-Tab, dass er dort bestehen bleibt ([onAck]).
     */
    override suspend fun deleteStatus(story: StoryEntity, links: List<StoryNetLinkEntity>): Boolean {
        // Eigener aus MeshUp: über jede Nummer, über die er ankam; im Netz gepostet (status.own): dort.
        val targets = links.mapNotNull { l -> l.netEventId?.let { l.netChatId to it } }.ifEmpty {
            listOfNotNull(story.netChatId?.let { chat -> story.netEventId?.let { chat to it } })
        }
        if (targets.isEmpty()) return false
        var all = true
        for ((chatId, eventId) in targets) {
            val conv = conversations.get(chatId)
            val bridge = conv?.bridgeKey
            val remote = conv?.remoteChatId
            if (bridge == null || remote == null) {
                all = false
                continue
            }
            val txn = UUID.randomUUID().toString()
            statusDeletes[txn] = conv.network ?: story.network ?: NETWORK_FALLBACK
            if (!sendNet(bridge, remote, txn, Payload.Delete(listOf(eventId)))) {
                statusDeletes.remove(txn)
                all = false
            }
        }
        return all
    }

    /** Laufende Löschungen eigener Status im Netz (txn → Netz), für den Hinweis bei Ablehnung. */
    private val statusDeletes = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Status aus dem Netz angesehen: genau diesen als „gesehen“ melden (NetRead im Status-Chat). */
    override suspend fun markStatusViewed(story: StoryEntity) {
        val eventId = story.netEventId ?: return
        val conv = conversations.get(story.netChatId ?: return) ?: return
        val bridge = conv.bridgeKey ?: return
        val remote = conv.remoteChatId ?: return
        send(bridge, Payload.NetRead(remote, eventId, System.currentTimeMillis()))
    }

    /**
     * Antwort auf einen Status aus dem Netz: als Nachricht mit Status-Zitat in den Einzelchat mit dem Verfasser – gibt es ihn
     * noch nicht, legt die Bridge ihn an (create_dm mit der Ghost-ID). Liefert die ID der Nachricht bzw. null.
     */
    suspend fun replyToStatus(story: StoryEntity, text: String): String? {
        if (story.network == null || story.netEventId == null) return null
        val conv = directChatForStatus(story) ?: return null
        return sendText(conv, text, replyTo = null, story = story)
    }

    /**
     * Einzelchat im Netz mit dem Verfasser eines Status – vorhanden oder neu angelegt (für die Status-Antwort und „Chat
     * öffnen“ im Status-Betrachter). null, wenn es keinen gibt und die Bridge keinen anlegen kann.
     */
    /**
     * Einzelchat im Netz mit dem Kontakt [contactId] (x:-ID, etwa ein erwähntes Mitglied einer Netz-Gruppe): der vorhandene
     * oder neu über die Bridge (create_dm); null = keiner möglich.
     */
    suspend fun directChatWith(contactId: String): String? {
        net.chatWith(contactId)?.takeIf { it.netKind == null || it.netKind == KIND_DM }?.let { return it.id }
        val contact = net.extContact(contactId) ?: return null
        return startChat(contact.bridgeKey, contact.network, contact.remoteUserId, contact.name).getOrElse {
            Log.w(TAG, "Einzelchat zur Erwähnung nicht angelegt: ${it.message}")
            null
        }
    }

    suspend fun directChatForStatus(story: StoryEntity): ConversationEntity? {
        if (story.network == null) return null
        net.chatWith(story.authorKey)?.takeIf { it.netKind == null || it.netKind == KIND_DM }?.let { return it }
        val contact = net.extContact(story.authorKey)
        val bridgeKey = contact?.bridgeKey ?: conversations.get(story.netChatId ?: return null)?.bridgeKey ?: return null
        val ghostId = contact?.remoteUserId ?: NetIds.ghostIdOf(story.authorKey) ?: return null
        val id = startChat(bridgeKey, story.network, ghostId, contact?.name).getOrElse {
            Log.w(TAG, "Einzelchat zum Status nicht angelegt: ${it.message}")
            return null
        }
        return conversations.get(id)
    }


    // ---------------------------------------------------------------- Einladungen in Gruppen (Bridge-Link 1.28)

    /** Kann die Bridge [b] des Netz-Chats [conv] mit Einladungen beitreten (groupinvite.v1)? */
    fun canJoinInvites(b: BridgeEntity?, conv: ConversationEntity?): Boolean =
        b != null && conv?.type == ConversationType.NETWORK && NetGroupInvites.FEATURE in featuresOf(b)

    /** [canJoinInvites] mit der gespeicherten Bridge des Chats. */
    suspend fun canJoinInvites(conv: ConversationEntity?): Boolean = canJoinInvites(conv?.bridgeKey?.let { net.bridge(it) }, conv)

    /** Präfixe der Einladungslinks des Netzes von [conv] (NetNetwork.caps „inviteLinks“), nur mit groupinvite.v1; leer = keine. */
    fun inviteLinkPrefixes(b: BridgeEntity?, conv: ConversationEntity?): List<String> =
        if (b == null || conv == null || !canJoinInvites(b, conv)) emptyList() else NetGroupInvites.linkPrefixes(networkCaps(b, conv.network))

    /** [inviteLinkPrefixes] mit der gespeicherten Bridge des Chats. */
    suspend fun inviteLinkPrefixes(conv: ConversationEntity?): List<String> = inviteLinkPrefixes(conv?.bridgeKey?.let { net.bridge(it) }, conv)

    /**
     * Mit der Einladung [invite] bzw. dem Einladungslink [link] aus dem Netz-Chat [conv] beitreten (net.cmd join_invite, Bridge-Link
     * 1.28). Liefert die App-ID des Chats der Gruppe (vorläufig angelegt, NetChat ergänzt ihn gleich) bzw. null, wenn ein Admin den
     * Beitritt erst freigeben muss; Fehler als [CommandFailed] mit dem Text der Bridge.
     */
    suspend fun joinInvite(conv: ConversationEntity, invite: NetGroupInvites.Invite?, link: String? = null): Result<String?> {
        val bridge = conv.bridgeKey
        val chat = conv.remoteChatId
        if (bridge == null || chat == null || (invite == null && link == null)) return Result.failure(CommandFailed(null, errorText(null)))
        if (!canJoinInvites(conv)) {
            return Result.failure(CommandFailed(UNSUPPORTED, Strings.get(R.string.net_invite_unsupported, displayName(conv.network))))
        }
        val args = if (link != null) NetGroupInvites.linkArgs(chat, link) else NetGroupInvites.joinArgs(chat, invite!!)
        val r = command(bridge, NetGroupInvites.CMD, args, timeoutMs = JOIN_INVITE_TIMEOUT_MS)
            ?: return Result.failure(CommandFailed(null, Strings.get(R.string.net_error_bridge_silent, displayName(conv.network))))
        if (!r.ok) {
            Log.w(TAG, "Beitritt per Einladung abgelehnt: ${r.error?.code}")
            return Result.failure(CommandFailed(r.error?.code, r.error?.message?.takeIf { it.isNotBlank() } ?: errorText(r.error)))
        }
        val res = NetGroupInvites.result(dataOf(r))
        val remote = res.chatId ?: return Result.success(null)
        val id = NetIds.chat(bridge, remote)
        if (conversations.get(id) == null) {
            val now = System.currentTimeMillis()
            conversations.insertIgnore(
                ConversationEntity(
                    id = id, type = ConversationType.NETWORK, createdAt = now, lastActivity = now,
                    title = invite?.name?.take(ChatRepository.MAX_NAME), network = conv.network, bridgeKey = bridge, remoteChatId = remote,
                    netKind = if (invite?.parent == true) NetCommunity.KIND_SPACE else "group", netLogin = conv.netLogin,
                ),
            )
        }
        return Result.success(id)
    }

    // ---------------------------------------------------------------- Befehle (P5)

    /**
     * Befehl an die Bridge (NetCommand) und auf die Antwort warten. null = keine Antwort in [timeoutMs] (Bridge nicht
     * erreichbar) bzw. nicht verschickt.
     */
    suspend fun command(bridgeKey: String, cmd: String, args: JsonObject? = null, timeoutMs: Long = COMMAND_TIMEOUT_MS): Payload.NetResult? {
        val id = "$cmd:${UUID.randomUUID()}"
        val wait = CompletableDeferred<Payload.NetResult>()
        waiting[id] = wait
        return try {
            if (!send(bridgeKey, Payload.NetCommand(id, cmd, args?.toString()), ttl = COMMAND_TTL_MS)) null else withTimeoutOrNull(timeoutMs) { wait.await() }
        } finally {
            waiting.remove(id)
        }
    }

    private fun dataOf(r: Payload.NetResult?): JsonObject? = r?.data?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }

    private fun JsonObject.str(key: String): String? = this[key]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }

    /** Fehlertext einer Antwort (bzw. „Bridge nicht erreichbar“, wenn keine kam). */
    private fun resultError(r: Payload.NetResult?): String = if (r == null) Strings.get(R.string.net_error_no_answer) else errorText(r.error)

    /** Ein Kontakt aus der Kontaktliste des Netzes (für „Neuer Chat“, Abschnitt „über …“). */
    data class NetContact(
        val id: String,
        val bridgeKey: String,
        val network: String,
        val ghostId: String,
        val name: String,
        val identifiers: List<String>,
        /** ID im Netz (bei WhatsApp „lid-…“ bzw. die Nummer) – für create_dm, wenn keine Telefonnummer bekannt ist. */
        val remoteId: String? = null,
        /** Favorit im Netz (optionales Feld `favorite` der Bridge, etwa die Favoriten in WhatsApp) – oben in „Über …“. */
        val favorite: Boolean = false,
    ) {
        /** Was „Neuer Chat“ der Bridge als Kennung gibt: die Telefonnummer, sonst die ID im Netz. */
        val identifier: String get() = identifiers.firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:") ?: remoteId ?: ghostId
    }

    /** Fehlschlag eines NetCommand mit dem Fehlercode der Bridge ([code], etwa [UNSUPPORTED]; null = keine Antwort). */
    class CommandFailed(val code: String?, message: String) : IllegalStateException(message) {
        /** Das Netz kann das nicht (etwa keine Kontaktliste) – nicht erneut fragen. */
        val unsupported: Boolean get() = code == UNSUPPORTED
    }

    /**
     * Kontaktliste des Netzes laut Bridge (NetCommand „contacts“); die Kontakte landen auch in ext_contacts. Fehlschlag als
     * [CommandFailed] („unsupported“: das Netz hat keine).
     */
    suspend fun contacts(bridgeKey: String, network: String): Result<List<NetContact>> {
        // Mit Netz: Ohne gibt ein Gateway mit mehreren Bridges die Kontakte aller Netze zusammen – unter „Über Matrix“
        // standen dann auch die von WhatsApp.
        val args = network.takeIf { it.isNotBlank() }?.let { buildJsonObject { put("network", it) } }
        // Ohne Kontaktliste laut Bridge (Discord, LinkedIn) gar nicht erst fragen.
        if (network.isNotBlank() && net.bridge(bridgeKey)?.let { contactList(it, network) } == false) {
            return Result.failure(CommandFailed(UNSUPPORTED, errorText(NetError(UNSUPPORTED))))
        }
        val r = command(bridgeKey, "contacts", args, timeoutMs = CONTACTS_TIMEOUT_MS)
        if (r == null || !r.ok) return Result.failure(CommandFailed(r?.error?.code, resultError(r)))
        val list = dataOf(r)?.get("contacts")?.let { runCatching { it.jsonArray }.getOrNull() }.orEmpty()
        val now = System.currentTimeMillis()
        val out = list.mapNotNull { e ->
            val o = runCatching { e.jsonObject }.getOrNull() ?: return@mapNotNull null
            val ghostId = o.str("ghostId")?.takeIf { it.isNotBlank() && NetIds.isGhostId(it) } ?: return@mapNotNull null
            if (network.isNotBlank() && !NetIds.inNetwork(ghostId, network)) return@mapNotNull null
            val ids = o["identifiers"]?.let { runCatching { it.jsonArray.mapNotNull { x -> x.jsonPrimitive.contentOrNull } }.getOrNull() }.orEmpty().take(16)
            val name = o.str("name")?.takeIf { it.isNotBlank() }?.take(ChatRepository.MAX_NAME)
                ?: ids.firstOrNull()?.removePrefix("tel:") ?: return@mapNotNull null
            val favorite = runCatching { o["favorite"]?.jsonPrimitive?.booleanOrNull }.getOrNull() == true
            NetContact(NetIds.ghost(bridgeKey, network, ghostId), bridgeKey, network, ghostId, name, ids, o.str("remoteId"), favorite)
        }
        // Namen und Kennungen merken (ohne vorhandene Profilbilder und Info zu verlieren).
        for (c in out) {
            val old = net.extContact(c.id)
            net.upsertExtContact(
                (old ?: ExtContactEntity(c.id, bridgeKey, network, c.ghostId, updatedAt = now)).copy(
                    name = old?.name?.takeIf { it.isNotBlank() } ?: c.name,
                    identifiers = json.encodeToString(ListSerializer(String.serializer()), c.identifiers),
                    updatedAt = now,
                ),
            )
        }
        return Result.success(out.sortedBy { it.name.lowercase() })
    }

    /**
     * Neuer Chat mit einer Telefonnummer bzw. Kennung bzw. einem Kontakt der Liste ([identifier]): Die Bridge legt den
     * Chat an (NetCommand „create_dm“). Liefert die Chat-ID der App – der Chat steht gleich da, NetChat ergänzt ihn.
     * [timeoutMs] = so lange auf die Bridge warten; aus einer Auswahl heraus (Teilen, Weiterleiten) kürzer
     * ([PICKER_START_TIMEOUT_MS]). Kommt keine Antwort: „WhatsApp-Bridge antwortet nicht“.
     */
    suspend fun startChat(bridgeKey: String, network: String, identifier: String, name: String? = null, timeoutMs: Long = CONTACTS_TIMEOUT_MS): Result<String> {
        val r = command(bridgeKey, "create_dm", buildJsonObject { put("identifier", identifier.trim()) }, timeoutMs = timeoutMs)
        if (r == null) return Result.failure(IllegalStateException(Strings.get(R.string.net_error_bridge_silent, displayName(network))))
        if (!r.ok) {
            val text = if (r.error?.code == "bad_request") Strings.get(R.string.net_new_chat_not_found) else resultError(r)
            return Result.failure(IllegalStateException(text))
        }
        val data = dataOf(r) ?: return Result.failure(IllegalStateException(errorText(null)))
        val chatId = data.str("chatId") ?: return Result.failure(IllegalStateException(Strings.get(R.string.net_new_chat_not_found)))
        val id = NetIds.chat(bridgeKey, chatId)
        val peer = data.str("ghostId")?.let { NetIds.ghost(bridgeKey, network, it) }
        val now = System.currentTimeMillis()
        if (conversations.get(id) == null) {
            conversations.insertIgnore(
                ConversationEntity(
                    id = id,
                    type = ConversationType.NETWORK,
                    createdAt = now,
                    lastActivity = now,
                    peerKey = peer,
                    title = name?.take(ChatRepository.MAX_NAME) ?: peer?.let { net.extContact(it)?.name },
                    network = network,
                    bridgeKey = bridgeKey,
                    remoteChatId = chatId,
                    netKind = KIND_DM,
                ),
            )
        }
        return Result.success(id)
    }

    /**
     * Ältere Nachrichten eines Netz-Chats nachladen (beim Hochscrollen; NetCommand „backfill“). Kommt als NetBackfill
     * (rückwärts); bei WhatsApp ggf. erst, wenn das Handy geantwortet hat. Gibt es nichts Älteres, fragt die App eine Weile
     * nicht mehr.
     */
    fun requestBackfill(conv: ConversationEntity) {
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        val now = System.currentTimeMillis()
        val state = _backfill.value[conv.id]
        if (state != null && (state.loading && now - state.at < BACKFILL_LOADING_MS || state.done && now - state.at < BACKFILL_DONE_MS)) return
        _backfill.update { it + (conv.id to BackfillView(loading = true, at = now)) }
        scope.launch {
            val r = command(bridge, "backfill", buildJsonObject { put("chatId", chat) }, timeoutMs = BACKFILL_LOADING_MS)
            val data = dataOf(r)
            val done = r?.ok == true && data?.str("done") == "true" ||
                r?.error?.code == "unsupported" || r?.error?.code == "no_such_chat"
            val pending = r?.ok == true && data?.str("pending") == "true"
            _backfill.update { m ->
                when {
                    done -> m + (conv.id to BackfillView(loading = false, done = true))
                    // Läuft beim Handy weiter: Anzeige bleibt, bis NetBackfill kommt (oder die Frist abläuft).
                    pending -> m
                    else -> m - conv.id
                }
            }
            if (r != null && !r.ok && !done) Log.w(TAG, "Verlauf für ${conv.id.take(16)} nicht geladen: ${r.error?.code}")
        }
    }

    /**
     * Datei ganz da: Ein Bild aus einem Netz-Chat ohne Vorschaubild (etwa aus dem Verlauf) bekommt eine Vorschau aus der
     * Datei – dann zeigt die Blase es als Bild statt als Dokument. Ebenso eins mit dem kleinen Vorschaubild des Netzes (bei
     * WhatsApp gut 100 Pixel breit, in der Blase verschwommen): Die Vorschau aus der Datei ersetzt es.
     */
    suspend fun onFileComplete(fileId: String) {
        // Foto eines Status aus dem Netz (Angebot): ersetzt die Vorschau im Betrachter.
        runCatching { stories.onFileComplete(fileId) }.onFailure { Log.w(TAG, "Status-Foto aus dem Netz", it) }
        val f = db.files().get(fileId)?.takeIf { it.mime.startsWith("image/") } ?: return
        val m = messages.get(f.messageId ?: return)?.takeIf { it.kind == MessageKind.FILE && it.fileId == fileId && !it.deleted && !it.viewOnce } ?: return
        val old = m.mediaPath
        if (old != null && !smallPreview(old)) return
        if (conversations.get(m.conversationId)?.type != ConversationType.NETWORK) return
        // Entschlüsselt nur für die Dauer der Vorschau – keine dauerhafte Klartextkopie im Cache.
        val bytes = transfers().withDecrypted(fileId) { file ->
            val bitmap = eu.threedns.meshup.files.OrientedImages.decode(file, PREVIEW_SIDE) ?: return@withDecrypted null
            java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
        } ?: return
        val path = media.saveThumbnail(m.id, bytes)
        val set = if (old == null) net.setPreviewPath(m.id, path) else net.replacePreviewPath(m.id, old, path)
        if (set == 0) media.delete(path) else media.delete(old)
    }

    /** Ist die Vorschau nur das kleine Vorschaubild des Netzes (kürzer als [SMALL_PREVIEW] Pixel an der langen Seite)? */
    private fun smallPreview(path: String): Boolean {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(path, o)
        return o.outWidth > 0 && o.outHeight > 0 && maxOf(o.outWidth, o.outHeight) < SMALL_PREVIEW
    }

    /** Vom Computer gewünschte Dateien, die beim ersten „nicht mehr auf dem Server“ gleich nachgefordert werden. */
    private val requestWhenExpired: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Der Computer will die Datei [fileId] laden (Anfrage „download“). Er kennt „Beim Handy nachfordern“ nicht: Ist das
     * Medium nicht mehr auf dem Server des Netzes, fordert die App es selbst nach – jetzt, wenn das Gateway es schon gemeldet
     * hat, sonst bei seiner Meldung. Dateien, die nicht aus einem Netz-Chat stammen, betrifft das nie (keine Meldung).
     */
    fun wantedByComputer(fileId: String) {
        if (_mediaProblems.value[fileId]?.let { it.code == "media_expired" && !it.requesting } == true) {
            requestMedia(fileId)
            return
        }
        if (requestWhenExpired.size > MAX_RESTORE_CHECKED) requestWhenExpired.clear()
        requestWhenExpired.add(fileId)
    }

    /** Medium, das der Server des Netzes nicht mehr hat, beim Handy nachfordern (NetCommand „media_request“). */
    fun requestMedia(fileId: String) {
        scope.launch {
            val f = db.files().get(fileId) ?: return@launch
            val conv = messages.get(f.messageId ?: return@launch)?.let { conversations.get(it.conversationId) }?.takeIf { it.type == ConversationType.NETWORK }
                ?: return@launch
            val bridge = conv.bridgeKey ?: return@launch
            _mediaProblems.update { m -> m[fileId]?.let { m + (fileId to it.copy(requesting = true)) } ?: m }
            val r = command(bridge, "media_request", buildJsonObject { put("fileId", fileId) }, timeoutMs = MEDIA_REQUEST_TIMEOUT_MS)
            if (r?.ok == true) {
                _mediaProblems.update { it - fileId }
                transfers().startDownload(fileId)
            } else {
                _mediaProblems.update { it + (fileId to MediaProblem(r?.error?.code ?: "timeout", mediaErrorText(r?.error))) }
            }
        }
    }

    /** Datei-ID → wann zuletzt geprüft wurde, ob das Gateway ihr Medium wiederherstellen muss (nur im Speicher). */
    private val restoreChecked = ConcurrentHashMap<String, Long>()

    /**
     * Nach diesen gewünschten Dateien wurde gerade gefragt (FileTransfers.onQueried). Kommt für ein Medium aus einem
     * Netz-Chat danach nichts – kein Block, kein Hinweis des Gateways –, kennt das Gateway das Angebot nicht mehr: Früher
     * vergaß es Angebote, die 30 Tage niemand abgerufen hatte, und alte Bilder blieben für immer bei 0 %. Dann stellt es
     * das Angebot wieder her ([restoreMedia]). Je Datei höchstens alle [MEDIA_RESTORE_EVERY_MS] geprüft.
     */
    fun mediaQueried(fileIds: List<String>) {
        val now = System.currentTimeMillis()
        val due = fileIds.filter { now - (restoreChecked[it] ?: 0L) >= MEDIA_RESTORE_EVERY_MS }
        if (due.isEmpty()) return
        if (restoreChecked.size > MAX_RESTORE_CHECKED) restoreChecked.clear()
        due.forEach { restoreChecked[it] = now }
        scope.launch {
            // So lange hat das Gateway Zeit zu antworten (erster Block bzw. „abgelaufen“).
            delay(MEDIA_RESTORE_WAIT_MS)
            for (id in due) runCatching { restoreMedia(id) }.onFailure { Log.w(TAG, "Medium wiederherstellen", it) }
        }
    }

    /**
     * Angebot für das Medium [fileId] beim Gateway wiederherstellen (NetCommand „media_restore“, Bridge-Link 1.31): Datei-ID,
     * Schlüssel und Größe aus dem eigenen Angebot, dazu Chat und Nachricht – die Bridge nennt die Adresse des Mediums neu,
     * danach lädt es wie gewohnt. Nur, wenn noch nichts angekommen ist und das Gateway kein Problem gemeldet hat; kennt das
     * Gateway die Datei (noch), ändert sich nichts.
     */
    private suspend fun restoreMedia(fileId: String) {
        if (_mediaProblems.value.containsKey(fileId)) return
        val f = db.files().get(fileId)?.takeIf { it.wanted && !it.complete && !it.own } ?: return
        if ((transfers().progress.value[fileId]?.haveCount ?: f.haveCount) > 0) return
        val m = messages.get(f.messageId ?: return) ?: return
        val conv = conversations.get(m.conversationId)?.takeIf { it.type == ConversationType.NETWORK } ?: return
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        if (net.bridge(bridge)?.let { MEDIA_LOCATE in featuresOf(it) } != true) return
        val args = buildJsonObject {
            put("fileId", fileId)
            put("chatId", chat)
            put("eventId", m.id)
            put("key", f.key.toHex())
            put("size", f.size)
            put("chunkSize", f.chunkSize)
            put("name", f.name)
            put("mime", f.mime)
        }
        val r = command(bridge, "media_restore", args, timeoutMs = MEDIA_RESTORE_TIMEOUT_MS) ?: return
        when {
            r.ok -> if (dataOf(r)?.str("state") == "restored") {
                Log.i(TAG, "Medium ${fileId.take(8)} beim Gateway wiederhergestellt")
                transfers().startDownload(fileId)
            }
            // Die Nachricht bzw. ihr Medium gibt es bei der Bridge nicht mehr: sagen statt für immer 0 %.
            r.error?.code == "no_such_event" -> _mediaProblems.update { it + (fileId to MediaProblem("no_such_event", Strings.get(R.string.net_media_gone))) }
            else -> Log.d(TAG, "Medium ${fileId.take(8)} nicht wiederhergestellt: ${r.error?.code}")
        }
    }

    /** Wann die Info eines Kontakts zuletzt erfragt wurde (nur im Speicher). */
    private val infoAsked = ConcurrentHashMap<String, Long>()

    /**
     * Kontakt-Info neu abfragen (beim Öffnen der Info, NetCommand „ghost_info“). Die Bridge fragt das Netz höchstens alle
     * paar Stunden nach der Info, prüft dabei aber das Profilbild (seit Bridge-Link 1.4) – macht ein Kontakt sein Bild
     * sichtbar, meldet das Netz das sonst nicht. Deshalb hier höchstens alle paar Minuten je Kontakt.
     */
    fun refreshGhostInfo(contact: ExtContactEntity) {
        val now = System.currentTimeMillis()
        if (now - contact.infoAt < GHOST_INFO_EVERY_MS && now - (infoAsked[contact.id] ?: 0) < GHOST_REFRESH_EVERY_MS) return
        infoAsked[contact.id] = now
        scope.launch {
            // Die Info kommt als NetGhost an alle eigenen Geräte; die Antwort selbst braucht es nicht.
            val r = command(contact.bridgeKey, "ghost_info", buildJsonObject { put("ghostId", contact.remoteUserId) })
            if (r != null && !r.ok) Log.d(TAG, "Kontakt-Info nicht abgefragt: ${r.error?.code}")
        }
    }

    /**
     * Kontakt im Netz wird gezeigt („Senden an …“, „Weiterleiten“): sein Bild holen, wenn es fehlt ([ensureAvatar]). Kennt
     * MeshUp noch gar keine Bildadresse – die Kontaktliste der Bridge nennt keine, erst ein NetGhost –, einmal die Info
     * erfragen („ghost_info“): Die Bridge prüft dabei das Profilbild und meldet es mit dem NetGhost; ist die Adresse da,
     * holt die Zeile das Bild ([eu.threedns.meshup.ui.networks.NetPickerState.avatarKey]). Hat die Bridge schon
     * nachgesehen ([ExtContactEntity.infoAt]) und kein Bild gefunden, bleibt es dabei; sonst je Kontakt höchstens alle
     * paar Minuten – Scrollen durch eine lange Liste fragt nicht ständig nach.
     */
    fun ensureShownAvatar(contact: ExtContactEntity) {
        if (contact.avatar != null) {
            ensureAvatar(contact)
            return
        }
        if (contact.infoAt > 0) return
        val now = System.currentTimeMillis()
        val asked = infoAsked[contact.id]
        if (asked != null && now - asked < GHOST_REFRESH_EVERY_MS) return
        infoAsked[contact.id] = now
        scope.launch {
            shownInfoPermits.withPermit {
                val r = command(contact.bridgeKey, "ghost_info", buildJsonObject { put("ghostId", contact.remoteUserId) })
                if (r != null && !r.ok) Log.d(TAG, "Kontakt-Info nicht abgefragt: ${r.error?.code}")
            }
        }
    }

    /**
     * Profilbild eines Kontakts holen, wenn es fehlt bzw. sich geändert hat ([force]). Beliebig oft aufrufbar: Jedes Bild ist
     * nur einmal unterwegs, und nach einem Fehlschlag wird es erst nach einer Pause wieder geholt ([NetAvatarBackoff]).
     * Liefert true, solange das Bild unterwegs ist (eben angestoßen oder schon vorher) – false, wenn es nichts zu holen gibt
     * bzw. die Pause noch läuft.
     */
    fun ensureAvatar(contact: ExtContactEntity, force: Boolean = false): Boolean {
        val uri = contact.avatar?.takeIf { it.startsWith("mxc://") } ?: return false
        if (!force && !NetAvatars.missing(contact) { java.io.File(it).exists() }) return false
        return fetchAvatar(contact.bridgeKey, uri, contact.id) { path ->
            // Inzwischen anderes Bild: nur übernehmen, wenn die URI noch stimmt.
            if (net.extContact(contact.id)?.avatar == uri) net.setExtAvatarPath(contact.id, path)
        }
    }

    /**
     * Profil- bzw. Gruppenbild per NetCommand „avatar“ vom Gateway; [store] bekommt den Pfad der gespeicherten Datei. Liefert
     * true, wenn das Bild jetzt unterwegs ist, false während der Pause nach einem Fehlschlag ([avatarBackoff]).
     */
    private fun fetchAvatar(bridgeKey: String, uri: String, owner: String, store: suspend (String) -> Unit): Boolean {
        val key = "$owner|$uri"
        if (key in avatarsInFlight) return true
        if (!avatarBackoff.mayFetch(owner, uri)) return false
        if (!avatarsInFlight.add(key)) return true
        scope.launch {
            var stored = false
            try {
                avatarPermits.withPermit {
                    val r = command(bridgeKey, "avatar", buildJsonObject { put("uri", uri) })
                    val image = dataOf(r)?.str("image")?.let { runCatching { java.util.Base64.getDecoder().decode(it) }.getOrNull() }
                    if (r?.ok != true || image == null || image.isEmpty()) {
                        Log.d(TAG, "Profilbild nicht geholt: ${r?.error?.code ?: "keine Antwort"}")
                        return@withPermit
                    }
                    val (path, _) = media.saveAvatar(avatarOwner(owner), image)
                    store(path)
                    stored = true
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Etwa Speicher voll beim Ablegen: ein Fehlschlag (Pause, siehe finally), kein Absturz.
                Log.w(TAG, "Profilbild nicht gespeichert", e)
            } finally {
                // Auch ein Abbruch bzw. eine Ausnahme zählt als Fehlschlag – sonst ginge es mit der nächsten Nachricht weiter.
                if (stored) avatarBackoff.succeeded(owner, uri) else avatarBackoff.failed(owner, uri)
                avatarsInFlight.remove(key)
            }
        }
        return true
    }

    /** Bilder nicht beigetretener Gruppen einer Community (URI → Datei), solange die App läuft. */
    private val groupPictures = ConcurrentHashMap<String, String>()

    /**
     * Bild einer Gruppe einer Community, in der ich nicht bin (community_groups `avatar`, Bridge-Link 1.29): per NetCommand
     * „avatar“ wie Profilbilder, gemerkt je URI (unter [owner] gespeichert). null = keins bzw. (noch) nicht geholt – nach einem
     * Fehlschlag erst nach einer Pause wieder ([avatarBackoff]).
     */
    suspend fun communityGroupPicture(bridgeKey: String, uri: String, owner: String): String? {
        if (!uri.startsWith("mxc://")) return null
        groupPictures[uri]?.takeIf { java.io.File(it).exists() }?.let { return it }
        if (!avatarBackoff.mayFetch(owner, uri)) return null
        return avatarPermits.withPermit {
            groupPictures[uri]?.takeIf { java.io.File(it).exists() }?.let { return@withPermit it }
            val r = command(bridgeKey, "avatar", buildJsonObject { put("uri", uri) })
            val image = dataOf(r)?.str("image")?.let { runCatching { java.util.Base64.getDecoder().decode(it) }.getOrNull() }
            if (r?.ok != true || image == null || image.isEmpty()) {
                avatarBackoff.failed(owner, uri)
                return@withPermit null
            }
            val (path, _) = media.saveAvatar(avatarOwner(owner), image)
            avatarBackoff.succeeded(owner, uri)
            groupPictures[uri] = path
            path
        }
    }

    /** Stumm im Netz (NetCommand „mute“): für immer bzw. aus. Liefert false mit Hinweis im Chat, wenn es scheiterte. */
    suspend fun setChatMuted(conv: ConversationEntity, muted: Boolean): Boolean =
        chatSetting(conv, "mute", buildJsonObject { put("chatId", conv.remoteChatId); put("until", if (muted) -1L else 0L) })

    /** Im Netz anheften (NetCommand „pin“) – bei WhatsApp „Chat anheften“. */
    suspend fun setChatPinned(conv: ConversationEntity, pinned: Boolean): Boolean =
        chatSetting(conv, "pin", buildJsonObject { put("chatId", conv.remoteChatId); put("pinned", pinned) })

    /** Im Netz archivieren bzw. zurückholen (NetCommand „archive“); MeshUp selbst zeigt den Chat weiter. */
    suspend fun setChatArchived(conv: ConversationEntity, archived: Boolean): Boolean {
        net.setNetArchived(conv.id, archived)
        val ok = chatSetting(conv, "archive", buildJsonObject { put("chatId", conv.remoteChatId); put("archived", archived) })
        if (!ok) net.setNetArchived(conv.id, !archived)
        return ok
    }

    /** Im Netz als ungelesen markieren bzw. die Markierung aufheben (NetCommand „mark_unread“, seit Bridge-Link 1.1). */
    suspend fun setChatMarkedUnread(conv: ConversationEntity, unread: Boolean): Boolean =
        chatSetting(conv, "mark_unread", buildJsonObject { put("chatId", conv.remoteChatId); put("unread", unread) })

    /**
     * Beim Lesen eines Netz-Chats, der als ungelesen markiert war (etwa am Handy, [NetChatState.hasMarker]): die Markierung
     * auch im Netz aufheben, im Hintergrund und ohne Hinweis (scheitert es, kommt sie mit dem nächsten NetChat wieder).
     */
    fun clearMarkedUnread(conv: ConversationEntity) {
        if (conv.type != ConversationType.NETWORK) return
        scope.launch { chatSetting(conv, "mark_unread", buildJsonObject { put("chatId", conv.remoteChatId); put("unread", false) }, quiet = true) }
    }

    /**
     * Über welche eigene Nummer ein Netz-Chat läuft (etwa der Status-Chat eines eigenen Status „In WhatsApp gepostet“) – nur
     * bei mehreren Logins desselben Netzes an der Bridge, sonst null (siehe [NetChatState.loginLabel]).
     */
    suspend fun loginLabel(netChatId: String?): String? {
        val conv = conversations.get(netChatId ?: return null)?.takeIf { it.type == ConversationType.NETWORK } ?: return null
        val bridge = conv.bridgeKey ?: return null
        return NetChatState.loginLabel(conv.netLogin, conv.network, net.logins(bridge))
    }

    /** Kann die Bridge dieses Chats Favoriten im Netz ändern (Bridge-Link 1.6, favorites.v1)? */
    suspend fun supportsFavorites(bridgeKey: String?): Boolean = bridgeKey?.let { net.bridge(it) }?.let { FAVORITES in featuresOf(it) } == true

    /**
     * MeshUp-Favorit eines Netz-Chats auch im Netz setzen (NetCommand „favorite“). Kann die Bridge es nicht (noch keine
     * vollständige Liste, älteres Netz), bleibt es ein Favorit nur in MeshUp – ohne Hinweis, [onChat] lässt ihn stehen. Im
     * Hintergrund: Der MeshUp-Favorit gilt sofort.
     */
    fun setChatFavorite(conv: ConversationEntity, favorite: Boolean) {
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        scope.launch {
            if (!supportsFavorites(bridge)) return@launch
            val r = command(bridge, "favorite", buildJsonObject { put("chatId", chat); put("favorite", favorite) })
            if (r?.ok != true) Log.i(TAG, "Favorit für ${conv.id.take(16)} nur in MeshUp: ${r?.error?.code ?: "keine Antwort"}")
        }
    }

    private suspend fun chatSetting(conv: ConversationEntity, cmd: String, args: JsonObject, quiet: Boolean = false): Boolean {
        val bridge = conv.bridgeKey ?: return false
        if (conv.remoteChatId == null) return false
        val r = command(bridge, cmd, args)
        if (r?.ok == true) return true
        val text = Strings.get(R.string.net_setting_failed, resultError(r))
        if (!quiet) _problems.tryEmit(Problem(conv.id, text))
        Log.w(TAG, "Netz-Einstellung $cmd für ${conv.id.take(16)} nicht übernommen: ${r?.error?.code ?: "keine Antwort"}")
        return false
    }

    /** Text zu einem Problem mit einem Medium. */
    fun mediaErrorText(e: NetError?): String = when (e?.code) {
        "media_expired" -> Strings.get(R.string.net_media_expired)
        "not_logged_in" -> Strings.get(R.string.net_error_not_logged_in)
        "network_error", "timeout" -> Strings.get(R.string.net_media_unreachable)
        null -> Strings.get(R.string.net_media_unreachable)
        else -> e.message?.takeIf { it.isNotBlank() }?.let { Strings.get(R.string.net_media_failed, it) } ?: Strings.get(R.string.net_media_unreachable)
    }

    /** Dateiname-Stamm für ein Profilbild (nach der URI – ein neues Bild ergibt eine neue Datei). */
    private fun avatarOwner(key: String): String = "net-" + eu.threedns.meshup.crypto.Crypto.sha256(key.toByteArray()).copyOf(12).joinToString("") { "%02x".format(it) }

    /** Kennung des Bildes eines Netz-Chats (in avatarHash): ändert sich mit der URI. */
    private fun avatarStamp(uri: String): String = "net:" + avatarOwner(uri).removePrefix("net-")

    // ---------------------------------------------------------------- Mitglieder (Bridge-Link 1.14, member.v1)

    /** Kann die Bridge Mitglieder verwalten ([NetMembers.FEATURE])? */
    fun supportsMembers(b: BridgeEntity?): Boolean = b != null && NetMembers.FEATURE in featuresOf(b)

    /**
     * Was ich in der Netz-Gruppe [conv] an Mitgliederverwaltung anbieten kann: Feature der Bridge [bridge], member_actions
     * des Chats und meine Rolle (laut letztem NetChat, sonst laut [members]).
     */
    fun memberOptions(conv: ConversationEntity?, members: List<GroupMemberEntity>, bridge: BridgeEntity?): NetMembers.Options {
        if (conv == null || conv.type != ConversationType.NETWORK) return NetMembers.Options.NONE
        val role = NetMembers.ownRole(ownRoles[conv.id], members.firstOrNull { it.memberKey == myKey }?.admin)
        return NetMembers.options(
            supported = supportsMembers(bridge),
            group = NetMembers.isGroup(conv.netKind, conv.peerKey),
            active = conv.active,
            caps = NetCaps.parse(conv.capabilities, conv.network),
            role = role,
            // Admins ernennen: mit community.v1, wenn das Netz „promote“ kann (caps.communityCmds, ohne Liste immer).
            community = bridge != null && NetCommunity.can(NetCommunity.PROMOTE, featuresOf(bridge), networkCaps(bridge, conv.network)),
            // Moderatoren (Bridge-Link 1.30): nur, wo communityCmds „moderator“ nennt (Matrix).
            moderators = bridge != null && NetCommunity.can(NetCommunity.MODERATOR, featuresOf(bridge), networkCaps(bridge, conv.network)),
        )
    }

    /** [memberOptions] mit dem gespeicherten Stand (für den Computer). */
    suspend fun memberOptions(conv: ConversationEntity): NetMembers.Options =
        memberOptions(conv, db.groups().members(conv.id), conv.bridgeKey?.let { net.bridge(it) })

    /**
     * Wen man in die Netz-Gruppe [conv] hinzufügen kann: Kontakte des Netzes ([contacts], NetCommand „contacts“) ohne die,
     * die schon drin bzw. gebannt sind ([taken]), und – bei mehreren Bridges kommen alle Kontakte – nur aus diesem Netz.
     */
    fun memberCandidates(conv: ConversationEntity, contacts: List<NetContact>, taken: Set<String>): List<NetContact> =
        contacts.filter { it.id !in taken && it.id != myKey && NetIds.inNetwork(it.ghostId, conv.network) }

    /** Ghost-ID der Bridge zum Mitglied [memberKey] (x:-ID); null = unbekannt. */
    private suspend fun ghostIdFor(memberKey: String): String? =
        net.extContact(memberKey)?.remoteUserId?.takeIf { it.isNotBlank() } ?: memberGhosts[memberKey] ?: NetIds.ghostIdOf(memberKey)

    /**
     * Mitglied [memberKey] (x:-ID) der Netz-Gruppe [conv] entfernen, bannen, entbannen bzw. einladen ([action], siehe
     * [NetMembers]; [reason] nur bei Netzen mit Bann). Liefert erst, wenn die Bridge geantwortet hat und – mit [awaitState] –
     * der neue Stand da ist (höchstens [MEMBER_SETTLE_MS] danach); solange steht das Mitglied in [memberOps]. Läuft im
     * Hintergrund weiter, wenn der Aufrufer geht. Fehler: Text für die Snackbar (ohne Überschrift, siehe [memberFailedText]).
     */
    suspend fun memberAction(conv: ConversationEntity, memberKey: String, action: String, reason: String? = null, awaitState: Boolean = true): Result<Unit> {
        val ghost = ghostIdFor(memberKey) ?: return Result.failure(IllegalStateException(Strings.get(R.string.net_member_error_not_found)))
        return memberCommand(conv, memberKey, ghost, action, reason, awaitState)
    }

    /**
     * Person per Telefonnummer bzw. Kennung im Netz ([identifier]) in die Netz-Gruppe [conv] einladen: erst die Ghost-ID
     * bei der Bridge erfragen (resolve_identifier), dann wie [memberAction].
     */
    suspend fun inviteByIdentifier(conv: ConversationEntity, identifier: String): Result<Unit> {
        val bridge = conv.bridgeKey ?: return Result.failure(IllegalStateException(errorText(null)))
        val args = buildJsonObject {
            put("identifier", identifier.trim())
            conv.network?.let { put("network", it) }
        }
        val r = command(bridge, "resolve_identifier", args, timeoutMs = CONTACTS_TIMEOUT_MS)
        if (r == null || !r.ok) {
            val text = if (r?.error?.code == "bad_request") Strings.get(R.string.net_member_error_unknown_person, displayName(conv.network)) else memberErrorText(NetMembers.INVITE, r, conv.network)
            return Result.failure(IllegalStateException(text))
        }
        val ghost = dataOf(r)?.str("ghostId")?.takeIf { NetIds.isGhostId(it) }
            ?: return Result.failure(IllegalStateException(Strings.get(R.string.net_member_error_unknown_person, displayName(conv.network))))
        val key = NetIds.ghost(bridge, conv.network ?: NetIds.networkOf(ghost) ?: NETWORK_FALLBACK, ghost)
        if (NetIds.ghostIdOf(key) != ghost) memberGhosts[key] = ghost
        return memberCommand(conv, key, ghost, NetMembers.INVITE, null, awaitState = true)
    }

    private suspend fun memberCommand(conv: ConversationEntity, memberKey: String, ghost: String, action: String, reason: String?, awaitState: Boolean): Result<Unit> {
        val bridge = conv.bridgeKey
        val chat = conv.remoteChatId
        if (bridge == null || chat == null || !NetMembers.isAction(action)) return Result.failure(IllegalStateException(errorText(null)))
        var started = false
        _memberOps.update { ops ->
            val forChat = ops[conv.id].orEmpty()
            // Läuft für dieses Mitglied schon etwas, bleibt es dabei.
            started = memberKey !in forChat
            if (started) ops + (conv.id to forChat + (memberKey to action)) else ops
        }
        if (!started) return Result.success(Unit)
        val before = chatVersions.value[conv.id] ?: 0L
        return scope.async {
            try {
                // Die Bridge antwortet erst, wenn das Netz fertig ist (höchstens nach 25 s, das Gateway gibt nach 30 s auf).
                val r = command(bridge, NetMembers.CMD, NetMembers.args(chat, ghost, action, reason), timeoutMs = MEMBER_TIMEOUT_MS)
                if (r?.ok != true) {
                    Log.w(TAG, "Mitglied ($action) in ${conv.id.take(16)} nicht geändert: ${r?.error?.code ?: "keine Antwort"}")
                    return@async Result.failure(IllegalStateException(memberErrorText(action, r, conv.network)))
                }
                if (awaitState) {
                    // Neuer Stand: kommt als NetChat (manchmal schon vor der Antwort). Eine Einladung bleibt bei Matrix eine
                    // Einladung (kein Mitglied) – dann reicht der nächste Stand.
                    withTimeoutOrNull(MEMBER_SETTLE_MS) {
                        chatVersions.map { it[conv.id] ?: 0L }.distinctUntilChanged().first { version ->
                            val joined = db.groups().members(conv.id).mapTo(HashSet()) { it.memberKey }
                            val banned = db.groups().bans(conv.id).mapTo(HashSet()) { it.memberKey }
                            val invited = _invited.value[conv.id].orEmpty().mapTo(HashSet()) { it.key }
                            val stored = db.groups().members(conv.id)
                            val admins = stored.filter { it.admin }.mapTo(HashSet()) { it.memberKey }
                            val moderators = stored.filter { it.moderator }.mapTo(HashSet()) { it.memberKey }
                            NetMembers.settled(action, memberKey, joined, banned, invited, admins, moderators) || action == NetMembers.INVITE && version > before
                        }
                    }
                }
                Result.success(Unit)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Mitglied ($action) in ${conv.id.take(16)}", e)
                Result.failure(IllegalStateException(errorText(null)))
            } finally {
                _memberOps.update { ops ->
                    val rest = ops[conv.id].orEmpty() - memberKey
                    if (rest.isEmpty()) ops - conv.id else ops + (conv.id to rest)
                }
            }
        }.await()
    }

    /** Grund eines gescheiterten Befehls „member“ (bzw. „Bridge antwortet nicht“, wenn keine Antwort kam). */
    fun memberErrorText(action: String, r: Payload.NetResult?, network: String?): String {
        if (r == null) return Strings.get(R.string.net_error_bridge_silent, displayName(network))
        val e = NetMembers.errorText(action, r.error?.code, r.error?.message) ?: return errorText(r.error)
        return e.bridgeMessage ?: Strings.get(e.res, displayName(network))
    }

    /** Snackbar-Text zu einem Fehler von [memberAction]: „Anna konnte nicht entfernt werden: …“. */
    fun memberFailedText(action: String, name: String, reason: String?): String =
        Strings.get(NetMembers.failedRes(action), name, reason?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.net_error_unknown))

    // ---------------------------------------------------------------- Communitys (community.v1, NetCommunities)

    /**
     * Kann die Bridge Communitys im Netz [network] verwalten ([NetCommunity.supported]: community.v1 und caps.community des
     * Netzes)? Anzeigen lassen sie sich auch ohne.
     */
    fun supportsCommunities(b: BridgeEntity?, network: String?): Boolean = b != null && NetCommunity.supported(featuresOf(b), networkCaps(b, network))

    /** Kann das Netz [network] der Bridge [b] den Community-Befehl [cmd] (NetCommunity.can, caps.communityCmds)? */
    fun canCommunity(b: BridgeEntity?, network: String?, cmd: String): Boolean = b != null && NetCommunity.can(cmd, featuresOf(b), networkCaps(b, network))

    /** Was das Netz laut caps.communityCmds kann (für den Computer); null = Liste fehlt (alles außer community_join). */
    fun communityCommands(b: BridgeEntity?, network: String?): Set<String>? = b?.let { NetCommunity.commands(networkCaps(it, network)) }

    /** Befehle rund um Communitys und Gruppen-Einstellungen (anlegen, verknüpfen, beitreten, nur Admins …). */
    val communities: NetCommunities by lazy { NetCommunities(this, db) }

    // ---------------------------------------------------------------- Blockieren (Bridge-Link 1.21, block.v1)

    /** Kann die Bridge Kontakte im Netz blockieren ([NetBlock.FEATURE])? */
    fun supportsBlock(b: BridgeEntity?): Boolean = b != null && NetBlock.FEATURE in featuresOf(b)

    /** Was ich im Netz-Einzelchat [conv] anbieten kann: Feature der Bridge [bridge], Fähigkeit des Netzes, Stand des Chats. */
    fun blockOptions(conv: ConversationEntity?, bridge: BridgeEntity?): NetBlock.Options {
        if (conv == null || conv.type != ConversationType.NETWORK) return NetBlock.Options.NONE
        return NetBlock.options(
            supported = supportsBlock(bridge),
            networkCaps = bridge?.let { networkCaps(it, conv.network) },
            dm = NetBlock.isDm(conv.netKind, conv.peerKey),
            blocked = conv.netBlocked,
            chat = NetCaps.parse(conv.capabilities, conv.network),
        )
    }

    /** [blockOptions] mit dem gespeicherten Stand (für den Computer). */
    suspend fun blockOptions(conv: ConversationEntity): NetBlock.Options = blockOptions(conv, conv.bridgeKey?.let { net.bridge(it) })

    /**
     * Kontakt des Netz-Einzelchats [conv] im Netz blockieren ([block]) bzw. freigeben – mit [reportSpam] beim Blockieren auch
     * melden (nur wo das Netz es annimmt, NetBlock.Options.spam). Liefert erst, wenn die Bridge geantwortet hat (bis 60 s); der
     * Stand laut Antwort steht dann schon in conversations.netBlocked, der NetChat danach bestätigt ihn. Läuft im Hintergrund
     * weiter, wenn der Aufrufer geht; solange steht der Chat in [blockOps]. Erfolg: der neue Stand; Fehler: Text für die
     * Snackbar (Meldung der Bridge bzw. „WhatsApp-Bridge antwortet nicht“).
     */
    suspend fun setNetBlocked(conv: ConversationEntity, block: Boolean, reportSpam: Boolean = false): Result<Boolean> {
        val bridge = conv.bridgeKey
        val chat = conv.remoteChatId
        if (bridge == null || chat == null || !NetBlock.isDm(conv.netKind, conv.peerKey)) return Result.failure(IllegalStateException(errorText(null)))
        var started = false
        _blockOps.update { ops ->
            started = conv.id !in ops
            if (started) ops + conv.id else ops
        }
        if (!started) return Result.failure(IllegalStateException(Strings.get(R.string.net_block_busy)))
        return scope.async {
            try {
                val r = command(bridge, NetBlock.CMD, NetBlock.args(chat, block, reportSpam), timeoutMs = BLOCK_TIMEOUT_MS)
                if (r?.ok != true) {
                    Log.w(TAG, "Blockieren ($block) in ${conv.id.take(16)} gescheitert: ${r?.error?.code ?: "keine Antwort"}")
                    return@async Result.failure(IllegalStateException(blockErrorText(r, conv.network)))
                }
                val blocked = NetBlock.resultBlocked(dataOf(r)) ?: block
                net.setChatNetBlocked(conv.id, blocked)
                Result.success(blocked)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Blockieren in ${conv.id.take(16)}", e)
                Result.failure(IllegalStateException(errorText(null)))
            } finally {
                _blockOps.update { it - conv.id }
            }
        }.await()
    }

    /** Grund eines gescheiterten Befehls „block“ (bzw. „Bridge antwortet nicht“, wenn keine Antwort kam). */
    fun blockErrorText(r: Payload.NetResult?, network: String?): String {
        if (r == null) return Strings.get(R.string.net_error_bridge_silent, displayName(network))
        val e = NetBlock.errorText(r.error?.code, r.error?.message) ?: return errorText(r.error)
        return e.bridgeMessage ?: Strings.get(e.res, displayName(network))
    }

    // ---------------------------------------------------------------- Nutzersuche (Bridge-Link 1.21, search.v1)

    /** Findet die Suche der Bridge [b] im Netz [network] mehr als die Kontaktliste ([NetSearch.available])? */
    fun searchable(b: BridgeEntity?, network: String?): Boolean = b != null && network != null && NetSearch.available(featuresOf(b), networkCaps(b, network))

    /**
     * Nutzer im Netz [network] der Bridge [bridgeKey] suchen (NetCommand „search_users“, bis 60 s). Zu kurze Suche
     * ([NetSearch.clean]): leer, ohne zu fragen. Fehlschlag als [CommandFailed] mit dem Text für die Anzeige. Namen, Kennungen
     * und Bilder neuer Treffer landen in ext_contacts (vorhandene bleiben), damit ihre Bilder wie bei der Kontaktliste kommen.
     */
    suspend fun searchUsers(bridgeKey: String, network: String, query: String): Result<List<NetSearch.Hit>> {
        val q = NetSearch.clean(query) ?: return Result.success(emptyList())
        val r = command(bridgeKey, NetSearch.CMD, NetSearch.args(network, q), timeoutMs = SEARCH_TIMEOUT_MS)
        if (r == null) return Result.failure(CommandFailed(null, Strings.get(R.string.net_error_bridge_silent, displayName(network))))
        if (!r.ok) return Result.failure(CommandFailed(r.error?.code, resultError(r)))
        val hits = NetSearch.parse(dataOf(r), network)
        val now = System.currentTimeMillis()
        val ext = hits.map { h ->
            ExtContactEntity(
                searchHitId(bridgeKey, network, h),
                bridgeKey,
                network,
                h.ghostId,
                name = h.name,
                avatar = h.avatar,
                identifiers = json.encodeToString(ListSerializer(String.serializer()), h.identifiers),
                isBot = h.isBot,
                updatedAt = now,
            )
        }
        if (ext.isNotEmpty()) db.withWriteTransaction { net.insertExtContactsIgnore(ext) }
        return Result.success(hits)
    }

    /** App-ID des Kontakts zu einem Treffer der Suche (x:-ID). */
    fun searchHitId(bridgeKey: String, network: String, hit: NetSearch.Hit): String = NetIds.ghost(bridgeKey, network, hit.ghostId)

    /**
     * Chat mit einem Treffer der Suche: der schon bestehende Einzelchat (laut Bridge bzw. hier bekannt), sonst über create_dm
     * mit der Ghost-ID (Bridge-Link 1.2). Liefert die Chat-ID der App.
     */
    suspend fun startChatWithHit(bridgeKey: String, network: String, hit: NetSearch.Hit, timeoutMs: Long = CONTACTS_TIMEOUT_MS): Result<String> {
        hit.chatId?.let { NetIds.chat(bridgeKey, it) }?.takeIf { conversations.get(it) != null }?.let { return Result.success(it) }
        net.chatWith(searchHitId(bridgeKey, network, hit))?.let { return Result.success(it.id) }
        return startChat(bridgeKey, network, hit.ghostId, hit.name, timeoutMs)
    }

    // ---------------------------------------------------------------- Hilfen

    private suspend fun sendNet(bridge: String, chatId: String, txn: String, inner: Payload): Boolean =
        send(bridge, Payload.NetSend(chatId, txn, Codec.encodePayload(inner)))

    /** Payload an die Bridge (Umschlag mit Quittung, Weckruf, Mesh-Node wie an jeden Kontakt). */
    private suspend fun send(bridge: String, p: Payload, ttl: Long = MeshEngine.ENVELOPE_TTL_MS): Boolean {
        val ids = runCatching { outbox.seal(bridge, p, ttlMillis = ttl) }.onFailure { Log.w(TAG, "An Bridge ${bridge.take(8)} nicht versiegelt: ${it.message}") }
            .getOrDefault(emptyList())
        outbox.announce(ids)
        return ids.isNotEmpty()
    }

    /** Ergebnis einer eigenen Bearbeitung, Reaktion bzw. Löschung: bei Ablehnung zurücknehmen und erklären. */
    private suspend fun finishOp(txn: String, ok: Boolean, error: NetError?) {
        val op = pending.remove(txn) ?: return
        if (ok) return
        val reason = errorText(error)
        val m = messages.get(op.messageId)
        when (op.kind) {
            OP_EDIT -> if (m != null && op.previous != null) repo.applyEdit(m, op.previous, m.editedAt + 1, Mentions.decode(op.previousMentions), op.previousEmojis)
            OP_REACT -> if (op.previous.isNullOrEmpty()) {
                db.reactions().delete(op.messageId, myKey)
            } else {
                db.reactions().upsert(ReactionEntity(op.messageId, myKey, op.previous, System.currentTimeMillis(), knownReactionImage(op.messageId, op.previous)))
            }
        }
        val text = when (op.kind) {
            OP_EDIT -> Strings.get(R.string.net_edit_failed, reason)
            OP_DELETE -> Strings.get(R.string.net_delete_failed, reason)
            OP_VOTE -> Strings.get(R.string.net_vote_failed, reason)
            else -> Strings.get(R.string.net_react_failed, reason)
        }
        repo.addSystemMessage(op.conversationId, text)
        _problems.tryEmit(Problem(op.conversationId, text))
    }

    /** Fehler der Bridge als Text (docs/bridge-link.md §7). */
    fun errorText(e: NetError?): String = when (e?.code) {
        null -> Strings.get(R.string.net_error_unknown)
        "too_old" -> Strings.get(R.string.net_error_too_old)
        "unsupported" -> Strings.get(R.string.net_error_unsupported)
        "not_logged_in" -> Strings.get(R.string.net_error_not_logged_in)
        "network_error", "timeout" -> Strings.get(R.string.net_error_network)
        "rate_limited" -> Strings.get(R.string.net_error_rate_limited)
        "not_allowed", "not_admin" -> Strings.get(R.string.net_error_not_allowed)
        "no_such_chat", "no_such_event" -> Strings.get(R.string.net_error_gone)
        "client_outdated" -> Strings.get(R.string.net_error_outdated)
        "passkey_required" -> Strings.get(R.string.net_error_passkey)
        "login_failed" -> e.message?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.net_error_login_failed)
        else -> e.message?.takeIf { it.isNotBlank() } ?: e.code
    }

    /** Netze einer Bridge aus ihrem NetHello. */
    fun networksOf(b: BridgeEntity): List<eu.threedns.meshup.mesh.protocol.NetNetwork> =
        runCatching { json.decodeFromString(ListSerializer(eu.threedns.meshup.mesh.protocol.NetNetwork.serializer()), b.networks) }.getOrDefault(emptyList())

    /** Netzbibliotheken einer Bridge (Modul → Version). */
    fun upstreamOf(b: BridgeEntity): Map<String, String> =
        runCatching { json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), b.upstream) }.getOrDefault(emptyMap())

    /** Kennungen eines Kontakts im Netz („tel:+49…“). */
    fun identifiersOf(c: ExtContactEntity): List<String> =
        runCatching { json.decodeFromString(ListSerializer(String.serializer()), c.identifiers) }.getOrDefault(emptyList())

    /**
     * Neuer Chat per Telefonnummer im Netz [network] der Bridge [b]? Die Bridge sagt es (NetNetwork.caps „lookupPhone“);
     * ältere sagen nichts – dann ja, wenn das Netz eine Anmeldung per Telefonnummer kennt oder seine Kontakte Nummern
     * haben ([contacts], etwa WhatsApp), sonst nicht (etwa Snapchat: Benutzernamen).
     */
    fun phoneLookup(b: BridgeEntity, network: String, contacts: List<ExtContactEntity>): Boolean =
        NetCaps.lookupPhone(networkCaps(b, network)) ?: phoneNetwork(
            networksOf(b).firstOrNull { it.id == network }?.loginFlows?.map { it.id }.orEmpty(),
            contacts.filter { it.network == network }.map(::identifiersOf),
        )

    /** Neuer Chat per Kennung im Netz [network] der Bridge [b] (etwa Matrix-ID)? Nur wenn die Bridge es sagt („lookupId“). */
    fun idLookup(b: BridgeEntity, network: String): Boolean = NetCaps.lookupId(networkCaps(b, network))

    /** Hat das Netz [network] der Bridge [b] eine Kontaktliste („contacts“, ohne Angabe ja)? */
    fun contactList(b: BridgeEntity, network: String): Boolean = NetCaps.contacts(networkCaps(b, network))

    /**
     * Lässt sich im Netz [network] der Bridge [b] ein neuer Chat beginnen – über die Kontaktliste, per Telefonnummer, per
     * Kennung oder über die Suche im Netz (Bridge-Link 1.21, [searchable])? Discord und LinkedIn können ohne Suche nichts davon;
     * „Neuer Chat“ zeigt sie dann nicht.
     */
    fun newChatPossible(b: BridgeEntity, network: String): Boolean =
        contactList(b, network) || idLookup(b, network) || phoneLookup(b, network, emptyList()) || searchable(b, network)

    /** Beispiel für diese Kennung („idHint“ der Bridge), null = keins. */
    fun idHint(b: BridgeEntity, network: String): String? = NetCaps.idHint(networkCaps(b, network))

    companion object {
        private const val TAG = "Networks"
        const val PAIR_ID = "net-pair"

        /** Längster Name einer Bridge (wie im Kopplungslink, BridgePairing). */
        private const val MAX_BRIDGE_NAME = 64

        /** Schätzung für [phoneLookup] ohne Angabe der Bridge: Anmeldung per Nummer bzw. Kontakte mit „tel:“-Kennung. */
        fun phoneNetwork(loginFlows: List<String>, identifiers: List<List<String>>): Boolean =
            loginFlows.any { it.contains("phone", ignoreCase = true) } || identifiers.any { ids -> ids.any { it.startsWith("tel:") } }

        /**
         * Wer im Netz Metadaten sieht (ehrliche Kennzeichnung, Plan §7.5): bei bekannten Netzen der Betreiber („WhatsApp/Meta“,
         * „Snapchat/Snap Inc.“); null = das Netz selbst unter seinem Namen.
         */
        fun operatorRes(network: String?): Int? = when (network) {
            "whatsapp" -> R.string.net_operator_whatsapp
            "snapchat" -> R.string.net_operator_snapchat
            // Matrix ist föderiert: Metadaten sehen der eigene Homeserver und die Server der anderen im Raum.
            "matrix" -> R.string.net_operator_matrix
            "signal" -> R.string.net_operator_signal
            "telegram" -> R.string.net_operator_telegram
            "discord" -> R.string.net_operator_discord
            "linkedin" -> R.string.net_operator_linkedin
            "steam" -> R.string.net_operator_steam
            else -> null
        }

        /** Netze ohne Ende-zu-Ende-Verschlüsselung der Chats: Der Betreiber sieht auch Inhalte (ehrliche Kennzeichnung). */
        private val PLAIN_NETWORKS = setOf("telegram", "discord", "linkedin", "steam")

        /** Hinweis zur Verschlüsselung eines Netz-Chats (Parameter: Netz, Betreiber). */
        fun securityTextRes(network: String?): Int =
            if (network in PLAIN_NETWORKS) R.string.net_security_text_plain else R.string.net_security_text
        const val LOGIN_START_ID = "net-login-start"
        const val LOGIN_SUBMIT_ID = "net-login-submit"
        const val LOGOUT_ID = "net-logout"
        const val KIND_DM = "dm"

        /** Arten, die keine Chats in der Liste sind: Status-Sammelchat (seine Status stehen im Status-Tab) und Communities. */
        val HIDDEN_KINDS = setOf("status", "space")
        private val FINAL_STEPS = LoginSteps.FINAL
        private const val PAIR_TTL_MS = 15 * 60_000L
        private const val LOGIN_TTL_MS = 10 * 60_000L
        private const val MAX_BACKFILL = 2000

        /** Ereignisse des Verlaufs je Transaktion (siehe NetBackfill in [onPayload]). */
        private const val BACKFILL_CHUNK = 100
        private const val MAX_MEMBERS = 1024
        private const val MAX_IDS = 100
        private const val MAX_TIMER_MS = 90L * 24 * 3600_000L
        private const val TYPING_MS = 6_000L
        private const val MAX_TYPING_MS = 30_000L
        private const val NETWORK_FALLBACK = "net"
        private const val OP_EDIT = 1
        private const val OP_REACT = 2
        private const val OP_DELETE = 3
        private const val OP_VOTE = 4

        /** Feature des Bridge-Links für Standort-Details, Kontakte, Termine und Umfragen (1.2). */
        const val RICH = "rich.v1"

        /** So viele Ungelesene vergleicht „anderswo gelesen“ für die Benachrichtigung (markIncomingRead). */
        private const val READ_SYNC_SCAN = 100

        /** Fehlercode der Bridge: Das Netz kann das nicht. */
        const val UNSUPPORTED = "unsupported"

        /** Merkmal des Gateways: „gelesen“ nur an die eigenen Geräte spiegeln (NetRead.mirrorOnly). */
        const val READ_MIRROR = "readmirror.v1"

        /** Feature des Bridge-Links für den Online-Status (1.4): NET_WATCH und NET_PRESENCE. */
        const val PRESENCE = "presence.v1"

        /** Feature des Bridge-Links (1.31): Das Gateway stellt vergessene Medien-Angebote wieder her (NetCommand „media_restore“). */
        const val MEDIA_LOCATE = "medialocate.v1"

        /** Feature des Bridge-Links für „abgespielt“ bei Sprachnachrichten (1.20): NetReceipt.played, NetRead.played. */
        const val PLAYED = "played.v1"

        /** Feature des Bridge-Links für Umfrageergebnisse über die Bridge (1.21): NetCommand „poll_results“ (NetPollResults). */
        const val POLL_RESULTS = "pollresults.v1"

        /** Feature des Bridge-Links für die Einmal-Ansicht auch bei Signal und Telegram (1.21): NetRead.opened, NetReceipt.opened. */
        const val VIEW_ONCE = "viewonce.v1"

        /** So lange wartet die App auf ein Umfrageergebnis (die Bridge darf es bis zu 60 s verzögert schicken). */
        private const val POLL_RESULTS_TIMEOUT_MS = 60_000L

        /** Anrufe über die Bridge (Bridge-Link 1.15, Stufe 3): Die Bridge ist die Gegenstelle im Anruf (CallSignal.net). */
        const val CALL_MEDIA = "call.v2"

        /** Feature des Bridge-Links für die Favoriten des Netzes (1.6): NetUserLocal.favorite, NetCommand „favorite“. */
        const val FAVORITES = "favorites.v1"

        /** Feature des Bridge-Links für Linkvorschauen in beide Richtungen (1.7): Payload.Message.link ⇄ NetContent.preview. */
        const val PREVIEW = "preview.v1"

        /**
         * Feature des Bridge-Links für Linkvorschauen an Text-Status in beide Richtungen (1.10): Payload.Story.link ⇄
         * NetContent.preview im Status-Chat (dieselben Felder wie an Nachrichten).
         */
        const val STATUS_PREVIEW = "statuspreview.v1"

        /** So lange wartet eine Textnachricht ohne fertige Vorschau höchstens auf sie, bevor sie ins Netz geht. */
        private const val NET_PREVIEW_WAIT_MS = 10_000L

        /** Grenzen empfangener Linkvorschauen (wie in MeshUp-Chats). */
        private const val MAX_LINK_URL = 2048
        private const val MAX_LINK_IMAGE = 64 * 1024

        /** „Schaut hin“ so oft wiederholen (das Gateway lässt es nach 75 s ohne Wiederholung fallen). */
        private const val WATCH_REPEAT_MS = 30_000L

        /** So lange wartet [watch] nach dem Wegschauen, ob gleich eine andere Ansicht desselben Chats übernimmt. */
        private const val WATCH_SETTLE_MS = 1500L

        /**
         * [MessageEntity.liveUntil] eines Live-Standorts, den nur das Netz weiterführt (Startposition aus WhatsApp): nie
         * „live“ (alles prüft liveUntil > jetzt), die Blase sagt aber „Live-Standort (in …)“.
         */
        const val LIVE_IN_NETWORK = -1L
        /** NetResult-ID für Probleme mit einem Medium: „file:<Datei-ID>“ (Gateway). */
        const val FILE_RESULT = "file:"
        private const val COMMAND_TTL_MS = 10 * 60_000L
        private const val COMMAND_TIMEOUT_MS = 30_000L

        /** Beitreten per Einladung (join_invite): Die Bridge wartet bis 50 s auf WhatsApp, das Gateway 60 s. */
        private const val JOIN_INVITE_TIMEOUT_MS = 70_000L

        /** NetNotice.kind einer Einmal-Ansicht, die nur am Handy aufgeht (Bridge-Link 1.28, viewonceunavailable.v1). */
        const val NOTICE_VIEW_ONCE_ELSEWHERE = "view_once_unavailable"

        /** So lange wartet [memberAction] nach der Antwort der Bridge höchstens auf den neuen Stand (NetChat). */
        const val MEMBER_SETTLE_MS = 15_000L

        /** So lange wartet [memberAction] auf die Antwort (die Bridge bis 25 s, das Gateway bis 30 s, dazu der Weg). */
        const val MEMBER_TIMEOUT_MS = 45_000L

        /** Blockieren bzw. Nutzersuche (Bridge-Link 1.21): Die Bridge hat bis 60 s, das Gateway wartet so lange – die App etwas länger. */
        const val BLOCK_TIMEOUT_MS = 70_000L
        const val SEARCH_TIMEOUT_MS = 70_000L
        private const val CONTACTS_TIMEOUT_MS = 45_000L

        /**
         * create_dm aus einer Auswahl heraus (Teilen, Weiterleiten, auch am Computer): Der Senden-Knopf dreht so lange –
         * danach „WhatsApp-Bridge antwortet nicht“, die übrigen Ziele bekommen es trotzdem. „Neuer Chat“ und
         * Status-Antworten warten weiter [CONTACTS_TIMEOUT_MS].
         */
        const val PICKER_START_TIMEOUT_MS = 15_000L
        private const val MEDIA_REQUEST_TIMEOUT_MS = 90_000L

        /** Medium wiederherstellen ([mediaQueried]): so lange nach der Frage ohne Block bzw. Hinweis, je Datei höchstens so oft. */
        private const val MEDIA_RESTORE_WAIT_MS = 6_000L
        private const val MEDIA_RESTORE_EVERY_MS = 10 * 60_000L
        private const val MEDIA_RESTORE_TIMEOUT_MS = 30_000L
        private const val MAX_RESTORE_CHECKED = 2_000
        private const val BACKFILL_LOADING_MS = 60_000L
        private const val BACKFILL_DONE_MS = 3600_000L
        private const val GHOST_INFO_EVERY_MS = 3 * 3600_000L
        private const val GHOST_REFRESH_EVERY_MS = 5 * 60_000L
        private const val MAX_ABOUT = 700
        private const val MAX_THUMBNAIL = 200 * 1024
        private const val WAVEFORM_MAX = 128
        private const val PREVIEW_SIDE = 1280
        /** Kleiner ist nur das Vorschaubild des Netzes – nach dem Laden ersetzt es die Vorschau aus der Datei (onFileComplete). */
        private const val SMALL_PREVIEW = 480

        /** Album aus dem Netz (Bridge-Link 1.8): Form der ID und höchste Zahl der Teile wie in MeshUp-Chats. */
        private val ALBUM_ID = Regex("^[A-Za-z0-9-]{1,64}$")
        private const val MAX_ALBUM = 100

        /**
         * Zeit eines Albumteils: Teile, die später kommen (WhatsApp lädt jedes Medium einzeln, oft in anderer Reihenfolge),
         * reihen sich an ihrer Position neben den schon empfangenen ein – [member] ist ein solcher (oder null = der erste),
         * so bleibt das Raster beisammen. Wie IncomingHandler in MeshUp-Chats.
         */
        internal fun albumTimestamp(member: MessageEntity?, index: Int, own: Long): Long =
            member?.let { it.timestamp - it.albumIndex + index } ?: own

        /** Taugt die Album-Angabe einer Netz-Nachricht (Foto bzw. Video mit gültiger ID und Position)? */
        internal fun albumOk(album: eu.threedns.meshup.mesh.protocol.AlbumInfo?): Boolean =
            album != null && ALBUM_ID.matches(album.id) && album.index in 0 until MAX_ALBUM

        /**
         * Echo der Bridge zu einer eigenen Sendung: [mine] = die Nachricht mit der Kennung des Ereignisses (net.byTxn). Sie
         * bekommt die Ereignis-ID (rekey), statt dass eine zweite entsteht – so bleibt auch eine eigene Einmal-Ansicht
         * (viewoncesend.v1) die eine gesendete, die man selbst nicht öffnen kann, gleich ob das Echo das Medium trägt. null =
         * kein Echo hiervon (fremde Nachricht bzw. eigene von einem anderen Gerät oder vom Handy im Netz – die kommt neu dazu).
         */
        internal fun ownEcho(ev: Payload.NetEvent, mine: MessageEntity?): MessageEntity? =
            mine?.takeIf { ev.fromMe && ev.txn != null && it.netTxn == ev.txn && it.outgoing }
    }
}
