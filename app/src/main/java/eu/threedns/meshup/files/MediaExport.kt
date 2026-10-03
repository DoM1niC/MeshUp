package eu.threedns.meshup.files

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.util.Strings
import java.io.IOException
import java.io.OutputStream

/**
 * Legt Dateien in den öffentlichen Ordnern ab: Fotos und Videos in der Galerie, Sprachnachrichten unter
 * „Recordings", Musik und andere Tondateien unter „Music", alles andere in „Download" — jeweils im
 * Unterordner „MeshUp". Ab Android 10 braucht das keine Speicherberechtigung.
 */
class MediaExport(private val context: Context) {

    /**
     * Liefert den Ordner (z. B. „Pictures/MeshUp") für die Meldung oder null bei Fehlern. [music]: Tondatei aus einer
     * Datei-Nachricht – nach „Music" statt zu den Aufnahmen.
     */
    suspend fun save(name: String, mime: String, takenAt: Long? = null, music: Boolean = false, write: suspend (OutputStream) -> Unit): String? {
        val (collection, folder) = target(mime, music)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (takenAt != null && (mime.startsWith("image/") || mime.startsWith("video/"))) {
                put(MediaStore.MediaColumns.DATE_TAKEN, takenAt)
            }
        }
        val resolver = context.contentResolver
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull() ?: return null
        return try {
            (resolver.openOutputStream(uri) ?: throw IOException("Kein Ausgabestrom")).use { write(it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            folder
        } catch (e: Exception) {
            Log.e(TAG, "Speichern von $name fehlgeschlagen", e)
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun target(mime: String, music: Boolean): Pair<Uri, String> {
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        return when {
            mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(volume) to "${Environment.DIRECTORY_PICTURES}/$FOLDER"
            mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(volume) to "${Environment.DIRECTORY_MOVIES}/$FOLDER"
            mime.startsWith("audio/") && music -> MediaStore.Audio.Media.getContentUri(volume) to AudioFiles.SAVE_FOLDER
            mime.startsWith("audio/") -> MediaStore.Audio.Media.getContentUri(volume) to
                "${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Environment.DIRECTORY_RECORDINGS else Environment.DIRECTORY_MUSIC}/$FOLDER"
            else -> MediaStore.Downloads.getContentUri(volume) to "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER"
        }
    }

    companion object {
        private const val TAG = "MediaExport"
        private const val FOLDER = "MeshUp"

        /** Meldung nach dem Speichern, z. B. „In der Galerie gespeichert (Pictures/MeshUp)" bzw. „Gespeichert in Musik (Music/MeshUp)". */
        fun savedMessage(folder: String?): String = when {
            folder == null -> Strings.get(R.string.files_save_failed)
            folder.startsWith(Environment.DIRECTORY_PICTURES) || folder.startsWith(Environment.DIRECTORY_MOVIES) ->
                Strings.get(R.string.files_saved_to_gallery, folder)
            folder.startsWith(Environment.DIRECTORY_MUSIC) -> Strings.get(R.string.music_saved, folder)
            else -> Strings.get(R.string.files_saved_in, folder)
        }
    }
}
