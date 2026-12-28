package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Moderations-Aktionen (docs/gruppen-moderatoren.md, [GroupModRules]): Moderatoren entfernen, sperren, entsperren und nehmen
 * normale Mitglieder auf – signiert, geprüft gegen den eigenen Stand; alles andere wird abgelehnt.
 */
class GroupModRulesTest {
    private class Person(val keys: KeyPair = KeyPair.generate()) {
        val key: ByteArray get() = keys.publicKey
        val hex: String = keys.publicKey.toHex()
    }

    private val now = 1_800_000_000_000L
    private val anna = Person() // Admin
    private val mara = Person() // Moderatorin
    private val otto = Person() // zweiter Moderator
    private val tom = Person()
    private val lea = Person()
    private val neu = Person()
    private val nonce = ByteArray(16) { 3 }
    private val groupId = GroupStateCodec.groupId(anna.key, nonce)

    private val known = GroupModRules.Known(
        version = now,
        members = setOf(anna.hex, mara.hex, otto.hex, tom.hex, lea.hex),
        admins = setOf(anna.hex),
        moderators = setOf(mara.hex, otto.hex),
        banned = setOf(neu.hex),
    )

    private fun action(
        by: Person = mara,
        remove: List<Person> = emptyList(),
        ban: List<Person> = emptyList(),
        unban: List<Person> = emptyList(),
        add: List<Person> = emptyList(),
        version: Long = now + 10,
        keys: KeyPair = by.keys,
    ): Payload.GroupModeration {
        val m = Payload.GroupModeration(
            groupId = groupId,
            base = now,
            version = version,
            remove = remove.map { it.key },
            ban = ban.map { GroupMember(it.key, "x") },
            unban = unban.map { it.key },
            add = add.map { GroupMember(it.key, "Neu") },
            by = by.key,
            sig = ByteArray(64),
        )
        return GroupAuth.signModeration(m, keys)!!
    }

    private fun accept(m: Payload.GroupModeration, sender: String = m.by.toHex()): GroupModRules.Changes {
        val d = GroupModRules.decide(m, sender, known, now)
        assertTrue("$d", d is GroupModRules.Decision.Accept)
        return (d as GroupModRules.Decision.Accept).changes
    }

    private fun reject(m: Payload.GroupModeration, sender: String = m.by.toHex(), k: GroupModRules.Known = known): GroupModRules.Decision.Reject {
        val d = GroupModRules.decide(m, sender, k, now)
        assertTrue("$d", d is GroupModRules.Decision.Reject)
        return d as GroupModRules.Decision.Reject
    }

    @Test
    fun moderatorRemovesBansUnbansAndAdds() {
        assertEquals(setOf(tom.hex), accept(action(remove = listOf(tom))).removed)
        val banned = accept(action(ban = listOf(lea)))
        assertEquals(setOf(lea.hex), banned.removed)
        assertEquals(setOf(lea.hex), banned.banned.keys)
        assertEquals(setOf(neu.hex), accept(action(unban = listOf(neu))).unbanned)
        // Gesperrte aufnehmen nur zusammen mit dem Entsperren.
        val readd = accept(action(unban = listOf(neu), add = listOf(neu)))
        assertEquals(setOf(neu.hex), readd.added.keys)
    }

    @Test
    fun neverAdminsModeratorsOrThemselves() {
        assertTrue(reject(action(remove = listOf(anna))).suspicious)
        reject(action(remove = listOf(otto)))
        reject(action(ban = listOf(anna)))
        reject(action(ban = listOf(otto)))
        reject(action(remove = listOf(mara)))
        // Aufnehmen: niemanden, der schon drin ist, keinen Gesperrten ohne Entsperren.
        reject(action(add = listOf(tom)))
        reject(action(add = listOf(neu)))
        // Entsperren nur Gesperrte; leere Aktion gilt nicht.
        reject(action(unban = listOf(tom)))
        reject(action())
    }

