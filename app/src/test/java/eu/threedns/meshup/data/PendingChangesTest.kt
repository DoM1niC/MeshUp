package eu.threedns.meshup.data

import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingChangesTest {
    private val day = 24 * 3600_000L
    private val now = 1_800_000_000_000L

    private fun edit(id: String, text: String = "neu", at: Long = now) = Payload.Edit(id, text, at)

    @Test
    fun `gelöscht vor der Nachricht – gilt für jeden Weg, auf dem sie noch kommt`() {
        val p = PendingChanges()
        p.addDeleted("anna", listOf("m1", "m2"), now)
        assertTrue(p.isDeleted("m1", "anna", now + 1000))
        assertTrue("auch beim zweiten Eintreffen", p.isDeleted("m1", "anna", now + 2000))
        assertFalse("gleiche ID, anderer Absender", p.isDeleted("m1", "ben", now))
        assertFalse(p.isDeleted("m3", "anna", now))
    }

    @Test
    fun `die neueste Bearbeitung gilt einmal`() {
        val p = PendingChanges()
        assertTrue(p.addEdit("anna", edit("m1", "zwei", now + 20), now))
        assertFalse("ältere Fassung kommt später an", p.addEdit("anna", edit("m1", "eins", now + 10), now))
        assertTrue(p.addEdit("anna", edit("m1", "drei", now + 30), now))
        assertNull(p.takeEdit("m1", "ben", now))
        assertEquals("drei", p.takeEdit("m1", "anna", now)?.text)
        assertNull("nur einmal", p.takeEdit("m1", "anna", now))
    }

    @Test
    fun `Löschen schlägt Bearbeiten`() {
        val p = PendingChanges()
        p.addEdit("anna", edit("m1"), now)
        p.addDeleted("anna", listOf("m1"), now)
        assertNull(p.takeEdit("m1", "anna", now))
        assertFalse(p.addEdit("anna", edit("m1"), now))
        assertTrue(p.isDeleted("m1", "anna", now))
        assertEquals(1, p.size)
    }

    @Test
    fun `nach 14 Tagen vergessen`() {
        val p = PendingChanges()
        p.addDeleted("anna", listOf("m1"), now)
        assertTrue(p.isDeleted("m1", "anna", now + 14 * day))
        assertFalse(p.isDeleted("m1", "anna", now + 14 * day + 1))
        assertEquals(0, p.size)
    }

    @Test
    fun `begrenzt je Absender und zusammen`() {
        val p = PendingChanges(maxEntries = 5, maxPerSender = 3)
        p.addDeleted("ben", listOf("b1"), now)
        p.addDeleted("anna", (1..10).map { "a$it" }, now)
        assertEquals("wer viel schickt, verdrängt nur sich selbst", 4, p.size)
        assertTrue(p.isDeleted("b1", "ben", now))
        assertTrue(p.isDeleted("a10", "anna", now))
        assertFalse(p.isDeleted("a7", "anna", now))
        p.addDeleted("cleo", listOf("c1", "c2"), now)
        assertEquals(5, p.size)
        assertFalse("die ältesten zuerst", p.isDeleted("b1", "ben", now))
    }

    @Test
    fun `übersteht einen Neustart`() {
        val p = PendingChanges()
        p.addDeleted("anna", listOf("m1"), now)
        p.addEdit("ben", edit("m2", "Grüße „neu“"), now + 5)
        val q = PendingChanges.decode(p.encode(), now + 10)
        assertTrue(q.isDeleted("m1", "anna", now + 10))
        assertEquals("Grüße „neu“", q.takeEdit("m2", "ben", now + 10)?.text)
        assertEquals("", PendingChanges().encode())
        assertEquals(0, PendingChanges.decode("{kaputt", now).size)
        assertEquals(0, PendingChanges.decode(p.encode(), now + 15 * day).size)
    }

    @Test
    fun `Text wartender Bearbeitungen ist je Absender und zusammen begrenzt`() {
        val p = PendingChanges(maxChars = 250, maxCharsPerSender = 100)
        p.addEdit("ben", edit("b1", "x".repeat(60)), now)
        for (i in 1..3) p.addEdit("anna", edit("a$i", "x".repeat(40)), now + i)
        assertNull("Annas älteste fällt heraus", p.takeEdit("a1", "anna", now + 10))
        assertEquals(40, p.takeEdit("a2", "anna", now + 10)?.text?.length)
        assertEquals("Ben bleibt", 60, p.takeEdit("b1", "ben", now + 10)?.text?.length)
        // Zusammen: die ältesten zuerst, gleich von wem.
        for (i in 1..4) p.addEdit("person-$i", edit("m", "x".repeat(80)), now + 20 + i)
        assertNull(p.takeEdit("m", "person-1", now + 30))
        assertEquals(80, p.takeEdit("m", "person-4", now + 30)?.text?.length)
    }

    @Test
    fun `von den Erwähnungen einer Bearbeitung zählt nur, was zum Text passt`() {
        val p = PendingChanges()
        val junk = List(5_000) { Mention("z".repeat(200), 50_000 + it, 5) }
        p.addEdit("anna", Payload.Edit("m1", "@Ben kommt", now, listOf(Mention("ben", 0, 4)) + junk), now)
        assertTrue("Datei bleibt klein", p.encode().length < 1_000)
        assertEquals(listOf(Mention("ben", 0, 4)), p.takeEdit("m1", "anna", now)?.mentions)
    }
}
