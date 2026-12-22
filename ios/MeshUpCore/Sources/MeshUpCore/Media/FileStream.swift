import AVFoundation
import Foundation
import UniformTypeIdentifiers

/// Warum der Player eine Stelle nicht bekommt.
public enum FileStreamError: Error, Equatable, Sendable {
    /// Datei inzwischen gelöscht.
    case gone
    /// Block liegt hier, lässt sich aber nicht entschlüsseln (kaputtes Manifest).
    case unreadable
}

/// Liest eine P2P-Datei für den Player – auch während sie noch lädt (P2PDataSource der App). Fehlt ein Block, wird er vorrangig
/// angefordert, und das Lesen wartet, bis er geprüft hier liegt; so lässt sich ein Video direkt vom anderen Gerät abspielen und
/// beliebig spulen. Klartext gibt es nur im Speicher, je Block: Auf der Platte bleiben die Blöcke bis zum Schluss verschlüsselt.
public final class FileStream: Sendable {
    private let files: FileTransfers
    public let fileId: String
    public let name: String
    public let mime: String
    public let size: Int64
    let chunkSize: Int

    init(files: FileTransfers, row: Store.FileRow) {
        self.files = files
        fileId = row.fileId
        name = row.name
        mime = row.mime
        size = row.size
        chunkSize = row.chunkSize
    }

    /// Bytes ab [offset], höchstens [max] und höchstens bis zum Ende des Blocks. [read] kennzeichnet die Anfrage: Der Player liest
    /// mitunter an mehreren Stellen zugleich. Leer = Ende der Datei.
    func read(at offset: Int64, max: Int64, read: UUID) async throws -> Data {
        guard offset >= 0, offset < size, max > 0 else { return Data() }
        let index = Int(offset / Int64(chunkSize))
        let block = try await files.block(fileId, index, read: read)
        let within = Int(offset - Int64(index) * Int64(chunkSize))
        guard within < block.count else { throw FileStreamError.unreadable }
        return Data(block.dropFirst(within).prefix(Int(min(max, Int64(block.count)))))
    }

    /// Die Anfrage [read] ist zu Ende bzw. abgebrochen.
    func end(_ read: UUID) async { await files.endRead(fileId, read) }

    /// Der Player ist zu: keine Stelle hat mehr Vorrang. Geladen wird weiter, von vorn.
    func close() async { await files.clearPlayhead(fileId) }
}

