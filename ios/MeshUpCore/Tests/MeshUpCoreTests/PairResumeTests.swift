import Foundation
import XCTest
@testable import MeshUpCore

/// Neues Gerät nach einem Neustart der App (PairingManager.startLink der App: „Mit Teilstand derselbe Code wie zuvor“): Ein
/// Teilstand von höchstens 48 Stunden bleibt beim Start liegen ([PairIncoming.applyPending]), samt vorläufigem Geräteschlüssel
/// im Schlüsselbund; der nächste Code hat denselben Schlüssel und dasselbe Geheimnis – das Hauptgerät setzt dort fort.
final class PairResumeTests: XCTestCase {
    private var dirs: [URL] = []

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("pair-resume-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
    }

    private func waitFor(_ what: String, timeout: TimeInterval = 20, _ condition: () async -> Bool) async throws {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if await condition() { return }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        XCTFail("Zeitüberschreitung: \(what)")
    }

    /// Teilstand wie nach einer abgebrochenen Übertragung: Datei, Angaben (gespeichert vor [age] ms), Schlüssel im Schlüsselbund.
    private func partial(root: URL, secrets: SecretStore, device: KeyPair, secret: Data, age: Int64) throws -> (account: String, work: URL) {
        let work = root.appendingPathComponent(PairIncoming.workName, isDirectory: true)
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true)
        try Data(repeating: 7, count: 4096).write(to: work.appendingPathComponent("in.meshup"))
        let account = KeyPair.generate().publicKey.hex
        let meta = PairingStore.Incoming(account: account, primary: account, accountName: "Anna", snapshot: Crypto.randomBytes(16).hex,
                                         createdAt: Store.now() - age, content: PairContent.previews.wire, size: 3 * 1024 * 1024,
                                         block: PairProtocol.minBlock, fingerprint: Crypto.randomBytes(32).hex, savedAt: Store.now() - age,
                                         secret: secret.hex, device: device.publicKey.hex)
        try JSONEncoder().encode(meta).write(to: work.appendingPathComponent("in.state"))
        try secrets.write(PairingArchive.pendingDeviceName, device.privateKey)
        return (account, work)
    }

    func testRestartResumesWithTheSameCode() async throws {
        let root = try tempDir()
        let secrets = MemorySecretStore()
        let device = KeyPair.generate()
        let secret = Crypto.randomBytes(PairCode.secretSize)
        let (account, work) = try partial(root: root, secrets: secrets, device: device, secret: secret, age: 47 * 3600_000)
        // Start der App: nichts zu übernehmen, der Teilstand bleibt.
        XCTAssertFalse(PairIncoming.applyPending(dataDirectory: root, databasePath: root.appendingPathComponent("meshup.sqlite").path, secrets: secrets))
        XCTAssertTrue(FileManager.default.fileExists(atPath: work.appendingPathComponent("in.meshup").path))
        XCTAssertEqual(try secrets.read(PairingArchive.pendingDeviceName), device.privateKey)
        let shown = PairIncoming.partial(dataDirectory: root, secrets: secrets)
        XCTAssertEqual(shown?.accountName, "Anna")
        XCTAssertEqual(shown?.size, 3 * 1024 * 1024)

        let n = PairIncoming(dataDirectory: root, configuration: MessengerConfiguration(databasePath: nil, nodes: []), secrets: secrets,
                             deviceName: "iPad", appVersion: "ios-test")
        XCTAssertTrue(n.resuming)
        n.start()
        try await waitFor("Code") { n.state?.code != nil }
        let code = try XCTUnwrap(n.state?.code)
        XCTAssertEqual(code.deviceKey, device.publicKey.hex, "derselbe vorläufige Geräteschlüssel")
        XCTAssertEqual(code.secret, secret, "dasselbe Geheimnis – das Hauptgerät verbindet sich ohne neuen Scan")
        XCTAssertNotNil(PairingStore(dir: work).partial(account: account, primary: account), "INFO meldet den Teilstand")
        await n.dismiss()
    }

    func testOlderThan48HoursStartsFresh() async throws {
        let root = try tempDir()
        let secrets = MemorySecretStore()
        let device = KeyPair.generate()
        let (_, work) = try partial(root: root, secrets: secrets, device: device, secret: Crypto.randomBytes(PairCode.secretSize),
                                    age: PairProtocol.resumeMaxAgeMs + 60_000)
        XCTAssertFalse(PairIncoming.applyPending(dataDirectory: root, databasePath: root.appendingPathComponent("meshup.sqlite").path, secrets: secrets))
        XCTAssertFalse(FileManager.default.fileExists(atPath: work.path), "veralteter Teilstand weg")
        XCTAssertNil(try secrets.read(PairingArchive.pendingDeviceName))
        XCTAssertNil(PairIncoming.partial(dataDirectory: root, secrets: secrets))
        let n = PairIncoming(dataDirectory: root, configuration: MessengerConfiguration(databasePath: nil, nodes: []), secrets: secrets,
                             deviceName: "iPad", appVersion: "ios-test")
        XCTAssertFalse(n.resuming)
    }

    /// Ohne den Schlüssel im Schlüsselbund (etwa ein Teilstand einer älteren Version) lässt sich die Datei nicht mehr öffnen:
    /// frisch beginnen.
    func testWithoutKeyStartsFresh() async throws {
        let root = try tempDir()
        let secrets = MemorySecretStore()
        let (_, work) = try partial(root: root, secrets: secrets, device: KeyPair.generate(), secret: Crypto.randomBytes(PairCode.secretSize), age: 0)
        try secrets.delete(PairingArchive.pendingDeviceName)
        XCTAssertFalse(PairIncoming.applyPending(dataDirectory: root, databasePath: root.appendingPathComponent("meshup.sqlite").path, secrets: secrets))
        XCTAssertFalse(FileManager.default.fileExists(atPath: work.path))
    }
}
