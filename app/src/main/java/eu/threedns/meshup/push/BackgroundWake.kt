package eu.threedns.meshup.push

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import android.util.Log
import eu.threedns.meshup.MeshUpApp
import kotlinx.coroutines.launch

/*
 * Aufwachen, wenn das Internet wegfällt, während MeshUp im Push-Modus schläft – was Android erlaubt:
 *
 * - Eine schlafende App bekommt keinen Rückruf „Netz weg“: Ihr Prozess ist eingefroren oder beendet.
 *   Ein Rückruf über PendingIntent ([NetworkWake]) startet bzw. weckt den Prozess aber, sobald ein neues
 *   Netz auftaucht – etwa ein WLAN ohne Internet oder Mobilfunk nach einem Funkloch. Dann prüft
 *   MeshController, ob das Netz Internet hat (Android braucht für die Prüfung ein paar Sekunden).
 * - Den Vordergrunddienst darf eine App aus dem Hintergrund nur mit Ausnahme starten (ab Android 12):
 *   ohne Akku-Optimierung, nach einer FCM-Nachricht hoher Priorität, nach dem Booten oder aus einem
 *   exakten Wecker. Ohne andere Ausnahme stellt MeshUp dafür einen exakten Wecker in einer Sekunde
 *   ([WakeAlarm], braucht „Wecker und Erinnerungen“); fehlt auch das, läuft wenigstens die Engine, bis
 *   Android den Prozess einfriert.
 * - Fällt das Netz ganz weg (kein neues Netz), meldet Android das einer schlafenden App nicht. MeshUp
 *   merkt es dann erst beim nächsten Anlass: App öffnen, ein neues Netz, Wecker, Neustart.
 */

/** Exakter Wecker in einer Sekunde – aus ihm darf der Vordergrunddienst starten. */
object WakeAlarm {
    private const val REQUEST_CODE = 4712

    /** false, wenn exakte Wecker nicht erlaubt sind (ab Android 12 „Wecker und Erinnerungen“). */
    fun schedule(context: Context): Boolean {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarms.canScheduleExactAlarms()) return false
        val pending = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, WakeAlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return runCatching {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1_000, pending)
        }.onFailure { Log.w("MeshUp", "Exakter Wecker nicht möglich: ${it.message}") }.isSuccess
    }
}

class WakeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as MeshUpApp).container.controller.onWakeAlarm()
    }
}

/**
 * Rückruf „neues Netz“ über PendingIntent: kommt auch an, wenn der Prozess eingefroren oder beendet ist.
 * Nur angemeldet, solange der Push-Modus gilt (sonst läuft der Dienst ohnehin bzw. soll nichts laufen).
 */
object NetworkWake {
    private const val REQUEST_CODE = 4713

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, NetworkWakeReceiver::class.java),
        // Android hängt das Netz als Extra an – dafür muss der (explizite) Intent veränderbar sein.
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun register(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        runCatching { cm.registerNetworkCallback(request, pending(context)) }
            .onFailure { Log.w("MeshUp", "Netz-Rückruf nicht angemeldet: ${it.message}") }
    }

    fun unregister(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { cm.unregisterNetworkCallback(pending(context)) }
    }
}

class NetworkWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as MeshUpApp).container
        val done = goAsync()
        container.appScope.launch {
            try {
                container.controller.onNetworkAppeared()
            } finally {
                done.finish()
            }
        }
    }
}
