package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.networks.NetGroupInvites
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Funktionsstufe 52 (desktop/src/renderer/netinvite.js, threadview.js): WhatsApp-Erweiterungen aus Bridge-Link 1.28 am Computer.
 *
 *  - Einladung in eine Gruppe bzw. Community (groupinvite.v1, networks.NetGroupInvites): Nachrichten tragen [messageFields]
 *    `netInvite` {name, parent, caption, expiresAt, expired, joinable, image} – die Karte zeigt der Computer selbst, das Bild der
 *    Gruppe holt er mit „media“ {message, thumb: true}. Ältere Computer zeigen `text` („Einladung zur WhatsApp-Gruppe „…““).
 *  - „joinInvite“ ([JOIN]) {message} tritt mit der Einladung dieser Nachricht bei, {chat, link} über einen Einladungslink – derselbe
 *    Weg wie in der App (Networks.joinInvite) → {chat} (App-ID des Chats der Gruppe) bzw. {pending: true}; Fehler mit dem Text der
 *    Bridge (Code NET_SETTING). netCaps der Netz-Chats tragen [capsFields]: `joinInvite` (die Bridge kann beitreten) und
 *    `inviteLinks` (Anfänge der Einladungslinks, unter denen „Gruppe beitreten“ steht).
 *  - Einmal-Ansicht nur am Handy (viewonceunavailable.v1): `viewOnceElsewhere` true an der Nachricht – der Computer zeigt die
 *    Zeile im Stil der Einmal-Ansicht; ältere zeigen `text`.
 *  - Kommentare in Ankündigungsgruppen (threadreplies.v1): Netz-Chats tragen `threadReplies` (DesktopWriteAccess.chatFields) –
 *    im Thread steht die Eingabe trotz `readOnly`.
 *
 * Ältere Handys schicken nichts davon (phonecompat.js, `netInvites`).
 */
internal object DesktopNetInvites {
    /** Ab dieser Stufe des Handys (DesktopProtocol.API_LEVEL). */
    const val API = 52

    const val JOIN = "joinInvite"

    /** Felder einer Nachricht für den Computer (an anderen fehlen sie). */
    fun messageFields(m: MessageEntity, now: Long): Array<Pair<String, Any?>> {
        val invite = if (m.deleted) null else NetGroupInvites.decode(m.netInvite)
        return arrayOf(
            "netInvite" to invite?.let {
                obj(
                    "name" to it.name,
                    "parent" to it.parent,
                    "caption" to it.caption,
                    "expiresAt" to it.expiresAt.takeIf { at -> at > 0 },
                    "expired" to it.expired(now),
                    "joinable" to NetGroupInvites.joinable(it, m.outgoing, now),
                    "image" to (m.mediaPath != null),
                )
            },
            "viewOnceElsewhere" to (m.netViewOnceElsewhere && !m.deleted).takeIf { it },
        )
    }

    /** Felder für netCaps eines Netz-Chats: `joinInvite` und – nur, wenn es welche gibt – `inviteLinks`. */
    fun capsFields(canJoin: Boolean, prefixes: List<String>): Map<String, JsonElement> = buildMap {
        put("joinInvite", JsonPrimitive(canJoin))
        if (canJoin && prefixes.isNotEmpty()) put("inviteLinks", JsonArray(prefixes.map(::JsonPrimitive)))
    }

    /** Antwort auf [JOIN]: der Chat der Gruppe bzw. pending. */
    fun result(chat: String?): JsonObject = if (chat != null) obj("chat" to chat) else obj("pending" to true)
}
