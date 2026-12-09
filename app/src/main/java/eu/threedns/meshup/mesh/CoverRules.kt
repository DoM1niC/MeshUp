package eu.threedns.meshup.mesh

import kotlin.random.Random

/**
 * Tarnabruf über Verbindungen, die nicht in der Nähe sind (Tunnel am Mesh-Node, feste Adresse) – ohne Android, getestet.
 *
 * Wer Pseudonyme hat (anonyme Gruppen), fordert aus einem Inventar nicht nur an, was an ihn geht: Sonst sähe der Anbietende an der
 * Auswahl, welche Pseudonym-Tags zu diesem Gerät gehören. Bisher holte so ein Gerät deshalb **alles** Angebotene – auch über den
 * Mobilfunk: Wartete beim Gegenüber ein Foto an 255 Mitglieder, waren das bis zu ~75 MB fremder Umschläge (Nebenbefund 1.5).
 *
 * Jetzt gilt für alles außer dem Tag dieses Geräts ([select], `open`) eine **einheitliche** Regel – sie hängt nie davon ab, ob ein
 * Umschlag uns gehört, die Tarnung bleibt also:
 * - Nennt der Anbietende die Größe (Frame INVENTORY_SIZES, neuere Versionen): im WLAN alles, im Mobilfunk nur kleine Umschläge
 *   (bis [SMALL_BYTES] – Text, Reaktionen, Stände). Große (Fotos, Sprachnachrichten) an Pseudonyme kommen dann im WLAN bzw. in
 *   der Nähe an – auch die eigenen.
 * - Ohne Größe (ältere Versionen): im WLAN alles, im Mobilfunk höchstens [UNKNOWN_PER_INVENTORY] zufällige je Inventar; was zur
 *   Tarnung kam und fremd war, wird nie erneut geholt (MeshEngine.coverSeen), so kommt man über mehrere Verbindungen trotzdem
 *   durch.
 * - Je Tag und Netzart höchstens so viele fremde Bytes ([Budget]: Mobilfunk [METERED_DAILY], sonst [UNMETERED_DAILY]); ist es
 *   aufgebraucht, holt das Gerät über solche Verbindungen bis zum nächsten Tag gar nichts mehr für Pseudonyme (auch nichts
 *   Eigenes) – lieber später als verraten.
 *
 * In der Nähe (WLAN-Direktverbindung, Bluetooth) und von eigenen Geräten gilt das nicht (MeshEngine.handleInventory).
 */
object CoverRules {
    /** Bis zu dieser Größe holt das Gerät zur Tarnung auch im Mobilfunk (Text, Reaktion, Gruppenstand kleiner Gruppen). */
    const val SMALL_BYTES = 16 * 1024

    /** Ohne bekannte Größe höchstens so viele je Inventar im Mobilfunk. */
    const val UNKNOWN_PER_INVENTORY = 4

    /** Fremde Bytes je Tag, die der Tarnabruf über den Mobilfunk bzw. sonst kosten darf. */
    const val METERED_DAILY = 4L * 1024 * 1024
    const val UNMETERED_DAILY = 64L * 1024 * 1024

    private const val DAY_MS = 24 * 3600_000L

    /** Ein Eintrag im Inventar: ID, Empfänger-Tag und – falls der Anbietende sie nennt – Größe in Byte. */
    data class Offer(val id: String, val tag: String, val size: Int?)

    /**
     * Was aus [offers] angefordert wird: alles an [open] (der eigene Gerätetag – an ihn darf jeder sehen, dass er uns gehört),
     * mit [cover] (wir haben Pseudonyme) dazu nach der einheitlichen Regel – zufällig gemischt, bis höchstens [budgetLeft]
     * Byte (unbekannte Größe zählt wie [SMALL_BYTES]).
     */
    fun select(offers: List<Offer>, open: Set<String>, cover: Boolean, metered: Boolean, budgetLeft: Long, random: Random = Random): List<String> {
        val out = offers.filter { it.tag in open }.mapTo(ArrayList()) { it.id }
        if (!cover || budgetLeft <= 0) return out
        var spent = 0L
        var unknown = 0
        for (o in offers.filter { it.tag !in open }.shuffled(random)) {
            val size = o.size
            if (size == null) {
                if (metered && unknown >= UNKNOWN_PER_INVENTORY) continue
            } else if (metered && size > SMALL_BYTES) {
                continue
            }
            val cost = (size ?: SMALL_BYTES).toLong()
            if (spent + cost > budgetLeft) continue
            spent += cost
            if (size == null) unknown += 1
            out += o.id
        }
        return out
    }

    /** Fremde Bytes des Tarnabrufs je Tag (UTC) und Netzart – nur im Speicher; nach einem Neustart fängt der Tag neu an. */
    class Budget(private val meteredDaily: Long = METERED_DAILY, private val unmeteredDaily: Long = UNMETERED_DAILY) {
        private var day = -1L
        private var metered = 0L
        private var unmetered = 0L

        @Synchronized
        fun left(isMetered: Boolean, now: Long): Long {
            roll(now)
            return if (isMetered) meteredDaily - metered else unmeteredDaily - unmetered
        }

        @Synchronized
        fun spend(isMetered: Boolean, bytes: Int, now: Long) {
            roll(now)
            if (isMetered) metered += bytes else unmetered += bytes
        }

        private fun roll(now: Long) {
            val today = now / DAY_MS
            if (today != day) {
                day = today
                metered = 0
                unmetered = 0
            }
        }
    }
}
