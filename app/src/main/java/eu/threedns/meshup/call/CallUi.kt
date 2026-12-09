package eu.threedns.meshup.call

import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.automirrored.filled.StopScreenShare
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioRoute
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.chatWallpaper
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.delay

/*
 * Bausteine der Anrufansicht nach dem Vorbild von WhatsApp: dunkler Hintergrund mit dem Kritzelmuster des Chats, oben
 * „Verkleinern“, Name und Zustand, in der Mitte das Profilbild, unten eine abgerundete Karte mit runden Knöpfen und
 * Beschriftung. Farben aus dem (dunklen) App-Theme – Akzent bzw. Material You –, nur Annehmen/Auflegen fest grün/rot.
 */

/** Feste Anruffarben wie bei WhatsApp: Annehmen grün, Auflegen rot. */
internal object CallColors {
    val accept = Color(0xFF25D366)
    val hangUp = Color(0xFFEA0038)
}

/** Was der Anrufbildschirm über den [CallManager] hinaus kann – stellt die [CallActivity] bereit. */
internal class CallUiActions(
    /** Anrufansicht verlassen; der Anruf läuft weiter (Leiste „zurück zum Anruf“ oben in der App). */
    val minimize: () -> Unit,
    /** Chat mit dem Gegenüber bzw. der Gruppe öffnen – die Anrufansicht wird dabei verkleinert. */
    val openChat: () -> Unit,
    /** Gruppenanruf: weitere bzw. erneut Teilnehmer einladen (GroupInviteSheet). */
    val invite: () -> Unit = {},
    /** „Video“ im Sprachanruf ([VideoSwitchButton]): erst die Kamera-Berechtigung, dann CallManager.requestVideo. */
    val video: () -> Unit = {},
    /** Anfrage des Gegenübers, zu Video zu wechseln, beantworten ([VideoRequestCard]); „Wechseln“ fragt vorher nach der Kamera. */
    val answerVideo: (Boolean) -> Unit = {},
)

internal val LocalCallActions = staticCompositionLocalOf { CallUiActions(minimize = {}, openChat = {}) }

/** Uhr für die Dauer: springt genau mit jeder vollen Sekunde seit dem Verbinden weiter, vorher steht sie. */
@Composable
internal fun rememberCallClock(connectedAt: Long?): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(connectedAt) {
        now = System.currentTimeMillis()
        while (connectedAt != null) {
            delay(CallUiText.nextTickIn(connectedAt, now))
            now = System.currentTimeMillis()
        }
    }
    return now
}

/** Hintergrund der Anrufansicht: dunkel mit dem Kritzelmuster des Chats, oben ein Hauch der Akzentfarbe. */
@Composable
internal fun Modifier.callBackground(): Modifier {
    val glow = MeshTheme.accent.a800.copy(alpha = 0.35f)
    return this
        .chatWallpaper(pattern = true)
        .background(Brush.verticalGradient(0f to glow, 0.4f to Color.Transparent))
}

/** Runder Knopf oben in der Anrufansicht (Verkleinern). */
@Composable
internal fun CallTopButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(scheme.onSurface.copy(alpha = 0.12f))
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = scheme.onSurface, modifier = Modifier.size(24.dp)) }
}

/** „Verkleinern“ – verlässt die Anrufansicht, der Anruf läuft weiter. */
@Composable
internal fun MinimizeButton(modifier: Modifier = Modifier) {
    val actions = LocalCallActions.current
    CallTopButton(Icons.Filled.CloseFullscreen, stringResource(R.string.call_ui_minimize), actions.minimize, modifier)
}

/**
 * Oberste Zeile: links „Verkleinern“, in der Mitte [center] (Standard: „Ende-zu-Ende-verschlüsselt“). Rechts stünde bei
 * WhatsApp „Person hinzufügen“ – aus einem laufenden Anruf lässt sich in MeshUp (noch) kein Gruppenanruf machen, also
 * bleibt dort nur Platz, damit die Mitte mittig steht.
 */
