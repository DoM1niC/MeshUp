package eu.threedns.meshup.ios

import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.FeedAuth
import eu.threedns.meshup.data.FeedPrefs
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.data.Polls
import eu.threedns.meshup.data.Stickers
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.DB_VERSION
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.devices.PairingArchive
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.groups.GroupTrust
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import eu.threedns.meshup.util.Mentions
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.util.BitSet
import java.util.zip.ZipInputStream

/**
 * Vectors/ios-room.json (vom iOS-Core geschrieben, RoomArchiveTests.testIosRoomFilesForAndroid): Kopplungsdatei und Umzugsdatei
 * eines iPhones (Konto 0x11) an den Geräteschlüssel 0x21 – das iPhone schreibt die Room-Datenbank der App selbst (Version 59).
 * Hier geöffnet mit dem Code der App, soweit er ohne Android läuft: entschlüsseln (BackupFormat), Manifest und Einstellungen
 * (AccountBackup.json), was PairingArchive.stage bzw. AccountBackup.stageImport mit jedem Eintrag täte, die Datenbank mit
 * sqlite-jdbc gegen das exportierte Schema (59.json), ihre Zeilen mit der Bedeutung der DAOs, [PairingArchive.feedCleanup] und
 * [PairingArchive.CLEANUP] (lassen nichts zu tun übrig), [AccountBackup.rebaseStatements], der DataStore (PreferencesFileSerializer)
 * und die versiegelte P2P-Datei (Crypto.aeadDecrypt mit FileTransfers.nonce).
 *
 * Nur mit Android-Context (hier nicht geprüft): AccountBackup.checkManifest (freier Speicher, Texte), PairingArchive.stage und
 * AccountBackup.stageImport selbst (Geräteschlüssel, Bereitstellungsordner, Pseudonyme versiegeln), prepareDatabase/markMissing
 * (android.database.sqlite – hier mit derselben Regel nachgerechnet), applyPending, Room öffnen bzw. hochwandern
 * (AppDatabase.create) und SettingsRepository.applyAccountSettings.
 */
class IosRoomVectorsTest {
    private val file = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/ios-room.json")

    /** Version, die das iPhone schreibt (RoomSchema.version im iOS-Core) – eine neuere App wandert sie beim Öffnen hoch. */
    private val iosVersion = 59
    private val schema: JsonObject by lazy {
        Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$iosVersion.json").readText()).jsonObject.getValue("database").jsonObject
    }

    private class Vectors(o: JsonObject) {
        val account = o.str("account")
        val device = KeyPair.fromPrivate(o.str("devicePrivate").hexToBytes())
        val filesDir = o.str("filesDir")
        val snapshotAt = o.getValue("snapshotAt").jsonPrimitive.long
        val names = o.getValue("names").jsonObject.mapValues { it.value.jsonPrimitive.content }
        val pair = o.str("pair").hexToBytes()
        val move = o.str("move").hexToBytes()
        val expect = o.getValue("expect").jsonObject
        fun e(key: String) = expect.str(key)
        fun id(key: String) = expect.getValue("ids").jsonObject.str(key)
    }

    private fun vectors(): Vectors? = file.takeIf { it.exists() }?.let { Vectors(Json.parseToJsonElement(it.readText()).jsonObject) }

