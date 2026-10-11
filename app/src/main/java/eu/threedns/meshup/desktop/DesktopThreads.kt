package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ThreadSummaryRow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Threads am Computer (Stufe 36, data.Threads, wie Matrix m.thread): Nachrichten-JSON mit `thread`, `replyFallback` und an
 * Wurzeln `threadInfo`; die Anfragen „thread“, „threadClose“, „threadMore“ und „threads“; `read` mit `root`; Senden mit `thread`.
 * Ab dieser Stufe des Computers liefern open/more/around und das Ereignis „messages“ nur die Haupt-Timeline – ältere Computer
 * sehen wie bisher alle Nachrichten chronologisch, Thread-Antworten über ihr `replyTo` als Antworten.
 */
internal object DesktopThreads {
    /** Ab dieser Stufe (DesktopProtocol.API_LEVEL, phonecompat.js Funktion `threads`). */
    const val API = 36

    /** `{t: "thread", chat, root, limit?, read?}` → `{chat, root, rootMessage, messages}`; danach Ereignis [EVENT]. */
    const val THREAD = "thread"

    /** `{t: "threadClose"}` → `{}`. */
    const val CLOSE = "threadClose"

    /** `{t: "threadMore", chat, root, before, limit?}` → `{chat, root, messages}`. */
    const val MORE = "threadMore"

    /** `{t: "threads", chat}` → `{chat, threads}`. */
    const val LIST = "threads"

    /** Ereignis des offenen Threads (wie „messages“, gleiches Diff-Verfahren ab Stufe 28). */
    const val EVENT = "threadMessages"

    /** Neue Anfragen dieser Stufe. */
    val REQUESTS = listOf(THREAD, CLOSE, MORE, LIST)

    /** Kennt der Computer Threads (ab [API])? Dann nur die Haupt-Timeline in open/more/around. */
    fun wanted(remoteApiLevel: Int?): Boolean = (remoteApiLevel ?: 0) >= API

    /**
     * Felder für das Nachrichten-JSON: `thread` (nur an Thread-Nachrichten), `replyFallback: true` (nur wenn gesetzt – der
     * Computer zeigt dann kein Zitat) und an Wurzeln mit Antworten `threadInfo`. Leer = nichts davon.
     */
    fun messageFields(thread: String?, replyFallback: Boolean, info: JsonObject?): Map<String, JsonElement> = buildMap {
        thread?.let { put("thread", JsonPrimitive(it)) }
        if (replyFallback && thread != null) put("replyFallback", JsonPrimitive(true))
        info?.let { put("threadInfo", it) }
    }

    /**
     * `threadInfo` an einer Wurzel: Zahl der Antworten, die letzte (Zeit, Anzeigename, Schlüssel, Vorschau wie in der Chatliste,
     * Art), ungelesene Antworten und ob ich darin geschrieben habe bzw. die Wurzel von mir ist.
     */
    fun info(t: ThreadSummaryRow, lastSender: String, lastText: String): JsonObject = obj(
        "count" to t.count,
        "lastAt" to t.lastAt,
        "lastSender" to lastSender,
        "lastSenderKey" to t.lastSenderKey,
        "lastText" to lastText,
        "lastKind" to t.lastKind,
        "unread" to t.unread,
        "mine" to t.mine,
    )

    /** Ein Eintrag der Liste „threads“: [info] samt Wurzel und ihrem Nachrichten-JSON ([rootMessage] null = unbekannt). */
    fun listEntry(t: ThreadSummaryRow, rootMessage: JsonObject?, lastSender: String, lastText: String): JsonObject =
        JsonObject(mapOf("root" to JsonPrimitive(t.root), "rootMessage" to (rootMessage ?: kotlinx.serialization.json.JsonNull)) + info(t, lastSender, lastText))
}
