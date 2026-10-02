package eu.threedns.meshup.ui.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlin.math.roundToInt

enum class RecordMode { IDLE, HOLDING, LOCKED }

class RecordCallbacks(
    /** false = Aufnahme nicht möglich (z. B. Berechtigung fehlt). */
    val onStart: () -> Boolean,
    val onCancel: () -> Unit,
    val onSend: () -> Unit,
    val onLock: () -> Unit,
)

@Composable
fun ChatInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    enterToSend: Boolean,
    reply: (@Composable () -> Unit)?,
    recordMode: RecordMode,
    recordElapsed: Long,
    recordLevel: Float,
    onSend: () -> Unit,
    onGallery: () -> Unit,
    onCamera: () -> Unit,
    onDocument: (() -> Unit)?,
    record: RecordCallbacks,
) {
    val colors = MeshTheme.chat
    var drag by remember { mutableStateOf(Offset.Zero) }
    var attachMenu by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val cancelThreshold = with(density) { 110.dp.toPx() }
    val lockThreshold = with(density) { 90.dp.toPx() }
    val callbacks by rememberUpdatedState(record)

    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(24.dp))
                .background(colors.inputBar),
        ) {
            if (reply != null && recordMode == RecordMode.IDLE) reply()
            Row(
                Modifier.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (recordMode) {
                    RecordMode.IDLE -> {
                        Spacer(Modifier.width(16.dp))
                        Box(
                            Modifier
                                .weight(1f)
                                .padding(vertical = 12.dp),
                        ) {
                            if (text.isEmpty()) Text("Nachricht", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 17.sp)
                            BasicTextField(
                                value = text,
                                onValueChange = onTextChange,
                                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 17.sp),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                maxLines = 6,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Sentences,
                                    imeAction = if (enterToSend) ImeAction.Send else ImeAction.Default,
                                ),
                                keyboardActions = KeyboardActions(onSend = { onSend() }),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Box {
                            IconButton(onClick = { attachMenu = true }) {
                                Icon(Icons.Outlined.AttachFile, "Anhang", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Galerie (Foto & Video)") },
                                    leadingIcon = { Icon(Icons.Outlined.Image, null) },
                                    onClick = { attachMenu = false; onGallery() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Kamera") },
                                    leadingIcon = { Icon(Icons.Outlined.CameraAlt, null) },
                                    onClick = { attachMenu = false; onCamera() },
                                )
                                if (onDocument != null) {
                                    DropdownMenuItem(
                                        text = { Text("Dokument / große Datei") },
                                        leadingIcon = { Icon(Icons.Outlined.Description, null) },
                                        onClick = { attachMenu = false; onDocument() },
                                    )
                                }
                            }
                        }
                        if (text.isEmpty()) {
                            IconButton(onClick = onCamera) {
                                Icon(Icons.Outlined.CameraAlt, "Kamera", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    RecordMode.HOLDING -> {
                        RecordingIndicator(recordElapsed)
                        Spacer(Modifier.weight(1f))
                        Text(
                            "‹  Zum Abbrechen wischen",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 15.sp,
                            modifier = Modifier
                                .offset { IntOffset((drag.x / 2).roundToInt().coerceAtMost(0), 0) }
                                .alpha((1f + drag.x / cancelThreshold).coerceIn(0.2f, 1f))
                                .padding(end = 16.dp),
                        )
                    }
                    RecordMode.LOCKED -> {
                        IconButton(onClick = record.onCancel) {
                            Icon(Icons.Filled.Delete, "Verwerfen", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        RecordingIndicator(recordElapsed)
                        Spacer(Modifier.width(12.dp))
                        LevelBar(recordLevel, Modifier.weight(1f))
                        Spacer(Modifier.width(16.dp))
                    }
                }
            }
        }
        Spacer(Modifier.width(6.dp))

        Box(contentAlignment = Alignment.BottomCenter) {
            // Schloss zum Einrasten über dem Mikrofon-Knopf.
            androidx.compose.animation.AnimatedVisibility(
                visible = recordMode == RecordMode.HOLDING,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.offset(y = (-64).dp),
            ) {
                Column(
                    Modifier
                        .offset { IntOffset(0, (drag.y / 3).roundToInt().coerceAtMost(0)) }
                        .background(colors.inputBar, RoundedCornerShape(24.dp))
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(Icons.Filled.Lock, "Einrasten", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Icon(Icons.Filled.KeyboardArrowUp, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            val showSend = text.isNotBlank() || recordMode == RecordMode.LOCKED
            Box(
                Modifier
                    .offset { if (recordMode == RecordMode.HOLDING) IntOffset(drag.x.roundToInt().coerceAtMost(0), drag.y.roundToInt().coerceAtMost(0)) else IntOffset.Zero }
                    .scale(if (recordMode == RecordMode.HOLDING) 1.2f else 1f)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colors.fab)
                    .then(
                        if (showSend) {
                            Modifier.clickable { if (recordMode == RecordMode.LOCKED) record.onSend() else onSend() }
                        } else {
                            Modifier.pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    if (!callbacks.onStart()) return@awaitEachGesture
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    var result = 0 // 0 senden, 1 abbrechen, 2 einrasten
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        drag = change.position - down.position
                                        change.consume()
                                        if (drag.x < -cancelThreshold) {
                                            result = 1
                                            break
                                        }
                                        if (drag.y < -lockThreshold) {
                                            result = 2
                                            break
                                        }
                                    }
                                    drag = Offset.Zero
                                    when (result) {
                                        1 -> {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            callbacks.onCancel()
                                        }
                                        2 -> callbacks.onLock()
                                        else -> callbacks.onSend()
                                    }
                                }
                            }
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (showSend) Icons.AutoMirrored.Filled.Send else Icons.Filled.Mic,
                    if (showSend) "Senden" else "Gedrückt halten für Sprachnachricht",
                    tint = colors.onFab,
                )
            }
        }
    }
}

@Composable
private fun RecordingIndicator(elapsed: Long) {
    val blink = rememberInfiniteTransition(label = "blink")
    val alpha by blink.animateFloat(1f, 0.2f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "alpha")
    Spacer(Modifier.width(16.dp))
    Icon(Icons.Filled.Mic, null, tint = Color(0xFFEA0038), modifier = Modifier.alpha(alpha))
    Spacer(Modifier.width(8.dp))
    Text(Format.duration(elapsed.toInt()), fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun LevelBar(level: Float, modifier: Modifier) {
    Box(
        modifier
            .heightIn(min = 4.dp)
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(level.coerceIn(0.05f, 1f))
                .heightIn(min = 4.dp)
                .background(MeshTheme.chat.unreadBadge),
        )
    }
}

/** Zitat über dem Eingabefeld beim Antworten. */
@Composable
fun ReplyPreview(name: String, text: String, accent: Color, onClose: () -> Unit) {
    Row(
        Modifier
            .padding(start = 6.dp, end = 6.dp, top = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(4.dp)
                .heightIn(min = 52.dp)
                .background(accent),
        )
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(name, color = accent, fontSize = 13.sp, maxLines = 1)
            Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, maxLines = 2)
        }
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Antwort abbrechen", Modifier.size(18.dp)) }
    }
}
