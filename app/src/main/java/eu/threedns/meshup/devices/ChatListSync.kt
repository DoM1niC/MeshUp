package eu.threedns.meshup.devices

/**
 * „Eigene Listen“ der Chatliste (data.ChatLists, wie „Neue Liste“ bei WhatsApp – nur in MeshUp) auf allen eigenen Handys
 * (Payload.OwnChatList) – ohne Android. Eine Liste ist ein Name mit Emoji und Farbe und die Chats darin; jeder Chat kann in
 * mehreren Listen sein. Je Eintrag (Name, Emoji, Farbe, Reihenfolge, je Chat) gewinnt die letzte Änderung nach der logischen
 * Uhr ([ItemMerge]) – ändert das eine Gerät den Namen und das andere zugleich die Chats, gilt beides. Gelöscht bleibt gelöscht
 * ([State.deleted] als Grabstein): Eine ältere Änderung, die noch unterwegs ist, holt eine gelöschte Liste nicht zurück.
 *
 * Chats stehen mit ihrer ID darin, die auf allen eigenen Geräten gleich ist: Einzelchat = Konto des Gegenübers (Hex),
 * Gruppe und Broadcast-Liste = ihre UUID, Netz-Chat = `x:<b8>:<raum>` (networks.NetIds – dieselbe Bridge für alle eigenen
 * Geräte). Ein Chat, den ein Gerät (noch) nicht kennt, bleibt in der Liste und erscheint, sobald es ihn gibt.
 *
 * Uhren in own_clocks: `list:<ID>:<Eintrag>` ([clockItem]); der Lückenfüller (data.OwnGapStore) tauscht sie wie alle
 * anderen. Ältere eigene Geräte kennen den Typ nicht und verwerfen ihn still.
 */
object ChatListSync {
    const val NAME = "l.name"
    const val EMOJI = "l.emoji"
    const val COLOR = "l.color"
    const val POSITION = "l.pos"
    const val DELETED = "l.del"
    private const val MEMBER = "l.m."

    fun member(chat: String) = MEMBER + chat

    /** Präfix der Uhren in own_clocks. */
    const val CLOCK_PREFIX = "list:"

    fun clockItem(id: String, item: String) = "$CLOCK_PREFIX$id:$item"

    fun clockPrefix(id: String) = "$CLOCK_PREFIX$id:"

    /** Uhr einer Liste? Dann (Liste, Eintrag); sonst null. */
    fun parseClock(item: String): Pair<String, String>? {
        if (!item.startsWith(CLOCK_PREFIX)) return null
        val rest = item.removePrefix(CLOCK_PREFIX)
        val id = rest.substringBefore(':', "")
        val field = rest.substringAfter(':', "")
        return if (validId(id) && validItem(field)) id to field else null
    }

    /** Höchstens so viele Listen (auch gelöschte, als Grabstein) nimmt ein Gerät an. */
    const val MAX_LISTS = 200

    /** Höchstens so viele Chats je Liste (der ganze Stand passt so mit Uhren sicher in einen Umschlag). */
    const val MAX_CHATS = 1000

    /**
     * Höchstens so viele Uhren je Liste im Abgleich: die fünf Werte, die Chats darin, dann die zuletzt herausgenommenen
     * ([ordered]).
     */
    const val MAX_CLOCKS = 2048

    /** Länge des Namens (Zeichen) – wie bei WhatsApp kurz, damit er auf einen Chip passt. */
    const val MAX_NAME = 40

    /** Ein Emoji, auch eines aus mehreren Zeichen (Familie, Flagge, Hautfarbe). */
    const val MAX_EMOJI = 16

    /**
     * Die festen Farben einer Liste (Name → hier wie am Computer derselbe Farbton, ui.home.ChatListColors bzw.
     * desktop/src/renderer/chatlists.js). Unbekannte Namen (etwa von einer neueren Version) zeigen [DEFAULT_COLOR].
     */
    val COLORS = listOf("green", "teal", "blue", "indigo", "purple", "pink", "red", "orange", "amber", "brown")
    const val DEFAULT_COLOR = "green"

    private val ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val KEY = Regex("^[0-9a-f]{64}$")
    private val NET_CHAT = Regex("^x:[0-9a-f]{8}:[A-Za-z0-9._=\\-]{1,96}$")

    /** ID einer Liste (UUID, klein geschrieben). */
    fun validId(id: String): Boolean = ID.matches(id)

    /** Sieht [chat] aus wie die ID eines Chats (Einzelchat, Gruppe bzw. Broadcast-Liste, Netz-Chat)? */
    fun validChat(chat: String): Boolean = KEY.matches(chat) || ID.matches(chat) || NET_CHAT.matches(chat)

