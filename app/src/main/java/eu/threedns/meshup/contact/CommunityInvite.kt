package eu.threedns.meshup.contact

import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * Einladung in eine MeshUp-Community (docs/communities-meshup.md) — als Link oder QR-Code, mit eigenem Präfix:
 *
 *   meshup://community?c=<Community-ID>&g=<Ankündigungsgruppe>&s=<Geheimnis>&a=<Admin-Schlüssel>&n=<Name>
 *
 * Das Geheimnis ist das Einladungsgeheimnis der Ankündigungsgruppe: Wer den Link öffnet, schickt dem Admin eine
 * Beitrittsanfrage für sie (wie [GroupInvite]); dessen Gerät nimmt automatisch an und legt den Community-Stand bei. Ältere
 * Versionen kennen das Präfix nicht.
 */
data class CommunityInvite(val communityId: String, val groupId: String, val secret: String, val adminKey: String, val name: String) {

    /** Die Einladung in die Ankündigungsgruppe – sie läuft über den Weg der Gruppenlinks. */
    val group: GroupInvite get() = GroupInvite(groupId, secret, adminKey, name)

    fun toUri(): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val n = URLEncoder.encode(name.take(64), "UTF-8").replace("+", "%20")
        return "${GroupInvite.SCHEME}://$HOST?c=${URLEncoder.encode(communityId, "UTF-8")}&g=${URLEncoder.encode(groupId, "UTF-8")}" +
            "&s=${enc.encodeToString(secret.hexToBytes())}&a=${enc.encodeToString(adminKey.hexToBytes())}&n=$n"
    }

    /** Text für die Zwischenablage oder zum Teilen, mit dem Link am Ende. */
    fun toInvitation(texts: TextSource = AppTexts): String = texts.get(R.string.community_invitation, name, toUri())

    companion object {
        const val HOST = "community"
        private val LINK = Regex("""meshup://community\?[A-Za-z0-9_\-%.~=&+]+""")

        fun find(text: String): CommunityInvite? = LINK.findAll(text).firstNotNullOfOrNull { parse(it.value) }

        /** null = kein Community-Link bzw. kaputt (IDs, Geheimnis 16 Byte, Admin 32 Byte). */
        fun parse(uri: String): CommunityInvite? {
            val trimmed = uri.trim()
            if (!trimmed.startsWith("${GroupInvite.SCHEME}://$HOST?", ignoreCase = true)) return null
            val params = trimmed.substringAfter('?').split('&').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
            }.toMap()
            val dec = Base64.getUrlDecoder()
            val communityId = runCatching { URLDecoder.decode(params["c"] ?: return null, "UTF-8") }.getOrNull() ?: return null
            val groupId = runCatching { URLDecoder.decode(params["g"] ?: return null, "UTF-8") }.getOrNull() ?: return null
            val secret = runCatching { dec.decode(params["s"] ?: return null) }.getOrNull() ?: return null
            val admin = runCatching { dec.decode(params["a"] ?: return null) }.getOrNull() ?: return null
            if (!CommunityCodec.isValidId(communityId) || !GroupInvite.isValidGroupId(groupId) || groupId == communityId) return null
            if (secret.size != 16 || admin.size != 32) return null
            val name = runCatching { URLDecoder.decode(params["n"] ?: "", "UTF-8") }.getOrDefault("")
            return CommunityInvite(communityId, groupId, secret.toHex(), admin.toHex(), name.take(64).trim())
        }
    }
}
