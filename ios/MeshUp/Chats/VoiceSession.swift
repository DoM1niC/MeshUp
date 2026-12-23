import AVFoundation
import MeshUpCore
import UIKit

/// Rund um das Abspielen von Sprachnachrichten (VoicePlayer der App): Display bleibt an, solange wirklich etwas läuft;
/// Ohrhörer-Modus (Näherungssensor: am Ohr Hörmuschel und eine Sekunde zurück); danach spielt die direkt folgende Sprachnachricht
/// desselben Absenders von selbst (VoiceChain im Core). Sperrbildschirm und Kopfhörer: [NowPlaying].
@MainActor
final class VoiceSession {
    static let shared = VoiceSession()
    private weak var player: VoicePlayer?
    private var proximity: NSObjectProtocol?

    /// Im Gespräch steuert der Anruf Hörmuschel und Näherungssensor.
    private var calling: Bool { CallController.shared.state != nil }

    /// Aufruf bei jedem Wechsel von VoicePlayer.playing.
    func changed(_ p: VoicePlayer) {
        player = p
        let on = p.playing
        UIApplication.shared.isIdleTimerDisabled = on || MediaModel.shared.recorder.active
        if !calling { UIDevice.current.isProximityMonitoringEnabled = on }
        if on, proximity == nil {
            proximity = NotificationCenter.default.addObserver(forName: UIDevice.proximityStateDidChangeNotification, object: nil, queue: .main) { _ in
                MainActor.assumeIsolated { VoiceSession.shared.proximityChanged() }
            }
        } else if !on, let proximity, p.current == nil {
            NotificationCenter.default.removeObserver(proximity)
            self.proximity = nil
            p.earpiece = false
        }
        NowPlaying.shared.update(p)
    }

    private func proximityChanged() {
        guard let p = player, p.current != nil, !calling else { return }
        let session = AVAudioSession.sharedInstance()
        p.earpiece = UIDevice.current.proximityState
        if p.earpiece {
            // Am Ohr: Hörmuschel, eine Sekunde zurück (man hat gerade nicht hingehört).
            try? session.setCategory(.playAndRecord, mode: .spokenAudio, options: [.allowBluetoothA2DP])
            try? session.overrideOutputAudioPort(.none)
            p.skip(-1)
        } else {
            try? session.setCategory(.playback, mode: .spokenAudio)
        }
    }

    /// Nach dem Ende: die direkt folgende Sprachnachricht desselben Absenders, solange der Chat offen ist (VoiceChain).
    func finished(_ id: String) {
        let model = AppModel.shared
        guard let next = VoiceChain.next(model.messages, after: id, thread: ChatsModel.shared.openThread) else { return SoundSources.shared.release() }
        Task {
            // Große Aufnahmen kommen als Datei: noch nicht ganz da = Schluss.
            if next.media?.file != nil, await model.fileURL(next) == nil { return SoundSources.shared.release() }
            // Inzwischen läuft schon etwas anderes.
            guard MediaModel.shared.player.current == nil else { return }
            await MediaModel.shared.player.toggle(next, model: model)
        }
    }
}

extension VoicePlayer: NowPlayable {
    var nowPlaying: NowPlaying.Info? {
        guard let m = message else { return nil }
        return .init(title: String(localized: "Sprachnachricht"), artist: m.outgoing ? String(localized: "Du") : AppModel.shared.name(of: m.sender ?? m.chat),
                     duration: duration, position: position, rate: Double(rate), playing: playing)
    }

    func nowPlay() {
        if let m = message, !playing { Task { await toggle(m, model: AppModel.shared) } }
    }

    func nowPause() {
        if playing { halt() }
    }

    func nowSeek(to seconds: TimeInterval) {
        guard let id = current, duration > 0 else { return }
        seek(id, to: min(1, max(0, seconds / duration)))
    }

    /// Um [seconds] springen.
    func skip(_ seconds: TimeInterval) { nowSeek(to: position + seconds) }
}
