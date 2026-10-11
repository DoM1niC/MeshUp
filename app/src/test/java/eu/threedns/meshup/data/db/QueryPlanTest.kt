package eu.threedns.meshup.data.db

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * Abfragepläne der häufigen Abfragen gegen das aktuelle Schema (aus der exportierten Schema-Datei, echtes SQLite): Sie laufen
 * über die vorgesehenen Indizes statt durch alle Nachrichten bzw. ohne die großen Daten der Umschläge zu lesen. Die Abfragen
 * stehen hier wie in Daos.kt (die Chatliste und die Suche direkt von dort).
 */
class QueryPlanTest {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite::memory:").also { createSchema(it, DB_VERSION) }

    @After
    fun close() = db.close()

    @Test
    fun chatListFindsTheUnreadMentionOverTheUnreadIndex() {
        val plan = plan(CHAT_LIST)
        assertTrue(plan.toString(), plan.any { it.contains("USING INDEX index_messages_conversationId_read_timestamp (conversationId=? AND read=?)") })
        assertFalse(plan.toString(), plan.any { it.matches(Regex("SCAN (m|um)( .*)?")) && !it.contains("INDEX") })
    }

    @Test
    fun unreadPathsUseTheUnreadIndex() {
        for (sql in listOf(
            "SELECT COUNT(*) FROM messages WHERE conversationId = ? AND outgoing = 0 AND read = 0",
            "SELECT EXISTS (SELECT 1 FROM messages WHERE conversationId = ? AND outgoing = 0 AND read = 0)",
            "SELECT id FROM messages WHERE conversationId = ? AND outgoing = 0 AND read = 0 AND kind != 2 ORDER BY timestamp LIMIT 1",
            "SELECT * FROM messages WHERE conversationId = ? AND outgoing = 0 AND read = 0 AND deleted = 0 AND kind != 2 ORDER BY timestamp DESC LIMIT 5",
            "UPDATE messages SET read = 1 WHERE conversationId = ? AND outgoing = 0 AND read = 0",
            "UPDATE messages SET read = 1 WHERE conversationId = ? AND outgoing = 0 AND read = 0 AND timestamp <= ?",
            "UPDATE conversations SET unreadCount = (SELECT COUNT(*) FROM messages WHERE conversationId = ? AND outgoing = 0 AND read = 0) WHERE id = ?",
        )) {
            val plan = plan(sql)
            assertTrue("$sql\n$plan", plan.any { it.contains("index_messages_conversationId_read_timestamp") })
            assertFalse("$sql\n$plan", plan.any { it.contains("TEMP B-TREE") })
        }
        // Alle Ungelesenen: je Chat über den Index, nicht durch alle Nachrichten.
        val total = plan(
            "SELECT COUNT(*) FROM conversations c CROSS JOIN messages m ON m.conversationId = c.id AND m.read = 0 " +
                "WHERE c.muted = 0 AND m.outgoing = 0 AND m.deleted = 0 AND m.kind != 2",
        )
        assertTrue(total.toString(), total.any { it.contains("SEARCH m USING INDEX index_messages_conversationId_read_timestamp") })
    }

    @Test
    fun timelineKeepsItsIndex() {
        val plan = plan("SELECT m.* FROM messages m WHERE m.conversationId = ? ORDER BY m.timestamp DESC LIMIT 150")
        assertTrue(plan.toString(), plan.any { it.contains("index_messages_conversationId_timestamp") })
        assertFalse(plan.toString(), plan.any { it.contains("TEMP B-TREE") })
    }

    @Test
    fun windowedChatFlowsStayInTheWindow() {
        for (sql in listOf(
            "SELECT r.* FROM reactions r INNER JOIN messages m ON m.id = r.messageId WHERE m.conversationId = ? AND m.timestamp >= ? ORDER BY r.at",
            "SELECT p.* FROM polls p INNER JOIN messages m ON m.id = p.messageId WHERE m.conversationId = ? AND m.timestamp >= ?",
            "SELECT v.* FROM poll_votes v INNER JOIN messages m ON m.id = v.messageId WHERE m.conversationId = ? AND m.timestamp >= ? ORDER BY v.at",
            "SELECT fileId FROM files WHERE fileId IN (SELECT fileId FROM messages WHERE conversationId = ? AND timestamp >= ? AND fileId IS NOT NULL)",
            "UPDATE messages SET replyToId = ? WHERE conversationId = ? AND timestamp >= ? AND replyToId = ?",
        )) {
            val plan = plan(sql)
            assertTrue("$sql\n$plan", plan.any { it.contains("index_messages_conversationId_timestamp (conversationId=? AND timestamp>?)") })
        }
    }

