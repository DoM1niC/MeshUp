import Foundation
import XCTest
@testable import MeshUpCore

/// BLAKE2b und Argon2id (RFC 7693, RFC 9106) – die Bausteine von Backup-Schlüssel und Kontakte finden.
final class AccountCryptoTests: XCTestCase {
    func testBlake2bReference() {
        XCTAssertEqual(BLAKE2b.hash(Data("abc".utf8)).hex,
                       "ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d17d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923")
        XCTAssertEqual(BLAKE2b.hash(Data(), outputLength: 64).hex,
                       "786a02f742015903c6c6fd852552d272912f4740e15847618a86e217f71f5419d25e1031afee585313896444934eb04b903a685b1448b755d56f701afe9be2ce")
        // Mehr als ein Block (128 Byte) und genau ein Block.
        XCTAssertEqual(BLAKE2b.hash(Data(repeating: 0, count: 128), outputLength: 32).count, 32)
    }

    func testArgon2idRfc9106() {
        let tag = Argon2id.hash(password: Data(repeating: 1, count: 32), salt: Data(repeating: 2, count: 16),
                                parameters: .init(memoryKiB: 32, iterations: 3, parallelism: 4), length: 32,
                                secret: Data(repeating: 3, count: 8), associated: Data(repeating: 4, count: 12))
        XCTAssertEqual(tag.hex, "0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659")
    }

    /// Mindestanforderungen und Stärke wie BackupPassword der App.
    func testBackupPasswordRules() {
        XCTAssertEqual(BackupPassword.problems("kurz"), [.tooShort, .tooSimple])
        XCTAssertEqual(BackupPassword.problems("1234567890"), [.onlyDigits, .tooSimple])
        XCTAssertEqual(BackupPassword.problems("abcabcabcabc"), [.tooSimple])
        XCTAssertEqual(BackupPassword.problems("abcdefghijk"), [.tooSimple], "Folge")
        XCTAssertEqual(BackupPassword.problems("xyzwvxyzwv"), [.tooSimple], "Wiederholung")
        XCTAssertEqual(BackupPassword.problems("!!Passwort!!"), [.tooSimple], "Allerweltswort")
        XCTAssertEqual(BackupPassword.problems("Wolke Tinte Fahrrad Salz"), [.tooSimple], "Beispiel aus dem Tipp")
        XCTAssertEqual(BackupPassword.problems("Ein sicheres Passwort 1"), [])
        XCTAssertEqual(BackupPassword.problems("🍎🍐🍊🍋🍌🍉🍇🍓🫐"), [.tooShort], "zählt Codepunkte")
        XCTAssertEqual(BackupPassword.strength("kurz"), 0)
        XCTAssertEqual(BackupPassword.strength("hjrtzuwmbq"), 1)
        XCTAssertEqual(BackupPassword.strength("Xk9#mPq2Lz"), 2)
        XCTAssertEqual(BackupPassword.strength("Ein sicheres Passwort 1"), 3)
    }
}
