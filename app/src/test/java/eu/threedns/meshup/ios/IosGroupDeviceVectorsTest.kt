package eu.threedns.meshup.ios

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.groups.CommunityRules
import eu.threedns.meshup.groups.GroupAuth
import eu.threedns.meshup.groups.GroupModRules
import eu.threedns.meshup.groups.GroupStateRules
import eu.threedns.meshup.groups.GroupTrust
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Vectors/kotlin-group-device.json: Gruppen- und Community-Stände sowie Moderationen, die ein Zweitgerät signiert
 * (GroupAuth.sign/signModeration/signCommunity mit GroupAuth.Signer samt Geräteliste, docs/mehrgeraete.md „Gruppen“) – fester
 * Zufall, damit das iOS-Zweitgerät Byte für Byte dasselbe schreibt. Ablauf: Annas Tablet gründet als Anna und ernennt Bea
 * (Ernennung vom Tablet signiert), Bea signiert danach selbst (Annas Liste geht mit), Anna als Konto ersetzt die Ernennungen des
 * Tablets, das Tablet signiert wieder; Carls Handy nimmt als Moderator Dora auf; Annas Tablet legt eine Community mit Bea als
 * Admin an. Dazu Fälle, die nicht gelten. Andersherum prüft [iosDeviceSignaturesVerifyOnAndroid] Vectors/ios-group-device.json,
 * die das iOS-Zweitgerät signiert hat (GroupDeviceVectorTests.swift).
 */
class IosGroupDeviceVectorsTest {
    private val at = 1_791_727_402_000L
    private val v0 = 1_791_727_000_000L
    private val anna = KeyPair.fromPrivate(fill(32, 0x11))
    private val tablet = KeyPair.fromPrivate(fill(32, 0x21))
    private val bea = KeyPair.fromPrivate(fill(32, 0x33))
    private val carl = KeyPair.fromPrivate(fill(32, 0x41))
    private val carlPhone = KeyPair.fromPrivate(fill(32, 0x42))
    private val dora = KeyPair.fromPrivate(fill(32, 0x61))
    private val random = fill(64, 7)
    private val nonce = fill(16, 0x22)
    private val gid = GroupStateCodec.groupId(anna.publicKey, nonce)
    private val cid = CommunityCodec.communityId(anna.publicKey, nonce)
    private val announcement = GroupStateCodec.groupId(anna.publicKey, fill(16, 0x23))
    private val dir = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors")

    @Test
    fun groupDeviceVectorsMatchTheCommittedFile() {
        IosVectors.check("kotlin-group-device.json", vectors())
    }

    /** Liste von [owner] (Hauptgerät = Konto) mit [devices] als weiteren Geräten, jeweils mit deren Zustimmung. */
    private fun list(owner: KeyPair, devices: List<KeyPair>, seed: Int): SignedDeviceList {
        val entries = listOf(DeviceEntry(key = owner.publicKey, kind = DeviceKind.PHONE, flags = DeviceEntry.PRIMARY, addedAt = at - 900_000)) +
            devices.mapIndexed { i, d ->
                val proof = XEdDSA.sign(d.privateKey, "MeshUp-device/1".toByteArray() + owner.publicKey, fill(64, seed + 0x10 + i))
                DeviceEntry(key = d.publicKey, kind = DeviceKind.TABLET, flags = 0, addedAt = at - 1_000, proof = proof)
            }
        val body = DeviceListCodec.encodeBody(
            DeviceListBody(format = DeviceListCodec.FORMAT, account = owner.publicKey, version = 2, issuedAt = at, devices = entries, revoked = emptyList()),
        )
        val signed = SignedDeviceList(body, XEdDSA.sign(owner.privateKey, "MeshUp-devices/1".toByteArray() + body, fill(64, seed)))
        assertTrue(DeviceListRules.check(owner.publicKey.toHex(), signed) is DeviceListRules.Check.Valid)
        return signed
    }

    private fun member(k: KeyPair, name: String) = GroupMember(key = k.publicKey, name = name)

    /** Wie ein Gerät, das die Gruppe noch nicht kennt und Mitglied ist (Kette bis zum Gründer nötig). */
    private fun acceptsAsNewcomer(u: Payload.GroupUpdate, self: KeyPair, revoked: (String) -> Boolean = { false }): Boolean =
        GroupStateRules.decide(u, u.auth!!.by!!.toHex(), self.publicKey.toHex(), known = null, own = false, mayAdd = true, now = at, isRevokedDevice = revoked) is
            GroupStateRules.Decision.Accept

