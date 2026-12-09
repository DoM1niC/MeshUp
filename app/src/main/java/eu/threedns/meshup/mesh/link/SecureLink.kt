package eu.threedns.meshup.mesh.link

import eu.threedns.meshup.crypto.CipherState
import eu.threedns.meshup.crypto.HandshakePattern
import eu.threedns.meshup.crypto.HandshakeState
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Envelope
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.ProtocolException
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Ein beliebiger bidirektionaler Bytestrom: TCP-Socket, Bluetooth-L2CAP-Kanal … */
interface DuplexStream : Closeable {
    val input: InputStream
    val output: OutputStream
    val description: String

    /** Adresse der Gegenseite im WLAN (ohne Port), wo es eine gibt – zum frühen Abweisen Blockierter. */
    val remoteHost: String? get() = null

    /**
     * Während eines Anrufs nur wenig im Sendepuffer des Systems halten: Bricht der Mobilfunk ein,
     * stauten sich dort sonst Sekunden an Video vor dem Ton.
     */
    fun setRealtime(enabled: Boolean) = Unit
}

object FrameType {
    const val PING = 0x01
    const val PONG = 0x02
    const val ENVELOPE = 0x10
    const val INVENTORY = 0x11
    const val WANT = 0x12
    const val DONE = 0x13

    /**
     * Größen der Umschläge des folgenden Inventars: `id(16) | u32 Größe` je Eintrag – nur über Verbindungen, die nicht in der Nähe
     * sind (Tarnabruf mit Grenzen, mesh.CoverRules). Ältere Versionen ignorieren den Typ.
     */
    const val INVENTORY_SIZES = 0x14
    const val PROFILE_REQUEST = 0x20
    const val PROFILE = 0x21

    /**
     * Mehrgeräte: Bitte um die Geräteliste – wenn das Hello eine neuere Version nennt als die gespeicherte.
     * Ältere Versionen ignorieren diesen und [DEVICES].
     */
    const val DEVICES_REQUEST = 0x22

    /** Die signierte Geräteliste ([eu.threedns.meshup.mesh.protocol.SignedDeviceList]) – nur an Kontakte. */
    const val DEVICES = 0x23

    /**
     * Mehrgeräte Phase 2: Kopplung eines neuen Geräts – Steuernachricht ([eu.threedns.meshup.devices.PairMessage]).
     * Ältere Versionen ignorieren diesen und [PAIR_DATA].
     */
    const val PAIR = 0x24

    /** Kopplung: ein Stück der Kopplungsdatei, `u64 Offset | Bytes` (siehe devices.PairProtocol). */
    const val PAIR_DATA = 0x25

    /**
     * Mehrgeräte Phase 7: Übergabe eines Pseudonyms an ein anderes eigenes Gerät
     * ([eu.threedns.meshup.mesh.protocol.PseudonymTransfer]) – nur über Verbindungen in der Nähe, nie über einen Mesh-Node.
     * Ältere Versionen ignorieren den Typ.
     */
    const val PSEUDONYM = 0x26

    /**
     * Mehrgeräte Phase 5b: Lückenfüller zwischen den eigenen Geräten – eine [eu.threedns.meshup.devices.GapMessage] (CBOR).
     * Nur von Geräten der eigenen Liste angenommen; ältere Versionen ignorieren den Typ.
     */
    const val GAP = 0x27

    /**
     * Info („about“) nach dem Handshake ([eu.threedns.meshup.mesh.protocol.AboutSignal]): Als Antwortender geht unser Hello
     * hinaus, bevor wir wissen, wer verbindet – dort steht die Info deshalb nicht mehr, sondern kommt danach, nur an wen sie
     * sehen darf (nie an Blockierte). Ältere Versionen ignorieren den Typ und behalten die gespeicherte Info.
     */
    const val ABOUT = 0x28
    const val TYPING = 0x30
    const val PRESENCE = 0x31

    /**
     * Netze über eine Bridge: „tippt …“ in einem Netz-Chat ([eu.threedns.meshup.mesh.protocol.NetSignal], CBOR) – nur zwischen
     * Bridge und den Geräten ihres Besitzers. Ältere Versionen ignorieren den Typ.
     */
    const val NET_SIGNAL = 0x32

