package eu.threedns.meshup.ui.cards

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.Cake
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import eu.threedns.meshup.R
import eu.threedns.meshup.cards.CardAccess
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.cards.ContactCard
import eu.threedns.meshup.cards.DeviceContact
import eu.threedns.meshup.cards.DeviceContacts
import eu.threedns.meshup.ui.chat.CardAvatar
import eu.threedns.meshup.ui.chat.birthdayText
import eu.threedns.meshup.ui.chat.rememberTexts
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer

/**
 * „Kontakt senden“ wie bei WhatsApp: Kontakte aus dem Adressbuch suchen und auswählen (mehrere), dann in der Vorschau
 * einzelne Felder abwählen (Nummern, E-Mail, Adresse, Foto …) und als Visitenkarte senden.
 *
 * Nach dem Adressbuch fragt MeshUp erst hier, also beim Antippen von „Kontakt“. Abgelehnt gibt es den Weg in die
 * App-Einstellungen – und den System-Kontaktwähler für einen einzelnen Kontakt (Name und eine Nummer), der ohne
 * dauerhafte Erlaubnis auskommt.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShareContactsScreen(conversationId: String, thread: String? = null) {
    val context = LocalContext.current
    // Texte über LocalResources: folgt Änderungen der Konfiguration (Sprache), anders als context.getString.
    val resources = androidx.compose.ui.platform.LocalResources.current
    val activity = LocalActivity.current
    val nav = LocalNavigator.current
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val access = remember { CardAccess(context) }
    fun isBlocked() = !DeviceContacts.canRead(context) && access.contactsAsked && activity != null &&
        !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_CONTACTS)
    var permitted by remember { mutableStateOf(DeviceContacts.canRead(context)) }
    var blocked by remember { mutableStateOf(isBlocked()) }
    var contacts by remember { mutableStateOf<List<DeviceContact>?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(listOf<Long>()) }
    // Nach „Weiter“: die geladenen Kontakte für die Vorschau.
    var preview by remember { mutableStateOf<List<ContactCard>?>(null) }
    var loading by remember { mutableStateOf(false) }
    val maxText = stringResource(R.string.card_contacts_max, Cards.MAX_CONTACTS)
    val failedText = stringResource(R.string.card_contacts_read_failed)

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permitted = granted
        blocked = isBlocked()
    }
    fun ask() {
        if (blocked) {
            openAppSettings(context)
        } else {
            access.contactsAsked = true
            permission.launch(Manifest.permission.READ_CONTACTS)
        }
    }
    // Ohne Erlaubnis: ein einzelner Kontakt über die Kontakte-App.
    val picker = rememberLauncherForActivityResult(PickPhoneNumber()) { uri ->
        if (uri != null) {
            scope.launch {
                val card = DeviceContacts.picked(context, uri)
                if (card != null) preview = listOf(card) else Toast.makeText(context, failedText, Toast.LENGTH_SHORT).show()
            }
        }
    }
    // Gefragt wird gleich beim Öffnen – der Nutzer hat eben „Kontakt“ angetippt.
    LaunchedEffect(Unit) { if (!permitted && !blocked) ask() }
    // Zurück aus den Einstellungen: Erlaubnis neu prüfen.
    LifecycleResumeEffect(Unit) {
        permitted = DeviceContacts.canRead(context)
        blocked = isBlocked()
        onPauseOrDispose { }
    }
    LaunchedEffect(permitted) { if (permitted && contacts == null) contacts = DeviceContacts.list(context) }

    BackHandler(enabled = preview != null) { preview = null }
    preview?.let { cards ->
        ContactsPreview(
            cards = cards,
            onBack = { preview = null },
            onSend = { chosen ->
                val prepared = Cards.prepareContacts(chosen)
                if (prepared == null) {
                    Toast.makeText(context, resources.getString(R.string.card_too_large), Toast.LENGTH_LONG).show()
                } else {
                    // Im App-Bereich: Das Senden läuft weiter, auch wenn der Bildschirm schon zu ist.
                    container.appScope.launch {
                        val id = container.repository.sendCard(conversationId, prepared, thread = thread)
                        if (id == null) withContext(Dispatchers.Main) { Toast.makeText(context, resources.getString(R.string.card_send_failed), Toast.LENGTH_SHORT).show() }
                    }
                    nav.back()
                }
            },
        )
        return
    }

    val all = contacts.orEmpty()
    val shown = remember(all, query) { filterContacts(all, query) }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.card_back)) } },
                title = {
                    Column {
                        Text(stringResource(R.string.card_contacts_title))
                        if (selected.isNotEmpty()) {
                            Text(
                                pluralStringResource(R.plurals.card_contacts_selected, selected.size, selected.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (selected.isNotEmpty() && !loading) {
                FloatingActionButton(
                    onClick = {
                        loading = true
                        scope.launch {
                            val cards = selected.mapNotNull { DeviceContacts.load(context, it) }
                            loading = false
                            if (cards.isEmpty()) Toast.makeText(context, failedText, Toast.LENGTH_SHORT).show() else preview = cards
                        }
                    },
                    containerColor = MeshTheme.chat.fab,
                    contentColor = MeshTheme.chat.onFab,
                ) { Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.card_next)) }
            }
        },
    ) { padding ->
        when {
            !permitted -> CardPermissionHint(
                icon = Icons.Filled.Contacts,
                title = stringResource(R.string.card_contacts_permission_title),
                text = stringResource(if (blocked) R.string.card_contacts_blocked_text else R.string.card_contacts_permission_text),
                button = stringResource(if (blocked) R.string.card_open_settings else R.string.card_allow),
                onButton = ::ask,
                modifier = Modifier.padding(padding),
            ) {
                OutlinedButton(onClick = { runCatching { picker.launch(Unit) }.onFailure { Toast.makeText(context, resources.getString(R.string.card_no_app), Toast.LENGTH_SHORT).show() } }) {
                    Text(stringResource(R.string.card_contacts_system_picker))
                }
                Text(
                    stringResource(R.string.card_contacts_system_picker_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            contacts == null || loading -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
            else -> LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                item { SearchField(query, stringResource(R.string.card_contacts_search)) { query = it } }
                if (selected.isNotEmpty()) {
                    item {
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(selected, key = { it }) { id ->
                                val c = all.firstOrNull { it.id == id }
                                SelectedChip(c?.name.orEmpty(), c?.photoUri) { selected = selected - id }
                            }
                        }
                    }
                }
                if (shown.isEmpty()) {
                    item {
                        Text(
                            stringResource(if (all.isEmpty()) R.string.card_contacts_empty else R.string.card_no_match),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                items(shown, key = { it.id }) { c ->
                    val checked = c.id in selected
                    ContactPickRow(c, checked) {
                        selected = when {
                            checked -> selected - c.id
                            selected.size >= Cards.MAX_CONTACTS -> {
                                Toast.makeText(context, maxText, Toast.LENGTH_SHORT).show()
                                selected
                            }
                            else -> selected + c.id
                        }
                    }
                }
            }
        }
    }
}

/** Suche ohne Rücksicht auf Groß-/Kleinschreibung und Akzente; Nummern auch ohne Leerzeichen und Striche. */
private fun filterContacts(all: List<DeviceContact>, query: String): List<DeviceContact> {
    val q = fold(query.trim())
    if (q.isEmpty()) return all
    val digits = query.filter { it.isDigit() }
    return all.filter { c ->
        fold(c.search).contains(q) || (digits.length >= 3 && c.search.lines().any { line -> line.filter { it.isDigit() }.contains(digits) })
    }
}

