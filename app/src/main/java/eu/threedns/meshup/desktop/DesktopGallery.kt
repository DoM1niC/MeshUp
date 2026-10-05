package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.GalleryCounts
import eu.threedns.meshup.data.db.GalleryTab
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * „Medien, Links und Doks“ eines Chats am Computer (Funktionsstufe 16) – wie in der App über Kontakt- bzw. Gruppeninfo
 * (ui.chat.MediaGalleryScreen). Ohne Android, damit es sich testen lässt; beantwortet wird die Anfrage in [DesktopApi].
 *
 * `{t: "gallery", chat, tab, beforeTime?, beforeId?, limit?}` → `{chat, items, more, counts?}`:
 *  - `chat` ist Pflicht (fehlt: CHAT_MISSING; unbekannt oder nicht in der Chatliste: CHAT_NOT_FOUND), `tab` = [TABS]
 *    (sonst BAD_REQUEST), `limit` [DEFAULT_LIMIT], höchstens [MAX_LIMIT].
 *  - `items`: neueste zuerst nach (time, id), je Eintrag die Nachricht wie im Chat (Nachrichten-JSON aus „open“) samt
 *    `chat`. Ohne gelöschte und „Einmal ansehen“; Medien = Fotos und Dateien mit Bild- bzw. Video-Typ, Doks = übrige
 *    Dateien, Links = Nachrichten mit Linkvorschau (ein Foto mit Link steht in beiden Reitern).
 *  - Nächste Seite: `beforeTime`/`beforeId` = `time`/`id` des letzten Eintrags – es folgen Einträge mit kleinerer Zeit bzw.
 *    gleicher Zeit und kleinerer ID. Ohne `beforeId` nur kleinere Zeiten.
 *  - `more`: es gibt weitere (ältere) Einträge.
 *  - `counts` = `{media, docs, links, total}` nur auf der ersten Seite (ohne `beforeTime`); `total` ist die Zahl, die die App
 *    neben „Medien, Links und Doks“ zeigt (jede Nachricht einmal).
 *
 * Fotos, Vorschaubilder, Linkbilder und Dateien holt der Computer wie im Chat („media“, „fileInfo“, „fileChunk“, „download“) –
 * die gehen für Nachrichten jedes Chats, nicht nur des geöffneten.
 */
internal object DesktopGallery {
    /** Ab dieser Stufe des Handys gibt es die Anfrage (DesktopProtocol.API_LEVEL, phonecompat.js). */
    const val API = 16

    const val REQUEST = "gallery"

    const val DEFAULT_LIMIT = 60
    const val MAX_LIMIT = 200

    /** Reiter beim Namen, wie der Computer sie nennt → [GalleryTab]. */
    val TABS = mapOf("media" to GalleryTab.MEDIA, "docs" to GalleryTab.DOCS, "links" to GalleryTab.LINKS)

    /** Reiter zu [name]; null = unbekannt bzw. fehlt. */
    fun tab(name: String?): Int? = TABS[name]

    /** Größe einer Seite: ohne Angabe [DEFAULT_LIMIT], sonst 1 … [MAX_LIMIT]. */
    fun limit(requested: Int?): Int = (requested ?: DEFAULT_LIMIT).coerceIn(1, MAX_LIMIT)

    /** Wo eine Seite beginnt: hinter (time, id) – für MessageDao.galleryPage. */
    data class Cursor(val time: Long, val id: String)

    /** Anfang der Seite aus `beforeTime`/`beforeId`; ohne `beforeTime` die erste Seite (von ganz vorn). */
    fun cursor(beforeTime: Long?, beforeId: String?): Cursor =
        if (beforeTime == null) Cursor(Long.MAX_VALUE, "") else Cursor(beforeTime, beforeId.orEmpty())

    /** Zahl je Reiter für den Computer. */
    fun counts(c: GalleryCounts): JsonObject = obj("media" to c.media, "docs" to c.docs, "links" to c.links, "total" to c.total)

    /**
     * Antwort auf „gallery“: [rows] sind bis zu `limit + 1` Einträge (der eine mehr zeigt nur, dass es weitergeht), [json]
     * macht aus den gezeigten das Nachrichten-JSON (neueste zuerst, wie übergeben); jeder Eintrag bekommt `chat`.
     */
    suspend fun <T> page(chat: String, rows: List<T>, limit: Int, counts: GalleryCounts?, json: suspend (List<T>) -> List<JsonObject>): JsonObject {
        val items = json(rows.take(limit)).map { JsonObject(it + obj("chat" to chat)) }
        val base = obj("chat" to chat, "items" to JsonArray(items), "more" to (rows.size > limit))
        return if (counts == null) base else JsonObject(base + obj("counts" to counts(counts)))
    }
}
