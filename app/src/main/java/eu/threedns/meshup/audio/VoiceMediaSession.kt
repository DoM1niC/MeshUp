package eu.threedns.meshup.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.ui.components.initialsOf
import eu.threedns.meshup.ui.theme.InitialsLight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import android.media.session.PlaybackState as SessionState

/**
 * Sprachnachrichten außerhalb des Chats steuern: eine MediaSession mit Medien-Benachrichtigung
 * (anhalten, fortsetzen, spulen – auch auf dem Sperrbildschirm und über Kopfhörer-Tasten).
 * Solange eine Nachricht läuft, hält [VoicePlaybackService] die App im Vordergrund; sonst
 * beendet Android sie im Hintergrund oder schaltet sie stumm.
 */
class VoiceMediaSession(
    private val context: Context,
    private val player: VoicePlayer,
    private val repository: ChatRepository,
    private val settings: SettingsRepository,
) {
    /** [art]: Profilfoto (Hintergrund des System-Players); [icon]: Foto oder Initialen. */
    private class Info(val conversationId: String, val title: String, val subtitle: String, val art: Bitmap?, val icon: Bitmap?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var session: MediaSession? = null
    private var info: Info? = null
    private var describing: Job? = null
    private var sync: Job? = null
    private var foreground = false

    // Zuletzt an die Session gemeldeter Stand; die Position rechnet das System daraus selbst hoch.
    private var current: String? = null
    private var reportedPlaying = false
    private var reportedSpeed = 1f
    private var reportedPos = 0L
    private var reportedAt = 0L
    private var reportedDuration = 0
    private var reportedEarpiece = false

    init {
        // Übrig von einem beendeten Prozess? Die Knöpfe darin hätten nichts mehr zu steuern.
        manager.cancel(NOTIFICATION_ID)
        scope.launch { player.state.collect { onState(it) } }
    }

    /** Läuft gerade eine Nachricht? Dann gehört der Dienst in den Vordergrund. */
    fun wantsForeground(): Boolean = session != null && player.state.value.playing

    /** Knöpfe der Benachrichtigung (bis Android 12; danach steuert das System die Session direkt). */
    fun handle(action: String?) {
        when (action) {
            VoiceActionReceiver.ACTION_PLAY_PAUSE -> if (player.state.value.messageId != null) player.playPause() else dismiss()
            VoiceActionReceiver.ACTION_STOP -> dismiss()
        }
    }

    private fun dismiss() {
        player.stop()
        release()
    }

    private fun onState(s: PlaybackState) {
        val id = s.messageId
        if (id == null) {
            if (current != null) {
                current = null
                // Nicht sofort abbauen: beim automatischen Weiterspielen folgt gleich die nächste Nachricht.
                scheduleSync()
            }
            return
        }
        val session = session ?: create()
        val newMessage = id != current
        if (newMessage) {
            current = id
            describe(id)
        }
        if (newMessage || s.earpiece != reportedEarpiece) {
            reportedEarpiece = s.earpiece
            // Lautstärketasten regeln an der Hörmuschel die Gesprächs-, sonst die Medienlautstärke.
            session.setPlaybackToLocal(attributes(s.earpiece))
        }
        if (newMessage || s.durationMs != reportedDuration) {
            reportedDuration = s.durationMs
            session.setMetadata(metadata())
        }
        if (newMessage || s.playing != reportedPlaying || s.speed != reportedSpeed || jumped(s)) {
            val toggled = newMessage || s.playing != reportedPlaying
            report(session, s)
            if (toggled) scheduleSync()
        }
    }

    /** Position weicht von der hochgerechneten ab: gespult oder an der Hörmuschel zurückgesprungen. */
    private fun jumped(s: PlaybackState): Boolean {
        val elapsed = if (reportedPlaying) ((SystemClock.elapsedRealtime() - reportedAt) * reportedSpeed).toLong() else 0L
        return abs(s.positionMs - (reportedPos + elapsed)) > JUMP_MS
    }

    private fun report(session: MediaSession, s: PlaybackState) {
        reportedPlaying = s.playing
        reportedSpeed = s.speed
        reportedPos = s.positionMs.toLong()
        reportedAt = SystemClock.elapsedRealtime()
        session.setPlaybackState(
            SessionState.Builder()
                .setActions(ACTIONS)
                .setState(
                    if (s.playing) SessionState.STATE_PLAYING else SessionState.STATE_PAUSED,
                    reportedPos,
                    if (s.playing) s.speed else 0f,
                    reportedAt,
                )
                .addCustomAction(
                    SessionState.CustomAction.Builder(CUSTOM_STOP, context.getString(R.string.voice_media_stop), R.drawable.ic_close).build(),
                )
                .build(),
        )
    }

    private fun create(): MediaSession {
        createChannel()
        val created = MediaSession(context, "MeshUpVoice")
        created.setCallback(
            object : MediaSession.Callback() {
                override fun onPlay() = player.resumeCurrent()
                override fun onPause() = player.pauseCurrent()
                override fun onSeekTo(pos: Long) = player.seekTo(pos.toInt())
                override fun onStop() = dismiss()
                override fun onCustomAction(action: String, extras: Bundle?) {
                    if (action == CUSTOM_STOP) dismiss()
                }
            },
            Handler(Looper.getMainLooper()),
        )
        created.isActive = true
        session = created
        return created
    }

    private fun describe(id: String) {
        describing?.cancel()
        info = null
        describing = scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { load(id) }.onFailure { Log.w(TAG, "Angaben zur Sprachnachricht", it) }.getOrNull()
            }
            if (current != id || loaded == null) return@launch
            info = loaded
            session?.setMetadata(metadata())
            session?.setSessionActivity(openChat(loaded.conversationId))
            scheduleSync()
        }
    }

    private suspend fun load(id: String): Info? {
        val m = repository.getMessage(id) ?: return null
        val conv = repository.getConversation(m.conversationId)
        val isGroup = conv?.type == ConversationType.GROUP
        val profile = settings.profile.value
        val sender = if (m.outgoing) {
            context.getString(R.string.voice_media_you)
        } else {
            repository.getContact(m.senderKey)?.displayName()
                ?: conv?.takeIf { isGroup }?.let { g -> repository.members(g.id).firstOrNull { it.memberKey == m.senderKey }?.name?.takeIf { it.isNotBlank() } }
                ?: ChatRepository.fallbackName(m.senderKey)
        }
        // Im Einzelchat bei eigenen Nachrichten: an wen; in Gruppen: welche Gruppe.
        val chat = when {
            isGroup -> conv.title
            m.outgoing -> conv?.peerKey?.let { repository.displayName(it) }
            else -> null
        }
        val subtitle = if (chat.isNullOrBlank()) {
            context.getString(R.string.voice_media_voice_message)
        } else {
            context.getString(R.string.voice_media_voice_message_in, chat)
        }
        val avatarPath = if (m.outgoing) profile.avatarPath else repository.getContact(m.senderKey)?.avatarPath
        val art = avatarPath?.let { square(it) }
        val icon = art ?: if (m.outgoing) initials(profile.name, profile.name) else initials(sender, m.senderKey)
        return Info(m.conversationId, sender, subtitle, art, icon)
    }

    private fun metadata(): MediaMetadata {
        val i = info
        return MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, i?.title ?: context.getString(R.string.voice_media_voice_message))
            .putString(MediaMetadata.METADATA_KEY_ARTIST, i?.subtitle.orEmpty())
            .putLong(MediaMetadata.METADATA_KEY_DURATION, reportedDuration.toLong())
            .apply { i?.art?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
            .build()
    }

    // ---------------------------------------------------------------- Benachrichtigung und Dienst

    /** Benachrichtigung zum aktuellen Stand – null, wenn nichts läuft. Auch für den Vordergrunddienst. */
    fun notification(): Notification? {
        val session = session ?: return null
        val s = player.state.value
        if (s.messageId == null) return null
        val i = info
        val toggle = Notification.Action.Builder(
            Icon.createWithResource(context, if (s.playing) R.drawable.ic_pause else R.drawable.ic_play),
            context.getString(if (s.playing) R.string.voice_media_pause else R.string.voice_media_play),
            action(VoiceActionReceiver.ACTION_PLAY_PAUSE),
        ).build()
        val stop = Notification.Action.Builder(
            Icon.createWithResource(context, R.drawable.ic_close),
            context.getString(R.string.voice_media_stop),
            action(VoiceActionReceiver.ACTION_STOP),
        ).build()
        fun builder() = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(BRAND_COLOR)
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1))
            .addAction(toggle)
            .addAction(stop)
            .setOngoing(s.playing)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setDeleteIntent(action(VoiceActionReceiver.ACTION_STOP))
        // Auf dem Sperrbildschirm ohne Namen und Bild.
        val public = builder().setContentTitle(context.getString(R.string.voice_media_voice_message)).build()
        return builder()
            .setContentTitle(i?.title ?: context.getString(R.string.voice_media_voice_message))
            .setContentText(i?.subtitle)
            .setLargeIcon(i?.icon)
            .setContentIntent(i?.let { openChat(it.conversationId) })
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .build()
    }

    /** Für den Dienst, falls die Wiedergabe schon vorbei ist, bevor er startet. */
    fun placeholder(): Notification {
        createChannel()
        return Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.voice_media_voice_message))
            .build()
    }

    private fun scheduleSync() {
        sync?.cancel()
        sync = scope.launch {
            delay(SYNC_DELAY_MS)
            applySync()
        }
    }

    private fun applySync() {
        val s = player.state.value
        if (s.messageId == null) {
            release()
            return
        }
        if (s.playing && !foreground) {
            foreground = true
            try {
                ContextCompat.startForegroundService(context, Intent(context, VoicePlaybackService::class.java))
            } catch (e: Exception) {
                // Ab Android 12 aus dem Hintergrund nur mit Ausnahme erlaubt – dann eben ohne Dienst.
                Log.w(TAG, "Wiedergabe ohne Vordergrunddienst", e)
                foreground = false
            }
        } else if (!s.playing && foreground) {
            foreground = false
            VoicePlaybackService.leaveForeground(keepNotification = true)
        }
        notification()?.let { n -> runCatching { manager.notify(NOTIFICATION_ID, n) }.onFailure { Log.w(TAG, "Benachrichtigung", it) } }
    }

    private fun release() {
        sync?.cancel()
        describing?.cancel()
        info = null
        current = null
        foreground = false
        VoicePlaybackService.leaveForeground(keepNotification = false)
        manager.cancel(NOTIFICATION_ID)
        session?.run {
            isActive = false
            release()
        }
        session = null
    }

    private fun action(name: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        name.hashCode(),
        Intent(context, VoiceActionReceiver::class.java).setAction(name),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openChat(conversationId: String): PendingIntent = PendingIntent.getActivity(
        context,
        REQUEST_OPEN_CHAT,
        Intent(context, MainActivity::class.java)
            .setAction(Notifier.ACTION_OPEN_CHAT)
            .putExtra(Notifier.EXTRA_CONVERSATION, conversationId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.voice_media_channel), NotificationManager.IMPORTANCE_LOW).apply {
            description = context.getString(R.string.voice_media_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun attributes(earpiece: Boolean): AudioAttributes = AudioAttributes.Builder()
        .setUsage(if (earpiece) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Profilbild quadratisch – rund schneidet das System selbst zu. */
    private fun square(path: String): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= ART_SIZE) sample *= 2
        val src = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val size = minOf(src.width, src.height)
        Bitmap.createBitmap(src, (src.width - size) / 2, (src.height - size) / 2, size, size)
    }.getOrNull()

    /** Ohne Profilbild: Initialen auf der Farbe des Kontakts, wie in der App. */
    private fun initials(name: String?, colorKey: String): Bitmap? {
        val text = initialsOf(name) ?: return null
        val (bg, fg) = InitialsLight[Math.floorMod(colorKey.hashCode(), InitialsLight.size)]
        val out = Bitmap.createBitmap(ART_SIZE, ART_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(bg.toArgb())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fg.toArgb()
            textSize = ART_SIZE * if (text.length > 1) 0.38f else 0.46f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(text, ART_SIZE / 2f, ART_SIZE / 2f - (paint.descent() + paint.ascent()) / 2, paint)
        return out
    }

    companion object {
        private const val TAG = "VoiceMediaSession"
        const val CHANNEL_ID = "voice_playback"
        /** Eigene ID – 5 war schon die Zusammenfassung der Nachrichten, beide ersetzten sich gegenseitig. */
        const val NOTIFICATION_ID = Notifier.ID_VOICE_PLAYBACK
        private const val REQUEST_OPEN_CHAT = 0x766F
        private const val CUSTOM_STOP = "stop"
        private const val SYNC_DELAY_MS = 300L
        private const val JUMP_MS = 700L
        private const val ART_SIZE = 256
        private const val BRAND_COLOR = 0xFF0078D4.toInt()
        private const val ACTIONS = SessionState.ACTION_PLAY or SessionState.ACTION_PAUSE or
            SessionState.ACTION_PLAY_PAUSE or SessionState.ACTION_SEEK_TO or SessionState.ACTION_STOP
    }
}
