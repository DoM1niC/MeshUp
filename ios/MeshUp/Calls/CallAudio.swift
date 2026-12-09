import AVFoundation
import MeshUpCore
import os

/// Ton eines Anrufs (CallAudio der App): Mikrofon mit Echounterdrückung (Voice Processing) → 16 kHz mono → [CallMedia.captured];
/// Wiedergabe aus [CallMedia.render] über einen AVAudioSourceNode (die Engine rechnet auf die Rate des Geräts um). Dazu das
/// Freizeichen (425 Hz, 1 s Ton, 4 s Pause, wie RingbackTone) und der kurze Doppelton, solange ein neuer Weg gesucht wird.
/// Läuft, solange CallKit die Audio-Sitzung aktiviert hat ([start], [stop]).
final class CallAudio: @unchecked Sendable {
    enum Tone: Sendable {
        case none, ringback
    }

    private static let rate = Double(CallAudioFormat.rate)
    private static let maxFrames = 4096
    private static let ringbackHz = 425.0
    private static let ringbackOn = Int(rate)          // 1 s
    private static let ringbackCycle = Int(rate) * 5   // 1 s Ton, 4 s Pause
    private static let ringbackLevel: Float = 0.16
    private static let beepHz = 880.0
    private static let beepLevel: Float = 0.12

