import AVFoundation
import MeshUpCore
import os
import UIKit

/// Bild eines Anrufs (VideoSender/VideoReceiver der App). Kamera (AVCaptureSession, Sensorbild ungedreht, die Drehung geht als
/// Angabe mit – wie die App) → H.264 → [CallMedia.sendVideo]; Profil, Bitrate und Schlüsselbilder bestimmt CallMedia
/// ([CallMedia.videoTick]). Bilder der Gegenseite gehen an [RemoteVideo] (AVSampleBufferDisplayLayer dekodiert selbst).
final class CallVideo: NSObject, @unchecked Sendable, AVCaptureVideoDataOutputSampleBufferDelegate {
    let session = AVCaptureSession()
    let remote: RemoteVideo
    private let queue = DispatchQueue(label: "eu.threedns.meshup.call.video")
    private let lock = OSAllocatedUnfairLock()
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "CallVideo")
    private var media: CallMedia?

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

    @MainActor
    override init() {
        remote = RemoteVideo()
        super.init()
    }

    func attach(_ media: CallMedia) {
        lock.withLockUnchecked { self.media = media }
        let remote = self.remote
        media.setVideoSink { frame in remote.enqueue(frame) }
        remote.onFailure = { [weak media] in media?.decoderFailed() }
    }

    /// Kamera an (vorn/hinten) bzw. aus. Aus jedem Thread.
    func setCamera(on: Bool, front: Bool) {
        queue.async { [self] in
            if on {
                if !running || self.front != front || input == nil {
                    self.front = front
                    configure()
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
        remote.clear()
    }

    // ---------------------------------------------------------------- Kamera

    private func configure() {
        session.beginConfiguration()
        defer { session.commitConfiguration() }
        if let input { session.removeInput(input) }
        input = nil
        guard let device = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: front ? .front : .back),
              let newInput = try? AVCaptureDeviceInput(device: device), session.canAddInput(newInput) else {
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
}

/// Bild der Gegenseite: Bilder aus dem Netz (beliebiger Thread) in den AVSampleBufferDisplayLayer; Größe und Drehung für die
/// Ansicht. Kommt der Dekoder nicht klar, leeren und ein Schlüsselbild anfordern ([onFailure]).
final class RemoteVideo: @unchecked Sendable {
    let layer: AVSampleBufferDisplayLayer
    /// Dekoder und Anzeige des Layers – nimmt Bilder aus jedem Thread an.
    private let renderer: AVSampleBufferVideoRenderer
    var onFailure: (@Sendable () -> Void)?
    /// Größe (wie gesendet) und Drehung des letzten Bildes; ändert sie sich, legt die Ansicht neu aus.
    var onGeometry: (@Sendable (CGSize, Int) -> Void)?
    private let lock = OSAllocatedUnfairLock()
    private var format: CMVideoFormatDescription?
    private var geometry: (CGSize, Int)?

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
            if let g = geometry, g.0 == size, g.1 == frame.rotation { return false }
            geometry = (size, frame.rotation)
            return true
        }
        if changed { onGeometry?(size, frame.rotation) }
    }

    func clear() {
        lock.withLockUnchecked {
            format = nil
            geometry = nil
        }
        renderer.flush(removingDisplayedImage: true, completionHandler: nil)
    }
}
