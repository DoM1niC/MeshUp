package eu.threedns.meshup.call

import eu.threedns.meshup.mesh.TransportKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

class VideoProfileTest {

    @Test
    fun profileFollowsTransportAndQuality() {
        // Standard „Mittel“: WLAN 960×720, über einen Mesh-Node 640×480 mit kleinen Fragmenten.
        assertEquals(VideoProfile(960, 720, 24, 1_500_000), VideoProfile.forTransport(TransportKind.LAN))
        assertEquals(VideoProfile.forTransport(TransportKind.LAN), VideoProfile.forTransport(TransportKind.DIRECT))
        assertEquals(VideoProfile(640, 480, 24, 600_000, maxPacket = 16 * 1024), VideoProfile.forTransport(TransportKind.RELAY))
        assertEquals(VideoPackets.MAX_PACKET, VideoProfile.forTransport(TransportKind.LAN)!!.maxPacket)
        assertEquals(VideoProfile(480, 360, 20, 400_000), VideoProfile.forTransport(TransportKind.LAN, VideoQuality.LOW))
        assertEquals(VideoProfile(1280, 960, 30, 2_500_000), VideoProfile.forTransport(TransportKind.LAN, VideoQuality.HIGH))
        assertEquals(VideoProfile(320, 240, 15, 200_000, maxPacket = 16 * 1024), VideoProfile.forTransport(TransportKind.RELAY, VideoQuality.LOW))
        assertEquals(VideoProfile(960, 720, 24, 1_200_000, maxPacket = 16 * 1024), VideoProfile.forTransport(TransportKind.RELAY, VideoQuality.HIGH))
        // Unbekannter gespeicherter Wert: Mittel.
        assertEquals(VideoProfile.forTransport(TransportKind.LAN), VideoProfile.forTransport(TransportKind.LAN, 7))
        // Bluetooth ist zu langsam für Video – in jeder Stufe.
        for (q in listOf(VideoQuality.LOW, VideoQuality.MEDIUM, VideoQuality.HIGH)) assertNull(VideoProfile.forTransport(TransportKind.BLUETOOTH, q))
        assertNull(VideoProfile.forTransport(null))
    }

    @Test
    fun netCallsGetTheirOwnProfile() {
        // Über die Bridge: schärfer als über einen Mesh-Node, aber kleine Fragmente wie dort.
        assertEquals(VideoProfile(960, 720, 24, 1_200_000, maxPacket = 16 * 1024), VideoProfile.forCall(TransportKind.RELAY, net = true))
        assertEquals(VideoProfile(640, 480, 20, 600_000, maxPacket = 16 * 1024), VideoProfile.forCall(TransportKind.LAN, net = true, quality = VideoQuality.LOW))
        assertEquals(VideoProfile(1280, 960, 30, 2_000_000, maxPacket = 16 * 1024), VideoProfile.forCall(TransportKind.RELAY, net = true, quality = VideoQuality.HIGH))
        assertNull(VideoProfile.forCall(TransportKind.BLUETOOTH, net = true))
        assertEquals(VideoProfile.forTransport(TransportKind.RELAY), VideoProfile.forCall(TransportKind.RELAY, net = false))
    }

    @Test
    fun screenShareFollowsTheCameraBudget() {
        val small = VideoProfile.screen(VideoProfile.forTransport(TransportKind.RELAY, VideoQuality.LOW)!!)
        assertEquals(VideoProfile(720, 720, 6, 300_000, maxPacket = 16 * 1024), small)
        assertEquals(VideoProfile(960, 960, 8, 600_000, maxPacket = 16 * 1024), VideoProfile.screen(VideoProfile.forTransport(TransportKind.RELAY)!!))
        assertEquals(VideoProfile(960, 960, 8, 600_000), VideoProfile.screen(VideoProfile.GROUP))
        assertEquals(VideoProfile(1280, 1280, 12, 1_200_000), VideoProfile.screen(VideoProfile.forTransport(TransportKind.LAN)!!))
        assertEquals(VideoProfile(1280, 1280, 12, 1_200_000, maxPacket = 16 * 1024), VideoProfile.screen(VideoProfile.forCall(TransportKind.RELAY, net = true)!!))
    }