    private let media: CallMedia
    private let engine = AVAudioEngine()
    private var source: AVAudioSourceNode?
    private var observer: NSObjectProtocol?
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "CallAudio")
    private let lock = OSAllocatedUnfairLock()

    // Nur im Audio-Thread (Wiedergabe) bzw. unter [lock].
    private let scratch = UnsafeMutablePointer<Int16>.allocate(capacity: CallAudio.maxFrames)
    private var tone = Tone.none
    private var tonePos = 0
    private var beepLeft = 0
    private var running = false

    init(media: CallMedia) {
        self.media = media
    }

    deinit {
        scratch.deallocate()
    }

    // ---------------------------------------------------------------- Audio-Sitzung

    /// Vor dem Anruf (CallKit-Aktion): Sprechen und Hören, Bluetooth-Headsets, bei Video der Lautsprecher als Standard.
    static func configureSession(video: Bool) {
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.playAndRecord, mode: video ? .videoChat : .voiceChat, options: [.allowBluetoothHFP, .allowBluetoothA2DP])
            try session.setPreferredIOBufferDuration(0.02)
        } catch {
            Logger(subsystem: "eu.threedns.meshup.ios", category: "CallAudio").error("Audio-Sitzung: \(error.localizedDescription, privacy: .public)")
        }
    }

    /// Lautsprecher an/aus (aus = Hörmuschel bzw. verbundenes Headset).
    static func setSpeaker(_ on: Bool) {
        try? AVAudioSession.sharedInstance().overrideOutputAudioPort(on ? .speaker : .none)
    }

    /// Ist der Ton gerade auf dem Lautsprecher?
    static var speakerActive: Bool {
        AVAudioSession.sharedInstance().currentRoute.outputs.contains { $0.portType == .builtInSpeaker }
    }

    /// Name des Bluetooth-Geräts, über das der Ton gerade läuft (nil = keins).
    static var bluetoothRoute: String? {
        AVAudioSession.sharedInstance().currentRoute.outputs.first { [.bluetoothHFP, .bluetoothA2DP, .bluetoothLE].contains($0.portType) }?.portName
    }

    // ---------------------------------------------------------------- Start und Ende

    /// CallKit hat die Audio-Sitzung aktiviert: Engine mit Echounterdrückung starten.
    func start() {
        lock.withLockUnchecked {
            guard !running else { return }
            running = true
        }
        do {
            try setUp()
            try engine.start()
            log.info("Anrufton läuft")
        } catch {
            log.error("Anrufton startet nicht: \(error.localizedDescription, privacy: .public)")
        }
        observer = NotificationCenter.default.addObserver(forName: .AVAudioEngineConfigurationChange, object: engine, queue: nil) { [weak self] _ in
            // Neuer Weg (Headset, Bluetooth): die Engine hält an – mit dem neuen Format wieder aufbauen.
            self?.restart()
        }
    }

    func stop() {
        let wasRunning = lock.withLockUnchecked { () -> Bool in
            let r = running
            running = false
            return r
        }
        guard wasRunning else { return }
        if let observer { NotificationCenter.default.removeObserver(observer) }
        observer = nil
        tearDown()
        log.info("Anrufton beendet")
    }

    private func restart() {
        guard lock.withLockUnchecked({ running }) else { return }
        tearDown()
        do {
            try setUp()
            try engine.start()
        } catch {
            log.error("Anrufton nach Wegwechsel: \(error.localizedDescription, privacy: .public)")
        }
    }

    private func setUp() throws {
        let input = engine.inputNode
        if !input.isVoiceProcessingEnabled { try input.setVoiceProcessingEnabled(true) }
        let inFormat = input.outputFormat(forBus: 0)
        guard inFormat.sampleRate > 0,
              let target = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: CallAudio.rate, channels: 1, interleaved: true),
              let converter = AVAudioConverter(from: inFormat, to: target) else {
            throw CocoaError(.featureUnsupported)
        }
        converter.downmix = true
        let media = self.media
        input.installTap(onBus: 0, bufferSize: 1024, format: inFormat) { buffer, _ in
            CallAudio.capture(buffer, converter: converter, target: target, media: media)
        }
        guard let playFormat = AVAudioFormat(standardFormatWithSampleRate: CallAudio.rate, channels: 1) else { throw CocoaError(.featureUnsupported) }
        let node = AVAudioSourceNode(format: playFormat) { [unowned self] _, _, frameCount, list -> OSStatus in
            self.render(Int(frameCount), list)
            return noErr
        }
        source = node
        engine.attach(node)
        engine.connect(node, to: engine.mainMixerNode, format: playFormat)
        engine.prepare()
    }

    private func tearDown() {
        engine.stop()
        engine.inputNode.removeTap(onBus: 0)
        if let source {
            engine.detach(source)
            self.source = nil
        }
    }

    // ---------------------------------------------------------------- Töne

    func setTone(_ t: Tone) {
        lock.withLockUnchecked {
            if t != tone { tonePos = 0 }
            tone = t
        }
    }

    /// Kurzer Doppelton (Verbindung weg, neuer Weg wird gesucht).
    func beep() {
        lock.withLockUnchecked { beepLeft = Int(CallAudio.rate * 0.3) }
    }

    // ---------------------------------------------------------------- Aufnahme und Wiedergabe

    /// Mikrofon (Tap-Thread): auf 16 kHz mono umrechnen und hinaus.
    private static func capture(_ buffer: AVAudioPCMBuffer, converter: AVAudioConverter, target: AVAudioFormat, media: CallMedia) {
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

    /// Wiedergabe (Echtzeit-Thread): Gegenseite, darüber Freizeichen bzw. Doppelton. Nie blockierend, ohne Speicher anzulegen.
    private func render(_ frames: Int, _ list: UnsafeMutablePointer<AudioBufferList>) {
        let buffers = UnsafeMutableAudioBufferListPointer(list)
        guard let data = buffers.first?.mData else { return }
        let out = data.assumingMemoryBound(to: Float.self)
        var done = 0
        while done < frames {
            let n = min(frames - done, CallAudio.maxFrames)
            media.render(into: UnsafeMutableBufferPointer(start: scratch, count: n))
            for i in 0..<n { out[done + i] = Float(scratch[i]) / 32768 }
            done += n
        }
        let (t, pos, beep) = lock.withLockUnchecked { () -> (Tone, Int, Int) in
            let r = (tone, tonePos, beepLeft)
            if tone == .ringback { tonePos = (tonePos + frames) % CallAudio.ringbackCycle }
            beepLeft = max(0, beepLeft - frames)
            return r
        }
        if t == .ringback {
            for i in 0..<frames {
                let p = (pos + i) % CallAudio.ringbackCycle
                guard p < CallAudio.ringbackOn else { continue }
                // 10 ms ein- und ausblenden, sonst knackt es.
                let fade = Float(min(p, CallAudio.ringbackOn - p, 160)) / 160
                out[i] += CallAudio.ringbackLevel * fade * Float(sin(2 * .pi * CallAudio.ringbackHz * Double(p) / CallAudio.rate))
            }
        }
        if beep > 0 {
            let total = Int(CallAudio.rate * 0.3)
            for i in 0..<min(frames, beep) {
                let p = total - beep + i
                // Zwei Töne zu 100 ms mit 100 ms Pause.
                guard p < 1600 || p >= 3200 else { continue }
                let q = p % 1600
                let fade = Float(min(q, 1600 - q, 80)) / 80
                out[i] += CallAudio.beepLevel * fade * Float(sin(2 * .pi * CallAudio.beepHz * Double(p) / CallAudio.rate))
            }
        }
    }
}
