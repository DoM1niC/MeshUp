@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.cards

import java.util.Base64
import java.util.Locale

/**
 * Telefonnummer, E-Mail- oder Webadresse einer Visitenkarte mit ihrer Art ([types] klein geschrieben, z. B. „cell“,
 * „home“, „work“, „fax“) und ggf. einer eigenen Bezeichnung ([label], z. B. „Büro Hamburg“).
 */
data class CardField(val value: String, val types: Set<String> = emptySet(), val label: String? = null)

/** Postanschrift (vCard ADR), die Teile in der Reihenfolge der vCard. */
data class CardAddress(
    val poBox: String = "",
    val extended: String = "",
    val street: String = "",
    val locality: String = "",
    val region: String = "",
    val postalCode: String = "",
    val country: String = "",
    val types: Set<String> = emptySet(),
    val label: String? = null,
) {
    val isEmpty: Boolean get() = lines().isEmpty()

    /** Zeilen wie auf einem Briefumschlag: Straße, Zusatz, Postfach, „PLZ Ort“, Region, Land. */
    fun lines(): List<String> = listOf(street, extended, poBox, listOf(postalCode, locality).filter { it.isNotBlank() }.joinToString(" "), region, country)
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    /** „Musterstraße 1, 10115 Berlin, Deutschland“. */
    fun oneLine(): String = lines().joinToString(", ")
}

/** Strukturierter Name (vCard N). */
data class CardName(val family: String = "", val given: String = "", val additional: String = "", val prefix: String = "", val suffix: String = "") {
    val isEmpty: Boolean get() = display().isEmpty()

    /** „Dr. Max Peter Mustermann jr.“ */
    fun display(): String = listOf(prefix, given, additional, family, suffix).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
}

/**
 * Eine Visitenkarte, wie MeshUp sie zeigt und teilt: Name, Firma, Nummern, E-Mail- und Postanschriften, Webseiten,
 * Geburtstag, Notiz und ein kleines Foto (JPEG, PNG …). [birthday] als „JJJJ-MM-TT“ oder ohne Jahr „--MM-TT“.
 */
data class ContactCard(
    val formattedName: String,
    val name: CardName? = null,
    val organization: String? = null,
    val department: String? = null,
    val title: String? = null,
    val phones: List<CardField> = emptyList(),
    val emails: List<CardField> = emptyList(),
    val addresses: List<CardAddress> = emptyList(),
    val urls: List<CardField> = emptyList(),
    val birthday: String? = null,
    val note: String? = null,
    val photo: ByteArray? = null,
) {
    /** Firma und Abteilung in einer Zeile. */
    val company: String? get() = listOfNotNull(organization, department).joinToString(", ").ifBlank { null }

    /** Erste Nummer bzw. E-Mail-Adresse – für die Karte im Chat. */
    val primary: String? get() = (phones.firstOrNull() ?: emails.firstOrNull())?.value

    /** Wie viele Nummern, Adressen und Webseiten außer [primary] noch darin stecken („+2 weitere“). */
    val moreCount: Int get() = (phones.size + emails.size + addresses.size + urls.size - if (primary != null) 1 else 0).coerceAtLeast(0)

    /** Nur der Name, sonst nichts – so lohnt keine Karte. */
    val isEmpty: Boolean get() = phones.isEmpty() && emails.isEmpty() && addresses.isEmpty() && urls.isEmpty() && company == null && title == null
}

/** Art eines eingebetteten Bildes an seinen ersten Bytes. */
object CardPhoto {
    fun mime(b: ByteArray): String? = when {
        b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() -> "image/jpeg"
        b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte() -> "image/png"
        b.size > 6 && String(b, 0, 4, Charsets.US_ASCII) == "GIF8" -> "image/gif"
        b.size > 12 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && String(b, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        else -> null
    }
}

/**
 * vCard lesen (2.1, 3.0 und 4.0 – auch mehrere Karten in einem Text) und schreiben (3.0, das alle Adressbücher
 * verstehen). Gelesen wird großzügig, aber begrenzt: höchstens [MAX_CARDS] Karten, [MAX_FIELDS] Felder je Art,
 * gekürzte Texte und Fotos bis [MAX_PHOTO_BYTES] – Bilder aus dem Netz (PHOTO als Adresse) lädt MeshUp nie nach.
 */
object VCard {
    const val MAX_CARDS = 100
    const val MAX_FIELDS = 30
    const val MAX_PHOTO_BYTES = 256 * 1024
    private const val MAX_VALUE = 500
    private const val MAX_NOTE = 4000

