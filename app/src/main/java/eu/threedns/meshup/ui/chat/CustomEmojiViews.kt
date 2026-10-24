package eu.threedns.meshup.ui.chat

import android.graphics.ImageDecoder
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import eu.threedns.meshup.data.CustomEmojis
import eu.threedns.meshup.data.db.ReactionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Eigene Emoji der Netze (Steam-Emoticons, Discord-/Matrix-Emoji – Regeln in data/CustomEmojis.kt) in der App: als Bild in
 * Zeilenhöhe im Text ([rememberCustomEmojiContent] und [EmojiMark] für [formatted]), groß wie Emoji-only (BigEmoji) und in
 * Reaktionen ([ReactionGlyphs]). Fehlt ein Bild oder lässt es sich nicht lesen, steht wieder der Kurzname „:name:“ da.
 */

/** So hoch wie die Zeile: 1,25 × Schriftgröße (in em – wächst mit der Schrift, auch groß wie Emoji-only). */
internal const val CUSTOM_EMOJI_EM = 1.25f

/**
 * Kennung der Inline-Inhalte im Text – genau die, die Compose für appendInlineContent setzt (dort nur intern). Aus Compose
 * selbst gelesen: Die Bilder liegen über dem schon vorhandenen Kurznamen im Text, statt ihn neu anzuhängen (Formatierung,
 * Links und Erwähnungen behalten so ihre Lage).
 */
internal val INLINE_CONTENT_TAG: String by lazy {
    buildAnnotatedString { appendInlineContent("x", "x") }.getStringAnnotations(0, 1).first().tag
}

/** Inline-Kennung eines Bildes – je Datei: gleiche Bilder teilen sich einen Platz-Typ. */
internal fun customEmojiId(file: String): String = "ce:$file"

/** Eigenes Emoji für [formatted]: Bereich [start, end) im Rohtext (samt Markierungen) und [id] im Inline-Inhalt. */
@Immutable
class EmojiMark(val start: Int, val end: Int, val id: String)

/** Bereiche zu Markierungen für [formatted]. */
fun List<CustomEmojis.Span>.emojiMarks(): List<EmojiMark> = map { EmojiMark(it.start, it.end, customEmojiId(it.file)) }

/**
 * Text, der nur aus eigenen Emoji (und gewöhnlichen) besteht, für die große Anzeige: ohne Leerraum außen, die Bilder darüber.
 * [spans] im Rohtext [text].
 */
fun emojiOnlyText(text: String, spans: List<CustomEmojis.Span>): AnnotatedString {
    val lead = text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
    val trimmed = text.trim()
    return buildAnnotatedString {
        append(trimmed)
        for (s in spans) {
            val start = s.start - lead
            if (start >= 0 && start + s.length <= trimmed.length) addStringAnnotation(INLINE_CONTENT_TAG, customEmojiId(s.file), start, start + s.length)
        }
    }
}

/**
 * Bilder, die sich nicht laden ließen (Datei fehlt, etwa nach dem Koppeln ohne sie, oder ist kaputt): Wer [usable] liest, setzt
 * sich neu zusammen und zeigt dort wieder den Kurznamen.
 */
internal object CustomEmojiFailures {
    private val failed = mutableStateMapOf<String, Boolean>()

    fun mark(file: String) {
        failed[file] = true
    }

    fun failed(file: String): Boolean = failed[file] == true

    /** Nur die Bereiche, deren Bild sich (bisher) laden ließ. */
    fun usable(spans: List<CustomEmojis.Span>): List<CustomEmojis.Span> =
        if (spans.isEmpty() || failed.isEmpty()) spans else spans.filter { failed[it.file] != true }
}

/**
 * Inline-Inhalte zu [spans]: je Bild ein Platz in Zeilenhöhe ([CUSTOM_EMOJI_EM] em hoch, Seitenverhältnis wie das Bild), darin
 * das Bild – ohne eigene Beschreibung, TalkBack liest den Kurznamen aus dem Text. [fontSize] = Schriftgröße des Texts (damit
 * das Bild passend groß dekodiert wird).
 */
@Composable
fun rememberCustomEmojiContent(spans: List<CustomEmojis.Span>, fontSize: TextUnit): Map<String, InlineTextContent> {
    val px = with(LocalDensity.current) { (fontSize.toPx() * CUSTOM_EMOJI_EM).roundToInt() }
    return remember(spans, px) {
        if (spans.isEmpty()) {
            emptyMap()
        } else {
            spans.distinctBy { it.file }.associate { s ->
                val placeholder = Placeholder((CUSTOM_EMOJI_EM * s.ratio).em, CUSTOM_EMOJI_EM.em, PlaceholderVerticalAlign.TextCenter)
                customEmojiId(s.file) to InlineTextContent(placeholder) { CustomEmojiImage(s.file, s.animated, null, px, Modifier.fillMaxSize()) }
            }
        }
    }
}

