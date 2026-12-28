package eu.threedns.meshup.util

/**
 * Textformatierung wie bei WhatsApp – mit derselben Auszeichnung, damit sie später auch über eine Brücke zu
 * WhatsApp 1:1 passt. Die Zeichen stehen als Klartext in der Nachricht (das Protokoll bleibt gleich, ältere
 * Versionen zeigen sie einfach): `*fett*`, `_kursiv_`, `~durchgestrichen~`, ` ```Monospace``` ` (auch über
 * mehrere Zeilen), `` `Code` ``; Zeilen mit „> “ sind ein Zitat, mit „- “ bzw. „* “ eine Aufzählung, mit „1. “
 * eine nummerierte Liste.
 *
 * Regeln wie bei WhatsApp:
 *  - Markierungen nur an Wortgrenzen: kein Fett in „2*3*4“, kein Kursiv in „snake_case_name“. Öffnen nur am
 *    Anfang oder nach einem Zeichen, das kein Buchstabe und keine Ziffer ist, und nur vor Text (kein Leerzeichen,
 *    nicht dasselbe Zeichen); schließen nur nach Text und vor einem Nicht-Buchstaben bzw. am Ende.
 *  - Nicht über Zeilenumbrüche hinweg – außer ```.
 *  - Verschachtelt geht („*_fett kursiv_*“), in Code und Monospace wird nichts weiter formatiert.
 *  - Links bleiben ganz: Zeichen in einem Link zählen nicht als Markierung, nur an seinem Ende („*https://x.de*“).
 *
 * Rein und ohne Android. Dieselbe Logik steht für den Computer in desktop/src/renderer/textformat.js; beide prüfen
 * dieselben Fälle (app/src/test/resources/text_format_cases.json), damit App und Computer gleich formatieren.
 */
object TextFormat {
    enum class Style { BOLD, ITALIC, STRIKE, MONO, CODE }
    enum class LineKind { QUOTE, BULLET, NUMBERED }

    /** Bereich [start, end) im Text. */
    data class Range(val start: Int, val end: Int)

    /** Formatierter Inhalt [start, end) im Originaltext (ohne die Markierungen). */
    data class Span(val start: Int, val end: Int, val style: Style)

    /** Markierung [start, end) im Originaltext: in der Anzeige weg bzw. durch [replacement] ersetzt („- “ → „• “). */
    data class Marker(val start: Int, val end: Int, val replacement: String = "")

    /** Zeile [start, end) (ohne den Zeilenumbruch) als Zitat, Aufzählung oder nummerierte Liste. */
    data class Line(val start: Int, val end: Int, val kind: LineKind)

    /** Markierungszeichen (für die Suche, die sie nicht beachtet). */
    const val MARK_CHARS = "*_~`"
    private const val EMPHASIS = "*_~"
    private const val FENCE = "```"

    /** Ergebnis von [parse]; alle Bereiche im Originaltext, [display] ist der Text, wie er angezeigt wird. */
    class Parsed internal constructor(
        val text: String,
        val spans: List<Span>,
        val markers: List<Marker>,
        val lines: List<Line>,
        /** Die übergebenen Links in derselben Reihenfolge – ohne eine Markierung an ihrem Ende. */
        val links: List<Range>,
    ) {
        private val map = IntArray(text.length + 1)
        /** Stelle in [display] → Stelle im Original (-1 = ersetztes Zeichen wie „• “). */
        private val rawOf: IntArray

        /** Text ohne Markierungen (Aufzählungen mit „• “) – so steht er in der Blase und in Benachrichtigungen. */
        val display: String

        init {
            val out = StringBuilder(text.length)
            val raw = ArrayList<Int>(text.length)
            var r = 0
            var mi = 0
            while (r <= text.length) {
                val m = markers.getOrNull(mi)
                if (m != null && m.start == r) {
                    map[r] = out.length
                    out.append(m.replacement)
                    repeat(m.replacement.length) { raw += -1 }
                    for (p in m.start + 1 until m.end) map[p] = out.length
                    r = m.end
                    mi++
                    continue
                }
                map[r] = out.length
                if (r < text.length) {
                    out.append(text[r])
                    raw += r
                }
                r++
            }
            display = out.toString()
            rawOf = raw.toIntArray()
        }

        /** Stelle im Originaltext → Stelle in [display]. */
        fun toDisplay(index: Int): Int = map[index.coerceIn(0, text.length)]

        /**
         * Bereich [start, end) von [display] → derselbe Text am Stück im Original, sonst null (eine Markierung oder
         * „• “ dazwischen). Für Links, die erst ohne Markierungen erkennbar sind („_www.x.de_“).
         */
        fun rawRange(start: Int, end: Int): Range? {
            if (start < 0 || end > display.length || start >= end) return null
            val raw = rawOf[start]
            if (raw < 0) return null
            for (k in 1 until end - start) if (rawOf[start + k] != raw + k) return null
            return Range(raw, raw + (end - start))
        }
    }

