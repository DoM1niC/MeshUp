package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.TestAccount
import eu.threedns.meshup.mesh.protocol.AdminCert
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.CommunityGroupInfo
import eu.threedns.meshup.mesh.protocol.GroupAuthInfo
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Signierte Community-Stände (mesh.protocol.CommunityCodec, GroupAuth.signCommunity/verifyCommunity): Anna gründet die
 * Community, ernennt Bea; Mallory ist nur Mitglied der Ankündigungsgruppe und will einen Stand fälschen.
 */
class CommunityStateTest {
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
    private val sport = GroupStateCodec.groupId(anna.key, ByteArray(16) { 2 })

    private fun state(admins: List<Person> = listOf(anna), version: Long = now, name: String = "Sportverein") = Payload.CommunityUpdate(
        communityId = communityId,
        name = name,
        version = version,
        admins = admins.map { GroupMember(it.key, it.hex.take(4)) },
        announcement = announcement,
        groups = listOf(CommunityGroupInfo(sport, "Fußball", listOf(anna.key), 12)),
        description = "Alles rund um den Verein",
    )

    private fun sign(c: Payload.CommunityUpdate, by: Person, known: List<AdminCert> = emptyList(), keys: KeyPair = by.keys, list: SignedDeviceList? = null) =
        GroupAuth.signCommunity(c, anna.key, nonce, GroupAuth.Signer(by.key, keys, list), known, emptyList())

    private fun check(c: Payload.CommunityUpdate, chain: Boolean = true) = GroupAuth.verifyCommunity(c, chain)

    @Test
    fun idBindsTheFounderAndDiffersFromAGroupId() {
        assertTrue(CommunityCodec.binds(communityId, anna.key, nonce))
        assertTrue(CommunityCodec.isValidId(communityId))
        assertNotEquals(GroupStateCodec.groupId(anna.key, nonce), communityId)
        assertTrue(!GroupStateCodec.binds(communityId, anna.key, nonce))
    }

    @Test
    fun founderSignsAndAnyoneVerifies() {
        val signed = sign(state(), anna)!!.update
        assertEquals(GroupAuth.Check.Valid(anna.hex, chained = true), check(signed))
        val decoded = Codec.decodePayload(Codec.encodePayload(signed)) as Payload.CommunityUpdate
        assertEquals(GroupAuth.Check.Valid(anna.hex, chained = true), check(decoded))
    }

    @Test
    fun manipulationIsDetected() {
        val signed = sign(state(), anna)!!.update
        listOf(
            signed.copy(name = "Gekapert"),
            signed.copy(description = null),
            signed.copy(version = signed.version + 1),
            signed.copy(announcement = sport, groups = emptyList()),
            signed.copy(groups = signed.groups + CommunityGroupInfo(GroupStateCodec.groupId(mallory.key, nonce), "Spam")),
            signed.copy(groups = listOf(signed.groups[0].copy(admins = listOf(mallory.key)))),
            signed.copy(admins = signed.admins + GroupMember(mallory.key, "M")),
            signed.copy(avatarHash = ByteArray(32)),
        ).forEach { assertTrue("$it", check(it) is GroupAuth.Check.Invalid) }
        // Bild-Bytes sind nicht signiert (gegen den Hash geprüft).
        assertTrue(check(signed.copy(avatar = byteArrayOf(1, 2, 3))) is GroupAuth.Check.Valid)
    }

    @Test
    fun appointedAdminSignsWithChain() {
        val first = sign(state(admins = listOf(anna, bea)), anna)!!
        assertTrue(first.unchained.isEmpty())
        val trust = GroupTrust().adopt(communityId, first.update.auth, setOf(anna.hex, bea.hex), GroupAuth.Domain.COMMUNITY)
        assertEquals(1, trust.certs.size)
        val byBea = sign(state(admins = listOf(anna, bea), version = now + 1, name = "Verein"), bea, known = trust.certs)!!.update
        assertEquals(GroupAuth.Check.Valid(bea.hex, chained = true), check(byBea))
    }

    @Test
    fun memberWithoutAppointmentCannotForge() {
        // Mallory ist kein Admin: signieren geht nicht …
        assertNull(sign(state(), mallory))
        // … und ein Stand, in dem er sich selbst als Admin einträgt, hat keine Kette bis zur Gründerin.
        val forged = sign(state(admins = listOf(anna, mallory)), mallory)!!.update
        assertTrue(check(forged, chain = true) is GroupAuth.Check.Invalid)
        // Ohne Kette (wer die Community kennt) gilt die Signatur – die Regeln verlangen dann einen Admin des eigenen Stands.
        assertTrue(check(forged, chain = false) is GroupAuth.Check.Valid)
    }

    @Test
    fun groupAppointmentsDoNotCountInACommunity() {
        // Eine Ernennung mit dem Etikett der Gruppen (gleiche IDs, gleiche Schlüssel) taugt nicht für die Community.
        val groupCert = GroupStateCodec.cert(communityId, bea.key, anna.key, anna.keys)
        val c = state(admins = listOf(anna, bea))
        val sig = CommunityCodec.signState(c, bea.key, bea.keys)
        val forged = c.copy(auth = GroupAuthInfo(anna.key, nonce, by = bea.key, sig = sig, certs = listOf(groupCert)))
        assertTrue(check(forged) is GroupAuth.Check.Invalid)
        val communityCert = CommunityCodec.cert(communityId, bea.key, anna.key, anna.keys)
        val proper = c.copy(auth = GroupAuthInfo(anna.key, nonce, by = bea.key, sig = sig, certs = listOf(communityCert)))
        assertTrue(check(proper) is GroupAuth.Check.Valid)
    }

