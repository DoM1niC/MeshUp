package eu.threedns.meshup.desktop

import java.util.concurrent.atomic.AtomicLong

/**
 * „open“ und „close“ einer Verbindung gelten in der Reihenfolge, in der sie vom Computer ankamen.
 *
 * Jede Anfrage läuft in ihrer eigenen Coroutine ([DesktopBridge]) und fragt vor dem Mutex der Beobachtung noch die Datenbank
 * (gesperrte Chats). Eine später angekommene Anfrage konnte den Mutex so vor einer früheren erreichen: Zwei schnelle Klicks
 * (Chat A, dann B) ließen am Handy A beobachtet, „close“ und gleich wieder „open“ gar keinen Chat – am Computer stand der
 * Verlauf dann still, während die Chatliste weiterlief.
 *
 * [ticket] zieht die Empfangsschleife beim Ankommen (der Reihe nach); [take] prüft unter dem Mutex, ob schon eine neuere
 * Anfrage angewandt wurde. Ohne Nummer (null) gilt eine Anfrage immer.
 */
internal class DesktopWatchOrder {
    private val issued = AtomicLong()

    /** Zuletzt angewandte Nummer – nur unter dem Mutex der Beobachtung gelesen und geschrieben. */
    private var applied = 0L

    /** Platz in der Reihenfolge – beim Ankommen der Anfrage ziehen. */
    fun ticket(): Long = issued.incrementAndGet()

    /** Unter dem Mutex: Gilt die Anfrage mit [ticket] noch? Dann zählt sie ab jetzt als die zuletzt angewandte. */
    fun take(ticket: Long?): Boolean {
        if (ticket == null) return true
        if (ticket < applied) return false
        applied = ticket
        return true
    }

    companion object {
        /** Anfragen, deren Reihenfolge zählt: Sie setzen bzw. beenden die Beobachtung des offenen Chats. */
        fun ordered(type: String?): Boolean = type == "open" || type == "close"
    }
}
