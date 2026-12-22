#if DEBUG
import AVFoundation
import UIKit

/// Nur für UI-Tests (Debug): Mediathek und Kamera lassen sich im Simulator nicht verlässlich bedienen. Mit
/// `-MeshUpStatusTestPhotos N` zeigt der Status-Reiter „Testfotos“ (N erzeugte Fotos: eins geht in den Editor, ab zwei in die
/// Collage), mit `-MeshUpStatusTestVideo YES` „Testvideo“ – hochkant wie eine Kameraaufnahme: quer gespeichert und über die
/// Drehung der Spur aufgerichtet, oben ein roter, links ein blauer Streifen (zeigt, ob Ebenen aufrecht eingebrannt werden). Klein
/// gehalten (640 × 360, 15 Bilder je Sekunde): der Simulator kodiert nur langsam.
enum StatusTestHooks {
    static var photos: Int { min(UserDefaults.standard.integer(forKey: "MeshUpStatusTestPhotos"), 6) }
    static var video: Bool { UserDefaults.standard.bool(forKey: "MeshUpStatusTestVideo") }

    /// Foto Nummer i (1200 × 1600): eigene Farbe, die Nummer groß in der Mitte, oben ein weißer Streifen.
    static func photo(_ i: Int) -> Data {
        let size = CGSize(width: 1200, height: 1600)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let image = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            UIColor(hue: CGFloat(i) / 6, saturation: 0.6, brightness: 0.8, alpha: 1).setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            UIColor.white.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: size.width, height: 120))
            let text = "\(i + 1)" as NSString
            let attributes: [NSAttributedString.Key: Any] = [.font: UIFont.systemFont(ofSize: 600, weight: .bold), .foregroundColor: UIColor.white]
            let box = text.size(withAttributes: attributes)
            text.draw(at: CGPoint(x: (size.width - box.width) / 2, y: (size.height - box.height) / 2), withAttributes: attributes)
        }
        return image.jpegData(compressionQuality: 0.9) ?? Data()
    }

    /// Zwei Sekunden Video, gespeichert 640 × 360 mit 90°-Drehung (angezeigt 360 × 640).
    static func makeVideo() async throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("testvideo-\(UUID().uuidString).mov")
        let failed = NSError(domain: "StatusTestHooks", code: 1)
        let writer = try AVAssetWriter(outputURL: url, fileType: .mov)
        let input = AVAssetWriterInput(mediaType: .video, outputSettings: [AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: 640, AVVideoHeightKey: 360])
        // Wie das iPhone hochkant: angezeigt (x, y) = (360 − y, x) des gespeicherten Bilds.
        input.transform = CGAffineTransform(a: 0, b: 1, c: -1, d: 0, tx: 360, ty: 0)
        input.expectsMediaDataInRealTime = false
        let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: 640,
            kCVPixelBufferHeightKey as String: 360,
        ])
        writer.add(input)
        guard writer.startWriting() else { throw writer.error ?? failed }
        writer.startSession(atSourceTime: .zero)
        for frame in 0..<30 {
            while !input.isReadyForMoreMediaData { try await Task.sleep(nanoseconds: 10_000_000) }
            guard let pool = adaptor.pixelBufferPool else { throw failed }
            var created: CVPixelBuffer?
            CVPixelBufferPoolCreatePixelBuffer(nil, pool, &created)
            guard let buffer = created else { throw failed }
            CVPixelBufferLockBaseAddress(buffer, [])
            if let ctx = CGContext(data: CVPixelBufferGetBaseAddress(buffer), width: 640, height: 360, bitsPerComponent: 8,
                                   bytesPerRow: CVPixelBufferGetBytesPerRow(buffer), space: CGColorSpaceCreateDeviceRGB(),
                                   bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) {
                // CGContext zählt y von unten: gespeichert links = angezeigt oben (rot), gespeichert unten = angezeigt links (blau).
                ctx.setFillColor(UIColor.darkGray.cgColor)
                ctx.fill(CGRect(x: 0, y: 0, width: 640, height: 360))
                ctx.setFillColor(UIColor.red.cgColor)
                ctx.fill(CGRect(x: 0, y: 0, width: 60, height: 360))
                ctx.setFillColor(UIColor.blue.cgColor)
                ctx.fill(CGRect(x: 0, y: 0, width: 640, height: 60))
                // Ein wandernder heller Block, damit man das Abspielen sieht.
                ctx.setFillColor(UIColor.yellow.cgColor)
                ctx.fill(CGRect(x: 100 + CGFloat(frame) * 12, y: 150, width: 60, height: 60))
            }
            CVPixelBufferUnlockBaseAddress(buffer, [])
            guard adaptor.append(buffer, withPresentationTime: CMTime(value: CMTimeValue(frame), timescale: 15)) else { throw writer.error ?? failed }
        }
        input.markAsFinished()
        await writer.finishWriting()
        guard writer.status == .completed else { throw writer.error ?? failed }
        return url
    }
}
#endif
