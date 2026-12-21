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
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.ui.components.initialsOf
import eu.threedns.meshup.ui.theme.InitialsLight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import android.media.session.PlaybackState as SessionState

/**
 * Sprachnachrichten und Musik (Tondateien aus Datei-Nachrichten, [MusicPlayer]) außerhalb des Chats steuern: eine
 * MediaSession mit Medien-Benachrichtigung (anhalten, fortsetzen, spulen – auch auf dem Sperrbildschirm und über
 * Kopfhörer-Tasten). Es gibt nur eine Benachrichtigung: Sie zeigt, was zuletzt zu spielen begann; hält es an, bleibt es
 * dort. Solange etwas läuft, hält [VoicePlaybackService] die App im Vordergrund; sonst beendet Android sie im
 * Hintergrund oder schaltet sie stumm.
 */
class VoiceMediaSession(
    private val context: Context,
    private val player: VoicePlayer,
    private val music: MusicPlayer,
    private val tags: AudioTagReader,
    private val repository: ChatRepository,
    private val settings: SettingsRepository,
) {
    private enum class Source { VOICE, MUSIC }

    /** Stand dessen, was die Benachrichtigung zeigt. */
    private data class Now(
        val source: Source,
        val messageId: String,
        val fileId: String?,
        val fileName: String?,
        val playing: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val speed: Float,
        val earpiece: Boolean,
    )

    /**
     * [art]: Profilfoto bzw. Cover (Hintergrund des System-Players); [icon]: Foto, Cover oder Initialen. [tagged]: false,
     * solange die Tags einer Tondatei fehlen (sie lädt noch) – sind sie da, wird neu beschrieben.
     */
    private class Info(
        val conversationId: String,
        val title: String,
        val subtitle: String,
        val album: String?,
        val art: Bitmap?,
        val icon: Bitmap?,
        val tagged: Boolean = true,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var session: MediaSession? = null
    private var info: Info? = null
    private var describing: Job? = null
    private var sync: Job? = null
    private var foreground = false

    /** Zuletzt aktive Quelle und ihr Stand. */
    private var source: Source? = null
    private var now: Now? = null

    // Zuletzt an die Session gemeldeter Stand; die Position rechnet das System daraus selbst hoch.
    private var current: String? = null
    private var reportedPlaying = false
    private var reportedSpeed = 1f
    private var reportedPos = 0L
    private var reportedAt = 0L
    private var reportedDuration = 0L
    private var reportedEarpiece = false

    init {
        // Übrig von einem beendeten Prozess? Die Knöpfe darin hätten nichts mehr zu steuern.
        manager.cancel(NOTIFICATION_ID)
        scope.launch { combine(player.state, music.state, ::pick).collect { onState(it) } }
    }

    /** Läuft gerade etwas? Dann gehört der Dienst in den Vordergrund. */
    fun wantsForeground(): Boolean = session != null && now?.playing == true

    /** Knöpfe der Benachrichtigung (bis Android 12; danach steuert das System die Session direkt). */
    fun handle(action: String?) {
        when (action) {
            VoiceActionReceiver.ACTION_PLAY_PAUSE -> if (now != null) playPause() else dismiss()
            VoiceActionReceiver.ACTION_STOP -> dismiss()
        }
    }

    private fun playPause() = when (now?.source) {
        Source.VOICE -> player.playPause()
        Source.MUSIC -> music.playPause()
        null -> Unit
    }

    private fun resume() = when (now?.source) {
        Source.VOICE -> player.resumeCurrent()
        Source.MUSIC -> music.play()
        null -> Unit
    }

    private fun pause() = when (now?.source) {
        Source.VOICE -> player.pauseCurrent()
        Source.MUSIC -> music.pause()
        null -> Unit
    }

    private fun seekTo(pos: Long) = when (now?.source) {
        Source.VOICE -> player.seekTo(pos.toInt())
        Source.MUSIC -> music.seekTo(pos)
        null -> Unit
    }

    /** Weggewischt bzw. „Beenden“: beides aufhören – sonst käme die angehaltene andere Quelle wieder hoch. */
    private fun dismiss() {
        player.stop()
        music.stop()
        release()
    }

    /** Welche Quelle die Benachrichtigung zeigt: die zuletzt gestartete; hält sie an, bleibt sie. */
    private fun pick(v: PlaybackState, m: MusicState): Now? {
        val voice = v.messageId?.let {
            Now(Source.VOICE, it, null, null, v.playing, v.positionMs.toLong(), v.durationMs.toLong(), v.speed, v.earpiece)
        }
        val track = m.messageId?.let {
            Now(Source.MUSIC, it, m.fileId, m.fileName, m.playing, m.positionMs.toLong(), m.durationMs.toLong(), m.speed, false)
        }
        source = when {
            voice?.playing == true && track?.playing != true -> Source.VOICE
            track?.playing == true && voice?.playing != true -> Source.MUSIC
            source == Source.VOICE && voice != null -> Source.VOICE
            source == Source.MUSIC && track != null -> Source.MUSIC
            voice != null -> Source.VOICE
            track != null -> Source.MUSIC
            else -> null
        }
        return when (source) {
            Source.VOICE -> voice
            Source.MUSIC -> track
            null -> null
        }
    }

    private fun onState(s: Now?) {
        now = s
        if (s == null) {
            if (current != null) {
                current = null
                // Nicht sofort abbauen: beim automatischen Weiterspielen folgt gleich die nächste Nachricht.
                scheduleSync()
            }
            return
        }
        val session = session ?: create()
        val key = s.source.name + ":" + s.messageId
        val newItem = key != current
        if (newItem) {
            current = key
            describe(key, s)
        } else if (info?.tagged == false && s.fileId?.let { tags.cached(it) } != null) {
            // Die Tondatei ist inzwischen ganz da und gelesen: Titel, Interpret und Cover nachtragen.
            describe(key, s)
        }
        if (newItem || s.earpiece != reportedEarpiece) {
            reportedEarpiece = s.earpiece
            // Lautstärketasten regeln an der Hörmuschel die Gesprächs-, sonst die Medienlautstärke.
            session.setPlaybackToLocal(attributes(s.source, s.earpiece))
        }
        if (newItem || s.durationMs != reportedDuration) {
            reportedDuration = s.durationMs
            session.setMetadata(metadata())
        }
        if (newItem || s.playing != reportedPlaying || s.speed != reportedSpeed || jumped(s)) {
            val toggled = newItem || s.playing != reportedPlaying
            report(session, s)
            if (toggled) scheduleSync()
        }
    }

    /** Position weicht von der hochgerechneten ab: gespult oder an der Hörmuschel zurückgesprungen. */
    private fun jumped(s: Now): Boolean {
        val elapsed = if (reportedPlaying) ((SystemClock.elapsedRealtime() - reportedAt) * reportedSpeed).toLong() else 0L
        return abs(s.positionMs - (reportedPos + elapsed)) > JUMP_MS
    }

    private fun report(session: MediaSession, s: Now) {
        reportedPlaying = s.playing
        reportedSpeed = s.speed
        reportedPos = s.positionMs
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
                override fun onPlay() = resume()
                override fun onPause() = pause()
                override fun onSeekTo(pos: Long) = seekTo(pos)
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

    private fun describe(key: String, s: Now) {
        describing?.cancel()
        info = null
        describing = scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { if (s.source == Source.MUSIC) loadMusic(s) else load(s.messageId) }
                    .onFailure { Log.w(TAG, "Angaben zur Wiedergabe", it) }
                    .getOrNull()
            }
            if (current != key || loaded == null) return@launch
            info = loaded
            session?.setMetadata(metadata())
            session?.setSessionActivity(openChat(loaded.conversationId))
            scheduleSync()
        }
    }

    /**
     * Gesperrter Chat bzw. kein Inhalt in Benachrichtigungen (App-Sperre): Weder Namen noch Bild – die Angaben der Sitzung zeigt
     * der System-Player auch auf dem Sperrbildschirm, dagegen hilft die öffentliche Fassung der Benachrichtigung nicht.
     */
    private fun hidden(conv: ConversationEntity?): Boolean = settings.settings.value.hideNotificationContent || conv?.locked == true

    private suspend fun load(id: String): Info? {
        val m = repository.getMessage(id) ?: return null
        val conv = repository.getConversation(m.conversationId)
        if (hidden(conv)) return Info(m.conversationId, defaultTitle(), "", null, null, null)
        val profile = settings.profile.value
        val sender = senderName(m, conv)
        // Im Einzelchat bei eigenen Nachrichten: an wen; in Gruppen: welche Gruppe.
        val chat = chatName(m, conv)
        val subtitle = if (chat.isNullOrBlank()) {
            context.getString(R.string.voice_media_voice_message)
        } else {
            context.getString(R.string.voice_media_voice_message_in, chat)
        }
        val avatarPath = if (m.outgoing) profile.avatarPath else repository.avatarPathOf(m.senderKey)
        val art = avatarPath?.let { square(it) }
        val icon = art ?: if (m.outgoing) initials(profile.name, profile.name) else initials(sender, m.senderKey)
        return Info(m.conversationId, sender, subtitle, null, art, icon)
    }

    /** Musik: Titel und Interpret aus den Tags (sonst der Dateiname), dazu wer sie geschickt hat; Cover als Bild. */
    private suspend fun loadMusic(s: Now): Info? {
        val m = repository.getMessage(s.messageId) ?: return null
        val conv = repository.getConversation(m.conversationId)
        if (hidden(conv)) return Info(m.conversationId, defaultTitle(), "", null, noteIcon(), noteIcon())
        // Noch nicht ganz geladen: dann gibt es noch keine Tags – nur, was der Absender mitschickte.
        val read = s.fileId?.let { tags.cached(it) ?: runCatching { tags.read(it) }.getOrNull() }
        val title = AudioFiles.title(read?.title, s.fileName)
        val from = chatName(m, conv)?.let { "${senderName(m, conv)} · $it" } ?: senderName(m, conv)
        val subtitle = listOfNotNull(AudioFiles.artist(read?.artist, read?.albumArtist), from).joinToString(" · ")
        // Ohne Cover die Note – auch als Bild des System-Players (aus dem kleinen Symbol würde es dort pixelig).
        val art = read?.cover ?: m.mediaPath?.let { square(it) } ?: noteIcon()
        return Info(m.conversationId, title, subtitle, read?.album?.trim()?.takeIf { it.isNotEmpty() }, art, art, tagged = read != null)
    }

    /**
     * Wer die Nachricht geschickt hat: MeshUp-Kontakt, Mitglied der Gruppe (auch einer Gruppe in WhatsApp oder Matrix) bzw.
     * Kontakt in einem anderen Netz mit dem Namen laut Bridge – nie dessen interne ID („~x:6f9684“).
     */
    private suspend fun senderName(m: MessageEntity, conv: ConversationEntity?): String {
        if (m.outgoing) return context.getString(R.string.voice_media_you)
        return repository.getContact(m.senderKey)?.displayName()
            ?: conv?.takeIf { isGroup(it) }?.let { g -> repository.members(g.id).firstOrNull { it.memberKey == m.senderKey }?.name?.takeIf { it.isNotBlank() } }
            ?: repository.displayName(m.senderKey)
    }

    /** Gruppe – in MeshUp oder in einem anderen Netz (Netz-Chat ohne Gegenüber). */
    private fun isGroup(conv: ConversationEntity): Boolean =
        conv.type == ConversationType.GROUP || (conv.type == ConversationType.NETWORK && conv.peerKey == null)

    /** Im Einzelchat bei eigenen Nachrichten: an wen; in Gruppen: welche Gruppe; sonst null. */
    private suspend fun chatName(m: MessageEntity, conv: ConversationEntity?): String? = when {
        conv != null && isGroup(conv) -> conv.title
        m.outgoing -> conv?.peerKey?.let { repository.displayName(it) }
        else -> null
    }?.takeIf { it.isNotBlank() }

    private fun metadata(): MediaMetadata {
        val i = info
        return MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, i?.title ?: defaultTitle())
            .putString(MediaMetadata.METADATA_KEY_ARTIST, i?.subtitle.orEmpty())
            .putLong(MediaMetadata.METADATA_KEY_DURATION, reportedDuration)
            .apply { i?.album?.let { putString(MediaMetadata.METADATA_KEY_ALBUM, it) } }
            .apply { i?.art?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
            .build()
    }

    /** „Sprachnachricht“ bzw. „Audio“ – solange die Angaben fehlen und auf dem Sperrbildschirm. */
    private fun defaultTitle(): String =
        context.getString(if (now?.source == Source.MUSIC) R.string.music_media_audio else R.string.voice_media_voice_message)

    // ---------------------------------------------------------------- Benachrichtigung und Dienst

    /** Benachrichtigung zum aktuellen Stand – null, wenn nichts läuft. Auch für den Vordergrunddienst. */
    fun notification(): Notification? {
        val session = session ?: return null
        val s = now ?: return null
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
        val public = builder().setContentTitle(defaultTitle()).build()
        return builder()
            .setContentTitle(i?.title ?: defaultTitle())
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
            .setContentTitle(defaultTitle())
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
        val s = now
        if (s == null) {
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
        source = null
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
        eu.threedns.meshup.notifications.ChannelGroups.create(manager, channel)
    }

    private fun attributes(source: Source, earpiece: Boolean): AudioAttributes = AudioAttributes.Builder()
        .setUsage(if (earpiece) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
        .setContentType(if (source == Source.MUSIC) AudioAttributes.CONTENT_TYPE_MUSIC else AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Profilbild bzw. Vorschaubild quadratisch – rund schneidet das System selbst zu. */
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

    /** Musik ohne Cover: weiße Note (Material „music_note“) auf der Markenfarbe, scharf auch als großes Bild. */
    private fun noteIcon(): Bitmap {
        val size = NOTE_SIZE
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(BRAND_COLOR)
        val path = androidx.core.graphics.PathParser.createPathFromPathData(NOTE_PATH)
        // Pfad im 24er-Raster, mittig auf gut der Hälfte der Fläche.
        val scale = size * 0.55f / 24f
        canvas.translate((size - 24f * scale) / 2f, (size - 24f * scale) / 2f)
        canvas.scale(scale, scale)
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE })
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
        private const val NOTE_SIZE = 512
        private const val NOTE_PATH = "M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z"
        private const val BRAND_COLOR = 0xFF0078D4.toInt()
        private const val ACTIONS = SessionState.ACTION_PLAY or SessionState.ACTION_PAUSE or
            SessionState.ACTION_PLAY_PAUSE or SessionState.ACTION_SEEK_TO or SessionState.ACTION_STOP
    }
}
