package eu.threedns.meshup.backup

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.util.Log
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException

/** Was gerade mit einem Backup passiert ([automatic] = in den Ordner der automatischen Backups). */
sealed interface BackupState {
    data object Idle : BackupState

    data class Running(val automatic: Boolean, val progress: Float) : BackupState

    /** Von Hand angestoßen und fertig; die Oberfläche bestätigt mit [BackupManager.acknowledge]. */
    data class Done(val automatic: Boolean, val name: String, val bytes: Long) : BackupState

    data class Failed(val automatic: Boolean, val message: String) : BackupState
}

/**
 * Backups dieses Kontos: von Hand in eine selbst angelegte Datei (`ACTION_CREATE_DOCUMENT`) oder
 * automatisch – täglich bzw. wöchentlich – in einen gewählten Ordner (`ACTION_OPEN_DOCUMENT_TREE`
 * mit dauerhafter Berechtigung). Beides über das Storage Access Framework: Wohin ein Backup geht,
 * bestimmt der Nutzer (Speicherkarte, USB-Stick, Cloud-App); einen MeshUp-Server gibt es nicht.
 * Inhalt und Verschlüsselung: [AccountBackup] und [BackupFormat].
 *
 * **Passwort.** MeshUp speichert es nie. Beim Festlegen ([setPassword]) leitet [BackupFormat] mit
 * Argon2id daraus den Backup-Schlüssel ab; aufbewahrt wird nur dessen öffentlicher Teil samt Salz
 * und Kosten, zusätzlich mit dem Android Keystore versiegelt ([BackupPrefs]). Damit verschlüsselt
 * jedes weitere Backup – von Hand wie automatisch – ohne Passworteingabe; öffnen lässt es sich nur
 * mit dem Passwort. Ein Diebstahl des Geräts verrät so weder das Passwort noch alte Backups.
 *
 * **Automatisch.** Ein periodischer Job im JobScheduler des Systems ([BackupJobService]; keine
 * Zusatzbibliothek): einmal je Zeitraum, nur wenn der Akku nicht fast leer und genug Speicher frei
 * ist, übersteht Neustarts. Jedes Backup wird erst als „….meshup.part“ geschrieben und nach Erfolg
 * umbenannt; danach bleiben die [BackupSettings.keep] neuesten dieses Kontos ([BackupNames]).
 * Fortschritt und Fehler zeigt [BackupNotifications]; vorübergehende Fehler (Speicher nicht
 * erreichbar) wiederholt der JobScheduler mit wachsendem Abstand.
 *
 * **Große Bestände.** Ein Hintergrund-Job darf nur etwa 10 Minuten laufen. Reicht das nicht
 * ([onJobTimedOut]), wird das Backup als Vordergrunddienst ([BackupService]) nachgeholt – sobald die
 * App zu sehen ist oder der Nutzer die Benachrichtigung antippt; einen Vordergrunddienst darf eine
 * App aus dem Hintergrund nicht selbst starten. Bis dahin versucht es der Job nicht erneut (er käme
 * wieder nicht durch). Ist die App gerade offen, wenn der Job beginnt, läuft es gleich im Dienst.
 * Ein „user-initiated data transfer job“ (Android 14) wäre die Alternative, verlangt aber eine
 * Netzwerk-Bedingung – für Backups auf die Speicherkarte oder einen USB-Stick unpassend. Von Hand
 * angestoßene Backups laufen ebenfalls im Dienst und damit weiter, wenn man die App verlässt.
 */
class BackupManager(private val container: AppContainer) {
    private val context: Context = container.app
    private val scope = container.appScope
    val prefs = BackupPrefs(context, container.identityStore, scope)
    val settings: StateFlow<BackupSettings> get() = prefs.settings
    private val notifications = BackupNotifications(context)

    private val _state = MutableStateFlow<BackupState>(BackupState.Idle)
    val state: StateFlow<BackupState> = _state.asStateFlow()

