package eu.threedns.meshup.data.db

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * Blaues Mikrofon in der Chatliste ([LAST_HEARD_VOICE]) gegen das echte Schema: nur die letzte Nachricht eines Chats, nur
 * eigene Sprachnachrichten – Einzelchats und Gruppen, sobald alle Bestätigungen „abgespielt“ sagen (Rundnachrichten über die
 * Kopien), Netz-Gruppen erst, wenn alle Mitglieder abgespielt haben, die beim Senden dabei waren.
 */
class LastHeardVoiceSqlTest {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite::memory:").also { createSchema(it) }

    @After
    fun close() = db.close()

    private fun exec(sql: String, vararg args: Any?) = db.prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeUpdate()
    }

    private fun chat(id: String, type: Int = ConversationType.DIRECT, peerKey: String? = "peer") = exec(
        "INSERT INTO conversations (id, type, peerKey, createdAt, lastActivity, unreadCount, pinned, muted, groupVersion, active) " +
            "VALUES (?, ?, ?, 0, 0, 0, 0, 0, 0, 1)",
        id, type, peerKey,
    )

    /** Nachricht in [chat], danach dessen letzte. */
    private fun message(
        id: String,
        chat: String,
        timestamp: Long = 100,
        outgoing: Boolean = true,
        kind: Int = MessageKind.VOICE,
        broadcastId: String? = null,
    ) {
        exec(
            "INSERT INTO messages (id, conversationId, senderKey, outgoing, kind, text, mediaWidth, mediaHeight, mediaDuration, played, " +
                "timestamp, sentAt, status, read, deleted, expiresAt, broadcastId) VALUES (?, ?, 'me', ?, ?, '', 0, 0, 4000, 0, ?, ?, 3, 1, 0, 0, ?)",
            id, chat, if (outgoing) 1 else 0, kind, timestamp, timestamp, broadcastId,
        )
        exec("UPDATE conversations SET lastMessageId = ? WHERE id = ?", id, chat)
    }

    private fun member(chat: String, key: String, joinedAt: Long = 0) =
        exec("INSERT INTO group_members (groupId, memberKey, name, admin, anonymous, joinedAt) VALUES (?, ?, ?, 0, 0, ?)", chat, key, key, joinedAt)

    private fun receipt(messageId: String, reader: String, opened: Long? = null) =
        exec("INSERT INTO receipts (messageId, recipientKey, readAt, openedAt) VALUES (?, ?, 10, ?)", messageId, reader, opened)

    private fun heard(excluded: List<String> = listOf("me", "x:own2")): Set<String> {
        val sql = LAST_HEARD_VOICE.replace(":excluded", excluded.joinToString { "'$it'" })
        return db.createStatement().use { st -> st.executeQuery(sql).use { rs -> buildSet { while (rs.next()) add(rs.getString(1)) } } }
    }

    @Test
    fun directChatBlueOncePlayed() {
        chat("d")
        message("v1", "d")
        assertEquals(emptySet<String>(), heard())
        // Nur gelesen: grau.
        receipt("v1", "peer")
        assertEquals(emptySet<String>(), heard())
        exec("UPDATE receipts SET openedAt = 120 WHERE messageId = 'v1'")
        assertEquals(setOf("v1"), heard())
        // Danach etwas anderes geschrieben: Die Vorschau zeigt kein Mikrofon mehr.
        message("t1", "d", timestamp = 200, kind = MessageKind.TEXT)
        assertEquals(emptySet<String>(), heard())
    }

    @Test
    fun onlyOwnVoiceMessages() {
        chat("a")
        chat("b")
        message("in", "a", outgoing = false)
        message("txt", "b", kind = MessageKind.TEXT)
        receipt("in", "peer", opened = 120)
        receipt("txt", "peer", opened = 120)
        assertEquals(emptySet<String>(), heard())
    }

    @Test
    fun groupNeedsEveryReceipt() {
        chat("g", type = ConversationType.GROUP, peerKey = null)
        message("v1", "g")
        receipt("v1", "anna", opened = 120)
        receipt("v1", "ben")
        assertEquals(emptySet<String>(), heard())
        exec("UPDATE receipts SET openedAt = 130 WHERE messageId = 'v1' AND recipientKey = 'ben'")
        assertEquals(setOf("v1"), heard())
    }

    @Test
    fun broadcastCountsItsCopies() {
        chat("bc", type = ConversationType.BROADCAST, peerKey = null)
        chat("da", peerKey = "anna")
        chat("db", peerKey = "ben")
        message("v1", "bc")
        message("v1a", "da", broadcastId = "v1")
        message("v1b", "db", broadcastId = "v1")
        receipt("v1a", "anna", opened = 120)
        receipt("v1b", "ben")
        assertEquals(setOf("v1a"), heard())
        exec("UPDATE receipts SET openedAt = 130 WHERE messageId = 'v1b'")
        assertEquals(setOf("v1", "v1a", "v1b"), heard())
    }

    @Test
    fun netGroupNeedsEveryMemberWhoWasThere() {
        chat("ng", type = ConversationType.NETWORK, peerKey = null)
        listOf("me", "x:anna", "x:ben", "x:own2").forEach { member("ng", it) }
        member("ng", "x:carl", joinedAt = 500) // erst nach der Nachricht beigetreten
        message("v1", "ng")
        // Ben hat noch gar nichts gemeldet: grau.
        receipt("v1", "x:anna", opened = 120)
        assertEquals(emptySet<String>(), heard())
        // Ben abgespielt: blau – man selbst, die eigene weitere Nummer und Carl zählen nicht.
        receipt("v1", "x:ben", opened = 130)
        assertEquals(setOf("v1"), heard())
    }

    @Test
    fun netChatsWithoutKnownMembersOrOneToOne() {
        chat("ng", type = ConversationType.NETWORK, peerKey = null)
        chat("nd", type = ConversationType.NETWORK, peerKey = "x:anna")
        message("v1", "ng")
        message("v2", "nd")
        receipt("v1", "x:anna", opened = 120)
        receipt("v2", "x:anna", opened = 120)
        assertEquals(setOf("v1", "v2"), heard())
    }

    private fun createSchema(db: Connection) {
        val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$DB_VERSION.json").readText())
        val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        db.createStatement().use { st ->
            for (e in entities) {
                val table = e.getValue("tableName").jsonPrimitive.content
                st.execute(e.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
    }
}
