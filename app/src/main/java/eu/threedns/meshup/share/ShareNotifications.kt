package eu.threedns.meshup.share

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
 * Ergebnis beim Teilen an mehrere Chats ([ShareSender]) im leisen Kanal „Senden im Hintergrund“: Die teilende App
 * ist dann schon wieder vorn, ein Toast allein sagte nichts darüber, ob alles angekommen ist. Kurz „An 3 Chats
 * gesendet“ – oder, was nicht ging, bis man es antippt. Den Fortschritt davor („Wird an 3 Chats gesendet … 2 von 6“)
 * zeigt die Benachrichtigung des Vorbereitens (eu.threedns.meshup.files.MediaPreparation) mit Vordergrunddienst –
 * eine statt zwei.
 */
internal class ShareNotifications(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    /** Fertig: kurz bestätigen, oder sagen, was nicht ging ([failed] > 0, [message] wie im Toast bisher). */
    fun finished(chats: Int, failed: Int, message: String?) {
        if (failed == 0) {
            post(
                builder()
                    .setContentTitle(Strings.plural(R.plurals.sharesend_done, chats, chats))
                    .setTimeoutAfter(DONE_VISIBLE_MS)
                    .setAutoCancel(true)
                    .build(),
            )
            return
        }
        post(
            builder()
                .setContentTitle(Strings.get(R.string.sharesend_failed_title))
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .build(),
        )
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
        .setShowWhen(false)
        .setContentIntent(open())
        // Eigene Gruppe, sonst bündelt Android sie mit Chats oder der Dienst-Benachrichtigung.
        .setGroup(GROUP)

    // Bei jedem Posten neu anlegen: so folgt der Kanalname auch einem Sprachwechsel.
    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL, Strings.get(R.string.sharesend_channel), NotificationManager.IMPORTANCE_LOW).apply {
            description = Strings.get(R.string.sharesend_channel_desc)
            setShowBadge(false)
        }
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun open(): PendingIntent = PendingIntent.getActivity(
        context,
        ID,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        const val CHANNEL = "sending"
        private const val ID = 0x73686172 // „shar“
        private const val GROUP = "eu.threedns.meshup.SHARE"
        private const val BRAND_COLOR = 0xFF0078D4.toInt()
        private const val DONE_VISIBLE_MS = 4_000L
    }
}
