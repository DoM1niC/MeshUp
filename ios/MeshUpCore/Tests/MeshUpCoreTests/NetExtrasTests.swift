import Foundation
import XCTest
@testable import MeshUpCore

/// Verbundene Netze, Teil 2: Regeln (NetReceipts, NetStories, NetSearch, NetCommunity der App) und die Abläufe durch den echten
/// Kern – ein Kern als Telefon, ein zweiter spielt die Bridge.
final class NetExtrasTests: XCTestCase {
    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private static let owner = "@a_00000000:bridge.meshup.invalid"
    private static let anna = "@whatsapp_4917012345:bridge.meshup.invalid"
    private static let ben = "@whatsapp_4917099999:bridge.meshup.invalid"

    // ---------------------------------------------------------------- Regeln

    func testReceiptRules() {
        // Kannte die App keine Mitglieder: alle von Anfang an; danach zählen Neue erst ab der Marke.
        XCTAssertEqual(NetReceiptRules.joinedAt(previous: [:], members: ["a", "b"], mark: 50), ["a": 0, "b": 0])
        XCTAssertEqual(NetReceiptRules.joinedAt(previous: ["a": 0], members: ["a", "c"], mark: 50), ["a": 0, "c": 50])
        XCTAssertTrue(NetReceiptRules.advances(current: nil, time: 1))
        XCTAssertFalse(NetReceiptRules.advances(current: 5, time: 5))
        XCTAssertEqual(NetReceiptRules.timeOf(0, now: 100), 100)
        XCTAssertEqual(NetReceiptRules.timeOf(40, now: 100), 40)
        XCTAssertEqual(NetReceiptRules.timeOf(400, now: 100), 100)

        // a hat bis 30 gelesen, b bis 20, c kam erst bei 25 dazu.
        let joins: [String: Int64] = ["a": 0, "b": 0, "c": 25]
        let marks: [String: Int64] = ["a": 30, "b": 20]
        XCTAssertTrue(NetReceiptRules.readByAll(10, joins: joins, marks: marks))
        XCTAssertTrue(NetReceiptRules.readByAll(20, joins: joins, marks: marks))
        XCTAssertFalse(NetReceiptRules.readByAll(30, joins: joins, marks: marks))
        XCTAssertEqual(NetReceiptRules.newestReadByAll([30, 10, 20, 20]) { NetReceiptRules.readByAll($0, joins: joins, marks: marks) }, 20)
        XCTAssertNil(NetReceiptRules.newestReadByAll([30]) { NetReceiptRules.readByAll($0, joins: joins, marks: marks) })
        XCTAssertNil(NetReceiptRules.newestReadByAll([]) { _ in true })

        let logins = [NetLogin(bridge: "b", login: "4917055555", network: "WhatsApp", phone: "+49 170 55555", state: "CONNECTED", updatedAt: 1),
                      NetLogin(bridge: "b", login: "lid-1", network: "whatsapp", state: "CONNECTED", updatedAt: 1)]
        XCTAssertEqual(NetReceiptRules.ownLoginGhosts(logins).map(\.ghostId),
                       ["@whatsapp_4917055555:bridge.meshup.invalid", "@whatsapp_lid-1:bridge.meshup.invalid"])
        XCTAssertEqual(NetReceiptRules.ownPhoneIdentifiers(logins), ["tel:+4917055555"])
    }

    func testStoryRules() {
        XCTAssertEqual(NetStoryRules.storyId(bridge: "abc", eventId: "$ev1"), "n0214a769eedcdb35418f074525c53ad")
        XCTAssertTrue(StoryRules.isValidId(NetStoryRules.storyId(bridge: "abc", eventId: "$ev1")))
        XCTAssertEqual(NetStoryRules.expiresAt(1_000, now: 5_000), 1_000 + StoryRules.ttlMs)
        XCTAssertEqual(NetStoryRules.expiresAt(9_000, now: 5_000), 5_000 + StoryRules.ttlMs)
        XCTAssertEqual(NetStoryRules.background(0), StoryRules.backgrounds[0])
        // Jede Farbe des Netzes, immer deckend (0x123456 → 0xFF123456 als Int32).
        XCTAssertEqual(NetStoryRules.background(0x123456), Int(Int32(bitPattern: 0xFF12_3456)))
        XCTAssertEqual(NetStoryRules.font(2), 2)
        XCTAssertEqual(NetStoryRules.font(7), 0)
    }

