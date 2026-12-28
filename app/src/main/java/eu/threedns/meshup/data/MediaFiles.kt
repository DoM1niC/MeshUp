package eu.threedns.meshup.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.files.PhotoEdit
import eu.threedns.meshup.files.withWhiteBackground
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.ByteArrayOutputStream
import java.io.File

class EncodedImage(val bytes: ByteArray, val width: Int, val height: Int)

/** Ablage und Aufbereitung von Bildern (Nachrichten und Profilbilder). */
class MediaFiles(private val context: Context) {
    private val mediaDir = File(context.filesDir, "media").apply { mkdirs() }
    private val avatarDir = File(context.filesDir, "avatars").apply { mkdirs() }
    private val bannerDir = File(context.filesDir, "banners").apply { mkdirs() }
    private val voiceDir = File(context.filesDir, "voice").apply { mkdirs() }

    /** Geteilte Kontakte und Termine (vCard bzw. iCalendar) – klein, gehen deshalb in jedes Backup mit. */
    private val cardDir = File(context.filesDir, "cards").apply { mkdirs() }

    /** Bilder eigener Emoji der Netze ([CustomEmojis]) – klein, nach Inhalt benannt, gehen in jedes Backup mit. */
    private val emojiDir = File(context.filesDir, CustomEmojis.DIR).apply { mkdirs() }

    // Eindeutige Namen: eine fremde Nachricht mit gleicher ID kann so keine Datei überschreiben.
    private fun unique(messageId: String) = "${safe(messageId)}-${Crypto.randomBytes(6).toHex()}"

