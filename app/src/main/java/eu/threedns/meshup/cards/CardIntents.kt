package eu.threedns.meshup.cards

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * System-Apps mit dem Inhalt einer Karte – alles ohne Berechtigung: Kontakt vorausgefüllt anlegen (Insert-Intent der
 * Kontakte-App), Termin in den Kalender (ACTION_INSERT mit CalendarContract-Extras), wählen, SMS, E-Mail, Karte, Link.
 */
object CardIntents {
    /** „Zu Kontakten hinzufügen“: Die Kontakte-App öffnet einen neuen Kontakt mit allen Feldern der Karte. */
    fun insertContact(c: ContactCard): Intent {
        val data = ArrayList<ContentValues>()
        fun row(mime: String, block: ContentValues.() -> Unit) {
            data += ContentValues().apply {
                put(ContactsContract.Data.MIMETYPE, mime)
                block()
            }
        }
        c.phones.forEach { f ->
            row(CommonDataKinds.Phone.CONTENT_ITEM_TYPE) {
                put(CommonDataKinds.Phone.NUMBER, f.value)
                val type = if (f.label != null) CommonDataKinds.Phone.TYPE_CUSTOM else phoneType(f.types)
                put(CommonDataKinds.Phone.TYPE, type)
                f.label?.let { put(CommonDataKinds.Phone.LABEL, it) }
            }
        }
        c.emails.forEach { f ->
            row(CommonDataKinds.Email.CONTENT_ITEM_TYPE) {
                put(CommonDataKinds.Email.ADDRESS, f.value)
                put(CommonDataKinds.Email.TYPE, if (f.label != null) CommonDataKinds.Email.TYPE_CUSTOM else typeOf(f.types, CommonDataKinds.Email.TYPE_HOME, CommonDataKinds.Email.TYPE_WORK, CommonDataKinds.Email.TYPE_OTHER))
                f.label?.let { put(CommonDataKinds.Email.LABEL, it) }
            }
        }
        c.addresses.forEach { a ->
            row(CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE) {
                put(CommonDataKinds.StructuredPostal.STREET, a.street)
                put(CommonDataKinds.StructuredPostal.POBOX, a.poBox)
                put(CommonDataKinds.StructuredPostal.NEIGHBORHOOD, a.extended)
                put(CommonDataKinds.StructuredPostal.CITY, a.locality)
                put(CommonDataKinds.StructuredPostal.REGION, a.region)
                put(CommonDataKinds.StructuredPostal.POSTCODE, a.postalCode)
                put(CommonDataKinds.StructuredPostal.COUNTRY, a.country)
                put(
                    CommonDataKinds.StructuredPostal.TYPE,
                    if (a.label != null) CommonDataKinds.StructuredPostal.TYPE_CUSTOM
                    else typeOf(a.types, CommonDataKinds.StructuredPostal.TYPE_HOME, CommonDataKinds.StructuredPostal.TYPE_WORK, CommonDataKinds.StructuredPostal.TYPE_OTHER),
                )
                a.label?.let { put(CommonDataKinds.StructuredPostal.LABEL, it) }
            }
        }
        c.urls.forEach { f ->
            row(CommonDataKinds.Website.CONTENT_ITEM_TYPE) {
                put(CommonDataKinds.Website.URL, f.value)
                put(CommonDataKinds.Website.TYPE, CommonDataKinds.Website.TYPE_OTHER)
            }
        }
        if (c.organization != null || c.title != null) {
            row(CommonDataKinds.Organization.CONTENT_ITEM_TYPE) {
                c.organization?.let { put(CommonDataKinds.Organization.COMPANY, it) }
                c.department?.let { put(CommonDataKinds.Organization.DEPARTMENT, it) }
                c.title?.let { put(CommonDataKinds.Organization.TITLE, it) }
                put(CommonDataKinds.Organization.TYPE, CommonDataKinds.Organization.TYPE_WORK)
            }
        }
        c.birthday?.let { b ->
            row(CommonDataKinds.Event.CONTENT_ITEM_TYPE) {
                put(CommonDataKinds.Event.START_DATE, b)
                put(CommonDataKinds.Event.TYPE, CommonDataKinds.Event.TYPE_BIRTHDAY)
            }
        }
        c.photo?.takeIf { it.size <= 64 * 1024 }?.let { p ->
            row(CommonDataKinds.Photo.CONTENT_ITEM_TYPE) { put(CommonDataKinds.Photo.PHOTO, p) }
        }
        return Intent(ContactsContract.Intents.Insert.ACTION)
            .setType(ContactsContract.RawContacts.CONTENT_TYPE)
            .putExtra(ContactsContract.Intents.Insert.NAME, c.formattedName)
            .apply { c.note?.let { putExtra(ContactsContract.Intents.Insert.NOTES, it) } }
            .putParcelableArrayListExtra(ContactsContract.Intents.Insert.DATA, data)
    }

