package eu.threedns.meshup.ios

import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.AccountSettings
import eu.threedns.meshup.data.FeedAuth
import eu.threedns.meshup.data.FeedRepository
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.MediaFiles
import eu.threedns.meshup.data.Pins
import eu.threedns.meshup.data.Polls
import eu.threedns.meshup.data.Stickers
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.DB_VERSION
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.devices.PairContent
import eu.threedns.meshup.devices.PairingArchive
import eu.threedns.meshup.groups.GroupTrust
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.MailboxRules
import eu.threedns.meshup.mesh.NodeHints
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.FeedSignature
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import eu.threedns.meshup.mesh.protocol.StickerInfo
import eu.threedns.meshup.util.Mentions
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Types
import java.util.Base64
import java.util.zip.ZipInputStream
import javax.imageio.ImageIO

/**
 * Vectors/kotlin-pair-room.json: eine vollständige Kopplungsdatei (Modus „pair“), wie ein Android-Hauptgerät sie einem neuen
 * Gerät schickt – gebaut mit dem Code der App (devices.PairingArchive): Datenbank im echten Schema (exportierte Schema-Datei
 * samt Indizes und room_master_table, echtes SQLite), gefüllt mit einem Konto voller Chats, Gruppen, Medien, Stickern, eigenen
 * Listen und Feed, dann [PairingArchive.feedCleanup] und [PairingArchive.CLEANUP] wie PairingArchive.cleanSnapshot, VACUUM und
 * [PairingArchive.write] an den Geräteschlüssel D. Der iOS-Core entschlüsselt sie mit D und übernimmt sie.
 *
 * Die Datei hat einen zufälligen ephemeren Schlüssel: Sie bleibt, solange sie entschlüsselt dasselbe enthält (Manifest,
 * Einstellungen, jede Datei Byte für Byte und die Datenbank als geordneter Auszug aller Tabellen) – sonst entsteht eine neue.
 */
class IosPairRoomVectorsTest {
    private val dir = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors")
    private val name = "kotlin-pair-room.json"

    private val at = 1791727402000L
    /** „Jetzt“ beim Bereinigen (`?` in CLEANUP). */
    private val now = at + 60_000
    private val filesDir = "/data/user/0/eu.threedns.meshup/files"

    private val accountKeys = KeyPair.fromPrivate(fill(32, 0x11))
    private val deviceKeys = KeyPair.fromPrivate(fill(32, 0x21))
    private val bKeys = KeyPair.fromPrivate(fill(32, 0x12))
    private val b2Keys = KeyPair.fromPrivate(fill(32, 0x16))

    private val a = accountKeys.publicKey.toHex()
    private val d = deviceKeys.publicKey.toHex()
    private val b = bKeys.publicKey.toHex()
    private val c = KeyPair.fromPrivate(fill(32, 0x13)).publicKey.toHex()
    private val e = KeyPair.fromPrivate(fill(32, 0x14)).publicKey.toHex()
    private val f = KeyPair.fromPrivate(fill(32, 0x15)).publicKey.toHex()
    private val b2 = b2Keys.publicKey.toHex()
    /** Pseudonym in der anonymen Gruppe P (conversations.selfKey) und ein anderes anonymes Mitglied dort. */
    private val pseudonym = KeyPair.fromPrivate(fill(32, 0x17)).publicKey.toHex()
    private val anon = KeyPair.fromPrivate(fill(32, 0x18)).publicKey.toHex()

    private val g = "6f1c2a3b-4d5e-4f60-8a71-92b3c4d5e6f7"
    private val l = "0a1b2c3d-4e5f-4a6b-9c7d-8e9f0a1b2c3d"
    private val p = "11111111-2222-4333-8444-555555555555"
    private val packId = "7d3e5f1a-2b4c-4d6e-8f90-a1b2c3d4e5f6"
    private val chatListId = "3c4d5e6f-7a8b-4c9d-8e0f-1a2b3c4d5e6f"

    /** P2P-Datei des Videos m-b7: 16 Byte wie FileTransfers (Crypto.randomBytes(16)). */
    private val f7 = fill(16, 0x77).toHex()
    private val inviteSecret = fill(16, 0x55).toHex()
    private val envelopeId = fill(16, 0x66).toHex()

    // ---------------------------------------------------------------- Dateien

    private val selfJpg = jpeg(8, 8, 1)
    private val contactJpg = jpeg(8, 8, 2)
    private val groupJpg = jpeg(8, 8, 3)
    private val b3Jpg = jpeg(8, 6, 4)
    private val b7Jpg = jpeg(16, 9, 5)
    private val g4Jpg = jpeg(6, 8, 6)
    private val feedJpg = jpeg(6, 8, 7)

    /** Kleinstes verlustfreies WebP (1×1). */
    private val webp = Base64.getDecoder().decode("UklGRhoAAABXRUJQVlA4TA0AAAAvAAAAEAcQERGIiP4HAA==")
    private val stickerId = Stickers.idOf(webp)

    /** Wie ChatRepository.sendSticker: Art IMAGE, Datei über MediaFiles.saveMessageImage („<ID>-<12 hex>.jpg“, Inhalt WebP). */
    private val stickerMessagePath = "media/m-b13-5f1e2d3c4b5a.jpg"

    private val vcard = "BEGIN:VCARD\r\nVERSION:3.0\r\nFN:Max Muster\r\nN:Muster;Max;;;\r\nTEL;TYPE=CELL:+49 151 23456789\r\nEND:VCARD\r\n"
    private val feedSeen = (at - 5_000).toString()
    private val followPolicy = FeedRepository.FOLLOW_CONTACTS.toString()

