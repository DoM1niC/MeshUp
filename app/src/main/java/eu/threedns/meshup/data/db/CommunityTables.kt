package eu.threedns.meshup.data.db

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Gruppen einer MeshUp-Community laut ihrem Stand (Payload.CommunityUpdate, data.MeshCommunities) – auch solche, in denen man
 * nicht ist. Die Ankündigungsgruppe steht mit [announcement] darin. [admins] = Schlüssel (Hex, durch Komma getrennt), an die
 * Beitrittsanfragen über die Community gehen; [members] = Zahl der Mitglieder laut Community-Admin (0 = unbekannt); [position] =
 * Reihenfolge im Stand (die Ankündigungsgruppe zuerst). Seit DB 55: [avatarHash] = Prüfsumme des Vorschaubilds laut Stand
 * (CommunityGroupInfo.avatarHash), [avatarPath] = das Bild selbst (MediaFiles, unter „cg_<Community>_<Gruppe>“), sobald es da
 * ist – für Gruppen, in denen man nicht ist (sonst zeigt die App das Bild der Gruppe selbst).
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
    val avatarHash: String? = null,
    val avatarPath: String? = null,
) {
    val adminKeys: List<String> get() = admins.split(',').filter { it.length == 64 }
}

/**
 * Einladung zu einer Community (docs/communities-meshup.md „Einladungen“, data.CommunityInvites) – als Anfrage, die man annimmt oder
 * ablehnt:
 *  - **eingehend** ([outgoing] false): MeshUp ([network] null) – [id] = ID der Einladung, [peerKey] = der einladende Admin,
 *    [announcement] und [secret] wie im Community-Link; Netz (Matrix-Space über die Bridge, Bridge-Link 1.27) – [id] =
 *    [communityId] = App-ID des Einladungs-Chats (NetIds.chat), [bridgeKey]/[remoteChatId] für die Befehle, [peerKey] = Kontakt
 *    im Netz (x:-ID), [avatarUri] = Bild laut Bridge.
 *  - **ausgehend** ([outgoing] true, nur MeshUp): [peerKey] = der Eingeladene – „Eingeladen“ bzw. „Abgelehnt“ in der
 *    Mitgliederliste, Grundlage für die Aufnahme ([eu.threedns.meshup.groups.CommunityInviteRules.admits]).
 *
 * [state] = [CommunityInviteState]; [until] = Ablauf in der eigenen Uhr (0 = ohne, Netz). Bild ([avatarPath]) unter der ID der
 * Einladung, nicht der Community.
 */
@Entity(tableName = "community_invites", indices = [Index("communityId")])
data class CommunityInviteEntity(
    @PrimaryKey val id: String,
    val communityId: String,
    val outgoing: Boolean,
    val peerKey: String,
    val peerName: String,
    val name: String,
    val description: String? = null,
    val avatarPath: String? = null,
    val members: Int = 0,
    val announcement: String? = null,
    val secret: String? = null,
    val network: String? = null,
    val bridgeKey: String? = null,
    val remoteChatId: String? = null,
    val avatarUri: String? = null,
    val state: Int = CommunityInviteState.OPEN,
    val sentAt: Long,
    val until: Long,
    val updatedAt: Long,
)

/** Stand einer Einladung ([CommunityInviteEntity.state]). */
object CommunityInviteState {
    /** Offen: eingehend mit „Annehmen“/„Ablehnen“, ausgehend „Eingeladen“. */
    const val OPEN = 0

    /** Eingehend angenommen – Beitritt angefragt, bis die Community da ist (dann ist der Eintrag weg). */
    const val ACCEPTED = 1

    /** Ausgehend: der Eingeladene hat abgelehnt („Abgelehnt“ in der Mitgliederliste). Eingehend Abgelehntes wird gelöscht. */
    const val DECLINED = 2
}

/**
 * MeshUp-Communitys, in denen man ist: in der Ankündigungsgruppe (active) oder in einer ihrer Gruppen – dazu aufgelöste
 * (active = 0, seit DB 55), bis man sie im Reiter entfernt (archived = 1; der Eintrag bleibt als Grabstein).
 */
private const val COMMUNITIES =
    "SELECT * FROM conversations c WHERE c.type = 4 AND (c.active = 1 OR c.archived = 0 OR EXISTS " +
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

    // ---------------------------------------------------------------- Einladungen (data.CommunityInvites)

    /** Alle Einladungen, neueste zuerst (Abgelaufenes filtert der Aufrufer nach der Uhr). */
    @Query("SELECT * FROM community_invites ORDER BY sentAt DESC")
    fun observeInvites(): Flow<List<CommunityInviteEntity>>

    @Query("SELECT * FROM community_invites ORDER BY sentAt DESC")
    suspend fun invites(): List<CommunityInviteEntity>

    @Query("SELECT * FROM community_invites WHERE id = :id")
    suspend fun invite(id: String): CommunityInviteEntity?

    /** Einladungen zur Community [communityId] in einer Richtung. */
    @Query("SELECT * FROM community_invites WHERE communityId = :communityId AND outgoing = :outgoing ORDER BY sentAt DESC")
    suspend fun invitesOf(communityId: String, outgoing: Boolean): List<CommunityInviteEntity>

    /** Ausgehende Einladungen der Community [communityId] (für „Eingeladen“ in der Mitgliederliste). */
    @Query("SELECT * FROM community_invites WHERE communityId = :communityId AND outgoing = 1 ORDER BY sentAt DESC")
    fun observeSent(communityId: String): Flow<List<CommunityInviteEntity>>

    @Upsert
    suspend fun upsertInvite(row: CommunityInviteEntity)

    @Query("DELETE FROM community_invites WHERE id = :id")
    suspend fun deleteInvite(id: String)

    @Query("DELETE FROM community_invites WHERE until > 0 AND until <= :now")
    suspend fun deleteExpiredInvites(now: Long): Int
}
