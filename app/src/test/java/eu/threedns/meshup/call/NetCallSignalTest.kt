package eu.threedns.meshup.call

import eu.threedns.meshup.mesh.protocol.CallSignal
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.NetCall
import eu.threedns.meshup.mesh.protocol.NetCallRef
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Anrufe über eine Bridge (Stufe 3): [CallSignal.net] auf dem Draht – gegen die Testvektoren der Bridge.
 *
 * `src/test/resources/call_signal_vectors.json` ist eine unveränderte Kopie von
 * meshup-bridge `pkg/meshcall/testdata/signal_vectors.json` (Stand 873edfe „Wechsel Sprache → Video“, sha256 faeb464c…), erzeugt von
 * `pkg/meshcall/testdata/gen-signal-vectors.sh` mit echtem kotlinx-serialization-cbor 1.11.0 aus einer wörtlichen Kopie von
 * CallSignal und NetCallRef. Dieselbe Datei liegt im Gateway als `meshup_node/gateway/test/vectors/call-signal-vectors.json`. Je Fall:
 * `kotlin` = was kotlinx (wie die App) schreibt, `go` = was die Bridge schreibt (kerndeterministisch, bestimmte Längen),
 * `kotlinReadsGo`/`oldAppReadsGo` = was kotlinx davon liest – mit bzw. ohne `net` und `upgrade` (Fälle mit den Typen 16–18 und
 * `upgrade` prüft außerdem CallSignalUpgradeTest). Ändert sich CallSignal, die Datei in der
 * Bridge neu erzeugen und hierher kopieren.
 */
class NetCallSignalTest {
    /** CallSignal vor Stufe 3 (ohne [CallSignal.net]) – so lesen und schreiben ältere Versionen. */
    @Serializable
    private data class OldCallSignal(
        val callId: String,
        val type: Int,
        val reason: Int = 0,
        val video: Boolean = false,
        val groupId: String? = null,
        val members: List<String>? = null,
        val invited: List<String>? = null,
        val camera: Boolean = false,
        val again: Boolean = false,
    )

    /** NetCall vor Stufe 3 (ohne [NetCall.here]). */
    @Serializable
    private data class OldNetCall(
        val id: String,
        val state: String,
        val video: Boolean = false,
        val group: Boolean = false,
        val startedAt: Long = 0,
        val durationMs: Long = 0,
        val elsewhere: Boolean = false,
    )

    /** NetCallRef ohne chatId – ein Sender, der das Pflichtfeld der Bridge weglässt. */
    @Serializable
    private data class LooseRef(val error: String? = null)

    @Serializable
    private data class LooseSignal(val callId: String, val type: Int, val reason: Int = 0, val net: LooseRef? = null)

    private val strict = Json { ignoreUnknownKeys = false }

    private class Case(val name: String, val signal: CallSignal, val kotlin: ByteArray, val go: ByteArray, val readsGo: CallSignal, val oldReadsGo: OldCallSignal)

