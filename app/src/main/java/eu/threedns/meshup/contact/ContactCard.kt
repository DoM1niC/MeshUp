package eu.threedns.meshup.contact

import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.mesh.NodeHints
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * Eine Kontaktkarte: öffentlicher Schlüssel + Anzeigename, dazu die eigenen Mesh-Nodes. Dasselbe Format
 * steckt im QR-Code, im NFC-Tag (NDEF-URI) und im Einladungstext:
 *
 *   meshup://add?k=<Schlüssel, base64url ohne Padding>&n=<Name, URL-kodiert>[&r=<Nodes host:port, kommagetrennt, URL-kodiert>]
 *
 * Der Name ist nur ein Vorschlag; maßgeblich ist der Schlüssel. Mit den Nodes ([eu.threedns.meshup.mesh.NodeHints]) erreicht
 * die Vorstellung den neuen Kontakt auch dann, wenn beide verschiedene Nodes nutzen. Ältere Versionen überlesen `r`.
 */
data class ContactCard(
    val key: String,
    val name: String,
    val nodes: List<String> = emptyList(),
    /** „Folge mir“-Link (f=1): nach dem Hinzufügen gleich dem Feed des Kontos folgen. Ältere Versionen überlesen es. */
    val follow: Boolean = false,
) {

    fun toUri(): String {
        val k = Base64.getUrlEncoder().withoutPadding().encodeToString(keyBytes())
        val n = URLEncoder.encode(name.take(64), "UTF-8").replace("+", "%20")
        val r = NodeHints.clean(nodes).takeIf { it.isNotEmpty() }?.let { "&r=" + URLEncoder.encode(it.joinToString(","), "UTF-8") }.orEmpty()
        return "$SCHEME://$HOST?k=$k&n=$n$r" + if (follow) "&f=1" else ""
    }

    /** Text für die Zwischenablage oder zum Teilen, mit dem Link am Ende. */
    fun toInvitation(texts: TextSource = AppTexts): String = texts.get(R.string.contact_invitation, toUri())

    private fun keyBytes(): ByteArray = ByteArray(32) { i -> key.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    companion object {
        const val SCHEME = "meshup"
        const val HOST = "add"
        private val LINK = Regex("""meshup://add\?[A-Za-z0-9_\-%.~=&+]+""")

        /** Findet die erste Karte in beliebigem Text (Einladung, QR-Inhalt, NFC-URI). */
        fun find(text: String): ContactCard? = LINK.findAll(text).firstNotNullOfOrNull { parse(it.value) }

        fun parse(uri: String): ContactCard? {
            val trimmed = uri.trim()
            if (!trimmed.startsWith("$SCHEME://$HOST?", ignoreCase = true)) return null
            val params = trimmed.substringAfter('?').split('&').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
            }.toMap()
            val key = runCatching { Base64.getUrlDecoder().decode(params["k"] ?: return null) }.getOrNull() ?: return null
            if (key.size != 32) return null
            val name = runCatching { URLDecoder.decode(params["n"] ?: "", "UTF-8") }.getOrDefault("")
            val nodes = params["r"]?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }?.split(',').orEmpty()
            return ContactCard(key.toHex(), name.take(64).trim(), NodeHints.clean(nodes), follow = params["f"] == "1")
        }
    }
}
