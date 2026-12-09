package eu.threedns.meshup.cards

import eu.threedns.meshup.R
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.MessageKind
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * Geteilte Kontakte und Termine: Sie gehen als gewöhnliche Nachricht mit einem Zusatzfeld (vCard bzw. iCalendar, siehe
 * mesh.protocol.Payload.Message) – ältere Versionen überlesen das Feld und zeigen den lesbaren Text ([fallback]),
 * neuere eine Karte. Hier steht, was dazugehört, ohne Android: Grenzen, Erkennung von .vcf-/.ics-Dateien, Prüfen beim
 * Empfang, Vorbereiten beim Senden, Texte für Vorschau, Suche und Rückfall.
 *
 * In der Datenbank: Art [MessageKind.CONTACT] bzw. [MessageKind.EVENT], text = Namen (je Zeile einer) bzw. Titel – so
 * finden Suche, Chatliste und Zitate sie –, mediaPath = die vCard bzw. ICS-Datei selbst (data.MediaFiles.saveCard).
 */
object Cards {
    /** Höchstens so viel vCard- bzw. iCalendar-Text (UTF-8) in einer Nachricht – passt sicher in einen Umschlag. */
    const val MAX_CARD_BYTES = 192 * 1024

    /** Beim Empfang etwas großzügiger (spätere Versionen dürfen etwas mehr schicken). */
    const val MAX_RECEIVED_BYTES = 256 * 1024

    /** Bis zu dieser Größe werden .vcf- und .ics-Dateien gelesen: als Karte gezeigt bzw. beim Senden zur Karte. */
    const val MAX_FILE_BYTES = 512 * 1024

    /** Höchstens so viele Kontakte auf einmal (wie bei WhatsApp eine Auswahl, kein ganzes Adressbuch). */
    const val MAX_CONTACTS = 20

    /** Kontaktfotos: quadratisch, so viele Pixel, JPEG – ein paar KB. */
    const val PHOTO_PX = 128

    private const val MAX_NAME = 100
    private const val MAX_TITLE = 255

    /** Im Rückfalltext: so viele Kontakte ausführlich, so viel Beschreibung eines Termins. */
    private const val FALLBACK_CONTACTS = 10
    private const val FALLBACK_DESCRIPTION = 1000

    /** Fertige Karte: Art (CONTACT/EVENT), der vCard- bzw. iCalendar-Text und der Text für die Datenbank. */
    class Prepared(val kind: Int, val data: String, val summary: String)

    // ---------------------------------------------------------------- Dateien erkennen

    private val VCARD_MIMES = setOf("text/vcard", "text/x-vcard", "text/directory", "application/vcard", "application/x-vcard")
    private val ICAL_MIMES = setOf("text/calendar", "text/x-vcalendar", "application/ics", "application/x-ics")

    /** Art einer Datei nach Name bzw. MIME-Typ: [MessageKind.CONTACT] (.vcf), [MessageKind.EVENT] (.ics) oder null. */
    fun kindOfFile(name: String?, mime: String?): Int? {
        val ext = name?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
        val type = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        return when {
            ext == "vcf" || ext == "vcard" || type in VCARD_MIMES -> MessageKind.CONTACT
            ext == "ics" || ext == "ical" || ext == "icalendar" || type in ICAL_MIMES -> MessageKind.EVENT
            else -> null
        }
    }

    /** Lässt sich diese Datei als Karte zeigen? (Art passt und klein genug.) */
    fun isCardFile(name: String?, mime: String?, size: Long): Boolean = kindOfFile(name, mime) != null && size in 1..MAX_FILE_BYTES.toLong()

    /** Art nach dem Inhalt: beginnt der Text mit BEGIN:VCARD bzw. BEGIN:VCALENDAR (Leerzeilen davor zählen nicht)? */
    fun kindOfText(text: String): Int? {
        val head = text.removePrefix("\uFEFF").trimStart().take(20).uppercase(Locale.ROOT)
        return when {
            head.startsWith("BEGIN:VCARD") -> MessageKind.CONTACT
            head.startsWith("BEGIN:VCALENDAR") || head.startsWith("BEGIN:VEVENT") -> MessageKind.EVENT
            else -> null
        }
    }

