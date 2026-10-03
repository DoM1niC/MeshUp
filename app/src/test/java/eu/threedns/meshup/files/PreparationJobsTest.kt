package eu.threedns.meshup.files

import eu.threedns.meshup.files.PreparationProgress.Kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.currentCoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Angemeldete Vorgänge beim Vorbereiten: Fortschritt, „2 von 5“ und Abbrechen über die Benachrichtigung. */
class PreparationJobsTest {
    private var now = 1_000L
    private var changes = 0
    private val jobs = PreparationJobs({ now }) { changes++ }

    @Test
    fun singleItemReportsAndDisappears() = runTest {
        val gate = CompletableDeferred<Unit>()
        val work = async {
            jobs.item(Kind.VIDEO, "anna") { report ->
                report(0.45f)
                gate.await()
                "id"
            }
        }
        runCurrent()
        assertTrue(jobs.busy)
        val s = jobs.summary()!!
        assertEquals(45, s.percent)
        assertEquals("anna", s.conversationId)
        assertEquals(1_000, s.startedAt)
        gate.complete(Unit)
        assertEquals("id", work.await())
        assertFalse(jobs.busy)
        assertNull(jobs.summary())
        assertTrue(changes > 0)
    }

    @Test
    fun itemsInABatchCountAsItsParts() = runTest {
        val gates = List(3) { CompletableDeferred<Unit>() }
        val reached = List(3) { CompletableDeferred<Unit>() }
        val work = async {
            jobs.batch(Kind.MEDIA, "anna", total = 3) { batch ->
                for (i in 0 until 3) {
                    batch.at(i)
                    jobs.item(Kind.VIDEO, "anna") { report ->
                        report(0.5f)
                        reached[i].complete(Unit)
                        gates[i].await()
                    }
                }
            }
        }
        reached[0].await()
        jobs.summary()!!.let {
            assertEquals(1, it.position)
            assertEquals(3, it.total)
            assertEquals(Kind.VIDEO, it.kind)
            assertEquals(16, it.percent) // (0 + 0,5) / 3
        }
        gates[0].complete(Unit)
        reached[1].await()
        jobs.summary()!!.let {
            assertEquals(2, it.position)
            assertEquals(50, it.percent) // (1 + 0,5) / 3
        }
        gates[1].complete(Unit)
        gates[2].complete(Unit)
        work.await()
        assertFalse(jobs.busy)
    }

    @Test
    fun shareKeepsItsTitleWhileAVideoIsPrepared() = runTest {
        val gate = CompletableDeferred<Unit>()
        val reached = CompletableDeferred<Unit>()
        val work = async {
            jobs.batch(Kind.SHARE, null, total = 6, chats = 3) { batch ->
                batch.at(1)
                jobs.item(Kind.VIDEO, "anna") {
                    reached.complete(Unit)
                    gate.await()
                }
            }
        }
        reached.await()
        assertEquals(Kind.SHARE, jobs.summary()!!.kind)
        assertEquals(3, jobs.summary()!!.chats)
        gate.complete(Unit)
        work.await()
    }

    @Test
    fun cancelFromTheNotificationIsAnOrdinaryErrorForTheCaller() = runTest {
        var sawCancellation = false
        val reached = CompletableDeferred<Unit>()
        val caller = async {
            try {
                jobs.item(Kind.VIDEO, "anna") {
                    reached.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (e: CancellationException) {
                        sawCancellation = true
                        throw e
                    }
                }
                fail("nicht abgebrochen")
            } catch (e: PreparationCancelledException) {
                // Der Aufrufer selbst läuft weiter – etwa eine Anfrage vom Computer, die noch antworten muss.
                assertTrue(currentCoroutineContext().isActive)
                "abgebrochen"
            }
        }
        reached.await()
        assertEquals(1, jobs.cancelAll())
        assertEquals("abgebrochen", caller.await())
        assertTrue(sawCancellation)
        assertFalse(jobs.busy)
    }

    @Test
    fun cancelStopsTheWholeBatch() = runTest {
        val reached = CompletableDeferred<Unit>()
        var started = 0
        var cancelledInside = false
        val caller = async {
            try {
                jobs.batch(Kind.MEDIA, "anna", total = 5) { batch ->
                    try {
                        for (i in 0 until 5) {
                            batch.at(i)
                            started++
                            jobs.item(Kind.VIDEO, "anna") {
                                if (i == 1) reached.complete(Unit)
                                if (i >= 1) awaitCancellation()
                            }
                        }
                    } catch (e: CancellationException) {
                        // Hier legt das Album die übrigen Teile als „nicht gesendet“ an.
                        cancelledInside = true
                        throw e
                    }
                }
                false
            } catch (e: PreparationCancelledException) {
                true
            }
        }
        reached.await()
        jobs.cancelAll()
        assertTrue(caller.await())
        assertTrue(cancelledInside)
        assertEquals(2, started)
        assertFalse(jobs.busy)
    }

