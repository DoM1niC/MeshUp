import Foundation
import XCTest
@testable import MeshUpCore

/// Ein Telefon mit gekoppelter Bridge, die der Test spielt: ein Einzelchat (Anna) und eine Gruppe (Anna, Ben) in WhatsApp.
struct NetBench {
    static let owner = "@a_00000000:bridge.meshup.invalid"
    static let annaId = "@whatsapp_4917012345:bridge.meshup.invalid"
    static let benId = "@whatsapp_4917054321:bridge.meshup.invalid"

    let phone: SocialPeer, bridge: SocialPeer
    var dm: NetChat, group: NetChat
    var dmId: String { NetIds.chat(bridge.key, dm.chatId) }
    var groupId: String { NetIds.chat(bridge.key, group.chatId) }
    var store: Store { phone.core.store }

    static func make(features: [String] = [], caps: String = "{}") async throws -> NetBench {
        let phone = try await SocialPeer.make("Dominic"), bridge = try await SocialPeer.make("Bridge")
        func b64(_ d: Data) -> String {
            d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        }
        _ = await phone.core.pairBridge("meshup://bridge?k=\(b64(bridge.keys.publicKey))&s=\(b64(Crypto.randomBytes(16)))&n=Bridge&v=1")
        var hello = NetHello()
        hello.owner = owner
        hello.features = features
        hello.networks = [NetNetwork(id: "whatsapp", displayName: "WhatsApp", caps: caps)]
        var dm = NetChat(chatId: "!dm:bridge.meshup.invalid", network: "whatsapp", kind: "dm")
        dm.name = "Anna"
        dm.dmWith = annaId
        var group = NetChat(chatId: "!gr:bridge.meshup.invalid", network: "whatsapp", kind: "group")
        group.name = "Gruppe"
        group.members = [NetMember(id: owner), NetMember(id: annaId, name: "Anna"), NetMember(id: benId, name: "Ben")]
        let bench = NetBench(phone: phone, bridge: bridge, dm: dm, group: group)
        _ = try bench.sent()
        try await bench.send([.hello(hello), .chat(dm), .chat(group)])
        _ = try bench.sent()
        return bench
    }

    /// Was das Telefon an die Bridge schickte.
    func sent() throws -> [NetPayload] {
        var out = [NetPayload]()
        for e in phone.core.store.mailboxCandidates(recipient: bridge.key, now: Store.now()) {
            if case .net(let p) = try Payload.decode(try EnvelopeCrypto.open(bridge.keys, try Envelope.decode(e.data)).payload) { out.append(p) }
            phone.core.store.deleteEnvelope(e.id)
        }
        return out
    }

    func send(_ payloads: [NetPayload]) async throws {
        for p in payloads { _ = try await bridge.core.seal(.net(p), to: phone.key, messageId: nil) }
        for e in bridge.core.store.mailboxCandidates(recipient: phone.key, now: Store.now()) {
            let opened = try EnvelopeCrypto.open(phone.keys, try Envelope.decode(e.data))
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try await phone.core.envelopeOpened(sender: bridge.key, payload: opened.payload, arrival: arrival)
            bridge.core.store.deleteEnvelope(e.id)
        }
    }

    func event(_ chat: String, _ id: String, from: String = NetBench.annaId, at: Int64 = Store.now(), _ inner: Data) -> NetPayload {
        var ev = NetEvent(chatId: chat, eventId: id, sender: from, at: at)
        ev.inner = inner
        return .event(ev)
    }

    func text(_ chat: String, _ id: String, _ text: String) throws -> NetPayload {
        event(chat, id, try Payload.message(MessagePayload(id: id, sentAt: Store.now(), text: text)).encode())
    }

