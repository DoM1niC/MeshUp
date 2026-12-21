import AVFoundation
import MeshUpCore
import os
import UIKit

/// Bild eines Anrufs (VideoSender/VideoReceiver der App). Kamera (AVCaptureSession, Sensorbild ungedreht, die Drehung geht als
/// Angabe mit – wie die App) → H.264 → [CallMedia.sendVideo]; Profil, Bitrate und Schlüsselbilder bestimmt CallMedia
/// ([CallMedia.videoTick]). Bilder der anderen gehen an je ein [RemoteVideo] (AVSampleBufferDisplayLayer dekodiert selbst): im
/// 1:1-Anruf das erste, im Gruppen-Videoanruf eins je Teilnehmer (höchstens drei andere, CallLimits.maxGroupVideo). Hinten
/// läuft die „virtuelle“ Kamera, die selbst zwischen Weitwinkel, Haupt- und Telekamera umschaltet – ihre Stufen gehen an
/// [onZoomSteps] (CameraZoom). Beim Teilen des Bildschirms kommen die Bilder statt von der Kamera über [screenFrame].
final class CallVideo: NSObject, @unchecked Sendable, AVCaptureVideoDataOutputSampleBufferDelegate {
    let session = AVCaptureSession()
    /// Feste Plätze für Bilder der anderen; [slots] ordnet Teilnehmer zu.
    let remotes: [RemoteVideo]
    /// Das Bild im 1:1-Anruf (der erste Platz).
    var remote: RemoteVideo { remotes[0] }
    private var slots = [String: Int]()
    private let queue = DispatchQueue(label: "eu.threedns.meshup.call.video")
    private let lock = OSAllocatedUnfairLock()
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "CallVideo")
    private var media: CallMedia?
    /// Zoom-Stufen der laufenden Kamera (CallManager.onZoomSteps).
    var onZoomSteps: (@Sendable ([Float]) -> Void)? {
        get { lock.withLockUnchecked { zoomStepsSink } }
        set { lock.withLockUnchecked { zoomStepsSink = newValue } }
    }
    private var zoomStepsSink: (@Sendable ([Float]) -> Void)?
    private var screenPending = false

    // Nur auf [queue].
    private var running = false
    private var front = true
    private var device: AVCaptureDevice?
    private var input: AVCaptureDeviceInput?
    private let output = AVCaptureVideoDataOutput()
    private var coordinator: AVCaptureDevice.RotationCoordinator?
    private var encoder: H264Encoder?
    /// Erstes Bild eines neuen Encoders: immer ein Schlüsselbild.
    private var encoderFresh = false
    private var lastFrameAt = CMTime.invalid
    private var configuredFor: VideoProfile?
    /// Gewünschter Zoom gegenüber der Hauptkamera (CallState.zoom), Objektiv der laufenden Kamera und der videoZoomFactor, bei
    /// dem ihre Hauptkamera läuft.
    private var zoom: Float = 1
    private var lens: Lens?
    private var mainFactor: CGFloat = 1
    private var reportedSteps: [Float]?
    // Geteilter Bildschirm.
    private var screenEncoder: H264Encoder?
    private var screenFresh = false
    private var lastScreenAt = CMTime.invalid

    @MainActor
    override init() {
        remotes = (0..<CallLimits.maxGroupVideo).map { _ in RemoteVideo() }
        super.init()
    }

    func attach(_ media: CallMedia) {
        lock.withLockUnchecked { self.media = media }
        media.setVideoSink { [weak self] key, frame in self?.slot(key)?.enqueue(frame) }
        for r in remotes {
            r.onFailure = { [weak media, weak r] in
                guard let key = r?.key else { return }
                media?.decoderFailed(key)
            }
        }
    }

    /// Platz für das Bild von [key] (Teilnehmer); ein freier, solange er noch keinen hat. nil = alle belegt.
    private func slot(_ key: String) -> RemoteVideo? {
        lock.withLockUnchecked {
            if let i = slots[key] { return remotes[i] }
            let used = Set(slots.values)
            guard let free = remotes.indices.first(where: { !used.contains($0) }) else { return nil }
            slots[key] = free
            remotes[free].key = key
            return remotes[free]
        }
    }

    /// Platz des Teilnehmers [key] (für die Kachel); nil = noch kein Bild von ihm.
    func index(of key: String) -> Int? { lock.withLockUnchecked { slots[key] } }

    /// Nur diese Teilnehmer behalten ihren Platz (wer gegangen ist bzw. die Kamera aus hat, macht ihn frei).
    func keep(_ keys: Set<String>) {
        let freed: [RemoteVideo] = lock.withLockUnchecked {
            let gone = slots.filter { !keys.contains($0.key) }
            for k in gone.keys { slots[k] = nil }
            return gone.values.map { remotes[$0] }
        }
        for r in freed { r.clear() }
    }

    /// Kamera an (vorn/hinten, mit [zoom] gegenüber ihrer Hauptkamera) bzw. aus. Aus jedem Thread.
    func setCamera(on: Bool, front: Bool, zoom: Float = 1) {
        queue.async { [self] in
            if on {
                let zoomChanged = self.zoom != zoom
                self.zoom = zoom
                if !running || self.front != front || input == nil {
                    self.front = front
                    configure()
                } else if zoomChanged {
                    applyZoom()
                }
                if !session.isRunning { session.startRunning() }
                running = true
            } else if running {
                running = false
                session.stopRunning()
                encoder = nil
                configuredFor = nil
            }
        }
    }

    /// Ende des Anrufs: alles weg.
    func reset() {
        setCamera(on: false, front: true)
        lock.withLockUnchecked { slots = [:] }
        for r in remotes { r.clear() }
    }

    // ---------------------------------------------------------------- Kamera

    private func configure() {
        session.beginConfiguration()
        defer { session.commitConfiguration() }
        if let input { session.removeInput(input) }
        input = nil
        guard let device = Self.camera(front: front), let newInput = try? AVCaptureDeviceInput(device: device), session.canAddInput(newInput) else {
            log.error("Kamera nicht verfügbar")
            return
        }
        session.addInput(newInput)
        input = newInput
        self.device = device
        if !session.outputs.contains(output), session.canAddOutput(output) {
            output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange]
            output.alwaysDiscardsLateVideoFrames = true
            output.setSampleBufferDelegate(self, queue: queue)
            session.addOutput(output)
        }
        // Sensorbild ungedreht hinaus (die Drehung geht als Angabe mit), ungespiegelt – so sieht die Gegenseite die Wirklichkeit.
        if let connection = output.connection(with: .video) {
            if connection.isVideoRotationAngleSupported(0) { connection.videoRotationAngle = 0 }
            if connection.isVideoMirroringSupported {
                connection.automaticallyAdjustsVideoMirroring = false
                connection.isVideoMirrored = false
            }
        }
        coordinator = AVCaptureDevice.RotationCoordinator(device: device, previewLayer: nil)
        configuredFor = nil
        encoder = nil
        reportedSteps = nil
        updateZoomRange()
    }

    /// Vorn die Weitwinkelkamera; hinten die virtuelle Kamera mit den meisten Objektiven (Ultraweitwinkel, Haupt-, Telekamera),
    /// sonst die Hauptkamera allein.
    private static func camera(front: Bool) -> AVCaptureDevice? {
        if front { return AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front) }
        let types: [AVCaptureDevice.DeviceType] = [.builtInTripleCamera, .builtInDualWideCamera, .builtInDualCamera, .builtInWideAngleCamera]
        return types.lazy.compactMap { AVCaptureDevice.default($0, for: .video, position: .back) }.first
    }

    /// Zoombereich der laufenden Kamera (hängt am Format) als Objektiv; die Stufen an [onZoomSteps], dann den Zoom setzen.
    private func updateZoomRange() {
        guard let device else { return }
        let switchOver = device.virtualDeviceSwitchOverVideoZoomFactors.map { CGFloat(truncating: $0) }
        // Mit Ultraweitwinkel läuft bei videoZoomFactor 1 dieses, die Hauptkamera erst ab dem ersten Umschaltpunkt.
        let ultraWide = device.constituentDevices.contains { $0.deviceType == .builtInUltraWideCamera }
        mainFactor = ultraWide ? (switchOver.first ?? 1) : 1
        let v = CameraZoom.virtualDevice(minFactor: Float(device.minAvailableVideoZoomFactor), maxFactor: Float(device.maxAvailableVideoZoomFactor),
                                         mainFactor: Float(mainFactor), switchOver: switchOver.map { Float($0) })
        lens = v.lens
        let steps = CameraZoom.steps(CameraZoom.lenses([v.lens]), optical: v.optical)
        if reportedSteps != steps {
            reportedSteps = steps
            onZoomSteps?(steps)
        }
        applyZoom()
    }

    /// [zoom] auf die laufende Kamera: Objektiv und Ausschnitt nach CameraZoom.pick, als videoZoomFactor.
    private func applyZoom() {
        guard let device, let lens, let pick = CameraZoom.pick([lens], zoom: zoom) else { return }
        let factor = min(max(CGFloat(pick.zoom) * mainFactor, device.minAvailableVideoZoomFactor), device.maxAvailableVideoZoomFactor)
        guard abs(device.videoZoomFactor - factor) > 0.001 else { return }
        do {
            try device.lockForConfiguration()
            device.videoZoomFactor = factor
            device.unlockForConfiguration()
        } catch {
            log.error("Zoom: \(error.localizedDescription, privacy: .public)")
        }
    }

    /// Kameraformat zum Profil: 4:3 (wie die Profile), mindestens so groß, mit der Bildrate; sonst VGA.
    private func applyFormat(_ profile: VideoProfile) {
        guard let device else { return }
        let fps = Double(profile.fps)
        let candidates = device.formats.filter { f in
            let d = CMVideoFormatDescriptionGetDimensions(f.formatDescription)
            return Int(d.width) * 3 == Int(d.height) * 4 && Int(d.width) >= profile.width
                && f.videoSupportedFrameRateRanges.contains { $0.minFrameRate <= fps && fps <= $0.maxFrameRate }
        }
        let best = candidates.min { CMVideoFormatDescriptionGetDimensions($0.formatDescription).width < CMVideoFormatDescriptionGetDimensions($1.formatDescription).width }
        session.beginConfiguration()
        defer { session.commitConfiguration() }
        do {
            try device.lockForConfiguration()
            defer { device.unlockForConfiguration() }
            if let best {
                session.sessionPreset = .inputPriority
                device.activeFormat = best
            } else if session.canSetSessionPreset(.vga640x480) {
                session.sessionPreset = .vga640x480
            }
            let duration = CMTime(value: 1, timescale: CMTimeScale(profile.fps))
            if device.activeFormat.videoSupportedFrameRateRanges.contains(where: { $0.minFrameRate <= fps && fps <= $0.maxFrameRate }) {
                device.activeVideoMinFrameDuration = duration
                device.activeVideoMaxFrameDuration = duration
            }
        } catch {
            log.error("Kameraformat: \(error.localizedDescription, privacy: .public)")
        }
        // Ein anderes Format hat einen anderen Zoombereich (und setzt den Zoom zurück).
        updateZoomRange()
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard let media = lock.withLockUnchecked({ self.media }), let image = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let tick = media.videoTick()
        guard let profile = tick.profile else {
            encoder = nil
            return
        }
        if configuredFor != profile {
            applyFormat(profile)
            configuredFor = profile
            encoder = nil
        }
        // Bildrate des Profils (falls die Kamera schneller liefert).
        let time = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
        if lastFrameAt.isValid, CMTimeGetSeconds(CMTimeSubtract(time, lastFrameAt)) < 0.9 / Double(profile.fps), !tick.forceKeyframe { return }
        lastFrameAt = time
        if encoder == nil {
            encoder = H264Encoder(width: profile.width, height: profile.height, fps: profile.fps, bitrate: tick.bitrate ?? profile.bitrate)
            encoderFresh = true
            if encoder == nil { log.error("H.264-Encoder startet nicht") }
        }
        guard let encoder else { return }
        if let b = tick.bitrate { encoder.setBitrate(b) }
        // Drehung im Uhrzeigersinn, bis das Bild aufrecht steht (wie rotationDegrees der App).
        let degrees = Int((coordinator?.videoRotationAngleForHorizonLevelCapture ?? 90).rounded())
        let width = encoder.width
        let height = encoder.height
        encoder.encode(image, time: time, forceKeyframe: tick.forceKeyframe || encoderFresh) { [weak encoder] data, keyframe, config in
            if let lowered = media.sendVideo(data: data, config: config, keyframe: keyframe, rotation: degrees, width: width, height: height) {
                encoder?.setBitrate(lowered)
            }
        }
        encoderFresh = false
    }

    // ---------------------------------------------------------------- Bildschirm teilen

    /// Ein Bild des geteilten Bildschirms (ReplayKit in der App bzw. die Broadcast-Erweiterung, Calls/ScreenShare.swift), mit
    /// [rotation] im Uhrzeigersinn bis aufrecht. Profil und Takt wie beim Kamerabild aus CallMedia (beim Teilen
    /// VideoProfile.screen); die Größe folgt dem Seitenverhältnis des Bildschirms (VideoProfile.screenSize). Aus jedem Thread.
    func screenFrame(_ image: CVPixelBuffer, rotation: Int, time: CMTime) {
        // Höchstens ein Bild wartet: Die Aufnahme liefert schneller, als gesendet wird, und hält sonst ihre Puffer fest.
        let busy = lock.withLockUnchecked { () -> Bool in
            if screenPending { return true }
            screenPending = true
            return false
        }
        if busy { return }
        let frame = PixelBox(image)
        queue.async { [self] in
            defer { lock.withLockUnchecked { screenPending = false } }
            let image = frame.buffer
            guard let media = lock.withLockUnchecked({ self.media }) else { return }
            let tick = media.videoTick()
            guard let profile = tick.profile else {
                screenEncoder = nil
                return
            }
            if lastScreenAt.isValid, CMTimeGetSeconds(CMTimeSubtract(time, lastScreenAt)) < 0.9 / Double(profile.fps), !tick.forceKeyframe,
               CMTimeCompare(time, lastScreenAt) >= 0 { return }
            lastScreenAt = time
            let size = VideoProfile.screenSize(width: CVPixelBufferGetWidth(image), height: CVPixelBufferGetHeight(image), longSide: profile.width)
            if let e = screenEncoder, e.width != size.width || e.height != size.height || e.fps != profile.fps { screenEncoder = nil }
            if screenEncoder == nil {
                screenEncoder = H264Encoder(width: size.width, height: size.height, fps: profile.fps, bitrate: tick.bitrate ?? profile.bitrate)
                screenFresh = true
                if screenEncoder == nil { log.error("H.264-Encoder für den Bildschirm startet nicht") }
            }
            guard let encoder = screenEncoder else { return }
            if let b = tick.bitrate { encoder.setBitrate(b) }
            encoder.encode(image, time: time, forceKeyframe: tick.forceKeyframe || screenFresh) { [weak encoder] data, keyframe, config in
                if let lowered = media.sendVideo(data: data, config: config, keyframe: keyframe, rotation: rotation, width: size.width,
                                                 height: size.height, screen: true) {
                    encoder?.setBitrate(lowered)
                }
            }
            screenFresh = false
        }
    }

    /// Teilen vorbei: Encoder weg (das nächste Teilen beginnt mit einem Schlüsselbild).
    func screenEnded() {
        queue.async { [self] in
            screenEncoder = nil
            lastScreenAt = .invalid
        }
    }
}