    fun parse(text: String): List<ContactCard> {
        val cards = ArrayList<ContactCard>()
        var current: Builder? = null
        var depth = 0
        for (raw in ContentLines.unfold(text, quotedPrintable = true)) {
            val line = ContentLines.parse(raw) ?: continue
            val isCard = line.rawValue.trim().equals("VCARD", ignoreCase = true)
            when {
                line.name == "BEGIN" && isCard -> {
                    // Eingebettete Karten (vCard 2.1, AGENT) werden übersprungen.
                    depth++
                    if (depth == 1) current = Builder()
                }
                line.name == "END" && isCard -> {
                    if (depth == 1) current?.build()?.let { cards += it }
                    depth = (depth - 1).coerceAtLeast(0)
                    if (depth == 0) current = null
                    if (cards.size >= MAX_CARDS) return cards
                }
                depth == 1 -> current?.add(line)
            }
        }
        return cards
    }

    private class Builder {
        var fn: String? = null
        var n: CardName? = null
        var org: List<String> = emptyList()
        var title: String? = null
        var role: String? = null
        var nickname: String? = null
        val phones = ArrayList<Pair<String?, CardField>>()
        val emails = ArrayList<Pair<String?, CardField>>()
        val urls = ArrayList<Pair<String?, CardField>>()
        val addresses = ArrayList<Pair<String?, CardAddress>>()
        var birthday: String? = null
        var note: String? = null
        var photo: ByteArray? = null

        /** Bezeichnungen nach Apple-Art: „item1.X-ABLabel:Büro“ gilt für „item1.TEL:…“. */
        val labels = HashMap<String, String>()

        fun add(line: ContentLine) {
            when (line.name) {
                "FN" -> fn = line.text().clean()
                "N" -> n = line.components().let { c -> CardName(c.at(0), c.at(1), c.at(2), c.at(3), c.at(4)) }
                "ORG" -> org = line.components().map { it.clean() }.filter { it.isNotEmpty() }
                "TITLE" -> title = line.text().clean().ifEmpty { null }
                "ROLE" -> role = line.text().clean().ifEmpty { null }
                "NICKNAME" -> nickname = line.text().split(',').firstOrNull()?.clean()?.ifEmpty { null }
                "TEL" -> field(phones, line, phoneValue(line.text()))
                "EMAIL" -> field(emails, line, line.text().trim().removePrefix("mailto:"))
                "URL" -> field(urls, line, line.text().trim())
                "ADR" -> if (addresses.size < MAX_FIELDS) {
                    val c = line.components().map { it.take(MAX_VALUE) }
                    val a = CardAddress(c.at(0), c.at(1), c.at(2), c.at(3), c.at(4), c.at(5), c.at(6), types(line))
                    if (!a.isEmpty) addresses += line.group to a
                }
                "BDAY" -> birthday = date(line.text())
                "NOTE" -> note = line.text().trim().take(MAX_NOTE).ifEmpty { null }
                "PHOTO" -> if (photo == null) photo = photo(line)
                "X-ABLABEL" -> line.group?.let { labels[it] = appleLabel(line.text()) }
            }
        }

        private fun field(list: MutableList<Pair<String?, CardField>>, line: ContentLine, value: String) {
            if (value.isEmpty() || list.size >= MAX_FIELDS) return
            list += line.group to CardField(value.take(MAX_VALUE), types(line))
        }

        fun build(): ContactCard? {
            fun CardField.labelled(group: String?): CardField = labelOf(group)?.let { withLabel(it) } ?: this
            val tel = phones.map { (g, f) -> f.labelled(g) }.sortedByDescending { PREF in it.types }.distinctBy { digits(it.value) }.map { it.withoutPref() }
            val mail = emails.map { (g, f) -> f.labelled(g) }.sortedByDescending { PREF in it.types }.distinctBy { it.value.lowercase(Locale.ROOT) }.map { it.withoutPref() }
            val web = urls.map { (g, f) -> f.labelled(g) }.distinctBy { it.value }.map { it.withoutPref() }
            val adr = addresses.map { (g, a) ->
                val label = labelOf(g)
                val typed = if (label == null) a else appleTypes(label)?.let { a.copy(types = a.types + it) } ?: a.copy(label = label)
                typed.copy(types = typed.types - PREF)
            }
            val name = n?.takeIf { !it.isEmpty }
            val display = fn?.takeIf { it.isNotEmpty() }
                ?: name?.display()
                ?: nickname
                ?: org.firstOrNull()
                ?: tel.firstOrNull()?.value
                ?: mail.firstOrNull()?.value
                ?: return null
            return ContactCard(
                formattedName = display.take(MAX_VALUE),
                name = name,
                organization = org.firstOrNull()?.take(MAX_VALUE),
                department = org.drop(1).joinToString(", ").take(MAX_VALUE).ifEmpty { null },
                title = (title ?: role)?.take(MAX_VALUE),
                phones = tel,
                emails = mail,
                addresses = adr,
                urls = web,
                birthday = birthday,
                note = note,
                photo = photo,
            )
        }