    @Test
    fun onlyModeratorsAndOnlyThemselves() {
        // Ein normales Mitglied bzw. ein Admin ist kein Moderator (Admins setzen Stände).
        reject(action(by = tom, remove = listOf(lea)))
        reject(action(by = anna, remove = listOf(lea)))
        // Zugestellt von jemand anderem.
        assertTrue(reject(action(remove = listOf(tom)), sender = otto.hex).suspicious)
        // Abgesetzter Moderator laut eigenem Stand.
        reject(action(remove = listOf(tom)), k = known.copy(moderators = setOf(otto.hex)))
    }

    @Test
    fun versionMustBeNewer() {
        reject(action(remove = listOf(tom), version = now))
        reject(action(remove = listOf(tom), version = now + GroupStateRules.MAX_VERSION_SKEW_MS + 60_000))
    }

    @Test
    fun forgedOrTamperedFails() {
        val m = action(remove = listOf(tom))
        // Geändert nach dem Signieren: Lea statt Tom bzw. Version hochgesetzt.
        assertTrue(reject(m.copy(remove = listOf(lea.key))).suspicious)
        assertTrue(reject(m.copy(version = m.version + 1)).suspicious)
        // Von Tom signiert, als Mara ausgegeben.
        val unsigned = Payload.GroupModeration(groupId, base = now, version = now + 10, remove = listOf(lea.key), by = mara.key, sig = ByteArray(64))
        val forged = unsigned.copy(sig = GroupStateCodec.signModeration(unsigned, tom.keys))
        assertTrue(reject(forged).suspicious)
        // Als Gerät von Mara ausgegeben, ohne ihre Geräteliste.
        assertTrue(reject(forged.copy(signer = tom.key)).suspicious)
    }

    @Test
    fun signedByADeviceOfTheModerator() {
        val device = KeyPair.generate()
        val account = eu.threedns.meshup.devices.TestAccount(mara.keys)
        val list = account.signed(devices = listOf(account.self(), account.device(device)))
        val unsigned = Payload.GroupModeration(groupId, base = now, version = now + 5, remove = listOf(tom.key), by = mara.key, sig = ByteArray(64))
        val m = GroupAuth.signModeration(unsigned, device, list)!!
        accept(m)
        // Ohne Geräteliste geht es nicht; mit widerrufenem Gerät auch nicht.
        assertNull(GroupAuth.signModeration(unsigned, device, null))
        assertTrue(GroupModRules.decide(m.copy(lists = emptyList()), mara.hex, known, now) is GroupModRules.Decision.Reject)
        assertTrue(GroupModRules.decide(m, mara.hex, known, now) { it == device.publicKey.toHex() } is GroupModRules.Decision.Reject)
    }

    @Test
    fun anonymousOnlyForNewMembers() {
        val unsigned = Payload.GroupModeration(groupId, base = now, version = now + 5, add = listOf(GroupMember(lea.key, "x")), anonymous = listOf(tom.key), by = mara.key, sig = ByteArray(64))
        assertEquals("anonym ohne Aufnahme", GroupModRules.problem(unsigned, known.copy(members = known.members - lea.hex)))
        val ok = unsigned.copy(anonymous = listOf(lea.key))
        assertNull(GroupModRules.problem(ok, known.copy(members = known.members - lea.hex)))
    }

    /** Ein Moderator darf mit riesigen Listen nicht minutenlang rechnen lassen (jeder Anonyme gegen jeden Neuen). */
    @Test(timeout = 20_000)
    fun hugeListsAreRejectedBeforeComparingThem() {
        val many = List(12_000) { i -> ByteArray(32) { b -> (i shr (8 * (b % 4))).toByte() } }
        val m = Payload.GroupModeration(
            groupId, base = now, version = now + 5, add = many.map { GroupMember(it, "x") }, anonymous = many.reversed(), by = mara.key, sig = ByteArray(64),
        )
        assertEquals("zu viele Änderungen", GroupModRules.problem(m, known))
        assertEquals("zu viele Änderungen", GroupModRules.problem(m.copy(add = many.take(1).map { GroupMember(it, "x") }), known))
    }

