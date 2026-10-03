package eu.threedns.meshup.audio

import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.data.ViewOnce
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PayloadBudget
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Lange Sprachnachrichten: was in einen Umschlag passt, was als Datei geht und woran der Empfänger sie erkennt. */
class VoiceLimitsTest {
    /** Opus ist wie JPEG praktisch zufällig verteilt; 16 kbit/s plus Ogg ≈ 2,1 KB je Sekunde. */
    private fun opus(seconds: Int) = Random(seconds).nextBytes(seconds * 2_100)

    private fun voice(bytes: ByteArray, seconds: Int) = Payload.Message(
        id = "3f1c2a9e-0000-4000-8000-000000000001",
        sentAt = 1_790_000_000_000,
        groupId = "3f1c2a9e-0000-4000-8000-0000000000ff",
        replyTo = "3f1c2a9e-0000-4000-8000-000000000002",
        audio = bytes,
        audioDurationMs = seconds * 1000,
        waveform = ByteArray(VoiceWaveform.BARS) { (it * 4).toByte() },
        expiresInMs = 7 * 24 * 3600_000L,
    )

    private val offer = FileOffer(
        fileId = ByteArray(16) { it.toByte() },
        name = VoiceLimits.fileName("20261003_1200"),
        mime = VoiceLimits.MIME,
        size = 600_000,
        chunkSize = 256 * 1024,
        key = ByteArray(32) { 7 },
        hashes = ByteArray(3 * 32) { 9 },
        durationMs = 300_000,
    )

    @Test
    fun fiveMinutesNeverFitIntoAnEnvelope() {
        // Darum scheiterten Sprachnachrichten über ~3½ Minuten: kodiert fast doppelt so groß.
        assertFalse(PayloadBudget.fits(voice(opus(300), 300)))
        assertFalse(PayloadBudget.fits(voice(opus(215), 215)))
        assertTrue(PayloadBudget.fits(voice(opus(120), 120)))
    }

    @Test
    fun anonymousLimitAlwaysFits() {
        // Als Pseudonym gibt es keine Dateien: Die Aufnahme endet vorher, und das passt sicher.
        val seconds = VoiceLimits.INLINE_MS / 1000
        val bytes = Random(1).nextBytes(VoiceLimits.INLINE_FILE_BYTES)
        assertTrue(PayloadBudget.fits(voice(bytes, seconds)))
        assertTrue(PayloadBudget.fits(ViewOnce.wrap(voice(bytes, seconds), ViewOnce.Kind.VOICE, ResourceTexts.GERMAN)))
        assertTrue(VoiceLimits.INLINE_FILE_BYTES <= MediaFiles.MAX_VOICE_BYTES)
        assertEquals(VoiceLimits.INLINE_MS, VoiceLimits.recordingLimitMs(anonymous = true))
        assertEquals(VoiceLimits.MAX_MS, VoiceLimits.recordingLimitMs(anonymous = false))
        // 30 Minuten bei 16 kbit/s passen in die Höchstgröße einer Aufnahme.
        assertTrue(VoiceLimits.MAX_MS / 1000 * 2_100 < VoiceLimits.MAX_FILE_BYTES)
    }

    @Test
    fun receiverRecognisesVoiceFiles() {
        assertTrue(VoiceLimits.isVoiceFile("audio/ogg", 600_000, 300_000, inlineAudio = false))
        // Ohne Dauer, als Video, mit Tondaten im Umschlag oder riesig: eine gewöhnliche Datei.
        assertFalse(VoiceLimits.isVoiceFile("audio/ogg", 600_000, 0, inlineAudio = false))
        assertFalse(VoiceLimits.isVoiceFile("video/mp4", 600_000, 300_000, inlineAudio = false))
        assertFalse(VoiceLimits.isVoiceFile("audio/ogg", 600_000, 300_000, inlineAudio = true))
        assertFalse(VoiceLimits.isVoiceFile("audio/ogg", VoiceLimits.MAX_RECEIVED_FILE_BYTES + 1, 300_000, inlineAudio = false))
    }

    @Test
    fun voiceFileTravelsWithDurationAndWaveform() {
        // Auf dem Draht: Manifest statt Tondaten, Dauer und Wellenform wie bei jeder Sprachnachricht.
        val wire = voice(opus(1), 300).copy(audio = null, file = offer)
        val decoded = Codec.decodePayload(Codec.encodePayload(wire)) as Payload.Message
        assertNull(decoded.audio)
        assertEquals(300_000, decoded.audioDurationMs)
        assertArrayEquals(wire.waveform, decoded.waveform)
        assertNotNull(decoded.file)
        assertTrue(VoiceLimits.isVoiceFile(decoded.file!!.mime, decoded.file!!.size, decoded.audioDurationMs, decoded.audio != null))
        // Ältere Versionen sehen eine Audiodatei mit Dauer.
        assertEquals(300_000, decoded.file!!.durationMs)
        assertTrue(decoded.file!!.name.endsWith(".ogg"))
    }

    @Test
    fun viewOnceVoiceFileKeepsItsDuration() {
        // „Einmal anhören“: Manifest und Dauer im eigenen Feld, ohne Wellenform; der Empfänger packt es wieder aus.
        val wrapped = ViewOnce.wrap(voice(opus(1), 300).copy(audio = null, file = offer), ViewOnce.Kind.VOICE, ResourceTexts.GERMAN)
        assertNull(wrapped.file)
        assertNull(wrapped.waveform)
        val unwrapped = ViewOnce.unwrap(Codec.decodePayload(Codec.encodePayload(wrapped)) as Payload.Message)!!
        assertEquals(300_000, unwrapped.audioDurationMs)
        assertNotNull(unwrapped.file)
        assertNull(unwrapped.file!!.thumbnail)
        assertTrue(VoiceLimits.isVoiceFile(unwrapped.file!!.mime, unwrapped.file!!.size, unwrapped.audioDurationMs, unwrapped.audio != null))
    }
}
