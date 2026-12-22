import Foundation

/// Tausch des Kontos auf diesem Gerät: Datenbank, Dateien und Schlüssel auf einmal gegen das Vorbereitete in [staged] – nach einem Backup
/// wie nach einem Umzug. Ganz oder gar nicht: Das bisherige Konto liegt so lange daneben ([asideName]) und kommt bei einem Fehler zurück.
///
/// Auch wenn die App mittendrin endet: Nach einem Umzug hat sich das alte Handy schon zurückgesetzt – das Vorbereitete ist dann das
/// einzige Exemplar des Kontos. Im Ordner daneben steht darum, was es vorher gab ([Journal]), und [recover] bringt den Tausch beim
/// nächsten Start zu Ende (alles lag schon am Platz) oder nimmt ihn ganz zurück, samt dem Vorbereiteten.
struct AccountSwap {
    static let stagedDatabase = "meshup.sqlite"
    static let asideName = "replaced"
    private static let journalName = "swap.json"
    /// Alles liegt am Platz, es fehlt nur noch der Schlüssel – er steht darin.
    private static let doneName = "swap.key"

    private struct Journal: Codable {
        /// Namen, die es vor dem Tausch gab.
        var had: [String]
    }

    /// Test: nach so vielen Schritten endet die App.
    nonisolated(unsafe) static var killAfterForTests: Int?
    struct Killed: Error {}

    let databasePath: String
    /// nil = das Vorbereitete gibt es nicht mehr (Backup: temporärer Ordner).
    let staged: URL?

    private var fm: FileManager { .default }
    private var base: URL { URL(fileURLWithPath: databasePath).deletingLastPathComponent() }
    private var aside: URL { base.appendingPathComponent(AccountSwap.asideName, isDirectory: true) }

    /// Was getauscht wird: Name im Ordner daneben (und im Vorbereiteten) → Platz.
    private var parts: [(name: String, target: URL)] {
        ["", "-wal", "-shm"].map { (AccountSwap.stagedDatabase + $0, URL(fileURLWithPath: databasePath + $0)) }
            + [("files", Messenger.mediaDirectory(databasePath))]
            + (AccountBackup.sideFolders + [WallpaperHandover.directory]).map { ($0, base.appendingPathComponent($0)) }
    }

    func run(key: Data, secrets: SecretStore) throws {
        guard let staged else { throw BackupError(.incomplete, "Nichts vorbereitet") }
        var steps = 0
        func step() throws {
            if let n = AccountSwap.killAfterForTests, steps == n { throw Killed() }
            steps += 1
        }
        try fm.createDirectory(at: base, withIntermediateDirectories: true)
        try? fm.removeItem(at: aside)
        try fm.createDirectory(at: aside, withIntermediateDirectories: true)
        do {
            try step()
            let had = parts.filter { fm.fileExists(atPath: $0.target.path) }.map(\.name)
            try JSONEncoder().encode(Journal(had: had)).write(to: aside.appendingPathComponent(AccountSwap.journalName), options: .atomic)
            for p in parts where had.contains(p.name) {
                try step()
                try fm.moveItem(at: p.target, to: aside.appendingPathComponent(p.name))
            }
            for p in parts where fm.fileExists(atPath: staged.appendingPathComponent(p.name).path) {
                try step()
                try fm.moveItem(at: staged.appendingPathComponent(p.name), to: p.target)
            }
            try step()
            try key.write(to: aside.appendingPathComponent(AccountSwap.doneName), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            try step()
            try takeKey(key, secrets)
        } catch let e as Killed {
            throw e
        } catch {
            rollback()
            throw error
        }
        try step()
        try? fm.removeItem(at: aside)
    }

    /// Beim Start, bevor etwas Datenbank oder Schlüssel öffnet: einen abgerissenen Tausch zu Ende bringen oder zurücknehmen.
    func recover(secrets: SecretStore) {
        guard fm.fileExists(atPath: aside.path) else { return }
        if let key = try? Data(contentsOf: aside.appendingPathComponent(AccountSwap.doneName)), key.count == 32 {
            do {
                try takeKey(key, secrets)
                try? fm.removeItem(at: aside)
            } catch {
                // Die neue Datenbank mit dem alten Schlüssel ginge nicht: lieber ganz zurück.
                rollback()
            }
        } else {
            rollback()
        }
    }

    /// Erst das Postfach-Geheimnis weg, dann der neue Schlüssel: Scheitert der zweite Schritt, richtet das bisherige Konto nur sein Postfach
    /// neu ein – andersherum bliebe dem neuen Konto die Kennung des alten.
    private func takeKey(_ key: Data, _ secrets: SecretStore) throws {
        try secrets.delete(IdentityStore.mailboxSecretName)
        try secrets.write(IdentityStore.identityName, key)
    }

    /// Alles zurück an seinen Platz: das Neue ins Vorbereitete (gibt es das nicht mehr, weg damit), das Bisherige aus dem Ordner daneben.
    /// Lässt sich ein Teil nicht bewegen, bleibt der Ordner für den nächsten Start liegen.
    private func rollback() {
        try? fm.removeItem(at: aside.appendingPathComponent(AccountSwap.doneName))
        let journal = aside.appendingPathComponent(AccountSwap.journalName)
        guard let data = try? Data(contentsOf: journal), let had = (try? JSONDecoder().decode(Journal.self, from: data))?.had else {
            // Vor dem ersten Schritt: Es ist noch nichts bewegt.
            try? fm.removeItem(at: aside)
            return
        }
        var complete = true
        for p in parts {
            let old = aside.appendingPathComponent(p.name)
            let moved = fm.fileExists(atPath: old.path)
            if fm.fileExists(atPath: p.target.path), moved || !had.contains(p.name) {
                let back = staged.flatMap { fm.fileExists(atPath: $0.path) ? $0.appendingPathComponent(p.name) : nil }
                do {
                    if let back { try fm.moveItem(at: p.target, to: back) } else { try fm.removeItem(at: p.target) }
                } catch {
                    complete = false
                    continue
                }
            }
            if moved, (try? fm.moveItem(at: old, to: p.target)) == nil { complete = false }
        }
        if complete { try? fm.removeItem(at: aside) }
    }
}
