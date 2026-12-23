import Foundation
import XCTest
@testable import MeshUpCore

/// Bestätigungen aus einem Netz für die Nachrichteninfo (Port von NetReceiptsTest.kt) und der Weg durch den Kern: gelesen, zugestellt,
/// abgespielt und geöffnet über die Bridge, „gelesen“ hinaus nur mit eigenen Lesebestätigungen, „geöffnet“ in Gruppen nur an den Absender.
final class NetReceiptInfoTests: XCTestCase {
    private let anna = "x:ac8bed5d:whatsapp:lid-111", ben = "x:ac8bed5d:whatsapp:lid-222", carl = "x:ac8bed5d:whatsapp:lid-333"
    private let t0: Int64 = 1_760_000_000_000
    private let day: Int64 = 24 * 3_600_000

    private func r(_ key: String, delivered: Int64 = 0, read: Int64 = 0, played: Int64 = 0) -> MessageReceipt {
        var out = MessageReceipt(peer: key)
        out.sentAt = delivered > 0 ? delivered : read
        out.deliveredAt = delivered > 0 ? delivered : read
        out.readAt = read
        out.openedAt = played
        return out
    }

    private func info(_ status: MessageStatus, voice: Bool = false, group: Bool = false, _ receipts: [MessageReceipt] = [],
                      readReceipts: Bool = true, playedReported: Bool = false) -> NetReceiptInfo {
        .make(status: status, sentAt: t0, voice: voice, group: group, peer: group ? nil : anna, receipts: receipts,
              readReceipts: readReceipts, playedReported: playedReported)
    }

    func testCoversOnlySinceLastConfirmationOrMessageOfReader() {
        let week = NetReceiptRules.windowMs
        XCTAssertEqual(NetReceiptRules.coversFrom(t0, lastConfirmed: nil, lastFromReader: nil), t0 - week)
        XCTAssertEqual(NetReceiptRules.coversFrom(t0, lastConfirmed: t0 - 3_600_000, lastFromReader: nil), t0 - 3_600_000)
        XCTAssertEqual(NetReceiptRules.coversFrom(t0, lastConfirmed: t0 - 3_600_000, lastFromReader: t0 - 60_000), t0 - 60_000)
        XCTAssertEqual(NetReceiptRules.coversFrom(t0, lastConfirmed: t0 - 30 * day, lastFromReader: t0 - 10 * day), t0 - week)
    }

    func testDirectChat() {
        let read = info(.read, [r(anna, delivered: t0 + 1_000, read: t0 + 60_000)])
        XCTAssertEqual(read.state, .sent)
        XCTAssertEqual([read.sentAt, read.readAt, read.deliveredAt], [t0, t0 + 60_000, t0 + 1_000])
        XCTAssertTrue(read.showRead && read.showDelivered)
        XCTAssertFalse(read.readTimeUnknown || read.deliveredTimeUnknown)
        XCTAssertEqual(read.hints, [])

        let nothing = info(.sent)
        XCTAssertEqual(nothing.sentAt, t0)
        XCTAssertFalse(nothing.showRead || nothing.showDelivered)
        XCTAssertEqual(nothing.hints, [.nothingYet])

        let delivered = info(.delivered, [r(anna, delivered: t0 + 2_000)])
        XCTAssertTrue(delivered.showRead)
        XCTAssertEqual(delivered.readAt, 0)
        XCTAssertFalse(delivered.readTimeUnknown)
        XCTAssertEqual(delivered.deliveredAt, t0 + 2_000)
        XCTAssertEqual(delivered.hints, [])

        // Blau ohne gespeicherte Zeiten: gelesen, Zeitpunkt nicht bekannt.
        let old = info(.read)
        XCTAssertTrue(old.readTimeUnknown && old.deliveredTimeUnknown && old.showRead)
        XCTAssertEqual(old.readAt, 0)
        XCTAssertEqual(old.hints, [])
        XCTAssertEqual(info(.delivered, [r(anna, delivered: t0 + 1_000)], readReceipts: false).hints, [.readReceiptsOff])
    }

