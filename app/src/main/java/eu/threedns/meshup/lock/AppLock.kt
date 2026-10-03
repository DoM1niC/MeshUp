package eu.threedns.meshup.lock

import eu.threedns.meshup.data.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * App-Sperre: Nach dem Start und nach [AppSettings.appLockAfterMs] im Hintergrund zeigt MainActivity den
 * Sperrbildschirm, bis man sich mit Fingerabdruck, Gesicht oder Displaysperre ausweist ([LockPrompt]).
 * Anrufe (CallActivity) bleiben frei. Ein kurzer Abstecher in Galerie, Kamera oder einen Teilen-Dialog,
 * den die App selbst geöffnet hat, sperrt nicht. Ohne Displaysperre auf dem Gerät gibt es nichts zum
 * Ausweisen – dann sperrt sie gar nicht erst.
 */
class AppLock(
    private val settings: StateFlow<AppSettings>,
    scope: CoroutineScope,
    /** Uhr ohne Sprünge (elapsedRealtime). */
    private val clock: () -> Long,
    /** Hat das Gerät eine Displaysperre (PIN, Muster, Passwort)? */
    val deviceSecure: () -> Boolean,
) {
    private val _locked = MutableStateFlow(settings.value.appLock && deviceSecure())

    /** Sperrbildschirm zeigen? */
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** Seit wann die App im Hintergrund ist; 0 = im Vordergrund. */
    private var backgroundSince = 0L

    /** Wann die App zuletzt selbst eine fremde Activity geöffnet hat; 0 = nicht. */
    private var externalAt = 0L

    /**
     * Das System fragt gerade nach Fingerabdruck bzw. PIN. Für die PIN-Eingabe geht die App kurz in den
     * Hintergrund – das zählt nicht als Verlassen.
     */
    @Volatile var authenticating = false
        private set

    init {
        // Sperre ausgeschaltet → sofort offen.
        scope.launch {
            settings.map { it.appLock }.distinctUntilChanged().collect { if (!it) _locked.value = false }
        }
    }

    /** Die App ist nicht mehr zu sehen (ProcessLifecycleOwner: onStop). */
    fun onBackground() {
        if (authenticating) return
        val now = clock()
        backgroundSince = now
        val s = settings.value
        // „Sofort“: gleich sperren, damit beim Zurückkehren nichts aufblitzt.
        if (s.appLock && s.appLockAfterMs == 0L && !recentExternal(now)) lock()
    }

    /** Die App ist wieder zu sehen (ProcessLifecycleOwner: onStart). */
    fun onForeground() {
        val since = backgroundSince
        backgroundSince = 0
        val external = recentExternal(since)
        externalAt = 0
        if (authenticating || since == 0L) return
        val s = settings.value
        if (!s.appLock) return
        val after = if (external) maxOf(s.appLockAfterMs, EXTERNAL_GRACE_MS) else s.appLockAfterMs
        if (clock() - since >= after) lock()
    }

    /** Gleich öffnet die App selbst eine fremde Activity (Galerie, Kamera, Teilen …). */
    fun onExternalLaunch() {
        externalAt = clock()
    }

    /** Fingerabdruck bzw. PIN wird abgefragt ([LockPrompt]). */
    fun onPromptStarted() {
        authenticating = true
    }

    /** Abfrage vorbei; [success] = ausgewiesen. */
    fun onPromptFinished(success: Boolean) {
        authenticating = false
        backgroundSince = 0
        if (success) _locked.value = false
    }

    /** Displaysperre inzwischen entfernt: Ausweisen geht nicht mehr, also offen lassen. */
    fun unlockWithoutDeviceLock() {
        if (!deviceSecure()) _locked.value = false
    }

    private fun recentExternal(at: Long) = externalAt != 0L && at - externalAt in 0..EXTERNAL_WINDOW_MS

    private fun lock() {
        if (deviceSecure()) _locked.value = true
    }

    companion object {
        /** Sofort, nach einer Minute, nach einer halben Stunde – wie bei WhatsApp. */
        val AFTER_OPTIONS = listOf(0L, 60_000L, 30 * 60_000L)

        /** So kurz nach dem Öffnen einer fremden Activity gilt das Verlassen der App als Abstecher. */
        private const val EXTERNAL_WINDOW_MS = 5_000L

        /** So lange darf ein Abstecher dauern, ohne dass die App sperrt (mindestens). */
        const val EXTERNAL_GRACE_MS = 3 * 60_000L
    }
}
