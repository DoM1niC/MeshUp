package eu.threedns.meshup.data.db

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * Ankündigungsgruppen ohne eigenes Bild zeigen das ihrer Community ([COMMUNITY_AVATAR], wie bei WhatsApp) – gegen das aktuelle
 * Schema (echtes SQLite): Netz-Ankündigungen per defaultSub bzw. Fähigkeiten „…+cag“, MeshUp-Ankündigungen per community_groups.
 * Gewöhnliche Gruppen der Community und Gruppen mit eigenem Bild bleiben, wie sie sind.
 */
class CommunityAvatarSqlTest {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite::memory:").also { createSchema(it, DB_VERSION) }

    @After
    fun close() = db.close()

    @Test
    fun networkAnnouncementTakesTheSpacePicture() {
        chat("space", 3, avatar = "/a/space.jpg")
        chat("ann", 3, parent = "space", defaultSub = true)
        chat("group", 3, parent = "space")
        assertEquals("/a/space.jpg", avatarOf("ann"))
        assertNull(avatarOf("group"))
    }

    @Test
    fun olderBridgesAreRecognisedByTheirCapabilities() {
        chat("space", 3, avatar = "/a/space.jpg")
        chat("ann", 3, parent = "space", caps = """{"id":"fi.mau.whatsapp.capabilities.2025_01_01+cag","reply":2}""")
        chat("other", 3, parent = "space", caps = """{"id":"fi.mau.whatsapp.capabilities.2025_01_01","reply":2}""")
        assertEquals("/a/space.jpg", avatarOf("ann"))
        assertNull(avatarOf("other"))
    }

    @Test
    fun ownPictureWins() {
        chat("space", 3, avatar = "/a/space.jpg")
        chat("ann", 3, parent = "space", defaultSub = true, avatar = "/a/own.jpg")
        assertNull(avatarOf("ann"))
    }

    @Test
    fun meshAnnouncementTakesTheCommunityPicture() {
        chat("comm", 4, avatar = "/a/comm.jpg")
        chat("ann", 1, parent = "comm")
        chat("group", 1, parent = "comm")
        entry("comm", "ann", announcement = true)
        entry("comm", "group", announcement = false)
        assertEquals("/a/comm.jpg", avatarOf("ann"))
        assertNull(avatarOf("group"))
    }

    @Test
    fun communityWithoutPictureLeavesInitials() {
        chat("comm", 4)
        chat("ann", 1, parent = "comm")
        entry("comm", "ann", announcement = true)
        assertNull(avatarOf("ann"))
    }

    @Test
    fun chatListCarriesTheFallback() {
        chat("comm", 4, avatar = "/a/comm.jpg")
        chat("ann", 1, parent = "comm")
        entry("comm", "ann", announcement = true)
        val sql = CHAT_LIST.replace("ORDER BY", "AND c.id = 'ann' ORDER BY")
        val shown = db.prepareStatement(sql).use { ps -> ps.executeQuery().use { rs -> if (rs.next()) rs.getString("communityAvatar") else null } }
        assertEquals("/a/comm.jpg", shown)
    }

    private fun chat(id: String, type: Int, parent: String? = null, avatar: String? = null, defaultSub: Boolean = false, caps: String? = null) {
        db.prepareStatement(
            "INSERT INTO conversations (id, type, createdAt, lastActivity, unreadCount, pinned, muted, groupVersion, active, parentId, avatarPath, netDefaultSub, capabilities) " +
                "VALUES (?, ?, 0, 0, 0, 0, 0, 0, 1, ?, ?, ?, ?)",
        ).use { ps ->
            ps.setString(1, id)
            ps.setInt(2, type)
            ps.setString(3, parent)
            ps.setString(4, avatar)
            ps.setInt(5, if (defaultSub) 1 else 0)
            ps.setString(6, caps)
            ps.executeUpdate()
        }
    }

    private fun entry(community: String, group: String, announcement: Boolean) {
        db.prepareStatement(
            "INSERT INTO community_groups (communityId, groupId, name, admins, members, announcement, position) VALUES (?, ?, '', '', 0, ?, 0)",
        ).use { ps ->
            ps.setString(1, community)
            ps.setString(2, group)
            ps.setInt(3, if (announcement) 1 else 0)
            ps.executeUpdate()
        }
    }

    private fun avatarOf(id: String): String? =
        db.prepareStatement("SELECT $COMMUNITY_AVATAR FROM conversations c WHERE c.id = ?").use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }

    private companion object {
        /** Tabellen und Indizes wie Room sie für [version] anlegt (aus der exportierten Schema-Datei). */
        fun createSchema(db: Connection, version: Int) {
            val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$version.json").readText())
            val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
            db.createStatement().use { st ->
                for (e in entities) {
                    val table = e.getValue("tableName").jsonPrimitive.content
                    st.execute(e.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
        }
    }
}
