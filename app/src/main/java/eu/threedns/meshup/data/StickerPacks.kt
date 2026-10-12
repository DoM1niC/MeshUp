package eu.threedns.meshup.data

import eu.threedns.meshup.files.MediaSniffer
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.StickerData
import eu.threedns.meshup.mesh.protocol.StickerPackFile
import eu.threedns.meshup.mesh.protocol.StickerPackShare
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Sticker-Pakete teilen – Regeln ohne Android (prüfbar in Unit-Tests). Ein geteiltes Paket ist eine Nachricht der Art
 * MessageKind.STICKER_PACK mit [StickerPackShare] (Payload.Message.stickerPack): die Paketdatei ([StickerPackFile], CBOR) mit
 * allen Stickern samt Medium – im Umschlag, wenn sie hineinpasst (eigene Sticker sind WebP ≤ 100 KiB, ein Paket mit gut einem
 * halben Dutzend passt), sonst als P2P-Datei wie ein Video; dann trägt die Nachricht nur die Vorschau (die ersten
 * [PREVIEW_COUNT] Sticker verkleinert). Ältere Versionen überlesen das Feld und zeigen den Text „Sticker-Paket „Name“ …“.
 *
 * Der Empfänger sieht eine Karte mit Name, Zahl, Vorschau und „Hinzufügen“: Das legt ein eigenes Paket an ([localId] – vom
 * Absender und seiner Paket-ID abgeleitet, so erkennt die Karte „schon hinzugefügt“, und ein Absender kann kein fremdes Paket
 * überschreiben). Jeder Sticker wird beim Hinzufügen geprüft ([unpack]: Typ, Größe, ID = SHA-256 nachgerechnet).
 */
object StickerPacks {
    /** Typ der Paketdatei als P2P-Datei. */
    const val MIME = "application/x-meshup-stickers"

    /** Endung der Paketdatei (Datei-Angebot, media/). */
    const val EXTENSION = "stickers"

    /** Paketdatei höchstens (alle Sticker samt Standbildern, Lottie gepackt) – größere lassen sich nicht teilen. */
    const val MAX_FILE_BYTES = 24 * 1024 * 1024

    /** Paket als Datei bis zu dieser Größe lädt von selbst (dann fügt „Hinzufügen“ es gleich hinzu); größere auf „Hinzufügen“. */
    const val AUTO_DOWNLOAD_BYTES = 5L * 1024 * 1024

    /** So viele Sticker zeigt die Karte als Vorschau. */
    const val PREVIEW_COUNT = 4

    /** Vorschaubild in einer Vorschau-Paketdatei: Kantenlänge und Größe höchstens. */
    const val PREVIEW_SIDE = 160
    const val MAX_PREVIEW_BYTES = 16 * 1024

    /** Standbild eines Lottie-Stickers höchstens (WebP). */
    const val MAX_STILL_BYTES = 64 * 1024

    private val PACK_ID = Regex("^[A-Za-z0-9-]{1,64}$")

    fun validPackId(id: String?): Boolean = id != null && PACK_ID.matches(id)

    fun encode(file: StickerPackFile): ByteArray = Codec.cbor.encodeToByteArray(StickerPackFile.serializer(), file)

    /** Paketdatei lesen und säubern ([clean]); null = keine brauchbare. */
    fun decode(bytes: ByteArray?): StickerPackFile? {
        if (bytes == null || bytes.isEmpty() || bytes.size > MAX_FILE_BYTES) return null
        return runCatching { Codec.cbor.decodeFromByteArray(StickerPackFile.serializer(), bytes) }.getOrNull()?.let(::clean)
    }

    /**
     * Kopf einer Paketdatei säubern: gültige ID, Name nicht leer (gekürzt), 1 bis [Stickers.MAX_PER_PACK] Sticker; ein ganzes
     * Paket zählt genau seine Sticker, eine Vorschau höchstens [PREVIEW_COUNT]. null = unbrauchbar.
     */
    fun clean(file: StickerPackFile): StickerPackFile? {
        if (!validPackId(file.id)) return null
        val name = Stickers.clip(file.name, Stickers.MAX_NAME) ?: return null
        if (file.stickers.size > Stickers.MAX_PER_PACK) return null
        val count = if (file.preview) file.count else file.stickers.size
        if (count !in 1..Stickers.MAX_PER_PACK) return null
        if (file.preview && file.stickers.size > PREVIEW_COUNT) return null
        return file.copy(name = name, publisher = Stickers.clip(file.publisher, Stickers.MAX_NAME), count = count)
    }

    /** Ein empfangenes Paket: Kopf der Paketdatei, die Datei selbst und das Angebot des ganzen Pakets (null = steckt in [data]). */
    class Accepted(val file: StickerPackFile, val data: ByteArray, val offer: FileOffer?)

    /**
     * Geteiltes Paket prüfen (Empfang, Abgleich eigener Geräte): Paketdatei lesbar, eine Vorschau nur mit Datei-Angebot, das
     * Angebot vom Typ [MIME] und höchstens [MAX_FILE_BYTES] groß. Die Sticker selbst prüft erst das Hinzufügen ([unpack]).
     * null = kein brauchbares Paket – dann bleibt der Text, wie ihn ältere Versionen zeigen.
     */
    fun accept(share: StickerPackShare?): Accepted? {
        share ?: return null
        val file = decode(share.data) ?: return null
        val offer = share.file
        if (offer != null) {
            if (offer.mime.substringBefore(';').trim().lowercase() != MIME || offer.size !in 1..MAX_FILE_BYTES.toLong()) return null
        } else if (file.preview) {
            return null
        }
        return Accepted(file, share.data, offer)
    }

