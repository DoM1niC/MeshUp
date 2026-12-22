package eu.threedns.meshup.ios

import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.backup.KdfParams
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.CustomEmojis
import eu.threedns.meshup.data.FeedSchedule
import eu.threedns.meshup.data.ScheduledMedia
import eu.threedns.meshup.data.db.CommunityInviteState
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.DB_VERSION
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.groups.GroupTrust
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.NetLoginFlow
import eu.threedns.meshup.mesh.protocol.NetNetwork
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.util.Mentions
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Types
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Vectors/kotlin-backup-room.json: ein Backup mit Passwort, wie AccountBackup.export es schreibt (Reihenfolge der Einträge, Manifest,
 * Schlüssel, Pseudonyme, DataStore, Datenbank im echten Schema, Dateien) – mit allem, was über Kontakte und Chats hinausgeht
 * (die stehen schon in kotlin-pair-room.json): anonyme Gruppe, MeshUp-Community, verbundenes Netz, Status, Geplantes, Notruf,
 * Zustellung, Hintergründe. Der iOS-Core übernimmt es als Backup und als Umzug (AndroidAccountVectorTests.swift).
 *
 * Umgekehrt liest [iosMoveOfThatAccountMatches] die Umzugsdatei, die ein iPhone mit diesem Konto danach für ein Android-Handy schreibt
 * (Vectors/ios-backup-room.json), mit dem Code der App und vergleicht sie Zeile für Zeile mit dem Anfang.
 *
 * Alle Schlüssel sind Testwerte. Die Datei hat einen zufälligen ephemeren Schlüssel und bleibt, solange sie entschlüsselt dasselbe enthält.
 */
class IosBackupRoomVectorsTest {
    private val dir = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors")
    private val name = "kotlin-backup-room.json"

    private val at = 1791727402000L
    private val later = at + 12 * 3_600_000L
    private val filesDir = "/data/user/0/eu.threedns.meshup/files"
    private val password = "Testpasswort für das Backup"
    private val kdf = KdfParams(memoryKib = 8 * 1024, iterations = 1, parallelism = 1)
    private val salt = fill(16, 7)

    private val accountKeys = KeyPair.fromPrivate(fill(32, 0x11))
    private val tabletKeys = KeyPair.fromPrivate(fill(32, 0x21))
    private val pseudonymKeys = KeyPair.fromPrivate(fill(32, 0x17))
    private val a = accountKeys.publicKey.toHex()
    private val tablet = tabletKeys.publicKey.toHex()
    private val pseudonym = pseudonymKeys.publicKey.toHex()
    private val b = KeyPair.fromPrivate(fill(32, 0x12)).publicKey.toHex()
    private val anon = KeyPair.fromPrivate(fill(32, 0x18)).publicKey.toHex()
    private val bridge = KeyPair.fromPrivate(fill(32, 0x19)).publicKey.toHex()
    private val delivery = KeyPair.fromPrivate(fill(32, 0x1a)).publicKey.toHex()

    private val p = "11111111-2222-4333-8444-555555555555"
    private val k = "22222222-3333-4444-8555-666666666666"
    private val q = "33333333-4444-4555-8666-777777777777"
    private val g = "44444444-5555-4666-8777-888888888888"

    private val direct = NetIds.chat(bridge, "!d1:${NetIds.SERVER}")
    private val netGroup = NetIds.chat(bridge, "!g1:${NetIds.SERVER}")
    private val space = NetIds.chat(bridge, "!s1:${NetIds.SERVER}")
    private val invited = NetIds.chat(bridge, "!s2:${NetIds.SERVER}")
    private val kim = NetIds.ghost(bridge, "whatsapp", "@whatsapp_4917:${NetIds.SERVER}")
    private val lee = NetIds.ghost(bridge, "whatsapp", "@whatsapp_4918:${NetIds.SERVER}")

    private fun bytes(text: String) = text.toByteArray()
    private val emojiBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + fill(40, 3)
    private val emojiFile = Crypto.sha256(emojiBytes).toHex() + ".png"

    private val files: Map<String, ByteArray> = linkedMapOf(
        "avatars/community.jpg" to bytes("Bild der Community"),
        "avatars/kim.jpg" to bytes("Bild von Kim"),
        "emoji/$emojiFile" to emojiBytes,
        "media/bahn.jpg" to bytes("Foto aus dem Netz"),
        "media/story.jpg" to bytes("Foto des Status"),
        "scheduled/s-medien/0.jpg" to bytes("Original eins"),
        "scheduled/s-medien/1.mp4" to bytes("Original-Video"),
        "scheduled/f1/0.jpg" to bytes("Foto des Beitrags"),
        "wallpaper/w.jpg" to bytes("Hintergrund für alle"),
        "wallpaper/chats/b.jpg" to bytes("Hintergrund bei Bert"),
    )

