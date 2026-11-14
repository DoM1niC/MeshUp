package eu.threedns.meshup.networks

import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Login-Schritte der Bridge und der Vorgang, zu dem sie gehören ([LoginSteps]). */
class LoginStepsTest {
    private fun step(process: String, type: String = "display_and_wait") = Payload.NetLoginStep(process, type, network = "whatsapp", flow = "qr")

    private val started = Networks.LoginView("whatsapp", "qr")

    @Test
    fun theFirstStepSetsTheProcessAndTheAnswerKeepsIt() {
        val s = step("p1")
        val view = LoginSteps.onStep(started, s)!!
        assertEquals("p1", view.process)
        assertSame(s, view.step)
        assertSame(view, LoginSteps.onStarted(view, "p1"))
        // Die Antwort vor dem ersten Schritt: nur der Vorgang steht fest.
        assertEquals(started.copy(process = "p1"), LoginSteps.onStarted(started, "p1"))
    }

    @Test
    fun aLateStepOfACancelledProcessDoesNotTakeOverTheNewOne() {
        // „Erneut versuchen“: Der erneuerte QR-Code des alten Vorgangs kommt vor der Antwort auf das neue Starten.
        val hijacked = LoginSteps.onStep(started, step("old"))!!
        assertEquals("old", hijacked.process)
        // Der erste Schritt des neuen Vorgangs kommt ebenfalls vor der Antwort: gemerkt, noch nicht angezeigt.
        val fresh = step("new")
        val waiting = LoginSteps.onStep(hijacked, fresh)!!
        assertEquals("old", waiting.process)
        val view = LoginSteps.onStarted(waiting, "new")
        assertEquals("new", view.process)
        assertSame(fresh, view.step)
        // Ab jetzt zählt der alte Vorgang nicht mehr, der neue schon.
        assertSame(fresh, LoginSteps.onStep(view, step("old"))!!.step)
        val done = step("new", "complete")
        assertSame(done, LoginSteps.onStep(view, done)!!.step)
    }

    @Test
    fun withoutAnEarlyStepTheAnswerShowsWaitingAgain() {
        val hijacked = LoginSteps.onStep(started, step("old"))!!
        val view = LoginSteps.onStarted(hijacked, "new")
        assertEquals("new", view.process)
        assertNull(view.step)
        val s = step("new")
        assertSame(s, LoginSteps.onStep(view, s)!!.step)
    }

    @Test
    fun finalStepsOfOtherProcessesAreIgnored() {
        // Vorgang noch unbekannt: das Ende eines alten überlesen.
        assertSame(started, LoginSteps.onStep(started, step("old", "cancelled")))
        val view = LoginSteps.onStep(started, step("p1"))!!
        assertSame(view, LoginSteps.onStep(view, step("old", "error")))
        // Ohne laufenden Login zeigt ein fremdes Ende nichts an, ein fremder Schritt schon.
        assertNull(LoginSteps.onStep(null, step("x", "complete")))
        assertEquals("x", LoginSteps.onStep(null, step("x"))!!.process)
    }

    @Test
    fun onlyAFewForeignStepsAreKept() {
        var view = LoginSteps.onStep(started, step("p1"))!!
        repeat(10) { view = LoginSteps.onStep(view, step("other$it"))!! }
        assertEquals(LoginSteps.MAX_EARLY, view.early.size)
        assertEquals(setOf("other6", "other7", "other8", "other9"), view.early.keys)
    }
}