/// Eine P2P-Datei als AVURLAsset: beantwortet die Anfragen von AVPlayer (AVAssetResourceLoader) aus [FileStream] – beliebige
/// Bereiche, auch mehrere zugleich. AVPlayer liest erst den Anfang, dann das Ende (MP4 mit dem Inhaltsverzeichnis „moov“ hinten,
/// aber auch WAV) und danach ab der Abspielstelle; seinen Vorrat (rund 32 MB) begrenzt er selbst, indem er die Anfrage abbricht.
/// Ist der Player zu, [close] aufrufen – offene Anfragen bricht AVFoundation sonst nicht verlässlich ab.
public final class FileStreamAsset: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    static let scheme = "meshup-file"

    /// AVAssetResourceLoadingRequest ist nicht Sendable; angefasst wird sie nur auf [queue].
    private struct Request: @unchecked Sendable {
        let value: AVAssetResourceLoadingRequest
    }

    public let asset: AVURLAsset
    private let stream: FileStream
    private let queue = DispatchQueue(label: "eu.threedns.meshup.ios.filestream")
    /// Laufende Anfragen, [closed], [failure] und [gap] nur auf [queue].
    private var running = [UUID: (request: Request, task: Task<Void, Never>)]()
    private var closed = false
    private var failure: FileStreamError?
    /// Die Stelle, auf die zuletzt gewartet wurde und die noch fehlt.
    private var gap: Int64?

    public init(_ stream: FileStream) {
        self.stream = stream
        asset = AVURLAsset(url: URL(string: "\(FileStreamAsset.scheme)://\(stream.fileId)") ?? URL(fileURLWithPath: "/"))
        super.init()
        asset.resourceLoader.setDelegate(self, queue: queue)
    }

    deinit { for r in running.values { r.task.cancel() } }

    /// Woran das Lesen scheiterte (gelöscht, nicht lesbar) – AVPlayer meldet dann nur einen allgemeinen Fehler.
    public var error: FileStreamError? { queue.sync { failure } }

    /// Auf diese Stelle der Datei wartete der Player zuletzt vergeblich; nil = alles Verlangte kam.
    var missing: Int64? { queue.sync { gap } }

    /// Player zu: offene Anfragen beenden, Vorrang aufheben.
    public func close() {
        queue.async { [self] in
            guard !closed else { return }
            closed = true
            for r in running.values { r.task.cancel() }
            running = [:]
            Task { [stream] in await stream.close() }
        }
    }

    // ---------------------------------------------------------------- AVAssetResourceLoaderDelegate

    public func resourceLoader(_ resourceLoader: AVAssetResourceLoader,
                               shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest) -> Bool {
        guard !closed else { return false }
        let request = Request(value: loadingRequest)
        let info = loadingRequest.contentInformationRequest != nil
        var range: Range<Int64>?
        if let data = loadingRequest.dataRequest {
            let end = data.requestsAllDataToEndOfResource ? stream.size : min(stream.size, data.requestedOffset + Int64(data.requestedLength))
            range = data.requestedOffset..<max(data.requestedOffset, end)
        }
        let read = UUID()
        let task = Task { [weak self, stream, queue, range] in
            var failed: FileStreamError?
            do {
                try await FileStreamAsset.serve(request, info: info, range: range, from: stream, read: read, on: queue) { [weak self] offset, there in
                    guard let self else { return }
                    if !there { self.gap = offset } else if self.gap == offset { self.gap = nil }
                }
            } catch {
                // Abgebrochen (CancellationError): AVPlayer wartet darauf nicht mehr.
                failed = error as? FileStreamError
            }
            await stream.end(read)
            await FileStreamAsset.on(queue) { [weak self, failed] in
                self?.running[read] = nil
                guard let failed else { return }
                self?.failure = failed
                if !request.value.isCancelled && !request.value.isFinished { request.value.finishLoading(with: failed) }
            }
        }
        running[read] = (request, task)
        return true
    }

    public func resourceLoader(_ resourceLoader: AVAssetResourceLoader, didCancel loadingRequest: AVAssetResourceLoadingRequest) {
        for (read, r) in running where r.request.value === loadingRequest {
            r.task.cancel()
            running[read] = nil
        }
    }

    /// Eine Anfrage beantworten: Art und Länge, dann die Bytes Block für Block, sobald sie da sind. [note] erfährt (auf [queue]),
    /// welche Stelle gebraucht wird und ob sie da ist.
    private static func serve(_ request: Request, info: Bool, range: Range<Int64>?, from stream: FileStream, read: UUID, on queue: DispatchQueue,
                              note: @escaping @Sendable (Int64, Bool) -> Void) async throws {
        func bytes(at offset: Int64, max: Int64) async throws -> Data {
            await on(queue) { note(offset, false) }
            let data = try await stream.read(at: offset, max: max, read: read)
            await on(queue) { note(offset, true) }
            return data
        }
        if info {
            // Den Anfang braucht AVPlayer ohnehin zuerst.
            let head = try await bytes(at: 0, max: 16)
            let type = StreamType.identifier(head: head, mime: stream.mime, name: stream.name)
            await on(queue) {
                guard let i = request.value.contentInformationRequest, !request.value.isCancelled else { return }
                i.contentType = type
                i.contentLength = stream.size
                i.isByteRangeAccessSupported = true
            }
        }
        if let range {
            var at = range.lowerBound
            while at < range.upperBound {
                let data = try await bytes(at: at, max: range.upperBound - at)
                guard !data.isEmpty else { break }
                try Task.checkCancellation()
                let more = await on(queue) {
                    guard !request.value.isCancelled, !request.value.isFinished else { return false }
                    request.value.dataRequest?.respond(with: data)
                    return true
                }
                guard more else { return }
                at += Int64(data.count)
            }
        }
        await on(queue) { if !request.value.isCancelled && !request.value.isFinished { request.value.finishLoading() } }
    }

    private static func on<T: Sendable>(_ queue: DispatchQueue, _ body: @escaping @Sendable () -> T) async -> T {
        await withCheckedContinuation { c in queue.async { c.resume(returning: body()) } }
    }
}