    /// Wartet auf den Befehl [cmd] und beantwortet ihn.
    func answer(_ cmd: String, ok: Bool, error: String = "not_allowed") async throws -> String? {
        var args: String??
        try await eventually("Befehl \(cmd)", timeout: 3) {
            for p in try sent() { if case .command(let id, cmd, let a) = p {
                args = a
                try await send([.result(NetResult(id: id, ok: ok, error: ok ? nil : NetError(code: error)))])
            } }
            return args != nil
        }
        return args ?? nil
    }
}

/// Zustand der Netz-Chats (Networks/Messenger+NetChatState.swift): Abgelehntes gilt auch hier nicht, Bearbeitungen in der richtigen
/// Reihenfolge, Archiv, Favorit und „ungelesen“, Pausen für Bilder.
final class NetChatStateTests: XCTestCase {
    private func ownMessage(_ b: NetBench, _ text: String, event: String) async throws -> String {
        let id = try await b.phone.core.sendText(text, to: b.dmId)
        _ = try b.sent()
        try await b.send([.ack(NetAck(chatId: b.dm.chatId, ok: true, txn: id, eventId: event))])
        return id
    }

    private func txn(_ payloads: [NetPayload]) -> String? {
        payloads.lazy.compactMap { if case .send(let s) = $0 { return s.txn } else { return nil } }.first
    }

    private func refuse(_ b: NetBench) async throws {
        let id = try XCTUnwrap(txn(try b.sent()))
        try await b.send([.ack(NetAck(chatId: b.dm.chatId, ok: false, txn: id, error: NetError(code: "too_old")))])
    }

    func testRefusedChangesAreTakenBack() async throws {
        let b = try await NetBench.make()
        let id = try await ownMessage(b, "Vorher", event: "$1")
        try await b.phone.core.edit(id, in: b.dmId, text: "Nachher")
        XCTAssertEqual(b.store.message(id, chat: b.dmId)?.text, "Nachher")
        try await refuse(b)
        let back = try XCTUnwrap(b.store.message(id, chat: b.dmId))
        XCTAssertEqual(back.text, "Vorher")
        XCTAssertFalse(back.edited)

        try await b.send([try b.text(b.dm.chatId, "$2", "Hallo")])
        let me = b.phone.key
        try await b.phone.core.react("👍", to: "$2", in: b.dmId)
        try await refuse(b)
        XCTAssertNil(b.store.message("$2", chat: b.dmId)?.reactions[me])
        try await b.phone.core.react("👍", to: "$2", in: b.dmId)
        _ = try b.sent()
        try await b.phone.core.react("❤️", to: "$2", in: b.dmId)
        try await refuse(b)
        XCTAssertEqual(b.store.message("$2", chat: b.dmId)?.reactions[me]?.emoji, "👍", "die vorige gilt wieder")
    }

    func testChangeBeforeTheAckFollowsLater() async throws {
        let b = try await NetBench.make()
        let id = try await b.phone.core.sendText("Eins", to: b.dmId)
        _ = try b.sent()
        try await b.phone.core.react("👍", to: id, in: b.dmId)
        XCTAssertNil(txn(try b.sent()), "die Bridge könnte sie noch nicht zuordnen")
        try await b.send([.ack(NetAck(chatId: b.dm.chatId, ok: true, txn: id, eventId: "$1"))])
        var inner: Payload?
        try await eventually("nachgeholt", timeout: 3) {
            for p in try b.sent() { if case .send(let s) = p { inner = try Payload.decode(s.inner) } }
            return inner != nil
        }
        guard case .reaction(let target, let emoji, _, _)? = inner else { return XCTFail("keine Reaktion") }
        XCTAssertEqual(target, "$1")
        XCTAssertEqual(emoji, "👍")
    }

