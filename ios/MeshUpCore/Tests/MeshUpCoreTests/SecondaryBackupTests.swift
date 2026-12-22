import Foundation
import XCTest
@testable import MeshUpCore

/// Backup auf einem Zweitgerät (BackupKeys der App): ohne Kontoschlüssel, im Manifest „secondary“ mit dem Geräteschlüssel –
/// wiederherstellen lässt sich daraus kein Konto (pair_backup_secondary der App).
final class SecondaryBackupTests: XCTestCase {
    private func source(_ data: Data) -> (Int) throws -> Data {
        var rest = data
        return { n in
            let part = rest.prefix(n)
            rest = rest.dropFirst(part.count)
            return Data(part)
        }
    }

    func testSecondaryBacksUpWithoutAccountKey() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("secondary-backup-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let secrets = MemorySecretStore()
        let account = KeyPair.generate()
        let device = KeyPair.generate()
        let identities = IdentityStore(secrets: secrets)
        try identities.saveSecondary(device: device, account: account.publicKey)
        try secrets.write(IdentityStore.mailboxSecretName, Crypto.randomBytes(32))
        let m = try XCTUnwrap(try Messenger.open(secrets: secrets, configuration: MessengerConfiguration(databasePath: dir.appendingPathComponent("meshup.sqlite").path, nodes: [])))
        m.store.setSetting("profile.name", "Anna")
        let password = "Ein sicheres Passwort 1"
        let recipient = try BackupFormat.recipient(for: password, kdf: KdfParams(memoryKiB: 8 * 1024, iterations: 1, parallelism: 1))
        var file = Data()
        _ = try await AccountBackup.write(messenger: m, secrets: secrets, recipient: recipient, includeMedia: false) { file.append($0) }
        let manifest = try AccountBackup.readManifest(source: source(file), password: password)
        XCTAssertEqual(manifest.publicKey, account.publicKey.hex)
        XCTAssertEqual(manifest.secondary, true)
        XCTAssertEqual(manifest.device, device.publicKey.hex)
        // Kein Kontoschlüssel im Archiv: Wiederherstellen lehnt es mit dem Hinweis der App ab, nichts wird ersetzt.
        let target = MemorySecretStore()
        do {
            _ = try await AccountBackup.restore(source: source(file), password: password, databasePath: nil, secrets: target)
            XCTFail("Backup eines Zweitgeräts angenommen")
        } catch {
            XCTAssertEqual((error as? BackupError)?.detail, BackupError.secondaryBackup)
        }
        XCTAssertNil(try target.read(IdentityStore.identityName))
    }
}
