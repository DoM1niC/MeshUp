import AVFoundation
import Foundation
import MeshUpCore
import Observation
import UIKit

/// Zustand der Medien in der Oberfläche: Abspielen, Aufnehmen, Live-Standort, Qualität, Fehlermeldungen.
@MainActor
@Observable
final class MediaModel {
    static let shared = MediaModel()

    let player = VoicePlayer()
    let music = MusicPlayer()
    let recorder = VoiceRecorder()
    let live = LiveLocationService()
    /// Fehler beim Senden (zu groß, Datei nicht lesbar …) – die Oberfläche zeigt ihn einmal.
    var error: String?
    /// Anhänge, die gerade vorbereitet werden (Video umwandeln, Fotos verkleinern) – die Eingabe zeigt dann einen Hinweis.
    var preparing = 0

    /// Qualität für Fotos und Videos (Einstellungen der App: LOW/MEDIUM/HIGH/ORIGINAL).
    var quality: PhotoQuality.Level {
        get {
            _ = qualityChanged
            return PhotoQuality.Level(rawValue: UserDefaults.standard.string(forKey: "mediaQuality") ?? "") ?? .medium
        }
        set {
            UserDefaults.standard.set(newValue.rawValue, forKey: "mediaQuality")
            qualityChanged += 1
        }
    }
    private var qualityChanged = 0
}

// ---------------------------------------------------------------- Abspielen

/// Sprachnachrichten abspielen (VoicePlayer der App): Ogg Opus → CAF im Cache, AVAudioPlayer, Tempo 1 → 1,5 → 2 → 1.
@MainActor
@Observable
final class VoicePlayer: NSObject, AVAudioPlayerDelegate {
    var current: String? { message?.id }
    /// Was gerade spielt bzw. angehalten ist – bleibt bekannt, wenn der Chat zu ist (Sperrbildschirm, Kopfhörer).
    private(set) var message: ChatMessage?
    /// Display an, Ohrhörer-Modus, Sperrbildschirm (Chats/VoiceSession.swift).
    private(set) var playing = false { didSet { if playing != oldValue { VoiceSession.shared.changed(self) } } }
    private(set) var position: TimeInterval = 0
    private(set) var duration: TimeInterval = 0
    /// Am Ohr: Der Ton kommt aus der Hörmuschel.
    var earpiece = false
    var rate: Float = 1 {
        didSet {
            player?.rate = rate
            NowPlaying.shared.update(self)
        }
    }
    private var player: AVAudioPlayer?
    private var ticker: Timer?

    func progress(_ id: String) -> Double {
        guard current == id, duration > 0 else { return 0 }
        return min(1, position / duration)
    }

    /// Abspielen, anhalten oder weiterspielen; [at] = von dieser Stelle an (0…1), wenn sie noch nicht läuft.
    func toggle(_ message: ChatMessage, model: AppModel, at fraction: Double = 0) async {
        if current == message.id, let player {
            if playing {
                halt()
            } else {
                SoundSources.shared.claim(self, mode: .spokenAudio)
                try? AVAudioSession.sharedInstance().setActive(true)
                player.play()
                playing = true
            }
            return
        }
        stop()
        guard let ogg = await model.voiceAudio(message) else { return }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("voice-\(message.id).caf")
        let written = FileManager.default.fileExists(atPath: url.path) ? true : await Task.detached { VoiceAudio.writePlayable(ogg: ogg, to: url) }.value
        guard written, let p = try? AVAudioPlayer(contentsOf: url) else {
            MediaModel.shared.error = String(localized: "Sprachnachricht lässt sich nicht abspielen")
            return
        }
        SoundSources.shared.register(self, playing: { [weak self] in self?.playing == true }, pause: { [weak self] in self?.nowPause() },
                                     resume: { [weak self] in self?.nowPlay() })
        SoundSources.shared.claim(self, mode: .spokenAudio)
        try? AVAudioSession.sharedInstance().setActive(true)
        p.enableRate = true
        p.rate = rate
        p.delegate = self
        player = p
        self.message = message
        duration = p.duration
        if fraction > 0 { p.currentTime = min(1, fraction) * p.duration }
        position = p.currentTime
        p.play()
        playing = true
        ticker = Timer.scheduledTimer(withTimeInterval: 0.1, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.position = self?.player?.currentTime ?? 0 }
        }
        if !message.outgoing && message.media?.opened == false { await model.markPlayed(message) }
    }

    /// Anhalten; die Stelle bleibt.
    func halt() {
        player?.pause()
        position = player?.currentTime ?? position
        playing = false
    }

    func seek(_ id: String, to fraction: Double) {
        guard current == id, let player else { return }
        player.currentTime = fraction * player.duration
        position = player.currentTime
        NowPlaying.shared.update(self)
    }

    func cycleRate() {
        rate = rate == 1 ? 1.5 : (rate == 1.5 ? 2 : 1)
    }

    /// Einmal-Sprachnachricht nach dem Anhören: anhalten und die abspielbare Kopie im Cache löschen.
    func forget(_ id: String) {
        if current == id { stop() }
        try? FileManager.default.removeItem(at: FileManager.default.temporaryDirectory.appendingPathComponent("voice-\(id).caf"))
    }

    func stop() {
        player?.stop()
        player = nil
        ticker?.invalidate()
        ticker = nil
        message = nil
        playing = false
        position = 0
    }

    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        MainActor.assumeIsolated {
            let id = current
            stop()
            // Automatisch weiter mit der nächsten ungehörten (Chats/VoiceSession.swift).
            if let id { VoiceSession.shared.finished(id) } else { SoundSources.shared.release() }
        }
    }
}

