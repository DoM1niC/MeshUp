package eu.threedns.meshup.devices

import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Alle Kontodaten dieses Geräts löschen und neu einrichten – wenn ein Zweitgerät sich abmeldet, das Hauptgerät es entfernt
 * hat, ein ersetztes Hauptgerät seine Daten löscht oder das Handy „Mit anderem Konto verknüpfen“ soll (Mehrgeräte).
 * Gelöscht wird beim nächsten Start, bevor irgendetwas Datenbank, Einstellungen oder Schlüssel öffnet; danach beginnt die
 * App mit der Einrichtung und einem frischen Schlüssel (ein widerrufener bleibt gesperrt – neu koppeln geht nur mit einem
 * neuen) – bzw. mit [schedule] `link = true` gleich mit dem QR-Code zum Verknüpfen ([takeLinkRequest]).
 *
 * Wie nach einer Neuinstallation bleibt nichts vom alten Konto: Ordner im App-Verzeichnis ([DIRS]), der Keystore-Schlüssel,
 * mit dem Kontoschlüssel und Pseudonyme versiegelt waren, und vorher schon, was außerhalb liegt ([releaseSystemState]).
 */
object AccountReset {
    private const val TAG = "AccountReset"
    private const val MARKER = "reset.pending"

    /** Nach dem Zurücksetzen gleich „Mit bestehendem Konto verknüpfen“ – liegt außerhalb der gelöschten Ordner. */
    private const val LINK_MARKER = "link.pending"

    /** Inhalt von [MARKER]: nur zurücksetzen bzw. danach verknüpfen. */
    private const val THEN_SETUP = 1
    private const val THEN_LINK = 2

    /**
     * Daten im App-Ordner, die zum Konto gehören (alles außer Code und Bibliotheken) – dazu die Daten der WebViews (Login
     * bei Netzen über eine Bridge leert sie zwar selbst, ein abgebrochener Login könnte aber Cookies hinterlassen).
     */
    private val DIRS = listOf("databases", "files", "shared_prefs", "no_backup", "cache", "restore", "import_staging", "app_webview")

    /** Zurücksetzen vormerken; [link]: danach gleich der QR-Code zum Verknüpfen statt der Einrichtung. */
    fun schedule(context: Context, link: Boolean = false) = schedule(context.dataDir, link)

    internal fun schedule(dataDir: File, link: Boolean) {
        FileOutputStream(File(dataDir, MARKER)).use {
            it.write(if (link) THEN_LINK else THEN_SETUP)
            it.fd.sync()
        }
    }

    /** Beim Start: vorgemerktes Zurücksetzen ausführen. true = zurückgesetzt. */
    fun applyPending(context: Context): Boolean = applyPending(
        dataDir = context.dataDir,
        // Nur umbenennen (sofort erledigt), gelöscht wird im Hintergrund (eu.threedns.meshup.util.Trash) – nichts öffnet die
        // Ordner danach noch, Android legt sie leer neu an.
        moveAside = { eu.threedns.meshup.util.Trash.moveAside(context, it) },
        forgetKey = eu.threedns.meshup.data.IdentityStore::forgetKeystoreKey,
    )

    /** [applyPending] ohne Android: [moveAside] legt einen Ordner beiseite (true = weg), [forgetKey] verwirft den Keystore-Schlüssel. */
    internal fun applyPending(dataDir: File, moveAside: (File) -> Boolean, forgetKey: () -> Unit): Boolean {
        val marker = File(dataDir, MARKER)
        if (!marker.exists()) return false
        val link = runCatching { marker.readBytes().firstOrNull()?.toInt() == THEN_LINK }.getOrDefault(false)
        var moved = true
        for (dir in DIRS) {
            val ok = runCatching { moveAside(File(dataDir, dir)) }.onFailure { Log.w(TAG, "$dir nicht gelöscht", it) }.getOrNull()
            if (ok == false) Log.w(TAG, "$dir nicht gelöscht")
            if (ok != true) moved = false
        }
        // Alles Versiegelte liegt im Papierkorb: Ohne den Keystore-Schlüssel ist es auch dort nicht mehr zu öffnen, falls das
        // Leeren abbricht. Blieb ein Ordner stehen, bleibt der Schlüssel – sonst wäre, was dort liegt, unlesbar statt gelöscht.
        if (moved) forgetKey()
        if (link) runCatching { File(dataDir, LINK_MARKER).createNewFile() }.onFailure { Log.w(TAG, "Verknüpfen nicht vorgemerkt", it) }
        marker.delete()
        Log.i(TAG, if (link) "Kontodaten dieses Geräts gelöscht – weiter mit Verknüpfen" else "Kontodaten dieses Geräts gelöscht – neue Einrichtung")
        return true
    }

    /** Einmal beim Start der Oberfläche: Soll sie gleich mit dem QR-Code zum Verknüpfen beginnen? Danach vergessen. */
    fun takeLinkRequest(context: Context): Boolean = takeLinkRequest(context.dataDir)

    internal fun takeLinkRequest(dataDir: File): Boolean {
        val marker = File(dataDir, LINK_MARKER)
        return marker.exists() && marker.delete()
    }

    /** Ordner, die zum Konto gehören (für Tests). */
    internal val accountDirs: List<String> get() = DIRS

    /**
     * Was außerhalb des App-Ordners zum alten Konto gehört und eine Neuinstallation nicht hätte – vor dem Neustart: Benachrichtigungen,
     * geplante Jobs (automatisches Backup, Netzprüfung; WorkManager plant seine neu), die dauerhafte Freigabe des Backup-Ordners
     * und die Chat-Shortcuts mit Namen und Bildern der Kontakte (Launcher, Teilen-Menü). Die Push-Anmeldung hebt
     * PushManager.retire auf.
     */
    fun releaseSystemState(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancelAll() }
            .onFailure { Log.w(TAG, "Benachrichtigungen", it) }
        runCatching { context.getSystemService(JobScheduler::class.java)?.cancelAll() }
            .onFailure { Log.w(TAG, "Jobs", it) }
        runCatching {
            val resolver = context.contentResolver
            resolver.persistedUriPermissions.forEach { p ->
                val flags = (if (p.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                    (if (p.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
                if (flags != 0) runCatching { resolver.releasePersistableUriPermission(p.uri, flags) }
            }
        }.onFailure { Log.w(TAG, "Ordnerfreigaben", it) }
        runCatching { eu.threedns.meshup.share.ConversationShortcuts.removeAll(context) }
            .onFailure { Log.w(TAG, "Shortcuts", it) }
    }
}
