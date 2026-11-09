package eu.threedns.meshup.groups

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Welche Einstellung „Gruppenanrufe“ nach einem Stand gilt ([GroupCalls], Format 3 des Gruppenstands). */
class GroupCallsTest {
    @Test
    fun newVersionsDecideExplicitly() {
        assertTrue(GroupCalls.offAfter(calls = false, announce = false, wasOff = false, wasAnnounce = false))
        assertFalse(GroupCalls.offAfter(calls = true, announce = true, wasOff = true, wasAnnounce = true))
        // Neue Gruppe mit Format 3: wie angegeben.
        assertFalse(GroupCalls.offAfter(calls = true, announce = true, wasOff = null, wasAnnounce = null))
    }

    @Test
    fun olderVersionsKeepTheSetting() {
        // Stand ohne `calls` (Format 2 bzw. 1): bleibt, wie es ist.
        assertTrue(GroupCalls.offAfter(calls = null, announce = true, wasOff = true, wasAnnounce = true))
        assertFalse(GroupCalls.offAfter(calls = null, announce = false, wasOff = false, wasAnnounce = false))
        assertFalse(GroupCalls.offAfter(calls = null, announce = null, wasOff = false, wasAnnounce = true))
        // „Nur Admins senden“ wieder aus lässt Anrufe aus.
        assertTrue(GroupCalls.offAfter(calls = null, announce = false, wasOff = true, wasAnnounce = true))
    }

    @Test
    fun announceSwitchedOnByAnOlderAdminSwitchesCallsOff() {
        assertTrue(GroupCalls.offAfter(calls = null, announce = true, wasOff = false, wasAnnounce = false))
        // Neue Ankündigungsgruppe von einer Version mit Format 2: aus wie neue.
        assertTrue(GroupCalls.offAfter(calls = null, announce = true, wasOff = null, wasAnnounce = null))
        assertFalse(GroupCalls.offAfter(calls = null, announce = null, wasOff = null, wasAnnounce = null))
    }

    @Test
    fun ownDeviceSync() {
        assertTrue(GroupCalls.offAfterSync(calls = false, announce = false, wasOff = false))
        assertFalse(GroupCalls.offAfterSync(calls = true, announce = true, wasOff = true))
        assertTrue(GroupCalls.offAfterSync(calls = null, announce = false, wasOff = true))
        assertTrue(GroupCalls.offAfterSync(calls = null, announce = true, wasOff = null))
        assertFalse(GroupCalls.offAfterSync(calls = null, announce = null, wasOff = null))
    }

    @Test
    fun newGroups() {
        assertTrue(GroupCalls.offForNew(announce = true))
        assertFalse(GroupCalls.offForNew(announce = false))
    }
}
