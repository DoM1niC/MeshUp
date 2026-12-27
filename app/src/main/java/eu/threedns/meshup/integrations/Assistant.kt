package eu.threedns.meshup.integrations

import android.util.Log
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.networks.Networks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
import kotlinx.coroutines.withTimeoutOrNull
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

    fun start() {
        scope.launch {
            prefs.map { if (it.active) it.chats.keys.toList().sorted() else emptyList() }.distinctUntilChanged().collectLatest { ids ->
                if (ids.isEmpty()) return@collectLatest
                // Älteres als das Fenster beantwortet er ohnehin nicht (AssistantRules.fresh); neueste zuerst.
                db.messages().observeNewTexts(ids.take(MAX_CHATS), System.currentTimeMillis() - AssistantRules.WINDOW_MS, WATCHED).collect { rows ->
                    if (isPrimary()) rows.asReversed().forEach { if (seen.add(AssistantRules.stableId(it))) consider(it) }
                }
            }
        }
    }

    private suspend fun consider(m: MessageEntity) {
        val p = prefs.value
        val chosen = p.chat(m.conversationId) ?: return
        val conv = db.conversations().get(m.conversationId) ?: return
        val mode = AssistantRules.mode(conv, chosen.mode)
        val toAssistant = m.replyToId?.takeUnless { m.replyFallback }?.let { db.messages().get(it) }?.let { it.outgoing && AssistantRules.isAnswer(it.text) } == true
        if (!AssistantRules.fresh(m, chosen.since, System.currentTimeMillis()) || !AssistantRules.triggers(m, mode, toAssistant)) return
        val summoned = toAssistant || AssistantRules.called(m.text)
        // Ab jetzt wach bleiben, auch während der kurzen Wartezeit.
        running.incrementAndGet()
        scope.launch {
            try {
                if (!summoned) delay(AssistantRules.SETTLE_MS)
                locks.getOrPut(conv.id) { Mutex() }.withLock { withTimeoutOrNull(TOTAL_TIMEOUT_MS) { answer(conv.id, m, summoned) } }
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
    }

    /** [m], wie sie jetzt in der Datenbank steht; null = gelöscht. */
    private suspend fun current(m: MessageEntity): MessageEntity? =
        (db.messages().get(m.id) ?: m.netTxn?.let { db.net().byTxn(it) })?.takeUnless { it.deleted }

    private suspend fun answer(conversationId: String, trigger: MessageEntity, summoned: Boolean) {
        val p = prefs.value
        // Inzwischen ausgeschaltet, gelöscht oder keine Schreibrechte mehr?
        if (p.mode(conversationId) == AssistantMode.OFF) return
        val m = current(trigger) ?: return
        val conv = db.conversations().get(conversationId) ?: return
        val admin = conv.type == ConversationType.GROUP && db.groups().members(conv.id).any { it.admin && isMine(it.memberKey) }
        if (!AssistantRules.mayWrite(conv, admin) || settled(m, summoned)) return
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
        if (prefs.value.mode(conversationId) == AssistantMode.OFF) return
        val target = current(m) ?: return
        if (settled(target, summoned)) return
        repository.sendText(conversationId, text, replyTo = target.id, latePreview = false, keepDraft = true, thread = m.threadRootId)
    }

    private suspend fun ask(p: AssistantPrefs, conv: ConversationEntity, m: MessageEntity): String {
        val owner = settings.profile.value.name.ifBlank { "dem Nutzer" }
        val messages = db.messages().textsUpTo(conv.id, m.timestamp, m.threadRootId, AssistantRules.HISTORY).asReversed()
        val names = messages.map { it.senderKey }.distinct().associateWith { key -> if (isMine(key)) owner else repository.displayName(key) }
        val chat = conv.title?.takeIf { it.isNotBlank() } ?: conv.peerKey?.let { repository.displayName(it) } ?: "?"
        val time = ZonedDateTime.now().format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.FULL, FormatStyle.SHORT))
        val request = listOf(LlmMessage("system", AssistantRules.system(owner, chat, !AssistantRules.direct(conv), time, p.instructions, p.web))) +
            AssistantRules.history(messages) { if (it.outgoing) owner else names[it.senderKey].orEmpty() }
        val server = LlmServer(p.url, p.token)
        val model = p.model.ifEmpty { server.models().firstOrNull() ?: throw ServerException(ServerFailure.UNEXPECTED, "kein Modell") }
        return try {
            server.answer(model, request, p.web)
        } catch (e: ServerException) {
            // Gerade ausgelastet: einmal kurz warten, dann noch ein Versuch.
            if (e.failure != ServerFailure.BUSY || e.retryAfterMs > MAX_RETRY_MS) throw e
            delay(e.retryAfterMs.coerceAtLeast(3_000))
            server.answer(model, request, p.web)
        }
    }

    private suspend fun settled(m: MessageEntity, summoned: Boolean): Boolean =
        AssistantRules.settled(m, db.messages().since(m.conversationId, m.timestamp, m.threadRootId, m.id), summoned)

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
        const val TOTAL_TIMEOUT_MS = 5 * 60_000L
    }
}