    /**
     * Zerlegt [text]. [links] (z. B. von LinkFinder) bleiben ganz – Zeichen darin zählen nicht als Markierung, außer
     * Markierungszeichen ganz am Ende („*https://x.de*“ ist fett, der Link endet vor dem „*“, siehe [Parsed.links]).
     */
    fun parse(text: String, links: List<Range> = emptyList()): Parsed = Parser(text, links).run()

    /** Link mit Ziel; Bereich [start, end) im Originaltext. */
    data class Link(val start: Int, val end: Int, val url: String)

    /**
     * Zerlegen samt Links ([find] z. B. mit LinkFinder): Links im Original bleiben ganz, endet einer vor einer Markierung
     * („*https://x.de*“), gilt die Adresse ohne sie. Dazu Links, die erst ohne Markierungen erkennbar sind („_www.x.de_“),
     * wenn sie im Original am Stück stehen. Links sortiert, ohne Überlappung – wie withLinks in textformat.js.
     */
    fun withLinks(text: String, find: (String) -> List<Link>): Pair<Parsed, List<Link>> {
        val usable = ArrayList<Link>()
        for (l in find(text)) if (usable.isEmpty() || l.start >= usable.last().end) usable += l
        val parsed = parse(text, usable.map { Range(it.start, it.end) })
        val links = ArrayList<Link>()
        usable.forEachIndexed { i, l ->
            val r = parsed.links[i]
            if (r.end <= r.start) return@forEachIndexed
            val url = if (r.end == l.end) l.url else find(text.substring(r.start, r.end)).firstOrNull { it.start == 0 && it.end == r.end - r.start }?.url
            if (url != null) links += Link(r.start, r.end, url)
        }
        if (parsed.markers.isNotEmpty()) {
            for (l in find(parsed.display)) {
                val r = parsed.rawRange(l.start, l.end) ?: continue
                if (links.none { it.start < r.end && r.start < it.end }) links += Link(r.start, r.end, l.url)
            }
            links.sortBy { it.start }
        }
        return parsed to links
    }

    /** Text ohne Markierungen – für Benachrichtigungen, Widgets und alles, was nicht formatieren kann. */
    fun plain(text: String): String = if (text.none { it in MARK_CHARS || it == '>' || it == '-' }) text else parse(text).display

    /** Suchtext ohne Markierungszeichen: Die Suche findet „fett kursiv“ auch in „*fett* _kursiv_“. */
    fun searchable(text: String): String = text.filterNot { it in MARK_CHARS }