    /** Inhalt von [uri] ganz im Speicher (etwa eine GIF-Datei für den Feed); null, wenn er größer als [max] oder nicht lesbar ist. */
    fun readBytes(uri: Uri, max: Long): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > max) return null
            }
            out.toByteArray()
        }
    }.getOrNull()

    fun saveThumbnail(messageId: String, bytes: ByteArray): String {
        val file = File(mediaDir, "${unique(messageId)}_thumb.jpg")
        file.writeBytes(bytes)
        return file.absolutePath
    }

    fun saveMessageImage(messageId: String, bytes: ByteArray): String {
        val file = File(mediaDir, "${unique(messageId)}.jpg")
        file.writeBytes(bytes)
        return file.absolutePath
    }

    fun saveLinkImage(messageId: String, bytes: ByteArray): String {
        val file = File(mediaDir, "${unique(messageId)}_link.jpg")
        file.writeBytes(bytes)
        return file.absolutePath
    }

    /** Dateiname enthält den Hash, damit Bild-Caches bei Änderungen neu laden. */
    fun saveAvatar(owner: String, bytes: ByteArray): Pair<String, String> {
        val hash = avatarHash(bytes)
        val file = File(avatarDir, "${safe(owner)}_${hash.take(12)}.jpg")
        // Erst schreiben, dann umbenennen: Wer gerade dekodiert, sieht nie eine halbe Datei. Und dasselbe Bild noch einmal
        // (gleicher Name, etwa nach einer verlorenen Datei neu geholt) bleibt durchgehend lesbar – bisher war es zwischen
        // Löschen und Schreiben kurz weg, und Anzeigen fielen auf die Initialen zurück.
        val tmp = File(avatarDir, file.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            file.writeBytes(bytes)
            tmp.delete()
        }
        avatarDir.listFiles { f -> f.name.startsWith("${safe(owner)}_") && f.name != file.name }?.forEach { it.delete() }
        _avatarStored.tryEmit(file.absolutePath)
        return file.absolutePath to hash
    }

    fun deleteAvatar(owner: String) {
        avatarDir.listFiles { f -> f.name.startsWith("${safe(owner)}_") }?.forEach { it.delete() }
    }

    fun saveBanner(owner: String, bytes: ByteArray): Pair<String, String> {
        val hash = avatarHash(bytes)
        bannerDir.listFiles { f -> f.name.startsWith("${safe(owner)}_") }?.forEach { it.delete() }
        val file = File(bannerDir, "${safe(owner)}_${hash.take(12)}.jpg")
        file.writeBytes(bytes)
        return file.absolutePath to hash
    }

    fun deleteBanner(owner: String) {
        bannerDir.listFiles { f -> f.name.startsWith("${safe(owner)}_") }?.forEach { it.delete() }
    }

    /** Eigener Chat-Hintergrund (zugeschnitten); ersetzt den bisherigen. */
    fun saveWallpaper(cropped: Bitmap): String {
        val dir = File(context.filesDir, "wallpaper").apply { mkdirs() }
        // Nur Dateien: Der Ordner wallpaper/chats gehört den Hintergründen einzelner Chats (ChatWallpapers).
        dir.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
        val scaled = if (cropped.height > 2400) Bitmap.createScaledBitmap(cropped, cropped.width * 2400 / cropped.height, 2400, true) else cropped
        val file = File(dir, "wallpaper_${System.currentTimeMillis()}.jpg")
        file.writeBytes(scaled.toJpeg(88))
        return file.absolutePath
    }

    /** Bild des Hintergrunds eines Chats ([name] aus ChatWallpaperEntity.image) löschen. */
    fun deleteChatWallpaper(name: String) {
        File(File(context.filesDir, ChatWallpapers.DIR), name).takeIf { it.name == name }?.delete()
    }

    /** Nur der eigene Hintergrund aus den Einstellungen – die Bilder einzelner Chats (wallpaper/chats, ChatWallpapers) bleiben. */
    fun deleteWallpaper() {
        File(context.filesDir, "wallpaper").listFiles()?.filter { it.isFile }?.forEach { it.delete() }
    }

    fun saveVoice(messageId: String, bytes: ByteArray): String {
        val file = File(voiceDir, "${unique(messageId)}.ogg")
        file.writeBytes(bytes)
        return file.absolutePath
    }

    /** Text der Sprachnachricht in der Datei [voicePath] (integrations.Transcripts); null = noch keiner. */
    fun transcript(voicePath: String): String? = runCatching { transcriptFile(voicePath).takeIf { it.isFile }?.readText() }.getOrNull()

    fun saveTranscript(voicePath: String, text: String) {
        transcriptFile(voicePath).apply { parentFile?.mkdirs() }.writeText(text)
    }

    private fun transcriptFile(voicePath: String) = File(File(context.filesDir, TRANSCRIPT_DIR), File(voicePath).name + TRANSCRIPT_SUFFIX)

    /** vCard ([contact]) bzw. iCalendar einer Karten-Nachricht (siehe cards.Cards) als Datei; liefert den Pfad. */
    fun saveCard(messageId: String, text: String, contact: Boolean): String {
        val file = File(cardDir, "${unique(messageId)}.${if (contact) "vcf" else "ics"}")
        file.writeText(text, Charsets.UTF_8)
        return file.absolutePath
    }

    /**
     * Paketdatei eines geteilten Sticker-Pakets (data.StickerPacks, MessageKind.STICKER_PACK) – das ganze Paket bzw. nur die
     * Vorschau, wenn es als P2P-Datei kam; liefert den Pfad.
     */
    fun saveStickerPack(messageId: String, bytes: ByteArray): String {
        val file = File(mediaDir, "${unique(messageId)}.${StickerPacks.EXTENSION}")
        file.writeBytes(bytes)
        return file.absolutePath
    }

    /**
     * Bild eines eigenen Emojis eines Netzes ([CustomEmojis]): einmal je Inhalt in filesDir/emoji („<SHA-256>.<endung>“).
     * Vorher geprüft, dass es sich dekodieren lässt (Maße höchstens [CustomEmojis.MAX_SIDE], ein kleines Probebild); liefert
     * Dateiname und Maße, null = unbrauchbar. Liegt es schon da, bekommt die Datei eine frische Zeit – der Aufräumer
     * (StorageJanitor) lässt so nichts liegen, worauf gerade ein neuer Verweis entsteht.
     */
    fun saveCustomEmoji(bytes: ByteArray, mime: String): CustomEmojis.Stored? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0 || maxOf(w, h) > CustomEmojis.MAX_SIDE) return null
        // Probe in klein: Nur der Kopf ließe sich auch bei kaputtem Inhalt lesen.
        var sample = 1
        while (maxOf(w, h) / (sample * 2) >= 32) sample *= 2
        val probe = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) }.getOrNull() ?: return null
        probe.recycle()
        val name = CustomEmojis.fileName(bytes, mime)
        val file = File(emojiDir, name)
        if (file.isFile && file.length() == bytes.size.toLong()) {
            file.setLastModified(System.currentTimeMillis())
        } else {
            // Erst schreiben, dann umbenennen: Wer gerade dekodiert, sieht nie eine halbe Datei.
            val tmp = File(emojiDir, "$name.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                tmp.delete()
                return null
            }
        }
        return CustomEmojis.Stored(name, w, h)
    }

    /** Datei eines gespeicherten Emoji-Bildes ([CustomEmojis.isFile]); null = kein gültiger Name bzw. nicht (mehr) da. */
    fun customEmojiFile(name: String?): File? = name?.takeIf { CustomEmojis.isFile(it) }?.let { File(emojiDir, it) }?.takeIf { it.isFile }

    /** Kleine Merkdatei im App-Speicher, etwa die vorgezogenen Endstände von Umfragen ([PendingPollCloses]). */
    fun stateFile(name: String): File = File(context.filesDir, name)

    /** Ziel für eine laufende Aufnahme. */
    fun newRecordingFile(): File = File(context.cacheDir, "recording_${System.currentTimeMillis()}.ogg")

    fun delete(path: String?) {
        if (path == null) return
        val file = File(path)
        // Nur eigene Dateien löschen.
        if (!file.canonicalPath.startsWith(context.filesDir.canonicalPath)) return
        file.delete()
        if (file.parentFile?.name == voiceDir.name) transcriptFile(path).delete()
    }

    fun read(path: String?): ByteArray? = path?.let { runCatching { File(it).readBytes() }.getOrNull() }

    /**
     * Bild für den Versand im Umschlag. Stufen: Niedrig 1280 px/~200 KB,
     * Mittel 1600 px/~350 KB, Hoch 2560 px/~400 KB. „Original" geht nicht hierüber, sondern als P2P-Datei.
     * [fits] prüft jeden Kandidaten gegen den fertigen Inhalt (Bildunterschrift, Album, Kodierung –
     * siehe PayloadBudget); passt er nicht, wird weiter verkleinert, bis er in einen Umschlag passt.
     *
     * [keepExif]: unbedenkliche Kameradaten übernehmen (siehe [SAFE_EXIF_TAGS]) — nie Standort,
     * Seriennummern oder Urheber. In anonymen Gruppen false.
     */
    fun encodeForMessage(
        uri: Uri,
        quality: MediaQuality = MediaQuality.MEDIUM,
        keepExif: Boolean = true,
        fits: (EncodedImage) -> Boolean = { true },
    ): EncodedImage {
        val (side, startQuality, limit) = when (quality) {
            MediaQuality.LOW -> Triple(1280, 72, MAX_IMAGE_LOW_BYTES)
            MediaQuality.HIGH -> Triple(2560, 90, MAX_IMAGE_HIGH_BYTES)
            else -> Triple(1600, 82, MAX_IMAGE_BYTES)
        }
        // Richtig gedreht (EXIF bzw. HEIF): Die Pixel stehen, das neue JPEG trägt höchstens die Orientierung „normal“.
        // Durchsichtiges (PNG, WebP) auf Weiß – im JPEG würde es schwarz.
        val bitmap = OrientedImages.decode(context, uri, side)?.withWhiteBackground() ?: error("Bild konnte nicht gelesen werden")
        var current = bitmap
        var currentSide = 0
        for ((maxSide, q) in imageSteps(side, startQuality)) {
            if (maxSide != currentSide) {
                current = bitmap.scaleDown(maxSide)
                currentSide = maxSide
            }
            val bytes = current.toJpeg(q)
            if (bytes.size > limit) continue
            val image = EncodedImage(if (keepExif) withSafeExif(bytes, uri) else bytes, current.width, current.height)
            if (fits(image)) return image
        }
        error("Bild passt auch verkleinert nicht in eine Nachricht")
    }

    /**
     * Fertig bearbeitetes Status-Bild (Text, Zeichnungen schon eingebrannt) als JPEG, ohne Kameradaten. Durchsichtiges
     * (PNG, WebP – auch vom Computer, DesktopApi „storyPost“) auf Weiß wie bei Chat-Fotos, sonst würde es schwarz; das
     * JPEG ist zugleich das Vorschaubild des Status.
     */
    fun encodeStory(edited: Bitmap): EncodedImage {
        val bitmap = edited.withWhiteBackground()
        var maxSide = 1600
        var current = bitmap.scaleDown(maxSide)
        var q = 85
        while (true) {
            val bytes = current.toJpeg(q)
            if (bytes.size <= MAX_IMAGE_BYTES || (q <= 50 && maxSide <= 800)) return EncodedImage(bytes, current.width, current.height)
            if (q > 62) {
                q -= 8
            } else {
                maxSide = (maxSide * 0.8).toInt()
                current = bitmap.scaleDown(maxSide)
                q = 75
            }
        }
    }

    /** Für den Zuschnitt-Editor: richtig gedreht, längste Seite höchstens 2048 px. */
    fun loadForCrop(uri: Uri): Bitmap? = OrientedImages.decode(context, uri, 2048)

    /**
     * Für den Status-Editor: wie [loadForCrop], Durchsichtiges schon auf Weiß – der Editor zeigt so, was gesendet wird
     * (sonst schwarze Flächen hinter einer PNG, im fertigen Status dann weiß).
     */
    fun loadForStory(uri: Uri): Bitmap? = loadForCrop(uri)?.withWhiteBackground()

    /**
     * Foto aus dem Sendedialog gedreht und zugeschnitten ([edit]) als neue Datei im Cache; liefert ihre Adresse (wie ein
     * Kamerafoto über den FileProvider). Gerechnet wird mit bis zu [EDIT_MAX_SIDE] px – „Original“ soll nicht an der
     * Vorschau des Editors hängen. Durchsichtiges bleibt PNG, sonst JPEG mit den unbedenklichen Kameradaten des Originals.
     * [name] = Name des Originals: Als „Original“ gesendet heißt die Datei wieder so (mit passender Endung).
     */
    fun saveEditedPhoto(uri: Uri, edit: PhotoEdit, name: String?): Uri {
        // Knapp mit Speicher (großes Foto, kleines Gerät): dann eben mit der Größe der Stufe „Hoch“.
        val edited = try {
            editedBitmap(uri, edit, EDIT_MAX_SIDE)
        } catch (e: OutOfMemoryError) {
            editedBitmap(uri, edit, EDIT_FALLBACK_SIDE)
        }
        val png = edited.hasAlpha()
        val bytes = if (png) {
            ByteArrayOutputStream().also { edited.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } else {
            withSafeExif(edited.toJpeg(EDIT_JPEG_QUALITY), uri)
        }
        val root = File(context.cacheDir, EDITED_DIR)
        // Ältere Bearbeitungen aufräumen: Was nicht gesendet wurde, braucht niemand mehr.
        val cutoff = System.currentTimeMillis() - EDITED_KEEP_MS
        root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
        // Eigener Ordner je Bearbeitung: So kann die Datei den Namen des Originals tragen.
        val dir = File(root, Crypto.randomBytes(8).toHex()).apply { mkdirs() }
        val base = name?.substringBeforeLast('.')?.let(::safeFileName)?.ifBlank { null } ?: "photo_${System.currentTimeMillis()}"
        val file = File(dir, "$base.${if (png) "png" else "jpg"}")
        file.writeBytes(bytes)
        return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }

    private fun editedBitmap(uri: Uri, edit: PhotoEdit, maxSide: Int): Bitmap {
        val source = OrientedImages.decode(context, uri, maxSide) ?: error("Bild konnte nicht gelesen werden")
        val box = edit.sourcePixels(source.width, source.height)
        val matrix = Matrix().apply { postRotate(edit.rotation.toFloat()) }
        return Bitmap.createBitmap(source, box.x, box.y, box.width, box.height, matrix, true)
    }

    /**
     * Kleines Vorschaubild eines Gruppenbilds (Datei [path]) für den Stand einer MeshUp-Community (CommunityGroupInfo.avatar):
     * mittig quadratisch, [GROUP_THUMB_SIZE] Pixel, JPEG bis [maxBytes]; null = kein Bild bzw. nicht lesbar oder zu groß.
     */
    fun groupThumb(path: String?, maxBytes: Int): ByteArray? {
        val bytes = read(path) ?: return null
        // Das Bild kommt von einem Gruppen-Admin bzw. Kontakt: klein dekodieren – eine winzige Datei kann riesige Maße haben.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val sample = thumbSample(bounds.outWidth, bounds.outHeight) ?: return null
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val source = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }.getOrNull() ?: return null
        val side = minOf(source.width, source.height)
        if (side <= 0) return null
        val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
        val small = Bitmap.createScaledBitmap(square, GROUP_THUMB_SIZE, GROUP_THUMB_SIZE, true)
        var quality = 80
        var out = small.toJpeg(quality)
        while (out.size > maxBytes && quality > 30) {
            quality -= 10
            out = small.toJpeg(quality)
        }
        return out.takeIf { it.size <= maxBytes }
    }

    /** Zugeschnittenes Profilbild (quadratisch) als JPEG. */
    fun encodeAvatar(cropped: Bitmap): ByteArray =
        encodeLimited(Bitmap.createScaledBitmap(cropped, AVATAR_SIZE, AVATAR_SIZE, true), MAX_AVATAR_BYTES)

    /** Zugeschnittenes Banner (3:1) als JPEG. */
    fun encodeBanner(cropped: Bitmap): ByteArray =
        encodeLimited(Bitmap.createScaledBitmap(cropped, BANNER_WIDTH, BANNER_WIDTH / 3, true), MAX_BANNER_BYTES)

    private fun encodeLimited(bitmap: Bitmap, maxBytes: Int): ByteArray {
        var quality = 88
        var bytes = bitmap.toJpeg(quality)
        while (bytes.size > maxBytes && quality > 40) {
            quality -= 8
            bytes = bitmap.toJpeg(quality)
        }
        return bytes
    }

    /** Kopiert die erlaubten EXIF-Angaben aus [source] in das neu kodierte JPEG. */
    private fun withSafeExif(jpeg: ByteArray, source: Uri): ByteArray {
        val src = runCatching { context.contentResolver.openInputStream(source)?.use { ExifInterface(it) } }.getOrNull() ?: return jpeg
        val values = SAFE_EXIF_TAGS.mapNotNull { tag -> src.getAttribute(tag)?.takeIf { it.isNotBlank() }?.let { tag to it } }
        return writeExif(jpeg, values, context.cacheDir)
    }

    private fun Bitmap.scaleDown(maxSide: Int): Bitmap {
        val longest = maxOf(width, height)
        if (longest <= maxSide) return this
        val f = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(this, (width * f).toInt().coerceAtLeast(1), (height * f).toInt().coerceAtLeast(1), true)
    }

    private fun Bitmap.toJpeg(quality: Int): ByteArray =
        ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    private fun safe(name: String) = name.filter { it.isLetterOrDigit() || it == '-' }.take(80)

    private fun safeFileName(name: String) = name.filter { it.isLetterOrDigit() || it in "-_ ." }.trim().take(80)

    companion object {
        /** Texte zu Sprachnachrichten: „<Name der Tondatei>.txt“. Eigener Ordner, damit ihn Backup, Umzug und Speicheranzeige nicht mitnehmen. */
        const val TRANSCRIPT_DIR = "transcripts"
        const val TRANSCRIPT_SUFFIX = ".txt"

        private val _avatarStored = MutableSharedFlow<String>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        /**
         * Pfad eines eben gespeicherten Profil- bzw. Gruppenbilds. Anzeigen, die es vergeblich laden wollten (Datei noch nicht
         * da bzw. verloren und unter demselben Namen neu geholt), versuchen es damit erneut – der Pfad selbst ändert sich dann
         * nicht, sonst stünden dort bis zum nächsten Öffnen die Initialen ([eu.threedns.meshup.ui.components.Avatar]).
         */
        val avatarStored: SharedFlow<String> = _avatarStored.asSharedFlow()

        const val MAX_IMAGE_LOW_BYTES = 200 * 1024
        const val MAX_IMAGE_BYTES = 350 * 1024

        /** Mehr passt samt Kodierung (fast das Doppelte, siehe PayloadBudget) nicht sicher in einen Umschlag. */
        const val MAX_IMAGE_HIGH_BYTES = 400 * 1024

        /** Kleinste Stufe beim Verkleinern (lange Seite in Pixeln). */
        const val MIN_IMAGE_SIDE = 320

        /**
         * Stufen beim Verkleinern eines Fotos, von der besten zur kleinsten (lange Seite, JPEG-Qualität): erst die
         * Qualität in Schritten von 8 senken, solange sie über 62 liegt, dann die lange Seite um ein Fünftel kürzen
         * und mit etwas weniger als der Startqualität weitermachen – bis hinunter zu [MIN_IMAGE_SIDE].
         */
        fun imageSteps(side: Int, startQuality: Int): Sequence<Pair<Int, Int>> = sequence {
            var maxSide = side
            var q = startQuality
            while (true) {
                yield(maxSide to q)
                if (q > 62) {
                    q -= 8
                } else {
                    if (maxSide <= MIN_IMAGE_SIDE) break
                    maxSide = maxOf(MIN_IMAGE_SIDE, (maxSide * 0.8).toInt())
                    q = startQuality - 10
                }
            }
        }

        /** Gedrehte und zugeschnittene Fotos aus dem Sendedialog (cacheDir; im FileProvider freigegeben). */
        const val EDITED_DIR = "edited"
        const val EDIT_MAX_SIDE = 4096
        const val EDIT_FALLBACK_SIDE = 2560
        const val EDIT_JPEG_QUALITY = 95
        const val EDITED_KEEP_MS = 3 * 24 * 60 * 60 * 1000L

        const val MAX_AVATAR_BYTES = 56 * 1024
        const val AVATAR_SIZE = 384

        /** Seite der Vorschaubilder von Gruppen im Stand einer MeshUp-Community ([groupThumb]). */
        const val GROUP_THUMB_SIZE = 96
        const val MAX_BANNER_BYTES = 120 * 1024
        const val BANNER_WIDTH = 1200
        const val MAX_VOICE_BYTES = 680 * 1024

        /** So viele Pixel dekodiert [groupThumb] höchstens (16 MB) – nur extrem schmale Bilder liegen nach dem Verkleinern darüber. */
        private const val MAX_THUMB_PIXELS = 4L * 1024 * 1024

        /**
         * inSampleSize für [groupThumb]: Die kürzere Seite bleibt mindestens [GROUP_THUMB_SIZE]; null = kein lesbares Bild bzw. auch
         * verkleinert zu groß für den Speicher.
         */
        internal fun thumbSample(width: Int, height: Int): Int? {
            if (width <= 0 || height <= 0) return null
            var sample = 1
            while (minOf(width, height) / (sample * 2) >= GROUP_THUMB_SIZE) sample *= 2
            return sample.takeIf { (width / it).toLong() * (height / it) <= MAX_THUMB_PIXELS }
        }

        fun avatarHash(bytes: ByteArray): String = Crypto.sha256(bytes).copyOf(16).toHex()

        /**
         * Schreibt [values] (EXIF-Tag → Wert) in ein frisch kodiertes [jpeg]; ohne Werte bleibt es ganz ohne EXIF.
         * Die Orientierung steht dabei immer auf „normal“: Die Pixel sind schon gedreht – ExifInterface trüge sonst
         * „0“ (undefiniert) ein, und eine übernommene Drehung drehte das Bild bei jedem Betrachter noch einmal.
         * [dir] = Ort für die Zwischendatei. Scheitert das Schreiben, kommt [jpeg] unverändert zurück.
         */
        fun writeExif(jpeg: ByteArray, values: List<Pair<String, String>>, dir: File): ByteArray {
            if (values.isEmpty()) return jpeg
            val tmp = File.createTempFile("exif", ".jpg", dir)
            return try {
                tmp.writeBytes(jpeg)
                ExifInterface(tmp).apply {
                    values.forEach { (tag, value) -> setAttribute(tag, value) }
                    setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                    saveAttributes()
                }
                tmp.readBytes()
            } catch (e: Exception) {
                jpeg
            } finally {
                tmp.delete()
            }
        }

        /** Kameradaten, die mit komprimierten Fotos mitgehen dürfen — ohne Standort und Kennungen. */
        val SAFE_EXIF_TAGS = listOf(
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_LENS_MAKE,
            ExifInterface.TAG_LENS_MODEL,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
            ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
            ExifInterface.TAG_EXPOSURE_PROGRAM,
            ExifInterface.TAG_METERING_MODE,
            ExifInterface.TAG_FLASH,
            ExifInterface.TAG_WHITE_BALANCE,
        )
    }
}
