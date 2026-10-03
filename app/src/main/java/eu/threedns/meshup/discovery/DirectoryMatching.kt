package eu.threedns.meshup.discovery

import kotlinx.serialization.Serializable

/** Ein Eintrag aus dem Adressbuch: Anzeigename und die Nummern bzw. Adressen, wie sie dort stehen. */
data class AddressEntry(val name: String, val phones: List<String> = emptyList(), val emails: List<String> = emptyList())

/**
 * Vorschlag aus dem Adressbuch: MeshUp-Schlüssel mit dem Namen aus dem Adressbuch. Unverifiziert –
 * der Node kann nicht prüfen, wem eine Nummer gehört. [ambiguous]: Zu diesem Adressbuch-Eintrag
 * gibt es mehrere Konten (verschiedene Nodes oder Nummer und E-Mail bei verschiedenen Schlüsseln).
 */
@Serializable
data class DirectoryMatch(val key: String, val name: String, val ambiguous: Boolean = false)

/** Abgleich ohne Android: Adressbuch → Eingaben der Prüfsummen, Treffer der Nodes → Vorschläge. */
object DirectoryMatching {
    /**
     * Eingaben der Prüfsummen (`tel:…`, `mail:…`) je Eintrag (Index in [entries]). Eigene Kennungen
     * ([own], ebenfalls als Eingaben) und Unbrauchbares fallen weg.
     */
    fun inputs(
        entries: List<AddressEntry>,
        countryIso: String?,
        e164: (String, String) -> String? = { _, _ -> null },
        own: Set<String> = emptySet(),
    ): Map<String, Set<Int>> {
        val out = LinkedHashMap<String, MutableSet<Int>>()
        entries.forEachIndexed { index, entry ->
            val phones = entry.phones.mapNotNull { DiscoveryIds.normalizePhone(it, countryIso, e164)?.let(DiscoveryIds::phoneInput) }
            val emails = entry.emails.mapNotNull { DiscoveryIds.normalizeEmail(it)?.let(DiscoveryIds::emailInput) }
            (phones + emails).filter { it !in own }.forEach { out.getOrPut(it) { LinkedHashSet() } += index }
        }
        return out
    }

    /**
     * Vorschläge aus den Antworten der Nodes. [hashes]: Eingabe → Prüfsumme, [found]: Prüfsumme →
     * Schlüssel (von allen Nodes zusammen; mehrere, wenn Nodes Verschiedenes melden). Ein Schlüssel
     * erscheint einmal, mit dem alphabetisch ersten passenden Namen; der eigene nie.
     */
    fun merge(
        entries: List<AddressEntry>,
        inputs: Map<String, Set<Int>>,
        hashes: Map<String, String>,
        found: Map<String, Set<String>>,
        myKey: String,
    ): List<DirectoryMatch> {
        val keysOfEntry = HashMap<Int, MutableSet<String>>()
        val entriesOfKey = LinkedHashMap<String, MutableSet<Int>>()
        for ((input, indices) in inputs) {
            val keys = hashes[input]?.let { found[it] }.orEmpty().filter { it != myKey && KEY.matches(it) }
            for (key in keys) {
                for (i in indices) {
                    keysOfEntry.getOrPut(i) { LinkedHashSet() } += key
                    entriesOfKey.getOrPut(key) { LinkedHashSet() } += i
                }
            }
        }
        return entriesOfKey.map { (key, indices) ->
            val name = indices.map { entries[it].name.trim() }.filter { it.isNotEmpty() }.minWithOrNull(String.CASE_INSENSITIVE_ORDER).orEmpty()
            DirectoryMatch(key, name, ambiguous = indices.any { (keysOfEntry[it]?.size ?: 0) > 1 })
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    private val KEY = Regex("[0-9a-f]{64}")
}
