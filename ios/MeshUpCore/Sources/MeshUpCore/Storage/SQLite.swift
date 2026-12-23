import Foundation
import SQLite3

/// Schlanker Zugriff auf SQLite (im System enthalten) – genug für Kontakte, Nachrichten und Umschläge. Thread-sicher über eine
/// Sperre; vorbereitete Anweisungen bleiben für den nächsten Aufruf liegen (statements).
final class SQLiteDatabase: @unchecked Sendable {
    enum Value: Equatable {
        case int(Int64)
        case text(String)
        case blob(Data)
        case null
    }

    /// Eine Zeile; die Spaltennamen teilen sich alle Zeilen einer Abfrage (ein Verlauf hat Hunderte Zeilen mit Dutzenden Spalten).
    struct Row {
        fileprivate let columns: [String: Int]
        fileprivate let values: [Value]

        /// Der Wert selbst – unterscheidet NULL von 0; nil = keine solche Spalte.
        func value(_ name: String) -> Value? { columns[name].map { values[$0] } }

        func int(_ name: String) -> Int64 {
            if case .int(let v) = value(name) { return v }
            return 0
        }

        func bool(_ name: String) -> Bool { int(name) != 0 }

        func text(_ name: String) -> String? {
            if case .text(let v) = value(name) { return v }
            return nil
        }

        func blob(_ name: String) -> Data? {
            switch value(name) {
            case .blob(let v): return v
            case .text(let v): return Data(v.utf8)
            default: return nil
            }
        }
    }

    struct SQLiteError: Error, CustomStringConvertible {
        let description: String
        /// Ergebniscode von SQLite (SQLITE_FULL, SQLITE_CORRUPT …; 0 = unbekannt).
        var code: Int32 = 0

        var isFull: Bool { code == SQLITE_FULL }

        /// Keine bzw. eine beschädigte Datenbank.
        var isDamaged: Bool { code == SQLITE_CORRUPT || code == SQLITE_NOTADB }

        /// Liegt es an Speicher oder Datei (voll, gesperrt, beschädigt) statt an der Anweisung oder einer einzelnen Zeile?
        var isEnvironment: Bool {
            [SQLITE_FULL, SQLITE_IOERR, SQLITE_BUSY, SQLITE_LOCKED, SQLITE_READONLY, SQLITE_CANTOPEN, SQLITE_CORRUPT, SQLITE_NOTADB, SQLITE_NOMEM]
                .contains(code)
        }
    }

    private var db: OpaquePointer?
    private var firstFault: SQLiteError?
    private var faultCount = 0
    private let lock = NSRecursiveLock()
    /// Vorbereitete Anweisungen je Text, zurückgesetzt und ohne Werte – das Vorbereiten kostet bei kleinen Abfragen am meisten.
    private var statements = [String: OpaquePointer]()
    private static let maxStatements = 200
    private static let transient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    /// [path] = nil: nur im Speicher (Tests).
    init(path: String?) throws {
        let flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX
        guard sqlite3_open_v2(path ?? ":memory:", &db, flags, nil) == SQLITE_OK else {
            let message = db.map { String(cString: sqlite3_errmsg($0)) } ?? "unbekannt"
            sqlite3_close(db)
            throw SQLiteError(description: "Datenbank lässt sich nicht öffnen: \(message)")
        }
        // App und Notification Service Extension teilen sich die Datenbank (App Group): kurz warten statt SQLITE_BUSY.
        sqlite3_busy_timeout(db, 5000)
        try execute("PRAGMA journal_mode = WAL")
        try execute("PRAGMA foreign_keys = ON")
    }

    deinit {
        dropStatements()
        sqlite3_close(db)
    }

    private func dropStatements() {
        for s in statements.values { sqlite3_finalize(s) }
        statements = [:]
    }

    /// Anweisung zu [sql], frisch oder von einem früheren Aufruf. Nur unter der Sperre.
    private func statement(_ sql: String) throws -> OpaquePointer? {
        if let known = statements[sql] { return known }
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v3(db, sql, -1, UInt32(SQLITE_PREPARE_PERSISTENT), &stmt, nil) == SQLITE_OK else { throw error(sql) }
        // Abfragen mit wechselnder Zahl von Platzhaltern sammeln sich an: dann von vorn.
        if statements.count >= SQLiteDatabase.maxStatements { dropStatements() }
        if let stmt { statements[sql] = stmt }
        return stmt
    }

    func execute(_ sql: String, _ params: [Value] = []) throws {
        _ = try run(sql, params)
    }

