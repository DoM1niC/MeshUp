package eu.threedns.meshup.notifications

import eu.threedns.meshup.notifications.NotificationGroups.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Je Chat genau eine Benachrichtigung, alle in einer Gruppe mit Zusammenfassung – nie wird eine umgehängt, nie geht eine verloren. */
class NotificationGroupsTest {
    private val common = "msgs"
    private val g = NotificationGroups(common)

    @Test
    fun singleChatSitsInTheCommonGroupWithItsSummary() {
        assertEquals(listOf(Step.PostSummary, Step.Post(1, common)), g.post(1))
        assertTrue(g.summary)
        // Neue Nachricht im selben Chat: dieselbe Benachrichtigung.
        assertEquals(listOf(Step.PostSummary, Step.Post(1, common)), g.post(1))
    }

    @Test
    fun secondChatMovesNothing() {
        g.post(1)
        assertEquals(listOf(Step.PostSummary, Step.Post(2, common)), g.post(2))
        assertEquals(listOf(Step.PostSummary, Step.Post(3, common)), g.post(3))
        assertEquals(listOf(Step.PostSummary, Step.Post(2, common)), g.post(2))
    }

    @Test
    fun lastRemainingChatStaysWhereItIs() {
        g.post(1)
        g.post(2)
        g.post(3)
        assertEquals(listOf(Step.Cancel(3), Step.PostSummary), g.remove(3, cancel = true))
        // Chat 2 gelesen bzw. weggewischt: Die von Chat 1 wird nicht angefasst – sonst verschwände sie kurz.
        assertEquals(listOf(Step.PostSummary), g.remove(2, cancel = false))
        assertTrue(g.summary)
        assertEquals(listOf(Step.Cancel(1), Step.CancelSummary), g.remove(1, cancel = true))
        assertFalse(g.summary)
        assertEquals(emptySet<Int>(), g.members)
    }

    @Test
    fun removingSeveralAtOnceNeverMovesAnything() {
        g.post(1)
        g.post(2)
        g.post(3)
        // Ganze Gruppe weggewischt: alle auf einmal.
        assertEquals(listOf(Step.CancelSummary), g.removeAll(listOf(1, 2, 3), cancel = false))
        g.post(1)
        g.post(2)
        g.post(3)
        // Chat und Reaktion darin: Die übrige bleibt, nur die Zusammenfassung zeigt neue Zeilen.
        assertEquals(listOf(Step.Cancel(2), Step.Cancel(3), Step.PostSummary), g.removeAll(listOf(2, 3), cancel = true))
    }

    @Test
    fun cancellingAnUnknownNotificationChangesNothingElse() {
        g.post(1)
        assertEquals(listOf(Step.Cancel(9)), g.remove(9, cancel = true))
        assertEquals(emptyList<Step>(), g.remove(9, cancel = false))
        assertEquals(setOf(1), g.members)
    }

    @Test
    fun restoredStateOfAnOlderVersionMovesOnce() {
        // Nach einem Neustart: eine einzelne in der gemeinsamen Gruppe samt Zusammenfassung – bleibt so.
        g.restore(mapOf(1 to common), summaryActive = true)
        assertEquals(listOf(Step.PostSummary, Step.Post(1, common)), g.post(1))
        // Ältere Version: eine einzelne in ihrer eigenen Gruppe, ohne Zusammenfassung.
        val other = NotificationGroups(common)
        other.restore(mapOf(3 to null), summaryActive = false)
        assertEquals(other.own(3), other.groupOf(3))
        // Etwas anderes geht weg: nichts zu tun, keine Zusammenfassung.
        assertEquals(emptyList<Step>(), other.remove(9, cancel = false))
        assertEquals(listOf(Step.PostSummary, Step.Regroup(3, common), Step.Post(4, common)), other.post(4))
        assertEquals(listOf(Step.PostSummary), other.remove(4, cancel = false))
    }

    /**
     * Zufällige Abläufe gegen ein Modell der Benachrichtigungsleiste mit Androids Regel „wer die
     * Zusammenfassung entfernt, entfernt alle Kinder ihrer Gruppe“: Keine Benachrichtigung geht verloren,
     * über allen steht genau eine Zusammenfassung, und nie wird eine Benachrichtigung umgehängt.
     */
    @Test
    fun randomSequencesNeverLoseANotificationAndNeverShowTwoForOneChat() {
        val random = Random(42)
        repeat(300) {
            val groups = NotificationGroups(common)
            val shade = HashMap<Int, String>()
            var summary = false
            repeat(40) {
                val id = random.nextInt(5)
                val steps = when (random.nextInt(4)) {
                    0, 1 -> groups.post(id)
                    2 -> {
                        val cancel = random.nextBoolean()
                        if (!cancel) shade.remove(id) // vom Nutzer weggewischt
                        groups.remove(id, cancel)
                    }
                    else -> {
                        // Chat samt Reaktion entfernt bzw. die ganze Gruppe weggewischt.
                        val ids = listOf(id, (id + 1) % 5)
                        when {
                            random.nextBoolean() -> groups.removeAll(ids, cancel = true)
                            summary && random.nextBoolean() -> {
                                shade.clear()
                                summary = false
                                groups.removeAll(groups.members.toList(), cancel = false)
                            }
                            else -> {
                                ids.forEach { shade.remove(it) }
                                groups.removeAll(ids, cancel = false)
                            }
                        }
                    }
                }
                var posted = false
                for (step in steps) {
                    when (step) {
                        is Step.Post -> {
                            shade[step.id] = step.group
                            posted = true
                        }
                        is Step.Regroup -> throw AssertionError("nichts wird umgehängt")
                        is Step.Cancel -> shade.remove(step.id)
                        Step.PostSummary -> {
                            assertFalse("Zusammenfassung vor dem Kind", posted)
                            summary = true
                        }
                        Step.CancelSummary -> {
                            summary = false
                            shade.entries.removeIf { it.value == common }
                        }
                    }
                }
                assertEquals("nichts verloren, nichts zu viel", groups.members, shade.keys)
                assertEquals(groups.summary, summary)
                assertEquals("Zusammenfassung, solange etwas offen ist", shade.isNotEmpty(), summary)
                assertTrue(shade.values.all { it == common })
            }
        }
    }
}
