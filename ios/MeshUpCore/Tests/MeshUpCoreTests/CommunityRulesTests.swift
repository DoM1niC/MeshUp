import Foundation
import XCTest
@testable import MeshUpCore

/// Regeln der MeshUp-Communitys (CommunityRulesTest und CommunityInviteRulesTest der App): Übernahme eines Community-Stands,
/// Beitritt über die Community mit und ohne Nachweis, Ankündigungsgruppe gehört dazu, Einladungen.
final class CommunityRulesTests: XCTestCase {
    private struct Person {
        let keys = KeyPair.generate()
        var key: Data { keys.publicKey }
        var hex: String { keys.publicKey.hex }
    }

    private let now: Int64 = 1_800_000_000_000
    private let anna = Person(), bea = Person(), carl = Person(), mallory = Person()
    private let nonce = Data(repeating: 4, count: 16)
    private let announcementNonce = Data(repeating: 1, count: 16)
    private let sportNonce = Data(repeating: 2, count: 16)
    private var communityId: String { CommunityCodec.communityId(founder: anna.key, nonce: nonce) }
    private var announcement: String { GroupStateCodec.groupId(founder: anna.key, nonce: announcementNonce) }
    private var sport: String { GroupStateCodec.groupId(founder: carl.key, nonce: sportNonce) }

    private func community(version: Int64? = nil, admins: [Person]? = nil) -> CommunityUpdate {
        var c = CommunityUpdate(communityId: communityId, name: "Verein", version: version ?? now,
                                admins: (admins ?? [anna]).map { GroupMember(key: $0.key, name: "") }, announcement: announcement)
        c.groups = [CommunityGroupInfo(groupId: sport, name: "Fußball", admins: [carl.key], members: 2)]
        return c
    }

    private func signed(_ c: CommunityUpdate, by: Person? = nil, known: [AdminCert] = []) throws -> CommunityUpdate {
        try XCTUnwrap(try CommunityAuth.sign(c, founder: anna.key, nonce: nonce, keys: (by ?? anna).keys, known: known)).update
    }

    private func known(_ version: Int64? = nil, admins: [Person]? = nil, dissolved: Bool = false) -> CommunityRules.Known {
        CommunityRules.Known(version: version ?? now, admins: Set((admins ?? [anna]).map(\.hex)), dissolved: dissolved)
    }

    private func isAccept(_ d: GroupStateRules.Decision, file: StaticString = #filePath, line: UInt = #line) {
        if case .accept = d { return }
        XCTFail("\(d)", file: file, line: line)
    }

    private func rejection(_ d: GroupStateRules.Decision, file: StaticString = #filePath, line: UInt = #line) -> (reason: String, suspicious: Bool, chained: Bool)? {
        if case .reject(let reason, let suspicious, _, let chained) = d { return (reason, suspicious, chained) }
        XCTFail("\(d)", file: file, line: line)
        return nil
    }

    func testDecide() throws {
        // Unbekannt nur, wenn willkommen.
        let c = try signed(community())
        XCTAssertNotNil(rejection(CommunityRules.decide(c, known: nil, own: false, welcome: false, now: now)))
        isAccept(CommunityRules.decide(c, known: nil, own: false, welcome: true, now: now))
        // Neuere Version eines Admins des eigenen Stands; gleich alt, älter und weit in der Zukunft nicht.
        isAccept(CommunityRules.decide(try signed(community(version: now + 5)), known: known(), own: false, welcome: false, now: now))
        XCTAssertNotNil(rejection(CommunityRules.decide(try signed(community(version: now)), known: known(), own: false, welcome: true, now: now)))
        XCTAssertNotNil(rejection(CommunityRules.decide(try signed(community(version: now - 1)), known: known(), own: false, welcome: true, now: now)))
        let future = try signed(community(version: now + GroupStateRules.maxVersionSkewMs + 1))
        XCTAssertEqual(rejection(CommunityRules.decide(future, known: known(), own: false, welcome: true, now: now))?.reason, "Version in der Zukunft")
        // Eigene Geräte: nur die Version zählt.
        isAccept(CommunityRules.decide(community(version: now + 1), known: known(), own: true, welcome: false, now: now))
        XCTAssertNotNil(rejection(CommunityRules.decide(community(version: now), known: known(), own: true, welcome: false, now: now)))
    }

