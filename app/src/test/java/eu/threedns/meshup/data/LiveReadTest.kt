package eu.threedns.meshup.data

import eu.threedns.meshup.data.LiveRead.Arrival
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mitlesen im offenen Chat: wann Neues gleich gelesen ist, wann still ungelesen bleibt, und das Bündeln der Bestätigung. */
class LiveReadTest {
    private val active = MutableStateFlow<String?>(null)
    private var screenOn = true
    private val marked = mutableListOf<String>()

    private fun TestScope.liveRead() = LiveRead(active, { screenOn }, backgroundScope) { chat, timeline ->
        marked += if (timeline is Timeline.Thread) chat + "/" + timeline.root else chat
    }

    @Test
    fun decisionLikeWhatsApp() {
        // Chat zu sehen, Bildschirm an, unten in der Liste: gleich gelesen.
        assertEquals(Arrival.READ, LiveRead.decide(open = true, following = true, interactive = true))
        // Weiter oben im Verlauf: ungelesen, aber im offenen Chat ohne Benachrichtigung.
        assertEquals(Arrival.SILENT, LiveRead.decide(open = true, following = false, interactive = true))
        // Nicht zu sehen (anderer Chat, Hintergrund, App-Sperre) bzw. Bildschirm aus: Benachrichtigung.
        assertEquals(Arrival.NOTIFY, LiveRead.decide(open = false, following = true, interactive = true))
        assertEquals(Arrival.NOTIFY, LiveRead.decide(open = false, following = false, interactive = true))
        assertEquals(Arrival.NOTIFY, LiveRead.decide(open = true, following = true, interactive = false))
        assertEquals(Arrival.NOTIFY, LiveRead.decide(open = true, following = false, interactive = false))
    }

    @Test
    fun bottomMeansTheListFollows() {
        // Neueste Nachricht (0) bzw. nur knapp darüber: unten – die Liste rückt selbst vor.
        assertTrue(LiveRead.follows(0))
        assertTrue(LiveRead.follows(LiveRead.FOLLOW_ITEMS))
        // Weiter oben: Pfeil nach unten, Neues bleibt ungelesen.
        assertFalse(LiveRead.follows(LiveRead.FOLLOW_ITEMS + 1))
        assertFalse(LiveRead.follows(40))
    }

    @Test
    fun arrivalFollowsTheOpenChat() = runTest {
        val live = liveRead()
        assertEquals(Arrival.NOTIFY, live.arrival("a"))
        // Geöffnet, aber die Liste hat sich noch nicht gemeldet bzw. steht weiter oben.
        active.value = "a"
        assertEquals(Arrival.SILENT, live.arrival("a"))
        live.setReading("a", true)
        assertEquals(Arrival.READ, live.arrival("a"))
        // Andere Chats bleiben unberührt.
        assertEquals(Arrival.NOTIFY, live.arrival("b"))
        // Bildschirm aus (noch vor onHidden): wieder mit Benachrichtigung.
        screenOn = false
        assertEquals(Arrival.NOTIFY, live.arrival("a"))
        screenOn = true
        // Hochgescrollt.
        live.setReading("a", false)
        assertEquals(Arrival.SILENT, live.arrival("a"))
    }

    @Test
    fun closingAnOldChatKeepsTheNewOne() = runTest {
        val live = liveRead()
        // Von Chat a direkt zu Chat b: b meldet sich, bevor a sich abmeldet.
        live.setReading("a", true)
        live.setReading("b", true)
        active.value = "b"
        live.setReading("a", false)
        assertEquals(Arrival.READ, live.arrival("b"))
    }

    @Test
    fun threadsAreReadOnlyWhileOpen() = runTest {
        val live = liveRead()
        active.value = "a"
        // Haupt-Timeline offen und unten: eine Thread-Nachricht bleibt still ungelesen (Zusammenfassung, „Threads“).
        live.setReading("a", true)
        assertEquals(Arrival.READ, live.arrival("a"))
        assertEquals(Arrival.SILENT, live.arrival("a", "root"))
        // Thread offen und unten: dort Neues gleich gelesen, die Haupt-Timeline still.
        live.setReading("a", false)
        live.setReading("a", true, thread = "root")
        assertEquals(Arrival.READ, live.arrival("a", "root"))
        assertEquals(Arrival.SILENT, live.arrival("a"))
        assertEquals(Arrival.SILENT, live.arrival("a", "other"))
        // Bestätigt wird je Timeline – der Thread für sich.
        live.readSoon("a", "root")
        live.readSoon("a")
        advanceTimeBy(LiveRead.DELAY_MS + 1)
        assertEquals(listOf("a/root", "a"), marked)
    }

    @Test
    fun receiptsAreBundled() = runTest {
        val live = liveRead()
        live.readSoon("a")
        advanceTimeBy(LiveRead.DELAY_MS / 2)
        live.readSoon("a")
        live.readSoon("b")
        live.readSoon("a")
        runCurrent()
        assertTrue(marked.isEmpty())
        advanceTimeBy(LiveRead.DELAY_MS / 2 + 1)
        // a: eine Bestätigung für alle drei Aufrufe, spätestens nach DELAY_MS.
        assertEquals(listOf("a"), marked)
        advanceTimeBy(LiveRead.DELAY_MS)
        assertEquals(listOf("a", "b"), marked)
        // Danach beginnt eine neue Runde.
        live.readSoon("a")
        advanceTimeBy(LiveRead.DELAY_MS + 1)
        assertEquals(listOf("a", "b", "a"), marked)
    }

    @Test
    fun arrivalDuringMarkingGetsItsOwnRound() = runTest {
        // Kommt etwas an, während markRead läuft, darf es nicht in der laufenden Runde untergehen.
        lateinit var live: LiveRead
        var calls = 0
        live = LiveRead(active, { true }, backgroundScope) { chat, _ ->
            calls++
            if (calls == 1) live.readSoon(chat)
        }
        live.readSoon("a")
        advanceTimeBy(LiveRead.DELAY_MS + 1)
        assertEquals(1, calls)
        advanceTimeBy(LiveRead.DELAY_MS + 1)
        assertEquals(2, calls)
    }
}
