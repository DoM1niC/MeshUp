package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.TallyCount
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reaktionen und Stimmen in Ankündigungsgruppen: nur an die Admins, der Verfasser verteilt einen Stand mit Zählern. */
class TalliesTest {
    private val msg = "m-1"
    private fun reaction(key: String, emoji: String, at: Long = 10) = ReactionEntity(msg, key, emoji, at)
    private fun tally(at: Long, vararg counts: Pair<String, Int>, votes: List<Int> = emptyList(), voters: Int = 0) =
        Payload.Tally(msg, "g-1", at, counts.map { TallyCount(it.first, it.second) }, votes, voters)

    @Test
    fun membersSendOnlyToAdminsWhenTheAuthorDistributes() {
        val tally = Hello.FEATURE_ANNOUNCE_TALLY
        assertTrue(Tallies.routeToAdmins(announce = true, iAmAdmin = false, anonymous = false, outgoing = false, authorFeatures = tally))
        // Ältere Verfasser (ohne Merkmal): wie bisher an alle – sonst sähe niemand die Reaktion.
        assertFalse(Tallies.routeToAdmins(announce = true, iAmAdmin = false, anonymous = false, outgoing = false, authorFeatures = Hello.FEATURE_COMMUNITIES))
        // Gewöhnliche Gruppe, eigene Admin-Rolle, anonym, eigene Nachricht: wie bisher.
        assertFalse(Tallies.routeToAdmins(announce = false, iAmAdmin = false, anonymous = false, outgoing = false, authorFeatures = tally))
        assertFalse(Tallies.routeToAdmins(announce = true, iAmAdmin = true, anonymous = false, outgoing = false, authorFeatures = tally))
        assertFalse(Tallies.routeToAdmins(announce = true, iAmAdmin = false, anonymous = true, outgoing = false, authorFeatures = tally))
        assertFalse(Tallies.routeToAdmins(announce = true, iAmAdmin = false, anonymous = false, outgoing = true, authorFeatures = tally))
        // Verteilen tut nur das Hauptgerät des Verfassers.
        assertTrue(Tallies.distributes(announce = true, outgoing = true, primary = true, anonymous = false))
        assertFalse(Tallies.distributes(announce = true, outgoing = true, primary = false, anonymous = false))
        assertFalse(Tallies.distributes(announce = true, outgoing = false, primary = true, anonymous = false))
    }

    @Test
    fun countsWithoutNamesAndWithoutPlaceholders() {
        val rows = listOf(reaction("a", "❤️"), reaction("b", "❤️"), reaction("c", "👍"), reaction("#t:0", "😂"), reaction("d", ""))
        assertEquals(listOf(TallyCount("❤️", 2), TallyCount("👍", 1)), Tallies.reactionCounts(rows))
        val votes = listOf(PollVoteEntity(msg, "a", "0,2", 1), PollVoteEntity(msg, "b", "2", 1), PollVoteEntity(msg, "c", "", 1))
        assertEquals(listOf(1, 0, 2) to 2, Tallies.voteCounts(votes, 3))
    }

    @Test
    fun placeholderRowsKeepOwnReactionVisibleAndNotDoubled() {
        // Stand: 5 Herzen, 2 Daumen. Meine Reaktion (Herz) war älter als der Stand – dort schon mitgezählt.
        val t = tally(100, "❤️" to 5, "👍" to 2)
        val counted = Tallies.reactionRows(msg, t, reaction("me", "❤️", at = 90))
        assertEquals(6, counted.size)
        assertEquals(4, counted.count { it.emoji == "❤️" })
        assertTrue(counted.all { Tallies.isSynthetic(it.reactorKey) })
        assertEquals(counted.size, counted.map { it.reactorKey }.toSet().size)
        // Eben reagiert (nach dem Stand): kommt oben drauf, bis der nächste Stand sie enthält.
        assertEquals(5, Tallies.reactionRows(msg, t, reaction("me", "❤️", at = 120)).count { it.emoji == "❤️" })
        // Grenze: nie mehr Zeilen als Mitglieder.
        assertEquals(3, Tallies.reactionRows(msg, tally(100, "❤️" to 1000), null, limit = 3).size)
        // Buchstaben sind kein Emoji (wie onReaction).
        assertTrue(Tallies.reactionRows(msg, tally(100, "abc" to 3), null).isEmpty())
    }

