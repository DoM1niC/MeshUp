package eu.threedns.meshup.devices

import eu.threedns.meshup.data.db.DB_VERSION
import eu.threedns.meshup.data.db.FeedFollowState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * Feed in der Kopplungsdatei (docs/feeds.md, „Mehrere Geräte“) gegen das echte Schema: Was die Bereinigung des Schnappschusses
 * (PairingArchive.feedCleanup, danach CLEANUP) einem neuen eigenen Gerät lässt – alles Eigene samt Kommentaren und Reaktionen,
 * wem ich folge und wer mir folgt, die neuesten Beiträge der Zeitleiste – und welche Dateien mitkommen.
 */
class PairingFeedTest {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite::memory:").also { createSchema(it) }

    private val me = "a".repeat(64)
    private val anna = "b".repeat(64)
    private val ben = "c".repeat(64)
    private val now = 1_800_000_000_000L

    @After
    fun close() = db.close()

    private fun exec(sql: String, vararg args: Any?) = db.prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeUpdate()
    }

    private fun <T> query(sql: String, vararg args: Any?, read: (java.sql.ResultSet) -> T): List<T> = db.prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
    }

    private fun post(
        author: String,
        id: String,
        at: Long,
        reply: Pair<String, String>? = null,
        boost: Pair<String, String>? = null,
        fileId: String? = null,
        mediaPath: String? = null,
    ) = exec(
        "INSERT INTO feed_posts (authorKey, id, at, receivedAt, text, replyAuthor, replyId, boostAuthor, boostId, fileId, mediaPath, auth) VALUES (?, ?, ?, ?, 'Text', ?, ?, ?, ?, ?, ?, X'01')",
        author, id, at, at, reply?.first, reply?.second, boost?.first, boost?.second, fileId, mediaPath,
    )

    private fun file(id: String, messageId: String?, mime: String = "video/mp4") = exec(
        "INSERT INTO files (fileId, messageId, name, mime, size, chunkSize, chunkCount, key, hashes, have, haveCount, path, complete, wanted, own, createdAt) " +
            "VALUES (?, ?, 'x', ?, 1000, 256, 4, X'00', X'00', X'0f', 4, '/f/files/x.bin', 1, 1, 0, 0)",
        id, messageId, mime,
    )

    private fun message(id: String, fileId: String?) = exec(
        "INSERT INTO messages (id, conversationId, senderKey, outgoing, kind, mediaWidth, mediaHeight, mediaDuration, played, fileId, timestamp, sentAt, status, read, deleted, expiresAt) " +
            "VALUES (?, 'c1', 'k1', 0, 2, 0, 0, 0, 0, ?, 1, 1, 3, 1, 0, 0)",
        id, fileId,
    )

    /** Bereinigung wie PairingArchive.cleanSnapshot: erst der Feed, dann CLEANUP (`?` = jetzt). */
    private fun clean(limit: Int) {
        for ((statement, args) in PairingArchive.feedCleanup(me, limit)) exec(statement, *args)
        for (statement in PairingArchive.CLEANUP) {
            if (statement.contains('?')) exec(statement, now, now) else exec(statement)
        }
    }

    private fun ids(where: String = "1"): Set<String> = query("SELECT id FROM feed_posts WHERE $where") { it.getString(1) }.toSet()

    @Test
    fun `eigene Beiträge samt Kommentaren und die neuesten der Zeitleiste kommen mit`() {
        // Eigenes: Beitrag mit Video, eigener Kommentar unter einem alten fremden Beitrag, geteiltes Abbild.
        post(me, "own1", at = 10, fileId = "f-own")
        post(me, "own-comment", at = 11, reply = anna to "t000")
        post(me, "own-boost", at = 12, boost = ben to "orig")
        file("f-own", "feed:own1")
        // Unter dem eigenen Beitrag: Kommentar und Reaktionen anderer.
        post(anna, "c-on-own", at = 13, reply = me to "own1")
        exec("INSERT INTO feed_likes (postId, likerKey, liked, at, emoji) VALUES ('own1', ?, 1, 14, '❤️')", anna)
        exec("INSERT INTO feed_likes (postId, likerKey, liked, at, emoji) VALUES ('own1', ?, 1, 15, '👍')", ben)
        // Zeitleiste: 130 Beiträge von Anna, t000 der älteste. Zwei mit Video – eines fällt mit seinem Beitrag weg.
        for (i in 0 until 130) post(anna, "t%03d".format(i), at = 1000L + i, fileId = if (i == 5) "f-old" else if (i == 120) "f-new" else null)
        file("f-old", "feed:t005")
        file("f-new", "feed:t120")
        // Kommentare Dritter: unter einem Beitrag, der bleibt, unter einem, der wegfällt, und unter einem nur geteilten Original.
        post(ben, "c-kept", at = 2000, reply = anna to "t129")
        post(ben, "c-dropped", at = 2001, reply = anna to "t001")
        post(anna, "c-on-boosted", at = 2002, reply = ben to "orig")
        // Chat: Datei einer Nachricht bleibt, eine ohne Nachricht nicht.
        message("m1", "f-chat")
        file("f-chat", "m1")
        file("f-orphan", "m-gone")

        clean(limit = 100)

        assertEquals(setOf("own1", "own-comment", "own-boost"), ids("authorKey = '$me'"))
        val timeline = ids("authorKey != '$me' AND replyId IS NULL")
        assertEquals((30 until 130).map { "t%03d".format(it) }.toSet(), timeline)
        assertEquals(setOf("own-comment", "c-on-own", "c-kept", "c-on-boosted"), ids("replyId IS NOT NULL"))
        // Reaktionen an eigenen Beiträgen (wer, womit) für die Zählung.
        assertEquals(2, query("SELECT COUNT(*) FROM feed_likes WHERE postId = 'own1'") { it.getInt(1) }.single())
        // Manifeste der Videos verbliebener Beiträge bleiben (das neue Gerät lädt sie per P2P), das des weggefallenen nicht.
        assertEquals(setOf("f-own", "f-new", "f-chat"), query("SELECT fileId FROM files") { it.getString(1) }.toSet())
        // Die Signaturen reisen unverändert mit.
        assertTrue(query("SELECT auth FROM feed_posts") { it.getBytes(1) }.all { it.contentEquals(byteArrayOf(1)) })
    }

    @Test
    fun `Fotos in hoher Qualität, Stimmen und Geplantes`() {
        val photo1 = "0a".repeat(16)
        val photo2 = "0b".repeat(16)
        val gone = "0c".repeat(16)
        // Eigener Beitrag mit Umfrage und zwei Fotos in hoher Qualität; ein alter fremder Beitrag mit einem, der wegfällt.
        post(me, "own1", at = 10, mediaPath = "/f/media/own1.jpg")
        exec("UPDATE feed_posts SET photoFiles = ?, pollOptions = ?, pollCounts = '1,0', myVote = 0, votedAt = 5 WHERE id = 'own1'", "$photo1\n$photo2", "Ja\nNein")
        for (i in 0 until 3) post(anna, "t$i", at = 1000L + i)
        exec("UPDATE feed_posts SET photoFiles = ? WHERE id = 't0'", gone)
        file(photo1, "feed:own1", mime = "image/jpeg")
        file(photo2, "feed:own1", mime = "image/jpeg")
        file(gone, "feed:t0", mime = "image/jpeg")
        exec("INSERT INTO feed_votes (postId, voterKey, choice, at) VALUES ('own1', ?, 0, 14)", anna)
        exec("INSERT INTO feed_scheduled (id, sendAt, createdAt, text) VALUES ('s1', 99, 1, 'später')")

        clean(limit = 2)

        // Die Manifeste der Fotos verbliebener Beiträge bleiben (das neue Gerät lädt sie per P2P), das des weggefallenen nicht.
        assertEquals(setOf(photo1, photo2), query("SELECT fileId FROM files") { it.getString(1) }.toSet())
        // Umfrage, Stand, eigene Stimme und wer wie gestimmt hat reisen mit.
        assertEquals(listOf("Ja\nNein|1,0|0"), query("SELECT pollOptions || '|' || pollCounts || '|' || myVote FROM feed_posts WHERE id = 'own1'") { it.getString(1) })
        assertEquals(1, query("SELECT COUNT(*) FROM feed_votes WHERE postId = 'own1'") { it.getInt(1) }.single())
        // Geplantes bleibt auf dem Gerät, das es postet – sonst ginge es doppelt raus.
        assertEquals(0, query("SELECT COUNT(*) FROM feed_scheduled") { it.getInt(1) }.single())
        assertTrue(PairingArchive.CLEANUP.contains("DELETE FROM feed_scheduled"))
        // Auch die frühere Datei der geplanten Beiträge gehört nicht in die Kopplungsdatei.
        assertFalse(PairingArchive.allowedEntry("files/feed-scheduled"))
        assertTrue(PairingArchive.allowedEntry("files/feed-settings"))
    }

    @Test
    fun `eine kleine Zeitleiste kommt ganz mit`() {
        post(me, "own1", at = 10)
        for (i in 0 until 5) post(anna, "t$i", at = 100L + i)
        post(ben, "c1", at = 200, reply = anna to "t3")
        clean(limit = PairingArchive.FEED_TIMELINE_LIMIT)
        assertEquals(setOf("own1", "t0", "t1", "t2", "t3", "t4", "c1"), ids())
    }

    @Test
    fun `wem ich folge und wer mir folgt`() {
        fun person(key: String, following: Int, follower: Boolean, muted: Boolean = false) = exec(
            "INSERT INTO feed_people (`key`, following, followingAt, follower, followerAt, muted) VALUES (?, ?, 5, ?, 6, ?)",
            key, following, if (follower) 1 else 0, if (muted) 1 else 0,
        )
        person(anna, FeedFollowState.FOLLOWING, follower = true)
        // Angefragt: Auf dem neuen Gerät gilt das wie beim Abgleich als „folge ich“.
        person(ben, FeedFollowState.REQUESTED, follower = false, muted = true)
        person("d".repeat(64), FeedFollowState.NONE, follower = true)
        clean(limit = 100)
        val people = query("SELECT `key`, following, followingAt, follower, followerAt, muted FROM feed_people ORDER BY `key`") { rs ->
            listOf(rs.getString(1).take(1), rs.getInt(2), rs.getLong(3), rs.getInt(4), rs.getLong(5), rs.getInt(6))
        }
        assertEquals(
            listOf(
                listOf("b", FeedFollowState.FOLLOWING, 5L, 1, 6L, 0),
                listOf("c", FeedFollowState.FOLLOWING, 5L, 0, 6L, 1),
                listOf("d", FeedFollowState.NONE, 5L, 1, 6L, 0),
            ),
            people,
        )
    }

    @Test
    fun `Fotos und Bilder der Beiträge kommen immer wie sie sind`() {
        for (content in PairContent.entries) {
            // Nie als Vorschau: Die Signatur des Beitrags gilt für genau diese Bytes.
            assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("media/feed_aaaaaaaa_p1-abc.jpg", PairingArchive.FEED_KIND, content))
            assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("media/feed_aaaaaaaa_p1-abc_thumb.jpg", PairingArchive.FEED_KIND, content))
            assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("media/feed_aaaaaaaa_p1-abc_link.jpg", PairingArchive.FEED_KIND, content))
            // Videos bleiben wie in Chats auf dem Hauptgerät; nichts außerhalb der Medienordner.
            assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("files/abc.bin", null, content, "video/mp4"))
            assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("media/sub/x.jpg", PairingArchive.FEED_KIND, content))
            assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("wallpaper/w.jpg", PairingArchive.FEED_KIND, content))
        }
        // GIFs (P2P-Datei wie ein als Original gesendetes Foto) nur mit „voller Größe“.
        assertEquals(PairingArchive.MediaCopy.AS_IS, PairingArchive.mediaCopy("files/abc.bin", null, PairContent.FULL, "image/gif"))
        assertEquals(PairingArchive.MediaCopy.SKIP, PairingArchive.mediaCopy("files/abc.bin", null, PairContent.PREVIEWS, "image/gif"))
    }

    @Test
    fun `die Zustandsdateien des Feeds dürfen in die Kopplungsdatei, sonst nichts aus dem App-Ordner`() {
        assertTrue(PairingArchive.allowedEntry("files/feed-seen"))
        assertTrue(PairingArchive.allowedEntry("files/feed-follow-policy"))
        for (name in listOf("files/identity.bin", "files/device.bin", "files/feed-seen/x", "files/feed-seen/../identity.bin", "files/done-sync", "feed-seen")) {
            assertFalse(name, PairingArchive.allowedEntry(name))
        }
    }

    @Test
    fun `die Schätzung zählt, was etwa mitkommt`() {
        post(me, "own1", at = 10, mediaPath = "/f/media/own.jpg")
        post(ben, "c1", at = 11, reply = me to "own1", mediaPath = "/f/media/c.jpg")
        for (i in 0 until 6) post(anna, "t$i", at = 100L + i, mediaPath = "/f/media/t$i.jpg")
        val paths = query(PairingArchive.feedEstimateQuery(limit = 4), me) { it.getString(1) }.toSet()
        assertEquals(setOf("/f/media/own.jpg", "/f/media/c.jpg", "/f/media/t2.jpg", "/f/media/t3.jpg", "/f/media/t4.jpg", "/f/media/t5.jpg"), paths)
    }

    /** Tabellen wie Room sie für die aktuelle Version anlegt (aus der exportierten Schema-Datei). */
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
