import CryptoKit
import XCTest
@testable import MeshUpCore

/// Umschläge, Inhalte (CBOR wie kotlinx), Hello, Signal-Frames, SecureLink und Kontaktkarten Byte für Byte wie die App –
/// gegen relay/test/vectors/kotlin.json (GatewayVectorsTest.kt) und Vectors/kotlin-extra.json (IosExtraVectorsTest.kt, ios/tools/vectors/gen.sh).
final class ProtocolVectorTests: XCTestCase {

    func testEnvelopesSealByteForByteLikeEnvelopeKt() throws {
        for v in try Repo.kotlinVectors.list("envelopes") {
            let name = v.str("name")
            let sender = try keyPair(v.str("sender"))
            let recipient = try keyPair(v.str("recipient"))
            let sealed = try EnvelopeCrypto.seal(sender: sender, recipientKey: recipient.publicKey, payload: hex(v.str("payload")),
                                                 createdAt: v.int("createdAt"), ttlMs: v.int("ttl"), ephemeral: keyPair(v.str("ephemeral")))
            XCTAssertEqual(sealed.envelope.encode().hex, v.str("envelope"), name)
            XCTAssertEqual(sealed.ackSecret.hex, v.str("ackSecret"), name)
            XCTAssertEqual(sealed.envelope.id.hex, v.str("id"), name)
            XCTAssertEqual(EnvelopeCrypto.tagFor(recipient.publicKey).hex, v.str("tag"), name)
            XCTAssertEqual(EnvelopeCrypto.sealedSize(hex(v.str("payload")).count), Int(v.int("sealedSize")), name)
            let decoded = try Envelope.decode(hex(v.str("envelope")))
            XCTAssertTrue(EnvelopeCrypto.hasValidId(decoded))
            let opened = try EnvelopeCrypto.open(recipient, decoded)
            XCTAssertEqual(opened.payload.hex, v.str("payload"), name)
            XCTAssertEqual(opened.senderKey, sender.publicKey)
            XCTAssertEqual(opened.ackSecret.hex, v.str("ackSecret"))
            XCTAssertTrue(EnvelopeCrypto.verifyAck(decoded.ackHash, opened.ackSecret))
            // Falscher Empfänger, manipulierter Kopf.
            XCTAssertThrowsError(try EnvelopeCrypto.open(sender, decoded))
            var bad = hex(v.str("envelope"))
            bad[20] ^= 1
            XCTAssertThrowsError(try EnvelopeCrypto.open(recipient, Envelope.decode(bad)))
        }
    }

