package eu.threedns.meshup.util

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Große Ordner beim Start nicht im Hauptthread löschen (Zurücksetzen, Wiederherstellen eines Kontos – Datenbank und Medien
 * können Gigabytes sein): nur in den Papierkorb umbenennen ([moveAside], im selben Dateisystem sofort erledigt) und im
 * Hintergrund löschen ([emptyInBackground]). Bricht der Prozess vorher ab, räumt der nächste Start weiter auf.
 */
object Trash {
    private const val TAG = "Trash"
    private const val DIR = "trash"

    private fun root(context: Context) = File(context.dataDir, DIR)

    /** [dir] beiseitelegen; geht das Umbenennen nicht, gleich löschen (wie bisher). true = weg. */
    fun moveAside(context: Context, dir: File): Boolean {
        if (!dir.exists()) return true
        val root = root(context).apply { mkdirs() }
        val target = File(root, "${dir.name}.${System.nanoTime()}")
        if (dir.renameTo(target)) return true
        Log.w(TAG, "${dir.name} nicht umbenannt – wird gleich gelöscht")
        return dir.deleteRecursively()
    }

    /** Papierkorb in einem Hintergrund-Thread leeren (niedrige Priorität). */
    fun emptyInBackground(context: Context) {
        val root = root(context)
        if (root.list().isNullOrEmpty()) return
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            root.listFiles()?.forEach { runCatching { it.deleteRecursively() }.onFailure { e -> Log.w(TAG, "${it.name} nicht gelöscht", e) } }
            Log.i(TAG, "Papierkorb geleert")
        }, "MeshUp-Papierkorb").apply { isDaemon = true }.start()
    }
}
