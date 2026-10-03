package eu.threedns.meshup.devices

/**
 * Mehrgeräte Phase 7: Broadcast-Listen im Abgleich der eigenen Geräte (Payload.OwnBroadcast) – ohne Android. Phase 4 hatte
 * sie ausgenommen; jetzt gibt es eine Liste, die auf einem Gerät angelegt, umbenannt oder in ihren Empfängern geändert wird,
 * auf allen. Je Eintrag (Name, je Empfänger) gewinnt die letzte Änderung nach der logischen Uhr ([ItemMerge]); ändert das
 * eine Gerät den Namen und das andere zugleich die Empfänger, gilt beides. Gelöscht wird eine Liste wie jeder Chat
 * (Payload.OwnChat), Rundnachrichten kommen als Kopien mit ihrem Original (Payload.Own.broadcast).
 */
object BroadcastSync {
    const val NAME = "bc.name"
    private const val RECIPIENT = "bc.r."

    fun recipient(key: String) = RECIPIENT + key

    /** Höchstens so viele Uhren je Liste im Abgleich (alle Empfänger, die je darin waren). */
    const val MAX_CLOCKS = 1024

    private val KEY = Regex("^[0-9a-f]{64}$")

    fun validItem(item: String): Boolean = item == NAME || (item.startsWith(RECIPIENT) && KEY.matches(item.removePrefix(RECIPIENT)))

    /** Liste ohne Rundnachrichten: Name ("" = automatisch) und Empfänger (Konto → Name). */
    data class State(val name: String, val recipients: Map<String, String>) {
        fun items(): Map<String, String> = LinkedHashMap<String, String>().also { map ->
            map[NAME] = name
            recipients.keys.forEach { map[recipient(it)] = "1" }
        }
    }

    data class Merge(val state: State, val clocks: Map<String, Long>, val changed: Set<String>)

    /**
     * Abgleich [remote] auf die Liste hier ([local], null = hier noch unbekannt). Ohne Uhr auf beiden Seiten (etwa beide
     * vom Koppeln) bleibt der hiesige Wert.
     */
    fun merge(local: State?, localClocks: Map<String, Long>, remote: State, remoteClocks: Map<String, Long>): Merge {
        if (local == null) return Merge(remote, remoteClocks.filterKeys { validItem(it) }, remote.items().keys)
        val r = ItemMerge.merge(local.items(), localClocks, 0, remote.items(), remoteClocks, 0)
        val recipients = LinkedHashMap<String, String>()
        for (item in r.values.keys) {
            if (!item.startsWith(RECIPIENT)) continue
            val key = item.removePrefix(RECIPIENT)
            recipients[key] = local.recipients[key]?.takeIf { it.isNotBlank() } ?: remote.recipients[key].orEmpty()
        }
        return Merge(State(r.values[NAME] ?: local.name, recipients), r.clocks, r.fromRemote)
    }

    /** Was sich von [old] zu [new] geändert hat – diese Einträge bekommen beim Senden eine neue Uhr. */
    fun changedItems(old: State?, new: State): Set<String> {
        val before = old?.items().orEmpty()
        val after = new.items()
        return (before.keys + after.keys).filterTo(LinkedHashSet()) { before[it] != after[it] }
    }
}
