package eu.threedns.meshup.desktop

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Hält die CPU wach, solange die Verbindung zu einem Computer bzw. Browser gerade etwas zu tun hat – reine Logik, die
 * Sperre selbst (ein Partial-WakeLock) steckt hinter [Lock]. Zeiten in ms auf einer Uhr, die im Tiefschlaf weiterläuft.
 *
 * Warum: Im Standby (Bildschirm aus, Doze) weckt ein Paket vom Computer die CPU nur für einen Augenblick. Alles, was danach
 * eine Wartezeit braucht (Ereignisse sammeln, eine Sekunde bis zum neuen Verbindungsversuch, Antwortfrist einer Nachfrage),
 * blieb stehen, bis das nächste Paket kam – Zeitgeber laufen im Tiefschlaf nicht. Am Computer kamen Antworten und neue
 * Nachrichten dann erst mit dem nächsten Ping an, und eine abgerissene Verbindung stand minutenlang nicht wieder.
 *
 * Zwei Arten zu halten, beide enden von selbst:
 * - [begin]/[end] um eine Arbeit (Anfrage beantworten, Pong senden, verbinden) – höchstens [BUSY_MAX_MS] nach der letzten
 *   Änderung, falls ein Ende ausbleibt;
 * - [hold] für eine Frist (Ereignis unterwegs, kurze Pause vor dem nächsten Versuch, Nachfrage).
 * Ohne beides ist die Sperre frei: Ein verbundener, aber unbenutzter Computer hält das Handy nicht wach – seine Pings
 * kosten wie bisher nur den Augenblick bis zum Pong.
 *
 * Als Element im Coroutine-Kontext einer Sitzung erreichbar ([Key]), damit die Taktung der Ereignisse ([paced]) sie findet.
 */
internal class LinkAwake(private val lock: Lock, private val now: () -> Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LinkAwake> {
        /** Sicherheitsnetz für [begin] ohne [end]. Lange Arbeiten (Videos umwandeln) haben ihre eigene Sperre. */
        const val BUSY_MAX_MS = 60_000L

        /** Nach einer Anfrage des Computers: Folgeanfragen und Folgeereignisse kommen meist gleich hinterher. */
        const val REQUEST_MS = 3_000L

        /** Ein Ereignis an den Computer: sammeln, senden, Pause, das nächste (EventPacing). */
        const val EVENT_MS = 1_000L

        /** Ein Anstoß (Computer wieder am Mesh-Node, Netzwechsel): bis der wartende Versuch losläuft. */
        const val NUDGE_MS = 1_000L

        /** Pausen bis zu dieser Länge laufen wach durch (neu verbinden nach einem Abriss, die ersten Fehlversuche). */
        const val SHORT_PAUSE_MS = 5_000L

        /** Zugabe auf eine Frist, damit die Prüfung danach noch läuft. */
        const val SLACK_MS = 500L
    }

    /** Die eigentliche Sperre: [acquire] ersetzt eine frühere Frist, [release] gibt sofort frei. */
    interface Lock {
        fun acquire(ms: Long)

        fun release()
    }

    private var busy = 0
    private var until = 0L

    /** Eine Arbeit beginnt – danach genau einmal [end]. */
    @Synchronized
    fun begin() {
        busy++
        apply()
    }

    @Synchronized
    fun end() {
        if (busy > 0) busy--
        apply()
    }

    /** Mindestens noch [ms] wach bleiben; eine längere laufende Frist bleibt. */
    @Synchronized
    fun hold(ms: Long) {
        val end = now() + ms
        if (end > until) until = end
        apply()
    }

    private fun apply() {
        val left = if (busy > 0) BUSY_MAX_MS else until - now()
        if (left > 0) lock.acquire(left) else lock.release()
    }
}

/** [block] läuft mit wacher CPU. */
internal inline fun <T> LinkAwake.during(block: () -> T): T {
    begin()
    try {
        return block()
    } finally {
        end()
    }
}
