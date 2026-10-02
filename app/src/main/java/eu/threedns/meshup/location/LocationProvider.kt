package eu.threedns.meshup.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Standort direkt über den `LocationManager` — ohne Google Play Services, damit es
 * auch auf LineageOS & Co. läuft. Ab Android 12 über den Fused-Provider des Systems,
 * davor über GPS oder, falls das aus ist, über das Netzwerk.
 */
class LocationProvider(context: Context) {
    private val appContext = context.applicationContext
    private val manager: LocationManager? = appContext.getSystemService(LocationManager::class.java)

    /** Für den Berechtigungsdialog; eine der beiden genügt. */
    val requiredPermissions: Array<String> = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
    )

    /** Genauer oder ungefährer Standort erlaubt? */
    fun hasPermission(): Boolean = requiredPermissions.any { granted(it) }

    /** Sind die Standortdienste des Geräts eingeschaltet? */
    fun isEnabled(): Boolean = manager?.let { LocationManagerCompat.isLocationEnabled(it) } == true

    /**
     * Eine frische Messung, höchstens [timeoutMs] lang. Klappt das nicht, die jüngste
     * bekannte Position irgendeines Providers, sofern sie höchstens 2 Minuten alt ist.
     * null ohne Berechtigung oder ohne brauchbaren Standort.
     */
    @SuppressLint("MissingPermission")
    suspend fun current(timeoutMs: Long = 15_000): Location? {
        val lm = manager ?: return null
        if (!hasPermission()) return null
        // Erste Position mit hoher Genauigkeit: Die Einzelabfrage des Systems nutzt die mittlere
        // Stufe und schaltet dann oft kein GPS ein — drinnen oder ohne WLAN-Ortung kommt so nichts.
        val fresh = withTimeoutOrNull(timeoutMs) { updates(minIntervalMs = 1_000, minDistanceM = 0f).firstOrNull() }
            ?: bestProvider(lm)?.let { provider -> withTimeoutOrNull(2_000) { measure(lm, provider) } }
        return fresh ?: lastKnown(lm)
    }

    /**
     * Fortlaufende Positionen für den Live-Standort: höchstens alle [minIntervalMs] und
     * erst nach [minDistanceM] Metern Bewegung. Ohne Berechtigung endet der Flow sofort
     * ohne Wert; beim Abbrechen des Sammelns werden die Updates abbestellt.
     */
    @SuppressLint("MissingPermission")
    fun updates(minIntervalMs: Long, minDistanceM: Float): Flow<Location> = callbackFlow {
        val lm = manager
        val provider = if (lm != null && hasPermission()) bestProvider(lm) else null
        if (lm == null || provider == null) {
            close()
            return@callbackFlow
        }
        val request = LocationRequestCompat.Builder(minIntervalMs)
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
            .setMinUpdateDistanceMeters(minDistanceM)
            .build()
        val listener = LocationListenerCompat { trySend(it) }
        try {
            LocationManagerCompat.requestLocationUpdates(lm, provider, request, listener, Looper.getMainLooper())
        } catch (e: RuntimeException) {
            // Berechtigung gerade entzogen oder Provider verschwunden.
            Log.w(TAG, "Standort-Updates über $provider nicht möglich", e)
            close()
        }
        awaitClose { LocationManagerCompat.removeUpdates(lm, listener) }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    private fun bestProvider(lm: LocationManager): String? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.hasProvider(LocationManager.FUSED_PROVIDER) ->
            LocationManager.FUSED_PROVIDER
        // Vor Android 12 verlangt GPS die genaue Standortberechtigung.
        granted(Manifest.permission.ACCESS_FINE_LOCATION) && lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ->
            LocationManager.GPS_PROVIDER
        LocationManagerCompat.hasProvider(lm, LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
        else -> null
    }

    /** Einzelmessung; ein Abbruch der Coroutine (auch per Timeout) bricht die Messung ab. */
    @SuppressLint("MissingPermission")
    private suspend fun measure(lm: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            try {
                LocationManagerCompat.getCurrentLocation(lm, provider, signal, ContextCompat.getMainExecutor(appContext)) { location ->
                    if (cont.isActive) cont.resume(location)
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "Standort über $provider nicht möglich", e)
                if (cont.isActive) cont.resume(null)
            }
        }

    @SuppressLint("MissingPermission")
    private fun lastKnown(lm: LocationManager): Location? {
        val now = SystemClock.elapsedRealtimeNanos()
        return lm.allProviders
            // Vor Android 12 werfen GPS und „passive“ ohne genaue Berechtigung.
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { now - it.elapsedRealtimeNanos <= MAX_LAST_KNOWN_AGE_NANOS }
            .maxByOrNull { it.elapsedRealtimeNanos }
    }

    companion object {
        private const val TAG = "LocationProvider"

        /** Ältere Positionen taugen nicht mehr als „aktueller Standort“. */
        private val MAX_LAST_KNOWN_AGE_NANOS = TimeUnit.MINUTES.toNanos(2)
    }
}
