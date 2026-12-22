#if DEBUG
import AVFoundation
import ImageIO
import MeshUpCore
import UIKit
import UniformTypeIdentifiers

/// Nur für UI-Tests (Debug): `-MeshUpPlaybackTest YES` legt nach der Einrichtung den Kontakt „Ada“ an (PlaybackTestPeer im Kern), der ein
/// Video, Musik, ein GIF und einen Videostatus schickt; die Dateien laden absichtlich langsam. Alles erzeugt die App selbst.
enum PlaybackTestHooks {
    private static let seconds = 20
    private static let size = CGSize(width: 320, height: 180)

    @MainActor
    static func start(_ messenger: Messenger) {
        guard UserDefaults.standard.bool(forKey: "MeshUpPlaybackTest") else { return }
        Task.detached {
            do {
                let media = PlaybackTestPeer.Media(movie: try await movie(), music: try music(), gif: try gif(),
                                                   thumbnail: picture(0).jpegData(compressionQuality: 0.8) ?? Data(),
                                                   width: Int(size.width), height: Int(size.height), durationMs: seconds * 1000)
                try await PlaybackTestPeer(phone: messenger).run(media, pause: 45, every: 1)
            } catch { NSLog("PlaybackTestHooks: %@", "\(error)") }
        }
    }

    private static func temporary(_ ext: String) -> URL { FileManager.default.temporaryDirectory.appendingPathComponent("playback-\(UUID().uuidString).\(ext)") }