    /**
     * Netze über eine Bridge: Online-Status eines Kontakts ([eu.threedns.meshup.mesh.protocol.NetPresence], CBOR) – nur von
     * der Bridge an die Geräte ihres Besitzers (Bridge-Link 1.4). Ältere Versionen ignorieren den Typ.
     */
    const val NET_PRESENCE = 0x33

    /**
     * Netze über eine Bridge: „jemand schaut in diesen Netz-Chat“ ([eu.threedns.meshup.mesh.protocol.NetWatch], CBOR) – nur
     * von den Geräten an die Bridge. Ältere Gateways ignorieren den Typ.
     */
    const val NET_WATCH = 0x34
    const val CALL_SIGNAL = 0x40
    const val CALL_AUDIO = 0x41
    const val CALL_VIDEO = 0x42

    /** Funkgerät (Push-to-Talk): Kanal belegen/freigeben ([eu.threedns.meshup.mesh.protocol.RadioSignal]). */
    const val RADIO_SIGNAL = 0x43

    /** Funkgerät: Ton, `txId(8) | seq(u16) | ADPCM-Block` (siehe radio.RadioPackets). */
    const val RADIO_AUDIO = 0x44
    const val FILE_QUERY = 0x50
    const val FILE_HAVE = 0x51
    const val FILE_REQUEST = 0x52
    const val FILE_CHUNK = 0x53

    /**
     * Notruf an alle Geräte in der Nähe ([eu.threedns.meshup.mesh.protocol.SosBeacon]), wird von
     * Gerät zu Gerät weitergereicht. Ältere Versionen ignorieren diesen und die Funk-Typen.
     */
    const val SOS = 0x60
}

class Frame(val type: Int, val body: ByteArray)

/**
 * Eine per Noise_XX verschlüsselte und beidseitig authentifizierte Verbindung.
 *
 * Auf dem Draht ist jede Noise-Nachricht `u16 Länge | Chiffretext`. Ein
 * Anwendungs-Frame (`Typ | Inhalt`) wird dafür in Stücke zu höchstens
 * [CHUNK] Byte geteilt; jedes Stück beginnt mit einem Flag-Byte (Bit 0 = letztes).
 */
