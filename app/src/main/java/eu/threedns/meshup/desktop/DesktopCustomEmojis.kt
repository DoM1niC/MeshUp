package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.CustomEmojis
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Eigene Emoji der Netze am Computer (Funktionsstufe 41, data.CustomEmojis; Computer: desktop/src/renderer/customemoji.js) –
 * ohne Android, damit es sich testen lässt; beantwortet wird in [DesktopApi].
 *
 *  - An Nachrichten: `emojis` = `[{start, length, name, id, animated, w, h}]` ([json]) – Bereiche in UTF-16-Einheiten des Rohtexts
 *    `text` (wie `mentions`), dort steht `name` („:steamhappy:“); `id` = SHA-256 des Bildes (Hex), `w`/`h` seine Maße in
 *    Pixeln. Ältere Computer überlesen das Feld und zeigen den Kurznamen.
 *  - An Reaktionen („reactions“ der Nachricht, „reactors“): `image` = `id` des Bildes, wenn die Reaktion ein eigenes Emoji ist –
 *    `emoji` ist dann sein Kurzname und bleibt die Kennung (Zählen, Zurücknehmen).
 *  - [MEDIA] `{emoji: id}` → `{mime, data}`: das Bild (PNG, GIF, WebP bzw. JPEG). Nach Inhalt benannt – der Computer legt es
 *    wie Sticker auf die Platte (main/files.js). Fehler FILE_MISSING, wenn es nicht (mehr) auf dem Handy liegt.
 */
internal object DesktopCustomEmojis {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL, phonecompat.js Funktion `customEmoji`). */
    const val API = 41

    const val MEDIA = "customEmoji"

    private val ID = Regex("[0-9a-f]{64}")

    /** `emojis` einer Nachricht (messages.emojis) für den Computer, bezogen auf [text]; null = keine. */
    fun json(encoded: String?, text: String?): JsonArray? {
        val spans = CustomEmojis.shown(encoded, text)
        if (spans.isEmpty()) return null
        return JsonArray(
            spans.map {
                obj(
                    "start" to it.start,
                    "length" to it.length,
                    "name" to it.name,
                    "id" to CustomEmojis.idOf(it.file),
                    "animated" to it.animated,
                    "w" to it.w,
                    "h" to it.h,
                )
            },
        )
    }

    /** `image` einer Reaktion (reactions.emojiImage); null = gewöhnliches Emoji. */
    fun reactionImage(file: String?): String? = file?.takeIf { CustomEmojis.isFile(it) }?.let(CustomEmojis::idOf)

    /** Kennung aus einer Anfrage ([MEDIA]); null = ungültig. */
    fun idOf(request: JsonObject): String? = (request["emoji"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.lowercase()?.takeIf { ID.matches(it) }

    /** Dateinamen, unter denen das Bild [id] liegen kann (die Endung steht nicht in der Kennung). */
    fun candidates(id: String): List<String> = listOf("png", "gif", "webp", "jpg").map { "$id.$it" }
}
