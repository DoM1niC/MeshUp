package eu.threedns.meshup.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ScheduledMessageEntity
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
import eu.threedns.meshup.notifications.ScheduledSendReceiver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Geplante Nachrichten: Langer Druck auf Senden → „Senden planen“. Zum Zeitpunkt geht die Nachricht
 * wie jede andere Textnachricht über [ChatRepository.sendText] raus – ist niemand erreichbar, wartet
 * sie im Postausgang. Bis dahin liegt sie nur auf diesem Gerät.
 *
 * Wecker: ein einziger AlarmManager-Wecker für die nächste fällige Nachricht. Exakte Wecker
 * (setExactAndAllowWhileIdle) sind pünktlich – auch im Ruhemodus – und erlauben es, danach kurz die
 * Verbindung aufzubauen. Ab Android 12 brauchen sie „Wecker und Erinnerungen“
 * (SCHEDULE_EXACT_ALARM), die neu installierte Apps ab Android 14 nicht mehr von selbst haben; die App
 * fragt danach, wenn man eine Nachricht plant. USE_EXACT_ALARM wäre ohne Nachfrage erteilt, ist aber
 * Weckern und Kalendern vorbehalten – ein Messenger gehört nicht dazu. Ohne Erlaubnis gibt es einen
 * ungenauen Wecker mit 10-Minuten-Fenster ([Scheduling.INEXACT_WINDOW_MS]). Läuft die App, schaut
 * außerdem der 30-Sekunden-Takt im AppContainer nach fälligen Nachrichten. Nach einem Neustart des
 * Geräts (und nach Updates) stellt der BootReceiver den Wecker neu; Verpasstes geht dann sofort raus.
 */
