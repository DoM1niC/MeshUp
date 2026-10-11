package eu.threedns.meshup.storage

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Gemerkte Dateigrößen (Pfad → Bytes) für „Speicher verwalten“: Fotos, Sprachnachrichten, Vorschau- und Linkbilder ändern sich
 * nach dem Speichern nie (eindeutige Namen; ein neues Bild bekommt einen neuen Pfad) – einmal gemessen, gilt die Größe. So muss
 * nicht jede Zählung zehntausende Dateien abfragen, nur die neuen. Fehlende Dateien zählen 0 und werden nicht gemerkt (sie
 * könnten noch kommen). Nicht threadsicher – [StorageUsage] benutzt es nur in seiner Zählung.
 */
class SizeIndex(private val file: File, private val measure: (String) -> Long = { File(it).takeIf(File::isFile)?.length() ?: -1 }) {
    private var sizes: HashMap<String, Long>? = null
    private var dirty = false

    private fun map(): HashMap<String, Long> = sizes ?: load().also { sizes = it }

    /** Größe von [path]; misst nur, was noch nicht bekannt ist. */
    fun size(path: String): Long {
        val map = map()
        map[path]?.let { return it }
        val measured = measure(path)
        if (measured < 0) return 0
        map[path] = measured
        dirty = true
        return measured
    }

    /** Gelöschte Datei vergessen (sonst zählte sie weiter, falls der Pfad noch irgendwo steht). */
    fun forget(paths: Collection<String>) {
        val map = map()
        for (p in paths) if (map.remove(p) != null) dirty = true
    }

    /** Nur noch die Pfade behalten, auf die etwas zeigt. */
    fun retain(paths: Set<String>) {
        if (map().keys.retainAll(paths)) dirty = true
    }

    val count: Int get() = map().size

    fun save() {
        val map = sizes ?: return
        if (!dirty) return
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            DataOutputStream(tmp.outputStream().buffered()).use { out ->
                out.writeInt(VERSION)
                out.writeInt(map.size)
                for ((path, size) in map) {
                    out.writeUTF(path)
                    out.writeLong(size)
                }
            }
            check(tmp.renameTo(file))
            dirty = false
        }
    }

    private fun load(): HashMap<String, Long> = runCatching {
        DataInputStream(file.inputStream().buffered()).use { input ->
            check(input.readInt() == VERSION)
            val n = input.readInt()
            HashMap<String, Long>(n * 2).apply { repeat(n) { put(input.readUTF(), input.readLong()) } }
        }
    }.getOrElse { HashMap() }

    private companion object {
        const val VERSION = 1
    }
}
