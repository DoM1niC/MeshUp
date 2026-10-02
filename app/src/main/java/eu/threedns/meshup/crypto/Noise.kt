package eu.threedns.meshup.crypto

import java.io.ByteArrayOutputStream

/*
 * Noise Protocol Framework (Revision 34), Suite 25519_ChaChaPoly_SHA256.
 * https://noiseprotocol.org/noise.html
 *
 * Verwendet werden zwei Muster:
 *  - XX für Verbindungen zwischen zwei Geräten (beide Seiten lernen und
 *    authentifizieren den statischen Schlüssel der Gegenseite),
 *  - X für Nachrichten-Umschläge, die über fremde Geräte weitergereicht werden
 *    (Einweg-Nachricht an einen bekannten Empfänger, Absender authentifiziert).
 *
 * Gegen die cacophony-Testvektoren geprüft (siehe NoiseVectorTest).
 */

class CipherState(key: ByteArray? = null) {
    private var k: ByteArray? = key
    private var n: Long = 0

    fun hasKey(): Boolean = k != null

    fun initializeKey(key: ByteArray?) {
        k = key
        n = 0
    }

    fun encryptWithAd(ad: ByteArray, plaintext: ByteArray): ByteArray {
        val key = k ?: return plaintext
        checkNonce()
        return Crypto.aeadEncrypt(key, nonce(n), ad, plaintext).also { n++ }
    }

    fun decryptWithAd(ad: ByteArray, ciphertext: ByteArray): ByteArray {
        val key = k ?: return ciphertext
        checkNonce()
        // Der Zähler steigt nur bei Erfolg (Spezifikation 5.1).
        return Crypto.aeadDecrypt(key, nonce(n), ad, ciphertext).also { n++ }
    }

    private fun checkNonce() {
        if (n == Long.MAX_VALUE) throw CryptoException("Nonce erschöpft")
    }

    private fun nonce(counter: Long): ByteArray {
        // 32 Bit Nullen + 64-Bit-Zähler little-endian
        val out = ByteArray(12)
        var c = counter
        for (i in 4 until 12) {
            out[i] = (c and 0xff).toByte()
            c = c ushr 8
        }
        return out
    }
}

class SymmetricState(protocolName: String) {
    private val cipher = CipherState()
    private var ck: ByteArray
    var h: ByteArray
        private set

    init {
        val name = protocolName.toByteArray(Charsets.US_ASCII)
        h = if (name.size <= 32) name.copyOf(32) else Crypto.sha256(name)
        ck = h.copyOf()
    }

    fun hasKey() = cipher.hasKey()

    fun mixKey(ikm: ByteArray) {
        val (newCk, tempK) = Crypto.hkdf2(ck, ikm)
        ck = newCk
        cipher.initializeKey(tempK)
    }

    fun mixHash(data: ByteArray) {
        h = Crypto.sha256(h, data)
    }

    fun encryptAndHash(plaintext: ByteArray): ByteArray =
        cipher.encryptWithAd(h, plaintext).also { mixHash(it) }

    fun decryptAndHash(ciphertext: ByteArray): ByteArray =
        cipher.decryptWithAd(h, ciphertext).also { mixHash(ciphertext) }

    fun split(): Pair<CipherState, CipherState> {
        val (k1, k2) = Crypto.hkdf2(ck, ByteArray(0))
        return CipherState(k1) to CipherState(k2)
    }
}

enum class NoiseToken { E, S, EE, ES, SE, SS }

class HandshakePattern(
    val name: String,
    val initiatorPreMessage: List<NoiseToken>,
    val responderPreMessage: List<NoiseToken>,
    val messages: List<List<NoiseToken>>,
) {
    companion object {
        val XX = HandshakePattern(
            name = "XX",
            initiatorPreMessage = emptyList(),
            responderPreMessage = emptyList(),
            messages = listOf(
                listOf(NoiseToken.E),
                listOf(NoiseToken.E, NoiseToken.EE, NoiseToken.S, NoiseToken.ES),
                listOf(NoiseToken.S, NoiseToken.SE),
            ),
        )

        val X = HandshakePattern(
            name = "X",
            initiatorPreMessage = emptyList(),
            responderPreMessage = listOf(NoiseToken.S),
            messages = listOf(
                listOf(NoiseToken.E, NoiseToken.ES, NoiseToken.S, NoiseToken.SS),
            ),
        )
    }
}