    /// Was der MVP schreibt, muss Byte für Byte so aussehen wie bei kotlinx – und was er liest, muss er richtig verstehen.
    func testPayloadsReadAndWriteLikeKotlinx() throws {
        let all = try Repo.kotlinVectors.list("payloads") + Repo.extraVectors.list("payloads")
        func vector(_ name: String) throws -> (Data, [String: Any]) {
            let v = try XCTUnwrap(all.first { $0.str("name") == name }, name)
            return (hex(v.str("hex")), v["json"] as? [String: Any] ?? [:])
        }
        func roundTrip(_ name: String, _ payload: Payload) throws {
            let (bytes, _) = try vector(name)
            XCTAssertEqual(try payload.encode().hex, bytes.hex, "\(name): schreiben")
            XCTAssertEqual(try Payload.decode(bytes), payload, "\(name): lesen")
        }
        let t0: Int64 = 1_791_090_200_000
        try roundTrip("msg-text", .message(MessagePayload(id: "$evt1:bridge.meshup.invalid", sentAt: t0, text: "Hallo 👋 – Grüße")))
        try roundTrip("msg-group", .message(MessagePayload(id: "m-g", sentAt: t0, text: "In der Gruppe", groupId: "6f1c3c1e-0000-4000-8000-000000000001")))
        try roundTrip("msg-reply", .message(MessagePayload(id: "0d6c1b2a-7f5e-4c3b-9a81-2f4e6d8c0b1a", sentAt: t0, text: "Antwort", replyTo: "m-1")))
        try roundTrip("msg-expiring", .message(MessagePayload(id: "a1", sentAt: t0 + 1, text: "Weg in einem Tag", expiresInMs: 86_400_000)))
        try roundTrip("read", .readReceipt(ids: ["m-1", "m-2"], at: t0 + 9))
        try roundTrip("delete", .delete(ids: ["m-1"]))
        try roundTrip("edit", .edit(id: "m-1", text: "Hallo (bearbeitet)", editedAt: t0 + 60_000))
        try roundTrip("seen", .lastSeen(at: t0))

        var profile = ProfilePayload(name: "Anna", version: 3, intro: true)
        profile.pushEndpoint = "https://push.example.org/upAbC?up=1"
        try roundTrip("profile", .profile(profile))
        var bridge = ProfilePayload(name: "WhatsApp-Bridge", version: 1)
        bridge.about = "Gateway"
        try roundTrip("profile-bridge", .profile(bridge))
        let hint = MailboxHint(node: "mesh-node1.3xd.eu:47480", id: Data(repeating: 1, count: 16), label: Data(repeating: 2, count: 16), token: Data(repeating: 3, count: 16))
        try roundTrip("profile-nodes-mailbox", .profile(ProfilePayload(name: "Anna", version: 5, intro: true, nodes: ["mesh-node1.3xd.eu:47480"], mailboxes: [hint])))
        var empty = ProfilePayload(name: "Bea", version: 1, nodes: [], mailboxes: [])
        empty.about = "Info"
        try roundTrip("profile-empty-lists", .profile(empty))
        try roundTrip("nodes-mailbox", .nodes(NodesPayload(nodes: ["mesh-node1.3xd.eu:47480"], version: 1234, mailboxes: [hint])))
        try roundTrip("nodes-plain", .nodes(NodesPayload(nodes: ["a.example:47480"], version: 99, mailboxes: nil)))
        try roundTrip("route-mailbox", .route([RouteInfo(envelope: Data(repeating: 7, count: 16), via: RouteInfo.Via.mailbox, hops: 2, ack: Data(repeating: 9, count: 32))]))
        try roundTrip("route-plain", .route([RouteInfo(envelope: Data(repeating: 7, count: 16), via: RouteInfo.Via.meshNode, hops: 4)]))

        // Phase 1: Antworten, Reaktionen, Bearbeiten, Umfragen, Linkvorschau, Threads, Anheften, Timer.
        try roundTrip("react", .reaction(messageId: "m-1", emoji: "👍", at: t0 + 1))
        try roundTrip("react-removed", .reaction(messageId: "m-1", emoji: "", at: t0 + 2))
        try roundTrip("vote", .vote(pollId: "m-full", choices: [0, 2], at: t0 + 3))
        try roundTrip("vote-retract", .vote(pollId: "p1", choices: [], at: t0 + 8))
        try roundTrip("timer", .timer(disappearingMs: 604_800_000, at: t0))
        try roundTrip("timer-off", .timer(disappearingMs: 0, at: t0 + 11))
        try roundTrip("pin", .pin(messageId: "m-1", durationMs: 86_400_000, at: t0 + 9))
        try roundTrip("unpin", .pin(messageId: "m-1", durationMs: 0, at: t0 + 10))
        try roundTrip("link", .addLinkPreview(id: "m-1", link: LinkPreview(url: "https://3dns.eu", title: "3DNS", description: "Dienste", image: Data([1, 0xfe, 3]))))
        try roundTrip("poll-close", .pollClose(pollId: "p1", closedAt: t0 + 7, votes: [PollVote(voter: Data(repeating: 5, count: 32), choices: [1], at: t0 + 6)]))
        try roundTrip("edit-mentions", .edit(id: "m-mn", text: "@Bea bitte", editedAt: t0 + 61_000, mentions: [Mention(id: "@whatsapp_lid-222:bridge.meshup.invalid", start: 0, length: 4)]))
        var poll = MessagePayload(id: "p1", sentAt: t0 + 2, text: "Pizza oder Pasta?")
        poll.poll = PollInfo(options: ["Pizza", "Pasta"], multiple: false, endsAt: t0 + 86_400_000)
        try roundTrip("msg-poll", .message(poll))
        var multi = MessagePayload(id: "p2", sentAt: t0 + 3, text: "Wann?")
        multi.poll = PollInfo(options: ["Mo", "Di", "Mi"])
        try roundTrip("msg-poll-multi", .message(multi))
        var forwarded = MessagePayload(id: "f1", sentAt: t0 + 4, text: "Weitergeleitet")
        forwarded.forwarded = true
        try roundTrip("msg-forwarded", .message(forwarded))
        var linked = MessagePayload(id: "l1", sentAt: t0 + 5, text: "Siehe https://3dns.eu")
        linked.link = LinkPreview(url: "https://3dns.eu", title: "3DNS")
        try roundTrip("msg-link-noimage", .message(linked))
        var preview = MessagePayload(id: "m-link", sentAt: t0 + 11, text: "Schau: 3dns.eu")
        preview.link = LinkPreview(url: "https://3dns.eu", title: "3DNS", description: "Dienste aus Pirna", image: Data([0xff, 0xd8, 0xff, 0xe0, 0, 16, 74, 70]))
        try roundTrip("msg-link", .message(preview))
        var threaded = MessagePayload(id: "t9", sentAt: t0 + 6, text: "Im Thread", replyTo: "root-1")
        threaded.thread = "root-1"
        threaded.replyFallback = true
        try roundTrip("msg-thread-ios", .message(threaded))
        var inThread = MessagePayload(id: "m-tr", sentAt: t0 + 14, text: "Genau", replyTo: "m-t1")
        inThread.thread = "m-root"
        try roundTrip("msg-thread-reply", .message(inThread))
        var mentioned = MessagePayload(id: "m-mn", sentAt: t0 + 12, text: "😀 @Anna und @alle", groupId: "6f1c3c1e-0000-4000-8000-000000000001")
        mentioned.mentions = [Mention(id: String(repeating: "ab", count: 32), start: 3, length: 5), Mention(id: Mention.all, start: 13, length: 5)]
        try roundTrip("msg-mentions", .message(mentioned))

        // Phase 2: Foto.
        var photo = MessagePayload(id: "img1", sentAt: t0 + 12, text: "Bildunterschrift")
        photo.image = Data([0xff, 0xd8, 0xff, 0xe0, 0, 16, 74, 70, 73, 70])
        photo.imageWidth = 640
        photo.imageHeight = 480
        try roundTrip("msg-image", .message(photo))

        // Nur lesen: Nachricht mit Foto, Sprachwellenform, Standort, Umfrage … – alles wird verstanden.
        let (full, fullJson) = try vector("msg-full")
        guard case .message(let m) = try Payload.decode(full) else { return XCTFail("msg-full") }
        XCTAssertEqual(m.id, fullJson.str("id"))
        XCTAssertEqual(m.text, "Wohin?")
        XCTAssertEqual(m.replyTo, "m-0")
        XCTAssertTrue(m.forwarded)
        XCTAssertEqual(m.expiresInMs, 86_400_000)
        XCTAssertEqual(m.unsupported, [])
        XCTAssertEqual(m.location?.accuracy, 4.5)
        XCTAssertEqual(m.image?.count, 8)
        XCTAssertEqual(m.poll?.options, ["Ja", "Nein", "Vielleicht"])
        XCTAssertEqual(m.poll?.multiple, false)
        // Mehrgeräte-Hülle: auspacken.
        let (md, _) = try vector("md")
        guard case .multiDevice(_, let inner, _) = try Payload.decode(md) else { return XCTFail("md") }
        XCTAssertNoThrow(try Payload.decode(inner))
        // Alles, was kotlinx schreibt, lässt sich lesen (bekannt oder als unbekannt) – nichts davon wirft.
        for v in all {
            XCTAssertNoThrow(try Payload.decode(hex(v.str("hex"))), v.str("name"))
        }
        guard case .net(.hello(let hello)) = try Payload.decode(vector("net-hello").0) else { return XCTFail("net-hello") }
        XCTAssertEqual(hello.networks.first?.id, "whatsapp")
    }