    /** Ein Sticker aus Paket bzw. Abgleich – entpackt und geprüft. */
    class Unpacked(val id: String, val mime: String, val bytes: ByteArray, val still: ByteArray?, val emoji: String?)

    /**
     * Sticker [d] entpacken und prüfen: Lottie gepackt höchstens [Stickers.MAX_LOTTIE_BYTES] entpackt und nach Lottie aussehend,
     * Bilder als WebP/PNG (auch GIF/JPEG aus Netzen) bis [Stickers.MAX_RECEIVED_IMAGE_BYTES]; die ID muss die SHA-256 des
     * Mediums sein. null = unbrauchbar (der Sticker fällt weg, das übrige Paket bleibt).
     */
    fun unpack(d: StickerData): Unpacked? {
        val lottie = d.mime.substringBefore(';').trim().lowercase() == Stickers.MIME_LOTTIE
        val bytes = if (d.deflated) inflate(d.data, Stickers.MAX_LOTTIE_BYTES) ?: return null else d.data
        if (bytes.isEmpty()) return null
        val mime = if (lottie) {
            if (bytes.size > Stickers.MAX_LOTTIE_BYTES || !Stickers.looksLikeLottie(bytes)) return null
            Stickers.MIME_LOTTIE
        } else {
            if (bytes.size > Stickers.MAX_RECEIVED_IMAGE_BYTES) return null
            Stickers.imageMime(head(bytes)) ?: return null
        }
        val id = Stickers.idOf(bytes)
        if (!d.id.equals(id, ignoreCase = true)) return null
        val still = d.still?.takeIf { lottie && it.size <= MAX_STILL_BYTES && Stickers.imageMime(head(it)) != null }
        return Unpacked(id, mime, bytes, still, Stickers.clip(d.emoji, Stickers.MAX_EMOJI))
    }

    /** Sticker für Paket bzw. Abgleich verpacken: Lottie gepackt und mit Standbild, Bilder wie sie sind. */
    fun pack(id: String, mime: String, bytes: ByteArray, still: ByteArray?, emoji: String?): StickerData {
        val lottie = mime == Stickers.MIME_LOTTIE
        return StickerData(
            id = id,
            mime = mime,
            data = if (lottie) deflate(bytes) else bytes,
            deflated = lottie,
            still = still?.takeIf { lottie && it.size <= MAX_STILL_BYTES },
            emoji = emoji,
        )
    }

    /** Größe eines verpackten Stickers im Umschlag (ungefähr, für das Aufteilen auf mehrere). */
    fun size(d: StickerData): Int = d.data.size + (d.still?.size ?: 0) + 160

    /**
     * Sticker auf Umschläge verteilen: je Teil höchstens [maxBytes] ([size]); was allein nicht passt, fällt weg. Reihenfolge
     * bleibt.
     */
    fun chunks(items: List<StickerData>, maxBytes: Int): List<List<StickerData>> {
        val out = mutableListOf<List<StickerData>>()
        var current = mutableListOf<StickerData>()
        var bytes = 0
        for (d in items) {
            val s = size(d)
            if (s > maxBytes) continue
            if (current.isNotEmpty() && bytes + s > maxBytes) {
                out += current
                current = mutableListOf()
                bytes = 0
            }
            current += d
            bytes += s
        }
        if (current.isNotEmpty()) out += current
        return out
    }

    /**
     * Paket-ID beim Empfänger: abgeleitet von Absender [sender] (Konto bzw. Pseudonym) und dessen Paket-ID [packId]. Dasselbe
     * Paket zweimal hinzugefügt ist eins (auch auf den anderen eigenen Geräten, die es über den Abgleich bekommen); ein Absender
     * trifft nie ein Paket, das man selbst angelegt hat.
     */
    fun localId(sender: String, packId: String): String = UUID.nameUUIDFromBytes("meshup-stickerpack:$sender:$packId".toByteArray(Charsets.UTF_8)).toString()

    /** Zeile der Nachricht (Chatliste, Suche, Zitate, ältere Computer): „Sticker-Paket „Name““. */
    fun label(name: String, texts: TextSource = AppTexts): String = texts.get(eu.threedns.meshup.R.string.sticker_pack_message, name)

    /** Hinweis für ältere Versionen ([Payload.Message.text]): Name, Zahl und dass es erst eine neuere Version hinzufügen kann. */
    fun fallbackText(name: String, count: Int, texts: TextSource = AppTexts): String =
        texts.plural(eu.threedns.meshup.R.plurals.sticker_pack_fallback, count, name, count)

    /** Dateiname des Datei-Angebots: Name des Pakets, ohne Zeichen, die Dateisysteme nicht mögen. */
    fun fileName(name: String): String = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(64).ifEmpty { "Sticker" } + "." + EXTENSION

    fun deflate(bytes: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(bytes)
            deflater.finish()
            val out = ByteArrayOutputStream(maxOf(64, bytes.size / 4))
            val buf = ByteArray(16 * 1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    /** Entpacken, höchstens [max] Byte; null = kaputt oder größer. */
    fun inflate(bytes: ByteArray, max: Int): ByteArray? {
        val inflater = Inflater()
        try {
            inflater.setInput(bytes)
            val out = ByteArrayOutputStream(minOf(max, maxOf(256, bytes.size * 4)))
            val buf = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
                if (out.size() + n > max) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } catch (e: java.util.zip.DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    private fun head(bytes: ByteArray): ByteArray = bytes.copyOf(minOf(bytes.size, MediaSniffer.HEAD_BYTES))
}
