package eu.threedns.meshup.util

import java.text.Normalizer
import java.util.Locale

/**
 * Text zum Suchen falten – ohne Groß/Klein, Akzente und Umlautpunkte, „ß“ wie „ss“ (dazu æ, œ, ø, ł, đ, ı): „sud“ findet
 * „Süd“, „fussball“ findet „Fußball“, „strasse“ findet „Straße“ und umgekehrt. Für die Namenssuche der Chatliste und die Suche
 * in den Communitys (networks.CommunityFilter); am Computer gleich in desktop/src/renderer/textfold.js.
 *
 * [find] liefert die Stelle im Originaltext – auch wenn ein Zeichen beim Falten länger wird („ß“) oder ein Akzent als eigenes
 * Zeichen dasteht –, damit die Hervorhebung genau den Treffer markiert.
 */
object TextFold {
    /** Treffer im Originaltext: [start] bis ausschließlich [end]. */
    data class Match(val start: Int, val end: Int)

    private class Folded(val text: String, val starts: IntArray, val ends: IntArray)

    /** Der gefaltete Text. */
    fun fold(text: String): String = folded(text).text

    /** Steht [query] (gefaltet, ohne Rand) in [text]? Leere Suche passt immer. */
    fun contains(text: String?, query: String): Boolean {
        val q = fold(query.trim())
        if (q.isEmpty()) return true
        return text != null && fold(text).contains(q)
    }

    /** Erster Treffer von [query] in [text] ab Stelle [from] des Originaltexts; null = keiner bzw. leere Suche. */
    fun find(text: String, query: String, from: Int = 0): Match? {
        val q = fold(query.trim())
        if (q.isEmpty() || text.isEmpty()) return null
        val f = folded(text)
        // Erste gefaltete Stelle, die zu from oder später gehört.
        var begin = 0
        while (begin < f.starts.size && f.starts[begin] < from) begin++
        val at = f.text.indexOf(q, begin)
        if (at < 0) return null
        return Match(f.starts[at], f.ends[at + q.length - 1])
    }

    /** Alle Treffer von [query] in [text], ohne Überlappung. */
    fun findAll(text: String, query: String): List<Match> {
        val out = ArrayList<Match>()
        var m = find(text, query)
        while (m != null) {
            out += m
            m = if (m.end > m.start) find(text, query, m.end) else null
        }
        return out
    }

    private fun folded(text: String): Folded {
        val sb = StringBuilder(text.length)
        val starts = IntArray(text.length * 2 + 2)
        val ends = IntArray(text.length * 2 + 2)
        var n = 0
        var i = 0
        var s = starts
        var e = ends
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val len = Character.charCount(cp)
            val f = foldPoint(cp)
            // Fällt ein Zeichen weg (zerlegter Akzent), gehört es zum Zeichen davor – die Hervorhebung nimmt es mit.
            if (f.isEmpty() && n > 0) e[n - 1] = i + len
            for (ch in f) {
                if (n == s.size) {
                    s = s.copyOf(n * 2)
                    e = e.copyOf(n * 2)
                }
                sb.append(ch)
                s[n] = i
                e[n] = i + len
                n++
            }
            i += len
        }
        return Folded(sb.toString(), s.copyOf(n), e.copyOf(n))
    }

    private fun foldPoint(cp: Int): String = when {
        cp < 0x80 -> cp.toChar().lowercaseChar().toString()
        cp == 'ß'.code || cp == 'ẞ'.code -> "ss"
        cp == 'æ'.code || cp == 'Æ'.code -> "ae"
        cp == 'œ'.code || cp == 'Œ'.code -> "oe"
        cp == 'ø'.code || cp == 'Ø'.code -> "o"
        cp == 'ł'.code || cp == 'Ł'.code -> "l"
        cp == 'đ'.code || cp == 'Đ'.code -> "d"
        cp == 'ı'.code -> "i"
        else -> {
            val lower = String(Character.toChars(cp)).lowercase(Locale.ROOT)
            Normalizer.normalize(lower, Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        }
    }
}
