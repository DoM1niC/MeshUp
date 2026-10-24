package eu.threedns.meshup.ui.chat

import android.graphics.Bitmap
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Panorama
import androidx.compose.material.icons.outlined.PanoramaWideAngle
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatWallpaperRules
import eu.threedns.meshup.data.ImageEdit
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.ui.components.CropShape
import eu.threedns.meshup.ui.components.ImageCropper
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Wofür sich ein Foto aus dem Chat festlegen lässt – mit dem Zuschnitt, den das Ziel braucht. */
enum class SetAsTarget(val shape: CropShape, @StringRes val label: Int, @StringRes val crop: Int, @StringRes val done: Int) {
    PROFILE_PHOTO(CropShape.AVATAR, R.string.setas_profile_photo, R.string.crop_title_avatar, R.string.setas_done_profile_photo),
    PROFILE_BANNER(CropShape.BANNER, R.string.setas_profile_banner, R.string.crop_title_banner, R.string.setas_done_profile_banner),
    GROUP_PHOTO(CropShape.AVATAR, R.string.setas_group_photo, R.string.crop_title_group_photo, R.string.setas_done_group_photo),
    GROUP_BANNER(CropShape.BANNER, R.string.setas_group_banner, R.string.crop_title_group_banner, R.string.setas_done_group_banner),
    CHAT_WALLPAPER(CropShape.WALLPAPER, R.string.setas_chat_wallpaper, R.string.crop_title_wallpaper, R.string.setas_done_wallpaper),
    ALL_WALLPAPER(CropShape.WALLPAPER, R.string.setas_all_wallpaper, R.string.crop_title_wallpaper, R.string.setas_done_wallpaper),
}

/** Regeln ohne Android: Wann „Festlegen als …“ im Menü steht und welche Ziele es anbietet. */
object SetAsRules {
    /**
     * Im Menü des Betrachters: nur für ein Standbild, das ganz da ist – nicht für GIFs, „Einmal ansehen“, Sticker und
     * gelöschte Nachrichten, und eine Datei (Originalqualität) erst, wenn sie fertig geladen ist (sonst zeigt der Betrachter
     * noch das Vorschaubild).
     */
    fun offered(animated: Boolean, viewOnce: Boolean, sticker: Boolean, deleted: Boolean, fileReady: Boolean): Boolean =
        !animated && !viewOnce && !sticker && !deleted && fileReady

    /**
     * Bild und Banner einer Gruppe ändern dürfen: nur Admins einer aktiven MeshUp-Gruppe ([network] null) – die Bilder von
     * Gruppen der Netze kommen aus dem Netz.
     */
    fun canEditGroup(type: Int, network: String?, active: Boolean, admin: Boolean): Boolean =
        type == ConversationType.GROUP && network == null && active && admin

    /** Ziele in Anzeigefolge: das eigene Profil und alle Chats immer, dieser Chat nur aus einem Chat, die Gruppe nur mit [groupAdmin]. */
    fun targets(inChat: Boolean, groupAdmin: Boolean): List<SetAsTarget> = SetAsTarget.entries.filter {
        when (it) {
            SetAsTarget.GROUP_PHOTO, SetAsTarget.GROUP_BANNER -> inChat && groupAdmin
            SetAsTarget.CHAT_WALLPAPER -> inChat
            else -> true
        }
    }
}

/**
 * „Festlegen als …“ im Bildbetrachter, wie bei WhatsApp: das Foto unter [path] als eigenes Profilbild oder -banner, als Bild
 * bzw. Banner der Gruppe ([conversationId], nur Admins) oder als Hintergrund dieses bzw. aller Chats. Erst das Ziel wählen,
 * dann im Zuschneide-Editor den Ausschnitt in dessen Form (rund, 3:1, Hochformat) – „Fertig“ legt ihn gleich fest, wie in
 * Profil, Gruppeninfo und Hintergrund, nur ohne den Umweg über die Galerie. Gespeichert wird im Hintergrund der App (auch wenn
 * der Betrachter schon zu ist); [onMessage] meldet das Ergebnis, [onClose] beendet den Ablauf.
 */
