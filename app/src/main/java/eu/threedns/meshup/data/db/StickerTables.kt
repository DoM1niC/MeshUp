package eu.threedns.meshup.data.db

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Ein gespeicherter Sticker auf diesem Gerät (data.StickerStore): Favorit, in einem eigenen Paket oder zuletzt gesendet. Die
 * Datei liegt unter filesDir/stickers/<[id]>.webp (Lottie: .json, Standbild daneben als .png) – der Pfad folgt aus der ID,
 * deshalb muss ein Backup ihn nicht umschreiben. [id] = SHA-256 der Datei (Hex), derselbe Sticker aus zwei Chats ist einer.
 */
@Entity(tableName = "stickers", indices = [Index("usedAt"), Index("favoriteAt")])
data class StickerEntity(
    @PrimaryKey val id: String,
    /** image/webp (auch image/png aus älteren Quellen) bzw. application/x-lottie+json. */
    val mime: String,
    val width: Int = 0,
    val height: Int = 0,
    val size: Long = 0,
    @ColumnInfo(defaultValue = "0") val animated: Boolean = false,
    /** Emoji(s) zum Sticker (Suche); null = keins. */
    val emoji: String? = null,
    /** In den Favoriten seit (lokale Zeit); 0 = nicht. */
    @ColumnInfo(defaultValue = "0") val favoriteAt: Long = 0,
    /** Zuletzt gesendet (lokale Zeit); 0 = nie – „Zuletzt benutzt“ zeigt die neuesten. */
    @ColumnInfo(defaultValue = "0") val usedAt: Long = 0,
    val addedAt: Long,
    /** Herkunft laut Nachricht (Paket eines fremden Netzes bzw. Kontakts) – nur zur Anzeige, nie ein eigenes Paket. */
    val packId: String? = null,
    val packName: String? = null,
    val publisher: String? = null,
)

/** Eigenes Sticker-Paket; [position] = Reihenfolge im Sticker-Reiter (kleiner zuerst). */
@Entity(tableName = "sticker_packs")
data class StickerPackEntity(
    @PrimaryKey val id: String,
    val name: String,
    val publisher: String? = null,
    @ColumnInfo(defaultValue = "0") val position: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Sticker [stickerId] in Paket [packId] an Stelle [position]. */
@Entity(tableName = "sticker_pack_items", primaryKeys = ["packId", "stickerId"], indices = [Index("stickerId")])
data class StickerPackItemEntity(
    val packId: String,
    val stickerId: String,
    @ColumnInfo(defaultValue = "0") val position: Int = 0,
    val addedAt: Long,
)

@Dao
interface StickerDao {
    @Query("SELECT * FROM stickers WHERE id = :id")
    suspend fun get(id: String): StickerEntity?

    @Query("SELECT * FROM stickers")
    fun observeAll(): Flow<List<StickerEntity>>

    @Query("SELECT * FROM stickers")
    suspend fun all(): List<StickerEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(sticker: StickerEntity): Long

    @Upsert
    suspend fun upsert(sticker: StickerEntity)

    @Query("UPDATE stickers SET favoriteAt = :at WHERE id = :id")
    suspend fun setFavorite(id: String, at: Long)

    @Query("UPDATE stickers SET usedAt = :at WHERE id = :id")
    suspend fun setUsed(id: String, at: Long)

    @Query("UPDATE stickers SET emoji = :emoji WHERE id = :id")
    suspend fun setEmoji(id: String, emoji: String?)

    /** Aus „Zuletzt benutzt“ nehmen. */
    @Query("UPDATE stickers SET usedAt = 0 WHERE id = :id")
    suspend fun forgetUse(id: String)

    /**
     * Sticker, die nichts mehr hält: kein Favorit, in keinem Paket und nicht unter den [keepRecent] zuletzt benutzten – ihre
     * Zeilen und Dateien können weg. Nur, was vor [addedBefore] aufgenommen wurde: Ein eben gespeicherter Sticker hat noch
     * weder Favorit noch Paket noch „benutzt“ (das folgt gleich, data.StickerStore) und sähe sonst verwaist aus.
     */
    @Query(
        """
        SELECT id FROM stickers WHERE favoriteAt = 0 AND addedAt < :addedBefore
          AND id NOT IN (SELECT stickerId FROM sticker_pack_items)
          AND id NOT IN (SELECT id FROM stickers WHERE usedAt > 0 ORDER BY usedAt DESC LIMIT :keepRecent)
        """,
    )
    suspend fun orphans(keepRecent: Int, addedBefore: Long): List<String>

    @Query("DELETE FROM stickers WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("SELECT * FROM sticker_packs ORDER BY position, createdAt")
    fun observePacks(): Flow<List<StickerPackEntity>>

    @Query("SELECT * FROM sticker_packs ORDER BY position, createdAt")
    suspend fun packs(): List<StickerPackEntity>

    @Query("SELECT * FROM sticker_packs WHERE id = :id")
    suspend fun pack(id: String): StickerPackEntity?

    @Upsert
    suspend fun upsertPack(pack: StickerPackEntity)

    @Query("UPDATE sticker_packs SET name = :name, updatedAt = :at WHERE id = :id")
    suspend fun renamePack(id: String, name: String, at: Long)

    @Query("UPDATE sticker_packs SET position = :position WHERE id = :id")
    suspend fun setPackPosition(id: String, position: Int)

    @Query("DELETE FROM sticker_packs WHERE id = :id")
    suspend fun deletePack(id: String)

    @Query("SELECT * FROM sticker_pack_items ORDER BY packId, position, addedAt")
    fun observeItems(): Flow<List<StickerPackItemEntity>>

    @Query("SELECT * FROM sticker_pack_items WHERE packId = :packId ORDER BY position, addedAt")
    suspend fun items(packId: String): List<StickerPackItemEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItem(item: StickerPackItemEntity): Long

    @Query("UPDATE sticker_pack_items SET position = :position WHERE packId = :packId AND stickerId = :stickerId")
    suspend fun setItemPosition(packId: String, stickerId: String, position: Int)

    @Query("DELETE FROM sticker_pack_items WHERE packId = :packId AND stickerId = :stickerId")
    suspend fun deleteItem(packId: String, stickerId: String)

    @Query("DELETE FROM sticker_pack_items WHERE packId = :packId")
    suspend fun deleteItems(packId: String)

    @Query("SELECT COUNT(*) FROM sticker_pack_items WHERE packId = :packId")
    suspend fun countItems(packId: String): Int
}
