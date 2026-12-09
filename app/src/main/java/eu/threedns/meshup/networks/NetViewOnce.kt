package eu.threedns.meshup.networks

import eu.threedns.meshup.data.ViewOnce
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.ViewOnceMedia
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Einmal-Ansicht in Netz-Chats (Bridge-Link 1.21, viewonce.v1 – Signal und Telegram; WhatsApp schon vorher mit
 * NetContent.viewOnce): Das Gateway legt das Medium wie bei MeshUp-Kontakten in Payload.Message.viewOnce, die App zeigt die
 * vorhandene Oberfläche („Einmal ansehen“, ui.chat.ViewOnceUi). Beim Öffnen geht `net-read` mit `opened` an die Bridge (genau
 * diese Nachricht, Networks.markOpened); am Handy im Netz geöffnet kommt `net-rr` mit `opened` vom Besitzer – dann ist das
 * Medium auch hier weg. Ohne Android, damit es sich testen lässt.
 *
 * `viewLimit` des Netzes (wie oft bzw. wie lange nach dem Öffnen) ist nur zur Anzeige da und wird nicht gespeichert (keine
 * Spalte dafür): Die App merkt es sich für die Nachrichten, die seit dem Start ankamen ([Limits]).
 *
 * Senden (Bridge-Link 1.24, [SEND_FEATURE]): wie an einen MeshUp-Kontakt – Payload.Message mit dem Medium in `viewOnce`
 * (ViewOnce.wrap), nur ohne Text ([forNet]); das Gateway macht daraus `net.send` mit `viewOnce: true`. Angeboten wird es nur,
 * wo die Bridge [SEND_FEATURE] nennt und das Netz `caps.viewOnceSend: true` ([sendKinds]).
 */
object NetViewOnce {
    /**
     * Art der Nachricht: Sprachnachricht, wenn die App sie als solche erkannt hat ([voice]: inline bzw. als lange
     * Sprachnachricht im Angebot), Foto (inline bzw. als Datei-Angebot mit image/… – große Fotos etwa aus Signal), sonst Video.
     */
    fun kind(media: ViewOnceMedia, voice: Boolean): Int = when {
        voice -> MessageKind.VOICE
        media.image != null || media.file?.mime?.startsWith("image/") == true -> MessageKind.IMAGE
        else -> MessageKind.FILE
    }

