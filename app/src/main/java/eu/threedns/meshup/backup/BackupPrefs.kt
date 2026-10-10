package eu.threedns.meshup.backup

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import eu.threedns.meshup.data.IdentityStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.util.Base64

private val Context.backupStore: DataStore<Preferences> by preferencesDataStore(name = "backup")

/** Einstellungen und letzter Stand der Backups (siehe [BackupPrefs]). */
data class BackupSettings(
    val frequency: BackupFrequency = BackupFrequency.OFF,
    /** Ordner für automatische Backups (Storage Access Framework, dauerhafte Berechtigung). */
    val folderUri: String? = null,
    /** Anzeigename des Ordners. */
    val folderName: String? = null,
    /** So viele automatische Backups dieses Kontos bleiben im Ordner. */
    val keep: Int = DEFAULT_KEEP,
    val includeVideos: Boolean = true,
    /** Backup-Passwort festgelegt – aufbewahrt ist nur der versiegelte öffentliche Backup-Schlüssel. */
    val hasPassword: Boolean = false,
    /** Letztes erfolgreiches Backup (von Hand oder automatisch): Zeit, Größe, Dateiname. */
    val lastSuccess: Long = 0,
    val lastBytes: Long = 0,
    val lastName: String? = null,
    val lastAutomatic: Boolean = false,
    /** Letztes erfolgreiches automatisches Backup – danach richtet sich, wann das nächste fällig ist. */
    val lastAutoSuccess: Long = 0,
    /** Letzter Fehler, solange danach kein Backup gelungen ist. */
    val lastFailure: Long = 0,
    val lastError: String? = null,
    /**
     * Das automatische Backup passte nicht in die ~10 Minuten eines Hintergrund-Jobs: Es wird als
     * Vordergrunddienst nachgeholt (beim nächsten Öffnen der App oder über die Benachrichtigung).
     */
    val needsForeground: Boolean = false,
) {
    /** Automatisches Backup kann laufen: eingeschaltet, Ordner gewählt, Passwort festgelegt. */
    val autoReady: Boolean get() = frequency != BackupFrequency.OFF && folderUri != null && hasPassword

    companion object {
        const val DEFAULT_KEEP = 3
        val KEEP_OPTIONS = listOf(1, 2, 3, 5, 10)
    }
}

/**
 * Einstellungen und Stand der Backups in einer eigenen Datei (`datastore/backup.preferences_pb`),
 * nicht Teil des Backups selbst: Ordner-Berechtigung und Backup-Schlüssel gelten nur auf diesem Gerät.
 *
 * Das Passwort wird nie gespeichert. Aufbewahrt wird der öffentliche Backup-Schlüssel
 * ([BackupRecipient], kann nur verschlüsseln), zusätzlich mit dem Android Keystore versiegelt
 * ([IdentityStore.encrypt]) – wer nur die Dateien der App kopiert, kann damit weder Backups
 * unterschieben noch das Passwort offline erraten. Dazu der Schlüssel des Kontos, für das das
 * Passwort festgelegt wurde: Wird in-place ein anderes Konto wiederhergestellt, gelten Passwort und
 * Ordner nicht mehr ([forgetOtherAccount]).
 */
class BackupPrefs(context: Context, private val sealer: IdentityStore, scope: CoroutineScope) {
    private val store = context.backupStore

    private object Keys {
        val frequency = intPreferencesKey("frequency_days")
        val folder = stringPreferencesKey("folder_uri")
        val folderName = stringPreferencesKey("folder_name")
        val keep = intPreferencesKey("keep")
        val videos = booleanPreferencesKey("include_videos")
        val recipient = stringPreferencesKey("recipient_sealed")
        val account = stringPreferencesKey("account_key")
        val lastSuccess = longPreferencesKey("last_success")
        val lastBytes = longPreferencesKey("last_bytes")
        val lastName = stringPreferencesKey("last_name")
        val lastAutomatic = booleanPreferencesKey("last_automatic")
        val lastAuto = longPreferencesKey("last_auto_success")
        val lastFailure = longPreferencesKey("last_failure")
        val lastError = stringPreferencesKey("last_error")
        val needsForeground = booleanPreferencesKey("needs_foreground")
    }

    private fun Preferences.toSettings() = BackupSettings(
        frequency = BackupFrequency.of(this[Keys.frequency] ?: 0),
        folderUri = this[Keys.folder],
        folderName = this[Keys.folderName],
        keep = this[Keys.keep] ?: BackupSettings.DEFAULT_KEEP,
        includeVideos = this[Keys.videos] ?: true,
        hasPassword = this[Keys.recipient] != null,
        lastSuccess = this[Keys.lastSuccess] ?: 0,
        lastBytes = this[Keys.lastBytes] ?: 0,
        lastName = this[Keys.lastName],
        lastAutomatic = this[Keys.lastAutomatic] ?: false,
        lastAutoSuccess = this[Keys.lastAuto] ?: 0,
        lastFailure = this[Keys.lastFailure] ?: 0,
        lastError = this[Keys.lastError],
        needsForeground = this[Keys.needsForeground] ?: false,
    )

