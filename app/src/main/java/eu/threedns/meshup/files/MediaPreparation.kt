package eu.threedns.meshup.files

import android.app.Notification
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.Broadcasts
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.files.PreparationProgress.Kind
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Videos umwandeln und große Dateien zum Senden vorbereiten (Blöcke, Hashes, Verschlüsselung), ohne dass Android
 * die App dabei beendet: Verlässt man sie oder geht der Bildschirm aus, friert Android sie sonst ein oder beendet
 * sie – das Video käme nie an.
 *
 * Alles, was spürbar dauern kann, meldet sich hier an: ein Teil ([item] – Video, Datei, Status-Video, im
 * ChatRepository bzw. StoryRepository) oder ein Vorgang aus mehreren Teilen ([batch] – Album, Teilen an mehrere
 * Chats, mehrere Dateien vom Computer; „2 von 5“). Solange etwas läuft, hält ein Partial-WakeLock mit Zeitlimit die
 * CPU wach. Läuft es länger als [PreparationProgress.SHOW_AFTER_MS], startet der [MediaPreparationService]
 * (Vordergrunddienst) mit der Benachrichtigung „Video wird vorbereitet … 45 %“ und „Abbrechen“; ist alles fertig,
 * verschwindet sie. Abgebrochen wird über den Coroutine-Job des Vorgangs ([PreparationJobs]): Videos und Dateien
 * bleiben dann als „nicht gesendet“ im Chat (ChatRepository.keepUnsent), mit „Erneut senden“.
 *
 * Darf der Dienst nicht starten (aus dem Hintergrund ohne Ausnahme, oder Zeitlimit ab Android 15 aufgebraucht),
 * läuft die Arbeit trotzdem weiter – mit WakeLock und derselben Benachrichtigung ohne Dienst; den Prozess hält dann
 * nur, was ihn sonst hält (etwa der Verbindungsdienst). Kommt die App nach vorn, wird der Dienst nachgeholt
 * ([onAppForeground]).
 */