@Composable
internal fun CallTopBar(modifier: Modifier = Modifier, center: @Composable () -> Unit = { EncryptedHint() }) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MinimizeButton()
        Box(
            Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) { center() }
        Spacer(Modifier.size(48.dp))
    }
}

/**
 * Anruf über eine Bridge (WhatsApp …): statt des Schlosses ehrlich „Ton über deine Bridge“ – Noise endet am eigenen Gateway,
 * dahinter gilt die Verschlüsselung des Netzes.
 */
@Composable
internal fun NetCallHint() {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Hub, null, Modifier.size(13.dp), tint = color)
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.net_call_via_bridge), color = color, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Mitte der obersten Zeile eines 1:1-Anrufs: „Ende-zu-Ende-verschlüsselt“ bzw. bei Netz-Anrufen der Hinweis auf die Bridge. */
@Composable
internal fun CallHint(s: CallState) {
    if (s.net != null) NetCallHint() else EncryptedHint()
}

/** Schloss und „Ende-zu-Ende-verschlüsselt“, klein und grau. */
@Composable
internal fun EncryptedHint() {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.Lock, null, Modifier.size(13.dp), tint = color)
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.call_e2e_encrypted), color = color, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Name groß, darunter der Zustand („Es klingelt …“, „00:12“) und der Weg („über WLAN“, bei Netz-Anrufen [via] = „über
 * WhatsApp“); [notice] als Hinweis.
 */
@Composable
internal fun CallHeader(name: String, status: String, transport: TransportKind?, notice: String? = null, via: String? = null) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            name.ifBlank { "…" },
            color = scheme.onSurface,
            fontSize = 28.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(status, color = scheme.onSurfaceVariant, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val way = via ?: transport?.label
        if (way != null) {
            Spacer(Modifier.height(2.dp))
            Text(stringResource(R.string.call_via, way), color = scheme.onSurfaceVariant.copy(alpha = 0.75f), fontSize = 13.sp)
        }
        if (notice != null) {
            Spacer(Modifier.height(12.dp))
            NoticePill(notice)
        }
    }
}

/** Großes rundes Profilbild (Initialen auf dem Akzent-Ton); solange es klingelt, pulsiert ein Ring darum. */
@Composable
internal fun CallAvatar(path: String?, name: String, pulse: Boolean, size: Dp = 200.dp, group: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size + 36.dp)) {
        if (pulse) {
            val transition = rememberInfiniteTransition(label = "pulse")
            val scale = transition.animateFloat(0.86f, 1f, infiniteRepeatable(tween(1000), RepeatMode.Reverse), label = "s")
            // Erst beim Zeichnen gelesen: Der Ring pulsiert, ohne dass sich der Anrufbildschirm in jedem Bild neu zusammensetzt.
            Box(
                Modifier
                    .size(size + 36.dp)
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                    }
                    .clip(CircleShape)
                    .background(MeshTheme.accent.a300.copy(alpha = 0.14f)),
            )
        }
        Avatar(path, size, group = group, name = name, initialsColors = scheme.primaryContainer to scheme.onPrimaryContainer)
    }
}

/** Abgerundete Karte unten mit den Knöpfen; [translucent] über einem Videobild. */
@Composable
internal fun CallControlsCard(modifier: Modifier = Modifier, translucent: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val bg = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(if (translucent) bg.copy(alpha = 0.85f) else bg)
            .padding(horizontal = 4.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        content = content,
    )
}

/** Eine Reihe gleich breiter Knöpfe in der Karte. */
@Composable
internal fun CallButtonRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top, content = content)
}

internal enum class CallButtonKind { NORMAL, HANG_UP, ACCEPT }

/**
 * Runder Knopf mit Beschriftung darunter. Aktiv (Lautsprecher an, stumm …) hell gefüllt mit dunklem Symbol, sonst
 * dunkel mit hellem Symbol. [toggle] = Schalter (für Bildschirmleser mit Zustand). [unavailable] sieht ausgegraut aus,
 * lässt sich aber antippen – für einen Hinweis, warum es nicht geht.
 */
