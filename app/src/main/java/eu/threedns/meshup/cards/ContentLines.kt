package eu.threedns.meshup.cards

import java.io.ByteArrayOutputStream
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * Eine Zeile einer vCard bzw. eines iCalendar („content line“, RFC 6350/5545): `[Gruppe.]NAME[;PARAM=WERT…]:Wert`.
 * [name] und die Schlüssel in [params] groß geschrieben, [rawValue] noch kodiert (Escapes, ggf. Quoted-Printable).
 */
internal class ContentLine(val group: String?, val name: String, val params: Map<String, List<String>>, val rawValue: String) {
    fun param(key: String): String? = params[key]?.firstOrNull()

    /** Wert ohne Transportkodierung: Quoted-Printable (vCard 2.1) samt Zeichensatz aufgelöst. */
    fun decoded(): String =
        if (param("ENCODING")?.equals("QUOTED-PRINTABLE", ignoreCase = true) == true) ContentLines.quotedPrintable(rawValue, charset()) else rawValue

    /** Text ohne Escapes (`\n`, `\,`, `\;`, `\\`). */
    fun text(): String = ContentLines.unescape(decoded())

    /** Strukturierter Wert (N, ADR, ORG): an nicht maskierten Semikolons geteilt, jeder Teil ohne Escapes. */
    fun components(): List<String> = ContentLines.splitUnescaped(decoded(), ';').map { ContentLines.unescape(it).trim() }

    private fun charset(): Charset = param("CHARSET")?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
}

/** Zeilen lesen und schreiben – gemeinsam für vCard und iCalendar, ohne Android. */
internal object ContentLines {
    /** Höchstens so viele (entfaltete) Zeilen liest ein Text – größere Dateien sind keine Visitenkarte und kein Termin. */
    private const val MAX_LINES = 20_000

    /** So viele Zeichen am Anfang einer Zeile kommen für Name und Parameter infrage. */
    private const val MAX_HEAD = 1_000

    /**
     * Logische Zeilen: Zeilenenden vereinheitlicht, gefaltete Zeilen (Umbruch + Leerzeichen bzw. Tab) wieder
     * zusammengefügt. [quotedPrintable] beachtet zusätzlich die weichen Umbrüche von vCard 2.1 („=“ am Zeilenende
     * einer Quoted-Printable-Zeile, die Fortsetzung beginnt ohne Leerzeichen).
     */
    fun unfold(text: String, quotedPrintable: Boolean): List<String> {
        val out = ArrayList<String>()
        // Die Zeile, die gerade entsteht: Fortsetzungen anhängen statt jedes Mal alles neu zu kopieren – eine fremde Karte kann
        // aus Zehntausenden winziger Fortsetzungen bestehen.
        val line = StringBuilder()
        var open = false
        var softBreak = false
        for (raw in text.removePrefix("\uFEFF").split("\r\n", "\n", "\r")) {
            when {
                softBreak -> {
                    line.setLength(line.length - 1)
                    line.append(raw)
                }
                open && raw.isNotEmpty() && (raw[0] == ' ' || raw[0] == '\t') -> line.append(raw, 1, raw.length)
                raw.isBlank() -> continue
                else -> {
                    if (open) out += line.toString()
                    open = out.size < MAX_LINES
                    if (!open) break
                    line.setLength(0)
                    line.append(raw)
                }
            }
            softBreak = quotedPrintable && line.endsWith('=') && isQuotedPrintable(line)
        }
        if (open) out += line.toString()
        return out
    }

    /** Steht im Kopf der Zeile (vor dem Wert) Quoted-Printable? Ein Kopf ist kurz – nur so weit wird gesucht ([MAX_HEAD]). */
    private fun isQuotedPrintable(line: CharSequence): Boolean {
        val head = line.subSequence(0, minOf(line.length, MAX_HEAD)).toString()
        val colon = valueStart(head)
        return colon > 0 && head.substring(0, colon).contains("QUOTED-PRINTABLE", ignoreCase = true)
    }

    /** Stelle des Doppelpunkts vor dem Wert – außerhalb von Anführungszeichen; -1 = keiner. */
    private fun valueStart(line: String): Int {
        var quoted = false
        for (i in line.indices) {
            val c = line[i]
            if (c == '"') quoted = !quoted else if (c == ':' && !quoted) return i
        }
        return -1
    }

