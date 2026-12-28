package eu.threedns.meshup.desktop

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.text.util.LocalePreferences
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.audio.AudioTagReader
import eu.threedns.meshup.audio.VoiceAnalyzer
import eu.threedns.meshup.audio.VoiceWaveform
import eu.threedns.meshup.cards.CardFiles
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.Broadcasts
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.CustomEmojis
import eu.threedns.meshup.data.ContactRequests
import eu.threedns.meshup.data.SharedStories
import eu.threedns.meshup.data.away
import eu.threedns.meshup.data.Stickers
import eu.threedns.meshup.data.FileDetails
import eu.threedns.meshup.data.FilePreview
import eu.threedns.meshup.data.ImageEdit
import eu.threedns.meshup.data.LocationRequests
import eu.threedns.meshup.data.MentionPeople
import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.data.Pins
import eu.threedns.meshup.data.Polls
import eu.threedns.meshup.data.Tallies
import eu.threedns.meshup.data.ScheduledFiles
import eu.threedns.meshup.data.ScheduledMedia
import eu.threedns.meshup.data.Scheduling
import eu.threedns.meshup.data.Timeline
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.ViewOnce
import eu.threedns.meshup.data.StoryRepository
import eu.threedns.meshup.data.choiceSet
import eu.threedns.meshup.networks.NetPollResults
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.CallRow
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.PollEntity
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.optionList
import eu.threedns.meshup.data.shortIdOf
import eu.threedns.meshup.delivery.DeliveryPath
import eu.threedns.meshup.delivery.DeliveryRoute
import eu.threedns.meshup.delivery.DeliveryTexts
import eu.threedns.meshup.delivery.PendingDeliveries
import eu.threedns.meshup.delivery.PendingInfo
import eu.threedns.meshup.delivery.PendingReason
import eu.threedns.meshup.delivery.RouteTexts
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.PreparationJobs
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.MediaSniffer
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.files.PreparationProgress
import eu.threedns.meshup.files.Soundtrack
import eu.threedns.meshup.files.VideoTrim
import eu.threedns.meshup.files.withWhiteBackground
import eu.threedns.meshup.integrations.Assistant
import eu.threedns.meshup.integrations.AssistantPrefs
import eu.threedns.meshup.integrations.AssistantRules
import eu.threedns.meshup.integrations.IntegrationSettings
import eu.threedns.meshup.integrations.LlmServer
import eu.threedns.meshup.integrations.MusicPrefs
import eu.threedns.meshup.integrations.MusicServer
import eu.threedns.meshup.integrations.MusicTrack
import eu.threedns.meshup.integrations.ServerException
import eu.threedns.meshup.integrations.ServerFailure
import eu.threedns.meshup.integrations.SoundType
import eu.threedns.meshup.integrations.Speaker
import eu.threedns.meshup.integrations.SpeechText
import eu.threedns.meshup.integrations.Transcripts
import eu.threedns.meshup.integrations.WeatherPlace
import eu.threedns.meshup.integrations.WeatherPlaces
import eu.threedns.meshup.integrations.WeatherPrefs
import eu.threedns.meshup.integrations.WeatherServer
import eu.threedns.meshup.location.LocationProvider
import eu.threedns.meshup.location.StaticMap
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.ui.components.PresenceText
import eu.threedns.meshup.networks.NetAvatars
import eu.threedns.meshup.networks.NetContactBook
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.networks.NetReceipts
import eu.threedns.meshup.share.ChatTarget
import eu.threedns.meshup.share.ChatTargets
import eu.threedns.meshup.share.NetPicks
import eu.threedns.meshup.share.PickerSources
import eu.threedns.meshup.share.TargetGroup
import eu.threedns.meshup.ui.chat.netHintText
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.settings.serverProblem
import eu.threedns.meshup.ui.stories.StoryLists
import eu.threedns.meshup.ui.stories.StoryQuoteTarget
import eu.threedns.meshup.ui.stories.StoryQuotes
import eu.threedns.meshup.ui.stories.weatherProblem
import eu.threedns.meshup.util.Mentions
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Was der Computer am Handy tun kann. Jede Anfrage `{t, …}` wird hier beantwortet – über dieselben
 * Wege wie in der App (ChatRepository, FileTransfers, StoryRepository); der Computer hat keine eigene
 * Identität. Dateien kommen in Stücken (`upload`) und gehen in Stücken (`fileChunk`), damit auch
 * große Videos durch die Verbindung passen (höchstens 16 MiB je Nachricht).
 */
internal class DesktopApi(
    private val context: Context,
    /** Das Konto als Hex – so kennt der Computer „mich“ (auf einem Zweitgerät nicht dessen Geräteschlüssel). */
    private val accountKey: String,
    private val myShortId: String,
    private val settings: SettingsRepository,
    private val repo: ChatRepository,
    private val db: AppDatabase,
    private val engine: MeshEngine,
    private val transfers: FileTransfers,
    private val stories: StoryRepository,
    callManager: eu.threedns.meshup.call.CallManager,
    /** Geplante Nachrichten – der Computer plant, gesendet wird vom Handy. */
    private val scheduler: eu.threedns.meshup.data.ScheduledMessages,
    /** Empfangene Notrufe: Der Computer zeigt sie an und antwortet darüber. */
    private val sos: eu.threedns.meshup.sos.SosManager,
    /** Läuft weiter, auch wenn der Computer die Verbindung verliert (z. B. Video umkodieren und senden). */
    private val scope: CoroutineScope,
    /** Am Computer gelesen: Benachrichtigung des Chats auf dem Handy weg. */
    private val notifier: eu.threedns.meshup.notifications.Notifier,
    /** Warum eigene Nachrichten noch unterwegs sind (Nachrichteninfo). */
    private val delivery: PendingDeliveries,
    /** Kontaktliste des Netzes für „forwardTargets“ (Stufe 15) – dieselbe wie in der App. */
    private val netBook: eu.threedns.meshup.networks.NetContactBook?,
    /** Sticker-Sammlung des Handys (Stufe 35, [DesktopStickers]); null = keine (Tests). */
    private val stickers: eu.threedns.meshup.data.StickerStore? = null,
    /** Eigene Listen der Chatliste (Stufe 45, [DesktopChatLists]); null = keine (Tests). */
    private val chatLists: eu.threedns.meshup.data.ChatLists? = null,
    /** Feed (Stufe 62, [DesktopFeeds]); null = keiner (Tests). */
    private val feeds: eu.threedns.meshup.data.FeedRepository? = null,
    /** Wetter und 3DNS Music im Status-Editor (Stufe 68, [DesktopStoryTools]); null = beides aus (Tests). */
    private val integrations: IntegrationSettings? = null,
    /** Sprachnachrichten als Text (Stufe 69, [DesktopAssistant]); null = gibt es nicht (Tests). */
    private val transcripts: Transcripts? = null,
    /** KI-Assistent (Stufe 69); null = keiner (Tests). */
    private val assistant: Assistant? = null,
    /** Hauptgerät? Nur dort antwortet der Assistent. */
    private val primary: Boolean = true,
    /** Ereignis an alle verbundenen Computer. */
    private val broadcast: suspend (JsonObject) -> Unit,
) {
    /** Was eine Verbindung den Anfragen bereitstellt. */
    interface Session {
        /** Name des Computers (aus dem Handshake), etwa für „Anruf läuft auf …“. */
        val deviceName: String

        /** Kennung für ein Bild (Profil, Gruppe), das der Computer per „avatar“ abholen darf. */
        fun register(path: String): String
        fun pathOf(id: String?): String?
        suspend fun send(message: JsonObject)

        /** Beobachtung des geöffneten Chats – eine je Verbindung. */
        var openJob: Job?

        /** Reihenfolge von „open“ und „close“ dieser Verbindung, wie sie ankamen ([DesktopWatchOrder]). */
        val watchOrder: DesktopWatchOrder

        /** Funktionsstufe des Computers (aus seiner Info im Handshake); null = ältere ohne Angabe. */
        val remoteApiLevel: Int? get() = null
    }

    private val uploadDir = File(context.cacheDir, "desktop-uploads")

    /** Länge von Videos vom Computer – für den Zuschnitt (Stufe 19, [DesktopVideoTrim]). */
    private val compressor by lazy { MediaCompressor(context) }
    private val calls = DesktopCalls(context, callManager, repo, scope)

    /** Stufe 42: Suchen im Netz (laufende und gemerkte Suchen, startbare Treffer – [DesktopNetSearch]). */
    private val netSearches = DesktopNetSearch(scope)
    private val ongoingGroupCalls = callManager.ongoingGroupCalls
    private val staticMap by lazy { StaticMap(context) }
    private val videoAudio = VideoAudio(transfers, scope)

    /** Titel, Interpret, Dauer und Cover von Tondateien (`file.music`) – auf dem Handy gelesen, nur im Speicher. */
    private val musicTags = AudioTagReader(transfers)

    /** Für die Zeile von Datei-Nachrichten in Chatliste und Zitat („🎵 Titel – Interpret“, „👤 Name“ aus einer .vcf). */
    private val fileDetails = FileDetails(musicTags) { transfers }
    private val lastProgress = ConcurrentHashMap<String, Long>()

    /** Reste abgebrochener Übertragungen aufräumen. */
    fun cleanUploads() {
        uploadDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    /**
     * Eine Anfrage des Computers. Gesperrte Chats gibt es dort nicht ([DesktopChatLocks]): Was einen davon nennt, scheitert mit
     * CHAT_NOT_FOUND; eine Antwort, die auf einen führen würde, mit PHONE_ONLY.
     */
    suspend fun handle(session: Session, scope: CoroutineScope, request: JsonObject, ticket: Long? = null): JsonObject {
        val locked = db.conversations().lockedIds().toHashSet()
        if (DesktopChatLocks.touches(request, locked) { repo.getMessage(it)?.conversationId }) fail(R.string.desktop_error_chat_not_found)
        // Auch eine geplante Nachricht in einem (inzwischen) gesperrten Chat: nicht ändern, löschen oder senden.
        if (locked.isNotEmpty() && request.str("scheduled")?.let { scheduler.conversationOf(it) } in locked) fail(R.string.desktop_error_chat_not_found)
        val response = dispatch(session, scope, request, ticket)
        if (locked.isEmpty()) return response
        return DesktopChatLocks.response(request.str("t"), response, locked) ?: fail(R.string.desktop_error_phone_only)
    }

    private suspend fun dispatch(session: Session, scope: CoroutineScope, request: JsonObject, ticket: Long?): JsonObject = when (request.str("t")) {
        "profile" -> profileJson(session)
        "chats" -> chatsJson(session).let { (chats, hint) -> DesktopChatLocks.withHint(obj("chats" to chats), hint) }
        "avatar" -> media(session.pathOf(request.str("avatarId")), "image/jpeg")
        // read: false (ohne neue Stufe) – der Computer öffnet den Chat, ohne dass jemand hinsieht (neu verbunden, Fenster nicht
        // vorn): nicht als gelesen markieren; das meldet er mit „read“, sobald sein Fenster vorn ist. Ältere Computer: gelesen.
        // Der Reihe nach je Verbindung: Zwei schnelle „open“ (bzw. „open“ und „close“) ließen sonst einen Beobachter übrig.
        // Und in der Reihenfolge, in der sie ankamen ([DesktopWatchOrder], ticket): Eine ältere ändert nach einer neueren nichts mehr.
        "open" -> openLock(session).withLock {
            open(session, scope, chatOf(request), request.int("limit") ?: DEFAULT_LIMIT, read = request.bool("read") != false, ticket = ticket)
        }
        "close" -> openLock(session).withLock {
            if (session.watchOrder.take(ticket)) session.openJob?.cancel()
            obj()
        }
        "more" -> more(session, chatOf(request), request.long("before") ?: Long.MAX_VALUE, request.int("limit") ?: DEFAULT_LIMIT)
        "around" -> around(session, chatOf(request), messageOf(request))
        "send" -> {
            val text = request.str("text")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_no_text)
            // Stufe 21: mit Erwähnungen (in Gruppen per „@“ gewählt, DesktopMentions).
            // Stufe 36: im Thread `thread` (Wurzel) – `replyTo` ist dann eine echte Antwort darin (data.Threads).
            val id = repo.sendText(chatOf(request), text, request.str("replyTo"), mentions = DesktopMentions.parse(request), thread = threadOf(request))
            obj("messageId" to (id ?: fail(R.string.desktop_error_send_failed)))
        }
        "react" -> {
            repo.react(messageOf(request), request.str("emoji"))
            obj()
        }
        "star" -> {
            repo.setStarred(request.array("messages").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }, request.bool("starred") == true)
            obj()
        }
        "starred" -> starredJson(request.str("chat"))
        // Stufe 16: „Medien, Links und Doks“ eines Chats, Anrufliste, eigenes Profil bearbeiten.
        DesktopGallery.REQUEST -> gallery(session, request)
        DesktopCallLog.REQUEST -> obj("calls" to callLogJson(session, db.calls().observeAll().first().take(DesktopCallLog.limit(request.int("limit")))))
        // Stufe 37: aus der Anrufliste löschen bzw. sie leeren wie in der App; die Liste kommt danach mit dem Ereignis „calls“.
        DesktopCallLog.DELETE -> {
            val deleted = if (request.bool("all") == true) {
                repo.clearCallLog()
            } else {
                val ids = request.array("ids").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                if (ids.isEmpty()) fail(R.string.desktop_error_bad_request)
                repo.deleteCalls(ids.take(ChatRepository.MAX_CALL_DELETE))
            }
            obj("deleted" to deleted)
        }
        // Stufe 27: in einem Netz anmelden (QR-Code am Computer, DesktopNetLogin).
        DesktopNetLogin.REQUEST -> netLoginsJson()
        DesktopNetLogin.START -> netLoginStart(request)
        DesktopNetLogin.SUBMIT -> {
            val networks = repo.networks ?: fail(R.string.desktop_error_bad_request)
            val bridge = request.str("bridge") ?: fail(R.string.desktop_error_bad_request)
            val process = request.str("process") ?: fail(R.string.desktop_error_bad_request)
            val input = (request["input"] as? JsonObject).orEmpty().mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull.orEmpty() }
            if (networks.logins.value[bridge] == null) fail(R.string.desktop_error_bad_request)
            networks.submitLogin(bridge, process, input)
            obj()
        }
        DesktopNetLogin.CLOSE -> {
            repo.networks?.closeLogin(request.str("bridge") ?: fail(R.string.desktop_error_bad_request))
            obj()
        }
        DesktopProfile.REQUEST -> profileSet(request)
        "pin" -> {
            val ms = request.long("duration") ?: Pins.DEFAULT_DURATION
            if (ms !in Pins.DURATIONS || !repo.setPinned(messageOf(request), ms)) fail(R.string.desktop_error_not_allowed)
            obj()
        }
        "unpin" -> {
            if (!repo.setPinned(messageOf(request), 0)) fail(R.string.desktop_error_not_allowed)
            obj()
        }
        "schedule" -> {
            val text = request.str("text")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_no_text)
            val at = request.long("at") ?: fail(R.string.sched_error_time)
            val id = scheduler.schedule(chatOf(request), text, request.str("replyTo"), at, DesktopMentions.parse(request), threadOf(request)) ?: fail(R.string.sched_error_time)
            obj("scheduled" to id)
        }
        DesktopScheduledMedia.REQUEST -> scheduleMedia(request)
        "scheduledEdit" -> {
            val scheduled = scheduledOf(request)
            val at = request.long("at") ?: fail(R.string.sched_error_time)
            // Geht gerade raus (geplante Medien stehen bis zum Ende in der Datenbank, ScheduledMessages.isSending): nichts mehr zu
            // ändern – nicht „Zeitpunkt ungültig“.
            if (scheduler.isSending(scheduled)) fail(R.string.desktop_error_not_allowed)
            // Geplante Medien (Stufe 30): Bildunterschriften je Teil, auch leer.
            val captions = DesktopScheduledMedia.captions(request)
            val ok = if (captions != null) {
                scheduler.updateMedia(scheduled, captions, at)
            } else {
                val text = request.str("text")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_no_text)
                scheduler.update(scheduled, text, at)
            }
            // Inzwischen doch begonnen (zwischen Prüfung und Ändern): ebenso.
            if (!ok && scheduler.isSending(scheduled)) fail(R.string.desktop_error_not_allowed)
            if (!ok) fail(R.string.sched_error_time)
            obj()
        }
        "scheduledDelete" -> {
            val scheduled = scheduledOf(request)
            // Geht gerade raus: ScheduledMessages.delete täte nichts – der Computer hielte sie sonst für gelöscht, und sie käme doch an.
            if (scheduler.isSending(scheduled)) fail(R.string.desktop_error_not_allowed)
            scheduler.delete(scheduled)
            obj()
        }
        "scheduledSend" -> {
            val scheduled = scheduledOf(request)
            // Geht schon raus (Wecker bzw. ein zweiter Klick): Das ist, was „Jetzt senden“ will – kein Fehler.
            if (!scheduler.sendNow(scheduled) && !scheduler.isSending(scheduled)) fail(R.string.desktop_error_send_failed)
            obj()
        }
        "read" -> {
            // Stufe 36: mit `root` nur diesen Thread, mit `main: true` nur die Haupt-Timeline (Thread-Antworten bleiben ungelesen),
            // sonst (wie bisher) den ganzen Chat samt Threads.
            val root = request.str("root")?.takeIf { it.isNotBlank() }
            markRead(
                chatOf(request),
                when {
                    root != null -> Timeline.Thread(root)
                    request.bool("main") == true -> Timeline.Main
                    else -> Timeline.All
                },
            )
            obj()
        }
        "played" -> {
            // Sprachnachricht am Computer abgespielt: gilt wie in der App als gehört (der Absender erfährt es).
            val m = repo.getMessage(messageOf(request)) ?: fail(R.string.desktop_error_message_not_found)
            if (m.kind == MessageKind.VOICE && !m.outgoing && !ChatRepository.isViewOnce(m)) repo.markPlayed(m.id)
            obj()
        }
        "media" -> messageMedia(request)
        // Stufe 41: Bild eines eigenen Emojis eines Netzes (DesktopCustomEmojis).
        DesktopCustomEmojis.MEDIA -> customEmojiMedia(request)
        "upload" -> upload(request)
        "sendMedia" -> sendMedia(request)
        "sendVoice" -> sendVoice(request)
        "poll" -> {
            val options = request.array("options").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            // Ab Stufe 6 mit Laufzeit: endsAt in der Uhr des Handys (der Computer rechnet mit seiner, beide gehen gleich genug).
            val endsAt = request.long("endsAt")?.takeIf { it > 0 }
            val id = repo.sendPoll(chatOf(request), request.str("question").orEmpty(), options, request.bool("multiple") == true, endsAt, threadOf(request))
            obj("messageId" to (id ?: fail(R.string.desktop_error_poll_invalid)))
        }
        "pollClose" -> {
            // Eigene Umfrage beenden (Stufe 6): Endstand an alle im Chat, wie in der App.
            if (!repo.closePoll(messageOf(request))) fail(R.string.desktop_error_not_allowed)
            obj()
        }
        "vote" -> {
            repo.vote(messageOf(request), request.array("choices").mapNotNull { (it as? JsonPrimitive)?.intOrNull }.toSet())
            obj()
        }
        // Bitte um den Live-Standort (Stufe 7): anfragen, ablehnen, teilen.
        "locationRequest" -> {
            val result = repo.requestLiveLocation(chatOf(request))
            when (result.check) {
                LocationRequests.Check.OK -> obj("messageId" to result.messageId)
                LocationRequests.Check.ALREADY_OPEN -> fail(R.string.desktop_error_locreq_open)
                LocationRequests.Check.ALREADY_SHARING -> fail(R.string.desktop_error_locreq_sharing)
                LocationRequests.Check.NOT_DIRECT -> fail(R.string.desktop_error_locreq_direct)
                LocationRequests.Check.BLOCKED -> fail(R.string.desktop_error_not_allowed)
            }
        }
        "locationDecline" -> {
            if (!repo.declineLocationRequest(messageOf(request))) fail(R.string.desktop_error_locreq_closed)
            obj()
        }
        "locationShare" -> {
            // Den Standort darf das Handy aus dem Hintergrund meist nicht nutzen: nur bei offener App gleich teilen,
            // sonst bestätigt man auf dem Handy (Benachrichtigung „Live-Standort mit … teilen?“).
            val ms = request.long("duration")?.takeIf { LocationRequests.validDuration(it) } ?: LocationRequests.DEFAULT_DURATION
            when (eu.threedns.meshup.location.LocationRequestShare.startForRequest(context, messageOf(request), ms)) {
                eu.threedns.meshup.location.LocationRequestShare.Start.STARTED -> obj("started" to true)
                eu.threedns.meshup.location.LocationRequestShare.Start.CONFIRM_ON_PHONE -> obj("confirmOnPhone" to true)
                eu.threedns.meshup.location.LocationRequestShare.Start.NOT_OPEN -> fail(R.string.desktop_error_locreq_closed)
            }
        }
        "edit" -> {
            if (!repo.editMessage(messageOf(request), request.str("text").orEmpty(), DesktopMentions.parse(request))) fail(R.string.desktop_error_not_allowed)
            obj()
        }
        "delete" -> {
            val ids = request.array("messages").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            if (request.bool("everyone") == true) repo.deleteForEveryone(ids) else repo.deleteForMe(ids)
            obj()
        }
        "forward" -> {
            val messages = request.array("messages").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            // Ab Stufe 15 mit `targets`: auch Kontakte ohne Chat (der Chat entsteht jetzt), sonst wie bisher nur Chats.
            if (request.containsKey("targets")) {
                forwardToTargets(messages, request.array("targets").mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
            } else {
                val result = repo.forward(messages, request.array("chats").mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
                obj("sent" to result.sent, "skipped" to result.skipped, "reason" to result.reason)
            }
        }
        // Stufe 15: Auswahl für „Weiterleiten an …“ wie in der App (Chats, Kontakte ohne Chat, „Über WhatsApp“).
        "forwardTargets" -> {
            // Stufe 23: `for: "storyShare"` – die Ziele für „In Chat teilen“ (keine Netz-Chats, keine Pseudonyme).
            // Stufe 38: `layout: "contacted"` – oben „Zuletzt kontaktiert“, Kontakte ohne Chat nur beim Suchen (wie die App).
            val picker = forwardPicker(
                request.str("query").orEmpty().take(MAX_TARGET_QUERY),
                storyShare = request.str("for") == DesktopStories.SHARE,
                contacted = DesktopProtocol.contactedLayout(request),
            )
            DesktopProtocol.forwardTargets(picker.groups, session::register, picker.loading, picker.searchHint)
        }
        // Stufe 17: „Neuer Chat“ am Computer mit einem Ziel dieser Auswahl – auch Kontakte im Netz ohne Chat.
        DesktopProtocol.START_TARGET -> startTarget(request)
        "retry" -> {
            // Wie in der App: dieselbe ID, nur an die, bei denen sie noch nicht ankam.
            when (repo.retry(messageOf(request))) {
                ChatRepository.Resend.SENT -> obj()
                ChatRepository.Resend.FAILED -> fail(R.string.desktop_error_send_failed)
                ChatRepository.Resend.GONE -> fail(R.string.desktop_error_file_missing)
                // Auf dem Handy abgebrochen: Die Nachricht steht wieder als „nicht gesendet“ da – kein Fehler.
                ChatRepository.Resend.CANCELLED -> obj()
            }
        }
        "info" -> messageInfo(session, messageOf(request))
        "votes" -> pollVoters(session, messageOf(request))
        // Stufe 43: Ergebnis einer Netz-Umfrage bei der Bridge nachfragen (DesktopNetPolls).
        DesktopNetPolls.REQUEST -> netPollResults(messageOf(request), request.bool("force") == true)
        "reactors" -> reactors(messageOf(request))
        "typing" -> typing(chatOf(request), request.bool("typing") == true, request.bool("recording") == true)
        // Stufe 13: Der Computer schaut in einen Netz-Chat (Fenster fokussiert) bzw. nicht mehr – Online-Status im Netz.
        "netWatch" -> {
            repo.networks?.watch(watchSource(session), request.str("chat")?.takeIf { request.bool("watching") == true })
            obj()
        }
        "chatSet" -> chatSet(request)
        // Stufe 45: eigene Listen der Chatliste (DesktopChatLists, data.ChatLists) – wie die Chips über der Chatliste der App.
        DesktopChatLists.REQUEST -> obj("lists" to chatListsJson(), "filters" to chatFiltersJson())
        DesktopChatLists.SET -> chatListSet(request)
        DesktopChatLists.DELETE -> {
            if (!chatListsOrFail().delete(request.str(DesktopChatLists.FIELD) ?: fail(R.string.desktop_error_bad_request))) fail(R.string.desktop_error_list_not_found)
            obj()
        }
        DesktopChatLists.ADD -> chatListAdd(request)
        // Stufe 53: Reihenfolge der Listen („Nach links/rechts“ am Chip).
        DesktopChatLists.ORDER -> {
            chatListsOrFail().reorder(DesktopChatLists.order(request) ?: fail(R.string.desktop_error_bad_request))
            obj()
        }
        // Stufe 54: alle Filter-Chips gemeinsam ordnen, eingebaute aus- bzw. einblenden (devices.ChatFilterOrder); seit Stufe 55
        // auch die Netz-Chips („@net:whatsapp“ – ausgeblendet nur der Chip, die Chats bleiben unter „Alle“).
        DesktopChatLists.FILTER_ORDER -> {
            chatListsOrFail().reorderFilters(DesktopChatLists.filterOrder(request) ?: fail(R.string.desktop_error_bad_request))
            obj()
        }
        DesktopChatLists.FILTER_HIDE -> {
            val (filter, hidden) = DesktopChatLists.filterHide(request) ?: fail(R.string.desktop_error_bad_request)
            chatListsOrFail().setFilterHidden(filter, hidden)
            obj()
        }
        // Stufe 14: Menü zum Chat in der Chatliste (DesktopChatActions).
        DesktopChatActions.UNREAD -> markUnread(request)
        DesktopChatActions.NET_ARCHIVE -> netArchive(request)
        "clearChat" -> {
            repo.clearChat(chatOf(request))
            obj()
        }
        "deleteChat" -> {
            repo.deleteChat(chatOf(request))
            obj()
        }
        "chatInfo" -> chatInfo(session, chatOf(request))
        "contacts" -> contactsJson(session)
        "startChat" -> obj("chat" to repo.startChat(keyOf(request)))
        "block" -> {
            repo.setBlocked(keyOf(request), request.bool("blocked") == true)
            obj()
        }
        "createGroup" -> {
            val name = request.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: fail(R.string.desktop_error_no_text)
            obj("chat" to repo.createGroup(name, request.array("members").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }))
        }
        "group" -> groupAction(request)
        "broadcast" -> broadcastAction(request)
        "fileInfo" -> fileInfo(request)
        "fileChunk" -> fileChunk(request)
        "download" -> {
            val fileId = fileOf(request)
            // Medium aus einem Netz-Chat, das dessen Server nicht mehr hat: gleich beim Handy im Netz nachfordern.
            repo.networks?.wantedByComputer(fileId)
            transfers.startDownload(fileId)
            obj()
        }
        "search" -> search(request)
        "stories" -> storiesJson(session)
        "storyMedia" -> media(storyOf(request).mediaPath, "image/jpeg")
        "storySeen" -> {
            stories.markViewed(storyOf(request).id)
            obj()
        }
        "storyReply" -> {
            val story = storyOf(request)
            val text = request.str("text")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_no_text)
            obj("messageId" to (repo.sendStoryReply(story.authorKey, story.id, text) ?: fail(R.string.desktop_error_send_failed)))
        }
        "storyPost" -> storyPost(request)
        DesktopStoryTools.TOOLS -> DesktopStoryTools.tools(weatherPrefs(), musicPrefs())
        DesktopStoryTools.WEATHER -> storyWeather(request)
        DesktopStoryTools.MUSIC -> storyMusic(request)
        // Stufe 69: KI-Assistent, Sprachnachrichten als Text, Vorlesen und die eigene Abwesenheit (DesktopAssistant).
        DesktopAssistant.STATE -> assistantJson(assistantPrefs())
        DesktopAssistant.SET -> assistantSet(request)
        DesktopAssistant.LISTS -> assistantLists(request)
        DesktopAssistant.MODE -> assistantMode(request)
        DesktopAssistant.TRANSCRIBE -> transcribe(request)
        DesktopAssistant.SPEAK -> speak(request)
        DesktopAssistant.AWAY -> DesktopAssistant.awayJson(settings.settings.value.away.away, System.currentTimeMillis())
        DesktopAssistant.AWAY_SET -> awaySet(request)
        // Stufe 18: „Status-Datenschutz“ wie in der App (DesktopStories).
        DesktopStories.PRIVACY -> settings.settings.value.let { DesktopStories.privacyJson(it.storyPrivacy, it.storyExcept, it.storyOnly, it.storyAllowSave) }
        DesktopStories.PRIVACY_SET -> storyPrivacySet(request)
        "storyDelete" -> {
            val story = storyOf(request)
            val netDeleted = stories.delete(story.id)
            // Im Netz gepostet (status.own) bzw. auch dorthin gegangen: ob die Bitte ans Netz ging (ältere Computer überlesen es).
            if (story.netChatId != null) obj("netDeleted" to netDeleted) else obj()
        }
        "storyViews" -> storyViews(session, storyOf(request).id)
        "storyLike" -> {
            val story = storyOf(request)
            // Eigene nicht; Status aus anderen Netzen kennen keine Likes (P6).
            if (story.authorKey == stories.myKey || story.network != null) fail(R.string.desktop_error_not_allowed)
            stories.setLiked(story.id, request.bool("liked") != false)
            obj()
        }
        "storyMute" -> {
            // Auch Kontakte in anderen Netzen (x:-IDs, P6) – wie in der App rein lokal bzw. mit den eigenen Geräten abgeglichen.
            val key = request.str("key")?.takeIf { KEY.matches(it) || NET_KEY.matches(it) } ?: fail(R.string.desktop_error_contact_missing)
            settings.setStoryMuted(key, request.bool("muted") != false)
            obj()
        }
        // Stufe 20: aus dem Status-Betrachter in den Chat mit dem Verfasser (DesktopStories).
        DesktopStories.CHAT -> storyChat(request)
        // Stufe 23: Status in Chats teilen bzw. als Foto oder Video weiterleiten.
        DesktopStories.SHARE -> storyShare(request)
        DesktopStories.FORWARD -> storyForward(request)
        DesktopMentions.CHAT -> mentionChat(request)
        // Stufe 31: Kontaktanfrage an ein Gruppenmitglied, das kein gespeicherter Kontakt ist (DesktopContactRequest).
        DesktopContactRequest.REQUEST -> contactRequest(request)
        // Stufe 36: Threads (DesktopThreads, data.Threads) – ein offener Thread je Verbindung neben dem offenen Chat.
        // Der Reihe nach je Verbindung wie „open“/„close“: Ein „threadClose“, während „thread“ noch liest (Thread geöffnet und
        // gleich wieder geschlossen), fände sonst nichts zu beenden – der Beobachter bliebe bis zum nächsten Thread übrig.
        DesktopThreads.THREAD -> threadLock(session).withLock { thread(session, scope, request) }
        DesktopThreads.CLOSE -> threadLock(session).withLock {
            threadJobs.remove(session)?.cancel()
            obj()
        }
        DesktopThreads.MORE -> threadMore(session, request)
        DesktopThreads.LIST -> threadsList(session, chatOf(request))
        // Stufe 35: Sticker (DesktopStickers).
        DesktopStickers.LIBRARY -> stickerLibrary()
        DesktopStickers.MEDIA -> stickerMedia(request)
        DesktopStickers.SEND -> stickerSend(request)
        DesktopStickers.FAVORITE -> stickerFavorite(request)
        DesktopStickers.TO_PACK -> stickerToPack(request)
        DesktopStickers.CREATE -> stickerCreate(request)
        // Stufe 39: geteiltes Sticker-Paket hinzufügen.
        DesktopStickers.PACK_ADD -> stickerPackAdd(request)
        // Stufe 26: Info zu einem Gruppenmitglied, ohne einen Chat anzulegen (DesktopMemberInfo).
        DesktopMemberInfo.INFO -> memberInfo(session, request)
        // Stufe 24: Karte am Computer – Kacheln vom Handy, eigenen Live-Standort beenden (DesktopMap).
        DesktopMap.TILE -> mapTile(request)
        DesktopMap.STOP -> liveStop(request)
        DesktopMap.LIVE -> System.currentTimeMillis().let { now -> obj("live" to liveMapJson(session, DesktopMap.running(repo.observeLiveMap(now).first(), now))) }
        // Stufe 22: Mitglieder einer Netz-Gruppe verwalten (DesktopNetMembers).
        DesktopNetMembers.MEMBER -> netMember(request)
        DesktopNetMembers.CANDIDATES -> netMemberCandidates(session, request)
        // Stufe 42: Kontakte im Netz blockieren, Nutzer im Netz suchen (DesktopNetBlock, Bridge-Link 1.21).
        DesktopNetBlock.BLOCK -> netBlock(request)
        // Stufe 52: einer Gruppe per Einladung bzw. Einladungslink beitreten (DesktopNetInvites).
        DesktopNetInvites.JOIN -> joinInvite(request)
        DesktopNetBlock.SEARCH -> netSearch(session, request)
        // Stufe 46: Communitys (DesktopCommunities, community.v1).
        DesktopCommunities.REQUEST -> community(session, request)
        // Stufe 62: Feed (DesktopFeeds) – Beiträge, Kommentare, Reaktionen, Folgen; Bilder dazu per „feedMedia“.
        DesktopFeeds.REQUEST -> feed(session, request)
        DesktopFeeds.MEDIA -> media(session.pathOf(request.str("image")), "image/jpeg")
        "callStart", "callAccept", "callDecline", "callHangUp", "callJoin", "callTake", "callTransfer", "callMute", "callResume", "callCamera", "callSignal",
        "callVideoRequest", "callVideoAnswer" ->
            calls.handle(session, request)
        "sosAlerts" -> obj("alerts" to sosJson(session, sos.incoming().first()))
        "sosRespond" -> {
            val kind = when (request.str("kind")) {
                "seen" -> eu.threedns.meshup.mesh.protocol.Payload.SosReply.SEEN
                "coming" -> eu.threedns.meshup.mesh.protocol.Payload.SosReply.COMING
                else -> fail(R.string.desktop_error_unknown_request)
            }
            sos.respond(request.str("sos") ?: fail(R.string.desktop_error_unknown_request), kind)
            obj()
        }
        else -> fail(R.string.desktop_error_unknown_request)
    }

    /**
     * Auswahl für „Weiterleiten an …“: [groups] gefiltert nach der Suche, [all] ungefiltert, [loading] wie im Protokoll,
     * [searchHint] nur mit „Zuletzt kontaktiert“ (Stufe 38, sonst null – das Feld fehlt dann).
     */
    private class ForwardPicker(val groups: List<TargetGroup>, val all: List<ChatTarget>, val loading: String?, val searchHint: Boolean? = null)

    /**
     * Wie die Auswahl der App vor „Zuletzt kontaktiert“: ChatTargets.forForward mit dem Netz-Teil (Kontaktliste der Bridge,
     * NetContactBook). Mit [contacted] (Stufe 38) wie ForwardScreen heute: oben die Chats, in die man zuletzt selbst
     * geschrieben hat, Kontakte ohne Chat nur beim Suchen – dieselben Ziele, nur anders geordnet. Mit [storyShare] wie
     * StoryShareScreen: ChatTargets.forStoryShare – nur Chats mit dem eigenen Konto, ohne Netz.
     */
    private suspend fun forwardPicker(query: String, storyShare: Boolean = false, contacted: Boolean = false): ForwardPicker {
        val chats = repo.chatList().first()
        val contacts = repo.savedContacts().first()
        val groupLabel = Strings.get(R.string.chat_group)
        val broadcastLabel = Strings.get(R.string.bc_list)
        val titleOf = { row: ChatListRow -> row.title() }
        if (storyShare) {
            val bridges = db.net().observeBridges().first().mapTo(HashSet()) { it.key }
            val all = ChatTargets.forStoryShare(chats, contacts, "", groupLabel, titleOf, broadcastLabel, bridges)
            val groups = if (query.isBlank()) all else ChatTargets.forStoryShare(chats, contacts, query, groupLabel, titleOf, broadcastLabel, bridges)
            return ForwardPicker(groups, all.flatMap { it.targets }, null)
        }
        val (net, loading) = netPicks()
        if (contacted) {
            // Ohne Suche lässt ChatTargets.filter die Abschnitte nur für die Suche weg – der Computer zeigt dafür den Hinweis.
            val all = ChatTargets.forForward(chats, contacts, "", groupLabel, titleOf, broadcastLabel, net, lastOwn = repo.lastOwnPerChat())
            return ForwardPicker(ChatTargets.filter(all, query), all.flatMap { it.targets }, loading, DesktopProtocol.searchHint(all, loading))
        }
        val all = ChatTargets.forForward(chats, contacts, "", groupLabel, titleOf, broadcastLabel, net)
        val groups = if (query.isBlank()) all else ChatTargets.forForward(chats, contacts, query, groupLabel, titleOf, broadcastLabel, net)
        return ForwardPicker(groups, all.flatMap { it.targets }, loading)
    }

    /**
     * Netz-Teil der Auswahl wie rememberNetPicker in der App; die Kontaktliste des Netzes wird bei Bedarf (neu) geholt.
     * Dazu der Name des Netzes, dessen Liste gerade erst kommt (sonst null).
     */
    private suspend fun netPicks(): Pair<NetPicks, String?> {
        val networks = repo.networks ?: return NetPicks.NONE to null
        val paired = db.net().observeBridges().first().filter { it.pairedAt > 0 }.map { it.key }.toSet()
        if (paired.isEmpty()) return NetPicks.NONE to null
        // Wie rememberNetTargets: alle verbundenen Netze gekoppelter Bridges (etwa WhatsApp und Snapchat).
        val logins = db.net().observeLogins().first().filter { it.bridgeKey in paired && it.state == "CONNECTED" }.distinctBy { it.bridgeKey to it.network }
        logins.forEach { netBook?.refresh(it.bridgeKey, it.network) }
        val books = netBook?.books?.value.orEmpty()
        val list = logins.flatMap { books[NetContactBook.key(it.bridgeKey, it.network)]?.contacts.orEmpty() }
        val ext = paired.flatMap { db.net().observeExtContacts(it).first() }
        val picks = PickerSources.netPicks(paired, list, ext, networks::identifiersOf, networks.networkNames.value, Strings.get(R.string.net_generic), PickerSources::readablePhone)
        val loadingKeys = netBook?.loading?.value.orEmpty()
        val loading = logins.firstOrNull { l -> NetContactBook.key(l.bridgeKey, l.network).let { it in loadingKeys && books[it]?.contacts.isNullOrEmpty() } }
            ?.let { networks.displayName(it.network) }
        return picks to loading
    }

    /**
     * „forward“ mit `targets` (Stufe 15): nur Ziele aus der Auswahl; wer noch keinen Chat hat, bekommt ihn wie in der App
     * (MeshUp-Kontakt hier, Kontakt im Netz über die Bridge, höchstens 15 s) – scheitert das, gehen die übrigen trotzdem.
     */
    private suspend fun forwardToTargets(messages: List<String>, requested: List<String>): JsonObject {
        val picker = forwardPicker("")
        val ids = DesktopProtocol.forwardIds(requested, picker.all.map { it.id })
        val resolved = PickerSources.resolve(repo, db, ids, picker.all)
        val result = resolved.conversations.takeIf { it.isNotEmpty() }?.let { repo.forward(messages, it) }
        return DesktopProtocol.forwardResult(result?.sent ?: 0, result?.skipped ?: 0, result?.reason, resolved.conversations.size, resolved.failed)
    }

    /**
     * Stufe 23 ([DesktopStories.SHARE]): Status in Chats teilen wie StoryShareScreen – Ziele aus der Auswahl fürs Teilen,
     * Kontakte ohne Chat bekommen ihn jetzt; in die Chats geht nur die ID des Status (ChatRepository.shareStory).
     */
    private suspend fun storyShare(request: JsonObject): JsonObject {
        val story = storyOf(request)
        if (!eu.threedns.meshup.data.SharedStories.canShare(story)) fail(R.string.desktop_error_not_allowed)
        val picker = forwardPicker("", storyShare = true)
        val resolved = PickerSources.resolve(repo, db, DesktopProtocol.forwardIds(targetsOf(request), picker.all.map { it.id }), picker.all)
        val result = resolved.conversations.takeIf { it.isNotEmpty() }?.let { repo.shareStory(story.id, it) }
        return DesktopProtocol.forwardResult(result?.sent ?: 0, result?.skipped ?: 0, result?.reason, resolved.conversations.size, resolved.failed)
    }

    /**
     * Stufe 23 ([DesktopStories.FORWARD]): Status als Foto bzw. Video weiterleiten wie StoryForwardScreen – fremde nur, wenn
     * der Verfasser es erlaubt. Muss die Datei erst kommen oder dauert es zu lange, geht es im Hintergrund weiter (`pending`).
     */
    private suspend fun storyForward(request: JsonObject): JsonObject {
        val story = storyOf(request)
        if (!eu.threedns.meshup.data.Stories.canCopy(story, stories.myKey)) fail(R.string.desktop_error_not_allowed)
        val picker = forwardPicker("")
        val resolved = PickerSources.resolve(repo, db, DesktopProtocol.forwardIds(targetsOf(request), picker.all.map { it.id }), picker.all)
        val targets = resolved.conversations
        if (targets.isEmpty()) return DesktopProtocol.forwardResult(0, 0, null, 0, resolved.failed)
        val forwarder = eu.threedns.meshup.ui.stories.StoryForwarder(repo, transfers, File(context.cacheDir, "story_forward"))
        val textImage = if (story.kind == eu.threedns.meshup.data.db.StoryKind.TEXT) textStoryImage(story) else null
        val job = scope.async { forwarder.forward(story, textImage, targets) }
        val result = if (forwarder.needsLoading(story)) null else withTimeoutOrNull(DesktopStories.FORWARD_WAIT_MS) { job.await() }
        if (result == null) {
            job.invokeOnCompletion { e -> if (e != null) Log.w(TAG, "Status nicht weitergeleitet", e) }
            return JsonObject(DesktopProtocol.forwardResult(0, 0, null, targets.size, resolved.failed) + ("pending" to JsonPrimitive(true)))
        }
        return DesktopProtocol.forwardResult(result.sent, result.skipped, result.reason, targets.size, resolved.failed)
    }

    /** Textstatus als Bild wie beim Speichern bzw. Weiterleiten in der App – gemessen wie auf diesem Handy. */
    private suspend fun textStoryImage(story: StoryEntity): android.graphics.Bitmap? = withContext(Dispatchers.Main) {
        runCatching {
            val config = context.resources.configuration
            val text = eu.threedns.meshup.ui.chat.formatted(
                story.text.orEmpty(), androidx.compose.ui.graphics.Color.Unspecified, androidx.compose.ui.graphics.Color(0x14000000), links = false, compact = true,
            )
            eu.threedns.meshup.ui.stories.renderTextStory(
                text, story.background, story.font, story.textScale, androidx.compose.ui.text.font.createFontFamilyResolver(context),
                minOf(config.screenWidthDp, config.screenHeightDp).toFloat(), config.fontScale,
            )
        }.onFailure { Log.w(TAG, "Textstatus nicht als Bild", it) }.getOrNull()
    }

    private fun targetsOf(request: JsonObject): List<String> = request.array("targets").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    /**
     * Stufe 17: Chat zu einem Ziel aus „forwardTargets“ wie „Neuer Chat“ in der App – derselbe Weg wie beim Weiterleiten
     * ([PickerSources.resolve]): Ein bestehender Chat bleibt, ein MeshUp-Kontakt bekommt seinen hier, ein Kontakt im Netz
     * über die Bridge. Scheitert das, steht der Grund der Bridge in der Meldung.
     */
    private suspend fun startTarget(request: JsonObject): JsonObject {
        val id = request.str("target")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_bad_request)
        val picker = forwardPicker("")
        val ids = DesktopProtocol.forwardIds(listOf(id), picker.all.map { it.id })
        // Stufe 42: ein Treffer der Suche im Netz, den das Handy genannt hat („netSearch“) – bestehender Chat bzw. create_dm.
        if (ids.isEmpty()) netSearches.offered(id)?.let { return startSearchHit(it) }
        if (ids.isEmpty()) fail(R.string.desktop_error_chat_not_found)
        val resolved = PickerSources.resolve(repo, db, ids, picker.all)
        resolved.conversations.firstOrNull()?.let { return obj("chat" to it) }
        val reason = resolved.failed.firstOrNull()?.reason?.takeIf { it.isNotBlank() }
        throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_start_failed), reason ?: Strings.get(R.string.desktop_error_start_failed))
    }

    /** Stufe 42: Chat mit einem Treffer der Suche im Netz (Networks.startChatWithHit, höchstens 15 s wie beim Weiterleiten). */
    private suspend fun startSearchHit(o: DesktopNetSearch.Offered): JsonObject {
        val networks = repo.networks ?: fail(R.string.desktop_error_start_failed)
        val chat = networks.startChatWithHit(o.bridgeKey, o.network, o.hit, timeoutMs = eu.threedns.meshup.networks.Networks.PICKER_START_TIMEOUT_MS).getOrElse {
            throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_start_failed), it.message?.takeIf { m -> m.isNotBlank() } ?: Strings.get(R.string.desktop_error_start_failed))
        }
        return obj("chat" to chat)
    }

    /**
     * Stufe 52 ([DesktopNetInvites.JOIN]): mit der Einladung der Nachricht `message` bzw. dem Einladungslink `link` im Chat `chat`
     * beitreten – derselbe Weg wie in der App (Networks.joinInvite). Nur, wo die App „Beitreten“ anbietet (NOT_ALLOWED).
     */
    private suspend fun joinInvite(request: JsonObject): JsonObject {
        val networks = repo.networks ?: fail(R.string.desktop_error_not_allowed)
        val link = request.str("link")?.trim()?.takeIf { it.isNotEmpty() }
        val result = if (link == null) {
            val m = repo.getMessage(messageOf(request))?.takeIf { !it.deleted } ?: fail(R.string.desktop_error_message_not_found)
            val invite = eu.threedns.meshup.networks.NetGroupInvites.decode(m.netInvite) ?: fail(R.string.desktop_error_bad_request)
            if (!eu.threedns.meshup.networks.NetGroupInvites.joinable(invite, m.outgoing, System.currentTimeMillis())) fail(R.string.desktop_error_not_allowed)
            val conv = repo.getConversation(m.conversationId)?.takeIf { it.type == ConversationType.NETWORK } ?: fail(R.string.desktop_error_chat_not_found)
            networks.joinInvite(conv, invite)
        } else {
            val conv = repo.getConversation(chatOf(request))?.takeIf { it.type == ConversationType.NETWORK } ?: fail(R.string.desktop_error_chat_not_found)
            if (eu.threedns.meshup.networks.NetGroupInvites.inviteLinkIn(link, networks.inviteLinkPrefixes(conv)) != link) fail(R.string.desktop_error_not_allowed)
            networks.joinInvite(conv, null, link)
        }
        val chat = result.getOrElse {
            throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_net_setting), it.message?.takeIf { m -> m.isNotBlank() } ?: Strings.get(R.string.desktop_error_net_setting))
        }
        return DesktopNetInvites.result(chat)
    }

    /**
     * Stufe 42 ([DesktopNetBlock.BLOCK]): Kontakt eines Netz-Einzelchats im Netz blockieren bzw. freigeben – derselbe Weg wie in
     * der App (Networks.setNetBlocked). Nur, was die App dort auch anbietet (NOT_ALLOWED); dauert es länger als
     * [DesktopNetBlock.WAIT_MS], läuft es weiter und die Antwort sagt `pending`.
     */
    private suspend fun netBlock(request: JsonObject): JsonObject {
        val conv = repo.getConversation(chatOf(request))?.takeIf { it.type == ConversationType.NETWORK } ?: fail(R.string.desktop_error_chat_not_found)
        val networks = repo.networks ?: fail(R.string.desktop_error_chat_not_allowed)
        val wish = DesktopNetBlock.request(request) ?: fail(R.string.desktop_error_bad_request)
        if (!DesktopNetBlock.allowed(networks.blockOptions(conv), wish)) fail(R.string.desktop_error_not_allowed)
        val result = withTimeoutOrNull(DesktopNetBlock.WAIT_MS) { networks.setNetBlocked(conv, wish.block, wish.reportSpam) } ?: return obj("pending" to true)
        val blocked = result.getOrElse {
            throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_net_setting), it.message?.takeIf { m -> m.isNotBlank() } ?: Strings.get(R.string.desktop_error_net_setting))
        }
        return obj("blocked" to blocked)
    }

    /**
     * Stufe 42 ([DesktopNetBlock.SEARCH]): Nutzer im Netz suchen wie in „Neuer Chat“ der App – je Netz mit Suche (verbundener
     * Login einer gekoppelten Bridge mit search.v1, Netz mit caps.search) die Treffer als Ziele wie in „forwardTargets“.
     */
    private suspend fun netSearch(session: Session, request: JsonObject): JsonObject {
        val networks = repo.networks ?: return obj("query" to "", "networks" to JsonArray(emptyList()))
        val query = eu.threedns.meshup.networks.NetSearch.clean(request.str("query"))
        val bridges = db.net().observeBridges().first().filter { it.pairedAt > 0 }.associateBy { it.key }
        val logins = db.net().observeLogins().first().filter { it.bridgeKey in bridges && it.state == "CONNECTED" }.distinctBy { it.bridgeKey to it.network }
        val entries = logins.mapNotNull { l ->
            val bridge = bridges.getValue(l.bridgeKey)
            val label = networks.displayName(l.network)
            if (!networks.searchable(bridge, l.network) || !DesktopNetBlock.wanted(request, l.network, label)) return@mapNotNull null
            if (query == null) return@mapNotNull netSearchEntry(l.network, label, emptyList(), loading = false, error = null)
            val result = netSearches.search(l.bridgeKey, l.network, query, DesktopNetBlock.SEARCH_WAIT_MS) { networks.searchUsers(l.bridgeKey, l.network, query) }
                ?: return@mapNotNull netSearchEntry(l.network, label, emptyList(), loading = true, error = null)
            val hits = result.getOrElse { return@mapNotNull netSearchEntry(l.network, label, emptyList(), loading = false, error = it.message?.takeIf { m -> m.isNotBlank() } ?: Strings.get(R.string.net_error_unknown)) }
            val people = db.net().extContacts(hits.map { networks.searchHitId(l.bridgeKey, l.network, it) }).associateBy { it.id }
            val targets = hits.map { h ->
                val person = networks.searchHitId(l.bridgeKey, l.network, h)
                // Bestehender Einzelchat: dessen ID (wie in „forwardTargets“), sonst der Kontakt – „startTarget“ legt ihn an.
                val chat = h.chatId?.let { eu.threedns.meshup.networks.NetIds.chat(l.bridgeKey, it) }?.takeIf { repo.getConversation(it) != null }
                    ?: db.net().chatWith(person)?.id
                val id = chat ?: person
                netSearches.offer(id, l.bridgeKey, l.network, h)
                people[person]?.let { networks.ensureShownAvatar(it) }
                DesktopNetBlock.target(id, h, label, people[person]?.avatarPath?.let(session::register), hasChat = chat != null)
            }
            netSearchEntry(l.network, label, targets, loading = false, error = null)
        }
        return obj("query" to query.orEmpty(), "networks" to JsonArray(entries))
    }

    /**
     * Am Computer gelesen: wie in der App gelesen markieren, die Benachrichtigung auf dem Handy verschwindet. [timeline]: der ganze
     * Chat, die Haupt-Timeline (offener Chat ab Stufe 36) bzw. ein Thread (data.Threads).
     */
    private suspend fun markRead(chat: String, timeline: Timeline = Timeline.All) {
        repo.markRead(chat, timeline = timeline)
        notifier.cancelConversation(chat)
    }

    /** Wurzel des Threads, in den gesendet wird (Stufe 36); null = Haupt-Timeline. */
    private fun threadOf(request: JsonObject): String? = request.str("thread")?.takeIf { it.isNotBlank() }

    /** Ton- und Videopakete eines Anrufs vom Computer (ohne Antwort). */
    fun callMedia(session: Session, message: JsonObject) = calls.media(session, message)

    /** Anrufzustand an den Computer, bei jeder Änderung. */
    suspend fun pushCall(session: Session) = calls.push(session)

    /** Verbindung weg: Lief ein Anruf dort, geht er auf dem Handy weiter; in Netz-Chats schaut er nicht mehr hin. */
    fun sessionClosed(session: Session) {
        openLocks.remove(session)
        threadLocks.remove(session)
        threadJobs.remove(session)?.cancel()
        calls.sessionClosed(session)
        repo.networks?.watch(watchSource(session), null)
    }

    /** Quelle für Networks.watch – je Verbindung eine. */
    private fun watchSource(session: Session) = "desktop:" + System.identityHashCode(session)

    // ---------------------------------------------------------------- Sticker (Stufe 35)

    /** IDs der Favoriten (für `fav` an Sticker-Nachrichten) – aktuell, solange ein Computer ab Stufe 35 verbunden ist. */
    @Volatile
    private var favoriteStickers: Set<String> = emptySet()

    private fun stickerStore(): eu.threedns.meshup.data.StickerStore = stickers ?: fail(R.string.desktop_error_phone_only)

    /**
     * Sammlung an den Computer (Stufe 35): gleich beim Verbinden die Favoriten merken, bei jeder Änderung das Ereignis „stickers“
     * (der Computer holt sie dann neu) – nur an Computer, die es kennen.
     */
    suspend fun pushStickers(session: Session) {
        val store = stickers ?: return
        var first = true
        store.library.collect { lib ->
            favoriteStickers = lib.favorites.mapTo(HashSet()) { it.id }
            if (!first) session.send(event(DesktopStickers.EVENT))
            first = false
        }
    }

    private suspend fun stickerLibrary(): JsonObject {
        val lib = stickerStore().snapshot()
        favoriteStickers = lib.favorites.mapTo(HashSet()) { it.id }
        return DesktopStickers.libraryJson(lib.recent, lib.favorites, lib.packs.map { it.pack to it.stickers })
    }

    private suspend fun stickerMedia(request: JsonObject): JsonObject {
        val store = stickerStore()
        // „sticker“ statt „id“: „id“ trägt die Nummer der Anfrage.
        val s = request.str("sticker")?.let { store.get(it) } ?: fail(R.string.desktop_error_file_missing)
        val still = request.bool("still") == true
        val file = if (still) store.still(s.id) else store.file(s)
        return media(file.path, if (still) Stickers.MIME_WEBP else s.mime)
    }

    /** Medium eines Stickers im Chat: Foto im Umschlag bzw. die fertige Datei (sonst laden und später neu fragen). */
    private suspend fun messageStickerMedia(m: MessageEntity): JsonObject {
        val info = Stickers.decode(m.sticker) ?: fail(R.string.desktop_error_not_allowed)
        if (m.kind == MessageKind.FILE) {
            val f = m.fileId?.let { db.files().get(it) } ?: fail(R.string.desktop_error_file_missing)
            if (!f.complete && !f.own) {
                transfers.startDownload(f.fileId)
                fail(R.string.desktop_error_file_incomplete)
            }
        }
        val bytes = stickerStore().bytesOf(m) ?: fail(R.string.desktop_error_file_missing)
        if (bytes.size > MAX_MEDIA) fail(R.string.desktop_error_file_too_large)
        val mime = if (info.lottie) Stickers.MIME_LOTTIE else Stickers.imageMime(bytes.copyOf(minOf(bytes.size, 64))) ?: Stickers.MIME_WEBP
        return obj("mime" to mime, "data" to b64(bytes))
    }

    private suspend fun stickerSend(request: JsonObject): JsonObject {
        val chat = chatOf(request)
        val id = request.str("sticker") ?: fail(R.string.desktop_error_file_missing)
        val sent = try {
            stickerStore().send(chat, id, request.str("replyTo"), threadOf(request))
        } catch (e: IllegalStateException) {
            throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_send_failed), e.message ?: Strings.get(R.string.desktop_error_send_failed))
        }
        sent ?: fail(R.string.desktop_error_send_failed)
        return obj()
    }

    private suspend fun stickerFavorite(request: JsonObject): JsonObject {
        val store = stickerStore()
        val fav = request.bool("fav") != false
        val id = request.str("sticker")
        if (id != null) {
            store.get(id) ?: fail(R.string.desktop_error_file_missing)
            store.setFavorite(id, fav)
        } else if (!store.setFavoriteFromMessage(messageOf(request), fav)) {
            fail(R.string.desktop_error_file_missing)
        }
        return obj()
    }

    private suspend fun stickerToPack(request: JsonObject): JsonObject {
        val pack = stickerStore().addMessageToPack(messageOf(request), request.str("pack"), request.str("newPack")?.trim()?.takeIf { it.isNotEmpty() })
            ?: fail(R.string.desktop_error_not_allowed)
        return obj("pack" to pack.id)
    }

    /**
     * Stufe 39: geteiltes Sticker-Paket hinzufügen – wie „Hinzufügen“ an der Karte am Handy (StickerStore.importPack). Ein Paket
     * als Datei muss erst ganz aufs Handy: Das Handy lädt es, bis dahin FILE_INCOMPLETE.
     */
    private suspend fun stickerPackAdd(request: JsonObject): JsonObject {
        val m = repo.getMessage(messageOf(request))?.takeIf { it.kind == MessageKind.STICKER_PACK && !it.deleted } ?: fail(R.string.desktop_error_message_not_found)
        m.fileId?.let { id ->
            val f = db.files().get(id) ?: fail(R.string.desktop_error_file_missing)
            if (!f.complete && !f.own) {
                transfers.startDownload(id)
                fail(R.string.desktop_error_file_incomplete)
            }
        }
        val pack = try {
            stickerStore().importPack(m.id)
        } catch (e: IllegalStateException) {
            throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_not_allowed), e.message ?: Strings.get(R.string.desktop_error_not_allowed))
        }
        return obj("pack" to pack.id, "name" to pack.name)
    }

    /** Stufe 39: [index]-tes Vorschaubild einer Paketkarte (PNG). */
    private suspend fun stickerPackPreview(m: MessageEntity, index: Int): JsonObject {
        if (m.kind != MessageKind.STICKER_PACK || m.deleted) fail(R.string.desktop_error_not_allowed)
        val png = stickerStore().packPreviewPng(m, index) ?: fail(R.string.desktop_error_file_missing)
        return obj("mime" to "image/png", "data" to b64(png))
    }

    /** Am Computer erstellter Sticker (vorher per „upload“): auf WebP 512² umgerechnet, gespeichert, auf Wunsch gesendet. */
    private suspend fun stickerCreate(request: JsonObject): JsonObject {
        val store = stickerStore()
        val upload = uploadIdOf(request)
        val file = uploadedFile(upload, request.long("size"))
        // Größe vor dem Einlesen prüfen: Eine riesige Datei im Speicher beendete sonst die App.
        if (file.length() > MAX_STICKER_SOURCE) fail(R.string.desktop_error_file_too_large)
        val raw = withContext(Dispatchers.IO) { file.readBytes().also { File(uploadDir, upload).deleteRecursively() } }
        val normalized = withContext(Dispatchers.Default) { eu.threedns.meshup.files.StickerImages.normalize(raw) } ?: fail(R.string.desktop_error_image)
        val packId = request.str("pack") ?: request.str("newPack")?.trim()?.takeIf { it.isNotEmpty() }?.let { store.createPack(it).id }
        val s = store.save(normalized.first, request.str("emoji"), packId, favorite = request.bool("fav") == true)
        request.str("send")?.let { chat ->
            store.send(chat, s.id, request.str("replyTo"), threadOf(request)) ?: fail(R.string.desktop_error_send_failed)
        }
        return obj("sticker" to s.id)
    }

    // ---------------------------------------------------------------- Eigene Listen (Stufe 45)

    private fun chatListsOrFail(): eu.threedns.meshup.data.ChatLists = chatLists ?: fail(R.string.desktop_error_unknown_request)

    /** Chats, die der Computer sieht: die Chatliste ohne gesperrte ([DesktopChatLocks]). */
    private suspend fun desktopChatIds(): Set<String> = repo.chatList().first().filter { !it.conversation.locked }.mapTo(HashSet()) { it.conversation.id }

    private suspend fun chatListsJson(): JsonArray {
        val lists = chatListsOrFail()
        return DesktopChatLists.json(lists.all(), db.chatLists().members(), desktopChatIds())
    }

    /** Stufe 54: Reihenfolge aller sortierbaren Filter-Chips und die ausgeblendeten eingebauten (seit Stufe 55 auch die Netze). */
    private suspend fun chatFiltersJson(): JsonObject {
        val lists = chatListsOrFail()
        return DesktopChatLists.filtersJson(lists.filterOrder.first(), lists.hiddenFilters.first())
    }

    /**
     * Stufe 45: Liste anlegen (ohne `list`) bzw. ändern – Name, Emoji, Farbe und auf Wunsch genau diese Chats. Was der Computer
     * nicht sieht (gesperrte Chats, solche, die es hier noch nicht gibt), bleibt in der Liste (devices.ChatListSync.keepHidden).
     */
    private suspend fun chatListSet(request: JsonObject): JsonObject {
        val lists = chatListsOrFail()
        val wish = DesktopChatLists.wish(request) ?: fail(R.string.desktop_error_bad_request)
        if (eu.threedns.meshup.devices.ChatListSync.cleanName(wish.name).isEmpty()) fail(R.string.desktop_error_name_empty)
        val shown = desktopChatIds()
        val chats = wish.chats?.filter { it in shown }
        if (wish.id == null) {
            val id = lists.create(wish.name, wish.emoji, wish.color, chats.orEmpty()) ?: fail(R.string.desktop_error_not_allowed)
            return obj(DesktopChatLists.FIELD to id)
        }
        val current = lists.get(wish.id) ?: fail(R.string.desktop_error_list_not_found)
        val ok = lists.update(wish.id, wish.name, wish.emoji, wish.color ?: current.color, chats ?: lists.chats(wish.id), shown = shown.takeIf { chats != null })
        if (!ok) fail(R.string.desktop_error_list_not_found)
        return obj(DesktopChatLists.FIELD to wish.id)
    }

    /** Stufe 45: „Zu Liste hinzufügen“ im Menü zum Chat – einen Chat aufnehmen bzw. herausnehmen. */
    private suspend fun chatListAdd(request: JsonObject): JsonObject {
        val lists = chatListsOrFail()
        val (id, chat, on) = DesktopChatLists.add(request) ?: fail(R.string.desktop_error_bad_request)
        if (chat !in desktopChatIds()) fail(R.string.desktop_error_chat_not_found)
        if (!lists.setChats(id, listOf(chat), on)) fail(R.string.desktop_error_list_not_found)
        return obj()
    }

    /**
     * Stufe 45: Listen an den Computer – gleich beim Verbinden und bei jeder Änderung (auch wenn ein Chat dazukommt oder geht);
     * seit Stufe 54 mit `filters` (Reihenfolge aller Filter-Chips, ausgeblendete eingebaute; seit Stufe 55 mit den Netz-Chips).
     */
    suspend fun pushChatLists(session: Session) {
        val lists = chatLists ?: return
        val filters = combine(lists.filterOrder, lists.hiddenFilters) { order, hidden -> order to hidden }
        combine(lists.lists, lists.members, repo.sharedChatList, filters) { l, m, rows, f -> Triple(l, m, rows) to f }
            .paced()
            .map { (t, f) ->
                val (l, m, rows) = t
                DesktopChatLists.json(l, m, rows.filter { !it.conversation.locked }.mapTo(HashSet()) { it.conversation.id }) to DesktopChatLists.filtersJson(f.first, f.second)
            }
            .distinctUntilChanged()
            .collect { (l, f) -> session.send(event(DesktopChatLists.EVENT, "lists" to l, "filters" to f)) }
    }

    // ---------------------------------------------------------------- Ereignisse

    suspend fun pushChats(session: Session) {
        // Netz-Chats: Tippen und Online-Status (Stufe 13) kommen von der Bridge.
        // Stufe 25: Bridges mit Anrufen (canCall) – ändern sich mit dem Hello der Bridge.
        val netLive = repo.networks?.let { n -> combine(n.typing, n.presence, n.callBridges) { _, _, _ -> Unit } } ?: flowOf(Unit)
        // Stufe 28 ([DesktopDiff]): nur Geändertes; Unverändertes (etwa ein Online-Wechsel, der keinen Chat betrifft) gar nicht.
        val partial = DesktopDiff.wanted(session.remoteApiLevel)
        var last: Map<String, JsonObject>? = null
        // Gesperrte Chats (Stufe 34, DesktopChatLocks): Ausblenden am Handy ändert nur den Hinweis – auch dann neu schicken.
        var lastHint: Boolean? = null
        val lockPrefs = eu.threedns.meshup.lock.ChatLockPrefs.get(context).state
        // Die geteilte, gedrosselte Chatliste (ChatRepository.sharedChatList) – keine eigene Abfrage je Computer.
        // Stufe 45: Name, Bild und Beschreibung der Communitys (nicht in der Chatliste) – nur für Computer, die sie bekommen.
        val spaces = if (DesktopCommunities.wanted(session.remoteApiLevel)) db.net().observeSpaces() else flowOf(emptyList())
        // Stufe 47: MeshUp-Communitys samt ihren Gruppen und Admins.
        val meshCommunities = repo.communities?.takeIf { DesktopCommunities.wantedMesh(session.remoteApiLevel) }
            ?.let { m -> combine(m.observeCommunities(), m.observeGroups()) { _, _ -> Unit } } ?: flowOf(Unit)
        combine(repo.sharedChatList, engine.presence, engine.typing, settings.settings, ongoingGroupCalls) { _, _, _, _, _ -> Unit }
            .combine(netLive) { _, _ -> Unit }
            .combine(spaces) { _, _ -> Unit }
            .combine(meshCommunities) { _, _ -> Unit }
            .combine(lockPrefs) { _, _ -> Unit }
            // Abwesenheit steht nicht in der Chatliste des Handys – eine neue muss trotzdem gleich hinüber.
            .combine(db.contacts().observeAwayMarks().distinctUntilChanged()) { _, _ -> Unit }
            // Stufe 69: In welchen Chats der KI-Assistent antwortet, steht ebenso nur in den Einstellungen.
            .combine(integrations?.assistant?.map { it.active to it.chats }?.distinctUntilChanged() ?: flowOf(null)) { _, _ -> Unit }
            .paced()
            .collect {
                val (chats, hint) = chatsJson(session)
                val before = last
                last = DesktopDiff.byId(chats)
                val diff = if (partial) DesktopDiff.of(before, chats) else null
                val unchanged = before != null && before == last && before.keys.toList() == last.keys.toList()
                val event = DesktopDiff.chatsEvent(diff, chats, unchanged)
                    ?: if (hint != lastHint) obj("t" to "event", "e" to "chats", "chats" to chats) else null
                lastHint = hint
                event?.let { session.send(DesktopChatLocks.withHint(it, hint)) }
            }
    }

    /** KI-Assistent, „In Text umwandeln“ und „Vorlesen“ (Stufe 69): der Stand beim Verbinden und bei jeder Änderung. */
    suspend fun pushAssistant(session: Session) {
        val store = integrations ?: return
        combine(store.assistant, assistant?.problem ?: flowOf(null)) { prefs, _ -> assistantJson(prefs) }
            .distinctUntilChanged()
            .collect { session.send(event(DesktopAssistant.STATE, *it.entries.map { (k, v) -> k to v }.toTypedArray())) }
    }

    /**
     * Netze, Logins und laufende Anmeldungen an den Computer (Stufe 27, [DesktopNetLogin]) – gleich beim Verbinden und bei jeder
     * Änderung (neuer Schritt, neuer QR-Code, Login verbunden).
     */
    suspend fun pushNetLogins(session: Session) {
        val networks = repo.networks ?: return
        combine(networks.logins, db.net().observeBridges(), db.net().observeLogins(), engine.peers) { _, _, _, _ -> Unit }
            .paced()
            .map { netLoginsJson() }
            .distinctUntilChanged()
            .collect { session.send(event(DesktopNetLogin.EVENT, *it.entries.map { (k, v) -> k to v }.toTypedArray())) }
    }

    /** Stand für [DesktopNetLogin]: Netze der gekoppelten Bridges mit ihren Logins und die laufenden Anmeldungen. */
    private suspend fun netLoginsJson(): JsonObject {
        val networks = repo.networks ?: return DesktopNetLogin.json(emptyList(), emptyMap(), AppTexts, System.currentTimeMillis())
        val peers = engine.peers.value
        val entries = db.net().bridges().filter { it.pairedAt > 0 }.flatMap { b ->
            val logins = db.net().logins(b.key)
            val reachable = peers.any { it.account == b.key }
            networks.networksOf(b).map { n -> DesktopNetLogin.Entry(b, reachable, n, logins.filter { it.network == n.id }) }
        }
        return DesktopNetLogin.json(entries, networks.logins.value, AppTexts, System.currentTimeMillis())
    }

    /** Anmeldung beginnen (Stufe 27): nur an einer gekoppelten Bridge, in einem ihrer Netze, auf einem Weg für den Computer. */
    private suspend fun netLoginStart(request: JsonObject): JsonObject {
        val networks = repo.networks ?: fail(R.string.desktop_error_bad_request)
        val key = request.str("bridge") ?: fail(R.string.desktop_error_bad_request)
        val network = request.str("network") ?: fail(R.string.desktop_error_bad_request)
        val flow = request.str("flow") ?: fail(R.string.desktop_error_bad_request)
        val bridge = db.net().bridge(key)?.takeIf { it.pairedAt > 0 } ?: fail(R.string.desktop_error_bad_request)
        val n = networks.networksOf(bridge).firstOrNull { it.id == network } ?: fail(R.string.desktop_error_bad_request)
        if (n.loginFlows.none { it.id == flow }) fail(R.string.desktop_error_bad_request)
        if (DesktopNetLogin.phoneOnly(network, flow)) fail(R.string.desktop_error_phone_only)
        networks.startLogin(key, network, flow)
        return obj()
    }

    /**
     * Anrufliste an den Computer (Stufe 16, [DesktopCallLog]) – gleich beim Verbinden und bei jeder Änderung. Die Abfrage
     * meldet sich auch bei jeder neuen Nachricht (sie liest die Chats mit); gesendet wird nur, was sich geändert hat.
     */
    suspend fun pushCallLog(session: Session) {
        db.calls().observeAll()
            .paced()
            .map { callLogJson(session, it.take(DesktopCallLog.EVENT_LIMIT)) }
            .distinctUntilChanged()
            .collect { session.send(event(DesktopCallLog.EVENT, "calls" to it)) }
    }

    /**
     * Fortschritt eines eigenen Status beim Vorbereiten (Umwandeln und Verschlüsseln eines Videos) – wie der Ring an
     * „Mein Status“ in der App: `{t: "event", e: "storyUpload", progress}` mit 0…1, `null` = fertig bzw. nichts unterwegs.
     * Ganze Prozent, nur bei Änderungen; auch für Status, die man am Handy postet. Ohne neue Stufe – ältere Computer
     * überlesen das Ereignis.
     */
    suspend fun pushStoryUpload(session: Session) {
        stories.uploading
            .map { p -> p?.let { (it.coerceIn(0f, 1f) * 100).toInt() } }
            .distinctUntilChanged()
            // Beim Verbinden nichts unterwegs: kein Ereignis; läuft gerade eins, gleich sein Stand.
            .dropWhile { it == null }
            .collect { pct -> session.send(event("storyUpload", "progress" to pct?.let { it / 100.0 })) }
    }

    suspend fun pushProfile(session: Session) {
        // Auch die Vorauswahl der Medienqualität (mediaQuality im Profil) – sonst öffnete der Sendedialog am Computer bis
        // zum nächsten Verbinden mit der alten.
        val quality = settings.settings.map { it.mediaQuality }.distinctUntilChanged()
        combine(settings.profile, quality) { p, q -> p to q }.drop(1).distinctUntilChanged().collect {
            session.send(JsonObject(profileJson(session) + event("profile")))
        }
    }

    suspend fun pushStories(session: Session) {
        val muted = settings.settings.map { it.storyMuted }.distinctUntilChanged()
        combine(stories.observeAll(), repo.savedContacts(), stories.observeOwnViews(), stories.observeMyLikes(), muted) { _, _, _, _, _ -> Unit }
            .drop(1)
            .paced()
            .collect { session.send(JsonObject(storiesJson(session) + event("stories"))) }
    }

    /**
     * Laufende Live-Standorte an den Computer (Stufe 24, [DesktopMap]) – gleich beim Verbinden und bei jeder Änderung. Wie
     * die Karte der App: eigene und die, die andere mit mir teilen; abgelaufene rechnet der Computer selbst heraus.
     */
    suspend fun pushLiveMap(session: Session) {
        repo.observeLiveMap(System.currentTimeMillis())
            .paced()
            .map { rows -> liveMapJson(session, DesktopMap.running(rows, System.currentTimeMillis())) }
            .distinctUntilChanged()
            .collect { session.send(event(DesktopMap.EVENT, "live" to it)) }
    }

    private fun liveMapJson(session: Session, rows: List<eu.threedns.meshup.data.db.MapLocationRow>): JsonArray {
        val ownAvatar = settings.profile.value.avatarPath
        return JsonArray(
            rows.map { row ->
                val path = if (row.message.outgoing) ownAvatar else row.senderAvatar
                obj(*DesktopMap.entry(row, path?.let(session::register)).toList().toTypedArray())
            },
        )
    }

    /** Empfangene Notrufe (laufende und kürzlich beendete) an den Computer, bei jeder Änderung. */
    suspend fun pushSos(session: Session) {
        sos.incoming().distinctUntilChanged().collect { session.send(event("sos", "alerts" to sosJson(session, it))) }
    }

    private fun event(name: String, vararg pairs: Pair<String, Any?>): JsonObject = obj("t" to "event", "e" to name, *pairs)

    /** Notrufe für den Computer – Kontakte mit ihrem Namen und Profilbild. */
    private suspend fun sosJson(session: Session, alerts: List<eu.threedns.meshup.data.db.SosAlertEntity>): JsonArray = JsonArray(
        alerts.map { a ->
            val contact = repo.getContact(a.senderKey)
            obj(
                "id" to a.id,
                "key" to a.senderKey,
                "name" to (contact?.displayName() ?: a.name),
                "contact" to (contact?.saved == true),
                "avatarId" to contact?.avatarPath?.let { session.register(it) },
                "text" to a.text,
                "lat" to a.latitude,
                "lon" to a.longitude,
                "accuracy" to a.accuracy,
                "locatedAt" to a.locatedAt,
                "receivedAt" to a.receivedAt,
                "updatedAt" to a.updatedAt,
                "endedAt" to a.endedAt,
                "direct" to a.direct,
                "nearby" to a.nearby,
                "hops" to a.hops,
                "response" to a.response,
            )
        },
    )

    // ---------------------------------------------------------------- Profil und Chatliste

    private fun profileJson(session: Session): JsonObject {
        val p = settings.profile.value
        return obj(
            "name" to p.name,
            "about" to p.about,
            "key" to accountKey,
            "shortId" to myShortId,
            "avatarId" to p.avatarPath?.let(session::register),
            // Vorauswahl der Qualität beim Senden wie in der App (ohne neue Stufe, ältere Computer überlesen es).
            "mediaQuality" to DesktopProtocol.qualityName(settings.settings.value.mediaQuality),
            // Videostatus (Stufe 18): Längere kürzt das Handy auf den Anfang wie die App – für den Hinweis am Computer.
            "storyVideoMaxMs" to DesktopStories.MAX_VIDEO_MS,
        )
    }

    /**
     * Chatliste für den Computer – ohne gesperrte Chats ([DesktopChatLocks]) – und ob er den Hinweis auf sie zeigen darf (nur,
     * wenn es welche gibt und sie am Handy nicht ausgeblendet sind).
     */
    private suspend fun chatsJson(session: Session): Pair<JsonArray, Boolean> {
        val all = repo.chatList().first()
        // Stufe 45: auch die Communitys selbst (DesktopCommunities) – die Chatliste des Computers blendet sie aus.
        val spaces = if (DesktopCommunities.wanted(session.remoteApiLevel)) db.net().spaces().filter { !it.locked }.map(DesktopCommunities::spaceRow) else emptyList()
        // Stufe 47: auch die MeshUp-Communitys (DesktopCommunities.meshCommunityFields) – nicht in der Chatliste des Computers.
        val meshCommunities = if (DesktopCommunities.wantedMesh(session.remoteApiLevel)) repo.communities?.observeCommunities()?.first().orEmpty().filter { !it.locked } else emptyList()
        val meshInfo = if (DesktopCommunities.wantedMesh(session.remoteApiLevel)) {
            // Stufe 57: dazu die Gruppen, in denen ich nicht bin (Suche am Computer).
            val chats = if (DesktopCommunities.wantedSearch(session.remoteApiLevel)) all.associate { it.conversation.id to it.conversation } else null
            meshInfoOf(meshCommunities, chats)
        } else {
            DesktopCommunities.MeshInfo.NONE
        }
        val rows = all.filter { !it.conversation.locked } + spaces + meshCommunities.map(DesktopCommunities::spaceRow)
        val hint = eu.threedns.meshup.data.ChatLocks.desktopHint(all.size - (rows.size - meshCommunities.size), eu.threedns.meshup.lock.ChatLockPrefs.get(context).state.value.hidden)
        val typing = engine.typing.value
        val keys = rows.mapNotNull { it.conversation.peerKey }
        // Broadcast-Listen: Empfänger für den Untertitel („Anna, Ben, Carl“).
        val recipients = rows.filter { it.conversation.type == ConversationType.BROADCAST }.associate { it.conversation.id to repo.members(it.conversation.id) }
        val recipientKeys = recipients.values.flatten().map { it.memberKey }
        val contacts = (keys + recipientKeys).distinct().takeIf { it.isNotEmpty() }?.let { all -> db.contacts().getMany(all).associateBy { it.key } } ?: emptyMap()
        val recipientLines = recipients.mapValues { (_, list) ->
            Broadcasts.recipientLine(list.map { m -> contacts[m.memberKey]?.displayName() ?: m.name.ifBlank { ChatRepository.fallbackName(m.memberKey) } })
        }
        // Wie in der App: „online“ = App geöffnet und geteilt, dazu „zuletzt online …“.
        val presence = engine.presence.value
        val s = settings.settings.value
        val status = keys.associateWith { PresenceText.status(it, contacts[it], presence, s) }
        // Nicht am Text „online“ festmachen – der ist übersetzt. Netz-Einzelchats: Online-Status laut Bridge (Punkt am Bild).
        val netPresence = repo.networks?.presence?.value.orEmpty()
        val online = keys.filter { PresenceText.isOnline(it, presence, s) || eu.threedns.meshup.networks.NetPresenceRules.isOnline(netPresence[it], s) }.toSet()
        val admin = repo.adminGroups().first().mapTo(HashSet()) { it.id }
        // Stufe 59: Moderatoren in MeshUp-Gruppen (Format 4).
        val moderated = db.groups().moderatorGroups(repo.myKey).toHashSet()
        val withModerators = db.groups().groupsWithModerators().toHashSet()
        // Wer in einer Gruppe tippt, tippt nicht im Einzelchat (wie in der Chatliste der App).
        val typingPeers = typing.filterValues { it.groupId == null }.keys
        val typingGroups = typing.values.mapNotNull { it.groupId }.toSet()
        val recording = typing.filterValues { it.recording }.let { r -> r.filterValues { it.groupId == null }.keys + r.values.mapNotNull { it.groupId } }
        // Datei als letzte Nachricht: „🎵 Titel – Interpret“ bzw. „👤 Name“ (.vcf) aus der fertigen Datei, „🎬 Name“, „📎 Name“.
        val fileLines = rows.filter { it.lastKind == MessageKind.FILE && it.lastDeleted != true && it.lastViewOnce != true }.associate { r ->
            val details = fileDetails.read(r.lastFileId, r.lastFileName, r.lastFileMime, r.lastFileSize ?: 0, r.lastFileReady == true)
            r.conversation.id to FilePreview.of(r.lastText, r.lastFileName, r.lastFileMime, AppTexts, details, r.lastVideoNote == true).line
        }
        val netTyping = repo.networks?.typing?.value.orEmpty()
        // Netz-Einzelchats (Stufe 13): „online“ bzw. „zuletzt online …“ wie in der App – nur, solange der Austausch an ist.
        val netStatus = netStatusLines(rows.map { it.conversation }, s)
        // Netz-Chats: was das Netz kann (ohne neue Stufe; ältere Computer überlesen netCaps und bieten alles an).
        val netCaps = netCapsJson(rows.map { it.conversation })
        return JsonArray(
            rows.map {
                chatJson(
                    session, it, contacts, status + recipientLines + netStatus, online, typingPeers, typingGroups, recording, admin, fileLines[it.conversation.id], netTyping,
                    netCaps[it.conversation.id], meshInfo.copy(moderatorOf = moderated, withModerators = withModerators),
                )
            },
        ) to hint
    }

    /**
     * Stufe 47: Gruppen der MeshUp-Communitys [communities] (DesktopCommunities.MeshInfo); mit [chats] (Stufe 57, die Chats hier)
     * dazu je Community die Gruppen, in denen ich nicht bin.
     */
    private suspend fun meshInfoOf(communities: List<ConversationEntity>, chats: Map<String, ConversationEntity>? = null): DesktopCommunities.MeshInfo {
        val mesh = repo.communities ?: return DesktopCommunities.MeshInfo.NONE
        val ids = communities.map { it.id }.toSet()
        val entries = db.communities().allGroups().filter { it.communityId in ids }
        return DesktopCommunities.MeshInfo(
            communityOf = entries.associate { it.groupId to it.communityId },
            announcements = entries.filter { it.announcement }.map { it.groupId }.toSet(),
            adminOf = ids.filter { mesh.isAdmin(it) }.toSet(),
            unjoined = chats?.let { eu.threedns.meshup.networks.CommunityFilter.unjoined(entries, it) }.orEmpty(),
        )
    }

    /**
     * Fähigkeiten der Netz-Chats für den Computer (Chat-ID → netCaps, siehe NetCaps.flags). Stufe 36: dazu `thread` (data.Threads)
     * – Netz-Chats laut caps.thread; MeshUp-Chats tragen netCaps nur mit `thread` (Einzelchat, Gruppe true; Broadcast-Listen false).
     */
    private suspend fun netCapsJson(convs: List<ConversationEntity>): Map<String, JsonObject> {
        val meshUp = convs.filter { it.type != ConversationType.NETWORK }
            .associate { c -> c.id to obj("thread" to (c.type == ConversationType.DIRECT || c.type == ConversationType.GROUP)) }
        val networks = repo.networks ?: return meshUp
        val net = convs.filter { it.type == ConversationType.NETWORK }
        if (net.isEmpty()) return meshUp
        val bridges = db.net().bridges().associateBy { it.key }
        return meshUp + net.associate { c ->
            val cards = c.bridgeKey?.let { bridges[it] }?.let { networks.cardsAllowed(it, c) } == true
            val chatCaps = eu.threedns.meshup.networks.NetCaps.parse(c.capabilities, c.network)
            val flags = chatCaps.flags(cards).toMutableMap()
            // Wie in der App (ChatRepository.threadsAllowed): Kanäle nie.
            flags["thread"] = repo.threadsAllowed(c)
            // Stufe 42: Blockieren im Netz (block, blockSpam, noUnblock – DesktopNetBlock.capsFields).
            flags += DesktopNetBlock.capsFields(networks.blockOptions(c, c.bridgeKey?.let { bridges[it] }), chatCaps)
            // Stufe 46: Die Bridge kann Communitys verwalten (community.v1) – sonst bietet der Computer nur die Anzeige.
            flags["community"] = networks.supportsCommunities(c.bridgeKey?.let { bridges[it] }, c.network)
            // Stufe 47: was das Netz dabei kann (caps.communityCmds); fehlt = alles außer community_join.
            val cmds = networks.communityCommands(c.bridgeKey?.let { bridges[it] }, c.network)
            val json = flags.mapValues<String, Boolean, kotlinx.serialization.json.JsonElement> { JsonPrimitive(it.value) } +
                listOfNotNull(cmds?.let { "communityCmds" to JsonArray(it.sorted().map { cmd -> JsonPrimitive(cmd) }) }) +
                // Stufe 48: „Einmal ansehen“ senden (viewoncesend.v1) – viewOnce und viewOnceKinds (DesktopViewOnce.capsFields).
                DesktopViewOnce.capsFields(networks.viewOnceKinds(c.bridgeKey?.let { bridges[it] }, c)) +
                // Stufe 52: Beitreten per Einladung bzw. Einladungslink (groupinvite.v1, DesktopNetInvites.capsFields).
                DesktopNetInvites.capsFields(
                    networks.canJoinInvites(c.bridgeKey?.let { bridges[it] }, c),
                    networks.inviteLinkPrefixes(c.bridgeKey?.let { bridges[it] }, c),
                )
            c.id to JsonObject(json)
        }
    }

    /** Online-Status der Gegenüber in Netz-Einzelchats (x:-ID → Zeile); leer, wenn der Austausch aus ist. */
    private suspend fun netStatusLines(convs: List<ConversationEntity>, s: eu.threedns.meshup.data.AppSettings): Map<String, String> {
        val networks = repo.networks ?: return emptyMap()
        if (!networks.presenceAllowed(s)) return emptyMap()
        val dms = convs.filter { it.type == ConversationType.NETWORK && it.peerKey != null }.associateBy { it.peerKey!! }
        if (dms.isEmpty()) return emptyMap()
        val presence = networks.presence.value
        val ext = db.net().extContacts(dms.keys.toList()).associateBy { it.id }
        return dms.mapValues { (peer, c) ->
            eu.threedns.meshup.ui.chat.netPresenceLine(presence[peer], ext[peer], s, networks.livePresence(c.bridgeKey, c.network))
        }.filterValues { it.isNotEmpty() }
    }

    /**
     * Was die Netz-Info am Computer über [ext] sagt – wie NetInfoScreen der App: `status` = Online-Status (live, auch ohne
     * Einzelchat), `lastSeen` = gemerktes „zuletzt online“ nur ohne Austausch (der Computer zeigt es, wenn `status` fehlt;
     * sonst stünde dort ein womöglich veraltetes), `about`/`aboutAt` = Info-Text (bei Steam nur, solange online: das Spiel).
     */
    private fun netPresenceFields(ext: eu.threedns.meshup.data.db.ExtContactEntity?, network: String?): Array<Pair<String, Any?>> {
        val s = settings.settings.value
        val networks = repo.networks
        val allowed = networks?.presenceAllowed(s) == true
        val p = ext?.let { networks?.presence?.value?.get(it.id) }
        val about = ext?.let { eu.threedns.meshup.networks.NetPresenceRules.about(network, it.about, p, s) }
        val status = ext?.takeIf { allowed }?.let { eu.threedns.meshup.ui.chat.netPresenceLine(p, it, s, networks?.livePresence(it.bridgeKey, it.network) == true) }
        return arrayOf(
            "about" to about,
            "aboutAt" to (if (about != null) ext.aboutAt else 0L),
            "lastSeen" to (if (allowed) 0L else ext?.lastSeen ?: 0L),
            "status" to status?.takeIf { it.isNotEmpty() },
        )
    }

    private fun chatJson(
        session: Session,
        row: ChatListRow,
        contacts: Map<String, ContactEntity>,
        status: Map<String, String>,
        online: Set<String>,
        typingPeers: Set<String>,
        typingGroups: Set<String>,
        recording: Set<String>,
        admin: Set<String>,
        /** Letzte Nachricht ist eine Datei: ihre Zeile ([FilePreview]). */
        fileLine: String?,
        /** Tippen in Netz-Chats (über NET_SIGNAL der Bridge). */
        netTyping: Map<String, eu.threedns.meshup.networks.Networks.Typing> = emptyMap(),
        /** Netz-Chat: was das Netz kann ([netCapsJson]); null = MeshUp-Chat. */
        netCaps: JsonObject? = null,
        /** Stufe 47: MeshUp-Communitys (Gruppen, Ankündigungen, Admins). */
        meshInfo: DesktopCommunities.MeshInfo = DesktopCommunities.MeshInfo.NONE,
    ): JsonObject {
        val c = row.conversation
        // Netz-Chat über eine Bridge (Stufe 10): Gruppen wie Gruppen, Einzelchats ohne MeshUp-Kontakt dahinter.
        val network = c.type == ConversationType.NETWORK
        val group = c.type == ConversationType.GROUP || (network && c.peerKey == null)
        val broadcast = c.type == ConversationType.BROADCAST
        // Stufe 47: MeshUp-Community (kein Chat – die Leiste „Communitys“ zeigt sie).
        val meshCommunity = c.type == ConversationType.COMMUNITY
        val title = when {
            meshCommunity -> c.title?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.community_title)
            network -> c.title?.takeIf { it.isNotBlank() } ?: row.peerName?.takeIf { it.isNotBlank() && !group }
                ?: Strings.get(if (group) R.string.data_group else R.string.net_unknown_contact)
            group -> c.title ?: Strings.get(R.string.data_group)
            broadcast -> Broadcasts.title(c.title, row.memberCount)
            else -> row.peerAlias?.takeIf { it.isNotBlank() } ?: row.peerName?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(c.peerKey ?: c.id)
        }
        val contact = c.peerKey?.let { contacts[it] }
        return obj(
            "id" to c.id,
            "title" to title,
            "group" to group,
            // Broadcast-Liste: Megafon, Untertitel = Empfänger (in „status“), keine Anrufe und Reaktionen.
            "broadcast" to broadcast,
            "avatarId" to (if (group || meshCommunity) row.groupAvatar() else row.peerAvatar)?.let(session::register),
            "lastText" to previewText(row, fileLine),
            "lastKind" to row.lastKind,
            "lastOutgoing" to row.lastOutgoing,
            "lastStatus" to row.lastStatus,
            "lastTime" to (if (row.lastKind != null) c.lastActivity else 0L),
            // Kennung der letzten Nachricht: Der Computer benachrichtigt je Nachricht höchstens einmal (notifyrules.js).
            "lastId" to c.lastMessageId?.takeIf { row.lastKind != null },
            "unread" to c.unreadCount,
            // Stufe 21: ungelesene Erwähnung von mir („@“ in der Chatliste; meldet sich auch, wenn der Chat stumm ist).
            "mention" to row.unreadMention,
            "muted" to c.muted,
            "pinned" to c.pinned,
            "favorite" to c.favorite,
            // Stufe 44: archiviert (steht am Computer unter „Archiviert“ statt in der Liste).
            "archived" to c.archived,
            // Stufe 45: eigene Listen, in denen der Chat steht (DesktopChatLists) – fehlt, wenn in keiner.
            "lists" to row.lists().takeIf { it.isNotEmpty() }?.let { ids -> JsonArray(ids.sorted().map { JsonPrimitive(it) }) },
            "online" to (!group && c.peerKey in online),
            "status" to when {
                group -> null
                broadcast -> status[c.id]?.takeIf { it.isNotEmpty() }
                else -> status[c.peerKey]?.takeIf { it.isNotEmpty() }
            },
            "typing" to (if (network) c.id in netTyping else if (group) c.id in typingGroups else c.peerKey in typingPeers),
            "recording" to (if (network) netTyping[c.id]?.recording == true else if (group) c.id in recording else c.peerKey in recording),
            "groupCall" to (if (group && !network) calls.groupCallJson(c.id) else null),
            // Netz-Chats: kein MeshUp-Schlüssel dahinter (keine Anrufe, kein Kontakt, keine Sicherheitsnummer).
            "peerKey" to c.peerKey?.takeIf { !network },
            // Verfasser-Schlüssel für den Status-Ring am Bild (Einzelchats, auch in Netzen – dort der Kontakt im Netz, x:…);
            // ältere Computer überlesen es.
            "storyKey" to c.peerKey?.takeIf { !group && !broadcast },
            "network" to c.network?.takeIf { network },
            "netLabel" to (if (network) repo.networks?.displayName(c.network) else null),
            "netKind" to c.netKind?.takeIf { network },
            // Stufe 14: im Netz archiviert (Menü der Chatliste); MeshUp zeigt den Chat trotzdem.
            "netArchived" to (if (network) c.netArchived else null),
            // Stufe 42: Kontakt des Netz-Einzelchats im Netz blockiert (DesktopNetBlock); an anderen Chats null.
            "netBlocked" to (if (network && !group) c.netBlocked else null),
            // Stufe 46: Communitys – Community der Gruppe, nur Admins senden bzw. ändern, Ankündigungen, Admin, Beschreibung.
            *DesktopCommunities.chatFields(c, network),
            // Stufe 49: Schreibrechte im Netz-Chat – Hinweis statt Eingabe, wie die App entscheidet (DesktopWriteAccess).
            *DesktopWriteAccess.chatFields(c, network),
            // Stufe 47: MeshUp-Communitys und ihre Gruppen (an Netz-Chats nichts davon).
            *when {
                meshCommunity -> DesktopCommunities.meshCommunityFields(c, meshInfo)
                c.type == ConversationType.GROUP && DesktopCommunities.wantedMesh(session.remoteApiLevel) -> DesktopCommunities.meshGroupFields(c, meshInfo, c.id in admin, c.id in meshInfo.moderatorOf, c.id in meshInfo.withModerators)
                else -> emptyArray()
            },
            // Ohne neue Stufe: was das Netz kann (Antworten, Reaktionen, Medien, Umfragen …; desktop/src/renderer/netcaps.js).
            "netCaps" to netCaps,
            // Stufe 25: aus MeshUp anrufbar (WhatsApp-Einzelchat über eine Bridge mit Anrufen, nur Sprache).
            "canCall" to DesktopNetCalls.canCallField(network, repo.networks?.canCall(c) == true),
            // Ohne neue Stufe: auch als Videoanruf (caps.call.video); ältere Computer überlesen es und bieten nur Sprache an.
            "canVideo" to DesktopNetCalls.canCallField(network, repo.networks?.canVideoCall(c) == true),
            "disappearing" to c.disappearingMs,
            "active" to c.active,
            "admin" to (c.id in admin),
            "anonymous" to (c.selfKey != null),
            "saved" to (contact?.saved == true),
            "blocked" to (contact?.blocked == true),
            // Stufe 67: Abwesenheit des Gegenübers (data.Away), auch eine künftige.
            "away" to contact?.takeIf { c.type == ConversationType.DIRECT && !it.blocked }?.away()?.takeUnless { it.overAt(System.currentTimeMillis()) }
                ?.let { obj("from" to it.from, "until" to it.until, "text" to it.text) },
            // Stufe 69: wann der KI-Assistent hier antwortet; ohne ihn fehlt das Feld.
            DesktopAssistant.STATE to DesktopAssistant.chatMode(assistantPrefs(), primary, c),
        ).let { json ->
            // Stufe 36: Die letzte Nachricht steht in einem Thread (Wurzel) – die Benachrichtigung am Computer öffnet ihn
            // (data.Threads). Sonst fehlt das Feld.
            row.lastThread?.takeIf { row.lastKind != null }?.let { JsonObject(json + ("lastThread" to JsonPrimitive(it))) } ?: json
        }
    }

    private fun previewText(row: ChatListRow, fileLine: String?): String? {
        val text = when {
            row.lastKind == null -> return null
            row.lastDeleted == true -> Strings.get(if (row.lastOutgoing == true) R.string.desktop_deleted_own else R.string.desktop_deleted)
            row.lastViewOnce == true -> when (row.lastKind) {
                MessageKind.VOICE -> "🎤 " + Strings.get(R.string.vo_preview_voice)
                MessageKind.FILE -> "🎬 " + Strings.get(R.string.vo_preview_video)
                else -> "📷 " + Strings.get(R.string.vo_preview_photo)
            }
            // Sticker: „😀 Sticker“ – auch als Datei-Angebot (sonst stünde dort der Dateiname).
            row.lastSticker != null -> Stickers.label(Stickers.decode(row.lastSticker), Strings.get(R.string.sticker_label))
            row.lastKind == MessageKind.IMAGE -> "📷 " + (row.lastText ?: Strings.get(R.string.data_photo))
            row.lastKind == MessageKind.VOICE && row.lastRadio == true -> "📻 " + Strings.get(R.string.radio_badge)
            row.lastKind == MessageKind.VOICE -> "🎤 " + Strings.get(R.string.data_voice_message)
            row.lastKind == MessageKind.FILE -> fileLine ?: FilePreview.of(row.lastText, row.lastFileName, row.lastFileMime, AppTexts, videoNote = row.lastVideoNote == true).line
            row.lastKind == MessageKind.LOCATION -> "📍 " + Strings.get(R.string.data_location)
            row.lastKind == MessageKind.POLL -> Strings.get(R.string.poll_preview, row.lastText ?: "")
            row.lastKind == MessageKind.LOCATION_REQUEST -> LocationRequests.preview(row.lastOutgoing == true)
            row.lastKind == MessageKind.CONTACT || row.lastKind == MessageKind.EVENT -> Cards.preview(row.lastKind, row.lastText, AppTexts).orEmpty()
            else -> row.lastText ?: ""
        }
        val group = row.conversation.type == ConversationType.GROUP
        return if (group && row.lastOutgoing == false && row.lastKind != MessageKind.SYSTEM && row.lastSenderName != null) {
            "${row.lastSenderName}: $text"
        } else {
            text
        }
    }

    // ---------------------------------------------------------------- Nachrichten

    /**
     * Nachrichten eines Chats für [session], neueste zuerst: ab Stufe 36 nur die Haupt-Timeline (data.Threads, Wurzeln mit
     * `threadInfo`), für ältere Computer wie bisher alle samt Thread-Antworten.
     */
    /** „open“ und „close“ einer Verbindung laufen nacheinander – jede Anfrage hat sonst ihre eigene Coroutine. */
    private val openLocks = ConcurrentHashMap<Session, Mutex>()

    private fun openLock(session: Session): Mutex = openLocks.computeIfAbsent(session) { Mutex() }

    private fun timelineOf(session: Session, chat: String, limit: Int): kotlinx.coroutines.flow.Flow<List<MessageRow>> =
        if (DesktopThreads.wanted(session.remoteApiLevel)) repo.mainMessages(chat, limit) else repo.messages(chat, limit)

    private suspend fun open(session: Session, scope: CoroutineScope, chat: String, limit: Int, read: Boolean = true, ticket: Long? = null): JsonObject {
        val conv = repo.getConversation(chat) ?: fail(R.string.desktop_error_chat_not_found)
        val n = limit.coerceIn(1, MAX_LIMIT)
        // Die bisherige Beobachtung läuft weiter, bis die neue startet (unten): Scheitert oder hängt das Markieren bzw. Laden,
        // bekäme der Computer sonst gar keine Änderungen mehr – der Verlauf stünde still, während die Chatliste weiterläuft.
        val threads = DesktopThreads.wanted(session.remoteApiLevel)
        // Ab Stufe 36 wie in der App: den Chat öffnen liest nur die Haupt-Timeline – ältere Computer zeigen alles, also alles.
        if (read) markRead(conv.id, if (threads) Timeline.Main else Timeline.All)
        val initial = messagesJson(session, conv.id, timelineOf(session, conv.id, n).first())
        // Stufe 28 ([DesktopDiff]): danach nur geänderte Nachrichten – nicht bei jeder Quittung alle.
        val partial = DesktopDiff.wanted(session.remoteApiLevel)
        var last: Map<String, JsonObject> = DesktopDiff.byId(initial)
        var lastExtras: JsonObject? = null
        val response = JsonObject(obj("chat" to conv.id, "messages" to initial) + chatExtrasJson(session, conv.id))
        // Inzwischen kam schon ein neueres „open“ bzw. „close“ an die Reihe: Die Beobachtung bleibt, wie es sie gesetzt hat. Die
        // Antwort übergeht der Computer (dort ist längst ein anderer Chat offen bzw. derselbe neu geladen).
        if (!session.watchOrder.take(ticket)) return response
        session.openJob?.cancel()
        session.openJob = scope.launch {
            combine(
                listOf<kotlinx.coroutines.flow.Flow<Any?>>(
                    timelineOf(session, conv.id, n),
                    // Stufe 36: Zusammenfassungen unter den Wurzeln (neue Antworten, gelesen).
                    if (threads) repo.threadSummaries(conv.id) else flowOf(Unit),
                    repo.reactions(conv.id),
                    db.files().observeForConversation(conv.id),
                    repo.polls(conv.id),
                    repo.pollVotes(conv.id),
                    // Stufe 43: neues Umfrageergebnis über die Bridge (pollresults.v1).
                    repo.networks?.pollResults ?: flowOf(Unit),
                    repo.pinned(conv.id),
                    repo.conversation(conv.id),
                    // Matrix-Gruppen: jemand hat weitergelesen (die Profilbilder wandern zur neuen Nachricht).
                    repo.readMarks(conv.id),
                    // Eine eigene Sprachnachricht wurde abgespielt (nur die Quittung ändert sich).
                    repo.heardVoice(conv.id),
                    scheduler.observe(conv.id),
                    // Neu gelesen, ob ein Video Ton hat (file.audio).
                    videoAudio.changes,
                    // Neu gelesene Tags einer Tondatei (file.music).
                    musicTags.changes,
                ),
            ) { Unit }
                .drop(1)
                .paced()
                .collect {
                    // Inzwischen gesperrt: Am Computer gibt es ihn nicht mehr – nichts mehr schicken. Nur diese Beobachtung beenden
                    // (session.openJob kann schon die eines danach geöffneten Chats sein).
                    if (db.conversations().isLocked(conv.id) == true) {
                        currentCoroutineContext().job.cancel()
                        return@collect
                    }
                    val messages = messagesJson(session, conv.id, timelineOf(session, conv.id, n).first())
                    val extras = chatExtrasJson(session, conv.id)
                    val diff = if (partial) DesktopDiff.ofMessages(last, messages) else null
                    val now = DesktopDiff.byId(messages)
                    val same = now == last && extras == lastExtras
                    last = now
                    lastExtras = extras
                    // Nichts geändert (gleiches JSON, gleiche Leisten): kein Ereignis.
                    if (same) return@collect
                    val body = if (diff != null) {
                        event("messages", "chat" to conv.id, "messages" to JsonArray(diff.changed), "removed" to JsonArray(diff.removed.map(::JsonPrimitive)), "partial" to true)
                    } else {
                        event("messages", "chat" to conv.id, "messages" to messages)
                    }
                    session.send(JsonObject(body + extras))
                }
        }
        return response
    }

    /**
     * Was zum offenen Chat außer den Nachrichten gehört: angepinnte Nachrichten, ob man anpinnen darf,
     * und die geplanten Nachrichten (die nächste zuerst; Medien mit Vorschaubild, [DesktopScheduledMedia]).
     */
    private suspend fun chatExtrasJson(session: Session, chat: String): JsonObject {
        val now = System.currentTimeMillis()
        val pins = repo.pinned(chat).first().filter { it.pinUntil > now }
        val scheduled = scheduler.observe(chat).first()
        val thumbs = withContext(Dispatchers.IO) {
            scheduled.filter { it.media != null }.associate { s -> s.id to scheduler.files.thumbOf(s.id).takeIf { it.isFile }?.path }
        }
        return obj(
            "scheduled" to JsonArray(scheduled.map { s -> DesktopScheduledMedia.entry(s, thumbs[s.id]?.let(session::register)) }),
            "exactAlarms" to scheduler.canScheduleExact(),
            "canPin" to repo.mayPin(chat),
            "pins" to JsonArray(
                pins.map { p ->
                    val m = p.message
                    obj(
                        "id" to m.id,
                        "sender" to if (m.outgoing) Strings.get(R.string.data_you) else (p.senderName ?: ChatRepository.fallbackName(m.senderKey)),
                        // Art – der Computer formatiert Text und Bildunterschriften wie die App (*fett* …), Dateinamen nicht.
                        "kind" to m.kind,
                        "text" to messagePreview(m, p.fileName, p.fileMime),
                        "until" to p.pinUntil,
                    ).withThread(m.threadRootId)
                },
            ),
        )
    }

    private suspend fun more(session: Session, chat: String, before: Long, limit: Int): JsonObject {
        val n = limit.coerceIn(1, MAX_LIMIT)
        val rows = olderThan(before, n) { timelineOf(session, chat, it) }
        return obj("chat" to chat, "messages" to messagesJson(session, chat, rows))
    }

    /**
     * Die [n] Nachrichten vor [before] aus einer Timeline, die [load] mit den neuesten soundso vielen liefert. Reicht das
     * Fenster nicht bis dorthin (langer Chat, weit zurückgeblättert oder per Sprung dort gelandet), wird es verdoppelt – sonst
     * endete das Zurückblättern am Computer nach den ersten [MAX_LIMIT] * 4 Nachrichten mit einer leeren Liste.
     */
    private suspend fun olderThan(before: Long, n: Int, load: (Int) -> kotlinx.coroutines.flow.Flow<List<MessageRow>>): List<MessageRow> {
        var limit = MAX_LIMIT * 4
        while (true) {
            val all = load(limit).first()
            val rows = all.filter { it.message.timestamp < before }
            if (rows.size >= n || all.size < limit || limit >= MAX_SCAN) return rows.take(n)
            limit = (limit * 2).coerceAtMost(MAX_SCAN)
        }
    }

    /**
     * Alles von der Nachricht bis heute – zum Springen zu einem Suchtreffer oder Zitat. Ab Stufe 36 in der Haupt-Timeline; steht
     * die Nachricht in einem Thread, dann um seine Wurzel, mit `thread` (Wurzel) – der Computer öffnet ihn und springt dort hin.
     */
    private suspend fun around(session: Session, chat: String, messageId: String): JsonObject {
        val threads = DesktopThreads.wanted(session.remoteApiLevel)
        val inThread = if (threads) repo.getMessage(messageId)?.takeIf { it.conversationId == chat }?.threadRootId else null
        val newer = repo.positionOf(chat, inThread ?: messageId, if (threads) Timeline.Main else Timeline.All)
        val limit = (newer + AROUND_MARGIN).coerceIn(1, MAX_AROUND)
        val rows = timelineOf(session, chat, limit).first()
        val body = obj("chat" to chat, "messages" to messagesJson(session, chat, rows), "hasMore" to (rows.size >= limit))
        return if (inThread == null) body else JsonObject(body + ("thread" to JsonPrimitive(inThread)))
    }

    // ---------------------------------------------------------------- Threads (Stufe 36, DesktopThreads)

    /** Der offene Thread je Verbindung (neben dem offenen Chat, [Session.openJob]); ein neuer „thread“ ersetzt den alten. */
    private val threadJobs = ConcurrentHashMap<Session, Job>()

    /** „thread“ und „threadClose“ einer Verbindung laufen nacheinander (wie [openLocks]). */
    private val threadLocks = ConcurrentHashMap<Session, Mutex>()

    private fun threadLock(session: Session): Mutex = threadLocks.computeIfAbsent(session) { Mutex() }

    /** Wurzel (Nachrichten-JSON bzw. null = unbekannt) und Antworten (chronologisch, die neuesten [limit]) eines Threads. */
    private suspend fun threadSnapshot(session: Session, chat: String, root: String, limit: Int): Pair<JsonObject?, JsonArray> {
        val replies = repo.threadMessages(chat, root, limit).first()
        val rootRow = repo.messageRowNow(root)?.takeIf { it.message.conversationId == chat }
        val rootJson = rootRow?.let { messagesJson(session, chat, listOf(it)).firstOrNull() as? JsonObject }
        return rootJson to messagesJson(session, chat, replies)
    }

    /**
     * `{t: "thread", chat, root, limit?, read?}`: Wurzel und Antworten, danach live das Ereignis „threadMessages“ (gleiches
     * Diff-Verfahren wie „messages“, Stufe 28). `read !== false` = den Thread als gelesen markieren.
     */
    private suspend fun thread(session: Session, scope: CoroutineScope, request: JsonObject): JsonObject {
        val conv = repo.getConversation(chatOf(request)) ?: fail(R.string.desktop_error_chat_not_found)
        val root = request.str("root")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_message_missing)
        val n = (request.int("limit") ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        threadJobs.remove(session)?.cancel()
        if (request.bool("read") != false) markRead(conv.id, Timeline.Thread(root))
        val (rootJson, initial) = threadSnapshot(session, conv.id, root, n)
        val partial = DesktopDiff.wanted(session.remoteApiLevel)
        var last: Map<String, JsonObject> = DesktopDiff.byId(initial)
        var lastRoot = rootJson
        val job = scope.launch {
            combine(
                listOf<kotlinx.coroutines.flow.Flow<Any?>>(
                    repo.threadMessages(conv.id, root, n),
                    repo.messageRow(root),
                    repo.reactions(conv.id),
                    db.files().observeForConversation(conv.id),
                    repo.polls(conv.id),
                    repo.pollVotes(conv.id),
                    repo.networks?.pollResults ?: flowOf(Unit),
                    repo.pinned(conv.id),
                    repo.heardVoice(conv.id),
                    videoAudio.changes,
                    musicTags.changes,
                ),
            ) { Unit }
                .drop(1)
                .paced()
                .collect {
                    // Inzwischen gesperrt: Am Computer gibt es ihn nicht mehr – nichts mehr schicken.
                    if (db.conversations().isLocked(conv.id) == true) {
                        threadJobs.remove(session)?.cancel()
                        return@collect
                    }
                    val (rootNow, messages) = threadSnapshot(session, conv.id, root, n)
                    val diff = if (partial) DesktopDiff.ofMessages(last, messages) else null
                    val now = DesktopDiff.byId(messages)
                    val same = now == last && rootNow == lastRoot
                    last = now
                    lastRoot = rootNow
                    if (same) return@collect
                    val body = if (diff != null) {
                        event(
                            DesktopThreads.EVENT, "chat" to conv.id, "root" to root, "rootMessage" to rootNow, "messages" to JsonArray(diff.changed),
                            "removed" to JsonArray(diff.removed.map(::JsonPrimitive)), "partial" to true,
                        )
                    } else {
                        event(DesktopThreads.EVENT, "chat" to conv.id, "root" to root, "rootMessage" to rootNow, "messages" to messages)
                    }
                    session.send(body)
                }
        }
        threadJobs.put(session, job)?.cancel()
        return obj("chat" to conv.id, "root" to root, "rootMessage" to rootJson, "messages" to initial)
    }

    /** `{t: "threadMore", chat, root, before, limit?}`: ältere Antworten eines Threads (chronologisch). */
    private suspend fun threadMore(session: Session, request: JsonObject): JsonObject {
        val chat = chatOf(request)
        val root = request.str("root")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_message_missing)
        val n = (request.int("limit") ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)
        val before = request.long("before") ?: Long.MAX_VALUE
        val rows = olderThan(before, n) { repo.threadMessages(chat, root, it) }
        return obj("chat" to chat, "root" to root, "messages" to messagesJson(session, chat, rows))
    }

    /** `{t: "threads", chat}`: alle Threads des Chats, neueste Aktivität zuerst – je Eintrag die Wurzel und ihre Zusammenfassung. */
    private suspend fun threadsList(session: Session, chat: String): JsonObject {
        val conv = repo.getConversation(chat) ?: fail(R.string.desktop_error_chat_not_found)
        val summaries = repo.threadSummariesNow(conv.id)
        val roots = summaries.mapNotNull { repo.messageRowNow(it.root)?.takeIf { r -> r.message.conversationId == conv.id } }
        val rootJson = messagesJson(session, conv.id, roots).mapNotNull { it as? JsonObject }.associateBy { (it["id"] as? JsonPrimitive)?.content }
        val peerName = conv.peerKey?.let { repo.displayName(it) }
        return obj(
            "chat" to conv.id,
            "threads" to JsonArray(summaries.map { t -> DesktopThreads.listEntry(t, rootJson[t.root], threadSender(t, peerName), threadLastText(conv.id, t)) }),
        )
    }

    /** Anzeigename des Absenders der letzten Antwort (wie im Chat: „Du“, Name im Chat, sonst das Gegenüber). */
    private fun threadSender(t: eu.threedns.meshup.data.db.ThreadSummaryRow, peerName: String?): String = when {
        t.lastOutgoing -> Strings.get(R.string.data_you)
        else -> t.lastSenderName ?: peerName ?: ChatRepository.fallbackName(t.lastSenderKey)
    }

    /** Vorschau der letzten Antwort wie in der Chatliste. */
    private fun threadLastText(chat: String, t: eu.threedns.meshup.data.db.ThreadSummaryRow): String = when {
        t.lastDeleted -> Strings.get(if (t.lastOutgoing) R.string.desktop_deleted_own else R.string.desktop_deleted)
        t.lastViewOnce -> when (t.lastKind) {
            MessageKind.VOICE -> "🎤 " + Strings.get(R.string.vo_preview_voice)
            MessageKind.FILE -> "🎬 " + Strings.get(R.string.vo_preview_video)
            else -> "📷 " + Strings.get(R.string.vo_preview_photo)
        }
        t.lastKind == MessageKind.VOICE && t.lastRadio -> "📻 " + Strings.get(R.string.radio_badge)
        else -> messagePreview(
            MessageEntity(
                id = t.lastId, conversationId = chat, senderKey = t.lastSenderKey, outgoing = t.lastOutgoing, kind = t.lastKind, text = t.lastText,
                timestamp = t.lastAt, sentAt = t.lastAt, videoNote = t.lastVideoNote, sticker = t.lastSticker,
            ),
            t.lastFileName,
            t.lastFileMime,
        )
    }

    /** Nachrichten-JSON zu [rows] (neueste zuerst, wie aus der Datenbank) – chronologisch bzw. mit [chronological] = false so belassen. */
    private suspend fun messagesJson(session: Session, chat: String, rows: List<MessageRow>, chronological: Boolean = true): JsonArray {
        val conv = repo.getConversation(chat)
        // Netz-Gruppen zeigen wie Gruppen den Absender an jeder Nachricht.
        val group = conv?.type == ConversationType.GROUP || (conv?.type == ConversationType.NETWORK && conv.peerKey == null)
        val peerName = if (!group) conv?.peerKey?.let { repo.displayName(it) } else null
        val reactions = repo.reactions(chat).first().groupBy { it.messageId }
        val files = db.files().observeForConversation(chat).first().associateBy { it.fileId }
        val polls = repo.polls(chat).first().associateBy { it.messageId }
        val votes = repo.pollVotes(chat).first().groupBy { it.messageId }
        val me = conv?.let { repo.selfOf(it) }
        // Wer in den gezeigten Umfragen abgestimmt hat: für die Profilbilder neben den Antworten.
        val shown = rows.mapTo(HashSet()) { it.message.id }
        // Platzhalter aus dem Stand einer Ankündigung (data.Tallies) zählen mit, haben aber kein Gesicht.
        val people = pollPeople(session, conv, votes.filterKeys { it in shown }.values.flatten().filter { it.choices.isNotEmpty() && !Tallies.isSynthetic(it.voterKey) }.map { it.voterKey })
        val now = System.currentTimeMillis()
        // Fehlt einer Sprachnachricht die Wellenform, rechnet das Handy sie nach; sie kommt mit der nächsten Liste.
        repo.voiceWaves.requestAll(rows.map { it.message })
        val pinned = repo.pinned(chat).first().filter { it.pinUntil > now }.mapTo(HashSet()) { it.message.id }
        // Eigene Sprachnachrichten, die alle Empfänger abgespielt haben: blaues Mikrofon wie in der App.
        val heard = repo.heardVoice(chat).first()
        val mayPin = repo.mayPin(chat)
        // Antworten auf einen Status: Lässt er sich noch öffnen? Dieselbe Entscheidung wie im Chat am Handy.
        val storyIds = rows.mapNotNullTo(HashSet()) { it.message.storyId }
        val quoted = if (storyIds.isEmpty()) emptyMap() else stories.observeAll().first().associateBy { it.id }
        val peerBlocked = !group && conv?.peerKey?.let { db.contacts().get(it)?.blocked } == true
        // Geteilte Status (SharedStories): zu öffnen nur, solange er hier liegt und sein Verfasser nicht blockiert ist. Am
        // Computer erscheinen sie als Status-Zitat („Statusmeldung“), das ihn öffnet – ohne neuen Computer-Stand.
        val blockedKeys = if (rows.none { it.message.kind == MessageKind.STORY }) {
            emptySet()
        } else {
            db.contacts().observeAll().first().filter { it.blocked }.mapTo(HashSet()) { it.key }
        }
        // Netz-Chat: Bearbeiten und Löschen für alle nur, soweit und solange das Netz es zulässt (wie in der App).
        val netCaps = conv?.takeIf { it.type == ConversationType.NETWORK }?.let { eu.threedns.meshup.networks.NetCaps.parse(it.capabilities, it.network) }
        val netCaptions = netCaps != null && conv != null && repo.networks?.captionEdit(conv) == true
        // Bild am Absender in Gruppen und Netz-Gruppen (MeshUp-Kontakt bzw. Kontakt im Netz). Fehlt eins, holt das Handy es;
        // die Liste kommt dann neu (der Verlauf beobachtet ext_contacts mit).
        val senderAvatars = if (group) senderAvatarsOf(rows) else emptyMap()
        // Erwähnungen (Stufe 21): wer erwähnt ist und ob ich gemeint bin – nur, wenn die Nachrichten welche tragen.
        val mentionPeople = if (group && rows.any { it.message.mentions != null }) mentionPeopleOf(conv) else emptyMap()
        // Stufe 36 (data.Threads): an Wurzeln die Zusammenfassung ihres Threads.
        val threadInfo = if (DesktopThreads.wanted(session.remoteApiLevel) && rows.isNotEmpty()) {
            val summaries = repo.threadSummariesNow(chat).associateBy { it.root }
            rows.mapNotNull { r -> summaries[r.message.id]?.let { t -> r.message.id to DesktopThreads.info(t, threadSender(t, peerName ?: conv?.title), threadLastText(chat, t)) } }.toMap()
        } else {
            emptyMap()
        }
        // Stufe 39: geteilte Sticker-Pakete – Name, Zahl, Vorschaubilder, schon hinzugefügt, ganz auf dem Handy.
        val packCards = HashMap<String, JsonObject>()
        stickers?.let { store ->
            for (row in rows) {
                val m = row.message
                if (m.kind != MessageKind.STICKER_PACK || m.deleted) continue
                val card = store.packCard(m) ?: continue
                val ready = m.fileId?.let { files[it] }?.let { it.complete || it.own } ?: (m.fileId == null)
                packCards[m.id] = DesktopStickers.packJson(card.name, card.count, card.publisher, card.previews.size, store.hasPack(card.id), ready)
            }
        }
        // Matrix-Gruppen: wer bis zu welcher Nachricht gelesen hat (ohne neue Stufe, ältere Computer überlesen `readers`).
        val readers = if (group) readersOf(session, chat, rows) else emptyMap()
        // Stufe 43: Netz-Umfragen mit Ergebnissen über die Bridge (pollresults.v1, DesktopNetPolls) – beim Anzeigen nachfragen
        // (höchstens alle 30 s je Umfrage), Zahlen aus dem zuletzt geholten Ergebnis.
        val netPolls = repo.networks?.takeIf { it.hasPollResults(conv) }?.let { net ->
            rows.filter { it.message.kind == MessageKind.POLL && !it.message.deleted }.forEach { net.refreshPollResults(chat, it.message.id) }
            net.pollResults.value
        }
        // Kontakte und Termine (Karten-Nachrichten, .vcf-/.ics-Dateien): fertig gelesen für den Computer.
        val cards = HashMap<String, JsonObject>()
        val cardTexts = HashMap<String, String>()
        for (row in rows) {
            val m = row.message
            DesktopCards.forMessage(m, m.fileId?.let { files[it] }, transfers)?.let { cards[m.id] = it }
            DesktopCards.fallbackText(m)?.let { cardTexts[m.id] = it }
        }
        // Moderation (docs/gruppen-moderatoren.md): fremde Nachrichten als Admin bzw. Moderator einer MeshUp-Gruppe für alle löschen –
        // als `canRevoke` (wie eigene; „delete“ mit everyone prüft am Handy noch einmal, ChatRepository.moderateDelete).
        val moderation = conv?.takeIf { it.type == ConversationType.GROUP && it.active }?.let { c ->
            val members = db.groups().members(c.id)
            val self = members.firstOrNull { it.memberKey == repo.selfOf(c) }
            when {
                self?.admin == true -> emptySet<String>()
                self?.moderator == true && GroupStateCodec.isSignedId(c.id) -> members.filter { it.admin || it.moderator }.mapTo(HashSet()) { it.memberKey }
                else -> null
            }
        }
        // Die Liste kommt neueste zuerst; der Chat am Computer will sie chronologisch („Medien, Links und Doks“ nicht).
        return JsonArray(
            (if (chronological) rows.reversed() else rows).map {
                val m = it.message
                val pins = PinState(m.id in pinned, mayPin && Pins.canPin(m))
                val storyGone = if (m.kind == MessageKind.STORY) {
                    SharedStories.openable(SharedStories.resolve(quoted, m.storyId), blockedKeys, now) == null
                } else {
                    m.storyId?.let { id -> StoryQuotes.target(quoted[id], m.outgoing, stories.myKey, peerBlocked, now) !is StoryQuoteTarget.Open }
                }
                val json = messageJson(
                    session, it, group, peerName, reactions[m.id].orEmpty(), files, polls[m.id], votes[m.id].orEmpty(), me, people, now, pins, storyGone,
                    peerBlocked, cards[m.id], cardTexts[m.id], m.id in heard, if (m.outgoing) null else senderAvatars[m.senderKey], netCaps, netCaptions,
                    conv?.let { c -> DesktopMentions.json(m.text, m.mentions, mentionPeople, m.outgoing) { id -> isMe(c, id) } },
                )
                // Stufe 36: `thread`, `replyFallback` und `threadInfo` (ältere Computer überlesen sie und zeigen das Zitat).
                val threadFields = DesktopThreads.messageFields(m.threadRootId, m.replyFallback, threadInfo[m.id])
                // Stufe 39: Karte eines geteilten Sticker-Pakets (ältere Computer zeigen den Text).
                val packFields = packCards[m.id]?.let { mapOf("stickerPack" to it) }.orEmpty()
                val readerFields = readers[m.id]?.let { mapOf("readers" to it) }.orEmpty()
                // Stufe 43: Umfrage mit Ergebnis über die Bridge (ältere Computer sehen die Zahlen in den bekannten Feldern).
                val pollFields = (json["poll"] as? JsonObject)?.takeIf { netPolls != null }?.let { p ->
                    val result = netPolls?.get(m.id)
                    val own = votes[m.id].orEmpty().firstOrNull { v -> v.voterKey == me }
                    mapOf("poll" to DesktopNetPolls.bubble(p, result, result?.let { r -> NetPollResults.view(r, own?.choiceSet(), own?.at ?: 0L) }))
                }.orEmpty()
                val revokeFields = if (moderation != null && !m.outgoing && !m.deleted && m.kind != MessageKind.SYSTEM && m.kind != MessageKind.CALL && m.senderKey !in moderation) {
                    mapOf("canRevoke" to JsonPrimitive(true))
                } else {
                    emptyMap()
                }
                if (threadFields.isEmpty() && packFields.isEmpty() && readerFields.isEmpty() && pollFields.isEmpty() && revokeFields.isEmpty()) {
                    json
                } else {
                    JsonObject(json + threadFields + packFields + readerFields + pollFields + revokeFields)
                }
            },
        )
    }

    /** Angepinnt? Und darf man selbst diese Nachricht anpinnen bzw. lösen? */
    private class PinState(val pinned: Boolean, val canPin: Boolean)

    private fun messageJson(
        session: Session,
        row: MessageRow,
        group: Boolean,
        peerName: String?,
        reactions: List<ReactionEntity>,
        files: Map<String, FileStatus>,
        poll: PollEntity?,
        votes: List<PollVoteEntity>,
        me: String?,
        people: Map<String, JsonObject>,
        now: Long,
        pins: PinState,
        /** Antwort auf einen Status: true = abgelaufen, gelöscht oder nicht zu sehen; null = keine solche Antwort. */
        storyGone: Boolean?,
        /** Einzelchat mit einem blockierten Kontakt – Anfragen lassen sich dann nicht beantworten. */
        peerBlocked: Boolean = false,
        /** Kontakte bzw. Termin (siehe [DesktopCards]); null = keine Karte. */
        card: JsonObject? = null,
        /** Karten-Nachricht: lesbarer Text für Computer, die keine Karten kennen. */
        cardText: String? = null,
        /** Eigene Sprachnachricht, die alle Empfänger abgespielt haben. */
        heard: Boolean = false,
        /** Bild des Absenders (eingegangene Nachricht in einer Gruppe bzw. Netz-Gruppe); null = keins. */
        senderAvatar: String? = null,
        /** Netz-Chat: Fähigkeiten des Netzes (Bearbeiten, Löschen mit Frist); null = MeshUp-Chat. */
        netCaps: eu.threedns.meshup.networks.NetCaps? = null,
        /** Netz-Chat: Die Bridge ändert auch Bildunterschriften (networks.NetEdit). */
        netCaptions: Boolean = false,
        /** Erwähnungen im Text (Stufe 21, [DesktopMentions.json]); null = keine. */
        mentions: JsonArray? = null,
    ): JsonObject {
        val m = row.message
        val sender = when {
            m.outgoing -> Strings.get(R.string.data_you)
            group -> row.senderName ?: ChatRepository.fallbackName(m.senderKey)
            else -> peerName ?: row.senderName ?: ChatRepository.fallbackName(m.senderKey)
        }
        // „Einmal ansehen“: Der Computer bekommt nie das Medium, nur Art und Zustand („Auf dem Handy öffnen“).
        val viewOnce = ViewOnce.kindOf(m)
        val file = m.fileId?.let { files[it] }?.takeIf { viewOnce == null }
        return obj(
            "id" to m.id,
            // Netz-Chat: ursprüngliche Kennung der eigenen Sendung, solange die Bridge sie umbenannt hat (Networks.rekey) – die
            // Zeile im Verlauf bleibt so dieselbe. Ältere Computer überlesen es.
            "txn" to m.netTxn?.takeIf { it != m.id },
            "outgoing" to m.outgoing,
            "sender" to sender,
            "senderKey" to m.senderKey,
            // Ohne neue Stufe (ältere Computer überlesen es): Bild am Absender in Gruppen, auch in Netz-Gruppen.
            "senderAvatarId" to senderAvatar?.let(session::register),
            "kind" to m.kind,
            // Kontakte und Termine: ältere Computer zeigen den Text, neuere die Karte („card“).
            "text" to (cardText ?: m.text),
            "card" to card,
            // Stufe 21: Erwähnungen „@Name“ im Text (ältere Computer zeigen ihn einfach).
            "mentions" to mentions.takeIf { cardText == null },
            // Stufe 41: eigene Emoji der Netze im Text (ältere Computer zeigen den Kurznamen „:name:“).
            "emojis" to if (cardText == null) DesktopCustomEmojis.json(m.emojis, m.text) else null,
            "time" to m.timestamp,
            "status" to m.status,
            "deleted" to m.deleted,
            "edited" to (m.editedAt > 0),
            "forwarded" to m.forwarded,
            // Kopie einer eigenen Rundnachricht im Einzelchat: Megafon an der Uhrzeit.
            "broadcast" to Broadcasts.isCopy(m),
            "system" to (m.kind == MessageKind.SYSTEM),
            "viewOnce" to viewOnce?.let { obj("kind" to it.name.lowercase(Locale.ROOT), "opened" to (m.viewedAt > 0), "ms" to m.mediaDuration) },
            // Stufe 52: Einladung in eine Gruppe als Karte, Einmal-Ansicht nur am Handy (DesktopNetInvites; ältere zeigen text).
            *DesktopNetInvites.messageFields(m, now),
            "image" to if (m.kind == MessageKind.IMAGE && m.mediaPath != null && viewOnce == null) obj("w" to m.mediaWidth, "h" to m.mediaHeight) else null,
            // Stufe 35: Sticker (ältere Computer sehen das Foto bzw. die Datei).
            "sticker" to m.sticker?.takeIf { viewOnce == null && !m.deleted }?.let(Stickers::decode)?.let { info ->
                val ready = if (m.kind == MessageKind.IMAGE) m.mediaPath != null else file?.let { it.complete || it.own } == true
                DesktopStickers.messageJson(info, info.id?.let { it in favoriteStickers } == true, ready)
            },
            "voice" to if (m.kind == MessageKind.VOICE && viewOnce == null) {
                // ready = false: lange Sprachnachricht (als Datei), die das Handy noch lädt. heard: eigene, von allen
                // Empfängern abgespielt (blaues Mikrofon); ältere Computer überlesen das.
                obj(
                    "ms" to m.mediaDuration,
                    "waveform" to m.waveform?.let(::b64),
                    "played" to m.played,
                    "heard" to (m.outgoing && heard),
                    "radio" to m.radio,
                    "ready" to (m.mediaPath != null),
                    // Stufe 69: schon in Text umgewandelt – hier oder in der App.
                    "transcript" to transcripts?.known(DesktopAssistant.voicePath(m)),
                )
            } else {
                null
            },
            "file" to file?.let {
                obj(
                    "name" to it.name,
                    "size" to it.size,
                    "mime" to it.mime,
                    "complete" to it.complete,
                    "have" to it.haveCount,
                    "chunks" to it.chunkCount,
                    "own" to it.own,
                    "wanted" to it.wanted,
                    "thumb" to (m.mediaPath != null),
                    "w" to m.mediaWidth,
                    "h" to m.mediaHeight,
                    "ms" to m.mediaDuration,
                    // Video mit Ton? Unbekannt (null), bis die Datei ganz auf dem Handy ist.
                    "audio" to videoAudio.of(it),
                    // Tondatei: Angaben aus den Tags für die Audio-Blase; ältere Computer überlesen das.
                    "music" to musicJson(it, m),
                    // Videonotiz: rund im Chat (stumm in Schleife, Klick = größer mit Ton); ältere Computer zeigen ein Video.
                    "videoNote" to m.videoNote,
                    // GIF als Video (WhatsApp & Co.): stumm in Schleife statt mit Abspielknopf; ältere Computer zeigen ein Video.
                    "gif" to m.gif,
                )
            },
            "link" to m.linkUrl?.let { obj("url" to it, "title" to m.linkTitle, "description" to m.linkDescription, "hasImage" to (m.linkImagePath != null)) },
            "location" to if (m.kind == MessageKind.LOCATION && m.latitude != null && m.longitude != null) {
                obj(
                    "lat" to m.latitude,
                    "lon" to m.longitude,
                    "accuracy" to m.accuracy,
                    "live" to (m.liveUntil > now),
                    "until" to m.liveUntil.coerceAtLeast(0),
                    // Netz-Chats (Stufe 12): Beginn eines Live-Standorts, den nur die App des Netzes weiterführt.
                    "inNetwork" to (m.liveUntil == eu.threedns.meshup.networks.Networks.LIVE_IN_NETWORK),
                    "updated" to m.locationUpdatedAt,
                )
            } else {
                null
            },
            "poll" to poll?.let { pollJson(m, it, votes, me, people) },
            // Bitte um den Live-Standort (Stufe 7): Stand nach der Uhr des Handys, until zum Nachrechnen am Computer.
            "locationRequest" to if (m.kind == MessageKind.LOCATION_REQUEST) {
                obj(
                    "state" to LocationRequests.shown(m, now).name.lowercase(Locale.ROOT),
                    "until" to m.requestUntil,
                    "canAnswer" to (LocationRequests.canAnswer(m, now) && !peerBlocked),
                )
            } else {
                null
            },
            "album" to m.albumId?.let { obj("id" to it, "index" to m.albumIndex) },
            // Anruf: verpasst bzw. abgelehnt (rot) und die Dauer – auch für Anrufe aus anderen Netzen (Bridge-Link 1.9);
            // ältere Computer zeigen nur den Text.
            "call" to if (m.kind == MessageKind.CALL) obj("missed" to ChatRepository.isMissedCall(m), "sec" to m.mediaDuration) else null,
            "reply" to if (m.replyToId != null && (row.replyText != null || row.replyKind != null)) {
                obj(
                    "id" to m.replyToId,
                    "kind" to row.replyKind,
                    "text" to if (row.replyKind == MessageKind.LOCATION_REQUEST) {
                        LocationRequests.preview(row.replyOutgoing == true)
                    } else if (row.replyKind == MessageKind.FILE && row.replyViewOnce != true) {
                        // „🎵 Titel – Interpret“, „🎬 Name“ bzw. „📎 Name“ statt nur „Datei“.
                        val f = row.replyFileId?.let { files[it] }
                        FilePreview.of(row.replyText, f?.name, f?.mime, AppTexts, fileDetails.peek(f?.fileId, f?.name, f?.mime, f?.size ?: 0), row.replyVideoNote == true).line
                    } else {
                        row.replyKind?.let { Cards.preview(it, row.replyText, AppTexts) } ?: row.replyText ?: replyPreview(row.replyKind)
                    },
                    "sender" to if (row.replyOutgoing == true) Strings.get(R.string.data_you) else (row.replySenderName ?: ""),
                )
            } else {
                null
            },
            "story" to (m.storyId != null),
            // Zum Öffnen des beantworteten Status am Computer; ältere Computer überlesen beides.
            "storyId" to m.storyId,
            "storyGone" to storyGone,
            "expires" to m.expiresAt,
            "starred" to (m.starredAt > 0),
            "canStar" to ChatRepository.canStar(m),
            "pinned" to pins.pinned,
            "canPin" to pins.canPin,
            "canEdit" to if (netCaps != null) {
                eu.threedns.meshup.networks.NetEdit.can(m, netCaps, netCaptions, now)
            } else {
                ChatRepository.canEdit(m, now)
            },
            "canRevoke" to (m.outgoing && !m.deleted && m.kind != MessageKind.SYSTEM && m.kind != MessageKind.CALL && netCaps?.canDelete(m.sentAt, now) != false),
            "forwardable" to ChatRepository.isForwardable(m),
            "reactions" to JsonArray(
                reactions.groupBy { it.emoji }.map { (emoji, list) ->
                    obj(
                        "emoji" to emoji,
                        "count" to list.size,
                        "mine" to list.any { repo.identities.isMine(it.reactorKey) },
                        // Stufe 41: eigenes Emoji eines Netzes – Bild statt Kurzname (ältere Computer zeigen ihn).
                        "image" to list.firstNotNullOfOrNull { DesktopCustomEmojis.reactionImage(it.emojiImage) },
                    )
                },
            ),
        )
    }

    /**
     * Umfrage für die Blase: je Antwort Anzahl, eigene Wahl und die letzten bis zu drei Wählenden (recent). Dazu
     * Laufzeit und Ende: endsAt (Uhr des Erstellers, null = ohne), closedAt (Endstand da, null = nein) und canClose
     * (eigene, offene – „Umfrage beenden“). Ob die Laufzeit um ist, rechnet der Computer mit seiner Uhr.
     */
    private fun pollJson(m: MessageEntity, poll: PollEntity, votes: List<PollVoteEntity>, me: String?, people: Map<String, JsonObject>): JsonObject {
        val options = poll.optionList()
        val tally = Polls.tally(options.size, votes)
        val mine = votes.firstOrNull { it.voterKey == me }?.choiceSet().orEmpty()
        return obj(
            "multiple" to poll.multiple,
            "voters" to votes.count { it.choiceSet().isNotEmpty() },
            "endsAt" to poll.endsAt.takeIf { it > 0 },
            "closedAt" to poll.closedAt.takeIf { it > 0 },
            // Netz-Chats: Umfragen lassen sich dort nicht beenden.
            "canClose" to (Polls.canClose(m.outgoing, m.deleted, poll.closedAt) && !eu.threedns.meshup.networks.NetIds.isExternal(m.conversationId)),
            "options" to JsonArray(
                options.mapIndexed { i, text ->
                    obj(
                        "text" to text,
                        "count" to tally[i].size,
                        "mine" to (i in mine),
                        "recent" to JsonArray(tally[i].filter { !Tallies.isSynthetic(it.voterKey) }.take(3).mapNotNull { people[it.voterKey] }),
                    )
                },
            ),
        )
    }

    /** Markierte Nachrichten aller Chats ([chat] null) oder eines Chats, neueste zuerst. */
    private suspend fun starredJson(chat: String?): JsonObject {
        val rows = repo.starred(chat).first()
        return obj(
            "messages" to JsonArray(
                rows.map { r ->
                    val m = r.message
                    val group = r.chatType == ConversationType.GROUP
                    obj(
                        "id" to m.id,
                        "chat" to m.conversationId,
                        "chatTitle" to when {
                            group -> r.chatTitle ?: Strings.get(R.string.data_group)
                            r.chatType == ConversationType.BROADCAST -> Broadcasts.title(r.chatTitle, r.chatMembers)
                            else -> r.peerAlias?.takeIf { it.isNotBlank() } ?: r.peerName?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(m.conversationId)
                        },
                        "group" to group,
                        "outgoing" to m.outgoing,
                        "sender" to if (m.outgoing) Strings.get(R.string.data_you) else (r.senderName ?: ChatRepository.fallbackName(m.senderKey)),
                        "senderKey" to m.senderKey,
                        "kind" to m.kind,
                        "text" to messagePreview(m, r.fileName, r.fileMime),
                        "time" to m.timestamp,
                    ).withThread(m.threadRootId)
                },
            ),
        )
    }

    /** Stufe 36: `thread` (Wurzel), wenn die Nachricht in einem Thread steht – der Computer springt dann gleich hinein. */
    private fun JsonObject.withThread(thread: String?): JsonObject = if (thread == null) this else JsonObject(this + ("thread" to JsonPrimitive(thread)))

    /**
     * „Medien, Links und Doks“ eines Chats, seitenweise (Stufe 16, [DesktopGallery]) – wie in der App über die Info des Chats.
     * Nur Chats, die auch die Chatliste zeigt; die Zahlen je Reiter nur auf der ersten Seite.
     */
    private suspend fun gallery(session: Session, request: JsonObject): JsonObject {
        val chat = chatOf(request)
        val tab = DesktopGallery.tab(request.str("tab")) ?: fail(R.string.desktop_error_bad_request)
        if (db.conversations().listedIds(listOf(chat)).isEmpty()) fail(R.string.desktop_error_chat_not_found)
        val limit = DesktopGallery.limit(request.int("limit"))
        val beforeTime = request.long("beforeTime")
        val cursor = DesktopGallery.cursor(beforeTime, request.str("beforeId"))
        // Einer mehr als gezeigt: Gibt es ihn, geht es weiter („more“).
        val rows = db.messages().galleryPage(chat, tab, cursor.time, cursor.id, limit + 1)
        val counts = if (beforeTime == null) db.messages().galleryCounts(chat) else null
        return DesktopGallery.page(chat, rows, limit, counts) { shown ->
            messagesJson(session, chat, shown, chronological = false).map { it as JsonObject }
        }
    }

    /**
     * Anrufliste wie im Reiter „Anrufe“ der App (Stufe 16, [DesktopCallLog]), [rows] neueste zuerst. Der Chat zum Öffnen nur,
     * wenn die Chatliste ihn zeigt (ein gelöschter Einzelchat fehlt dann – der Computer startet ihn über „startChat“).
     */
    private suspend fun callLogJson(session: Session, rows: List<CallRow>): JsonArray {
        val listed = rows.map(DesktopCallLog::chatOf).distinct().chunked(NetAvatars.QUERY_CHUNK).flatMapTo(HashSet()) { db.conversations().listedIds(it) }
        val groupCall = Strings.get(R.string.call_group_call)
        // Stufe 25: Anrufe in Netz-Einzelchats lassen sich zurückrufen, wenn der Chat anrufbar ist (canCall).
        val callable = repo.networks?.let { n ->
            rows.mapNotNull { r -> r.call.groupId?.takeIf { NetIds.isExternal(it) && it in listed } }.distinct()
                .filter { n.canCall(repo.getConversation(it)) }.toSet()
        }.orEmpty()
        return JsonArray(
            rows.map { row ->
                val shown = DesktopCallLog.shown(row, groupCall, ChatRepository::fallbackName)
                val chat = DesktopCallLog.chatOf(row).takeIf { it in listed }
                DesktopCallLog.entry(
                    row,
                    shown,
                    chat = chat,
                    avatarId = shown.avatar?.let(session::register),
                    netLabel = if (shown.network) repo.networks?.displayName(row.network) else null,
                    canCall = if (shown.network && !shown.group) chat in callable else null,
                )
            },
        )
    }

    /**
     * Eigenes Profil vom Computer (Stufe 16, [DesktopProfile]): Name, Info und Profilbild – erst alles prüfen (auch das Bild
     * lesen), dann in einem Schritt wie der Profil-Editor der App speichern (ChatRepository.updateProfile: kürzen, an Kontakte
     * und eigene Geräte). Das Ereignis „profile“ kommt danach von selbst ([pushProfile]).
     */
    private suspend fun profileSet(request: JsonObject): JsonObject {
        val name = request.str("name")
        val upload = request.str("avatarUpload")
        val remove = request.bool("avatarRemove") == true
        when (DesktopProfile.problem(name, upload, remove)) {
            DesktopProfile.Problem.NAME_EMPTY -> fail(R.string.desktop_error_name_empty)
            DesktopProfile.Problem.BAD_REQUEST -> fail(R.string.desktop_error_bad_request)
            null -> Unit
        }
        val change = DesktopProfile.change(name, request.str("about"), upload, remove)
        val file = upload?.let { uploadedFile(it.takeIf { id -> UPLOAD_ID.matches(id) } ?: fail(R.string.desktop_error_upload), request.long("avatarSize")) }
        try {
            val avatar = when (change.avatar) {
                DesktopProfile.Avatar.KEEP -> ImageEdit.Keep
                DesktopProfile.Avatar.REMOVE -> ImageEdit.Remove
                DesktopProfile.Avatar.SET -> ImageEdit.Set(withContext(Dispatchers.IO) { file?.let(::squareAvatar) } ?: fail(R.string.desktop_error_image))
            }
            if (change.name == null && change.about == null && avatar == ImageEdit.Keep) return obj()
            val current = settings.profile.value
            repo.updateProfile(change.name ?: current.name, change.about ?: current.about, avatar, ImageEdit.Keep)
        } finally {
            file?.parentFile?.deleteRecursively()
        }
        return obj()
    }

    /** Profilbild vom Computer: richtig gedreht gelesen wie für den Zuschneide-Dialog; ist es nicht quadratisch, mittig zugeschnitten. */
    private fun squareAvatar(file: File): Bitmap? {
        val bitmap = runCatching { OrientedImages.decode(file, DesktopProfile.AVATAR_MAX_SIDE) }.getOrNull() ?: return null
        val square = DesktopProfile.centerSquare(bitmap.width, bitmap.height)
        if (square.side == bitmap.width && square.side == bitmap.height) return bitmap
        return Bitmap.createBitmap(bitmap, square.x, square.y, square.side, square.side)
    }

    /** Eine Zeile Vorschau zu einer Nachricht (wie in der Chatliste). */
    private fun messagePreview(m: MessageEntity, fileName: String?, fileMime: String?): String = when {
        m.sticker != null -> Stickers.label(Stickers.decode(m.sticker), Strings.get(R.string.sticker_label))
        else -> messageKindPreview(m, fileName, fileMime)
    }

    private fun messageKindPreview(m: MessageEntity, fileName: String?, fileMime: String?): String = when (m.kind) {
        MessageKind.IMAGE -> "📷 " + (m.text ?: Strings.get(R.string.data_photo))
        MessageKind.VOICE -> "🎤 " + Strings.get(R.string.data_voice_message)
        MessageKind.FILE -> FilePreview.of(m.text, fileName, fileMime, AppTexts, fileDetails.peek(m.fileId, fileName, fileMime, 0), m.videoNote).line
        MessageKind.LOCATION -> "📍 " + Strings.get(R.string.data_location)
        MessageKind.POLL -> Strings.get(R.string.poll_preview, m.text ?: "")
        MessageKind.LOCATION_REQUEST -> LocationRequests.preview(m.outgoing)
        MessageKind.CONTACT, MessageKind.EVENT -> Cards.preview(m.kind, m.text, AppTexts).orEmpty()
        else -> m.text ?: ""
    }

    /**
     * Name und Profilbild der Wählenden einer Umfrage – wie in der App: man selbst mit dem eigenen Profil
     * (in anonymen Gruppen mit Pseudonym und ohne Bild), sonst Kontakt bzw. Name in der Gruppe.
     */
    private suspend fun pollPeople(session: Session, conv: ConversationEntity?, keys: Collection<String>): Map<String, JsonObject> {
        val distinct = keys.distinct()
        if (distinct.isEmpty()) return emptyMap()
        val contacts = db.contacts().getMany(distinct).associateBy { it.key }
        val members = if (conv != null && (conv.type == ConversationType.GROUP || conv.type == ConversationType.NETWORK)) {
            repo.members(conv.id).associateBy { it.memberKey }
        } else {
            emptyMap()
        }
        // Netz-Chats: Name und Bild der Kontakte im Netz.
        val ext = distinct.filter { NetIds.isExternal(it) }.chunked(NetAvatars.QUERY_CHUNK).flatMap { db.net().extContacts(it) }.associateBy { it.id }
        val profile = settings.profile.value
        val anonymous = conv?.selfKey != null
        return distinct.associateWith { key ->
            val mine = repo.identities.isMine(key)
            val c = contacts[key]
            val name = when {
                mine && anonymous -> members[key]?.name?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.chat_anonymous)
                mine -> profile.name
                else -> c?.alias?.takeIf { it.isNotBlank() } ?: c?.name?.takeIf { it.isNotBlank() }
                    ?: members[key]?.name?.takeIf { it.isNotBlank() } ?: ext[key]?.name?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(key)
            }
            val avatar = NetAvatars.pictureOf(mine, profile.avatarPath.takeIf { !anonymous }, c?.avatarPath, ext[key])
            obj("key" to key, "name" to name, "avatarId" to avatar?.let(session::register), "mine" to mine)
        }
    }

    /** Zitat ohne Text: Foto oder Sprachnachricht. */
    private fun replyPreview(kind: Int?): String = when (kind) {
        MessageKind.IMAGE -> Strings.get(R.string.data_photo)
        MessageKind.VOICE -> Strings.get(R.string.data_voice_message)
        MessageKind.FILE -> Strings.get(R.string.data_file)
        MessageKind.LOCATION -> Strings.get(R.string.data_location)
        else -> ""
    }

    private suspend fun messageMedia(request: JsonObject): JsonObject {
        val m = repo.getMessage(messageOf(request)) ?: fail(R.string.desktop_error_message_not_found)
        if (ChatRepository.isViewOnce(m)) fail(R.string.vo_desktop_phone_only)
        return when {
            // Stufe 35: das Medium eines Stickers, wie es ist (durchsichtig; nie als JPEG-Vorschau).
            request.bool("sticker") == true && m.sticker != null -> messageStickerMedia(m)
            // Stufe 39: Vorschaubild einer Paketkarte.
            request.int("pack") != null && m.kind == MessageKind.STICKER_PACK -> stickerPackPreview(m, request.int("pack")!!)
            request.bool("link") == true -> media(m.linkImagePath, "image/jpeg")
            request.bool("map") == true -> mapPreview(m, request.int("w"), request.int("h"))
            // Kontakte bzw. Termin als .vcf/.ics – zum Speichern oder Öffnen am Computer.
            request.bool("card") == true && (m.kind == MessageKind.CONTACT || m.kind == MessageKind.EVENT) ->
                JsonObject(media(m.mediaPath, CardFiles.mime(m.kind)) + obj("name" to CardFiles.exportName(m.kind, m.text, AppTexts)))
            request.bool("thumb") == true -> media(m.mediaPath, "image/jpeg")
            request.bool("cover") == true -> coverMedia(m)
            // preview (ohne neue Stufe): verkleinert für Blase, Album und Übersicht; ältere Computer fragen ohne.
            m.kind == MessageKind.IMAGE -> request.int("preview")?.let { previewMedia(m, it) } ?: media(m.mediaPath, "image/jpeg")
            m.kind == MessageKind.VOICE && m.mediaPath == null && m.fileId != null -> {
                // Lange Sprachnachricht, noch nicht auf dem Handy: dort laden, der Computer fragt später erneut.
                transfers.startDownload(m.fileId)
                fail(R.string.desktop_voice_loading)
            }
            m.kind == MessageKind.VOICE -> media(m.mediaPath, "audio/ogg")
            else -> fail(R.string.desktop_error_phone_only)
        }
    }

    /**
     * Verkleinertes Foto für Blase, Album, Zitat und Übersicht am Computer – „media“ mit `preview` = längste Seite in Pixeln
     * (ohne neue Stufe; ältere Handys überlesen es und schicken das Foto, so wie das Vollbild es ohnehin holt). JPEG, richtig
     * gedreht ([OrientedImages]) und im Cache gemerkt (höchstens [PREVIEW_CACHE_BYTES], älteste gehen); ist das Foto nicht
     * größer, das Foto selbst.
     */
    private suspend fun previewMedia(m: MessageEntity, side: Int): JsonObject {
        val path = m.mediaPath ?: fail(R.string.desktop_error_file_missing)
        val max = side.coerceIn(PREVIEW_MIN_SIDE, PREVIEW_MAX_SIDE)
        val file = withContext(Dispatchers.IO) {
            val source = File(path)
            if (!source.isFile) return@withContext null
            val header = runCatching { OrientedImages.header(source) }.getOrNull()
            if (header != null && maxOf(header.width, header.height) <= max) return@withContext source
            val dir = File(context.cacheDir, PREVIEW_DIR).apply { mkdirs() }
            val target = File(dir, "${source.nameWithoutExtension}_$max.jpg")
            if (target.isFile && target.lastModified() >= source.lastModified()) return@withContext target
            val bitmap = runCatching { OrientedImages.decode(source, max) }.getOrNull() ?: return@withContext source
            val tmp = File(dir, "${target.name}.tmp")
            try {
                FileOutputStream(tmp).use { bitmap.compress(Bitmap.CompressFormat.JPEG, PREVIEW_QUALITY, it) }
            } finally {
                bitmap.recycle()
            }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return@withContext source
            }
            prunePreviews(dir)
            target
        } ?: fail(R.string.desktop_error_file_missing)
        return media(file.path, "image/jpeg")
    }

    /** Verkleinerte Fotos höchstens [PREVIEW_CACHE_BYTES]: die zuletzt geschriebenen bleiben. */
    private fun prunePreviews(dir: File) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") }?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        for (f in files) {
            total += f.length()
            if (total > PREVIEW_CACHE_BYTES) f.delete()
        }
    }

    /**
     * Tondatei im Nachrichten-JSON: Titel und Interpret aus den Tags (null, wenn keine drinstehen – der Computer nimmt dann
     * den Dateinamen), Dauer, kurzer Typ und ob es ein Cover gibt (Anfrage „media“ mit „cover“). Die Tags liest das Handy,
     * sobald die Datei ganz da ist; bis dahin gibt es Dauer und Cover nur, wenn der Absender sie mitschickte.
     */
    private fun musicJson(file: FileStatus, m: MessageEntity): JsonObject? {
        if (!AudioFiles.isAudio(file.mime, file.name)) return null
        val tags = if (file.complete || file.own) musicTags.peek(file.fileId) else null
        return obj(
            "title" to tags?.title?.trim()?.takeIf { it.isNotEmpty() },
            "artist" to AudioFiles.artist(tags?.artist, tags?.albumArtist),
            "album" to tags?.album?.trim()?.takeIf { it.isNotEmpty() },
            "ms" to (tags?.durationMs?.takeIf { it > 0 } ?: m.mediaDuration),
            "label" to AudioFiles.typeLabel(file.name, file.mime),
            "cover" to (tags?.cover != null || m.mediaPath != null),
        )
    }

    /** Cover einer Tondatei: aus den Tags der fertigen Datei, sonst das mitgeschickte Vorschaubild. */
    private suspend fun coverMedia(m: MessageEntity): JsonObject {
        val fileId = m.fileId
        val file = fileId?.let { db.files().get(it) }
        val jpeg = if (file != null && (file.complete || file.own)) musicTags.read(file.fileId)?.coverJpeg() else null
        if (jpeg != null) return obj("mime" to "image/jpeg", "data" to b64(jpeg))
        return media(m.mediaPath, "image/jpeg")
    }

    /** Eine OSM-Kachel für die Karte am Computer (Stufe 24, [DesktopMap]) – aus dem Kachel-Speicher des Handys. */
    private suspend fun mapTile(request: JsonObject): JsonObject {
        if (!settings.settings.value.mapPreviews) fail(R.string.desktop_error_maps_off)
        val z = request.int("z")
        val x = request.int("x")
        val y = request.int("y")
        if (z == null || x == null || y == null || !DesktopMap.validTile(z, x, y)) fail(R.string.desktop_error_bad_request)
        val png = staticMap.tilePng(z, x, y) ?: fail(R.string.desktop_error_file_missing)
        return obj("mime" to "image/png", "data" to b64(png))
    }

    /**
     * Eigenen Live-Standort beenden wie „Beenden“ auf der Karte der App (Stufe 24): den der Nachricht `message`, wenn er
     * noch läuft – sonst alle eigenen.
     */
    private suspend fun liveStop(request: JsonObject): JsonObject {
        val now = System.currentTimeMillis()
        val own = request.str("message")?.let { repo.getMessage(it) }
            ?.takeIf { it.outgoing && it.kind == MessageKind.LOCATION && it.liveUntil > now }
        if (own != null) repo.stopLiveLocation(own.id) else repo.ownLiveLocations().forEach { repo.stopLiveLocation(it.id) }
        return obj()
    }

    /** Kartenausschnitt wie in der Blase (ohne Nadel – die zeichnet der Computer). */
    private suspend fun mapPreview(m: MessageEntity, w: Int?, h: Int?): JsonObject {
        if (!settings.settings.value.mapPreviews) fail(R.string.desktop_error_maps_off)
        val lat = m.latitude ?: fail(R.string.desktop_error_file_missing)
        val lon = m.longitude ?: fail(R.string.desktop_error_file_missing)
        val bitmap = staticMap.render(lat, lon, MAP_ZOOM, (w ?: 600).coerceIn(64, 1024), (h ?: 300).coerceIn(64, 1024))
            ?: fail(R.string.desktop_error_file_missing)
        val bytes = withContext(Dispatchers.Default) {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        }
        return obj("mime" to "image/jpeg", "data" to b64(bytes))
    }

    /**
     * Stufe 41: Bild eines eigenen Emojis eines Netzes (`{emoji: id}`, [DesktopCustomEmojis]) – nur aus filesDir/emoji, nach
     * Inhalt benannt; wie es ist (durchsichtig, ggf. animiert).
     */
    private suspend fun customEmojiMedia(request: JsonObject): JsonObject {
        val id = DesktopCustomEmojis.idOf(request) ?: fail(R.string.desktop_error_bad_request)
        val dir = File(context.filesDir, CustomEmojis.DIR)
        val file = withContext(Dispatchers.IO) { DesktopCustomEmojis.candidates(id).map { File(dir, it) }.firstOrNull { it.isFile } }
            ?: fail(R.string.desktop_error_file_missing)
        return media(file.path, CustomEmojis.mimeOf(file.name) ?: fail(R.string.desktop_error_file_missing))
    }

    private suspend fun media(path: String?, mime: String): JsonObject = withContext(Dispatchers.IO) {
        // Größe vor dem Einlesen prüfen: Eine riesige Datei im Speicher beendete sonst die App.
        if (path != null && File(path).length() > MAX_MEDIA) fail(R.string.desktop_error_file_too_large)
        val bytes = path?.let { runCatching { File(it).readBytes() }.getOrNull() } ?: fail(R.string.desktop_error_file_missing)
        if (bytes.size > MAX_MEDIA) fail(R.string.desktop_error_file_too_large)
        obj("mime" to mime, "data" to b64(bytes))
    }

    // ---------------------------------------------------------------- Senden vom Computer

    /** Ein Stück einer Datei vom Computer; das erste (offset 0) beginnt sie neu. */
    private suspend fun upload(request: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        val id = uploadIdOf(request)
        val offset = request.long("offset") ?: 0L
        val data = Base64.decode(request.str("data").orEmpty(), Base64.DEFAULT)
        if (data.size > MAX_UPLOAD_CHUNK || offset + data.size > MAX_UPLOAD) fail(R.string.desktop_error_file_too_large)
        val dir = File(uploadDir, id)
        if (offset == 0L) {
            pruneUploads()
            dir.deleteRecursively()
            dir.mkdirs()
        }
        val file = File(dir, FileTransfers.sanitizeName(request.str("name") ?: "Datei"))
        if ((file.exists() && file.length() != offset) || (!file.exists() && offset != 0L)) fail(R.string.desktop_error_upload)
        FileOutputStream(file, true).use { it.write(data) }
        obj("received" to file.length())
    }

    private fun pruneUploads() {
        val old = System.currentTimeMillis() - UPLOAD_MAX_AGE_MS
        uploadDir.listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
    }

    /** Fertig übertragene Datei; [size] prüft, ob alles angekommen ist. */
    private fun uploadedFile(id: String, size: Long?): File {
        val file = File(uploadDir, id).listFiles()?.singleOrNull() ?: fail(R.string.desktop_error_upload)
        if (size != null && file.length() != size) fail(R.string.desktop_error_upload)
        return file
    }

    private class Item(
        val file: File,
        val name: String,
        val mime: String,
        val kind: String,
        val caption: String?,
        val clip: ClipRange? = null,
        /** Erwähnungen in [caption] (Stufe 29, [DesktopMentions.caption]). */
        val mentions: List<Mention> = emptyList(),
    )

    /**
     * Fotos, Videos und Dateien senden – wie aus der App: mehrere Fotos/Videos als Album, in der
     * gewählten Qualität. Läuft im Hintergrund weiter; Fortschritt und Ergebnis als Ereignis.
     * Stufe 19: Videos mit `trimStartMs`/`trimEndMs` nur als dieser Ausschnitt ([DesktopVideoTrim]) – geprüft, bevor
     * etwas gesendet wird (BAD_REQUEST, VIDEO). Stufe 29: Erwähnungen in der Bildunterschrift (`mentions` je Teil, wie bei
     * „send“ – [DesktopMentions.caption]), mitgesendet nur in Gruppen.
     */
    private suspend fun sendMedia(request: JsonObject): JsonObject {
        val chat = chatOf(request)
        val items = request.array("items").mapNotNull { it as? JsonObject }.map { item ->
            val file = uploadedFile(uploadIdOf(item), item.long("size"))
            val kind = item.str("as") ?: "file"
            val (caption, mentions) = DesktopMentions.caption(item)
            Item(
                file = file,
                name = item.str("name") ?: file.name,
                mime = item.str("mime") ?: "application/octet-stream",
                kind = kind,
                caption = caption,
                clip = trimOf(item, file, video = kind == "video", maxMs = null),
                mentions = mentions,
            )
        }
        if (items.isEmpty()) fail(R.string.desktop_error_upload)
        val quality = MediaQuality.entries[DesktopProtocol.qualityOrdinal(request.str("quality"))]
        val viewOnce = viewOnceOf(request, chat, items.map { it.kind })
        val job = UUID.randomUUID().toString()
        scope.launch {
            var error: String? = null
            // Uploads nicht gesendeter Teile: „Erneut senden“ braucht sie noch (weg nach 12 h bzw. beim nächsten Start).
            val keep: MutableSet<File> = ConcurrentHashMap.newKeySet()
            try {
                // Fotos allein sind gleich fertig; Videos, Originale und Dateien laufen unter dem Vordergrunddienst –
                // hier oft aus dem Hintergrund, ob Android den Dienst dann zulässt, siehe MediaPreparation.
                if (quality == MediaQuality.ORIGINAL || items.any { it.kind != "image" }) {
                    repo.preparation.batch(PreparationProgress.Kind.MEDIA, chat, items.size) { batch ->
                        sendItems(chat, job, items, quality, request.str("replyTo"), keep, batch, threadOf(request), viewOnce)
                    }
                } else {
                    sendItems(chat, job, items, quality, request.str("replyTo"), keep, null, threadOf(request), viewOnce)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is eu.threedns.meshup.files.PreparationCancelledException) {
                    Log.i(TAG, "Senden vom Computer abgebrochen (Benachrichtigung)")
                } else {
                    Log.w(TAG, "Senden vom Computer fehlgeschlagen", e)
                }
                error = e.message ?: Strings.get(R.string.desktop_error_send_failed)
            } finally {
                items.filter { it.file !in keep }.forEach { it.file.parentFile?.deleteRecursively() }
                lastProgress.remove(job)
                broadcast(event("progress", "chat" to chat, "job" to job, "done" to true, "error" to error))
            }
        }
        return obj("job" to job)
    }

    private suspend fun sendItems(
        chat: String,
        job: String,
        items: List<Item>,
        quality: MediaQuality,
        replyTo: String?,
        keep: MutableSet<File>,
        batch: PreparationJobs.Batch?,
        /** Im Thread mit dieser Wurzel (Stufe 36) – alle Teile. */
        thread: String? = null,
        /** „Einmal ansehen“ (Stufe 48, [DesktopViewOnce]): genau ein Foto bzw. Video, ohne Bildunterschrift, Fotos nie im Original. */
        viewOnce: Boolean = false,
    ) {
        val visual = items.filter { it.kind == "image" || it.kind == "video" }
        val docs = items.filter { it !in visual }
        val albumId = if (visual.size > 1) UUID.randomUUID().toString() else null
        val start = System.currentTimeMillis()
        val total = items.size
        val ordered = visual + docs
        var reply = replyTo
        var failed = 0
        var reason: String? = null
        var next = 0
        val videos = visual.count { it.kind == "video" }
        fun albumOf(item: Item, index: Int) = if (item in visual) albumId?.let { AlbumInfo(it, index, visual.size, videos) } else null
        try {
            ordered.forEachIndexed { index, item ->
                next = index + 1
                batch?.at(index)
                val step = if (total > 1) Strings.get(R.string.album_progress, index + 1, total) else Strings.get(R.string.desktop_sending)
                progress(chat, job, step, index.toFloat() / total)
                val album = albumOf(item, index)
                val time = album?.let { start + index }
                val uri = Uri.fromFile(item.file)
                val onProgress = { p: Float -> progress(chat, job, step, (index + p) / total) }
                val messageId = UUID.randomUUID().toString()
                val id = try {
                    when {
                        viewOnce && item.kind == "video" -> repo.sendVideo(
                            chat, uri, quality, null, reply, null, null, viewOnce = true, messageId = messageId, clip = item.clip, thread = thread,
                        ) { label, p ->
                            progress(chat, job, "$step · $label", (index + p) / total)
                        }
                        viewOnce && item.kind == "image" -> repo.sendImage(
                            chat, uri, null, reply, if (quality == MediaQuality.ORIGINAL) MediaQuality.HIGH else quality, viewOnce = true, messageId = messageId, thread = thread,
                        )
                        item.kind == "video" -> repo.sendVideo(
                            chat, uri, quality, item.caption, reply, album, time, messageId = messageId, clip = item.clip, mentions = item.mentions, thread = thread,
                        ) { label, p ->
                            progress(chat, job, "$step · $label", (index + p) / total)
                        }
                        item.kind == "image" && quality != MediaQuality.ORIGINAL ->
                            repo.sendImage(chat, uri, item.caption, reply, quality, album, time, messageId = messageId, mentions = item.mentions, thread = thread)
                        else -> repo.sendFile(
                            chat, uri, item.caption, reply, nameOverride = item.name, mimeOverride = item.mime, album = album, timestamp = time, messageId = messageId,
                            mentions = item.mentions, thread = thread, onProgress = onProgress,
                        )
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (repo.canResend(messageId)) keep += item.file
                    throw e
                } catch (e: Exception) {
                    // Wie in der App: ein gescheiterter Teil hält die übrigen nicht auf.
                    Log.w(TAG, "Teil ${index + 1}/$total vom Computer nicht gesendet", e)
                    reason = e.message
                    null
                }
                if (id == null) failed++ else reply = null
                if (id == null && repo.canResend(messageId)) keep += item.file else item.file.parentFile?.deleteRecursively()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Abgebrochen („Abbrechen“ in der Benachrichtigung): Die übrigen Teile bleiben als „nicht gesendet“ an ihrem Platz.
            withContext(kotlinx.coroutines.NonCancellable) {
                ordered.withIndex().drop(next).forEach { (index, item) ->
                    val kind = when {
                        item.kind == "video" -> ChatRepository.PartKind.VIDEO
                        item.kind == "image" && quality != MediaQuality.ORIGINAL -> ChatRepository.PartKind.IMAGE
                        else -> ChatRepository.PartKind.FILE
                    }
                    val album = albumOf(item, index)
                    runCatching {
                        repo.keepUnsentPart(
                            chat, Uri.fromFile(item.file), kind, quality, item.caption, null, album, album?.let { start + index }, item.name, item.mime, item.clip, item.mentions,
                            thread,
                        )
                    }.onSuccess { if (repo.canResend(it)) keep += item.file }
                }
            }
            throw e
        }
        if (failed == total && total == 1) throw IllegalStateException(reason ?: Strings.get(R.string.desktop_error_send_failed))
        if (failed > 0) {
            throw IllegalStateException(Strings.get(R.string.album_send_failed, failed, total, reason ?: Strings.get(R.string.desktop_error_send_failed)))
        }
    }

    /**
     * Fotos, Videos und Dateien vom Computer planen (Stufe 30, [DesktopScheduledMedia]): dieselben Teile wie bei „sendMedia“
     * (geprüft wie dort, Videos samt Ausschnitt), die Uploads gehen in den App-Speicher; gesendet wird zum Zeitpunkt wie aus
     * der App (ScheduledMessages). Bleibt es beim Prüfen hängen, liegen die Uploads weiter dort, wo „upload“ sie ablegte (weg
     * nach 12 h).
     */
    private suspend fun scheduleMedia(request: JsonObject): JsonObject {
        val chat = chatOf(request)
        val at = request.long("at") ?: fail(R.string.sched_error_time)
        if (!Scheduling.isValid(at, System.currentTimeMillis())) fail(R.string.sched_error_time)
        val items = request.array("items").mapNotNull { it as? JsonObject }.map { item ->
            val file = uploadedFile(uploadIdOf(item), item.long("size"))
            val kind = when (item.str("as")) {
                "image" -> ScheduledMedia.IMAGE
                "video" -> ScheduledMedia.VIDEO
                else -> ScheduledMedia.FILE
            }
            // Erwähnungen in der Bildunterschrift (Stufe 29) wie bei „sendMedia“ – gespeichert, gesendet zum Zeitpunkt.
            val (caption, mentions) = DesktopMentions.caption(item)
            file to ScheduledFiles.Source(
                uri = Uri.fromFile(file),
                kind = kind,
                caption = caption,
                mentions = Mentions.encode(mentions),
                clip = trimOf(item, file, video = kind == ScheduledMedia.VIDEO, maxMs = null),
                name = item.str("name") ?: file.name,
                mime = item.str("mime") ?: "application/octet-stream",
            )
        }
        if (items.isEmpty() || items.size > ScheduledMedia.MAX_PARTS) fail(R.string.desktop_error_upload)
        val quality = MediaQuality.entries[DesktopProtocol.qualityOrdinal(request.str("quality"))]
        // Stufe 48: „Einmal ansehen“ wie bei „sendMedia“ – gespeichert ohne Bildunterschrift (ScheduledMedia.steps).
        val viewOnce = viewOnceOf(request, chat, items.map { (_, src) -> src.kind })
        val parts = if (viewOnce) items.map { (file, src) -> file to src.copy(caption = null, mentions = null) } else items
        val id = try {
            scheduler.scheduleFiles(chat, parts, quality, request.str("replyTo"), at, threadOf(request), viewOnce = viewOnce)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Planen vom Computer fehlgeschlagen", e)
            fail(R.string.desktop_error_upload)
        }
        if (id == null) fail(R.string.sched_error_time)
        items.forEach { (file, _) -> file.parentFile?.takeIf { it.exists() && it.list().isNullOrEmpty() }?.delete() }
        return obj("scheduled" to id)
    }

    /**
     * „Einmal ansehen“ an „sendMedia“/„scheduleMedia“ (Stufe 48, [DesktopViewOnce.choice]): [kinds] = `as` der Teile. Im
     * Netz-Chat nur, was Bridge und Netz annehmen (Networks.viewOnceKinds) – sonst VIEW_ONCE, gesendet wird nichts.
     */
    private suspend fun viewOnceOf(request: JsonObject, chat: String, kinds: List<String>): Boolean {
        val wanted = request.bool("viewOnce") == true
        if (!wanted) return false
        val conv = repo.getConversation(chat) ?: fail(R.string.desktop_error_chat_not_found)
        val chatKinds = if (conv.type == ConversationType.NETWORK) repo.networks?.viewOnceKinds(conv).orEmpty() else null
        return when (DesktopViewOnce.choice(wanted, kinds, chatKinds)) {
            DesktopViewOnce.Choice.OFF -> false
            DesktopViewOnce.Choice.ON -> true
            DesktopViewOnce.Choice.REFUSED -> fail(R.string.desktop_error_view_once)
        }
    }

    /** Fortschritt an die Computer – höchstens alle 300 ms je Auftrag. */
    private fun progress(chat: String, job: String, label: String, value: Float) {
        val now = System.currentTimeMillis()
        val last = lastProgress[job] ?: 0L
        if (now - last < PROGRESS_INTERVAL_MS) return
        lastProgress[job] = now
        scope.launch { broadcast(event("progress", "chat" to chat, "job" to job, "label" to label, "progress" to value.coerceIn(0f, 1f))) }
    }

    /** Sprachnachricht vom Computer (Opus in WebM) – umgepackt in Ogg wie aus der App. */
    private suspend fun sendVoice(request: JsonObject): JsonObject {
        val chat = chatOf(request)
        val input = uploadedFile(uploadIdOf(request), request.long("size"))
        val output = File(context.cacheDir, "desktop_voice_${UUID.randomUUID()}.ogg")
        val duration = try {
            withContext(Dispatchers.IO) { VoiceRemux.webmToOgg(input, output) }
        } catch (e: Exception) {
            Log.w(TAG, "Sprachnachricht vom Computer nicht lesbar", e)
            output.delete()
            fail(R.string.desktop_error_voice)
        } finally {
            input.parentFile?.deleteRecursively()
        }
        // Ältere Computer schicken das alte Format oder nichts: dann aus der Aufnahme selbst, nie ein Platzhalter.
        val given = request.str("waveform")?.let { runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull() }
            ?.takeIf { it.size in 1..MAX_WAVEFORM }
        val waveform = given?.takeUnless { VoiceWaveform.needsAnalysis(it) }
            ?: withContext(Dispatchers.IO) { VoiceAnalyzer.analyze(output) }
            ?: given
            ?: ByteArray(VoiceWaveform.BARS)
        val ms = (request.int("durationMs")?.takeIf { it > 0 } ?: duration).coerceIn(1, MAX_VOICE_MS)
        val id = repo.sendVoice(chat, output, ms, waveform, request.str("replyTo"), thread = threadOf(request)) ?: fail(R.string.desktop_error_send_failed)
        return obj("messageId" to id)
    }

    // ---------------------------------------------------------------- Details zu Nachrichten

    /**
     * Nachrichteninfo: je Empfänger, wann zugestellt, gelesen und – bei „Einmal ansehen“ geöffnet, bei
     * Sprachnachrichten abgespielt („opened“). In Gruppen mit Profilbild, soweit es das Handy kennt. Dazu – ältere
     * Computer überlesen es – noch nicht zugestellt der wahrscheinliche Grund („pending“), zugestellt der Weg („route“).
     */
    private suspend fun messageInfo(session: Session, messageId: String): JsonObject {
        val m = repo.getMessage(messageId) ?: fail(R.string.desktop_error_message_not_found)
        val conv = repo.getConversation(m.conversationId)
        if (conv?.type == ConversationType.NETWORK) return netMessageInfo(session, m, conv)
        // Mehrere Empfänger wie in Gruppen: auch eine Rundnachricht an eine Broadcast-Liste (Stand je Kopie).
        val type = conv?.type
        val group = type == ConversationType.GROUP || type == ConversationType.BROADCAST
        val members = if (group) repo.members(m.conversationId).associateBy { it.memberKey } else emptyMap()
        val pending = delivery.pendingFor(messageId).first().associateBy { it.messageId to it.recipientKey }
        val links = delivery.linkState()
        val receipts = repo.receipts(messageId).first().map { r ->
            val contact = repo.getContact(r.recipientKey)
            val name = contact?.displayName() ?: members[r.recipientKey]?.name?.ifBlank { null } ?: repo.displayName(r.recipientKey)
            val info = if (r.deliveredAt != null) {
                null
            } else {
                pending[r.messageId to r.recipientKey]?.let { delivery.info(it, links) }
                    ?: PendingInfo(PendingReason.Expired, 0, 0)
                        .takeIf { m.status == MessageStatus.FAILED }
            }
            obj(
                "key" to r.recipientKey,
                "name" to name,
                "avatarId" to contact?.avatarPath?.let(session::register),
                "sent" to r.sentAt,
                "delivered" to r.deliveredAt,
                "read" to r.readAt,
                "opened" to r.openedAt,
                "pending" to info?.let { pendingJson(it, name, links.at) },
                "route" to r.deliveredAt?.let { DeliveryRoute.of(r.sentPath, r.routeVia, r.routeStations) }?.let(::routeJson),
            )
        }
        return obj("time" to m.timestamp, "sentAt" to m.sentAt, "edited" to m.editedAt, "group" to group, "receipts" to JsonArray(receipts))
    }

    /**
     * Nachrichteninfo in einem Netz-Chat – ohne neue Stufe (ältere Computer überlesen „net“ und zeigen „receipts“ wie
     * bisher; „group“ gilt auch für Netz-Gruppen). „receipts“ je Leser mit Name und Profilbild wie im Netz-Chat, „net“ mit
     * Netz („network“, „label“), Stand der Sendung („state“: sending, sent, failed; „error“), „sent“, im Einzelchat „read“,
     * „delivered“, „played“ samt „readUnknown“/„deliveredUnknown“ (laut Häkchen, ohne Zeitpunkt), in Gruppen
     * „readByUnknown“ – und „hints“ ({key, text}): was das Netz nicht meldet (networks.NetReceipts), der Text in der
     * Sprache des Handys für Computer, die einen Hinweis nicht kennen.
     */
    private suspend fun netMessageInfo(session: Session, m: MessageEntity, conv: ConversationEntity): JsonObject {
        val group = conv.peerKey == null
        val rows = repo.receipts(m.id).first()
        val ids = (rows.map { it.recipientKey } + listOfNotNull(conv.peerKey)).filter { NetIds.isExternal(it) }.distinct()
        val ext = if (ids.isEmpty()) emptyMap() else db.net().extContacts(ids).associateBy { it.id }
        val members = if (group) repo.members(conv.id).associateBy { it.memberKey } else emptyMap()
        val played = repo.networks?.reportsPlayed(conv) == true
        val info = NetReceipts.info(m.status, m.timestamp, m.kind == MessageKind.VOICE, group, conv.peerKey, rows, settings.settings.value.readReceipts, played)
        val label = repo.networks?.displayName(conv.network) ?: conv.network ?: Strings.get(R.string.net_generic)
        val receipts = rows.map { r ->
            val x = ext[r.recipientKey]
            // Profilbild wie im Netz-Chat: beim nächsten Öffnen da, falls es noch fehlt.
            if (x != null && x.avatarPath == null) repo.networks?.ensureAvatar(x)
            obj(
                "key" to r.recipientKey,
                "name" to (x?.name?.ifBlank { null } ?: members[r.recipientKey]?.name?.ifBlank { null } ?: Strings.get(R.string.net_unknown_contact)),
                "avatarId" to x?.avatarPath?.let(session::register),
                "sent" to r.sentAt,
                "delivered" to r.deliveredAt,
                "read" to r.readAt,
                "opened" to r.openedAt,
            )
        }
        val net = obj(
            "network" to conv.network,
            "label" to label,
            "state" to info.state.name.lowercase(),
            "error" to m.netError?.takeIf { info.state == NetReceipts.State.FAILED },
            "sent" to info.sentAt,
            "read" to info.readAt,
            "delivered" to info.deliveredAt,
            "played" to info.playedAt,
            "readUnknown" to info.readTimeUnknown,
            "deliveredUnknown" to info.deliveredTimeUnknown,
            "readByUnknown" to info.readByUnknown,
            "hints" to JsonArray(info.hints.map { obj("key" to it.key, "text" to Strings.get(netHintText(it), label)) }),
        )
        return obj("time" to m.timestamp, "sentAt" to m.sentAt, "edited" to m.editedAt, "group" to group, "receipts" to JsonArray(receipts), "net" to net)
    }

    /**
     * Grund, warum die Nachricht [name] noch nicht erreicht hat: „reason“ (siehe PendingReason.key) mit Weg („via“) bzw.
     * Zeitpunkt des Weckrufs („at“), seit wann unterwegs, Ablauf, an andere Geräte mitgegeben – und der Text in der
     * Sprache des Handys für Computer, die den Grund nicht kennen.
     */
    private fun pendingJson(info: PendingInfo, name: String, now: Long): JsonObject {
        val reason = info.reason
        return obj(
            "reason" to PendingReason.key(reason),
            "via" to (reason as? PendingReason.Connected)?.let { DeliveryPath.key(DeliveryPath.of(it.via)) },
            "at" to (reason as? PendingReason.Woken)?.at,
            "since" to info.since.takeIf { it > 0 },
            "expires" to info.expiresAt.takeIf { it > 0 },
            "handedOn" to info.handedOn,
            "text" to DeliveryTexts.reason(reason, name, now),
        )
    }

    /**
     * Zustellweg: „via“ wifi, bluetooth, node, address, mailbox (Postfach des Mesh-Nodes) oder relayed – weitergereicht mit
     * „stations“ und „last“. Unbekannte Wege zeigt der Computer mit „text“.
     */
    private fun routeJson(route: DeliveryRoute): JsonObject = when (route) {
        DeliveryRoute.Mailbox -> obj("via" to "mailbox", "text" to RouteTexts.route(route))
        is DeliveryRoute.Direct -> obj(
            "via" to DeliveryPath.key(route.path),
            "text" to RouteTexts.route(route),
        )
        is DeliveryRoute.Relayed -> obj(
            "via" to "relayed",
            "stations" to route.stations,
            "last" to DeliveryPath.key(route.lastPath),
            "text" to RouteTexts.route(route),
        )
    }

    /** „Abstimmungsdetails": je Antwort die Wählenden mit Profilbild und Zeitpunkt, neueste zuerst. */
    private suspend fun pollVoters(session: Session, messageId: String): JsonObject {
        val m = repo.getMessage(messageId) ?: fail(R.string.desktop_error_message_not_found)
        val poll = repo.polls(m.conversationId).first().firstOrNull { it.messageId == messageId } ?: fail(R.string.desktop_error_message_not_found)
        val votes = repo.pollVotes(m.conversationId).first().filter { it.messageId == messageId }
        val options = poll.optionList()
        val tally = Polls.tally(options.size, votes)
        val people = pollPeople(session, repo.getConversation(m.conversationId), tally.flatten().map { it.voterKey }.filterNot(Tallies::isSynthetic))
        val list = options.mapIndexed { i, text ->
            // Ankündigungsgruppe (data.Tallies): Stimmen der anderen nur als Zahl – „others“ (ältere Computer zählen voters bzw. count).
            val (named, others) = tally[i].partition { !Tallies.isSynthetic(it.voterKey) }
            val voters = named.map { v -> JsonObject(people.getValue(v.voterKey) + ("at" to JsonPrimitive(v.at))) }
            if (others.isEmpty()) {
                obj("text" to text, "voters" to JsonArray(voters))
            } else {
                obj("text" to text, "voters" to JsonArray(voters), "count" to tally[i].size, "others" to others.size)
            }
        }
        val json = obj(
            "question" to m.text,
            "multiple" to poll.multiple,
            "options" to JsonArray(list),
            "endsAt" to poll.endsAt.takeIf { it > 0 },
            "closedAt" to poll.closedAt.takeIf { it > 0 },
            // Netz-Chats: Umfragen lassen sich dort nicht beenden.
            "canClose" to (Polls.canClose(m.outgoing, m.deleted, poll.closedAt) && !eu.threedns.meshup.networks.NetIds.isExternal(m.conversationId)),
        )
        // Stufe 43: Netz-Umfrage mit Ergebnis über die Bridge – erst sofort nachfragen (kurz), dann Zahlen ohne Wählende.
        val net = repo.networks ?: return json
        val conv = repo.getConversation(m.conversationId)
        if (conv == null || !net.hasPollResults(conv)) return json
        val result = withTimeoutOrNull(DesktopNetPolls.DETAILS_WAIT_MS) { net.fetchPollResults(conv, m.id, force = true) } ?: net.pollResults.value[m.id]
        val own = votes.firstOrNull { it.voterKey == repo.selfOf(conv) }
        return DesktopNetPolls.details(json, result, result?.let { NetPollResults.view(it, own?.choiceSet(), own?.at ?: 0L) })
    }

    /** Stufe 43: Ergebnis einer Netz-Umfrage bei der Bridge nachfragen (höchstens alle 30 s, mit [force] sofort) → `{results}`. */
    private suspend fun netPollResults(messageId: String, force: Boolean): JsonObject {
        val m = repo.getMessage(messageId) ?: fail(R.string.desktop_error_message_not_found)
        val conv = repo.getConversation(m.conversationId) ?: fail(R.string.desktop_error_message_not_found)
        val net = repo.networks
        val result = if (net != null && net.hasPollResults(conv)) net.fetchPollResults(conv, m.id, force) else null
        return obj("results" to result?.let { DesktopNetPolls.results(it) })
    }

    private suspend fun reactors(messageId: String): JsonObject {
        val m = repo.getMessage(messageId) ?: fail(R.string.desktop_error_message_not_found)
        val all = repo.reactions(m.conversationId).first().filter { it.messageId == messageId }.sortedBy { it.at }
        // Ankündigungsgruppe (data.Tallies): Reaktionen der anderen kommen nur als Zähler – je Emoji ein Eintrag „N weitere
        // Mitglieder“ mit others (ältere Computer zeigen den Namen samt Emoji, neuere ohne Profilbild).
        val (others, named) = all.partition { Tallies.isSynthetic(it.reactorKey) }
        val list = named.map { r ->
            obj(
                "key" to r.reactorKey,
                "name" to repo.displayName(r.reactorKey),
                "emoji" to r.emoji,
                "mine" to repo.identities.isMine(r.reactorKey),
                "image" to DesktopCustomEmojis.reactionImage(r.emojiImage),
            )
        } + others.groupBy { it.emoji }.map { (emoji, rows) ->
            obj(
                "key" to Tallies.PREFIX + emoji,
                "name" to Strings.plural(R.plurals.chat_reactions_others, rows.size, rows.size),
                "emoji" to emoji,
                "mine" to false,
                "others" to rows.size,
            )
        }
        return obj("reactions" to JsonArray(list))
    }

    // ---------------------------------------------------------------- Chats

    /** Tipp- bzw. Aufnahme-Signal wie in der App: nie als Pseudonym und nur, wenn eingeschaltet. */
    private suspend fun typing(chat: String, typing: Boolean, recording: Boolean): JsonObject {
        val conv = repo.getConversation(chat) ?: fail(R.string.desktop_error_chat_not_found)
        if (conv.selfKey != null || !settings.settings.value.typingIndicators) return obj()
        // Netz-Chat: als NET_SIGNAL an die Bridge.
        if (conv.type == ConversationType.NETWORK) {
            repo.networks?.sendTyping(conv, typing, recording)
            return obj()
        }
        val group = conv.type == ConversationType.GROUP
        val recipients = if (group) {
            repo.members(conv.id).map { it.memberKey }.filter { !repo.identities.isMine(it) }
        } else {
            listOfNotNull(conv.peerKey)
        }
        if (recipients.isNotEmpty()) engine.sendTyping(recipients, conv.id.takeIf { group }, typing, recording)
        return obj()
    }

    private suspend fun chatSet(request: JsonObject): JsonObject {
        val chat = chatOf(request)
        request.bool("pinned")?.let { repo.setPinned(chat, it) }
        request.bool("muted")?.let { repo.setMuted(chat, it) }
        request.bool("favorite")?.let { repo.setFavorite(chat, it) }
        request.bool("archived")?.let { repo.setArchived(chat, it) }
        request.long("disappearing")?.let {
            if (it !in ChatRepository.TIMER_OPTIONS) fail(R.string.desktop_error_not_allowed)
            repo.setDisappearing(chat, it)
        }
        return obj()
    }

    /** Als ungelesen bzw. gelesen markieren (Stufe 14); gelesen: Die Benachrichtigung auf dem Handy verschwindet. */
    private suspend fun markUnread(request: JsonObject): JsonObject {
        val conv = repo.getConversation(chatOf(request)) ?: fail(R.string.desktop_error_chat_not_found)
        if (!DesktopChatActions.canMarkUnread(conv.type)) fail(R.string.desktop_error_chat_not_allowed)
        val unread = request.bool("unread") != false
        val ok = repo.setMarkedUnread(conv.id, unread)
        if (!unread) notifier.cancelConversation(conv.id)
        if (!ok) fail(R.string.desktop_error_net_setting)
        return obj()
    }

    /** Netz-Chat im Netz archivieren bzw. zurückholen (Stufe 14) – wie der Schalter in der Netz-Info der App. */
    private suspend fun netArchive(request: JsonObject): JsonObject {
        val conv = repo.getConversation(chatOf(request)) ?: fail(R.string.desktop_error_chat_not_found)
        if (!DesktopChatActions.canArchive(conv.type)) fail(R.string.desktop_error_chat_not_allowed)
        val networks = repo.networks ?: fail(R.string.desktop_error_net_setting)
        if (!networks.setChatArchived(conv, request.bool("archived") != false)) fail(R.string.desktop_error_net_setting)
        return obj()
    }

    private suspend fun chatInfo(session: Session, chat: String): JsonObject {
        val conv = repo.getConversation(chat) ?: fail(R.string.desktop_error_chat_not_found)
        if (conv.type == ConversationType.NETWORK) return netChatInfo(session, conv)
        if (conv.type == ConversationType.BROADCAST) {
            val members = repo.members(conv.id)
            val contacts = db.contacts().getMany(members.map { it.memberKey }).associateBy { it.key }
            return obj(
                "group" to false,
                "broadcast" to true,
                "title" to Broadcasts.title(conv.title, members.size),
                "name" to conv.title,
                "autoName" to Broadcasts.title(null, members.size),
                "max" to Broadcasts.MAX_RECIPIENTS,
                "recipients" to JsonArray(
                    members.map { mm ->
                        val c = contacts[mm.memberKey]
                        obj(
                            "key" to mm.memberKey,
                            "name" to (c?.displayName() ?: mm.name.ifBlank { ChatRepository.fallbackName(mm.memberKey) }),
                            "about" to c?.about,
                            "avatarId" to c?.avatarPath?.let(session::register),
                        )
                    }.sortedBy { (it["name"] as? JsonPrimitive)?.contentOrNull?.lowercase(Locale.ROOT) },
                ),
            )
        }
        if (conv.type == ConversationType.GROUP) {
            val members = repo.members(conv.id)
            val contacts = db.contacts().getMany(members.map { it.memberKey }).associateBy { it.key }
            val mentionable = mentionPeopleOf(conv)
            return obj(
                "group" to true,
                "title" to (conv.title ?: Strings.get(R.string.data_group)),
                // Ankündigungsgruppe ohne eigenes Bild: das der Community (wie in der Chatliste).
                "avatarId" to (conv.avatarPath ?: db.conversations().communityAvatar(conv.id))?.let(session::register),
                "bannerId" to conv.bannerPath?.let(session::register),
                "active" to conv.active,
                "admin" to repo.isAdmin(conv.id),
                // Stufe 59 (Format 4): Moderator – verwaltet normale Mitglieder; Admins ernennen Moderatoren (nur signierte Gruppen).
                "moderator" to repo.isModerator(conv.id),
                "canModerators" to (conv.active && repo.isAdmin(conv.id) && GroupStateCodec.isSignedId(conv.id)),
                // Stufe 59: Gesperrte (nur für Admins und Moderatoren – sie dürfen freigeben) für „Gesperrt (N)“ mit „Freigeben“.
                *(if (repo.canModerate(conv.id)) {
                    arrayOf("banned" to JsonArray(db.groups().bans(conv.id).map { b -> obj("key" to b.memberKey, "name" to b.name.ifBlank { ChatRepository.fallbackName(b.memberKey) }) }))
                } else {
                    emptyArray()
                }),
                "anonymous" to (conv.selfKey != null),
                "disappearing" to conv.disappearingMs,
                // Stufe 47: Beschreibung, Community der Gruppe und „nur Admins senden“ (MeshUp-Communitys).
                *meshGroupInfoFields(conv),
                "members" to JsonArray(
                    members.map { mm ->
                        val c = contacts[mm.memberKey]
                        obj(
                            "key" to mm.memberKey,
                            "name" to (c?.alias?.takeIf { it.isNotBlank() } ?: c?.name?.takeIf { it.isNotBlank() } ?: mm.name),
                            "about" to c?.about,
                            "admin" to mm.admin,
                            "moderator" to (mm.moderator && !mm.admin),
                            "anonymous" to mm.anonymous,
                            "me" to repo.identities.isMine(mm.memberKey),
                            "avatarId" to c?.avatarPath?.let(session::register),
                            // Stufe 21: für die Vorschläge nach „@“.
                            *DesktopMentions.memberFields(mentionable[mm.memberKey]),
                            // Stufe 31: Klick auf das Mitglied bietet „Kontaktanfrage senden“ an.
                            "request" to DesktopContactRequest.offer(conv, mm, c, repo.identities.isMine(mm.memberKey)),
                        )
                    },
                ),
            )
        }
        return contactInfo(session, conv.peerKey ?: fail(R.string.desktop_error_contact_missing), conv)
    }

    /**
     * Info zum MeshUp-Kontakt [key] wie in der Kontaktinfo der App – für den Einzelchat [dm] (null = es gibt keinen, etwa bei
     * einem Gruppenmitglied, Stufe 26). [fallbackName]: so heißt die Person, wenn ich sie nicht als Kontakt kenne.
     */
    private suspend fun contactInfo(session: Session, key: String, dm: ConversationEntity?, fallbackName: String? = null): JsonObject {
        val c = repo.getContact(key)
        // Ohne gesperrte Gruppen ([DesktopChatLocks]) – Name und Bild stünden sonst unter „Gemeinsame Gruppen“.
        val groups = repo.commonGroups(key).first().filter { !it.locked }
        return obj(
            "group" to false,
            "key" to key,
            "shortId" to shortIdOf(key.hexToBytes()),
            "name" to (c?.name?.takeIf { it.isNotBlank() } ?: fallbackName),
            "alias" to c?.alias,
            "about" to c?.about,
            "avatarId" to c?.avatarPath?.let(session::register),
            "bannerId" to c?.bannerPath?.let(session::register),
            "saved" to (c?.saved == true),
            "verified" to (c?.verified == true),
            "blocked" to (c?.blocked == true),
            "disappearing" to dm?.disappearingMs,
            "groups" to JsonArray(groups.map { g -> obj("id" to g.id, "title" to g.title, "avatarId" to g.avatarPath?.let(session::register)) }),
            "chat" to dm?.id,
        )
    }

    /**
     * Info zu einem Netz-Chat (Stufe 10): Name, Netz, Teilnehmer und die ehrliche Kennzeichnung – ohne Schlüssel, Kurzkennung
     * und Sicherheitsnummer (Plan „MeshUp-Bridges“ §7.5). Teilnehmer ohne neue Stufe auch mit ID (Farbe der Initialen) und Bild.
     */
    private suspend fun netChatInfo(session: Session, conv: ConversationEntity): JsonObject {
        val members = repo.members(conv.id)
        val label = repo.networks?.displayName(conv.network) ?: conv.network.orEmpty()
        val group = conv.peerKey == null
        val ext = conv.peerKey?.let { db.net().extContact(it) }
        val operator = eu.threedns.meshup.networks.Networks.operatorRes(conv.network)?.let { Strings.get(it) } ?: label
        // Wie beim Öffnen der Info in der App: Profilbild holen, Info laut Netz auffrischen (höchstens alle paar Stunden).
        ext?.let {
            repo.networks?.ensureAvatar(it)
            repo.networks?.refreshGhostInfo(it)
        }
        // Teilnehmer einer Netz-Gruppe: Bilder der Kontakte im Netz (bisher standen am Computer nur Initialen).
        val keys = members.map { it.memberKey }
        val pictures = if (group) NetAvatars.memberPictures(keys, repo.identities::isMine, settings.profile.value.avatarPath, netPeople(keys)) else emptyMap()
        val mentionable = mentionPeopleOf(conv)
        // Stufe 22: Mitgliederverwaltung (was ich darf, Gebannte); dazu die Zahl aller Mitglieder (gekürzte Liste).
        val memberFields = if (group) {
            val options = repo.networks?.memberOptions(conv) ?: eu.threedns.meshup.networks.NetMembers.Options.NONE
            val bans = db.groups().bans(conv.id)
            val bannedPeople = db.net().extContacts(bans.map { it.memberKey }).associateBy { it.id }
            val banned = bans.map { b ->
                val person = bannedPeople[b.memberKey]
                obj(
                    "key" to b.memberKey,
                    "name" to (b.name.takeIf { it.isNotBlank() } ?: person?.name?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.net_unknown_contact)),
                    "detail" to person?.let { repo.networks?.identifiersOf(it) }?.firstOrNull()?.removePrefix("tel:"),
                )
            }
            val invited = repo.networks?.invited?.value?.get(conv.id).orEmpty().map { obj("key" to it.key, "name" to it.name.ifBlank { Strings.get(R.string.net_unknown_contact) }) }
            DesktopNetMembers.infoFields(options, maxOf(conv.netMemberCount, members.size), banned, invited)
        } else {
            emptyArray()
        }
        val phones = ext?.let { repo.networks?.identifiersOf(it) }.orEmpty().filter { it.startsWith("tel:") }
            .map { n -> runCatching { android.telephony.PhoneNumberUtils.formatNumber(n.removePrefix("tel:"), Locale.getDefault().country) }.getOrNull() ?: n.removePrefix("tel:") }
        return obj(
            "avatarId" to (if (group) conv.avatarPath ?: db.conversations().communityAvatar(conv.id) else ext?.avatarPath)?.let(session::register),
            "business" to ext?.business?.takeIf { it.isNotBlank() },
            // Stufe 13: Online-Status wie im Kopf (leer = unbekannt, verborgen bzw. Austausch aus); Info-Text wie in der App.
            *netPresenceFields(ext, conv.network ?: ext?.network),
            "phones" to JsonArray(phones.map { JsonPrimitive(it) }),
            "group" to group,
            "network" to conv.network,
            "netLabel" to label,
            "netKind" to conv.netKind,
            "canCall" to DesktopNetCalls.canCallField(true, repo.networks?.canCall(conv) == true),
            "canVideo" to DesktopNetCalls.canCallField(true, repo.networks?.canVideoCall(conv) == true),
            "title" to (conv.title?.takeIf { it.isNotBlank() } ?: ext?.name ?: Strings.get(R.string.net_unknown_contact)),
            "identifiers" to JsonArray(ext?.let { repo.networks?.identifiersOf(it) }.orEmpty().map { JsonPrimitive(it.removePrefix("tel:")) }),
            "active" to conv.active,
            "disappearing" to conv.disappearingMs,
            "security" to Strings.get(eu.threedns.meshup.networks.Networks.securityTextRes(conv.network), label, operator),
            // Stufe 42: blockiert im Netz und was dazu geht (wie an der Chatliste, DesktopNetBlock).
            "netBlocked" to (if (group) null else conv.netBlocked),
            "netCaps" to netCapsJson(listOf(conv))[conv.id],
            // Stufe 46: Beschreibung, Community der Gruppe und – für Admins – „nur Admins senden“ bzw. „… die Info ändern“.
            *communityInfoFields(conv, group),
            *memberFields,
            "members" to JsonArray(
                members.map { mm ->
                    val mine = repo.identities.isMine(mm.memberKey)
                    obj(
                        "name" to (mm.name.takeIf { it.isNotBlank() } ?: repo.displayName(mm.memberKey)),
                        "admin" to mm.admin,
                        // Stufe 60: Moderator laut Bridge (Matrix, Stufe 50 bis unter 100) – „Moderator“ statt „Admin“.
                        *(if (mm.moderator) arrayOf("moderator" to true) else emptyArray()),
                        "me" to mine,
                        "key" to mm.memberKey,
                        "avatarId" to pictures[mm.memberKey]?.let(session::register),
                        // Stufe 21: für die Vorschläge nach „@“ (Name im Netz und Nummer).
                        *DesktopMentions.memberFields(mentionable[mm.memberKey]),
                    )
                },
            ),
        )
    }

    /**
     * Kontakte im Netz unter [keys] (Teilnehmer einer Netz-Gruppe, in der Reihenfolge der Liste) samt Bild. Fehlende Bilder der
     * ersten [MAX_INFO_AVATARS] holt das Handy und wartet höchstens [INFO_AVATAR_WAIT_MS] auf die, die gerade unterwegs sind
     * (Networks.ensureAvatar – nach einem Fehlschlag erst nach einer Pause wieder): Die Info ist eine einzelne Antwort – ein
     * später geholtes Bild sähe der Computer erst beim nächsten Öffnen.
     */
    private suspend fun netPeople(keys: List<String>): Map<String, ExtContactEntity> {
        val ids = keys.filter { NetIds.isExternal(it) }.distinct()
        if (ids.isEmpty()) return emptyMap()
        val found = ids.chunked(NetAvatars.QUERY_CHUNK).flatMap { db.net().extContacts(it) }.associateBy { it.id }
        val networks = repo.networks ?: return found
        val pending = ids.mapNotNull { found[it] }
            .filter { x -> NetAvatars.missing(x) { File(it).exists() } }
            .take(MAX_INFO_AVATARS)
            .filter { networks.ensureAvatar(it) }
            .map { it.id }
        if (pending.isEmpty()) return found
        val fresh = withTimeoutOrNull(INFO_AVATAR_WAIT_MS) {
            NetAvatars.observe(pending, db.net()::observeExtContactsIn).first { list -> list.none { it.avatar != null && it.avatarPath == null } }
        } ?: db.net().extContacts(pending)
        return found + fresh.associateBy { it.id }
    }

    /**
     * Bilder der Absender eingegangener Nachrichten in einer Gruppe bzw. Netz-Gruppe (Schlüssel → Pfad): MeshUp-Kontakte und
     * Kontakte im Netz. Fehlt einem Kontakt im Netz das Bild, holt das Handy es (die Liste kommt dann neu).
     */
    /**
     * Leser je gezeigter Nachricht einer Matrix-Gruppe (networks.NetReadMarks) als `readers` = `[{key, name, avatarId, at}]`,
     * zuletzt gelesen zuerst; leer in anderen Chats und mit eigenen Lesebestätigungen aus. Fehlt ein Bild, holt das Handy es
     * wie bei den Absendern – die Liste kommt dann neu.
     */
    private suspend fun readersOf(session: Session, chat: String, rows: List<MessageRow>): Map<String, JsonArray> {
        val shown = rows.mapTo(HashSet()) { it.message.id }
        val marks = repo.readMarks(chat).first().filter { it.messageId in shown }
        if (marks.isEmpty()) return emptyMap()
        val keys = marks.map { it.readerKey }.distinct()
        val ext = keys.chunked(NetAvatars.QUERY_CHUNK).flatMap { db.net().extContacts(it) }.associateBy { it.id }
        repo.networks?.let { networks -> ext.values.forEach { networks.ensureAvatar(it) } }
        val pictures = NetAvatars.senderPictures(keys, emptyMap(), ext)
        return marks.groupBy { it.messageId }.mapValues { (_, list) ->
            JsonArray(
                list.map { r ->
                    obj(
                        "key" to r.readerKey,
                        "name" to (r.name?.ifBlank { null } ?: ChatRepository.fallbackName(r.readerKey)),
                        "avatarId" to pictures[r.readerKey]?.let(session::register),
                        "at" to r.readAt,
                    )
                },
            )
        }
    }

    private suspend fun senderAvatarsOf(rows: List<MessageRow>): Map<String, String> {
        val keys = rows.filter { !it.message.outgoing }.map { it.message.senderKey }.distinct()
        if (keys.isEmpty()) return emptyMap()
        val (netKeys, meshKeys) = keys.partition { NetIds.isExternal(it) }
        val contacts = meshKeys.chunked(NetAvatars.QUERY_CHUNK).flatMap { db.contacts().getMany(it) }.associate { it.key to it.avatarPath }
        val ext = netKeys.chunked(NetAvatars.QUERY_CHUNK).flatMap { db.net().extContacts(it) }.associateBy { it.id }
        // Networks.ensureAvatar holt nur fehlende Bilder, jedes nur einmal gleichzeitig, nach einem Fehlschlag erst später.
        repo.networks?.let { networks -> ext.values.forEach { networks.ensureAvatar(it) } }
        return NetAvatars.senderPictures(keys, contacts, ext)
    }

    private suspend fun contactsJson(session: Session): JsonObject {
        // Nur MeshUp-Kontakte (Schlüssel); Kontakte in anderen Netzen haben keinen Schlüssel und keine Kurzkennung.
        val list = repo.savedContacts().first().filter { eu.threedns.meshup.networks.NetIds.isKey(it.key) }.map { c ->
            obj(
                "key" to c.key,
                "name" to (c.alias?.takeIf { it.isNotBlank() } ?: c.name.ifBlank { ChatRepository.fallbackName(c.key) }),
                "about" to c.about,
                "avatarId" to c.avatarPath?.let(session::register),
                "shortId" to shortIdOf(c.key.hexToBytes()),
                "verified" to c.verified,
                "blocked" to c.blocked,
            )
        }
        return obj("contacts" to JsonArray(list))
    }

    private suspend fun groupAction(request: JsonObject): JsonObject {
        val chat = chatOf(request)
        when (request.str("action")) {
            "rename" -> repo.renameGroup(chat, request.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: fail(R.string.desktop_error_no_text))
            // Ankündigungsgruppe einer MeshUp-Community: Einladungen statt direkt hinzufügen (data.CommunityInvites).
            "add" -> request.array("keys").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.let { keys ->
                repo.communities?.invites?.addOrInvite(chat, keys) ?: repo.addMembers(chat, keys)
            }
            "remove" -> repo.removeMember(chat, keyOf(request))
            // Stufe 59: entfernen und sperren bzw. freigeben – Admins und Moderatoren (ChatRepository prüft, bei Moderatoren als
            // Moderations-Aktion, nur an normalen Mitgliedern).
            "ban" -> {
                if (!repo.canModerate(chat)) fail(R.string.desktop_error_not_allowed)
                repo.banMember(chat, keyOf(request))
            }
            "unban" -> {
                if (!repo.canModerate(chat)) fail(R.string.desktop_error_not_allowed)
                repo.unbanMember(chat, keyOf(request))
            }
            "admin" -> repo.setAdmin(chat, keyOf(request), request.bool("admin") == true)
            // Stufe 59: Moderator ernennen bzw. absetzen (nur Admins; ChatRepository prüft).
            "moderator" -> repo.setModerator(chat, keyOf(request), request.bool("moderator") == true)
            // Ankündigungsgruppe einer MeshUp-Community: wie „Community verlassen“ (als letzter Admin vorher ein Nachfolger).
            "leave" -> repo.communities?.communityOfAnnouncement(chat)?.let { repo.communities?.leave(it, alsoGroups = false) } ?: repo.leaveGroup(chat)
            else -> fail(R.string.desktop_error_unknown_request)
        }
        return obj()
    }

    /** Broadcast-Listen vom Computer: anlegen, umbenennen, Empfänger ändern, löschen (die Einzelchats bleiben). */
    private suspend fun broadcastAction(request: JsonObject): JsonObject {
        val keys = { request.array("keys").mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }
        when (request.str("action")) {
            "create" -> return obj("chat" to (repo.createBroadcast(keys(), request.str("name")) ?: fail(R.string.bc_error_no_recipients)))
            "rename" -> repo.renameBroadcast(broadcastOf(request), request.str("name").orEmpty())
            "add" -> repo.addBroadcastRecipients(broadcastOf(request), keys())
            "remove" -> repo.removeBroadcastRecipient(broadcastOf(request), keyOf(request))
            "delete" -> repo.deleteChat(broadcastOf(request))
            else -> fail(R.string.desktop_error_unknown_request)
        }
        return obj()
    }

    private suspend fun broadcastOf(request: JsonObject): String {
        val chat = chatOf(request)
        if (repo.getConversation(chat)?.type != ConversationType.BROADCAST) fail(R.string.desktop_error_chat_not_found)
        return chat
    }

    private suspend fun search(request: JsonObject): JsonObject {
        val query = request.str("query")?.trim().orEmpty()
        val chat = request.str("chat")
        if (query.length < MIN_QUERY) return obj("hits" to JsonArray(emptyList()), "ids" to JsonArray(emptyList()))
        if (chat != null) {
            val ids = repo.search(chat, query)
            // Stufe 36: Treffer in Threads – je ID die Wurzel (`threads`), der Computer springt dann in den Thread.
            val inThreads = ids.chunked(MAX_SQL_IDS).flatMap { db.messages().getMany(it) }.filter { it.threadRootId != null }
            val threads = JsonObject(inThreads.associate { it.id to JsonPrimitive(it.threadRootId) })
            return obj("ids" to JsonArray(ids.map { JsonPrimitive(it) }), "threads" to threads)
        }
        // Stufe 57: nur in Chats einer Community („Nachrichten in Communitys“ der Übersicht).
        val found = if (request.bool("communities") == true) repo.searchCommunityMessages(query) else repo.searchAll(query).first()
        val hits = found.take(MAX_HITS).map { h ->
            val group = h.type == ConversationType.GROUP
            obj(
                "id" to h.id,
                "chat" to h.conversationId,
                "text" to Cards.searchText(h.kind, h.text),
                "time" to h.timestamp,
                "outgoing" to h.outgoing,
                "group" to group,
                "title" to when {
                    group -> h.title
                    h.type == ConversationType.BROADCAST -> Broadcasts.title(h.title, h.memberCount)
                    else -> h.peerAlias?.takeIf { it.isNotBlank() } ?: h.peerName
                },
            ).withThread(h.thread)
        }
        return obj("hits" to JsonArray(hits))
    }

    // ---------------------------------------------------------------- Dateien

    private suspend fun fileOf(request: JsonObject): String {
        request.str("message")?.let { id ->
            val m = repo.getMessage(id) ?: fail(R.string.desktop_error_file_missing)
            if (ChatRepository.isViewOnce(m)) fail(R.string.vo_desktop_phone_only)
            return m.fileId ?: fail(R.string.desktop_error_file_missing)
        }
        request.str("story")?.let { id -> return stories.get(id)?.fileId ?: fail(R.string.desktop_error_file_missing) }
        // Stufe 62: Video eines Beitrags im Feed (`feed: "<author>/<id>"`, DesktopFeeds.fileRef).
        request.str("feed")?.let { value ->
            val ref = DesktopFeeds.fileRef(value) ?: fail(R.string.desktop_error_file_missing)
            val row = feeds?.resolve(ref.author, ref.id) ?: fail(R.string.desktop_error_file_missing)
            // Stufe 65: mit `photo` eins der Fotos in hoher Qualität (FeedPostEntity.photoFiles) statt des Videos bzw. GIFs.
            if (DesktopFeeds.photoAsked(request)) {
                val index = DesktopFeeds.photoIndex(request) ?: fail(R.string.desktop_error_file_missing)
                return DesktopFeeds.photoFileId(row, index) ?: fail(R.string.desktop_error_file_missing)
            }
            return row.fileId ?: fail(R.string.desktop_error_file_missing)
        }
        fail(R.string.desktop_error_message_missing)
    }

    private suspend fun fileInfo(request: JsonObject): JsonObject {
        if (request.containsKey(DesktopStoryTools.MUSIC)) return musicInfo(request)
        val f = db.files().get(fileOf(request)) ?: fail(R.string.desktop_error_file_missing)
        return obj(
            "name" to f.name,
            "mime" to f.mime,
            "size" to f.size,
            "chunkSize" to f.chunkSize,
            "chunks" to f.chunkCount,
            "have" to f.haveCount,
            "complete" to f.complete,
            "wanted" to f.wanted,
        )
    }

    private suspend fun fileChunk(request: JsonObject): JsonObject {
        if (request.containsKey(DesktopStoryTools.MUSIC)) return musicChunk(request)
        val fileId = fileOf(request)
        val index = request.int("index") ?: 0
        val bytes = withContext(Dispatchers.IO) {
            // Spielt der Computer ein Video ab, das hier selbst noch lädt (wait): Block vorziehen und kurz auf ihn warten.
            if (request.bool("wait") == true && transfers.size(fileId) > 0) {
                transfers.setPlayhead(fileId, index.toLong() * transfers.chunkSize(fileId))
                val until = System.currentTimeMillis() + CHUNK_WAIT_MS
                while (!transfers.awaitChunk(fileId, index, CHUNK_WAIT_STEP_MS) && System.currentTimeMillis() < until) {
                    // weiter warten, bis der Block da ist oder die Zeit um ist
                }
            }
            transfers.readPlain(fileId, index)
        } ?: fail(R.string.desktop_error_file_incomplete)
        return obj("index" to index, "data" to b64(bytes))
    }

    // ---------------------------------------------------------------- Status

    private suspend fun storiesJson(session: Session): JsonObject {
        val now = System.currentTimeMillis()
        val myKey = stories.myKey
        val saved = repo.savedContacts().first().filter { !it.blocked }.associateBy { it.key }
        val views = stories.observeOwnViews().first().groupBy { it.storyId }
        val myLikes = stories.observeMyLikes().first()
        val muted = settings.settings.value.storyMuted
        // Wie in der App: gespeicherte Kontakte und (P6) Kontakte in anderen Netzen über eine Bridge.
        val byAuthor = stories.observeAll().first()
            .filter { it.expiresAt > now && (it.authorKey == myKey || StoryLists.visibleAuthor(it.authorKey, saved.keys)) }
            .groupBy { it.authorKey }
        val ext = db.net().extContacts(byAuthor.keys.filter { NetIds.isExternal(it) }).associateBy { it.id }
        val net = repo.networks
        val profile = settings.profile.value
        // Eigene, im Netz gepostet (status.own), bei zwei eigenen Logins des Netzes: über welche Nummer (Status-Chat je Login).
        val accounts = byAuthor[myKey].orEmpty().filter { it.network != null }.mapNotNull { it.netChatId }.distinct()
            .associateWith { net?.loginLabel(it) }
        val authors = byAuthor.entries
            .sortedWith(compareByDescending<Map.Entry<String, List<StoryEntity>>> { it.key == myKey }.thenByDescending { e -> e.value.maxOf { it.createdAt } })
            .map { (key, list) ->
                val mine = key == myKey
                val c = saved[key]
                val x = ext[key]
                val network = list.firstNotNullOfOrNull { it.network }
                obj(
                    "key" to key,
                    "mine" to mine,
                    "name" to when {
                        mine -> profile.name
                        x != null || NetIds.isExternal(key) -> repo.displayName(key)
                        else -> c?.alias?.takeIf { it.isNotBlank() } ?: c?.name?.ifBlank { null } ?: ChatRepository.fallbackName(key)
                    },
                    "avatarId" to (if (mine) profile.avatarPath else c?.avatarPath ?: x?.avatarPath)?.let(session::register),
                    // Kontakt in einem anderen Netz (P6): Plakette „über …“ (ältere Computer überlesen es).
                    "network" to network,
                    "netLabel" to network?.let { net?.displayName(it) },
                    "unseen" to list.any { !it.viewed },
                    // Stummgeschaltet: am Computer wie am Handy eingeklappt ganz unten (ältere Computer überlesen es).
                    "muted" to (!mine && key in muted),
                    "stories" to JsonArray(
                        list.sortedBy { it.createdAt }.map { s ->
                            if (!mine) return@map storyJson(s, session, liked = s.id in myLikes, netLabel = s.network?.let { net?.displayName(it) })
                            val seenBy = views[s.id].orEmpty()
                            // Eigener, im Netz gepostet (status.own): network und netLabel wie bei Kontakten dort.
                            storyJson(
                                s, session, views = seenBy.size, likes = seenBy.count { it.liked }, netLabel = s.network?.let { net?.displayName(it) },
                                netAccount = s.network?.let { accounts[s.netChatId] },
                            )
                        },
                    ),
                )
            }
        // Eigene Status auch ins Netz einer Bridge (P6): Name des Netzes und ob der Schalter vorbelegt ist.
        val target = net?.statusTargets?.value?.firstOrNull()
        return obj(
            "authors" to JsonArray(authors),
            "netStatus" to target?.let { obj("label" to it.displayName, "default" to settings.settings.value.netStatusDefault) },
        )
    }

    /**
     * Eigene Status mit Zahl der Aufrufe und Likes ([views], [likes]), fremde mit dem eigenen Like ([liked]); Status aus einem
     * anderen Netz (P6) mit [netLabel] und ohne Likes; eigene, im Netz gepostet, bei zwei eigenen Logins mit [netAccount].
     * Mit Linkvorschau `link` = {url, title, description, imageId} – das Bild holt der Computer wie Profilbilder per „avatar“.
     */
    private fun storyJson(
        s: StoryEntity,
        session: Session,
        views: Int? = null,
        likes: Int? = null,
        liked: Boolean = false,
        netLabel: String? = null,
        netAccount: String? = null,
    ): JsonObject = obj(
        "id" to s.id,
        "kind" to s.kind,
        "text" to s.text,
        "background" to String.format(Locale.ROOT, "#%06X", s.background and 0xFFFFFF),
        "font" to s.font,
        // Textstatus: Schriftgröße relativ zur automatischen (1 = automatisch); ältere Computer überlesen es.
        "textScale" to s.textScale,
        "w" to s.width,
        "h" to s.height,
        "ms" to s.durationMs,
        "created" to s.createdAt,
        "expires" to s.expiresAt,
        "viewed" to s.viewed,
        "views" to views,
        "likes" to likes,
        "liked" to liked,
        "hasMedia" to (s.mediaPath != null),
        "video" to (s.kind == eu.threedns.meshup.data.db.StoryKind.VIDEO && s.fileId != null),
        "network" to s.network,
        "netLabel" to netLabel,
        "canLike" to (s.network == null),
        // Eigener Status, der auch ins Netz einer Bridge ging (P6) – bzw. dort gepostet wurde (status.own, dann mit network).
        "alsoNet" to (s.netChatId != null),
        // Dort gepostet bei zwei eigenen Logins des Netzes: über welche Nummer („…2414“); ältere Computer überlesen es.
        "netAccount" to netAccount,
        // Der Verfasser erlaubt Speichern und Weiterleiten nicht (bei fremden kein Speichern) – ältere Computer überlesen es.
        "noSave" to s.noSave,
        // Linkvorschau (vom Verfasser) – ältere Computer überlesen es und zeigen nur den Text.
        "link" to s.linkUrl?.let {
            obj("url" to it, "title" to s.linkTitle, "description" to s.linkDescription, "imageId" to s.linkImagePath?.let(session::register))
        },
    )

    private suspend fun storyOf(request: JsonObject): StoryEntity =
        stories.get(request.str("story") ?: fail(R.string.desktop_error_story_not_found)) ?: fail(R.string.desktop_error_story_not_found)

    /**
     * Stufe 20 ([DesktopStories.CHAT]): Chat mit dem Verfasser eines fremden Status – derselbe Weg wie Kopfzeile bzw.
     * „Chat öffnen“ im Betrachter der App (ChatRepository.chatForStory): MeshUp-Kontakte bekommen ihren Einzelchat (bei
     * Bedarf angelegt), Kontakte in einem anderen Netz den Einzelchat dort (über die Bridge, höchstens
     * [DesktopStories.CHAT_TIMEOUT_MS]). Eigene Status: NOT_ALLOWED; kein Chat möglich: START_FAILED.
     */
    private suspend fun storyChat(request: JsonObject): JsonObject {
        val story = storyOf(request)
        request.str("viewer")?.let { return viewerChat(story, it) }
        if (story.authorKey == stories.myKey) fail(R.string.desktop_error_not_allowed)
        val chat = try {
            withTimeoutOrNull(DesktopStories.CHAT_TIMEOUT_MS) { repo.chatForStory(story.authorKey, story.id) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Chat zum Status nicht gefunden bzw. angelegt", e)
            null
        }
        return obj("chat" to (chat ?: fail(R.string.desktop_error_start_failed)))
    }

    /**
     * Stufe 33 ([DesktopStories.VIEWER_CHAT_API]): „Gesehen von“ am eigenen Status – Chat mit dem Betrachter [viewer] wie in der
     * App (ChatRepository.chatForViewer): MeshUp-Kontakte bekommen ihren Einzelchat, Betrachter aus einem anderen Netz den dort
     * (über die Bridge, höchstens [DesktopStories.CHAT_TIMEOUT_MS]). Kein eigener Status: NOT_ALLOWED; kein Chat möglich (auch
     * kein Betrachter dieses Status): START_FAILED.
     */
    private suspend fun viewerChat(story: StoryEntity, viewer: String): JsonObject {
        if (story.authorKey != stories.myKey) fail(R.string.desktop_error_not_allowed)
        val chat = try {
            withTimeoutOrNull(DesktopStories.CHAT_TIMEOUT_MS) { repo.chatForViewer(story.id, viewer) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Chat zum Betrachter nicht gefunden bzw. angelegt", e)
            null
        }
        return obj("chat" to (chat ?: fail(R.string.desktop_error_start_failed)))
    }

    /**
     * Stufe 21 ([DesktopMentions.CHAT]): Einzelchat mit einem in Chat [chat] erwähnten Mitglied – wie das Antippen einer
     * Erwähnung in der App (dort die Kontakt-Info): MeshUp-Mitglieder bekommen ihren Einzelchat (bei Bedarf angelegt), Kontakte
     * im Netz den dort (über die Bridge, höchstens [DesktopStories.CHAT_TIMEOUT_MS]). Nicht für mich, „alle“ und anonyme
     * Mitglieder – ihr Schlüssel ist ein Pseudonym und wird nie zum Kontakt (NOT_ALLOWED); kein Chat möglich: START_FAILED.
     */
    private suspend fun mentionChat(request: JsonObject): JsonObject {
        val conv = repo.getConversation(chatOf(request)) ?: fail(R.string.desktop_error_chat_not_found)
        val id = request.str("member") ?: fail(R.string.desktop_error_bad_request)
        val person = mentionPeopleOf(conv)[id]?.takeIf { it.openable && !it.me } ?: fail(R.string.desktop_error_not_allowed)
        val chat = try {
            withTimeoutOrNull(DesktopStories.CHAT_TIMEOUT_MS) {
                if (NetIds.isExternal(person.id)) repo.networks?.directChatWith(person.id) else repo.startChat(person.id)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Chat zur Erwähnung nicht gefunden bzw. angelegt", e)
            null
        }
        return obj("chat" to (chat ?: fail(R.string.desktop_error_start_failed)))
    }

    /**
     * Stufe 26 ([DesktopMemberInfo]): Info zum Mitglied `member` der Gruppe bzw. Netz-Gruppe `chat` wie „Info anzeigen“ in der
     * App – ohne einen Chat anzulegen. Wer darf, regelt dieselbe Liste wie die Erwähnungen (nicht ich, nicht anonym).
     */
    private suspend fun memberInfo(session: Session, request: JsonObject): JsonObject {
        val conv = repo.getConversation(chatOf(request)) ?: fail(R.string.desktop_error_chat_not_found)
        val id = request.str("member") ?: fail(R.string.desktop_error_bad_request)
        val person = mentionPeopleOf(conv)[id]
        // Große Netz-Gruppen: der Absender aus dem Verlauf fehlt oft in der gekürzten Mitgliederliste.
        val netSender = !DesktopMemberInfo.allowed(person) && NetIds.isExternal(id) &&
            DesktopMemberInfo.allowedNetSender(conv, id, db.net().extContact(id)?.bridgeKey, repo.identities.isMine(id))
        if (!DesktopMemberInfo.allowed(person) && !netSender) fail(R.string.desktop_error_not_allowed)
        if (NetIds.isExternal(id)) return netMemberInfo(session, id)
        if (!NetIds.isKey(id)) fail(R.string.desktop_error_not_allowed)
        val info = contactInfo(session, id, repo.getConversation(id), fallbackName = person?.label?.takeIf { it.isNotBlank() })
        // Stufe 31: „Kontaktanfrage senden“ auch in der Info (DesktopContactRequest).
        val member = repo.members(conv.id).firstOrNull { it.memberKey == id }
        val request = member != null && DesktopContactRequest.offer(conv, member, repo.getContact(id), repo.identities.isMine(id))
        return JsonObject(info + ("request" to JsonPrimitive(request)))
    }

    /**
     * Stufe 31 ([DesktopContactRequest]): Kontaktanfrage an das Mitglied `member` der Gruppe `chat` wie „Kontaktanfrage senden“
     * in der App – als Kontakt speichern und vorstellen, mit der Gruppe als Herkunft. Regeln in data.ContactRequests.
     */
    private suspend fun contactRequest(request: JsonObject): JsonObject {
        val conv = repo.getConversation(chatOf(request)) ?: fail(R.string.desktop_error_chat_not_found)
        val key = request.str("member") ?: fail(R.string.desktop_error_bad_request)
        val member = repo.members(conv.id).firstOrNull { it.memberKey == key }
        val contact = repo.getContact(key)
        when (DesktopContactRequest.outcome(conv, member, contact, repo.identities.isMine(key))) {
            DesktopContactRequest.Outcome.NOT_ALLOWED -> fail(R.string.desktop_error_not_allowed)
            DesktopContactRequest.Outcome.SAVED -> return obj("sent" to false)
            DesktopContactRequest.Outcome.SEND -> Unit
        }
        val name = contact?.name?.takeIf { it.isNotBlank() } ?: member?.name.orEmpty()
        repo.addContact(key, name, verified = false, viaGroup = ContactRequests.viaGroup(conv))
        return obj("sent" to true)
    }

    /** Ein Kontakt im Netz als Mitglied einer Netz-Gruppe – wie netChatInfo seines Einzelchats, auch ohne den. */
    private suspend fun netMemberInfo(session: Session, id: String): JsonObject {
        val ext = db.net().extContact(id) ?: fail(R.string.desktop_error_contact_missing)
        val networks = repo.networks
        // Wie beim Öffnen der Info in der App: Profilbild holen, Info laut Netz auffrischen (höchstens alle paar Stunden).
        networks?.ensureAvatar(ext)
        networks?.refreshGhostInfo(ext)
        val dm = db.net().chatWith(id)?.takeIf { it.netKind == null || it.netKind == eu.threedns.meshup.networks.Networks.KIND_DM }
        val label = networks?.displayName(ext.network) ?: ext.network
        val identifiers = networks?.identifiersOf(ext).orEmpty()
        val phones = identifiers.filter { it.startsWith("tel:") }
            .map { n -> runCatching { android.telephony.PhoneNumberUtils.formatNumber(n.removePrefix("tel:"), Locale.getDefault().country) }.getOrNull() ?: n.removePrefix("tel:") }
        return obj(
            "group" to false,
            "network" to ext.network,
            "netLabel" to label,
            "title" to (ext.name?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.net_unknown_contact)),
            "avatarId" to ext.avatarPath?.let(session::register),
            "business" to ext.business?.takeIf { it.isNotBlank() },
            *netPresenceFields(ext, ext.network),
            "phones" to JsonArray(phones.map { JsonPrimitive(it) }),
            "identifiers" to JsonArray(identifiers.map { JsonPrimitive(it.removePrefix("tel:")) }),
            "chat" to dm?.id,
        )
    }

    /**
     * Stufe 22 ([DesktopNetMembers.MEMBER]): Mitglied einer Netz-Gruppe entfernen, bannen, entbannen bzw. einladen – derselbe
     * Weg wie in der Netz-Info der App (Networks.memberAction). Nur, was ich dort auch angeboten bekäme (NOT_ALLOWED);
     * dauert es länger als [DesktopNetMembers.WAIT_MS], läuft es weiter und die Antwort sagt `pending`.
     */
    private suspend fun netMember(request: JsonObject): JsonObject {
        val conv = repo.getConversation(chatOf(request))?.takeIf { it.type == ConversationType.NETWORK } ?: fail(R.string.desktop_error_chat_not_found)
        val networks = repo.networks ?: fail(R.string.desktop_error_chat_not_allowed)
        val action = DesktopNetMembers.action(request) ?: fail(R.string.desktop_error_bad_request)
        val options = networks.memberOptions(conv)
        val member = request.str("member")?.takeIf { NetIds.isExternal(it) }
        // An einem Eingeladenen heißt „kick“: Einladung zurückziehen.
        val invited = member != null && networks.invited.value[conv.id].orEmpty().any { it.key == member }
        if (!DesktopNetMembers.allowed(options, action, invited)) fail(R.string.desktop_error_not_allowed)
        val identifier = DesktopNetMembers.identifier(request)
        val reason = request.str("reason")?.takeIf { options.reason }
        // Ein Mitglied (x:-ID) – oder zum Einladen eine Nummer bzw. Kennung.
        val byIdentifier = member == null && action == eu.threedns.meshup.networks.NetMembers.INVITE && identifier != null
        if (member == null && !byIdentifier) fail(R.string.desktop_error_bad_request)
        val result = withTimeoutOrNull(DesktopNetMembers.WAIT_MS) {
            if (member != null) networks.memberAction(conv, member, action, reason) else networks.inviteByIdentifier(conv, identifier!!)
        } ?: return obj("pending" to true)
        result.onFailure {
            throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_member_failed), it.message?.takeIf { m -> m.isNotBlank() } ?: Strings.get(R.string.desktop_error_member_failed))
        }
        return obj()
    }

    /**
     * Stufe 22 ([DesktopNetMembers.CANDIDATES]): wen man in die Netz-Gruppe hinzufügen kann (Kontakte des Netzes ohne
     * Mitglieder und Gebannte, wie „Mitglieder hinzufügen“ in der App) und ob per Telefonnummer bzw. Kennung.
     */
    private suspend fun netMemberCandidates(session: Session, request: JsonObject): JsonObject {
        val conv = repo.getConversation(chatOf(request))?.takeIf { it.type == ConversationType.NETWORK } ?: fail(R.string.desktop_error_chat_not_found)
        val networks = repo.networks ?: fail(R.string.desktop_error_chat_not_allowed)
        if (!networks.memberOptions(conv).invite) fail(R.string.desktop_error_not_allowed)
        val bridgeKey = conv.bridgeKey ?: fail(R.string.desktop_error_chat_not_allowed)
        val network = conv.network.orEmpty()
        val contacts = withTimeoutOrNull(DesktopNetMembers.WAIT_MS) { networks.contacts(bridgeKey, network) }
            ?: Result.failure(IllegalStateException(Strings.get(R.string.net_error_bridge_silent, networks.displayName(network))))
        val list = contacts.getOrElse {
            throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_member_failed), it.message?.takeIf { m -> m.isNotBlank() } ?: Strings.get(R.string.desktop_error_member_failed))
        }
        val taken = (repo.members(conv.id).map { it.memberKey } + db.groups().bans(conv.id).map { it.memberKey }).toSet()
        val candidates = networks.memberCandidates(conv, list, taken)
        val people = db.net().observeExtContacts(bridgeKey).first()
        val pictures = people.associateBy { it.id }
        val bridge = db.net().bridge(bridgeKey)
        return obj(
            "contacts" to JsonArray(
                candidates.map { c ->
                    obj(
                        "key" to c.id,
                        "name" to c.name,
                        "about" to (c.identifiers.firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:") ?: c.identifiers.firstOrNull()),
                        "avatarId" to pictures[c.id]?.avatarPath?.let(session::register),
                    )
                },
            ),
            "phone" to (bridge != null && networks.phoneLookup(bridge, network, people)),
            // Nicht „id“: Das ist schon die Kennung der Antwort.
            "byId" to (bridge != null && networks.idLookup(bridge, network)),
            "idHint" to bridge?.let { networks.idHint(it, network) },
        )
    }

    // ---------------------------------------------------------------- Communitys (Stufe 46, DesktopCommunities)

    /** Felder für „chatInfo“ eines Netz-Chats: Beschreibung, Community der Gruppe, Gruppeneinstellungen (Stufe 46). */
    private suspend fun communityInfoFields(conv: ConversationEntity, group: Boolean): Array<Pair<String, Any?>> {
        val networks = repo.networks
        val parent = conv.parentId?.let { repo.getConversation(it) }?.takeIf { eu.threedns.meshup.networks.NetCommunity.isSpace(it) && !it.locked }
        // Nur, wo das Netz group_settings kann (caps.communityCmds, ohne Liste immer).
        val supported = networks?.canCommunity(conv.bridgeKey?.let { db.net().bridge(it) }, conv.network, eu.threedns.meshup.networks.NetCommunity.SETTINGS) == true
        return arrayOf(
            "topic" to conv.netTopic,
            "community" to parent?.let { obj("id" to it.id, "title" to it.title) },
            // canAnnounce: Die Ankündigungsgruppe ist immer „nur Admins“ (die Bridge lehnt es dort ab).
            "groupSettings" to (
                if (group && conv.netKind != eu.threedns.meshup.networks.NetCommunity.KIND_SPACE) {
                    obj("announce" to conv.netAnnounce, "locked" to conv.netLocked, "canChange" to (supported && conv.active && conv.netSelfAdmin), "canAnnounce" to !eu.threedns.meshup.networks.NetCommunity.isAnnouncement(conv))
                } else {
                    null
                }
                ),
        )
    }

    /**
     * Ein Community-Befehl, der auf die Bridge wartet (bis 60 s): läuft im Hintergrund weiter, wenn er länger als
     * [DesktopCommunities.WAIT_MS] braucht – dann `{pending: true}` (der neue Stand kommt mit „chats“), sonst [done] mit dem
     * Ergebnis.
     */
    private suspend fun <T> communityWait(work: suspend () -> Result<T>, done: (T) -> JsonObject): JsonObject {
        val job = scope.async { work() }
        val result = withTimeoutOrNull(DesktopCommunities.WAIT_MS) { job.await() } ?: return obj("pending" to true)
        return done(result.getOrElse { communityFailed(it) })
    }

    /** Fehlschlag eines Community-Befehls als Fehler für den Computer (mit der Meldung der Bridge). */
    private fun communityFailed(e: Throwable): Nothing =
        throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_net_setting), e.message?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.desktop_error_net_setting))

    /** Community der Anfrage (`chat`, App-ID eines Space einer gekoppelten Bridge). */
    private suspend fun spaceOf(request: JsonObject): ConversationEntity =
        db.net().spaces().firstOrNull { it.id == chatOf(request) && !it.locked } ?: fail(R.string.desktop_error_chat_not_found)

    /**
     * Stufe 46 ([DesktopCommunities.REQUEST]): Communitys wie im Reiter „Communitys“ der App – dieselben Wege über
     * networks.NetCommunities, verwalten nur als Admin der Community bzw. Gruppe und mit community.v1 der Bridge (NOT_ALLOWED).
     */
    private suspend fun community(session: Session, request: JsonObject): JsonObject {
        // Stufe 51: Einladungen annehmen bzw. ablehnen, eigene zurückziehen (DesktopCommunityInvites).
        communityInvites(session, request)?.let { return it }
        // Stufe 50: Mitglieder sehen und einladen – Netz- und MeshUp-Communitys.
        communityMembers(session, request)?.let { return it }
        // Stufe 47: MeshUp-Communitys ohne Bridge (data.MeshCommunities) – auch ohne gekoppelte Bridge.
        meshCommunity(session, request)?.let { return it }
        val networks = repo.networks ?: fail(R.string.desktop_error_chat_not_allowed)
        val communities = networks.communities
        suspend fun bridgeOf(c: ConversationEntity) = c.bridgeKey?.let { db.net().bridge(it) }
        suspend fun manageable(space: ConversationEntity) {
            if (!space.netSelfAdmin || !networks.supportsCommunities(bridgeOf(space), space.network)) fail(R.string.desktop_error_not_allowed)
        }
        return when (DesktopCommunities.action(request) ?: fail(R.string.desktop_error_bad_request)) {
            DesktopCommunities.NETWORKS -> {
                val targets = communities.targets(db.net().bridges(), db.net().observeLogins().first(), networks.networkNames.value)
                // Stufe 47: MeshUp zuerst (ohne Bridge).
                val mesh = if (DesktopCommunities.wantedMesh(session.remoteApiLevel) && repo.communities != null) listOf(meshTarget()) else emptyList()
                obj(
                    "networks" to JsonArray(
                        mesh + targets.map {
                            obj("bridge" to it.bridgeKey, "network" to it.network, "login" to it.login, "label" to it.label, "account" to it.account, "maxName" to eu.threedns.meshup.networks.NetCommunity.maxName(it.network))
                        },
                    ),
                )
            }
            DesktopCommunities.CREATE -> {
                val targets = communities.targets(db.net().bridges(), db.net().observeLogins().first(), networks.networkNames.value)
                val target = targets.firstOrNull { it.bridgeKey == request.str("bridge") && it.network == request.str("network") && (request.str("login") == null || it.login == request.str("login")) }
                    ?: fail(R.string.desktop_error_not_allowed)
                if (eu.threedns.meshup.networks.NetCommunity.cleanName(request.str("name"), target.network) == null) fail(R.string.desktop_error_name_empty)
                communityWait({ communities.create(target, request.str("name").orEmpty(), request.str("description")) }) { obj("chat" to it) }
            }
            DesktopCommunities.GROUPS -> {
                val space = spaceOf(request)
                if (!networks.supportsCommunities(bridgeOf(space), space.network)) return obj("groups" to JsonArray(emptyList()), "canJoin" to false)
                val groups = communities.groups(space).getOrElse { communityFailed(it) }
                // Stufe 53: Bilder nicht beigetretener Gruppen (Bridge-Link 1.29) – was in kurzer Zeit da ist, sonst beim nächsten Mal.
                val pictures = if (DesktopCommunities.wantedGaps(session.remoteApiLevel)) {
                    val wanted = groups.filter { !it.joined && it.avatar != null }
                    val found = java.util.concurrent.ConcurrentHashMap<String, String>()
                    kotlinx.coroutines.withTimeoutOrNull(DesktopCommunities.PICTURE_WAIT_MS) {
                        kotlinx.coroutines.coroutineScope {
                            wanted.forEach { g -> launch { communities.groupPicture(space, g)?.let { found[g.id] = it } } }
                        }
                    }
                    found
                } else {
                    emptyMap()
                }
                obj(
                    "groups" to JsonArray(
                        groups.map { g ->
                            obj("id" to g.id, "chat" to g.chatId, "name" to g.name, "defaultSub" to g.defaultSub, "joined" to g.joined, "avatarId" to pictures[g.id]?.let(session::register))
                        },
                    ),
                    "canJoin" to communities.canJoin(space),
                )
            }
            DesktopCommunities.JOIN -> {
                val space = spaceOf(request)
                if (!networks.supportsCommunities(bridgeOf(space), space.network)) fail(R.string.desktop_error_not_allowed)
                val remote = request.str("remote")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_bad_request)
                communityWait({ communities.join(space, eu.threedns.meshup.networks.NetCommunity.RemoteGroup(remote, null, request.str("name").orEmpty(), false, false)) }) { obj("chat" to it) }
            }
            DesktopCommunities.LINK, DesktopCommunities.UNLINK -> {
                val space = spaceOf(request)
                manageable(space)
                val group = request.str("group")?.let { repo.getConversation(it) }?.takeIf { it.type == ConversationType.NETWORK && !it.locked } ?: fail(R.string.desktop_error_chat_not_found)
                if (request.str("action") == DesktopCommunities.LINK) {
                    val chats = repo.chatList().first().map { it.conversation }
                    if (eu.threedns.meshup.networks.NetCommunity.linkable(space, chats).none { it.id == group.id }) fail(R.string.desktop_error_not_allowed)
                    communityWait({ communities.link(space, group) }) { obj() }
                } else {
                    if (group.parentId != space.id) fail(R.string.desktop_error_not_allowed)
                    communityWait({ communities.unlink(space, group) }) { obj() }
                }
            }
            DesktopCommunities.LINKABLE -> {
                val space = spaceOf(request)
                val chats = repo.chatList().first().map { it.conversation }
                val list = if (space.netSelfAdmin) eu.threedns.meshup.networks.NetCommunity.linkable(space, chats) else emptyList()
                obj("groups" to JsonArray(list.map { obj("id" to it.id, "title" to (it.title?.takeIf { t -> t.isNotBlank() } ?: Strings.get(R.string.data_group)), "avatarId" to it.avatarPath?.let(session::register)) }))
            }
            DesktopCommunities.CONTACTS -> {
                val space = spaceOf(request)
                // Stufe 50: auch zum Einladen – bei Matrix dürfen das oft alle (NetCommunity.inviteOffered).
                val inviting = DesktopCommunities.wantedMembers(session.remoteApiLevel) &&
                    eu.threedns.meshup.networks.NetCommunity.inviteOffered(space.network, space.netSelfAdmin) &&
                    communities.can(space, eu.threedns.meshup.networks.NetCommunity.INVITE)
                if (!inviting) manageable(space)
                val bridgeKey = space.bridgeKey ?: fail(R.string.desktop_error_chat_not_allowed)
                val network = space.network.orEmpty()
                val contacts = withTimeoutOrNull(DesktopNetMembers.WAIT_MS) { networks.contacts(bridgeKey, network) }
                    ?: Result.failure(IllegalStateException(Strings.get(R.string.net_error_bridge_silent, networks.displayName(network))))
                val list = contacts.getOrElse { communityFailed(it) }
                val pictures = db.net().observeExtContacts(bridgeKey).first().associateBy { it.id }
                obj(
                    "contacts" to JsonArray(
                        list.map { c ->
                            obj(
                                "key" to c.id,
                                "name" to c.name,
                                "about" to (c.identifiers.firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:") ?: c.identifiers.firstOrNull()),
                                "avatarId" to pictures[c.id]?.avatarPath?.let(session::register),
                            )
                        },
                    ),
                )
            }
            DesktopCommunities.CREATE_GROUP -> {
                val space = spaceOf(request)
                manageable(space)
                if (eu.threedns.meshup.networks.NetCommunity.cleanName(request.str("name"), space.network) == null) fail(R.string.desktop_error_name_empty)
                val members = DesktopCommunities.members(request) ?: fail(R.string.desktop_error_bad_request)
                val ghosts = members.mapNotNull { key -> db.net().extContact(key)?.remoteUserId?.takeIf { it.isNotBlank() } ?: NetIds.ghostIdOf(key) }
                if (ghosts.isEmpty()) fail(R.string.desktop_error_bad_request)
                communityWait({ communities.createGroup(space, request.str("name").orEmpty(), ghosts) }) { obj("chat" to it) }
            }
            DesktopCommunities.SETTINGS, DesktopCommunities.INFO -> {
                val conv = repo.getConversation(chatOf(request))?.takeIf { it.type == ConversationType.NETWORK && it.peerKey == null && !it.locked }
                    ?: fail(R.string.desktop_error_chat_not_found)
                // Was das Netz nicht kann (caps.communityCmds), gar nicht erst schicken.
                val cmd = if (request.str("action") == DesktopCommunities.SETTINGS) eu.threedns.meshup.networks.NetCommunity.SETTINGS else eu.threedns.meshup.networks.NetCommunity.INFO
                if (!communities.can(conv, cmd)) fail(R.string.desktop_error_not_allowed)
                if (!conv.netSelfAdmin || !conv.active || !networks.supportsCommunities(bridgeOf(conv), conv.network)) fail(R.string.desktop_error_not_allowed)
                if (request.str("action") == DesktopCommunities.SETTINGS) {
                    communityWait({ communities.setSettings(conv, DesktopCommunities.flag(request, "announce"), DesktopCommunities.flag(request, "locked")) }) { obj() }
                } else {
                    val name = request.str("name")
                    if (name != null && eu.threedns.meshup.networks.NetCommunity.cleanName(name, conv.network) == null) fail(R.string.desktop_error_name_empty)
                    // Bild: Base64 eines JPEG/PNG bis 512 KiB (der Computer verkleinert vorher), "" entfernt es.
                    val avatar = request.str("avatar")
                    if (avatar != null && !eu.threedns.meshup.networks.NetCommunity.avatarOk(avatar)) fail(R.string.desktop_error_image)
                    communityWait({ communities.setInfo(conv, name, request.str("description"), avatar) }) { obj() }
                }
            }
            else -> fail(R.string.desktop_error_bad_request)
        }
    }

    // ---------------------------------------------------------------- Mitglieder einer Community (Stufe 50)

    /**
     * Stufe 50 ([DesktopCommunities.MEMBERS], [DesktopCommunities.ADD_MEMBERS], [DesktopCommunities.INVITE_LINK],
     * [DesktopCommunities.MEMBER_CHAT]): Mitglieder einer Netz- bzw. MeshUp-Community wie auf ihrer Seite in der App
     * (networks.CommunityMembers); null = keine dieser Anfragen.
     */
    private suspend fun communityMembers(session: Session, request: JsonObject): JsonObject? {
        val action = DesktopCommunities.action(request) ?: return null
        if (!DesktopCommunities.membersAction(action)) return null
        if (!DesktopCommunities.wantedMembers(session.remoteApiLevel)) fail(R.string.desktop_error_bad_request)
        if (action in DesktopCommunities.GAP_ACTIONS && !DesktopCommunities.wantedGaps(session.remoteApiLevel)) fail(R.string.desktop_error_bad_request)
        if (action == DesktopCommunities.MEMBER_ROLE && !DesktopCommunities.wantedRoles(session.remoteApiLevel)) fail(R.string.desktop_error_bad_request)
        val target = repo.getConversation(chatOf(request))?.takeIf { !it.locked } ?: fail(R.string.desktop_error_chat_not_found)
        val native = target.type == ConversationType.COMMUNITY
        val mesh = repo.communities
        if (native && mesh == null) fail(R.string.desktop_error_chat_not_found)
        if (!native && !eu.threedns.meshup.networks.NetCommunity.isSpace(target)) fail(R.string.desktop_error_chat_not_found)
        val networks = repo.networks
        if (!native && networks == null) fail(R.string.desktop_error_chat_not_allowed)
        val members = eu.threedns.meshup.networks.CommunityMembers
        val nc = eu.threedns.meshup.networks.NetCommunity
        val admin = if (native) mesh!!.isAdmin(target.id) else target.netSelfAdmin
        val announcement = if (native) mesh!!.announcementOf(target.id) else null
        suspend fun canInvite(cmd: String): Boolean =
            if (native) admin && announcement != null else nc.inviteOffered(target.network, admin) && networks!!.communities.can(target, cmd)
        // Stufe 53: „Aus Community entfernen“ – MeshUp als Admin, Netze laut communityCmds `remove` (Bridge-Link 1.29).
        suspend fun canRemove(): Boolean =
            target.active && admin && (if (native) announcement != null else networks!!.communities.can(target, nc.REMOVE))
        // Stufe 58: Admins ernennen bzw. absetzen – MeshUp über die Ankündigungsgruppe, Netze laut communityCmds `promote`.
        suspend fun canRoles(): Boolean =
            target.active && admin && (if (native) announcement != null else networks!!.communities.can(target, nc.PROMOTE))
        // Stufe 60: Moderatoren in Netz-Communitys – nur, wo communityCmds `moderator` nennt (Bridge-Link 1.30, Matrix).
        suspend fun canNetModerators(): Boolean =
            !native && DesktopCommunities.wantedNetModerators(session.remoteApiLevel) && target.active && admin &&
                networks!!.communities.can(target, nc.MODERATOR)
        return when (action) {
            DesktopCommunities.MEMBERS -> {
                val stored = if (native) mesh!!.members(target.id) else db.groups().members(target.id)
                val contacts = if (native) repo.savedContacts().first().associateBy { it.key } else emptyMap()
                // Stufe 51: bei MeshUp die eigenen Einladungen („Eingeladen“ bzw. „Abgelehnt“, data.CommunityInvites).
                val sent = if (native && DesktopCommunityInvites.eventWanted(session.remoteApiLevel)) mesh!!.invites?.pending(target.id).orEmpty() else emptyList()
                val invited = if (native) {
                    sent.map { it.peerKey to (contacts[it.peerKey]?.displayName()?.takeIf { n -> n.isNotBlank() } ?: it.peerName) }
                } else {
                    networks!!.invited.value[target.id].orEmpty().map { it.key to it.name }
                }
                val declined = sent.filter { it.state == eu.threedns.meshup.data.db.CommunityInviteState.DECLINED }.mapTo(HashSet()) { it.peerKey }
                val ext = if (native) emptyMap() else stored.map { it.memberKey }.plus(invited.map { it.first }).mapNotNull { db.net().extContact(it) }.associateBy { it.id }
                val profile = settings.profile.value
                val list = members.list(stored, invited.map { (k, n) -> k to n.ifBlank { ext[k]?.name.orEmpty() } }, repo.myKey, declined) { m ->
                    when {
                        m.memberKey == repo.myKey || repo.identities.isMine(m.memberKey) -> Strings.get(R.string.group_you)
                        m.anonymous -> m.name.ifBlank { Strings.get(R.string.community_member_anonymous) }
                        native -> contacts[m.memberKey]?.displayName()?.takeIf { it.isNotBlank() } ?: m.name.ifBlank { Strings.get(R.string.net_member_add_someone) }
                        else -> ext[m.memberKey]?.name?.takeIf { it.isNotBlank() } ?: m.name.ifBlank { Strings.get(R.string.net_member_add_someone) }
                    }
                }
                val roles = DesktopCommunities.wantedRoles(session.remoteApiLevel)
                val rolesAllowed = roles && canRoles()
                val netMods = roles && canNetModerators()
                // Stufe 58/60: was ich an der Rolle ändern darf (Admin; bei Matrix-Spaces auch Moderator).
                fun roleList(m: eu.threedns.meshup.networks.CommunityMembers.Member): JsonArray =
                    JsonArray(members.roleActions(m, rolesAllowed || netMods, native, netCan = rolesAllowed, netModerators = netMods).map { JsonPrimitive(it) })
                fun picture(m: eu.threedns.meshup.networks.CommunityMembers.Member): String? = when {
                    m.mine -> profile.avatarPath
                    m.anonymous -> null
                    native -> contacts[m.key]?.avatarPath
                    else -> ext[m.key]?.avatarPath
                }
                obj(
                    "members" to JsonArray(
                        list.take(DesktopCommunities.MAX_MEMBERS).map { m ->
                            obj(
                                "key" to m.key, "name" to m.name, "role" to DesktopCommunities.roleName(m.role), "mine" to m.mine,
                                "invited" to m.invited, "anonymous" to m.anonymous, "avatarId" to picture(m)?.let(session::register),
                                "declined" to m.declined,
                                *(if (roles) arrayOf("roles" to roleList(m)) else emptyArray()),
                            )
                        },
                    ),
                    "count" to members.count(if (native) 0 else target.netMemberCount, list.count { !it.invited }),
                    "partial" to (!native && !networks!!.communities.membersSupported(target)),
                    "canInvite" to canInvite(nc.INVITE),
                    "canInviteLink" to canInvite(nc.INVITE_LINK),
                    "canRemove" to (DesktopCommunities.wantedGaps(session.remoteApiLevel) && canRemove()),
                )
            }
            DesktopCommunities.MEMBER_ROLE -> {
                val member = request.str("member")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_bad_request)
                // Stufe 60: statt `admin` auch `moderator` – Moderatoren in Netz-Communitys (Bridge-Link 1.30).
                (request["moderator"] as? JsonPrimitive)?.booleanOrNull?.let { on ->
                    if (!canNetModerators() || member == repo.myKey || repo.identities.isMine(member)) fail(R.string.desktop_error_not_allowed)
                    val modAction = if (on) eu.threedns.meshup.networks.NetMembers.SET_MODERATOR else eu.threedns.meshup.networks.NetMembers.UNSET_MODERATOR
                    return communityWait({ networks!!.memberAction(target, member, modAction) }) { obj() }
                }
                val promote = (request["admin"] as? JsonPrimitive)?.booleanOrNull ?: fail(R.string.desktop_error_bad_request)
                if (!canRoles() || member == repo.myKey || repo.identities.isMine(member)) fail(R.string.desktop_error_not_allowed)
                if (native) {
                    // Nur Mitglieder der Ankündigungsgruppe mit Hauptidentität (wie in der App, CommunityMembers.roleActions).
                    val ann = announcement ?: fail(R.string.desktop_error_not_allowed)
                    val m = db.groups().members(ann).firstOrNull { it.memberKey == member && !it.anonymous } ?: fail(R.string.desktop_error_not_allowed)
                    if (m.admin != promote) repo.setAdmin(ann, member, promote)
                    return obj()
                }
                val act = if (promote) eu.threedns.meshup.networks.NetMembers.PROMOTE else eu.threedns.meshup.networks.NetMembers.DEMOTE
                communityWait({ networks!!.memberAction(target, member, act) }) { obj() }
            }
            DesktopCommunities.REMOVE_INFO -> {
                val member = request.str("member")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_bad_request)
                if (!canRemove()) fail(R.string.desktop_error_not_allowed)
                obj("groups" to (if (native) mesh!!.removableGroups(target.id, member).size else 0), "ban" to native)
            }
            DesktopCommunities.REMOVE_MEMBER -> {
                val member = request.str("member")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_bad_request)
                if (!canRemove()) fail(R.string.desktop_error_not_allowed)
                if (native) {
                    val alsoGroups = (request["groups"] as? JsonPrimitive)?.booleanOrNull == true
                    val ban = (request["ban"] as? JsonPrimitive)?.booleanOrNull == true
                    val n = mesh!!.removeMember(target.id, member, alsoGroups, ban)
                    if (n < 0) fail(R.string.desktop_error_not_allowed)
                    return obj("removed" to n)
                }
                communityWait({ networks!!.communities.removeMember(target, member) }) { obj("removed" to 1) }
            }
            DesktopCommunities.ADD_MEMBERS -> {
                if (!canInvite(nc.INVITE)) fail(R.string.desktop_error_not_allowed)
                val keys = DesktopCommunities.memberKeys(request) ?: fail(R.string.desktop_error_bad_request)
                if (native) {
                    // Seit DB 53 als Einladungen (data.CommunityInvites) – `invited` für Computer ab Stufe 51, `added` für ältere.
                    val invited = mesh!!.addMembers(target.id, keys.filter { NetIds.isKey(it) })
                    if (invited < 0) fail(R.string.desktop_error_not_allowed)
                    return obj("added" to invited, "invited" to invited, "failed" to JsonArray(emptyList()))
                }
                communityWait({
                    val failed = mutableListOf<JsonObject>()
                    var added = 0
                    for (key in keys) {
                        networks!!.memberAction(target, key, eu.threedns.meshup.networks.NetMembers.INVITE, awaitState = false)
                            .onSuccess { added++ }
                            .onFailure { failed += obj("key" to key, "reason" to it.message) }
                    }
                    Result.success(added to failed.toList())
                }) { (added, failed) -> obj("added" to added, "failed" to JsonArray(failed)) }
            }
            DesktopCommunities.INVITE_LINK -> {
                if (!canInvite(nc.INVITE_LINK)) fail(R.string.desktop_error_not_allowed)
                val reset = (request["reset"] as? JsonPrimitive)?.booleanOrNull == true
                if (native) {
                    if (reset) mesh!!.resetInvite(target.id)
                    val link = mesh!!.invite(target.id) ?: fail(R.string.desktop_error_not_allowed)
                    return obj("link" to link.toUri(), "resettable" to true, "joinRule" to null, "text" to link.toInvitation())
                }
                communityWait({ networks!!.communities.inviteLink(target, reset) }) { l ->
                    obj("link" to l.link, "resettable" to l.resettable, "joinRule" to l.joinRule, "text" to l.link)
                }
            }
            DesktopCommunities.MEMBER_CHAT -> {
                val member = request.str("member")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_bad_request)
                if (member == repo.myKey || repo.identities.isMine(member)) fail(R.string.desktop_error_bad_request)
                if (native) {
                    if (!NetIds.isKey(member)) fail(R.string.desktop_error_bad_request)
                    obj("chat" to repo.startChat(member))
                } else {
                    val chat = networks!!.directChatWith(member) ?: fail(R.string.desktop_error_chat_not_found)
                    obj("chat" to chat)
                }
            }
            else -> null
        }
    }

    // ---------------------------------------------------------------- Einladungen zu Communitys (Stufe 51)

    /**
     * Stufe 51 ([DesktopCommunityInvites]): Einladung annehmen bzw. ablehnen ([DesktopCommunityInvites.ANSWER]), eigene
     * zurückziehen bzw. „Abgelehnt“ ausblenden ([DesktopCommunityInvites.REVOKE]); null = keine dieser Anfragen.
     */
    private suspend fun communityInvites(session: Session, request: JsonObject): JsonObject? {
        val action = DesktopCommunityInvites.action(request) ?: return null
        if (!DesktopCommunityInvites.eventWanted(session.remoteApiLevel)) fail(R.string.desktop_error_bad_request)
        val invites = repo.communities?.invites ?: fail(R.string.desktop_error_not_allowed)
        when (action) {
            DesktopCommunityInvites.INVITES -> return obj("invites" to invitesJson(session, invites.all(), repo.savedContacts().first()))
            DesktopCommunityInvites.ANSWER -> {
                val id = request.str("invite")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_bad_request)
                val accept = DesktopCommunityInvites.accept(request) ?: fail(R.string.desktop_error_bad_request)
                val row = invites.get(id)?.takeIf { !it.outgoing } ?: fail(R.string.desktop_error_chat_not_found)
                val error = if (accept) invites.accept(row.id) else invites.decline(row.id)
                if (error != null) communityFailed(IllegalStateException(error))
            }
            DesktopCommunityInvites.REVOKE -> {
                val chat = chatOf(request)
                val member = request.str("member")?.takeIf { NetIds.isKey(it) } ?: fail(R.string.desktop_error_bad_request)
                val mesh = repo.communities ?: fail(R.string.desktop_error_not_allowed)
                if (mesh.get(chat) == null) fail(R.string.desktop_error_chat_not_found)
                if (!mesh.isAdmin(chat)) fail(R.string.desktop_error_not_allowed)
                val declined = invites.pending(chat).any { it.peerKey == member && it.state == eu.threedns.meshup.data.db.CommunityInviteState.DECLINED }
                if (declined) invites.hide(chat, member) else if (!invites.revoke(chat, member)) fail(R.string.desktop_error_not_allowed)
            }
        }
        return obj()
    }

    /** Stufe 51: Einladungen an den Computer – gleich beim Verbinden und bei jeder Änderung (wie oben im Reiter der App). */
    suspend fun pushCommunityInvites(session: Session) {
        val invites = repo.communities?.invites ?: return
        combine(invites.observe(), repo.savedContacts()) { rows, contacts -> rows to contacts }
            .paced()
            .map { (rows, contacts) -> invitesJson(session, rows, contacts) }
            .distinctUntilChanged()
            .collect { session.send(event(DesktopCommunityInvites.EVENT, "invites" to it)) }
    }

    /** Was oben im Reiter steht ([eu.threedns.meshup.groups.CommunityInviteRules.shown]) als JSON für den Computer. */
    private fun invitesJson(session: Session, rows: List<eu.threedns.meshup.data.db.CommunityInviteEntity>, contacts: List<eu.threedns.meshup.data.db.ContactEntity>): JsonArray {
        val byKey = contacts.associateBy { it.key }
        return DesktopCommunityInvites.json(
            eu.threedns.meshup.groups.CommunityInviteRules.shown(rows, System.currentTimeMillis()),
            nameOf = { r -> byKey[r.peerKey]?.displayName()?.takeIf { it.isNotBlank() } ?: r.peerName },
            avatarId = { path -> path?.let(session::register) },
            networkLabel = { n -> repo.networks?.networkNames?.value?.get(n)?.takeIf { it.isNotBlank() } },
        )
    }

    // ---------------------------------------------------------------- MeshUp-Communitys (Stufe 47, data.MeshCommunities)

    private fun meshTarget(): JsonObject =
        obj("mesh" to true, "bridge" to null, "network" to null, "login" to null, "label" to Strings.get(R.string.community_new_meshup), "account" to null, "maxName" to eu.threedns.meshup.data.MeshCommunities.MAX_NAME)

    /** Stufe 47: „chatInfo“ einer MeshUp-Gruppe – Beschreibung, Community (nur, wenn sie die Gruppe nennt), „nur Admins senden“. */
    private suspend fun meshGroupInfoFields(conv: ConversationEntity): Array<Pair<String, Any?>> {
        val mesh = repo.communities
        val community = conv.parentId?.let { mesh?.get(it) }?.takeIf { c -> !c.locked && mesh?.groupsOf(c.id)?.any { it.groupId == conv.id } == true }
        val announcement = mesh?.isAnnouncement(conv.id) == true
        val admin = repo.isAdmin(conv.id)
        return arrayOf(
            "topic" to conv.description,
            "community" to community?.let { obj("id" to it.id, "title" to it.title) },
            // Stufe 56: Gruppenanrufe ein/aus (Format 3) – ältere Computer überlesen `calls`/`canCalls`.
            "groupSettings" to obj(
                "announce" to conv.announce, "locked" to false, "canChange" to (conv.active && admin), "canAnnounce" to !announcement, "canLock" to false,
                "calls" to !conv.callsOff, "canCalls" to true,
            ),
        )
    }

    /** Bild für eine MeshUp-Community aus Base64 (JPEG/PNG, wie „info“ der Netze); "" = entfernen, null = so lassen. */
    private fun meshPicture(base64: String?): ImageEdit {
        if (base64 == null) return ImageEdit.Keep
        if (base64.isEmpty()) return ImageEdit.Remove
        if (!eu.threedns.meshup.networks.NetCommunity.avatarOk(base64)) fail(R.string.desktop_error_image)
        val bytes = java.util.Base64.getDecoder().decode(base64)
        val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: fail(R.string.desktop_error_image)
        return ImageEdit.Set(bitmap)
    }

    /**
     * Stufe 47: Anfrage „community“ für eine MeshUp-Community (`chat`) bzw. „create“ mit `mesh: true`, „settings“ einer MeshUp-Gruppe;
     * null = keine MeshUp-Anfrage (dann die der Netze). Verwalten nur als Admin der Community (NOT_ALLOWED).
     */
    private suspend fun meshCommunity(session: Session, request: JsonObject): JsonObject? {
        if (!DesktopCommunities.wantedMesh(session.remoteApiLevel)) return null
        val mesh = repo.communities ?: return null
        val action = DesktopCommunities.action(request) ?: return null
        if (action == DesktopCommunities.CREATE) {
            if ((request["mesh"] as? JsonPrimitive)?.booleanOrNull != true) return null
            if (eu.threedns.meshup.data.MeshCommunities.cleanName(request.str("name")) == null) fail(R.string.desktop_error_name_empty)
            val id = mesh.create(request.str("name").orEmpty(), request.str("description")) ?: fail(R.string.desktop_error_bad_request)
            return obj("chat" to id)
        }
        if (action == DesktopCommunities.NETWORKS) return null
        val target = request.str("chat")?.let { repo.getConversation(it) } ?: return null
        if (action == DesktopCommunities.SETTINGS && target.type == ConversationType.GROUP) {
            // „Nur Admins senden“ für MeshUp-Gruppen (auch ohne Community); die Ankündigungsgruppe bleibt immer an. Stufe 56:
            // „Gruppenanrufe“ (calls) – eins von beiden muss dabei sein.
            if (target.locked) fail(R.string.desktop_error_chat_not_found)
            if (!target.active || !repo.isAdmin(target.id)) fail(R.string.desktop_error_not_allowed)
            val announce = DesktopCommunities.flag(request, "announce")
            val calls = DesktopCommunities.flag(request, "calls")
            if (announce == null && calls == null) fail(R.string.desktop_error_bad_request)
            if (announce == false && mesh.isAnnouncement(target.id)) fail(R.string.desktop_error_not_allowed)
            announce?.let { repo.setAnnounce(target.id, it) }
            calls?.let { repo.setGroupCalls(target.id, it) }
            return obj()
        }
        if (target.type != ConversationType.COMMUNITY) return null
        if (target.locked) fail(R.string.desktop_error_chat_not_found)
        val id = target.id
        suspend fun manageable() {
            if (!mesh.isAdmin(id)) fail(R.string.desktop_error_not_allowed)
        }
        return when (action) {
            DesktopCommunities.GROUPS -> {
                val chats = mesh.groupsOf(id).mapNotNull { e -> repo.getConversation(e.groupId)?.let { e.groupId to it } }.toMap()
                val groups = eu.threedns.meshup.networks.NetCommunity.meshGroups(mesh.groupsOf(id), chats)
                obj(
                    "groups" to JsonArray(
                        groups.map { g ->
                            obj(
                                "id" to g.id, "chat" to g.chatId, "name" to g.name, "defaultSub" to g.defaultSub, "joined" to g.joined, "members" to g.members,
                                "pending" to g.pending,
                                // Stufe 53: Vorschaubild aus dem Community-Stand (Gruppen, in denen ich nicht bin).
                                "avatarId" to g.avatar?.takeIf { DesktopCommunities.wantedGaps(session.remoteApiLevel) }?.let(session::register),
                            )
                        },
                    ),
                    "canJoin" to mesh.isMember(id),
                )
            }
            DesktopCommunities.JOIN -> {
                val remote = request.str("remote")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_bad_request)
                if (!mesh.joinGroup(id, remote)) fail(R.string.desktop_error_not_allowed)
                // Die Gruppe kommt, sobald ein Admin annimmt (dann mit „chats“).
                obj("pending" to true)
            }
            DesktopCommunities.LINKABLE -> {
                val list = if (mesh.isAdmin(id)) mesh.linkable(id) else emptyList()
                obj("groups" to JsonArray(list.map { obj("id" to it.id, "title" to (it.title?.takeIf { t -> t.isNotBlank() } ?: Strings.get(R.string.data_group)), "avatarId" to it.avatarPath?.let(session::register)) }))
            }
            DesktopCommunities.LINK, DesktopCommunities.UNLINK -> {
                manageable()
                val group = request.str("group")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_bad_request)
                val ok = if (action == DesktopCommunities.LINK) mesh.link(id, group) else mesh.unlink(id, group)
                if (!ok) fail(R.string.desktop_error_not_allowed)
                obj()
            }
            DesktopCommunities.CONTACTS -> {
                manageable()
                val saved = repo.savedContacts().first().filter { !it.blocked }
                obj(
                    "contacts" to JsonArray(
                        saved.map { c -> obj("key" to c.key, "name" to c.displayName(), "about" to c.about, "avatarId" to c.avatarPath?.let(session::register)) },
                    ),
                )
            }
            DesktopCommunities.CREATE_GROUP -> {
                manageable()
                if (eu.threedns.meshup.data.MeshCommunities.cleanName(request.str("name")) == null) fail(R.string.desktop_error_name_empty)
                val list = request["members"] as? JsonArray
                val members = list?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { k -> NetIds.isKey(k) } }.orEmpty().distinct().take(DesktopCommunities.MAX_MEMBERS)
                val group = mesh.createGroup(id, request.str("name").orEmpty(), members) ?: fail(R.string.desktop_error_not_allowed)
                obj("chat" to group)
            }
            DesktopCommunities.INFO -> {
                manageable()
                val name = request.str("name")
                if (name != null && eu.threedns.meshup.data.MeshCommunities.cleanName(name) == null) fail(R.string.desktop_error_name_empty)
                if (!mesh.update(id, name, request.str("description"), meshPicture(request.str("avatar")))) fail(R.string.desktop_error_not_allowed)
                obj()
            }
            DesktopCommunities.INVITE, DesktopCommunities.INVITE_RESET -> {
                manageable()
                if (action == DesktopCommunities.INVITE_RESET) mesh.resetInvite(id)
                val link = mesh.invite(id) ?: fail(R.string.desktop_error_not_allowed)
                obj("link" to link.toUri(), "text" to link.toInvitation())
            }
            DesktopCommunities.LEAVE -> {
                val groups = (request["groups"] as? JsonPrimitive)?.booleanOrNull == true
                mesh.leave(id, groups)
                obj()
            }
            // Stufe 53: Community löschen (auflösen, nur Admins) bzw. eine aufgelöste aus der Liste nehmen.
            DesktopCommunities.DISSOLVE -> {
                if (!DesktopCommunities.wantedGaps(session.remoteApiLevel)) fail(R.string.desktop_error_bad_request)
                manageable()
                if (!mesh.dissolve(id)) fail(R.string.desktop_error_not_allowed)
                obj()
            }
            DesktopCommunities.DISMISS -> {
                if (!DesktopCommunities.wantedGaps(session.remoteApiLevel)) fail(R.string.desktop_error_bad_request)
                if (!mesh.isDissolved(id)) fail(R.string.desktop_error_not_allowed)
                mesh.dismiss(id)
                obj()
            }
            DesktopCommunities.SETTINGS -> fail(R.string.desktop_error_bad_request)
            else -> fail(R.string.desktop_error_bad_request)
        }
    }

    /** Wen man in [conv] erwähnen kann bzw. wer erwähnt ist (data.MentionPeople) – nur Gruppen und Netz-Gruppen. */
    private suspend fun mentionPeopleOf(conv: ConversationEntity): Map<String, MentionPerson> {
        val group = conv.type == ConversationType.GROUP || conv.type == ConversationType.NETWORK && conv.peerKey == null
        if (!group) return emptyMap()
        val members = repo.members(conv.id)
        val (netKeys, meshKeys) = members.map { it.memberKey }.partition { NetIds.isExternal(it) }
        val contacts = meshKeys.chunked(NetAvatars.QUERY_CHUNK).flatMap { db.contacts().getMany(it) }.associateBy { it.key }
        val ext = netKeys.chunked(NetAvatars.QUERY_CHUNK).flatMap { db.net().extContacts(it) }.associateBy { it.id }
        return MentionPeople.of(members, contacts, ext, repo.identities::isMine) { repo.networks?.identifiersOf(it).orEmpty() }
    }

    /** Bin ich in [conv] mit [id] gemeint (util.Mentions.isMe)? */
    private fun isMe(conv: ConversationEntity, id: String): Boolean = Mentions.isMe(id, repo.selfOf(conv), repo.myKey, repo.identities.local::isOwnKey)

    private suspend fun storyViews(session: Session, storyId: String): JsonObject {
        val views = stories.observeOwnViews().first().filter { it.storyId == storyId }.sortedByDescending { it.viewedAt }
        // Betrachter aus dem Netz einer Bridge (P6) mit der Plakette „über …“, gemischt mit den MeshUp-Kontakten.
        val ext = db.net().extContacts(views.map { it.viewerKey }.filter { NetIds.isExternal(it) }).associateBy { it.id }
        val contacts = views.map { it.viewerKey }.filterNot { NetIds.isExternal(it) }.takeIf { it.isNotEmpty() }
            ?.let { keys -> db.contacts().getMany(keys).associateBy { it.key } }.orEmpty()
        // Fehlende Profilbilder aus dem Netz holen (wie in der Liste der App) – beim nächsten Öffnen sind sie da.
        ext.values.filter { it.avatarPath == null }.forEach { repo.networks?.ensureShownAvatar(it) }
        return obj(
            "views" to JsonArray(
                views.map { v ->
                    obj(
                        "key" to v.viewerKey,
                        "name" to repo.displayName(v.viewerKey),
                        "at" to v.viewedAt,
                        "liked" to v.liked,
                        "netLabel" to ext[v.viewerKey]?.let { repo.networks?.displayName(it.network) },
                        // Profilbild („avatar“) – MeshUp-Kontakt bzw. Kontakt im Netz; ältere Computer überlesen es.
                        "avatarId" to (contacts[v.viewerKey]?.avatarPath ?: ext[v.viewerKey]?.avatarPath)?.let(session::register),
                    )
                },
            ),
        )
    }

    /**
     * Zuschnitt eines Videos vom Computer (Stufe 19, [DesktopVideoTrim]): null = keiner bzw. das ganze Video. Geprüft gegen
     * die Länge laut Handy, [maxMs] beim Status. Zuschnitt an etwas anderem als einem Video ([video] false), eine Angabe, die
     * keine Zahl ist, oder ein ungültiger Ausschnitt: BAD_REQUEST; ein Video, dessen Länge sich nicht lesen lässt: VIDEO.
     */
    private suspend fun trimOf(json: JsonObject, file: File, video: Boolean, maxMs: Long?): ClipRange? {
        val given = when (val r = DesktopVideoTrim.request(json)) {
            DesktopVideoTrim.Request.None -> return null
            DesktopVideoTrim.Request.Bad -> fail(R.string.desktop_error_bad_request)
            is DesktopVideoTrim.Request.Given -> r
        }
        if (!video) fail(R.string.desktop_error_bad_request)
        val info = withContext(Dispatchers.IO) { compressor.probe(Uri.fromFile(file)) } ?: fail(R.string.desktop_error_video)
        val clip = DesktopVideoTrim.clip(given, info.durationMs, maxMs) ?: fail(R.string.desktop_error_bad_request)
        return VideoTrim.effective(clip, info.durationMs)
    }

    /**
     * Textstatus, Foto oder (Stufe 18) Video vom Computer, mit Bildunterschrift. Steht ein Link darin, lädt das Handy die
     * Linkvorschau vor dem Verteilen (kurz, wie beim Senden vom Computer im Chat; nur mit eingeschalteten Linkvorschauen).
     * Stufe 40: Text, Emojis, Sticker und Zeichnungen vom Editor am Computer ([DesktopStoryOverlays]) – eingebrannt wie im
     * Editor der App: ins Foto ([storyImage]) bzw. als Overlay ins Video ([storyVideo]). Stufe 68 ([DesktopStoryTools]): Fotos
     * kommen fertig gezeichnet, über einem Video liegt das mitgeschickte Bild, dazu Musik und „ohne Linkkarte“.
     */
    private suspend fun storyPost(request: JsonObject): JsonObject {
        val uploadId = request.str("upload")
        // Auch als Status im Netz einer Bridge (P6, Schalter am Computer) – nur, wenn es ein Ziel gibt.
        val alsoNet = request.bool("alsoNet") == true && repo.networks?.statusTargets?.value?.isNotEmpty() == true
        val id = if (uploadId == null) {
            val text = request.str("text")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_no_text)
            val background = request.str("background")?.removePrefix("#")?.toLongOrNull(16)?.let { (it or 0xFF000000).toInt() } ?: 0
            // Stufe 61: Schriftgröße vom Editor am Computer (relativ zur automatischen; ältere Computer schicken keine).
            val textScale = (request["textScale"] as? JsonPrimitive)?.floatOrNull ?: 1f
            stories.postText(text, background, request.int("font") ?: 0, textScale = textScale, alsoNet = alsoNet, fetchLink = true)
        } else {
            val file = uploadedFile(uploadIdOf(request), request.long("size"))
            // Stufe 18: Videos (laut Typ oder am Kopf der Datei) wie in der App als Videostatus, sonst ein Foto wie bisher.
            val head = withContext(Dispatchers.IO) { runCatching { head(file) }.getOrDefault(ByteArray(0)) }
            val video = DesktopStories.isVideo(request.str("mime"), head)
            // Stufe 19: Anfang und Ende des Ausschnitts (nur an Videos, höchstens 90 s); falsch: Upload weg, Fehler.
            val clip = try {
                trimOf(request, file, video, DesktopStories.MAX_VIDEO_MS)
            } catch (e: DesktopError) {
                file.parentFile?.deleteRecursively()
                throw e
            }
            // Stufe 40: Ebenen vom Editor am Computer (ältere Computer schicken keine – dann wie bisher).
            val layers = DesktopStoryOverlays.parse(request)
            // Stufe 68: Bild über dem Video und Ton; fehlt eins davon, geht nichts hinaus.
            val (over, sound) = try {
                (if (video) storyOverlay(request) else null) to storySound(request)
            } catch (e: DesktopError) {
                file.parentFile?.deleteRecursively()
                throw e
            }
            if (video) return obj("story" to storyVideo(file, request.str("caption"), alsoNet, clip, layers, over, sound))
            val linkCard = DesktopStoryTools.linkCard(request)
            if (sound != null) return obj("story" to storyStill(file, sound, request.str("caption"), alsoNet, layers, linkCard))
            try {
                val bitmap = withContext(Dispatchers.IO) { decodeScaled(file) } ?: fail(R.string.desktop_error_image)
                stories.postImage(storyImage(bitmap, layers), request.str("caption"), alsoNet = alsoNet, fetchLink = linkCard)
            } finally {
                file.parentFile?.deleteRecursively()
            }
        }
        return obj("story" to (id ?: fail(R.string.desktop_error_send_failed)))
    }

    /**
     * Foto-Status mit den Ebenen vom Computer (Stufe 40) wie StoryEditorScreen.send: auf Weiß (wie MediaFiles.loadForStory im
     * Editor), dann [renderStoryImage] in der Auflösung des Fotos. Ohne Ebenen das Foto unverändert.
     */
    private suspend fun storyImage(bitmap: Bitmap, layers: DesktopStoryOverlays.Layers): Bitmap {
        if (layers.isEmpty) return bitmap
        val stickers = storyStickers(layers)
        return withContext(Dispatchers.Default) {
            eu.threedns.meshup.ui.stories.renderStoryImage(bitmap.withWhiteBackground(), layers.overlays, layers.strokes, stickers, androidx.compose.ui.text.font.createFontFamilyResolver(context))
        }
    }

    /**
     * Bilder der Sticker-Ebenen (Stufe 40) aus der eigenen Sammlung wie im Editor der App (StickerStore.image: Standbild, bei
     * animierten das erste Bild); was fehlt, fällt beim Einbrennen weg. Die gefundenen rücken wie dort in „Zuletzt benutzt“.
     */
    private suspend fun storyStickers(layers: DesktopStoryOverlays.Layers): Map<String, Bitmap> {
        val store = stickers ?: return emptyMap()
        val images = layers.stickers.mapNotNull { id -> store.image(id)?.let { id to it } }.toMap()
        if (images.isNotEmpty()) scope.launch { runCatching { store.markUsed(images.keys) } }
        return images
    }

    /** Anfang einer Datei vom Computer – genug, um ein Video zu erkennen ([DesktopStories.sniffsAsVideo]). */
    private fun head(file: File): ByteArray = file.inputStream().use { input ->
        val buffer = ByteArray(DesktopStories.HEAD_BYTES)
        var n = 0
        while (n < buffer.size) {
            val read = input.read(buffer, n, buffer.size - n)
            if (read < 0) break
            n += read
        }
        buffer.copyOf(n)
    }

    /**
     * Videostatus vom Computer (Stufe 18) – derselbe Weg wie ein Video, das man in der App als Status wählt
     * (StoryRepository.postVideo): umwandeln, auf den Ausschnitt [clip] zuschneiden (Stufe 19) bzw. ohne ihn über
     * [DesktopStories.MAX_VIDEO_MS] auf den Anfang kürzen, Vorschaubild, an alle,
     * die den Status sehen dürfen, mit [alsoNet] auch ins Netz. Wie in der App läuft das unter dem Vordergrunddienst (mit
     * „Abbrechen“ in der Benachrichtigung) und im Bereich der Verknüpfung weiter, auch wenn der Computer nicht mehr wartet –
     * der neue Status kommt dann mit dem Ereignis „stories“. Fehler VIDEO (nicht lesbar), SEND_FAILED (gescheitert bzw. am
     * Handy abgebrochen – dann mit dessen Text „Abgebrochen“). [layers] (Stufe 40): Ebenen vom Editor am Computer – wie in
     * StoryEditorScreen.send als durchsichtiges Overlay im Seitenverhältnis des Videos ([renderVideoOverlay]), das beim
     * Umwandeln darübergelegt wird; der Zuschnitt bleibt davon unberührt. [over] (Stufe 68): dieses Bild hat der Computer schon
     * fertig gezeichnet; [sound]: Musik statt des Tons aus dem Video.
     */
    private suspend fun storyVideo(
        file: File,
        caption: String?,
        alsoNet: Boolean,
        clip: ClipRange?,
        layers: DesktopStoryOverlays.Layers,
        over: Bitmap?,
        sound: Soundtrack?,
    ): String = storyPosting(file) {
        val overlay = over ?: videoOverlay(file, layers)
        stories.postVideo(Uri.fromFile(file), overlay = overlay, caption = caption, alsoNet = alsoNet, fetchLink = true, clip = clip, sound = sound)
    }

    /** Foto bzw. Farbfläche mit Musik (Stufe 68): wird wie in der App zum Video mit diesem Ton (StoryRepository.postStill). */
    private suspend fun storyStill(file: File, sound: Soundtrack, caption: String?, alsoNet: Boolean, layers: DesktopStoryOverlays.Layers, linkCard: Boolean): String =
        storyPosting(file) {
            val bitmap = withContext(Dispatchers.IO) { decodeScaled(file) } ?: fail(R.string.desktop_error_image)
            stories.postStill(storyImage(bitmap, layers), sound, caption, alsoNet = alsoNet, fetchLink = linkCard)
        }

    /** Umwandeln und verteilen im Bereich der Verknüpfung (siehe [storyVideo]); die Datei vom Computer ist danach weg. */
    private suspend fun storyPosting(file: File, post: suspend () -> String?): String {
        val posting = scope.async {
            try {
                post()
            } finally {
                file.parentFile?.deleteRecursively()
            }
        }
        val id = try {
            posting.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Die Verbindung ist weg: weiterwerfen (das Video wird trotzdem fertig); sonst wurde das Posten selbst beendet.
            currentCoroutineContext().ensureActive()
            fail(R.string.desktop_error_send_failed)
        } catch (e: eu.threedns.meshup.files.PreparationCancelledException) {
            throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_send_failed), e.message)
        } catch (e: DesktopError) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Videostatus vom Computer nicht gepostet", e)
            fail(R.string.desktop_error_send_failed)
        }
        return id ?: fail(R.string.desktop_error_video)
    }

    /** Overlay für einen Videostatus mit Ebenen (Stufe 40): Seitenverhältnis wie im Editor der App (gedreht, sonst 9:16). */
    private suspend fun videoOverlay(file: File, layers: DesktopStoryOverlays.Layers): Bitmap? {
        if (layers.isEmpty) return null
        val stickers = storyStickers(layers)
        val info = withContext(Dispatchers.IO) { compressor.probe(Uri.fromFile(file)) }
        val aspect = info?.let { if (it.height > 0) it.width.toFloat() / it.height else null } ?: (9f / 16f)
        return withContext(Dispatchers.Default) {
            eu.threedns.meshup.ui.stories.renderVideoOverlay(aspect, layers.overlays, layers.strokes, stickers, androidx.compose.ui.text.font.createFontFamilyResolver(context))
        }
    }

    // KI-Assistent, Sprachnachrichten als Text, Vorlesen und Abwesenheit (Stufe 69, DesktopAssistant)

    private fun assistantPrefs() = integrations?.assistant?.value ?: AssistantPrefs()

    private fun assistantJson(prefs: AssistantPrefs): JsonObject = DesktopAssistant.json(
        prefs,
        primary,
        assistant?.problem?.value?.let { if (it.limited) Strings.get(R.string.assistant_limited, AssistantRules.MAX_PER_HOUR) else assistantProblem(it.failure, it.detail) },
    )

    /** Warum der KI-Server nicht antwortete, als Text für den Computer – ohne seine Adresse. */
    private fun assistantProblem(failure: ServerFailure?, detail: String): String =
        when (val reason = DesktopAssistant.reason(failure, detail, assistantPrefs().url)) {
            DesktopAssistant.Reason.Address -> Strings.get(R.string.desktop_assistant_moved)
            is DesktopAssistant.Reason.Server -> serverProblem(reason.failure, reason.detail)
        }

    private suspend fun assistantSet(request: JsonObject): JsonObject {
        val store = integrations ?: fail(R.string.desktop_error_assistant_off)
        val change = DesktopAssistant.change(request) ?: fail(R.string.desktop_error_bad_request)
        val before = store.assistant.value
        // Der Zugang entsteht nur in der App – ohne ihn gäbe es nichts einzuschalten.
        if (change.needsServer && !before.complete) fail(R.string.desktop_error_assistant_missing)
        change.enabled?.let { store.setAssistantEnabled(it) }
        change.model?.let { store.setAssistantModel(it) }
        change.instructions?.let { store.setAssistantInstructions(it) }
        change.web?.let { store.setAssistantWeb(it) }
        change.effort?.let { store.setAssistantEffort(it) }
        change.pictures?.let { store.setAssistantPictures(it) }
        change.transcribe?.let { store.setTranscribe(it) }
        change.speak?.let { store.setSpeak(it) }
        change.voice?.let { store.setVoice(it) }
        // Der gespeicherte Stand kommt erst gleich als Fluss an – die Antwort soll ihn schon nennen.
        return assistantJson(change.on(before))
    }

    /** Modelle bzw. Stimmen des KI-Servers. */
    private suspend fun assistantLists(request: JsonObject): JsonObject {
        val prefs = assistantPrefs()
        if (!prefs.complete) fail(R.string.desktop_error_assistant_missing)
        val server = LlmServer(prefs.url, prefs.token)
        val names = try {
            withTimeoutOrNull(TOOL_TIMEOUT_MS) {
                when (request.str("list")) {
                    "models" -> server.models()
                    "voices" -> server.voices().names
                    else -> fail(R.string.desktop_error_bad_request)
                }
            }
        } catch (e: ServerException) {
            throw DesktopError(TOOL_FAILED, assistantProblem(e.failure, e.detail))
        } ?: throw DesktopError(TOOL_FAILED, Strings.get(R.string.server_unreachable))
        return obj("names" to JsonArray(names.map(::JsonPrimitive)))
    }

    private suspend fun assistantMode(request: JsonObject): JsonObject {
        val store = integrations ?: fail(R.string.desktop_error_assistant_off)
        val conv = repo.getConversation(chatOf(request)) ?: fail(R.string.desktop_error_chat_not_found)
        val mode = DesktopAssistant.mode(request) ?: fail(R.string.desktop_error_bad_request)
        if (!store.assistant.value.active || !primary) fail(R.string.desktop_error_assistant_off)
        if (!DesktopAssistant.modeAllowed(conv, mode)) fail(R.string.desktop_error_not_allowed)
        store.setAssistantMode(conv.id, mode)
        return obj("mode" to DesktopAssistant.modeName(mode))
    }

    /** „transcribe“: Sprachnachricht in Text – die Aufnahme geht nur mit `start` an den Server, danach fragt der Computer nach. */
    private suspend fun transcribe(request: JsonObject): JsonObject {
        val store = transcripts ?: fail(R.string.desktop_error_assistant_off)
        val m = repo.getMessage(messageOf(request)) ?: fail(R.string.desktop_error_message_not_found)
        val path = DesktopAssistant.voicePath(m) ?: fail(R.string.desktop_error_voice)
        withContext(Dispatchers.IO) { store.known(path) }?.let { return DesktopAssistant.transcriptJson(Transcripts.State.Done(it)) { "" } }
        if (request.bool("start") == true) {
            if (!assistantPrefs().canTranscribe) fail(R.string.desktop_error_assistant_off)
            store.request(path)
        }
        val state = store.state(path)
        val now = withTimeoutOrNull(DesktopAssistant.WAIT_MS) { state.first { it !is Transcripts.State.Running } } ?: Transcripts.State.Running
        return DesktopAssistant.transcriptJson(now) { if (it.tooLong) Strings.get(R.string.transcribe_too_long) else assistantProblem(it.failure, it.detail) }
    }

    private val speaker = Speaker()

    /** Eins nach dem anderen: Auf eigener Hardware spräche der Server zwei Stücke zugleich nur langsamer. */
    private val speechTurn = Mutex()

    /** Gesprochene Stücke, die ein Computer verlangt hat ([DesktopAssistant.SPEECH_KEEP]); abgeholt sind sie weg. */
    private val speeches = LinkedHashMap<String, Deferred<Result<ByteArray>>>()

    /** „speak“: ein Stück der Nachricht gesprochen. Abgespielt wird es am Computer, am Handy ist nichts zu hören. */
    private suspend fun speak(request: JsonObject): JsonObject {
        val prefs = assistantPrefs()
        if (!prefs.canSpeak) fail(R.string.desktop_error_assistant_off)
        val m = repo.getMessage(messageOf(request)) ?: fail(R.string.desktop_error_message_not_found)
        val parts = if (DesktopAssistant.speakable(m)) SpeechText.parts(m.text.orEmpty()) else emptyList()
        if (parts.isEmpty()) fail(R.string.desktop_error_no_text)
        val text = parts.getOrNull(request.int("part") ?: 0) ?: fail(R.string.desktop_error_bad_request)
        val key = "${prefs.voice}\n$text"
        val speech = speechOf(prefs, key, text)
        val sound = withTimeoutOrNull(DesktopAssistant.WAIT_MS) { speech.await() } ?: return obj("parts" to parts.size, "ready" to false)
        synchronized(speeches) { speeches.remove(key, speech) }
        val bytes = sound.getOrElse { e ->
            throw DesktopError(TOOL_FAILED, if (e is ServerException) assistantProblem(e.failure, e.detail) else assistantProblem(null, ""))
        }
        if (bytes.size > DesktopAssistant.MAX_SOUND) fail(R.string.desktop_error_file_too_large)
        return obj("parts" to parts.size, "ready" to true, "mime" to SoundType.of(bytes).mime, "data" to b64(bytes))
    }

    /** Läuft das Stück schon (der Computer fragt nach) oder fängt es neu an? Was niemand abholt, verschwindet nach kurzer Zeit. */
    private fun speechOf(prefs: AssistantPrefs, key: String, text: String): Deferred<Result<ByteArray>> = synchronized(speeches) {
        speeches[key]?.takeUnless { it.isCancelled }?.let { return it }
        while (speeches.size >= DesktopAssistant.SPEECH_KEEP) speeches.remove(speeches.keys.first())?.cancel()
        val speech = scope.async(Dispatchers.IO) {
            try {
                Result.success(speechTurn.withLock { speaker.sound(prefs, text) })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Vorlesen für den Computer gescheitert: $e")
                Result.failure(e)
            }
        }
        speeches[key] = speech
        scope.launch {
            speech.join()
            delay(DesktopAssistant.SPEECH_KEEP_MS)
            synchronized(speeches) { speeches.remove(key, speech) }
        }
        speech
    }

    private suspend fun awaySet(request: JsonObject): JsonObject {
        val now = System.currentTimeMillis()
        val away = if (DesktopAssistant.awayEnds(request)) null else DesktopAssistant.away(request, now) ?: fail(R.string.desktop_error_bad_request)
        // Alle Kontakte erfahren es, auch wenn der Computer inzwischen weg ist.
        scope.launch { repo.setAway(away) }.join()
        return DesktopAssistant.awayJson(away, now)
    }

    // Wetter und Musik für den Status-Editor am Computer (Stufe 68, DesktopStoryTools)

    private fun weatherPrefs() = integrations?.weather?.value ?: WeatherPrefs(enabled = false)

    private fun musicPrefs() = integrations?.music?.value ?: MusicPrefs()

    /** „storyWeather“: Orte suchen und das Wetter dort – wie ui.stories.WeatherPicker, nur auf Wunsch und nur von hier aus. */
    private suspend fun storyWeather(request: JsonObject): JsonObject =
        withTimeoutOrNull(TOOL_TIMEOUT_MS) { weatherAnswer(request) } ?: throw DesktopError(TOOL_FAILED, Strings.get(R.string.weather_unreachable))

    private suspend fun weatherAnswer(request: JsonObject): JsonObject {
        val prefs = weatherPrefs()
        val store = integrations
        if (store == null || !prefs.enabled) fail(R.string.desktop_error_weather_off)
        val server = WeatherServer()
        return try {
            when (request.str("action")) {
                "search" -> {
                    val query = request.str("query")?.trim()?.take(DesktopStoryTools.QUERY_MAX).orEmpty()
                    if (query.length < DesktopStoryTools.WEATHER_QUERY_MIN) fail(R.string.desktop_error_bad_request)
                    obj("places" to JsonArray(server.search(query).map(DesktopStoryTools::placeJson)))
                }
                "weather", "here" -> {
                    val place = if (request.str("action") == "here") weatherSpot() else DesktopStoryTools.place(request, prefs.places) ?: fail(R.string.desktop_error_bad_request)
                    val weather = server.weather(place)
                    if (weather.place.name.isNotEmpty()) store.addWeatherPlace(weather.place)
                    val recent = prefs.copy(places = if (weather.place.name.isEmpty()) prefs.places else WeatherPlaces.add(prefs.places, weather.place))
                    val fahrenheit = LocalePreferences.getTemperatureUnit() == LocalePreferences.TemperatureUnit.FAHRENHEIT
                    obj("weather" to DesktopStoryTools.weatherJson(weather, fahrenheit), "places" to DesktopStoryTools.recentJson(recent))
                }
                else -> fail(R.string.desktop_error_bad_request)
            }
        } catch (e: ServerException) {
            throw DesktopError(TOOL_FAILED, weatherProblem(e))
        }
    }

    /**
     * Ungefährer Standort dieses Handys für das Wetter – nur auf den Klick am Computer, an den Dienst auf rund einen Kilometer
     * gerundet (WeatherPlace.query), an den Computer gar nicht. Ohne Freigabe „immer“ gibt Android ihn nur her, solange MeshUp offen
     * ist; dann bleibt die Suche.
     */
    private suspend fun weatherSpot(): WeatherPlace {
        val locations = LocationProvider(context)
        fun refuse(@StringRes text: Int): Nothing = throw DesktopError(TOOL_FAILED, Strings.get(text))
        if (!locations.hasPermission()) refuse(R.string.weather_no_permission)
        if (!locations.isEnabled()) refuse(R.string.loc_services_off)
        val spot = withTimeoutOrNull(WEATHER_LOCATE_MS) { locations.locate(LocationProvider.ROUGH).firstOrNull() } ?: refuse(R.string.weather_no_location)
        return WeatherPlace("", "", spot.latitude, spot.longitude)
    }

    /** Ein Titel auf dem Weg vom Musikserver hierher. */
    private class MusicLoad {
        @Volatile var progress = 0f
        @Volatile var file: File? = null
        @Volatile var failure: Exception? = null
    }

    /** Vom Computer verlangte Titel (Adresse und Nummer); die Dateien räumt MusicServer auf. */
    private val musicLoads = ConcurrentHashMap<String, MusicLoad>()

    private val musicDir get() = File(context.cacheDir, "music")

    private fun musicOn(): MusicPrefs = musicPrefs().also { if (!it.active) fail(R.string.desktop_error_music_off) }

    private fun musicKey(prefs: MusicPrefs, id: Long) = "${prefs.url} $id"

    /** „storyMusic“: suchen, Cover und den Titel holen – wie ui.stories.MusicPicker. Adresse und Token verlassen das Handy nie. */
    private suspend fun storyMusic(request: JsonObject): JsonObject =
        withTimeoutOrNull(TOOL_TIMEOUT_MS) { musicAnswer(request) } ?: throw DesktopError(TOOL_FAILED, Strings.get(R.string.server_unreachable))

    private suspend fun musicAnswer(request: JsonObject): JsonObject {
        val prefs = musicOn()
        val server = MusicServer(prefs.url, prefs.token)
        return try {
            when (request.str("action")) {
                "start" -> coroutineScope {
                    // „Läuft gerade“ ist nur eine Zugabe – scheitert es, bleiben die Lieblingssongs.
                    val now = async {
                        try {
                            server.nowPlaying()
                        } catch (e: ServerException) {
                            null
                        }
                    }
                    val liked = server.liked()
                    val playing = now.await()
                    obj("now" to playing?.let(DesktopStoryTools::trackJson), "liked" to DesktopStoryTools.tracksJson(liked.filter { it.id != playing?.id }))
                }
                "search" -> {
                    val query = request.str("query")?.trim()?.take(DesktopStoryTools.QUERY_MAX).orEmpty()
                    if (query.length < DesktopStoryTools.MUSIC_QUERY_MIN) fail(R.string.desktop_error_bad_request)
                    obj("tracks" to DesktopStoryTools.tracksJson(server.search(query)))
                }
                "cover" -> {
                    val track = DesktopStoryTools.track(request) ?: fail(R.string.desktop_error_bad_request)
                    val side = (request.int("side") ?: DesktopStoryTools.COVER_MAX).coerceIn(32, DesktopStoryTools.COVER_MAX)
                    val bytes = server.cover(track, side) ?: return obj()
                    val mime = MediaSniffer.imageMime(bytes) ?: return obj()
                    obj("mime" to mime, "data" to b64(bytes))
                }
                "load" -> {
                    val track = DesktopStoryTools.track(request) ?: fail(R.string.desktop_error_bad_request)
                    musicLoad(prefs, server, track)
                }
                else -> fail(R.string.desktop_error_bad_request)
            }
        } catch (e: ServerException) {
            throw musicError(e, file = false)
        }
    }

    /** Holt den Titel im Hintergrund und sagt, wie weit er ist; ein Fehler kommt einmal, danach fängt es von vorn an. */
    private fun musicLoad(prefs: MusicPrefs, server: MusicServer, track: MusicTrack): JsonObject {
        val key = musicKey(prefs, track.id)
        val load = synchronized(musicLoads) {
            musicLoads[key]?.takeUnless { it.file?.exists() == false } ?: MusicLoad().also { new ->
                musicLoads[key] = new
                scope.launch {
                    try {
                        new.file = server.audio(track, musicDir) { new.progress = it }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        new.failure = e
                    }
                }
            }
        }
        load.failure?.let {
            musicLoads.remove(key, load)
            throw musicError(it, file = true)
        }
        return obj("ready" to (load.file != null), "progress" to load.progress)
    }

    /** Fehler von 3DNS Music als Text für den Computer – ohne Adresse, auch nicht die einer Weiterleitung. */
    private fun musicError(e: Exception, file: Boolean): DesktopError {
        if (e !is ServerException) return DesktopError(TOOL_FAILED, Strings.get(R.string.dnsmusic_unplayable, "?"))
        val text = when (DesktopStoryTools.problem(e, file)) {
            DesktopStoryTools.Problem.NO_FILE -> Strings.get(R.string.dnsmusic_no_file)
            DesktopStoryTools.Problem.ADDRESS -> Strings.get(R.string.desktop_music_moved)
            DesktopStoryTools.Problem.OTHER -> serverProblem(e.failure, if (e.status > 0) "HTTP ${e.status}" else e.detail)
        }
        return DesktopError(TOOL_FAILED, text)
    }

    /** Der mit „storyMusic“ `load` geholte Titel – für „fileInfo“ und „fileChunk“. */
    private fun musicFileOf(request: JsonObject): File {
        val prefs = musicOn()
        val id = request.long(DesktopStoryTools.MUSIC) ?: fail(R.string.desktop_error_file_missing)
        return musicLoads[musicKey(prefs, id)]?.file?.takeIf { it.exists() } ?: fail(R.string.desktop_error_file_missing)
    }

    private fun musicInfo(request: JsonObject): JsonObject {
        val size = musicFileOf(request).length()
        val chunks = DesktopStoryTools.chunks(size)
        return obj("name" to "music", "mime" to "audio/*", "size" to size, "chunkSize" to DesktopStoryTools.CHUNK, "chunks" to chunks, "have" to chunks, "complete" to true, "wanted" to false)
    }

    private suspend fun musicChunk(request: JsonObject): JsonObject {
        val file = musicFileOf(request)
        val index = request.int("index") ?: 0
        val length = DesktopStoryTools.chunkLength(file.length(), index)
        if (length == 0) fail(R.string.desktop_error_bad_request)
        val bytes = withContext(Dispatchers.IO) {
            RandomAccessFile(file, "r").use { f ->
                f.seek(index.toLong() * DesktopStoryTools.CHUNK)
                ByteArray(length).also(f::readFully)
            }
        }
        return obj("index" to index, "data" to b64(bytes))
    }

    /** Musik an „storyPost“ (Stufe 68): der Ausschnitt aus dem Titel – meist liegt er vom Aussuchen noch hier, sonst kommt er neu. */
    private suspend fun storySound(request: JsonObject): Soundtrack? {
        if (!DesktopStoryTools.hasSound(request)) return null
        val sound = DesktopStoryTools.sound(request) ?: fail(R.string.desktop_error_bad_request)
        val prefs = musicOn()
        return try {
            Soundtrack(MusicServer(prefs.url, prefs.token).audio(sound.track, musicDir) {}, sound.clip)
        } catch (e: IOException) {
            throw musicError(e, file = true)
        }
    }

    /** Durchsichtiges Bild über einem Video (Stufe 68), fertig gezeichnet vom Computer; null = keins mitgeschickt. */
    private suspend fun storyOverlay(request: JsonObject): Bitmap? {
        val id = request.str(DesktopStoryTools.OVERLAY)?.let { it.takeIf(UPLOAD_ID::matches) ?: fail(R.string.desktop_error_upload) } ?: return null
        val file = uploadedFile(id, request.long(DesktopStoryTools.OVERLAY_SIZE))
        return try {
            withContext(Dispatchers.IO) { runCatching { OrientedImages.decode(file, DesktopStoryTools.OVERLAY_MAX_SIDE) }.getOrNull() } ?: fail(R.string.desktop_error_image)
        } finally {
            file.parentFile?.deleteRecursively()
        }
    }

    /**
     * „Status-Datenschutz“ vom Computer (Stufe 18, [DesktopStories]): geprüft und gespeichert wie in StoryPrivacyScreen
     * (SettingsRepository.setStoryPrivacy, samt Abgleich mit den eigenen Geräten), mit `allowSave` auch Speichern und
     * Weiterleiten. Angeboten werden dort die gespeicherten,
     * nicht blockierten Kontakte – dieselben wie in „contacts“ ohne `blocked`.
     */
    private suspend fun storyPrivacySet(request: JsonObject): JsonObject {
        val change = DesktopStories.privacyChange(request) ?: fail(R.string.desktop_error_bad_request)
        val s = settings.settings.value
        val stored = if (change.mode == eu.threedns.meshup.data.StoryPrivacy.ONLY) s.storyOnly else s.storyExcept
        val offered = if (change.keys == null) emptySet() else repo.savedContacts().first().filter { !it.blocked }.mapTo(HashSet()) { it.key }
        settings.setStoryPrivacy(change.mode, DesktopStories.privacyKeys(change, stored, offered))
        DesktopStories.allowSaveOf(request)?.takeIf { it != s.storyAllowSave }?.let { settings.setStoryAllowSave(it) }
        return obj()
    }

    // ---------------------------------------------------------------- Feed (Stufe 62, DesktopFeeds)

    private fun feedRepo(): eu.threedns.meshup.data.FeedRepository = feeds ?: fail(R.string.desktop_error_phone_only)

    /**
     * Ereignis „feed“ (Stufe 62): beim Verbinden und bei jeder Änderung an Beiträgen, Kommentaren, Reaktionen oder am Folgen –
     * mit der Zahl neuer fremder Beiträge seit dem letzten Blick. Der Computer holt die offene Ansicht dann neu.
     */
    suspend fun pushFeed(session: Session) {
        val f = feeds ?: return
        // Die Zeitleiste (ein Eintrag genügt) und die Personen melden jede Änderung an den Tabellen des Feeds.
        // Stufe 64: auch die Einstellungen (Videos in der Karte von selbst abspielen).
        // Stufe 65: auch die geplanten Beiträge (Liste „Geplant“ im eigenen Feed).
        // Stufe 66: auch, wenn eine Datei des Feeds (Video, GIF, Foto in hoher Qualität) hier fertig geladen ist – erst dann
        // stimmt `ready` am Video bzw. `full.ready` am Foto, und die Karte am Computer zieht nach.
        val planned = combine(combine(f.observeNew(), f.observeTimeline(1), f.observePeople(), f.prefs) { new, _, _, _ -> new }, f.scheduled) { new, _ -> new }
        combine(planned, db.files().observeFeedComplete().distinctUntilChanged()) { new, _ -> new }
            .paced()
            .collect { session.send(DesktopFeeds.event(it)) }
    }

    /** Hinweise des Feeds (Stufe 63, [DesktopFeeds.NOTICE]) für die verbundenen Computer; ohne Computer verfallen sie. */
    private val feedNotices = kotlinx.coroutines.flow.MutableSharedFlow<DesktopFeeds.Notice>(extraBufferCapacity = 32, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

    /** Hinweis aus FeedRepository (wie Notifier.notifyFeed, AppContainer) an die Computer weitergeben. */
    fun feedNotice(notice: DesktopFeeds.Notice) {
        feedNotices.tryEmit(notice)
    }

    /**
     * Ereignis „feedNotice“ (Stufe 63): neuer Follower, Kommentar, Antwort, Reaktion, Erwähnung – der Computer zeigt dazu eine
     * Benachrichtigung nach seinen eigenen Einstellungen. Nur was während der Verbindung geschieht.
     */
    suspend fun pushFeedNotices(session: Session) {
        if (feeds == null) return
        feedNotices.collect { n ->
            runCatching { DesktopFeeds.noticeJson(n, feedFaces().face(n.actor, n.name), session::register)?.let { session.send(it) } }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else Log.w(TAG, "Feed-Hinweis an den Computer", it) }
        }
    }

    /** Läuft im Bereich der Verknüpfung zu Ende, auch wenn der Computer die Verbindung verliert (wie in der App im App-Bereich). */
    private suspend fun <T> feedJob(block: suspend () -> T): T = scope.async { block() }.await()

    /** Namen und Bilder für den Feed wie ui.feed.FeedLists.person: ich, ein Kontakt, sonst der Name laut Beitrag bzw. die Kurz-ID. */
    private inner class FeedFaces(val myKey: String, val contacts: Map<String, ContactEntity>) {
        private val me = settings.profile.value

        fun face(key: String, hint: String?): DesktopFeeds.Face =
            eu.threedns.meshup.ui.feed.FeedLists.person(key, myKey, me, contacts, hint).let { DesktopFeeds.Face(it.name, it.avatarPath, isContact(key)) }

        /** Gespeicherter, nicht blockierter Kontakt – für ihn gibt es „Profil öffnen“ und den Chat. */
        fun isContact(key: String): Boolean = contacts[key]?.let { it.saved && !it.blocked } == true

        /** Stufe 63: Ist die Datei des Beitrags ein GIF, steht er als `gif` statt als `video` da (wie FeedParts.FeedVideo). */
        suspend fun post(session: Session, p: eu.threedns.meshup.data.db.FeedPostEntity): JsonObject {
            val file = p.fileId?.let { db.files().get(it) }
            val gif = file?.takeIf { eu.threedns.meshup.files.GifMedia.isGifFile(it.mime) }
            // Stufe 64: Liegt das Video hier ganz vor, kann es am Computer in der Karte laufen (wie FeedParts.FeedVideo).
            val ready = file != null && gif == null && (file.complete || file.own) && file.mime.startsWith("video/")
            // Stufe 65: die Dateien der Fotos in hoher Qualität – der Computer zeigt sie, sobald sie hier ganz vorliegen.
            val photos = eu.threedns.meshup.data.Feeds.decodeFiles(p.photoFiles).map { id ->
                db.files().get(id)?.let { DesktopFeeds.PhotoFile(ready = it.complete || it.own, size = it.size) }
            }
            return DesktopFeeds.postJson(p, myKey, ::face, session::register, gifSize = gif?.size, videoReady = ready, videoSize = file?.size ?: 0, photoFiles = photos)
        }

        /** Stufe 65: die geplanten Beiträge für die Liste „Geplant“ ([DesktopFeeds.SCHEDULED], am eigenen Konto auch an [DesktopFeeds.AUTHOR]). */
        suspend fun scheduled(session: Session): JsonArray {
            val f = feedRepo()
            return JsonArray(f.scheduled.first().map { DesktopFeeds.scheduledJson(it, f.scheduledThumb(it.id)?.let(session::register)) })
        }

        suspend fun posts(session: Session, list: List<eu.threedns.meshup.data.db.FeedPostEntity>): JsonArray = JsonArray(list.map { post(session, it) })

        fun person(session: Session, key: String, state: eu.threedns.meshup.data.db.FeedPersonEntity?): JsonObject =
            DesktopFeeds.personJson(key, myKey, face(key, null), state, isContact(key), session::register)
    }

    private suspend fun feedFaces(): FeedFaces = FeedFaces(feedRepo().myKey, repo.allContacts().first().associateBy { it.key })

    /** Der Beitrag aus `author` + `post` – er selbst oder ein Abbild, mit dem ihn jemand geteilt hat. */
    private suspend fun feedPostOf(request: JsonObject): eu.threedns.meshup.data.db.FeedPostEntity {
        val ref = DesktopFeeds.ref(request) ?: fail(R.string.desktop_error_bad_request)
        return feedRepo().resolve(ref.author, ref.id) ?: fail(R.string.desktop_error_message_not_found)
    }

    private suspend fun feed(session: Session, request: JsonObject): JsonObject {
        val f = feedRepo()
        return when (DesktopFeeds.action(request) ?: fail(R.string.desktop_error_bad_request)) {
            DesktopFeeds.TIMELINE -> {
                val faces = feedFaces()
                val all = f.observeTimeline().first()
                // Hashtag und (Stufe 64) Suchtext fragen die Datenbank wie in der App (FeedViewModel.timeline).
                val tag = DesktopFeeds.tag(request)
                val query = DesktopFeeds.query(request)
                val shown = if (tag == null && query == null) all else f.observeFiltered(tag, query, eu.threedns.meshup.data.FeedRepository.TIMELINE_LIMIT).first()
                val (posts, more) = DesktopFeeds.page(shown, DesktopFeeds.cursor(request), DesktopFeeds.limit(request))
                obj(
                    "posts" to faces.posts(session, posts),
                    "more" to more,
                    "tags" to JsonArray(eu.threedns.meshup.data.Feeds.topTags(all.map { it.text }, DesktopFeeds.TOP_TAGS).map(::JsonPrimitive)),
                    "new" to f.observeNew().first(),
                    // Stufe 64.
                    "requests" to eu.threedns.meshup.ui.feed.FeedLists.requests(f.observePeople().first()).size,
                    "autoplay" to f.prefs.value.autoplayVideos,
                )
            }
            DesktopFeeds.AUTHOR -> {
                val key = DesktopFeeds.key(request) ?: fail(R.string.desktop_error_bad_request)
                val faces = feedFaces()
                val people = f.observePeople().first()
                val (posts, more) = DesktopFeeds.page(f.observeByAuthor(key).first(), DesktopFeeds.cursor(request), DesktopFeeds.limit(request))
                val mine = key == f.myKey
                obj(
                    "person" to faces.person(session, key, people.firstOrNull { it.key == key }),
                    "posts" to faces.posts(session, posts),
                    "more" to more,
                    "followers" to if (mine) eu.threedns.meshup.ui.feed.FeedLists.followers(people).size else null,
                    "following" to if (mine) eu.threedns.meshup.ui.feed.FeedLists.following(people).size else null,
                    // Stufe 64.
                    "requests" to if (mine) eu.threedns.meshup.ui.feed.FeedLists.requests(people).size else null,
                    "autoplay" to f.prefs.value.autoplayVideos,
                    // Stufe 65: Liste „Geplant“ im eigenen Feed (wie FeedProfileScreen).
                    "scheduled" to if (mine) faces.scheduled(session) else null,
                    "exactAlarms" to if (mine) scheduler.canScheduleExact() else null,
                )
            }
            DesktopFeeds.POST -> {
                val ref = DesktopFeeds.ref(request) ?: fail(R.string.desktop_error_bad_request)
                val faces = feedFaces()
                // Liegt er hier nicht (gelöscht, oder ich folge dem Verfasser nicht): der Weg zu dessen Feed, wie in der App.
                val row = f.resolve(ref.author, ref.id)
                    ?: return obj("found" to false, "person" to faces.person(session, ref.author, f.observePeople().first().firstOrNull { it.key == ref.author }))
                val target = eu.threedns.meshup.data.Feeds.target(row)
                obj(
                    "found" to true,
                    "post" to faces.post(session, row),
                    "replies" to faces.posts(session, f.observeReplies(target.author, target.id).first()),
                    "autoplay" to f.prefs.value.autoplayVideos,
                )
            }
            DesktopFeeds.PEOPLE -> {
                val faces = feedFaces()
                val people = f.observePeople().first().associateBy { it.key }
                val lists = eu.threedns.meshup.ui.feed.FeedLists
                fun list(keys: List<String>, byName: Boolean = true) =
                    JsonArray((if (byName) keys.sortedBy { faces.face(it, null).name.lowercase() } else keys).map { faces.person(session, it, people[it]) })
                obj(
                    "following" to list(lists.following(people.values)),
                    "followers" to list(lists.followers(people.values)),
                    "suggestions" to list(lists.suggestions(faces.contacts.values, people, f.myKey), byName = false),
                    "muted" to list(lists.muted(people.values)),
                    "policy" to DesktopFeeds.policyName(f.followPolicy.value),
                    // Stufe 64: offene Folge-Anfragen, neueste zuerst (wie über den Followern in FeedPeopleScreen).
                    "requests" to list(lists.requests(people.values), byName = false),
                )
            }
            DesktopFeeds.SEND -> feedSend(request)
            DesktopFeeds.REACT -> {
                val row = feedPostOf(request)
                val emoji = DesktopFeeds.reaction(request)
                feedJob { f.setReaction(row, emoji) }
                obj()
            }
            DesktopFeeds.BOOST -> {
                val row = feedPostOf(request)
                // Stufe 64: mit eigenem Text (`comment`) – er steht bei den Followern über dem Original.
                val comment = request.str("comment")
                obj("post" to (feedJob { f.boost(row, comment) } ?: fail(R.string.desktop_error_not_allowed)))
            }
            DesktopFeeds.DELETE -> {
                val id = request.str("post")?.takeIf(eu.threedns.meshup.data.Feeds::validId) ?: fail(R.string.desktop_error_bad_request)
                // Ohne `author` ein eigener Beitrag bzw. Kommentar; mit dem Konto eines anderen dessen Kommentar unter einem eigenen
                // Beitrag (FeedRepository.removeComment, wie FeedViewModel.delete).
                val author = when (val raw = request.str("author")) {
                    null -> f.myKey
                    else -> raw.takeIf(eu.threedns.meshup.data.Feeds::validKey) ?: fail(R.string.desktop_error_bad_request)
                }
                val row = f.get(author, id) ?: fail(R.string.desktop_error_message_not_found)
                if (!DesktopFeeds.canDelete(row, f.myKey)) fail(R.string.desktop_error_not_allowed)
                feedJob { if (author == f.myKey) f.delete(id) else f.removeComment(row) }
                obj()
            }
            DesktopFeeds.FOLLOW -> {
                val key = DesktopFeeds.key(request) ?: fail(R.string.desktop_error_bad_request)
                val follow = request.bool("follow") != false
                feedJob { if (follow) f.follow(key) else f.unfollow(key) }
                obj()
            }
            DesktopFeeds.REMOVE_FOLLOWER -> {
                f.removeFollower(DesktopFeeds.key(request) ?: fail(R.string.desktop_error_bad_request))
                obj()
            }
            DesktopFeeds.MUTE -> {
                f.setMuted(DesktopFeeds.key(request) ?: fail(R.string.desktop_error_bad_request), request.bool("muted") != false)
                obj()
            }
            DesktopFeeds.SHARE -> feedShare(request)
            DesktopFeeds.LIKERS -> {
                val id = request.str("post")?.takeIf(eu.threedns.meshup.data.Feeds::validId) ?: fail(R.string.desktop_error_bad_request)
                val faces = feedFaces()
                obj("likers" to JsonArray(f.observeLikers(id).first().map { DesktopFeeds.likerJson(it, faces.face(it.likerKey, null), session::register) }))
            }
            DesktopFeeds.SEEN -> {
                f.markSeen()
                obj()
            }
            DesktopFeeds.POLICY -> {
                f.setFollowPolicy(DesktopFeeds.policy(request) ?: fail(R.string.desktop_error_bad_request))
                obj()
            }
            // Stufe 63: Text eines eigenen Beitrags bzw. Kommentars ändern (wie „Bearbeiten“ in der App).
            DesktopFeeds.EDIT -> {
                val id = request.str("post")?.takeIf(eu.threedns.meshup.data.Feeds::validId) ?: fail(R.string.desktop_error_bad_request)
                val row = f.get(f.myKey, id) ?: fail(R.string.desktop_error_message_not_found)
                if (!DesktopFeeds.canEdit(row, f.myKey)) fail(R.string.desktop_error_not_allowed)
                val text = request.str("text")
                // Ohne Text muss etwas anderes zu zeigen bleiben.
                if (eu.threedns.meshup.data.Feeds.cleanText(text) == null && row.mediaPath == null && row.fileId == null) fail(R.string.desktop_error_no_text)
                // Die Erwähnungen gelten für den neuen Text (`mentions` wie bei „send“); false = nichts geändert – kein Fehler.
                val mentions = DesktopMentions.parse(request)
                feedJob { f.edit(id, text, mentions) }
                obj()
            }
            // Stufe 63: wen ich erwähnen kann – meine Follower (wie die Vorschläge in FeedComposeScreen).
            DesktopFeeds.MENTIONABLE -> {
                val faces = feedFaces()
                val people = f.observePeople().first().associateBy { it.key }
                val keys = eu.threedns.meshup.ui.feed.FeedLists.followers(people.values).filter { faces.contacts[it]?.blocked != true }
                obj("people" to JsonArray(keys.sortedBy { faces.face(it, null).name.lowercase() }.map { faces.person(session, it, people[it]) }))
            }
            // Stufe 64: offene Folge-Anfrage annehmen bzw. ablehnen (wie „Annehmen“/„Ablehnen“ unter Personen → Follower).
            DesktopFeeds.ANSWER_REQUEST -> {
                val key = DesktopFeeds.key(request) ?: fail(R.string.desktop_error_bad_request)
                val accept = request.bool("accept") ?: fail(R.string.desktop_error_bad_request)
                feedJob { f.answerRequest(key, accept) }
                obj()
            }
            // Stufe 64: mein „Folge mir“-Link (FeedViewModel.followLink) – der Computer zeigt ihn als Link und QR-Code.
            DesktopFeeds.FOLLOW_LINK -> {
                val s = settings.settings.value
                obj("link" to DesktopFeeds.followLink(f.myKey, settings.profile.value.name, eu.threedns.meshup.mesh.NodeHints.advertised(s.meshNodesEnabled, s.meshNodes)))
            }
            // Stufe 64: Einstellungen des Feeds am Handy (ui.feed.FeedSettingsScreen).
            DesktopFeeds.PREFS -> DesktopFeeds.prefsJson(f.prefs.value, f.followPolicy.value)
            DesktopFeeds.SET_PREFS -> {
                val next = DesktopFeeds.prefsChange(request, f.prefs.value) ?: fail(R.string.desktop_error_bad_request)
                f.setPrefs { next }
                DesktopFeeds.prefsJson(next, f.followPolicy.value)
            }
            // Stufe 64: der angefangene neue Beitrag – derselbe Entwurf wie in der App.
            DesktopFeeds.DRAFT -> obj("text" to withContext(Dispatchers.IO) { f.draft() })
            DesktopFeeds.SAVE_DRAFT -> {
                f.saveDraft(request.str("text").orEmpty())
                obj()
            }
            // Stufe 64: Konto blockieren wie FeedViewModel.block – der Feed räumt danach selbst auf (AppContainer → onBlocked).
            DesktopFeeds.BLOCK -> {
                val key = DesktopFeeds.key(request) ?: fail(R.string.desktop_error_bad_request)
                if (key == f.myKey) fail(R.string.desktop_error_not_allowed)
                feedJob { repo.setBlocked(key, true) }
                obj()
            }
            // Stufe 65: in einer Umfrage abstimmen (wie die Zeilen in FeedParts.FeedPoll) – an einem Abbild gilt es dem Original.
            DesktopFeeds.VOTE -> {
                val row = feedPostOf(request)
                val options = eu.threedns.meshup.data.Feeds.decodeOptions(row.pollOptions).size
                if (options == 0) fail(R.string.desktop_error_not_allowed)
                // Stufe 66: `options` = die ganze Stimme (Mehrfachauswahl); `option` wie bisher eine Antwort bzw. keine.
                val mask = DesktopFeeds.voteMask(request, options, row.pollMulti) ?: fail(R.string.desktop_error_bad_request)
                obj("changed" to feedJob { f.vote(row, mask) })
            }
            // Stufe 66: die Umfrage an meinem Beitrag vorzeitig beenden (wie ⋮ → „Umfrage beenden“ in der App).
            DesktopFeeds.END_POLL -> {
                val row = feedOwnPoll(request)
                obj("ended" to feedJob { f.endPoll(row.id) })
            }
            // Stufe 66: wer an meinem Beitrag wie abgestimmt hat (wie FeedParts.FeedVotersSheet) – das hat nur der Verfasser.
            DesktopFeeds.VOTERS -> {
                val row = feedOwnPoll(request)
                val faces = feedFaces()
                DesktopFeeds.votersJson(row, f.observeVotes(row.id).first(), { faces.face(it, null) }, session::register)
            }
            // Stufe 66: geplanten Beitrag ändern (wie „Bearbeiten“ in der Liste „Geplant“ der App).
            DesktopFeeds.EDIT_SCHEDULED -> feedSchedule(request, edit = true)
            // Stufe 65: geplante Beiträge (FeedRepository.schedule, wie „Später posten“ und die Liste „Geplant“ der App).
            DesktopFeeds.SCHEDULE -> feedSchedule(request)
            DesktopFeeds.SCHEDULED -> obj("scheduled" to feedFaces().scheduled(session), "exactAlarms" to scheduler.canScheduleExact())
            DesktopFeeds.CANCEL_SCHEDULED -> {
                val id = DesktopFeeds.scheduledId(request) ?: fail(R.string.desktop_error_bad_request)
                feedJob { f.cancelScheduled(id) }
                obj()
            }
            DesktopFeeds.POST_SCHEDULED -> {
                val id = DesktopFeeds.scheduledId(request) ?: fail(R.string.desktop_error_bad_request)
                // false: Es gibt ihn nicht (mehr) bzw. er geht gerade schon raus.
                if (!feedJob { f.postScheduledNow(id) }) fail(R.string.desktop_error_send_failed)
                obj()
            }
            else -> fail(R.string.desktop_error_bad_request)
        }
    }

    /** Umfrage aus `poll` ([DesktopFeeds.pollOf]) für einen neuen Beitrag: nur mit Text und nicht an einem Kommentar. */
    private fun feedPollOf(request: JsonObject, text: String?, comment: Boolean): DesktopFeeds.PollDraft? {
        val draft = DesktopFeeds.pollOf(request) ?: return null
        if (draft == DesktopFeeds.INVALID_POLL || comment) fail(R.string.desktop_error_bad_request)
        if (eu.threedns.meshup.data.Feeds.cleanText(text) == null) fail(R.string.desktop_error_no_text)
        return draft
    }

    /** Mein Beitrag aus `post`, an dem eine Umfrage hängt ([DesktopFeeds.END_POLL], [DesktopFeeds.VOTERS]) – sonst NOT_ALLOWED. */
    private suspend fun feedOwnPoll(request: JsonObject): eu.threedns.meshup.data.db.FeedPostEntity {
        val f = feedRepo()
        val id = request.str("post")?.takeIf(eu.threedns.meshup.data.Feeds::validId) ?: fail(R.string.desktop_error_bad_request)
        val row = f.get(f.myKey, id) ?: fail(R.string.desktop_error_message_not_found)
        if (!DesktopFeeds.ownPoll(row, f.myKey)) fail(R.string.desktop_error_not_allowed)
        return row
    }

    /**
     * Beitrag vom Computer planen ([DesktopFeeds.SCHEDULE]) wie „Später posten“ der App (FeedRepository.schedule): Text, bis zu
     * vier Fotos oder ein Video bzw. GIF (mit Ausschnitt), eine Umfrage. Die Uploads werden in den App-Speicher kopiert
     * (ScheduledFiles) und sind danach weg; verkleinert, umgewandelt und gepostet wird zum Zeitpunkt.
     *
     * [edit] (Stufe 66, [DesktopFeeds.EDIT_SCHEDULED]): den geplanten Beitrag `scheduled` ändern. Ohne Uploads an Ort und
     * Stelle – seine Kopien bleiben (`media: "keep"`) oder fallen weg (`"none"`), FeedRepository.updateScheduled; mit
     * Uploads ersetzt der neue Plan den alten (FeedRepository.schedule mit `replaces`, wie der Editor der App).
     */
    private suspend fun feedSchedule(request: JsonObject, edit: Boolean = false): JsonObject {
        val f = feedRepo()
        val replaces = if (edit) DesktopFeeds.scheduledId(request) ?: fail(R.string.desktop_error_bad_request) else null
        val keep = if (edit) DesktopFeeds.scheduledMedia(request) ?: fail(R.string.desktop_error_bad_request) else null
        val at = DesktopFeeds.scheduleAt(request) ?: fail(R.string.sched_error_time)
        if (!Scheduling.isValid(at, System.currentTimeMillis())) fail(R.string.sched_error_time)
        // Geplant wird nur ein Beitrag, kein Kommentar.
        if (DesktopFeeds.nestedRef(request, "reply") != null) fail(R.string.desktop_error_bad_request)
        val uploads = DesktopFeeds.uploads(request) ?: fail(R.string.desktop_error_bad_request)
        val text = request.str("text").orEmpty()
        val mentions = DesktopMentions.parse(request)
        val poll = feedPollOf(request, text, comment = false)
        if (replaces != null && uploads.isEmpty()) {
            // Gibt es ihn nicht mehr bzw. geht er gerade raus, bleibt alles, wie es ist.
            val old = f.scheduledDraft(replaces) ?: fail(R.string.desktop_error_send_failed)
            val keepMedia = keep == DesktopFeeds.MEDIA_KEEP
            if (!(keepMedia && old.content.hasMedia) && eu.threedns.meshup.data.Feeds.cleanText(text) == null) fail(R.string.desktop_error_no_text)
            val done = feedJob { f.updateScheduled(replaces, text, at, mentions, poll?.options.orEmpty(), poll?.days ?: 0, poll?.multi == true, keepMedia) }
            if (!done) fail(R.string.desktop_error_send_failed)
            return obj("scheduled" to replaces)
        }
        if (uploads.isEmpty() && eu.threedns.meshup.data.Feeds.cleanText(text) == null) fail(R.string.desktop_error_no_text)
        val files = ArrayList<File>()
        try {
            uploads.forEach { files += uploadedFile(it.id.takeIf(UPLOAD_ID::matches) ?: fail(R.string.desktop_error_upload), it.size) }
            val first = files.firstOrNull()
            val head = first?.let { withContext(Dispatchers.IO) { runCatching { head(it) }.getOrDefault(ByteArray(0)) } } ?: ByteArray(0)
            val video = first != null && DesktopStories.isVideo(uploads.first().mime, head)
            val gif = first != null && !video && files.size == 1 && DesktopFeeds.isGif(uploads.first().mime, head)
            // Ein Beitrag hat Fotos oder ein Video, nicht beides.
            if (video && files.size > 1) fail(R.string.desktop_error_bad_request)
            val clip = if (video) trimOf(request, first!!, video = true, maxMs = eu.threedns.meshup.data.Feeds.MAX_VIDEO_MS) else null
            val id = try {
                feedJob {
                    f.schedule(
                        text, at,
                        images = if (video || gif) emptyList() else files.map { Uri.fromFile(it) },
                        video = first?.takeIf { video || gif }?.let { Uri.fromFile(it) },
                        gif = gif,
                        clip = clip,
                        mentions = mentions,
                        pollOptions = poll?.options.orEmpty(),
                        pollDays = poll?.days ?: 0,
                        pollMulti = poll?.multi == true,
                        replaces = replaces,
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Beitrag vom Computer nicht geplant", e)
                fail(R.string.desktop_error_upload)
            }
            return obj("scheduled" to (id ?: fail(R.string.desktop_error_send_failed)))
        } finally {
            files.forEach { it.parentFile?.deleteRecursively() }
        }
    }

    /**
     * Neuer Beitrag bzw. Kommentar vom Computer ([DesktopFeeds.SEND]) – derselbe Weg wie „Posten“ in der App
     * (FeedRepository.post bzw. postVideo): Fotos werden verkleinert, bis alle in einen Umschlag passen; ein Video wird
     * umgewandelt wie ein Videostatus und läuft dabei unter dem Vordergrunddienst weiter, auch wenn der Computer nicht mehr wartet.
     */
    private suspend fun feedSend(request: JsonObject): JsonObject {
        val f = feedRepo()
        val reply = DesktopFeeds.nestedRef(request, "reply")
        val quote = DesktopFeeds.nestedRef(request, "quote")
        if (reply == DesktopFeeds.INVALID || quote == DesktopFeeds.INVALID) fail(R.string.desktop_error_bad_request)
        val uploads = DesktopFeeds.uploads(request) ?: fail(R.string.desktop_error_bad_request)
        val text = request.str("text")
        // Stufe 63: Erwähnungen im Text (auch mit Video oder GIF, wie in der App) – wer mir nicht folgt, bleibt Text.
        val mentions = DesktopMentions.parse(request)
        // Stufe 65: Umfrage am Beitrag (`poll`) – ihr Ende zählt ab jetzt.
        val poll = feedPollOf(request, text, comment = reply != null)?.let { eu.threedns.meshup.data.Feeds.newPoll(it.options, it.days, System.currentTimeMillis(), it.multi) }
        if (uploads.isEmpty()) {
            if (eu.threedns.meshup.data.Feeds.cleanText(text) == null) fail(R.string.desktop_error_no_text)
            return obj("post" to (feedJob { f.post(text, reply = reply, quote = quote, mentions = mentions, poll = poll) } ?: fail(R.string.desktop_error_send_failed)))
        }
        val files = ArrayList<File>()
        var kept = false
        try {
            uploads.forEach { files += uploadedFile(it.id.takeIf(UPLOAD_ID::matches) ?: fail(R.string.desktop_error_upload), it.size) }
            val first = files.first()
            val head = withContext(Dispatchers.IO) { runCatching { head(first) }.getOrDefault(ByteArray(0)) }
            if (DesktopStories.isVideo(uploads.first().mime, head)) {
                // Ein Beitrag hat Fotos oder ein Video, nicht beides.
                if (files.size > 1) fail(R.string.desktop_error_bad_request)
                // Stufe 63: nur ein Ausschnitt (trimStartMs/trimEndMs) – geprüft, bevor umgewandelt wird.
                val clip = trimOf(request, first, video = true, maxMs = eu.threedns.meshup.data.Feeds.MAX_VIDEO_MS)
                kept = true
                return obj("post" to feedVideo(f, first, text, reply, quote, clip, mentions, poll))
            }
            // Stufe 63: eine einzelne GIF-Datei geht unverändert mit und läuft in Schleife (ist sie gar keine Animation oder zu
            // groß, macht FeedRepository.postGif ein gewöhnliches Foto daraus).
            val gif = files.size == 1 && DesktopFeeds.isGif(uploads.first().mime, head)
            val id = try {
                feedJob {
                    if (gif) f.postGif(text, Uri.fromFile(first), reply, quote, mentions, poll)
                    else f.post(text, files.map { Uri.fromFile(it) }, reply = reply, quote = quote, mentions = mentions, poll = poll)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Beitrag vom Computer nicht gepostet", e)
                fail(R.string.desktop_error_image)
            }
            return obj("post" to (id ?: fail(R.string.desktop_error_send_failed)))
        } finally {
            if (!kept) files.forEach { it.parentFile?.deleteRecursively() }
        }
    }

    /** Video-Beitrag vom Computer wie [storyVideo]: Fehler VIDEO (nicht lesbar), SEND_FAILED (gescheitert bzw. am Handy abgebrochen). */
    private suspend fun feedVideo(
        f: eu.threedns.meshup.data.FeedRepository,
        file: File,
        text: String?,
        reply: eu.threedns.meshup.mesh.protocol.FeedRef?,
        quote: eu.threedns.meshup.mesh.protocol.FeedRef?,
        clip: ClipRange? = null,
        mentions: List<eu.threedns.meshup.mesh.protocol.Mention> = emptyList(),
        poll: eu.threedns.meshup.mesh.protocol.FeedPoll? = null,
    ): String {
        val posting = scope.async {
            try {
                f.postVideo(text, Uri.fromFile(file), reply, quote, clip, mentions, poll)
            } finally {
                file.parentFile?.deleteRecursively()
            }
        }
        val id = try {
            posting.await()
        } catch (e: kotlinx.coroutines.CancellationException) {
            // Die Verbindung ist weg: weiterwerfen (das Video wird trotzdem fertig); sonst wurde das Posten selbst beendet.
            currentCoroutineContext().ensureActive()
            fail(R.string.desktop_error_send_failed)
        } catch (e: eu.threedns.meshup.files.PreparationCancelledException) {
            throw DesktopError(ERROR_CODES.getValue(R.string.desktop_error_send_failed), e.message)
        } catch (e: Exception) {
            Log.w(TAG, "Video-Beitrag vom Computer nicht gepostet", e)
            fail(R.string.desktop_error_send_failed)
        }
        return id ?: fail(R.string.desktop_error_video)
    }

    /**
     * Beitrag in Chats teilen ([DesktopFeeds.SHARE]) wie „In Chat teilen“ der App: eine gewöhnliche Nachricht, deren Text nur der
     * Link ist, mit Linkvorschau (FeedRepository.shareMessage). Ziele aus „forwardTargets“ – wer noch keinen Chat hat, bekommt
     * ihn; wie in der App nicht in Broadcast-Listen, verlassene Chats und Chats unter einem Pseudonym (der Link nennt das Konto).
     */
    private suspend fun feedShare(request: JsonObject): JsonObject {
        val f = feedRepo()
        val row = feedPostOf(request)
        val picker = forwardPicker("")
        val resolved = PickerSources.resolve(repo, db, DesktopProtocol.forwardIds(targetsOf(request), picker.all.map { it.id }), picker.all)
        val (text, link) = f.shareMessage(row)
        var sent = 0
        var skipped = 0
        for (id in resolved.conversations) {
            val c = repo.getConversation(id)
            if (c == null || c.locked || !c.active || c.selfKey != null || c.type == ConversationType.BROADCAST) {
                skipped++
                continue
            }
            val ok = runCatching { repo.sendText(id, text, link = link, latePreview = false, keepDraft = true) }
                .onFailure { Log.w(TAG, "Beitrag nicht in den Chat geteilt", it) }
                .getOrNull() != null
            if (ok) sent++ else skipped++
        }
        return DesktopProtocol.forwardResult(sent, skipped, null, sent, resolved.failed)
    }

    /** Foto richtig gedreht (EXIF bzw. HEIF), auf höchstens [STORY_MAX_SIDE] Pixel verkleinert. */
    private fun decodeScaled(file: File): Bitmap? = runCatching { OrientedImages.decode(file, STORY_MAX_SIDE) }.getOrNull()

    // ---------------------------------------------------------------- Hilfen

    private fun chatOf(request: JsonObject): String = request.str("chat") ?: fail(R.string.desktop_error_chat_missing)

    private fun messageOf(request: JsonObject): String = request.str("message") ?: fail(R.string.desktop_error_message_missing)

    /** Kennung einer geplanten Nachricht – als „scheduled“, denn „id“ ist die Nummer der Anfrage. */
    private fun scheduledOf(request: JsonObject): String = request.str("scheduled") ?: fail(R.string.desktop_error_message_missing)

    private fun keyOf(request: JsonObject): String =
        request.str("key")?.takeIf { KEY.matches(it) } ?: fail(R.string.desktop_error_contact_missing)

    private fun uploadIdOf(request: JsonObject): String =
        request.str("upload")?.takeIf { UPLOAD_ID.matches(it) } ?: fail(R.string.desktop_error_upload)

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    companion object {
        private const val TAG = "DesktopApi"

        /** Wetter bzw. Musik antworteten nicht (Stufe 68) – der Text sagt, warum. */
        private const val TOOL_FAILED = "TOOL_FAILED"

        /** Der Computer wartet 20 s auf eine Antwort – vorher sagt das Handy selbst, dass der Dienst nicht antwortet (Stufe 68). */
        private const val TOOL_TIMEOUT_MS = 18_000L

        /** So lange sucht „storyWeather“ `here` den Standort; der Rest der Zeit gehört dem Dienst. */
        private const val WEATHER_LOCATE_MS = 8_000L
        private const val PROGRESS_INTERVAL_MS = 300L
        private const val DEFAULT_LIMIT = 80
        private const val MAX_LIMIT = 300

        /** So weit zurück liest [olderThan] höchstens (Nachrichten eines Chats). */
        private const val MAX_SCAN = MAX_LIMIT * 256

        /** Höchstens so viele IDs je Abfrage (ältere SQLite: 999 Parameter). */
        private const val MAX_SQL_IDS = 500
        private const val AROUND_MARGIN = 30
        private const val MAX_AROUND = 2000
        private const val MAX_MEDIA = 8 * 1024 * 1024

        /** Bild, aus dem am Computer ein Sticker wird: größer wird es nicht in den Speicher gelesen. */
        private const val MAX_STICKER_SOURCE = 64L * 1024 * 1024

        /** Verkleinerte Fotos für den Computer („media“ mit preview): Grenzen der längsten Seite, Qualität, Ablage. */
        private const val PREVIEW_MIN_SIDE = 64
        private const val PREVIEW_MAX_SIDE = 1600
        private const val PREVIEW_QUALITY = 82
        private const val PREVIEW_DIR = "desktop-previews"
        private const val PREVIEW_CACHE_BYTES = 64L * 1024 * 1024
        private const val CHUNK_WAIT_MS = 10_000L
        private const val CHUNK_WAIT_STEP_MS = 500L
        private const val MAX_UPLOAD_CHUNK = 4 * 1024 * 1024
        private const val MAX_UPLOAD = 2L * 1024 * 1024 * 1024
        private const val UPLOAD_MAX_AGE_MS = 12 * 3600_000L
        private const val MAX_VOICE_MS = eu.threedns.meshup.audio.VoiceLimits.MAX_MS
        private const val MAX_WAVEFORM = 256
        private const val MAP_ZOOM = 15
        private const val MIN_QUERY = 2
        private const val MAX_TARGET_QUERY = 100
        private const val MAX_HITS = 200
        private const val STORY_MAX_SIDE = 2048
        /** Netz-Gruppen: Bilder so vieler Teilnehmer holt die Info höchstens auf einmal (in der Reihenfolge der Liste). */
        private const val MAX_INFO_AVATARS = 64
        /** So lange wartet die Info höchstens auf eben angestoßene Bilder der Teilnehmer. */
        private const val INFO_AVATAR_WAIT_MS = 2_000L
        private val KEY = Regex("^[0-9a-f]{64}$")
        /** Kontakt in einem anderen Netz (NetIds.ghost) – für „storyMute“ (P6). */
        private val NET_KEY = Regex("^x:[0-9a-f]{8}:[a-z0-9]{1,32}:[A-Za-z0-9._=\\-]{1,96}$")
        private val UPLOAD_ID = Regex("^[0-9A-Za-z-]{8,64}$")

        /**
         * Fehler für den Computer; dessen Oberfläche zeigt den Text an. Dazu ein fester Code (ab Stufe 4,
         * siehe [DesktopProtocol]) – etwa UNKNOWN_REQUEST, daran erkennt der Computer eine zu alte App.
         */
        fun fail(@StringRes message: Int): Nothing = throw DesktopError(ERROR_CODES[message] ?: "FAILED", Strings.get(message))

        /** Code je Fehlertext: Name der Ressource ohne „desktop_error_“, groß geschrieben (geprüft im Test). */
        internal val ERROR_CODES: Map<Int, String> by lazy {
            mapOf(
                R.string.desktop_error_unknown_request to "UNKNOWN_REQUEST",
                R.string.desktop_error_bad_request to "BAD_REQUEST",
                R.string.desktop_error_view_once to "VIEW_ONCE",
                R.string.desktop_error_chat_missing to "CHAT_MISSING",
                R.string.desktop_error_chat_not_allowed to "CHAT_NOT_ALLOWED",
                R.string.desktop_error_chat_not_found to "CHAT_NOT_FOUND",
                R.string.desktop_error_contact_missing to "CONTACT_MISSING",
                R.string.desktop_error_file_incomplete to "FILE_INCOMPLETE",
                R.string.desktop_error_file_missing to "FILE_MISSING",
                R.string.desktop_error_file_too_large to "FILE_TOO_LARGE",
                R.string.desktop_error_image to "IMAGE",
                R.string.desktop_error_list_not_found to "LIST_NOT_FOUND",
                R.string.desktop_error_locreq_closed to "LOCREQ_CLOSED",
                R.string.desktop_error_locreq_direct to "LOCREQ_DIRECT",
                R.string.desktop_error_locreq_open to "LOCREQ_OPEN",
                R.string.desktop_error_locreq_sharing to "LOCREQ_SHARING",
                R.string.desktop_error_maps_off to "MAPS_OFF",
                R.string.desktop_error_member_failed to "MEMBER_FAILED",
                R.string.desktop_error_message_missing to "MESSAGE_MISSING",
                R.string.desktop_error_message_not_found to "MESSAGE_NOT_FOUND",
                R.string.desktop_error_name_empty to "NAME_EMPTY",
                R.string.desktop_error_net_setting to "NET_SETTING",
                R.string.desktop_error_not_allowed to "NOT_ALLOWED",
                R.string.desktop_error_no_text to "NO_TEXT",
                R.string.desktop_error_phone_only to "PHONE_ONLY",
                R.string.desktop_error_poll_invalid to "POLL_INVALID",
                R.string.desktop_error_send_failed to "SEND_FAILED",
                R.string.desktop_error_start_failed to "START_FAILED",
                R.string.desktop_error_story_not_found to "STORY_NOT_FOUND",
                R.string.desktop_error_upload to "UPLOAD",
                R.string.desktop_error_video to "VIDEO",
                R.string.desktop_error_voice to "VOICE",
                R.string.desktop_error_weather_off to "WEATHER_OFF",
                R.string.desktop_error_music_off to "MUSIC_OFF",
                R.string.desktop_error_assistant_off to "ASSISTANT_OFF",
                R.string.desktop_error_assistant_missing to "ASSISTANT_MISSING",
            )
        }
    }
}
