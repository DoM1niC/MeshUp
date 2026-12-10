import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers
import XCTest
@testable import MeshUpCore

/// Kopplungsdatei für ein iOS-Gerät (PairingArchiveTest der App, auf das iOS-Schema übertragen): Bereinigen, Vorschaubilder,
/// nur für den Geräteschlüssel lesbar, ohne Kontoschlüssel.
final class PairingArchiveTests: XCTestCase {
    private var dirs: [URL] = []

    override func tearDown() {
        for d in dirs { try? FileManager.default.removeItem(at: d) }
        super.tearDown()
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("pair-archive-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        dirs.append(d)
        return d
    }

    /// JPEG mit [width] × [height] Pixeln.
    private func jpeg(width: Int, height: Int) throws -> Data {
        let ctx = try XCTUnwrap(CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0,
                                          space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue))
        for i in 0..<20 {
            ctx.setFillColor(red: CGFloat(i) / 20, green: 0.5, blue: 1 - CGFloat(i) / 20, alpha: 1)
            ctx.fill(CGRect(x: i * width / 20, y: 0, width: width / 20, height: height))
        }
        let image = try XCTUnwrap(ctx.makeImage())
        let out = NSMutableData()
        let dest = try XCTUnwrap(CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(dest, image, [kCGImageDestinationLossyCompressionQuality: 1.0] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(dest))
        return out as Data
    }

    private func pixelSize(_ data: Data) -> (Int, Int)? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let w = props[kCGImagePropertyPixelWidth] as? Int, let h = props[kCGImagePropertyPixelHeight] as? Int else { return nil }
        return (w, h)
    }

    /// Jede Anweisung passt zum Schema (sie laufen einzeln mit try? – ein Tippfehler fiele sonst nie auf).
    func testEveryCleanupStatementFitsTheSchema() throws {
        let dir = try tempDir()
        let store = try Store(path: dir.appendingPathComponent("db.sqlite").path)
        for statement in PairingArchive.cleanup {
            XCTAssertNoThrow(try store.db.execute(statement), statement)
        }
    }

    func testCleanupDropsWhatStaysOnThePrimary() throws {
        let dir = try tempDir()
        let url = dir.appendingPathComponent("db.sqlite")
        let store = try Store(path: url.path)
        let chat = KeyPair.generate().publicKey.hex
        XCTAssertTrue(store.insert(ChatMessage(id: "m1", chat: chat, outgoing: true, kind: .text, text: "Hallo", sentAt: 1, receivedAt: 1,
                                               status: .sent, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)))
        let photo = try jpeg(width: 1600, height: 1200)
        store.setImage(chat: chat, id: "m1", data: photo, width: 1600, height: 1200)
        try store.db.execute("INSERT INTO attachments(chat, id, kind, data) VALUES(?, 'm1', 'audio', ?)", [.text(chat), .blob(Data([7, 7]))])
        try store.db.execute("INSERT INTO attachments(chat, id, kind, data) VALUES(?, 'm1', 'once', ?)", [.text(chat), .blob(Data([8]))])
        try store.db.execute("INSERT INTO scheduled(id, chat, text, send_at) VALUES('s1', ?, 'später', 99)", [.text(chat)])
        try store.db.execute("INSERT INTO starred(chat, id, at) VALUES(?, 'm1', 1)", [.text(chat)])
        store.setSetting("devices.kind", "2")
        store.setSetting("devices.gap", "{}")
        store.setSetting("backup.lastAt", "5")
        store.setSetting("profile.name", "Ich")

        try PairingArchive.clean(url, content: .previews)
        let copy = try Store(path: url.path)
        XCTAssertEqual(copy.messages(chat: chat).map(\.text), ["Hallo"])
        let preview = try XCTUnwrap(copy.image(chat: chat, id: "m1"))
        let size = try XCTUnwrap(pixelSize(preview))
        XCTAssertEqual(max(size.0, size.1), PairingArchive.previewSide, "Foto als Vorschau")
        XCTAssertLessThan(preview.count, photo.count)
        XCTAssertTrue(try copy.db.query("SELECT kind FROM attachments").isEmpty, "ohne Sprachnachricht und „Einmal ansehen“")
        XCTAssertEqual(copy.pairMissing(device: nil, now: Store.now(), retryMs: 1).map(\.id), ["m1"], "zum Nachladen gemerkt")
        XCTAssertTrue(try copy.db.query("SELECT id FROM scheduled").isEmpty)
        XCTAssertTrue(try copy.db.query("SELECT id FROM starred").isEmpty)
        XCTAssertNil(copy.setting("devices.kind"))
        XCTAssertNil(copy.setting("devices.gap"))
        XCTAssertNil(copy.setting("backup.lastAt"))
        XCTAssertEqual(copy.setting("profile.name"), "Ich")
    }

