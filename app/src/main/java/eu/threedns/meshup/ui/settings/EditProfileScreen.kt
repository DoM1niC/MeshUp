package eu.threedns.meshup.ui.settings

import android.content.ClipData
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.ImageEdit
import eu.threedns.meshup.ui.components.CropShape
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsItem
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.limitTo
import eu.threedns.meshup.ui.components.prefilled
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.contacts.formatShortId
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.EditProfile
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * Gewähltes Profilbild bzw. Banner, das einen Neuaufbau der Activity übersteht: Ein Bild lässt sich nicht im gespeicherten
 * Zustand halten – es liegt als Datei im Cache, gemerkt wird nur ihr Pfad (bzw. „entfernen“).
 */
private class SavedImageEdit(
    private val state: androidx.compose.runtime.MutableState<ImageEdit>,
    private val saved: androidx.compose.runtime.MutableState<String?>,
    private val file: java.io.File,
    private val scope: kotlinx.coroutines.CoroutineScope,
) {
    operator fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): ImageEdit = state.value

    operator fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: ImageEdit) {
        state.value = value
        when (value) {
            ImageEdit.Keep -> saved.value = null
            ImageEdit.Remove -> saved.value = REMOVE
            is ImageEdit.Set -> {
                saved.value = null
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val written = runCatching {
                        file.parentFile?.mkdirs()
                        file.outputStream().use { value.bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                    }.getOrDefault(false)
                    // Inzwischen anders entschieden: Das gilt.
                    if (written && state.value === value) saved.value = file.path
                }
            }
        }
    }

    companion object {
        const val REMOVE = "remove"
    }
}