    /** Immer nur ein Backup gleichzeitig (von Hand, „Jetzt sichern“ oder Job). */
    private val mutex = Mutex()

    /** Von der Oberfläche angestoßenes Backup – lässt sich abbrechen. */
    @Volatile
    private var current: Job? = null

    private val _running = MutableStateFlow(false)

    /** Läuft ein Backup im Vordergrunddienst ([BackupService])? Ist es fertig, beendet sich der Dienst. */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** Zuletzt gemeldeter Fortschritt (für die Benachrichtigung des Dienstes). */
    @Volatile
    private var percent = 0

    /**
     * Kennung in den Dateinamen automatischer Backups (nicht die Kurz-ID): je Gerät, einmal festgelegt und nur hier
     * gespeichert (no_backup, nicht im Backup). Zwei Geräte eines Kontos im selben Ordner räumen so nie die Backups des
     * anderen weg (Entscheidung 12) – auch nicht, wenn ein Gerät mit dem Hauptgerät die Rolle tauscht (Phase 8) oder ein
     * Backup des Hauptgeräts auf einem anderen Handy wiederhergestellt wurde (Risiko R8). Siehe [BackupNames.initialTag].
     */
    private val tag: String = deviceTag()

    private fun deviceTag(): String {
        val file = java.io.File(context.noBackupFilesDir, TAG_FILE)
        runCatching { file.readText().trim() }.getOrNull()?.takeIf { BackupNames.validTag(it) }?.let { return it }
        val tag = BackupNames.initialTag(container.local.device.publicKey, restored = AccountBackup.needsPermissions(context))
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(tag)
        }.onFailure { Log.w(TAG, "Kennung für Backup-Namen nicht gespeichert", it) }
        return tag
    }

    init {
        scope.launch(Dispatchers.IO) {
            if (prefs.forgetOtherAccount(container.myKey)) Log.i(TAG, "Backup-Einstellungen gehörten zu einem anderen Konto – verworfen")
            releaseStalePermissions()
            schedule()
        }
    }

    // ---------------------------------------------------------------- Passwort

    /**
     * Backup-Passwort festlegen oder ändern (langsam: Argon2id). Gespeichert wird nur der
     * öffentliche Backup-Schlüssel; [password] löscht der Aufrufer danach.
     */
    suspend fun setPassword(password: CharArray) {
        val recipient = withContext(Dispatchers.Default) { BackupFormat.recipientFor(password) }
        prefs.setRecipient(recipient, container.myKey)
        schedule()
    }

    /** Stimmt [password] mit dem festgelegten Backup-Passwort überein? (Langsam: Argon2id.) */
    suspend fun checkPassword(password: CharArray): Boolean {
        val recipient = prefs.recipient() ?: return false
        return withContext(Dispatchers.Default) { BackupFormat.matches(password, recipient) }
    }

    // ---------------------------------------------------------------- Einstellungen

    suspend fun setFrequency(frequency: BackupFrequency) {
        prefs.setFrequency(frequency)
        schedule()
    }

    suspend fun setKeep(keep: Int) = prefs.setKeep(keep)

    suspend fun setIncludeVideos(include: Boolean) = prefs.setIncludeVideos(include)

    /** Ordner für automatische Backups übernehmen (dauerhafte Berechtigung; die alte wird freigegeben). */
    suspend fun setFolder(tree: Uri) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        resolver.takePersistableUriPermission(tree, PERMISSIONS)
        prefs.setFolder(tree.toString(), folderName(tree))
        releaseStalePermissions()
        schedule()
    }

    /** Darf MeshUp noch in den gewählten Ordner schreiben? (Nutzer kann die Berechtigung entziehen.) */
    fun folderAccessible(): Boolean = settings.value.folderUri?.let { hasFolderAccess(Uri.parse(it)) } ?: false

    /** Größe eines Backups mit allen Medien und wie viel davon Videos sind. */
    suspend fun estimate(): AccountBackup.SizeEstimate = AccountBackup.estimate(container)

    // ---------------------------------------------------------------- Backup

    /** Backup von Hand in die eben angelegte Datei [uri] (ACTION_CREATE_DOCUMENT). */
    fun startManual(uri: Uri) = startTracked {
        val outcome = run(automatic = false, background = false) { recipient, options, progress -> writeDocument(uri, recipient, options, progress) }
        if (outcome == Outcome.BUSY) {
            // Der Job sichert gerade: die eben angelegte, leere Datei nicht liegen lassen.
            delete(uri)
            _state.value = BackupState.Failed(automatic = false, message = Strings.get(R.string.backup_error_busy))
        }
    }

    /** „Jetzt sichern“: ein automatisches Backup in den gewählten Ordner, sofort. */
    fun startAutomaticNow() = startTracked {
        val outcome = run(automatic = true, background = false) { recipient, options, progress -> writeToFolder(recipient, options, progress) }
        if (outcome == Outcome.BUSY) _state.value = BackupState.Failed(automatic = true, message = Strings.get(R.string.backup_error_busy))
    }

    /**
     * Automatisches Backup im Vordergrunddienst nachholen, das im Hintergrund-Job nicht fertig wurde (oder gleich
     * dort, wenn die App beim Start des Jobs offen ist). Wartet, bis ein abgebrochener Lauf aufgeräumt hat.
     * [fromService]: Der Dienst läuft schon (Benachrichtigung angetippt).
     */
    fun continueAutomatic(fromService: Boolean = false) {
        if (current?.isActive == true && _running.value) return
        val previous = current
        startTracked(startService = !fromService) {
            previous?.join()
            val s = prefs.current()
            if (!s.autoReady) return@startTracked
            notifications.cancel()
            val outcome = run(automatic = true, background = true) { recipient, options, progress -> writeToFolder(recipient, options, progress) }
            Log.i(TAG, "Automatisches Backup im Vordergrund nachgeholt: $outcome")
        }
    }

    /**
     * Der JobScheduler hat das automatische Backup nach seinem Zeitlimit (~10 Minuten) gestoppt: im Vordergrund
     * nachholen – gleich, wenn die App zu sehen ist, sonst nach Antippen der Benachrichtigung oder beim nächsten Öffnen.
     */
    fun onJobTimedOut() {
        Log.w(TAG, "Automatisches Backup passte nicht in den Hintergrund-Job – wird im Vordergrund nachgeholt")
        val stopped = scheduledJob
        scope.launch(Dispatchers.IO) {
            // Erst den abgebrochenen Lauf aufräumen lassen (halbe Datei löschen) – dessen Ende nähme die
            // Benachrichtigung sonst gleich wieder weg.
            stopped?.join()
            prefs.setNeedsForeground(true)
            if (appVisible()) continueAutomatic() else notifications.needsForeground()
        }
    }

    /** Die App ist zu sehen: ein im Hintergrund nicht fertig gewordenes Backup jetzt nachholen, wenn es fällig ist. */
    fun onAppForeground() {
        scope.launch(Dispatchers.IO) {
            val s = prefs.current()
            if (s.needsForeground && s.autoReady && s.frequency.isDue(s.lastAutoSuccess, System.currentTimeMillis())) continueAutomatic()
        }
    }

    /** Benachrichtigung des Vordergrunddienstes mit dem aktuellen Fortschritt. */
    fun foregroundNotification(): android.app.Notification = notifications.progressNotification(percent)

    /** Laufendes Backup abbrechen; eine halb geschriebene Datei wird gelöscht. */
    fun cancel() {
        current?.cancel()
    }

    /** Ergebnis gesehen: zurück auf [BackupState.Idle]. */
    fun acknowledge() {
        if (_state.value is BackupState.Done || _state.value is BackupState.Failed) _state.value = BackupState.Idle
    }

    /**
     * Vom [BackupJobService]: sichern, wenn eingerichtet und fällig. [onFinished] bekommt, ob der
     * JobScheduler es später erneut versuchen soll – auch nach Abbruch (dann false; hat das System
     * den Job selbst gestoppt, ignoriert es den Aufruf). Auch dieser Lauf lässt sich in der
     * Oberfläche abbrechen.
     */
    fun launchScheduled(onFinished: (retry: Boolean) -> Unit): Job {
        val job = scope.launch(Dispatchers.IO) {
            var retry = false
            try {
                retry = runScheduled()
            } finally {
                onFinished(retry)
            }
        }
        scheduledJob = job
        if (current?.isActive != true) current = job
        return job
    }

    private suspend fun runScheduled(): Boolean {
        val s = prefs.current()
        if (!container.settings.settings.value.onboarded) return false
        if (!s.autoReady) {
            schedule()
            return false
        }
        if (!s.frequency.isDue(s.lastAutoSuccess, System.currentTimeMillis())) return false
        // App gerade offen: gleich im Vordergrunddienst, ohne das Zeitlimit des Jobs.
        if (appVisible()) {
            continueAutomatic()
            return false
        }
        // Passte zuletzt nicht in den Job: nicht wieder 10 Minuten umsonst rechnen – das holt der Vordergrund nach.
        if (s.needsForeground) {
            notifications.needsForeground()
            return false
        }
        val outcome = run(automatic = true, background = true) { recipient, options, progress -> writeToFolder(recipient, options, progress) }
        // Läuft gerade eines von Hand: später noch einmal.
        return outcome == Outcome.RETRY || outcome == Outcome.BUSY
    }

    /** Backup im App-Bereich, dabei der Vordergrunddienst ([BackupService]) – die App ist ja gerade zu sehen. */
    private fun startTracked(startService: Boolean = true, block: suspend () -> Unit) {
        if (current?.isActive == true && _running.value) return
        if (current?.isActive == true && current !== scheduledJob) return
        _running.value = true
        current = scope.launch(Dispatchers.IO) {
            try {
                block()
            } finally {
                _running.value = false
            }
        }
        if (startService) BackupService.start(context)
    }

    /** Lauf aus dem JobScheduler (läuft ohne Dienst). */
    @Volatile
    private var scheduledJob: Job? = null

    private fun appVisible(): Boolean =
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

    private enum class Outcome { OK, FAILED, RETRY, BUSY }

    private class Written(val name: String, val bytes: Long)

    /** Fehler mit Text für die Anzeige; [retry] = kann von selbst vergehen. */
    private class BackupFailure(message: String, val retry: Boolean) : IOException(message)

    /**
     * Ein Backup schreiben. [background]: ohne Oberfläche (Job oder nachgeholt) – Fehler meldet dann eine
     * Benachrichtigung statt eines Dialogs. Den Fortschritt zeigt die Benachrichtigung immer (im Dienst ist sie
     * dessen Vordergrund-Benachrichtigung).
     */
    private suspend fun run(
        automatic: Boolean,
        background: Boolean,
        write: suspend (BackupRecipient, AccountBackup.Options, (Float) -> Unit) -> Written,
    ): Outcome {
        val notify = background
        if (!mutex.tryLock()) return Outcome.BUSY
        try {
            val recipient = prefs.recipient() ?: throw BackupFailure(Strings.get(R.string.backup_error_no_password), retry = false)
            val options = AccountBackup.Options(media = true, videos = prefs.current().includeVideos)
            val started = System.currentTimeMillis()
            _state.value = BackupState.Running(automatic, 0f)
            percent = 0
            notifications.progress(0)
            val written = write(recipient, options) { p ->
                _state.value = BackupState.Running(automatic, p)
                percent = (p * 100).toInt()
                notifications.progress(percent)
            }
            // Die Datei ist fertig: eintragen, auch wenn genau jetzt abgebrochen wird.
            withContext(NonCancellable) { prefs.recordSuccess(written.name, written.bytes, automatic, System.currentTimeMillis()) }
            val engine = if (ChunkAead.usesJca) "JCA" else "BouncyCastle"
            Log.i(TAG, "Backup fertig: ${written.name}, ${written.bytes} Byte in ${(System.currentTimeMillis() - started) / 1000} s ($engine)")
            notifications.cancel()
            // Ergebnisse von Job-Läufen zeigt die Oberfläche nicht als Dialog (nur „Letztes Backup“).
            _state.value = if (notify) BackupState.Idle else BackupState.Done(automatic, written.name, written.bytes)
            return Outcome.OK
        } catch (e: CancellationException) {
            notifications.cancel()
            _state.value = BackupState.Idle
            throw e
        } catch (e: Throwable) {
            val failure = describe(e, automatic)
            val message = failure.message.orEmpty()
            Log.w(TAG, "Backup fehlgeschlagen: $message", e)
            withContext(NonCancellable) { prefs.recordFailure(message, System.currentTimeMillis()) }
            if (notify) notifications.failed(message) else notifications.cancel()
            _state.value = if (notify) BackupState.Idle else BackupState.Failed(automatic, message)
            return if (failure.retry) Outcome.RETRY else Outcome.FAILED
        } finally {
            mutex.unlock()
        }
    }

    /** In eine vom Nutzer angelegte Datei; schlägt es fehl, kommt die halbe Datei weg. */
    private suspend fun writeDocument(uri: Uri, recipient: BackupRecipient, options: AccountBackup.Options, progress: (Float) -> Unit): Written {
        try {
            val bytes = write(uri, recipient, options, progress)
            return Written(displayName(uri) ?: BackupNames.manual(System.currentTimeMillis()), bytes)
        } catch (e: Throwable) {
            withContext(NonCancellable) { delete(uri) }
            throw e
        }
    }

    /**
     * Automatisches Backup in den Ordner: als „….part“ schreiben, nach Erfolg umbenennen (so sieht
     * ein abgebrochenes nie wie ein fertiges aus), dann alte Backups dieses Kontos aufräumen.
     * Kann der Speicherort nicht umbenennen, wird gleich unter dem endgültigen Namen geschrieben.
     */
    private suspend fun writeToFolder(recipient: BackupRecipient, options: AccountBackup.Options, progress: (Float) -> Unit): Written {
        val s = prefs.current()
        val tree = s.folderUri?.let(Uri::parse)?.takeIf { hasFolderAccess(it) }
            ?: throw BackupFailure(Strings.get(R.string.backup_error_folder), retry = false)
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val name = BackupNames.automatic(tag, System.currentTimeMillis())
        var doc = create(parent, BackupNames.partial(name))
        val renamable = flags(doc) and Document.FLAG_SUPPORTS_RENAME != 0
        if (!renamable) {
            delete(doc)
            doc = create(parent, name)
        }
        try {
            val bytes = write(doc, recipient, options, progress)
            if (renamable) doc = DocumentsContract.renameDocument(context.contentResolver, doc, name) ?: doc
            runCatching { rotate(tree, s.keep) }.onFailure { Log.w(TAG, "Alte Backups nicht aufgeräumt", it) }
            return Written(displayName(doc) ?: name, bytes)
        } catch (e: Throwable) {
            withContext(NonCancellable) { delete(doc) }
            throw e
        }
    }

    private suspend fun write(uri: Uri, recipient: BackupRecipient, options: AccountBackup.Options, progress: (Float) -> Unit): Long {
        // „wt“: Ab Android 10 kürzt „w“ eine vorhandene Datei nicht mehr – hinter einem kleineren Backup blieben sonst alte
        // Bytes stehen, und beim Wiederherstellen gälte es als beschädigt (BackupFormat: nach dem letzten Stück muss Schluss sein).
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw FileNotFoundException(uri.toString())
        return out.use { AccountBackup.export(container, it, recipient, options, progress) }
    }

    private fun create(parent: Uri, name: String): Uri =
        DocumentsContract.createDocument(context.contentResolver, parent, MIME, name) ?: throw FileNotFoundException(name)

    private fun delete(uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
    }

    private fun flags(uri: Uri): Int = runCatching {
        context.contentResolver.query(uri, arrayOf(Document.COLUMN_FLAGS), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        } ?: 0
    }.getOrDefault(0)

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun folderName(tree: Uri): String? =
        displayName(DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)))

    /** Die [keep] neuesten automatischen Backups dieses Kontos bleiben, dazu alles Fremde im Ordner. */
    private fun rotate(tree: Uri, keep: Int) {
        val resolver = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val ids = HashMap<String, String>()
        val modified = HashMap<String, Long>()
        resolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                ids[name] = id
                modified[name] = if (c.isNull(2)) 0L else c.getLong(2)
            }
        }
        for (name in BackupNames.toDelete(modified, tag, keep, System.currentTimeMillis())) {
            val id = ids[name] ?: continue
            runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id)) }
                .onSuccess { Log.i(TAG, "Altes Backup gelöscht: $name") }
                .onFailure { Log.w(TAG, "Altes Backup nicht gelöscht: $name", it) }
        }
    }

    private fun hasFolderAccess(tree: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }

    /** Berechtigungen für nicht mehr gewählte Ordner zurückgeben (MeshUp hält sonst keine). */
    private suspend fun releaseStalePermissions() {
        val folder = prefs.current().folderUri
        val resolver = context.contentResolver
        resolver.persistedUriPermissions.filter { it.uri.toString() != folder }.forEach {
            runCatching { resolver.releasePersistableUriPermission(it.uri, PERMISSIONS) }
        }
    }

    /** Verständlicher Text und ob ein neuer Versuch später lohnt. */
    private fun describe(e: Throwable, automatic: Boolean): BackupFailure {
        val detail = e.localizedMessage ?: e.javaClass.simpleName
        return when {
            e is BackupFailure -> e
            // Ordner gelöscht, Speicherkarte weg, Berechtigung entzogen: der Nutzer muss neu wählen.
            automatic && (e is SecurityException || e is FileNotFoundException || e is IllegalArgumentException) ->
                BackupFailure(Strings.get(R.string.backup_error_folder), retry = false)
            e is IOException -> BackupFailure(Strings.get(R.string.backup_error_write, detail), retry = true)
            else -> BackupFailure(Strings.get(R.string.backup_error_write, detail), retry = false)
        }
    }

    // ---------------------------------------------------------------- Planung

    /** Job im JobScheduler passend zu den Einstellungen anlegen, ändern oder entfernen. */
    private suspend fun schedule() {
        val s = prefs.current()
        val jobs = context.getSystemService(JobScheduler::class.java) ?: return
        if (!s.autoReady) {
            if (jobs.getPendingJob(JOB_ID) != null) {
                jobs.cancel(JOB_ID)
                Log.i(TAG, "Automatisches Backup aus")
            }
            return
        }
        val period = s.frequency.periodMillis
        if (jobs.getPendingJob(JOB_ID)?.intervalMillis == period) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, BackupJobService::class.java))
            .setPeriodic(period, s.frequency.flexMillis)
            .setPersisted(true)
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()
        val result = jobs.schedule(job)
        Log.i(TAG, "Automatisches Backup alle ${s.frequency.days} Tage geplant: ${result == JobScheduler.RESULT_SUCCESS}")
    }

    private companion object {
        const val TAG = "Backup"
        const val JOB_ID = 0x62616b75 // „baku“
        const val TAG_FILE = "backup.tag"
        const val MIME = "application/octet-stream"
        const val PERMISSIONS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
