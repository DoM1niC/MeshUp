package eu.threedns.meshup.desktop

import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.VideoTrim
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Videos am Computer zuschneiden wie in der App (Funktionsstufe 19) – ohne Android, damit es sich testen lässt; beantwortet
 * wird in [DesktopApi].
 *
 * „storyPost“ mit einem Video und die Videos (`as: "video"`) in den `items` von „sendMedia“ nehmen [START] und [END]: Anfang
 * und Ende des Ausschnitts in ms im Quellvideo, je optional (ohne Anfang ab 0, ohne Ende bis zum Schluss bzw. beim Status
 * höchstens 90 s ab dem Anfang). Geprüft gegen die Länge laut Handy ([VideoTrim.check]): 0 ≤ Anfang < Ende ≤ Länge (bis
 * [VideoTrim.END_SLACK_MS] darüber gilt als Ende – Computer messen anders), beim Status Ende − Anfang ≤
 * [DesktopStories.MAX_VIDEO_MS]; sonst BAD_REQUEST, ebenso für eine Angabe, die keine Zahl ist, oder für Zuschnitt an etwas
 * anderem als einem Video. Ohne beide Felder wie bisher (Status: die ersten 90 s, Chat: das ganze Video). Geschnitten wird
 * auf demselben Weg wie in der App (StoryRepository.postVideo bzw. ChatRepository.sendVideo mit Ausschnitt).
 *
 * Neue Anfragen gibt es nicht – ältere Handys überlesen die Felder und schicken das ganze Video (Status: dessen Anfang); daher
 * die Stufe: Der Computer bietet das Zuschneiden erst ab ihr an (phonecompat.js, Funktion `videoTrim`).
 */
internal object DesktopVideoTrim {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 19

    const val START = "trimStartMs"
    const val END = "trimEndMs"

    /** Was eine Anfrage (bzw. ein Eintrag in `items`) zum Zuschneiden sagt. */
    sealed interface Request {
        /** Keins der Felder: wie bisher. */
        data object None : Request

        /** Anfang und Ende in ms, je null = nicht angegeben. */
        data class Given(val startMs: Long?, val endMs: Long?) : Request

        /** Ein Feld ist keine Zahl: BAD_REQUEST. */
        data object Bad : Request
    }

    /** Felder lesen: Zahlen (auch mit Nachkommastellen, gerundet); null bzw. fehlend = nicht angegeben. */
    fun request(json: JsonObject): Request {
        val start = field(json, START)
        val end = field(json, END)
        if (start == BAD || end == BAD) return Request.Bad
        if (start == null && end == null) return Request.None
        return Request.Given(start, end)
    }

    /** Ausschnitt für ein Video der Länge [durationMs] (≤ 0 = unbekannt), beim Status mit [maxMs]; null = BAD_REQUEST. */
    fun clip(given: Request.Given, durationMs: Long, maxMs: Long?): ClipRange? = VideoTrim.check(given.startMs, given.endMs, durationMs, maxMs)

    /** Markiert eine Angabe, die keine Zahl ist. */
    private const val BAD = Long.MIN_VALUE

    private fun field(json: JsonObject, key: String): Long? = when (val v = json[key]) {
        null, JsonNull -> null
        is JsonPrimitive -> if (v.isString) BAD else v.doubleOrNull?.let { VideoTrim.msOf(it) } ?: BAD
        else -> BAD
    }
}
