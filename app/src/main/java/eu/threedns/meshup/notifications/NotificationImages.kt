package eu.threedns.meshup.notifications

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import eu.threedns.meshup.files.OrientedImages
import java.io.File

/**
 * Fotos in Chat-Benachrichtigungen (wie bei WhatsApp: aufgeklappt groß unter dem Namen). Android liest das Bild über eine
 * content://-Adresse, die Systemoberfläche bekommt das Leserecht mit der Benachrichtigung (MessagingStyle-Daten). Statt
 * der Originaldatei geht eine verkleinerte, richtig gedrehte Kopie hinaus – im Cache unter notify/ (res/xml/file_paths.xml),
 * je Nachricht und Quelle einmal angelegt: Kommt später das ganze Foto statt seiner Vorschau, ergibt das eine neue Datei.
 * Kopien, die älter als ein paar Tage sind, räumt jedes neue Bild weg.
 */
object NotificationImages {
    /** Ein Bild für die Benachrichtigung: Adresse und Typ (JPEG, mit Transparenz PNG). */
    data class Image(val uri: Uri, val mime: String)

    private const val TAG = "NotificationImages"
    private const val DIR = "notify"

    /** Lange Seite höchstens so groß – mehr zeigt keine Benachrichtigung, und Android lädt es beim Aufklappen. */
    const val MAX_SIDE = 1080
    private const val KEEP_MS = 3 * 24 * 3600_000L

    /** Dateiname der Kopie: Nachricht und Quelle (Pfad und Größe) – nur Buchstaben, Ziffern und Bindestrich. */
    fun fileName(messageId: String, source: String, length: Long, png: Boolean): String {
        val stem = messageId.filter { it.isLetterOrDigit() || it == '-' }.take(64).ifEmpty { "m" }
        val tag = Integer.toHexString("$source|$length".hashCode())
        return "${stem}_$tag.${if (png) "png" else "jpg"}"
    }

    /** Kopie von [source] für die Nachricht [messageId]; null, wenn es kein lesbares Bild ist. Nicht im Hauptthread. */
    fun prepare(context: Context, messageId: String, source: File): Image? = runCatching {
        if (!source.isFile || source.length() == 0L) return null
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        // Schon da (gleiche Nachricht, gleiche Quelle) – egal ob als JPEG oder PNG.
        val existing = listOf(false, true).map { File(dir, fileName(messageId, source.absolutePath, source.length(), it)) }.firstOrNull { it.isFile && it.length() > 0 }
        val out = existing ?: run {
            val bitmap = OrientedImages.decode(source, MAX_SIDE) ?: return null
            val png = bitmap.hasAlpha()
            val target = File(dir, fileName(messageId, source.absolutePath, source.length(), png))
            val tmp = File(dir, target.name + ".tmp")
            tmp.outputStream().use { bitmap.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 85, it) }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return null
            }
            clean(dir)
            target
        }
        Image(FileProvider.getUriForFile(context, "${context.packageName}.files", out), if (out.name.endsWith(".png")) "image/png" else "image/jpeg")
    }.onFailure { Log.w(TAG, "Bild für die Benachrichtigung", it) }.getOrNull()

    private fun clean(dir: File) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { if (now - it.lastModified() > KEEP_MS) it.delete() }
    }
}
