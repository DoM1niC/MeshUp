import Foundation
import XCTest
@testable import MeshUpCore

/// Anonyme Gruppen (Pseudonyme) auf allen eigenen Geräten (PseudonymDevicesTest der App, Mehrgeräte Phase 7): Der Schlüssel P geht
/// nur über eine direkte Verbindung in der Nähe und zeitlich entkoppelt an die eigenen Geräte; danach reichen sie einander über
/// Zustellschlüssel weiter – ohne dass ein Umschlag Pseudonym und Konto verknüpft.
final class PseudonymDevicesTests: XCTestCase {
    private let account = KeyPair.generate() // Konto A = Hauptgerät
    private let deviceB = KeyPair.generate() // anderes eigenes Gerät
    private let pseudonym = KeyPair.generate() // P, beigetreten auf A
    private let qA = KeyPair.generate() // Zustellschlüssel von P auf A
    private let qB = KeyPair.generate() // … auf B
    private let carl = KeyPair.generate() // Mitglied der anonymen Gruppe
    private let groupId = "0b8a9c1e-1111-4222-8333-944445555666"

    // ---------------------------------------------------------------- Übergabe nur direkt, zeitlich entkoppelt

    func testThePseudonymOnlyTravelsOverNearbyLinksToOwnDevices() {
        func may(nearby: Bool = true, own: Bool = true, supports: Bool = true, have: [String] = [], active: Bool = true, peer: String = "b") -> Bool {
            PseudonymRules.mayOffer(peer: peer, thisDevice: "a", nearby: nearby, ownDevice: own, supports: supports, haveDevices: have, groupActive: active)
        }
        XCTAssertTrue(may())
        // Über einen Mesh-Node nie – auch nicht als Ende-zu-Ende verschlüsselter Tunnel.
        XCTAssertFalse(TransportKind.relay.nearby)
        XCTAssertTrue(TransportKind.lan.nearby && TransportKind.bluetooth.nearby)
        XCTAssertFalse(may(nearby: false))
        XCTAssertFalse(may(own: false)) // nur Geräte der eigenen aktuellen Liste
        XCTAssertFalse(may(supports: false)) // nur, wer es versteht (Hello)
        XCTAssertFalse(may(have: ["b"])) // hat es schon
        XCTAssertFalse(may(active: false)) // Gruppe verlassen bzw. Beitritt noch offen
        XCTAssertFalse(may(peer: "a")) // nicht an sich selbst
        XCTAssertFalse(may(have: ["c", "d", "e"])) // höchstens vier Geräte je Pseudonym
        // iOS nennt die Fähigkeit jetzt im Hello.
        XCTAssertNotEqual(Messenger.deviceHelloFeatures & Messenger.featureDeviceGroups, 0)
        // Annehmen ebenso nur direkt, nur vom eigenen Gerät, nie über eine Gruppe unter anderer Identität.
        XCTAssertTrue(PseudonymRules.mayAccept(nearby: true, ownDevice: true, conflictingGroup: false))
        XCTAssertFalse(PseudonymRules.mayAccept(nearby: false, ownDevice: true, conflictingGroup: false))
        XCTAssertFalse(PseudonymRules.mayAccept(nearby: true, ownDevice: false, conflictingGroup: false))
        XCTAssertFalse(PseudonymRules.mayAccept(nearby: true, ownDevice: true, conflictingGroup: true))
    }

