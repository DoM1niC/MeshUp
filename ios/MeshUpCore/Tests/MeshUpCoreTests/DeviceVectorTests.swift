import Foundation
import XCTest
@testable import MeshUpCore

/// Mehrgeräte (IosDevicesVectorsTest.kt): eigene Geräteliste wie die App signieren, Abgleich-Inhalte, GAP-Antwort, Gruppenstände
/// von Zweitgeräten – und der Messenger: eigene Liste, Umschläge je Gerät, Haken je Konto, Hülle „mdd“ mit Liste.
final class DeviceVectorTests: XCTestCase {
    private var vectors: [String: Any] {
        get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-devices.json") }
    }

    private func fill(_ n: Int, _ v: UInt8) -> Data { Data(repeating: v, count: n) }

    private func core(_ keys: KeyPair = KeyPair.generate()) throws -> Messenger {
        try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
    }

    // ---------------------------------------------------------------- Formate

    func testDeviceListIsSignedLikeApp() throws {
        let v = try vectors
        let account = try KeyPair.fromPrivate(fill(32, 0x11))
        let tablet = try KeyPair.fromPrivate(fill(32, 0x12))
        XCTAssertEqual(account.publicKey.hex, v.str("account"))
        XCTAssertEqual(tablet.publicKey.hex, v.str("tablet"))
        let at = v.int("issuedAt")
        let random = hex(v.str("random"))
        let list = v.dict("list")
        let proof = try DeviceListBody.proof(deviceKeys: tablet, account: account.publicKey, random: random)
        XCTAssertEqual(proof.hex, list.str("proof"))
        // Absichtlich unsortiert: kanonisch sortiert die Kodierung.
        let body = DeviceListBody(account: account.publicKey, version: 5, issuedAt: at, devices: [
            .init(key: account.publicKey, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: at - 5000),
            .init(key: tablet.publicKey, kind: DeviceListBody.tablet, flags: 0, addedAt: at - 1000, proof: proof),
        ], revoked: [fill(32, 0x44), fill(32, 0x01)])
        let bytes = body.encode()
        XCTAssertEqual(bytes.hex, list.str("body"))
        // Gelesen kommt die kanonische Reihenfolge zurück.
        let roundTrip = try DeviceListBody.decode(bytes)
        XCTAssertEqual(roundTrip.encode(), bytes)
        XCTAssertEqual(roundTrip.devices.sorted { $0.key.hex < $1.key.hex }, body.devices.sorted { $0.key.hex < $1.key.hex })
        let sig = try DeviceListBody.sign(bytes, accountKeys: account, random: random)
        XCTAssertEqual(sig.hex, list.str("sig"))
        XCTAssertEqual(DeviceListFrame.encode(body: bytes, sig: sig).hex, list.str("frame"))
        let decoded = try XCTUnwrap(DeviceListFrame.decode(hex(list.str("frame"))))
        XCTAssertEqual(decoded.body, bytes)
        let checked = try DeviceListRules.check(account: account.publicKey.hex, body: bytes, sig: sig).get()
        XCTAssertEqual(checked.devices.count, 2)
        XCTAssertEqual(checked.revoked.count, 2)
    }

