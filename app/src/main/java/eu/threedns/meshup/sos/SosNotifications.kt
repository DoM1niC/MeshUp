package eu.threedns.meshup.sos

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.SosAlertEntity
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Strings
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Benachrichtigungen zum Notruf: eingehende als Vollbild mit Alarmton (Kanal [Notifier.CHANNEL_SOS],
 * Ton wie ein Wecker, wiederholt bis zur Reaktion), „Gesehen“ und „Ich komme“ direkt aus der
 * Benachrichtigung; der eigene laufende Notruf und Antworten von Helfern über [Notifier.CHANNEL_SOS_STATUS].
 */
class SosNotifications(private val context: Context, private val notifier: Notifier) {

    /** Neuer (oder aktualisierter, [update]) Notruf eines anderen: unübersehbar. */
    fun alarm(alert: SosAlertEntity, update: Boolean = false) {
        val id = alertId(alert.id)
        val screen = PendingIntent.getActivity(
            context,
            id,
            SosAlertActivity.intent(context, alert.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = alert.text ?: Strings.get(R.string.sos_notif_no_text)
        val source = when {
            alert.direct -> Strings.get(R.string.sos_source_contact)
            alert.hops > 0 -> Strings.plural(R.plurals.sos_source_hops, alert.hops, alert.hops)
            else -> Strings.get(R.string.sos_source_nearby)
        }
        val n = NotificationCompat.Builder(context, Notifier.CHANNEL_SOS)
            .setSmallIcon(R.drawable.ic_sos)
            .setColor(SOS_RED)
            .setColorized(true)
            .setContentTitle(Strings.get(R.string.sos_notif_title, alert.name))
            .setContentText(text)
            .setSubText(source)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setFullScreenIntent(screen, true)
            .setContentIntent(screen)
            .setOnlyAlertOnce(update)
            .setGroup(Notifier.sosAlertGroup(id))
            .setWhen(alert.receivedAt)
            .setShowWhen(true)
            .addAction(R.drawable.ic_done_all, Strings.get(R.string.sos_action_seen), action(alert.id, SosActionReceiver.ACTION_SEEN))
            .addAction(R.drawable.ic_sos, Strings.get(R.string.sos_action_coming), action(alert.id, SosActionReceiver.ACTION_COMING))
            .build()
        // Der Ton wiederholt sich, bis jemand reagiert; Aktualisierungen (neuer Standort) läuten nicht neu.
        n.flags = n.flags or Notification.FLAG_INSISTENT
        notifier.post(id, n)
    }

    fun cancelAlarm(sosId: String) = notifier.cancel(alertId(sosId))

    /** Der Absender hat beendet: Alarm weg, leiser Hinweis. */
    fun ended(alert: SosAlertEntity) {
        val id = alertId(alert.id)
        notifier.cancel(id)
        val open = PendingIntent.getActivity(
            context,
            id,
            SosAlertActivity.intent(context, alert.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, Notifier.CHANNEL_SOS_STATUS)
            .setSmallIcon(R.drawable.ic_sos)
            .setContentTitle(Strings.get(R.string.sos_ended_notif, alert.name))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(true)
            .setGroup(Notifier.sosAlertGroup(id))
            .build()
        notifier.post(id, n)
    }

    /** Für den Vordergrunddienst, solange der eigene Notruf läuft ([startedAt] = lokale Zeit des Auslösens). */
    fun own(startedAt: Long, locating: Boolean): Notification {
        val since = DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault()).format(Date(startedAt))
        return NotificationCompat.Builder(context, Notifier.CHANNEL_SOS_STATUS)
            .setSmallIcon(R.drawable.ic_sos)
            .setColor(SOS_RED)
            .setContentTitle(Strings.get(R.string.sos_active_title))
            .setContentText(Strings.get(if (locating) R.string.sos_active_text else R.string.sos_active_text_no_location, since))
            .setContentIntent(openSos())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_LOCATION_SHARING)
            .setGroup(Notifier.GROUP_SOS_ACTIVE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    fun cancelOwn() = notifier.cancel(Notifier.ID_SOS_ACTIVE)

    /** Ein Helfer hat geantwortet. */
    fun response(name: String, kind: Int) {
        val n = NotificationCompat.Builder(context, Notifier.CHANNEL_SOS_STATUS)
            .setSmallIcon(R.drawable.ic_sos)
            .setColor(SOS_RED)
            .setContentTitle(Strings.get(if (kind == Payload.SosReply.COMING) R.string.sos_response_coming else R.string.sos_response_seen, name))
            .setContentIntent(openSos())
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(Notifier.GROUP_SOS_RESPONSE)
            .build()
        notifier.post(Notifier.ID_SOS_RESPONSE, n)
    }

    private fun openSos(): PendingIntent = PendingIntent.getActivity(
        context,
        Notifier.ID_SOS_ACTIVE,
        Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_SOS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun action(sosId: String, action: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        alertId(sosId) + action.hashCode(),
        Intent(context, SosActionReceiver::class.java).setAction(action).putExtra(SosActionReceiver.EXTRA_ID, sosId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        /** Notruf-Rot wie in der App (Material-Rot, gut lesbar mit Weiß). */
        const val SOS_RED = 0xFFD32F2F.toInt()

        fun alertId(sosId: String) = Notifier.ID_SOS_ALERT_BASE + (sosId.hashCode() and 0xfff)
    }
}
