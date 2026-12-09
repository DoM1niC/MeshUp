import Foundation
import os
import XCTest
@testable import MeshUpCore

/// Anrufe über die eigene Bridge (FEATURE_NET_CALLS): ein iOS-Client als Telefon, ein zweiter spielt die Bridge – er koppelt
/// sich (net-*), meldet einen anrufbaren Einzelchat und beantwortet Anrufsignale von Hand. Über einen lokalen Mesh-Node: OFFER
/// mit Netz-Bezug, Klingeln, Annehmen, Ton zur Bridge, Auflegen, Verlauf aus dem NetCall-Ereignis, eingehender Anruf aus dem
/// Netz, Fehler aus dem Netz und ein Angebot der Bridge ohne Netz-Chat.
final class NetCallInteropTests: XCTestCase {
    private static let owner = "@a_00000000:bridge.meshup.invalid"
    private static let remoteChat = "!dm:bridge.meshup.invalid"
    private static let ghostId = "@whatsapp_4917012345:bridge.meshup.invalid"

    func testNetCallsThroughOwnBridge() async throws {
        let node = try JSPeer.start()
        defer { node.stop() }
        let port = try await node.waitFor("Node bereit") { $0.event == "ready" }.int("port")
        let phone = try await client("Dominic", port: port)
        let bridge = try await client("Bridge", port: port)
        defer { Task { await phone.stop(); await bridge.stop() } }
        let frames = SignalLog()
        await bridge.engine.setCallFrames { peer, _, type, body in frames.add(peer, type, body) }
        let events = NetEventsLog()
        await phone.callManager.setEvents { e in events.add(e) }
        try await bridge.addContact(await phone.contactCard())

        // Koppeln; die Bridge meldet sich mit call.v2 und einem Einzelchat, der Sprach- und Videoanrufe anbietet.
        let paired = await phone.pairBridge(link(bridge, port: port))
        XCTAssertEqual(paired, .sent)
        var hello = NetHello()
        hello.owner = Self.owner
        hello.features = ["call.v2"]
        hello.networks = [NetNetwork(id: "whatsapp", displayName: "WhatsApp")]
        var dm = NetChat(chatId: Self.remoteChat, network: "whatsapp", kind: "dm")
        dm.name = "Anna"
        dm.dmWith = Self.ghostId
        dm.caps = #"{"call":{"audio":true,"video":1}}"#
        var ghost = NetGhost(ghostId: Self.ghostId, network: "whatsapp")
        ghost.name = "Anna B."
        try await bridgeSends(bridge, phone, [.hello(hello), .chat(dm), .ghost(ghost)])
        let chatId = NetIds.chat(bridge.myKey, Self.remoteChat)
        try await eventually("anrufbar", timeout: 15) { await phone.netCallable(chatId) }
        let videoCallable = await phone.netVideoCallable(chatId)
        XCTAssertTrue(videoCallable)

        // Anrufen: OFFER an die Bridge mit Netz-Chat; sie klingelt und nimmt an.
        let callId = try await phone.callManager.startCall(chatId)
        let calling = await phone.callManager.state
        XCTAssertEqual(calling?.net?.bridgeKey, bridge.myKey)
        XCTAssertEqual(calling?.net?.label, "WhatsApp")
        XCTAssertEqual(calling?.chatId, chatId)
        XCTAssertEqual(calling?.name, "Anna")
        try await eventually("OFFER bei der Bridge", timeout: 15) { frames.signals.contains { $0.type == CallSignal.offer && $0.callId == callId } }
        let offer = try XCTUnwrap(frames.signals.first { $0.type == CallSignal.offer })
        XCTAssertEqual(offer.net?.chatId, Self.remoteChat)
        XCTAssertEqual(offer.net?.network, "whatsapp")
        XCTAssertTrue(offer.upgrade)
        await bridge.engine.sendFrame(to: phone.myKey, CallFrame.signal,
                                      CallSignal(callId: callId, type: CallSignal.ringing, net: NetCallRef(chatId: Self.remoteChat)).encode())
        try await eventually("klingelt im Netz") { await phone.callManager.state?.phase == .ringing }
        await bridge.engine.sendFrame(to: phone.myKey, CallFrame.signal,
                                      CallSignal(callId: callId, type: CallSignal.accept, net: NetCallRef(chatId: Self.remoteChat), upgrade: true).encode())
        try await eventually("verbunden") { await phone.callManager.state?.phase == .connected }
        let connected = await phone.callManager.state
        XCTAssertEqual(connected?.videoSwitch, .request, "Chat bietet Video an, die Bridge versteht den Wechsel")

        // Ton geht an die Bridge.
        try await eventually("Ton bei der Bridge") {
            var pcm = [Int16](repeating: 4000, count: CallAudioFormat.frame)
            for i in stride(from: 0, to: pcm.count, by: 2) { pcm[i] = -4000 }
            pcm.withUnsafeBufferPointer { phone.callManager.media.captured($0) }
            return frames.audio > 3
        }

        // Auflegen: END an die Bridge, mit Netz-Chat. Den Verlauf schreibt erst das NetCall-Ereignis.
        await phone.callManager.hangUp()
        try await eventually("END bei der Bridge") { frames.signals.contains { $0.type == CallSignal.end && $0.callId == callId } }
        let end = try XCTUnwrap(frames.signals.first { $0.type == CallSignal.end && $0.callId == callId })
        XCTAssertEqual(end.net?.chatId, Self.remoteChat)
        let noEntry = await phone.callLog()
        XCTAssertTrue(noEntry.isEmpty, "Netz-Anrufe trägt nur die Bridge ein")
        var ended = NetEvent(chatId: Self.remoteChat, eventId: "$call1", sender: Self.owner, at: Store.now())
        ended.network = "whatsapp"
        ended.call = try netCall(id: "wa-call-1", state: "ended", durationMs: 7000, here: true)
        try await bridgeSends(bridge, phone, [.event(ended)])
        let logId = NetIds.call(bridge.myKey, Self.remoteChat, "wa-call-1")
        try await eventually("Eintrag aus dem Netz") { await phone.callLog().contains { $0.id == logId } }
        let phoneLog = await phone.callLog()
        let entry = try XCTUnwrap(phoneLog.first { $0.id == logId })
        XCTAssertTrue(entry.outgoing)
        XCTAssertEqual(entry.durationSec, 7)
        XCTAssertEqual(entry.groupId, chatId)
        XCTAssertEqual(entry.status, .completed)
        let chatEntry = await phone.messages(chat: chatId).first { $0.id == "call-" + logId }
        XCTAssertEqual(chatEntry?.text, "netcall:ended:0:0:1:0:7")
        XCTAssertEqual(NetCallText.parse(chatEntry?.text ?? "")?.here, true)
        try await eventually("frei") { await phone.callManager.state == nil }

        // Anruf aus dem Netz: klingelt hier mit Namen und Netz; Ablehnen geht mit Netz-Chat zurück.
        let incomingId = UUID().uuidString.lowercased()
        await bridge.engine.sendFrame(to: phone.myKey, CallFrame.signal, CallSignal(
            callId: incomingId, type: CallSignal.offer,
            net: NetCallRef(chatId: Self.remoteChat, callId: "wa-call-2", sender: Self.ghostId, name: "Anna B.", network: "whatsapp"),
            upgrade: true).encode())
        try await eventually("klingelt hier") { await phone.callManager.state?.phase == .incoming }
        let incoming = await phone.callManager.state
        XCTAssertEqual(incoming?.callId, incomingId)
        XCTAssertEqual(incoming?.name, "Anna")
        XCTAssertEqual(incoming?.net?.label, "WhatsApp")
        XCTAssertEqual(incoming?.chatId, chatId)
        XCTAssertEqual(incoming?.peerKey, "x:\(bridge.myKey.prefix(8)):whatsapp:4917012345")
        try await eventually("RINGING mit Netz-Chat") {
            frames.signals.contains { $0.type == CallSignal.ringing && $0.callId == incomingId && $0.net?.chatId == Self.remoteChat }
        }
        await phone.callManager.decline()
        try await eventually("REJECT mit Netz-Chat") {
            frames.signals.contains { $0.type == CallSignal.reject && $0.callId == incomingId && $0.net?.chatId == Self.remoteChat }
        }
        try await eventually("frei") { await phone.callManager.state == nil }

        // Am Handy angenommen: der Anruf hier endet ohne „verpasst“.
        let phoneId = UUID().uuidString.lowercased()
        await bridge.engine.sendFrame(to: phone.myKey, CallFrame.signal, CallSignal(
            callId: phoneId, type: CallSignal.offer, net: NetCallRef(chatId: Self.remoteChat, network: "whatsapp")).encode())
        try await eventually("klingelt hier") { await phone.callManager.state?.callId == phoneId }
        await bridge.engine.sendFrame(to: phone.myKey, CallFrame.signal, CallSignal(
            callId: phoneId, type: CallSignal.end, reason: CallSignal.reasonElsewhere, net: NetCallRef(chatId: Self.remoteChat, where: "phone")).encode())
        try await eventually("am Handy angenommen") { await phone.callManager.state?.end == .answeredOnPhone }
        try await eventually("frei") { await phone.callManager.state == nil }

        // Fehler aus dem Netz: Privatsphäre-Einstellung des Gegenübers.
        let failedId = try await phone.callManager.startCall(chatId)
        try await eventually("OFFER") { frames.signals.contains { $0.type == CallSignal.offer && $0.callId == failedId } }
        await bridge.engine.sendFrame(to: phone.myKey, CallFrame.signal, CallSignal(
            callId: failedId, type: CallSignal.reject, reason: CallSignal.reasonNetFailed, net: NetCallRef(chatId: Self.remoteChat, error: "privacy")).encode())
        try await eventually("fehlgeschlagen") { await phone.callManager.state?.end == .netFailed("privacy") }
        try await eventually("frei") { await phone.callManager.state == nil }

        // Die Bridge ruft ohne Netz-Chat an: abgelehnt, es klingelt nicht.
        let bareId = UUID().uuidString.lowercased()
        await bridge.engine.sendFrame(to: phone.myKey, CallFrame.signal, CallSignal(callId: bareId, type: CallSignal.offer).encode())
        try await eventually("abgelehnt") { frames.signals.contains { $0.type == CallSignal.reject && $0.callId == bareId } }
        let none = await phone.callManager.state
        XCTAssertNil(none)
        do {
            _ = try await phone.callManager.startCall(bridge.myKey)
            XCTFail("Bridge angerufen")
        } catch let e as CallStartError {
            XCTAssertEqual(e, .bridgeContact)
        }

        // Verpasst im Netz: Benachrichtigung; danach „doch am Handy angenommen“ nimmt sie zurück.
        var missed = NetEvent(chatId: Self.remoteChat, eventId: "$call3", sender: Self.ghostId, at: Store.now())
        missed.network = "whatsapp"
        missed.call = try netCall(id: "wa-call-3", state: "missed")
        try await bridgeSends(bridge, phone, [.event(missed)])
        let missedId = NetIds.call(bridge.myKey, Self.remoteChat, "wa-call-3")
        try await eventually("verpasst gemeldet") { events.missed.contains(missedId) }
        let missedEntry = await phone.callLog().first { $0.id == missedId }
        XCTAssertEqual(missedEntry?.status, .missed)
        XCTAssertEqual(missedEntry?.unread, true)
        var later = missed
        later.eventId = "$call3b"
        later.call = try netCall(id: "wa-call-3", state: "accepted_elsewhere")
        try await bridgeSends(bridge, phone, [.event(later)])
        try await eventually("Benachrichtigung weg") { events.cleared.contains(chatId) }
        let cleared = await phone.callLog().first { $0.id == missedId }
        XCTAssertEqual(cleared?.status, .completed)
    }

