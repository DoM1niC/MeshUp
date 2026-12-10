package eu.threedns.meshup.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import eu.threedns.meshup.MeshUpApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Aktionen aus Benachrichtigungen: Antworten, Gelesen (Nachrichten bzw. eine Reaktion), Weggewischt, Anruf ablehnen/auflegen,
 * Vorbereiten abbrechen.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem): nichts tun statt abstürzen.
        val container = (context.applicationContext as MeshUpApp).takeIf { it.ready }?.container ?: return
        when (intent.action) {
            ACTION_DECLINE_CALL -> {
                container.calls.decline()
                return
            }
            ACTION_HANG_UP -> {
                container.calls.hangUp()
                return
            }
            // „Abbrechen“ beim Vorbereiten: Videos und Dateien bleiben als „nicht gesendet“ im Chat.
            ACTION_CANCEL_PREPARATION -> {
                container.mediaPrep.cancelAll()
                return
            }
            // Einladung zu einer Community (data.CommunityInvites): annehmen bzw. ablehnen, die Benachrichtigung ist danach weg.
            ACTION_ACCEPT_INVITE, ACTION_DECLINE_INVITE -> {
                val id = intent.getStringExtra(Notifier.EXTRA_INVITE) ?: return
                val pending = goAsync()
                container.appScope.launch {
                    try {
                        val error = if (intent.action == ACTION_ACCEPT_INVITE) container.communityInvites.accept(id) else container.communityInvites.decline(id)
                        container.notifier.cancelCommunityInvite(id)
                        if (error != null) {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                android.widget.Toast.makeText(context, error, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    } finally {
                        pending.finish()
                    }
                }
                return
            }
            // Feed (Notifier.notifyFeed): auf einen Kommentar bzw. eine Erwähnung reagieren oder antworten – danach ist sie weg.
            ACTION_FEED_LIKE, ACTION_FEED_REPLY -> {
                val author = intent.getStringExtra(Notifier.EXTRA_FEED_AUTHOR) ?: return
                val item = intent.getStringExtra(Notifier.EXTRA_FEED_POST) ?: return
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifier.KEY_REPLY)?.toString()
                val pending = goAsync()
                container.appScope.launch {
                    try {
                        val done = runCatching {
                            if (intent.action == ACTION_FEED_LIKE) container.feeds.likeFromNotice(author, item)
                            else !text.isNullOrBlank() && container.feeds.answerFromNotice(author, item, text)
                        }.getOrDefault(false)
                        val id = intent.getIntExtra(Notifier.EXTRA_NOTIFICATION_ID, 0)
                        if (intent.action == ACTION_FEED_REPLY) container.notifier.feedReplied(id, text, done) else container.notifier.cancelAlone(id)
                        if (done) {
                            // Die App ist zu: kurz verbinden wie bei einer Antwort im Chat, sonst bliebe es bis zum nächsten Öffnen liegen.
                            container.controller.onScheduledSend()
                            delay(FEED_WAIT_MS)
                        } else if (intent.action == ACTION_FEED_LIKE) {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                android.widget.Toast.makeText(context, eu.threedns.meshup.util.Strings.get(eu.threedns.meshup.R.string.feed_notif_gone), android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    } finally {
                        pending.finish()
                    }
                }
                return
            }
            ACTION_DISMISSED -> {
                // Weggewischt: Zusammenfassung anpassen (die letzte offene steht dann wieder allein). Wird
                // die ganze Gruppe weggewischt, entfernt die Systemoberfläche die Benachrichtigungen einzeln
                // nacheinander – erst danach aufräumen, sonst tauchte eine eben entfernte wieder auf.
                val id = intent.getIntExtra(Notifier.EXTRA_NOTIFICATION_ID, 0)
                // Gleich merken: Bis dahin holt keine stille Auffrischung die weggewischte zurück.
                container.notifier.noteDismissed(id)
                val pending = goAsync()
                container.appScope.launch {
                    try {
                        delay(Notifier.DISMISS_SETTLE_MS)
                        container.notifier.onDismissed(id)
                    } finally {
                        pending.finish()
                    }
                }
                return
            }
        }
        val conversationId = intent.getStringExtra(Notifier.EXTRA_CONVERSATION) ?: return
        val pending = goAsync()
        container.appScope.launch {
            try {
                // Inzwischen gesperrt (eine Benachrichtigung von vorher): weder antworten noch als gelesen markieren.
                if (container.db.conversations().isLocked(conversationId) == true && intent.action != ACTION_REACTION_SEEN) {
                    container.notifier.cancelConversation(conversationId)
                    return@launch
                }
                when (intent.action) {
                    ACTION_REPLY -> {
                        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifier.KEY_REPLY)?.toString()
                        // Wer antwortet, hat gelesen (wie bei WhatsApp): Lesebestätigung, sofern an – vor der Antwort, damit
                        // beim Absender erst die Haken blau werden und dann die Antwort kommt.
                        // Die Benachrichtigung bleibt dabei stehen (in Netz-Chats nähme das Lesen sie sonst weg, Notifier.whileReplying).
                        container.notifier.whileReplying(conversationId) { container.repository.markRead(conversationId) }
                        // Zeigte die Benachrichtigung zuletzt eine Thread-Nachricht, geht die Antwort in diesen Thread (data.Threads).
                        val thread = intent.getStringExtra(Notifier.EXTRA_THREAD)
                        val sent = if (!text.isNullOrBlank()) container.repository.sendText(conversationId, text, thread = thread) else null
                        // Stehen lassen und die eigene Antwort zeigen – so kann man direkt weiterschreiben.
                        // Die App ist zu: kurz verbinden wie bei einer geplanten Nachricht – im Push-Modus schläft die Engine sonst,
                        // und die Antwort (samt „gelesen“) bliebe mit der Uhr liegen, bis jemand MeshUp öffnet.
                        container.controller.onScheduledSend()
                        container.notifier.notifyReplied(conversationId, sent)
                        // Verweigert Android den Dienst, hält nur dieser Empfänger die App wach: kurz warten, bis sie raus ist.
                        if (sent != null) {
                            kotlinx.coroutines.withTimeoutOrNull(REPLY_WAIT_MS) {
                                while (container.db.messages().get(sent)?.status == eu.threedns.meshup.data.db.MessageStatus.PENDING) delay(250)
                            }
                        }
                    }
                    ACTION_MARK_READ -> {
                        container.repository.markRead(conversationId)
                        container.notifier.cancelConversation(conversationId)
                        // Ebenso kurz verbinden: Lesebestätigung und „gelesen“ für die eigenen anderen Geräte gehen gleich raus.
                        container.controller.onScheduledSend()
                    }
                    // „Gelesen“ an einer Reaktion: nur die Reaktion weg.
                    ACTION_REACTION_SEEN -> container.notifier.cancelReaction(conversationId)
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** So lange wartet der Empfänger höchstens, bis eine Antwort aus der Benachrichtigung gesendet ist (goAsync erlaubt etwa 10 s). */
        private const val REPLY_WAIT_MS = 6_000L
        const val ACTION_REPLY = "eu.threedns.meshup.REPLY"
        const val ACTION_MARK_READ = "eu.threedns.meshup.MARK_READ"
        const val ACTION_REACTION_SEEN = "eu.threedns.meshup.REACTION_SEEN"
        const val ACTION_DECLINE_CALL = "eu.threedns.meshup.DECLINE_CALL"
        const val ACTION_HANG_UP = "eu.threedns.meshup.HANG_UP"
        const val ACTION_DISMISSED = "eu.threedns.meshup.NOTIFICATION_DISMISSED"
        const val ACTION_CANCEL_PREPARATION = "eu.threedns.meshup.CANCEL_PREPARATION"
        const val ACTION_FEED_LIKE = "eu.threedns.meshup.FEED_LIKE"
        const val ACTION_FEED_REPLY = "eu.threedns.meshup.FEED_REPLY"
        /** So lange hält der Empfänger die App nach „Gefällt mir“/„Antworten“ am Feed wach, damit es rausgeht. */
        const val FEED_WAIT_MS = 4_000L
        const val ACTION_ACCEPT_INVITE = "eu.threedns.meshup.ACCEPT_INVITE"
        const val ACTION_DECLINE_INVITE = "eu.threedns.meshup.DECLINE_INVITE"
    }
}

/**
 * Nach dem Neustart wieder erreichbar sein (wenn im Hintergrund erlaubt). Wecker überleben einen
 * Neustart des Geräts nicht: geplante Nachrichten neu einplanen, Verpasstes gleich senden – ebenso
 * abgelaufene eigene Umfragen beenden (den Wecker für die nächste stellt PollEnds selbst).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem): nichts tun statt abstürzen.
        val container = (context.applicationContext as MeshUpApp).takeIf { it.ready }?.container ?: return
        container.controller.onBoot()
        val pending = goAsync()
        container.appScope.launch {
            try {
                container.scheduler.sendDue()
                container.pollEnds.closeDue()
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * Wecker für geplante Nachrichten: alles Fällige senden (und kurz verbinden); ebenso für das Ende eigener
 * Umfragen (Endstand schicken). Außerdem, wenn man „Wecker und Erinnerungen“ erlaubt: die Wecker neu
 * stellen – dann pünktlich (exakt).
 */
class ScheduledSendReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem): nichts tun statt abstürzen.
        val container = (context.applicationContext as MeshUpApp).takeIf { it.ready }?.container ?: return
        val pending = goAsync()
        container.appScope.launch {
            try {
                when (intent.action) {
                    ACTION_SEND_DUE -> {
                        container.scheduler.sendDue()
                        // Geplante Fotos u. Ä.: kurz warten, solange der Empfänger die App wach hält (goAsync, ~10 s).
                        container.scheduler.awaitSending(MEDIA_WAIT_MS)
                    }
                    ACTION_CLOSE_POLLS -> container.pollEnds.closeDue()
                    android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                        container.scheduler.arm()
                        container.pollEnds.arm()
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_SEND_DUE = "eu.threedns.meshup.SEND_SCHEDULED"

        /** So lange wartet der Empfänger höchstens auf geplante Medien (goAsync erlaubt etwa 10 s). */
        private const val MEDIA_WAIT_MS = 8_000L
        const val ACTION_CLOSE_POLLS = "eu.threedns.meshup.CLOSE_POLLS"
    }
}