    private fun <T> json(serializer: kotlinx.serialization.KSerializer<T>, value: T) = Json.encodeToString(serializer, value)
    private val strings = ListSerializer(String.serializer())
    private val mentions = Mentions.encode(listOf(Mention(b, 0, 5)))!!
    private val ownList = DeviceListCodec.encodeBody(
        DeviceListBody(
            format = DeviceListCodec.FORMAT, account = accountKeys.publicKey, version = 2, issuedAt = at - 900_000, revoked = emptyList(),
            devices = listOf(
                DeviceEntry(key = accountKeys.publicKey, kind = DeviceKind.PHONE, flags = DeviceEntry.PRIMARY, addedAt = at - 950_000),
                DeviceEntry(
                    key = tabletKeys.publicKey, kind = DeviceKind.TABLET, flags = 0, addedAt = at - 900_000,
                    proof = XEdDSA.sign(tabletKeys.privateKey, "MeshUp-device/1".toByteArray() + accountKeys.publicKey, fill(64, 0x41)),
                ),
            ),
        ),
    ).let { SignedDeviceList(it, XEdDSA.sign(accountKeys.privateKey, "MeshUp-devices/1".toByteArray() + it, fill(64, 0x42))) }
    private val trust = GroupTrust(founder = accountKeys.publicKey, nonce = fill(16, 0x44), lists = listOf(ownList), lastBy = a, state = fill(50, 0x45))
    private val groupTrust = GroupTrust(founder = accountKeys.publicKey, nonce = fill(16, 0x46), lastBy = b, state = fill(40, 0x48), adminState = fill(40, 0x48))
    private val media = ScheduledMedia(
        quality = MediaQuality.HIGH.name,
        parts = listOf(
            ScheduledMedia.Part(file = "0.jpg", kind = ScheduledMedia.IMAGE, mime = "image/jpeg", size = 13, caption = "@Bert Eins", mentions = mentions),
            ScheduledMedia.Part(file = "1.mp4", kind = ScheduledMedia.VIDEO, mime = "video/mp4", size = 14, clipStartMs = 500, clipEndMs = 2_500),
        ),
    )
    private val post = FeedSchedule.Content(images = listOf("0.jpg"), pollOptions = listOf("Ja", "Nein"), pollDays = 3)

    @Test
    fun backupRoomVectorsMatchTheCommittedFile() = inWork { work ->
        val db = database(work)
        val manifest = AccountBackup.Manifest(
            format = AccountBackup.FORMAT, createdAt = at, publicKey = a, name = "Anna", filesDir = filesDir, media = true, dbVersion = DB_VERSION, videos = true,
            bytes = db.length() + files.values.sumOf { it.size.toLong() }, appVersion = "1.9.0",
        )
        val prefs = mutablePreferencesOf(
            booleanPreferencesKey("onboarded") to true, stringPreferencesKey("profile_name") to "Anna", booleanPreferencesKey("read_receipts") to false,
            stringPreferencesKey("chat_wallpaper") to "$filesDir/wallpaper/w.jpg", intPreferencesKey("chat_wallpaper_dim") to 20,
            booleanPreferencesKey("chat_wallpaper_pattern") to false, booleanPreferencesKey("sos_enabled") to true, stringSetPreferencesKey("sos_contacts") to setOf(b),
            booleanPreferencesKey("sos_relay") to false,
        )
        val store = ByteArrayOutputStream().also { runBlocking { PreferencesFileSerializer.writeTo(prefs, it) } }.toByteArray()
        // Reihenfolge und Namen wie AccountBackup.export.
        val entries = listOf(
            "manifest.json" to AccountBackup.json.encodeToString(AccountBackup.Manifest.serializer(), manifest).toByteArray(),
            "keys/identity.key" to accountKeys.privateKey,
            "keys/pseudonyms.json" to """[{"key":"$pseudonym","privateKey":"${pseudonymKeys.privateKey.toHex()}"}]""".toByteArray(),
            "datastore/settings.preferences_pb" to store,
            "db/${AccountBackup.DB_NAME}" to db.readBytes(),
        ) + files.map { "files/${it.key}" to it.value }
        IosVectors.check(name, buildJsonObject {
            put("account", a)
            put("password", password)
            put("at", at)
            put("filesDir", filesDir)
            put("file", archive(entries, work))
            putJsonObject("expect") {
                for ((key, value) in listOf(
                    "bert" to b, "tablet" to tablet, "pseudonym" to pseudonym, "pseudonymPrivate" to pseudonymKeys.privateKey.toHex(), "anonymous" to p, "delivery" to delivery,
                    "community" to k, "announcements" to q, "group" to g, "bridge" to bridge, "direct" to direct, "netGroup" to netGroup, "space" to space, "invitedSpace" to invited,
                    "kim" to kim, "lee" to lee, "emojiFile" to emojiFile, "communityState" to trust.state!!.toHex(), "groupAdminState" to groupTrust.adminState!!.toHex(),
                )) put(key, value)
                putJsonObject("files") { files.forEach { (path, data) -> put(path, data.toHex()) } }
            }
        })
    }

