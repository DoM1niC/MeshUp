import Foundation
import XCTest
@testable import MeshUpCore

/// Verbundene Netze ohne Netz: ein Kern als Telefon, ein zweiter spielt die Bridge (versiegelt net-* von Hand). Umschläge werden
/// beim anderen geöffnet wie über einen Node – Kopplung, Chats, Ereignisse, Senden, Quittungen, Bündel und Entkoppeln laufen
/// durch den echten Code.
final class NetworksMessengerTests: XCTestCase {
    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private static let owner = "@a_00000000:bridge.meshup.invalid"

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await core.setProfileName(name)
        return Peer(keys: keys, core: core)
    }

    /// Wartende Umschläge von [from] an [to] öffnen; liefert die Payloads (zum Prüfen beim Empfänger „Bridge“).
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

    /// Die „Bridge“ schickt [payloads] an das Telefon.
    private func bridgeSends(_ bridge: Peer, _ phone: Peer, _ payloads: [NetPayload]) async throws {
        for p in payloads { _ = try await bridge.core.seal(.net(p), to: phone.key, messageId: nil) }
        try await deliver(bridge, phone)
    }

    private func link(_ bridge: Peer, secret: Data) -> String {
        func b64(_ d: Data) -> String {
            d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        }
        return "meshup://bridge?k=\(b64(bridge.keys.publicKey))&s=\(b64(secret))&a=mesh-node1.3xd.eu:47480&n=Meine%20Bridge&v=1"
    }

    private func sends(_ payloads: [Payload]) -> [NetSend] {
        payloads.compactMap { if case .net(.send(let s)) = $0 { return s } else { return nil } }
    }

    func testPairChatsEventsSendAckAndUnpair() async throws {
        let phone = try await peer("Dominic"), bridge = try await peer("Bridge"), stranger = try await peer("Fremd")
        let secret = Crypto.randomBytes(16)

        // Ohne Kopplung: nichts – auch kein Chat von Fremden.
        _ = try await stranger.core.seal(.net(.chat(NetChat(chatId: "!x:bridge.meshup.invalid", network: "whatsapp", kind: "dm"))), to: phone.key, messageId: nil)
        try await deliver(stranger, phone)
        XCTAssertTrue(phone.core.store.netChats().isEmpty)

        // Kopplung: Link prüfen, Bridge als Kontakt ohne Chat, NetPair mit Geheimnis und Profilnamen.
        let invalid = await phone.core.pairBridge("meshup://bridge?k=kaputt")
        XCTAssertEqual(invalid, .invalid)
        let ownLink = await phone.core.pairBridge(link(phone, secret: secret))
        XCTAssertEqual(ownLink, .own)
        let sentPair = await phone.core.pairBridge(link(bridge, secret: secret))
        XCTAssertEqual(sentPair, .sent)
        let paired = try await deliver(phone, bridge, open: false)
        XCTAssertTrue(paired.contains(.net(.pair(secret: secret, name: "Dominic"))))
        XCTAssertEqual(phone.core.store.netBridge(bridge.key)?.name, "Meine Bridge")
        XCTAssertEqual(phone.core.store.netBridge(bridge.key)?.paired, false)
        let before = await phone.core.chats()
        XCTAssertFalse(before.contains { $0.id == bridge.key })

        // Antwort der Bridge: Hello, Chat, Kontakt, Ereignis.
        var hello = NetHello()
        hello.owner = Self.owner
        hello.features = ["block.v1", "presence.v1"]
        hello.networks = [NetNetwork(id: "whatsapp", displayName: "WhatsApp")]
        var dm = NetChat(chatId: "!dm:bridge.meshup.invalid", network: "whatsapp", kind: "dm")
        dm.name = "Anna"
        dm.dmWith = "@whatsapp_4917012345:bridge.meshup.invalid"
        var ghost = NetGhost(ghostId: "@whatsapp_4917012345:bridge.meshup.invalid", network: "whatsapp")
        ghost.name = "Anna B."
        var ev = NetEvent(chatId: "!dm:bridge.meshup.invalid", eventId: "$e1:bridge.meshup.invalid", sender: "@whatsapp_4917012345:bridge.meshup.invalid", at: Store.now())
        ev.inner = try Payload.message(MessagePayload(id: "$e1:bridge.meshup.invalid", sentAt: ev.at, text: "Hallo aus WhatsApp")).encode()
        try await bridgeSends(bridge, phone, [.hello(hello), .chat(dm), .ghost(ghost), .event(ev)])

        let chatId = NetIds.chat(bridge.key, "!dm:bridge.meshup.invalid")
        XCTAssertEqual(chatId, "x:\(bridge.key.prefix(8)):dm")
        XCTAssertEqual(phone.core.store.netBridge(bridge.key)?.paired, true)
        XCTAssertEqual(phone.core.store.netChat(chatId)?.peer, "x:\(bridge.key.prefix(8)):whatsapp:4917012345")
        let list = await phone.core.chats()
        XCTAssertEqual(list.first { $0.id == chatId }?.contact.displayName, "Anna")
        XCTAssertEqual(list.first { $0.id == chatId }?.last?.text, "Hallo aus WhatsApp")
        XCTAssertEqual(list.first { $0.id == chatId }?.unread, 1)
        let contact = await phone.core.contact(chatId)
        XCTAssertEqual(contact?.name, "Anna")
        // Dasselbe Ereignis noch einmal (Verlauf): kein Doppel.
        try await bridgeSends(bridge, phone, [.backfill(try XCTUnwrap(backfill(ev)))])
        XCTAssertEqual(phone.core.store.messages(chat: chatId).count, 1)

        // Lesen → NetRead mit der Ereignis-ID.
        await phone.core.markRead(chat: chatId)
        let reads = try await deliver(phone, bridge, open: false)
        XCTAssertTrue(reads.contains { if case .net(.read(let r)) = $0 { return r.eventId == ev.eventId && r.chatId == dm.chatId } else { return false } })

        // Senden → NetSend mit der eigenen ID als txn; Quittung bringt die Ereignis-ID und „gesendet“.
        let sent = try await phone.core.sendText("Hallo Anna", to: chatId, replyTo: ev.eventId)
        let out = sends(try await deliver(phone, bridge, open: false))
        XCTAssertEqual(out.count, 1)
        XCTAssertEqual(out.first?.txn, sent)
        guard case .message(let m)? = try out.first.map({ try Payload.decode($0.inner) }) else { return XCTFail("NetSend.inner") }
        XCTAssertEqual(m.text, "Hallo Anna")
        XCTAssertEqual(m.replyTo, ev.eventId)
        XCTAssertEqual(phone.core.store.message(sent, chat: chatId)?.status, .pending)
        try await bridgeSends(bridge, phone, [.ack(NetAck(chatId: dm.chatId, ok: true, txn: sent, eventId: "$e2:bridge.meshup.invalid"))])
        XCTAssertEqual(phone.core.store.message(sent, chat: chatId)?.status, .sent)
        XCTAssertEqual(phone.core.store.netEventId(chat: chatId, id: sent), "$e2:bridge.meshup.invalid")
        // Gelesen im Netz (Einzelchat) → blau.
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: dm.chatId, reader: ghost.ghostId, upTo: "$e2:bridge.meshup.invalid"))])
        XCTAssertEqual(phone.core.store.message(sent, chat: chatId)?.status, .read)

        // Reaktion auf die eigene Nachricht → Ziel ist die Ereignis-ID.
        try await phone.core.react("👍", to: sent, in: chatId)
        let reaction = sends(try await deliver(phone, bridge, open: false)).first
        guard case .reaction(let target, let emoji, _, _)? = try reaction.map({ try Payload.decode($0.inner) }) else { return XCTFail("Reaktion") }
        XCTAssertEqual(target, "$e2:bridge.meshup.invalid")
        XCTAssertEqual(emoji, "👍")
        // Abgelehnte Bearbeitung → Hinweis im Chat.
        try await phone.core.edit(sent, in: chatId, text: "Hallo Anna!")
        let edits = sends(try await deliver(phone, bridge, open: false))
        let edit = try XCTUnwrap(edits.first)
        try await bridgeSends(bridge, phone, [.ack(NetAck(chatId: dm.chatId, ok: false, txn: edit.txn, error: NetError(code: "too_old")))])
        XCTAssertTrue(phone.core.store.messages(chat: chatId).contains { $0.kind == .system && $0.text == "net:op-failed|edit|too_old" })
        // Eigene Nachricht von einem anderen Gerät bzw. vom Handy (Echo ohne bekannte txn): als eigene.
        var own = NetEvent(chatId: dm.chatId, eventId: "$e3:bridge.meshup.invalid", sender: Self.owner, at: Store.now())
        own.fromMe = true
        own.inner = try Payload.message(MessagePayload(id: "$e3", sentAt: own.at, text: "Vom Handy")).encode()
        try await bridgeSends(bridge, phone, [.event(own)])
        XCTAssertEqual(phone.core.store.message(own.eventId, chat: chatId)?.outgoing, true)

        // Bündel: Login-Zustand und ein verschwundener Chat.
        var group = NetChat(chatId: "!g:bridge.meshup.invalid", network: "whatsapp", kind: "group")
        group.name = "Familie"
        group.members = [NetMember(id: Self.owner), NetMember(id: "@whatsapp_4917099:bridge.meshup.invalid", name: "Ben")]
        try await bridgeSends(bridge, phone, [.chat(group)])
        let groupId = NetIds.chat(bridge.key, group.chatId)
        XCTAssertEqual(phone.core.store.netChat(groupId)?.members.map(\.key).contains(phone.key), true)
        let names = await phone.core.netNames(groupId)
        XCTAssertEqual(names["x:\(bridge.key.prefix(8)):whatsapp:4917099"], "Ben")
        // Nachricht in der Gruppe: Der Absender steht in der Datenbank (Name über der Blase, Benachrichtigung), nicht nur im Ereignis.
        var fromBen = NetEvent(chatId: group.chatId, eventId: "$g1", sender: "@whatsapp_4917099:bridge.meshup.invalid", at: Store.now())
        fromBen.inner = try Payload.message(MessagePayload(id: "$g1", sentAt: Store.now(), text: "Hallo zusammen")).encode()
        fromBen.network = "whatsapp"
        try await bridgeSends(bridge, phone, [.event(fromBen)])
        XCTAssertEqual(phone.core.store.message("$g1", chat: groupId)?.sender, "x:\(bridge.key.prefix(8)):whatsapp:4917099")
        let state = try Payload.net(.state(NetState(login: "4917000", network: "whatsapp", state: "CONNECTED"))).encode()
        let gone = try Payload.net(.chatGone(chatId: group.chatId)).encode()
        try await bridgeSends(bridge, phone, [.batch(items: NetPayload.pack([state, gone]))])
        XCTAssertEqual(phone.core.store.netLogins(bridge.key).first?.state, "CONNECTED")
        XCTAssertNil(phone.core.store.netChat(groupId))

        // Stumm hier → Befehl an die Bridge.
        await phone.core.updateChat(chatId) { $0.mutedUntil = Int64.max / 2 }
        try await Task.sleep(nanoseconds: 100_000_000)
        let commands = try await deliver(phone, bridge, open: false).compactMap { p -> String? in
            if case .net(.command(_, let cmd, let args)) = p { return "\(cmd) \(args ?? "")" } else { return nil }
        }
        XCTAssertEqual(commands, [#"mute {"chatId":"!dm:bridge.meshup.invalid","until":-1}"#])

        // Entkoppeln: NetUnpair, alles weg.
        await phone.core.unpairBridge(bridge.key)
        let unpairOut = try await deliver(phone, bridge, open: false)
        XCTAssertTrue(unpairOut.contains { if case .net(.unpair) = $0 { return true } else { return false } })
        XCTAssertNil(phone.core.store.netBridge(bridge.key))
        XCTAssertTrue(phone.core.store.netChats().isEmpty)
        XCTAssertTrue(phone.core.store.messages(chat: chatId).isEmpty)
        let after = await phone.core.chats()
        XCTAssertFalse(after.contains { $0.id == chatId })
    }

    /// Ältere Nachrichten anfordern: „wird geladen“, bis der Verlauf kommt; „nichts Älteres“ hält eine Stunde.
    func testBackfillState() async throws {
        let phone = try await peer("Dominic"), bridge = try await peer("Bridge")
        _ = await phone.core.pairBridge(link(bridge, secret: Crypto.randomBytes(16)))
        try await deliver(phone, bridge, open: false)
        var hello = NetHello()
        hello.owner = Self.owner
        hello.networks = [NetNetwork(id: "whatsapp", displayName: "WhatsApp")]
        let dm = NetChat(chatId: "!alt:bridge.meshup.invalid", network: "whatsapp", kind: "dm")
        try await bridgeSends(bridge, phone, [.hello(hello), .chat(dm)])
        let chat = NetIds.chat(bridge.key, dm.chatId)

        func request(_ answer: (String) -> [NetPayload]) async throws -> NetBackfillView? {
            let asked = Task { await phone.core.requestNetBackfill(chat) }
            var id: String?
            for _ in 0..<100 where id == nil {
                try await Task.sleep(for: .milliseconds(20))
                for case .net(.command(let c, "backfill", _)) in try await deliver(phone, bridge, open: false) { id = c }
            }
            let loading = await phone.core.netBackfills()[chat]
            XCTAssertEqual(loading?.loading, true)
            try await bridgeSends(bridge, phone, answer(try XCTUnwrap(id)))
            await asked.value
            return await phone.core.netBackfills()[chat]
        }

        let failed = try await request { [.result(NetResult(id: $0, ok: false, error: nil))] }
        XCTAssertNil(failed, "Fehler: gleich wieder möglich")
        let pending = try await request { [.result(NetResult(id: $0, ok: true, data: #"{"pending":"true"}"#))] }
        XCTAssertEqual(pending?.loading, true, "das Handy muss erst antworten")
        var ev = NetEvent(chatId: dm.chatId, eventId: "$alt:bridge.meshup.invalid", sender: "@whatsapp_1:bridge.meshup.invalid", at: 5)
        ev.inner = try Payload.message(MessagePayload(id: ev.eventId, sentAt: ev.at, text: "früher")).encode()
        try await bridgeSends(bridge, phone, [.backfill(try XCTUnwrap(backfill(ev)))])
        let after = await phone.core.netBackfills()[chat]
        XCTAssertNil(after)
        let done = try await request { [.result(NetResult(id: $0, ok: true, data: #"{"done":true}"#))] }
        XCTAssertEqual(done?.done, true)
        // Danach fragt die App eine Weile nicht mehr.
        await phone.core.requestNetBackfill(chat)
        let still = try await deliver(phone, bridge, open: false)
        XCTAssertFalse(still.contains { if case .net(.command(_, "backfill", _)) = $0 { true } else { false } })
    }

    private func backfill(_ ev: NetEvent) throws -> NetBackfill? {
        var w = CBORWriter()
        w.startArray()
        w.text("net-bf")
        w.startMap()
        NetBackfill.writeTest(&w, chatId: ev.chatId, events: [ev])
        w.end()
        w.end()
        guard case .net(.backfill(let bf)) = try Payload.decode(w.data) else { return nil }
        return bf
    }

    /// Gruppe im Netz: Erwähnungen kommen mit den IDs der Bridge und gehen mit ihnen hinaus; stumm meldet sie sich nur, wenn ich
    /// gemeint bin.
    func testMentionsInANetGroup() async throws {
        let phone = try await peer("Dominic"), bridge = try await peer("Bridge")
        _ = await phone.core.pairBridge(link(bridge, secret: Crypto.randomBytes(16)))
        try await deliver(phone, bridge, open: false)
        let anna = "@whatsapp_4917012345:bridge.meshup.invalid", remote = "!team:bridge.meshup.invalid"
        var hello = NetHello()
        hello.owner = Self.owner
        hello.networks = [NetNetwork(id: "whatsapp", displayName: "WhatsApp")]
        var group = NetChat(chatId: remote, network: "whatsapp", kind: "group")
        group.name = "Team"
        group.members = [NetMember(id: Self.owner, name: "Dominic"), NetMember(id: anna, name: "Anna")]
        func event(_ id: String, _ text: String, _ mentions: [Mention]) throws -> NetEvent {
            var e = NetEvent(chatId: remote, eventId: "$\(id):bridge.meshup.invalid", sender: anna, at: Store.now())
            var m = MessagePayload(id: e.eventId, sentAt: e.at, text: text)
            m.mentions = mentions
            e.inner = try Payload.message(m).encode()
            return e
        }
        try await bridgeSends(bridge, phone, [.hello(hello), .chat(group)])
        let chat = NetIds.chat(bridge.key, remote), annaHere = NetIds.ghost(bridge.key, "whatsapp", anna)
        await phone.core.updateChat(chat) { $0.mutedUntil = Int64.max / 2 }
        let log = EventLog(), events = phone.core.events
        let listener = Task { for await e in events { await log.add(e) } }
        defer { listener.cancel() }

        let me = try event("m1", "Hallo @Dominic", [Mention(id: Self.owner, start: 6, length: 8)])
        let her = try event("m2", "Ich bin @Anna", [Mention(id: anna, start: 8, length: 5), Mention(id: "@quatsch", start: 0, length: 3)])
        try await bridgeSends(bridge, phone, [.event(me), .event(her)])
        XCTAssertEqual(phone.core.store.message(me.eventId, chat: chat)?.mentions, [Mention(id: phone.key, start: 6, length: 8)])
        XCTAssertEqual(phone.core.store.message(her.eventId, chat: chat)?.mentions, [Mention(id: annaHere, start: 8, length: 5)])
        XCTAssertEqual(phone.core.store.message(her.eventId, chat: chat)?.sender, annaHere)
        try await eventually("Hinweis", timeout: 3) { await log.events.contains { if case .incoming = $0 { return true } else { return false } } }
        let notified = await log.events.compactMap { if case .incoming(_, let id, _, _) = $0 { return id } else { return nil } }
        XCTAssertEqual(notified, [me.eventId], "stumm: nur, wo ich gemeint bin")

        // Vorschläge und Senden: im Text der Name aus der Gruppe, hinaus die ID der Bridge.
        let people = await phone.core.mentionPeople(chat)
        XCTAssertEqual(people[annaHere]?.label, "Anna")
        XCTAssertEqual(people[phone.key]?.me, true)
        let id = try await phone.core.send(.typed("@Anna danke", mentions: [Mention(id: annaHere, start: 0, length: 5)]), to: chat)
        XCTAssertEqual(phone.core.store.message(id, chat: chat)?.mentions.map(\.id), [annaHere])
        let delivered = try await deliver(phone, bridge, open: false)
        let out = try XCTUnwrap(sends(delivered).first)
        guard case .message(let sent) = try Payload.decode(out.inner) else { return XCTFail("NetSend.inner") }
        XCTAssertEqual(sent.mentions, [Mention(id: anna, start: 0, length: 5)])
    }

    func testGhostIdRoundTrip() {
        let ghost = "@whatsapp_4917012345:bridge.meshup.invalid"
        XCTAssertEqual(NetIds.ghostId(of: NetIds.ghost("12345678ab", "whatsapp", ghost)), ghost)
        XCTAssertNil(NetIds.ghostId(of: "x:12345678:whatsapp:" + String(repeating: "a", count: 32)), "Prüfsumme lässt sich nicht umkehren")
        XCTAssertNil(NetIds.ghostId(of: "x:12345678:chat"))
        XCTAssertNil(NetIds.ghostId(of: String(repeating: "a", count: 64)))
    }

    func testBridgeLinkParsing() {
        let k = Data(repeating: 0xab, count: 32), s = Data(repeating: 0x01, count: 16)
        func b64(_ d: Data) -> String { d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "") }
        let l = BridgeLink.parse("meshup://bridge?k=\(b64(k))&s=\(b64(s))&a=a.example:1,b.example:2,kaputt&n=Haus+Bridge&v=1")
        XCTAssertEqual(l?.key, k)
        XCTAssertEqual(l?.secret, s)
        XCTAssertEqual(l?.addresses, ["a.example:1", "b.example:2"])
        // „+“ bleibt ein Plus (wie URLDecoder mit %2B).
        XCTAssertEqual(l?.name, "Haus+Bridge")
        XCTAssertEqual(BridgeLink.parse("meshup://bridge?k=\(b64(k))&s=\(b64(s))")?.name, "Bridge")
        XCTAssertNil(BridgeLink.parse("meshup://bridge?k=\(b64(k))&s=\(b64(s))&v=2"))
        XCTAssertNil(BridgeLink.parse("meshup://bridge?k=\(b64(s))&s=\(b64(s))"))
        XCTAssertNil(BridgeLink.parse("meshup://join?k=\(b64(k))&s=\(b64(s))"))
    }

    func testIds() {
        let b = String(repeating: "ab", count: 32)
        XCTAssertEqual(NetIds.chat(b, "!abc:bridge.meshup.invalid"), "x:abababab:abc")
        XCTAssertEqual(NetIds.ghost(b, "WhatsApp", "@whatsapp_49170:bridge.meshup.invalid"), "x:abababab:whatsapp:49170")
        XCTAssertEqual(NetIds.ghost(b, "what's", "@x_1:bridge.meshup.invalid"), "x:abababab:net:x_1")
        // Ungewöhnliche Teile als Prüfsumme (32 Hex-Zeichen).
        let hashed = NetIds.chat(b, "!a b:bridge.meshup.invalid")
        XCTAssertEqual(hashed.count, "x:abababab:".count + 32)
        XCTAssertTrue(NetIds.isOwner("@a_1:bridge.meshup.invalid"))
        XCTAssertFalse(NetIds.isOwner("@a_1:bridge.meshup.invalid", owner: "@a_2:bridge.meshup.invalid"))
        XCTAssertEqual(NetIds.tagOf("x:abababab:abc"), "abababab")
    }
}

extension NetBackfill {
    /// Nur für Tests: Felder schreiben wie kotlinx.
    static func writeTest(_ w: inout CBORWriter, chatId: String, events: [NetEvent]) {
        w.field("chatId", chatId)
        w.objects("events", events) { $0.write(&$1) }
    }
}
