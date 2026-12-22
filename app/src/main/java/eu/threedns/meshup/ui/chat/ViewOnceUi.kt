package eu.threedns.meshup.ui.chat

import androidx.lifecycle.compose.LifecycleResumeEffect
import eu.threedns.meshup.ui.components.safeTop
import eu.threedns.meshup.ui.components.safeBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import android.media.MediaPlayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ViewOnce
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.files.P2PDataSource
import eu.threedns.meshup.files.TransferInfo
import eu.threedns.meshup.networks.NetViewOnce
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import eu.threedns.meshup.ui.components.rememberPlayerRunning
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Symbol für „Einmal ansehen“ wie bei WhatsApp: eine Eins im Kreis; geöffnet mit gestricheltem Kreis.
 */
@Composable
fun ViewOnceIcon(opened: Boolean, size: Dp, tint: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val width = this.size.minDimension * 0.1f
            val dash = if (opened) PathEffect.dashPathEffect(floatArrayOf(width * 1.6f, width * 1.2f)) else null
            drawCircle(tint, radius = (this.size.minDimension - width) / 2, style = Stroke(width = width, pathEffect = dash))
        }
        Text("1", color = tint, fontSize = (size.value * 0.5f).sp, lineHeight = (size.value * 0.5f).sp, fontWeight = FontWeight.Bold)
    }
}

/** „Foto“, „Video“, „Sprachnachricht“. */
@Composable
fun viewOnceLabel(kind: ViewOnce.Kind): String = stringResource(
    when (kind) {
        ViewOnce.Kind.PHOTO -> R.string.vo_photo
        ViewOnce.Kind.VIDEO -> R.string.vo_video
        ViewOnce.Kind.VOICE -> R.string.vo_voice
    },
)

/** „Foto zum einmaligen Ansehen“ usw. – für Vorschauen außerhalb der Blase. */
@Composable
fun viewOncePreview(kind: ViewOnce.Kind): String = stringResource(
    when (kind) {
        ViewOnce.Kind.PHOTO -> R.string.vo_preview_photo
        ViewOnce.Kind.VIDEO -> R.string.vo_preview_video
        ViewOnce.Kind.VOICE -> R.string.vo_preview_voice
    },
)

/**
 * Inhalt der Blase: nie das Medium selbst, nur Eins-Symbol, Art und Zustand. Eingehend und noch
 * nicht geöffnet lässt es sich antippen (Videos vorher laden); eigene lassen sich nicht öffnen.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ViewOnceContent(row: MessageRow, file: FileStatus?, transfer: TransferInfo?, onOpen: () -> Unit, onDownload: () -> Unit) {
    val m = row.message
    val kind = ViewOnce.kindOf(m) ?: return
    val colors = MeshTheme.chat
    val opened = m.viewedAt > 0
    val incoming = !m.outgoing
    val available = m.mediaPath != null || m.fileId != null
    // Lange Sprachnachricht (als Datei, VoiceLimits): erst laden, angehört wird aus der Tondatei.
    val voicePending = kind == ViewOnce.Kind.VOICE && m.mediaPath == null
    // Großes Foto aus einem Netz (Datei-Angebot, networks.NetViewOnce): erst ganz laden, gezeigt wird aus der Datei.
    val photoFile = kind == ViewOnce.Kind.PHOTO && m.mediaPath == null && m.fileId != null
    val canOpen = incoming && !opened && available && !voicePending && !(photoFile && file?.complete != true)
    val incomplete = (kind == ViewOnce.Kind.VIDEO || voicePending || photoFile) && file != null && !file.complete && !file.own
    val downloading = incomplete && file.wanted
    val fraction = if (file != null) file.haveCount.toFloat() / file.chunkCount.coerceAtLeast(1) else 0f
    val accent = if (canOpen) colors.unreadBadge else colors.metaIn
    val label = viewOnceLabel(kind) + if (kind == ViewOnce.Kind.VOICE && m.mediaDuration > 0) " · " + Format.duration(m.mediaDuration) else ""
    val sub = when {
        opened -> stringResource(R.string.vo_opened)
        !incoming -> stringResource(R.string.vo_label)
        !available -> stringResource(R.string.vo_gone)
        downloading -> stringResource(R.string.vo_loading, (fraction * 100).toInt())
        incomplete -> stringResource(R.string.vo_tap_to_load, Format.bytes(file.size))
        kind == ViewOnce.Kind.VOICE -> stringResource(R.string.vo_tap_to_listen)
        else -> stringResource(R.string.vo_tap_to_view)
    }.let { text ->
        // Netz-Chat: wie lange das Netz es nach dem Öffnen zeigt (viewLimit, nur zur Anzeige, NetViewOnce).
        val seconds = LocalContainer.current.networks.viewLimitOf(m.id)?.let { NetViewOnce.limitSeconds(it.ms) }
        if (seconds != null && canOpen) text + " · " + stringResource(R.string.netvo_limit_seconds, seconds) else text
    }
    val description = stringResource(R.string.vo_label) + ": " + label + ", " + sub
    Row(
        Modifier
            .widthIn(min = 220.dp)
            .clip(RoundedCornerShape(6.dp))
            // Eigene: Antippen erklärt nur, dass es sich nicht mehr öffnen lässt.
            .clickable(enabled = canOpen || incomplete || !incoming) { if (incoming && incomplete) onDownload() else onOpen() }
            .semantics { contentDescription = description }
            .padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            if (downloading) {
                CircularWavyProgressIndicator(progress = { fraction.coerceAtLeast(0.02f) }, color = colors.unreadBadge, modifier = Modifier.size(38.dp))
            }
            ViewOnceIcon(opened, if (downloading) 24.dp else 30.dp, accent)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(label, color = colors.onBubble, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(sub, color = if (canOpen) accent else colors.metaIn, fontSize = 12.sp, maxLines = 1)
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.align(Alignment.Bottom)) { MessageMeta(row) }
    }
}

/**
 * Einmal-Ansicht, die nur im Netz aufgeht (Bridge-Link 1.28, MessageEntity.netViewOnceElsewhere – WhatsApp schickt Einmal-Ansichten
 * nicht an verknüpfte Geräte): im Stil von [ViewOnceContent] mit gestricheltem Eins-Symbol, „Einmalansicht“ und darunter „Nur am
 * Handy in WhatsApp zu öffnen“ bzw. bei eigenen „Von einem anderen Gerät gesendet“. Nichts zum Antippen.
 */
