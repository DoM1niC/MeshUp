package eu.threedns.meshup.call

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class VideoPacketsTest {
    private var clock = 10_000L
    private val reassembler = VideoReassembler { clock }

    private fun frame(
        seq: Long,
        keyframe: Boolean = false,
        size: Int = 1200,
        config: ByteArray? = if (keyframe) CONFIG else null,
        rotation: Int = 90,
    ) = VideoFrame(
        seq = seq,
        timestampMs = seq * 41,
        keyframe = keyframe,
        rotation = rotation,
        width = 640,
        height = 480,
        config = config,
        data = Random(seq).nextBytes(size),
    )

    /** Alle Pakete eines Bildes hinein; das Ergebnis des letzten zählt. */
    private fun feed(packets: List<ByteArray>): VideoFrame? {
        var out: VideoFrame? = null
        packets.forEach { p -> reassembler.accept(p)?.let { out = it } }
        return out
    }

    @Test
    fun smallFrameRoundTrip() {
        val sent = frame(0, keyframe = true)
        val packets = VideoPackets.split(sent)
        assertEquals(1, packets.size)
        assertEquals(VideoPackets.HEADER + 2 + CONFIG.size + sent.data.size, packets[0].size)
        val got = feed(packets)
        assertNotNull(got)
        got!!
        assertEquals(0L, got.seq)
        assertEquals(0L, got.timestampMs)
        assertTrue(got.keyframe)
        assertEquals(90, got.rotation)
        assertEquals(640, got.width)
        assertEquals(480, got.height)
        assertArrayEquals(CONFIG, got.config)
        assertArrayEquals(sent.data, got.data)
    }

    @Test
    fun headerLayout() {
        val packet = VideoPackets.split(frame(0x01020304, keyframe = true, rotation = 270).let {
            VideoFrame(it.seq, 0x0A0B0C0D, true, 270, 640, 480, CONFIG, it.data)
        })[0]
        // u32 seq | u32 Zeitstempel | Flags | Drehung/90 | u16 Index | u16 Anzahl | u16 Breite | u16 Höhe
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), packet.copyOfRange(0, 4))
        assertArrayEquals(byteArrayOf(0x0A, 0x0B, 0x0C, 0x0D), packet.copyOfRange(4, 8))
        assertEquals(VideoPackets.FLAG_KEYFRAME or VideoPackets.FLAG_CONFIG, packet[8].toInt())
        assertEquals(3, packet[9].toInt())
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 2, 128.toByte(), 1, 224.toByte()), packet.copyOfRange(10, 18))
        // Inhalt beginnt mit der Länge von SPS/PPS.
        assertEquals(CONFIG.size, ((packet[18].toInt() and 0xff) shl 8) or (packet[19].toInt() and 0xff))
    }

    @Test
    fun largeFrameIsFragmentedAndReassembled() {
        val sent = frame(0, keyframe = true, size = 150_000)
        val packets = VideoPackets.split(sent)
        assertEquals(4, packets.size)
        packets.forEach { assertTrue(it.size <= VideoPackets.MAX_PACKET) }
        // Erst mit dem letzten Fragment ist das Bild fertig.
        packets.dropLast(1).forEach { assertNull(reassembler.accept(it)) }
        val got = reassembler.accept(packets.last())
        assertNotNull(got)
        assertArrayEquals(sent.data, got!!.data)
        assertArrayEquals(CONFIG, got.config)
    }

    @Test
    fun smallerFragmentLimit() {
        val sent = frame(0, keyframe = true, size = 10_000)
        val packets = VideoPackets.split(sent, maxPacket = 1000)
        assertEquals((2 + CONFIG.size + 10_000 + 981) / 982, packets.size)
        packets.forEach { assertTrue(it.size <= 1000) }
        assertArrayEquals(sent.data, feed(packets)!!.data)
    }

    @Test
    fun fragmentsInAnyOrder() {
        val sent = frame(0, keyframe = true, size = 200_000)
        val packets = VideoPackets.split(sent).shuffled(Random(7))
        val got = feed(packets)
        assertArrayEquals(sent.data, got!!.data)
    }

    @Test
    fun duplicateFragmentsAreIgnored() {
        val sent = frame(0, keyframe = true, size = 100_000)
        val packets = VideoPackets.split(sent)
        assertNull(reassembler.accept(packets[0]))
        assertNull(reassembler.accept(packets[0]))
        assertNull(reassembler.accept(packets[1]))
        val got = reassembler.accept(packets[2])
        assertArrayEquals(sent.data, got!!.data)
        // Ein spätes Duplikat eines gelieferten Bildes kommt nicht noch einmal.
        assertNull(reassembler.accept(packets[1]))
    }

    @Test
    fun firstFrameMustBeKeyframe() {
        assertNull(feed(VideoPackets.split(frame(5))))
        assertTrue(reassembler.takeKeyframeRequest())
        assertNull(feed(VideoPackets.split(frame(6))))
        assertNotNull(feed(VideoPackets.split(frame(7, keyframe = true))))
        assertNotNull(feed(VideoPackets.split(frame(8))))
        assertFalse(reassembler.takeKeyframeRequest())
    }

    @Test
    fun missingFragmentDropsFrameAndAsksForKeyframe() {
        assertNotNull(feed(VideoPackets.split(frame(0, keyframe = true))))
        assertNotNull(feed(VideoPackets.split(frame(1))))
        // Bild 2 kommt nur halb an.
        val broken = VideoPackets.split(frame(2, size = 120_000))
        broken.dropLast(1).forEach { assertNull(reassembler.accept(it)) }
        assertFalse(reassembler.takeKeyframeRequest())
        // Bild 3 baut auf dem fehlenden auf: verwerfen und Schlüsselbild anfordern.
        assertNull(feed(VideoPackets.split(frame(3))))
        assertTrue(reassembler.takeKeyframeRequest())
        assertNull(feed(VideoPackets.split(frame(4))))
        // Das restliche Fragment von Bild 2 kommt zu spät.
        assertNull(reassembler.accept(broken.last()))
        val key = feed(VideoPackets.split(frame(5, keyframe = true)))
        assertEquals(5L, key!!.seq)
        assertEquals(6L, feed(VideoPackets.split(frame(6)))!!.seq)
        assertFalse(reassembler.takeKeyframeRequest())
    }

    @Test
    fun keyframeRequestsAtMostOncePerSecond() {
        assertNotNull(feed(VideoPackets.split(frame(0, keyframe = true))))
        feed(VideoPackets.split(frame(2))) // Lücke
        assertTrue(reassembler.takeKeyframeRequest())
        clock += 400
        feed(VideoPackets.split(frame(3)))
        assertFalse(reassembler.takeKeyframeRequest())
        clock += 400
        feed(VideoPackets.split(frame(4)))
        assertFalse(reassembler.takeKeyframeRequest())
        // Nach einer Sekunde ohne Schlüsselbild noch einmal fragen.
        clock += 300
        feed(VideoPackets.split(frame(5)))
        assertTrue(reassembler.takeKeyframeRequest())
        assertFalse(reassembler.takeKeyframeRequest())
    }

    @Test
    fun outdatedFramesAreDropped() {
        val old = VideoPackets.split(frame(3))
        assertNotNull(feed(VideoPackets.split(frame(4, keyframe = true))))
        assertNull(feed(old))
        assertNull(feed(VideoPackets.split(frame(4, keyframe = true))))
        assertNotNull(feed(VideoPackets.split(frame(5))))
    }

    @Test
    fun olderPartialFramesAreDiscardedWhenANewerOneCompletes() {
        assertNotNull(feed(VideoPackets.split(frame(0, keyframe = true))))
        val slow = VideoPackets.split(frame(1, size = 100_000))
        assertNull(reassembler.accept(slow[0]))
        // Ein Schlüsselbild überholt das halbe Bild 1 (z. B. über eine neue Verbindung).
        assertEquals(2L, feed(VideoPackets.split(frame(2, keyframe = true)))!!.seq)
        slow.drop(1).forEach { assertNull(reassembler.accept(it)) }
        assertEquals(3L, feed(VideoPackets.split(frame(3)))!!.seq)
    }

    @Test
    fun staleFragmentsExpire() {
        val sent = VideoPackets.split(frame(0, keyframe = true, size = 100_000))
        assertNull(reassembler.accept(sent[0]))
        clock += VideoReassembler.STALE_MS + 1
        sent.drop(1).forEach { assertNull(reassembler.accept(it)) }
    }

    @Test
    fun sequenceWrapsAround() {
        val last = VideoPackets.U32
        assertNotNull(feed(VideoPackets.split(frame(last, keyframe = true))))
        assertEquals(0L, feed(VideoPackets.split(frame(0)))!!.seq)
        assertEquals(1L, feed(VideoPackets.split(frame(1)))!!.seq)
        assertTrue(VideoPackets.isNewer(0, last))
        assertFalse(VideoPackets.isNewer(last, 0))
    }

    /** Erneut beigetreten: Der Absender zählt wieder ab 0 – ohne [VideoReassembler.restart] fiele alles als „älter“ weg. */
    @Test
    fun restartAcceptsSequenceFromZeroAgain() {
        assertNotNull(feed(VideoPackets.split(frame(500, keyframe = true))))
        assertNotNull(feed(VideoPackets.split(frame(501))))
        // Ohne Neubeginn: Nummern unter dem alten Stand gelten als schon gezeigt.
        assertNull(feed(VideoPackets.split(frame(0, keyframe = true))))
        reassembler.restart()
        // Erst mit einem Schlüsselbild weiter, ohne dass gleich eines angefordert wird.
        assertFalse(reassembler.takeKeyframeRequest())
        assertNull(feed(VideoPackets.split(frame(1))))
        assertEquals(2L, feed(VideoPackets.split(frame(2, keyframe = true)))!!.seq)
        assertEquals(3L, feed(VideoPackets.split(frame(3)))!!.seq)
    }

    @Test
    fun resetWaitsForKeyframeWithoutAsking() {
        assertNotNull(feed(VideoPackets.split(frame(0, keyframe = true))))
        reassembler.reset()
        assertNull(feed(VideoPackets.split(frame(1))))
        assertTrue(reassembler.takeKeyframeRequest()) // Bild ohne Vorgänger: jetzt doch fragen
        assertNotNull(feed(VideoPackets.split(frame(2, keyframe = true))))
    }

    @Test
    fun needKeyframeAfterDecoderTrouble() {
        assertNotNull(feed(VideoPackets.split(frame(0, keyframe = true))))
        reassembler.needKeyframe()
        assertTrue(reassembler.takeKeyframeRequest())
        assertNull(feed(VideoPackets.split(frame(1))))
        assertNotNull(feed(VideoPackets.split(frame(2, keyframe = true))))
    }

    @Test
    fun keyframeWithoutConfigIsDelivered() {
        val got = feed(VideoPackets.split(frame(0, keyframe = true, config = null)))
        assertNotNull(got)
        assertNull(got!!.config)
    }

    @Test
    fun malformedPacketsAreIgnored() {
        val good = VideoPackets.split(frame(0, keyframe = true))[0]
        assertNull(VideoPackets.parse(ByteArray(0)))
        assertNull(VideoPackets.parse(good.copyOf(VideoPackets.HEADER)))
        // Index ≥ Anzahl
        assertNull(VideoPackets.parse(good.copyOf().also { it[11] = 1 }))
        // Anzahl 0
        assertNull(VideoPackets.parse(good.copyOf().also { it[13] = 0 }))
        // Drehung außerhalb 0..3
        assertNull(VideoPackets.parse(good.copyOf().also { it[9] = 4 }))
        // Breite 0
        assertNull(VideoPackets.parse(good.copyOf().also { it[14] = 0; it[15] = 0 }))
        // SPS/PPS-Länge größer als der Inhalt: kein Bild, aber auch kein Absturz.
        assertNull(reassembler.accept(good.copyOf().also { it[18] = 0x7f }))
        assertTrue(reassembler.takeKeyframeRequest())
    }

    @Test
    fun tooLargeFrameIsNotSplit() {
        val huge = frame(0, keyframe = true, size = VideoPackets.MAX_FRAGMENTS * VideoPackets.MAX_PACKET)
        assertTrue(VideoPackets.split(huge).isEmpty())
        assertTrue(VideoPackets.split(frame(0, size = 0)).isEmpty())
    }

    private companion object {
        /** SPS und PPS mit Startcodes, wie sie ein Encoder liefert. */
        val CONFIG = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0xc0.toByte(), 0x1e, 0, 0, 0, 1, 0x68, 0xce.toByte(), 0x3c, 0x80.toByte())
    }
}