    /** Grenze laut Netz für die Anzeige: Sekunden nach dem Öffnen (aufgerundet) bzw. null ohne Angabe. */
    fun limitSeconds(limitMs: Long): Int? = limitMs.takeIf { it > 0 }?.let { ((it + 999) / 1000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }

    /** Grenzen laut Netz je Nachricht (nur zur Anzeige, nur im Speicher) – höchstens [MAX] Nachrichten, die neuesten bleiben. */
    class Limits {
        data class Limit(val count: Int, val ms: Long)

        private val map = LinkedHashMap<String, Limit>()

        @Synchronized
        fun put(messageId: String, media: ViewOnceMedia) {
            if (media.limitCount <= 0 && media.limitMs <= 0) return
            map.remove(messageId)
            map[messageId] = Limit(media.limitCount.coerceAtLeast(0), media.limitMs.coerceAtLeast(0))
            while (map.size > MAX) map.remove(map.keys.first())
        }

        @Synchronized
        fun get(messageId: String): Limit? = map[messageId]

        companion object {
            const val MAX = 500
        }
    }

    // ---------------------------------------------------------------- Senden (Bridge-Link 1.24)

    /** Feature des Bridge-Links: Einmal-Ansichten auch ins Netz senden (Payload.Message.viewOnce → net.send mit viewOnce). */
    const val SEND_FEATURE = "viewoncesend.v1"

    /** Namen der Arten in `caps.viewOnceKinds` (und am Computer, netCaps.viewOnceKinds). */
    const val KIND_IMAGE = "image"
    const val KIND_VIDEO = "video"
    const val KIND_VOICE = "voice"

    /** Ohne `caps.viewOnceKinds`: Fotos und Videos. */
    val DEFAULT_KINDS: Set<ViewOnce.Kind> = setOf(ViewOnce.Kind.PHOTO, ViewOnce.Kind.VIDEO)

    /** Arten von Netz-Chats, in denen es nie geht: Status-Chat, Kanäle, Communitys selbst. */
    private val NO_SEND_KINDS = setOf(NetStories.KIND_STATUS, "channel", NetCommunity.KIND_SPACE)

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Was sich als Einmal-Ansicht ins Netz senden lässt: Die Bridge nennt [SEND_FEATURE] in [features], das Netz hat
     * `caps.viewOnceSend: true` ([networkCaps], NetHello networks[].caps), dazu `viewOnceKinds` ("image", "video", "voice";
     * fehlt = Fotos und Videos, Unbekanntes zählt nicht). Nie im Status-Chat, in Kanälen und Communitys ([netKind]).
     * Leer = gar nicht – dann bietet die App den Schalter nicht an. [chatCaps]: Fähigkeiten des Chats (NetChat.caps) – meldet
     * die Bridge dort `viewOnceSend: false` (Telegram-Gruppen, Kanäle, eigener Chat …), geht es in diesem Chat nicht.
     */
    fun sendKinds(features: List<String>, networkCaps: String?, netKind: String? = null, chatCaps: String? = null): Set<ViewOnce.Kind> {
        if (SEND_FEATURE !in features || netKind in NO_SEND_KINDS || networkCaps.isNullOrBlank()) return emptySet()
        if (chatCaps?.takeIf { it.isNotBlank() }?.let { c -> runCatching { json.parseToJsonElement(c) as? JsonObject }.getOrNull() }
                ?.get("viewOnceSend")?.let { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.booleanOrNull } == false
        ) {
            return emptySet()
        }
        val caps = runCatching { json.parseToJsonElement(networkCaps) as? JsonObject }.getOrNull() ?: return emptySet()
        // Nur ein echter Wahrheitswert (nicht der Text "true").
        if ((caps["viewOnceSend"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull != true) return emptySet()
        val list = caps["viewOnceKinds"] as? JsonArray ?: return DEFAULT_KINDS
        return list.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::kindOfName) }.toSet()
    }

    /** Art zu ihrem Namen in `viewOnceKinds`; null = unbekannt. */
    fun kindOfName(name: String): ViewOnce.Kind? = when (name) {
        KIND_IMAGE -> ViewOnce.Kind.PHOTO
        KIND_VIDEO -> ViewOnce.Kind.VIDEO
        KIND_VOICE -> ViewOnce.Kind.VOICE
        else -> null
    }

    /** Name der Art in `viewOnceKinds` (für den Computer). */
    fun nameOf(kind: ViewOnce.Kind): String = when (kind) {
        ViewOnce.Kind.PHOTO -> KIND_IMAGE
        ViewOnce.Kind.VIDEO -> KIND_VIDEO
        ViewOnce.Kind.VOICE -> KIND_VOICE
    }

    /**
     * Art einer ausgehenden Einmal-Ansicht nach ihrem Medium: Sprachnachricht (inline bzw. als lange Sprachnachricht im
     * Angebot, audio/…), Foto (inline bzw. image/…), sonst Video; null = kein Medium.
     */
    fun sendKindOf(media: ViewOnceMedia): ViewOnce.Kind? = when {
        media.audio != null -> ViewOnce.Kind.VOICE
        media.image != null -> ViewOnce.Kind.PHOTO
        media.file == null -> null
        media.file.mime.startsWith("audio/") -> ViewOnce.Kind.VOICE
        media.file.mime.startsWith("image/") -> ViewOnce.Kind.PHOTO
        else -> ViewOnce.Kind.VIDEO
    }

    /** Lässt sich [p] (mit viewOnce) bei den Arten [kinds] ins Netz senden? Ohne viewOnce immer. */
    fun allowed(p: Payload.Message, kinds: Set<ViewOnce.Kind>): Boolean {
        val media = p.viewOnce ?: return true
        return sendKindOf(media)?.let { it in kinds } == true
    }

    /**
     * Einmal-Ansicht für die Bridge: wie an einen MeshUp-Kontakt (ViewOnce.wrap), aber ohne Text – der Hinweis für ältere
     * MeshUp-Versionen wäre im Netz eine Bildunterschrift – und ohne Erwähnungen. Antwort, Thread und Timer bleiben. Andere
     * Nachrichten kommen unverändert zurück.
     */
    fun forNet(p: Payload.Message): Payload.Message = if (p.viewOnce == null) p else p.copy(text = null, mentions = emptyList(), link = null)
}
