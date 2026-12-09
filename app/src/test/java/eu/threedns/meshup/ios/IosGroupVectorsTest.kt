package eu.threedns.meshup.ios

import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.groups.GroupAuth
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.AdminCert
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupAuthInfo
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PollVoteInfo
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Test

/**
 * Vectors/kotlin-groups.json: Gruppen für den iOS-Core – Gruppen-ID mit Gründer, die kanonischen Bodies der Formate 1–4 und
 * der Moderation, Etiketten, Signaturen und Ernennungen (fester Zufall), vollständig signierte Stände mit Kette bis zum Gründer
 * (GroupAuth.sign mit festem Zufall – iOS signiert dieselben Stände und muss Byte für Byte dasselbe schreiben) und die
 * Kodierung von group, groupmod, join, join-rejected, leave und den Gruppenvarianten von react, vote, poll-close, timer, pin.
 * Benannte Argumente, damit neue Felder mit Vorgabewert den Generator nicht brechen.
 */
class IosGroupVectorsTest {

    @Test
    fun groupVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-groups.json", vectors())

    private val anna = KeyPair.fromPrivate(ByteArray(32) { (it + 1).toByte() })
    private val bea = KeyPair.fromPrivate(ByteArray(32) { (it + 0x21).toByte() })
    private val carl = KeyPair.fromPrivate(ByteArray(32) { (it + 0x41).toByte() })
    private val dora = KeyPair.fromPrivate(ByteArray(32) { (it + 0x61).toByte() })
    private val random = fill(64, 7)

    /** Wie GroupStateProtocolTest.golden(): Anna 0x11…, Bea 0x33…, gesperrt Max 0x44…; Geheimnis und Bild zählen nicht. */
    private val goldenAnna = fill(32, 0x11)
    private val goldenBea = fill(32, 0x33)
    private val goldenMax = fill(32, 0x44)
    private val goldenNonce = fill(16, 0x22)
    private val goldenId = GroupStateCodec.groupId(goldenAnna, goldenNonce)

    private fun golden() = Payload.GroupUpdate(
        groupId = goldenId,
        name = "Wandern",
        members = listOf(GroupMember(key = goldenBea, name = "Bea"), GroupMember(key = goldenAnna, name = "Anna", nodes = listOf("node.example:47480"))),
        admins = listOf(goldenAnna),
        version = 1_700_000_000_000,
        banned = listOf(GroupMember(key = goldenMax, name = "Max")),
        invite = fill(16, 9),
        avatarHash = fill(32, 0x55),
        avatar = byteArrayOf(1, 2, 3),
        pinAdminsOnly = true,
    )

    private fun bodies(name: String, u: Payload.GroupUpdate, by: ByteArray): JsonObject = buildJsonObject {
        put("name", name)
        put("payload", Codec.encodePayload(u).toHex())
        put("by", by.toHex())
        put("body1", GroupStateCodec.body(u, by).toHex())
        put("body2", GroupStateCodec.body2(u, by).toHex())
        put("body3", GroupStateCodec.body3(u, by).toHex())
        put("body4", GroupStateCodec.body4(u, by).toHex())
    }

