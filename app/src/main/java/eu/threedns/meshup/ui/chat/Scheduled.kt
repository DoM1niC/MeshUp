package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import eu.threedns.meshup.ui.components.rememberSheetState
import eu.threedns.meshup.ui.components.navigationBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.AlarmOn
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.TimePickerDialogDefaults
import androidx.compose.material3.TimePickerDisplayMode
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ScheduledMedia
import eu.threedns.meshup.data.Scheduling
import eu.threedns.meshup.data.db.ScheduledMessageEntity
import eu.threedns.meshup.ui.components.EmoticonTyping
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.theme.MeshTheme
import java.time.Instant
import java.time.ZoneId
import java.util.Calendar

/**
 * Zeitpunkt wählen (Material 3): erst der Tag im Datumswähler, dann die Uhrzeit im Zeitwähler.
 * [onPick] bekommt den Zeitpunkt; einer in der Vergangenheit wird nicht angenommen. Die Überschriften
 * fragen nach dem Senden – mit [dateTitle] und [timeTitle] etwa nach dem Ende einer Umfrage.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleTimePicker(
    initial: Long?,
    confirmLabel: String,
    onPick: (Long) -> Unit,
    onDismiss: () -> Unit,
    dateTitle: String = stringResource(R.string.sched_pick_date),
    timeTitle: String = stringResource(R.string.sched_pick_time),
) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    val start = remember { initial ?: Scheduling.suggestion(System.currentTimeMillis(), zone) }
    val today = remember { Scheduling.todayUtcMillis(System.currentTimeMillis(), zone) }
    var timeStep by remember { mutableStateOf(false) }
    // Uhrzeit über das Ziffernblatt oder per Tastatur (Umschalter unten links, wie in Material 3 üblich).
    var keyboard by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val dateState = rememberDatePickerState(
        initialSelectedDateMillis = Scheduling.dateUtcMillis(start, zone),
        selectableDates = remember(today) {
            object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= today && utcTimeMillis - today <= Scheduling.MAX_AHEAD_MS

                override fun isSelectableYear(year: Int) = year >= Instant.ofEpochMilli(today).atZone(zone).year
            }
        },
    )
    val startLocal = remember(start) { Instant.ofEpochMilli(start).atZone(zone) }
    val timeState = rememberTimePickerState(startLocal.hour, startLocal.minute, is24Hour = DateFormat.is24HourFormat(context))
    if (!timeStep) {
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(onClick = { timeStep = true }, enabled = dateState.selectedDateMillis != null) { Text(stringResource(R.string.sched_next)) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
        ) {
            DatePicker(
                state = dateState,
                title = { Text(dateTitle, Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp)) },
            )
        }
    } else {
        TimePickerDialog(
            onDismissRequest = onDismiss,
            title = { Text(timeTitle) },
            confirmButton = {
                TextButton(onClick = {
                    val at = Scheduling.combine(dateState.selectedDateMillis ?: today, timeState.hour, timeState.minute, zone)
                    if (Scheduling.isValid(at, System.currentTimeMillis())) onPick(at) else error = true
                }) { Text(confirmLabel) }
            },
            dismissButton = { TextButton(onClick = { timeStep = false }) { Text(stringResource(R.string.sched_back)) } },
            modeToggleButton = {
                TimePickerDialogDefaults.DisplayModeToggle(
                    onDisplayModeChange = { keyboard = !keyboard },
                    displayMode = if (keyboard) TimePickerDisplayMode.Input else TimePickerDisplayMode.Picker,
                )
            },
        ) {
            if (keyboard) TimeInput(state = timeState) else TimePicker(state = timeState)
            if (error) {
                Text(
                    stringResource(R.string.sched_error_time),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

/**
 * Menü am Senden-Knopf eines Sendedialogs (langer Druck, wie im Eingabefeld): „Senden planen“, dann Tag und Uhrzeit im
 * [ScheduleTimePicker]; [onPick] bekommt den Zeitpunkt. Der Dialog darunter bleibt offen, bis geplant ist.
 */