    /** iPhone → Android: dieselben Zeilen, wie sie am Anfang in der App standen. */
    @Test
    fun iosMoveOfThatAccountMatches() = inWork { work ->
        val file = File(dir, "ios-backup-room.json")
        if (!file.exists()) return@inWork
        val o = Json.parseToJsonElement(file.readText()).jsonObject
        val move = o.getValue("move").jsonPrimitive.content.hexToBytes()
        val device = o.getValue("devicePrivate").jsonPrimitive.content.hexToBytes()
        val entries = LinkedHashMap<String, ByteArray>()
        for ((entry, data) in unzip(BackupFormat.open(ByteArrayInputStream(move)).decryptWith(device).readBytes())) entries[entry] = data

        // Private Schlüssel stehen nur, wo stageImport sie erwartet.
        val keys = Json.parseToJsonElement(entries.getValue("keys/pseudonyms.json").decodeToString()).jsonArray.map { it.jsonObject }
        assertEquals(listOf(pseudonym to pseudonymKeys.privateKey.toHex()), keys.map { it.getValue("key").jsonPrimitive.content to it.getValue("privateKey").jsonPrimitive.content })
        val prefs = runBlocking { PreferencesFileSerializer.readFrom(ByteArrayInputStream(entries.getValue("datastore/settings.preferences_pb"))) }
        val wallpaper = prefs[stringPreferencesKey("chat_wallpaper")]!!
        assertEquals("Hintergrund für alle", entries.getValue("files/" + wallpaper.removePrefix("$filesDir/")).decodeToString())
        assertEquals(20, prefs[intPreferencesKey("chat_wallpaper_dim")])
        assertEquals(false, prefs[booleanPreferencesKey("chat_wallpaper_pattern")])
        assertEquals(true, prefs[booleanPreferencesKey("sos_enabled")])
        assertEquals(setOf(b), prefs[stringSetPreferencesKey("sos_contacts")])
        assertEquals(false, prefs[booleanPreferencesKey("sos_relay")])

        val moved = File(work, "moved.db").apply { writeBytes(entries.getValue("db/${AccountBackup.DB_NAME}")) }
        fun content(path: Any?, source: (String) -> ByteArray?): String? =
            (path as String?)?.let { source(it.removePrefix("$filesDir/"))?.decodeToString() ?: "fehlt: $it" }
        open(database(work)) { before ->
            open(moved) { after ->
                for ((table, columns, where) in compared) {
                    val statement = "SELECT $columns FROM $table${where?.let { " WHERE $it" } ?: ""} ORDER BY $columns"
                    assertEquals(table, text(query(before, statement)), text(query(after, statement)))
                }
                // Bilder und Medien: der Inhalt, die Namen darf das iPhone selbst wählen.
                for (statement in listOf(
                    "SELECT id, avatarPath FROM conversations WHERE id = '$k'", "SELECT id, avatarPath FROM ext_contacts ORDER BY id", "SELECT id, mediaPath FROM messages ORDER BY id",
                    "SELECT id, mediaPath FROM stories ORDER BY id", "SELECT conversationId, 'wallpaper/chats/' || image FROM chat_wallpapers",
                )) {
                    assertEquals(
                        statement,
                        query(before, statement).map { it[0] to content(it[1]) { path -> files[path] } },
                        query(after, statement).map { it[0] to content(it[1]) { path -> entries["files/$path"] } },
                    )
                }
                fun blob(sql: Connection, id: String) = GroupTrust.decode(query(sql, "SELECT data FROM group_trust WHERE groupId = '$id'").single()[0] as ByteArray)!!
                for (id in listOf(k, g)) assertEquals(id, blob(before, id).encode().toHex(), blob(after, id).encode().toHex())
                fun network(sql: Connection) = query(sql, "SELECT networks, upstream, features FROM bridges").single().map { Json.parseToJsonElement(it as String) }
                assertEquals(network(before), network(after))
                assertEquals(listOf(media), query(after, "SELECT media FROM scheduled_messages WHERE media IS NOT NULL").map { ScheduledMedia.decode(it[0] as String) })
                assertEquals(listOf(post), query(after, "SELECT content FROM feed_scheduled").map { FeedSchedule.decode(it[0] as String?) })
                val emoji = query(after, "SELECT emojis, text FROM messages WHERE emojis IS NOT NULL").single()
                assertEquals(listOf(emojiFile), CustomEmojis.shown(emoji[0] as String, emoji[1] as String).map { it.file })
            }
        }
        for (path in listOf("emoji/$emojiFile", "scheduled/s-medien/0.jpg", "scheduled/s-medien/1.mp4", "scheduled/f1/0.jpg")) {
            assertEquals(path, files.getValue(path).toHex(), entries["files/$path"]?.toHex())
        }
    }

