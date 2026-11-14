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
 *
 * Dazu die Sitzung der gesperrten Chats ([chatsUnlocked], data.ChatLocks): Nach dem Ausweisen (oder dem Geheimcode in der Suche)
 * sind sie offen, bis die App in den Hintergrund geht – wie bei WhatsApp ohne Frist, nur ein Abstecher in Galerie, Kamera oder
 * Teilen zählt nicht (höchstens [EXTERNAL_GRACE_MS]). Das gilt auch ohne App-Sperre.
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

    private val _chatsUnlocked = MutableStateFlow(false)

    /** Gesperrte Chats gerade offen ([unlockChats]) – bis die App in den Hintergrund geht. */
    val chatsUnlocked: StateFlow<Boolean> = _chatsUnlocked.asStateFlow()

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

    /**
     * Während der Abfrage in den Hintergrund gegangen, seit wann; 0 = nicht. Meist ist das nur der PIN-Bildschirm – wer die
     * App dabei aber wirklich verlässt (Home), darf sie später nicht offen vorfinden ([onPromptFinished], [onForeground]).
     */
    private var leftDuringPrompt = 0L

    /** Wann eine Abfrage scheiterte, während die App im Hintergrund war; 0 = nicht. */
    private var promptFailedAt = 0L

    /** Die App ist nicht mehr zu sehen (ProcessLifecycleOwner: onStop). */
    fun onBackground() {
        if (authenticating) {
            if (leftDuringPrompt == 0L) leftDuringPrompt = clock()
            return
        }
        val now = clock()
        promptFailedAt = 0
        backgroundSince = now
        // Gesperrte Chats: sofort wieder zu – außer bei einem Abstecher, den die App selbst geöffnet hat.
        if (!recentExternal(now)) _chatsUnlocked.value = false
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
        val failedAt = promptFailedAt
        promptFailedAt = 0
        if (authenticating) {
            // Zurück vom PIN-Bildschirm, das Ergebnis kommt gleich: kein Verlassen.
            leftDuringPrompt = 0
            return
        }
        if (since == 0L) return
        if (failedAt != 0L) {
            // Abfrage im Hintergrund gescheitert: Gleich danach zurück ist der abgebrochene PIN-Bildschirm – kein Verlassen.
            // Sonst war man wirklich weg; die gesperrten Chats gehen zu (wie in onBackground), die Sperre richtet sich nach der Frist.
            if (clock() - failedAt < PROMPT_RETURN_MS) return
            _chatsUnlocked.value = false
        }
        if (external && clock() - since >= EXTERNAL_GRACE_MS) _chatsUnlocked.value = false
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
        leftDuringPrompt = 0
        promptFailedAt = 0
    }

    /**
     * Abfrage vorbei; [success] = ausgewiesen. Gescheitert bzw. abgebrochen, während die App im Hintergrund war (etwa Home
     * während der Abfrage): Sie gilt seit dem Verlassen als im Hintergrund – sonst bliebe sie beliebig lange offen.
     */
    fun onPromptFinished(success: Boolean) {
        authenticating = false
        val left = leftDuringPrompt
        leftDuringPrompt = 0
        if (!success && left != 0L) {
            backgroundSince = left
            promptFailedAt = clock()
            return
        }
        backgroundSince = 0
        if (success) _locked.value = false
    }

    /** Gesperrte Chats öffnen – nach dem Ausweisen ([LockPrompt]) bzw. mit dem richtigen Geheimcode. */
    fun unlockChats() {
        _chatsUnlocked.value = true
    }

    /** Gesperrte Chats wieder schließen (etwa „Sperren“ in ihrer Liste). */
    fun lockChats() {
        _chatsUnlocked.value = false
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

        /** So kurz nach einer im Hintergrund gescheiterten Abfrage gilt die Rückkehr als abgebrochener PIN-Bildschirm. */
        const val PROMPT_RETURN_MS = 5_000L
    }
}
