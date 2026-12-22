import Foundation
import XCTest
@testable import MeshUpCore

/// Automatische Backups wie BackupRules der App: fällig, Dateinamen mit Gerätekennung, Aufräumen nur der eigenen.
final class BackupScheduleTests: XCTestCase {
    private let day: Int64 = 24 * 3_600_000

    func testDueRule() {
        let now: Int64 = 1_800_000_000_000
        XCTAssertFalse(BackupFrequency.off.isDue(lastSuccess: 0, now: now))
        XCTAssertTrue(BackupFrequency.daily.isDue(lastSuccess: 0, now: now))
        XCTAssertTrue(BackupFrequency.daily.isDue(lastSuccess: now + 1000, now: now), "zurückgestellte Uhr")
        // Täglich: drei Viertel eines Tages minus eine Stunde.
        XCTAssertFalse(BackupFrequency.daily.isDue(lastSuccess: now - day * 3 / 4 + 3_600_000 + 1, now: now))
        XCTAssertTrue(BackupFrequency.daily.isDue(lastSuccess: now - day * 3 / 4 + 3_600_000, now: now))
        XCTAssertFalse(BackupFrequency.weekly.isDue(lastSuccess: now - 4 * day, now: now))
        XCTAssertTrue(BackupFrequency.weekly.isDue(lastSuccess: now - 6 * day, now: now))
        XCTAssertEqual(BackupFrequency.weekly.nextRun(lastSuccess: now - day, now: now), now - day + 7 * day - 7 * day / 4 - 3_600_000)
        XCTAssertEqual(BackupFrequency.daily.nextRun(lastSuccess: 0, now: now), now)
    }

    func testNamesAndTag() {
        // SHA-256("MeshUp-Backup-Name" ‖ 32 × 0x11), erste vier Byte – wie BackupNames.tag der App.
        let tag = BackupNames.tag(publicKey: Data(repeating: 0x11, count: 32))
        XCTAssertTrue(BackupNames.validTag(tag))
        XCTAssertFalse(BackupNames.validTag("1A2B3C4D"))
        XCTAssertFalse(BackupNames.validTag("1a2b3c"))
        XCTAssertNotEqual(BackupNames.initialTag(publicKey: Data(repeating: 0x11, count: 32), restored: true), tag)
        let name = BackupNames.automatic(tag: "1a2b3c4d", at: 1_800_000_000_000)
        XCTAssertTrue(name.hasPrefix("MeshUp-Backup-1a2b3c4d-"))
        XCTAssertTrue(name.hasSuffix(".meshup"))
        XCTAssertEqual(name.count, "MeshUp-Backup-1a2b3c4d-20270115-080000.meshup".count)
        XCTAssertTrue(BackupNames.isAutomatic(name, tag: "1a2b3c4d"))
        XCTAssertFalse(BackupNames.isAutomatic(name, tag: "00000000"))
        XCTAssertTrue(BackupNames.transfer(at: 1_800_000_000_000).hasPrefix("MeshUp-Konto-20"))
        XCTAssertEqual(BackupNames.partial("a.meshup"), "a.meshup.part")
    }

    func testRotationKeepsNewestOwnAndDropsStaleParts() {
        let now: Int64 = 1_800_000_000_000
        let own = ["MeshUp-Backup-1a2b3c4d-20261001-020000.meshup", "MeshUp-Backup-1a2b3c4d-20261002-020000.meshup",
                   "MeshUp-Backup-1a2b3c4d-20261003-020000.meshup", "MeshUp-Backup-1a2b3c4d-20261004-020000.meshup"]
        var files = [String: Int64]()
        for n in own { files[n] = now - day }
        files["MeshUp-Backup-99999999-20260901-020000.meshup"] = now - 30 * day
        files["MeshUp-Backup-2026-09-01.meshup"] = now - 30 * day
        files["MeshUp-Backup-1a2b3c4d-20261005-020000.meshup.part"] = now - 2 * day
        files["MeshUp-Backup-1a2b3c4d-20261006-020000.meshup.part"] = now - 3_600_000
        let deleted = BackupNames.toDelete(files, tag: "1a2b3c4d", keep: 2, now: now)
        XCTAssertEqual(deleted, [own[1], own[0], "MeshUp-Backup-1a2b3c4d-20261005-020000.meshup.part"])
        XCTAssertEqual(BackupNames.toDelete(files, tag: "1a2b3c4d", keep: 0, now: now).prefix(3), [own[2], own[1], own[0]])
    }