    @Test
    fun iosPairFileOpensOnAndroid() {
        val v = vectors() ?: return
        assertTrue("iOS schreibt Version $iosVersion, die App ist bei $DB_VERSION – älter lehnt checkManifest ab", iosVersion <= DB_VERSION)
        val entries = open(v.pair, v.device)
        val names = entries.map { it.first }
        // Wie PairingArchive.write: Manifest, Einstellungen, dann die Datenbank und Dateien – nie Schlüssel.
        assertEquals(listOf("manifest.json", "account/settings.json", "db/${AccountBackup.DB_NAME}"), names.take(3))
        for (name in names.drop(2)) assertTrue(name, PairingArchive.allowedEntry(name))
        assertEquals(names.size, names.distinct().size)

        // PairingArchive.stage: Modus und Konto, dann checkManifest (ohne den Platz auf dem Gerät).
        val m = AccountBackup.json.decodeFromString(AccountBackup.Manifest.serializer(), entries.text("manifest.json"))
        assertEquals(AccountBackup.MODE_PAIR, m.mode)
        assertEquals(v.account, m.publicKey)
        assertTrue(m.format <= AccountBackup.FORMAT)
        assertEquals(iosVersion, m.dbVersion)
        assertEquals(v.filesDir, m.filesDir)
        assertEquals("Anna", m.name)
        assertEquals(false, m.secondary)
        assertTrue(m.appVersion.startsWith("ios-"))
        val sizes = entries.drop(2).sumOf { it.second.size.toLong() }
        assertEquals("Manifest.bytes = Klartext von Datenbank und Dateien", sizes, m.bytes)

        val pending = AccountBackup.json.decodeFromString(PairingArchive.PendingSettings.serializer(), entries.text("account/settings.json"))
        assertEquals(v.filesDir, pending.filesDir)
        assertEquals(v.names, pending.names)
        assertEquals(v.snapshotAt, pending.snapshotAt)
        val account = pending.account
        assertEquals("Anna", account.name)
        assertEquals("Unterwegs", account.about)
        assertEquals(false, account.readReceipts)
        assertEquals(true, account.typingIndicators)
        val avatar = entries.file(v.filesDir, account.avatarPath!!)
        assertEquals(MediaFiles.avatarHash(avatar), account.avatarHash)

        withDatabase(entries.bytes("db/${AccountBackup.DB_NAME}")) { sql ->
            checkSchema(sql)
            checkRows(sql, v, entries)
            assertEquals("Was dort ein Pfad ist, liegt in der Datei", emptyList<String>(), missing(sql, v.filesDir, entries))
            // Der Schnappschuss ist schon, was cleanSnapshot auf Android übrig ließe: Feed begrenzen und bereinigen ändert nichts.
            val before = dump(sql)
            val now = System.currentTimeMillis()
            sql.autoCommit = false
            for ((statement, args) in PairingArchive.feedCleanup(v.account)) exec(sql, statement, *args)
            for (statement in PairingArchive.CLEANUP) if (statement.contains('?')) exec(sql, statement, now, now) else exec(sql, statement)
            sql.commit()
            sql.autoCommit = true
            assertEquals(before, dump(sql))
            checkRebase(sql, v.filesDir)
        }
        // Zustände des Feeds (files/feed-settings) liest FeedPrefs ohne Rückfall auf Vorgaben.
        entries.firstOrNull { it.first == "files/feed-settings" }?.let { checkFeedPrefs(it.second.decodeToString()) }
    }

