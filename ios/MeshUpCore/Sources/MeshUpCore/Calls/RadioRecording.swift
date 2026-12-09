import AVFoundation
import Foundation

/// Aufnahme eines Funkspruchs als Sprachnachricht (radio/RadioRecording.kt): PCM (16 kHz mono) → 48 kHz → Opus in CAF mit den
/// Einstellungen der Sprachnachrichten (VoiceAudio.recorderSettings) → Ogg Opus samt Dauer und Wellenform (VoiceAudio.finish).
enum RadioRecording {
    static func encode(_ pcm: [Int16]) -> VoiceAudio.Recording? {
        guard !pcm.isEmpty,
              let inFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: Double(CallAudioFormat.rate), channels: 1, interleaved: true),
              let outFormat = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: VoiceAudio.sampleRate, channels: 1, interleaved: false),
              let converter = AVAudioConverter(from: inFormat, to: outFormat),
              let input = AVAudioPCMBuffer(pcmFormat: inFormat, frameCapacity: AVAudioFrameCount(pcm.count)),
              let samples = input.int16ChannelData?[0] else { return nil }
        pcm.withUnsafeBufferPointer { samples.update(from: $0.baseAddress!, count: pcm.count) }
        input.frameLength = AVAudioFrameCount(pcm.count)
        let capacity = AVAudioFrameCount(Double(pcm.count) * VoiceAudio.sampleRate / Double(CallAudioFormat.rate)) + 4096
        guard let output = AVAudioPCMBuffer(pcmFormat: outFormat, frameCapacity: capacity) else { return nil }
        var fed = false
        var error: NSError?
        let status = converter.convert(to: output, error: &error) { _, state in
            if fed {
                state.pointee = .endOfStream
                return nil
            }
            fed = true
            state.pointee = .haveData
            return input
        }
        guard status != .error, error == nil, output.frameLength > 0 else { return nil }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("radio-\(UUID().uuidString).caf")
        defer { try? FileManager.default.removeItem(at: url) }
        guard write(output, to: url) else { return nil }
        return VoiceAudio.finish(recording: url)
    }

    /// Eigene Funktion: Die Datei ist geschlossen (und vollständig), wenn sie zurückkehrt.
    private static func write(_ buffer: AVAudioPCMBuffer, to url: URL) -> Bool {
        do {
            let file = try AVAudioFile(forWriting: url, settings: VoiceAudio.recorderSettings, commonFormat: .pcmFormatFloat32, interleaved: false)
            try file.write(from: buffer)
            return true
        } catch {
            return false
        }
    }
}