    /// Wie execute, liefert die Zahl der geänderten Zeilen – unter derselben Sperre, sonst zählte die Anweisung eines anderen Threads.
    func update(_ sql: String, _ params: [Value] = []) throws -> Int {
        try lock.withLock {
            _ = try run(sql, params)
            return Int(sqlite3_changes(db))
        }
    }

    func query(_ sql: String, _ params: [Value] = []) throws -> [Row] {
        try run(sql, params)
    }

    /// Anzahl der zuletzt geänderten Zeilen (nach INSERT OR IGNORE: 0 = gab es schon).
    var changes: Int {
        lock.withLock { Int(sqlite3_changes(db)) }
    }

    /// Erster Fehler seit dem Öffnen (einer an Speicher oder Datei vor allen anderen), der nicht bloß eine einzelne Zeile betrifft (dort: Schlüssel doppelt, falscher Typ). Eine
    /// Übernahme schreibt über viele Wege, die Fehler verschlucken (`try?`) – daran erkennt sie, dass etwas fehlt, bevor sie
    /// etwas ersetzt (Backup/AccountBackup.swift).
    var fault: SQLiteError? { lock.withLock { firstFault } }

    /// Anzahl solcher Fehler seit dem Öffnen – für einen Abschnitt in einer Datenbank, die schon länger offen ist.
    var faults: Int { lock.withLock { faultCount } }

    /// Mehrere Anweisungen in einer Transaktion.
    func transaction<T>(_ body: () throws -> T) throws -> T {
        try lock.withLock {
            try execute("BEGIN IMMEDIATE")
            do {
                let result = try body()
                try execute("COMMIT")
                return result
            } catch {
                try? execute("ROLLBACK")
                throw error
            }
        }
    }

    private func run(_ sql: String, _ params: [Value]) throws -> [Row] {
        try lock.withLock {
            let stmt = try statement(sql)
            // Gleich zurücksetzen: Eine offene Abfrage hielte die Datenbank fest, gebundene Bilder den Speicher.
            defer {
                sqlite3_reset(stmt)
                sqlite3_clear_bindings(stmt)
            }
            for (i, p) in params.enumerated() {
                let index = Int32(i + 1)
                switch p {
                case .int(let v): sqlite3_bind_int64(stmt, index, v)
                case .text(let v): sqlite3_bind_text(stmt, index, v, -1, SQLiteDatabase.transient)
                case .blob(let v):
                    _ = v.withUnsafeBytes { sqlite3_bind_blob(stmt, index, $0.baseAddress, Int32(v.count), SQLiteDatabase.transient) }
                case .null: sqlite3_bind_null(stmt, index)
                }
            }
            var rows = [Row]()
            var columns = [String: Int]()
            while true {
                let rc = sqlite3_step(stmt)
                if rc == SQLITE_DONE { break }
                guard rc == SQLITE_ROW else { throw error(sql) }
                let count = sqlite3_column_count(stmt)
                // Erst nach dem ersten Schritt: Hat sich eine Tabelle geändert, bereitet SQLite die Anweisung dabei neu vor.
                if rows.isEmpty { for c in 0..<count { columns[String(cString: sqlite3_column_name(stmt, c))] = Int(c) } }
                var values = [Value]()
                values.reserveCapacity(Int(count))
                for c in 0..<count {
                    switch sqlite3_column_type(stmt, c) {
                    case SQLITE_INTEGER: values.append(.int(sqlite3_column_int64(stmt, c)))
                    case SQLITE_TEXT: values.append(.text(String(cString: sqlite3_column_text(stmt, c))))
                    case SQLITE_BLOB:
                        let n = Int(sqlite3_column_bytes(stmt, c))
                        values.append(.blob(n == 0 ? Data() : Data(bytes: sqlite3_column_blob(stmt, c), count: n)))
                    default: values.append(.null)
                    }
                }
                rows.append(Row(columns: columns, values: values))
            }
            return rows
        }
    }

    private func error(_ sql: String) -> SQLiteError {
        let code = sqlite3_errcode(db) & 0xff
        let e = SQLiteError(description: "\(String(cString: sqlite3_errmsg(db))) – \(sql.prefix(80))", code: code)
        let row = code == SQLITE_CONSTRAINT || code == SQLITE_MISMATCH || code == SQLITE_TOOBIG
        if !row {
            faultCount += 1
            if firstFault == nil || (e.isEnvironment && firstFault?.isEnvironment == false) { firstFault = e }
        }
        return e
    }
}

extension SQLiteDatabase.Value {
    static func bool(_ v: Bool) -> Self { .int(v ? 1 : 0) }
    static func optionalText(_ v: String?) -> Self { v.map { .text($0) } ?? .null }
}
