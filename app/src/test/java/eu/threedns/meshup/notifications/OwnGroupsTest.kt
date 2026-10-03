package eu.threedns.meshup.notifications

import eu.threedns.meshup.sos.SosNotifications
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Funk und Notruf hängen je in einer eigenen Gruppe – nie in der der Chats oder des Dienstes. */
class OwnGroupsTest {
    @Test
    fun radioAndSosNeverShareAGroup() {
        val chats = NotificationGroups(Notifier.GROUP_MESSAGES)
        val groups = listOf(
            Notifier.GROUP_RADIO,
            Notifier.GROUP_SOS_ACTIVE,
            Notifier.GROUP_SOS_RESPONSE,
            Notifier.sosAlertGroup(Notifier.ID_SOS_ALERT_BASE + 1),
            Notifier.sosAlertGroup(Notifier.ID_SOS_ALERT_BASE + 2),
            Notifier.GROUP_MESSAGES,
            chats.own(Notifier.ID_RADIO),
            chats.own(Notifier.ID_SOS_ACTIVE),
        )
        assertEquals(groups.size, groups.toSet().size)
        // Zwei Notrufe zugleich: zwei Gruppen, sonst bündelte Android sie ohne Zusammenfassung.
        assertNotEquals(Notifier.sosAlertGroup(200_001), Notifier.sosAlertGroup(200_002))
    }

    @Test
    fun sosAlertSummariesHaveTheirOwnIds() {
        // Je Notruf eine Zusammenfassung (sonst bündelt Android 16 ihn mit anderen hörbaren): eigene IDs ab 210_000,
        // die weder mit Notrufen (200_000 + 12 Bit), verpassten Anrufen (100_000 + 16 Bit) noch den festen IDs kollidieren.
        val alerts = listOf("a", "notruf-1", "f0".repeat(16), "zzz").map { SosNotifications.alertId(it) } +
            listOf(Notifier.ID_SOS_ALERT_BASE, Notifier.ID_SOS_ALERT_BASE + 0xfff)
        val summaries = alerts.map { Notifier.sosAlertSummaryId(it) }
        assertTrue(summaries.all { it in 210_000..214_095 })
        assertEquals(alerts.toSet().size, summaries.toSet().size)
        val taken = (1..9) + (100_000..165_535) + (200_000..204_095)
        assertTrue(summaries.none { it in taken })
    }

    @Test
    fun missedCallsAndResponsesHaveOwnGroupsAndSummaries() {
        // Je verpasster Anruf eine eigene Gruppe mit Zusammenfassung (ab 300_000), wie bei den Notrufen.
        val peers = listOf("a1".repeat(32), "b2".repeat(32), "gruppe-1", "")
        val ids = peers.map { Notifier.missedCallId(it) }
        assertTrue(ids.all { it in 100_000..165_535 })
        // Derselbe Kontakt: dieselbe Benachrichtigung (ein neuer verpasster Anruf ersetzt den alten).
        assertEquals(Notifier.missedCallId("a1".repeat(32)), ids[0])
        val groups = ids.map { Notifier.missedCallGroup(it) }
        assertEquals(groups.size, groups.toSet().size)
        val summaries = ids.map { Notifier.missedCallSummaryId(it) }
        assertTrue(summaries.all { it in 300_000..365_535 })
        assertEquals(ids.toSet().size, summaries.toSet().size)
        // Keine Kollision mit festen IDs, Notrufen, deren Zusammenfassungen und den verpassten Anrufen selbst.
        val taken = (1..9) + (100_000..165_535) + (200_000..204_095) + (210_000..214_095)
        assertTrue(summaries.none { it in taken })
        assertTrue(Notifier.ID_SOS_RESPONSE_SUMMARY !in taken)
        // Andere Gruppen als Chats, Funk, Notruf und Dienst.
        assertTrue(groups.none { it in setOf(Notifier.GROUP_MESSAGES, Notifier.GROUP_RADIO, Notifier.GROUP_SOS_ACTIVE, Notifier.GROUP_SOS_RESPONSE) })
    }
}
