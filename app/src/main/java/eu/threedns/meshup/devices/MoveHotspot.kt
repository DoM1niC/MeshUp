package eu.threedns.meshup.devices

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Hotspot für den Konto-Umzug, wenn beide Handys kein gemeinsames WLAN haben: Das neue Handy öffnet einen eigenen
 * (LocalOnlyHotspot – nur für diese App, ohne Internet, kein Eingriff in die Hotspot-Einstellungen), Name und Passwort stehen
 * im QR-Code ([MoveCode.hotspot]). Das alte Handy bittet Android, sich damit zu verbinden ([Join], WifiNetworkSpecifier –
 * Android fragt einmal nach) und wählt über diese Verbindung, ohne sein übriges Netz umzustellen.
 */
class MoveHotspot(private val context: Context) {
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)

    @Volatile
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    /** Warum kein Hotspot aufging. */
    enum class Problem { PERMISSION, LOCATION_OFF, INCOMPATIBLE, NO_CHANNEL, TETHERING, FAILED }

    sealed interface Result {
        data class Open(val hotspot: MoveCode.Hotspot) : Result
        data class Failed(val problem: Problem) : Result
    }

    /** Berechtigungen, die das Öffnen braucht. */
    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun permitted(): Boolean = permissions().all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    val isOpen: Boolean get() = reservation != null

    /** Hotspot öffnen (höchstens [OPEN_TIMEOUT_MS]); ist er schon offen, dessen Angaben. */
    @SuppressLint("MissingPermission")
    suspend fun open(): Result {
        if (wifi == null) return Result.Failed(Problem.FAILED)
        if (!permitted()) return Result.Failed(Problem.PERMISSION)
        // Bis Android 12 verlangt LocalOnlyHotspot zusätzlich eingeschalteten Standort.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val lm = context.getSystemService(LocationManager::class.java)
            if (lm != null && !lm.isLocationEnabled) return Result.Failed(Problem.LOCATION_OFF)
        }
        reservation?.let { r -> describe(r)?.let { return Result.Open(it) } }
        val asked = generation
        return withTimeoutOrNull(OPEN_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val callback = object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                        val info = describe(r)
                        // Inzwischen geschlossen (Seite verlassen): nicht offen lassen.
                        if (info == null || asked != generation) {
                            r.close()
                            if (cont.isActive) cont.resume(Result.Failed(Problem.FAILED))
                            return
                        }
                        reservation = r
                        if (cont.isActive) cont.resume(Result.Open(info)) else close()
                    }

                    override fun onStopped() {
                        reservation = null
                        onStopped?.invoke()
                    }

                    override fun onFailed(reason: Int) {
                        Log.w(TAG, "Hotspot nicht geöffnet: $reason")
                        val problem = when (reason) {
                            ERROR_INCOMPATIBLE_MODE -> Problem.INCOMPATIBLE
                            ERROR_NO_CHANNEL -> Problem.NO_CHANNEL
                            ERROR_TETHERING_DISALLOWED -> Problem.TETHERING
                            else -> Problem.FAILED
                        }
                        if (cont.isActive) cont.resume(Result.Failed(problem))
                    }
                }
                runCatching { wifi.startLocalOnlyHotspot(callback, Handler(Looper.getMainLooper())) }
                    .onFailure {
                        Log.w(TAG, "startLocalOnlyHotspot", it)
                        if (cont.isActive) cont.resume(Result.Failed(if (it is SecurityException) Problem.PERMISSION else Problem.FAILED))
                    }
            }
        } ?: Result.Failed(Problem.FAILED)
    }

    /** Android hat den Hotspot beendet (nicht wir). */
    @Volatile
    var onStopped: (() -> Unit)? = null

    @Volatile
    private var generation = 0

    fun close() {
        generation++
        reservation?.let { runCatching { it.close() } }
        reservation = null
    }

    @Suppress("DEPRECATION")
    private fun describe(r: WifiManager.LocalOnlyHotspotReservation): MoveCode.Hotspot? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val c = r.softApConfiguration
            val ssid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) c.wifiSsid?.bytes?.decodeToString() else c.ssid
            val pass = c.passphrase
            if (ssid.isNullOrEmpty() || pass.isNullOrEmpty()) return null
            MoveCode.Hotspot(ssid, pass, wpa3 = c.securityType == SoftApConfiguration.SECURITY_TYPE_WPA3_SAE)
        } else {
            val c = r.wifiConfiguration ?: return null
            val ssid = c.SSID?.removeSurrounding("\"")
            val pass = c.preSharedKey?.removeSurrounding("\"")
            if (ssid.isNullOrEmpty() || pass.isNullOrEmpty()) return null
            MoveCode.Hotspot(ssid, pass)
        }
    }.onFailure { Log.w(TAG, "Hotspot-Angaben", it) }.getOrNull()

    /**
     * Altes Handy: mit dem Hotspot aus dem Code verbinden. [onNetwork] kommt, sobald die Verbindung steht (über dieses Netz
     * wählen: Network.socketFactory); [release] gibt sie wieder frei – erst nach dem Umzug, sonst trennt Android sie.
     */
    class Join(context: Context) {
        private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

        @Volatile
        private var callback: ConnectivityManager.NetworkCallback? = null

        @Volatile
        var network: Network? = null
            private set

        fun request(hotspot: MoveCode.Hotspot, onNetwork: (Network) -> Unit, onUnavailable: () -> Unit) {
            val cm = cm ?: return onUnavailable()
            release()
            val spec = WifiNetworkSpecifier.Builder().setSsid(hotspot.ssid).apply {
                if (hotspot.wpa3) setWpa3Passphrase(hotspot.passphrase) else setWpa2Passphrase(hotspot.passphrase)
            }.build()
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(spec)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) {
                    network = n
                    onNetwork(n)
                }

                override fun onLost(n: Network) {
                    if (network == n) network = null
                }

                override fun onUnavailable() = onUnavailable()
            }
            callback = cb
            runCatching { cm.requestNetwork(request, cb, JOIN_TIMEOUT_MS) }.onFailure {
                Log.w(TAG, "Hotspot verbinden", it)
                callback = null
                onUnavailable()
            }
        }

        fun release() {
            callback?.let { cb -> runCatching { cm?.unregisterNetworkCallback(cb) } }
            callback = null
            network = null
        }
    }

    private companion object {
        const val TAG = "MoveHotspot"
        const val OPEN_TIMEOUT_MS = 20_000L

        /** Android zeigt „Mit Gerät verbinden?“ – so lange darf man sich Zeit lassen. */
        const val JOIN_TIMEOUT_MS = 120_000
    }
}