@Composable
fun ViewOnceElsewhereContent(row: MessageRow, network: String?) {
    val m = row.message
    val colors = MeshTheme.chat
    val net = network ?: stringResource(R.string.net_invite_network_fallback)
    val label = stringResource(R.string.net_vo_elsewhere_title)
    val sub = if (m.outgoing) stringResource(R.string.net_vo_elsewhere_sub_own) else stringResource(R.string.net_vo_elsewhere_sub, net)
    Row(
        Modifier
            .widthIn(min = 220.dp)
            .semantics { contentDescription = "$label, $sub" }
            .padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            ViewOnceIcon(opened = true, size = 30.dp, tint = colors.metaIn)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f, fill = false)) {
            Text(label, color = colors.onBubble, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(sub, color = colors.metaIn, fontSize = 12.sp, maxLines = 2)
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.align(Alignment.Bottom)) { MessageMeta(row) }
    }
}

/**
 * Das einmalige Ansehen: Vollbild ohne Speichern, Teilen oder Weiterleiten, Bildschirmfotos und
 * Bildschirmaufnahmen gesperrt (FLAG_SECURE über [SecureFlagPolicy.SecureOn]). [message] ist der
 * Stand vor dem Öffnen – das Medium löscht der Aufrufer nach [onClose].
 */
@Composable
fun ViewOnceViewer(message: MessageEntity, title: String, file: FileStatus?, onClose: () -> Unit) {
    val kind = ViewOnce.kindOf(message) ?: return
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            when (kind) {
                ViewOnce.Kind.PHOTO -> if (message.mediaPath == null && message.fileId != null) ViewOnceFilePhoto(message.fileId) else ViewOncePhoto(message.mediaPath)
                ViewOnce.Kind.VIDEO -> ViewOnceVideo(message.fileId, file?.mime ?: "video/mp4")
                ViewOnce.Kind.VOICE -> ViewOnceVoice(message.mediaPath, message.mediaDuration)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .windowInsetsPadding(WindowInsets.safeTop)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.vo_close), tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(Format.fullDateTime(message.timestamp), color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, maxLines = 1)
                }
                ViewOnceIcon(opened = false, size = 26.dp, tint = Color.White, modifier = Modifier.padding(end = 12.dp))
            }
            Text(
                stringResource(
                    when (kind) {
                        ViewOnce.Kind.PHOTO -> R.string.vo_viewer_photo
                        ViewOnce.Kind.VIDEO -> R.string.vo_viewer_video
                        ViewOnce.Kind.VOICE -> R.string.vo_viewer_voice
                    },
                ),
                color = Color.White.copy(alpha = 0.85f),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .windowInsetsPadding(WindowInsets.safeBottom)
                    .padding(horizontal = 24.dp, vertical = 14.dp),
            )
        }
    }
}

/** Längste Seite, mit der ein Foto hier dekodiert wird – mehr zeichnet Android nicht (über 100 MB stürzt die App ab). */
private const val VIEW_ONCE_MAX_SIDE = 4096