private fun fold(s: String): String =
    Normalizer.normalize(s.lowercase().replace("ß", "ss"), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

private fun openAppSettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())) }
}

/** System-Kontaktwähler für eine Telefonnummer: liefert Lesezugriff nur auf diesen Eintrag – ohne READ_CONTACTS. */
private class PickPhoneNumber : ActivityResultContract<Unit, Uri?>() {
    override fun createIntent(context: Context, input: Unit): Intent = Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
}

/** Hinweis, solange die Erlaubnis fehlt: wozu, und der Knopf zum Erlauben bzw. in die Einstellungen. */
@Composable
internal fun CardPermissionHint(
    icon: ImageVector,
    title: String,
    text: String,
    button: String,
    onButton: () -> Unit,
    modifier: Modifier = Modifier,
    extra: @Composable () -> Unit = {},
) {
    Column(
        modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Box(
            Modifier
                .size(72.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(36.dp)) }
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        FilledTonalButton(onClick = onButton) { Text(button) }
        Spacer(Modifier.height(8.dp))
        extra()
    }
}

@Composable
internal fun SearchField(value: String, hint: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = {
            if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Filled.Close, stringResource(R.string.card_clear_search)) }
        },
        shape = RoundedCornerShape(28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun ContactPickRow(c: DeviceContact, checked: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            DeviceAvatar(c.photoUri, c.name, 48.dp)
            if (checked) {
                Icon(
                    Icons.Filled.CheckCircle,
                    null,
                    tint = MeshTheme.chat.online,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(20.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape),
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            c.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Checkbox(checked = checked, onCheckedChange = { onClick() })
    }
}

@Composable
private fun SelectedChip(name: String, photoUri: String?, onRemove: () -> Unit) {
    val description = stringResource(R.string.card_remove_selection, name)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(64.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClickLabel = description, onClick = onRemove),
    ) {
        Box {
            DeviceAvatar(photoUri, name, 52.dp)
            Icon(
                Icons.Filled.Close,
                description,
                tint = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(18.dp)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
                    .padding(2.dp),
            )
        }
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
    }
}

/** Vorschaubilder aus dem Adressbuch (content://…), mit kleinem Cache. */
private object DeviceThumbnails {
    val cache = LruCache<String, ImageBitmap>(200)
}

@Composable
private fun DeviceAvatar(uri: String?, name: String, size: Dp) {
    val context = LocalContext.current
    val image by produceState(uri?.let { DeviceThumbnails.cache.get(it) }, uri) {
        if (value == null && uri != null) {
            value = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openInputStream(uri.toUri())?.use { BitmapFactory.decodeStream(it) }?.asImageBitmap() }.getOrNull()
            }?.also { DeviceThumbnails.cache.put(uri, it) }
        }
    }
    val current = image
    if (current != null) {
        Image(current, null, contentScale = ContentScale.Crop, modifier = Modifier.size(size).clip(CircleShape))
    } else {
        CardAvatar(null, name, size)
    }
}

