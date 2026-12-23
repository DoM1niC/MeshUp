import Foundation
import XCTest
@testable import MeshUpCore

/// Abgleich eigener Geräte mit Uhren (own-group, own-broadcast, own-chat-list, own-stickers) und alle GAP-Nachrichten des
/// Lückenfüllers – Byte für Byte wie die App (IosOwnSyncVectorsTest.kt).
final class OwnSyncVectorTests: XCTestCase {
    private var vectors: [String: Any] {
        get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-ownsync.json") }
    }

    private func fill(_ n: Int, _ v: UInt8) -> Data { Data(repeating: v, count: n) }

    func testOwnSyncPayloadsWithClocksMatchApp() throws {
        let v = try vectors
        let at = v.int("at")
        let account = try KeyPair.fromPrivate(fill(32, 0x11)).publicKey
        let beaKey = try KeyPair.fromPrivate(Data((0..<32).map { UInt8($0 + 0x21) })).publicKey
        let bea = beaKey.hex
        XCTAssertEqual(bea, v.str("bea"))
        let gid = "0b8a9c1e-1111-4222-8333-944445555666"
        var group = GroupUpdate(groupId: gid, name: "Wandern", members: [GroupMember(key: account, name: "Ich"), GroupMember(key: beaKey, name: "Bea")],
                                admins: [account], version: 7)
        group.banned = [GroupMember(key: fill(32, 0x44), name: "X")]
        group.invite = fill(16, 0x33)
        let sticker = StickerData(id: String(repeating: "ab", count: 32), mime: "image/webp", data: Data([1, 2, 3]), still: Data([9]), emoji: "😀")
        var text = StoryPayload(id: "n1", sentAt: at, kind: StoryKind.text, text: "Hallo", expiresInMs: 3_600_000)
        text.background = Int(Int32(bitPattern: 0xFF11_2233))
        var photo = StoryPayload(id: "n2", sentAt: at, kind: StoryKind.image, expiresInMs: 60_000)
        photo.image = Data([1, 2, 3])
        photo.width = 4
        photo.height = 5
        let expected: [String: DevicePayload] = [
            "own-group": .ownGroup(OwnGroup(group: group, clocks: [OwnClockInfo(item: "g.name", at: at), OwnClockInfo(item: "g.m.\(bea)", at: at + 1)],
                                            joined: [bea], rejected: [String(repeating: "44", count: 32)])),
            "own-group-plain": .ownGroup(OwnGroup(group: GroupUpdate(groupId: gid, name: "G", members: [], admins: [], version: 2))),
            "own-broadcast": .ownBroadcast(OwnBroadcast(id: gid, name: "Familie", recipients: [GroupMember(key: beaKey, name: "Bea")],
                                                        clocks: [OwnClockInfo(item: "bc.name", at: 5)], createdAt: 3)),
            "own-broadcast-plain": .ownBroadcast(OwnBroadcast(id: gid)),
            "own-chat-list": .ownChatList(OwnChatList(id: gid, name: "Familie", emoji: "👪", color: "pink", position: 7, chats: [bea, "x:ab12cd34:AbCdEf123"],
                                                      clocks: [OwnClockInfo(item: "l.name", at: 5)], createdAt: 3)),
            "own-chat-list-deleted": .ownChatList(OwnChatList(id: gid, deleted: true, clocks: [OwnClockInfo(item: "l.del", at: 9)])),
            "own-stickers": .ownStickers(OwnStickers(
                packs: [OwnStickerPack(id: "p-1", at: at, name: "Katzen", publisher: "Ich", nameAt: at, items: [String(repeating: "ab", count: 32)], itemsAt: at + 1,
                                       createdAt: at - 5),
                        OwnStickerPack(id: "p-2", at: at + 2, deleted: true)],
                order: ["p-1"], orderAt: at,
                favorites: [OwnStickerFavorite(id: String(repeating: "cd", count: 32), at: at, favorite: true),
                            OwnStickerFavorite(id: String(repeating: "ef", count: 32), at: at, favorite: false)],
                stickers: [sticker], want: [String(repeating: "12", count: 32)], merge: true, reply: true)),
            "own-stickers-plain": .ownStickers(OwnStickers()),
            "own-stickers-order-empty": .ownStickers(OwnStickers(order: [])),
            "own-net-story": .ownNetStory(OwnNetStory(bridge: bea, author: "x:22232425:whatsapp:AbC", network: "whatsapp", chat: "x:22232425:QrS", event: "$event1",
                                                      at: at, story: text, viewed: true)),
            "own-net-story-plain": .ownNetStory(OwnNetStory(bridge: bea, author: "x:22232425:whatsapp:AbC", network: "whatsapp", chat: "x:22232425:QrS",
                                                            event: "$event2", at: at, story: photo)),
        ]
        var seen = 0
        for c in v.list("payloads") {
            let name = c.str("name")
            guard let payload = expected[name] else { return XCTFail("unbekannt: \(name)") }
            seen += 1
            XCTAssertEqual(try Payload.device(payload).encode().hex, c.str("hex"), name)
            XCTAssertEqual(try Payload.decode(hex(c.str("hex"))), .device(payload), name)
        }
        XCTAssertEqual(seen, expected.count)
        // Ohne Reihenfolge (nil) und mit leerer sind verschieden.
        guard case .device(.ownStickers(let empty)) = try Payload.decode(hex(v.list("payloads").first { $0.str("name") == "own-stickers-order-empty" }!.str("hex"))) else {
            return XCTFail("own-stickers")
        }
        XCTAssertEqual(empty.order, [])
    }

