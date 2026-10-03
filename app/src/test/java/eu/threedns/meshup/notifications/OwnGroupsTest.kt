package eu.threedns.meshup.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
}
