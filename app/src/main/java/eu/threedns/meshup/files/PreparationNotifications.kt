package eu.threedns.meshup.files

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
import eu.threedns.meshup.notifications.NotificationActionReceiver
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Strings

/** Inhalt der Benachrichtigung „Video wird vorbereitet … 45 %“ – ändert er sich nicht, wird nicht neu gepostet. */
internal data class PreparationNotice(
    val title: String,
    val text: String?,
    val percent: Int,
    /** Antippen öffnet diesen Chat (auch mit verborgenem Inhalt – der Chat liegt ohnehin hinter der App-Sperre). */
    val conversationId: String?,
)

/**
 * Benachrichtigung des Vorbereitens ([MediaPreparation], [MediaPreparationService]) im eigenen, leisen Kanal
 * „Medien vorbereiten“: Fortschrittsbalken, „Abbrechen“, Antippen öffnet den Chat. Eigene Gruppe, sonst
 * bündelt Android sie mit Chats oder der Dienst-Benachrichtigung.
 */
internal class PreparationNotifications(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    /**
     * [plain] = ohne Vordergrunddienst gepostet (Start verweigert oder Zeitlimit): Endet der Prozess, soll kein
     * Fortschritt stehen bleiben – darum verfällt sie, wenn sie eine Weile nicht aufgefrischt wurde.
     * [deferred]: für einen Dienst, der gleich wieder endet – Android zeigt sie dann gar nicht erst.
     */
    fun build(notice: PreparationNotice, plain: Boolean, deferred: Boolean = false): Notification {
        createChannel()
        val builder = base(notice)
            .setContentText(notice.text)
            .setContentIntent(openIntent(notice.conversationId))
            .addAction(0, Strings.get(R.string.mediaprep_cancel), cancelIntent())
            // Auf dem Sperrbildschirm ohne Chat-Namen.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(base(notice).build())
            .setForegroundServiceBehavior(
                if (deferred) NotificationCompat.FOREGROUND_SERVICE_DEFERRED else NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE,
            )
        if (plain) builder.setTimeoutAfter(PLAIN_TIMEOUT_MS)
        return builder.build()
    }

    private fun base(notice: PreparationNotice) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setColor(BRAND_COLOR)
        .setContentTitle(notice.title)
        .setProgress(100, notice.percent, false)
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setShowWhen(false)
        .setGroup(GROUP)
        // Nur fürs Handy: nicht auf die Uhr (Wear OS) weiterreichen.
        .setLocalOnly(true)

    fun post(notification: Notification) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { manager.notify(ID, notification) }
    }

    /**
     * Stille Zusammenfassung der eigenen Gruppe, vor der Benachrichtigung gepostet: Ab Android 16 fasst das System sonst
     * zwei stille Benachrichtigungen ohne Zusammenfassung – diese und die des Verbindungsdienstes – zu
     * „Aggregate_SilentSection“ zusammen, eingeklappt (im Emulator gesehen). Mit Zusammenfassung zeigt es nur das Kind.
     * Ohne Chat-Namen; verfällt, wenn sie nicht aufgefrischt wird (Prozess beendet).
     */
    fun postSummary(notice: PreparationNotice) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        createChannel()
        val summary = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(notice.title)
            .setContentIntent(openIntent(notice.conversationId))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setTimeoutAfter(PLAIN_TIMEOUT_MS)
            .setLocalOnly(true)
            .build()
        runCatching { manager.notify(SUMMARY_ID, summary) }
    }

    /** Benachrichtigung und Zusammenfassung weg (die des Dienstes entfernt der Dienst selbst). */
    fun cancel() {
        manager.cancel(ID)
        manager.cancel(SUMMARY_ID)
    }

    // Bei jedem Posten neu anlegen: so folgt der Kanalname auch einem Sprachwechsel.
    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL, Strings.get(R.string.mediaprep_channel), NotificationManager.IMPORTANCE_LOW).apply {
            description = Strings.get(R.string.mediaprep_channel_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        context.getSystemService(NotificationManager::class.java)?.let { eu.threedns.meshup.notifications.ChannelGroups.create(it, channel) }
    }

    private fun openIntent(conversationId: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (conversationId != null) intent.setAction(Notifier.ACTION_OPEN_CHAT).putExtra(Notifier.EXTRA_CONVERSATION, conversationId)
        return PendingIntent.getActivity(context, REQUEST_OPEN, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun cancelIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CANCEL,
        Intent(context, NotificationActionReceiver::class.java).setAction(NotificationActionReceiver.ACTION_CANCEL_PREPARATION),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val CHANNEL = "media_preparation"
        const val ID = Notifier.ID_MEDIA_PREPARATION
        const val SUMMARY_ID = Notifier.ID_MEDIA_PREPARATION_SUMMARY
        const val GROUP = "eu.threedns.meshup.MEDIA_PREPARATION"
        private const val REQUEST_OPEN = 0x6d70 // „mp“
        private const val REQUEST_CANCEL = 0x6d71
        private const val BRAND_COLOR = 0xFF0078D4.toInt()

        /** Ohne Dienst: so lange nach der letzten Auffrischung verschwindet sie von selbst. */
        private const val PLAIN_TIMEOUT_MS = 10 * 60_000L
    }
}
