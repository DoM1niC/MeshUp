import XCTest
@testable import MeshUpCore

/// Der Tausch des Kontos nach einem Umzug bzw. Backup, wenn die App mittendrin endet oder der Schlüsselbund streikt: Nach einem Umzug ist
/// das Vorbereitete das einzige Exemplar des Kontos.
final class AccountSwapTests: XCTestCase {
    private var root: URL!
    private var path: String { root.appendingPathComponent("meshup.sqlite").path }
    private var staged: URL { root.appendingPathComponent(MoveIncoming.stagedName, isDirectory: true) }
    private let old = KeyPair.generate(), new = KeyPair.generate()

    override func setUpWithError() throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("swap-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() {
        AccountSwap.killAfterForTests = nil
        try? FileManager.default.removeItem(at: root)
    }

    private func put(_ text: String, _ url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(text.utf8).write(to: url)
    }

    private func has(_ relative: String) -> Bool { FileManager.default.fileExists(atPath: root.appendingPathComponent(relative).path) }

    /// Bisheriges Konto „Bisher“ mit files/ und emoji/.
    private func oldAccount(_ secrets: SecretStore) throws {
        do { try Store(path: path).setSetting("profile.name", "Bisher") }
        try put("alt", root.appendingPathComponent("files/alt.bin"))
        try put("alt", root.appendingPathComponent("emoji/alt.png"))
        try secrets.write(IdentityStore.identityName, old.privateKey)
        try secrets.write(IdentityStore.mailboxSecretName, Data(repeating: 1, count: 32))
    }

    /// Vorbereitetes Konto „Neu“ mit files/ und scheduled/ in [dir].
    private func prepare(_ dir: URL) throws {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        do { try Store(path: dir.appendingPathComponent("meshup.sqlite").path).setSetting("profile.name", "Neu") }
        try put("neu", dir.appendingPathComponent("files/neu.bin"))
        try put("neu", dir.appendingPathComponent("scheduled/s1/bild.jpg"))
        try new.privateKey.write(to: dir.appendingPathComponent("identity.key"))
        try Data([1]).write(to: dir.appendingPathComponent(MoveIncoming.readyMarker))
    }

    private func assertNew(_ secrets: SecretStore, _ note: String) throws {
        XCTAssertEqual(try Store(path: path).setting("profile.name"), "Neu", note)
        XCTAssertEqual(try secrets.read(IdentityStore.identityName), new.privateKey, note)
        XCTAssertNil(try secrets.read(IdentityStore.mailboxSecretName), note)
        XCTAssertTrue(has("files/neu.bin") && has("scheduled/s1/bild.jpg"), note)
        XCTAssertFalse(has("files/alt.bin") || has("emoji"), note)
        XCTAssertFalse(has(AccountSwap.asideName), note)
    }

    private func assertOld(_ secrets: SecretStore, _ note: String) throws {
        XCTAssertEqual(try Store(path: path).setting("profile.name"), "Bisher", note)
        XCTAssertEqual(try secrets.read(IdentityStore.identityName), old.privateKey, note)
        XCTAssertTrue(has("files/alt.bin") && has("emoji/alt.png"), note)
        XCTAssertFalse(has("files/neu.bin") || has("scheduled"), note)
        XCTAssertFalse(has(AccountSwap.asideName), note)
    }

    /// [body] mit jedem Schritt, nach dem die App enden kann, bis der Tausch durchläuft; liefert deren Zahl.
    private func everyKill(_ body: (Int) throws -> Bool) throws -> Int {
        for n in 0..<40 {
            AccountSwap.killAfterForTests = n
            let killed = try body(n)
            try tearDownRound()
            if !killed { return n }
        }
        XCTFail("kein Ende")
        return 0
    }

