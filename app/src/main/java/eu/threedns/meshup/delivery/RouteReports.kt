package eu.threedns.meshup.delivery

import android.util.Log
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.mesh.EnvelopeArrival
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.RouteInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Zustellweg-Meldungen an Absender ([Payload.Route]), gesammelt je Absender: Bringt ein Gerät mehrere Umschläge auf
 * einmal mit, geht nur eine Meldung zurück. Nur für Umschläge, die nicht direkt vom Gerät des Absenders kamen – sonst
 * weiß er den Weg selbst. Bricht der Prozess vorher ab, fehlt die Meldung eben (sie ist nur zur Anzeige).
 * Aus dem Postfach eines Mesh-Nodes Abgeholtes meldet sie als [DeliveryPath.MAILBOX] samt Quittungsgeheimnis ([RouteInfo.ack]):
 * Der Absender war ja nicht verbunden und erfährt so, dass er den Umschlag verwerfen kann (✓✓).
 * [send] versiegelt und verschickt eine Meldung an ein Konto.
 */
class RouteReports(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val batchMs: Long = BATCH_MS,
    private val send: suspend (sender: String, report: Payload.Route) -> Unit,
) {
    private val pending = HashMap<String, MutableList<RouteInfo>>()

    /** [arrival] eines Umschlags von [sender] (Konto) zurückmelden. */
    fun report(sender: String, arrival: EnvelopeArrival) {
        if (arrival.fromSender) return
        val info = if (arrival.mailbox) {
            RouteInfo(arrival.envelopeId.hexToBytes(), DeliveryPath.MAILBOX, arrival.hops, arrival.ack?.takeIf { it.size == 32 })
        } else {
            RouteInfo(arrival.envelopeId.hexToBytes(), DeliveryPath.of(arrival.via), arrival.hops)
        }
        val first = synchronized(pending) {
            val list = pending.getOrPut(sender) { mutableListOf() }
            list += info
            list.size == 1
        }
        if (!first) return
        scope.launch {
            delay(batchMs)
            val entries = synchronized(pending) { pending.remove(sender) } ?: return@launch
            runCatching { entries.chunked(MAX_ENTRIES).forEach { send(sender, Payload.Route(it)) } }
                .onFailure { Log.w("RouteReports", "Zustellweg an ${sender.take(8)} nicht gemeldet", it) }
        }
    }

    companion object {
        private const val BATCH_MS = 3_000L
        const val MAX_ENTRIES = 200

        /** Nur zur Anzeige – nach drei Tagen interessiert es niemanden mehr. */
        private const val TTL_MS = 3 * 24 * 3600_000L

        /**
         * Meldungen über [outbox] (eigener Schlüssel, an alle Geräte des Absender-Kontos) – als Bestätigung: Dafür weckt
         * niemand den Absender, die Meldung geht beim nächsten Kontakt mit ([Outbox.RECEIPT_TAG]).
         */
        fun via(outbox: Outbox) = RouteReports { sender, report ->
            outbox.announce(outbox.seal(sender, report, messageId = Outbox.RECEIPT_TAG, ttlMillis = TTL_MS))
        }
    }
}