    @Test
    fun iosMoveFileOpensOnAndroid() {
        val v = vectors() ?: return
        val entries = open(v.move, v.device)
        val names = entries.map { it.first }
        // Wie AccountBackup.export: Manifest, Kontoschlüssel, Pseudonyme, DataStore, dann Datenbank und Dateien.
        assertEquals(
            listOf("manifest.json", "keys/identity.key", "keys/pseudonyms.json", "datastore/settings.preferences_pb", "db/${AccountBackup.DB_NAME}"),
            names.take(5),
        )
        assertEquals(names.size, names.distinct().size)
        // Was stageImport mit jedem weiteren Eintrag täte: Zustände bzw. Ordner der App, sicher im Bereitstellungsordner.
        val dirs = privateList(AccountBackup, "PROFILE_DIRS") + privateList(AccountBackup, "MEDIA_DIRS")
        val staged = Files.createTempDirectory("ios-room").toFile()
        try {
            for (name in names.drop(5)) {
                val relative = name.removePrefix("files/")
                assertTrue(name, name.startsWith("files/") && (relative in AccountBackup.STATE_FILES || relative.substringBefore('/') in dirs))
                AccountBackup.target(staged, name)
            }
        } finally {
            staged.deleteRecursively()
        }

        val m = AccountBackup.json.decodeFromString(AccountBackup.Manifest.serializer(), entries.text("manifest.json"))
        assertEquals("", m.mode)
        assertEquals(false, m.secondary)
        assertEquals(v.account, m.publicKey)
        assertTrue(m.format <= AccountBackup.FORMAT)
        assertTrue(m.dbVersion <= DB_VERSION)
        assertEquals(true, m.media)
        assertEquals(true, m.videos)
        // stageImport: Schlüssel passt zum Konto (sonst KEY_MISMATCH), keine Pseudonyme.
        assertEquals(m.publicKey, KeyPair.fromPrivate(entries.bytes("keys/identity.key")).publicKey.toHex())
        assertEquals(JsonArray(emptyList()), Json.parseToJsonElement(entries.text("keys/pseudonyms.json")))

        // DataStore der App: so liest SettingsRepository die Datei.
        val prefs = runBlocking { PreferencesFileSerializer.readFrom(ByteArrayInputStream(entries.bytes("datastore/settings.preferences_pb"))) }
        assertEquals(true, prefs[booleanPreferencesKey("onboarded")])
        assertEquals("Anna", prefs[stringPreferencesKey("profile_name")])
        assertEquals("Unterwegs", prefs[stringPreferencesKey("profile_about")])
        assertEquals(false, prefs[booleanPreferencesKey("read_receipts")])
        assertEquals(true, prefs[booleanPreferencesKey("privacy_typing")])
        assertNotNull(prefs[longPreferencesKey("profile_version")])
        assertNull("das neue Handy meldet seine eigene Push-Adresse an", prefs[stringPreferencesKey("push_endpoint")])
        val avatar = entries.file(v.filesDir, prefs[stringPreferencesKey("profile_avatar_path")]!!)
        assertEquals(MediaFiles.avatarHash(avatar), prefs[stringPreferencesKey("profile_avatar_hash")])

        withDatabase(entries.bytes("db/${AccountBackup.DB_NAME}")) { sql ->
            checkSchema(sql)
            checkRows(sql, v, entries)
            assertEquals("markMissing fände nichts", emptyList<String>(), missing(sql, v.filesDir, entries))
            // Die eigene P2P-Datei kommt ganz mit: Blöcke wie FileTransfers sie versiegelt, Prüfsummen, alle als vorhanden markiert.
            val fileId = v.e("fileId")
            val row = query(sql, "SELECT size, chunkSize, chunkCount, `key`, hashes, have, haveCount, complete, own, path FROM files WHERE fileId = '$fileId'").single()
            val size = (row[0] as Number).toLong()
            val chunkSize = (row[1] as Number).toInt()
            val count = (row[2] as Number).toInt()
            assertEquals(1, (row[7] as Number).toInt())
            assertEquals(1, (row[8] as Number).toInt())
            assertEquals(count, (row[6] as Number).toInt())
            assertEquals(count, BitSet.valueOf(row[5] as ByteArray).cardinality())
            val sealed = entries.file(v.filesDir, row[9] as String)
            assertEquals(size + count * 16L, sealed.size.toLong())
            val plain = java.io.ByteArrayOutputStream()
            val hashes = java.io.ByteArrayOutputStream()
            for (i in 0 until count) {
                val length = minOf(chunkSize.toLong(), size - i.toLong() * chunkSize).toInt() + 16
                val offset = i * (chunkSize + 16)
                val block = sealed.copyOfRange(offset, offset + length)
                hashes.write(Crypto.sha256(block))
                plain.write(Crypto.aeadDecrypt(row[3] as ByteArray, FileTransfers.nonce(i), fileId.hexToBytes(), block))
            }
            assertEquals((row[4] as ByteArray).toHex(), hashes.toByteArray().toHex())
            assertEquals(v.e("fileSha256"), Crypto.sha256(plain.toByteArray()).toHex())
        }
        entries.firstOrNull { it.first == "files/feed-settings" }?.let { checkFeedPrefs(it.second.decodeToString()) }
    }