    /** Pfad unterhalb des App-Ordners → Inhalt; alles liegt unter filesDir/ wie auf dem Hauptgerät. */
    private val stagedFiles: Map<String, ByteArray> = linkedMapOf(
        "feed-seen" to feedSeen.toByteArray(),
        "feed-follow-policy" to followPolicy.toByteArray(),
        "avatars/self.jpg" to selfJpg,
        "avatars/contact_B.jpg" to contactJpg,
        "avatars/group_G.jpg" to groupJpg,
        "stickers/$stickerId.webp" to webp,
        "media/b3_preview.jpg" to b3Jpg,
        "media/b7_thumb.jpg" to b7Jpg,
        "media/g4_preview.jpg" to g4Jpg,
        "media/feed_A_p1.jpg" to feedJpg,
        stickerMessagePath to webp,
        "cards/c1.vcf" to vcard.toByteArray(),
    )

    // ---------------------------------------------------------------- Werte der Spalten

    private val mentions = Mentions.encode(listOf(Mention(a, 0, 5)))!!
    private val sticker = Stickers.encode(StickerInfo(id = stickerId, emoji = "🐱", packId = packId, packName = "Tiere", publisher = "Anna"))
    private val pollOptions = Polls.encodeOptions(listOf("Ja", "Nein"))
    private val trust = GroupTrust(founder = accountKeys.publicKey, nonce = fill(16, 0x44), lastBy = a).encode()
    private val mailboxes = MailboxRules.encodeHints(
        listOf(MailboxRules.Hint("node-a.example:47480", fill(16, 0x31).toHex(), fill(16, 0x32).toHex(), fill(16, 0x33).toHex())),
    )
    private val p1Text = "Mein erster Beitrag #berge"
    private val p1At = at - 40_000
    private val c1At = at - 35_000
    private val p2At = at - 30_000
    private val p1Auth = feedAuth(accountKeys, "p1", p1At, p1Text, listOf(feedJpg), null, 0x61)
    private val c1Auth = feedAuth(bKeys, "c1", c1At, "Schön!", emptyList(), FeedRef(a, "p1"), 0x62)
    private val p2Auth = feedAuth(bKeys, "p2", p2At, "Hallo Feed", emptyList(), null, 0x63)
    private val ownList = signedList(
        accountKeys, 1, at - 900_000,
        listOf(DeviceEntry(key = accountKeys.publicKey, kind = DeviceKind.PHONE, flags = DeviceEntry.PRIMARY, addedAt = at - 900_000)),
    )
    private val bList = signedList(
        bKeys, 2, at - 800_000,
        listOf(
            DeviceEntry(key = bKeys.publicKey, kind = DeviceKind.PHONE, flags = DeviceEntry.PRIMARY, addedAt = at - 850_000),
            DeviceEntry(
                key = b2Keys.publicKey, kind = DeviceKind.TABLET, flags = 0, addedAt = at - 800_000,
                proof = XEdDSA.sign(b2Keys.privateKey, "MeshUp-device/1".toByteArray() + bKeys.publicKey, fill(64, 0x41)),
            ),
        ),
    )

    /** Zeit der i-ten Nachricht (aufsteigend über alle Chats). */
    private fun ts(i: Int): Long = at - 50_000 + i * 2_000L

    @Test
    fun pairRoomVectorsMatchTheCommittedFile() {
        val work = Files.createTempDirectory("pair-room").toFile()
        try {
            IosVectors.check(name, vectors(work))
        } finally {
            work.deleteRecursively()
        }
    }