    @Test
    fun placeholderVotersMatchCountsAndVoters() {
        // Mehrfachauswahl: 4 Abstimmende, Antworten 0:3, 1:2, 2:1.
        val rows = Tallies.voteRows(msg, tally(100, votes = listOf(3, 2, 1), voters = 4), null, optionCount = 3, multiple = true)
        assertEquals(4, rows.size)
        val tallied = Polls.tally(3, rows).map { it.size }
        assertEquals(listOf(3, 2, 1), tallied)
        // Eigene Stimme (älter als der Stand) zieht ab; sie bleibt als echte Zeile.
        val mine = PollVoteEntity(msg, "me", "0", 50)
        val withMine = Tallies.voteRows(msg, tally(100, votes = listOf(3, 2, 1), voters = 4), mine, 3, multiple = true) + mine
        assertEquals(listOf(3, 2, 1), Polls.tally(3, withMine).map { it.size })
        assertEquals(4, withMine.size)
        // Einfachauswahl: je Platzhalter genau eine Antwort.
        val single = Tallies.voteRows(msg, tally(100, votes = listOf(2, 1), voters = 3), null, 2, multiple = false)
        assertTrue(single.all { Polls.decodeChoices(it.choices).size == 1 })
        assertEquals(listOf(2, 1), Polls.tally(2, single).map { it.size })
        // Passt nicht zur Umfrage: nichts.
        assertTrue(Tallies.voteRows(msg, tally(100, votes = listOf(1), voters = 1), null, 2, multiple = false).isEmpty())
    }

    @Test
    fun onlyNewerTalliesAndPayloadRoundTrip() {
        assertTrue(Tallies.newer(tally(100), lastAt = 0, now = 200))
        assertFalse(Tallies.newer(tally(100), lastAt = 100, now = 200))
        assertFalse(Tallies.newer(tally(10 * 24 * 3600_000L), lastAt = 0, now = 0))
        val t = tally(100, "❤️" to 5, votes = listOf(1, 2), voters = 3)
        assertEquals(t, Codec.decodePayload(Codec.encodePayload(t)))
        // Markierte Nachricht: ältere Versionen überlesen das Feld, die Bytes ohne Markierung bleiben wie bisher.
        val m = Payload.Message(id = "x", sentAt = 1, groupId = "g", text = "hi")
        assertEquals(m, Codec.decodePayload(Codec.encodePayload(m)))
        assertFalse((Codec.decodePayload(Codec.encodePayload(m)) as Payload.Message).tally)
        assertTrue((Codec.decodePayload(Codec.encodePayload(m.copy(tally = true))) as Payload.Message).tally)
        assertTrue(Codec.encodePayload(m.copy(tally = true)).size > Codec.encodePayload(m).size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun debounceCollectsAndSpacesTallies() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val sent = mutableListOf<Pair<String, Long>>()
        val debounce = Tallies.Debounce(scope, delayMs = 20_000, gapMs = 60_000, clock = { dispatcher.scheduler.currentTime }) { id ->
            sent += id to dispatcher.scheduler.currentTime
        }
        repeat(50) { debounce.changed("m1") } // 50 Herzen in kurzer Zeit: ein Stand
        scope.advanceTimeBy(20_001)
        scope.runCurrent()
        assertEquals(listOf("m1" to 20_000L), sent)
        debounce.changed("m1") // gleich danach: frühestens 60 s nach dem letzten
        scope.advanceTimeBy(30_000)
        scope.runCurrent()
        assertEquals(1, sent.size)
        scope.advanceTimeBy(30_001)
        scope.runCurrent()
        assertEquals(2, sent.size)
        assertEquals(80_000L, sent.last().second)
    }

    @Test
    fun reactionsReachAModeratorAuthorToo() {
        val admins = listOf("a1", "a2")
        // Beitrag eines Moderators: an die Admins und an ihn – er sammelt und verteilt den Stand.
        assertEquals(listOf("a1", "a2", "m1"), Tallies.recipients(admins, setOf("m1"), author = "m1"))
        // Beitrag eines Admins: nur die Admins (er ist schon dabei).
        assertEquals(admins, Tallies.recipients(admins, setOf("m1"), author = "a1"))
        // Ein normales Mitglied als Verfasser (ältere Stände) bekommt nichts zusätzlich.
        assertEquals(admins, Tallies.recipients(admins, setOf("m1"), author = "x"))
        assertEquals(listOf("m1"), Tallies.recipients(emptyList(), setOf("m1"), author = "m1"))
    }
}