    func testSearchAndIdRules() {
        XCTAssertNil(NetSearchRules.clean(" a "))
        XCTAssertEqual(NetSearchRules.clean("  ev  "), "ev")
        XCTAssertEqual(NetSearchRules.line(["tel:+49170"]), "+49170")
        XCTAssertEqual(NetSearchRules.line(["matrix:u/eva:matrix.org"]), "@eva:matrix.org")
        XCTAssertEqual(NetSearchRules.line(["telegram:eva"]), "eva")
        XCTAssertNil(NetSearchRules.line([]))
        XCTAssertTrue(NetIds.isGhostId(Self.anna))
        XCTAssertFalse(NetIds.isGhostId("@whatsapp_:bridge.meshup.invalid"))
        XCTAssertEqual(NetIds.networkOf(Self.anna), "whatsapp")
        XCTAssertTrue(NetIds.inNetwork(Self.anna, "whatsapp"))
        XCTAssertFalse(NetIds.inNetwork(Self.anna, "matrix"))
        XCTAssertEqual(NetIds.ghostIdOf("x:abcdef12:whatsapp:4917012345"), Self.anna)
        XCTAssertNil(NetIds.ghostIdOf("x:abcdef12:dm"))

        let list: [Any] = [
            ["ghostId": Self.anna, "name": "Anna", "identifiers": ["tel:+4917012345"], "favorite": true],
            ["ghostId": Self.anna, "name": "Doppelt"],
            ["ghostId": "@matrix_eva:bridge.meshup.invalid", "name": "Eva"],
            ["ghostId": Self.ben, "identifiers": ["tel:+4917099999"], "remoteId": "lid-9", "chatId": "!dm9:bridge.meshup.invalid"],
            ["ghostId": "kaputt", "name": "X"],
        ]
        let people = NetSearchRules.parse(list, bridge: "abcdef1234", network: "whatsapp")
        XCTAssertEqual(people.map(\.name), ["Anna", "+4917099999"])
        XCTAssertEqual(people[0].id, "x:abcdef12:whatsapp:4917012345")
        XCTAssertTrue(people[0].favorite)
        XCTAssertEqual(people[1].chatId, "x:abcdef12:dm9")
        XCTAssertEqual(NetSearchRules.identifier(people[0]), "+4917012345")
        var noPhone = people[1]
        noPhone.identifiers = []
        XCTAssertEqual(NetSearchRules.identifier(noPhone), "lid-9")
    }

