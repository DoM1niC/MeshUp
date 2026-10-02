package eu.threedns.meshup.contact

import eu.threedns.meshup.crypto.toHex
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * Eine Kontaktkarte: öffentlicher Schlüssel + Anzeigename. Dasselbe Format
 * steckt im QR-Code, im NFC-Tag (NDEF-URI) und im Einladungstext:
 *
 *   meshup://add?k=<Schlüssel, base64url ohne Padding>&n=<Name, URL-kodiert>
 *
 * Der Name ist nur ein Vorschlag; maßgeblich ist der Schlüssel.
 */
data class ContactCard(val key: String, val name: String) {

    fun toUri(): String {
        val k = Base64.getUrlEncoder().withoutPadding().encodeToString(keyBytes())
        val n = URLEncoder.encode(name.take(64), "UTF-8").replace("+", "%20")
        return "$SCHEME://$HOST?k=$k&n=$n"
    }

    /** Text für die Zwischenablage oder zum Teilen. */
    fun toInvitation(): String =
        "Hallo! Schreib mir auf MeshUp – direkt von Gerät zu Gerät, ganz ohne Server.\n" +
            "Öffne den Link oder füge ihn in MeshUp unter „Kontakt hinzufügen“ ein:\n" +
            toUri()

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
            return ContactCard(key.toHex(), name.take(64).trim())
        }
    }
}