    private fun vectors(work: File): JsonObject {
        for ((relative, bytes) in stagedFiles) File(work, "files/$relative").apply { parentFile?.mkdirs() }.writeBytes(bytes)
        val db = File(work, "db/${AccountBackup.DB_NAME}").apply { parentFile?.mkdirs() }
        val media = LinkedHashMap<String, File>()
        var messageIds = emptyList<String>()
        val counts = LinkedHashMap<String, Long>()
        DriverManager.getConnection("jdbc:sqlite:${db.path}").use { sql ->
            createSchema(sql)
            fillDatabase(sql)
            // Wie PairingArchive.cleanSnapshot: Feed begrenzen, dann bereinigen – in einer Transaktion.
            sql.autoCommit = false
            for ((statement, args) in PairingArchive.feedCleanup(a)) exec(sql, statement, *args)
            for (statement in PairingArchive.CLEANUP) if (statement.contains('?')) exec(sql, statement, now, now) else exec(sql, statement)
            collectMedia(sql, work, media)
            sql.commit()
            sql.autoCommit = true
            sql.createStatement().use { it.execute("VACUUM") }
            messageIds = query(sql, "SELECT id FROM messages ORDER BY timestamp, id").map { it[0] as String }
            for (table in query(sql, "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").map { it[0] as String }) {
                val n = (query(sql, "SELECT COUNT(*) FROM `$table`").single()[0] as Number).toLong()
                if (n > 0) counts[table] = n
            }
            checkCleaned(sql)
        }
        // Was cleanSnapshot einsammelt: Vorschauen (schon …_preview.jpg), Video-Vorschaubild, Karte, Sticker und das Feed-Foto
        // wie sie sind; das Video selbst (files/<ID>.bin) bleibt auf dem Hauptgerät.
        assertEquals(
            listOf("media/b3_preview.jpg", "media/b7_thumb.jpg", stickerMessagePath, "cards/c1.vcf", "media/g4_preview.jpg", "media/feed_A_p1.jpg")
                .map { "files/$it" }.sorted(),
            media.keys.sorted(),
        )

        // Wie PairingArchive.export: Datenbank, Zustände des Feeds, Bilderordner, dann die Dateien der Nachrichten.
        val dbFiles = listOf("db/${db.name}" to db)
        val state = AccountBackup.STATE_FILES.map { "files/$it" to File(work, "files/$it") }.filter { it.second.isFile }
        val images = listOf("avatars", "banners", "stickers", "emoji").flatMap { folder ->
            val root = File(work, "files/$folder")
            root.walkTopDown().filter { it.isFile }.sortedBy { it.path }.map { "files/$folder/" + it.relativeTo(root).path to it }.toList()
        }
        val files = state + images + media.toList()
        assertEquals(stagedFiles.keys.map { "files/$it" }.sorted(), files.map { it.first }.sorted())
        val pending = PairingArchive.PendingSettings(settings(), filesDir, mapOf(a to "Pixel 8", d to "iPhone von Anna"), snapshotAt = at)
        val manifest = AccountBackup.Manifest(
            format = AccountBackup.FORMAT,
            createdAt = at,
            publicKey = a,
            name = "Anna",
            filesDir = filesDir,
            media = false,
            dbVersion = DB_VERSION,
            videos = false,
            bytes = (files + dbFiles).sumOf { it.second.length() },
            appVersion = "1.9.0",
            mode = AccountBackup.MODE_PAIR,
        )
        val entries = dbFiles + files
        val fresh = contentOf(
            listOf(
                "manifest.json" to AccountBackup.json.encodeToString(AccountBackup.Manifest.serializer(), manifest).toByteArray(),
                "account/settings.json" to AccountBackup.json.encodeToString(PairingArchive.PendingSettings.serializer(), pending).toByteArray(),
            ) + entries.map { it.first to it.second.readBytes() },
            work,
        )
        val file = archiveFile(fresh, work) {
            val out = ByteArrayOutputStream()
            runBlocking { PairingArchive.write(out, deviceKeys.publicKey, manifest, pending, entries) }
            out.toByteArray()
        }

        return buildJsonObject {
            put("account", a)
            put("device", d)
            put("devicePrivate", deviceKeys.privateKey.toHex())
            put("filesDir", filesDir)
            put("at", at)
            put("now", now)
            put("file", file)
            putJsonObject("expect") {
                put("B", b)
                put("C", c)
                put("E", e)
                put("F", f)
                put("B2", b2)
                put("pseudonym", pseudonym)
                put("anonMember", anon)
                put("G", g)
                put("L", l)
                put("P", p)
                put("stickerId", stickerId)
                put("stickerPackId", packId)
                put("chatListId", chatListId)
                put("fileId", f7)
                put("inviteSecret", inviteSecret)
                putJsonArray("entries") {
                    add("manifest.json")
                    add("account/settings.json")
                    entries.forEach { add(it.first) }
                }
                putJsonObject("images") {
                    for (path in listOf("avatars/self.jpg", "avatars/contact_B.jpg", "avatars/group_G.jpg", "media/b3_preview.jpg", "media/b7_thumb.jpg", "media/g4_preview.jpg", "media/feed_A_p1.jpg")) {
                        put(path, stagedFiles.getValue(path).toHex())
                    }
                }
                putJsonObject("avatarHash") {
                    put("self", MediaFiles.avatarHash(selfJpg))
                    put("contactB", MediaFiles.avatarHash(contactJpg))
                    put("groupG", MediaFiles.avatarHash(groupJpg))
                }
                put("stickerWebp", webp.toHex())
                put("stickerMessagePath", "$filesDir/$stickerMessagePath")
                put("sticker", sticker)
                put("vcard", vcard)
                put("mentions", mentions)
                put("pollOptions", pollOptions)
                put("feedReactions", Feeds.encodeReactions(listOf("👍" to 1)))
                put("feedTags", Feeds.encodeTags(Feeds.tags(p1Text)))
                putJsonObject("auth") {
                    put("p1", p1Auth.toHex())
                    put("c1", c1Auth.toHex())
                    put("p2", p2Auth.toHex())
                }
                put("groupTrust", trust.toHex())
                put("mailboxes", mailboxes)
                putJsonObject("ownList") {
                    put("body", ownList.body.toHex())
                    put("sig", ownList.sig.toHex())
                }
                putJsonObject("bList") {
                    put("body", bList.body.toHex())
                    put("sig", bList.sig.toHex())
                }
                put("feedSeen", feedSeen)
                put("feedFollowPolicy", followPolicy)
                putJsonArray("messages") { messageIds.forEach { add(it) } }
                putJsonObject("rows") { counts.forEach { (table, n) -> put(table, n) } }
            }
        }
    }

    private fun settings() = AccountSettings(
        name = "Anna",
        about = "Hallo Welt",
        avatarPath = "$filesDir/avatars/self.jpg",
        avatarHash = MediaFiles.avatarHash(selfJpg),
        profileVersion = at - 1000,
        readReceipts = false,
        typingIndicators = true,
        profilePhotoVisibility = 1,
        aboutVisibility = 2,
        lastSeenVisibility = 1,
        onlineVisibility = 1,
        groupsAddPolicy = 1,
        silenceUnknownCallers = true,
        defaultDisappearingMs = 86_400_000,
        linkPreviews = false,
        mapPreviews = false,
        storyPrivacy = 1,
        storyExcept = setOf(c),
        storyAllowSave = false,
        storyMuted = setOf(b),
        pushEndpoint = "https://push.example/abc",
    )

    // ---------------------------------------------------------------- Datenbank

