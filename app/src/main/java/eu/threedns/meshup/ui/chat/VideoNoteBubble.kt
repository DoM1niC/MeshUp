package eu.threedns.meshup.ui.chat

import android.content.Context
import android.view.LayoutInflater
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.quoteId
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.P2PDataSource
import eu.threedns.meshup.files.TransferInfo
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.SingleSoundSource
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

/** Zeigt der Chat [row] als Videonotiz (rund, ohne Blase)? Gelöschte und „Einmal ansehen“ bleiben in der Blase. */
internal fun isVideoNote(row: MessageRow): Boolean {
    val m = row.message
    return m.videoNote && m.kind == MessageKind.FILE && !m.deleted && !ChatRepository.isViewOnce(m)
}

/**
 * Wiedergabe der Videonotizen eines Chats – ein einziger Player für alle ([VideoNoteBubble] zeigt ihn nur in der Notiz,
 * die gerade läuft). Stumm in Schleife läuft, was der Chat nach [VideoNotes.autoplay] wählt ([update]); angetippt
 * ([tap]) spielt eine von vorn mit Ton und groß, erneut angetippt hält sie an, am Ende ist sie wieder klein und stumm.
 * Gespielt wird direkt aus den P2P-Blöcken ([P2PDataSource]) – nur fertige bzw. eigene Dateien.
 */
@Stable
class VideoNotePlayback internal constructor(private val context: Context, private val transfers: FileTransfers) {
    /** Eine abspielbare Videonotiz: Nachricht, Datei, Typ. */
    data class Note(val messageId: String, val fileId: String, val mime: String)

    /** Nachricht, die gerade im Player liegt (läuft oder angehalten); null = keine. */
    var current by mutableStateOf<String?>(null)
        private set

    /** Angetippt: mit Ton und groß. */
    var loud by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set

    /** Das erste Bild ist gezeichnet – bis dahin bleibt das Vorschaubild sichtbar. */
    var firstFrame by mutableStateOf(false)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var duration by mutableLongStateOf(0L)
        private set
    var player by mutableStateOf<ExoPlayer?>(null)
        private set

    private var note: Note? = null
    private var softwareDecoder = false

    /** Zuletzt gewählte stumme Notiz – nach dem Abspielen mit Ton geht es mit ihr weiter. */
    private var autoplayId: String? = null

    /** Ließen sich nicht abspielen – laufen nicht noch einmal von selbst an. */
    private val failed = HashSet<String>()

    /**
     * Stand der Liste: [autoplay] soll stumm laufen (null = keine, etwa beim Scrollen), [visible] sind noch zu sehen,
     * [resumed] = der Chat ist im Vordergrund.
     */
    fun update(autoplay: Note?, visible: Set<String>, resumed: Boolean) {
        autoplayId = autoplay?.messageId
        if (!resumed) {
            pause()
            return
        }
        val cur = current
        if (loud && cur != null) {
            if (cur in visible) return
            // Weggescrollt: Ton aus, wieder klein.
            loud = false
        }
        val next = autoplay?.takeIf { it.messageId !in failed }
        if (next == null) {
            if (cur != null && cur !in visible) unbind() else halt()
            return
        }
        if (next.messageId != cur || player == null) {
            bind(next, withSound = false)
        } else if (!playing) {
            applyMode()
            player?.play()
            playing = true
        }
    }

    /** Antippen: mit Ton von vorn; läuft sie schon mit Ton, anhalten bzw. weiterspielen. */
    fun tap(n: Note) {
        val p = player
        if (p != null && current == n.messageId && loud) {
            if (playing) {
                p.pause()
                playing = false
            } else {
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                p.play()
                playing = true
            }
            return
        }
        failed -= n.messageId
        bind(n, withSound = true)
    }

    /** Chat im Hintergrund bzw. verdeckt: alles anhalten. */
    fun pause() {
        halt()
    }

    private fun halt() {
        player?.pause()
        playing = false
    }

    private fun bind(n: Note, withSound: Boolean) {
        val p = player ?: create().also { player = it }
        if (note?.fileId != n.fileId) {
            note?.let { transfers.clearPlayhead(it.fileId) }
            firstFrame = false
            duration = 0L
            p.setMediaSource(source(n))
            p.prepare()
        }
        note = n
        current = n.messageId
        loud = withSound
        applyMode()
        p.seekTo(0)
        position = 0L
        p.play()
        playing = true
    }

    /** Stumm in Schleife ohne Audiofokus (Musik anderer Apps läuft weiter) bzw. mit Ton, einmal, mit Audiofokus. */
    private fun applyMode() {
        val p = player ?: return
        p.volume = if (loud) 1f else 0f
        p.repeatMode = if (loud) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
        p.setAudioAttributes(AUDIO, loud)
    }

    private fun unbind() {
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        note?.let { transfers.clearPlayhead(it.fileId) }
        note = null
        current = null
        loud = false
        playing = false
        firstFrame = false
        position = 0L
        duration = 0L
    }