    func testTheTransferIsNeitherAnEnvelopeNorAnAccountSyncEvent() throws {
        let group = try Payload.group(.update(GroupUpdate(groupId: groupId, name: "G", members: [GroupMember(key: pseudonym.publicKey, name: "Wanderer")],
                                                          admins: [], version: 9))).encode()
        let offer = PseudonymTransfer(kind: PseudonymTransfer.offer, pseudonym: pseudonym.publicKey, privateKey: pseudonym.privateKey, name: "Wanderer",
                                      groupId: groupId, createdAt: 5, group: group, devices: [PseudonymDevice(delivery: qA.publicKey, device: account.publicKey)])
        let back = try PseudonymTransfer.decode(offer.encode())
        XCTAssertEqual(back, offer)
        XCTAssertEqual(back.privateKey, pseudonym.privateKey)
        XCTAssertEqual(back.name, "Wanderer")
        XCTAssertEqual(back.devices.map(\.delivery), [qA.publicKey])
        guard case .group(.update(let u))? = try? Payload.decode(try XCTUnwrap(back.group)) else { return XCTFail("Gruppenstand") }
        XCTAssertEqual(u.groupId, groupId)
        let accept = PseudonymTransfer(kind: PseudonymTransfer.accept, pseudonym: pseudonym.publicKey, delivery: qB.publicKey)
        XCTAssertEqual(try PseudonymTransfer.decode(accept.encode()), accept)
        // Der Abgleich danach gilt nur an Zustellschlüssel, nie von Kontakten und nie über die Brücke.
        let sync = Payload.device(.pseudonymSync(PseudonymSync(items: [PseudonymItem(chat: "g", inner: Data([1]))])))
        XCTAssertTrue(Messenger.ownOnly(sync))
        XCTAssertFalse(Messenger.bridgeable(sync))
        XCTAssertFalse(Messenger.relayable(sync))
        XCTAssertEqual(try Payload.decode(try sync.encode()), sync)
    }

    func testTheTransferWaitsAfterJoiningAndAfterTheLinkComesUp() {
        let joined: Int64 = 1_000_000
        // Gleich nach dem Beitritt verbunden: frühestens nach der Mindestzeit.
        XCTAssertEqual(PseudonymRules.offerAt(createdAt: joined, linkUpAt: joined + 5_000, delay: 60_000), joined + PseudonymRules.minAgeMs)
        // Längst beigetreten: erst nach der zufälligen Wartezeit ab dem Verbindungsaufbau – nicht im selben Moment.
        let link = joined + 3_600_000
        XCTAssertEqual(PseudonymRules.offerAt(createdAt: joined, linkUpAt: link, delay: 60_000), link + 60_000)
        var random = SystemRandomNumberGenerator()
        for _ in 0..<200 {
            XCTAssertTrue((PseudonymRules.offerDelayMinMs...PseudonymRules.offerDelayMaxMs).contains(PseudonymRules.offerDelay(using: &random)))
            XCTAssertTrue((PseudonymRules.fanoutDelayMinMs...PseudonymRules.fanoutDelayMaxMs).contains(PseudonymRules.fanoutDelay(using: &random)))
        }
        // Wirklich zufällig, nicht fest.
        XCTAssertGreaterThan(Set((0..<50).map { _ in PseudonymRules.offerDelay(using: &random) }).count, 40)
        XCTAssertGreaterThanOrEqual(PseudonymRules.minAgeMs, 5 * 60_000)
    }

    // ---------------------------------------------------------------- Weiterreichen ohne Konto-Verknüpfung