/// Art einer Ton- bzw. Videodatei für AVFoundation (UTI). Die ersten Bytes zählen vor MIME-Typ und Endung – die stimmen bei Musik oft
/// nicht oder fehlen (ExoPlayer in der App erkennt das Format ebenso am Inhalt).
enum StreamType {
    static func identifier(head: Data, mime: String, name: String) -> String {
        if let sniffed = sniff(head) { return sniffed }
        let type = mime.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces).lowercased() } ?? ""
        if let t = UTType(mimeType: type), t.conforms(to: .audiovisualContent) { return t.identifier }
        if let t = UTType(filenameExtension: (name as NSString).pathExtension.lowercased()), t.conforms(to: .audiovisualContent) { return t.identifier }
        return type.hasPrefix("audio/") ? UTType.audio.identifier : UTType.movie.identifier
    }

    static func sniff(_ head: Data) -> String? {
        let b = [UInt8](head.prefix(16))
        func text(_ from: Int, _ s: String) -> Bool { b.count >= from + s.utf8.count && Array(b[from..<(from + s.utf8.count)]) == Array(s.utf8) }
        if text(4, "ftyp") {
            if text(8, "qt  ") { return UTType.quickTimeMovie.identifier }
            if text(8, "M4A") || text(8, "M4B") { return UTType.mpeg4Audio.identifier }
            return UTType.mpeg4Movie.identifier
        }
        if text(0, "RIFF"), text(8, "WAVE") { return UTType.wav.identifier }
        if text(0, "FORM"), text(8, "AIF") { return UTType.aiff.identifier }
        if text(0, "fLaC") { return "org.xiph.flac" }
        if text(0, "caff") { return "com.apple.coreaudio-format" }
        if text(0, "ID3") { return UTType.mp3.identifier }
        // Rahmenanfang ohne Kopf: ADTS-AAC (Schicht 0) bzw. MP3 (Schicht 3).
        if b.count >= 2, b[0] == 0xFF, b[1] & 0xE0 == 0xE0 {
            if b[1] & 0xF6 == 0xF0 { return "public.aac-audio" }
            if b[1] & 0x06 == 0x02 { return UTType.mp3.identifier }
        }
        return nil
    }
}

extension Messenger {
    /// Video bzw. Tondatei einer Nachricht zum Abspielen, während sie noch lädt; das Lesen stößt den Download selbst an. nil = kein
    /// solches Medium. Nie „Einmal ansehen“ (öffnet sich erst ganz geladen, ViewOnceUi der App), nie Sprachnachrichten und
    /// Videonotizen (wie die App nur fertig) – entschieden an der gespeicherten Nachricht, nicht an der übergebenen.
    public func mediaStream(of message: ChatMessage) async -> FileStream? {
        guard let m = store.message(message.id, chat: message.chat), !m.deleted, let media = m.media, media.viewOnce == nil, media.voice == nil,
              let f = media.file, !f.videoNote, f.isVideo || f.isAudio else { return nil }
        return await files.stream(f.fileId)
    }

    /// Videostatus zum Abspielen, während er noch lädt.
    public func storyVideoStream(_ id: String) async -> FileStream? {
        guard let f = store.story(id)?.file else { return nil }
        return await files.stream(f.fileId.hex)
    }

    /// Video eines Feed-Beitrags zum Abspielen, während es noch lädt.
    public func feedVideoStream(_ fileId: String) async -> FileStream? { await files.stream(fileId) }
}