class MediaPreparation(
    private val context: Context,
    scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val db: AppDatabase,
) {
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private val _changes = MutableStateFlow(0L)

    /** Zählt jede Änderung (Start, Fortschritt, Ende) – dazu liest die Karte im Chat [progressIn]. */
    val changes: StateFlow<Long> = _changes.asStateFlow()

    private val jobs = PreparationJobs(SystemClock::elapsedRealtime) {
        kick.trySend(Unit)
        _changes.update { it + 1 }
    }
    private val notifications = PreparationNotifications(context)
    private val names = HashMap<String, String?>()

    private val _active = MutableStateFlow(false)

    /** Ist die Benachrichtigung zu sehen? Der [MediaPreparationService] beendet sich, sobald das false wird. */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    /** Läuft gerade etwas – auch, wenn die Benachrichtigung (noch) nicht zu sehen ist. */
    val busy: Boolean get() = jobs.busy

    /**
     * Alles fertig (auch abgebrochen): Die Nachrichten liegen versiegelt im Postausgang. Kommt, solange der
     * Vordergrunddienst noch läuft – wer jetzt die Verbindungen weckt, darf das auch aus dem Hintergrund.
     */
    @Volatile var onFinished: (() -> Unit)? = null

    @Volatile private var notice: PreparationNotice? = null

    /** Dienst angefordert bzw. im Vordergrund – dann gehört die Benachrichtigung ihm. */
    @Volatile private var serviceRequested = false

    /** Start verweigert oder Zeitlimit erreicht: erst wieder versuchen, wenn die App vorn ist. */
    @Volatile private var serviceBlocked = false

    private var wakeLock: PowerManager.WakeLock? = null
    private var wakeSince = 0L

    init {
        // Reste eines beendeten Prozesses (ohne Dienst gepostet) gleich weg.
        notifications.cancel()
        scope.launch { loop() }
    }

    /** Siehe [PreparationJobs.item]. */
    suspend fun <T> item(kind: Kind, conversationId: String?, block: suspend (report: (Float) -> Unit) -> T): T =
        jobs.item(kind, conversationId, block)

    /** Siehe [PreparationJobs.batch]. */
    suspend fun <T> batch(kind: Kind, conversationId: String?, total: Int, chats: Int = 1, block: suspend (PreparationJobs.Batch) -> T): T =
        jobs.batch(kind, conversationId, total, chats, block)

    /** „Abbrechen“ in der Benachrichtigung: alles, was gerade vorbereitet wird. */
    fun cancelAll() {
        Log.i(TAG, "Abgebrochen: ${jobs.cancelAll()} Vorgang/Vorgänge")
    }

    /** Was gerade für Chat [conversationId] vorbereitet wird (siehe [PreparationJobs.summaryFor]); null, wenn nichts. */
    fun progressIn(conversationId: String): PreparationProgress.Summary? = jobs.summaryFor(conversationId)

    /** ✕ an der Karte im Chat, wenn der Chat den Vorgang nicht selbst gestartet hat: nur, was für ihn läuft. */
    fun cancel(conversationId: String) {
        Log.i(TAG, "Im Chat abgebrochen: ${jobs.cancel(conversationId)} Vorgang/Vorgänge")
    }

    /** App vorn: Vordergrunddienst nachholen, falls er vorhin nicht starten durfte. */
    fun onAppForeground() {
        serviceBlocked = false
        if (_active.value && !serviceRequested) {
            startService()
            kick.trySend(Unit)
        }
    }

    /** Benachrichtigung für startForeground() – die aktuelle, sonst eine allgemeine. */
    internal fun foregroundNotification(deferred: Boolean): Notification =
        notifications.build(notice ?: PreparationNotice(Strings.get(R.string.mediaprep_media), null, 0, null), plain = false, deferred = deferred)

    /** startForeground() verweigert: ohne Dienst weiter, die Benachrichtigung zeigen wir selbst (mit Verfallszeit). */
    internal fun onServiceDenied() {
        serviceRequested = false
        serviceBlocked = true
        if (_active.value) notice?.let { notifications.post(notifications.build(it, plain = true)) }
        kick.trySend(Unit)
    }

    /** Zeitlimit des Diensttyps (ab Android 15): ohne Dienst weiter, die Benachrichtigung bleibt (abgelöst). */
    internal fun onServiceTimeout() {
        serviceRequested = false
        serviceBlocked = true
        kick.trySend(Unit)
    }

    /** Dienst beendet – nach getaner Arbeit; ein schon wieder angeforderter neuer bleibt angefordert. */
    internal fun onServiceStopped() {
        if (!_active.value) serviceRequested = false
    }

    /** Der Dienst hat seine Benachrichtigung entfernt: jetzt auch die Zusammenfassung. */
    internal fun onServiceFinished() {
        if (!_active.value) notifications.cancel()
    }

    /** Wertet aus, was läuft: WakeLock, ab wann sichtbar, Benachrichtigung (gedrosselt), Dienst starten und beenden. */
    private suspend fun loop() {
        var posted: PreparationNotice? = null
        var postedPlain = false
        var lastPost = 0L
        var lastSummary = 0L
        var since = 0L
        while (true) {
            try {
                val summary = jobs.summary()
                val now = SystemClock.elapsedRealtime()
                if (summary == null) {
                    if (since > 0) {
                        Log.i(TAG, "Vorbereiten fertig nach ${now - since} ms" + if (posted != null) " (mit Benachrichtigung)" else "")
                        runCatching { onFinished?.invoke() }.onFailure { Log.w(TAG, "Nach dem Vorbereiten", it) }
                    }
                    since = 0
                    if (posted != null || _active.value) {
                        // Erst nach dem letzten Posten. Mit Dienst entfernt der seine Benachrichtigung und danach die
                        // Zusammenfassung (onServiceFinished), ohne Dienst tun wir es.
                        val withService = serviceRequested
                        serviceRequested = false
                        _active.value = false
                        if (!withService) notifications.cancel()
                        posted = null
                        notice = null
                        names.clear()
                    }
                    releaseWakeLock()
                    kick.receive()
                    continue
                }
                if (since == 0L) since = summary.startedAt
                holdWakeLock(now)
                // Einmal zu sehen, bleibt sie bis zum Ende.
                val hidden = if (_active.value) 0 else PreparationProgress.hiddenFor(summary, now)
                if (hidden > 0) {
                    withTimeoutOrNull(hidden) { kick.receive() }
                    continue
                }
                val next = render(summary)
                val plain = !serviceRequested
                if (next != posted || plain != postedPlain) {
                    val wait = lastPost + UPDATE_MS - now
                    if (posted != null && wait > 0) {
                        withTimeoutOrNull(wait) { kick.receive() }
                        continue
                    }
                    notice = next
                    // Zusammenfassung zuerst (sonst bündelt Android 16 für einen Moment selbst), ab und zu aufgefrischt.
                    if (posted == null || now - lastSummary > SUMMARY_REFRESH_MS) {
                        notifications.postSummary(next)
                        lastSummary = now
                    }
                    if (!_active.value) {
                        _active.value = true
                        Log.i(TAG, "Benachrichtigung nach ${now - summary.startedAt} ms")
                        // Der Dienst postet sie mit startForeground(); verweigert, zeigen wir sie selbst.
                        if (!startService()) notifications.post(notifications.build(next, plain = true))
                    } else {
                        notifications.post(notifications.build(next, plain))
                    }
                    posted = next
                    postedPlain = !serviceRequested
                    lastPost = now
                }
                kick.receive()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Benachrichtigung des Vorbereitens", e)
                kick.receive()
            }
        }
    }

    private fun startService(): Boolean {
        if (serviceRequested) return true
        if (serviceBlocked) return false
        serviceRequested = MediaPreparationService.start(context)
        if (serviceRequested) Log.i(TAG, "Vordergrunddienst gestartet") else serviceBlocked = true
        return serviceRequested
    }

    private suspend fun render(s: PreparationProgress.Summary): PreparationNotice {
        val hidden = settings.settings.value.hideNotificationContent
        val name = if (hidden) null else s.conversationId?.let { chatName(it) }
        return PreparationNotice(
            title = PreparationProgress.title(s, AppTexts),
            text = PreparationProgress.text(s, name, hidden, AppTexts),
            percent = s.percent,
            conversationId = s.conversationId,
        )
    }

    private suspend fun chatName(conversationId: String): String? {
        // Gesperrter Chat (data.ChatLocks): ohne Namen – auch beim Exportieren und Vorbereiten von Videos für ihn.
        if (runCatching { db.conversations().isLocked(conversationId) }.getOrNull() == true) return null
        if (names.containsKey(conversationId)) return names[conversationId]
        val name = runCatching {
            val conv = db.conversations().get(conversationId) ?: return@runCatching null
            when (conv.type) {
                ConversationType.GROUP -> conv.title ?: Strings.get(R.string.data_group)
                ConversationType.BROADCAST -> Broadcasts.title(conv.title, db.groups().members(conv.id).size)
                else -> conv.peerKey?.let { db.contacts().get(it)?.displayName() ?: ChatRepository.fallbackName(it) }
            }
        }.getOrNull()
        names[conversationId] = name
        return name
    }

    private fun holdWakeLock(now: Long) {
        val lock = wakeLock ?: context.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MeshUp:MediaPreparation")
            ?.apply { setReferenceCounted(false) }
            ?.also { wakeLock = it }
            ?: return
        // Zeitlimit als Sicherheitsnetz; solange Fortschritt kommt, wird es verlängert.
        if (!lock.isHeld || now - wakeSince > WAKE_REFRESH_MS) {
            lock.acquire(WAKE_TIMEOUT_MS)
            wakeSince = now
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
    }

    private companion object {
        const val TAG = "MediaPreparation"

        /**
         * Höchstens einmal je Sekunde posten: Android verwirft zu häufige Aktualisierungen, und jede kann einen Tipp auf
         * „Abbrechen“ verschlucken, der gerade in sie fällt (im Emulator gesehen, bei zweimal je Sekunde).
         */
        const val UPDATE_MS = 1_000L

        /** Die Zusammenfassung verfällt nach zehn Minuten ohne Auffrischung (Prozess beendet) – so oft auffrischen. */
        const val SUMMARY_REFRESH_MS = 60_000L
        const val WAKE_TIMEOUT_MS = 30 * 60_000L
        const val WAKE_REFRESH_MS = 5 * 60_000L
    }
}