    @Test
    fun cancellingTheCallerStaysACancellation() = runTest {
        // ✕ an der Karte im Chat bricht den Job des Aufrufers ab: Das bleibt eine Abbrechen-Ausnahme.
        val reached = CompletableDeferred<Unit>()
        var thrown: Throwable? = null
        val caller = launch {
            try {
                jobs.item(Kind.VIDEO, "anna") {
                    reached.complete(Unit)
                    awaitCancellation()
                }
            } catch (e: Throwable) {
                thrown = e
                throw e
            }
        }
        reached.await()
        caller.cancel()
        caller.join()
        assertTrue(thrown is CancellationException)
        assertFalse(thrown is PreparationCancelledException)
        assertFalse(jobs.busy)
    }

    @Test
    fun finishedPartsCountWhileOthersRun() = runTest {
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val a = async { jobs.item(Kind.VIDEO, "anna") { first.await() } }
        runCurrent()
        now = 2_000
        val b = async { jobs.item(Kind.FILE, "ben") { second.await() } }
        runCurrent()
        jobs.summary()!!.let {
            assertEquals(1, it.position)
            assertEquals(2, it.total)
            assertEquals(Kind.VIDEO, it.kind)
            assertNull(it.conversationId)
        }
        first.complete(Unit)
        a.await()
        jobs.summary()!!.let {
            assertEquals(2, it.position)
            assertEquals(2, it.total)
            assertEquals(Kind.FILE, it.kind)
            assertEquals("ben", it.conversationId)
        }
        second.complete(Unit)
        b.await()
        // Nächste Runde beginnt wieder bei 1.
        val gate = CompletableDeferred<Unit>()
        val c = async { jobs.item(Kind.VIDEO, "anna") { gate.await() } }
        runCurrent()
        assertEquals(1, jobs.summary()!!.total)
        gate.complete(Unit)
        c.await()
    }

    @Test
    fun cancelWithNothingRunningDoesNothing() {
        assertEquals(0, jobs.cancelAll())
        assertEquals(0, jobs.cancel("anna"))
        assertFalse(jobs.busy)
    }

    @Test
    fun aChatSeesOnlyWhatIsPreparedForIt() = runTest {
        // Chat wieder geöffnet (etwa über die Benachrichtigung): Die Karte zeigt nur, was für diesen Chat läuft.
        val gates = List(3) { CompletableDeferred<Unit>() }
        val video = async { jobs.item(Kind.VIDEO, "anna") { report -> report(0.4f); gates[0].await() } }
        val album = async {
            jobs.batch(Kind.MEDIA, "ben", total = 3) { batch ->
                batch.at(1)
                jobs.item(Kind.VIDEO, "ben") { report -> report(0.5f); gates[1].await() }
            }
        }
        // Teilen an mehrere Chats gehört keinem Chat allein.
        val share = async { jobs.batch(Kind.SHARE, null, total = 4, chats = 2) { gates[2].await() } }
        runCurrent()
        jobs.summaryFor("anna")!!.let {
            assertEquals(Kind.VIDEO, it.kind)
            assertEquals(40, it.percent)
            assertEquals(1, it.total)
        }
        jobs.summaryFor("ben")!!.let {
            assertEquals(2, it.position)
            assertEquals(3, it.total)
            assertEquals(50, it.percent) // (1 + 0,5) / 3
        }
        assertNull(jobs.summaryFor("carla"))
        // Die Benachrichtigung zählt alles zusammen.
        assertEquals(8, jobs.summary()!!.total)
        gates.forEach { it.complete(Unit) }
        video.await()
        album.await()
        share.await()
        assertNull(jobs.summaryFor("anna"))
    }

    @Test
    fun cancelInAChatLeavesOtherChatsRunning() = runTest {
        val reached = List(2) { CompletableDeferred<Unit>() }
        val gate = CompletableDeferred<Unit>()
        val anna = async {
            try {
                jobs.item(Kind.VIDEO, "anna") {
                    reached[0].complete(Unit)
                    awaitCancellation()
                }
                "fertig"
            } catch (e: PreparationCancelledException) {
                "abgebrochen"
            }
        }
        val ben = async {
            jobs.item(Kind.VIDEO, "ben") {
                reached[1].complete(Unit)
                gate.await()
                "fertig"
            }
        }
        reached.forEach { it.await() }
        // ✕ an der Karte im Chat mit Anna: wie „Abbrechen“ in der Benachrichtigung, aber nur dort.
        assertEquals(1, jobs.cancel("anna"))
        assertEquals("abgebrochen", anna.await())
        assertTrue(jobs.busy)
        assertNull(jobs.summaryFor("anna"))
        assertEquals("ben", jobs.summary()!!.conversationId)
        gate.complete(Unit)
        assertEquals("fertig", ben.await())
        assertFalse(jobs.busy)
    }
}
