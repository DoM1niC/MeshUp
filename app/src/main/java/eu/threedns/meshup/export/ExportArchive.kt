package eu.threedns.meshup.export

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Das ZIP eines Exports mit Medien – ohne Android (ExportArchiveTest): zuerst der Text des Chats, dann die Beilagen, jede
 * gestreamt (nie ganz im Speicher). Schon komprimierte Medien (Fotos, Videos, Ton, Archive) gehen ohne erneutes Packen hinein –
 * das spart Zeit und bringt ohnehin nichts; Text und andere Dateien werden gepackt. Große Archive (über 4 GB bzw. mehr als
 * 65 535 Einträge) schreibt java.util.zip im ZIP64-Format.
 */
object ExportArchive {
    /** Eine Beilage: [name] im ZIP, ungefähre Größe für den Fortschritt, [time] = Zeit der Nachricht. */
    data class Part(val name: String, val size: Long, val time: Long, val source: Any)

    /**
     * Schreibt [target]: [text] unter [textName], dann die [parts]. [copy] schreibt eine Beilage in den Strom (darf ihn nicht
     * schließen) und liefert false, wenn sie nicht (ganz) zu lesen war; [progress] bekommt die geschriebenen Bytes der Beilagen.
     * Liefert die Zahl der Beilagen, die nicht zu lesen waren. Abbrechbar zwischen und innerhalb der Beilagen.
     */
    suspend fun write(
        target: File,
        text: File,
        textName: String,
        textTime: Long,
        parts: List<Part>,
        copy: suspend (Part, OutputStream) -> Boolean,
        progress: (Long) -> Unit,
    ): Int {
        var failed = 0
        ZipOutputStream(BufferedOutputStream(target.outputStream(), BUFFER)).use { zip ->
            zip.setLevel(Deflater.DEFAULT_COMPRESSION)
            zip.putNextEntry(ZipEntry(textName).apply { time = textTime })
            text.inputStream().use { it.copyTo(zip, BUFFER) }
            zip.closeEntry()
            var written = 0L
            val counting = CountingStream(zip) { n ->
                written += n
                progress(written)
            }
            for (part in parts) {
                currentCoroutineContext().ensureActive()
                zip.setLevel(if (isCompressed(part.name)) Deflater.NO_COMPRESSION else Deflater.DEFAULT_COMPRESSION)
                zip.putNextEntry(ZipEntry(part.name).apply { if (part.time > 0) time = part.time })
                if (!copy(part, counting)) failed++
                zip.closeEntry()
            }
        }
        return failed
    }

    /** Schon komprimiert (nach der Endung) – nochmal packen spart nichts. */
    fun isCompressed(name: String): Boolean = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in COMPRESSED

    private val COMPRESSED = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "mp4", "m4v", "mov", "webm", "mkv", "3gp", "ogg", "opus", "oga",
        "mp3", "m4a", "aac", "flac", "zip", "7z", "rar", "gz", "xz", "bz2", "apk", "pdf", "docx", "xlsx", "pptx", "odt", "ods", "odp",
    )

    const val BUFFER = 64 * 1024

    /** Zählt, was durchgeht, und schließt den Strom darunter nicht (der ZIP-Eintrag schließt der Aufrufer). */
    private class CountingStream(out: OutputStream, private val count: (Int) -> Unit) : FilterOutputStream(out) {
        override fun write(b: Int) {
            out.write(b)
            count(1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count(len)
        }

        override fun close() = flush()
    }
}
