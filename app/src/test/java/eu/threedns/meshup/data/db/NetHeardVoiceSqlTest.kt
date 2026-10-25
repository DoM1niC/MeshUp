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
 * Blaues Mikrofon in einer Netz-Gruppe (Bridge-Link 1.20, [NET_HEARD_VOICE]) gegen das echte Schema: Bestätigungen gibt es nur
 * von denen, die etwas gemeldet haben – blau erst, wenn alle Mitglieder abgespielt haben, die beim Senden schon dabei waren,
 * ohne einen selbst und eigene weitere Nummern. Ohne bekannte Mitglieder genügt einer.
 */
class NetHeardVoiceSqlTest {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite::memory:").also { createSchema(it) }

    @After
    fun close() = db.close()

    private fun exec(sql: String, vararg args: Any?) = db.prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeUpdate()
    }

    private fun voice(id: String, timestamp: Long, chat: String = "g", outgoing: Boolean = true, kind: Int = MessageKind.VOICE) = exec(
        "INSERT INTO messages (id, conversationId, senderKey, outgoing, kind, text, mediaWidth, mediaHeight, mediaDuration, played, " +
            "timestamp, sentAt, status, read, deleted, expiresAt) VALUES (?, ?, 'me', ?, ?, '', 0, 0, 4000, 0, ?, ?, 3, 1, 0, 0)",
        id, chat, if (outgoing) 1 else 0, kind, timestamp, timestamp,
    )

    private fun member(key: String, joinedAt: Long = 0, chat: String = "g") =
        exec("INSERT INTO group_members (groupId, memberKey, name, admin, anonymous, joinedAt) VALUES (?, ?, ?, 0, 0, ?)", chat, key, key, joinedAt)

    private fun receipt(messageId: String, reader: String, read: Long? = 10, opened: Long? = null) =
        exec("INSERT INTO receipts (messageId, recipientKey, readAt, openedAt) VALUES (?, ?, ?, ?)", messageId, reader, read, opened)

    private fun heard(since: Long = Long.MIN_VALUE, excluded: List<String> = listOf("me", "x:own2")): Set<String> {
        val sql = NET_HEARD_VOICE.replace(":excluded", excluded.joinToString { "'$it'" })
            .replace(":conversationId", "'g'").replace(":since", since.toString())
        return db.createStatement().use { st -> st.executeQuery(sql).use { rs -> buildSet { while (rs.next()) add(rs.getString(1)) } } }
    }

    @Test
    fun blueOnlyWhenEveryMemberPlayed() {
        listOf("me", "x:anna", "x:ben", "x:own2").forEach { member(it) }
        voice("v1", timestamp = 100)
        // Anna hat abgespielt, Ben noch gar nichts gemeldet – noch grau (die alte Abfrage über die vorhandenen Zeilen wäre blau).
        receipt("v1", "x:anna", opened = 120)
        assertEquals(emptySet<String>(), heard())
        // Ben nur gelesen: weiter grau.
        receipt("v1", "x:ben")
        assertEquals(emptySet<String>(), heard())
        // Ben abgespielt: blau – man selbst und die eigene weitere Nummer zählen nicht.
        exec("UPDATE receipts SET openedAt = 130 WHERE messageId = 'v1' AND recipientKey = 'x:ben'")
        assertEquals(setOf("v1"), heard())
    }

    @Test
    fun laterMembersAndOtherMessagesDoNotCount() {
        member("x:anna")
        member("x:carl", joinedAt = 500) // erst nach der Nachricht beigetreten
        voice("v1", timestamp = 100)
        voice("v2", timestamp = 600)
        voice("in", timestamp = 110, outgoing = false)
        voice("txt", timestamp = 120, kind = MessageKind.TEXT)
        receipt("v1", "x:anna", opened = 150)
        receipt("v2", "x:anna", opened = 650)
        receipt("in", "x:anna", opened = 150)
        receipt("txt", "x:anna", opened = 150)
        // v1: Carl kam später dazu – blau; v2: Carl war dabei und hat nicht abgespielt – grau.
        assertEquals(setOf("v1"), heard())
        assertEquals(emptySet<String>(), heard(since = 200))
    }

    @Test
    fun withoutKnownMembersOnePlayerSuffices() {
        voice("v1", timestamp = 100)
        voice("v2", timestamp = 200)
        receipt("v1", "x:anna", opened = 150)
        receipt("v2", "x:anna")
        assertEquals(setOf("v1"), heard())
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
