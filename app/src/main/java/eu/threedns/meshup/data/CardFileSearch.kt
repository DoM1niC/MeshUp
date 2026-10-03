package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.SearchHit

/**
 * Suche in .vcf- und .ics-Dateien, die als Datei kamen (ältere Versionen, mit Bildunterschrift, andere Apps): Die
 * Datenbank kennt nur Dateiname und Bildunterschrift, gefunden werden sollen sie wie Karten-Nachrichten – über die
 * Namen bzw. den Titel darin. Rein (CardFileSearchTest); die Dateien liest ChatRepository.
 */
object CardFileSearch {
    /** Steht [query] in den Namen bzw. dem Titel ([summary], je Zeile einer)? Groß und klein egal, wie bei LIKE. */
    fun matches(summary: String, query: String): Boolean {
        val q = query.trim()
        return q.isNotEmpty() && summary.contains(q, ignoreCase = true)
    }

    /** Treffer als Karte: Art ([kind]) und Namen bzw. Titel statt Bildunterschrift – die Liste zeigt dann „👤 Max“. */
    fun asCard(hit: SearchHit, kind: Int, summary: String): SearchHit = hit.copy(kind = kind, text = summary)

    /** Treffer der Datenbank und aus den Dateien: neueste zuerst, ohne doppelte (die der Datenbank bleiben), höchstens [limit]. */
    fun merge(hits: List<SearchHit>, cardHits: List<SearchHit>, limit: Int): List<SearchHit> {
        if (cardHits.isEmpty()) return hits
        val ids = hits.mapTo(HashSet()) { it.id }
        return (hits + cardHits.filter { it.id !in ids }).sortedByDescending { it.timestamp }.take(limit)
    }
}