    @Test
    fun secondDeviceSignsWithItsDeviceList() {
        val account = TestAccount(anna.keys)
        val device = KeyPair.generate()
        val list = account.signed(devices = listOf(account.self(), account.device(device)))
        val signed = sign(state(), anna, keys = device, list = list)!!.update
        assertEquals(device.publicKey.toHex(), signed.auth?.signer?.toHex())
        assertTrue(check(signed) is GroupAuth.Check.Valid)
        assertTrue(GroupAuth.verifyCommunity(signed, chain = true) { it == device.publicKey.toHex() } is GroupAuth.Check.Invalid)
    }

    @Test
    fun structureIsChecked() {
        val tooMany = state().copy(groups = (1..CommunityCodec.MAX_GROUPS + 1).map { CommunityGroupInfo(GroupStateCodec.groupId(anna.key, ByteArray(16) { _ -> it.toByte() }), "G$it") })
        assertTrue(check(sign(tooMany, anna)!!.update) is GroupAuth.Check.Invalid)
        val doubled = state().copy(groups = listOf(CommunityGroupInfo(announcement, "Doppelt")))
        assertTrue(check(sign(doubled, anna)!!.update) is GroupAuth.Check.Invalid)
    }

    // ---------------------------------------------------------------- Format 2: aufgelöst, Vorschaubilder der Gruppen

    @Test
    fun dissolvedStateIsSignedInFormat2AndCannotBeUndoneByStripping() {
        val dissolved = sign(state(version = now + 5).copy(groups = emptyList(), dissolved = true), anna)!!.update
        assertTrue(dissolved.auth?.sig2 != null)
        assertEquals(GroupAuth.Check.Valid(anna.hex, chained = true), check(dissolved))
        val decoded = Codec.decodePayload(Codec.encodePayload(dissolved)) as Payload.CommunityUpdate
        assertTrue(decoded.dissolved)
        assertEquals(GroupAuth.Check.Valid(anna.hex, chained = true), check(decoded))
        // Wer „aufgelöst“ wegnimmt, fällt durch sig2 – wer sig2 wegnimmt, ebenso (aufgelöst verlangt Format 2).
        assertTrue(check(dissolved.copy(dissolved = false)) is GroupAuth.Check.Invalid)
        assertTrue(check(dissolved.copy(auth = dissolved.auth!!.copy(sig2 = null))) is GroupAuth.Check.Invalid)
        // Ältere Versionen prüfen nur sig über Format 1 – sie stimmt auch für den aufgelösten Stand (dort ohne Gruppen).
        assertTrue(CommunityCodec.stateMessage(dissolved, anna.key).contentEquals(CommunityCodec.stateMessage(dissolved.copy(dissolved = false), anna.key)))
    }

    @Test
    fun groupThumbnailHashesAreSignedTheBytesAreNot() {
        val hash = ByteArray(GroupAuth.GROUP_THUMB_HASH_SIZE) { 7 }
        val c = state().copy(groups = listOf(CommunityGroupInfo(sport, "Fußball", listOf(anna.key), 12, avatarHash = hash, avatar = byteArrayOf(1, 2, 3))))
        val signed = sign(c, anna)!!.update
        assertTrue(check(signed) is GroupAuth.Check.Valid)
        // Bytes wegnehmen bzw. ändern: gültig (geprüft wird gegen den Hash), den Hash tauschen bzw. entfernen: ungültig.
        assertTrue(check(CommunityCodec.bare(signed)) is GroupAuth.Check.Valid)
        assertNull(CommunityCodec.bare(signed).groups[0].avatar)
        assertTrue(check(signed.copy(groups = listOf(signed.groups[0].copy(avatarHash = ByteArray(16) { 9 })))) is GroupAuth.Check.Invalid)
        assertTrue(check(signed.copy(groups = listOf(signed.groups[0].copy(avatarHash = null)))) is GroupAuth.Check.Invalid)
        // Falsche Länge des Hashs: Aufbau ungültig.
        val wrong = sign(state().copy(groups = listOf(CommunityGroupInfo(sport, "Fußball", listOf(anna.key), 12, avatarHash = ByteArray(32)))), anna)!!.update
        assertTrue(check(wrong) is GroupAuth.Check.Invalid)
    }

    @Test
    fun format1StaysReadableForOlderVersions() {
        // Ohne Felder von Format 2 genügt sig (ein Stand einer älteren Version ohne sig2 bleibt gültig).
        val signed = sign(state(), anna)!!.update
        val older = signed.copy(auth = signed.auth!!.copy(sig2 = null))
        assertTrue(check(older) is GroupAuth.Check.Valid)
        // Die Signatur über Format 1 ist dieselbe, ob der Stand Vorschaubilder trägt oder nicht (ältere Versionen sehen nur sie).
        val withThumb = state().copy(groups = listOf(CommunityGroupInfo(sport, "Fußball", listOf(anna.key), 12, avatarHash = ByteArray(16) { 1 })))
        assertTrue(CommunityCodec.stateMessage(withThumb, anna.key).contentEquals(CommunityCodec.stateMessage(state(), anna.key)))
        assertTrue(!CommunityCodec.stateMessage2(withThumb, anna.key).contentEquals(CommunityCodec.stateMessage2(state(), anna.key)))
    }
}
