package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.share.SharedItem
import eu.threedns.meshup.ui.components.EmoticonTyping
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.ObserveUserText
import eu.threedns.meshup.ui.nav.LocalContainer

/** An MeshUp geteilte Dateien für einen Chat, mit vorbelegter Bildunterschrift. */
data class SharedFiles(val items: List<SharedItem>, val caption: String)

/** Symbol für eine Datei nach ihrem Typ. */
fun fileIcon(mime: String): ImageVector = when {
    mime.startsWith("audio/") -> Icons.Filled.AudioFile
    mime == "application/pdf" -> Icons.Filled.PictureAsPdf
    mime.startsWith("text/") || mime.contains("document") || mime.contains("msword") -> Icons.Filled.Description
    else -> Icons.Filled.InsertDriveFile
}

/**
 * Bestätigung vor dem Senden geteilter Dateien (Dokumente, Audio …): Namen und Größen, dazu eine
 * Bildunterschrift für die erste Datei. Was der Nutzer dort tippt, meldet [onCaptionChange] – der Aufrufer rettet es über
 * einen Neustart des Prozesses ([SendDialogs]). Emoticons werden wie im Chat zu Emojis; mit [enterToSend] („Enter zum
 * Senden“) sendet Enter wie „Senden“ (Bildschirmtastatur und Hardware-Tastatur, auch ohne Bildunterschrift).
 */
@Composable
fun SharedFilesDialog(
    files: List<SharedItem>,
    caption: String,
    onCaptionChange: (String) -> Unit,
    enterToSend: Boolean,
    onDismiss: () -> Unit,
    onSend: (String) -> Unit,
) {
    val emoticons = LocalContainer.current.settings.settings.collectAsState().value.emoticons
    // Nicht rememberSaveable: Die Bildunterschrift rettet der Aufrufer (caption) – ein gespeichertes Feld käme sonst nach
    // einem Neustart womöglich im nächsten, ganz anderen Dialog wieder.
    val typing = remember { EmoticonTyping(caption) }
    typing.enabled = emoticons
    ObserveUserText(typing) { onCaptionChange(it) }
    fun send() = onSend(typing.finish())
    val enterKeys = rememberEnterKeyHandler(typing, enterToSend, needsText = false) { send() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.share_files_title, files.size, files.size)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                files.take(MAX_LISTED).forEach { f ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                            contentAlignment = Alignment.Center,
                        ) { Icon(fileIcon(f.mime), null, tint = MaterialTheme.colorScheme.onSecondaryContainer) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                            Text(Format.bytes(f.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (files.size > MAX_LISTED) {
                    Text(
                        stringResource(R.string.share_more_files, files.size - MAX_LISTED),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(2.dp))
                OutlinedTextField(
                    state = typing.state,
                    inputTransformation = typing.inputTransformation,
                    placeholder = { Text(stringResource(R.string.chat_caption_hint)) },
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = if (enterToSend) ImeAction.Send else ImeAction.Default,
                    ),
                    onKeyboardAction = if (enterToSend) KeyboardActionHandler { send() } else null,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onPreviewKeyEvent(enterKeys),
                )
            }
        },
        confirmButton = {
            Button(onClick = { send() }, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(stringResource(R.string.chat_send))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
}

private const val MAX_LISTED = 5