    func testUnknownFieldsAreSkipped() throws {
        var w = CBORWriter()
        w.startArray()
        w.text("read")
        w.startMap()
        w.text("ids")
        w.textList(["a"])
        w.text("neuesFeld")
        w.int(7)
        w.text("at")
        w.int(5)
        w.end()
        w.end()
        XCTAssertEqual(try Payload.decode(w.data), .readReceipt(ids: ["a"], at: 5))
        // Feste Längen (andere Kodierer) liest es genauso.
        var definite = Data([0x82, 0x64])
        definite.append(Data("read".utf8))
        definite.append(contentsOf: [0xa2, 0x63])
        definite.append(Data("ids".utf8))
        definite.append(contentsOf: [0x81, 0x61, 0x62, 0x62])
        definite.append(Data("at".utf8))
        definite.append(0x05)
        XCTAssertEqual(try Payload.decode(definite), .readReceipt(ids: ["b"], at: 5))
    }

    func testHelloAndSignalFramesLikeKotlinx() throws {
        let k = try Repo.kotlinVectors
        func bytes(_ list: String, _ name: String) throws -> Data {
            hex(try XCTUnwrap(k.list(list).first { $0.str("name") == name }).str("hex"))
        }
        var app = Hello(name: "Anna", about: "Hier")
        app.devices = 2
        app.features = 63
        XCTAssertEqual(app.encode(), try bytes("hellos", "hello-app"))
        XCTAssertEqual(try Hello.decode(bytes("hellos", "hello-app")), app)
        XCTAssertEqual(Hello(name: "WhatsApp-Bridge", about: "Gateway", relay: false, features: 7).encode(), try bytes("hellos", "hello-gateway"))
        XCTAssertEqual(Hello(name: "Alt").encode(), try bytes("hellos", "hello-old"))
        let secondary = try Hello.decode(bytes("hellos", "hello-secondary"))
        XCTAssertEqual(secondary.avatarHash?.count, 32)
        XCTAssertEqual(secondary.account?.count, 32)
        XCTAssertEqual(secondary.encode(), try bytes("hellos", "hello-secondary"))

        XCTAssertEqual(LinkProfile(name: "WhatsApp-Bridge").encode(), try bytes("frames", "link-profile"))
        let full = try LinkProfile.decode(bytes("frames", "link-profile-full"))
        XCTAssertEqual(full.pushEndpoint, "https://push.example.org/upAbC?up=1")
        XCTAssertEqual(TypingSignal(typing: true).encode(), try bytes("frames", "typing"))
        XCTAssertEqual(PresenceSignal(active: true, lastActiveAgoMs: 1234).encode(), try bytes("frames", "presence"))
        XCTAssertEqual(try PresenceSignal.decode(bytes("frames", "presence")), PresenceSignal(active: true, lastActiveAgoMs: 1234))

        let extra = try Repo.extraVectors.list("classes")
        func extraBytes(_ name: String) throws -> Data { hex(try XCTUnwrap(extra.first { $0.str("name") == name }).str("hex")) }
        XCTAssertEqual(Hello(name: "Dominic", relay: false, aboutHidden: true).encode(), try extraBytes("hello-ios"))
        XCTAssertEqual(AboutSignal(about: "Hier").encode(), try extraBytes("about"))
        XCTAssertEqual(AboutSignal(hidden: true).encode(), try extraBytes("about-hidden"))
        XCTAssertEqual(PresenceSignal(active: false).encode(), try extraBytes("presence-hidden"))
    }

