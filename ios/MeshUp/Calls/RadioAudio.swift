import AVFoundation
import MeshUpCore
import os

/// Mikrofon und Lautsprecher des Funkgeräts (radio/RadioAudio.kt): Aufnahme über eine eigene AVAudioEngine (nur Eingang,
/// 16 kHz mono → [RadioMedia.captured]), Wiedergabe über eine zweite (nur Ausgang, aus [RadioMedia.render]) – so ist das
/// Mikrofon nur beim Sprechen offen. Ton über den Lautsprecher wie bei einem Funkgerät (Kopfhörer und Bluetooth übernehmen),
/// andere Wiedergabe wird leiser. Dazu die kurzen Töne: Empfang beginnt, „Roger“ am Ende, „belegt“.
final class RadioAudio: RadioAudioDevice, @unchecked Sendable {
    private static let rate = Double(CallAudioFormat.rate)
    private static let maxFrames = 4096

    private let media: RadioMedia
    private let queue = DispatchQueue(label: "eu.threedns.meshup.radio-audio")
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "RadioAudio")
    private let lock = OSAllocatedUnfairLock()

    // Nur auf [queue].
    private var captureEngine: AVAudioEngine?
    private var playEngine: AVAudioEngine?
    private var playing = false
    private var sessionActive = false
    private var stopWork: DispatchWorkItem?

    // Unter [lock] bzw. im Audio-Thread.
    private let scratch = UnsafeMutablePointer<Int16>.allocate(capacity: RadioAudio.maxFrames)
    private var tone = [Float]()
    private var tonePos = 0

    init(media: RadioMedia) {
        self.media = media
    }

    deinit {
        scratch.deallocate()
    }

    // ---------------------------------------------------------------- RadioAudioDevice

    func startCapture() -> Bool {
        guard AVAudioApplication.shared.recordPermission == .granted else { return false }
        return queue.sync {
            stopPlayEngine()
            activateSession()
            let engine = AVAudioEngine()
            let input = engine.inputNode
            let inFormat = input.outputFormat(forBus: 0)
            guard inFormat.sampleRate > 0,
                  let target = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: RadioAudio.rate, channels: 1, interleaved: true),
                  let converter = AVAudioConverter(from: inFormat, to: target) else {
                deactivateIfIdle()
                return false
            }
            converter.downmix = true
            let media = self.media
            input.installTap(onBus: 0, bufferSize: 1024, format: inFormat) { buffer, _ in
                RadioAudio.capture(buffer, converter: converter, target: target, media: media)
            }
            do {
                engine.prepare()
                try engine.start()
            } catch {
                log.error("Funk-Mikrofon startet nicht: \(error.localizedDescription, privacy: .public)")
                input.removeTap(onBus: 0)
                deactivateIfIdle()
                return false
            }
            captureEngine = engine
            return true
        }
    }

    func stopCapture() {
        queue.sync {
            guard let engine = captureEngine else { return }
            engine.stop()
            engine.inputNode.removeTap(onBus: 0)
            captureEngine = nil
            deactivateIfIdle()
        }
    }

    func startPlayback() {
        queue.async {
            self.playing = true
            self.stopWork?.cancel()
            self.ensurePlayEngine()
        }
    }

    func stopPlayback() {
        queue.async {
            self.playing = false
            self.scheduleStop()
        }
    }

    func chirp(start: Bool) {
        // Beginn: ein kurzer hoher Ton; Ende („Roger“): zwei Töne, der zweite tiefer.
        play(start ? RadioAudio.tone(hz: 1400, ms: 70, level: 0.18) : RadioAudio.tone(hz: 1200, ms: 60, level: 0.16) + RadioAudio.silence(ms: 40) + RadioAudio.tone(hz: 900, ms: 80, level: 0.16))
    }

    func busyTone() {
        play(RadioAudio.tone(hz: 480, ms: 90, level: 0.2) + RadioAudio.silence(ms: 60) + RadioAudio.tone(hz: 480, ms: 90, level: 0.2))
    }

    // ---------------------------------------------------------------- Wiedergabe

    private func play(_ samples: [Float]) {
        lock.withLockUnchecked {
            tone = samples
            tonePos = 0
        }
        queue.async {
            self.stopWork?.cancel()
            self.ensurePlayEngine()
            self.scheduleStop()
        }
    }

    private func ensurePlayEngine() {
        guard playEngine == nil, captureEngine == nil else { return }
        activateSession()
        let engine = AVAudioEngine()
        guard let format = AVAudioFormat(standardFormatWithSampleRate: RadioAudio.rate, channels: 1) else { return }
        let node = AVAudioSourceNode(format: format) { [unowned self] _, _, frameCount, list -> OSStatus in
            self.render(Int(frameCount), list)
            return noErr
        }
        engine.attach(node)
        engine.connect(node, to: engine.mainMixerNode, format: format)
        do {
            engine.prepare()
            try engine.start()
            playEngine = engine
        } catch {
            log.error("Funk-Wiedergabe startet nicht: \(error.localizedDescription, privacy: .public)")
            deactivateIfIdle()
        }
    }

    /// Nicht mehr gebraucht (keine Wiedergabe, Ton ausgeklungen): Engine aus, Audio-Sitzung frei.
    private func scheduleStop() {
        stopWork?.cancel()
        let left = lock.withLockUnchecked { max(0, tone.count - tonePos) }
        let work = DispatchWorkItem { [weak self] in
            guard let self, !self.playing else { return }
            self.stopPlayEngine()
            self.deactivateIfIdle()
        }
        stopWork = work
        queue.asyncAfter(deadline: .now() + Double(left) / RadioAudio.rate + 0.3, execute: work)
    }

    private func stopPlayEngine() {
        playEngine?.stop()
        playEngine = nil
    }

    private func activateSession() {
        guard !sessionActive else { return }
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetoothHFP, .allowBluetoothA2DP, .duckOthers])
            try session.setActive(true)
            sessionActive = true
            Task { @MainActor in SoundSources.shared.radio = true }
        } catch {
            log.error("Audio-Sitzung für Funk: \(error.localizedDescription, privacy: .public)")
        }
    }

    private func deactivateIfIdle() {
        guard sessionActive, captureEngine == nil, playEngine == nil else { return }
        sessionActive = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        Task { @MainActor in SoundSources.shared.radio = false }
    }

    // ---------------------------------------------------------------- Echtzeit

    private static func capture(_ buffer: AVAudioPCMBuffer, converter: AVAudioConverter, target: AVAudioFormat, media: RadioMedia) {
        let capacity = AVAudioFrameCount(Double(buffer.frameLength) * target.sampleRate / buffer.format.sampleRate) + 32
        guard let out = AVAudioPCMBuffer(pcmFormat: target, frameCapacity: capacity) else { return }
        var fed = false
        var error: NSError?
        converter.convert(to: out, error: &error) { _, status in
            if fed {
                status.pointee = .noDataNow
                return nil
            }
            fed = true
            status.pointee = .haveData
            return buffer
        }
        guard error == nil, out.frameLength > 0, let samples = out.int16ChannelData?[0] else { return }
        media.captured(UnsafeBufferPointer(start: samples, count: Int(out.frameLength)))
    }

    private func render(_ frames: Int, _ list: UnsafeMutablePointer<AudioBufferList>) {
        let buffers = UnsafeMutableAudioBufferListPointer(list)
        guard let data = buffers.first?.mData else { return }
        let out = data.assumingMemoryBound(to: Float.self)
        var done = 0
        while done < frames {
            let n = min(frames - done, RadioAudio.maxFrames)
            media.render(into: UnsafeMutableBufferPointer(start: scratch, count: n))
            for i in 0..<n { out[done + i] = Float(scratch[i]) / 32768 }
            done += n
        }
        lock.withLockUnchecked {
            guard tonePos < tone.count else { return }
            let n = min(frames, tone.count - tonePos)
            for i in 0..<n { out[i] += tone[tonePos + i] }
            tonePos += n
        }
    }

    // ---------------------------------------------------------------- Töne

    private static func tone(hz: Double, ms: Int, level: Float) -> [Float] {
        let count = Int(rate) * ms / 1000
        let fade = 80
        return (0..<count).map { i in
            let env = Float(min(i, count - i, fade)) / Float(fade)
            return level * env * Float(sin(2 * .pi * hz * Double(i) / rate))
        }
    }

    private static func silence(ms: Int) -> [Float] { [Float](repeating: 0, count: Int(rate) * ms / 1000) }
}