    func testOwnSyncPayloadsMatchApp() throws {
        let v = try vectors
        let bea = try KeyPair.fromPrivate(Data((0..<32).map { UInt8($0 + 0x21) })).publicKey.hex
        let account = v.str("account"), tablet = v.str("tablet")
        let at = v.int("issuedAt")
        let expected: [String: Payload] = [
            "own-full": .device(.own(OwnPayload(chat: bea, inner: Data([1, 2, 3]), mirror: false, relay: [bea], tag: "m-1", ttl: 3_600_000,
                                                push: "https://push.example/a", broadcast: .init(list: "bl-1", master: "m-0")))),
            "own-plain": .device(.own(OwnPayload(chat: nil, inner: Data([9])))),
            "bridged": .device(.bridged(from: bea, device: tablet, inner: Data([4, 5]), features: 3, quiet: true)),
            "bridged-plain": .device(.bridged(from: bea, device: bea, inner: Data([6]))),
            "delete-me": .device(.deleteMe(ids: ["a", "b"])),
            "own-receipt": .device(.ownReceipt(OwnReceipt(ids: ["m-1"], recipient: bea, delivered: at, read: at + 5))),
            "own-receipt-plain": .device(.ownReceipt(OwnReceipt(ids: ["m-2"], recipient: bea))),
            "own-receipts": .device(.ownReceipts([OwnReceipt(ids: ["m-1"], recipient: bea, read: at),
                                                  OwnReceipt(ids: ["m-3", "m-4"], recipient: account, delivered: at)])),
            "own-contact": .device(.ownContact(OwnContact(key: bea, at: at, saved: true, alias: "Bea B.", blocked: false, verified: true, name: "Bea"))),
            "own-contact-plain": .device(.ownContact(OwnContact(key: bea, at: at))),
            "own-chat": .device(.ownChat(OwnChat(chat: bea, at: at, pinned: true, muted: false, favorite: true, cleared: at - 1, upTo: "m-9",
                                                 deleted: true, locked: true, archived: false))),
            "own-settings": .device(.ownSettings([OwnSetting(key: "readReceipts", value: "0", at: at), OwnSetting(key: "lastSeenVisibility", value: "2", at: at + 1)])),
            "own-call": .device(.ownCall(OwnCall(id: "c-1", peer: bea, outgoing: true, startedAt: at, durationSec: 61, status: 0, video: true,
                                                 groupId: GroupStateCodec.groupId(founder: hex(account), nonce: fill(16, 0x22))))),
            "own-call-plain": .device(.ownCall(OwnCall(id: "c-2", peer: bea, outgoing: false, startedAt: at, status: 1))),
            "own-call-delete": .device(.ownCallDelete(ids: ["c-1"], upTo: at)),
            "own-call-delete-plain": .device(.ownCallDelete(ids: [], upTo: 0)),
            "devices-leave": .device(.deviceLeave(at: at)),
        ]
        var seen = 0
        for c in v.list("payloads") {
            let name = c.str("name")
            if name == "own-chat-plain" {
                guard case .device(.ownChat(let chat)) = try Payload.decode(hex(c.str("hex"))) else { return XCTFail(name) }
                XCTAssertEqual(chat.archived, true)
                XCTAssertNil(chat.pinned)
                XCTAssertEqual(try Payload.device(.ownChat(chat)).encode().hex, c.str("hex"), name)
                continue
            }
            guard let payload = expected[name] else { continue }
            seen += 1
            XCTAssertEqual(try Payload.decode(hex(c.str("hex"))), payload, name)
            XCTAssertEqual(try payload.encode().hex, c.str("hex"), name)
        }
        XCTAssertEqual(seen, expected.count)
    }

    func testGapRoundIsDeclinedWithBusy() throws {
        let gap = Dictionary(uniqueKeysWithValues: try vectors.list("gap").map { ($0.str("name"), $0.str("hex")) })
        let reply = try XCTUnwrap(Messenger.gapBusyReply(to: hex(try XCTUnwrap(gap["summary"]))))
        XCTAssertEqual(reply.hex, gap["busy"])
        XCTAssertNil(Messenger.gapBusyReply(to: hex(try XCTUnwrap(gap["busy"]))))
    }