@Composable
fun ScheduleSendMenu(expanded: Boolean, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    MeshDropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.sched_action)) },
            leadingIcon = { Icon(Icons.Outlined.Schedule, null) },
            onClick = {
                onDismiss()
                picking = true
            },
        )
    }
    if (picking) {
        ScheduleTimePicker(
            initial = null,
            confirmLabel = stringResource(R.string.sched_confirm),
            onPick = {
                picking = false
                onPick(it)
            },
            onDismiss = { picking = false },
        )
    }
}

/**
 * „Senden“ eines Sendedialogs (geteilte Dateien, Audio) mit „Senden planen“ beim langen Druck ([onSchedule]; null = nur
 * Senden) – sieht aus wie der Material-3-Knopf an dieser Stelle ([filled]: gefüllt mit Symbol, sonst als Textknopf), denn
 * die kennen keinen langen Druck.
 */
@Composable
fun ScheduleSendButton(filled: Boolean, onSend: () -> Unit, onSchedule: ((Long) -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val color = if (filled) colors.onPrimary else colors.primary
    Box {
        Row(
            Modifier
                .defaultMinSize(minHeight = ButtonDefaults.MinHeight)
                .clip(ButtonDefaults.shape)
                .background(if (filled) colors.primary else Color.Transparent)
                .combinedClickable(
                    role = Role.Button,
                    onLongClick = if (onSchedule != null) ({ menu = true }) else null,
                    onLongClickLabel = if (onSchedule != null) stringResource(R.string.sched_action) else null,
                    onClick = onSend,
                )
                .padding(if (filled) ButtonDefaults.ButtonWithIconContentPadding else ButtonDefaults.TextButtonContentPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (filled) {
                Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(ButtonDefaults.IconSize), tint = color)
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            }
            Text(stringResource(R.string.chat_send), color = color, style = MaterialTheme.typography.labelLarge)
        }
        if (onSchedule != null) ScheduleSendMenu(menu, onDismiss = { menu = false }, onPick = onSchedule)
    }
}

/** „heute, 18:30“, „morgen, 08:00“ oder „10. Oktober, 18:30“. */
@Composable
fun scheduledLabel(at: Long): String {
    val now = System.currentTimeMillis()
    val days = Scheduling.daysFromToday(at, now, ZoneId.systemDefault())
    val time = Format.time(at)
    return when (days) {
        0L -> stringResource(R.string.sched_today, time)
        1L -> stringResource(R.string.sched_tomorrow, time)
        else -> {
            val year = Calendar.getInstance().apply { timeInMillis = at }.get(Calendar.YEAR)
            val thisYear = Calendar.getInstance().get(Calendar.YEAR)
            stringResource(R.string.sched_date_time, Format.date(at, withYear = year != thisYear), time)
        }
    }
}

/**
 * Über dem Eingabefeld, solange in diesem Chat etwas geplant ist: „2 geplante Nachrichten“. Ist die nächste ein Foto, Video
 * bzw. eine Datei, steht ihr Vorschaubild bzw. Symbol davor ([thumbOf]: Pfad je ID).
 */
@Composable
fun ScheduledChip(scheduled: List<ScheduledMessageEntity>, thumbOf: (String) -> String? = { null }, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    val first = scheduled.minByOrNull { it.sendAt } ?: return
    val next = first.sendAt
    val media = remember(first.id, first.media) { ScheduledMedia.decode(first.media) }
    Row(
        Modifier
            .padding(start = 8.dp, end = 8.dp, top = 6.dp)
            .clip(RoundedCornerShape(50))
            .background(colors.inputBar)
            .clickable(onClick = onClick)
            .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Schedule, null, Modifier.size(18.dp), tint = colors.unreadBadge)
        Spacer(Modifier.width(8.dp))
        if (media != null) {
            ScheduledMediaThumb(media, thumbOf(first.id), size = 24.dp, badge = false)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            pluralStringResource(R.plurals.sched_count, scheduled.size, scheduled.size) + " · " + scheduledLabel(next),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Icon(Icons.Filled.KeyboardArrowUp, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Darf die App exakte Wecker stellen? Nach der Rückkehr aus den Einstellungen neu prüfen. */
@Composable
fun rememberExactAlarms(check: () -> Boolean): Boolean {
    var allowed by remember { mutableStateOf(check()) }
    LifecycleResumeEffect(Unit) {
        allowed = check()
        onPauseOrDispose {}
    }
    return allowed
}

/** Hinweis mit „Erlauben“, wenn exakte Wecker fehlen (ab Android 12, „Wecker und Erinnerungen“). */
@Composable
fun ExactAlarmHint(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.AlarmOn, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        Spacer(Modifier.width(10.dp))
        Text(
            stringResource(R.string.sched_exact_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { openExactAlarmSettings(context) }) { Text(stringResource(R.string.sched_exact_allow)) }
    }
}

/** Einstellungsseite „Wecker und Erinnerungen“ für MeshUp öffnen (ab Android 12). */
fun openExactAlarmSettings(context: android.content.Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * Geplante Nachrichten des Chats: Zeitpunkt und Text, je Eintrag sofort senden, bearbeiten oder
 * löschen. Fehlt die Erlaubnis für exakte Wecker, steht oben ein Hinweis mit „Erlauben“. Geplante Fotos, Videos und Dateien
 * mit Vorschaubild ([thumbOf]: Pfad je ID) bzw. Symbol, was es ist („2 Fotos, 1 Video“) und der Bildunterschrift.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledSheet(
    scheduled: List<ScheduledMessageEntity>,
    exactAllowed: Boolean,
    onSendNow: (ScheduledMessageEntity) -> Unit,
    onEdit: (ScheduledMessageEntity) -> Unit,
    onDelete: (ScheduledMessageEntity) -> Unit,
    onDismiss: () -> Unit,
    thumbOf: (String) -> String? = { null },
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState()) {
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBottom)) {
            Text(
                stringResource(R.string.sched_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )
            Text(
                stringResource(R.string.sched_offline_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )
            if (!exactAllowed) ExactAlarmHint(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            LazyColumn(Modifier.padding(bottom = 16.dp)) {
                items(scheduled, key = { it.id }) { item ->
                    ScheduledRow(item, thumbOf, onSendNow = { onSendNow(item) }, onEdit = { onEdit(item) }, onDelete = { onDelete(item) })
                    HorizontalDivider(Modifier.padding(start = 24.dp), color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}

@Composable
private fun ScheduledRow(item: ScheduledMessageEntity, thumbOf: (String) -> String?, onSendNow: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val media = remember(item.media) { ScheduledMedia.decode(item.media) }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
            .padding(start = if (media != null) 16.dp else 24.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (media != null) {
            ScheduledMediaThumb(media, thumbOf(item.id))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.sched_at, scheduledLabel(item.sendAt)),
                style = MaterialTheme.typography.labelLarge,
                color = MeshTheme.chat.unreadBadge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            if (media == null) {
                FormattedText(formattedText(item.text), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            } else {
                Text(
                    scheduledMediaLabel(media),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                media.firstCaption?.let {
                    FormattedText(formattedText(it), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        IconButton(onClick = onSendNow) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.sched_send_now)) }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.sched_more)) }
            MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.sched_send_now)) }, onClick = { menu = false; onSendNow() })
                DropdownMenuItem(text = { Text(stringResource(R.string.sched_edit)) }, onClick = { menu = false; onEdit() })
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sched_delete), color = MaterialTheme.colorScheme.error) },
                    onClick = { menu = false; onDelete() },
                )
            }
        }
    }
}