    private func tearDownRound() throws {
        AccountSwap.killAfterForTests = nil
        try FileManager.default.removeItem(at: root)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    /// Umzug: Endet die App an irgendeiner Stelle des Tauschs, hat der nächste Start das ganze neue Konto – mit und ohne früheres.
    func testMoveSurvivesAKillAtEveryStep() throws {
        for before in [false, true] {
            let kills = try everyKill { n in
                let secrets = MemorySecretStore()
                if before { try oldAccount(secrets) }
                try prepare(staged)
                let done = MoveIncoming.applyPending(dataDirectory: root, databasePath: path, secrets: secrets)
                if done { return false }
                AccountSwap.killAfterForTests = nil
                // Alles bis auf das Aufräumen kann schon geschehen sein – dann ist nichts mehr zu übernehmen.
                _ = MoveIncoming.applyPending(dataDirectory: root, databasePath: path, secrets: secrets)
                try assertNew(secrets, "Schritt \(n), vorher \(before)")
                XCTAssertEqual(try Store(path: path).setting(MoveIncoming.noticeSetting), "1")
                XCTAssertFalse(has(MoveIncoming.stagedName))
                return true
            }
            XCTAssertGreaterThan(kills, 5)
        }
    }

    /// Backup: Das Vorbereitete liegt im temporären Ordner und ist nach dem Neustart weg – dann ist das bisherige Konto wieder da, oder, wenn
    /// schon alles am Platz lag, das neue.
    func testBackupSwapNeverLeavesAMix() throws {
        var outcomes = Set<String>()
        let kills = try everyKill { n in
            let secrets = MemorySecretStore()
            try oldAccount(secrets)
            let temporary = root.appendingPathComponent("anderswo", isDirectory: true)
            try prepare(temporary)
            do {
                try AccountBackup.apply(staged: temporary, databasePath: path, secrets: secrets)
                return false
            } catch {}
            try FileManager.default.removeItem(at: temporary)
            XCTAssertFalse(MoveIncoming.applyPending(dataDirectory: root, databasePath: path, secrets: secrets))
            let name = try XCTUnwrap(try Store(path: path).setting("profile.name"))
            outcomes.insert(name)
            if name == "Neu" { try assertNew(secrets, "Schritt \(n)") } else { try assertOld(secrets, "Schritt \(n)") }
            return true
        }
        XCTAssertGreaterThan(kills, 8)
        XCTAssertEqual(outcomes, ["Bisher", "Neu"])
    }

    /// Schlüsselbund, der zeitweise nicht schreibt.
    private final class Moody: SecretStore, @unchecked Sendable {
        let inner = MemorySecretStore()
        var refuses = true
        func read(_ name: String) throws -> Data? { try inner.read(name) }
        func write(_ name: String, _ value: Data) throws {
            if refuses { throw CocoaError(.fileWriteNoPermission) }
            try inner.write(name, value)
        }
        func delete(_ name: String) throws { try inner.delete(name) }
    }

    /// Scheitert der Tausch, bleibt das umgezogene Konto liegen, bis er gelingt.
    func testFailedMoveIsKeptForTheNextLaunch() throws {
        let secrets = Moody()
        try prepare(staged)
        for _ in 0..<3 {
            XCTAssertFalse(MoveIncoming.applyPending(dataDirectory: root, databasePath: path, secrets: secrets))
            XCTAssertFalse(has("meshup.sqlite") || has("files"))
            XCTAssertTrue(has("move-staged/files/neu.bin") && has("move-staged/meshup.sqlite"))
        }
        secrets.refuses = false
        XCTAssertTrue(MoveIncoming.applyPending(dataDirectory: root, databasePath: path, secrets: secrets))
        try assertNew(secrets, "danach")
    }

    /// Ist nach dem gescheiterten Tausch hier ein anderes Konto eingerichtet, ersetzt das liegen gebliebene es nicht mehr.
    func testFailedMoveNeverReplacesALaterAccount() throws {
        let secrets = Moody()
        try prepare(staged)
        XCTAssertFalse(MoveIncoming.applyPending(dataDirectory: root, databasePath: path, secrets: secrets))
        secrets.refuses = false
        try oldAccount(secrets)
        XCTAssertFalse(MoveIncoming.applyPending(dataDirectory: root, databasePath: path, secrets: secrets))
        try assertOld(secrets, "späteres Konto")
        XCTAssertFalse(has(MoveIncoming.stagedName))
    }

    /// Ohne vorbereitete Datenbank wird nichts ersetzt (sonst träte eine leere an ihre Stelle).
    func testMissingStagedDatabaseChangesNothing() throws {
        let secrets = MemorySecretStore()
        try oldAccount(secrets)
        try prepare(staged)
        for suffix in ["", "-wal", "-shm"] { try? FileManager.default.removeItem(atPath: staged.appendingPathComponent("meshup.sqlite" + suffix).path) }
        XCTAssertThrowsError(try AccountBackup.apply(staged: staged, databasePath: path, secrets: secrets))
        try assertOld(secrets, "ohne Datenbank")
        XCTAssertFalse(MoveIncoming.applyPending(dataDirectory: root, databasePath: path, secrets: secrets))
        try assertOld(secrets, "nächster Start")
    }
}
