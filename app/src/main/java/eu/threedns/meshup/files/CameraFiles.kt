package eu.threedns.meshup.files

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Aufnahmen der eigenen Kamera (ui.camera) und der System-Kamera im Cache unter `camera/` – freigegeben über den
 * FileProvider („camera“ in res/xml/file_paths.xml), damit Sendedialog, Video-Editor und Status-Editor sie wie eine Galerie-Uri
 * lesen. Was dort liegen bleibt (abgebrochen, nie gesendet), räumt [cleanUp] beim nächsten Öffnen der Kamera weg.
 */
object CameraFiles {
    /** Was aufgenommen wird – bestimmt Namen und Endung. */
    enum class Kind(val prefix: String, val extension: String) {
        PHOTO("IMG", "jpg"),
        VIDEO("VID", "mp4"),
        VIDEO_NOTE("PTV", "mp4"),
    }

    /** So lange bleiben Aufnahmen liegen – ein offener Sendedialog übersteht damit auch einen Neustart des Prozesses. */
    const val KEEP_MS = 24L * 60 * 60 * 1000

    fun dir(context: Context): File = File(context.cacheDir, "camera").apply { mkdirs() }

    /** Neue Datei wie bei Kameras üblich: „VID_20261006_162102.mp4“ (bei gleicher Sekunde mit Zähler). */
    fun newFile(context: Context, kind: Kind, now: Long = System.currentTimeMillis()): File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(now))
        val dir = dir(context)
        var file = File(dir, "${kind.prefix}_$stamp.${kind.extension}")
        var n = 1
        while (file.exists()) file = File(dir, "${kind.prefix}_${stamp}_${n++}.${kind.extension}")
        return file
    }

    fun uriOf(context: Context, file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /** Die Datei hinter einer Uri aus [uriOf] – nur, wenn sie wirklich in `camera/` liegt; sonst null. */
    fun fileOf(context: Context, uri: Uri): File? {
        val dir = dir(context)
        val name = when (uri.scheme) {
            "content" -> uri.takeIf { it.authority == "${context.packageName}.files" && it.pathSegments.firstOrNull() == "camera" }?.lastPathSegment
            "file" -> uri.path?.let(::File)?.takeIf { it.parentFile?.canonicalPath == dir.canonicalPath }?.name
            else -> null
        } ?: return null
        return File(dir, name).takeIf { it.canonicalFile.parentFile?.canonicalPath == dir.canonicalPath }
    }

    /** Aufnahme nach dem Senden bzw. Verwerfen löschen (nur aus `camera/`). */
    fun delete(context: Context, uri: Uri) {
        fileOf(context, uri)?.delete()
    }

    /** Liegengebliebene Aufnahmen älter als [KEEP_MS] löschen; nicht auf dem Hauptthread. */
    fun cleanUp(context: Context, now: Long = System.currentTimeMillis()) {
        dir(context).listFiles()?.forEach { if (now - it.lastModified() > KEEP_MS) it.delete() }
    }
}
