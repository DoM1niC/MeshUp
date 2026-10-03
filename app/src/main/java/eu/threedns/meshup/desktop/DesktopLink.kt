package eu.threedns.meshup.desktop

import android.os.SystemClock
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.CipherState
import eu.threedns.meshup.crypto.HandshakePattern
import eu.threedns.meshup.crypto.HandshakeState
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.util.Strings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Socket

/**
 * Verbindung zur Desktop-App: Das Handy verbindet sich per TCP, beide Seiten
 * authentifizieren sich mit Noise_XX (Prolog „MeshUp-desktop/1“). Danach gehen
 * JSON-Nachrichten verschlüsselt hin und her, aufgeteilt in Stücke wie beim Mesh:
 * `u16 Länge | Chiffretext`, Klartext `Flag (Bit 0 = letztes) | bis zu 60000 Byte`.
 *
 * [liveness] zählt mit, wann zuletzt etwas kam und ging (jedes Stück, auch mitten in großen
 * Nachrichten) – daraus ergeben sich Pings und die Frist, nach der der Computer als weg gilt.
 */
class DesktopLink private constructor(
    private val socket: Socket,
    private val sendCipher: CipherState,
    private val recvCipher: CipherState,
    val remoteKey: ByteArray,
    /** Angaben des Desktops aus dem Handshake (Name, App, Version, Stufe). */
    val remoteInfo: JsonObject,
) : Closeable {
    private val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 16 * 1024))
    private val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 16 * 1024))
    private val writeLock = Any()
    internal val liveness = LinkLiveness(PING_AFTER_MS, DEAD_AFTER_MS, now())

    val remoteAddress: String get() = socket.remoteSocketAddress.toString().removePrefix("/")

    /** Thread-sicher. */
    fun send(message: JsonObject) {
        val bytes = message.toString().encodeToByteArray()
        if (bytes.size > MAX_MESSAGE) throw ProtocolException("Nachricht zu groß")
        synchronized(writeLock) {
            var offset = 0
            while (true) {
                val n = minOf(CHUNK, bytes.size - offset)
                val last = offset + n >= bytes.size
                val plain = ByteArray(1 + n)
                plain[0] = if (last) 1 else 0
                System.arraycopy(bytes, offset, plain, 1, n)
                val cipher = sendCipher.encryptWithAd(EMPTY, plain)
                out.writeShort(cipher.size)
                out.write(cipher)
                offset += n
                if (last) break
            }
            out.flush()
        }
        liveness.sent(now(), bytes.size)
    }

    /** Blockiert bis zur nächsten vollständigen Nachricht. Nur von einem Thread aufrufen. */
    fun receive(): JsonObject {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val frame = readFrame(inp)
            liveness.received(now())
            val plain = recvCipher.decryptWithAd(EMPTY, frame)
            if (plain.isEmpty()) throw ProtocolException("Leeres Stück")
            buffer.write(plain, 1, plain.size - 1)
            if (buffer.size() > MAX_MESSAGE) throw ProtocolException("Nachricht zu groß")
            if (plain[0].toInt() and 1 == 1) break
        }
        return Json.parseToJsonElement(buffer.toString(Charsets.UTF_8.name())).jsonObject
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        private val EMPTY = ByteArray(0)
        private val MAGIC = byteArrayOf('M'.code.toByte(), 'S'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 1)
        private val PROLOGUE = "MeshUp-desktop/1".toByteArray()
        const val CHUNK = 60_000
        const val MAX_MESSAGE = 16 * 1024 * 1024
        const val CONNECT_TIMEOUT_MS = 5_000
        private const val HANDSHAKE_TIMEOUT_MS = 10_000

        /**
         * Spätestens nach so langer Stille selbst etwas senden (Ping). Der Computer pingt seinerseits alle
         * 10 bis 25 s (ältere alle 30 s) und antwortet auf unsere Pings.
         */
        const val PING_AFTER_MS = 25_000L

        /** So lange ohne irgendetwas vom Computer, dann gilt die Verbindung als tot. */
        const val DEAD_AFTER_MS = 60_000L

        /**
         * Socket-Zeitlimit beim Lesen – nur ein Notnagel, die Lebenszeichen ([liveness]) trennen vorher.
         * Etwas länger als [DEAD_AFTER_MS], damit große eigene Sendungen die Frist verlängern können.
         */
        private const val READ_TIMEOUT_MS = 10 * 60_000

        /** Uhr der Lebenszeichen: zählt auch, während das Handy tief schläft. */
        fun now(): Long = SystemClock.elapsedRealtime()

        /**
         * Verbindet sich mit dem Desktop und prüft dessen Schlüssel gegen [expectedKey]
         * (aus dem QR-Code). [hello] geht verschlüsselt in der dritten Handshake-Nachricht
         * mit — beim ersten Mal mit dem Kopplungsgeheimnis.
         */
        fun connect(address: InetSocketAddress, identity: KeyPair, expectedKey: ByteArray, hello: JsonObject): DesktopLink {
            val socket = Socket()
            try {
                socket.connect(address, CONNECT_TIMEOUT_MS)
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
            return handshake(socket, identity, expectedKey, hello)
        }

        /** Handshake über einen schon verbundenen [socket]; bei Fehlern wird er geschlossen. */
        fun handshake(socket: Socket, identity: KeyPair, expectedKey: ByteArray, hello: JsonObject): DesktopLink {
            try {
                socket.soTimeout = HANDSHAKE_TIMEOUT_MS
                socket.tcpNoDelay = true
                val out = DataOutputStream(socket.getOutputStream())
                val inp = DataInputStream(socket.getInputStream())
                val hs = HandshakeState(HandshakePattern.XX, true, PROLOGUE, identity)
                out.write(MAGIC)
                writeFrame(out, hs.writeMessage(EMPTY))
                val info = hs.readMessage(readFrame(inp))
                val remote = hs.remoteStaticKey ?: throw ProtocolException(Strings.get(R.string.desktop_error_no_key))
                if (!remote.contentEquals(expectedKey)) throw ProtocolException(Strings.get(R.string.desktop_error_unexpected_key))
                writeFrame(out, hs.writeMessage(hello.toString().encodeToByteArray()))
                val (send, recv) = hs.split()
                socket.soTimeout = READ_TIMEOUT_MS
                val remoteInfo = runCatching { Json.parseToJsonElement(info.decodeToString()).jsonObject }.getOrElse { JsonObject(emptyMap()) }
                return DesktopLink(socket, send, recv, remote, remoteInfo)
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }

        private fun writeFrame(out: DataOutputStream, message: ByteArray) {
            out.writeShort(message.size)
            out.write(message)
            out.flush()
        }

        private fun readFrame(inp: DataInputStream): ByteArray {
            val len = inp.readUnsignedShort()
            if (len == 0) throw ProtocolException("Leere Noise-Nachricht")
            return ByteArray(len).also { inp.readFully(it) }
        }
    }
}