    /// Ein Zweitgerät des Admins signiert mit mitgeschickter Liste: gilt (wie in der App); ohne Liste bzw. mit gesperrtem Gerät nicht.
    func testGroupStateSignedByAdminsDeviceIsAccepted() throws {
        let v = try vectors
        let payloads = Dictionary(uniqueKeysWithValues: v.list("payloads").map { ($0.str("name"), $0.str("hex")) })
        guard case .group(.update(let u)) = try Payload.decode(hex(try XCTUnwrap(payloads["group-device-signed"]))) else { return XCTFail("kein Stand") }
        XCTAssertEqual(u.auth?.signer?.hex, v.str("tablet"))
        XCTAssertEqual(u.auth?.lists.count, 1)
        XCTAssertEqual(GroupAuth.verify(u, chain: true), .valid(by: v.str("account"), chained: true))
        XCTAssertFalse(GroupAuth.verify(u, chain: true, isRevokedDevice: { $0 == v.str("tablet") }).isValid)
        var bare = u
        bare.auth?.lists = []
        XCTAssertEqual(GroupAuth.verify(bare, chain: true), .invalid("Gerät gehört nicht zum Admin"))

        guard case .group(.moderation(let m)) = try Payload.decode(hex(try XCTUnwrap(payloads["groupmod-device-signed"]))) else { return XCTFail("keine Moderation") }
        XCTAssertEqual(GroupAuth.verifyModeration(m), .valid(by: v.str("account"), chained: false))
        var noList = m
        noList.lists = []
        XCTAssertEqual(GroupAuth.verifyModeration(noList), .invalid("Gerät gehört nicht zum Moderator"))
    }

    // ---------------------------------------------------------------- Messenger

    /// Eigene Liste beim Start: Version 1 mit nur diesem Gerät als Hauptgerät; das Hello nennt Version und Fähigkeiten.
    func testOwnListAndHello() async throws {
        let m = try core()
        await m.ensureOwnList()
        let list = try XCTUnwrap(m.store.deviceList(m.myKey))
        XCTAssertEqual(list.version, 1)
        XCTAssertEqual(list.devices.map(\.key), [m.myKey])
        XCTAssertTrue(list.devices[0].primary)
        let hello = await m.currentHello()
        XCTAssertEqual(hello.devices, 1)
        XCTAssertEqual(hello.features & 3, 3)
        XCTAssertEqual(hello.features & 4, 4, "Abgleich eigener Geräte (wie Android: immer genannt)")
        XCTAssertEqual(hello.features & 24, 24, "Anrufe auf allen Geräten und Pseudonyme auf allen eigenen Geräten (FEATURE_DEVICE_CALLS, FEATURE_DEVICE_GROUPS)")
        XCTAssertNil(hello.account)
        // Nochmal: bleibt.
        await m.ensureOwnList()
        XCTAssertEqual(m.store.deviceListVersion(m.myKey), 1)
        // Nach einem Backup (Übernahme): Version über alles Bekannte hinaus.
        m.store.setSetting("devices.takeover", "1")
        let before = Store.now() / 1000
        await m.ensureOwnList()
        XCTAssertGreaterThanOrEqual(m.store.deviceListVersion(m.myKey), before)
        XCTAssertNil(m.store.setting("devices.takeover"))
    }

