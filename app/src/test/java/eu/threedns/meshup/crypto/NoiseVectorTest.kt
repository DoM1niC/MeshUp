package eu.threedns.meshup.crypto

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Prüft die Noise-Implementierung gegen die cacophony-Testvektoren. */
class NoiseVectorTest {

    private val vectors: List<JsonObject> by lazy {
        val text = javaClass.classLoader!!.getResource("noise_vectors.json")!!.readText()
        Json.parseToJsonElement(text).jsonObject["vectors"]!!.jsonArray.map { it.jsonObject }
    }

    private fun JsonObject.hex(key: String): ByteArray? = this[key]?.jsonPrimitive?.content?.hexToBytes()

    private fun run(protocol: String, pattern: HandshakePattern, oneWay: Boolean) {
        val v = vectors.single { it["protocol_name"]!!.jsonPrimitive.content == protocol }
        val respStatic = KeyPair.fromPrivate(v.hex("resp_static")!!)
        val init = HandshakeState(
            pattern = pattern,
            initiator = true,
            prologue = v.hex("init_prologue")!!,
            localStatic = KeyPair.fromPrivate(v.hex("init_static")!!),
            ephemeral = KeyPair.fromPrivate(v.hex("init_ephemeral")!!),
            remoteStatic = v.hex("init_remote_static"),
        )
        val resp = HandshakeState(
            pattern = pattern,
            initiator = false,
            prologue = v.hex("resp_prologue")!!,
            localStatic = respStatic,
            ephemeral = v.hex("resp_ephemeral")?.let { KeyPair.fromPrivate(it) },
        )

        var initCiphers: Pair<CipherState, CipherState>? = null
        var respCiphers: Pair<CipherState, CipherState>? = null
        v["messages"]!!.jsonArray.forEachIndexed { i, el ->
            val m = el.jsonObject
            val payload = m.hex("payload")!!
            val expected = m.hex("ciphertext")!!
            if (!init.isFinished) {
                val (sender, receiver) = if (i % 2 == 0) init to resp else resp to init
                assertArrayEquals("Handshake-Nachricht $i", expected, sender.writeMessage(payload))
                assertArrayEquals("Handshake-Payload $i", payload, receiver.readMessage(expected))
                if (init.isFinished) {
                    assertArrayEquals(v.hex("handshake_hash"), init.handshakeHash)
                    assertArrayEquals(v.hex("handshake_hash"), resp.handshakeHash)
                    initCiphers = init.split()
                    respCiphers = resp.split()
                }
            } else {
                val fromInitiator = oneWay || i % 2 == 0
                val (send, recv) = if (fromInitiator) {
                    initCiphers!!.first to respCiphers!!.second
                } else {
                    respCiphers!!.first to initCiphers!!.second
                }
                assertArrayEquals("Transport-Nachricht $i", expected, send.encryptWithAd(ByteArray(0), payload))
                assertArrayEquals(payload, recv.decryptWithAd(ByteArray(0), expected))
            }
        }
        assertEquals(true, init.isFinished && resp.isFinished)
    }

    @Test
    fun xx() = run("Noise_XX_25519_ChaChaPoly_SHA256", HandshakePattern.XX, oneWay = false)

    @Test
    fun x() = run("Noise_X_25519_ChaChaPoly_SHA256", HandshakePattern.X, oneWay = true)
}
