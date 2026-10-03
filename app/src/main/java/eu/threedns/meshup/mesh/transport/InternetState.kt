package eu.threedns.meshup.mesh.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hat das Standardnetz Internet? „Ja“ nur mit NET_CAPABILITY_VALIDATED – Android hat die Verbindung
 * geprüft (kein Funkloch, kein Hotspot ohne Uplink, kein Anmeldeportal). Ohne das erreicht uns kein
 * Weckruf (ntfy wie FCM), siehe SleepPolicy. Der Rückruf bleibt für die Lebensdauer des Prozesses
 * angemeldet; er kostet nichts, solange sich am Netz nichts ändert.
 */
class InternetState(context: Context) {
    private val cm: ConnectivityManager? = context.getSystemService(ConnectivityManager::class.java)
    private val _online = MutableStateFlow(current())

    /** Standardnetz mit geprüftem Internet. */
    val online: StateFlow<Boolean> = _online.asStateFlow()

    init {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                _online.value = capabilities.hasValidatedInternet()
            }

            override fun onLost(network: Network) {
                // Kein Standardnetz mehr (activeNetwork zeigt hier oft noch das alte). Ein neues meldet sich
                // gleich mit onCapabilitiesChanged; den kurzen Wechsel überbrückt MeshController.
                _online.value = false
            }
        }
        runCatching { cm?.registerDefaultNetworkCallback(callback) }
            .onFailure { Log.w("Mesh", "Netzstatus nicht beobachtbar: ${it.message}") }
    }

    /** Jetzt nachsehen (etwa in einem Broadcast, bevor der Rückruf kam). */
    fun current(): Boolean = runCatching {
        val manager = cm ?: return false
        manager.getNetworkCapabilities(manager.activeNetwork)?.hasValidatedInternet() == true
    }.getOrDefault(false)

    /** Nach einem Wechsel erneut lesen (z. B. wenn ein Rückruf beim eingefrorenen Prozess liegen blieb). */
    fun refresh() {
        _online.value = current()
    }
}

/** Internet, von Android geprüft. */
fun NetworkCapabilities.hasValidatedInternet(): Boolean =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
