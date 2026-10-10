package eu.threedns.meshup.devices

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Alle Kontodaten dieses Geräts löschen und neu einrichten – wenn ein Zweitgerät sich abmeldet oder das Hauptgerät es
 * entfernt hat (Mehrgeräte). Gelöscht wird beim nächsten Start, bevor irgendetwas Datenbank, Einstellungen oder
 * Schlüssel öffnet; danach beginnt die App mit der Einrichtung und einem frischen Schlüssel (ein widerrufener bleibt
 * gesperrt – neu koppeln geht nur mit einem neuen).
 */
object AccountReset {
    private const val TAG = "AccountReset"
    private const val MARKER = "reset.pending"

    /** Daten im App-Ordner, die zum Konto gehören (alles außer Code und Bibliotheken). */
    private val DIRS = listOf("databases", "files", "shared_prefs", "no_backup", "cache", "restore", "import_staging")

    fun schedule(context: Context) {
        FileOutputStream(File(context.dataDir, MARKER)).use {
            it.write(1)
            it.fd.sync()
        }
    }

    /** Beim Start: vorgemerktes Zurücksetzen ausführen. true = zurückgesetzt. */
    fun applyPending(context: Context): Boolean {
        val marker = File(context.dataDir, MARKER)
        if (!marker.exists()) return false
        // Nur umbenennen (sofort erledigt), gelöscht wird im Hintergrund (eu.threedns.meshup.util.Trash) – nichts öffnet die
        // Ordner danach noch, Android legt sie leer neu an.
        for (dir in DIRS) runCatching { eu.threedns.meshup.util.Trash.moveAside(context, File(context.dataDir, dir)) }.onFailure { Log.w(TAG, "$dir nicht gelöscht", it) }
        marker.delete()
        Log.i(TAG, "Kontodaten dieses Geräts gelöscht – neue Einrichtung")
        return true
    }
}
