package eu.threedns.meshup.ios

import eu.threedns.meshup.contact.CommunityInvite
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.XEdDSA
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.FeedAuth
import eu.threedns.meshup.groups.GroupAuth
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.AdminCert
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CommunityCodec
import eu.threedns.meshup.mesh.protocol.CommunityGroupInfo
import eu.threedns.meshup.mesh.protocol.CommunityInvitation
import eu.threedns.meshup.mesh.protocol.FeedAuthor
import eu.threedns.meshup.mesh.protocol.FeedBoost
import eu.threedns.meshup.mesh.protocol.FeedImage
import eu.threedns.meshup.mesh.protocol.FeedPoll
import eu.threedns.meshup.mesh.protocol.FeedReactionCount
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.FeedSignature
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.GroupAuthInfo
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.GroupStateCodec
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import eu.threedns.meshup.mesh.protocol.TallyCount
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Test

/**
 * Vectors/kotlin-social.json: Communitys, Broadcast-Listen und Feed für den iOS-Core – Community-ID mit Gründer, die
 * kanonischen Bodies der Formate 1 und 2 des Community-Stands, Etiketten, Ernennungen und Signaturen (fester Zufall),
 * vollständig signierte Stände (GroupAuth.signCommunity – iOS signiert dieselben Stände und muss Byte für Byte dasselbe
 * schreiben), der Community-Link, die Signatur eines Feed-Beitrags (FeedAuth.message samt Umfrage, Fotos und Video) und die
 * Kodierung aller Inhalte: community, community-invite-answer, tally, msg mit communityInvite bzw. tally, group mit
 * beigelegtem Community-Stand, join über die Community, feed-post (auch geteilt, weitergereicht, Video), feed-follow,
 * feed-followed, feed-like, feed-vote, feed-poll-end, feed-delete, feed-edit, feed-own, feed-stats. Broadcast-Listen haben kein
 * eigenes Format (Kopien sind gewöhnliche Nachrichten). Benannte Argumente, damit neue Felder mit Vorgabewert den Generator
 * nicht brechen.
 */
class IosSocialVectorsTest {

    @Test
    fun socialVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-social.json", vectors())

    private val anna = KeyPair.fromPrivate(ByteArray(32) { (it + 1).toByte() })
    private val bea = KeyPair.fromPrivate(ByteArray(32) { (it + 0x21).toByte() })
    private val carl = KeyPair.fromPrivate(ByteArray(32) { (it + 0x41).toByte() })
    private val random = fill(64, 7)

    private fun member(k: KeyPair, name: String, nodes: List<String> = emptyList()) = GroupMember(key = k.publicKey, name = name, nodes = nodes)

    private fun communityBodies(name: String, c: Payload.CommunityUpdate, by: ByteArray): JsonObject = buildJsonObject {
        put("name", name)
        put("payload", Codec.encodePayload(c).toHex())
        put("by", by.toHex())
        put("body1", CommunityCodec.body(c, by).toHex())
        put("body2", CommunityCodec.body2(c, by).toHex())
        put("message1", CommunityCodec.stateMessage(c, by).toHex())
        put("message2", CommunityCodec.stateMessage2(c, by).toHex())
        put("needsFormat2", CommunityCodec.needsFormat2(c))
        put("bare", Codec.encodePayload(CommunityCodec.bare(c)).toHex())
    }

