package eu.threedns.meshup.util

/**
 * Emoticons beim Tippen zu Emojis wie bei WhatsApp Web und Telegram: „:)“ → 🙂, „:D“ → 😀, „<3“ → ❤️ …
 *
 * Regeln:
 *  - Ein Emoticon ist ein ganzes Wort: davor Textanfang oder Leerraum, dahinter Leerraum oder das Textende. Darum
 *    nichts in „Hallo:)“, „:Data“, „:D:“, „:):)“, „8:30“ oder einem Link wie „https://x.de/:D“ (ein Link ist ein
 *    Wort ohne Leerraum, das nie genau ein Emoticon ist).
 *  - Ersetzt wird, sobald ein getipptes Leerzeichen bzw. ein Zeilenumbruch das Emoticon abschließt – und beim Senden
 *    jedes getippte, das dann noch dasteht (etwa am Textende). Während man am Ende tippt, bleibt „:D“ also stehen,
 *    bis klar ist, dass kein „:Data“ daraus wird.
 *  - Nicht in Code: `…` und ```…``` der Textformatierung ([TextFormat]), auch nicht, solange sie beim Tippen noch
 *    offen sind („`x :) “ wird gerade Code).
 *  - „8)“ und „B)“ nicht in einer offenen Klammer („(Seite 8)“) und am Zeilenanfang nur allein auf der Zeile – sonst
 *    träfe es Listen wie „8) Punkt“ oder „B) Antwort“.
 *  - Rücktaste direkt nach dem Ersetzen holt das Emoticon zurück (wie bei der Autokorrektur); dort bleibt es dann.
 *  - Was nicht getippt wurde, bleibt, wie es ist: eingefügter Text, ein Entwurf, der Text einer Nachricht, die man
 *    bearbeitet – und was man bei ausgeschalteter Umwandlung getippt hat.
 *
 * Rein und ohne Android. Dieselbe Logik steht für den Computer in desktop/src/renderer/emoticons.js; beide prüfen
 * dieselbe Tabelle und dieselben Fälle (app/src/test/resources/emoticon_cases.json).
 */
object Emoticons {
    /** Emoticon → Emoji. Groß und klein zählen („:d“ und „xd“ sind keine). */
    val TABLE: Map<String, String> = linkedMapOf(
        ":)" to "🙂", ":-)" to "🙂",
        ":D" to "😀", ":-D" to "😀",
        "xD" to "😆", "XD" to "😆",
        ";)" to "😉", ";-)" to "😉",
        ":(" to "🙁", ":-(" to "🙁",
        ":'(" to "😢", ":'-(" to "😢",
        ":P" to "😛", ":p" to "😛", ":-P" to "😛", ":-p" to "😛",
        ";P" to "😜", ";p" to "😜", ";-P" to "😜", ";-p" to "😜",
        ":O" to "😮", ":o" to "😮", ":-O" to "😮", ":-o" to "😮",
        ":*" to "😘", ":-*" to "😘",
        "<3" to "❤️", "</3" to "💔",
        ":|" to "😐", ":-|" to "😐",
        ":/" to "😕", ":-/" to "😕",
        "B)" to "😎", "B-)" to "😎", "8)" to "😎", "8-)" to "😎",
        "^^" to "😊", "^_^" to "😊",
        ":S" to "😖", ":-S" to "😖",
        ">:(" to "😠", ">:-(" to "😠",
        "o.O" to "😳", "O.o" to "😳",
        "O:)" to "😇", "O:-)" to "😇",
        "3:)" to "😈", "3:-)" to "😈",
        "(y)" to "👍", "(Y)" to "👍",
        "(n)" to "👎", "(N)" to "👎",
    )

    /** Nur außerhalb offener Klammern und am Zeilenanfang nur allein – sonst Listen wie „8) …“ oder „(Seite 8)“. */
    private val STRICT = setOf("8)", "B)")

    /** Bereich [start, end) im Text. */
    data class Range(val start: Int, val end: Int)

    /** Emoticon [start, end) im Text. */
    data class Match(val start: Int, val end: Int, val emoticon: String, val emoji: String)

    /** Inhalt eines Eingabefelds samt Auswahl (Cursor: Anfang = Ende). */
    data class Value(val text: String, val selectionStart: Int = text.length, val selectionEnd: Int = selectionStart)

    /** Letzte Ersetzung: Die Rücktaste bei [caret] in [text] holt [emoticon] an [start] zurück. */
    data class Undo(val text: String, val caret: Int, val start: Int, val emoticon: String, val emoji: String)

    /** Gedächtnis eines Felds: Emoticons, die stehen bleiben ([keep]), und was die Rücktaste zurückholt ([undo]). */
    data class Memo(val keep: List<Range> = emptyList(), val undo: Undo? = null)

    /** Ergebnis von [edit] und [finish]: Inhalt fürs Feld und das neue Gedächtnis. */
    data class Step(val value: Value, val memo: Memo)

