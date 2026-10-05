package eu.threedns.meshup.call

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gruppen-Videoanruf, dessen Bild auf einem Computer läuft: Meldet der Computer seine Kamera schon, bevor jemand annimmt,
 * müssen die anderen sie trotzdem als an sehen – nicht erst, wenn man sie einmal aus- und wieder einschaltet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeviceCameraTest {
    private fun cameraOf(p: SimPhone, key: String) = p.state!!.participants.firstOrNull { it.key == key }?.camera

    @Test
    fun cameraReportedBeforeAnyoneAnswersIsSeenByAll() = simCalls { sim ->
        val ben = sim.phone("Ben", BEN)
        val carl = sim.phone("Carl", CARL)
        val dora = sim.phone("Dora", DORA)
        listOf(ben, carl, dora).forEach { it.dir.group("g1", "Familie", listOf(BEN, CARL, DORA)) }
        sim.linkAll(ben, carl, dora)
        runCurrent()
        val pc = FakeMediaDevice("PC")
        assertNull(ben.calls.startGroupCall("g1", device = pc, video = true))
        runCurrent()
        // Der Computer meldet seine Kamera, während es noch klingelt.
        ben.calls.setDeviceCamera(pc, on = true)
        runCurrent()
        carl.calls.accept()
        runCurrent()
        assertEquals(true, cameraOf(carl, BEN))
        // Wer später dazukommt, sieht es ebenso.
        dora.calls.accept()
        runCurrent()
        assertEquals(true, cameraOf(dora, BEN))
        // Kamera am Computer aus: bei allen aus.
        ben.calls.setDeviceCamera(pc, on = false)
        runCurrent()
        assertEquals(false, cameraOf(carl, BEN))
        assertTrue(ben.state!!.video)
    }
}
