package eu.threedns.meshup.devices

/**
 * Reihenfolge der Filter-Chips über der Chatliste wie bei WhatsApp – ohne Android. „Alle“ steht immer vorn, „+“ hinten; frei
 * sortierbar sind dazwischen die eingebauten Filter „Ungelesen“, „Favoriten“, „Gruppen“ ([BUILTIN], feste Schlüssel `@unread`,
 * `@favorites`, `@groups`), die Netz-Chips (WhatsApp, Signal …; fester Schlüssel je Netz `@net:<Netz>`, [netKey]) und die
 * eigenen Listen (data.ChatLists, Schlüssel = ID der Liste) in einer gemeinsamen Reihenfolge.
 *
 * Eine Zahl für alle: Jede Liste trägt ihre Reihenfolge wie bisher (`l.pos`, devices.ChatListSync), eingebaute und Netze
 * tragen ihre in den Konto-Einstellungen (data.AccountSync `chatFilterPos:@unread`, `chatFilterPos:@net:whatsapp` …,
 * abgeglichen mit Uhr je Name). Sortiert wird nach dieser Zahl – so ordnet [ChatListSync.reorder] alle gemeinsam und gibt nur
 * den verschobenen eine neue Zahl. Solange niemand einen eingebauten verschoben hat, gilt seine Standardzahl ([defaultPosition])
 * – weit vor jeder Liste, so wie die Chips bisher standen. Ein Netz ohne gespeicherte Zahl steht wie bisher hinter allen
 * anderen (in der Reihenfolge, in der die Chatliste die Netze nennt); eine Zahl bekommt es erst, wenn das Ordnen sie braucht
 * ([reorder]). Ältere Geräte kennen die Zahlen nicht und ordnen nur die Listen untereinander; deren Reihenfolge bleibt überall
 * gültig.
 *
 * Eingebaute und Netze lassen sich ausblenden ([visible]) – beim Netz nur der Chip, seine Chats bleiben unter „Alle“; ein
 * gewählter, der ausgeblendet ist, gilt als „Alle“ ([effective]). Einen Netz-Chip gibt es weiterhin nur, solange es Chats in
 * diesem Netz gibt (die Aufrufer reichen nur diese Netze herein).
 */
object ChatFilterOrder {
    const val UNREAD = "@unread"
    const val FAVORITES = "@favorites"
    const val GROUPS = "@groups"

    /** Die eingebauten Filter in ihrer Standard-Reihenfolge. */
    val BUILTIN: List<String> = listOf(UNREAD, FAVORITES, GROUPS)

    /** Vorsilbe des Schlüssels eines Netz-Chips: „@net:whatsapp“. */
    const val NET_PREFIX = "@net:"

    /** Höchstens so viele Netze merkt sich die Reihenfolge (Zahlen und „ausgeblendet“ je höchstens so viele). */
    const val MAX_NETWORKS = 64

    /** Netz-Kennung wie an den Chats (networks.NetIds). */
    private val NETWORK = Regex("^[a-z0-9]{1,32}$")

    /**
     * Standardzahl des ersten eingebauten Filters: weit vor jeder Liste (Listen beginnen bei der Uhrzeit ihres Anlegens; selbst
     * nach einer Neunummerierung bei 1024) – ohne Gefahr eines Überlaufs, wenn davor noch etwas einsortiert wird.
     */
    const val DEFAULT_BASE = -(1L shl 40)

    fun isBuiltin(key: String): Boolean = key in BUILTIN

    /** Schlüssel des Chips für Netz [network] („whatsapp“ → „@net:whatsapp“). */
    fun netKey(network: String): String = NET_PREFIX + network

    /** Netz eines Netz-Chips („@net:whatsapp“ → „whatsapp“) – oder null. */
    fun networkOf(key: String): String? = key.takeIf { it.startsWith(NET_PREFIX) }?.removePrefix(NET_PREFIX)?.takeIf { NETWORK.matches(it) }

    fun isNetwork(key: String): Boolean = networkOf(key) != null

    /**
     * Fester Schlüssel (eingebauter Filter oder Netz)? Deren Zahl und „ausgeblendet“ liegen in den Konto-Einstellungen; nur sie
     * lassen sich ausblenden (eigene Listen löscht man).
     */
    fun isFixed(key: String): Boolean = isBuiltin(key) || isNetwork(key)

