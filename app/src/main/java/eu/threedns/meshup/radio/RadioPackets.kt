package eu.threedns.meshup.radio

import eu.threedns.meshup.call.Adpcm
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex

/**
 * Tonpakete des Funkgeräts (FrameType.RADIO_AUDIO): `txId(8) | seq(u16 BE) | ADPCM-Block` – derselbe
 * 20-ms-Block wie im Anruf, davor der Funkspruch, zu dem er gehört. So landet nichts aus einem
 * abgebrochenen oder fremden Funkspruch in der Wiedergabe.
 */
object RadioPackets {
    const val TX_ID_BYTES = 8
    const val HEADER = TX_ID_BYTES

    /** Neue Funkspruch-ID: 8 Byte Zufall als 16 Hex-Zeichen. */
    fun newTxId(): String = Crypto.randomBytes(TX_ID_BYTES).toHex()

    fun isTxId(id: String): Boolean = id.length == TX_ID_BYTES * 2 && id.all { it in '0'..'9' || it in 'a'..'f' }

    /** [call] = Paket wie im Anruf (seq | ADPCM-Block). */
    fun pack(txId: String, call: ByteArray): ByteArray {
        val id = txId.hexToBytes()
        require(id.size == TX_ID_BYTES) { "txId muss 8 Byte lang sein" }
        return id + call
    }

    /** Funkspruch-ID und Anruf-Paket (seq | ADPCM-Block); null bei kaputten Daten. */
    fun unpack(packet: ByteArray): Pair<String, ByteArray>? {
        if (packet.size < HEADER + 2 + Adpcm.HEADER || packet.size > HEADER + 2 + MAX_BLOCK) return null
        return packet.copyOfRange(0, HEADER).toHex() to packet.copyOfRange(HEADER, packet.size)
    }

    /** Ein ADPCM-Block für 20 ms bei 16 kHz: Kopf + 160 Byte. */
    private const val MAX_BLOCK = Adpcm.HEADER + 512
}
