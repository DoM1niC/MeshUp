package eu.threedns.meshup.mesh.transport

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Wann ein gefundenes Gerät (wieder) angewählt wird – reine Logik (Unit-Tests). Nach Fehlschlägen wächst die Wartezeit bis
 * [maxBackoffMs]; wer bei gleichzeitiger Entdeckung nicht zuerst wählt, wartet ab dem Finden [yieldMs].
 */
internal class ConnectSchedule(private val baseBackoffMs: Long, private val maxBackoffMs: Long, private val yieldMs: Long) {
    fun backoff(failures: Int): Long = minOf(maxBackoffMs, baseBackoffMs shl minOf(failures, 5))

    /** Frühester nächster Versuch (absolute Zeit); [backoff] lässt sich verkürzen (Anruf). */
    fun dueAt(lastAttempt: Long, failures: Int, firstSeen: Long, initiateFirst: Boolean, backoff: Long = backoff(failures)): Long =
        maxOf(lastAttempt + backoff, if (initiateFirst) 0L else firstSeen + yieldMs)
}

/**
 * Bluetooth-Suche im Hintergrund – reine Logik (Unit-Tests): Sind alle gefundenen Geräte verbunden, ruht die Suche und
 * sieht nur alle [intervalMs] für [lookMs] nach neuen. Mit offener App wird immer gesucht.
 */
internal class ScanPause(private val intervalMs: Long, private val lookMs: Long) {
    private var lookUntil = 0L
    private var nextLook = 0L

    /** Soll gerade gesucht werden? [now] in ms; danach sagt [nextChange], wann sich das von selbst ändert. */
    fun scan(now: Long, lowPower: Boolean, found: Int, allLinked: Boolean): Boolean {
        if (!lowPower || found == 0 || !allLinked) {
            // Suche läuft ohnehin: Das nächste Nachsehen im Ruhezustand erst nach einer vollen Pause.
            nextLook = now + intervalMs
            lookUntil = 0
            return true
        }
        if (now < lookUntil) return true
        if (now >= nextLook) {
            lookUntil = now + lookMs
            nextLook = now + intervalMs
            return true
        }
        return false
    }

    /** Nächster Wechsel zwischen Suchen und Ruhen (absolute Zeit). */
    fun nextChange(now: Long): Long = if (now < lookUntil) lookUntil else nextLook
}

/** Weckbarer Schlaf für Verbindungsschleifen: wartet bis zur nächsten Frist oder bis jemand [poke] ruft. */
internal class Wakeup {
    private val channel = Channel<Unit>(Channel.CONFLATED)

    fun poke() {
        channel.trySend(Unit)
    }

    suspend fun await(ms: Long) {
        if (ms <= 0) return
        withTimeoutOrNull(ms) { channel.receive() }
    }
}