    fun validItem(item: String): Boolean =
        item == NAME || item == EMOJI || item == COLOR || item == POSITION || item == DELETED ||
            (item.startsWith(MEMBER) && validChat(item.removePrefix(MEMBER)))

    /** Name, wie er gespeichert wird: eine Zeile, ohne Steuerzeichen, gekürzt. */
    fun cleanName(raw: String): String =
        raw.replace(Regex("[\\p{Cntrl}\\u2028\\u2029]+"), " ").trim().let { if (it.length > MAX_NAME) it.take(MAX_NAME).trimEnd() else it }

    /** Emoji, wie es gespeichert wird (null = keins): ohne Leerraum und Steuerzeichen, höchstens [MAX_EMOJI] Zeichen. */
    fun cleanEmoji(raw: String?): String? = raw?.filterNot { it.isWhitespace() || it.isISOControl() }?.takeIf { it.isNotEmpty() && it.length <= MAX_EMOJI }

    /** Farbe, wie sie gespeichert wird: einer der festen Namen, sonst [DEFAULT_COLOR]. */
    fun cleanColor(raw: String?): String = raw?.takeIf { it in COLORS } ?: DEFAULT_COLOR

    /** Eine Liste ohne Zeitstempel: Name, Emoji ("" = keins), Farbe, Reihenfolge, gelöscht und die Chats darin. */
    data class State(
        val name: String,
        val emoji: String = "",
        val color: String = DEFAULT_COLOR,
        val position: Long = 0,
        val deleted: Boolean = false,
        val chats: Set<String> = emptySet(),
    ) {
        fun items(): Map<String, String> = LinkedHashMap<String, String>().also { map ->
            map[NAME] = name
            if (emoji.isNotEmpty()) map[EMOJI] = emoji
            map[COLOR] = color
            map[POSITION] = position.toString()
            if (deleted) map[DELETED] = "1"
            chats.forEach { map[member(it)] = "1" }
        }
    }

    /** Stand aus Einträgen [values] (fehlender Name bzw. fehlende Farbe: aus [fallback]). */
    fun stateOf(values: Map<String, String>, fallback: State): State = State(
        name = values[NAME] ?: fallback.name,
        emoji = values[EMOJI].orEmpty(),
        color = values[COLOR]?.let { cleanColor(it) } ?: fallback.color,
        position = values[POSITION]?.toLongOrNull() ?: fallback.position,
        deleted = DELETED in values,
        chats = values.keys.filter { it.startsWith(MEMBER) }.mapTo(LinkedHashSet()) { it.removePrefix(MEMBER) },
    )

    /** Ergebnis von [merge]: neuer Stand, seine Uhren und was sich hier dadurch ändert. */
    data class Merge(val state: State, val clocks: Map<String, Long>, val changed: Set<String>)

    /**
     * Abgleich [remote] (Uhren [remoteClocks]) eines anderen eigenen Geräts auf die Liste hier ([local], null = hier noch
     * unbekannt). Gelöscht bleibt gelöscht – egal, auf welcher Seite. Ohne Uhr auf beiden Seiten (etwa beide vom Koppeln)
     * bleibt der hiesige Wert.
     */
    fun merge(local: State?, localClocks: Map<String, Long>, remote: State, remoteClocks: Map<String, Long>): Merge {
        val validRemote = remoteClocks.filterKeys { validItem(it) }
        if (local == null) return Merge(remote, validRemote, remote.items().keys)
        val r = ItemMerge.merge(local.items(), localClocks, 0, remote.items(), validRemote, 0)
        val merged = stateOf(r.values, local)
        if (local.deleted || remote.deleted) {
            // Grabstein: ohne Chats, Uhr „gelöscht“ die neuere der beiden.
            val at = maxOf(localClocks[DELETED] ?: 0, validRemote[DELETED] ?: 0)
            val clocks = r.clocks.toMutableMap().apply { if (at > 0) put(DELETED, at) }
            val changed = if (local.deleted) emptySet() else setOf(DELETED)
            return Merge(merged.copy(deleted = true, chats = emptySet()), clocks, changed)
        }
        return Merge(merged, r.clocks, r.fromRemote)
    }

    /**
     * Uhren für den Abgleich, die wichtigen zuerst – die fünf Werte und die Chats in [state], dahinter die übrigen (Chats, die
     * einmal darin waren) mit den neuesten zuerst; höchstens [MAX_CLOCKS].
     */
    fun ordered(state: State, clocks: Map<String, Long>): List<Pair<String, Long>> {
        val current = state.items().keys + DELETED
        val first = clocks.entries.filter { it.key in current }.map { it.key to it.value }
        val rest = clocks.entries.filter { it.key !in current }.sortedByDescending { it.value }.map { it.key to it.value }
        return (first + rest).take(MAX_CLOCKS)
    }

