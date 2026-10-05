package eu.threedns.meshup.ui.settings

import eu.threedns.meshup.ui.components.rememberWindowShape
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.ImageEdit
import eu.threedns.meshup.ui.components.CropShape
import eu.threedns.meshup.ui.components.limitTo
import eu.threedns.meshup.ui.components.prefilled
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EditProfileScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    // Cursor jeweils am Ende des bisherigen Texts, nicht davor.
    var name by remember { mutableStateOf(prefilled(profile.name)) }
    var about by remember { mutableStateOf(prefilled(profile.about)) }
    var avatar by remember { mutableStateOf<ImageEdit>(ImageEdit.Keep) }
    var banner by remember { mutableStateOf<ImageEdit>(ImageEdit.Keep) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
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
                                container.repository.updateProfile(name.text, about.text, avatar, banner)
                                nav.back()
                            }
                        }) { Text(stringResource(R.string.settings_save)) }
                    }
                },
            )
        },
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
        val fields: @Composable () -> Unit = {
            Column(Modifier.padding(20.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.limitTo(ChatRepository.MAX_NAME) },
                    label = { Text(stringResource(R.string.settings_profile_name)) },
                    singleLine = true,
                    supportingText = { Text(stringResource(R.string.settings_profile_name_info)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = about,
                    onValueChange = { about = it.limitTo(ChatRepository.MAX_ABOUT) },
                    label = { Text(stringResource(R.string.settings_profile_about)) },
                    placeholder = { Text(stringResource(R.string.settings_profile_about_placeholder)) },
                    supportingText = { Text("${about.text.length}/${ChatRepository.MAX_ABOUT}") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.settings_profile_info),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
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
