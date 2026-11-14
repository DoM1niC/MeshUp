package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.GroupArrival
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.CommunityGroupInfo
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regeln der MeshUp-Communitys: Übernahme eines Community-Stands, Beitritt über die Community (mit und ohne Nachweis) und
 * „nur Admins senden“ beim Empfang.
 */
class CommunityRulesTest {
    private class Person(val keys: KeyPair = KeyPair.generate()) {
        val key: ByteArray get() = keys.publicKey
        val hex: String = keys.publicKey.toHex()
    }

    private val now = 1_800_000_000_000L
    private val anna = Person()
    private val bea = Person()
    private val carl = Person()
    private val mallory = Person()
    private val nonce = ByteArray(16) { 4 }
    private val communityId = CommunityCodec.communityId(anna.key, nonce)
    private val announcementNonce = ByteArray(16) { 1 }
    private val announcement = GroupStateCodec.groupId(anna.key, announcementNonce)
    private val sportNonce = ByteArray(16) { 2 }
    private val sport = GroupStateCodec.groupId(carl.key, sportNonce)

    private fun community(version: Long = now, admins: List<Person> = listOf(anna)) = Payload.CommunityUpdate(
        communityId = communityId,
        name = "Verein",
        version = version,
        admins = admins.map { GroupMember(it.key, "") },
        announcement = announcement,
        groups = listOf(CommunityGroupInfo(sport, "Fußball", listOf(carl.key), 2)),
    )

    private fun signed(c: Payload.CommunityUpdate, by: Person = anna) =
        GroupAuth.signCommunity(c, anna.key, nonce, GroupAuth.Signer(by.key, by.keys), emptyList(), emptyList())!!.update

    private fun known(version: Long = now, admins: List<Person> = listOf(anna)) = CommunityRules.Known(version, admins.map { it.hex }.toSet())

    private fun accepted(d: GroupStateRules.Decision) = assertTrue("$d", d is GroupStateRules.Decision.Accept)

    private fun rejected(d: GroupStateRules.Decision): GroupStateRules.Decision.Reject {
        assertTrue("$d", d is GroupStateRules.Decision.Reject)
        return d as GroupStateRules.Decision.Reject
    }

    @Test
    fun unknownCommunityOnlyWhenWelcome() {
        val c = signed(community())
        rejected(CommunityRules.decide(c, known = null, own = false, welcome = false, now = now))
        accepted(CommunityRules.decide(c, known = null, own = false, welcome = true, now = now))
    }

    @Test
    fun newerVersionFromAnAdminOfTheOwnState() {
        val c = signed(community(version = now + 5))
        accepted(CommunityRules.decide(c, known(), own = false, welcome = false, now = now))
        rejected(CommunityRules.decide(signed(community(version = now)), known(), own = false, welcome = true, now = now))
        rejected(CommunityRules.decide(signed(community(version = now - 1)), known(), own = false, welcome = true, now = now))
        val future = signed(community(version = now + GroupStateRules.MAX_VERSION_SKEW_MS + 1))
        assertEquals("Version in der Zukunft", rejected(CommunityRules.decide(future, known(), own = false, welcome = true, now = now)).reason)
    }

    @Test
    fun deposedAdminCannotChangeIt() {
        // Bea war Admin (gültige Kette), laut eigenem Stand ist sie es nicht mehr.
        val withBea = GroupAuth.signCommunity(community(admins = listOf(anna, bea)), anna.key, nonce, GroupAuth.Signer(anna.key, anna.keys), emptyList(), emptyList())!!
        val trust = GroupTrust().adopt(communityId, withBea.update.auth, setOf(anna.hex, bea.hex), GroupAuth.Domain.COMMUNITY)
        val byBea = GroupAuth.signCommunity(community(version = now + 10, admins = listOf(anna, bea)), anna.key, nonce, GroupAuth.Signer(bea.key, bea.keys), trust.certs, emptyList())!!.update
        val d = rejected(CommunityRules.decide(byBea, known(now + 5, listOf(anna)), own = false, welcome = true, now = now))
        assertTrue("Ernennungen taugen trotzdem", d.chained)
        accepted(CommunityRules.decide(byBea, known(now + 5, listOf(anna, bea)), own = false, welcome = true, now = now))
    }

