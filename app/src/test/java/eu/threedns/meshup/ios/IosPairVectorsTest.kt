package eu.threedns.meshup.ios

import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.PairCode
import eu.threedns.meshup.devices.PairContent
import eu.threedns.meshup.devices.PairMessage
import eu.threedns.meshup.devices.PairProtocol
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Vectors/kotlin-pair.json: Koppeln eigener Geräte für den iOS-Core (PairVectorTests.swift) – Kopplungscodes (und wie
 * PairCode.parse sie liest), mac von HELLO, Gerätenachweis mit festem Zufall, die Steuernachrichten der Kopplung (HELLO mit
 * Liste, INFO mit Nachweis und Teilstand, OFFER je PairContent, LIST, FETCH, CANCEL mit den Gründen der Kopplung), die
 * Drahtwerte von PairContent und ein Manifest im Modus „pair“. FromDevice mit push und DeviceLeave stehen in kotlin-account.json.
 */
class IosPairVectorsTest {
    private val at = 1791727402000L
    private val account = KeyPair.fromPrivate(fill(32, 0x11))
    private val device = KeyPair.fromPrivate(fill(32, 0x21))
    private val secret = fill(16, 0x33)
    private val random = fill(64, 7)

    @Test
    fun pairVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-pair.json", vectors())

    private fun vectors(): JsonObject {
        val proof = XEdDSA.sign(device.privateKey, "MeshUp-device/1".toByteArray() + account.publicKey, random)
        assertTrue(DeviceListCodec.verifyProof(device.publicKey, account.publicKey, proof))
        val body = DeviceListCodec.encodeBody(
            DeviceListBody(
                format = DeviceListCodec.FORMAT, account = account.publicKey, version = 3, issuedAt = at,
                devices = listOf(
                    DeviceEntry(key = account.publicKey, kind = DeviceKind.PHONE, flags = DeviceEntry.PRIMARY, addedAt = at - 5000),
                    DeviceEntry(key = device.publicKey, kind = DeviceKind.TABLET, flags = 0, addedAt = at, proof = proof),
                ),
                revoked = emptyList(),
            ),
        )
        val sig = XEdDSA.sign(account.privateKey, "MeshUp-devices/1".toByteArray() + body, random)
        val mac = PairProtocol.mac(secret, account.publicKey, account.publicKey, device.publicKey)
        return buildJsonObject {
            put("account", account.publicKey.toHex())
            put("device", device.publicKey.toHex())
            put("secret", secret.toHex())
            put("mac", mac.toHex())
            put("proof", proof.toHex())
            put("listBody", body.toHex())
            put("listSig", sig.toHex())
            putJsonArray("codes") {
                for (code in codes()) {
                    addJsonObject {
                        put("uri", code.toUri())
                        put("device", code.device.toHex())
                        put("secret", code.secret.toHex())
                        putJsonArray("addresses") { code.addresses.forEach { add(it) } }
                        put("name", code.name)
                        put("kind", code.kind)
                    }
                }
            }
            putJsonArray("parsed") {
                for (uri in parsedUris()) {
                    addJsonObject {
                        put("uri", uri)
                        val c = PairCode.parse(uri)
                        if (c != null) {
                            putJsonArray("addresses") { c.addresses.forEach { add(it) } }
                            put("name", c.name)
                            put("kind", c.kind)
                        }
                        put("valid", c != null)
                    }
                }
            }
            putJsonArray("content") {
                for (c in PairContent.entries) {
                    addJsonObject {
                        put("name", c.name)
                        put("wire", c.wire)
                    }
                }
            }
            putJsonArray("messages") { messages(mac, proof, body, sig).forEach { (name, m) -> add(entry(name, PairProtocol.encode(m))) } }
            put("manifest", AccountBackup.json.encodeToString(AccountBackup.Manifest.serializer(), manifest()))
        }
    }

    private fun codes() = listOf(
        PairCode(device.publicKey, secret, listOf("192.168.1.20:47474", "[fd00::5]:47474"), "iPad von Anna – ä", DeviceKind.TABLET),
        PairCode(device.publicKey, secret, emptyList(), "Pixel & Co"),
    )

    private fun parsedUris(): List<String> {
        val good = codes()[0].toUri()
        return listOf(
            good,
            good.replace("v=1", "v=2"),
            good.replace("meshup://pair", "meshup://move"),
            "meshup://pair?v=1&d=AAAA&s=BBBB&n=x",
            codes()[0].copy(addresses = listOf("10.0.0.1:1", "10.0.0.1:1", "kaputt", "a b:2", "x:0", "1.2.3.4:65535")).toUri(),
            codes()[0].copy(name = "  \u0007Name\n ").toUri(),
            codes()[0].copy(name = "   ").toUri(),
            codes()[0].copy(kind = 9).toUri(),
            "  $good  ",
            "$good&x=%ZZ",
        )
    }

    private fun messages(mac: ByteArray, proof: ByteArray, body: ByteArray, sig: ByteArray): List<Pair<String, PairMessage>> = listOf(
        "hello" to PairMessage(PairProtocol.Type.HELLO, mac = mac, name = "Anna", app = "ios-1.0", listBody = body, listSig = sig),
        "info" to PairMessage(PairProtocol.Type.INFO, name = "iPad", kind = DeviceKind.TABLET, proof = proof, app = "ios-1.0"),
        "info-partial" to PairMessage(PairProtocol.Type.INFO, name = "iPad", kind = DeviceKind.TABLET, proof = proof, size = 3L * 1024 * 1024, sid = fill(16, 9)),
        "offer-previews" to PairMessage(
            PairProtocol.Type.OFFER, size = 12_345_678L, sid = fill(16, 1), at = at, block = PairProtocol.MIN_BLOCK, hashes = fill(64, 2),
            media = PairContent.PREVIEWS.wire,
        ),
        "offer-full" to PairMessage(
            PairProtocol.Type.OFFER, size = 1_000_000_000L, sid = fill(16, 1), at = at, block = PairProtocol.MIN_BLOCK * 4, hashes = fill(32, 3),
            media = PairContent.FULL.wire,
        ),
        "staged" to PairMessage(PairProtocol.Type.STAGED),
        "list" to PairMessage(PairProtocol.Type.LIST, listBody = body, listSig = sig),
        "done" to PairMessage(PairProtocol.Type.DONE),
        "fetch" to PairMessage(PairProtocol.Type.FETCH, ids = listOf("m1", "m2", "m3")),
        "cancel-declined" to PairMessage.cancel(PairProtocol.Reason.DECLINED),
        "cancel-limit" to PairMessage.cancel(PairProtocol.Reason.LIMIT),
        "cancel-bad-list" to PairMessage.cancel(PairProtocol.Reason.BAD_LIST),
        "cancel-relay-only" to PairMessage.cancel(PairProtocol.Reason.RELAY_ONLY),
        "cancel-paused" to PairMessage.cancel(PairProtocol.Reason.PAUSED),
    )

    private fun manifest() = AccountBackup.Manifest(
        format = AccountBackup.FORMAT,
        createdAt = at,
        publicKey = account.publicKey.toHex(),
        name = "Anna",
        filesDir = "/data/user/0/eu.threedns.meshup/files",
        media = false,
        dbVersion = 40,
        videos = false,
        bytes = 4096,
        appVersion = "2.5.0",
        mode = AccountBackup.MODE_PAIR,
    )
}