    /** Tabelle, verglichene Spalten, Bedingung. Nicht verglichen: Pfade (eigene Namen), Zeitpunkte des Schreibens und Fremdes in envelopes. */
    private val compared = listOf(
        Triple("identities", "key, name, groupId, createdAt", null),
        Triple("pseudonym_devices", "pseudonym, deliveryKey, deviceKey, addedAt", null),
        Triple("conversations", "id, type, peerKey, title, selfKey, active, groupVersion, parentId, announce, description, network, bridgeKey, remoteChatId, netKind, netLogin, " +
            "netTopic, netMemberCount, netSelfAdmin, pinned, muted, unreadCount, lastMessageId", null),
        Triple("group_members", "groupId, memberKey, name, admin, moderator, anonymous", null),
        Triple("community_groups", "communityId, groupId, name, admins, members, announcement, position", null),
        Triple("community_invites", "id, outgoing, peerKey, peerName, name, members, secret, network, bridgeKey, remoteChatId, state", null),
        Triple("bridges", "key, name, addresses, ownerAccount, remoteOwner, pairedAt, version", null),
        Triple("net_logins", "bridgeKey, loginId, network, remoteName, state", null),
        Triple("ext_contacts", "id, bridgeKey, network, remoteUserId, name, identifiers, isBot", null),
        Triple("net_read_marks", "conversationId, readerKey, messageId, messageTime, readAt", null),
        Triple("messages", "id, conversationId, senderKey, outgoing, kind, text, replyToId, timestamp, sentAt, status, read, netTxn, netError, viewOnce, viewedAt", null),
        Triple("reactions", "messageId, reactorKey, emoji, at, emojiImage", null),
        Triple("stories", "id, authorKey, kind, text, background, font, textScale, createdAt, sentAt, expiresAt, viewed, network, netChatId, netEventId, noSave", null),
        Triple("story_views", "storyId, viewerKey, viewedAt, liked, likedAt", null),
        Triple("story_net_links", "storyId, netChatId, txn, netEventId", null),
        Triple("scheduled_messages", "id, conversationId, text, replyToId, sendAt, createdAt, mentions", null),
        Triple("feed_scheduled", "id, sendAt, createdAt, text, attempts", null),
        Triple("chat_wallpapers", "conversationId, color, pattern, dim", null),
        Triple("sos_alerts", "id, senderKey, name, own, startedAt, endedAt, latitude, longitude, recipients", null),
        Triple("sos_responses", "sosId, responderKey, name, kind, at", null),
        Triple("envelopes", "id, tag, ackHash, createdAt, expiresAt, data, messageId, recipientKey, deviceKey, own", "own = 1"),
        Triple("tombstones", "id, ackSecret, expiresAt", null),
        Triple("own_pending", "messageId, kind, recipient, at", null),
        Triple("own_relays", "envelopeId, recipientKey, messageId, origin", null),
        Triple("call_deletions", "id, at", null),
    )

    // ---------------------------------------------------------------- Datenbank

    private fun database(work: File): File {
        val db = File(work, "${AccountBackup.DB_NAME}-${System.nanoTime()}")
        open(db) { sql ->
            createSchema(sql)
            fillDatabase(sql)
            sql.createStatement().use { it.execute("VACUUM") }
        }
        return db
    }

