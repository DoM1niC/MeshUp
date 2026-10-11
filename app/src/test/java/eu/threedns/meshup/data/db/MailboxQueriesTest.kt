package eu.threedns.meshup.data.db

import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.mesh.MailboxState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * Postfach in der Datenbank (echtes SQLite mit dem aktuellen Schema, Abfragen wie in Daos.kt): welche Umschläge abgelegt werden
 * dürfen – jeder höchstens einmal, nie Status, nie von Pseudonymen –, und dass abgelegte für Weckruf und Wachbleiben wie
 * Bestätigungen zählen, solange der Node den Empfänger selbst weckt. Die Pläne laufen über den abdeckenden Index (ohne die Daten).
 */
class MailboxQueriesTest {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite::memory:").also { createSchema(it, DB_VERSION) }

    @After
    fun close() = db.close()

    private val now = 1_000_000L

    private fun envelope(id: String, device: String?, messageId: String?, storedAt: Long, mailbox: Int = 0, own: Boolean = true, recipient: String? = "acct", expiresAt: Long = now + 1000) {
        db.prepareStatement(
            "INSERT INTO envelopes (id, tag, ackHash, createdAt, expiresAt, hops, size, data, own, messageId, recipientKey, storedAt, transmitted, deviceKey, mailbox) " +
                "VALUES (?, 't', 'a', ?, ?, 0, 100, x'00', ?, ?, ?, ?, 0, ?, ?)",
        ).use { ps ->
            ps.setString(1, id)
            ps.setLong(2, storedAt)
            ps.setLong(3, expiresAt)
            ps.setInt(4, if (own) 1 else 0)
            ps.setString(5, messageId)
            ps.setString(6, recipient)
            ps.setLong(7, storedAt)
            ps.setString(8, device)
            ps.setInt(9, mailbox)
            ps.executeUpdate()
        }
    }

