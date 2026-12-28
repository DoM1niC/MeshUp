package eu.threedns.meshup.sos

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.SosBeacon

/**
 * Weitergabe von Notrufen im Mesh (Flutung): Jedes Gerät nimmt einen Stand (id, seq) höchstens einmal
 * an und reicht ihn einmal weiter, bis [SosBeacon.maxHops] erreicht ist. Kaputtes, Veraltetes,
 * Gefälschtes und zu viel davon fällt weg – in dieser Reihenfolge:
 *
 *  1. je Verbindung ein Token-Eimer ([LINK_BURST], ein Token je [LINK_REFILL_MS]) – noch vor dem
 *     Dekodieren, schützt Rechenzeit und Akku vor Datenmüll;
 *  2. Aufbau und Zeitfenster (Beginn höchstens [MAX_AGE_MS] her, Stand nicht älter als [MAX_STALE_MS],
 *     Uhren höchstens [MAX_SKEW_MS] voraus);
 *  3. Duplikate und ältere Stände ([SosBeacon.seq]); eine ID gehört dem ersten Schlüssel, der sie nutzt;
 *  4. die Signatur des Absenders (XEdDSA mit dem Schlüssel im Notruf);
 *  5. je Absender höchstens [MAX_IDS_PER_KEY] laufende Notrufe und [MAX_PER_KEY_PER_MINUTE] Stände pro
 *     Minute – erst nach der Signatur, damit Fälschungen nicht das Budget eines anderen verbrauchen.
 *
 * Updates desselben Notrufs reicht das Gerät höchstens alle [FORWARD_INTERVAL_MS] weiter, das Ende
 * immer. Neue Verbindungen bekommen die laufenden Notrufe nachgereicht ([replay]).
 *
 * Reine Logik ohne Android; Zeiten nach [clock] (Wanduhr – die Zeitstempel im Notruf sind es auch).
 */
