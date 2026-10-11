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
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.AlertDialog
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
import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.share.SharedItem
import eu.threedns.meshup.ui.components.EmoticonTyping
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.ObserveUserText
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.stories.StoryMentionOutput

/** An MeshUp geteilte Dateien für einen Chat, mit vorbelegter Bildunterschrift (samt ihren Erwähnungen, in Gruppen). */
data class SharedFiles(val items: List<SharedItem>, val caption: String, val mentions: List<Mention> = emptyList())

/** Symbol für eine Datei nach ihrem Typ. */
fun fileIcon(mime: String): ImageVector = when {
    mime.startsWith("audio/") -> Icons.Filled.AudioFile
    mime == "application/pdf" -> Icons.Filled.PictureAsPdf
    mime.startsWith("text/") || mime.contains("document") || mime.contains("msword") -> Icons.Filled.Description
    else -> Icons.AutoMirrored.Filled.InsertDriveFile
}

/**
 * Bestätigung vor dem Senden geteilter Dateien (Dokumente, Audio …): Namen und Größen, dazu eine
 * Bildunterschrift für die erste Datei. Was der Nutzer dort tippt, meldet [onCaptionChange] – der Aufrufer rettet es über
 * einen Neustart des Prozesses ([SendDialogs]). Emoticons werden wie im Chat zu Emojis; mit [enterToSend] („Enter zum
 * Senden“) sendet Enter wie „Senden“ (Bildschirmtastatur und Hardware-Tastatur, auch ohne Bildunterschrift).
 * In Gruppen ([mentionPeople]) öffnet „@“ über dem Feld die Vorschläge zum Erwähnen wie im Eingabefeld; die Erwähnungen
 * ([mentions]) gehen mit der Bildunterschrift. Langer Druck auf „Senden“ → „Senden planen“ ([onSchedule]: Bildunterschrift
 * samt Erwähnungen und Zeitpunkt).
 */
@Composable
fun SharedFilesDialog(
    files: List<SharedItem>,
    caption: String,
    onCaptionChange: (String, List<Mention>) -> Unit,
    enterToSend: Boolean,
    onDismiss: () -> Unit,
    onSend: (String, List<Mention>) -> Unit,
    mentions: List<Mention> = emptyList(),
    /** Wen man in der Bildunterschrift erwähnen kann (Gruppe bzw. Netz-Gruppe); null = keine Erwähnungen. */
    mentionPeople: Map<String, MentionPerson>? = null,
    onSchedule: ((caption: String, mentions: List<Mention>, at: Long) -> Unit)? = null,
) {
    val emoticons = LocalContainer.current.settings.settings.collectAsState().value.emoticons
    // Nicht rememberSaveable: Die Bildunterschrift rettet der Aufrufer (caption) – ein gespeichertes Feld käme sonst nach
    // einem Neustart womöglich im nächsten, ganz anderen Dialog wieder.
    val typing = remember { EmoticonTyping(caption).also { if (mentions.isNotEmpty()) it.set(caption, mentions) } }
    typing.enabled = emoticons
    // Die Erwähnungen ändern sich nur mit dem Text – sie gehen mit ihm an den Aufrufer.
    ObserveUserText(typing) { onCaptionChange(it, typing.mentions) }
    /** Fertige Bildunterschrift samt Erwähnungen (nur, wo man erwähnen kann). */
    fun finished(): Pair<String, List<Mention>> {
        val text = typing.finish()
        return text to if (mentionPeople != null && text.isNotBlank()) typing.mentions else emptyList()
    }
    fun send() {
        val (text, spans) = finished()
        onSend(text, spans)
    }
    val enterKeys = rememberEnterKeyHandler(typing, enterToSend, needsText = false) { send() }
    val primary = MaterialTheme.colorScheme.primary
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
                // „@“ in Gruppen: Vorschläge direkt über dem Feld wie im Eingabefeld des Chats.
                if (mentionPeople != null) {
                    FieldMentionSuggestions(typing, mentionPeople, stringResource(R.string.mention_all), Modifier.fillMaxWidth())
                }
                OutlinedTextField(
                    state = typing.state,
                    inputTransformation = typing.inputTransformation,
                    // Gewählte Erwähnungen hervorgehoben (fett, leicht hinterlegt).
                    outputTransformation = remember(typing, primary) { StoryMentionOutput({ typing.mentions }, primary) },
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
            ScheduleSendButton(filled = true, onSend = { send() }, onSchedule = onSchedule?.let { schedule -> { at: Long -> finished().let { (text, spans) -> schedule(text, spans, at) } } })
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
}

private const val MAX_LISTED = 5