    private fun fillDatabase(sql: Connection) {
        fun contact(key: String, name: String) = insert(sql, "contacts", "key" to key, "name" to name, "saved" to true, "createdAt" to at - 500_000)
        contact(b, "Bert")
        contact(bridge, "Meine Bridge")
        insert(sql, "device_lists", "accountKey" to a, "version" to 2L, "issuedAt" to at - 900_000, "body" to ownList.body, "signature" to ownList.sig, "verifiedAt" to at - 900_000)

        // Einzelchat: Nachricht mit wartendem Umschlag, Geplantes
        conversation(sql, b, ConversationType.DIRECT, "peerKey" to b, "lastMessageId" to "m-b2", "lastActivity" to ts(1))
        message(sql, "m-b1", b, b, false, MessageKind.TEXT, ts(0), "text" to "Hallo Anna")
        message(sql, "m-b2", b, a, true, MessageKind.TEXT, ts(1), "text" to "unterwegs", "status" to MessageStatus.PENDING, "replyToId" to "m-b1")

        // Anonyme Gruppe
        conversation(sql, p, ConversationType.GROUP, "title" to "Geheim", "lastMessageId" to "m-p2", "lastActivity" to ts(3), "groupVersion" to 1L, "selfKey" to pseudonym, "unreadCount" to 1)
        member(sql, p, pseudonym, "Stiller Fuchs", "anonymous" to true)
        member(sql, p, anon, "Nachtfalter", "admin" to true, "anonymous" to true)
        message(sql, "m-p1", p, pseudonym, true, MessageKind.TEXT, ts(2), "text" to "Psst")
        message(sql, "m-p2", p, anon, false, MessageKind.TEXT, ts(3), "text" to "Leise!", "read" to false)
        insert(sql, "identities", "key" to pseudonym, "sealedPrivateKey" to fill(60, 0x5a), "name" to "Stiller Fuchs", "groupId" to p, "createdAt" to at - 400_000)
        insert(sql, "pseudonym_devices", "pseudonym" to pseudonym, "deliveryKey" to delivery, "deviceKey" to tablet, "addedAt" to at - 390_000)

        // MeshUp-Community mit Ankündigungen und einer Gruppe
        conversation(sql, k, ConversationType.COMMUNITY, "title" to "Hausgemeinschaft", "description" to "Alle Etagen", "groupVersion" to 9L, "avatarPath" to "$filesDir/avatars/community.jpg")
        member(sql, k, a, "Anna", "admin" to true)
        insert(sql, "community_groups", "communityId" to k, "groupId" to q, "name" to "Ankündigungen", "admins" to a, "members" to 12, "announcement" to true, "position" to 0)
        insert(sql, "community_groups", "communityId" to k, "groupId" to g, "name" to "Garten", "admins" to "$a,$b", "members" to 2, "announcement" to false, "position" to 1)
        for ((id, title, announce) in listOf(Triple(q, "Ankündigungen", true), Triple(g, "Garten", false))) {
            conversation(sql, id, ConversationType.GROUP, "title" to title, "parentId" to k, "announce" to announce, "groupVersion" to 2L)
            member(sql, id, a, "Anna", "admin" to true)
            member(sql, id, b, "Bert", "moderator" to !announce)
        }
        insert(sql, "group_trust", "groupId" to k, "data" to trust.encode(), "updatedAt" to at - 20_000)
        insert(sql, "group_trust", "groupId" to g, "data" to groupTrust.encode(), "updatedAt" to at - 20_000)
        insert(sql, "community_invites", "id" to "einladung", "communityId" to "55555555-6666-4777-8888-999999999999", "outgoing" to false, "peerKey" to b, "peerName" to "Bert", "name" to "Chor",
            "members" to 4, "announcement" to "66666666-7777-4888-8999-aaaaaaaaaaaa", "secret" to fill(16, 0x55).toHex(), "state" to CommunityInviteState.OPEN, "sentAt" to at - 1_000,
            "until" to later, "updatedAt" to at - 1_000)

        // Verbundenes Netz
        insert(sql, "bridges", "key" to bridge, "name" to "Meine Bridge", "addresses" to "wss://bridge.example/ws", "ownerAccount" to a, "remoteOwner" to "@a_1:${NetIds.SERVER}",
            "pairedAt" to at - 800_000, "version" to "1.12", "gateway" to "0.9", "upstream" to json(MapSerializer(String.serializer(), String.serializer()), mapOf("whatsapp" to "2.3000")),
            "networks" to json(ListSerializer(NetNetwork.serializer()), listOf(NetNetwork("whatsapp", "WhatsApp", listOf(NetLoginFlow("qr", "QR-Code"))))),
            "features" to json(strings, listOf("calls", "stories")), "connected" to true, "createdAt" to at - 810_000)
        insert(sql, "net_logins", "bridgeKey" to bridge, "loginId" to "l1", "network" to "whatsapp", "remoteName" to "Anna", "state" to "CONNECTED", "updatedAt" to at - 700_000)
        for ((id, remote, name) in listOf(Triple(kim, "@whatsapp_4917:${NetIds.SERVER}", "Kim"), Triple(lee, "@whatsapp_4918:${NetIds.SERVER}", "Lee"))) {
            insert(sql, "ext_contacts", "id" to id, "bridgeKey" to bridge, "network" to "whatsapp", "remoteUserId" to remote, "name" to name, "identifiers" to json(strings, listOf("tel:+4917")),
                "avatar" to "mxc://x/$name", "avatarPath" to if (id == kim) "$filesDir/avatars/kim.jpg" else null, "updatedAt" to at - 600_000)
        }
        fun net(id: String, remote: String, kind: String, vararg extra: Pair<String, Any?>) =
            conversation(sql, id, ConversationType.NETWORK, "network" to "whatsapp", "bridgeKey" to bridge, "netLogin" to "l1", "remoteChatId" to remote, "netKind" to kind, *extra)
        net(direct, "!d1:${NetIds.SERVER}", "dm", "peerKey" to kim, "pinned" to true, "lastMessageId" to "txn-3", "lastActivity" to ts(7))
        net(netGroup, "!g1:${NetIds.SERVER}", "group", "title" to "Kegeln", "parentId" to space, "netTopic" to "Donnerstags", "netMemberCount" to 3, "netSelfAdmin" to true, "muted" to true,
            "lastMessageId" to "\$g2:x", "lastActivity" to ts(9), "unreadCount" to 1)
        net(space, "!s1:${NetIds.SERVER}", "space", "title" to "Verein")
        member(sql, netGroup, a, "Anna", "admin" to true, "joinedAt" to 50L)
        // Moderatoren sind in der App zugleich Admin (Networks.members).
        member(sql, netGroup, kim, "Kim", "admin" to true, "moderator" to true, "joinedAt" to 60L)
        member(sql, netGroup, lee, "Lee", "joinedAt" to 70L)
        message(sql, "\$d1:x", direct, kim, false, MessageKind.TEXT, ts(4), "text" to "Hallo aus dem Netz")
        message(sql, "\$d2:x", direct, a, true, MessageKind.TEXT, ts(5), "text" to "bestätigt", "netTxn" to "txn-1", "status" to MessageStatus.DELIVERED, "replyToId" to "\$d1:x")
        message(sql, "txn-2", direct, a, true, MessageKind.TEXT, ts(6), "text" to "wartet", "netTxn" to "txn-2", "status" to MessageStatus.PENDING)
        message(sql, "txn-3", direct, a, true, MessageKind.TEXT, ts(7), "text" to "ging nicht", "netTxn" to "txn-3", "netError" to "send_failed", "status" to MessageStatus.FAILED)
        message(sql, "\$g1:x", netGroup, lee, false, MessageKind.TEXT, ts(8), "text" to "Wer kommt? :kegel:",
            "emojis" to CustomEmojis.encode(listOf(CustomEmojis.Span(11, 7, ":kegel:", emojiFile, 32, 32))))
        message(sql, "\$g2:x", netGroup, kim, false, MessageKind.IMAGE, ts(9), "mediaPath" to "$filesDir/media/bahn.jpg", "mediaWidth" to 8, "mediaHeight" to 6, "read" to false)
        insert(sql, "reactions", "messageId" to "\$g1:x", "reactorKey" to kim, "emoji" to "👍", "at" to ts(8) + 500)
        insert(sql, "reactions", "messageId" to "\$g1:x", "reactorKey" to a, "emoji" to ":kegel:", "at" to ts(8) + 600, "emojiImage" to emojiFile)
        insert(sql, "net_read_marks", "conversationId" to netGroup, "readerKey" to lee, "messageId" to "\$g1:x", "messageTime" to ts(8), "readAt" to ts(8) + 700)
        insert(sql, "community_invites", "id" to invited, "communityId" to invited, "outgoing" to false, "peerKey" to lee, "peerName" to "Lee", "name" to "Zweiter Verein", "members" to 20,
            "network" to "whatsapp", "bridgeKey" to bridge, "remoteChatId" to "!s2:${NetIds.SERVER}", "state" to CommunityInviteState.OPEN, "sentAt" to at - 2_000, "updatedAt" to at - 2_000)

        // Status
        fun story(id: String, author: String, kind: Int, vararg extra: Pair<String, Any?>) = insert(sql, "stories", *(linkedMapOf<String, Any?>(
            "id" to id, "authorKey" to author, "kind" to kind, "textScale" to 1.0, "createdAt" to at - 5_000, "sentAt" to at - 5_001, "expiresAt" to later) + extra).toList().toTypedArray())
        story("st-eigen", a, StoryKind.TEXT, "viewed" to true, "text" to "Moin", "background" to -16_776_961, "font" to 1, "textScale" to 1.5)
        insert(sql, "story_views", "storyId" to "st-eigen", "viewerKey" to b, "viewedAt" to at - 4_000, "liked" to true, "likedAt" to at - 3_900)
        insert(sql, "story_net_links", "storyId" to "st-eigen", "netChatId" to netGroup, "txn" to "t1", "netEventId" to "\$e1")
        story("st-foto", b, StoryKind.IMAGE, "mediaPath" to "$filesDir/media/story.jpg", "width" to 4, "height" to 5, "viewed" to true, "noSave" to true)
        story("st-netz", kim, StoryKind.TEXT, "text" to "aus dem Netz", "network" to "whatsapp", "netChatId" to netGroup, "netEventId" to "\$s1")

        // Geplantes
        insert(sql, "scheduled_messages", "id" to "s-text", "conversationId" to b, "text" to "@Bert Alles Gute", "sendAt" to later, "createdAt" to at - 9_000, "replyToId" to "m-b1", "mentions" to mentions)
        insert(sql, "scheduled_messages", "id" to "s-medien", "conversationId" to b, "text" to "", "sendAt" to later, "createdAt" to at - 8_000, "media" to ScheduledMedia.encode(media))
        insert(sql, "feed_scheduled", "id" to "f1", "sendAt" to later, "createdAt" to at - 7_000, "text" to "Kommt ihr?", "content" to FeedSchedule.encode(post))

        // Hintergrund, Notruf, Zustellung
        insert(sql, "chat_wallpapers", "conversationId" to b, "image" to "b.jpg", "color" to null, "pattern" to false, "dim" to 40, "updatedAt" to at - 6_000)
        insert(sql, "sos_alerts", "id" to "sos1", "senderKey" to b, "name" to "Bert", "own" to false, "startedAt" to at - 90_000, "receivedAt" to at - 89_000, "updatedAt" to at - 80_000,
            "latitude" to 52.5, "longitude" to 13.4, "accuracy" to 12.5, "endedAt" to at - 70_000, "seenAt" to at - 85_000)
        insert(sql, "sos_responses", "sosId" to "sos1", "responderKey" to a, "name" to "Anna", "kind" to 1, "at" to at - 84_000)
        fun envelope(id: Int, own: Boolean, message: String?, device: String?) = insert(sql, "envelopes", "id" to fill(16, id).toHex(), "tag" to fill(16, id + 1).toHex(),
            "ackHash" to fill(16, id + 2).toHex(), "createdAt" to at - 40_000, "expiresAt" to at + 7 * 86_400_000L, "hops" to 5, "size" to 40, "data" to fill(40, id), "own" to own,
            "messageId" to message, "recipientKey" to b, "deviceKey" to device, "storedAt" to at - 40_000, "transmitted" to own)
        envelope(0x61, true, "m-b2", null)
        envelope(0x64, true, null, null)
        envelope(0x67, false, null, null)
        insert(sql, "tombstones", "id" to fill(16, 0x71).toHex(), "ackSecret" to fill(16, 0x72), "createdAt" to at - 30_000, "expiresAt" to at + 7 * 86_400_000L)
        insert(sql, "own_pending", "messageId" to "m-woanders", "kind" to 1, "recipient" to b, "at" to at - 20_000, "createdAt" to at - 20_000)
        insert(sql, "own_relays", "envelopeId" to fill(16, 0x64).toHex(), "recipientKey" to b, "messageId" to "m-tablet", "origin" to tablet, "createdAt" to at - 40_000)
        insert(sql, "call_deletions", "id" to "anruf-weg", "at" to at - 10_000)
    }

