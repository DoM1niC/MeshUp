package eu.threedns.meshup.call

import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.NetCallRef
import kotlinx.serialization.Serializable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wechsel zu Video auf dem Draht: [CallSignal.upgrade] als neues letztes Feld nach `net`, die Typen 16–18 und die Gründe von
 * VIDEO_DECLINE – so, wie die Bridge (meshcall) und das Gateway (meshup_node/gateway/src/mesh/payload.js, test/vectors.test.js) es erwarten.
 */
class CallSignalUpgradeTest {
    /** CallSignal vor dem Wechsel zu Video (mit net) – so lesen und schreiben Versionen mit Netz-Anrufen. */
    @Serializable
    private data class PreUpgradeSignal(
        val callId: String,
        val type: Int,
        val reason: Int = 0,
        val video: Boolean = false,
        val groupId: String? = null,
        val members: List<String>? = null,
        val invited: List<String>? = null,
        val camera: Boolean = false,
        val again: Boolean = false,
        val net: NetCallRef? = null,
    )

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun encode(s: CallSignal) = Codec.cbor.encodeToByteArray(CallSignal.serializer(), s)

    @Test
    fun upgradeIsTheLastFieldAfterNet() {
        val d = CallSignal.serializer().descriptor
        assertEquals("upgrade", d.getElementName(d.elementsCount - 1))
        assertEquals("net", d.getElementName(d.elementsCount - 2))
        // Dieselben Bytes prüft das Gateway (meshup_node/gateway/test/vectors.test.js, „CallSignal.upgrade“).
        val expected = listOf(
            "bf",
            "6663616c6c4964", "626331", // callId: "c1"
            "6474797065", "01", // type: OFFER
            "636e6574", "bf", "66636861744964", "6178", "ff", // net: {chatId: "x"}
            "6775706772616465", "f5", // upgrade: true
            "ff",
        ).joinToString("")
        assertEquals(expected, hex(encode(CallSignal("c1", CallSignal.OFFER, net = NetCallRef("x"), upgrade = true))))
    }

    @Test
    fun withoutUpgradeNothingChangesOnTheWire() {
        // Vorhandene Signale (und damit die Testvektoren der Bridge) bleiben Byte für Byte gleich.
        val samples = listOf(
            CallSignal("c1", CallSignal.OFFER, video = true),
            CallSignal("c1", CallSignal.ACCEPT, net = NetCallRef("!a:b", callId = "W1")),
            CallSignal("c1", CallSignal.JOIN, video = true, groupId = "g", camera = true),
        )
        for (s in samples) {
            val old = PreUpgradeSignal(s.callId, s.type, s.reason, s.video, s.groupId, s.members, s.invited, s.camera, s.again, s.net)
            assertArrayEquals(Codec.cbor.encodeToByteArray(PreUpgradeSignal.serializer(), old), encode(s))
        }
    }

    @Test
    fun olderVersionsOverreadUpgradeAndKeepTheType() {
        val bytes = encode(CallSignal("c1", CallSignal.ACCEPT, video = false, net = NetCallRef("!a:b"), upgrade = true))
        val old = Codec.cbor.decodeFromByteArray(PreUpgradeSignal.serializer(), bytes)
        assertEquals(PreUpgradeSignal("c1", CallSignal.ACCEPT, net = NetCallRef("!a:b")), old)
        // Die neuen Typen sind für ältere Versionen nur unbekannte Zahlen – sie ignorieren sie (kein Zweig im when).
        for (type in listOf(CallSignal.VIDEO_REQUEST, CallSignal.VIDEO_ACCEPT, CallSignal.VIDEO_DECLINE)) {
            assertEquals(type, Codec.cbor.decodeFromByteArray(PreUpgradeSignal.serializer(), encode(CallSignal("c1", type))).type)
        }
        // Und umgekehrt: Was ältere schreiben, liest sich ohne upgrade.
        assertFalse(Codec.cbor.decodeFromByteArray(CallSignal.serializer(), Codec.cbor.encodeToByteArray(PreUpgradeSignal.serializer(), old)).upgrade)
    }

    @Test
    fun typesAndReasonsAsAgreedWithTheBridge() {
        assertEquals(listOf(16, 17, 18), listOf(CallSignal.VIDEO_REQUEST, CallSignal.VIDEO_ACCEPT, CallSignal.VIDEO_DECLINE))
        assertEquals(listOf(0, 1, 2), listOf(CallSignal.UPGRADE_DECLINED, CallSignal.UPGRADE_WITHDRAWN, CallSignal.UPGRADE_EXPIRED))
        val decline = CallSignal("c1", CallSignal.VIDEO_DECLINE, CallSignal.UPGRADE_EXPIRED, net = NetCallRef("!a:b"))
        assertEquals(decline, Codec.cbor.decodeFromByteArray(CallSignal.serializer(), encode(decline)))
        assertTrue(encode(CallSignal("c1", CallSignal.OFFER, upgrade = true)).size > encode(CallSignal("c1", CallSignal.OFFER)).size)
    }
}
