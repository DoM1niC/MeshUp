package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.ui.components.rememberSheetState
import eu.threedns.meshup.ui.components.navigationBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Cake
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.EventAvailable
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.cards.CalendarEvent
import eu.threedns.meshup.cards.CardFiles
import eu.threedns.meshup.cards.CardIntents
import eu.threedns.meshup.cards.CardReader
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.cards.ContactCard
import eu.threedns.meshup.cards.EventFormat
import eu.threedns.meshup.cards.ParsedCard
import eu.threedns.meshup.data.TextSource
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.files.MediaExport
import eu.threedns.meshup.ui.components.initialsOf
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.ShareContacts
import eu.threedns.meshup.ui.nav.ShareEvent
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** „Kontakt“ und „Termin“ im Anhänge-Blatt des Chats. */
class CardAttach(val contact: AttachOption, val event: AttachOption)

/** Einträge fürs Anhänge-Blatt: öffnen die Kontakt- bzw. Terminauswahl (ui.cards); Farben wie bei WhatsApp. */
@Composable
internal fun rememberCardAttach(conversationId: String, thread: String? = null): CardAttach {
    val nav = LocalNavigator.current
    val contact = stringResource(R.string.card_attach_contact)
    val event = stringResource(R.string.card_attach_event)
    return remember(conversationId, thread, nav, contact, event) {
        CardAttach(
            contact = AttachOption(contact, Icons.Filled.Person, Color(0xFF009DE2)) { nav.open(ShareContacts(conversationId, thread)) },
            event = AttachOption(event, Icons.Filled.Event, Color(0xFFE5486A)) { nav.open(ShareEvent(conversationId, thread)) },
        )
    }
}

/** Wo eine gezeigte Karte herkommt – zum Speichern und Teilen als Datei. */
sealed interface CardSource {
    val kind: Int

    /** Karten-Nachricht: vCard bzw. ICS liegt unter [path]; [text] = Namen bzw. Titel (für den Dateinamen). */
    data class Message(val path: String, override val kind: Int, val text: String?) : CardSource

    /** Empfangene oder eigene .vcf- bzw. .ics-Datei. */
    data class File(val fileId: String, override val kind: Int) : CardSource
}

/** Texte aus den Ressourcen des Bildschirms (richtige Sprache auch bei eigener App-Sprache). */
@Composable
internal fun rememberTexts(): TextSource {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) {
        val res = context.resources
        object : TextSource {
            override fun get(id: Int, vararg args: Any): String = res.getString(id, *args)
            override fun plural(id: Int, count: Int, vararg args: Any): String = res.getQuantityString(id, count, *args)
        }
    }
}

/** Datum und Uhrzeit von Terminen in Sprache und Zeitzone dieses Geräts, mit den Mustern von Android. */
@Composable
internal fun rememberEventFormat(): EventFormat {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) {
        EventFormat(locale, ZoneId.systemDefault(), skeleton = { s -> runCatching { DateFormat.getBestDateTimePattern(locale, s) }.getOrNull() })
    }
}

/**
 * Inhalt einer Karten-Nachricht in der Blase: Visitenkarte(n) bzw. Termin. Bis die Datei gelesen ist (meist sofort,
 * aus dem Cache), steht der Name bzw. Titel da; fehlt sie (etwa nach einem Backup ohne Karten), „nicht verfügbar“.
 */
@Composable
internal fun SharedCardContent(row: MessageRow, actions: BubbleActions, maxWidth: Dp) {
    val m = row.message
    val path = m.mediaPath
    val card by produceState(path?.let { CardReader.peekMessage(it) }, path) {
        if (value == null && path != null) value = CardReader.message(path, m.kind)
    }
    val c = card
    if (c != null && path != null) {
        CardBody(row, c, CardSource.Message(path, m.kind, m.text), actions, maxWidth)
    } else {
        CardPlaceholder(row, unavailable = path == null)
    }
}

