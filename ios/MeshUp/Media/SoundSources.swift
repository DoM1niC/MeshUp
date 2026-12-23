import AVFoundation
import MediaPlayer
import MeshUpCore
import UIKit

/// Immer nur eine Tonquelle in der App (AudioSources.kt): Sprachnachrichten, Musik, Videos und Videonotizen halten sich gegenseitig an. Wer
/// zu spielen beginnt, meldet das mit [claim]; die anderen halten an und spielen danach nicht von selbst weiter. Unterbricht etwas anderes
/// (Anruf, Wecker), geht es danach dort weiter; abgezogene Kopfhörer halten an. Was stumm in Schleife läuft, ist keine Tonquelle und lässt
/// die Musik anderer Apps in Ruhe ([quiet]).
@MainActor
final class SoundSources {
    static let shared = SoundSources()

    private struct Source {
        weak var owner: AnyObject?
        let playing: @MainActor () -> Bool
        let pause: @MainActor () -> Void
        let resume: @MainActor () -> Void
    }

    private var sources = [ObjectIdentifier: Source]()
    /// Funk spielt bzw. nimmt gerade auf (RadioAudio): Alles andere hält an, die Audio-Sitzung bleibt, wie er sie braucht.
    var radio = false { didSet { if radio, !oldValue { pauseAll() } } }
    /// Lief, als etwas anderes unterbrach.
    private var interrupted: ObjectIdentifier?

    private init() {
        let center = NotificationCenter.default
        center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { note in
            let type = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init)
            let options = AVAudioSession.InterruptionOptions(rawValue: note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0)
            MainActor.assumeIsolated {
                if type == .began { SoundSources.shared.began() } else if type == .ended { SoundSources.shared.ended(resume: options.contains(.shouldResume)) }
            }
        }
        center.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { note in
            let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap(AVAudioSession.RouteChangeReason.init)
            guard reason == .oldDeviceUnavailable else { return }
            MainActor.assumeIsolated { SoundSources.shared.pauseAll() }
        }
    }

    /// Anmelden; wer verschwindet, zählt nicht mehr.
    func register(_ owner: AnyObject, playing: @escaping @MainActor () -> Bool, pause: @escaping @MainActor () -> Void, resume: @escaping @MainActor () -> Void = {}) {
        sources[ObjectIdentifier(owner)] = Source(owner: owner, playing: playing, pause: pause, resume: resume)
    }

    /// [owner] beginnt zu spielen: Alle anderen halten an, der Ton kommt auch bei stummgeschaltetem Gerät und im Hintergrund.
    func claim(_ owner: AnyObject, mode: AVAudioSession.Mode = .default) {
        interrupted = nil
        let id = ObjectIdentifier(owner)
        pause(except: id)
        // Im Gespräch bzw. beim Aufnehmen gehört die Audio-Sitzung dem Mikrofon.
        guard !microphone else { return }
        let session = AVAudioSession.sharedInstance()
        if session.category != .playback || session.mode != mode { try? session.setCategory(.playback, mode: mode) }
    }

    /// Aufnahme, Anruf, Funk: alles anhalten.
    func pauseAll() {
        interrupted = nil
        pause(except: nil)
    }

    /// Vor stummen Schleifen (GIF, Videonotiz): Sonst hielte iOS dafür die Musik anderer Apps an.
    func quiet() {
        let session = AVAudioSession.sharedInstance()
        guard !microphone, session.category != .playAndRecord, session.category != .ambient, !anyPlaying else { return }
        try? session.setCategory(.ambient)
    }

    /// Fertig: Andere Apps dürfen weiterspielen.
    func release() {
        guard !microphone, !anyPlaying else { return }
        let session = AVAudioSession.sharedInstance()
        try? session.setActive(false, options: .notifyOthersOnDeactivation)
        if session.category != .ambient { try? session.setCategory(.ambient) }
    }

    private var microphone: Bool { CallController.shared.state != nil || MediaModel.shared.recorder.active || radio }
    private var anyPlaying: Bool { sources.values.contains { $0.owner != nil && $0.playing() } }

    private func pause(except id: ObjectIdentifier?) {
        sources = sources.filter { $0.value.owner != nil }
        for (key, source) in sources where key != id && source.playing() { source.pause() }
    }

    private func began() {
        let running = sources.first { $0.value.owner != nil && $0.value.playing() }?.key
        pause(except: nil)
        interrupted = running
    }

    private func ended(resume: Bool) {
        defer { interrupted = nil }
        guard resume, !microphone, let id = interrupted, let source = sources[id], source.owner != nil else { return }
        try? AVAudioSession.sharedInstance().setActive(true)
        source.resume()
    }
}