    @Test
    fun maintenanceQueriesUseTheirIndexes() {
        mapOf(
            "SELECT id FROM messages WHERE expiresAt > 0 AND expiresAt <= ?" to "index_messages_expiresAt",
            "SELECT DISTINCT fileId FROM messages WHERE fileId IN (?, ?)" to "index_messages_fileId",
            "SELECT * FROM messages WHERE kind = 3 AND fileId = ? AND mediaPath IS NULL AND deleted = 0" to "index_messages_fileId",
            "SELECT * FROM messages WHERE kind = 3 AND fileId >= '' AND mediaPath IS NULL AND deleted = 0" to "index_messages_fileId",
            "SELECT * FROM messages WHERE outgoing = 1 AND kind = 6 AND deleted = 0 AND liveUntil > 0 ORDER BY timestamp DESC" to "index_messages_liveUntil",
            "SELECT m.* FROM messages m JOIN conversations c ON c.id = m.conversationId WHERE m.kind = 6 AND m.deleted = 0 AND m.liveUntil > ? " +
                "AND m.latitude IS NOT NULL ORDER BY m.locationUpdatedAt DESC" to "index_messages_liveUntil",
        ).forEach { (sql, index) ->
            val plan = plan(sql)
            assertTrue("$sql\n$plan", plan.any { it.contains(index) })
        }
    }

    @Test
    fun scansThatStayScansAvoidTheSparseIndexes() {
        // Fast alle Nachrichten haben expiresAt = 0 bzw. keine Datei: über diese Indizes wäre es langsamer als der Lauf.
        val gap = plan(
            "SELECT m.id FROM messages m INNER JOIN conversations c ON c.id = m.conversationId WHERE m.sentAt BETWEEN ? AND ? " +
                "AND m.kind NOT IN (2, 4) AND c.selfKey IS NULL AND c.type IN (0, 1) AND (+m.expiresAt = 0 OR +m.expiresAt > ?)",
        )
        assertFalse(gap.toString(), gap.any { it.contains("index_messages_expiresAt") })
        val missing = plan(
            "SELECT id FROM messages WHERE deleted = 0 AND viewOnce = 0 AND +fileId IS NULL " +
                "AND ((kind = 1 AND substr(mediaPath, -3) = ?) OR (kind = 3 AND mediaPath IS NULL)) ORDER BY timestamp DESC",
        )
        assertFalse(missing.toString(), missing.any { it.contains("index_messages_fileId") })
    }

    @Test
    fun envelopeQueriesNeverReadTheData() {
        listOf(
            "SELECT COUNT(*) AS count, COALESCE(SUM(size), 0) AS bytes FROM envelopes WHERE own = 0",
            "SELECT COUNT(*) FROM envelopes WHERE own = 1",
            "SELECT COALESCE(deviceKey, recipientKey) AS device, MIN(CASE WHEN messageId = 'receipt' OR mailbox = 1 THEN 1 ELSE 0 END), " +
                "MAX(CASE WHEN messageId = 'receipt' OR mailbox = 1 THEN 0 ELSE storedAt END) FROM envelopes WHERE own = 1 AND recipientKey IS NOT NULL " +
                "AND (messageId IS NULL OR messageId NOT LIKE 'story:%') GROUP BY COALESCE(deviceKey, recipientKey)",
            "SELECT id, COALESCE(deviceKey, recipientKey) AS device, recipientKey, messageId, storedAt FROM envelopes " +
                "WHERE own = 1 AND mailbox = 0 AND recipientKey IS NOT NULL AND expiresAt > 5 " +
                "AND (messageId IS NULL OR messageId NOT LIKE 'story:%') AND COALESCE(deviceKey, recipientKey) IN ('a', 'b') " +
                "ORDER BY +storedAt LIMIT 200",
            "SELECT id, tag, receivedFrom, own FROM envelopes WHERE expiresAt > ? ORDER BY createdAt",
            "SELECT COUNT(*) FROM envelopes e WHERE e.own = 1 AND (e.messageId IS NULL)",
            "SELECT e.messageId, e.recipientKey, MIN(e.createdAt), MIN(e.expiresAt), MAX(e.transmitted), MAX(e.mailbox IN (1, 2)) FROM envelopes e " +
                "WHERE e.own = 1 AND e.recipientKey IS NOT NULL GROUP BY e.messageId, e.recipientKey",
        ).forEach { sql ->
            val plan = plan(sql)
            assertTrue("$sql\n$plan", plan.any { it.contains("USING COVERING INDEX") })
        }
        val oldest = plan("SELECT id FROM envelopes WHERE own = 0 ORDER BY storedAt LIMIT 20")
        assertTrue(oldest.toString(), oldest.any { it.contains("index_envelopes_own_storedAt_size") })
        assertFalse(oldest.toString(), oldest.any { it.contains("TEMP B-TREE") })
    }

