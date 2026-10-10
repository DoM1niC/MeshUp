package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.audio.MusicState
import eu.threedns.meshup.audio.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Was eine Blase von der Wiedergabe sieht: Zwischen zwei Sekunden bleibt es gleich – so setzt sie sich nicht mit jeder
 * Meldung des Players (alle 50 bzw. 200 ms) neu zusammen, erst mit der nächsten Sekunde.
 */
class PlaybackShownTest {
    @Test
    fun voiceChangesOnlyWithTheSecond() {
        val at = { ms: Int -> VoiceShown.of(PlaybackState("m", playing = true, positionMs = ms, durationMs = 9_000)) }
        assertEquals(at(1_000), at(1_050))
        assertEquals(at(1_000), at(1_999))
        assertNotEquals(at(1_999), at(2_000))
        // Ganz am Anfang „noch nicht gestartet“ (die Blase zeigt dann die Länge), danach die Stelle.
        assertFalse(at(0).started)
        assertTrue(at(50).started)
        assertEquals(0, at(50).second)
        // Anhalten, Hörmuschel und Länge zählen sofort.
        assertNotEquals(at(1_000), VoiceShown.of(PlaybackState("m", playing = false, positionMs = 1_000, durationMs = 9_000)))
        assertNotEquals(at(1_000), VoiceShown.of(PlaybackState("m", playing = true, positionMs = 1_000, durationMs = 9_000, earpiece = true)))
    }

    @Test
    fun musicChangesOnlyWithTheSecond() {
        val at = { ms: Int -> MusicShown.of(MusicState(messageId = "m", playing = true, positionMs = ms, durationMs = 200_000)) }
        assertEquals(at(61_000), at(61_800))
        assertNotEquals(at(61_800), at(62_000))
        assertNotEquals(at(61_000), MusicShown.of(MusicState(messageId = "m", playing = true, buffering = true, positionMs = 61_000, durationMs = 200_000)))
    }
}