/// Bild der Gegenseite: Bilder aus dem Netz (beliebiger Thread) in den AVSampleBufferDisplayLayer; Größe und Drehung für die
/// Ansicht. Kommt der Dekoder nicht klar, leeren und ein Schlüsselbild anfordern ([onFailure]).
final class RemoteVideo: @unchecked Sendable {
    let layer: AVSampleBufferDisplayLayer
    /// Teilnehmer, dessen Bild gerade hier läuft.
    var key: String? {
        get { lock.withLockUnchecked { owner } }
        set { lock.withLockUnchecked { owner = newValue } }
    }
    private var owner: String?
    /// Dekoder und Anzeige des Layers – nimmt Bilder aus jedem Thread an.
    private let renderer: AVSampleBufferVideoRenderer
    var onFailure: (@Sendable () -> Void)?
    /// Größe (wie gesendet), Drehung und geteilter Bildschirm (FLAG_SCREEN) des letzten Bildes; ändert sich etwas, legt die
    /// Ansicht neu aus.
    var onGeometry: (@Sendable (CGSize, Int, Bool) -> Void)?
    private let lock = OSAllocatedUnfairLock()
    private var format: CMVideoFormatDescription?
    private var geometry: (CGSize, Int, Bool)?

    @MainActor
    init() {
        layer = AVSampleBufferDisplayLayer()
        renderer = layer.sampleBufferRenderer
        layer.videoGravity = .resizeAspectFill
        layer.backgroundColor = UIColor.black.cgColor
    }