    private fun fillDatabase(sql: Connection) {
        // Kontakte
        contact(sql, b, "Bert", "alias" to "Bertie", "saved" to true, "verified" to true, "avatarPath" to "$filesDir/avatars/contact_B.jpg",
            "avatarHash" to MediaFiles.avatarHash(contactJpg), "profileVersion" to 7L, "pushEndpoint" to "https://push.example/b",
            "lastSeen" to at - 5_000, "profileSentVersion" to at - 1000, "features" to (Hello.FEATURE_DEVICE_LISTS or Hello.FEATURE_MULTI_DEVICE))
        contact(sql, c, "Clara", "saved" to true, "about" to "Bin unterwegs")
        contact(sql, e, "Eve", "blocked" to true)
        contact(sql, f, "Fritz")
        insert(sql, "peer_nodes", "key" to b, "nodes" to NodeHints.encode(listOf("node-a.example:47480", "node-b.example:47480")),
            "source" to NodeHints.SOURCE_SELF, "version" to at - 70_000, "updatedAt" to at - 69_000, "mailboxes" to mailboxes)

        // Geräte: eigene Liste (nur dieses Hauptgerät), Liste von B mit Tablet B2
        insert(sql, "device_lists", "accountKey" to a, "version" to 1L, "issuedAt" to at - 900_000, "body" to ownList.body, "signature" to ownList.sig,
            "verifiedAt" to at - 900_000)
        insert(sql, "device_lists", "accountKey" to b, "version" to 2L, "issuedAt" to at - 800_000, "body" to bList.body, "signature" to bList.sig,
            "verifiedAt" to at - 790_000)
        insert(sql, "devices", "deviceKey" to a, "accountKey" to a, "kind" to DeviceKind.PHONE, "flags" to DeviceEntry.PRIMARY, "addedAt" to at - 900_000)
        insert(sql, "devices", "deviceKey" to b, "accountKey" to b, "kind" to DeviceKind.PHONE, "flags" to DeviceEntry.PRIMARY, "addedAt" to at - 850_000)
        insert(sql, "devices", "deviceKey" to b2, "accountKey" to b, "kind" to DeviceKind.TABLET, "flags" to 0, "addedAt" to at - 800_000)
        insert(sql, "push_endpoints", "deviceKey" to b2, "accountKey" to b, "endpoint" to "https://push.example/b2", "updatedAt" to at - 780_000)

        // Unterhaltungen
        conversation(sql, b, ConversationType.DIRECT, "peerKey" to b, "lastMessageId" to "m-l1b", "lastActivity" to ts(13),
            "pinned" to true, "muted" to true, "favorite" to true)
        conversation(sql, c, ConversationType.DIRECT, "peerKey" to c, "lastMessageId" to "m-c1", "lastActivity" to ts(14),
            "archived" to true, "locked" to true, "disappearingMs" to 604_800_000L, "draft" to "Entwurf")
        conversation(sql, e, ConversationType.DIRECT, "peerKey" to e, "lastMessageId" to "m-e1", "lastActivity" to ts(15))
        conversation(sql, g, ConversationType.GROUP, "title" to "Wanderclub", "lastMessageId" to "m-g4", "lastActivity" to ts(19), "unreadCount" to 1,
            "groupVersion" to 5L, "inviteSecret" to inviteSecret, "description" to "Berge und Seen", "pinAdminsOnly" to true,
            "avatarPath" to "$filesDir/avatars/group_G.jpg", "avatarHash" to MediaFiles.avatarHash(groupJpg))
        conversation(sql, l, ConversationType.BROADCAST, "title" to "Familie", "lastMessageId" to "m-l1", "lastActivity" to ts(13))
        conversation(sql, p, ConversationType.GROUP, "title" to "Geheim", "lastMessageId" to "m-p1", "lastActivity" to ts(20), "groupVersion" to 1L,
            "selfKey" to pseudonym)
        insert(sql, "identities", "key" to pseudonym, "sealedPrivateKey" to fill(60, 0x5a), "name" to "Anonym", "groupId" to p, "createdAt" to at - 400_000)

        // Mitglieder, Sperren, Vertrauen
        member(sql, g, a, "Anna", "admin" to true)
        member(sql, g, b, "Bert", "moderator" to true)
        member(sql, g, f, "Fritz")
        member(sql, l, b, "Bert")
        member(sql, l, c, "Clara")
        member(sql, p, pseudonym, "Anonym", "anonymous" to true)
        member(sql, p, anon, "Nachtfalter", "admin" to true, "anonymous" to true)
        insert(sql, "group_bans", "groupId" to g, "memberKey" to e, "name" to "Eve", "bannedAt" to at)
        insert(sql, "group_trust", "groupId" to g, "data" to trust, "updatedAt" to at - 20_000)

        // Nachrichten: Chat mit B
        message(sql, "m-b1", b, b, false, MessageKind.TEXT, ts(0), "text" to "Hallo Anna", "starredAt" to at - 30_000)
        message(sql, "m-b2", b, a, true, MessageKind.TEXT, ts(1), "text" to "Hallo Bert", "replyToId" to "m-b1", "status" to MessageStatus.DELIVERED)
        message(sql, "m-b3", b, b, false, MessageKind.IMAGE, ts(2), "mediaPath" to "$filesDir/media/b3_preview.jpg", "mediaWidth" to 8, "mediaHeight" to 6,
            "albumId" to "alb1", "albumIndex" to 0)
        message(sql, "m-b4", b, a, true, MessageKind.VOICE, ts(3), "mediaPath" to null, "mediaDuration" to 3000,
            "waveform" to byteArrayOf(0, 40, 80, 120, -96, -56, -16, -1), "status" to MessageStatus.READ)
        message(sql, "m-b5", b, b, false, MessageKind.POLL, ts(4), "text" to "Pizza?")
        message(sql, "m-b6", b, a, true, MessageKind.LOCATION, ts(5), "latitude" to 52.520008, "longitude" to 13.404954, "accuracy" to 15.0)
        message(sql, "m-b7", b, b, false, MessageKind.FILE, ts(6), "fileId" to f7, "mediaPath" to "$filesDir/media/b7_thumb.jpg",
            "mediaWidth" to 640, "mediaHeight" to 360, "mediaDuration" to 12_000)
        message(sql, "m-b8", b, b, false, MessageKind.TEXT, ts(7), "deleted" to true)
        message(sql, "m-b9", b, b, false, MessageKind.IMAGE, ts(8), "viewOnce" to true, "mediaPath" to "$filesDir/media/b9.jpg", "mediaWidth" to 8, "mediaHeight" to 6)
        message(sql, "m-b10", b, a, true, MessageKind.TEXT, ts(9), "text" to "Bearbeitet", "editedAt" to at - 2_000, "status" to MessageStatus.READ)
        message(sql, "m-b11", b, "", false, MessageKind.SYSTEM, ts(10), "text" to "Hinweis", "status" to MessageStatus.READ)
        message(sql, "m-b12", b, b, false, MessageKind.CALL, ts(11), "text" to "Verpasster Sprachanruf", "status" to MessageStatus.READ)
        message(sql, "m-b13", b, a, true, MessageKind.IMAGE, ts(12), "mediaPath" to "$filesDir/$stickerMessagePath", "mediaWidth" to 1, "mediaHeight" to 1,
            "sticker" to sticker, "status" to MessageStatus.DELIVERED)
        // Rundnachricht: Original in L, Kopien in den Einzelchats
        message(sql, "m-l1", l, a, true, MessageKind.TEXT, ts(13), "text" to "Rundnachricht", "broadcastId" to "m-l1")
        message(sql, "m-l1b", b, a, true, MessageKind.TEXT, ts(13), "text" to "Rundnachricht", "broadcastId" to "m-l1")
        message(sql, "m-l1c", c, a, true, MessageKind.TEXT, ts(13), "text" to "Rundnachricht", "broadcastId" to "m-l1")
        message(sql, "m-c1", c, c, false, MessageKind.CONTACT, ts(14), "text" to "Max Muster", "mediaPath" to "$filesDir/cards/c1.vcf")
        message(sql, "m-e1", e, e, false, MessageKind.TEXT, ts(15), "text" to "Spam")
        message(sql, "m-g1", g, b, false, MessageKind.TEXT, ts(16), "text" to "@Anna komm mit", "mentions" to mentions, "mentionsMe" to true)
        message(sql, "m-g2", g, a, true, MessageKind.TEXT, ts(17), "text" to "Bin dabei")
        message(sql, "m-g3", g, f, false, MessageKind.TEXT, ts(18), "text" to "Antwort", "threadRootId" to "m-g1")
        message(sql, "m-g4", g, b, false, MessageKind.IMAGE, ts(19), "mediaPath" to "$filesDir/media/g4_preview.jpg", "mediaWidth" to 6, "mediaHeight" to 8,
            "read" to false)
        message(sql, "m-p1", p, anon, false, MessageKind.TEXT, ts(20), "text" to "Psst")

        insert(sql, "reactions", "messageId" to "m-b1", "reactorKey" to a, "emoji" to "👍", "at" to ts(0) + 500)
        insert(sql, "reactions", "messageId" to "m-b2", "reactorKey" to b, "emoji" to "❤️", "at" to ts(1) + 500)
        insert(sql, "reactions", "messageId" to "m-p1", "reactorKey" to anon, "emoji" to "😮", "at" to ts(20) + 500)
        insert(sql, "polls", "messageId" to "m-b5", "options" to pollOptions, "multiple" to false)
        insert(sql, "poll_votes", "messageId" to "m-b5", "voterKey" to a, "choices" to Polls.encodeChoices(listOf(0)), "at" to ts(4) + 1_000)
        insert(sql, "poll_votes", "messageId" to "m-b5", "voterKey" to b, "choices" to Polls.encodeChoices(listOf(1)), "at" to ts(4) + 500)
        insert(sql, "receipts", "messageId" to "m-b2", "recipientKey" to b, "envelopeId" to envelopeId, "sentAt" to ts(1) + 100, "deliveredAt" to ts(1) + 900)
        insert(sql, "receipts", "messageId" to "m-g2", "recipientKey" to b, "envelopeId" to null, "sentAt" to ts(17) + 100, "deliveredAt" to ts(17) + 400,
            "readAt" to ts(17) + 900)
        insert(sql, "receipts", "messageId" to "m-g2", "recipientKey" to f, "envelopeId" to null, "sentAt" to ts(17) + 100)
        insert(sql, "pins", "messageId" to "m-g1", "conversationId" to g, "byKey" to a, "pinnedAt" to ts(16) + 3_000,
            "until" to ts(16) + 3_000 + Pins.DEFAULT_DURATION, "changedAt" to ts(16) + 3_000)
        insert(sql, "files", "fileId" to f7, "messageId" to "m-b7", "name" to "clip.mp4", "mime" to "video/mp4", "size" to 123_456L, "chunkSize" to 65_536,
            "chunkCount" to 2, "key" to fill(32, 0x78), "hashes" to fill(32, 0x79) + fill(32, 0x7a), "have" to byteArrayOf(0x03), "haveCount" to 2,
            "path" to "$filesDir/files/$f7.bin", "complete" to true, "wanted" to true, "own" to false, "createdAt" to ts(6))
        insert(sql, "calls", "id" to "b12", "peerKey" to b, "outgoing" to false, "startedAt" to ts(11), "durationSec" to 0, "status" to CallStatus.MISSED,
            "video" to false)

        // Was nur auf dem Hauptgerät bleibt (CLEANUP)
        insert(sql, "scheduled_messages", "id" to "s1", "conversationId" to b, "text" to "Erinnerung", "sendAt" to at + 3_600_000, "createdAt" to at - 9_000)
        insert(sql, "stories", "id" to "st1", "authorKey" to a, "kind" to StoryKind.TEXT, "text" to "Status", "background" to -16_744_448, "font" to 0,
            "width" to 0, "height" to 0, "durationMs" to 0, "createdAt" to at - 8_000, "sentAt" to at - 8_000, "expiresAt" to at + 86_392_000, "viewed" to false)
        insert(sql, "envelopes", "id" to envelopeId, "tag" to fill(16, 0x67).toHex(), "ackHash" to fill(16, 0x68).toHex(), "createdAt" to ts(1),
            "expiresAt" to ts(1) + 7 * 86_400_000L, "hops" to 0, "size" to 4, "data" to byteArrayOf(1, 2, 3, 4), "own" to true, "messageId" to "m-b2",
            "recipientKey" to b, "storedAt" to ts(1), "transmitted" to true)
        insert(sql, "feed_scheduled", "id" to "fs1", "sendAt" to at + 86_400_000, "createdAt" to at - 10_000, "text" to "Später")

        // Sticker, eigene Listen, logische Uhren
        insert(sql, "stickers", "id" to stickerId, "mime" to Stickers.MIME_WEBP, "width" to 1, "height" to 1, "size" to webp.size.toLong(),
            "emoji" to "🐱", "favoriteAt" to at, "usedAt" to ts(12), "addedAt" to at - 60_000)
        insert(sql, "sticker_packs", "id" to packId, "name" to "Tiere", "publisher" to "Anna", "position" to 0, "createdAt" to at - 59_000, "updatedAt" to at - 59_000)
        insert(sql, "sticker_pack_items", "packId" to packId, "stickerId" to stickerId, "position" to 0, "addedAt" to at - 59_000)
        insert(sql, "chat_lists", "id" to chatListId, "name" to "Arbeit", "emoji" to "💼", "color" to "blue", "position" to at - 15_000, "createdAt" to at - 15_000)
        insert(sql, "chat_list_members", "listId" to chatListId, "conversationId" to b, "addedAt" to at - 15_000)
        insert(sql, "own_clocks", "item" to "contact:$b:alias", "at" to at - 3_000)
        insert(sql, "own_clocks", "item" to "chat:$c:archived", "at" to at - 2_500)
        insert(sql, "own_clocks", "item" to "setting:readReceipts", "at" to at - 2_000)

        // Feed
        insert(sql, "feed_people", "key" to b, "following" to FeedFollowState.FOLLOWING, "followingAt" to at - 45_000, "follower" to true, "followerAt" to at - 44_000)
        insert(sql, "feed_people", "key" to c, "follower" to true, "followerAt" to at - 43_000)
        insert(sql, "feed_people", "key" to f, "muted" to true)
        feedPost(sql, a, "p1", p1At, p1Text, p1Auth, "mediaPath" to "$filesDir/media/feed_A_p1.jpg", "width" to 6, "height" to 8, "likes" to 1, "replies" to 1,
            "reactions" to Feeds.encodeReactions(listOf("👍" to 1)), "tags" to Feeds.encodeTags(Feeds.tags(p1Text)))
        feedPost(sql, b, "c1", c1At, "Schön!", c1Auth, "replyAuthor" to a, "replyId" to "p1")
        feedPost(sql, b, "p2", p2At, "Hallo Feed", p2Auth, "likes" to 1, "reactions" to Feeds.encodeReactions(listOf(Feeds.DEFAULT_REACTION to 1)),
            "liked" to true, "likedAt" to at - 29_000, "myReaction" to Feeds.DEFAULT_REACTION)
        insert(sql, "feed_likes", "postId" to "p1", "likerKey" to b, "liked" to true, "at" to at - 34_000, "emoji" to "👍")
    }