    private fun vectors(): JsonObject {
        val v0 = 1_700_000_000_000L
        val nonce = fill(16, 0x22)
        val gid = GroupStateCodec.groupId(anna.publicKey, nonce)
        fun member(k: KeyPair, name: String, nodes: List<String> = emptyList()) = GroupMember(key = k.publicKey, name = name, nodes = nodes)

        // Ernennungskette: Anna gründet, ernennt Bea; Bea setzt den nächsten Stand (Kette Bea ← Anna), Carl ist Moderator.
        val s1 = Payload.GroupUpdate(
            groupId = gid, name = "Wandern", members = listOf(member(anna, "Anna", listOf("mesh-node1.3xd.eu:47480")), member(bea, "Bea"), member(carl, "Carl")),
            admins = listOf(anna.publicKey), version = v0, pinAdminsOnly = false, description = null, announce = false, calls = true, moderators = listOf(),
        )
        val signed1 = GroupAuth.sign(s1, anna.publicKey, nonce, GroupAuth.Signer(anna.publicKey, anna), emptyList(), emptyList(), random = { random })!!
        val s2 = s1.copy(admins = listOf(anna.publicKey, bea.publicKey), version = v0 + 1)
        val signed2 = GroupAuth.sign(s2, anna.publicKey, nonce, GroupAuth.Signer(anna.publicKey, anna), signed1.certs, emptyList(), random = { random })!!
        val s3 = s2.copy(version = v0 + 2, moderators = listOf(carl.publicKey), description = "Touren am Wochenende", name = "Wandern 🥾")
        val signed3 = GroupAuth.sign(s3, anna.publicKey, nonce, GroupAuth.Signer(bea.publicKey, bea), signed2.certs, emptyList(), random = { random })!!
        // Carl (Moderator laut s3) nimmt Dora auf; der Neue bekommt den Admin-Stand beigelegt.
        val modUnsigned = Payload.GroupModeration(
            groupId = gid, base = v0 + 2, version = v0 + 3, add = listOf(member(dora, "Dora")), by = carl.publicKey, sig = ByteArray(0),
        )
        val mod = GroupAuth.signModeration(modUnsigned, carl, random = random)!!
        val modWithState = mod.copy(state = signed3.update.copy(invite = null), invite = fill(16, 0x0b))
        val modRemove = GroupAuth.signModeration(
            Payload.GroupModeration(
                groupId = gid, base = v0 + 3, version = v0 + 4, remove = listOf(dora.publicKey), ban = listOf(member(dora, "Dora")),
                unban = listOf(fill(32, 0x44)), by = carl.publicKey, sig = ByteArray(0),
            ),
            carl, random = random,
        )!!

        val full = s3.copy(
            anonymous = listOf(carl.publicKey), banned = listOf(GroupMember(key = goldenMax, name = "Max")), invite = fill(16, 9),
            avatarHash = fill(16, 0x55), avatar = byteArrayOf(-1, -40, -1, 0, 1), bannerHash = fill(16, 0x66), banner = byteArrayOf(2, 3),
            pinAdminsOnly = true, announce = true, communityId = GroupStateCodec.groupId(bea.publicKey, nonce), calls = false,
            auth = GroupAuthInfo(
                founder = anna.publicKey, nonce = nonce, by = bea.publicKey, signer = dora.publicKey, sig = fill(64, 1),
                certs = listOf(AdminCert(admin = bea.publicKey, by = anna.publicKey, signer = null, sig = fill(64, 2)), AdminCert(admin = carl.publicKey, by = anna.publicKey, signer = dora.publicKey, sig = fill(64, 3))),
                sig2 = fill(64, 4), sig3 = fill(64, 5), sig4 = fill(64, 6),
            ),
        )
        val minimal = Payload.GroupUpdate(groupId = gid, name = "", members = listOf(member(anna, "Anna")), admins = listOf(anna.publicKey), version = 1)

        val payloads = listOf(
            "group-golden" to golden(),
            "group-full" to full,
            "group-minimal" to minimal,
            "group-signed-1" to signed1.update,
            "group-signed-2" to signed2.update,
            "group-signed-3" to signed3.update,
            "groupmod-add" to mod,
            "groupmod-add-state" to modWithState,
            "groupmod-remove-ban" to modRemove,
            "join" to Payload.JoinRequest(groupId = gid, secret = fill(16, 0x0b), name = "Dora", anonymous = false),
            "join-via" to Payload.JoinRequest(groupId = gid, secret = ByteArray(0), name = "", anonymous = false, via = carl.publicKey),
            "join-invite" to Payload.JoinRequest(groupId = gid, secret = fill(16, 0x0b), name = "Ëmil", anonymous = true, community = gid, invite = "inv-1"),
            "join-rejected" to Payload.JoinRejected(groupId = gid, reason = Payload.JoinRejected.BANNED),
            "join-rejected-confirm" to Payload.JoinRejected(groupId = gid, reason = Payload.JoinRejected.NOT_CONFIRMED),
            "leave" to Payload.GroupLeave(groupId = gid, at = v0 + 5),
            "msg-group-full" to Payload.Message(
                id = "g-1", sentAt = v0 + 6, groupId = gid, text = "@Bea schau mal", replyTo = "g-0", expiresInMs = 86_400_000,
                mentions = listOf(Mention(id = bea.publicKey.toHex(), start = 0, length = 4), Mention(id = Mention.ALL, start = 5, length = 0)), thread = "g-0",
            ),
            "react-group" to Payload.Reaction(messageId = "g-1", emoji = "👍", groupId = gid, at = v0 + 7),
            "vote-group" to Payload.Vote(pollId = "g-2", choices = listOf(0, 2), groupId = gid, at = v0 + 8),
            "poll-close-group" to Payload.PollClose(pollId = "g-2", groupId = gid, closedAt = v0 + 9, votes = listOf(PollVoteInfo(voter = bea.publicKey, choices = listOf(2), at = v0 + 8))),
            "timer-group" to Payload.ChatTimer(groupId = gid, disappearingMs = 604_800_000),
            "pin-group" to Payload.Pin(messageId = "g-1", durationMs = 604_800_000, groupId = gid, at = v0 + 10),
        )

        val invite = GroupInvite(groupId = gid, secret = fill(16, 0x0b).toHex(), adminKey = anna.publicKey.toHex(), name = "Wandern & Mehr 🥾/+")

        return buildJsonObject {
            putJsonObject("id") {
                put("founder", goldenAnna.toHex())
                put("nonce", goldenNonce.toHex())
                put("groupId", goldenId)
                put("idBytes", GroupStateCodec.idBytes(goldenId).toHex())
            }
            putJsonObject("keys") {
                put("anna", ByteArray(32) { (it + 1).toByte() }.toHex())
                put("bea", ByteArray(32) { (it + 0x21).toByte() }.toHex())
                put("carl", ByteArray(32) { (it + 0x41).toByte() }.toHex())
                put("dora", ByteArray(32) { (it + 0x61).toByte() }.toHex())
                put("random", random.toHex())
                put("nonce", nonce.toHex())
                put("groupId", gid)
            }
            putJsonObject("golden") {
                put("certMessage", GroupStateCodec.certMessage(goldenId, goldenBea, goldenAnna).toHex())
                put("stateSig", GroupStateCodec.signState(golden(), goldenAnna, anna, random).toHex())
                put("certSig", GroupStateCodec.cert(goldenId, goldenBea, goldenAnna, anna, random).sig.toHex())
                put("stateMessage1", GroupStateCodec.stateMessage(golden(), goldenAnna).toHex())
                put("stateMessage2", GroupStateCodec.stateMessage2(golden(), goldenAnna).toHex())
                put("stateMessage3", GroupStateCodec.stateMessage3(golden(), goldenAnna).toHex())
                put("stateMessage4", GroupStateCodec.stateMessage4(golden(), goldenAnna).toHex())
            }
            putJsonArray("bodies") {
                add(bodies("golden", golden(), goldenAnna))
                add(bodies("full", full, bea.publicKey))
                add(bodies("minimal", minimal, anna.publicKey))
                add(bodies("signed-3", signed3.update, bea.publicKey))
                add(bodies("moderators-unsorted", s3.copy(members = s3.members + member(dora, "Dora"), moderators = listOf(dora.publicKey, carl.publicKey)), anna.publicKey))
            }
            putJsonArray("moderation") {
                for ((name, m) in listOf("add" to mod, "add-state" to modWithState, "remove-ban" to modRemove)) {
                    addJsonObject {
                        put("name", name)
                        put("payload", Codec.encodePayload(m).toHex())
                        put("body", GroupStateCodec.moderationBody(m).toHex())
                        put("message", GroupStateCodec.moderationMessage(m).toHex())
                    }
                }
            }
            putJsonArray("signed") {
                for ((name, pair) in listOf("1" to (s1 to signed1), "2" to (s2 to signed2), "3" to (s3 to signed3))) {
                    addJsonObject {
                        put("name", name)
                        put("unsigned", Codec.encodePayload(pair.first).toHex())
                        put("signed", Codec.encodePayload(pair.second.update).toHex())
                        put("by", pair.second.update.auth!!.by!!.toHex())
                    }
                }
            }
            putJsonArray("payloads") {
                for ((name, p) in payloads) add(entry(name, Codec.encodePayload(p)))
            }
            putJsonObject("invite") {
                put("groupId", invite.groupId)
                put("secret", invite.secret)
                put("adminKey", invite.adminKey)
                put("name", invite.name)
                put("uri", invite.toUri())
            }
        }
    }
}