    private fun bytes(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    // ---------------------------------------------------------------- Empfangen

    /**
     * Karte aus einer empfangenen Nachricht – null, wenn keine dabei ist oder sie nicht taugt (zu groß, nicht lesbar,
     * keine bzw. mehr als ein Termin). Dann zeigt die App den Text wie bei älteren Versionen.
     */
    fun receive(vcard: String?, ics: String?, windowsZone: (String) -> String? = WindowsZones::iana): Prepared? = when {
        vcard != null -> contactsFromText(vcard, MAX_RECEIVED_BYTES)
        ics != null -> eventFromText(ics, MAX_RECEIVED_BYTES, windowsZone)
        else -> null
    }

    private fun contactsFromText(text: String, max: Int): Prepared? {
        if (bytes(text) > max) return null
        // Fremder Text: nicht lesbar = keine Karte, nie eine Ausnahme im Empfang.
        val cards = runCatching { VCard.parse(text) }.getOrNull().orEmpty()
        if (cards.isEmpty()) return null
        return Prepared(MessageKind.CONTACT, text, contactSummary(cards))
    }

    private fun eventFromText(text: String, max: Int, windowsZone: (String) -> String?): Prepared? {
        if (bytes(text) > max) return null
        return runCatching {
            val event = ICal.parse(text, windowsZone).singleOrNull() ?: return null
            Prepared(MessageKind.EVENT, text, eventSummary(event))
        }.getOrNull()
    }

    /** Namen der Kontakte, je Zeile einer – für Suche, Chatliste, Zitate. */
    fun contactSummary(cards: List<ContactCard>): String =
        cards.take(MAX_CONTACTS * 5).joinToString("\n") { it.formattedName.replace('\n', ' ').trim().take(MAX_NAME) }

    fun eventSummary(event: CalendarEvent): String = event.title.replace('\n', ' ').trim().take(MAX_TITLE)

    // ---------------------------------------------------------------- Senden

    /** Kontakte zum Senden: vCard 3.0, notfalls ohne Fotos, damit sie in eine Nachricht passen; null = leer oder zu groß. */
    fun prepareContacts(cards: List<ContactCard>): Prepared? {
        val chosen = cards.take(MAX_CONTACTS)
        if (chosen.isEmpty()) return null
        var text = VCard.write(chosen)
        if (bytes(text) > MAX_CARD_BYTES) text = VCard.write(chosen.map { it.copy(photo = null) })
        if (bytes(text) > MAX_CARD_BYTES) return null
        return Prepared(MessageKind.CONTACT, text, contactSummary(chosen))
    }

    /** Einen Termin zum Senden: iCalendar mit VTIMEZONE; null = zu groß. */
    fun prepareEvent(event: CalendarEvent, now: Instant = Instant.now()): Prepared? {
        val text = ICal.write(event, now)
        if (bytes(text) > MAX_CARD_BYTES) return null
        return Prepared(MessageKind.EVENT, text, eventSummary(event))
    }

    /**
     * Eine .vcf- bzw. .ics-Datei (vom Computer, aus „Dokument“ oder an MeshUp geteilt) als Karte – der Text bleibt, wie
     * er ist, solange er passt; zu große vCards werden mit verkleinerten Fotos ([shrinkPhoto]) neu geschrieben. null =
     * keine Karte (andere Datei, nicht lesbar, mehrere Termine, zu viele Kontakte) – dann geht sie als gewöhnliche Datei.
     */
    fun fromFile(
        bytes: ByteArray,
        name: String?,
        mime: String?,
        shrinkPhoto: (ByteArray) -> ByteArray? = { null },
        windowsZone: (String) -> String? = WindowsZones::iana,
    ): Prepared? {
        if (bytes.isEmpty() || bytes.size > MAX_FILE_BYTES) return null
        val text = ContentLines.decode(bytes)
        val kind = kindOfFile(name, mime) ?: kindOfText(text) ?: return null
        if (kindOfText(text) != kind) return null
        return when (kind) {
            MessageKind.CONTACT -> {
                val cards = VCard.parse(text)
                when {
                    cards.isEmpty() || cards.size > MAX_CONTACTS -> null
                    bytes(text) <= MAX_CARD_BYTES -> Prepared(kind, text, contactSummary(cards))
                    else -> prepareContacts(cards.map { c -> c.copy(photo = c.photo?.let(shrinkPhoto)) })
                }
            }
            else -> eventFromText(text, MAX_CARD_BYTES, windowsZone)
        }
    }

    // ---------------------------------------------------------------- Texte

    /** „Max Mustermann“, „Max Mustermann und 2 weitere“ bzw. der Titel des Termins – null bei anderen Arten. */
    fun label(kind: Int, text: String?, texts: TextSource): String? = when (kind) {
        MessageKind.CONTACT -> {
            val names = text.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
            when (names.size) {
                0 -> texts.get(R.string.card_contact)
                1 -> names[0]
                else -> texts.plural(R.plurals.card_contacts_label, names.size - 1, names[0], names.size - 1)
            }
        }
        MessageKind.EVENT -> text?.trim()?.takeIf { it.isNotEmpty() } ?: texts.get(R.string.card_event)
        else -> null
    }

    /** Vorschau mit Symbol für Chatliste, Zitate, Benachrichtigungen: „👤 Max Mustermann“, „📅 Teamtreffen“. */
    fun preview(kind: Int, text: String?, texts: TextSource): String? =
        label(kind, text, texts)?.let { (if (kind == MessageKind.CONTACT) "👤 " else "📅 ") + it }

    /**
     * Text eines Suchtreffers: bei Karten alle Namen in einer Zeile („👤 Erika Musterfrau, Zoë Weiß“) bzw. „📅 Titel“ –
     * anders als [preview] bleibt so auch ein Treffer im zweiten Namen sichtbar. Andere Nachrichten: der Text selbst.
     */
    fun searchText(kind: Int, text: String?): String? = when (kind) {
        MessageKind.CONTACT -> text?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "👤 $it" }
        MessageKind.EVENT -> text?.trim()?.takeIf { it.isNotEmpty() }?.let { "📅 $it" }
        else -> text
    }

