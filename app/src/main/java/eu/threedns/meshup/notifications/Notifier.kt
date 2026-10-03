package eu.threedns.meshup.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import eu.threedns.meshup.data.db.MessageEntity
import androidx.compose.ui.graphics.toArgb
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.util.Strings

class Notifier(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsRepository,
) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        createChannels()
    }

    fun createChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        // Wie bei WhatsApp getrennt: Ton, Vibration, Licht und Priorität stellt man je Kanal in Android ein.
        nm.deleteNotificationChannel(LEGACY_CHANNEL_MESSAGES)
        val direct = NotificationChannel(CHANNEL_DIRECT, Strings.get(R.string.notif_channel_direct), NotificationManager.IMPORTANCE_HIGH).apply {
            description = Strings.get(R.string.notif_channel_direct_desc)
            enableVibration(true)
            enableLights(true)
        }
        val groups = NotificationChannel(CHANNEL_GROUPS, Strings.get(R.string.notif_channel_groups), NotificationManager.IMPORTANCE_HIGH).apply {
            description = Strings.get(R.string.notif_channel_groups_desc)
            enableVibration(true)
            enableLights(true)
        }
        val reactions = NotificationChannel(CHANNEL_REACTIONS, Strings.get(R.string.notif_channel_reactions), NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = Strings.get(R.string.notif_channel_reactions_desc)
        }
        val calls = NotificationChannel(CHANNEL_CALLS, Strings.get(R.string.notif_channel_calls), NotificationManager.IMPORTANCE_HIGH).apply {
            description = Strings.get(R.string.notif_channel_calls_desc)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 600, 800, 600)
        }
        val ongoing = NotificationChannel(CHANNEL_ONGOING_CALL, Strings.get(R.string.notif_channel_ongoing_calls), NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            enableVibration(false)
        }
        val missed = NotificationChannel(CHANNEL_MISSED, Strings.get(R.string.notif_channel_missed_calls), NotificationManager.IMPORTANCE_DEFAULT)
        val service = NotificationChannel(CHANNEL_SERVICE, Strings.get(R.string.notif_channel_service), NotificationManager.IMPORTANCE_MIN).apply {
            description = Strings.get(R.string.notif_channel_service_desc)
            setShowBadge(false)
        }
        val live = NotificationChannel(CHANNEL_LIVE_LOCATION, Strings.get(R.string.notif_channel_live_location), NotificationManager.IMPORTANCE_LOW).apply {
            description = Strings.get(R.string.notif_channel_live_location_desc)
            setShowBadge(false)
        }
        nm.createNotificationChannels(listOf(direct, groups, reactions, calls, ongoing, missed, service, live))
    }

    /** Prüft die Berechtigung direkt vor dem Senden (Android 13+ kann sie jederzeit entziehen). */
    fun post(id: Int, notification: Notification) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { manager.notify(id, notification) }
    }

    private fun canPost(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    // ---------------------------------------------------------------- Nachrichten

    /** Zeigt bzw. aktualisiert die Benachrichtigung eines Chats aus den ungelesenen Nachrichten. */
    suspend fun notifyConversation(conversationId: String, force: Boolean = false, fallbackText: String? = null) {
        if (!settings.settings.value.notifications || !canPost()) return
        val conv = db.conversations().get(conversationId) ?: return
        if (conv.muted) return
        // App-Sperre mit verborgenem Inhalt: eine gemeinsame Benachrichtigung ohne Namen und Text.
        if (settings.settings.value.hideNotificationContent) {
            manager.cancel(conversationId.hashCode())
            postHidden(force)
            return
        }
        val unread = db.messages().unreadForNotification(conversationId, 8).reversed()
        if (unread.isEmpty() && !force) {
            cancelConversation(conversationId)
            return
        }
        postConversation(conv, unread, fallbackText, silent = false)
    }

    /**
     * Nach einer Antwort aus der Benachrichtigung: wie bei WhatsApp stehen bleiben und die eigene
     * Antwort (mit eigenem Profilbild) im Verlauf zeigen – ohne erneut zu klingeln.
     */
    suspend fun notifyReplied(conversationId: String) {
        if (!settings.settings.value.notifications || !canPost() || settings.settings.value.hideNotificationContent) return
        val conv = db.conversations().get(conversationId) ?: return
        val recent = db.messages().latestForNotification(conversationId, 6).reversed()
        if (recent.isEmpty()) return cancelConversation(conversationId)
        postConversation(conv, recent, null, silent = true)
    }

    private suspend fun postConversation(conv: eu.threedns.meshup.data.db.ConversationEntity, list: List<MessageEntity>, fallbackText: String?, silent: Boolean) {
        val conversationId = conv.id
        val unread = list
        val isGroup = conv.type == ConversationType.GROUP
        val title = if (isGroup) conv.title ?: Strings.get(R.string.data_group) else contactName(conv.peerKey!!)
        val profile = settings.profile.value
        val me = Person.Builder()
            .setName(Strings.get(R.string.data_you))
            .setKey("me")
            .setIcon(personIcon(profile.name, profile.name, profile.avatarPath))
            .build()
        val style = NotificationCompat.MessagingStyle(me)
            .setConversationTitle(if (isGroup) title else null)
            .setGroupConversation(isGroup)
        val persons = HashMap<String, Person>()
        suspend fun person(key: String): Person = persons.getOrPut(key) {
            val contact = db.contacts().get(key)
            val name = contact?.displayName() ?: ChatRepository.fallbackName(key)
            Person.Builder()
                .setKey(key)
                .setName(name)
                .setIcon(personIcon(name, key, contact?.avatarPath))
                .build()
        }
        if (unread.isEmpty()) {
            style.addMessage(fallbackText ?: Strings.get(R.string.notif_new_activity), System.currentTimeMillis(), person(conv.peerKey ?: conv.id))
        }
        for (m in unread) {
            val text = when (m.kind) {
                MessageKind.IMAGE -> "📷 " + (m.text ?: Strings.get(R.string.data_photo))
                MessageKind.VOICE -> "🎤 " + Strings.get(R.string.notif_voice_message_duration, formatDuration(m.mediaDuration / 1000))
                MessageKind.FILE -> {
                    val f = m.fileId?.let { db.files().get(it) }
                    (if (f?.mime?.startsWith("video/") == true) "🎬 " else "📎 ") + (m.text ?: f?.name ?: Strings.get(R.string.data_file))
                }
                MessageKind.LOCATION -> "📍 " + Strings.get(if (m.liveUntil > 0) R.string.data_live_location else R.string.data_location)
                MessageKind.POLL -> Strings.get(R.string.poll_preview, m.text ?: "")
                else -> m.text ?: ""
            }
            // null = vom Nutzer selbst (MessagingStyle zeigt dann „Du“ mit eigenem Bild).
            style.addMessage(text, m.timestamp, if (m.outgoing) null else person(m.senderKey))
        }

        val notificationId = conversationId.hashCode()
        val open = PendingIntent.getActivity(
            context,
            notificationId,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_CHAT)
                .putExtra(EXTRA_CONVERSATION, conversationId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val replyIntent = PendingIntent.getBroadcast(
            context,
            notificationId,
            Intent(context, NotificationActionReceiver::class.java)
                .setAction(NotificationActionReceiver.ACTION_REPLY)
                .putExtra(EXTRA_CONVERSATION, conversationId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val readIntent = PendingIntent.getBroadcast(
            context,
            notificationId + 1,
            Intent(context, NotificationActionReceiver::class.java)
                .setAction(NotificationActionReceiver.ACTION_MARK_READ)
                .putExtra(EXTRA_CONVERSATION, conversationId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val replyAction = NotificationCompat.Action.Builder(R.drawable.ic_reply, Strings.get(R.string.notif_action_reply), replyIntent)
            .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel(Strings.get(R.string.notif_reply_label)).build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()
        val readAction = NotificationCompat.Action.Builder(R.drawable.ic_done_all, Strings.get(R.string.notif_action_mark_read), readIntent)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()

        val notification = NotificationCompat.Builder(context, if (isGroup) CHANNEL_GROUPS else CHANNEL_DIRECT)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setStyle(style)
            .setContentTitle(title)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(silent)
            .setSilent(silent)
            .setNumber(unread.count { !it.outgoing })
            .addAction(replyAction)
            .addAction(readAction)
            .build()
        post(notificationId, notification)
    }

    fun cancelConversation(conversationId: String) {
        manager.cancel(conversationId.hashCode())
        // Die gemeinsame Benachrichtigung ohne Inhalt verrät keinen Chat – wer liest, braucht sie nicht mehr.
        if (settings.settings.value.hideNotificationContent) manager.cancel(ID_HIDDEN_MESSAGES)
    }

    /** App-Sperre mit verborgenem Inhalt: eine Benachrichtigung für alle Chats – ohne Namen, Text und Antworten. */
    private suspend fun postHidden(force: Boolean) {
        val count = db.conversations().unreadTotal()
        if (count == 0 && !force) {
            manager.cancel(ID_HIDDEN_MESSAGES)
            return
        }
        val open = PendingIntent.getActivity(
            context,
            ID_HIDDEN_MESSAGES,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_DIRECT)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(Strings.get(R.string.app_name))
            .setContentText(
                if (count == 0) Strings.get(R.string.notif_new_activity) else Strings.plural(R.plurals.applock_notification_messages, count, count),
            )
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setNumber(count)
            .build()
        post(ID_HIDDEN_MESSAGES, notification)
    }

    /** Dauerhafte Benachrichtigung, solange der Live-Standort geteilt wird — mit „Beenden". */
    fun liveLocationNotification(chats: Int, until: Long, stop: PendingIntent): Notification {
        val open = PendingIntent.getActivity(
            context,
            ID_LIVE_LOCATION,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_LIVE_LOCATION)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(Strings.get(R.string.notif_live_location_title))
            .setContentText(
                Strings.plural(R.plurals.notif_live_location_chats, chats, chats).let { where ->
                    if (until > 0) {
                        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, java.util.Locale.getDefault()).format(java.util.Date(until))
                        Strings.get(R.string.notif_live_location_until, where, time)
                    } else {
                        where
                    }
                },
            )
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_LOCATION_SHARING)
            .addAction(0, Strings.get(R.string.notif_action_stop), stop)
            .build()
    }

    /** „Laura hat mit ❤️ auf deine Nachricht reagiert" — nur für eigene Nachrichten. */
    suspend fun notifyReaction(conversationId: String, reactorKey: String, emoji: String, preview: String) {
        val s = settings.settings.value
        // Ohne Inhalt in Benachrichtigungen verriete schon die Reaktion zu viel.
        if (!s.notifications || !canPost() || s.hideNotificationContent) return
        val conv = db.conversations().get(conversationId) ?: return
        val isGroup = conv.type == ConversationType.GROUP
        if (conv.muted || (isGroup && !s.reactionNotificationsGroup) || (!isGroup && !s.reactionNotificationsDirect)) return
        val who = contactName(reactorKey)
        val id = ("r:" + conversationId).hashCode()
        val open = PendingIntent.getActivity(
            context,
            id,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_CHAT)
                .putExtra(EXTRA_CONVERSATION, conversationId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_REACTIONS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(if (isGroup) conv.title ?: Strings.get(R.string.data_group) else who)
            .setContentText(
                if (isGroup) {
                    Strings.get(R.string.notif_reaction_group, who, emoji, preview.take(60))
                } else {
                    Strings.get(R.string.notif_reaction, emoji, preview.take(60))
                },
            )
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .build()
        post(id, notification)
    }

    private suspend fun contactName(key: String): String =
        db.contacts().get(key)?.displayName() ?: ChatRepository.fallbackName(key)

    // ---------------------------------------------------------------- Anrufe

    private fun callPerson(name: String, avatarPath: String?): Person =
        Person.Builder()
            .setName(name)
            .setImportant(true)
            .setIcon(avatarPath?.let { loadCircle(it) }?.let { IconCompat.createWithBitmap(it) })
            .build()

    /** [text] ersetzt „Eingehender Anruf“, etwa „Gruppenanruf · Anna ruft an“. */
    fun incomingCallNotification(callId: String, name: String, avatarPath: String?, video: Boolean = false, text: String? = null): Notification {
        val fullScreen = PendingIntent.getActivity(
            context,
            REQUEST_CALL_SCREEN,
            CallActivity.intent(context, null),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val answer = PendingIntent.getActivity(
            context,
            REQUEST_CALL_ANSWER,
            CallActivity.intent(context, CallActivity.ACTION_ANSWER),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val decline = PendingIntent.getBroadcast(
            context,
            REQUEST_CALL_DECLINE,
            Intent(context, NotificationActionReceiver::class.java)
                .setAction(NotificationActionReceiver.ACTION_DECLINE_CALL)
                .putExtra(EXTRA_CALL_ID, callId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(if (video) R.drawable.ic_videocam else R.drawable.ic_call)
            .setColor(BRAND_COLOR)
            .setContentTitle(name)
            .setContentText(text ?: Strings.get(if (video) R.string.video_incoming else R.string.notif_incoming_call))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setFullScreenIntent(fullScreen, true)
            .setContentIntent(fullScreen)
            .setOngoing(true)
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(callPerson(name, avatarPath), decline, answer).setIsVideo(video))
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        return n
    }

    fun showIncomingCall(callId: String, name: String, avatarPath: String?, video: Boolean = false, text: String? = null) {
        if (!canPost()) return
        post(ID_INCOMING_CALL, incomingCallNotification(callId, name, avatarPath, video, text))
    }

    fun cancelIncomingCall() = manager.cancel(ID_INCOMING_CALL)

    fun ongoingCallNotification(name: String, avatarPath: String?, connectedAt: Long?, status: String, video: Boolean = false): Notification {
        val open = PendingIntent.getActivity(
            context,
            REQUEST_CALL_SCREEN,
            CallActivity.intent(context, null),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hangUp = PendingIntent.getBroadcast(
            context,
            REQUEST_CALL_HANGUP,
            Intent(context, NotificationActionReceiver::class.java).setAction(NotificationActionReceiver.ACTION_HANG_UP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ONGOING_CALL)
            .setSmallIcon(if (video) R.drawable.ic_videocam else R.drawable.ic_call)
            .setColor(BRAND_COLOR)
            .setContentTitle(name)
            .setContentText(status)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setStyle(NotificationCompat.CallStyle.forOngoingCall(callPerson(name, avatarPath), hangUp).setIsVideo(video))
        if (connectedAt != null) builder.setUsesChronometer(true).setWhen(connectedAt)
        return builder.build()
    }

    /** [peerKey] = Chat, der beim Antippen aufgeht (bei einem Gruppenanruf, [group], die Gruppe). */
    fun showMissedCall(peerKey: String, name: String, avatarPath: String?, time: Long, video: Boolean = false, group: Boolean = false) {
        if (!canPost()) return
        val open = PendingIntent.getActivity(
            context,
            peerKey.hashCode() + 7,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_CHAT)
                .putExtra(EXTRA_CONVERSATION, peerKey)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_call_missed)
            .setColor(BRAND_COLOR)
            .setLargeIcon(avatarPath?.let { loadCircle(it) })
            .setContentTitle(Strings.get(if (group) R.string.data_group_call_missed else if (video) R.string.video_call_missed else R.string.data_call_missed))
            .setContentText(name)
            .setWhen(time)
            .setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        post(ID_MISSED_BASE + (peerKey.hashCode() and 0xffff), n)
    }

    // ---------------------------------------------------------------- Dienst

    fun serviceNotification(peers: Int, relayed: Int): Notification {
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = buildString {
            append(
                if (peers == 0) {
                    Strings.get(R.string.notif_service_searching)
                } else {
                    Strings.plural(R.plurals.notif_service_connected, peers, peers)
                },
            )
            if (relayed > 0) append(" · ").append(Strings.plural(R.plurals.notif_service_relaying, relayed, relayed))
        }
        return NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setContentTitle(Strings.get(R.string.notif_service_title))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /** Profilbild rund ausgeschnitten – oder Initialen auf der Farbe des Kontakts (wie in der App). */
    private fun personIcon(name: String?, colorKey: String, avatarPath: String?): IconCompat? {
        avatarPath?.let { loadCircle(it) }?.let { return IconCompat.createWithBitmap(it) }
        val initials = eu.threedns.meshup.ui.components.initialsOf(name) ?: return null
        val (bg, fg) = eu.threedns.meshup.ui.theme.InitialsLight[Math.floorMod(colorKey.hashCode(), eu.threedns.meshup.ui.theme.InitialsLight.size)]
        val size = 128
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg.toArgb() }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.color = fg.toArgb()
        paint.textSize = if (initials.length > 1) size * 0.38f else size * 0.46f
        paint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER
        val y = size / 2f - (paint.descent() + paint.ascent()) / 2
        canvas.drawText(initials, size / 2f, y, paint)
        return IconCompat.createWithBitmap(out)
    }

    private fun loadCircle(path: String): Bitmap? = runCatching {
        val src = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = 2 }) ?: return null
        val size = minOf(src.width, src.height)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val left = (src.width - size) / 2
        val top = (src.height - size) / 2
        canvas.drawBitmap(src, Rect(left, top, left + size, top + size), Rect(0, 0, size, size), paint)
        out
    }.getOrNull()

    companion object {
        private const val LEGACY_CHANNEL_MESSAGES = "messages"
        const val CHANNEL_DIRECT = "messages_direct"
        const val CHANNEL_GROUPS = "messages_groups"
        const val CHANNEL_REACTIONS = "reactions"
        const val CHANNEL_LIVE_LOCATION = "live_location"
        const val CHANNEL_CALLS = "calls_incoming"
        const val CHANNEL_ONGOING_CALL = "calls_ongoing"
        const val CHANNEL_MISSED = "calls_missed"
        const val CHANNEL_SERVICE = "service"

        const val ID_SERVICE = 1
        const val ID_INCOMING_CALL = 2
        const val ID_ONGOING_CALL = 3
        const val ID_LIVE_LOCATION = 4
        private const val ID_HIDDEN_MESSAGES = 5
        private const val ID_MISSED_BASE = 100_000

        private const val REQUEST_CALL_SCREEN = 10
        private const val REQUEST_CALL_ANSWER = 11
        private const val REQUEST_CALL_DECLINE = 12
        private const val REQUEST_CALL_HANGUP = 13

        const val ACTION_OPEN_CHAT = "eu.threedns.meshup.OPEN_CHAT"
        const val EXTRA_CONVERSATION = "conversation"
        const val EXTRA_CALL_ID = "call_id"
        const val KEY_REPLY = "reply"

        private const val BRAND_COLOR = 0xFF0078D4.toInt()

        fun formatDuration(seconds: Int): String {
            val s = seconds.coerceAtLeast(0)
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
    }
}
