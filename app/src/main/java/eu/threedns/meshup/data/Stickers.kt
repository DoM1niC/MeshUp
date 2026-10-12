package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.files.GifMedia
import eu.threedns.meshup.files.MediaSniffer
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.StickerInfo
import kotlinx.serialization.json.Json

/**
 * Sticker – Regeln ohne Android (prüfbar in Unit-Tests). Ein Sticker ist ein Bild ohne Blase: WebP 512×512 mit Transparenz,
 * statisch höchstens [MAX_STATIC_BYTES], animiert höchstens [MAX_ANIMATED_BYTES] (die Grenzen von WhatsApp), aus Netzen auch
 * Lottie (Telegram, WhatsApp). Im Protokoll reist er wie ein Foto (Payload.Message.image) bzw. als Datei-Angebot, mit
 * [StickerInfo] daneben; in der Datenbank steht diese Angabe als JSON an der Nachricht (MessageEntity.sticker), die Art bleibt
 * IMAGE bzw. FILE – so laufen Weiterleiten, Abgleich der eigenen Geräte, Backups und ältere Computer wie bei Fotos.
 *
 * Die ID eines Stickers ist die SHA-256 seines Mediums (Hex); Favoriten und Pakete (StickerStore) hängen an ihr – derselbe
 * Sticker aus zwei Chats ist einer.
 */
object Stickers {
    /** Kantenlänge eines Stickers in Pixeln. */
    const val SIDE = 512

    /** Statischer Sticker höchstens (WebP), so erzeugt die App ihre eigenen. */
    const val MAX_STATIC_BYTES = 100 * 1024

    /** Animierter Sticker höchstens (WebP). */
    const val MAX_ANIMATED_BYTES = 500 * 1024

    /** Beim Empfang etwas großzügiger: Netze halten sich nicht immer an die Grenzen. */
    const val MAX_RECEIVED_IMAGE_BYTES = 1024 * 1024

    /** Lottie-JSON (entpackt) höchstens. */
    const val MAX_LOTTIE_BYTES = 2 * 1024 * 1024

    const val MIME_WEBP = "image/webp"
    const val MIME_PNG = "image/png"
    const val MIME_LOTTIE = "application/x-lottie+json"

    /** Emoji(s) eines Stickers höchstens (Zeichen) – genug für wenige Emojis samt Verbindern. */
    const val MAX_EMOJI = 24

    /** Namen von Paketen und Erstellern höchstens. */
    const val MAX_NAME = 128
    const val MAX_PACK_ID = 128

    /** Höchstens so viele Sticker in einem Paket (wie bei WhatsApp 30, etwas Luft für Netze). */
    const val MAX_PER_PACK = 120

    private val ID = Regex("[0-9a-f]{64}")
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    fun idOf(bytes: ByteArray): String = Crypto.sha256(bytes).toHex()

    fun isId(id: String?): Boolean = id != null && ID.matches(id)

    /** WebP-Kopf (RIFF…WEBP)? */
    fun isWebp(head: ByteArray): Boolean = MediaSniffer.imageMime(head) == MIME_WEBP

    /** Animiertes WebP (VP8X mit Animations-Bit) – an den ersten 21 Bytes. */
    fun isAnimatedWebp(head: ByteArray): Boolean = isWebp(head) && GifMedia.looksAnimated(head)

    /** Bildformat, das als Sticker taugt (WebP, PNG; JPEG nur als Notlösung aus Netzen); null = keins. */
    fun imageMime(head: ByteArray): String? = MediaSniffer.imageMime(head)?.takeIf { it == MIME_WEBP || it == MIME_PNG || it == "image/jpeg" || it == "image/gif" }