    private fun rows(sql: String, vararg args: Any): List<List<Any?>> = db.prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) add((1..rs.metaData.columnCount).map { rs.getObject(it) }) }
        }
    }

    @Test
    fun candidatesAreOwnUndepositedNonStoryEnvelopesOldestFirst() {
        envelope("e1", null, "m1", now - 50)
        envelope("e2", "dev2", Outbox.RECEIPT_TAG, now - 90)
        envelope("e3", null, "m3", now - 10, mailbox = MailboxState.DEPOSITED)
        envelope("e4", null, "m4", now - 10, mailbox = MailboxState.DEPOSITED_SELF_WAKE)
        envelope("e5", null, "m5", now - 10, mailbox = MailboxState.NEVER) // von einem Pseudonym
        envelope("e6", null, "story:abc", now - 10)
        envelope("e7", null, "m7", now - 10, own = false) // für andere zwischengespeichert
        envelope("e8", null, "m8", now - 10, expiresAt = now) // abgelaufen
        envelope("e9", null, "m9", now - 10, recipient = null)
        envelope("e10", "other", "m10", now - 100) // an ein Gerät ohne bekanntes Postfach
        val got = rows(CANDIDATES, now, "acct", "dev2", "devX", 200)
        assertEquals(listOf("e2", "e1"), got.map { it[0] })
        // Gerät: deviceKey, sonst das Konto (Hauptgerät D0 = A).
        assertEquals(listOf("dev2", "acct"), got.map { it[1] })
        // Abgelegt: kein zweites Mal.
        db.createStatement().use { it.executeUpdate("UPDATE envelopes SET mailbox = ${MailboxState.DEPOSITED} WHERE id = 'e1'") }
        assertEquals(listOf("e2"), rows(CANDIDATES, now, "acct", "dev2", "devX", 200).map { it[0] })
    }

    @Test
    fun depositedContentNoLongerWakesWhenTheNodeDoes() {
        envelope("a", "devA", "m1", now - 100, mailbox = MailboxState.DEPOSITED)
        envelope("b", "devB", "m2", now - 100, mailbox = MailboxState.DEPOSITED_SELF_WAKE)
        envelope("c", "devC", "m3", now - 100, mailbox = MailboxState.DEPOSITED)
        envelope("c2", "devC", "m4", now - 5)
        envelope("d", "devD", Outbox.RECEIPT_TAG, now - 50)
        val pending = rows(PENDING_DEVICES).associate { (it[0] as String) to ((it[1] as Number).toInt() to (it[2] as Number).toLong()) }
        // Abgelegt, der Node weckt: wie eine Bestätigung – kein Weckruf, kein Wachbleiben, Tunnel nur nebenbei.
        assertEquals(1 to 0L, pending.getValue("devA"))
        // Der Node kann nicht wecken: die App weckt weiter wie bisher.
        assertEquals(0 to now - 100, pending.getValue("devB"))
        // Neues dazu: weckt wieder (wegen des Neuen).
        assertEquals(0 to now - 5, pending.getValue("devC"))
        assertEquals(1 to 0L, pending.getValue("devD"))
    }

    @Test
    fun pendingMessagesKnowTheyAreInTheMailbox() {
        for (id in listOf("m1", "m2")) {
            db.createStatement().use { st ->
                st.execute(
                    "INSERT INTO messages (id, conversationId, senderKey, outgoing, kind, mediaWidth, mediaHeight, mediaDuration, played, " +
                        "timestamp, sentAt, status, read, deleted) VALUES ('$id', 'c', 'me', 1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0)",
                )
            }
        }
        envelope("x1", null, "m1", now - 10, mailbox = MailboxState.DEPOSITED_SELF_WAKE)
        envelope("x2", null, "m2", now - 10)
        val got = rows(PENDING_MESSAGES).associate { it[0] as String to (it[6] as Number).toInt() }
        assertEquals(mapOf("m1" to 1, "m2" to 0), got)
    }

    @Test
    fun queriesNeverReadTheData() {
        for (sql in listOf(CANDIDATES, PENDING_DEVICES, PENDING_MESSAGES)) {
            val plan = db.prepareStatement("EXPLAIN QUERY PLAN $sql").use { ps ->
                if (sql == CANDIDATES) {
                    ps.setLong(1, now)
                    listOf("a", "b", "c").forEachIndexed { i, d -> ps.setString(2 + i, d) }
                    ps.setInt(5, 200)
                }
                ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(4)) } }
            }
            assertTrue("$sql\n$plan", plan.any { it.contains("USING COVERING INDEX index_envelopes_own_recipientKey_deviceKey_messageId_storedAt_createdAt_expiresAt_transmitted_mailbox_id") })
        }
    }

    private companion object {
        // Wie in Daos.kt (EnvelopeDao.mailboxCandidates, observePendingDevices, observePendingMessages).
        val CANDIDATES = "SELECT id, COALESCE(deviceKey, recipientKey) AS device, recipientKey, messageId, storedAt FROM envelopes " +
            "WHERE own = 1 AND mailbox = 0 AND recipientKey IS NOT NULL AND expiresAt > ? " +
            "AND (messageId IS NULL OR messageId NOT LIKE 'story:%') AND COALESCE(deviceKey, recipientKey) IN (?, ?, ?) " +
            "ORDER BY +storedAt LIMIT ?"
        val PENDING_DEVICES = "SELECT COALESCE(deviceKey, recipientKey) AS device, " +
            "MIN(CASE WHEN messageId = '" + Outbox.RECEIPT_TAG + "' OR mailbox = 1 THEN 1 ELSE 0 END) AS receiptOnly, " +
            "MAX(CASE WHEN messageId = '" + Outbox.RECEIPT_TAG + "' OR mailbox = 1 THEN 0 ELSE storedAt END) AS latest " +
            "FROM envelopes WHERE own = 1 AND recipientKey IS NOT NULL " +
            "AND (messageId IS NULL OR messageId NOT LIKE 'story:%') GROUP BY COALESCE(deviceKey, recipientKey)"
        val PENDING_MESSAGES = """
            SELECT e.messageId AS messageId, m.conversationId AS conversationId, e.recipientKey AS recipientKey,
              MIN(e.createdAt) AS createdAt, MIN(e.expiresAt) AS expiresAt, MAX(e.transmitted) AS transmitted,
              MAX(e.mailbox IN (1, 2)) AS deposited
            FROM envelopes e INNER JOIN messages m ON m.id = e.messageId
            WHERE e.own = 1 AND e.recipientKey IS NOT NULL AND m.deleted = 0
              AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.messageId = e.messageId AND r.recipientKey = e.recipientKey AND r.deliveredAt IS NOT NULL)
            GROUP BY e.messageId, e.recipientKey
        """.trimIndent()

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
