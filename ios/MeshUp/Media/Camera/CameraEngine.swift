import AVFoundation
import MeshUpCore
import UIKit

/// Aufnahme-Sitzung der eigenen Kamera (CameraSession der App). Alles läuft auf [queue]; Ergebnisse kommen über die Rückrufe.
/// Foto und Video sind immer zugleich angeschlossen (1080p-Format mit Fotos in voller Auflösung): So startet „Halten für Video“
/// ohne Umschalten, und der Sucher zeigt, was aufgenommen wird. Das Mikrofon kommt erst mit der Aufnahme dazu – die Kamera zu
/// öffnen unterbricht keine Musik.
final class CameraEngine: NSObject, @unchecked Sendable {
    struct Info: Sendable {
        var ready = false
        var front = false
        var canSwitch = false
        var hasFlash = false
    }

    /// Ergebnis einer Aufnahme: [url] = brauchbar (sonst nil, schon gelöscht).
    struct Take: Sendable {
        var url: URL?
        var durationMs: Int
        var limitReached: Bool
    }

    let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "eu.threedns.meshup.camera")
    private let photo = AVCapturePhotoOutput()
    private let movie = AVCaptureMovieFileOutput()
    private var video: AVCaptureDeviceInput?
    private var audio: AVCaptureDeviceInput?
    private var rotation: AVCaptureDevice.RotationCoordinator?
    private var photoDone: (@Sendable (Data?) -> Void)?
    private var movieDone: (@Sendable (Take) -> Void)?
    private var dropping = false
    /// Faktor, bei dem die Hauptkamera läuft (mit Ultraweitwinkel meist 2).
    private var mainFactor: CGFloat = 1

    func start(front: Bool, _ done: @escaping @Sendable (Info) -> Void) {
        queue.async { [self] in
            let ok = configure(front: front)
            if ok && !session.isRunning { session.startRunning() }
            done(info(ready: ok && session.isRunning))
        }
    }

    func setFront(_ front: Bool, _ done: @escaping @Sendable (Info) -> Void) {
        queue.async { [self] in
            guard !movie.isRecording else { return }
            let ok = video?.device.position == (front ? .front : .back) || configure(front: front)
            done(info(ready: ok))
        }
    }

    func stop() {
        queue.async { [self] in
            if movieDone != nil {
                dropping = true
                movie.stopRecording()
            }
            setTorchNow(false)
            if session.isRunning { session.stopRunning() }
        }
    }

    private func info(ready: Bool) -> Info {
        Info(ready: ready, front: video?.device.position == .front,
             canSwitch: Self.device(front: true) != nil && Self.device(front: false) != nil,
             hasFlash: video?.device.hasFlash == true && video?.device.hasTorch == true)
    }

    private static func device(front: Bool) -> AVCaptureDevice? {
        if front { return AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front) }
        let types: [AVCaptureDevice.DeviceType] = [.builtInTripleCamera, .builtInDualWideCamera, .builtInDualCamera, .builtInWideAngleCamera]
        return types.lazy.compactMap { AVCaptureDevice.default($0, for: .video, position: .back) }.first
    }

    private func configure(front: Bool) -> Bool {
        // Nur eine Kamera am Gerät (manche iPads): dann eben die andere.
        guard let device = Self.device(front: front) ?? Self.device(front: !front), let input = try? AVCaptureDeviceInput(device: device) else { return false }
        session.beginConfiguration()
        defer { session.commitConfiguration() }
        let old = video
        if let old { session.removeInput(old) }
        if session.canSetSessionPreset(.high) { session.sessionPreset = .high }
        guard session.canAddInput(input) else {
            if let old, session.canAddInput(old) { session.addInput(old) }
            return false
        }
        session.addInput(input)
        video = input
        if !session.outputs.contains(photo) {
            guard session.canAddOutput(photo) else { return false }
            session.addOutput(photo)
        }
        if !session.outputs.contains(movie), session.canAddOutput(movie) { session.addOutput(movie) }
        if let size = device.activeFormat.supportedMaxPhotoDimensions.max(by: { Int($0.width) * Int($0.height) < Int($1.width) * Int($1.height) }) {
            photo.maxPhotoDimensions = size
        }
        photo.maxPhotoQualityPrioritization = .balanced
        for output in [photo, movie] as [AVCaptureOutput] {
            guard let c = output.connection(with: .video) else { continue }
            // Vorn gespiegelt wie im Sucher (so macht es die App).
            if c.isVideoMirroringSupported {
                c.automaticallyAdjustsVideoMirroring = false
                c.isVideoMirrored = device.position == .front
            }
            if output === movie, c.isVideoStabilizationSupported { c.preferredVideoStabilizationMode = .auto }
        }
        // H.264 – spielt überall, auch ohne Umwandlung („Original“).
        if let c = movie.connection(with: .video), movie.availableVideoCodecTypes.contains(.h264) {
            movie.setOutputSettings([AVVideoCodecKey: AVVideoCodecType.h264], for: c)
        }
        rotation = AVCaptureDevice.RotationCoordinator(device: device, previewLayer: nil)
        let ultraWide = device.constituentDevices.contains { $0.deviceType == .builtInUltraWideCamera }
        mainFactor = ultraWide ? device.virtualDeviceSwitchOverVideoZoomFactors.first.map { CGFloat(truncating: $0) } ?? 1 : 1
        setZoomNow(1)
        return true
    }

    // ---------------------------------------------------------------- Zoom, Schärfe, Licht

    /// [zoom] in der Angabe der Hauptkamera (1 = Hauptkamera, 0,5 = Ultraweitwinkel); liefert den gesetzten Wert.
    @discardableResult
    private func setZoomNow(_ zoom: CGFloat) -> CGFloat {
        guard let device = video?.device else { return 1 }
        let top = min(device.maxAvailableVideoZoomFactor, mainFactor * 10)
        let factor = min(max(zoom * mainFactor, device.minAvailableVideoZoomFactor), max(top, device.minAvailableVideoZoomFactor))
        if (try? device.lockForConfiguration()) != nil {
            device.videoZoomFactor = factor
            device.unlockForConfiguration()
        }
        return factor / mainFactor
    }

    func setZoom(_ zoom: CGFloat, _ done: @escaping @Sendable (CGFloat) -> Void) {
        queue.async { [self] in done(setZoomNow(zoom)) }
    }

    /// Scharfstellen und belichten auf [point] (0…1 im Sensorbild); bewegt sich das Bild, gilt danach wieder die Automatik dort.
    func focus(_ point: CGPoint) {
        queue.async { [self] in
            guard let device = video?.device, (try? device.lockForConfiguration()) != nil else { return }
            if device.isFocusPointOfInterestSupported, device.isFocusModeSupported(.continuousAutoFocus) {
                device.focusPointOfInterest = point
                device.focusMode = .continuousAutoFocus
            }
            if device.isExposurePointOfInterestSupported, device.isExposureModeSupported(.continuousAutoExposure) {
                device.exposurePointOfInterest = point
                device.exposureMode = .continuousAutoExposure
            }
            device.unlockForConfiguration()
        }
    }

    func setTorch(_ on: Bool) { queue.async { [self] in setTorchNow(on) } }

    private func setTorchNow(_ on: Bool) {
        guard let device = video?.device, device.hasTorch, device.isTorchModeSupported(on ? .on : .off), (try? device.lockForConfiguration()) != nil else { return }
        device.torchMode = on ? .on : .off
        device.unlockForConfiguration()
    }

    // ---------------------------------------------------------------- Foto

    /// Foto aufnehmen; nil = ging nicht. Nur eins zur Zeit.
    func takePhoto(flash: PhotoFlash, _ done: @escaping @Sendable (Data?) -> Void) {
        queue.async { [self] in
            guard session.isRunning, photoDone == nil, let c = photo.connection(with: .video), c.isEnabled, c.isActive else { return done(nil) }
            turn(c)
            let settings = AVCapturePhotoSettings(format: photo.availablePhotoCodecTypes.contains(.jpeg) ? [AVVideoCodecKey: AVVideoCodecType.jpeg] : nil)
            settings.maxPhotoDimensions = photo.maxPhotoDimensions
            settings.photoQualityPrioritization = .balanced
            let wanted: AVCaptureDevice.FlashMode = flash == .on ? .on : flash == .auto ? .auto : .off
            if photo.supportedFlashModes.contains(wanted) { settings.flashMode = wanted }
            photoDone = done
            photo.capturePhoto(with: settings, delegate: self)
        }
    }

    /// Aufrecht, wie das Gerät gerade gehalten wird.
    private func turn(_ c: AVCaptureConnection) {
        guard let angle = rotation?.videoRotationAngleForHorizonLevelCapture, c.isVideoRotationAngleSupported(angle) else { return }
        c.videoRotationAngle = angle
    }

    // ---------------------------------------------------------------- Video

    /// Aufnahme beginnen: [sound] mit Mikrofon, [limitMs] höchstens so lang. [started] = läuft bzw. ging nicht, [done] am Ende.
    func record(sound: Bool, limitMs: Int?, started: @escaping @Sendable (Bool) -> Void, done: @escaping @Sendable (Take) -> Void) {
        queue.async { [self] in
            guard session.isRunning, session.outputs.contains(movie), !movie.isRecording, movieDone == nil else { return started(false) }
            setSound(sound)
            guard let c = movie.connection(with: .video), c.isActive else { return started(false) }
            turn(c)
            // Knapp unter der Grenze: Das letzte Bild soll sie nicht überschreiten.
            movie.maxRecordedDuration = limitMs.map { CMTime(value: Int64($0 - 100), timescale: 1000) } ?? .invalid
            dropping = false
            movieDone = done
            movie.startRecording(to: FileManager.default.temporaryDirectory.appendingPathComponent("camera-\(UUID().uuidString).mov"), recordingDelegate: self)
            started(true)
        }
    }

    /// Aufnahme beenden; [drop] = verwerfen (✕).
    func stopRecording(drop: Bool = false) {
        queue.async { [self] in
            // Nicht nach isRecording fragen: Das wird erst kurz nach dem Beginn wahr – ein schnelles Loslassen ginge sonst verloren.
            guard movieDone != nil else { return }
            dropping = drop
            movie.stopRecording()
        }
    }

    private func setSound(_ on: Bool) {
        guard on != (audio != nil) else { return }
        session.beginConfiguration()
        defer { session.commitConfiguration() }
        if let audio {
            session.removeInput(audio)
            self.audio = nil
        } else if let mic = AVCaptureDevice.default(for: .audio), let input = try? AVCaptureDeviceInput(device: mic), session.canAddInput(input) {
            session.addInput(input)
            audio = input
        }
    }
}

