package eu.threedns.meshup.mesh

import androidx.annotation.StringRes
import eu.threedns.meshup.R
import eu.threedns.meshup.mesh.link.DuplexStream
import eu.threedns.meshup.util.Strings
import eu.threedns.meshup.util.UiText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * [medium] fasst Transporte mit gleicher Technik zusammen: LAN und Direkt laufen
 * beide über TCP. Beide Seiten einer Verbindung müssen ihr dieselbe Priorität
 * geben, sonst schließt bei Doppelverbindungen jede Seite eine andere.
 */
enum class TransportKind(@StringRes val labelRes: Int, val medium: Int) {
    LAN(R.string.mesh_transport_lan, 2),
    DIRECT(R.string.mesh_transport_direct, 2),
    BLUETOOTH(R.string.mesh_transport_bluetooth, 1),
    /** Über einen Mesh-Node im Internet – nur, wenn nichts Direkteres geht. */
    RELAY(R.string.mesh_transport_relay, 0),
    ;

    /** Name für die Oberfläche, in der Sprache der App. */
    val label: String get() = Strings.get(labelRes)

    /** Gerät in der Nähe (WLAN, feste Adresse, Bluetooth) – nicht über einen Mesh-Node im Internet. Dorthin gehen Notrufe. */
    val nearby: Boolean get() = this != RELAY
}

enum class TransportFix { GRANT_PERMISSION, ENABLE_BLUETOOTH }

private val NO_CALL: StateFlow<Set<String>> = MutableStateFlow(emptySet())

sealed interface TransportState {
    data object Off : TransportState
    data object Starting : TransportState
    data class Active(val detail: UiText) : TransportState
    data class Unavailable(val reason: UiText, val fix: TransportFix? = null) : TransportState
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

    /** Schlüssel, zu denen gerade die letzte Verbindung abgerissen ist (oder hängt). */
    val linkLost: Flow<String> get() = emptyFlow()

    /** Geräte, mit denen gerade ein Anruf läuft (im Gruppenanruf mehrere): dorthin ohne Zögern neu verbinden. */
    val callPeers: StateFlow<Set<String>> get() = NO_CALL

    /**
     * Wer bei gleichzeitiger Entdeckung zuerst wählt: das Gerät mit der kleineren
     * Kurz-ID. Die andere Seite wartet etwas und verbindet erst, wenn nichts kommt.
     */
    fun shouldInitiateFirst(shortId: String): Boolean = myShortId < shortId

    /** Übergibt einen frisch geöffneten Strom; Handshake und Sitzung laufen in der Engine. */
    fun onStream(stream: DuplexStream, kind: TransportKind, initiator: Boolean)

    /** Wie [onStream], wartet aber den Handshake ab und liefert den Schlüssel der Gegenseite. */
    suspend fun connectStream(stream: DuplexStream, kind: TransportKind): String?

    /** Gerät eines blockierten Kontakts: keine Tunnel zu oder von ihm (es soll nicht sehen, dass wir da sind). */
    fun refuses(key: String): Boolean = false

    /** Kurz-ID eines eben abgewiesenen (blockierten) Geräts: nicht anwählen – im WLAN und per Bluetooth. */
    fun refusesShortId(shortId: String): Boolean = false

    /** WLAN-Adresse eines eben abgewiesenen Geräts, von der sonst niemand kam: neue Verbindungen gleich schließen. */
    fun refusesAddress(address: String): Boolean = false
}