    /** Steht [query] in [text] – mit oder ohne Markierungen, Groß und klein egal? */
    fun matches(text: String, query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty() || text.contains(q, ignoreCase = true)) return true
        val plainQuery = searchable(q).trim()
        return plainQuery.isNotEmpty() && searchable(text).contains(plainQuery, ignoreCase = true)
    }

    /** Wo [query] in [shown] (dem angezeigten Text) steht: erst wie getippt, sonst ohne Markierungszeichen; null = nicht. */
    fun find(shown: String, query: String, from: Int = 0): Range? {
        val q = query.trim()
        if (q.isEmpty()) return null
        for (candidate in listOf(q, searchable(q).trim()).distinct()) {
            if (candidate.isEmpty()) continue
            val at = shown.indexOf(candidate, from, ignoreCase = true)
            if (at >= 0) return Range(at, at + candidate.length)
        }
        return null
    }

    /** Ergebnis von [toggle]: neuer Text und Auswahl. */
    data class Edit(val text: String, val selectionStart: Int, val selectionEnd: Int)

    /**
     * Fett/Kursiv/Durchgestrichen/Monospace für die Auswahl [selectionStart, selectionEnd) umschalten, wie das
     * Kontextmenü bei WhatsApp: umschließen bzw. – ist sie schon umschlossen (innen oder außen) – die Markierung
     * entfernen. Leerzeichen am Rand bleiben außen vor (sonst griffe die Wortgrenze nicht); mehrere Zeilen werden
     * je Zeile umschlossen, ``` als Ganzes. Ohne Auswahl kommt ein leeres Paar mit der Schreibmarke in der Mitte.
     */
    fun toggle(text: String, selectionStart: Int, selectionEnd: Int, marker: String): Edit {
        val a = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        val b = maxOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        val m = marker.length
        if (a == b) return Edit(text.substring(0, a) + marker + marker + text.substring(a), a + m, a + m)
        val pieces = ArrayList<Range>()
        if (marker == FENCE) {
            pieces += Range(a, b)
        } else {
            var s = a
            while (s <= b) {
                val nl = text.indexOf('\n', s).let { if (it < 0 || it > b) b else it }
                pieces += Range(s, nl)
                s = nl + 1
            }
        }
        val trimmed = pieces.mapNotNull { p ->
            var s = p.start
            var e = p.end
            while (s < e && isSpace(text[s])) s++
            while (e > s && isSpace(text[e - 1])) e--
            if (s < e) Range(s, e) else null
        }
        if (trimmed.isEmpty()) return Edit(text, a, b)
        val marks = trimmed.map { marksAround(text, it, marker) }
        val unwrap = marks.all { it != null }
        // Änderungen als (Stelle, gelöscht, eingefügt), aufsteigend.
        val edits = ArrayList<Triple<Int, Int, String>>()
        trimmed.forEachIndexed { i, r ->
            val found = marks[i]
            when {
                unwrap && found != null -> {
                    edits += Triple(found.start, m, "")
                    edits += Triple(found.end, m, "")
                }
                found == null -> {
                    edits += Triple(r.start, 0, marker)
                    edits += Triple(r.end, 0, marker)
                }
            }
        }
        val out = StringBuilder(text)
        for ((at, removed, inserted) in edits.asReversed()) out.replace(at, at + removed, inserted)
        return Edit(out.toString(), mapThrough(a, edits, after = true), mapThrough(b, edits, after = false))
    }

    /**
     * Umschließt [marker] den Bereich [r] schon – innen (mit markiert) oder außen, auch gemischt? Dann die Stellen der
     * beiden Markierungen als (links, rechts), sonst null. Dazwischen muss mindestens ein Zeichen stehen.
     */
    private fun marksAround(text: String, r: Range, marker: String): Range? {
        val m = marker.length
        val lefts = listOfNotNull(r.start.takeIf { text.startsWith(marker, it) }, (r.start - m).takeIf { it >= 0 && text.startsWith(marker, it) })
        val rights = listOfNotNull((r.end - m).takeIf { it >= r.start && text.startsWith(marker, it) }, r.end.takeIf { text.startsWith(marker, it) })
        for (left in lefts) for (right in rights) if (right >= left + m + 1) return Range(left, right)
        return null
    }

    /** Stelle [p] nach den Änderungen; [after]: Einfügungen genau an [p] stehen davor (Anfang der Auswahl). */
    private fun mapThrough(p: Int, edits: List<Triple<Int, Int, String>>, after: Boolean): Int {
        var shift = 0
        for ((at, removed, inserted) in edits) {
            val end = at + removed
            when {
                end < p || (end == p && (removed > 0 || after)) -> shift += inserted.length - removed
                at < p -> return at + shift + if (after) inserted.length else 0
                else -> break
            }
        }
        return p + shift
    }

    /** Leerraum wie in textformat.js (dieselben Zeichen auf beiden Seiten, unabhängig von JVM und JS). */
    fun isSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000B' || c == '\u000C' ||
        Character.getType(c).let { it == Character.SPACE_SEPARATOR.toInt() || it == Character.LINE_SEPARATOR.toInt() || it == Character.PARAGRAPH_SEPARATOR.toInt() }

    /** Buchstabe oder Ziffer (Unicode-Kategorien L und Nd, wie [\p{L}\p{Nd}] in textformat.js). */
    private fun isWord(c: Char): Boolean = Character.isLetterOrDigit(c)

    private class Parser(val text: String, links: List<Range>) {
        val n = text.length
        /** Stellen in Links: dort zählt kein Markierungszeichen. */
        val guarded = BooleanArray(n)
        /** Code und Monospace: Ende des Stücks, das an dieser Stelle beginnt (-1 = keins) – darin zählt nichts weiter. */
        val atomEnd = IntArray(n) { -1 }
        val spans = ArrayList<Span>()
        val markers = ArrayList<Marker>()
        val lines = ArrayList<Line>()
        val blocks = ArrayList<Range>()
        val links: List<Range> = links.map { link ->
            val start = link.start.coerceIn(0, n)
            val end = link.end.coerceIn(start, n)
            var inner = end
            while (inner > start && text[inner - 1] in MARK_CHARS) inner--
            for (p in start until inner) guarded[p] = true
            Range(start, end)
        }

        fun run(): Parsed {
            fences()
            lineKinds()
            // Abschnitte für die Zeichen innerhalb einer Zeile: getrennt an Zeilenumbrüchen außerhalb von ```.
            var segment = 0
            var p = 0
            while (p < n) {
                val end = atomEnd[p]
                if (end >= 0) {
                    p = end
                    continue
                }
                if (text[p] == '\n') {
                    inline(segment, p)
                    segment = p + 1
                }
                p++
            }
            inline(segment, n)
            // Ein Link endet vor einer Markierung an seinem Ende („*https://x.de*“), sonst bleibt er, wie er ist.
            val effective = links.map { link ->
                Range(link.start, markers.filter { it.start >= link.start && it.start < link.end }.minOfOrNull { it.start } ?: link.end)
            }
            return Parsed(
                text,
                spans.sortedWith(compareBy<Span> { it.start }.thenByDescending { it.end }),
                markers.sortedBy { it.start },
                lines.sortedBy { it.start },
                effective,
            )
        }

        fun free(from: Int, to: Int): Boolean = (from until to).none { guarded[it] }

        fun hasContent(from: Int, to: Int): Boolean = (from until to).any { !isSpace(text[it]) }

        /** ```Monospace``` – auch über Zeilen; Zeilenumbruch direkt nach bzw. vor einem Zaun allein auf der Zeile fällt weg. */
        fun fences() {
            var i = 0
            while (i <= n - 3) {
                val open = text.indexOf(FENCE, i)
                if (open < 0) break
                val opens = free(open, open + 3) &&
                    (open == 0 || (!isWord(text[open - 1]) && text[open - 1] != '`')) &&
                    open + 3 < n && text[open + 3] != '`'
                if (!opens) {
                    i = open + 1
                    continue
                }
                var close = -1
                var k = open + 3
                while (true) {
                    val c = text.indexOf(FENCE, k)
                    if (c < 0) break
                    val closes = free(c, c + 3) && text[c - 1] != '`' &&
                        (c + 3 == n || (!isWord(text[c + 3]) && text[c + 3] != '`'))
                    if (closes && hasContent(open + 3, c)) {
                        close = c
                        break
                    }
                    k = c + 1
                }
                // Kein Ende hinter diesem Anfang – dann auch keins hinter einem späteren (sonst quadratisch viele Schritte).
                if (close < 0) break
                var contentStart = open + 3
                var contentEnd = close
                if ((open == 0 || text[open - 1] == '\n') && text[contentStart] == '\n') contentStart++
                if ((close + 3 == n || text[close + 3] == '\n') && text[contentEnd - 1] == '\n') contentEnd--
                markers += Marker(open, contentStart)
                markers += Marker(contentEnd, close + 3)
                spans += Span(contentStart, contentEnd, Style.MONO)
                atomEnd[open] = close + 3
                blocks += Range(open, close + 3)
                i = close + 3
            }
        }

        /** Zitat, Aufzählung, nummerierte Liste – nicht für Zeilen innerhalb von ```. */
        fun lineKinds() {
            var start = 0
            while (true) {
                val end = text.indexOf('\n', start).let { if (it < 0) n else it }
                if (blocks.none { it.start < start && start < it.end }) lineKind(start, end)
                if (end >= n) break
                start = end + 1
            }
        }

        fun lineKind(start: Int, end: Int) {
            when {
                text.startsWith("> ", start) && hasContent(start + 2, end) -> {
                    lines += Line(start, end, LineKind.QUOTE)
                    markers += Marker(start, start + 2)
                }
                (text.startsWith("- ", start) || text.startsWith("* ", start)) && hasContent(start + 2, end) -> {
                    lines += Line(start, end, LineKind.BULLET)
                    markers += Marker(start, start + 2, "• ")
                }
                else -> {
                    var d = start
                    while (d < end && d - start < 3 && text[d] in '0'..'9') d++
                    if (d > start && text.startsWith(". ", d) && hasContent(d + 2, end)) lines += Line(start, end, LineKind.NUMBERED)
                }
            }
        }

        /** Eine Zeile (bzw. ein Abschnitt zwischen Zeilenumbrüchen außerhalb von ```): erst `Code`, dann der Rest. */
        fun inline(from: Int, to: Int) {
            var j = from
            while (j < to) {
                val end = atomEnd[j]
                if (end >= 0) {
                    j = end
                    continue
                }
                if (text[j] == '`' && j >= noCode && opensCode(j, to)) {
                    val close = closeCode(j, to)
                    if (close >= 0) {
                        markers += Marker(j, j + 1)
                        markers += Marker(close, close + 1)
                        spans += Span(j + 1, close, Style.CODE)
                        atomEnd[j] = close + 1
                        j = close + 1
                        continue
                    }
                }
                j++
            }
            emphasis(from, to)
        }

        /** Bis hierhin findet auch kein späteres „`“ ein Ende: Viele Anfänge ohne Ende kosteten sonst quadratisch viele Schritte. */
        var noCode = 0

        fun opensCode(j: Int, to: Int): Boolean = !guarded[j] &&
            (j == 0 || (!isWord(text[j - 1]) && text[j - 1] != '`')) &&
            j + 1 < to && !isSpace(text[j + 1]) && text[j + 1] != '`'

        fun closeCode(j: Int, to: Int): Int {
            var c = j + 2
            while (c < to) {
                if (atomEnd[c] >= 0) {
                    noCode = c
                    return -1
                }
                if (text[c] == '`' && !guarded[c] && !isSpace(text[c - 1]) && text[c - 1] != '`' &&
                    (c + 1 == n || (!isWord(text[c + 1]) && text[c + 1] != '`'))
                ) {
                    return c
                }
                c++
            }
            noCode = to
            return -1
        }

        /** *fett*, _kursiv_, ~durchgestrichen~ in [from, to) – verschachtelt; Code und Monospace bleiben ganz. */
        fun emphasis(from: Int, to: Int) {
            // Zeichen, für die es bis to kein Ende mehr gibt: Das gilt dann für jeden weiteren Anfang.
            var open = ""
            var j = from
            while (j < to) {
                val end = atomEnd[j]
                if (end >= 0) {
                    j = end
                    continue
                }
                val c = text[j]
                if (c in EMPHASIS && c !in open && opens(j, to)) {
                    val close = close(j, to)
                    if (close >= 0) {
                        markers += Marker(j, j + 1)
                        markers += Marker(close, close + 1)
                        spans += Span(j + 1, close, styleOf(c))
                        emphasis(j + 1, close)
                        j = close + 1
                        continue
                    }
                    open += c
                }
                j++
            }
        }

        fun opens(j: Int, to: Int): Boolean = !guarded[j] &&
            (j == 0 || !isWord(text[j - 1])) &&
            j + 1 < to && !isSpace(text[j + 1]) && text[j + 1] != text[j]

        fun close(j: Int, to: Int): Int {
            val c = text[j]
            var k = j + 1
            while (k < to) {
                val end = atomEnd[k]
                if (end >= 0) {
                    k = end
                    continue
                }
                if (k > j + 1 && text[k] == c && !guarded[k] && !isSpace(text[k - 1]) && (k + 1 >= n || !isWord(text[k + 1]))) return k
                k++
            }
            return -1
        }

        fun styleOf(c: Char): Style = when (c) {
            '*' -> Style.BOLD
            '_' -> Style.ITALIC
            else -> Style.STRIKE
        }
    }
}
