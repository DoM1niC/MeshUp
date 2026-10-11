package eu.threedns.meshup.data

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ChatWallpaperEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Hintergrund je Chat (Chat- bzw. Gruppeninfo → „Hintergrund“, wie „Chat-Design“ bei WhatsApp): eigenes Bild (mit dem
 * Zuschneide-Editor), eigene Farbe, Muster an/aus und Abdunkeln im dunklen Design – oder „Standard verwenden“, dann gilt der
 * Hintergrund aus den Einstellungen. Wie dieser nur auf diesem Gerät (kein Abgleich mit anderen Handys, nicht am Computer, der
 * den Hintergrund des Handys ohnehin nicht zeigt) und nicht getrennt für hell und dunkel.
 *
 * Bilder liegen unter filesDir/wallpaper/chats – im Ordner des Hintergrunds aus den Einstellungen, der in jedes Backup
 * kommt; in der Datenbank steht nur ihr Name ([ChatWallpaperEntity.image]). Beim Ersetzen, bei „Standard verwenden“ und beim
 * Löschen des Chats ([remove]) gehen sie mit; was übrig bleibt (etwa nach einem Wiederherstellen), räumt [cleanUp] weg.
 */
class ChatWallpapers(context: Context, db: AppDatabase, scope: CoroutineScope) {
    private val dao = db.chatWallpapers()
    private val dir = File(context.filesDir, DIR)

    /** Eigene Hintergründe je Chat, im Speicher – ein Chat zeigt seinen so schon beim ersten Bild, nicht erst den Standard. */
    val byChat: StateFlow<Map<String, ChatWallpaperEntity>> =
        dao.observeAll().map { list -> list.associateBy { it.conversationId } }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    fun observe(conversationId: String): Flow<ChatWallpaperEntity?> = dao.observe(conversationId)

    /** Pfad des eigenen Bildes von [w] (die Datei kann fehlen – dann gilt die Farbe bzw. das Design). */
    fun pathOf(w: ChatWallpaperEntity?): String? = w?.image?.let { File(dir, it).absolutePath }

    /** Eigenes Bild (zugeschnitten) für den Chat; ersetzt ein bisheriges Bild bzw. eine Farbe, Abdunkeln bleibt. */
    suspend fun setImage(conversationId: String, cropped: Bitmap, base: ChatWallpaperEntity) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val scaled = if (cropped.height > MAX_HEIGHT) {
            Bitmap.createScaledBitmap(cropped, cropped.width * MAX_HEIGHT / cropped.height, MAX_HEIGHT, true)
        } else {
            cropped
        }
        val name = "${safe(conversationId)}_${Crypto.randomBytes(6).toHex()}.jpg"
        val bytes = ByteArrayOutputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            out.toByteArray()
        }
        File(dir, name).writeBytes(bytes)
        save(base.copy(conversationId = conversationId, image = name, color = null))
    }

    /** Farbe, Muster bzw. Abdunkeln ändern ([w] ist der ganze neue Stand); ein ersetztes Bild wird gelöscht. */
    suspend fun save(w: ChatWallpaperEntity) = withContext(Dispatchers.IO) {
        val old = dao.get(w.conversationId)
        dao.upsert(ChatWallpaperRules.clean(w).copy(updatedAt = System.currentTimeMillis()))
        old?.image?.takeIf { it != w.image }?.let { File(dir, it).delete() }
    }

    /** „Standard verwenden“ bzw. Chat gelöscht: Zeile und Bild weg. */
    suspend fun remove(conversationId: String) = withContext(Dispatchers.IO) {
        val old = dao.get(conversationId) ?: return@withContext
        dao.delete(conversationId)
        old.image?.let { File(dir, it).delete() }
    }

    /**
     * Aufräumen (beim Start im Hintergrund): Zeilen ohne Chat und Bilder, die keine Zeile mehr kennt – etwa nach einem
     * Wiederherstellen oder wenn ein anderes eigenes Gerät einen Chat gelöscht hat.
     */
    suspend fun cleanUp() = withContext(Dispatchers.IO) {
        runCatching {
            dao.deleteOrphans()
            val known = dao.images().toHashSet()
            dir.listFiles()?.filter { it.isFile && it.name !in known }?.forEach { it.delete() }
        }.onFailure { Log.w(TAG, "Hintergründe aufräumen", it) }
    }

    private fun safe(name: String) = name.filter { it.isLetterOrDigit() || it == '-' }.take(40)

    companion object {
        private const val TAG = "ChatWallpapers"

        /** Unterordner von filesDir – im Ordner „wallpaper“, den Backups ohnehin mitnehmen. */
        const val DIR = "wallpaper/chats"
        private const val MAX_HEIGHT = 2400
        private const val JPEG_QUALITY = 88
    }
}

/** Regeln ohne Android: Grenzen der Werte und was gerade gilt. */
object ChatWallpaperRules {
    /** Abdunkeln höchstens so stark (wie in den Einstellungen). */
    const val MAX_DIM = 80

    /**
     * Farben zur Auswahl (ARGB) – gedeckt, damit Blasen und Text darauf lesbar bleiben; helle und dunkle, im dunklen Design
     * zusätzlich abgedunkelt.
     */
    val COLORS: List<Int> = listOf(
        0xFFE8DFD0, 0xFFD7E8D3, 0xFFCFE0EC, 0xFFE3D7EC, 0xFFF0D6D6, 0xFFF1E6BE,
        0xFFB9D7D2, 0xFFA9BCCB, 0xFF27394A, 0xFF22382C, 0xFF3A2B3D, 0xFF262626,
    ).map { it.toInt() }

    /** Werte in ihren Grenzen; ein Bild schließt die Farbe aus. */
    fun clean(w: ChatWallpaperEntity): ChatWallpaperEntity =
        w.copy(dim = w.dim.coerceIn(0, MAX_DIM), color = if (w.image != null) null else w.color)

    /** Stand, von dem eine Änderung ausgeht: der eigene des Chats, sonst der aus den Einstellungen. */
    fun base(conversationId: String, own: ChatWallpaperEntity?, globalPattern: Boolean, globalDim: Int): ChatWallpaperEntity =
        own ?: ChatWallpaperEntity(conversationId, pattern = globalPattern, dim = globalDim.coerceIn(0, MAX_DIM), updatedAt = 0)

    /** Was der Chat zeigt: Bild (Pfad), Farbe, Muster, Abdunkeln (0–1). */
    data class Shown(val imagePath: String?, val color: Int?, val pattern: Boolean, val dim: Float)

    /** Eigener Stand des Chats ([own], Bild unter [ownPath]) oder – ohne – der aus den Einstellungen. */
    fun shown(own: ChatWallpaperEntity?, ownPath: String?, globalPath: String?, globalPattern: Boolean, globalDim: Int): Shown =
        if (own == null) {
            Shown(globalPath, null, globalPattern, globalDim / 100f)
        } else {
            Shown(ownPath, own.color.takeIf { own.image == null }, own.pattern, own.dim.coerceIn(0, MAX_DIM) / 100f)
        }
}