    @Test
    fun forgedOrTamperedStatesAreSuspicious() {
        val forged = GroupAuth.signCommunity(community(admins = listOf(anna, mallory)), anna.key, nonce, GroupAuth.Signer(mallory.key, mallory.keys), emptyList(), emptyList())!!.update
        assertTrue(rejected(CommunityRules.decide(forged, known = null, own = false, welcome = true, now = now)).suspicious)
        assertTrue(rejected(CommunityRules.decide(signed(community()).copy(name = "X"), known(now - 5), own = false, welcome = true, now = now)).suspicious)
        assertTrue(rejected(CommunityRules.decide(community(), known(now - 5), own = false, welcome = true, now = now)).suspicious)
    }

    @Test
    fun ownDevicesOnlyCountTheVersion() {
        accepted(CommunityRules.decide(community(version = now + 1), known(), own = true, welcome = false, now = now))
        rejected(CommunityRules.decide(community(version = now), known(), own = true, welcome = false, now = now))
        accepted(CommunityRules.decide(community(), known = null, own = true, welcome = false, now = now))
    }

    @Test
    fun dissolvedIsFinal() {
        // Die Auflösung selbst kommt wie jeder neuere Stand eines Admins an …
        val dissolved = signed(community(version = now + 5).copy(groups = emptyList(), dissolved = true))
        accepted(CommunityRules.decide(dissolved, known(), own = false, welcome = false, now = now))
        // … danach gilt kein Stand mehr – auch kein neuerer eines Admins und keiner vom eigenen Gerät.
        val gone = known(now + 5).copy(dissolved = true)
        assertEquals("aufgelöst", rejected(CommunityRules.decide(signed(community(version = now + 9)), gone, own = false, welcome = true, now = now)).reason)
        assertEquals("aufgelöst", rejected(CommunityRules.decide(community(version = now + 9), gone, own = true, welcome = true, now = now)).reason)
        // Aufgelöst ohne gültige zweite Signatur (jemand hat „aufgelöst“ eingesetzt): verdächtig.
        val forged = signed(community(version = now + 5)).copy(dissolved = true)
        assertTrue(rejected(CommunityRules.decide(forged, known(), own = false, welcome = false, now = now)).suspicious)
    }

    // ---------------------------------------------------------------- Beitritt über die Community

    /** Stand der Gruppe [id] (Gründer [founder]), signiert von [admin], mit [members], Community [community]. */
    private fun groupState(id: String, founder: Person, groupNonce: ByteArray, admin: Person, members: List<Person>, community: String? = communityId, sig2: Boolean = true): Payload.GroupUpdate {
        val u = Payload.GroupUpdate(
            groupId = id,
            name = "G",
            members = members.map { GroupMember(it.key, "") },
            admins = listOf(admin.key),
            version = now,
            announce = id == announcement,
            communityId = community,
        )
        val s = GroupAuth.sign(u, founder.key, groupNonce, GroupAuth.Signer(admin.key, admin.keys), emptyList(), emptyList())!!.update
        return if (sig2) s else s.copy(auth = s.auth!!.copy(sig2 = null))
    }

    private fun request(target: String, proof: Payload.GroupUpdate? = null, community: String? = communityId, anonymous: Boolean = false) =
        Payload.JoinRequest(target, ByteArray(0), "Nele", anonymous, community = community, proof = proof?.let(CommunityRules::proofOf))

    private fun ctx(
        target: String,
        targetCommunity: String? = communityId,
        local: Set<String> = emptySet(),
        banned: Boolean = false,
        count: Int = 3,
        known: Boolean = true,
    ) = CommunityRules.JoinContext(
        targetId = target,
        targetCommunity = targetCommunity,
        community = communityId.takeIf { known },
        announcement = announcement.takeIf { known },
        groups = if (known) setOf(sport) else emptySet(),
        localMembers = local,
        banned = banned,
        memberCount = count,
    )