@Composable
fun SetImageAsFlow(path: String, conversationId: String?, onClose: () -> Unit, onMessage: (String) -> Unit) {
    val container = LocalContainer.current
    val repo = container.repository
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val conversation by remember(conversationId) { conversationId?.let { repo.conversation(it) } ?: flowOf(null) }.collectAsStateWithLifecycle(null)
    val members by remember(conversationId) { conversationId?.let { repo.groupMembers(it) } ?: flowOf(emptyList()) }.collectAsStateWithLifecycle(emptyList())
    val conv = conversation
    val selfKey = conv?.selfKey ?: container.myKey
    val groupAdmin = conv != null && SetAsRules.canEditGroup(conv.type, conv.network, conv.active, members.any { it.memberKey == selfKey && it.admin })
    val targets = SetAsRules.targets(inChat = conv != null, groupAdmin = groupAdmin)
    var target by remember { mutableStateOf<SetAsTarget?>(null) }
    var source by remember { mutableStateOf<Bitmap?>(null) }
    val failed = stringResource(R.string.setas_failed)
    // Kurz: gleich ganz offen (wie das Anhang-Blatt) – halb offen fehlten unten die Hintergründe.
    val sheet = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))

    val chosen = target
    if (chosen == null) {
        ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet) {
            SetAsChoices(targets) { t ->
                scope.launch {
                    sheet.hide()
                    target = t
                    source = withContext(Dispatchers.IO) { runCatching { OrientedImages.decode(File(path), CROP_SIDE) }.getOrNull() }
                    if (source == null) {
                        onMessage(failed)
                        onClose()
                    }
                }
            }
        }
        return
    }
    val bitmap = source ?: return
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ImageCropper(
            source = bitmap,
            shape = chosen.shape,
            title = stringResource(chosen.crop),
            onCancel = onClose,
            onDone = { cropped ->
                val done = context.getString(chosen.done)
                val notSaved = context.getString(R.string.setas_save_failed)
                container.appScope.launch {
                    val ok = runCatching { apply(container, chosen, conversationId, cropped) }
                        .onFailure { Log.w(TAG, "Festlegen als $chosen", it) }
                        .isSuccess
                    withContext(Dispatchers.Main) { onMessage(if (ok) done else notSaved) }
                }
                onClose()
            },
        )
    }
}

/** Auswahl im Blatt, gruppiert wie die Einstellungen: Profil, Gruppe, Hintergrund. */
@Composable
private fun SetAsChoices(targets: List<SetAsTarget>, onPick: (SetAsTarget) -> Unit) {
    @Composable
    fun row(t: SetAsTarget, icon: ImageVector, subtitle: String? = null) {
        if (t in targets) SettingsRow(stringResource(t.label), subtitle, icon = icon, onClick = { onPick(t) })
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.setas_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
        SettingsGroup(stringResource(R.string.setas_profile)) {
            row(SetAsTarget.PROFILE_PHOTO, Icons.Outlined.AccountCircle)
            row(SetAsTarget.PROFILE_BANNER, Icons.Outlined.PanoramaWideAngle)
        }
        if (SetAsTarget.GROUP_PHOTO in targets) {
            val note = stringResource(R.string.setas_group_note)
            SettingsGroup(stringResource(R.string.setas_group)) {
                row(SetAsTarget.GROUP_PHOTO, Icons.Outlined.Groups, note)
                row(SetAsTarget.GROUP_BANNER, Icons.Outlined.Panorama, note)
            }
        }
        SettingsGroup(stringResource(R.string.setas_wallpaper), footer = stringResource(R.string.setas_wallpaper_footer)) {
            row(SetAsTarget.CHAT_WALLPAPER, Icons.AutoMirrored.Outlined.Chat)
            row(SetAsTarget.ALL_WALLPAPER, Icons.Outlined.Wallpaper, stringResource(R.string.setas_all_wallpaper_note))
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Den zugeschnittenen Ausschnitt festlegen – auf demselben Weg wie Profil, Gruppeninfo und Hintergrund-Einstellungen. */
private suspend fun apply(container: AppContainer, target: SetAsTarget, conversationId: String?, cropped: Bitmap) {
    val repo = container.repository
    val set = ImageEdit.Set(cropped)
    when (target) {
        SetAsTarget.PROFILE_PHOTO, SetAsTarget.PROFILE_BANNER -> {
            val p = container.settings.awaitProfile()
            if (target == SetAsTarget.PROFILE_PHOTO) {
                repo.updateProfile(p.name, p.about, set, ImageEdit.Keep)
            } else {
                repo.updateProfile(p.name, p.about, ImageEdit.Keep, set)
            }
        }
        SetAsTarget.GROUP_PHOTO -> repo.updateGroupImages(conversationId ?: return, set, ImageEdit.Keep)
        SetAsTarget.GROUP_BANNER -> repo.updateGroupImages(conversationId ?: return, ImageEdit.Keep, set)
        SetAsTarget.CHAT_WALLPAPER -> {
            val id = conversationId ?: return
            val s = container.settings.settings.value
            val base = ChatWallpaperRules.base(id, container.chatWallpapers.observe(id).first(), s.wallpaperPattern, s.wallpaperDim)
            container.chatWallpapers.setImage(id, cropped, base)
        }
        SetAsTarget.ALL_WALLPAPER -> {
            val file = withContext(Dispatchers.IO) { container.media.saveWallpaper(cropped) }
            container.settings.setWallpaper(file)
        }
    }
}

private const val TAG = "SetImageAs"

/** Längere Seite des Bilds im Zuschneide-Editor (wie beim Wählen aus der Galerie, MediaFiles.loadForCrop). */
private const val CROP_SIDE = 2048
