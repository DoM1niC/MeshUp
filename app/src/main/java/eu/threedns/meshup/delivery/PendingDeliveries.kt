package eu.threedns.meshup.delivery

import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.PendingEnvelopeRow
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.mesh.ConnectedPeer
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.TransportState
import eu.threedns.meshup.mesh.transport.InternetState
import eu.threedns.meshup.mesh.transport.RelayTransport
import eu.threedns.meshup.push.PushManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** Was gerade gilt: eigene Lage und die direkt verbundenen Konten mit ihrem besten Weg. [at] = Zeitpunkt. */
data class LinkState(val own: OwnLink, val connected: Map<String, TransportKind>, val at: Long)

/**
 * Warum eigene Nachrichten noch unterwegs sind: sammelt, was die App gerade weiß – verbundene Geräte (MeshEngine),
 * Push-Adressen und Weckrufe (PushManager, nur lesend), den Mesh-Node (RelayTransport) und ob das Handy Internet hat
 * (InternetState) – und leitet daraus je Empfänger den Grund ab ([PendingReasons]). Empfänger ist das Konto; Geräte
 * ordnet [DeviceLists] zu.
 */
class PendingDeliveries(
    private val internet: InternetState,
    private val db: AppDatabase,
    private val engine: MeshEngine,
    private val devices: DeviceLists,
    private val push: PushManager,
    private val relay: RelayTransport,
    private val settings: SettingsRepository,
) {
    private val envelopes = db.envelopes()

    /** Eigene Chat-Nachrichten, die noch nicht überall angekommen sind – je Nachricht und Empfänger. */
    fun pending(): Flow<List<PendingEnvelopeRow>> = envelopes.observePendingMessages()

    /** Dasselbe für eine Nachricht (bei einer Rundnachricht für ihre Kopien). */
    fun pendingFor(messageId: String): Flow<List<PendingEnvelopeRow>> = envelopes.observePendingForMessage(messageId)

    /** Weitere eigene Umschläge ohne Chat-Nachricht (Lesebestätigungen, Profil, Status …). */
    fun otherCount(): Flow<Int> = envelopes.observeOwnOtherCount()

    /** Lage jetzt. */
    fun linkState(now: Long = System.currentTimeMillis()): LinkState =
        LinkState(OwnLink(internet.online.value, nodeState(relay.state.value, settings.settings.value)), connected(engine.peers.value), now)

    /**
     * Lage bei jeder Änderung und alle paar Sekunden neu – Weckrufe melden sich nicht von selbst, und „vor 3 Min.“
     * soll mitlaufen.
     */
    fun links(): Flow<LinkState> = combine(
        engine.peers,
        relay.state,
        settings.settings.map { it.meshNodesEnabled to it.meshNodes.isNotEmpty() }.distinctUntilChanged(),
        internet.online,
        ticker(),
    ) { peers, relayState, _, internet, now ->
        LinkState(OwnLink(internet, nodeState(relayState, settings.settings.value)), connected(peers), now)
    }

    /** Grund für [recipient] (Konto) in [state]. */
    fun reason(recipient: String, state: LinkState): PendingReason = PendingReasons.of(
        state.own,
        RecipientLink(
            connectedVia = state.connected[recipient],
            wakeable = push.canWake(recipient),
            lastWakeAt = push.lastWakeAt(recipient) ?: 0,
        ),
    )

    /**
     * Stand einer ausstehenden Nachricht für ihren Empfänger; abgelaufen, sobald der Umschlag verfällt. Liegt sie im Postfach
     * seines Mesh-Nodes (mesh.Mailbox) und ist er nicht verbunden, sagt das der Grund.
     */
    fun info(row: PendingEnvelopeRow, state: LinkState): PendingInfo = PendingInfo(
        reason = when {
            row.expiresAt <= state.at -> PendingReason.Expired
            row.deposited && state.connected[row.recipientKey] == null -> PendingReason.InMailbox
            else -> reason(row.recipientKey, state)
        },
        since = row.createdAt,
        expiresAt = row.expiresAt,
        // Übergeben, aber nicht an ihn selbst (der ist ja nicht verbunden): andere Geräte reichen sie weiter.
        handedOn = row.transmitted && state.connected[row.recipientKey] == null,
    )

    /** Konto → bester direkter Weg zu einem seiner Geräte (WLAN vor Bluetooth vor Mesh-Node). */
    private fun connected(peers: List<ConnectedPeer>): Map<String, TransportKind> {
        val out = HashMap<String, TransportKind>()
        for (p in peers) {
            val account = devices.accountOf(p.key)
            val best = out[account]
            if (best == null || p.transport.medium > best.medium) out[account] = p.transport
        }
        return out
    }

    private fun nodeState(state: TransportState, s: AppSettings): NodeState = when {
        !s.meshNodesEnabled || s.meshNodes.isEmpty() -> NodeState.OFF
        state is TransportState.Active -> NodeState.CONNECTED
        state is TransportState.Unavailable -> NodeState.UNREACHABLE
        // Starting – oder Off, solange die Engine (gleich wieder) startet.
        else -> NodeState.CONNECTING
    }

    private fun ticker(): Flow<Long> = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(TICK_MS)
        }
    }

    private companion object {
        const val TICK_MS = 5_000L
    }
}
