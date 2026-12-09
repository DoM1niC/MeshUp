package eu.threedns.meshup.ios

import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.backup.BackupRecipient
import eu.threedns.meshup.backup.KdfParams
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.discovery.DiscoveryIds
import eu.threedns.meshup.export.ChatExportFormat
import eu.threedns.meshup.export.ExportArchive
import eu.threedns.meshup.export.ExportClock
import eu.threedns.meshup.export.ExportExtras
import eu.threedns.meshup.export.ExportNames
import eu.threedns.meshup.export.PollText
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.lock.ChatLockCode
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.time.ZoneOffset
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Vectors/kotlin-account.json: Konto und Daten – Chat-Sperre (Geheimcode), „Chat exportieren“ (Text und ZIP), Backup-Container
 * und Kontoarchiv, Kontakte finden (Normalisieren, Argon2id) und die Mehrgeräte-Inhalte (md, mdd, devices, devices-leave,
 * Hello mit Geräten). Die Backup-Datei hat einen zufälligen ephemeren Schlüssel: Sie bleibt, solange die App sie noch so
 * öffnet, wie sie hier steht – sonst entsteht eine neue. Umgekehrt prüft [iosBackupOpensOnAndroid] die Datei, die der iOS-Core
 * schreibt (Vectors/ios-account.json, AccountVectorTests.swift).
 */
class IosAccountVectorsTest {
    private val dir = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors")
    private val de = ResourceTexts.german("strings_export.xml", "strings_data.xml", "strings_cards.xml", "strings_locreq.xml", "strings_threads.xml")
    private val at = 1791727402000L // 2026-10-11 14:03:22 UTC

    @Test
    fun accountVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-account.json", vectors())

    // ---------------------------------------------------------------- Backup

    private val password = "Pásswort ändern 🔐" // „á“ zerlegt: NFC muss es zusammensetzen
    private val kdf = KdfParams(memoryKib = 8 * 1024, iterations = 1, parallelism = 1)
    private val salt = fill(16, 7)
    private val accountKey = KeyPair.fromPrivate(fill(32, 0x11))
    private val filesDir = "/data/user/0/eu.threedns.meshup/files"
    private val media = ByteArray(3000) { (it * 7 % 251).toByte() }

    private fun manifest() = AccountBackup.Manifest(
        format = AccountBackup.FORMAT, createdAt = at, publicKey = accountKey.publicKey.toHex(), name = "Anna", filesDir = filesDir,
        media = true, dbVersion = 1, videos = true, bytes = media.size.toLong(), appVersion = "test",
    )