    func testVoicePlayed() {
        XCTAssertEqual(info(.read, voice: true, [r(anna, read: t0 + 5_000)]).hints, [.noPlayed])
        let played = info(.read, voice: true, [r(anna, read: t0 + 5_000, played: t0 + 9_000)])
        XCTAssertEqual(played.openedAt, t0 + 9_000)
        XCTAssertEqual(played.hints, [])
        XCTAssertEqual(info(.read, voice: true, [r(anna, read: t0 + 5_000)], playedReported: true).hints, [])
        XCTAssertEqual(info(.read, voice: true, group: true, [r(anna, read: t0 + 5_000)], playedReported: true).hints, [.noGroupDelivery])
    }

    func testSendingAndFailedShowNoTimes() {
        let sending = info(.pending)
        XCTAssertEqual(sending.state, .sending)
        XCTAssertEqual(sending.sentAt, 0)
        XCTAssertEqual(sending.hints, [])
        let failed = info(.failed, voice: true, group: true)
        XCTAssertEqual(failed.state, .failed)
        XCTAssertEqual(failed.sentAt, 0)
        XCTAssertFalse(failed.readByUnknown)
        XCTAssertEqual(failed.hints, [])
    }

    func testGroup() {
        let read = info(.read, group: true, [r(anna, read: t0 + 60_000), r(ben, read: t0 + 120_000), r(carl, read: t0 + 30_000)])
        XCTAssertEqual(read.readBy.map(\.peer), [ben, anna, carl])
        XCTAssertTrue(read.deliveredTo.isEmpty)
        XCTAssertFalse(read.readByUnknown)
        XCTAssertEqual(read.hints, [.noGroupDelivery])
        XCTAssertEqual(info(.sent, voice: true, group: true).hints, [.nobodyRead, .noGroupDelivery, .noPlayed])

        let stages = info(.read, voice: true, group: true, [r(anna, delivered: t0 + 1_000), r(ben, read: t0 + 5_000), r(carl, read: t0 + 4_000, played: t0 + 8_000)])
        XCTAssertEqual(stages.openedBy.map(\.peer), [carl])
        XCTAssertEqual(stages.readBy.map(\.peer), [ben])
        XCTAssertEqual(stages.deliveredTo.map(\.peer), [anna])
        XCTAssertEqual(stages.hints, [])

        let unknown = info(.read, group: true)
        XCTAssertTrue(unknown.readByUnknown)
        XCTAssertEqual(unknown.hints, [.noGroupDelivery])
        XCTAssertEqual(NetReceiptInfo.Hint.allCases.map(\.rawValue), ["nothingYet", "nobodyRead", "noGroupDelivery", "noPlayed", "readReceiptsOff"])
    }

    // ---------------------------------------------------------------- Durch den Kern

    private struct Peer {
        let keys: KeyPair
        let core: Messenger
        var key: String { core.myKey }
    }

    private static let owner = "@a_00000000:bridge.meshup.invalid"
    private static let annaId = "@whatsapp_4917012345:bridge.meshup.invalid"
    private static let benId = "@whatsapp_4917054321:bridge.meshup.invalid"
    private let ogg = Data("OggS".utf8) + Data(repeating: 3, count: 3000)

