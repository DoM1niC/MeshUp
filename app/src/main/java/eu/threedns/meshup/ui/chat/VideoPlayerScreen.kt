package eu.threedns.meshup.ui.chat

import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.files.MediaExport
import eu.threedns.meshup.files.P2PDataSource
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.FullscreenRotation
import eu.threedns.meshup.ui.components.ReleaseWhenHeld
import eu.threedns.meshup.ui.components.RequestOrientation
import eu.threedns.meshup.ui.components.isLandscape
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import eu.threedns.meshup.ui.components.rememberPlayerRunning
import eu.threedns.meshup.ui.components.safeBottom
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
    val status by remember(fileId) { container.db.files().observeStatus(fileId) }.collectAsStateWithLifecycle(null)
    val progress by transfers.progress.collectAsStateWithLifecycle()
    val viewer = rememberViewerMessage(messageId)
    val accent = MeshTheme.accent
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    // Die App dreht frei mit: Quer gehalten ist das Video Vollbild (ohne Systemleisten und Antwortleiste). Der
    // Vollbild-Knopf dreht ins andere Format – auch bei gesperrter Drehung – und gibt die Lage wieder frei, sobald
    // das Gerät so gehalten wird (FullscreenRotation). Beim Verlassen dreht die App wieder frei.
    val activity = LocalActivity.current
    val phone = LocalConfiguration.current.smallestScreenWidthDp < 600
    val landscape = isLandscape()
    // Vollbild (ohne Systemleisten, ohne Antwortleiste) nur auf Handys; Tablets sind quer im Normalfall.
    val fullscreen = landscape && phone
    var forced by rememberSaveable { mutableStateOf<Boolean?>(null) }
    // In der Lightbox gilt der Wunsch nur für die gezeigte Seite: weggewischt dreht die App wieder frei.
    LaunchedEffect(active) { if (!active) forced = null }
    RequestOrientation(FullscreenRotation.orientationOf(forced))
    ReleaseWhenHeld(forced) { forced = null }
    DisposableEffect(activity) {
        onDispose {
            activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView).show(WindowInsetsCompat.Type.systemBars()) }
        }
    }
    // Nur die gerade gezeigte Seite der Lightbox stellt die Systemleisten ein.
    LaunchedEffect(fullscreen, active) {
        val a = activity ?: return@LaunchedEffect
        if (!active) return@LaunchedEffect
        WindowCompat.getInsetsController(a.window, a.window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (fullscreen) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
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
        ExoPlayer.Builder(context, videoRenderers(context, softwareDecoder)).build().apply {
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
                // Am Ende bleibt playWhenReady gesetzt – dann zeigt der Knopf „Abspielen“, nicht „Pause“.
                playing = isPlaying || (player.playWhenReady && player.playbackState != Player.STATE_ENDED)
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
            if (seeking == null) seekBar.value = VideoTime.fraction(position, duration)
            if (controls && player.isPlaying && System.currentTimeMillis() - lastTouch > 3000) controls = false
            delay(200)
        }
    }
    DisposableEffect(Unit) {
        onDispose { transfers.clearPlayhead(fileId) }
    }
    // Mit dem Player als Schlüssel: Nach dem Wechsel auf den Software-Decoder ist es ein anderer.
    LifecycleResumeEffect(player) {
        onPauseOrDispose { player.pause() }
    }

    fun togglePlay() {
        lastTouch = System.currentTimeMillis()
        // Zu Ende: von vorn abspielen (playWhenReady ist dann noch gesetzt – umschalten hielte nur an).
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0)
            player.playWhenReady = true
        } else {
            player.playWhenReady = !player.playWhenReady
        }
        playing = player.playWhenReady
    }

    val complete = status?.complete == true || status?.own == true
    val s = status
    val loading = s != null && !s.complete && !s.own
    val subtitle = if (loading) {
        val info = progress[fileId]
        val percent = s.haveCount * 100 / s.chunkCount.coerceAtLeast(1)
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
                PlayerView(ctx).apply { useController = false }
            },
            update = { it.player = player },
            modifier = Modifier
                .fillMaxSize()
                // Display nur an, solange das Video läuft oder lädt – pausiert oder zu Ende gilt die eingestellte Zeit.
                .keepScreenOnWhile(rememberPlayerRunning(player))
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
        AnimatedVisibility(controls || !fullscreen, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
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
                                                    .setType(transfers.mimeOf(fileId))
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
                        progress = { s.haveCount.toFloat() / s.chunkCount.coerceAtLeast(1) },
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
                        .then(if (viewer == null || fullscreen) Modifier.windowInsetsPadding(WindowInsets.safeBottom) else Modifier)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val shown = seeking?.let { VideoTime.target(it, duration) } ?: position
                    Text(VideoTime.clock(shown), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    VideoSeekBar(
                        state = seekBar,
                        color = accent.a400,
                        onValueChange = {
                            lastTouch = System.currentTimeMillis()
                            seekBar.value = it
                            seeking = it
                        },
                        onValueChangeFinished = {
                            seeking?.let { player.seekTo(VideoTime.target(it, duration)) }
                            seeking = null
                        },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp),
                    )
                    Text(VideoTime.clock(duration), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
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
                            forced = FullscreenRotation.toggle(forced, landscape)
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
            if (viewer != null && !fullscreen && !viewer.message.deleted) {
                MediaReplyBar(viewer, onReplied = { nav.back() })
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.Center))
    }
}
