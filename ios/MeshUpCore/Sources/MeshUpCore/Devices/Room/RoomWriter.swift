import Foundation
import SQLite3

/// Ein Wert für eine Spalte der Room-Datenbank – anders als [SQLiteDatabase.Value] auch mit REAL (Standorte).
enum RoomValue: Equatable, Sendable {
    case int(Int64)
    case real(Double)
    case text(String)
    case blob(Data)
    case null

    static func bool(_ v: Bool) -> RoomValue { .int(v ? 1 : 0) }
    static func int(_ v: Int) -> RoomValue { .int(Int64(v)) }
    static func text(_ v: String?) -> RoomValue { v.map { .text($0) } ?? .null }
    static func blob(_ v: Data?) -> RoomValue { v.map { .blob($0) } ?? .null }
    static func real(_ v: Double?) -> RoomValue { v.map { .real($0) } ?? .null }
}

/// Schreibt eine neue Room-Datenbank der App ([RoomSchema]): Tabellen und Indizes wie Room sie anlegt, room_master_table mit
/// der Prüfsumme und `PRAGMA user_version` – die App öffnet die Datei dann wie ihre eigene (bzw. wandert eine ältere Version hoch).
///
/// [insert] nimmt Zeilen als Spaltenname → Wert. Was fehlt, bekommt die SQL-Vorgabe der Spalte bzw. – bei NOT NULL ohne Vorgabe –
/// 0, '' oder einen leeren BLOB (die Vorgaben der Entities der App); ein unbekannter Spaltenname ist ein Fehler.
final class RoomWriter {
    struct WriterError: Error, CustomStringConvertible {
        let description: String
    }

    private var db: OpaquePointer?
    private var statements = [String: OpaquePointer]()
    private let tables: [String: RoomSchema.Table]
    /// Zeilen, die es (Primärschlüssel) schon gab – INSERT OR IGNORE hat sie übergangen.
    private(set) var ignored = [String: Int]()
    private(set) var written = [String: Int]()
    private static let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    /// Legt die Datenbank [url] neu an (eine vorhandene Datei wird ersetzt).
    init(url: URL) throws {
        tables = Dictionary(uniqueKeysWithValues: RoomSchema.tables.map { ($0.name, $0) })
        for suffix in ["", "-wal", "-shm", "-journal"] { try? FileManager.default.removeItem(atPath: url.path + suffix) }
        guard sqlite3_open_v2(url.path, &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE, nil) == SQLITE_OK else {
            let message = db.map { String(cString: sqlite3_errmsg($0)) } ?? "unbekannt"
            sqlite3_close(db)
            db = nil
            throw WriterError(description: "Room-Datenbank lässt sich nicht anlegen: \(message)")
        }
        // Eine Datei ohne WAL: Room öffnet sie und stellt selbst um.
        try execute("PRAGMA journal_mode = DELETE")
        try execute("BEGIN")
        for t in RoomSchema.tables {
            try execute(t.create)
            for i in t.indices { try execute(i) }
        }
        for q in RoomSchema.setup { try execute(q) }
    }

    deinit {
        for s in statements.values { sqlite3_finalize(s) }
        sqlite3_close(db)
    }

    func execute(_ sql: String) throws {
        guard sqlite3_exec(db, sql, nil, nil, nil) == SQLITE_OK else { throw error(sql) }
    }

    /// Eine Zeile in [table]; false = gab es schon (gleicher Primärschlüssel).
    @discardableResult
    func insert(_ table: String, _ values: [String: RoomValue]) throws -> Bool {
        guard let t = tables[table] else { throw WriterError(description: "Unbekannte Tabelle \(table)") }
        let known = Set(t.columns.map(\.name))
        if let unknown = values.keys.first(where: { !known.contains($0) }) {
            throw WriterError(description: "Unbekannte Spalte \(table).\(unknown)")
        }
        var names = [String]()
        var row = [RoomValue]()
        for c in t.columns {
            if let v = values[c.name] {
                if v == .null && c.notNull { throw WriterError(description: "\(table).\(c.name) darf nicht leer sein") }
                names.append(c.name)
                row.append(v)
            } else if c.defaultValue == nil && c.notNull {
                names.append(c.name)
                switch c.affinity {
                case "TEXT": row.append(.text(""))
                case "BLOB": row.append(.blob(Data()))
                case "REAL": row.append(.real(0))
                default: row.append(.int(0))
                }
            }
        }
        let sql = "INSERT OR IGNORE INTO `\(table)` (" + names.map { "`\($0)`" }.joined(separator: ", ") + ") VALUES ("
            + Array(repeating: "?", count: names.count).joined(separator: ", ") + ")"
        let stmt = try prepared(sql)
        sqlite3_reset(stmt)
        sqlite3_clear_bindings(stmt)
        for (i, v) in row.enumerated() {
            let index = Int32(i + 1)
            switch v {
            case .int(let x): sqlite3_bind_int64(stmt, index, x)
            case .real(let x): sqlite3_bind_double(stmt, index, x)
            case .text(let x): sqlite3_bind_text(stmt, index, x, -1, RoomWriter.transient)
            // Leer: ein BLOB der Länge 0 (ohne Zeiger bände SQLite NULL).
            case .blob(let x) where x.isEmpty: sqlite3_bind_zeroblob(stmt, index, 0)
            case .blob(let x): _ = x.withUnsafeBytes { sqlite3_bind_blob(stmt, index, $0.baseAddress, Int32(x.count), RoomWriter.transient) }
            case .null: sqlite3_bind_null(stmt, index)
            }
        }
        guard sqlite3_step(stmt) == SQLITE_DONE else { throw error(sql) }
        let added = sqlite3_changes(db) > 0
        if added { written[table, default: 0] += 1 } else { ignored[table, default: 0] += 1 }
        return added
    }

    /// Fertig: Transaktion abschließen, Version setzen, verdichten und schließen.
    func finish() throws {
        try execute("COMMIT")
        try execute("PRAGMA user_version = \(RoomSchema.version)")
        try execute("VACUUM")
        for s in statements.values { sqlite3_finalize(s) }
        statements = [:]
        sqlite3_close(db)
        db = nil
    }

    private func prepared(_ sql: String) throws -> OpaquePointer {
        if let s = statements[sql] { return s }
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { throw error(sql) }
        statements[sql] = stmt
        return stmt
    }

    private func error(_ sql: String) -> WriterError {
        WriterError(description: "\(db.map { String(cString: sqlite3_errmsg($0)) } ?? "geschlossen") – \(sql.prefix(120))")
    }
}