    /** Zeit der i-ten Nachricht. */
    private fun ts(i: Int): Long = at - 60_000 + i * 2_000L

    private fun conversation(sql: Connection, id: String, type: Int, vararg extra: Pair<String, Any?>) =
        insert(sql, "conversations", *(linkedMapOf<String, Any?>("id" to id, "type" to type, "createdAt" to at - 400_000, "lastActivity" to at - 400_000, "active" to true) + extra).toList().toTypedArray())

    private fun member(sql: Connection, group: String, key: String, name: String, vararg extra: Pair<String, Any?>) =
        insert(sql, "group_members", "groupId" to group, "memberKey" to key, "name" to name, *extra)

    private fun message(sql: Connection, id: String, conv: String, sender: String, outgoing: Boolean, kind: Int, time: Long, vararg extra: Pair<String, Any?>) =
        insert(sql, "messages", *(linkedMapOf<String, Any?>("id" to id, "conversationId" to conv, "senderKey" to sender, "outgoing" to outgoing, "kind" to kind, "timestamp" to time, "sentAt" to time,
            "status" to if (outgoing) MessageStatus.SENT else MessageStatus.DELIVERED, "read" to true) + extra).toList().toTypedArray())

    private val entities by lazy {
        Json.parseToJsonElement(File("schemas/eu.threedns.meshup.data.db.AppDatabase/$DB_VERSION.json").readText()).jsonObject.getValue("database").jsonObject
    }

