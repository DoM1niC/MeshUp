package eu.threedns.meshup.mesh.protocol

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.CryptoException
import eu.threedns.meshup.crypto.HandshakePattern
import eu.threedns.meshup.crypto.HandshakeState
import eu.threedns.meshup.crypto.KeyPair
import java.nio.ByteBuffer

/**
 * Ein Umschlag ist die Einheit, die durch das Mesh wandert. Weiterleitende
 * Geräte sehen nur den Kopf: zufällige ID, Empfänger-Tag, Quittungs-Hash und
 * Ablaufzeit. Absender und Inhalt stecken in einer Noise_X-Nachricht an den
 * statischen Schlüssel des Empfängers.
 *
 * Aufbau (Big Endian):
 *   version(1) | id(16) | tag(16) | ackHash(16) | createdAt(8) | expiresAt(8) | hops(1) | body
 *
 * Der Kopf (ohne hops, das Weiterleitende erhöhen) geht als Prologue in den
 * Noise-Handshake ein und ist damit gegen Austausch geschützt.
 */
class Envelope(
    val id: ByteArray,
    val tag: ByteArray,
    val ackHash: ByteArray,
    val createdAt: Long,
    val expiresAt: Long,
    val hops: Int,
    val body: ByteArray,
) {
    val size: Int get() = HEADER_SIZE + body.size

    fun encode(): ByteArray = ByteBuffer.allocate(size).apply {
        put(VERSION)
        put(id)
        put(tag)
        put(ackHash)
        putLong(createdAt)
        putLong(expiresAt)
        put(hops.coerceIn(0, 255).toByte())
        put(body)
    }.array()

    fun withHops(newHops: Int) = Envelope(id, tag, ackHash, createdAt, expiresAt, newHops, body)

    internal fun prologue(): ByteArray = prologue(id, tag, ackHash, createdAt, expiresAt)

    companion object {
        const val VERSION: Byte = 1
        const val ID_SIZE = 16
        const val TAG_SIZE = 16
        const val HEADER_SIZE = 1 + ID_SIZE + TAG_SIZE + 16 + 8 + 8 + 1

        /** Obergrenze für einen kompletten Umschlag (Bilder werden vorher verkleinert, siehe [PayloadBudget]). */
        const val MAX_SIZE = 768 * 1024

        private val PROLOGUE_LABEL = "MeshUp-envelope/1".toByteArray()

        fun decode(bytes: ByteArray): Envelope {
            if (bytes.size < HEADER_SIZE + 48 || bytes.size > MAX_SIZE) throw ProtocolException("Umschlaggröße ungültig")
            val buf = ByteBuffer.wrap(bytes)
            if (buf.get() != VERSION) throw ProtocolException("Unbekannte Umschlagversion")
            val id = ByteArray(ID_SIZE).also { buf.get(it) }
            val tag = ByteArray(TAG_SIZE).also { buf.get(it) }
            val ackHash = ByteArray(16).also { buf.get(it) }
            val createdAt = buf.getLong()
            val expiresAt = buf.getLong()
            val hops = buf.get().toInt() and 0xff
            val body = ByteArray(buf.remaining()).also { buf.get(it) }
            return Envelope(id, tag, ackHash, createdAt, expiresAt, hops, body)
        }

        internal fun prologue(id: ByteArray, tag: ByteArray, ackHash: ByteArray, createdAt: Long, expiresAt: Long): ByteArray =
            ByteBuffer.allocate(PROLOGUE_LABEL.size + ID_SIZE + TAG_SIZE + 16 + 16).apply {
                put(PROLOGUE_LABEL)
                put(id)
                put(tag)
                put(ackHash)
                putLong(createdAt)
                putLong(expiresAt)
            }.array()
    }
}

class ProtocolException(message: String) : Exception(message)

class SealedEnvelope(val envelope: Envelope, val ackSecret: ByteArray)

class OpenedEnvelope(val senderKey: ByteArray, val payload: ByteArray, val ackSecret: ByteArray)

object EnvelopeCrypto {
    private val TAG_LABEL = "MeshUp-tag/1".toByteArray()
    private val ID_LABEL = "MeshUp-id/1".toByteArray()
    private const val ACK_LABEL = "MeshUp-ack/1"
    private const val PAD_BLOCK = 128

    /** Noise_X: Ephemeral (32), verschlüsselter statischer Schlüssel (32 + 16 MAC) und MAC des Inhalts (16). */
    private const val NOISE_OVERHEAD = 32 + 48 + 16

    /** Größe des fertigen Umschlags für einen Inhalt von [payloadSize] Byte – samt Längenfeld und Auffüllen. */
    fun sealedSize(payloadSize: Int): Int = Envelope.HEADER_SIZE + NOISE_OVERHEAD + paddedSize(payloadSize)