    private fun vectors(): JsonObject {
        val annaList = list(anna, listOf(tablet), 0x42)
        val annaWithout = list(anna, emptyList(), 0x43)
        val foreign = list(bea, listOf(tablet), 0x44)
        val carlList = list(carl, listOf(carlPhone), 0x45)
        val byTablet = GroupAuth.Signer(anna.publicKey, tablet, annaList)

        // ---------------------------------------------------------------- Gruppe
        val s1 = Payload.GroupUpdate(
            groupId = gid, name = "Wandern", members = listOf(member(anna, "Anna"), member(bea, "Bea"), member(carl, "Carl"), member(dora, "Dora")),
            admins = listOf(anna.publicKey, bea.publicKey), version = v0, pinAdminsOnly = false, description = "Vom Tablet", announce = false,
            calls = true, moderators = listOf(carl.publicKey),
        )
        val signed1 = GroupAuth.sign(s1, anna.publicKey, nonce, byTablet, emptyList(), emptyList(), random = { random })!!
        assertTrue(signed1.update.auth!!.signer!!.contentEquals(tablet.publicKey))
        assertTrue(signed1.update.auth.certs.single().signer!!.contentEquals(tablet.publicKey))
        assertEquals(1, signed1.update.auth.lists.size)
        val s2 = s1.copy(version = v0 + 1, name = "Wandern 🥾")
        val signed2 = GroupAuth.sign(s2, anna.publicKey, nonce, GroupAuth.Signer(bea.publicKey, bea), signed1.certs, signed1.lists, random = { random })!!
        assertEquals(1, signed2.update.auth!!.lists.size)
        val s3 = s2.copy(version = v0 + 2, description = "Als Konto")
        val signed3 = GroupAuth.sign(s3, anna.publicKey, nonce, GroupAuth.Signer(anna.publicKey, anna), signed2.certs, signed2.lists, random = { random })!!
        assertNull(signed3.update.auth!!.certs.single().signer)
        assertTrue(signed3.update.auth.lists.isEmpty())
        val s4 = s3.copy(version = v0 + 3, pinAdminsOnly = true)
        val signed4 = GroupAuth.sign(s4, anna.publicKey, nonce, byTablet, signed3.certs, signed3.lists, random = { random })!!
        assertNull(signed4.update.auth!!.certs.single().signer)
        assertEquals(1, signed4.update.auth.lists.size)
        for (s in listOf(signed1, signed2, signed3, signed4)) {
            assertTrue(GroupAuth.verify(s.update, chain = true) is GroupAuth.Check.Valid)
            assertTrue(acceptsAsNewcomer(s.update, dora))
        }
        // Ein widerrufenes Tablet zählt nicht mehr; ohne Liste signiert ein Gerät nicht.
        assertTrue(!acceptsAsNewcomer(signed1.update, dora, revoked = { it == tablet.publicKey.toHex() }))
        assertNull(GroupAuth.sign(s1, anna.publicKey, nonce, GroupAuth.Signer(anna.publicKey, tablet), emptyList(), emptyList(), random = { random }))

        // ---------------------------------------------------------------- Moderation
        val modUnsigned = Payload.GroupModeration(
            groupId = gid, base = v0 + 3, version = v0 + 4, add = listOf(GroupMember(dora.publicKey, "Dora")), remove = listOf(bea.publicKey),
            by = carl.publicKey, sig = ByteArray(0),
        )
        val mod = GroupAuth.signModeration(modUnsigned, carlPhone, carlList, random)!!
        assertTrue(mod.signer!!.contentEquals(carlPhone.publicKey))
        assertTrue(GroupAuth.verifyModeration(mod) is GroupAuth.Check.Valid)
        assertTrue(GroupAuth.verifyModeration(mod) { it == carlPhone.publicKey.toHex() } is GroupAuth.Check.Invalid)
        assertNull(GroupAuth.signModeration(modUnsigned, carlPhone, null, random))
        val known = GroupModRules.Known(
            version = v0 + 3, members = s2.members.map { it.key.toHex() }.toSet(), admins = setOf(anna.publicKey.toHex(), bea.publicKey.toHex()),
            moderators = setOf(carl.publicKey.toHex()), banned = emptySet(),
        )
        // Bea ist Admin – ein Moderator darf sie nicht entfernen; nur Dora aufnehmen gilt.
        assertTrue(GroupModRules.decide(mod, carl.publicKey.toHex(), known, at) is GroupModRules.Decision.Reject)
        val modAdd = GroupAuth.signModeration(modUnsigned.copy(remove = emptyList()), carlPhone, carlList, random)!!
        val known2 = known.copy(members = known.members - dora.publicKey.toHex())
        assertTrue(GroupModRules.decide(modAdd, carl.publicKey.toHex(), known2, at) is GroupModRules.Decision.Accept)

        // ---------------------------------------------------------------- Community
        val c1 = Payload.CommunityUpdate(
            communityId = cid, name = "Nachbarschaft", version = v0, admins = listOf(member(anna, "Anna"), member(bea, "Bea")),
            announcement = announcement, description = "Vom Tablet angelegt",
        )
        val community1 = GroupAuth.signCommunity(c1, anna.publicKey, nonce, byTablet, emptyList(), emptyList(), random = { random })!!
        assertTrue(community1.update.auth!!.certs.single().signer!!.contentEquals(tablet.publicKey))
        val c2 = c1.copy(version = v0 + 1, name = "Nachbarschaft Süd")
        val community2 = GroupAuth.signCommunity(c2, anna.publicKey, nonce, GroupAuth.Signer(bea.publicKey, bea), community1.certs, community1.lists, random = { random })!!
        val c3 = c2.copy(version = v0 + 2, groups = emptyList(), dissolved = true)
        val community3 = GroupAuth.signCommunity(c3, anna.publicKey, nonce, byTablet, community2.certs, community2.lists, random = { random })!!
        for (c in listOf(community1, community2, community3)) {
            assertTrue(GroupAuth.verifyCommunity(c.update, chain = true) is GroupAuth.Check.Valid)
            assertTrue(CommunityRules.decide(c.update, known = null, own = false, welcome = true, now = at) is GroupStateRules.Decision.Accept)
        }

        // ---------------------------------------------------------------- Ungültig
        val missing = GroupAuth.sign(s1, anna.publicKey, nonce, GroupAuth.Signer(anna.publicKey, tablet, annaWithout), emptyList(), emptyList(), random = { random })!!.update
        val foreignList = GroupAuth.sign(s1, anna.publicKey, nonce, GroupAuth.Signer(anna.publicKey, tablet, foreign), emptyList(), emptyList(), random = { random })!!.update
        val forgedList = signed1.update.copy(auth = signed1.update.auth!!.copy(lists = listOf(SignedDeviceList(annaList.body, fill(64, 1)))))
        for (bad in listOf(missing, foreignList, forgedList)) {
            assertTrue(GroupAuth.verify(bad, chain = true) is GroupAuth.Check.Invalid)
            assertTrue(!acceptsAsNewcomer(bad, dora))
        }
        // Was ein Mitglied nach dem ersten Stand weiß: Ernennung des Tablets und Annas Liste.
        val trust = GroupTrust().adopt(gid, signed1.update.auth, setOf(anna.publicKey.toHex(), bea.publicKey.toHex()))
        assertEquals(1, trust.lists.size)

        return buildJsonObject {
            putJsonObject("keys") {
                put("anna", fill(32, 0x11).toHex())
                put("tablet", fill(32, 0x21).toHex())
                put("bea", fill(32, 0x33).toHex())
                put("carl", fill(32, 0x41).toHex())
                put("carlPhone", fill(32, 0x42).toHex())
                put("dora", fill(32, 0x61).toHex())
                put("nonce", nonce.toHex())
                put("random", random.toHex())
                put("groupId", gid)
                put("communityId", cid)
                put("at", at)
            }
            putJsonObject("lists") {
                for ((name, l) in listOf("anna" to annaList, "annaWithout" to annaWithout, "foreign" to foreign, "carl" to carlList)) {
                    putJsonObject(name) {
                        put("body", l.body.toHex())
                        put("sig", l.sig.toHex())
                    }
                }
            }
            putJsonArray("group") {
                for ((name, signer, pair) in listOf(
                    Triple("tablet-1", "tablet", s1 to signed1), Triple("bea-2", "bea", s2 to signed2),
                    Triple("anna-3", "anna", s3 to signed3), Triple("tablet-4", "tablet", s4 to signed4),
                )) {
                    add(buildJsonObject {
                        put("name", name)
                        put("signer", signer)
                        put("unsigned", Codec.encodePayload(pair.first).toHex())
                        put("signed", Codec.encodePayload(pair.second.update).toHex())
                        put("certs", pair.second.certs.size)
                        put("lists", pair.second.lists.size)
                    })
                }
            }
            putJsonObject("moderation") {
                put("unsigned", Codec.encodePayload(modUnsigned).toHex())
                put("signed", Codec.encodePayload(mod).toHex())
                put("add", Codec.encodePayload(modAdd).toHex())
            }
            putJsonArray("community") {
                for ((name, signer, pair) in listOf(
                    Triple("tablet-1", "tablet", c1 to community1), Triple("bea-2", "bea", c2 to community2), Triple("tablet-3", "tablet", c3 to community3),
                )) {
                    add(buildJsonObject {
                        put("name", name)
                        put("signer", signer)
                        put("unsigned", Codec.encodePayload(pair.first).toHex())
                        put("signed", Codec.encodePayload(pair.second.update).toHex())
                    })
                }
            }
            putJsonArray("invalid") {
                for ((name, u) in listOf("missing" to missing, "foreign" to foreignList, "forgedList" to forgedList)) {
                    add(buildJsonObject {
                        put("name", name)
                        put("payload", Codec.encodePayload(u).toHex())
                    })
                }
            }
        }
    }

