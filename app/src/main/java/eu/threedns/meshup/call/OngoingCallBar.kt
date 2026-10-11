package eu.threedns.meshup.call

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.components.safeSides

/**
 * Leiste „zurück zum Anruf“ wie bei WhatsApp: Solange ein Anruf läuft (auch ein eingehender, auch ein Gruppenanruf),
 * steht sie oben über [content] – unter der Statusleiste, deren Fläche sie mit einfärbt. [content] rutscht nach unten und
 * bekommt die Statusleiste als verbraucht (Scaffold, TopAppBar und statusBarsPadding rechnen sie dann nicht noch einmal).
 * Im Querformat liegen 3-Tasten-Navigation und Kamera-Aussparung seitlich: Die Fläche reicht darunter, die Knöpfe rücken
 * davon weg (sonst lägen Stumm bzw. Auflegen unter der Navigationsleiste und wären nicht antippbar). Ist das Fenster
 * dort niedrig und die Tastatur offen, klappt die Leiste weg: Über die Tastatur passen dann gerade noch Kopfzeile und
 * Eingabefeld – mit der Leiste verschwände das Eingabefeld hinter der Tastatur.
 * Tippen öffnet die Anrufansicht. Nach dem Ende („Anruf beendet“) klappt sie weg. [enabled] = false blendet sie aus,
 * etwa auf bildschirmfüllenden Ansichten (Status, Bildbetrachter) und bei der Einrichtung.
 */
@Composable
fun OngoingCallScaffold(calls: CallManager, enabled: Boolean, content: @Composable () -> Unit) {
    val state by calls.state.collectAsStateWithLifecycle()
    val current = state
    // Beim Wegklappen zeigt die Leiste noch den letzten Stand (der Anruf ist dann schon null).
    val last = remember { arrayOfNulls<CallState>(1) }
    if (current != null) last[0] = current
    val shown = current ?: last[0]
    val visible = remember { MutableTransitionState(false) }
    // Ziel der Tastatur-Animation: klappt gleich zu Beginn des Öffnens weg, nicht erst danach.
    val imeTarget = WindowInsets.imeAnimationTarget
    val density = LocalDensity.current
    val keyboard by remember(imeTarget, density) { derivedStateOf { imeTarget.getBottom(density) > 0 } }
    val typingLow = keyboard && rememberWindowShape().compactHeight
    visible.targetState = enabled && current != null && !typingLow
    val present = shown != null && (visible.currentState || visible.targetState)
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        if (present) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                // Die Statusleiste gehört sofort der Leiste (kein Sprung des Inhalts), nur die Leiste selbst klappt auf.
                Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
                AnimatedVisibility(
                    visibleState = visible,
                    enter = expandVertically(expandFrom = Alignment.Top),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top),
                ) {
                    OngoingCallBar(shown!!, calls) { context.startActivity(CallActivity.intent(context, null)) }
                }
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(if (present) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier),
        ) { content() }
    }
}

/** Die Leiste selbst: stumm · „Name – Zustand“ in Grün · auflegen. */
@Composable
private fun OngoingCallBar(s: CallState, calls: CallManager, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    // Im hellen Design ein dunkleres Grün, damit die Schrift auf hellem Grund gut lesbar bleibt.
    val green = if (scheme.surface.luminance() < 0.5f) CallColors.accept else Color(0xFF008069)
    val now = rememberCallClock(s.connectedAt)
    val status = CallUiText.bannerStatus(s, now, AppTexts)
    val text = TextStyle(color = green, fontSize = 15.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
    Row(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeSides)
            .height(52.dp)
            .clickable(onClickLabel = stringResource(R.string.call_ui_back_to_call), onClick = onOpen)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (CallUiText.bannerCanMute(s)) {
            BarButton(
                icon = Icons.Filled.MicOff,
                description = stringResource(if (s.muted) R.string.call_ui_unmute else R.string.call_ui_mute),
                background = if (s.muted) scheme.onSurface else scheme.onSurface.copy(alpha = 0.10f),
                tint = if (s.muted) scheme.surface else scheme.onSurface,
                toggled = s.muted,
                onClick = calls::toggleMute,
            )
        } else {
            Spacer(Modifier.size(36.dp))
        }
        Row(
            Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (s.video) Icons.Filled.Videocam else Icons.Filled.Call, null, tint = green, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(s.name.ifBlank { "…" }, style = text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Text(" – $status", style = text, maxLines = 1, softWrap = false)
        }
        if (CallUiText.bannerVideoRequest(s)) {
            // Das Gegenüber möchte zu Video wechseln: gleich hier ablehnen bzw. wechseln (öffnet den Anruf mit Kamera).
            BarButton(
                icon = Icons.Filled.VideocamOff,
                description = stringResource(R.string.call_video_switch_decline_desc),
                background = scheme.onSurface.copy(alpha = 0.10f),
                tint = scheme.onSurface,
                onClick = { calls.answerVideoRequest(false) },
            )
            Spacer(Modifier.width(8.dp))
            BarButton(
                icon = Icons.Filled.Videocam,
                description = stringResource(R.string.call_video_switch_accept_desc),
                background = CallColors.accept,
                tint = Color.White,
                onClick = { context.startActivity(CallActivity.intent(context, CallActivity.ACTION_ACCEPT_VIDEO)) },
            )
        } else if (CallUiText.bannerCanHangUp(s)) {
            BarButton(
                icon = Icons.Filled.CallEnd,
                description = stringResource(if (s.phase == CallPhase.INCOMING) R.string.call_decline else R.string.call_hang_up),
                background = CallColors.hangUp,
                tint = Color.White,
                onClick = calls::hangUp,
            )
        } else {
            Spacer(Modifier.size(36.dp))
        }
    }
}

/** Kleiner runder Knopf in der Leiste; [toggled] ≠ null = Schalter (stumm). */
@Composable
private fun BarButton(icon: ImageVector, description: String, background: Color, tint: Color, toggled: Boolean? = null, onClick: () -> Unit) {
    val click = if (toggled != null) {
        Modifier.toggleable(value = toggled, role = Role.Switch) { onClick() }
    } else {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    }
    Box(
        Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(background)
            .then(click),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = tint, modifier = Modifier.size(20.dp)) }
}