    func testCommunityRules() {
        let groups = NetCommunityRules.parseGroups(["groups": [
            ["id": "g1", "chatId": "!g1:bridge.meshup.invalid", "name": " Eins ", "joined": true],
            ["id": "g2", "name": "Zwei", "defaultSub": true, "avatar": "mxc://x/y"],
            ["id": "g2", "name": "Doppelt"],
            ["name": "ohne ID"],
        ]], bridge: "abcdef1234")
        XCTAssertEqual(groups.map(\.id), ["g1", "g2"])
        XCTAssertEqual(groups[0].chat, "x:abcdef12:g1")
        XCTAssertEqual(groups[0].name, "Eins")
        XCTAssertEqual(groups[1].avatar, "mxc://x/y")
        XCTAssertTrue(groups[1].defaultSub)

        XCTAssertFalse(NetCommunityRules.canJoin(features: ["community.v1"], networkCaps: #"{"community":true}"#))
        XCTAssertTrue(NetCommunityRules.canJoin(features: ["community.v1"], networkCaps: #"{"community":true,"communityCmds":["community_join"]}"#))
        XCTAssertFalse(NetCommunityRules.canJoin(features: [], networkCaps: #"{"community":true,"communityCmds":["community_join"]}"#))

        var space = NetChatInfo(id: "x:b:s", bridge: "b", remoteId: "!s", network: "whatsapp", kind: "space", title: "Verein", createdAt: 1)
        space.topic = "Alles zum Verein"
        var ann = NetChatInfo(id: "x:b:a", bridge: "b", remoteId: "!a", network: "whatsapp", kind: "group", title: "Verein", createdAt: 1)
        ann.parent = space.id
        ann.caps = #"{"id":"com.beeper.room_features+cag"}"#
        var g1 = NetChatInfo(id: "x:b:g1", bridge: "b", remoteId: "!g1", network: "whatsapp", kind: "group", title: "Jugend", createdAt: 1)
        g1.parent = space.id
        var g2 = g1
        g2.id = "x:b:g2"
        g2.title = "Vorstand"
        let other = NetChatInfo(id: "x:b:o", bridge: "b", remoteId: "!o", network: "whatsapp", kind: "space", title: "Andere", createdAt: 1)
        XCTAssertTrue(NetCommunityRules.isAnnouncement(ann))
        XCTAssertFalse(NetCommunityRules.isAnnouncement(g1))
        let blocks = NetCommunityRules.overview([space, ann, g1, g2, other], activity: ["x:b:g1": 10, "x:b:g2": 30])
        XCTAssertEqual(blocks.map(\.id), ["x:b:s", "x:b:o"])
        XCTAssertEqual(blocks[0].announcements?.id, ann.id)
        XCTAssertEqual(blocks[0].groups.map(\.id), ["x:b:g2", "x:b:g1"])
        XCTAssertEqual(blocks[0].lastActivity, 30)
        XCTAssertTrue(blocks[1].groups.isEmpty)
    }

    // ---------------------------------------------------------------- Abläufe

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.setProfileName(name)
        return Peer(keys: keys, core: core)
    }

    @discardableResult
    private func deliver(_ from: Peer, _ to: Peer, open: Bool = true) async throws -> [Payload] {
        var out = [Payload]()
        for e in from.core.store.mailboxCandidates(recipient: to.key, now: Store.now()) {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            out.append(try Payload.decode(opened.payload))
            if open {
                let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
                try await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            }
            from.core.store.deleteEnvelope(e.id)
        }
        return out
    }

    private func bridgeSends(_ bridge: Peer, _ phone: Peer, _ payloads: [NetPayload]) async throws {
        for p in payloads { _ = try await bridge.core.seal(.net(p), to: phone.key, messageId: nil) }
        try await deliver(bridge, phone)
    }

    /// Telefon mit gekoppelter Bridge (WhatsApp-Konto, Features [features]).
    private func paired(features: [String] = [], caps: String? = nil) async throws -> (phone: Peer, bridge: Peer) {
        let phone = try await peer("Dominic"), bridge = try await peer("Bridge")
        func b64(_ d: Data) -> String {
            d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        }
        let link = "meshup://bridge?k=\(b64(bridge.keys.publicKey))&s=\(b64(Crypto.randomBytes(16)))&n=Bridge&v=1"
        _ = await phone.core.pairBridge(link)
        try await deliver(phone, bridge, open: false)
        var hello = NetHello()
        hello.owner = Self.owner
        hello.features = features
        hello.networks = [NetNetwork(id: "whatsapp", displayName: "WhatsApp", caps: caps)]
        try await bridgeSends(bridge, phone, [.hello(hello)])
        return (phone, bridge)
    }

    /// Befehle des Telefons an die Bridge.
    private func commands(_ payloads: [Payload]) -> [(id: String, cmd: String, args: [String: Any])] {
        payloads.compactMap {
            guard case .net(.command(let id, let cmd, let args)) = $0 else { return nil }
            let o = args.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] } ?? [:]
            return (id, cmd, o)
        }
    }

    /// Die Bridge beantwortet den nächsten Befehl [cmd] des Telefons mit [data] (JSON).
    private func answer(_ bridge: Peer, _ phone: Peer, cmd: String, data: String?, ok: Bool = true, error: NetError? = nil) async throws -> [String: Any] {
        for _ in 0..<200 {
            if let c = commands(try await deliver(phone, bridge, open: false)).first(where: { $0.cmd == cmd }) {
                try await bridgeSends(bridge, phone, [.result(NetResult(id: c.id, ok: ok, error: error, data: data))])
                return c.args
            }
            try await Task.sleep(nanoseconds: 10_000_000)
        }
        XCTFail("Kein Befehl \(cmd)")
        return [:]
    }

    func testGroupReadByAll() async throws {
        let (phone, bridge) = try await paired()
        var group = NetChat(chatId: "!grp:bridge.meshup.invalid", network: "whatsapp", kind: "group")
        group.name = "Familie"
        group.members = [NetMember(id: Self.owner), NetMember(id: Self.anna, name: "Anna"), NetMember(id: Self.ben, name: "Ben")]
        try await bridgeSends(bridge, phone, [.chat(group)])
        let chat = NetIds.chat(bridge.key, group.chatId)

        func ownMessage(_ text: String, event: String) async throws -> String {
            let id = try await phone.core.sendText(text, to: chat)
            try await deliver(phone, bridge, open: false)
            try await bridgeSends(bridge, phone, [.ack(NetAck(chatId: group.chatId, ok: true, txn: id, eventId: event))])
            return id
        }
        let first = try await ownMessage("Eins", event: "$m1")
        try await Task.sleep(nanoseconds: 5_000_000)
        let second = try await ownMessage("Zwei", event: "$m2")
        XCTAssertEqual(phone.core.store.message(first, chat: chat)?.status, .sent)

        // Anna hat alles gelesen – Ben noch nicht: nichts blau.
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: group.chatId, reader: Self.anna, upTo: "$m2"))])
        XCTAssertEqual(phone.core.store.message(first, chat: chat)?.status, .sent)
        XCTAssertEqual(phone.core.store.netReadMarks(chat: chat).map(\.member), [NetIds.ghost(bridge.key, "whatsapp", Self.anna)])
        // Ben bis zur ersten: die erste blau, die zweite nicht.
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: group.chatId, reader: Self.ben, upTo: "$m1"))])
        XCTAssertEqual(phone.core.store.message(first, chat: chat)?.status, .read)
        XCTAssertEqual(phone.core.store.message(second, chat: chat)?.status, .sent)
        // Ben bis zur zweiten: alles blau.
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: group.chatId, reader: Self.ben, upTo: "$m2"))])
        XCTAssertEqual(phone.core.store.message(second, chat: chat)?.status, .read)

        // Neues Mitglied zählt erst für spätere Nachrichten.
        group.members.append(NetMember(id: "@whatsapp_4917033333:bridge.meshup.invalid", name: "Cara"))
        try await bridgeSends(bridge, phone, [.chat(group)])
        try await Task.sleep(nanoseconds: 5_000_000)
        let third = try await ownMessage("Drei", event: "$m3")
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: group.chatId, reader: Self.anna, upTo: "$m3")),
                                              .receipt(NetReceipt(chatId: group.chatId, reader: Self.ben, upTo: "$m3"))])
        XCTAssertEqual(phone.core.store.message(third, chat: chat)?.status, .sent)
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: group.chatId, reader: "@whatsapp_4917033333:bridge.meshup.invalid", upTo: "$m3"))])
        XCTAssertEqual(phone.core.store.message(third, chat: chat)?.status, .read)
    }

    func testNetStories() async throws {
        let (phone, bridge) = try await paired(features: ["status.v1"])
        var statusChat = NetChat(chatId: "!status:bridge.meshup.invalid", network: "whatsapp", kind: "status")
        statusChat.name = "WhatsApp Status Broadcast"
        var ghost = NetGhost(ghostId: Self.anna, network: "whatsapp")
        ghost.name = "Anna"
        var dm = NetChat(chatId: "!dm:bridge.meshup.invalid", network: "whatsapp", kind: "dm")
        dm.dmWith = Self.anna
        let at = Store.now() - 3_600_000
        var story = StoryPayload(id: "w1", sentAt: at, kind: StoryKind.text, text: "Sonne!", expiresInMs: StoryRules.ttlMs)
        story.background = 0x336699
        story.font = 1
        var ev = NetEvent(chatId: statusChat.chatId, eventId: "$s1", sender: Self.anna, at: at)
        ev.inner = try Payload.status(.story(story)).encode()
        try await bridgeSends(bridge, phone, [.chat(statusChat), .ghost(ghost), .chat(dm), .event(ev)])

        let author = NetIds.ghost(bridge.key, "whatsapp", Self.anna)
        let id = NetStoryRules.storyId(bridge: bridge.key, eventId: "$s1")
        let stories = await phone.core.stories()
        XCTAssertEqual(stories.map(\.id), [id])
        XCTAssertEqual(stories.first?.author, author)
        XCTAssertEqual(stories.first?.text, "Sonne!")
        XCTAssertEqual(stories.first?.background, Int(Int32(bitPattern: 0xFF33_6699)))
        XCTAssertEqual(stories.first?.expiresAt, at + StoryRules.ttlMs)
        let names = await phone.core.netGhostNames([author])
        XCTAssertEqual(names, [author: "Anna"])
        // Der Status-Chat steht nicht in der Chatliste.
        let chats = await phone.core.chats()
        XCTAssertFalse(chats.contains { $0.id == NetIds.chat(bridge.key, statusChat.chatId) })

        // Ansehen → NetRead genau dieses Status im Status-Chat; kein Like.
        await phone.core.markStoryViewed(id)
        let reads = try await deliver(phone, bridge, open: false)
        XCTAssertTrue(reads.contains { if case .net(.read(let r)) = $0 { return r.chatId == statusChat.chatId && r.eventId == "$s1" } else { return false } })
        await phone.core.setStoryLiked(id, true)
        let liked = await phone.core.storyLiked(id)
        XCTAssertFalse(liked)

        // Antwort → Nachricht in den Einzelchat, im Netz als Antwort auf das Ereignis des Status.
        _ = try await phone.core.replyToStory(id, text: "Schön!")
        let out = try await deliver(phone, bridge, open: false)
        let send = out.compactMap { if case .net(.send(let s)) = $0 { return s } else { return nil } }.first
        XCTAssertEqual(send?.chatId, dm.chatId)
        guard case .message(let m)? = try send.map({ try Payload.decode($0.inner) }) else { return XCTFail("Antwort") }
        XCTAssertEqual(m.replyTo, "$s1")
        XCTAssertEqual(phone.core.store.messages(chat: NetIds.chat(bridge.key, dm.chatId)).last?.storyId, id)

        // Im Netz gelöscht → weg.
        var del = NetEvent(chatId: statusChat.chatId, eventId: "$d1", sender: Self.anna, at: Store.now())
        del.inner = try Payload.delete(ids: ["$s1"]).encode()
        try await bridgeSends(bridge, phone, [.event(del)])
        let after = await phone.core.stories()
        XCTAssertTrue(after.isEmpty)

        // Eigener, am Handy gepostet (fromMe ohne txn) → eigener Status; „Gesehen von“ aus dem Netz; Löschen auch im Netz.
        var own = NetEvent(chatId: statusChat.chatId, eventId: "$s2", sender: Self.owner, at: Store.now())
        own.fromMe = true
        own.inner = try Payload.status(.story(StoryPayload(id: "w2", sentAt: own.at, kind: StoryKind.text, text: "Von mir", expiresInMs: StoryRules.ttlMs))).encode()
        try await bridgeSends(bridge, phone, [.event(own)])
        let ownId = NetStoryRules.storyId(bridge: bridge.key, eventId: "$s2")
        XCTAssertEqual(phone.core.store.story(ownId)?.author, phone.key)
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: statusChat.chatId, reader: Self.anna, upTo: "$s2"))])
        let viewers = await phone.core.storyViewers(ownId)
        XCTAssertEqual(viewers.map(\.viewer), [author])
        await phone.core.deleteStory(ownId)
        XCTAssertNil(phone.core.store.story(ownId))
        let deletes = try await deliver(phone, bridge, open: false).compactMap { p -> NetSend? in if case .net(.send(let s)) = p { return s } else { return nil } }
        XCTAssertEqual(deletes.first?.chatId, statusChat.chatId)
        XCTAssertEqual(try deletes.first.map { try Payload.decode($0.inner) }, .delete(ids: ["$s2"]))
    }

    func testOwnStoryAlsoToNet() async throws {
        let (phone, bridge) = try await paired(features: ["status.v1"], caps: #"{"statusSend":true}"#)
        // Ohne Login im Netz: kein Ziel.
        var targets = await phone.core.netStatusTargets()
        XCTAssertTrue(targets.isEmpty)
        var state = NetState(login: "4917055555", network: "whatsapp", state: "CONNECTED")
        state.phone = "+49 170 55555"
        try await bridgeSends(bridge, phone, [.state(state)])
        targets = await phone.core.netStatusTargets()
        XCTAssertEqual(targets, [NetStatusTarget(bridge: bridge.key, network: "whatsapp", name: "WhatsApp", logins: ["4917055555"])])

        // Posten: Status-Chat bei der Bridge anlegen lassen, dann NetSend mit der Status-ID als Kennung (ohne Linkvorschau-Feature
        // ohne Link).
        let id = try await phone.core.postStory(.text("Hallo https://example.org", background: StoryRules.backgrounds[2]))
        _ = try await deliver(phone, bridge, open: false)
        async let posted = phone.core.postNetStory(id)
        let args = try await answer(bridge, phone, cmd: "status_chat", data: #"{"chatId":"!st:bridge.meshup.invalid","login":"4917055555"}"#)
        let ok = await posted
        XCTAssertTrue(ok)
        XCTAssertEqual(args["network"] as? String, "whatsapp")
        XCTAssertEqual(args["login"] as? String, "4917055555")
        let sends = try await deliver(phone, bridge, open: false).compactMap { p -> NetSend? in if case .net(.send(let s)) = p { return s } else { return nil } }
        XCTAssertEqual(sends.count, 1)
        XCTAssertEqual(sends.first?.chatId, "!st:bridge.meshup.invalid")
        XCTAssertEqual(sends.first?.txn, id)
        guard case .status(.story(let p))? = try sends.first.map({ try Payload.decode($0.inner) }) else { return XCTFail("Status") }
        XCTAssertEqual(p.text, "Hallo https://example.org")
        XCTAssertEqual(p.background, StoryRules.backgrounds[2])
        XCTAssertNil(p.link)
        let statusChat = NetIds.chat(bridge.key, "!st:bridge.meshup.invalid")
        XCTAssertEqual(phone.core.store.netChat(statusChat)?.kind, "status")
        XCTAssertEqual(phone.core.store.netChat(statusChat)?.login, "4917055555")

        // Bestätigt → verknüpft; Echo legt nichts an; Aufruf im Netz → „Gesehen von“.
        try await bridgeSends(bridge, phone, [.ack(NetAck(chatId: "!st:bridge.meshup.invalid", ok: true, txn: id, eventId: "$e1"))])
        XCTAssertEqual(phone.core.store.netStorySends(story: id).first?.eventId, "$e1")
        let networks = await phone.core.netStorySendNetworks()
        XCTAssertEqual(networks, [id: ["WhatsApp"]])
        var echo = NetEvent(chatId: "!st:bridge.meshup.invalid", eventId: "$e1", sender: Self.owner, at: Store.now())
        echo.fromMe = true
        echo.txn = id
        echo.inner = try Payload.status(.story(p)).encode()
        try await bridgeSends(bridge, phone, [.event(echo), .receipt(NetReceipt(chatId: "!st:bridge.meshup.invalid", reader: Self.anna, upTo: "$e1"))])
        let all = await phone.core.stories()
        XCTAssertEqual(all.map(\.id), [id])
        let viewers = await phone.core.storyViewers(id)
        XCTAssertEqual(viewers.map(\.viewer), [NetIds.ghost(bridge.key, "whatsapp", Self.anna)])

        // Löschen: in MeshUp weg und im Netz gelöscht; lehnt die Bridge das ab, ein Hinweis.
        await phone.core.deleteStory(id)
        XCTAssertNil(phone.core.store.story(id))
        let deletes = try await deliver(phone, bridge, open: false).compactMap { p -> NetSend? in if case .net(.send(let s)) = p { return s } else { return nil } }
        XCTAssertEqual(deletes.count, 1)
        XCTAssertEqual(try deletes.first.map { try Payload.decode($0.inner) }, .delete(ids: ["$e1"]))
        try await bridgeSends(bridge, phone, [.ack(NetAck(chatId: "!st:bridge.meshup.invalid", ok: false, txn: deletes.first?.txn,
                                                          error: NetError(code: "not_found")))])
        var problems = await phone.core.takeNetStatusProblems()
        XCTAssertEqual(problems.map(\.delete), [true])
        XCTAssertEqual(problems.first?.target, "WhatsApp")

        // Abgelehnt → bleibt nur in MeshUp, mit Hinweis; der Status-Chat ist jetzt bekannt (kein status_chat mehr).
        let second = try await phone.core.postStory(.text("Zweiter", background: StoryRules.backgrounds[0]))
        _ = try await deliver(phone, bridge, open: false)
        let ok2 = await phone.core.postNetStory(second)
        XCTAssertTrue(ok2)
        let out2 = try await deliver(phone, bridge, open: false)
        XCTAssertTrue(commands(out2).isEmpty)
        try await bridgeSends(bridge, phone, [.ack(NetAck(chatId: "!st:bridge.meshup.invalid", ok: false, txn: second, error: NetError(code: "rate_limited")))])
        XCTAssertTrue(phone.core.store.netStorySends(story: second).isEmpty)
        XCTAssertNotNil(phone.core.store.story(second))
        problems = await phone.core.takeNetStatusProblems()
        XCTAssertEqual(problems.map(\.delete), [false])
        XCTAssertEqual(problems.first?.error?.code, "rate_limited")
        let none = await phone.core.takeNetStatusProblems()
        XCTAssertTrue(none.isEmpty)
    }

    func testStatusSendRules() {
        XCTAssertTrue(NetStoryRules.canSend(paired: true, features: ["status.v1"], networkCaps: #"{"statusSend":true}"#, loginStates: ["CONNECTED"]))
        XCTAssertFalse(NetStoryRules.canSend(paired: true, features: ["status.v1"], networkCaps: nil, loginStates: ["CONNECTED"]))
        XCTAssertFalse(NetStoryRules.canSend(paired: true, features: [], networkCaps: #"{"statusSend":true}"#, loginStates: ["CONNECTED"]))
        XCTAssertFalse(NetStoryRules.canSend(paired: false, features: ["status.v1"], networkCaps: #"{"statusSend":true}"#, loginStates: ["CONNECTED"]))
        XCTAssertFalse(NetStoryRules.canSend(paired: true, features: ["status.v1"], networkCaps: #"{"statusSend":true}"#,
                                             loginStates: ["LOGGED_OUT", "BAD_CREDENTIALS"]))
        XCTAssertEqual(NetStoryRules.statusTxn("s1", suffix: nil), "s1")
        XCTAssertEqual(NetStoryRules.statusTxn("s1", suffix: "4917055555"), "s1~4917055555")
        XCTAssertEqual(NetStoryRules.storyOfTxn("s1~4917055555"), "s1")
        XCTAssertEqual(NetStoryRules.storyOfTxn("s1"), "s1")
        let a = NetChatInfo(id: "x:b:a", bridge: "b", remoteId: "!a", network: "whatsapp", kind: "status", title: "S", createdAt: 1)
        var b = a
        b.id = "x:b:b"
        b.login = "2"
        XCTAssertEqual(NetStoryRules.statusChatFor([a, b], login: "2", loginCount: 2)?.id, "x:b:b")
        XCTAssertNil(NetStoryRules.statusChatFor([a, b], login: "3", loginCount: 2))
        XCTAssertEqual(NetStoryRules.statusChatFor([a], login: "3", loginCount: 1)?.id, "x:b:a")
    }

    func testFileOfferWithoutHashesAndMediaProblems() async throws {
        let (phone, bridge) = try await paired()
        var dm = NetChat(chatId: "!dm:bridge.meshup.invalid", network: "whatsapp", kind: "dm")
        dm.dmWith = Self.anna
        let fileId = Crypto.randomBytes(16)
        let offer = FileOffer(fileId: fileId, name: "Video.mp4", mime: "video/mp4", size: 300_000, chunkSize: 65_536, key: Crypto.randomBytes(32), hashes: Data())
        var message = MessagePayload(id: "$f1", sentAt: Store.now(), text: nil)
        message.file = offer
        var ev = NetEvent(chatId: dm.chatId, eventId: "$f1", sender: Self.anna, at: Store.now())
        ev.inner = try Payload.message(message).encode()
        try await bridgeSends(bridge, phone, [.chat(dm), .event(ev)])
        let chat = NetIds.chat(bridge.key, dm.chatId)
        // Angebot ohne Prüfsummen übernommen (kein Hinweistext mehr), geladen wird von der Bridge.
        XCTAssertEqual(phone.core.store.message("$f1", chat: chat)?.media?.file?.fileId, fileId.hex)
        XCTAssertNotNil(phone.core.store.file(fileId.hex))
        let sources = await phone.core.fileSources()
        XCTAssertTrue(sources.contains(bridge.key))

        // Das Gateway meldet: nicht mehr auf dem Server → Hinweis; nachfordern beim Handy.
        try await bridgeSends(bridge, phone, [.result(NetResult(id: "file:\(fileId.hex)", ok: false, error: NetError(code: "media_expired")))])
        let problems = await phone.core.netMediaProblems()
        XCTAssertEqual(problems[fileId.hex]?.code, "media_expired")
        async let request = phone.core.requestNetMedia(fileId: fileId.hex)
        let args = try await answer(bridge, phone, cmd: "media_request", data: "{}")
        XCTAssertEqual(args["fileId"] as? String, fileId.hex)
        let error = await request
        XCTAssertNil(error)
        let solved = await phone.core.netMediaProblems()
        XCTAssertNil(solved[fileId.hex])
    }

    /// Vergessenes Angebot (Networks.restoreMedia der App): „media_restore“ mit Datei-ID, Schlüssel, Chat und Nachricht;
    /// „restored“ lädt weiter, „no_such_event“ wird zum Hinweis statt für immer 0 %.
    func testForgottenNetMediaIsRestored() async throws {
        let (phone, bridge) = try await paired(features: [Messenger.netMediaLocate])
        var dm = NetChat(chatId: "!dm:bridge.meshup.invalid", network: "whatsapp", kind: "dm")
        dm.dmWith = Self.anna
        var offers = [FileOffer]()
        for event in ["$old1", "$old2"] {
            let offer = FileOffer(fileId: Crypto.randomBytes(16), name: "Foto.jpg", mime: "image/jpeg", size: 200_000, chunkSize: 65_536,
                                  key: Crypto.randomBytes(32), hashes: Data())
            var message = MessagePayload(id: event, sentAt: Store.now(), text: nil)
            message.file = offer
            var ev = NetEvent(chatId: dm.chatId, eventId: event, sender: Self.anna, at: Store.now())
            ev.inner = try Payload.message(message).encode()
            try await bridgeSends(bridge, phone, [.chat(dm), .event(ev)])
            offers.append(offer)
        }
        let restored = offers[0].fileId.hex, gone = offers[1].fileId.hex
        for id in [restored, gone] { await phone.core.files.startDownload(id) }

        async let first: Void = phone.core.restoreNetMedia(restored)
        let args = try await answer(bridge, phone, cmd: "media_restore", data: #"{"state":"restored"}"#)
        await first
        XCTAssertEqual(args["fileId"] as? String, restored)
        XCTAssertEqual(args["chatId"] as? String, dm.chatId)
        XCTAssertEqual(args["eventId"] as? String, "$old1")
        XCTAssertEqual(args["key"] as? String, offers[0].key.hex)
        XCTAssertEqual((args["size"] as? NSNumber)?.int64Value, 200_000)
        XCTAssertEqual(args["mime"] as? String, "image/jpeg")
        let none = await phone.core.netMediaProblems()
        XCTAssertNil(none[restored])

        async let second: Void = phone.core.restoreNetMedia(gone)
        _ = try await answer(bridge, phone, cmd: "media_restore", data: nil, ok: false, error: NetError(code: "no_such_event"))
        await second
        let problems = await phone.core.netMediaProblems()
        XCTAssertEqual(problems[gone]?.code, "no_such_event")
    }

    func testNewChatContactsSearchAndCommunities() async throws {
        let (phone, bridge) = try await paired(features: ["search.v1", "community.v1"],
                                               caps: #"{"search":true,"community":true,"communityCmds":["community_join"]}"#)
        let options = await phone.core.netNewChatOptions(bridge: bridge.key, network: "whatsapp")
        XCTAssertTrue(options.contacts && options.search && options.possible)

        // Kontaktliste.
        async let contacts = phone.core.netContacts(bridge: bridge.key, network: "whatsapp")
        let cargs = try await answer(bridge, phone, cmd: "contacts", data: #"{"contacts":[{"ghostId":"\#(Self.ben)","name":"Ben"},{"ghostId":"\#(Self.anna)","name":"anna"}]}"#)
        XCTAssertEqual(cargs["network"] as? String, "whatsapp")
        let list = await contacts
        XCTAssertEqual(list.items.map(\.name), ["anna", "Ben"])
        // Zweites Mal aus dem Speicher (kein Befehl).
        let again = await phone.core.netContacts(bridge: bridge.key, network: "whatsapp")
        XCTAssertEqual(again.items.count, 2)

        // Suche.
        async let search = phone.core.searchNet(bridge: bridge.key, network: "whatsapp", query: " Ev ")
        let sargs = try await answer(bridge, phone, cmd: "search_users", data: #"{"results":[{"ghostId":"@whatsapp_eva:bridge.meshup.invalid","name":"Eva"}]}"#)
        XCTAssertEqual(sargs["query"] as? String, "Ev")
        let hits = await search
        XCTAssertEqual(hits.items.map(\.name), ["Eva"])

        // Chat beginnen → create_dm, der Chat steht gleich da.
        async let start = phone.core.startNetChat(with: list.items[0])
        let dargs = try await answer(bridge, phone, cmd: "create_dm", data: #"{"chatId":"!new:bridge.meshup.invalid","ghostId":"\#(Self.anna)"}"#)
        XCTAssertEqual(dargs["identifier"] as? String, Self.anna)
        let started = await start
        let newChat = NetIds.chat(bridge.key, "!new:bridge.meshup.invalid")
        XCTAssertEqual(started, .chat(newChat))
        XCTAssertEqual(phone.core.store.netChat(newChat)?.peer, NetIds.ghost(bridge.key, "whatsapp", Self.anna))
        // Unbekannte Nummer.
        async let unknown = phone.core.startNetChat(bridge: bridge.key, network: "whatsapp", identifier: "+49 1")
        _ = try await answer(bridge, phone, cmd: "create_dm", data: nil, ok: false, error: NetError(code: "bad_request"))
        let failed = await unknown
        XCTAssertEqual(failed, .failed(NetError(code: "bad_request")))

        // Community: Gruppen laut Bridge, Beitreten.
        var space = NetChat(chatId: "!space:bridge.meshup.invalid", network: "whatsapp", kind: "space")
        space.name = "Verein"
        try await bridgeSends(bridge, phone, [.chat(space)])
        let spaceId = NetIds.chat(bridge.key, space.chatId)
        let canJoin = await phone.core.netCanJoinCommunityGroups(space: spaceId)
        XCTAssertTrue(canJoin)
        async let groups = phone.core.netCommunityGroups(space: spaceId)
        let gargs = try await answer(bridge, phone, cmd: "community_groups", data: #"{"groups":[{"id":"g1","name":"Jugend"}]}"#)
        XCTAssertEqual(gargs["chatId"] as? String, space.chatId)
        let remote = await groups
        XCTAssertEqual(remote.items.map(\.name), ["Jugend"])
        async let join = phone.core.joinNetCommunityGroup(space: spaceId, group: "g1")
        let jargs = try await answer(bridge, phone, cmd: "community_join", data: #"{"chatId":"!g1:bridge.meshup.invalid"}"#)
        XCTAssertEqual(jargs["parent"] as? String, space.chatId)
        XCTAssertEqual(jargs["id"] as? String, "g1")
        let joined = await join
        XCTAssertEqual(joined, .chat(NetIds.chat(bridge.key, "!g1:bridge.meshup.invalid")))
    }
}
