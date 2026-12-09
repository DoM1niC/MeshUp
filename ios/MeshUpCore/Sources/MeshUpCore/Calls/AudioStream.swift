import Foundation
import os

/// Wie viel Vorlauf der Jitterpuffer hält, in 20-ms-Blöcken (call/JitterControl.kt): anfangs 60 ms, bei kurzen Abrissen bis
/// 320 ms, nach 10 s ohne Abriss wieder weniger. Zu viel Vorlauf wird abgebaut, bevorzugt in Sprechpausen. Nicht thread-sicher.
public struct JitterControl: Sendable {
    public static let minFrames = 3
    public static let maxFrames = 16
    public static let longGapMs: Int64 = 1000
    public static let calmFrames = 500
    public static let slack = 2
    public static let excessFrames = 50
    public static let forceFrames = 150
    public static let skipSpacing = 10
    public static let burstFrames = 6

    private let minFrames: Int
    private let maxFrames: Int
    public private(set) var target: Int
    private var played = 0
    private var lowest = Int.max
    private var excess = 0

    public init(minFrames: Int = JitterControl.minFrames, maxFrames: Int = JitterControl.maxFrames) {
        self.minFrames = minFrames
        self.maxFrames = maxFrames
        target = minFrames
    }

    /// Ab so viel Vorrat sofort verwerfen.
    public var burstLimit: Int { target + JitterControl.burstFrames }

    /// Der Puffer lief leer und bekam nach [gapMs] wieder etwas; [refilled] = neu vorgepuffert.
    public mutating func onUnderrun(gapMs: Int64, refilled: Bool) {
        played = 0
        lowest = .max
        if gapMs > JitterControl.longGapMs { return }
        target = min(maxFrames, target + (refilled ? 2 : 1))
    }

    /// Ein Block wurde abgespielt; [queued] = was danach noch wartet.
    public mutating func onPlayed(queued: Int) {
        if queued < lowest { lowest = queued }
        played += 1
        if played < JitterControl.calmFrames { return }
        if lowest >= 2 && target > minFrames { target -= 1 }
        played = 0
        lowest = .max
    }

    /// Den nächsten Block auslassen, um Verzögerung abzubauen? [quiet] = Sprechpause.
    public mutating func skip(queued: Int, quiet: Bool) -> Bool {
        if queued <= target + JitterControl.slack {
            excess = 0
            return false
        }
        excess += 1
        if excess < JitterControl.excessFrames || (!quiet && excess < JitterControl.forceFrames) { return false }
        excess = JitterControl.excessFrames - JitterControl.skipSpacing
        return true
    }
}

/// Ton eines Absenders auf der Empfangsseite (call/AudioStream.kt): Pakete dekodieren, im Jitterpuffer sammeln und je Abruf
/// einen 20-ms-Block liefern. Erst vorpuffern, kurze Lücken verdecken (letzter Block halb so laut, dann Stille), zu viel
/// Vorlauf in Sprechpausen abbauen. [receive] aus Netzwerk-Threads, [next] aus der Wiedergabe (nie blockierend – iOS holt den
/// Ton im Render-Callback ab).
public final class AudioStream: @unchecked Sendable {
    public static let queueSize = 64
    /// Mittlerer Pegel, unter dem ein Block als Pause gilt (≈ −40 dBFS).
    static let quietLevel = 330

    private let lock = OSAllocatedUnfairLock()
    private var queue = [[Int16]]()
    private var lastSeq = -1
    private var jitter: JitterControl
    private let clock: @Sendable () -> Int64
    private var primed = false
    private var misses = 0
    private var dryAt: Int64 = 0
    private var last: [Int16]?
    private var voiceAtMs: Int64 = 0
    /// Es kommt nichts mehr (Funkspruch zu Ende): Rest ausspielen, ohne auf vollen Vorlauf zu warten.
    private var drainingFlag = false