    func testDeposedAdminAndForgeries() throws {
        // Bea war Admin (gültige Kette), laut eigenem Stand ist sie es nicht mehr.
        let withBea = try XCTUnwrap(try CommunityAuth.sign(community(admins: [anna, bea]), founder: anna.key, nonce: nonce, keys: anna.keys, known: []))
        let trust = GroupTrust().adoptCommunity(communityId, auth: withBea.update.auth, admins: [anna.hex, bea.hex])
        let byBea = try signed(community(version: now + 10, admins: [anna, bea]), by: bea, known: trust.certs)
        let d = rejection(CommunityRules.decide(byBea, known: known(now + 5), own: false, welcome: true, now: now))
        XCTAssertEqual(d?.chained, true, "Ernennungen taugen trotzdem")
        isAccept(CommunityRules.decide(byBea, known: known(now + 5, admins: [anna, bea]), own: false, welcome: true, now: now))
        // Gefälscht (Mallory ohne Ernennung), verändert bzw. unsigniert: verdächtig.
        let forged = try signed(community(admins: [anna, mallory]), by: mallory)
        XCTAssertEqual(rejection(CommunityRules.decide(forged, known: nil, own: false, welcome: true, now: now))?.suspicious, true)
        var tampered = try signed(community())
        tampered.name = "X"
        XCTAssertEqual(rejection(CommunityRules.decide(tampered, known: known(now - 5), own: false, welcome: true, now: now))?.suspicious, true)
        XCTAssertEqual(rejection(CommunityRules.decide(community(), known: known(now - 5), own: false, welcome: true, now: now))?.suspicious, true)
    }

    /// CommunityStateTest.secondDeviceSignsWithItsDeviceList: ein Zweitgerät signiert mit seinem Geräteschlüssel samt Liste des
    /// Kontos; ein hier als widerrufen bekanntes Gerät zählt nicht.
    func testSecondDeviceSignsWithItsDeviceList() throws {
        let device = KeyPair.generate()
        let body = DeviceListBody(account: anna.key, version: 1, issuedAt: now, devices: [
            .init(key: anna.key, kind: DeviceListBody.phone, flags: DeviceListBody.primaryFlag, addedAt: now - 60_000),
            .init(key: device.publicKey, kind: DeviceListBody.tablet, addedAt: now - 1_000, proof: try DeviceListBody.proof(deviceKeys: device, account: anna.key)),
        ]).encode()
        let list = SignedDeviceList(body: body, sig: try DeviceListBody.sign(body, accountKeys: anna.keys))
        let signer = GroupAuth.Signer(by: anna.key, keys: device, deviceList: list)
        let c = try XCTUnwrap(try CommunityAuth.sign(community(), founder: anna.key, nonce: nonce, signer: signer, known: [], lists: [])).update
        XCTAssertEqual(c.auth?.signer, device.publicKey)
        XCTAssertEqual(CommunityAuth.verify(c, chain: true), .valid(by: anna.hex, chained: true))
        isAccept(CommunityRules.decide(c, known: nil, own: false, welcome: true, now: now))
        guard case .invalid = CommunityAuth.verify(c, chain: true, isRevokedDevice: { $0 == device.publicKey.hex }) else {
            return XCTFail("widerrufenes Gerät angenommen")
        }
        XCTAssertNotNil(rejection(CommunityRules.decide(c, known: nil, own: false, welcome: true, now: now, isRevokedDevice: { $0 == device.publicKey.hex })))
        // Ohne Liste signiert ein Gerät nicht.
        XCTAssertNil(try CommunityAuth.sign(community(), founder: anna.key, nonce: nonce, signer: GroupAuth.Signer(by: anna.key, keys: device, deviceList: nil),
                                            known: [], lists: []))
    }

