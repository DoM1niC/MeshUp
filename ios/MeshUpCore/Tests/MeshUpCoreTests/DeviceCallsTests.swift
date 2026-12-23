import Foundation
import os
import XCTest
@testable import MeshUpCore

/// Anrufe mit mehreren Geräten je Konto (CallManager.kt, Hello.FEATURE_DEVICE_CALLS) zwischen echten Kernen, direkt verbunden
/// (Speicher-Strom als WLAN): Carl ruft Anna an, die ein Handy (Konto) und ein Tablet hat. Das Tablet ist ein eigener Kern, der
/// in Annas signierter Liste steht (iOS ist selbst nie Zweitgerät – das Tablet spielt eins, ohne eigene Liste). Was das Tablet
/// an Signalen bekommt, hält ein Mitschnitt fest. Weitere eigene Geräte Annas sind nur Schlüssel in ihrer Liste: Ihren
/// Anrufstand (DEVICE_STATE) spielt der Test Annas CallManager direkt zu.
final class DeviceCallsTests: XCTestCase {
    private var cores: [Messenger] = []

    override func tearDown() async throws {
        for c in cores { await c.stop() }
        cores = []
    }

    // ---------------------------------------------------------------- Regeln

    func testCallDevicesAccountFirstWithoutDesktops() async throws {
        let anna = try await core("Anna")
        let devices = (0..<3).map { _ in KeyPair.generate() }
        try await addDevice(anna, devices[0], kind: DeviceListBody.tablet)
        try await addDevice(anna, devices[1], kind: DeviceListBody.desktop)
        try await addDevice(anna, devices[2], kind: DeviceListBody.phone)
        let a = anna.myKey
        let listed = await anna.callDevices(a)
        XCTAssertEqual(listed, [a] + [devices[0], devices[2]].map(\.publicKey.hex).sorted(), "das Konto zuerst, ohne Computer")
        // Ohne Liste: nur das Konto.
        let stranger = KeyPair.generate().publicKey.hex
        let alone = await anna.callDevices(stranger)
        XCTAssertEqual(alone, [stranger])
        // Eigene Geräte: alle außer diesem; ein Gerät der Liste spricht für das Konto.
        let own = await anna.callOwnDevices()
        XCTAssertEqual(own, [devices[0], devices[2]].map(\.publicKey.hex).sorted())
        let ownTablet = await anna.callIsOwnDevice(devices[0].publicKey.hex)
        let ownThis = await anna.callIsOwnDevice(a)
        let ownStranger = await anna.callIsOwnDevice(stranger)
        XCTAssertTrue(ownTablet)
        XCTAssertFalse(ownThis)
        XCTAssertFalse(ownStranger)
        let account = await anna.callAccount(devices[2].publicKey.hex)
        XCTAssertEqual(account, a)
        let myAccount = await anna.callManager.myAccount
        XCTAssertEqual(myAccount, a)
    }

    // ---------------------------------------------------------------- Anrufer: alle Geräte eines Kontos

    func testFirstAcceptWinsAndTheOtherDeviceStopsRinging() async throws {
        let w = try await world()
        let callId = try await w.carl.callManager.startCall(w.anna.myKey)
        try await eventually("klingelt bei Anna auf Handy und Tablet") {
            let a = await w.anna.callManager.state
            let t = await w.tablet.callManager.state
            return a?.phase == .incoming && t?.phase == .incoming && a?.callId == callId && t?.callId == callId
        }
        let calling = await w.carl.callManager.state
        XCTAssertEqual(calling?.peerKey, w.anna.myKey, "angerufen wird das Konto")
        XCTAssertEqual(calling?.name, "Anna")

        // Das Tablet nimmt an: Carl spricht mit dem Tablet, Annas Handy verstummt mit „anderswo angenommen“.
        await w.tablet.callManager.accept()
        try await eventually("verbunden mit dem Tablet") {
            let c = await w.carl.callManager.state?.phase
            let t = await w.tablet.callManager.state?.phase
            return c == .connected && t == .connected
        }
        try await eventually("Handy: anderswo angenommen") { await w.anna.callManager.state?.end == .answeredElsewhere }
        let connected = await w.carl.callManager.state
        XCTAssertEqual(connected?.peerKey, w.anna.myKey)
        // Der Eintrag folgt dem Zustand „beendet“ (finish schreibt ihn danach).
        try await eventually("Handy: Anruf im Log") { await w.anna.callLog().contains { $0.id == callId } }
        let annaLog = await w.anna.callLog().first { $0.id == callId }
        XCTAssertEqual(annaLog?.status, .completed, "kein verpasster Anruf")
        XCTAssertEqual(annaLog?.durationSec, 0)

        await w.carl.callManager.hangUp()
        try await eventually("Tablet: beendet") { await w.tablet.callManager.state?.end == .ended }
    }