    func enqueue(_ frame: VideoFrame) {
        let units = H264Samples.units((frame.config ?? Data()) + frame.data)
        let format: CMVideoFormatDescription? = lock.withLockUnchecked {
            if let f = H264Samples.format(units) { self.format = f }
            return self.format
        }
        guard let format, let sample = H264Samples.sample(units, format: format) else {
            onFailure?()
            return
        }
        if renderer.status == .failed {
            renderer.flush()
            onFailure?()
            if !frame.keyframe { return }
        }
        renderer.enqueue(sample)
        let size = CGSize(width: frame.width, height: frame.height)
        let changed = lock.withLockUnchecked { () -> Bool in
            if let g = geometry, g.0 == size, g.1 == frame.rotation, g.2 == frame.screen { return false }
            geometry = (size, frame.rotation, frame.screen)
            return true
        }
        if changed {
            // Geteilter Bildschirm (FLAG_SCREEN): ganz zeigen statt beschnitten.
            let screen = frame.screen
            DispatchQueue.main.async { [self] in layer.videoGravity = screen ? .resizeAspect : .resizeAspectFill }
            onGeometry?(size, frame.rotation, screen)
        }
    }

    func clear() {
        lock.withLockUnchecked {
            format = nil
            geometry = nil
            owner = nil
        }
        renderer.flush(removingDisplayedImage: true, completionHandler: nil)
    }
}

/// Pixelpuffer über eine Warteschlange reichen (CVPixelBuffer ist nicht Sendable; gelesen wird er nur dort).
private struct PixelBox: @unchecked Sendable {
    let buffer: CVPixelBuffer
    init(_ buffer: CVPixelBuffer) { self.buffer = buffer }
}
