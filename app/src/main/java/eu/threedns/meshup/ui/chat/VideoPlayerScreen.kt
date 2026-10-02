package eu.threedns.meshup.ui.chat

import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Shortcut
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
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
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.files.P2PDataSource
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.launch
import eu.threedns.meshup.ui.theme.Azure

/**
 * Spielt ein Video direkt aus dem P2P-Transfer ab — auch während es noch lädt.
 * Beim Spulen werden die Blöcke an der neuen Stelle vorgezogen.
 */
@Composable
fun VideoPlayerScreen(fileId: String, title: String, messageId: String? = null) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val transfers = container.transfers
    val status by container.db.files().observeStatus(fileId).collectAsStateWithLifecycle(null)
    val progress by transfers.progress.collectAsStateWithLifecycle()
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
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val decoderProblem = error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                if (decoderProblem && !softwareDecoder) {
                    resumeAt = player.currentPosition
                    softwareDecoder = true
                } else {
                    scope.launch { snackbar.showSnackbar("Video lässt sich nicht abspielen: ${error.errorCodeName}") }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    DisposableEffect(Unit) {
        onDispose { transfers.clearPlayhead(fileId) }
    }
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose { player.pause() }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                    keepScreenOn = true
                    if (phone) setFullscreenButtonClickListener { landscape = it }
                }
            },
            update = {
                it.player = player
                it.setFullscreenButtonState(landscape)
            },
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.45f))
                .statusBarsPadding(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(title, color = Color.White, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val s = status
                    if (s != null && !s.complete) {
                        val info = progress[fileId]
                        Text(
                            buildString {
                                append("${(s.haveCount * 100 / s.chunkCount.coerceAtLeast(1))} % von ${Format.bytes(s.size)}")
                                if (info != null && info.peers > 0) {
                                    append(" · ${Format.bytes(info.bytesPerSecond)}/s · ${info.peers} ${if (info.peers == 1) "Gerät" else "Geräte"}")
                                } else {
                                    append(" · warte auf ein Gerät mit der Datei")
                                }
                            },
                            color = Color(0xFFD1D7DB),
                            fontSize = 12.sp,
                        )
                    }
                }
                if (messageId != null && (status?.complete == true || status?.own == true)) {
                    IconButton(onClick = { nav.open(eu.threedns.meshup.ui.nav.Forward(listOf(messageId))) }) {
                        Icon(Icons.AutoMirrored.Filled.Shortcut, "Weiterleiten", tint = Color.White)
                    }
                }
                if (status?.complete == true) {
                    IconButton(onClick = {
                        scope.launch {
                            snackbar.showSnackbar(eu.threedns.meshup.files.MediaExport.savedMessage(transfers.saveToDevice(fileId)))
                        }
                    }) { Icon(Icons.Filled.Download, "Speichern", tint = Color.White) }
                    IconButton(onClick = {
                        scope.launch {
                            val uri = transfers.shareableUri(fileId)
                            context.startActivity(
                                Intent.createChooser(
                                    Intent(Intent.ACTION_SEND)
                                        .setType(transfers.mime(fileId))
                                        .putExtra(Intent.EXTRA_STREAM, uri)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                    "Teilen",
                                ),
                            )
                        }
                    }) { Icon(Icons.Filled.Share, "Teilen", tint = Color.White) }
                }
            }
            val s = status
            if (s != null && !s.complete) {
                LinearProgressIndicator(
                    progress = { s.haveCount.toFloat() / s.chunkCount.coerceAtLeast(1) },
                    modifier = Modifier.fillMaxWidth(),
                    color = Azure.A400,
                    trackColor = Color.White.copy(alpha = 0.2f),
                )
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}
