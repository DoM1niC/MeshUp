package eu.threedns.meshup.data.db

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Gruppen einer MeshUp-Community laut ihrem Stand (Payload.CommunityUpdate, data.MeshCommunities) – auch solche, in denen man
 * nicht ist. Die Ankündigungsgruppe steht mit [announcement] darin. [admins] = Schlüssel (Hex, durch Komma getrennt), an die
 * Beitrittsanfragen über die Community gehen; [members] = Zahl der Mitglieder laut Community-Admin (0 = unbekannt); [position] =
 * Reihenfolge im Stand (die Ankündigungsgruppe zuerst).
 */
@Entity(tableName = "community_groups", primaryKeys = ["communityId", "groupId"], indices = [Index("groupId")])
data class CommunityGroupEntity(
    val communityId: String,
    val groupId: String,
    val name: String,
    val admins: String,
    val members: Int,
    val announcement: Boolean,
    val position: Int,
) {
    val adminKeys: List<String> get() = admins.split(',').filter { it.length == 64 }
}

/** MeshUp-Communitys, in denen man ist: in der Ankündigungsgruppe (active) oder in einer ihrer Gruppen. */
private const val COMMUNITIES =
    "SELECT * FROM conversations c WHERE c.type = 4 AND (c.active = 1 OR EXISTS " +
        "(SELECT 1 FROM conversations g WHERE g.type = 1 AND g.active = 1 AND g.parentId = c.id)) ORDER BY c.title COLLATE NOCASE"

@Dao
interface CommunityDao {
    /**
     * MeshUp-Communitys für den Reiter „Communitys“: Mitglied der Ankündigungsgruppe (active) oder in einer ihrer Gruppen – nach
     * Namen.
     */
    @Query(COMMUNITIES)
    fun observeCommunities(): Flow<List<ConversationEntity>>

    @Query(COMMUNITIES)
    suspend fun communities(): List<ConversationEntity>

    /** Alle Gruppen aller Communitys (für Übersicht und Computer). */
    @Query("SELECT * FROM community_groups ORDER BY communityId, position")
    fun observeGroups(): Flow<List<CommunityGroupEntity>>

    @Query("SELECT * FROM community_groups ORDER BY communityId, position")
    suspend fun allGroups(): List<CommunityGroupEntity>

    @Query("SELECT * FROM community_groups WHERE communityId = :communityId ORDER BY position")
    suspend fun groups(communityId: String): List<CommunityGroupEntity>

    /** Die Ankündigungsgruppe der Community [communityId]; null = unbekannt. */
    @Query("SELECT groupId FROM community_groups WHERE communityId = :communityId AND announcement = 1 LIMIT 1")
    suspend fun announcement(communityId: String): String?

    /** Communitys, in deren Stand [groupId] steht (als Gruppe bzw. Ankündigungsgruppe). */
    @Query("SELECT * FROM community_groups WHERE groupId = :groupId")
    suspend fun entriesOf(groupId: String): List<CommunityGroupEntity>

    @Query("DELETE FROM community_groups WHERE communityId = :communityId")
    suspend fun deleteGroups(communityId: String)

    @Upsert
    suspend fun upsertGroups(rows: List<CommunityGroupEntity>)
}