    func testEditsFromTheNetworkInOrder() async throws {
        let b = try await NetBench.make()
        func edit(_ text: String, at: Int64, extra: (inout CBORWriter) -> Void = { _ in }) -> Data {
            var w = CBORWriter()
            w.startArray()
            w.text("edit")
            w.startMap()
            w.text("id"); w.text("$1")
            w.text("text"); w.text(text)
            w.text("editedAt"); w.int(at)
            extra(&w)
            w.end()
            w.end()
            return w.data
        }
        try await b.send([try b.text(b.dm.chatId, "$1", "Erste")])
        let at = Store.now()
        try await b.send([b.event(b.dm.chatId, "$e3", edit("Dritte", at: at + 2)), b.event(b.dm.chatId, "$e2", edit("Zweite", at: at + 1))])
        XCTAssertEqual(b.store.message("$1", chat: b.dmId)?.text, "Dritte", "die ältere überholt nicht")
        try await b.send([b.event(b.dm.chatId, "$e4", from: NetBench.benId, edit("Fremd", at: at + 9))])
        XCTAssertEqual(b.store.message("$1", chat: b.dmId)?.text, "Dritte")

        // Nachgereichtes Foto: ersetzt den Platzhalter, ohne „bearbeitet“.
        var photo = MessagePayload(id: "$p", sentAt: at, text: "Foto")
        photo.image = Data(repeating: 1, count: 500)
        try await b.send([b.event(b.dm.chatId, "$p", try Payload.message(photo).encode())])
        var hd = CBORWriter()
        hd.startArray()
        hd.text("edit")
        hd.startMap()
        hd.text("id"); hd.text("$p")
        hd.text("text"); hd.text("Foto")
        hd.text("editedAt"); hd.int(at + 5)
        hd.text("image"); hd.bytes(Data(repeating: 2, count: 900))
        hd.text("imageWidth"); hd.int(80)
        hd.text("imageHeight"); hd.int(60)
        hd.text("hideEdited"); hd.bool(true)
        hd.end()
        hd.end()
        try await b.send([b.event(b.dm.chatId, "$e5", hd.data)])
        let m = try XCTUnwrap(b.store.message("$p", chat: b.dmId))
        XCTAssertEqual(b.store.image(chat: b.dmId, id: "$p"), Data(repeating: 2, count: 900))
        XCTAssertFalse(m.edited)
    }

    func testRefusedSettingFallsBack() async throws {
        let b = try await NetBench.make()
        await b.phone.core.updateChat(b.dmId) { $0.pinned = true }
        XCTAssertTrue(b.store.chatSettings(b.dmId).pinned)
        _ = try await b.answer("pin", ok: false)
        try await eventually("zurück", timeout: 3) { !b.store.chatSettings(b.dmId).pinned }
        let problems = await b.phone.core.takeNetChatProblems()
        XCTAssertEqual(problems, [NetChatProblem(chat: b.dmId, error: NetError(code: "not_allowed"))])
        await b.phone.core.updateChat(b.dmId) { $0.pinned = true }
        _ = try await b.answer("pin", ok: true)
        XCTAssertTrue(b.store.chatSettings(b.dmId).pinned)
    }

