package eu.threedns.meshup.ios

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.devices.GapMessage
import eu.threedns.meshup.devices.GapProtocol
import eu.threedns.meshup.groups.GroupAuth
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.BroadcastRef
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.OwnSettingInfo
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Vectors/kotlin-devices.json: Mehrgeräte für den iOS-Core – eine signierte Geräteliste (kanonischer Body, Signatur und
 * Gerätenachweis mit festem Zufall, Frame DEVICES), ein Gruppenstand und eine Moderation, die ein Zweitgerät des Admins mit
 * mitgeschickter Liste signiert, die Abgleich-Inhalte eigener Geräte (own, bridged, delete-me, own-receipt(s), own-contact,
 * own-chat, own-settings, own-call, own-call-delete) und die GAP-Antwort BUSY. Umgekehrt prüft [iosListVerifiesOnAndroid] die
 * Liste, die der iOS-Core signiert (Vectors/ios-devices.json, DeviceVectorTests.swift).
 */
class IosDevicesVectorsTest {
    private val dir = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors")
    private val at = 1791727402000L
    private val account = KeyPair.fromPrivate(fill(32, 0x11))
    private val tablet = KeyPair.fromPrivate(fill(32, 0x12))
    private val random = fill(64, 7)

    @Test
    fun devicesVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-devices.json", vectors())

    private fun vectors(): JsonObject {
        val proof = XEdDSA.sign(tablet.privateKey, "MeshUp-device/1".toByteArray() + account.publicKey, random)
        val body = DeviceListBody(
            format = DeviceListCodec.FORMAT, account = account.publicKey, version = 5, issuedAt = at,
            devices = listOf(
                DeviceEntry(key = tablet.publicKey, kind = DeviceKind.TABLET, flags = 0, addedAt = at - 1000, proof = proof),
                DeviceEntry(key = account.publicKey, kind = DeviceKind.PHONE, flags = DeviceEntry.PRIMARY, addedAt = at - 5000),
            ),
            revoked = listOf(fill(32, 0x44), fill(32, 0x01)),
        )
        val bytes = DeviceListCodec.encodeBody(body)
        val sig = XEdDSA.sign(account.privateKey, "MeshUp-devices/1".toByteArray() + bytes, random)
        val signed = SignedDeviceList(bytes, sig)
        assertTrue(DeviceListRules.check(account.publicKey.toHex(), signed) is DeviceListRules.Check.Valid)

        // Gruppe: Anna (Konto) gründet; ihr Tablet signiert den nächsten Stand mit der Liste.
        val nonce = fill(16, 0x22)
        val gid = GroupStateCodec.groupId(account.publicKey, nonce)
        val bea = KeyPair.fromPrivate(ByteArray(32) { (it + 0x21).toByte() })
        val s1 = Payload.GroupUpdate(
            groupId = gid, name = "Tablet", members = listOf(GroupMember(key = account.publicKey, name = "Anna"), GroupMember(key = bea.publicKey, name = "Bea")),
            admins = listOf(account.publicKey), version = at,
        )
        val byDevice = GroupAuth.sign(s1, account.publicKey, nonce, GroupAuth.Signer(account.publicKey, tablet, signed), emptyList(), emptyList(), random = { random })!!
        val mod = GroupAuth.signModeration(
            Payload.GroupModeration(groupId = gid, base = at, version = at + 1, remove = listOf(bea.publicKey), by = account.publicKey, sig = ByteArray(0)),
            tablet, signed, random,
        )!!

        val payloads = listOf(
            "own-full" to Payload.Own(
                chat = bea.publicKey.toHex(), inner = byteArrayOf(1, 2, 3), mirror = false, relay = listOf(bea.publicKey.toHex()), tag = "m-1",
                ttl = 3_600_000, push = "https://push.example/a", broadcast = BroadcastRef(list = "bl-1", master = "m-0"),
            ),
            "own-plain" to Payload.Own(inner = byteArrayOf(9)),
            "bridged" to Payload.Bridged(from = bea.publicKey.toHex(), device = tablet.publicKey.toHex(), inner = byteArrayOf(4, 5), features = 3, quiet = true),
            "bridged-plain" to Payload.Bridged(from = bea.publicKey.toHex(), device = bea.publicKey.toHex(), inner = byteArrayOf(6)),
            "delete-me" to Payload.DeleteForMe(ids = listOf("a", "b")),
            "own-receipt" to Payload.OwnReceipt(ids = listOf("m-1"), recipient = bea.publicKey.toHex(), delivered = at, read = at + 5),
            "own-receipt-plain" to Payload.OwnReceipt(ids = listOf("m-2"), recipient = bea.publicKey.toHex()),
            "own-receipts" to Payload.OwnReceipts(
                receipts = listOf(
                    Payload.OwnReceipt(ids = listOf("m-1"), recipient = bea.publicKey.toHex(), read = at),
                    Payload.OwnReceipt(ids = listOf("m-3", "m-4"), recipient = account.publicKey.toHex(), delivered = at),
                ),
            ),
            "own-contact" to Payload.OwnContact(key = bea.publicKey.toHex(), at = at, saved = true, alias = "Bea B.", blocked = false, verified = true, name = "Bea"),
            "own-contact-plain" to Payload.OwnContact(key = bea.publicKey.toHex(), at = at),
            "own-chat" to Payload.OwnChat(
                chat = bea.publicKey.toHex(), at = at, pinned = true, muted = false, favorite = true, cleared = at - 1, upTo = "m-9", deleted = true,
                locked = true, archived = false,
            ),
            "own-chat-plain" to Payload.OwnChat(chat = gid, at = at, archived = true),
            "own-settings" to Payload.OwnSettings(entries = listOf(OwnSettingInfo("readReceipts", "0", at), OwnSettingInfo("lastSeenVisibility", "2", at + 1))),
            "own-call" to Payload.OwnCall(id = "c-1", peer = bea.publicKey.toHex(), outgoing = true, startedAt = at, durationSec = 61, status = 0, video = true, groupId = gid),
            "own-call-plain" to Payload.OwnCall(id = "c-2", peer = bea.publicKey.toHex(), outgoing = false, startedAt = at, status = 1),
            "own-call-delete" to Payload.OwnCallDelete(ids = listOf("c-1"), upTo = at),
            "own-call-delete-plain" to Payload.OwnCallDelete(),
            "devices-leave" to Payload.DeviceLeave(at = at),
            "group-device-signed" to byDevice.update,
            "groupmod-device-signed" to mod,
        )
        return buildJsonObject {
            put("account", account.publicKey.toHex())
            put("tablet", tablet.publicKey.toHex())
            put("issuedAt", at)
            put("random", random.toHex())
            putJsonObject("list") {
                put("body", bytes.toHex())
                put("sig", sig.toHex())
                put("proof", proof.toHex())
                put("frame", DeviceListCodec.encode(signed).toHex())
            }
            putJsonArray("payloads") { payloads.forEach { (name, p) -> add(entry(name, Codec.encodePayload(p))) } }
            putJsonArray("gap") {
                add(entry("busy", GapProtocol.encode(GapMessage(t = GapProtocol.Type.BUSY, round = 42))))
                add(entry("summary", GapProtocol.encode(GapMessage(t = GapProtocol.Type.SUMMARY, round = 42, from = at - 1000, to = at))))
            }
        }
    }

