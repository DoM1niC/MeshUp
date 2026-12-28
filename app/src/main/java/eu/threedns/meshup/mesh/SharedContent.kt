package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload

/**
 * Inhalt einer Sammel-Ablage (docs/plan-sender-keys.md Etappe 1, [Payload.Shared]) – ohne Android, getestet.
 *
 * Der Inhalt (ein kodierter Payload, für alle Empfänger gleich) wird **einmal** verschlüsselt: ChaCha20-Poly1305 mit einem
 * zufälligen Schlüssel nur für diesen Blob, Nonce 0 (der Schlüssel dient genau einmal), zusätzliche Daten `MeshUp-shared/1`.
 * Blob-ID = SHA-256(Blob)[0..16) – so rechnet sie auch der Mesh-Node (meshup_node/internal/mailbox). Schlüssel, ID und Größe gehen je
 * Empfänger-Gerät im gewöhnlichen Noise_X-Umschlag mit; der Node sieht nur den Blob und kann ihn weder lesen noch unbemerkt
 * tauschen (der Empfänger prüft die ID, die im Ende-zu-Ende-Umschlag steht). Sicherheit damit wie bisher: Wer den Schlüssel
 * eines Empfänger-Geräts hat, liest, was an dieses Gerät ging – nicht mehr.
 */
object SharedContent {
    private val AD = "MeshUp-shared/1".toByteArray()
    private val NONCE = ByteArray(12)
    const val KEY_SIZE = 32
    const val ID_SIZE = 16

    /** Ein verschlüsselter Inhalt: [id] (16 Byte), [key] (32 Byte), [data] = der Blob. */
    class Blob(val id: ByteArray, val key: ByteArray, val data: ByteArray)

    fun idOf(data: ByteArray): ByteArray = Crypto.sha256(data).copyOf(ID_SIZE)

    /** [inner] (kodierter Payload) einmal verschlüsseln; [key] nur für Testvektoren – sonst immer frisch. */
    fun seal(inner: ByteArray, key: ByteArray = Crypto.randomBytes(KEY_SIZE)): Blob {
        require(key.size == KEY_SIZE)
        val data = Crypto.aeadEncrypt(key, NONCE, AD, inner)
        return Blob(idOf(data), key, data)
    }

    /** Blob [data] zu [shared] öffnen; null = passt nicht (Größe, Prüfsumme, Schlüssel, manipuliert). */
    fun open(shared: Payload.Shared, data: ByteArray): ByteArray? {
        if (shared.key.size != KEY_SIZE || shared.blob.size != ID_SIZE || shared.size != data.size) return null
        if (!Crypto.constantTimeEquals(idOf(data), shared.blob)) return null
        return runCatching { Crypto.aeadDecrypt(shared.key, NONCE, AD, data) }.getOrNull()
    }

    /**
     * Inhalt eines geöffneten Blobs: nie wieder eine Hülle, ein Abgleich eigener Geräte oder eine Sammel-Ablage – sonst null
     * (verwerfen). Unlesbares (Typ einer späteren Version) ebenso.
     */
    fun innerOf(bytes: ByteArray): Payload? = runCatching { Codec.decodePayload(bytes) }.getOrNull()?.takeIf {
        it !is Payload.Shared && it !is Payload.MultiDevice && it !is Payload.FromDevice && it !is Payload.Own && it !is Payload.Bridged
    }

    /** Gehört ein Grabstein mit Quittungsgeheimnis [known] zu dem Umschlag mit [ack]? Ohne ([known] null: abgewiesen) immer. */
    fun sameEnvelope(known: ByteArray?, ack: ByteArray): Boolean = known == null || Crypto.constantTimeEquals(known, ack)

    /** Inhalt im Umschlag an ein Gerät: Blob-Angaben und der gewöhnliche Umschlag [replaces] samt Quittungsgeheimnis [ack]. */
    fun pointer(blob: Blob, replaces: ByteArray, ack: ByteArray): Payload.Shared =
        Payload.Shared(blob = blob.id, key = blob.key, size = blob.data.size, replaces = replaces, ack = ack)
}
