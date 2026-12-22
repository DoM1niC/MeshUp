import Foundation
import XCTest
@testable import MeshUpCore

/// Keine Tabelle der App geht unbemerkt verloren: Jede steht in genau einer Liste von RoomCoverage – eine neue (oder eine, die es
/// nicht mehr gibt) fällt hier auf.
final class RoomCoverageTests: XCTestCase {
    func testEveryTableIsDecided() throws {
        let version = AndroidPairSource.maxDbVersion
        let schema = try Repo.json("app/schemas/eu.threedns.meshup.data.db.AppDatabase/\(version).json").dict("database")
        XCTAssertEqual(schema.int("version"), Int64(version))
        let tables = Set(schema.list("entities").map { $0.str("tableName") })
        let lists = [RoomCoverage.imported, RoomCoverage.notApplicable, RoomCoverage.skipped]
        let decided = lists.flatMap(\.keys)
        XCTAssertEqual(decided.count, Set(decided).count, "Tabelle in zwei Listen")
        XCTAssertEqual(tables.subtracting(decided), [], "Neue Tabelle der App: in RoomCoverage eintragen (und übernehmen oder begründen, warum nicht)")
        XCTAssertEqual(Set(decided).subtracting(tables), [], "Gibt es in der App nicht mehr")
        for (table, reason) in lists.flatMap({ $0 }) { XCTAssertFalse(reason.isEmpty, table) }
        // Die Spalten der Ausnahmen gibt es wirklich.
        let columns = Set(schema.list("entities").flatMap { e in e.list("fields").map { e.str("tableName") + "." + $0.str("columnName") } })
        for name in RoomCoverage.leftOut.keys where !name.contains(" ") { XCTAssertTrue(columns.contains(name), name) }
    }

    /// Ist die Schema-Datei der App weiter als dieser Import, gehört beides zusammen angepasst.
    func testSchemaIsTheNewestKnown() throws {
        let dir = Repo.root.appendingPathComponent("app/schemas/eu.threedns.meshup.data.db.AppDatabase")
        let newest = try FileManager.default.contentsOfDirectory(atPath: dir.path).compactMap { Int(($0 as NSString).deletingPathExtension) }.max()
        XCTAssertEqual(newest, AndroidPairSource.maxDbVersion)
    }
}
