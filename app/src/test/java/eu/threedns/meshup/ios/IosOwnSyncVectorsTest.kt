package eu.threedns.meshup.ios

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.devices.GapClock
import eu.threedns.meshup.devices.GapDay
import eu.threedns.meshup.devices.GapEvent
import eu.threedns.meshup.devices.GapItem
import eu.threedns.meshup.devices.GapMessage
import eu.threedns.meshup.devices.GapPoll
import eu.threedns.meshup.devices.GapProtocol
import eu.threedns.meshup.devices.GapReaction
import eu.threedns.meshup.devices.GapReceipt
import eu.threedns.meshup.devices.GapRules
import eu.threedns.meshup.devices.GapVote
import eu.threedns.meshup.devices.GapWireEntry
import eu.threedns.meshup.ios.IosVectors.entry
import eu.threedns.meshup.ios.IosVectors.fill
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.mesh.protocol.OwnClockInfo
import eu.threedns.meshup.mesh.protocol.OwnStickerFavorite
import eu.threedns.meshup.mesh.protocol.OwnStickerPack
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.StickerData
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Test

/**
 * Vectors/kotlin-ownsync.json: Abgleich eigener Geräte mit Uhren je Eintrag für den iOS-Core – own-group, own-broadcast,
 * own-chat-list, own-stickers (voll und mit Vorgabewerten), own-net-story – und alle Nachrichten des Lückenfüllers (GAP: SUMMARY, DIFF, WANT,
 * ITEMS mit einer vollen und einer Zustands-Nachricht, CLOCKS, EVENTS, BUSY) samt Prüfsummen der Regeln
 * (OwnSyncVectorTests.swift).
 */
class IosOwnSyncVectorsTest {
    private val at = 1791727402000L
    private val account = KeyPair.fromPrivate(fill(32, 0x11))
    private val bea = KeyPair.fromPrivate(ByteArray(32) { (it + 0x21).toByte() })
    private val gid = "0b8a9c1e-1111-4222-8333-944445555666"

    @Test
    fun ownSyncVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-ownsync.json", vectors())

