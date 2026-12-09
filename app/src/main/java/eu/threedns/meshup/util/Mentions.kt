package eu.threedns.meshup.util

import eu.threedns.meshup.mesh.protocol.Mention
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.text.Normalizer

/**
 * Erwähnungen in Gruppen wie bei WhatsApp: „@Name“ steht im Klartext im Text, dazu je Erwähnung ein Bereich mit der ID
 * des Mitglieds ([Mention], siehe Payload.Message.mentions). Ältere Versionen zeigen nur den Text.
 *
 * Regeln:
 *  - Ein Bereich beginnt mit „@“, liegt ganz im Text und überlappt keinen anderen; höchstens [MAX] je Nachricht ([clean]).
 *  - Beim Tippen ([edit]) wandern die Bereiche mit. Wer in eine Erwähnung hinein löscht (Rücktaste, Entfernen, eine
 *    Auswahl darin), löscht sie ganz – wie bei WhatsApp: Ein halber Name wie „@Ann“ stünde sonst als Text da und sähe
 *    aus wie ein Tippfehler. Wer darin tippt oder eine Auswahl über ihren Rand hinweg ersetzt, macht sie zu gewöhnlichem
 *    Text: Er will den Namen offenbar ändern, und eine Hervorhebung über fremdem Text wäre falsch.
 *  - Vorschläge ([query]) erscheinen nach einem „@“ am Wortanfang (Textanfang, Leerraum, Klammer, Anführungszeichen oder
 *    eine Markierung der Formatierung davor – nicht in „a@b.de“), solange bis zur Schreibmarke höchstens [MAX_QUERY]
 *    Zeichen ohne Zeilenumbruch stehen und die Stelle nicht schon in einer Erwähnung liegt.
 *  - Angezeigt wird der Name, wie man die Person selbst kennt ([display], wie WhatsApp aus dem eigenen Adressbuch); der
 *    Text der Nachricht bleibt, wie gesendet (Kopieren, Zitat, Benachrichtigung).
 *  - Gemeint bin ich ([isMe]), wenn die ID die Identität ist, unter der ich in diesem Chat auftrete (Konto bzw. Pseudonym),
 *    ein eigener Schlüssel des Kontos (andere eigene Geräte) – aber nie in einem Chat, in dem ich als Pseudonym auftrete –
 *    oder [Mention.ALL] („@alle“).
 *
 * Rein und ohne Android. Dieselben Regeln stehen für den Computer in desktop/src/renderer/mentions.js; beide prüfen
 * dieselben Fälle (app/src/test/resources/mention_cases.json).
 */
object Mentions {
    /** Höchstens so viele Erwähnungen je Nachricht (wie MENTION_MAX im Gateway). */
    const val MAX = 100

    /** So lang darf eine ID sein (Schlüssel 64, Ghost-IDs der Bridge bis etwa 100). */
    const val MAX_ID = 255

    /** So viele Zeichen nach dem „@“ zählen noch als Suche nach einem Namen. */
    const val MAX_QUERY = 40

    /** Zeichen, nach denen ein „@“ einen Namen beginnt (außer Leerraum). */
    private const val OPENERS = "([{\"'„“‚‘«»‹›*_~"

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(Mention.serializer())

    /** Für die Datenbank (messages.mentions, conversations.draftMentions …): JSON, null = keine. */
    fun encode(mentions: List<Mention>): String? = mentions.takeIf { it.isNotEmpty() }?.let { json.encodeToString(serializer, it) }

    /** Aus der Datenbank; Unlesbares = keine. */
    fun decode(text: String?): List<Mention> =
        if (text.isNullOrEmpty()) emptyList() else runCatching { json.decodeFromString(serializer, text) }.getOrDefault(emptyList())