    private fun phoneType(types: Set<String>): Int = when {
        "fax" in types && "home" in types -> CommonDataKinds.Phone.TYPE_FAX_HOME
        "fax" in types && "work" in types -> CommonDataKinds.Phone.TYPE_FAX_WORK
        "fax" in types -> CommonDataKinds.Phone.TYPE_OTHER_FAX
        "cell" in types -> CommonDataKinds.Phone.TYPE_MOBILE
        "pager" in types -> CommonDataKinds.Phone.TYPE_PAGER
        "main" in types -> CommonDataKinds.Phone.TYPE_MAIN
        "work" in types -> CommonDataKinds.Phone.TYPE_WORK
        "home" in types -> CommonDataKinds.Phone.TYPE_HOME
        "other" in types -> CommonDataKinds.Phone.TYPE_OTHER
        // Ohne Angabe meist ein Handy (wie bei WhatsApp).
        else -> CommonDataKinds.Phone.TYPE_MOBILE
    }

    private fun typeOf(types: Set<String>, home: Int, work: Int, other: Int): Int = when {
        "work" in types -> work
        "home" in types -> home
        else -> other
    }

    /**
     * „Zum Kalender hinzufügen“: Die Kalender-App öffnet einen neuen Termin, vorausgefüllt. Ganztägige Termine gehen wie
     * im Kalender gespeichert in UTC (Mitternacht), schwebende in der eigenen Zone [local].
     */
    fun insertEvent(e: CalendarEvent, local: ZoneId): Intent {
        val zone = if (e.allDay) ZoneOffset.UTC else e.start.zone ?: local
        val begin = e.start.dateTime().atZone(zone).toInstant().toEpochMilli()
        val end = e.effectiveEnd.let { t -> t.dateTime().atZone(if (e.allDay) ZoneOffset.UTC else t.zone ?: zone).toInstant().toEpochMilli() }
        val description = listOfNotNull(e.description, e.url?.takeIf { e.description?.contains(it) != true }).joinToString("\n\n").ifBlank { null }
        return Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, e.allDay)
            .putExtra(CalendarContract.Events.TITLE, e.title)
            .putExtra(CalendarContract.Events.EVENT_TIMEZONE, if (e.allDay) "UTC" else zone.id)
            .apply {
                e.location?.let { putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
                description?.let { putExtra(CalendarContract.Events.DESCRIPTION, it) }
                e.rrule?.let { putExtra(CalendarContract.Events.RRULE, it) }
            }
    }

    fun dial(number: String): Intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))

    fun sms(number: String): Intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))

    fun email(address: String): Intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", address, null))

    fun map(address: CardAddress): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(address.oneLine())))

    fun map(place: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(place)))

    /** Webadresse öffnen; ohne Schema mit https://. Andere Schemata (intent:, file: …) aus fremden Karten nie – null. */
    fun web(url: String): Intent? {
        val trimmed = url.trim()
        // „example.com:8080/…“ hat kein Schema, nur einen Port.
        val scheme = Regex("^([a-zA-Z][a-zA-Z0-9+-]*):(?!\\d)").find(trimmed)?.groupValues?.get(1)?.lowercase()
        val target = when {
            scheme == null -> "https://$trimmed"
            scheme == "http" || scheme == "https" -> trimmed
            else -> return null
        }
        return Intent(Intent.ACTION_VIEW, Uri.parse(target))
    }
}