    /** Nach CLEANUP: Anonymes, Geplantes, Umschläge und Status sind weg, „Einmal ansehen“ ohne Medium, Entwürfe und Sterne leer. */
    private fun checkCleaned(sql: Connection) {
        for (table in listOf("identities", "envelopes", "scheduled_messages", "stories", "feed_scheduled")) {
            assertEquals(table, 0L, (query(sql, "SELECT COUNT(*) FROM $table").single()[0] as Number).toLong())
        }
        assertEquals(emptyList<List<Any?>>(), query(sql, "SELECT id FROM conversations WHERE id = '$p' OR selfKey IS NOT NULL"))
        assertEquals(emptyList<List<Any?>>(), query(sql, "SELECT messageId FROM reactions WHERE messageId = 'm-p1'"))
        assertEquals(listOf(listOf<Any?>(null, null)), query(sql, "SELECT mediaPath, fileId FROM messages WHERE id = 'm-b9'"))
        assertEquals(emptyList<List<Any?>>(), query(sql, "SELECT id FROM conversations WHERE draft IS NOT NULL"))
        assertEquals(emptyList<List<Any?>>(), query(sql, "SELECT id FROM messages WHERE starredAt != 0"))
        assertEquals(3, query(sql, "SELECT authorKey FROM feed_posts").size)
    }