    // ---------------------------------------------------------------- Datenbank

    /** Tabellen, Indizes, room_master_table und user_version wie Room sie für Version 59 anlegt (exportiertes Schema). */
    private fun checkSchema(sql: Connection) {
        assertEquals(iosVersion, (query(sql, "PRAGMA user_version").single()[0] as Number).toInt())
        assertEquals(iosVersion, schema.getValue("version").jsonPrimitive.content.toInt())
        val hash = schema.getValue("identityHash").jsonPrimitive.content
        assertEquals(listOf(listOf<Any?>(42, hash)), query(sql, "SELECT id, identity_hash FROM room_master_table"))
        val expected = sortedMapOf<String, String>()
        for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
            val table = entity.getValue("tableName").jsonPrimitive.content
            expected["table:$table"] = entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)
            for (index in entity["indices"]?.jsonArray.orEmpty()) {
                val name = index.jsonObject.getValue("name").jsonPrimitive.content
                expected["index:$name"] = index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)
            }
        }
        assertTrue(schema["views"]?.jsonArray.orEmpty().isEmpty())
        val actual = sortedMapOf<String, String>()
        for (row in query(sql, "SELECT type, name, sql FROM sqlite_master WHERE sql IS NOT NULL AND name NOT IN ('room_master_table', 'android_metadata', 'sqlite_sequence')")) {
            // SQLite speichert „CREATE TABLE IF NOT EXISTS …“ ohne „IF NOT EXISTS“.
            actual["${row[0]}:${row[1]}"] = row[2] as String
        }
        assertEquals(expected.mapValues { it.value.replace(" IF NOT EXISTS", "") }, actual)
    }

    /** Zeilen mit der Bedeutung, die die DAOs der App ihnen geben. */
    private fun checkRows(sql: Connection, v: Vectors, entries: List<Pair<String, ByteArray>>) {
        val a = v.account
        val bert = v.e("bert")
        val carla = v.e("carla")
        val group = v.e("group")
        val list = v.e("list")
        fun one(statement: String) = query(sql, statement).single()

        // Kontakte und Chats.
        assertEquals(listOf("Bert", 1), one("SELECT name, saved FROM contacts WHERE `key` = '$bert'").map { if (it is Number) it.toInt() else it })
        assertEquals("Carla", one("SELECT name FROM contacts WHERE `key` = '$carla'")[0])
        assertEquals(listOf<Any?>(ConversationType.DIRECT, bert, 1), one("SELECT type, peerKey, active FROM conversations WHERE id = '$bert'"))
        assertEquals(listOf<Any?>(ConversationType.GROUP, "Wanderclub", 1), one("SELECT type, title, active FROM conversations WHERE id = '$group'"))
        assertEquals(listOf<Any?>(ConversationType.BROADCAST, "Familie", 1), one("SELECT type, title, active FROM conversations WHERE id = '$list'"))
        assertEquals(0, query(sql, "SELECT id FROM conversations WHERE selfKey IS NOT NULL OR type = ${ConversationType.NETWORK}").size)
        val members = query(sql, "SELECT memberKey FROM group_members WHERE groupId = '$group'").map { it[0] as String }.toSet()
        assertTrue(members.containsAll(setOf(bert, carla)))
        assertEquals(setOf(bert, carla), query(sql, "SELECT memberKey FROM group_members WHERE groupId = '$list'").map { it[0] as String }.toSet())
        val trust = GroupTrust.decode(one("SELECT data FROM group_trust WHERE groupId = '$group'")[0] as ByteArray)
        assertEquals(a, trust?.founder?.toHex())

        // Nachrichten jeder Art.
        fun msg(id: String) = query(sql, "SELECT * FROM messages WHERE id = '$id'").single().let { row ->
            val cols = query(sql, "PRAGMA table_info(messages)").map { it[1] as String }
            cols.zip(row).toMap()
        }
        val text = msg(v.id("text"))
        assertEquals(listOf<Any?>(MessageKind.TEXT, "Hallo Anna", 0, MessageStatus.DELIVERED, bert), listOf(text["kind"], text["text"], text["outgoing"], text["status"], text["conversationId"]))
        assertEquals(listOf<Any?>(a, "👍"), one("SELECT reactorKey, emoji FROM reactions WHERE messageId = '${v.id("text")}'"))
        val reply = msg(v.id("reply"))
        assertEquals(listOf<Any?>(1, v.id("text"), a), listOf(reply["outgoing"], reply["replyToId"], reply["senderKey"]))
        assertEquals(listOf<Any?>(bert), one("SELECT conversationId FROM pins WHERE messageId = '${v.id("reply")}'"))
        val photo = msg(v.id("photo"))
        assertEquals(listOf<Any?>(MessageKind.IMAGE, 320, 240, "Gipfel"), listOf(photo["kind"], photo["mediaWidth"], photo["mediaHeight"], photo["text"]))
        entries.file(v.filesDir, photo["mediaPath"] as String)
        val poll = msg(v.id("poll"))
        assertEquals(MessageKind.POLL, poll["kind"])
        assertEquals(listOf("Ja", "Nein"), Polls.decodeOptions(one("SELECT options FROM polls WHERE messageId = '${v.id("poll")}'")[0] as String))
        assertEquals(setOf(0), Polls.decodeChoices(one("SELECT choices FROM poll_votes WHERE messageId = '${v.id("poll")}' AND voterKey = '$bert'")[0] as String))
        val location = msg(v.id("location"))
        assertEquals(MessageKind.LOCATION, location["kind"])
        assertEquals(52.520008, location["latitude"] as Double, 1e-9)
        assertEquals(13.404954, location["longitude"] as Double, 1e-9)
        val voice = msg(v.id("voice"))
        assertEquals(listOf<Any?>(MessageKind.VOICE, 2_500), listOf(voice["kind"], voice["mediaDuration"]))
        assertEquals(900, entries.file(v.filesDir, voice["mediaPath"] as String).size)
        val fileMessage = msg(v.id("file"))
        assertEquals(listOf<Any?>(MessageKind.FILE, v.e("fileId")), listOf(fileMessage["kind"], fileMessage["fileId"]))
        assertEquals(listOf<Any?>(v.id("file"), v.e("fileName"), "image/jpeg", 1), one("SELECT messageId, name, mime, complete FROM files WHERE fileId = '${v.e("fileId")}'"))
        val link = msg(v.id("link"))
        assertEquals(listOf<Any?>("https://example.org/tour", "Tour", "Zwei Tage"), listOf(link["linkUrl"], link["linkTitle"], link["linkDescription"]))
        entries.file(v.filesDir, link["linkImagePath"] as String)
        val deleted = msg(v.id("deleted"))
        assertEquals(listOf<Any?>(1, null), listOf(deleted["deleted"], deleted["text"]))
        val card = msg(v.id("card"))
        assertEquals(listOf<Any?>(MessageKind.CONTACT, carla), listOf(card["kind"], card["conversationId"]))
        assertTrue(entries.file(v.filesDir, card["mediaPath"] as String).decodeToString().contains("FN:Max Muster"))
        val sticker = msg(v.id("sticker"))
        assertEquals("🐱", Stickers.decode(sticker["sticker"] as String?)?.emoji)
        val stickerImage = entries.file(v.filesDir, sticker["mediaPath"] as String)
        assertEquals(Stickers.decode(sticker["sticker"] as String?)?.id, Stickers.idOf(stickerImage))
        val mention = msg(v.id("group"))
        assertEquals(group, mention["conversationId"])
        assertEquals(listOf(Mention(bert, 0, 5)), Mentions.decode(mention["mentions"] as String?))
        assertEquals(list, msg(v.id("broadcast"))["conversationId"])

        // Anrufe, Chatlisten, eigene Sticker, Geräteliste.
        assertEquals(listOf<Any?>(carla, 0, CallStatus.MISSED, 1), one("SELECT peerKey, outgoing, status, video FROM calls WHERE id = 'call-1'"))
        assertEquals("Freunde", one("SELECT name FROM chat_lists WHERE id = '${v.e("chatList")}'")[0])
        assertEquals(setOf(bert, group), query(sql, "SELECT conversationId FROM chat_list_members WHERE listId = '${v.e("chatList")}'").map { it[0] as String }.toSet())
        for (row in query(sql, "SELECT id, favoriteAt FROM stickers")) {
            val id = row[0] as String
            val stored = entries.filter { it.first.startsWith("files/stickers/$id.") }.map { it.second }.single()
            assertEquals(id, Stickers.idOf(stored))
        }
        assertTrue(query(sql, "SELECT favoriteAt FROM stickers").any { (it[0] as Number).toLong() > 0 })
        val ownList = one("SELECT body, signature FROM device_lists WHERE accountKey = '$a'")
        assertTrue(DeviceListRules.check(a, SignedDeviceList(ownList[0] as ByteArray, ownList[1] as ByteArray)) is DeviceListRules.Check.Valid)

        // Feed: eigener Beitrag mit Signatur des Kontos, Schlagwörter wie Feeds.encodeTags, wem ich folge.
        val post = one("SELECT text, sentAt, auth, tags, myVote FROM feed_posts WHERE authorKey = '$a' AND id = '${v.e("post")}'")
        val postText = post[0] as String
        assertEquals("Erster Beitrag #berge", postText)
        val message = FeedAuth.message(a, v.e("post"), (post[1] as Number).toLong(), postText, emptyList(), null, null, null)
        assertTrue("Signatur des Beitrags", FeedAuth.verify(a, FeedAuth.decode(post[2] as ByteArray), message))
        assertEquals(Feeds.encodeTags(Feeds.tags(postText)), post[3])
        assertEquals(0, post[4])
        assertEquals(listOf<Any?>(FeedFollowState.FOLLOWING, 1), one("SELECT following, follower FROM feed_people WHERE `key` = '$bert'"))
    }

    /**
     * Was AccountBackup.markMissing (braucht android.database.sqlite) als fehlend markierte: Pfade im App-Ordner, deren Datei
     * nicht in der Datei steckt – je Tabelle und Spalte, weitere Fotos des Feeds einzeln.
     */
    private fun missing(sql: Connection, filesDir: String, entries: List<Pair<String, ByteArray>>): List<String> {
        val names = entries.map { it.first }.toSet()
        val out = mutableListOf<String>()
        for (table in tables(sql)) {
            for (column in query(sql, "PRAGMA table_info(`$table`)").filter { (it[2] as String).uppercase() == "TEXT" }.map { it[1] as String }) {
                for (row in query(sql, "SELECT `$column` FROM `$table` WHERE `$column` LIKE '$filesDir/%'")) {
                    val stored = row[0] as String
                    val paths = if (table == "feed_posts" && column == "moreMedia") Feeds.decodeMedia(stored).map { it.path } else listOf(stored)
                    for (path in paths) if ("files/" + path.removePrefix("$filesDir/") !in names) out += "$table.$column: $path"
                }
            }
        }
        return out
    }

    /** AccountBackup.rebaseStatements auf einen anderen App-Ordner: danach zeigt kein Pfad mehr auf den alten. */
    private fun checkRebase(sql: Connection, old: String) {
        val new = "/data/user/10/eu.threedns.meshup/files"
        fun paths(prefix: String) = tables(sql).sumOf { table ->
            query(sql, "PRAGMA table_info(`$table`)").filter { (it[2] as String).uppercase() == "TEXT" }.sumOf { column ->
                query(sql, "SELECT COUNT(*) FROM `$table` WHERE `${column[1]}` LIKE '%$prefix/%'").single()[0].let { (it as Number).toInt() }
            }
        }
        val before = paths(old)
        assertTrue(before > 0)
        for ((statement, args) in AccountBackup.rebaseStatements(old, new)) exec(sql, statement, *args)
        assertEquals(0, paths(old))
        assertEquals(before, paths(new))
    }

    /** Jede Zeile von feed-settings kennt FeedPrefs und übernimmt sie (kein Rückfall auf die Vorgabe). */
    private fun checkFeedPrefs(text: String) {
        val known = FeedPrefs().encode().lines().map { it.substringBefore('=') }.toSet()
        val read = FeedPrefs.decode(text).encode().lines().toSet()
        for (line in text.lines().filter { it.isNotBlank() }) {
            assertTrue(line, line.substringBefore('=') in known)
            assertTrue(line, line in read)
        }
    }

    // ---------------------------------------------------------------- Hilfen

    /** Einträge der Datei in ihrer Reihenfolge, entschlüsselt mit dem Geräteschlüssel – bis zum Ende gelesen wie stage. */
    private fun open(bytes: ByteArray, device: KeyPair): List<Pair<String, ByteArray>> {
        val plain = BackupFormat.open(ByteArrayInputStream(bytes)).decryptWith(device.privateKey).readBytes()
        return buildList {
            ZipInputStream(ByteArrayInputStream(plain)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) add(entry.name to zip.readBytes())
                }
            }
        }
    }

    private fun List<Pair<String, ByteArray>>.bytes(name: String): ByteArray = single { it.first == name }.second

    private fun List<Pair<String, ByteArray>>.text(name: String): String = bytes(name).decodeToString()

    /** Datei zum absoluten Pfad [path] im App-Ordner [filesDir] – muss als files/… in der Datei stecken. */
    private fun List<Pair<String, ByteArray>>.file(filesDir: String, path: String): ByteArray {
        assertTrue(path, path.startsWith("$filesDir/"))
        val name = "files/" + path.removePrefix("$filesDir/")
        return firstOrNull { it.first == name }?.second ?: throw AssertionError("$name fehlt")
    }

    private fun withDatabase(bytes: ByteArray, block: (Connection) -> Unit) {
        val db = File.createTempFile("ios-room", ".db")
        try {
            db.writeBytes(bytes)
            DriverManager.getConnection("jdbc:sqlite:${db.path}").use(block)
        } finally {
            db.delete()
        }
    }

    private fun tables(sql: Connection): List<String> =
        query(sql, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name").map { it[0] as String }

    /** Jede Tabelle nach allen Spalten sortiert; BLOBs als Hex. */
    private fun dump(sql: Connection): String = buildString {
        fun text(v: Any?): String = when (v) {
            null -> "NULL"
            is ByteArray -> "X'${v.toHex()}'"
            else -> "${v::class.simpleName}:$v"
        }
        for (table in tables(sql)) {
            val n = query(sql, "PRAGMA table_info(`$table`)").size
            append("## ").append(table).append('\n')
            for (row in query(sql, "SELECT * FROM `$table` ORDER BY ${(1..n).joinToString()}")) append(row.joinToString("|") { text(it) }).append('\n')
        }
    }

    private fun exec(sql: Connection, statement: String, vararg args: Any?) = sql.prepareStatement(statement).use { ps ->
        args.forEachIndexed { i, v ->
            when (v) {
                is Int -> ps.setInt(i + 1, v)
                is Long -> ps.setLong(i + 1, v)
                is String -> ps.setString(i + 1, v)
                else -> error("Typ ${v?.let { it::class }} für $statement")
            }
        }
        ps.executeUpdate()
    }

    private fun query(sql: Connection, statement: String): List<List<Any?>> = sql.prepareStatement(statement).use { ps ->
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) add((1..rs.metaData.columnCount).map { rs.getObject(it) }) }
        }
    }

    /** Private Liste eines Kotlin-Objekts der App (etwa AccountBackup.PROFILE_DIRS) – damit der Test ihr folgt statt sie abzuschreiben. */
    @Suppress("UNCHECKED_CAST")
    private fun privateList(owner: Any, name: String): List<String> =
        owner::class.java.getDeclaredField(name).apply { isAccessible = true }.get(owner) as List<String>

    private companion object {
        fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
    }
}
