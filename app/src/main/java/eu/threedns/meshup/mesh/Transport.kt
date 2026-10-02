package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.link.DuplexStream
import kotlinx.coroutines.flow.StateFlow

/**
 * [medium] fasst Transporte mit gleicher Technik zusammen: LAN und Direkt laufen
 * beide über TCP. Beide Seiten einer Verbindung müssen ihr dieselbe Priorität
 * geben, sonst schließt bei Doppelverbindungen jede Seite eine andere.
 */
enum class TransportKind(val label: String, val medium: Int) {
    LAN("WLAN", 2),
    DIRECT("Direkt", 2),
    BLUETOOTH("Bluetooth", 1),
}

enum class TransportFix { GRANT_PERMISSION, ENABLE_BLUETOOTH }

sealed interface TransportState {
    data object Off : TransportState
    data object Starting : TransportState
    data class Active(val detail: String) : TransportState
    data class Unavailable(val reason: String, val fix: TransportFix? = null) : TransportState
}

interface Transport {
    val kind: TransportKind
    val state: StateFlow<TransportState>
    fun start()
    fun stop()
}

/** Was ein Transport von der Engine braucht. */
interface LinkHost {
    val myShortId: String

    /** Gibt es schon eine Verbindung zu diesem Gerät, die mindestens so gut ist wie [kind]? */
    fun hasLink(shortId: String, kind: TransportKind): Boolean

    fun hasLinkToKey(key: String): Boolean

    /**
     * Wer bei gleichzeitiger Entdeckung zuerst wählt: das Gerät mit der kleineren
     * Kurz-ID. Die andere Seite wartet etwas und verbindet erst, wenn nichts kommt.
     */
    fun shouldInitiateFirst(shortId: String): Boolean = myShortId < shortId

    /** Übergibt einen frisch geöffneten Strom; Handshake und Sitzung laufen in der Engine. */
    fun onStream(stream: DuplexStream, kind: TransportKind, initiator: Boolean)

    /** Wie [onStream], wartet aber den Handshake ab und liefert den Schlüssel der Gegenseite. */
    suspend fun connectStream(stream: DuplexStream, kind: TransportKind): String?
}
