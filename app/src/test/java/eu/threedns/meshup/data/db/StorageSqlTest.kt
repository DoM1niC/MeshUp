package eu.threedns.meshup.data.db

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

/**
 * Abfragen von „Chat exportieren“ und „Speicher verwalten“ (StorageDao) gegen das echte Schema (exportierte Schema-Datei,
 * echtes SQLite): Seiten des Exports lückenlos und in Reihenfolge, Namen und Dateistand wie erwartet, Verweise und das
 * Zurücksetzen einer Datei – und die Abfragen eines Chats laufen über den Index.
 */
class StorageSqlTest {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite::memory:").also { createSchema(it) }

    @After
    fun close() = db.close()

    private fun exec(sql: String, vararg args: Any?) = db.prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeUpdate()
    }

    private fun message(
        id: String,
        chat: String = "c1",
        timestamp: Long,
        sender: String = "k1",
        kind: Int = MessageKind.TEXT,
        mediaPath: String? = null,
        fileId: String? = null,
        expiresAt: Long = 0,
        deleted: Boolean = false,
    ) = exec(
        "INSERT INTO messages (id, conversationId, senderKey, outgoing, kind, text, mediaPath, mediaWidth, mediaHeight, mediaDuration, played, " +
            "fileId, timestamp, sentAt, status, read, deleted, expiresAt) VALUES (?, ?, ?, 0, ?, ?, ?, 0, 0, 0, 0, ?, ?, ?, 3, 1, ?, ?)",
        id, chat, sender, kind, "Text $id", mediaPath, fileId, timestamp, timestamp, if (deleted) 1 else 0, expiresAt,
    )

    private fun file(id: String, complete: Boolean, own: Boolean, size: Long = 1000) = exec(
        "INSERT INTO files (fileId, messageId, name, mime, size, chunkSize, chunkCount, key, hashes, have, haveCount, path, complete, wanted, own, createdAt) " +
            "VALUES (?, NULL, ?, 'video/mp4', ?, 256, 4, X'00', X'00', X'0f', 4, '/f/files/x.bin', ?, 1, ?, 0)",
        id, "$id.mp4", size, if (complete) 1 else 0, if (own) 1 else 0,
    )

    /** Room-Parameter (:name) der Reihe nach binden – gleiche Namen sind in SQLite derselbe Parameter. */
    private fun <T> query(sql: String, params: Map<String, Any?>, read: (ResultSet) -> T): List<T> {
        val names = Regex(":(\\w+)").findAll(sql).map { it.groupValues[1] }.distinct().toList()
        return db.prepareStatement(sql).use { ps ->
            names.forEachIndexed { i, n -> ps.setObject(i + 1, params.getValue(n)) }
            ps.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
        }
    }

    private fun page(afterTime: Long, afterId: String, now: Long = 10_000, limit: Int = 500) =
        query(EXPORT_PAGE, mapOf("conversationId" to "c1", "afterTime" to afterTime, "afterId" to afterId, "now" to now, "limit" to limit)) {
            it.getString("id") to it.getLong("timestamp")
        }

    @Test
    fun exportPagesAreCompleteAndInOrder() {
        // 1200 Nachrichten, viele mit gleicher Zeit (Gleichstand nach ID), dazu ein anderer Chat und Abgelaufenes.
        for (i in 0 until 1200) message("m%04d".format(1199 - i), timestamp = (i / 7).toLong())
        message("other", chat = "c2", timestamp = 5)
        message("expired", timestamp = 50, expiresAt = 9_000)
        message("later", timestamp = 50, expiresAt = 20_000)
        val seen = ArrayList<Pair<String, Long>>()
        var afterTime = Long.MIN_VALUE
        var afterId = ""
        var pages = 0
        while (true) {
            val rows = page(afterTime, afterId)
            pages++
            seen += rows
            if (rows.size < 500) break
            afterTime = rows.last().second
            afterId = rows.last().first
        }
        assertEquals(3, pages)
        assertEquals(1201, seen.size)
        assertEquals(seen.map { it.first }.toSet().size, seen.size)
        assertEquals(seen.sortedWith(compareBy<Pair<String, Long>> { it.second }.thenBy { it.first }), seen)
        assertTrue(seen.none { it.first == "other" || it.first == "expired" })
        assertTrue(seen.any { it.first == "later" })
    }

    @Test
    fun exportNamesAndFileState() {
        exec("INSERT INTO contacts (`key`, name, alias, about, profileVersion, saved, verified, blocked, lastSeen, createdAt, profileSentVersion) VALUES ('k1', 'Anna', 'Mama', '', 0, 1, 0, 0, 0, 0, 0)")
        exec("INSERT INTO group_members (groupId, memberKey, name, admin, anonymous) VALUES ('c1', 'k1', 'Anna B.', 0, 0)")
        exec("INSERT INTO group_members (groupId, memberKey, name, admin, anonymous) VALUES ('c1', 'k2', 'Ben', 0, 1)")
        file("f1", complete = true, own = false)
        file("f2", complete = false, own = true)
        file("f3", complete = false, own = false)
        message("a", timestamp = 1, sender = "k1", kind = MessageKind.FILE, fileId = "f1")
        message("b", timestamp = 2, sender = "k2", kind = MessageKind.FILE, fileId = "f2")
        message("c", timestamp = 3, sender = "k2", kind = MessageKind.FILE, fileId = "f3")
        message("d", timestamp = 4, sender = "k3")
        val rows = query(EXPORT_PAGE, mapOf("conversationId" to "c1", "afterTime" to Long.MIN_VALUE, "afterId" to "", "now" to 0L, "limit" to 10)) { rs ->
            listOf(rs.getString("id"), rs.getString("senderName"), rs.getString("memberName"), rs.getString("fileName"), rs.getObject("fileReady")?.toString())
        }
        // Spitzname des Kontakts im Chat, im anonymen Fall zählt nur der Name in der Gruppe.
        assertEquals(listOf("a", "Mama", "Anna B.", "f1.mp4", "1"), rows[0])
        assertEquals(listOf("b", "Ben", "Ben", "f2.mp4", "1"), rows[1])
        assertEquals(listOf("c", "Ben", "Ben", "f3.mp4", "0"), rows[2])
        assertEquals(listOf("d", null, null, null, null), rows[3])
    }

    @Test
    fun exportEstimatesAndStorageRows() {
        file("f1", complete = true, own = false, size = 5000)
        file("f2", complete = false, own = false, size = 7000)
        message("a", timestamp = 1, kind = MessageKind.FILE, fileId = "f1", mediaPath = "/f/media/t_thumb.jpg")
        message("b", timestamp = 2, kind = MessageKind.FILE, fileId = "f2")
        message("c", timestamp = 3, kind = MessageKind.IMAGE, mediaPath = "/f/media/a.jpg")
        message("d", timestamp = 4, kind = MessageKind.IMAGE, mediaPath = "/f/media/gone.jpg", deleted = true)
        val bytes = query(EXPORT_FILE_BYTES, mapOf("conversationId" to "c1")) { it.getLong(1) }.single()
        assertEquals(5000L, bytes)
        val inline = query(EXPORT_INLINE_PATHS, mapOf("conversationId" to "c1")) { it.getString(1) }
        assertEquals(listOf("/f/media/a.jpg"), inline)
        val storage = query(STORAGE_ROWS_OF_CHAT, mapOf("conversationId" to "c1")) { it.getString("id") to it.getObject("fileHave") }
        assertEquals(listOf("a", "b", "c"), storage.map { it.first }.sorted())
        assertEquals(3, query(STORAGE_ROWS, emptyMap()) { it.getString("id") }.size)
    }

    @Test
    fun referencesAndResettingAFile() {
        message("a", timestamp = 1, kind = MessageKind.IMAGE, mediaPath = "/f/media/a.jpg")
        exec(
            "INSERT INTO stories (id, authorKey, kind, background, font, mediaPath, width, height, durationMs, createdAt, sentAt, expiresAt, viewed) " +
                "VALUES ('s1', 'me', 0, 0, 0, '/f/media/s.jpg', 0, 0, 0, 0, 0, 0, 0)",
        )
        val sql = STILL_REFERENCED.replace(":paths", "'/f/media/a.jpg', '/f/media/s.jpg', '/f/media/free.jpg'")
        val still = query(sql, emptyMap()) { it.getString(1) }.toSet()
        assertEquals(setOf("/f/media/a.jpg", "/f/media/s.jpg"), still)

        file("f1", complete = true, own = true)
        exec("UPDATE files SET have = X'', haveCount = 0, complete = 0, wanted = 0, own = 0 WHERE fileId = ?", "f1")
        val state = query("SELECT length(have), haveCount, complete, wanted, own FROM files WHERE fileId = 'f1'", emptyMap()) { rs ->
            (1..5).map { rs.getInt(it) }
        }.single()
        assertEquals(listOf(0, 0, 0, 0, 0), state)
    }

    private fun feedPost(
        author: String,
        id: String,
        mediaPath: String? = null,
        linkImagePath: String? = null,
        moreMedia: String? = null,
        fileId: String? = null,
        replyAuthor: String? = null,
    ) = exec(
        "INSERT INTO feed_posts (authorKey, id, at, receivedAt, text, mediaPath, linkImagePath, moreMedia, fileId, replyAuthor, replyId) VALUES (?, ?, 1, 1, 'Text', ?, ?, ?, ?, ?, ?)",
        author, id, mediaPath, linkImagePath, moreMedia, fileId, replyAuthor, replyAuthor?.let { "p" },
    )

    @Test
    fun feedMediaAndWhatDeletingRemoves() {
        file("f1", complete = true, own = false, size = 8000)
        file("f2", complete = false, own = false, size = 4000)
        exec("UPDATE files SET haveCount = 1 WHERE fileId = 'f2'")
        feedPost("me", "own", mediaPath = "/f/media/own.jpg")
        feedPost("me", "text")
        feedPost("anna", "photo", mediaPath = "/f/media/a.jpg", moreMedia = "/f/media/a-2.jpg|8|6")
        feedPost("anna", "video", mediaPath = "/f/media/v_thumb.jpg", fileId = "f1")
        feedPost("anna", "half", fileId = "f2")
        feedPost("anna", "link", linkImagePath = "/f/media/l_link.jpg")
        feedPost("anna", "plain")
        feedPost("anna", "comment-on-mine", mediaPath = "/f/media/c.jpg", replyAuthor = "me")
        feedPost("ben", "comment-on-anna", mediaPath = "/f/media/d.jpg", replyAuthor = "anna")

        // Nur Beiträge mit Dateien; die Bytes der P2P-Datei anteilig zu den vorhandenen Blöcken.
        val media = query(FEED_MEDIA, emptyMap()) { rs -> rs.getString("authorKey") to rs.getObject("fileBytes")?.let { (it as Number).toLong() } }
        assertEquals(7, media.size)
        assertEquals(setOf(8000L, 1000L), media.mapNotNull { it.second }.toSet())
        // Löschen trifft Beiträge anderer mit Medien – nicht eigene, nicht Kommentare unter eigenen, nichts ohne Medien.
        val foreign = query(FEED_FOREIGN_WITH_MEDIA, mapOf("me" to "me")) { it.getString("id") }.toSet()
        assertEquals(setOf("photo", "video", "half", "link", "comment-on-anna"), foreign)
        // Fotos in hoher Qualität: Der Beitrag zählt als „mit Medien“, die Bytes seiner Bild-Dateien anteilig (Videos nicht hier).
        exec("UPDATE feed_posts SET photoFiles = 'f3' WHERE id = 'plain'")
        file("f3", complete = true, own = false, size = 6000)
        exec("UPDATE files SET messageId = 'feed:plain', mime = 'image/jpeg' WHERE fileId = 'f3'")
        exec("UPDATE files SET messageId = 'feed:video' WHERE fileId = 'f1'")
        assertEquals(8, query(FEED_MEDIA, emptyMap()) { it.getString("photoFiles") }.size)
        assertEquals(listOf("f3" to 6000L), query(FEED_PHOTO_BYTES, emptyMap()) { it.getString("fileId") to it.getLong("bytes") })
        assertTrue("plain" in query(FEED_FOREIGN_WITH_MEDIA, mapOf("me" to "me")) { it.getString("id") })
        // Bilder der Beiträge gelten als benutzt (Fotos in Chats mit demselben Pfad blieben sonst nicht liegen).
        val sql = STILL_REFERENCED.replace(":paths", "'/f/media/own.jpg', '/f/media/l_link.jpg', '/f/media/free.jpg'")
        assertEquals(setOf("/f/media/own.jpg", "/f/media/l_link.jpg"), query(sql, emptyMap()) { it.getString(1) }.toSet())
    }

    @Test
    fun chatQueriesUseTheirIndex() {
        for (sql in listOf(EXPORT_PAGE, STORAGE_ROWS_OF_CHAT, EXPORT_INLINE_PATHS, "SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId")) {
            val plan = db.prepareStatement("EXPLAIN QUERY PLAN $sql").use { ps ->
                ps.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getString(4)) } }
            }
            assertTrue("$sql\n$plan", plan.any { it.contains("index_messages_conversationId") })
            assertFalse("$sql\n$plan", plan.any { it.matches(Regex("SCAN m( .*)?")) && !it.contains("INDEX") })
        }
    }

    @Test
    fun noFileMeansNullReady() {
        message("a", timestamp = 1)
        val ready = query(EXPORT_PAGE, mapOf("conversationId" to "c1", "afterTime" to Long.MIN_VALUE, "afterId" to "", "now" to 0L, "limit" to 10)) {
            it.getObject("fileReady")
        }
        assertNull(ready.single())
    }

    /** Tabellen und Indizes wie Room sie für die aktuelle Version anlegt (aus der exportierten Schema-Datei). */
    private fun createSchema(db: Connection) {
        val json = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$DB_VERSION.json").readText())
        val entities = json.jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        db.createStatement().use { st ->
            for (e in entities) {
                val table = e.getValue("tableName").jsonPrimitive.content
                st.execute(e.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                e["indices"]?.jsonArray?.forEach { i -> st.execute(i.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)) }
            }
        }
    }
}