    /** Taugt [key] als Eintrag einer Reihenfolge (eingebauter Filter, Netz oder ID einer Liste)? */
    fun validKey(key: String): Boolean = isFixed(key) || ChatListSync.validId(key)

    /** Standardzahl eines eingebauten Filters (in der Reihenfolge von [BUILTIN]). */
    fun defaultPosition(key: String): Long = DEFAULT_BASE + BUILTIN.indexOf(key).coerceAtLeast(0) * ChatListSync.POSITION_STEP

    /** Zahlen aller eingebauten: gespeicherte ([stored]), sonst die Standardzahl. */
    fun positions(stored: Map<String, Long>): Map<String, Long> = BUILTIN.associateWith { stored[it] ?: defaultPosition(it) }

    /** Schlüssel der gültigen Netze aus [networks] (Kennungen, wie die Chatliste sie nennt) – ohne doppelte, höchstens [MAX_NETWORKS]. */
    private fun netKeys(networks: List<String>): List<String> =
        networks.asSequence().map { netKey(it) }.filter { isNetwork(it) }.distinct().take(MAX_NETWORKS).toList()

    /**
     * Alle sortierbaren Chips mit ihrer Zahl: [placed] = Listen, eingebaute (gespeichert bzw. Standard) und Netze mit
     * gespeicherter Zahl; [unplaced] = Netze ohne – mit einer gedachten Zahl hinter allen anderen, in der Reihenfolge der Netze.
     */
    private class Entries(val placed: List<Pair<String, Long>>, val unplaced: Map<String, Long>) {
        val all: List<Pair<String, Long>> get() = placed + unplaced.toList()
    }

    private fun entries(lists: List<Pair<String, Long>>, stored: Map<String, Long>, networks: List<String>): Entries {
        val nets = netKeys(networks)
        val placed = lists + positions(stored).toList() + nets.mapNotNull { k -> stored[k]?.let { k to it } }
        val last = placed.maxOfOrNull { it.second } ?: 0L
        val unplaced = LinkedHashMap<String, Long>()
        nets.filter { it !in stored }.forEachIndexed { i, k -> unplaced[k] = last + (i + 1) * ChatListSync.POSITION_STEP }
        return Entries(placed, unplaced)
    }

    private fun sorted(entries: List<Pair<String, Long>>): List<String> =
        entries.sortedWith(compareBy({ it.second }, { it.first })).map { it.first }

    /**
     * Alle sortierbaren Chips in ihrer Reihenfolge – ausgeblendete eingeschlossen. [lists] = eigene Listen (ID, Zahl), [stored] =
     * gespeicherte Zahlen der eingebauten und Netze, [networks] = Netze, in denen es Chats gibt (nur sie bekommen einen Chip).
     * Bei gleicher Zahl entscheidet der Schlüssel (wie in der Datenbank: position, id); Netze ohne Zahl stehen hinten.
     */
    fun order(lists: List<Pair<String, Long>>, stored: Map<String, Long>, networks: List<String> = emptyList()): List<String> =
        sorted(entries(lists, stored, networks).all)

    /** Chips über der Chatliste: [order] ohne die ausgeblendeten eingebauten und Netze. */
    fun visible(order: List<String>, hidden: Set<String>): List<String> = order.filter { !isFixed(it) || it !in hidden }

    /** Gewählter eingebauter Filter bzw. Netz-Chip [selected] (Schlüssel; null = „Alle“), wie er gilt: ausgeblendet „Alle“ (null). */
    fun effective(selected: String?, hidden: Set<String>): String? = selected?.takeIf { it !in hidden }

    /** Neue Zahlen nach dem Ordnen: eigene Listen ([lists]) und feste Schlüssel ([fixed]: eingebaute und Netze) – nur, was sich ändert. */
    data class Moves(val lists: Map<String, Long>, val fixed: Map<String, Long>) {
        fun isEmpty(): Boolean = lists.isEmpty() && fixed.isEmpty()
    }

