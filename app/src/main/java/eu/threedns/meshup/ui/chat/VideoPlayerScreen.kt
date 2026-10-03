package eu.threedns.meshup.ui.chat

import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.files.MediaExport
import eu.threedns.meshup.files.P2PDataSource
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.SingleSoundSource
import eu.threedns.meshup.ui.nav.Forward
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.util.Strings

private val SPEEDS = listOf(1f, 1.5f, 2f, 0.5f)

/** „00:04“, ab einer Stunde „1:33:24“ – wie in Videoplayern üblich. */
private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}

private fun speedLabel(speed: Float) = "%.1fx".format(java.util.Locale.getDefault(), speed)

/**
 * Spielt ein Video direkt aus dem P2P-Transfer ab — auch während es noch lädt. Eigene
 * Bedienung wie bei WhatsApp: Play/Pause in der Mitte, Zeitleiste, Zeiten, Geschwindigkeit,
 * Vollbild; darunter Antworten und Reagieren.
 */
@Composable
fun VideoPlayerScreen(fileId: String, title: String, messageId: String? = null) = VideoPlayerContent(fileId, title, messageId, active = true)

/** Der Player als Seite; in der Lightbox spielt nur die gerade gezeigte Seite ([active]). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VideoPlayerContent(fileId: String, title: String, messageId: String?, active: Boolean) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val transfers = container.transfers
    val status by container.db.files().observeStatus(fileId).collectAsStateWithLifecycle(null)
    val progress by transfers.progress.collectAsStateWithLifecycle()
    val viewer = rememberViewerMessage(messageId)
    val accent = MeshTheme.accent
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Die App ist auf Handys im Hochformat; Querformat nur auf Wunsch über den Vollbild-Knopf.
    val activity = LocalActivity.current
    val phone = LocalConfiguration.current.smallestScreenWidthDp < 600
    var landscape by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(activity) {
        val before = activity?.requestedOrientation
        onDispose {
            activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView).show(WindowInsetsCompat.Type.systemBars()) }
            if (before != null) activity.requestedOrientation = before
        }
    }
    LaunchedEffect(landscape) {
        val a = activity ?: return@LaunchedEffect
        if (phone) {
            a.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        WindowCompat.getInsetsController(a.window, a.window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (landscape) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Scheitert ein Hardware-Decoder, wird mit Software-Decoder an derselben Stelle neu gestartet.
    var softwareDecoder by remember { mutableStateOf(false) }
    var resumeAt by remember { mutableLongStateOf(0L) }
    // MIME aus dem beobachteten Status — kein blockierender Datenbankzugriff auf dem Hauptthread.
    val mime = status?.mime
    if (mime == null) {
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    val player = remember(softwareDecoder, mime) {
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        if (softwareDecoder) {
            renderers.setMediaCodecSelector { mime, secure, tunneling ->
                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedBy { if (it.softwareOnly) 0 else 1 }
            }
        }
        ExoPlayer.Builder(context, renderers).build().apply {
            val source = ProgressiveMediaSource.Factory(P2PDataSource.Factory(transfers, fileId))
                .createMediaSource(
                    MediaItem.Builder()
                        .setUri("meshup-file://$fileId")
                        .setMimeType(mime)
                        .build(),
                )
            setMediaSource(source, resumeAt)
            prepare()
            playWhenReady = active
        }
    }

    // Immer nur eine Tonquelle: Musik und Sprachnachrichten halten an, solange das Video mit Ton läuft – und umgekehrt.
    SingleSoundSource(player)
    var playing by remember(player) { mutableStateOf(active) }
    // Lightbox: weggewischt anhalten, beim Zurückwischen weiterspielen.
    LaunchedEffect(player, active) {
        if (!active) {
            player.pause()
            playing = false
        } else if (player.playbackState != Player.STATE_ENDED && !player.playWhenReady) {
            player.play()
            playing = true
        }
    }
    var buffering by remember(player) { mutableStateOf(true) }
    var position by remember(player) { mutableLongStateOf(0L) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    var seeking by remember(player) { mutableStateOf<Float?>(null) }
    val seekBar = remember(player) { SliderState() }
    var speed by remember(player) { mutableFloatStateOf(1f) }
    var controls by remember { mutableStateOf(true) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val decoderProblem = error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                if (decoderProblem && !softwareDecoder) {
                    resumeAt = player.currentPosition
                    softwareDecoder = true
                } else {
                    scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_video_cannot_play, error.errorCodeName)) }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying || player.playWhenReady
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) {
                    playing = false
                    controls = true
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    // Zeit und Länge laufend nachführen; Bedienung nach drei Sekunden ohne Berührung ausblenden.
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.takeIf { it > 0 } ?: 0L
            // Die Zeitleiste folgt der Wiedergabe, solange niemand am Regler zieht.
            if (seeking == null) seekBar.value = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
            if (controls && player.isPlaying && System.currentTimeMillis() - lastTouch > 3000) controls = false
            delay(200)
        }
    }
    DisposableEffect(Unit) {
        onDispose { transfers.clearPlayhead(fileId) }
    }
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose { player.pause() }
    }

    fun togglePlay() {
        lastTouch = System.currentTimeMillis()
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.playWhenReady = !player.playWhenReady
        playing = player.playWhenReady
    }

    val complete = status?.complete == true || status?.own == true
    val s = status
    val loading = s != null && !s.complete && !s.own
    val subtitle = if (loading) {
        val info = progress[fileId]
        val percent = s!!.haveCount * 100 / s.chunkCount.coerceAtLeast(1)
        val transfer = if (info != null && info.peers > 0) "${Format.bytes(info.bytesPerSecond)}/s" else stringResource(R.string.chat_video_waiting)
        stringResource(R.string.chat_video_progress, percent, Format.bytes(s.size)) + " · " + transfer
    } else {
        null
    }
    val saveLabel = stringResource(R.string.chat_save)
    val shareLabel = stringResource(R.string.chat_share)
    val shareFailed = stringResource(R.string.share_out_failed)

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    keepScreenOn = true
                }
            },
            update = { it.player = player },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            lastTouch = System.currentTimeMillis()
                            controls = !controls
                        },
                        onDoubleTap = { togglePlay() },
                    )
                },
        )
        if (buffering && playing) {
            LoadingIndicator(Modifier.align(Alignment.Center).size(56.dp), color = accent.a300)
        }
        AnimatedVisibility(controls && !(buffering && playing), enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.Center)) {
            Box(
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable { togglePlay() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    stringResource(if (playing) R.string.chat_pause else R.string.chat_play),
                    tint = Color.White,
                    modifier = Modifier.size(40.dp),
                )
            }
        }
        AnimatedVisibility(controls || !landscape, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Column {
                MediaTopBar(
                    title = viewer?.sender?.ifBlank { null } ?: title,
                    time = viewer?.message?.timestamp,
                    subtitle = subtitle,
                    onBack = { nav.back() },
                    onForward = if (messageId != null && complete) ({ nav.open(Forward(listOf(messageId))) }) else null,
                    menu = buildList {
                        if (status?.complete == true) {
                            add(saveLabel to { scope.launch { snackbar.showSnackbar(MediaExport.savedMessage(transfers.saveToDevice(fileId))) } })
                        }
                        val message = viewer?.message
                        if (message != null) {
                            // Wie überall: teilen, was canShare erlaubt – samt Bildunterschrift.
                            if (eu.threedns.meshup.share.canShare(message, status)) {
                                add(shareLabel to { scope.launch { if (!container.shareOut.share(listOf(message))) snackbar.showSnackbar(shareFailed) } })
                            }
                        } else if (status?.complete == true) {
                            add(
                                shareLabel to {
                                    scope.launch {
                                        val uri = transfers.shareableUri(fileId)
                                        context.startActivity(
                                            Intent.createChooser(
                                                Intent(Intent.ACTION_SEND)
                                                    .setType(transfers.mime(fileId))
                                                    .putExtra(Intent.EXTRA_STREAM, uri)
                                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                                shareLabel,
                                            ),
                                        )
                                    }
                                },
                            )
                        }
                    },
                )
                if (loading) {
                    LinearWavyProgressIndicator(
                        progress = { s!!.haveCount.toFloat() / s.chunkCount.coerceAtLeast(1) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        color = accent.a400,
                        trackColor = Color.White.copy(alpha = 0.2f),
                    )
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(if (viewer == null || landscape) Modifier.navigationBarsPadding() else Modifier)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val shown = seeking?.let { (it * duration).toLong() } ?: position
                    Text(clock(shown), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Slider(
                        state = seekBar,
                        onValueChange = {
                            lastTouch = System.currentTimeMillis()
                            seekBar.value = it
                            seeking = it
                        },
                        onValueChangeFinished = {
                            seeking?.let { player.seekTo((it * duration).toLong()) }
                            seeking = null
                        },
                        // Schlanke Linie mit rundem Punkt statt des dicken Material-Reglers.
                        thumb = {
                            Box(
                                Modifier
                                    .size(14.dp)
                                    .background(accent.a400, CircleShape),
                            )
                        },
                        track = { state ->
                            val fraction = state.coercedValueAsFraction
                            Canvas(
                                Modifier
                                    .fillMaxWidth()
                                    .height(3.dp),
                            ) {
                                drawLine(Color.White.copy(alpha = 0.35f), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), size.height, StrokeCap.Round)
                                drawLine(accent.a400, Offset(0f, size.height / 2), Offset(size.width * fraction, size.height / 2), size.height, StrokeCap.Round)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp),
                    )
                    Text(clock(duration), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Box(
                        Modifier
                            .padding(start = 8.dp)
                            .widthIn(min = 44.dp)
                            .clip(RoundedCornerShape(50))
                            .clickable {
                                lastTouch = System.currentTimeMillis()
                                speed = SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]
                                player.setPlaybackSpeed(speed)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text(speedLabel(speed), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
                    if (phone) {
                        IconButton(onClick = {
                            lastTouch = System.currentTimeMillis()
                            landscape = !landscape
                        }) {
                            Icon(
                                if (landscape) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                                stringResource(if (landscape) R.string.chat_fullscreen_exit else R.string.chat_fullscreen),
                                tint = Color.White,
                            )
                        }
                    }
                }
            }
            if (viewer != null && !landscape && !viewer.message.deleted) {
                MediaReplyBar(viewer, onReplied = { nav.back() })
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.Center))
    }
}
