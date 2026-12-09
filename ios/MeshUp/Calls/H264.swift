import CoreMedia
import Foundation
import os
import VideoToolbox

/// H.264 wie die App (VideoCodec.kt): Baseline, ohne B-Bilder, Echtzeit, Schlüsselbild spätestens alle 2 s. Auf der Leitung
/// Annex B (Startcodes); SPS/PPS gehen mit jedem Schlüsselbild als „config“ mit.
final class H264Encoder: @unchecked Sendable {
    /// Ein kodiertes Bild: Annex B, Schlüsselbild?, bei Schlüsselbildern SPS/PPS mit Startcodes.
    typealias Output = @Sendable (_ data: Data, _ keyframe: Bool, _ config: Data?) -> Void

    let width: Int
    let height: Int
    let fps: Int
    private let session: VTCompressionSession
    private let lock = OSAllocatedUnfairLock()
    private var bitrate: Int
    private static let startCode = Data([0, 0, 0, 1])

    init?(width: Int, height: Int, fps: Int, bitrate: Int) {
        self.width = width
        self.height = height
        self.fps = fps
        self.bitrate = bitrate
        var created: VTCompressionSession?
        // Erst mit Ratenregelung für geringe Verzögerung, sonst schlicht.
        let lowLatency = [kVTVideoEncoderSpecification_EnableLowLatencyRateControl: true] as CFDictionary
        var status = VTCompressionSessionCreate(allocator: nil, width: Int32(width), height: Int32(height), codecType: kCMVideoCodecType_H264,
                                                encoderSpecification: lowLatency, imageBufferAttributes: nil, compressedDataAllocator: nil,
                                                outputCallback: nil, refcon: nil, compressionSessionOut: &created)
        if status != noErr || created == nil {
            status = VTCompressionSessionCreate(allocator: nil, width: Int32(width), height: Int32(height), codecType: kCMVideoCodecType_H264,
                                                encoderSpecification: nil, imageBufferAttributes: nil, compressedDataAllocator: nil,
                                                outputCallback: nil, refcon: nil, compressionSessionOut: &created)
        }
        guard status == noErr, let created else { return nil }
        session = created
        let set = { (key: CFString, value: CFTypeRef) in _ = VTSessionSetProperty(created, key: key, value: value) }
        set(kVTCompressionPropertyKey_RealTime, kCFBooleanTrue)
        set(kVTCompressionPropertyKey_ProfileLevel, kVTProfileLevel_H264_ConstrainedBaseline_AutoLevel)
        set(kVTCompressionPropertyKey_AllowFrameReordering, kCFBooleanFalse)
        set(kVTCompressionPropertyKey_MaxKeyFrameInterval, NSNumber(value: fps * 2))
        set(kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, NSNumber(value: 2))
        set(kVTCompressionPropertyKey_ExpectedFrameRate, NSNumber(value: fps))
        set(kVTCompressionPropertyKey_AverageBitRate, NSNumber(value: bitrate))
        VTCompressionSessionPrepareToEncodeFrames(created)
    }

    deinit {
        VTCompressionSessionInvalidate(session)
    }

    func setBitrate(_ value: Int) {
        let changed = lock.withLockUnchecked { () -> Bool in
            guard value != bitrate else { return false }
            bitrate = value
            return true
        }
        if changed { VTSessionSetProperty(session, key: kVTCompressionPropertyKey_AverageBitRate, value: NSNumber(value: value)) }
    }

    /// Ein Kamerabild kodieren; fertig geht es an [output] (VideoToolbox-Thread).
    func encode(_ image: CVPixelBuffer, time: CMTime, forceKeyframe: Bool, output: @escaping Output) {
        let options = forceKeyframe ? [kVTEncodeFrameOptionKey_ForceKeyFrame: true] as CFDictionary : nil
        VTCompressionSessionEncodeFrame(session, imageBuffer: image, presentationTimeStamp: time, duration: .invalid, frameProperties: options,
                                        infoFlagsOut: nil) { status, _, sample in
            guard status == noErr, let sample, let (data, keyframe, config) = H264Encoder.annexB(sample) else { return }
            output(data, keyframe, config)
        }
    }

