package eu.threedns.meshup.ui.settings

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ImageEdit
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.CropShape
import eu.threedns.meshup.ui.components.ImageCropper
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import eu.threedns.meshup.ui.components.MeshDropdownMenu

/** Bild wählen → zuschneiden → als [ImageEdit] melden. */
class ImagePickerState(
    val pick: (CropShape) -> Unit,
)

@Composable
fun rememberImagePicker(onResult: (CropShape, Bitmap) -> Unit): ImagePickerState {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    // Übersteht einen Neuaufbau, während die Bildauswahl offen ist – sonst würde aus dem Banner ein Profilbild.
    var shape by rememberSaveable { mutableStateOf(CropShape.AVATAR) }
    var source by remember { mutableStateOf<Bitmap?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                source = withContext(Dispatchers.IO) { runCatching { container.media.loadForCrop(uri) }.getOrNull() }
            }
        }
    }
    source?.let { bitmap ->
        Dialog(
            onDismissRequest = { source = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            ImageCropper(
                source = bitmap,
                shape = shape,
                onCancel = { source = null },
                onDone = { cropped ->
                    source = null
                    onResult(shape, cropped)
                },
            )
        }
    }
    return remember {
        ImagePickerState { s ->
            shape = s
            launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }
}

/**
 * Banner und Profilbild zum Bearbeiten. Zeigt ausstehende Änderungen
 * ([avatarEdit]/[bannerEdit]) vor den gespeicherten Bildern an.
 */
@Composable
fun EditableProfileHeader(
    avatarPath: String?,
    bannerPath: String?,
    avatarEdit: ImageEdit,
    bannerEdit: ImageEdit,
    onPick: (CropShape) -> Unit,
    onRemove: (CropShape) -> Unit,
    group: Boolean = false,
) {
    val colors = MeshTheme.chat
    var avatarMenu by remember { mutableStateOf(false) }
    var bannerMenu by remember { mutableStateOf(false) }
    val storedBanner = rememberLocalImage(bannerPath.takeIf { bannerEdit == ImageEdit.Keep }, 1200)
    val newBanner = (bannerEdit as? ImageEdit.Set)?.bitmap?.let { remember(it) { it.asImageBitmap() } }
    val newAvatar = (avatarEdit as? ImageEdit.Set)?.bitmap?.let { remember(it) { it.asImageBitmap() } }

    // Banner als abgerundete Karte mit Rand (Material 3), das Profilbild ragt unten hinein.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val bannerHeight = (maxWidth - 32.dp) / 3
        Box(
            Modifier
                .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                .fillMaxWidth()
                .height(bannerHeight)
                .clip(RoundedCornerShape(28.dp))
                .background(Brush.linearGradient(listOf(colors.unreadBadge, colors.unreadBadge.copy(alpha = 0.55f))))
                .clickable { bannerMenu = true },
        ) {
            val shown = newBanner ?: storedBanner
            if (shown != null) Image(shown, stringResource(R.string.settings_banner), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Icon(
                Icons.Filled.Edit,
                stringResource(R.string.settings_banner_change),
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
                    .background(Color.Black.copy(alpha = 0.4f), CircleShape)
                    .padding(8.dp)
                    .size(18.dp),
            )
            MeshDropdownMenu(expanded = bannerMenu, onDismissRequest = { bannerMenu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.settings_banner_pick)) },
                    leadingIcon = { Icon(Icons.Outlined.Image, null) },
                    onClick = { bannerMenu = false; onPick(CropShape.BANNER) },
                )
                if (newBanner != null || storedBanner != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings_banner_remove)) },
                        leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                        onClick = { bannerMenu = false; onRemove(CropShape.BANNER) },
                    )
                }
            }
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(bannerHeight - 56.dp))
            Box {
                Box(
                    Modifier
                        .size(128.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .padding(4.dp)
                        .clip(CircleShape)
                        .clickable { avatarMenu = true },
                ) {
                    if (newAvatar != null) {
                        Image(newAvatar, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        Avatar(avatarPath.takeIf { avatarEdit == ImageEdit.Keep }, 120.dp, group = group)
                    }
                }
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(40.dp)
                        .background(colors.fab, CircleShape)
                        .clickable { avatarMenu = true },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.CameraAlt, stringResource(R.string.settings_photo_change), tint = colors.onFab, modifier = Modifier.size(20.dp)) }
                MeshDropdownMenu(expanded = avatarMenu, onDismissRequest = { avatarMenu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings_photo_pick)) },
                        leadingIcon = { Icon(Icons.Outlined.Image, null) },
                        onClick = { avatarMenu = false; onPick(CropShape.AVATAR) },
                    )
                    if (newAvatar != null || (avatarPath != null && avatarEdit == ImageEdit.Keep)) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.settings_photo_remove)) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                            onClick = { avatarMenu = false; onRemove(CropShape.AVATAR) },
                        )
                    }
                }
            }
        }
    }
}
