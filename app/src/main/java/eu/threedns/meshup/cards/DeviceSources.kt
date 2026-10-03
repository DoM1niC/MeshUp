package eu.threedns.meshup.cards

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * Hat MeshUp schon nach Adressbuch bzw. Kalender gefragt? Ist dann keine Begründung mehr vorgesehen
 * (shouldShowRequestPermissionRationale), fragt Android nicht mehr – es bleiben die App-Einstellungen.
 */
class CardAccess(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("cards", Context.MODE_PRIVATE)

    var contactsAsked: Boolean
        get() = prefs.getBoolean("contacts_asked", false)
        set(value) = prefs.edit().putBoolean("contacts_asked", value).apply()

    var calendarAsked: Boolean
        get() = prefs.getBoolean("calendar_asked", false)
        set(value) = prefs.edit().putBoolean("calendar_asked", value).apply()

    companion object {
        fun granted(context: Context, permission: String): Boolean =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}

/** Eintrag der Kontaktauswahl: Name, Vorschaubild, erste Nummer bzw. E-Mail – und alles, wonach sich suchen lässt. */
data class DeviceContact(val id: Long, val name: String, val photoUri: String?, val subtitle: String?, val search: String)

/**
 * Das Adressbuch fürs Teilen – nur mit READ_CONTACTS (gefragt erst beim Antippen von „Kontakt“). Ohne Erlaubnis geht ein
 * einzelner Kontakt über die Kontakte-App ([picked], mit Lesezugriff nur auf diese eine Nummer).
 */
object DeviceContacts {
    private const val TAG = "DeviceContacts"

    fun canRead(context: Context): Boolean = CardAccess.granted(context, Manifest.permission.READ_CONTACTS)

    /** Alle Kontakte mit Namen, alphabetisch; Fehler (Erlaubnis entzogen) ergeben eine leere Liste. */
    suspend fun list(context: Context): List<DeviceContact> = withContext(Dispatchers.IO) {
        if (!canRead(context)) return@withContext emptyList()
        val resolver = context.contentResolver
        // Je Kontakt erst die Nummern, dann die E-Mail-Adressen (die erste steht unter dem Namen).
        val phones = HashMap<Long, MutableList<String>>()
        val emails = HashMap<Long, MutableList<String>>()
        runCatching {
            resolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data.CONTACT_ID, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1, ContactsContract.Data.IS_PRIMARY),
                "${ContactsContract.Data.MIMETYPE} IN (?, ?)",
                arrayOf(CommonDataKinds.Phone.CONTENT_ITEM_TYPE, CommonDataKinds.Email.CONTENT_ITEM_TYPE),
                "${ContactsContract.Data.IS_PRIMARY} DESC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val value = c.getString(2)?.trim().orEmpty()
                    if (value.isEmpty()) continue
                    val target = if (c.getString(1) == CommonDataKinds.Phone.CONTENT_ITEM_TYPE) phones else emails
                    target.getOrPut(c.getLong(0)) { mutableListOf() } += value
                }
            }
        }.onFailure { Log.w(TAG, "Nummern nicht lesbar", it) }
        val details = (phones.keys + emails.keys).associateWith { phones[it].orEmpty() + emails[it].orEmpty() }
        runCatching {
            resolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY, ContactsContract.Contacts.PHOTO_THUMBNAIL_URI),
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} IS NOT NULL",
                null,
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE LOCALIZED ASC",
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val name = c.getString(1)?.trim().orEmpty()
                        if (name.isEmpty()) continue
                        val values = details[id].orEmpty()
                        add(DeviceContact(id, name, c.getString(2), values.firstOrNull(), (listOf(name) + values).joinToString("\n")))
                    }
                }
            }.orEmpty()
        }.getOrElse {
            Log.w(TAG, "Adressbuch nicht lesbar", it)
            emptyList()
        }
    }

    /** Ein Kontakt mit allem, was sich teilen lässt (ohne Notizen – die sind privat); Foto verkleinert. */
    suspend fun load(context: Context, id: Long): ContactCard? = withContext(Dispatchers.IO) {
        if (!canRead(context)) return@withContext null
        val resolver = context.contentResolver
        var name: String? = null
        var structured: CardName? = null
        val phones = ArrayList<CardField>()
        val emails = ArrayList<CardField>()
        val addresses = ArrayList<CardAddress>()
        val urls = ArrayList<CardField>()
        var organization: String? = null
        var department: String? = null
        var title: String? = null
        var birthday: String? = null
        val columns = arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DISPLAY_NAME_PRIMARY) + (1..10).map { "data$it" }
        runCatching {
            resolver.query(ContactsContract.Data.CONTENT_URI, columns, "${ContactsContract.Data.CONTACT_ID} = ?", arrayOf(id.toString()), "${ContactsContract.Data.IS_PRIMARY} DESC")?.use { c ->
                while (c.moveToNext()) {
                    fun d(i: Int): String = c.getString(1 + i)?.trim().orEmpty()
                    if (name == null) name = c.getString(1)?.trim()
                    when (c.getString(0)) {
                        CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE ->
                            structured = CardName(family = d(3), given = d(2), additional = d(5), prefix = d(4), suffix = d(6)).takeIf { !it.isEmpty }
                        CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> d(1).takeIf { it.isNotEmpty() }?.let { phones += CardField(it, phoneTypes(d(2).toIntOrNull()), customLabel(d(2), d(3))) }
                        CommonDataKinds.Email.CONTENT_ITEM_TYPE -> d(1).takeIf { it.isNotEmpty() }?.let { emails += CardField(it, simpleTypes(d(2).toIntOrNull()), customLabel(d(2), d(3))) }
                        CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> {
                            val a = CardAddress(poBox = d(5), extended = d(6), street = d(4), locality = d(7), region = d(8), postalCode = d(9), country = d(10), types = simpleTypes(d(2).toIntOrNull()), label = customLabel(d(2), d(3)))
                            // Nur die formatierte Adresse gespeichert: in die Straße.
                            addresses += if (a.isEmpty && d(1).isNotEmpty()) a.copy(street = d(1)) else a
                        }
                        CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                            organization = organization ?: d(1).ifEmpty { null }
                            title = title ?: d(4).ifEmpty { null }
                            department = department ?: d(5).ifEmpty { null }
                        }
                        CommonDataKinds.Website.CONTENT_ITEM_TYPE -> d(1).takeIf { it.isNotEmpty() }?.let { urls += CardField(it) }
                        CommonDataKinds.Event.CONTENT_ITEM_TYPE -> if (d(2).toIntOrNull() == CommonDataKinds.Event.TYPE_BIRTHDAY) birthday = birthdayOf(d(1))
                    }
                }
            }
        }.onFailure { Log.w(TAG, "Kontakt $id nicht lesbar", it) }
        val display = name?.ifEmpty { null } ?: structured?.display() ?: return@withContext null
        val photo = runCatching {
            ContactsContract.Contacts.openContactPhotoInputStream(resolver, ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, id), true)?.use { it.readBytes() }
        }.getOrNull()?.let(CardPhotos::shrink)
        ContactCard(
            formattedName = display,
            name = structured,
            organization = organization,
            department = department,
            title = title,
            phones = phones.distinctBy { it.value.filter { ch -> ch.isDigit() || ch == '+' } },
            emails = emails.distinctBy { it.value.lowercase() },
            addresses = addresses.filter { !it.isEmpty }.distinct(),
            urls = urls.distinctBy { it.value },
            birthday = birthday,
            photo = photo,
        )
    }

    /**
     * Ohne Erlaubnis aus der Kontakte-App gewählt (ACTION_PICK auf Telefonnummern): Android gibt Lesezugriff nur auf
     * diesen einen Eintrag – Name und die gewählte Nummer.
     */
    suspend fun picked(context: Context, uri: Uri): ContactCard? = withContext(Dispatchers.IO) {
        Log.i(TAG, "Aus der Kontakte-App gewählt: $uri")
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(CommonDataKinds.Phone.DISPLAY_NAME, CommonDataKinds.Phone.NUMBER, CommonDataKinds.Phone.TYPE, CommonDataKinds.Phone.LABEL),
                null,
                null,
                null,
            )?.use { c ->
                if (!c.moveToFirst()) {
                    Log.w(TAG, "Gewählter Kontakt: keine Zeile")
                    return@use null
                }
                val number = c.getString(1)?.trim().orEmpty()
                val name = c.getString(0)?.trim()?.ifEmpty { null } ?: number.ifEmpty { return@use null }
                val type = c.getInt(2)
                ContactCard(
                    formattedName = name,
                    phones = listOfNotNull(number.takeIf { it.isNotEmpty() }?.let { CardField(it, phoneTypes(type), customLabel(type.toString(), c.getString(3).orEmpty())) }),
                )
            }
        }.onFailure { Log.w(TAG, "Gewählter Kontakt nicht lesbar", it) }.getOrNull()
    }

    private fun phoneTypes(type: Int?): Set<String> = when (type) {
        CommonDataKinds.Phone.TYPE_HOME -> setOf("home")
        CommonDataKinds.Phone.TYPE_MOBILE -> setOf("cell")
        CommonDataKinds.Phone.TYPE_WORK -> setOf("work")
        CommonDataKinds.Phone.TYPE_FAX_WORK -> setOf("work", "fax")
        CommonDataKinds.Phone.TYPE_FAX_HOME -> setOf("home", "fax")
        CommonDataKinds.Phone.TYPE_OTHER_FAX -> setOf("fax")
        CommonDataKinds.Phone.TYPE_PAGER, CommonDataKinds.Phone.TYPE_WORK_PAGER -> setOf("pager")
        CommonDataKinds.Phone.TYPE_MAIN, CommonDataKinds.Phone.TYPE_COMPANY_MAIN -> setOf("main")
        CommonDataKinds.Phone.TYPE_WORK_MOBILE -> setOf("work", "cell")
        CommonDataKinds.Phone.TYPE_OTHER -> setOf("other")
        else -> emptySet()
    }

    /** Arten von E-Mail- und Postanschriften: privat, geschäftlich, sonstige. */
    private fun simpleTypes(type: Int?): Set<String> = when (type) {
        1 -> setOf("home")
        2 -> setOf("work")
        3 -> setOf("other")
        else -> emptySet()
    }

    /** Eigene Bezeichnung (TYPE_CUSTOM = 0). */
    private fun customLabel(type: String, label: String): String? = label.takeIf { type == "0" && it.isNotBlank() }

    /** Geburtstag der Kontakte-App: „1990-01-31“ oder ohne Jahr „--01-31“. */
    private fun birthdayOf(raw: String): String? {
        Regex("^(\\d{4})-(\\d{2})-(\\d{2})").find(raw)?.let { return it.value }
        Regex("^--(\\d{2})-(\\d{2})").find(raw)?.let { return it.value }
        return null
    }
}

