package eu.threedns.meshup.push

import android.content.Context
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.security.SecureRandom
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Zugang zu FCM – echt über Firebase oder (nur Debug-Builds) nachgestellt für den Emulator. */
interface FcmBackend {
    /** Für diese Variante eingerichtet (google-services.json mit passendem Client)? */
    val configured: Boolean

    /** Eingerichtet und Google-Play-Dienste (oder microG) vorhanden – nur dann bietet MeshUp FCM an. */
    fun available(): Boolean

    /** Token holen; schaltet die automatische Erneuerung ein. Wirft, wenn es nicht geht (z. B. SERVICE_NOT_AVAILABLE). */
    suspend fun token(): String

    /** Token bei Google löschen und die automatische Erneuerung ausschalten. */
    suspend fun delete()
}

/**
 * Firebase Messaging. Firebase startet erst hier – also erst nach der Einwilligung – von Hand mit den
 * Angaben aus [FcmConfig]; FirebaseInitProvider ist aus dem Manifest entfernt, die automatische
 * Token-Erzeugung per Manifest aus. Ohne Play-Dienste wird Firebase gar nicht erst angefasst
 * ([available]); scheitert der Abruf trotzdem (microG ohne Cloud Messaging, alte Play-Dienste), wirft
 * [token] – MeshUp zeigt dann „fehlgeschlagen“ und fällt auf ntfy bzw. den Vordergrunddienst zurück.
 *
 * Bewusst getToken()/deleteToken()/onNewToken(), obwohl firebase-messaging 25 sie als veraltet markiert:
 * Die Nachfolger register()/unregister()/onRegistered() müssen per Manifest eingeschaltet werden, schalten
 * getToken() dann ab und brauchen Play-Dienste ab Woche 12/2026 – mit älteren Play-Diensten und mit
 * microG ginge FCM damit gar nicht mehr.
 */
class FirebaseFcmBackend(private val context: Context) : FcmBackend {
    override val configured: Boolean get() = FcmConfig.configured

    override fun available(): Boolean = configured && FcmConfig.playServicesInstalled(context)

    private fun messaging(): FirebaseMessaging {
        synchronized(this) {
            if (FirebaseApp.getApps(context).isEmpty()) FirebaseApp.initializeApp(context, FcmConfig.options())
        }
        return FirebaseMessaging.getInstance()
    }

    @Suppress("DEPRECATION") // siehe Klassenbeschreibung
    override suspend fun token(): String = withContext(Dispatchers.IO) {
        if (!available()) throw IOException("FCM nicht verfügbar")
        val messaging = messaging()
        messaging.isAutoInitEnabled = true
        withTimeout(TIMEOUT_MS) { messaging.token.await() }
    }

    @Suppress("DEPRECATION") // siehe Klassenbeschreibung
    override suspend fun delete() = withContext(Dispatchers.IO) {
        // Ohne Einrichtung oder Play-Dienste gibt es kein Token, das zu löschen wäre – Firebase bleibt dann unberührt.
        if (!available()) return@withContext
        val messaging = messaging()
        messaging.isAutoInitEnabled = false
        withTimeout(TIMEOUT_MS) { messaging.deleteToken().await() }
        Unit
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}

/** Task der Play-Dienste als suspend-Aufruf (ohne zusätzliche Bibliothek). */
private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        if (task.isSuccessful) {
            @Suppress("UNCHECKED_CAST")
            cont.resume(task.result as T)
        } else {
            cont.resumeWithException(task.exception ?: IOException("FCM-Aufruf fehlgeschlagen"))
        }
    }
}

/**
 * Nur Debug-Builds: FCM nachstellen, wo es kein echtes gibt (Emulator ohne Play-Dienste, Build ohne
 * google-services.json). Eingeschaltet und gesteuert per adb über FcmDebugReceiver (src/debug); das Token
 * kommt von dort oder wird hier zufällig erzeugt. In Release-Builds nie benutzt (BuildConfig.DEBUG).
 */
class SimulatedFcmBackend(private val context: Context) : FcmBackend {
    override val configured: Boolean get() = true

    override fun available(): Boolean = true

    override suspend fun token(): String {
        FcmDebug.token(context)?.let { return it }
        val bytes = ByteArray(48).also { SecureRandom().nextBytes(it) }
        val token = "debugfcm:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        FcmDebug.setToken(context, token)
        Log.i("Push", "FCM (nachgestellt): neues Token ${token.take(16)}…")
        return token
    }

    override suspend fun delete() {
        FcmDebug.setToken(context, null)
        Log.i("Push", "FCM (nachgestellt): Token gelöscht")
    }
}

/** Zustand der FCM-Nachstellung (nur Debug-Builds), getrennt von den echten Einstellungen. */
object FcmDebug {
    private const val PREFS = "fcm_debug"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun simulated(context: Context): Boolean = prefs(context).getBoolean("simulated", false)

    fun setSimulated(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("simulated", on).apply()
    }

    fun token(context: Context): String? = prefs(context).getString("token", null)

    fun setToken(context: Context, token: String?) {
        prefs(context).edit().apply { if (token != null) putString("token", token) else remove("token") }.apply()
    }
}