    /// Handshake und Frames wie SecureLink.kt – über einen Speicher-Strom, mit den festen Ephemerals der Vektoren.
    func testSecureLinkMatchesKotlinWire() async throws {
        let v = try Repo.kotlinVectors.dict("secureLink")
        let (a, b) = MemoryStream.pair()
        let helloI = try Hello.decode(hex(v.str("helloInitiator")))
        let helloR = try Hello.decode(hex(v.str("helloResponder")))
        // Die Hellos der Vektoren schreibt der Swift-Kodierer Byte für Byte gleich.
        XCTAssertEqual(helloI.encode().hex, v.str("helloInitiator"))
        XCTAssertEqual(helloR.encode().hex, v.str("helloResponder"))
        let responderStatic = try keyPair(v.str("responderStatic"))
        let responderEphemeral = try keyPair(v.str("responderEphemeral"))
        async let responder = SecureLink.handshake(stream: b, identity: responderStatic, hello: helloR, initiator: false, ephemeral: responderEphemeral)
        let initiator = try await SecureLink.handshake(stream: a, identity: keyPair(v.str("initiatorStatic")), hello: helloI, initiator: true,
                                                       ephemeral: keyPair(v.str("initiatorEphemeral")))
        let resp = try await responder
        XCTAssertEqual(a.written.hex, v.str("initiatorWire"))
        XCTAssertEqual(b.written.hex, v.str("responderWire"))
        XCTAssertEqual(initiator.handshakeHash.hex, v.str("handshakeHash"))
        XCTAssertEqual(initiator.remoteHello, helloR)
        XCTAssertEqual(resp.remoteHello, helloI)
        XCTAssertEqual(resp.remoteKey, try keyPair(v.str("initiatorStatic")).publicKey)

        a.written = Data()
        for f in v.list("framesInitiator") {
            let before = a.written.count
            try initiator.send(UInt8(f.int("type")), hex(f.str("body")))
            XCTAssertEqual(a.written.bytes(before..<a.written.count).hex, f.str("wire"))
            let got = try await resp.receive()
            XCTAssertEqual(got.type, UInt8(f.int("type")))
            XCTAssertEqual(got.body.hex, f.str("body"))
        }
        // Großer Frame in zwei Stücken (über 60000 Byte), danach DONE.
        let responderFrames = v.list("framesResponder")
        var big = Data(count: 61000)
        for i in 0..<big.count { big[i] = UInt8(i % 251) }
        b.written = Data()
        try resp.send(UInt8(responderFrames[0].int("type")), big)
        XCTAssertEqual(b.written.count, Int(responderFrames[0].int("wireSize")))
        XCTAssertEqual(Data(SHA256.hash(data: b.written)).hex, responderFrames[0].str("wireSha256"))
        let gotBig = try await initiator.receive()
        XCTAssertEqual(gotBig.body, big)
        b.written = Data()
        try resp.send(FrameType.done, hex(responderFrames[1].str("body")))
        XCTAssertEqual(b.written.hex, responderFrames[1].str("wire"))
    }

