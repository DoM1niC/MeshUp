import AVFoundation
import MediaPlayer
import MeshUpCore
import UIKit

/// Rund um das Abspielen von Sprachnachrichten (VoicePlayer der App): Display bleibt an, solange wirklich etwas läuft;
/// Ohrhörer-Modus (Näherungssensor: am Ohr Hörmuschel und eine Sekunde zurück); Steuerung auf dem Sperrbildschirm und über
/// Kopfhörer-Tasten (Now Playing); danach spielt die nächste ungehörte eingehende Sprachnachricht des Chats von selbst.
@MainActor
final class VoiceSession {
    static let shared = VoiceSession()
    private weak var player: VoicePlayer?
    private var proximity: NSObjectProtocol?
    private var commandsReady = false

    /// Aufruf bei jedem Wechsel von VoicePlayer.playing.
    func changed(_ p: VoicePlayer) {
        player = p
        let on = p.playing
        UIApplication.shared.isIdleTimerDisabled = on || MediaModel.shared.recorder.active
        UIDevice.current.isProximityMonitoringEnabled = on
        if on, proximity == nil {
            proximity = NotificationCenter.default.addObserver(forName: UIDevice.proximityStateDidChangeNotification, object: nil, queue: .main) { _ in
                MainActor.assumeIsolated { VoiceSession.shared.proximityChanged() }
            }
        } else if !on, let proximity, p.current == nil {
            NotificationCenter.default.removeObserver(proximity)
            self.proximity = nil
            try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio)
        }
        updateNowPlaying()
    }

    private func proximityChanged() {
        guard let p = player, p.current != nil else { return }
        let session = AVAudioSession.sharedInstance()
        if UIDevice.current.proximityState {
            // Am Ohr: Hörmuschel, eine Sekunde zurück (man hat gerade nicht hingehört).
            try? session.setCategory(.playAndRecord, mode: .spokenAudio, options: [.allowBluetoothA2DP])
            try? session.overrideOutputAudioPort(.none)
            p.skip(-1)
        } else {
            try? session.setCategory(.playback, mode: .spokenAudio)
        }
    }

    private func updateNowPlaying() {
        guard let p = player else { return }
        let center = MPNowPlayingInfoCenter.default()
        guard let id = p.current, let m = AppModel.shared.messages.first(where: { $0.id == id }) else {
            center.nowPlayingInfo = nil
            return
        }
        setUpCommands()
        center.nowPlayingInfo = [
            MPMediaItemPropertyTitle: String(localized: "Sprachnachricht"),
            MPMediaItemPropertyArtist: m.outgoing ? String(localized: "Du") : AppModel.shared.name(of: m.sender ?? m.chat),
            MPMediaItemPropertyPlaybackDuration: p.duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: p.position,
            MPNowPlayingInfoPropertyPlaybackRate: p.playing ? Double(p.rate) : 0,
        ]
    }

    private func setUpCommands() {
        guard !commandsReady else { return }
        commandsReady = true
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { _ in
            MainActor.assumeIsolated { VoiceSession.shared.player?.resume() }
            return .success
        }
        c.pauseCommand.addTarget { _ in
            MainActor.assumeIsolated { VoiceSession.shared.player?.pause() }
            return .success
        }
        c.togglePlayPauseCommand.addTarget { _ in
            MainActor.assumeIsolated {
                guard let p = VoiceSession.shared.player else { return }
                if p.playing { p.pause() } else { p.resume() }
            }
            return .success
        }
        c.changePlaybackPositionCommand.addTarget { e in
            guard let e = e as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let t = e.positionTime
            MainActor.assumeIsolated {
                guard let p = VoiceSession.shared.player, let id = p.current, p.duration > 0 else { return }
                p.seek(id, to: t / p.duration)
                VoiceSession.shared.updateNowPlaying()
            }
            return .success
        }
    }

    /// Nach dem Ende: die nächste ungehörte eingehende Sprachnachricht im offenen Chat.
    func finished(_ id: String) {
        let model = AppModel.shared
        guard let i = model.messages.firstIndex(where: { $0.id == id }) else { return }
        guard let next = model.messages[(i + 1)...].first(where: { !$0.outgoing && $0.media?.voice != nil && $0.media?.viewOnce == nil && $0.media?.opened == false })
        else { return }
        Task { await MediaModel.shared.player.toggle(next, model: model) }
    }
}

extension VoicePlayer {
    /// Weiter (Sperrbildschirm, Kopfhörer).
    func resume() {
        guard let id = current else { return }
        if let m = AppModel.shared.messages.first(where: { $0.id == id }), !playing { Task { await toggle(m, model: AppModel.shared) } }
    }

    func pause() {
        guard let id = current, playing, let m = AppModel.shared.messages.first(where: { $0.id == id }) else { return }
        Task { await toggle(m, model: AppModel.shared) }
    }

    /// Um [seconds] springen.
    func skip(_ seconds: TimeInterval) {
        guard let id = current, duration > 0 else { return }
        seek(id, to: max(0, min(duration, position + seconds)) / duration)
    }
}
