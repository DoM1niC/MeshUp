package eu.threedns.meshup.networks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Profilbilder aus dem Netz, die nicht kommen (etwa eine nicht mehr lieferbare mxc-URI): nicht mit jeder Nachricht einer
 * belebten WhatsApp-Gruppe neu holen, sondern erst nach einer wachsenden Pause – ein neues Bild sofort.
 */
class NetAvatarBackoffTest {
    private var now = 1_791_200_000_000L
    private val backoff = NetAvatarBackoff { now }
    private val tom = NetIds.ghost("0f755c8482a01c7614362811728c17161c11c1c6c8c8bdadd37d091410e81030", "whatsapp", "@whatsapp_lid-152321115852933:bridge.meshup.invalid")
    private val old = "mxc://bridge.meshup.invalid/alt"
    private val new = "mxc://bridge.meshup.invalid/neu"
    private val minute = 60_000L

    @Test
    fun firstAttemptIsAlwaysAllowed() {
        assertTrue(backoff.mayFetch(tom, old))
        // Ein gelungener Abruf hinterlässt nichts.
        backoff.succeeded(tom, old)
        assertTrue(backoff.mayFetch(tom, old))
    }

    @Test
    fun afterAFailureOnlyAfterTheBreak() {
        backoff.failed(tom, old)
        // Jede weitere Nachricht der Gruppe in den nächsten zehn Minuten: kein Abruf.
        assertFalse(backoff.mayFetch(tom, old))
        now += 10 * minute - 1
        assertFalse(backoff.mayFetch(tom, old))
        now += 1
        assertTrue(backoff.mayFetch(tom, old))
    }

    @Test
    fun theBreakGrowsUpToSixHours() {
        val expected = listOf(10L, 20, 40, 80, 160, 320, 360, 360).map { it * minute }
        for ((i, pause) in expected.withIndex()) {
            backoff.failed(tom, old)
            assertEquals("nach ${i + 1} Fehlschlägen", pause, NetAvatarBackoff.pause(i + 1))
            now += pause - 1
            assertFalse("nach ${i + 1} Fehlschlägen zu früh", backoff.mayFetch(tom, old))
            now += 1
            assertTrue("nach ${i + 1} Fehlschlägen", backoff.mayFetch(tom, old))
        }
        assertEquals(0L, NetAvatarBackoff.pause(0))
        assertEquals(NetAvatarBackoff.MAX_PAUSE_MS, NetAvatarBackoff.pause(Int.MAX_VALUE))
    }

    @Test
    fun aNewPictureStartsOver() {
        repeat(3) { backoff.failed(tom, old) }
        assertFalse(backoff.mayFetch(tom, old))
        // Der Kontakt hat sein Bild geändert: gleich holen, und ein Fehlschlag damit zählt wieder als erster.
        assertTrue(backoff.mayFetch(tom, new))
        backoff.failed(tom, new)
        assertFalse(backoff.mayFetch(tom, new))
        now += 10 * minute
        assertTrue(backoff.mayFetch(tom, new))
        // Andere Kontakte bzw. Chats sind davon nicht betroffen.
        assertTrue(backoff.mayFetch("x:0f755c84:!raum:bridge.meshup.invalid", new))
    }

    @Test
    fun successForgetsTheFailures() {
        repeat(4) { backoff.failed(tom, old) }
        now += 80 * minute
        backoff.succeeded(tom, old)
        // Später (etwa Datei gelöscht) wieder sofort, und ein neuer Fehlschlag beginnt wieder bei zehn Minuten.
        assertTrue(backoff.mayFetch(tom, old))
        backoff.failed(tom, old)
        now += 10 * minute
        assertTrue(backoff.mayFetch(tom, old))
        // Ein verspäteter Erfolg mit dem alten Bild lässt den Fehlschlag des neuen stehen.
        backoff.failed(tom, new)
        backoff.succeeded(tom, old)
        assertFalse(backoff.mayFetch(tom, new))
    }

    @Test
    fun clockSetBackDoesNotBlockForHours() {
        backoff.failed(tom, old)
        now -= 3 * 60 * minute
        assertTrue(backoff.mayFetch(tom, old))
    }
}