    func testDeclineOnOneDeviceEndsTheCallEverywhere() async throws {
        let w = try await world()
        let callId = try await w.carl.callManager.startCall(w.anna.myKey)
        try await eventually("klingelt auf beiden Geräten") {
            let a = await w.anna.callManager.state?.phase
            let t = await w.tablet.callManager.state?.phase
            return a == .incoming && t == .incoming
        }
        await w.anna.callManager.decline()
        try await eventually("Carl: abgelehnt") { await w.carl.callManager.state?.end == .declined }
        try await eventually("Tablet: anderswo abgelehnt") { await w.tablet.callManager.state?.end == .declinedElsewhere }
        // Dem Tablet sagt es auch Anna selbst (DEVICE_STATE „abgelehnt“), der Anrufer ebenfalls (END „anderswo abgelehnt“).
        try await eventually("DEVICE_STATE an das Tablet") {
            w.log.has(from: w.anna.myKey, type: CallSignal.deviceState, reason: CallSignal.deviceDeclined, callId: callId)
        }
        XCTAssertTrue(w.log.has(from: w.carl.myKey, type: CallSignal.end, reason: CallSignal.reasonDeclinedElsewhere, callId: callId))
        try await eventually("Tablet: Anruf im Log") { await w.tablet.callLog().contains { $0.id == callId } }
        let tabletLog = await w.tablet.callLog().first { $0.id == callId }
        XCTAssertEqual(tabletLog?.status, .declined)
    }

    func testAnsweredOnThePhoneTheTabletStopsAndLearnsAnnaIsBusy() async throws {
        let w = try await world()
        let callId = try await w.carl.callManager.startCall(w.anna.myKey)
        try await eventually("klingelt auf beiden Geräten") {
            let a = await w.anna.callManager.state?.phase
            let t = await w.tablet.callManager.state?.phase
            return a == .incoming && t == .incoming
        }
        await w.anna.callManager.accept()
        try await eventually("Tablet: anderswo angenommen") { await w.tablet.callManager.state?.end == .answeredElsewhere }
        try await eventually("Anna meldet „telefoniert“") {
            w.log.has(from: w.anna.myKey, type: CallSignal.deviceState, reason: CallSignal.deviceBusy, callId: callId)
        }
        XCTAssertTrue(w.log.has(from: w.carl.myKey, type: CallSignal.end, reason: CallSignal.reasonElsewhere, callId: callId))
        await w.anna.callManager.hangUp()
        try await eventually("Anna meldet „frei“") {
            w.log.has(from: w.anna.myKey, type: CallSignal.deviceState, reason: CallSignal.deviceIdle, callId: "")
        }
    }

    // ---------------------------------------------------------------- Eigene Geräte (DEVICE_STATE)

    func testOwnDeviceOnThePhoneMakesTheWholeAccountBusy() async throws {
        let other = KeyPair.generate()
        let w = try await world(more: [other])
        let a = w.anna.callManager

        // Von einem fremden Gerät zählt kein Anrufstand.
        await a.frame(from: w.carl.myKey, type: CallFrame.signal, body: busy("fremd").encode())
        let strangerBusy = await a.accountBusy(nil)
        XCTAssertFalse(strangerBusy)

        // Annas anderes Gerät telefoniert: Anna kann nicht anrufen, Carl hört „besetzt“ – auch auf dem Tablet ist Schluss.
        await a.frame(from: other.publicKey.hex, type: CallFrame.signal, body: busy("woanders").encode())
        do {
            _ = try await a.startCall(w.carl.myKey)
            XCTFail("Anruf trotz telefonierendem eigenem Gerät")
        } catch let e as CallStartError {
            XCTAssertEqual(e, .otherDevice)
        }
        let callId = try await w.carl.callManager.startCall(w.anna.myKey)
        try await eventually("Carl: besetzt") { await w.carl.callManager.state?.end == .busy }
        try await eventually("Tablet: besetzt") { await w.tablet.callManager.state?.end == .busyElsewhere }
        let annaState = await a.state
        XCTAssertNil(annaState, "bei Anna klingelt es nicht")
        try await eventually("verpasst bei Anna") { await w.anna.callLog().first { $0.id == callId }?.status == .missed }

        // Wieder frei.
        await a.frame(from: other.publicKey.hex, type: CallFrame.signal, body: CallSignal(callId: "", type: CallSignal.deviceState).encode())
        let stillBusy = await a.accountBusy(nil)
        XCTAssertFalse(stillBusy)
    }

