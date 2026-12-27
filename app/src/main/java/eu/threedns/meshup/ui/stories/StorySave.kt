package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Name, Typ und Bildgröße beim Speichern eines Status – ohne Android, für Tests. */
object StorySaveNames {
    /** Textstatus als Bild: Hochformat wie ein Handy-Bildschirm. */
    const val TEXT_WIDTH = 1080
    const val TEXT_HEIGHT = 1920

    /** „MeshUp_Status_20261004_101500.jpg“ – wie Fotos aus Chats („MeshUp_…“), mit der Zeit des Status. */
    fun fileName(sentAt: Long, extension: String, zone: TimeZone = TimeZone.getDefault()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).apply { timeZone = zone }.format(Date(sentAt))
        return "MeshUp_Status_$stamp.$extension"
    }

    /** Typ der gespeicherten Datei: der der Datei, wenn er zur Art passt, sonst JPEG bzw. MP4; Textstatus als PNG. */
    fun mime(kind: Int, fileMime: String?): String = when (kind) {
        StoryKind.TEXT -> "image/png"
        StoryKind.VIDEO -> fileMime?.lowercase()?.takeIf { it.startsWith("video/") } ?: "video/mp4"
        else -> fileMime?.lowercase()?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
    }

    fun extension(mime: String): String = when (mime.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/heic", "image/heif" -> "heic"
        "video/webm" -> "webm"
        "video/quicktime" -> "mov"
        "video/3gpp" -> "3gp"
        "video/x-matroska" -> "mkv"
        else -> if (mime.startsWith("video/")) "mp4" else "jpg"
    }

    /**
     * Dichte fürs Bild eines Textstatus: Es entsteht so, wie es auf einem Handy mit [widthDp] Breite aussieht (gleicher
     * Umbruch, gleiche Größe im Verhältnis), nur mit [TEXT_WIDTH] Pixeln. Ungewöhnliche Breiten (Tablet, Querformat)
     * auf die eines Handys begrenzt.
     */
    fun textDensity(widthDp: Float): Float = TEXT_WIDTH / widthDp.coerceIn(320f, 480f)
}

/**
 * Status in der Galerie ablegen – eigene, von Kontakten und (P6) aus einem anderen Netz: Fotos unter „Pictures/MeshUp“,
 * Videos unter „Movies/MeshUp“ (über [MediaExport] wie Medien aus Chats, ohne Speicherberechtigung), Textstatus als Bild.
 * Der Verfasser erfährt davon nichts – es geht nichts hinaus.
 */
class StorySaver(private val transfers: FileTransfers, private val export: MediaExport, private val waitMs: Long = WAIT_MS) {
    sealed interface Result {
        /** Gespeichert in [folder] (z. B. „Pictures/MeshUp“). */
        data class Saved(val folder: String) : Result

        /** Das Video bzw. Foto kam nicht rechtzeitig an (Status auf Abruf, Absender nicht erreichbar). */
        data object NotLoaded : Result

        data object Failed : Result
    }

    /**
     * [textImage]: der Textstatus als Bild ([renderTextStory]). Ist ein Video bzw. Foto noch nicht ganz da (etwa ein Status aus
     * dem Netz „auf Abruf“), wird es jetzt geladen und gespeichert, sobald es da ist – [onWaiting] sagt Bescheid.
     */
    suspend fun save(story: StoryEntity, textImage: Bitmap?, onWaiting: suspend () -> Unit): Result = withContext(Dispatchers.IO) {
        val fileId = story.fileId
        val folder = when {
            story.kind == StoryKind.TEXT -> textImage?.let { image ->
                val mime = StorySaveNames.mime(StoryKind.TEXT, null)
                export.save(StorySaveNames.fileName(story.sentAt, StorySaveNames.extension(mime)), mime, story.sentAt) { out ->
                    if (!image.compress(Bitmap.CompressFormat.PNG, 100, out)) throw java.io.IOException("PNG")
                }
            }
            fileId != null -> {
                if (transfers.size(fileId) <= 0) return@withContext Result.Failed
                if (!transfers.isComplete(fileId)) {
                    transfers.startDownload(fileId)
                    onWaiting()
                    if (!awaitComplete(fileId)) return@withContext Result.NotLoaded
                }
                val mime = StorySaveNames.mime(story.kind, transfers.mime(fileId))
                export.save(StorySaveNames.fileName(story.sentAt, StorySaveNames.extension(mime)), mime, story.sentAt) { out ->
                    transfers.export(fileId, out)
                }
            }
            story.kind == StoryKind.IMAGE -> story.mediaPath?.let { path ->
                val mime = StorySaveNames.mime(StoryKind.IMAGE, null)
                export.save(StorySaveNames.fileName(story.sentAt, StorySaveNames.extension(mime)), mime, story.sentAt) { out ->
                    File(path).inputStream().use { it.copyTo(out) }
                }
            }
            else -> null
        }
        folder?.let { Result.Saved(it) } ?: Result.Failed
    }