    /** Gedächtnis für von außen gesetzten Text (Entwurf, Bearbeiten, Geteiltes): Seine Emoticons bleiben stehen. */
    fun fresh(text: String): Memo = Memo(keep = words(text, 0, text.length).map { Range(it.start, it.end) })

    /** Emoticons in [text] als ganze Wörter, die [from, to) berühren (ohne Prüfung auf Code). */
    fun words(text: String, from: Int, to: Int): List<Match> {
        val out = ArrayList<Match>()
        var s = wordStart(text, from.coerceIn(0, text.length))
        while (s < text.length && s <= to) {
            if (TextFormat.isSpace(text[s])) {
                s++
                continue
            }
            var e = s
            while (e < text.length && !TextFormat.isSpace(text[e])) e++
            val word = text.substring(s, e)
            TABLE[word]?.let { out += Match(s, e, word, it) }
            s = e
        }
        return out
    }

    /** Emoticon direkt vor [caret] (ein ganzes Wort bis dorthin, dahinter Leerraum oder Ende) – sonst null. */
    fun before(text: String, caret: Int): Match? {
        if (caret <= 0 || caret > text.length || (caret < text.length && !TextFormat.isSpace(text[caret]))) return null
        val s = wordStart(text, caret)
        val word = text.substring(s, caret)
        return TABLE[word]?.let { Match(s, caret, word, it) }
    }

    /**
     * Feld geändert von [old] zu [new]. [other]: nicht getippt (eingefügt, Strg+Z, Umwandlung aus) – dann wird nichts
     * ersetzt, und Emoticons im neuen Teil bleiben stehen. Sonst: Schließt ein getipptes Leerzeichen bzw. ein
     * Zeilenumbruch ein Emoticon ab, wird es ersetzt; die Rücktaste gleich danach holt es zurück.
     */
    fun edit(old: Value, new: Value, memo: Memo, other: Boolean = false): Step {
        val a = old.text
        val b = new.text
        if (a == b) {
            val moved = old.selectionStart != new.selectionStart || old.selectionEnd != new.selectionEnd
            return Step(new, if (moved && memo.undo != null) memo.copy(undo = null) else memo)
        }
        // Geändert: in a [p, p + removed) durch b [p, p + inserted) ersetzt.
        val shorter = minOf(a.length, b.length)
        var p = 0
        while (p < shorter && a[p] == b[p]) p++
        var s = 0
        while (s < shorter - p && a[a.length - 1 - s] == b[b.length - 1 - s]) s++
        val removed = a.length - p - s
        val inserted = b.length - p - s
        // Wiederholte Zeichen („a  b“): Die Stelle am Cursor ist die richtige.
        val caret = if (new.selectionStart == new.selectionEnd) new.selectionStart else -1
        if (removed == 0 && caret - inserted in 0 until p) {
            val at = caret - inserted
            if (b.regionMatches(0, a, 0, at) && b.regionMatches(caret, a, at, a.length - at)) p = at
        } else if (inserted == 0 && caret in 0 until p) {
            if (a.regionMatches(0, b, 0, caret) && a.regionMatches(caret + removed, b, caret, b.length - caret)) p = caret
        }
        val delta = inserted - removed
        // Gemerkte Stellen mitschieben; was die Änderung berührt, fällt weg.
        var keep = memo.keep.mapNotNull { r ->
            when {
                r.end <= p -> r
                r.start >= p + removed -> Range(r.start + delta, r.end + delta)
                else -> null
            }
        }

        val undo = memo.undo
        if (undo != null && !other && a == undo.text && old.selectionStart == undo.caret && old.selectionEnd == undo.caret &&
            removed == 1 && inserted == 0 && p == undo.caret - 1 && caret == p
        ) {
            // Rücktaste direkt nach dem Ersetzen: Emoticon zurück, dort nicht noch einmal.
            val end = undo.start + undo.emoji.length
            val d = undo.emoticon.length - undo.emoji.length
            val text = b.substring(0, undo.start) + undo.emoticon + b.substring(end)
            keep = (keep.map { if (it.start >= end) Range(it.start + d, it.end + d) else it } + Range(undo.start, undo.start + undo.emoticon.length))
                .sortedBy { it.start }
            return Step(Value(text, caret + d, caret + d), Memo(keep, null))
        }

        if (other) return Step(new, Memo(merge(keep, words(b, p, p + inserted).filter { it.start < p + inserted && it.end > p }), null))

        // Am Stück eingefügt (eine Taste der Tastatur mit „:-)“, Einfügen ohne Menü): Emoticons darin bleiben.
        val pure = removed == 0
        if (pure) keep = merge(keep, words(b, p, p + inserted).filter { it.start >= p && it.end <= p + inserted })
        var w = -1
        for (i in p until p + inserted) {
            if (TextFormat.isSpace(b[i])) {
                w = i
                break
            }
        }
        if (w > 0) {
            val ts = wordStart(b, w)
            val emoticon = b.substring(ts, w)
            val emoji = TABLE[emoticon]
            if (emoji != null && !(pure && ts >= p) && Range(ts, w) !in keep && allowed(b, ts, w, emoticon)) {
                val d = emoji.length - emoticon.length
                val text = b.substring(0, ts) + emoji + b.substring(w)
                val map = { i: Int -> if (i >= w) i + d else if (i > ts) ts + emoji.length else i }
                keep = keep.map { if (it.start >= w) Range(it.start + d, it.end + d) else it }
                return Step(Value(text, map(new.selectionStart), map(new.selectionEnd)), Memo(keep, Undo(text, w + 1 + d, ts, emoticon, emoji)))
            }
        }
        return Step(new, Memo(keep, null))
    }

