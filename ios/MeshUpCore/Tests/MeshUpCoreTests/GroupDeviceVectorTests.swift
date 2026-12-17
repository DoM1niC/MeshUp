import Foundation
import XCTest
@testable import MeshUpCore

/// Gruppen- und Community-Stände und Moderationen eines Zweitgeräts (IosGroupDeviceVectorsTest.kt → Vectors/kotlin-group-device.json):
/// iOS signiert als Gerät (GroupAuth.Signer samt Liste) Byte für Byte wie die App, prüft die Stände der App und lehnt ab, was nicht
/// gilt. Andersherum schreibt [testIosDeviceSignaturesForAndroid] Vectors/ios-group-device.json, die die App prüft.
final class GroupDeviceVectorTests: XCTestCase {
    private var v: [String: Any] { get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-group-device.json") } }

    private func list(_ name: String) throws -> SignedDeviceList {
        let l = try v.dict("lists").dict(name)
        return SignedDeviceList(body: hex(l.str("body")), sig: hex(l.str("sig")))
    }

    private func update(_ hexString: String) throws -> GroupUpdate {
        guard case .group(.update(let u)) = try Payload.decode(hex(hexString)) else { throw ProtocolError("kein Gruppenstand") }
        return u
    }

    private func community(_ hexString: String) throws -> CommunityUpdate {
        guard case .community(.update(let c)) = try Payload.decode(hex(hexString)) else { throw ProtocolError("kein Community-Stand") }
        return c
    }

    private func moderation(_ hexString: String) throws -> GroupModeration {
        guard case .group(.moderation(let m)) = try Payload.decode(hex(hexString)) else { throw ProtocolError("keine Moderation") }
        return m
    }

    /// Wer signiert: Annas Tablet (mit Annas Liste), Bea bzw. Anna als Konto.
    private func signer(_ name: String) throws -> GroupAuth.Signer {
        let keys = try v.dict("keys")
        let anna = try keyPair(keys.str("anna"))
        switch name {
        case "tablet": return GroupAuth.Signer(by: anna.publicKey, keys: try keyPair(keys.str("tablet")), deviceList: try list("anna"))
        case "bea": return GroupAuth.Signer(keys: try keyPair(keys.str("bea")))
        default: return GroupAuth.Signer(keys: anna)
        }
    }

    func testGroupStatesSignedAsDeviceMatchKotlin() throws {
        let keys = try v.dict("keys")
        let anna = try keyPair(keys.str("anna"))
        let nonce = hex(keys.str("nonce"))
        let random = hex(keys.str("random"))
        let dora = try keyPair(keys.str("dora")).publicKey.hex
        var known = [AdminCert]()
        var lists = [SignedDeviceList]()
        for entry in try v.list("group") {
            let name = entry.str("name")
            let s = try signer(entry.str("signer"))
            let unsigned = try update(entry.str("unsigned"))
            let result = try XCTUnwrap(try GroupAuth.sign(unsigned, founder: anna.publicKey, nonce: nonce, signer: s, known: known, lists: lists,
                                                          random: { random }), name)
            XCTAssertEqual(try Payload.group(.update(result.update)).encode().hex, entry.str("signed"), "Stand \(name)")
            XCTAssertEqual(Int64(result.certs.count), entry.int("certs"), name)
            XCTAssertEqual(Int64(result.lists.count), entry.int("lists"), name)
            XCTAssertTrue(result.unchained.isEmpty, name)
            known = result.certs
            lists = result.lists
            let received = try update(entry.str("signed"))
            XCTAssertEqual(GroupAuth.verify(received, chain: true), .valid(by: s.by.hex, chained: true), "prüfen \(name)")
            XCTAssertEqual(received.auth?.signer, s.device, name)
            // Ein Neuling nimmt ihn an (Kette über die Ernennung des Tablets samt Liste).
            let decision = GroupStateRules.decide(received, senderKey: s.by.hex, me: dora, known: nil, mayAdd: true, now: keys.int("at"))
            XCTAssertEqual(decision, .accept(first: true), name)
        }
    }

    func testRevokedTabletAndMissingListDoNotSign() throws {
        let keys = try v.dict("keys")
        let tablet = try keyPair(keys.str("tablet"))
        let first = try update(try XCTUnwrap(v.list("group").first).str("signed"))
        XCTAssertEqual(GroupAuth.verify(first, chain: true, isRevokedDevice: { $0 == tablet.publicKey.hex }), .invalid("Gerät gehört nicht zum Admin"))
        let dora = try keyPair(keys.str("dora")).publicKey.hex
        let decision = GroupStateRules.decide(first, senderKey: first.auth!.by!.hex, me: dora, known: nil, mayAdd: true, now: keys.int("at"),
                                              isRevokedDevice: { $0 == tablet.publicKey.hex })
        guard case .reject = decision else { return XCTFail("widerrufenes Tablet angenommen") }
        // Ein Gerät ohne Liste signiert nicht.
        let anna = try keyPair(keys.str("anna"))
        var unsigned = first
        unsigned.auth = nil
        XCTAssertNil(try GroupAuth.sign(unsigned, founder: anna.publicKey, nonce: hex(keys.str("nonce")), signer: GroupAuth.Signer(by: anna.publicKey, keys: tablet),
                                        known: [], lists: []))
    }

    func testInvalidDeviceSignaturesAreRejected() throws {
        let keys = try v.dict("keys")
        let dora = try keyPair(keys.str("dora")).publicKey.hex
        for entry in try v.list("invalid") {
            let u = try update(entry.str("payload"))
            XCTAssertFalse(GroupAuth.verify(u, chain: true).isValid, entry.str("name"))
            let decision = GroupStateRules.decide(u, senderKey: u.auth!.by!.hex, me: dora, known: nil, mayAdd: true, now: keys.int("at"))
            guard case .reject(_, let suspicious, _, _) = decision else { return XCTFail(entry.str("name")) }
            XCTAssertTrue(suspicious, entry.str("name"))
        }
    }

    func testModerationSignedAsDeviceMatchesKotlin() throws {
        let keys = try v.dict("keys")
        let carl = try keyPair(keys.str("carl"))
        let phone = try keyPair(keys.str("carlPhone"))
        let random = hex(keys.str("random"))
        let m = try v.dict("moderation")
        let unsigned = try moderation(m.str("unsigned"))
        let signed = try XCTUnwrap(try GroupAuth.signModeration(unsigned, keys: phone, deviceList: try list("carl"), random: random))
        XCTAssertEqual(try Payload.group(.moderation(signed)).encode().hex, m.str("signed"))
        XCTAssertNil(try GroupAuth.signModeration(unsigned, keys: phone, random: random), "Gerät ohne Liste")
        let received = try moderation(m.str("signed"))
        XCTAssertEqual(GroupAuth.verifyModeration(received), .valid(by: carl.publicKey.hex, chained: false))
        XCTAssertFalse(GroupAuth.verifyModeration(received, isRevokedDevice: { $0 == phone.publicKey.hex }).isValid)
        var foreign = received
        foreign.lists = [try list("anna")]
        XCTAssertFalse(GroupAuth.verifyModeration(foreign).isValid, "Liste eines anderen Kontos")
        // Nur Dora aufnehmen gilt für ein Mitglied, das Carl als Moderator kennt.
        let add = try moderation(m.str("add"))
        var addUnsigned = unsigned
        addUnsigned.remove = []
        XCTAssertEqual(try GroupAuth.signModeration(addUnsigned, keys: phone, deviceList: try list("carl"), random: random), add)
        let anna = try keyPair(keys.str("anna")).publicKey.hex
        let bea = try keyPair(keys.str("bea")).publicKey.hex
        let known = GroupModRules.Known(version: add.base, members: [anna, bea, carl.publicKey.hex], admins: [anna, bea], moderators: [carl.publicKey.hex], banned: [])
        guard case .accept(let changes) = GroupModRules.decide(add, senderKey: carl.publicKey.hex, known: known, now: keys.int("at")) else {
            return XCTFail("Aufnahme durch Carls Handy abgelehnt")
        }
        XCTAssertEqual(changes.added.map(\.name), ["Dora"])
        guard case .reject = GroupModRules.decide(add, senderKey: carl.publicKey.hex, known: known, now: keys.int("at"),
                                                  isRevokedDevice: { $0 == phone.publicKey.hex }) else { return XCTFail("widerrufen") }
    }

    func testCommunitySignedAsDeviceMatchesKotlin() throws {
        let keys = try v.dict("keys")
        let anna = try keyPair(keys.str("anna"))
        let nonce = hex(keys.str("nonce"))
        let random = hex(keys.str("random"))
        var known = [AdminCert]()
        var lists = [SignedDeviceList]()
        for entry in try v.list("community") {
            let name = entry.str("name")
            let s = try signer(entry.str("signer"))
            let result = try XCTUnwrap(try CommunityAuth.sign(try community(entry.str("unsigned")), founder: anna.publicKey, nonce: nonce, signer: s,
                                                              known: known, lists: lists, random: { random }), name)
            XCTAssertEqual(try Payload.community(.update(result.update)).encode().hex, entry.str("signed"), name)
            known = result.certs
            lists = result.lists
            let received = try community(entry.str("signed"))
            XCTAssertEqual(CommunityAuth.verify(received, chain: true), .valid(by: s.by.hex, chained: true), name)
            XCTAssertEqual(CommunityRules.decide(received, known: nil, own: false, welcome: true, now: keys.int("at")), .accept(first: true), name)
            if let device = s.device {
                XCTAssertFalse(CommunityAuth.verify(received, chain: true, isRevokedDevice: { $0 == device.hex }).isValid, name)
            }
        }
    }

    /// GroupTrust merkt sich die Listen zu Ernennungen eines Geräts (adopt/pruned der App) – Annas Konto ersetzt sie wieder.
    func testTrustKeepsListsOfDeviceCerts() throws {
        let entries = try v.list("group")
        let first = try update(entries[0].str("signed"))
        let admins = Set(first.admins.map(\.hex))
        let trust = GroupTrust().adopt(first.groupId, auth: first.auth, admins: admins)
        XCTAssertEqual(trust.lists, [try list("anna")])
        XCTAssertEqual(trust.certs.count, 1)
        // Anna als Konto hat die Ernennung des Tablets durch eine eigene ersetzt: Je Paar bleibt die des Kontos, die Liste fällt weg.
        let third = try update(entries[2].str("signed"))
        let after = trust.adopt(third.groupId, auth: third.auth, admins: admins)
        XCTAssertEqual(after.certs.count, 1)
        XCTAssertNil(after.certs[0].signer)
        XCTAssertTrue(after.lists.isEmpty)
        // Früher gespeicherte Vertrauensdaten ohne „lists“ bleiben lesbar.
        let old = #"{"certs":[],"warned":[],"admittedVersion":0,"lastBy":"ab"}"#
        XCTAssertEqual(GroupTrust.decode(Data(old.utf8))?.lastBy, "ab")
        XCTAssertEqual(GroupTrust.decode(trust.encode()), trust)
        XCTAssertEqual(trust.info()?.lists, trust.lists)
    }

    // ---------------------------------------------------------------- iOS → Android

    /// Vectors/ios-group-device.json für IosGroupDeviceVectorsTest.kt (MESHUP_WRITE_IOS_VECTORS=1 schreibt sie neu): Stände, eine
    /// Moderation und ein Community-Stand, die ein iOS-Zweitgerät signiert hat. Sonst prüft der Test die eingecheckte Datei.
    func testIosDeviceSignaturesForAndroid() async throws {
        let url = Repo.root.appendingPathComponent("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/ios-group-device.json")
        if ProcessInfo.processInfo.environment["MESHUP_WRITE_IOS_VECTORS"] == "1" {
            try JSONSerialization.data(withJSONObject: try iosVectors(), options: [.prettyPrinted, .sortedKeys]).write(to: url)
        }
        guard let data = try? Data(contentsOf: url) else { throw XCTSkip("Vectors/ios-group-device.json fehlt") }
        let o = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        for entry in o.list("group") {
            let u = try update(entry.str("payload"))
            guard case .valid = GroupAuth.verify(u, chain: true) else { return XCTFail(entry.str("name")) }
            XCTAssertEqual(GroupStateRules.decide(u, senderKey: u.auth!.by!.hex, me: o.str("member"), known: nil, mayAdd: true, now: o.int("at")),
                           .accept(first: true), entry.str("name"))
        }
        XCTAssertTrue(GroupAuth.verifyModeration(try moderation(o.str("moderation"))).isValid)
        XCTAssertTrue(CommunityAuth.verify(try community(o.str("community")), chain: true).isValid)
    }

    /// Was das iOS-Zweitgerät signiert: frische Schlüssel, Liste wie die eines iOS-Hauptgeräts mit Tablet.
    private func iosVectors() throws -> [String: Any] {
        let account = KeyPair.generate()
        let tablet = KeyPair.generate()
        let bea = KeyPair.generate()
        let carl = KeyPair.generate()
        let carlPhone = KeyPair.generate()
        let member = KeyPair.generate()
        let now = Store.now()
        func signedList(_ owner: KeyPair, _ device: KeyPair) throws -> SignedDeviceList {
            let body = DeviceListBody(account: owner.publicKey, version: 2, issuedAt: now, devices: [
                .init(key: owner.publicKey, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: now - 60_000),
                .init(key: device.publicKey, kind: DeviceListBody.tablet, addedAt: now - 1_000, proof: try DeviceListBody.proof(deviceKeys: device, account: owner.publicKey)),
            ]).encode()
            return SignedDeviceList(body: body, sig: try DeviceListBody.sign(body, accountKeys: owner))
        }
        let accountList = try signedList(account, tablet)
        let bySigner = GroupAuth.Signer(by: account.publicKey, keys: tablet, deviceList: accountList)
        let nonce = Crypto.randomBytes(GroupStateCodec.nonceSize)
        let gid = GroupStateCodec.groupId(founder: account.publicKey, nonce: nonce)
        func m(_ k: KeyPair, _ name: String) -> GroupMember { GroupMember(key: k.publicKey, name: name) }
        var s1 = GroupUpdate(groupId: gid, name: "Vom iPad", members: [m(account, "Ich"), m(bea, "Bea"), m(carl, "Carl"), m(member, "Mia")],
                             admins: [account.publicKey, bea.publicKey], version: now - 10)
        s1.description = "Gegründet auf dem Zweitgerät"
        s1.announce = false
        s1.calls = true
        s1.moderators = [carl.publicKey]
        let signed1 = try XCTUnwrap(try GroupAuth.sign(s1, founder: account.publicKey, nonce: nonce, signer: bySigner, known: [], lists: []))
        var s2 = s1
        s2.version = now - 5
        s2.name = "Von Bea"
        let signed2 = try XCTUnwrap(try GroupAuth.sign(s2, founder: account.publicKey, nonce: nonce, signer: GroupAuth.Signer(keys: bea),
                                                       known: signed1.certs, lists: signed1.lists))
        var mod = GroupModeration(groupId: gid, base: s2.version, version: now - 4, by: carl.publicKey)
        mod.add = [m(KeyPair.generate(), "Neu")]
        let signedMod = try XCTUnwrap(try GroupAuth.signModeration(mod, keys: carlPhone, deviceList: try signedList(carl, carlPhone)))
        let cid = CommunityCodec.communityId(founder: account.publicKey, nonce: nonce)
        var c = CommunityUpdate(communityId: cid, name: "Viertel", version: now - 3, admins: [m(account, "Ich"), m(bea, "Bea")],
                                announcement: GroupStateCodec.groupId(founder: account.publicKey, nonce: Crypto.randomBytes(GroupStateCodec.nonceSize)))
        c.description = "Vom iPad"
        let signedCommunity = try XCTUnwrap(try CommunityAuth.sign(c, founder: account.publicKey, nonce: nonce, signer: bySigner, known: [], lists: []))
        return [
            "at": now, "member": member.publicKey.hex,
            "group": [
                ["name": "tablet", "device": "1", "payload": try Payload.group(.update(signed1.update)).encode().hex],
                ["name": "bea", "device": "0", "payload": try Payload.group(.update(signed2.update)).encode().hex],
            ],
            "moderation": try Payload.group(.moderation(signedMod)).encode().hex,
            "community": try Payload.community(.update(signedCommunity.update)).encode().hex,
        ]
    }
}
