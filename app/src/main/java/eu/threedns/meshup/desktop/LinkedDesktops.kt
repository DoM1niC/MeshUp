package eu.threedns.meshup.desktop

import android.net.Uri
import android.util.Base64
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Ein mit diesem Handy verknüpfter Computer (MeshUp Desktop). */
@Serializable
data class LinkedDesktop(
    /** Statischer X25519-Schlüssel des Desktops (Hex). */
    val key: String,
    val name: String,
    /** Zuletzt bekannte Adressen „host:port“, die erfolgreichste zuerst. */
    val addresses: List<String>,
    val pairedAt: Long,
    /** Zuletzt etwas vom Computer gehört (ms seit 1970): beim Verbinden, alle paar Minuten und beim Trennen. */
    val lastSeen: Long = 0,
    /** Selbst vergebener Name; hat Vorrang vor dem, den der Computer meldet. */
    val customName: String? = null,
    /**
     * Der Computer weist dieses Handy ab (DesktopProtocol: "unknown-phone", "not-paired" oder
     * "refused"); dann wird es nur noch selten versucht. Weg nach erfolgreicher Verbindung oder Kopplung.
     */
    val rejection: String? = null,
    /** Wann zuletzt abgewiesen (ms seit 1970). */
    val rejectedAt: Long = 0,
    /**
     * Push-Adresse, die der Computer beim letzten Verbinden im Hello bekam bzw. – ab Stufe
     * [DesktopProtocol.PUSH_UPDATE_API] – während der Verbindung bestätigt hat; damit weckt er das Handy
     * (ab Stufe [DesktopProtocol.WAKE_API]). null: ohne Push verbunden bzw. ein älterer Computer.
     */
    val wake: String? = null,
) {
    /** Kennung im mDNS-Eintrag des Desktops: SHA-256 des Schlüssels, erste 16 Hex-Zeichen. */
    val discoveryId: String get() = shortDiscoveryId(key)

    val displayName: String get() = customName?.takeIf { it.isNotBlank() } ?: name
}

fun shortDiscoveryId(keyHex: String): String = Crypto.sha256(keyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()).toHex().take(16)

/** Inhalt des QR-Codes der Desktop-App: `meshup://link?k=…&s=…&a=…&n=…&v=1`. */
class DesktopPairing(val key: ByteArray, val secret: ByteArray, val addresses: List<String>, val name: String) {
    companion object {
        fun parse(text: String): DesktopPairing? = runCatching {
            val uri = Uri.parse(text.trim())
            if (uri.scheme != "meshup" || uri.host != "link") return null
            val key = decode(uri.getQueryParameter("k") ?: return null)
            val secret = decode(uri.getQueryParameter("s") ?: return null)
            if (key.size != 32 || secret.size != 16) return null
            val addresses = uri.getQueryParameter("a").orEmpty().split(',').map { it.trim() }.filter { it.contains(':') }.take(8)
            if (addresses.isEmpty()) return null
            DesktopPairing(key, secret, addresses, uri.getQueryParameter("n")?.take(64)?.ifBlank { null } ?: Strings.get(R.string.desktop_default_name))
        }.getOrNull()

        private fun decode(s: String): ByteArray = Base64.decode(s, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

        fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }
}

/** Liste der verknüpften Desktops, als JSON in den Einstellungen abgelegt. */
class LinkedDesktopStore(private val settings: SettingsRepository) {
    private val serializer = ListSerializer(LinkedDesktop.serializer())
    private val json = Json { ignoreUnknownKeys = true }

    val devices: Flow<List<LinkedDesktop>> = settings.linkedDesktopsJson.map { decode(it) }

    suspend fun all(): List<LinkedDesktop> = devices.first()

    /** Stand jetzt, ohne zu warten (für Entscheidungen im Hauptthread, etwa ob der Dienst laufen soll). */
    fun current(): List<LinkedDesktop> = decode(settings.linkedDesktopsJson.value)

    suspend fun get(key: String): LinkedDesktop? = all().firstOrNull { it.key == key }

    suspend fun upsert(device: LinkedDesktop) = update { list -> list.filter { it.key != device.key } + device }

    suspend fun remove(key: String) = update { list -> list.filter { it.key != key } }

    /** Leerer Name = wieder den vom Computer gemeldeten verwenden. */
    suspend fun rename(key: String, name: String) = update { list ->
        list.map { if (it.key == key) it.copy(customName = name.trim().take(64).ifBlank { null }) else it }
    }

    /**
     * Erfolgreiche Verbindung: Adresse nach vorn, „zuletzt aktiv“ setzen, eine frühere Absage vergessen;
     * [wake] = womit der Computer das Handy jetzt wecken kann ([LinkedDesktop.wake]).
     */
    suspend fun touch(key: String, address: String, wake: String?) = update { list ->
        list.map { d ->
            if (d.key != key) {
                d
            } else {
                d.copy(
                    addresses = (listOf(address) + d.addresses).distinct().take(8),
                    lastSeen = System.currentTimeMillis(),
                    rejection = null,
                    rejectedAt = 0,
                    wake = wake,
                )
            }
        }
    }

    /** Vom Computer gehört ([at], ms seit 1970) – „zuletzt aktiv“ vorrücken, nie zurück. */
    suspend fun seen(key: String, at: Long) = update { list ->
        list.map { if (it.key == key && at > it.lastSeen) it.copy(lastSeen = at) else it }
    }

    /** Der verbundene Computer hat eine neue Push-Adresse bestätigt ([LinkedDesktop.wake]). */
    suspend fun setWake(key: String, wake: String?) = update { list ->
        list.map { if (it.key == key) it.copy(wake = wake) else it }
    }

    /** Der Computer weist dieses Handy ab ([LinkedDesktop.rejection]). */
    suspend fun setRejection(key: String, reason: String) = update { list ->
        list.map { if (it.key == key) it.copy(rejection = reason, rejectedAt = System.currentTimeMillis()) else it }
    }

    private suspend fun update(block: (List<LinkedDesktop>) -> List<LinkedDesktop>) {
        settings.updateLinkedDesktopsJson { current -> json.encodeToString(serializer, block(decode(current))) }
    }

    private fun decode(text: String?): List<LinkedDesktop> =
        text?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() } ?: emptyList()
}
