package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.ScheduledMedia
import eu.threedns.meshup.data.db.ScheduledMessageEntity
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Fotos, Videos und Dateien planen am Computer (Funktionsstufe 30, desktop/src/renderer/sendview.js) – wie „Senden planen“ im
 * Sendedialog der App (data.ScheduledMedia); beantwortet in [DesktopApi].
 *
 *  - [REQUEST] `{chat, items, quality, replyTo?, at}` – `items` wie bei „sendMedia“ (vorher per „upload“ übertragen, `as`
 *    image, video oder file, `caption`, Videos mit `trimStartMs`/`trimEndMs`) → `{scheduled}`. Das Handy übernimmt die Uploads
 *    in den App-Speicher und sendet sie zum Zeitpunkt wie ein „sendMedia“ (mehrere Fotos/Videos als Album). Fehler wie bei
 *    „sendMedia“ (UPLOAD, BAD_REQUEST, VIDEO) und – Zeitpunkt vorbei bzw. mehr als ein Jahr hin – wie bei „schedule“.
 *  - Die geplanten Nachrichten des offenen Chats („scheduled“ in „open“ und im Ereignis „messages“) tragen bei Medien
 *    `media` = `{viewOnce, parts: [{kind, name, mime, size, caption}], thumbId}` ([entry]; Vorschaubild per „avatar“ wie
 *    Profilbilder) und als `text` die erste Bildunterschrift – ältere Computer zeigen so wenigstens sie.
 *  - „scheduledEdit“ nimmt bei Medien `captions` (je Teil, null = bleibt, "" = keine) statt `text` ([captions]); ein
 *    `text` von älteren Computern gilt als erste Bildunterschrift.
 *  - Ältere Handys kennen [REQUEST] nicht – der Computer bietet „Senden planen“ im Sendedialog erst ab dieser Stufe an
 *    (phonecompat.js, Funktion `scheduleMedia`).
 */
internal object DesktopScheduledMedia {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 30

    const val REQUEST = "scheduleMedia"

    /** Eine geplante Nachricht in der Liste des offenen Chats; [thumbId] = Vorschaubild geplanter Medien (per „avatar“). */
    fun entry(s: ScheduledMessageEntity, thumbId: String?): JsonObject {
        val media = ScheduledMedia.decode(s.media)
        return obj(
            "id" to s.id,
            "text" to (media?.firstCaption ?: s.text),
            "at" to s.sendAt,
            "replyTo" to s.replyToId,
            "media" to media?.let { m ->
                obj(
                    "viewOnce" to m.viewOnce,
                    "parts" to JsonArray(m.parts.map { p -> obj("kind" to p.kind, "name" to p.name, "mime" to p.mime, "size" to p.size, "caption" to p.caption) }),
                    "thumbId" to thumbId,
                )
            },
        ).let { json ->
            // Stufe 36: im Thread geplant (Wurzel, data.Threads); sonst fehlt das Feld.
            s.threadRootId?.let { JsonObject(json + ("thread" to JsonPrimitive(it))) } ?: json
        }
    }

    /** `captions` aus „scheduledEdit“ (je Teil; null = bleibt); null = keine Angabe. */
    fun captions(request: JsonObject): List<String?>? {
        val array = request["captions"] as? JsonArray ?: return null
        return array.map { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull && p.isString }?.contentOrNull }
    }
}
