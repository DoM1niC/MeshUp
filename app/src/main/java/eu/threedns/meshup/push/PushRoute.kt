package eu.threedns.meshup.push

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Über welchen Weg MeshUp geweckt wird – rein, ohne Android (getestet). */
object PushRoute {
    enum class Via { NONE, UNIFIED_PUSH, FCM }

    /**
     * Rangfolge: ntfy (ein UnifiedPush-Verteiler ist installiert bzw. gewählt) vor FCM (eingewilligt und
     * Play-Dienste da) vor nichts. Schlägt die Anmeldung beim Verteiler fehl, springt FCM ein, solange
     * ntfy keine Adresse liefert; ohne FCM bleibt es bei ntfy mit „fehlgeschlagen“.
     */
    fun choose(unifiedPush: Boolean, unifiedPushFailed: Boolean, fcmConsent: Boolean, fcmAvailable: Boolean): Via = when {
        unifiedPush && !unifiedPushFailed -> Via.UNIFIED_PUSH
        fcmConsent && fcmAvailable -> Via.FCM
        unifiedPush -> Via.UNIFIED_PUSH
        else -> Via.NONE
    }
}

/**
 * Das FCM-Token dieses Geräts: holen, daraus die Push-Adresse bilden, wieder löschen. Ob ein Token
 * existiert, steht in [held] (DataStore) – gelöscht wird nur dann, so wird Firebase ohne Einwilligung nie
 * gestartet. Hat das Löschen keinen Erfolg (offline), bleibt [held] gesetzt und der nächste Abgleich
 * versucht es wieder. Aufrufe laufen nacheinander (Einschalten und Ausschalten kurz hintereinander).
 */
class FcmRegistration(
    private val backend: () -> FcmBackend,
    private val gateway: String,
    private val held: suspend () -> Boolean,
    private val setHeld: suspend (Boolean) -> Unit,
) {
    sealed interface Result {
        data class Ok(val address: String) : Result
        data class Failed(val reason: String) : Result
    }

    private val lock = Mutex()

    /** Token holen (startet die automatische Erneuerung) und die Adresse <gateway>/<token> bilden. */
    suspend fun start(): Result = lock.withLock {
        val token = try {
            backend().token()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withLock Result.Failed(e.message ?: e.javaClass.simpleName)
        }
        setHeld(true)
        addressFor(token)?.let { Result.Ok(it) } ?: Result.Failed("Token unbrauchbar")
    }

    /** Neues Token von FCM (Erneuerung): die Adresse dazu oder null, wenn es nicht taugt. */
    suspend fun onNewToken(token: String): String? = lock.withLock {
        setHeld(true)
        addressFor(token)
    }

    /**
     * Token löschen und die automatische Erneuerung aus – nur wenn eins da sein kann (oder [force]).
     * true = erledigt bzw. nichts zu tun.
     */
    suspend fun stop(force: Boolean = false): Boolean = lock.withLock {
        if (!force && !held()) return@withLock true
        try {
            backend().delete()
            setHeld(false)
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    fun addressFor(token: String): String? = FcmConfig.address(gateway, token)

    fun isAddress(url: String?): Boolean = FcmConfig.isAddress(gateway, url)
}