    /** Vor dem Senden: getippte Emoticons, die noch dastehen (etwa am Textende), ersetzen. */
    fun finish(value: Value, memo: Memo): Step {
        val text = value.text
        val found = words(text, 0, text.length).filter { Range(it.start, it.end) !in memo.keep && allowed(text, it.start, it.end, it.emoticon) }
        if (found.isEmpty()) return Step(value, memo.copy(undo = null))
        val out = StringBuilder(text.length)
        var pos = 0
        for (m in found) {
            out.append(text, pos, m.start).append(m.emoji)
            pos = m.end
        }
        out.append(text, pos, text.length)
        fun map(i: Int): Int {
            var shift = 0
            for (m in found) {
                if (i >= m.end) shift += m.emoji.length - m.emoticon.length
                else if (i > m.start) return m.start + shift + m.emoji.length
            }
            return i + shift
        }
        val keep = memo.keep.map { Range(map(it.start), map(it.end)) }
        return Step(Value(out.toString(), map(value.selectionStart), map(value.selectionEnd)), Memo(keep, null))
    }

    /** Darf das Emoticon [start, end) in [text] ersetzt werden? Nicht in Code, „8)“/„B)“ nur, wo es keine Liste ist. */
    fun allowed(text: String, start: Int, end: Int, emoticon: String = text.substring(start, end)): Boolean {
        if (emoticon in STRICT) {
            val lineStart = text.lastIndexOf('\n', start - 1) + 1
            val lineEnd = text.indexOf('\n', end).let { if (it < 0) text.length else it }
            if (lineStart == start && lineEnd != end) return false
            var depth = 0
            for (i in lineStart until start) {
                if (text[i] == '(') depth++ else if (text[i] == ')' && depth > 0) depth--
            }
            if (depth > 0) return false
        }
        return !inCode(text, start, end)
    }

    /** Steht [start, end) in Code bzw. Monospace – fertig oder beim Tippen noch offen? */
    private fun inCode(text: String, start: Int, end: Int): Boolean {
        if ('`' !in text) return false
        val parsed = TextFormat.parse(text)
        val code = parsed.spans.filter { it.style == TextFormat.Style.CODE || it.style == TextFormat.Style.MONO }
        if (code.any { it.start <= start && end <= it.end }) return true
        val taken = { i: Int -> parsed.markers.any { i >= it.start && i < it.end } || code.any { i >= it.start && i < it.end } }
        // Offenes ``` davor: ein Block, dessen Ende noch nicht getippt ist.
        var f = text.indexOf("```")
        while (f in 0 until start) {
            if (!taken(f) && (f == 0 || (!isWord(text[f - 1]) && text[f - 1] != '`')) && f + 3 < text.length && text[f + 3] != '`') return true
            f = text.indexOf("```", f + 3)
        }
        // Offenes ` davor auf derselben Zeile (wie es TextFormat öffnen würde).
        val lineStart = text.lastIndexOf('\n', start - 1) + 1
        for (j in lineStart until start) {
            if (text[j] == '`' && !taken(j) && (j == 0 || (!isWord(text[j - 1]) && text[j - 1] != '`')) &&
                j + 1 < text.length && !TextFormat.isSpace(text[j + 1]) && text[j + 1] != '`'
            ) {
                return true
            }
        }
        return false
    }

    /** Anfang des Worts, das bei [end] endet bzw. [end] enthält (Leerraum trennt). */
    private fun wordStart(text: String, end: Int): Int {
        var s = end
        while (s > 0 && !TextFormat.isSpace(text[s - 1])) s--
        return s
    }

    /** Buchstabe oder Ziffer wie in TextFormat (Unicode L und Nd). */
    private fun isWord(c: Char): Boolean = Character.isLetterOrDigit(c)

    private fun merge(keep: List<Range>, add: List<Match>): List<Range> {
        if (add.isEmpty()) return keep
        val all = LinkedHashSet(keep)
        for (m in add) all += Range(m.start, m.end)
        return all.sortedBy { it.start }
    }
}