    func testContactCardsLikeKotlin() throws {
        for v in try Repo.extraVectors.list("contactCards") {
            let card = ContactCard(key: v.str("key"), name: v.str("name"), nodes: v["nodes"] as! [String], follow: v["follow"] as? Bool ?? false)
            XCTAssertEqual(card.toUri(), v.str("uri"))
            let parsed = try XCTUnwrap(ContactCard.parse(v.str("uri")))
            XCTAssertEqual(parsed.key, card.key)
            XCTAssertEqual(parsed.name, card.name)
            XCTAssertEqual(parsed.nodes, NodeAddress.clean(card.nodes))
            XCTAssertEqual(parsed.follow, card.follow)
            XCTAssertEqual(ContactCard.find("Hallo!\n" + card.invitation() + "\nGruß")?.key, card.key)
        }
        XCTAssertNil(ContactCard.parse("meshup://add?k=abc&n=x"))
        XCTAssertNil(ContactCard.parse("https://example.com"))
        XCTAssertNil(ContactCard.find("kein Link hier"))
        // Wie ContactCardTest.kt: ungültige Nodes fallen weg, die Karte bleibt gültig.
        let key = KeyPair.generate().publicHex
        let broken = ContactCard(key: key, name: "Anna").toUri() + "&r=127.0.0.1%2Cnode.example"
        XCTAssertEqual(ContactCard.parse(broken)?.nodes, ["node.example:47480"])
        XCTAssertEqual(ContactCard(key: key, name: "Anna", nodes: ["localhost"]).toUri(), ContactCard(key: key, name: "Anna").toUri())
    }