/**
 * Ein Noise-Handshake. [ephemeral] lässt sich für Tests (und für die
 * Umschlag-Quittung, die das Ephemeral vorab braucht) von außen vorgeben.
 */
class HandshakeState(
    private val pattern: HandshakePattern,
    val initiator: Boolean,
    prologue: ByteArray,
    private val localStatic: KeyPair?,
    ephemeral: KeyPair? = null,
    remoteStatic: ByteArray? = null,
) {
    private val symmetric = SymmetricState("Noise_${pattern.name}_25519_ChaChaPoly_SHA256")
    private var e: KeyPair? = ephemeral
    private var rs: ByteArray? = remoteStatic
    private var re: ByteArray? = null
    private var index = 0

    val remoteStaticKey: ByteArray? get() = rs
    val handshakeHash: ByteArray get() = symmetric.h
    val isFinished: Boolean get() = index >= pattern.messages.size
    val isMyTurn: Boolean get() = !isFinished && (index % 2 == 0) == initiator

    init {
        symmetric.mixHash(prologue)
        for (t in pattern.initiatorPreMessage) mixPreMessage(t, initiatorSide = true)
        for (t in pattern.responderPreMessage) mixPreMessage(t, initiatorSide = false)
    }

    private fun mixPreMessage(token: NoiseToken, initiatorSide: Boolean) {
        val mine = initiatorSide == initiator
        val key = when (token) {
            NoiseToken.S -> if (mine) localStatic?.publicKey else rs
            NoiseToken.E -> if (mine) e?.publicKey else re
            else -> throw IllegalArgumentException("Ungültiges Token in Vorab-Nachricht")
        } ?: throw IllegalStateException("Schlüssel für Vorab-Nachricht fehlt")
        symmetric.mixHash(key)
    }

    fun writeMessage(payload: ByteArray): ByteArray {
        check(isMyTurn) { "Nicht an der Reihe" }
        val out = ByteArrayOutputStream()
        for (token in pattern.messages[index]) {
            when (token) {
                NoiseToken.E -> {
                    val eph = e ?: KeyPair.generate().also { e = it }
                    out.write(eph.publicKey)
                    symmetric.mixHash(eph.publicKey)
                }
                NoiseToken.S -> out.write(symmetric.encryptAndHash(requireNotNull(localStatic).publicKey))
                else -> mixDh(token)
            }
        }
        out.write(symmetric.encryptAndHash(payload))
        index++
        return out.toByteArray()
    }

    fun readMessage(message: ByteArray): ByteArray {
        check(!isFinished && !isMyTurn) { "Keine Nachricht erwartet" }
        var pos = 0
        fun take(n: Int): ByteArray {
            if (pos + n > message.size) throw CryptoException("Handshake-Nachricht zu kurz")
            return message.copyOfRange(pos, pos + n).also { pos += n }
        }
        for (token in pattern.messages[index]) {
            when (token) {
                NoiseToken.E -> {
                    val remote = take(32)
                    re = remote
                    symmetric.mixHash(remote)
                }
                NoiseToken.S -> {
                    val len = if (symmetric.hasKey()) 48 else 32
                    rs = symmetric.decryptAndHash(take(len))
                }
                else -> mixDh(token)
            }
        }
        val payload = symmetric.decryptAndHash(message.copyOfRange(pos, message.size))
        index++
        return payload
    }

    private fun mixDh(token: NoiseToken) {
        val s = localStatic
        val dh = when (token) {
            NoiseToken.EE -> Crypto.dh(e!!.privateKey, re!!)
            NoiseToken.ES -> if (initiator) Crypto.dh(e!!.privateKey, rs!!) else Crypto.dh(s!!.privateKey, re!!)
            NoiseToken.SE -> if (initiator) Crypto.dh(s!!.privateKey, re!!) else Crypto.dh(e!!.privateKey, rs!!)
            NoiseToken.SS -> Crypto.dh(s!!.privateKey, rs!!)
            else -> error("kein DH-Token")
        }
        symmetric.mixKey(dh)
    }

    /** Liefert (Senden, Empfangen) aus Sicht dieser Seite. */
    fun split(): Pair<CipherState, CipherState> {
        check(isFinished) { "Handshake nicht abgeschlossen" }
        val (c1, c2) = symmetric.split()
        return if (initiator) c1 to c2 else c2 to c1
    }
}
