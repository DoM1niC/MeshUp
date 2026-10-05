package eu.threedns.meshup.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** Auftrag „Anrufen“ aus der Benachrichtigung eines verpassten Anrufs: einmal, nur im richtigen Chat, nur kurz gültig. */
class MissedCallBackRequestsTest {
    @Before
    fun reset() {
        MissedCallBackRequests.pending.value = null
    }

    @Test
    fun requestIsTakenOnce() {
        val request = MissedCallBackRequests.post("aa", video = true, group = false, now = 1_000)
        assertEquals(request, MissedCallBackRequests.take(request.id, "aa", now = 2_000))
        assertNull("zweites Mal", MissedCallBackRequests.take(request.id, "aa", now = 2_000))
        assertNull(MissedCallBackRequests.pending.value)
    }

    @Test
    fun otherChatOrOtherIdLeavesTheRequest() {
        val request = MissedCallBackRequests.post("aa", video = false, group = false, now = 1_000)
        assertNull(MissedCallBackRequests.take(request.id, "bb", now = 1_000))
        assertNull(MissedCallBackRequests.take(request.id - 1, "aa", now = 1_000))
        // Bleibt für den richtigen Chat liegen.
        assertNotNull(MissedCallBackRequests.take(request.id, "aa", now = 1_000))
    }

    @Test
    fun newerRequestReplacesOlder() {
        val old = MissedCallBackRequests.post("aa", video = false, group = false, now = 1_000)
        val new = MissedCallBackRequests.post("bb", video = false, group = true, now = 1_500)
        assertNull(MissedCallBackRequests.take(old.id, "aa", now = 2_000))
        assertEquals(new, MissedCallBackRequests.take(new.id, "bb", now = 2_000))
    }

    @Test
    fun staleRequestExpiresWithoutCalling() {
        // App-Sperre abgebrochen, viel später entsperrt: kein Anruf mehr – und der Auftrag ist weg.
        val request = MissedCallBackRequests.post("aa", video = true, group = false, now = 1_000)
        assertNull(MissedCallBackRequests.take(request.id, "aa", now = 1_000 + MissedCallBackRequests.MAX_AGE_MS + 1))
        assertNull(MissedCallBackRequests.pending.value)
    }

    @Test
    fun requestWithinTheLimitStillCalls() {
        val request = MissedCallBackRequests.post("aa", video = false, group = false, now = 1_000)
        assertEquals(request, MissedCallBackRequests.take(request.id, "aa", now = 1_000 + MissedCallBackRequests.MAX_AGE_MS))
    }
}
