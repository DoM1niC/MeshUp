import CoreMedia
import CoreVideo
import Foundation
import MeshUpCore
import ReplayKit
import VideoToolbox

/// Broadcast-Erweiterung „Ganzer Bildschirm“ (Bildschirm teilen im Videoanruf): ReplayKit liefert den ganzen Bildschirm, auch
/// wenn MeshUp im Hintergrund ist. Jedes Bild (höchstens 15 je Sekunde) wird auf höchstens 1280 Punkte verkleinert und als NV12
/// über den Socket in der App Group an die App geschickt (MeshUp/Calls/ScreenShareSocket.swift, Format ScreenFrameHeader); die
/// App kodiert und sendet es im Anruf. Kein Videoanruf (die App wartet nicht) bzw. die App trennt: Übertragung zu Ende.
final class SampleHandler: RPBroadcastSampleHandler, @unchecked Sendable {
    /// Größter Rand der Bilder an die App – das größte Profil beim Teilen (VideoProfile.screen) sendet 1280.
    private static let longSide = 1280
    private static let minInterval = 1.0 / 15

    private let queue = DispatchQueue(label: "eu.threedns.meshup.screenshare.frames")
    private let lock = NSLock()
    private var client: ScreenShareClient?
    private var busy = false
    private var lastAt = CMTime.invalid
    // Nur auf [queue].
    private var transfer: VTPixelTransferSession?
    private var pool: CVPixelBufferPool?
    private var poolSize = (0, 0)
    private var frame = Data()

    override func broadcastStarted(withSetupInfo setupInfo: [String: NSObject]?) {
        guard let dir = AppGroup.container, let c = ScreenShareClient(directory: dir), c.connect() else {
            finish(String(localized: "Bildschirm teilen ist nicht möglich"))
            return
        }
        c.onClosed = { [weak self] in self?.finish(String(localized: "Bildschirm teilen beendet")) }
        lock.withLock { client = c }
    }

    override func broadcastFinished() {
        let c = lock.withLock { () -> ScreenShareClient? in
            defer { client = nil }
            return client
        }
        c?.onClosed = nil
        c?.close()
    }

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer, with sampleBufferType: RPSampleBufferType) {
        guard sampleBufferType == .video, let image = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let time = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
        // Höchstens ein Bild unterwegs und nicht öfter als nötig – sonst lieber verwerfen.
        let skip = lock.withLock { () -> Bool in
            if busy || client == nil { return true }
            if lastAt.isValid, CMTimeCompare(time, lastAt) >= 0, CMTimeGetSeconds(CMTimeSubtract(time, lastAt)) < Self.minInterval { return true }
            busy = true
            lastAt = time
            return false
        }
        if skip { return }
        let orientation = (CMGetAttachment(sampleBuffer, key: RPVideoSampleOrientationKey as CFString, attachmentModeOut: nil) as? NSNumber)?.uint32Value ?? 1
        let rotation = ScreenFrameHeader.rotation(orientation: orientation)
        let ms = UInt32(truncatingIfNeeded: Int64(CMTimeGetSeconds(time) * 1000))
        // Der Puffer gehört ab hier allein der Bild-Queue (höchstens ein Bild unterwegs, siehe busy).
        nonisolated(unsafe) let frameImage = image
        queue.async { [self] in
            defer { lock.withLock { busy = false } }
            guard let scaled = scale(frameImage), let c = lock.withLock({ client }) else { return }
            if pack(scaled, rotation: rotation, timeMs: ms) { c.send(frame) }
        }
    }

    /// Auf höchstens [longSide] verkleinern, als NV12 (Vollbereich) wie die Kamera.
    private func scale(_ image: CVPixelBuffer) -> CVPixelBuffer? {
        let size = VideoProfile.screenSize(width: CVPixelBufferGetWidth(image), height: CVPixelBufferGetHeight(image), longSide: Self.longSide)
        if transfer == nil {
            var created: VTPixelTransferSession?
            VTPixelTransferSessionCreate(allocator: nil, pixelTransferSessionOut: &created)
            transfer = created
        }
        if pool == nil || poolSize != (size.width, size.height) {
            let attributes: [CFString: Any] = [
                kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange,
                kCVPixelBufferWidthKey: size.width,
                kCVPixelBufferHeightKey: size.height,
                kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary,
            ]
            var created: CVPixelBufferPool?
            CVPixelBufferPoolCreate(nil, nil, attributes as CFDictionary, &created)
            pool = created
            poolSize = (size.width, size.height)
        }
        guard let transfer, let pool else { return nil }
        var out: CVPixelBuffer?
        guard CVPixelBufferPoolCreatePixelBuffer(nil, pool, &out) == kCVReturnSuccess, let out,
              VTPixelTransferSessionTransferImage(transfer, from: image, to: out) == noErr else { return nil }
        return out
    }

    /// Kopf und die zwei Ebenen ohne Zeilenauffüllung in [frame] (wiederverwendet); false, wenn das Bild nicht lesbar ist.
    private func pack(_ image: CVPixelBuffer, rotation: Int, timeMs: UInt32) -> Bool {
        let width = CVPixelBufferGetWidth(image)
        let height = CVPixelBufferGetHeight(image)
        let header = ScreenFrameHeader(width: width, height: height, rotation: rotation, timeMs: timeMs)
        frame.removeAll(keepingCapacity: true)
        frame.append(header.encode())
        CVPixelBufferLockBaseAddress(image, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(image, .readOnly) }
        for plane in 0..<2 {
            guard let base = CVPixelBufferGetBaseAddressOfPlane(image, plane) else { return false }
            let stride = CVPixelBufferGetBytesPerRowOfPlane(image, plane)
            let rows = plane == 0 ? height : height / 2
            for row in 0..<rows {
                frame.append(base.advanced(by: row * stride).assumingMemoryBound(to: UInt8.self), count: width)
            }
        }
        return frame.count == ScreenFrameHeader.size + header.payloadLength
    }

    private func finish(_ message: String) {
        finishBroadcastWithError(NSError(domain: "eu.threedns.meshup.screenshare", code: 1, userInfo: [NSLocalizedDescriptionKey: message]))
    }
}
