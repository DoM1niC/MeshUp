package eu.threedns.meshup.devices

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.R
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Mehrgeräte Phase 5b: Vordergrunddienst („dataSync“, sonst „connectedDevice“), solange zwischen den eigenen Geräten
 * etwas läuft ([DeviceSyncWork]): Koppeln – auf dem Hauptgerät wie auf dem neuen Gerät –, Fotos in voller Größe nachladen
 * bzw. liefern und der Lückenfüller. Ohne ihn friert Android die App im Hintergrund nach wenigen Sekunden ein; legt man
 * das neue Gerät während der Kopplung weg, stand die Übertragung still.
 *
 * Der Dienst hält nur den Prozess im Vordergrund und die CPU wach und zeigt, was läuft; die Arbeit selbst machen
 * PairingManager und GapManager. Ist nichts mehr übrig, beendet er sich. Starten darf ihn die App nur aus dem Vordergrund
 * (Koppeln beginnt immer mit einer Aktion des Nutzers); im Hintergrund läuft die Arbeit ohne ihn, so lange der Prozess lebt.
 * Ab Android 15 begrenzt das System „dataSync“ auf sechs Stunden am Tag ([onTimeout]).
 */
class DeviceSyncService : LifecycleService() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var watching: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem) startet die App den Dienst nie selbst – hierher
        // kommt dann nur ein Neustart durch Android: beenden statt abstürzen.
        if (!(application as MeshUpApp).ready) {
            stopSelf()
            return START_NOT_STICKY
        }
        val work = (application as MeshUpApp).container.syncWork
        val notification = DeviceSyncNotifications.build(this, work.headline())
        val started = runCatching {
            ServiceCompat.startForeground(this, DeviceSyncNotifications.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }.recoverCatching {
            // „dataSync“ aufgebraucht oder verweigert: die Verbindungen zu den eigenen Geräten halten genügt auch.
            Log.w(TAG, "Vordergrunddienst ohne dataSync: ${it.message}")
            ServiceCompat.startForeground(this, DeviceSyncNotifications.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }
        if (started.isFailure) {
            Log.w(TAG, "Vordergrunddienst nicht möglich", started.exceptionOrNull())
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MeshUp:DeviceSync")?.apply {
                setReferenceCounted(false)
                acquire(MAX_WAKE_MS)
            }
        }
        if (watching?.isActive != true) {
            watching = lifecycleScope.launch {
                // Nur bei neuer Aufgabe bzw. neuem Prozentwert neu posten – der Fortschritt kommt je Datenstück.
                work.tasks.map { DeviceSyncWork.summaryOf(it)?.let { t -> t.kind to DeviceSyncNotifications.percent(t) } }.distinctUntilChanged().collect {
                    val headline = work.headline()
                    if (headline == null) {
                        stopForegroundAndSelf()
                    } else {
                        DeviceSyncNotifications.post(this@DeviceSyncService, DeviceSyncNotifications.build(this@DeviceSyncService, headline))
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+: „dataSync“ hat sein Tageskontingent aufgebraucht – die Arbeit läuft ohne Dienst weiter, solange sie kann. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Zeitlimit des Vordergrunddienstes erreicht")
        stopForegroundAndSelf()
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "DeviceSync"

        /** Sicherheitsnetz für den WakeLock, falls der Dienst nicht sauber endet. */
        private const val MAX_WAKE_MS = 6 * 3600_000L

        /** Nur aus dem Vordergrund erlaubt; sonst läuft die Arbeit ohne Dienst. */
        fun start(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, DeviceSyncService::class.java))
        }.onFailure { Log.w(TAG, "Start verweigert: ${it.message}") }.isSuccess

        fun stop(context: Context) {
            context.stopService(Intent(context, DeviceSyncService::class.java))
        }
    }
}

/** Benachrichtigung des [DeviceSyncService] im eigenen, leisen Kanal „Eigene Geräte“. */
internal object DeviceSyncNotifications {
    const val CHANNEL = "device_sync"
    const val ID = 0x64657673 // „devs“
    private const val GROUP = "eu.threedns.meshup.DEVICE_SYNC"
    private const val BRAND_COLOR = 0xFF0078D4.toInt()

    fun build(context: Context, task: DeviceSyncWork.Task?): Notification {
        createChannel(context)
        val title = Strings.get(
            when (task?.kind) {
                DeviceSyncWork.Kind.ADDING -> R.string.device_sync_adding
                DeviceSyncWork.Kind.LINKING -> R.string.device_sync_linking
                DeviceSyncWork.Kind.MEDIA -> R.string.device_sync_media
                DeviceSyncWork.Kind.MOVING -> R.string.device_sync_moving
                else -> R.string.device_sync_gaps
            },
        )
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(true)
            .setGroup(GROUP)
            // Nur fürs Handy: nicht auf die Uhr (Wear OS) weiterreichen.
            .setLocalOnly(true)
            .setContentTitle(title)
            .setContentIntent(open(context))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        val percent = task?.let { percent(it) } ?: -1
        if (percent >= 0) {
            builder.setProgress(100, percent, false).setContentText(Strings.get(R.string.device_sync_progress, percent))
        } else {
            builder.setProgress(0, 0, true).setContentText(Strings.get(R.string.device_sync_keep))
        }
        return builder.build()
    }

    /** Fortschritt in Prozent; -1 = ohne. */
    fun percent(task: DeviceSyncWork.Task): Int = if (task.total > 0) (task.done * 100 / task.total).toInt().coerceIn(0, 100) else -1

    fun post(context: Context, notification: Notification) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { NotificationManagerCompat.from(context).notify(ID, notification) }
    }

    // Bei jedem Bauen neu anlegen: so folgt der Kanalname auch einem Sprachwechsel.
    private fun createChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL, Strings.get(R.string.device_sync_channel), NotificationManager.IMPORTANCE_LOW).apply {
            description = Strings.get(R.string.device_sync_channel_desc)
            setShowBadge(false)
        }
        context.getSystemService(NotificationManager::class.java)?.let { eu.threedns.meshup.notifications.ChannelGroups.create(it, channel) }
    }

    private fun open(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        ID,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