    func testArchiveFavoriteAndUnreadMark() async throws {
        let b = try await NetBench.make()
        // Im Netz archiviert: hier bleibt der Chat in der Liste – und umgekehrt.
        var dm = b.dm
        var local = NetUserLocal()
        local.archived = true
        local.favorite = true
        local.markedUnread = true
        dm.userLocal = local
        try await b.send([.chat(dm)])
        XCTAssertFalse(b.store.chatSettings(b.dmId).archived)
        XCTAssertEqual(b.store.netChat(b.dmId)?.netArchived, true)
        XCTAssertEqual(b.store.chatFlags()[b.dmId]?.favorite, true)
        XCTAssertEqual(b.store.chatFlags()[b.dmId]?.unreadMark, true)
        await b.phone.core.updateChat(b.dmId) { $0.archived = true }
        XCTAssertFalse(try b.sent().contains { if case .command(_, "archive", _) = $0 { return true } else { return false } })
        // Hier kein Favorit mehr; derselbe Stand aus dem Netz ändert daran nichts.
        await b.phone.core.setFavorite(b.dmId, false)
        try await b.send([.chat(dm)])
        XCTAssertEqual(b.store.chatFlags()[b.dmId]?.favorite, false)
        // Gelesen: Die Marke geht auch im Netz weg.
        await b.phone.core.clearUnreadMark(b.dmId)
        let args = try await b.answer("mark_unread", ok: true)
        XCTAssertEqual(args?.contains(#""unread":false"#), true)
        async let archived: Void = b.phone.core.setNetArchived(b.dmId, false)
        _ = try await b.answer("archive", ok: false)
        await archived
        XCTAssertEqual(b.store.netChat(b.dmId)?.netArchived, true)
    }

    /// Live-Standort eines Netzes: nur die Startposition, gekennzeichnet und nie „live“ (Networks.LIVE_IN_NETWORK der App).
    func testLiveLocationInTheNetworkIsMarked() async throws {
        let b = try await NetBench.make()
        func location(_ id: String, _ info: LocationInfo) throws -> NetPayload {
            var m = MessagePayload(id: id, sentAt: Store.now(), text: "")
            m.location = info
            return b.event(b.dm.chatId, id, try Payload.message(m).encode())
        }
        try await b.send([location("$live", LocationInfo(lat: 52.5, lon: 13.4, liveUntil: Store.now() + 3_600_000, liveInNetwork: true)),
                          location("$fest", LocationInfo(lat: 52.5, lon: 13.4))])
        let found = b.store.messages(chat: b.dmId).compactMap { $0.media?.location }
        XCTAssertEqual(found.map(\.liveInNetwork), [true, false])
        XCTAssertFalse(found.contains { $0.isLive })
    }

    func testViewOnceForThePhoneOnlyIsUnread() async throws {
        let b = try await NetBench.make()
        var ev = NetEvent(chatId: b.group.chatId, eventId: "$v", sender: NetBench.annaId, at: Store.now())
        ev.notice = NetNotice(kind: "view_once_unavailable", text: "")
        try await b.send([.event(ev)])
        let m = try XCTUnwrap(b.store.message("$v", chat: b.groupId))
        XCTAssertFalse(m.read)
        XCTAssertEqual(m.sender, NetIds.ghost(b.bridge.key, "whatsapp", NetBench.annaId))
        XCTAssertTrue(m.text.contains("WhatsApp"))
        XCTAssertEqual(m.media?.onceInNetwork, true)
        XCTAssertNil(m.media?.preview(text: m.text, outgoing: false), "in der Chatliste steht der Satz")
    }

    /// Einmal-Ansicht mit einer Grenze des Netzes: „3 s sichtbar“, aufgerundet; ohne Angabe nichts.
    func testViewOnceLimitOfTheNetwork() async throws {
        let b = try await NetBench.make()
        for (id, ms) in [("$l", Int64(2500)), ("$o", 0)] {
            var ev = NetEvent(chatId: b.dm.chatId, eventId: id, sender: NetBench.annaId, at: Store.now())
            var p = MessagePayload(id: id, sentAt: ev.at, text: "")
            p.viewOnce = ViewOnceMedia(image: Data([0xFF, 0xD8, 0xFF, 0xD9]), width: 4, height: 3, limitMs: ms)
            ev.inner = try Payload.message(p).encode()
            try await b.send([.event(ev)])
        }
        XCTAssertEqual(b.store.media(chat: b.dmId, id: "$l")?.viewOnce?.limitSeconds, 3)
        let plain = try XCTUnwrap(b.store.media(chat: b.dmId, id: "$o")?.viewOnce)
        XCTAssertNil(plain.limitSeconds)
    }

    func testCommentsWhereOnlyAdminsWrite() async throws {
        let b = try await NetBench.make()
        var group = b.group
        group.readOnly = true
        group.sendRole = "admin"
        group.threadReplies = true
        try await b.send([.chat(group), try b.text(b.group.chatId, "$a", "Ankündigung")])
        let main = await b.phone.core.netMayWrite(b.groupId), thread = await b.phone.core.netMayWrite(b.groupId, inThread: true)
        XCTAssertFalse(main)
        XCTAssertTrue(thread)
        do {
            try await b.phone.core.sendText("Hallo", to: b.groupId)
            XCTFail("nur Admins")
        } catch {}
        try await b.phone.core.send(OutgoingMessage(text: "Kommentar", thread: "$a"), to: b.groupId)
    }

    func testTextIsCutToTheNetworkLimit() async throws {
        let b = try await NetBench.make()
        var dm = b.dm
        dm.caps = #"{"max_text_length":10,"edit":2}"#
        try await b.send([.chat(dm)])
        let id = try await b.phone.core.sendText("0123456789ABC", to: b.dmId)
        XCTAssertEqual(b.store.message(id, chat: b.dmId)?.text, "0123456789")
    }

    func testUnpairedChatLeavesNothing() async throws {
        let b = try await NetBench.make()
        await b.phone.core.schedule("später", to: b.dmId, at: Store.now() + 3_600_000)
        await b.phone.core.setFavorite(b.dmId, true)
        await b.phone.core.unpairBridge(b.bridge.key)
        let scheduled = await b.phone.core.scheduled()
        XCTAssertTrue(scheduled.isEmpty)
        XCTAssertNil(b.store.chatFlags()[b.dmId])
    }

    func testAvatarBackoff() {
        var b = NetAvatarBackoff()
        let t: Int64 = 1_000_000_000
        XCTAssertTrue(b.mayFetch("anna", uri: "mxc://a", now: t))
        b.failed("anna", uri: "mxc://a", now: t)
        XCTAssertFalse(b.mayFetch("anna", uri: "mxc://a", now: t + 9 * 60_000))
        XCTAssertTrue(b.mayFetch("anna", uri: "mxc://a", now: t + 10 * 60_000))
        XCTAssertTrue(b.mayFetch("anna", uri: "mxc://b", now: t), "neues Bild")
        XCTAssertTrue(b.mayFetch("anna", uri: "mxc://a", now: t - 1), "Uhr zurückgestellt")
        b.failed("anna", uri: "mxc://a", now: t)
        XCTAssertFalse(b.mayFetch("anna", uri: "mxc://a", now: t + 19 * 60_000))
        b.succeeded("anna", uri: "mxc://a")
        XCTAssertTrue(b.mayFetch("anna", uri: "mxc://a", now: t))
        XCTAssertEqual([0, 1, 2, 3, 40].map(NetAvatarBackoff.pause), [0, 600_000, 1_200_000, 2_400_000, 21_600_000])
    }

    func testInviteLinksInText() {
        let p = NetGroupInvites.prefixes(#"{"inviteLinks":["https://chat.whatsapp.com/","http://unsicher.example/","https://x"]}"#)
        XCTAssertEqual(p, ["https://chat.whatsapp.com/"])
        XCTAssertEqual(NetGroupInvites.link(in: "Komm dazu: https://chat.whatsapp.com/AbC-1_2!", prefixes: p), "https://chat.whatsapp.com/AbC-1_2")
        XCTAssertNil(NetGroupInvites.link(in: "https://chat.whatsapp.com/ und https://example.org/AbC", prefixes: p))
        XCTAssertNil(NetGroupInvites.link(in: "https://chat.whatsapp.com/AbC", prefixes: []))
        XCTAssertEqual(NetGroupInvites.prefixes(nil), [])
    }

    func testJoiningByLinkAsksTheBridge() async throws {
        let b = try await NetBench.make(features: ["groupinvite.v1"])
        let joining = Task { await b.phone.core.joinNetInvite(chat: b.dmId, link: "https://chat.whatsapp.com/AbC") }
        let args = try await b.answer("join_invite", ok: false)
        XCTAssertTrue(args?.contains("chat.whatsapp.com") == true, args ?? "ohne Argumente")
        guard case .failed(let e) = await joining.value else { return XCTFail("abgelehnt") }
        XCTAssertEqual(e?.code, "not_allowed")
    }
}
