package eu.threedns.meshup.storage

import android.content.Context
import android.util.Log
import eu.threedns.meshup.data.StorageRules
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.export.ChatExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Zwischenspeicher, die „Speicher verwalten“ getrennt zeigt und leeren kann. */
enum class CacheKind { MAP_TILES, NET_AVATARS, PREVIEWS, TEMP }

/**
 * Welche Ordner im Cache zu welchem Zwischenspeicher gehören und ab welchem Alter eine Datei darin gelöscht werden darf – rein
 * (StorageCachesTest). Nur, was sicher neu entsteht: Kartenkacheln (laden neu), Vorschaubilder für den Computer und für
 * Benachrichtigungen (entstehen bei Bedarf neu), entschlüsselte Kopien und Reste von Bearbeiten, Aufnehmen, Weiterleiten und
 * Hochladen. Nie dabei: Geteiltes, das noch gesendet werden soll (share/), Koppeln und Nachladen der eigenen Geräte (pairing*,
 * media-fetch, pair-export), Backups (backup-db) und Updates (updates/) – die räumen ihre Besitzer selbst auf.
 */
object CacheRules {
    /** Ein Ordner unter cacheDir ([dir]) bzw. Dateien direkt in cacheDir, deren Name mit [prefix] beginnt. */
    data class Spec(val dir: String?, val minAgeMs: Long, val prefix: String? = null)

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE

    val MAP_TILES = listOf(Spec("tiles", 0), Spec("osmdroid", 0))

    /** Desktop-Vorschauen entstehen beim nächsten Abruf neu; Bilder offener Benachrichtigungen erst nach einer Stunde. */
    val PREVIEWS = listOf(Spec("desktop-previews", 0), Spec("notify", HOUR))

    /**
     * Was gerade benutzt werden könnte, ist jünger: entschlüsselte Kopien (offen in einer anderen App) ab zehn Minuten, Reste von
     * Bearbeiten, Kamera, Weiterleiten, Hochladen und Aufnahmen ab einer Stunde. „compress“ nur, solange nichts vorbereitet wird.
     */
    val TEMP = listOf(
        Spec("open", 10 * MINUTE),
        Spec("decrypt-tmp", HOUR),
        Spec("edited", HOUR),
        Spec("camera", HOUR),
        Spec("story_forward", HOUR),
        Spec("desktop-uploads", HOUR),
        Spec(null, HOUR, prefix = "recording_"),
        Spec(null, HOUR, prefix = "desktop_voice_"),
    )

    /** Ordner der Videoumwandlung – nur leeren, wenn gerade nichts vorbereitet wird. */
    val COMPRESS = Spec("compress", 0)

    /** Darf [modified] weg? Unbekannte Zeit (0) nur ohne Mindestalter. */
    fun removable(modified: Long, now: Long, minAgeMs: Long): Boolean = minAgeMs <= 0 || StorageRules.olderThan(modified, now, minAgeMs)

    /** Dateien unter [root], die zu [spec] gehören und weg dürfen. */
    fun files(root: File, spec: Spec, now: Long): List<File> {
        val all = if (spec.dir != null) {
            File(root, spec.dir).walkTopDown().filter { it.isFile }.toList()
        } else {
            root.listFiles { f -> f.isFile && spec.prefix != null && f.name.startsWith(spec.prefix) }?.toList().orEmpty()
        }
        return all.filter { removable(it.lastModified(), now, spec.minAgeMs) }
    }
}

/**
 * Größe und Leeren der Zwischenspeicher ([CacheKind]). Profilbilder aus Netzen ([CacheKind.NET_AVATARS]) liegen nicht im Cache,
 * sondern bei den Profilbildern – geleert werden nur die der Kontakte in einem Netz (ext_contacts), die sonst nirgends stehen; die
 * App holt sie wieder, sobald sie zu sehen sind (Networks.ensureAvatar). Exporte zählen zu den temporären Dateien
 * ([ChatExporter.clean], nicht der laufende und nicht der zuletzt fertige).
 */
class StorageCaches(
    private val context: Context,
    private val db: AppDatabase,
    private val exporter: () -> ChatExporter,
    private val preparing: () -> Boolean,
) {
    private val cache: File get() = context.cacheDir
    private val avatarDir: File get() = File(context.filesDir, "avatars")

    suspend fun sizes(now: Long = System.currentTimeMillis()): Map<CacheKind, Long> = withContext(Dispatchers.IO) {
        CacheKind.entries.associateWith { kind -> runCatching { size(kind, now) }.getOrDefault(0L) }
    }

    private suspend fun size(kind: CacheKind, now: Long): Long = when (kind) {
        CacheKind.NET_AVATARS -> netAvatars().sumOf { it.length() }
        CacheKind.TEMP -> specs(kind).sumOf { spec -> CacheRules.files(cache, spec, now).sumOf { it.length() } } + exporter().cleanableBytes(now)
        else -> specs(kind).sumOf { spec -> CacheRules.files(cache, spec, now).sumOf { it.length() } }
    }

    /** Leert [kind]; liefert die freigegebenen Bytes. */
    suspend fun clear(kind: CacheKind, now: Long = System.currentTimeMillis()): Long = withContext(Dispatchers.IO) {
        var freed = 0L
        when (kind) {
            CacheKind.NET_AVATARS -> {
                val files = netAvatars()
                files.map { it.absolutePath }.chunked(MAX_SQL_IDS).forEach { db.storage().forgetNetAvatars(it) }
                for (f in files) {
                    val length = f.length()
                    if (f.delete()) freed += length
                }
            }
            else -> {
                for (spec in specs(kind)) {
                    for (f in CacheRules.files(cache, spec, now)) {
                        val length = f.length()
                        if (f.delete()) freed += length
                    }
                    spec.dir?.let { removeEmptyDirs(File(cache, it)) }
                }
                if (kind == CacheKind.TEMP) freed += exporter().clean(now, maxAgeMs = 0)
            }
        }
        Log.i(TAG, "$kind geleert: $freed Bytes")
        freed
    }

    private fun specs(kind: CacheKind): List<CacheRules.Spec> = when (kind) {
        CacheKind.MAP_TILES -> CacheRules.MAP_TILES
        CacheKind.PREVIEWS -> CacheRules.PREVIEWS
        CacheKind.TEMP -> if (preparing()) CacheRules.TEMP else CacheRules.TEMP + CacheRules.COMPRESS
        CacheKind.NET_AVATARS -> emptyList()
    }

    /** Bilder der Kontakte in Netzen, die nur dort stehen (nicht zugleich Bild eines MeshUp-Kontakts oder Chats). */
    private suspend fun netAvatars(): List<File> {
        val other = db.storage().otherPicturePaths().toHashSet()
        val dir = avatarDir.canonicalPath + File.separator
        return db.storage().netAvatarPaths().filter { it !in other }.map(::File)
            .filter { it.isFile && it.canonicalPath.startsWith(dir) }
    }

    /** Leere Unterordner weg, der Ordner selbst bleibt. */
    private fun removeEmptyDirs(dir: File) {
        dir.walkBottomUp().filter { it.isDirectory && it != dir }.forEach { if (it.list()?.isEmpty() == true) it.delete() }
    }

    private companion object {
        const val TAG = "StorageCaches"
        const val MAX_SQL_IDS = 500
    }
}
