package eu.threedns.meshup.backup

import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.db.DB_VERSION
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager

/**
 * Feed im Backup (docs/feeds.md) gegen das echte Schema (exportierte Schema-Datei, echtes SQLite): Der Schnappschuss der
 * Datenbank – dieselbe Anweisung wie AccountBackup.snapshotDatabase – trägt Beiträge, Kommentare, Reaktionen und wer wem folgt
 * unverändert; beim Wiederherstellen ziehen die Pfade der Fotos, Vorschau- und Linkbilder in den neuen App-Ordner um, und was
 * im Backup fehlt, steht nicht als toter Pfad da.
 */
class FeedBackupTest {
    private val dir: File = Files.createTempDirectory("feed-backup").toFile()
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite:${File(dir, "meshup.db")}").also { createSchema(it) }

    private val me = "a".repeat(64)
    private val other = "b".repeat(64)
    private val old = "/data/user/0/eu.threedns.meshup/files"
    private val new = "/data/user/10/eu.threedns.meshup.debug/files"

    @After
    fun close() {
        db.close()
        dir.deleteRecursively()
    }

    private fun exec(connection: Connection, sql: String, vararg args: Any?) = connection.prepareStatement(sql).use { ps ->
        args.forEachIndexed { i, a -> ps.setObject(i + 1, a) }
        ps.executeUpdate()
    }

    private fun rows(connection: Connection, sql: String): List<List<Any?>> = connection.prepareStatement(sql).use { ps ->
        ps.executeQuery().use { rs ->
            buildList {
                while (rs.next()) {
                    add((1..rs.metaData.columnCount).map { i -> rs.getObject(i).let { if (it is ByteArray) it.toList() else it } })
                }
            }
        }
    }

    private fun post(
        author: String,
        id: String,
        mediaPath: String? = null,
        linkImagePath: String? = null,
        moreMedia: String? = null,
        replyAuthor: String? = null,
        replyId: String? = null,
        fileId: String? = null,
    ) = exec(
        db,
        "INSERT INTO feed_posts (authorKey, id, at, receivedAt, text, mediaPath, linkImagePath, moreMedia, replyAuthor, replyId, fileId, sentAt, auth, " +
            "likes, replies, reactions, myReaction, mentions) VALUES (?, ?, 5, 6, ?, ?, ?, ?, ?, ?, ?, 5, X'0102', 2, 1, '❤️=2', '❤️', '[]')",
        author, id, "Text $id", mediaPath, linkImagePath, moreMedia, replyAuthor, replyId, fileId,
    )

    private fun fill() {
        post(me, "p1", mediaPath = "$old/media/feed_a_p1.jpg", linkImagePath = "$old/media/feed_a_p1_link.jpg", moreMedia = more(old, "feed_a_p1-2.jpg", "feed_a_p1-3.jpg"))
        post(other, "c1", replyAuthor = me, replyId = "p1")
        post(other, "v1", mediaPath = "$old/media/feed_b_v1_thumb.jpg", fileId = "f1")
        exec(db, "INSERT INTO feed_likes (postId, likerKey, liked, at, emoji) VALUES ('p1', ?, 1, 7, '👍')", other)
        exec(db, "INSERT INTO feed_people (`key`, following, followingAt, follower, followerAt, muted) VALUES (?, 2, 3, 1, 4, 1)", other)
    }

    private fun more(dir: String, vararg names: String): String = Feeds.encodeMedia(names.map { Feeds.Media("$dir/media/$it", 800, 600) })!!

    @Test
    fun `der Schnappschuss der Datenbank trägt den ganzen Feed`() {
        fill()
        val copy = File(dir, "snapshot.db")
        // Wie AccountBackup.snapshotDatabase ab Android 11.
        exec(db, "VACUUM INTO ?", copy.path)
        DriverManager.getConnection("jdbc:sqlite:$copy").use { snapshot ->
            for (table in listOf("feed_posts", "feed_likes", "feed_people")) {
                val query = "SELECT * FROM $table ORDER BY 1, 2"
                val original = rows(db, query)
                assertTrue(table, original.isNotEmpty())
                assertEquals(table, original, rows(snapshot, query))
            }
            // Signatur, Reaktionen und der Bezug des Kommentars sind dabei.
            assertEquals(listOf(listOf<Any?>(listOf<Byte>(1, 2), "❤️=2", "❤️")), rows(snapshot, "SELECT auth, reactions, myReaction FROM feed_posts WHERE id = 'p1'"))
            assertEquals(listOf(listOf<Any?>(me, "p1")), rows(snapshot, "SELECT replyAuthor, replyId FROM feed_posts WHERE id = 'c1'"))
        }
    }