    func testMembersReachAllDevicesOfAPseudonymThroughOneEnvelope() throws {
        // Carl kennt nur P und schickt genau einen Umschlag an P – keine Geräteliste, kein zweiter Schlüssel.
        let msg = try Payload.message(MessagePayload(id: "m1", sentAt: 1, text: "Hallo", groupId: "g")).encode()
        let now = Store.now()
        let toP = try EnvelopeCrypto.seal(sender: carl, recipientKey: pseudonym.publicKey, payload: msg, createdAt: now, ttlMs: 60_000).envelope
        XCTAssertEqual(toP.tag, EnvelopeCrypto.tagFor(pseudonym.publicKey))
        // Das Modell der Weiterleiter: Wer zuerst öffnet, quittiert – danach ist der Umschlag überall weg. Mit P allein bekäme also
        // nur ein Gerät die Nachricht.
        var net = [toP]
        XCTAssertEqual(try deliver(&net, [pseudonym]).count, 1)
        XCTAssertTrue(try deliver(&net, [pseudonym]).isEmpty)
        // Deshalb reicht das Gerät, das geöffnet hat, weiter: von P an den Zustellschlüssel von B.
        let sync = PseudonymSync(items: [PseudonymItem(chat: "g", inner: msg, from: carl.publicKey.hex)])
        net.append(try EnvelopeCrypto.seal(sender: pseudonym, recipientKey: qB.publicKey, payload: try Payload.device(.pseudonymSync(sync)).encode(),
                                           createdAt: now, ttlMs: 60_000).envelope)
        let atB = try deliver(&net, [pseudonym, qB])
        XCTAssertEqual(atB.count, 1)
        let opened = try XCTUnwrap(atB.first)
        // B weiß: von P (nur die eigenen Geräte haben P) an seinen Zustellschlüssel – und der Inhalt kam von Carl.
        XCTAssertEqual(opened.0.senderKey, pseudonym.publicKey)
        XCTAssertEqual(opened.1, qB)
        guard case .device(.pseudonymSync(let got)) = try Payload.decode(opened.0.payload), let item = got.items.first else { return XCTFail("Abgleich") }
        XCTAssertEqual(item.from, carl.publicKey.hex)
        guard case .message(let m) = try Payload.decode(item.inner) else { return XCTFail("Nachricht") }
        XCTAssertEqual(m.text, "Hallo")
    }

    func testTheFanoutNeverShowsAnAccountOrDeviceKey() throws {
        let sync = PseudonymSync(items: [PseudonymItem(chat: "g", inner: try Payload.message(MessagePayload(id: "m2", sentAt: 1, text: "x", groupId: "g")).encode())],
                                 devices: [PseudonymDevice(delivery: qA.publicKey, device: account.publicKey), PseudonymDevice(delivery: qB.publicKey, device: deviceB.publicKey)])
        let envelope = try EnvelopeCrypto.seal(sender: pseudonym, recipientKey: qB.publicKey, payload: try Payload.device(.pseudonymSync(sync)).encode(),
                                               createdAt: Store.now(), ttlMs: 60_000).envelope
        // Was Weiterleiter sehen (Kopf): der Tag eines Schlüssels, den außerhalb der eigenen Geräte niemand kennt – weder Konto noch
        // Gerät noch P selbst.
        for k in [account, deviceB, pseudonym] { XCTAssertNotEqual(EnvelopeCrypto.tagFor(k.publicKey), envelope.tag) }
        // Und nirgends im Umschlag stehen Konto- oder Geräteschlüssel im Klartext (auch nicht in der Geräteliste von P).
        let bytes = envelope.encode()
        for k in [account, deviceB, qA, qB] { XCTAssertNil(bytes.range(of: k.publicKey)) }
        // Nur der Zustellschlüssel öffnet ihn – nicht der Geräteschlüssel desselben Geräts, nicht das Konto.
        XCTAssertThrowsError(try EnvelopeCrypto.open(deviceB, try Envelope.decode(bytes)))
        XCTAssertThrowsError(try EnvelopeCrypto.open(account, try Envelope.decode(bytes)))
        XCTAssertEqual(try EnvelopeCrypto.open(qB, try Envelope.decode(bytes)).senderKey, pseudonym.publicKey)
        XCTAssertNotEqual(qA.publicKey, qB.publicKey)
    }

