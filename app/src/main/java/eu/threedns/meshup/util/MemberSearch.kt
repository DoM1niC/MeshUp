package eu.threedns.meshup.util

import java.text.Normalizer
import java.util.Locale

/**
 * Suche in der Mitgliederliste einer Gruppeninfo (MeshUp-Gruppen und Netz-Gruppen; am Computer gleich in
 * desktop/src/renderer/membersearch.js, gemeinsame Fälle in app/src/test/resources/member_search_cases.json). Ab
 * [MIN_MEMBERS] Mitgliedern steht oben ein Suchfeld „Mitglieder suchen“.
 *
 * Gesucht wird live in Name und Kennung bzw. Nummer jedes Mitglieds ([matches]): ohne Groß/Klein und ohne Akzente („jose“
 * findet „José“, „strasse“ findet „Straße“). Besteht die Suche nur aus Ziffern und Zeichen einer Telefonnummer (mindestens
 * drei Ziffern), zählen nur die Ziffern – „0170 123“ findet „+49 170 1234567“ nicht, „170 123“ schon. Die Reihenfolge der
 * Liste bleibt (Admins zuerst).
 */
object MemberSearch {
    /** Ab so vielen Mitgliedern gibt es das Suchfeld. */
    const val MIN_MEMBERS = 15

    private val MARKS = Regex("\\p{Mn}+")
    private val NUMBER = Regex("[0-9+()./\\-\\s]+")

    /** Gibt es bei [count] Mitgliedern ein Suchfeld? */
    fun shows(count: Int): Boolean = count >= MIN_MEMBERS

    /** Text zum Vergleichen: ohne Akzente, klein, „ß“ wie „ss“. */
    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT).replace("ß", "ss")

    /** Passt ein Mitglied mit diesen Texten (Name, Kennungen, Nummern; null wird übersprungen) zur Suche [query]? */
    fun matches(query: String, texts: List<String?>): Boolean {
        val q = normalize(query).trim()
        if (q.isEmpty()) return true
        val digits = q.filter { it in '0'..'9' }
        val number = digits.length >= 3 && NUMBER.matches(q)
        return texts.any { t ->
            when {
                t.isNullOrEmpty() -> false
                number -> t.filter { it in '0'..'9' }.contains(digits) || normalize(t).contains(q)
                else -> normalize(t).contains(q)
            }
        }
    }

    /** Die Mitglieder aus [items], die zu [query] passen – in ihrer Reihenfolge; leere Suche = alle. */
    fun <T> filter(items: List<T>, query: String, texts: (T) -> List<String?>): List<T> =
        if (query.isBlank()) items else items.filter { matches(query, texts(it)) }
}