    private fun vectors(): JsonObject {
        val beaHex = bea.publicKey.toHex()
        val group = Payload.GroupUpdate(
            groupId = gid, name = "Wandern", members = listOf(GroupMember(account.publicKey, "Ich"), GroupMember(bea.publicKey, "Bea")),
            admins = listOf(account.publicKey), version = 7, banned = listOf(GroupMember(fill(32, 0x44), "X")), invite = fill(16, 0x33),
        )
        val sticker = StickerData(id = "ab".repeat(32), mime = "image/webp", data = byteArrayOf(1, 2, 3), still = byteArrayOf(9), emoji = "😀")
        val payloads = listOf(
            "own-group" to Payload.OwnGroup(
                group, clocks = listOf(OwnClockInfo("g.name", at), OwnClockInfo("g.m.$beaHex", at + 1)), joined = listOf(beaHex), rejected = listOf("44".repeat(32)),
            ),
            "own-group-plain" to Payload.OwnGroup(Payload.GroupUpdate(gid, "G", emptyList(), emptyList(), 2)),
            "own-broadcast" to Payload.OwnBroadcast(gid, "Familie", listOf(GroupMember(bea.publicKey, "Bea")), listOf(OwnClockInfo("bc.name", 5)), createdAt = 3),
            "own-broadcast-plain" to Payload.OwnBroadcast(gid),
            "own-chat-list" to Payload.OwnChatList(
                gid, "Familie", "👪", "pink", 7, listOf(beaHex, "x:ab12cd34:AbCdEf123"), deleted = false, clocks = listOf(OwnClockInfo("l.name", 5)), createdAt = 3,
            ),
            "own-chat-list-deleted" to Payload.OwnChatList(gid, deleted = true, clocks = listOf(OwnClockInfo("l.del", 9))),
            "own-stickers" to Payload.OwnStickers(
                packs = listOf(
                    OwnStickerPack("p-1", at = at, name = "Katzen", publisher = "Ich", nameAt = at, items = listOf("ab".repeat(32)), itemsAt = at + 1, createdAt = at - 5),
                    OwnStickerPack("p-2", at = at + 2, deleted = true),
                ),
                order = listOf("p-1"), orderAt = at, favorites = listOf(OwnStickerFavorite("cd".repeat(32), at, true), OwnStickerFavorite("ef".repeat(32), at, false)),
                stickers = listOf(sticker), want = listOf("12".repeat(32)), merge = true, reply = true,
            ),
            "own-stickers-plain" to Payload.OwnStickers(),
            "own-stickers-order-empty" to Payload.OwnStickers(order = emptyList()),
            "own-net-story" to Payload.OwnNetStory(
                beaHex, "x:22232425:whatsapp:AbC", "whatsapp", "x:22232425:QrS", "\$event1", at,
                Payload.Story("n1", at, StoryKind.TEXT, "Hallo", background = 0xFF112233.toInt(), expiresInMs = 3_600_000), viewed = true,
            ),
            "own-net-story-plain" to Payload.OwnNetStory(
                beaHex, "x:22232425:whatsapp:AbC", "whatsapp", "x:22232425:QrS", "\$event2", at,
                Payload.Story("n2", at, StoryKind.IMAGE, image = byteArrayOf(1, 2, 3), width = 4, height = 5, expiresInMs = 60_000),
            ),
        )
        val full = GapItem(
            id = "m-1", chat = gid, sender = beaHex, outgoing = false, kind = 1, timestamp = at + 5, sentAt = at, text = "Hallo @Bea", media = byteArrayOf(5, 6),
            preview = true, mediaWidth = 640, mediaHeight = 480, mediaDuration = 3, waveform = byteArrayOf(1, 9), played = true,
            file = FileOffer(fill(16, 1), "a.mp4", "video/mp4", 1000, 512, fill(32, 2), fill(64, 3), width = 10, height = 20, durationMs = 30),
            replyTo = "m-0", status = 2, read = false, deleted = false, forwarded = true, linkUrl = "https://example.org", linkTitle = "T",
            linkDescription = "D", linkImage = byteArrayOf(7), latitude = 52.5, longitude = 13.25, accuracy = 4.5f, liveUntil = at + 100,
            locationUpdatedAt = at + 50, expiresAt = at + 1000, editedAt = at + 7, storyId = "s-1", albumId = "al-1", albumIndex = 2, viewOnce = true,
            viewedAt = at + 9, radio = true, requestState = 1, requestUntil = at + 77, liveDevice = beaHex,
            poll = GapPoll("[\"A\",\"B\"]", true, endsAt = at + 3, closedAt = at + 4, votes = listOf(GapVote(beaHex, "[0]", at + 2))),
            reactions = listOf(GapReaction(beaHex, "👍", at + 1)), receipts = listOf(GapReceipt(beaHex, sent = at, delivered = at + 1, read = at + 2, opened = at + 3)),
            mentions = listOf(Mention(beaHex, 6, 4)), sticker = "{\"id\":\"x\"}", thread = "m-root", replyFallback = true,
        )
        val state = GapItem(id = "m-2", chat = beaHex, sender = account.publicKey.toHex(), outgoing = true, kind = 0, timestamp = at, sentAt = at, full = false, status = 3)
        val entries = listOf(
            eu.threedns.meshup.devices.GapEntry("m-1", gid, at, 2),
            eu.threedns.meshup.devices.GapEntry("m-2", beaHex, at - GapRules.DAY_MS, GapRules.state(true, 0, false, at, true, false, false, 0, 3)),
        )
        val summary = GapRules.summarize(entries, GapRules.window(at, false))
        val gap = listOf(
            "summary" to GapMessage(
                GapProtocol.Type.SUMMARY, round = -5, from = summary.from, to = at + GapRules.DAY_MS, text = true, chats = summary.chats, days = summary.days,
                state = GapRules.clockDigest(mapOf("profile" to 5L, "setting:readReceipts" to 7L)),
            ),
            "diff" to GapMessage(
                GapProtocol.Type.DIFF, round = 42, chats = listOf(gid, beaHex), days = listOf(GapDay(0, 20737, 1), GapDay(1, 20736, 0)),
                entries = listOf(GapWireEntry(0, "m-1", at, 2)), more = true,
            ),
            "want" to GapMessage(GapProtocol.Type.WANT, round = 42, ids = listOf("m-1"), stateIds = listOf("m-2", "m-3")),
            "items" to GapMessage(GapProtocol.Type.ITEMS, round = 42, items = listOf(full, state)),
            "clocks" to GapMessage(GapProtocol.Type.CLOCKS, round = 42, clocks = listOf(GapClock("profile", 5), GapClock("setting:readReceipts", 7)), after = "chat:a", upTo = "setting:z", reply = true),
            "events" to GapMessage(GapProtocol.Type.EVENTS, round = 42, events = listOf(GapEvent(byteArrayOf(1, 2)), GapEvent(byteArrayOf()))),
            "busy" to GapMessage(GapProtocol.Type.BUSY),
        )
        return buildJsonObject {
            put("at", at)
            put("account", account.publicKey.toHex())
            put("bea", beaHex)
            putJsonArray("payloads") { payloads.forEach { (name, p) -> add(entry(name, Codec.encodePayload(p))) } }
            putJsonArray("gap") { gap.forEach { (name, m) -> add(entry(name, GapProtocol.encode(m))) } }
            put("dayHash", summary.days.joinToString(",") { it.hash.toHex() })
            put("summaryFrom", summary.from)
            put("ownState", GapRules.state(true, 0, false, at, true, false, false, 0, 3))
        }
    }
}
