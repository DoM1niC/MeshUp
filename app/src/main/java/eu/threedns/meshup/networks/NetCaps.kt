package eu.threedns.meshup.networks

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Fähigkeiten eines Netz-Chats laut Bridge (NetChat.caps = RoomFeatures der Bridge als JSON, Plan §5.3, §11.2) – danach
 * blendet die App Bearbeiten, Löschen, Antworten und Reaktionen ein oder aus. Unterstützungsstufen wie in der Bridge:
 * −2 abgelehnt, −1 verworfen, 0 nicht unterstützt, 1 teilweise, 2 voll. Fehlt eine Angabe (ältere Bridge, Chat noch
 * ohne Stand), gilt, was MeshUp selbst kann: bearbeiten 15 Minuten, löschen 48 Stunden, antworten und reagieren.
 * Ohne Android, damit es sich testen lässt.
 */
data class NetCaps(
    val edit: Boolean = true,
    /** Bearbeiten nur so lange nach dem Senden (ms); 0 = ohne Grenze. */
    val editMaxAgeMs: Long = DEFAULT_EDIT_MS,
    val delete: Boolean = true,
    /** Löschen für alle nur so lange nach dem Senden (ms); 0 = ohne Grenze. */
    val deleteMaxAgeMs: Long = DEFAULT_DELETE_MS,
    val reply: Boolean = true,
    val reaction: Boolean = true,
    /** Reaktionen je Person (1 = eine, wie in MeshUp); 0 = ohne Grenze. */
    val reactionCount: Int = 1,
    val readReceipts: Boolean = true,
    val typing: Boolean = true,
    /** Längster Text (Zeichen); 0 = ohne Grenze. */
    val maxTextLength: Int = 0,
    /** Standort senden (location_message). */
    val location: Boolean = true,
    /** Umfragen senden; Laufzeit und Beenden gibt es in Netz-Chats nicht (poll_end ist bei WhatsApp abgelehnt). */
    val poll: Boolean = true,
    val pollMaxOptions: Int = DEFAULT_POLL_OPTIONS,
    val pollOptionMaxLength: Int = DEFAULT_POLL_OPTION_LENGTH,
) {
    fun canEdit(sentAt: Long, now: Long = System.currentTimeMillis()): Boolean = edit && (editMaxAgeMs <= 0 || now - sentAt <= editMaxAgeMs)

    fun canDelete(sentAt: Long, now: Long = System.currentTimeMillis()): Boolean = delete && (deleteMaxAgeMs <= 0 || now - sentAt <= deleteMaxAgeMs)

    companion object {
        const val DEFAULT_EDIT_MS = 15 * 60_000L
        const val DEFAULT_DELETE_MS = 48 * 3600_000L
        const val DEFAULT_POLL_OPTIONS = 12
        const val DEFAULT_POLL_OPTION_LENGTH = 100
        val DEFAULT = NetCaps()

        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String?): NetCaps {
            if (text.isNullOrBlank()) return DEFAULT
            val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return DEFAULT
            return NetCaps(
                edit = o.level("edit") ?: true,
                editMaxAgeMs = o.seconds("edit_max_age") ?: DEFAULT_EDIT_MS,
                delete = o.level("delete") ?: true,
                deleteMaxAgeMs = o.seconds("delete_max_age") ?: DEFAULT_DELETE_MS,
                reply = o.level("reply") ?: true,
                reaction = o.level("reaction") ?: true,
                reactionCount = o.int("reaction_count") ?: 1,
                readReceipts = o.bool("read_receipts") ?: true,
                typing = o.bool("typing_notifications") ?: true,
                maxTextLength = o.int("max_text_length")?.coerceAtLeast(0) ?: 0,
                location = o.level("location_message") ?: true,
                poll = o.level("poll") ?: true,
                pollMaxOptions = o.int("poll_max_options")?.takeIf { it >= 2 } ?: DEFAULT_POLL_OPTIONS,
                pollOptionMaxLength = o.int("poll_option_max_length")?.takeIf { it > 0 } ?: DEFAULT_POLL_OPTION_LENGTH,
            )
        }

        /**
         * Netz-Fähigkeiten aus dem NetHello (NetNetwork.caps, Bridge-Link 1.2): Empfängt das Netz Status, darf die Bridge
         * eigene senden? Ohne Angabe (ältere Bridge) nicht.
         */
        fun statusSend(networkCaps: String?): Boolean = flag(networkCaps, "statusSend")

        fun statusReceive(networkCaps: String?): Boolean = flag(networkCaps, "statusReceive")

        private fun flag(text: String?, key: String): Boolean {
            if (text.isNullOrBlank()) return false
            return runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()?.bool(key) ?: false
        }

        /** Stufe ≥ 1 (teilweise oder voll) heißt „geht“; null = keine Angabe. */
        private fun JsonObject.level(key: String): Boolean? = (this[key] as? JsonPrimitive)?.intOrNull?.let { it >= 1 }

        private fun JsonObject.seconds(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }?.let { it * 1000 }

        private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

        private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    }
}
