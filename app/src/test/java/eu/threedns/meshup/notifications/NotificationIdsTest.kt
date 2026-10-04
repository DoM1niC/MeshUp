package eu.threedns.meshup.notifications

import eu.threedns.meshup.audio.VoiceMediaSession
import eu.threedns.meshup.backup.BackupNotifications
import eu.threedns.meshup.files.PreparationNotifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * Benachrichtigungs-IDs dürfen sich nicht überschneiden – sonst ersetzt eine Benachrichtigung still
 * eine andere (so war die Wiedergabe von Sprachnachrichten lange auf der ID der Nachrichten-Zusammenfassung).
 */
class NotificationIdsTest {
    /** Alle Konstanten ID_… aus Notifier (auch private), ohne die Startwerte der Bereiche (…_BASE). */
    private fun ids(): Map<String, Int> = Notifier::class.java.declaredFields
        .filter { Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType && it.name.startsWith("ID_") }
        .associate { f -> f.isAccessible = true; f.name to f.getInt(null) }

    @Test
    fun singleIdsAreUniqueAndBelowTheRanges() {
        val singles = ids().filterKeys { !it.endsWith("_BASE") }
        assertTrue("keine IDs gefunden", singles.size >= 10)
        val doubles = singles.entries.groupBy({ it.value }, { it.key }).filterValues { it.size > 1 }
        assertTrue("doppelt vergeben: $doubles", doubles.isEmpty())
        val firstRange = ids().filterKeys { it.endsWith("_BASE") }.values.min()
        singles.forEach { (name, id) -> assertTrue("$name = $id liegt in einem ID-Bereich", id in 1 until firstRange) }
    }

    @Test
    fun rangesDoNotOverlap() {
        val bases = ids().filterKeys { it.endsWith("_BASE") }.values.sorted()
        assertEquals("Startwerte doppelt", bases.distinct(), bases)
        // Jeder Bereich hat Platz bis zum nächsten (mindestens 4096 Einträge).
        bases.zipWithNext().forEach { (a, b) -> assertTrue("Bereiche $a und $b zu eng", b - a >= 4096) }
    }

    @Test
    fun channelsAreUnique() {
        // Auch der Hinweis zur Akku-Optimierung hat seinen eigenen Kanal – sonst wäre er mit dem ruhigen Dienst-Kanal aus.
        val channels = Notifier::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java && it.name.startsWith("CHANNEL_") }
            .associate { f -> f.isAccessible = true; f.name to f.get(null) as String }
        assertTrue("keine Kanäle gefunden", channels.size >= 10)
        val doubles = channels.entries.groupBy({ it.value }, { it.key }).filterValues { it.size > 1 }
        assertTrue("doppelt vergeben: $doubles", doubles.isEmpty())
        assertTrue(Notifier.CHANNEL_SERVICE_BATTERY != Notifier.CHANNEL_SERVICE)
    }

    @Test
    fun voicePlaybackHasItsOwnId() {
        assertEquals(Notifier.ID_VOICE_PLAYBACK, VoiceMediaSession.NOTIFICATION_ID)
        assertTrue(VoiceMediaSession.NOTIFICATION_ID != Notifier.ID_MESSAGES_SUMMARY)
    }

    @Test
    fun mediaPreparationHasItsOwnIdsAndGroup() {
        assertEquals(Notifier.ID_MEDIA_PREPARATION, PreparationNotifications.ID)
        assertEquals(Notifier.ID_MEDIA_PREPARATION_SUMMARY, PreparationNotifications.SUMMARY_ID)
        // Außerhalb des Notifier vergeben (Backup, Teilen samt Hinweis aus dem Hintergrund, Update) – auch damit keine Überschneidung.
        val outside = listOf(BackupNotifications.ID, 0x73686172, eu.threedns.meshup.share.ShareNotifications.HINT_ID, 0x75706474)
        assertTrue(ids().values.none { it in outside })
        assertEquals(outside.size, outside.toSet().size)
        // Eigene Gruppe – sonst bündelt Android den Fortschritt mit Chats oder der Dienst-Benachrichtigung.
        val groups = listOf(
            PreparationNotifications.GROUP,
            Notifier.GROUP_MESSAGES,
            Notifier.GROUP_RADIO,
            Notifier.GROUP_SOS_ACTIVE,
            Notifier.GROUP_SOS_RESPONSE,
        )
        assertEquals(groups.size, groups.toSet().size)
    }
}