        private fun labelOf(group: String?): String? = group?.let { labels[it] }?.takeIf { it.isNotBlank() }

        /** Apples Standard-Bezeichnungen („_$!<Mobile>!$_“) werden zu Arten, eigene bleiben Bezeichnung. */
        private fun CardField.withLabel(label: String): CardField = appleTypes(label)?.let { copy(types = types + it) } ?: copy(label = label)
    }

    private fun CardField.withoutPref(): CardField = if (PREF in types) copy(types = types - PREF) else this

    private const val PREF = "pref"

    /** Arten aus TYPE (auch „TYPE=cell,voice“, mehrfach oder nackt wie in 2.1) und PREF (4.0), klein geschrieben. */
    private fun types(line: ContentLine): Set<String> {
        val out = LinkedHashSet<String>()
        line.params["TYPE"].orEmpty().flatMap { it.split(',') }.forEach { t ->
            val type = t.trim().lowercase(Locale.ROOT).removePrefix("x-")
            when {
                type.isEmpty() || type in IGNORED_TYPES -> Unit
                type == "mobile" || type == "iphone" -> out += "cell"
                else -> out += type
            }
        }
        if (line.param("PREF") != null) out += PREF
        return out
    }

    /** Ohne Aussage für die Anzeige. */
    private val IGNORED_TYPES = setOf("voice", "x400", "msg", "dom", "intl", "postal", "parcel", "internet", "aol", "applelink", "attmail", "cis", "eworld", "ibmmail", "mcimail", "powershare", "prodigy", "tlx")

    private val APPLE_TYPES = mapOf(
        "mobile" to setOf("cell"),
        "iphone" to setOf("cell"),
        "home" to setOf("home"),
        "work" to setOf("work"),
        "main" to setOf("main"),
        "homefax" to setOf("home", "fax"),
        "workfax" to setOf("work", "fax"),
        "otherfax" to setOf("fax"),
        "pager" to setOf("pager"),
        "other" to setOf("other"),
        "homepage" to setOf("home"),
    )

    /** „_$!<Mobile>!$_“ → „Mobile“; eigene Bezeichnungen bleiben, wie sie sind. */
    private fun appleLabel(raw: String): String = raw.trim().removePrefix("_\$!<").removeSuffix(">!\$_").trim()

    private fun appleTypes(label: String): Set<String>? = APPLE_TYPES[label.lowercase(Locale.ROOT)]

    /** „tel:+49-170-123;ext=5“ → „+49-170-123 ext. 5“. */
    private fun phoneValue(raw: String): String {
        val v = raw.trim().removePrefix("tel:").trim()
        val ext = v.indexOf(";ext=", ignoreCase = true)
        return if (ext > 0) v.substring(0, ext) + " ext. " + v.substring(ext + 5) else v
    }

    /** Ziffern (und führendes +) einer Nummer – zum Erkennen doppelter Einträge. */
    private fun digits(number: String): String = number.filterIndexed { i, c -> c.isDigit() || (c == '+' && i == 0) }

    /** Geburtstag: „1990-01-31“, „19900131“ (auch mit Uhrzeit) oder ohne Jahr „--0131“ bzw. „--01-31“. */
    private fun date(raw: String): String? {
        val v = raw.trim().substringBefore('T')
        Regex("^(\\d{4})-?(\\d{2})-?(\\d{2})$").find(v)?.let { m ->
            val (y, mo, d) = m.destructured
            if (mo.toInt() !in 1..12 || d.toInt() !in 1..31) return null
            // Apple schreibt für „ohne Jahr“ 1604 (X-APPLE-OMIT-YEAR).
            return if (y == "1604") "--$mo-$d" else "$y-$mo-$d"
        }
        Regex("^--(\\d{2})-?(\\d{2})$").find(v)?.let { m ->
            val (mo, d) = m.destructured
            return "--$mo-$d".takeIf { mo.toInt() in 1..12 && d.toInt() in 1..31 }
        }
        return null
    }