    func testDissolvedIsFinal() throws {
        var last = community(version: now + 5)
        last.groups = []
        last.dissolved = true
        isAccept(CommunityRules.decide(try signed(last), known: known(), own: false, welcome: false, now: now))
        let gone = known(now + 5, dissolved: true)
        XCTAssertEqual(rejection(CommunityRules.decide(try signed(community(version: now + 9)), known: gone, own: false, welcome: true, now: now))?.reason, "aufgelöst")
        XCTAssertEqual(rejection(CommunityRules.decide(community(version: now + 9), known: gone, own: true, welcome: true, now: now))?.reason, "aufgelöst")
        // „aufgelöst“ nachträglich eingesetzt (ohne passende zweite Signatur): verdächtig.
        var forged = try signed(community(version: now + 5))
        forged.dissolved = true
        XCTAssertEqual(rejection(CommunityRules.decide(forged, known: known(), own: false, welcome: false, now: now))?.suspicious, true)
    }

    // MARK: Beitritt über die Community

    private func groupState(_ id: String, founder: Person, nonce groupNonce: Data, admin: Person, members: [Person], community: String?? = .none,
                            sig2: Bool = true) throws -> GroupUpdate {
        var u = GroupUpdate(groupId: id, name: "G", members: members.map { GroupMember(key: $0.key, name: "") }, admins: [admin.key], version: now)
        u.announce = id == announcement
        u.communityId = community ?? communityId
        var s = try XCTUnwrap(try GroupAuth.sign(u, founder: founder.key, nonce: groupNonce, keys: admin.keys, known: [])).update
        if !sig2 { s.auth?.sig2 = nil }
        return s
    }

    private func request(_ target: String, proof: GroupUpdate? = nil, community: String?? = .none, anonymous: Bool = false) -> JoinRequest {
        var r = JoinRequest(groupId: target, secret: Data(), name: "Nele", anonymous: anonymous)
        r.community = community ?? communityId
        r.proof = proof.map(CommunityRules.proofOf)
        return r
    }

    private func ctx(_ target: String, targetCommunity: String?? = .none, local: Set<String> = [], banned: Bool = false, count: Int = 3,
                     known: Bool = true, versions: [String: Int64] = [:]) -> CommunityRules.JoinContext {
        CommunityRules.JoinContext(targetId: target, targetCommunity: targetCommunity ?? communityId, community: known ? communityId : nil,
                                   announcement: known ? announcement : nil, groups: known ? [sport] : [], localMembers: local,
                                   localVersions: versions, banned: banned, memberCount: count)
    }

    private func reason(_ j: CommunityRules.Join) -> Int? {
        if case .reject(let reason, _, _) = j { return reason }
        return nil
    }

    func testJoinAnnouncementsAndGroups() throws {
        let nele = Person(), other = Person()
        let viaSport = try groupState(sport, founder: carl, nonce: sportNonce, admin: carl, members: [carl, nele])
        XCTAssertEqual(CommunityRules.join(request(announcement, proof: viaSport), requester: nele.hex, ctx: ctx(announcement)), .accept)
        XCTAssertEqual(CommunityRules.join(request(announcement), requester: nele.hex, ctx: ctx(announcement, local: [nele.hex])), .accept)
        XCTAssertNotEqual(CommunityRules.join(request(announcement, proof: viaSport), requester: other.hex, ctx: ctx(announcement)), .accept)
        // Zu einer Gruppe weist nur die Ankündigungsgruppe nach.
        let viaA = try groupState(announcement, founder: anna, nonce: announcementNonce, admin: anna, members: [anna, nele])
        XCTAssertEqual(CommunityRules.join(request(sport, proof: viaA), requester: nele.hex, ctx: ctx(sport)), .accept)
        XCTAssertNotEqual(CommunityRules.join(request(sport, proof: viaSport), requester: nele.hex, ctx: ctx(sport)), .accept)
        // Nachweis nicht neuer als der eigene Stand der Gruppe: zählt nicht.
        XCTAssertEqual(CommunityRules.join(request(announcement, proof: viaSport), requester: nele.hex, ctx: ctx(announcement, versions: [sport: now - 1])), .accept)
        XCTAssertEqual(reason(CommunityRules.join(request(announcement, proof: viaSport), requester: nele.hex, ctx: ctx(announcement, versions: [sport: now]))),
                       JoinRejection.notInCommunity)
    }

