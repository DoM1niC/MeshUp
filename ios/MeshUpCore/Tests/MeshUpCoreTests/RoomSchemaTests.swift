import Foundation
import XCTest
@testable import MeshUpCore

/// Das Room-Schema der App für den Export (Devices/Room/RoomSchema.swift) ist nicht abgeschrieben, sondern aus
/// app/schemas/eu.threedns.meshup.data.db.AppDatabase/<Version>.json erzeugt – dieser Test erzeugt die Datei neu und vergleicht.
/// Mit MESHUP_WRITE_ROOM_SCHEMA=1 schreibt er sie (etwa nach einer neuen Version: RoomSchema.version anheben, neu erzeugen).
final class RoomSchemaTests: XCTestCase {
    private static let generated = "ios/MeshUpCore/Sources/MeshUpCore/Devices/Room/RoomSchema.swift"

    private static func schemaJSON(_ version: Int) throws -> [String: Any] {
        let all = try Repo.json("app/schemas/eu.threedns.meshup.data.db.AppDatabase/\(version).json")
        return try XCTUnwrap(all["database"] as? [String: Any])
    }

    /// Ein Swift-Rohtext, der den Inhalt unverändert lässt.
    private static func raw(_ s: String) -> String {
        precondition(!s.contains("\"#"))
        return "#\"" + s + "\"#"
    }

    static func render(version: Int) throws -> String {
        let db = try schemaJSON(version)
        let hash = try XCTUnwrap(db["identityHash"] as? String)
        let setup = try XCTUnwrap(db["setupQueries"] as? [String])
        let entities = try XCTUnwrap(db["entities"] as? [[String: Any]])
        XCTAssertNil(db["views"], "Ansichten kennt der Export nicht")
        var out = """
        // Erzeugt von RoomSchemaTests aus app/schemas/eu.threedns.meshup.data.db.AppDatabase/\(version).json – nicht von Hand ändern.
        // Neu erzeugen: MESHUP_WRITE_ROOM_SCHEMA=1 swift test --filter RoomSchemaTests

        /// Schema der Room-Datenbank der Android-App (AppDatabase, Version \(version)) – Tabellen, Spalten, Schlüssel, Indizes und die
        /// Prüfsumme, die Room beim Öffnen vergleicht. RoomExport legt damit eine Datenbank an, die die App wie ihre eigene öffnet.
        enum RoomSchema {
            struct Column: Sendable {
                let name: String
                /// TEXT, INTEGER, REAL oder BLOB.
                let affinity: String
                let notNull: Bool
                /// SQL-Vorgabe der Spalte (nil = keine).
                let defaultValue: String?
            }

            struct Table: Sendable {
                let name: String
                let columns: [Column]
                let primaryKey: [String]
                let create: String
                let indices: [String]
            }

            static let version = \(version)
            static let identityHash = "\(hash)"
            /// room_master_table samt Prüfsumme – Room liest sie beim Öffnen.
            static let setup: [String] = [

        """
        for q in setup { out += "        \(raw(q)),\n" }
        out += "    ]\n\n    static let tables: [Table] = [\n"
        for e in entities {
            let name = try XCTUnwrap(e["tableName"] as? String)
            let create = try XCTUnwrap(e["createSql"] as? String).replacingOccurrences(of: "${TABLE_NAME}", with: name)
            let pk = try XCTUnwrap((e["primaryKey"] as? [String: Any])?["columnNames"] as? [String])
            let indices = try ((e["indices"] as? [[String: Any]]) ?? []).map {
                try XCTUnwrap($0["createSql"] as? String).replacingOccurrences(of: "${TABLE_NAME}", with: name)
            }
            out += "        Table(\n            name: \"\(name)\",\n            columns: [\n"
            for f in try XCTUnwrap(e["fields"] as? [[String: Any]]) {
                let column = try XCTUnwrap(f["columnName"] as? String)
                let affinity = try XCTUnwrap(f["affinity"] as? String)
                let notNull = f["notNull"] as? Bool ?? false
                let def = (f["defaultValue"] as? String).map { "\"\($0)\"" } ?? "nil"
                out += "                Column(name: \"\(column)\", affinity: \"\(affinity)\", notNull: \(notNull), defaultValue: \(def)),\n"
            }
            out += "            ],\n            primaryKey: [\(pk.map { "\"\($0)\"" }.joined(separator: ", "))],\n"
            out += "            create: \(raw(create)),\n"
            if indices.isEmpty {
                out += "            indices: []\n"
            } else {
                out += "            indices: [\n"
                for i in indices { out += "                \(raw(i)),\n" }
                out += "            ]\n"
            }
            out += "        ),\n"
        }
        out += "    ]\n}\n"
        return out
    }

    func testGeneratedSchemaMatchesRoomJSON() throws {
        let rendered = try Self.render(version: RoomSchema.version)
        let url = Repo.root.appendingPathComponent(Self.generated)
        if ProcessInfo.processInfo.environment["MESHUP_WRITE_ROOM_SCHEMA"] == "1" {
            try rendered.write(to: url, atomically: true, encoding: .utf8)
        }
        let current = try String(contentsOf: url, encoding: .utf8)
        XCTAssertEqual(current, rendered, "RoomSchema.swift weicht von \(RoomSchema.version).json ab – neu erzeugen")
    }

    /// Export und Import (AndroidPairSource) sprechen dieselbe Version.
    func testVersionMatchesImport() throws {
        XCTAssertEqual(RoomSchema.version, AndroidPairSource.maxDbVersion)
        let db = try Self.schemaJSON(RoomSchema.version)
        XCTAssertEqual(db["version"] as? Int, RoomSchema.version)
        XCTAssertEqual(db["identityHash"] as? String, RoomSchema.identityHash)
    }

    /// Ist die App inzwischen weiter (DB_VERSION in AppDatabase.kt), bleibt der Export gültig – die App wandert eine ältere
    /// Datenbank beim Öffnen über ihre Migrationen hoch. Der Test hält nur fest, dass es eine Migration ab dieser Version gibt.
    func testNewerAppMigratesExportedVersion() throws {
        let kotlin = try String(contentsOf: Repo.root.appendingPathComponent("app/src/main/java/eu/threedns/meshup/data/db/AppDatabase.kt"),
                                encoding: .utf8)
        let match = try XCTUnwrap(kotlin.firstMatch(of: /const val DB_VERSION = (\d+)/))
        let appVersion = try XCTUnwrap(Int(match.1))
        XCTAssertGreaterThanOrEqual(appVersion, RoomSchema.version)
        if appVersion > RoomSchema.version {
            XCTAssertTrue(kotlin.contains("Migration(\(RoomSchema.version), \(RoomSchema.version + 1))"),
                          "Die App braucht eine Migration ab Version \(RoomSchema.version)")
        }
    }
}
