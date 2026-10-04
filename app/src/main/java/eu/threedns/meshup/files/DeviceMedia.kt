package eu.threedns.meshup.files

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.BaseColumns
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Ein Foto oder Video aus der Galerie des Geräts; [addedSec] = Aufnahme in den MediaStore, [modifiedSec] =
 * letzte Änderung (beides Sekunden) – ein bearbeitetes Foto behält seine ID, bekommt aber ein neues Vorschaubild.
 * [mime]: Format laut MediaStore (PNG und WebP können durchsichtig sein, siehe [ImageAlpha]).
 */
data class DeviceMedia(
    val id: Long,
    val uri: Uri,
    val video: Boolean,
    val durationMs: Long,
    val addedSec: Long,
    val modifiedSec: Long,
    val mime: String? = null,
)

/** Wie viel die App von den Fotos und Videos des Geräts sehen darf. */
enum class MediaAccess {
    /** Alle Fotos und Videos. */
    FULL,

    /** Ab Android 14: nur die Fotos und Videos, die der Nutzer ausgewählt hat. */
    PARTIAL,

    /** Nichts – „Galerie“ geht weiter über den System-Fotoauswähler. */
    NONE,
}

/**
 * Die letzten Fotos und Videos des Geräts für das Anhänge-Blatt: seitenweise aus dem MediaStore,
 * neueste zuerst. Die Seiten schließen über (Aufnahmezeit, ID) aneinander an statt über einen Versatz –
 * kommt zwischendurch ein Foto dazu, verrutscht nichts und nichts erscheint doppelt.
 *
 * Berechtigungen: ab Android 13 READ_MEDIA_IMAGES/READ_MEDIA_VIDEO, ab Android 14 zusätzlich die
 * Teilfreigabe READ_MEDIA_VISUAL_USER_SELECTED (dann liefert der MediaStore nur die ausgewählten),
 * darunter READ_EXTERNAL_STORAGE. Gefragt wird erst im Anhänge-Blatt, nie beim Öffnen des Chats.
 */
class DeviceMediaStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("device_media", Context.MODE_PRIVATE)

    fun access(): MediaAccess = accessFor(Build.VERSION.SDK_INT) {
        ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Hat das Anhänge-Blatt schon einmal gefragt? Ist dann keine Begründung mehr vorgesehen
     * (shouldShowRequestPermissionRationale), fragt Android nicht mehr – es bleiben die App-Einstellungen.
     */
    var asked: Boolean
        get() = prefs.getBoolean("asked", false)
        set(value) = prefs.edit().putBoolean("asked", value).apply()

    /**
     * Bis zu [limit] Fotos (und Videos, außer [imagesOnly]) nach [after], neueste zuerst.
     * Fehler (Speicher nicht lesbar, Berechtigung gerade entzogen) ergeben eine leere Liste.
     */
    suspend fun page(after: DeviceMedia?, limit: Int, imagesOnly: Boolean): List<DeviceMedia> = withContext(Dispatchers.IO) {
        val (selection, args) = selectionFor(imagesOnly, after?.addedSec, after?.id ?: 0)
        val projection = arrayOf(
            BaseColumns._ID,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE,
        )
        val cursor = try {
            query(projection, selection, args, limit)
        } catch (e: Exception) {
            Log.w(TAG, "Galerie nicht lesbar", e)
            null
        }
        cursor?.use { c ->
            val out = ArrayList<DeviceMedia>(limit)
            while (out.size < limit && c.moveToNext()) {
                val id = c.getLong(0)
                val video = c.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                out += DeviceMedia(
                    id,
                    ContentUris.withAppendedId(base, id),
                    video,
                    if (c.isNull(2)) 0 else c.getLong(2),
                    c.getLong(3),
                    c.getLong(4),
                    c.getString(5),
                )
            }
            out
        }.orEmpty()
    }

    private fun query(projection: Array<String>, selection: String, args: Array<String>?, limit: Int): Cursor? {
        val resolver = app.contentResolver
        val files = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        // Ab Android 11 lehnt der MediaStore „LIMIT“ in der Sortierung ab – dort gibt es dafür QUERY_ARG_LIMIT.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val queryArgs = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, SORT)
                putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
            }
            resolver.query(files, projection, queryArgs, null)
        } else {
            resolver.query(files, projection, selection, args, "$SORT LIMIT $limit")
        }
    }

    companion object {
        private const val TAG = "DeviceMedia"
        private const val SORT = "${MediaStore.MediaColumns.DATE_ADDED} DESC, ${BaseColumns._ID} DESC"

        /** Wonach das Anhänge-Blatt fragt – je Android-Version. */
        fun permissionsFor(sdk: Int): Array<String> = when {
            sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            )
            sdk >= Build.VERSION_CODES.TIRAMISU -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        fun permissions(): Array<String> = permissionsFor(Build.VERSION.SDK_INT)

        /** Zugriff aus den erteilten Berechtigungen ([granted]) – ohne Android testbar. */
        fun accessFor(sdk: Int, granted: (String) -> Boolean): MediaAccess = when {
            sdk >= Build.VERSION_CODES.TIRAMISU && (granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_VIDEO)) -> MediaAccess.FULL
            sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> MediaAccess.PARTIAL
            sdk < Build.VERSION_CODES.TIRAMISU && granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> MediaAccess.FULL
            else -> MediaAccess.NONE
        }

        /**
         * Auswahl für eine Seite: nur Fotos (und Videos, außer [imagesOnly]); mit [afterAddedSec] nur die
         * älteren als das letzte Element der vorigen Seite – bei gleicher Zeit die mit kleinerer ID.
         */
        fun selectionFor(imagesOnly: Boolean, afterAddedSec: Long?, afterId: Long): Pair<String, Array<String>?> {
            val type = MediaStore.Files.FileColumns.MEDIA_TYPE
            val image = MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
            val video = MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
            val types = if (imagesOnly) "$type = $image" else "$type IN ($image, $video)"
            if (afterAddedSec == null) return types to null
            val added = MediaStore.MediaColumns.DATE_ADDED
            val id = BaseColumns._ID
            return "$types AND ($added < ? OR ($added = ? AND $id < ?))" to
                arrayOf(afterAddedSec.toString(), afterAddedSec.toString(), afterId.toString())
        }
    }
}
