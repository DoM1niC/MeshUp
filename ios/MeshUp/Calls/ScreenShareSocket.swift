import Darwin
import Foundation
import MeshUpCore

/// Unix-Socket zwischen Broadcast-Erweiterung (ios/ScreenShare/) und App für „Ganzer Bildschirm“: im Ordner der App Group,
/// die App wartet ([ScreenShareServer]), die Erweiterung verbindet sich ([ScreenShareClient]). Liegt in beiden Zielen.
enum ScreenShareSocket {
    /// Pfad des Sockets in [directory]; nil, wenn er für sockaddr_un zu lang wäre (etwa im Simulator).
    static func path(in directory: URL) -> String? {
        let path = directory.appendingPathComponent(ScreenFrameHeader.socketName).path
        return path.utf8.count < MemoryLayout.size(ofValue: sockaddr_un().sun_path) ? path : nil
    }

    /// [body] mit der Adresse von [path].
    static func withAddress<T>(_ path: String, _ body: (UnsafePointer<sockaddr>, socklen_t) -> T) -> T {
        var addr = sockaddr_un()
        addr.sun_family = sa_family_t(AF_UNIX)
        addr.sun_len = UInt8(MemoryLayout<sockaddr_un>.size)
        let bytes = Array(path.utf8)
        withUnsafeMutableBytes(of: &addr.sun_path) { raw in
            raw.copyBytes(from: bytes)
            raw[bytes.count] = 0
        }
        return withUnsafePointer(to: &addr) { p in
            p.withMemoryRebound(to: sockaddr.self, capacity: 1) { body($0, socklen_t(MemoryLayout<sockaddr_un>.size)) }
        }
    }

    /// Kein SIGPIPE beim Schreiben auf eine geschlossene Verbindung (sonst endet der Prozess).
    static func noSigPipe(_ fd: Int32) {
        var on: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &on, socklen_t(MemoryLayout<Int32>.size))
    }
}

/// Seite der Erweiterung: verbinden, Bilder schreiben (blockierend, mit Zeitlimit – hängt die App, verwirft die Erweiterung
/// lieber Bilder), merken, wenn die App trennt („Teilen beenden“, Anruf vorbei).
final class ScreenShareClient: @unchecked Sendable {
    private let path: String
    private let lock = NSLock()
    private var fd: Int32 = -1
    private var source: DispatchSourceRead?
    private let queue = DispatchQueue(label: "eu.threedns.meshup.screenshare.socket")
    /// Die App hat getrennt.
    var onClosed: (@Sendable () -> Void)?

    init?(directory: URL) {
        guard let path = ScreenShareSocket.path(in: directory) else { return nil }
        self.path = path
    }

    /// Verbinden; false, wenn die App nicht wartet (kein Videoanruf).
    func connect() -> Bool {
        let s = socket(AF_UNIX, SOCK_STREAM, 0)
        guard s >= 0 else { return false }
        let ok = ScreenShareSocket.withAddress(path) { Darwin.connect(s, $0, $1) } == 0
        guard ok else {
            Darwin.close(s)
            return false
        }
        ScreenShareSocket.noSigPipe(s)
        var timeout = timeval(tv_sec: 1, tv_usec: 0)
        setsockopt(s, SOL_SOCKET, SO_SNDTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size))
        // Die App schickt nichts; lesbar wird der Socket erst, wenn sie trennt.
        let src = DispatchSource.makeReadSource(fileDescriptor: s, queue: queue)
        src.setEventHandler { [weak self] in
            var byte: UInt8 = 0
            if recv(s, &byte, 1, MSG_DONTWAIT) <= 0 { self?.closed() }
        }
        src.setCancelHandler { Darwin.close(s) }
        lock.withLock {
            fd = s
            source = src
        }
        src.resume()
        return true
    }

    /// Kopf und Ebenen eines Bildes; false, wenn die Verbindung weg ist.
    @discardableResult
    func send(_ data: Data) -> Bool {
        let s = lock.withLock { fd }
        guard s >= 0 else { return false }
        let ok = data.withUnsafeBytes { raw -> Bool in
            guard var p = raw.baseAddress else { return false }
            var left = raw.count
            while left > 0 {
                let n = Darwin.send(s, p, left, 0)
                if n <= 0 { return false }
                p = p.advanced(by: n)
                left -= n
            }
            return true
        }
        if !ok { closed() }
        return ok
    }

    func close() {
        let src = lock.withLock { () -> DispatchSourceRead? in
            let s = source
            source = nil
            fd = -1
            return s
        }
        src?.cancel()
    }

    private func closed() {
        let wasOpen = lock.withLock { fd >= 0 }
        close()
        if wasOpen { onClosed?() }
    }
}
