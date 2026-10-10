package eu.threedns.meshup.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.radio.RadioChatState
import eu.threedns.meshup.radio.TalkResult
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** Symbol in der Chat-Leiste: öffnet bzw. schließt das Funkgerät (hervorgehoben, wenn offen oder im Hintergrund aktiv). */
@Composable
internal fun RadioActionButton(open: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            Icons.Outlined.SettingsInputAntenna,
            stringResource(if (open) R.string.radio_close else R.string.radio_open),
            tint = if (open) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Gibt es das Funkgerät in diesem Chat? Nicht in anonym beigetretenen Gruppen, nicht mit Blockierten. */
@Composable
internal fun radioAvailable(conversation: ConversationEntity?, blocked: Boolean): Boolean =
    !blocked && LocalContainer.current.radio.available(conversation)

/** Oben im Chat, solange jemand anderes funkt: „Anna spricht …“ mit pulsierender Antenne. */
@Composable
internal fun RadioSpeakingBanner(chatId: String) {
    val radio = LocalContainer.current.radio
    val state by remember(chatId) { radio.state(chatId) }.collectAsStateWithLifecycle(RadioChatState())
    val name = state.speakerName ?: return
    if (state.speaker == null) return
    val pulse = rememberInfiniteTransition(label = "radio-pulse")
    // Nur beim Zeichnen gelesen (graphicsLayer, drawBehind): Die Antenne pulsiert, ohne dass der Chat-Kopf sich in jedem Bild
    // neu zusammensetzt.
    val alpha = pulse.animateFloat(0.45f, 1f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "alpha")
    val audible = state.audible
    val circle = MaterialTheme.colorScheme.tertiary
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.tertiaryContainer)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Outlined.SettingsInputAntenna,
            null,
            tint = MaterialTheme.colorScheme.onTertiary,
            modifier = Modifier
                .size(28.dp)
                .graphicsLayer {
                    val s = if (audible) 0.9f + alpha.value * 0.1f else 1f
                    scaleX = s
                    scaleY = s
                }
                .drawBehind { drawCircle(circle.copy(alpha = if (audible) alpha.value else 0.6f)) }
                .padding(6.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            stringResource(if (state.audible) R.string.radio_speaking else R.string.radio_speaking_later, name),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Funkgerät über dem Eingabefeld: großer Knopf zum Halten (Halbduplex – „belegt“, solange ein anderer
 * spricht), Zustand in einer Zeile und „Im Hintergrund hören“ für diesen Chat.
 */
@Composable
internal fun RadioPanel(chatId: String, onClose: () -> Unit) {
    val container = LocalContainer.current
    val radio = container.radio
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val state by remember(chatId) { radio.state(chatId) }.collectAsStateWithLifecycle(RadioChatState())
    val level by radio.level.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val peers by container.engine.peers.collectAsStateWithLifecycle()
    val conversation by remember(chatId) { container.repository.conversation(chatId) }.collectAsStateWithLifecycle(null)
    val group = conversation?.type == ConversationType.GROUP
    val members by remember(chatId, group) {
        if (group) container.repository.groupMembers(chatId) else flowOf(emptyList())
    }.collectAsStateWithLifecycle(emptyList())
    val online = peers.mapTo(HashSet()) { it.key }
    val reachable = if (group) {
        members.count { !it.anonymous && it.memberKey != container.myKey && it.memberKey in online }
    } else {
        if (conversation?.peerKey in online) 1 else 0
    }

    // Kurzer Hinweis in der Statuszeile (belegt, Mikrofon, Anruf …).
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(notice) {
        if (notice != null) {
            delay(2_500)
            notice = null
        }
    }
    LaunchedEffect(state.busyAt) {
        if (state.busyAt > 0 && SystemClock.elapsedRealtime() - state.busyAt < 2_000) {
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
            notice = state.speakerName?.let { Strings.get(R.string.radio_busy_speaker, it) } ?: Strings.get(R.string.radio_busy)
        }
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) notice = Strings.get(R.string.radio_mic_needed)
    }
    val holding = remember { AtomicBoolean(false) }
    var pressedAt by remember { mutableStateOf(0L) }
    // Ergebnis des letzten Drückens; null, solange es noch aussteht.
    var lastResult by remember { mutableStateOf<TalkResult?>(null) }
    // Verschwindet der Knopf, während er gehalten wird (Chat verlassen, Anruf …): loslassen.
    DisposableEffect(chatId) {
        onDispose { if (holding.getAndSet(false)) radio.release() }
    }

    fun onPress() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        holding.set(true)
        pressedAt = SystemClock.elapsedRealtime()
        lastResult = null
        scope.launch {
            val result = radio.press(chatId)
            lastResult = result
            when (result) {
                // Schon losgelassen, während der Kanal belegt wurde: gleich wieder freigeben.
                TalkResult.STARTED -> if (holding.get()) haptics.performHapticFeedback(HapticFeedbackType.LongPress) else radio.release()
                TalkResult.BUSY -> Unit // Rückmeldung über busyAt
                TalkResult.IN_CALL -> notice = Strings.get(R.string.radio_in_call)
                TalkResult.NO_MICROPHONE -> notice = Strings.get(R.string.radio_mic_needed)
                TalkResult.UNAVAILABLE -> notice = Strings.get(R.string.radio_unavailable)
            }
        }
    }

    fun onRelease() {
        if (!holding.getAndSet(false)) return
        radio.release()
        // „Zum Sprechen gedrückt halten“ nur, wenn wirklich gesendet wurde (bzw. es noch aussteht) – sonst
        // bliebe der eigentliche Grund (Anruf, Mikrofon, belegt) nicht stehen.
        val sending = lastResult == null || lastResult == TalkResult.STARTED
        if (sending && SystemClock.elapsedRealtime() - pressedAt < 400) notice = Strings.get(R.string.radio_too_short)
    }

    val talking = state.talking
    val busy = state.speaker != null && !talking
    val elapsed by produceState(0L, state.talkingSince) {
        while (state.talkingSince > 0) {
            value = SystemClock.elapsedRealtime() - state.talkingSince
            delay(200)
        }
        value = 0L
    }
    val status = notice ?: when {
        talking -> Strings.get(R.string.radio_talking, Format.duration(elapsed.toInt())) +
            if (state.listeners > 0) " · " + pluralStringResource(R.plurals.radio_listeners, state.listeners, state.listeners) else ""
        busy -> stringResource(R.string.radio_busy_speaker, state.speakerName.orEmpty())
        reachable > 0 -> pluralStringResource(R.plurals.radio_free, reachable, reachable)
        else -> stringResource(R.string.radio_nobody)
    }

    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.SettingsInputAntenna, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.radio_title),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.radio_close)) }
            }
            Text(
                status,
                style = MaterialTheme.typography.bodyMedium,
                color = if (busy || notice != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            )
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().padding(end = 12.dp), contentAlignment = Alignment.Center) {
                TalkButton(
                    talking = talking,
                    busy = busy,
                    level = if (talking) level else 0f,
                    onPress = ::onPress,
                    onRelease = ::onRelease,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.radio_hold_to_talk),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
            )
            Spacer(Modifier.height(6.dp))
            val background = chatId in settings.radioBackgroundChats
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { scope.launch { radio.setBackground(chatId, !background) } }
                    .padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.radio_background), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.radio_background_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = background, onCheckedChange = { on -> scope.launch { radio.setBackground(chatId, on) } })
            }
        }
    }
}

