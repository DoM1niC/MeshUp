package eu.threedns.meshup.desktop

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkAwakeTest {
    /** Sperre wie ein WakeLock ohne Zählung: Jede neue Frist ersetzt die vorige. */
    private class FakeLock(private val now: () -> Long) : LinkAwake.Lock {
        private var until = 0L
        var acquires = 0

        val held: Boolean get() = now() < until

        /** Wie lange sie von jetzt an noch hält (0 = frei). */
        val left: Long get() = (until - now()).coerceAtLeast(0)

        override fun acquire(ms: Long) {
            acquires++
            until = now() + ms
        }

        override fun release() {
            until = 0
        }
    }

    private var now = 1_000_000L
    private val lock = FakeLock { now }
    private val awake = LinkAwake(lock) { now }

    @Test
    fun `ohne Arbeit ist die Sperre frei`() {
        assertFalse(lock.held)
        assertEquals(0, lock.acquires)
    }

    @Test
    fun `ein Ping kostet nur die Zeit bis zum Pong`() {
        awake.begin()
        assertTrue(lock.held)
        now += 5
        awake.end()
        assertFalse("sofort wieder frei – ein unbenutzter Computer hält das Handy nicht wach", lock.held)
    }

    @Test
    fun `eine Frist hält bis zu ihrem Ende, eine kürzere verkürzt sie nicht`() {
        awake.hold(3_000)
        assertEquals(3_000L, lock.left)
        now += 1_000
        awake.hold(500)
        assertEquals("die längere bleibt", 2_000L, lock.left)
        awake.hold(4_000)
        assertEquals(4_000L, lock.left)
        now += 4_000
        assertFalse(lock.held)
    }

    @Test
    fun `nach einer Anfrage bleibt die Frist, mehrere Arbeiten zählen`() {
        awake.begin()
        awake.begin()
        awake.hold(LinkAwake.REQUEST_MS)
        now += 200
        awake.end()
        assertEquals("die zweite Arbeit läuft noch", LinkAwake.BUSY_MAX_MS, lock.left)
        now += 300
        awake.end()
        assertEquals("fertig: nur noch der Rest der Frist", LinkAwake.REQUEST_MS - 500, lock.left)
        now += LinkAwake.REQUEST_MS
        assertFalse(lock.held)
    }

    @Test
    fun `eine Arbeit ohne Ende hält nicht ewig`() {
        awake.begin()
        now += LinkAwake.BUSY_MAX_MS
        assertFalse("Sicherheitsnetz: die Sperre läuft von selbst ab", lock.held)
        // Ein Ende zu viel schadet nicht.
        awake.end()
        awake.end()
        awake.begin()
        assertTrue(lock.held)
        awake.end()
        assertFalse(lock.held)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `ein Ereignis an den Computer hält wach, bis es draußen ist`() = runTest {
        val source = MutableSharedFlow<Int>()
        val out = mutableListOf<Int>()
        // Die Uhr der Sperre steht in diesem Test: gezählt wird nur, dass jede Änderung die Frist setzt.
        backgroundScope.launch(awake) { source.paced().collect { out += it } }
        runCurrent()
        assertEquals(0, lock.acquires)
        source.emit(1)
        runCurrent()
        assertEquals("schon beim Eintreffen – vor der Wartezeit", 1, lock.acquires)
        assertEquals(LinkAwake.EVENT_MS, lock.left)
        assertTrue("das Ereignis selbst wartet noch", out.isEmpty())
        advanceTimeBy(EventPacing.SETTLE_MS + 1)
        assertEquals(listOf(1), out)
        // Ohne die Sperre im Kontext (Tests, andere Aufrufer) läuft die Taktung wie bisher.
        val plain = mutableListOf<Int>()
        backgroundScope.launch { source.paced().collect { plain += it } }
        runCurrent()
        source.emit(2)
        advanceTimeBy(1_000)
        assertEquals(listOf(2), plain)
    }
}
