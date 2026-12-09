package eu.threedns.meshup.mesh

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.notifications.Notifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Hält die Mesh-Engine am Laufen, auch wenn die App im Hintergrund ist – und damit auch die
 * Verbindung zu verknüpften Computern, solange einer sie braucht (MeshController, LinkKeepAwake); die
 * Benachrichtigung sagt dann „Mit Computer verbunden“, „Verbindet mit …“ bzw. „… nicht erreichbar“.
 * Ein Vordergrunddienst darf auch im Doze ins Netz – ohne Ausnahme von der Akku-Optimierung.
 * Typ connectedDevice: Voraussetzung (CHANGE_WIFI_MULTICAST_STATE bzw.
 * Bluetooth-Berechtigungen) ist immer erfüllt. Hört das Funkgerät im Hintergrund mit, kommt
 * mediaPlayback dazu (Funksprüche werden im Hintergrund abgespielt); bei jedem Start werden die
 * Typen neu angemeldet – das geht nur aus dem Vordergrund, also beim Umschalten in der App.
 *
 * Ab Android 13 steht der Dienst unter „Aktive Apps“ in den Schnelleinstellungen; die Benachrichtigung ist dann
 * ruhig, wegwischbar und abschaltbar (mesh.BatteryPolicy). Weggewischt kommt sie bis zum nächsten Start nicht
 * wieder – außer die Akku-Optimierung ändert, was sie sagen muss.
 */
class MeshService : LifecycleService() {
    private var started = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val app = application as MeshUpApp
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem) startet die App den Dienst nie selbst – hierher
        // kommt dann nur ein Neustart durch Android: beenden statt abstürzen.
        if (!app.ready) {
            stopSelf()
            return START_NOT_STICKY
        }
        val container = app.container
        val radioChats = container.settings.settings.value.let { if (it.radioEnabled) it.radioBackgroundChats.size else 0 }
        val desktop = container.desktop.notice.value
        // Akku-Optimierung frisch lesen: Der Dienst startet auch aus dem Hintergrund (Weckruf), ohne dass die App offen war.
        val notice = noticeOf(container.battery.refresh(), container.settings.settings.value.runInBackground)
        val notification = container.notifier.serviceNotification(container.engine.peers.value.size, 0, radioChats, desktop, notice)
        // Neuer Start: Android zeigt die Benachrichtigung wieder, also auch die Aktualisierungen.
        dismissed = false
        shown = notice
        batteryHint(container.notifier, notice)
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (radioChats > 0) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        try {
            ServiceCompat.startForeground(this, Notifier.ID_SERVICE, notification, type)
        } catch (e: Exception) {
            // Mit Medienwiedergabe abgelehnt (etwa aus dem Hintergrund): dann wenigstens die Verbindungen.
            val fallback = radioChats > 0 && runCatching {
                ServiceCompat.startForeground(this, Notifier.ID_SERVICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            }.isSuccess
            if (fallback) Log.w(TAG, "Vordergrunddienst ohne Medienwiedergabe: ${e.message}") else Log.e(TAG, "Vordergrunddienst nicht möglich", e)
        }
        // Mehrgeräte: als Hauptgerät ersetzt – keine Verbindungen mehr, also auch kein Dienst.
        if (container.engine.blocked) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            container.engine.start()
            lifecycleScope.launch {
                combine(
                    container.engine.peers,
                    container.db.envelopes().observeRelayStats(),
                    container.settings.settings,
                    container.desktop.notice,
                    container.battery.exempt,
                ) { peers, relay, settings, desktop, exempt ->
                    Status(peers.size, relay.count, if (settings.radioEnabled) settings.radioBackgroundChats.size else 0, desktop, noticeOf(exempt, settings.runInBackground))
                }.distinctUntilChanged().conflate().collect { s ->
                    // Weggewischt: still bleiben – außer der Hinweis zur Akku-Optimierung kommt oder geht. Der Hinweis selbst ist
                    // eine eigene Benachrichtigung: nach dem Bestätigen verschwindet er von allein.
                    if (s.notice != shown) {
                        dismissed = false
                        batteryHint(container.notifier, s.notice)
                    }
                    shown = s.notice
                    if (dismissed) return@collect
                    container.notifier.post(Notifier.ID_SERVICE, container.notifier.serviceNotification(s.peers, s.relayed, s.radio, s.desktop, s.notice))
                    // Höchstens einmal je Sekunde neu posten (ein Schub weitergereichter Umschläge ändert die Zahl ständig) –
                    // Android verwirft sonst Aktualisierungen, womöglich auch die von Chats. Der letzte Stand kommt danach.
                    delay(NOTIFICATION_INTERVAL_MS)
                }
            }
        }
        // Push-Modus bzw. ohne „Dauerhaft verbunden“: Den Dienst braucht es nur zeitweise, ein Weckruf startet ihn
        // wieder. Kein Neustart durch Android (mit Akku-Ausnahme erlaubt Android ihn auch aus dem Hintergrund) –
        // und kam doch einer (intent == null), schläft die App nach der Schonfrist wieder ein, statt wach zu bleiben.
        // Jeder andere Start im Hintergrund bekommt ebenso die Einschlaf-Prüfung (MeshController.onServiceStarted).
        val controller = container.controller
        if (!controller.sleepsInBackground) return START_STICKY
        if (intent == null) controller.onServiceRestarted() else controller.onServiceStarted()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val app = application as MeshUpApp
        if (app.ready) {
            app.container.engine.stop()
            app.container.notifier.cancelBatteryHint()
        }
        super.onDestroy()
    }

    /** Was die Dienst-Benachrichtigung zeigt. */
    private data class Status(
        val peers: Int,
        val relayed: Int,
        val radio: Int,
        val desktop: eu.threedns.meshup.desktop.LinkPresence.Notice?,
        val notice: BatteryPolicy.ServiceNotice,
    )

    companion object {
        private const val TAG = "MeshService"
        private const val NOTIFICATION_INTERVAL_MS = 1_000L

        /** Die Benachrichtigung wurde weggewischt (ab Android 13) – bis zum nächsten Start bzw. Hinweis nicht wieder zeigen. */
        @Volatile
        internal var dismissed = false

        /** Zuletzt gezeigte Art der Benachrichtigung. */
        @Volatile
        private var shown: BatteryPolicy.ServiceNotice? = null

        private fun noticeOf(exempt: Boolean, runInBackground: Boolean) = BatteryPolicy.serviceNotice(Build.VERSION.SDK_INT, exempt, runInBackground)

        /** Hinweis zur Akku-Optimierung zeigen bzw. entfernen (nur bei einem Wechsel bzw. Start – weggewischt bleibt er weg). */
        private fun batteryHint(notifier: Notifier, notice: BatteryPolicy.ServiceNotice) {
            if (notice == BatteryPolicy.ServiceNotice.BATTERY) notifier.showBatteryHint() else notifier.cancelBatteryHint()
        }

        /** Liefert false, wenn Android den Start verweigert (z. B. aus dem Hintergrund). */
        fun start(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
        }.onFailure { Log.w(TAG, "Start verweigert: ${it.message}") }.isSuccess

        fun stop(context: Context) {
            context.stopService(Intent(context, MeshService::class.java))
        }
    }
}

/** Löschen-Intent der Dienst-Benachrichtigung: weggewischt (bzw. „Alle löschen“). Der Dienst läuft weiter. */
class ServiceNotificationDismissed : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i("MeshService", "Dienst-Benachrichtigung weggewischt – der Dienst läuft weiter (Aktive Apps)")
        MeshService.dismissed = true
    }
}
