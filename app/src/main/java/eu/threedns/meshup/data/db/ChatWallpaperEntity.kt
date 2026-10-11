package eu.threedns.meshup.data.db

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Eigener Hintergrund eines Chats (Chat- bzw. Gruppeninfo → „Hintergrund“, data.ChatWallpapers) – nur auf diesem Gerät, wie
 * der Hintergrund in den Einstellungen. Fehlt die Zeile, gilt der aus den Einstellungen („Standard verwenden“).
 *
 * [image] ist nur der Dateiname unter filesDir/wallpaper/chats – kein Pfad: So übersteht er Backups und den Umzug in einen
 * anderen App-Ordner ohne Umschreiben. [color] = eigene Farbe (ARGB) statt der des Designs, nur ohne Bild; [pattern] =
 * Kritzelmuster darüber (ohne Bild); [dim] = Abdunkeln im dunklen Design in Prozent (0–80, mit Bild bzw. Farbe).
 */
@Entity(tableName = "chat_wallpapers")
data class ChatWallpaperEntity(
    @PrimaryKey val conversationId: String,
    val image: String? = null,
    val color: Int? = null,
    val pattern: Boolean = true,
    val dim: Int = 30,
    val updatedAt: Long,
)

@Dao
interface ChatWallpaperDao {
    @Query("SELECT * FROM chat_wallpapers WHERE conversationId = :conversationId")
    fun observe(conversationId: String): Flow<ChatWallpaperEntity?>

    @Query("SELECT * FROM chat_wallpapers WHERE conversationId = :conversationId")
    suspend fun get(conversationId: String): ChatWallpaperEntity?

    /** Alle (wenige Zeilen) – im Speicher gehalten, damit ein Chat seinen Hintergrund schon beim ersten Bild hat. */
    @Query("SELECT * FROM chat_wallpapers")
    fun observeAll(): Flow<List<ChatWallpaperEntity>>

    /** Dateinamen aller eigenen Bilder – zum Aufräumen verwaister Dateien. */
    @Query("SELECT image FROM chat_wallpapers WHERE image IS NOT NULL")
    suspend fun images(): List<String>

    @Upsert
    suspend fun upsert(wallpaper: ChatWallpaperEntity)

    @Query("DELETE FROM chat_wallpapers WHERE conversationId = :conversationId")
    suspend fun delete(conversationId: String)

    /** Zeilen ohne Chat (etwa nach einem Abgleich, der einen Chat gelöscht hat). */
    @Query("DELETE FROM chat_wallpapers WHERE conversationId NOT IN (SELECT id FROM conversations)")
    suspend fun deleteOrphans(): Int
}