    /** Archiv wie AccountBackup.export (ohne Datenbank – die gibt es nur auf dem Gerät). */
    private fun archive(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name).apply { time = at })
                zip.write(bytes)
                zip.closeEntry()
            }
            zip.setLevel(Deflater.BEST_SPEED)
            put("manifest.json", AccountBackup.json.encodeToString(AccountBackup.Manifest.serializer(), manifest()).toByteArray())
            put("keys/identity.key", accountKey.privateKey)
            put("keys/pseudonyms.json", "[]".toByteArray())
            zip.setLevel(Deflater.NO_COMPRESSION)
            put("files/media/m1.jpg", media)
        }
        return out.toByteArray()
    }

    private fun entries(zipBytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                out[e.name] = zip.readBytes().toHex()
            }
        }
        return out
    }

    private fun decrypt(file: ByteArray): ByteArray = BackupFormat.open(ByteArrayInputStream(file)).decrypt(password.toCharArray()).readBytes()

    private fun backupFile(): String {
        val existing = File(dir, "kotlin-account.json").takeIf { it.exists() }?.let { Json.parseToJsonElement(it.readText()).jsonObject }
        val old = existing?.get("backup")?.jsonObject?.get("file")?.jsonPrimitive?.content
        if (old != null && runCatching { entries(decrypt(old.hexToBytes())) == entries(archive()) }.getOrDefault(false)) return old
        val recipient = BackupFormat.recipientFor(password.toCharArray(), kdf, salt)
        val out = ByteArrayOutputStream()
        BackupFormat.writer(out, recipient, chunkSize = 1024).apply {
            write(archive())
            finish()
        }
        return out.toByteArray().toHex()
    }

    // ---------------------------------------------------------------- Export

    private fun msg(kind: Int = MessageKind.TEXT, text: String? = null, outgoing: Boolean = false, deleted: Boolean = false, viewOnce: Boolean = false,
                    editedAt: Long = 0, lat: Double? = null, lon: Double? = null, liveUntil: Long = 0, duration: Int = 0) = MessageEntity(
        id = "m1", conversationId = "c1", senderKey = "k", outgoing = outgoing, kind = kind, text = text, timestamp = at, sentAt = at,
        deleted = deleted, viewOnce = viewOnce, editedAt = editedAt, latitude = lat, longitude = lon, liveUntil = liveUntil, mediaDuration = duration,
    )

    private fun exportArchive(): ByteArray {
        val tmp = File.createTempFile("export", ".zip")
        val text = File.createTempFile("export", ".txt").apply { writeText("[11.10.26, 12:03:22] Anna: Hallo\n") }
        val photo = File.createTempFile("photo", ".jpg").apply { writeBytes(media) }
        val doc = File.createTempFile("doc", ".txt").apply { writeText("Dokument ".repeat(50)) }
        try {
            runBlocking {
                ExportArchive.write(
                    tmp, text, "MeshUp-Chat mit Anna.txt", at,
                    listOf(ExportArchive.Part("IMG-20261011-MU0001.jpg", media.size.toLong(), at, photo), ExportArchive.Part("Notiz.txt", doc.length(), at, doc)),
                    { part, out -> (part.source as File).inputStream().use { it.copyTo(out) }; true },
                ) {}
            }
            return tmp.readBytes()
        } finally {
            listOf(tmp, text, photo, doc).forEach { it.delete() }
        }
    }

    private fun vectors(): JsonObject = buildJsonObject {
        // Geheimcode der Chat-Sperre (PBKDF2): fester Salz über ein SecureRandom, das ihn liefert.
        putJsonArray("chatLock") {
            for ((code, s) in listOf("  Geheim Äpfel 🍎 " to fill(16, 1), "SESAM öffne dich" to fill(16, 2), "🍎🍎🍎🍎" to fill(16, 3))) {
                val random = object : SecureRandom() {
                    override fun nextBytes(bytes: ByteArray) { s.copyInto(bytes) }
                }
                addJsonObject {
                    put("code", code)
                    put("normalized", ChatLockCode.normalize(code))
                    put("encoded", ChatLockCode.hash(code, random).encode())
                }
            }
        }
        putJsonObject("export") {
            putJsonArray("stamps") {
                addJsonObject {
                    put("at", at)
                    put("de", ExportClock("dd.MM.yy", "HH:mm:ss", Locale.GERMAN, ZoneOffset.UTC).stamp(at))
                    put("us", ExportClock("MM/dd/yy", "h:mm:ss a", Locale.US, ZoneOffset.UTC).stamp(at))
                    put("day", ExportClock("dd.MM.yy", "HH:mm:ss", Locale.GERMAN, ZoneOffset.UTC).day(at))
                }
            }
            putJsonArray("entries") {
                for ((sender, body) in listOf("Anna" to "Hallo", null to "Hinweis", "Bea" to "Zeile 1\r\nZeile 2\rZeile 3 Zeile 4 Ende\n\n")) {
                    addJsonObject {
                        if (sender != null) put("sender", sender)
                        put("body", body)
                        put("out", ChatExportFormat.entry("[s]", sender, body))
                    }
                }
            }
            val poll = PollText(listOf("Pizza" to 2, "Pasta" to 1, "Salat" to 0), closed = true)
            val bodies = listOf(
                Triple("text", msg(text = "Hallo"), ExportExtras()),
                Triple("edited", msg(text = "Neu", editedAt = at), ExportExtras()),
                Triple("deleted-in", msg(text = "x", deleted = true), ExportExtras()),
                Triple("deleted-out", msg(text = "x", deleted = true, outgoing = true), ExportExtras()),
                Triple("view-once", msg(kind = MessageKind.IMAGE, text = "geheim", viewOnce = true), ExportExtras()),
                Triple("image-omitted", msg(kind = MessageKind.IMAGE, text = " Urlaub "), ExportExtras()),
                Triple("image-attached", msg(kind = MessageKind.IMAGE, text = "Urlaub"), ExportExtras(attached = "IMG-20261011-MU0001.jpg")),
                Triple("image-missing", msg(kind = MessageKind.IMAGE), ExportExtras(missing = true)),
                Triple("voice-attached", msg(kind = MessageKind.VOICE, text = "ignoriert"), ExportExtras(attached = "PTT-20261011-MU0002.ogg")),
                Triple("file-omitted", msg(kind = MessageKind.FILE, text = "Bitte lesen"), ExportExtras(fileName = "Bericht.pdf")),
                Triple("file-missing", msg(kind = MessageKind.FILE), ExportExtras(fileName = "Bericht.pdf", missing = true)),
                Triple("file-attached", msg(kind = MessageKind.FILE), ExportExtras(fileName = "Bericht.pdf", attached = "Bericht.pdf")),
                Triple("location", msg(kind = MessageKind.LOCATION, lat = 52.520008, lon = 13.404954), ExportExtras()),
                Triple("live-location", msg(kind = MessageKind.LOCATION, lat = -33.8688, lon = 151.2093, liveUntil = at + 1), ExportExtras()),
                Triple("poll", msg(kind = MessageKind.POLL, text = " Essen? "), ExportExtras(poll = poll)),
                Triple("location-request-in", msg(kind = MessageKind.LOCATION_REQUEST), ExportExtras()),
                Triple("location-request-out", msg(kind = MessageKind.LOCATION_REQUEST, outgoing = true), ExportExtras()),
            )
            putJsonArray("bodies") {
                for ((name, m, extras) in bodies) {
                    addJsonObject {
                        put("name", name)
                        put("out", ChatExportFormat.body(m, extras, de))
                    }
                }
            }
            putJsonArray("threadMarks") {
                for (root in listOf(null, "", "Kurz", "Eine  sehr\tlange\nWurzel-Nachricht, die mehr als vierzig Zeichen hat", "1234567890123456789012345678901234567 9xyz")) {
                    addJsonObject {
                        if (root != null) put("root", root)
                        put("out", ChatExportFormat.threadMark(root, de))
                    }
                }
            }
            putJsonArray("safeNames") {
                for (name in listOf("MeshUp-Chat mit Anna", "a/b\\c:d*e?f\"g<h>i|j", "  ..Punkt..  ", "Tab\tNeu\nZeile", "x".repeat(120))) {
                    addJsonObject {
                        put("in", name)
                        put("out", ChatExportFormat.safeName(name))
                    }
                }
            }
            putJsonArray("attachmentNames") {
                addJsonObject { put("kind", "image"); put("out", ChatExportFormat.attachmentName(MessageKind.IMAGE, 1, "20261011", "JPG")) }
                addJsonObject { put("kind", "voice"); put("out", ChatExportFormat.attachmentName(MessageKind.VOICE, 12, "20261011", "ogg", "Sprachnachricht.ogg")) }
                addJsonObject { put("kind", "video-note"); put("out", ChatExportFormat.attachmentName(MessageKind.FILE, 3, "20261011", "mp4", "clip.mp4", videoNote = true)) }
                addJsonObject { put("kind", "video"); put("out", ChatExportFormat.attachmentName(MessageKind.FILE, 4, "20261011", "mp4", null, video = true)) }
                addJsonObject { put("kind", "doc"); put("out", ChatExportFormat.attachmentName(MessageKind.FILE, 5, "20261011", "", "???")) }
                addJsonObject { put("kind", "named"); put("out", ChatExportFormat.attachmentName(MessageKind.FILE, 6, "20261011", "pdf", "Bericht: 2026.pdf")) }
            }
            putJsonArray("uniqueNames") {
                val names = ExportNames(listOf("Chat.txt"))
                for (n in listOf("chat.TXT", "a.jpg", "A.jpg", "a.jpg", ".hidden", "noext")) add(names.unique(n))
            }
            putJsonArray("timers") {
                for ((who, ms) in listOf(null to 0L, "Anna" to 0L, null to 86_400_000L, "Anna" to 7 * 86_400_000L, null to 3_600_000L, "Bea" to 300_000L)) {
                    addJsonObject {
                        if (who != null) put("who", who)
                        put("ms", ms)
                        put("out", ChatRepository.timerText(who, ms, de))
                    }
                }
            }
            put("duration", buildJsonObject { listOf(42, 725, 3723).forEach { put(it.toString(), ChatExportFormat.duration(it)) } })
            putJsonArray("compressed") { listOf("a.JPG", "b.txt", "c.pdf", "d", "e.Opus").filter { ExportArchive.isCompressed(it) }.forEach { add(it) } }
            put("zip", exportArchive().toHex())
        }
        putJsonObject("backup") {
            put("password", password)
            put("memoryKiB", kdf.memoryKib)
            put("iterations", kdf.iterations)
            put("parallelism", kdf.parallelism)
            put("salt", salt.toHex())
            val keys = BackupFormat.deriveKeyPair(password.toCharArray(), salt, kdf)
            put("publicKey", keys.publicKey.toHex())
            put("recipient", BackupRecipient(keys.publicKey, salt, kdf).encode().toHex())
            put("accountPublicKey", accountKey.publicKey.toHex())
            put("file", backupFile())
            putJsonObject("entries") { entries(archive()).forEach { (k, v) -> put(k, v) } }
        }
        putJsonObject("discovery") {
            putJsonArray("phones") {
                for ((raw, iso) in listOf("+49 151 23456789" to "de", "0151 23456789" to "de", "0049 (0)151-234 567 89" to "at", "(030) 1234567;ext=5" to "de",
                    "1 (415) 555-0100" to "us", "06 20 123 4567" to "hu", "123" to "de", "0151 2345" to null, "+49 abc" to "de", "089 123456" to "xx")) {
                    addJsonObject {
                        put("raw", raw)
                        if (iso != null) put("iso", iso)
                        DiscoveryIds.normalizePhone(raw, iso)?.let { put("e164", it) }
                    }
                }
            }
            putJsonArray("emails") {
                for (raw in listOf("  Anna.Beispiel@Example.ORG ", "kein-at.example.org", "a@b", "x y@example.org", "ä@münchen.de")) {
                    addJsonObject {
                        put("raw", raw)
                        DiscoveryIds.normalizeEmail(raw)?.let { put("email", it) }
                    }
                }
            }
            putJsonArray("hashes") {
                val hasher = DiscoveryIds.Hasher()
                for (input in listOf(DiscoveryIds.phoneInput("+4915123456789"), DiscoveryIds.emailInput("anna.beispiel@example.org"))) {
                    addJsonObject {
                        put("input", input)
                        put("hash", hasher.hash(input))
                    }
                }
            }
        }
        val list = fill(300, 9)
        val sig = fill(64, 8)
        putJsonArray("payloads") {
            add(entry("md", Codec.encodePayload(Payload.MultiDevice(listVersion = 3, inner = byteArrayOf(1, 2, 3), features = 3))))
            add(entry("md-plain", Codec.encodePayload(Payload.MultiDevice(listVersion = 1, inner = byteArrayOf(9)))))
            add(entry("mdd-list", Codec.encodePayload(Payload.FromDevice(listVersion = 0, inner = byteArrayOf(4, 5), senderVersion = 7, listBody = list, listSig = sig, push = "https://push.example/x", features = 3))))
            add(entry("mdd-plain", Codec.encodePayload(Payload.FromDevice(listVersion = 2, inner = byteArrayOf(6), senderVersion = 7))))
            add(entry("devices", Codec.encodePayload(Payload.DeviceList(body = list, sig = sig))))
            add(entry("devices-leave", Codec.encodePayload(Payload.DeviceLeave(at = at))))
        }
        putJsonArray("hellos") {
            add(entry("hello-devices", Codec.cbor.encodeToByteArray(Hello.serializer(), Hello(name = "Anna", devices = 4, features = 3, account = fill(32, 5)))))
        }
    }

    /** Die Datei, die der iOS-Core schreibt, öffnet die App: Passwort, Manifest, Kontoschlüssel (wie „Hauptgerät übernehmen“). */
    @Test
    fun iosBackupOpensOnAndroid() {
        val file = File(dir, "ios-account.json")
        if (!file.exists()) return
        val o = Json.parseToJsonElement(file.readText()).jsonObject
        val pw = o.getValue("password").jsonPrimitive.content
        val bytes = o.getValue("file").jsonPrimitive.content.hexToBytes()
        val account = o.getValue("publicKey").jsonPrimitive.content
        val plain = BackupFormat.open(ByteArrayInputStream(bytes)).decrypt(pw.toCharArray()).readBytes()
        val names = ArrayList<String>()
        var manifest: AccountBackup.Manifest? = null
        ZipInputStream(ByteArrayInputStream(plain)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                names += e.name
                val data = zip.readBytes()
                if (e.name == "manifest.json") manifest = AccountBackup.json.decodeFromString(AccountBackup.Manifest.serializer(), data.decodeToString())
                if (e.name == "keys/identity.key") assertEquals(account, KeyPair.fromPrivate(data).publicKey.toHex())
            }
        }
        assertEquals(listOf("manifest.json", "keys/identity.key", "keys/pseudonyms.json"), names.take(3))
        assertEquals(account, manifest?.publicKey)
        assertEquals(AccountBackup.FORMAT, manifest?.format)
        val expected = o.getValue("entries").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(expected, names)
        val (m, key) = runBlocking { AccountBackup.readAccountKey(ByteArrayInputStream(bytes), pw.toCharArray(), account) }
        assertEquals(account, m.publicKey)
        assertEquals(32, key.size)
        assertTrue(m.bytes >= 0)
    }
}
