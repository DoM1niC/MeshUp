package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.GroupSync
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Format 3 des signierten Gruppenstands (docs/communities-meshup.md „Format 3: Gruppenanrufe ein/aus“): `calls` ist mit einer
 * dritten Signatur ([Payload.GroupUpdate.auth] sig3) geschützt – und Versionen mit Format 1 bzw. 2 nehmen den Stand weiter an.
 */
class GroupFormat3Test {
    private class Person(val keys: KeyPair = KeyPair.generate()) {
        val key: ByteArray get() = keys.publicKey
        val hex: String = keys.publicKey.toHex()
    }

    private val now = 1_800_000_000_000L
    private val anna = Person()
    private val bea = Person()
    private val mallory = Person()
    private val nonce = ByteArray(16) { 5 }
    private val groupId = GroupStateCodec.groupId(anna.key, nonce)
    private val communityId = CommunityCodec.communityId(anna.key, ByteArray(16) { 7 })

    private fun state(calls: Boolean? = false, announce: Boolean? = true) = Payload.GroupUpdate(
        groupId = groupId,
        name = "Ankündigungen",
        members = listOf(GroupMember(anna.key, "Anna"), GroupMember(bea.key, "Bea"), GroupMember(mallory.key, "Mallory")),
        admins = listOf(anna.key),
        version = now,
        description = "Nur lesen",
        announce = announce,
        communityId = communityId,
        calls = calls,
    )

    private fun signed(u: Payload.GroupUpdate = state()): Payload.GroupUpdate =
        GroupAuth.sign(u, anna.key, nonce, GroupAuth.Signer(anna.key, anna.keys), emptyList(), emptyList())!!.update

    private fun valid(u: Payload.GroupUpdate) = assertTrue("${GroupAuth.verify(u, chain = true)}", GroupAuth.verify(u, chain = true) is GroupAuth.Check.Valid)

    private fun invalid(u: Payload.GroupUpdate) = assertTrue("${GroupAuth.verify(u, chain = true)}", GroupAuth.verify(u, chain = true) is GroupAuth.Check.Invalid)

    @Test
    fun signsAllThreeFormats() {
        val u = signed()
        assertNotNull(u.auth?.sig)
        assertNotNull(u.auth?.sig2)
        assertNotNull(u.auth?.sig3)
        valid(u)
        assertTrue(GroupStateCodec.needsFormat3(u))
    }

    @Test
    fun callsCannotBeChanged() {
        val u = signed()
        // Ein Mitglied kann Gruppenanrufe weder ein- noch „unbekannt“ (null) schalten.
        invalid(u.copy(calls = true))
        invalid(u.copy(calls = null))
        // Format-2-Felder sind weiter geschützt (sig2 und sig3).
        invalid(u.copy(announce = false))
        invalid(u.copy(description = "Anders"))
    }

    @Test
    fun strippingTheThirdSignatureFails() {
        val u = signed()
        invalid(u.copy(auth = u.auth!!.copy(sig3 = null)))
        val other = signed(state(calls = true))
        invalid(u.copy(auth = u.auth!!.copy(sig3 = other.auth!!.sig3)))
        // Die dritte Signatur gilt nicht als zweite (eigene Etiketten).
        invalid(u.copy(auth = u.auth!!.copy(sig2 = u.auth!!.sig3)))
    }

    @Test
    fun format2AdminWithoutCallsIsAccepted() {
        // Eine Version mit Communitys, aber ohne Format 3 kennt `calls` nicht und signiert nur Format 1 und 2.
        val signed = signed(state(calls = null))
        val format2Version = signed.copy(auth = signed.auth!!.copy(sig3 = null, sig4 = null))
        valid(format2Version)
        assertFalse(GroupStateCodec.needsFormat3(format2Version))
    }

    @Test
    fun format2VersionVerifiesItsSignatures() {
        // So prüft eine Version mit Format 2: Sie liest `calls` und sig3 nicht und rechnet Format 1 und 2 – der Stand bleibt gültig.
        val u = signed()
        val seenByFormat2 = u.copy(calls = null, auth = u.auth!!.copy(sig3 = null, sig4 = null))
        assertTrue(XEdDSA.verify(anna.key, GroupStateCodec.stateMessage(seenByFormat2, anna.key), u.auth!!.sig!!))
        assertTrue(XEdDSA.verify(anna.key, GroupStateCodec.stateMessage2(seenByFormat2, anna.key), u.auth!!.sig2!!))
        valid(seenByFormat2)
    }

    @Test
    fun withoutCallsNothingNewIsEncoded() {
        val text = String(Codec.encodePayload(state(calls = null)), Charsets.ISO_8859_1)
        assertFalse(text.contains("calls"))
        val decoded = Codec.decodePayload(Codec.encodePayload(signed())) as Payload.GroupUpdate
        assertEquals(false, decoded.calls)
        assertNotNull(decoded.auth?.sig3)
        valid(decoded)
        val on = Codec.decodePayload(Codec.encodePayload(signed(state(calls = true)))) as Payload.GroupUpdate
        assertEquals(true, on.calls)
        valid(on)
    }

    @Test
    fun labelsAreDistinctAndNoPrefixOfEachOther() {
        val u = state()
        val labels = listOf(
            GroupStateCodec.stateMessage(u, anna.key),
            GroupStateCodec.stateMessage2(u, anna.key),
            GroupStateCodec.stateMessage3(u, anna.key),
        ).map { String(it.copyOf(20), Charsets.UTF_8) }
        assertEquals(listOf("MeshUp-group-state/1", "MeshUp-group-state/2", "MeshUp-group-state/3"), labels)
    }

    @Test
    fun ownDeviceSyncCarriesCalls() {
        // Mehrgeräte: eigener Eintrag g.calls im Abgleich; null (ältere eigene Version) fehlt.
        val on = GroupSync.State(name = "G", calls = true)
        val off = GroupSync.State(name = "G", calls = false)
        assertEquals("1", on.items()[GroupSync.CALLS])
        assertEquals("0", off.items()[GroupSync.CALLS])
        assertNull(GroupSync.State(name = "G").items()[GroupSync.CALLS])
        assertTrue(GroupSync.validItem(GroupSync.CALLS))
        assertEquals(false, GroupSync.stateOf(off.items()) { "" }.calls)
        assertEquals(setOf(GroupSync.CALLS), GroupSync.changedItems(on, off))
    }
}
