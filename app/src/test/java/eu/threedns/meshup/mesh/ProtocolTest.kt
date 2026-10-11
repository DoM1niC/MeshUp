package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.CryptoException
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.mesh.link.DuplexStream
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.link.SecureLink
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Envelope
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.Executors
import kotlin.random.Random

class ProtocolTest {

    private val alice = KeyPair.generate()
    private val bob = KeyPair.generate()
    private val mallory = KeyPair.generate()

    @Test
    fun envelopeRoundTrip() {
        val payload = Codec.encodePayload(Payload.Message(id = "m1", sentAt = 42, text = "Hallo Bob 👋"))
        val sealed = EnvelopeCrypto.seal(alice, bob.publicKey, payload, createdAt = 1000, ttlMillis = 5000)
        val decoded = Envelope.decode(sealed.envelope.encode())

        assertArrayEquals(EnvelopeCrypto.tagFor(bob.publicKey), decoded.tag)
        assertEquals(6000, decoded.expiresAt)

        val opened = EnvelopeCrypto.open(bob, decoded)
        assertArrayEquals(alice.publicKey, opened.senderKey)
        assertArrayEquals(sealed.ackSecret, opened.ackSecret)
        val message = Codec.decodePayload(opened.payload) as Payload.Message
        assertEquals("Hallo Bob 👋", message.text)

        assertTrue(EnvelopeCrypto.verifyAck(decoded.ackHash, opened.ackSecret))
        assertFalse(EnvelopeCrypto.verifyAck(decoded.ackHash, ByteArray(32)))
    }

    @Test(expected = CryptoException::class)
    fun wrongRecipientCannotOpen() {
        val sealed = EnvelopeCrypto.seal(alice, bob.publicKey, byteArrayOf(1, 2, 3), 0, 1000)
        EnvelopeCrypto.open(mallory, sealed.envelope)
    }

    @Test(expected = CryptoException::class)
    fun tamperedHeaderIsRejected() {
        val sealed = EnvelopeCrypto.seal(alice, bob.publicKey, byteArrayOf(1, 2, 3), 0, 1000)
        val bytes = sealed.envelope.encode()
        bytes[1] = (bytes[1].toInt() xor 1).toByte() // ID verändert
        EnvelopeCrypto.open(bob, Envelope.decode(bytes))
    }

    @Test
    fun forgedIdIsDetectedByRelays() {
        // Ein Angreifer kopiert die ID eines echten Umschlags, nimmt aber seinen eigenen Quittungs-Hash.
        val real = EnvelopeCrypto.seal(alice, bob.publicKey, byteArrayOf(1), 0, 1000).envelope
        val forged = EnvelopeCrypto.seal(mallory, bob.publicKey, byteArrayOf(2), 0, 1000).envelope
        val fake = Envelope(real.id, forged.tag, forged.ackHash, forged.createdAt, forged.expiresAt, 0, forged.body)
        assertTrue(EnvelopeCrypto.hasValidId(real))
        assertFalse(EnvelopeCrypto.hasValidId(fake))
    }

    @Test
    fun hopCounterIsNotAuthenticated() {
        // Weiterleitende dürfen hops erhöhen, ohne den Umschlag zu zerstören.
        val sealed = EnvelopeCrypto.seal(alice, bob.publicKey, byteArrayOf(9), 0, 1000)
        val forwarded = Envelope.decode(sealed.envelope.withHops(5).encode())
        assertEquals(5, forwarded.hops)
        assertArrayEquals(byteArrayOf(9), EnvelopeCrypto.open(bob, forwarded).payload)
    }

    @Test
    fun paddingHidesExactSize() {
        val a = EnvelopeCrypto.seal(alice, bob.publicKey, ByteArray(10), 0, 1000).envelope
        val b = EnvelopeCrypto.seal(alice, bob.publicKey, ByteArray(100), 0, 1000).envelope
        assertEquals(a.size, b.size)
    }

    private class Pipe(override val input: PipedInputStream, override val output: PipedOutputStream) : DuplexStream {
        override val description = "pipe"
        override fun close() {
            input.close()
            output.close()
        }
    }

    private fun pipePair(): Pair<DuplexStream, DuplexStream> {
        val aIn = PipedInputStream(1 shl 20)
        val bIn = PipedInputStream(1 shl 20)
        val aOut = PipedOutputStream(bIn)
        val bOut = PipedOutputStream(aIn)
        return Pipe(aIn, aOut) to Pipe(bIn, bOut)
    }

    @Test
    fun secureLinkHandshakeAndLargeFrames() {
        val (a, b) = pipePair()
        val pool = Executors.newFixedThreadPool(2)
        val futureA = pool.submit<SecureLink> { SecureLink.handshake(a, alice, Hello(name = "Alice"), initiator = true) }
        val futureB = pool.submit<SecureLink> { SecureLink.handshake(b, bob, Hello(name = "Bob", relay = false), initiator = false) }
        val linkA = futureA.get()
        val linkB = futureB.get()

        assertArrayEquals(bob.publicKey, linkA.remoteKey)
        assertArrayEquals(alice.publicKey, linkB.remoteKey)
        assertEquals("Bob", linkA.remoteHello.name)
        assertFalse(linkA.remoteHello.relay)
        assertEquals("Alice", linkB.remoteHello.name)

        // Ein Frame über mehrere Stücke hinweg, in beide Richtungen.
        val big = Random(1).nextBytes(500_000)
        val sendA = pool.submit { linkA.send(FrameType.ENVELOPE, big); linkA.send(FrameType.PING) }
        val f1 = linkB.receive()
        val f2 = linkB.receive()
        sendA.get()
        assertEquals(FrameType.ENVELOPE, f1.type)
        assertArrayEquals(big, f1.body)
        assertEquals(FrameType.PING, f2.type)
        assertEquals(0, f2.body.size)

        pool.submit { linkB.send(FrameType.PONG, byteArrayOf(7)) }.get()
        val f3 = linkA.receive()
        assertEquals(FrameType.PONG, f3.type)
        assertArrayEquals(byteArrayOf(7), f3.body)
        pool.shutdownNow()
    }

    @Test
    fun initiatorRefusesBlockedPeerBeforeSendingItsHello() {
        // Blockiert: Als Initiator kennen wir die Gegenseite nach Nachricht 2 – unser Hello (Name, Info) erreicht sie nicht mehr.
        val (a, b) = pipePair()
        val pool = Executors.newFixedThreadPool(2)
        val futureA = pool.submit<SecureLink> {
            SecureLink.handshake(a, alice, Hello(name = "Alice", about = "geheim"), initiator = true) { it.contentEquals(bob.publicKey) }
        }
        val futureB = pool.submit<SecureLink> { SecureLink.handshake(b, bob, Hello(name = "Bob"), initiator = false) }
        val refused = runCatching { futureA.get() }.exceptionOrNull()
        assertTrue(refused?.cause is eu.threedns.meshup.mesh.protocol.ProtocolException)
        // Die Engine schließt den Strom danach; Bob bekommt kein Hello und keine Verbindung.
        a.close()
        assertTrue(runCatching { futureB.get() }.isFailure)
        pool.shutdownNow()
    }
}
