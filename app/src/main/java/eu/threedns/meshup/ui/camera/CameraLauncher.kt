package eu.threedns.meshup.ui.camera

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import eu.threedns.meshup.R
import eu.threedns.meshup.files.CameraFiles
import eu.threedns.meshup.util.Strings

/** Öffnet die eigene Kamera ([rememberCameraLauncher]); [open] mit dem gewünschten Startmodus. */
@Stable
class CameraLauncher internal constructor(private val start: (CameraMode) -> Unit) {
    fun open(mode: CameraMode = CameraMode.PHOTO) = start(mode)
}

/**
 * Eigene Kamera ([CameraDialog]) für Chat und Status: fragt vorher nach Kamera und – wenn es Video gibt – Mikrofon (ohne
 * Mikrofon geht es ohne Ton weiter, ohne Kamera gar nicht: [onError] mit Hinweis). Startet CameraX nicht, kommt die
 * System-Kamera als Rückfall (nur Foto bzw. Video, keine Videonotiz). Der offene Zustand übersteht einen Neuaufbau.
 *
 * [modes]: angebotene Modi (siehe [CameraModes.forChat], [CameraModes.STATUS]); [onVideoNote] null = keine Videonotiz.
 * [onGallery]: Galerie statt Kamera (schließt sie); null = kein Knopf.
 */
@Composable
fun rememberCameraLauncher(
    modes: List<CameraMode>,
    recipient: String?,
    onPhoto: (Uri) -> Unit,
    onVideo: (Uri) -> Unit,
    onVideoNote: ((Uri) -> Unit)?,
    onGallery: (() -> Unit)?,
    onError: (String) -> Unit,
): CameraLauncher {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf<CameraMode?>(null) }
    var wanted by rememberSaveable { mutableStateOf(CameraMode.PHOTO) }
    val currentModes by rememberUpdatedState(modes)
    val photo by rememberUpdatedState(onPhoto)
    val video by rememberUpdatedState(onVideo)
    val error by rememberUpdatedState(onError)

    // Rückfall: System-Kamera mit einer Datei in camera/ (FileProvider).
    var systemUri by rememberSaveable { mutableStateOf<String?>(null) }
    val systemPhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) systemUri?.let { photo(Uri.parse(it)) }
    }
    val systemVideo = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { ok ->
        if (ok) systemUri?.let { video(Uri.parse(it)) }
    }
    fun systemCamera(asVideo: Boolean) {
        val file = CameraFiles.newFile(context, if (asVideo) CameraFiles.Kind.VIDEO else CameraFiles.Kind.PHOTO)
        val uri = CameraFiles.uriOf(context, file)
        systemUri = uri.toString()
        try {
            if (asVideo) systemVideo.launch(uri) else systemPhoto.launch(uri)
        } catch (e: ActivityNotFoundException) {
            error(Strings.get(R.string.chat_no_camera_app))
        } catch (e: SecurityException) {
            error(Strings.get(R.string.chat_camera_unavailable))
        }
    }

    fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // Das Mikrofon ist freiwillig: ohne geht es ohne Ton weiter.
        if (granted(Manifest.permission.CAMERA)) open = wanted else error(Strings.get(R.string.chat_camera_needed))
    }

    open?.let { mode ->
        CameraDialog(
            modes = currentModes,
            initialMode = mode,
            recipient = recipient,
            onPhoto = {
                open = null
                photo(it)
            },
            onVideo = {
                open = null
                video(it)
            },
            onVideoNote = onVideoNote?.let { send ->
                { uri: Uri ->
                    open = null
                    send(uri)
                }
            },
            onGallery = onGallery?.let { gallery ->
                {
                    open = null
                    gallery()
                }
            },
            onUnavailable = {
                open = null
                systemCamera(asVideo = mode == CameraMode.VIDEO)
            },
            onDismiss = { open = null },
        )
    }

    return remember {
        CameraLauncher { mode ->
            wanted = mode
            val videos = currentModes.any { it != CameraMode.PHOTO }
            val missing = listOfNotNull(
                Manifest.permission.CAMERA.takeIf { !granted(it) },
                Manifest.permission.RECORD_AUDIO.takeIf { videos && !granted(it) },
            )
            if (missing.isEmpty()) open = mode else permissions.launch(missing.toTypedArray())
        }
    }
}