    /** Dateien der verbliebenen Nachrichten und Beiträge – dieselbe Abfrage und dieselbe Wahl wie PairingArchive.cleanSnapshot. */
    private fun collectMedia(sql: Connection, work: File, out: MutableMap<String, File>) {
        val rows = query(
            sql,
            "SELECT mediaPath, CASE WHEN sticker IS NOT NULL THEN ${PairingArchive.STICKER_KIND} ELSE kind END, NULL FROM messages WHERE mediaPath IS NOT NULL " +
                "UNION ALL SELECT linkImagePath, NULL, NULL FROM messages WHERE linkImagePath IS NOT NULL " +
                "UNION ALL SELECT path, NULL, mime FROM files WHERE complete = 1 AND (messageId IN (SELECT id FROM messages) OR ${PairingArchive.FEED_FILE})",
        ).map { Triple(it[0] as String, (it[1] as Number?)?.toInt(), it[2] as String?) } +
            query(sql, "SELECT mediaPath, moreMedia, linkImagePath FROM feed_posts").flatMap { r ->
                Feeds.mediaPaths(r[0] as String?, r[1] as String?, r[2] as String?).map { Triple(it, PairingArchive.FEED_KIND, null) }
            }
        for ((path, kind, mime) in rows.distinctBy { it.first }) {
            if (!path.startsWith("$filesDir/")) continue
            val relative = path.removePrefix("$filesDir/")
            val source = File(work, "files/$relative")
            if (!source.isFile) continue
            when (PairingArchive.mediaCopy(relative, kind, PairContent.PREVIEWS, mime)) {
                PairingArchive.MediaCopy.AS_IS -> out["files/$relative"] = source
                PairingArchive.MediaCopy.PREVIEW -> fail("$relative würde neu als Vorschau kodiert – im Test nur fertige …_preview.jpg")
                PairingArchive.MediaCopy.SKIP -> Unit
            }
        }
    }

