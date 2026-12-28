package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.Away
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.integrations.AssistantEffort
import eu.threedns.meshup.integrations.AssistantMode
import eu.threedns.meshup.integrations.AssistantPrefs
import eu.threedns.meshup.integrations.AssistantRules
import eu.threedns.meshup.integrations.ServerFailure
import eu.threedns.meshup.integrations.Transcripts
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * KI-Assistent, Sprachnachrichten als Text, Vorlesen und die eigene Abwesenheit am Computer (Funktionsstufe 69). Mit dem KI-Server
 * spricht nur das Handy; seine Adresse und das Token bleiben dort, auch in Fehlertexten – eintragen und ändern lassen sie sich nur in
 * der App. Ohne Android, damit es sich testen lässt; beantwortet wird in [DesktopApi].
 *
 *  - Ereignis und Antwort auf `{t: "assistant"}`: `{complete, primary, enabled, model, instructions, web, effort, pictures, transcribe,
 *    speak, voice, problem}` – beim Verbinden und bei jeder Änderung. `complete` = ein Server ist eingetragen; `enabled`, `transcribe`
 *    und `speak` sind ohne ihn immer aus. `primary` false: Dieses Gerät ist nicht das Hauptgerät, der Assistent antwortet hier nicht.
 *    `effort` = AssistantEffort in Kleinbuchstaben, `problem` = warum die letzte Antwort scheiterte (Text) oder null.
 *  - `{t: "assistantSet", …}` mit einzelnen dieser Felder → der neue Stand; was fehlt, bleibt. ASSISTANT_MISSING, wenn etwas
 *    eingeschaltet werden soll und kein Server eingetragen ist.
 *  - `{t: "assistantLists", list: "models" | "voices"}` → `{names}`: was der Server anbietet, zugleich „Verbindung testen“.
 *  - `{t: "assistantMode", chat, mode}` → `{mode}`: wann der Assistent in diesem Chat antwortet (`off`, `called`, `every`). In „chats“
 *    trägt jeder Chat, in dem es ihn geben kann, `assistant` mit dem geltenden Modus; ohne eingeschalteten Assistenten fehlt das Feld.
 *    `every` gibt es nur in Einzelchats (NOT_ALLOWED).
 *  - `{t: "transcribe", message, start}` → `{state: "none" | "running" | "done" | "failed", text, reason, again}`: `start` schickt die
 *    Aufnahme los, danach fragt der Computer ohne `start` nach (jede Antwort wartet bis zu [WAIT_MS]). Schon Umgewandeltes steht in
 *    „messages“ als `voice.transcript`. `again` false: Noch einmal zu versuchen, lohnt nicht (zu lang).
 *  - `{t: "speak", message, part}` → `{parts, ready}`, mit `ready` auch `mime` und `data`: die Nachricht gesprochen, in Stücken
 *    ([eu.threedns.meshup.integrations.SpeechText]); der Computer fragt nach, bis das Stück da ist.
 *  - `{t: "away"}` → `{from, until, text}` oder `{}`; `{t: "awaySet", from, until, text}` trägt die eigene Abwesenheit ein (ohne `from`:
 *    ab sofort), `{t: "awaySet"}` ohne `until` beendet sie. Beides antwortet mit dem neuen Stand.
 *
 * Ältere Handys kennen nichts davon – der Computer zeigt es dort gesperrt bzw. gar nicht.
 */