    /**
     * Lesbarer Text für ältere Versionen (und alles, was keine Karte kann), in der Sprache des Absenders: je Kontakt Name,
     * Firma, Nummern, E-Mail- und Postanschriften; beim Termin Titel, Zeit in seiner Zone (mit Kürzel), Ort,
     * Wiederholung und der Anfang der Beschreibung.
     */
    fun fallback(prepared: Prepared, texts: TextSource, locale: Locale, zone: ZoneId, windowsZone: (String) -> String? = WindowsZones::iana): String =
        when (prepared.kind) {
            MessageKind.CONTACT -> contactsFallback(VCard.parse(prepared.data), texts)
            else -> ICal.parse(prepared.data, windowsZone).singleOrNull()?.let { eventFallback(it, texts, locale, zone) } ?: prepared.summary
        }.take(8000)

    fun contactsFallback(cards: List<ContactCard>, texts: TextSource): String = buildString {
        cards.take(FALLBACK_CONTACTS).forEachIndexed { i, c ->
            if (i > 0) append("\n\n")
            append("👤 ").append(c.formattedName)
            listOfNotNull(c.company, c.title).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { append('\n').append(it) }
            c.phones.take(5).forEach { f ->
                append("\n📞 ").append(f.value)
                if (f.label != null || f.types.isNotEmpty()) append(" (").append(phoneLabel(f, texts)).append(')')
            }
            c.emails.take(3).forEach { append("\n✉️ ").append(it.value) }
            c.addresses.take(2).forEach { append("\n📍 ").append(it.oneLine()) }
            c.urls.take(2).forEach { append("\n🔗 ").append(it.value) }
        }
        val rest = cards.size - FALLBACK_CONTACTS
        if (rest > 0) append("\n\n").append(texts.plural(R.plurals.card_fallback_more_contacts, rest, rest))
    }