    private fun contact(sql: Connection, key: String, name: String, vararg extra: Pair<String, Any?>) = insert(
        sql, "contacts",
        linkedMapOf<String, Any?>(
            "key" to key, "name" to name, "about" to "", "profileVersion" to 0L, "saved" to false, "verified" to false, "blocked" to false,
            "lastSeen" to 0L, "createdAt" to at - 500_000, "profileSentVersion" to 0L,
        ) + extra,
    )

    private fun conversation(sql: Connection, id: String, type: Int, vararg extra: Pair<String, Any?>) = insert(
        sql, "conversations",
        linkedMapOf<String, Any?>(
            "id" to id, "type" to type, "createdAt" to at - 400_000, "lastActivity" to at - 400_000, "unreadCount" to 0, "pinned" to false,
            "muted" to false, "groupVersion" to 0L, "active" to true,
        ) + extra,
    )

    private fun member(sql: Connection, group: String, key: String, name: String, vararg extra: Pair<String, Any?>) = insert(
        sql, "group_members",
        linkedMapOf<String, Any?>("groupId" to group, "memberKey" to key, "name" to name, "admin" to false, "anonymous" to false) + extra,
    )

    /** Wie Room eine MessageEntity schreibt: Pflichtspalten mit den Standardwerten der Klasse, eingehend als DELIVERED. */
    private fun message(sql: Connection, id: String, conv: String, sender: String, outgoing: Boolean, kind: Int, time: Long, vararg extra: Pair<String, Any?>) = insert(
        sql, "messages",
        linkedMapOf<String, Any?>(
            "id" to id, "conversationId" to conv, "senderKey" to sender, "outgoing" to outgoing, "kind" to kind, "mediaWidth" to 0, "mediaHeight" to 0,
            "mediaDuration" to 0, "played" to false, "timestamp" to time, "sentAt" to time,
            "status" to if (outgoing) MessageStatus.SENT else MessageStatus.DELIVERED, "read" to true, "deleted" to false,
        ) + extra,
    )

    /** Beitrag wie FeedRepository.post bzw. store: myVote = 0 (Standard der Klasse, nicht der Spalte). */
    private fun feedPost(sql: Connection, author: String, id: String, time: Long, text: String, auth: ByteArray, vararg extra: Pair<String, Any?>) = insert(
        sql, "feed_posts",
        linkedMapOf<String, Any?>(
            "authorKey" to author, "id" to id, "at" to time, "receivedAt" to time, "text" to text, "sentAt" to time, "auth" to auth, "myVote" to 0,
        ) + extra,
    )

    /** Signatur wie FeedAuth.sign mit dem Kontoschlüssel (Hauptgerät) – nur mit festem Zufall statt Crypto.randomBytes. */
    private fun feedAuth(keys: KeyPair, id: String, sentAt: Long, text: String, images: List<ByteArray>, reply: FeedRef?, seed: Int): ByteArray {
        val author = keys.publicKey.toHex()
        val message = FeedAuth.message(author, id, sentAt, text, images, null, reply, null, null, emptyList())
        val signature = FeedSignature(XEdDSA.sign(keys.privateKey, message, fill(64, seed)))
        assertTrue(FeedAuth.verify(author, signature, message))
        return FeedAuth.encode(signature)!!
    }

    /** Wie DeviceListCodec.sign, mit festem Zufall; die Liste muss DeviceListRules bestehen. */
    private fun signedList(owner: KeyPair, version: Long, issuedAt: Long, devices: List<DeviceEntry>): SignedDeviceList {
        val body = DeviceListCodec.encodeBody(
            DeviceListBody(format = DeviceListCodec.FORMAT, account = owner.publicKey, version = version, issuedAt = issuedAt, devices = devices, revoked = emptyList()),
        )
        val signed = SignedDeviceList(body, XEdDSA.sign(owner.privateKey, "MeshUp-devices/1".toByteArray() + body, fill(64, 0x42)))
        assertTrue(DeviceListRules.check(owner.publicKey.toHex(), signed) is DeviceListRules.Check.Valid)
        return signed
    }