    /** Sieht [bytes] nach Lottie aus (JSON-Objekt mit Version „v“ und Ebenen „layers“)? Nur grob – gerendert wird später. */
    fun looksLikeLottie(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.UTF_8).trimStart()
        return head.startsWith("{") && head.contains("\"v\"") && (head.contains("\"layers\"") || bytes.size > 4096)
    }

    /**
     * Angaben eines empfangenen Stickers prüfen und säubern: nur mit Medium – Bild im Umschlag ([image]) bzw. Datei-Angebot
     * ([offer]) mit passendem Typ und Größe. Die ID wird aus den Bytes nachgerechnet (dem Absender wird sie nicht geglaubt);
     * beim Angebot bleibt sie offen, bis die Datei da ist. null = kein (brauchbarer) Sticker – dann bleibt es ein Foto bzw.
     * eine Datei, wie bei älteren Versionen.
     */
    fun accept(info: StickerInfo?, image: ByteArray?, offer: FileOffer?): StickerInfo? {
        info ?: return null
        val clean = clean(info)
        return when {
            image != null -> {
                val head = image.copyOf(minOf(image.size, MediaSniffer.HEAD_BYTES))
                if (image.size > MAX_RECEIVED_IMAGE_BYTES || imageMime(head) == null) return null
                // Animiert laut Kopf (animiertes WebP bzw. GIF) – nicht laut Absender.
                clean.copy(id = idOf(image), lottie = false, animated = GifMedia.looksAnimated(head))
            }
            offer != null -> {
                val mime = offer.mime.substringBefore(';').trim().lowercase()
                when {
                    mime == MIME_LOTTIE || clean.lottie && mime.endsWith("json") ->
                        if (offer.size <= MAX_LOTTIE_BYTES) clean.copy(id = null, lottie = true, animated = true) else null
                    mime.startsWith("image/") && offer.size <= MAX_RECEIVED_IMAGE_BYTES -> clean.copy(id = null, lottie = false)
                    else -> null
                }
            }
            else -> null
        }
    }

    /** Texte gekürzt, Leeres weg, ID nur in gültiger Form – für Angaben, deren Medium schon geprüft ist (Abgleich eigener Geräte). */
    fun clean(info: StickerInfo): StickerInfo = info.copy(
        id = info.id?.lowercase()?.takeIf { isId(it) },
        emoji = clip(info.emoji, MAX_EMOJI),
        packId = clip(info.packId, MAX_PACK_ID),
        packName = clip(info.packName, MAX_NAME),
        publisher = clip(info.publisher, MAX_NAME),
        label = clip(info.label, MAX_NAME),
    )

    /** Gekürzt auf [max] Zeichen, ohne ein Zeichenpaar (Emoji) zu zerschneiden; leer = null. */
    internal fun clip(s: String?, max: Int): String? {
        val t = s?.trim() ?: return null
        val cut = if (t.length > max && Character.isHighSurrogate(t[max - 1])) t.take(max - 1) else t.take(max)
        return cut.takeIf { it.isNotEmpty() }
    }

    /** Für die Spalte MessageEntity.sticker. */
    fun encode(info: StickerInfo): String = json.encodeToString(StickerInfo.serializer(), info)

    fun decode(text: String?): StickerInfo? = text?.let { runCatching { json.decodeFromString(StickerInfo.serializer(), it) }.getOrNull() }

    /** Zeile für Chatliste, Benachrichtigung und Zitat: „😀 Sticker“ bzw. „Sticker“. */
    fun label(info: StickerInfo?, word: String): String = info?.emoji?.let { "${firstEmoji(it)} $word" } ?: word

    /** Erstes Emoji einer Folge (samt Verbindern und Varianten) – für die kurze Zeile. */
    fun firstEmoji(s: String): String {
        val trimmed = s.trim()
        if (trimmed.isEmpty()) return trimmed
        val it = java.text.BreakIterator.getCharacterInstance()
        it.setText(trimmed)
        val end = it.next()
        return if (end == java.text.BreakIterator.DONE) trimmed else trimmed.substring(0, end)
    }

    /**
     * Emojis eines Stickers einzeln (für die Suche „Sticker zu 😀“): Graphem für Graphem, ohne Leerraum und Text. Netze schicken
     * mehrere ohne Trenner („😀😃“), eigene haben meist eins.
     */
    fun emojis(s: String?): List<String> {
        val text = s?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val it = java.text.BreakIterator.getCharacterInstance()
        it.setText(text)
        var start = it.first()
        var end = it.next()
        while (end != java.text.BreakIterator.DONE) {
            val g = text.substring(start, end)
            if (g.isNotBlank() && g.codePointAt(0) > 0x2000) out += g
            start = end
            end = it.next()
        }
        return out.distinct()
    }

    /** Passt der Sticker zur Suche [query] (ein Emoji bzw. Text)? Ohne Emoji-Varianten (U+FE0F) verglichen. */
    fun matches(emoji: String?, query: String): Boolean {
        val q = query.trim().replace("️", "")
        if (q.isEmpty()) return true
        val own = emoji.orEmpty().replace("️", "")
        return own.contains(q)
    }
}
