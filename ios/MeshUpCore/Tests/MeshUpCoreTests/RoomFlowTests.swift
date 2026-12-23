import Foundation
import XCTest
@testable import MeshUpCore

/// Ganze Abläufe iPhone → Android-Gerät zwischen zwei Kernen über einen Speicher-Strom: Das Android-Gerät ist simuliert – ein
/// iOS-Kern, der sich in INFO als App meldet („1.9.0“) und die empfangene Datei so liest, wie die App ihre eigene liest
/// (Room-Datenbank über [AndroidPairSource]). Auf einem echten Android-Gerät ist das nicht geprüft; die Formate prüfen
/// IosRoomVectorsTest.kt (JVM) und die Vektoren.
final class RoomFlowTests: XCTestCase {
    private var dirs: [URL] = []

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("room-flow-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
    }

    private struct WaitTimeout: Error {}

    private func waitFor(_ what: String, timeout: TimeInterval = 60, _ condition: () async -> Bool) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if await condition() { return }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        XCTFail("Zeitüberschreitung: \(what)")
        throw WaitTimeout()
    }

    /// Beide Engines über einen Speicher-Strom verbinden – als WLAN (direkt).
    private func link(_ a: Messenger, _ b: Messenger) async throws {
        let (x, y) = MemoryStream.pair()
        let ea = await a.engine
        let eb = await b.engine
        async let one = ea.accept(stream: x, kind: .lan, initiator: true)
        async let two = eb.accept(stream: y, kind: .lan, initiator: false)
        _ = await (one, two)
    }

    /// Hauptgerät mit allem aus [Messenger.fillRoomTestData].
    private func primary(_ dir: URL, secrets: MemorySecretStore) async throws -> (Messenger, RoomTestData) {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let a = try RoomArchiveTests.primary(dir.appendingPathComponent("meshup.sqlite"), secrets: secrets)
        await a.ensureOwnList()
        let d = try await a.fillRoomTestData(dir: dir)
        return (a, d)
    }

    /// Hat [copy] die Chats, Gruppe, Liste, Feed und das Profil von [original]?
    private func assertSameAccount(_ copy: Store, _ original: Store, _ d: RoomTestData, myKey: String, file: StaticString = #filePath, line: UInt = #line) {
        for chat in [d.bert, d.carla, d.group, d.list] {
            XCTAssertEqual(RoomArchiveTests.transferable(copy, chat: chat), RoomArchiveTests.transferable(original, chat: chat), chat, file: file, line: line)
        }
        XCTAssertEqual(copy.contact(d.bert)?.name, "Bert", file: file, line: line)
        XCTAssertEqual(copy.image(chat: d.bert, id: d.ids["photo"]!), original.image(chat: d.bert, id: d.ids["photo"]!), file: file, line: line)
        XCTAssertEqual(copy.group(d.group)?.name, "Wanderclub", file: file, line: line)
        XCTAssertEqual(copy.groupMembers(d.group).count, 3, file: file, line: line)
        XCTAssertEqual(copy.broadcastList(d.list)?.name, "Familie", file: file, line: line)
        XCTAssertEqual(copy.allFeedRows().map(\.id), [d.post], file: file, line: line)
        XCTAssertEqual(copy.setting("profile.name"), "Anna", file: file, line: line)
        XCTAssertEqual(copy.avatar(of: myKey), original.avatar(of: myKey), file: file, line: line)
    }

    private func isConfirm(_ s: PairPrimaryState?) -> Bool {
        if case .confirm = s { return true }
        return false
    }

    private func isDone(_ s: PairPrimaryState?) -> Bool {
        if case .done = s { return true }
        return false
    }

    private func isConfirm(_ s: PairSecondaryState?) -> Bool {
        if case .confirm = s { return true }
        return false
    }

    private func isDone(_ s: PairSecondaryState?) -> Bool {
        if case .done = s { return true }
        return false
    }

    /// iPhone (Hauptgerät) koppelt ein Android-Gerät: Es bekommt die Kopplungsdatei der App (Room) statt der iOS-Datenbank,
    /// übernimmt sie, steht in der neuen Liste und hat danach Chats, Gruppe, Liste, Feed und Profil.
    func testIphonePairsAndroidDevice() async throws {
        let root = try tempDir()
        let dirA = root.appendingPathComponent("a", isDirectory: true)
        let dirN = root.appendingPathComponent("n", isDirectory: true)
        try FileManager.default.createDirectory(at: dirN, withIntermediateDirectories: true)
        let (a, d) = try await primary(dirA, secrets: MemorySecretStore())
        await a.start()

        let secretsN = MemorySecretStore()
        let n = PairIncoming(dataDirectory: dirN, configuration: MessengerConfiguration(databasePath: nil, nodes: []), secrets: secretsN,
                             deviceName: "Pixel 9", appVersion: "1.9.0")
        n.start()
        try await waitFor("Code") { n.state?.code != nil && n.messenger != nil }
        let code = try XCTUnwrap(n.state?.code)
        try await link(a, try XCTUnwrap(n.messenger))

        let out = PairOutgoing(messenger: a, dataDirectory: dirA, ownName: "iPhone", appVersion: "ios-test")
        out.start(code)
        try await waitFor("Rückfrage am Hauptgerät") { isConfirm(out.state?.step) }
        out.answer(.full)
        try await waitFor("Rückfrage am neuen Gerät") { isConfirm(n.state?.step) }
        n.accept(true)
        try await waitFor("fertig am Hauptgerät") { isDone(out.state?.step) }
        try await waitFor("fertig am neuen Gerät") { isDone(n.state?.step) }
        guard case .done(let name, let list, _, _) = out.state?.step else { return XCTFail("nicht fertig") }
        XCTAssertEqual(name, "Pixel 9")
        XCTAssertTrue(list.devices.contains { $0.key == code.deviceKey && !$0.primary })

        let pathN = dirN.appendingPathComponent("meshup.sqlite").path
        try await n.finish(databasePath: pathN)
        let sec = try XCTUnwrap(try Messenger.open(secrets: secretsN, configuration: MessengerConfiguration(databasePath: pathN, nodes: [])))
        XCTAssertEqual(sec.myKey, a.myKey)
        let secPrimary = await sec.isPrimary
        XCTAssertFalse(secPrimary)
        assertSameAccount(sec.store, a.store, d, myKey: a.myKey)
        XCTAssertEqual(sec.store.listedDevices(a.myKey).map(\.key).sorted(), [a.myKey, code.deviceKey].sorted())
        await a.stop()
    }

    private func isConfirm(_ s: MoveSenderState?) -> Bool {
        if case .confirm = s { return true }
        return false
    }

    private func isDone(_ s: MoveSenderState?) -> Bool {
        if case .done = s { return true }
        return false
    }

    private func isConfirm(_ s: MoveReceiverState?) -> Bool {
        if case .confirm = s { return true }
        return false
    }

    private func isDone(_ s: MoveReceiverState?) -> Bool {
        if case .done = s { return true }
        return false
    }

    /// Konto vom iPhone auf ein Android-Handy umziehen: Das neue Handy bekommt die Umzugsdatei der App (Schlüssel, DataStore,
    /// Room-Datenbank, Dateien), übernimmt sie als Hauptgerät; das iPhone hält fest und setzt sich zurück. Dabei: Entwürfe, Sterne,
    /// Geplantes und die eigene P2P-Datei (versiegelt, wieder geöffnet).
    func testIphoneMovesToAndroid() async throws {
        let root = try tempDir()
        let dirA = root.appendingPathComponent("a", isDirectory: true)
        let dirN = root.appendingPathComponent("n", isDirectory: true)
        try FileManager.default.createDirectory(at: dirN, withIntermediateDirectories: true)
        let secretsA = MemorySecretStore()
        let (a, d) = try await primary(dirA, secrets: secretsA)
        await a.saveDraft("Bis morgen @Carla", mentions: [Mention(id: d.carla, start: 11, length: 6)], chat: d.carla)
        a.store.setStarred(chat: d.bert, id: "in-1", true)
        await a.schedule("Später", to: d.bert, at: Store.now() + 3_600_000)
        await a.start()

        let n = MoveIncoming(dataDirectory: dirN, configuration: MessengerConfiguration(databasePath: nil, nodes: []), deviceName: "Pixel 9",
                             kind: MoveCode.phone, appVersion: "2.7.0", timeouts: MoveIncoming.timeouts)
        n.start()
        try await waitFor("Code") { n.state?.code != nil && n.messenger != nil }
        let code = try XCTUnwrap(n.state?.code)
        try await link(a, try XCTUnwrap(n.messenger))
        let out = MoveOutgoing(messenger: a, secrets: secretsA, dataDirectory: dirA, ownName: "iPhone", appVersion: "ios-test", timeouts: MoveOutgoing.timeouts)
        out.offlineAfter = 0.1
        out.resetAfter = 0.3
        let noRefusal = await out.refusal()
        XCTAssertNil(noRefusal)
        out.startCode(code)
        try await waitFor("Rückfrage am iPhone") { isConfirm(out.state?.step) }
        out.answer(MoveOptions(media: true, videos: true))
        try await waitFor("Rückfrage am neuen Handy") { isConfirm(n.state?.step) }
        n.accept(true)
        try await waitFor("fertig am iPhone") { isDone(out.state?.step) }
        try await waitFor("fertig am neuen Handy") { isDone(n.state?.step) }
        XCTAssertTrue(out.committed)

        let secretsN = MemorySecretStore()
        let pathN = dirN.appendingPathComponent("meshup.sqlite").path
        try await n.finish(databasePath: pathN, secrets: secretsN)
        XCTAssertEqual(try secretsN.read(IdentityStore.identityName), try secretsA.read(IdentityStore.identityName))
        let moved = try XCTUnwrap(try Messenger.open(secrets: secretsN, configuration: MessengerConfiguration(databasePath: pathN, nodes: [])))
        XCTAssertEqual(moved.myKey, a.myKey)
        let primary = await moved.isPrimary
        XCTAssertTrue(primary)
        assertSameAccount(moved.store, a.store, d, myKey: a.myKey)
        XCTAssertEqual(moved.store.chatSettings(d.carla).draft, "Bis morgen @Carla")
        XCTAssertEqual(moved.store.draftMentions(d.carla, text: "Bis morgen @Carla"), [Mention(id: d.carla, start: 11, length: 6)])
        XCTAssertEqual(moved.store.starredIds(chat: d.bert), ["in-1"])
        XCTAssertEqual(moved.store.scheduled(chat: d.bert).map(\.text), ["Später"])
        let fileId = try XCTUnwrap(a.store.message(d.ids["file"]!, chat: d.bert)?.media?.file?.fileId)
        let row = try XCTUnwrap(moved.store.file(fileId))
        XCTAssertTrue(row.complete && row.own, "eigene Datei fertig und weiter lieferbar")
        let original = try XCTUnwrap(a.store.file(fileId))
        let plainA = await a.files.plainURL(fileId: fileId, name: original.name)
        let plainN = await moved.files.plainURL(fileId: fileId, name: row.name)
        XCTAssertEqual(try Data(contentsOf: plainN), try Data(contentsOf: plainA))
        let notice = await moved.takeMoveNotice()
        XCTAssertTrue(notice)
    }
}