extension CameraEngine: AVCapturePhotoCaptureDelegate {
    func photoOutput(_ output: AVCapturePhotoOutput, didFinishProcessingPhoto photo: AVCapturePhoto, error: Error?) {
        let data = error == nil ? photo.fileDataRepresentation() : nil
        queue.async { [self] in
            let done = photoDone
            photoDone = nil
            done?(data)
        }
    }

    func photoOutput(_ output: AVCapturePhotoOutput, didFinishCaptureFor resolvedSettings: AVCaptureResolvedPhotoSettings, error: Error?) {
        // Ohne Bild gescheitert: Der Rückruf oben kam dann nicht.
        guard error != nil else { return }
        queue.async { [self] in
            let done = photoDone
            photoDone = nil
            done?(nil)
        }
    }
}

extension CameraEngine: AVCaptureFileOutputRecordingDelegate {
    func fileOutput(_ output: AVCaptureFileOutput, didFinishRecordingTo url: URL, from connections: [AVCaptureConnection], error: Error?) {
        let limit = (error as NSError?)?.code == AVError.Code.maximumDurationReached.rawValue
        // Auch unterbrochen (Anruf, Hintergrund) ist brauchbar, was bis dahin aufgenommen wurde.
        let usable = error == nil || limit || ((error as NSError?)?.userInfo[AVErrorRecordingSuccessfullyFinishedKey] as? Bool) == true
        let ms = Int((output.recordedDuration.seconds.isFinite ? output.recordedDuration.seconds : 0) * 1000)
        queue.async { [self] in
            let done = movieDone, dropped = dropping
            movieDone = nil
            dropping = false
            setSound(false)
            if dropped || !usable { try? FileManager.default.removeItem(at: url) }
            guard !dropped else { return }
            done?(Take(url: usable ? url : nil, durationMs: ms, limitReached: limit))
        }
    }
}
