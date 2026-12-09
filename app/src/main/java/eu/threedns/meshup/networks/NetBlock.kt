package eu.threedns.meshup.networks

import androidx.annotation.StringRes
import eu.threedns.meshup.R
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Kontakte im Netz blockieren und freigeben (Bridge-Link 1.21, Feature block.v1) – in Netz-Einzelchats wie bei MeshUp-Kontakten:
 * Menü und Info „Blockieren“ bzw. „Freigeben“, blockiert steht statt der Eingabe „Du hast … blockiert“. Ohne Android, damit es
 * sich testen lässt.
 *
 * Befehl `net.cmd block` mit `args {chatId, block, reportSpam?}` ([args]) – chatId ist der Einzelchat. Die Antwort ist
 * `{chatId, blocked}` ([resultBlocked]), danach kommt der neue Stand als NetChat.blocked (conversations.netBlocked). Angeboten
 * wird es nur, wenn die Bridge [FEATURE] nennt, das Netz es kann (NetNetwork.caps „block“, [NetCaps.block]) und der Chat ein
 * Einzelchat ist; „Auch melden“ nur mit „blockSpam“ ([NetCaps.blockSpam], WhatsApp nicht), „Freigeben“ nicht, wenn der Chat
 * „no_unblock“ meldet ([NetCaps.noUnblock]).
 */
object NetBlock {
    const val FEATURE = "block.v1"
    const val CMD = "block"

    /** Art „Einzelchat“ in NetChat.kind. */
    private const val KIND_DM = "dm"

    /**
     * Was die App in einem Netz-Einzelchat anbietet: [block] = Blockieren, [unblock] = Freigeben, [spam] = beim Blockieren
     * „Auch melden“, [blocked] = gerade blockiert (laut Bridge). [notice] = statt der Eingabe der Hinweis „Du hast …
     * blockiert“.
     */
    data class Options(val block: Boolean, val unblock: Boolean, val spam: Boolean, val blocked: Boolean) {
        /** Eintrag im Menü bzw. in der Info: blockiert „Freigeben“ (sofern möglich), sonst „Blockieren“. */
        val action: Boolean get() = if (blocked) unblock else block

        /** Statt der Eingabe der Hinweis (auch ohne Freigeben – dann ohne „Tippe zum Freigeben“). */
        val notice: Boolean get() = blocked

        companion object {
            val NONE = Options(block = false, unblock = false, spam = false, blocked = false)
        }
    }

    /** Ist der Netz-Chat ein Einzelchat ([netKind] „dm“ mit einem Gegenüber [peerKey])? */
    fun isDm(netKind: String?, peerKey: String?): Boolean = peerKey != null && (netKind == KIND_DM || netKind == null)

    /**
     * [supported] = die Bridge nennt [FEATURE], [networkCaps] = NetNetwork.caps des Netzes, [dm] = [isDm], [blocked] =
     * conversations.netBlocked, [chat] = Fähigkeiten des Chats. Ohne Feature bzw. Fähigkeit nichts anzubieten – blockiert
     * bleibt der Hinweis trotzdem stehen (etwa nach einem Wechsel der Bridge), nur ohne Freigeben.
     */
    fun options(supported: Boolean, networkCaps: String?, dm: Boolean, blocked: Boolean, chat: NetCaps): Options {
        if (!dm) return Options.NONE
        if (!supported || !NetCaps.block(networkCaps)) return Options.NONE.copy(blocked = blocked)
        return Options(block = true, unblock = !chat.noUnblock, spam = NetCaps.blockSpam(networkCaps), blocked = blocked)
    }

    /** args des Befehls: reportSpam nur beim Blockieren und nur, wenn gewünscht (sonst fehlt es). */
    fun args(chatId: String, block: Boolean, reportSpam: Boolean = false): JsonObject = buildJsonObject {
        put("chatId", chatId)
        put("block", block)
        if (block && reportSpam) put("reportSpam", true)
    }

    /** Stand laut Antwort der Bridge (`blocked`); null = fehlt bzw. unbrauchbar. */
    fun resultBlocked(data: JsonObject?): Boolean? = (data?.get("blocked") as? JsonPrimitive)?.booleanOrNull

    /**
     * Wie ein Fehler der Bridge erklärt wird: [res] = eigener Text (%1$s = Name des Netzes), [bridgeMessage] = stattdessen die
     * Meldung der Bridge wörtlich (etwa „WhatsApp nimmt keine Spam-Meldung an – nicht blockiert“) – außer der des Gateways
     * für eine Bridge ohne [FEATURE] („… nicht (block.v1)“). null = der allgemeine Text (Networks.errorText).
     */
    data class ErrorText(@StringRes val res: Int, val bridgeMessage: String? = null)

    fun errorText(code: String?, message: String?): ErrorText? {
        val said = message?.trim()?.takeIf { it.isNotEmpty() && !it.contains("($FEATURE)") }
        return when (code) {
            "unsupported" -> ErrorText(R.string.net_block_error_unsupported, said)
            "not_allowed" -> ErrorText(R.string.net_block_error_not_allowed, said)
            "not_found", "no_such_chat" -> ErrorText(R.string.net_block_error_not_found, said)
            else -> null
        }
    }
}
