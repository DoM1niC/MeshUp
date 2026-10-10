package eu.threedns.meshup.call

import eu.threedns.meshup.mesh.TransportKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupVideoTest {
    private fun frame(screen: Boolean) = VideoFrame(
        seq = 7,
        timestampMs = 1234,
        keyframe = true,
        rotation = 0,
        width = 640,
        height = 480,
        config = byteArrayOf(0, 0, 0, 1, 0x67, 1, 2),
        data = ByteArray(5000) { it.toByte() },
        screen = screen,
    )

    @Test
    fun screenFlagSurvivesFragmentsAndReassembly() {
        for (screen in listOf(true, false)) {
            val r = VideoReassembler { 0L }
            val packets = VideoPackets.split(frame(screen), maxPacket = 1200)
            assertTrue(packets.size > 1)
            val out = packets.map { r.accept(it) }.last()!!
            assertEquals(screen, out.screen)
            assertTrue(out.keyframe)
            assertEquals(5000, out.data.size)
        }
    }

    @Test
    fun olderReceiversSeeScreenFramesAsNormalKeyframes() {
        // Bit 2 ändert nichts an Schlüsselbild/config – ältere Versionen lesen Bit 0 und 1 wie bisher.
        val p = VideoPackets.parse(VideoPackets.split(frame(true)).first())!!
        assertTrue(p.keyframe)
        assertEquals(VideoPackets.FLAG_KEYFRAME or VideoPackets.FLAG_CONFIG or VideoPackets.FLAG_SCREEN, p.flags)
    }

    @Test
    fun slowestPathDecidesTheGroupProfile() {
        assertEquals(VideoProfile.GROUP, VideoProfile.forGroup(listOf(TransportKind.LAN, TransportKind.LAN)))
        assertEquals(VideoProfile.GROUP_RELAY, VideoProfile.forGroup(listOf(TransportKind.LAN, TransportKind.RELAY)))
        // Bluetooth-Teilnehmer bekommen nur Ton und bremsen die anderen nicht.
        assertEquals(VideoProfile.GROUP, VideoProfile.forGroup(listOf(TransportKind.LAN, TransportKind.BLUETOOTH)))
        assertNull(VideoProfile.forGroup(listOf(TransportKind.BLUETOOTH, null)))
        assertNull(VideoProfile.forGroup(emptyList()))
        // Videoqualität gilt auch hier: Hoch schärfer, Niedrig sparsamer – über einen Mesh-Node jeweils kleiner.
        val lanHigh = VideoProfile.forGroup(listOf(TransportKind.LAN), VideoQuality.HIGH)!!
        val lanLow = VideoProfile.forGroup(listOf(TransportKind.LAN), VideoQuality.LOW)!!
        val relayHigh = VideoProfile.forGroup(listOf(TransportKind.RELAY), VideoQuality.HIGH)!!
        assertTrue(lanHigh.bitrate > VideoProfile.GROUP.bitrate && lanLow.bitrate < VideoProfile.GROUP.bitrate)
        assertTrue(relayHigh.bitrate > VideoProfile.GROUP_RELAY.bitrate && relayHigh.bitrate < lanHigh.bitrate)
        assertEquals(VideoProfile.GROUP, VideoProfile.forGroup(listOf(TransportKind.LAN), 42))
    }

    @Test
    fun screenEncoderKeepsAspectAndMultiplesOf16() {
        val (w, h) = VideoProfile.screenSize(1080, 2400, 1280)
        assertTrue(h <= 1280 && w <= 1280)
        assertEquals(0, w % 16)
        assertEquals(0, h % 16)
        assertEquals(1080.0 / 2400, w.toDouble() / h, 0.02)
        // Kleiner als die Grenze: nicht vergrößern.
        assertEquals(640 to 480, VideoProfile.screenSize(640, 480, 1280))
    }

    @Test
    fun screenProfilesGetSharperWithBetterPaths() {
        val fast = VideoProfile.screen(VideoProfile.forTransport(eu.threedns.meshup.mesh.TransportKind.LAN)!!)
        val relay = VideoProfile.screen(VideoProfile.GROUP_RELAY)
        assertTrue(fast.width > relay.width)
        assertTrue(fast.bitrate > relay.bitrate)
        assertTrue(fast.fps <= 15)
    }

    @Test
    fun sharedScreensFitInsteadOfCropping() {
        // Hochkant geteilter Bildschirm in einer Querformat-Fläche: ganz sichtbar, mit Rand links und rechts.
        val (sx, sy) = VideoGeometry.fit(1000f, 500f, 400, 800, 0)
        val shownW = 400 * sx / 400 * 1000f
        val shownH = 800 * sy / 800 * 500f
        assertTrue(shownW <= 1000f + 0.5f && shownH <= 500f + 0.5f)
        assertEquals(500f, shownH, 0.5f)
        // Kamerabild in derselben Fläche würde beschnitten (füllt die Fläche in einer Richtung über den Rand).
        val (cx, cy) = VideoGeometry.scale(1000f, 500f, 800, 400, 0)
        assertFalse(cx < 1f && cy < 1f)
    }
}