    func testProofMustBeSignedFormat2OfTheRightCommunity() throws {
        let nele = Person()
        let foreign = CommunityCodec.communityId(founder: mallory.key, nonce: nonce)
        var extended = try groupState(sport, founder: carl, nonce: sportNonce, admin: carl, members: [carl, nele])
        extended.members.append(GroupMember(key: mallory.key, name: ""))
        let unlisted = GroupStateCodec.groupId(founder: mallory.key, nonce: nonce)
        let proofs = [
            try groupState(sport, founder: carl, nonce: sportNonce, admin: carl, members: [carl, nele], community: .some(foreign)),
            try groupState(sport, founder: carl, nonce: sportNonce, admin: carl, members: [carl, nele], community: .some(nil)),
            try groupState(sport, founder: carl, nonce: sportNonce, admin: carl, members: [carl, nele], sig2: false),
            extended,
            try groupState(unlisted, founder: mallory, nonce: nonce, admin: mallory, members: [mallory, nele]),
        ]
        for proof in proofs {
            XCTAssertNotEqual(CommunityRules.join(request(announcement, proof: proof), requester: nele.hex, ctx: ctx(announcement)), .accept)
        }
    }

    func testJoinIsRefusedWhenItCannotBeChecked() throws {
        let nele = Person()
        let proof = try groupState(announcement, founder: anna, nonce: announcementNonce, admin: anna, members: [anna, nele])
        XCTAssertEqual(reason(CommunityRules.join(request(sport, proof: proof), requester: nele.hex, ctx: ctx(sport, known: false))), JoinRejection.notInCommunity)
        XCTAssertEqual(reason(CommunityRules.join(request(sport, proof: proof), requester: nele.hex, ctx: ctx(sport, targetCommunity: .some(nil)))),
                       JoinRejection.notInCommunity)
        XCTAssertEqual(reason(CommunityRules.join(request(sport, proof: proof), requester: nele.hex, ctx: ctx(sport, banned: true))), JoinRejection.banned)
        XCTAssertEqual(reason(CommunityRules.join(request(announcement), requester: nele.hex,
                                                  ctx: ctx(announcement, local: [nele.hex], count: CommunityRules.maxMembers))), JoinRejection.full)
        XCTAssertEqual(reason(CommunityRules.join(request(sport, proof: proof, anonymous: true), requester: nele.hex, ctx: ctx(sport))), JoinRejection.notInCommunity)
        XCTAssertEqual(CommunityRules.join(request(sport, proof: proof, community: .some(nil)), requester: nele.hex, ctx: ctx(sport)),
                       .reject(reason: JoinRejection.invalidLink, why: "ohne Community", silent: true))
    }

    func testAForeignGroupIsNeverTheAnnouncementGroup() {
        XCTAssertTrue(CommunityRules.announcementFits(communityId: communityId, isGroup: true, version: now, parentId: communityId))
        XCTAssertTrue(CommunityRules.announcementFits(communityId: communityId, isGroup: true, version: 0, parentId: nil))
        XCTAssertTrue(CommunityRules.announcementFits(communityId: communityId, isGroup: true, version: -1, parentId: nil))
        let other = CommunityCodec.communityId(founder: mallory.key, nonce: nonce)
        XCTAssertFalse(CommunityRules.announcementFits(communityId: other, isGroup: true, version: now, parentId: nil))
        XCTAssertFalse(CommunityRules.announcementFits(communityId: other, isGroup: true, version: now, parentId: communityId))
        XCTAssertFalse(CommunityRules.announcementFits(communityId: other, isGroup: true, version: 0, parentId: communityId))
        XCTAssertFalse(CommunityRules.announcementFits(communityId: communityId, isGroup: false, version: now, parentId: communityId))
        XCTAssertFalse(CommunityRules.mayPost(announce: true, senderIsAdmin: false))
        XCTAssertTrue(CommunityRules.mayPost(announce: true, senderIsAdmin: true))
    }

    // MARK: Einladungen

    private func invitation(sender: Person? = nil, state: CommunityUpdate? = nil, secret: Data? = Data(repeating: 7, count: 16)) throws -> CommunityInvitation {
        CommunityInvitation(id: "inv-1", communityId: communityId, announcement: announcement, secret: secret, until: now + CommunityInviteRules.ttlMs,
                            state: try state ?? signed(community()), members: 3)
    }

