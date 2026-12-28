package eu.threedns.meshup.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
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
import java.util.concurrent.TimeUnit

/**
 * Standort direkt über den `LocationManager` — ohne Google Play Services, damit es
 * auch auf LineageOS & Co. läuft. Ab Android 12 über den Fused-Provider des Systems,
 * davor über GPS und Netzwerk zugleich: das Netz liefert drinnen schnell einen groben
 * ersten Fix, GPS danach den genauen.
 */
class LocationProvider(context: Context) {
    private val appContext = context.applicationContext
    private val manager: LocationManager? = appContext.getSystemService(LocationManager::class.java)

    /**
     * Wie oft und wie aufwendig gemessen wird. [precise] = GPS bzw. hohe Genauigkeit,
     * sonst sparsam über WLAN und Mobilfunk.
     */
    data class Request(val intervalMs: Long, val minDistanceM: Float, val precise: Boolean)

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
     * Positionen für [request]: sofort die beste bekannte (höchstens 2 Minuten alt), danach
     * laufend frische Messungen. Gesiebt wird hier nicht – das machen [FixFilter] bzw.
     * [LiveTracker]. Ohne Berechtigung endet der Flow sofort; beim Abbrechen des Sammelns
     * werden die Updates abbestellt.
     */
    @SuppressLint("MissingPermission")
    fun locate(request: Request): Flow<Location> = callbackFlow {
        val lm = manager
        if (lm == null || !hasPermission()) {
            close()
            return@callbackFlow
        }
        lastKnown(lm)?.let { trySend(it) }
        val compat = LocationRequestCompat.Builder(request.intervalMs)
            .setQuality(
                if (request.precise) LocationRequestCompat.QUALITY_HIGH_ACCURACY else LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY,
            )
            .setMinUpdateDistanceMeters(request.minDistanceM)
            .build()
        // Je Provider ein eigener Listener: so lassen sie sich unabhängig an- und abmelden.
        val listeners = providersFor(lm, request.precise).mapNotNull { provider ->
            val listener = LocationListenerCompat { trySend(it) }
            try {
                LocationManagerCompat.requestLocationUpdates(lm, provider, compat, listener, Looper.getMainLooper())
                listener
            } catch (e: RuntimeException) {
                // Berechtigung gerade entzogen oder Provider verschwunden.
                Log.w(TAG, "Standort-Updates über $provider nicht möglich", e)
                null
            }
        }
        if (listeners.isEmpty()) close()
        awaitClose { listeners.forEach { LocationManagerCompat.removeUpdates(lm, it) } }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    private fun providersFor(lm: LocationManager, precise: Boolean): List<String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.hasProvider(LocationManager.FUSED_PROVIDER)) {
            // Der Fused-Provider wählt die Quellen selbst – passend zur Genauigkeit der Anfrage.
            return listOf(LocationManager.FUSED_PROVIDER)
        }
        // Vor Android 12 verlangt GPS die genaue Standortberechtigung.
        val gps = LocationManager.GPS_PROVIDER.takeIf {
            granted(Manifest.permission.ACCESS_FINE_LOCATION) && LocationManagerCompat.hasProvider(lm, it)
        }
        val network = LocationManager.NETWORK_PROVIDER.takeIf { LocationManagerCompat.hasProvider(lm, it) }
        return if (precise) listOfNotNull(gps, network) else listOfNotNull(network ?: gps)
    }

    /**
     * Beste bekannte Position aller Provider aus den letzten 2 Minuten: jünger ist besser,
     * außer sie ist viel ungenauer (eine Minute Alter wiegt etwa 600 m Genauigkeit auf).
     */
    @SuppressLint("MissingPermission")
    private fun lastKnown(lm: LocationManager): Location? {
        val now = SystemClock.elapsedRealtimeNanos()
        return lm.allProviders
            // Vor Android 12 werfen GPS und „passive“ ohne genaue Berechtigung.
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { now - it.elapsedRealtimeNanos in 0..MAX_LAST_KNOWN_AGE_NANOS }
            .minByOrNull { (now - it.elapsedRealtimeNanos) / 1e9 + it.toFix().radius / 10.0 }
    }

    companion object {
        private const val TAG = "LocationProvider"

        /** Ältere Positionen taugen nicht mehr als „aktueller Standort“. */
        private val MAX_LAST_KNOWN_AGE_NANOS = TimeUnit.MINUTES.toNanos(2)

        /** Standort senden: schnell und genau, solange der Bildschirm offen ist. */
        val PRECISE = Request(intervalMs = 2_000, minDistanceM = 0f, precise = true)

        /** Einmal ungefähr, für das Wetter: WLAN und Mobilfunk genügen. */
        val ROUGH = Request(intervalMs = 1_000, minDistanceM = 0f, precise = false)

        /** Eigener Punkt auf der Karte. */
        val MAP = Request(intervalMs = 5_000, minDistanceM = 5f, precise = true)

        /** Live-Standort unterwegs: GPS alle 10 s, ab 5 m Bewegung. */
        val LIVE_MOVING = Request(intervalMs = 10_000, minDistanceM = 5f, precise = true)

        /** Live-Standort im Stillstand: WLAN/Mobilfunk, nur noch als Bewegungsmelder. */
        val LIVE_STILL = Request(intervalMs = 30_000, minDistanceM = 10f, precise = false)
    }
}

/** Für [FixFilter] und [LiveTracker]: Messzeit seit Gerätestart, ohne Genauigkeit 0. */
fun Location.toFix(): Fix =
    Fix(latitude, longitude, if (hasAccuracy()) accuracy else 0f, elapsedRealtimeNanos / 1_000_000)
