package eu.threedns.meshup.integrations

import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.files.withWhiteBackground
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.networks.Networks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * KI-Assistent (Einstellungen → Erweitert): antwortet in den Chats, in denen ihn der Nutzer eingeschaltet hat – auch in Netz-Chats
 * (WhatsApp, Signal …) – mit dem Sprachmodell des eingetragenen Servers. Regeln: [AssistantRules].
 *
 * Er liest neue Nachrichten aus der Datenbank statt am Eingang mitzuhören: So gilt für MeshUp-, Netz- und eigene Nachrichten (auch
 * vom Computer) derselbe Weg, und nichts am Empfang hängt von ihm ab. Gesendet wird wie von Hand ([ChatRepository.sendText]).
 * Ist „Sprachnachrichten in Text“ an, antwortet er auch auf Gesprochenes: erst umwandeln ([Transcripts]), dann wie bei Text.
 * Nur auf dem Hauptgerät – sonst antwortete jedes eigene Gerät.
 */
class Assistant(
    private val db: AppDatabase,
    private val prefs: StateFlow<AssistantPrefs>,
    private val settings: SettingsRepository,
    private val repository: ChatRepository,
    private val networks: Networks,
    private val engine: () -> MeshEngine,
    private val isPrimary: () -> Boolean,
    private val isMine: (String) -> Boolean,
    private val transcripts: Transcripts,
    /** Lädt die Datei mit dieser Kennung (lange Sprachnachrichten kommen als Datei). */
    private val download: suspend (String) -> Unit,
    private val scope: CoroutineScope,
) {
    /** Letzter Fehlschlag, für die Einstellungsseite; null = zuletzt ging alles. */
    data class Problem(val at: Long, val failure: ServerFailure?, val detail: String, val limited: Boolean = false)

    private val _problem = MutableStateFlow<Problem?>(null)
    val problem: StateFlow<Problem?> = _problem.asStateFlow()

    private val running = AtomicInteger()

    /** Schreibt gerade eine Antwort – so lange bleibt die App wach (mesh.SleepPolicy). */
    val busy: Boolean get() = running.get() > 0

    private val locks = ConcurrentHashMap<String, Mutex>()
    private val limit = AssistantRules.Limit()

    /** Schon angesehene Nachrichten – jede wird genau einmal beurteilt. Nach einem Neustart sagt der Verlauf, was erledigt ist. */
    private val seen: MutableSet<String> = Collections.newSetFromMap(object : LinkedHashMap<String, Boolean>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 2_000
    })

    /** Aufnahmen langer Sprachnachrichten, die schon angefordert sind. */
    private val requested = HashSet<String>()

    fun start() {
        scope.launch {
            prefs.map { if (it.active) it.chats.keys.toList().sorted() else emptyList() }.distinctUntilChanged().collectLatest { ids ->
                if (ids.isEmpty()) return@collectLatest
                // Älteres als das Fenster beantwortet er ohnehin nicht (AssistantRules.fresh); neueste zuerst.
                db.messages().observeNewWords(ids.take(MAX_CHATS), System.currentTimeMillis() - AssistantRules.WINDOW_MS, WATCHED).collect { rows ->
                    if (isPrimary()) rows.asReversed().forEach { m ->
                        val id = AssistantRules.stableId(m)
                        if (id !in seen && consider(m)) seen += id
                    }
                }
            }
        }
    }

    /** Beurteilt [m]; false = geht noch nicht, die Aufnahme lädt erst. Ist sie da, ändert sich die Zeile und [m] kommt wieder. */
    private suspend fun consider(m: MessageEntity): Boolean {
        val p = prefs.value
        val chosen = p.chat(m.conversationId) ?: return true
        val conv = db.conversations().get(m.conversationId) ?: return true
        val mode = AssistantRules.mode(conv, chosen.mode)
        val toAssistant = m.replyToId?.takeUnless { m.replyFallback }?.let { db.messages().get(it) }?.let { it.outgoing && AssistantRules.isAnswer(it.text) } == true
        if (!AssistantRules.fresh(m, chosen.since, System.currentTimeMillis()) || !AssistantRules.triggers(m, mode, toAssistant, p.hears(m))) return true
        if (m.kind == MessageKind.VOICE && m.mediaPath == null) {
            val file = m.fileId ?: return true
            if (requested.add(file)) download(file)
            return false
        }
        val summoned = toAssistant || AssistantRules.called(m.text)
        // Ab jetzt wach bleiben, auch während der kurzen Wartezeit.
        running.incrementAndGet()
        scope.launch {
            try {
                if (!summoned) delay(AssistantRules.SETTLE_MS)
                locks.getOrPut(conv.id) { Mutex() }.withLock { withTimeoutOrNull(patience(prefs.value)) { answer(conv.id, m, summoned) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServerException) {
                Log.w(TAG, "Keine Antwort vom Sprachmodell: $e")
                _problem.value = Problem(System.currentTimeMillis(), e.failure, e.detail)
            } catch (e: Exception) {
                Log.w(TAG, "Antwort des Assistenten gescheitert", e)
                _problem.value = Problem(System.currentTimeMillis(), null, e.message.orEmpty())
            } finally {
                running.decrementAndGet()
            }
        }
        return true
    }

    /** So lange darf eine Antwort insgesamt dauern. */
    private fun patience(p: AssistantPrefs): Long = p.effort.patienceMs + EXTRA_MS + if (p.canTranscribe) Transcripts.PATIENCE_MS else 0

    /** [m], wie sie jetzt in der Datenbank steht; null = gelöscht. */
    private suspend fun current(m: MessageEntity): MessageEntity? =
        (db.messages().get(m.id) ?: m.netTxn?.let { db.net().byTxn(it) })?.takeUnless { it.deleted }

    /** [m], wie sie jetzt in der Datenbank steht, solange sie eine Antwort braucht; null = ausgeschaltet, gelöscht oder erledigt. */
    private suspend fun pending(m: MessageEntity, summoned: Boolean): MessageEntity? =
        if (prefs.value.mode(m.conversationId) == AssistantMode.OFF) null else current(m)?.takeUnless { settled(it, summoned) }

    private suspend fun answer(conversationId: String, trigger: MessageEntity, summoned: Boolean) {
        var m = pending(trigger, summoned) ?: return
        val conv = db.conversations().get(conversationId) ?: return
        val admin = conv.type == ConversationType.GROUP && db.groups().members(conv.id).any { it.admin && isMine(it.memberKey) }
        if (!AssistantRules.mayWrite(conv, admin)) return
        if (m.kind == MessageKind.VOICE) {
            // Stille oder Musik: Von selbst sagt er dazu nichts.
            val words = hear(m.mediaPath ?: return) ?: return
            if (words.isEmpty() && !summoned) return
            // Auch das dauert: Es kann sich inzwischen erledigt haben.
            m = pending(m, summoned) ?: return
        }
        val p = prefs.value
        if (!limit.take(conversationId, System.currentTimeMillis())) {
            Log.i(TAG, "Obergrenze je Stunde erreicht – keine Antwort in ${conversationId.take(8)}")
            _problem.value = Problem(System.currentTimeMillis(), null, "", limited = true)
            return
        }
        val typing = scope.launch { showTyping(conv) }
        val text = try {
            AssistantRules.message(ask(p, conv, m), settings.profile.value.name)
        } finally {
            typing.cancel()
            sendTyping(conv, false)
        }
        if (text == null) throw ServerException(ServerFailure.UNEXPECTED, "leere Antwort")
        _problem.value = null
        // Während das Modell schrieb: ausgeschaltet, zurückgezogen oder der Nutzer war schneller?
        val target = pending(m, summoned) ?: return
        repository.sendText(conversationId, text, replyTo = target.id, latePreview = false, keepDraft = true, thread = m.threadRootId)
    }

    private suspend fun ask(p: AssistantPrefs, conv: ConversationEntity, m: MessageEntity): String {
        val owner = settings.profile.value.name.ifBlank { "dem Nutzer" }
        val messages = db.messages().contentUpTo(conv.id, m.timestamp, m.threadRootId, AssistantRules.HISTORY).asReversed()
            // Gleichzeitig Gekommenes: Die auslösende Nachricht ist die letzte.
            .filter { it.id != m.id } + m
        val quoted = m.replyToId?.takeUnless { m.replyFallback }?.let { db.messages().get(it) }?.takeIf { it.conversationId == conv.id }
        val images = if (p.pictures) AssistantRules.pictures(messages, quoted).mapNotNull { x -> encode(x)?.let { x.id to it } }.toMap() else emptyMap()
        if (p.canTranscribe) listen(AssistantRules.voices(messages, quoted))
        val names = (messages + listOfNotNull(quoted)).map { it.senderKey }.distinct().associateWith { key -> if (isMine(key)) owner else repository.displayName(key) }
        val chat = conv.title?.takeIf { it.isNotBlank() } ?: conv.peerKey?.let { repository.displayName(it) } ?: "?"
        val time = ZonedDateTime.now().format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.FULL, FormatStyle.SHORT))
        fun request(images: Map<String, String>) =
            listOf(LlmMessage("system", AssistantRules.system(owner, chat, !AssistantRules.direct(conv), time, p.instructions, p.web, images.size))) +
                AssistantRules.history(messages, images, quoted, { transcripts.known(it.mediaPath) }) { if (it.outgoing) owner else names[it.senderKey].orEmpty() }
        val server = LlmServer(p.url, p.token, p.effort.patienceMs)
        val model = p.model.ifEmpty { server.models().firstOrNull() ?: throw ServerException(ServerFailure.UNEXPECTED, "kein Modell") }
        suspend fun send(images: Map<String, String>) = server.answer(model, request(images), p.web, p.effort.value)
        return try {
            send(images)
        } catch (e: ServerException) {
            when {
                // Das Modell versteht keine Bilder (400, 415, 422 …) oder sie sind dem Server zu groß: ohne sie noch einmal.
                images.isNotEmpty() && e.failure == ServerFailure.UNEXPECTED && e.status in 400..599 -> {
                    Log.i(TAG, "Antwort mit ${images.size} Bild(ern) abgelehnt ($e) – ohne sie")
                    send(emptyMap())
                }
                // Gerade ausgelastet: einmal kurz warten, dann noch ein Versuch.
                e.failure == ServerFailure.BUSY && e.retryAfterMs <= MAX_RETRY_MS -> {
                    delay(e.retryAfterMs.coerceAtLeast(3_000))
                    send(images)
                }
                else -> throw e
            }
        }
    }

    /** Text der Aufnahme in [path] ([Transcripts.await]); ist der Server gerade ausgelastet, einmal kurz warten und noch ein Versuch. */
    private suspend fun hear(path: String): String? = try {
        transcripts.await(path)
    } catch (e: ServerException) {
        if (e.failure != ServerFailure.BUSY || e.retryAfterMs > MAX_RETRY_MS) throw e
        delay(e.retryAfterMs.coerceAtLeast(3_000))
        transcripts.await(path)
    }

    /** Sprachnachrichten im Verlauf umwandeln, soweit es geht – die Antwort hängt nicht davon ab. */
    private suspend fun listen(voices: List<MessageEntity>) {
        for (m in voices) {
            try {
                hear(m.mediaPath ?: continue)
            } catch (e: ServerException) {
                Log.i(TAG, "Sprachnachricht im Verlauf nicht umgewandelt: $e")
                // Mag der Server nur diese Aufnahme nicht, geht es mit den anderen weiter.
                if (e.failure != ServerFailure.UNEXPECTED) return
            }
        }
    }

    /** Foto von [m] als `data:`-Adresse, verkleinert und ohne Kameradaten; null = nicht lesbar. */
    private suspend fun encode(m: MessageEntity): String? = withContext(Dispatchers.IO) {
        runCatching {
            val bitmap = OrientedImages.decode(File(requireNotNull(m.mediaPath)), PICTURE_SIDE)?.withWhiteBackground() ?: return@runCatching null
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, PICTURE_QUALITY, out)
            bitmap.recycle()
            "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.onFailure { Log.w(TAG, "Bild nicht lesbar", it) }.getOrNull()
    }

    private suspend fun settled(m: MessageEntity, summoned: Boolean): Boolean =
        AssistantRules.settled(m, db.messages().since(m.conversationId, m.timestamp, m.threadRootId, m.id), summoned, prefs.value::hears)

    /** „tippt …“, solange das Modell schreibt – mit demselben Schalter wie beim Tippen von Hand. */
    private suspend fun showTyping(conv: ConversationEntity) {
        while (true) {
            sendTyping(conv, true)
            delay(TYPING_EVERY_MS)
        }
    }

    private suspend fun sendTyping(conv: ConversationEntity, typing: Boolean) {
        if (!settings.settings.value.typingIndicators) return
        when (conv.type) {
            ConversationType.NETWORK -> networks.sendTyping(conv, typing)
            ConversationType.GROUP -> engine().sendTyping(db.groups().members(conv.id).map { it.memberKey }.filterNot(isMine), conv.id, typing)
            else -> conv.peerKey?.let { engine().sendTyping(listOf(it), null, typing) }
        }
    }

    private companion object {
        const val TAG = "Assistant"
        const val WATCHED = 60

        /** SQLite erlaubt nur begrenzt viele Platzhalter je Abfrage. */
        const val MAX_CHATS = 500
        const val TYPING_EVERY_MS = 3_000L
        const val MAX_RETRY_MS = 30_000L

        /** Über die Geduld für eine Antwort hinaus: Modell erfragen, Bilder vorbereiten, einmal warten, wenn der Server ausgelastet ist. */
        const val EXTRA_MS = 2 * 60_000L

        /** Bilder fürs Modell: längere Seite in Pixeln und JPEG-Qualität – mehr Einzelheiten verarbeitet kaum eins. */
        const val PICTURE_SIDE = 1280
        const val PICTURE_QUALITY = 80
    }
}