extension FilePlayer {
    /// Als Tonquelle der App anmelden; [mode] wie beim Abspielen gebraucht. Stumm geschaltet zählt er nicht.
    func joinSound() {
        SoundSources.shared.register(self, playing: { [weak self] in self.map { $0.playing && !$0.player.isMuted } ?? false },
                                     pause: { [weak self] in self?.pause() }, resume: { [weak self] in self?.play() })
        changed = { [weak self] in
            guard let self, self.playing, !self.player.isMuted else { return }
            SoundSources.shared.claim(self, mode: .moviePlayback)
        }
    }
}

// ---------------------------------------------------------------- Sperrbildschirm

/// Was auf dem Sperrbildschirm und im Kontrollzentrum steht und von dort (oder über Kopfhörer) gesteuert wird.
@MainActor
protocol NowPlayable: AnyObject {
    /// nil = nichts mehr zu zeigen.
    var nowPlaying: NowPlaying.Info? { get }
    func nowPlay()
    func nowPause()
    func nowSeek(to seconds: TimeInterval)
}

/// „Jetzt läuft“ (VoiceMediaSession der App) für Sprachnachrichten und Musik: gezeigt wird, was zuletzt spielte.
@MainActor
final class NowPlaying {
    static let shared = NowPlaying()

    struct Info {
        let title: String
        let artist: String?
        let duration, position: TimeInterval
        let rate: Double
        let playing: Bool
        var cover: UIImage?
    }

    private weak var source: (any NowPlayable)?
    private var ready = false

    func update(_ s: any NowPlayable) {
        let center = MPNowPlayingInfoCenter.default()
        guard let info = s.nowPlaying else {
            guard source === s || source == nil else { return }
            source = nil
            center.nowPlayingInfo = nil
            return
        }
        // Etwas Angehaltenes verdrängt nichts, was gerade läuft.
        if let source, source !== s, !info.playing { return }
        source = s
        setUp()
        var shown: [String: Any] = [
            MPMediaItemPropertyTitle: info.title,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: info.position,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: info.rate,
            MPNowPlayingInfoPropertyPlaybackRate: info.playing ? info.rate : 0,
        ]
        if let artist = info.artist { shown[MPMediaItemPropertyArtist] = artist }
        if info.duration > 0 { shown[MPMediaItemPropertyPlaybackDuration] = info.duration }
        if let cover = info.cover { shown[MPMediaItemPropertyArtwork] = NowPlaying.artwork(cover) }
        center.nowPlayingInfo = shown
    }

    /// Das System fragt das Bild außerhalb des Hauptthreads ab.
    private nonisolated static func artwork(_ image: UIImage) -> MPMediaItemArtwork { MPMediaItemArtwork(boundsSize: image.size) { _ in image } }

    private func setUp() {
        guard !ready else { return }
        ready = true
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { _ in
            MainActor.assumeIsolated { NowPlaying.shared.source?.nowPlay() }
            return .success
        }
        c.pauseCommand.addTarget { _ in
            MainActor.assumeIsolated { NowPlaying.shared.source?.nowPause() }
            return .success
        }
        c.togglePlayPauseCommand.addTarget { _ in
            MainActor.assumeIsolated {
                guard let s = NowPlaying.shared.source else { return }
                if s.nowPlaying?.playing == true { s.nowPause() } else { s.nowPlay() }
            }
            return .success
        }
        c.changePlaybackPositionCommand.addTarget { e in
            guard let to = (e as? MPChangePlaybackPositionCommandEvent)?.positionTime else { return .commandFailed }
            MainActor.assumeIsolated { NowPlaying.shared.source?.nowSeek(to: to) }
            return .success
        }
    }
}