    /**
     * Was das iOS-Zweitgerät signiert hat (Vectors/ios-group-device.json, GroupDeviceVectorTests.swift mit
     * MESHUP_WRITE_IOS_VECTORS=1): Android nimmt die Stände als Neuling mit Kette an, prüft Moderation und Community.
     */
    @Test
    fun iosDeviceSignaturesVerifyOnAndroid() {
        val file = File(dir, "ios-group-device.json")
        if (!file.exists()) return
        val o = Json.parseToJsonElement(file.readText()).jsonObject
        fun str(obj: JsonObject, key: String) = obj.getValue(key).jsonPrimitive.content
        val member = str(o, "member")
        val now = str(o, "at").toLong()
        val groups = o.getValue("group").jsonArray
        assertTrue(groups.isNotEmpty())
        for (e in groups) {
            val entry = e.jsonObject
            val u = Codec.decodePayload(str(entry, "payload").hexToBytes()) as Payload.GroupUpdate
            val auth = u.auth!!
            if (str(entry, "device") == "1") assertTrue("${str(entry, "name")}: kein Gerät", auth.signer != null && auth.lists.isNotEmpty())
            val check = GroupAuth.verify(u, chain = true)
            assertTrue("${str(entry, "name")}: $check", check is GroupAuth.Check.Valid)
            val decision = GroupStateRules.decide(u, auth.by!!.toHex(), member, known = null, own = false, mayAdd = true, now = now)
            assertTrue("${str(entry, "name")}: $decision", decision is GroupStateRules.Decision.Accept)
            // Ein widerrufenes Gerät nähme Android nicht mehr an.
            auth.signer?.let { s -> assertTrue(GroupAuth.verify(u, chain = true) { it == s.toHex() } is GroupAuth.Check.Invalid) }
        }
        val m = Codec.decodePayload(str(o, "moderation").hexToBytes()) as Payload.GroupModeration
        assertTrue(m.signer != null && m.lists.size == 1)
        val modCheck = GroupAuth.verifyModeration(m)
        assertTrue("Moderation: $modCheck", modCheck is GroupAuth.Check.Valid)
        val c = Codec.decodePayload(str(o, "community").hexToBytes()) as Payload.CommunityUpdate
        assertTrue(c.auth?.signer != null)
        val communityCheck = GroupAuth.verifyCommunity(c, chain = true)
        assertTrue("Community: $communityCheck", communityCheck is GroupAuth.Check.Valid)
        assertTrue(CommunityRules.decide(c, known = null, own = false, welcome = true, now = now) is GroupStateRules.Decision.Accept)
    }
}
