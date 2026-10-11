package eu.threedns.meshup.groups

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.TestAccount
import eu.threedns.meshup.mesh.protocol.GroupAuthInfo
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Was ein Gerät über die Ernennungen einer Gruppe speichert (Tabelle group_trust): übernehmen, kürzen, kodieren. */
class GroupTrustTest {
    private val anna = KeyPair.generate()
    private val bea = KeyPair.generate()
    private val carl = KeyPair.generate()
    private val dora = KeyPair.generate()
    private val nonce = ByteArray(16) { 3 }
    private val groupId = GroupStateCodec.groupId(anna.publicKey, nonce)

    private fun cert(admin: KeyPair, by: KeyPair, keys: KeyPair = by) = GroupStateCodec.cert(groupId, admin.publicKey, by.publicKey, keys)

    @Test
    fun adoptsAnchorOnlyIfItMatchesTheGroupId() {
        val auth = GroupAuthInfo(anna.publicKey, nonce, certs = listOf(cert(bea, anna)))
        val t = GroupTrust().adopt(groupId, auth, setOf(anna.publicKey.toHex(), bea.publicKey.toHex()))
        assertTrue(t.anchored(groupId))
        assertEquals(1, t.certs.size)
        // Falscher Gründer: nichts davon übernehmen.
        val wrong = GroupTrust().adopt(groupId, auth.copy(founder = bea.publicKey), setOf(bea.publicKey.toHex()))
        assertNull(wrong.founder)
        assertTrue(wrong.certs.isEmpty())
        // Einmal verankert, bleibt der Anker.
        assertArrayEquals(anna.publicKey, t.adopt(groupId, null, setOf(anna.publicKey.toHex())).founder)
    }

    @Test
    fun keepsOnlyWhatChainsOfCurrentAdminsNeed() {
        val beaByAnna = cert(bea, anna)
        val carlByBea = cert(carl, bea)
        val doraByAnna = cert(dora, anna)
        val t = GroupTrust(anna.publicKey, nonce, listOf(beaByAnna, carlByBea, doraByAnna, carlByBea))
        // Carl ist Admin, Bea nicht mehr: Carls Kette über Bea bleibt, Dora fällt weg, Doppeltes auch.
        val pruned = t.pruned(setOf(anna.publicKey.toHex(), carl.publicKey.toHex()))
        assertEquals(setOf(beaByAnna.sig.toHex(), carlByBea.sig.toHex()), pruned.certs.map { it.sig.toHex() }.toSet())
        assertEquals(2, pruned.certs.size)
    }

    @Test
    fun prefersAccountSignedAppointmentsAndKeepsNeededLists() {
        val account = TestAccount(anna)
        val tablet = KeyPair.generate()
        val v1 = account.signed(version = 1, devices = listOf(account.self(), account.device(tablet)))
        val v2 = account.signed(version = 2, devices = listOf(account.self(), account.device(tablet)))
        val byTablet = cert(bea, anna, tablet)
        val byAccount = cert(bea, anna)
        val t = GroupTrust(anna.publicKey, nonce, listOf(byTablet, byAccount), lists = listOf(v1, v2))
        val pruned = t.pruned(setOf(bea.publicKey.toHex()))
        // Dieselbe Ernennung zweimal: die vom Konto signierte genügt – Gerätelisten braucht es dann keine mehr.
        assertNull(pruned.certs.single().signer)
        assertTrue(pruned.lists.isEmpty())
        // Nur die Ernennung des Tablets: die Listen bleiben, die neueste zuerst.
        val onlyTablet = GroupTrust(anna.publicKey, nonce, listOf(byTablet), lists = listOf(v1, v2)).pruned(setOf(bea.publicKey.toHex()))
        assertEquals(listOf(v2.sig.toHex(), v1.sig.toHex()), onlyTablet.lists.map { it.sig.toHex() })
    }

    @Test
    fun roundTripsAndRemembersWarnings() {
        val account = TestAccount(anna)
        val t = GroupTrust(
            founder = anna.publicKey,
            nonce = nonce,
            certs = listOf(cert(bea, anna)),
            lists = listOf(account.signed()),
            lastBy = anna.publicKey.toHex(),
        )
        val back = GroupTrust.decode(t.encode())!!
        assertArrayEquals(t.founder, back.founder)
        assertArrayEquals(t.nonce, back.nonce)
        assertArrayEquals(t.certs.single().sig, back.certs.single().sig)
        assertArrayEquals(t.lists.single().body, back.lists.single().body)
        assertEquals(t.lastBy, back.lastBy)
        assertNull(GroupTrust.decode(byteArrayOf(1, 2, 3)))
        assertNull(GroupTrust.decode(ByteArray(0)))
        assertNull(GroupTrust.decode(null))
        // Warnungen: je Absender einmal, höchstens MAX_WARNED.
        var w = GroupTrust()
        repeat(GroupTrust.MAX_WARNED + 5) { w = w.warnedAbout("k$it") }
        w = w.warnedAbout("k${GroupTrust.MAX_WARNED + 4}")
        assertEquals(GroupTrust.MAX_WARNED, w.warned.size)
        assertEquals("k${GroupTrust.MAX_WARNED + 4}", w.warned.last())
        // Nur Vertrauensdaten für die eigenen Geräte: ohne Signatur.
        val info = t.info()!!
        assertNull(info.by)
        assertNull(info.sig)
        assertNull(GroupTrust().info())
    }
}
