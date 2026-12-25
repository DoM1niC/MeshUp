package eu.threedns.meshup.networks

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Fähigkeiten eines Netz-Chats laut Bridge (NetChat.caps = RoomFeatures der Bridge als JSON, Plan §5.3, §11.2) – danach
 * blendet die App Bearbeiten, Löschen, Antworten, Reaktionen, Standort, Umfragen und Anhänge ein oder aus.
 * Unterstützungsstufen wie in der Bridge: −2 abgelehnt, −1 verworfen, 0 nicht unterstützt, 1 teilweise, 2 voll.
 *
 * Fehlen die Fähigkeiten ganz (ältere Bridge, Chat noch ohne Stand, leeres Objekt), gilt, was MeshUp selbst kann – mit den
 * Fristen des Netzes, soweit bekannt ([defaultFor]: WhatsApp 15 Minuten bearbeiten und 48 Stunden löschen, LinkedIn je eine
 * Stunde, Signal je 24 Stunden, sonst ohne Frist; ganz ohne Netz wie MeshUp: 15 Minuten bzw. 48 Stunden) –, antworten,
 * reagieren, Standort, Umfragen und alle Anhänge. Kommen sie, heißt eine
 * fehlende Angabe „nicht unterstützt“: bridgev2 lässt Stufe 0 und `false` beim Kodieren weg (omitzero) – so meldet etwa
 * Snapchat, dass es weder Bearbeiten noch Umfragen kann. Fehlt dann eine Frist (edit_max_age, delete_max_age), gilt keine.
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
    /**
     * Anhänge, die das Netz annimmt (Nachrichtenarten aus „file“ der RoomFeatures mit mindestens einem Dateityp ab Stufe 1:
     * [FILE_IMAGE], [FILE_VIDEO], [FILE_AUDIO], [FILE_VOICE], [FILE_DOCUMENT] …); null = ohne Angabe, alle.
     */
    val files: Set<String>? = null,
    /**
     * Mitgliederverwaltung, die das Netz im Chat erlaubt („member_actions“ der RoomFeatures, je Aktion ab Stufe 1, Bridge-Link
     * 1.14): [NetMembers.KICK], [NetMembers.BAN], [NetMembers.UNBAN], [NetMembers.INVITE] … Ohne Angabe nichts – auch
     * ganz ohne Fähigkeiten, denn MeshUp selbst kann in fremden Gruppen niemanden entfernen. Nennt das Netz „ban“, aber
     * „unban“ gar nicht (mautrix kennt die Aktion nicht), geht Entbannen mit.
     */
    val memberActions: Set<String> = emptySet(),
    /**
     * Threads wie Matrix m.thread („thread“ der RoomFeatures ab Stufe 1, data.Threads): Nur dann bietet die App „Im Thread
     * antworten“ an. Ohne Angabe nicht – auch ganz ohne Fähigkeiten, denn eine ältere Bridge reicht Threads nicht weiter. Kommen
     * trotzdem Nachrichten mit Thread herein, zeigt die App sie als Thread (die Daten gewinnen).
     */
    val thread: Boolean = false,
    /**
     * Entsperren geht nicht über die Bridge („no_unblock“ der RoomFeatures, Bridge-Link 1.21 block.v1): Die App bietet in
     * diesem Einzelchat kein „Entsperren“ an. Ohne Angabe geht es.
     */
    val noUnblock: Boolean = false,
) {
    fun canEdit(sentAt: Long, now: Long = System.currentTimeMillis()): Boolean = editBlock(sentAt, now) == null

    /** Warum eine eigene Nachricht von [sentAt] nicht mehr zu bearbeiten ist; null = sie ist es. */
    fun editBlock(sentAt: Long, now: Long = System.currentTimeMillis()): EditBlock? = when {
        !edit -> EditBlock.UNSUPPORTED
        editMaxAgeMs > 0 && now - sentAt > editMaxAgeMs -> EditBlock.TOO_LATE
        else -> null
    }

    enum class EditBlock { UNSUPPORTED, TOO_LATE }

    fun canDelete(sentAt: Long, now: Long = System.currentTimeMillis()): Boolean = delete && (deleteMaxAgeMs <= 0 || now - sentAt <= deleteMaxAgeMs)

    /** Nimmt das Netz Anhänge der Art [type] (etwa [FILE_IMAGE]) an? */
    fun canSendFile(type: String): Boolean = files == null || type in files

    /** Fotos aus der Galerie bzw. von der Kamera. */
    val images: Boolean get() = canSendFile(FILE_IMAGE)

    val videos: Boolean get() = canSendFile(FILE_VIDEO)

    /** Fotos oder Videos – Galerie und Kamera. */
    val visualMedia: Boolean get() = images || videos

    /** Audiodateien (nicht Sprachnachrichten). */
    val audio: Boolean get() = canSendFile(FILE_AUDIO)

    /** Sprachnachrichten; ein Netz ohne eigene Art dafür, das Audiodateien nimmt, bekommt sie als Audio. */
    val voice: Boolean get() = canSendFile(FILE_VOICE) || canSendFile(FILE_AUDIO)

    val documents: Boolean get() = canSendFile(FILE_DOCUMENT)

    /** Irgendein Anhang (Datei, Foto, Video, Audio) – ohne das gehen auch geteilte Dateien nicht. */
    val anyFile: Boolean get() = files == null || files.isNotEmpty()

    /**
     * Für den Computer (DesktopApi, an Netz-Chats als netCaps; desktop/src/renderer/netcaps.js): was der Chat kann, je
     * true/false. [cards] = Kontakte und Termine (Networks.cardsAllowed). Bearbeiten und Löschen rechnet das Handy dort
     * zusätzlich je Nachricht aus (Frist).
     */
    fun flags(cards: Boolean): Map<String, Boolean> = linkedMapOf(
        "reply" to reply,
        "react" to reaction,
        "edit" to edit,
        "delete" to delete,
        "poll" to poll,
        "location" to location,
        "cards" to cards,
        "images" to images,
        "videos" to videos,
        "audio" to audio,
        "voice" to voice,
        "files" to documents,
        "typing" to typing,
        "thread" to thread,
    )

    companion object {
        const val DEFAULT_EDIT_MS = 15 * 60_000L
        const val DEFAULT_DELETE_MS = 48 * 3600_000L
        const val DEFAULT_POLL_OPTIONS = 12
        const val DEFAULT_POLL_OPTION_LENGTH = 100
        val DEFAULT = NetCaps()

        /**
         * Fristen der Netze laut ihren Bridges (mautrix: EditMaxAge bzw. DeleteMaxAge der Fähigkeiten) – für Chats, deren
         * Fähigkeiten noch fehlen. Nicht genannte Netze (Telegram, Discord, Matrix …) haben keine Frist.
         */
        private val NETWORK_EDIT_MS = mapOf("whatsapp" to 15 * 60_000L, "linkedin" to 60 * 60_000L, "signal" to 24 * 3600_000L)
        private val NETWORK_DELETE_MS = mapOf("whatsapp" to 48 * 3600_000L, "linkedin" to 60 * 60_000L, "signal" to 24 * 3600_000L)

        /** Fähigkeiten ohne Angabe der Bridge: wie MeshUp, mit den Fristen von [network] (ohne Netz die von MeshUp). */
        fun defaultFor(network: String?): NetCaps =
            if (network.isNullOrBlank()) DEFAULT else DEFAULT.copy(editMaxAgeMs = NETWORK_EDIT_MS[network] ?: 0, deleteMaxAgeMs = NETWORK_DELETE_MS[network] ?: 0)

        /** Nachrichtenarten in „file“ der RoomFeatures (Matrix-msgtypes bzw. die Fähigkeits-Arten von mautrix). */
        const val FILE_IMAGE = "m.image"
        const val FILE_VIDEO = "m.video"
        const val FILE_AUDIO = "m.audio"
        const val FILE_DOCUMENT = "m.file"
        const val FILE_VOICE = "org.matrix.msc3245.voice"
        const val FILE_GIF = "fi.mau.gif"
        const val FILE_STICKER = "m.sticker"

        private val json = Json { ignoreUnknownKeys = true }

        /** Fähigkeiten aus dem JSON der Bridge; fehlen sie, [defaultFor] das Netz [network] des Chats. */
        fun parse(text: String?, network: String? = null): NetCaps {
            if (text.isNullOrBlank()) return defaultFor(network)
            val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return defaultFor(network)
            if (o.isEmpty()) return defaultFor(network)
            return NetCaps(
                edit = o.level("edit") ?: false,
                editMaxAgeMs = o.seconds("edit_max_age") ?: 0,
                delete = o.level("delete") ?: false,
                deleteMaxAgeMs = o.seconds("delete_max_age") ?: 0,
                reply = o.level("reply") ?: false,
                reaction = o.level("reaction") ?: false,
                reactionCount = o.int("reaction_count") ?: 1,
                readReceipts = o.bool("read_receipts") ?: false,
                typing = o.bool("typing_notifications") ?: false,
                maxTextLength = o.int("max_text_length")?.coerceAtLeast(0) ?: 0,
                location = o.level("location_message") ?: false,
                poll = o.level("poll") ?: false,
                pollMaxOptions = o.int("poll_max_options")?.takeIf { it >= 2 } ?: DEFAULT_POLL_OPTIONS,
                pollOptionMaxLength = o.int("poll_option_max_length")?.takeIf { it > 0 } ?: DEFAULT_POLL_OPTION_LENGTH,
                files = fileTypes(o["file"] as? JsonObject),
                memberActions = memberActions(o["member_actions"] as? JsonObject),
                thread = o.level("thread") ?: false,
                noUnblock = o.bool("no_unblock") ?: o.level("no_unblock") ?: false,
            )
        }

        /** Aktionen in „member_actions“ ab Stufe 1; „unban“ ohne eigene Angabe wie „ban“. */
        private fun memberActions(actions: JsonObject?): Set<String> {
            if (actions == null) return emptySet()
            val out = actions.keys.filterTo(LinkedHashSet()) { actions.level(it) == true }
            if (NetMembers.BAN in out && NetMembers.UNBAN !in actions) out += NetMembers.UNBAN
            return out
        }

        /** Arten in „file“, die mindestens einen Dateityp ab Stufe 1 annehmen (FileFeatures.mime_types). */
        private fun fileTypes(file: JsonObject?): Set<String> {
            if (file == null) return emptySet()
            return file.entries.filter { (_, v) ->
                val mimes = (v as? JsonObject)?.get("mime_types") as? JsonObject ?: return@filter false
                mimes.values.any { (it as? JsonPrimitive)?.let { p -> p.intOrNull?.toDouble() ?: p.doubleOrNull }?.let { level -> level >= 1 } == true }
            }.mapTo(LinkedHashSet()) { it.key }
        }

        /**
         * Netz-Fähigkeiten aus dem NetHello (NetNetwork.caps, Bridge-Link 1.2): Empfängt das Netz Status, darf die Bridge
         * eigene senden? Ohne Angabe (ältere Bridge, Netz ohne Status wie Snapchat) nicht.
         */
        fun statusSend(networkCaps: String?): Boolean = flag(networkCaps, "statusSend") ?: false

        fun statusReceive(networkCaps: String?): Boolean = flag(networkCaps, "statusReceive") ?: false

        /**
         * Kann das Netz Kontakte und Termine als eigene Nachricht senden (NetNetwork.caps „cards“)? Ohne Angabe entscheidet
         * rich.v1 der Bridge allein – so war es, bevor es mehr als ein Netz gab.
         */
        fun cardsSend(networkCaps: String?): Boolean = flag(networkCaps, "cards") ?: true

        /**
         * Lässt sich ein neuer Chat per Telefonnummer beginnen (NetNetwork.caps „lookupPhone“)? null = keine Angabe – dann
         * schätzt die App es (siehe Networks.phoneLookup).
         */
        fun lookupPhone(networkCaps: String?): Boolean? = flag(networkCaps, "lookupPhone")

        /**
         * Karten (Kontakte, Termine) in einen Netz-Chat: Die Bridge kann sie ([rich] = rich.v1), das Netz sagt nicht nein
         * ([cardsSend]) und der Chat nimmt überhaupt Anhänge an ([chat]) – ein Netz nur für Text (etwa Snapchat) kann auch
         * keine Kontakte senden, selbst wenn seine Bridge rich.v1 nennt.
         */
        fun cards(rich: Boolean, networkCaps: String?, chat: NetCaps): Boolean = rich && cardsSend(networkCaps) && chat.anyFile

        /**
         * Meldet das Netz „abgespielt“ bei Sprachnachrichten und nimmt es an (NetNetwork.caps „played“, Bridge-Link 1.20 –
         * WhatsApp)? Ohne Angabe nicht.
         */
        fun played(networkCaps: String?): Boolean = flag(networkCaps, "played") ?: false

        /**
         * Lassen sich Kontakte im Netz blockieren (NetNetwork.caps „block“, Bridge-Link 1.21 block.v1 – WhatsApp, Signal,
         * Telegram, LinkedIn)? Ohne Angabe nicht.
         */
        fun block(networkCaps: String?): Boolean = flag(networkCaps, "block") ?: false

        /** Beim Blockieren auch als Spam melden (NetNetwork.caps „blockSpam“; WhatsApp nicht)? Ohne Angabe nicht. */
        fun blockSpam(networkCaps: String?): Boolean = flag(networkCaps, "blockSpam") ?: false

        /**
         * Findet die Nutzersuche der Bridge mehr als die Kontaktliste (NetNetwork.caps „search“, Bridge-Link 1.21 search.v1 –
         * Telegram, LinkedIn, Discord)? Ohne Angabe nicht.
         */
        fun search(networkCaps: String?): Boolean = flag(networkCaps, "search") ?: false

        /**
         * Holt die App die Ergebnisse von Netz-Umfragen über die Bridge (NetNetwork.caps „pollResults“, Bridge-Link 1.21 –
         * Telegram, wo Stimmen nicht einzeln kommen)? Ohne Angabe nicht.
         */
        fun pollResults(networkCaps: String?): Boolean = flag(networkCaps, "pollResults") ?: false

        /**
         * Ändert die Bridge auch Bildunterschriften (NetNetwork.caps „captionEdit“, Bridge-Link 1.32 – WhatsApp, Signal, Telegram,
         * Discord, Matrix)? Ohne Angabe (ältere Bridge) nur Texte, siehe [NetEdit].
         */
        fun captionEdit(networkCaps: String?): Boolean = flag(networkCaps, "captionEdit") ?: false

        /** Tauscht das Netz den Online-Status aus (NetNetwork.caps „presence“)? Ohne Angabe gilt presence.v1 der Bridge. */
        fun presence(networkCaps: String?): Boolean = flag(networkCaps, "presence") ?: true

        /**
         * Meldet das Netz den Online-Status aller Kontakte laufend, nicht nur der Chats, in die jemand schaut (NetNetwork.caps
         * „presenceAll“, etwa Steam)? Dann bleibt er nach dem Verlassen eines Chats stehen. Ohne Angabe nicht (WhatsApp).
         */
        fun presenceAll(networkCaps: String?): Boolean = flag(networkCaps, "presenceAll") ?: false

        /** Hat das Netz eine Kontaktliste (NetNetwork.caps „contacts“, NetCommand „contacts“)? Ohne Angabe ja. */
        fun contacts(networkCaps: String?): Boolean = flag(networkCaps, "contacts") ?: true

        /**
         * Lässt sich ein neuer Chat per Kennung im Netz beginnen, etwa per Matrix-ID (NetNetwork.caps „lookupId“)? Die
         * Kennung geht unverändert an create_dm. Ohne Angabe nicht – bisher kannte kein Netz das.
         */
        fun lookupId(networkCaps: String?): Boolean = flag(networkCaps, "lookupId") ?: false

        /** Liste von Texten aus NetNetwork.caps (etwa „inviteLinks“, Bridge-Link 1.28); leer = fehlt bzw. keine Liste. */
        fun stringList(networkCaps: String?, key: String): List<String> =
            (obj(networkCaps)?.get(key) as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()

        /** Beispiel für die Kennung im Netz (NetNetwork.caps „idHint“, etwa „@name:server“); null = keins. */
        fun idHint(networkCaps: String?): String? = obj(networkCaps)?.let { (it["idHint"] as? JsonPrimitive)?.contentOrNull }?.takeIf { it.isNotBlank() }

        /**
         * Lässt sich in diesem Chat ein Sprachanruf über die Bridge führen (NetChat.caps „call“, etwa {"audio": true,
         * "video": false}; Stufe 3)? Ohne Angabe nicht: Das Gateway nennt call.v2 schon, wenn irgendeine seiner Bridges Anrufe
         * kann – ob dieser Chat es kann, sagt nur seine eigene Fähigkeit. „audio“ als Wahrheitswert oder Stufe (≥ 1).
         */
        fun callAudio(chatCaps: String?): Boolean = (obj(chatCaps)?.get("call") as? JsonObject)?.let { it.bool("audio") ?: it.level("audio") } == true

        /** Videoanruf über die Bridge (caps.call.video, Stufe 4). */
        fun callVideo(chatCaps: String?): Boolean = (obj(chatCaps)?.get("call") as? JsonObject)?.let { it.bool("video") ?: it.level("video") } == true

        private fun flag(text: String?, key: String): Boolean? = obj(text)?.bool(key)

        private fun obj(text: String?): JsonObject? {
            if (text.isNullOrBlank()) return null
            return runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        }

        /** Stufe ≥ 1 (teilweise oder voll) heißt „geht“; null = keine Angabe. */
        /** Auch als Kommazahl („2.0“ – so kommen die Stufen live mitunter an). */
        private fun JsonObject.level(key: String): Boolean? =
            (this[key] as? JsonPrimitive)?.let { it.intOrNull?.toDouble() ?: it.doubleOrNull }?.let { it >= 1 }

        private fun JsonObject.seconds(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull?.takeIf { it >= 0 }?.let { it * 1000 }

        private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

        private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    }
}