    /** Tabellen, Indizes und room_master_table wie Room sie für die aktuelle Version anlegt, dazu android_metadata wie Android. */
    private fun createSchema(sql: Connection) {
        val database = Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$DB_VERSION.json").readText())
            .jsonObject.getValue("database").jsonObject
        sql.createStatement().use { st ->
            st.execute("CREATE TABLE android_metadata (locale TEXT)")
            st.execute("INSERT INTO android_metadata VALUES ('de_DE')")
            for (entity in database.getValue("entities").jsonArray.map { it.jsonObject }) {
                val table = entity.getValue("tableName").jsonPrimitive.content
                st.execute(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                for (index in entity["indices"]?.jsonArray.orEmpty()) {
                    st.execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            for (query in database.getValue("setupQueries").jsonArray) st.execute(query.jsonPrimitive.content)
            st.execute("PRAGMA user_version = $DB_VERSION")
        }
    }

    private fun insert(sql: Connection, table: String, vararg values: Pair<String, Any?>) = insert(sql, table, linkedMapOf(*values))

    private fun insert(sql: Connection, table: String, values: Map<String, Any?>) {
        val columns = values.keys.joinToString { "`$it`" }
        exec(sql, "INSERT INTO `$table` ($columns) VALUES (${values.keys.joinToString { "?" }})", *values.values.toTypedArray())
    }

    private fun exec(sql: Connection, statement: String, vararg args: Any?) = sql.prepareStatement(statement).use { ps ->
        args.forEachIndexed { i, v ->
            when (v) {
                null -> ps.setNull(i + 1, Types.NULL)
                is Boolean -> ps.setInt(i + 1, if (v) 1 else 0)
                is ByteArray -> ps.setBytes(i + 1, v)
                is Int -> ps.setInt(i + 1, v)
                is Long -> ps.setLong(i + 1, v)
                is Double -> ps.setDouble(i + 1, v)
                is String -> ps.setString(i + 1, v)
                else -> error("Typ ${v::class} für $statement")
            }
        }
        ps.executeUpdate()
    }

    private fun query(sql: Connection, statement: String): List<List<Any?>> = sql.prepareStatement(statement).use { ps ->
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) add((1..rs.metaData.columnCount).map { rs.getObject(it) }) }
        }
    }

    // ---------------------------------------------------------------- Stabilität

    /** Die bisherige Datei, solange sie entschlüsselt dasselbe enthält – sonst eine neue aus [build]. */
    private fun archiveFile(fresh: Map<String, String>, work: File, build: () -> ByteArray): String {
        val old = File(dir, name).takeIf { it.exists() }?.let { Json.parseToJsonElement(it.readText()).jsonObject["file"]?.jsonPrimitive?.content }
        if (old != null && runCatching { contentOf(open(old.hexToBytes()), work) == fresh }.getOrDefault(false)) return old
        val bytes = build()
        assertEquals(fresh, contentOf(open(bytes), work))
        return bytes.toHex()
    }

    /** Einträge der Kopplungsdatei, entschlüsselt mit dem Geräteschlüssel D – wie PairingArchive.stage bis zum Ende gelesen. */
    private fun open(file: ByteArray): List<Pair<String, ByteArray>> {
        val plain = BackupFormat.open(ByteArrayInputStream(file)).decryptWith(deviceKeys.privateKey).readBytes()
        return buildList {
            ZipInputStream(ByteArrayInputStream(plain)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) add(entry.name to zip.readBytes())
                }
            }
        }
    }

    /** Vergleichbarer Inhalt: je Eintrag die Bytes als Hex, die Datenbank als geordneter Auszug. */
    private fun contentOf(entries: List<Pair<String, ByteArray>>, work: File): Map<String, String> = entries.associate { (name, bytes) ->
        name to if (name.startsWith("db/")) {
            val copy = File.createTempFile("dump", ".db", work)
            try {
                copy.writeBytes(bytes)
                dump(copy)
            } finally {
                copy.delete()
            }
        } else {
            bytes.toHex()
        }
    }

    /** Schema, user_version und jede Tabelle nach allen Spalten sortiert; BLOBs als Hex. */
    private fun dump(file: File): String = DriverManager.getConnection("jdbc:sqlite:${file.path}").use { sql ->
        fun text(v: Any?): String = when (v) {
            null -> "NULL"
            is ByteArray -> "X'${v.toHex()}'"
            else -> "${v::class.simpleName}:$v"
        }
        buildString {
            append("user_version=").append(text(query(sql, "PRAGMA user_version").single()[0])).append('\n')
            for (row in query(sql, "SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY type, name")) append(row.joinToString("|") { text(it) }).append('\n')
            for (table in query(sql, "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").map { it[0] as String }) {
                val n = query(sql, "PRAGMA table_info(`$table`)").size
                append("## ").append(table).append('\n')
                for (row in query(sql, "SELECT * FROM `$table` ORDER BY ${(1..n).joinToString()}")) append(row.joinToString("|") { text(it) }).append('\n')
            }
        }
    }

    /** Kleines echtes JPEG mit festem Muster (je [seed] anders). */
    private fun jpeg(width: Int, height: Int, seed: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until height) for (x in 0 until width) {
            val r = (seed * 40 + x * 30) and 0xff
            val gr = (seed * 17 + y * 40) and 0xff
            val bl = (seed * 90 + x * y * 5) and 0xff
            image.setRGB(x, y, (r shl 16) or (gr shl 8) or bl)
        }
        val out = ByteArrayOutputStream()
        assertTrue(ImageIO.write(image, "jpg", out))
        val bytes = out.toByteArray()
        val decoded = ImageIO.read(ByteArrayInputStream(bytes))
        assertNotNull(decoded)
        assertEquals(width to height, decoded.width to decoded.height)
        return bytes
    }
}