    func testOwnDeviceAnswersOrDeclinesWhileThisOneRings() async throws {
        let other = KeyPair.generate()
        let w = try await world(more: [other])
        let a = w.anna.callManager

        // Angenommen auf dem anderen Gerät: hier ohne „verpasst“ zu Ende.
        let first = try await w.carl.callManager.startCall(w.anna.myKey)
        try await eventually("klingelt bei Anna") { await a.state?.phase == .incoming }
        await a.frame(from: other.publicKey.hex, type: CallFrame.signal, body: busy(first).encode())
        let answered = await a.state
        XCTAssertEqual(answered?.end, .answeredElsewhere)
        let log = await w.anna.callLog().first { $0.id == first }
        XCTAssertEqual(log?.status, .completed)
        await w.carl.callManager.hangUp()
        try await eventually("alle ohne Anruf") { await self.idle(w) }

        // Abgelehnt auf dem anderen Gerät: auch hier abgelehnt.
        let idle = CallSignal(callId: "", type: CallSignal.deviceState, reason: CallSignal.deviceIdle)
        await a.frame(from: other.publicKey.hex, type: CallFrame.signal, body: idle.encode())
        let second = try await w.carl.callManager.startCall(w.anna.myKey)
        try await eventually("klingelt wieder") {
            let s = await a.state
            return s?.phase == .incoming && s?.callId == second
        }
        let declined = CallSignal(callId: second, type: CallSignal.deviceState, reason: CallSignal.deviceDeclined)
        await a.frame(from: other.publicKey.hex, type: CallFrame.signal, body: declined.encode())
        let ended = await a.state
        XCTAssertEqual(ended?.end, .declinedElsewhere)
        await w.carl.callManager.hangUp()
    }

    // ---------------------------------------------------------------- Gruppenanrufe

    func testGroupCallInvitesEveryDeviceAndOneJoinsPerAccount() async throws {
        let annaKeys = middleKeys()
        let low = keys { $0.publicKey.hex < annaKeys.publicKey.hex }
        let high = keys { $0.publicKey.hex > annaKeys.publicKey.hex }
        let w = try await world(anna: annaKeys, more: [low, high])
        let group = try await w.carl.createGroup(name: "Team", members: [w.anna.myKey])
        try await eventually("Gruppe bei Anna", timeout: 15) { await w.anna.group(group)?.active == true }

        // Carl lädt alle passenden Geräte Annas ein (beide verstehen Mehrgeräte-Anrufe).
        let callId = try await w.carl.callManager.startGroupCall(group)
        try await eventually("klingelt bei Anna") { await w.anna.callManager.state?.phase == .incoming }
        try await eventually("Einladung ans Tablet") { w.log.has(from: w.carl.myKey, type: CallSignal.invite, callId: callId) }

        // Anna tritt bei: Das Tablet verstummt („anderswo angenommen“).
        await w.anna.callManager.accept()
        try await eventually("Tablet: anderswo beigetreten") {
            w.log.has(from: w.carl.myKey, type: CallSignal.end, reason: CallSignal.reasonElsewhere, callId: callId)
        }
        let end = try XCTUnwrap(w.log.all.last { $0.signal.type == CallSignal.end })
        XCTAssertEqual(end.signal.groupId, group)
        try await eventually("Anna im Anruf") {
            let s = await w.anna.callManager.state
            return s?.phase == .connected && s?.end == nil
        }

        // Ein anderes eigenes Gerät meldet sich im selben Anruf: Es bleibt, wer den kleineren Schlüssel hat.
        await w.anna.callManager.frame(from: high.publicKey.hex, type: CallFrame.signal, body: busy(callId).encode())
        let stays = await w.anna.callManager.state
        XCTAssertNil(stays?.end, "Anna hat den kleineren Schlüssel – bleibt")
        await w.anna.callManager.frame(from: low.publicKey.hex, type: CallFrame.signal, body: busy(callId).encode())
        let left = await w.anna.callManager.state
        XCTAssertEqual(left?.end, .joinedElsewhere, "das Gerät mit dem kleineren Schlüssel bleibt drin")
        try await eventually("Carl: Anna ist gegangen") {
            let s = await w.carl.callManager.state
            return s == nil || s?.end != nil || s?.participants.first { $0.key == w.anna.myKey }?.state == .left
        }
        let annaLog = await w.anna.callLog().first { $0.id == callId }
        XCTAssertEqual(annaLog?.status, .completed)
    }

    // ---------------------------------------------------------------- Hilfen

