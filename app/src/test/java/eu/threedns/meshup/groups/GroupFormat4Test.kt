package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.GroupSync
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Format 4 des signierten Gruppenstands (docs/gruppen-moderatoren.md): Die Moderatoren sind mit einer vierten Signatur (sig4)
 * geschützt – und Versionen mit Format 1 bis 3 nehmen den Stand weiter an.
 */
class GroupFormat4Test {
    private class Person(val keys: KeyPair = KeyPair.generate()) {
        val key: ByteArray get() = keys.publicKey
        val hex: String = keys.publicKey.toHex()
    }

    private val now = 1_800_000_000_000L
    private val anna = Person()
    private val mara = Person()
    private val tom = Person()
    private val nonce = ByteArray(16) { 9 }
    private val groupId = GroupStateCodec.groupId(anna.key, nonce)

    private fun state(moderators: List<ByteArray>? = listOf(mara.key)) = Payload.GroupUpdate(
        groupId = groupId,
        name = "Lauftreff",
        members = listOf(GroupMember(anna.key, "Anna"), GroupMember(mara.key, "Mara"), GroupMember(tom.key, "Tom")),
        admins = listOf(anna.key),
        version = now,
        description = null,
        announce = false,
        calls = true,
        moderators = moderators,
    )

    private fun signed(u: Payload.GroupUpdate = state()): Payload.GroupUpdate =
        GroupAuth.sign(u, anna.key, nonce, GroupAuth.Signer(anna.key, anna.keys), emptyList(), emptyList())!!.update

    private fun valid(u: Payload.GroupUpdate) = assertTrue("${GroupAuth.verify(u, chain = true)}", GroupAuth.verify(u, chain = true) is GroupAuth.Check.Valid)

    private fun invalid(u: Payload.GroupUpdate) = assertTrue("${GroupAuth.verify(u, chain = true)}", GroupAuth.verify(u, chain = true) is GroupAuth.Check.Invalid)

    @Test
    fun signsAllFourFormats() {
        val u = signed()
        assertNotNull(u.auth?.sig3)
        assertNotNull(u.auth?.sig4)
        valid(u)
        assertTrue(GroupStateCodec.needsFormat4(u))
        // Auch ohne Moderatoren (leere Liste) gilt Format 4.
        valid(signed(state(moderators = emptyList())))
    }

    @Test
    fun moderatorsCannotBeChanged() {
        val u = signed()
        // Ein Mitglied kann sich weder zum Moderator machen noch die Liste „unbekannt“ (null) setzen.
        invalid(u.copy(moderators = listOf(mara.key, tom.key)))
        invalid(u.copy(moderators = emptyList()))
        invalid(u.copy(moderators = null))
        invalid(u.copy(auth = u.auth!!.copy(sig4 = null)))
        invalid(u.copy(auth = u.auth!!.copy(sig4 = u.auth!!.sig3)))
    }

    @Test
    fun structureOfModerators() {
        // Moderatoren sind Mitglieder, keine Admins, nicht doppelt.
        invalid(signed(state(moderators = listOf(Person().key))))
        invalid(signed(state(moderators = listOf(anna.key))))
        invalid(signed(state(moderators = listOf(mara.key, mara.key))))
    }

    @Test
    fun format3VersionStillAcceptsTheState() {
        // So prüft eine Version mit Format 3: Sie liest `moderators` und sig4 nicht – Format 1 bis 3 stimmen weiter.
        val u = signed()
        val seenByFormat3 = u.copy(moderators = null, auth = u.auth!!.copy(sig4 = null))
        assertTrue(XEdDSA.verify(anna.key, GroupStateCodec.stateMessage3(seenByFormat3, anna.key), u.auth!!.sig3!!))
        valid(seenByFormat3)
        // Und ein Stand einer Version mit Format 3 (ohne Moderatoren) gilt hier.
        val older = signed(state(moderators = null)).let { it.copy(auth = it.auth!!.copy(sig4 = null)) }
        valid(older)
        assertFalse(GroupStateCodec.needsFormat4(older))
    }

    @Test
    fun codecKeepsModerators() {
        val decoded = Codec.decodePayload(Codec.encodePayload(signed())) as Payload.GroupUpdate
        assertEquals(listOf(mara.hex), decoded.moderators?.map { it.toHex() })
        valid(decoded)
    }

    @Test
    fun labelsAreDistinctAndNoPrefixOfEachOther() {
        val u = state()
        val m = Payload.GroupModeration(groupId, base = now, version = now + 1, remove = listOf(tom.key), by = mara.key, sig = ByteArray(64))
        val labels = listOf(
            String(GroupStateCodec.stateMessage4(u, anna.key).copyOf(20), Charsets.UTF_8),
            String(GroupStateCodec.moderationMessage(m).copyOf(18), Charsets.UTF_8),
        )
        assertEquals(listOf("MeshUp-group-state/4", "MeshUp-group-mod/1"), labels)
        val all = listOf("MeshUp-group-state/1", "MeshUp-group-state/2", "MeshUp-group-state/3", "MeshUp-group-state/4", "MeshUp-group-mod/1", "MeshUp-group-admin/1", "MeshUp-group-id/1")
        for (a in all) for (b in all) if (a != b) assertFalse("$a ist Anfang von $b", b.startsWith(a))
    }

    @Test
    fun ownDeviceSyncCarriesModerators() {
        val with = GroupSync.State(name = "G", members = mapOf(mara.hex to GroupSync.Member("Mara", admin = false, anonymous = false, moderator = true)))
        val without = GroupSync.State(name = "G", members = mapOf(mara.hex to GroupSync.Member("Mara", admin = false, anonymous = false)))
        assertTrue(GroupSync.stateOf(with.items()) { "Mara" }.members.getValue(mara.hex).moderator)
        assertFalse(GroupSync.stateOf(without.items()) { "Mara" }.members.getValue(mara.hex).moderator)
        assertTrue(GroupSync.changedItems(with, without).isNotEmpty())
    }
}
