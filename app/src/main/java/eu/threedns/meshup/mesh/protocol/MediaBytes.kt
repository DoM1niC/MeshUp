package eu.threedns.meshup.mesh.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ByteArraySerializer
import kotlinx.serialization.cbor.CborDecoder
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Medien-Bytes im Protokoll (Fotos, Sprachnachrichten, Vorschaubilder, Profil- und Gruppenbilder, Wellenformen,
 * Block-Prüfsummen) – Schritt 1 von 2 zu einer kompakten Kodierung.
 *
 * **Heute:** kotlinx.serialization legt ein ByteArray in CBOR als Liste einzelner Zahlen ab (Major-Typ 4): Werte
 * 0–23 kosten ein Byte, 24–255 zwei – komprimierte Medien im Mittel das 1,9-Fache ([PayloadBudget]). Ein
 * CBOR-Byte-String (Major-Typ 2) kostet dagegen nur einen Kopf von 1 bis 9 Byte.
 *
 * **Schritt 1 (diese Version):** Felder mit `@ByteString @Serializable(with = MediaBytesSerializer::class)` lesen
 * beides – die Zahlenliste und den Byte-String; der Kopf des Elements entscheidet. Geschrieben wird weiter die
 * Zahlenliste, Byte für Byte wie bisher (MediaBytesTest prüft das): Ältere Versionen kennen nur sie, ihr Decoder
 * scheitert an einem Byte-String – und damit an der ganzen Nachricht. Die `@ByteString`-Annotation ändert daran
 * nichts; sie sagt dem CborReader nur, dass er an dieser Stelle auch einen Byte-String lesen darf.
 *
 * **Schritt 2 (später, wenn genug Geräte Schritt 1 haben):** [WRITE_BYTE_STRINGS] auf true. [serialize] schreibt
 * dann über [ByteArraySerializer] – wegen der Annotation am Feld macht der CborWriter daraus einen Byte-String.
 * Danach:
 *  - [PayloadBudget] stimmt von selbst (es misst die echte Kodierung): Ein Umschlag fasst ~760 KB Mediendaten statt
 *    ~420 KB. Hochziehen lassen sich dann MediaFiles.MAX_IMAGE_HIGH_BYTES (bzw. das Ziel von „Hoch“ in
 *    encodeForMessage), VoiceLimits.INLINE_MS/INLINE_FILE_BYTES – Sprachnachrichten bis ~6 Minuten gingen wieder im
 *    Umschlag – und MediaFiles.MAX_VOICE_BYTES (beim Empfänger zugleich die Annahmegrenze, also erst, wenn alle
 *    Empfänger die neue Grenze kennen).
 *  - Wer nicht abwarten will, bis praktisch alle aktualisiert haben, kann es je Empfänger entscheiden: Schritt 1
 *    erhöht dafür am besten zusätzlich [Hello.PROTOCOL_VERSION] (wird beim Verbinden ausgetauscht, bisher nirgends
 *    ausgewertet) bzw. ein Merkmal im Profil ([Payload.Profile]); Byte-Strings bekommen dann nur Kontakte, die es
 *    gemeldet haben – alle anderen und Gruppen mit gemischten Ständen weiter die Zahlenliste. Dazu müsste
 *    [Codec.encodePayload] je Empfänger kodieren (heute kodiert Outbox.seal ohnehin je Empfänger).
 *  - Die Zahlenliste lesen können muss die App dauerhaft: gespeicherte Umschläge, Backups und ältere Absender.
 */
object MediaBytesSerializer : KSerializer<ByteArray> {
    /**
     * Schritt 2: Byte-Strings schreiben. Erst umstellen, wenn (fast) alle Empfänger Schritt 1 haben – siehe oben.
     */
    const val WRITE_BYTE_STRINGS = false

    private val bytes = ByteArraySerializer()

    /** Eigener Name: Mit dem Deskriptor von [ByteArraySerializer] würde der CborReader selbst entscheiden. */
    override val descriptor: SerialDescriptor = SerialDescriptor("eu.threedns.meshup.MediaBytes", bytes.descriptor)

    override fun serialize(encoder: Encoder, value: ByteArray) {
        @Suppress("KotlinConstantConditions")
        if (WRITE_BYTE_STRINGS) {
            encoder.encodeSerializableValue(bytes, value)
            return
        }
        // Zahlenliste wie ByteArraySerializer – auch mit @ByteString am Feld, weil der Deskriptor ein anderer ist.
        val list = encoder.beginCollection(bytes.descriptor, value.size)
        for (i in value.indices) list.encodeByteElement(bytes.descriptor, i, value[i])
        list.endStructure(bytes.descriptor)
    }

    override fun deserialize(decoder: Decoder): ByteArray {
        // Außerhalb von CBOR (etwa JSON) gibt es nur die Liste.
        if (decoder !is CborDecoder) return readList(decoder)
        return try {
            readList(decoder)
        } catch (listFailed: SerializationException) {
            // Kein Listenkopf: Der Parser prüft den Kopf, bevor er etwas verbraucht – an derselben Stelle steht also
            // ein Byte-String (Schritt 2). Den liest der CborReader dank @ByteString am Feld selbst.
            try {
                decoder.decodeSerializableValue(bytes)
            } catch (e: SerializationException) {
                e.addSuppressed(listFailed)
                throw e
            }
        }
    }

    private fun readList(decoder: Decoder): ByteArray {
        val list = decoder.beginStructure(bytes.descriptor)
        val known = list.decodeCollectionSize(bytes.descriptor)
        val sequential = list.decodeSequentially() && known >= 0
        // Die angekündigte Länge kommt von außen: nicht blind so viel Speicher anlegen.
        var out = ByteArray(known.coerceIn(16, 1 shl 20))
        var size = 0
        while (true) {
            val index = if (sequential) size.takeIf { it < known } ?: CompositeDecoder.DECODE_DONE else list.decodeElementIndex(bytes.descriptor)
            if (index == CompositeDecoder.DECODE_DONE) break
            if (size == out.size) out = out.copyOf(out.size * 2)
            out[size++] = list.decodeByteElement(bytes.descriptor, index)
        }
        list.endStructure(bytes.descriptor)
        return if (size == out.size) out else out.copyOf(size)
    }
}
