package eu.threedns.meshup.ios

import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.backup.BackupFormat
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.MoveCode
import eu.threedns.meshup.devices.MoveProtocol
import eu.threedns.meshup.devices.PairBlocks
import eu.threedns.meshup.devices.PairMessage
import eu.threedns.meshup.devices.PairProtocol
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.DeviceKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Vectors/kotlin-move.json: Konto umziehen für den iOS-Core (MoveVectorTests.swift) – Umzugscodes (mit und ohne Hotspot, kaputte),
 * die Steuernachrichten von Umzug und Übertragung (PairMessage als CBOR), mac, commit und Zahl, ein PAIR_DATA-Frame, Blockgrößen
 * und Prüfsummen und eine Umzugsdatei, verschlüsselt an den Geräteschlüssel des neuen Handys. Umgekehrt prüft
 * [iosMoveFileOpensOnAndroid] die Datei, die der iOS-Core an einen Geräteschlüssel verschlüsselt (Vectors/ios-move.json).
 */
class IosMoveVectorsTest {
    private val dir = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors")
    private val at = 1791727402000L
    private val account = KeyPair.fromPrivate(fill(32, 0x11))
    private val device = KeyPair.fromPrivate(fill(32, 0x21))
    private val secret = fill(16, 0x33)
    private val nonceA = fill(32, 0x44)
    private val nonceN = fill(32, 0x55)

    @Test
    fun moveVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-move.json", vectors())

    private fun vectors(): JsonObject = buildJsonObject {
        put("account", account.publicKey.toHex())
        put("device", device.publicKey.toHex())
        put("devicePrivate", device.privateKey.toHex())
        put("secret", secret.toHex())
        put("nonceA", nonceA.toHex())
        put("nonceN", nonceN.toHex())
        put("mac", MoveProtocol.mac(secret, account.publicKey, device.publicKey).toHex())
        put("commit", MoveProtocol.commit(account.publicKey, device.publicKey, nonceA).toHex())
        put("number", MoveProtocol.number(account.publicKey, device.publicKey, nonceA, nonceN))
        putJsonArray("numbers") {
            for (i in 0 until 8) {
                val nn = ByteArray(32) { (it * 31 + i * 7).toByte() }
                addJsonObject {
                    put("nonceN", nn.toHex())
                    put("number", MoveProtocol.number(account.publicKey, device.publicKey, nonceA, nn))
                }
            }
        }
        putJsonArray("codes") {
            for (code in codes()) {
                addJsonObject {
                    put("uri", code.toUri())
                    put("device", code.device.toHex())
                    put("secret", code.secret.toHex())
                    putJsonArray("addresses") { code.addresses.forEach { add(it) } }
                    put("name", code.name)
                    put("kind", code.kind)
                    code.hotspot?.let { h ->
                        putJsonObject("hotspot") {
                            put("ssid", h.ssid)
                            put("passphrase", h.passphrase)
                            put("wpa3", h.wpa3)
                        }
                    }
                }
            }
        }
        // Wie MoveCode.parse sie liest (Adressen geprüft, Name bereinigt) – bzw. gar nicht.
        putJsonArray("parsed") {
            for (uri in parsedUris()) {
                addJsonObject {
                    put("uri", uri)
                    val c = MoveCode.parse(uri)
                    if (c != null) {
                        putJsonArray("addresses") { c.addresses.forEach { add(it) } }
                        put("name", c.name)
                        put("kind", c.kind)
                        put("hotspot", c.hotspot != null)
                    }
                    put("valid", c != null)
                }
            }
        }
        putJsonArray("messages") { messages().forEach { (name, m) -> add(entry(name, PairProtocol.encode(m))) } }
        put("dataFrame", PairProtocol.dataFrame(5L * PairProtocol.DATA_CHUNK, fill(100, 0x5a), 100).toHex())
        putJsonArray("blockSizes") {
            for (size in listOf(1L, PairProtocol.MIN_BLOCK.toLong(), 512L * 1024 * 1024 + 1, 4L * 1024 * 1024 * 1024, MoveProtocol.MAX_SIZE)) {
                addJsonObject {
                    put("size", size)
                    put("block", PairProtocol.blockSize(size))
                }
            }
        }
        val file = blockFile()
        val blocks = PairBlocks.of(file.size.toLong()) { offset, buffer, count ->
            val n = minOf(count.toLong(), file.size - offset).toInt()
            System.arraycopy(file, offset.toInt(), buffer, 0, n)
            n
        }
        putJsonObject("blocks") {
            put("size", file.size)
            put("block", blocks.blockSize)
            put("hashes", blocks.hashes.toHex())
            put("fingerprint", blocks.fingerprint().toHex())
        }
        putJsonObject("content") {
            put("file", contentFile())
            put("manifest", AccountBackup.json.encodeToString(AccountBackup.Manifest.serializer(), manifest()))
        }
    }

