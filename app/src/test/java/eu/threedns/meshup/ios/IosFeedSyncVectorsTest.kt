package eu.threedns.meshup.ios

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.CommunityInvitation
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Test

/**
 * Vectors/kotlin-feedsync.json: Feed und Community-Einladungen im Abgleich eigener Geräte für den iOS-Core – der eigene
 * Beitrag, Bearbeiten, Löschen und Umfrage-Ende als Spiegel ohne Chat (Tag wie an die Follower, FeedRepository mit
 * sealToChat(mirror = true)), Folgen, Reaktion, Stimme und feed-own mit dem Konto als Chat (FeedRepository.syncOwn), die
 * Einladung ohne Geheimnis und Stand an den Eingeladenen und die Antwort mit der Community als Chat (CommunityInvites)
 * (FeedSyncVectorTests.swift).
 */
class IosFeedSyncVectorsTest {
    private val at = 1791727402000L
    private val account = KeyPair.fromPrivate(fill(32, 0x11))
    private val bea = KeyPair.fromPrivate(ByteArray(32) { (it + 0x21).toByte() })
    private val push = "https://push.example.org/up/abc"
    private val community = "c".repeat(64)

    @Test
    fun feedSyncVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-feedsync.json", vectors())

    private fun own(chat: String?, inner: Payload, tag: String? = null) =
        Payload.Own(chat = chat, inner = Codec.encodePayload(inner), tag = tag, push = push)

    private fun vectors(): JsonObject {
        val beaHex = bea.publicKey.toHex()
        val me = account.publicKey.toHex()
        val invite = Payload.Message(
            id = "inv-1", sentAt = at, text = "Einladung",
            communityInvite = CommunityInvitation("inv-1", community, "ann-1", secret = null, until = at + 1000, state = null, members = 3),
        )
        val payloads = listOf(
            "own-feed-post" to own(null, Payload.FeedPost("p-1", at, "Hallo #mesh"), "feed:p-1"),
            "own-feed-edit" to own(null, Payload.FeedEdit("p-1", "Neu", at + 1), "feed:p-1"),
            "own-feed-delete" to own(null, Payload.FeedDelete(listOf("p-1")), "feed:p-1"),
            "own-feed-poll-end" to own(null, Payload.FeedPollEnd("p-1", at + 2), "feed:p-1"),
            "own-feed-follow" to own(beaHex, Payload.FeedFollow(true, at)),
            "own-feed-like" to own(beaHex, Payload.FeedLike(beaHex, "p-2", at, true, "🦄")),
            "own-feed-unlike" to own(beaHex, Payload.FeedLike(beaHex, "p-2", at + 1, false, null)),
            "own-feed-vote" to own(beaHex, Payload.FeedVote(beaHex, "p-2", 0, at, listOf(0, 2))),
            "own-feed-unvote" to own(beaHex, Payload.FeedVote(beaHex, "p-2", -1, at + 1)),
            "own-feed-muted" to own(beaHex, Payload.FeedOwn(muted = true)),
            "own-feed-seen" to own(me, Payload.FeedOwn(seenAt = at)),
            "own-feed-follower" to own(beaHex, Payload.FeedOwn(follower = false)),
            "own-community-invite" to own(beaHex, invite),
            "own-community-invite-answer" to own(community, Payload.CommunityInviteAnswer("inv-1", community, 3, at)),
        )
        return buildJsonObject {
            put("at", at)
            put("account", me)
            put("bea", beaHex)
            put("push", push)
            put("community", community)
            putJsonArray("payloads") { payloads.forEach { (name, p) -> add(entry(name, Codec.encodePayload(p))) } }
        }
    }
}
