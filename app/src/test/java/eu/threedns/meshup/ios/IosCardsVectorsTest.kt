package eu.threedns.meshup.ios

import eu.threedns.meshup.cards.CalendarEvent
import eu.threedns.meshup.cards.CardAddress
import eu.threedns.meshup.cards.CardField
import eu.threedns.meshup.cards.CardName
import eu.threedns.meshup.cards.ContactCard
import eu.threedns.meshup.cards.EventTime
import eu.threedns.meshup.cards.ICal
import eu.threedns.meshup.cards.VCard
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Vectors/kotlin-cards.json: Kontakte und Termine teilen für den iOS-Core (CardShareVectorTests.swift) – eine vCard 3.0 mit
 * Arten, eigenen Bezeichnungen, Adresse, Geburtstag und Foto wie VCard.write, die VTIMEZONE einiger Zonen wie ICal.vtimezone
 * und ein wiederkehrender Termin mit Zone wie ICal.write. Umgekehrt liest [iosCardsOpenOnAndroid] die vCard und die Termine
 * des iOS-Cores (Vectors/ios-cards.json) mit VCard.parse und ICal.parse.
 */
class IosCardsVectorsTest {
    private val dir = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors")

    /** Ein „JPEG“ (die Kennung reicht beiden Seiten): FF D8 FF, dann 0, 7, 14 … */
    private val photo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(120) { (it * 7).toByte() }

    private val cards = listOf(
        ContactCard(
            formattedName = "Dr. Erika Musterfrau",
            name = CardName(family = "Musterfrau", given = "Erika", prefix = "Dr."),
            organization = "3DNS; Labor",
            department = "Entwicklung",
            title = "Leiterin",
            phones = listOf(CardField("+49 170 1234567", setOf("cell")), CardField("+49 30 765432", setOf("home", "fax")), CardField("0800 1111", label = "Hotline")),
            emails = listOf(CardField("erika@example.org", setOf("work")), CardField("e.m@example.net")),
            addresses = listOf(CardAddress(street = "Hauptstr. 1\nHinterhaus", locality = "Berlin", postalCode = "10115", country = "Deutschland", types = setOf("home"))),
            urls = listOf(CardField("https://example.org/erika")),
            birthday = "1990-05-17",
            photo = photo,
        ),
        ContactCard(formattedName = "Max"),
    )

    private val berlin = ZoneId.of("Europe/Berlin")
    private val event = CalendarEvent(
        title = "Teamtreffen, wöchentlich",
        start = EventTime(LocalDate.of(2026, 10, 5), LocalTime.of(9, 30), berlin),
        end = EventTime(LocalDate.of(2026, 10, 5), LocalTime.of(10, 15), berlin),
        location = "Raum 3",
        description = "Agenda:\nPunkt 1; Punkt 2",
        rrule = "FREQ=WEEKLY;BYDAY=MO;COUNT=4",
        uid = "vector@meshup",
    )
    private val now = Instant.ofEpochSecond(1_790_000_000)

    @Test
    fun cardsVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-cards.json", vectors())

    private fun vectors(): JsonObject = buildJsonObject {
        put("photo", photo.toHex())
        put("vcard", VCard.write(cards))
        putJsonObject("vtimezones") {
            for (zone in listOf("Europe/Berlin", "America/New_York", "Australia/Sydney", "Europe/London", "Asia/Tokyo", "America/Sao_Paulo")) {
                put(zone, ICal.vtimezone(ZoneId.of(zone), 2026).joinToString("\n"))
            }
        }
        put("ics", ICal.write(event, now))
        put("now", now.epochSecond)
        put("start", event.start.instant(ZoneOffset.UTC).epochSecond)
        put("end", event.end!!.instant(ZoneOffset.UTC).epochSecond)
    }

    /** vCard und Termine vom iOS-Core (CardShareVectorTests.testIosCardsForAndroid): Android liest sie wie eigene. */
    @Test
    fun iosCardsOpenOnAndroid() {
        val file = File(dir, "ios-cards.json")
        if (!file.exists()) return
        val o = Json.parseToJsonElement(file.readText()).jsonObject
        fun str(key: String) = o.getValue(key).jsonPrimitive.content
        fun long(key: String) = o.getValue(key).jsonPrimitive.content.toLong()

        val read = VCard.parse(str("vcard"))
        assertEquals(2, read.size)
        val c = read[0]
        assertEquals("Dr. Erika Musterfrau", c.formattedName)
        assertEquals(CardName(family = "Musterfrau", given = "Erika", prefix = "Dr."), c.name)
        assertEquals("3DNS; Labor", c.organization)
        assertEquals("Entwicklung", c.department)
        assertEquals("Leiterin", c.title)
        assertEquals(listOf("+49 170 1234567", "+49 30 765432", "0800 1111"), c.phones.map { it.value })
        assertEquals(setOf("cell"), c.phones[0].types)
        assertEquals(setOf("home", "fax"), c.phones[1].types)
        assertEquals("Hotline", c.phones[2].label)
        assertEquals(listOf("erika@example.org", "e.m@example.net"), c.emails.map { it.value })
        assertEquals(setOf("work"), c.emails[0].types)
        assertEquals("Hauptstr. 1\nHinterhaus", c.addresses.single().street)
        assertEquals("10115", c.addresses.single().postalCode)
        assertEquals(setOf("home"), c.addresses.single().types)
        assertEquals(listOf("https://example.org/erika"), c.urls.map { it.value })
        assertEquals("1990-05-17", c.birthday)
        assertArrayEquals(str("photo").hexToBytes(), c.photo)
        assertEquals("Max", read[1].formattedName)
        assertNull(read[1].photo)

        // Mit Zone: Ortszeit mit TZID, die Serie samt COUNT.
        val e = ICal.parse(str("ics")).single()
        assertEquals("Teamtreffen, wöchentlich", e.title)
        assertEquals(berlin, e.start.zone)
        assertEquals(LocalTime.of(9, 30), e.start.time)
        assertEquals(long("start"), e.start.instant(ZoneOffset.UTC).epochSecond)
        assertEquals(long("end"), e.end!!.instant(ZoneOffset.UTC).epochSecond)
        assertEquals("Raum 3", e.location)
        assertEquals("Agenda:\nPunkt 1; Punkt 2", e.description)
        assertEquals("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE;COUNT=3", e.rrule)
        // Dieselbe VTIMEZONE unter fremdem Namen ergibt dieselben Abweichungen.
        val foreign = ICal.parse(str("ics").replace("Europe/Berlin", "Fremd")).single()
        assertEquals(long("start"), foreign.start.instant(ZoneOffset.UTC).epochSecond)
        val summer = ICal.parse(str("icsSummer").replace("Europe/Berlin", "Fremd")).single()
        assertEquals(long("summerStart"), summer.start.instant(ZoneOffset.UTC).epochSecond)

        // Ohne Zone in UTC, ganztägig als Datum.
        val utc = ICal.parse(str("icsUtc")).single()
        assertEquals(long("utcStart"), utc.start.instant(ZoneOffset.UTC).epochSecond)
        val allDay = ICal.parse(str("icsAllDay")).single()
        assertEquals(true, allDay.allDay)
        assertEquals(LocalDate.parse(str("allDayStart")), allDay.start.date)
        assertEquals(LocalDate.parse(str("allDayEnd")), allDay.end!!.date)
        assertEquals("FREQ=YEARLY;UNTIL=20300101", allDay.rrule)
    }
}
