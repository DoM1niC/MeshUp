package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.CommunityInviteEntity
import eu.threedns.meshup.data.db.CommunityInviteState
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.CommunityInvitation
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Einladungen zu Communitys (CommunityInviteRules, docs/communities-meshup.md „Einladungen“): Anna gründet „Sportverein“ und lädt
 * Bea ein; Mallory ist kein Admin und will Einladungen fälschen. Dazu Ablauf, Anzeige, Antworten, Aufnahme und Abgleich.
 */
class CommunityInviteRulesTest {
    private class Person(val keys: KeyPair = KeyPair.generate()) {
        val key: ByteArray get() = keys.publicKey
        val hex: String = keys.publicKey.toHex()
    }

    private val now = 1_800_000_000_000L
    private val anna = Person()
    private val bea = Person()
    private val mallory = Person()
    private val nonce = ByteArray(16) { 5 }
    private val communityId = CommunityCodec.communityId(anna.key, nonce)
    private val announcement = GroupStateCodec.groupId(anna.key, ByteArray(16) { 1 })

    private fun state(admins: List<Person> = listOf(anna), signer: Person = anna) = GroupAuth.signCommunity(
        Payload.CommunityUpdate(
            communityId = communityId,
            name = "Sportverein",
            version = now,
            admins = admins.map { GroupMember(it.key, it.hex.take(4)) },
            announcement = announcement,
            description = "Alles rund um den Verein",
        ),
        anna.key,
        nonce,
        GroupAuth.Signer(signer.key, signer.keys, null),
        emptyList(),
        emptyList(),
    )!!.update

    private fun invitation(state: Payload.CommunityUpdate? = state(), secret: ByteArray? = ByteArray(16) { 7 }, id: String = "inv-1") =
        CommunityInvitation(id, communityId, announcement, secret, until = now + CommunityInviteRules.TTL_MS, state = state, members = 12)

    private fun check(i: CommunityInvitation, sender: String = anna.hex, known: CommunityRules.Known? = null, member: Boolean = false) =
        CommunityInviteRules.check(i, sender, known, member, now)

    private fun row(
        id: String = "r1",
        outgoing: Boolean = false,
        peer: String = anna.hex,
        state: Int = CommunityInviteState.OPEN,
        until: Long = now + 1000,
        sentAt: Long = now,
        community: String = communityId,
        network: String? = null,
    ) = CommunityInviteEntity(
        id = id, communityId = community, outgoing = outgoing, peerKey = peer, peerName = "", name = "Sportverein", announcement = announcement,
        network = network, state = state, sentAt = sentAt, until = until, updatedAt = sentAt,
    )

    @Test
    fun validInvitationFromAnAdmin() {
        assertEquals(CommunityInviteRules.Check.Valid, check(invitation()))
        // Auch nach dem Weg über den Draht (Message mit communityInvite).
        val m = Payload.Message(id = "inv-1", sentAt = now, text = "Link", communityInvite = invitation())
        val decoded = Codec.decodePayload(Codec.encodePayload(m)) as Payload.Message
        assertEquals(CommunityInviteRules.Check.Valid, check(decoded.communityInvite!!))
    }

    @Test
    fun onlyAdminsMayInvite() {
        // Mallory ist nicht Admin des signierten Stands.
        assertTrue(check(invitation(), sender = mallory.hex) is CommunityInviteRules.Check.Invalid)
        // Ein Stand, den Mallory selbst signiert und in dem er sich zum Admin macht, hat keine Kette bis zur Gründerin.
        val forged = runCatching { state(admins = listOf(anna, mallory), signer = mallory) }.getOrNull()
        if (forged != null) assertTrue(check(invitation(forged), sender = mallory.hex) is CommunityInviteRules.Check.Invalid)
        // Laut eigenem Stand abgesetzt: Die Einladung zählt nicht mehr, auch mit altem Stand.
        assertTrue(check(invitation(), known = CommunityRules.Known(now, setOf(bea.hex))) is CommunityInviteRules.Check.Invalid)
        assertEquals(CommunityInviteRules.Check.Valid, check(invitation(), known = CommunityRules.Known(now, setOf(anna.hex))))
    }

    @Test
    fun brokenInvitationsAreRejected() {
        val good = invitation()
        listOf(
            good.copy(state = null),
            good.copy(secret = null),
            good.copy(secret = ByteArray(8)),
            good.copy(id = "kein gültiger Name!"),
            good.copy(announcement = communityId),
            good.copy(state = good.state!!.copy(name = "Gekapert")),
            good.copy(state = good.state!!.copy(announcement = GroupStateCodec.groupId(anna.key, ByteArray(16) { 9 }))),
        ).forEach { assertTrue(it.toString(), check(it) is CommunityInviteRules.Check.Invalid) }
        // Schon Mitglied: keine Einladung mehr.
        assertTrue(check(good, member = true) is CommunityInviteRules.Check.Invalid)
    }

    @Test
    fun expiryCountsFromArrival() {
        val ttl = CommunityInviteRules.TTL_MS
        // Restlaufzeit laut Absender ab Empfang – eine falsch gehende Uhr beim Absender stört nicht.
        assertEquals(now + ttl, CommunityInviteRules.localUntil(now - 5_000 + ttl, now - 5_000, now))
        assertEquals(now + 1000, CommunityInviteRules.localUntil(1000, 0, now))
        assertEquals(now + ttl, CommunityInviteRules.localUntil(Long.MAX_VALUE / 2, 0, now))
        assertEquals(now, CommunityInviteRules.localUntil(0, 1000, now))
        assertTrue(CommunityInviteRules.open(row(until = now + 1), now))
        assertFalse(CommunityInviteRules.open(row(until = now), now))
        // Netz-Einladungen laufen nicht ab.
        assertTrue(CommunityInviteRules.alive(row(until = 0, network = "matrix"), now))
    }

