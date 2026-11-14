package eu.threedns.meshup.desktop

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
    /**
     * Auch (bzw. nur) über den Mesh-Node erreichbar (QR-Code mit r=1, ab Stufe [DesktopProtocol.RELAY_API]) – etwa
     * MeshUp im Browser: Das Handy beobachtet den Schlüssel am Node und verbindet sich durch einen Tunnel
     * (RelayTransport.openLink), sobald er dort ist.
     */
    val relay: Boolean = false,
    /** Art laut Handshake („browser“ für MeshUp im Browser), sonst null (Computer). */
    val kind: String? = null,
) {
    /** Kennung im mDNS-Eintrag des Desktops: SHA-256 des Schlüssels, erste 16 Hex-Zeichen. */
    val discoveryId: String get() = shortDiscoveryId(key)

    val displayName: String get() = customName?.takeIf { it.isNotBlank() } ?: name

    /** MeshUp im Browser (eigenes Symbol unter „Verknüpfte Geräte“). */
    val isBrowser: Boolean get() = kind == DesktopProtocol.KIND_BROWSER

    /**
     * Erfolgreich verbunden über [address]: nach vorn in die Liste – außer bei einem Tunnel über den Mesh-Node
     * ([LinkAddress.isNode]), der ist keine Adresse, die man im lokalen Netz anwählen könnte.
     */
    fun reachedAt(address: String): List<String> =
        if (LinkAddress.isNode(address)) addresses else (listOf(address) + addresses).distinct().take(8)
}

/** Woher eine Verbindung kam: „host:port“ im lokalen Netz oder „node:<Mesh-Node>“ für einen Tunnel. */
object LinkAddress {
    const val NODE_PREFIX = "node:"

    fun node(node: String): String = "$NODE_PREFIX$node"

    fun isNode(address: String): Boolean = address.startsWith(NODE_PREFIX)

    /**
     * Darf [host] (Name oder IP-Adresse, IPv6 ohne Klammern) direkt angewählt werden? Ohne Proxy ([proxied] false) immer.
     * Mit Proxy nur lokale IP-Adressen (NetProxy.isLocalLiteral) – nie eine öffentliche Adresse am Proxy vorbei und nie ein
     * Name, den erst das DNS des Geräts auflösen müsste; dann bleibt der Weg über den Mesh-Node.
     */
    fun direct(host: String, proxied: Boolean): Boolean =
        !proxied || eu.threedns.meshup.net.NetProxy.isLocalLiteral(host.removeSurrounding("[", "]").substringBefore('%'))
}

fun shortDiscoveryId(keyHex: String): String = Crypto.sha256(keyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()).toHex().take(16)

/**
 * Inhalt des QR-Codes der Desktop-App: `meshup://link?k=…&s=…&a=…&n=…&v=1`, dazu `r=1`, wenn der Computer auch über den
 * Mesh-Node erreichbar ist (MeshUp im Browser: nur `r=1`, ohne Adressen). Ohne Android-Klassen, damit es sich testen lässt.
 */
class DesktopPairing(val key: ByteArray, val secret: ByteArray, val addresses: List<String>, val name: String, val relay: Boolean = false) {
    companion object {
        fun parse(text: String, defaultName: () -> String = { Strings.get(R.string.desktop_default_name) }): DesktopPairing? = runCatching {
            val uri = java.net.URI(text.trim())
            if (uri.scheme != "meshup" || uri.host != "link") return null
            val query = queryOf(uri.rawQuery.orEmpty())
            val key = decode(query["k"] ?: return null)
            val secret = decode(query["s"] ?: return null)
            if (key.size != 32 || secret.size != 16) return null
            val addresses = query["a"].orEmpty().split(',').map { it.trim() }.filter { it.contains(':') }.take(8)
            val relay = query["r"] == "1"
            // Ohne Adresse und ohne Mesh-Node käme das Handy nie hin.
            if (addresses.isEmpty() && !relay) return null
            DesktopPairing(key, secret, addresses, query["n"]?.take(64)?.ifBlank { null } ?: defaultName(), relay)
        }.getOrNull()

        /** Parameter der Abfrage, dekodiert (der Computer kodiert mit encodeURIComponent: kein „+“ für Leerzeichen). */
        private fun queryOf(raw: String): Map<String, String> = raw.split('&').filter { it.isNotEmpty() }.associate { part ->
            val i = part.indexOf('=')
            val name = if (i < 0) part else part.substring(0, i)
            val value = if (i < 0) "" else part.substring(i + 1)
            decodeComponent(name) to decodeComponent(value)
        }

        private fun decodeComponent(s: String): String = java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

        private fun decode(s: String): ByteArray = java.util.Base64.getUrlDecoder().decode(s.trimEnd('='))

        fun encode(bytes: ByteArray): String = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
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
                    addresses = d.reachedAt(address),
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