    func testGapMessagesMatchApp() throws {
        let v = try vectors
        let at = v.int("at")
        let account = try KeyPair.fromPrivate(fill(32, 0x11)).publicKey.hex
        let bea = v.str("bea")
        let gid = "0b8a9c1e-1111-4222-8333-944445555666"
        let gap = Dictionary(uniqueKeysWithValues: v.list("gap").map { ($0.str("name"), $0.str("hex")) })

        // Regeln: Prüfsummen und Zustand wie die App.
        let ownState = GapRules.state(outgoing: true, kind: 0, deleted: false, editedAt: at, read: true, played: false, viewOnce: false, viewedAt: 0, status: 3)
        XCTAssertEqual(ownState, v.int("ownState"))
        let entries = [GapEntry(id: "m-1", chat: gid, sentAt: at, state: 2), GapEntry(id: "m-2", chat: bea, sentAt: at - GapRules.dayMs, state: ownState)]
        let summary = GapRules.summarize(entries, window: GapRules.window(now: at, text: false))
        XCTAssertEqual(summary.days.map(\.hash.hex).joined(separator: ","), v.str("dayHash"))
        XCTAssertEqual(summary.from, v.int("summaryFrom"))

        var s = GapMessage(t: GapProtocol.summary, round: -5)
        s.from = summary.from
        s.to = at + GapRules.dayMs
        s.text = true
        s.chats = summary.chats
        s.days = summary.days
        s.state = GapRules.clockDigest(["profile": 5, "setting:readReceipts": 7])

        var diff = GapMessage(t: GapProtocol.diff, round: 42)
        diff.chats = [gid, bea]
        diff.days = [GapDay(chat: 0, day: 20737, count: 1), GapDay(chat: 1, day: 20736, count: 0)]
        diff.entries = [GapWireEntry(chat: 0, id: "m-1", sentAt: at, state: 2)]
        diff.more = true

        var want = GapMessage(t: GapProtocol.want, round: 42)
        want.ids = ["m-1"]
        want.stateIds = ["m-2", "m-3"]

        var full = GapItem(id: "m-1", chat: gid, sender: bea, outgoing: false, kind: 1, timestamp: at + 5, sentAt: at)
        full.text = "Hallo @Bea"
        full.media = Data([5, 6])
        full.preview = true
        full.mediaWidth = 640
        full.mediaHeight = 480
        full.mediaDuration = 3
        full.waveform = Data([1, 9])
        full.played = true
        full.file = FileOffer(fileId: fill(16, 1), name: "a.mp4", mime: "video/mp4", size: 1000, chunkSize: 512, key: fill(32, 2), hashes: fill(64, 3),
                              width: 10, height: 20, durationMs: 30)
        full.replyTo = "m-0"
        full.status = 2
        full.read = false
        full.forwarded = true
        full.linkUrl = "https://example.org"
        full.linkTitle = "T"
        full.linkDescription = "D"
        full.linkImage = Data([7])
        full.latitude = 52.5
        full.longitude = 13.25
        full.accuracy = 4.5
        full.liveUntil = at + 100
        full.locationUpdatedAt = at + 50
        full.expiresAt = at + 1000
        full.editedAt = at + 7
        full.storyId = "s-1"
        full.albumId = "al-1"
        full.albumIndex = 2
        full.viewOnce = true
        full.viewedAt = at + 9
        full.radio = true
        full.requestState = 1
        full.requestUntil = at + 77
        full.liveDevice = bea
        full.poll = GapPoll(options: "[\"A\",\"B\"]", multiple: true, endsAt: at + 3, closedAt: at + 4, votes: [GapVote(voter: bea, choices: "[0]", at: at + 2)])
        full.reactions = [GapReaction(reactor: bea, emoji: "👍", at: at + 1)]
        full.receipts = [GapReceipt(recipient: bea, sent: at, delivered: at + 1, read: at + 2, opened: at + 3)]
        full.mentions = [Mention(id: bea, start: 6, length: 4)]
        full.sticker = "{\"id\":\"x\"}"
        full.thread = "m-root"
        full.replyFallback = true
        var state = GapItem(id: "m-2", chat: bea, sender: account, outgoing: true, kind: 0, timestamp: at, sentAt: at)
        state.full = false
        state.status = 3
        var items = GapMessage(t: GapProtocol.items, round: 42)
        items.items = [full, state]

        var clocks = GapMessage(t: GapProtocol.clocks, round: 42)
        clocks.clocks = [GapClock(item: "profile", at: 5), GapClock(item: "setting:readReceipts", at: 7)]
        clocks.after = "chat:a"
        clocks.upTo = "setting:z"
        clocks.reply = true

        var events = GapMessage(t: GapProtocol.events, round: 42)
        events.events = [Data([1, 2]), Data()]

        let expected: [String: GapMessage] = ["summary": s, "diff": diff, "want": want, "items": items, "clocks": clocks, "events": events,
                                              "busy": GapMessage(t: GapProtocol.busy)]
        XCTAssertEqual(Set(gap.keys), Set(expected.keys))
        for (name, m) in expected {
            XCTAssertEqual(GapProtocol.encode(m).hex, gap[name], name)
            XCTAssertEqual(GapProtocol.decode(hex(gap[name]!)), m, name)
        }
    }
}