class SecureLink private constructor(
    private val stream: DuplexStream,
    private val sendCipher: CipherState,
    private val recvCipher: CipherState,
    val remoteKey: ByteArray,
    val remoteHello: Hello,
    val initiator: Boolean,
) : Closeable {
    private val out = DataOutputStream(BufferedOutputStream(stream.output, 16 * 1024))
    private val inp = DataInputStream(BufferedInputStream(stream.input, 16 * 1024))
    private val writeLock = Any()

    val description: String get() = stream.description

    /**
     * Fortschritt mitten in einem großen Frame: ein Stück (nicht das letzte) ist angekommen und geprüft bzw. hinausgegangen.
     * Über eine langsame Leitung dauert ein Umschlag von 768 KB länger als die Antwortfrist der Lebenszeichen – ohne das gälte
     * die Verbindung währenddessen als tot (MeshEngine). Kommen im Lese- bzw. Schreib-Thread und dürfen nicht blockieren.
     */
    @Volatile
    var onChunkReceived: (() -> Unit)? = null

    @Volatile
    var onChunkSent: (() -> Unit)? = null

    fun setRealtime(enabled: Boolean) = stream.setRealtime(enabled)

    /** Blockiert, bis der Frame geschrieben ist. Thread-sicher. */
    fun send(type: Int, body: ByteArray = EMPTY) {
        if (body.size + 1 > MAX_FRAME) throw ProtocolException("Frame zu groß")
        val frame = ByteArray(body.size + 1)
        frame[0] = type.toByte()
        System.arraycopy(body, 0, frame, 1, body.size)
        synchronized(writeLock) {
            var offset = 0
            while (true) {
                val n = minOf(CHUNK, frame.size - offset)
                val last = offset + n >= frame.size
                val plain = ByteArray(1 + n)
                plain[0] = if (last) 1 else 0
                System.arraycopy(frame, offset, plain, 1, n)
                val cipher = sendCipher.encryptWithAd(EMPTY, plain)
                out.writeShort(cipher.size)
                out.write(cipher)
                offset += n
                if (last) break
                // Ein volles Stück ist größer als der Puffer: Es ist damit beim System angekommen, nicht nur zwischengespeichert.
                onChunkSent?.invoke()
            }
            out.flush()
        }
    }

    /** Blockiert bis zum nächsten vollständigen Frame. Nur von einem Thread aufrufen. */
    fun receive(): Frame {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val plain = recvCipher.decryptWithAd(EMPTY, readNoiseMessage(inp))
            if (plain.isEmpty()) throw ProtocolException("Leeres Stück")
            buffer.write(plain, 1, plain.size - 1)
            if (buffer.size() > MAX_FRAME) throw ProtocolException("Frame zu groß")
            if (plain[0].toInt() and 1 == 1) break
            onChunkReceived?.invoke()
        }
        val bytes = buffer.toByteArray()
        if (bytes.isEmpty()) throw ProtocolException("Frame ohne Typ")
        return Frame(bytes[0].toInt() and 0xff, bytes.copyOfRange(1, bytes.size))
    }

    override fun close() {
        runCatching { stream.close() }
    }

    companion object {
        private val EMPTY = ByteArray(0)
        private val MAGIC = byteArrayOf('M'.code.toByte(), 'S'.code.toByte(), 'H'.code.toByte(), 'U'.code.toByte(), 1)
        private val PROLOGUE = "MeshUp-link/1".toByteArray()
        const val CHUNK = 60_000
        const val MAX_FRAME = Envelope.MAX_SIZE + 64 * 1024

        /**
         * Führt den Noise_XX-Handshake aus. Blockierend; der Aufrufer sorgt für
         * ein Zeitlimit, indem er [stream] bei Bedarf schließt. [refuse]: Als Initiator kennen wir die Gegenseite nach
         * Nachricht 2 – ist sie abzuweisen (blockiert), bricht der Handshake ab, bevor unser Hello (Name, Info) sie erreicht.
         * Als Antwortender geht das Hello schon mit Nachricht 2 hinaus, die Engine weist danach ab.
         */
        fun handshake(stream: DuplexStream, identity: KeyPair, hello: Hello, initiator: Boolean, refuse: (ByteArray) -> Boolean = { false }): SecureLink {
            val out = DataOutputStream(stream.output)
            val inp = DataInputStream(stream.input)
            val hs = HandshakeState(HandshakePattern.XX, initiator, PROLOGUE, identity)
            val myHello = Codec.cbor.encodeToByteArray(Hello.serializer(), hello)
            val remoteHelloBytes: ByteArray
            if (initiator) {
                out.write(MAGIC)
                writeNoiseMessage(out, hs.writeMessage(EMPTY))
                remoteHelloBytes = hs.readMessage(readNoiseMessage(inp))
                if (refuse(hs.remoteStaticKey!!)) throw ProtocolException("Gegenseite abgewiesen")
                writeNoiseMessage(out, hs.writeMessage(myHello))
            } else {
                val magic = ByteArray(MAGIC.size)
                inp.readFully(magic)
                if (!magic.contentEquals(MAGIC)) throw ProtocolException("Kein MeshUp-Gegenüber")
                hs.readMessage(readNoiseMessage(inp))
                writeNoiseMessage(out, hs.writeMessage(myHello))
                remoteHelloBytes = hs.readMessage(readNoiseMessage(inp))
            }
            val remoteHello = try {
                Codec.cbor.decodeFromByteArray(Hello.serializer(), remoteHelloBytes)
            } catch (e: Exception) {
                throw ProtocolException("Ungültiges Hello: ${e.message}")
            }
            val (send, recv) = hs.split()
            return SecureLink(stream, send, recv, hs.remoteStaticKey!!, remoteHello, initiator)
        }

        private fun writeNoiseMessage(out: DataOutputStream, message: ByteArray) {
            out.writeShort(message.size)
            out.write(message)
            out.flush()
        }

        private fun readNoiseMessage(inp: DataInputStream): ByteArray {
            val len = inp.readUnsignedShort()
            if (len == 0) throw ProtocolException("Leere Noise-Nachricht")
            return ByteArray(len).also { inp.readFully(it) }
        }
    }
}