    /// Bild Nummer [i]: ein heller Balken wandert – so sieht man das Abspielen.
    private static func picture(_ i: Int, _ size: CGSize = PlaybackTestHooks.size) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            UIColor(red: 0.1, green: 0.3, blue: 0.5, alpha: 1).setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            UIColor.yellow.setFill()
            ctx.fill(CGRect(x: CGFloat(i * 8).truncatingRemainder(dividingBy: size.width), y: size.height / 3, width: 30, height: size.height / 3))
        }
    }

    /// 20 s Stille: 176400 Byte je Sekunde, also 14 Blöcke.
    private static func music() throws -> URL {
        let n = seconds * 176_400
        var d = Data()
        func u32(_ v: Int) { withUnsafeBytes(of: UInt32(v).littleEndian) { d.append(contentsOf: $0) } }
        func u16(_ v: Int) { withUnsafeBytes(of: UInt16(v).littleEndian) { d.append(contentsOf: $0) } }
        d.append(contentsOf: "RIFF".utf8); u32(36 + n)
        d.append(contentsOf: "WAVEfmt ".utf8); u32(16); u16(1); u16(2); u32(44_100); u32(176_400); u16(4); u16(16)
        d.append(contentsOf: "data".utf8); u32(n)
        d.append(Data(count: n))
        let url = temporary("wav")
        try d.write(to: url)
        return url
    }

    private static func gif() throws -> URL {
        let url = temporary("gif")
        guard let out = CGImageDestinationCreateWithURL(url as CFURL, UTType.gif.identifier as CFString, 10, nil) else { throw CocoaError(.fileWriteUnknown) }
        CGImageDestinationSetProperties(out, [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFLoopCount: 0]] as CFDictionary)
        for i in 0..<10 {
            guard let image = picture(i * 2, CGSize(width: 200, height: 200)).cgImage else { continue }
            CGImageDestinationAddImage(out, image, [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFDelayTime: 0.1]] as CFDictionary)
        }
        guard CGImageDestinationFinalize(out) else { throw CocoaError(.fileWriteUnknown) }
        return url
    }

    /// Klein im Bild (5 Bilder je Sekunde, der Simulator kodiert langsam), mit unkomprimiertem Ton – so sind es genug Blöcke; das
    /// Inhaltsverzeichnis steht wie bei AVAssetWriter üblich am Ende.
    private static func movie() async throws -> URL {
        let url = temporary("mov")
        let writer = try AVAssetWriter(outputURL: url, fileType: .mov)
        let video = AVAssetWriterInput(mediaType: .video, outputSettings: [AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: Int(size.width), AVVideoHeightKey: Int(size.height)])
        let adaptor = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: video, sourcePixelBufferAttributes: [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: Int(size.width), kCVPixelBufferHeightKey as String: Int(size.height),
        ])
        let audio = AVAssetWriterInput(mediaType: .audio, outputSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 16,
            AVLinearPCMIsFloatKey: false, AVLinearPCMIsBigEndianKey: false, AVLinearPCMIsNonInterleaved: false,
        ])
        writer.add(video)
        writer.add(audio)
        guard writer.startWriting() else { throw writer.error ?? CocoaError(.fileWriteUnknown) }
        writer.startSession(atSourceTime: .zero)
        for s in 0..<seconds {
            while !audio.isReadyForMoreMediaData { try await Task.sleep(nanoseconds: 5_000_000) }
            if let sample = silence(second: s) { audio.append(sample) }
            for k in 0..<5 {
                while !video.isReadyForMoreMediaData { try await Task.sleep(nanoseconds: 5_000_000) }
                guard let buffer = pixels(picture(s * 5 + k), adaptor.pixelBufferPool) else { continue }
                adaptor.append(buffer, withPresentationTime: CMTime(value: CMTimeValue(s * 5 + k), timescale: 5))
            }
        }
        video.markAsFinished()
        audio.markAsFinished()
        await writer.finishWriting()
        guard writer.status == .completed else { throw writer.error ?? CocoaError(.fileWriteUnknown) }
        return url
    }

    private static func pixels(_ image: UIImage, _ pool: CVPixelBufferPool?) -> CVPixelBuffer? {
        var created: CVPixelBuffer?
        guard let pool, let cg = image.cgImage, CVPixelBufferPoolCreatePixelBuffer(nil, pool, &created) == kCVReturnSuccess, let buffer = created else { return nil }
        CVPixelBufferLockBaseAddress(buffer, [])
        defer { CVPixelBufferUnlockBaseAddress(buffer, []) }
        CGContext(data: CVPixelBufferGetBaseAddress(buffer), width: Int(size.width), height: Int(size.height), bitsPerComponent: 8,
                  bytesPerRow: CVPixelBufferGetBytesPerRow(buffer), space: CGColorSpaceCreateDeviceRGB(),
                  bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue)?.draw(cg, in: CGRect(origin: .zero, size: size))
        return buffer
    }

    private static func silence(second: Int) -> CMSampleBuffer? {
        var asbd = AudioStreamBasicDescription(mSampleRate: 44_100, mFormatID: kAudioFormatLinearPCM,
                                               mFormatFlags: kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked, mBytesPerPacket: 4,
                                               mFramesPerPacket: 1, mBytesPerFrame: 4, mChannelsPerFrame: 2, mBitsPerChannel: 16, mReserved: 0)
        var format: CMAudioFormatDescription?
        CMAudioFormatDescriptionCreate(allocator: nil, asbd: &asbd, layoutSize: 0, layout: nil, magicCookieSize: 0, magicCookie: nil, extensions: nil, formatDescriptionOut: &format)
        var block: CMBlockBuffer?
        CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: 176_400, blockAllocator: nil, customBlockSource: nil, offsetToData: 0,
                                           dataLength: 176_400, flags: kCMBlockBufferAssureMemoryNowFlag, blockBufferOut: &block)
        guard let block, let format else { return nil }
        CMBlockBufferFillDataBytes(with: 0, blockBuffer: block, offsetIntoDestination: 0, dataLength: 176_400)
        var sample: CMSampleBuffer?
        CMAudioSampleBufferCreateReadyWithPacketDescriptions(allocator: nil, dataBuffer: block, formatDescription: format, sampleCount: 44_100,
                                                             presentationTimeStamp: CMTime(value: Int64(second) * 44_100, timescale: 44_100), packetDescriptions: nil,
                                                             sampleBufferOut: &sample)
        return sample
    }
}
#endif