    /** Routing-Tag eines Empfängers: aus dem öffentlichen Schlüssel ableitbar, verrät ihn aber nicht direkt. */
    fun tagFor(publicKey: ByteArray): ByteArray = Crypto.sha256(TAG_LABEL, publicKey).copyOf(Envelope.TAG_SIZE)

    fun ackHashOf(ackSecret: ByteArray): ByteArray = Crypto.sha256(ackSecret).copyOf(16)

    fun verifyAck(envelopeAckHash: ByteArray, ackSecret: ByteArray): Boolean =
        ackSecret.size == 32 && Crypto.constantTimeEquals(ackHashOf(ackSecret), envelopeAckHash)

    /** [ephemeral] nur für Testvektoren (GatewayVectorsTest) – sonst immer frisch. */
    fun seal(
        sender: KeyPair,
        recipientKey: ByteArray,
        payload: ByteArray,
        createdAt: Long,
        ttlMillis: Long,
        ephemeral: KeyPair = KeyPair.generate(),
    ): SealedEnvelope {
        // Das Quittungsgeheimnis kennen nur Absender und Empfänger. Der Empfänger
        // veröffentlicht es nach dem Öffnen; Weiterleitende prüfen es gegen ackHash
        // und dürfen den Umschlag dann verwerfen.
        val ackSecret = Crypto.derive(Crypto.dh(ephemeral.privateKey, recipientKey), ACK_LABEL)
        val ackHash = ackHashOf(ackSecret)
        val tag = tagFor(recipientKey)
        val expiresAt = createdAt + ttlMillis
        // Die ID hängt am Inhalt (u. a. am frischen Ephemeral): niemand kann einen
        // anderen Umschlag mit derselben ID, aber eigenem Quittungs-Hash unterschieben.
        val id = idOf(tag, ackHash, createdAt, expiresAt, ephemeral.publicKey)
        val handshake = HandshakeState(
            pattern = HandshakePattern.X,
            initiator = true,
            prologue = Envelope.prologue(id, tag, ackHash, createdAt, expiresAt),
            localStatic = sender,
            ephemeral = ephemeral,
            remoteStatic = recipientKey,
        )
        val body = handshake.writeMessage(pad(payload))
        val envelope = Envelope(id, tag, ackHash, createdAt, expiresAt, 0, body)
        if (envelope.size > Envelope.MAX_SIZE) throw ProtocolException("Nachricht zu groß")
        return SealedEnvelope(envelope, ackSecret)
    }

    fun idOf(tag: ByteArray, ackHash: ByteArray, createdAt: Long, expiresAt: Long, ephemeralPublic: ByteArray): ByteArray =
        Crypto.sha256(
            ID_LABEL,
            tag,
            ackHash,
            ByteBuffer.allocate(16).putLong(createdAt).putLong(expiresAt).array(),
            ephemeralPublic,
        ).copyOf(Envelope.ID_SIZE)

    /** Prüft, ob die ID zum Inhalt passt — Weiterleitende verwerfen sonst den Umschlag. */
    fun hasValidId(envelope: Envelope): Boolean {
        if (envelope.body.size < 32) return false
        val expected = idOf(envelope.tag, envelope.ackHash, envelope.createdAt, envelope.expiresAt, envelope.body.copyOfRange(0, 32))
        return Crypto.constantTimeEquals(expected, envelope.id)
    }

    fun open(me: KeyPair, envelope: Envelope): OpenedEnvelope {
        if (!hasValidId(envelope)) throw CryptoException("Umschlag-ID passt nicht zum Inhalt")
        val handshake = HandshakeState(
            pattern = HandshakePattern.X,
            initiator = false,
            prologue = envelope.prologue(),
            localStatic = me,
        )
        val padded = handshake.readMessage(envelope.body)
        val sender = handshake.remoteStaticKey ?: throw CryptoException("Absender fehlt")
        val ephemeral = envelope.body.copyOfRange(0, 32)
        val ackSecret = Crypto.derive(Crypto.dh(me.privateKey, ephemeral), ACK_LABEL)
        if (!verifyAck(envelope.ackHash, ackSecret)) throw CryptoException("Quittungs-Hash passt nicht")
        return OpenedEnvelope(sender, unpad(padded), ackSecret)
    }

    /** Länge voranstellen und auf ein Vielfaches von 128 Byte auffüllen, damit Größen weniger verraten. */
    private fun pad(data: ByteArray): ByteArray =
        ByteBuffer.allocate(paddedSize(data.size)).putInt(data.size).put(data).array()

    private fun paddedSize(size: Int): Int = ((4 + size + PAD_BLOCK - 1) / PAD_BLOCK) * PAD_BLOCK

    private fun unpad(padded: ByteArray): ByteArray {
        if (padded.size < 4) throw ProtocolException("Inhalt zu kurz")
        val len = ByteBuffer.wrap(padded).getInt()
        if (len < 0 || len > padded.size - 4) throw ProtocolException("Inhaltslänge ungültig")
        return padded.copyOfRange(4, 4 + len)
    }
}
