package eu.threedns.meshup.cards

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class VCardTest {
    /** Kleinstes gültiges JPEG-Gerüst (Kopf genügt für die Erkennung). */
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(600) { (it * 7).toByte() } +
        byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    @Test
    fun `vCard 3_0 mit Umlauten, Escapes, gefalteten Zeilen und mehreren Nummern`() {
        val text = """
            BEGIN:VCARD
            VERSION:3.0
            N:Müller;Jürgen;Peter;Dr.;
            FN:Dr. Jürgen Müller
            ORG:Bäckerei Müller\, Söhne GmbH;Vertrieb
            TITLE:Geschäftsführer
            TEL;TYPE=CELL:+49 170 1234567
            TEL;TYPE=WORK,VOICE:+49 30 987654
            TEL;TYPE=CELL:+49 170 1234567
            TEL;TYPE=HOME,FAX:030 111
            EMAIL;TYPE=INTERNET,WORK:juergen@baeckerei.example
            ADR;TYPE=WORK:;;Hauptstraße 5\, Hinterhaus;Berlin;;10115;Deutschland
            URL:https://bäckerei.example
            BDAY:1971-02-28
            NOTE:Erste Zeile\nZweite Zeile mit \; Semikolon und Backslash \\ – lange Not
             iz, die gefaltet wurde.
            END:VCARD
        """.trimIndent().replace("\n", "\r\n")
        val card = VCard.parse(text).single()
        assertEquals("Dr. Jürgen Müller", card.formattedName)
        assertEquals(CardName("Müller", "Jürgen", "Peter", "Dr.", ""), card.name)
        assertEquals("Bäckerei Müller, Söhne GmbH", card.organization)
        assertEquals("Vertrieb", card.department)
        assertEquals("Bäckerei Müller, Söhne GmbH, Vertrieb", card.company)
        assertEquals("Geschäftsführer", card.title)
        // Doppelte Nummer nur einmal; Reihenfolge bleibt.
        assertEquals(listOf("+49 170 1234567", "+49 30 987654", "030 111"), card.phones.map { it.value })
        assertEquals(setOf("cell"), card.phones[0].types)
        assertEquals(setOf("work"), card.phones[1].types)
        assertEquals(setOf("home", "fax"), card.phones[2].types)
        assertEquals("juergen@baeckerei.example", card.emails.single().value)
        assertEquals(setOf("work"), card.emails.single().types)
        val adr = card.addresses.single()
        assertEquals("Hauptstraße 5, Hinterhaus", adr.street)
        assertEquals("Hauptstraße 5, Hinterhaus, 10115 Berlin, Deutschland", adr.oneLine())
        assertEquals("https://bäckerei.example", card.urls.single().value)
        assertEquals("1971-02-28", card.birthday)
        assertEquals("Erste Zeile\nZweite Zeile mit ; Semikolon und Backslash \\ – lange Notiz, die gefaltet wurde.", card.note)
        assertEquals("+49 170 1234567", card.primary)
        assertEquals(5, card.moreCount)
    }

    @Test
    fun `vCard 2_1 mit Quoted-Printable, weichen Umbrüchen und nackten Parametern`() {
        val text = "BEGIN:VCARD\r\n" +
            "VERSION:2.1\r\n" +
            "N;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:Sch=C3=B6n;G=C3=BCnter;;;\r\n" +
            "TEL;CELL;VOICE:+4915112345678\r\n" +
            "TEL;WORK:+49 89 123\r\n" +
            "NOTE;ENCODING=QUOTED-PRINTABLE;CHARSET=UTF-8:Gr=C3=BC=C3=9Fe aus M=C3=BCnchen=0A=\r\n" +
            "zweite Zeile\r\n" +
            "END:VCARD\r\n"
        val card = VCard.parse(text).single()
        // Ohne FN: Name aus N.
        assertEquals("Günter Schön", card.formattedName)
        assertEquals(listOf("+4915112345678", "+49 89 123"), card.phones.map { it.value })
        assertEquals(setOf("cell"), card.phones[0].types)
        assertEquals(setOf("work"), card.phones[1].types)
        assertEquals("Grüße aus München\nzweite Zeile", card.note)
    }

    @Test
    fun `vCard 4_0 mit TYPE-Liste, PREF, tel-Adresse und Foto als data-URI`() {
        val b64 = Base64.getEncoder().encodeToString(jpeg)
        val text = "BEGIN:VCARD\nVERSION:4.0\nFN:Erika Musterfrau\n" +
            "TEL;VALUE=uri;TYPE=\"voice,home\":tel:+49-30-555\n" +
            "TEL;VALUE=uri;PREF=1;TYPE=\"cell,voice\":tel:+49-170-555;ext=12\n" +
            "EMAIL;PREF=1:erika@example.org\n" +
            "PHOTO:data:image/jpeg;base64,$b64\n" +
            "BDAY:--0412\n" +
            "END:VCARD\n"
        val card = VCard.parse(text).single()
        // Bevorzugte Nummer zuerst, „pref“ selbst taucht nicht als Art auf.
        assertEquals(listOf("+49-170-555 ext. 12", "+49-30-555"), card.phones.map { it.value })
        assertEquals(setOf("cell"), card.phones[0].types)
        assertEquals(setOf("home"), card.phones[1].types)
        assertEquals(emptySet<String>(), card.emails.single().types)
        assertArrayEquals(jpeg, card.photo)
        assertEquals("--04-12", card.birthday)
    }

    @Test
    fun `Bezeichnungen nach Apple-Art`() {
        val text = "BEGIN:VCARD\nVERSION:3.0\nFN:Tim\n" +
            "item1.TEL:+1 555 0100\nitem1.X-ABLabel:_\$!<Mobile>!\$_\n" +
            "item2.TEL:+1 555 0101\nitem2.X-ABLabel:Büro Hamburg\n" +
            "item3.ADR:;;1 Infinite Loop;Cupertino;CA;95014;USA\nitem3.X-ABLabel:_\$!<Work>!\$_\n" +
            "BDAY:1604-03-01\nEND:VCARD\n"
        val card = VCard.parse(text).single()
        assertEquals(setOf("cell"), card.phones[0].types)
        assertNull(card.phones[0].label)
        assertEquals("Büro Hamburg", card.phones[1].label)
        assertEquals(setOf("work"), card.addresses.single().types)
        // 1604 heißt bei Apple „ohne Jahr“.
        assertEquals("--03-01", card.birthday)
    }

    @Test
    fun `mehrere Karten, eingebettete AGENT-Karte wird übersprungen, Müll dazwischen schadet nicht`() {
        val text = "Hallo\nBEGIN:VCARD\nVERSION:2.1\nFN:Eins\nAGENT:\nBEGIN:VCARD\nFN:Agent\nEND:VCARD\nTEL:1\nEND:VCARD\n" +
            "kaputte Zeile ohne Doppelpunkt\n" +
            "BEGIN:VCARD\nVERSION:3.0\nFN:Zwei\nEMAIL:zwei@example.com\nEND:VCARD\n"
        val cards = VCard.parse(text)
        assertEquals(listOf("Eins", "Zwei"), cards.map { it.formattedName })
        assertEquals("1", cards[0].phones.single().value)
    }

    @Test
    fun `leerer oder fremder Text ergibt keine Karte`() {
        assertTrue(VCard.parse("").isEmpty())
        assertTrue(VCard.parse("BEGIN:VCALENDAR\nEND:VCALENDAR").isEmpty())
        // Karte ganz ohne Namen und Angaben.
        assertTrue(VCard.parse("BEGIN:VCARD\nVERSION:3.0\nEND:VCARD").isEmpty())
    }

    @Test
    fun `Schreiben und wieder Lesen ergibt dieselbe Karte – mit Foto und Sonderzeichen`() {
        val card = ContactCard(
            formattedName = "Zoë O'Brien; \"die Dritte\", 🎉",
            name = CardName(family = "O'Brien", given = "Zoë"),
            organization = "Firma, mit Komma",
            department = "Abteilung; mit Semikolon",
            title = "Back\\slash",
            phones = listOf(CardField("+49 170 1", setOf("cell")), CardField("+49 30 2", setOf("work", "fax")), CardField("+49 40 3", label = "Ferienhaus")),
            emails = listOf(CardField("zoe@example.com", setOf("home"))),
            addresses = listOf(CardAddress(street = "Straße 1\nHinterhof", locality = "Köln", postalCode = "50667", country = "Deutschland", types = setOf("home"))),
            urls = listOf(CardField("https://example.com/a,b;c")),
            birthday = "--12-24",
            note = "Zeile 1\nZeile 2",
            photo = jpeg,
        )
        val text = VCard.write(listOf(card, card.copy(formattedName = "Zweite", photo = null)))
        // Gefaltet: keine Zeile über 75 Byte.
        text.split("\r\n").forEach { assertTrue("zu lang: $it", it.toByteArray().size <= 75) }
        val back = VCard.parse(text)
        assertEquals(2, back.size)
        assertEquals(card.copy(photo = null), back[0].copy(photo = null))
        assertArrayEquals(jpeg, back[0].photo)
        assertEquals("Zweite", back[1].formattedName)
        assertNull(back[1].photo)
    }

    @Test
    fun `Falten trennt keine Zeichen aus mehreren Bytes`() {
        val name = "Ä".repeat(60) + "😀".repeat(30)
        val text = VCard.write(listOf(ContactCard(formattedName = name, phones = listOf(CardField("1")))))
        val lines = text.split("\r\n")
        lines.forEach { assertTrue(it.toByteArray().size <= 75) }
        // Jede Zeile für sich gültiges UTF-8 (sonst wären beim Zerlegen Ersatzzeichen entstanden).
        lines.forEach { assertTrue(!String(it.toByteArray(), Charsets.UTF_8).contains('�')) }
        assertEquals(name, VCard.parse(text).single().formattedName)
    }

    @Test
    fun `Fotos aus dem Netz werden nie geladen, zu große oder kaputte verworfen`() {
        val remote = "BEGIN:VCARD\nVERSION:3.0\nFN:A\nPHOTO;VALUE=URI:https://example.com/a.jpg\nEND:VCARD"
        assertNull(VCard.parse(remote).single().photo)
        val big = Base64.getEncoder().encodeToString(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(VCard.MAX_PHOTO_BYTES))
        assertNull(VCard.parse("BEGIN:VCARD\nFN:A\nPHOTO;ENCODING=b;TYPE=JPEG:$big\nEND:VCARD").single().photo)
        assertNull(VCard.parse("BEGIN:VCARD\nFN:A\nPHOTO;ENCODING=b;TYPE=JPEG:bm9jaCBrZWluIEJpbGQ=\nEND:VCARD").single().photo)
    }

    @Test(timeout = 20_000)
    fun `Zehntausende winzige Fortsetzungen halten das Lesen nicht auf`() {
        val rest = " =\n".repeat(170_000)
        assertEquals(emptyList<ContactCard>(), VCard.parse("BEGIN:VCARD\nVERSION:2.1\nNOTE;ENCODING$rest\nEND:VCARD"))
        val card = VCard.parse("BEGIN:VCARD\nVERSION:2.1\nFN:Anna\nNOTE;ENCODING=QUOTED-PRINTABLE:a=\n" + "b=\n".repeat(170_000) + "c\nEND:VCARD").single()
        assertEquals("Anna", card.formattedName)
        assertTrue(card.note!!.startsWith("abbb"))
    }

    @Test
    fun `Dateien in Windows-1252 werden trotzdem richtig gelesen`() {
        val latin = "BEGIN:VCARD\r\nVERSION:2.1\r\nFN:Jörg Weiß\r\nEND:VCARD\r\n".toByteArray(charset("windows-1252"))
        assertEquals("Jörg Weiß", VCard.parse(ContentLines.decode(latin)).single().formattedName)
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "BEGIN:VCARD\nFN:Ölf\nEND:VCARD".toByteArray()
        assertEquals("Ölf", VCard.parse(ContentLines.decode(bom)).single().formattedName)
    }
}