// ---------------------------------------------------------------- Vorschau

/** Was in der Vorschau abwählbar ist; Schlüssel z. B. „p0“ (erste Nummer), „photo“, „org“. */
private fun ContactCard.filtered(off: Set<String>): ContactCard = copy(
    phones = phones.filterIndexed { i, _ -> "p$i" !in off },
    emails = emails.filterIndexed { i, _ -> "e$i" !in off },
    addresses = addresses.filterIndexed { i, _ -> "a$i" !in off },
    urls = urls.filterIndexed { i, _ -> "u$i" !in off },
    organization = organization.takeIf { "org" !in off },
    department = department.takeIf { "org" !in off },
    title = title.takeIf { "org" !in off },
    birthday = birthday.takeIf { "bday" !in off },
    photo = photo.takeIf { "photo" !in off },
)

@Composable
private fun ContactsPreview(cards: List<ContactCard>, onBack: () -> Unit, onSend: (List<ContactCard>) -> Unit) {
    val texts = rememberTexts()
    // Abgewählte Felder je Kontakt.
    var off by remember(cards) { mutableStateOf(List(cards.size) { emptySet<String>() }) }
    fun toggle(index: Int, key: String) {
        off = off.mapIndexed { i, set -> if (i == index) (if (key in set) set - key else set + key) else set }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.card_back)) } },
                title = { Text(pluralStringResource(R.plurals.card_preview_title, cards.size)) },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { onSend(cards.mapIndexed { i, c -> c.filtered(off[i]) }) },
                containerColor = MeshTheme.chat.fab,
                contentColor = MeshTheme.chat.onFab,
            ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.card_send)) }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            item {
                Text(
                    stringResource(R.string.card_preview_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            cards.forEachIndexed { index, c ->
                item(key = "c$index") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                CardAvatar(c.photo.takeIf { "photo" !in off[index] }, c.formattedName, 48.dp)
                                Spacer(Modifier.width(14.dp))
                                Text(c.formattedName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            }
                            val set = off[index]
                            if (c.photo != null) FieldToggle(Icons.Filled.Photo, stringResource(R.string.card_field_photo), null, "photo" !in set) { toggle(index, "photo") }
                            c.phones.forEachIndexed { i, f -> FieldToggle(Icons.Filled.Call, f.value, Cards.phoneLabel(f, texts), "p$i" !in set) { toggle(index, "p$i") } }
                            c.emails.forEachIndexed { i, f -> FieldToggle(Icons.Filled.Email, f.value, Cards.emailLabel(f, texts), "e$i" !in set) { toggle(index, "e$i") } }
                            c.addresses.forEachIndexed { i, a -> FieldToggle(Icons.Filled.Place, a.oneLine(), Cards.addressLabel(a, texts), "a$i" !in set) { toggle(index, "a$i") } }
                            listOfNotNull(c.company, c.title).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                                FieldToggle(Icons.Filled.Business, it, stringResource(R.string.card_field_company), "org" !in set) { toggle(index, "org") }
                            }
                            c.urls.forEachIndexed { i, f -> FieldToggle(Icons.Filled.Link, f.value, Cards.urlLabel(f, texts), "u$i" !in set) { toggle(index, "u$i") } }
                            c.birthday?.let { FieldToggle(Icons.Filled.Cake, birthdayText(it), stringResource(R.string.card_field_birthday), "bday" !in set) { toggle(index, "bday") } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FieldToggle(icon: ImageVector, value: String, label: String?, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(value, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            label?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}