    // ---------------------------------------------------------------- Hilfen

    private func client(_ name: String, port: Int64) async throws -> Messenger {
        let config = MessengerConfiguration(databasePath: nil, nodes: ["127.0.0.1:\(port)"], allowLocalNodes: true,
                                            mailbox: MailboxPolicy(contentDelay: 0, receiptDelay: 0, courierInterval: 0.5))
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: config)
        await m.setProfileName(name)
        await m.start()
        return m
    }

    private func link(_ bridge: Messenger, port: Int64) -> String {
        func b64(_ d: Data) -> String {
            d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        }
        return "meshup://bridge?k=\(b64(Data(hex: bridge.myKey)!))&s=\(b64(Crypto.randomBytes(16)))&a=127.0.0.1:\(port)&n=Bridge&v=1"
    }

    /// Die „Bridge“ schickt [payloads] über den Node an das Telefon.
    private func bridgeSends(_ bridge: Messenger, _ phone: Messenger, _ payloads: [NetPayload]) async throws {
        var ids = [String]()
        for p in payloads { ids.append(try await bridge.seal(.net(p), to: phone.myKey, messageId: nil)) }
        await bridge.engine.announce(ids)
    }

    private func netCall(id: String, state: String, durationMs: Int64 = 0, here: Bool = false) throws -> NetCall {
        var w = CBORWriter()
        w.startMap()
        w.field("id", id)
        w.field("state", state)
        w.intIfNotZero("durationMs", durationMs)
        w.trueOnly("here", here)
        w.end()
        return try NetCall(KotlinxObject(data: w.data, context: "NetCall"))
    }
}

private final class SignalLog: @unchecked Sendable {
    private let lock = OSAllocatedUnfairLock()
    private var list = [CallSignal]()
    private var audioFrames = 0
    func add(_ peer: String, _ type: UInt8, _ body: Data) {
        lock.withLockUnchecked {
            if type == CallFrame.signal, let s = try? CallSignal.decode(body) { list.append(s) }
            if type == CallFrame.audio { audioFrames += 1 }
        }
    }
    var signals: [CallSignal] { lock.withLockUnchecked { list } }
    var audio: Int { lock.withLockUnchecked { audioFrames } }
}

private final class NetEventsLog: @unchecked Sendable {
    private let lock = OSAllocatedUnfairLock()
    private var missedIds = [String]()
    private var clearedChats = [String]()
    func add(_ e: CallEvent) {
        lock.withLockUnchecked {
            switch e {
            case .missed(let entry, _): missedIds.append(entry.id)
            case .missedCleared(let chat): clearedChats.append(chat)
            default: break
            }
        }
    }
    var missed: [String] { lock.withLockUnchecked { missedIds } }
    var cleared: [String] { lock.withLockUnchecked { clearedChats } }
}