    func testInviteCheck() throws {
        let i = try invitation()
        XCTAssertNil(CommunityInviteRules.check(i, sender: anna.hex, known: nil, member: false, now: now))
        XCTAssertEqual(CommunityInviteRules.check(i, sender: bea.hex, known: nil, member: false, now: now), "Absender kein Admin")
        XCTAssertEqual(CommunityInviteRules.check(i, sender: anna.hex, known: known(admins: [bea]), member: false, now: now), "laut eigenem Stand kein Admin")
        XCTAssertEqual(CommunityInviteRules.check(i, sender: anna.hex, known: nil, member: true, now: now), "schon Mitglied")
        XCTAssertEqual(CommunityInviteRules.check(i, sender: anna.hex, known: known(dissolved: true), member: false, now: now), "aufgelöst")
        XCTAssertEqual(CommunityInviteRules.check(try invitation(secret: nil), sender: anna.hex, known: nil, member: false, now: now), "Geheimnis")
        XCTAssertEqual(CommunityInviteRules.check(try invitation(state: community()), sender: anna.hex, known: nil, member: false, now: now), "Signatur")
        var wrong = try invitation()
        wrong.announcement = sport
        XCTAssertEqual(CommunityInviteRules.check(wrong, sender: anna.hex, known: nil, member: false, now: now), "Stand passt nicht")
    }

    func testInviteLifetimeListsAndAnswers() {
        XCTAssertEqual(CommunityInviteRules.localUntil(until: 1_000 + CommunityInviteRules.ttlMs * 2, sentAt: 1_000, now: 5_000), 5_000 + CommunityInviteRules.ttlMs)
        XCTAssertEqual(CommunityInviteRules.localUntil(until: 500, sentAt: 1_000, now: 5_000), 5_000)
        func row(_ id: String, community: String = "c1", outgoing: Bool, peer: String, state: CommunityInviteInfo.State = .open, sentAt: Int64,
                 until: Int64 = 0) -> CommunityInviteInfo {
            CommunityInviteInfo(id: id, communityId: community, outgoing: outgoing, peerKey: peer, peerName: "", name: "", announcement: "a", state: state,
                                sentAt: sentAt, until: until, updatedAt: sentAt)
        }
        let rows = [
            row("1", outgoing: false, peer: "x", sentAt: 1), row("2", outgoing: false, peer: "y", sentAt: 2),
            row("3", community: "c2", outgoing: false, peer: "x", state: .declined, sentAt: 3),
            row("4", community: "c3", outgoing: false, peer: "x", sentAt: 4, until: 10),
            row("5", outgoing: true, peer: "m", sentAt: 5), row("6", outgoing: true, peer: "n", state: .declined, sentAt: 6),
            row("7", outgoing: true, peer: "o", sentAt: 7),
        ]
        XCTAssertEqual(CommunityInviteRules.shown(rows, now: 20).map(\.id), ["2"])
        XCTAssertEqual(CommunityInviteRules.pending(rows, members: ["o"], now: 20).map(\.id), ["6", "5"])
        XCTAssertTrue(CommunityInviteRules.answerApplies(rows[4], sender: "m", answer: CommunityInviteAnswer.declined))
        XCTAssertFalse(CommunityInviteRules.answerApplies(rows[4], sender: "x", answer: CommunityInviteAnswer.declined))
        XCTAssertTrue(CommunityInviteRules.answerApplies(rows[0], sender: "x", answer: CommunityInviteAnswer.revoked))
        XCTAssertFalse(CommunityInviteRules.answerApplies(rows[0], sender: "x", answer: CommunityInviteAnswer.declined))
        XCTAssertTrue(CommunityInviteRules.admits(rows[4], groupId: "a", requester: "m", now: 20))
        XCTAssertFalse(CommunityInviteRules.admits(rows[5], groupId: "a", requester: "n", now: 20))
        XCTAssertFalse(CommunityInviteRules.admits(rows[4], groupId: "b", requester: "m", now: 20))
        XCTAssertEqual(CommunityInviteRules.candidates(["a", "b", "c", "d", "me", "a"], members: ["b"], banned: ["c"], invited: ["d"], me: "me"), ["a"])
    }
}