    func testWhoGetsTheFanoutAndWhat() {
        let rows = ["qa": "devA", "qb": "devB", "qc": "devC"]
        // An die anderen Geräte, nicht an sich selbst und nicht an widerrufene (nicht mehr in der eigenen Liste).
        XCTAssertEqual(PseudonymRules.fanoutTargets(rows, thisDevice: "devA", current: ["devA", "devB"]), ["qb"])
        XCTAssertEqual(PseudonymRules.fanoutTargets(rows, thisDevice: "devX", current: ["devA", "devB", "devC"]), ["qa", "qb", "qc"])
        // Was von Mitgliedern kommt: die Gruppe betreffend – Beitrittsanfragen entscheidet das Gerät, das sie öffnete.
        XCTAssertTrue(PseudonymRules.forwardable(.message(MessagePayload(id: "m", sentAt: 1, text: "x", groupId: "g"))))
        XCTAssertFalse(PseudonymRules.forwardable(.message(MessagePayload(id: "m", sentAt: 1, text: "direkt"))))
        XCTAssertTrue(PseudonymRules.forwardable(.reaction(messageId: "m", emoji: "👍", groupId: "g", at: 1)))
        XCTAssertFalse(PseudonymRules.forwardable(.group(.join(JoinRequest(groupId: "g", secret: Data(count: 16), name: "Neu", anonymous: true)))))
        XCTAssertFalse(PseudonymRules.forwardable(.profile(ProfilePayload(name: "Carl", version: 1))))
        XCTAssertFalse(PseudonymRules.forwardable(.device(.deviceList(body: Data(count: 4), sig: Data(count: 64)))))
        XCTAssertTrue(PseudonymRules.forwardable(.unknown(type: "loc")))
        // Was P selbst geschickt hat: wie der Abgleich des Kontos, nur für die Gruppe.
        XCTAssertTrue(PseudonymRules.mirrorable(.group(.leave(groupId: "g", at: 1))))
        XCTAssertTrue(PseudonymRules.mirrorable(.readReceipt(ids: ["m"], at: 1)))
        XCTAssertFalse(PseudonymRules.mirrorable(.device(.ownContact(OwnContact(key: "k", at: 1, saved: true)))))
        XCTAssertFalse(PseudonymRules.mirrorable(.status(.storyDelete(ids: ["s"]))))
        // Inhalte mit Gruppen-ID gehören zu genau dieser Gruppe.
        XCTAssertEqual(PseudonymRules.groupOf(.reaction(messageId: "m", emoji: "👍", groupId: "g", at: 1)), .some("g"))
        XCTAssertEqual(PseudonymRules.groupOf(.message(MessagePayload(id: "m", sentAt: 1, text: "direkt"))), .some(nil))
        XCTAssertEqual(PseudonymRules.groupOf(.readReceipt(ids: ["m"], at: 1)), .none)
    }

    func testBatchesFitTheEnvelope() {
        XCTAssertEqual(PseudonymRules.batches([10, 10, 10]) { $0 <= 100 }, [0..<3])
        XCTAssertEqual(PseudonymRules.batches([40, 40, 40]) { $0 <= 100 }, [0..<2, 2..<3])
        // Ein Eintrag, der allein nicht passt, geht allein (das Versiegeln lehnt ihn dann ab).
        XCTAssertEqual(PseudonymRules.batches([500, 10]) { $0 <= 100 }, [0..<1, 1..<2])
        XCTAssertTrue(PseudonymRules.batches([]) { _ in true }.isEmpty)
        XCTAssertTrue(PseudonymRules.fitsEncoded(10_000))
        XCTAssertFalse(PseudonymRules.fitsEncoded(Envelope.maxSize))
    }

    // ---------------------------------------------------------------- Mehrere Kerne

    private var cores = [Messenger]()

    override func tearDown() async throws {
        for c in cores { await c.stop() }
        cores.removeAll()
    }

