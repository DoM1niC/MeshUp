import Foundation
import os

/// Datei-Frames der SecureLink (FrameType der App: FILE_QUERY … FILE_CHUNK).
public extension FrameType {
    static let fileQuery: UInt8 = 0x50
    static let fileHave: UInt8 = 0x51
    static let fileRequest: UInt8 = 0x52
    static let fileChunk: UInt8 = 0x53
}

/// Große Dateien P2P wie files/FileTransfers.kt der App, ähnlich BitTorrent: Die Datei liegt in Blöcken, jeder mit
/// ChaCha20-Poly1305 verschlüsselt (Schlüssel nur im Ende-zu-Ende-Manifest) und per SHA-256 prüfbar. Jedes verbundene Gerät mit
/// Blöcken kann liefern; lesen kann nur, wer das Manifest hat.
///
/// Frames (Big Endian): FILE_QUERY count(u16) | id(16)… · FILE_HAVE count(u16) | {id(16) flags(u8) len(u16) bits}… ·
/// FILE_REQUEST id(16) | count(u16) | index(u32)… · FILE_CHUNK id(16) | index(u32) | verschlüsselter Block.
///
/// Auf der Platte: unvollständige Downloads als „<id>.part“ (verschlüsselte Blöcke an index·(chunkSize+16)); fertige und eigene
/// Dateien entschlüsselt unter „<id>/<Name>“ – geliefert wird daraus, die Blöcke werden dafür neu versiegelt (gleicher Schlüssel,
/// gleiche Nonce: dieselben Bytes wie die Prüfsummen).
actor FileTransfers {
    static let maxSize: Int64 = FileCrypto.maxSize
    static let maxQuery = 256
    /// So viele angefragte Dateien merken wir uns höchstens je Gegenüber.
    static let maxInterested = 4096
    static let maxRequest = 16
    static let inflightPerPeer = 8
    static let requestTimeout: TimeInterval = 20
    static let announceEvery = 16
    static let tick: UInt64 = 250_000_000
    static let requery: TimeInterval = 30
    /// Automatisch geladen wird bis zu dieser Größe (IncomingHandler.AUTO_DOWNLOAD_BYTES).
    static let autoDownloadBytes: Int64 = 50 * 1024 * 1024

    private let store: Store
    private let engine: MeshEngine
    let dir: URL
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "Files")

    private final class Active {
        var meta: Store.FileRow
        let fileIdBytes: Data
        var have: ChunkBits
        var haveCount: Int
        var dirty = false
        var flushedAt = Date()
        /// Block, den der Player zuletzt brauchte (−1 = kein Player offen): ab hier wird zuerst angefordert.
        var playhead = -1
        /// Anfragen des Players, die gerade lesen, mit dem Block, den sie brauchen – die jüngste zuletzt.
        var reads = [(id: UUID, index: Int)]()
        /// Ganz geladen, aber nicht zu entschlüsseln ([finish]) – lädt nur auf Wunsch neu, nicht für den Player.
        var damaged = false

        init(_ meta: Store.FileRow) {
            self.meta = meta
            fileIdBytes = Data(hex: meta.fileId) ?? Data()
            have = meta.complete ? ChunkBits.full(meta.chunkCount) : ChunkBits(packed: meta.have)
            haveCount = meta.complete ? meta.chunkCount : have.cardinality
        }

        var complete: Bool { haveCount >= meta.chunkCount }
        var stride: Int64 { Int64(meta.chunkSize) + Int64(FileCrypto.tagSize) }
        func plainLength(_ index: Int) -> Int { FileCrypto.plainLength(index: index, size: meta.size, chunkSize: meta.chunkSize) }

        /// Stellen mit Vorrang, die dringendste zuerst.
        var heads: [Int] {
            let open = reads.reversed().map(\.index)
            return open.isEmpty && playhead >= 0 ? [playhead] : open
        }
    }

    private struct Pending {
        var peer: String
        var at: Date
    }

    private var active = [String: Active]()
    private var peerHave = [String: [String: ChunkBits]]()
    private var interested = [String: Set<String>]()
    private var inflight = [String: [Int: Pending]]()
    private var deleted = Set<String>()
    private var linked = Set<String>()
    private var loop: Task<Void, Never>?
    private var lastQuery = Date.distantPast
    private var meters = [String: (bytes: Int, since: Date, rate: Int)]()
    /// Fertig geladen (Datei-ID) – der Messenger macht daraus z. B. eine abspielbare Sprachnachricht.
    private var completed: (@Sendable (String) async -> Void)?
    /// Fortschritt hat sich geändert (Chat) – die Oberfläche lädt neu.
    private var changed: (@Sendable (String) async -> Void)?
    /// Nach diesen gewünschten, noch unvollständigen Dateien wurde gerade gefragt (neuer Download bzw. die regelmäßige
    /// Nachfrage; FileTransfers.onQueried der App) – Netz-Chats lassen damit vergessene Medien-Angebote wiederherstellen.
    private var queried: (@Sendable ([String]) async -> Void)?
    /// Der Player hat einen Download angestoßen – der Messenger braucht dann eine Verbindung zu dem, der die Datei hat.
    private var started: (@Sendable () async -> Void)?
    /// Ist das Netz gerade getaktet ([AutoDownload])?
    private let metered: @Sendable () async -> Bool
    /// Wartende Leser je Datei ([block]).
    private var waiting = [String: [UUID: CheckedContinuation<Void, Never>]]()

    init(store: Store, engine: MeshEngine, dir: URL, metered: Bool? = nil) {
        self.store = store
        self.engine = engine
        self.dir = dir
        self.metered = { if let metered { metered } else { await NetworkCost.shared.settled() } }
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    func setCallbacks(completed: @escaping @Sendable (String) async -> Void, changed: @escaping @Sendable (String) async -> Void,
                      queried: (@Sendable ([String]) async -> Void)? = nil, started: (@Sendable () async -> Void)? = nil) {
        self.completed = completed
        self.changed = changed
        self.queried = queried
        self.started = started
    }

    private func noteQueried(_ ids: [String]) {
        guard let queried, !ids.isEmpty else { return }
        Task { await queried(ids) }
    }

    func stop() {
        loop?.cancel()
        loop = nil
        flush(force: true)
    }

    // ---------------------------------------------------------------- Pfade

    nonisolated func plainURL(fileId: String, name: String) -> URL {
        // Früher gespeicherte Namen: „.“ und „..“ wären der Ordner selbst bzw. der darüber.
        let safe = name == "." || name == ".." ? "Datei" : name
        return dir.appendingPathComponent(fileId, isDirectory: true).appendingPathComponent(safe)
    }

    nonisolated func partURL(_ fileId: String) -> URL { dir.appendingPathComponent(fileId + ".part") }

    /// MIME-Typ wie registerIncoming: höchstens 100 Zeichen, sonst application/octet-stream.
    static func cleanMime(_ mime: String) -> String {
        let cut = String(decoding: Array(mime.utf16.prefix(100)), as: UTF16.self)
        return cut.trimmingCharacters(in: .whitespaces).isEmpty ? "application/octet-stream" : cut
    }

    // ---------------------------------------------------------------- Eigene Dateien

    /// Eigene Datei vorbereiten (prepareOutgoing): Blöcke versiegeln, Prüfsummen rechnen, Klartext unter „<id>/<Name>“ ablegen.
    /// Läuft außerhalb des Actors (große Dateien dauern). Liefert das Manifest ohne Vorschaubild und Maße.
    nonisolated func prepareOutgoing(source: URL, name: String, mime: String) throws -> (offer: FileOffer, row: Store.FileRow) {
        let attributes = try FileManager.default.attributesOfItem(atPath: source.path)
        let size = (attributes[.size] as? NSNumber)?.int64Value ?? 0
        guard size > 0 else { throw ProtocolError("Leere Datei") }
        guard size <= FileTransfers.maxSize else { throw ProtocolError("Datei zu groß (höchstens 2 GB)") }
        let fileId = Crypto.randomBytes(16)
        let key = Crypto.randomBytes(32)
        let chunkSize = FileCrypto.chunkSize(for: size)
        let count = FileCrypto.chunkCount(size: size, chunkSize: chunkSize)
        let cleanName = FileCrypto.sanitizeName(name)
        let target = plainURL(fileId: fileId.hex, name: cleanName)
        try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? FileManager.default.removeItem(at: target)
        try FileManager.default.copyItem(at: source, to: target)
        let input = try FileHandle(forReadingFrom: target)
        defer { try? input.close() }
        var hashes = Data(capacity: count * 32)
        for i in 0..<count {
            // Je Block ein eigener Pool: sonst sammeln sich bei großen Dateien die gelesenen Puffer bis zum Ende an.
            try autoreleasepool {
                let plain = try input.read(upToCount: chunkSize) ?? Data()
                guard plain.count == FileCrypto.plainLength(index: i, size: size, chunkSize: chunkSize) else { throw ProtocolError("Datei änderte sich beim Lesen") }
                hashes.append(Crypto.sha256(try FileCrypto.seal(key: key, fileId: fileId, index: i, plain: plain)))
            }
        }
        let offer = FileOffer(fileId: fileId, name: cleanName, mime: FileTransfers.cleanMime(mime), size: size, chunkSize: chunkSize, key: key, hashes: hashes)
        let row = Store.FileRow(fileId: fileId.hex, chat: "", messageId: "", name: cleanName, mime: offer.mime, size: size, chunkSize: chunkSize,
                                chunkCount: count, key: key, hashes: hashes, have: Data(), haveCount: count, complete: true, wanted: false,
                                own: true, createdAt: Store.now())
        return (offer, row)
    }

    /// Eigene Datei nach [prepareOutgoing] für die Nachricht [messageId] anmelden – ab jetzt liefern wir sie.
    func registerOwn(_ row: Store.FileRow, chat: String, messageId: String) {
        var r = row
        r.chat = chat
        r.messageId = messageId
        _ = store.insertFile(r)
        deleted.remove(r.fileId)
        active[r.fileId] = Active(r)
    }

    /// Bekannte Datei erneut anbieten (Weiterleiten): das Manifest aus der Tabelle.
    func offer(fileId: String) -> FileOffer? {
        guard let f = store.file(fileId), f.complete, !f.hashes.isEmpty, let id = Data(hex: fileId) else { return nil }
        return FileOffer(fileId: id, name: f.name, mime: f.mime, size: f.size, chunkSize: f.chunkSize, key: f.key, hashes: f.hashes)
    }

    // ---------------------------------------------------------------- Empfangen

    /// Manifest aus einer Nachricht übernehmen (registerIncoming); nil = ungültig bzw. dieselbe ID mit anderem Inhalt.
    /// [verifyByKey]: Das Angebot darf ohne Block-Prüfsummen kommen – nur von der eigenen Bridge (Netz-Chats), die ein Medium erst
    /// holt, wenn es jemand annimmt. Jeder Block wird dann über den AEAD-Tag geprüft (den Schlüssel kennt nur, wer das Manifest hat).
    func registerIncoming(_ offer: FileOffer, chat: String, messageId: String, autoDownload: Bool, verifyByKey: Bool = false) async -> String? {
        // Über Mobilfunk nur die erlaubten Arten; der Rest wartet auf einen Tipp. Vor allem anderen: Danach gibt der Actor bis zum
        // Eintragen nicht mehr ab.
        let autoDownload = autoDownload ? await autoAllowed(offer) : false
        guard offer.fileId.count == 16, offer.key.count == 32 else { return nil }
        guard offer.size > 0, offer.size <= FileTransfers.maxSize else { return nil }
        guard (FileCrypto.minChunk...FileCrypto.maxChunk).contains(offer.chunkSize) else { return nil }
        let count = FileCrypto.chunkCount(size: offer.size, chunkSize: offer.chunkSize)
        let byKey = verifyByKey && offer.hashes.isEmpty
        guard offer.hashes.count == count * 32 || byKey else { return nil }
        let id = offer.idHex
        if let existing = store.file(id) {
            // Ohne Prüfsummen: dieselbe Datei, auch wenn sie hier schon nachgerechnet sind.
            let same = existing.key == offer.key && existing.size == offer.size && (existing.hashes == offer.hashes || byKey)
            return same ? id : nil
        }
        let row = Store.FileRow(fileId: id, chat: chat, messageId: messageId, name: FileCrypto.sanitizeName(offer.name), mime: FileTransfers.cleanMime(offer.mime),
                                size: offer.size, chunkSize: offer.chunkSize, chunkCount: count, key: offer.key, hashes: offer.hashes, have: Data(),
                                haveCount: 0, complete: false, wanted: autoDownload, own: false, createdAt: Store.now())
        _ = store.insertFile(row)
        deleted.remove(id)
        if autoDownload { startDownload(id) }
        return id
    }

    /// Darf ein Angebot jetzt von selbst laden (autoAllowed der App)? Nach dem Netz wird nur gefragt, wenn es darauf ankommt.
    private func autoAllowed(_ offer: FileOffer) async -> Bool {
        let kind = AutoDownload.kind(of: offer)
        let mobile = store.mobileAutoDownload
        if mobile.contains(kind) { return true }
        return AutoDownload.allowed(kind, metered: await metered(), mobile: mobile)
    }

    func startDownload(_ fileId: String) {
        guard let a = load(fileId), !a.complete else { return }
        a.damaged = false
        a.meta.wanted = true
        store.setFileWanted(fileId, true)
        query([fileId], to: Array(linked))
        noteQueried([fileId])
        wake()
    }

    func pauseDownload(_ fileId: String) {
        guard let a = load(fileId) else { return }
        a.meta.wanted = false
        a.playhead = -1
        store.setFileWanted(fileId, false)
        inflight[fileId] = nil
    }

    /// Zwischenstand einer Datei vergessen (Speicher verwalten, Usage/StorageUsage.swift): beim nächsten Gebrauch neu aus der Tabelle.
    func forget(_ fileId: String) {
        active[fileId] = nil
        inflight[fileId] = nil
        meters[fileId] = nil
        wakeReaders(fileId)
    }

    func delete(_ fileId: String) {
        deleted.insert(fileId)
        active[fileId] = nil
        inflight[fileId] = nil
        meters[fileId] = nil
        try? FileManager.default.removeItem(at: partURL(fileId))
        try? FileManager.default.removeItem(at: dir.appendingPathComponent(fileId, isDirectory: true))
        store.deleteFile(fileId)
        wakeReaders(fileId)
    }

    /// Stand für die Oberfläche: vorhandene Blöcke, Gesamtzahl, fertig, gewünscht, Tempo (Byte/s), Quellen.
    func progress(_ fileId: String) -> FileProgress? {
        guard let a = load(fileId) else { return nil }
        let sources = peerHave.values.filter { $0[fileId] != nil }.count
        return FileProgress(have: a.haveCount, count: a.meta.chunkCount, size: a.meta.size, complete: a.meta.complete, wanted: a.meta.wanted,
                            own: a.meta.own, bytesPerSecond: meters[fileId]?.rate ?? 0, sources: sources)
    }

    /// Entschlüsselte Datei, sobald sie ganz da ist – also nach [finish]: Vorher steht unter dem Namen erst ein Teil.
    func localURL(_ fileId: String) -> URL? {
        guard let a = load(fileId), a.meta.complete else { return nil }
        let url = plainURL(fileId: fileId, name: a.meta.name)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    // ---------------------------------------------------------------- Lesen (Player)

    /// Zum Abspielen öffnen, auch unvollständig; nil = unbekannt bzw. gelöscht.
    func stream(_ fileId: String) -> FileStream? {
        guard let a = load(fileId) else { return nil }
        return FileStream(files: self, row: a.meta)
    }

    /// Block [index] entschlüsselt (P2PDataSource.read, awaitChunk und readPlain der App): Fehlt er, wird er vorrangig angefordert, und
    /// der Aufruf wartet, bis er hier liegt – beliebig lange, auch ohne Gerät, das ihn hat. Auf der Platte liegen nur geprüfte
    /// Blöcke ([onChunk]), entschlüsselt wird immer mit AEAD-Tag: Ungeprüftes bekommt der Player nie. [read] kennzeichnet die Anfrage
    /// bis [endRead].
    func block(_ fileId: String, _ index: Int, read: UUID) async throws -> Data {
        try Task.checkCancellation()
        setPlayhead(fileId, index, read)
        while true {
            // Ohne die Anmeldung von oben: inzwischen gelöscht ([delete]) bzw. vom Gerät genommen ([forget]).
            guard let a = active[fileId], a.reads.contains(where: { $0.id == read }) else { throw FileStreamError.gone }
            if a.have[index] {
                guard let plain = readPlain(a, index) else { throw FileStreamError.unreadable }
                return plain
            }
            if a.damaged { throw FileStreamError.unreadable }
            await arrival(fileId, index)
            try Task.checkCancellation()
        }
    }

    /// Der Player braucht diese Stelle: Blöcke ab hier haben Vorrang. Lädt die Datei noch nicht (nie angefordert, angehalten), fängt sie
    /// damit an – auch im Mobilfunk: Abspielen ist der Tipp.
    private func setPlayhead(_ fileId: String, _ index: Int, _ read: UUID) {
        guard let a = load(fileId), index >= 0, index < a.meta.chunkCount else { return }
        a.reads.removeAll { $0.id == read }
        a.reads.append((read, index))
        a.playhead = index
        guard !a.complete, !a.damaged else { return }
        if a.meta.wanted {
            wake()
        } else {
            startDownload(fileId)
            if let started { Task { await started() } }
        }
    }

    func endRead(_ fileId: String, _ read: UUID) {
        active[fileId]?.reads.removeAll { $0.id == read }
    }

    func clearPlayhead(_ fileId: String) {
        active[fileId]?.playhead = -1
    }

    /// Wartet auf den nächsten Block von [fileId] (bzw. darauf, dass sich an der Datei sonst etwas ändert).
    private func arrival(_ fileId: String, _ index: Int) async {
        let token = UUID()
        await withTaskCancellationHandler {
            await withCheckedContinuation { c in
                // Schon da, weg oder abgebrochen: gar nicht erst warten – danach weckt niemand mehr.
                guard !Task.isCancelled, let a = active[fileId], !a.have[index], !a.damaged else { return c.resume() }
                waiting[fileId, default: [:]][token] = c
            }
        } onCancel: {
            Task { await self.stopWaiting(fileId, token) }
        }
    }

    private func stopWaiting(_ fileId: String, _ token: UUID) {
        waiting[fileId]?.removeValue(forKey: token)?.resume()
    }

    private func wakeReaders(_ fileId: String) {
        for c in (waiting.removeValue(forKey: fileId) ?? [:]).values { c.resume() }
    }

    func chatsWithWantedFiles() -> Set<String> {
        Set(store.wantedIncompleteFiles().compactMap { store.file($0)?.chat })
    }

    // ---------------------------------------------------------------- Verbindungen

    func peersChanged(_ keys: Set<String>) {
        let added = keys.subtracting(linked)
        let gone = linked.subtracting(keys)
        linked = keys
        for peer in gone {
            peerHave[peer] = nil
            interested[peer] = nil
            for id in inflight.keys { inflight[id] = inflight[id]?.filter { $0.value.peer != peer } }
        }
        let wanted = store.wantedIncompleteFiles()
        if !wanted.isEmpty && !added.isEmpty {
            query(wanted, to: Array(added))
            wake()
        }
    }

    /// Neue Verbindung zu einem schon verbundenen Gerät (Doppelverbindung aufgelöst, anderer Weg): Was über die abgelöste noch
    /// unterwegs war – etwa die Antwort auf FILE_QUERY –, ging mit ihr verloren. Noch einmal fragen (onFilePeerUp der App); ganz
    /// neu verbundene Geräte fragt schon [peersChanged].
    func linkUp(_ peer: String) {
        guard linked.contains(peer) else { return }
        let wanted = store.wantedIncompleteFiles()
        guard !wanted.isEmpty else { return }
        query(wanted, to: [peer])
        wake()
    }

    func frame(from peer: String, type: UInt8, body: Data) async {
        switch type {
        case FrameType.fileQuery: await onQuery(peer, body)
        case FrameType.fileHave: onHave(peer, body)
        case FrameType.fileRequest: await onRequest(peer, body)
        case FrameType.fileChunk: await onChunk(peer, body)
        default: break
        }
    }

    private func onQuery(_ peer: String, _ body: Data) async {
        guard let ids = FileFrames.unpackQuery(body) else { return }
        // Auch Dateien, die hier noch fehlen (die Nachricht kann später kommen) – aber nicht beliebig viele.
        if (interested[peer]?.count ?? 0) < FileTransfers.maxInterested { interested[peer, default: []].formUnion(ids) }
        let entries = ids.compactMap { id in load(id).flatMap { $0.haveCount > 0 ? $0 : nil } }
        if !entries.isEmpty { await sendFrame(peer, FrameType.fileHave, packHave(entries)) }
    }

    private func onHave(_ peer: String, _ body: Data) {
        guard let entries = FileFrames.unpackHave(body) else { return }
        var map = peerHave[peer] ?? [:]
        for e in entries {
            if e.complete, let a = active[e.fileId] {
                map[e.fileId] = ChunkBits.full(a.meta.chunkCount)
            } else if e.bits.isEmpty {
                // Leerer Eintrag: Gegenseite hat die Datei (nicht mehr) – nicht weiter dort anfragen.
                map[e.fileId] = nil
            } else if map.count >= FileTransfers.maxQuery, map[e.fileId] == nil, load(e.fileId) == nil {
                // Nie gefragt: höchstens ein paar merken – die Bitfelder sind bis zu 64 KB groß.
                continue
            } else {
                map[e.fileId] = ChunkBits(packed: e.bits)
            }
        }
        peerHave[peer] = map
        if !entries.isEmpty { wake() }
    }

    private func onRequest(_ peer: String, _ body: Data) async {
        guard let (idBytes, indices) = FileFrames.unpackRequest(body) else { return }
        let id = idBytes.hex
        guard let a = load(id) else {
            // Datei unbekannt oder gelöscht: leere Antwort, damit die Gegenseite woanders fragt.
            await sendFrame(peer, FrameType.fileHave, FileFrames.packHave([(idBytes, false, Data())]))
            return
        }
        for index in indices where index >= 0 && index < a.meta.chunkCount && a.have[index] {
            guard let enc = readEncrypted(a, index) else { continue }
            await sendFrame(peer, FrameType.fileChunk, FileFrames.packChunk(idBytes, index: index, enc))
        }
    }

    private func onChunk(_ peer: String, _ body: Data) async {
        guard let (idBytes, index, enc) = FileFrames.unpackChunk(body) else { return }
        let id = idBytes.hex
        guard let a = load(id) else { return }
        inflight[id]?[index] = nil
        guard index >= 0, index < a.meta.chunkCount, !a.have[index], enc.count == a.plainLength(index) + FileCrypto.tagSize else { return }
        guard chunkValid(a, index, enc) else {
            log.warning("Falscher Block \(index) von \(String(peer.prefix(8)), privacy: .public)")
            return
        }
        guard !deleted.contains(id), writeEncrypted(a, index, enc) else { return }
        a.have.set(index)
        a.haveCount += 1
        a.dirty = true
        wakeReaders(id)
        var meter = meters[id] ?? (0, Date(), 0)
        meter.bytes += enc.count
        meters[id] = meter
        if a.complete {
            log.info("Datei \(a.meta.name, privacy: .private) vollständig")
            // Entschlüsseln dauert bei großen Dateien – nicht den Empfang dieser Verbindung aufhalten.
            Task { await self.finish(a) }
        } else if a.haveCount % FileTransfers.announceEvery == 0 {
            await announce(a)
        }
        wake()
    }

    /// Block prüfen: mit der Prüfsumme aus dem Manifest – oder, bei Angeboten der eigenen Bridge ohne Prüfsummen, indem er sich mit
    /// dem Schlüssel entschlüsseln lässt (ChaCha20-Poly1305: der Tag scheitert bei jeder Änderung).
    private func chunkValid(_ a: Active, _ index: Int, _ enc: Data) -> Bool {
        if a.meta.hashes.isEmpty {
            return (try? FileCrypto.open(key: a.meta.key, fileId: a.fileIdBytes, index: index, sealed: enc)) != nil
        }
        let expected = a.meta.hashes.subdata(in: a.meta.hashes.startIndex + index * 32 ..< a.meta.hashes.startIndex + index * 32 + 32)
        return Crypto.sha256(enc) == expected
    }

    /// Datei ohne Prüfsummen ist ganz da: sie aus den gespeicherten Blöcken nachrechnen (Weiterleiten, erneut Senden).
    private func fillHashes(_ a: Active) {
        var hashes = Data(capacity: a.meta.chunkCount * 32)
        for i in 0..<a.meta.chunkCount {
            guard let enc = readEncrypted(a, i) else { return }
            hashes.append(Crypto.sha256(enc))
        }
        a.meta.hashes = hashes
        store.setFileHashes(a.meta.fileId, hashes)
    }

    /// Alle Blöcke da: entschlüsseln (außerhalb des Actors), Stand schreiben, Interessierten melden.
    private func finish(_ a: Active) async {
        if a.meta.hashes.isEmpty { fillHashes(a) }
        let meta = a.meta
        let part = partURL(meta.fileId)
        let target = plainURL(fileId: meta.fileId, name: meta.name)
        let ok = await Task.detached { FileTransfers.decrypt(meta, from: part, to: target) }.value
        guard ok else {
            // Beschädigt: von vorn – aber erst, wenn man wieder auf Laden tippt. Von selbst lüde eine kaputte Datei endlos.
            a.have = ChunkBits(count: meta.chunkCount)
            a.haveCount = 0
            a.meta.wanted = false
            a.damaged = true
            store.setFileWanted(meta.fileId, false)
            a.dirty = true
            try? FileManager.default.removeItem(at: part)
            flush(force: true)
            wakeReaders(meta.fileId)
            return
        }
        try? FileManager.default.removeItem(at: part)
        a.meta.complete = true
        a.dirty = true
        flush(force: true)
        meters[meta.fileId] = nil
        await announce(a)
        await completed?(meta.fileId)
        await changed?(meta.chat)
    }

    private nonisolated static func decrypt(_ meta: Store.FileRow, from part: URL, to target: URL) -> Bool {
        guard let fileId = Data(hex: meta.fileId), let input = try? FileHandle(forReadingFrom: part) else { return false }
        defer { try? input.close() }
        do {
            try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
            FileManager.default.createFile(atPath: target.path, contents: nil)
            let output = try FileHandle(forWritingTo: target)
            defer { try? output.close() }
            let stride = UInt64(meta.chunkSize + FileCrypto.tagSize)
            for i in 0..<meta.chunkCount {
                try autoreleasepool {
                    try input.seek(toOffset: UInt64(i) * stride)
                    let enc = try input.read(upToCount: FileCrypto.plainLength(index: i, size: meta.size, chunkSize: meta.chunkSize) + FileCrypto.tagSize) ?? Data()
                    try output.write(contentsOf: try FileCrypto.open(key: meta.key, fileId: fileId, index: i, sealed: enc))
                }
            }
            return true
        } catch {
            try? FileManager.default.removeItem(at: target)
            return false
        }
    }

    // ---------------------------------------------------------------- Blöcke lesen und schreiben

    private func readEncrypted(_ a: Active, _ index: Int) -> Data? {
        if a.meta.complete || a.meta.own {
            // Aus dem Klartext neu versiegeln.
            guard let plain = readPlain(a, index) else { return nil }
            return try? FileCrypto.seal(key: a.meta.key, fileId: a.fileIdBytes, index: index, plain: plain)
        }
        guard let input = try? FileHandle(forReadingFrom: partURL(a.meta.fileId)) else { return nil }
        defer { try? input.close() }
        let length = a.plainLength(index) + FileCrypto.tagSize
        guard (try? input.seek(toOffset: UInt64(index) * UInt64(a.stride))) != nil, let enc = try? input.read(upToCount: length), enc.count == length else { return nil }
        return enc
    }

    /// Block entschlüsselt: aus der fertigen Datei bzw. aus den schon geladenen Blöcken.
    private func readPlain(_ a: Active, _ index: Int) -> Data? {
        if a.meta.complete || a.meta.own {
            guard let input = try? FileHandle(forReadingFrom: plainURL(fileId: a.meta.fileId, name: a.meta.name)) else { return nil }
            defer { try? input.close() }
            guard (try? input.seek(toOffset: UInt64(index) * UInt64(a.meta.chunkSize))) != nil,
                  let plain = try? input.read(upToCount: a.plainLength(index)), plain.count == a.plainLength(index) else { return nil }
            return plain
        }
        guard let enc = readEncrypted(a, index) else { return nil }
        return try? FileCrypto.open(key: a.meta.key, fileId: a.fileIdBytes, index: index, sealed: enc)
    }

    private func writeEncrypted(_ a: Active, _ index: Int, _ enc: Data) -> Bool {
        let url = partURL(a.meta.fileId)
        if !FileManager.default.fileExists(atPath: url.path) { FileManager.default.createFile(atPath: url.path, contents: nil) }
        guard let output = try? FileHandle(forWritingTo: url) else { return false }
        defer { try? output.close() }
        do {
            try output.seek(toOffset: UInt64(index) * UInt64(a.stride))
            try output.write(contentsOf: enc)
            return true
        } catch {
            return false
        }
    }

    // ---------------------------------------------------------------- Planung

    private func load(_ fileId: String) -> Active? {
        if let a = active[fileId] { return a }
        guard !deleted.contains(fileId), let row = store.file(fileId) else { return nil }
        let a = Active(row)
        active[fileId] = a
        return a
    }

    private func wake() {
        guard loop == nil else { return }
        loop = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, await self.step() else { break }
                try? await Task.sleep(nanoseconds: FileTransfers.tick)
            }
            await self?.loopEnded()
        }
    }

    private func loopEnded() { loop = nil }

    /// Ein Takt: Fortschritt messen, anfordern, ab und zu nachfragen und den Stand schreiben. false = nichts mehr zu tun.
    private func step() async -> Bool {
        let now = Date()
        for (id, m) in meters where now.timeIntervalSince(m.since) >= 1 {
            meters[id] = (0, now, Int(Double(m.bytes) / now.timeIntervalSince(m.since)))
            if let chat = active[id]?.meta.chat { await changed?(chat) }
        }
        let busy = active.values.filter { $0.meta.wanted && !$0.complete }
        if now.timeIntervalSince(lastQuery) >= FileTransfers.requery && !busy.isEmpty {
            lastQuery = now
            query(busy.map(\.meta.fileId), to: Array(linked))
            noteQueried(busy.map(\.meta.fileId))
        }
        await schedule(now)
        flush(force: false)
        return !busy.isEmpty
    }

    /// Fehlende Blöcke bei Geräten anfordern, die sie haben (WLAN vor Mesh-Node; je Gerät höchstens 8 unterwegs).
    private func schedule(_ now: Date) async {
        for a in active.values where a.meta.wanted && !a.complete {
            let id = a.meta.fileId
            var pending = (inflight[id] ?? [:]).filter { now.timeIntervalSince($0.value.at) <= FileTransfers.requestTimeout }
            var sources = [(peer: String, bits: ChunkBits, medium: Int)]()
            for (peer, files) in peerHave {
                guard let bits = files[id] else { continue }
                sources.append((peer, bits, await engine.transport(to: peer)?.medium ?? -1))
            }
            for (peer, bits, _) in sources.sorted(by: { $0.medium > $1.medium }) {
                let slots = FileTransfers.inflightPerPeer - pending.values.filter { $0.peer == peer }.count
                guard slots > 0 else { continue }
                let picks = FileTransfers.picks(have: a.have, offered: bits, count: a.meta.chunkCount, heads: a.heads, slots: slots) { pending[$0] != nil }
                guard !picks.isEmpty else { continue }
                for p in picks { pending[p] = Pending(peer: peer, at: now) }
                if !(await sendFrame(peer, FrameType.fileRequest, FileFrames.packRequest(a.fileIdBytes, picks))) {
                    for p in picks { pending[p] = nil }
                }
            }
            inflight[id] = pending
        }
    }

    /// Welche Blöcke ein Gerät als Nächstes liefern soll (schedule der App): ab der Abspielstelle bis zum Ende, dann von vorn; ohne
    /// Player ab dem ersten fehlenden. Die App hat eine Abspielstelle – AVPlayer liest mitunter an mehreren zugleich (Ton und Bild weit
    /// auseinander, Inhaltsverzeichnis am Ende): Dann kommt erst je Stelle in [heads] der eine Block, auf den sie wartet.
    static func picks(have: ChunkBits, offered: ChunkBits, count: Int, heads: [Int], slots: Int, pending: (Int) -> Bool) -> [Int] {
        var out = [Int]()
        func take(_ i: Int) {
            guard out.count < slots, i >= 0, i < count, !have[i], offered[i], !pending(i), !out.contains(i) else { return }
            out.append(i)
        }
        for h in heads { take(h) }
        let start = min(heads.first ?? have.nextClear(0), count)
        for i in start..<count where out.count < slots { take(i) }
        for i in 0..<start where out.count < slots { take(i) }
        return out
    }

    private func flush(force: Bool) {
        let now = Date()
        for a in active.values where a.dirty && (force || a.complete || now.timeIntervalSince(a.flushedAt) >= 3) {
            a.dirty = false
            a.flushedAt = now
            store.updateFileHave(a.meta.fileId, have: a.complete ? Data() : a.have.packed, count: a.haveCount, complete: a.meta.complete)
        }
    }

    private func announce(_ a: Active) async {
        let packed = packHave([a])
        for (peer, ids) in interested where ids.contains(a.meta.fileId) { await sendFrame(peer, FrameType.fileHave, packed) }
    }

    private func query(_ ids: [String], to peers: [String]) {
        guard !ids.isEmpty, !peers.isEmpty else { return }
        // Je Frame nimmt die Gegenseite höchstens [maxQuery] – der Rest bekäme sonst nie eine Quelle.
        let bodies = ids.chunks(of: FileTransfers.maxQuery).map { FileFrames.packQuery($0.compactMap { Data(hex: $0) }) }
        let engine = engine
        Task { for p in peers { for body in bodies { _ = await engine.sendFrame(to: p, FrameType.fileQuery, body) } } }
    }

    private func packHave(_ entries: [Active]) -> Data {
        FileFrames.packHave(entries.map { ($0.fileIdBytes, $0.complete, $0.complete ? Data() : $0.have.packed) })
    }

    @discardableResult
    private func sendFrame(_ peer: String, _ type: UInt8, _ body: Data) async -> Bool {
        await engine.sendFrame(to: peer, type, body)
    }
}