    /**
     * Neue Reihenfolge („Listen ordnen“, am Computer „Nach links/rechts“): [wanted] = Schlüssel in der gewünschten Reihenfolge
     * (unbekannte fallen weg), [networks] = Netze mit Chats wie bei [order]. Fehlende Listen und eingebaute bleiben dahinter;
     * fehlende Netze bleiben an ihrem Platz – ein Computer der Stufe 54 kennt keine Netz-Chips und schickt die Reihenfolge ohne
     * sie. Alle bekommen gemeinsam so wenige neue Zahlen wie möglich ([ChatListSync.reorder]); Netze ohne Zahl bekommen erst
     * eine, wenn etwas zwischen oder hinter sie rückt – dann alle zugleich (ihre gedachte Zahl), damit sie so stehen bleiben.
     */
    fun reorder(lists: List<Pair<String, Long>>, stored: Map<String, Long>, wanted: List<String>, networks: List<String> = emptyList()): Moves {
        val e = entries(lists, stored, networks)
        val all = e.all
        val keys = all.mapTo(HashSet()) { it.first }
        val asked = wanted.filter { it in keys }.distinct()
        val now = sorted(all)
        // Netze, die [wanted] nicht nennt, behalten ihren Platz; die übrigen Plätze füllt [wanted] der Reihe nach.
        val kept = now.filter { isNetwork(it) && it !in asked }.toSet()
        val full = if (kept.isEmpty()) {
            asked
        } else {
            val rest = (asked + now.filter { it !in asked && it !in kept }).iterator()
            now.map { if (it in kept || !rest.hasNext()) it else rest.next() }
        }
        val moves = ChatListSync.reorder(all, full)
        if (moves.isEmpty()) return Moves(emptyMap(), emptyMap())
        // Steht danach alles wie gewünscht? Sonst rücken die Netze ohne Zahl mit ihrer gedachten Zahl ein.
        val expected = (full + now.filter { it !in full }).distinct()
        val listsAfter = lists.map { (id, p) -> id to (moves[id] ?: p) }
        val storedAfter = stored + moves.filterKeys { isFixed(it) }
        val result = if (order(listsAfter, storedAfter, networks) == expected) moves else e.unplaced + moves
        val listIds = lists.mapTo(HashSet()) { it.first }
        return Moves(result.filterKeys { it in listIds }, result.filterKeys { it !in listIds && isFixed(it) })
    }

    /** Zahl einer neuen Liste: hinter allen Chips mit Zahl (auch hinter verschobenen eingebauten und Netzen), mindestens die Uhrzeit [now]. */
    fun newPosition(now: Long, lists: Collection<Long>, stored: Map<String, Long>): Long =
        maxOf(now, ((lists + positions(stored).values + stored.filterKeys { isNetwork(it) }.values).maxOrNull() ?: 0) + 1)

    /** Gespeicherte Zahlen als Text für die Einstellungen („@unread=123“, „@net:whatsapp=456“). */
    fun encodePositions(positions: Map<String, Long>): Set<String> {
        val keep = limit(positions.keys)
        return positions.filterKeys { it in keep }.mapTo(LinkedHashSet()) { (k, v) -> "$k=$v" }
    }

    /** Umkehrung von [encodePositions]; Unbrauchbares fällt weg. */
    fun decodePositions(raw: Set<String>?): Map<String, Long> {
        val all = raw.orEmpty().mapNotNull { e ->
            val k = e.substringBefore('=', "")
            val v = e.substringAfter('=', "").toLongOrNull()
            if (isFixed(k) && v != null) k to v else null
        }.toMap()
        val keep = limit(all.keys)
        return all.filterKeys { it in keep }
    }

    /** Ausgeblendete, wie sie gespeichert werden: nur eingebaute und Netze. */
    fun cleanHidden(raw: Set<String>?): Set<String> = limit(raw.orEmpty())

    /** Feste Schlüssel aus [keys]: alle eingebauten, Netze höchstens [MAX_NETWORKS] (nach Namen). */
    private fun limit(keys: Collection<String>): Set<String> = LinkedHashSet<String>().apply {
        keys.filterTo(this) { isBuiltin(it) }
        addAll(keys.filter { isNetwork(it) }.sorted().take(MAX_NETWORKS))
    }
}