    /// Anna tritt Carls Gruppe auf dem Handy anonym als „Wanderer“ bei; ihr Tablet (ein eigenes Gerät in der Nähe, das
    /// FEATURE_DEVICE_GROUPS nennt) bekommt das Pseudonym direkt übergeben – samt Gruppe, aber ohne frühere Nachrichten. Danach
    /// reichen beide einander weiter, was an P ging bzw. was sie als P schickten, und das Tablet schreibt selbst als P.
    func testThePseudonymReachesTheOwnTabletWhichPostsAsThePseudonym() async throws {
        let anna = try await core("Anna")
        let tabletKeys = KeyPair.generate()
        let tablet = try await core("Anna Tablet", keys: tabletKeys)
        let carl = try await core("Carl")
        // Das Tablet spielt ein eigenes Gerät Annas: in Annas Liste, ohne eigene; es kennt Annas Liste und hält Annas Handy für
        // sein eigenes Gerät (zwei iOS-Kerne sind beide Hauptgerät – im echten Leben wäre das Tablet Annas Zweitgerät).
        tablet.store.dropDeviceList(tablet.myKey)
        let proof = try DeviceListBody.proof(deviceKeys: tabletKeys, account: try XCTUnwrap(Data(hex: anna.myKey)))
        let added = await anna.addOwnDevice(key: tabletKeys.publicKey, kind: DeviceListBody.tablet, proof: proof)
        let list = try XCTUnwrap(added)
        let taken = await tablet.receiveDeviceList(from: anna.myKey, body: list.body, sig: list.sig)
        XCTAssertTrue(taken)
        try tablet.store.db.execute("UPDATE listed_devices SET account = ? WHERE key = ?", [.text(tablet.myKey), .text(anna.myKey)])
        let annaIsOwn = await tablet.isOwnDevice(anna.myKey)
        let tabletIsOwn = await anna.isOwnDevice(tablet.myKey)
        XCTAssertTrue(annaIsOwn && tabletIsOwn)
        for c in [anna, tablet] { await c.setPseudonymDeviceTiming(minAgeMs: 0, offerDelayMs: 0, fanoutDelayMs: 0) }

        // Carl gründet die Gruppe, Anna tritt auf dem Handy anonym bei (Umschläge wie aus dem Postfach).
        let id = try await carl.createGroup(name: "Wanderfreunde", members: [])
        let inviteLink = await carl.groupInvite(id)
        let invite = try XCTUnwrap(inviteLink)
        try await anna.joinGroup(invite, name: "Wanderer", anonymous: true)
        let p = try XCTUnwrap(anna.store.group(id)?.selfKey)
        try await settle([anna, carl])
        XCTAssertEqual(anna.store.group(id)?.active, true)
        let early = try await carl.send(OutgoingMessage(text: "Vor dem Tablet"), to: id)
        try await settle([anna, carl])
        XCTAssertNotNil(anna.store.message(early, chat: id))

        // Handy und Tablet verbinden sich in der Nähe: das Handy übergibt P, das Tablet nennt seinen Zustellschlüssel.
        await link(anna, tablet)
        try await eventually("Tablet hat das Pseudonym") { tablet.store.isPseudonym(p) && tablet.store.group(id)?.active == true }
        let g = try XCTUnwrap(tablet.store.group(id))
        XCTAssertEqual(g.selfKey, p)
        XCTAssertEqual(tablet.anonymousName(id), "Wanderer")
        XCTAssertEqual(Set(tablet.store.groupMembers(id).map(\.key)), [carl.myKey, p])
        XCTAssertTrue(tablet.store.messages(chat: id).compactMap { GroupNote.decode($0.text) }.contains { $0.kind == .pseudonymFromOtherDevice && $0.text == "Wanderer" })
        // Frühere Nachrichten bleiben auf dem Handy.
        XCTAssertNil(tablet.store.message(early, chat: id))
        // Kein Kontakt für Carl unter dem Pseudonym, das Tablet ist dem Konto nach nicht in der Gruppe.
        XCTAssertNil(tablet.store.contact(carl.myKey))
        try await eventually("Handy kennt den Zustellschlüssel des Tablets") {
            anna.store.pseudonymDevices(p).contains { $0.device == tablet.myKey && $0.sealed == nil }
        }
        let qTablet = try XCTUnwrap(anna.store.pseudonymDevices(p).first { $0.device == tablet.myKey }?.delivery)
        XCTAssertEqual(tablet.store.pseudonymDevices(p).first { $0.device == tablet.myKey && $0.sealed != nil }?.delivery, qTablet)
        XCTAssertTrue(tablet.store.pseudonymDevices(p).contains { $0.device == anna.myKey && $0.sealed == nil })
        XCTAssertNotEqual(qTablet, tablet.myKey)

        // Carl schreibt an P – nur das Handy bekommt den Umschlag und reicht ihn ans Tablet weiter.
        let fromCarl = try await carl.send(OutgoingMessage(text: "Hallo Wanderer"), to: id)
        let toPhone = try await deliver(carl, to: anna, recipients: [p])
        XCTAssertEqual(toPhone, 1)
        try await eventually("Tablet hat Carls Nachricht") { tablet.store.message(fromCarl, chat: id) != nil }
        let atTablet = try XCTUnwrap(tablet.store.message(fromCarl, chat: id))
        XCTAssertFalse(atTablet.outgoing)
        XCTAssertEqual(atTablet.sender, carl.myKey)
        XCTAssertEqual(atTablet.text, "Hallo Wanderer")

        // Anna schreibt auf dem Handy als P: Carl bekommt es von P, das Tablet als eigene Nachricht.
        let fromPhone = try await anna.send(OutgoingMessage(text: "Vom Handy"), to: id)
        let fromPhoneSent = try await deliver(anna, to: carl, recipients: [carl.myKey])
        XCTAssertEqual(fromPhoneSent, 1)
        XCTAssertEqual(carl.store.message(fromPhone, chat: id)?.sender, p)
        try await eventually("Tablet hat die Nachricht vom Handy") { tablet.store.message(fromPhone, chat: id)?.outgoing == true }

        // Das Tablet schreibt selbst als P: Carl sieht nur P, das Handy hat die Nachricht als eigene.
        let fromTablet = try await tablet.send(OutgoingMessage(text: "Vom Tablet"), to: id)
        let sentByTablet = tablet.store.testEnvelopes(recipients: [carl.myKey])
        XCTAssertEqual(sentByTablet.count, 1)
        let carlKeys = await carl.identity
        for e in sentByTablet {
            XCTAssertEqual(e.mailbox, MailboxState.never)
            XCTAssertEqual(try EnvelopeCrypto.open(carlKeys, try Envelope.decode(e.data)).senderKey.hex, p)
        }
        let fromTabletSent = try await deliver(tablet, to: carl, recipients: [carl.myKey])
        XCTAssertEqual(fromTabletSent, 1)
        let atCarl = try XCTUnwrap(carl.store.message(fromTablet, chat: id))
        XCTAssertEqual(atCarl.sender, p)
        XCTAssertEqual(atCarl.text, "Vom Tablet")
        try await eventually("Handy hat die Nachricht vom Tablet") { anna.store.message(fromTablet, chat: id)?.outgoing == true }

        // Weder Handy noch Tablet haben je etwas zur Gruppe im Abgleich des Kontos verschickt; der Abgleich über P geht an einen
        // Zustellschlüssel, von P, nie ins Postfach.
        for c in [anna, tablet] {
            for e in c.store.testEnvelopes(recipients: [anna.myKey, tablet.myKey]) {
                XCTAssertEqual(e.mailbox, MailboxState.never)
                XCTAssertNotEqual(e.tag, EnvelopeCrypto.tagFor(try XCTUnwrap(Data(hex: e.recipient))).hex)
            }
        }
    }