    public private(set) var received = 0
    public private(set) var played = 0
    public private(set) var concealed = 0

    public init(jitter: JitterControl = JitterControl(), clock: @escaping @Sendable () -> Int64 = AudioStream.uptimeMs) {
        self.jitter = jitter
        self.clock = clock
    }

    public static let uptimeMs: @Sendable () -> Int64 = { Int64(ProcessInfo.processInfo.systemUptime * 1000) }

    public var isPrimed: Bool { lock.withLock { primed } }
    public var voiceAt: Int64 { lock.withLock { voiceAtMs } }
    public var bufferMs: Int { lock.withLock { jitter.target * 20 } }
    public var queued: Int { lock.withLock { queue.count } }

    public var draining: Bool {
        get { lock.withLock { drainingFlag } }
        set { lock.withLock { drainingFlag = newValue } }
    }

    /// Ein Paket `seq | ADPCM-Block` von der Leitung.
    public func receive(_ packet: Data) {
        guard packet.count >= 2 + Adpcm.header else { return }
        let seq = Int(packet.readBigEndianUInt16(at: 0))
        let pcm = Adpcm.decode(packet.bytes(2..<packet.count), maxSamples: CallAudioFormat.frame)
        lock.withLock {
            // Über TCP kommt nichts doppelt; nach einem Verbindungswechsel aber evtl. Altes.
            if lastSeq >= 0 && ((seq - lastSeq) & 0xffff) > 0x8000 { return }
            lastSeq = seq
            guard pcm.count == CallAudioFormat.frame else { return }
            offerLocked(pcm)
        }
    }

    /// Ein dekodierter Block (Tests und [receive]).
    public func offer(_ pcm: [Int16]) {
        lock.withLock { offerLocked(pcm) }
    }

    private func offerLocked(_ pcm: [Int16]) {
        received += 1
        if queue.count >= AudioStream.queueSize { queue.removeFirst() }
        queue.append(pcm)
    }

    /// Der nächste Block, ein Ersatz für einen fehlenden oder nil, solange noch vorgepuffert wird.
    public func next() -> [Int16]? {
        lock.withLock {
            while true {
                if !primed {
                    if dryAt != 0 && !queue.isEmpty {
                        // Wieder Ton nach einem Abriss – war die Lücke kurz, braucht es mehr Vorlauf.
                        jitter.onUnderrun(gapMs: clock() - dryAt, refilled: true)
                        dryAt = 0
                    }
                    if queue.count < jitter.target && !(drainingFlag && !queue.isEmpty) { return nil }
                    while queue.count > jitter.target { queue.removeFirst() }
                    primed = true
                    misses = 0
                }
                while queue.count > jitter.burstLimit { queue.removeFirst() }
                guard !queue.isEmpty else {
                    // Kurze Lücken überbrücken: letzten Block leiser wiederholen, dann Stille.
                    if misses == 0 { dryAt = clock() }
                    misses += 1
                    var conceal = [Int16](repeating: 0, count: CallAudioFormat.frame)
                    if misses == 1, let prev = last { conceal = prev.map { $0 / 2 } }
                    if misses > 3 { primed = false }
                    concealed += 1
                    return conceal
                }
                let frame = queue.removeFirst()
                if misses > 0 {
                    jitter.onUnderrun(gapMs: clock() - dryAt, refilled: false)
                    misses = 0
                    dryAt = 0
                }
                let quiet = AudioStream.isQuiet(frame)
                if jitter.skip(queued: queue.count, quiet: quiet) { continue }
                if !quiet { voiceAtMs = clock() }
                last = frame
                jitter.onPlayed(queued: queue.count)
                played += 1
                return frame
            }
        }
    }

    /// Sprechpause?
    public static func isQuiet(_ frame: [Int16]) -> Bool {
        guard !frame.isEmpty else { return true }
        var sum = 0
        for v in frame { sum += abs(Int(v)) }
        return sum / frame.count < quietLevel
    }
}
