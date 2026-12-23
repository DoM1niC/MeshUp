import AVFoundation
import Foundation

/// Sprachnachrichten mit Core Audio: Ogg Opus zum Abspielen als CAF ablegen, dekodieren und die Wellenform daraus rechnen
/// (wie audio/VoiceAnalyzer.kt der App), Aufnahmen (CAF mit Opus) zu Ogg umverpacken.
public enum VoiceAudio {
    /// Mono, 48 kHz, Opus mit 16 kbit/s – wie VoiceRecorder.kt.
    public static let sampleRate = 48_000.0
    public static let bitRate = 16_000
    /// Kürzeste Aufnahme, die gesendet wird.
    public static let minDurationMs = 700
    /// Längste Aufnahme (VoiceLimits.MAX_MS) und Warnung kurz davor.
    public static let maxDurationMs = 30 * 60_000
    public static let warnBeforeMs = 15_000
    /// Größte Tondatei einer Aufnahme.
    public static let maxFileBytes = 6 * 1024 * 1024
    /// Im Umschlag höchstens (MediaFiles.MAX_VOICE_BYTES) – darüber als Datei; beim Empfänger zugleich die Grenze für „Sprachnachricht im Umschlag“.
    public static let maxInlineBytes = 680 * 1024
    /// „Einmal anhören“ im Umschlag: darüber als Datei (samt Hülle muss es in einen Umschlag passen).
    public static let maxOnceInlineBytes = 560 * 1024
    /// Ohne Dateien (anonyme Gruppen): so lange passt eine Aufnahme sicher in einen Umschlag (VoiceLimits.INLINE_MS).
    public static let inlineDurationMs = 3 * 60_000
    /// Empfangene Sprachnachricht als Datei: höchstens so groß und so lang (VoiceLimits).
    public static let maxReceivedFileBytes: Int64 = 16 * 1024 * 1024
    public static let maxReceivedMs = 3 * 3600_000
    public static let mime = "audio/ogg"

    /// Einstellungen für AVAudioRecorder bzw. AVAudioFile: CAF mit Opus, mono, 48 kHz, 16 kbit/s.
    public static var recorderSettings: [String: Any] {
        [AVFormatIDKey: kAudioFormatOpus, AVSampleRateKey: sampleRate, AVNumberOfChannelsKey: 1, AVEncoderBitRateKey: bitRate]
    }

    /// Ist dieses Datei-Angebot eine Sprachnachricht (VoiceLimits.isVoiceFile)?
    public static func isVoiceFile(mime: String, size: Int64, audioDurationMs: Int, inlineAudio: Bool) -> Bool {
        !inlineAudio && audioDurationMs > 0 && mime.hasPrefix("audio/") && (1...maxReceivedFileBytes).contains(size)
    }

    /// Dateiname für ältere Versionen, die nur die Datei sehen: Sprachnachricht_yyyyMMdd_HHmm.ogg.
    public static func fileName(at date: Date = Date()) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyyMMdd_HHmm"
        return "Sprachnachricht_\(f.string(from: date)).ogg"
    }

    /// Ogg Opus → CAF-Datei unter [url] (zum Abspielen mit AVAudioPlayer). false, wenn es kein lesbares Ogg Opus ist.
    @discardableResult
    public static func writePlayable(ogg: Data, to url: URL) -> Bool {
        guard let caf = CafOpus.fromOgg(ogg) else { return false }
        do {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try caf.write(to: url, options: .atomic)
            return true
        } catch {
            return false
        }
    }

    /// Spitzen je 50-ms-Fenster aus einer abspielbaren Datei (CAF mit Opus, auch andere Formate, die Core Audio kennt).
    public static func frames(of url: URL) -> [Float]? {
        guard let file = try? AVAudioFile(forReading: url) else { return nil }
        let format = file.processingFormat
        var meter = VoiceWaveform.FrameMeter(sampleRate: Int(format.sampleRate), channels: Int(format.channelCount))
        let chunk: AVAudioFrameCount = 48_000
        guard let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: chunk) else { return nil }
        let maxFrames = AVAudioFramePosition(Double(maxReceivedMs) / 1000 * format.sampleRate)
        while file.framePosition < file.length && file.framePosition < maxFrames {
            do {
                try file.read(into: buffer, frameCount: chunk)
            } catch {
                break
            }
            guard buffer.frameLength > 0, let data = buffer.floatChannelData else { break }
            let channels = Int(format.channelCount)
            for i in 0..<Int(buffer.frameLength) {
                for c in 0..<channels { meter.add(data[c][i]) }
            }
        }
        return meter.result
    }

    /// Wellenform (64 Balken) aus einer Ogg-Opus-Tondatei; nil, wenn sie sich nicht dekodieren lässt.
    public static func waveform(ogg: Data) -> Data? {
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("wave-\(UUID().uuidString).caf")
        defer { try? FileManager.default.removeItem(at: tmp) }
        guard writePlayable(ogg: ogg, to: tmp), let frames = frames(of: tmp), !frames.isEmpty else { return nil }
        return VoiceWaveform.fromFrames(frames)
    }

    /// Aufnahme fertig: CAF mit Opus → Ogg Opus samt Dauer und Wellenform.
    public struct Recording: Sendable {
        public var ogg: Data
        public var durationMs: Int
        public var waveform: Data
    }

    public static func finish(recording url: URL) -> Recording? {
        guard let caf = try? Data(contentsOf: url), let stream = CafOpus.parse(caf), !stream.packets.isEmpty else { return nil }
        let ogg = OggOpus.write(stream)
        let frames = Self.frames(of: url) ?? []
        return Recording(ogg: ogg, durationMs: stream.durationMs, waveform: VoiceWaveform.fromFrames(frames))
    }
}