    func testAnOfferOverTheMeshNodeOrFromAStrangerIsIgnored() async throws {
        let anna = try await core("Anna")
        let other = KeyPair.generate()
        let group = try Payload.group(.update(GroupUpdate(groupId: groupId, name: "G", members: [GroupMember(key: pseudonym.publicKey, name: "Wanderer")],
                                                          admins: [], version: 9))).encode()
        let offer = PseudonymTransfer(kind: PseudonymTransfer.offer, pseudonym: pseudonym.publicKey, privateKey: pseudonym.privateKey, name: "Wanderer",
                                      groupId: groupId, createdAt: 5, group: group).encode()
        // Ein Gerät der eigenen Liste – aber über den Mesh-Node: verworfen.
        let proof = try DeviceListBody.proof(deviceKeys: other, account: try XCTUnwrap(Data(hex: anna.myKey)))
        _ = await anna.addOwnDevice(key: other.publicKey, kind: DeviceListBody.tablet, proof: proof)
        await anna.pseudonymFrame(from: other.publicKey.hex, kind: .relay, body: offer)
        // Kein eigenes Gerät: verworfen.
        await anna.pseudonymFrame(from: carl.publicKey.hex, kind: .lan, body: offer)
        XCTAssertFalse(anna.store.isPseudonym(pseudonym.publicKey.hex))
        XCTAssertNil(anna.store.group(groupId))
        // Direkt vom eigenen Gerät: übernommen (der Schlüssel passt zum Pseudonym).
        await anna.pseudonymFrame(from: other.publicKey.hex, kind: .lan, body: offer)
        XCTAssertTrue(anna.store.isPseudonym(pseudonym.publicKey.hex))
        XCTAssertEqual(anna.store.group(groupId)?.selfKey, pseudonym.publicKey.hex)
        XCTAssertEqual(anna.store.group(groupId)?.active, true)
        let delivery = await anna.ownDeliveryKey(pseudonym.publicKey.hex)
        XCTAssertNotNil(delivery)
        // Ein falscher Schlüssel zu einem anderen Pseudonym: nicht übernommen.
        let wrong = PseudonymTransfer(kind: PseudonymTransfer.offer, pseudonym: qA.publicKey, privateKey: qB.privateKey, name: "X",
                                      groupId: "1b8a9c1e-1111-4222-8333-944445555666", createdAt: 5, group: group).encode()
        await anna.pseudonymFrame(from: other.publicKey.hex, kind: .lan, body: wrong)
        XCTAssertFalse(anna.store.isPseudonym(qA.publicKey.hex))
    }