    /** Was sich von [old] zu [new] geändert hat – diese Einträge bekommen beim Senden eine neue Uhr. */
    fun changedItems(old: State?, new: State): Set<String> {
        val before = old?.items().orEmpty()
        val after = new.items()
        return (before.keys + after.keys).filterTo(LinkedHashSet()) { before[it] != after[it] }
    }

    /** Abstand der Reihenfolge, wenn alle Listen neu nummeriert werden müssen ([reorder]). */
    const val POSITION_STEP = 1024L

    /**
     * Neue Reihenfolge der Chips („Listen ordnen“): [current] = Listen mit ihrer Reihenfolge jetzt, [wanted] = die IDs in der
     * gewünschten Reihenfolge (fehlende stehen danach wie bisher, unbekannte fallen weg). Liefert nur die Listen, deren
     * [State.position] sich ändert – so wenige wie möglich: Die längste Folge, die schon richtig steht, bleibt, die übrigen
     * bekommen eine Zahl zwischen ihren Nachbarn. Reicht der Platz dazwischen nicht, werden alle neu nummeriert
     * ([POSITION_STEP]). Jede geänderte Reihenfolge ist ein eigener Eintrag mit eigener Uhr ([POSITION]) – ordnen zwei eigene
     * Geräte gleichzeitig, gilt je Liste die spätere Zahl.
     */
    fun reorder(current: List<Pair<String, Long>>, wanted: List<String>): Map<String, Long> {
        val pos = current.toMap()
        val seen = LinkedHashSet<String>()
        wanted.filterTo(seen) { it in pos }
        current.sortedWith(compareBy({ it.second }, { it.first })).forEach { seen += it.first }
        val order = seen.toList()
        if (order.size < 2) return emptyMap()
        val values = order.map { pos.getValue(it) }
        val keep = longestIncreasing(values)
        val out = LinkedHashMap<String, Long>()
        var i = 0
        while (i < order.size) {
            if (i in keep) {
                i++
                continue
            }
            // Lauf ohne festen Platz: von i bis vor den nächsten, der bleibt.
            var end = i
            while (end < order.size && end !in keep) end++
            val lo = if (i > 0) values[i - 1].let { prev -> out[order[i - 1]] ?: prev } else null
            val hi = if (end < order.size) values[end] else null
            val count = end - i
            val slots = between(lo, hi, count) ?: return renumber(order, pos)
            for (k in 0 until count) out[order[i + k]] = slots[k]
            i = end
        }
        return out.filter { (id, p) -> pos[id] != p }
    }

    /** [count] Zahlen streng zwischen [lo] und [hi] (null = offen), gleichmäßig verteilt; null = kein Platz. */
    private fun between(lo: Long?, hi: Long?, count: Int): List<Long>? = when {
        lo == null && hi == null -> List(count) { it * POSITION_STEP }
        lo == null -> List(count) { hi!! - (count - it) * POSITION_STEP }
        hi == null -> List(count) { lo + (it + 1) * POSITION_STEP }
        hi - lo - 1 < count -> null
        else -> {
            val gap = (hi - lo) / (count + 1)
            List(count) { lo + (it + 1) * gap }
        }
    }

    /** Alle neu nummerieren (nur die geänderten zurück). */
    private fun renumber(order: List<String>, pos: Map<String, Long>): Map<String, Long> =
        order.mapIndexed { i, id -> id to (i + 1) * POSITION_STEP }.filter { (id, p) -> pos[id] != p }.toMap()

    /** Indizes einer längsten streng steigenden Teilfolge von [values]. */
    private fun longestIncreasing(values: List<Long>): Set<Int> {
        val n = values.size
        val len = IntArray(n) { 1 }
        val prev = IntArray(n) { -1 }
        for (i in 0 until n) {
            for (j in 0 until i) {
                if (values[j] < values[i] && len[j] + 1 > len[i]) {
                    len[i] = len[j] + 1
                    prev[i] = j
                }
            }
        }
        var best = (0 until n).maxByOrNull { len[it] } ?: return emptySet()
        val out = HashSet<Int>()
        while (best >= 0) {
            out += best
            best = prev[best]
        }
        return out
    }

    /**
     * Chats beim Speichern ([chosen]) aus der Sicht eines Bildschirms, der nur [shown] kennt (etwa am Computer ohne gesperrte
     * Chats, oder Chats, die es hier noch nicht gibt): Was er nicht sehen konnte, bleibt in der Liste.
     */
    fun keepHidden(current: Set<String>, shown: Set<String>, chosen: Collection<String>): Set<String> =
        LinkedHashSet<String>().apply {
            current.filterTo(this) { it !in shown }
            chosen.filterTo(this) { validChat(it) }
        }
}