    fun parse(line: String): ContentLine? {
        val colon = valueStart(line)
        if (colon <= 0) return null
        val parts = splitQuoted(line.substring(0, colon), ';')
        val full = parts[0].trim()
        if (full.isEmpty()) return null
        val dot = full.lastIndexOf('.')
        val group = full.substring(0, dot.coerceAtLeast(0)).takeIf { dot > 0 }
        val name = full.substring(dot + 1).uppercase(Locale.ROOT)
        val params = LinkedHashMap<String, MutableList<String>>()
        for (raw in parts.drop(1)) {
            val param = raw.trim()
            if (param.isEmpty()) continue
            val eq = param.indexOf('=')
            if (eq < 0) {
                // vCard 2.1: nackte Parameter („TEL;CELL;VOICE:“, „;QUOTED-PRINTABLE“, „;BASE64“).
                val key = if (param.uppercase(Locale.ROOT) in ENCODINGS) "ENCODING" else "TYPE"
                params.getOrPut(key) { mutableListOf() } += param
            } else {
                val key = param.substring(0, eq).trim().uppercase(Locale.ROOT)
                params.getOrPut(key) { mutableListOf() } += splitQuoted(param.substring(eq + 1), ',').map { it.trim().removeSurrounding("\"") }
            }
        }
        return ContentLine(group, name, params, line.substring(colon + 1))
    }

    private val ENCODINGS = setOf("QUOTED-PRINTABLE", "BASE64", "B", "8BIT", "7BIT")

    /** An [sep] teilen, aber nicht innerhalb von Anführungszeichen. */
    private fun splitQuoted(s: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        for (c in s) {
            when {
                c == '"' -> {
                    quoted = !quoted
                    sb.append(c)
                }
                c == sep && !quoted -> {
                    out += sb.toString()
                    sb.setLength(0)
                }
                else -> sb.append(c)
            }
        }
        out += sb.toString()
        return out
    }

    /** An [sep] teilen, aber nicht an maskierten (`\;`); die Escapes bleiben für [unescape] stehen. */
    fun splitUnescaped(s: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                sb.append(c).append(s[i + 1])
                i += 2
                continue
            }
            if (c == sep) {
                out += sb.toString()
                sb.setLength(0)
            } else {
                sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    /** `\n` bzw. `\N` → Zeilenumbruch, `\,` `\;` `\:` `\\` → das Zeichen selbst. */
    fun unescape(s: String): String {
        if ('\\' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                val n = s[i + 1]
                sb.append(if (n == 'n' || n == 'N') '\n' else n)
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    /** Text für einen Wert maskieren (vCard 3.0, iCalendar): Backslash, Komma, Semikolon, Zeilenumbruch. */
    fun escape(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s.replace("\r\n", "\n").replace('\r', '\n')) {
            when (c) {
                '\\' -> sb.append("\\\\")
                ',' -> sb.append("\\,")
                ';' -> sb.append("\\;")
                '\n' -> sb.append("\\n")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    /** Quoted-Printable (vCard 2.1) dekodieren; kaputte Folgen werden übersprungen. */
    fun quotedPrintable(s: String, charset: Charset): String {
        val out = ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '=') {
                val hex = if (i + 3 <= s.length) s.substring(i + 1, i + 3) else ""
                if (hex.length == 2 && hex.all { it.isHexDigit() }) {
                    out.write(hex.toInt(16))
                    i += 3
                } else {
                    i++
                }
                continue
            }
            out.write(c.toString().toByteArray(charset))
            i++
        }
        return String(out.toByteArray(), charset)
    }

    private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    /**
     * Eine Zeile anhängen, gefaltet nach RFC: höchstens 75 Byte (UTF-8) je Zeile, Fortsetzungen mit einem Leerzeichen
     * davor – nie mitten in einem Zeichen. Zeilenende CRLF.
     */
    fun appendFolded(out: StringBuilder, content: String) {
        var count = 0
        var first = true
        var i = 0
        while (i < content.length) {
            val cp = content.codePointAt(i)
            val len = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            if (count + len > if (first) 75 else 74) {
                out.append("\r\n ")
                count = 0
                first = false
            }
            out.appendCodePoint(cp)
            count += len
            i += Character.charCount(cp)
        }
        out.append("\r\n")
    }

    /**
     * Bytes einer .vcf- oder .ics-Datei als Text: UTF-8 (mit oder ohne BOM); ist das kein gültiges UTF-8, Windows-1252
     * (ältere Exporte, etwa Outlook oder vCard 2.1 ohne Zeichensatz).
     */
    fun decode(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes))
            .toString()
            .removePrefix("\uFEFF")
    } catch (e: CharacterCodingException) {
        String(bytes, runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1))
    }
}
