package eu.threedns.meshup.backup

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.Deflater

/**
 * Wie groß ein Backup wirklich wird – rein, damit es sich ohne Gerät prüfen lässt (BackupSizeTest).
 *
 * Bisher zählte die Schätzung die Datenbank unkomprimiert. Im Backup steht sie aber gepackt (ZIP mit
 * Deflater.BEST_SPEED, siehe [AccountBackup.export]) – Chatverläufe schrumpfen dabei typischerweise auf ein
 * Drittel. Medien (JPEG, MP4, Opus) liegen ungepackt drin, sie sind schon komprimiert. Dazu kommen je Datei ein
 * paar Byte ZIP-Verwaltung und je 64-KB-Stück 16 Byte Prüfsumme ([BackupFormat]).
 *
 * Wie gut die Datenbank sich packen lässt, misst [compressionRatio] an Stichproben aus der Datei: Ganz zu
 * packen dauerte bei großen Beständen zu lange für eine Anzeige.
 */
object BackupSize {
    /** ZIP je Datei: lokaler Kopf (30), Datendeskriptor (16) und Eintrag im Verzeichnis (46) – plus zweimal der Name. */
    const val ZIP_ENTRY = 30 + 16 + 46

    /** Ohne Stichprobe (Datei fehlt): so viel bleibt von einer Datenbank mit Chats übrig. */
    const val DEFAULT_DB_RATIO = 0.4

    /** Stichproben aus der Datenbank: so viele, je so groß. */
    const val SAMPLES = 24
    const val SAMPLE_SIZE = 64 * 1024

    /** Anteil, der nach dem Packen mit BEST_SPEED übrig bleibt (0..1) – gemessen an [samples]. */
    fun compressionRatio(samples: List<ByteArray>): Double {
        val raw = samples.sumOf { it.size.toLong() }
        if (raw == 0L) return DEFAULT_DB_RATIO
        val deflater = Deflater(Deflater.BEST_SPEED, true)
        val out = ByteArray(SAMPLE_SIZE)
        var packed = 0L
        try {
            for (sample in samples) {
                deflater.reset()
                deflater.setInput(sample)
                deflater.finish()
                while (!deflater.finished()) packed += deflater.deflate(out)
            }
        } finally {
            deflater.end()
        }
        return (packed.toDouble() / raw).coerceIn(0.01, 1.0)
    }

    /** Gleichmäßig verteilte Stichproben aus [file] (bei kleinen Dateien die ganze Datei). */
    fun samplesOf(file: File, count: Int = SAMPLES, size: Int = SAMPLE_SIZE): List<ByteArray> {
        val length = file.length()
        if (length <= 0) return emptyList()
        return RandomAccessFile(file, "r").use { f ->
            if (length <= count.toLong() * size) {
                listOf(ByteArray(length.toInt()).also { f.readFully(it) })
            } else {
                val step = (length - size) / (count - 1)
                List(count) { i ->
                    f.seek(i * step)
                    ByteArray(size).also { f.readFully(it) }
                }
            }
        }
    }

    /**
     * Größe der Backup-Datei: [files] ungepackt (Medien, Bilder) mit ihren Pfaden im ZIP ([nameBytes] zusammen),
     * die Datenbank ([dbBytes] benutzte Seiten) gepackt mit [dbRatio], dazu Einstellungen, Schlüssel, Manifest
     * und die Verschlüsselung.
     */
    fun estimate(fileBytes: Long, files: Int, nameBytes: Long, dbBytes: Long, dbRatio: Double, smallBytes: Long): Long {
        val db = (dbBytes * dbRatio).toLong()
        val entries = files + SMALL_ENTRIES
        val zip = fileBytes + db + smallBytes + entries.toLong() * ZIP_ENTRY + 2 * (nameBytes + SMALL_NAMES) + ZIP_END
        val chunks = zip / BackupFormat.CHUNK_SIZE + 1
        return BackupFormat.HEADER_SIZE + zip + chunks * CHUNK_TAG
    }

    /** Manifest, Schlüssel, Pseudonyme, Einstellungen, Datenbank. */
    private const val SMALL_ENTRIES = 5
    private const val SMALL_NAMES = 120L
    private const val ZIP_END = 22
    private const val CHUNK_TAG = 16
}
