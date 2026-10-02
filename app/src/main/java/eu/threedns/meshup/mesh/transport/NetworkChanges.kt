package eu.threedns.meshup.mesh.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import java.net.InetAddress

/**
 * Wechsel des Standardnetzes: ein anderes ist jetzt Standard (z. B. Mobilfunk nach „WLAN aus"), das
 * bisherige ist weg, oder es hat eine Adresse verloren (Mobilfunk mit neuer IP) – Verbindungen darüber
 * sind dann tot. Das Netz beim Anmelden zählt nicht als Wechsel.
 */
fun defaultNetworkChanges(context: Context): Flow<Unit> = callbackFlow {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    var current: Network? = cm?.activeNetwork
    var addresses: Set<InetAddress>? = current?.let { cm?.getLinkProperties(it)?.addressSet() }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (network == current) return
            current = network
            addresses = null
            trySend(Unit)
        }

        override fun onLost(network: Network) {
            if (network != current) return
            current = null
            addresses = null
            trySend(Unit)
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (network != current) return
            val now = linkProperties.addressSet()
            val before = addresses
            addresses = now
            // Nur verlorene Adressen zählen; neue (z. B. IPv6-Datenschutzadressen) stören bestehende Verbindungen nicht.
            if (before != null && !now.containsAll(before)) trySend(Unit)
        }
    }
    val registered = cm != null && runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
    awaitClose { if (registered) runCatching { cm.unregisterNetworkCallback(callback) } }
}.conflate()

private fun LinkProperties.addressSet(): Set<InetAddress> = linkAddresses.mapTo(HashSet()) { it.address }