    /** Nur brauchbare Bereiche (siehe Klassenkommentar), nach Lage sortiert. */
    fun clean(mentions: List<Mention>, text: String?, max: Int = MAX): List<Mention> {
        if (mentions.isEmpty() || text.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Mention>()
        for (m in mentions.sortedBy { it.start }) {
            if (m.id.isEmpty() || m.id.length > MAX_ID || m.start < 0 || m.length < 2) continue
            // Ohne Addition: start und length kommen aus dem Netz, „start + length“ könnte überlaufen.
            if (m.start >= text.length || m.length > text.length - m.start || text[m.start] != '@') continue
            if (out.isNotEmpty() && m.start < out.last().end) continue
            out += m
            if (out.size >= max) break
        }
        return out
    }

    /**
     * Text vor dem Senden: Leerraum außen weg ([String.trim]) und höchstens [maxLength] Zeichen – die Bereiche rücken mit,
     * was nicht mehr ganz im Text steht, fällt weg.
     */
    fun trimmed(text: String, mentions: List<Mention>, maxLength: Int): Pair<String, List<Mention>> {
        val lead = text.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) text.length else it }
        val out = text.trim().take(maxLength)
        return out to clean(mentions.map { it.copy(start = it.start - lead) }, out)
    }

    /**
     * Bildunterschrift vor dem Senden wie [trimmed]; leer bzw. nur Leerraum = keine (null, ohne Erwähnungen). Dieselben Bereiche
     * wie im Text einer Nachricht (Payload.Message.mentions) – ein Foto bzw. eine Datei trägt sie wie eine Textnachricht.
     */
    fun caption(text: String?, mentions: List<Mention>, maxLength: Int): Pair<String?, List<Mention>> {
        if (text.isNullOrBlank()) return null to emptyList()
        val (out, spans) = trimmed(text, mentions, maxLength)
        return out to spans
    }

    /** Ergebnis einer Änderung: neuer Text (anders als getippt, wenn eine Erwähnung ganz wegfiel), Bereiche, Schreibmarke. */
    data class Change(val text: String, val mentions: List<Mention>, val caret: Int? = null)

    /**
     * Text wurde von [old] zu [new] geändert; [caret] = Schreibmarke danach (sonst unbekannt). Bereiche wandern mit, fallen
     * weg oder nehmen ihre Erwähnung ganz mit (siehe Klassenkommentar). [expand] = false: nie ganz löschen, der Text bleibt
     * [new] (fertig eingegebener Text, etwa im Dialog einer geplanten Nachricht) – die angebrochene Erwähnung wird Text.
     */
    fun edit(old: String, new: String, mentions: List<Mention>, caret: Int? = null, expand: Boolean = true): Change {
        if (old == new || mentions.isEmpty()) return Change(new, mentions)
        val d = diff(old, new, caret)
        val removed = d.oldEnd - d.start
        val inserted = d.newEnd - d.start
        // Nur gelöscht, ganz innerhalb einer Erwähnung (aber nicht sie ganz): sie fällt ganz weg.
        if (expand && inserted == 0 && removed > 0) {
            val hit = mentions.firstOrNull { d.start >= it.start && d.oldEnd <= it.end && removed < it.length }
            if (hit != null) {
                val rest = hit.end - removed
                val text = new.removeRange(hit.start, rest)
                val shifted = mentions.filter { it !== hit }.map { if (it.start >= hit.end) it.copy(start = it.start - hit.length) else it }
                return Change(text, shifted, hit.start)
            }
        }
        val delta = inserted - removed
        val kept = mentions.mapNotNull {
            when {
                it.end <= d.start -> it
                it.start >= d.oldEnd -> it.copy(start = it.start + delta)
                else -> null
            }
        }
        return Change(new, kept)
    }

    /** Geänderter Bereich: [start, oldEnd) im alten Text wurde zu [start, newEnd) im neuen. */
    private class Diff(val start: Int, val oldEnd: Int, val newEnd: Int)

    /**
     * Kleinster geänderter Bereich (gleicher Anfang und gleiches Ende abgezogen). Ist er mehrdeutig – gleiche Zeichen an
     * seinem Rand, etwa die Rücktaste im „nn“ von „Anna“ –, wird er so verschoben, dass er an der Schreibmarke endet:
     * Dort hat die Tastatur geändert.
     */
    private fun diff(old: String, new: String, caret: Int?): Diff {
        val shorter = minOf(old.length, new.length)
        var p = 0
        while (p < shorter && old[p] == new[p]) p++
        var s = 0
        while (s < shorter - p && old[old.length - 1 - s] == new[new.length - 1 - s]) s++
        var start = p
        var oldEnd = old.length - s
        var newEnd = new.length - s
        if (caret != null && caret in 0 until newEnd) {
            val t = newEnd - caret
            if (t <= start && old.regionMatches(oldEnd - t, new, newEnd - t, t)) {
                start -= t
                oldEnd -= t
                newEnd -= t
            }
        }
        return Diff(start, oldEnd, newEnd)
    }

    /** Angefangene Erwähnung: „@“ bei [start], getippt bis [end] (die Schreibmarke), gesucht wird [text]. */
    data class Query(val start: Int, val end: Int, val text: String)

    /** Wird an der Schreibmarke [cursor] gerade ein Name nach „@“ getippt? null = nein (siehe Klassenkommentar). */
    fun query(text: String, cursor: Int, mentions: List<Mention>): Query? {
        if (cursor !in 0..text.length) return null
        var i = cursor - 1
        while (i >= 0 && cursor - i <= MAX_QUERY + 1) {
            val c = text[i]
            if (c == '\n' || c == '\r') return null
            if (c == '@') {
                val before = if (i > 0) text[i - 1] else null
                if (before != null && !before.isWhitespace() && before !in OPENERS) return null
                if (mentions.any { i >= it.start && i < it.end }) return null
                val q = text.substring(i + 1, cursor)
                if (q.firstOrNull()?.isWhitespace() == true || q.count { it == ' ' } > 2) return null
                return Query(i, cursor, q)
            }
            i--
        }
        return null
    }

    /** Text nach [insert]: mit der neuen Erwähnung, die Schreibmarke dahinter (hinter dem Leerzeichen). */
    data class Inserted(val text: String, val mentions: List<Mention>, val caret: Int)

    /** Name für den Text: eine Zeile, Leerraum zusammengefasst, ohne „@“ am Anfang. */
    fun label(name: String): String = name.replace(Regex("\\s+"), " ").trim().trimStart('@').ifEmpty { "?" }

    /**
     * Statt der angefangenen [query] „@Name “ einsetzen (ein Leerzeichen dahinter, wenn dort keins steht) und die
     * Erwähnung mit [id] merken.
     */
    fun insert(text: String, mentions: List<Mention>, query: Query, id: String, name: String): Inserted {
        val shown = "@" + label(name)
        val space = query.end < text.length && text[query.end] == ' '
        val tail = if (space) "" else " "
        val out = text.substring(0, query.start) + shown + tail + text.substring(query.end)
        val delta = shown.length + tail.length - (query.end - query.start)
        val kept = mentions.mapNotNull {
            when {
                it.end <= query.start -> it
                it.start >= query.end -> it.copy(start = it.start + delta)
                else -> null
            }
        }
        val all = (kept + Mention(id, query.start, shown.length)).sortedBy { it.start }
        return Inserted(out, all, query.start + shown.length + 1)
    }

    /**
     * Bin ich mit [id] gemeint? [self] = Identität in diesem Chat (Konto bzw. Pseudonym), [mainKey] = das Konto, [ownKey] =
     * ein Schlüssel des eigenen Kontos (andere eigene Geräte) – gilt nur, wenn ich hier nicht als Pseudonym auftrete.
     */
    fun isMe(id: String, self: String, mainKey: String, ownKey: (String) -> Boolean = { false }): Boolean =
        id == Mention.ALL || id == self || (self == mainKey && ownKey(id))

    /** Werde ich in [mentions] erwähnt (siehe [isMe])? */
    fun mentionsMe(mentions: List<Mention>, self: String, mainKey: String, ownKey: (String) -> Boolean = { false }): Boolean =
        mentions.any { isMe(it.id, self, mainKey, ownKey) }

    /** Text zur Anzeige mit den Bereichen darin ([display]). */
    data class Shown(val text: String, val mentions: List<Mention>)

    /**
     * Anzeige: Statt des gesendeten Namens steht der, unter dem man die Person selbst kennt ([nameOf], null = wie gesendet);
     * die Bereiche (und alles dahinter) rücken mit. Namen mit Zeilenumbruch oder Markierungszeichen der Formatierung bleiben
     * außen vor – sie könnten den Rest des Texts verformen.
     */
    fun display(text: String, mentions: List<Mention>, nameOf: (String) -> String?): Shown {
        if (mentions.isEmpty()) return Shown(text, mentions)
        val out = StringBuilder(text.length + 16)
        val shown = ArrayList<Mention>(mentions.size)
        var pos = 0
        for (m in mentions.sortedBy { it.start }) {
            // Auch ungeprüfte Bereiche (leer, rückwärts, übergelaufen) dürfen hier nichts werfen.
            if (m.start < pos || m.length <= 0 || m.start >= text.length || m.length > text.length - m.start) continue
            out.append(text, pos, m.start)
            val name = nameOf(m.id)?.let(::label)?.takeIf { n -> n.none { it == '\n' || it in TextFormat.MARK_CHARS } }
            val piece = name?.let { "@$it" } ?: text.substring(m.start, m.end)
            shown += Mention(m.id, out.length, piece.length)
            out.append(piece)
            pos = m.end
        }
        out.append(text, pos, text.length)
        return Shown(out.toString(), shown)
    }

    /** Für die Suche in Namen: klein, ohne Akzente („Zoë“ findet man mit „zoe“). */
    fun fold(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    /**
     * Wie gut passt [name] (bzw. [extra], etwa eine Telefonnummer oder der Name in der Gruppe) zur Suche [query]: 0 = Name
     * beginnt so, 1 = ein Wort im Namen beginnt so, 2 = [extra] bzw. ein Wort darin beginnt so oder die Ziffern stecken in
     * der Nummer; null = gar nicht. Leere Suche passt immer (0).
     */
    fun match(name: String, query: String, extra: String? = null): Int? {
        val q = fold(query.trim())
        if (q.isEmpty()) return 0
        val n = fold(name)
        if (n.startsWith(q)) return 0
        if (words(n).drop(1).any { it.startsWith(q) } || n.contains(" $q")) return 1
        if (extra == null) return null
        val x = fold(extra)
        if (x.startsWith(q) || words(x).any { it.startsWith(q) } || x.contains(" $q")) return 2
        // Nummer: Ziffern genügen („0151 23“ findet „+49 151 23…“ nicht, „15123“ schon).
        val digits = q.filter { it.isDigit() }
        val number = q.all { it.isDigit() || it == ' ' || it == '+' }
        return if (number && digits.length >= 3 && extra.filter { it.isDigit() }.contains(digits)) 2 else null
    }

    private fun words(s: String): List<String> = s.split(' ', '-', '_', '.')
}
