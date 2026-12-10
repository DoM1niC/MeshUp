package eu.threedns.meshup.ios

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.FeedAuth
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.FeedSignature
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Vectors/kotlin-feed-device.json: Feed-Signaturen eines Zweitgeräts (FeedAuth.sign/verify der App, docs/feeds.md#mehrere-geräte)
 * – Beitrag und Kommentar des Kontos A, signiert mit dem Geräteschlüssel D samt der vom Konto signierten Liste, in der D steht;
 * dazu Fälle, die nicht gelten (D fehlt in der Liste, Liste eines anderen Kontos, Signatur des Kontos mit fremdem signer).
 * Signiert wie FeedAuth.sign, nur mit festem Zufall; das iOS-Zweitgerät muss Byte für Byte dasselbe liefern.
 */
class IosFeedDeviceVectorsTest {
    private val at = 1791727402000L
    private val account = KeyPair.fromPrivate(fill(32, 0x11))
    private val device = KeyPair.fromPrivate(fill(32, 0x21))
    private val other = KeyPair.fromPrivate(fill(32, 0x12))
    private val a = account.publicKey.toHex()

    @Test
    fun feedDeviceVectorsMatchTheCommittedFile() {
        IosVectors.check("kotlin-feed-device.json", vectors())
    }

    private fun list(owner: KeyPair, devices: List<DeviceEntry>, seed: Int): SignedDeviceList {
        val body = DeviceListCodec.encodeBody(
            DeviceListBody(format = DeviceListCodec.FORMAT, account = owner.publicKey, version = 2, issuedAt = at, devices = devices, revoked = emptyList()),
        )
        val signed = SignedDeviceList(body, XEdDSA.sign(owner.privateKey, "MeshUp-devices/1".toByteArray() + body, fill(64, seed)))
        assertTrue(DeviceListRules.check(owner.publicKey.toHex(), signed) is DeviceListRules.Check.Valid)
        return signed
    }

    private fun vectors(): JsonObject {
        val proof = XEdDSA.sign(device.privateKey, "MeshUp-device/1".toByteArray() + account.publicKey, fill(64, 0x41))
        val primary = DeviceEntry(key = account.publicKey, kind = DeviceKind.PHONE, flags = DeviceEntry.PRIMARY, addedAt = at - 900_000)
        val withDevice = list(account, listOf(primary, DeviceEntry(key = device.publicKey, kind = DeviceKind.TABLET, flags = 0, addedAt = at - 1_000, proof = proof)), 0x42)
        val withoutDevice = list(account, listOf(primary), 0x43)
        val post = FeedAuth.message(a, "p-d1", at, "Vom Tablet", emptyList(), null, null, null, null, emptyList())
        val comment = FeedAuth.message(a, "c-d1", at + 1_000, "Antwort vom Tablet", emptyList(), null, FeedRef(other.publicKey.toHex(), "p-x"), null, null, emptyList())
        fun sign(message: ByteArray, seed: Int, list: SignedDeviceList) = FeedSignature(XEdDSA.sign(device.privateKey, message, fill(64, seed)), device.publicKey, list)
        val postAuth = sign(post, 0x51, withDevice)
        val commentAuth = sign(comment, 0x52, withDevice)
        assertTrue(FeedAuth.verify(a, postAuth, post))
        assertTrue(FeedAuth.verify(a, commentAuth, comment))
        assertFalse(FeedAuth.verify(a, postAuth, post, isRevokedDevice = { it == device.publicKey.toHex() }))
        // Nicht gültig: D fehlt in der Liste; Liste eines anderen Kontos; Konto signiert, aber signer = D.
        val missing = sign(post, 0x51, withoutDevice)
        val foreign = sign(post, 0x51, list(other, listOf(DeviceEntry(key = other.publicKey, kind = DeviceKind.PHONE, flags = DeviceEntry.PRIMARY, addedAt = at)), 0x44))
        val wrongSigner = FeedSignature(XEdDSA.sign(account.privateKey, post, fill(64, 0x53)), device.publicKey, withDevice)
        for (bad in listOf(missing, foreign, wrongSigner)) assertFalse(FeedAuth.verify(a, bad, post))
        // Ein Gerät ohne Liste signiert nicht (FeedAuth.sign liefert null).
        assertTrue(FeedAuth.sign(a, post, device, null) == null)
        return buildJsonObject {
            put("account", a)
            put("device", device.publicKey.toHex())
            put("at", at)
            put("other", other.publicKey.toHex())
            putJsonObject("list") {
                put("body", withDevice.body.toHex())
                put("sig", withDevice.sig.toHex())
            }
            put("postMessage", post.toHex())
            put("commentMessage", comment.toHex())
            put("postAuth", FeedAuth.encode(postAuth)!!.toHex())
            put("commentAuth", FeedAuth.encode(commentAuth)!!.toHex())
            putJsonArray("invalid") {
                for ((name, auth) in listOf("missing" to missing, "foreign" to foreign, "wrongSigner" to wrongSigner)) {
                    add(buildJsonObject {
                        put("name", name)
                        put("auth", FeedAuth.encode(auth)!!.toHex())
                    })
                }
            }
        }
    }
}
