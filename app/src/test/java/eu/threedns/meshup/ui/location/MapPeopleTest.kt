package eu.threedns.meshup.ui.location

import eu.threedns.meshup.data.db.MapLocationRow
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapPeopleTest {
    private val now = 1_800_000_000_000L
    private val bernd = "b".repeat(64)
    private val clara = "c".repeat(64)
    private val dora = "d".repeat(64)
    private val me = "a".repeat(64)

    private fun row(
        id: String,
        sender: String,
        name: String?,
        liveUntil: Long,
        updatedAgoMs: Long = 30_000,
        outgoing: Boolean = false,
        chat: String = sender,
        lat: Double = 51.05,
    ) = MapLocationRow(
        MessageEntity(
            id = id,
            conversationId = chat,
            senderKey = sender,
            outgoing = outgoing,
            kind = MessageKind.LOCATION,
            timestamp = now - 3_600_000,
            sentAt = now - 3_600_000,
            latitude = lat,
            longitude = 13.74,
            accuracy = 8f,
            liveUntil = liveUntil,
            locationUpdatedAt = now - updatedAgoMs,
        ),
        senderName = name,
        senderAvatar = null,
    )

    @Test
    fun overviewShowsRunningSharesOncePerPersonAndMeLast() {
        val live = listOf(
            row("b1", bernd, "Bernd", now + 600_000, updatedAgoMs = 20_000, lat = 51.06),
            // Bernd teilt auch in einer Gruppe – älter, zählt nicht doppelt.
            row("b2", bernd, "Bernd", now + 900_000, updatedAgoMs = 90_000, chat = "group"),
            row("c1", clara, "Clara", now + 600_000, updatedAgoMs = 6 * 60_000),
            row("d1", dora, "Dora", now - 1_000),
            row("m1", me, null, now + 300_000, outgoing = true),
            row("m2", me, null, now + 900_000, outgoing = true, chat = "group"),
        )
        val people = MapPeople.build(null, live, now)
        assertEquals(listOf("live:$bernd", "live:$clara", MapPeople.ME), people.map { it.id })
        val b = people[0]
        assertEquals("b1", b.messageId)
        assertEquals(51.06, b.lat, 0.0)
        assertEquals(Freshness.LIVE, b.freshness)
        // Seit sechs Minuten nichts Neues: veraltet, aber noch da.
        assertEquals(Freshness.STALE, people[1].freshness)
        val mine = people[2]
        assertTrue(mine.own)
        assertEquals(2, mine.shares)
        assertEquals(now + 900_000, mine.liveUntil)
        assertFalse(people.any { it.focused })
    }

    @Test
    fun focusedLiveLocationBelongsToItsPerson() {
        val berndLive = row("b1", bernd, "Bernd", now + 600_000)
        val people = MapPeople.build(berndLive, listOf(berndLive, row("c1", clara, "Clara", now + 600_000)), now)
        assertEquals(listOf("live:$bernd", "live:$clara"), people.map { it.id })
        assertTrue(people[0].focused)
    }

    @Test
    fun focusedFixedOrEndedLocationIsOwnEntryFirst() {
        val fixed = row("f1", clara, "Clara", 0, updatedAgoMs = 2 * 3_600_000)
        val ended = row("e1", dora, "Dora", now - 60_000)
        val live = listOf(row("c1", clara, "Clara", now + 600_000))

        val withFixed = MapPeople.build(fixed, live, now)
        assertEquals(listOf("msg:f1", "live:$clara"), withFixed.map { it.id })
        assertEquals(Freshness.FIXED, withFixed[0].freshness)
        assertTrue(withFixed[0].focused)

        val withEnded = MapPeople.build(ended, live, now)
        assertEquals(listOf("msg:e1", "live:$clara"), withEnded.map { it.id })
        assertEquals(Freshness.ENDED, withEnded[0].freshness)
    }

    @Test
    fun ownRunningFocusIsMe() {
        val mine = row("m1", me, null, now + 300_000, outgoing = true)
        val people = MapPeople.build(mine, listOf(mine), now)
        assertEquals(listOf(MapPeople.ME), people.map { it.id })
        assertTrue(people[0].focused)
        // Eigene Freigaben veralten nicht (das Gerät ist ja hier).
        assertEquals(Freshness.LIVE, people[0].freshness)
    }

    @Test
    fun unnamedSenderGetsShortId() {
        val people = MapPeople.build(null, listOf(row("x1", clara, null, now + 60_000)), now)
        assertEquals("~cccccccc", people.single().name)
    }
}
