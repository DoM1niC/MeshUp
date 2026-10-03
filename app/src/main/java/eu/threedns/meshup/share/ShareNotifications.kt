package eu.threedns.meshup.share

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.util.Strings

/**
 * Fortschritt beim Teilen an mehrere Chats ([ShareSender]) im leisen Kanal „Senden im Hintergrund“: Die teilende
 * App ist dann schon wieder vorn, ein Toast am Anfang allein sagte nichts darüber, ob Komprimieren und Senden noch
 * laufen oder fertig sind. „Wird an 3 Chats gesendet … 2 von 6“, danach kurz „An 3 Chats gesendet“ – oder, was
 * nicht ging, bis man es antippt.
 */
internal class ShareNotifications(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    @Volatile
    private var lastPost = 0L

    /** [done] von [total] Schritten, [step] 0..1 im laufenden (Komprimieren, Verschlüsseln). */
    fun progress(chats: Int, done: Int, total: Int, step: Float = 0f, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastPost < THROTTLE_MS) return
        lastPost = now
        val permille = if (total > 0) (((done + step.coerceIn(0f, 1f)) / total) * 1000).toInt().coerceIn(0, 1000) else 0
        post(
            builder()
                .setContentTitle(Strings.plural(R.plurals.share_sending_to_chats, chats, chats))
                .setContentText(Strings.get(R.string.sharesend_progress, (done + 1).coerceAtMost(total), total))
                .setProgress(1000, permille, total == 0)
                .setOngoing(true)
                // Endet der Prozess mittendrin, soll kein Fortschritt stehen bleiben.
                .setTimeoutAfter(PROGRESS_TIMEOUT_MS)
                .build(),
        )
    }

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
        private const val THROTTLE_MS = 500L
        private const val PROGRESS_TIMEOUT_MS = 30 * 60_000L
        private const val DONE_VISIBLE_MS = 4_000L
    }
}
