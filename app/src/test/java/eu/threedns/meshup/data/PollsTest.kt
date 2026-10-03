package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.PollEntity
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.mesh.protocol.PollVoteInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PollsTest {
    @Test
    fun `Antworten werden getrimmt, leere und doppelte entfallen`() {
        assertEquals(listOf("Pizza", "Pasta"), Polls.cleanOptions(listOf(" Pizza ", "", "Pasta", "Pizza", "  ")))
    }

    @Test
    fun `weniger als zwei oder mehr als zwölf Antworten gehen nicht`() {
        assertNull(Polls.cleanOptions(listOf("Nur eine", "")))
        assertNull(Polls.cleanOptions((1..13).map { "Antwort $it" }))
        assertEquals(12, Polls.cleanOptions((1..12).map { "Antwort $it" })?.size)
    }

    @Test
    fun `zu lange Antworten werden gekürzt`() {
        val long = "x".repeat(Polls.MAX_OPTION + 50)
        assertEquals(Polls.MAX_OPTION, Polls.cleanOptions(listOf(long, "kurz"))!!.first().length)
    }

    @Test
    fun `Auswahl muss zur Umfrage passen`() {
        assertTrue(Polls.validChoices(setOf(0, 2), optionCount = 3, multiple = true))
        assertFalse(Polls.validChoices(setOf(0, 2), optionCount = 3, multiple = false))
        assertTrue(Polls.validChoices(emptySet(), optionCount = 3, multiple = false))
        assertFalse(Polls.validChoices(setOf(3), optionCount = 3, multiple = true))
        assertFalse(Polls.validChoices(setOf(-1), optionCount = 3, multiple = true))
    }

    @Test
    fun `Antippen wählt ab, nimmt dazu oder wechselt`() {
        assertEquals(setOf(0, 2), Polls.toggle(setOf(0), 2, multiple = true))
        assertEquals(setOf(2), Polls.toggle(setOf(0), 2, multiple = false))
        assertEquals(emptySet<Int>(), Polls.toggle(setOf(1), 1, multiple = false))
        assertEquals(setOf(0), Polls.toggle(setOf(0, 1), 1, multiple = true))
    }

    @Test
    fun `Auszählung je Antwort, neueste Stimme zuerst, zurückgezogene zählen nicht`() {
        val votes = listOf(
            PollVoteEntity("p", "anna", "0,1", at = 10),
            PollVoteEntity("p", "ben", "1", at = 30),
            PollVoteEntity("p", "carl", "", at = 40),
            PollVoteEntity("p", "dora", "1", at = 20),
        )
        val tally = Polls.tally(3, votes)
        assertEquals(listOf("anna"), tally[0].map { it.voterKey })
        assertEquals(listOf("ben", "dora", "anna"), tally[1].map { it.voterKey })
        assertTrue(tally[2].isEmpty())
    }

    @Test
    fun `Stern bei den meisten Stimmen, bei Gleichstand bei allen, ohne Stimmen bei keiner`() {
        assertEquals(setOf(1), Polls.leading(listOf(1, 3, 0)))
        assertEquals(setOf(0, 2), Polls.leading(listOf(2, 1, 2)))
        assertEquals(emptySet<Int>(), Polls.leading(listOf(0, 0)))
        assertEquals(emptySet<Int>(), Polls.leading(emptyList()))
    }

    @Test
    fun `Antworten und Auswahl überstehen das Speichern`() {
        val options = listOf("Ja, \"klar\"", "Nein, danke", "Vielleicht 🤔")
        assertEquals(options, Polls.decodeOptions(Polls.encodeOptions(options)))
        assertEquals(setOf(0, 2), Polls.decodeChoices(Polls.encodeChoices(listOf(2, 0, 2))))
        assertEquals(emptySet<Int>(), Polls.decodeChoices(Polls.encodeChoices(emptyList())))
    }

    // ------------------------------------------------------------ Ende und Endstand

    private val anna = ByteArray(32) { 0x0a }
    private val ben = ByteArray(32) { 0x0b }
    private val carl = ByteArray(32) { 0x0c }

    @Test
    fun `zu Ende – beendet oder nach dieser Uhr abgelaufen, ohne Laufzeit nie von selbst`() {
        assertFalse(Polls.isEnded(endsAt = 0, closedAt = 0, now = 1_000_000))
        assertFalse(Polls.isEnded(endsAt = 2_000, closedAt = 0, now = 1_999))
        assertTrue(Polls.isEnded(endsAt = 2_000, closedAt = 0, now = 2_000))
        assertTrue(Polls.isEnded(endsAt = 0, closedAt = 500, now = 1))
        assertTrue(PollEntity("p", "[]", true, endsAt = 10).isEnded(10))
    }

    @Test
    fun `Stimmen nach dem Ende zählen nicht`() {
        // Dieselbe Regel gilt beim Abstimmen hier und für ankommende Stimmen (Uhr dieses Geräts beim Ankommen).
        val running = PollEntity("p", "[]", true, endsAt = 5_000)
        assertFalse(running.isEnded(4_999))
        assertTrue(running.isEnded(5_000))
        assertTrue(running.isEnded(9_000))
        assertTrue(running.copy(endsAt = 0, closedAt = 4_000).isEnded(4_500))
    }

    @Test
    fun `Laufzeiten zur Auswahl und gültiges Ende`() {
        assertEquals(listOf(3_600_000L, 86_400_000L, 259_200_000L, 604_800_000L), Polls.DURATIONS_MS)
        val now = 1_000_000L
        assertTrue(Polls.validEnd(now + 60_000, now))
        assertFalse(Polls.validEnd(now, now))
        assertFalse(Polls.validEnd(now - 1, now))
        assertFalse(Polls.validEnd(now + 400L * 86_400_000L, now))
    }

    @Test
    fun `nur der Ersteller kann beenden`() {
        // Auf dem eigenen Gerät: eigene, nicht gelöschte, noch offene Umfrage – auch wenn die Laufzeit schon um ist.
        assertTrue(Polls.canClose(outgoing = true, deleted = false, closedAt = 0))
        assertFalse(Polls.canClose(outgoing = false, deleted = false, closedAt = 0))
        assertFalse(Polls.canClose(outgoing = true, deleted = true, closedAt = 0))
        assertFalse(Polls.canClose(outgoing = true, deleted = false, closedAt = 1))
        // Beim Empfang: nur vom Konto (bzw. Pseudonym), das die Umfrage geschickt hat; nie für eigene.
        val creator = anna.toHex()
        assertTrue(Polls.acceptsClose(creator, outgoing = false, sender = creator))
        assertFalse(Polls.acceptsClose(creator, outgoing = false, sender = ben.toHex()))
        assertFalse(Polls.acceptsClose(creator, outgoing = true, sender = creator))
    }

    @Test
    fun `der Endstand ersetzt die lokale Auszählung`() {
        // Hier fehlte Carls Stimme, dafür kam Bens Änderung nicht beim Ersteller an.
        val local = listOf(PollVoteEntity("p", anna.toHex(), "0", 10), PollVoteEntity("p", ben.toHex(), "1", 30))
        val final = listOf(PollVoteInfo(anna, listOf(0), 10), PollVoteInfo(ben, listOf(0), 20), PollVoteInfo(carl, listOf(1), 25))
        val applied = Polls.finalVotes("p", final, optionCount = 2, multiple = false, now = 100)
        assertEquals(listOf(1, 1), Polls.tally(2, local).map { it.size })
        assertEquals(listOf(2, 1), Polls.tally(2, applied).map { it.size })
        assertEquals(setOf(anna.toHex(), ben.toHex()), Polls.tally(2, applied)[0].map { it.voterKey }.toSet())
        // Hin und zurück: Was der Ersteller schickt, kommt so an.
        assertEquals(applied.toSet(), Polls.finalVotes("p", Polls.finalInfo(applied), 2, false, 100).toSet())
    }

    @Test
    fun `Endstand wird geprüft`() {
        val final = listOf(
            PollVoteInfo(anna, listOf(0, 1), 10), // zwei, obwohl nur eine erlaubt
            PollVoteInfo(ByteArray(5), listOf(0), 10), // kein Schlüssel
            PollVoteInfo(ben, listOf(7), 10), // gibt es nicht
            PollVoteInfo(carl, emptyList(), 10), // zurückgezogen
            PollVoteInfo(carl, listOf(1), 999), // Zeit aus der Zukunft
            PollVoteInfo(carl, listOf(0), 50), // doppelt: die neueste zählt
        )
        val applied = Polls.finalVotes("p", final, optionCount = 2, multiple = false, now = 100)
        assertEquals(listOf(PollVoteEntity("p", carl.toHex(), "1", 100)), applied)
        // Zurückgezogene gehen gar nicht erst in den Endstand.
        val info = Polls.finalInfo(listOf(PollVoteEntity("p", anna.toHex(), "", 5), PollVoteEntity("p", ben.toHex(), "1,0", 6)))
        assertEquals(1, info.size)
        assertEquals(listOf(0, 1), info[0].choices)
    }
}