    private fun vectors(): JsonObject {
        val v0 = 1_700_000_000_000L
        val nonce = fill(16, 0x22)
        val cid = CommunityCodec.communityId(anna.publicKey, nonce)
        val announcement = GroupStateCodec.groupId(anna.publicKey, fill(16, 0x23))
        val g1 = GroupStateCodec.groupId(bea.publicKey, fill(16, 0x24))
        val g2 = GroupStateCodec.groupId(carl.publicKey, fill(16, 0x25))
        val jpeg = byteArrayOf(-1, -40, -1, -32, 0, 16, 74, 70, 73, 70, 0, 1, -1, -39)

        // ---------------------------------------------------------------- Community
        val c1 = Payload.CommunityUpdate(
            communityId = cid, name = "Nachbarschaft", version = v0, admins = listOf(member(anna, "Anna")), announcement = announcement,
            description = "Alles rund ums Viertel",
        )
        val signed1 = GroupAuth.signCommunity(c1, anna.publicKey, nonce, GroupAuth.Signer(anna.publicKey, anna), emptyList(), emptyList(), random = { random })!!
        // Anna ernennt Bea; Bea setzt den nächsten Stand mit zwei Gruppen (Kette Bea ← Anna).
        val c2 = c1.copy(
            version = v0 + 1, admins = listOf(member(bea, "Bea"), member(anna, "Anna")),
            groups = listOf(
                CommunityGroupInfo(groupId = g2, name = "Garten", admins = listOf(carl.publicKey), members = 12),
                CommunityGroupInfo(groupId = g1, name = "Flohmarkt 🧺", admins = listOf(bea.publicKey, anna.publicKey), members = 3, avatarHash = fill(16, 0x31), avatar = jpeg),
            ),
            avatarHash = fill(16, 0x55), avatar = jpeg,
        )
        val signed2a = GroupAuth.signCommunity(c2, anna.publicKey, nonce, GroupAuth.Signer(anna.publicKey, anna), signed1.certs, emptyList(), random = { random })!!
        val c3 = c2.copy(version = v0 + 2, name = "Nachbarschaft Süd")
        val signed3 = GroupAuth.signCommunity(c3, anna.publicKey, nonce, GroupAuth.Signer(bea.publicKey, bea), signed2a.certs, emptyList(), random = { random })!!
        val dissolved = c3.copy(version = v0 + 3, groups = emptyList(), dissolved = true, avatar = null)
        val signedDissolved = GroupAuth.signCommunity(dissolved, anna.publicKey, nonce, GroupAuth.Signer(anna.publicKey, anna), signed2a.certs, emptyList(), random = { random })!!
        val minimal = Payload.CommunityUpdate(communityId = cid, name = "", version = 1, admins = listOf(member(anna, "Anna")), announcement = announcement)
        val full = c2.copy(
            auth = GroupAuthInfo(
                founder = anna.publicKey, nonce = nonce, by = bea.publicKey, signer = carl.publicKey, sig = fill(64, 1),
                certs = listOf(AdminCert(admin = bea.publicKey, by = anna.publicKey, signer = null, sig = fill(64, 2))),
                lists = listOf(SignedDeviceList(body = byteArrayOf(1, 2, 3), sig = fill(64, 3))), sig2 = fill(64, 4),
            ),
        )

        // ---------------------------------------------------------------- Gruppen mit Community
        val groupWithCommunity = Payload.GroupUpdate(
            groupId = announcement, name = "Nachbarschaft", members = listOf(member(anna, "Anna"), member(bea, "Bea")),
            admins = listOf(anna.publicKey), version = v0 + 5, pinAdminsOnly = false, description = null, announce = true,
            communityId = cid, community = CommunityCodec.bare(signed3.update), calls = false, moderators = listOf(),
        )
        val proof = Payload.GroupUpdate(
            groupId = g1, name = "Flohmarkt", members = listOf(member(bea, "Bea"), member(carl, "Carl")), admins = listOf(bea.publicKey),
            version = v0 + 6, announce = false, communityId = cid, calls = true, moderators = listOf(),
        )

        // ---------------------------------------------------------------- Einladung
        val link = CommunityInvite(communityId = cid, groupId = announcement, secret = fill(16, 0x0b).toHex(), adminKey = anna.publicKey.toHex(), name = "Nachbarschaft Süd & Co/+")
        val invitation = CommunityInvitation(
            id = "inv-5f0c2a9e", communityId = cid, announcement = announcement, secret = fill(16, 0x0b), until = v0 + 2_592_000_000L,
            state = signed3.update.copy(avatar = jpeg), members = 7,
        )
        val inviteText = "Ich lade dich in meine MeshUp-Community „Nachbarschaft Süd“ ein. Zum Beitreten den Link öffnen:\n" + link.toUri()

        // ---------------------------------------------------------------- Feed
        val annaHex = anna.publicKey.toHex()
        val beaHex = bea.publicKey.toHex()
        val offer = FileOffer(
            fileId = ByteArray(16) { (it * 7 - 60).toByte() }, name = "Feed_7d4b.mp4", mime = "video/mp4", size = 4_718_592, chunkSize = 262_144,
            key = ByteArray(32) { (it * 3).toByte() }, hashes = ByteArray(64) { (it + 100).toByte() }, thumbnail = jpeg, width = 720, height = 1280,
            durationMs = 15_000,
        )
        val photoOffer = offer.copy(fileId = fill(16, 0x41), name = "Feed_photo.jpg", mime = "image/jpeg", size = 2_000_000, thumbnail = null, durationMs = 0)
        val poll = FeedPoll(options = listOf("Ja", "Nein", "Vielleicht 🤔"), endsAt = v0 + 86_400_000, multi = true)
        val image2 = byteArrayOf(-1, -40, 1, 2, 3, -1, -39)
        val authMessages = listOf(
            "plain" to FeedAuth.message(author = annaHex.uppercase(), id = "p-1", sentAt = v0, text = "Hallo #Welt", images = emptyList(), file = null, reply = null, quote = null),
            "no-text" to FeedAuth.message(author = annaHex, id = "p-2", sentAt = v0 + 1, text = null, images = listOf(jpeg, image2), file = null, reply = null, quote = null),
            "video" to FeedAuth.message(author = annaHex, id = "p-3", sentAt = v0 + 2, text = "Clip", images = emptyList(), file = offer, reply = null, quote = null),
            "comment" to FeedAuth.message(
                author = beaHex, id = "c-1", sentAt = v0 + 3, text = "Schön 😀", images = emptyList(), file = null,
                reply = FeedRef(author = annaHex, id = "p-1"), quote = FeedRef(author = carl.publicKey.toHex(), id = "c-0"),
            ),
            "poll" to FeedAuth.message(author = annaHex, id = "p-4", sentAt = v0 + 4, text = "Grillen?", images = emptyList(), file = null, reply = null, quote = null, poll = poll),
            "poll-single" to FeedAuth.message(
                author = annaHex, id = "p-5", sentAt = v0 + 5, text = "Wann?", images = emptyList(), file = null, reply = null, quote = null,
                poll = FeedPoll(options = listOf("Sa", "So"), endsAt = 0, multi = false, closedAt = v0 + 9),
            ),
            "photos" to FeedAuth.message(
                author = annaHex, id = "p-6", sentAt = v0 + 6, text = null, images = listOf(jpeg), file = null, reply = null, quote = null,
                photos = listOf(photoOffer),
            ),
        )
        val postMessage = FeedAuth.message(author = annaHex, id = "p-1", sentAt = v0, text = "Hallo #Welt", images = listOf(jpeg, image2), file = null, reply = null, quote = null, poll = poll)
        val postAuth = FeedSignature(sig = XEdDSA.sign(anna.privateKey, postMessage, random))
        val commentAuth = FeedSignature(
            sig = XEdDSA.sign(bea.privateKey, authMessages[3].second, random), signer = carl.publicKey,
            list = SignedDeviceList(body = byteArrayOf(9, 8, 7), sig = fill(64, 5)),
        )
        val link1 = LinkPreviewInfo(url = "https://example.org/a", title = "Beispiel", description = "Eine Seite", image = jpeg)
        val post = Payload.FeedPost(
            id = "p-1", sentAt = v0, text = "Hallo #Welt", image = jpeg, width = 640, height = 480, link = link1,
            images = listOf(FeedImage(bytes = image2, width = 320, height = 240)), auth = postAuth,
            mentions = listOf(Mention(id = beaHex, start = 0, length = 4)), poll = poll, photos = listOf(photoOffer, photoOffer.copy(fileId = fill(16, 0x42))),
        )
        val comment = Payload.FeedPost(
            id = "c-1", sentAt = v0 + 3, text = "Schön 😀", reply = FeedRef(author = annaHex, id = "p-1"),
            author = FeedAuthor(key = beaHex, name = "Bea", avatar = jpeg), auth = commentAuth, quote = FeedRef(author = carl.publicKey.toHex(), id = "c-0"),
        )
        val boost = Payload.FeedPost(
            id = "b-1", sentAt = v0 + 10, text = "Lest das!",
            boost = FeedBoost(
                author = annaHex, name = "Anna", id = "p-1", sentAt = v0, text = "Hallo #Welt", image = jpeg, width = 640, height = 480, link = link1,
                images = listOf(FeedImage(bytes = image2)), file = null, auth = postAuth, avatar = jpeg, poll = poll.copy(closedAt = v0 + 20), photos = listOf(photoOffer),
            ),
        )
        val video = Payload.FeedPost(id = "p-3", sentAt = v0 + 2, text = "Clip", file = offer, auth = FeedSignature(sig = fill(64, 6)))

        val payloads = listOf(
            "community-minimal" to minimal,
            "community-full" to full,
            "community-signed-1" to signed1.update,
            "community-signed-2" to signed2a.update,
            "community-signed-3" to signed3.update,
            "community-dissolved" to signedDissolved.update,
            "community-invite-answer" to Payload.CommunityInviteAnswer(id = "inv-5f0c2a9e", communityId = cid, answer = Payload.CommunityInviteAnswer.DECLINED, at = v0 + 30),
            "community-invite-revoked" to Payload.CommunityInviteAnswer(id = "inv-5f0c2a9e", communityId = cid, answer = Payload.CommunityInviteAnswer.REVOKED, at = v0 + 31),
            "msg-community-invite" to Payload.Message(id = "inv-5f0c2a9e", sentAt = v0 + 32, text = inviteText, communityInvite = invitation),
            "msg-community-invite-own" to Payload.Message(
                id = "inv-5f0c2a9f", sentAt = v0 + 33, text = inviteText,
                communityInvite = CommunityInvitation(id = "inv-5f0c2a9f", communityId = cid, announcement = announcement, until = v0 + 40),
            ),
            "msg-tally" to Payload.Message(id = "a-1", sentAt = v0 + 34, groupId = announcement, text = "Straßenfest am Samstag!", tally = true),
            "tally" to Payload.Tally(
                messageId = "a-1", groupId = announcement, at = v0 + 35,
                reactions = listOf(TallyCount(emoji = "👍", n = 12), TallyCount(emoji = "❤️", n = 3)), votes = listOf(4, 0, 9), voters = 11,
            ),
            "tally-minimal" to Payload.Tally(messageId = "a-2", groupId = announcement, at = v0 + 36),
            "group-with-community" to groupWithCommunity,
            "join-community" to Payload.JoinRequest(groupId = announcement, secret = ByteArray(0), name = "Carl", anonymous = false, community = cid, proof = proof),
            "feed-post" to post,
            "feed-post-minimal" to Payload.FeedPost(id = "p-0", sentAt = v0, text = "Hi"),
            "feed-post-comment-relayed" to comment,
            "feed-post-boost" to boost,
            "feed-post-video" to video,
            "feed-follow" to Payload.FeedFollow(follow = true, at = v0 + 40),
            "feed-unfollow" to Payload.FeedFollow(follow = false, at = v0 + 41),
            "feed-followed" to Payload.FeedFollowed(at = v0 + 40),
            "feed-followed-approved" to Payload.FeedFollowed(at = v0 + 42, approved = true),
            "feed-like" to Payload.FeedLike(author = annaHex, id = "p-1", at = v0 + 43, liked = true),
            "feed-like-emoji" to Payload.FeedLike(author = annaHex, id = "p-1", at = v0 + 44, liked = true, emoji = "😂"),
            "feed-unlike" to Payload.FeedLike(author = annaHex, id = "p-1", at = v0 + 45, liked = false),
            "feed-vote" to Payload.FeedVote(author = annaHex, id = "p-4", option = 0, at = v0 + 46, options = listOf(0, 2)),
            "feed-vote-single" to Payload.FeedVote(author = annaHex, id = "p-5", option = 1, at = v0 + 47),
            "feed-vote-withdrawn" to Payload.FeedVote(author = annaHex, id = "p-5", option = -1, at = v0 + 48),
            "feed-poll-end" to Payload.FeedPollEnd(id = "p-4", at = v0 + 49),
            "feed-delete" to Payload.FeedDelete(ids = listOf("p-1", "c-1")),
            "feed-edit" to Payload.FeedEdit(id = "c-1", text = "@Anna schön", at = v0 + 50, auth = commentAuth, author = beaHex, mentions = listOf(Mention(id = annaHex, start = 0, length = 5))),
            "feed-edit-minimal" to Payload.FeedEdit(id = "p-1", at = v0 + 51),
            "feed-own" to Payload.FeedOwn(muted = true, seenAt = v0 + 52, follower = false),
            "feed-own-minimal" to Payload.FeedOwn(),
            "feed-stats" to Payload.FeedStats(
                id = "p-4", likes = 5, replies = 2, at = v0 + 53,
                reactions = listOf(FeedReactionCount(emoji = "❤️", count = 3), FeedReactionCount(emoji = "😂", count = 2)), votes = listOf(1, 0, 4), voters = 4,
            ),
            "feed-stats-minimal" to Payload.FeedStats(id = "p-1", likes = 0, replies = 0, at = v0 + 54),
        )

        return buildJsonObject {
            putJsonObject("keys") {
                put("anna", ByteArray(32) { (it + 1).toByte() }.toHex())
                put("bea", ByteArray(32) { (it + 0x21).toByte() }.toHex())
                put("carl", ByteArray(32) { (it + 0x41).toByte() }.toHex())
                put("random", random.toHex())
                put("nonce", nonce.toHex())
            }
            putJsonObject("community") {
                put("communityId", cid)
                put("idBytes", GroupStateCodec.idBytes(cid).toHex())
                put("announcement", announcement)
                put("certMessage", CommunityCodec.certMessage(cid, bea.publicKey, anna.publicKey).toHex())
                put("certSig", CommunityCodec.cert(cid, bea.publicKey, anna.publicKey, anna, random).sig.toHex())
                put("stateSig", CommunityCodec.signState(c1, anna.publicKey, anna, random).toHex())
                put("stateSig2", CommunityCodec.signState2(c1, anna.publicKey, anna, random).toHex())
                putJsonArray("bodies") {
                    add(communityBodies("first", c1, anna.publicKey))
                    add(communityBodies("groups", c2, bea.publicKey))
                    add(communityBodies("full", full, bea.publicKey))
                    add(communityBodies("minimal", minimal, anna.publicKey))
                    add(communityBodies("dissolved", dissolved, anna.publicKey))
                }
                putJsonArray("signed") {
                    for ((name, pair) in listOf("1" to (c1 to signed1), "2" to (c2 to signed2a), "3" to (c3 to signed3), "dissolved" to (dissolved to signedDissolved))) {
                        addJsonObject {
                            put("name", name)
                            put("unsigned", Codec.encodePayload(pair.first).toHex())
                            put("signed", Codec.encodePayload(pair.second.update).toHex())
                            put("by", pair.second.update.auth!!.by!!.toHex())
                        }
                    }
                }
                putJsonObject("link") {
                    put("communityId", link.communityId)
                    put("groupId", link.groupId)
                    put("secret", link.secret)
                    put("adminKey", link.adminKey)
                    put("name", link.name)
                    put("uri", link.toUri())
                    put("inviteText", inviteText)
                }
            }
            putJsonObject("feed") {
                putJsonArray("auth") {
                    for ((name, message) in authMessages) {
                        addJsonObject {
                            put("name", name)
                            put("message", message.toHex())
                        }
                    }
                }
                put("postMessage", postMessage.toHex())
                put("postSig", postAuth.sig.toHex())
                put("commentSig", commentAuth.sig.toHex())
            }
            putJsonArray("payloads") {
                for ((name, p) in payloads) add(entry(name, Codec.encodePayload(p)))
            }
        }
    }
}