    private fun createSchema(sql: Connection) = sql.createStatement().use { st ->
        for (entity in entities.getValue("entities").jsonArray.map { it.jsonObject }) {
            val table = entity.getValue("tableName").jsonPrimitive.content
            for (create in listOf(entity) + entity["indices"]?.jsonArray.orEmpty().map { it.jsonObject }) st.execute(create.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
        }
        for (query in entities.getValue("setupQueries").jsonArray) st.execute(query.jsonPrimitive.content)
        st.execute("PRAGMA user_version = $DB_VERSION")
    }

    /** Pflichtspalten ohne Angabe und ohne Vorgabe im Schema: 0 bzw. leer (die Vorgaben der Entity-Klassen). */
    private val required: Map<String, Map<String, Any>> by lazy {
        entities.getValue("entities").jsonArray.map { it.jsonObject }.associate { e ->
            e.getValue("tableName").jsonPrimitive.content to e.getValue("fields").jsonArray.map { it.jsonObject }
                .filter { it["notNull"]?.jsonPrimitive?.content == "true" && it["defaultValue"] == null }
                .associate { f ->
                    f.getValue("columnName").jsonPrimitive.content to when (f.getValue("affinity").jsonPrimitive.content) {
                        "TEXT" -> ""
                        "BLOB" -> ByteArray(0)
                        else -> 0
                    }
                }
        }
    }

    private fun insert(sql: Connection, table: String, vararg values: Pair<String, Any?>) {
        val row = required.getValue(table) + values
        sql.prepareStatement("INSERT INTO `$table` (${row.keys.joinToString { "`$it`" }}) VALUES (${row.keys.joinToString { "?" }})").use { ps ->
            row.values.forEachIndexed { i, v ->
                when (v) {
                    null -> ps.setNull(i + 1, Types.NULL)
                    is Boolean -> ps.setInt(i + 1, if (v) 1 else 0)
                    else -> ps.setObject(i + 1, v)
                }
            }
            ps.executeUpdate()
        }
    }

    // ---------------------------------------------------------------- Hilfen

    private fun inWork(body: (File) -> Unit) {
        val work = Files.createTempDirectory("backup-room").toFile()
        try {
            body(work)
        } finally {
            work.deleteRecursively()
        }
    }

    private fun <T> open(file: File, body: (Connection) -> T): T = DriverManager.getConnection("jdbc:sqlite:${file.path}").use(body)

    private fun query(sql: Connection, statement: String): List<List<Any?>> = sql.prepareStatement(statement).use { ps ->
        ps.executeQuery().use { rs -> buildList { while (rs.next()) add((1..rs.metaData.columnCount).map { rs.getObject(it) }) } }
    }

    private fun text(rows: List<List<Any?>>) = rows.joinToString("\n") { row -> row.joinToString("|") { if (it is ByteArray) it.toHex() else it.toString() } }

    private fun unzip(data: ByteArray): List<Pair<String, ByteArray>> = buildList {
        ZipInputStream(ByteArrayInputStream(data)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                add(entry.name to zip.readBytes())
            }
        }
    }