/** Ein Vorkommen eines Termins im Kalender (wiederkehrende einzeln), wie es die Auswahl zeigt. */
data class DeviceEvent(
    val eventId: Long,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val title: String,
    val location: String?,
    val description: String?,
    val color: Int,
    val timeZone: String?,
    val rrule: String?,
)

/** Kommende Termine aus dem Kalender – nur mit READ_CALENDAR (gefragt erst beim Antippen von „Termin“). */
object DeviceCalendar {
    private const val TAG = "DeviceCalendar"
    private const val LIMIT = 500

    fun canRead(context: Context): Boolean = CardAccess.granted(context, Manifest.permission.READ_CALENDAR)

    /** Termine zwischen [from] und [to] (ms), nach Beginn sortiert, abgesagte nicht. */
    suspend fun upcoming(context: Context, from: Long, to: Long): List<DeviceEvent> = withContext(Dispatchers.IO) {
        if (!canRead(context)) return@withContext emptyList()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from)
            ContentUris.appendId(it, to)
        }.build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.DISPLAY_COLOR,
            CalendarContract.Instances.EVENT_TIMEZONE,
            CalendarContract.Instances.RRULE,
            CalendarContract.Instances.STATUS,
        )
        runCatching {
            context.contentResolver.query(uri, projection, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                buildList {
                    while (c.moveToNext() && size < LIMIT) {
                        if (!c.isNull(10) && c.getInt(10) == CalendarContract.Events.STATUS_CANCELED) continue
                        add(
                            DeviceEvent(
                                eventId = c.getLong(0),
                                begin = c.getLong(1),
                                end = c.getLong(2),
                                allDay = c.getInt(3) != 0,
                                title = c.getString(4)?.trim().orEmpty(),
                                location = c.getString(5)?.trim()?.ifEmpty { null },
                                description = c.getString(6)?.trim()?.ifEmpty { null },
                                color = c.getInt(7),
                                timeZone = c.getString(8),
                                rrule = c.getString(9)?.trim()?.ifEmpty { null },
                            ),
                        )
                    }
                }
            }.orEmpty()
        }.getOrElse {
            Log.w(TAG, "Kalender nicht lesbar", it)
            emptyList()
        }
    }

    /**
     * Ein gewähltes Vorkommen als Termin zum Senden. Mit [repeat] beginnt die Serie bei diesem Vorkommen (RRULE bleibt;
     * ein COUNT zählt dann nur die übrigen), sonst geht nur dieses eine.
     */
    suspend fun toEvent(context: Context, e: DeviceEvent, repeat: Boolean): CalendarEvent = withContext(Dispatchers.IO) {
        val rrule = e.rrule?.takeIf { repeat }?.let { adjustedRule(context, e, it) }
        if (e.allDay) {
            // Ganztägig: im Kalender um Mitternacht UTC, Ende ausschließlich.
            val start = Instant.ofEpochMilli(e.begin).atZone(ZoneOffset.UTC).toLocalDate()
            val end = Instant.ofEpochMilli(e.end).atZone(ZoneOffset.UTC).toLocalDate().takeIf { it.isAfter(start) } ?: start.plusDays(1)
            return@withContext CalendarEvent(e.title, EventTime(start), EventTime(end), e.location, e.description, rrule = rrule)
        }
        val zone = e.timeZone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
        fun at(ms: Long): EventTime {
            val t = Instant.ofEpochMilli(ms).atZone(zone)
            // Ohne Sekunden – Kalender speichern manchmal krumme Werte.
            return EventTime(t.toLocalDate(), t.toLocalTime().truncatedTo(ChronoUnit.MINUTES), zone)
        }
        CalendarEvent(e.title, at(e.begin), at(e.end).takeIf { e.end > e.begin }, e.location, e.description, rrule = rrule)
    }

    /** RRULE ab diesem Vorkommen: COUNT auf die übrigen Vorkommen setzen (UNTIL und endlose Serien bleiben). */
    private fun adjustedRule(context: Context, e: DeviceEvent, rule: String): String? {
        val parts = rule.uppercase().split(';').filter { it.isNotBlank() }
        val count = parts.firstOrNull { it.startsWith("COUNT=") } ?: return rule.uppercase()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, e.begin)
            ContentUris.appendId(it, e.begin + 100L * 366 * 24 * 3600_000L)
        }.build()
        val left = runCatching {
            context.contentResolver.query(uri, arrayOf(CalendarContract.Instances._ID), "${CalendarContract.Instances.EVENT_ID} = ?", arrayOf(e.eventId.toString()), null)
                ?.use { it.count }
        }.getOrNull() ?: return null
        if (left <= 1) return null
        return parts.map { if (it == count) "COUNT=$left" else it }.joinToString(";")
    }
}