    private fun codes() = listOf(
        MoveCode(device.publicKey, secret, listOf("192.168.1.20:47474", "[fd00::5]:47474"), "Pixel & Co 9 – ä", DeviceKind.PHONE),
        MoveCode(device.publicKey, secret, emptyList(), "Tablet", DeviceKind.TABLET, MoveCode.Hotspot("DIRECT-ab MeshUp", "pass word+&=1%", wpa3 = true)),
        MoveCode(device.publicKey, secret, listOf("10.0.0.5:47474"), "Neu", DeviceKind.PHONE, MoveCode.Hotspot("Netz", "12345678")),
    )

    private fun parsedUris(): List<String> {
        val good = codes()[0].toUri()
        return listOf(
            good,
            good.replace("v=1", "v=2"),
            good.replace("meshup://move", "meshup://pair"),
            "meshup://move?v=1&d=AAAA&s=BBBB&n=x",
            codes()[0].copy(addresses = listOf("10.0.0.1:1", "10.0.0.1:1", "kaputt", "a b:2", "x:0", "h/x:5", "1.2.3.4:65535")).toUri(),
            codes()[0].copy(name = "  \u0007Name\n ").toUri(),
            codes()[0].copy(name = "   ").toUri(),
            codes()[0].copy(kind = 9).toUri(),
            codes()[1].copy(hotspot = MoveCode.Hotspot("Netz", "kurz")).toUri(),
            codes()[1].copy(hotspot = MoveCode.Hotspot("", "12345678")).toUri(),
            "  " + good + "  ",
            good + "&n=Zweiter+Name",
            good + "&x=%ZZ",
        )
    }

    private fun messages(): List<Pair<String, PairMessage>> = listOf(
        "probe" to PairMessage(MoveProtocol.Type.PROBE),
        "here" to PairMessage(MoveProtocol.Type.HERE, name = "Neues Handy", kind = DeviceKind.TABLET),
        "hello-code" to PairMessage(
            MoveProtocol.Type.HELLO, mac = MoveProtocol.mac(secret, account.publicKey, device.publicKey), name = "Anna", app = "2.4.0", extra = "Altes Handy",
        ),
        "hello-number" to PairMessage(
            MoveProtocol.Type.HELLO, commit = MoveProtocol.commit(account.publicKey, device.publicKey, nonceA), name = "Anna", app = "ios-1.0", extra = "iPhone",
        ),
        "hello-known" to PairMessage(MoveProtocol.Type.HELLO, name = "Anna", extra = "Altes Handy"),
        "nonce" to PairMessage(MoveProtocol.Type.NONCE, nonce = nonceN),
        "reveal" to PairMessage(MoveProtocol.Type.REVEAL, nonce = nonceA),
        "verified" to PairMessage(MoveProtocol.Type.VERIFIED),
        "info" to PairMessage(MoveProtocol.Type.INFO, name = "Neues Handy", kind = DeviceKind.PHONE, app = "2.4.0"),
        "info-partial" to PairMessage(MoveProtocol.Type.INFO, name = "Neu", kind = DeviceKind.PHONE, sid = fill(16, 9), size = 3L * 1024 * 1024),
        "offer" to PairMessage(
            PairProtocol.Type.OFFER, size = 5_000_000_000L, sid = fill(16, 1), at = at, block = PairProtocol.MIN_BLOCK * 10,
            hashes = fill(64, 2), media = MoveProtocol.wire(media = true, videos = true),
        ),
        "accept" to PairMessage(PairProtocol.Type.ACCEPT, size = 2L * PairProtocol.MIN_BLOCK),
        "accept-start" to PairMessage(PairProtocol.Type.ACCEPT),
        "ack" to PairMessage(PairProtocol.Type.ACK, size = 131_072),
        "ack-gap" to PairMessage(PairProtocol.Type.ACK, size = 65_536, reason = PairProtocol.Reason.GAP),
        "staged" to PairMessage(MoveProtocol.Type.STAGED),
        "done" to PairMessage(MoveProtocol.Type.DONE),
        "cancel-cancelled" to PairMessage.cancel(PairProtocol.Reason.CANCELLED),
        "cancel-wrong-number" to PairMessage.cancel(MoveProtocol.WRONG_NUMBER),
        "cancel-busy" to PairMessage.cancel(MoveProtocol.BUSY),
        "cancel-other-account" to PairMessage.cancel(MoveProtocol.OTHER_ACCOUNT),
        "all-fields" to PairMessage(
            t = PairProtocol.Type.HELLO, mac = fill(32, 1), name = "n", kind = 3, proof = fill(64, 2), listBody = fill(5, 3), listSig = fill(64, 4),
            size = -1, reason = 7, app = "a", sid = fill(16, 5), at = 1, block = 2, hashes = fill(32, 6), media = 3, ids = listOf("m1", "m2"),
            key = fill(32, 7), push = "https://p", extra = "{}", nonce = fill(32, 8), commit = fill(32, 9),
        ),
    )

