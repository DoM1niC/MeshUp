import Foundation

/// Wellenform einer Sprachnachricht – bitgleich mit audio/VoiceWaveform.kt der App und desktop/src/renderer/voicewave.js.
///
/// Grundlage sind Spitzen (0…1) je Zeitfenster von [frameMs] ms. Daraus werden [bars] Balken mit je einem Byte (0…255):
/// Pegel in dB, je Balken das Mittel seiner Fenster (bei kurzen Aufnahmen interpoliert), Rauschboden (15. Perzentil, 20…42 dB
/// unter der lautesten Stelle) abziehen, normieren und mit [curve] spreizen. Ist alles leiser als [silenceDb], bleibt sie flach.
public enum VoiceWaveform {
    public static let bars = 64
    public static let frameMs = 50
    public static let legacyBars = 48

    static let minDb = -80.0
    static let silenceDb = -54.0
    static let floorPercentile = 0.15
    static let minRangeDb = 20.0
    static let maxRangeDb = 42.0
    static let curve = 1.45

    /// Spitzen (0…1) je Zeitfenster → [count] Balken (0…255).
    public static func fromFrames(_ frames: [Float], bars count: Int = bars) -> Data {
        let n = frames.count
        guard n > 0, count > 0 else { return Data(count: max(count, 0)) }
        let db = frames.map { toDb(Double($0)) }
        let values = (0..<count).map { i -> Double in
            if n >= count {
                let from = i * n / count
                let to = max(from + 1, (i + 1) * n / count)
                var sum = 0.0
                for k in from..<to { sum += db[k] }
                return sum / Double(to - from)
            }
            let p = min(max((Double(i) + 0.5) * Double(n) / Double(count) - 0.5, 0), Double(n - 1))
            let lo = Int(p)
            let hi = min(lo + 1, n - 1)
            return db[lo] + (db[hi] - db[lo]) * (p - Double(lo))
        }
        let top = values.max() ?? minDb
        if top < silenceDb { return Data(count: count) }
        let floorAt = db.sorted()[Int(floorPercentile * Double(n - 1))]
        let range = min(max(top - floorAt, minRangeDb), maxRangeDb)
        let floor = top - range
        return Data(values.map { v -> UInt8 in
            let x = min(max((v - floor) / range, 0), 1)
            return UInt8(clamping: Int((pow(x, curve) * 255 + 0.5).rounded(.down)))
        })
    }

    /// Muss die Wellenform aus der Tondatei neu berechnet werden? Ja, wenn sie fehlt, nur Nullen enthält oder im alten Format ist.
    public static func needsAnalysis(_ waveform: Data?) -> Bool {
        guard let waveform, !waveform.isEmpty else { return true }
        return waveform.count == legacyBars || waveform.allSatisfy { $0 == 0 }
    }

    /// Altes Format (Spitze −50…0 dB, Maximum je Balken) in die neue Darstellung.
    public static func fromLegacy(_ waveform: Data) -> Data {
        fromFrames(waveform.map { v in v == 0 ? 0 : Float(pow(10.0, (Double(v) / 255.0 * 50 - 50) / 20)) })
    }

    /// Höhen 0…1 für die Anzeige; ohne brauchbare Wellenform flach. Die Spitze steht immer auf voller Höhe.
    public static func forDisplay(_ waveform: Data?) -> [Float] {
        guard let waveform, !waveform.isEmpty, !waveform.allSatisfy({ $0 == 0 }) else { return [Float](repeating: 0, count: bars) }
        let bytes = waveform.count == legacyBars ? fromLegacy(waveform) : waveform
        let peak = Float(max(1, bytes.max() ?? 1))
        return bytes.map { Float($0) / peak }
    }

    /// [levels] auf [count] Balken: beim Verkleinern gewichtet mitteln, beim Vergrößern interpolieren.
    public static func resample(_ levels: [Float], to count: Int) -> [Float] {
        let n = levels.count
        guard count > 0 else { return [] }
        guard n > 0 else { return [Float](repeating: 0, count: count) }
        if n == count { return levels }
        return (0..<count).map { j -> Float in
            let a = Double(j) * Double(n) / Double(count)
            let b = Double(j + 1) * Double(n) / Double(count)
            if b - a <= 1 {
                let p = min(max((Double(j) + 0.5) * Double(n) / Double(count) - 0.5, 0), Double(n - 1))
                let lo = Int(p)
                let hi = min(lo + 1, n - 1)
                return Float(Double(levels[lo]) + Double(levels[hi] - levels[lo]) * (p - Double(lo)))
            }
            var total = 0.0
            var weight = 0.0
            var i = Int(a)
            while Double(i) < b && i < n {
                let w = min(b, Double(i) + 1) - max(a, Double(i))
                total += Double(levels[i]) * w
                weight += w
                i += 1
            }
            return Float(total / weight)
        }
    }

    /// Pegel während der Aufnahme: Spitze 0…1 → Höhe 0…1 (−56…−2 dBFS, gespreizt).
    public static func liveLevel(_ peak: Float) -> Float {
        guard peak > 0 else { return 0 }
        let db = 20 * log10(Double(peak))
        let x = min(max((db - -56.0) / (-2.0 - -56.0), 0), 1)
        return Float(pow(x, 1.6))
    }

    static func toDb(_ a: Double) -> Double { a > 0 ? max(minDb, 20 * log10(a)) : minDb }

    /// Spitzen je [frameMs]-Fenster aus PCM (verschränkte Kanäle); ein angefangenes Fenster am Ende zählt ab der Hälfte.
    public struct FrameMeter {
        private var perFrame = 1
        private var channels = 1
        private var frames = [Float]()
        private var peak: Float = 0
        private var count = 0
        private var channel = 0

        public init(sampleRate: Int, channels: Int = 1) {
            setFormat(sampleRate: sampleRate, channels: channels)
        }

        public mutating func setFormat(sampleRate: Int, channels: Int) {
            perFrame = max(1, sampleRate * VoiceWaveform.frameMs / 1000)
            self.channels = max(1, channels)
            channel = 0
        }

        public mutating func add(_ sample: Float) {
            let a = abs(sample)
            if a > peak { peak = a }
            channel += 1
            if channel >= channels {
                channel = 0
                count += 1
                if count >= perFrame {
                    frames.append(peak)
                    peak = 0
                    count = 0
                }
            }
        }

        public mutating func add<S: Sequence>(_ samples: S) where S.Element == Float {
            for s in samples { add(s) }
        }

        public var result: [Float] { count * 2 >= perFrame ? frames + [peak] : frames }
    }
}
