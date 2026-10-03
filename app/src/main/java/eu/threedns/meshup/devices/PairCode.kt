package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.DeviceKind
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * Inhalt des QR-Codes, den ein neues Gerät beim Verknüpfen mit einem bestehenden Konto zeigt (Mehrgeräte Phase 2):
 *
 *     meshup://pair?v=1&d=<Geräteschlüssel>&s=<Geheimnis>&a=<Adressen>&n=<Name>&k=<Art>
 *
 * - d: öffentlicher X25519-Schlüssel des neuen Geräts (32 Byte) – das Hauptgerät prüft ihn im Noise-Handshake.
 * - s: Geheimnis (16 Byte), nur in diesem Code. Das Hauptgerät beweist damit, den Code gescannt zu haben
 *   (PairProtocol.mac, gebunden an Konto und beide Geräteschlüssel).
 * - a: Adressen „host:port“ im lokalen Netz, durch Komma getrennt; dürfen fehlen – dann über Bluetooth oder den
 *   Mesh-Node, beide finden das Gerät über seinen Schlüssel.
 * - n: Gerätename (höchstens 64 Zeichen), k: Art (mesh.protocol.DeviceKind).
 *
 * d und s sind Base64url ohne Auffüllen. Bewusst ohne android.net.Uri: so läuft das Format auch in Unit-Tests.
 */
@Suppress("ArrayInDataClass")
data class PairCode(
    val device: ByteArray,
    val secret: ByteArray,
    val addresses: List<String>,
    val name: String,
    val kind: Int = DeviceKind.PHONE,
) {
    init {
        require(device.size == KEY_SIZE) { "Geräteschlüssel muss $KEY_SIZE Byte lang sein" }
        require(secret.size == SECRET_SIZE) { "Geheimnis muss $SECRET_SIZE Byte lang sein" }
    }

    /** Geräteschlüssel als Hex, wie überall in der App. */
    val deviceKey: String get() = device.toHex()

    fun toUri(): String = buildString {
        append(PREFIX).append("?v=").append(VERSION)
        append("&d=").append(encode(device))
        append("&s=").append(encode(secret))
        if (addresses.isNotEmpty()) append("&a=").append(URLEncoder.encode(addresses.joinToString(","), "UTF-8"))
        append("&n=").append(URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
        append("&k=").append(kind)
    }

    companion object {
        const val VERSION = 1
        const val KEY_SIZE = 32
        const val SECRET_SIZE = 16
        const val MAX_NAME = 64
        const val MAX_ADDRESSES = 8
        private const val PREFIX = "meshup://pair"

        /** Sieht nach einem Kopplungscode aus (für Scanner und Deep-Link, bevor geprüft wird)? */
        fun looksLike(text: String): Boolean = text.trim().startsWith("$PREFIX?")

        /** null für alles, was kein gültiger Kopplungscode (Version 1) ist. */
        fun parse(text: String): PairCode? = runCatching {
            val trimmed = text.trim()
            if (!trimmed.startsWith("$PREFIX?")) return null
            val params = trimmed.substring(PREFIX.length + 1).split('&').mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else part.substring(0, i) to URLDecoder.decode(part.substring(i + 1), "UTF-8")
            }.toMap()
            val version = params["v"]?.toIntOrNull() ?: return null
            if (version != VERSION) return null
            val device = decode(params["d"] ?: return null)
            val secret = decode(params["s"] ?: return null)
            if (device.size != KEY_SIZE || secret.size != SECRET_SIZE) return null
            val addresses = params["a"].orEmpty().split(',').map { it.trim() }
                .filter { validAddress(it) }.distinct().take(MAX_ADDRESSES)
            val name = clean(params["n"].orEmpty()).ifBlank { null } ?: return null
            val kind = params["k"]?.toIntOrNull()?.takeIf { it in DeviceKind.PHONE..DeviceKind.DESKTOP } ?: DeviceKind.PHONE
            PairCode(device, secret, addresses, name, kind)
        }.getOrNull()

        /** Gerätenamen ohne Steuerzeichen und Zeilenumbrüche, höchstens [MAX_NAME] Zeichen. */
        fun clean(name: String): String = name.filter { !it.isISOControl() }.trim().take(MAX_NAME)

        /** „host:port“ bzw. „[IPv6]:port“ mit gültigem Port. */
        fun validAddress(text: String): Boolean {
            val i = text.lastIndexOf(':')
            if (i <= 0 || i == text.lastIndex) return false
            val port = text.substring(i + 1).toIntOrNull() ?: return false
            val host = text.substring(0, i)
            return port in 1..65535 && host.isNotBlank() && host.none { it.isWhitespace() || it == ',' || it == '/' }
        }

        private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun decode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
    }
}