    private fun source(n: Note) = ProgressiveMediaSource.Factory(P2PDataSource.Factory(transfers, n.fileId))
        .createMediaSource(MediaItem.Builder().setUri("meshup-file://${n.fileId}").setMimeType(n.mime).build())

    private fun create(): ExoPlayer {
        val p = ExoPlayer.Builder(context, videoRenderers(context, softwareDecoder)).build()
        p.addListener(Listener(p))
        return p
    }

    private inner class Listener(private val p: ExoPlayer) : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (player === p) firstFrame = true
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Etwa Audiofokus verloren (Anruf, andere Tonquelle): dann steht es auch so da.
            if (player === p) playing = playWhenReady && p.playbackState != Player.STATE_ENDED
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (player !== p || playbackState != Player.STATE_ENDED || !loud) return
            // Mit Ton zu Ende: wieder klein und stumm – in Schleife, wenn sie die gewählte ist, sonst angehalten.
            loud = false
            val n = note
            if (n != null && n.messageId == autoplayId) {
                applyMode()
                p.seekTo(0)
                p.play()
                playing = true
            } else {
                playing = false
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (player !== p) return
            val n = note ?: return
            val decoderProblem = error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
            val withSound = loud
            if (decoderProblem && !softwareDecoder) {
                // Hardware-Decoder scheitert (etwa im Emulator): mit Software-Decoder von vorn.
                softwareDecoder = true
                p.release()
                player = null
                note = null
                bind(n, withSound)
            } else {
                android.util.Log.w("VideoNote", "Videonotiz ${n.messageId} lässt sich nicht abspielen: ${error.errorCodeName}")
                failed += n.messageId
                unbind()
            }
        }
    }

    /** Stelle und Länge nachführen (für Ring und Zeit). */
    internal fun tick() {
        val p = player ?: return
        position = p.currentPosition.coerceAtLeast(0L)
        p.duration.takeIf { it > 0 && it != C.TIME_UNSET }?.let { duration = it }
    }

    fun release() {
        note?.let { transfers.clearPlayhead(it.fileId) }
        player?.release()
        player = null
        note = null
        current = null
        loud = false
        playing = false
        firstFrame = false
    }

    private companion object {
        val AUDIO: AudioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
    }
}

/** Player für die Videonotizen eines Chats; gibt ihn frei, wenn der Chat geht, und ist zugleich Tonquelle der App. */
@Composable
fun rememberVideoNotePlayback(): VideoNotePlayback {
    val context = LocalContext.current.applicationContext
    val transfers = LocalContainer.current.transfers
    val playback = remember { VideoNotePlayback(context, transfers) }
    DisposableEffect(playback) {
        onDispose { playback.release() }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    playback.player?.let { player ->
        // Mit Ton halten Musik und Sprachnachrichten an (und umgekehrt); stumm in Schleife zählt nicht als Tonquelle.
        SingleSoundSource(player, muted = !playback.loud)
        // Stelle und Länge braucht nur die Notiz, die mit Ton läuft (Ring und Zeit) – stumm in Schleife zeigt sie die Länge.
        // Also nur dann ticken, und nur solange der Chat zu sehen ist (nicht im Hintergrund weiter).
        LaunchedEffect(player, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                snapshotFlow { playback.loud && playback.playing }.collectLatest { ticking ->
                    playback.tick()
                    while (ticking) {
                        delay(80)
                        playback.tick()
                    }
                }
            }
        }
    }
    return playback
}

/**
 * Videonotiz im Chat (wie bei WhatsApp): großer Kreis ohne Blase, mit dünnem Rand in der Blasenfarbe, unten mittig die
 * Dauer, darunter rechts Uhrzeit und Haken als Pille. Läuft stumm in Schleife, wenn der Chat sie wählt; angetippt wird sie
 * etwas größer, spielt mit Ton von vorn und ein Ring läuft außen herum ([VideoNotePlayback]). Solange die Datei noch lädt:
 * das Vorschaubild mit dem Lade-Knopf der Blasen. Lange drücken wählt wie jede Nachricht aus (MessageItem).
 */