    fun eventFallback(e: CalendarEvent, texts: TextSource, locale: Locale, zone: ZoneId): String = buildString {
        // Die Zeit in der Zone des Termins (der Absender hat ihn so im Kalender), mit Kürzel – die Empfänger rechnen um.
        val own = e.start.zone ?: zone
        val format = EventFormat(locale, own)
        append("📅 ").append(e.title.ifBlank { texts.get(R.string.card_event) })
        append("\n🕒 ").append(format.whenText(e, withYear = true))
        when {
            e.allDay -> append(" (").append(texts.get(R.string.card_all_day)).append(')')
            e.start.zone != null -> append(" (").append(format.zoneAbbreviation(e.start.dateTime().atZone(own))).append(')')
        }
        e.location?.let { append("\n📍 ").append(it) }
        e.rrule?.let { repeatText(it, texts, format) }?.let { append("\n🔁 ").append(it) }
        e.description?.let { d ->
            append("\n\n").append(if (d.length > FALLBACK_DESCRIPTION) d.take(FALLBACK_DESCRIPTION).trimEnd() + "…" else d)
        }
    }

    /**
     * Wiederholung lesbar: „Wöchentlich am Mo., Mi.“, „Alle 2 Wochen“, „Monatlich, 10-mal“, „Jährlich bis 31.12.2030“;
     * was sich nicht kurz sagen lässt, wird zu „Wiederholt sich“.
     */
    fun repeatText(rrule: String, texts: TextSource, format: EventFormat): String {
        val parts = rrule.uppercase(Locale.ROOT).split(';').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        val interval = parts["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        var text = when (parts["FREQ"]) {
            "DAILY" -> if (interval == 1) texts.get(R.string.card_repeat_daily) else texts.plural(R.plurals.card_repeat_days, interval, interval)
            "WEEKLY" -> {
                val base = if (interval == 1) texts.get(R.string.card_repeat_weekly) else texts.plural(R.plurals.card_repeat_weeks, interval, interval)
                val days = parts["BYDAY"]?.split(',')?.mapNotNull { ICal.dayOf(it.takeLast(2)) }.orEmpty()
                if (days.isEmpty()) base else texts.get(R.string.card_repeat_on, base, days.joinToString(", ") { it.getDisplayName(java.time.format.TextStyle.SHORT, format.locale) })
            }
            "MONTHLY" -> if (interval == 1) texts.get(R.string.card_repeat_monthly) else texts.plural(R.plurals.card_repeat_months, interval, interval)
            "YEARLY" -> if (interval == 1) texts.get(R.string.card_repeat_yearly) else texts.plural(R.plurals.card_repeat_years, interval, interval)
            else -> return texts.get(R.string.card_repeat_custom)
        }
        parts["COUNT"]?.toIntOrNull()?.let { text = texts.plural(R.plurals.card_repeat_count, it, text, it) }
        parts["UNTIL"]?.take(8)?.let { runCatching { LocalDate.parse(it, java.time.format.DateTimeFormatter.BASIC_ISO_DATE) }.getOrNull() }?.let {
            text = texts.get(R.string.card_repeat_until, text, format.shortDate(it))
        }
        return text
    }

    // ---------------------------------------------------------------- Bezeichnungen

    fun phoneLabel(f: CardField, texts: TextSource): String = f.label ?: texts.get(
        when {
            "fax" in f.types && "home" in f.types -> R.string.card_type_fax_home
            "fax" in f.types && "work" in f.types -> R.string.card_type_fax_work
            "fax" in f.types -> R.string.card_type_fax
            "cell" in f.types -> R.string.card_type_mobile
            "pager" in f.types -> R.string.card_type_pager
            "main" in f.types -> R.string.card_type_main
            "work" in f.types -> R.string.card_type_work
            "home" in f.types -> R.string.card_type_home
            "other" in f.types -> R.string.card_type_other
            else -> R.string.card_type_phone
        },
    )

    fun emailLabel(f: CardField, texts: TextSource): String = f.label ?: texts.get(typed(f.types, R.string.card_type_email))

    fun addressLabel(a: CardAddress, texts: TextSource): String = a.label ?: texts.get(typed(a.types, R.string.card_type_address))

    fun urlLabel(f: CardField, texts: TextSource): String = f.label ?: texts.get(typed(f.types, R.string.card_type_website))

    private fun typed(types: Set<String>, fallback: Int): Int = when {
        "work" in types -> R.string.card_type_work
        "home" in types -> R.string.card_type_home
        "other" in types -> R.string.card_type_other
        else -> fallback
    }
}