    @Test
    fun joinAnnouncementsWithAGroupOfTheCommunity() {
        val nele = Person()
        val proof = groupState(sport, carl, sportNonce, carl, listOf(carl, nele))
        assertEquals(CommunityRules.Join.Accept, CommunityRules.join(request(announcement, proof), nele.hex, ctx(announcement)))
        // Ohne Nachweis, aber laut eigenem Stand Mitglied einer Gruppe der Community.
        assertEquals(CommunityRules.Join.Accept, CommunityRules.join(request(announcement), nele.hex, ctx(announcement, local = setOf(nele.hex))))
        // Der Nachweis nennt jemand anderen.
        val other = Person()
        assertTrue(CommunityRules.join(request(announcement, proof), other.hex, ctx(announcement)) is CommunityRules.Join.Reject)
    }

    @Test
    fun proofMustBeSignedFormat2OfTheRightCommunity() {
        val nele = Person()
        val foreign = CommunityCodec.communityId(mallory.key, nonce)
        listOf(
            groupState(sport, carl, sportNonce, carl, listOf(carl, nele), community = foreign),
            groupState(sport, carl, sportNonce, carl, listOf(carl, nele), community = null),
            groupState(sport, carl, sportNonce, carl, listOf(carl, nele), sig2 = false),
            groupState(sport, carl, sportNonce, carl, listOf(carl, nele)).let { it.copy(members = it.members + GroupMember(mallory.key, "")) },
            // Eine Gruppe, die nicht in der Community steht, auch wenn sie es behauptet.
            GroupStateCodec.groupId(mallory.key, nonce).let { id -> groupState(id, mallory, nonce, mallory, listOf(mallory, nele)) },
        ).forEach { proof ->
            assertTrue("$proof", CommunityRules.join(request(announcement, proof), nele.hex, ctx(announcement)) is CommunityRules.Join.Reject)
        }
    }

    @Test
    fun joinAGroupAsMemberOfTheAnnouncements() {
        val nele = Person()
        val proof = groupState(announcement, anna, announcementNonce, anna, listOf(anna, nele))
        assertEquals(CommunityRules.Join.Accept, CommunityRules.join(request(sport, proof), nele.hex, ctx(sport)))
        assertEquals(CommunityRules.Join.Accept, CommunityRules.join(request(sport), nele.hex, ctx(sport, local = setOf(nele.hex))))
        // Der Stand einer anderen Gruppe der Community weist für eine Gruppe nichts nach – nur die Ankündigungsgruppe.
        val sideways = groupState(sport, carl, sportNonce, carl, listOf(carl, nele))
        assertTrue(CommunityRules.join(request(sport, sideways), nele.hex, ctx(sport)) is CommunityRules.Join.Reject)
    }

    @Test
    fun joinIsRefusedWhenItCannotBeChecked() {
        val nele = Person()
        val proof = groupState(announcement, anna, announcementNonce, anna, listOf(anna, nele))
        fun reason(r: CommunityRules.Join) = (r as CommunityRules.Join.Reject).reason
        assertEquals(Payload.JoinRejected.NOT_IN_COMMUNITY, reason(CommunityRules.join(request(sport, proof), nele.hex, ctx(sport, known = false))))
        assertEquals(Payload.JoinRejected.NOT_IN_COMMUNITY, reason(CommunityRules.join(request(sport, proof), nele.hex, ctx(sport, targetCommunity = null))))
        assertEquals(Payload.JoinRejected.BANNED, reason(CommunityRules.join(request(sport, proof), nele.hex, ctx(sport, banned = true))))
        assertEquals(Payload.JoinRejected.FULL, reason(CommunityRules.join(request(announcement), nele.hex, ctx(announcement, local = setOf(nele.hex), count = CommunityRules.MAX_MEMBERS))))
        assertEquals(Payload.JoinRejected.NOT_IN_COMMUNITY, reason(CommunityRules.join(request(sport, proof, anonymous = true), nele.hex, ctx(sport))))
        assertTrue((CommunityRules.join(request(sport, proof, community = null), nele.hex, ctx(sport)) as CommunityRules.Join.Reject).silent)
        val unlisted = GroupStateCodec.groupId(bea.key, nonce)
        assertEquals(Payload.JoinRejected.NOT_IN_COMMUNITY, reason(CommunityRules.join(request(unlisted, proof), nele.hex, ctx(unlisted))))
    }