    @Test
    fun portraitVideoFillsPortraitScreen() {
        // Sensorbild 640×480, um 90° gedreht = Hochformat; Bildschirm 1080×2340.
        val (sx, sy) = VideoGeometry.scale(1080f, 2340f, 640, 480, 90)
        // Nach der Drehung ist die Textur so hoch wie der Schirm und breiter (Ränder abgeschnitten).
        val shownWidth = 480 * 2340f / 640 // = 1755
        assertEquals(640 * (2340f / 640) / 1080f, sx, 1e-4f)
        assertEquals(480 * (2340f / 640) / 2340f, sy, 1e-4f)
        assertEquals(shownWidth, sy * 2340f, 0.5f) // gedrehte Breite
        assertEquals(2340f, sx * 1080f, 0.5f) // gedrehte Höhe
    }

    @Test
    fun landscapeVideoFitsPortraitScreen() {
        // Gegenseite hält das Handy quer: Bild bleibt ungedreht im Querformat und passt ganz hinein.
        val (sx, sy) = VideoGeometry.scale(1080f, 2340f, 640, 480, 0)
        assertEquals(1f, sx, 1e-4f)
        assertEquals(810f / 2340f, sy, 1e-4f)
    }

    @Test
    fun unknownSizesLeaveTextureAlone() {
        assertEquals(1f to 1f, VideoGeometry.scale(0f, 100f, 640, 480, 0))
        assertEquals(1f to 1f, VideoGeometry.scale(100f, 100f, 0, 480, 0))
    }

    @Test
    fun copiesInterleavedChromaIntoPlanar() {
        // Kamera liefert NV21: V und U abwechselnd (Pixelabstand 2), Zeilenlänge 8 für 3 Werte.
        val u = byteArrayOf(10, 11, 12, 20, 21, 22)
        val v = byteArrayOf(50, 51, 52, 60, 61, 62)
        val nv21 = ByteArray(16)
        for (row in 0 until 2) for (i in 0 until 3) {
            nv21[row * 8 + i * 2] = v[row * 3 + i]
            nv21[row * 8 + i * 2 + 1] = u[row * 3 + i]
        }
        val uPlane = ByteBuffer.wrap(nv21).also { it.position(1) }.slice() // U beginnt ein Byte später
        val vPlane = ByteBuffer.wrap(nv21)
        val outU = ByteBuffer.allocate(6)
        val outV = ByteBuffer.allocate(6)
        val row = ByteArray(16)
        YuvCopy.plane(uPlane, 8, 2, outU, 3, 1, 3, 2, 0, 0, row)
        YuvCopy.plane(vPlane, 8, 2, outV, 3, 1, 3, 2, 0, 0, row)
        assertArrayEquals(u, outU.array())
        assertArrayEquals(v, outV.array())
    }

    @Test
    fun writesSemiPlanarWithoutClobberingTheOtherPlane() {
        // Ziel NV12: U und V teilen sich einen Speicher (U gerade, V ungerade Stellen).
        val u = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4))
        val v = ByteBuffer.wrap(byteArrayOf(5, 6, 7, 8))
        val nv12 = ByteArray(8)
        val row = ByteArray(8)
        YuvCopy.plane(u, 2, 1, ByteBuffer.wrap(nv12), 4, 2, 2, 2, 0, 0, row)
        YuvCopy.plane(v, 2, 1, ByteBuffer.wrap(nv12).also { it.position(1) }.slice(), 4, 2, 2, 2, 0, 0, row)
        assertArrayEquals(byteArrayOf(1, 5, 2, 6, 3, 7, 4, 8), nv12)
    }

    @Test
    fun cropsFromTheMiddle() {
        // 4×4-Ebene mit Zeilenlänge 6, daraus 2×2 ab (1, 1).
        val src = ByteArray(24) { it.toByte() }
        val out = ByteBuffer.allocate(4)
        YuvCopy.plane(ByteBuffer.wrap(src), 6, 1, out, 2, 1, 2, 2, 1, 1, ByteArray(6))
        assertArrayEquals(byteArrayOf(7, 8, 13, 14), out.array())
    }
}
