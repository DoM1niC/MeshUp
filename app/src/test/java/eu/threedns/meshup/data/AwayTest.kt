package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.mesh.protocol.AwayInfo
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Abwesenheit: Zeitraum, was gilt, wenn Meldungen durcheinander ankommen, und der Abgleich der eigenen Geräte. */
class AwayTest {
    private val hour = 3600_000L
    private val from = 1_800_000_000_000L
    private val until = from + 48 * hour

    @Test
    fun `gilt genau im Zeitraum`() {
        val a = Away.of(from, until, "Im Urlaub")!!
        assertFalse(a.activeAt(from - 1))
        assertTrue(a.activeAt(from))
        assertTrue(a.activeAt(until - 1))
        assertFalse(a.activeAt(until))
        assertTrue(a.overAt(until))
        // Die Anzeige zieht beim Beginn und beim Ende nach, danach nie wieder.
        assertEquals(from, a.nextChange(from - 5))
        assertEquals(until, a.nextChange(from))
        assertNull(a.nextChange(until))
    }

    @Test
    fun `ungültige Zeiträume gibt es nicht`() {
        assertNull(Away.of(0, until, ""))
        assertNull(Away.of(from, from, ""))
        assertNull(Away.of(until, from, ""))
        assertNull(Away.of(from, from + Away.MAX_SPAN_MS + 1, ""))
        assertNull(Away.of(Long.MAX_VALUE - 1, Long.MIN_VALUE, ""))
    }

    @Test
    fun `der Text bleibt klein und einzeilig`() {
        assertEquals("Bin weg bis bald", Away.of(from, until, "  Bin weg \n\n bis bald ")!!.text)
        assertEquals(Away.MAX_TEXT, Away.of(from, until, "x".repeat(500))!!.text.length)
        // Ein Emoji genau an der Grenze wird nicht halbiert.
        val cut = Away.of(from, until, "x".repeat(Away.MAX_TEXT - 1) + "🏖")!!.text
        assertFalse(cut.last().isSurrogate())
    }

    @Test
    fun `Abgleich der eigenen Geräte behält Kommas und Beendetes`() {
        val own = OwnAway(Away.of(from, until, "Weg, aber erreichbar: a,b,c"), 42)
        assertEquals(own, OwnAway.decode(own.encode()))
        val ended = OwnAway(null, 43)
        assertEquals(ended, OwnAway.decode(ended.encode()))
        assertEquals(OwnAway(Away(from, until, ""), 1), OwnAway.decode("1,$from,$until,"))
        for (bad in listOf("", "x", "-1", "1,2", "1,$until,$from,x", "1,a,b,c")) assertNull(bad, OwnAway.decode(bad))
    }

    @Test
    fun `Kontakte bekommen den Stand, nie Eingetragenes schweigt`() {
        assertNull(OwnAway().info())
        assertEquals(AwayInfo(version = 7), OwnAway(null, 7).info())
        assertEquals(AwayInfo(from, until, "x", 7), OwnAway(Away(from, until, "x"), 7).info())
    }

    @Test
    fun `beim Kontakt gilt die neueste Meldung`() {
        val c = ContactEntity(key = "k", name = "Anna", lastSeen = 0, createdAt = 0)
        assertNull(c.away())
        val away = c.withAway(AwayInfo(from, until, "Urlaub", 10))
        assertEquals(Away(from, until, "Urlaub"), away.away())
        // Eine ältere (überholte) Meldung und dieselbe noch einmal ändern nichts.
        assertSame(away, away.withAway(AwayInfo(from, until + hour, "alt", 9)))
        assertSame(away, away.withAway(AwayInfo(from, until + hour, "gleich", 10)))
        // Beendet; danach holt eine verspätete ältere sie nicht zurück.
        val ended = away.withAway(AwayInfo(version = 11))
        assertNull(ended.away())
        assertNull(ended.awayText)
        assertNull(ended.withAway(AwayInfo(from, until, "Urlaub", 10)).away())
        // Unsinn von der Gegenseite: keine Abwesenheit, aber als neuester Stand gemerkt.
        assertNull(away.withAway(AwayInfo(until, from, "x", 12)).away())
    }

    @Test
    fun `im Protokoll - Profil ohne Abwesenheit hat dieselben Bytes wie bisher`() {
        val away: Payload = Payload.Away(AwayInfo(from, until, "Urlaub", 5))
        assertEquals(away, Codec.cbor.decodeFromByteArray<Payload>(Codec.cbor.encodeToByteArray(away)))
        val plain: Payload = Payload.Profile("Anna", "", null, null, 1)
        assertFalse(Codec.cbor.encodeToByteArray(plain).decodeToString().contains("away"))
        val with: Payload = Payload.Profile("Anna", "", null, null, 1, away = AwayInfo(from, until, "", 5))
        assertEquals(AwayInfo(from, until, "", 5), (Codec.cbor.decodeFromByteArray<Payload>(Codec.cbor.encodeToByteArray(with)) as Payload.Profile).away)
    }
}
