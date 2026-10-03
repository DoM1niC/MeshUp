package eu.threedns.meshup.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.notifications.ScheduledSendReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Laufzeit eigener Umfragen: Zum Ende schickt das Gerät des Erstellers von selbst den Endstand
 * ([ChatRepository.closePoll]). Wecker wie bei den geplanten Nachrichten ([ScheduledMessages]): ein AlarmManager-Wecker
 * für das nächste Ende – exakt, wenn „Wecker und Erinnerungen“ erlaubt ist, sonst mit 10-Minuten-Fenster –, dazu der
 * 30-Sekunden-Takt, solange die App läuft. Der Wecker folgt der Datenbank (nächstes Ende einer eigenen offenen Umfrage),
 * neue, beendete und gelöschte Umfragen stellen ihn also von selbst um. Verpasstes (Gerät aus) holen Start und
 * BootReceiver nach – beendet wird dann mit dem Zeitpunkt des Endes. Die anderen Geräte sperren das Abstimmen ohnehin
 * zum Ende nach ihrer Uhr und zeigen bis zum Endstand ihre eigene Auszählung.
 */
class PollEnds(
    private val context: Context,
    db: AppDatabase,
    private val repo: ChatRepository,
    private val scope: CoroutineScope,
) {
    private val dao = db.polls()
    private val mutex = Mutex()
    private val alarms: AlarmManager? = context.getSystemService(AlarmManager::class.java)

    /** Ein Endstand wurde verschickt – kurz verbinden, damit er gleich zugestellt wird (MeshController). */
    var onClosed: () -> Unit = {}

    @Volatile
    private var next: Long? = null

    /** Wecker der Datenbank folgen lassen. */
    fun start() {
        scope.launch {
            dao.observeNextOwnEnd().distinctUntilChanged().collect {
                next = it
                runCatching { arm() }.onFailure { e -> Log.w(TAG, "Wecker für Umfragen", e) }
            }
        }
    }

    /** Abgelaufene eigene Umfragen beenden (Wecker, Start, Neustart des Geräts, 30-Sekunden-Takt); liefert die Anzahl. */
    suspend fun closeDue(now: Long = System.currentTimeMillis()): Int {
        val count = mutex.withLock {
            dao.ownDue(now).count { poll -> repo.closePoll(poll.messageId, closedAt = poll.endsAt) }
        }
        if (count > 0) onClosed()
        return count
    }

    /** Wecker für das nächste Ende stellen bzw. löschen (auch, wenn sich die Erlaubnis für exakte Wecker ändert). */
    fun arm() {
        val am = alarms ?: return
        val pending = pendingIntent()
        val at = next
        if (at == null) {
            am.cancel(pending)
            return
        }
        val time = maxOf(at, System.currentTimeMillis() + 1_000)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        try {
            when (Scheduling.alarmFor(exact)) {
                Scheduling.Alarm.EXACT -> am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, pending)
                Scheduling.Alarm.WINDOW -> am.setWindow(AlarmManager.RTC_WAKEUP, time, Scheduling.INEXACT_WINDOW_MS, pending)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Exakter Wecker nicht erlaubt, nehme ungenauen", e)
            am.setWindow(AlarmManager.RTC_WAKEUP, time, Scheduling.INEXACT_WINDOW_MS, pending)
        }
    }

    private fun pendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, ScheduledSendReceiver::class.java).setAction(ScheduledSendReceiver.ACTION_CLOSE_POLLS),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        const val TAG = "PollEnds"

        /** Neben dem der geplanten Nachrichten (4711). */
        const val REQUEST_CODE = 4712
    }
}
