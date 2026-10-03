package eu.threedns.meshup.notifications

import eu.threedns.meshup.notifications.NotificationGroups.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Je Chat genau eine Benachrichtigung, Zusammenfassung erst ab zwei – und nie geht eine verloren. */
class NotificationGroupsTest {
    private val common = "msgs"
    private val g = NotificationGroups(common)

    @Test
    fun singleChatHasItsOwnGroupAndNoSummary() {
        assertEquals(listOf(Step.Post(1, g.own(1))), g.post(1))
        assertFalse(g.summary)
        // Neue Nachricht im selben Chat: dieselbe Benachrichtigung, weiter ohne Zusammenfassung.
        assertEquals(listOf(Step.Post(1, g.own(1))), g.post(1))
        assertFalse(g.summary)
    }

    @Test
    fun secondChatBringsTheSummaryFirstAndMovesTheFirstChat() {
        g.post(1)
        assertEquals(listOf(Step.PostSummary, Step.Regroup(1, common), Step.Post(2, common)), g.post(2))
        assertTrue(g.summary)
        assertEquals(listOf(Step.PostSummary, Step.Post(3, common)), g.post(3))
        assertEquals(listOf(Step.PostSummary, Step.Post(2, common)), g.post(2))
    }

    @Test
    fun lastRemainingChatLeavesTheGroupBeforeTheSummaryGoes() {
        g.post(1)
        g.post(2)
        g.post(3)
        assertEquals(listOf(Step.Cancel(3), Step.PostSummary), g.remove(3, cancel = true))
        // Weggewischt: die übrige wechselt erst in ihre eigene Gruppe, dann geht die Zusammenfassung.
        assertEquals(listOf(Step.Regroup(1, g.own(1)), Step.CancelSummary), g.remove(2, cancel = false))
        assertFalse(g.summary)
        assertEquals(listOf(Step.Cancel(1)), g.remove(1, cancel = true))
        assertEquals(emptySet<Int>(), g.members)
    }

    @Test
    fun removingSeveralAtOnceNeverMovesARemovedOne() {
        g.post(1)
        g.post(2)
        g.post(3)
        // Ganze Gruppe weggewischt: alle auf einmal, nichts wird verschoben (und damit wieder gezeigt).
        assertEquals(listOf(Step.CancelSummary), g.removeAll(listOf(1, 2, 3), cancel = false))
        g.post(1)
        g.post(2)
        g.post(3)
        // Chat und Reaktion darin: übrig bleibt eine, die erst ihre Gruppe wechselt.
        assertEquals(listOf(Step.Cancel(2), Step.Cancel(3), Step.Regroup(1, g.own(1)), Step.CancelSummary), g.removeAll(listOf(2, 3), cancel = true))
    }

    @Test
    fun cancellingAnUnknownNotificationChangesNothingElse() {
        g.post(1)
        assertEquals(listOf(Step.Cancel(9)), g.remove(9, cancel = true))
        assertEquals(emptyList<Step>(), g.remove(9, cancel = false))
        assertEquals(setOf(1), g.members)
    }

    @Test
    fun restoredStateIsRepairedOnTheNextChange() {
        // Nach einem Neustart: eine einzelne hing noch in der gemeinsamen Gruppe samt Zusammenfassung.
        g.restore(mapOf(1 to common), summaryActive = true)
        assertEquals(listOf(Step.Post(1, g.own(1)), Step.CancelSummary), g.post(1))
        val other = NotificationGroups(common)
        other.restore(mapOf(1 to common, 2 to common, 3 to null), summaryActive = true)
        assertEquals(other.own(3), other.groupOf(3))
        assertEquals(listOf(Step.PostSummary, Step.Regroup(3, common), Step.Post(4, common)), other.post(4))
    }

    /**
     * Zufällige Abläufe gegen ein Modell der Benachrichtigungsleiste mit Androids Regel „wer die
     * Zusammenfassung entfernt, entfernt alle Kinder ihrer Gruppe“: Keine Benachrichtigung geht verloren,
     * ab zwei gibt es genau eine Zusammenfassung über allen, eine einzelne steht immer allein.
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
                        is Step.Regroup -> {
                            assertTrue("verschiebt nur Gezeigte", shade.containsKey(step.id))
                            shade[step.id] = step.group
                        }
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
                assertEquals("Zusammenfassung genau ab zwei", shade.size >= 2, summary)
                if (summary) assertTrue(shade.values.all { it == common })
                if (shade.size == 1) assertEquals(groups.own(shade.keys.first()), shade.values.first())
            }
        }
    }
}