    private val cases: List<Case> by lazy {
        val text = requireNotNull(javaClass.classLoader!!.getResource("call_signal_vectors.json")) { "call_signal_vectors.json fehlt" }.readText()
        Json.parseToJsonElement(text).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }.map { c ->
            Case(
                name = c.str("name"),
                // Streng: Jedes Feld der Vektoren muss es in CallSignal bzw. NetCallRef geben – und umgekehrt (Gleichheit unten).
                signal = strict.decodeFromJsonElement(CallSignal.serializer(), c["signal"]!!),
                kotlin = unhex(c.str("kotlin")),
                go = unhex(c.str("go")),
                readsGo = strict.decodeFromJsonElement(CallSignal.serializer(), c["kotlinReadsGo"]!!),
                oldReadsGo = strict.decodeFromJsonElement(OldCallSignal.serializer(), c["oldAppReadsGo"]!!),
            )
        }
    }

    @Test
    fun vectorsCoverTheNewFields() {
        assertTrue(cases.size >= 20)
        assertTrue(cases.any { it.signal.net?.sender != null })
        assertTrue(cases.any { it.signal.reason == CallSignal.REASON_NET_FAILED && it.signal.net?.error == NetCallRef.ERROR_PRIVACY })
        assertTrue(cases.any { it.signal.reason == CallSignal.REASON_NET_UNAVAILABLE })
        assertTrue(cases.any { it.signal.reason == CallSignal.REASON_NO_ANSWER })
        assertTrue(cases.any { it.signal.net?.where == NetCallRef.WHERE_PHONE })
        assertTrue(cases.any { it.signal.net?.where == NetCallRef.WHERE_MESHUP })
        // Wechsel zu Video: die Typen 16–18 mit allen Gründen von VIDEO_DECLINE und upgrade (auch mit net).
        for (type in listOf(CallSignal.VIDEO_REQUEST, CallSignal.VIDEO_ACCEPT, CallSignal.VIDEO_DECLINE)) assertTrue(cases.any { it.signal.type == type })
        for (reason in listOf(CallSignal.UPGRADE_DECLINED, CallSignal.UPGRADE_WITHDRAWN, CallSignal.UPGRADE_EXPIRED)) {
            assertTrue(cases.any { it.signal.type == CallSignal.VIDEO_DECLINE && it.signal.reason == reason })
        }
        assertTrue(cases.any { it.signal.upgrade && it.signal.net != null && it.signal.type == CallSignal.OFFER })
        assertTrue(cases.any { it.signal.upgrade && it.signal.type == CallSignal.ACCEPT })
    }

    @Test
    fun appWritesExactlyWhatTheBridgeExpects() {
        // „future-fields“ kodiert eine spätere App mit Feldern, die es hier nicht gibt – nur lesen (unten).
        for (c in cases.filter { it.name != "future-fields" }) {
            assertEquals(c.name, hex(c.kotlin), hex(Codec.cbor.encodeToByteArray(CallSignal.serializer(), c.signal)))
        }
    }

    @Test
    fun appReadsItsOwnAndLaterEncodings() {
        // Auch unbekannte Felder einer späteren App – oben wie in net – werden überlesen.
        for (c in cases) assertEquals(c.name, c.signal, Codec.cbor.decodeFromByteArray(CallSignal.serializer(), c.kotlin))
    }

    @Test
    fun appReadsWhatTheBridgeWrites() {
        for (c in cases) {
            assertEquals(c.name, c.readsGo, Codec.cbor.decodeFromByteArray(CallSignal.serializer(), c.go))
            assertEquals(c.name, c.signal, c.readsGo)
        }
    }

    @Test
    fun olderAppsStillReadEverything() {
        for (c in cases) {
            // Was die Bridge schreibt, liest eine ältere App ohne net.
            assertEquals(c.name, c.oldReadsGo, Codec.cbor.decodeFromByteArray(OldCallSignal.serializer(), c.go))
            // Ebenso, was diese App schreibt.
            if (c.name != "future-fields") assertEquals(c.name, c.oldReadsGo, Codec.cbor.decodeFromByteArray(OldCallSignal.serializer(), c.kotlin))
        }
    }

    @Test
    fun signalsWithoutNetAreUnchangedOnTheWire() {
        for (c in cases.filter { it.signal.net == null && !it.signal.upgrade }) {
            val s = c.signal
            val old = OldCallSignal(s.callId, s.type, s.reason, s.video, s.groupId, s.members, s.invited, s.camera, s.again)
            assertArrayEquals(c.name, Codec.cbor.encodeToByteArray(OldCallSignal.serializer(), old), Codec.cbor.encodeToByteArray(CallSignal.serializer(), s))
        }
    }

    @Test
    fun chatIdIsAlwaysWrittenButReadTolerantly() {
        // Immer kodiert (die Bridge hat ein Pflichtfeld), auch leer.
        val bytes = Codec.cbor.encodeToByteArray(CallSignal.serializer(), CallSignal("c1", CallSignal.OFFER, net = NetCallRef()))
        assertTrue(hex(bytes).contains(hex("chatId".toByteArray())))
        // Fehlt sie, ist sie leer – das Signal geht nicht verloren.
        val loose = Codec.cbor.encodeToByteArray(LooseSignal.serializer(), LooseSignal("c1", CallSignal.REJECT, CallSignal.REASON_NET_FAILED, LooseRef("unsupported")))
        val read = Codec.cbor.decodeFromByteArray(CallSignal.serializer(), loose)
        assertEquals(NetCallRef(chatId = "", error = "unsupported"), read.net)
        assertEquals(CallSignal.REASON_NET_FAILED, read.reason)
    }

    @Test
    fun helloNamesNetCallsButKeepsTheOldBits() {
        assertEquals(64, Hello.FEATURE_NET_CALLS)
        assertTrue(Hello(name = "A", features = Hello.FEATURES).supports(Hello.FEATURE_NET_CALLS))
        assertEquals(63, Hello.FEATURES and 63)
        // Die Gründe 0–3 bleiben, 4–6 sind neu.
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6), listOf(
            CallSignal.REASON_DECLINED, CallSignal.REASON_BUSY, CallSignal.REASON_ELSEWHERE, CallSignal.REASON_DECLINED_ELSEWHERE,
            CallSignal.REASON_NET_FAILED, CallSignal.REASON_NET_UNAVAILABLE, CallSignal.REASON_NO_ANSWER,
        ))
    }

    @Test
    fun netCallHereIsOptionalAndLast() {
        val plain = NetCall("4F2A", "ended", durationMs = 151_000)
        val old = OldNetCall("4F2A", "ended", durationMs = 151_000)
        // Ohne here unverändert auf dem Draht.
        assertArrayEquals(Codec.cbor.encodeToByteArray(OldNetCall.serializer(), old), Codec.cbor.encodeToByteArray(NetCall.serializer(), plain))
        val here = plain.copy(here = true)
        val bytes = Codec.cbor.encodeToByteArray(NetCall.serializer(), here)
        assertEquals(here, Codec.cbor.decodeFromByteArray(NetCall.serializer(), bytes))
        // Ältere Versionen überlesen es.
        assertEquals(old, Codec.cbor.decodeFromByteArray(OldNetCall.serializer(), bytes))
        assertFalse(Codec.cbor.decodeFromByteArray(NetCall.serializer(), Codec.cbor.encodeToByteArray(OldNetCall.serializer(), old)).here)
        // Letztes Feld der Klasse (Feldreihenfolge im Gateway).
        assertEquals("here", NetCall.serializer().descriptor.let { it.getElementName(it.elementsCount - 1) })
        // net kam als letztes Feld dazu, danach nur noch upgrade (Wechsel zu Video, CallSignalUpgradeTest).
        assertEquals("net", CallSignal.serializer().descriptor.let { it.getElementName(it.elementsCount - 2) })
        assertEquals("upgrade", CallSignal.serializer().descriptor.let { it.getElementName(it.elementsCount - 1) })
        assertNull(CallSignal("c", CallSignal.OFFER).net)
    }

    private fun JsonObject.str(key: String) = this[key]!!.jsonPrimitive.content

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
