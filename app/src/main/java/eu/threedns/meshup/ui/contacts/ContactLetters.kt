package eu.threedns.meshup.ui.contacts

import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/**
 * Lange Kontaktlisten nach Anfangsbuchstaben gliedern wie die Kontakte von Android: sortiert nach der Sprache des Geräts
 * (Groß- und Kleinschreibung und Akzente egal), je Buchstabe ein Abschnitt, Umlaute und Akzente beim Grundbuchstaben
 * (Ä bei A). Namen ohne Buchstaben vorn (Ziffern, Emojis) stehen unter [OTHER] am Ende. Kurze Listen bleiben ein Abschnitt
 * ohne Titel.
 */
object ContactLetters {
    /** Ab so vielen Einträgen gliedern Buchstaben die Liste. */
    const val FROM = 20

    /** Abschnitt für Namen, die nicht mit einem Buchstaben beginnen. */
    const val OTHER = "#"

    /** Abschnitt des Namens [name]: sein erster Buchstabe ohne Akzent, groß; sonst [OTHER]. */
    fun letter(name: String): String {
        val first = name.trim().firstOrNull() ?: return OTHER
        if (!first.isLetter()) return OTHER
        val base = Normalizer.normalize(first.toString(), Normalizer.Form.NFD).first()
        return base.uppercaseChar().toString()
    }

    /** [items] nach [name] sortiert, wie Menschen in [locale] es erwarten. */
    fun <T> sorted(items: List<T>, locale: Locale = Locale.getDefault(), name: (T) -> String): List<T> {
        val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
        return items.sortedWith { a, b -> collator.compare(name(a).trim(), name(b).trim()) }
    }

    /**
     * [items] sortiert und ab [from] Einträgen nach Buchstaben gegliedert: Titel und Einträge je Abschnitt. Titel null heißt
     * ein einziger Abschnitt ohne Titel (kurze Liste); leer bleibt leer.
     */
    fun <T> sections(items: List<T>, from: Int = FROM, locale: Locale = Locale.getDefault(), name: (T) -> String): List<Pair<String?, List<T>>> {
        val list = sorted(items, locale, name)
        if (list.isEmpty()) return emptyList()
        if (list.size < from) return listOf(null to list)
        val groups = LinkedHashMap<String, MutableList<T>>()
        list.forEach { groups.getOrPut(letter(name(it))) { mutableListOf() }.add(it) }
        val other = groups.remove(OTHER)
        return groups.map { (letter, entries) -> letter to entries } + listOfNotNull(other?.let { OTHER to it })
    }

    /**
     * Titel des Abschnitts, in dem Eintrag [index] einer Liste mit [total] Einträgen liegt – für die Blase des Schnellscrollers.
     * Die [sections] stehen am Ende der Liste, je eine Titelzeile und ihre Einträge; davor (Aktionen, Favoriten) und in
     * Abschnitten ohne Titel: null.
     */
    fun <T> labelAt(sections: List<Pair<String?, List<T>>>, total: Int, index: Int): String? {
        var start = total - sections.sumOf { 1 + it.second.size }
        if (index < start) return null
        for ((title, entries) in sections) {
            val end = start + 1 + entries.size
            if (index < end) return title
            start = end
        }
        return sections.lastOrNull()?.first
    }
}
