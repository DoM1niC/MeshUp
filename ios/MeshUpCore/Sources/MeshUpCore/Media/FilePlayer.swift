import AVFoundation
import Foundation
import Observation

/// Spielt ein Video bzw. Musik ab – fertig von der Platte oder als [FileStream], während die Datei noch lädt (VideoPlayerScreen und
/// MusicPlayer der App). Fehlt etwas, wartet die Wiedergabe ([buffering]) und läuft von selbst weiter. AVPlayer selbst gibt beim
/// Öffnen nach 10 bis 17 Sekunden ohne Daten auf (NSURLErrorTimedOut, je nach Format auch „nicht lesbar“); dann wird neu geöffnet,
/// sobald die fehlende Stelle da ist – so darf der Absender auch erst später wiederkommen, wie in der App. Am Ende [close] aufrufen.
@MainActor
@Observable
public final class FilePlayer {
    public enum Problem: Equatable, Sendable {
        /// Datei inzwischen gelöscht.
        case gone
        /// Geladen, aber nicht zu entschlüsseln.
        case unreadable
        /// Format kann das Gerät nicht abspielen.
        case unsupported
        case failed(String)
    }

    @ObservationIgnored public let player = AVPlayer()
    public private(set) var problem: Problem? { didSet { if problem != oldValue { changed?() } } }
    /// Soll laufen – auch während sie auf Daten wartet.
    public private(set) var playing = false { didSet { if playing != oldValue { changed?() } } }
    /// Wartet auf Daten.
    public private(set) var buffering = false { didSet { if buffering != oldValue { changed?() } } }
    /// Stelle und Länge in Sekunden (Länge 0 = noch unbekannt).
    public private(set) var position = 0.0
    public private(set) var duration = 0.0 { didSet { if duration != oldValue { changed?() } } }
    /// Bis zum Ende gespielt.
    @ObservationIgnored public var ended: (() -> Void)?
    /// Beginnt, hält an, wartet, kennt die Länge oder scheitert.
    @ObservationIgnored public var changed: (() -> Void)?

    @ObservationIgnored private let stream: FileStream?
    @ObservationIgnored private let url: URL?
    @ObservationIgnored private var source: FileStreamAsset?
    @ObservationIgnored private var observations = [NSKeyValueObservation]()
    @ObservationIgnored private var tokens = [NSObjectProtocol]()
    @ObservationIgnored private var clock: Any?
    @ObservationIgnored private var retry: Task<Void, Never>?
    /// Neu geöffnet, ohne dass eine Stelle fehlte – dann ist nicht das Warten schuld.
    @ObservationIgnored private var blindRetries = 0
    @ObservationIgnored private var resumeAt = CMTime.zero
    @ObservationIgnored private var atEnd = false
    /// Nummer des letzten Spulens und ob es noch nicht angekommen ist (AVPlayer meldet dabei nicht, dass er wartet).
    @ObservationIgnored private var seekId = 0
    @ObservationIgnored private var seeking = false
    @ObservationIgnored private var closed = false

    public convenience init(stream: FileStream, interval: Double = 0.25) { self.init(stream: stream, url: nil, interval: interval) }
    public convenience init(url: URL, interval: Double = 0.25) { self.init(stream: nil, url: url, interval: interval) }