    func testNodeAddressesLikeNodeHints() {
        XCTAssertEqual(NodeAddress.normalize("Mesh-Node1.3xd.EU."), "mesh-node1.3xd.eu:47480")
        XCTAssertEqual(NodeAddress.normalize("[2001:db8::1]:47480"), "[2001:db8:0:0:0:0:0:1]:47480")
        XCTAssertEqual(NodeAddress.normalize("192.0.2.4:9"), "192.0.2.4:9")
        XCTAssertNil(NodeAddress.normalize("127.0.0.1:47480"))
        XCTAssertNil(NodeAddress.normalize("[::1]:47480"))
        XCTAssertNil(NodeAddress.normalize("[fe80::1]:47480"))
        XCTAssertNil(NodeAddress.normalize("localhost"))
        XCTAssertNil(NodeAddress.normalize("host:99999"))
        XCTAssertEqual(NodeAddress.normalize("127.0.0.1:47480", allowLocal: true), "127.0.0.1:47480")
        XCTAssertEqual(NodeAddress.clean(["a.example", "a.example:47480", "b.example", "c.example", "d.example"]),
                       ["a.example:47480", "b.example:47480", "c.example:47480"])
    }
}

/// Zwei verbundene Speicher-Ströme für Tests; [written] hält, was diese Seite geschrieben hat.
final class MemoryStream: ByteStream, @unchecked Sendable {
    let description = "Speicher"
    private let lock = NSLock()
    private var inbox = Data()
    private var waiter: CheckedContinuation<Void, Never>?
    private var closed = false
    weak var peer: MemoryStream?
    var written = Data()

    static func pair() -> (MemoryStream, MemoryStream) {
        let a = MemoryStream()
        let b = MemoryStream()
        a.peer = b
        b.peer = a
        return (a, b)
    }

    func send(_ data: Data) {
        lock.withLock { written.append(data) }
        peer?.deliver(data)
    }

    private func deliver(_ data: Data) {
        let w: CheckedContinuation<Void, Never>? = lock.withLock {
            inbox.append(data)
            defer { waiter = nil }
            return waiter
        }
        w?.resume()
    }

    func read(exactly count: Int) async throws -> Data {
        while true {
            let ready: Data?? = lock.withLock {
                if inbox.count >= count {
                    let out = Data(inbox.prefix(count))
                    inbox.removeFirst(count)
                    return .some(out)
                }
                return closed ? .some(nil) : nil
            }
            if let ready {
                guard let data = ready else { throw StreamClosed() }
                return data
            }
            await withCheckedContinuation { (c: CheckedContinuation<Void, Never>) in
                let resumeNow: Bool = lock.withLock {
                    if inbox.count >= count || closed { return true }
                    waiter = c
                    return false
                }
                if resumeNow { c.resume() }
            }
        }
    }

    func close() {
        let w: CheckedContinuation<Void, Never>? = lock.withLock {
            closed = true
            defer { waiter = nil }
            return waiter
        }
        w?.resume()
    }
}