    /// Nach dem Wiederherstellen bekommt das Gerät eine neue Kennung; sonst bleibt sie.
    func testBackupTagAfterRestore() async throws {
        let m = try Messenger(identity: KeyPair.generate(), mailboxSecret: Crypto.randomBytes(32), configuration: MessengerConfiguration(databasePath: nil, nodes: []))
        let first = await m.backupTag()
        let again = await m.backupTag()
        XCTAssertEqual(first, again)
        m.store.setSetting("backup.restored", "1")
        let fresh = await m.backupTag()
        XCTAssertNotEqual(fresh, first)
        let stays = await m.backupTag()
        XCTAssertEqual(stays, fresh)
    }

    /// „Videos mitnehmen“ aus: empfangene Videos fehlen und gelten wieder als nicht geladen; eigene Videos und Fotos bleiben.
    func testBackupWithoutReceivedVideos() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("backup-videos-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let secrets = MemorySecretStore()
        let identities = IdentityStore(secrets: secrets)
        let keys = try identities.create()
        let path = dir.appendingPathComponent("a/meshup.sqlite").path
        try FileManager.default.createDirectory(atPath: (path as NSString).deletingLastPathComponent, withIntermediateDirectories: true)
        let m = try Messenger(identity: keys, mailboxSecret: try identities.mailboxSecret(), configuration: MessengerConfiguration(databasePath: path, nodes: []))
        let bea = KeyPair.generate().publicKey.hex
        let files = await m.mediaDirectoryURL
        for (id, mime, own) in [("v-in", "video/mp4", 0), ("v-own", "video/mp4", 1), ("p-in", "image/jpeg", 0)] {
            try m.store.db.execute("""
                INSERT INTO files(file_id, chat, message_id, name, mime, size, chunk_size, chunk_count, have_count, complete, own, created_at)
                VALUES(?, ?, ?, 'f.bin', ?, 4, 4, 1, 1, 1, ?, 1)
                """, [.text(id), .text(bea), .text("m-" + id), .text(mime), .int(Int64(own))])
            let folder = files.appendingPathComponent(id, isDirectory: true)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try Data([1, 2, 3, 4]).write(to: folder.appendingPathComponent("f.bin"))
        }
        let videoBytes = await m.backupVideoBytes()
        XCTAssertEqual(videoBytes, 4)

        let password = "Ein sicheres Passwort 1"
        let recipient = try BackupFormat.recipient(for: password, kdf: KdfParams(memoryKiB: 8 * 1024, iterations: 1, parallelism: 1))
        var file = Data()
        _ = try await AccountBackup.write(messenger: m, secrets: secrets, recipient: recipient, includeMedia: true, includeVideos: false) { file.append($0) }
        var rest = file
        let source: (Int) throws -> Data = { n in
            let part = rest.prefix(n)
            rest = rest.dropFirst(part.count)
            return Data(part)
        }
        let restoredPath = dir.appendingPathComponent("b/meshup.sqlite").path
        try FileManager.default.createDirectory(atPath: (restoredPath as NSString).deletingLastPathComponent, withIntermediateDirectories: true)
        _ = try await AccountBackup.restore(source: source, password: password, databasePath: restoredPath, secrets: MemorySecretStore())
        let restoredFiles = Messenger.mediaDirectory(restoredPath)
        let has = { (id: String) in FileManager.default.fileExists(atPath: restoredFiles.appendingPathComponent(id).appendingPathComponent("f.bin").path) }
        XCTAssertFalse(has("v-in"))
        XCTAssertTrue(has("v-own"))
        XCTAssertTrue(has("p-in"))
        let store = try Store(path: restoredPath)
        let complete = { (id: String) in (try? store.db.query("SELECT complete FROM files WHERE file_id = ?", [.text(id)]))?.first?.int("complete") }
        XCTAssertEqual(complete("v-in"), 0)
        XCTAssertEqual(complete("v-own"), 1)
        XCTAssertEqual(complete("p-in"), 1)
    }
}