    /**
     * Nicht mehr blockierend beim Start gelesen (jeder Prozessstart, auch im Hintergrund, wartete sonst auf die Datei): bis
     * sie da ist – Millisekunden, lange bevor jemand den Backup-Bildschirm öffnet –, gilt der Platzhalter [BackupSettings].
     * Die Abläufe selbst lesen über [current] frisch, nie den Platzhalter.
     */
    val settings: StateFlow<BackupSettings> =
        store.data.map { it.toSettings() }.stateIn(scope, SharingStarted.Eagerly, BackupSettings())

    suspend fun current(): BackupSettings = store.data.first().toSettings()

    /** Öffentlicher Backup-Schlüssel; null ohne Passwort oder wenn der Keystore ihn nicht mehr öffnet. */
    suspend fun recipient(): BackupRecipient? {
        val sealed = store.data.first()[Keys.recipient] ?: return null
        return runCatching { BackupRecipient.decode(sealer.decrypt(Base64.getDecoder().decode(sealed))) }
            .onFailure { Log.w(TAG, "Backup-Schlüssel nicht lesbar", it) }
            .getOrNull()
    }

    suspend fun setRecipient(recipient: BackupRecipient, accountKey: String) {
        val sealed = Base64.getEncoder().encodeToString(sealer.encrypt(recipient.encode()))
        store.edit {
            it[Keys.recipient] = sealed
            it[Keys.account] = accountKey
        }
    }

    /**
     * Gehören Passwort und Ordner zu einem anderen Konto (ein anderes Konto wurde wiederhergestellt)?
     * Dann beides vergessen und das automatische Backup aus. Liefert true, wenn etwas verworfen wurde.
     */
    suspend fun forgetOtherAccount(accountKey: String): Boolean {
        var forgot = false
        store.edit {
            val owner = it[Keys.account] ?: return@edit
            if (owner == accountKey) return@edit
            it.remove(Keys.recipient)
            it.remove(Keys.account)
            it.remove(Keys.folder)
            it.remove(Keys.folderName)
            it[Keys.frequency] = BackupFrequency.OFF.days
            clearStatus(it)
            forgot = true
        }
        return forgot
    }

    suspend fun setFrequency(frequency: BackupFrequency) = store.edit { it[Keys.frequency] = frequency.days }

    suspend fun setFolder(uri: String, name: String?) = store.edit {
        it[Keys.folder] = uri
        if (name != null) it[Keys.folderName] = name else it.remove(Keys.folderName)
        // Anderer Ordner (etwa lokal statt Cloud): vielleicht passt es jetzt wieder in den Hintergrund-Job.
        it.remove(Keys.needsForeground)
    }

    suspend fun setKeep(keep: Int) = store.edit { it[Keys.keep] = keep.coerceIn(1, 100) }

    suspend fun setIncludeVideos(include: Boolean) = store.edit {
        it[Keys.videos] = include
        it.remove(Keys.needsForeground)
    }

    /** Siehe [BackupSettings.needsForeground]. */
    suspend fun setNeedsForeground(needed: Boolean) = store.edit { if (needed) it[Keys.needsForeground] = true else it.remove(Keys.needsForeground) }

    suspend fun recordSuccess(name: String, bytes: Long, automatic: Boolean, time: Long) = store.edit {
        it[Keys.lastSuccess] = time
        it[Keys.lastBytes] = bytes
        it[Keys.lastName] = name
        it[Keys.lastAutomatic] = automatic
        if (automatic) {
            it[Keys.lastAuto] = time
            it.remove(Keys.needsForeground)
        }
        it.remove(Keys.lastFailure)
        it.remove(Keys.lastError)
    }

    /** [message] ist ein Fehlertext für die Anzeige – nie etwas Geheimes. */
    suspend fun recordFailure(message: String, time: Long) = store.edit {
        it[Keys.lastFailure] = time
        it[Keys.lastError] = message
    }

    private fun clearStatus(prefs: MutablePreferences) {
        listOf(Keys.lastSuccess, Keys.lastBytes, Keys.lastAuto, Keys.lastFailure).forEach { prefs.remove(it) }
        listOf(Keys.lastName, Keys.lastError).forEach { prefs.remove(it) }
        prefs.remove(Keys.lastAutomatic)
    }

    private companion object {
        const val TAG = "BackupPrefs"
    }
}