    @Test
    fun tabShowsIncomingOpenOrAcceptedNewestPerCommunity() {
        val other = CommunityCodec.communityId(bea.key, nonce)
        val rows = listOf(
            row("old", sentAt = now - 10),
            row("new", sentAt = now - 1),
            row("out", outgoing = true),
            row("expired", community = other, until = now - 1),
            row("accepted", community = other, state = CommunityInviteState.ACCEPTED, sentAt = now - 5, until = now + 10),
            row("declined", community = "x", state = CommunityInviteState.DECLINED),
        )
        assertEquals(listOf("new", "accepted"), CommunityInviteRules.shown(rows, now).map { it.id })
    }

    @Test
    fun memberListShowsPendingAndDeclinedButNotJoined() {
        val rows = listOf(
            row("a", outgoing = true, peer = bea.hex, sentAt = now - 5),
            row("b", outgoing = true, peer = bea.hex, sentAt = now - 1, state = CommunityInviteState.DECLINED),
            row("c", outgoing = true, peer = mallory.hex),
            row("d", outgoing = true, peer = "joined"),
            row("e", outgoing = true, peer = "gone", until = now - 1),
            row("f", outgoing = false, peer = anna.hex),
        )
        val pending = CommunityInviteRules.pending(rows, members = setOf("joined"), now = now)
        assertEquals(listOf("c", "b"), pending.map { it.id }.sorted().reversed())
        assertEquals(CommunityInviteState.DECLINED, pending.first { it.peerKey == bea.hex }.state)
    }

    @Test
    fun answersOnlyFromTheRightSide() {
        val incoming = row(outgoing = false, peer = anna.hex)
        val outgoing = row(outgoing = true, peer = bea.hex)
        val declined = Payload.CommunityInviteAnswer.DECLINED
        val revoked = Payload.CommunityInviteAnswer.REVOKED
        val accepted = Payload.CommunityInviteAnswer.ACCEPTED
        // Ablehnen nur vom Eingeladenen, Zurückziehen nur vom Einladenden.
        assertTrue(CommunityInviteRules.answerApplies(outgoing, bea.hex, declined, own = false))
        assertFalse(CommunityInviteRules.answerApplies(outgoing, mallory.hex, declined, own = false))
        assertFalse(CommunityInviteRules.answerApplies(outgoing, bea.hex, revoked, own = false))
        assertTrue(CommunityInviteRules.answerApplies(incoming, anna.hex, revoked, own = false))
        assertFalse(CommunityInviteRules.answerApplies(incoming, mallory.hex, revoked, own = false))
        assertFalse(CommunityInviteRules.answerApplies(incoming, anna.hex, accepted, own = false))
        // Eigene Geräte: angenommen, abgelehnt, zurückgezogen – gilt überall.
        listOf(accepted, declined, revoked).forEach { assertTrue(CommunityInviteRules.answerApplies(incoming, "ich", it, own = true)) }
        assertFalse(CommunityInviteRules.answerApplies(incoming, "ich", 99, own = true))
        // Netz-Einladungen erledigt die Bridge.
        assertFalse(CommunityInviteRules.answerApplies(row(network = "matrix"), anna.hex, revoked, own = true))
    }

    @Test
    fun inviterAdmitsOnlyTheInvitedPersonWhileOpen() {
        val open = row(outgoing = true, peer = bea.hex)
        assertTrue(CommunityInviteRules.admits(open, announcement, bea.hex, now))
        assertFalse(CommunityInviteRules.admits(open, announcement, mallory.hex, now))
        assertFalse(CommunityInviteRules.admits(open, GroupStateCodec.groupId(anna.key, ByteArray(16) { 3 }), bea.hex, now))
        assertFalse(CommunityInviteRules.admits(open.copy(state = CommunityInviteState.DECLINED), announcement, bea.hex, now))
        assertFalse(CommunityInviteRules.admits(open.copy(until = now - 1), announcement, bea.hex, now))
        assertFalse(CommunityInviteRules.admits(row(outgoing = false, peer = bea.hex), announcement, bea.hex, now))
        assertFalse(CommunityInviteRules.admits(null, announcement, bea.hex, now))
    }

    @Test
    fun candidatesSkipMembersBannedInvitedAndMe() {
        val list = CommunityInviteRules.candidates(
            contacts = listOf("a", "b", "c", "d", "me", "a"),
            members = setOf("b"),
            banned = setOf("c"),
            invited = setOf("d"),
            mine = { it == "me" },
        )
        assertEquals(listOf("a"), list)
    }

    @Test
    fun answerAndJoinRequestSurviveTheWire() {
        val a = Payload.CommunityInviteAnswer("inv-1", communityId, Payload.CommunityInviteAnswer.DECLINED, now)
        assertEquals(a, Codec.decodePayload(Codec.encodePayload(a)))
        val r = Payload.JoinRequest(announcement, ByteArray(16) { 7 }, "Bea", anonymous = false, invite = "inv-1")
        val back = Codec.decodePayload(Codec.encodePayload(r)) as Payload.JoinRequest
        assertEquals("inv-1", back.invite)
        // Ohne Einladung bleibt das Feld weg (dieselben Bytes wie bisher).
        val plain = Payload.JoinRequest(announcement, ByteArray(16) { 7 }, "Bea", anonymous = false)
        assertNull((Codec.decodePayload(Codec.encodePayload(plain)) as Payload.JoinRequest).invite)
    }
}