    // ---------------------------------------------------------------- Ankündigungsgruppe gehört zur Community

    @Test
    fun aForeignGroupIsNeverTheAnnouncementGroup() {
        // Die Gruppe nennt die Community in ihrem eigenen Stand: passt – auch nach dem Verlassen bzw. Auflösen (Stand bleibt).
        assertTrue(CommunityRules.announcementFits(communityId, isGroup = true, version = now, parentId = communityId))
        // Platzhalter nach dem Link (Beitritt angefragt, abgelehnt): noch ohne Stand, darf ohne Community sein.
        assertTrue(CommunityRules.announcementFits(communityId, isGroup = true, version = 0, parentId = null))
        assertTrue(CommunityRules.announcementFits(communityId, isGroup = true, version = -1, parentId = null))
        assertTrue(CommunityRules.announcementFits(communityId, isGroup = true, version = 0, parentId = communityId))
        // Eine Gruppe mit Stand, die zu keiner bzw. einer anderen Community gehört: Mallorys Community darf sie nicht nennen
        // (und so mit „aufgelöst“ beenden).
        val other = CommunityCodec.communityId(mallory.key, nonce)
        assertFalse(CommunityRules.announcementFits(other, isGroup = true, version = now, parentId = null))
        assertFalse(CommunityRules.announcementFits(other, isGroup = true, version = now, parentId = communityId))
        assertFalse(CommunityRules.announcementFits(other, isGroup = true, version = 0, parentId = communityId))
        // Kein Gruppen-Chat unter dieser ID (Broadcast-Liste, Community): nie.
        assertFalse(CommunityRules.announcementFits(communityId, isGroup = false, version = now, parentId = communityId))
    }

    // ---------------------------------------------------------------- Nur Admins senden

    @Test
    fun onlyAdminsPostInAnnouncementGroups() {
        assertTrue(CommunityRules.mayPost(announce = false, senderIsAdmin = false))
        assertTrue(CommunityRules.mayPost(announce = true, senderIsAdmin = true))
        assertFalse(CommunityRules.mayPost(announce = true, senderIsAdmin = false))
        val drop = GroupArrival.decide(known = true, ours = true, banned = false, member = true, version = 5, main = true, announce = true, admin = false)
        assertEquals(GroupArrival.Action.DROP, drop)
        val store = GroupArrival.decide(known = true, ours = true, banned = false, member = true, version = 5, main = true, announce = true, admin = true)
        assertEquals(GroupArrival.Action.STORE, store)
        // Noch kein Stand: zurückhalten wie bisher – beim Übernehmen gilt dann der Stand.
        val held = GroupArrival.decide(known = true, ours = true, banned = false, member = false, version = 5, main = true, announce = true, admin = false)
        assertEquals(GroupArrival.Action.HOLD, held)
    }

    @Test
    fun aProofNotNewerThanTheOwnStateOfThatGroupProvesNothing() {
        // Nele war in der Sport-Gruppe und wurde entfernt: Der Admin der Ankündigungsgruppe kennt den neueren Stand ohne sie.
        val nele = Person()
        val proof = groupState(sport, carl, sportNonce, carl, listOf(carl, nele))
        fun reason(r: CommunityRules.Join) = (r as CommunityRules.Join.Reject).reason
        fun join(known: Long?) = CommunityRules.join(
            request(announcement, proof), nele.hex,
            ctx(announcement).copy(localVersions = if (known == null) emptyMap() else mapOf(sport to known)),
        )
        assertEquals(CommunityRules.Join.Accept, join(null))
        // Eigener Stand älter als der Nachweis: Der Nachweis ist neuer und gilt.
        assertEquals(CommunityRules.Join.Accept, join(now - 1))
        // Eigener Stand gleich alt oder neuer, und dort ist sie kein Mitglied (localMembers leer): kein Nachweis.
        assertEquals(Payload.JoinRejected.NOT_IN_COMMUNITY, reason(join(now)))
        assertEquals(Payload.JoinRejected.NOT_IN_COMMUNITY, reason(join(now + 1)))
    }
}
