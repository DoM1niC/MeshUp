import Foundation

/// Stand des Nachladens am anfragenden Gerät (MediaFetch.State der App).
public enum MediaFetchState: Sendable, Equatable {
    case requesting
    case receiving(received: Int64, total: Int64)
    case applying
    /// [applied] Nachrichten haben ihr Foto bzw. ihre Sprachnachricht bekommen (0 = das Gerät hatte nichts davon).
    case done(applied: Int)
    case failed(reason: Int, fromPeer: Bool)
}

/// Ablage und Übernahme am anfragenden Gerät (MediaFetch.Hooks der App).
protocol MediaFetchHooks: AnyObject, Sendable {
    /// Senke für die Datei aus [offer].
    func openSink(_ offer: PairOffer) throws -> PairSink
    /// Empfangene Datei entschlüsseln und die Dateien übernehmen; liefert, wie viele Nachrichten sie bekamen.
    func apply() async throws -> Int
    /// Ende der Runde (fertig oder nicht): Reste wegräumen.
    func discard()
    func progress(received: Int64, total: Int64)
}

/// Zweitgerät: Fotos und Sprachnachrichten in voller Größe von einem eigenen Gerät nachladen, das sie hat – in der Regel dem
/// Hauptgerät (MediaFetch der App, Mehrgeräte Phase 5a, Teil 4). Gedacht nach einer Kopplung mit „Texte und Vorschaubildern“: Nur
/// über eine direkte Verbindung (WLAN, Bluetooth), je Runde höchstens [PairProtocol.fetchMax] Nachrichten, mit derselben
/// Übertragung und Blockprüfung wie beim Koppeln (FETCH → OFFER → ACCEPT → Daten → DONE). Eine abgebrochene Runde wird beim
/// nächsten Mal neu geholt; was schon übernommen ist, bleibt.
final class MediaFetch: PairingSession, @unchecked Sendable {
    let peer: String
    private let link: PairLink
    private let ids: [String]
    private let hooks: MediaFetchHooks
    private let lock = NSLock()
    private var current: MediaFetchState = .requesting

    init(peer: String, link: PairLink, ids: [String], hooks: MediaFetchHooks, timeouts: PairTimeouts = PairTimeouts()) {
        self.peer = peer
        self.link = link
        self.ids = ids
        self.hooks = hooks
        super.init(timeouts: timeouts)
    }

    var state: MediaFetchState { lock.withLock { current } }

    private func set(_ s: MediaFetchState) { lock.withLock { current = s } }

    /// Nur vom gefragten Gerät.
    override func expects(_ event: PairEvent) -> Bool { event.peer == peer }

    func run() async -> MediaFetchState {
        var sink: PairSink?
        let result: MediaFetchState
        do {
            // Fotos in voller Größe nie über den Mesh-Node (Entscheidung 8).
            guard await link.isDirect() else { throw PairFailure(PairProtocol.Reason.relayOnly) }
            var fetch = PairMessage(PairProtocol.Kind.fetch)
            fetch.ids = Array(ids.prefix(PairProtocol.fetchMax))
            try await send(link, fetch)
            let answer = try await awaitAny(peer, [PairProtocol.Kind.offer, PairProtocol.Kind.done], timeouts.confirm)
            if answer.t == PairProtocol.Kind.done {
                result = .done(applied: 0)
            } else {
                guard let offer = PairOffer.of(answer) else { throw PairFailure(PairProtocol.Reason.failed) }
                let opened: PairSink
                do { opened = try hooks.openSink(offer) } catch { throw PairFailure(PairProtocol.Reason.failed) }
                sink = opened
                try await send(link, PairMessage(PairProtocol.Kind.accept, size: opened.start))
                try await receiveFile(peer, link, opened, offer, start: opened.start) { received, total in
                    self.set(.receiving(received: received, total: total))
                    self.hooks.progress(received: received, total: total)
                }
                opened.close()
                sink = nil
                set(.applying)
                let applied: Int
                do { applied = try await hooks.apply() } catch { throw PairFailure(PairProtocol.Reason.failed) }
                _ = await link.send(PairMessage(PairProtocol.Kind.done))
                result = .done(applied: applied)
            }
        } catch let f as PairFailure {
            if !f.fromPeer { _ = await link.send(PairMessage.cancel(f.reason)) }
            result = .failed(reason: f.reason, fromPeer: f.fromPeer)
        } catch {
            _ = await link.send(PairMessage.cancel(PairProtocol.Reason.failed))
            result = .failed(reason: PairProtocol.Reason.failed, fromPeer: false)
        }
        sink?.close()
        hooks.discard()
        set(result)
        return result
    }
}