    private func peer(_ name: String) async throws -> Peer {
        let keys = KeyPair.generate()
        let core = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []).unmetered())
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

    private func reads(_ payloads: [Payload]) -> [NetRead] {
        payloads.compactMap { if case .net(.read(let r)) = $0 { return r } else { return nil } }
    }

    private func setReadReceipts(_ p: Peer, _ on: Bool) async {
        var privacy = await p.core.privacy
        privacy.readReceipts = on
        await p.core.setPrivacy(privacy)
    }

    /// Telefon mit gekoppelter Bridge, einem Einzelchat (Anna) und einer Gruppe (Anna, Ben) in WhatsApp.
    private func paired(features: [String]) async throws -> (phone: Peer, bridge: Peer, dm: NetChat, group: NetChat) {
        let phone = try await peer("Dominic"), bridge = try await peer("Bridge")
        func b64(_ d: Data) -> String {
            d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        }
        _ = await phone.core.pairBridge("meshup://bridge?k=\(b64(bridge.keys.publicKey))&s=\(b64(Crypto.randomBytes(16)))&n=Bridge&v=1")
        try await deliver(phone, bridge, open: false)
        var hello = NetHello()
        hello.owner = Self.owner
        hello.features = features
        hello.networks = [NetNetwork(id: "whatsapp", displayName: "WhatsApp", caps: #"{"played":true}"#)]
        var dm = NetChat(chatId: "!dm:bridge.meshup.invalid", network: "whatsapp", kind: "dm")
        dm.name = "Anna"
        dm.dmWith = Self.annaId
        var group = NetChat(chatId: "!gr:bridge.meshup.invalid", network: "whatsapp", kind: "group")
        group.name = "Gruppe"
        group.members = [NetMember(id: Self.owner), NetMember(id: Self.annaId, name: "Anna"), NetMember(id: Self.benId, name: "Ben")]
        try await bridgeSends(bridge, phone, [.hello(hello), .chat(dm), .chat(group)])
        try await deliver(phone, bridge, open: false)
        return (phone, bridge, dm, group)
    }

    private func ownMessage(_ phone: Peer, _ bridge: Peer, _ remote: String, event: String, deliveredTo: [String] = []) async throws -> String {
        let id = try await phone.core.sendText("Nachricht \(event)", to: NetIds.chat(bridge.key, remote))
        try await deliver(phone, bridge, open: false)
        var ack = NetAck(chatId: remote, ok: true, txn: id, eventId: event)
        ack.deliveredTo = deliveredTo
        try await bridgeSends(bridge, phone, [.ack(ack)])
        try await Task.sleep(nanoseconds: 5_000_000)
        return id
    }

    func testReceiptsPerMessageThroughTheCore() async throws {
        let (phone, bridge, dm, group) = try await paired(features: [])
        let dmChat = NetIds.chat(bridge.key, dm.chatId), groupChat = NetIds.chat(bridge.key, group.chatId)
        func info(_ id: String, _ chat: String) async throws -> NetReceiptInfo {
            let m = try XCTUnwrap(phone.core.store.message(id, chat: chat))
            let info = await phone.core.netReceiptInfo(m)
            return try XCTUnwrap(info)
        }
        // Einzelchat: zugestellt laut Quittung, dann gelesen bis zur zweiten – beide mit der Zeit des Netzes.
        let first = try await ownMessage(phone, bridge, dm.chatId, event: "$d1", deliveredTo: [Self.annaId])
        let second = try await ownMessage(phone, bridge, dm.chatId, event: "$d2")
        var one = try await info(first, dmChat)
        XCTAssertGreaterThan(one.deliveredAt, 0)
        XCTAssertEqual(one.readAt, 0)
        let two = try await info(second, dmChat)
        XCTAssertEqual(two.hints, [.nothingYet])
        let readAt = Store.now()
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: dm.chatId, reader: Self.annaId, upTo: "$d2", at: readAt))])
        one = try await info(first, dmChat)
        XCTAssertEqual(one.readAt, readAt)
        // Eine spätere Bestätigung ändert die Zeit der schon gelesenen nicht.
        let third = try await ownMessage(phone, bridge, dm.chatId, event: "$d3")
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: dm.chatId, reader: Self.annaId, upTo: "$d3"))])
        let later = try await info(first, dmChat), newest = try await info(third, dmChat)
        XCTAssertEqual(later.readAt, readAt)
        XCTAssertGreaterThanOrEqual(newest.readAt, readAt)

        // Gruppe: wer gelesen hat, neueste zuerst; zugestellt meldet das Netz nicht.
        let g = try await ownMessage(phone, bridge, group.chatId, event: "$g1")
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: group.chatId, reader: Self.annaId, upTo: "$g1", at: Store.now() - 2_000)),
                                              .receipt(NetReceipt(chatId: group.chatId, reader: Self.benId, upTo: "$g1", at: Store.now() - 1_000))])
        let inGroup = try await info(g, groupChat)
        XCTAssertEqual(inGroup.readBy.map(\.peer), [NetIds.ghost(bridge.key, "whatsapp", Self.benId), NetIds.ghost(bridge.key, "whatsapp", Self.annaId)])
        XCTAssertEqual(inGroup.hints, [.noGroupDelivery])
    }

    /// Mitgelesenes im offenen Chat geht gebündelt hinaus; Hauptverlauf und Threads zählen getrennt – hier wie im Netz.
    func testReadAlongAndThreadsAreToldSeparately() async throws {
        func incoming(_ chat: String, _ id: String, thread: String? = nil, at: Int64 = Store.now(), expiresInMs: Int64 = 0) throws -> NetPayload {
            var ev = NetEvent(chatId: chat, eventId: id, sender: Self.annaId, at: at)
            var m = MessagePayload(id: id, sentAt: at, text: "Hallo \(id)")
            m.thread = thread
            m.expiresInMs = expiresInMs
            ev.inner = try Payload.message(m).encode()
            return .event(ev)
        }
        let (phone, bridge, dm, _) = try await paired(features: [])
        let chat = NetIds.chat(bridge.key, dm.chatId), store = phone.core.store
        await phone.core.setOpenChat(chat)
        try await bridgeSends(bridge, phone, [try incoming(dm.chatId, "$a"), try incoming(dm.chatId, "$b")])
        await phone.core.flushLiveReads()
        let along = reads(try await deliver(phone, bridge, open: false))
        XCTAssertEqual(along.map(\.eventId), ["$b"], "einmal, bis zur neuesten")
        // Eine Antwort im Thread liest erst, wer ihn öffnet.
        try await bridgeSends(bridge, phone, [try incoming(dm.chatId, "$t", thread: "$a")])
        await phone.core.flushLiveReads()
        XCTAssertEqual(store.message("$t", chat: chat)?.read, false)
        let silent = reads(try await deliver(phone, bridge, open: false))
        XCTAssertEqual(silent, [])
        await phone.core.markThreadRead(chat: chat, root: "$a")
        let inThread = reads(try await deliver(phone, bridge, open: false))
        XCTAssertEqual(inThread.map(\.eventId), ["$t"])
        // Am Handy bis „$c“ gelesen: Die Antwort im Thread bleibt offen, bis auch sie gelesen ist.
        await phone.core.setOpenChat(nil)
        try await bridgeSends(bridge, phone, [try incoming(dm.chatId, "$u", thread: "$a"), try incoming(dm.chatId, "$c")])
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: dm.chatId, reader: Self.owner, upTo: "$c"))])
        XCTAssertEqual(store.message("$c", chat: chat)?.read, true)
        XCTAssertEqual(store.message("$u", chat: chat)?.read, false)
        try await bridgeSends(bridge, phone, [.receipt(NetReceipt(chatId: dm.chatId, reader: Self.owner, upTo: "$u"))])
        XCTAssertEqual(store.message("$u", chat: chat)?.read, true)
        // Selbstlöschende zählen ab ihrer eigenen Zeit.
        let old = Store.now() - 3_600_000
        try await bridgeSends(bridge, phone, [try incoming(dm.chatId, "$weg", at: old, expiresInMs: 60_000), try incoming(dm.chatId, "$noch", at: old, expiresInMs: 7_200_000)])
        XCTAssertNil(store.message("$weg", chat: chat))
        XCTAssertEqual(store.message("$noch", chat: chat)?.expiresAt, old + 7_200_000)
    }

    func testReadReceiptsOffTellTheNetworkNothing() async throws {
        func incoming(_ chat: String, _ id: String) throws -> NetPayload {
            var ev = NetEvent(chatId: chat, eventId: id, sender: Self.annaId, at: Store.now())
            ev.inner = try Payload.message(MessagePayload(id: id, sentAt: ev.at, text: "Hallo")).encode()
            return .event(ev)
        }
        // Ein Gateway ohne readmirror.v1 nähme jedes „gelesen“ als echtes: ohne eigene Lesebestätigungen erfährt es nichts.
        let old = try await paired(features: [])
        try await bridgeSends(old.bridge, old.phone, [try incoming(old.dm.chatId, "$e1")])
        await setReadReceipts(old.phone, false)
        await old.phone.core.markRead(chat: NetIds.chat(old.bridge.key, old.dm.chatId))
        let none = reads(try await deliver(old.phone, old.bridge, open: false))
        XCTAssertEqual(none, [])
        // Mit readmirror.v1: nur an die eigenen Geräte.
        let new = try await paired(features: ["readmirror.v1"])
        try await bridgeSends(new.bridge, new.phone, [try incoming(new.dm.chatId, "$e1")])
        await setReadReceipts(new.phone, false)
        await new.phone.core.markRead(chat: NetIds.chat(new.bridge.key, new.dm.chatId))
        let mirrored = reads(try await deliver(new.phone, new.bridge, open: false))
        XCTAssertEqual(mirrored.map(\.eventId), ["$e1"])
        XCTAssertEqual(mirrored.map(\.mirrorOnly), [true])
    }

    func testPlayedInTheNetwork() async throws {
        let (phone, bridge, dm, _) = try await paired(features: ["played.v1"])
        let chat = NetIds.chat(bridge.key, dm.chatId)
        var ev = NetEvent(chatId: dm.chatId, eventId: "$v1", sender: Self.annaId, at: Store.now())
        var payload = MessagePayload(id: "$v1", sentAt: ev.at, text: "")
        payload.media.audio = ogg
        payload.media.audioDurationMs = 3000
        payload.media.waveform = Data([1, 2, 3])
        ev.inner = try Payload.message(payload).encode()
        try await bridgeSends(bridge, phone, [.event(ev)])
        let heard = try XCTUnwrap(phone.core.store.message("$v1", chat: chat))
        await phone.core.markPlayed(heard)
        let sent = reads(try await deliver(phone, bridge, open: false))
        XCTAssertEqual(sent.map(\.eventId), ["$v1"])
        XCTAssertEqual(sent.map(\.played), [true])
        XCTAssertEqual(phone.core.store.message("$v1", chat: chat)?.media?.opened, true)

        // Anna spielt die eigene ab: steht an der Nachricht und in der Info.
        let own = try await phone.core.sendVoice(VoiceAudio.Recording(ogg: ogg, durationMs: 3000, waveform: Data([1, 2, 3])), to: chat)
        try await deliver(phone, bridge, open: false)
        try await bridgeSends(bridge, phone, [.ack(NetAck(chatId: dm.chatId, ok: true, txn: own, eventId: "$v2"))])
        var played = NetReceipt(chatId: dm.chatId, reader: Self.annaId, upTo: "$v2")
        played.played = true
        try await bridgeSends(bridge, phone, [.receipt(played)])
        let m = try XCTUnwrap(phone.core.store.message(own, chat: chat))
        XCTAssertEqual(m.media?.opened, true)
        let info = await phone.core.netReceiptInfo(m)
        XCTAssertGreaterThan(try XCTUnwrap(info).openedAt, 0)
    }

    func testOpenedInGroupsGoesToTheSenderOnly() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob"), carol = try await peer("Carol")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        _ = await alice.core.ensureContact(carol.key, name: "Carol")
        let id = try await alice.core.createGroup(name: "Team", members: [bob.key, carol.key])
        try await deliver(alice, bob)
        try await deliver(alice, carol)
        let voice = try await alice.core.sendVoice(VoiceAudio.Recording(ogg: ogg, durationMs: 3000, waveform: Data([1, 2, 3])), to: id)
        try await deliver(alice, bob)
        try await deliver(alice, carol)
        func played(_ p: Peer) async throws -> [Payload] {
            await p.core.markPlayed(try XCTUnwrap(p.core.store.message(voice, chat: id)))
            return try await deliver(p, alice)
        }
        func openedCount(_ list: [Payload]) -> Int { list.filter { if case .media(.opened) = $0 { return true } else { return false } }.count }
        let fromBob = try await played(bob)
        XCTAssertEqual(openedCount(fromBob), 1)
        XCTAssertEqual(alice.core.store.message(voice, chat: id)?.media?.opened, false, "erst, wenn alle sie gehört haben")
        XCTAssertGreaterThan(alice.core.store.receipts(chat: id, messageId: voice).first { $0.peer == bob.key }?.openedAt ?? 0, 0)
        let toCarol = try await deliver(bob, carol)
        XCTAssertEqual(openedCount(toCarol), 0)
        _ = try await played(carol)
        XCTAssertEqual(alice.core.store.message(voice, chat: id)?.media?.opened, true)
    }

    func testOwnViewOnceIsDroppedAfterTwoWeeks() async throws {
        let alice = try await peer("Alice"), bob = try await peer("Bob")
        _ = await alice.core.ensureContact(bob.key, name: "Bob")
        let once = try await alice.core.sendViewOncePhoto(jpeg: Data([0xff, 0xd8, 0xff, 0xe0, 0, 16, 74, 70, 73, 70]), width: 4, height: 3, to: bob.key)
        XCTAssertNotNil(alice.core.store.attachment(chat: bob.key, id: once, kind: "once"))
        await alice.core.sweepOwnViewOnce(now: Store.now() + 13 * day)
        XCTAssertNotNil(alice.core.store.attachment(chat: bob.key, id: once, kind: "once"))
        await alice.core.sweepOwnViewOnce(now: Store.now() + 15 * day)
        XCTAssertNil(alice.core.store.attachment(chat: bob.key, id: once, kind: "once"))
        XCTAssertEqual(alice.core.store.message(once, chat: bob.key)?.media?.opened, true)
    }
}