// ---------------------------------------------------------------- Aufnehmen

/// Sprachnachrichten aufnehmen (VoiceRecorder der App): Opus 48 kHz mono 16 kbit/s mit Core Audio (CAF), danach Ogg Opus mit
/// Dauer und Wellenform. Gedrückt halten = aufnehmen, loslassen = senden; nach oben ziehen = feststellen.
@MainActor
@Observable
final class VoiceRecorder {
    enum State: Equatable {
        case idle
        case recording(locked: Bool)
    }

    /// Während der Aufnahme bleibt das Display an (bricht nicht durch Standby ab).
    private(set) var state = State.idle { didSet { UIApplication.shared.isIdleTimerDisabled = state != .idle || MediaModel.shared.player.playing } }
    private(set) var elapsed: TimeInterval = 0
    /// Pegel der letzten Momente (0…1) für die Live-Wellenform.
    private(set) var levels: [Float] = []
    private var recorder: AVAudioRecorder?
    private var url: URL?
    private var ticker: Timer?
    private var warned = false
    private var limitMs = VoiceAudio.maxDurationMs
    /// Kurz vor der Höchstdauer: Rest in Sekunden (Hinweis in der Aufnahmeleiste).
    private(set) var secondsLeft: Int?
    /// Läuft die Höchstdauer ab, wird gesendet (einmal).
    @ObservationIgnored var onLimit: (() -> Void)?
    /// „Nimmt Sprachnachricht auf …“ an den Chat, solange aufgenommen wird.
    @ObservationIgnored var signal: Task<Void, Never>?

    var active: Bool { state != .idle }

    /// Mikrofon erlauben lassen und aufnehmen; false = keine Erlaubnis bzw. Fehler.
    func start(limitMs: Int = VoiceAudio.maxDurationMs) async -> Bool {
        guard state == .idle else { return false }
        let allowed = await AVAudioApplication.requestRecordPermission()
        guard allowed else {
            MediaModel.shared.error = String(localized: "Für Sprachnachrichten braucht MeshUp das Mikrofon – in den Einstellungen erlauben.")
            return false
        }
        MediaModel.shared.player.stop()
        SoundSources.shared.pauseAll()
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetoothHFP])
            try session.setActive(true)
            let target = FileManager.default.temporaryDirectory.appendingPathComponent("rec-\(UUID().uuidString).caf")
            let r = try AVAudioRecorder(url: target, settings: VoiceAudio.recorderSettings)
            r.isMeteringEnabled = true
            guard r.record() else { return false }
            recorder = r
            url = target
        } catch {
            MediaModel.shared.error = String(localized: "Aufnahme ließ sich nicht starten")
            return false
        }
        state = .recording(locked: false)
        self.limitMs = limitMs
        elapsed = 0
        levels = []
        warned = false
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        ticker = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        return true
    }

    func lock() {
        if case .recording = state { state = .recording(locked: true) }
    }

    private func tick() {
        guard let r = recorder else { return }
        r.updateMeters()
        elapsed = r.currentTime
        let db = r.averagePower(forChannel: 0)
        levels.append(VoiceWaveform.liveLevel(powf(10, db / 20)))
        if levels.count > 60 { levels.removeFirst(levels.count - 60) }
        let ms = Int(elapsed * 1000)
        if ms >= limitMs - VoiceAudio.warnBeforeMs {
            let left = max(0, (limitMs - ms + 999) / 1000)
            if secondsLeft != left { secondsLeft = left }
            if !warned { UINotificationFeedbackGenerator().notificationOccurred(.warning) }
            warned = true
        }
        if ms >= limitMs, let limit = onLimit {
            onLimit = nil
            limit()
        }
    }

    /// Aufnahme beenden: Ogg Opus mit Dauer und Wellenform; nil = verworfen bzw. zu kurz.
    func finish() async -> VoiceAudio.Recording? {
        guard let r = recorder, let url else { return nil }
        r.stop()
        cleanup()
        defer { try? FileManager.default.removeItem(at: url) }
        let result = await Task.detached { VoiceAudio.finish(recording: url) }.value
        guard let result, result.durationMs >= VoiceAudio.minDurationMs else {
            MediaModel.shared.error = String(localized: "Zu kurz – halte länger gedrückt")
            return nil
        }
        return result
    }

    func cancel() {
        recorder?.stop()
        recorder?.deleteRecording()
        cleanup()
    }

    private func cleanup() {
        signal?.cancel()
        signal = nil
        onLimit = nil
        ticker?.invalidate()
        ticker = nil
        recorder = nil
        secondsLeft = nil
        state = .idle
        SoundSources.shared.release()
    }
}