    // ---------------------------------------------------------------- Hilfen

    private func deliver(_ net: inout [Envelope], _ keys: [KeyPair]) throws -> [(OpenedEnvelope, KeyPair)] {
        var out = [(OpenedEnvelope, KeyPair)]()
        net = try net.filter { e in
            guard let owner = keys.first(where: { EnvelopeCrypto.tagFor($0.publicKey) == e.tag }) else { return true }
            out.append((try EnvelopeCrypto.open(owner, e), owner))
            return false
        }
        return out
    }

    private func core(_ name: String, keys: KeyPair = KeyPair.generate()) async throws -> Messenger {
        let m = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await m.setProfileName(name)
        await m.start()
        await m.engine.setPseudonymDoneDelay(0)
        cores.append(m)
        return m
    }

    /// Beide Engines über einen Speicher-Strom verbinden – als WLAN.
    private func link(_ a: Messenger, _ b: Messenger) async {
        let (x, y) = MemoryStream.pair()
        let ea = await a.engine
        let eb = await b.engine
        async let one = ea.accept(stream: x, kind: .lan, initiator: true)
        async let two = eb.accept(stream: y, kind: .lan, initiator: false)
        _ = await (one, two)
    }

    /// Wartende Umschläge von [from] an [recipients] wie aus dem Postfach über die Engine von [to] zustellen.
    @discardableResult
    private func deliver(_ from: Messenger, to: Messenger, recipients: [String], file: StaticString = #filePath, line: UInt = #line) async throws -> Int {
        let pending = from.store.testEnvelopes(recipients: recipients)
        for e in pending {
            let intake = await to.engine.receiveFromMailbox(e.data)
            XCTAssertEqual(intake, .accepted, file: file, line: line)
            await from.envelopeDelivered(e)
            from.store.deleteEnvelope(e.id)
        }
        return pending.count
    }

    /// Umschläge zwischen Kernen (an ihre Identität bzw. Pseudonyme) zustellen, bis nichts mehr wartet.
    private func settle(_ peers: [Messenger], file: StaticString = #filePath, line: UInt = #line) async throws {
        for _ in 0..<12 {
            var moved = 0
            for a in peers {
                for b in peers where a.myKey != b.myKey {
                    moved += try await deliver(a, to: b, recipients: [b.myKey] + b.store.pseudonyms().map(\.key), file: file, line: line)
                }
            }
            if moved == 0 { return }
        }
        XCTFail("Zustellung kommt nicht zur Ruhe", file: file, line: line)
    }
}
