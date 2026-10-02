package eu.threedns.meshup.contact

import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * Einladung in eine Gruppe — als Link, QR-Code oder über die Zwischenablage:
 *
 *   meshup://join?g=<Gruppen-ID>&s=<Geheimnis>&a=<Admin-Schlüssel>&n=<Gruppenname>
 *
 * Wer den Link hat, schickt dem Admin eine Beitrittsanfrage mit dem Geheimnis;
 * dessen Gerät nimmt sie automatisch an, solange der Link gilt und der
 * Anfragende nicht gesperrt ist.
 */
data class GroupInvite(val groupId: String, val secret: String, val adminKey: String, val name: String) {

    fun toUri(): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val n = URLEncoder.encode(name.take(64), "UTF-8").replace("+", "%20")
        return "$SCHEME://$HOST?g=${URLEncoder.encode(groupId, "UTF-8")}&s=${enc.encodeToString(secret.hexToBytes())}" +
            "&a=${enc.encodeToString(adminKey.hexToBytes())}&n=$n"
    }

    /** Text für die Zwischenablage oder zum Teilen, mit dem Link am Ende. */
    fun toInvitation(texts: TextSource = AppTexts): String = texts.get(R.string.contact_group_invitation, name, toUri())

    companion object {
        const val SCHEME = "meshup"
        const val HOST = "join"
        private val LINK = Regex("""meshup://join\?[A-Za-z0-9_\-%.~=&+]+""")

        private val UUID_PATTERN = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        /** Gruppen-IDs sind UUIDs — so können sie nie mit einem Schlüssel (= Direktchat-ID) kollidieren. */
        fun isValidGroupId(id: String) = UUID_PATTERN.matches(id)

        fun find(text: String): GroupInvite? = LINK.findAll(text).firstNotNullOfOrNull { parse(it.value) }

        fun parse(uri: String): GroupInvite? {
            val trimmed = uri.trim()
            if (!trimmed.startsWith("$SCHEME://$HOST?", ignoreCase = true)) return null
            val params = trimmed.substringAfter('?').split('&').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
            }.toMap()
            val dec = Base64.getUrlDecoder()
            val groupId = runCatching { URLDecoder.decode(params["g"] ?: return null, "UTF-8") }.getOrNull() ?: return null
            val secret = runCatching { dec.decode(params["s"] ?: return null) }.getOrNull() ?: return null
            val admin = runCatching { dec.decode(params["a"] ?: return null) }.getOrNull() ?: return null
            if (!isValidGroupId(groupId) || secret.size != 16 || admin.size != 32) return null
            val name = runCatching { URLDecoder.decode(params["n"] ?: "", "UTF-8") }.getOrDefault("")
            return GroupInvite(groupId, secret.toHex(), admin.toHex(), name.take(64).trim())
        }
    }
}