    /// AVCC (Längen vor jeder NAL-Einheit) → Annex B; bei Schlüsselbildern SPS/PPS aus der Formatbeschreibung.
    private static func annexB(_ sample: CMSampleBuffer) -> (Data, Bool, Data?)? {
        guard let block = CMSampleBufferGetDataBuffer(sample) else { return nil }
        var notSync = false
        if let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]],
           let first = attachments.first {
            notSync = first[kCMSampleAttachmentKey_NotSync] as? Bool ?? false
        }
        let keyframe = !notSync
        var length = 0
        var pointer: UnsafeMutablePointer<CChar>?
        guard CMBlockBufferGetDataPointer(block, atOffset: 0, lengthAtOffsetOut: nil, totalLengthOut: &length, dataPointerOut: &pointer) == noErr,
              let pointer else { return nil }
        var headerLength: Int32 = 4
        var config: Data?
        if let format = CMSampleBufferGetFormatDescription(sample) {
            var count = 0
            CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: 0, parameterSetPointerOut: nil, parameterSetSizeOut: nil,
                                                               parameterSetCountOut: &count, nalUnitHeaderLengthOut: &headerLength)
            if keyframe {
                var sets = Data()
                for i in 0..<count {
                    var p: UnsafePointer<UInt8>?
                    var size = 0
                    if CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, parameterSetIndex: i, parameterSetPointerOut: &p, parameterSetSizeOut: &size,
                                                                          parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil) == noErr, let p {
                        sets.append(startCode)
                        sets.append(p, count: size)
                    }
                }
                config = sets.isEmpty ? nil : sets
            }
        }
        let n = Int(headerLength)
        var out = Data(capacity: length + 16)
        var offset = 0
        pointer.withMemoryRebound(to: UInt8.self, capacity: length) { bytes in
            while offset + n <= length {
                var size = 0
                for i in 0..<n { size = size << 8 | Int(bytes[offset + i]) }
                offset += n
                guard size > 0, offset + size <= length else { break }
                out.append(startCode)
                out.append(bytes + offset, count: size)
                offset += size
            }
        }
        return out.isEmpty ? nil : (out, keyframe, config)
    }
}

/// Bilder der Gegenseite für AVSampleBufferDisplayLayer: Annex B → AVCC, SPS/PPS → Formatbeschreibung. Der Layer dekodiert selbst.
enum H264Samples {
    /// NAL-Einheiten zwischen Startcodes (00 00 01 bzw. 00 00 00 01).
    static func units(_ data: Data) -> [Data] {
        var units = [Data]()
        let bytes = [UInt8](data)
        var i = 0
        var start = -1
        while i + 2 < bytes.count {
            if bytes[i] == 0, bytes[i + 1] == 0, bytes[i + 2] == 1 {
                if start >= 0 {
                    var end = i
                    while end > start, bytes[end - 1] == 0 { end -= 1 }
                    if end > start { units.append(Data(bytes[start..<end])) }
                }
                i += 3
                start = i
            } else {
                i += 1
            }
        }
        if start >= 0, start < bytes.count { units.append(Data(bytes[start...])) }
        return units
    }

    /// Formatbeschreibung aus SPS (NAL-Typ 7) und PPS (Typ 8); nil = keine vollständigen Parameter.
    static func format(_ units: [Data]) -> CMVideoFormatDescription? {
        guard let sps = units.first(where: { ($0.first ?? 0) & 0x1f == 7 }), let pps = units.first(where: { ($0.first ?? 0) & 0x1f == 8 }) else { return nil }
        var format: CMVideoFormatDescription?
        let status = sps.withUnsafeBytes { s in
            pps.withUnsafeBytes { p in
                let pointers = [s.bindMemory(to: UInt8.self).baseAddress!, p.bindMemory(to: UInt8.self).baseAddress!]
                let sizes = [sps.count, pps.count]
                return CMVideoFormatDescriptionCreateFromH264ParameterSets(allocator: nil, parameterSetCount: 2, parameterSetPointers: pointers,
                                                                           parameterSetSizes: sizes, nalUnitHeaderLength: 4, formatDescriptionOut: &format)
            }
        }
        return status == noErr ? format : nil
    }

    /// Ein Bild (ohne SPS/PPS/AUD) als sofort anzuzeigendes Sample.
    static func sample(_ units: [Data], format: CMVideoFormatDescription) -> CMSampleBuffer? {
        var avcc = Data()
        for u in units {
            let type = (u.first ?? 0) & 0x1f
            guard type != 7, type != 8, type != 9 else { continue }
            var size = UInt32(u.count).bigEndian
            avcc.append(Data(bytes: &size, count: 4))
            avcc.append(u)
        }
        guard !avcc.isEmpty else { return nil }
        var block: CMBlockBuffer?
        guard CMBlockBufferCreateWithMemoryBlock(allocator: nil, memoryBlock: nil, blockLength: avcc.count, blockAllocator: nil, customBlockSource: nil,
                                                 offsetToData: 0, dataLength: avcc.count, flags: kCMBlockBufferAssureMemoryNowFlag,
                                                 blockBufferOut: &block) == noErr, let block else { return nil }
        let copied = avcc.withUnsafeBytes { CMBlockBufferReplaceDataBytes(with: $0.baseAddress!, blockBuffer: block, offsetIntoDestination: 0, dataLength: avcc.count) }
        guard copied == noErr else { return nil }
        var sample: CMSampleBuffer?
        var size = avcc.count
        guard CMSampleBufferCreateReady(allocator: nil, dataBuffer: block, formatDescription: format, sampleCount: 1, sampleTimingEntryCount: 0,
                                        sampleTimingArray: nil, sampleSizeEntryCount: 1, sampleSizeArray: &size, sampleBufferOut: &sample) == noErr,
              let sample else { return nil }
        if let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: true), CFArrayGetCount(attachments) > 0 {
            let dict = unsafeBitCast(CFArrayGetValueAtIndex(attachments, 0), to: CFMutableDictionary.self)
            CFDictionarySetValue(dict, Unmanaged.passUnretained(kCMSampleAttachmentKey_DisplayImmediately).toOpaque(),
                                 Unmanaged.passUnretained(kCFBooleanTrue).toOpaque())
        }
        return sample
    }
}