    private struct World {
        let anna: Messenger
        let tablet: Messenger
        let carl: Messenger
        let log: SignalLog
    }

    /// Anna (Handy = Konto) mit Tablet und [more] weiteren Geräten in ihrer Liste; Carl kennt Anna und ihre Liste. Alle drei
    /// Kerne direkt verbunden; Carl weiß, dass das Tablet Mehrgeräte-Anrufe versteht.
    private func world(anna annaKeys: KeyPair = KeyPair.generate(), more: [KeyPair] = []) async throws -> World {
        let tabletKeys = KeyPair.generate()
        let anna = try await core("Anna", keys: annaKeys)
        // Derselbe Name wie das Konto: Das Profil eines Zweitgeräts gilt bei anderen für das ganze Konto (wie in der App).
        let tablet = try await core("Anna", keys: tabletKeys)
        let carl = try await core("Carl")
        // Das Tablet spielt Zweitgerät: ohne eigene Liste (sonst gälte es bei anderen als eigenes Konto).
        tablet.store.dropDeviceList(tablet.myKey)
        try await addDevice(anna, tabletKeys, kind: DeviceListBody.tablet)
        for k in more { try await addDevice(anna, k, kind: DeviceListBody.phone) }
        try await anna.addContact(await carl.contactCard())
        try await carl.addContact(await anna.contactCard())
        try await tablet.addContact(await carl.contactCard())

        let log = SignalLog()
        let manager = tablet.callManager
        await tablet.engine.setCallFrames { peer, _, type, body in
            if type == CallFrame.signal, let s = try? CallSignal.decode(body) { log.add(peer, s) }
            await manager.frame(from: peer, type: type, body: body)
        }

        await link(anna, tablet)
        await link(carl, anna)
        await link(carl, tablet)
        let expected = Set([anna.myKey, tablet.myKey] + more.map(\.publicKey.hex))
        try await eventually("Carl kennt Annas Geräte") { Set(carl.store.listedDevices(anna.myKey).map(\.key)) == expected }
        try await eventually("Namen") { await carl.contact(anna.myKey)?.name == "Anna" }
        return World(anna: anna, tablet: tablet, carl: carl, log: log)
    }

    private func core(_ name: String, keys: KeyPair = KeyPair.generate()) async throws -> Messenger {
        let m = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        await m.setProfileName(name)
        await m.start()
        cores.append(m)
        return m
    }

    private func addDevice(_ m: Messenger, _ device: KeyPair, kind: Int) async throws {
        let proof = try DeviceListBody.proof(deviceKeys: device, account: try XCTUnwrap(Data(hex: m.myKey)))
        let added = await m.addOwnDevice(key: device.publicKey, kind: kind, proof: proof)
        XCTAssertNotNil(added)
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

    private func idle(_ w: World) async -> Bool {
        let a = await w.anna.callManager.state
        let t = await w.tablet.callManager.state
        let c = await w.carl.callManager.state
        return a == nil && t == nil && c == nil
    }

    private func busy(_ callId: String) -> CallSignal {
        CallSignal(callId: callId, type: CallSignal.deviceState, reason: CallSignal.deviceBusy)
    }

    /// Schlüssel aus der Mitte des Bereichs – so gibt es sicher kleinere und größere.
    private func middleKeys() -> KeyPair {
        keys { ("4"..."b").contains($0.publicKey.hex.prefix(1)) }
    }

    private func keys(_ fits: (KeyPair) -> Bool) -> KeyPair {
        while true {
            let k = KeyPair.generate()
            if fits(k) { return k }
        }
    }
}

/// Mitschnitt der Anrufsignale, die das Tablet bekommt.
private final class SignalLog: @unchecked Sendable {
    private let lock = OSAllocatedUnfairLock()
    private var list = [(from: String, signal: CallSignal)]()

    func add(_ from: String, _ s: CallSignal) { lock.withLockUnchecked { list.append((from, s)) } }

    var all: [(from: String, signal: CallSignal)] { lock.withLockUnchecked { list } }

    func has(from: String, type: Int, reason: Int? = nil, callId: String? = nil) -> Bool {
        all.contains { e in
            e.from == from && e.signal.type == type && (reason == nil || e.signal.reason == reason) && (callId == nil || e.signal.callId == callId)
        }
    }
}

extension Store {
    /// Test: Liste eines Kontos vergessen (das Tablet spielt so ein Zweitgerät ohne eigene Liste).
    func dropDeviceList(_ account: String) {
        try? db.execute("DELETE FROM listed_devices WHERE account = ?", [.text(account)])
        try? db.execute("DELETE FROM device_lists WHERE account = ?", [.text(account)])
    }
}