    @Test
    fun threadQueriesUseTheThreadIndex() {
        // Threads (data.Threads): Haupt-Timeline, ein Thread und die Zusammenfassungen je Wurzel über (conversationId, threadRootId,
        // timestamp) – ohne Sortieren und ohne Lauf durch alle Nachrichten.
        for (sql in listOf(
            MESSAGE_ROWS + "WHERE m.conversationId = :conversationId AND m.threadRootId IS NULL ORDER BY m.timestamp DESC LIMIT 150",
            MESSAGE_ROWS + "WHERE m.conversationId = :conversationId AND m.threadRootId = :root ORDER BY m.timestamp DESC LIMIT 150",
            "SELECT id FROM messages WHERE conversationId = ? AND threadRootId = ? AND kind != 2 AND (outgoing = 0 OR sentAt > 0) ORDER BY timestamp DESC LIMIT 1",
            "UPDATE messages SET threadRootId = ? WHERE conversationId = ? AND threadRootId = ? AND timestamp >= ?",
        )) {
            val plan = plan(sql)
            assertTrue("$sql\n$plan", plan.any { it.contains("SEARCH m USING INDEX index_messages_conversationId_threadRootId_timestamp") || it.contains("USING INDEX index_messages_conversationId_threadRootId_timestamp") })
            assertFalse("$sql\n$plan", plan.any { it.contains("TEMP B-TREE") })
        }
        val summaries = plan(THREAD_SUMMARIES)
        assertTrue(summaries.toString(), summaries.any { it.contains("t USING") && it.contains("index_messages_conversationId_threadRootId_timestamp") })
        assertFalse(summaries.toString(), summaries.any { it.contains("TEMP B-TREE FOR GROUP BY") })
        assertFalse(summaries.toString(), summaries.any { it.matches(Regex("SCAN (t|r)( .*)?")) && !it.contains("INDEX") })
        // Lesen je Timeline bleibt beim Index der Ungelesenen.
        for (sql in listOf(
            "SELECT * FROM messages WHERE conversationId = ? AND outgoing = 0 AND read = 0 AND threadRootId IS NULL",
            "UPDATE messages SET read = 1 WHERE conversationId = ? AND outgoing = 0 AND read = 0 AND (threadRootId = ? OR id = ?)",
        )) {
            val plan = plan(sql)
            assertTrue("$sql\n$plan", plan.any { it.contains("index_messages_conversationId_read_timestamp") || it.contains("index_messages_conversationId_threadRootId_timestamp") })
        }
    }

    @Test
    fun searchStillWorksWithTheSchema() {
        // Die Suche läuft durch alle Nachrichten (LIKE mit führendem %) – hier nur, dass sie sich übersetzen lässt.
        plan("SELECT m.id FROM messages m WHERE m.deleted = 0 AND $TEXT_MATCH ORDER BY m.timestamp DESC LIMIT 100")
    }

    private fun plan(sql: String): List<String> = db.prepareStatement("EXPLAIN QUERY PLAN $sql").use { ps ->
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(4)) } }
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
                    e["indices"]?.jsonArray?.forEach { i ->
                        st.execute(i.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                    }
                }
            }
        }
    }
}