    /// Kontakt mit Tablet: Nachricht geht als „md“ an beide Geräte, dazu einmal die eigene Liste; ein Haken reicht fürs Konto.
    func testContentGoesToEveryDeviceOfAContact() async throws {
        let me = try core()
        await me.ensureOwnList()
        let anna = KeyPair.generate(), tablet = KeyPair.generate()
        me.store.upsert(Contact(key: anna.publicKey.hex, name: "Anna", saved: true, createdAt: 1))
        let now = Store.now()
        let proof = try DeviceListBody.proof(deviceKeys: tablet, account: anna.publicKey)
        let body = DeviceListBody(account: anna.publicKey, version: 2, issuedAt: now, devices: [
            .init(key: anna.publicKey, kind: 1, flags: 1, addedAt: now), .init(key: tablet.publicKey, kind: 2, flags: 0, addedAt: now, proof: proof),
        ]).encode()
        let accepted = await me.receiveDeviceList(from: anna.publicKey.hex, body: body, sig: try DeviceListBody.sign(body, accountKeys: anna))
        XCTAssertTrue(accepted)

        let id = try await me.send(OutgoingMessage(text: "Hallo"), to: anna.publicKey.hex)
        var payloads = [String: [Payload]]()
        for (keys, key) in [(anna, anna.publicKey.hex), (tablet, tablet.publicKey.hex)] {
            for e in me.store.mailboxCandidates(recipient: key, now: Store.now()) {
                let opened = try EnvelopeCrypto.open(keys, try Envelope.decode(e.data))
                payloads[key, default: []].append(try Payload.decode(opened.payload))
            }
        }
        for key in [anna.publicKey.hex, tablet.publicKey.hex] {
            let md = try XCTUnwrap(payloads[key]?.first { if case .multiDevice = $0 { return true }; return false }, key)
            guard case .multiDevice(let version, let inner, let features) = md, case .message(let msg) = try Payload.decode(inner) else { return XCTFail() }
            XCTAssertEqual(version, 2)
            XCTAssertEqual(msg.text, "Hallo")
            XCTAssertEqual(features & 3, 3)
        }
        // Die eigene Liste geht einmal ans Konto (nicht je Gerät).
        XCTAssertEqual(payloads[anna.publicKey.hex]?.filter { if case .device(.deviceList) = $0 { return true }; return false }.count, 1)
        XCTAssertNil(payloads[tablet.publicKey.hex]?.first { if case .device(.deviceList) = $0 { return true }; return false })

        // Zugestellt an das Tablet: Haken im Chat mit Anna.
        let toTablet = try XCTUnwrap(me.store.mailboxCandidates(recipient: tablet.publicKey.hex, now: Store.now()).first)
        await me.envelopeDelivered(toTablet)
        XCTAssertEqual(me.store.messages(chat: anna.publicKey.hex).first { $0.id == id }?.status, .delivered)
        // Die Liste gilt als bestätigt, sobald ihr Umschlag zugestellt ist.
        let share = me.store.deviceListShare(anna.publicKey.hex)
        let listEnvelope = try XCTUnwrap(share.envelope.flatMap { me.store.envelope($0) })
        await me.envelopeDelivered(listEnvelope)
        XCTAssertEqual(me.store.deviceListShare(anna.publicKey.hex).acked, 1)
    }