    /// [interval]: Sekunden zwischen zwei Meldungen von [position].
    private init(stream: FileStream?, url: URL?, interval: Double) {
        self.stream = stream
        self.url = url
        clock = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: interval, preferredTimescale: 600), queue: .main) { [weak self] time in
            MainActor.assumeIsolated { self?.tick(time) }
        }
        observations.append(player.observe(\.timeControlStatus) { [weak self] _, _ in Task { @MainActor in self?.update() } })
        open()
    }

    public var rate: Float {
        get { player.defaultRate }
        set {
            player.defaultRate = newValue
            if playing { player.rate = newValue }
        }
    }

    public func play() {
        guard !closed, problem == nil else { return }
        if atEnd { seek(to: 0) }
        playing = true
        player.play()
        update()
    }

    public func pause() {
        player.pause()
        playing = false
        update()
    }

    public func seek(to seconds: Double) {
        atEnd = false
        let time = CMTime(seconds: max(0, seconds), preferredTimescale: 600)
        resumeAt = time
        position = max(0, seconds)
        jump(to: time)
        update()
    }

    private func jump(to time: CMTime) {
        seekId += 1
        seeking = true
        let id = seekId
        player.seek(to: time) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.seekId == id else { return }
                self.seeking = false
                self.update()
            }
        }
    }

    /// Player zu: anhalten, offene Anfragen beenden; der Download läuft weiter.
    public func close() {
        guard !closed else { return }
        closed = true
        retry?.cancel()
        retry = nil
        player.pause()
        playing = false
        buffering = false
        if let clock { player.removeTimeObserver(clock) }
        clock = nil
        observations = []
        forgetItem()
        player.replaceCurrentItem(with: nil)
        source?.close()
        source = nil
    }

    // ---------------------------------------------------------------- Intern

    private func open() {
        let item: AVPlayerItem
        if let stream {
            let source = FileStreamAsset(stream)
            self.source = source
            item = AVPlayerItem(asset: source.asset)
        } else if let url {
            item = AVPlayerItem(url: url)
        } else {
            return
        }
        forgetItem()
        observations.append(item.observe(\.status) { [weak self] _, _ in Task { @MainActor in self?.update() } })
        let center = NotificationCenter.default
        tokens.append(center.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: item, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.reachedEnd() }
        })
        tokens.append(center.addObserver(forName: AVPlayerItem.failedToPlayToEndTimeNotification, object: item, queue: .main) { [weak self] note in
            let error = note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? NSError
            MainActor.assumeIsolated { self?.failed(error) }
        })
        player.replaceCurrentItem(with: item)
        seeking = false
        if resumeAt > .zero { jump(to: resumeAt) }
    }

    private func forgetItem() {
        // Die erste Beobachtung gilt dem Player selbst.
        if observations.count > 1 { observations.removeSubrange(1...) }
        for t in tokens { NotificationCenter.default.removeObserver(t) }
        tokens = []
    }

    private func update() {
        guard !closed, let item = player.currentItem else { return }
        if item.status == .failed { failed(item.error as NSError?) }
        guard problem == nil else {
            playing = false
            buffering = false
            return
        }
        if retry == nil {
            // Auch die Bedienung von AVKit hält an und setzt fort.
            playing = player.timeControlStatus != .paused
            if item.status == .readyToPlay {
                blindRetries = 0
                let length = item.duration.seconds
                if length.isFinite, length > 0 { duration = length }
            }
        }
        buffering = playing && (retry != nil || seeking || player.timeControlStatus == .waitingToPlayAtSpecifiedRate)
    }

    private func tick(_ time: CMTime) {
        guard !closed, retry == nil, !seeking, player.currentItem?.status == .readyToPlay, time.seconds.isFinite else { return }
        position = time.seconds
        resumeAt = time
        update()
    }

    private func reachedEnd() {
        guard !closed else { return }
        atEnd = true
        update()
        ended?()
    }

    private func failed(_ error: NSError?) {
        guard !closed, problem == nil, retry == nil else { return }
        switch source?.error {
        case .gone: problem = .gone
        case .unreadable: problem = .unreadable
        case nil:
            if let source, let missing = source.missing, FilePlayer.outOfData(error) || Date().timeIntervalSince(missing.since) > 5 {
                return reopen(after: missing.offset)
            }
            // Die Stelle kam gerade noch, aber zu spät.
            if source != nil, FilePlayer.outOfData(error), blindRetries < 3 { return reopen(after: nil) }
            problem = FilePlayer.problem(error)
        }
        player.pause()
        playing = false
        buffering = false
    }

    /// Neu öffnen, sobald [offset] da ist – bis dahin hat diese Stelle Vorrang.
    private func reopen(after offset: Int64?) {
        guard let stream else { return }
        if offset == nil { blindRetries += 1 }
        source?.close()
        retry = Task { [weak self] in
            let read = UUID()
            var broken: FileStreamError?
            if let offset {
                do { _ = try await stream.read(at: offset, max: 1, read: read) } catch { broken = error as? FileStreamError }
                await stream.end(read)
            }
            guard !Task.isCancelled, let self, !self.closed else { return }
            self.retry = nil
            if let broken {
                self.problem = broken == .gone ? .gone : .unreadable
            } else {
                let resume = self.playing
                self.open()
                if resume { self.player.play() }
            }
            self.update()
        }
        buffering = playing
    }

    private static func chain(_ error: NSError?) -> [NSError] {
        var out = [NSError]()
        var next = error
        while let e = next, out.count < 5 {
            out.append(e)
            next = e.userInfo[NSUnderlyingErrorKey] as? NSError
        }
        return out
    }

    /// AVPlayer bekam zu lange nichts.
    static func outOfData(_ error: NSError?) -> Bool { chain(error).contains { $0.domain == NSURLErrorDomain } }

    static func problem(_ error: NSError?) -> Problem {
        let formats: Set<AVError.Code> = [.fileFormatNotRecognized, .fileFailedToParse, .decoderNotFound, .decodeFailed, .invalidSourceMedia,
                                          .undecodableMediaData, .formatUnsupported, .noCompatibleAlternatesForExternalDisplay]
        if chain(error).contains(where: { e in e.domain == AVFoundationErrorDomain && formats.contains { $0.rawValue == e.code } }) { return .unsupported }
        return .failed(error?.localizedDescription ?? "?")
    }
}
