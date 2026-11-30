package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FeedPoll
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.FeedSignature
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * Signatur des Verfassers an einem Feed-Beitrag (docs/feeds.md „Signaturen“): Wer einen Beitrag im Feed teilt oder einen
 * Kommentar weiterreicht, kann damit weder Inhalt noch Verfasser fälschen. Signiert wird mit dem Geräteschlüssel wie bei
 * Gruppenständen (groups.GroupAuth): auf dem Hauptgerät ist er der Kontoschlüssel, ein Zweitgerät legt seine vom Konto
 * signierte Geräteliste bei.
 *
 *     sig = XEdDSA(Konto bzw. Gerät des Kontos, "MeshUp-feed-post/1" ‖ SHA-256(Felder))
 *     Felder = Konto, ID, Zeit, Text, SHA-256 je Foto, SHA-256(Video: ID ‖ Schlüssel ‖ Block-Prüfsummen), Bezug (Beitrag), Bezug (Kommentar)
 *              [, "poll", Antworten, Ende [, "multi"]] [, "photos", SHA-256 je Foto-Datei (ID ‖ Schlüssel ‖ Block-Prüfsummen)]
 *
 * Jedes Feld mit Länge davor (fehlt es: −1), damit sich Grenzen nicht verschieben lassen. Die Linkvorschau ist nicht signiert –
 * der Link selbst steht im Text.
 */
object FeedAuth {
    private val LABEL = "MeshUp-feed-post/1".toByteArray(Charsets.UTF_8)
    private val POLL = "poll".toByteArray(Charsets.UTF_8)
    private val MULTI = "multi".toByteArray(Charsets.UTF_8)
    private val PHOTOS = "photos".toByteArray(Charsets.UTF_8)

    /** Was signiert wird – aus den Feldern, wie sie im Beitrag stehen. [author] = Konto (Hex). */
    fun message(
        author: String,
        id: String,
        sentAt: Long,
        text: String?,
        images: List<ByteArray>,
        file: FileOffer?,
        reply: FeedRef?,
        quote: FeedRef?,
        /** Umfrage am Beitrag; null = keine. */
        poll: FeedPoll? = null,
        /** „Fotos in hoher Qualität“: die Datei-Angebote der Fotos; leer = keine. */
        photos: List<FileOffer> = emptyList(),
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        fun field(bytes: ByteArray?) {
            if (bytes == null) data.writeInt(-1) else {
                data.writeInt(bytes.size)
                data.write(bytes)
            }
        }
        fun ref(r: FeedRef?) = field(r?.let { "${it.author}/${it.id}".toByteArray(Charsets.UTF_8) })
        field(author.lowercase().toByteArray(Charsets.UTF_8))
        field(id.toByteArray(Charsets.UTF_8))
        data.writeLong(sentAt)
        field(text?.toByteArray(Charsets.UTF_8))
        data.writeInt(images.size)
        images.forEach { field(Crypto.sha256(it)) }
        field(file?.let { Crypto.sha256(it.fileId, it.key, it.hashes) })
        ref(reply)
        ref(quote)
        // Erweiterungen hängen nur an, wenn es sie gibt – mit einer Marke davor, damit sie sich nicht verwechseln lassen. Ein
        // Beitrag ohne sie ergibt dieselben Bytes wie vor ihrer Einführung (FeedAuthTest).
        if (poll != null) {
            field(POLL)
            data.writeInt(poll.options.size)
            poll.options.forEach { field(it.toByteArray(Charsets.UTF_8)) }
            data.writeLong(poll.endsAt)
            // Mehrfachauswahl nur, wenn gesetzt – so bleiben die Signaturen bisheriger Umfragen gültig.
            if (poll.multi) field(MULTI)
        }
        if (photos.isNotEmpty()) {
            field(PHOTOS)
            data.writeInt(photos.size)
            photos.forEach { field(Crypto.sha256(it.fileId, it.key, it.hashes)) }
        }
        data.flush()
        return LABEL + Crypto.sha256(out.toByteArray())
    }

    /**
     * Signiert [message] für das Konto [author] (Hex) mit dem Geräteschlüssel [keys]; [ownList] = die eigene signierte
     * Geräteliste (nur auf einem Zweitgerät nötig). null, wenn ein Zweitgerät keine Liste hat.
     */
    fun sign(author: String, message: ByteArray, keys: KeyPair, ownList: SignedDeviceList?): FeedSignature? {
        val isAccount = keys.publicKey.toHex() == author.lowercase()
        if (!isAccount && ownList == null) return null
        val sig = XEdDSA.sign(keys.privateKey, message)
        return if (isAccount) FeedSignature(sig) else FeedSignature(sig, keys.publicKey.copyOf(), ownList)
    }

    /** Stimmt [auth] für das Konto [author] (Hex) über [message]? Ein Zweitgerät muss in der beigelegten Liste des Kontos stehen. */
    fun verify(author: String, auth: FeedSignature?, message: ByteArray, isRevokedDevice: (String) -> Boolean = { false }): Boolean {
        if (auth == null || auth.sig.size != XEdDSA.SIGNATURE_SIZE) return false
        val account = runCatching { author.hexToBytes() }.getOrNull()?.takeIf { it.size == 32 } ?: return false
        val device = auth.signer
        if (device == null || device.contentEquals(account)) return runCatching { XEdDSA.verify(account, message, auth.sig) }.getOrDefault(false)
        if (device.size != 32) return false
        val deviceHex = device.toHex()
        if (isRevokedDevice(deviceHex)) return false
        val list = auth.list ?: return false
        val checked = (DeviceListRules.check(author.lowercase(), list) as? DeviceListRules.Check.Valid)?.list ?: return false
        if (checked.devices.none { it.key == deviceHex } || deviceHex in checked.revoked) return false
        return runCatching { XEdDSA.verify(device, message, auth.sig) }.getOrDefault(false)
    }

    /** Für die Datenbank (FeedPostEntity.auth). */
    fun encode(auth: FeedSignature?): ByteArray? = auth?.let { Codec.cbor.encodeToByteArray(FeedSignature.serializer(), it) }

    fun decode(bytes: ByteArray?): FeedSignature? = bytes?.let { runCatching { Codec.cbor.decodeFromByteArray(FeedSignature.serializer(), it) }.getOrNull() }
}
