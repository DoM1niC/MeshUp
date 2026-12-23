import AVFoundation
import MeshUpCore
import Observation
import UIKit

/// Spielt Musik und andere Tondateien (MusicPlayer.kt der App) – einer für die ganze App: läuft weiter, wenn man den Chat verlässt oder das
/// Gerät sperrt, und spielt schon, während die Datei noch lädt. Am Ende steht die Blase wieder am Anfang; das Tempo bleibt.
@MainActor
@Observable
final class MusicPlayer: NowPlayable {
    /// Was gerade spielt bzw. angehalten ist.
    private(set) var message: ChatMessage?
    private(set) var player: FilePlayer?
    private(set) var rate: Float = 1
    /// Dateien, die dieses Gerät nicht abspielen kann – nur im Speicher.
    private(set) var unplayable = Set<String>()
    /// Wird gerade geöffnet.
    private(set) var opening = false
    @ObservationIgnored private var open: Task<Void, Never>?
    @ObservationIgnored private var title: String?
    @ObservationIgnored private var artist: String?
    @ObservationIgnored private var cover: UIImage?

    /// Antippen in der Blase: abspielen, anhalten oder weiterspielen.
    func toggle(_ m: ChatMessage) {
        guard message?.id == m.id, let player else { return start(m, at: 0) }
        if player.playing { player.pause() } else { player.play() }
    }

    /// Auf der Leiste gespult (0…1): in der laufenden Datei, sonst diese ab der Stelle abspielen.
    func seek(_ m: ChatMessage, to fraction: Double) {
        let hint = Double(m.media?.file?.durationMs ?? 0) / 1000
        guard message?.id == m.id, let player else { return start(m, at: fraction * hint) }
        nowSeek(to: fraction * (player.duration > 0 ? player.duration : hint))
    }

    func cycleRate() {
        rate = rate == 1 ? 1.5 : (rate == 1.5 ? 2 : 1)
        player?.rate = rate
        NowPlaying.shared.update(self)
    }

    /// Ganz aufhören.
    func stop() {
        open?.cancel()
        open = nil
        opening = false
        guard message != nil else { return }
        let last = player
        player = nil
        message = nil
        (title, artist, cover) = (nil, nil, nil)
        last?.changed = nil
        last?.close()
        NowPlaying.shared.update(self)
        SoundSources.shared.release()
    }

    private func start(_ m: ChatMessage, at seconds: Double) {
        stop()
        guard let file = m.media?.file else { return }
        message = m
        opening = true
        title = MessageMedia.musicTitle(file.name)
        open = Task { [self] in
            let model = AppModel.shared
            let url = await model.fileURL(m)
            var p = url.map { FilePlayer(url: $0) }
            if p == nil { p = await model.mediaStream(m).map { FilePlayer(stream: $0) } }
            guard !Task.isCancelled, message?.id == m.id else {
                p?.close()
                return
            }
            opening = false
            guard let p else {
                stop()
                MediaModel.shared.error = String(localized: "Datei gelöscht")
                return
            }
            SoundSources.shared.register(self, playing: { [weak self] in self?.player?.playing == true }, pause: { [weak self] in self?.nowPause() },
                                         resume: { [weak self] in self?.nowPlay() })
            p.rate = rate
            p.ended = { [weak self] in self?.stop() }
            p.changed = { [weak self] in self?.update() }
            player = p
            if seconds > 0 { p.seek(to: seconds) }
            p.play()
            if let data = await model.thumbnail(m) { cover = UIImage(data: data) }
            if let url, message?.id == m.id, let tags = await FileLabels.shared.loaded(file, url), message?.id == m.id {
                title = tags.title ?? title
                artist = tags.artist
            }
            if message?.id == m.id { NowPlaying.shared.update(self) }
        }
    }

    private func update() {
        guard let player, let file = message?.media?.file else { return }
        if let problem = player.problem {
            stop()
            if problem == .unsupported { unplayable.insert(file.fileId) }
            MediaModel.shared.error = String(localized: "Wiedergabe fehlgeschlagen (\(PlaybackTexts.reason(problem)))")
            return
        }
        if player.playing { SoundSources.shared.claim(self) }
        NowPlaying.shared.update(self)
    }

    // ---------------------------------------------------------------- Sperrbildschirm

    var nowPlaying: NowPlaying.Info? {
        guard let message, let player else { return nil }
        let known = player.duration > 0 ? player.duration : Double(message.media?.file?.durationMs ?? 0) / 1000
        return .init(title: title ?? "", artist: artist, duration: known, position: player.position, rate: Double(rate),
                     playing: player.playing && !player.buffering, cover: cover)
    }

    func nowPlay() { player?.play() }

    func nowPause() { player?.pause() }

    func nowSeek(to seconds: TimeInterval) {
        player?.seek(to: seconds)
        NowPlaying.shared.update(self)
    }
}