/// Stand einer Datei für die Oberfläche.
public struct FileProgress: Sendable, Equatable {
    public var have: Int
    public var count: Int
    public var size: Int64
    public var complete: Bool
    public var wanted: Bool
    public var own: Bool
    public var bytesPerSecond: Int
    public var sources: Int

    public var fraction: Double { count == 0 ? 0 : Double(have) / Double(count) }
}

/// Kodierung der Datei-Frames (FileTransfers.kt: packHave, query, schedule, onRequest).
enum FileFrames {
    static func packQuery(_ ids: [Data]) -> Data {
        let list = ids.prefix(FileTransfers.maxQuery)
        var out = u16(list.count)
        for id in list { out.append(id) }
        return out
    }

    static func unpackQuery(_ body: Data) -> [String]? {
        var r = Reader(body)
        guard let count = r.u16() else { return nil }
        var ids = [String]()
        for _ in 0..<min(count, FileTransfers.maxQuery) {
            guard let id = r.bytes(16) else { return nil }
            ids.append(id.hex)
        }
        return ids
    }

    static func packHave(_ entries: [(id: Data, complete: Bool, bits: Data)]) -> Data {
        var out = u16(entries.count)
        for e in entries {
            out.append(e.id)
            out.append(e.complete ? 1 : 0)
            let bits = e.complete ? Data() : e.bits
            out.append(u16(bits.count))
            out.append(bits)
        }
        return out
    }