    /** Datei für die Prüfsummen: 2 MiB + 300 000 Byte nach einer festen Formel (MoveVectorTests.swift baut sie gleich). */
    private fun blockFile(): ByteArray = ByteArray(2 * PairProtocol.MIN_BLOCK + 300_000) { (it * 7 + it / 1000).toByte() }

    private fun manifest() = AccountBackup.Manifest(
        format = AccountBackup.FORMAT, createdAt = at, publicKey = account.publicKey.toHex(), name = "Anna", filesDir = "/data/user/0/eu.threedns.meshup/files",
        media = false, dbVersion = 1, videos = false, bytes = 0, appVersion = "test",
    )

    /** Umzugsdatei wie MoveManager.prepare (ohne Datenbank – die gibt es nur auf dem Gerät), an den Geräteschlüssel von N. */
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
            put("keys/identity.key", account.privateKey)
            put("keys/pseudonyms.json", "[]".toByteArray())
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

    /** Der Kurzschlüssel im Kopf ist zufällig: die eingecheckte Datei behalten, solange sie dasselbe enthält. */
    private fun contentFile(): String {
        val existing = File(dir, "kotlin-move.json").takeIf { it.exists() }?.let { Json.parseToJsonElement(it.readText()).jsonObject }
        val old = existing?.get("content")?.jsonObject?.get("file")?.jsonPrimitive?.content
        val same = old != null && runCatching {
            entries(BackupFormat.open(ByteArrayInputStream(old.hexToBytes())).decryptWith(device.privateKey).readBytes()) == entries(archive())
        }.getOrDefault(false)
        if (same) return old!!
        val out = ByteArrayOutputStream()
        BackupFormat.writer(out, BackupFormat.recipientForKey(device.publicKey), chunkSize = 1024).apply {
            write(archive())
            finish()
        }
        return out.toByteArray().toHex()
    }

    /** Umzugsdatei und -code vom iOS-Core (MoveVectorTests.testIosMoveFileForAndroid): Android entschlüsselt und liest sie. */
    @Test
    fun iosMoveFileOpensOnAndroid() {
        val file = File(dir, "ios-move.json")
        if (!file.exists()) return
        val o = Json.parseToJsonElement(file.readText()).jsonObject
        val key = KeyPair.fromPrivate(o.getValue("devicePrivate").jsonPrimitive.content.hexToBytes())
        val plain = BackupFormat.open(ByteArrayInputStream(o.getValue("file").jsonPrimitive.content.hexToBytes())).decryptWith(key.privateKey).readBytes()
        val entries = entries(plain)
        val manifest = AccountBackup.json.decodeFromString(AccountBackup.Manifest.serializer(), entries.getValue("manifest.json").hexToBytes().decodeToString())
        assertEquals(o.getValue("account").jsonPrimitive.content, manifest.publicKey)
        assertEquals(manifest.publicKey, KeyPair.fromPrivate(entries.getValue("keys/identity.key").hexToBytes()).publicKey.toHex())
        val code = MoveCode.parse(o.getValue("code").jsonPrimitive.content)
        assertNotNull(code)
        assertEquals(key.publicKey.toHex(), code!!.deviceKey)
        assertEquals(o.getValue("name").jsonPrimitive.content, code.name)
        val hello = PairProtocol.decode(o.getValue("hello").jsonPrimitive.content.hexToBytes())!!
        assertEquals(MoveProtocol.Type.HELLO, hello.t)
        assertEquals(true, MoveProtocol.verifyMac(code.secret, manifest.publicKey.hexToBytes(), code.device, hello.mac))
    }
}
