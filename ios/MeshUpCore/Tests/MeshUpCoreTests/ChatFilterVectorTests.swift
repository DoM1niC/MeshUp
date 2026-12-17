import Foundation
import XCTest
@testable import MeshUpCore

/// Filter-Chips wie die App (IosChatFilterVectorsTest.kt): Reihenfolge und Ordnen (ChatFilterOrder) und der Abgleich über die
/// Konto-Einstellungen (ChatFilterSync) – dieselben Fälle, dieselben Zahlen und Texte.
final class ChatFilterVectorTests: XCTestCase {
    private var vectors: [String: Any] {
        get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-chatfilter.json") }
    }

    private func numbers(_ raw: Any?) -> [String: Int64] {
        ((raw as? [String: Any]) ?? [:]).mapValues { ($0 as! NSNumber).int64Value }
    }

    func testSyncedNamesMatchApp() throws {
        for e in try vectors.list("synced") {
            XCTAssertEqual(AccountSync.isSynced(e.str("key")), e["synced"] as? Bool, e.str("key"))
        }
    }

    func testEncodedValuesMatchApp() throws {
        for e in try vectors.list("encode") {
            let s = ChatFilterSettings(positions: numbers(e["positions"]), hidden: Set(e["hidden"] as! [String]))
            for (key, value) in e.dict("values") {
                XCTAssertEqual(ChatFilterSync.encode(s, key), value as? String, "\(e.str("state")) \(key)")
            }
        }
    }

    func testDecodedEntriesMatchApp() throws {
        for e in try vectors.list("decode") {
            let out = ChatFilterSync.decode(ChatFilterSettings(hidden: [ChatFilterOrder.groups]), e.str("key"), e.str("value"))
            XCTAssertEqual(out != nil, e["ok"] as? Bool, "\(e.str("key"))=\(e.str("value"))")
            guard let out else { continue }
            XCTAssertEqual(out.positions, numbers(e["positions"]))
            XCTAssertEqual(out.hidden, Set(e["hidden"] as! [String]))
        }
    }

    func testOrderAndReorderMatchApp() throws {
        let v = try vectors
        let lists = (v["lists"] as! [[Any]]).map { ($0[0] as! String, ($0[1] as! NSNumber).int64Value) }
        let networks = v["networks"] as! [String]
        XCTAssertEqual(v.int("defaultBase"), ChatFilterOrder.defaultBase)
        for e in v.list("reorder") {
            let stored = numbers(e["stored"])
            XCTAssertEqual(ChatFilterOrder.order(lists, stored: stored, networks: networks), e["before"] as! [String])
            let moves = ChatFilterOrder.reorder(lists, stored: stored, wanted: e["wanted"] as! [String], networks: networks)
            XCTAssertEqual(moves.lists, numbers(e["lists"]), "\(e["wanted"]!)")
            XCTAssertEqual(moves.fixed, numbers(e["fixed"]), "\(e["wanted"]!)")
        }
        let wa = ChatFilterOrder.netKey("whatsapp")
        XCTAssertEqual(ChatFilterOrder.newPosition(now: 1_700_000_200_000, lists: lists.map(\.1), stored: [wa: 1_700_000_200_010]), v.int("newPosition"))
    }
}