    @Test
    fun newMembersApplyTheBaseStatePlusTheAction() {
        val base = Payload.GroupUpdate(
            groupId = groupId,
            name = "Lauftreff",
            members = listOf(GroupMember(anna.key, "Anna"), GroupMember(mara.key, "Mara"), GroupMember(tom.key, "Tom")),
            admins = listOf(anna.key),
            version = now,
            banned = listOf(GroupMember(neu.key, "Neu")),
            moderators = listOf(mara.key),
        )
        val m = action(remove = listOf(tom), add = listOf(lea))
        val k = GroupModRules.Known.of(base)
        val d = GroupModRules.decide(m, mara.hex, k, now)
        assertTrue("$d", d is GroupModRules.Decision.Accept)
        val merged = GroupModRules.applied(base, (d as GroupModRules.Decision.Accept).changes, m.version)
        assertEquals(setOf(anna.hex, mara.hex, lea.hex), merged.members.map { it.key.toHex() }.toSet())
        assertEquals(m.version, merged.version)
        assertEquals(listOf(neu.hex), merged.banned.map { it.key.toHex() })
        // Name, Admins und Moderatoren bleiben wie im Admin-Stand.
        assertEquals(base.name, merged.name)
        assertEquals(listOf(anna.hex), merged.admins.map { it.toHex() })
        assertEquals(listOf(mara.hex), merged.moderators?.map { it.toHex() })
    }

    @Test
    fun codecRoundTrip() {
        val m = action(ban = listOf(lea), add = listOf(Person()))
        val decoded = Codec.decodePayload(Codec.encodePayload(m)) as Payload.GroupModeration
        assertTrue(GroupAuth.verifyModeration(decoded) is GroupAuth.Check.Valid)
        assertFalse(decoded.lists.isNotEmpty())
    }

    @Test
    fun adminAnswersTheNewMembersQuestion() {
        // Schon Mitglied beim Admin: der geltende Stand.
        assertEquals(GroupModRules.Confirm.STATE, GroupModRules.confirm(known, tom.hex, mara.hex))
        // Noch nicht angekommen, aber von einer Moderatorin (bzw. dem Admin) aufgenommen: abwarten.
        val fresh = Person()
        assertEquals(GroupModRules.Confirm.WAIT, GroupModRules.confirm(known, fresh.hex, mara.hex))
        assertEquals(GroupModRules.Confirm.WAIT, GroupModRules.confirm(known, fresh.hex, anna.hex))
        // Von jemandem, der hier (nicht mehr) Moderator ist – etwa mit einem alten Stand, in dem er es noch war: Absage.
        assertEquals(GroupModRules.Confirm.DENY, GroupModRules.confirm(known, fresh.hex, tom.hex))
        assertEquals(GroupModRules.Confirm.DENY, GroupModRules.confirm(known.copy(moderators = setOf(otto.hex)), fresh.hex, mara.hex))
        // Gesperrte nie, auch nicht über eine Moderatorin.
        assertEquals(GroupModRules.Confirm.DENY, GroupModRules.confirm(known, neu.hex, mara.hex))
    }

    @Test
    fun admissionStaysOpenUntilAnAdminStateIsNewer() {
        val admitted = GroupTrust(admittedBy = mara.hex, admittedVersion = now)
        // Nur der beigelegte (ältere) Stand bzw. gar keiner: noch unbestätigt – auch nach einem Neustart (steht in den Vertrauensdaten).
        assertTrue(admitted.admissionOpen(now - 1))
        assertTrue(admitted.admissionOpen(null))
        assertTrue(GroupTrust.decode(admitted.encode())!!.admissionOpen(now - 1))
        // Ein Stand eines Admins seit der Aufnahme: entschieden.
        assertFalse(admitted.admissionOpen(now))
        assertFalse(admitted.admissionOpen(now + 1))
        // Nicht von einem Moderator aufgenommen: nie offen.
        assertFalse(GroupTrust().admissionOpen(null))
    }
}
