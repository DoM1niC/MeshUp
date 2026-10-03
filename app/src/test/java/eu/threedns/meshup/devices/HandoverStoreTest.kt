package eu.threedns.meshup.devices

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Ablage der Übertragung (Phase 8): Schlüssel nur versiegelt, Rollenwechsel beim Start genau einmal – auch wenn der Start
 * mittendrin abbricht.
 */
class HandoverStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** „Keystore“ im Test: kehrt die Bytes um – so sieht man, dass versiegelt wurde. */
    private fun store() = HandoverStore(tmp.newFolder(), { it.reversedArray() }, { it.reversedArray() })

    private class Roles(var failSecondary: Boolean = false) : RoleFiles {
        val calls = mutableListOf<String>()
        var primary: ByteArray? = null

        override fun switchToPrimary(sealedAccount: ByteArray) {
            calls += "primary"
            primary = sealedAccount
        }

        override fun switchToSecondary(account: ByteArray, sealedDevice: ByteArray) {
            calls += "secondary"
            if (failSecondary) error("Strom weg")
        }
    }

    private fun outgoing(phase: Handover.OldPhase) = HandoverStore.Outgoing(
        id = "aa".repeat(16), account = "11".repeat(32), target = "22".repeat(32), phase = phase,
        listBody = "00", listSig = "00", version = 3, newKey = "33".repeat(32), newSealed = "44", at = 1,
    )

    @Test
    fun keysAreStoredSealed() {
        val s = store()
        val key = ByteArray(32) { it.toByte() }
        val sealed = s.sealKey(key)
        assertFalse(sealed.contains("000102030405"))
        assertArrayEquals(key, s.unsealKey(sealed))
        assertNull(s.unsealKey("abc"))
    }

    @Test
    fun nothingHappensWithoutACommittedChange() {
        val s = store()
        s.saveOutgoing(outgoing(Handover.OldPhase.PENDING))
        s.saveIncoming(HandoverStore.Incoming("aa".repeat(16), "11".repeat(32), "", "33".repeat(32), "22".repeat(32), "00", "00", 3, "55", at = 1))
        val roles = Roles()
        assertFalse(s.applyIdentity(roles))
        assertTrue(roles.calls.isEmpty())
    }

    @Test
    fun theOldPrimarySwitchesOnceEvenAfterAnInterruptedStart() {
        val s = store()
        s.saveOutgoing(outgoing(Handover.OldPhase.COMMITTED))
        // Erster Versuch bricht mitten im Wechsel ab: beim nächsten Start noch einmal.
        val broken = Roles(failSecondary = true)
        runCatching { s.applyIdentity(broken) }
        assertFalse(s.outgoing()!!.switched)
        val roles = Roles()
        assertTrue(s.applyIdentity(roles))
        assertEquals(listOf("secondary"), roles.calls)
        assertTrue(s.outgoing()!!.switched)
        assertFalse(s.applyIdentity(Roles()))
    }

    @Test
    fun theTargetAndATakeoverBecomePrimaryWithTheSealedKey() {
        val s = store()
        s.saveIncoming(HandoverStore.Incoming("aa".repeat(16), "11".repeat(32), "", "33".repeat(32), "22".repeat(32), "00", "00", 3, "0102", at = 1, committed = true))
        val roles = Roles()
        assertTrue(s.applyIdentity(roles))
        assertArrayEquals(byteArrayOf(1, 2), roles.primary)
        assertFalse(s.applyIdentity(Roles()))
        val t = store()
        t.saveTakeover(HandoverStore.Takeover("11".repeat(32), "0304", previous = "22".repeat(32), at = 1))
        val r2 = Roles()
        assertTrue(t.applyIdentity(r2))
        assertArrayEquals(byteArrayOf(3, 4), r2.primary)
        assertTrue(t.takeover()!!.switched)
    }

    @Test
    fun replacedAndReissueSurviveUntilDropped() {
        val s = store()
        assertNull(s.replaced())
        s.saveReplaced(HandoverStore.Replaced(9, 1))
        assertEquals(9L, s.replaced()!!.version)
        s.dropReplaced()
        assertNull(s.replaced())
        s.saveReissue(HandoverStore.Reissue(previous = "22".repeat(32)))
        assertEquals("22".repeat(32), s.reissue()!!.previous)
        s.clear()
        assertNull(s.reissue())
    }
}