    /// Zweitgerät eines Kontakts schreibt mit angehängter Liste („mdd“): Liste übernommen, Nachricht im Chat des Kontos,
    /// Postfächer und Push gehören dem Gerät; ein später entferntes Gerät schreibt nicht mehr.
    func testFromDeviceWithAttachedList() async throws {
        let me = try core()
        let anna = KeyPair.generate(), tablet = KeyPair.generate()
        me.store.upsert(Contact(key: anna.publicKey.hex, name: "Anna", saved: true, createdAt: 1))
        let now = Store.now()
        func list(_ version: Int64, withTablet: Bool) throws -> (Data, Data) {
            var devices: [DeviceListBody.Entry] = [.init(key: anna.publicKey, kind: 1, flags: 1, addedAt: now)]
            if withTablet { devices.append(.init(key: tablet.publicKey, kind: 2, flags: 0, addedAt: now, proof: try DeviceListBody.proof(deviceKeys: tablet, account: anna.publicKey))) }
            let body = DeviceListBody(account: anna.publicKey, version: version, issuedAt: now, devices: devices, revoked: withTablet ? [] : [tablet.publicKey]).encode()
            return (body, try DeviceListBody.sign(body, accountKeys: anna))
        }
        let arrival = EnvelopeArrival(envelopeId: "00", via: .relay, fromSender: true, hops: 0, expiresAt: 0, mailbox: false, ack: nil)
        let (b2, s2) = try list(2, withTablet: true)
        let inner = try Payload.message(MessagePayload(id: "t-1", sentAt: now, text: "vom Tablet")).encode()
        let mdd = try Payload.device(.fromDevice(listVersion: 0, inner: inner, senderVersion: 2, listBody: b2, listSig: s2, push: "https://push.example/t", features: 15)).encode()
        try await me.envelopeOpened(sender: tablet.publicKey.hex, payload: mdd, arrival: arrival)
        XCTAssertEqual(me.store.messages(chat: anna.publicKey.hex).map(\.text), ["vom Tablet"])
        XCTAssertEqual(me.store.deviceHint(tablet.publicKey.hex)?.push, "https://push.example/t")
        let features = await me.peerFeatures(anna.publicKey.hex)
        XCTAssertEqual(features & 3, 3)
        // Profil vom Tablet: Push-Adresse nicht fürs Konto.
        var profile = ProfilePayload(name: "Anna T.", version: now)
        profile.pushEndpoint = "https://push.example/falsch"
        profile.nodes = ["node.example:47480"]
        let pInner = try Payload.profile(profile).encode()
        try await me.envelopeOpened(sender: tablet.publicKey.hex, payload: try Payload.device(.fromDevice(listVersion: 0, inner: pInner, senderVersion: 2)).encode(), arrival: arrival)
        XCTAssertNotEqual(me.store.peerProfile(anna.publicKey.hex).pushEndpoint, "https://push.example/falsch")
        XCTAssertEqual(me.store.deviceHint(tablet.publicKey.hex)?.nodes, ["node.example:47480"])

        // Liste 3 ohne Tablet: danach zählt nichts mehr von ihm, auch nicht ohne Hülle.
        let (b3, s3) = try list(3, withTablet: false)
        let accepted3 = await me.receiveDeviceList(from: anna.publicKey.hex, body: b3, sig: s3)
        XCTAssertTrue(accepted3)
        XCTAssertTrue(me.store.isRevokedDevice(tablet.publicKey.hex))
        let late = try Payload.message(MessagePayload(id: "t-2", sentAt: now, text: "zu spät")).encode()
        try await me.envelopeOpened(sender: tablet.publicKey.hex, payload: try Payload.device(.fromDevice(listVersion: 0, inner: late, senderVersion: 2)).encode(), arrival: arrival)
        try await me.envelopeOpened(sender: tablet.publicKey.hex, payload: late, arrival: arrival)
        XCTAssertEqual(me.store.messages(chat: anna.publicKey.hex).map(\.text), ["vom Tablet"])
    }

    /// Eigene Liste mit einem zweiten Gerät (Kopplung) – Vectors/ios-devices.json für IosDevicesVectorsTest.kt
    /// (MESHUP_WRITE_IOS_VECTORS=1 schreibt sie neu); sonst prüft der Test die eingecheckte Datei mit dem Core.
    func testIosListForAndroid() async throws {
        let url = Repo.root.appendingPathComponent("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/ios-devices.json")
        if ProcessInfo.processInfo.environment["MESHUP_WRITE_IOS_VECTORS"] == "1" {
            let m = try core(try KeyPair.fromPrivate(fill(32, 0x31)))
            await m.ensureOwnList()
            let tablet = try KeyPair.fromPrivate(fill(32, 0x32))
            let proof = try DeviceListBody.proof(deviceKeys: tablet, account: hex(m.myKey))
            let added = await m.addOwnDevice(key: tablet.publicKey, kind: DeviceListBody.tablet, proof: proof)
            let list = try XCTUnwrap(added)
            let json: [String: Any] = [
                "account": m.myKey, "version": list.version, "devices": list.devices.count,
                "list": ["body": list.body.hex, "sig": list.sig.hex, "frame": DeviceListFrame.encode(body: list.body, sig: list.sig).hex],
            ]
            try JSONSerialization.data(withJSONObject: json, options: [.prettyPrinted, .sortedKeys]).write(to: url)
        }
        guard let data = try? Data(contentsOf: url) else { throw XCTSkip("Vectors/ios-devices.json fehlt") }
        let o = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let list = o.dict("list")
        let checked = try DeviceListRules.check(account: o.str("account"), body: hex(list.str("body")), sig: hex(list.str("sig"))).get()
        XCTAssertEqual(checked.version, o.int("version"))
        XCTAssertEqual(Int64(checked.devices.count), o.int("devices"))
    }
}