/**
 * Eine .vcf- bzw. .ics-Datei (auch von älteren Versionen oder anderen Apps) als Karte – sobald sie vollständig da und
 * gelesen ist. false = (noch) keine Karte, dann zeigt die Blase die Datei wie gewohnt.
 */
@Composable
internal fun fileCard(row: MessageRow, file: FileStatus?, actions: BubbleActions, maxWidth: Dp): Boolean {
    if (file == null || !(file.complete || file.own) || !Cards.isCardFile(file.name, file.mime, file.size)) return false
    val transfers = LocalContainer.current.transfers
    val card by produceState(CardReader.peekFile(file.fileId), file.fileId) {
        if (value == null) value = CardReader.file(transfers, file.fileId, file.name, file.mime, file.size)
    }
    val c = card ?: return false
    // Mit Bildunterschrift steht die Uhrzeit dort.
    CardBody(row, c, CardSource.File(file.fileId, c.kind), actions, maxWidth, meta = row.message.text.isNullOrBlank())
    return true
}

@Composable
private fun CardPlaceholder(row: MessageRow, unavailable: Boolean) {
    val m = row.message
    val colors = MeshTheme.chat
    val texts = rememberTexts()
    Column(Modifier.widthIn(min = 220.dp).padding(start = 8.dp, end = 8.dp, top = 6.dp)) {
        Text(
            Cards.preview(m.kind, m.text, texts).orEmpty(),
            color = colors.onBubble,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (unavailable) Text(stringResource(R.string.card_unavailable), color = colors.metaIn, fontSize = 13.sp)
        if (LocalMetaInside.current) Box(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp), contentAlignment = Alignment.CenterEnd) { MessageMeta(row) }
    }
}

@Composable
private fun CardBody(row: MessageRow, card: ParsedCard, source: CardSource, actions: BubbleActions, maxWidth: Dp, meta: Boolean = true) {
    val context = LocalContext.current
    var details by remember { mutableStateOf(false) }
    var noCalendar by remember { mutableStateOf(false) }
    // Während der Auswahl markiert Antippen die Nachricht, statt etwas zu öffnen.
    val guarded = { action: () -> Unit -> if (actions.selecting) actions.onClick() else action() }
    val width = Modifier.widthIn(min = 240.dp, max = (maxWidth - 16.dp).coerceAtLeast(240.dp)).width(268.dp)
    val event = card.event
    when {
        card.kind == MessageKind.CONTACT && card.contacts.isNotEmpty() -> ContactBubble(
            row,
            card.contacts,
            meta = meta,
            modifier = width,
            onOpen = { guarded { details = true } },
            onAdd = { guarded { startCardIntent(context, CardIntents.insertContact(card.contacts.first())) } },
        )
        event != null -> EventBubble(
            row,
            event,
            meta = meta,
            modifier = width,
            onOpen = { guarded { details = true } },
            onAdd = { guarded { if (!addToCalendar(context, event)) noCalendar = true } },
        )
    }
    if (details) {
        when {
            card.kind == MessageKind.CONTACT -> ContactDetailsSheet(card.contacts, source) { details = false }
            event != null -> EventDetailsSheet(event, source) { details = false }
        }
    }
    if (noCalendar) NoCalendarDialog(source) { noCalendar = false }
}

/** „Zum Kalender hinzufügen“; false = keine Kalender-App. */
private fun addToCalendar(context: Context, event: CalendarEvent): Boolean = try {
    context.startActivity(CardIntents.insertEvent(event, ZoneId.systemDefault()))
    true
} catch (e: ActivityNotFoundException) {
    false
}

