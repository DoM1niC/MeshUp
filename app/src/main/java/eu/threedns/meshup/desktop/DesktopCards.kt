package eu.threedns.meshup.desktop

import android.util.Base64
import eu.threedns.meshup.cards.CardReader
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.cards.EventFormat
import eu.threedns.meshup.cards.ParsedCard
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.util.Strings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneId

/**
 * Kontakte und Termine für den Computer (Feld „card“ im Nachrichten-JSON) – schon gelesen, damit er weder vCard noch
 * iCalendar selbst versteht. Dabei sind Karten-Nachrichten und .vcf-/.ics-Dateien (file = true; speichern und öffnen
 * dann über die gewohnten Datei-Wege). Ältere Computer kennen das Feld nicht und zeigen den Text der Nachricht.
 *
 *  - Kontakte: `{type: "contact", file, contacts: [{name, org, title, phones: [{value, label}], emails, addresses, urls,
 *    birthday, note, photo (JPEG, Base64)}]}`
 *  - Termin: `{type: "event", file, event: {title, allDay, start, end (ms), startDate, endDate (ganztägig, Ende
 *    ausschließlich), zone (IANA bzw. null = schwebend), location, description, url, repeat (lesbar)}}`
 */
internal object DesktopCards {
    /** Größere Fotos bleiben beim Handy. */
    private const val MAX_PHOTO = 32 * 1024

    suspend fun forMessage(m: MessageEntity, file: FileStatus?, transfers: FileTransfers): JsonObject? {
        if (m.deleted) return null
        return when {
            m.kind == MessageKind.CONTACT || m.kind == MessageKind.EVENT -> m.mediaPath?.let { CardReader.message(it, m.kind) }?.let { json(it, file = false) }
            m.kind == MessageKind.FILE && file != null && (file.complete || file.own) && Cards.isCardFile(file.name, file.mime, file.size) ->
                CardReader.file(transfers, file.fileId, file.name, file.mime, file.size)?.let { json(it, file = true) }
            else -> null
        }
    }

    fun json(card: ParsedCard, file: Boolean): JsonObject {
        val texts = AppTexts
        val event = card.event
        if (card.kind == MessageKind.CONTACT || event == null) {
            return obj(
                "type" to "contact",
                "file" to file,
                "contacts" to JsonArray(
                    card.contacts.map { c ->
                        obj(
                            "name" to c.formattedName,
                            "org" to c.company,
                            "title" to c.title,
                            "phones" to JsonArray(c.phones.map { obj("value" to it.value, "label" to Cards.phoneLabel(it, texts)) }),
                            "emails" to JsonArray(c.emails.map { obj("value" to it.value, "label" to Cards.emailLabel(it, texts)) }),
                            "addresses" to JsonArray(c.addresses.map { a -> obj("value" to a.oneLine(), "lines" to JsonArray(a.lines().map(::JsonPrimitive)), "label" to Cards.addressLabel(a, texts)) }),
                            "urls" to JsonArray(c.urls.map { obj("value" to it.value, "label" to Cards.urlLabel(it, texts)) }),
                            "birthday" to c.birthday,
                            "note" to c.note,
                            "photo" to c.photo?.takeIf { it.size <= MAX_PHOTO }?.let { Base64.encodeToString(it, Base64.NO_WRAP) },
                        )
                    },
                ),
            )
        }
        val local = ZoneId.systemDefault()
        val end = event.effectiveEnd
        return obj(
            "type" to "event",
            "file" to file,
            "event" to obj(
                "title" to event.title,
                "allDay" to event.allDay,
                "start" to event.start.instant(local).toEpochMilli(),
                "end" to end.instant(local).toEpochMilli(),
                "startDate" to event.start.date.toString().takeIf { event.allDay },
                "endDate" to end.date.toString().takeIf { event.allDay },
                "zone" to event.start.zone?.id,
                "location" to event.location,
                "description" to event.description,
                "url" to event.url,
                "repeat" to event.rrule?.let { Cards.repeatText(it, texts, EventFormat(Strings.locale.value, local)) },
            ),
        )
    }

    /** Lesbarer Text einer Karten-Nachricht für Computer ohne Karten (wie ältere Versionen ihn bekommen). */
    suspend fun fallbackText(m: MessageEntity): String? {
        if (m.kind != MessageKind.CONTACT && m.kind != MessageKind.EVENT) return null
        val card = m.mediaPath?.let { CardReader.message(it, m.kind) } ?: return Cards.preview(m.kind, m.text, AppTexts)
        return Cards.fallback(Cards.Prepared(card.kind, card.data, m.text.orEmpty()), AppTexts, Strings.locale.value, ZoneId.systemDefault())
    }
}