    func testFullKeepsPhotosAndVoice() throws {
        let dir = try tempDir()
        let url = dir.appendingPathComponent("db.sqlite")
        let store = try Store(path: url.path)
        let chat = KeyPair.generate().publicKey.hex
        XCTAssertTrue(store.insert(ChatMessage(id: "m1", chat: chat, outgoing: false, kind: .text, text: "Foto", sentAt: 1, receivedAt: 1,
                                               status: .sent, read: true, replyTo: nil, expiresAt: 0, edited: false, deleted: false)))
        let photo = try jpeg(width: 1000, height: 600)
        store.setImage(chat: chat, id: "m1", data: photo, width: 1000, height: 600)
        try store.db.execute("INSERT INTO attachments(chat, id, kind, data) VALUES(?, 'm1', 'audio', ?)", [.text(chat), .blob(Data([7, 7]))])
        try PairingArchive.clean(url, content: .full)
        let copy = try Store(path: url.path)
        XCTAssertEqual(copy.image(chat: chat, id: "m1"), photo)
        XCTAssertEqual(try copy.db.query("SELECT kind FROM attachments").compactMap { $0.text("kind") }, ["audio"])
        XCTAssertEqual(copy.pairMissingCount(), 0)
    }

    /// Nur der Geräteschlüssel öffnet die Datei; sie gehört genau zu diesem Konto, Modus „pair“, ohne Kontoschlüssel.
    func testWriteAndStageOnlyForTheDeviceAndAccount() async throws {
        let dir = try tempDir()
        let keys = KeyPair.generate()
        let m = try Messenger(identity: keys, mailboxSecret: Crypto.randomBytes(32),
                              configuration: MessengerConfiguration(databasePath: dir.appendingPathComponent("a.sqlite").path, nodes: []))
        await m.setProfileName("Ich")
        let device = KeyPair.generate()
        let file = dir.appendingPathComponent("out.meshup")
        let size = try await PairingArchive.write(messenger: m, device: device.publicKey, target: file, names: ["x": "iPad"], content: .previews,
                                                  snapshotAt: 1234, appVersion: "ios-test")
        XCTAssertEqual(size, AccountBackup.fileSize(file))
        // Falscher Schlüssel bzw. falsches Konto: abgelehnt, nichts bleibt liegen.
        let staged = dir.appendingPathComponent("staged")
        let wrongKey = await PairingArchive.stage(file: file, device: KeyPair.generate(), account: m.myKey, into: staged)
        XCTAssertEqual(wrongKey, PairProtocol.Reason.failed)
        XCTAssertFalse(FileManager.default.fileExists(atPath: staged.path))
        let wrongAccount = await PairingArchive.stage(file: file, device: device, account: KeyPair.generate().publicKey.hex, into: staged)
        XCTAssertEqual(wrongAccount, PairProtocol.Reason.failed)
        let ok = await PairingArchive.stage(file: file, device: device, account: m.myKey, into: staged)
        XCTAssertNil(ok)
        let manifest = try JSONDecoder().decode(BackupManifest.self, from: Data(contentsOf: staged.appendingPathComponent("manifest.json")))
        XCTAssertEqual(manifest.mode, "pair")
        XCTAssertEqual(manifest.platform, "ios")
        XCTAssertEqual(manifest.device, device.publicKey.hex)
        XCTAssertEqual(manifest.createdAt, 1234)
        let pending = try JSONDecoder().decode(PairingArchive.Pending.self, from: Data(contentsOf: staged.appendingPathComponent("pair.json")))
        XCTAssertEqual(pending, PairingArchive.Pending(names: ["x": "iPad"], snapshotAt: 1234))
        XCTAssertFalse(FileManager.default.fileExists(atPath: staged.appendingPathComponent("identity.key").path), "kein Kontoschlüssel")
    }
}