    static func unpackHave(_ body: Data) -> [(fileId: String, complete: Bool, bits: Data)]? {
        var r = Reader(body)
        guard let count = r.u16() else { return nil }
        var out = [(fileId: String, complete: Bool, bits: Data)]()
        for _ in 0..<min(count, FileTransfers.maxQuery) {
            guard let id = r.bytes(16), let flags = r.u8(), let len = r.u16(), let bits = r.bytes(len) else { return nil }
            out.append((id.hex, flags & 1 == 1, bits))
        }
        return out
    }

    static func packRequest(_ id: Data, _ indices: [Int]) -> Data {
        var out = id
        let list = indices.prefix(FileTransfers.maxRequest)
        out.append(u16(list.count))
        for i in list { out.append(u32(i)) }
        return out
    }

    static func unpackRequest(_ body: Data) -> (Data, [Int])? {
        var r = Reader(body)
        guard let id = r.bytes(16), let count = r.u16() else { return nil }
        var indices = [Int]()
        for _ in 0..<min(count, FileTransfers.maxRequest) {
            guard let i = r.u32() else { return nil }
            if !indices.contains(i) { indices.append(i) }
        }
        return (id, indices)
    }

    static func packChunk(_ id: Data, index: Int, _ enc: Data) -> Data {
        var out = id
        out.append(u32(index))
        out.append(enc)
        return out
    }

