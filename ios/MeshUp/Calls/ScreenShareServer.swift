import CoreMedia
import CoreVideo
import Darwin
import Foundation
import MeshUpCore
import os

/// Seite der App für „Ganzer Bildschirm“: wartet am Socket im Ordner der App Group auf die Broadcast-Erweiterung, setzt ihre
/// Bilder wieder zu Pixelpuffern zusammen ([onFrame]) und meldet Beginn und Ende der Verbindung. Eine Verbindung zur Zeit.
final class ScreenShareServer: @unchecked Sendable {
    var onStart: (@Sendable () -> Void)?
    var onEnd: (@Sendable () -> Void)?
    var onFrame: (@Sendable (CVPixelBuffer, Int, CMTime) -> Void)?

    private let path: String
    private let queue = DispatchQueue(label: "eu.threedns.meshup.call.screenshare")
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "ScreenShare")
    // Nur auf [queue].
    private var listener: DispatchSourceRead?
    private var client: DispatchSourceRead?
    private var clientFd: Int32 = -1
    private var reader = ScreenFrameReader()
    private var pool: CVPixelBufferPool?
    private var poolSize = (0, 0)
    private var chunk = [UInt8](repeating: 0, count: 1 << 18)

    init?(directory: URL) {
        guard let path = ScreenShareSocket.path(in: directory) else { return nil }
        self.path = path
    }

    /// Socket öffnen (falls noch nicht offen).
    func listen() {
        queue.async { [self] in
            guard listener == nil else { return }
            unlink(path)
            let fd = socket(AF_UNIX, SOCK_STREAM, 0)
            guard fd >= 0 else { return }
            let bound = ScreenShareSocket.withAddress(path) { bind(fd, $0, $1) } == 0
            guard bound, Darwin.listen(fd, 1) == 0 else {
                log.error("Socket für die Broadcast-Erweiterung: \(errno)")
                Darwin.close(fd)
                return
            }
            _ = fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) | O_NONBLOCK)
            let src = DispatchSource.makeReadSource(fileDescriptor: fd, queue: queue)
            src.setEventHandler { [weak self] in self?.accept(fd) }
            src.setCancelHandler { Darwin.close(fd) }
            listener = src
            src.resume()
        }
    }

    /// Verbindung zur Erweiterung trennen – sie beendet dann die Übertragung. Der Socket bleibt offen.
    func disconnect() {
        queue.async { [self] in dropClient(notify: false) }
    }

    /// Alles zu (Anruf vorbei).
    func close() {
        queue.async { [self] in
            dropClient(notify: false)
            listener?.cancel()
            listener = nil
            unlink(path)
        }
    }

    private func accept(_ fd: Int32) {
        let c = Darwin.accept(fd, nil, nil)
        guard c >= 0 else { return }
        // Eine neue Übertragung ersetzt die alte.
        dropClient(notify: false)
        ScreenShareSocket.noSigPipe(c)
        _ = fcntl(c, F_SETFL, fcntl(c, F_GETFL) | O_NONBLOCK)
        clientFd = c
        reader = ScreenFrameReader()
        let src = DispatchSource.makeReadSource(fileDescriptor: c, queue: queue)
        src.setEventHandler { [weak self] in self?.readClient(c) }
        src.setCancelHandler { Darwin.close(c) }
        client = src
        src.resume()
        onStart?()
    }

    private func readClient(_ fd: Int32) {
        guard fd == clientFd else { return }
        while true {
            let n = chunk.withUnsafeMutableBytes { recv(fd, $0.baseAddress, $0.count, 0) }
            if n > 0 {
                for frame in reader.append(Data(chunk[0..<n])) { deliver(frame.header, frame.planes) }
                if reader.failed {
                    log.error("Unlesbare Bilder von der Broadcast-Erweiterung")
                    dropClient(notify: true)
                    return
                }
            } else if n == 0 || (errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR) {
                // Erweiterung beendet (oder abgestürzt).
                dropClient(notify: true)
                return
            } else {
                return
            }
        }
    }

    private func dropClient(notify: Bool) {
        guard let src = client else { return }
        client = nil
        clientFd = -1
        src.cancel()
        if notify { onEnd?() }
    }

    /// Ebenen (NV12 ohne Auffüllung) in einen Pixelpuffer aus dem Vorrat.
    private func deliver(_ h: ScreenFrameHeader, _ planes: Data) {
        if pool == nil || poolSize != (h.width, h.height) {
            let attributes: [CFString: Any] = [
                kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_420YpCbCr8BiPlanarFullRange,
                kCVPixelBufferWidthKey: h.width,
                kCVPixelBufferHeightKey: h.height,
                kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary,
            ]
            var created: CVPixelBufferPool?
            CVPixelBufferPoolCreate(nil, nil, attributes as CFDictionary, &created)
            pool = created
            poolSize = (h.width, h.height)
        }
        guard let pool else { return }
        var buffer: CVPixelBuffer?
        guard CVPixelBufferPoolCreatePixelBuffer(nil, pool, &buffer) == kCVReturnSuccess, let buffer else { return }
        CVPixelBufferLockBaseAddress(buffer, [])
        planes.withUnsafeBytes { raw in
            guard let src = raw.baseAddress else { return }
            var offset = 0
            for plane in 0..<2 {
                let rows = plane == 0 ? h.height : h.height / 2
                let width = h.width
                guard let dst = CVPixelBufferGetBaseAddressOfPlane(buffer, plane) else { continue }
                let stride = CVPixelBufferGetBytesPerRowOfPlane(buffer, plane)
                for row in 0..<rows {
                    memcpy(dst.advanced(by: row * stride), src.advanced(by: offset), width)
                    offset += width
                }
            }
        }
        CVPixelBufferUnlockBaseAddress(buffer, [])
        onFrame?(buffer, h.rotation, CMTime(value: CMTimeValue(h.timeMs), timescale: 1000))
    }
}
