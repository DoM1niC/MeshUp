package eu.threedns.meshup.backup

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.util.Strings

/**
 * Benachrichtigungen automatischer Backups im eigenen, leisen Kanal „Backups“: Fortschritt, solange
 * eines läuft, und ein Fehler, wenn es nicht geklappt hat. Antippen öffnet die Backup-Seite.
 */
internal class BackupNotifications(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    /** Zuletzt gezeigter Fortschritt in Prozent – nur bei Änderung neu posten. */
    @Volatile
    private var shownPercent = -1

    fun progress(percent: Int) {
        if (percent == shownPercent) return
        shownPercent = percent
        post(progressNotification(percent))
    }

    /** Fortschritt – auch die Benachrichtigung des Vordergrunddienstes ([BackupService]), daher dieselbe [ID]. */
    fun progressNotification(percent: Int): Notification {
        createChannel()
        return builder()
            .setContentTitle(Strings.get(R.string.backup_notif_running))
            .setContentText(Strings.get(R.string.backup_notif_progress, percent.coerceIn(0, 100)))
            .setProgress(100, percent.coerceIn(0, 100), false)
            .setOngoing(true)
            .setContentIntent(openBackup())
            // Endet der Prozess mitten im Backup, soll kein Fortschritt stehen bleiben.
            .setTimeoutAfter(PROGRESS_TIMEOUT_MS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /**
     * Das automatische Backup passte nicht in die Zeit eines Hintergrund-Jobs (~10 Minuten): Antippen setzt es als
     * Vordergrunddienst fort – das darf eine App nur nach einer Aktion des Nutzers starten. Öffnen der App tut es auch.
     */
    fun needsForeground() {
        shownPercent = -1
        val text = Strings.get(R.string.backup_notif_needs_foreground_text)
        val resume = PendingIntent.getForegroundService(
            context,
            REQUEST_CONTINUE,
            Intent(context, BackupService::class.java).setAction(BackupService.ACTION_CONTINUE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        post(
            builder()
                .setContentTitle(Strings.get(R.string.backup_notif_needs_foreground))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(resume)
                .addAction(R.drawable.ic_notification, Strings.get(R.string.backup_notif_continue), resume)
                .setAutoCancel(true)
                .build(),
        )
    }

    fun failed(message: String) {
        shownPercent = -1
        post(
            builder()
                .setContentTitle(Strings.get(R.string.backup_notif_failed))
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setContentIntent(openBackup())
                .setAutoCancel(true)
                .build(),
        )
    }

    fun cancel() {
        shownPercent = -1
        manager.cancel(ID)
    }

    private fun post(notification: Notification) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        createChannel()
        runCatching { manager.notify(ID, notification) }
    }

    private fun builder() = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(BRAND_COLOR)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        // Eigene Gruppe, sonst bündelt Android sie mit Chats oder der Dienst-Benachrichtigung.
        .setGroup(GROUP)
        // Nur fürs Handy: nicht auf die Uhr (Wear OS) weiterreichen.
        .setLocalOnly(true)

    // Bei jedem Posten neu anlegen: so folgt der Kanalname auch einem Sprachwechsel.
    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL, Strings.get(R.string.backup_channel), NotificationManager.IMPORTANCE_LOW).apply {
            description = Strings.get(R.string.backup_channel_desc)
            setShowBadge(false)
        }
        context.getSystemService(NotificationManager::class.java)?.let { eu.threedns.meshup.notifications.ChannelGroups.create(it, channel) }
    }

    private fun openBackup(): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN,
        Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_BACKUP)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val CHANNEL = "backups"

        /** MainActivity öffnet damit die Backup-Seite. */
        const val ACTION_OPEN_BACKUP = "eu.threedns.meshup.OPEN_BACKUP"
        const val ID = 0x62616b75 // „baku“
        private const val REQUEST_OPEN = 0x6261
        private const val REQUEST_CONTINUE = 0x6262
        private const val GROUP = "eu.threedns.meshup.BACKUP"
        private const val BRAND_COLOR = 0xFF0078D4.toInt()
        private const val PROGRESS_TIMEOUT_MS = 15 * 60_000L
    }
}