    @Test
    fun `Pfade ziehen in den neuen App-Ordner um`() {
        fill()
        post(other, "ext", mediaPath = "/sdcard/anderswo.jpg")
        exec(
            db,
            "INSERT INTO messages (id, conversationId, senderKey, outgoing, kind, mediaPath, mediaWidth, mediaHeight, mediaDuration, played, timestamp, sentAt, status, read, deleted, expiresAt) " +
                "VALUES ('m1', 'c', 'k', 0, 1, ?, 0, 0, 0, 0, 1, 1, 3, 1, 0, 0)",
            "$old/media/m1.jpg",
        )
        // Jede Anweisung läuft gegen das aktuelle Schema – eine Spalte, die es nicht (mehr) gibt, fiele hier auf.
        for ((statement, args) in AccountBackup.rebaseStatements(old, new)) exec(db, statement, *args)

        assertEquals(
            listOf(listOf<Any?>("$new/media/feed_a_p1.jpg", "$new/media/feed_a_p1_link.jpg", more(new, "feed_a_p1-2.jpg", "feed_a_p1-3.jpg"))),
            rows(db, "SELECT mediaPath, linkImagePath, moreMedia FROM feed_posts WHERE id = 'p1'"),
        )
        assertEquals(listOf(listOf<Any?>("$new/media/feed_b_v1_thumb.jpg")), rows(db, "SELECT mediaPath FROM feed_posts WHERE id = 'v1'"))
        assertEquals(listOf(listOf<Any?>("$new/media/m1.jpg")), rows(db, "SELECT mediaPath FROM messages"))
        // Was nicht im App-Ordner lag und Beiträge ohne Dateien bleiben, wie sie sind.
        assertEquals(listOf(listOf<Any?>("/sdcard/anderswo.jpg")), rows(db, "SELECT mediaPath FROM feed_posts WHERE id = 'ext'"))
        assertEquals(listOf(listOf<Any?>(null, null, null)), rows(db, "SELECT mediaPath, linkImagePath, moreMedia FROM feed_posts WHERE id = 'c1'"))
        // Die weiteren Fotos lassen sich danach lesen wie zuvor.
        val stored = rows(db, "SELECT moreMedia FROM feed_posts WHERE id = 'p1'").single().single() as String
        assertEquals(listOf(Feeds.Media("$new/media/feed_a_p1-2.jpg", 800, 600), Feeds.Media("$new/media/feed_a_p1-3.jpg", 800, 600)), Feeds.decodeMedia(stored))
    }

    @Test
    fun `weitere Fotos ohne Datei fallen weg`() {
        val stored = more(new, "a-2.jpg", "a-3.jpg", "a-4.jpg")
        // Alles da: unverändert (dann schreibt das Wiederherstellen nichts).
        assertEquals(stored, AccountBackup.keepMedia(stored) { false })
        assertEquals(more(new, "a-2.jpg", "a-4.jpg"), AccountBackup.keepMedia(stored) { it.endsWith("a-3.jpg") })
        // Backup ohne Medien: keine weiteren Fotos mehr.
        assertNull(AccountBackup.keepMedia(stored) { true })
    }

    @Test
    fun `die Zustandsdateien des Feeds gehören zum Archiv`() {
        assertEquals(listOf("feed-seen", "feed-follow-policy", "feed-settings", "feed-draft"), AccountBackup.STATE_FILES)
        // Geplante Beiträge stehen heute in der Datenbank (feed_scheduled); die frühere Datei nimmt nur noch das
        // Wiederherstellen eines älteren Backups an (FeedRepository übernimmt sie dann in die Tabelle).
        assertEquals(listOf("feed-scheduled"), AccountBackup.LEGACY_STATE_FILES)
        assertTrue(AccountBackup.STATE_FILES.none { it in AccountBackup.LEGACY_STATE_FILES })
        val staged = File(dir, "staged").apply { mkdirs() }
        for (name in AccountBackup.STATE_FILES + AccountBackup.LEGACY_STATE_FILES) {
            // Als files/<Name> direkt im App-Ordner – in keinem der Medienordner, die ältere Versionen auspacken.
            assertEquals(File(staged, "files/$name").canonicalFile, AccountBackup.target(staged, "files/$name").canonicalFile)
            assertTrue('/' !in name)
        }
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
