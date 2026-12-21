import Foundation
import XCTest
@testable import MeshUpCore

/// Gruppen, Moderation und Communitys auf einem iOS-Zweitgerät (Groups/Messenger+GroupDevices.swift): Hauptgerät und Tablet
/// desselben Kontos, dazu Anna und Carl mit Mehrgeräte-Version. Zugestellt wird je Geräteschlüssel ohne Netz – so laufen die
/// echten Wege: Absender-Hülle „mdd“ samt Liste, Abgleich eigener Geräte („own“), Signaturen mit dem Geräteschlüssel.
final class SecondaryGroupsTests: XCTestCase {
    struct Device {
        let keys: KeyPair
        let core: Messenger
        var key: String { keys.publicKey.hex }
        var account: String { core.myKey }
    }

    private var main: Device!
    private var tablet: Device!
    private var anna: Device!
    private var carl: Device!

    private static func core(_ keys: KeyPair, account: String? = nil, name: String) async throws -> Messenger {
        let m = try Messenger(identity: keys, account: account, mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await m.setProfileName(name)
        return m
    }

    override func setUp() async throws {
        let a = KeyPair.generate()
        main = Device(keys: a, core: try await Self.core(a, name: "Ich"))
        let d = KeyPair.generate()
        tablet = Device(keys: d, core: try await Self.core(d, account: a.publicKey.hex, name: "Ich"))
        let ak = KeyPair.generate()
        anna = Device(keys: ak, core: try await Self.core(ak, name: "Anna"))
        let ck = KeyPair.generate()
        carl = Device(keys: ck, core: try await Self.core(ck, name: "Carl"))
        // Kontakte: das Konto kennt Anna und Carl auf beiden Geräten; Anna und Carl kennen das Konto und einander.
        let features = Messenger.featureDeviceLists | Messenger.featureMultiDevice | Messenger.featureCommunities
        for me in [main!, tablet!] {
            for other in [anna!, carl!] {
                _ = await me.core.ensureContact(other.account, name: await other.core.profileName)
                me.core.store.saveContactFlag(other.account)
                me.core.store.setPeerFeatures(other.account, features)
            }
        }
        for (me, other) in [(anna!, carl!), (carl!, anna!)] {
            for k in [main.account, other.account] {
                _ = await me.core.ensureContact(k, name: k == main.account ? "Ich" : await other.core.profileName)
                me.core.store.saveContactFlag(k)
                me.core.store.setPeerFeatures(k, features)
            }
        }
        await main.core.ensureOwnList()
        let proof = try DeviceListBody.proof(deviceKeys: d, account: a.publicKey)
        let added = await main.core.addOwnDevice(key: d.publicKey, kind: DeviceListBody.tablet, proof: proof)
        await tablet.core.adoptOwnList(try XCTUnwrap(added))
        settleRaw()
    }

    private var all: [Device] { [main!, tablet!, anna!, carl!] }

    /// Wartende Umschläge aus dem Aufbau verwerfen.
    private func settleRaw() {
        for d in all {
            for r in d.core.store.pendingRecipients(now: Store.now()) {
                for e in d.core.store.mailboxCandidates(recipient: r, now: Store.now()) { d.core.store.deleteEnvelope(e.id) }
            }
        }
    }

    private func pendingCount(_ d: Device) -> Int {
        d.core.store.pendingRecipients(now: Store.now()).reduce(0) { $0 + d.core.store.mailboxCandidates(recipient: $1, now: Store.now()).count }
    }

    private func keys(of key: String) -> KeyPair? { all.first { $0.key == key }?.keys }

    /// Alle Umschläge von [from] an das Gerät [to] öffnen und zustellen.
    @discardableResult
    private func deliver(_ from: Device, _ to: Device) async throws -> Int {
        let pending = from.core.store.mailboxCandidates(recipient: to.key, now: Store.now())
        for e in pending {
            let opened = try EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data))
            let arrival = EnvelopeArrival(envelopeId: e.id, via: .relay, fromSender: true, hops: 1, expiresAt: e.expiresAt, mailbox: false, ack: nil)
            try? await to.core.envelopeOpened(sender: from.key, payload: opened.payload, arrival: arrival)
            await from.core.envelopeDelivered(e)
            from.core.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    private func settle() async throws {
        for _ in 0..<12 {
            var moved = 0
            for a in all { for b in all where a.key != b.key { moved += try await deliver(a, b) } }
            if moved == 0 { return }
        }
        XCTFail("Zustellung kommt nicht zur Ruhe")
    }

    /// Inhalte von [from] an das Gerät [to], ausgepackt aus „mdd“ bzw. „md“.
    private func payloads(_ from: Device, to: Device) throws -> [Payload] {
        try from.core.store.mailboxCandidates(recipient: to.key, now: Store.now()).map { e in
            var p = try Payload.decode(EnvelopeCrypto.open(to.keys, try Envelope.decode(e.data)).payload)
            if case .multiDevice(_, let inner, _) = p { p = try Payload.decode(inner) }
            if case .device(.fromDevice(_, let inner, _, _, _, _, _)) = p { p = try Payload.decode(inner) }
            return p
        }
    }

    private func admins(_ d: Device, _ g: String) -> Set<String> {
        Set(d.core.store.groupMembers(g).filter(\.admin).map(\.key))
    }

    // ---------------------------------------------------------------- Gründen und verwalten

    func testSecondaryFoundsAndManagesAGroupForTheAccount() async throws {
        let g = try await tablet.core.createGroup(name: "Wandern", members: [anna.account, carl.account])
        // Gründer ist das Konto, nicht das Tablet (ChatRepository.createGroup).
        let trust = try XCTUnwrap(tablet.core.store.groupTrust(g))
        XCTAssertEqual(trust.founder, main.keys.publicKey)
        XCTAssertEqual(GroupStateCodec.groupId(founder: main.keys.publicKey, nonce: try XCTUnwrap(trust.nonce)), g)
        // Der Stand an Anna: vom Konto, signiert mit dem Geräteschlüssel samt Liste.
        let toAnna = try payloads(tablet, to: anna).compactMap { p -> GroupUpdate? in
            if case .group(.update(let u)) = p { return u }
            return nil
        }
        let first = try XCTUnwrap(toAnna.last)
        XCTAssertEqual(first.auth?.by, main.keys.publicKey)
        XCTAssertEqual(first.auth?.signer, tablet.keys.publicKey)
        XCTAssertEqual(first.auth?.lists.count, 1)
        try await settle()
        for d in [anna!, carl!] {
            let got = try XCTUnwrap(d.core.store.group(g), "Gruppe bei \(d.key.prefix(8))")
            XCTAssertTrue(got.active)
            XCTAssertTrue(got.signed)
            XCTAssertEqual(admins(d, g), [main.account])
        }
        // Das Hauptgerät hat die Gruppe aus dem Abgleich und ist dort Admin.
        XCTAssertEqual(main.core.store.group(g)?.active, true)
        let mainIsAdmin = await main.core.isGroupAdmin(g)
        XCTAssertTrue(mainIsAdmin)
        XCTAssertEqual(main.core.store.groupTrust(g)?.founder, main.keys.publicKey)

        // Anna wird Admin – die Ernennung signiert das Tablet; Anna merkt sich die Liste des Kontos dazu.
        await tablet.core.setGroupAdmin(g, key: anna.account, admin: true)
        try await settle()
        let annaIsAdmin = await anna.core.isGroupAdmin(g)
        XCTAssertTrue(annaIsAdmin)
        XCTAssertEqual(admins(carl, g), [main.account, anna.account])
        XCTAssertEqual(admins(main, g), [main.account, anna.account])
        let annasTrust = try XCTUnwrap(anna.core.store.groupTrust(g))
        XCTAssertEqual(annasTrust.certs.first { $0.admin == anna.keys.publicKey }?.signer, tablet.keys.publicKey)
        XCTAssertEqual(annasTrust.lists.count, 1)

        // Anna signiert selbst (Kette über die Ernennung des Tablets): Carl und beide eigenen Geräte nehmen es an.
        await anna.core.renameGroup(g, name: "Wandern Süd")
        try await settle()
        for d in [carl!, main!, tablet!] { XCTAssertEqual(d.core.store.group(g)?.name, "Wandern Süd", String(d.key.prefix(8))) }

        // Das Hauptgerät signiert als Konto: die Ernennung des Tablets weicht einer eigenen, alle nehmen es an.
        await main.core.setGroupDescription(g, "Sonntags")
        try await settle()
        for d in [anna!, carl!, tablet!] { XCTAssertEqual(d.core.store.group(g)?.description, "Sonntags", String(d.key.prefix(8))) }
        XCTAssertNil(main.core.store.groupTrust(g)?.certs.first { $0.admin == anna.keys.publicKey }?.signer)

        // Wieder das Tablet: Carl wird Moderator, Anna sieht es.
        await tablet.core.setGroupModerator(g, key: carl.account, on: true)
        try await settle()
        let carlModerates = await carl.core.isGroupModerator(g)
        XCTAssertTrue(carlModerates)
        XCTAssertEqual(anna.core.store.groupMembers(g).first { $0.key == carl.account }?.moderator, true)
        XCTAssertEqual(main.core.store.groupMembers(g).first { $0.key == carl.account }?.moderator, true)
    }

    // ---------------------------------------------------------------- Moderieren

    func testSecondaryModeratesWithItsDeviceKey() async throws {
        // Anna lernt die Liste des Kontos (vom Tablet), dann gründet sie die Gruppe und macht das Konto zum Moderator.
        _ = try await tablet.core.send(OutgoingMessage(text: "Hi"), to: anna.account)
        try await settle()
        let g = try await anna.core.createGroup(name: "Chor", members: [main.account, carl.account])
        try await settle()
        await anna.core.setGroupModerator(g, key: main.account, on: true)
        try await settle()
        let moderates = await tablet.core.isGroupModerator(g)
        XCTAssertTrue(moderates, "das Tablet ist als Konto Moderator")

        await tablet.core.removeGroupMember(g, key: carl.account)
        // Die Aktion an Anna: vom Konto, signiert mit dem Geräteschlüssel samt Liste.
        let action = try payloads(tablet, to: anna).compactMap { p -> GroupModeration? in
            if case .group(.moderation(let m)) = p { return m }
            return nil
        }.first
        let m = try XCTUnwrap(action)
        XCTAssertEqual(m.by, main.keys.publicKey)
        XCTAssertEqual(m.signer, tablet.keys.publicKey)
        XCTAssertEqual(m.lists.count, 1)
        try await settle()
        // Anna (Admin) und das Hauptgerät (Abgleich) übernehmen sie; Carl ist draußen.
        XCTAssertFalse(anna.core.store.groupMembers(g).contains { $0.key == carl.account })
        XCTAssertFalse(main.core.store.groupMembers(g).contains { $0.key == carl.account })
        XCTAssertEqual(carl.core.store.group(g)?.active, false)
    }

    // ---------------------------------------------------------------- Beitrittsanfragen

    func testJoinRequestsAreDecidedOnceAcrossOwnDevices() async throws {
        // Carl lernt die Liste des Kontos – seine Anfrage geht dann an beide Geräte.
        _ = try await tablet.core.send(OutgoingMessage(text: "Hi"), to: carl.account)
        let g = try await tablet.core.createGroup(name: "Lauftreff", members: [anna.account])
        try await settle()
        // Das Tablet teilt den Link: dasselbe Geheimnis kommt aufs Hauptgerät.
        let link = await tablet.core.groupInvite(g)
        let invite = try XCTUnwrap(link)
        try await settle()
        XCTAssertEqual(main.core.store.group(g)?.inviteSecret, invite.secret)

        // Die Wartezeit des Tablets endet erst, wenn der Stand des Hauptgeräts angekommen ist (Schranke statt fester Zeit –
        // unter Last dauerte das Zustellen länger als jede Wartezeit).
        let gate = GroupJoinWait.Gate()
        try await GroupJoinWait.$gate.withValue(gate) {
            _ = try await carl.core.joinGroup(invite, name: "Carl")
            XCTAssertFalse(carl.core.store.mailboxCandidates(recipient: tablet.key, now: Store.now()).isEmpty, "auch ans Tablet")
            // Das Hauptgerät entscheidet gleich, das Tablet wartet – und sieht danach, dass Carl schon aufgenommen ist.
            try await deliver(carl, main)
            try await deliver(carl, tablet)
            try await settle()
            gate.open()
            // Obergrenze, falls das Tablet gar nicht wartet (dann schlägt die Prüfung unten fehl, statt zu hängen).
            let guardTask = Task { try? await Task.sleep(nanoseconds: 30_000_000_000); gate.markDecided() }
            await gate.decided()
            guardTask.cancel()
        }
        XCTAssertEqual(pendingCount(tablet), 0, "das Tablet entscheidet nicht noch einmal")
        try await settle()
        for d in [main!, tablet!, anna!] { XCTAssertTrue(d.core.store.groupMembers(g).contains { $0.key == carl.account }, String(d.key.prefix(8))) }
        XCTAssertEqual(carl.core.store.group(g)?.active, true)
    }

    func testSecondaryDecidesWhatOnlyItReceived() async throws {
        // Gruppe nur mit sich selbst: das Hauptgerät bekommt sie trotzdem (ChatRepository.broadcastGroup).
        let g = try await tablet.core.createGroup(name: "Lauftreff", members: [])
        try await settle()
        XCTAssertEqual(main.core.store.group(g)?.active, true)
        let link = await tablet.core.groupInvite(g)
        let invite = try XCTUnwrap(link)
        _ = try await tablet.core.send(OutgoingMessage(text: "Hi"), to: anna.account)
        try await settle()

        // Über die Brücke des Hauptgeräts: das entscheidet das Hauptgerät, nicht das Tablet.
        let secret = try XCTUnwrap(Data(hex: invite.secret))
        await GroupJoinWait.$overrideMs.withValue(100) {
            await DeviceBridge.$bridged.withValue(true) {
                await tablet.core.onJoinRequest(carl.account, JoinRequest(groupId: g, secret: secret, name: "Carl"), me: main.account)
            }
        }
        try await Task.sleep(nanoseconds: 400_000_000)
        XCTAssertEqual(pendingCount(tablet), 0)
        XCTAssertFalse(tablet.core.store.groupMembers(g).contains { $0.key == carl.account })

        // Anna fragt an; nur das Tablet bekommt es (das Hauptgerät ist aus): nach der Wartezeit nimmt es sie auf.
        try await GroupJoinWait.$overrideMs.withValue(200) {
            _ = try await anna.core.joinGroup(invite, name: "Anna")
            try await deliver(anna, tablet)
            XCTAssertFalse(tablet.core.store.groupMembers(g).contains { $0.key == anna.account }, "nicht sofort")
            try await Task.sleep(nanoseconds: 600_000_000)
        }
        XCTAssertTrue(tablet.core.store.groupMembers(g).contains { $0.key == anna.account })
        // Danach kommt alles an – auch die Anfrage beim Hauptgerät, das nichts mehr entscheidet.
        try await settle()
        XCTAssertEqual(anna.core.store.group(g)?.active, true)
        XCTAssertEqual(admins(anna, g), [main.account])
        XCTAssertTrue(main.core.store.groupMembers(g).contains { $0.key == anna.account })
        XCTAssertEqual(main.core.store.groupMembers(g).count, 2)
    }

    func testSecondaryJoinsViaLinkForTheAccount() async throws {
        // Annas Link öffnet das Tablet: die Anfrage kommt vom Konto, aufgenommen sind danach beide eigenen Geräte.
        let g = try await anna.core.createGroup(name: "Brettspiele", members: [carl.account])
        let link = await anna.core.groupInvite(g)
        let invite = try XCTUnwrap(link)
        try await settle()
        _ = try await tablet.core.joinGroup(invite, name: "Ich")
        try await settle()
        XCTAssertTrue(anna.core.store.groupMembers(g).contains { $0.key == main.account })
        XCTAssertEqual(tablet.core.store.group(g)?.active, true)
        XCTAssertEqual(main.core.store.group(g)?.active, true)
        XCTAssertTrue(carl.core.store.groupMembers(g).contains { $0.key == main.account })
    }

    // ---------------------------------------------------------------- Communitys, Verlassen

    func testCommunityAndLeaveReachOwnDevices() async throws {
        let c = try await tablet.core.createCommunity(name: "Nachbarschaft")
        // Gründer ist das Konto (MeshCommunities.create).
        XCTAssertEqual(tablet.core.store.communityTrust(c)?.founder, main.keys.publicKey)
        XCTAssertEqual(CommunityCodec.communityId(founder: main.keys.publicKey, nonce: try XCTUnwrap(tablet.core.store.communityTrust(c)?.nonce)), c)
        try await settle()
        let onMain = try XCTUnwrap(main.core.store.community(c), "Community aus dem Abgleich")
        XCTAssertEqual(onMain.name, "Nachbarschaft")
        let mainIsAdmin = await main.core.isCommunityAdmin(c)
        XCTAssertTrue(mainIsAdmin)
        XCTAssertEqual(main.core.store.group(try XCTUnwrap(onMain.announcement))?.active, true)

        await tablet.core.updateCommunity(c, name: "Nachbarschaft Süd")
        try await settle()
        XCTAssertEqual(main.core.store.community(c)?.name, "Nachbarschaft Süd")

        // Eine Gruppe der Community mit Anna: Anna übernimmt den vom Tablet signierten Community-Stand.
        let garden = try await tablet.core.createCommunityGroup(c, name: "Garten", members: [anna.account])
        try await settle()
        XCTAssertEqual(anna.core.store.group(garden)?.active, true)
        XCTAssertEqual(anna.core.store.community(c)?.name, "Nachbarschaft Süd")
        XCTAssertEqual(Set(anna.core.store.community(c)?.admins.map(\.key) ?? []), [main.account])

        // Das Tablet verlässt die Gruppe: das Hauptgerät ebenso; Anna bleibt (als Admin).
        try await tablet.core.leaveGroup(garden)
        try await settle()
        XCTAssertEqual(main.core.store.group(garden)?.active, false)
        XCTAssertFalse(anna.core.store.groupMembers(garden).contains { $0.key == main.account })
        let annaIsAdmin = await anna.core.isGroupAdmin(garden)
        XCTAssertTrue(annaIsAdmin)

        // Auflösen auf dem Hauptgerät erreicht das Tablet.
        let dissolved = await main.core.dissolveCommunity(c)
        XCTAssertTrue(dissolved)
        try await settle()
        XCTAssertEqual(tablet.core.store.community(c)?.active, false)
    }
}
