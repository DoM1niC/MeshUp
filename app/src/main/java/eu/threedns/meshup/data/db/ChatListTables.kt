package eu.threedns.meshup.data.db

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Eigene Liste der Chatliste („Eigene Listen“, data.ChatLists) – Chip über der Chatliste wie „Neue Liste“ bei WhatsApp, nur in
 * MeshUp und auf allen eigenen Handys gleich (devices.ChatListSync). [id] = UUID; [emoji] null = keins; [color] = einer der
 * festen Namen (ChatListSync.COLORS); [position] = Reihenfolge der Chips (kleiner zuerst, beim Anlegen der Zeitpunkt).
 * [deleted] = gelöscht (Grabstein, damit ein älterer Abgleich sie nicht zurückbringt) – ohne Chats, nirgends angezeigt.
 */
@Entity(tableName = "chat_lists")
data class ChatListEntity(
    @PrimaryKey val id: String,
    val name: String,
    val emoji: String? = null,
    val color: String,
    val position: Long,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "0") val deleted: Boolean = false,
)

/** Chat [conversationId] in Liste [listId] – auch ein Chat, den es hier (noch) nicht gibt (ChatListSync). */
@Entity(tableName = "chat_list_members", primaryKeys = ["listId", "conversationId"], indices = [Index("conversationId")])
data class ChatListMemberEntity(
    val listId: String,
    val conversationId: String,
    val addedAt: Long,
)

@Dao
interface ChatListDao {
    /** Die Listen der Chips (ohne gelöschte), in ihrer Reihenfolge. */
    @Query("SELECT * FROM chat_lists WHERE deleted = 0 ORDER BY position, id")
    fun observe(): Flow<List<ChatListEntity>>

    @Query("SELECT * FROM chat_lists WHERE deleted = 0 ORDER BY position, id")
    suspend fun all(): List<ChatListEntity>

    @Query("SELECT COUNT(*) FROM chat_lists")
    suspend fun countAll(): Int

    /** Listen ohne gelöschte – danach richtet sich die Obergrenze (Grabsteine bleiben für immer und zählen nicht mit). */
    @Query("SELECT COUNT(*) FROM chat_lists WHERE deleted = 0")
    suspend fun countActive(): Int

    /** Auch eine gelöschte (Grabstein). */
    @Query("SELECT * FROM chat_lists WHERE id = :id")
    suspend fun get(id: String): ChatListEntity?

    @Upsert
    suspend fun upsert(list: ChatListEntity)

    @Query("SELECT conversationId FROM chat_list_members WHERE listId = :id")
    suspend fun chats(id: String): List<String>

    /** Alle Zuordnungen der nicht gelöschten Listen (für den Computer). */
    @Query("SELECT m.* FROM chat_list_members m JOIN chat_lists l ON l.id = m.listId WHERE l.deleted = 0")
    fun observeMembers(): Flow<List<ChatListMemberEntity>>

    @Query("SELECT m.* FROM chat_list_members m JOIN chat_lists l ON l.id = m.listId WHERE l.deleted = 0")
    suspend fun members(): List<ChatListMemberEntity>

    @Upsert
    suspend fun addMembers(rows: List<ChatListMemberEntity>)

    @Query("DELETE FROM chat_list_members WHERE listId = :id AND conversationId IN (:chats)")
    suspend fun removeMembers(id: String, chats: List<String>)

    @Query("DELETE FROM chat_list_members WHERE listId = :id")
    suspend fun clearMembers(id: String)

    /** Chat gelöscht: aus allen Listen. */
    @Query("DELETE FROM chat_list_members WHERE conversationId = :conversationId")
    suspend fun removeChat(conversationId: String)
}