internal object DesktopAssistant {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js Funktionen `assistant` und `awayEdit`). */
    const val API = 69

    /** Anfrage und Ereignis heißen gleich. */
    const val STATE = "assistant"
    const val SET = "assistantSet"
    const val LISTS = "assistantLists"
    const val MODE = "assistantMode"
    const val TRANSCRIBE = "transcribe"
    const val SPEAK = "speak"
    const val AWAY = "away"
    const val AWAY_SET = "awaySet"

    /** Neue Anfragen dieser Stufe (für den Abgleich mit phonecompat.js). */
    val REQUESTS = listOf(STATE, SET, LISTS, MODE, TRANSCRIBE, SPEAK, AWAY, AWAY_SET)

    /** So lange wartet eine Antwort auf den KI-Server, bevor der Computer noch einmal fragt (er selbst wartet 20 s). */
    const val WAIT_MS = 8_000L

    /** Größtes Tonstück für den Computer: als base64 muss es in eine Nachricht passen (DesktopLink, 16 MiB). */
    const val MAX_SOUND = 11 * 1024 * 1024

    /** Fertige Stücke, die niemand abholt (der Computer hat aufgehört), bleiben höchstens so lange und so viele. */
    const val SPEECH_KEEP_MS = 60_000L
    const val SPEECH_KEEP = 4

    /** Ereignis nur an Computer, die es kennen. */
    fun eventWanted(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API

    /** Stand für den Computer – nie mit Adresse oder Token. [problem]: fertiger Text. */
    fun json(p: AssistantPrefs, primary: Boolean, problem: String?): JsonObject = obj(
        "complete" to p.complete,
        "primary" to primary,
        "enabled" to p.active,
        "model" to p.model,
        "instructions" to p.instructions,
        "web" to p.web,
        "effort" to p.effort.name.lowercase(),
        "pictures" to p.pictures,
        "transcribe" to p.canTranscribe,
        "speak" to p.canSpeak,
        "voice" to p.voice,
        "problem" to problem?.takeIf { p.active },
    )

    /** Was „assistantSet“ ändern will; null = bleibt. */
    data class Change(
        val enabled: Boolean? = null,
        val model: String? = null,
        val instructions: String? = null,
        val web: Boolean? = null,
        val effort: AssistantEffort? = null,
        val pictures: Boolean? = null,
        val transcribe: Boolean? = null,
        val speak: Boolean? = null,
        val voice: String? = null,
    ) {
        /** Schaltet etwas ein, das einen Server braucht? */
        val needsServer: Boolean get() = enabled == true || transcribe == true || speak == true

        /** Der Stand danach, wie ihn die Einstellungen speichern. */
        fun on(p: AssistantPrefs): AssistantPrefs = p.copy(
            enabled = enabled ?: p.enabled,
            model = model ?: p.model,
            instructions = instructions ?: p.instructions,
            web = web ?: p.web,
            effort = effort ?: p.effort,
            pictures = pictures ?: p.pictures,
            transcribe = transcribe ?: p.transcribe,
            speak = speak ?: p.speak,
            voice = voice ?: p.voice,
        )
    }

    /** „assistantSet“ lesen; null = nichts genannt oder etwas davon unbrauchbar (BAD_REQUEST). */
    fun change(request: JsonObject): Change? {
        var bad = false
        fun flag(key: String): Boolean? = if (given(request, key)) request.bool(key).also { if (it == null) bad = true } else null
        fun text(key: String, max: Int): String? =
            if (given(request, key)) request.str(key)?.trim()?.takeIf { it.length <= max }.also { if (it == null) bad = true } else null
        val change = Change(
            enabled = flag("enabled"),
            model = text("model", NAME_MAX),
            instructions = text("instructions", AssistantRules.MAX_INSTRUCTIONS),
            web = flag("web"),
            effort = text("effort", NAME_MAX)?.let { name -> effort(name).also { if (it == null) bad = true } },
            pictures = flag("pictures"),
            transcribe = flag("transcribe"),
            speak = flag("speak"),
            voice = text("voice", NAME_MAX),
        )
        return change.takeUnless { bad || it == Change() }
    }

    private fun effort(name: String): AssistantEffort? = AssistantEffort.entries.firstOrNull { it.name.lowercase() == name }

    /** Feld `assistant` eines Chats; null = hier gibt es keinen (oder er ist ganz aus bzw. nicht auf diesem Gerät). */
    fun chatMode(p: AssistantPrefs, primary: Boolean, c: ConversationEntity): String? =
        if (p.active && primary && AssistantRules.available(c)) modeName(AssistantRules.mode(c, p.mode(c.id))) else null

    fun modeName(mode: AssistantMode): String = mode.name.lowercase()

    /** Modus aus „assistantMode“; null = unbekannt (BAD_REQUEST). */
    fun mode(request: JsonObject): AssistantMode? = request.str("mode")?.let { name -> AssistantMode.entries.firstOrNull { modeName(it) == name } }

    /** Gibt es diesen Modus in diesem Chat? Ausschalten geht immer. */
    fun modeAllowed(c: ConversationEntity, mode: AssistantMode): Boolean =
        mode == AssistantMode.OFF || (AssistantRules.available(c) && (mode != AssistantMode.EVERY || AssistantRules.direct(c)))

    /** Tondatei der Sprachnachricht, wenn man sie umwandeln darf; null = keine, gelöscht, „Einmal anhören“ oder noch nicht geladen. */
    fun voicePath(m: MessageEntity): String? =
        m.mediaPath?.takeIf { m.kind == MessageKind.VOICE && !m.deleted && !ChatRepository.isViewOnce(m) }

    /** Lässt sich [m] vorlesen? Wie im Menü der App (ChatScreen): Text und Bildunterschriften. */
    fun speakable(m: MessageEntity): Boolean =
        !m.deleted && !ChatRepository.isViewOnce(m) && !m.text.isNullOrBlank() && (m.kind == MessageKind.TEXT || m.kind == MessageKind.IMAGE || m.kind == MessageKind.FILE)

    /** Antwort auf „transcribe“; [reason]: Text zu einem Fehlschlag ohne Adresse (`error` nimmt sich die Hülle der Antwort selbst). */
    fun transcriptJson(state: Transcripts.State, reason: (Transcripts.State.Failed) -> String): JsonObject = when (state) {
        Transcripts.State.None -> obj("state" to "none")
        Transcripts.State.Running -> obj("state" to "running")
        is Transcripts.State.Done -> obj("state" to "done", "text" to state.text)
        is Transcripts.State.Failed -> obj("state" to "failed", "reason" to reason(state), "again" to !state.tooLong)
    }

    /** Warum der KI-Server nicht antwortete – was davon an den Computer darf. */
    sealed interface Reason {
        /** Die eingetragene Adresse leitet weiter; wohin, steht nur am Handy. */
        data object Address : Reason
        data class Server(val failure: ServerFailure?, val detail: String) : Reason
    }

    /**
     * [detail] kommt vom Server oder aus einer Ausnahme: Ohne eigenen Grund ([failure] null, dann nennt der Text von Android gern
     * Namen und IP) und wenn der Name des Servers ([url]) darin steht, bleibt es am Handy.
     */
    fun reason(failure: ServerFailure?, detail: String, url: String): Reason {
        if (failure == ServerFailure.MOVED) return Reason.Address
        val host = url.substringAfter("://").substringBefore('/').substringBeforeLast(':').ifEmpty { url }
        val tells = failure == null || (host.isNotEmpty() && detail.contains(host, ignoreCase = true))
        return Reason.Server(failure, if (tells) "" else detail.take(DETAIL_MAX))
    }

    fun awayJson(away: Away?, now: Long): JsonObject =
        away?.takeUnless { it.overAt(now) }?.let { obj("from" to it.from, "until" to it.until, "text" to it.text) } ?: obj()

    /** Beendet „awaySet“ die Abwesenheit? Dann nennt es kein Ende. */
    fun awayEnds(request: JsonObject): Boolean = !given(request, "until")

    /** Abwesenheit aus „awaySet“; ohne Beginn ab [now]. null = kein gültiger Zeitraum oder schon vorbei (BAD_REQUEST). */
    fun away(request: JsonObject, now: Long): Away? {
        val from = if (given(request, "from")) request.long("from") ?: return null else now
        return Away.of(from, request.long("until") ?: return null, request.str("text"))?.takeUnless { it.overAt(now) }
    }

    private const val NAME_MAX = 200
    private const val DETAIL_MAX = 200

    private fun given(json: JsonObject, key: String): Boolean = json[key].let { it != null && it !is JsonNull }
}
