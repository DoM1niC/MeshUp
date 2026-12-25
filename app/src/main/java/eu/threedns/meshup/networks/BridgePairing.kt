package eu.threedns.meshup.networks

import eu.threedns.meshup.crypto.toHex

/**
 * Kopplungslink einer Bridge (Plan „MeshUp-Bridges“ §5.6, meshup_node/gateway/src/gateway/pairing.js):
 *
 *     meshup://bridge?k=<B>&s=<Geheimnis>&a=<host:port,…>&n=<Name>&v=1          (Base64url ohne Auffüllen)
 *
 * [key] = Schlüssel B (32 Byte), [secret] = Einmalgeheimnis (16 Byte, 10 Minuten gültig, für genau ein Konto),
 * [addresses] = wo das Gateway erreichbar ist (Mesh-Node bzw. LAN). Ohne Android-Klassen, damit es sich testen lässt.
 */
class BridgePairing(val key: ByteArray, val secret: ByteArray, val addresses: List<String>, val name: String) {
    val keyHex: String get() = key.toHex()

    companion object {
        const val PREFIX = "meshup://bridge"

        /** Liegt [text] nach einem Kopplungslink einer Bridge aus (Scanner, geteilter Text)? */
        fun looksLike(text: String): Boolean = text.trim().startsWith("$PREFIX?")

        fun parse(text: String, defaultName: String = "Bridge"): BridgePairing? = runCatching {
            val uri = java.net.URI(text.trim())
            if (uri.scheme != "meshup" || uri.host != "bridge") return null
            val query = queryOf(uri.rawQuery.orEmpty())
            // Nur Version 1; eine neuere kennt diese App nicht.
            if ((query["v"] ?: "1") != "1") return null
            val key = decode(query["k"] ?: return null)
            val secret = decode(query["s"] ?: return null)
            if (key.size != 32 || secret.size != 16) return null
            val addresses = query["a"].orEmpty().split(',').map { it.trim() }.filter { it.contains(':') && it.length <= 255 }.take(8)
            val name = query["n"]?.trim()?.take(64)?.ifBlank { null } ?: defaultName
            BridgePairing(key, secret, addresses, name)
        }.getOrNull()

        /** Parameter der Abfrage, dekodiert (das Gateway kodiert mit encodeURIComponent: kein „+“ für Leerzeichen). */
        private fun queryOf(raw: String): Map<String, String> = raw.split('&').filter { it.isNotEmpty() }.associate { part ->
            val i = part.indexOf('=')
            val name = if (i < 0) part else part.substring(0, i)
            val value = if (i < 0) "" else part.substring(i + 1)
            decodeComponent(name) to decodeComponent(value)
        }

        private fun decodeComponent(s: String): String = java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

        private fun decode(s: String): ByteArray = java.util.Base64.getUrlDecoder().decode(s.trimEnd('='))
    }
}
