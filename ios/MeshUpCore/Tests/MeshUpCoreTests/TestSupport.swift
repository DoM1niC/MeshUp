import Foundation
import XCTest
@testable import MeshUpCore

/// Pfade im Repo: Die Vektoren liegen dort, wo die Android-App sie erzeugt (relay/test/vectors/kotlin.json) – eine Quelle für
/// Kotlin, JavaScript und Swift.
enum Repo {
    /// …/meshup (diese Datei liegt in ios/MeshUpCore/Tests/MeshUpCoreTests).
    static let root: URL = URL(fileURLWithPath: #filePath)
        .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        .deletingLastPathComponent()

    static func json(_ relative: String) throws -> [String: Any] {
        let data = try Data(contentsOf: root.appendingPathComponent(relative))
        return try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
    }

    static var kotlinVectors: [String: Any] {
        get throws { try json("relay/test/vectors/kotlin.json") }
    }

    static var extraVectors: [String: Any] {
        get throws { try json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-extra.json") }
    }

    /// Status, Profilbilder und Info (IosStatusVectorsTest.kt).
    static var statusVectors: [String: Any] {
        get throws { try json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-status.json") }
    }

    /// Medien (IosMediaVectorsTest.kt): Sprachnachrichten, Dateien, Alben, „Einmal ansehen“, Standort, Karten, Sticker, Blöcke.
    static var mediaVectors: [String: Any] {
        get throws { try json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-media.json") }
    }

    /// Gruppen (IosGroupVectorsTest.kt): IDs, kanonische Bodies, Signaturen, signierte Stände, Moderation, Einladungslink.
    static var groupVectors: [String: Any] {
        get throws { try json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-groups.json") }
    }

    /// Konto und Daten (IosAccountVectorsTest.kt): Chat-Sperre, Export, Backup, Kontakte finden, Mehrgeräte-Inhalte.
    static var accountVectors: [String: Any] {
        get throws { try json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-account.json") }
    }

    /// Anrufe, Funkgerät und Notruf (IosCallVectorsTest.kt): Signale, ADPCM, Videopakete, Funk, Notruf samt Signatur.
    static var callVectors: [String: Any] {
        get throws { try json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-calls.json") }
    }

    /// Communitys, Broadcast-Listen und Feed (IosSocialVectorsTest.kt): Community-Stände und Signaturen, Link, Feed-Signaturen, Inhalte.
    static var socialVectors: [String: Any] {
        get throws { try json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-social.json") }
    }
}

func hex(_ s: String) -> Data {
    Data(hex: s)!
}

func keyPair(_ privateHex: String) throws -> KeyPair {
    try KeyPair.fromPrivate(hex(privateHex))
}

extension Dictionary where Key == String, Value == Any {
    func str(_ k: String) -> String { self[k] as! String }
    func dict(_ k: String) -> [String: Any] { self[k] as! [String: Any] }
    func list(_ k: String) -> [[String: Any]] { self[k] as! [[String: Any]] }
    func int(_ k: String) -> Int64 { (self[k] as! NSNumber).int64Value }
}