/**
 * Text und Zeitpunkt einer geplanten Nachricht ändern. Wie beim Bearbeiten im Chat: Mit [enterToSend] („Enter zum
 * Senden“) speichert Enter – die Taste der Bildschirmtastatur und Enter einer Hardware-Tastatur (Umschalt+Enter bricht
 * um, Strg+Enter speichert immer; [rememberEnterKeyHandler]). Cursor am Textende, Emoticons werden zu Emojis
 * ([emoticons]: Einstellung „Emoticons in Emojis umwandeln“).
 */
@Composable
fun ScheduledEditDialog(
    item: ScheduledMessageEntity,
    enterToSend: Boolean,
    emoticons: Boolean,
    onSave: (String, Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val typing = remember(item.id) { EmoticonTyping(item.text) }
    typing.enabled = emoticons
    var at by remember { mutableLongStateOf(item.sendAt) }
    var picking by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    // Nur einmal speichern, auch wenn Enter gehalten oder doppelt gedrückt wird; leer gibt es nichts zu speichern.
    fun save() {
        if (saved || typing.text.isBlank()) return
        saved = true
        onSave(typing.finish(), at)
    }
    val enterKeys = rememberEnterKeyHandler(typing, enterToSend) { save() }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Schedule, null) },
        title = { Text(stringResource(R.string.sched_edit_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    state = typing.state,
                    inputTransformation = typing.inputTransformation,
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                    // Taste der Bildschirmtastatur wie im Chat: mit „Enter zum Senden“ speichern, sonst Zeilenumbruch.
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = if (enterToSend) ImeAction.Done else ImeAction.Default,
                    ),
                    onKeyboardAction = if (enterToSend) KeyboardActionHandler { save() } else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onPreviewKeyEvent(enterKeys),
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.sched_at, scheduledLabel(at)),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { picking = true }) { Text(stringResource(R.string.sched_change_time)) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { save() }, enabled = typing.text.isNotBlank()) { Text(stringResource(R.string.sched_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
    if (picking) {
        ScheduleTimePicker(
            initial = at,
            confirmLabel = stringResource(R.string.chat_ok),
            onPick = {
                at = it
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
}

/** Was geplant ist: „Foto“, „Video“, der Name einer Datei bzw. „2 Fotos, 1 Video“ – „Einmal ansehen“ dahinter. */
@Composable
fun scheduledMediaLabel(media: ScheduledMedia): String {
    val parts = media.parts
    if (parts.size == 1) {
        val p = parts[0]
        val kind = when (p.kind) {
            ScheduledMedia.IMAGE -> stringResource(R.string.vo_photo)
            ScheduledMedia.VIDEO -> stringResource(R.string.vo_video)
            else -> p.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_file)
        }
        return if (media.viewOnce) kind + " · " + stringResource(R.string.vo_label) else kind
    }
    val photos = media.count(ScheduledMedia.IMAGE)
    val videos = media.count(ScheduledMedia.VIDEO)
    val files = media.count(ScheduledMedia.FILE)
    return listOfNotNull(
        if (photos > 0) pluralStringResource(R.plurals.share_count_photos, photos, photos) else null,
        if (videos > 0) pluralStringResource(R.plurals.share_count_videos, videos, videos) else null,
        if (files > 0) pluralStringResource(R.plurals.share_count_files, files, files) else null,
    ).joinToString(", ")
}

/**
 * Vorschaubild des ersten Teils ([path]); ohne eins ein Symbol der Art. Mehrere Teile: ihre Zahl in der Ecke ([badge]; im
 * kleinen Vorschaubild über dem Eingabefeld nicht).
 */
@Composable
private fun ScheduledMediaThumb(media: ScheduledMedia, path: String?, size: Dp = 48.dp, badge: Boolean = true) {
    val image = rememberLocalImage(path, 160, exact = true)
    val first = media.parts.firstOrNull { it.visual } ?: media.parts.first()
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(size / 5))
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(image, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        } else {
            val icon = when (first.kind) {
                ScheduledMedia.IMAGE -> Icons.Outlined.Image
                ScheduledMedia.VIDEO -> Icons.Outlined.Videocam
                else -> fileIcon(first.mime.orEmpty())
            }
            Icon(icon, null, Modifier.size(size / 2), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        if (image != null && first.kind == ScheduledMedia.VIDEO && badge) {
            Icon(
                Icons.Filled.Videocam,
                null,
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(3.dp)
                    .size(14.dp),
            )
        }
        if (media.parts.size > 1 && badge) {
            Text(
                "${media.parts.size}",
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(2.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 4.dp),
            )
        }
    }
}

/**
 * Geplante Fotos, Videos bzw. Dateien bearbeiten: Bildunterschriften (je Teil, leer = keine) und Zeitpunkt. Ein einzelner
 * Teil mit einem Feld (Enter wie beim Bearbeiten einer geplanten Nachricht, [rememberEnterKeyHandler]), mehrere je mit
 * eigenem Feld, benannt nach Art und Nummer bzw. dem Dateinamen. „Einmal ansehen“ hat keine Bildunterschrift.
 */
@Composable
fun ScheduledMediaEditDialog(
    item: ScheduledMessageEntity,
    media: ScheduledMedia,
    thumbPath: String?,
    enterToSend: Boolean,
    emoticons: Boolean,
    onSave: (List<String?>, Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val fields = remember(item.id) { media.parts.map { EmoticonTyping(it.caption.orEmpty()) } }
    fields.forEach { it.enabled = emoticons }
    var at by remember { mutableLongStateOf(item.sendAt) }
    var picking by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    fun save() {
        if (saved) return
        saved = true
        onSave(if (media.viewOnce) emptyList() else fields.map { it.finish() }, at)
    }
    val single = media.parts.size == 1
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Schedule, null) },
        title = { Text(stringResource(R.string.sched_edit_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ScheduledMediaThumb(media, thumbPath, 56.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(scheduledMediaLabel(media), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                }
                Spacer(Modifier.height(12.dp))
                if (media.viewOnce) {
                    Text(stringResource(R.string.vo_caption_off), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    media.parts.forEachIndexed { index, _ ->
                        key(index) {
                            val typing = fields[index]
                            val enterKeys = rememberEnterKeyHandler(typing, enterToSend && single, needsText = false) { save() }
                            OutlinedTextField(
                                state = typing.state,
                                inputTransformation = typing.inputTransformation,
                                label = {
                                    Text(if (single) stringResource(R.string.chat_caption_hint) else stringResource(R.string.sched_media_caption_of, partName(media, index)))
                                },
                                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Sentences,
                                    imeAction = if (enterToSend && single) ImeAction.Done else ImeAction.Default,
                                ),
                                onKeyboardAction = if (enterToSend && single) KeyboardActionHandler { save() } else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                                    .onPreviewKeyEvent(enterKeys),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.sched_at, scheduledLabel(at)),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { picking = true }) { Text(stringResource(R.string.sched_change_time)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { save() }) { Text(stringResource(R.string.sched_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
    if (picking) {
        ScheduleTimePicker(
            initial = at,
            confirmLabel = stringResource(R.string.chat_ok),
            onPick = {
                at = it
                picking = false
            },
            onDismiss = { picking = false },
        )
    }
}

/** Name eines Teils für sein Feld: „Foto 2/3“, „Video 1/3“ bzw. der Dateiname. */
@Composable
private fun partName(media: ScheduledMedia, index: Int): String {
    val part = media.parts[index]
    val counter = stringResource(R.string.album_counter, index + 1, media.parts.size)
    return when (part.kind) {
        ScheduledMedia.IMAGE -> stringResource(R.string.vo_photo) + " " + counter
        ScheduledMedia.VIDEO -> stringResource(R.string.vo_video) + " " + counter
        else -> part.name?.takeIf { it.isNotBlank() } ?: (stringResource(R.string.chat_file) + " " + counter)
    }
}
