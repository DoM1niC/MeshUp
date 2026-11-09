package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.GroupInviteInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Einladungen in Gruppen bzw. Communities eines Netzes als Karte (Bridge-Link 1.28, groupinvite.v1, docs/netze.md „Einladungen in
 * Gruppen“) – ohne Android, damit es sich testen lässt.
 *
 * Eingang: Payload.Message.groupInvite ([GroupInviteInfo]) wird [Invite] und liegt als JSON in MessageEntity.netInvite ([encode],
 * [decode]); das Bild der Gruppe in mediaPath, in text die Zeile für Chatliste, Suche und Zitate (Networks.onMessage). Die Blase
 * zeigt eine Karte (ui.chat.NetInviteContent) mit „Beitreten“ – nicht bei eigenen Einladungen und nicht nach dem Ablauf.
 *
 * Beitreten: `net.cmd join_invite` mit `{chatId, jid, code, expiresAt, inviter}` ([joinArgs]) bzw. mit einem Einladungslink
 * `{chatId, link}` ([linkArgs]; Präfixe aus NetNetwork.caps „inviteLinks“, [linkPrefixes], [inviteLinkIn]) – nur, wenn die Bridge
 * [FEATURE] nennt. Antwort `{chatId}` (die App öffnet den Chat) bzw. `{pending: true}` (ein Admin muss den Beitritt freigeben),
 * [JoinResult].
 */
object NetGroupInvites {
    const val FEATURE = "groupinvite.v1"
    const val CMD = "join_invite"

    /** Höchstlängen wie im Gateway (translate.js groupInviteInfo). */
    const val MAX_ID = 200
    const val MAX_NAME = 200
    const val MAX_CAPTION = 4000

    /** Größtes Bild einer Gruppe, das die App übernimmt (WhatsApp schickt wenige KiB). */
    const val MAX_THUMBNAIL = 256 * 1024

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    /** Eine Einladung, wie sie in MessageEntity.netInvite liegt. */
    @Serializable
    data class Invite(
        val jid: String,
        val code: String,
        val expiresAt: Long = 0,
        val name: String? = null,
        val inviter: String? = null,
        val parent: Boolean = false,
        val caption: String? = null,
    ) {
        /** Abgelaufen zur Zeit [now] (ms)? Ohne Ablauf nie. */
        fun expired(now: Long): Boolean = expiresAt in 1..now
    }

    /** [GroupInviteInfo] aus dem Gateway prüfen: null, wenn JID oder Code fehlen bzw. unbrauchbar sind (dann bleibt der Text). */
    fun accept(info: GroupInviteInfo?): Invite? {
        if (info == null) return null
        val jid = info.jid.takeIf(::idOk) ?: return null
        val code = info.code.takeIf(::idOk) ?: return null
        return Invite(
            jid = jid,
            code = code,
            expiresAt = info.expiresAt.coerceAtLeast(0),
            name = info.name?.trim()?.take(MAX_NAME)?.ifEmpty { null },
            inviter = info.inviter?.takeIf(::idOk),
            parent = info.parent,
            caption = info.caption?.trim()?.take(MAX_CAPTION)?.ifEmpty { null },
        )
    }

    private fun idOk(s: String): Boolean = s.isNotBlank() && s.length <= MAX_ID && s.none { it.isWhitespace() }

    fun encode(invite: Invite): String = json.encodeToString(Invite.serializer(), invite)

    /** MessageEntity.netInvite lesen; null = keine bzw. unlesbar. */
    fun decode(s: String?): Invite? = s?.let { runCatching { json.decodeFromString(Invite.serializer(), it) }.getOrNull() }

    /**
     * Zeile für Chatliste, Suche, Zitate und Benachrichtigung: [label] („Einladung zur WhatsApp-Gruppe“), dahinter der Name in
     * Anführungszeichen und in einer neuen Zeile der Text des Einladenden.
     */
    fun summary(invite: Invite, label: String): String = buildString {
        append(label)
        invite.name?.let { append(" „").append(it).append('“') }
        invite.caption?.let { append('\n').append(it) }
    }

    /** Kann ich mit [invite] beitreten? Nicht bei eigenen ([outgoing]), abgelaufenen bzw. ohne Einladenden. */
    fun joinable(invite: Invite, outgoing: Boolean, now: Long): Boolean = !outgoing && !invite.expired(now) && invite.inviter != null

    /** Argumente von join_invite mit der Einladung; [chatId] = der Chat, in dem sie kam (bestimmt den Login bei der Bridge). */
    fun joinArgs(chatId: String, invite: Invite): JsonObject = buildJsonObject {
        put("chatId", chatId)
        put("jid", invite.jid)
        put("code", invite.code)
        if (invite.expiresAt > 0) put("expiresAt", invite.expiresAt)
        invite.inviter?.let { put("inviter", it) }
    }

    /** Argumente von join_invite mit einem Einladungslink. */
    fun linkArgs(chatId: String, link: String): JsonObject = buildJsonObject {
        put("chatId", chatId)
        put("link", link)
    }

    /** Antwort von join_invite: [chatId] der Gruppe bei der Bridge bzw. [pending] (Freigabe durch einen Admin nötig). */
    data class JoinResult(val chatId: String?, val pending: Boolean)

    fun result(data: JsonObject?): JoinResult {
        val chat = data?.get("chatId")?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }?.takeIf { it.isNotBlank() }
        val pending = data?.get("pending")?.let { runCatching { it.jsonPrimitive.contentOrNull == "true" }.getOrNull() } == true
        return JoinResult(chat, pending && chat == null)
    }

    /** Präfixe der Einladungslinks eines Netzes aus NetNetwork.caps (JSON, „inviteLinks“); leer = keine. */
    fun linkPrefixes(networkCaps: String?): List<String> = NetCaps.stringList(networkCaps, "inviteLinks")
        .filter { it.startsWith("https://") && it.length in 10..100 }

    /**
     * Der erste Einladungslink mit einem der [prefixes] in [text] (bis zum nächsten Leerraum, ohne Satzzeichen am Ende); null =
     * keiner. Nur, wenn nach dem Präfix ein Code folgt.
     */
    fun inviteLinkIn(text: String?, prefixes: List<String>): String? {
        if (text.isNullOrEmpty() || prefixes.isEmpty()) return null
        for (word in text.split(Regex("\\s+"))) {
            for (p in prefixes) {
                val i = word.indexOf(p)
                if (i < 0) continue
                val link = word.substring(i).trimEnd('.', ',', ';', ':', '!', '?', ')', '»', '“', '"', '\'')
                val code = link.removePrefix(p)
                if (code.isNotEmpty() && code.length <= MAX_ID && code.all { it.isLetterOrDigit() || it == '-' || it == '_' }) return link
            }
        }
        return null
    }
}