/** Runder Sprechknopf: wächst beim Halten, der Ring folgt dem Mikrofonpegel; grau, solange ein anderer spricht. */
@Composable
private fun TalkButton(talking: Boolean, busy: Boolean, level: Float, onPress: () -> Unit, onRelease: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val color by animateColorAsState(
        when {
            talking -> scheme.tertiary
            busy -> scheme.surfaceVariant
            else -> scheme.primary
        },
        label = "talk-color",
    )
    val content = if (busy && !talking) scheme.onSurfaceVariant else if (talking) scheme.onTertiary else scheme.onPrimary
    val scale by animateFloatAsState(if (talking) 1.08f else 1f, label = "talk-scale")
    val ring by animateFloatAsState(if (talking) level else 0f, tween(90), label = "talk-ring")
    val description = stringResource(R.string.radio_hold_to_talk)
    Box(
        Modifier
            .size(112.dp)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        // Pegelring hinter dem Knopf.
        Box(
            Modifier
                .size(88.dp)
                .scale(1f + ring * 0.25f)
                .background(color.copy(alpha = if (talking) 0.25f else 0f), CircleShape),
        )
        Box(
            Modifier
                .size(88.dp)
                .scale(scale)
                .clip(CircleShape)
                .background(color)
                .border(2.dp, scheme.surface.copy(alpha = 0.6f), CircleShape)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        onPress()
                        waitForUpOrCancellation()
                        onRelease()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Mic, null, tint = content, modifier = Modifier.size(40.dp))
        }
    }
}