@Composable
internal fun VideoNoteBubble(
    row: MessageRow,
    showSender: Boolean,
    myKey: String,
    actions: BubbleActions,
    file: FileStatus?,
    transfer: TransferInfo?,
    /** Wiedergabe im offenen Chat; null (Nachrichteninfo) = nur das Vorschaubild, Antippen öffnet das Video. */
    playback: VideoNotePlayback?,
) {
    val m = row.message
    val colors = MeshTheme.chat
    val config = LocalConfiguration.current
    val base = VideoNotes.diameterDp(config.screenWidthDp, config.screenHeightDp).dp
    val mine = playback != null && playback.current == m.id
    val loud = mine && playback.loud
    val diameter by animateDpAsState(if (loud) base * VideoNotes.EXPANDED_SCALE else base, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "videoNote")
    val chip = if (m.outgoing) colors.bubbleOut else colors.bubbleIn
    val ready = file != null && (file.complete || file.own)
    val unsent = file == null && ChatRepository.isUnsent(m)
    val downloading = file != null && !ready && file.wanted
    val fraction = if (file != null) file.haveCount.toFloat() / file.chunkCount.coerceAtLeast(1) else 0f
    val thumb = rememberLocalImage(m.mediaPath, 640)
    val length = Format.duration(m.mediaDuration)
    val label = stringResource(R.string.video_note_label, length)
    val playLabel = stringResource(if (loud && playback.playing) R.string.video_note_pause else R.string.video_note_play)
    // Mit Ton zeigt die Zeit die Stelle – sekundengenau gelesen (sie tickt alle 80 ms); die übrigen Notizen lesen sie gar nicht.
    val loudSecond = if (loud) remember(playback) { derivedStateOf { (playback.position / 1000).toInt() } }.value else 0

    Column(
        horizontalAlignment = if (m.outgoing) Alignment.End else Alignment.Start,
        modifier = Modifier.padding(start = if (m.outgoing) 0.dp else TailSize, end = if (m.outgoing) TailSize else 0.dp),
    ) {
        if (showSender && !m.outgoing) {
            Text(
                row.senderName ?: ("~" + m.senderKey.take(8)),
                color = senderColor(m.senderKey, colors.senderNames),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(bottom = 2.dp)
                    .background(chip, RoundedCornerShape(BubbleRadius))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        // Weitergeleitet bzw. Antwort: wie in der Blase, nur klein über dem Kreis.
        if (m.forwarded || m.quoteId != null) {
            Column(
                Modifier
                    .padding(bottom = 3.dp)
                    .widthIn(max = base)
                    .background(chip, RoundedCornerShape(BubbleRadius))
                    .padding(3.dp),
            ) {
                if (m.forwarded) ForwardedLabel()
                if (m.quoteId != null) Quote(row, myKey, m.outgoing, actions.onQuote)
            }
        }
        Box(Modifier.size(diameter + RingSpace * 2), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(diameter)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .border(3.dp, chip, CircleShape)
                    .semantics { contentDescription = label }
                    .clickable(role = Role.Button, onClickLabel = playLabel) {
                        val f = file
                        when {
                            actions.selecting -> actions.onClick()
                            unsent -> actions.onFileOpen()
                            f == null -> Unit
                            !ready -> actions.onFileToggle()
                            playback != null -> playback.tap(VideoNotePlayback.Note(m.id, f.fileId, f.mime))
                            else -> actions.onFileOpen()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (thumb != null) {
                    Image(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else if (unsent) {
                    Icon(Icons.Outlined.BrokenImage, null, tint = colors.metaIn, modifier = Modifier.size(48.dp))
                }
                val player = playback?.player
                if (mine && player != null) {
                    AndroidView(
                        factory = { ctx -> LayoutInflater.from(ctx).inflate(R.layout.video_note_player, null) as PlayerView },
                        update = { it.player = player },
                        onRelease = { it.player = null },
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(if (playback.firstFrame) 1f else 0f),
                    )
                }
                if (file != null && !ready) ProgressButton(downloading, fraction, onClick = actions.onFileToggle, dark = true, size = 56.dp)
                // Unten mittig: Dauer (mit Ton die Stelle), beim Laden der Fortschritt, nie vorbereitet „nicht gesendet“.
                MediaPill(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp),
                ) {
                    if (mine && !loud && playback.playing) {
                        Icon(Icons.AutoMirrored.Filled.VolumeOff, stringResource(R.string.video_note_muted), tint = Color.White, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        when {
                            unsent -> stringResource(R.string.resend_not_sent)
                            file != null && !ready && downloading -> transferText(file, transfer)
                            file != null && !ready -> Format.bytes(file.size)
                            else -> Format.duration(VideoNotes.clockMs(loud, loudSecond * 1000L, m.mediaDuration.toLong()).toInt())
                        },
                        color = Color.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
            if (loud) {
                val ringColor = colors.unreadBadge
                val track = chip.copy(alpha = 0.6f)
                Canvas(Modifier.size(diameter + RingSpace * 2)) {
                    // Stelle erst beim Zeichnen gelesen: Der Ring läuft, ohne dass sich die Blase neu zusammensetzt.
                    val at = VideoNotes.progress(playback.position, playback.duration.takeIf { it > 0 } ?: m.mediaDuration.toLong())
                    val stroke = 3.dp.toPx()
                    val inset = stroke / 2
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    drawArc(track, -90f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
                    drawArc(ringColor, -90f, 360f * at, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                }
            }
        }
        // Uhrzeit und Haken als Pille unter dem Kreis rechts – bei eigenen wie bei fremden (wie bei WhatsApp).
        Box(Modifier.width(diameter + RingSpace * 2), contentAlignment = Alignment.CenterEnd) {
            Box(
                Modifier
                    .padding(end = 4.dp)
                    .background(chip, RoundedCornerShape(BubbleRadius))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) { MessageMeta(row) }
        }
    }
}

/** Platz für den Fortschrittsring außen um den Kreis. */
private val RingSpace = 5.dp
