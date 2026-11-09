package eu.threedns.meshup.devices

/**
 * Reihenfolge der Filter-Chips über der Chatliste wie bei WhatsApp – ohne Android. „Alle“ steht immer vorn; frei sortierbar
 * sind die eingebauten Filter „Ungelesen“, „Favoriten“, „Gruppen“ ([BUILTIN], feste Schlüssel `@unread`, `@favorites`,
 * `@groups`) und die eigenen Listen (data.ChatLists, Schlüssel = ID der Liste) in einer gemeinsamen Reihenfolge. Die
 * Netz-Chips (WhatsApp, Signal …) und „+“ stehen dahinter und gehören nicht dazu.
 *
 * Eine Zahl für alle: Jede Liste trägt ihre Reihenfolge wie bisher (`l.pos`, devices.ChatListSync), die eingebauten tragen
 * ihre in den Konto-Einstellungen (data.AccountSync `chatFilterPos:@unread` …, abgeglichen mit Uhr je Name). Sortiert wird
 * nach dieser Zahl – so ordnet [ChatListSync.reorder] eingebaute und Listen gemeinsam und gibt nur den verschobenen eine neue
 * Zahl. Solange niemand einen eingebauten verschoben hat, gilt seine Standardzahl ([defaultPosition]) – weit vor jeder Liste,
 * so wie die Chips bisher standen. Ältere Geräte kennen die eingebauten Zahlen nicht und ordnen nur die Listen untereinander;
 * deren Reihenfolge bleibt überall gültig.
 *
 * Eingebaute lassen sich ausblenden ([visible]); ein gewählter, der ausgeblendet ist, gilt als „Alle“ ([effective]).
 */
object ChatFilterOrder {
    const val UNREAD = "@unread"
    const val FAVORITES = "@favorites"
    const val GROUPS = "@groups"

    /** Die eingebauten Filter in ihrer Standard-Reihenfolge. */
    val BUILTIN: List<String> = listOf(UNREAD, FAVORITES, GROUPS)

    /**
     * Standardzahl des ersten eingebauten Filters: weit vor jeder Liste (Listen beginnen bei der Uhrzeit ihres Anlegens; selbst
     * nach einer Neunummerierung bei 1024) – ohne Gefahr eines Überlaufs, wenn davor noch etwas einsortiert wird.
     */
    const val DEFAULT_BASE = -(1L shl 40)

    fun isBuiltin(key: String): Boolean = key in BUILTIN

    /** Taugt [key] als Eintrag einer Reihenfolge (eingebauter Filter oder ID einer Liste)? */
    fun validKey(key: String): Boolean = isBuiltin(key) || ChatListSync.validId(key)

    /** Standardzahl eines eingebauten Filters (in der Reihenfolge von [BUILTIN]). */
    fun defaultPosition(key: String): Long = DEFAULT_BASE + BUILTIN.indexOf(key).coerceAtLeast(0) * ChatListSync.POSITION_STEP

    /** Zahlen aller eingebauten: gespeicherte ([stored]), sonst die Standardzahl. */
    fun positions(stored: Map<String, Long>): Map<String, Long> = BUILTIN.associateWith { stored[it] ?: defaultPosition(it) }

    /**
     * Alle sortierbaren Chips in ihrer Reihenfolge – ausgeblendete eingeschlossen. [lists] = eigene Listen (ID, Zahl), [stored]
     * = gespeicherte Zahlen der eingebauten. Bei gleicher Zahl entscheidet der Schlüssel (wie in der Datenbank: position, id).
     */
    fun order(lists: List<Pair<String, Long>>, stored: Map<String, Long>): List<String> =
        (lists + positions(stored).toList()).sortedWith(compareBy({ it.second }, { it.first })).map { it.first }

    /** Chips über der Chatliste: [order] ohne die ausgeblendeten eingebauten. */
    fun visible(order: List<String>, hidden: Set<String>): List<String> = order.filter { !isBuiltin(it) || it !in hidden }

    /** Gewählter eingebauter Filter [selected] (null = „Alle“), wie er gilt: ausgeblendet „Alle“ (null). */
    fun effective(selected: String?, hidden: Set<String>): String? = selected?.takeIf { it !in hidden }

    /** Neue Zahlen nach dem Ordnen: eigene Listen ([lists]) und eingebaute ([builtin]) – nur, was sich ändert. */
    data class Moves(val lists: Map<String, Long>, val builtin: Map<String, Long>) {
        fun isEmpty(): Boolean = lists.isEmpty() && builtin.isEmpty()
    }

    /**
     * Neue Reihenfolge („Listen ordnen“, am Computer „Nach links/rechts“): [wanted] = Schlüssel in der gewünschten Reihenfolge
     * (fehlende bleiben dahinter, unbekannte fallen weg). Eingebaute und Listen bekommen gemeinsam so wenige neue Zahlen wie
     * möglich ([ChatListSync.reorder]).
     */
    fun reorder(lists: List<Pair<String, Long>>, stored: Map<String, Long>, wanted: List<String>): Moves {
        val builtin = positions(stored)
        val moves = ChatListSync.reorder(lists + builtin.toList(), wanted)
        return Moves(moves.filterKeys { it !in builtin }, moves.filterKeys { it in builtin })
    }

    /** Zahl einer neuen Liste: hinter allen Chips, mindestens die Uhrzeit [now] (wie bisher). */
    fun newPosition(now: Long, lists: Collection<Long>, stored: Map<String, Long>): Long =
        maxOf(now, ((lists + positions(stored).values).maxOrNull() ?: 0) + 1)

    /** Gespeicherte Zahlen als Text für die Einstellungen („@unread=123“). */
    fun encodePositions(positions: Map<String, Long>): Set<String> =
        positions.filterKeys { isBuiltin(it) }.mapTo(LinkedHashSet()) { (k, v) -> "$k=$v" }

    /** Umkehrung von [encodePositions]; Unbrauchbares fällt weg. */
    fun decodePositions(raw: Set<String>?): Map<String, Long> =
        raw.orEmpty().mapNotNull { e ->
            val k = e.substringBefore('=', "")
            val v = e.substringAfter('=', "").toLongOrNull()
            if (isBuiltin(k) && v != null) k to v else null
        }.toMap()

    /** Ausgeblendete, wie sie gespeichert werden: nur eingebaute. */
    fun cleanHidden(raw: Set<String>?): Set<String> = raw.orEmpty().filterTo(LinkedHashSet()) { isBuiltin(it) }
}