    /** Eingebettetes Foto: Base64 (2.1/3.0) oder data:-Adresse (4.0); Adressen im Netz nie. */
    private fun photo(line: ContentLine): ByteArray? {
        val v = line.rawValue.trim()
        val encoding = line.param("ENCODING")?.uppercase(Locale.ROOT)
        val bytes = when {
            v.startsWith("data:", ignoreCase = true) -> {
                val comma = v.indexOf(',')
                if (comma < 0 || !v.substring(0, comma).contains("base64", ignoreCase = true)) return null
                base64(v.substring(comma + 1))
            }
            encoding == "B" || encoding == "BASE64" -> base64(v)
            else -> null
        }
        return bytes?.takeIf { it.size in 1..MAX_PHOTO_BYTES && CardPhoto.mime(it) != null }
    }

    private fun base64(s: String): ByteArray? = runCatching { Base64.getMimeDecoder().decode(s.filterNot { it.isWhitespace() }) }.getOrNull()

    private fun String.clean(): String = replace('\n', ' ').trim()

    private fun List<String>.at(i: Int): String = getOrNull(i)?.trim().orEmpty()

    // ---------------------------------------------------------------- Schreiben

    /** vCard 3.0 für [cards] (mehrere hintereinander in einem Text), Zeilen gefaltet, CRLF. */
    fun write(cards: List<ContactCard>): String = buildString { cards.forEach { appendCard(it) } }

    private fun StringBuilder.appendCard(c: ContactCard) {
        val out = this
        fun line(s: String) = ContentLines.appendFolded(out, s)
        fun esc(s: String) = ContentLines.escape(s)
        line("BEGIN:VCARD")
        line("VERSION:3.0")
        // N ist in 3.0 Pflicht; ohne Aufteilung steht der ganze Name als Vorname da (wie bei WhatsApp).
        val n = c.name ?: CardName(given = c.formattedName)
        line("N:" + listOf(n.family, n.given, n.additional, n.prefix, n.suffix).joinToString(";") { esc(it) })
        line("FN:" + esc(c.formattedName))
        if (c.organization != null || c.department != null) line("ORG:" + listOfNotNull(c.organization ?: "", c.department).joinToString(";") { esc(it) })
        c.title?.let { line("TITLE:" + esc(it)) }
        var item = 0
        fun typed(name: String, f: CardField, types: List<String>) {
            val params = if (types.isEmpty()) "" else ";TYPE=" + types.joinToString(",")
            if (f.label != null) {
                item++
                line("item$item.$name$params:" + esc(f.value))
                line("item$item.X-ABLabel:" + esc(f.label))
            } else {
                line("$name$params:" + esc(f.value))
            }
        }
        c.phones.forEach { f -> typed("TEL", f, f.types.mapNotNull { PHONE_TYPES[it] }.ifEmpty { listOf("VOICE") }) }
        c.emails.forEach { f -> typed("EMAIL", f, listOf("INTERNET") + f.types.mapNotNull { MAIL_TYPES[it] }) }
        c.addresses.forEach { a ->
            val types = a.types.mapNotNull { MAIL_TYPES[it] }
            val value = listOf(a.poBox, a.extended, a.street, a.locality, a.region, a.postalCode, a.country).joinToString(";") { esc(it) }
            val params = if (types.isEmpty()) "" else ";TYPE=" + types.joinToString(",")
            if (a.label != null) {
                item++
                line("item$item.ADR$params:$value")
                line("item$item.X-ABLabel:" + esc(a.label))
            } else {
                line("ADR$params:$value")
            }
        }
        c.urls.forEach { f -> typed("URL", f, emptyList()) }
        c.birthday?.let { line("BDAY:$it") }
        c.note?.let { line("NOTE:" + esc(it)) }
        c.photo?.let { bytes ->
            val type = CardPhoto.mime(bytes)?.substringAfter('/')?.uppercase(Locale.ROOT) ?: "JPEG"
            line("PHOTO;ENCODING=b;TYPE=$type:" + Base64.getEncoder().encodeToString(bytes))
        }
        line("END:VCARD")
    }

    private val PHONE_TYPES = mapOf(
        "cell" to "CELL",
        "home" to "HOME",
        "work" to "WORK",
        "fax" to "FAX",
        "pager" to "PAGER",
        "main" to "MAIN",
        "video" to "VIDEO",
        "text" to "TEXT",
        "car" to "CAR",
    )

    private val MAIL_TYPES = mapOf("home" to "HOME", "work" to "WORK")
}