/**
 * Bild eines eigenen Emojis aus filesDir/emoji, auf etwa [px] verkleinert. Animiert ([animated], GIF bzw. WebP) läuft es wie GIFs
 * im Chat nur mit „GIFs automatisch abspielen“; APNG bleibt ein Standbild. Bis es geladen ist, bleibt der Platz leer; scheitert
 * es, merkt [CustomEmojiFailures] es sich (dort steht dann der Kurzname).
 */
@Composable
fun CustomEmojiImage(file: String, animated: Boolean, contentDescription: String?, px: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val path = remember(file) { File(File(context.filesDir, CustomEmojis.DIR), file) }
    val side = CustomEmojiBitmaps.side(px)
    val animation = if (animated && CustomEmojis.canAnimate(file) && rememberGifAutoplay()) rememberAnimatedImage(path, side) else null
    if (animation != null) {
        GifImage(animation, playing = true, modifier = modifier, contentScale = ContentScale.Fit)
        return
    }
    val bitmap by produceState(CustomEmojiBitmaps.peek(file, side), file, side) {
        if (value != null) return@produceState
        val loaded = withContext(Dispatchers.IO) { CustomEmojiBitmaps.load(path, file, side) }
        if (loaded == null) CustomEmojiFailures.mark(file) else value = loaded
    }
    val b = bitmap
    if (b != null) Image(b, contentDescription, modifier, contentScale = ContentScale.Fit) else Box(modifier)
}

/**
 * Dekodierte Bilder eigener Emoji: klein gehalten – je Datei und Größenstufe einmal, höchstens [MAX_BYTES] zusammen (das
 * zuletzt Gezeigte bleibt).
 */
internal object CustomEmojiBitmaps {
    private const val MAX_BYTES = 6 * 1024 * 1024

    private val cache = object : LruCache<String, ImageBitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap) = (value.width * value.height * 4).coerceAtLeast(1)
    }

    /** Größenstufe zu [px]: die nächste Zweierpotenz, 32 bis 256 – wenige Fassungen je Bild. */
    fun side(px: Int): Int {
        var s = 32
        while (s < px && s < 256) s *= 2
        return s
    }

    fun peek(file: String, side: Int): ImageBitmap? = cache.get("$file@$side")

    /** Erstes Bild aus [path] (bei GIF, WebP und APNG das erste), längste Seite höchstens [side]. Nicht im Hauptthread. */
    fun load(path: File, file: String, side: Int): ImageBitmap? {
        if (!CustomEmojis.isFile(file) || !path.isFile) return null
        val bitmap = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(path)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = max(info.size.width, info.size.height)
                if (longest > side) {
                    val scale = side.toFloat() / longest
                    decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1), (info.size.height * scale).roundToInt().coerceAtLeast(1))
                }
            }
        }.getOrNull() ?: return null
        val image = bitmap.asImageBitmap()
        cache.put("$file@$side", image)
        return image
    }
}

/**
 * Eine Reaktion: eigenes Emoji eines Netzes als Bild ([image], Datei in filesDir/emoji; TalkBack liest den Kurznamen [emoji]),
 * sonst das Emoji als Text in [fontSize].
 */
@Composable
internal fun ReactionGlyph(emoji: String, image: String?, fontSize: TextUnit) {
    if (image != null && CustomEmojis.isFile(image) && !CustomEmojiFailures.failed(image)) {
        val density = LocalDensity.current
        val dp = with(density) { (fontSize.toPx() * CUSTOM_EMOJI_EM).toDp() }
        val px = with(density) { dp.roundToPx() }
        CustomEmojiImage(image, animated = false, contentDescription = emoji, px = px, modifier = Modifier.size(dp))
    } else {
        Text(emoji, fontSize = fontSize)
    }
}

/**
 * Bis zu [max] verschiedene Reaktionen, die häufigsten zuerst (wie bisher als Text „👍❤️“); eigene Emoji der Netze als Bild.
 * Für eine Zeile (Row).
 */
@Composable
internal fun ReactionGlyphs(reactions: List<ReactionEntity>, fontSize: TextUnit, max: Int = 3) {
    val top = remember(reactions, max) {
        reactions.groupBy { it.emoji }.entries.sortedByDescending { it.value.size }.take(max)
            .map { (emoji, list) -> emoji to list.firstNotNullOfOrNull { r -> r.emojiImage?.takeIf { CustomEmojis.isFile(it) } } }
    }
    if (top.none { it.second != null }) {
        Text(top.joinToString("") { it.first }, fontSize = fontSize)
        return
    }
    for ((emoji, image) in top) ReactionGlyph(emoji, image, fontSize)
}