/// Stand am liefernden Gerät (MediaServe.State der App).
public enum MediaServeState: Sendable, Equatable {
    case preparing
    case sending(sent: Int64, total: Int64)
    case done(size: Int64)
    case failed(reason: Int, fromPeer: Bool)
}

/// Datei bauen und freigeben am liefernden Gerät (MediaServe.Hooks der App).
protocol MediaServeHooks: AnyObject, Sendable {
    /// Datei mit den Fotos und Sprachnachrichten zu [ids] bauen; nil = nichts davon da.
    func prepare(_ ids: [String]) async throws -> PairArchive?
    func release(_ archive: PairArchive)
}

/// Gegenstück zu [MediaFetch] auf dem Gerät mit den Dateien (MediaServe der App): beantwortet [request] (FETCH) eines eigenen
/// Geräts mit einer Datei der Fotos und Sprachnachrichten in voller Größe, verschlüsselt an dessen Geräteschlüssel – oder gleich mit
/// DONE, wenn nichts davon da ist. Ob das Gerät dazugehört, prüft der Aufrufer (eigene Geräteliste, direkte Verbindung).
final class MediaServe: PairingSession, @unchecked Sendable {
    let peer: String
    private let link: PairLink
    private let request: PairMessage
    private let hooks: MediaServeHooks
    private let lock = NSLock()
    private var current: MediaServeState = .preparing

    init(peer: String, link: PairLink, request: PairMessage, hooks: MediaServeHooks, timeouts: PairTimeouts = PairTimeouts()) {
        self.peer = peer
        self.link = link
        self.request = request
        self.hooks = hooks
        super.init(timeouts: timeouts)
    }

    var state: MediaServeState { lock.withLock { current } }

    private func set(_ s: MediaServeState) { lock.withLock { current = s } }

    override func expects(_ event: PairEvent) -> Bool { event.peer == peer }

    /// Die angefragten IDs: ohne Doppelte, höchstens [PairProtocol.fetchMax].
    static func requested(_ request: PairMessage) -> [String] {
        var seen = Set<String>()
        return Array((request.ids ?? []).filter { seen.insert($0).inserted }.prefix(PairProtocol.fetchMax))
    }

    func run() async -> MediaServeState {
        var archive: PairArchive?
        let result: MediaServeState
        do {
            guard await link.isDirect() else { throw PairFailure(PairProtocol.Reason.relayOnly) }
            let ids = MediaServe.requested(request)
            var file: PairArchive?
            if !ids.isEmpty {
                do { file = try await hooks.prepare(ids) } catch { throw PairFailure(PairProtocol.Reason.failed) }
            }
            if let file {
                archive = file
                try await send(link, PairMessage(PairProtocol.Kind.offer, size: file.size, sid: file.snapshot, at: file.createdAt,
                                                 block: file.blocks.blockSize, hashes: file.blocks.hashes, media: PairContent.full.wire))
                let accept = try await self.await(peer, PairProtocol.Kind.accept, timeouts.confirm)
                try await sendFile(link, peer, file, start: min(max(0, accept.size), file.size), directOnly: true) { sent, total, _ in
                    self.set(.sending(sent: sent, total: total))
                }
                _ = try await self.await(peer, PairProtocol.Kind.done, timeouts.stage)
                result = .done(size: file.size)
            } else {
                try await send(link, PairMessage(PairProtocol.Kind.done))
                result = .done(size: 0)
            }
        } catch let f as PairFailure {
            if !f.fromPeer { _ = await link.send(PairMessage.cancel(f.reason)) }
            result = .failed(reason: f.reason, fromPeer: f.fromPeer)
        } catch {
            _ = await link.send(PairMessage.cancel(PairProtocol.Reason.failed))
            result = .failed(reason: PairProtocol.Reason.failed, fromPeer: false)
        }
        if let archive { hooks.release(archive) }
        set(result)
        return result
    }
}
