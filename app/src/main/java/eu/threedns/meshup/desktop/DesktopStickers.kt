package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.Stickers
import eu.threedns.meshup.data.db.StickerEntity
import eu.threedns.meshup.mesh.protocol.StickerInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Sticker am Computer (Funktionsstufe 35): anzeigen, aus der Sammlung des Handys senden, zu Favoriten bzw. in Pakete legen und am
 * Computer erstellte speichern. Die Sammlung (data.StickerStore) bleibt auf dem Handy; der Computer holt sie und ihre Bilder.
 * Ohne Android (bis auf die Einträge), beantwortet wird in [DesktopApi], das Ereignis startet DesktopBridge.
 *
 * Nachrichten tragen an Stickern (Art IMAGE bzw. FILE) `sticker` = [messageJson]; ältere Computer sehen nur `image` bzw. `file`.
 *
 * Anfragen:
 *  - `{t: "media", message, sticker: true}` → `{mime, data}`: das Medium des Stickers (WebP, PNG bzw. Lottie-JSON); noch nicht auf
 *    dem Handy → Fehler (das Handy lädt es, die Nachricht kommt mit `ready: true` wieder)
 *  - `{t: "stickers"}` → [libraryJson]: `{recent, favorites, packs: [{id, name, publisher, stickers}]}`
 *  - `{t: "stickerMedia", sticker}` → `{mime, data}` (Standbild bei Lottie mit `still: true` in der Anfrage)
 *  - `{t: "stickerSend", chat, sticker, replyTo?}` → `{}`
 *  - `{t: "stickerFav", fav, sticker? | message?}` → `{}`
 *  - `{t: "stickerToPack", message, pack? | newPack?}` → `{pack}`
 *  - `{t: "stickerCreate", upload, name, emoji?, pack?, newPack?, fav?, send?, replyTo?}` → `{sticker}` (vorher per „upload“
 *    hochgeladen; das Handy rechnet auf WebP 512² ≤ 100 KiB um)
 * Die ID eines Stickers heißt in Anfragen und Antworten `sticker` – `id` trägt dort die Nummer der Anfrage; nur in Listen und an
 * Nachrichten heißt sie `id`.
 *
 * Ereignis `{t: "event", e: "stickers"}` bei jeder Änderung der Sammlung – nur an Computer ab Stufe [API].
 */
internal object DesktopStickers {
    const val API = 35

    const val LIBRARY = "stickers"
    const val MEDIA = "stickerMedia"
    const val SEND = "stickerSend"
    const val FAVORITE = "stickerFav"
    const val TO_PACK = "stickerToPack"
    const val CREATE = "stickerCreate"
    const val EVENT = "stickers"

    fun eventWanted(remoteApi: Int?): Boolean = (remoteApi ?: 0) >= API

    /** `sticker` an einer Nachricht: Angaben, Favorit (auf dem Handy) und ob das Medium schon da ist. */
    fun messageJson(info: StickerInfo, favorite: Boolean, ready: Boolean): JsonObject = obj(
        "id" to info.id?.takeIf { Stickers.isId(it) },
        "emoji" to info.emoji,
        // Beschreibung für Screenreader bzw. als Ersatztext (aus Netzen, Bridge-Link sticker.v1 „label“).
        "label" to info.label,
        "animated" to info.animated,
        "lottie" to info.lottie,
        "pack" to if (info.packId != null || info.packName != null) obj("id" to info.packId, "name" to info.packName, "publisher" to info.publisher) else null,
        "fav" to favorite,
        "ready" to ready,
    )

    /** Ein gespeicherter Sticker für den Sticker-Reiter. */
    fun stickerJson(s: StickerEntity): JsonObject = obj(
        "id" to s.id,
        "emoji" to s.emoji,
        "animated" to s.animated,
        "lottie" to (s.mime == Stickers.MIME_LOTTIE),
    )

    fun libraryJson(recent: List<StickerEntity>, favorites: List<StickerEntity>, packs: List<Pair<eu.threedns.meshup.data.db.StickerPackEntity, List<StickerEntity>>>): JsonObject = obj(
        "recent" to JsonArray(recent.map(::stickerJson)),
        "favorites" to JsonArray(favorites.map(::stickerJson)),
        "packs" to JsonArray(
            packs.map { (p, list) -> obj("id" to p.id, "name" to p.name, "publisher" to p.publisher, "stickers" to JsonArray(list.map(::stickerJson))) },
        ),
    )
}
