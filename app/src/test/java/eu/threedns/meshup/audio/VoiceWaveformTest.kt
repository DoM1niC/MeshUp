package eu.threedns.meshup.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Verdichtung und Normierung der Wellenform mit künstlichen Signalen (Stille, Sprache, leise/laut). */
class VoiceWaveformTest {

    // ---------------------------------------------------------------- Signale

    private val rate = 16_000

    /** Silbe: Ton mit Obertönen unter einer Hann-Hüllkurve, Spitze bei [db] dBFS. */
    private fun syllable(ms: Int, db: Double): FloatArray {
        val n = rate * ms / 1000
        val amp = 10.0.pow(db / 20)
        return FloatArray(n) { i ->
            val env = sin(PI * i / n).pow(2)
            val t = i.toDouble() / rate
            (amp * env * (0.6 * sin(2 * PI * 140 * t) + 0.3 * sin(2 * PI * 280 * t) + 0.1 * sin(2 * PI * 420 * t))).toFloat()
        }
    }

    /** Rauschen bei [db] dBFS (Spitze), reproduzierbar. */
    private fun noise(ms: Int, db: Double, random: Random): FloatArray {
        val amp = 10.0.pow(db / 20)
        return FloatArray(rate * ms / 1000) { ((random.nextDouble() * 2 - 1) * amp).toFloat() }
    }

    private fun silence(ms: Int) = FloatArray(rate * ms / 1000)

    /** Sprache-artig: Silben mit kurzen Lücken, dazwischen Pausen mit Raumrauschen. */
    private fun speech(seconds: Int, db: Double, noiseDb: Double = -60.0, seed: Long = 1): FloatArray {
        val random = Random(seed)
        val parts = ArrayList<FloatArray>()
        var ms = 0
        while (ms < seconds * 1000) {
            val words = 2 + random.nextInt(4)
            repeat(words) {
                val len = 120 + random.nextInt(160)
                val syl = syllable(len, db - random.nextDouble() * 6)
                val bed = noise(len, noiseDb, random)
                parts += FloatArray(syl.size) { syl[it] + bed[it] }
                parts += noise(40, noiseDb, random)
                ms += len + 40
            }
            val pause = 250 + random.nextInt(400)
            parts += noise(pause, noiseDb, random)
            ms += pause
        }
        return concat(parts)
    }

    private fun concat(parts: List<FloatArray>): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    private fun frames(pcm: FloatArray): FloatArray {
        val meter = VoiceWaveform.FrameMeter(rate, 1)
        pcm.forEach(meter::add)
        return meter.frames()
    }

    private fun levels(w: ByteArray) = w.map { (it.toInt() and 0xff) / 255.0 }