    static func unpackChunk(_ body: Data) -> (Data, Int, Data)? {
        guard body.count >= 20 + FileCrypto.tagSize else { return nil }
        var r = Reader(body)
        guard let id = r.bytes(16), let index = r.u32() else { return nil }
        return (id, index, Data(body.suffix(from: body.startIndex + 20)))
    }

    private static func u16(_ v: Int) -> Data { Data([UInt8((v >> 8) & 0xff), UInt8(v & 0xff)]) }
    private static func u32(_ v: Int) -> Data { Data((0..<4).map { UInt8((v >> (24 - 8 * $0)) & 0xff) }) }

    private struct Reader {
        let data: Data
        var pos: Int

        init(_ data: Data) {
            self.data = data
            pos = data.startIndex
        }

        mutating func u8() -> Int? {
            guard pos < data.endIndex else { return nil }
            defer { pos += 1 }
            return Int(data[pos])
        }

        mutating func u16() -> Int? {
            guard let a = u8(), let b = u8() else { return nil }
            return a << 8 | b
        }

        mutating func u32() -> Int? {
            guard let a = u16(), let b = u16() else { return nil }
            // Kotlin liest Int (mit Vorzeichen): Werte ab 2³¹ sind negativ und damit ungültig.
            let v = a << 16 | b
            return v >= 0x8000_0000 ? v - 0x1_0000_0000 : v
        }

        mutating func bytes(_ n: Int) -> Data? {
            guard data.endIndex - pos >= n else { return nil }
            defer { pos += n }
            return Data(data[pos..<(pos + n)])
        }
    }
}