@Composable
private fun rememberSavedImageEdit(slot: String): SavedImageEdit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { mutableStateOf<ImageEdit>(ImageEdit.Keep) }
    val saved = rememberSaveable { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val kept = saved.value ?: return@LaunchedEffect
        if (state.value != ImageEdit.Keep) return@LaunchedEffect
        if (kept == SavedImageEdit.REMOVE) {
            state.value = ImageEdit.Remove
        } else {
            val bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { android.graphics.BitmapFactory.decodeFile(kept) }.getOrNull() }
            if (bitmap != null && state.value == ImageEdit.Keep) state.value = ImageEdit.Set(bitmap) else if (bitmap == null) saved.value = null
        }
    }
    return remember { SavedImageEdit(state, saved, java.io.File(context.cacheDir, "profile-edit/$slot.png"), scope) }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EditProfileScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    // Cursor jeweils am Ende des bisherigen Texts, nicht davor.
    // Eingaben überstehen einen Neuaufbau der Activity (hell/dunkel, Sprache, Bildauswahl bei knappem Speicher).
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(prefilled(profile.name)) }
    var about by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(prefilled(profile.about)) }
    var avatar by rememberSavedImageEdit("avatar")
    var banner by rememberSavedImageEdit("banner")
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboard.current
    val shortIdLabel = stringResource(R.string.settings_short_id)
    val picker = rememberImagePicker { shape, bitmap ->
        if (shape == CropShape.AVATAR) avatar = ImageEdit.Set(bitmap) else banner = ImageEdit.Set(bitmap)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.settings_profile)) },
                actions = {
                    if (saving) {
                        LoadingIndicator(Modifier.padding(horizontal = 8.dp))
                    } else {
                        TextButton(enabled = name.text.isNotBlank(), onClick = {
                            saving = true
                            scope.launch {
                                // Bilder schreiben kann scheitern (Speicher voll): Hinweis statt Absturz, die Eingaben bleiben.
                                val saved = try {
                                    container.repository.updateProfile(name.text, about.text, avatar, banner)
                                    true
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    android.util.Log.w("EditProfile", "Profil nicht gespeichert", e)
                                    false
                                }
                                if (saved) {
                                    // Inzwischen selbst zurückgegangen (die Seite fährt noch hinaus): nicht noch eine Seite schließen.
                                    if (nav.backStack.lastOrNull() == EditProfile) nav.back()
                                } else {
                                    saving = false
                                    snackbar.showSnackbar(Strings.get(R.string.chat_save_failed))
                                }
                            }
                        }) { Text(stringResource(R.string.settings_save)) }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val header: @Composable () -> Unit = {
            EditableProfileHeader(
                avatarPath = profile.avatarPath,
                bannerPath = profile.bannerPath,
                avatarEdit = avatar,
                bannerEdit = banner,
                onPick = picker.pick,
                onRemove = { if (it == CropShape.AVATAR) avatar = ImageEdit.Remove else banner = ImageEdit.Remove },
            )
        }
        // Name und Info als Felder auf den Flächen einer Gruppe (wie die Einstellungen), darunter Kurz-ID und QR-Code.
        val fields: @Composable () -> Unit = {
            Column(Modifier.padding(bottom = 24.dp)) {
                SettingsGroup(footer = stringResource(R.string.settings_profile_info)) {
                    SettingsItem(padded = false) {
                        ProfileField(
                            value = name,
                            original = profile.name,
                            onValueChange = { name = it.limitTo(ChatRepository.MAX_NAME) },
                            icon = Icons.Outlined.Person,
                            label = stringResource(R.string.settings_profile_name),
                            supporting = stringResource(R.string.settings_profile_name_info),
                            singleLine = true,
                        )
                    }
                    SettingsItem(padded = false) {
                        ProfileField(
                            value = about,
                            original = profile.about,
                            onValueChange = { about = it.limitTo(ChatRepository.MAX_ABOUT) },
                            icon = Icons.Outlined.Info,
                            label = stringResource(R.string.settings_profile_about),
                            placeholder = stringResource(R.string.settings_profile_about_placeholder),
                            supporting = "${about.text.length}/${ChatRepository.MAX_ABOUT}",
                            singleLine = false,
                        )
                    }
                }
                SettingsGroup {
                    val shortId = formatShortId(container.myShortId)
                    SettingsRow(
                        stringResource(R.string.settings_your_short_id),
                        shortId,
                        Icons.Outlined.Key,
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(shortIdLabel, shortId)))
                                snackbar.showSnackbar(Strings.get(R.string.settings_copied, shortIdLabel))
                            }
                        },
                    )
                    SettingsRow(
                        stringResource(R.string.settings_my_qr_code),
                        stringResource(R.string.settings_my_qr_code_summary),
                        Icons.Outlined.QrCode2,
                        onClick = { nav.open(AddContact(scan = false)) },
                    )
                }
            }
        }
        if (rememberWindowShape().twoPane) {
            // Querformat zweigeteilt wie die Profile: links Banner und Bild, rechts die Felder (beide scrollbar).
            Row(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .imePadding(),
            ) {
                Box(Modifier.weight(0.42f).fillMaxHeight().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) { header() }
                Box(Modifier.weight(0.58f).fillMaxHeight().verticalScroll(rememberScrollState())) { fields() }
            }
        } else {
            Column(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
            ) {
                header()
                fields()
            }
        }
    }
}

/**
 * Eingabefeld auf der Fläche einer Gruppe: ohne eigenen Rahmen und Hintergrund, beim Bearbeiten unten eine Linie. Solange
 * es bearbeitet wird bzw. vom gespeicherten Stand ([original]) abweicht, bricht das ✕ rechts ab: gespeicherter Text
 * zurück, Tastatur zu.
 */
@Composable
private fun ProfileField(
    value: TextFieldValue,
    original: String,
    onValueChange: (TextFieldValue) -> Unit,
    icon: ImageVector,
    label: String,
    supporting: String,
    singleLine: Boolean,
    placeholder: String? = null,
) {
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    TextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        leadingIcon = { Icon(icon, null) },
        trailingIcon = if (focused || value.text != original) {
            {
                IconButton(onClick = {
                    onValueChange(prefilled(original))
                    focus.clearFocus()
                }) { Icon(Icons.Filled.Close, stringResource(R.string.settings_profile_discard)) }
            }
        } else {
            null
        },
        supportingText = { Text(supporting) },
        singleLine = singleLine,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            disabledContainerColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 12.dp)
            .onFocusChanged { focused = it.isFocused },
    )
}