    /** Vergleichbarer Inhalt: je Eintrag die Bytes, die Datenbank als Auszug aller Tabellen. */
    private fun contentOf(entries: List<Pair<String, ByteArray>>, work: File): Map<String, String> = entries.associate { (name, data) ->
        name to if (!name.startsWith("db/")) data.toHex() else {
            open(File.createTempFile("dump", ".db", work).apply { writeBytes(data) }) { sql ->
                query(sql, "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").joinToString("\n") { (table) ->
                    val columns = query(sql, "PRAGMA table_info(`$table`)").size
                    "## $table\n" + text(query(sql, "SELECT * FROM `$table` ORDER BY ${(1..columns).joinToString()}"))
                }
            }
        }
    }

    /** Die bisherige Datei, solange sie dasselbe enthält – sonst eine neue. */
    private fun archive(entries: List<Pair<String, ByteArray>>, work: File): String {
        fun decrypt(file: ByteArray) = unzip(BackupFormat.open(ByteArrayInputStream(file)).decrypt(password.toCharArray()).readBytes())
        val fresh = contentOf(entries, work)
        val old = File(dir, name).takeIf { it.exists() }?.let { Json.parseToJsonElement(it.readText()).jsonObject["file"]?.jsonPrimitive?.content }
        if (old != null && runCatching { contentOf(decrypt(old.hexToBytes()), work) == fresh }.getOrDefault(false)) return old
        val zipped = ByteArrayOutputStream()
        ZipOutputStream(zipped).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name).apply { time = at })
                zip.write(data)
                zip.closeEntry()
            }
        }
        val out = ByteArrayOutputStream()
        BackupFormat.writer(out, BackupFormat.recipientFor(password.toCharArray(), kdf, salt), chunkSize = 4096).apply {
            write(zipped.toByteArray())
            finish()
        }
        assertEquals(fresh, contentOf(decrypt(out.toByteArray()), work))
        assertTrue(entries.isNotEmpty())
        return out.toByteArray().toHex()
    }
}
