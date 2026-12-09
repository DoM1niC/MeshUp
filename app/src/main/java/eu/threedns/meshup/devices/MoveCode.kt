package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.DeviceKind
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * Inhalt des QR-Codes, den ein neues Handy beim Konto-Umzug zeigt ([MoveProtocol]):
 *
 *     meshup://move?v=1&d=<Geräteschlüssel>&s=<Geheimnis>&a=<Adressen>&n=<Name>&k=<Art>[&w=<SSID>&p=<Passwort>&t=<Sicherheit>]
 *
 * d, s, a, n, k wie beim Kopplungscode ([PairCode]); w, p, t = Hotspot, den das neue Handy für den Umzug geöffnet hat
 * ([hotspot]) – das alte verbindet sich damit, wenn es das neue sonst nicht erreicht. Eigenes Präfix: Ein Kopplungscode
 * startet nie einen Umzug und umgekehrt.
 */
@Suppress("ArrayInDataClass")
data class MoveCode(
    val device: ByteArray,
    val secret: ByteArray,
    val addresses: List<String>,
    val name: String,
    val kind: Int = DeviceKind.PHONE,
    val hotspot: Hotspot? = null,
) {
    /** Hotspot des neuen Handys; [wpa3] = nur WPA3 (sonst geht WPA2, auch im Übergangsmodus). */
    data class Hotspot(val ssid: String, val passphrase: String, val wpa3: Boolean = false)

    init {
        require(device.size == PairCode.KEY_SIZE) { "Geräteschlüssel muss ${PairCode.KEY_SIZE} Byte lang sein" }
        require(secret.size == PairCode.SECRET_SIZE) { "Geheimnis muss ${PairCode.SECRET_SIZE} Byte lang sein" }
    }

    val deviceKey: String get() = device.toHex()

    fun toUri(): String = buildString {
        append(PREFIX).append("?v=").append(VERSION)
        append("&d=").append(encode(device))
        append("&s=").append(encode(secret))
        if (addresses.isNotEmpty()) append("&a=").append(escape(addresses.joinToString(",")))
        append("&n=").append(escape(name))
        append("&k=").append(kind)
        hotspot?.let {
            append("&w=").append(escape(it.ssid))
            append("&p=").append(escape(it.passphrase))
            append("&t=").append(if (it.wpa3) SECURITY_WPA3 else SECURITY_WPA2)
        }
    }

    companion object {
        const val VERSION = 1
        private const val PREFIX = "meshup://move"
        private const val SECURITY_WPA2 = 2
        private const val SECURITY_WPA3 = 3
        private const val MAX_SSID = 32
        private const val MAX_PASSPHRASE = 63

        fun looksLike(text: String): Boolean = text.trim().startsWith("$PREFIX?")

        /** null für alles, was kein gültiger Umzugscode (Version 1) ist. */
        fun parse(text: String): MoveCode? = runCatching {
            val trimmed = text.trim()
            if (!trimmed.startsWith("$PREFIX?")) return null
            val params = trimmed.substring(PREFIX.length + 1).split('&').mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else part.substring(0, i) to URLDecoder.decode(part.substring(i + 1), "UTF-8")
            }.toMap()
            if (params["v"]?.toIntOrNull() != VERSION) return null
            val device = decode(params["d"] ?: return null)
            val secret = decode(params["s"] ?: return null)
            if (device.size != PairCode.KEY_SIZE || secret.size != PairCode.SECRET_SIZE) return null
            val addresses = params["a"].orEmpty().split(',').map { it.trim() }
                .filter { PairCode.validAddress(it) }.distinct().take(PairCode.MAX_ADDRESSES)
            val name = PairCode.clean(params["n"].orEmpty()).ifBlank { null } ?: return null
            val kind = params["k"]?.toIntOrNull()?.takeIf { it in DeviceKind.PHONE..DeviceKind.DESKTOP } ?: DeviceKind.PHONE
            val ssid = params["w"]?.takeIf { it.isNotEmpty() && it.length <= MAX_SSID && it.none(Char::isISOControl) }
            val pass = params["p"]?.takeIf { it.length in 8..MAX_PASSPHRASE }
            val hotspot = if (ssid != null && pass != null) Hotspot(ssid, pass, params["t"]?.toIntOrNull() == SECURITY_WPA3) else null
            MoveCode(device, secret, addresses, name, kind, hotspot)
        }.getOrNull()

        private fun escape(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

        private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun decode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
    }
}