class SosFlood(
    private val myKey: String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val verify: (SosBeacon) -> Boolean = SosBeacon::verify,
) {
    sealed interface Result {
        /**
         * Angenommen: anzeigen. [forward] = so weiterreichen (Hops +1), null = nicht (Hop-Grenze oder
         * gerade erst weitergereicht). [first] = dieser Notruf ist hier neu.
         */
        class Accepted(val beacon: SosBeacon, val forward: ByteArray?, val first: Boolean) : Result

        data class Dropped(val reason: Reason) : Result
    }

    enum class Reason { RATE_LINK, MALFORMED, EXPIRED, OWN, DUPLICATE, OUTDATED, CONFLICT, BAD_SIGNATURE, RATE_SENDER }

    private class Entry(
        val key: String,
        var seq: Int,
        var ended: Boolean,
        var sentAt: Long,
        var lastSeen: Long,
        var lastForward: Long,
        /** Für neue Verbindungen: der letzte Stand mit erhöhten Hops; null = darf nicht weiter. */
        var replay: ByteArray?,
    )

    private class Bucket(var tokens: Double, var at: Long)

    private val entries = LinkedHashMap<String, Entry>()
    private val buckets = HashMap<String, Bucket>()
    private val senderLog = HashMap<String, ArrayDeque<Long>>()

    /** Ein Notruf-Frame von [peer] (Netzwerk-Thread). */
    @Synchronized
    fun receive(peer: String, bytes: ByteArray): Result {
        val now = clock()
        if (!takeToken(peer, now)) return Result.Dropped(Reason.RATE_LINK)
        val beacon = SosBeacon.decode(bytes) ?: return Result.Dropped(Reason.MALFORMED)
        if (!beacon.isWellFormed()) return Result.Dropped(Reason.MALFORMED)
        if (beacon.startedAt < now - MAX_AGE_MS || beacon.startedAt > now + MAX_SKEW_MS ||
            beacon.sentAt > now + MAX_SKEW_MS || beacon.sentAt < now - MAX_STALE_MS || beacon.sentAt < beacon.startedAt
        ) {
            return Result.Dropped(Reason.EXPIRED)
        }
        val key = beacon.key.toHex()
        // Mit dem eigenen Schlüssel kann nur das eigene Echo kommen – oder eine Fälschung.
        if (key == myKey) return Result.Dropped(Reason.OWN)
        val id = beacon.idHex
        val existing = entries[id]
        if (existing != null) {
            if (existing.key != key) return Result.Dropped(Reason.CONFLICT)
            if (beacon.seq == existing.seq) return Result.Dropped(Reason.DUPLICATE)
            if (beacon.seq < existing.seq || existing.ended) return Result.Dropped(Reason.OUTDATED)
        }
        if (!verify(beacon)) return Result.Dropped(Reason.BAD_SIGNATURE)
        if (existing == null && entries.values.count { it.key == key && !it.ended } >= MAX_IDS_PER_KEY) {
            return Result.Dropped(Reason.RATE_SENDER)
        }
        val log = senderLog.getOrPut(key) { ArrayDeque() }
        while (log.isNotEmpty() && now - log.first() >= MINUTE_MS) log.removeFirst()
        if (log.size >= MAX_PER_KEY_PER_MINUTE && !beacon.ended) return Result.Dropped(Reason.RATE_SENDER)
        log.addLast(now)

        val hopsLeft = beacon.hops < minOf(beacon.maxHops, SosBeacon.MAX_HOPS)
        val next = if (hopsLeft) beacon.copy(hops = beacon.hops + 1).encode() else null
        val entry = existing ?: Entry(key, beacon.seq, beacon.ended, beacon.sentAt, now, 0L, null).also {
            entries[id] = it
            evict()
        }
        val due = existing == null || beacon.ended || now - entry.lastForward >= FORWARD_INTERVAL_MS
        entry.seq = beacon.seq
        entry.ended = beacon.ended
        entry.sentAt = beacon.sentAt
        entry.lastSeen = now
        entry.replay = next
        val forward = next?.takeIf { due }
        if (forward != null) entry.lastForward = now
        return Result.Accepted(beacon, forward, existing == null)
    }

    /** Eigener Notruf (signiert): merken, damit das Echo wegfällt und neue Verbindungen ihn bekommen. */
    @Synchronized
    fun originate(beacon: SosBeacon): ByteArray {
        val bytes = beacon.encode()
        val now = clock()
        entries[beacon.idHex] = Entry(beacon.key.toHex(), beacon.seq, beacon.ended, beacon.sentAt, now, now, bytes)
        evict()
        return bytes
    }

    /**
     * Für eine neue Verbindung: der letzte Stand laufender Notrufe (und kürzlich beendeter, damit
     * auch das Ende ankommt), höchstens [MAX_REPLAY].
     */
    @Synchronized
    fun replay(): List<ByteArray> {
        val now = clock()
        return entries.values
            .filter { e ->
                e.replay != null && if (e.ended) now - e.lastSeen < REPLAY_ENDED_MS else now - e.sentAt < REPLAY_ACTIVE_MS
            }
            .sortedByDescending { it.lastSeen }
            .take(MAX_REPLAY)
            .mapNotNull { it.replay }
    }

    /** Verbindung zu [peer] weg: ihren Eimer vergessen. */
    @Synchronized
    fun forget(peer: String) {
        buckets.remove(peer)
    }

    /** Geräte, für die gerade ein Eimer gemerkt ist. */
    internal val linkCount: Int
        @Synchronized get() = buckets.size

    private fun takeToken(peer: String, now: Long): Boolean {
        // Ein wieder voller Eimer ist so gut wie keiner – sonst bliebe je Gerät, das je in der Nähe war, einer liegen.
        if (buckets.size > MAX_ENTRIES) buckets.values.removeIf { now - it.at !in 0 until LINK_BURST * LINK_REFILL_MS }
        val b = buckets.getOrPut(peer) { Bucket(LINK_BURST.toDouble(), now) }
        b.tokens = minOf(LINK_BURST.toDouble(), b.tokens + (now - b.at).coerceAtLeast(0) / LINK_REFILL_MS.toDouble())
        b.at = now
        if (b.tokens < 1.0) return false
        b.tokens -= 1.0
        return true
    }

    private fun evict() {
        while (entries.size > MAX_ENTRIES) {
            val oldest = entries.entries.minByOrNull { it.value.lastSeen } ?: return
            entries.remove(oldest.key)
        }
        if (senderLog.size > MAX_ENTRIES) senderLog.keys.retainAll(entries.values.mapTo(HashSet()) { it.key })
    }

    companion object {
        private const val MINUTE_MS = 60_000L

        /** Je Verbindung: so viele Notruf-Frames auf einmal, dann einer je [LINK_REFILL_MS]. */
        const val LINK_BURST = 20
        const val LINK_REFILL_MS = 1_500L

        /** Ein Notruf gilt höchstens zwei Tage. */
        const val MAX_AGE_MS = 48 * 3600_000L

        /** Ein Stand, der älter ist, hilft niemandem mehr (der Absender schickt laufend neue). */
        const val MAX_STALE_MS = 6 * 3600_000L

        /** So weit darf die Uhr des Absenders vorgehen. */
        const val MAX_SKEW_MS = 3600_000L

        const val MAX_IDS_PER_KEY = 3
        const val MAX_PER_KEY_PER_MINUTE = 6
        const val FORWARD_INTERVAL_MS = 20_000L
        const val MAX_ENTRIES = 256
        const val MAX_REPLAY = 8
        const val REPLAY_ACTIVE_MS = 30 * 60_000L
        const val REPLAY_ENDED_MS = 10 * 60_000L
    }
}