/** Ohne Kalender-App: anbieten, den Termin als .ics zu speichern (z. B. für eine Kalender-App, die später kommt). */
@Composable
private fun NoCalendarDialog(source: CardSource?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val container = LocalContainer.current
    val texts = rememberTexts()
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(stringResource(R.string.card_no_calendar_app)) },
        confirmButton = {
            if (source != null) {
                TextButton(onClick = {
                    onDismiss()
                    scope.launch { saveCard(context, container, source, texts) }
                }) { Text(stringResource(R.string.card_save)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** Andere App starten; gibt es keine, ein kurzer Hinweis. true = gestartet. */
private fun startCardIntent(context: Context, intent: Intent?): Boolean {
    if (intent == null) return false
    return try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, context.getString(R.string.card_no_app), Toast.LENGTH_SHORT).show()
        false
    } catch (e: SecurityException) {
        Toast.makeText(context, context.getString(R.string.card_no_app), Toast.LENGTH_SHORT).show()
        false
    }
}

// ---------------------------------------------------------------- Visitenkarte in der Blase

@Composable
private fun ContactBubble(row: MessageRow, contacts: List<ContactCard>, meta: Boolean, modifier: Modifier, onOpen: () -> Unit, onAdd: () -> Unit) {
    val colors = MeshTheme.chat
    val texts = rememberTexts()
    val single = contacts.size == 1
    val first = contacts.first()
    Column(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (single) {
                CardAvatar(first.photo, first.formattedName, 48.dp)
            } else {
                StackedAvatars(contacts.take(3), 40.dp, ring = if (row.message.outgoing) colors.bubbleOut else colors.bubbleIn)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (single) first.formattedName else Cards.label(MessageKind.CONTACT, Cards.contactSummary(contacts), texts).orEmpty(),
                    color = colors.onBubble,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (single) {
                    listOfNotNull(first.company, first.title).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                        Text(it, color = colors.metaIn, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    first.primary?.let { Text(it, color = colors.onBubble, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    if (first.moreCount > 0) {
                        Text(pluralStringResource(R.plurals.card_more_fields, first.moreCount, first.moreCount), color = colors.metaIn, fontSize = 12.5.sp)
                    }
                } else {
                    Text(
                        contacts.drop(1).joinToString(", ") { it.formattedName },
                        color = colors.metaIn,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        CardMeta(row, meta)
        // Wie bei WhatsApp: eingehend „Zu Kontakten hinzufügen“, mehrere „Alle ansehen“.
        val button = when {
            !single -> stringResource(R.string.card_view_all) to onOpen
            !row.message.outgoing -> stringResource(R.string.card_add_contact) to onAdd
            else -> null
        }
        if (button != null) CardButton(button.first, button.second)
    }
}

@Composable
private fun CardButton(label: String, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    HorizontalDivider(color = colors.metaIn.copy(alpha = 0.22f))
    Text(
        label,
        color = colors.tickRead,
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 6.dp, bottomEnd = 6.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 8.dp),
    )
}

/** Längste Seite, mit der ein Kontaktfoto dekodiert wird (px). */
private const val CARD_PHOTO_SIDE = 512

/** Rundes Kontaktfoto aus der vCard – ohne Foto Initialen auf einer festen Farbe je Name (wie bei den Kontakten). */
@Composable
internal fun CardAvatar(photo: ByteArray?, name: String, size: Dp, modifier: Modifier = Modifier) {
    val image by produceState<ImageBitmap?>(null, photo) {
        value = photo?.let { bytes ->
            // Verkleinert: Ein paar KB PNG können dekodiert über 100 MB groß sein – beim Zeichnen stürzte die App ab.
            withContext(Dispatchers.IO) { runCatching { OrientedImages.decode(bytes, CARD_PHOTO_SIDE)?.asImageBitmap() }.getOrNull() }
        }
    }
    val colors = MeshTheme.chat
    val initials = initialsOf(name)
    val palette = colors.initials[Math.floorMod(name.hashCode(), colors.initials.size)]
    val current = image
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(if (current == null && initials != null) palette.first else colors.avatarPlaceholder),
        contentAlignment = Alignment.Center,
    ) {
        when {
            current != null -> Image(current, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
            initials != null -> Text(
                initials,
                color = palette.second,
                fontSize = with(LocalDensity.current) { (size * if (initials.length > 1) 0.36f else 0.42f).toSp() },
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            else -> Icon(Icons.Filled.Person, null, tint = colors.onAvatarPlaceholder, modifier = Modifier.size(size * 0.62f))
        }
    }
}

/** Mehrere Kontakte: Fotos bzw. Initialen überlappend, wie bei WhatsApp; [ring] = Farbe der Blase. */
@Composable
private fun StackedAvatars(contacts: List<ContactCard>, size: Dp, ring: Color) {
    val step = size * 0.45f
    Box(Modifier.width(size + step * (contacts.size - 1)).height(size)) {
        contacts.forEachIndexed { i, c ->
            CardAvatar(
                c.photo,
                c.formattedName,
                size,
                Modifier
                    .offset(x = step * i)
                    .border(2.dp, ring, CircleShape),
            )
        }
    }
}

// ---------------------------------------------------------------- Termin in der Blase

private val CalendarRed = Color(0xFFE5484D)

@Composable
private fun EventBubble(row: MessageRow, event: CalendarEvent, meta: Boolean, modifier: Modifier, onOpen: () -> Unit, onAdd: () -> Unit) {
    val colors = MeshTheme.chat
    val texts = rememberTexts()
    val format = rememberEventFormat()
    Column(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 4.dp),
        ) {
            CalendarTile(format.tile(event), 54.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    event.title.ifBlank { stringResource(R.string.card_event_untitled) },
                    color = colors.onBubble,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    format.whenText(event) + if (event.allDay) " · " + stringResource(R.string.card_all_day) else "",
                    color = colors.onBubble,
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                )
                format.zoneHint(event)?.let { (times, place) ->
                    SmallLine(Icons.Filled.Public, stringResource(R.string.card_event_zone_hint, times, place))
                }
                event.location?.let { SmallLine(Icons.Filled.Place, it) }
                event.rrule?.let { SmallLine(Icons.Filled.Repeat, Cards.repeatText(it, texts, format)) }
                event.description?.let {
                    Text(it, color = colors.metaIn, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        CardMeta(row, meta)
        CardButton(stringResource(R.string.card_add_calendar), onAdd)
    }
}

/** Uhrzeit und Häkchen unten rechts in der Karte (über dem Knopf). */
@Composable
internal fun CardMeta(row: MessageRow, show: Boolean) {
    if (show && LocalMetaInside.current) {
        Box(Modifier.fillMaxWidth().padding(end = 6.dp, bottom = 3.dp), contentAlignment = Alignment.CenterEnd) { MessageMeta(row) }
    } else {
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun SmallLine(icon: ImageVector, text: String) {
    val colors = MeshTheme.chat
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = colors.metaIn, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, color = colors.metaIn, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Kalenderblatt: Monat im roten Kopf, groß der Tag, darunter der Wochentag. */
@Composable
internal fun CalendarTile(tile: EventFormat.Tile, width: Dp) {
    val colors = MeshTheme.chat
    Column(
        Modifier
            .width(width)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, colors.metaIn.copy(alpha = 0.25f), RoundedCornerShape(10.dp)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            tile.month,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier
                .fillMaxWidth()
                .background(CalendarRed)
                .padding(vertical = 2.dp),
        )
        Text(tile.day, color = MaterialTheme.colorScheme.onSurface, fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
        Text(tile.weekday, color = colors.metaIn, fontSize = 11.sp, lineHeight = 13.sp, modifier = Modifier.padding(bottom = 4.dp), maxLines = 1)
    }
}

// ---------------------------------------------------------------- Details

/** Speichert die Karte als .vcf bzw. .ics in „Download/MeshUp“ und meldet, wohin. */
private suspend fun saveCard(context: Context, container: eu.threedns.meshup.AppContainer, source: CardSource, texts: TextSource) {
    val folder = when (source) {
        is CardSource.Message -> withContext(Dispatchers.IO) {
            val name = CardFiles.exportName(source.kind, source.text, texts)
            container.mediaExport.save(name, CardFiles.mime(source.kind)) { out -> File(source.path).inputStream().use { it.copyTo(out) } }
        }
        is CardSource.File -> container.transfers.saveToDevice(source.fileId)
    }
    Toast.makeText(context, MediaExport.savedMessage(folder), Toast.LENGTH_LONG).show()
}

@Composable
private fun ContactDetailsSheet(contacts: List<ContactCard>, source: CardSource, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val container = LocalContainer.current
    val texts = rememberTexts()
    val scope = rememberCoroutineScope()
    // Inhaltsfarbe ausdrücklich: Im Farbschema der App gleicht surfaceContainer surfaceVariant (sonst grauer Text).
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState(), containerColor = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        LazyColumn(Modifier.windowInsetsPadding(WindowInsets.navigationBottom)) {
            if (contacts.size > 1) {
                item {
                    Text(
                        pluralStringResource(R.plurals.card_contacts_count, contacts.size, contacts.size),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                }
            }
            itemsIndexed(contacts) { i, c ->
                if (i > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                ContactDetails(c, texts, onChat = onDismiss)
            }
            item {
                TextButton(
                    onClick = { scope.launch { saveCard(context, container, source, texts) } },
                    modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 8.dp),
                ) {
                    Icon(Icons.Filled.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.card_save_vcf))
                }
            }
        }
    }
}

@Composable
private fun ContactDetails(c: ContactCard, texts: TextSource, onChat: () -> Unit) {
    val context = LocalContext.current
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val copied = stringResource(R.string.card_copied)
    // Bei MeshUp? Nur mit eingeschaltetem Abgleich, über Prüfsummen beim Verzeichnis der Nodes (discovery.Discovery).
    val match by produceState<eu.threedns.meshup.discovery.DirectoryMatch?>(null, c) {
        value = runCatching {
            container.discovery.lookup(eu.threedns.meshup.discovery.AddressEntry(c.formattedName, c.phones.map { it.value }, c.emails.map { it.value }))
        }.getOrNull()
    }
    fun copy(value: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(c.formattedName, value)))
            Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
        }
    }
    Column {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CardAvatar(c.photo, c.formattedName, 56.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(c.formattedName, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                listOfNotNull(c.title, c.company).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        c.phones.forEach { f ->
            FieldRow(Icons.Filled.Call, f.value, Cards.phoneLabel(f, texts), onClick = { startCardIntent(context, CardIntents.dial(f.value)) }, onLongClick = { copy(f.value) }) {
                IconButton(onClick = { startCardIntent(context, CardIntents.sms(f.value)) }) {
                    Icon(Icons.AutoMirrored.Filled.Message, stringResource(R.string.card_sms), tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onClick = { startCardIntent(context, CardIntents.dial(f.value)) }) {
                    Icon(Icons.Filled.Call, stringResource(R.string.card_call), tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        c.emails.forEach { f ->
            FieldRow(Icons.Filled.Email, f.value, Cards.emailLabel(f, texts), onClick = { startCardIntent(context, CardIntents.email(f.value)) }, onLongClick = { copy(f.value) })
        }
        c.addresses.forEach { a ->
            FieldRow(Icons.Filled.Place, a.lines().joinToString("\n"), Cards.addressLabel(a, texts), onClick = { startCardIntent(context, CardIntents.map(a)) }, onLongClick = { copy(a.oneLine()) })
        }
        c.urls.forEach { f ->
            FieldRow(Icons.Filled.Link, f.value, Cards.urlLabel(f, texts), onClick = { startCardIntent(context, CardIntents.web(f.value)) }, onLongClick = { copy(f.value) })
        }
        c.company?.takeIf { c.title == null && c.phones.isEmpty() && c.emails.isEmpty() }?.let { company ->
            FieldRow(Icons.Outlined.Business, company, stringResource(R.string.card_field_company), onClick = null, onLongClick = { copy(company) })
        }
        c.birthday?.let { b ->
            FieldRow(Icons.Filled.Cake, birthdayText(b), stringResource(R.string.card_field_birthday), onClick = null, onLongClick = null)
        }
        c.note?.let { n ->
            FieldRow(Icons.AutoMirrored.Filled.Notes, n, stringResource(R.string.card_field_note), onClick = null, onLongClick = { copy(n) })
        }
        androidx.compose.foundation.layout.FlowRow(
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FilledTonalButton(onClick = { startCardIntent(context, CardIntents.insertContact(c)) }) {
                Icon(Icons.Filled.PersonAdd, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.card_add_contact))
            }
            match?.let { found ->
                OutlinedButton(onClick = {
                    scope.launch {
                        // Schon Kontakt: einfach schreiben; sonst wie ein Vorschlag aus dem Adressbuch (Kontaktanfrage).
                        val saved = container.repository.getContact(found.key)?.saved == true
                        val chat = if (saved) container.repository.startChat(found.key) else container.discovery.sendRequest(found.copy(name = c.formattedName))
                        onChat()
                        nav.openChat(chat)
                    }
                }) { Text(stringResource(R.string.card_write_meshup)) }
            }
        }
    }
}

/** „1990-01-31“ → „31. Januar 1990“, ohne Jahr „--01-31“ → „31. Januar“. */
@Composable
internal fun birthdayText(raw: String): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(raw, locale) {
        runCatching {
            if (raw.startsWith("--")) {
                val md = MonthDay.parse(raw)
                val pattern = runCatching { DateFormat.getBestDateTimePattern(locale, "MMMMd") }.getOrNull() ?: "d MMMM"
                DateTimeFormatter.ofPattern(pattern, locale).format(md)
            } else {
                DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(LocalDate.parse(raw))
            }
        }.getOrDefault(raw)
    }
}

@Composable
private fun FieldRow(
    icon: ImageVector,
    value: String,
    label: String?,
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            .combinedClickable(enabled = onClick != null || onLongClick != null, onClick = { onClick?.invoke() }, onLongClick = onLongClick)
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f)) {
            Text(value, style = MaterialTheme.typography.bodyLarge)
            label?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        trailing()
    }
}

/**
 * Details eines Termins: alles, was drinsteht, dazu „Zum Kalender hinzufügen“ und „Als .ics speichern“. Ohne
 * Kalender-App bietet die App an, die Datei zu speichern.
 */
@Composable
internal fun EventDetailsSheet(event: CalendarEvent, source: CardSource?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val container = LocalContainer.current
    val texts = rememberTexts()
    val format = rememberEventFormat()
    val scope = rememberCoroutineScope()
    var noCalendar by remember { mutableStateOf(false) }
    fun add() {
        if (!addToCalendar(context, event)) noCalendar = true
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState(), containerColor = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.navigationBottom)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CalendarTile(format.tile(event), 64.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(event.title.ifBlank { stringResource(R.string.card_event_untitled) }, style = MaterialTheme.typography.titleLarge)
                    Text(
                        format.whenText(event, long = true, withYear = true) + if (event.allDay) " · " + stringResource(R.string.card_all_day) else "",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            format.zoneHint(event)?.let { (times, place) -> DetailLine(Icons.Filled.Public, stringResource(R.string.card_event_zone_hint, times, place)) }
            event.location?.let { place -> DetailLine(Icons.Filled.Place, place) { startCardIntent(context, CardIntents.map(place)) } }
            event.rrule?.let { DetailLine(Icons.Filled.Repeat, Cards.repeatText(it, texts, format)) }
            event.url?.let { url -> DetailLine(Icons.Filled.Link, url) { startCardIntent(context, CardIntents.web(url)) } }
            event.description?.let { d ->
                Spacer(Modifier.height(8.dp))
                SelectionContainer { Text(d, style = MaterialTheme.typography.bodyMedium) }
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = { add() }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.EventAvailable, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.card_add_calendar))
            }
            if (source != null) {
                OutlinedButton(onClick = { scope.launch { saveCard(context, container, source, texts) } }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.card_save_ics))
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    if (noCalendar) NoCalendarDialog(source) { noCalendar = false }
}

@Composable
private fun DetailLine(icon: ImageVector, text: String, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = if (onClick != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
    }
}
