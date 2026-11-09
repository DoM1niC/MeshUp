package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Format 2 des signierten Gruppenstands (docs/communities-meshup.md): Beschreibung, „nur Admins senden“ und Community sind
 * mitsigniert ([Payload.GroupUpdate.auth] sig2) – und Versionen, die nur Format 1 kennen, nehmen den Stand weiter an.
 */
class GroupFormat2Test {
    private class Person(val keys: KeyPair = KeyPair.generate()) {
        val key: ByteArray get() = keys.publicKey
        val hex: String = keys.publicKey.toHex()
    }

    private val now = 1_800_000_000_000L
    private val anna = Person()
    private val bea = Person()
    private val mallory = Person()
    private val nonce = ByteArray(16) { 3 }
    private val groupId = GroupStateCodec.groupId(anna.key, nonce)
    private val communityId = CommunityCodec.communityId(anna.key, ByteArray(16) { 9 })

    private fun state(
        version: Long = now,
        description: String? = "Treffen jeden Dienstag",
        announce: Boolean? = true,
        community: String? = communityId,
    ) = Payload.GroupUpdate(
        groupId = groupId,
        name = "Ankündigungen",
        members = listOf(GroupMember(anna.key, "Anna"), GroupMember(bea.key, "Bea"), GroupMember(mallory.key, "Mallory")),
        admins = listOf(anna.key),
        version = version,
        description = description,
        announce = announce,
        communityId = community,
    )

    private fun signed(u: Payload.GroupUpdate = state()): Payload.GroupUpdate =
        GroupAuth.sign(u, anna.key, nonce, GroupAuth.Signer(anna.key, anna.keys), emptyList(), emptyList())!!.update

    private fun valid(u: Payload.GroupUpdate) = assertTrue("${GroupAuth.verify(u, chain = true)}", GroupAuth.verify(u, chain = true) is GroupAuth.Check.Valid)

    private fun invalid(u: Payload.GroupUpdate) = assertTrue("${GroupAuth.verify(u, chain = true)}", GroupAuth.verify(u, chain = true) is GroupAuth.Check.Invalid)

    @Test
    fun signsBothFormats() {
        val u = signed()
        assertNotNull(u.auth?.sig)
        assertNotNull(u.auth?.sig2)
        valid(u)
    }

    @Test
    fun newFieldsCannotBeChanged() {
        val u = signed()
        invalid(u.copy(description = "Anders"))
        invalid(u.copy(description = null))
        invalid(u.copy(announce = false))
        invalid(u.copy(announce = null))
        invalid(u.copy(communityId = CommunityCodec.communityId(mallory.key, nonce)))
        invalid(u.copy(communityId = null))
        // Was nicht signiert ist, darf sich ändern: der beigelegte Community-Stand.
        valid(u.copy(community = Payload.CommunityUpdate(communityId, "X", 1, listOf(GroupMember(anna.key, "Anna")), groupId)))
    }

    @Test
    fun format1FieldsStillProtectedByBoth() {
        val u = signed()
        invalid(u.copy(name = "Gekapert"))
        invalid(u.copy(admins = listOf(anna.key, mallory.key)))
    }

    @Test
    fun strippingTheSecondSignatureFails() {
        val u = signed()
        invalid(u.copy(auth = u.auth!!.copy(sig2 = null)))
        val other = signed(state(description = "Andere"))
        invalid(u.copy(auth = u.auth!!.copy(sig2 = other.auth!!.sig2)))
    }

    @Test
    fun olderAdminWithoutFormat2IsAccepted() {
        // Eine Version ohne Communitys kennt die Felder nicht und signiert nur Format 1.
        val old = state(description = null, announce = null, community = null)
        val signed = signed(old)
        val olderVersion = signed.copy(auth = signed.auth!!.copy(sig2 = null))
        valid(olderVersion)
        assertFalse(GroupStateCodec.needsFormat2(olderVersion))
    }

    @Test
    fun olderVersionVerifiesTheFormat1Signature() {
        // So prüft eine Version mit Signaturen, aber ohne Communitys: Sie liest die neuen Felder nicht und rechnet Format 1.
        val u = signed()
        val seenByOlder = u.copy(description = null, announce = null, communityId = null, auth = u.auth!!.copy(sig2 = null, sig3 = null, sig4 = null))
        assertTrue(XEdDSA.verify(anna.key, GroupStateCodec.stateMessage(seenByOlder, anna.key), u.auth!!.sig!!))
        valid(seenByOlder)
    }

    @Test
    fun withoutNewFieldsNothingNewIsEncoded() {
        val bytes = Codec.encodePayload(state(description = null, announce = null, community = null))
        val text = String(bytes, Charsets.ISO_8859_1)
        listOf("description", "announce", "communityId", "community").forEach { assertFalse(it, text.contains(it)) }
        val decoded = Codec.decodePayload(Codec.encodePayload(signed())) as Payload.GroupUpdate
        assertEquals("Treffen jeden Dienstag", decoded.description)
        assertEquals(true, decoded.announce)
        assertEquals(communityId, decoded.communityId)
        valid(decoded)
    }

    @Test
    fun structureLimits() {
        invalid(signed(state(description = "x".repeat(GroupStateCodec.MAX_DESCRIPTION + 1))))
        // Eine Gruppen-ID der Version 4 ist keine Community-ID.
        invalid(signed(state(community = "0b6e1d0c-1c33-4f2b-9a77-2f3c1d4e5f60")))
    }

    @Test
    fun labelsAreDistinct() {
        val u = state()
        val m1 = GroupStateCodec.stateMessage(u, anna.key)
        val m2 = GroupStateCodec.stateMessage2(u, anna.key)
        val prefix1 = String(m1.copyOf(20), Charsets.UTF_8)
        val prefix2 = String(m2.copyOf(20), Charsets.UTF_8)
        assertEquals("MeshUp-group-state/1", prefix1)
        assertEquals("MeshUp-group-state/2", prefix2)
    }
}