class ScheduledMessages(
    private val context: Context,
    db: AppDatabase,
    private val repo: ChatRepository,
) {
    private val dao = db.scheduled()
    private val mutex = Mutex()
    private val alarms: AlarmManager? = context.getSystemService(AlarmManager::class.java)

    /** Etwas wurde verschickt – kurz verbinden, damit es gleich zugestellt wird (MeshController). */
    var onSent: () -> Unit = {}

    fun observe(conversationId: String): Flow<List<ScheduledMessageEntity>> = dao.observe(conversationId)

    /** Dürfen exakte Wecker gestellt werden? (bis Android 11 immer) */
    fun canScheduleExact(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms?.canScheduleExactAlarms() == true

    /**
     * Nachricht planen; null = leer, Chat unbekannt oder Zeitpunkt ungültig (vorbei bzw. mehr als ein Jahr hin). [mentions] =
     * Erwähnungen im Text (gehen zum Zeitpunkt mit).
     */
    suspend fun schedule(conversationId: String, text: String, replyTo: String?, at: Long, mentions: List<Mention> = emptyList()): String? {
        val now = System.currentTimeMillis()
        val (body, spans) = Mentions.trimmed(text, mentions, ChatRepository.MAX_TEXT)
        val clean = body.takeIf { it.isNotEmpty() } ?: return null
        if (!Scheduling.isValid(at, now) || repo.getConversation(conversationId) == null) return null
        val id = UUID.randomUUID().toString()
        dao.upsert(ScheduledMessageEntity(id, conversationId, clean, replyTo, at, now, Mentions.encode(spans)))
        arm()
        return id
    }

    /**
     * Text und Zeitpunkt ändern; false = nicht (mehr) da oder ungültig. Erwähnungen wandern mit dem geänderten Text mit
     * ([Mentions.edit]); was darin geändert wurde, wird zu gewöhnlichem Text (der Text bleibt, wie eingegeben).
     */
    suspend fun update(id: String, text: String, at: Long): Boolean {
        val raw = text.trim().take(ChatRepository.MAX_TEXT).takeIf { it.isNotEmpty() } ?: return false
        if (!Scheduling.isValid(at, System.currentTimeMillis())) return false
        val updated = mutex.withLock {
            val existing = dao.get(id) ?: return@withLock false
            val spans = Mentions.edit(existing.text, raw, Mentions.decode(existing.mentions), expand = false).mentions
            dao.upsert(existing.copy(text = raw, sendAt = at, mentions = Mentions.encode(Mentions.clean(spans, raw))))
            true
        }
        if (updated) arm()
        return updated
    }

    suspend fun delete(id: String) {
        dao.delete(id)
        arm()
    }

    /** Sofort senden statt zum geplanten Zeitpunkt. */
    suspend fun sendNow(id: String): Boolean {
        val sent = mutex.withLock { claim(id)?.let { send(it) } ?: false }
        arm()
        if (sent) onSent()
        return sent
    }

    /**
     * Alles Fällige senden (Wecker, Start, Neustart des Geräts, 30-Sekunden-Takt) und den Wecker für
     * die nächste stellen; [rearm] = false stellt ihn nur neu, wenn etwas verschickt wurde. Liefert die Anzahl.
     */
    suspend fun sendDue(now: Long = System.currentTimeMillis(), rearm: Boolean = true): Int {
        val count = mutex.withLock {
            dao.due(now).count { due -> claim(due.id)?.let { send(it) } ?: false }
        }
        if (rearm || count > 0) arm()
        if (count > 0) onSent()
        return count
    }

    /** Beim Löschen eines Chats: seine geplanten Nachrichten gleich mit. */
    suspend fun deleteForConversation(conversationId: String) {
        dao.deleteForConversation(conversationId)
        arm()
    }

    /** Nur wer die Nachricht zuerst entfernt, verschickt sie – so geht sie nie doppelt raus. */
    private suspend fun claim(id: String): ScheduledMessageEntity? {
        val message = dao.get(id) ?: return null
        return message.takeIf { dao.delete(id) > 0 }
    }

    /**
     * Scheitert schon das Senden selbst (nicht erst die Zustellung, die zeigt der Chat ohnehin als
     * fehlgeschlagen), steht die Nachricht als fehlgeschlagen im Chat – mit „Erneut senden“ statt verloren.
     * Geht nicht einmal das, kommt sie zurück in die Liste der geplanten.
     */
    private suspend fun send(m: ScheduledMessageEntity): Boolean {
        val id = try {
            repo.sendText(m.conversationId, m.text, m.replyToId, keepDraft = true, mentions = Mentions.decode(m.mentions))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Geplante Nachricht ließ sich nicht senden", e)
            val kept = runCatching { repo.addFailedText(m.conversationId, m.text, m.replyToId) }.getOrNull()
            if (kept == null) runCatching { dao.upsert(m) }.onFailure { Log.e(TAG, "Geplante Nachricht verloren", it) }
            return kept != null
        }
        // Chat weg, Gruppe verlassen oder Kontakt blockiert: dann geht sie nicht mehr raus.
        if (id == null) Log.i(TAG, "Geplante Nachricht für ${m.conversationId.take(8)} verworfen")
        return id != null
    }

    /** Wecker für die nächste geplante Nachricht stellen bzw. löschen, wenn keine mehr da ist. */
    suspend fun arm() {
        val am = alarms ?: return
        val next = dao.next()
        val pending = pendingIntent()
        if (next == null) {
            am.cancel(pending)
            return
        }
        val at = maxOf(next, System.currentTimeMillis() + 1_000)
        val alarm = Scheduling.alarmFor(canScheduleExact())
        try {
            when (alarm) {
                Scheduling.Alarm.EXACT -> am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
                Scheduling.Alarm.WINDOW -> am.setWindow(AlarmManager.RTC_WAKEUP, at, Scheduling.INEXACT_WINDOW_MS, pending)
            }
        } catch (e: SecurityException) {
            // Erlaubnis gerade entzogen: dann eben ungenau.
            Log.w(TAG, "Exakter Wecker nicht erlaubt, nehme ungenauen", e)
            am.setWindow(AlarmManager.RTC_WAKEUP, at, Scheduling.INEXACT_WINDOW_MS, pending)
        }
    }

    private fun pendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, ScheduledSendReceiver::class.java).setAction(ScheduledSendReceiver.ACTION_SEND_DUE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private companion object {
        const val TAG = "Scheduled"
        const val REQUEST_CODE = 4711
    }
}
