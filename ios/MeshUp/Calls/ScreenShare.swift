import CoreMedia
import MeshUpCore
import os
import ReplayKit
import SwiftUI
import UIKit

/// Bildschirm teilen im Videoanruf (ShareScreenButton, startScreenShare und stopScreenShare der App). Zwei Wege:
/// - „Nur MeshUp“: ReplayKit nimmt in der App auf (RPScreenRecorder) – nur, solange MeshUp vorn ist.
/// - „Ganzer Bildschirm“: Die Broadcast-Erweiterung (ios/ScreenShare/, gestartet über das Auswahlfeld des Systems) nimmt alles
///   auf und schickt die Bilder über den Socket in der App Group ([ScreenShareServer]); die App kodiert und sendet sie.
/// Den Stand führt der Kern (CallState.screenSharing, CallManager.setScreenSharing); endet die Aufnahme, meldet die App aus.
@MainActor
final class ScreenShare {
    static let shared = ScreenShare()
    /// Bundle-ID der Broadcast-Erweiterung (project.yml, Ziel MeshUpScreenShare).
    static let extensionId = "eu.threedns.meshup.ios.screenshare"

    private enum Source { case app, broadcast }
    private var source: Source?
    private var manager: CallManager?
    private var video: CallVideo?
    private var server: ScreenShareServer?
    private var wasSharing = false
    /// Das (unsichtbare) Auswahlfeld des Systems im Anrufbildschirm ([BroadcastPickerHost]).
    weak var picker: RPSystemBroadcastPickerView?
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "ScreenShare")

    func attach(manager: CallManager, video: CallVideo) {
        self.manager = manager
        self.video = video
    }

    /// Gibt es die Erweiterung und den gemeinsamen Ordner (ohne Signatur bzw. im Simulator nicht)?
    var broadcastAvailable: Bool {
        guard let dir = AppGroup.container, ScreenShareSocket.path(in: dir) != nil,
              let plugins = Bundle.main.builtInPlugInsURL else { return false }
        return FileManager.default.fileExists(atPath: plugins.appendingPathComponent("MeshUpScreenShare.appex").path)
    }

    /// Stand des Anrufs (CallController.apply): Im verbundenen Videoanruf wartet der Socket auf die Erweiterung, sonst ist alles
    /// aus. Hat der Kern das Teilen beendet (Anruf vorbei, Video aus), endet auch die Aufnahme.
    func callChanged(_ s: CallState?) {
        let sharing = s?.screenSharing == true
        if wasSharing && !sharing { stopCapture() }
        wasSharing = sharing
        let ready = s.map { $0.video && ($0.phase == .connected || $0.phase == .reconnecting) } == true
        if ready {
            listen()
        } else if server != nil || source != nil {
            stopCapture()
            server?.close()
            server = nil
        }
    }

    /// „Nur MeshUp“: Aufnahme in der App; iOS fragt vorher.
    func startInApp() {
        guard let manager, let video, source == nil else { return }
        let recorder = RPScreenRecorder.shared()
        guard recorder.isAvailable else {
            failed()
            return
        }
        recorder.isMicrophoneEnabled = false
        recorder.startCapture(handler: Self.captureHandler(video), completionHandler: Self.captureStarted(manager))
    }

    /// Bilder der Aufnahme in der App (ReplayKit-Thread – deshalb außerhalb des Main Actors gebaut).
    private nonisolated static func captureHandler(_ video: CallVideo) -> @Sendable (CMSampleBuffer, RPSampleBufferType, (any Error)?) -> Void {
        { sample, type, error in
            guard type == .video, error == nil, CMSampleBufferDataIsReady(sample), let image = CMSampleBufferGetImageBuffer(sample) else { return }
            video.screenFrame(image, rotation: rotation(sample), time: CMSampleBufferGetPresentationTimeStamp(sample))
        }
    }

    /// Aufnahme in der App läuft bzw. ging nicht (abgelehnt: still).
    private nonisolated static func captureStarted(_ manager: CallManager) -> @Sendable ((any Error)?) -> Void {
        { error in
            let declined = (error as NSError?).map { $0.domain == RPRecordingErrorDomain && $0.code == RPRecordingErrorCode.userDeclined.rawValue } == true
            let failedToStart = error != nil
            Task { @MainActor in
                let share = ScreenShare.shared
                if failedToStart {
                    if !declined { share.failed() }
                    return
                }
                share.source = .app
                await manager.setScreenSharing(true)
                // Ging nicht (kein Videoanruf mehr): Aufnahme wieder aus.
                if await manager.state?.screenSharing != true { share.stopCapture() }
            }
        }
    }

    /// „Ganzer Bildschirm“: das Auswahlfeld des Systems (Übertragung starten) mit der eigenen Erweiterung.
    func startBroadcast() {
        listen()
        guard let picker, let button = picker.subviews.lazy.compactMap({ $0 as? UIButton }).first else {
            failed()
            return
        }
        button.sendActions(for: .allTouchEvents)
    }

    /// „Teilen beenden“.
    func stop() {
        stopCapture()
        guard let manager else { return }
        Task { await manager.setScreenSharing(false) }
    }

    // ---------------------------------------------------------------- intern

    private func listen() {
        if server == nil, let dir = AppGroup.container, let s = ScreenShareServer(directory: dir) {
            let video = video
            s.onFrame = { image, rotation, time in video?.screenFrame(image, rotation: rotation, time: time) }
            s.onStart = { Task { @MainActor in await ScreenShare.shared.broadcastStarted() } }
            s.onEnd = { Task { @MainActor in await ScreenShare.shared.broadcastEnded() } }
            server = s
        }
        server?.listen()
    }

    private func broadcastStarted() async {
        guard let manager else { return }
        // Lief schon die Aufnahme in der App: die Erweiterung übernimmt.
        if source == .app { RPScreenRecorder.shared().stopCapture() }
        source = .broadcast
        await manager.setScreenSharing(true)
        if await manager.state?.screenSharing != true { stopCapture() }
    }

    private func broadcastEnded() async {
        guard source == .broadcast else { return }
        source = nil
        video?.screenEnded()
        await manager?.setScreenSharing(false)
    }

    private func stopCapture() {
        switch source {
        case .app: RPScreenRecorder.shared().stopCapture()
        case .broadcast: server?.disconnect()
        case nil: break
        }
        if source != nil { video?.screenEnded() }
        source = nil
    }

    private func failed() {
        CallController.shared.notice = String(localized: "Bildschirm teilen ist nicht möglich")
    }

    /// Drehung des Bildes bis aufrecht (ReplayKit hängt die Lage an).
    nonisolated static func rotation(_ sample: CMSampleBuffer) -> Int {
        let raw = CMGetAttachment(sample, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber
        return ScreenFrameHeader.rotation(orientation: raw?.uint32Value ?? 1)
    }
}

/// Unsichtbares Auswahlfeld „Übertragung starten“ im Anrufbildschirm: nur MeshUp, ohne Mikrofon-Knopf. „Ganzer Bildschirm“
/// löst seinen Knopf aus ([ScreenShare.startBroadcast]).
struct BroadcastPickerHost: UIViewRepresentable {
    func makeUIView(context: Context) -> RPSystemBroadcastPickerView {
        let v = RPSystemBroadcastPickerView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
        v.preferredExtension = ScreenShare.extensionId
        v.showsMicrophoneButton = false
        v.isUserInteractionEnabled = false
        v.alpha = 0.01
        v.accessibilityElementsHidden = true
        ScreenShare.shared.picker = v
        return v
    }

    func updateUIView(_ view: RPSystemBroadcastPickerView, context: Context) {}
}
