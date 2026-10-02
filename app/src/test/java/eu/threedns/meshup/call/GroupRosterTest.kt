package eu.threedns.meshup.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupRosterTest {
    private var now = 0L
    private val roster = GroupRoster { now }

    @Test
    fun invitedMembersRingThenJoin() {
        roster.invite("a")
        roster.invite("b")
        assertEquals(PeerState.INVITED, roster.state("a"))
        assertTrue(roster.anyPending())
        assertFalse(roster.anyActive())
        roster.ringing("a")
        roster.joined("a")
        assertEquals(PeerState.JOINED, roster.state("a"))
        assertEquals(setOf("a"), roster.audioTargets())
        assertEquals(setOf("a", "b"), roster.watched())
    }

    @Test
    fun hintsFromOthersNeverOverrideWhatSomeoneSaidThemselves() {
        roster.joined("a")
        roster.rejected("b", busy = false)
        roster.invite("c")
        roster.joined("d")
        roster.left("d")
        // left() legt niemanden an.
        roster.left("f")
        assertEquals(null, roster.state("f"))
        listOf("a", "b", "c", "d", "e").forEach { roster.hint(it) }
        assertEquals(PeerState.JOINED, roster.state("a"))
        assertEquals(PeerState.DECLINED, roster.state("b"))
        assertEquals(PeerState.CONNECTING, roster.state("c"))
        assertEquals(PeerState.LEFT, roster.state("d"))
        assertEquals(PeerState.CONNECTING, roster.state("e"))
        // Hinweise bekommen keinen Ton, bis sie sich selbst melden.
        assertEquals(setOf("a"), roster.audioTargets())
    }

    @Test
    fun lateRejectDoesNotKickSomeoneWhoJoined() {
        roster.joined("a")
        roster.rejected("a", busy = true)
        assertEquals(PeerState.JOINED, roster.state("a"))
        roster.invite("b")
        roster.rejected("b", busy = true)
        assertEquals(PeerState.BUSY, roster.state("b"))
    }

    @Test
    fun lostLinksKeepTheirSlotUntilTheGracePeriodEnds() {
        roster.joined("a")
        roster.linkLost("a")
        assertEquals(PeerState.RECONNECTING, roster.state("a"))
        assertTrue(roster.anyActive())
        assertFalse(roster.anyJoined())
        // Ton geht weiter an ihn – die Engine baut den neuen Weg auf.
        assertEquals(setOf("a"), roster.audioTargets())
        roster.linkBack("a")
        assertEquals(PeerState.JOINED, roster.state("a"))
        roster.linkLost("a")
        now += 45_000
        assertTrue(roster.expire(ringMs = 45_000, confirmMs = 20_000, graceMs = 45_000))
        assertEquals(PeerState.LEFT, roster.state("a"))
        assertFalse(roster.anyActive())
    }

    @Test
    fun deadlinesForRingingAndUnconfirmedHints() {
        roster.invite("a")
        roster.hint("b")
        now += 19_999
        assertFalse(roster.expire(ringMs = 45_000, confirmMs = 20_000, graceMs = 45_000))
        now += 1
        assertTrue(roster.expire(ringMs = 45_000, confirmMs = 20_000, graceMs = 45_000))
        assertEquals(PeerState.UNREACHABLE, roster.state("b"))
        assertEquals(PeerState.INVITED, roster.state("a"))
        now += 25_000
        roster.expire(ringMs = 45_000, confirmMs = 20_000, graceMs = 45_000)
        assertEquals(PeerState.NO_ANSWER, roster.state("a"))
        assertFalse(roster.anyPending())
    }

    @Test
    fun explicitReinviteAfterLeaving() {
        roster.joined("a")
        roster.left("a")
        roster.invite("a")
        assertEquals(PeerState.LEFT, roster.state("a"))
        roster.invite("a", again = true)
        assertEquals(PeerState.INVITED, roster.state("a"))
        // Wer später doch noch beitritt, ist drin – egal was vorher war.
        roster.rejected("a", busy = false)
        roster.joined("a")
        assertEquals(PeerState.JOINED, roster.state("a"))
    }
}
