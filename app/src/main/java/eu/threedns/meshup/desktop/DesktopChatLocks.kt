package eu.threedns.meshup.desktop

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Gesperrte Chats (data.ChatLocks) und verknüpfte Computer: Dort gibt es sie nicht. Das Handy lässt sie aus Chatliste, Suche,
 * markierten Nachrichten, Live-Standorten, Weiterleiten-Auswahl und Anrufliste (dort ohne Link zum Chat) heraus – damit auch
 * aus den Benachrichtigungen des Computers, die er aus der Chatliste ableitet –, und jede Anfrage, die einen gesperrten Chat
 * oder eine Nachricht darin nennt, scheitert mit CHAT_NOT_FOUND ([touches]). Das gilt für jeden Computer, auch ältere – es
 * entsteht keine Lücke, sie sehen die Chats einfach nicht.
 *
 * Stufe 34 ([API]): Die Chatliste („chats“, Antwort und Ereignis) trägt `lockedHint` – true, wenn es gesperrte Chats gibt und
 * sie am Handy nicht ausgeblendet sind; der Computer zeigt dann „Gesperrte Chats sind nur auf dem Handy sichtbar“. Ausgeblendete
 * verrät auch der Hinweis nicht. Ändert sich nur der Hinweis, kommt die Chatliste trotzdem neu.
 */
internal object DesktopChatLocks {
    const val API = 34

    /** Feld der Chatliste mit dem Hinweis. */
    const val HINT = "lockedHint"

    /**
     * Felder einer Anfrage mit Chat-IDs: einzeln bzw. als Liste (Weiterleiten, Teilen). `send` = der Chat, in den „stickerCreate“
     * den neuen Sticker gleich sendet.
     */
    private val CHAT_FIELDS = listOf("chat", "send")
    private val CHAT_LIST_FIELDS = listOf("chats", "targets")

    /** Felder einer Anfrage mit Nachrichten-IDs: einzeln bzw. als Liste („star“, „delete“, „forward“). */
    private const val MESSAGE_FIELD = "message"
    private const val MESSAGE_LIST_FIELD = "messages"

    /** Chat-IDs, die [request] nennt. */
    fun chatIds(request: JsonObject): List<String> = buildList {
        for (f in CHAT_FIELDS) (request[f] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let(::add)
        for (f in CHAT_LIST_FIELDS) {
            (request[f] as? JsonArray)?.forEach { e -> (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let(::add) }
        }
    }

    /** Nachrichten-IDs, die [request] nennt: `message` und die Liste `messages` (ohne Doppelte). */
    fun messageIds(request: JsonObject): List<String> = buildList {
        (request[MESSAGE_FIELD] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let(::add)
        (request[MESSAGE_LIST_FIELD] as? JsonArray)?.forEach { e -> (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let(::add) }
    }.distinct()

    /**
     * Betrifft [request] einen gesperrten Chat ([locked])? Direkt über seine ID oder über eine Nachricht darin
     * ([conversationOf] liest den Chat einer Nachricht) – auch eine aus der Liste `messages`: Sonst ließen sich Nachrichten eines
     * gesperrten Chats über ihre ID weiterleiten, markieren oder löschen.
     */
    suspend fun touches(request: JsonObject, locked: Set<String>, conversationOf: suspend (String) -> String?): Boolean {
        if (locked.isEmpty()) return false
        if (chatIds(request).any { it in locked }) return true
        for (message in messageIds(request)) if (conversationOf(message) in locked) return true
        return false
    }

    /**
     * Antwort, die einen gesperrten Chat als `chat` nennt (neuer Chat mit einem Kontakt, dessen Chat gesperrt ist, Chat zu einem
     * Status oder einer Erwähnung …): „Info zum Mitglied“ verliert nur den Link, sonst null – dann scheitert die Anfrage mit
     * PHONE_ONLY („Nur auf dem Handy verfügbar“).
     */
    fun response(type: String?, response: JsonObject, locked: Set<String>): JsonObject? {
        val chat = (response["chat"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return response
        if (chat !in locked) return response
        return if (type == "memberInfo") JsonObject(response + ("chat" to JsonNull)) else null
    }

    /** Hinweis an die Chatliste hängen (Antwort bzw. Ereignis). */
    fun withHint(body: JsonObject, hint: Boolean): JsonObject = JsonObject(body + (HINT to JsonPrimitive(hint)))

    /** Steht im Ereignis bzw. in der Antwort ein Hinweis, und welcher? (für Tests) */
    fun hintOf(body: JsonObject): Boolean? = body[HINT]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull()
}