class VideoDelayMonitorTest {
    private var clock = 0L
    private val monitor = VideoDelayMonitor { clock }

    @Test
    fun steadyDelayIsFine() {
        // Uhren beliebig versetzt, Laufzeit schwankt um 60 ms.
        repeat(500) { i ->
            clock = 5_000_000L + i * 40L + (i % 3) * 30L
            assertFalse(monitor.onFrame(i * 40L))
        }
    }

    @Test
    fun growingDelayIsReportedRateLimited() {
        var reports = 0
        var firstReportAt = -1L
        repeat(150) { i ->
            // Jedes Bild kommt 10 ms später als das vorige: es staut sich.
            clock = 1_000L + i * 50L
            if (monitor.onFrame(i * 40L)) {
                reports++
                if (firstReportAt < 0) firstReportAt = clock
            }
        }
        assertTrue("Stau nicht erkannt", reports > 0)
        // Erst ab 400 ms zu viel, das eine halbe Sekunde lang.
        assertTrue(firstReportAt >= 1_000L + 40 * 50L)
        // 150 Bilder über 7,5 s: höchstens alle 2 s eine Meldung.
        assertTrue("$reports Meldungen", reports <= 3)
    }

    @Test
    fun shortSpikeIsIgnored() {
        repeat(50) { i ->
            clock = i * 40L
            monitor.onFrame(i * 40L)
        }
        // Ein Bild hängt 600 ms, die folgenden kommen gleich hinterher: Das ist noch kein Stau.
        var arrival = 50 * 40L + 600
        for (i in 50 until 80) {
            clock = maxOf(arrival, i * 40L)
            assertFalse(monitor.onFrame(i * 40L))
            arrival = clock + 1
        }
    }
}