    private fun std(v: List<Double>): Double {
        val mean = v.average()
        return sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size)
    }

    /** So rechnete VoiceRecorder.kt bis f9d1dd8: −50..0 dBFS → 0..1, 48 Balken, Maximum je Balken. */
    private fun oldWaveform(frames: FloatArray): ByteArray {
        val levels = frames.map { a -> if (a <= 0f) 0f else ((20 * log10(a.toDouble()) + 50) / 50).toFloat().coerceIn(0f, 1f) }
        return ByteArray(48) { i ->
            val from = i * levels.size / 48
            val to = maxOf(from + 1, (i + 1) * levels.size / 48)
            ((levels.subList(from, to.coerceAtMost(levels.size)).maxOrNull() ?: 0f) * 255).toInt().coerceIn(0, 255).toByte()
        }
    }

    // ---------------------------------------------------------------- Verdichtung und Normierung

    @Test
    fun silenceStaysFlat() {
        assertArrayEquals(ByteArray(64), VoiceWaveform.fromFrames(frames(silence(3000))))
        // Leises Rauschen (stummes Mikrofon, −66 dBFS) ist keine Sprache.
        assertArrayEquals(ByteArray(64), VoiceWaveform.fromFrames(frames(noise(3000, -66.0, Random(3)))))
        assertArrayEquals(ByteArray(64), VoiceWaveform.fromFrames(FloatArray(0)))
    }

    @Test
    fun speechShowsSyllablesAndFlatPauses() {
        val pcm = speech(8, db = -8.0, noiseDb = -58.0)
        val wave = levels(VoiceWaveform.fromFrames(frames(pcm)))
        assertEquals(64, wave.size)
        assertTrue("lauteste Stelle voll: ${wave.max()}", wave.max() > 0.97)
        assertTrue("Pausen flach: ${wave.min()}", wave.min() < 0.05)
        assertTrue("deutliche Unterschiede, std ${std(wave)}", std(wave) > 0.25)
        assertTrue("nicht alles hoch", wave.count { it > 0.75 } < 48)
    }

    @Test
    fun quietAndLoudPassagesStayDistinguishable() {
        // Erst 18 dB leiser (abgewandt, halblaut), dann laut.
        val quiet = speech(6, db = -24.0, noiseDb = -62.0, seed = 7)
        val loud = speech(6, db = -6.0, noiseDb = -62.0, seed = 8)
        val wave = levels(VoiceWaveform.fromFrames(frames(concat(listOf(quiet, loud)))))
        val first = wave.subList(0, 30)
        val second = wave.subList(34, 64)
        // Leise bleibt sichtbar (komprimiert), laut ist klar höher, Pausen bleiben flach.
        assertTrue("leise sichtbar: ${first.max()}", first.max() in 0.3..0.8)
        assertTrue("laut voll: ${second.max()}", second.max() > 0.95)
        assertTrue("laut höher als leise", second.average() > first.average() + 0.2)
        assertTrue("Pausen flach: ${first.min()}", first.min() < 0.05)
        // Selbst 26 dB leiser (Flüstern) ist noch mehr als Stille.
        val whisper = speech(6, db = -32.0, noiseDb = -62.0, seed = 7)
        val mixed = levels(VoiceWaveform.fromFrames(frames(concat(listOf(whisper, loud)))))
        assertTrue("Flüstern sichtbar: ${mixed.subList(0, 30).max()}", mixed.subList(0, 30).max() > 0.12)
    }

    @Test
    fun roomNoiseIsSubtracted() {
        // Straße: Rauschen bei −30 dBFS, Sprache bei −6 dBFS.
        val pcm = speech(10, db = -6.0, noiseDb = -30.0, seed = 11)
        val wave = levels(VoiceWaveform.fromFrames(frames(pcm)))
        assertTrue("Rauschen flach: ${wave.min()}", wave.min() < 0.12)
        assertTrue("std ${std(wave)}", std(wave) > 0.2)
    }

    @Test
    fun longMessagesDoNotTurnIntoABlock() {
        // Die Ursache von „immer gleich“: Bei 30 s Sprache war bisher fast jeder Balken über ¾ hoch.
        val frames = frames(speech(30, db = -8.0, noiseDb = -55.0, seed = 5))
        val old = levels(oldWaveform(frames)).map { (3 + it * 23) / 26 } // Höhe wie in der alten Blase
        assertTrue("bisher ${old.count { it >= 0.75 }} von 48 hoch", old.count { it >= 0.75 } >= 36)
        val wave = levels(VoiceWaveform.fromFrames(frames))
        assertTrue("neu ${wave.count { it >= 0.75 }} von 64 hoch", wave.count { it >= 0.75 } < 40)
        assertTrue("neu std ${std(wave)} statt ${std(old)}", std(wave) > std(old) + 0.08)
    }

    @Test
    fun differentRecordingsLookDifferent() {
        val a = VoiceWaveform.fromFrames(frames(speech(12, db = -8.0, seed = 21)))
        val b = VoiceWaveform.fromFrames(frames(speech(12, db = -8.0, seed = 22)))
        val diff = a.indices.sumOf { abs((a[it].toInt() and 0xff) - (b[it].toInt() and 0xff)) } / a.size.toDouble()
        assertTrue("mittlerer Unterschied $diff", diff > 40)
    }

    @Test
    fun shortRecordingFillsAllBars() {
        // 0,9 s = 18 Fenster für 64 Balken: dazwischen interpoliert, an den Rändern still.
        val pcm = concat(listOf(silence(150), syllable(300, -10.0), silence(150), syllable(250, -14.0), silence(50)))
        val wave = levels(VoiceWaveform.fromFrames(frames(pcm)))
        assertEquals(64, wave.size)
        assertTrue(wave.first() < 0.05 && wave.last() < 0.1)
        assertTrue(wave.max() > 0.97)
        assertTrue("weich interpoliert", wave.zipWithNext().all { (x, y) -> abs(x - y) < 0.5 })
    }

    @Test
    fun fixedVectorsMatchTheComputer() {
        // Gleiche Vektoren in desktop/test/voicewave.test.js – beide Seiten rechnen bitgleich.
        val long = intArrayOf(
            410, 1149, 1661, 1843, 1661, 1149, 410, 25, 18, 23, 16, 20, 73, 204, 295, 328, 295, 204, 73, 23, 16, 20, 25, 18, 410,
            1149, 1661, 1843, 1661, 1149, 410, 20, 25, 18, 23, 16, 73, 204, 295, 328, 295, 204, 73, 18, 23, 16, 20, 25, 410, 1149,
            1661, 1843, 1661, 1149, 410, 16, 20, 25, 18, 23, 73, 204, 295, 328, 295, 204, 73, 25, 18, 23, 16, 20, 410, 1149, 1661,
            1843, 1661, 1149, 410, 23, 16, 20, 25, 18, 73, 204, 295, 328, 295, 204, 73, 20, 25, 18, 23, 16, 410, 1149, 1661, 1843,
        )
        val longExpected = intArrayOf(
            144, 232, 255, 232, 144, 2, 4, 0, 71, 123, 126, 100, 21, 0, 3, 53, 218, 251, 247, 180, 1, 2, 4, 15, 111, 130, 111, 45, 1, 0, 3, 180,
            247, 251, 218, 50, 1, 2, 4, 71, 126, 123, 71, 6, 1, 0, 55, 232, 255, 232, 144, 1, 1, 2, 45, 111, 126, 100, 18, 6, 1, 0, 180, 251,
        )
        val short = intArrayOf(1, 402, 760, 1034, 1194, 1223, 12, 12, 12, 173, 234, 616, 930, 1142, 1228, 12, 12, 12, 343, 62, 460, 807, 1066, 1207, 12, 12, 12, 506, 112, 294)
        val shortExpected = intArrayOf(
            0, 0, 52, 178, 199, 220, 231, 242, 247, 253, 254, 255, 134, 20, 0, 0, 0, 0, 9, 60, 117, 126, 137, 168, 201, 216, 231, 240, 247, 252, 254, 163,
            37, 0, 0, 0, 0, 4, 67, 158, 106, 61, 104, 165, 196, 215, 229, 239, 247, 251, 193, 58, 0, 0, 0, 0, 0, 60, 167, 146, 101, 108, 136, 150,
        )
        fun unsigned(b: ByteArray) = IntArray(b.size) { b[it].toInt() and 0xff }
        assertArrayEquals(longExpected, unsigned(VoiceWaveform.fromFrames(FloatArray(long.size) { long[it] / 4096f })))
        assertArrayEquals(shortExpected, unsigned(VoiceWaveform.fromFrames(FloatArray(short.size) { short[it] / 4096f })))
    }

    // ---------------------------------------------------------------- Altes Format, fehlende Wellenform

    @Test
    fun needsAnalysisForMissingPlaceholderAndOldFormat() {
        assertTrue(VoiceWaveform.needsAnalysis(null))
        assertTrue(VoiceWaveform.needsAnalysis(ByteArray(0)))
        assertTrue("Platzhalter vom Computer", VoiceWaveform.needsAnalysis(ByteArray(48)))
        assertTrue("nur Nullen", VoiceWaveform.needsAnalysis(ByteArray(64)))
        assertTrue("altes Format", VoiceWaveform.needsAnalysis(ByteArray(48) { (100 + it).toByte() }))
        assertFalse(VoiceWaveform.needsAnalysis(ByteArray(64) { (it * 3).toByte() }))
        assertFalse("gleichmäßiger Ton ist echt", VoiceWaveform.needsAnalysis(ByteArray(64) { 255.toByte() }))
    }

    @Test
    fun legacyWaveformsGetContrast() {
        val legacy = intArrayOf(0, 0, 120, 200, 230, 250, 255, 240, 180, 60, 0, 0).let { p -> ByteArray(48) { p[it % p.size].toByte() } }
        val expected = intArrayOf(
            0, 0, 0, 72, 152, 196, 226, 249, 255, 240, 194, 117, 18, 0, 0, 0, 0, 0, 0, 72, 152, 196, 226, 249, 255, 240, 194, 117, 18, 0, 0, 0,
            0, 0, 0, 72, 152, 196, 226, 249, 255, 240, 194, 117, 18, 0, 0, 0, 0, 0, 0, 72, 152, 196, 226, 249, 255, 240, 194, 117, 18, 0, 0, 0,
        )
        val converted = VoiceWaveform.fromLegacy(legacy)
        assertArrayEquals(expected, IntArray(64) { converted[it].toInt() and 0xff })
        // Fast überall hoch (wie bisher bei längeren Nachrichten) bekommt Unterschiede.
        val saturated = ByteArray(48) { (215 + (it * 37) % 41).toByte() }
        assertTrue(std(levels(VoiceWaveform.fromLegacy(saturated))) > std(levels(saturated)) * 2)
        assertArrayEquals("Platzhalter bleibt flach", ByteArray(64), VoiceWaveform.fromLegacy(ByteArray(48)))
    }

    @Test
    fun displayLevels() {
        assertArrayEquals(FloatArray(64), VoiceWaveform.forDisplay(null), 0f)
        assertArrayEquals(FloatArray(64), VoiceWaveform.forDisplay(ByteArray(48)), 0f)
        val wave = ByteArray(64) { (it * 4).toByte() }
        val shown = VoiceWaveform.forDisplay(wave)
        assertEquals(64, shown.size)
        assertEquals("Spitze auf voller Höhe", 1f, shown[63], 1e-6f)
        assertEquals(124 / 252f, shown[31], 1e-6f)
        assertEquals(64, VoiceWaveform.forDisplay(ByteArray(48) { 200.toByte() }).size)
    }

    @Test
    fun quietNetworkWaveformIsScaledToFullHeight() {
        // WhatsApp (0…100) nach dem früheren Teilen durch 4: höchstens 25 – vorher nur flache Punkte.
        val wa = ByteArray(64) { (it % 26).toByte() }
        val shown = VoiceWaveform.forDisplay(wa)
        assertEquals(1f, shown.max(), 1e-6f)
        assertEquals(13 / 25f, shown[13], 1e-6f)
    }

    @Test
    fun resampleForTheAvailableWidth() {
        val levels = FloatArray(64) { if (it % 2 == 0) 1f else 0f }
        val down = VoiceWaveform.resample(levels, 32)
        assertEquals(32, down.size)
        down.forEach { assertEquals(0.5f, it, 1e-6f) }
        val ramp = FloatArray(64) { it / 63f }
        val up = VoiceWaveform.resample(ramp, 100)
        assertEquals(100, up.size)
        assertTrue(up.toList().zipWithNext().all { (a, b) -> b >= a })
        assertEquals(0f, up.first(), 1e-6f)
        assertEquals(1f, up.last(), 1e-6f)
        val odd = VoiceWaveform.resample(ramp, 37)
        assertEquals(37, odd.size)
        assertTrue(odd.toList().zipWithNext().all { (a, b) -> b > a })
        assertArrayEquals(ramp, VoiceWaveform.resample(ramp, 64), 0f)
        assertEquals(10, VoiceWaveform.resample(FloatArray(0), 10).size)
    }

    // ---------------------------------------------------------------- Fenster aus PCM, Live-Pegel

    @Test
    fun frameMeterTakesPeaksPerWindow() {
        val meter = VoiceWaveform.FrameMeter(48_000, 1)
        repeat(48_000) { meter.add((0.5 * sin(2 * PI * 440 * it / 48_000)).toFloat()) }
        val frames = meter.frames()
        assertEquals(20, frames.size)
        frames.forEach { assertEquals(0.5f, it, 0.01f) }
    }

    @Test
    fun frameMeterHandlesStereoPcm16AndPartialWindows() {
        // 16 kHz stereo: 800 Abtastzeitpunkte je Fenster; rechts lauter als links.
        val meter = VoiceWaveform.FrameMeter(16_000, 2)
        val buffer = ByteBuffer.allocate(2 * 2 * 2000).order(ByteOrder.LITTLE_ENDIAN)
        repeat(2000) {
            buffer.putShort((1000).toShort())
            buffer.putShort((if (it < 800) 16384 else -8192).toShort())
        }
        buffer.flip()
        meter.addPcm16(buffer)
        val frames = meter.frames()
        // 2000 = 2 volle Fenster + 400 (genau die Hälfte zählt mit).
        assertEquals(3, frames.size)
        assertEquals(0.5f, frames[0], 1e-4f)
        assertEquals(0.25f, frames[1], 1e-4f)
        assertEquals(0.25f, frames[2], 1e-4f)
        val few = VoiceWaveform.FrameMeter(16_000, 1)
        repeat(300) { few.add(0.9f) }
        assertEquals("weniger als ein halbes Fenster zählt nicht", 0, few.frames().size)
    }

    @Test
    fun liveLevelFollowsTheMicrophone() {
        assertEquals(0f, VoiceWaveform.liveLevel(0f), 0f)
        assertEquals(0f, VoiceWaveform.liveLevel(10.0.pow(-60.0 / 20).toFloat()), 0f)
        assertEquals(1f, VoiceWaveform.liveLevel(10.0.pow(-1.0 / 20).toFloat()), 0f)
        val steps = (-56..-2 step 2).map { VoiceWaveform.liveLevel(10.0.pow(it / 20.0).toFloat()) }
        assertTrue(steps.zipWithNext().all { (a, b) -> b > a })
        // Laute und sehr laute Silben bleiben unterscheidbar.
        assertTrue(VoiceWaveform.liveLevel(10.0.pow(-12.0 / 20).toFloat()) < 0.8f)
    }
}