@Composable
internal fun CallButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String = label,
    active: Boolean = false,
    toggle: Boolean = false,
    enabled: Boolean = true,
    unavailable: Boolean = false,
    kind: CallButtonKind = CallButtonKind.NORMAL,
    showLabel: Boolean = true,
    size: Dp = 60.dp,
    /** Kreis wippt sanft (Annehmen). */
    pulse: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val target = when {
        kind == CallButtonKind.HANG_UP -> CallColors.hangUp
        kind == CallButtonKind.ACCEPT -> CallColors.accept
        active -> scheme.onSurface
        else -> scheme.onSurface.copy(alpha = 0.10f)
    }
    val tint = when {
        kind != CallButtonKind.NORMAL -> Color.White
        active -> scheme.surface
        else -> scheme.onSurface
    }
    val background by animateColorAsState(target, label = "callButton")
    val click = if (toggle) {
        Modifier.toggleable(value = active, enabled = enabled, role = Role.Switch) { onClick() }
    } else {
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    }
    Column(
        modifier.alpha(if (!enabled || unavailable) 0.38f else 1f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Wippen nur beim Zeichnen gelesen (graphicsLayer), nicht in der Zusammensetzung.
        val bounce = if (pulse) {
            val transition = rememberInfiniteTransition(label = "pulse")
            transition.animateFloat(1f, 1.08f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "b")
        } else {
            null
        }
        Box(
            Modifier
                .graphicsLayer {
                    val s = bounce?.value ?: 1f
                    scaleX = s
                    scaleY = s
                }
                .size(size)
                .clip(CircleShape)
                .background(background)
                .then(click),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, description, tint = tint, modifier = Modifier.size(size * 0.44f)) }
        if (showLabel) {
            Spacer(Modifier.height(8.dp))
            Text(
                label,
                color = scheme.onSurface.copy(alpha = 0.85f),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

/** Ein Eintrag im Menü „Mehr“. */
internal class CallMenuItem(val icon: ImageVector, val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * Lautsprecher an/aus. Mit Bluetooth- oder Kabel-Headset öffnet er die Auswahl der Ausgabe (wie bei WhatsApp) und zeigt,
 * wohin der Ton gerade geht.
 */
@Composable
internal fun SpeakerButton(s: CallState, manager: CallManager, modifier: Modifier = Modifier, showLabel: Boolean = true) {
    var menu by remember { mutableStateOf(false) }
    val extended = s.routes.any { it.route == AudioRoute.BLUETOOTH || it.route == AudioRoute.WIRED }
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        CallButton(
            icon = if (extended) routeIcon(s.route) else Icons.AutoMirrored.Filled.VolumeUp,
            label = if (extended) s.routes.firstOrNull { it.route == s.route }?.label ?: stringResource(R.string.call_audio) else stringResource(R.string.call_ui_speaker),
            active = s.route == AudioRoute.SPEAKER,
            toggle = !extended,
            enabled = s.phase != CallPhase.ENDED,
            showLabel = showLabel,
            onClick = { if (extended) menu = true else manager.toggleSpeaker() },
        )
        MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            RouteItems(s, manager) { menu = false }
        }
    }
}

/** Meldet [onMenu], ob ein Menü offen ist – auch „zu“, wenn der Knopf verschwindet. */
@Composable
private fun ReportMenu(open: Boolean, onMenu: (Boolean) -> Unit) {
    val callback by rememberUpdatedState(onMenu)
    LaunchedEffect(open) { callback(open) }
    DisposableEffect(Unit) { onDispose { callback(false) } }
}

/** Ausgabegeräte (Hörmuschel, Lautsprecher, Bluetooth, Kabel) als Menüeinträge, das aktuelle mit Haken. */
@Composable
private fun RouteItems(s: CallState, manager: CallManager, onDone: () -> Unit) {
    s.routes.forEach { option ->
        DropdownMenuItem(
            text = { Text(option.label) },
            leadingIcon = { Icon(routeIcon(option.route), null) },
            trailingIcon = { if (option.route == s.route) Icon(Icons.Filled.Check, null) },
            onClick = {
                onDone()
                manager.selectRoute(option.route)
            },
        )
    }
}

/**
 * „Mehr“ (⋯): [items] und – solange der Ton auf dem Handy läuft und es eine Wahl gibt – die Audioausgabe. [onMenu] erfährt,
 * ob das Menü offen ist (die Knopfleiste über dem Video blendet sich dann nicht aus).
 */
@Composable
internal fun MoreButton(
    s: CallState,
    manager: CallManager,
    items: List<CallMenuItem>,
    modifier: Modifier = Modifier,
    showLabel: Boolean = true,
    onMenu: (Boolean) -> Unit = {},
) {
    var menu by remember { mutableStateOf(false) }
    ReportMenu(menu, onMenu)
    val routes = s.device == null && s.routes.size > 1
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        CallButton(
            icon = Icons.Filled.MoreHoriz,
            label = stringResource(R.string.call_ui_more),
            description = stringResource(R.string.call_ui_more_options),
            enabled = s.phase != CallPhase.ENDED && (routes || items.isNotEmpty()),
            showLabel = showLabel,
            onClick = { menu = true },
        )
        MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            items.forEach { item ->
                DropdownMenuItem(
                    text = { Text(item.label) },
                    leadingIcon = { Icon(item.icon, null) },
                    enabled = item.enabled,
                    onClick = {
                        menu = false
                        item.onClick()
                    },
                )
            }
            if (routes) {
                if (items.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text(
                    stringResource(R.string.call_ui_audio_output),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                RouteItems(s, manager) { menu = false }
            }
        }
    }
}

/** Stummschalten – wie bei WhatsApp immer das durchgestrichene Mikrofon, hell, solange stumm. */
@Composable
internal fun MuteButton(s: CallState, manager: CallManager, modifier: Modifier = Modifier, showLabel: Boolean = true) {
    CallButton(
        icon = Icons.Filled.MicOff,
        label = stringResource(R.string.call_ui_mute),
        description = stringResource(if (s.muted) R.string.call_ui_unmute else R.string.call_ui_mute),
        active = s.muted,
        toggle = true,
        enabled = s.phase != CallPhase.ENDED,
        showLabel = showLabel,
        modifier = modifier,
        onClick = manager::toggleMute,
    )
}

/** Roter Auflegen-Knopf. */
@Composable
internal fun EndCallButton(s: CallState, manager: CallManager, modifier: Modifier = Modifier, showLabel: Boolean = true) {
    CallButton(
        icon = Icons.Filled.CallEnd,
        label = stringResource(R.string.call_ui_end),
        description = stringResource(R.string.call_hang_up),
        kind = CallButtonKind.HANG_UP,
        enabled = s.phase != CallPhase.ENDED,
        showLabel = showLabel,
        modifier = modifier,
        onClick = manager::hangUp,
    )
}

/** Chat mit dem Gegenüber bzw. der Gruppe – verkleinert die Anrufansicht. */
@Composable
internal fun ChatButton(s: CallState, modifier: Modifier = Modifier) {
    val actions = LocalCallActions.current
    CallButton(
        icon = Icons.AutoMirrored.Filled.Chat,
        label = stringResource(R.string.call_ui_chat),
        description = stringResource(R.string.call_ui_open_chat),
        enabled = s.phase != CallPhase.ENDED,
        modifier = modifier,
        onClick = actions.openChat,
    )
}

/** Gruppenanruf: weitere Mitglieder einladen bzw. erneut anrufen, wer aufgelegt hat (statt „Chat“). */
@Composable
internal fun InviteButton(s: CallState, modifier: Modifier = Modifier) {
    val actions = LocalCallActions.current
    CallButton(
        icon = Icons.Filled.PersonAdd,
        label = stringResource(R.string.call_ui_invite),
        description = stringResource(R.string.call_ui_invite_desc),
        enabled = s.phase != CallPhase.ENDED && s.phase != CallPhase.INCOMING,
        modifier = modifier,
        onClick = actions.invite,
    )
}

/** Menüeintrag „Weitere Teilnehmer einladen“ für „Mehr“ im Gruppen-Videoanruf. */
@Composable
internal fun inviteItem(s: CallState): CallMenuItem {
    val actions = LocalCallActions.current
    return CallMenuItem(
        Icons.Filled.PersonAdd,
        stringResource(R.string.call_ui_invite_desc),
        enabled = s.phase != CallPhase.ENDED && s.phase != CallPhase.INCOMING,
        onClick = actions.invite,
    )
}

/**
 * „Video“ im Sprachanruf, wenn der Wechsel gerade nicht geht ([CallUpgrade.hint]): ausgegraut, sagt beim Antippen [hint] –
 * statt tot dazustehen.
 */
@Composable
internal fun VideoUnavailableButton(modifier: Modifier = Modifier, hint: String? = null) {
    val context = LocalContext.current
    val text = hint ?: stringResource(R.string.call_ui_video_unavailable)
    CallButton(
        icon = Icons.Filled.Videocam,
        label = stringResource(R.string.video_action),
        description = text,
        unavailable = true,
        modifier = modifier,
        onClick = { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() },
    )
}

/** Eigene Kamera an/aus (Videoanruf) – hell, solange sie aus ist. */
@Composable
internal fun CameraButton(s: CallState, cameraOn: Boolean, onCamera: () -> Unit, modifier: Modifier = Modifier, showLabel: Boolean = true) {
    CallButton(
        icon = if (cameraOn) Icons.Filled.Videocam else Icons.Filled.VideocamOff,
        label = stringResource(R.string.call_ui_camera),
        description = stringResource(if (cameraOn) R.string.video_camera_off else R.string.video_camera_on),
        active = !cameraOn,
        toggle = true,
        enabled = !s.videoBlocked && s.phase != CallPhase.ENDED,
        showLabel = showLabel,
        modifier = modifier,
        onClick = onCamera,
    )
}

/** Vorder-/Rückkamera. */
@Composable
internal fun FlipButton(s: CallState, manager: CallManager, cameraOn: Boolean, modifier: Modifier = Modifier, showLabel: Boolean = true) {
    CallButton(
        icon = Icons.Filled.Cameraswitch,
        label = stringResource(R.string.call_ui_flip),
        description = stringResource(R.string.video_switch_camera),
        enabled = cameraOn && !s.videoBlocked && !s.screenSharing && s.phase != CallPhase.ENDED,
        showLabel = showLabel,
        modifier = modifier,
        onClick = manager::switchCamera,
    )
}

/** Bildschirm teilen bzw. Teilen beenden (Videoanruf, erst im Gespräch). */
@Composable
internal fun ShareScreenButton(s: CallState, manager: CallManager, onScreen: () -> Unit, modifier: Modifier = Modifier, showLabel: Boolean = true) {
    CallButton(
        icon = if (s.screenSharing) Icons.AutoMirrored.Filled.StopScreenShare else Icons.AutoMirrored.Filled.ScreenShare,
        label = stringResource(R.string.call_ui_share),
        description = stringResource(if (s.screenSharing) R.string.video_screen_stop else R.string.video_screen_share),
        active = s.screenSharing,
        toggle = true,
        enabled = s.video && !s.videoBlocked && s.phase == CallPhase.CONNECTED,
        showLabel = showLabel,
        modifier = modifier,
        onClick = { if (s.screenSharing) manager.stopScreenShare() else onScreen() },
    )
}

/** Menüeintrag „Bildschirm teilen“ bzw. „Teilen beenden“ für „Mehr“. */
@Composable
internal fun shareScreenItem(s: CallState, manager: CallManager, onScreen: () -> Unit): CallMenuItem =
    CallMenuItem(
        icon = if (s.screenSharing) Icons.AutoMirrored.Filled.StopScreenShare else Icons.AutoMirrored.Filled.ScreenShare,
        label = stringResource(if (s.screenSharing) R.string.video_screen_stop else R.string.video_screen_share),
        enabled = s.video && !s.videoBlocked && s.phase == CallPhase.CONNECTED,
    ) { if (s.screenSharing) manager.stopScreenShare() else onScreen() }

/** Menüeintrag „Chat öffnen“ für „Mehr“. */
@Composable
internal fun openChatItem(): CallMenuItem {
    val actions = LocalCallActions.current
    return CallMenuItem(Icons.AutoMirrored.Filled.Chat, stringResource(R.string.call_ui_open_chat), onClick = actions.openChat)
}

/**
 * Knöpfe eines Sprachanrufs (1:1 und Gruppe), zwei Reihen wie bei WhatsApp:
 * Lautsprecher · Video (Wechsel zu Video, [VideoSwitchButton]) · Stumm, darunter Mehr · Chat · Beenden – im Gruppenanruf
 * Mehr (Chat öffnen) · Einladen · Beenden.
 */
@Composable
internal fun VoiceControls(s: CallState, manager: CallManager) {
    CallControlsCard {
        CallButtonRow {
            SpeakerButton(s, manager, Modifier.weight(1f))
            VideoSwitchButton(s, Modifier.weight(1f))
            MuteButton(s, manager, Modifier.weight(1f))
        }
        CallButtonRow {
            if (s.group) {
                MoreButton(s, manager, items = listOf(openChatItem()), modifier = Modifier.weight(1f))
                InviteButton(s, Modifier.weight(1f))
            } else {
                MoreButton(s, manager, items = emptyList(), modifier = Modifier.weight(1f))
                ChatButton(s, Modifier.weight(1f))
            }
            EndCallButton(s, manager, Modifier.weight(1f))
        }
    }
}

/**
 * Knöpfe eines Videoanrufs ohne großes Bild (es klingelt, Kamera der Gegenseite aus …):
 * Lautsprecher · Kamera · Stumm, darunter Mehr (Kamera wechseln, Chat) · Teilen · Beenden.
 */
@Composable
internal fun VideoCardControls(s: CallState, manager: CallManager, cameraOn: Boolean, onCamera: () -> Unit, onScreen: () -> Unit) {
    val flip = CallMenuItem(
        Icons.Filled.Cameraswitch,
        stringResource(R.string.video_switch_camera),
        enabled = cameraOn && !s.videoBlocked && !s.screenSharing,
        onClick = manager::switchCamera,
    )
    CallControlsCard {
        ZoomSteps(s, manager, cameraOn, Modifier.align(Alignment.CenterHorizontally))
        CallButtonRow {
            SpeakerButton(s, manager, Modifier.weight(1f))
            CameraButton(s, cameraOn, onCamera, Modifier.weight(1f))
            MuteButton(s, manager, Modifier.weight(1f))
        }
        CallButtonRow {
            MoreButton(s, manager, items = listOfNotNull(flip, if (s.group) inviteItem(s) else null, openChatItem()), modifier = Modifier.weight(1f))
            ShareScreenButton(s, manager, onScreen, Modifier.weight(1f))
            EndCallButton(s, manager, Modifier.weight(1f))
        }
    }
}

/** Ablehnen (rot) und Annehmen (grün, wippt sanft) in der Karte unten. */
@Composable
internal fun IncomingControls(s: CallState, manager: CallManager, onAccept: () -> Unit) {
    CallControlsCard {
        CallButtonRow {
            CallButton(
                icon = Icons.Filled.CallEnd,
                label = stringResource(R.string.call_decline),
                kind = CallButtonKind.HANG_UP,
                size = 68.dp,
                modifier = Modifier.weight(1f),
                onClick = manager::decline,
            )
            CallButton(
                icon = if (s.video) Icons.Filled.Videocam else Icons.Filled.Call,
                label = stringResource(R.string.call_accept),
                kind = CallButtonKind.ACCEPT,
                size = 68.dp,
                pulse = true,
                modifier = Modifier.weight(1f),
                onClick = onAccept,
            )
        }
    }
}

internal fun routeIcon(route: AudioRoute): ImageVector = when (route) {
    AudioRoute.EARPIECE -> Icons.Filled.PhoneInTalk
    AudioRoute.SPEAKER -> Icons.AutoMirrored.Filled.VolumeUp
    AudioRoute.BLUETOOTH -> Icons.Filled.Bluetooth
    AudioRoute.WIRED -> Icons.Filled.Headphones
}