/** Foto direkt aus der Datei – bewusst nicht über den Bildzwischenspeicher, damit nichts davon bleibt. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ViewOncePhoto(path: String?) {
    val image by produceState<ImageBitmap?>(null, path) {
        value = path?.let { p -> withContext(Dispatchers.IO) { runCatching { OrientedImages.decode(File(p), VIEW_ONCE_MAX_SIDE)?.asImageBitmap() }.getOrNull() } }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val bitmap = image
        if (bitmap != null) {
            Image(bitmap, stringResource(R.string.vo_photo), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else {
            LoadingIndicator(Modifier.size(56.dp), color = MeshTheme.accent.a300)
        }
    }
}

/**
 * Großes Foto aus einem Netz (Datei-Angebot, networks.NetViewOnce): nur für die Anzeige entschlüsselt – ohne bleibende
 * Klartextkopie (FileTransfers.withDecrypted), wie [ViewOncePhoto] nicht über den Bildzwischenspeicher.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ViewOnceFilePhoto(fileId: String) {
    val transfers = LocalContainer.current.transfers
    val image by produceState<ImageBitmap?>(null, fileId) {
        value = runCatching { transfers.withDecrypted(fileId) { f -> OrientedImages.decode(f, VIEW_ONCE_MAX_SIDE)?.asImageBitmap() } }.getOrNull()
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val bitmap = image
        if (bitmap != null) {
            Image(bitmap, stringResource(R.string.vo_photo), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } else {
            LoadingIndicator(Modifier.size(56.dp), color = MeshTheme.accent.a300)
        }
    }
}

/** Video aus dem P2P-Transfer (auch während es noch lädt), mit der Standard-Bedienung des Players. */
@Composable
private fun ViewOnceVideo(fileId: String?, mime: String) {
    val context = LocalContext.current
    val transfers = LocalContainer.current.transfers
    if (fileId == null) return
    val player = remember(fileId) {
        ExoPlayer.Builder(context).build().apply {
            val source = ProgressiveMediaSource.Factory(P2PDataSource.Factory(transfers, fileId))
                .createMediaSource(MediaItem.Builder().setUri("meshup-file://$fileId").setMimeType(mime).build())
            setMediaSource(source)
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        onDispose {
            player.release()
            transfers.clearPlayhead(fileId)
        }
    }
    eu.threedns.meshup.ui.components.SingleSoundSource(player)
    // Beim Verlassen der App anhalten – sonst liefe das Video ungesehen zu Ende und wäre verbraucht.
    LifecycleResumeEffect(player) {
        onPauseOrDispose { player.pause() }
    }
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                setShowNextButton(false)
                setShowPreviousButton(false)
            }
        },
        update = { it.player = player },
        modifier = Modifier.fillMaxSize().keepScreenOnWhile(rememberPlayerRunning(player)),
    )
}

/** Sprachnachricht einmal anhören: abspielen, anhalten, Fortschritt. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ViewOnceVoice(path: String?, durationMs: Int) {
    val colors = MeshTheme.chat
    val sources = LocalContainer.current.audioSources
    val player = remember(path) {
        path?.let { p -> runCatching { MediaPlayer().apply { setDataSource(p); prepare() } }.getOrNull() }
    }
    var playing by remember(player) { mutableStateOf(false) }
    var position by remember(player) { mutableIntStateOf(0) }
    val total = (player?.duration?.takeIf { it > 0 } ?: durationMs).coerceAtLeast(1)
    DisposableEffect(player) {
        player?.setOnCompletionListener {
            playing = false
            position = total
        }
        // Immer nur eine Tonquelle: Beginnt sie, enden andere Sprachnachrichten und Musik hält an – sonst liefen beide.
        val unregister = player?.let { p ->
            sources.register(p) {
                if (p.isPlaying) p.pause()
                playing = false
            }
        }
        onDispose {
            unregister?.invoke()
            player?.release()
        }
    }
    LaunchedEffect(player) {
        val p = player ?: return@LaunchedEffect
        sources.claim(p)
        p.start()
        playing = true
        while (true) {
            if (p.isPlaying) position = p.currentPosition
            delay(100)
        }
    }
    Column(
        Modifier
            .fillMaxSize()
            .keepScreenOnWhile(playing)
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(112.dp)
                .background(colors.unreadBadge.copy(alpha = 0.18f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.Mic, null, tint = colors.unreadBadge, modifier = Modifier.size(56.dp)) }
        Spacer(Modifier.height(32.dp))
        LinearWavyProgressIndicator(
            progress = { (position.toFloat() / total).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            color = colors.unreadBadge,
            trackColor = Color.White.copy(alpha = 0.2f),
        )
        Spacer(Modifier.height(10.dp))
        Text("${Format.duration(position)} / ${Format.duration(total)}", color = Color.White, fontSize = 14.sp)
        Spacer(Modifier.height(24.dp))
        FilledIconButton(
            onClick = {
                val p = player ?: return@FilledIconButton
                if (p.isPlaying) {
                    p.pause()
                    playing = false
                } else {
                    if (position >= total) p.seekTo(0)
                    sources.claim(p)
                    p.start()
                    playing = true
                }
            },
            enabled = player != null,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.unreadBadge, contentColor = Color.White),
            modifier = Modifier.size(72.dp),
        ) {
            Icon(
                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                stringResource(if (playing) R.string.chat_pause else R.string.chat_play),
                modifier = Modifier.size(40.dp),
            )
        }
    }
}