    /** Die Liste, die iOS als Hauptgerät signiert (mit Tablet), prüft und übernimmt Android wie eine eigene. */
    @Test
    fun iosListVerifiesOnAndroid() {
        val file = File(dir, "ios-devices.json")
        if (!file.exists()) return
        val o = Json.parseToJsonElement(file.readText()).jsonObject
        val accountHex = o.getValue("account").jsonPrimitive.content
        val list = o.getValue("list").jsonObject
        val signed = SignedDeviceList(list.getValue("body").jsonPrimitive.content.hexToBytes(), list.getValue("sig").jsonPrimitive.content.hexToBytes())
        val check = DeviceListRules.check(accountHex, signed)
        assertTrue("iOS-Liste ungültig: $check", check is DeviceListRules.Check.Valid)
        val verified = (check as DeviceListRules.Check.Valid).list
        assertEquals(o.getValue("version").jsonPrimitive.content.toLong(), verified.version)
        assertEquals(o.getValue("devices").jsonPrimitive.content.toInt(), verified.devices.size)
        val frame = DeviceListCodec.decode(list.getValue("frame").jsonPrimitive.content.hexToBytes())
        assertEquals(signed.sig.toHex(), frame?.sig?.toHex())
        // Kanonisch: neu kodiert gleich.
        assertEquals(signed.body.toHex(), DeviceListCodec.encodeBody(DeviceListCodec.decodeBody(signed.body)!!).toHex())
    }
}
