package eu.threedns.meshup.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPresetsTest {
    private val phone4k = VideoInfo(width = 2160, height = 3840, fps = 60f, durationMs = 30_000, bitrate = 48_000_000, size = 180_000_000, hasAudio = true)

    @Test
    fun portraitVideoKeepsOrientationAndShortSide() {
        val plan = VideoPresets.plan(phone4k, MediaQuality.MEDIUM)
        assertEquals(720, plan.width)
        assertEquals(1280, plan.height)
        assertEquals(60f, plan.fps)
        assertTrue(plan.transcode)
    }

    @Test
    fun bitrateGrowsWithFpsSublinearly() {
        val b30 = VideoPresets.videoBitrate(1280, 720, 30f, MediaQuality.MEDIUM)
        val b60 = VideoPresets.videoBitrate(1280, 720, 60f, MediaQuality.MEDIUM)
        assertEquals(2_350_080, b30)
        assertTrue(b60 > b30 && b60 < 2 * b30)
    }

    @Test
    fun presetsAreOrdered() {
        val low = VideoPresets.plan(phone4k, MediaQuality.LOW)
        val mid = VideoPresets.plan(phone4k, MediaQuality.MEDIUM)
        val high = VideoPresets.plan(phone4k, MediaQuality.HIGH)
        assertTrue(low.estimatedBytes < mid.estimatedBytes && mid.estimatedBytes < high.estimatedBytes)
        assertTrue(high.estimatedBytes < phone4k.size)
    }

    @Test
    fun neverInflatesSmallVideos() {
        val small = VideoInfo(width = 640, height = 360, fps = 25f, durationMs = 60_000, bitrate = 400_000, size = 3_000_000, hasAudio = true)
        val plan = VideoPresets.plan(small, MediaQuality.HIGH)
        assertFalse("bereits klein → Original senden", plan.transcode)
        assertEquals(small.size, plan.estimatedBytes)
    }

    @Test
    fun statusAudioNeverGetsFewerBitsThanTheOriginal() {
        fun keep(audio: Int, hasAudio: Boolean = true) =
            VideoPresets.audioBitrateKeeping(phone4k.copy(hasAudio = hasAudio, audioBitrate = audio), MediaQuality.MEDIUM)
        assertEquals("Opus 121 kbit/s bleibt bei 121", 121_388, keep(121_388))
        assertEquals("unbekannt → Vorgabe der Stufe", 96_000, keep(0))
        assertEquals("schwacher Ton wird nicht noch schwächer", 96_000, keep(48_000))
        assertEquals("unkomprimierter Ton: Obergrenze des Encoders", VideoPresets.MAX_AUDIO_BITRATE, keep(1_536_000))
        assertEquals("ohne Tonspur", 0, keep(121_388, hasAudio = false))
    }

    @Test
    fun chunkSizeStaysWithinLimits() {
        assertEquals(256 * 1024, FileTransfers.chunkSizeFor(50L * 1024 * 1024))
        assertEquals(512 * 1024, FileTransfers.chunkSizeFor(2L * 1024 * 1024 * 1024))
        assertTrue(2L * 1024 * 1024 * 1024 / FileTransfers.chunkSizeFor(2L * 1024 * 1024 * 1024) <= 4096)
    }
}
