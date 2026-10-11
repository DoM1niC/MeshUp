package eu.threedns.meshup.notifications

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import eu.threedns.meshup.R
import eu.threedns.meshup.util.Strings

/**
 * Benachrichtigung gesperrter Chats (data.ChatLocks, Notifier.postLocked): eine für alle, wie bei WhatsApp nur „Neue Nachricht“
 * bzw. „3 neue Nachrichten“ – kein Absender, kein Inhalt, kein Profilbild, kein Shortcut, keine Antwort aus der Benachrichtigung.
 */
object LockedNotifications {
    /** Feste ID (34 wie die Funktionsstufe des Computers, die die Chatsperre kennt – leicht wiederzufinden). */
    const val ID = 34

    /** Eigene Gruppe – sonst bündelt Android sie mit der Dienst-Benachrichtigung bzw. den Chats. */
    const val GROUP = "eu.threedns.meshup.LOCKED"

    /** „Neue Nachricht“ bzw. „3 neue Nachrichten“. */
    fun text(count: Int): String =
        if (count <= 1) Strings.get(R.string.chatlock_notification_one) else Strings.plural(R.plurals.applock_notification_messages, count, count)

    /** Fassung für den Sperrbildschirm – dieselbe, ohne Zahl im Kopf. */
    fun publicVersion(context: Context, channel: String, color: Int, count: Int): Notification =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(color)
            .setContentTitle(Strings.get(R.string.app_name))
            .setContentText(text(count))
            .build()
}