    private suspend fun awaitComplete(fileId: String): Boolean = withTimeoutOrNull(waitMs) {
        while (!transfers.isComplete(fileId)) delay(POLL_MS)
        true
    } ?: false

    private companion object {
        /** So lange wartet das Speichern auf ein Video, das erst noch kommt. */
        const val WAIT_MS = 5 * 60_000L
        const val POLL_MS = 500L
    }
}

/**
 * Textstatus als Bild zum Speichern ([StorySaveNames.TEXT_WIDTH] × [StorySaveNames.TEXT_HEIGHT]): Hintergrund, Schrift,
 * Größe und Umbruch wie im Betrachter ([TextStoryContent]) – gemessen wie auf einem Handy mit [widthDp] Breite und der
 * Schriftgröße [fontScale] aus den Einstellungen, nur in höherer Auflösung. [text]: formatiert (ui.chat.previewText).
 * [footer]: Bild unter dem Text (Musikkarte), mit ihm zusammen mittig; ohne Text steht es allein in der Mitte.
 */
fun renderTextStory(
    text: AnnotatedString,
    background: Int,
    font: Int,
    scale: Float,
    resolver: FontFamily.Resolver,
    widthDp: Float,
    fontScale: Float,
    footer: Bitmap? = null,
): Bitmap {
    val width = StorySaveNames.TEXT_WIDTH
    val height = StorySaveNames.TEXT_HEIGHT
    val density = Density(StorySaveNames.textDensity(widthDp), fontScale)
    val measurer = TextMeasurer(resolver, density, LayoutDirection.Ltr, 0)
    val padH = with(density) { TextStoryLayout.PADDING_H.roundToPx() }
    val padV = with(density) { TextStoryLayout.RESERVED_V.roundToPx() }
    val maxWidth = width - 2 * padH
    val plain = text.text
    val gap = if (footer != null && plain.isNotEmpty()) FOOTER_GAP else 0
    val shown = TextStoryLayout.fit(measurer, plain, font, scale, maxWidth, height - 2 * padV - gap - (footer?.height ?: 0))
    // Schrift wie im Betrachter: auf hellem Grund dunkel.
    val style = TextStoryLayout.style(plain, font, shown, Color(StoryContrast.textColor(background)))
    val layout = measurer.measure(text, style, constraints = Constraints(maxWidth = maxWidth))
    val image = ImageBitmap(width, height)
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(image), Size(width.toFloat(), height.toFloat())) {
        // Wie im Betrachter: die Farbe auf Schwarz (ältere Status ohne Farbe bleiben schwarz statt durchsichtig).
        drawRect(Color.Black)
        drawRect(Color(background))
        val textHeight = if (plain.isEmpty()) 0 else layout.size.height
        val top = (height - textHeight - gap - (footer?.height ?: 0)) / 2f
        if (plain.isNotEmpty()) drawText(layout, topLeft = Offset((width - layout.size.width) / 2f, top))
        footer?.let { drawImage(it.asImageBitmap(), Offset((width - it.width) / 2f, top + textHeight + gap)) }
    }
    return image.asAndroidBitmap()
}

/** Abstand zwischen Text und [renderTextStory]-Fußbild (Pixel). */
private const val FOOTER_GAP = 72
